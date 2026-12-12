"""Check the local Compose demo with its seed data and Mock provider (Python 3)."""
import argparse
import json
import time
import subprocess
from urllib.error import HTTPError
from urllib.request import Request, urlopen

PHONE = "13800000000"
PORT = subprocess.check_output(["docker", "compose", "port", "web", "80"], text=True).strip().rsplit(":", 1)[1]
BASE = f"http://127.0.0.1:{PORT}/api"


def call(path, data=None, token=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["authorization"] = token
    body = json.dumps(data).encode() if data is not None else None
    with urlopen(Request(BASE + path, body, headers), timeout=15) as response:
        result = json.load(response)
    if not result.get("success"):
        raise RuntimeError(result.get("errorMsg", "API rejected request"))
    return result.get("data")


def check_order(token):
    # Run only in a disposable environment. This creates a voucher and a real order.
    voucher = call("/voucher/seckill", {
        "shopId": 1, "title": "CI 秒杀测试", "payValue": 100, "actualValue": 200,
        "type": 1, "stock": 2, "beginTime": "2020-01-01T00:00:00", "endTime": "2037-12-31T00:00:00",
    }, token)
    assert isinstance(voucher, int)
    path = f"/voucher-order/seckill/{voucher}"
    order = call(path, {}, token)
    try:
        call(path, {}, token)
    except RuntimeError as error:
        assert "不允许重复下单" in str(error)
    else:
        raise AssertionError("Duplicate order was accepted")
    sql = (f"SELECT id, stock FROM tb_voucher_order JOIN tb_seckill_voucher USING(voucher_id) "
           f"WHERE voucher_id={voucher}")
    for _ in range(25):
        rows = subprocess.check_output([
            "docker", "compose", "exec", "-T", "mysql", "sh", "-c",
            'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" -BN "$MYSQL_DATABASE" -e "$1"', "sh", sql,
        ], text=True).split()
        if rows:
            assert rows == [str(order), "1"], "Order ID, uniqueness or inventory mismatch"
            print("OK: duplicate rejected, one matching order committed, stock decreased once")
            return
        time.sleep(0.4)
    raise AssertionError("Accepted order did not reach MySQL")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--order", action="store_true", help="create a voucher and order in a disposable demo")
    args = parser.parse_args()
    for _ in range(3):
        shop = call("/shop/1")
        assert shop["name"] == "103茶餐厅"
    notes = call("/blog/hot?current=1")
    assert {4, 5}.issubset({note["id"] for note in notes}), "Missing featured notes in public feed"
    assert all(note["isLike"] is False for note in notes), "Anonymous feed has personalized likes"
    print("OK: featured notes visible to guests without a login token")
    question = {"question": "103茶餐厅的营业时间是几点？"}
    try:
        call("/ai/shop/ask", question)
    except HTTPError as error:
        if error.code != 401:
            raise
    else:
        raise AssertionError("Anonymous AI request was accepted")
    call("/user/code?phone=" + PHONE, {})
    code = subprocess.check_output(
        ["docker", "compose", "exec", "-T", "redis", "redis-cli", "--raw", "GET", "login:code:" + PHONE],
        text=True,
    ).strip()
    assert len(code) == 6 and code.isdigit()
    token = call("/user/login", {"phone": PHONE, "code": code})
    answer = call("/ai/shop/ask", question, token)
    assert answer["references"][0] == "shop:1" and not answer["needMoreInfo"]
    assert "10:00-22:00" in answer["evidence"]["shop:1"]
    rules = call("/ai/shop/ask", {"question": "103茶餐厅的代金券怎么用？", "limit": 1}, token)
    assert rules["references"] == ["voucher:1"] and "仅限堂食" in rules["evidence"]["voucher:1"]
    empty = call("/ai/shop/ask", {"question": "火星基地的优惠券"}, token)
    assert empty["needMoreInfo"] and not empty.get("references")
    print("OK: shop lookup, login, evidence ranking and empty retrieval")
    if args.order:
        check_order(token)


if __name__ == "__main__":
    main()
