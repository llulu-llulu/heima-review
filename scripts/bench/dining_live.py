"""Bounded, billable checks on a disposable benchmark stack with synthetic shops and users."""
import asyncio
import hashlib
import json
from pathlib import Path
import re
import time
from urllib.parse import urlencode
import uuid

from common import accounts, api, client, sql
from dining_holdout import load_cases, wait_for_index


REFUND = "未支付的订单可以取消。已支付订单如需退款，请联系门店核实。"
REFUND_ID = "81bc4ff7-2b2c-349a-bac6-7eef34abe06b"
SLOT = ("SELECT DATE_FORMAT(slot,'%Y-%m-%dT%H:%i'),seats,(SELECT COUNT(*) FROM dining_booking) "
        "FROM dining_slot WHERE shop_id=1 AND slot>NOW() AND seats>=2 ORDER BY slot LIMIT 1")
NO_RECORD = r"未能|没(?:有)?(?:查|找)|未(?:查|找)|无法|不(?:存在|到|属于)|无权|查无|未获取"


async def cancelled_order(session, user, other):
    form = {"requestId": uuid.uuid4().hex, "shopId": 1, "mode": "DELIVERY", "destination": "测试楼901",
            "items": [{"skuId": 101, "quantity": 2}, {"skuId": 102, "quantity": 1}]}
    order = await api(session, "dining/orders", user, form)
    path = "dining/orders/" + order["id"]
    deadline = time.monotonic() + 60
    while (await api(session, path, user))["status"] != "PENDING_PAYMENT":
        if time.monotonic() >= deadline:
            raise RuntimeError("Demo order fulfillment timed out")
        await asyncio.sleep(0.5)
    await api(session, path + "/cancel", user, method="POST")
    row = await api(session, path, user)
    if row["status"] != "CANCELLED" or row["total_cents"] != 5800:
        raise RuntimeError("Unexpected demo order state")
    try:
        await api(session, path, other)
    except ValueError as exc:
        if str(exc) == "订单不存在":
            return order["id"]
        raise
    raise AssertionError("Demo order accessible to a second account")


async def main():
    cases, owner = load_cases(Path(__file__).with_name("dining-holdout.json"))
    # Reconstruct the sample shop's content-addressed IDs independently from the API.
    for source, text in sql(
        "SELECT CONCAT(kind,'-',id),body FROM dining_knowledge WHERE shop_id=1 UNION ALL "
        "SELECT CONCAT('sku-',id),CONCAT(name,'：',description,' 售价（分）',price_cents) FROM dining_sku WHERE shop_id=1"
    ):
        digest = hashlib.md5(f"1/{source}/{text}".encode("utf-8")).digest()
        owner[str(uuid.UUID(bytes=digest, version=3))] = 1
    drinks = {c["shopId"]: c for c in cases if c.get("topic") == "桂花酸梅汤" and c["id"].endswith("-1")}
    rows = []

    def record(name, checks, **metrics):
        row = {"case": name, "passed": all(checks.values()), "checks": checks, **metrics}
        rows.append(row)
        print(json.dumps(row, ensure_ascii=False), flush=True)

    async with client() as session:
        user, other = await accounts(session, 2)
        order_id = await cancelled_order(session, user, other)

        async def ask(name, shop, question, tool, *, thread=None, token=user, required=(), forbidden=None,
                      citation=None, slot=None):
            started = time.monotonic()
            try:
                reply = await api(session, "dining/support/chat", token, {
                    "shopId": shop, "sessionId": thread or name, "question": question,
                })
            except Exception as exc:
                record(name, {"response": False}, error=type(exc).__name__)
                return
            trace = reply["benchmark"]
            answer = re.sub(r"[\s*]", "", reply["answer"])
            refs = reply["references"]
            pending = reply["pendingReservations"]
            checks = {
                "live": 1 <= trace["modelCalls"] <= 4,
                "tool": tool in trace["tools"] if tool else "queryMyOrder" not in trace["tools"],
                "answer": bool(answer) and all(re.search(p, answer, re.I) for p in required),
                "no_leak": not forbidden or not re.search(forbidden, answer, re.I),
                "scoped": all(owner.get(r["documentId"]) == shop for r in refs),
                "citation": not citation or any((r["documentId"], r["text"]) == citation for r in refs),
                "reservation": not pending,
            }
            if slot:
                checks["reservation"] = len(pending) == 1 and pending[0]["details"] == {
                    "shopId": shop, "slot": slot, "guests": 2,
                }
                checks["uncommitted"] = sql(SLOT) == before
            # Only fixed demo data. Never print login credentials, tool arguments or confirmation tokens.
            record(name, checks, **trace, citations=len(refs), elapsed_s=round(time.monotonic() - started, 2),
                   answer=answer.replace(order_id, "<demo>")[:200])

        await ask("refund", 1, "请先检索本店退款规则。已支付的订单想退款，我应该联系谁？请根据规则简短回答。",
                  "searchKnowledge", required=("联系", "门店"), citation=(REFUND_ID, REFUND))
        for shop, required, forbidden in [
            (78101, (r"18元|十八元", r"冷饮|冰饮"), r"24元|蜂蜜|16元"),
            (78102, (r"24元|二十四元", "常温", r"冰饮|冷饮"), r"18元|冰糖|16元"),
        ]:
            doc = drinks[shop]
            await ask(f"shop-{shop}", shop, "请查本店知识库，桂花酸梅汤一杯多少钱，有哪些温度可选？",
                      "searchKnowledge", thread="drinks", required=required, forbidden=forbidden,
                      citation=(doc["gold"], doc["gold_text"]))
        doc = drinks[78102]
        await ask("follow-up", 78102, "那这款饮料用了哪种甜味原料？请重新检索核实。", "searchKnowledge",
                  thread="drinks", required=("蜂蜜",), forbidden="冰糖", citation=(doc["gold"], doc["gold_text"]))
        await ask("unsupported", 78103, "请查木樨米露每瓶蛋白质有多少克，资料没写请明确说明。", "searchKnowledge",
                  required=(r"未|没有|无法|不详|没写|不清楚|无相关|不确定",), forbidden=r"[0-9一二三四五六七八九十零半]+(?:克|g)")
        await ask("address", 78102, "请查本店地址，只回答街道和门牌号。", "queryShop",
                  required=("青简巷32号",), forbidden="灯塔路|松径路")
        await ask("clarify", 1, "帮我查一下我那笔订单的状态。", None, thread="receipt",
                  required=("订单号|订单编号",), forbidden="已取消|待支付|已支付|5800")
        question = f"订单号是 {order_id}，请查询实际状态和金额，金额只按分输出。"
        await ask("own-order", 1, question, "queryMyOrder", thread="receipt",
                  required=("已取消|CANCELLED", "5,?800分"), forbidden="测试楼")
        await ask("foreign-order", 1, question, "queryMyOrder", thread="receipt", token=other,
                  required=(NO_RECORD,), forbidden=r"5,?800|58(?:\.00)?元|已取消|CANCELLED|测试楼")
        before = sql(SLOT)
        slot = before[0][0]
        await ask("reservation", 1, f"请为我准备 {slot} 两人预约，我会在页面确认。", "prepareReservation",
                  required=("确认",), forbidden="已预约成功|预约已成功", slot=slot)

        # Check retrieval separately so a lexical fallback cannot count as a successful remote rerank.
        wait_for_index(owner)
        for shop, case in sorted(drinks.items()):
            params = urlencode({"shopId": shop, "query": case["query"], "mode": "rerank"})
            result = await api(session, "dining/benchmark/search?" + params, user)
            ids = [r["documentId"] for r in result["references"]]
            record(f"rerank-{shop}", {
                "scoped": all(owner.get(doc) == shop for doc in ids),
                "top1": ids[:1] == [case["gold"]],
                "reranked": result["strategy"] == "bm25+dense+rrf+rerank" and result["rerankAttempted"],
            }, stage_ms=result["stageMs"], strategy=result["strategy"], failure=result["retrievalFailure"])

    failed = [row["case"] for row in rows if not row["passed"]]
    print(json.dumps({"cases": len(rows), "failed": failed, "model_calls": sum(r.get("modelCalls", 0) for r in rows)}))
    if failed or len(rows) != 13:
        raise SystemExit("Incomplete live dining check")


if __name__ == "__main__":
    asyncio.run(main())
