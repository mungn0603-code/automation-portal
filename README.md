<div align="center">

<img src="apps/web/public/images/logo.png" width="88" alt="멋피스 로고">

# 멋피스

**과정만 등록하면, 할 일은 포털이 챙깁니다.**

교육 과정을 등록하면 할 일과 마감일이 저절로 생기고,<br>
담당자의 완료부터 리더의 확인까지 한 화면에서 끝내는 교육 운영 업무 포털입니다.

자동화 시스템 탑재 프로젝트 · 1팀

[![PostgreSQL CI](https://github.com/mungn0603-code/automation-portal/actions/workflows/postgresql-ci.yaml/badge.svg)](https://github.com/mungn0603-code/automation-portal/actions/workflows/postgresql-ci.yaml)
[![NLP CI](https://github.com/mungn0603-code/automation-portal/actions/workflows/nlp-ci.yaml/badge.svg)](https://github.com/mungn0603-code/automation-portal/actions/workflows/nlp-ci.yaml)
[![NLP Source Integrity](https://github.com/mungn0603-code/automation-portal/actions/workflows/nlp-integrity-ci.yaml/badge.svg)](https://github.com/mungn0603-code/automation-portal/actions/workflows/nlp-integrity-ci.yaml)

[**빠른 시작**](#빠른-시작) · [인수 기준 대응](#받을-때-확인하는-것) · [API](#api) · [작업판](https://github.com/users/mungn0603-code/projects/6) · [마일스톤](https://github.com/mungn0603-code/automation-portal/milestones)

</div>

<p align="center">
  <img src="docs/images/leader-home.png" width="860" alt="리더 홈: 확인 범위별 기한 지남·확인 대기 건수, 리더 알림, 처리 기록, 과정별 진행률">
</p>

## 왜 만들었나

교육 과정 하나를 운영하면 날짜가 정해진 할 일이 수십 개 생깁니다. 지금은 담당자가 달력과 문서를 보며 직접 챙기고, 주말·공휴일이 끼면 마감을 다시 계산합니다. 누가 언제 처리했는지 한눈에 보이지 않고, 필요한 규정은 문서를 뒤져서 찾습니다.

멋피스는 이 일을 대신해 **마감일을 틀리지 않고, 처리 기록을 지우지 않고, 물어보면 근거를 찾아 주는 것**을 목표로 합니다. 결과물은 검토 뒤 실제 시범 운영에 쓰이므로, 돌아가는 것뿐 아니라 이어받을 수 있게 만드는 데 무게를 둡니다.

## 사용 흐름

1. **과정 등록**: 관리자가 과정을 직접 입력하거나 CSV로 올립니다. CSV는 미리보기에서 오류를 모두 고쳐야 적용됩니다.
2. **할 일 생성**: 사업별 템플릿에 따라 과정마다 할 일과 마감일이 만들어집니다. 마감이 토·일·공휴일이면 직전 영업일로 당기고 당긴 사유를 남깁니다.
3. **완료 체크**: 담당자는 자기 할 일을 완료로 표시하고 메모를 남깁니다.
4. **리더 확인**: 리더는 처리 기록을 보고 확인하거나, 필요하면 담당자 대신 완료합니다. 취소도 기록으로 쌓고 지우지 않습니다.
5. **물어보기**: 업무 중 궁금한 점을 질문하면 등록된 안내·문서 구절에서 근거를 찾아 보여 줍니다.

역할은 담당자 → 리더 → 관리자 순서로 넓어집니다. 같은 화면이라도 역할에 따라 보이는 과정과 할 수 있는 일이 다르고, 권한은 화면이 아니라 서버에서 막습니다.

| 담당자 홈 | 과정별 할 일 |
| --- | --- |
| <img src="docs/images/assignee-home.png" alt="담당자 홈: 내 알림, 달력, 날짜별 할 일"> | <img src="docs/images/tasks.png" alt="과정별 할 일: 단계별 목록, 주말이라 11/14(토)에서 11/13(금)로 당긴 마감과 사유, 월 주기"> |
| 기한 지난 일과 날짜별 할 일을 한 화면에서 봅니다. | 마감이 쉬는 날이면 직전 영업일로 당기고 사유를 함께 보여 줍니다. |
| **과정·담당 배정 (관리자)** | **물어보기 관리 (관리자)** |
| <img src="docs/images/admin-courses.png" alt="과정·담당 배정: 과정 목록, CSV로 가져오기, 보관 목록"> | <img src="docs/images/admin-intents.png" alt="물어보기 관리: 답 없음 질문, 의도, Q&A, 통계, 평가 탭"> |
| 과정을 직접 넣거나 CSV로 가져오고 영역별 담당을 배정합니다. | 의도·Q&A를 고치면 물어보기에 자동 반영되고, 통계와 평가도 여기서 봅니다. |

화면은 저장소의 시드 데이터(`developmentSeed`)로 11-25에 찍었고, 담당자 홈과 과정별 할 일은 11-26 화면으로 바꿨습니다. 이름과 과정은 모두 예시입니다. 메모리 부족으로 물어보기(NLP)는 띄우지 않아 물어보기 관리 위쪽 상태가 `반영 대기`로 보입니다.

## 어떻게 동작하나

```mermaid
flowchart LR
  U["브라우저<br>(PC·휴대폰)"] --> W["웹<br>React · Nginx"]
  W -- "/api" --> A["백엔드<br>Spring Boot"]
  A --> D[("PostgreSQL 17")]
  A --> P[("PDF 저장소")]
  A -- "내부 전용<br>서비스 토큰" --> N["NLP 물어보기<br>FastAPI"]
```

- **마감일은 서버가 계산해 저장합니다.** 영업일 당김·월 주기·당긴 사유를 서버가 정하고, 화면은 저장된 값을 표시만 합니다([마감일 보정](contracts/api/deadline-adjustment.md)).
- **기록은 지우지 않고 쌓습니다.** 완료·확인·취소는 원본을 덮어쓰지 않는 이력으로 남고, 일정·템플릿이 바뀌면 미완료 업무만 다시 계산합니다. 완료 업무와 어긋나면 불일치로 따로 기록합니다([완료 업무 불일치](contracts/api/task-issues.md)).
- **권한은 서버에서 막습니다.** 요청마다 현재 역할·범위·버전을 검사하고, 버튼을 숨기는 것에 기대지 않습니다([인증과 사용자](contracts/api/auth.md), [OWASP 점검](docs/security/owasp-top10-audit.md)).
- **물어보기는 답을 지어내지 않습니다.** 등록된 근거를 그대로 돌려주고, 애매하면 되묻고, 없으면 없다고 말합니다. 유료 외부 AI 없이 내려받은 모델로 CPU에서 돕니다([NLP README](nlp/README.md)).

## 받을 때 확인하는 것

의뢰 브리핑의 인수 기준과 지금 대응 상태입니다. 검증하지 않은 항목은 미검증으로 적습니다.

| 인수 기준 | 대응 | 상태 |
| --- | --- | --- |
| 마감 계산이 정확하고 당긴 사유가 보이는가 | 서버 영업일 계산, 보정 결과와 사유 저장 | 구현. 공휴일은 특일 API로 자동 수집하고 회사 휴무일은 관리자가 등록 ([F13](https://github.com/mungn0603-code/automation-portal/issues/63)) |
| 기록이 지워지지 않는가 | 처리·취소 이력 보존, 처리 이력이 있는 과정은 삭제 대신 보관 | 구현 |
| 권한 우회가 불가능한가 | 서버 측 역할·범위 검사, Origin 검사 | 구현, [점검 기록](docs/security/owasp-top10-audit.md) |
| 엉뚱한 답을 자신 있게 보여 주지 않는가 | 확신이 낮으면 되묻기·답 없음 | 봉인 세트에서 답 있는 질문의 즉답 오답 0 (아래 표) |
| 비개발자가 매뉴얼만 보고 운영할 수 있는가 | [관리자 매뉴얼](docs/admin-manual/README.md), 물어보기 [관리자 안내](nlp/docs/admin-manual.md) | 작성 완료. 팀 내 시연 영상으로 검증 ([N10](https://github.com/mungn0603-code/automation-portal/issues/96)) |
| 운영 Mac에서 한 번에 실행되는가 | 전체 구성 실행기 [application_compose.py](docs/deployment/compose-fullstack-n87.md), 재시작 정책 `unless-stopped` | Linux/WSL에서만 검증, macOS 미검증 ([N01](https://github.com/mungn0603-code/automation-portal/issues/87)) |

### 얼마나 맞는지 어떻게 확인했나

| 확인 | 결과 |
| --- | --- |
| 물어보기 봉인 세트 v4, 답 있는 질문 | 90건 중 89건 최종 정답(98.9%), 즉답 오답 0 ([NLP 평가](nlp/README.md#평가)) |
| 물어보기 봉인 세트 v4·v5, 답 없는 near 질문 | v4 25건 중 3건, v5 35건 중 6건을 바로 답함. 나머지는 되묻기·답 없음 ([한계](nlp/README.md#한계와-쓰면-안-되는-곳)) |
| 웹 | 프론트 QA 케이스 54건 통과 (권한, 연타와 동시 수정, 입력과 보안, 화면 흐름, 오류와 반응형). 역할 3개, 56개 화면을 PC와 모바일로 점검해 오류 0건. 커밋된 Jest/Playwright 자동 테스트 스위트가 아닌 수동·Playwright 검증 기록으로 관리 ([QA 검증 기록](apps/web/docs/qa.md)) |
| 백엔드 | PR마다 JUnit·Gradle 빌드·Flyway 적용·백업 복원을 PostgreSQL CI에서 실행 |
| NLP | PR마다 테스트와 소스 해시 검사 (NLP CI, NLP Source Integrity) |

로컬에서 업무 규칙 테스트와 커버리지를 재현하는 방법은 [검증 안내](apps/api/README.md#검증)에 있습니다.

## 빠른 시작

필요한 것: Docker Desktop, JDK 21, Node.js 20.19 이상 또는 22.12 이상. NLP까지 실행하려면 Python 3.12도 필요합니다.

1. 설정 파일: `.env.example`을 `.env`로 복사하고 값을 채웁니다. 실제 비밀번호는 커밋하지 않습니다.
2. DB: 저장소 루트에서 `docker compose up -d db`
3. 백엔드: 환경 변수를 설정한 뒤 `apps/api`에서 `./gradlew developmentSeed`(처음 한 번), `./gradlew bootRun`
4. 웹: `apps/web`에서 `npm ci`, `npm run dev` → <http://localhost:5173>

백엔드 환경 변수는 `.env`에서 자동으로 읽히지 않습니다. 운영체제별 명령과 Swagger 로그인 확인은 [백엔드 로컬 실행](docs/development/backend-local.md)을 따라 주세요. NLP 단독 실행은 [NLP 빠른 시작](nlp/README.md#빠른-시작)에 있습니다.

<details>
<summary>DB·백엔드·웹·NLP 전체 구성으로 띄우기</summary>

루트 `compose.yaml`만으로는 PostgreSQL만 뜹니다. 전체 구성은 PDF 저장소 사전 검사를 거치는 실행기 `infra/scripts/application_compose.py`로 띄웁니다. 준비물(이미지, DB·PDF·NLP 저장 경로, 저장소 밖 env 파일)과 명령은 [전체 구성 실행과 복구](docs/deployment/compose-fullstack-n87.md)를 따라 주세요. 지금은 Linux/WSL에서만 확인했습니다.

</details>

### 환경 변수

값은 저장소 밖 env 파일이나 셸 환경에 넣고 커밋하지 않습니다. 필수는 비어 있으면 Compose나 서버가 시작하지 않는 값입니다.

| 이름 | 쓰는 곳 | 필수 | 기본값·뜻 |
| --- | --- | --- | --- |
| `POSTGRES_DB`, `POSTGRES_USER` | DB | 아니요 | `automation_portal_dev`, `automation_portal` |
| `POSTGRES_PASSWORD` | DB | 예 | DB 비밀번호 |
| `POSTGRES_DATA_DIR` | DB | 예 | DB 데이터 폴더. 로컬 예: `./infra/runtime/postgres` |
| `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | 백엔드 | 예 | JDBC 접속 정보. 전체 구성에서는 위 DB 값으로 자동 설정 |
| `AUTH_MODE` | 백엔드 | 아니요 | `disabled`. `test`이면 시험 로그인 사용 |
| `TEST_LOGIN_PASSWORD` | 백엔드 | `test`일 때 | 시험 로그인 공통 비밀번호 |
| `AUTH_ALLOWED_ORIGINS` | 백엔드 | 전체 구성에서 예 | 허용 Origin. 로컬 기본 `http://localhost:5173,http://localhost:8080` |
| `SESSION_COOKIE_SECURE` | 백엔드 | 아니요 | `false`. HTTPS 배포에서는 `true` |
| `HOME_DUE_SOON_BUSINESS_DAYS` | 백엔드 | 아니요 | `2`. 임박으로 보는 영업일 수(0~30) |
| `MESSENGER_DUE_SOON_BUSINESS_DAYS` | 백엔드 | 아니요 | `2`. 메신저에서 임박으로 보는 영업일 수(0~30) |
| `NLP_BASE_URL` | 백엔드 | 아니요 | `http://localhost:8000`. NLP 주소 |
| `NLP_SERVICE_TOKEN` | 백엔드·NLP | NLP를 쓰면 예 | 두 서비스가 같은 값을 씀 |
| `SPECIAL_DAY_API_KEY` | 백엔드 | 아니요 | 한국천문연구원 특일 API 공휴일 자동 수집 키 |
| `DISCORD_WEBHOOK_URL`, `SLACK_WEBHOOK_URL` | 백엔드 | 아니요 | 기한 알림 발송 채널. 시연은 Discord, 운영은 Slack을 사용하며 한 가지만 설정 |
| `DOCUMENT_STORAGE_DIR` | 백엔드 | 아니요 | 직접 실행 기본 `./data/documents`. 전체 구성에서는 `/data/documents` |
| `API_DOCUMENTS_HOST_DIR` | 전체 구성 | 예 | PDF 저장 폴더. 미리 만든 별도 폴더 |
| `API_HOST_PORT`, `WEB_HOST_PORT` | 전체 구성 | API는 예 | 호스트 포트. 웹 기본 `18081` |
| `BASE_PATH` | 웹 | 아니요 | `/`. 하위 경로 배포 때 지정 ([웹 README](apps/web/README.md)) |

NLP 판정 기준·모델 경로 등 NLP 전용 값은 [NLP 설정](nlp/README.md#설정), 메모리·CPU 제한과 이미지 이름은 [전체 구성 실행과 복구](docs/deployment/compose-fullstack-n87.md)에 있습니다.

## 기능과 진행 상태

2026-11-25 `main` 코드 기준입니다. ID는 명세 백로그 번호이고 누르면 해당 이슈로 갑니다. 담당과 진행 중인 일은 [작업판](https://github.com/users/mungn0603-code/projects/6)에서 봅니다. 상태가 바뀌는 PR에서 이 표도 함께 고칩니다.

### 필수 기능

| ID | 기능 | 서버 | 화면 |
| --- | --- | --- | --- |
| [F01](https://github.com/mungn0603-code/automation-portal/issues/52) | 시험 로그인·가입 승인 | 완료. Google OAuth는 운영 환경에서 별도 연동 | 완료. 시험 로그인·가입 승인 |
| [F02](https://github.com/mungn0603-code/automation-portal/issues/53) | 역할·권한 (서버 측 검사) | 완료 | 완료 |
| [F03](https://github.com/mungn0603-code/automation-portal/issues/54) | 과정 등록·담당 배정, 일정 정정과 변경 이력 | 완료 | 완료 |
| [F04](https://github.com/mungn0603-code/automation-portal/issues/55) | 할 일 템플릿 (추가·수정·사용 여부·태그·연결 문서) | 완료 | 완료 |
| [F05](https://github.com/mungn0603-code/automation-portal/issues/56) | 할 일 자동 생성·영업일 마감 | 완료 | 해당 없음 |
| [F06](https://github.com/mungn0603-code/automation-portal/issues/57) | 완료·메모·취소 | 완료 | 완료 |
| [F07](https://github.com/mungn0603-code/automation-portal/issues/58) | 리더 확인·일괄 확인·대신 완료 | 완료 | 완료 |
| [F08](https://github.com/mungn0603-code/automation-portal/issues/59) | 담당자 홈 | 완료 | 완료 |
| [F09](https://github.com/mungn0603-code/automation-portal/issues/60) | 리더 홈 | 완료 | 완료 |
| [F10](https://github.com/mungn0603-code/automation-portal/issues/61) | 물어보기 (근거 검색 → 즉답·되묻기·답 없음) | 완료, 실제 NLP 연결 전체 시험 전 | 완료 |
| [F12](https://github.com/mungn0603-code/automation-portal/issues/62) | 월 주기·일정 변경 재계산, 완료 업무 불일치 기록 | 완료 | 완료 |
| [F13](https://github.com/mungn0603-code/automation-portal/issues/63) | 공휴일 갱신 (특일 API 자동 수집, 회사 휴무일, 미완료 마감 재계산) | 완료 | 완료 |
| [F14](https://github.com/mungn0603-code/automation-portal/issues/64) | 메신저 묶음 알림 (수신자별 하루 한 통, Discord 시연, Slack 운영) | 완료. Slack은 모의 웹훅으로만 확인 | 해당 없음 |
| [F15](https://github.com/mungn0603-code/automation-portal/issues/65) | 문서 업로드·앱 안 PDF 보기 | 완료 | 완료 |
| [F16](https://github.com/mungn0603-code/automation-portal/issues/66) | 문서 본문 구절 검색 | 완료. 사업 공개 범위 내 색인 완료 PDF 검색 | 완료. 제목·본문 검색 및 구절에서 문서 열기 |
| [F17](https://github.com/mungn0603-code/automation-portal/issues/67) | 물어보기 관리 (의도·Q&A·질문 기록·답 없음 처리) | 완료 | 완료 |
| [F18](https://github.com/mungn0603-code/automation-portal/issues/68) | 사업 전환 | 완료 | 완료 |
| [F19](https://github.com/mungn0603-code/automation-portal/issues/69) | 감사 로그·백업 | 감사 조회·PostgreSQL 격리 복원 검증 완료. 일일 백업 자동화 기반 구현 완료. 운영 정기 실행·외부 저장소 연동은 후속 과제 | 미연동 |
| [F22](https://github.com/mungn0603-code/automation-portal/issues/72) | 개인정보 경고 | 완료 | 완료 |
| [F24](https://github.com/mungn0603-code/automation-portal/issues/73) | 과정 CSV 일괄 가져오기 (미리보기·적용·취소) | 완료 | 완료 |
| [F25](https://github.com/mungn0603-code/automation-portal/issues/74) | 연동 API와 서비스 토큰 | 완료 | 완료 (토큰 목록 조회·발급·폐기) |
| [F26](https://github.com/mungn0603-code/automation-portal/issues/75) | 설정 내보내기와 가져오기 | 완료 | 완료 |
| [F27](https://github.com/mungn0603-code/automation-portal/issues/76) | 리더 범위 유형·전체 공개 조직 단위 | 완료 | 완료 |
| [F28](https://github.com/mungn0603-code/automation-portal/issues/77) | 열람 전용 역할 | 완료 | 완료 |
| [N15](https://github.com/mungn0603-code/automation-portal/issues/101) | 비활성 담당자 할 일 재배정 | 완료. 관리자와 권한 범위 내 리더의 비활성 담당자 교체 API 제공 | 완료. 리더 홈 알림에 재배정 필요 표시, 할 일 상세에서 리더와 관리자가 교체 |
| [N16](https://github.com/mungn0603-code/automation-portal/issues/102) | 과정 삭제·보관·복원 | 완료 | 완료 |
| [N17](https://github.com/mungn0603-code/automation-portal/issues/103) | 상시 업무 | 완료 | 완료 |

<details>
<summary>권장·선택 기능</summary>

| ID | 기능 | 우선순위 | 상태 |
| --- | --- | --- | --- |
| [F20](https://github.com/mungn0603-code/automation-portal/issues/70) | 알림함·설정 | 권장 | 완료. 헤더 종 아이콘에 기한 지남과 임박 알림 표시. 별도 알림함 저장과 설정 화면은 만들지 않고 서버 환경변수로 설정 |
| [F21](https://github.com/mungn0603-code/automation-portal/issues/71) | 물어보기 평가 화면 | 권장 | 완료 (물어보기 관리의 평가 탭) |
| [F29](https://github.com/mungn0603-code/automation-portal/issues/78) | 과정별 일회성 할 일 | 권장 | 진행 전 |
| [F30](https://github.com/mungn0603-code/automation-portal/issues/79) | 기간 공지 | 권장 | 진행 전 |
| [F31](https://github.com/mungn0603-code/automation-portal/issues/80) | 부재 대리 | 권장 | 진행 전 |
| [F32](https://github.com/mungn0603-code/automation-portal/issues/81) | 템플릿 버전과 일괄 반영 | 권장 | 진행 중 (미완료 업무 반영은 F04에 포함) |
| [F33](https://github.com/mungn0603-code/automation-portal/issues/82) | 확인 현황 내보내기 | 권장 | 진행 전 |
| [F34](https://github.com/mungn0603-code/automation-portal/issues/83) | 질문 통계 | 권장 | 완료 (물어보기 관리의 통계 탭) |
| [F35](https://github.com/mungn0603-code/automation-portal/issues/84) | 문서 버전 관리 | 권장 | 서버·화면 완료 (교체·버전 기록·지난 판 보기·복원) |
| [F37](https://github.com/mungn0603-code/automation-portal/issues/85) | 행정 교육 | 선택 | 진행 전 |
| [F38](https://github.com/mungn0603-code/automation-portal/issues/86) | 근거 인용 답변 생성 | 선택 | 하지 않기로 함. 근거 원문을 그대로 보여 주는 것으로 충분하고, 생성 문장이 덧붙는 것을 막기 위해서 |

</details>

<details>
<summary>비기능·산출물</summary>

| ID | 항목 | 상태 |
| --- | --- | --- |
| [N01](https://github.com/mungn0603-code/automation-portal/issues/87) | Docker Compose 한 번에 실행 | 완료. Linux/WSL에서 Web·API·DB 기동 및 NLP 스텁 연동 검증. 운영 Mac에서 실제 NLP 모델을 포함한 전체 실행은 미검증 |
| [N02](https://github.com/mungn0603-code/automation-portal/issues/88) | CI와 main 보호 | 완료 |
| [N03](https://github.com/mungn0603-code/automation-portal/issues/89) | 공통 테스트 세트 자동 테스트 | 완료. 운영 측 공통 테스트 26건을 JUnit에 연결했으며 최종 검증에서 모두 통과 |
| [N04](https://github.com/mungn0603-code/automation-portal/issues/90) | 라이트·다크 테마 | 완료. 주요 화면 13개를 다크 모드로 점검 |
| [N05](https://github.com/mungn0603-code/automation-portal/issues/91) | 반응형 웹 | 완료. 56개 화면을 PC와 모바일(400px)로 점검해 가로 넘침 0건 |
| [N06](https://github.com/mungn0603-code/automation-portal/issues/92) | DB 마이그레이션·시드 분리 | 완료 |
| [N07](https://github.com/mungn0603-code/automation-portal/issues/93) | 접속 경로·프록시 | 완료. 하위 경로 배포와 HTTPS 프록시 구성 지원. 실제 사내 도메인·인증서 환경은 미검증. [HTTPS 프록시 문서](docs/deployment/base-path-https-n07.md) |
| [N08](https://github.com/mungn0603-code/automation-portal/issues/94) | API 문서 자동 생성 | 완료. OpenAPI 자동 생성 및 Swagger·스키마 관리자 전용 |
| [N09](https://github.com/mungn0603-code/automation-portal/issues/95) | 보안 점검 | 완료. [OWASP Top 10 점검](docs/security/owasp-top10-audit.md) |
| [N10](https://github.com/mungn0603-code/automation-portal/issues/96) | README·환경 변수 표·매뉴얼 | 완료. [관리자 매뉴얼](docs/admin-manual/README.md), AI 활용 기록·남은 이슈 정리 |
| [N11](https://github.com/mungn0603-code/automation-portal/issues/97) | 시연 영상·발표 자료 | 완료 |
| [N12](https://github.com/mungn0603-code/automation-portal/issues/98) | 의존성 라이선스 목록 | 완료. [조사 문서](docs/licenses/README.md) |
| [N13](https://github.com/mungn0603-code/automation-portal/issues/99) | 예시 데이터 중립 용어 | 개발·시연 시드 확인 완료. 사업·조직 단위·영역·담당자에 중립적인 예시 명칭 사용 |
| [N14](https://github.com/mungn0603-code/automation-portal/issues/100) | 공통 레이아웃·페이지 이동 | 완료 |
| [N18](https://github.com/mungn0603-code/automation-portal/issues/104) | 시연용 계정 시드 | 완료 |

</details>

### 일정

| 마일스톤 | 마감 | 목표 |
| --- | --- | --- |
| [1주차 · 환경·로그인](https://github.com/mungn0603-code/automation-portal/milestone/1) | 11/4 | 범위 확정, 화면 설계, 실행 환경, CI, 로그인 1차, 영업일 계산 |
| [2주차 · 핵심 흐름·중간 공유](https://github.com/mungn0603-code/automation-portal/milestone/2) | 11/13 | 가져오기 → 자동 생성 → 완료 → 리더 확인 완주, 월 주기와 재계산, 물어보기 1차 |
| [3주차 · 연동·문서·알림](https://github.com/mungn0603-code/automation-portal/milestone/3) | 11/20 | 웹 완주·Compose 통합, 문서 업로드·구절 검색, 물어보기 화면·관리, 메신저 알림, 연동 API, 설정 내보내기 |
| [4주차 · 최종 발표](https://github.com/mungn0603-code/automation-portal/milestone/4) | 11/27 | 권장 기능, 성능·부하 시험, 복구 리허설, 사용성 테스트 2회차, 문서·시연 영상·발표 |

## 기술 스택

![React](https://img.shields.io/badge/React_19-20232A?logo=react&logoColor=61DAFB)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?logo=typescript&logoColor=white)
![Vite](https://img.shields.io/badge/Vite-646CFF?logo=vite&logoColor=white)
![Ant Design](https://img.shields.io/badge/Ant_Design-0170FE?logo=antdesign&logoColor=white)
![Tailwind CSS](https://img.shields.io/badge/Tailwind_CSS-06B6D4?logo=tailwindcss&logoColor=white)
![Java](https://img.shields.io/badge/Java_21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot_4-6DB33F?logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL_17-4169E1?logo=postgresql&logoColor=white)
![Python](https://img.shields.io/badge/Python_3.12-3776AB?logo=python&logoColor=white)
![FastAPI](https://img.shields.io/badge/FastAPI-009688?logo=fastapi&logoColor=white)
![Docker](https://img.shields.io/badge/Docker_Compose-2496ED?logo=docker&logoColor=white)

| 영역 | 기술 |
| --- | --- |
| 웹 | React 19, TypeScript, Vite, Ant Design, Tailwind CSS |
| 백엔드 | Java 21, Spring Boot 4, Flyway, Swagger (springdoc) |
| DB | PostgreSQL 17 (Docker Compose) |
| NLP | Python 3.12, FastAPI, sentence-transformers |
| CI | GitHub Actions (PostgreSQL, NLP, NLP 소스 해시) |

## API

브라우저는 `/api`로 백엔드만 부르고, 백엔드가 내부 NLP(`/v1`)를 부릅니다. 관리자 로그인 후에는 Swagger(`http://localhost:8080/swagger-ui/index.html`)에서 직접 호출해 볼 수 있습니다. 오류 형식은 모든 API가 [공통 오류 규약](contracts/api/errors.md)을 따릅니다.

| 영역 | 대표 경로 | 계약 문서 |
| --- | --- | --- |
| 로그인·사용자·승인 | `/api/auth/*`, `/api/users/*`, `/api/admin/users/*` | [auth](contracts/api/auth.md) |
| 과정·템플릿·태그·배정 | `/api/admin/courses/*`, `/api/admin/templates/*`, `/api/admin/tags/*` | [courses-and-templates](contracts/api/courses-and-templates.md) |
| 과정 CSV 가져오기 | `/api/admin/courses/import`, `/api/admin/imports/*` | [course-import](contracts/api/course-import.md) |
| 할 일 처리 | `/api/tasks/*` (완료·확인·취소·메모·일괄 확인) | [tasks](contracts/api/tasks.md), [deadline-adjustment](contracts/api/deadline-adjustment.md) |
| 완료 업무 불일치 | `/api/task-issues/*`, `/api/admin/task-issues/*` | [task-issues](contracts/api/task-issues.md) |
| 일정·홈 집계·선택 목록 | `/api/home/*`, `/api/courses/{id}/schedule-*`, `/api/options/*`, `/api/holidays` | [schedule-and-home](contracts/api/schedule-and-home.md) |
| 목록 관리 | `/api/admin/businesses`, `/org-units`, `/areas`, `/document-types` | [list-management](contracts/api/list-management.md) |
| 문서 | `/api/documents/*`, `POST /api/documents/search`, `/api/admin/documents/*` | [documents](contracts/api/documents.md) |
| 물어보기·질문 통계 | `/api/questions`, `/api/admin/questions/*` | [questions](contracts/api/questions.md) |
| 물어보기 지식 관리 | `/api/admin/nlp/*` | [nlp-management](contracts/api/nlp-management.md) |
| 감사 기록 | `/api/admin/audit-logs` | [audit-logs](contracts/api/audit-logs.md) |
| 설정 내보내기·가져오기 | `/api/admin/export`, `/api/admin/import` | [settings-transfer](contracts/api/settings-transfer.md) |
| 외부 연동 | `/api/integration/*`, `GET /api/admin/api-clients`, `/api/admin/api-clients/*` | [integration](contracts/api/integration.md) |
| NLP 내부 (백엔드 전용) | `/v1/ask`, `/v1/search`, `/v1/index`, `/v1/kb`, `/v1/eval` | [nlp-ask](contracts/api/nlp-ask.md), [nlp-search](contracts/api/nlp-search.md), [nlp-kb](contracts/api/nlp-kb.md) |

## 문서

| 알고 싶은 것 | 문서 |
| --- | --- |
| 화면으로 운영하는 방법 | [관리자 매뉴얼](docs/admin-manual/README.md) |
| 요구사항 확정 내용 | [운영 측 질의응답 반영](docs/requirements/qa-2026-10-29.md) |
| 백엔드 구조·검증 | [백엔드 README](apps/api/README.md) |
| 백엔드·DB 실행 | [백엔드 로컬 실행](docs/development/backend-local.md), [개발용 데이터 입력](docs/database/development-seed.md) |
| DB 구조·마이그레이션 | [데이터베이스 안내](docs/database/README.md) |
| 배포·백업·복구 | [배포 문서](docs/deployment/), [PostgreSQL 백업·복구](docs/runbooks/postgresql-backup-restore.md) |
| 웹 화면·연동 상태 | [웹 README](apps/web/README.md), [화면과 연동 상태](apps/web/docs/screens.md), [프론트 테스트 케이스](apps/web/docs/qa.md) |
| 물어보기 동작·평가 | [NLP README](nlp/README.md), [평가 상세](nlp/docs/evaluation.md), [NLP 관리자 안내](nlp/docs/admin-manual.md) |
| 보안 점검 | [OWASP Top 10 점검](docs/security/owasp-top10-audit.md) |
| 라이선스 | [의존성 라이선스 조사](docs/licenses/README.md) |
| 기본 데이터 | [더미팩 안내](seed/dummy-pack/README.md) |

<details>
<summary>폴더 안내</summary>

| 경로 | 용도 |
| --- | --- |
| `apps/web/` | 웹 애플리케이션 |
| `apps/api/` | Spring Boot 프로젝트 전체 (`build.gradle`, `src/` 등) |
| `nlp/` | 물어보기 NLP 서비스 |
| `seed/dummy-pack/` | 제공된 더미팩 원본 복사본 |
| `contracts/api/` | API 명세와 공통 규약 |
| `contracts/data/` | 데이터 참조 관계와 검증 규칙 |
| `infra/` | Compose 추가 설정, 프록시, 실행 환경 |
| `ops/` | 백업·복구·모니터링·스케줄링 |
| `scripts/` | 공통 실행 스크립트 |
| `tests/` | 인프라·성능 테스트(`tests/infra/`, `tests/performance/`). `tests/acceptance/`와 `tests/integration/`은 예약된 스캐폴드 디렉터리(`.gitkeep`) |
| `docs/` | 설계 결정·요구사항·운영 문서 |

빈 폴더의 `.gitkeep`은 실제 파일을 추가할 때 삭제해도 됩니다.

</details>

## 남은 이슈

2026-11-26 기준으로 검증하지 못했거나 이번 범위에서 빠진 것입니다.

| 구분 | 내용 | 관련 |
| --- | --- | --- |
| 실행 환경 | 운영 Mac(macOS)에서 전체 구성 실행을 검증하지 못함. Linux/WSL에서만 확인 | [N01](https://github.com/mungn0603-code/automation-portal/issues/87) |
| 성능 | 백엔드 대표 조회 4종 p95 500ms 이하(과정 300개·할 일 2만 건, 로컬 macOS ARM64)와 물어보기 p95 약 0.6초(Windows x86)는 개발 장비 측정값. 운영 장비 측정 필요 | [측정 스크립트](tests/performance/measure_api.py), [NLP 평가](nlp/README.md#평가) |
| 물어보기 | 주제는 같지만 근거에 답이 없는 질문(near)을 바로 답하는 경우가 있음. 봉인 세트 v4 25건 중 3건, v5 35건 중 6건 | [한계](nlp/README.md#한계와-쓰면-안-되는-곳) |
| 로그인 | Google 로그인은 운영 환경에서 회사 계정으로 별도 연동. 지금은 시험 로그인 | [F01](https://github.com/mungn0603-code/automation-portal/issues/52) |
| 알림 | Slack 발송은 모의 웹훅으로만 확인. Discord는 실수신 확인 | [F14](https://github.com/mungn0603-code/automation-portal/issues/64) |
| 백업 | 일일 백업 스케줄러·암호화·외부 저장소 처리 기반은 구현, 정기 실행과 외부 저장소 연동은 추가 작업 필요 | [F19](https://github.com/mungn0603-code/automation-portal/issues/69) |
| 화면·API | 알림함 읽음 처리, 완료 후 메모 수정, 공휴일 갱신 상태 조회 등은 서버 API가 없어 화면에서 일부만 제공 | [F20](https://github.com/mungn0603-code/automation-portal/issues/70) |
| 권장 기능 | 일회성 할 일, 기간 공지, 부재 대리, 확인 현황 내보내기, 행정 교육은 진행 전 | [기능과 진행 상태](#기능과-진행-상태) |

## 협업 규칙

- 작업 현황: [1팀 작업판](https://github.com/users/mungn0603-code/projects/6) (상태 Todo·In Progress·Done, 파트별 보기), 일정은 [마일스톤](https://github.com/mungn0603-code/automation-portal/milestones)
- 이슈: 제목은 `[백로그 ID] 기능 이름`, 라벨은 `part:*`와 `priority:필수·권장·선택·비기능·산출물`
- 브랜치: `타입/파트/영문-작업명` (예: `feat/back/course-api`)
- 커밋: `타입(파트): 한글 변경 내용` (예: `chore(common): 프로젝트 기본 구조 추가`)
- 파트: `front`, `back`, `nlp`, `infra`, `common`
- PR에는 변경 내용과 검증 결과를 작성하고, 관련 이슈를 연결하고, 팀원 1명 이상 리뷰 및 CI 통과 후 병합합니다. `main`에 직접 push하지 않습니다.
- 실행 방법이나 기능 상태가 바뀌는 PR은 이 README도 함께 고칩니다.

## AI 활용 기록

명세에 따라 파트별로 쓴 AI 도구, 잘된 사례, 사람이 고친 사례를 이 절에 정리합니다([N10](https://github.com/mungn0603-code/automation-portal/issues/96)). NLP 파트의 근거 기록은 [결정 기록](nlp/docs/decisions.md)과 [이슈 기록](nlp/docs/troubleshooting.md)에 있습니다. 예를 들어 평가 세트를 AI가 썼기 때문에 독립성이 약하다는 한계를 결정마다 적었습니다.

**사용 도구** · 백엔드 — Codex · 클라우드 — Codex · NLP·PM — Claude Code

### 잘된 사례

| 파트 | 작업 | AI 지원 | 담당자 검증 |
| --- | --- | --- | --- |
| 백엔드 | 교육 과정 마감 자동 계산 | 월 주기 계산과 영업일 보정을 분리하고, 원래 날짜·최종 마감·보정 사유를 함께 저장하도록 구현 및 시험 작성 지원 | 날짜별 사유가 보여야 한다는 기준을 정하고 월말·윤년·연속 휴일의 예상 결과를 검토 |
| 백엔드 | 과정 CSV 일괄 등록 | 미리보기 후 과정·배정·템플릿 등 적용 조건이 바뀌면 재검사를 통해 적용을 거부하고 새 미리보기를 요구하도록 구현 및 시험 작성 지원 | 입력과 적용 기준을 검토하고, 적용 시점의 데이터 변경과 오류가 있는 파일의 전체 적용 거부를 검증 |
| 백엔드 | 공동 담당자의 동시 완료 | 서로 다른 공동 담당자가 같은 할 일을 동시에 완료할 때 상태 갱신과 이력 저장을 하나의 트랜잭션으로 처리하도록 구현 및 DB 테스트 작성 지원 | 동시 요청에서 한 건만 완료되고 다른 한 건은 `409`로 거부되며 DB에 완료 이력이 한 건만 남는지 확인 |
| 클라우드 | PostgreSQL 백업·복원 후 스키마 지문 불일치 | 오류 로그를 분석해 원인을 CHECK 제약조건의 배열 CAST 표현 차이로 좁히고, 해당 패턴만 정규화하는 수정과 회귀 테스트 구성 지원 | 회귀 테스트 4건 통과, 업무 테이블 15개·합성 데이터 16행의 백업·복원과 컨테이너 재생성 후 영속성 확인, 후속 CI에서 복원 성공 ([PR #8](https://github.com/mungn0603-code/automation-portal/pull/8)) |
| NLP | 근거별 예상 질문 생성 | "마우스 교체"와 "비품 신청"처럼 표현이 달라 못 찾던 문제를 풀려고, 근거만 보는 별도 에이전트가 근거 31개마다 사용자가 물을 법한 질문 15개(465건)를 생성 | 결과를 보기 전에 합격 기준을 [고도화 기록](nlp/docs/accuracy-log.md)에 먼저 적고 측정. 봉인 세트 v4에서 답 있는 질문 최종 정답 85 → 89/90, 거절 3 → 0, 즉답 오답 1 → 0 (D-74) |
| NLP | 봉인 평가 세트 작성 | 지식 원본(의도·Q&A·PDF)만 본 별도 에이전트가 v4 143건, v5 75건을 작성 | 담당자는 문장을 보지 않고 마지막에 한 번만 측정, 파일 지문(sha256)을 결정 기록에 남겨 이후 수정 여부를 확인 가능하게 함 (D-73) |
| 프론트엔드 | 반복되는 화면 구조와 예외 테스트 | 화면마다 반복되는 목록·폼·서랍·오류 처리 구조의 초안, 버튼 연타·두 탭 동시 수정처럼 손으로 하기 번거로운 테스트 스크립트 작성 지원 | 화면 구조·상태 흐름·API 연결은 담당자가 직접 작성. 409 충돌·재시도 상황을 일부러 만들어 확인하고 결과를 표로 남김 |
| PM | 백로그와 코드 대조 | 백로그 53개를 `main` 코드·PR과 대조해 상태 근거를 정리하고 GitHub 이슈 #52~#104와 마일스톤으로 옮김 | 담당자가 관리 시트 비고와 이슈 상태를 직접 확인. 코드로 확인할 수 없는 항목은 "확인 불가"로 남김 |
| 프론트엔드 | 손으로 하기 어려운 화면 테스트 | 버튼 연타, 두 탭에서 같은 데이터 수정, 서버 오류 상황을 Playwright 스크립트로 재현 | 테스트 케이스 54건의 결과를 직접 대조해 [테스트 케이스](apps/web/docs/qa.md)에 기록 |
| 프론트엔드 | 오류와 빈 화면 공용화 | 화면 26곳의 기본 결과 화면과 30곳에 복사된 오류 처리 코드를 찾아 공용 컴포넌트와 훅으로 교체 | 바꾸기 전후 56개 화면을 PC와 모바일로 열어 결과가 같은지 비교 (#150) |
| 프론트엔드 | API 연결 전 계약 정리 | 새 API를 붙이기 전 관련 백엔드 PR의 계약서와 코드를 읽고 요청, 응답, 오류, 경계 사례를 정리 | 정리한 내용으로 연결한 뒤 실제 서버에서 화면 동작 확인 |

### 사람이 고친 사례

| 파트 | AI가 제안하거나 작성한 내용 | 담당자가 수정한 내용 |
| --- | --- | --- |
| 백엔드 | 물어보기 관리 범위를 잘못 해석해 의도 편집 기능을 제외하자고 제안 | 담당자가 요구사항과 팀 협의 내용을 대조해 의도 편집을 유지하고, 예시 질문도 함께 편집·저장하도록 구현 범위를 정정 |
| 백엔드 | 사용자 관리 구현에서 영역 리더의 조회 범위와 가입 승인·역할 변경 권한을 구분하지 못함 | 담당자가 팀 검토에서 지적된 정책을 확인하고 영역 리더 단독 승인·역할 추가를 막도록 수정 |
| 백엔드 | 과정 배정 해제를 확인하기 위해 기존 DB의 배정 데이터를 직접 삭제하는 수동 검증을 제안 | 담당자가 기존 데이터를 바꾸면 포털의 배정 해제 동작을 확인할 수 없다고 지적해 해당 수동 검증을 중단 |
| 프론트엔드 | 반복 구조 초안이 팀 코드 스타일과 맞지 않는 부분이 있음 | 담당자가 직접 읽고 팀 코드 스타일에 맞게 고쳐 반영. 같은 구조를 치는 시간을 줄여 화면 동작과 예외 상황 확인에 씀 |
| 클라우드 | 오류 해결 방법 제안이 프로젝트의 실제 구조와 맞지 않는 경우가 있음 | 실제 실행 결과, GitHub Actions, 코드 리뷰로 다시 확인하고 재현 테스트로 검증한 뒤 반영 |
| NLP | 소수점 넷째 자리로 반올림한 점수를 다시 기준값과 비교하는 코드를 세 번 작성. 0.639968이 0.64로 올라가 기준 0.64에서 즉답으로 판정됨 | 판정·비교·다음 턴 전달에는 원점수만 쓰고 반올림은 응답·CSV 출력 때만 하도록 수정, 경계값 테스트 추가 (`79d27f0`, `186c306`, PR #39 리뷰) |
| NLP | 평가에서 틀린 문항마다 낱말 규칙을 하나씩 추가해 개발용 점수를 올림 | 문항에 맞춘 과적합으로 보고 규칙을 "헷갈리는 두 의도 사이의 조건"으로만 제한, 의미 판단은 임베딩·재순위 모델에 맡김 (D-62) |
| NLP | 개발용 실패 사례를 본 상태에서 봉인 평가 세트를 작성 | 독립성이 없다고 보고 폐기, 지식 원본만 보는 별도 에이전트가 쓰는 방식으로 변경 (D-47 → D-73) |
| NLP | 예상 질문 중 판정 모델 점수가 낮은 30%를 걸러내는 변형 제안 | 측정 결과 테스트 즉답 오답 0 → 1로 불합격. 표현 차이를 모르는 모델로 그 차이를 메울 데이터를 거르면 쓸모 있는 질문이 버려져 채택하지 않음 ([고도화 기록](nlp/docs/accuracy-log.md) ④ B) |
| 프론트엔드 | 담당자와 리더가 사업 목록을 못 받는 원인을 백엔드 권한 문제로 판단해 요청 | 계약서와 우리 코드를 다시 확인해 화면이 관리자에게만 요청하던 것을 고침. 이후 요청 전에 계약서와 코드를 둘 다 확인 |
| 프론트엔드 | 할 일 템플릿 마감 표시에서 저장 검증 규칙과 실제 계산 규칙을 혼동하고, 상시 업무를 이름으로 묶음 | 리뷰에서 발견해 백엔드 계산 코드를 읽고 경계 사례로 확인한 뒤 수정 (#131) |
| 프론트엔드 | 리더의 비활성 담당자 교체에서 과정 전체 권한만 보고 교체 창을 열어 교체할 수 없는 영역에서도 열림 | 리뷰에서 발견해 할 일 영역별 확인 권한으로 제한 (#161) |

## 팀

| 이름 | GitHub | 맡은 부분 |
| --- | --- | --- |
| 문규남 | [mungn0603-code](https://github.com/mungn0603-code) | NLP, PM |
| 방효진 | [lllillly](https://github.com/lllillly) | 프론트엔드, UI/UX |
| 백민영 | [zer0p01nt](https://github.com/zer0p01nt) | 백엔드 |
| 신솔미 | [Shinsolmi](https://github.com/Shinsolmi) | 클라우드 |

seed 예시 데이터의 이름·숫자·규칙은 모두 제공받은 데이터이며 실제 조직·업무와 관계없습니다.
