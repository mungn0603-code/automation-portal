"""Static Nginx contract checks; no Nginx, Docker, network or DB execution.

Multipart baseline inspected in origin/main f9b581de:
apps/api/src/main/resources/application.yaml: file 10MB, request 11MB.
Spring DataSize MB and Nginx size suffix m use 1024**2 bytes, not SI 1,000,000.
The edge limit follows the WHOLE request (including multipart framing), not the
individual file limit; Spring continues enforcing the per-file 10MB limit.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[2]


class NginxConfigTests(unittest.TestCase):
    def setUp(self):
        text = (ROOT / "apps/web/nginx.conf").read_text(encoding="utf-8")
        self.config = re.sub(r"(?m)#.*$", "", text)
        match = re.search(r"location\s+~\s+(\^/api\(\?:/\|\$\))\s*\{([^{}]*)\}",
                          self.config)
        self.assertIsNotNone(match, "Expected the existing API-only regex location")
        self.api = match.group(2)
        self.route = re.compile(match.group(1))
        self.outside_api = self.config[:match.start()] + self.config[match.end():]

    def test_upload_limit_is_scoped_only_to_api(self):
        directives = re.findall(r"\bclient_max_body_size\s+([^;]+);", self.config)
        self.assertEqual(directives, ["11m"])
        self.assertRegex(self.api, r"\bclient_max_body_size\s+11m;")
        self.assertNotIn("client_max_body_size", self.outside_api)
        for path in ("/api", "/api/auth/me", "/api/courses/imports"):
            self.assertIsNotNone(self.route.match(path))
        for path in ("/apix", "/login", "/assets/app.js", "/healthz"):
            self.assertIsNone(self.route.match(path))

    def test_limit_matches_backend_whole_request_in_binary_bytes(self):
        raw = re.search(r"\bclient_max_body_size\s+(\d+)([kKmM]?);", self.api)
        self.assertIsNotNone(raw)
        factors = {"": 1, "k": 1024, "m": 1024**2}
        edge_bytes = int(raw.group(1)) * factors[raw.group(2).lower()]
        self.assertEqual(edge_bytes, 11 * 1024**2)  # 11MB max-request-size.
        self.assertEqual(edge_bytes - 10 * 1024**2, 1024**2)  # File + framing budget.
        self.assertNotEqual(edge_bytes, 11_000_000)  # Do not use decimal MB.

    def test_proxy_headers_cookies_and_timeouts_are_preserved(self):
        for directive in (
            "set $api_upstream api:8080;",
            "proxy_pass http://$api_upstream$request_uri;",
            "proxy_http_version 1.1;",
            "proxy_set_header Host $http_host;",
            "proxy_set_header Origin $http_origin;",
            "proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;",
            "proxy_set_header X-Forwarded-Proto $scheme;",
            "proxy_connect_timeout 5s;", "proxy_read_timeout 60s;",
            "proxy_intercept_errors off;",
        ):
            with self.subTest(directive=directive):
                self.assertIn(directive, self.api)
        self.assertNotRegex(self.config, r"\bproxy_(?:hide_header\s+Set-Cookie|cookie_\w+)")
        self.assertNotRegex(self.config, r"proxy_set_header\s+Cookie\b")

    def test_static_health_and_spa_fallback_remain_outside_api(self):
        for directive in (
            'location /assets/ { try_files $uri =404; }',
            'location / { try_files $uri $uri/ /index.html; }',
            'location = /healthz {', 'alias /usr/share/nginx/healthz;',
        ):
            with self.subTest(directive=directive):
                self.assertIn(directive, self.outside_api)


if __name__ == "__main__":
    unittest.main()
