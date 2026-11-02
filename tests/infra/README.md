# Flyway 업무 스키마 백업·복원 검증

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
4. `flyway_schema_history`의 성공한 V1 한 건을 확인한다.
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
| `spring-postgres` / Spring Boot Flyway and backup restore | 회귀 검사, Spring Boot/Flyway V1, 합성 데이터, 백업·복원·재생성, 복원 DB 재기동·시퀀스 |

두 job은 독립된 Ubuntu 24.04 Runner에서 실행한다. 기존 인증 검사를 통합 스크립트에
복제하지 않으며, 통합 테스트가 사용하는 기존 Compose와 백업 도구를 재사용한다.
통합 job은 Java 21 컨테이너를 준비하고 다음 명령을 실행한다. Java를 Runner에 따로
설치하지 않으며, 백엔드의 Gradle·Spring Boot·Flyway 버전 설정을 그대로 따른다.

```bash
python3 -B -m unittest discover -s tests/infra -p 'test_*.py' -v
docker pull eclipse-temurin:21-jdk
python3 -u -B tests/infra/flyway_backup_restore.py --ci --test-root "$RUNNER_TEMP/ax-flyway-tests"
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

기준 main `b993a61`에서 작업했다. `.env`와 개발 DB 구성이 없는 임시 소스 복사본에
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

브랜치 `test/infra/flyway-backup-restore`, 기준 커밋 `49325b5`에서 실행했다.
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
