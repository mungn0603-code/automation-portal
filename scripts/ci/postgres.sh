#!/usr/bin/env bash
# GitHub Ubuntu Runner 및 로컬 WSL/Linux에서 동일한 DB 검증을 실행합니다.
set +x
set -Eeuo pipefail
umask 077

for tool in docker openssl mktemp realpath sed grep; do
  command -v "$tool" >/dev/null || { echo "Required tool is missing: $tool" >&2; exit 1; }
done

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)"
temp_base="$(realpath -- "${RUNNER_TEMP:-${TMPDIR:-/tmp}}")"
# DB 데이터는 저장소 밖의 새 디렉터리에만 생성합니다.
case "$temp_base/" in
  "$repo_dir/"*) echo 'CI temporary storage must be outside the repository.' >&2; exit 1 ;;
esac
work_dir="$(mktemp -d "$temp_base/automation-portal-postgres-ci.XXXXXXXX")"
project_name="automation-portal-ci-$(openssl rand -hex 8)"

# 개발용 .env와 부모 쉘의 Compose 설정을 사용하지 않습니다.
unset COMPOSE_ENV_FILES COMPOSE_FILE COMPOSE_PROFILES COMPOSE_PROJECT_NAME
export COMPOSE_DISABLE_ENV_FILE=1
export POSTGRES_DB=automation_portal_ci
export POSTGRES_USER=automation_portal_ci
POSTGRES_PASSWORD="$(openssl rand -hex 32)"
export POSTGRES_PASSWORD
export POSTGRES_DATA_DIR="$work_dir/data"
mkdir -- "$POSTGRES_DATA_DIR"
: > "$work_dir/compose.env"

if [[ "${GITHUB_ACTIONS:-false}" == true ]]; then
  printf '::add-mask::%s\n' "$POSTGRES_PASSWORD"
fi

compose=(docker compose
  --project-name "$project_name"
  --env-file "$work_dir/compose.env"
  --file "$repo_dir/compose.yaml"
  --file "$repo_dir/infra/compose/ci.yaml")
started=0

redact() {
  # 비밀번호는 hex 난수이므로 sed 패턴에서 특수문자 처리가 필요하지 않습니다.
  sed "s/$POSTGRES_PASSWORD/[REDACTED]/g"
}

cleanup() {
  local status=$?
  trap - EXIT
  if (( status != 0 )); then
    echo 'PostgreSQL CI failed. Container status and recent logs follow:' >&2
    "${compose[@]}" ps --all 2>&1 | redact || true
    "${compose[@]}" logs --no-color --tail 100 db 2>&1 | redact || true
  fi
  if (( started )); then
    # 명시적인 CI 프로젝트의 컨테이너·네트워크만 정리합니다. 데이터 삭제 옵션 없음.
    if ! "${compose[@]}" down --timeout 10 2>&1 | redact; then
      echo 'CI container cleanup failed.' >&2
      status=1
    fi
  fi
  # Runner 임시 디렉터리는 작업 종료 후 폐기됩니다.
  # 로컬 실행 시에는 원인 확인을 위해 임시 파일을 유지하며 자동 삭제하지 않습니다.
  printf 'CI temporary directory: %s\n' "$work_dir"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

docker compose version
echo 'Checking Compose configuration (resolved secrets are not printed).'
"${compose[@]}" config --quiet

echo 'Starting isolated PostgreSQL 17 and waiting for its Healthcheck.'
started=1
"${compose[@]}" up --detach --wait --wait-timeout 120 db 2>&1 | redact
"${compose[@]}" ps db
container_id="$("${compose[@]}" ps --quiet db)"
health="$(docker inspect --format '{{.State.Health.Status}}' "$container_id")"
[[ "$health" == healthy ]] || { echo "Unexpected DB health: $health" >&2; exit 1; }

echo 'Checking TCP password authentication and SQL execution.'
# 컨테이너 내부 loopback은 기본 pg_hba.conf에서 trust일 수 있습니다.
# 서비스 주소로 접속해 추후 백엔드와 같은 host 인증 규칙을 검증합니다.
result="$("${compose[@]}" exec -T db sh -c '
  export PGPASSWORD="$POSTGRES_PASSWORD"
  exec psql -h db -p 5432 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -X -v ON_ERROR_STOP=1 -At
' <<'SQL'
SELECT current_database(), current_user, current_setting('server_version_num')::integer / 10000;
SELECT 1;
SQL
)"
if [[ "$result" != $'automation_portal_ci|automation_portal_ci|17\n1' ]]; then
  echo 'Unexpected database, user, PostgreSQL version or SQL result.' >&2
  exit 1
fi

echo 'Checking that an incorrect password is rejected.'
if "${compose[@]}" exec -T db sh -c '
  export PGPASSWORD=deliberately-incorrect-ci-password
  exec psql -h db -p 5432 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -X -w -v ON_ERROR_STOP=1 -c "SELECT 1;"
' < /dev/null > "$work_dir/rejected-login.log" 2>&1; then
  echo 'Incorrect password was unexpectedly accepted.' >&2
  exit 1
fi
if ! grep -q 'password authentication failed' "$work_dir/rejected-login.log"; then
  echo 'Negative login failed for a reason other than password rejection.' >&2
  redact < "$work_dir/rejected-login.log" >&2
  exit 1
fi

echo 'PASS: Compose configuration, healthy PostgreSQL 17, TCP authentication, SELECT 1 and incorrect-password rejection.'
