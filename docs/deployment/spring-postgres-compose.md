## F13·F14 외부 연동 환경변수

`infra/compose/application.env.example`의 다음 항목을 저장소 밖의 기존 전용
환경 파일에 설정합니다. 실제 인증키와 웹훅 URL은 Git·문서·로그에 기록하지 않습니다.

| 변수 | 용도 | 미설정 시 Compose 처리 |
| --- | --- | --- |
| `SPECIAL_DAY_API_KEY` | 한국천문연구원 특일 API 인증키 | API 컨테이너에 빈 문자열 전달 |
| `DISCORD_WEBHOOK_URL` | 시연용 Discord 웹훅 URL | API 컨테이너에 빈 문자열 전달 |
| `SLACK_WEBHOOK_URL` | 운영용 Slack 웹훅 URL | API 컨테이너에 빈 문자열 전달 |

시연에서는 `SLACK_WEBHOOK_URL`을 생략하거나 비워도 Compose 구성이 가능합니다.
운영 Slack 사용 시에는 외부 환경 파일에 운영용 값을 별도로 설정합니다.
이 설정은 API 서비스에만 전달되며 이미지 빌드 인자가 아닙니다. 셸 환경변수가
환경 파일보다 우선하므로 이전 시험 값이 셸에 남아 있지 않은지 확인합니다.
웹훅 URL 전체를 인증정보로 취급하고 환경 파일의 읽기 권한을 제한합니다.

기존 DB/PDF 경로와 필수 인증 설정도 준비한 상태에서 공식 실행기의 `config`
명령으로 검사합니다. `config`는 서비스를 기동하지 않으며 확장된 비밀값을 출력하지 않습니다.

```sh
python3 -B infra/scripts/application_compose.py --project-name deployment-unique \
  --env-file /srv/ax/private/application.env config
```

기동은 기존 PDF 저장소 사전 검사 및 공식 실행 절차를 그대로 따릅니다.
이미 실행 중인 API는 환경 파일만 고쳐도 값이 갱신되지 않으므로 다음 승인된 배포에서
API 컨테이너 재생성이 필요합니다. 이번 변경은 배포·재생성을 수행하지 않습니다.
확장된 `docker compose config` 출력이나 컨테이너 환경 전체를 공유하지 않습니다.

기준 main `24bf9df7`에는 위 세 변수의 Spring 설정 바인딩 및 외부 API/웹훅
구현이 확인되지 않았습니다. 이번 변경은 Compose 전달만 보장합니다. 백엔드 담당자는
동일한 변수명 바인딩, 빈 값일 때의 비활성 동작, 채널 선택 및 오류·로그 마스킹을
구현·확인해야 합니다. Compose 검증 성공은 공휴일 수집·Discord/Slack 발송 성공이 아닙니다.
아래 기존 통합 시험 기록은 이번 환경변수 변경의 실제 외부 연동 시험 결과가 아닙니다.

---

## 현재 통합 기준과 검증 기록 — 2026-11-16

현재 통합 worktree HEAD와 이번 조회의 원격 main은 `9ea9782dd0494a648f602eb76b8ba9b3bc7936f0`입니다.
아래의 `ceac6258`, `597405eb`, `da651861`, `6e07ad8` 등은 각 변경/시험 당시의 이력이며 현재 기준으로 일괄 치환하지 않습니다.

- **과거 완료 검증:** 이 통합 소스에서 PostgreSQL 17 Flyway V1~V17 적용·복원, Spring build/JUnit **1,094/1,094**, 저장소 스텁 기반 Spring E2E **33/33**, WSL 회귀 **233/233**, Windows **226 통과·Linux 전용 7 skip**. 이번 문서 작업에서 재실행하지 않았습니다.
- **이번 신규 검증:** 현재 소스로 웹 이미지를 빌드하고 격리 DB/API/web에서 `nginx -t` 및 HTTP **17/17** smoke 통과. 실행 ID `c527d872489f4525978b6a86f9658de8`. 페이지·SPA·정적 asset·프록시·쿠키·CORS·API 경로의 11m 초과 413을 확인했습니다. 브라우저 UI 자동화·ACTIVE 권한 전체·업무 기능 검증은 아닙니다.
HTTP smoke는 WSL/Linux AMD64 host의 loopback에서 실행했습니다. Windows 브라우저 렌더링·자동화 결과가 아닙니다.

- **미검증 유지:** 실제 NLP FastAPI E2E, NLP 검색 품질, 실제 NLP index 영속 복구, ARM64, 운영 환경. 스텁의 HTTP 성공을 실제 모델 검증으로 확대하지 않습니다.

manifest는 `ceac6258` 소스 기준에서 생성한 `app/**/*.py`와 `requirements.lock`의 내용/목록·개별·bundle SHA를 검사합니다. 해당 NLP tree는 현재 `9ea9782`와 동일하며 이번에 manifest를 생성/갱신하지 않았습니다. Git HEAD, 원격 main, 당시 시험 HEAD 및 내용 manifest의 해시는 서로 다른 식별자입니다.

첫 smoke 시도는 external internal-network 구성에서 호스트 연결이 거부됐습니다. 서비스 health/`nginx -t` 성공과 별개인 시험망 문제로 기록을 보존했고, 새 일반 bridge/subnet·새 DB/PDF 경로로 바로잡아 위 17개 검사를 수행했습니다. 기능 코드·Compose를 수정하거나 기존 시험 DB를 재사용하지 않았습니다.

---

> API creation: use [the PDF storage preflight entrypoint](api-document-storage-preflight.md).
> Direct Compose up/run/start/restart commands below are historical or low-level
> examples and bypass the mandatory official launch checks. For deployment use
> application_compose.py up/create/run (with --nlp for the NLP overlay).
> create_host_path=false alone did not prevent missing-path creation in the
> observed WSL/Desktop environment; do not rely on it as a preflight.

## 9ea9782 기준 통합 준비 — 실행 결과와 구분


이번 통합본은 main `9ea9782dd0494a648f602eb76b8ba9b3bc7936f0` 기준입니다.
V16·V17은 이미 이 main에 포함된 SQL이며 신규 migration을 추가하지 않습니다.
이 인프라 변경은 SQL 자체가 아닌 fixture/제약·기본값/JSON/복원 후 identity 검증을 보완합니다.
실제 PostgreSQL 적용·복원 및 PDF/Spring 스텁 검증은 상단 기록을 따르며, 실제 NLP 모델·ARM64는 미검증입니다.

### PDF 저장소와 worker 실행

- `application.yaml`은 `DOCUMENT_STORAGE_DIR=/data/documents`를 API에 전달합니다.
- `API_DOCUMENTS_HOST_DIR`은 필수인 별도 bind 경로입니다. Compose에 `create_host_path: false`를 요청합니다. 자동 생성 방지는 공식 사전 검사 진입점에서 보완합니다. PostgreSQL, `/models`, NLP `/data`와 서로 다른 경로를 사용합니다.
- API Dockerfile의 UID/GID 10001 실행을 유지합니다. 경로는 API가 쓰기 가능해야 하며
  과거 파일 전용 UID 검증과 실제 Spring 업로드 검증은 구분합니다. API를 root로 바꾸거나 777을 사용하지 않습니다.
- 기본 db/api/web 구성은 `NLP_KNOWLEDGE_SYNC_ENABLED=false`, `DOCUMENT_INDEX_ENABLED=false`로
  NLP 없는 실행을 분리합니다. 질문 기능의 실제 NLP 호출 성공까지 보장한다는 뜻은 아닙니다.
- `nlp.yaml`을 추가하면 두 worker는 기본 true, 내부 주소는 `http://nlp:8000`, 토큰은
  양 서비스에 동일한 `NLP_SERVICE_TOKEN`입니다. `--profile nlp`로 NLP도 선택해야 합니다.
  오버레이만 추가하고 profile을 생략해도 API worker 설정은 적용되므로 준비 전에는 오버레이를 빼세요.
- 실제 Spring 키의 timeout 기본값은 connect 3s, ask 10s, document 60s, knowledge 30s입니다.
  문서·지식 timeout을 30s 미만으로 설정하면 해당 Spring client 설정 검증에 실패할 수 있습니다.
- `/api/auth/me` 401은 HTTP 응답 검사이며 DB·PDF 쓰기·NLP revision 준비 상태를 증명하지 않습니다.

Linux/WSL에서 **새 시험을 승인받은 뒤에만** 초기화하는 예시입니다. 아래는 이번 작업에서 실행하지 않았습니다.
기존 개발 경로에는 적용하지 마세요. `run_root`는 앞 절차에서 생성한 저장소 밖의 고유 시험 경로입니다.

```bash
# 기존 경로면 중단; 새 PDF 디렉터리만 생성하고 그 경로 하나에만 소유권 부여.
pdf_dir="$run_root/api-documents"
test ! -e "$pdf_dir" || exit 1
mkdir -m 0750 -- "$pdf_dir"
sudo chown 10001:10001 -- "$pdf_dir"
# 별도 env 파일의 API_DOCUMENTS_HOST_DIR에 pdf_dir의 절대 경로를 설정.
# POSTGRES_DATA_DIR 및 NLP_DATA_HOST_DIR과 같거나 서로 포함하는 경로는 사용하지 않음.
```

부모 환경의 `API_DOCUMENTS_HOST_DIR`, `DOCUMENT_STORAGE_DIR`, `DOCUMENT_INDEX_ENABLED`,
`NLP_KNOWLEDGE_SYNC_ENABLED` 및 timeout 변수도 의도치 않게 env 파일을 덮어쓰지 않도록 확인합니다.
Windows NTFS ACL과 Docker Desktop UID 매핑은 이 Linux 예시로 보장되지 않습니다.
Windows 실행은 승인된 별도 Linux 저장소 준비/권한 검증 후 진행하며, WSL 경로를 Windows CLI에
그대로 전달하지 않습니다. 파일시스템과 Docker CLI의 경로 표현을 맞춰야 합니다.

### 일관된 백업과 복원

기존 `pg_dump` 스크립트는 DB 전체를 보존하지만 원본 PDF와 NLP 파일을 포함하지 않습니다.
DB 단독 백업이 전체 문서 서비스 복구를 보장한다고 간주하지 마세요.

1. 승인된 유지보수 절차로 신규 업로드/삭제/질문·관리 쓰기와 두 worker를 멈추고 진행 중 작업이 끝나는지 확인합니다.
2. 같은 중지 구간에서 PostgreSQL dump, API `/data/documents`, NLP `/data/docs`와 `/data/kb`를 함께 보존합니다.
   모델 `/models`는 별도 캐시 정책을 유지하며 삭제·재다운로드하지 않습니다.
3. 파일 목록·해시·DB 백업 식별자를 같은 백업 기록에 남깁니다. 토큰·쿠키·원본 개인정보는 기록하지 않습니다.
4. 복원 시 worker를 끈 상태로 DB와 세 파일 저장소를 동일한 백업 시점으로 복원하고 UID 권한을 확인합니다.
5. DB의 문서 storage_key와 PDF 실제 파일, 삭제/색인 상태, Spring DB revision과 NLP `/health`의
   `kb_revision`을 비교합니다. 차이가 있으면 worker를 바로 켜지 말고 담당자와 재동기화합니다.
6. 실제 읽기/업로드/삭제·재시작 보존 및 동기화 확인 뒤 worker·쓰기 트래픽을 재개합니다.

V16·V17 추가 fixture는 기존 identity를 소비하지 않습니다. 원본/복원 DB에서 기존 44개 probe에
새 CHECK 실패 9회(제약 7개, 두 lease의 양방향 포함)와 NOT NULL 5회를 더합니다.
기본값·nullable·부분 인덱스 probe는 ROLLBACK되며, 새 14개 컬럼을 전체 JSON fingerprint에 포함합니다.
이 항목은 검사 코드 범위입니다. 이 코드의 실제 PostgreSQL 적용·복원 통과는 상단의 과거 완료 검증과 구분해 기록합니다.

---

> Validation history: the 597405eb / ff98da963346 results below are historical.
> A later isolated trial at da651861 (based on cf08d80c), run 367443fad359, passed
> Flyway V1-V8 and HTTP 11/11 with API/web/DB, then cleaned up its own resources.
> These historical trials were not runs on the then-checked local origin/main 6e07ad8d.
> For later V1~V17/API/stub and current web smoke results, use the current-history section above;
> actual NLP model E2E and ARM64 remain unverified.
> The historical source-policy update below did not change runtime configuration; the new section documents later PDF/worker changes.

# Spring Boot + PostgreSQL Compose 1단계

## 과거 검증 기록: 597405eb (당시 결과)

기준 HEAD: 597405ebf60fdbca01e552ed0b0fc43854bbae70.
기존 실제 시험 ff98da963346 결과를 반영한 것이며 이번 문서 수정에서 테스트를 재실행하지 않았습니다.
Windows + WSL2 Linux AMD64에서 NLP를 제외하고 새 프로젝트·독립 DB bind·임시 환경 파일을
사용했습니다. 현재 소스로 API·웹 이미지를 순차 빌드하고 DB → API → 웹을 순차 기동했으며,
세 서비스 모두 healthy였습니다. Flyway V1~V5 이력·파일명·체크섬·설치 순서·성공 여부 검증과
Nginx 경유 HTTP 11/11이 통과했습니다.

시험 프로젝트는 ax-webapi-597405e-ff98da963346이며 API 28080·웹 28081은 loopback에만 공개했습니다.
DB 호스트 포트는 공개하지 않았습니다. 소유권 검증 후 시험 컨테이너 3개·네트워크 1개를 정리했고,
시험 DB bind·env·로그와 기존 개발 DB·작업 파일을 보존했습니다.

당시 597405eb HEAD의 ACTIVE 계정 권한·업무 기능, 브라우저 자동화, ARM64 실행, 백엔드 수신 쿼리 원문,
실제 NLP 모델 기동 및 Spring Boot ↔ 실제 NLP FastAPI E2E는 미검증입니다. 저장소 스텁 E2E와 구분합니다.
이 실행은 전체 Gradle build/JUnit이나 재시작 영속성 시험을 다시 수행하지 않았습니다.
과거 브라우저·재시작 검증을 현재 HEAD에서 반복했다고 간주하지 않습니다.

기록 위치의 일반 예시는 $VALIDATION_ROOT/trial-ff98da963346/입니다.
VALIDATION_ROOT는 팀원이 선택한 저장소 외부 기록 경로이며 실제 자료를 이동했다는 뜻이 아닙니다.
공유 전 마스킹한 result.json·postcheck.json도 검토하고, 실제 env·비밀번호·쿠키·토큰은 공유하지 않습니다.

HTTP 항목별 결과와 CORS 계약은 [웹 통합 안내](react-spring-postgres-compose.md)를 참고합니다.

이 문서의 1단계 실행은 db api만 지정해 API와 PostgreSQL을 연결합니다. React, NLP, CI workflow는 변경하지 않습니다.
기존 compose.yaml, infra/compose/ci.yaml, 백엔드 코드, Flyway SQL을 그대로 사용합니다.

## 준비와 격리

Windows에서는 Docker Desktop의 Linux Engine과 WSL Ubuntu를 사용합니다. 아래 명령은
worktree의 저장소 루트에서 WSL Bash로 실행합니다. Mac에서는 ARM64 네이티브 실행을
별도 검증해야 하며, AMD64 성공을 M1 검증 완료로 취급하지 않습니다.

기존 개발 .env를 읽거나 덮어쓰지 않습니다. 새 프로젝트명만으로는 DB가 격리되지 않습니다.
POSTGRES_DATA_DIR도 저장소 밖의 새 Linux 파일시스템 경로여야 합니다. 기존 개발 DB 경로,
기존 테스트 디렉터리를 재사용하지 마세요. WSL /tmp가 tmpfs일 수 있으므로 DB 저장에
/home/<사용자>/ 아래 일반 디렉터리를 권장합니다. 가상 디스크의 표시 여유 공간 외에
Windows에서 실제 VHD가 놓인 디스크의 여유 공간도 확인합니다.

Docker 메모리 3.78GiB에서 실행 성공을 보장하지 않습니다. 빌드, API 실행, 기존 JUnit/CI를
순차 수행하고, 자원이 부족하면 중단합니다. 전역 Docker 설정이나 기존 컨테이너는 조작하지 않습니다.

아래 블록은 새 파일/폴더를 생성하므로 구현 검증 또는 실행 의도가 있을 때만 실행합니다.

```bash
umask 077
run_id="$(date +%Y%m%d%H%M%S)-$(openssl rand -hex 4)"
project="ax-api-integration-$run_id"
run_root="$(mktemp -d "$HOME/ax-api-integration.XXXXXXXX")"
env_file="$run_root/application.env"
cp infra/compose/application.env.example "$env_file"
mkdir "$run_root/postgres"
```

env_file에 다음 값을 설정합니다. 비밀번호는 출력하지 않는 편집기로 입력하거나, 로컬에서
생성한 충분히 긴 난수를 사용합니다. 환경 파일을 Git에 추가하거나 공유하지 않습니다.

- POSTGRES_DATA_DIR: 위 run_root/postgres의 절대 경로. 재실행 시 동일 시험 DB를 의도한 경우만 재사용.
- POSTGRES_PASSWORD, TEST_LOGIN_PASSWORD: 각각 새 임시 비밀번호.
- API_HOST_PORT: 사용하지 않는 호스트 포트. 예시 18080이며 필요 시 변경.
- AUTH_ALLOWED_ORIGINS: 실제 브라우저 출처와 일치. 포트를 바꿨다면 함께 변경.
- API_IMAGE: 반복 가능한 검증에서는 커밋과 실행 ID가 포함된 고유 태그 권장.

부모 셸에 있는 같은 이름의 변수가 --env-file보다 우선하므로 제거하고, Compose 선택 변수도
제거합니다. .env 자동 로딩을 차단하고 명시한 파일만 사용합니다.

```bash
unset COMPOSE_FILE COMPOSE_ENV_FILES COMPOSE_PROFILES COMPOSE_PROJECT_NAME
unset POSTGRES_DB POSTGRES_USER POSTGRES_PASSWORD POSTGRES_DATA_DIR
unset API_IMAGE API_HOST_PORT API_MEMORY_LIMIT API_CPU_LIMIT
unset AUTH_MODE TEST_LOGIN_PASSWORD AUTH_ALLOWED_ORIGINS SESSION_COOKIE_SECURE
export COMPOSE_DISABLE_ENV_FILE=1
compose=(docker compose --project-name "$project" --env-file "$env_file"
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml)
```

기존 ci.yaml은 수정하지 않고 재사용합니다. DB 호스트 포트와 자동 재시작을 제거하므로 기존
localhost:5432와 충돌하지 않습니다. API는 내부 네트워크의 db:5432로 접속합니다.
통합 시험 DB에 호스트 포트를 추가하는 것은 이번 구성의 기본 동작이 아닙니다.

## 설정 검사, 빌드, 시작

```bash
"${compose[@]}" config --quiet
"${compose[@]}" build api
"${compose[@]}" up -d --wait --wait-timeout 300 db api
"${compose[@]}" ps
```

전체 config, docker inspect의 환경변수, env_file 내용을 로그에 출력하지 마세요.
Dockerfile의 bootJar는 실행 JAR 패키징입니다. JUnit을 실행했다는 의미가 아니며, 테스트
실패 무시/비활성화 옵션은 사용하지 않습니다. 기존 JUnit 전체 검증은 아래 별도 절차로 실행합니다.

DB healthy 이후 API가 시작되고, Spring Boot가 Flyway를 실행합니다. 별도 SQL 초기화,
마이그레이션 컨테이너, 자동 시드 삽입은 없습니다. API 내부 포트는 8080이고 호스트 포트는
API_HOST_PORT로 지정합니다. API는 비관리자 UID 10001로 실행합니다.
런타임 JRE와 빌드 JDK 모두 Java 21입니다. 이미지에 AMD64 platform을 강제하지 않습니다.
API 메모리 기본 상한은 768m이며 힙 외 메모리도 필요하므로 실제 측정 후 조정합니다.

API healthcheck는 /api/auth/me의 미인증 401을 기대합니다. 이는 HTTP 응답 검증이고
DB 조회 가능 여부를 독립적으로 보장하지 않습니다. DB·Flyway 및 인증 요청을 함께 확인해야 합니다.
DB 장애 복구는 depends_on만으로 보장되지 않으며 재시작·재연결 시험이 필요합니다.

## 기능 및 영속성 확인

- 해당 과거 시험의 Flyway V1~V5 성공 이력, 파일명·체크섬은 기존 tests/infra/flyway_backup_restore.py 검증을 사용.
- 인증: POST /api/auth/test-login에 JSON(email, password, 신규 계정이면 name)과 허용 Origin 필요.
- 신규 이메일 로그인은 이 격리 DB에 승인 대기 계정을 생성. 운영/개발 계정이나 시드를 복사하지 않음.
- 응답의 JSESSIONID를 보관해 GET /api/auth/me 성공을 확인하고, 잘못된 비밀번호는 401 확인.
- API 재시작 뒤 같은 계정으로 다시 로그인. 현재 세션은 메모리 저장이므로 재시작 후 재로그인 필요.
- DB와 API 재시작 후 사용자 ID/상태와 Flyway 이력 불변을 확인. DB 호스트 폴더 파일 생성 확인.
- 기존 개발 DB 또는 PUBLIC/NLP 계정 권한은 변경하지 않음.

```bash
"${compose[@]}" restart api
"${compose[@]}" restart db
"${compose[@]}" up -d --wait --wait-timeout 300 db api
```

실제 비밀번호가 들어간 curl 명령을 셸 기록에 남기지 마세요. 시험 스크립트/클라이언트는
비밀번호를 환경 파일에서 메모리로 읽고 요청하며 요청 본문·쿠키를 출력하지 않도록 구성합니다.

## 기존 CI/JUnit 호환성

통합 시험 컨테이너를 종료한 후 순차 실행합니다. 기존 스크립트는 --ci에서 개발 DB/.env를
조회하지 않습니다. TMPDIR은 저장소 밖 일반 디렉터리를 사용합니다.

```bash
"${compose[@]}" down --timeout 30
mkdir "$run_root/ci" "$run_root/flyway"
TMPDIR="$run_root/ci" bash scripts/ci/postgres.sh
python3 -B -m unittest discover -s tests/infra -p 'test_*.py' -v
python3 -u -B tests/infra/flyway_backup_restore.py --ci --gradle-build \
  --test-root "$run_root/flyway"
```

Flyway 검사·fixture·백업/복원·영속성·시퀀스와 JUnit은 기존 스크립트로 검증합니다.
결과/로그는 시험 경로에 보존하며 자격증명이 포함될 수 있는 원본 파일을 Git에 넣지 않습니다.
이번 단계에서는 GitHub Actions 파일과 기존 PostgreSQL CI를 변경하지 않습니다.

## 종료 및 다음 실행

```bash
"${compose[@]}" stop --timeout 30
# 해당 시험의 컨테이너/네트워크도 제거하려는 경우:
"${compose[@]}" down --timeout 30
```

stop/down은 해당 프로젝트에만 적용하며 바인드 마운트의 데이터는 유지합니다.
down -v, volume prune, system prune, 데이터 폴더 삭제는 사용하지 않습니다.
프로젝트명, 환경 파일 경로와 run_root를 로컬에서 기록해 다음 실행 때 동일 시험을 선택합니다.
실제 시연 환경과 비밀번호의 준비는 별도 합의 후 진행합니다.
## Windows PowerShell에서 직접 실행

WSL Docker CLI 연결이 지연되는 경우 Windows PowerShell의 Docker CLI로 Linux 컨테이너를
실행할 수 있습니다. 먼저 Docker Desktop이 Linux Engine인지 확인합니다.
실제 검증에서는 Windows 임시 폴더의 별도 바인드 마운트도 사용합니다. NTFS 바인드의
DB 초기화·영속성은 환경별 확인이 필요하며, WSL Linux 경로를 Windows 경로로 그대로 넘기지 않습니다.

저장소 루트에서 아래와 같이 새 시험을 준비한 뒤 envFile의 빈 값과 새 데이터 경로를 설정합니다.

```powershell
$project = 'ax-api-integration-' + [guid]::NewGuid().ToString('N').Substring(0,12)
$runRoot = Join-Path $env:TEMP $project
New-Item -ItemType Directory -Path $runRoot -ErrorAction Stop | Out-Null
New-Item -ItemType Directory -Path (Join-Path $runRoot 'postgres') | Out-Null
$envFile = Join-Path $runRoot 'application.env'
Copy-Item -LiteralPath infra/compose/application.env.example -Destination $envFile
```

POSTGRES_DATA_DIR에는 새 postgres 폴더의 절대 경로를 슬래시(C:/...)로 지정합니다.
비밀번호 두 개와 허용 Origin을 설정한 다음, 부모 프로세스의 덮어쓰기 변수를 제거합니다.

```powershell
$keys = @('COMPOSE_FILE','COMPOSE_ENV_FILES','COMPOSE_PROFILES','COMPOSE_PROJECT_NAME',
  'POSTGRES_DB','POSTGRES_USER','POSTGRES_PASSWORD','POSTGRES_DATA_DIR',
  'API_IMAGE','API_HOST_PORT','API_MEMORY_LIMIT','API_CPU_LIMIT',
  'AUTH_MODE','TEST_LOGIN_PASSWORD','AUTH_ALLOWED_ORIGINS','SESSION_COOKIE_SECURE')
foreach ($key in $keys) { [Environment]::SetEnvironmentVariable($key, $null, 'Process') }
$env:COMPOSE_DISABLE_ENV_FILE = '1'
$composeArgs = @('--project-name', $project, '--env-file', $envFile,
  '-f', 'compose.yaml', '-f', 'infra/compose/ci.yaml', '-f', 'infra/compose/application.yaml')
docker compose @composeArgs config --quiet
# 위 명령의 종료 코드가 0인 경우에만 다음 명령을 순서대로 실행합니다.
docker compose @composeArgs build api
docker compose @composeArgs up -d --wait --wait-timeout 300 db api
docker compose @composeArgs ps
# 종료: 해당 시험만 중단하고 바인드 데이터는 보존합니다.
docker compose @composeArgs stop --timeout 30
```

각 명령이 실패하면 다음 단계로 넘어가지 마세요. 이 절차는 기존 .env, 기존 Compose
프로젝트, 개발 DB를 사용하지 않습니다. 빌드 실패/시간 초과를 JUnit 실패로 해석하지 않습니다.

## 과거 기록: 2026-11-04 로컬 검증

기준 main: ac5aa6815e141c53098591cc5635481da2e1897b.
worktree 브랜치: feat/infra/docker-compose-integration. Commit/Push/PR은 하지 않았습니다.

| 항목 | 실제 결과 |
| --- | --- |
| Windows Compose config --quiet | 통과 |
| 렌더링 설정 | db:5432, DB 호스트 포트 없음, 새 바인드 경로, service_healthy 의존성 확인 |
| 필수 변수 누락 거부 | POSTGRES_PASSWORD, POSTGRES_DATA_DIR, API_HOST_PORT, AUTH_ALLOWED_ORIGINS 통과 |
| 렌더링된 API Healthcheck Bash 문법 | 통과. 실제 HTTP 검증은 미완료 |
| Python 회귀 | WSL 43개 통과, Windows 41개 통과 및 Linux 전용 2개 조건부 제외 |
| 파일 정적 검사 | UTF-8/BOM 없음, 끝 개행, 공백, 임시 비밀번호 미포함 통과 |
| 첫 이미지 빌드 | 약 158초 후 외부 frontend gRPC 종료. 불필요한 syntax 지시문 제거 |
| 최종 Dockerfile 이미지 빌드 | 약 649초 후 Gradle 9.8.2 배포본 다운로드의 SSLHandshakeException으로 실패 |
| Windows 호스트 HEAD 검사 | 동일 Gradle 배포본 URL HTTP 200. 파일 다운로드는 수행하지 않음 |
| 기존 PostgreSQL CI 로컬 실행 | 실패: 새 DB 초기화 중 unhealthy. bootstrap 단계에서 제한 시간 내 준비 미완료 |
| API 컨테이너, DB 연결, Flyway V1/V2 | 이미지 미생성으로 미검증 |
| 인증 API, 재시작 후 영속성 | 이미지 미생성으로 미검증 |
| 실제 Gradle build/JUnit | 다운로드/DB 준비 선행 조건 미충족으로 이번에는 미실행 |
| ARM64/M1 | 미검증 |

설정/테스트를 성공으로 우회하지 않았습니다. TLS 검증을 끄거나 wrapper, 백엔드,
Flyway SQL, 기존 CI의 시간 제한을 변경하지 않았습니다. OOM을 입증하는 오류는 확인되지
않았으므로 네트워크/실행 환경 문제를 메모리 부족으로 확정하지 않습니다.

검증 자료는 저장소 밖에만 있습니다. 아래는 개인 경로를 제거한 일반 표기이며,
실제 기록 경로는 실행 담당자가 별도로 보관합니다. 기존 자료를 이동하거나 이름을 바꾸지 않았습니다.
- Windows: $VALIDATION_ROOT/stage1/
- WSL: $VALIDATION_ROOT/stage1-wsl/
- 원본 private-state.json에는 임시 비밀번호가 있으므로 공유/커밋하지 않습니다.
- 기존 PostgreSQL CI가 만든 컨테이너/네트워크는 기존 cleanup으로 제거됐으며 바인드 데이터는 보존.
- API는 시작하지 않았으며 기존 개발 DB/컨테이너/볼륨/.env는 조회 또는 변경하지 않았습니다.

다음 검증 전에 컨테이너 Java의 Gradle HTTPS 연결과 새 PostgreSQL 초기화 지연을
확인해야 합니다. 이를 해결한 뒤 이미지 빌드, API 인증/재시작, JUnit을 순차 재검증합니다.
실행 검증이 끝나기 전에는 전체 1단계가 검증 완료됐다고 판단하지 않습니다.

## 추가 진단 및 재검증: 2026-11-04

아래는 2026-11-04 당시 앞선 실패 이후의 결과입니다. 현재 HEAD의 결과와 구분합니다.
기존 실패 로그와 시험 데이터는 삭제하지 않았습니다.

### Gradle HTTPS/TLS 진단

- Wrapper URL은 기존 https://services.gradle.org/distributions/gradle-9.8.2-bin.zip 그대로입니다.
- Java 21.0.13 컨테이너에서 최초 요청은 SSLHandshakeException / SSL peer shut down incorrectly로 실패했습니다.
- 같은 컨테이너에서 downloads.gradle.org와 Maven Central의 인증서 검증은 성공했고 curl도 검증 오류 없이 응답했습니다.
- 이후 원래 URL, GitHub 리다이렉트, 최종 배포 주소까지 Java HEAD가 모두 성공했습니다.
- BuildKit 내부에서도 원래 Gradle URL, 플러그인 저장소, Maven Central HEAD가 HTTP 200으로 성공했습니다.
- Windows 기본 Python 신뢰 저장소에서 관측한 CA는 53개, Java 기본 저장소의 신뢰 앵커는 118개였습니다.
  둘 다 해당 공개 인증서를 검증했습니다. 개수 차이 자체를 오류 원인으로 판단하지 않습니다.
- 프록시 조회 정정: Docker API JSON은 HttpProxy/HttpsProxy 필드입니다. 대문자 HTTPProxy로 조회한
  최초 결과는 잘못된 값이었습니다. 실제 엔진에는 http.docker.internal:3128 내장 프록시가 있습니다.
  Windows HTTP_PROXY/HTTPS_PROXY와 이번 Java 진단 컨테이너의 프록시 환경변수는 없었습니다.
  엔진 이미지 전송과 Java 프로세스의 요청 경로를 동일하다고 가정하지 않습니다.
- 초기 연결을 종료한 주체/네트워크 구간까지는 확정하지 못했습니다. 이후 성공만으로 영구 해결을 보장하지 않습니다.
- 인증서 검증 비활성화, TLS 버전 강제 하향, CA 임의 추가, 프록시/전역 설정 변경은 하지 않았습니다.

이번 Dockerfile 변경은 전용 Gradle 캐시 마운트뿐입니다. 실패한 단계에서도 받아둔 Wrapper와
의존성을 재사용하기 위한 조치이며, TLS 장애 자체를 고치는 설정은 아닙니다.
캐시 데이터는 실행 이미지에 포함하지 않습니다.

### PostgreSQL unhealthy 진단

앞선 CI 컨테이너는 cleanup으로 이미 제거되어 당시 Healthcheck 상세 이력은 복구할 수 없습니다.
기존 미완료 시험 폴더는 보존했습니다. 소유자 UID 999와 데이터 폴더 권한 700을 확인했으며,
로그에도 권한 오류는 없었습니다.

새 프로젝트 ax-pg-diag-fc11302d65와 $run_root/postgres를 사용했습니다.
기존 Healthcheck 값을 바꾸지 않고 아래 상태를 확인했습니다.

- 시작 13:10:32 KST, 최종 TCP 준비 완료 13:11:53 KST: 약 81초.
- Healthcheck: ExitCode 2 / no response에서 ExitCode 0 / accepting connections로 변경.
- initdb의 bootstrap, post-bootstrap, 디스크 동기화, 임시 서버 종료, 최종 서버 시작이 정상 완료.
- 관측된 새 컨테이너 OOMKilled=false. 이전 실행의 OOM 여부를 이 값으로 소급 단정하지 않음.
- 확인된 직접 원인은 초기화가 완료되기 전 TCP 서버가 준비되지 않은 상태입니다.
  이전 실행이 더 느렸던 CPU/메모리/호스트 I/O 중 정확한 귀책은 미확정입니다.
- 공통 compose.yaml, ci.yaml과 Healthcheck 대기 값은 변경하지 않았습니다.

### 실제 성공한 검증

| 항목 | 결과 |
| --- | --- |
| Gradle bootJar | BUILD SUCCESSFUL, 19m 5s. 전체 build/JUnit 성공과 구분 |
| 첫 검증 명령 | 1200초 제한으로 export 시작 시 중단. 위 패키징 성공 기록은 보존 |
| 캐시 재사용 이미지 적재 | 38.5초, 종료 코드 0. 빌드 단계 CACHED, export/unpack 완료 |
| 실행 이미지 | Linux AMD64, ID 737297453c03cd5f2ced6d3060f36ab8265c6175cd0e0d470947030760d753f6 |
| 실행 계정 | UID/GID 10001:10001 |
| Flyway V1 | 파일명·체크섬 1395713713·설치 순서·성공 여부 일치 |
| Flyway V2 | 파일명·체크섬 -1868504925·설치 순서·성공 여부 일치 |
| 인증 | 미인증 401, 잘못된 비밀번호 401, 승인 대기 로그인 200, 세션 조회 200 |
| API 재시작 | 이전 세션 무효화 확인 후 재로그인, 동일 사용자 ID 유지 |
| DB/API 재시작 | 동일 사용자 ID, 해당 이메일 1행, Flyway 이력 불변 |
| 호스트 데이터 | Linux 바인드 경로 PG_VERSION=17 확인 |
| 기동 시간 | 최종 반복 시험 28.17초. 최초 cold 기동 231.79초와 구분 |
| 메모리 스냅샷 | API 261.3MiB/768MiB, DB 38.32MiB. 최대 사용량이 아님 |
| ARM64/M1 | 미검증 |

임시 검증기도 두 부분을 수정했습니다. 저장소의 백엔드나 인증 코드는 변경하지 않았습니다.

- Windows에서 WSL로 복잡한 인자를 전달할 때 --exec를 사용해 추가 셸의 변수 확장을 방지.
  앞선 root 접속 실패는 검증 인자 전달 문제였으며 Spring Boot DB 계정 설정 문제는 아니었습니다.
- API_HOST_PORT=0 시험에서는 재시작마다 실제 매핑 포트를 다시 조회.
  관측 포트는 32771, 32772, 32773이었으며 이전 포트 재사용으로 생긴 연결 거부를 수정했습니다.
  고정 포트 예시의 동작은 변경하지 않았습니다.

### 2026-11-04 당시 전체 Gradle build / JUnit: 미검증

해당 과거 시험에는 JUnit 테스트 실패로 판단할 결과가 없습니다. 아래 사전 준비에서 중단되어 실제 test 태스크는
실행되지 않았습니다. 성공이나 테스트 건너뛰기로 처리하지 않았습니다.

1. 임시 BuildKit secret의 Windows CRLF를 LF로 수정하고 생성 시 LF를 검사하도록 보완.
2. BuildKit 빌드 네트워크에서 Compose DB IP로의 TCP 사전 검사가 10초 제한으로 실패.
   host 네트워크 entitlement나 전역 설정 변경으로 우회하지 않았습니다.
3. 기존 CI처럼 Compose 전용 네트워크에서 JDK 컨테이너를 실행하려고 캐시만 복사한 시험 이미지를
   준비했으나, 캐시 복사 단계가 600초 제한을 초과했습니다. 원본 API 빌드 단계는 모두 CACHED였습니다.
   관찰된 복사 프로세스 RSS는 약 2.8MiB였고 OOM 오류는 확인되지 않았습니다.
4. 시간 초과 뒤 남은 이번 시험 Buildx 프로세스만 정확한 Dockerfile 경로와 이미지 태그로 식별해 중지.
   해당 복사 프로세스가 종료된 것도 확인했습니다. 추가 재빌드는 하지 않았습니다.

당시에는 전체 build/JUnit을 전용 네트워크의 JDK 시험 환경에서 후속 확인할 필요가 있었습니다.
기존 JUnit, Gradle 설정, CI workflow, Flyway 파일은 수정하지 않았습니다.
이 과거 결과를 현재 HEAD의 전체 통합 검증 결과로 표시하지 않습니다.

### Healthcheck와 후속 readiness 협의

/api/auth/me의 401은 HTTP 응답 확인입니다. 지속적인 DB 연결 가능 여부를 나타내지 않습니다.
이번 시험은 Flyway 이력 SQL과 실제 로그인/세션 조회를 별도로 실행해 DB 사용 가능성을 확인했습니다.

후속 개선은 백엔드 담당자와 DB 상태를 포함하는 전용 readiness, HTTP liveness 분리,
경로·접근 정책을 합의한 뒤 진행합니다. 현재 인증 동작이나 엔드포인트는 변경하지 않았습니다.

### 보존 및 진단 결과 파일

- 기존 개발 DB, 기존 .env, Docker 전역 설정, 운영 계정/권한/소유권은 변경하지 않았습니다.
- 이번 API/DB는 중지했고 시험 데이터와 두 시험 DB는 보존했습니다. 기존 미완료 CI 데이터도 보존했습니다.
- Windows 진단 결과 위치: $VALIDATION_ROOT/stage1/
  - runtime-result.json: 최종 API/DB/영속성 성공 결과.
  - build-verified-load-result.json, image-load-cached.log: 이미지 적재 성공.
  - image-build-verified.log: bootJar 성공 및 첫 export 제한 시간 기록.
  - junit-container-result.json: 전체 build/JUnit 미검증 및 준비 단계 실패.
- TLS 진단: $VALIDATION_ROOT/stage1-tls/
- private-state*.json, junit-private.env 등 임시 자격증명 파일은 Git/PR/공유 자료에 포함하지 않습니다.
- Commit, Push, PR 생성은 하지 않았습니다.

## Spring 메신저 발송 설정

시연 환경은 `DISCORD_WEBHOOK_URL`, 운영 환경은 `SLACK_WEBHOOK_URL` 중 한 값을 비공개 환경 파일에 설정합니다. 둘 다 비우면 발송이 비활성화됩니다. 두 값을 함께 설정하면 Spring 기동 시 설정 오류가 발생합니다. Discord는 `discord.com/api/webhooks/`, Slack은 `hooks.slack.com/services/` 경로의 HTTPS 웹훅 URL을 사용합니다. 기존 `discordapp.com/api/webhooks/` 주소를 설정하면 `discord.com`으로 발송합니다. URL 전체는 인증정보로 취급합니다.

일일 묶음 발송은 기본 오전 9시(KST)부터 시작합니다. Spring 설정 `portal.messenger.send-at`으로 시각(예: `09:00`)을 바꿀 수 있고, `portal.messenger.due-soon-business-days`로 임박 기준(기본 3영업일)을 바꿀 수 있습니다. 발송 시각 이후 기동하면 당일 건부터 처리합니다.

수신자별 하루 한 통을 보내며 맡은 역할의 내용을 한 메시지에 모읍니다. 재시도 가능한 실패는 최소 1분 간격으로 처음 시도를 포함해 최대 3회 처리합니다. 응답을 확인할 수 없거나 발송 중 서버가 중단된 건은 중복 위험 때문에 자동 재발송하지 않습니다. 발송 기록에는 웹훅 URL과 메시지 본문이 저장되지 않습니다.
