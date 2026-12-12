"""Send one question through the live support endpoint on a disposable sample shop."""
import asyncio
import json
import time
import uuid

from common import accounts, api, client


async def main():
    # This general policy question bypasses the special cases for missing or wrong dishes.
    question = "请先检索本店退款规则。已支付的订单想退款，我应该联系谁？请根据规则简短回答。"
    expected = "未支付的订单可以取消。已支付订单如需退款，请联系门店核实。"
    async with client() as session:
        token, = await accounts(session, 1)
        started = time.monotonic()
        data = await api(session, "dining/support/chat", token, {
            "shopId": 1, "sessionId": uuid.uuid4().hex, "question": question,
        })
    refs = [r["documentId"] for r in data["references"] if r.get("documentId") and r["text"] == expected]
    answer = data["answer"].strip()
    print(json.dumps({"question": question, "answer": answer, "refund_citations": refs,
                      "elapsed_s": round(time.monotonic() - started, 2)}, ensure_ascii=False))
    if not refs or "联系" not in answer or "门店" not in answer or data["pendingReservations"]:
        raise SystemExit("Expected a cited answer directing the customer to contact the shop")


if __name__ == "__main__":
    asyncio.run(main())
