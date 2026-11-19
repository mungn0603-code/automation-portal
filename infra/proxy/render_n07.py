"""Render reviewed N07 edge/Web configs, never certificates or credentials.

Existing files are refused. Web trust is one inspected proxy IPv4 /32; changes
require re-rendering and redeploying. No application BASE_PATH build is performed.
"""
import argparse
import ipaddress
import os
from pathlib import Path
import re


def substitute(template, values):
    """Replace markers once, so literal path segments cannot become markers."""
    pattern = "|".join(re.escape(key) for key in sorted(values, key=len, reverse=True))
    return re.sub(pattern, lambda match: values[match.group()], template)


def base_path(value):
    if value == "/":
        return ""
    if not re.fullmatch(r"/(?:[A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+/?", value):
        raise ValueError("base-path: use / or plain, nonempty path segments")
    return value.rstrip("/")


def host_name(value):
    if len(value) > 253 or not re.fullmatch(r"[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?", value):
        raise ValueError("public-host: use a lowercase DNS name or IPv4, without port")
    if any(not x or len(x) > 63 or x.startswith("-") or x.endswith("-") for x in value.split(".")):
        raise ValueError("public-host: invalid label")
    return value


def upstream(value):
    if not re.fullmatch(r"[a-z0-9][a-z0-9.-]*:[0-9]{1,5}", value):
        raise ValueError("web-upstream: use a fixed host:port, not a URL")
    if not 1 <= int(value.rsplit(":", 1)[1]) <= 65535:
        raise ValueError("web-upstream: invalid port")
    return value


def authority(host, port):
    host_name(host)
    if type(port) is not int or not 1 <= port <= 65535:
        raise ValueError("https-port: invalid port")
    return host + (":" + str(port) if port != 443 else "")


def edge_config(base, host, port, web):
    base = base_path(base)
    public = authority(host, port)
    web = upstream(web)
    prefix = re.escape(base)
    mapping = ("default $request_uri;" if not base else
               'default "";\n        ~^' + prefix + '(?<n07_suffix>/.*)$ $n07_suffix;')
    # Only API Locations from known internal/public authorities are transformed.
    known = "(?:api:8080|" + re.escape(web) + "|" + re.escape(public) + ")"
    root_relative = r"~^(/api(?:[/?\#].*)?)$"
    absolute = "~^https?://" + known + "(?:" + prefix + ")?(/api(?:[/?\\#].*)?)$"
    normalize = ("" if not base else "location = " + base + " { return 308 https://" + public + base + "/$is_args$args; }")
    common = """
            if ($n07_uri = "") { return 400; }
            set $n07_web WEB_UPSTREAM;
            proxy_pass http://$n07_web$n07_uri;
            proxy_http_version 1.1;
            proxy_set_header Host PUBLIC;
            proxy_set_header Origin $http_origin;
            # Discard both forwarding families supplied by untrusted clients.
            proxy_set_header Forwarded "";
            proxy_set_header X-Forwarded-For $remote_addr;
            proxy_set_header X-Forwarded-Proto https;
            proxy_set_header X-Forwarded-Host PUBLIC;
            proxy_set_header X-Forwarded-Port PORT;
            proxy_set_header X-Forwarded-Prefix "BASE";
            proxy_set_header X-Forwarded-Ssl "";
            proxy_set_header X-Original-URL "";
            proxy_set_header X-Rewrite-URL "";
            proxy_redirect ROOT_RELATIVE https://PUBLICBASE$1;
            proxy_redirect ABSOLUTE https://PUBLICBASE$1;
            proxy_cookie_path ~^/$ COOKIE_PATH;
            proxy_cookie_flags JSESSIONID secure httponly samesite=lax;
            proxy_connect_timeout 5s;
            proxy_read_timeout 60s;
            proxy_intercept_errors off;
"""
    values = {"WEB_UPSTREAM": web, "PUBLICBASE": public + base, "PUBLIC": public,
              "PORT": str(port), "BASE": base, "ROOT_RELATIVE": root_relative,
              "ABSOLUTE": absolute, "COOKIE_PATH": base or "/"}
    common = substitute(common, values)
    return substitute("""worker_processes 1;
error_log /dev/stderr warn;
pid /tmp/nginx.pid;
events { worker_connections 256; }
http {
    access_log off;
    server_tokens off;
    client_body_temp_path /tmp/client_temp;
    proxy_temp_path /tmp/proxy_temp;
    fastcgi_temp_path /tmp/fastcgi_temp;
    uwsgi_temp_path /tmp/uwsgi_temp;
    scgi_temp_path /tmp/scgi_temp;
    resolver 127.0.0.11 valid=10s ipv6=off;
    map $request_uri $n07_uri {
        MAPPING
    }
    server {
        listen 8080 default_server;
        server_name _;
        if ($host != "HOST") { return 421; }
        return 308 https://PUBLIC$request_uri;
    }
    server {
        listen 8443 ssl default_server;
        server_name HOST;
        ssl_certificate /etc/nginx/n07/tls/server.crt;
        ssl_certificate_key /etc/nginx/n07/tls/server.key;
        ssl_protocols TLSv1.2 TLSv1.3;
        if ($http_host != "PUBLIC") { return 421; }
        NORMALIZE
        location ~ ^PREFIX/api(?:/|$) {
            client_max_body_size 11m;
            COMMON
        }
        location BASE/ {
            COMMON
        }
        OUTSIDE
    }
}
""", {"MAPPING": mapping, "PUBLIC": public, "HOST": host,
      "NORMALIZE": normalize, "PREFIX": prefix, "BASE": base, "COMMON": common,
      "OUTSIDE": "location / { return 404; }" if base else ""})


def web_config(original, base, host, port, trusted_proxy):
    base = base_path(base)
    public = authority(host, port)
    try:
        peer = ipaddress.IPv4Address(trusted_proxy)
    except ipaddress.AddressValueError as exc:
        raise ValueError("trusted-proxy: require one inspected IPv4 address, no CIDR") from exc
    if peer.is_unspecified or peer.is_multicast or peer.is_loopback:
        raise ValueError("trusted-proxy: require a non-loopback unicast proxy peer")
    anchor = "    server {\n"
    if original.count(anchor) != 1:
        raise ValueError("web-template: expected exactly one server")
    maps = """
    map $http_x_forwarded_proto $n07_proto_ok { default 0; https 1; }
    map $http_host $n07_host_ok { default 0; "PUBLIC" 1; }
    map $http_x_forwarded_host $n07_fhost_ok { default 0; "PUBLIC" 1; }
    map $http_x_forwarded_port $n07_port_ok { default 0; "PORT" 1; }
    map $http_x_forwarded_prefix $n07_prefix_ok { default 0; "BASE" 1; }
"""
    maps = substitute(maps, {"PUBLIC": public, "PORT": str(port), "BASE": base})
    original = original.replace(anchor, maps + anchor + f"        allow {peer};\n        deny all;\n")
    # The local Docker healthcheck remains usable, without opening application routes.
    health = "        location = /healthz {\n"
    if original.count(health) != 1:
        raise ValueError("web-template: healthcheck anchor changed")
    original = original.replace(health, health + "            allow 127.0.0.1;\n            allow " + str(peer) + ";\n            deny all;\n")
    api = "        location ~ ^/api(?:/|$) {\n"
    if original.count(api) != 1:
        raise ValueError("web-template: API anchor changed")
    checks = "".join("            if ($n07_" + x + "_ok = 0) { return 400; }\n" for x in ("proto", "host", "fhost", "port", "prefix"))
    original = original.replace(api, api + checks + "            proxy_redirect off;\n")
    replace = {
        "proxy_set_header X-Forwarded-Proto $scheme;": "proxy_set_header X-Forwarded-Proto https;\n            proxy_set_header X-Forwarded-Host " + public + ";\n            proxy_set_header X-Forwarded-Port " + str(port) + ";\n            proxy_set_header X-Forwarded-Prefix \"" + base + "\";\n            proxy_set_header Forwarded \"\";\n            proxy_set_header X-Forwarded-Ssl \"\";\n            proxy_set_header X-Original-URL \"\";\n            proxy_set_header X-Rewrite-URL \"\";",
        "proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;": "proxy_set_header X-Forwarded-For $http_x_forwarded_for;",
    }
    for old, new in replace.items():
        if original.count(old) != 1:
            raise ValueError("web-template: forwarding anchor changed")
        original = original.replace(old, new)
    return original


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--base-path", default=os.environ.get("BASE_PATH", "/"))
    p.add_argument("--public-host", required=True)
    p.add_argument("--https-port", type=int, default=443)
    p.add_argument("--web-upstream", default="web:8080")
    p.add_argument("--trusted-proxy")
    p.add_argument("--component", choices=("edge", "web", "both"), default="both")
    p.add_argument("--output-dir", type=Path, required=True)
    a = p.parse_args()
    try:
        outputs = {}
        if a.component in ("edge", "both"):
            outputs["edge.conf"] = edge_config(a.base_path, a.public_host, a.https_port, a.web_upstream)
        if a.component in ("web", "both"):
            if not a.trusted_proxy:
                raise ValueError("trusted-proxy: inspect the edge's actual network peer first")
            template = Path(__file__).resolve().parents[2] / "apps/web/nginx.conf"
            outputs["web.conf"] = web_config(template.read_text(encoding="utf-8"), a.base_path, a.public_host, a.https_port, a.trusted_proxy)
        # Never place rendered deployment config in the source repository.
        repo = Path(__file__).resolve().parents[2]
        dest = a.output_dir.resolve()
        if dest == repo or repo in dest.parents:
            raise ValueError("output-dir: use a new external deployment directory")
        if any((dest / name).exists() for name in outputs):
            raise ValueError("output-dir: existing configs are not overwritten")
        dest.mkdir(parents=True, exist_ok=True)
        for name, content in outputs.items():
            with (dest / name).open("x", encoding="utf-8", newline="\n") as stream:
                stream.write(content)
    except (ValueError, OSError) as exc:
        p.error(str(exc))


if __name__ == "__main__":
    main()
