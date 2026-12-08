"""Evaluate the Java retrieval path using a frozen, single-relevant-passage collection."""
import asyncio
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


def summarize(rows):
    ranks=[r["rank"] for r in rows]
    return {"questions":len(rows),"valid":sum(r["valid"] for r in rows),"recall5":sum(0<x<=5 for x in ranks)/len(rows),
            "recall10":sum(0<x<=10 for x in ranks)/len(rows),"mrr10":round(sum(1/x for x in ranks if x)/len(rows),5),
            "p95_ms":p95([r["ms"] for r in rows if r["valid"]]),"strategy_seen":sorted(set(r["strategy"] for r in rows)),
            "rerank_attempts":sum(r["rerank_attempted"] is True for r in rows),
            "unknown_attempts":sum(r["rerank_attempted"] is None for r in rows),
            "strategy_counts":dict(Counter(r["strategy"] for r in rows))}


async def main():
    questions=dataset()
    random.Random(20261208).shuffle(questions)
    live=os.getenv("BENCH_LIVE")=="true"
    async with client() as s:
        token=(await accounts(s,1))[0]
        gate=asyncio.Semaphore(2)
        async def rank(mode,q):
            async with gate:
                at=time.perf_counter()
                attempted=None
                try:
                    args=urlencode({"shopId":SHOP,"query":q["question"],"mode":mode})
                    data=await api(s,"dining/benchmark/search?"+args,token)
                    ids=[row["documentId"] for row in data["references"]]
                    strategy=data["strategy"]
                    attempted=data["rerankAttempted"]
                    if mode=="adaptive":
                        valid=(strategy==STRATEGY["rerank"] and attempted) or (strategy==STRATEGY["hybrid"]+"+agreement" and not attempted)
                    else:
                        valid=strategy==STRATEGY[mode]
                    pos=(ids.index(q["gold"])+1) if valid and q["gold"] in ids else 0
                except Exception as exc:
                    ids=[]; valid=False; pos=0; strategy=type(exc).__name__
                return {**q,"ids":ids,"rank":pos,"valid":valid,"strategy":strategy,"rerank_attempted":attempted,"ms":round((time.perf_counter()-at)*1000,2)}
        def report(mode,rows):
            save("rag-"+mode+"-per-query",rows)
            emit("rag-"+mode,summarize(rows))
            return all(row["valid"] for row in rows)
        async def evaluate(mode):
            return report(mode,await asyncio.gather(*(rank(mode,q) for q in questions)))
        await evaluate("bm25")
        if not live:
            emit("bailian",{"status":"repository_secret_unavailable","cloud_requests":0})
            return
        until=time.monotonic()+200
        while indexed()<40 and time.monotonic()<until:
            await asyncio.sleep(4)
        count=indexed()
        if count!=40:
            emit("bailian",{"status":"index_incomplete","points":count})
            raise RuntimeError("Live retrieval evaluation requires all 40 indexed passages")
        complete = True
        for mode in ("dense","hybrid"):
            probe=await rank(mode,questions[0])
            if not probe["valid"]:
                emit("rag-"+mode,{"status":"provider_or_index_unavailable","strategy_seen":probe["strategy"]})
                complete = False
                continue
            if not await evaluate(mode):
                complete = False
        # Alternate the order of the two policies across the frozen shuffle on the same runner.
        paired = [(mode, q) for i, q in enumerate(questions)
                  for mode in (("adaptive", "rerank") if i % 2 else ("rerank", "adaptive"))]
        rows = await asyncio.gather(*(rank(mode, q) for mode, q in paired))
        for policy in ("adaptive", "rerank"):
            policy_rows = [row for (mode, _), row in zip(paired, rows) if mode == policy]
            if not report(policy, policy_rows):
                complete = False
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
