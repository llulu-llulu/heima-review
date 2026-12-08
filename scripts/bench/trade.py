"""Paired order timings and inventory conservation on a disposable stack."""
import asyncio
from collections import Counter
import os
import platform
import random
import subprocess
import time
from common import accounts, api, client, emit, p95, redis, save, sql

COMPOSE=["docker","compose","-f","docker-compose.yml","-f","scripts/bench/compose.yml"]


def shop(shop_id,stock):
    sql(f"INSERT INTO tb_shop(id,name,type_id,images,address,x,y,sold,comments,score) VALUES({shop_id},'bench',1,'','bench',1,1,0,0,50);"
        f"INSERT INTO dining_sku VALUES({shop_id*10},{shop_id},'rice','bench',1800,{stock},1),"
        f"({shop_id*10+1},{shop_id},'soup','bench',1200,{stock*2},1);")


async def cohort(s,tokens,label,shop_id,count,parallel,stock,observe=False):
    shop(shop_id,stock)
    gate=asyncio.Semaphore(parallel)
    start=time.perf_counter()
    async def one(i):
        token=tokens[i%len(tokens)]
        body={"requestId":f"{label}-{i}","shopId":shop_id,"mode":"DINE_IN","destination":"A1",
              "items":[{"skuId":shop_id*10,"quantity":1},{"skuId":shop_id*10+1,"quantity":2}]}
        async with gate:
            t=time.perf_counter()
            try:
                order=await api(s,"dining/orders",token,body)
                elapsed=(time.perf_counter()-t)*1000
                if observe:
                    until=t+120
                    while order["status"] in ("ACCEPTED","RESERVED") and time.perf_counter()<until:
                        await asyncio.sleep(.1)
                        order=await api(s,"dining/orders/"+order["id"],token)
                    if order["status"]!="PENDING_PAYMENT":
                        raise ValueError("order did not become payable")
                return {"ms":elapsed,"seen_ms":(time.perf_counter()-t)*1000 if observe else None,"id":order["id"],"status":order["status"]}
            except Exception as exc:
                return {"error":type(exc).__name__+":"+str(exc)[:96],"ms":(time.perf_counter()-t)*1000}
    rows=await asyncio.gather(*(one(i) for i in range(count)))
    window=round(time.perf_counter()-start,3)
    deadline=time.monotonic()+180
    while True:
        counts={k:int(v) for k,v in sql(f"SELECT status,COUNT(*) FROM dining_order WHERE shop_id={shop_id} GROUP BY status")}
        events=int(sql(f"SELECT COUNT(*) FROM dining_event e JOIN dining_order o ON o.id=e.order_id WHERE o.shop_id={shop_id}")[0][0])
        if not (counts.get("ACCEPTED") or counts.get("RESERVED") or events) or time.monotonic()>=deadline:
            break
        await asyncio.sleep(1)
    balance=[]
    for sku,remaining,used in sql(f"SELECT s.id,s.stock,COALESCE(SUM(IF(o.status='PENDING_PAYMENT',l.quantity,0)),0) FROM dining_sku s LEFT JOIN dining_line l ON l.sku_id=s.id LEFT JOIN dining_order o ON o.id=l.order_id WHERE s.shop_id={shop_id} GROUP BY s.id,s.stock ORDER BY s.id"):
        initial=stock if int(sku)==shop_id*10 else 2*stock
        hold=int((redis("HGET","dining:{inventory}:held",sku) or ["0"])[0] or 0)
        balance.append({"sku":int(sku),"initial":initial,"remaining":int(remaining),"used":int(used),"held":hold})
    valid=[r for r in rows if "id" in r]
    result={"n":count,"parallel":parallel,"http_ok":len(valid),"distinct_ids":len({r["id"] for r in valid}),
            "errors":dict(Counter(r["error"] for r in rows if "error" in r)),"states":counts,"events_remaining":events,
            "api_p95_ms":p95([r["ms"] for r in valid]),"window_s":window,"balances":balance,
            "oversold_units":sum(max(0,b["used"]-b["initial"]) for b in balance),
            "reconciled":all(b["used"]+b["remaining"]==b["initial"] and not b["held"] for b in balance)
                         and not events and not (counts.get("ACCEPTED") or counts.get("RESERVED"))}
    if observe:
        result["payable_observed_p95_ms"]=p95([r["seen_ms"] for r in valid])
    save(label+"-requests",rows)
    emit(label,result)
    if not (result["reconciled"] and result["oversold_units"] == 0 and
            result["distinct_ids"] == count and counts.get("PENDING_PAYMENT", 0) == min(stock, count)
            and counts.get("REJECTED", 0) == max(0, count - stock)):
        raise AssertionError(f"{label}: order totals or inventory failed reconciliation")
    return result


async def cache_trace(s,token):
    ids=list(range(60000,60128))
    for i in ids: shop(i,1)
    async def trace(name,seq):
        before=await api(s,"dining/benchmark/cache",token)
        ms=[]
        for i in seq:
            t=time.perf_counter()
            assert await api(s,f"dining/shops/{i}/menu",token)
            ms.append((time.perf_counter()-t)*1000)
        after=await api(s,"dining/benchmark/cache",token)
        c={k:after[k]-before[k] for k in before}
        assert c["requests"]==len(seq)
        l1=c["requests"]-c["l2"]-c["db"]
        emit(name,{**c,"l1":l1,"hit_rate":round((c["l2"]+l1)/len(seq),5),"api_p95_ms":p95(ms)})
    await trace("cache-cold",ids[:16])
    await asyncio.sleep(13)
    rng=random.Random(20261208)
    seq=[rng.choice(ids[:16] if rng.random()<.8 else ids[16:]) for _ in range(1000)]
    await trace("cache-mixed",seq)
    await trace("cache-replayed",seq)


async def main():
    emit("environment",{"cpu_count":os.cpu_count(),"kernel":platform.release(),"transport_order":["rocketmq","sync","sync","rocketmq"]})
    async with client() as s:
        tokens=await accounts(s,500)
        await cache_trace(s,tokens[0])
    for trial,mode in enumerate(["rocketmq","sync","sync","rocketmq"]):
        env=dict(os.environ,BENCH_TRANSPORT=mode)
        subprocess.run(COMPOSE+["up","-d","--force-recreate","--no-deps","--wait","--wait-timeout","120","app"],env=env,check=True)
        prefix=f"t{trial+1}-{mode}"
        async with client() as s:
            base=61000+trial*10
            await cohort(s,tokens,prefix+"-warm",base,80,16,100)
            await cohort(s,tokens,prefix+"-p95",base+1,500,64,700)
            await cohort(s,tokens,prefix+"-payable",base+2,40,20,60,True)
            if trial==0:
                await cohort(s,tokens,prefix+"-scarce500",base+3,500,500,100)

if __name__=="__main__":
    asyncio.run(main())
