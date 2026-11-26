#!/usr/bin/env python3
"""Measure read-only APIs on a local server connected to the performance seed DB."""

import argparse
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from datetime import datetime, timezone
import http.client
from http.cookies import SimpleCookie
import json
import math
import os
from pathlib import Path
import platform
import subprocess
import time
from urllib.parse import urlencode, urlsplit


@dataclass(frozen=True)
class Scenario:
    name: str
    role: str
    path: str
    query: dict


SCENARIOS = (
    Scenario("admin-courses", "admin", "/api/admin/courses", {"page": 0, "size": 20}),
    Scenario("assignee-tasks", "assignee", "/api/tasks", {"scope": "mine", "page": 0, "size": 20}),
    Scenario("assignee-home", "assignee", "/api/home/assignee", {"scope": "mine"}),
    Scenario("leader-home", "leader", "/api/home/leader", {}),
)
P95_TARGET_MS = 500


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--origin", default="http://localhost:8080", help="시험 로그인에 허용된 Origin")
    parser.add_argument("--business-id", required=True, type=int)
    parser.add_argument("--requests", default=100, type=int, help="측정 요청 수 (API별)")
    parser.add_argument("--concurrency", default=8, type=int, help="동시 요청 수 (API별)")
    parser.add_argument("--warmup", default=10, type=int, help="준비 요청 수 (API별)")
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        address = urlsplit(args.base_url)
        port = address.port
    except ValueError:
        parser.error("올바른 로컬 서버 URL을 지정해 주세요.")
    if (address.scheme != "http" or address.hostname not in {"localhost", "127.0.0.1", "::1"}
            or address.username is not None or address.password is not None or address.path not in {"", "/"}
            or address.query or address.fragment or port == 0):
        parser.error("시험 로그인과 부하 측정은 로컬 HTTP 서버에만 지원합니다.")
    if args.business_id < 1 or args.requests < 1 or args.warmup < 0:
        parser.error("사업·요청 수는 양수이고 준비 수는 0 이상이어야 합니다.")
    if not 1 <= args.concurrency <= args.requests:
        parser.error("동시 요청 수는 1 이상, 측정 요청 수 이하여야 합니다.")
    return args, address


def request(address, method, path, headers, body=None):
    connection = http.client.HTTPConnection(address.hostname, address.port or 80, timeout=10)
    try:
        connection.request(method, path, body=body, headers=headers)
        response = connection.getresponse()
        return response.status, response.getheaders(), response.read()
    finally:
        connection.close()


def login(address, role, password, origin):
    email = f"perf-{role}@example.com"
    payload = json.dumps({"email": email, "password": password}).encode("utf-8")
    status, headers, body = request(address, "POST", "/api/auth/test-login",
                                    {"Content-Type": "application/json", "Origin": origin}, payload)
    if status != 200:
        raise ValueError(f"{role} 시험 로그인 실패 (HTTP {status})")
    user = json.loads(body)["user"]
    if user["email"] != email or user["status"] != "ACTIVE" or role.upper() not in {
        item["role"] for item in user["roles"]
    }:
        raise ValueError(f"{role} 성능 시드 계정의 활성 상태와 역할을 확인해 주세요.")
    cookies = SimpleCookie()
    for name, value in headers:
        if name.lower() == "set-cookie":
            cookies.load(value)
    if "JSESSIONID" not in cookies:
        raise ValueError(f"{role} 시험 로그인에서 세션 쿠키를 받지 못했습니다.")
    return {"Cookie": f"JSESSIONID={cookies['JSESSIONID'].coded_value}"}


def scenario_url(scenario, business_id):
    params = urlencode({"businessId": business_id, **scenario.query})
    return f"{scenario.path}?{params}"


def check_dataset(address, business_id, headers):
    for scenario, expected in zip(SCENARIOS[:2], (300, 20_000)):
        status, _, body = request(address, "GET", scenario_url(scenario, business_id), headers[scenario.role])
        if status != 200:
            raise ValueError(f"{scenario.name} 시드 확인 실패 (HTTP {status})")
        actual = json.loads(body)["totalElements"]
        if actual != expected:
            raise ValueError(f"{scenario.name} 성능 시드 건수 불일치 (기대 {expected}, 실제 {actual})")


def sample(address, path, header):
    started = time.perf_counter()
    try:
        status, _, _ = request(address, "GET", path, header)
    except (OSError, http.client.HTTPException):
        return "connection_error", None
    elapsed_ms = (time.perf_counter() - started) * 1000
    return str(status), elapsed_ms if status == 200 else None


def measure(address, scenario, header, args):
    path = scenario_url(scenario, args.business_id)
    with ThreadPoolExecutor(max_workers=args.concurrency) as pool:
        warmups = list(pool.map(lambda _: sample(address, path, header), range(args.warmup)))
        outcomes = list(pool.map(lambda _: sample(address, path, header), range(args.requests)))
    errors = Counter(status for status, _ in outcomes if status != "200")
    warmup_errors = Counter(status for status, _ in warmups if status != "200")
    timings = sorted(ms for _, ms in outcomes if ms is not None)
    p95 = timings[math.ceil(len(timings) * 0.95) - 1] if timings else None
    return {
        "name": scenario.name,
        "role": scenario.role,
        "request_path": path,
        "successful_requests": len(timings),
        "errors": dict(errors),
        "warmup_errors": dict(warmup_errors),
        "p95_ms": round(p95, 3) if p95 is not None else None,
        "passed": p95 is not None and p95 <= P95_TARGET_MS and not errors and not warmup_errors,
    }


def revision():
    repo = Path(__file__).resolve().parents[2]
    result = subprocess.run(["git", "rev-parse", "HEAD"], cwd=repo, capture_output=True, text=True)
    return result.stdout.strip() if result.returncode == 0 else None


def main():
    args, address = parse_args()
    password = os.environ.get("TEST_LOGIN_PASSWORD")
    if not password:
        raise SystemExit("시험 로그인 비밀번호를 TEST_LOGIN_PASSWORD 환경변수로 전달해 주세요.")
    try:
        headers = {role: login(address, role, password, args.origin) for role in ("admin", "assignee", "leader")}
        check_dataset(address, args.business_id, headers)
    except (ValueError, KeyError, OSError, http.client.HTTPException) as error:
        message = str(error) if type(error) is ValueError else type(error).__name__
        raise SystemExit(f"측정 준비 실패: {message}") from None

    report = {
        "started_at_utc": datetime.now(timezone.utc).isoformat(),
        "client_git_revision": revision(),
        "client_environment": {"os": platform.platform(), "python": platform.python_version()},
        "base_url": args.base_url,
        "business_id": args.business_id,
        "seed": {"courses": 300, "tasks": 20_000},
        "requests_per_api": args.requests,
        "concurrency": args.concurrency,
        "warmup_requests_per_api": args.warmup,
        "p95_target_ms": P95_TARGET_MS,
        "results": [measure(address, scenario, headers[scenario.role], args) for scenario in SCENARIOS],
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for result in report["results"]:
        print(f"{result['name']}: p95 {result['p95_ms']} ms / {'PASS' if result['passed'] else 'FAIL'}")
    print(f"결과 파일 {args.output}")
    return 0 if all(result["passed"] for result in report["results"]) else 1


if __name__ == "__main__":
    raise SystemExit(main())
