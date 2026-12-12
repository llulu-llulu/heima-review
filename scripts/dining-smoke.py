"""Functional check against the disposable Compose stack started by dining-check.yml."""
import argparse
from datetime import datetime
import json
import os
import subprocess
import time
import uuid
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

BASE = "http://localhost:" + os.getenv("DINING_TEST_PORT", "8080")
API = BASE + "/api/"


def request(path, token="", body=None, method=None):
    data = None if body is None else json.dumps(body).encode()
    req = Request(API + path, data=data, method=method, headers={
        "Content-Type": "application/json", "authorization": token})
    with urlopen(req, timeout=20) as response:
        return json.load(response)


def ok(response):
    assert response.get("success"), response.get("errorMsg", "request failed")
    return response.get("data")


def until(check, message, timeout=90):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        result = check()
        if result:
            return result
        time.sleep(1)
    raise AssertionError(message)


def login(phone):
    ok(request("user/code?" + urlencode({"phone": phone}), method="POST"))
    code = subprocess.check_output(["docker", "compose", "exec", "-T", "redis",
                                    "redis-cli", "--raw", "GET", "login:code:" + phone], text=True).strip()
    return ok(request("user/login", body={"phone": phone, "code": code}))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--browser", action="store_true", help="Also exercise the order history in Chromium")
    args = parser.parse_args()
    with urlopen(BASE + "/dining.html", timeout=10) as page:
        assert "门店点餐" in page.read().decode()
    for endpoint in ("dining/shops/1/menu", "dining/orders"):
        try:
            request(endpoint)
        except HTTPError as exc:
            assert exc.code == 401
        else:
            raise AssertionError(endpoint + " should require login")
    user, other = login("13800007801"), login("13800007802")
    assert ok(request("dining/shops/1/menu", user))
    form = {"requestId": str(uuid.uuid4()), "shopId": 1, "mode": "DELIVERY", "destination": "演示地址",
            "items": [{"skuId": 101, "quantity": 2}, {"skuId": 102, "quantity": 1}]}
    order = ok(request("dining/orders", user, form))
    path = "dining/orders/" + order["id"]
    assert order["total_cents"] == 5800
    assert ok(request("dining/orders", user, form))["id"] == order["id"]
    assert not request("dining/orders", user, dict(form, destination="另一地址"))["success"]
    until(lambda: ok(request(path, user))["status"] == "PENDING_PAYMENT", "RocketMQ order creation timed out")
    assert not request(path, other)["success"]

    def chat(prompt, token=user):
        return ok(request("dining/support/chat", token, {"shopId": 1, "sessionId": "lunch", "question": prompt}))

    assert json.loads(chat("order " + order["id"])["answer"])["id"] == order["id"]
    assert "error" in json.loads(chat("order " + order["id"], other)["answer"])
    for _ in range(2):
        ok(request(path + "/cancel", user, method="POST"))
    assert ok(request(path, user))["status"] == "CANCELLED"
    assert not request(path + "/pay", user, method="POST")["success"]

    def stock_snapshot():
        return subprocess.check_output(["docker","compose","exec","-T","mysql","sh","-c",
            'mysql -u root -p"$MYSQL_ROOT_PASSWORD" -N "$MYSQL_DATABASE" -e "SELECT stock FROM dining_sku WHERE id IN (101,102) ORDER BY id"'],
            stderr=subprocess.DEVNULL, text=True).split()
    assert stock_snapshot() == ["100", "80"], "cancellation must restore both SKUs"
    over = dict(form, requestId=str(uuid.uuid4()), items=[{"skuId":101,"quantity":1},{"skuId":102,"quantity":81}])
    rejected = ok(request("dining/orders", user, over))
    assert rejected["status"] == "REJECTED"
    assert stock_snapshot() == ["100", "80"], "partial reservation after rejection"

    first = ok(request("dining/orders?limit=1", user))
    assert first["nextCursor"] == first["orders"][0]["id"]
    next_page = "dining/orders?" + urlencode({"limit": 1, "cursor": first["nextCursor"]})
    second = ok(request(next_page, user))
    assert not second.get("nextCursor")
    assert {row["id"] for row in first["orders"] + second["orders"]} == {order["id"], rejected["id"]}
    assert not request(next_page, other)["success"]
    assert not ok(request("dining/orders", other))["orders"]
    cancelled = ok(request("dining/orders?status=CANCELLED", user))["orders"]
    assert len(cancelled) == 1 and cancelled[0]["id"] == order["id"]
    assert "destination" not in cancelled[0] and cancelled[0]["mode"] == "DELIVERY"
    assert cancelled[0]["items"] == order["items"] and cancelled[0]["total_cents"] == 5800

    query = "dining/support/search?" + urlencode({"shopId": 1, "query": "取消政策"})
    until(lambda: ok(request(query, user))["strategy"] == "bm25+dense+rrf+rerank", "Qdrant index not ready")
    assert chat("取消政策")["references"]
    price = chat("番茄鸡蛋饭多少钱？")
    assert price["answer"] == "番茄鸡蛋饭售价 18 元。" and len(price["references"]) == 1
    slot = json.loads(chat("slots")["answer"])["slots"][0]["slot"]
    reply = chat("book " + slot)
    proposal = reply["pendingReservations"][0]
    expected_day = "星期" + "一二三四五六日"[datetime.fromisoformat(slot).weekday()]
    assert all(s in reply["answer"] for s in ("待确认", slot.replace("T", " "), expected_day, "2 人", "尚未占座"))
    assert proposal["token"] not in reply["answer"]
    confirm = "dining/support/reservations/" + proposal["token"] + "/confirm"
    assert not request(confirm, other, method="POST")["success"]
    booking = ok(request(confirm, user, method="POST"))
    assert ok(request(confirm, user, method="POST"))["id"] == booking["id"]
    print("Dining HTTP, RocketMQ, MySQL, Redis, Qdrant and model-API fixture checks passed.")
    if args.browser:
        from dining_browser import check_history

        check_history(BASE, login("13800007803"))


if __name__ == "__main__":
    main()
