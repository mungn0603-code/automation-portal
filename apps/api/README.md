# 멋피스 백엔드

Java 21, Spring Boot 4, PostgreSQL 17로 과정 운영 규칙과 권한을 처리합니다. Flyway로 스키마를 관리하고, JUnit과 JaCoCo로 업무 규칙을 검증합니다.

실행·환경변수는 [백엔드 로컬 실행](../../docs/development/backend-local.md), 기능 현황은 [루트 README](../../README.md#기능과-진행-상태)를 참고합니다.

## 코드 구조

| 위치 | 역할 |
| --- | --- |
| `src/main/java/com/team1/portal/domain/` | 기능별 요청 처리·업무 규칙·DB 조회 |
| `src/main/java/com/team1/portal/global/` | 공통 설정, 응답·예외 처리, 시드 |
| `src/main/resources/db/migration/` | Flyway 스키마 변경 |
| `src/test/java/com/team1/portal/acceptance/` | 공통·자체 시나리오의 인수 검증 |
| `src/test/java/com/team1/portal/domain/` | 도메인 단위 시험과 회귀 시험 |

브라우저에 제공하는 API의 요청·응답은 [API 계약](../../contracts/api/)을 기준으로 확인합니다. 오류 코드와 응답 형식은 [공통 오류 규약](../../contracts/api/errors.md)을 따릅니다.

## 검증

PostgreSQL이 준비된 개발 환경에서 `apps/api`를 기준으로 실행합니다.

```bash
./gradlew clean build jacocoTestReport businessRuleCoverageReport verifyBusinessRuleCoverage
```

- JUnit 결과는 `build/reports/tests/test/index.html`에서 확인합니다.
- 업무 규칙 보고서는 `build/reports/jacoco/businessRules/html/index.html`에 생성됩니다. 90% 기준 검사는 해당 업무 규칙 범위의 줄 커버리지에 적용합니다.
- 대표 동시성 사례는 같은 할 일에 대한 공동 담당자 두 명의 동시 완료입니다. 한 요청만 성공하고 다른 요청은 충돌로 끝나며, DB의 완료 이력은 한 건인지 검사합니다.
- 문서 본문 검색은 Spring과 NLP를 로컬에서 연결해 본문·페이지 번호·이어 보기와 사업 전용 PDF의 노출 범위를 확인했습니다.

## 운영 인계

운영 장비에서 API 종료·재기동과 DB/PDF 복구 리허설을 확인합니다. 운영 적용 범위와 선행 조건은 [백업·복구 안내](../../docs/runbooks/postgresql-backup-restore.md)를 참고합니다.
