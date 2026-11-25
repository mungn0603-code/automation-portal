# 백엔드 로컬 실행 안내

처음 실행하는 팀원을 위한 안내다. **DB 실행 → 개발 데이터 입력 → 백엔드 실행 → Swagger 로그인** 순서로 진행한다.
명령어는 별도 표시가 없으면 `compose.yaml`, `.env.example`, `apps/`가 있는 저장소 루트 기준이다.

| 서비스 | 로컬 주소 |
| --- | --- |
| PostgreSQL | `localhost:5432` |
| 백엔드 API | `http://localhost:8080` |
| Swagger | `http://localhost:8080/swagger-ui/index.html` |
| 프론트 (브라우저 연동 시) | `http://localhost:5173` |

`localhost`는 실행 중인 본인 PC다. 현재 Compose는 DB만 실행하므로 백엔드도 별도로 켜야 한다.

## 1. 준비

- JDK 21: `java -version`으로 확인
- Docker Desktop 실행: `docker compose version`으로 Compose 확인
- Gradle은 저장소의 Wrapper 사용. 별도 설치 불필요

## 2. 로컬 설정 파일 준비

저장소 루트에서 `.env.example`을 `.env`로 복사한다. 기존 `.env`가 있으면 덮어쓰지 않고 필요한 값만 확인한다.

macOS:

```zsh
cp -n .env.example .env
mkdir -p infra/runtime/postgres
```

Windows PowerShell:

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
New-Item -ItemType Directory -Force infra/runtime/postgres | Out-Null
```

`.env`를 편집한다. 아래 주소·계정은 기본값 기준이며, 변경했다면 서로 맞춰야 한다.

| 항목 | 설정 |
| --- | --- |
| `POSTGRES_DB` | `automation_portal_dev` |
| `POSTGRES_USER` | `automation_portal` |
| `POSTGRES_PASSWORD` | 본인 로컬 DB 비밀번호 |
| `POSTGRES_DATA_DIR` | `./infra/runtime/postgres` |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/automation_portal_dev` |
| `SPRING_DATASOURCE_USERNAME` | `automation_portal` |
| `SPRING_DATASOURCE_PASSWORD` | 위 `POSTGRES_PASSWORD`와 같은 값 |
| `AUTH_MODE` | `test` |
| `TEST_LOGIN_PASSWORD` | 팀에서 공유받은 공통 시험 로그인 비밀번호 |
| `AUTH_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:8080` |
| `SESSION_COOKIE_SECURE` | 로컬 HTTP는 `false` |

DB 이름·계정을 바꾸면 JDBC URL·사용자도 맞춘다. POSTGRES_DATA_DIR을 바꾸면 해당 실제 폴더를 미리 만든다.
DB 비밀번호와 시험 로그인 비밀번호는 다른 용도이며 실제 값은 Git에 올리지 않는다.
`.env`는 Compose가 읽지만, IntelliJ·터미널의 Spring Boot 실행에는 자동 전달되지 않는다.

NLP 호출 설정은 아래 환경변수로 전달한다. 사용자 질문은 [물어보기 API](../../contracts/api/questions.md)에서 받고 내부 `/v1/ask`로 전달한다.
NLP 호출기 생성은 네트워크에 접속하지 않는다. 일반 서버는 시작 후 지식 자동 반영을 실행하며, NLP가 없으면 실패 상태를 기록하고 복구를 재시도한다. 독립 실행 시 자동 반영을 끄려면 `NLP_KNOWLEDGE_SYNC_ENABLED=false`로 설정한다.

| 항목 | 기본값·용도 |
| --- | --- |
| `NLP_BASE_URL` | `http://localhost:8000`. 실제 NLP 서버 HTTP(S) 주소 |
| `NLP_SERVICE_TOKEN` | 기본 빈 값. NLP 서버와 동일한 토큰을 지정해야 인증된 호출 가능 |
| `NLP_CONNECT_TIMEOUT` | `3s`. 연결 제한 시간, 0보다 큰 Duration |
| `NLP_READ_TIMEOUT` | `10s`. 질문 응답 제한 시간, 0보다 큰 Duration |
| `NLP_KNOWLEDGE_READ_TIMEOUT` | `30s`. 전체 지식 교체 응답 제한 시간, 30초 이상 Duration |
| `NLP_KNOWLEDGE_SYNC_ENABLED` | `true`. 커밋 후 자동 반영·정기 복구 활성화. 개발 시드·웹 서버 없는 일회성 기동에서는 제외 |
| `NLP_KNOWLEDGE_SYNC_DELAY` | `PT1S`. 대기 작업 확인 간격 |
| `NLP_KNOWLEDGE_SYNC_INITIAL_DELAY` | `PT1S`. 서버 시작 후 첫 복구 확인까지 대기 시간 |

토큰은 실제 실행 환경에만 넣는다. 시간 제한은 초기 설정값이며 실제 NLP 연동 성능을 검증한 수치가 아니다.

컨테이너에서 실행할 때는 실제 서비스 구성에 맞춰 주소를 바꾼다. 리다이렉트는 자동으로 따라가지 않는다.

질문·관리 API와 지원 범위는 [물어보기 명세](../../contracts/api/questions.md), 서비스 오류는 [공통 오류](../../contracts/api/errors.md)를 따른다.
실제 NLP·Compose 통합 검증은 별도로 수행한다.

### 담당자 홈 집계

`HOME_DUE_SOON_BUSINESS_DAYS`는 오늘 다음부터 세는 임박 영업일 수다. 기본 2이며 0~30을 허용한다.
주말과 DB에 등록된 공휴일·회사 휴무일을 제외한다. 홈 응답의 `today`는 KST 기준이다.

### 질문 기록 정기 정리

보관 기간은 관리자 API로 지정하고 기본값은 삭제 안 함이다. 실행 설정은 환경변수로 전달한다.

| 환경변수 | 기본값·의미 |
| --- | --- |
| QUESTION_RETENTION_CLEANUP_ENABLED | true. false이면 정기 작업 비활성화 |
| QUESTION_RETENTION_CLEANUP_DELAY | PT10M. 이전 정리 주기 완료 후 대기 간격, 0보다 큰 ISO-8601 Duration |
| QUESTION_RETENTION_CLEANUP_INITIAL_DELAY | PT1M. 서버 시작 후 최초 대기 시간, 0 이상 ISO-8601 Duration |
| QUESTION_RETENTION_CLEANUP_BATCH_SIZE | 1000. 한 배치 트랜잭션에서 삭제할 최대 기록 수, 양수 int |

각 주기에 배치 삭제 건수가 BATCH_SIZE보다 작아질 때까지 반복한다. 배치마다 별도 트랜잭션으로 현재 보관 설정을 다시 읽는다. 보관 설정이 null이면 삭제하지 않고, 미처리 답 없음은 기간과 관계없이 보존한다.
배치 실패 시 해당 주기를 중단하고 로그에 남긴 뒤 다음 주기에 다시 실행한다. 이전 배치에서 완료한 삭제는 유지된다. development-seed 프로필과 자동 테스트에서는 정기 작업을 비활성화한다.

## 3. DB 실행

저장소 루트에서 실행한다. macOS·Windows 명령은 동일하다.

```sh
docker compose config --quiet
docker compose up -d db
docker compose ps db
```

DB 상태가 `healthy`인 것을 확인하고 다음 단계로 진행한다. 시작 중이면 잠시 후 `docker compose ps db`로 다시 확인한다.
기존 DB는 `.env`의 비밀번호만 바꿔도 DB 비밀번호가 변경되지 않는다.
DB 설정·접속 문제는 [PostgreSQL 개발 환경](../deployment/postgresql.md)을 참고한다.

## 4. 백엔드 실행

IntelliJ 또는 터미널 중 한 방법을 선택한다.

### A. IntelliJ

`apps/api/build.gradle`이 Gradle 프로젝트로 연결되고 JDK가 21로 설정돼 있는지 확인한다.

1. 실행 → 구성 편집(Edit Configurations) → `+` → 애플리케이션(Application)을 선택한다.
2. 이름을 `API 서버`, Main class를 `com.team1.portal.PortalApplication`으로 지정한다.
3. 클래스패스는 `apps/api`의 main 모듈을 선택한다.
4. 환경 변수(Environment variables)에 아래 값을 입력한다. 항목이 숨겨져 있으면 옵션 수정(Modify options)에서 표시한다.

```text
SPRING_DATASOURCE_URL=jdbc:postgresql://localhost:5432/automation_portal_dev
SPRING_DATASOURCE_USERNAME=automation_portal
SPRING_DATASOURCE_PASSWORD=<본인 DB 비밀번호>
AUTH_MODE=test
TEST_LOGIN_PASSWORD=<공통 시험 비밀번호>
AUTH_ALLOWED_ORIGINS=http://localhost:5173,http://localhost:8080
SESSION_COOKIE_SECURE=false
```

`<...>`는 설명용 표시다. 실제 값으로 바꾸고, 입력 값에 따옴표는 넣지 않는다.

**처음에는 개발용 데이터를 입력한다.** 위 실행 설정을 복제해 이름을 `개발용 데이터 입력`,
Main class를 `com.team1.portal.global.seed.DevelopmentSeedCommand`로 바꾼다. 환경 변수는 유지하고 프로그램 인자는 비운다.
이 설정을 실행하면 데이터를 입력한 뒤 종료 코드 0으로 끝난다. 재실행 시 원본 계정·목록을 동기화하며 중복 생성하지 않는다. 기존 과정·할 일은 유지한다.

시드 실행도 Spring을 시작하므로 DB가 비어 있다면 그 단계에서 마이그레이션이 먼저 적용된다.
이후 `API 서버` 설정을 실행한다. `Started PortalApplication` 로그와 8080 포트가 유지되는지 확인한다.
시드 실행은 입력 후 종료되므로 시드만 실행한 상태에서는 Swagger가 열리지 않는다.

### B. 터미널

IntelliJ 실행 설정의 환경 변수는 터미널에 공유되지 않는다. 실행할 터미널에서 별도로 설정한다.
아래 명령은 저장소 루트 기준이며, 기본 DB 이름·계정을 변경했다면 명령도 맞춘다.

macOS 기본 zsh:

```zsh
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/automation_portal_dev'
export SPRING_DATASOURCE_USERNAME='automation_portal'
read -s 'SPRING_DATASOURCE_PASSWORD?DB 비밀번호: '
echo
export SPRING_DATASOURCE_PASSWORD
export AUTH_MODE=test
read -s 'TEST_LOGIN_PASSWORD?공통 시험 비밀번호: '
echo
export TEST_LOGIN_PASSWORD
export AUTH_ALLOWED_ORIGINS='http://localhost:5173,http://localhost:8080'
export SESSION_COOKIE_SECURE=false

cd apps/api
# 최초 준비 또는 필요한 테스트 데이터가 없을 때
bash ./gradlew developmentSeed
# 서버 실행. 이 터미널을 켜 둔다.
bash ./gradlew bootRun
```

Windows PowerShell:

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://localhost:5432/automation_portal_dev'
$env:SPRING_DATASOURCE_USERNAME = 'automation_portal'
$backendDbPassword = Read-Host 'DB 비밀번호' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $backendDbPassword).Password
Remove-Variable backendDbPassword
$env:AUTH_MODE = 'test'
$backendTestPassword = Read-Host '공통 시험 비밀번호' -AsSecureString
$env:TEST_LOGIN_PASSWORD = [System.Net.NetworkCredential]::new('', $backendTestPassword).Password
Remove-Variable backendTestPassword
$env:AUTH_ALLOWED_ORIGINS = 'http://localhost:5173,http://localhost:8080'
$env:SESSION_COOKIE_SECURE = 'false'

cd apps/api
# 최초 준비 또는 필요한 테스트 데이터가 없을 때
.\gradlew.bat developmentSeed
# 서버 실행. 이 터미널을 켜 둔다.
.\gradlew.bat bootRun
```

새 터미널에서는 환경 변수를 다시 설정한다. `Started PortalApplication` 로그가 나오면 서버를 켜 둔 채 Swagger를 연다.
IntelliJ와 터미널에서 동시에 실행하면 8080 포트가 충돌할 수 있다.

## 5. 관리자 로그인 후 Swagger 열기

같은 브라우저에서 [웹 개발 서버](../../apps/web/README.md)에 접속해 `admin01@example.com`과 공통 시험 비밀번호로 로그인한다. 웹과 API는 둘 다 `localhost` 주소를 사용한다. 로그인 후 `http://localhost:8080/swagger-ui/index.html`을 연다.

Swagger UI와 OpenAPI JSON·YAML은 활성 관리자 세션으로 열 수 있다. 세션이 없으면 401, 관리자 권한이 없으면 403을 반환한다.

기존 사용자는 이름을 생략할 수 있다. 처음 쓰는 이메일은 `name`이 필요하며 승인 대기로 생성된다.

| 테스트 이메일 | 상태·용도 |
| --- | --- |
| `admin01@example.com` | 활성 관리자 |
| `lead01@example.com` | 활성 리더 |
| `user01@example.com` | 활성 담당자 |
| `viewer01@example.com` | 열람 전용 역할 응답 확인 |
| `user14@example.com` | 비활성 계정, 로그인 시 403 |
| `new01@example.com` | 승인 대기 계정 |

계정별 비밀번호가 아닌 같은 공통 시험 비밀번호를 사용한다. 시드의 입력·재실행 규칙은 [개발용 데이터 안내](../database/development-seed.md)를 참고한다.

관리자로 로그인한 뒤 `GET /api/auth/me`를 호출해 200을 확인한다. `POST /api/auth/logout`에서 204를 받은 뒤 다시 문서를 열면 401이 반환된다.
Swagger가 로그인 쿠키를 자동 전송하므로 Authorize에 토큰을 입력할 필요는 없다.
로그아웃 204 응답에는 본문이 없다. PENDING 계정은 로그인·`/me`만 가능하고 업무 API는 403이다.
관리자 로그인 후 사업 ID는 `GET /api/options/businesses`에서 조회한다. 데이터 ID를 고정값으로 가정하지 않는다.

## 6. 브라우저 프론트 연동 시 추가 설정

프론트는 별도로 `apps/web`에서 실행한다. [프론트 실행 안내](../../apps/web/README.md)를 참고한다.
백엔드와 DB를 켜 둔 상태에서 `http://localhost:8080/api/auth/...`로 직접 호출한다.

```ts
fetch('http://localhost:8080/api/auth/me', {
  credentials: 'include',
})
```

Axios는 `withCredentials: true`를 사용한다. Vite 프록시 설정은 필요하지 않다.
프론트가 5173 이외의 포트를 사용하면 실제 Origin을 `AUTH_ALLOWED_ORIGINS`에 추가하고 백엔드를 재시작한다.
호스트는 `localhost`로 통일한다. 쿠키 연결에서 `127.0.0.1`과 혼용하지 않는다.

## 7. 종료·문제 확인

- 서버: IntelliJ 중지 버튼 또는 터미널의 `Ctrl+C`.
- DB: 저장소 루트에서 `docker compose stop db`. 다음 실행은 `docker compose up -d db`.

| 증상 | 확인 |
| --- | --- |
| `'url' must start with "jdbc"` | 실행 환경의 SPRING_DATASOURCE_URL 값과 환경 변수 전달 여부 |
| DB 연결 거부·인증 실패 | DB healthy 여부, 주소·계정·비밀번호 일치 여부 |
| 시험 모드에서 서버 시작 실패 | TEST_LOGIN_PASSWORD 누락·공백 여부 |
| 로그인 404 TEST_LOGIN_DISABLED | AUTH_MODE가 test인지 확인 |
| 브라우저 CORS 오류 | 실제 프론트 Origin, AUTH_ALLOWED_ORIGINS, 변경 후 백엔드 재시작 여부 |
| 로그인 후 me가 401 | `credentials: 'include'` 또는 `withCredentials: true` 설정, 호스트 통일 여부 |
| 8080 포트 사용 중 | 기존 백엔드 실행 여부 확인 |
| 기존 DB의 V2/V5 적용 실패 | [기존 DB 이관 확인](../database/v2-migration.md)을 참고해 담당자와 조율 |
| Flyway checksum 불일치 | 연결한 DB·브랜치·적용 이력 확인. 적용된 SQL 수정이나 임의 repair로 넘기지 않음 |
| 로그인은 되는데 업무 API가 403 | `/me`의 상태·역할·배정 범위 확인. PENDING·VIEWER는 쓰기 불가 |
| Swagger 접속 불가 | 시드 대신 PortalApplication을 실행했는지, 시작 실패 로그·8080 포트 확인 |

기존 DB 오류를 해결하려고 데이터 폴더를 지우거나 적용된 마이그레이션 SQL을 수정하지 않는다.

API 요청·응답과 오류 분기는 [인증 API](../../contracts/api/auth.md),
개발용 통합 시드는 [개발용 데이터 입력 안내](../database/development-seed.md)를 참고한다.

## 8. 빌드·테스트

DB가 healthy이고 같은 DB 환경변수를 설정한 터미널에서 실행한다. 전체 테스트에는 PostgreSQL이 필요하다.
테스트는 본인 로컬 개발 DB에서 실행하며 운영·공용 DB를 지정하지 않는다.

macOS·Linux:

```sh
cd apps/api
bash ./gradlew clean build
```

Windows PowerShell:

```powershell
cd apps/api
.\gradlew.bat clean build
```

이미 apps/api에 있다면 cd는 생략한다. `BUILD SUCCESSFUL`을 확인한다.
실패 상세는 `apps/api/build/reports/tests/test/index.html`에서 확인하고, 수정 후 같은 명령을 다시 실행한다.
빌드 성공과 서버 기동은 별도 확인이다. 서버는 4절의 실행 설정 또는 bootRun으로 시작한다.

### 문서 파일 저장 폴더

`DOCUMENT_STORAGE_DIR`은 PDF를 보관할 폴더이며 기본값은 `./data/documents`다. 상대 경로는 API 프로세스의 작업 폴더 기준이다. 운영에서는 컨테이너 밖 영속 폴더를 절대 경로로 연결하고 백업에 포함한다.
파일 저장 시에 폴더를 생성한다. 파일 크기는 기존 `spring.servlet.multipart.max-file-size`(기본 10MiB)를 따르며 PDF 확장자·헤더를 검사한다. PDF 파싱·텍스트 유무는 NLP 색인 단계에서 판정한다.

문서 API·상태·재시도는 [문서 API 명세](../../contracts/api/documents.md)를 따른다. 시드 PDF 4개는 앱 자원에 포함해 저장 키와 연결하며 시드 실행 자체는 NLP를 호출하지 않는다.

| 환경변수 | 기본값·의미 |
| --- | --- |
| NLP_DOCUMENT_READ_TIMEOUT | 60s. PDF 색인 전용 응답 제한 시간, 30초 이상 |
| DOCUMENT_INDEX_ENABLED | true. 커밋 후 색인·삭제 정리와 미완료 복구. 개발 시드·비웹 일회성 기동 제외 |
| DOCUMENT_INDEX_DELAY | PT1S. 다음 대기 작업 확인 간격 |
| DOCUMENT_INDEX_INITIAL_DELAY | PT1S. 서버 시작 뒤 첫 작업 확인까지 대기 |

NLP의 지식·색인 파일은 NLP_DATA_DIR의 영속 폴더에 보관해야 한다. 해당 데이터가 유실되면 원본을 복원하고 문서 재시도로 색인을 다시 만든다. 운영 백업은 DB·업로드 폴더·NLP 데이터를 함께 포함한다.
