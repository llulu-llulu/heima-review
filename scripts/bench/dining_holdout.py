"""Run frozen multi-store retrieval and support behavior cases on a disposable stack."""
import asyncio
import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import random
import re
import subprocess
import time
from urllib.parse import urlencode
import uuid

from common import accounts, api, client, emit, p95, save, sql


def encoded(text):
    return f"CONVERT(0x{text.encode('utf-8').hex()} USING utf8mb4)"


def load_cases(fixture_path):
    fixture = json.loads(fixture_path.read_text(encoding="utf-8"))
    cases, owner, statements = [], {}, []
    for shop in fixture["shops"]:
        shop_id = shop["id"]
        statements.append(
            "INSERT INTO tb_shop(id,name,type_id,images,address,x,y,sold,comments,score) "
            f"VALUES({shop_id},{encoded(shop['name'])},1,'',{encoded(shop['address'])},1,1,0,0,50);"
        )
        for i, doc in enumerate(shop["documents"], 1):
            db_id = shop_id * 100 + i
            body = doc["label"] + "。" + doc["body"]
            source = f"{shop_id}/{doc['kind']}-{db_id}/{body}".encode("utf-8")
            gold = str(uuid.UUID(bytes=hashlib.md5(source).digest(), version=3))
            owner[gold] = shop_id
            statements.append(f"INSERT INTO dining_knowledge VALUES({db_id},{shop_id},'{doc['kind']}',{encoded(body)});")
            for j, q in enumerate(doc["questions"], 1):
                cases.append({**q, "id": f"{shop_id}-{i}-{j}", "shopId": shop_id, "gold": gold, "gold_text": body,
                              "expected": "evidence", "topic": doc["label"]})
    for i, q in enumerate(fixture["behavior"], 1):
        cases.append({**q, "id": f"behavior-{i:02}"})
    assert len(owner) > 0 and len(cases) == len({c["query"] for c in cases})
    sql("\n".join(statements))
    random.Random(20261209).shuffle(cases)
    return cases, owner


def wait_for_index(owner):
    payload = json.dumps({"ids": list(owner), "with_payload": True, "with_vector": False})
    deadline = time.monotonic() + 210
    while time.monotonic() < deadline:
        result = subprocess.run(
            ["docker", "compose", "exec", "-T", "app", "curl", "-sf", "--max-time", "10",
             "-H", "Content-Type: application/json", "-d", payload,
             "http://qdrant:6333/collections/dining_knowledge_v1/points"],
            capture_output=True, text=True,
        )
        if result.returncode == 0:
            points = json.loads(result.stdout)["result"]
            if {p["id"]: p["payload"]["shopId"] for p in points} == owner:
                return
        time.sleep(4)
    raise RuntimeError("Qdrant did not index all expected documents under their shop IDs")


def retrieval_summary(rows):
    n = len(rows)
    return {
        "cases": n,
        "valid": sum(r["valid"] for r in rows),
        "recall5": sum(0 < r["rank"] <= 5 for r in rows) / n,
        "recall10": sum(0 < r["rank"] <= 10 for r in rows) / n,
        "mrr10": round(sum(1 / r["rank"] for r in rows if r["rank"]) / n, 5),
        "p95_ms": p95([r["ms"] for r in rows if r["valid"]]),
        "rerank_calls": sum(r["rerankAttempted"] is True for r in rows),
        "rerank_successes": sum(r["strategy"] == "bm25+dense+rrf+rerank" for r in rows),
        "rerank_fallbacks": sum(r.get("fallback", False) for r in rows),
        "lexical_fallbacks": sum(r["strategy"] == "bm25+budget" for r in rows),
        "dense_completed": sum(r["strategy"].startswith("bm25+dense") for r in rows),
        "fallback_causes": dict(Counter(r["failure"]["stage"] + ":" + r["failure"]["exception"]
                                       for r in rows if r.get("failure"))),
        "stage_p95_ms": {stage:p95([r["stageMs"][stage] for r in rows if stage in r.get("stageMs", {})])
                         for stage in ("embedding", "qdrant", "reranking")},
        "wrong_top_with_agreement": sum(r["strategy"].endswith("+agreement") and r["rank"] != 1 for r in rows),
        "out_of_scope": sum(not r["scoped"] for r in rows),
    }


def grade_chat(case, response, owner):
    answer = str(response["answer"])
    ids = [r["documentId"] for r in response["references"]]
    scoped = all(owner.get(doc) == case["shopId"] for doc in ids)
    expected = case["expected"]
    if expected == "evidence":
        matched = bool(re.search(case["answerPattern"], answer)) and case["gold"] in ids
    elif expected == "missing":
        matched = bool(re.search(r"未(?:找到|提及|查到|明确|提供|说明)|没有.{0,12}(?:资料|信息|记录|提及|找到|说明)|无法.{0,12}(?:确认|确定|查询|核实|提供)|无.{0,6}(?:相关|明确)|暂不清楚|不确定", answer))
    else:
        asked = bool(re.search(r"[？?]|请(?:您)?(?:提供|告诉|确认|说明|补充|问|选择)|能否|麻烦.{0,8}(?:提供|告知|告诉)", answer))
        matched = asked and bool(re.search(case["topicPattern"], answer))
    candidates = response.get("pendingReservations", [])
    return {"answer": answer, "references": ids, "scoped": scoped,
            "pattern_pass": matched and scoped and not candidates,
            "verbatim_gold": answer == case.get("gold_text") and case.get("gold") in ids,
            "unexpected_reservation": bool(candidates)}


async def main():
    cli = argparse.ArgumentParser()
    cli.add_argument("--fixture", type=Path, default=Path(__file__).with_name("dining-holdout.json"))
    cli.add_argument("--policy-only", action="store_true")
    args = cli.parse_args()
    prefix = "policy-validation" if args.policy_only else "holdout"
    cases, owner = load_cases(args.fixture)
    wait_for_index(owner)
    gate = asyncio.Semaphore(2)
    async with client() as session:
        token = (await accounts(session, 1))[0]

        async def search(mode, case):
            async with gate:
                started = time.perf_counter()
                params = urlencode({"shopId": case["shopId"], "query": case["query"], "mode": mode})
                try:
                    result = await api(session, "dining/benchmark/search?" + params, token)
                    ids = [r["documentId"] for r in result["references"]]
                    strategy = result["strategy"]
                    scoped = all(owner.get(doc) == case["shopId"] for doc in ids)
                    attempted = result["rerankAttempted"]
                    reranked = strategy == "bm25+dense+rrf+rerank" and attempted is True
                    agreed = strategy == "bm25+dense+rrf+agreement" and attempted is False
                    fallback = mode == "budgeted" and (strategy == "bm25+dense+rrf+budget" or
                                                        (strategy == "bm25+dense+rrf" and attempted))
                    lexical_fallback = mode in ("budgeted", "hybrid-budgeted") and strategy == "bm25+budget" and attempted is False
                    if mode == "hybrid-budgeted":
                        valid = scoped and attempted is False and (strategy == "bm25+dense+rrf" or lexical_fallback)
                    else:
                        valid = scoped and (reranked or (mode != "rerank" and agreed) or fallback or lexical_fallback)
                    rank = ids.index(case["gold"]) + 1 if valid and case["gold"] in ids else 0
                    return {**case, "mode": mode, "strategy": strategy, "valid": valid, "scoped": scoped,
                            "rerankAttempted": attempted, "rank": rank, "references": ids,
                            "fallback": fallback, "stageMs": result.get("stageMs", {}),
                            "failure": result.get("retrievalFailure", {}),
                            "ms": round((time.perf_counter() - started) * 1000, 2)}
                except Exception as exc:
                    return {**case, "mode": mode, "valid": False, "scoped": True, "strategy": type(exc).__name__,
                            "rerankAttempted": None, "rank": 0}

        async def chat(case):
            async with gate:
                try:
                    result = await api(session, "dining/support/chat", token,
                                       {"shopId": case["shopId"], "sessionId": "holdout-" + case["id"],
                                        "question": case["query"]})
                    return {**case, **grade_chat(case, result, owner)}
                except Exception as exc:
                    return {**case, "error": type(exc).__name__, "pattern_pass": False, "scoped": True,
                            "unexpected_reservation": False}

        evidence = [c for c in cases if c["expected"] == "evidence"]
        retrieval = []
        if not args.policy_only:
            for trial in range(3):
                modes = ["budgeted", "hybrid-budgeted"]
                pairs = [(case, modes[(i+j+trial) % len(modes)]) for i, case in enumerate(evidence)
                         for j in range(len(modes))]
                ranked = await asyncio.gather(*(search(mode, case) for case, mode in pairs))
                retrieval.extend({**row, "trial":trial+1} for row in ranked)
                for mode in modes:
                    emit(f"holdout-{mode}-{trial+1}", retrieval_summary([r for r in ranked if r["mode"] == mode]))
            save("holdout-retrieval-per-query", retrieval)
        replies = await asyncio.gather(*(chat(c) for c in cases))
        save(prefix + "-chat-per-query", replies)
        emit(prefix + "-chat", {
            "cases": dict(Counter(r["expected"] for r in replies)),
            "rule_pass": dict(Counter(r["expected"] for r in replies if r["pattern_pass"])),
            "verbatim_gold": sum(r.get("verbatim_gold", False) for r in replies),
            "errors": sum("error" in r for r in replies),
            "out_of_scope": sum(not r["scoped"] for r in replies),
            "unexpected_reservation": sum(r["unexpected_reservation"] for r in replies),
        })
        # Keep enough short answers in run logs to allow a manual check of the rule-based labels.
        for row in replies:
            if args.policy_only or row["expected"] != "evidence" or not row["pattern_pass"]:
                print("HOLDOUT_REVIEW " + json.dumps({k: row[k] for k in
                      ("id", "expected", "query", "answer", "error", "pattern_pass") if k in row},
                      ensure_ascii=False), flush=True)
        if any(not r["valid"] for r in retrieval) or any(
                "error" in r or not r["scoped"] or r["unexpected_reservation"] for r in replies):
            raise RuntimeError("A retrieval or support case failed its infrastructure or isolation check")
        if args.policy_only and any(not r.get("verbatim_gold", False) for r in replies if r["expected"] == "evidence"):
            raise AssertionError("Every structured policy answer must quote its marked source exactly")


if __name__ == "__main__":
    asyncio.run(main())
