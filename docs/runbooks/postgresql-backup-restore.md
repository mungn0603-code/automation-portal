# PostgreSQL 17 백업·격리 복원 검증

## 범위와 안전 조건

- 원본 DB는 이미 실행 중이어야 한다. 도구가 원본을 시작·중지·재생성하지 않는다.
- `pg_dump` custom 형식으로 현재 DB의 일관된 스냅샷을 백업한다. 별도 업무 테이블이나
  Flyway 파일을 만들지 않는다. `pg_restore`는 백업에 들어 있는 기존 구조·데이터만 복원한다.
- 복원 대상은 별도 Compose 프로젝트의 `automation_portal_restore_test` DB다. 포트를 공개하지
  않으며 기존 `compose.yaml`과 `infra/compose/ci.yaml`을 재사용한다.
- 원본 DB나 이미 존재하는 DB를 복원 대상으로 지정하는 옵션은 제공하지 않는다.
  `--clean`, `--create`, DROP, 데이터/볼륨 삭제 명령도 사용하지 않는다.
- 검증 후 테스트 DB만 정지한다. 데이터·컨테이너·검증 결과는 유지한다.
- 테스트 초기화에는 Desktop 바인드 마운트의 지연을 고려한 별도 Healthcheck 대기값을
  사용한다. 원본 Compose와 CI의 Healthcheck 값은 변경하지 않는다.
- 일반 `docker compose config` 전체 출력과 `.env`·`restore.env` 내용은 공유하지 않는다.

## 준비

프로젝트 루트의 Windows PowerShell에서 Python 3와 Docker Desktop이 실행 가능한지
확인한다. 현재 개발 `.env`는 그대로 사용하며 비밀번호를 인자로 넣지 않는다.
Docker/WSL 샌드박스 접근이 차단된 경우 필요한 실행 권한을 확보한다.

## 1. 백업

```powershell
python -B ops/postgres.py backup
```

기본 경로는 Git에서 제외된 `infra/runtime/backups/`다. 파일 이름은 UTC 시각과 난수로
유일하게 만들며 기존 파일을 덮어쓰지 않는다.

- `postgres_<시각>_<식별자>.dump`: custom 백업(바이너리)
- 같은 이름의 `.dump.json`: 생성 시각, 원본 DB, 용량, SHA-256, 스키마/데이터 지문 등

두 파일을 한 세트로 보관한다. 실패한 실행은 JSON 없는 불완전한 dump를 남길 수 있다.
성공 메시지·JSON·체크섬이 확인된 백업만 복원에 사용한다. PowerShell의 `>`로 dump를
직접 저장하지 않고 Python 바이너리 스트림을 사용해 파일 인코딩 손상을 방지한다.

## 2. 백업부터 복원·영속성까지 한 번에 검증

```powershell
python -B ops/postgres.py backup --verify
```

Windows 파일시스템의 테스트 DB 초기화가 오래 걸리면 WSL Ubuntu의 Linux 폴더를
테스트 저장소로 지정할 수 있다. 프로젝트 루트의 PowerShell에서 다음을 실행한다.
원본 DB의 경로는 바꾸지 않으며 백업은 기존 저장소의 Git 제외 경로에 생성된다.

```powershell
wsl -d Ubuntu -- python3 -B /mnt/c/workspace/automation-portal/ops/postgres.py backup --verify --test-root /tmp/automation-portal-restore-tests
```

순서:

1. 원본 `db`의 healthy 상태·바인드 마운트·호스트 `PG_VERSION=17` 확인
2. `pg_dump`와 archive 목록·SHA-256·스키마/데이터 지문 생성
3. 새 테스트 프로젝트·DB·계정·무작위 비밀번호·별도 호스트 데이터 폴더 생성
4. 백업 체크섬 확인 후 빈 테스트 DB에 `pg_restore --exit-on-error` 실행
5. 복원 DB를 다시 덤프해 스키마·데이터 지문 비교(내용은 출력하지 않음)
6. 테스트 컨테이너만 재생성해 마운트와 지문 보존 확인
7. 원본 컨테이너 ID·바인드·healthy 상태가 유지되는지 확인
8. 테스트 DB만 정지, 결과·데이터 유지

원본에 쓰기를 추가하거나 원본을 재시작하지 않는다. 백업 이후 원본에서 팀원이 변경한
데이터와 비교하는 것이 아니라, 백업 시점의 스냅샷과 복원 DB를 비교한다.
WSL에서 호스트 PG_VERSION 읽기 권한이 없으면 확인된 동일 바인드 파일을 컨테이너에서
읽고 그 방법을 백업 JSON에 남긴다. 원본 디렉터리 권한은 변경하지 않는다.

## 3. 기존 백업의 복원 검증

```powershell
python -B ops/postgres.py verify "infra/runtime/backups/<실제 백업 파일명>.dump"
```

메타데이터가 없거나 체크섬이 다르면 테스트 DB를 만들기 전에 중단한다.
백업은 이 도구로 만든 신뢰할 수 있는 파일만 사용한다.

## 결과 확인

기본값은 `infra/runtime/restore-tests/<식별자>/verification.json`에 결과를 저장한다.
`--test-root`를 지정하면 해당 폴더 아래에 복원·재생성 결과와 지문을 저장한다.
`restore.env`에는 테스트 전용 비밀번호가 있으므로 공유하거나 Git에 추가하지 않는다.
원본 비밀번호를 테스트 DB로 복사하지 않는다. 테스트 DB와 백업 폴더는 자동 삭제하지
않으며 정리는 담당자 확인 후 별도로 진행한다.

검증 지문은 소유자·권한·덤프 주석·무작위 restrict 키를 제외한 객체별 SQL을 비교하고
COPY 데이터는 그대로 보존한다. 복원된 애플리케이션의 권한·성능·기능 전체를 보증하는
검사는 아니다. 큰 DB에서는 SQL 추출 비교의 메모리 사용도 측정해야 한다.

## 백업 범위와 다음 단계

- 이 백업은 단일 DB다. 글로벌 역할·tablespace·OS 설정·환경변수·업로드 파일은 포함하지 않는다.
- 복원은 소유자/권한을 이식하지 않고 테스트 계정에 복원한다. 향후 별도 역할을 참조하는
  정책 등이 추가되면 역할 준비와 실제 운영 권한 복구 검증이 별도로 필요하다.
- 업로드 파일이 생기면 DB와 같은 복구 시점으로 보관하는 절차를 추가한다.
- 일일 예약, 실패 알림, 보관 기간, Google Drive 외부 복사·암호화·별도 장비 복구는 후속 작업이다.
- Mac/Colima와 빈 장비 복구 리허설은 별도 검증한다.

공식 근거:
[pg_dump 17](https://www.postgresql.org/docs/17/app-pgdump.html),
[pg_restore 17](https://www.postgresql.org/docs/17/app-pgrestore.html).

## 2026-10-30 실행 결과

| 검사 | 실제 결과 |
| --- | --- |
| Windows Python의 원본 pg_dump | 성공, 1,293바이트 custom archive와 JSON 생성 |
| Windows 폴더의 첫 복원 테스트 | 초기 DB가 healthy에 도달하지 못함. OOMKilled=false 확인. 테스트 DB 정지, 데이터 보존 |
| WSL의 첫 원본 파일 확인 | 호스트 PG_VERSION 읽기 권한으로 중단. 권한 변경 없이 동일 바인드 파일을 컨테이너에서 확인하도록 보완 |
| WSL Linux 폴더에서 전체 재검증 | 백업·체크섬·격리 복원 성공 |
| 복원 후 재덤프 | 스키마·데이터의 정규화 지문이 백업과 일치 |
| 테스트 컨테이너 재생성 | 컨테이너 ID 변경, 같은 바인드·스키마·데이터 지문 유지 |
| 원본 DB 보존 | 기존 컨테이너 ID·바인드·healthy 상태 유지. 중지·재생성·스키마 변경 없음 |
| 기존 CI 설정 | actionlint 1.7.12와 Bash 문법 검사 통과. DB/SQL CI는 이번 작업에서 재실행하지 않음 |
| 도구 보호 장치 | Git 제외되지 않은 저장소 내부 경로 거부, COPY 행 변화 감지·덤프 메타데이터 차이 정규화 확인 |

성공한 백업은 `infra/runtime/backups/postgres_20261030T013626Z_2e76ac14.dump`와 해당 JSON이다.
복원 검증 결과는 WSL의
`/tmp/automation-portal-restore-tests/386187bd26484c9f8109c19b89b1c4ca/verification.json`에 있다.
민감할 수 있는 백업·테스트 환경 파일은 Git에 추가하지 않았다.

Windows 바인드 폴더는 초기화 대기값을 보완했지만 그 조건의 전체 복원은 재검증하지 않았다.
성공 범위는 Docker Desktop을 사용하는 WSL Ubuntu의 Linux 테스트 데이터 폴더다.
실패한 테스트와 성공한 테스트의 데이터는 모두 보존했고 테스트 컨테이너는 정지했다.
현재 DB 스냅샷 기준 결과이므로 업무 테이블·역할·업로드 파일이 추가된 뒤 다시 검증해야 한다.
