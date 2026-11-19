"""Synthetic HTTP contract fixture for proxy tests. Not Spring/auth/NLP E2E.

No persistent storage, credentials, personal data or request/access logs.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from http.cookies import SimpleCookie
import json
import secrets
from urllib.parse import urlsplit, parse_qs

SESSION = secrets.token_hex(24)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    def log_message(self, *_):
        pass
    def send(self, status, body=b"", headers=()):
        self.send_response(status)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def handle_request(self):
        n = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(n) if n else b""
        path = urlsplit(self.path)
        if path.path == "/api/auth/test-login":
            self.send(200, b'{"ok":true}', [("Content-Type", "application/json"), ("Set-Cookie", "JSESSIONID=" + SESSION + "; Path=/; HttpOnly; SameSite=Lax; Secure")])
        elif path.path == "/api/auth/logout":
            self.send(204, headers=[("Set-Cookie", "JSESSIONID=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax; Secure")])
        elif path.path == "/api/auth/me":
            jar = SimpleCookie(self.headers.get("Cookie", ""))
            ok = "JSESSIONID" in jar and jar["JSESSIONID"].value == SESSION
            self.send(200 if ok else 401, b'{"code":"OK"}' if ok else b'{"code":"UNAUTHENTICATED"}', [("Content-Type", "application/json")])
        elif path.path == "/api/location":
            case = parse_qs(path.query).get("case", ["relative"])[0]
            host = self.headers.get("Host", "")
            locations = {
                "relative": "/api/items/1?x=2#part", "absolute": "http://api:8080/api/items/1?x=2",
                "public": "http://" + host + "/api/items/1", "already": "/portal/api/items/1",
                "prefixed_absolute": "http://api:8080/portal/api/items/1", "external": "https://unrelated.invalid/api/items/1",
                "scheme_relative": "//unrelated.invalid/api/items/1", "nonapi": "/other/items/1",
                "lookalike": "http://api:8080.unrelated.invalid/api/items/1",
            }
            self.send(201, headers=[("Location", locations[case])])
        elif path.path == "/api/documents/fixture/file":
            pdf = b"%PDF-1.4\nsynthetic-proxy-only\n%%EOF\n"
            if self.headers.get("Range") == "bytes=0-3":
                self.send(206, pdf[:4], [("Content-Type", "application/pdf"), ("Content-Range", f"bytes 0-3/{len(pdf)}")])
            else:
                self.send(200, pdf, [("Content-Type", "application/pdf")])
        elif path.path == "/api/echo":
            result = {"method": self.command, "path": self.path, "body": body.decode("utf-8"), "host": self.headers.get("Host"),
                      "proto": self.headers.get("X-Forwarded-Proto"), "forwarded_host": self.headers.get("X-Forwarded-Host"),
                      "port": self.headers.get("X-Forwarded-Port"), "prefix": self.headers.get("X-Forwarded-Prefix"),
                      "forwarded": self.headers.get("Forwarded"), "for": self.headers.get("X-Forwarded-For"),
                      "origin": self.headers.get("Origin"), "content_type": self.headers.get("Content-Type")}
            self.send(200, json.dumps(result).encode(), [("Content-Type", "application/json")])
        else:
            self.send(404, b'{"code":"NOT_FOUND"}', [("Content-Type", "application/json")])
    do_GET = do_POST = do_PUT = do_PATCH = do_DELETE = handle_request


if __name__ == "__main__":
    ThreadingHTTPServer(("0.0.0.0", 8080), Handler).serve_forever()
