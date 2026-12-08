"""Helpers for disposable benchmark stacks on the runner itself."""
import asyncio
import json
import math
import pathlib
import subprocess
import time
import aiohttp

BASE = "http://127.0.0.1:8081/"
OUT = pathlib.Path("bench-results")


def sql(statement):
    result = subprocess.run(["docker","compose","exec","-T","mysql","sh","-c",
        'exec mysql --default-character-set=utf8mb4 -uroot -p"$MYSQL_ROOT_PASSWORD" --batch --skip-column-names "$MYSQL_DATABASE"'],
        input=statement, text=True, encoding="utf8", capture_output=True, check=True)
    return [line.split("\t") for line in result.stdout.splitlines()]


def redis(*args):
    return subprocess.check_output(["docker","compose","exec","-T","redis","redis-cli","--raw",*map(str,args)],text=True).splitlines()


async def api(session,path,token="",body=None,method=None):
    async with session.request(method or ("GET" if body is None else "POST"), BASE+path,
                               json=body,headers={"authorization":token}) as r:
        r.raise_for_status()
        envelope=await r.json()
        if not envelope.get("success"):
            raise ValueError(envelope.get("errorMsg","unknown application error"))
        return envelope.get("data")


def client():
    return aiohttp.ClientSession(connector=aiohttp.TCPConnector(limit=512),timeout=aiohttp.ClientTimeout(total=120))


async def accounts(session,n):
    phones=["13972"+str(i).zfill(6) for i in range(n)]
    for start in range(0,n,20):
        batch=phones[start:start+20]
        await asyncio.gather(*(api(session,"user/code?phone="+p,method="POST") for p in batch))
    codes=redis("MGET",*["login:code:"+p for p in phones])
    tokens=[]
    for start in range(0,n,20):
        tokens.extend(await asyncio.gather(*(api(session,"user/login",body={"phone":phones[i],"code":codes[i]})
                                            for i in range(start,min(start+20,n)))))
    assert len(set(tokens))==n
    return tokens


def p95(values):
    return round(sorted(values)[math.ceil(.95*len(values))-1],2) if values else None


def save(name,data):
    OUT.mkdir(exist_ok=True)
    (OUT/(name+".json")).write_text(json.dumps(data,ensure_ascii=False,indent=2),encoding="utf8")


def emit(name,data):
    save(name,data)
    print("BENCH_RESULT "+json.dumps({"name":name,**data},ensure_ascii=False),flush=True)
