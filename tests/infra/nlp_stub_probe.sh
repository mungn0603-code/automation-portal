#!/usr/bin/env bash
# Transport checks from the API IMAGE; does not start Java, Spring or Flyway.
set +x
set -euo pipefail
fail() { printf 'FAIL: %s\n' "$1" >&2; exit 1; }
if [[ "${1:-}" != "--bounded" ]]; then
  command -v timeout >/dev/null || fail "API image lacks timeout"
  exec timeout 35 bash "$0" --bounded
fi
[[ "${NLP_BASE_URL:-}" == "http://nlp:8000" ]] || fail "Unexpected endpoint"
token="${NLP_SERVICE_TOKEN:-}"
[[ "$token" =~ ^[A-Za-z0-9_-]{16,}$ ]] || fail "Use a new URL-safe temporary token, 16+ characters"
command -v getent >/dev/null || fail "API image lacks getent"
getent hosts nlp >/dev/null || fail "nlp DNS lookup failed"
printf 'PASS: API image resolves nlp on the isolated network\n'
request() {
  local method="$1" auth="$2" body="$3" line length="" header="" path="/v1/ask"
  [[ "$method" != GET ]] || path="/health"
  RESPONSE="" STATUS=""
  exec 3<>/dev/tcp/nlp/8000 || fail "nlp TCP connection failed"
  printf '%s %s HTTP/1.1\r\nHost: nlp:8000\r\nConnection: close\r\n' "$method" "$path" >&3
  case "$auth" in
    valid) printf 'X-Service-Token: %s\r\n' "$token" >&3 ;;
    wrong) printf 'X-Service-Token: %sx\r\n' "$token" >&3 ;;
    missing) ;;
    *) fail "Unknown authentication test mode" ;;
  esac
  if [[ "$method" == POST ]]; then
    printf 'Content-Type: application/json\r\nContent-Length: %s\r\n' "${#body}" >&3
  fi
  printf '\r\n%s' "$body" >&3
  IFS= read -r -t 5 line <&3 || fail "No HTTP status"
  [[ "$line" =~ ^HTTP/1\.[01]\ ([0-9]{3}) ]] || fail "Invalid HTTP status line"
  STATUS="${BASH_REMATCH[1]}"
  while IFS= read -r -t 5 header <&3; do
    [[ "$header" == $'\r' ]] && break
    if [[ "${header,,}" == content-length:* ]]; then
      length="${header#*:}"
      length="${length//[[:space:]]/}"
    fi
  done
  [[ "$length" =~ ^[0-9]+$ && "$length" -gt 0 && "$length" -le 16384 ]] || fail "Invalid response length"
  IFS= read -r -N "$length" -t 5 RESPONSE <&3 || fail "Incomplete HTTP body"
  exec 3<&-
  exec 3>&-
}
request GET missing ""
[[ "$STATUS" == 200 && "$RESPONSE" == *'"infra-stub-not-a-model"'* ]] || fail "Health is not the isolated stub"
printf 'PASS: API image -> nlp:8000 health HTTP\n'
for auth in missing wrong; do
  request POST "$auth" '{"query":"fixture:none"}'
  [[ "$STATUS" == 401 && "$RESPONSE" =~ \"code\"[[:space:]]*:[[:space:]]*\"NLP_UNAUTHORIZED\" ]] \
    || fail "Expected service-token rejection"
done
printf 'PASS: missing and mismatched service tokens return 401\n'
request POST valid '{"query":"fixture:none"}'
[[ "$STATUS" == 200 && "$RESPONSE" =~ \"status\"[[:space:]]*:[[:space:]]*\"no_answer\" ]] \
  || fail "Valid-token request failed"
printf 'PASS: valid service token accepted; Spring client NOT exercised\n'
