"""Run last on a fresh, local dining CI stack. Some orders remain demo-paid.

Set COMPOSE_PROJECT_NAME and DINING_TEST_PORT to the stack name and Nginx port.
Only the HTTP API creates users or changes orders. MySQL and Redis probes are read-only.
"""
import asyncio
from collections import Counter
import json
import os
import subprocess
import time
from uuid import UUID

import common
from common import api, client, redis, sql

ORDERS = "dining/orders"
INITIAL = {101: 100, 102: 80}
USERS = 8


def check(condition, reason):
    if not condition:
        raise AssertionError(reason)


def configure_stack():
    check(os.getenv("COMPOSE_PROJECT_NAME"), "select a disposable Compose project")
    port = int(os.getenv("DINING_TEST_PORT", "8080"))
    mapped = subprocess.check_output(["docker", "compose", "port", "nginx", "8080"], text=True)
    check(any(line in (f"127.0.0.1:{port}", f"0.0.0.0:{port}") for line in mapped.splitlines()),
          "Nginx port does not match the selected stack")
    subprocess.run(["docker", "compose", "exec", "-T", "app", "sh", "-c",
                    'test "$DINING_TRANSPORT" = rocketmq && test "$DINING_DEMO_PAYMENT" = true && '
                    'test "$DINING_AI_HOST" = http://dining-fixture:8123'], check=True)
    common.BASE = f"http://127.0.0.1:{port}/api/"


async def login(session):
    # Distinct from the smoke, browser and throughput accounts.
    phones = [f"138000079{i:02d}" for i in range(USERS)]
    await asyncio.gather(*(api(session, "user/code?phone=" + p, method="POST") for p in phones))
    codes = redis("MGET", *("login:code:" + p for p in phones))
    users = await asyncio.gather(*(api(session, "user/login", body={"phone": p, "code": c})
                                   for p, c in zip(phones, codes)))
    check(len(set(users)) == USERS, "login failed")
    pages = await asyncio.gather(*(api(session, ORDERS, user) for user in users))
    check(all(not page["orders"] for page in pages), "test accounts need fresh order histories")
    return users


def form(key, a, b):
    return {"requestId": key, "shopId": 1, "mode": "DELIVERY", "destination": "测试楼 A",
            "items": [{"skuId": 101, "quantity": a}, {"skuId": 102, "quantity": b}]}


async def denied(call, expected):
    try:
        await call
    except ValueError as exc:
        check(str(exc) == expected, "unexpected response instead of " + expected)
    else:
        raise AssertionError("expected rejection: " + expected)


async def settled(session, users, orders):
    """Wait for asynchronous fulfillment, then read each order as its owner."""
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        rows = await asyncio.gather(*(api(session, ORDERS + "/" + order["id"], user)
                                      for user, order in zip(users, orders)))
        if all(row["status"] not in ("ACCEPTED", "RESERVED") for row in rows):
            return rows
        await asyncio.sleep(0.5)
    raise AssertionError("RocketMQ fulfillment timed out")


async def reconcile(ids, expected):
    """No other traffic may use the fixture while the conservation checks run."""
    deadline = time.monotonic() + 60
    while sql("SELECT COUNT(*) FROM dining_event")[0][0] != "0":
        check(time.monotonic() < deadline, "outbox did not drain")
        await asyncio.sleep(0.5)
    check(redis("HLEN", "dining:{inventory}:held") == ["0"], "aggregate hold was not released")
    if ids:
        keys = ["dining:{inventory}:order:" + str(UUID(oid)) for oid in ids]
        check(redis("EXISTS", *keys) == ["0"], "order hold was not released")
    balances = {}
    for sku, stock, charged in sql(
            "SELECT s.id,s.stock,SUM(IF(o.status IN ('PENDING_PAYMENT','PAID'),l.quantity,0)) "
            "FROM dining_sku s LEFT JOIN dining_line l ON s.id=l.sku_id "
            "LEFT JOIN dining_order o ON l.order_id=o.id WHERE s.id IN (101,102) GROUP BY s.id,s.stock"):
        sku, stock, charged = int(sku), int(stock), int(charged)
        check(stock + charged == INITIAL[sku] and charged == expected[sku], f"SKU {sku} out of balance")
        balances[sku] = {"stock": stock, "charged": charged}
    check(balances.keys() == INITIAL.keys(), "sample SKUs missing")
    return balances


async def replay(session, users, ids):
    owner, other = users[:2]
    request = form("retry", 2, 1)
    replies = await asyncio.gather(*(api(session, ORDERS, owner, request) for _ in range(8)))
    oid = replies[0]["id"]
    ids[oid] = owner
    check(all(row["id"] == oid and row["total_cents"] == 5800 for row in replies), "replay diverged")
    # Changing item order or splitting identical lines still represents the same basket.
    equivalent = dict(request, items=[{"skuId": sku, "quantity": 1} for sku in [102, 101, 101]])
    check((await api(session, ORDERS, owner, equivalent))["id"] == oid, "basket normalization failed")
    for variant in [dict(request, destination="测试楼 B"), dict(request, mode="DINE_IN"), form("retry", 2, 2)]:
        await denied(api(session, ORDERS, owner, variant), "请求编号已用于其他订单内容")
    row, = await settled(session, [owner], [replies[0]])
    check(row["status"] == "PENDING_PAYMENT", "replayed order not payable")
    await reconcile(ids, {101: 2, 102: 1})
    path = ORDERS + "/" + oid
    await denied(api(session, path, other), "订单不存在")
    await denied(api(session, ORDERS + "?cursor=" + oid, other), "无效的订单游标")
    for action in ("pay", "cancel"):
        await denied(api(session, path + "/" + action, other, method="POST"), "订单不存在")
    await asyncio.gather(*(api(session, path + "/cancel", owner, method="POST") for _ in range(6)))
    check((await api(session, ORDERS, owner, request))["status"] == "CANCELLED", "retry reopened order")
    await reconcile(ids, {101: 0, 102: 0})
    return {"simultaneous_retries": 8, "distinct_orders": 1, "conflicts": 3,
            "foreign_operations_denied": 4, "concurrent_cancellations": 6}


async def scarce_stock(session, users, ids):
    # Only the second SKU is exhausted. Rejecting the whole basket must leave the first intact.
    request = form("scarce", 10, 20)
    orders = await asyncio.gather(*(api(session, ORDERS, u, request) for u in users))
    check(len({o["id"] for o in orders}) == USERS, "same key across users shared an order")
    ids.update((o["id"], user) for user, o in zip(users, orders))
    rows = await settled(session, users, orders)
    counts = Counter(row["status"] for row in rows)
    check(counts == {"PENDING_PAYMENT": 4, "REJECTED": 4}, "incorrect scarce-stock allocation")
    balance = await reconcile(ids, {101: 40, 102: 80})
    await asyncio.gather(*(api(session, ORDERS + "/" + row["id"] + "/cancel", user, method="POST")
                           for user, row in zip(users, rows) if row["status"] == "PENDING_PAYMENT"))
    for user, row in zip(users, rows):
        if row["status"] == "REJECTED":
            retry = await api(session, ORDERS, user, request)
            check(retry["id"] == row["id"] and retry["status"] == "REJECTED", "rejection was reversed")
    restored = await reconcile(ids, {101: 0, 102: 0})
    return {"states": counts, "allocated": balance, "after_cancel": restored}


async def pay_cancel(session, users, ids):
    orders = await asyncio.gather(*(api(session, ORDERS, u, form("race", 1, 2)) for u in users))
    ids.update((o["id"], user) for user, o in zip(users, orders))
    rows = await settled(session, users, orders)
    check(all(row["status"] == "PENDING_PAYMENT" for row in rows), "race precondition failed")

    async def race(user, row, index):
        path = ORDERS + "/" + row["id"]

        async def attempt(action):
            try:
                await api(session, path + "/" + action, user, method="POST")
                return True
            except ValueError as exc:
                expected = "当前订单不可支付" if action == "pay" else "当前订单不可取消"
                check(str(exc) == expected, "unexpected payment/cancellation failure")
                return False

        actions = ("pay", "cancel") if index % 2 else ("cancel", "pay")
        results = await asyncio.gather(*(attempt(action) for action in actions))
        check(sum(results) == 1, "payment and cancellation need exactly one winner")
        winner = actions[results.index(True)]
        check(await attempt(winner), "winner was not idempotent")
        status = (await api(session, path, user))["status"]
        check(status == ("PAID" if winner == "pay" else "CANCELLED"), "race outcome mismatch")
        return status

    states = Counter(await asyncio.gather(*(race(u, row, i) for i, (u, row) in enumerate(zip(users, rows)))))
    paid = states["PAID"]
    return {"states": states, "final": await reconcile(ids, {101: paid, 102: paid * 2})}


async def main():
    configure_stack()
    ids = {}  # order ID -> expected owner, kept in memory only
    await reconcile(ids, {101: 0, 102: 0})
    async with client() as session:
        users = await login(session)
        result = {"replay": await replay(session, users, ids),
                  "scarcity": await scarce_stock(session, users, ids),
                  "payment_race": await pay_cancel(session, users, ids)}
        pages = await asyncio.gather(*(api(session, ORDERS, user) for user in users))
        listed = [order["id"] for page in pages for order in page["orders"]]
        check(len(listed) == len(ids) == 1 + 2 * USERS and set(listed) == ids.keys(), "history diverged")
        check(all(ids[o["id"]] == user for user, page in zip(users, pages) for o in page["orders"]),
              "history exposed another user's orders")
    print(json.dumps({"ok": True, "orders": len(ids), **result}, ensure_ascii=False))


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except Exception as exc:
        reason = str(exc) if isinstance(exc, AssertionError) else type(exc).__name__
        print(json.dumps({"ok": False, "reason": reason}, ensure_ascii=False))
        raise SystemExit(1) from None
