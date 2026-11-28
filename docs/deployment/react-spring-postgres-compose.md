## 현재 통합 기준과 검증 기록 — 2026-11-16

현재 통합 worktree HEAD와 이번 조회의 원격 main은 `1c73d0ea1345751689881e959911cad6a075f978`입니다.
아래의 `b2681f07`, `516de661`, `da651861`, `f9b581d` 등은 각 변경/시험 당시의 이력이며 현재 기준으로 일괄 치환하지 않습니다.

- **과거 완료 검증:** 이 통합 소스에서 PostgreSQL 17 Flyway V1~V17 적용·복원, Spring build/JUnit **1,094/1,094**, 저장소 스텁 기반 Spring E2E **33/33**, WSL 회귀 **233/233**, Windows **226 통과·Linux 전용 7 skip**. 이번 문서 작업에서 재실행하지 않았습니다.
- **이번 신규 검증:** 현재 소스로 웹 이미지를 빌드하고 격리 DB/API/web에서 `nginx -t` 및 HTTP **17/17** smoke 통과. 실행 ID `c527d872489f4525978b6a86f9658de8`. 페이지·SPA·정적 asset·프록시·쿠키·CORS·API 경로의 11m 초과 413을 확인했습니다. 브라우저 UI 자동화·ACTIVE 권한 전체·업무 기능 검증은 아닙니다.
HTTP smoke는 WSL/Linux AMD64 host의 loopback에서 실행했습니다. Windows 브라우저 렌더링·자동화 결과가 아닙니다.

- **미검증 유지:** 실제 NLP FastAPI E2E, NLP 검색 품질, 실제 NLP index 영속 복구, ARM64, 운영 환경. 스텁의 HTTP 성공을 실제 모델 검증으로 확대하지 않습니다.

manifest는 `b2681f07` 소스 기준에서 생성한 `app/**/*.py`와 `requirements.lock`의 내용/목록·개별·bundle SHA를 검사합니다. 해당 NLP tree는 현재 `1c73d0e`와 동일하며 이번에 manifest를 생성/갱신하지 않았습니다. Git HEAD, 원격 main, 당시 시험 HEAD 및 내용 manifest의 해시는 서로 다른 식별자입니다.

첫 smoke 시도는 external internal-network 구성에서 호스트 연결이 거부됐습니다. 서비스 health/`nginx -t` 성공과 별개인 시험망 문제로 기록을 보존했고, 새 일반 bridge/subnet·새 DB/PDF 경로로 바로잡아 위 17개 검사를 수행했습니다. 기능 코드·Compose를 수정하거나 기존 시험 DB를 재사용하지 않았습니다.

---

> API creation: use [the PDF storage preflight entrypoint](api-document-storage-preflight.md).
> Direct Compose up/run/start/restart commands below are historical or low-level
> examples and bypass the mandatory official launch checks. For deployment use
> application_compose.py up/create/run (with --nlp for the NLP overlay).
> create_host_path=false alone did not prevent missing-path creation in the
> observed WSL/Desktop environment; do not rely on it as a preflight.

## main 1c73d0e 통합 구성 변경 (실행 결과와 구분)

이번 통합본은 API PDF 영속 bind(`/data/documents`, 필수 `API_DOCUMENTS_HOST_DIR`)를 추가했습니다.
기존 웹 실행 절차에서도 먼저 새 PDF 디렉터리·UID 10001 권한·독립 경로를 준비해야 합니다.
자동 생성·권한 변경은 하지 않습니다. 기본 구성에서는 NLP 동기화·색인 worker를 끕니다.
초기화 예시, timeout 및 DB/PDF/NLP의 일관된 백업·복원은
[Spring/PostgreSQL 문서](spring-postgres-compose.md)의 1c73d0e 절차를 함께 따르세요.
Nginx `/api` 프록시·11m 업로드 제한·쿠키·SPA fallback은 변경하지 않았습니다.
아래 과거 Docker/HTTP 결과는 이 HEAD의 재실행 결과가 아닙니다.
V1~V17 DB·PDF·Spring worker 스텁 검증은 상단 완료 이력을 참조하세요.
이번 웹/Nginx smoke도 상단의 신규 결과이며, 실제 NLP 및 ARM64는 미검증입니다.

> Validation history: the 516de661 / ff98da963346 results below are historical.
> A later isolated trial at da651861 (based on 29181a9a), run 367443fad359, passed
> Flyway V1-V8 and HTTP 11/11 with API/web/DB, then cleaned up its own resources.
> These historical trials were not runs on the then-checked local origin/main f9b581de.
> For later V1~V17/API/stub and current web smoke results, use the current-history section above;
> actual NLP model E2E and ARM64 remain unverified.
> The historical source-policy update below did not change runtime configuration; the new section documents later PDF/worker changes.

# React + Spring Boot + PostgreSQL Compose 2단계

## 과거 검증 기록: 516de661 (당시 결과)

기준 HEAD: 516de6617d9f6200cda0375946dbef0305bab55b.
기존 실제 시험 ff98da963346 결과를 반영한 것이며 이번 문서 수정에서 테스트를 재실행하지 않았습니다.
Windows + WSL2 Linux AMD64에서 NLP를 제외하고 새 프로젝트·독립 DB bind·임시 환경 파일을
사용했습니다. 현재 소스로 API·웹 이미지를 순차 빌드하고 DB → API → 웹을 순차 기동했으며,
세 서비스 모두 healthy였습니다. Flyway V1~V5 이력·파일명·체크섬·설치 순서·성공 여부 검증과
Nginx 경유 HTTP 11/11이 통과했습니다.

시험 프로젝트는 ax-webapi-516de66-ff98da963346이며 API 28080·웹 28081은 loopback에만 공개했습니다.
DB 호스트 포트는 공개하지 않았습니다. 소유권 검증 후 시험 컨테이너 3개·네트워크 1개를 정리했고,
시험 DB bind·env·로그와 기존 개발 DB·작업 파일을 보존했습니다.

당시 516de661 HEAD의 ACTIVE 계정 권한·업무 기능, 브라우저 자동화, ARM64 실행, 백엔드 수신 쿼리 원문,
실제 NLP 모델 기동 및 Spring Boot ↔ 실제 NLP FastAPI E2E는 미검증입니다. 저장소 스텁 E2E와 구분합니다.
이 실행은 전체 Gradle build/JUnit이나 재시작 영속성 시험을 다시 수행하지 않았습니다.
과거 브라우저·재시작 검증을 현재 HEAD에서 반복했다고 간주하지 않습니다.

기록 위치의 일반 예시는 $VALIDATION_ROOT/trial-ff98da963346/입니다.
VALIDATION_ROOT는 팀원이 선택한 저장소 외부 기록 경로이며 실제 자료를 이동했다는 뜻이 아닙니다.
공유 전 마스킹한 result.json·postcheck.json도 검토하고, 실제 env·비밀번호·쿠키·토큰은 공유하지 않습니다.

| HTTP 검사 | 실제 상태 | 확인 내용 |
|---|---|---|
| 웹 /healthz | 200 | text/plain |
| /login 직접 요청 | 200 | HTML SPA 진입점, 브라우저 렌더링 검사는 아님 |
| 비인증 /api/auth/me | 401 | JSON UNAUTHENTICATED |
| 쿼리 포함 /api/auth/me | 401 | API 도달 확인, 백엔드 수신 쿼리 원문은 미관측 |
| 잘못된 비밀번호 | 401 | JSON INVALID_CREDENTIALS |
| 허용되지 않은 Origin | 403 | Content-Type 헤더 없음, 본문 Invalid CORS request |
| Origin 누락 | 403 | application/json, ORIGIN_NOT_ALLOWED |
| 정상 시험 로그인 | 200 | 신규 PENDING 계정 |
| 쿠키 기반 /api/auth/me | 200 | 발급된 세션으로 인증 |
| 로그아웃 | 204 | 빈 응답 본문 |
| 로그아웃 후 /api/auth/me | 401 | 인증 해제 |

위 요청은 웹 포트를 사용했고 /api 요청은 Nginx → API를 경유했습니다.
쿠키 발급·전송·삭제, HttpOnly·SameSite=Lax·Path=/를 확인했으며 쿠키 값은 기록하지 않았습니다.
잘못된 Origin은 MVC CORS의 일반 텍스트 거부, Origin 누락은 컨트롤러 JSON 오류로 구분합니다.
어떤 403이든 통과시키는 검사가 아니며 상태·Content-Type·본문 계약을 함께 비교했습니다.
화면 버튼을 통한 실제 로그인은 이번 HTTP 검증 범위에 포함되지 않았습니다.

## 범위와 전제

기존 1단계의 API Dockerfile, 기본 compose.yaml, infra/compose/ci.yaml, 백엔드 코드,
Flyway SQL과 GitHub Actions는 변경하지 않습니다. application.yaml에 web만 추가합니다.
프론트엔드 src, 의존성, package-lock.json과 vite.config.ts는 변경하지 않습니다.

현재 프론트의 apps/web/src/api/auth.ts는 동일 출처 상대 경로 /api/auth로 요청하며,
AuthProvider와 로그인 화면에 시험 로그인·세션 조회·로그아웃 연동 코드가 있습니다.
Nginx의 /api 프록시를 유지합니다. 코드 구현 확인 및 HTTP 클라이언트 검증과
실제 브라우저 화면 조작·업무 API 연동 검증은 구분합니다.
NLP, 실제 모델, 외부 접속 주소와 HTTPS 운영 구성은 이번 범위에 포함하지 않습니다.

## 이미지와 요청 흐름

- Node 22 bookworm-slim에서 npm ci --no-audit --no-fund, npm run build를 실행합니다.
  잠금 파일의 Vite가 요구하는 Node 범위는 ^20.19.0 || >=22.12.0입니다.
  이미지 태그는 이후 패치가 갱신될 수 있으며 digest 고정은 별도 검토 사항입니다.
- npm 캐시는 전용 BuildKit cache mount로 유지합니다. 공용 캐시를 삭제하지 않습니다.
- 빌드 결과만 nginx:stable-alpine에 복사하고 UID/GID 101로 실행합니다.
- 브라우저 → web:8080 → /api 요청은 api:8080 → db:5432 순서입니다.
  브라우저에서 Docker DNS 이름 api 또는 db를 직접 사용하지 않습니다.
- /api 접두사, 쿼리, Origin, 세션 쿠키와 실제 API 상태 코드를 유지합니다.
  API 오류에 React HTML을 반환하지 않습니다.
- /login, /tasks 등의 직접 접속/새로고침은 index.html로 처리합니다.
  존재하지 않는 /assets/ 파일과 숨김 파일 요청은 404입니다.
- Docker DNS를 재조회하므로 API 재생성으로 내부 IP가 달라지는 경우도 고려합니다.
- web은 API healthy 후 시작합니다. /healthz는 정적 웹 서버의 생존 확인이고,
  API의 /api/auth/me 401 검사는 HTTP 응답 확인입니다. 둘 다 지속적 DB readiness 검사가 아닙니다.
- Node나 DB 비밀번호를 웹 컨테이너 환경변수/빌드 인자로 전달하지 않습니다.
  VITE_*는 브라우저에 공개되므로 비밀번호/토큰을 넣으면 안 됩니다.

## Windows + WSL 실행

Docker Desktop Linux Engine과 WSL 연동을 사용하고 저장소 루트에서 아래를 실행합니다.
개발 .env를 읽지 않습니다. 기존 컨테이너/볼륨/설정은 변경하지 않습니다.
프로젝트 이름만 바꿔서는 DB가 격리되지 않으므로 반드시 새 저장 경로를 함께 만듭니다.

```bash
umask 077
run_id="$(date +%Y%m%d%H%M%S)-$(openssl rand -hex 4)"
project="ax-web-integration-$run_id"
run_root="$(mktemp -d "$HOME/ax-web-integration.XXXXXXXX")"
env_file="$run_root/application.env"
mkdir "$run_root/postgres"
cp infra/compose/application.env.example "$env_file"
```

환경 파일을 비밀번호를 출력하지 않는 편집기로 설정합니다.

| 변수 | 설정 |
|---|---|
| POSTGRES_DATA_DIR | 위 새 postgres 폴더의 절대 Linux 경로 |
| POSTGRES_DB / POSTGRES_USER | 개발 DB와 구분되는 시험용 이름 |
| POSTGRES_PASSWORD / TEST_LOGIN_PASSWORD | 서로 다른 새 임시 비밀번호 |
| API_IMAGE | 확인된 1단계 API 이미지 태그. 없으면 아래 build api 필요 |
| WEB_IMAGE | 예: automation-portal-web:시험ID. 실행별 고유 태그 권장 |
| API_HOST_PORT | 예시 18080. 사용 중이면 변경 |
| WEB_HOST_PORT | 예시 18081. 사용 중이면 변경 |
| AUTH_ALLOWED_ORIGINS | 실제 브라우저 출처. 예: http://localhost:18081 |
| AUTH_MODE / SESSION_COOKIE_SECURE | 로컬 HTTP 시험은 test / false |

포트 18080/18081은 변경 가능한 예시이며 팀의 고정 포트 결정이 아닙니다.
localhost와 127.0.0.1은 서로 다른 Origin입니다. 브라우저 주소와 허용 출처를 일치시킵니다.
직접 API 접속도 시험하려면 해당 API 출처를 허용 목록에 함께 넣습니다.
같은 출처 프록시를 사용해도 백엔드의 Origin 검사는 유지됩니다.
부모 셸의 같은 이름 변수가 파일보다 우선하므로 다음을 실행합니다.

```bash
unset COMPOSE_FILE COMPOSE_ENV_FILES COMPOSE_PROFILES COMPOSE_PROJECT_NAME
unset POSTGRES_DB POSTGRES_USER POSTGRES_PASSWORD POSTGRES_DATA_DIR
unset API_IMAGE API_HOST_PORT API_MEMORY_LIMIT API_CPU_LIMIT
unset WEB_IMAGE WEB_HOST_PORT WEB_MEMORY_LIMIT WEB_CPU_LIMIT
unset AUTH_MODE TEST_LOGIN_PASSWORD AUTH_ALLOWED_ORIGINS SESSION_COOKIE_SECURE
export COMPOSE_DISABLE_ENV_FILE=1
compose=(docker compose --project-name "$project" --env-file "$env_file"
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml)
"${compose[@]}" config --quiet
```

기존 ci.yaml을 변경 없이 재사용해 DB 호스트 포트와 자동 재시작을 제거합니다.
config 전체 출력, 환경 파일 내용, docker inspect의 Env를 로그에 남기지 마세요.

```bash
# 확인된 API 이미지가 없는 새 컴퓨터에서만 순차 실행합니다.
# "${compose[@]}" build api
"${compose[@]}" build web
"${compose[@]}" up -d --no-build --wait --wait-timeout 300 db api web
"${compose[@]}" ps
```

빌드가 실패하면 그 지점에서 중단하고 원인을 확인합니다.
3.78GiB Docker 메모리에서 모든 빌드/서비스/테스트를 동시에 실행하지 않습니다.
web 런타임 제한은 기본 128m/0.5 CPU, API는 기존 768m/2 CPU이며,
실제 측정값은 최대 사용량이나 다른 컴퓨터의 최소 사양 보장이 아닙니다.
기존 1단계처럼 db api만 지정해서 시작하는 방식도 계속 사용할 수 있습니다.

## 연결과 종료 확인

예시 포트를 사용했다면 브라우저에서 http://localhost:18081 을 엽니다.
다른 포트라면 아래 값도 함께 바꿉니다.

```bash
curl --fail --silent --show-error http://localhost:18081/healthz
curl --silent --show-error --output /dev/null --write-out '%{http_code}\n' \
  http://localhost:18081/api/auth/me
"${compose[@]}" exec -T web nginx -t
```

미인증 /api/auth/me의 기대 코드는 401이며 JSON이 전달되어야 합니다.
이는 정적 HTML 표시와 구분되는 프록시/API 확인입니다.
현재 로그인·세션·로그아웃 연동 코드는 존재하지만 이 HTTP 검사가 화면 버튼 동작까지
보장하지는 않습니다. 브라우저 자동화와 실제 오류·승인 대기 화면 검증은 후속 작업입니다.
시험 로그인 비밀번호/쿠키를 URL, 셸 기록, 로그, 스크린샷에 남기지 않습니다.

```bash
# 이 시험 프로젝트만 재시작합니다.
"${compose[@]}" restart db api web
"${compose[@]}" up -d --no-build --wait --wait-timeout 300 db api web
# 종료: 컨테이너를 멈추고 DB 바인드 데이터는 보존합니다.
"${compose[@]}" stop --timeout 30
```

API 재시작 후 메모리 세션이 사라져 재로그인이 필요할 수 있습니다.
사용자 행과 Flyway 이력이 보존되는지와 세션 보존 여부를 구분합니다.
종료 후 다시 시작할 때 같은 시험 프로젝트와 환경 파일/저장 경로를 선택합니다.
down -v, Docker 전체 정리, 기존 데이터 삭제나 볼륨 제거는 실행하지 않습니다.

## CI와 아키텍처

기존 PostgreSQL CI와 spring-postgres Job은 그대로 유지합니다.
전체 Gradle build/JUnit은 기존 --gradle-build 경로에서 검증하므로 로컬에서 반복하지 않습니다.
기존 CI는 이 web Dockerfile/Compose를 빌드하거나 브라우저 시험을 실행하지 않습니다.
ARM64를 강제 배제하는 platform 설정은 없지만, AMD64 실행 결과를 M1 실기기 성공으로
표시하지 않습니다. ARM64 의존성 빌드와 전체 실행은 후속 검증입니다.

## 과거 기록: 2026-11-05 시험 결과

아래는 당시 소스에서 Windows + WSL2 Linux/AMD64로 수행한 과거 결과입니다.
Headless Chrome·새로고침·재시작 검증을 포함하지만 현재 HEAD에서 재실행한 결과는 아닙니다.
아래의 모의 로그인 설명은 당시 코드 상태이며 현재 상태가 아닙니다.

| 항목 | 결과 |
|---|---|
| 웹 이미지 빌드 | npm ci, TypeScript와 Vite 빌드 성공 |
| 최종 설정 재빌드 | npm 설치와 React 빌드 모두 CACHED. Nginx 설정 계층만 갱신 |
| Compose 설정/격리 | 통과. 새 프로젝트/새 Linux 바인드 경로, DB 호스트 포트 없음 |
| Nginx | nginx -t 성공, UID/GID 101:101로 실행 |
| SPA HTTP 검사 | /, /login, /tasks 및 반복 직접 요청 200, 정적 자산 정상 |
| API 오류 전달 | /api/auth/me 401 JSON, 없는 API에 SPA HTML을 반환하지 않음 |
| 보안 검사 | /.env, 없는 자산 404. 잘못된 비밀번호 401, 허용하지 않은 Origin 403 |
| 프록시 인증 | HTTP 시험 클라이언트 → web → api 경유 로그인/세션 조회 200, 로그아웃 204, 이후 401 |
| DB/마이그레이션 | 실제 사용자 생성 확인. V1/V2 파일명·체크섬·실제 type·설치 순서·성공 여부 비교 통과 |
| 재시작 보존 | db/api/web 재시작 후 사용자 행·Flyway 이력 유지, 재로그인/조회 성공 |
| Headless Chrome | /, /login, /tasks 실제 렌더링 및 /login 새로고침 성공 |
| 브라우저 프록시 | 같은 출처 fetch로 /api/auth/me 401 JSON 전달. 런타임 예외 없음 |
| 세 서비스 상태 | 모두 healthy |
| 전체 Gradle build/JUnit | 이번 단계 미실행. 기존 GitHub Actions 경로 유지 |
| ARM64/M1 | 미검증 |

실제 프록시 로그인은 화면 버튼이 아닌 시험용 HTTP 클라이언트로 수행했습니다.
브라우저에는 비밀번호나 서비스 토큰을 주입하지 않았습니다.
당시 Google 로그인 버튼은 모의 상태 전환이었으며 실제 시험 로그인 API 연동은 아니었습니다.

- 시험 프로젝트: ax-stage2-20973cab36
- 독립 데이터 경로: $run_root/postgres (일반 표기; 실제 과거 경로는 외부 기록에서 관리)
- 실제 웹 포트: 18081, API 포트: 42983. 둘 다 호스트 loopback에만 바인딩.
- 기존 API 이미지 재사용: API를 재빌드하거나 로컬 Gradle/JUnit을 반복하지 않았습니다.
- 최종 웹 이미지: ax-stage2-web-bco2m0m5:local
- 이미지 ID: sha256:1e2bf5b60d08afc74c40e2a328c92770b22b7490eff0c487a0d9c50160bca903
- docker inspect Size: 29,493,518 bytes (약 29.5 MB). 공유 레이어/빌드 캐시 포함 총 디스크 사용량은 아님.
- 측정 시점 메모리: web 3.07 MiB / 128 MiB, api 257.4 MiB / 768 MiB,
  db 39.6 MiB / 3.783 GiB. 순간 측정값이며 최대 사용량/최소 권장 사양이 아님.
- 수정 후 기존 시험 DB를 재사용한 준비 시간: 약 10초. 새 DB 최초 초기화를 포함한 전체 콜드 기동 시간은 아님.
- V1 체크섬: 1395713713, V2 체크섬: -1868504925. 실제 SQL type과 설치 순서도 비교함.

### 발견한 문제와 조치

1. 시험 도구가 WSL에서 선택한 59893 포트는 Windows의 59845~59944 예약 범위에
   포함되어 Docker 호스트 포트 공개가 실패했습니다. Windows에서 18081 바인딩이
   가능한지 확인한 뒤 시험용 환경 파일만 수정했습니다. Windows 전역 포트 설정은 변경하지 않았습니다.
   새 포트 선택 시 Windows PowerShell의 다음 읽기 전용 조회를 함께 사용합니다.

   `netsh interface ipv4 show excludedportrange protocol=tcp`

2. 최초 Nginx 실행은 fastcgi_temp 기본 경로에 대한 비관리자 쓰기 권한 부족으로
   종료됐습니다. client/proxy/fastcgi/uwsgi/scgi 임시 경로를 /tmp 아래로 명시했습니다.
   관리자 실행으로 바꾸지 않았으며, 수정 후 nginx -t와 실제 실행을 통과했습니다.
   이 수정 재빌드에서 npm 설치와 React 빌드 단계는 캐시를 재사용했습니다.

3. 환경변수 예시의 새 주석이 Windows 파이프 인코딩으로 손상된 것을 확인해
   ASCII 주석으로 교체했습니다. 한글 문서는 UTF-8로 작성했습니다.

첫 실패 기록은 삭제하지 않고 저장소 밖 시험 폴더에 보존했습니다.
최종 결과는 runtime-result.json과 browser-result.json에 별도로 저장했습니다.
임시 환경 파일·브라우저 프로필이 포함될 수 있으므로 시험 폴더 전체를 공유하지 않습니다.

### 후속 작업

- 프론트엔드 담당자: 구현된 시험 로그인/세션/로그아웃의 브라우저 동작, 오류·승인 대기 화면 및 업무 기능 검증.
- 인프라 후속 검토: 웹 Docker 빌드/브라우저 smoke test의 CI 자동화. 이번에는 기존 CI를 수정하지 않음.
- M1 ARM64 빌드와 실기기 실행, HTTPS/외부 시연 접속은 별도 검증.
- 종료는 이 시험 프로젝트의 stop만 수행하고 컨테이너·네트워크·이미지·캐시·DB 데이터를 보존.
