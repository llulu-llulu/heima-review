"""Exercise order recovery and cache invalidation against the disposable Compose stack."""
import asyncio
from contextlib import asynccontextmanager
import os
import subprocess
import time
import uuid
from urllib.request import Request, urlopen
import json

from common import accounts, api, client, emit, redis, sql

COMPOSE = ["docker", "compose", "-f", "docker-compose.yml", "-f", "scripts/bench/compose.yml",
           "-f", "scripts/bench/resilience.compose.yml"]
USER_PHONE = "13972000000"
SHOP = 78301
SKU = 783010
INITIAL = 10


def compose(*args, check=True, env=None):
    return subprocess.run(COMPOSE + list(args), check=check, env=env, text=True, capture_output=True, timeout=180)


async def wait_for(check, label, timeout=90):
    finish = time.monotonic() + timeout
    while time.monotonic() < finish:
        if result := await check():
            return result
        await asyncio.sleep(.35)
    raise AssertionError(label)


def seed():
    sql(f"INSERT INTO tb_shop(id,name,type_id,images,address,x,y,sold,comments,score) "
        f"VALUES({SHOP},'fixture',1,'','fixture',1,1,0,0,50);"
        f"INSERT INTO dining_sku VALUES({SKU},{SHOP},'fixture','fixture',1000,{INITIAL},1);"
        f"INSERT INTO dining_manager SELECT id,{SHOP} FROM tb_user WHERE phone='{USER_PHONE}';")


def event(order_id, kind):
    sql(f"INSERT INTO dining_event(order_id,kind) VALUES('{order_id}','{kind}') "
        "ON DUPLICATE KEY UPDATE next_try=NOW();")


def balance(order_id):
    row = sql(f"SELECT status,(SELECT stock FROM dining_sku WHERE id={SKU}),"
              f"(SELECT COUNT(*) FROM dining_event WHERE order_id='{order_id}') "
              f"FROM dining_order WHERE id='{order_id}'")[0]
    held = int((redis("HGET", "dining:{inventory}:held", SKU) or ["0"])[0] or 0)
    return {"status":row[0], "mysql_stock":int(row[1]), "events":int(row[2]), "redis_held":held,
            "reservation_key":int(redis("EXISTS", "dining:{inventory}:order:" + order_id)[0])}


def log_count(text):
    return compose("logs", "--no-color", "app").stdout.count(text)


@asynccontextmanager
async def hold_order_lock(order_id, seconds_until_expiry):
    """Take the InnoDB row lock in a separate fixture session until both app calls queue."""
    mysql = await asyncio.create_subprocess_exec(
        *COMPOSE, "exec", "-T", "mysql", "sh", "-c",
        'exec mysql --unbuffered -uroot -p"$MYSQL_ROOT_PASSWORD" --batch --skip-column-names "$MYSQL_DATABASE"',
        stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE)
    try:
        stmt = ("START TRANSACTION; "
                f"UPDATE dining_order SET expires_at=TIMESTAMPADD(SECOND,{seconds_until_expiry},NOW()) "
                f"WHERE id='{order_id}'; SELECT CONNECTION_ID();\n")
        mysql.stdin.write(stmt.encode())
        await mysql.stdin.drain()
        connection = int(await asyncio.wait_for(mysql.stdout.readline(), timeout=12))
        yield connection
        mysql.stdin.write(b"COMMIT; SELECT 'committed';\n")
        await mysql.stdin.drain()
        assert (await asyncio.wait_for(mysql.stdout.readline(), timeout=12)).strip() == b"committed"
    finally:
        mysql.stdin.close()
        await asyncio.wait_for(mysql.wait(), timeout=12)


async def flow(session, token):
    async def submit():
        return (await api(session, "dining/orders", token, {"requestId": str(uuid.uuid4()), "shopId": SHOP,
            "mode":"DELIVERY", "destination":"fixture", "items":[{"skuId": SKU, "quantity":1}]}))["id"]

    async def drained(order_id, status, stock):
        async def check():
            b = balance(order_id)
            if b == {"status":status,"mysql_stock":stock,"events":0,"redis_held":0,"reservation_key":0}:
                return b
        return await wait_for(check, f"not reconciled: {order_id} {status}")

    # Hold the actual broker down until the SQL outbox records a failed delivery.
    compose("stop", "broker")
    try:
        failed_order = await submit()
        async def failed_dispatch():
            rows = sql(f"SELECT attempts FROM dining_event WHERE order_id='{failed_order}' AND kind='CREATE'")
            if rows and int(rows[0][0]) > 0:
                return int(rows[0][0])
        attempts = await wait_for(failed_dispatch, "no durable publisher retry")
        during = balance(failed_order)
        assert during["status"] == "RESERVED" and during["mysql_stock"] == INITIAL and during["redis_held"] == 1
    finally:
        compose("start", "broker")
    settle = await drained(failed_order, "PENDING_PAYMENT", INITIAL - 1)
    observed = f"Handled dining event CREATE for {failed_order}"
    async def duplicate_consumed():
        return log_count(observed) >= 2
    event(failed_order, "CREATE")
    await wait_for(duplicate_consumed, "duplicate CREATE did not reach the consumer")
    duplicate = await drained(failed_order, "PENDING_PAYMENT", INITIAL - 1)
    for _ in range(2):
        await api(session, f"dining/orders/{failed_order}/cancel", token, method="POST")
    cancelled = await drained(failed_order, "CANCELLED", INITIAL)
    emit("order-publisher-recovery", {"attempts":attempts, "during_outage":during,
          "recovered":settle, "after_duplicate_delivery":duplicate, "after_two_cancels":cancelled})

    # A fixture-only SQL trigger makes the consumer fail before its transaction can commit.
    sql(f"CREATE TRIGGER reject_fixture_debit BEFORE UPDATE ON dining_sku FOR EACH ROW "
        f"SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture debit failure';")
    try:
        dlq_order = await submit()
        async def found_in_dlq():
            result = compose("exec", "-T", "broker", "sh", "mqadmin", "queryMsgByKey",
                             "-n", "namesrv:9876", "-t", "%DLQ%dining-fulfillment", "-k", dlq_order, check=False)
            return result.returncode == 0 and bool(result.stdout.splitlines()[1:])
        await wait_for(found_in_dlq, "order not found in actual RocketMQ DLQ", timeout=85)
        dead = balance(dlq_order)
        assert dead["status"] == "RESERVED" and dead["mysql_stock"] == INITIAL and dead["redis_held"] == 1
    finally:
        sql("DROP TRIGGER IF EXISTS reject_fixture_debit;")
    # Replay the verified dead-letter's CREATE key through the normal publisher.
    event(dlq_order, "CREATE")
    replayed = await drained(dlq_order, "PENDING_PAYMENT", INITIAL - 1)
    await api(session, f"dining/orders/{dlq_order}/pay", token, method="POST")
    sql(f"UPDATE dining_order SET expires_at=TIMESTAMPADD(SECOND,-1,NOW()) WHERE id='{dlq_order}'")
    event(dlq_order, "EXPIRE")
    async def expire_delivered():
        return log_count(f"Handled dining event EXPIRE for {dlq_order}") >= 1
    await wait_for(expire_delivered, "paid order did not receive expiration")
    paid = await drained(dlq_order, "PAID", INITIAL - 1)

    expired_order = await submit()
    await drained(expired_order, "PENDING_PAYMENT", INITIAL - 2)
    sql(f"UPDATE dining_order SET expires_at=NOW() WHERE id='{expired_order}'")
    try:
        await api(session, f"dining/orders/{expired_order}/pay", token, method="POST")
    except ValueError:
        pass
    else:
        raise AssertionError("payment accepted after expiry")
    expired = await drained(expired_order, "CANCELLED", INITIAL - 1)
    emit("order-dlq-replay", {"dead_letter":dead, "replayed":replayed, "paid_under_late_expire":paid,
                              "late_payment":expired})

    async def pay(order_id):
        try:
            await api(session, f"dining/orders/{order_id}/pay", token, method="POST")
            return True
        except ValueError:
            return False

    outcomes = []
    stock = INITIAL - 1
    for payment_first in (True, False):
        order_id = await submit()
        await drained(order_id, "PENDING_PAYMENT", stock - 1)
        task = None
        started = time.monotonic()
        try:
            async with hold_order_lock(order_id, 90 if payment_first else -1) as connection:
                async def waiters():
                    return int(sql(
                        "SELECT COUNT(DISTINCT w.requesting_trx_id) FROM information_schema.INNODB_LOCK_WAITS w "
                        "JOIN information_schema.INNODB_TRX holder ON holder.trx_id=w.blocking_trx_id "
                        f"WHERE holder.trx_mysql_thread_id={connection}")[0][0])

                if payment_first:
                    task = asyncio.create_task(pay(order_id))

                async def has_first():
                    return await waiters() == 1

                # The delayed RocketMQ EXPIRE is already scheduled by order creation.
                await wait_for(has_first, "first contender did not wait on the same order row", timeout=26)
                if not payment_first:
                    task = asyncio.create_task(pay(order_id))

                async def has_both():
                    count = await waiters()
                    return count if count >= 2 else None

                blocked = await wait_for(has_both, "payment and expiration never overlapped on the order lock", timeout=26)
                elapsed_ms = round((time.monotonic() - started) * 1000, 2)
            accepted = await task
        finally:
            if task is not None and not task.done():
                task.cancel()
                await asyncio.gather(task, return_exceptions=True)

        async def expiry_consumed():
            return log_count(f"Handled dining event EXPIRE for {order_id}") >= 1

        await wait_for(expiry_consumed, "expiration contender did not finish through RocketMQ")
        assert accepted == payment_first, "payment response disagrees with the expiry boundary"
        status = "PAID" if payment_first else "CANCELLED"
        stock -= int(payment_first)
        settled = await drained(order_id, status, stock)
        outcomes.append({"first_waiter":"payment" if payment_first else "expiration",
                         "observed_waiters":blocked, "overlap_observed_after_ms":elapsed_ms,
                         "payment_accepted":accepted, "settled":settled})
    emit("order-pay-expiry-lock-race", {"cases":outcomes})


def menu(port, token):
    url = f"http://127.0.0.1:{port}/dining/shops/{SHOP}/menu"
    with urlopen(Request(url, headers={"authorization":token}), timeout=5) as response:
        data = json.load(response)
    assert data["success"]
    return data["data"][0]["price_cents"]


async def cache(session, token):
    async def exercise(price, listener):
        ENV = dict(os.environ, BENCH_PEER_LISTENER="true" if listener else "false")
        compose("up", "-d", "--no-deps", "--force-recreate", "--wait", "--wait-timeout", "100", "app-peer", env=ENV)
        warmed = [menu(port, token) for port in (8081,8082)]
        assert warmed[0] == warmed[1] != price
        start = time.monotonic()
        await api(session, f"dining/shops/{SHOP}/menu/{SKU}", token,
                  {"name":"fixture","description":"fixture","priceCents":price,"active":True}, method="PUT")
        seen = {}
        stale_peer = False
        while len(seen) < 2 and time.monotonic() - start < 16:
            for port in (8081,8082):
                if port not in seen:
                    current = menu(port, token)
                    if current == price:
                        seen[port] = round((time.monotonic() - start) * 1000, 2)
                    elif port == 8082 and 8081 in seen:
                        stale_peer = True
            await asyncio.sleep(.1)
        assert len(seen) == 2, seen
        if listener:
            assert seen[8082] < 4000, seen
        else:
            assert stale_peer and 8000 <= seen[8082] <= 13500, seen
        return {"after_ms":seen, "peer_stale_after_writer_fresh":stale_peer}
    emit("cache-two-instances", {"both_subscribed":await exercise(1100, True),
                                  "missed_notification":await exercise(1200, False)})


async def main():
    async with client() as session:
        token = (await accounts(session, 1))[0]
        seed()
        await flow(session, token)
        await cache(session, token)


if __name__ == "__main__":
    asyncio.run(main())
