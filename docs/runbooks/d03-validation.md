# D-03 격리 검증: public 차단·관리 도구·백업 복원

실제 개발 DB에는 적용하지 않는다. 기존 Compose·데이터 볼륨·CI·Spring Boot V1·NLP 코드를 변경하지 않는다.
격리 컨테이너에서만 PUBLIC USAGE를 회수하고, 같은 공용 정책을 실제 환경용 관리 도구로 검증한다.
관리 도구의 향후 승인된 적용 절차는 [nlp-permissions.md](nlp-permissions.md)에 있다.

## 실행

Docker Desktop Linux Engine, WSL Ubuntu, Python 3가 필요하다. Java 21은 컨테이너로 실행한다.
기존 개발 DB는 실행 중일 필요가 없다.

```powershell
docker pull eclipse-temurin:21-jdk
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal/tests/infra/d03_permissions.py
```

경로를 설치 위치에 맞춘다. `--test-root`와 `--gradle-cache`로 Linux 경로를 지정할 수 있다.
기본 테스트 폴더는 `/tmp/ax-d03-tests/<ID>/`이며 저장소 내부 경로는 거부한다.
Gradle 캐시는 다른 작업과 동시에 사용하지 않는다.

## 보호 장치

- 실행마다 고유 `ax-d03-<ID>-source/restore` 프로젝트·네트워크·바인드 경로를 사용한다.
- 기존 Compose와 CI override를 재사용하고, 프로젝트 label·마운트·포트 비공개를 확인한다.
- 개발 `.env`를 로드하지 않고 부모의 DB·Spring·Compose 설정을 제거한다.
- 원본: `automation_portal_flyway_test`, 초기 관리자/백엔드 `automation_portal`.
- 복원: `d03_restore_test`, 관리자 `d03_restore_admin`, 별도 비관리자 백엔드 `automation_portal`.
- 테스트 SQL guard는 이 DB·관리자 조합만 허용한다. 실제 권한 정책은 공용 관리 도구가 처리한다.
- 비밀번호는 매번 난수로 만들며 명령 인자·체크인 SQL에 넣지 않고 오류·앱 로그에서 마스킹한다.
- 테스트 스크립트는 개발 DB에 접속하지 않는다. 사후 개발 DB 확인은 별도 읽기 전용 점검이다.
- 종료 시 테스트 DB만 중지하고 컨테이너·데이터·백업은 삭제하지 않는다.

`source/test.env`, `restore/test.env`, `credentials.json`에는 테스트 비밀번호가 있다.
모두 저장소 밖 개인 접근 권한으로 보관하며 Git·채팅·artifact에 올리지 않는다.

## 역할·권한

`d03_nlp_owner`는 관리자 권한이 없는 NOLOGIN 객체 생성 역할이다.
`d03_nlp`는 관리자 속성·역할 멤버십·객체 소유권 없는 LOGIN/NOINHERIT 역할이다.
NLP에는 nlp USAGE, 승인된 두 fixture 테이블 CRUD와 연결 시퀀스 USAGE만 부여한다.
테스트에서는 미래 NLP 객체 기본 권한도 명시적으로 활성화한다. 실제 도구의 기본값은 비활성이다.

PUBLIC의 public USAGE를 회수하기 전에 `automation_portal`에 USAGE를 명시적으로 보존한다.
기존 CREATE·객체 ACL·소유권과 PUBLIC CONNECT/TEMPORARY는 유지한다.
런타임의 public 스키마·업무 테이블·시퀀스 접근은 거부되지만,
pg_catalog/information_schema, 임시 객체와 다른 DB 접속 차단까지 의미하지 않는다.

## 전체 검증 순서

1. 기존 Spring Boot 시작으로 Flyway V1을 적용하고 업무 테이블 15개·합성 데이터 16행을 만든다.
2. 관리 도구의 기본 읽기 전용 모드가 ACL을 바꾸지 않는지 확인한다.
3. 명시적 적용 옵션으로 역할·스키마·PUBLIC USAGE 회수 정책을 적용한다.
4. NLP fixture 생성 후 default privileges·실제 NLP TCP 로그인·CRUD를 확인한다.
5. V1 업무 테이블·Flyway 이력 읽기/삭제, 업무 INSERT/UPDATE·시퀀스, NLP DDL/TRUNCATE/setval,
   관리자 역할 전환·역할 생성 등 45개 거부를 SQLSTATE 42501로 확인한다.
6. public.tasks가 실제 존재하는지 관리자로 먼저 확인한 뒤 NLP로 조회해
   `permission denied for schema public`과 SQLSTATE 42501을 별도 확인한다.
7. 없는 객체 대조군은 사용 가능한 nlp 스키마에서 조회해 42P01을 확인한다.
   public의 없는 객체는 스키마 차단 때문에 42501이 될 수 있어 대조군으로 사용하지 않는다.
8. 다른 비밀번호를 공급해 정책을 재적용해도 기존 테스트 비밀번호가 유지되는지 확인한다.
9. 원본 `automation_portal`로 Spring Boot 재기동 후 컨테이너 재생성과 데이터·권한 보존을 확인한다.
10. 실제 custom pg_dump와 SHA-256을 만들고 별도 새 PostgreSQL 클러스터에 pg_restore한다.
11. 스키마·데이터 지문 일치와 NLP 역할 부재를 확인한다. dump는 역할·ACL을 복구하지 않는다.
12. 격리 복원 전용으로 새 비관리자 `automation_portal` 계정과 기본 업무 권한을 준비한다.
    이 계정 생성은 테스트 fixture이며 관리 도구나 실제 DB에서는 수행하지 않는다.
13. 복원 후 관리 도구를 자동 호출해 독립 비밀번호와 NLP 역할·ACL·PUBLIC USAGE 회수를 재적용한다.
14. NLP CRUD·42501/42P01·identity 연속성, 비관리자 `automation_portal`의 Spring Boot/Flyway 재기동을 확인한다.
15. 복원 컨테이너 재생성 후 데이터·권한을 다시 검사한다.

네 단계는 `source`, `source-recreated`, `restored`, `restored-recreated`이다.
재생성과 새 클러스터로의 실제 dump/restore는 별개의 검증이다.
정상 CRUD는 롤백하지만 PostgreSQL 시퀀스 증가는 남으므로 실제 백업 직전 값의 다음 값을 검증한다.

## 소유권·복원 범위

`--no-owner --no-privileges` 복원 방식을 유지한다. 복원 객체는 복원 관리자 소유이다.
관리 도구는 이 소유권을 ALTER하지 않고 ACL만 재적용한다.
V1 검증·재기동 성공이 향후 모든 DDL 마이그레이션 권한까지 보장하지는 않는다.
새 마이그레이션 전에 기존 객체 소유자와 Flyway 실행 계정의 관계를 확인해야 한다.

D-03 테스트에서는 복원 후 자동 재적용한다. 일반 `ops/postgres.py`에는 연결하지 않았다.
실제 복구에서는 관리/백엔드 역할 준비 → 복원 → 관리 도구 사전 점검 → 별도 승인된 적용 → 기능 검증 순서다.

## 2026-11-02 실행 결과

새 컨테이너에서 전체 테스트가 종료 코드 0으로 통과했다. 이전 Gradle 캐시를 재사용했다.

| 검사 | 결과 |
| --- | --- |
| Linux 기존·신규 회귀 검사 | 23개 통과 (최종 리뷰 보완 포함) |
| Flyway V1·업무 데이터 | 15개 업무 테이블, 합성 데이터 16행 |
| 기존 거부 검사 | 단계별 45개, 총 180개 모두 42501 |
| public 스키마 경계 | 네 단계에서 public_usage=false, 실제 조회 42501 |
| 없는 객체 대조군 | nlp 스키마에서 단계별 42P01 |
| NLP CRUD·시퀀스 | 모두 허용, 다음 ID 2 → 3 → 4 → 5 |
| 실제 백업·복원 | 새 클러스터 복원 후 지문 일치·역할/ACL 재적용 통과 |
| Spring/Flyway | 원본 automation_portal과 복원 비관리자 automation_portal 재기동 성공 |
| 반복 적용 | 기존 비밀번호·데이터·소유권 유지 |
| 컨테이너 재생성 | 원본·복원 모두 데이터·권한 유지 |
| 실제 CLI 추가 검사 | 읽기 전용 점검, 반복 적용, 잘못된 DB 거부, 비밀번호 보존 통과 |

첫 시도에서는 텍스트 테이블의 내부 TOAST 객체 소유권을 다른 스키마 소유권으로 오인했다.
NLP 테이블에 실제 연결된 TOAST 테이블·인덱스만 허용하도록 수정했다.
실패 자료는 보존했고 새 환경에서 반복 적용을 포함한 전체 검증에 성공했다.

```text
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/result.json
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/cli-result.json
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/final-cli-result.json
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/guard-result.json
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/final-policy.json
/tmp/ax-d03-tests/e5748c9a23204356acc483cb694cd709/review-result.json
```

result.json과 단계별 JSON에는 비밀번호가 없으며, 테스트 env/credentials 파일은 공유하지 않는다.
최종 리뷰에서는 작은따옴표·역슬래시가 포함된 임시 비밀번호로 역할 생성 트랜잭션을 검증했다.
정상 적용은 ROLLBACK으로 마무리하고, 의도적 오류 시에도 새 역할이 남지 않는지 확인했다.
오류 클라이언트 출력 마스킹 및 PostgreSQL 로그의 비밀번호 부재를 확인했다.
최종 리뷰 반영 후 회귀 23개와 전체 Spring/Flyway·백업 복원 통합 테스트를 다시 실행해 모두 통과했다.
최종 전체 실행 결과는 `/tmp/ax-d03-tests/1ca20205abab4aceb4e26493d21b4f91/result.json`에 있다.
네 단계의 권한 거부 180개, NLP CRUD, public 차단, 실제 복원 후 권한 재적용,
비관리자 automation_portal의 Spring/Flyway 재기동과 원본·복원 컨테이너 재생성이 모두 통과했다.
실제 개발 DB에 적용하거나 계정·스키마·PUBLIC ACL을 변경하지 않았다.
실제 NLP DB 연동·pgvector·GitHub Runner 실행·운영 적용은 이번 검증 범위에 포함하지 않는다.
