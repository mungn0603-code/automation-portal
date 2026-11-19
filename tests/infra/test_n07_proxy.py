"""N07 static tests: Compose config only; no Docker resources, DB or models."""
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("n07_render", ROOT / "infra/proxy/render_n07.py")
n07 = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(n07)

class N07Tests(unittest.TestCase):
    def edge(self, base="/portal"):
        return n07.edge_config(base, "portal.test", 28443, "web:8080")
    def web(self):
        return n07.web_config((ROOT / "apps/web/nginx.conf").read_text(encoding="utf-8"), "/portal", "portal.test", 28443, "10.254.237.2")
    def test_base_normalization(self):
        for raw, expected in [("/", ""), ("/portal", "/portal"), ("/portal/", "/portal"), ("/a/b/", "/a/b")]:
            self.assertEqual(n07.base_path(raw), expected)
        for raw in ["", "portal", "//", "/a//b", "/..", "/a/../b", "/a%2fb", "/a?b", "/a#b", "/a;b", "/$x", "/a\nb"]:
            with self.subTest(raw=raw), self.assertRaises(ValueError): n07.base_path(raw)
    def test_host_upstream_and_port_injection_refused(self):
        for host in ["evil.test;", "x\n", "x:443", "x/y", "x..y", "-x.test", "x-.test", "x$y"]:
            with self.subTest(host=host), self.assertRaises(ValueError): n07.authority(host, 443)
        for port in [0, 65536, True, "443"]:
            with self.subTest(port=port), self.assertRaises(ValueError): n07.authority("portal.test", port)
        for host in ["http://web:8080", "web:0", "web:65536", "web:8080/$uri", "web:8080;"]:
            with self.subTest(host=host), self.assertRaises(ValueError): n07.upstream(host)
    def test_query_body_preservation_and_308(self):
        c = self.edge()
        for text in ["~^/portal(?<n07_suffix>/.*)$ $n07_suffix;", "proxy_pass http://$n07_web$n07_uri;", "location = /portal { return 308 https://portal.test:28443/portal/$is_args$args; }", "location / { return 404; }"]:
            self.assertIn(text, c)
        self.assertNotIn("rewrite ", c)
        self.assertNotIn("proxy_method", c)
        self.assertNotIn("proxy_pass_request_body off", c)
    def test_readonly_runtime_all_temp_paths_use_tmp(self):
        for kind in ["client_body", "proxy", "fastcgi", "uwsgi", "scgi"]:
            self.assertIn(kind + "_temp_path /tmp/", self.edge())

    def test_base_path_environment_is_validated(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = ["n07", "--component", "edge", "--public-host", "portal.test", "--output-dir", tmp]
            with patch.dict(os.environ, {"BASE_PATH": "/team/"}), patch("sys.argv", args):
                n07.main()
            self.assertIn("location /team/", Path(tmp, "edge.conf").read_text(encoding="utf-8"))
        with tempfile.TemporaryDirectory() as tmp:
            args[-1] = tmp
            with patch.dict(os.environ, {"BASE_PATH": "/../bad"}), patch("sys.argv", args), self.assertRaises(SystemExit):
                n07.main()
            self.assertFalse(Path(tmp, "edge.conf").exists())

    def test_rendered_compose_web_mount_default_and_n07(self):
        import test_nlp_compose_config as compose
        case = compose.ComposeTests("test_optional_profile_and_baseline")
        case.setUp()
        default = case.parse(ci=True)
        mounts = [v for v in default["web"]["volumes"] if v["target"] == "/etc/nginx/nginx.conf"]
        self.assertEqual(len(mounts), 1)
        self.assertEqual(Path(mounts[0]["source"]).resolve(), (ROOT / "apps/web/nginx.conf").resolve())
        self.assertTrue(mounts[0]["read_only"])
        compose.assert_bind_no_create(self, mounts[0], ROOT / "infra/compose/application.yaml", "web", compose.bind_creation_encoding())
        custom = "C:/__AX_STATIC_ONLY__/n07/web.conf" if os.name == "nt" else "/__AX_STATIC_ONLY__/n07/web.conf"
        case.env["WEB_NGINX_CONFIG"] = custom
        full = case.parse(ci=True, overlay=True, profile=True)
        mount = next(v for v in full["web"]["volumes"] if v["target"] == "/etc/nginx/nginx.conf")
        self.assertEqual(mount["source"], custom)
        self.assertEqual(set(full), {"db", "api", "web", "nlp"})
        self.assertFalse(full["db"].get("ports"))
        for service in full.values(): self.assertEqual(service["restart"], "unless-stopped")

    def test_compose_build_base_defaults_and_keeps_other_services_unchanged(self):
        import test_nlp_compose_config as compose
        case = compose.ComposeTests("test_optional_profile_and_baseline")
        case.setUp()
        case.env.pop("BASE_PATH", None)
        baseline = case.parse(ci=True)
        for supplied, expected in [(None, "/"), ("/", "/"), ("/portal/", "/portal/")]:
            with self.subTest(base=supplied):
                case.env.pop("BASE_PATH", None)
                if supplied is not None:
                    case.env["BASE_PATH"] = supplied
                services = case.parse(ci=True)
                self.assertEqual(services["web"]["build"]["args"]["BASE_PATH"], expected)
                self.assertNotIn("BASE_PATH", services["web"].get("environment", {}))
                for name in ("db", "api"):
                    self.assertEqual(services[name], baseline[name])
                config = self.edge(expected)
                prefix = expected.rstrip("/")
                self.assertIn('proxy_set_header X-Forwarded-Prefix "' + prefix + '";', config)
                if prefix:
                    self.assertIn("location " + expected + " {", config)
                else:
                    self.assertIn("default $request_uri;", config)

    def test_docker_build_base_is_scoped_to_builder_and_used_by_vite(self):
        dockerfile = (ROOT / "apps/web/Dockerfile").read_text(encoding="utf-8")
        builder, runtime = dockerfile.split("FROM nginx:stable-alpine AS runtime", 1)
        self.assertIn("ARG BASE_PATH=/", builder)
        self.assertIn('RUN BASE_PATH="${BASE_PATH}" npm run build', builder)
        self.assertLess(builder.index("ARG BASE_PATH=/"), builder.index("npm run build"))
        self.assertNotIn("BASE_PATH", runtime)
        self.assertIn("COPY --from=build /workspace/dist/ /usr/share/nginx/html/", runtime)

    def test_unspecified_base_preserves_root(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = ["n07", "--component", "edge", "--public-host", "portal.test", "--output-dir", tmp]
            env = {k: v for k, v in os.environ.items() if k != "BASE_PATH"}
            with patch.dict(os.environ, env, clear=True), patch("sys.argv", args):
                n07.main()
            config = Path(tmp, "edge.conf").read_text(encoding="utf-8")
            self.assertIn("default $request_uri;", config)
            self.assertIn("proxy_cookie_path ~^/$ /;", config)
            self.assertNotIn("location /portal/", config)
            self.assertIn('proxy_set_header X-Forwarded-Prefix "";', config)

    def test_cli_base_overrides_environment(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = ["n07", "--component", "edge", "--public-host", "portal.test", "--base-path", "/", "--output-dir", tmp]
            with patch.dict(os.environ, {"BASE_PATH": "/portal"}), patch("sys.argv", args):
                n07.main()
            self.assertIn("default $request_uri;", Path(tmp, "edge.conf").read_text(encoding="utf-8"))

    def test_valid_base_tokens_are_not_recursively_substituted(self):
        base = "/PORT/BASE/HOST/COMMON"
        config = self.edge(base)
        self.assertTrue("location " + base + "/ {" in config, "Valid path must not be reinterpreted as template tokens")
        self.assertTrue("proxy_cookie_path ~^/$ " + base + ";" in config, "Cookie path must preserve literal segments")
        self.assertTrue("https://portal.test:28443" + base + "$1;" in config, "Location prefix must preserve literal segments")
        original = (ROOT / "apps/web/nginx.conf").read_text(encoding="utf-8")
        web = n07.web_config(original, base, "portal.test", 28443, "10.254.237.2")
        self.assertTrue('"' + base + '" 1;' in web)

    def test_root_has_no_normalization_loop(self):
        c = self.edge("/")
        self.assertIn("default $request_uri;", c)
        self.assertNotIn("location = /", c)
        self.assertIn("proxy_cookie_path ~^/$ /;", c)
        self.assertNotIn("https://portal.test:28443//$1", c)
    def test_forwarding_families_reset_and_host_validated(self):
        c = self.edge()
        for text in ['proxy_set_header Forwarded "";', 'proxy_set_header X-Forwarded-For $remote_addr;', 'proxy_set_header X-Forwarded-Proto https;', 'proxy_set_header X-Forwarded-Host portal.test:28443;', 'proxy_set_header X-Forwarded-Port 28443;', 'proxy_set_header X-Forwarded-Prefix "/portal";', 'if ($http_host != "portal.test:28443") { return 421; }']:
            self.assertIn(text, c)
        self.assertNotIn("$http_x_forwarded_proto", c)
    def test_cookie_exact_path_and_flags(self):
        c = self.edge()
        self.assertIn("proxy_cookie_path ~^/$ /portal;", c)
        self.assertIn("proxy_cookie_flags JSESSIONID secure httponly samesite=lax;", c)
        self.assertNotIn("proxy_hide_header Set-Cookie", c)
    def test_locations_only_api_known_authorities(self):
        c = self.edge()
        self.assertIn(r"proxy_redirect ~^(/api(?:[/?\#].*)?)$ https://portal.test:28443/portal$1;", c)
        self.assertIn(r"(?:api:8080|web:8080|portal\.test:28443)", c)
        self.assertNotIn("~^https?://.*", c)
    def test_trusted_web_peer_and_metadata(self):
        c = self.web()
        self.assertIn("allow 10.254.237.2;\n        deny all;", c)
        self.assertIn("allow 127.0.0.1;", c)
        for f in ["proto", "host", "fhost", "port", "prefix"]:
            self.assertIn("if ($n07_" + f + "_ok = 0) { return 400; }", c)
        self.assertIn("proxy_set_header X-Forwarded-Proto https;", c)
        self.assertNotIn("proxy_set_header X-Forwarded-Proto $scheme;", c)
        self.assertIn("proxy_redirect off;", c)
        for peer in ["127.0.0.1", "0.0.0.0", "224.0.0.1", "10.0.0.0/8", "::1", "proxy"]:
            with self.subTest(peer=peer), self.assertRaises(ValueError):
                n07.web_config((ROOT / "apps/web/nginx.conf").read_text(encoding="utf-8"), "/portal", "portal.test", 443, peer)
    def test_healthz_uses_access_checked_static_content(self):
        original = (ROOT / "apps/web/nginx.conf").read_text(encoding="utf-8")
        for base in ("/", "/portal/"):
            with self.subTest(base=base):
                config = n07.web_config(original, base, "portal.test", 443, "10.254.237.2")
                health = config.split("        location = /healthz {", 1)[1].split("}", 1)[0]
                # rewrite-phase return bypasses allow/deny, regardless of text order.
                self.assertNotRegex(health, r"\b(?:return|rewrite)\b")
                self.assertIn("allow 127.0.0.1;", health)
                self.assertIn("allow 10.254.237.2;", health)
                self.assertIn("deny all;", health)
                self.assertIn("alias /usr/share/nginx/healthz;", health)
                self.assertIn("default_type text/plain;", health)
                self.assertNotIn("/usr/share/nginx/html", health)

    def test_healthz_payload_is_packaged_outside_spa_root(self):
        self.assertEqual((ROOT / "apps/web/healthz").read_bytes(), b"ok\n")
        attributes = (ROOT / ".gitattributes").read_text(encoding="utf-8")
        self.assertIn("/apps/web/healthz text eol=lf", attributes)
        dockerfile = (ROOT / "apps/web/Dockerfile").read_text(encoding="utf-8")
        runtime = dockerfile.split("FROM nginx:stable-alpine AS runtime", 1)[1]
        self.assertIn("COPY healthz /usr/share/nginx/healthz", runtime)
        self.assertLess(runtime.index("COPY healthz "), runtime.index("USER 101:101"))

    def test_web_preserves_n01(self):
        c = self.web()
        for text in ["proxy_pass http://$api_upstream$request_uri;", "proxy_set_header Origin $http_origin;", "client_max_body_size 11m;", "proxy_read_timeout 60s;", "proxy_intercept_errors off;", "location /assets/ { try_files $uri =404; }", "location / { try_files $uri $uri/ /index.html; }", "location = /healthz"]:
            self.assertIn(text, c)
        self.assertEqual(c.count("client_max_body_size"), 1)
    def test_changed_template_refused(self):
        with self.assertRaisesRegex(ValueError, "web-template"):
            n07.web_config("http {}", "/portal", "portal.test", 443, "10.0.0.2")
    def test_external_output_no_overwrite(self):
        with tempfile.TemporaryDirectory() as tmp:
            args = ["n07", "--component", "edge", "--public-host", "portal.test", "--output-dir", tmp]
            with patch("sys.argv", args): n07.main()
            before = Path(tmp, "edge.conf").read_bytes()
            with patch("sys.argv", args), self.assertRaises(SystemExit): n07.main()
            self.assertEqual(Path(tmp, "edge.conf").read_bytes(), before)
            with patch("sys.argv", args[:-1] + [str(ROOT / "not-created-n07")]), self.assertRaises(SystemExit): n07.main()
            self.assertFalse((ROOT / "not-created-n07").exists())
    def test_app_overlay_and_separate_proxy(self):
        c = (ROOT / "infra/compose/application.yaml").read_text(encoding="utf-8")
        self.assertIn("${WEB_NGINX_CONFIG:-./apps/web/nginx.conf}", c)
        self.assertIn("target: /etc/nginx/nginx.conf", c)
        edge = (ROOT / "infra/proxy/edge-compose.yaml").read_text(encoding="utf-8")
        for text in ["external: true", "pull_policy: never", "restart: unless-stopped"]: self.assertIn(text, edge)
        self.assertNotIn("build:", edge)
        self.assertNotIn("depends_on:", edge)

if __name__ == "__main__": unittest.main()
