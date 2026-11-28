# Flyway 업무 스키마 백업·복원 및 Gradle 검증

> 현재 CI 정리 정책은 마지막의 **Flyway CI 자원 정리 정책 (2026-11-09)** 절을 따른다.
> 아래 과거 기록의 컨테이너·네트워크 보존 설명은 현재 로컬 모드에 해당한다.


## 최신 main 통합 실행 안내 (2026-11-03)

기준 main은 `1894b6a30bd258ebad29e0268fdcab628136e55b`이며, 백엔드 PR #16의
시험 로그인·세션·Entity 및 Flyway V2와 기존 인프라 V2 호환 수정을 포함한다.
이번 통합은 별도 `ci/infra/gradle-build-integration` 브랜치와 worktree에서 수행했다.
원래 `feat/infra/gradle-build-ci`의 미커밋 4개 파일은 백업 후 SHA-256으로 보존 여부를 확인한다.

개발 DB와 `.env`를 조회하지 않으려면 반드시 `--ci`를 사용한다.
아래 경로는 이번 격리 worktree 기준이며 설치 위치에 맞춰 바꾼다.

```powershell
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal-gradle-ci-integration/tests/infra/flyway_backup_restore.py --ci --gradle-build --test-root /tmp/ax-gradle-main-integration
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal-gradle-ci-integration/tests/infra/d03_permissions.py --test-root /tmp/ax-gradle-main-d03
wsl -d Ubuntu --cd /mnt/c/workspace/automation-portal-gradle-ci-integration -- python3 -B -m unittest discover -s tests/infra -p 'test_*.py' -v
```

실행 순서는 소스 SQL과 Flyway V1·V2 이력 대조 → 빈 업무 DB에서 Gradle build/JUnit →
15개 업무 테이블 Fixture 및 V2 seed_records → UNIQUE·CHECK 검증 → 재기동 →
백업·복원·재기동·영속성·시퀀스 검증이다. D-03 전체 검증은 별도 명령으로 수행한다.
버전별 파일명·체크섬·설치 순서·성공 여부 검사는 유지한다.

부모 환경의 DB·Spring·인증·세션·Java 실행 설정을 제거한 뒤 테스트 값만 전달한다.
`AUTH_MODE=test`, 실행마다 새로 생성하는 `TEST_LOGIN_PASSWORD`, 테스트용
`AUTH_ALLOWED_ORIGINS`, `SESSION_COOKIE_SECURE=false`를 Java 컨테이너에 명시한다.
DB와 인증 비밀번호를 로그 마스킹 목록에 등록하며 원래 `.env`는 읽거나 수정하지 않는다.
`developmentSeed` 명령과 `development-seed` 프로필은 실행하지 않는다.

이력 검사·build 삽입 위치·회귀 테스트·문서의 충돌을 양쪽 기능을 유지하도록 통합했다.
워크플로는 기존 postgres job을 유지하고 spring-postgres job에서만 build 옵션과 보고서 업로드를 추가한다.
아래의 '통합 전 기록'은 과거 소스와 결과이며 현재 main의 테스트 수나 최신 검증 결과를 의미하지 않는다.

최신 공통 질의응답의 구체적 변경 내용은 이번 작업에 제공되지 않았다.
현재 main의 시연 계정·리더 범위 테스트 통과만으로 새 요구사항 준수를 보장하지 않으며,
업무 로직과 권한 정책은 수정하지 않는다. GitHub Runner 실행과 artifact 업로드는 Push 후 별도 확인한다.


기존 백엔드의 Flyway V1을 **Spring Boot 시작 과정**에서 적용하고,
15개 업무 테이블의 합성 데이터와 Flyway 이력을 백업·복원한다.
백엔드 API, 마이그레이션, 업무 스키마, 공용 Compose는 변경하지 않는다.

## 실행

Docker Desktop과 WSL Ubuntu, Python 3가 필요하다. 최초 실행은 Java 이미지,
프로젝트에 지정된 Gradle 및 Maven 의존성을 다운로드하므로 네트워크가 필요하다.
기본 로컬 모드에서는 기존 개발 DB가 실행 중이고 healthy 상태여야 한다. 이 테스트는 개발 DB를
시작하거나 중지하지 않으며, 컨테이너 ID·바인드 경로·상태만 전후 비교한다.
`--ci` 모드는 개발 DB와 `.env`를 조회하지 않으므로 개발 DB가 없는 환경에서도 실행한다.

프로젝트 루트 PowerShell에서 실행한다.

```powershell
docker pull eclipse-temurin:21-jdk
wsl -d Ubuntu -- python3 -B /mnt/c/workspace/automation-portal/tests/infra/flyway_backup_restore.py
```

다른 설치 경로라면 저장소 경로를 맞춘다. 테스트 저장소는 기본적으로 WSL의
`/tmp/ax-flyway-tests/<무작위 ID>/`이다. `--test-root`로 Linux 저장 경로를
지정할 수 있다. 저장소 내부 경로는 Git에서 제외된 경우에만 허용한다.
재실행 시 `--gradle-cache <이전 테스트의 gradle 경로>`를 지정하면 다운로드 캐시를
재사용할 수 있다. 실행 중인 다른 Gradle 작업과 같은 캐시를 동시에 사용하지 않는다.

## 검증 범위

1. 기존 `compose.yaml`과 포트 공개를 제거하는 CI override를 재사용한다.
2. 별도 프로젝트·네트워크·DB·계정·난수 비밀번호·바인드 폴더를 만든다.
   테스트 DB에는 개발용 `.env`와 계정·비밀번호를 전달하지 않는다.
3. `apps/api`를 테스트 폴더로 복사해 Java 21 컨테이너에서 기존 Gradle wrapper로
   `bootRun --args=--spring.main.web-application-type=none`을 실행한다.
   API 서버 포트를 열지 않고 기존 Flyway 초기화를 실행한다.
4. 실행 복사본의 V*.sql 목록과 Flyway 이력의 버전·설치 순서·파일명·체크섬·성공 여부를 정확히 비교한다.
   V1-only와 V1+V2를 지원하며 추가 버전도 같은 방식으로 검증한다. 누락·추가·실패 이력은 거부한다.
5. `flyway-backup-fixture.sql`로 업무 테이블 15개에 합성 데이터 16행을 넣는다.
   완료·취소 기록, 참조 관계, 한글·줄바꿈 메모, JSONB, 날짜를 포함한다.
   이 파일은 전용 DB 이름을 검사하고 트랜잭션으로 실행하며, 개발 DB에 실행하지 않는다.
6. Spring Boot 재실행 후 Flyway 이력과 행 수가 바뀌지 않는지 확인한다.
7. 기존 `ops/postgres.py`의 dump·체크섬·지문 비교·격리 복원 기능을 재사용한다.
   백업에는 업무 데이터, Flyway 이력, 제약조건·인덱스·시퀀스가 포함된다.
8. 복원 컨테이너만 재생성하고 동일 바인드 경로와 스키마·데이터 지문을 확인한다.
9. 복원 DB에 Spring Boot를 연결해 기존 V1 이력·행 수 보존을 확인한다.
10. 복원된 identity 시퀀스로 새 사업의 ID가 2로 이어지는지 확인한다.

테스트 데이터 삽입은 테스트 스크립트에서만 명시적으로 실행한다.
운영 실행이나 일반 Compose 실행에 자동 시딩을 추가하지 않는다.

## 결과와 보존

- `result.json`: 전체 성공 시 생성하는 결과와 테이블별 행 수, Flyway 체크섬
- `migrate.log`, `restart.log`, `restored-startup.log`: 비밀번호를 마스킹한 실행 로그
- `flyway-fixture.dump`, `.dump.json`: 합성 데이터 백업과 검증 메타데이터
- `restore/<ID>/verification.json`: 복원·컨테이너 재생성 결과
- `test.env`, `restore/<ID>/restore.env`: **공유 금지**, 테스트 비밀번호 포함

테스트 DB는 종료 시 중지하고 데이터·백업·로그는 삭제하지 않는다.
결과 폴더를 통째로 Git이나 채팅에 올리지 않는다. 공유할 때는 비밀값을 포함하지
않는 결과 JSON과 마스킹된 로그만 검토한다. 실패는 종료 코드 1로 표시한다.
`result.json`이 없거나 `PASS`가 출력되지 않은 실행을 성공으로 간주하지 않는다.

이 검증은 API 동작, 업무 권한, 모든 데이터 제약의 거부 사례, 운영 역할·ACL 복구,
대용량 성능, 외부 백업, Windows 데이터 경로 및 Apple Silicon 실행을 보증하지 않는다.

## GitHub Actions 통합 CI

`.github/workflows/postgresql-ci.yaml`에서 모든 PR과 main push에 두 job을 실행한다.

| Job | 담당 검증 |
| --- | --- |
| `postgres` / PostgreSQL Compose | 기존 Compose 문법, Healthcheck, TCP 인증·SQL, 잘못된 비밀번호 거부 |
| `spring-postgres` / Spring Boot Flyway and backup restore | 회귀 검사, Spring Boot/Flyway V1, JUnit·Gradle build, 합성 데이터, 백업·복원·재생성, 복원 DB 재기동·시퀀스 |

두 job은 독립된 Ubuntu 24.04 Runner에서 실행한다. 기존 인증 검사를 통합 스크립트에
복제하지 않으며, 통합 테스트가 사용하는 기존 Compose와 백업 도구를 재사용한다.
통합 job은 Java 21 컨테이너를 준비하고 다음 명령을 실행한다. Java를 Runner에 따로
설치하지 않으며, 백엔드의 Gradle·Spring Boot·Flyway 버전 설정을 그대로 따른다.

```bash
python3 -B -m unittest discover -s tests/infra -p 'test_*.py' -v
docker pull eclipse-temurin:21-jdk
python3 -u -B tests/infra/flyway_backup_restore.py --ci --gradle-build --test-root "$RUNNER_TEMP/ax-flyway-tests"
```

로컬 WSL에서도 개발 DB를 조회하지 않고 같은 모드를 실행할 수 있다.

```powershell
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal/tests/infra/flyway_backup_restore.py --ci --test-root /tmp/ax-flyway-ci-tests
```

- `--ci`는 저장소 내부 테스트·캐시 경로를 거부한다. CI 데이터는 `RUNNER_TEMP` 아래,
  계정·비밀번호는 실행마다 새로 생성한 전용 값만 사용한다. GitHub Secrets는 필요 없다.
- 부모 쉘의 PostgreSQL·Spring·Compose 설정은 격리 환경 구성 시 제거한다.
  `.env` 대신 테스트 전용 `--env-file`과 명시적 환경변수를 사용한다.
- 기존 개발 DB의 설정·폴더·계정·권한은 변경하지 않는다. 호스트 DB 포트를 공개하지 않는다.
- 로그의 `BOOT_START/BOOT_OK`, `FIXTURE_OK`, `RESTORE_OK`, `PERSISTENCE_OK`, `PASS`로
  진행 단계를 확인한다. `FIXTURE_OK`에는 업무 행 수와 Flyway 이력·체크섬을 표시한다.
- 실패하면 해당 테스트 프로젝트의 `ps --all`, DB 최근 로그, 마스킹한 애플리케이션 로그를
  Actions 콘솔에 출력한다. Spring 실행 제한 시간 900초 초과 시에도 수집한 로그를 보존한다.
  전체 job 제한 시간은 35분이다. 정상 예외 처리에서는 테스트 컨테이너만 중지하고,
  job 강제 취소·Runner 장애 시의 자원 처리는 GitHub의 일회용 Runner 폐기에 의존한다.
- `.env`, `restore.env`, DB 데이터, dump를 artifact로 업로드하지 않는다.
  실제 비밀번호는 콘솔에 출력하지 않으며, 수집 로그에서도 등록한 테스트 비밀번호를 치환한다.
- CI에서는 새 Gradle 캐시를 사용한다. 로컬 재검증에만 `--gradle-cache`를 선택적으로
  사용할 수 있다. 최초 다운로드 실패도 CI 실패로 처리하며 버전을 자동 변경하지 않는다.
- `PASS`뿐 아니라 **프로세스 종료 코드 0과 Actions job 성공**까지 확인한다.

### 통합 CI 로컬 검증 (2026-10-30)

기준 main `7a2a094`에서 작업했다. `.env`와 개발 DB 구성이 없는 임시 소스 복사본에
잘못된 Compose 파일·env 파일·DB 경로·Spring 접속 주소를 부모 환경변수로 주입한 뒤
`--ci`를 실행했다. 회귀 검사 9개와 실제 Flyway·합성 데이터·백업·복원·재생성·복원 DB
Spring Boot 실행·identity 연속성 검사가 모두 종료 코드 0으로 통과했다.
개발 DB 컨테이너는 그대로 유지했다. 로컬에서는 이전 Gradle 다운로드 캐시를 재사용했다.
실제 GitHub Runner와 캐시 없는 새 Runner에서의 다운로드·실행은 PR에서 확인해야 한다.

결과는 WSL의 다음 위치에 보존했다.

```text
/tmp/ax-flyway-ci-tests/4350b7977ba6487fa445412bba109f4b/result.json
/tmp/ax-flyway-ci-tests/4350b7977ba6487fa445412bba109f4b/restore/ee4b40e22f2247c4991747aeeb4b4046/verification.json
```

### D-03 후속 검증 범위

이번 CI는 NLP 스키마·계정 분리나 기존 계정의 권한 변경을 수행하지 않는다.
현재 백업 도구의 `--no-owner --no-privileges`는 소유권·ACL 복구 검증을 포함하지 않는다.
따라서 이번 통과를 NLP 권한이 복원 후 유지된다는 근거로 사용하지 않는다.

D-03에서는 팀과 계정·스키마 소유권 및 권한 부여 절차를 먼저 합의한 뒤 다음을 검증한다.

1. DB 전역 역할 준비, LOGIN 속성·멤버십과 비밀정보 전달, 복원 후 GRANT 재적용 방식
2. NLP 계정의 허용 스키마·테이블·시퀀스 접근과 금지된 업무 데이터 접근 거부
3. 기존 객체 권한뿐 아니라 새 객체의 default privileges와 Flyway 실행 계정 분리
4. 백업·복원 및 컨테이너 재생성 후 동일한 허용·거부 결과 유지
5. 권한 시험을 초기 관리자 계정 대신 실제 제한된 계정으로 실행하는 별도 테스트

## 2026-10-30 실제 실행 결과

이하 결과는 Gradle build 확장 이전의 기록이다. 현재 확장 사용법은 문서 마지막 절을 따른다.

브랜치 `test/infra/flyway-backup-restore`, 기준 커밋 `9bf0ddc`에서 실행했다.
Java 21.0.13, 프로젝트에 지정된 Gradle 9.8.2·Spring Boot 4.1.2,
PostgreSQL 17.11을 사용했다. 버전 설정을 변경하지 않았다.

| 검사 | 결과 |
| --- | --- |
| Spring Boot 시작에 의한 V1 적용 | 성공, `version=1`, `checksum=1395713713`, `success=t` |
| 15개 업무 테이블의 합성 데이터 | 16행, 완료·취소 이력은 각각 1행 |
| Spring Boot 재실행 | 성공, Flyway 이력과 업무 행 수 유지 |
| custom 백업의 체크섬·격리 복원 | 통과 |
| 전체 스키마·데이터 재덤프 비교 | 통과, 정규화된 지문 일치 |
| 복원 컨테이너 재생성 | 통과, 같은 바인드 경로와 지문 유지 |
| 복원 DB의 Spring Boot 실행 | 성공, 기존 Flyway 이력과 업무 행 수 유지 |
| 복원된 identity 연속성 | 새 사업 ID=2 확인 |
| 수정 전 지문 메타데이터의 백업 | 별도 격리 복원·재생성 재검증 통과 |
| 개발 DB | 기존 컨테이너 ID·바인드 경로·healthy 유지, 재시작 횟수 0 |

첫 실행에서는 PostgreSQL이 CHECK 제약의 문자열 배열 cast를 재표현해
`Restored schema_sha256 differs`가 발생했다. 예를 들어 배열 전체의 `text[]` cast가
문자열 상수 각각의 `text` cast로 출력됐다. `ops/postgres.py`는 이 제한된 패턴만
정규화하며 제약조건이나 허용값을 비교에서 제외하지 않는다. COPY 데이터에는 적용하지 않는다.
구형 메타데이터도 검증할 수 있도록 체크섬 검증을 마친 원본 archive에서 현재 방식의
지문을 다시 계산해 복원 결과와 비교한다. 기존 백업·메타데이터는 수정하지 않았다.

회귀 검사 명령과 결과: 아래 4개 검사 모두 통과했다. 동등한 cast 표현 일치,
허용값 변경 감지, COPY 행 변경 감지, 따옴표·쉼표가 있는 상수 보존을 확인한다.

```powershell
python -B tests/infra/test_postgres_fingerprint.py
```

전체 성공 결과는 WSL의 다음 위치에 보존했다. 테스트 비밀번호 파일은 공유하지 않는다.

```text
/tmp/ax-flyway-tests/264cfb2ee31d406f935476d8134fba10/result.json
/tmp/ax-flyway-tests/264cfb2ee31d406f935476d8134fba10/restore/2179835d31164b4889bcdab30ef7da78/verification.json
/tmp/ax-flyway-compat-tests/9546be88a2fc46f79352d22dcba3c426/verification.json
```

성공·실패 실행 모두 테스트 DB를 중지하고 자료를 보존했다. 개발 DB에 마이그레이션이나
fixture를 적용하지 않았고, 백엔드 소스·기존 마이그레이션·Compose도 변경하지 않았다.


## Flyway V2 호환 인프라 수정 (통합 전 기록)

별도 worktree `C:\workspace\automation-portal-flyway-v2-ci`, 브랜치 `fix/infra/flyway-v2-ci`에서 작업한다.
기준 main은 `d7d496fc7178f0c2040ccf937727b7c47256f038`이다.
기존 `feat/infra/gradle-build-ci`의 미커밋 4개 파일은 변경하거나 가져오지 않는다.
해당 V2 작업 당시에는 JUnit build 옵션을 합치지 않았다. 아래 기록 이후 최신 main 통합본에서는 두 기능을 함께 사용한다. 기존 GitHub Actions가 수정된 스크립트를 그대로 호출한다.

### 검증 정책

- 버전 SQL 파일을 숫자 버전 순으로 정렬하고 V1과 중복 없는 버전 목록을 요구한다.
- DB의 이력이 소스와 정확히 같은지 검사한다. 각 행의 설치 순서·버전·SQL 유형·파일명·성공·체크섬을 비교한다.
- 체크섬은 Flyway의 UTF-8/BOM/줄바꿈 처리와 동일한 CRC32를 사용한다.
  구현 근거: https://github.com/flyway/flyway/blob/main/flyway-core/src/main/java/org/flywaydb/core/internal/resolver/ChecksumCalculator.java
- V3 등 향후 버전도 소스에 있으면 모두 적용돼야 한다. 이력 개수만 늘려 통과시키지 않는다.
  Repeatable, baseline, 사용자 정의 위치/파일명 규칙은 별도 검토 대상이며 자동으로 무시하지 않는다.
- 기존 업무 테이블 15개·합성 데이터 16행 검증을 유지한다.
- V1의 org_units.code는 NOT NULL이다. V1 호환 경로에서만 컬럼 존재를 확인한 후 동적 SQL로 채운다.
  V2 경로에서는 org_units(name)만 사용하며 삭제된 컬럼을 SQL 실행 대상으로 참조하지 않는다.
- V2가 소스에 있으면 seed_records가 반드시 존재해야 한다. courses/tasks/users 각각 ID 1을 기록한 3행을
  삽입하고 행 수뿐 아니라 table_name/row_id 값도 재기동·복원 전후 비교한다.
- 전체 schema/data dump 지문 비교는 그대로 유지해 seed_records의 PK·내용과 변경된 제약조건도 포함한다.
- `flyway-v2-constraints.sql`은 전용 source DB에서만 실행하고 마지막에 ROLLBACK한다.
  정상 리더 2종·열람 화면 3종은 허용하고, 잘못된 역할·NULL 중복·사업 간 외부 키 중복·seed PK 중복은
  SQLSTATE(23514/23505)와 실제 제약명까지 일치해야 한다. 객체 부재 등 다른 오류로 통과할 수 없다.
  PostgreSQL 시퀀스 증가는 롤백되지 않으므로 검사 대상 역할/과정의 시퀀스 간격은 발생할 수 있다.
  businesses는 별도 명시 ID로 검사해 기존 복원 후 ID=2 검증을 유지한다.
- D-03은 15개 고정 개수/문자열 V1 prefix 검사 대신 동일 manifest 검증을 사용한다.
  V2가 있으면 seed_records도 실제 NLP 계정의 읽기/삭제 거부 대상으로 추가한다.
  V1은 단계별 45개, V2는 단계별 47개 거부가 정상이다. 일반 권한 적용 정책은 변경하지 않는다.

### 실행 및 로컬 V2 취급

```powershell
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal-flyway-v2-ci/tests/infra/flyway_backup_restore.py --ci --test-root /tmp/ax-v1-compat-tests
```

첨부 V2는 worktree의 커밋 대상에 추가하지 않는다. 테스트용 별도 소스 복사본의
`apps/api/src/main/resources/db/migration/`에만 바이트 그대로 복사하고, 그 복사본에서 같은 명령을 실행한다.
D-03 역시 해당 소스 복사본의 `tests/infra/d03_permissions.py`로 실행한다.
저장소 밖 캐시만 순차적으로 재사용하고 실제 개발 DB/기존 Docker 볼륨에는 접근하지 않는다.
V1·V2 SQL 및 백엔드 코드는 수정하지 않는다. 전체 임시 디렉터리에는 비밀값 파일이 있으므로 공유하지 않는다.

### 검증 한계와 백엔드 반영

백엔드 PR 전체 소스는 확보하지 않았다. 최신 main + 첨부 V2 SQL의 조합을 검증하며,
시험 로그인·세션 인증·Entity 매핑·추가 환경변수·보안 필터·실제 백엔드 JUnit과 동일한 환경이 아니다.
백엔드 브랜치에서 통합 후 Actions를 다시 실행해야 한다.
V2 CHECK는 이미 존재하는 LEADER/VIEWER의 새 분류 값이 NULL이면 이관 시 실패할 수 있고,
전역 UNIQUE도 서로 다른 사업의 기존 external_key가 중복되면 실패할 수 있다.
이번 fresh DB 검증은 기존 운영 데이터 이관의 안전성을 증명하지 않는다.

사용자 승인 전에는 Commit/Push/PR을 만들지 않는다. 승인 후 이 worktree의 인프라 변경만 커밋·푸시하고,
백엔드 담당자는 해당 커밋을 자기 PR 브랜치에 cherry-pick한 뒤 원본 V2를 포함한 CI를 실행한다.
첨부 SQL을 인프라 커밋에 중복 포함하지 않는다. JUnit 브랜치는 이후 별도로 통합하며
`flyway_backup_restore.py`, `test_flyway_ci.py`, README의 겹치는 부분은 양쪽 기능을 보존해야 한다.


### 2026-11-03 실제 검증 결과

| 검증 | 결과 |
| --- | --- |
| Linux Python 회귀 | 30개 통과, 건너뜀 없음 |
| V1-only 통합 | Fixture 15개 테이블·16행, 재기동, 백업·복원·재생성, 복원 후 재기동, Identity 다음 ID=2 통과 |
| V1+첨부 V2 통합 | 두 마이그레이션 모두 성공, 기존 Fixture와 seed_records 3행의 전체 복원·영속성·Identity 통과 |
| V2 제약조건 | SQLSTATE·제약명 일치 거부 11개 및 정상 역할 유형 5개 통과, 데이터 롤백 |
| V1-only D-03 | 네 단계 45개씩 총 180개 거부(42501), NLP CRUD·시퀀스·권한 재적용 통과 |
| V1+V2 D-03 | 네 단계 47개씩 총 188개 거부(42501), seed_records 보존·NLP CRUD·시퀀스·권한 재적용 통과 |
| V2 원본 | SHA-256 c75d2b9c379004b542f657f446270202e7a50d1044913b60535118bad98dee6e, 테스트 복사본과 동일 |
| 실행된 Flyway 체크섬 | V1=1395713713, V2=-1868504925, 소스 계산값과 실제 이력 일치 |

결과 파일:

```text
/tmp/ax-v1-compat-tests/e86929a9ade248ffa0cd603b7e6f1e11/result.json
/tmp/ax-v2-compat-tests/a649b5a588844eb89b6c37bbe36e6fbb/result.json
/tmp/ax-v1-d03-compat-tests/6e3806760711439dbf452a82036ce82c/result.json
/tmp/ax-v2-d03-tests/53613a25dec047b8a22f858c688e4438/result.json
```

V2 임시 검증 소스는 `/tmp/ax-v2-validation/ad0dbb9bc0ee4a60979671b824f4ca00/source/`에 있다.
백엔드 PR 전체 소스가 아니라 main + 첨부 V2 조합이다. 시험 로그인·세션·추가 Entity와
실제 백엔드 PR의 GitHub Actions 및 JUnit 실행은 미검증이다.

초기 Docker 미실행, 이전 캐시 접근 권한, 임시 소스 누락 및 네트워크 주소 풀 소진으로 중단된 실행이 있었다.
환경 준비 후 새 캐시·검증 소스를 사용하고 이번 작업에서 만든 임시 프로젝트만 선별 정리한 뒤
위 전체 테스트를 새 프로젝트에서 재실행해 종료 코드 0으로 통과했다. 실패를 무시하거나 SQL을 완화하지 않았다.
임시 컨테이너·네트워크를 정리할 때도 볼륨 삭제 옵션과 파일 삭제는 사용하지 않으며,
바인드 데이터·백업·로그는 보존한다. 기존 개발 DB/볼륨 및 다른 프로젝트에는 접근하지 않는다.

## JUnit + Gradle build 확장 (통합 전 기록)

`--gradle-build`는 기본 비활성이다. 기존 로컬 명령은 그대로 동작하며, 현재 GitHub Actions의
`spring-postgres` job에서만 명시적으로 활성화한다. job 이름과 PostgreSQL 전용 job은 유지한다.

```powershell
wsl -d Ubuntu -- python3 -u -B /mnt/c/workspace/automation-portal/tests/infra/flyway_backup_restore.py --ci --gradle-build --test-root /tmp/ax-gradle-ci-tests
```

반복 검증에는 저장소 밖의 기존 Gradle 캐시를 `--gradle-cache /tmp/<캐시 경로>`로 지정할 수 있다.
다른 실행과 캐시를 동시에 사용하지 않는다. 최초 실행에서는 테스트 의존성도 다운로드한다.

실행 순서는 다음과 같다.

1. 기존 격리 DB를 healthy 상태로 만들고 Spring Boot로 Flyway V1을 적용·검증한다.
2. 같은 네트워크·DB와 Java 21 이미지에서 `bash ./gradlew --no-daemon --console=plain --stacktrace build`를 실행한다.
3. `SPRING_DATASOURCE_URL/USERNAME/PASSWORD`에는 해당 테스트 DB의 값만 전달한다.
   URL은 컨테이너 기준 `jdbc:postgresql://db:5432/automation_portal_flyway_test`이다.
   부모의 DB·Spring·Compose 설정과 Java/Gradle 실행 옵션은 Java 실행 환경에서 제거한다.
4. JUnit XML의 실행 수가 1개 이상이고 실패·오류·건너뜀이 모두 0인지 확인한다.
   현재 소스에는 날짜 계산 11개와 Spring 컨텍스트 1개가 있다. JAR 생성도 확인한다.
5. 빌드 전후 업무 행 수와 Flyway 이력이 동일한지 확인한 뒤 기존 합성 데이터를 삽입한다.
6. 기존 재기동·백업·복원·영속성·시퀀스 검증을 이어서 실행한다.

Gradle의 비정상 종료, JUnit 실패, XML 누락, 데이터 오염은 전체 실행 실패다.
`-x test`, `ignoreFailures`, `continue-on-error`를 사용하지 않는다.
Gradle 컨테이너 실행 제한은 900초이며, 시간 초과 시 해당 테스트 컨테이너만 중지한다.
추가 빌드가 없는 기존 모드와 D-03의 `boot()` 호출 방식은 유지한다.

### 결과 확인과 보고서 보안

- 콘솔: `GRADLE_BUILD_START`, `GRADLE_BUILD_OK` 및 마지막 `PASS`/종료 코드 0을 확인한다.
- `<TEST_DIRECTORY>/result.json`: 전체 결과와 `gradle_build`의 실행·실패·오류·건너뜀 수.
  옵션을 생략하면 `gradle_build`는 null이다.
- `<TEST_DIRECTORY>/reports/junit/`: 마스킹된 JUnit XML.
- `<TEST_DIRECTORY>/reports/html/`: 마스킹된 HTML·CSS·JS. 내려받은 후 `index.html`을 연다.
- `<TEST_DIRECTORY>/reports/gradle-build.log`: 마스킹된 빌드 로그.
- `<TEST_DIRECTORY>/reports/gradle-build.json`: 빌드·JUnit·JAR 검증이 모두 성공했을 때 생성한다.

Gradle 실패·타임아웃에도 생성된 보고서와 로그를 수집한다. 테스트가 시작되기 전에 실패하면
JUnit XML/HTML이 없을 수 있으며, 이 경우 빌드 로그를 확인한다.
원본 보고서는 테스트 복사본 아래 보존하되 업로드하지 않는다.
등록된 임시 DB 비밀번호와 그 HTML/JSON 표현을 치환한 텍스트 보고서만 전용 폴더에 복사한다.
허용하지 않은 확장자·JUnit binary 출력·JAR·env·dump·DB 폴더는 artifact에 포함하지 않는다.
예상 보고서 경로 밖으로 연결되는 심볼릭 링크와 비밀번호가 포함된 파일명은 거부한다.

Actions는 성공·실패 시 `reports/`만 `spring-postgres-test-reports` artifact로 7일 보관한다.
전체 임시 경로를 업로드해서는 안 된다. 콘솔의 마스킹은 artifact에 자동 적용되지 않으므로
업로드 전에 별도로 치환한다. 애플리케이션이 출력하는 모든 임의의 비밀값을 탐지하는 도구는 아니므로
테스트 코드에서도 비밀번호·토큰을 출력하지 않는다.
job 강제 취소나 Runner 장애 시에는 보고서 수집이 완료되지 않을 수 있다.

### 2026-11-02 로컬 검증 결과

기준 main `ee12f36`, 작업 브랜치 `feat/infra/gradle-build-ci`에서 WSL Ubuntu와 Java 21 컨테이너로 검증했다.
기존 저장소 밖 Gradle 캐시를 순차 재사용했으며, 개발용 DB·데이터 볼륨에는 적용하지 않았다.

| 검증 | 실제 결과 |
| --- | --- |
| Python 인프라 회귀 테스트 | Linux 32개 통과, 건너뜀 없음 |
| JUnit 날짜 계산 / Spring 컨텍스트 | 11개 / 1개, 실패·오류·건너뜀 0 |
| Gradle 전체 build | 성공, 실행 JAR 및 plain JAR 생성 |
| 기존 통합 검증 | V1, 업무 테이블 15개·합성 데이터 16행, 재기동, 백업·복원·영속성·identity ID=2 통과 |
| 기존 PostgreSQL CI 스크립트 | Compose·Healthcheck·정상/오류 인증·SQL 통과 |
| D-03 전체 격리 회귀 | 네 단계 거부 180개(42501), NLP CRUD, 실제 복원·권한 재적용·영속성 통과 |
| 보고서 비밀정보 검사 | 마스킹된 보고서 11개에서 해당 실행의 테스트 비밀번호 미검출 |
| 워크플로 정적 검증 | actionlint v1.7.12 통과, 기존 PostgreSQL job 및 검사 이름 유지 |

실제 실패·타임아웃을 모의한 회귀 테스트에서도 오류 전파·컨테이너 중지·마스킹 보고서 보존을 확인했다.
실제 JUnit 실행은 위 12개가 모두 성공했다. 백엔드 코드·Compose·Flyway SQL·D-03 파일은 변경하지 않았다.
GitHub Runner에서의 실행과 artifact 업로드는 아직 검증하지 않았다. Commit·Push·PR은 진행하지 않았다.

```text
/tmp/ax-gradle-ci-tests/60f1dfeb1caf4fdeb199a70972dc8e69/result.json
/tmp/ax-gradle-ci-tests/60f1dfeb1caf4fdeb199a70972dc8e69/reports/
/tmp/ax-gradle-d03-regression/8e343975420243f6a5a763fb1d3b9b32/result.json
```


## 2026-11-03 최신 main 통합 최종 검증

기준 main: `1894b6a30bd258ebad29e0268fdcab628136e55b`.
통합 worktree: `C:\workspace\automation-portal-gradle-ci-integration`.
원본 4개 파일 백업: `C:\workspace\gradle-ci-backup-20261103-96bd605906d2`.
원본 브랜치와 백업본의 SHA-256 4개 모두 일치함을 확인했다.

| 항목 | 최종 수정본의 실제 결과 |
| --- | --- |
| Linux Python 인프라 회귀 | 43개 통과, 건너뜀 없음 |
| Windows Python 회귀 | 43개 중 41개 통과, Linux 전용 2개는 조건부 건너뜀 |
| PostgreSQL 기존 CI | Compose·Healthcheck·TCP 인증·SQL·잘못된 비밀번호 거부 통과 |
| actionlint v1.7.12 | 공식 배포 ZIP의 SHA-256 확인 후 통과(ShellCheck 별도 실행 제외) |
| workflow 실행 조건·기존 postgres job | HEAD와 비교하여 그대로 유지됨 확인 |
| git diff --check·Python AST·충돌 표식 | 통과 |
| Spring Boot·Flyway | V1·V2 파일명/체크섬/설치 순서/성공 여부 일치 |
| Gradle build·전체 JUnit | 성공, 74개 실행·실패/오류/건너뜀 모두 0, JAR 생성 |
| Fixture | 기존 업무 15개 테이블 16행 및 seed_records 3행, build 전후 빈 업무 DB/이력 보존 |
| V2 제약조건 | UNIQUE·CHECK의 정확한 SQLSTATE·제약조건 이름 및 정상 역할 사례 통과 |
| 재기동·백업/복원·영속성 | 지문 일치, 복원 컨테이너 재생성 및 Spring Boot 재기동 통과 |
| 시퀀스 | 복원 후 businesses 신규 identity ID=2 |
| D-03 전체 격리 검증 | 네 단계 총 188개 거부=42501, 없는 객체=42P01 별도 확인, NLP CRUD 통과 |
| D-03 실제 복원·정책 재적용 | public USAGE 회수, 업무 테이블/시퀀스 차단, 비관리자 automation_portal/Flyway·기존 비밀번호·영속성 유지 |
| 업로드용 보고서 검사 | 68개, 실제 해당 테스트 DB·복원 비밀번호 미검출, 허용 확장자만 존재 |
| 실제 GitHub Runner·artifact 업로드 | Commit/Push하지 않았으므로 미실행 |

두 최종 전체 격리 실행은 각각 종료 코드 0이다. D-03은 주 통합 테스트가 끝난 뒤 같은
저장소 밖 Gradle 캐시를 순차 재사용했다. 테스트 종료 후 이번 테스트 DB만 중지했고
데이터·백업·로그는 보존했다. 개발 DB와 `.env`를 조회/변경하지 않았으며,
공용 Compose·백엔드 코드·Flyway SQL·D-03 정책 파일도 변경하지 않았다.

### 앞선 실패와 보완 내용

첫 시도는 DB 초기화 Healthcheck 120초 제한으로 실패했다. 다음 시도의
Spring Boot/Flyway V1·V2는 통과했지만 build와 별도 D-03 실행 중 Docker 응답 시간 초과,
WSL `WSAETIMEDOUT`, 격리 PostgreSQL 프로세스 비정상 종료·자동 복구를 관측했다.
두 실행은 종료 코드 1이었고 성공으로 처리하지 않았다.
당시 두 Java 컨테이너 메모리는 약 697MiB/597MiB, 엔진 메모리 한도는 약 3.78GiB였다.
자원 경합은 가능성이며 단일 원인이나 OOM으로 확정하지 않는다.
Docker/WSL 전체 재시작, 개발 컨테이너 조작, 제한 시간 확대, 테스트 건너뛰기는 하지 않았다.

정리 단계의 docker stop 시간 초과가 원래 실행 오류를 덮어쓰는 문제를 발견하여
`stop_java()`로 원래 예외를 유지하고 `JAVA_CLEANUP_ERROR`를 별도로 보고하도록 보완했다.
정리만 실패해도 CI는 실패한다. 관련 회귀 3개를 추가한 뒤 Linux 43개를 전부 재검증했고,
이 보완을 포함한 최종 코드로 위 전체 통합 테스트와 D-03을 순차 통과했다.

D-03 순차 첫 시도는 Docker 네트워크 주소 풀 소진으로 DB 생성 전에 실패했다.
이번 작업에서 만든 중지된 프로젝트 5개만 라벨·중지 상태·임시 바인드 경로를 먼저 검증하고
컨테이너·네트워크만 정리했다. 볼륨 삭제 옵션과 데이터 파일 삭제는 사용하지 않았고
기존 프로젝트는 대상으로 삼지 않았다. 이후 새 임시 DB로 D-03을 전체 재실행해 통과했다.

최종 성공 결과(전체 폴더 공유 금지, 임시 비밀번호와 DB 데이터 포함):

```text
/tmp/ax-gradle-main-sequential/c9c1507a48e64f01ae3ea51e2bfe078a/result.json
/tmp/ax-gradle-main-sequential/c9c1507a48e64f01ae3ea51e2bfe078a/reports/
/tmp/ax-gradle-main-d03-final/3e543219ad644e45a3bcdbd8b63901a2/result.json
/tmp/automation-portal-postgres-ci.s5EQxK0A
```

이전 실패 기록은 다음 저장소 밖 경로에 보존되어 있다.

```text
/tmp/ax-gradle-main-integration/1ac0060f656d43c1b18bdde2c7193a99
/tmp/ax-gradle-main-integration-retry/f1ac0aa2971d4ad6ad64f87deaf35b05
/tmp/ax-gradle-main-d03/4c04f6fed8814efd9648291e62eca15f
/tmp/ax-gradle-main-d03-sequential/d3c56ed207c245dab0489065786c1689
```

Docker 자원이 제한된 로컬 환경에서는 전체 통합 검증과 D-03을 순차 실행한다.
Gradle 캐시는 동시에 공유하지 않는다. 오래된 테스트 네트워크를 정리해야 한다면 해당 테스트의
라벨·임시 데이터 경로·중지 상태를 검증하고 기존 개발 DB와 볼륨은 대상으로 포함하지 않는다.
GitHub Runner에서의 실행 시간과 artifact 다운로드/표시는 Push 이후 별도로 확인해야 한다.


## Flyway CI 자원 정리 정책 (2026-11-09)

`--ci`에서는 매 실행의 UUID와 `resources.json` 소유 기록을 사용한다.
원본과 복원 프로젝트는 Docker 생성 전에 등록하고, 별도 임시 Compose 오버레이로
컨테이너·네트워크에 실행 ID 라벨을 부여한다. Java 검사에는 ID 파일도 사용한다.
종료 시 전체 자원의 ID, 프로젝트·실행 라벨, bind 경로, 네트워크 연결을 검증한 뒤
해당 실행의 컨테이너와 네트워크만 제거한다. 예상 밖 자원이 있으면 삭제하지 않고 실패한다.
정리 오류는 원래 시험 오류를 가리지 않으며, 시험 성공 후 정리만 실패해도 CI는 실패한다.

로컬 실행(`--ci` 없음)은 기존처럼 DB를 중지하고 컨테이너·네트워크·데이터를 보존한다.
일반 `ops/postgres.py verify` 호출도 기존 동작을 유지한다. 선택적 `register_project`
callback은 Flyway CI가 복원 초기화 실패 시에도 정리 대상을 확보하기 위한 용도이다.

시험 폴더는 `<test-root>/<UUID>`이며 CI는 `$RUNNER_TEMP/ax-flyway-tests`를 사용한다.
`data/`, `restore/<UUID>/data/`, dump와 dump 메타데이터, Gradle 캐시는 자동 삭제하지 않는다.
공유 `--gradle-cache`도 정리 대상이 아니다. 디스크 보관 기간은 별도 정책이 필요하다.
기존 DB·볼륨·이미지·다른 프로젝트에 대한 정리나 전역 prune은 수행하지 않는다.

- `resources.json`: 실행 UUID, 프로젝트, 예상 경로와 관측한 자원 ID. 비밀번호 제외.
- `reports/test-result.json`: 성공 또는 실패한 시험 단계. 정리 결과와 분리한다.
- `cleanup.json`, `reports/cleanup.json`: 정리 성공 여부와 제거한 ID 또는 마스킹한 오류.
- `reports/`: 기존 JUnit·Gradle 보고서와 마스킹한 애플리케이션·Docker 진단 로그,
  전체 시험 결과 및 생성에 성공한 복원 검증 JSON. 기존 artifact 경로로 수집된다.
- `test.env`, `restore.env`, PGDATA, dump는 artifact 대상이 아니다. 시험 비밀번호가
  있는 env 파일과 보존 데이터는 외부 시험 폴더에 남으므로 접근 권한을 제한한다.

Docker 없이 회귀 테스트를 실행하려면 저장소 루트에서 다음을 사용한다.

```bash
python3 -B -m unittest discover -s tests/infra -p 'test_flyway_ci.py' -v
```

### 최신 로컬 검증 결과 (2026-11-09)

기준 HEAD는 `a4c287d4c6582ebb793817c00c1f7223a6785a66`이다.
아래 결과는 Windows의 WSL2 Linux AMD64 격리 시험 환경에서 수행한 기록이며,
ARM64 self-hosted GitHub Actions에서의 실행 결과를 의미하지 않는다.

| 검증 항목 | 결과 |
| --- | --- |
| `--ci --gradle-build` 정상 시나리오 | Gradle build 성공, JUnit 222개 통과(실패·오류·건너뜀 0개) |
| Flyway 및 업무 데이터 | V1~V5 적용, 이력·체크섬, Fixture 및 제약조건 검증 통과 |
| 백업·복원 및 영속성 | 백업·복원, 재기동, fingerprint 및 Identity 시퀀스 검증 통과 |
| 정상 종료 정리 | 시험 결과 성공, cleanup 성공, 해당 실행의 컨테이너·네트워크 잔여 없음 |
| Fixture 이후 중간 실패 | 의도한 예외와 실패 단계 보존, cleanup 별도 성공 기록, 해당 실행의 컨테이너·네트워크 잔여 없음 |
| DB 부분 기동 실패 | 시험 전용 Healthcheck 실패를 원인으로 기록, cleanup 오류로 원인을 덮어쓰지 않음, cleanup 성공 및 해당 실행의 컨테이너·네트워크 잔여 없음 |
| 기존 환경 보존 | 개발 DB의 ID·healthy 상태·bind 경로 및 기존 Docker 자원과 작업 파일 보존 확인 |
| ARM64 self-hosted GitHub Actions | 미검증. 실제 러너 실행 및 artifact 수집 결과 확인 필요 |
| 강제 종료 및 러너 장애 | 미검증. SIGKILL·호스트 장애 등으로 finally가 실행되지 않을 수 있음 |

중간 실패와 DB 부분 기동 실패는 저장소 외부의 시험 전용 드라이버·오버레이를 사용해
각각 한 번 실행했다. 두 시험의 비정상 종료는 의도된 결과이며, 원래 실패 기록과
cleanup 성공 기록을 각각 확인했다. 기존 프로젝트 코드와 개발 DB에는 실패를 주입하지 않았다.
시험 데이터·dump·Gradle 캐시는 정리 성공 시에도 보존한다.

workflow 보조 정리 단계는 이번 변경에 포함하지 않았다. 강제 종료 등으로 잔여 자원이
발견되면 소유 기록을 검토하고 별도 승인 후 처리한다. 전역 prune이나 무조건적인 삭제는 사용하지 않는다.
