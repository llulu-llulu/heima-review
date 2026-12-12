"""Check the local Compose demo with its seed data and Mock provider (Python 3)."""
import json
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


def main():
    for _ in range(3):
        shop = call("/shop/1")
        assert shop["name"] == "103茶餐厅"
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
    empty = call("/ai/shop/ask", {"question": "火星基地的优惠券"}, token)
    assert empty["needMoreInfo"] and not empty.get("references")
    print("OK: shop lookup, login, evidence ranking and empty retrieval")


if __name__ == "__main__":
    main()
