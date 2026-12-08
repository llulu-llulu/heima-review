"""Evaluate the Java retrieval path using a frozen, single-relevant-passage collection."""
import asyncio
import argparse
from collections import Counter
import csv
import hashlib
import json
import os
import pathlib
import random
import time
import uuid
from urllib.parse import urlencode
from common import accounts, api, client, emit, p95, save, sql
import subprocess

SHOP=78001
STRATEGY={"bm25":"bm25","dense":"dense","hybrid":"bm25+dense+rrf","rerank":"bm25+dense+rrf+rerank"}


def dataset():
    path=pathlib.Path(__file__).with_name("dining-gold.tsv")
    records=list(csv.DictReader(path.read_text("utf8").splitlines(),delimiter="\t"))
    sql(f"INSERT INTO tb_shop(id,name,type_id,images,address,x,y,sold,comments,score) VALUES({SHOP},'评测门店',1,'','测试地址',1,1,0,0,50)")
    questions=[]
    for i,row in enumerate(records,1):
        doc=7800100+i
        passage=row["passage"]
        # MySQL receives only the passage. Question variants and labels stay on the client.
        sql(f"INSERT INTO dining_knowledge VALUES({doc},{SHOP},'{row['kind']}',CONVERT(0x{passage.encode().hex()} USING utf8mb4))")
        source=f"{SHOP}/{row['kind']}-{doc}/{passage}".encode()
        point=str(uuid.UUID(bytes=hashlib.md5(source).digest(),version=3))
        for j,q in enumerate(row["questions"].split("|"),1):
            questions.append({"qid":f"{i:02d}-{j}","question":q,"gold":point,"kind":row["kind"]})
    assert len(records)==40 and len(questions)==len({q["question"] for q in questions})==200
    return questions


def indexed():
    payload=json.dumps({"exact":True,"filter":{"must":[{"key":"shopId","match":{"value":SHOP}}]}})
    proc=subprocess.run(["docker","compose","exec","-T","app","curl","-sf","--max-time","10","-H","Content-Type: application/json",
                         "-d",payload,"http://qdrant:6333/collections/dining_knowledge_v1/points/count"],capture_output=True,text=True)
    return json.loads(proc.stdout)["result"]["count"] if proc.returncode==0 else 0


def summarize(mode,rows):
    ranks=[r["rank"] for r in rows]
    vector_rows=[r for r in rows if r["valid"] and (r["strategy"].startswith("bm25+dense") or r["strategy"]=="dense")]
    return {"questions":len(rows),"valid":sum(r["valid"] for r in rows),"recall5":sum(0<x<=5 for x in ranks)/len(rows),
            "recall10":sum(0<x<=10 for x in ranks)/len(rows),"mrr10":round(sum(1/x for x in ranks if x)/len(rows),5),
            "p95_ms":p95([r["ms"] for r in rows if r["valid"]]),"strategy_seen":sorted(set(r["strategy"] for r in rows)),
            "rerank_attempts":sum(r["rerank_attempted"] is True for r in rows),
            "rerank_successes":sum(r["strategy"]==STRATEGY["rerank"] for r in rows),
            "unknown_attempts":sum(r["rerank_attempted"] is None for r in rows),
            "lexical_fallbacks":sum(r["strategy"]=="bm25+budget" for r in rows),
            "embedding_cache_hits":sum(r["cache_hit"] for r in rows),
            "dense_completed":len(vector_rows),
            "p95_with_dense_ms":p95([r["ms"] for r in vector_rows]),
            "p95_lexical_fallback_ms":p95([r["ms"] for r in rows if r["valid"] and r["strategy"]=="bm25+budget"]),
            "fallback_causes":dict(Counter(r["failure"]["stage"]+":"+r["failure"]["exception"]
                                           for r in rows if r["failure"])),
            "rrf_fallbacks":sum(mode=="budgeted" and r["strategy"] in ("bm25+dense+rrf+budget","bm25+dense+rrf") for r in rows),
            "stage_p95_ms":{stage:p95([r["stage_ms"][stage] for r in rows if stage in r["stage_ms"]])
                            for stage in ("embedding","qdrant","reranking")},
            "strategy_counts":dict(Counter(r["strategy"] for r in rows))}


async def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("--all-strategies", action="store_true",
                        help="Include dense, ordinary hybrid, adaptive and full reranking baselines.")
    parser.add_argument("--concurrency-sweep", action="store_true",
                        help="Measure bounded hybrid retrieval at increasing concurrency and after a burst.")
    parser.add_argument("--cache-sweep", action="store_true",
                        help="Compare cached and uncached bounded hybrid retrieval on repeated questions.")
    options=parser.parse_args()
    questions=dataset()
    document_ids={q["gold"] for q in questions}
    random.Random(20261208).shuffle(questions)
    live=os.getenv("BENCH_LIVE")=="true"
    async with client() as s:
        token=(await accounts(s,1))[0]
        gate=asyncio.Semaphore(2)
        async def rank(mode,q,limiter=gate):
            async with limiter:
                at=time.perf_counter()
                attempted=None
                stages={}
                failure={}
                cache_hit=False
                try:
                    args=urlencode({"shopId":SHOP,"query":q["question"],"mode":mode})
                    data=await api(s,"dining/benchmark/search?"+args,token)
                    ids=[row["documentId"] for row in data["references"]]
                    strategy=data["strategy"]
                    attempted=data["rerankAttempted"]
                    stages=data.get("stageMs",{})
                    failure=data.get("retrievalFailure",{})
                    cache_hit=bool(data.get("embeddingCacheHit",False))
                    if mode in ("adaptive","budgeted"):
                        valid=(strategy==STRATEGY["rerank"] and attempted) or (strategy==STRATEGY["hybrid"]+"+agreement" and not attempted)
                        if mode=="budgeted":
                            valid=valid or strategy in ("bm25+budget", STRATEGY["hybrid"]+"+budget") or (strategy==STRATEGY["hybrid"] and attempted)
                    elif mode in ("hybrid-budgeted","hybrid-budgeted-cached"):
                        valid=attempted is False and strategy in (STRATEGY["hybrid"],"bm25+budget")
                    else:
                        valid=strategy==STRATEGY[mode]
                    valid=bool(valid and set(ids).issubset(document_ids))
                    pos=(ids.index(q["gold"])+1) if valid and q["gold"] in ids else 0
                except Exception as exc:
                    ids=[]; valid=False; pos=0; strategy=type(exc).__name__
                return {**q,"ids":ids,"rank":pos,"valid":valid,"strategy":strategy,"rerank_attempted":attempted,
                        "stage_ms":stages,"failure":failure,"cache_hit":cache_hit,"ms":round((time.perf_counter()-at)*1000,2)}
        def report(mode,rows):
            save("rag-"+mode+"-per-query",rows)
            emit("rag-"+mode,summarize(mode,rows))
            return all(row["valid"] for row in rows)
        async def evaluate(mode):
            return report(mode,await asyncio.gather(*(rank(mode,q) for q in questions)))
        if not (options.concurrency_sweep or options.cache_sweep):
            await evaluate("bm25")
        if not live:
            emit("bailian",{"status":"repository_secret_unavailable","cloud_requests":0})
            if options.concurrency_sweep or options.cache_sweep:
                raise RuntimeError("The concurrency sweep requires live vector retrieval")
            return
        until=time.monotonic()+200
        while indexed()<40 and time.monotonic()<until:
            await asyncio.sleep(4)
        count=indexed()
        if count!=40:
            emit("bailian",{"status":"index_incomplete","points":count})
            raise RuntimeError("Live retrieval evaluation requires all 40 indexed passages")
        if options.concurrency_sweep or options.cache_sweep:
            selected=[q for q in questions if q["qid"].endswith(("-1","-3"))]
            assert len(selected)==80
            runs=[]
            if options.cache_sweep:
                steps=[(2,"cache-prime-1",True),(2,"cache-prime-2",True),
                       (16,"uncached-16",False),(16,"cached-16",True),
                       (24,"cached-24",True),(24,"uncached-24",False)]
            else:
                steps=[(n,"concurrency-"+key,False) for n,key in ((2,"2"),(8,"8"),(16,"16"),(24,"24"),(2,"2-recovery"))]
            for level,label,cached in steps:
                mode="hybrid-budgeted-cached" if cached else "hybrid-budgeted"
                limiter=asyncio.Semaphore(level)
                started=time.perf_counter()
                rows=await asyncio.gather(*(rank(mode,q,limiter) for q in selected))
                elapsed=time.perf_counter()-started
                data=summarize(mode,rows)
                runs.append(data)
                save("rag-"+label+"-per-query",rows)
                emit("rag-"+label,{**data,"concurrency":level,"duration_s":round(elapsed,3),
                     "requests_per_s":round(len(rows)/elapsed,2),
                     "dense_requests_per_s":round(data["dense_completed"]/elapsed,2),
                     "p95_all_ms":p95([r["ms"] for r in rows])})
                # Give upstream calls abandoned by timed-out clients a chance to drain.
                await asyncio.sleep(3)
            if not all(r["valid"]==len(selected) and r["rerank_attempts"]==0 for r in runs):
                raise RuntimeError("The concurrency sweep returned unexpected response strategies")
            if options.cache_sweep and not all(runs[i]["embedding_cache_hits"]>0 for i in (3,4)):
                raise RuntimeError("No embedding cache hits in a warmed trial")
            if options.concurrency_sweep and not (runs[0]["dense_completed"] and runs[-1]["dense_completed"]):
                raise RuntimeError("No effective vector retrieval at baseline or after the burst")
            return
        complete = True
        for mode in (("dense","hybrid") if options.all_strategies else ()):
            probe=await rank(mode,questions[0])
            if not probe["valid"]:
                emit("rag-"+mode,{"status":"provider_or_index_unavailable","strategy_seen":probe["strategy"]})
                complete = False
                continue
            if not await evaluate(mode):
                complete = False
        # Alternate the policy order per query on the same runner.
        policies=("adaptive","rerank","budgeted","hybrid-budgeted") if options.all_strategies else ("budgeted","hybrid-budgeted")
        paired = [(mode, q) for i, q in enumerate(questions)
                  for mode in (policies if i % 2 else policies[::-1])]
        rows = await asyncio.gather(*(rank(mode, q) for mode, q in paired))
        for policy in policies:
            policy_rows = [row for (mode, _), row in zip(paired, rows) if mode == policy]
            if not report(policy, policy_rows):
                complete = False
        dense_pairs={}
        for (mode,_),row in zip(paired,rows):
            if row["valid"] and row["strategy"].startswith("bm25+dense"):
                dense_pairs.setdefault(row["qid"], {})[mode]=row
        comparable=[pair for pair in dense_pairs.values() if "budgeted" in pair and "hybrid-budgeted" in pair]
        emit("rag-paired-dense", {"questions":len(comparable),
             "identical_rankings":sum(p["budgeted"]["ids"]==p["hybrid-budgeted"]["ids"] for p in comparable)})
        # Small live chat check on policy grounding and a dynamic shop lookup.
        examples=[]
        for i,question in enumerate(["一张点餐单里重复扣款怎么处理，需要什么材料？","这家店的地址是什么？请用门店工具查一下。"]):
            try:
                reply=await api(s,"dining/support/chat",token,{"shopId":SHOP,"sessionId":f"bench-{i}","question":question})
                refs=[d["documentId"] for d in reply.get("references",[])]
                examples.append({"question":question,"answer":reply["answer"],"references":refs})
            except Exception as exc:
                examples.append({"question":question,"error":type(exc).__name__})
        emit("bailian",{"status":"called","indexed_points":count,"examples":examples})
        if not complete or any("error" in example for example in examples):
            raise RuntimeError("One or more live evaluation stages failed")

if __name__=="__main__":
    asyncio.run(main())
