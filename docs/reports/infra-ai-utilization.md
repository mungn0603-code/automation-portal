# 인프라 AI 활용 기록

## 작성 기준과 증거 범위

- 조사일: 2026-11-26 KST.
- 기준 main: [56c8f497dacae37534664ed8d6ae546cac79408e](https://github.com/mungn0603-code/automation-portal/commit/56c8f497dacae37534664ed8d6ae546cac79408e).
- 조회 당시 [PR #162](https://github.com/mungn0603-code/automation-portal/pull/162)·[PR #163](https://github.com/mungn0603-code/automation-portal/pull/163)은 OPEN이다. 두 PR의 문서 변경을 이 브랜치에 병합하지 않았다.
- 사용 도구는 Codex다. 아래는 AI 지원 개발 기록이며 운영 자동화 완료 보고서가 아니다.
- 이 문서 작업에서는 CI·테스트·Docker·DB·모델·백업을 실행하지 않았다. 실행 수치는 기존 PR 보고, 당시 로컬 보고서, 기존 CI 로그/Artifact를 구분해 인용한다.

### 요구사항 출처

[루트 README의 AI 활용 기록](../../README.md#ai-활용-기록)은 사용 도구·잘된 사례·사람이 고친 사례와 담당자 검증을 정리하도록 안내한다. [N10 Issue #96](https://github.com/mungn0603-code/automation-portal/issues/96)은 AI 활용 기록을 제출 산출물에 포함하며 조회 당시 OPEN이다. 이 두 자료에서 인프라 성공·오류 사례 각각 3건이라는 수량 규정까지 확인되지는 않았다. **3건씩의 구성은 이번 사용자 작성 지시**에 따른다. 공식 명세 원문을 새로 확인한 것으로 표현하지 않는다.

루트 README의 기존 AI 표는 백엔드 기록이며 인프라 단독 성과로 가져오지 않는다. 이 문서는 기존 README·Runbook을 수정하지 않고 독립 근거를 제공한다.

### AI와 사람의 역할 구분

| 구분 | 확인 가능한 범위 | 표현의 한계 |
| --- | --- | --- |
| 사용자 요청 | 조사·구현·안전 제한·회귀 검증·리뷰 수정·조건부 제출 지시 | 아래 요청 요약은 직접 인용 프롬프트가 아님 |
| AI 제안·코드 생성 | Codex의 수정 도구 호출과 Commit Diff에서 관련 구현·회귀 테스트 수정 확인 | 전체 파일의 단독 저자 또는 모든 줄의 최초 작성자라고 단정하지 않음 |
| AI 검토 | 코드·테스트·로그 대조와 수정안 작성 지원 | AI 자체 검토가 사람의 승인이나 운영 안전 검증을 대신하지 않음 |
| 테스트 실행 | 세션의 도구 호출·실행 출력, 로컬 보고서, GitHub Actions | 테스트 정의 개수와 실제 실행 결과를 분리. 사람이 직접 실행했다고 바꾸어 쓰지 않음 |
| 사람의 검토·결정 | 사용자 범위/운영 차단 결정, PR의 실제 리뷰·승인·수정 요청 | 사람이 직접 코드를 타이핑했다는 증거가 없으면 직접 수정했다고 쓰지 않음 |

오류 사례는 **AI 지원 산출물에서 발견되어 AI 수정 지원과 사람의 검토를 거친 결함**이다. 개별 결함 줄의 최초 작성자가 AI인지 사람인지 모두 독립적으로 확정한 것은 아니다. 실제 배포 장애, 격리 시험 오류, 리뷰로 발견한 결함을 구분한다.

### 로컬 작업 기록 대조

AI 지원 범위와 수정 과정을 확인하기 위해 로컬 작업 기록을 대조했다. 검증 근거는 아래 Commit·PR·테스트·CI 링크로 제시하며 원본 기록은 배포하지 않는다.

## 성공 사례 1 — PostgreSQL 백업·복원 지문 검증

### 목적·요청과 AI 지원 결과

Flyway 업무 스키마의 구조·데이터가 백업·복원과 컨테이너 재생성 후에도 보존되는지 검증하는 작업이다. 요청 요약은 기존 개발 DB를 변경하지 않고 격리 DB에서 실제 복원·영속성·시퀀스를 검증하고 오탐을 회귀 테스트로 막는 것이다.

Codex는 ops/postgres.py의 제한적 SQL 정규화·기존 메타데이터 호환 처리와 tests/infra/test_postgres_fingerprint.py 회귀 코드 작성/수정을 지원했다. 최초 시험의 실제 오류는 다음과 같다. 운영 장애가 아닌 **격리 백업·복원 시험 중 오류**다.

```text
ERROR: Restored schema_sha256 differs from the backup snapshot.
```

### 문제와 수정 과정

복원된 CHECK SQL에서 배열 전체 CAST가 원소별 CAST로 표현되어 의미가 같아도 바이트 기반 스키마 지문이 달라졌다. 예를 들어 ARRAY의 character varying 리터럴 목록 전체를 text[]로 바꾸는 표현과 각 리터럴을 text로 바꾸는 표현이다.

AI는 CONSTRAINT CHECK 안의 특정 리터럴 배열 패턴만 정규화하도록 수정했다. COPY 행이나 임의 SQL을 정규화하지 않는다. 과거 메타데이터의 지문은 체크섬을 검증한 원본 archive에서 현재 규칙으로 재계산해 비교한다. 실제 값 변경을 동등 처리하지 않도록 테스트했다.

사람은 기존 DB·Flyway 파일을 보호하는 범위를 정하고 PR에서 정규화와 복원 권한 경계를 검토했다. [PR #8 리뷰](https://github.com/mungn0603-code/automation-portal/pull/8)는 권한 복원 범위의 추가 확인을 요청했다. 승인 여부와 별개로 역할·ACL 복구가 자동 완료됐다고 해석하지 않는다.

### 결과·증적

- 수정 [2e24c0a278e2b34130fdc5182b8bceffd1f7c764](https://github.com/mungn0603-code/automation-portal/commit/2e24c0a278e2b34130fdc5182b8bceffd1f7c764), 2026-10-30 UTC, [PR #8](https://github.com/mungn0603-code/automation-portal/pull/8), 병합 SHA b57ac32868a96bc96c16595ab7c361bc12015a41.
- 당시 PR 보고: 업무 테이블 15개·합성 데이터 16행, Flyway V1, 격리 복원·재생성·Spring 재연결 성공, 복원 후 신규 ID 2 확인. 이 16행을 실제 운영 데이터 규모로 표현하지 않는다.
- 회귀 4건: 동등 CAST의 지문 일치, DONE→REVIEWED 변경 감지, COPY payload 정규화 금지, 인용부호/쉼표 리터럴 보존.
- [현재 회귀 코드](../../tests/infra/test_postgres_fingerprint.py)와 [현재 도구](../../ops/postgres.py)에 수정이 유지된다.
- 후속 [CI 45740957921](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921)에도 지문·Flyway·격리 복원·영속성 경로가 포함된다. 초기 V1 시험과 후속 CI는 서로 다른 시점·소스다.

**배운 점:** 동일 의미 SQL과 실제 데이터 변경을 구분해야 한다. 오탐을 없애기 위해 검증 범위를 넓게 무시하지 않고 좁은 정규화와 부정 사례를 함께 남긴다.

## 성공 사례 2 — Flyway 테스트 자원 소유권·실패 보존

### 목적·요청과 AI 지원 결과

CI 후 시험용 컨테이너·네트워크 누적을 줄이되 기존 개발 DB·이미지·볼륨·캐시를 보호하는 작업이다. 사용자 요청 요약은 실행별 자원만 추적해 정리하고 정상·실패·부분 기동 상황에서 최초 오류를 보존하는 것이다.

Codex는 [flyway_backup_restore.py](../../tests/infra/flyway_backup_restore.py)의 ResourceLedger와 [회귀 테스트](../../tests/infra/test_flyway_ci.py) 구현/수정을 지원했다. 실행 UUID·컨테이너 ID·project 라벨·bind·네트워크 연결을 확인해 소유권이 불명확하면 정리를 거부한다. 로컬 기본 보존과 --ci 정리를 구분한다.

### 사람의 검토와 후속 수정

리뷰어가 프로세스 실패와 cleanup 예외가 겹치면 최초 오류가 가려지는지를 지적했다. 재현 후 종료 코드·마스킹된 출력·원래 예외를 cleanup 전에 보존하는 수정이 추가됐다. 사람은 위험 조건을 제기하고 검토·승인했으며 실제 코드 수정은 Codex 지원 작업으로 기록한다.

- 기본 수정 [c551c596284c5ccc3303c264e1ab9eafb7e80be6](https://github.com/mungn0603-code/automation-portal/commit/c551c596284c5ccc3303c264e1ab9eafb7e80be6).
- 리뷰 보완 [012a082af2aa1a4211886c8b0694e45ec9832906](https://github.com/mungn0603-code/automation-portal/commit/012a082af2aa1a4211886c8b0694e45ec9832906).
- [PR #34의 실제 지적·답변](https://github.com/mungn0603-code/automation-portal/pull/34#discussion_r4509026223), 2026-11-09 UTC, 병합 SHA 597405ebf60fdbca01e552ed0b0fc43854bbae70.

### 결과·증적

초기 PR 보고는 WSL 41통과, Windows 39통과·2 Skip, JUnit 222통과다. 이후 동시 실패 회귀 13건을 추가해 Flyway 관련 54건 통과를 [수정 답변](https://github.com/mungn0603-code/automation-portal/pull/34#discussion_r4509100380)에 기록했다. 초기 41건을 최종 전체 수치로 쓰지 않는다.

기존 로컬 execution-result.json 세 건을 이번 조사에서 재열람했다. 원본 위치의 개인 절대 경로는 싣지 않고 증적 디렉터리 이름만 남긴다.

| 로컬 보고서 식별자 | 당시 결과 | 원본 보호 |
| --- | --- | --- |
| flyway-normal-20261109-103826-49c66120 | process_exit=0, 정상 정리 확인 | 기존 컨테이너·네트워크·이미지·볼륨 보존 true |
| flyway-midfail-20261109-105318-2341d946 | process_exit=1, 의도적 중간 실패 1회 및 기대 실패 확인 | 같은 보존 항목 true |
| flyway-healthfail-20261109-105935-160e8bbe | process_exit=1, 기대한 부분 기동 실패 확인 | 같은 보존 항목 true |

의도적 실패 exit 1은 전체 성공 종료가 아니라 **예상한 실패·정리 계약이 검증된 결과**다. 검증 환경은 당시 WSL Linux AMD64다. SIGKILL·호스트 장애·러너 강제 종료 시 cleanup 보장은 미검증이다.

**배운 점:** 삭제 대상을 좁게 증명하는 것과 실패 원인을 보존하는 것은 별도 계약이다. finally의 존재만으로 자원 정리가 항상 안전하다고 판단하지 않는다.

## 성공 사례 3 — F19 백업 자동화 기반과 합성 검증

### 목적·요청과 AI 지원 결과

DB/PDF 동일 세트·Manifest·서비스 복구·압축/암호화·외부 증거·보관·일일 실행 기반을 단계적으로 구성하되 실제 운영 제어는 막는 작업이다. 요청 요약은 기존 PostgreSQL 도구를 재사용하고 실제 Docker·DB·Drive·알림·launchd를 실행하지 않은 채 합성 테스트로 안전 계약을 검증하는 것이다.

Codex는 ops/backup.py·backup_external.py·backup_retention.py·backup_service_control.py·backup_scheduler.py와 대응 테스트·Runbook의 작성·검토·합성 실행을 지원했다. 기존 PostgreSQL dump 코드를 복제하지 않고 연결했다.

사람은 운영 실행 금지·단계별 작업 범위·백엔드와의 종료 정책 협의·Commit/Push 승인 조건을 결정했다. 백엔드의 graceful shutdown 구현은 백엔드 담당 성과이며 인프라 AI 단독 구현으로 포함하지 않는다.

### 구현·수정 과정과 결과

Lock·경로/링크·.incomplete·해시/목록·Publication·복구 저널을 만들고 서비스 제어 소유권·독립 복구 예산·최초/복구 실패 보존·전체 deadline을 보완했다. 스케줄은 합성 실행과 비활성 launchd XML, 보관은 비실행 삭제 후보, 알림은 이벤트 생성까지다.

| 단계 | 원본 Commit |
| --- | --- |
| F19-2 | [0a884bba141ca4268355c5fcd3735527f7e9540e](https://github.com/mungn0603-code/automation-portal/commit/0a884bba141ca4268355c5fcd3735527f7e9540e) |
| F19-3B | [0d7d31e5aac770de9ac026e771bd43e878e7d9be](https://github.com/mungn0603-code/automation-portal/commit/0d7d31e5aac770de9ac026e771bd43e878e7d9be) |
| F19-3C | [478dad322eb7ff910489cc1a002fdc41c334f7ef](https://github.com/mungn0603-code/automation-portal/commit/478dad322eb7ff910489cc1a002fdc41c334f7ef) |
| F19-3A | [ed33e8952b5a55900e05feae6cd3921f8556c6ad](https://github.com/mungn0603-code/automation-portal/commit/ed33e8952b5a55900e05feae6cd3921f8556c6ad) |
| F19-4 | [68411308a00db5ba916dec80fc5f84bc713b0120](https://github.com/mungn0603-code/automation-portal/commit/68411308a00db5ba916dec80fc5f84bc713b0120) |
| 전체 deadline 보완 | [225139aade42a256440e3bc8d7fcd904ad51f0e7](https://github.com/mungn0603-code/automation-portal/commit/225139aade42a256440e3bc8d7fcd904ad51f0e7) |

- [PR #151](https://github.com/mungn0603-code/automation-portal/pull/151)은 2026-11-25 UTC 병합, Merge SHA bad97bf0ee09c649e55b925b1610b70ec324673b.
- 최종 PR 보고 기준: F19 자체 662건. Windows 통합 1,285건 중 1,273통과·12 Skip, WSL 1,284통과·1 Skip, 실패·오류 0. 이 수치는 아래 Manifest 수정 42건까지 포함한 결과이며 별도 합산하지 않는다.
- 후속 CI의 인프라 총 1,533건에는 F19 및 다른 도구 회귀가 함께 포함된다. 총량 증가를 F19 신규 테스트 개수로 바꾸지 않는다.
- 실제 서비스 제어는 CONSISTENCY_ADAPTER_UNAVAILABLE, 외부 저장은 STORAGE_ADAPTER_UNAVAILABLE, 기본 스케줄 blocked/2다. executable=false·notification_sent=false·delivery_verified=false를 유지한다.
- 실제 운영 DB/PDF 일관성 확보, age·Drive 원격 확인·복원·launchd 등록·실제 발송·영속 Lock/Outbox 연결은 완료가 아니다. 02:30·보관 기간 등은 다른 팀 Q&A 참고 기준이며 우리 팀 직접 확정 정책으로 쓰지 않는다.

**배운 점:** 합성 검증이 운영 성공을 뜻하지 않도록 상태·인터페이스·실행 차단을 함께 설계해야 한다. AI가 만든 넓은 구현도 단계별 리뷰와 경계 검증이 필요하다.

## 오류·수정 사례 1 — Web CI runner.temp 컨텍스트 위치

### 요청·AI 지원 산출물과 실제 오류

브랜치 Push 경량 검사와 main PR의 실제 npm ci/lint/두 BASE_PATH 빌드를 분리하는 Workflow 작성 작업이었다. AI 지원 Workflow에 jobs.web.env의 NPM_CONFIG_CACHE가 runner.temp를 참조하는 설정이 남았다. 특정 오류 줄의 최초 저자까지 독립 확정하지 않는다.

[실패 Run 45570719738](https://github.com/mungn0603-code/automation-portal/actions/runs/45570719738)은 2026-11-25 07:46:06 UTC 생성, HEAD 0c7b6a781e1136f3dd98dbf3507f79bd354eda70, conclusion=failure·Job 0개를 확인했다. **실제 GitHub Actions Workflow 수락 단계의 오류**이며 npm 또는 운영 서비스 장애가 아니다. 사용자 기록의 오류 분류는 Workflow validation failure다. 이번 API 재조회에서 상세 annotation 전체 문구를 회수하지 못했으므로 추가 오류 문자열을 지어내지 않는다.

### 사람의 판단·수정과 검증

사용자는 무거운 검사나 러너 정책을 바꾸지 않고 컨텍스트 위치만 수정하며 전체 표현식 사용 위치를 재검토하도록 지시했다. [공식 Context availability](https://docs.github.com/en/actions/reference/workflows-and-actions/contexts#context-availability)에서 Job env에는 runner가 없고 Step env에는 허용되는 것을 대조했다. YAML 파싱 성공만으로 통과로 보지 않았다.

1. [3a823a34acf160f32f1aff947745b675593338c0](https://github.com/mungn0603-code/automation-portal/commit/3a823a34acf160f32f1aff947745b675593338c0), 2026-11-25 07:56:18 UTC: Job env에서 제거하고 필요한 Step env로 이동.
2. [d60b8f7eea21502a0736288622248ff9f3a460d7](https://github.com/mungn0603-code/automation-portal/commit/d60b8f7eea21502a0736288622248ff9f3a460d7): 리뷰 후 최초 npm 호출 전에 GITHUB_ENV로 같은 임시 캐시 전달을 통합.
3. [성공 PR Run 45608487060](https://github.com/mungn0603-code/automation-portal/actions/runs/45608487060), 2026-11-25 11:52:47 UTC, HEAD d60b8f7e…, 실제 checkout f323ed766e870a4c2a96e0a3b6bc46c9e02369b4: metadata와 lint/build Job 성공, npm ci·lint·루트·/portal/ 빌드 성공.
4. [Push Run 45608475387](https://github.com/mungn0603-code/automation-portal/actions/runs/45608475387): metadata 성공·build는 의도된 Skip.
5. [PR #154](https://github.com/mungn0603-code/automation-portal/pull/154) 병합 SHA 4b628a360964daa1ecb7de8b98c56241f7abb53e.

현재 Workflow는 [web-ci.yaml](../../.github/workflows/web-ci.yaml)이다. GitHub 수락과 실제 Job 성공은 구분해 확인했다. shared runner 이름만으로 macOS라고 주장하지 않는다.

**배운 점:** AI 생성 CI는 YAML 문법·허용 컨텍스트·서버 수락·실제 실행을 각각 검증해야 한다.

## 오류·수정 사례 2 — 실제 HTTP 3xx와 합성 판정 불일치

### 목적·요청·원인

서비스별 가용성 진단 도구와 mock 기반 테스트 작성 과정의 결함이다. 초기 테스트는 check_response()에 직접 전달한 3xx를 unhealthy로 판정했지만 실제 decode_http()는 3xx를 ProbeError로 바꾸고 unknown으로 집계했다. **리뷰와 가짜 소켓 재현으로 발견한 코드 결함**이며 운영 장애가 아니다.

[리뷰 원문](https://github.com/mungn0603-code/automation-portal/pull/145#discussion_r4681365141)은 2026-11-24 14:22:07 UTC에 등록됐다. 사람이 응답 계약의 불일치를 지적했고 사용자는 실제 파싱 경로 회귀·redirect 금지·연결 실패 unknown·민감정보 비출력을 유지하도록 범위를 결정했다. Codex는 수정·회귀 테스트 작성을 지원했다.

### 수정·결과·증거

[수정 f3aebe7fc5ab5ee9403a90a6dec829f952b5f211](https://github.com/mungn0603-code/automation-portal/commit/f3aebe7fc5ab5ee9403a90a6dec829f952b5f211), 2026-11-24 16:01:42 UTC에서 파싱한 상태를 유지해 공통 check_response()로 전달했다. 모든 ProbeError를 unhealthy로 바꾼 것이 아니다.

- 301·302·307·308의 정상 파싱 응답은 unhealthy, 연결·파싱·불완전/과대 응답·timeout은 기존 unknown.
- Location 추가 요청·민감정보 출력 금지, API 401 정상 계약·Web 200·optional 집계 유지.
- 실제 운영 네트워크 대신 가짜 소켓으로 receive→parse→판정→집계 경로를 검증.
- 신규 회귀 21건, Health Check 174건과 기존 안전 회귀 131건 = Windows·WSL 각각 305통과, 실패·오류·Skip 0은 당시 [PR 보고/수정 답변](https://github.com/mungn0603-code/automation-portal/pull/145#discussion_r4682953110)이다.
- [리뷰어 재검증](https://github.com/mungn0603-code/automation-portal/pull/145#discussion_r4688555212)도 Health Check 174건 통과와 실제 파싱 경로 판정 일치를 확인했다.
- [PR #145](https://github.com/mungn0603-code/automation-portal/pull/145) 병합 SHA e64e656fe03b5db43eb7ec884c389b355866af47.
- 코드: [service_health.py](../../ops/service_health.py), [test_service_health.py](../../tests/infra/test_service_health.py).

여기서 174·131·305는 중복 합산하지 않는다. 당시 테스트 통과는 운영 Mac·전체 업무·강한 응답 출처 인증 성공이 아니다.

**배운 점:** AI가 만든 테스트도 실제 입력 경로를 우회하면 동일한 계약 오류를 놓칠 수 있다. 함수 단위와 wire 경로의 검증을 연결한다.

## 오류·수정 사례 3 — 검증된 Manifest와 재읽은 내용 혼합

### 목적·발견·사람의 판단

F19에서 검증한 파일 목록·Manifest·해시가 Publication과 외부 패키지 선택까지 같은 대상을 가리키도록 하는 작업이다. 초기 select/read_json 구현과 검증된 Manifest를 전달하도록 변경한 수정 이력을 대조했다.

[PR #151 리뷰](https://github.com/mungn0603-code/automation-portal/pull/151)는 verify() 도중 Manifest가 변경되면 검증하지 않은 파일의 해시가 성공 결과로 전달될 수 있음을 지적했다. 이후 select()에서도 검증 결과 해시와 재읽은 Manifest 내용이 섞이는 문제가 추가로 확인됐다. 두 단계는 같은 오류 계열이지만 별도 수정이다. **리뷰·합성 파일 경합 재현으로 발견한 결함**이며 실제 운영 백업 유실 사고가 아니다.

사람은 같은 원본 바이트 기준 검증·회귀 재현·기존 CLI/운영 차단 보존을 요구했다. 개별 최초 결함 줄의 단독 저자나 사람의 직접 코드 입력은 확정하지 않는다.

### 수정 순서·검증 결과

| 단계 | 수정·검증 | 증거 |
| --- | --- | --- |
| verify() | 검증·해시에 동일 원본 바이트 사용, 변경/교체/삭제·허용 크기/JSON 등 검증. 회귀 19건 | [6c0057bd7e81f146941dad48cbbc09e9a385ca97](https://github.com/mungn0603-code/automation-portal/commit/6c0057bd7e81f146941dad48cbbc09e9a385ca97), 2026-11-25 06:06:17 UTC |
| select() | _verified_manifest()의 immutable raw_bytes·sha256·ID를 전달하고 검증된 바이트에서 파싱. 경로 재조회 내용으로 대체하지 않음. 회귀 23건 | [cd37a4d9f87cbbbe61201b0f37e6d35be457374b](https://github.com/mungn0603-code/automation-portal/commit/cd37a4d9f87cbbbe61201b0f37e6d35be457374b), 2026-11-25 06:50:37 UTC |

당시 보고 기준 첫 수정 통합 1,262건: Windows 1,250통과·12 Skip, WSL 1,261통과·1 Skip. 다음 수정 후 1,285건: Windows 1,273통과·12 Skip, WSL 1,284통과·1 Skip. 모두 실패·오류 0이며 신규 회귀는 19+23=42건이다. 이 수치는 [PR #151 본문의 리뷰 반영 기록](https://github.com/mungn0603-code/automation-portal/pull/151)과 당시 검증 기록에서 가져왔다. 이번에 Windows/WSL 테스트를 재실행한 것이 아니다.

현재 [backup.py](../../ops/backup.py), [backup_external.py](../../ops/backup_external.py), [회귀1](../../tests/infra/test_backup.py), [회귀2](../../tests/infra/test_backup_external.py)에 반영됐다. 후속 CI도 아래 별도 증거로 확인했다.

**배운 점:** 해시가 올바른 형식인 것과 검증한 내용의 해시인 것은 다르다. 재조회·교체 경합을 고려해 동일 snapshot을 전달해야 한다. 이 수정도 파일의 영구 불변성·원자적 전체 snapshot·진본성 인증까지 보장하지 않는다.

## 후속 CI와 수치의 해석

[PostgreSQL Run 45740957921](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921)은 2026-11-26 02:13:23 UTC 생성된 PR #160 HEAD 31c878a7a83e45242681a969c5a6ad8bce8dc46c의 실행이다. 실제 checkout은 ace08f02de5ee76b9201ee501ad7137d54a6df90이며 공통 self-hosted Linux·Java 21 컨테이너를 사용했다.

- 기존 로그: 인프라 1,533건 중 1,532통과·1 Skip, 실패·오류 0. F19·Health Check·지문·Flyway 등 포함.
- 이번에 재열람한 [JUnit Artifact 15081701556](https://github.com/mungn0603-code/automation-portal/actions/runs/45740957921/artifacts/15081701556)의 XML 집계: Backend 1,919통과, 실패·오류·Skip 0.
- 성공 Artifact에도 Scheduler Clock 관련 NullPointerException 기록이 존재한다. CI 성공을 해당 테스트 격리 문제의 해결로 표현하지 않는다.
- 위 후속 CI는 초기 사례 당시 결과를 재현한 동일 환경이 아니며, 최신 main SHA에서 전체 CI를 새로 실행한 것도 아니다.
- 실행 시간·비용 절감률·운영 RTO는 측정·비교 근거가 없으므로 성과로 작성하지 않는다.

## 확인되지 않은 내용과 인수인계

- 모든 줄의 AI 최초 작성 여부, 각 프롬프트의 정확한 원문, 사람이 직접 타이핑한 수정 범위는 확정하지 않는다.
- 일부 초기 검증 보고서·Codex 기록은 로컬 비공개 증적이다. 공개 링크만으로 전부 재검증할 수 없으며 필요 시 담당자가 민감정보를 제거한 자료를 별도로 제공한다.
- Web 실패 Run의 상세 annotation 원문은 이번에 회수하지 못했다. 실패·0 Job·수정 Diff·후속 성공은 확인했다.
- 코드/문서 병합과 실제 Mac·모델·운영 백업·복원·암호화·Drive·launchd·메신저 성공은 별개다.
- 최신 root README에는 인프라 AI 사례가 아직 연결되지 않았다. N10 담당자와 이 문서 링크·요약 반영을 별도 협의한다.
- PR #162·#163의 기존 문서와 미커밋 작업은 수정하지 않는다. AI 사례 수를 채우기 위해 다른 파트 성과를 인프라 성과로 전용하지 않는다.
