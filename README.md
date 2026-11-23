# 멋피스

과정을 등록하면 할 일과 마감일이 자동으로 생기고, 담당자·리더·관리자가 처리와 확인을 한곳에서 끝내는 교육 운영 업무 포털

**교육 과정 운영 담당자가 과정마다 반복되는 할 일을 챙길 때, 과정만 등록하면 할 일과 마감일이 저절로 만들어지고 완료와 확인까지 한 화면에서 끝냅니다.**

## 사용 흐름

1. 관리자가 과정 목록(CSV)을 올리면 미리보기로 오류를 확인한 뒤 적용합니다.
2. 사업별 템플릿에 따라 과정마다 할 일과 마감일이 만들어집니다. 마감일이 쉬는 날이면 직전 영업일로 앞당깁니다.
3. 담당자는 자기 할 일을 완료로 표시합니다.
4. 리더는 확인이 필요한 할 일을 확인하고, 필요하면 담당자 대신 완료합니다.
5. 업무 중 궁금한 점은 물어보기에 질문하면 사내 안내·문서에서 근거를 찾아 보여줍니다.

## 기능과 진행 상태

2026-11-16 기준입니다. 상태가 바뀌는 PR에서 이 표도 함께 고치겠습니다.

| 기능 | 서버 | 화면 |
| --- | --- | --- |
| 시험 로그인, 역할별 접근 | 완료 | 완료 |
| 과정 CSV 가져오기 (미리보기·적용·취소) | 완료 | 완료 |
| 과정 보기·수정, 담당 배정 | 완료 | 완료 |
| 템플릿 기반 할 일·마감일 생성, 공휴일 반영 | 완료 | 해당 없음 |
| 템플릿 수정·활성 관리, 기존 미완료 업무 반영 | 구현, 기준 종류 변경 제외 | 미연동 |
| 할 일 완료·리더 확인·취소 | 완료 | 관리자 경로만 연결, 나머지는 목업 |
| 담당자 홈·리더 홈 집계 | 완료 | 목업 |
| 물어보기 (근거 검색 → 즉답·되묻기·답 없음) | 완료, NLP 배포 구성 전 | 진행 전 |
| 문서 업로드·검색 | 완료 | 진행 전 |
| 마감 알림 (Discord 시연, Slack 운영) | 진행 전 | 진행 전 |
| Google 로그인 | 진행 전 | 진행 전 |

## 구성

```text
브라우저 ─ 웹 (React, :5173) ─ /api ─ 백엔드 (Spring Boot, :8080) ─ PostgreSQL 17
                                                └─ NLP 물어보기 (FastAPI, 내부 전용)
```

| 영역 | 기술 |
| --- | --- |
| 웹 | React 19, TypeScript, Vite, Ant Design, Tailwind CSS |
| 백엔드 | Java 21, Spring Boot 4, Flyway, Swagger (springdoc) |
| DB | PostgreSQL 17 (Docker Compose) |
| NLP | Python 3.12, FastAPI, sentence-transformers |
| CI | GitHub Actions (NLP, PostgreSQL) |

## 빠른 시작

필요한 것: Docker Desktop, JDK 21, Node.js 20.19 이상 또는 22.12 이상. NLP까지 실행하려면 Python 3.12도 필요합니다.

1. 설정 파일: `.env.example`을 `.env`로 복사하고 값을 채웁니다. 실제 비밀번호는 커밋하지 않습니다.
2. DB: 저장소 루트에서 `docker compose up -d db`
3. 백엔드: 환경 변수를 설정한 뒤 `apps/api`에서 `./gradlew developmentSeed`(처음 한 번), `./gradlew bootRun`
4. 웹: `apps/web`에서 `npm ci`, `npm run dev` → <http://localhost:5173>

백엔드 환경 변수는 `.env`에서 자동으로 읽히지 않습니다. 운영체제별 명령과 Swagger 로그인 확인은 [백엔드 로컬 실행](docs/development/backend-local.md)을 따라 주세요.

## 백엔드 환경 변수

로컬에서 API를 직접 실행할 때는 IntelliJ 실행 설정이나 실행 터미널에서 환경 변수를 전달합니다. 전체 설정과 운영체제별 예시는 [백엔드 로컬 실행 안내](docs/development/backend-local.md), 로컬 기본값은 [환경 변수 예시](.env.example)를 참고하세요.

| 영역 | 환경 변수 | 설정 용도 |
| --- | --- | --- |
| PostgreSQL | `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | API가 사용할 DB 접속 정보 |
| 로그인·세션 | `AUTH_MODE`, `TEST_LOGIN_PASSWORD`, `AUTH_ALLOWED_ORIGINS`, `SESSION_COOKIE_SECURE` | 로컬 시험 로그인 모드, 시험 비밀번호, 요청을 허용할 브라우저 Origin, HTTPS 세션 쿠키 설정 |
| NLP 연동 | `NLP_BASE_URL`, `NLP_SERVICE_TOKEN` | 내부 NLP 주소와 양쪽 서비스에서 사용하는 공통 토큰 |
| 문서 보관 | `DOCUMENT_STORAGE_DIR` | 업로드한 PDF를 저장할 폴더. 운영에서는 영속 저장소에 연결 |

## 백엔드 API 목록

아래는 기능별 대표 API입니다. 세부 권한, 요청·응답과 오류는 각 계약 문서에서 확인할 수 있습니다. 로컬 서버에서 [Swagger UI](http://localhost:8080/swagger-ui/index.html)를 열 수 있습니다.

| 기능 | 대표 API | 계약 |
| --- | --- | --- |
| 인증과 세션 | `POST /api/auth/test-login`, `GET /api/auth/me` | [인증](contracts/api/auth.md) |
| 과정과 템플릿 | `GET /api/admin/courses`, `GET /api/admin/templates` | [과정·템플릿](contracts/api/courses-and-templates.md) |
| CSV 가져오기 | `POST /api/admin/courses/import?dryRun=true` | [과정 가져오기](contracts/api/course-import.md) |
| 담당자·리더 홈과 일정 | `GET /api/home/assignee`, `GET /api/home/leader`, `PATCH /api/courses/{courseId}/schedule` | [일정·홈](contracts/api/schedule-and-home.md) |
| 할 일과 처리 이력 | `GET /api/tasks`, `GET /api/tasks/{taskId}/actions` | [할 일](contracts/api/tasks.md), [업무 불일치](contracts/api/task-issues.md) |
| 문서와 물어보기 | `POST /api/admin/documents`, `POST /api/questions` | [문서](contracts/api/documents.md), [물어보기](contracts/api/questions.md), [물어보기 관리](contracts/api/nlp-management.md) |
| 관리와 외부 연동 | `GET /api/admin/businesses`, `GET /api/admin/export`, `GET /api/admin/audit-logs` | [목록 관리](contracts/api/list-management.md), [설정 이관](contracts/api/settings-transfer.md), [감사 로그](contracts/api/audit-logs.md), [서비스 토큰·연동 API](contracts/api/integration.md) |

## 백엔드 테스트

로컬 개발 DB를 준비하고 [백엔드 로컬 실행 안내](docs/development/backend-local.md)에 따라 환경 변수를 설정한 뒤 실행합니다.

```sh
cd apps/api
./gradlew clean build jacocoTestReport businessRuleCoverageReport
```

- 전체 테스트 결과는 `apps/api/build/reports/tests/test/index.html`에서 확인합니다.
- 업무 규칙 커버리지는 `apps/api/build/reports/jacoco/businessRules/html/index.html`에서 확인합니다.
- 같은 할 일에 대한 동시 완료는 [T015 인수 테스트](apps/api/src/test/java/com/team1/portal/acceptance/custom/task/CustomTaskCompletionConcurrencyTest.java)에서 확인합니다.

## 문서

| 알고 싶은 것 | 문서 |
| --- | --- |
| 백엔드·DB 실행 | [백엔드 로컬 실행](docs/development/backend-local.md), [개발용 데이터 입력](docs/database/development-seed.md) |
| DB 구조·마이그레이션 | [데이터베이스 안내](docs/database/README.md) |
| 웹 화면·연동 상태 | [웹 README](apps/web/README.md) |
| 물어보기 동작·평가 | [NLP README](nlp/README.md) |
| API 요청·응답·권한·오류 | [API 계약](contracts/api/) |
| 요구사항 확정 내용 | [운영 측 질의응답 반영](docs/requirements/qa-2026-10-29.md) |
| 기본 데이터 | [더미팩 안내](seed/dummy-pack/README.md) |

## 폴더 안내

| 경로 | 용도 |
| --- | --- |
| `apps/web/` | 웹 애플리케이션 |
| `apps/api/` | Spring Boot 프로젝트 전체 (`build.gradle`, `src/` 등) |
| `nlp/` | 검색 NLP 서비스 |
| `seed/dummy-pack/` | 제공된 더미팩 원본 복사본 |
| `contracts/api/` | API 명세와 공통 규약 |
| `contracts/data/` | 데이터 참조 관계와 검증 규칙 |
| `infra/` | Compose 추가 설정, 프록시, 실행 환경 |
| `ops/` | 백업·복구·모니터링·스케줄링 |
| `scripts/` | 공통 실행 스크립트 |
| `tests/` | 서비스 전체 인수·통합·성능 테스트 |
| `docs/` | 설계 결정·요구사항·운영 문서 |

빈 폴더의 `.gitkeep`은 실제 파일을 추가할 때 삭제해도 됩니다.

## 협업 규칙

- 작업 현황: [1팀 작업판](https://github.com/users/mungn0603-code/projects/6) (파트별 보드, 일정은 [마일스톤](https://github.com/mungn0603-code/automation-portal/milestones))
- 브랜치: `타입/파트/영문-작업명` (예: `feat/back/course-api`)
- 커밋: `타입(파트): 한글 변경 내용` (예: `chore(common): 프로젝트 기본 구조 추가`)
- 파트: `front`, `back`, `nlp`, `infra`, `common`
- PR에는 변경 내용과 검증 결과를 작성하고 팀원 1명 이상 리뷰 및 CI 통과 후 병합합니다.
- 실행 방법이나 기능 상태가 바뀌는 PR은 이 README도 함께 고칩니다.

## 팀

| 이름 | GitHub | 맡은 부분 |
| --- | --- | --- |
| 문규남 | [mungn0603-code](https://github.com/mungn0603-code) | NLP, PM |
| 방효진 | [lllillly](https://github.com/lllillly) | 프론트엔드, UI/UX |
| 백민영 | [zer0p01nt](https://github.com/zer0p01nt) | 백엔드 |
| 신솔미 | [Shinsolmi](https://github.com/Shinsolmi) | 클라우드 |

seed 예시 데이터의 이름·숫자·규칙은 모두 제공받은 데이터이며 실제 조직·업무와 관계없습니다!
