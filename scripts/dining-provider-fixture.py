"""Deterministic Model Studio HTTP fixture for the disposable Compose check only."""
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Provider(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.headers.get("Authorization") != "Bearer local-functional-check":
            self.send_error(401)
            return
        if self.path.endswith("/embeddings"):
            assert body["model"] == "text-embedding-v3" and body["dimensions"] == 1024
            payload = {"data": [{"embedding": [1.0] + [0.0] * 1023}]}
        elif self.path.endswith("/reranks"):
            assert body["model"] == "qwen3-rerank"
            payload = {"results": [{"index": i} for i in range(body["top_n"])]}
        elif self.path.endswith("/chat/completions"):
            last = body["messages"][-1]
            if last["role"] == "tool":
                message = {"role": "assistant", "content": last["content"]}
            else:
                text = last["content"]
                name, args = "searchKnowledge", {"query": "取消政策"}
                if text.startswith("order "):
                    name, args = "queryMyOrder", {"orderId": text.split()[1]}
                if text.startswith("book "):
                    name, args = "prepareReservation", {"slot": text.split()[1], "guests": 2}
                if text == "slots":
                    name, args = "queryShop", {}
                assert any(t["function"]["name"] == name for t in body["tools"])
                message = {"role": "assistant", "tool_calls": [{"type": "function", "id": "call_fixture",
                           "function": {"name": name, "arguments": json.dumps(args, ensure_ascii=False)}}]}
            payload = {"choices": [{"message": message}]}
        else:
            self.send_error(404)
            return
        data = json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json;charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8123), Provider).serve_forever()
