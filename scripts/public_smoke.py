"""Check the isolated public demo on loopback. No credentials or persistent writes."""
import argparse
import json
from html.parser import HTMLParser
from http.client import HTTPConnection
from urllib.parse import urljoin, urlsplit


ASK = "/api/ai/shop/ask"
RECOMMEND = "/api/ai/agent/recommend-shop"
PRIVATE_FIELDS = {
    "userid", "username", "phone", "mobile", "email", "password", "token",
    "authorization", "sessionid", "apikey", "secret", "openid", "unionid",
}


def check(condition, message):
    if not condition:
        raise AssertionError(message)


def check_public_fields(value):
    if isinstance(value, dict):
        for key, child in value.items():
            check(key.lower().replace("_", "") not in PRIVATE_FIELDS,
                  f"Private field in public response: {key}")
            check_public_fields(child)
    elif isinstance(value, list):
        for child in value:
            check_public_fields(child)


class Demo:
    def __init__(self, port):
        self.port = port

    def request(self, path, payload=None, status=200):
        # Direct loopback connections ignore proxy settings and never follow redirects.
        connection = HTTPConnection("127.0.0.1", self.port, timeout=10)
        try:
            if payload is None:
                connection.request("GET", path)
            else:
                check(path in (ASK, RECOMMEND), "Only public queries may use POST")
                body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                connection.request("POST", path, body, {"Content-Type": "application/json"})
            with connection.getresponse() as response:
                check(response.status == status, f"{path}: expected {status}, got {response.status}")
                check("Set-Cookie" not in response.headers, f"{path}: unexpected session cookie")
                return response.headers, response.read()
        finally:
            connection.close()

    def api(self, path, payload=None):
        headers, body = self.request(path, payload)
        check(headers.get_content_type() == "application/json", f"{path}: expected JSON")
        result = json.loads(body)
        check_public_fields(result)
        check(result.get("success") is True and result.get("data"), f"{path}: missing data")
        return result["data"]


def local_asset(source):
    parsed = urlsplit(source)
    check(not parsed.scheme and not parsed.netloc, "Demo assets must be local")
    path = urljoin("/", parsed.path)
    check(path.startswith(("/css/", "/js/", "/imgs/")), f"Unexpected asset: {path}")
    return path


class Page(HTMLParser):
    def __init__(self):
        super().__init__()
        self.mode = None
        self.assets = set()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        if tag == "meta" and attrs.get("name") == "hmdp-mode":
            self.mode = attrs.get("content")
        if tag in ("script", "img") and attrs.get("src"):
            self.assets.add(local_asset(attrs["src"]))
        if tag == "link" and attrs.get("rel") in ("stylesheet", "preload"):
            self.assets.add(local_asset(attrs["href"]))


def check_pages(demo):
    assets = set()
    for path in ("/", "/ai.html", "/blog-detail.html", "/shop-list.html", "/shop-detail.html"):
        headers, body = demo.request(path)
        check(headers.get_content_type() == "text/html", f"{path}: expected HTML")
        check(headers.get("Content-Security-Policy"), f"{path}: missing CSP")
        check(headers.get("X-Content-Type-Options") == "nosniff", f"{path}: missing nosniff")
        page = Page()
        page.feed(body.decode("utf-8"))
        check(page.mode == "public-demo", f"{path}: public mode not enabled")
        check({"/js/public-demo.js", "/css/public-demo.css"} <= page.assets,
              f"{path}: missing public UI resources")
        assets.update(page.assets)
    return assets


def check_catalog(demo, assets):
    types = demo.api("/api/shop-type/list")
    check(any(t["id"] == 1 for t in types), "Missing food category")
    category = "/api/shop/of/type?typeId=1&current=1"
    nearby = demo.api(category + "&x=120.15&y=30.33")
    distances = [s["distance"] for s in nearby]
    check(distances == sorted(distances) and min(distances) >= 0, "Invalid distance ordering")
    shops = demo.api(category)
    check(all("distance" not in s for s in shops), "Previous visit affected shared catalog")
    check(all(s["typeId"] == 1 for s in shops), "Incorrect category filter")
    matches = demo.api("/api/shop/of/name?name=103")
    shop = demo.api("/api/shop/1")
    check(shop["name"] == "103茶餐厅" and any(s["id"] == shop["id"] for s in matches),
          "Shop lookup and name search disagree")
    notes = demo.api("/api/blog/hot?current=1")
    check({4, 5, 6} <= {note["id"] for note in notes}, "Missing featured notes")
    vouchers = demo.api("/api/voucher/list/1")
    check(any(v["id"] == 1 and v["shopId"] == 1 for v in vouchers), "Missing sample voucher")
    for row in shops + matches + [shop] + notes:
        for image in (row.get("images") or "").split(","):
            if image.strip():
                assets.add(local_asset(image.strip()))
    for path in sorted(assets):
        headers, body = demo.request(path)
        mime = headers.get_content_type()
        if path.startswith("/imgs/"):
            valid = mime.startswith("image/")
        elif path.startswith("/css/"):
            valid = mime == "text/css"
        else:
            valid = mime in ("text/javascript", "application/javascript")
        check(body and valid, f"{path}: empty or unexpected asset type {mime}")


def check_queries(demo):
    for question, reference, excerpt in (
        ("103茶餐厅的营业时间是几点？", "shop:1", "10:00-22:00"),
        ("103茶餐厅的代金券怎么用？", "voucher:1", "仅限堂食"),
    ):
        answer = demo.api(ASK, {"question": question, "limit": 5})
        check(answer["references"][0] == reference and excerpt in answer["evidence"][reference],
              f"Expected source and excerpt for {reference}")
    empty = demo.api(ASK, {"question": "火星基地的优惠券"})
    check(empty["needMoreInfo"] is True and not empty.get("references"), "Unexpected evidence")
    result = demo.api(RECOMMEND, {"query": "周末和朋友聚餐", "maxCandidates": 5})
    check(1 <= len(result["recommendedShops"]) <= 5, "Unexpected recommendation count")
    check(all(shop["typeId"] == 1 for shop in result["recommendedShops"]), "Non-food result for dinner")
    demo.request(ASK, {"question": "茶" * 301}, status=400)
    demo.request(RECOMMEND, {"query": "聚餐", "maxCandidates": 21}, status=400)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=18083, help="local demo port (default 18083)")
    args = parser.parse_args()
    if not 1 <= args.port <= 65535:
        parser.error("port must be between 1 and 65535")
    demo = Demo(args.port)
    demo.request("/healthz")
    assets = check_pages(demo)
    check_catalog(demo, assets)
    print(f"OK: five demo pages, {len(assets)} local assets and anonymous catalog")
    for path in ("/login.html", "/info.html", "/blog-edit.html", "/api/user/me",
                 "/api/shop/geo/load", "/api/voucher-order/seckill/1", "/api/ai/llm/chat"):
        demo.request(path, status=404)
    for path in (ASK, RECOMMEND):
        demo.request(path, status=405)
    print("OK: private routes unavailable, public queries require POST")
    check_queries(demo)
    print("OK: evidence ranking, empty result, recommendations and input bounds")


if __name__ == "__main__":
    main()
