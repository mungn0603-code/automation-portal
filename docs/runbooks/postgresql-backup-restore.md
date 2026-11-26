# PostgreSQL 17 백업·격리 복원 검증

## 정책 출처와 현재 적용 범위

이 문서는 단계별 구현·검증 이력을 보존한다. 02:30 KST·macOS launchd·외부 DB 14일/PDF 7일·월별 6개월·Google Drive 스트리밍·외부 암호화·동일 메신저 채널은 **동일 프로젝트의 다른 팀이 진행한 의뢰사 Q&A를 참고한 설계 기준**이며, 우리 팀이 직접 확정받은 운영 정책이 아니다. 운영 Mac 자동 로그인·Drive 연결의 완료 근거도 우리 팀에는 없다.

코드에서 검증하는 입력 제약과 운영 승인 여부는 별개다. [backup_retention.py](../../ops/backup_retention.py)는 외부 DB 14일·PDF 7일·월별 6개월 입력을 고정 검증하고, 로컬 보관은 null 또는 명시적인 7일만 허용한다. [backup_scheduler.py](../../ops/backup_scheduler.py)의 launchd 템플릿도 02:30 입력을 요구하지만 XML 생성만 하며 등록하지 않는다. 이 값들은 자동 적용되는 승인된 운영 기본값이 아니다. 로컬 7일·최소 보관 수·월별 전체 대상·삭제 권한은 팀 내부 제안 또는 추가 확인 사항이다.

후반 F19-3A/3B/3C/4 절에는 합성 제어·암호화/저장소 경계·보관 계획·비활성 스케줄 기반이 추가되었다. 앞 절의 ‘미구현’은 당시 단계 기록으로 읽는다. 실제 서비스 제어·운영 DB/PDF 일관성 백업·age·Drive 원격 업로드·삭제·launchd 등록·실패 알림·빈 장비 복구는 검증 완료가 아니다. 최신 개요는 [인프라 README](../../infra/README.md#백업-및-복구)를 따른다.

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

## F19-2: 로컬 DB·PDF 통합 백업 실행기

기준 main: `9da141b32ae9c21cfece7062dba240666b66b3c4` (PR #136 병합).
기존 단일 DB 백업·격리 복구 CLI와 위 조사 이력은 유지한다.
이번 단계는 구현과 합성 시험이다. 운영 백업·복구, 서비스 정지, 외부 업로드,
스케줄러 등록, 알림 전송을 수행하지 않는다.

### 현재 구현과 실행 제한

`ops/backup.py`는 기존 `ops/postgres.py.backup()`을 호출하며 dump 로직을 복제하지 않는다.

- `create --config <외부 JSON>`: 명시적 Compose 대상과 PDF 경로로 묶음을 준비한다.
- `verify <묶음>`: Manifest 계약, DB/PDF 해시·크기·파일 목록·완료 상태를 검사한다.
- `restore-plan <묶음>`: 먼저 동일한 무결성 검사를 수행한 후 계획 JSON만 반환한다.
- 실제 DB 복구, 외부 복사, 보관 정리 명령은 구현하지 않았다.

**실제 Docker 서비스 제어 어댑터는 비활성 상태다.** API 정상 종료·복구 오케스트레이션은 합성 제어기로만 검증했다.
CLI의 `create`는 `CONSISTENCY_ADAPTER_UNAVAILABLE`과 non-zero로 중단하며,
Docker/DB 명령과 출력 디렉터리 생성을 시작하지 않는다.
설정이나 CLI에 "쓰기 중단 확인" boolean을 넣어 이 제한을 우회할 수 없다.
정상 생성 경로는 합성 테스트에서 주입한 모의 제어기로만 검증했다.
다음 명령은 인터페이스 예시이며 현재 운영 백업을 활성화하는 안내가 아니다.

```text
python -B ops/backup.py create --config <저장소 외부의 설정.json>
python -B ops/backup.py verify <완료된 백업 디렉터리>
python -B ops/backup.py restore-plan <완료된 백업 디렉터리>
```

### 명시적인 PostgreSQL 대상 선택

기존 인자 없는 실행 방식은 호환성을 위해 유지한다.
다른 배포 프로젝트의 DB를 대상으로 할 때는 다음 세 인자를 모두 지정한다.
`--compose-file`은 순서대로 여러 번 지정할 수 있다.

```text
python -B ops/postgres.py backup --compose-file <루트 compose.yaml> --compose-file <application.yaml> --project-name <배포 프로젝트> --env-file <외부 env> --output-dir <별도 백업 경로>
```

명시적 대상은 셸의 임의 Compose 보간 변수를 상속하지 않고 지정 env 파일을 사용한다.
OS/Docker 연결 환경만 제한적으로 유지한다. 렌더링된 프로젝트 이름, 실제 DB 컨테이너의
Compose 프로젝트·서비스 label, DB명·사용자·비밀번호, 이미지 및 데이터 bind mount를
대조한다. 불일치하면 dump 전에 실패한다. source DB는 시작·교체하지 않는다.
운영 DB 연결 검증은 아직 수행하지 않았다.
기존 `verify`의 격리 DB 복원 동작은 변경하지 않는다.

### 통합 설정

실제 설정 파일은 저장소와 백업 묶음 밖에 별도로 보관하고 접근 권한을 제한한다.
비밀번호·토큰을 복제하지 말고, Compose에서 이미 사용하는 외부 env 파일을 참조한다.
예시 경로는 운영 경로가 아니며 실제 경로를 추측해 생성하지 않는다.

```json
{
  "compose_files": ["/srv/portal/compose.yaml", "/srv/portal/infra/compose/application.yaml"],
  "project_name": "portal-production",
  "env_file": "/secure/portal/application.env",
  "documents_dir": "/srv/portal-data/documents",
  "backup_root": "/srv/portal-backups",
  "source_commit": "<40자리 소문자 Git SHA>",
  "database_estimate_bytes": 1073741824,
  "reserve_bytes": 1073741824
}
```

모든 경로는 기존 절대 경로여야 한다. `backup_root`도 사전에 승인된 독립 디렉터리로
준비해야 한다. 다른 등록 worktree, PDF 원본, DB 데이터, 설정·Compose 파일과
겹치는 백업 경로는 거부한다. Compose의 실제 API `/data/documents` bind source와
`documents_dir`가 같아야 한다. env 원문이나 확장된 Compose 모델을 출력하지 않는다.

DB 예상 크기와 여유 공간 예시는 실측값이 아니다. dump 예상 크기 + 전체 PDF 크기 +
안전 여유를 시작 전에 확인하고, dump 후 및 PDF 복사 중에도 남은 공간을 검사한다.
예상보다 큰 dump를 실행 중 강제로 용량 제한하는 기능은 아직 없다.
기존 DB 지문 계산의 SQL 메모리 적재 역시 대용량 운영 DB에서 미검증이다.

`source_commit`은 배포 소스의 선언값이다. 실제 이미지와의 연결을 검증한 것으로
간주하지 않고 `deployment_version_verified=false`를 기록한다.
도구는 Git HEAD와 수정 파일 SHA-256을 별도로 기록하므로 미커밋 구현도 구별된다.

### 일관성 계약

백업 Lock은 다른 백업 프로세스만 막으며 앱의 업로드·교체·삭제나 비동기 파일 정리를
막지 않는다. 파일 크기·inode·시각의 전후 비교와 복사 중 해시는 보조 검사일 뿐 원자적 스냅샷이 아니다.

`APIStopController`와 `ServiceControl`을 분리한다. `controller.window(config, journal=...)`은 검증된 종료 증거와 모든 관련 쓰기 경로를 통제하는 lease를
제공하고, `lease.check()`로 백업 중 유지 상태를 검증해야 한다.
확정 전에 제어 구간 종료도 성공해야 한다. 손실·예외·종료 실패 시 최종 디렉터리로
발행하지 않는다. 사용자 입력이나 동일한 파일 목록만으로 lease를 만들지 않는다.
현 단계에는 실제 Docker 명령을 수행하는 서비스 제어 어댑터나 활성화 CLI 옵션이 없다.
API 정상 종료 후 원본을 확보하고, 재기동·health 성공 후 복사본을 검사하는 기술 설계를 반영했다.
실제 중단 허가와 종료 증거 수집·검증 방식은 별도 승인 및 시연 검증이 필요하다.

PDF 저장소의 UUID PDF 파일 전체를 복사하므로 현재 파일, 보존된 과거 버전 및
미참조 UUID 파일이 포함될 수 있다. DB와 storage_key의 의미상 대응은 이번 단계에서
조회·검증하지 않았다. seed PDF는 애플리케이션 classpath이므로 업로드 파일로 간주하지 않는다.
seed 파일이 업로드 디렉터리에 섞여 있거나 예상 밖 항목이 있으면 조용히 제외하지 않고 실패한다.
복구 시에는 DB의 현재·과거 버전, 논리 삭제 후 파일 정리 상태와 seed 규칙을 함께 확인해야 한다.

### 디렉터리·Manifest·상태

```text
backup-root/
  .f19.lock
  .<backup-id>.incomplete/       # 작업 중 또는 실패 증거, 자동 삭제하지 않음
  <backup-id>/                 # 성공한 제어 구간과 검사를 거친 뒤 발행
    .owner.json
    status.json
    run-state.json             # stop 의도·소유권·서비스 복구·개별 성공 상태
    database.dump
    database-metadata.json
    documents/<uuid>.pdf
    manifest.json
    publication-pending.json    # 발행 보류 마커; 완료 시 제거
    publication.json            # Manifest 해시에 연결된 발행 receipt
```

각 실행은 UTC 시각+무작위 ID를 사용한다. DB·PDF에 동일한 ID를 연결한다.
중단 구간에는 기존 pg_dump와 목록·크기 검사만 수행하는 deferred 경로를 재사용한다.
DB dump 저장 스트림에서 캡처 SHA-256과 바이트 수를 기록하고, API 재기동·health 성공 후 이를 대조하며 schema/data 지문을 계산한다.
기존 단독 DB CLI는 기본적으로 즉시 검증하며 이전 동작을 유지한다.
DB metadata는 기존 형식을 활용하되 호스트 경로·컨테이너 상세·환경값은 내보내지 않는다.
Manifest에는 형식 버전, ID·생성 시각, 선언 소스 SHA, 도구 SHA와 파일 해시,
DB·metadata 및 PDF별 상대 경로·바이트 수·SHA-256, 제외 대상, 일관성 근거와 상태,
다른 팀 의뢰사 Q&A를 참고한 보관 설계 기준을 기록한다.

상태는 `incomplete`, `local_complete`, `consistency_verified`,
`external_verified`, `restore_verified`를 각각 boolean으로 구분한다.
마지막 두 값은 항상 false다. 합성 제어기의 완료는 운영 일관성 검증 증적이 아니다.
읽기 검사는 일관성 근거가 기록됐다는 사실만 반환하고, 현재 운영 환경의 쓰기 중단을
다시 검증하거나 실제 복구 성공을 주장하지 않는다.
`restore-plan`은 DB·PDF가 존재하지만 복구 미검증임을 표시하고 월별 범위는 미확정으로 표시한다.

검사는 누락·추가·중복 기록, 크기·해시 불일치, 잘못된 상태·정책·경로,
symlink·hard link·특수 파일을 거부한다. 파일 해시는 1MiB 블록으로 계산한다.
Manifest 검증은 안전한 파일 핸들에서 최대 16MiB의 원본 바이트를 읽고, **동일한 바이트**를 JSON 검증과 SHA-256 계산에 사용한다. 공백·개행·키 순서를 포함한 원본 해시이며 JSON 재직렬화 해시가 아니다. 읽는 도중 크기가 증가해도 제한을 넘으면 실패한다.

검증 끝에 동일한 제한·경로 보호를 적용해 내용과 파일 식별·크기·시각을 다시 확인한다. 변경·교체·삭제·접근 실패는 성공 반환을 차단하며, Publication receipt와 반환값은 처음 검증한 바이트의 해시에만 연결된다. 동일 크기·mtime 복원 변경도 최종 바이트 비교로 검사한다. 이는 확인 시점의 변경 탐지이며, 두 관측 사이의 변경 후 완전한 복원이나 마지막 확인 이후의 변경을 모두 탐지하는 원자적 스냅샷·지속적 불변성 보장은 아니다.

`verify()`와 외부 백업 `select()`는 같은 내부 검증 결과를 사용한다. 내부 결과는 검증한 원본 `bytes`·SHA-256·backup ID만 담은 불변 tuple이다. 공개 `verify()`는 기존 요약 JSON만 반환하고, `select()`는 그 원본에서 새 Manifest 객체를 만들어 동일 해시와 함께 반환한다. 검증 후 Manifest 경로를 재조회한 내용으로 교체하지 않으며, 호출자의 객체 수정이 내부 원본이나 다음 선택 결과에 공유되지 않는다.

선택 결과는 검증 시점의 Manifest 스냅샷이며 현재 경로의 불변성 증거가 아니다. 패키지 생성은 현재 파일을 안전한 핸들로 읽고 변경 검사·생성 후 재검증을 유지한다. 암호화 전 패키지 검증은 포함된 Manifest 원본 해시·Publication·DB/PDF 목록을 선택 증거와 대조하며, 혼합·변경·삭제·읽기 실패는 후속 성공을 차단한다. 원자적 스냅샷·지속적 불변성은 보장하지 않으며 실제 운영 파일 경합·암호화·외부 저장 검증은 별도로 필요하다.

SHA-256은 손상 탐지이며 진본성 서명은 아니다. Manifest와 모든 파일을 함께 악의적으로
바꾼 경우까지 인증하는 구조는 아니므로 신뢰할 수 있는 보관소와 키 관리가 별도로 필요하다.

### 실패·Lock·보호

Linux/macOS는 `flock` 배타 Lock을 사용한다. Windows는 합성 시험용 byte lock을 지원한다.
공유 파일시스템의 Lock 동작, 네이티브 macOS 및 정전 시 동작은 미검증이다.
예외 시 Lock을 해제하지만 잠금 파일을 지우지는 않는다.
새 묶음의 디렉터리는 POSIX 0700, 파일은 0600으로 만들고 Windows에서는 상속 ACL을 사용한다.

중간 디렉터리에는 소유권 마커와 초기 상태가 있다. 실패 시 원인 코드를 추가하며
기존 완료 백업이나 다른 실행의 임시 파일을 삭제하지 않는다.
강제 종료로 마커·Manifest가 없거나 일부 상태만 남은 디렉터리는 완료 백업이 아니다.
실패한 묶음의 재개·자동 재시도·자동 청소는 구현하지 않는다.
복구 계획 생성도 먼저 무결성을 확인하며 Docker/DB 명령은 실행하지 않는다.

CLI 오류는 허용된 원인 코드 또는 일반 실패 코드만 출력한다.
원시 예외, env 원문, 토큰, 비밀번호 및 절대 경로를 출력하지 않는다.

### 다른 팀 Q&A 참고 기준과 F19-3/F19-4 설계

다음은 구현 당시 이전 제안값보다 우선한 참고 설계 기준이다. **우리 팀의 직접 확정 정책이나 기능 활성화가 아니다.** 표의 구현 상태는 F19-2 당시 기록이며 이후 절의 합성 기반 추가와 실제 운영 미완료를 구분한다.

| 항목 | 다른 팀 Q&A 참고 기준 | F19-2 당시 구현 |
|---|---|---|
| 운영·일정 | 잠자기 없는 상시 Mac, 매일 02:30 KST, launchd | 등록·실행 미구현 |
| 외부 대상 | Google Drive 공유 드라이브, 스트리밍 | 접속·복사 미구현 |
| 일일 DB | 외부 14일 | 삭제·보관 자동화 미구현 |
| 일일 PDF | 매일 전체 백업, 외부 7일 | 로컬 전체 복사만 합성 검증 |
| 암호화 | 외부 복사 전에 적용, 키 별도 관리 | 도구·키 관리 방식 미확정 |
| 월별 보관 | 6개월 활성화 | 대상 범위 미확정, 수집·정리 미구현 |
| 실패 알림 | 마감 알림과 같은 메신저 채널 | 전송 미구현 |
| 규모 | 연 30만~50만 행, 주로 업로드 파일, 10GB 이내 | 운영 실측·부하 검증 없음 |

최신 main과 확인 가능한 백업 PR·로컬 브랜치에서는 launchd 예약,
Google Drive 외부 암호화 및 월별 보관 구현을 확인하지 못했다.
질의응답의 표현을 구현 완료 증거로 취급하지 않는다.
기존 main은 Discord/Slack 환경변수를 API에 전달한다.
마감 메신저 구현은 열린 PR #139에서 확인했다. 해당 PR은 둘 중 한 URL만 사용하고,
둘 다 비어 있으면 전송하지 않는 구조다. 백업 실행기가 백엔드 일일 묶음·중복 방지 로직을
복제하지 않도록 별도 실패 이벤트 전달 인터페이스를 협의한다. 02:30의 API 장애 시에도
알림이 필요한지와 전달 경로를 정한 뒤 mock으로 시험하며 지금은 메시지를 보내지 않는다.

F19-3은 launchd와 Drive만 우선한다. NAS/S3 어댑터나 Linux 스케줄러는 추가하지 않는다.
Mac의 KST 시간대와 Docker Desktop 사용 계정·로그인 상태를 확인해야 하며,
자동 로그인 확인은 다른 팀 질문에 기재된 내용으로, 우리 팀 운영 Mac의 확인 근거가 아니다. 실제 설정 담당·누락분 재실행 정책도 우리 팀에서 추가 확인한다.

Drive 경로는 추측하거나 자동 생성하지 않는다. 승인된 경로의 실제 스트리밍 마운트,
공유 드라이브 식별과 별도 소유권 마커를 확인하고, 마운트가 없으면 실패한다.
암호화는 승인된 기존 도구로 Drive 외부의 임시 영역에서 먼저 수행한다.
직접 암호 알고리즘을 만들지 않으며 키는 백업·Drive 폴더와 분리한다.
로컬 ciphertext 복사만 성공한 경우와 원격 업로드 완료는 다른 상태다.
후자는 승인된 Drive API/도구로 원격 객체 ID·크기·체크섬 또는 내려받기 해시를
확인한 별도 receipt가 있어야 한다. 승인된 증명 수단이 없으면 external_verified=false를 유지하며 Google Drive API·OAuth를 기본 요구로 추가하지 않는다.
암호문 업로드 무결성과 복호화 후 원본 해시·복원 성공도 구분한다.

외부 보관은 공통 backup-id 아래 DB·PDF별 독립 Manifest/암호문/receipt를 두는 방향으로
설계한다. 원본 로컬 Manifest를 삭제 정책에 맞춰 변조하지 않는다.
PDF 7일 보관 종료 후 DB 14일 보관본은 "DB 범위만 존재, 전체 복구 불가 또는 미확인"으로
별도 계획을 만들어야 한다. 현재 `verify`는 전체 로컬 묶음만 지원하므로 PDF를 지우면
실패하며, 이를 DB-only 성공으로 낮추어 처리하지 않는다.
월별 보관이 DB·PDF 전체인지 확정되기 전에는 "월별 전체 복구 가능"으로 표시하지 않는다.
실제 복구 시험이 없다면 DB-only든 전체든 `restore_verified=false`를 유지한다.
일일 PDF 정리가 월별·다른 ID의 파일을 건드리지 않도록 참조·보관 범위별 검증이 필요하다.

연간 PDF 10GB를 매번 전체 복사하는 보수적 시나리오에서 일일 7개는 약 70GB,
월별 전체 6개라면 최대 약 60GB 추가를 고려한다. DB와 암호화 오버헤드는 별도다.
이는 실측값이 아니다. 스트리밍도 로컬 평문 묶음, 암호문 임시 파일 및 Drive 캐시 공간이
필요할 수 있으므로 로컬 보관 정책·동시 암호화 사본 수를 정한 뒤 용량을 산정한다.
기존 백업을 삭제하여 공간 부족을 자동 해결하지 않는다.

### 남은 승인·검증

미확정: 실제 공유 드라이브 경로, 암호화 도구와 키, 로컬 보관 기간,
월별 정확한 대상, 누락분 재실행, 정상 종료 증거 확보 방식 및 실제 쓰기 중단 허용 여부. 자동 로그인·Docker 자동 시작·Drive의 실제 동작은 의뢰자 설정 후 확인한다.
후속 작업의 최신 구분은 문서 끝의 추가 협의를 따른다. F19-3B/C는 후처리·보관,
F19-4는 launchd·실패 알림이며, F19-3A 실제 제어는 백엔드 증거 확보 후 진행한다.
별도 복구 리허설에서는 빈 격리 DB/PDF에 복구하고 역할·권한·감사 로그·과거 문서·seed·NLP 재생성과 복구 시간을 검증한다. 실제 전체 복구는 미검증이다.

설정·env·Compose 파일은 백업 전후 해시로 변경을 감지한다. 이 해시는 메모리 안에서만 사용하며 Manifest에 env 해시나 원문을 기록하지 않는다.
Compose의 PDF 경로 대조는 실제 API 컨테이너의 bind mount 일치 증명이 아니다.
운영 일관성 어댑터는 실행 중인 API·비동기 작업의 신원과 실제 저장 경로도 검증해야 한다.

### 백엔드 추가 협의 반영: 정상 종료 기반 캡처와 실패 복구

기존 Lock·대상 선택·Manifest·경로·무결성 검사는 유지한다.
이 절은 이전의 일반적인 쓰기 제어 설계를 구체화한다.
02:30에 API를 잠시 중단할 수 있다는 기술 협의이며 실제 운영 중단 허가는 아니다.

실행 순서:

1. 설정·대상 확인 → Lock → 예상 공간 확인.
2. 고유 incomplete 세트와 소유권·run-state 저널 생성.
3. PostgreSQL/API 초기 상태 확인.
4. stop 의도를 저널에 fsync한 뒤 API 정상 종료 요청.
5. 동일 API·동일 실행의 stop receipt, 종료 코드·원인·OOM/강제 종료 여부,
   HTTP 요청과 실행 중인 백그라운드 작업의 종료 증거, 다른 쓰기 주체 통제를 확인.
6. PostgreSQL 가동 유지 확인 → DB dump → PDF 전체 원본 복사 → 기본 검사.
7. finally에서 이 실행이 중단한 API만 재기동 → API health 확인.
8. 확보된 DB/PDF 복사본의 전체 해시·지문·목록 검사 → Manifest → 로컬 완료 확정.

압축·암호화·Drive 전송·보관 정리는 API 재기동 이후의 후속 단계다.
PDF를 복사하는 단일 스트림에서 비교 기준 해시를 함께 계산하지만,
중단 중 전체 파일을 다시 읽어 해시 검사하지 않는다.
재기동 후 검사는 원본 PDF를 읽지 않고 확보한 복사본만 읽는다.
원본 PDF가 재기동 후 수정·삭제돼도 이미 확보한 세트는 영향을 받지 않아야 한다.

#### 서비스 제어와 종료 증거 계약

`ServiceControl`은 초기 API 상태, PostgreSQL 상태, API stop 요청·소유권 확인,
종료 결과, stopped 유지 확인, API 재기동, API health 인터페이스만 제공한다.
DB/Web/NLP 중단이나 임의 명령·서비스 이름을 받는 인터페이스는 없다.
기본 구현은 모든 서비스 제어를 거부한다. 실제 Docker adapter와 승인 옵션은 없다.
합성 시험만 fake adapter를 주입하며 설정 boolean으로 이를 활성화할 수 없다.

완료 판정에는 다음을 모두 요구한다.

- 처음에 실행 중이고 정상인 API의 정확한 컨테이너 ID.
- 같은 backup-id/API ID에 묶인 stop receipt와 이 실행의 소유권.
- exited 상태, 종료 코드 0 또는 143, 요청된 SIGTERM, OOMKilled=false, 강제 종료 아님.
- HTTP 요청·진행 중 비동기 작업의 종료 정책 확인 및 실제 drain 증거.
- 관련 DB/PDF 쓰기 주체의 범위와 중단 상태 확인.
- 증거 식별자와 백업 중 PostgreSQL 가동·API 정지 유지 확인.

종료 코드나 exited 상태만으로 통과하지 않는다. 관측값은 allowlist 형태로 저널과
Manifest에 남기고 원시 컨테이너 로그·환경변수·종료 메시지는 내보내지 않는다.
대기 중인 작업 큐가 모두 비었다는 것과 실행 중 작업이 안전하게 종료됐다는 것은 다르다.
DB에 남은 재시도·임대 상태는 복구 후 재처리 대상일 수 있다.

#### 현재 main의 종료 관련 근거와 백엔드 요청 사항

| 파일·위치 | 확인된 코드 | 판단 |
|---|---|---|
| `apps/api/build.gradle:8` | Spring Boot 4.1.2 | 라이브러리 실제 종료 동작은 시연 미검증 |
| `apps/api/src/main/resources/application.yaml` | `server.shutdown`, `spring.lifecycle.timeout-per-shutdown-phase` 명시 없음 | 설정 부재를 graceful 비활성으로 단정하지 않음. 유효 설정 확인 필요 |
| `apps/api/Dockerfile:18` | exec 형식으로 java 직접 실행, OOM 시 종료 옵션 | 신호 전달 구조는 있으나 정상 종료 증거는 아님 |
| `infra/compose/application.yaml:47~66` | stop_grace_period 30s, /api/auth/me의 401 health | 401은 HTTP 준비 검사이며 DB 트랜잭션·비동기 drain 증거가 아님 |
| `DocumentIndexConfig.java:25~30` | 별도 단일 ThreadPoolTaskScheduler, 종료 대기 설정 명시 없음 | 실행 작업의 bounded drain·리소스 종료 순서 협의 필요 |
| `DocumentIndexJob.java:26~57` | AFTER_COMMIT 이벤트·주기 작업, 종료 중 TaskRejected 처리 | DB 대기 상태 보존은 있으나 진행 작업의 안전한 종료 증거는 아님 |
| `DocumentIndexService.java:29~35,39~100` | NLP read timeout 기본 60s, 외부 호출 후 파일 삭제와 DB finish | Compose 30s 이내 완료 보장은 없음 |
| `DocumentService.java:102~124,184~200,343~360` | 트랜잭션 교체·삭제, 새 파일 rollback 정리 | 진행 요청의 commit/rollback과 실제 파일 상태 검증 필요 |
| `DocumentIndexRepository.java:17` | REQUIRES_NEW | 업무 요청과 비동기 처리가 같은 트랜잭션이라는 가정 금지 |

Spring 공식 문서는 graceful 웹 종료와 lifecycle 단계별 timeout을 설명하지만,
이것만으로 사용자 정의 scheduler가 모두 안전하게 drain됐다고 볼 수 없다.
[Spring Boot graceful shutdown](https://docs.spring.io/spring-boot/reference/web/graceful-shutdown.html),
[Executor 종료 계약](https://docs.spring.io/spring-framework/docs/current/javadoc-api/org/springframework/scheduling/concurrent/ExecutorConfigurationSupport.html).

백엔드에는 유효 graceful 설정, 신규 비동기 등록 중단, 진행 작업의 제한 시간 있는 종료 대기,
DB 리소스가 먼저 닫히지 않는 순서 및 종료 완료 증거 제공을 요청한다.
인프라는 그 예산에 맞는 stop_grace_period와 health 기준을 협의해야 한다.
현재 30s를 임의로 늘리거나 backend 코드를 변경하지 않았다.
NLP는 검토한 Compose에서 원본 PDF 디렉터리를 직접 마운트하지 않지만,
다른 API 인스턴스·운영 스크립트·직접 DB 변경 주체 부재는 운영에서 확인해야 한다.

#### 실패·프로세스 중단·운영자 복구

API 종료 요청 실패·timeout·강제 종료·증거 부족·dump/copy 실패·공간 부족·파일 변경·
KeyboardInterrupt 모두 정상 세트 등록을 막는다.
실행 전에 API가 중단돼 있으면 백업을 거부하고 임의로 기동하지 않는다.
종료 요청 응답이 유실되면 별도 receipt 조회로 이 실행의 소유권을 확인한다.
소유권을 입증할 수 없으면 무조건 start하지 않고 복구 미확인으로 남긴다.

백업 예외와 API 복구 실패는 서로 다른 코드·개별 성공 flag로 기록한다.
재기동 또는 health 실패를 숨기지 않으며 후처리·완료 확정을 진행하지 않는다.
저널 쓰기 실패가 발생해도 이미 소유한 stop의 API 복구 시도는 건너뛰지 않는다.
디스크 장애로 기록 자체를 보존할 수 없으면 마지막 영속 stop 의도를 기준으로 운영자가 확인한다.

SIGKILL·호스트 장애 등 finally가 실행되지 않는 상황은 자동으로 복구했다고 간주하지 않는다.
`run-state.json`의 초기 상태·API ID·stop 의도·소유권·마지막 phase를 보존한다.
미완료 디렉터리에 대한 `restore-plan`은 저널과 소유권을 검사한 뒤
`service_recovery_only` 계획만 출력한다. 이는 DB/PDF 무결성 통과나 데이터 복원 계획이 아니다.
데이터 복구 허용·자동 서비스 복구·restore_verified는 모두 false다.
운영자는 현재 API ID·이미지·프로젝트와 stop 소유권을 대조하고 별도 승인 후 조치한다.
원래 중단된 API를 시작하거나 다른 프로젝트를 재기동하면 안 된다.

실행 상태는 DB dump, PDF copy, API 정상 종료 증거, DB/PDF 일관성,
API 재기동, API health, 로컬 무결성, 외부 검증, 실제 복구 검증을 독립 기록한다.
`api_downtime_seconds`는 stop 요청부터 health 또는 복구 시도 종료까지의 관측 구간이다.
health 실패 시 중단이 끝났다는 의미가 아니다.
`total_seconds`는 해당 로컬 실행의 후처리까지 측정하며 API 중단 시간과 구분한다.

#### 후속 격리 시연 계획 — 이번 단계에서는 실행하지 않음

| 시나리오 | 확인할 증거 |
|---|---|
| 업로드 중 정상 종료 | HTTP 요청 완료/거부, 파일 완성 여부, DB commit/rollback |
| 문서 교체 중 정상 종료 | 현재·과거 버전 storage_key와 실제 파일, rollback 정리 |
| 비동기 PDF 삭제 중 정상 종료 | 실행 작업 drain, DB 임대·finish, 논리 삭제와 물리 파일의 관계 |
| 정상 종료 timeout | 강제 종료 식별, 해당 세트 미등록, API 복구·health |
| dump/copy 실패 | finally의 API 재기동, 업무 요청 재개, 기존 세트 보존 |
| API 재기동·health 실패 | 별도 복구 오류, 로컬 완료 미등록, 운영자 복구 계획 |
| 프로세스 강제 종료 | 마지막 stop 저널 보존, 소유권 재확인, 자동 복구 금지 |
| 전체 성공 | 같은 ID의 DB/PDF, 실제 참조 관계·감사 이력, API 및 전체 시간 실측 |

시험용 DB·PDF·계정·프로젝트만 사용하고 기존 개발 자원은 건드리지 않는다.
운영 중단 허가, scheduler 종료 계약·증거 형식, 실제 API/DB readiness와
다른 쓰기 주체 확인이 끝나기 전에는 실제 서비스 제어 adapter를 활성화하지 않는다.


## F19-2 안정화: 취소·영속화·발행·경로 계약

이번 보완도 실제 Docker/DB/운영 서비스를 실행하지 않는 합성 구현이다.
CONSISTENCY_ADAPTER_UNAVAILABLE 차단, 백엔드 코드와 Compose 설정은 유지한다.
실제 서비스 제어 어댑터는 추가하지 않았다.

### 취소와 제한된 복구

- SIGTERM/SIGINT 처리기는 취소 플래그만 설정한다. 복사·해시·제어 단계와
  제어된 자식 프로세스의 checkpoint에서 BACKUP_CANCELLED로 정상 흐름을 해제한다.
- stop 이전 취소는 서비스를 건드리지 않는다. stop 이후에는 같은 실행·API의
  receipt를 확인하고 재기동·health를 시도한다. 취소된 세트는 발행하지 않는다.
- 복구 중 추가 SIGTERM/SIGINT는 복구를 중첩하거나 중단하지 않고 플래그만 유지한다.
  원래 신호 처리기는 성공·실패 모두 복원한다.
- 복구 전체 예산은 60초다. receipt 재조회·재기동·health에 남은 timeout을 전달한다.
  POSIX main thread에서는 SIGALRM으로 차단된 호출도 제한한다. 기존 alarm timer가
  있으면 stop 전에 거부한다. Windows는 같은 강제 시간 제한을 구현하지 않았으므로
  합성 어댑터의 timeout 계약만 시험하며 운영 활성화 근거가 되지 않는다.
- 제어된 POSIX 자식은 새 process group으로 실행하고 취소·timeout 시 해당 group만
  종료·대기한다. 합성 Python 자식/후손의 쓰기 중단을 시험한다. Windows의 제어된
  자식 실행은 process-tree 종료 계약 부재로 차단한다. 기존 비제어 PostgreSQL CLI는 유지한다.
- Docker exec 클라이언트 종료는 서버 안 pg_dump 종료 증명이 아니다. 향후 실제 어댑터는
  서버 작업 취소·종료 확인과 자식 정리 실패를 검증해야 한다. timeout을 무시하거나
  모든 예외를 삼키는 어댑터는 승인하면 안 된다.
- SIGKILL·호스트 장애·강제 전원 종료에는 finally를 보장하지 않는다.
  영속 저널·수동 복구 계획으로 대응하며 자동 복구 성공을 주장하지 않는다.

### stop 이전 영속화와 저널 갱신

소유권 마커·초기 상태·발행 pending 마커·run-state를 생성하고 stop 의도를 기록한다.
파일 fsync → stage → backup_root와 부모 디렉터리 동기화를 완료해야 stop을 요청한다.
중간 실패 시 stop은 호출하지 않는다. Windows sync_dir는 디렉터리 fsync를 제공하지
않으므로 합성 순서 검사 범위다. POSIX 동기화 오류는 실패한다.
macOS 실제 전원 장애와 파일시스템·장비 캐시 내구성은 실기기 미검증이다.

저널은 갱신마다 무작위 고유 .next 파일을 배타 생성하고 fsync 후 원자적으로 교체한다.
실패 정리는 이번 갱신이 만든 inode가 일치할 때만 수행한다. 다른 실행의 파일은
건드리지 않으며 정리 오류로 최초 오류를 가리지 않는다. 공간 회복 후 고유 이름으로
후속 갱신할 수 있다. 저널 실패가 이미 소유한 API 복구 시도를 막아서는 안 된다.

### 최종 발행과 불확실 상태

디렉터리 이름이나 local_complete=true만으로 발행 성공을 판정하지 않는다.
모든 세트는 publication-pending.json을 유지하며 캡처·검증·rename을 진행한다.
rename 직후 실행기와 저널의 현재 경로를 최종 경로로 변경한다. 데이터·Manifest와
부모를 동기화하고 Manifest 해시에 연결된 publication.json을 기록·동기화한다.
최종 취소 검사 후 pending 제거가 발행 commit point다.
마커 제거 뒤 추가 fsync를 성공 조건으로 요구하는 순환 구조는 두지 않는다.

이전 데이터와 receipt는 동기화되어야 한다. 마지막 마커 삭제가 장애 후 되돌아오면
불확실 상태로 보수적으로 거부한다. 전원 장애 내구성을 실측한 것은 아니다.
rename/receipt/동기화 실패는 pending을 유지하며 실패 기록이 실패해도 최초 오류를 보존한다.
verify와 restore-plan은 pending 잔존·receipt 누락·Manifest 연결 불일치를 거부한다.
기존 정상 세트나 다른 실행의 세트를 수정·정리하지 않는다. 불확실 세트는 외부 전송
대상으로 선정하면 안 된다. receipt는 진본성 서명이나 실제 복구 성공 증명이 아니다.

### 경로·권한과 남는 경합 위험

DB source도 실제 mount 대조와 같은 resolve 기준을 쓰되 symlink/reparse 별칭을 거부한다.
확인 불가능한 경로는 실패하며 출력과 동일·부모·자식 관계를 모두 거부한다.
PDF·등록 worktree 중첩 방어를 유지한다.

POSIX backup_root는 실행 UID 소유이고 group/other 쓰기가 없어야 한다. 부모도 신뢰하는
소유권·권한이어야 하며 root 소유 sticky 임시 부모만 별도로 허용한다.
Lock의 열린 FD와 경로 inode·link 수를 대조하고 checkpoint에서 교체를 감지한다.
POSIX 파일 접근은 부모 디렉터리 FD와 O_NOFOLLOW를 사용하고 경로 identity도 전후 검사한다.
권한을 임의로 바꾸지 않고 안전하지 않은 기존 경로를 거부한다.

이 방어는 같은 UID의 악의적 변경이나 privileged 작업까지 격리하는 sandbox가 아니다.
Windows는 상속 ACL을 사용하며 실제 사용자별 ACL 검증은 미구현이다.
WSL Linux 검증을 Windows/DrvFS·macOS 보장으로 확대하지 않는다.
실제 어댑터 연결 전 private 로컬 경로·ACL·마운트·Lock 동작을 확인하고,
동일 API에 대한 다른 백업·운영자 제어와 쓰기 주체를 지속 통제해야 한다.

### DB 캡처 기준과 메모리 후속 검증

실제 deferred 경로는 capture_sha256·capture_bytes를 출력 저장 시 계산하고 최종화 시
비교한다. 기준 누락 또는 같은 크기의 다른 해시도 실패한다. 중단 중 dump를 다시 전체
읽지는 않는다. mock 최종화 테스트와 실제 함수에 합성 dump를 넣는 테스트를 구분한다.
최종 Manifest에는 호스트 경로·환경 원문·비밀값을 포함한 확장 metadata를 내보내지 않는다.

SQL stdout 전체 적재와 splitlines 지문 계산은 기존 위험이며 신규 회귀가 아니다.
대규모 리팩터링은 하지 않았다. 후속 격리 환경에서 DB 크기별 peak RSS, API 재기동 후
메모리 경쟁, Mac 8GB swap/OOM을 측정하고 필요하면 스트리밍 지문으로 전환한다.
API 중단 시간과 전체 후처리 시간을 별도 측정한다.

### 추가 질의응답에 따른 담당 범위

Docker 내부 스케줄러도 허용된다는 답변은 참고사항이다.
현재 구현의 참고 설계 기준인 매일 02:30 KST·macOS launchd를 03:00 또는 Docker 스케줄러로 변경하지 않는다. 우리 팀의 운영 채택은 별도 확인 사항이다.
다른 팀의 구현이 우리 저장소에도 있다고 가정하지 않는다.

다른 팀 Q&A에서는 의뢰자가 사이트 완성 확인 후 Drive 계정·공유 드라이브 권한·실제 스트리밍 경로,
Mac 자동 로그인 관리·Docker Desktop 자동 시작·재부팅 확인을 진행한다고 답했다. 우리 팀 역할 분담은 별도 확인한다.
자동 로그인은 질문에 설정 확인으로 기재됐지만 우리 팀이 실기기를 검증한 것은 아니다.
팀은 설정값·실행 절차·검증 방법을 제공하고 실제 완료 여부는 미검증으로 남긴다.
F19-3은 설정 가능한 외부 경로, 마운트·접근 검증, 마운트 해제 시 로컬 오복사 방지,
암호문 복사·무결성·보관·실패 기록을 대상으로 한다. API/OAuth를 불필요하게 추가하지 않는다.
스트리밍 복사만으로 원격 업로드 완료를 주장하지 않는다. 증명할 수 없다면
external_verified=false이며 해당 백업을 자동 삭제하지 않는다.

로컬 보관 기간은 미확정이다. 로컬 묶음·압축·암호화 임시 파일과 스트리밍 캐시 공간을
함께 산정한다. 외부 실패 시 정상 로컬 백업을 보호하며 기존 백업을 임의 삭제하지 않는다.
이번 안정화에는 Drive·암호화·launchd·알림·보관 정책 구현을 추가하지 않았다.


## 백엔드 정상 종료 추가 협의와 후속 순서

백엔드 담당자는 문서 색인과 PDF 삭제가 같은 전용 scheduler에서 실행되며,
현재 명시적인 종료 대기 설정은 없다고 확인했다. 이는 협의에서 확인한 현황이다.
아래 보완은 담당자의 구현 예정 사항이며, 병합된 코드나 시연 완료 증거로 기록하지 않는다.

| 담당 | 책임 및 현재 상태 |
|---|---|
| 백엔드 | Spring graceful 정책, scheduler 종료 대기, 종료 중 신규 작업 시작 차단, 진행 작업의 파일 처리와 DB 기록 완료 대기, 재기동 후 대기 작업 복구, 문서 요청·비동기 삭제 중 정상 종료 시연을 보완할 예정 |
| 인프라 | 백엔드 증거 확인 후 Compose 종료 제한·백업 종료 대기·API 복구와 health 예산 조정, API 종료 증거와 서비스 제어, DB/PDF 백업 및 강제 종료 세트 거부, 후속 압축·암호화·외부 복사·보관·자동화 |
| 의뢰자 | 실제 Google Drive 연결·권한·스트리밍 경로와 운영 Mac 설정·재부팅 확인 |

현재 Compose stop_grace_period 30초를 임의로 늘리지 않는다.
실행기의 복구 작업 예산 60초는 API 정상 종료 대기 시간의 확정값이 아니다.
실제 서비스 제어 어댑터는 구현하지 않았고 CONSISTENCY_ADAPTER_UNAVAILABLE을 유지한다.
실제 운영 API 일시 중단 승인은 기술 협의와 별개로 필요하다.

F19-3A 구현 전에 다음 증거를 확보한다.

- 백엔드 변경 PR과 정확한 소스 SHA, 실제 배포 구성의 유효 종료 설정
- 신규 작업 시작 차단과 진행 작업 대기 방식
- 파일 처리와 DB 상태 기록이 끝났다는 인프라 관측 방법
- 종료 제한 시간과 최악의 종료 시간, 강제 종료 판별
- 재기동 후 대기 작업 복구 및 문서 요청·비동기 삭제 시연 결과

종료 코드 0 또는 143만으로 HTTP·비동기 drain 완료를 판정하지 않는다.
증거가 없거나 강제 종료가 발생하면 해당 실행을 정상 백업으로 등록하지 않는다.
Spring lifecycle, Compose stop_grace_period, 백업 실행기의 종료 대기,
API 재기동·health 예산은 시연 결과를 바탕으로 함께 검토한다.

최신 후속 작업 순서는 아래를 따른다. 이전 절의 단계 번호보다 이 구분을 우선한다.

1. F19-2 안정화 검토 후 별도 Commit 승인 대기.
2. 백엔드 보완 중 F19-3B(압축·암호화·외부 경로 복사),
   F19-3C(DB/PDF 독립 보관·월별 보관), F19-4(launchd·실패 알림)를 준비한다.
   각각 합성 백업 세트·mock 외부 저장소로 독립 검증할 수 있어야 한다.
3. 백엔드 변경과 시연 증거 확보 후 F19-3A 서비스 제어 어댑터를 구현한다.
4. 실제 운영 제어·스케줄러 등록·외부 연결은 별도 승인 후 진행한다.
   실제 데이터 복구 리허설도 아직 미검증이며 별도 후속 작업이다.

이번 추가 협의 반영은 문서 갱신뿐이다. 후속 기능, 백엔드 코드, Compose 설정,
실제 서비스 제어와 외부 전송을 추가하지 않는다.
02:30 KST·launchd, PostgreSQL 가동 유지, API 복구 이후 후처리,
Drive 스트리밍·DB 14일·PDF 7일·월별 6개월·동일 메신저 채널의 참고 설계 기준도 유지한다.


## F19-3B: 독립 패키지·암호화·외부 복사 계약

이 절은 F19-2 로컬 Commit 이후의 구현 범위다. 앞 절의 조사·협의 이력은
보존한다. 실제 API 제어, Google Drive 연결, 원격 업로드, 운영 암호화 및 복구는
수행하지 않았다. F19-2 create의 CONSISTENCY_ADAPTER_UNAVAILABLE 차단도 유지한다.

### 입력과 재사용

`ops/backup_external.py`는 기존 `backup.verify`를 그대로 호출한다.
정상 manifest, publication receipt, 파일 목록·크기·SHA-256, 일관성,
API 재기동·health 및 발행 완료 검사가 모두 통과한 로컬 세트만 받는다.
incomplete/pending, 변조·누락·링크 파일은 거부한다.
원본 세트를 수정하거나 외부 상태를 원본 manifest에 덮어쓰지 않는다.
Lock, RootGuard, Cancellation, 스트리밍 해시, 배타 파일 생성과
제어된 자식 프로세스 timeout은 기존 F19-2 도구를 재사용한다.

### 패키지 및 압축

동일 backup_id에 DB와 PDF를 독립 패키지로 만든다.

| 패키지 | 암호화 안쪽 내용 |
|---|---|
| DB | database.dump, database-metadata.json |
| PDF | documents/의 검증된 현재·과거 버전 PDF 복사본 |
| 공통 | package-manifest.json, 원본 source-manifest.json 및 source-publication.json |

패키지 manifest는 원본 manifest와 publication의 digest, 종류, 파일별
상대 경로·크기·SHA-256을 연결한다. 원본 메타데이터도 암호화한다.
외부 평문 receipt에는 최소 ID·digest·크기·상태만 남긴다.
절대 경로, 문서 내용, DB 이름, 계정·토큰·키 원문을 기록하지 않는다.

표준 라이브러리 tar 스트림을 사용한다. 기본 compression=none은 custom dump와
PDF의 중복 압축 비용을 피한다. 선택값 gzip은 level=1, mtime=0이다.
압축률을 보장하지 않는다. 모든 PDF나 전체 tar를 메모리에 올리지 않는다.
현재 구현은 검증 가능한 평문 tar를 private scratch에 잠시 만든 뒤 암호화한다.
파이프만 사용하는 구현보다 디스크·읽기 비용이 크지만 암호화 전 구조 검사를 할 수 있다.
plain tar는 성공·예외·취소 시 해당 실행이 생성한 inode만 제거한다.
삭제는 보안 삭제를 뜻하지 않으며 SSD·스왑·스냅샷 흔적 제거를 보장하지 않는다.
SIGKILL·호스트 장애에서는 finally가 실행되지 않으므로 private 잔여물을 수동 점검한다.

### 암호화 후보와 키

운영 도구는 아직 확정하지 않았다. 후보 age CLI의 native 공개키 파일 기반
비대화형 암호화·인증된 복호화 인터페이스를 구현했다. 자체 암호 알고리즘은 없다.
공식 v1.3.2 release에 darwin-arm64 및 linux-amd64 배포 파일이 존재한다.
이는 Mac 실기기 검증을 의미하지 않는다.

- [공식 release와 배포 파일](https://github.com/FiloSottile/age/releases/tag/v1.3.2)
- [공식 명령 계약](https://github.com/FiloSottile/age/blob/v1.3.2/doc/age.1)
- [age 형식](https://age-encryption.org/v1)
- [LICENSE](https://github.com/FiloSottile/age/blob/v1.3.2/LICENSE)

암호화는 --encrypt --recipients-file, 복호화는 --decrypt --identity를 사용한다.
입력 stdin과 이미 배타 생성한 stdout 파일을 연결한다. 기존 파일을 덮어쓰는
age --output 옵션은 사용하지 않는다. shell을 호출하지 않고 인자 배열을 사용한다.
CLI 원문 stderr를 보고서에 넣지 않는다. 자식 환경도 OS 실행 필수 항목만 전달한다.
배포 승인을 받은 바이너리의 SHA-256을 age_sha256에 지정해야 한다.
archive 다운로드 checksum과 추출한 바이너리 checksum은 서로 다르다.
실제 설치 전 공식 배포 증명·출처·바이너리 버전과 digest를 별도로 확인한다.

운영 백업에는 공개키 참조 파일만 배치하는 구성을 권장한다.
복호화 개인키는 Git, 백업·Drive 경로, manifest·receipt·로그에서 분리한다.
복호화 시 --identity-file로 파일 위치만 넘긴다. 비밀번호·개인키 원문을 인자로
입력하지 않는다. 구현은 native 키만 받으며 passphrase·SSH·plugin은 지원하지 않는다.
개인키 분실 시 복구할 수 없으므로 운영 담당자의 별도 오프라인 보관·복구 훈련이 필요하다.
POSIX 개인키 파일은 group/other 권한을 거부한다.
Windows ACL과 process-tree 제어는 운영 지원 검증이 없으므로 실제 제어 프로세스 실행은
기존 도구의 POSIX 요구사항에 의해 차단된다.

이번 환경에서는 age가 설치되어 있지 않아 실행·다운로드·키 생성하지 않았다.
합성 테스트의 mock 출력은 암호문이 아니며 synthetic 저장소에서만 허용한다.
실제 age 인증·잘못된 개인키·변조 암호문 거부는 별도 실행 검증이 필요하다.

age 프로젝트는 BSD-3-Clause 조건이며 바이너리 재배포 시 저작권·조건·면책 고지가 필요하다.
새 Python 패키지는 추가하지 않았다. 실제 채택할 age/Go 바이너리의 포함 의존성,
플랫폼 패키지·최종 배포물 LICENSE/NOTICE는 N12 후속 범위로 남긴다.
라이선스 감사가 완료됐다고 표시하지 않는다.

### 설정 및 CLI

설정은 Git 밖의 접근 제한 JSON 파일로 전달한다. 아래는 값의 형식 설명이며
실행 가능한 운영 설정이 아니다. 실제 경로·용량·공개키·도구 digest를 승인 후 결정한다.

| 필수 키 | 의미 |
|---|---|
| scratch_root | 기존에 준비된 private 작업 루트 절대 경로 |
| external_root | 의뢰자가 연결한 공유 드라이브의 전용 백업 경로 |
| store_id | 승인된 저장소 식별자, 64자리 소문자 hex |
| documents_dir, database_dir | 실제 운영 원본 경로를 명시하여 출력과 중첩 거부 |
| recipients_file | native age 공개키 파일 참조 |
| age_binary, age_sha256 | 승인된 바이너리 절대 경로와 실제 바이너리 SHA-256 |
| compression | none 또는 gzip |
| reserve_bytes | 로컬 디스크 안전 여유, 양의 정수 |
| stream_cache_reserve_bytes | 외부 경로·스트리밍 캐시 안전 여유, 양의 정수 |
| max_package_bytes, max_files | 패키지 크기·파일 개수 상한 |
| timeout_seconds | 설정 초기화 이후 checkpoint 기반 처리 예산, 1~3600초 |

미등록 키는 거부하며 설정 boolean으로 remote/external_verified를 승격할 수 없다.
scratch/external 루트, 원본 DB·PDF, 로컬 백업 루트, 키·설정·도구 및 모든 등록 worktree의
중첩을 거부한다. symlink/reparse point·hardlink·특수 파일을 거부한다.
소유자만 쓰는 전용 디렉터리를 준비하며 동일 UID의 악성 동시 쓰기까지 격리하지는 않는다.

```text
python -B ops/backup_external.py externalize <published-bundle> --config <external-config.json>
python -B ops/backup_external.py verify-external <receipt.json> --config <external-config.json>
python -B ops/backup_external.py external-restore-plan <db-receipt.json> <pdf-receipt.json> --config <external-config.json>
python -B ops/backup_external.py decrypt-verify <receipt.json> --config <external-config.json> --identity-file <offline-identity-file>
```

위 명령들은 계약을 보여준다. 현재 CLI와 공개 실행 함수는 operational 저장소를 STORAGE_ADAPTER_UNAVAILABLE로
차단한다. 공개 처리 함수는 synthetic 저장소와 mock 계약만 허용하며 실제 Age를
자동 선택하지 않는다. 주입 객체의 mode는 테스트 분류 필터이며 암호화 증거가 아니다.
receipt는 mode=synthetic, crypto=mock으로 기록하고, 처리·복호화 반환값의
cryptographic_verification은 false로 유지한다. 클래스명·isinstance·변경 가능한 속성이 실제 암호화를 증명한다고 주장하지 않는다.
실제 Age 명령 구현은 보존하지만 운영 활성화는 별도 검토·승인 이후다.

### 저장소 신뢰 경계와 발행

.f19-store.json은 format=f19-store-v1과 store_id를 가진 전용 마커다.
마커·경로 존재만으로 실제 Drive 연결을 인정하지 않는다.
StorageAdapter.observe 계약은 연결된 store_id, session digest, connected=true를
독립적으로 확인해야 한다. session·마커·루트 identity가 바뀌면 중단한다.
운영 어댑터는 File Provider 연결 해제, 일반 로컬 폴더 fallback, 계정·공유 드라이브
교체를 판별하고 관측 시간도 제한해야 한다. 현재 이를 증명하는 어댑터는 미구현이다.
실제 Google Drive 경로를 추측하지 않으며 API/OAuth도 추가하지 않는다.

scratch와 외부 전용 루트에 Lock을 잡고, 실행별 .external-<run>.incomplete와
소유권 마커·result.json을 만든다. 이 디렉터리는 로컬 백업 세트가 아닌 진단 기록이다.
암호화가 완료된 파일만 외부의 고유 .part로 스트리밍 복사하고 read-back hash를 비교한다.
최종 <backup-id>-db.age / <backup-id>-pdf.age도 배타 생성하며 동시 발행 파일을 덮어쓰지 않는다.
덮어쓰기 가능한 rename 대신 배타적인 두 번째 복사를 사용하므로 추가 I/O·임시 공간이 든다.
pending 마커를 유지한 채 최종 파일 검사와 receipt fsync를 완료한 뒤 pending을 제거한다.
Drive의 rename·fsync를 원격 원자 발행이나 원격 업로드 증거로 간주하지 않는다.
pending이 남으면 검증에서 거부한다. 실패·응답 유실 후 자동 재시도하지 않는다.

실패 시 원본 로컬 세트와 이전 정상 외부 파일을 보존한다.
이번 실행의 .part/pending/불확실한 발행 파일을 무조건 지우지 않는다.
운영자가 연결·실행 ID·소유권·receipt·파일 digest를 확인한 후 별도 절차로 정리해야 한다.
해시와 receipt는 우발적 변조 검사이며 공격자가 둘 다 바꿀 수 있는 환경에서 진본성 서명이 아니다.
원본 seal의 별도 신뢰 보관과 접근 권한 관리가 필요하다.

### 상태·receipt·복구 계획

DB/PDF별로 local_complete, package_created, encryption_complete,
external_copy_complete, external_copy_verified를 독립 기록한다.
현재 encryption_complete는 crypto=mock인 synthetic 처리 단계의 완료일 뿐이다.
실제 인증 암호문 생성·검증 성공을 뜻하지 않으며 cryptographic_verification은 false다.
DB 성공·PDF 실패 시 전체 성공을 반환하지 않으며 result.json에 두 결과와 안전한 오류 코드를 남긴다.

remote_upload_confirmed, remote_integrity_verified, external_verified, restore_verified는
모두 false로 유지한다. 로컬 스트리밍 경로에서 같은 파일을 읽어 SHA-256이 맞아도
Google 서버 업로드 완료가 아니다. 현재 원격 확인 어댑터나 실제 복구는 구현하지 않았다.
외부 receipt의 format=f19-external-v1, backup_id, run_id, kind,
source_manifest_sha256, ciphertext(filename/size/sha256), mode, crypto, status를 검증한다.

external-restore-plan은 파일 무결성 검사 후 읽기 전용 계획만 반환한다.
PDF가 보관 만료된 DB-only receipt도 독립 검증하지만 전체 복구 가능으로 표시하지 않는다.
DB·PDF receipt의 backup_id와 원본 seal은 같아야 하며 중복 패키지는 거부한다.
현재 decrypt-verify는 synthetic mock 복호화 계약 이후 private 임시 tar를 검사한다.
실제 age가 완전히 성공한 뒤 검증하는 운영 연결은 아직 활성화하지 않았다.
파일을 추출하거나 DB/PDF 운영 경로에 복원하지 않는다.
절대·이탈·중복 경로, 링크·특수 파일, 크기·개수 초과 및 원본 seal 불일치는 거부한다.
합성 검증은 cryptographic_verification=false다. 실제 age 실행 성공도 서비스 복구 성공과 다르다.

### 디스크·취소 및 후속 검증

사전 공간 추정은 payload + 32MiB + 파일별 tar 여유를 사용하며 scratch에 이 값의
2배와 reserve_bytes, 외부 경로에 추정값과 stream_cache_reserve_bytes를 요구한다.
이 값은 보수적 시작 추정이며 최악의 플랫폼 캐시 크기를 보장하지 않는다.
블록 쓰기마다 공간과 시간·취소를 검사한다. 외부 최종 발행의 두 복사본,
기존 로컬 세트, 암호화 파일·Drive 캐시가 동시에 남을 수 있다.
압축률을 가정해 시작하지 않으며 정상 백업을 지워 공간을 확보하지 않는다.
암호화 파일과 진단 기록의 자동 삭제·보관 만료 처리는 없다.

SIGINT/SIGTERM은 기존 checkpoint에서 예외로 전파되어 소유 평문 정리를 시도한다.
정리 실패는 소유권을 무시한 삭제로 우회하지 않는다. SIGKILL·호스트 장애·외부 연결 상실 후
잔여 평문 여부는 별도 확인해야 한다. 자동 API 제어·재시도는 하지 않는다.

F19-3C 전에는 DB 14일/PDF 7일/월별 6개월 정책에 맞는 독립 package receipt를 사용하고,
월별 대상과 로컬 보관 기간을 확정한다. 원격 검증이 없는 정상 로컬 백업은 자동 삭제하지 않는다.
F19-4의 02:30 KST launchd·동일 메신저 실패 알림도 아직 등록·전송하지 않는다.

별도 승인된 격리 환경에서 실제 age round-trip·wrong-key·변조 거부,
Mac ARM64·Windows ACL·File Provider 연결 해제와 재부팅,
원격 업로드 확인 방법, 원본 seal 신뢰 보관, 10GB PDF의 시간·디스크·캐시 사용량,
빈 환경 DB/PDF 복구 및 참조 일치 검증을 수행해야 한다.
운영 도구·키 관리·경로와 실제 API 중단 허가는 여전히 별도 승인 사항이다.


### 최초 F19-3B 구현의 검증 증적(최종 리뷰 수정 전)

| 검사 | Windows | WSL Ubuntu |
|---|---|---|
| F19-3B 신규 합성 테스트 60건 | 59 통과·1 skip | 60 통과 |
| Docker 미호출 인프라 회귀 551건 | 535 통과·16 skip | 550 통과·1 skip |

신규 테스트 명령은 `python -B -m unittest discover -s tests/infra -p test_backup_external.py -q`다.
전체 회귀는 Docker 호출 가능 테스트 12건을 제외하고, 실행 파일 audit hook으로
Docker·Gradle·Java·PostgreSQL 명령을 차단한 임시 검사기에서 실행했다.
Windows skip은 POSIX 권한·프로세스·파일 잠금 등 플랫폼 조건 때문이다.
전체 실행 중 90초 진단 스택이 출력됐으나 테스트는 각각 정상 종료했고 실패·오류는 0건이었다.
실제 age 실행, Google Drive, macOS 및 운영 DB/PDF 복구는 이 결과에 포함되지 않는다.


### 최종 리뷰 수정: 실행 차단·파서 제한·정리 진단

현재 공개 externalize/decrypt_verify는 operational mode와 age 태그를 거부한다.
verify_external/external_restore_plan도 synthetic 저장소만 허용한다.
태그를 변경하더라도 실제 암호화 검증으로 승격되지 않는다.
이는 Python 호출자의 임의 코드 실행을 격리하는 sandbox는 아니다.

USTAR 생성 형식은 유지한다. TarInfo의 표준 헤더·checksum 검증을 재사용하고,
파서가 payload를 처리하기 전에 정규 파일 형식과 선언 크기·개수·metadata 상한을 검사한다.
PAX, GNU longname/longlink, sparse 등 확장은 선처리 전에 거부한다.
압축 입력 및 해제 출력에 별도 누적 바이트 제한을 적용하며 각 읽기는 최대 10KiB다.
한도를 넘는지 확인하는 look-ahead는 최대 1바이트다.
해제 한도는 max_package_bytes + 1024*max_files + 10240으로 tar 헤더·padding을 포함한다.
16MiB JSON metadata 제한도 payload 읽기 전에 적용한다.
tar 끝 이후 데이터도 제한 아래에서 읽어 gzip EOF·CRC와 전체 해제량을 확인한다.
실제 압축 폭탄은 실행하지 않았다. Python tarfile의 내부 hook 호환성은
검증한 Windows·WSL 버전 범위이며 운영 Mac Python 버전은 별도 확인해야 한다.

평문 정리 실패 시 cleanup.json과 외부 실행 result.json의 cleanup 항목에
primary_error, cleanup_error, plaintext_remaining_possible을 기록한다.
최초 오류를 유지하며, 복호화 경로도 같은 정리 진단을 사용한다.
저널 쓰기가 실패해도 안전한 stderr JSON과 예외의 f19_cleanup 속성으로 위험을 전달한다.
stderr마저 사용할 수 없는 경우에는 가능한 오류 전달만 보장한다.
정리 실패를 성공으로 반환하거나 소유권 검사를 무시해 삭제하지 않는다.
진단에는 평문·키·원문 subprocess 오류·절대 경로를 포함하지 않는다.

copy_cipher는 배타 생성한 열린 handle에서 identity를 확보해 반환한다.
.part를 최종 경로로 복사할 때도 최초 identity를 검증하고, 삭제까지 같은 값을 쓴다.
교체가 감지되면 후속 발행을 중단하며 교체된 파일을 보존한다.
삭제 직전 비교와 unlink 자체는 모든 플랫폼에서 원자적인 inode 조건부 삭제가 아니다.
동일 UID의 악성 동시 경로 변경이나 Windows reparse 경합에 대한 완전 격리는
여전히 보장하지 않으므로 private 경로·배타 Lock·운영 어댑터 검증이 필요하다.

verify_external과 external_restore_plan에는 공통 Cancellation/checkpoint 실행 context를 적용했다.
복구 계획의 여러 receipt에 하나의 deadline을 적용하며 해시 읽기에도 취소·시간 검사를 수행한다.
이 예산은 설정 초기화 이후의 협력형 검사다. 단일 OS I/O나 파일시스템 호출이
차단된 상태를 강제로 끊는 hard timeout은 아니다.
기존 운영 정책·서비스 제어 차단·원격 및 실제 복구 미검증 상태는 유지한다.


### 최종 리뷰 수정 후 합성 검증 증적

| 검사 | Windows Python 3.13 | WSL Ubuntu Python 3.14 |
|---|---|---|
| F19-3B 합성 테스트 90건 | 89 통과·1 skip | 90 통과(아래 전체 회귀에 포함) |
| Docker 미호출 인프라 회귀 582건 | 566 통과·16 skip | 581 통과·1 skip |
| 실패·오류 | 각각 0건 | 각각 0건 |

위 결과는 마지막 코드·테스트 수정 이후 재실행한 결과다. F19-2 122건과
PostgreSQL fingerprint 4건도 전체 회귀에 포함된다. F19-2는 Windows 114 통과·8 skip,
WSL 121 통과·1 skip이며 fingerprint 4건은 양쪽 모두 통과했다.
새로운 합성 테스트 30건은 운영 모드·암호화 태그 위조 차단, tar 선처리 이전 거부와
실제 읽기량 제한, 평문 정리 이중 실패, 생성 identity 교체, 읽기 전용 시간 예산,
부분 블록 복사 이후 디스크·연결·session·취소·timeout 실패를 검증한다.

실제 Docker CLI 호출 경로 11건만 개별 제외했다. 대상은
test_nlp_compose_config 7건, test_nlp_stub_compose 2건, test_n07_proxy 2건이다.
클래스 전체를 제외하지 않았으며 기존 Bash 전용 구문 검사는 양쪽에서 실행·통과했다.
검사 실행 중 audit hook으로 Docker·Gradle·Java·PostgreSQL·age 명령 실행을 차단했다.

Windows skip 16건은 F19-2 POSIX 종료·권한·잠금 경로 8건, F19-3B 열린 잠금 파일
교체 경로 1건, 문서 저장소 POSIX 경로 5건, Linux CI 경로 2건이다.
WSL skip 1건은 Windows 전용 프로세스 실행 차단 계약이다.
skip 및 Docker 제외 항목을 통과로 계산하지 않았다.

Python 구문, strict UTF-8, 파일별 공백·줄바꿈, 민감정보·개인 절대 경로 검사와
git diff --check를 수행했다. 신규 미추적 Python 파일은 일반 git diff에 표시되지
않으므로 파일 자체도 검사했다. 실제 age·Google Drive·macOS·운영 DB/PDF 복구는
실행하지 않았으며 이 합성 결과로 실제 암호화·원격 전송·복구 성공을 주장하지 않는다.


## F19-3C: 보관 정책 및 비실행 삭제 계획 기반

### 구현 범위와 실행 차단

[보관 정책 모듈](../../ops/backup_retention.py)과
[합성 테스트](../../tests/infra/test_backup_retention.py)를 추가했다.
운영 목록 조회 어댑터와 삭제 실행기는 없으며 실제 백업·Drive·키·서비스에 접근하지 않는다.
기존 F19-2·3B 파일은 변경하지 않는다. CONSISTENCY_ADAPTER_UNAVAILABLE 및
synthetic/mock 전용 외부 저장 차단은 그대로다.

모든 계획과 상세 항목의 executable은 false이고 deletion_performed도 false다.
scope=synthetic_only, operational_blockers는 운영 어댑터 부재·합성 증거 불신·삭제기 부재를 명시한다.
remote_upload_confirmed, remote_integrity_verified, external_verified, restore_verified,
cryptographic_verification은 항상 false다. 모의 검증 조건을 실제 검증 완료로 승격하지 않는다.
exit 0의 simulated_plan도 운영 삭제 승인이나 복구 성공을 뜻하지 않는다.

### 참고 설계 기준과 추가 제안

아래 구현 상태는 F19-3C 당시 기록이다. 이후 F19-4에서 비활성 스케줄 기반만 추가됐으며 실제 등록·발송은 여전히 미완료다.

| 구분 | 정책 | 근거 및 현재 적용 |
| --- | --- | --- |
| 다른 팀 Q&A 참고 | 외부 DB 전체 일일 14일, PDF 전체 일일 7일 | 코드에서 기간을 고정 검증 |
| 다른 팀 Q&A 참고 | 매월 첫 백업 보관 옵션 활성화, 6개월 | 마지막 백업으로 변경하지 않음 |
| 다른 팀 Q&A 참고 | 매일 02:30 KST, launchd, 잠자기 없이 상시 가동 | 스케줄러는 미구현·미등록 |
| 다른 팀 Q&A 참고 | Google Drive 공유 드라이브 스트리밍, 외부 암호화 | 실제 연결·키·원격 검증은 후속 |
| 다른 팀 Q&A 참고 | 실패 알림은 09:00 마감 알림과 동일 채널 | 실제 발송 계약은 미구현 |
| 추가 권장 | 로컬 DB·PDF 각각 7일 | local_days=7을 명시해야 하며 null이면 로컬 후보 차단 |
| 추가 권장 | 최소 2개 완전한 DB·PDF 세트 및 마지막 개별 구성 보호 | min_complete_sets를 2 이상으로 명시 |
| 추가 권장 | 첫날 실패 시 그달 첫 적격 세트로 대체 | first_day_fallback 명시 필요 |
| 추가 권장 | 월간은 DB·PDF 전체, 현재 월 포함 최근 6개월 | monthly_full_set·monthly_window 명시 필요 |

팀 승인과 운영 용량 검증 전 추가 권장안을 운영 기본값으로 확정하지 않는다.
최신 질의 기준 재부팅 후 자동 로그인·launchd 계정/실행 방식은 미확정이다.
상시 가동만으로 로그인·예약 실행을 보장하지 않는다.
월간 전체 범위, 로컬 보관 기간, 완료 시각 증거 및 선정 상태 보관 방식도 운영 합의가 필요하다.

### 정책 입력 계약

format=f19-retention-policy-v1이며 모든 필드를 명시한다.
고정 필드는 external_db_days=14, external_pdf_days=7, monthly_months=6이다.

추가 정책 필드:
- local_days: null 또는 7
- min_complete_sets: null 또는 2~100
- monthly_rule: null 또는 first_qualified_kst
- monthly_window: null 또는 current_and_previous_five
- monthly_full_set: null 또는 true
- first_day_fallback: null 또는 명시적인 bool
- time_basis: null 또는 latest_completion
- ttl_seconds: 1~3600

월간·최소 보호·시간 정책의 null은 POLICY_UNCONFIRMED로 후보 선정을 차단한다.
local_days=null은 로컬 항목을 개별 차단한다.
policy_confirmed는 합성 입력의 필수 선언 완성을 뜻하며 실제 팀 승인 증명이 아니다.

### 일일 기간과 시각

기존 Manifest의 created_at_utc, 어댑터 입력의 completed_at·published_at·external_completed_at을 구분한다.
기존 Publication과 외부 Receipt에는 완료 시각 자체가 없으므로 파일 mtime으로 대신하지 않는다.
현재 합성 계약에서는 timezone이 있는 ISO 시각과
created <= completed <= published <= external_completed <= 관측 시각을 검증한다.
external_completed_at이 없으면 외부 검증 적격성이 없으며 보호를 유지한다.

latest_completion은 Publication 완료와 외부 완료 중 늦은 시각을 기준으로 한다.
로컬 원본도 외부 목록에서 연결한 구성 요소의 늦은 완료 시각을 함께 고려한다.
이 시각은 매번 검사한 현재 시각이 아닌 안정적으로 기록된 완료 관측이어야 한다.
운영 어댑터는 이를 입증할 별도 수신·검증 저널을 제공해야 한다.
업로드가 지연됐다고 사용 가능한 보관 기간을 생성 시각부터 소진시키지 않는다.

일일 만료는 관측 시각 - 기준 시각 > 기간 × 86400초이며 정확한 경계는 보관한다.
UTC 경과 시간 기준이며 KST 자정이나 파일 mtime 기준이 아니다.
미래 시각·timezone 누락·역순 시각·이전 상태보다 오래된 목록은 거부한다.

### 월간 선정과 6개월

월 귀속은 Manifest 생성 시각의 KST 달력 월이다.
그달의 완전한 외부 DB·PDF 세트 중 최초 적격 완료 시각 순으로 선정하며,
같은 시각은 생성 시각·익명 Backup 키로 안정 정렬한다.
기본 후보는 첫날을 포함하고, 첫날 실패 후 대체는 명시적인 first_day_fallback=true가 필요하다.
false이면 첫날 생성된 적격 세트만 허용한다.

이미 입력 상태에 선정된 세트는 이후 일일 백업이나 늦은 과거 후보로 자동 교체하지 않는다.
늦은 선행 후보는 충돌 정보로 남기고 보수적으로 함께 보호한다.
선정된 세트의 Manifest 변경·누락·검증 실패는 MONTHLY_STATE_CONFLICT로 계획 전체를 차단한다.
정상 대체와 과거 상태 퇴역은 후속 승인·감사 절차가 필요하며 자동 수행하지 않는다.

최근 6개 달력 월을 계산한다. 예를 들어 2026년 11월이면 6~11월을 보호하며 180일로 바꾸지 않는다.
현재 월의 정상 선정이 없거나 위치별 최소 완전 세트가 부족하면 과거 만료 후보도 차단한다.
최근 6개월 중 다른 월이 누락돼도 모든 과거 월간 선정 세트를 계속 보호한다. 달력 변경만으로 보호를 해제하지 않는다.
누락 월은 그대로 기록하고 이전 월을 현재 월로 재분류하지 않는다.
일일·월간은 같은 백업 객체를 보호하므로 월간 파일을 중복 생성하지 않는다.

next_state는 format=f19-monthly-state-v1, policy_digest, observed_at, selections, observations, state_id로 구성한다.
월별 selections는 익명 backup_key와 manifest_sha256을 저장한다.
observations는 구성별 객체·Manifest·완료/Publication 시각의 digest와 최초 외부 완료 시각을 보존한다.
같은 구성의 완료 관측을 매번 갱신해 만료를 연장하거나 객체를 바꾸면 차단한다. 외부 완료 미확인(null)에서 최초 완료로의 전이는 한 번 허용한다.
동일 Backup ID의 완료·Publication 관측이 한 목록 안에서 상충해도 거부한다.
state_id는 누락·손상 탐지용 체크섬이며 서명이나 출처 인증이 아니다. 이전 체크섬 없는 초기 실험 상태는 거부하며 수동 검토가 필요하다.
정책 변경·손상·시간 역행을 자동 초기화하지 않는다.
현재는 상태 입력·출력만 제공하며 저장·Lock·원자 갱신·재시작 후 지속성을 검증하지 않는다.
state_persistence_verified=false를 유지한다.

### 기존 F19 증거와 목록 계약

InventoryAdapter는 기본 disabled이며 SyntheticInventory만 메모리 사본을 반환한다.
목록 format=f19-retention-catalog-v1, mode=synthetic으로 고정한다.
목록에는 관측 시각·generation·owner_token·lock_owned·complete·pages_complete·busy·disk_risk·items가 있다.
이는 합성 실험용 선언이며 실제 목록 완전성·Lock 소유권·원격 연결의 증거가 아니다.
목록 원문·운영 경로·원격 객체 ID는 출력하지 않는다.

각 항목은 local/external 위치, DB/PDF kinds, 익명화 전 입력용 object_id 해시,
원본 manifest_json, publication, 기존 verify의 verification projection,
관측 파일 records, 기존 외부 receipts 및 ciphertext 관측, 완료 시각과 모의 checks를 제공한다.
기존 backup.ID, record, states, validate_execution과 외부 states/KINDS를 재사용한다.
Manifest·Publication·Receipt의 Backup ID·원본 바이트 SHA-256·구성·크기·해시를 교차 검사한다.
실패/미완료 실행, 중복 구성·객체·파일 경로, 같은 Backup ID의 상충 Manifest를 거부한다.
정상적으로 분리된 같은 ID의 DB와 PDF 행은 하나의 세트로 묶는다.

기존 verify(bundle)의 파일·소유권·실행 저널·DB metadata 검사를 복제하지 않는다.
미래 운영 목록 어댑터는 기존 verify 및 승인된 외부 검증기를 직접 수행해야 한다.
현재 projection과 파일 관측은 합성 데이터의 교차 검증이며 실제 파일 해시 재조회가 아니다.
기존 실제 형식으로 생성된 임시 F19 합성 묶음의 projection 수용도 테스트한다.

기존 f19-external-v1 Receipt는 mode=synthetic, crypto=mock 및 원격/복구 false 상태만 허용한다.
checks는 모의 encryption/remote_upload/remote_integrity/restore/consistency 조건이다.
이 모의 조건을 통과해도 최상위 실제 검증 플래그는 false다.
합성 Receipt를 operational·age 또는 원격 true로 바꾼 입력은 거부한다.

### 보호 및 복구 범위

동일 Backup ID·Manifest의 DB/PDF가 모두 있고 모의 일관성·암호화·원격·복구 조건을 통과해야
완전 세트로 취급한다. local/external 위치별 생성 시각이 최근인 최소 세트를 동시에 보호하고,
마지막 개별 DB·PDF도 생성 시각 기준으로 별도 보호한다. 지연 업로드 완료 시각으로 최신 복구 세대를 밀어내지 않는다.
개별 무결성과 전체 복구 가능성은 같지 않다.

로컬 후보는 자신의 Receipt뿐 아니라 외부 목록의 동일 세트·동일 구성 존재와 검증 조건도 요구한다.
외부 목록 불완전, 업로드·동기화·무결성·모의 복구 미확인, 운영자 hold,
월간 보호, 최소 보호 및 최신 구성 보호는 기간 만료보다 우선한다.
8~14일 전 DB만 남는 범위는 DB-only일 수 있고 전체 DB/PDF 복구를 보장하지 않는다.
모든 경우 실제 restore_verified=false이며 최소 2개 보호도 복구 성공 증명이 아니다.

### 계획·경합·오류

계획은 policy, inventory_fingerprint, observed_at, valid_until, plan_id,
집계 counts, 상세 details, monthly, next_state, blockers를 제공한다.
상세 분류는 retained/candidate/blocked이며 기간 만료와 후보 선정은 별개다.
각 구성의 익명 backup_key·object_key, 위치·종류·기준 시각·보호 사유를 기록한다.
익명 해시는 인증이나 암호화가 아니며 원본 ID의 기밀성을 보장하는 비밀 토큰도 아니다.

입력·종료 스냅샷을 비교해 목록·객체·owner_token·세대·상태 변경을 감지하면 전체 계획을 폐기한다.
목록 및 구성 안의 열거 순서는 정규화하므로 같은 내용의 순서 변경만으로 경합을 판정하지 않는다.
busy 또는 Lock 불명확 상태는 후보를 차단한다. 실제 파일 Lock을 획득하거나 파일 존재만으로 소유권을 추정하지 않는다.
기존 BundleLock/RootGuard는 실제 승인된 저장 경로의 향후 조회·삭제 어댑터에서 결합할 계약이며
이번 메모리 기반 시뮬레이션에서 운영 Lock을 생성하지 않는다.

revalidate_proposal은 전체 필드·상세/집계·검증 플래그·상태 구조, 계획 체크섬, 관측/만료 시각, 목록 fingerprint를 읽기 전용으로 재검증한다.
현재 policy와 현재 입력 previous 상태도 독립적으로 전달해야 하며 생성 당시 context_fingerprint와 일치해야 한다.
월간 상태를 새로 발행했거나 정책/보호 상태가 바뀐 뒤에는 기존 계획을 그대로 재사용하지 않는다.
재계산한 체크섬이 구조 검사를 통과해도 출처나 판단의 진위를 보장하지 않으며 실제 삭제 권한은 항상 없다.
plan_id는 변조 탐지용 일반 SHA-256이지 서명·진본성·삭제 권한 증거가 아니다.
유효한 합성 계획도 executable=false다. 실제 삭제 시에는 새로운 배타 소유권,
목록 완전성·대상 handle/세대·Receipt·보호 개수·상태 세대 및 서비스/업로드/복구 비실행을 다시 확인해야 한다.
여러 계획이 동시에 최소 보호 개수를 소진하지 않도록 실제 실행 시 전체 계획 단위 재검증이 필요하다.

실패·권한 오류·부분 목록·deadline·취소는 unknown/2이며 상세 후보와 next_state를 폐기한다.
정책/목록/보호 조건 미충족은 blocked/2다. simulated_plan/0은 합성 계산 성공만 의미한다.
모든 경로에서 실제 삭제·원격·복구·암호화 검증 성공을 생성하지 않는다.

### 자원·경로·민감정보

목록 입력 2MiB, Manifest 64KiB, Receipt 16KiB, JSON 중첩 48,
목록 항목 256, Manifest 파일 record 1024, 상태 월 120·구성 관측 이력 512,
출력 256KiB, 상세 128개를 상한으로 한다.
상세 한도를 초과하면 잘림을 명시하고 후보를 차단한다.
deadline 10초는 협력적 검사이며 단일 OS 호출을 강제 중단하지 않는다.
bool을 정수로 받지 않고 NaN·Infinity·중복 키·손상 JSON·과대 정수·시각을 거부한다.
실패 진단은 고정 코드이며 예외 원문·환경변수·키·토큰·절대 경로·객체 ID 원문을 출력하지 않는다.

CLI는 승인된 별도 메타데이터 입력 파일만 명시적으로 읽는다.
기존 F19 reader의 경로·링크·hardlink·reparse·일반 파일 및 handle 동일성 검사를 재사용한다.
기본 실행은 policy만 읽고 catalog/state 조회는 하지 않는다.
운영 백업 root를 자동 탐색하거나 링크를 따라 순회하지 않는다.
적대적인 동일 UID·마운트 경합, 실제 Mac/File Provider·원격 환경은 미검증이다.

```sh
# 정책 검증만 수행; not_checked/2, 백업/Drive 접근 없음
python -B ops/backup_retention.py --policy /approved-input/retention-policy.json

# 합성 목록만 계산하는 사용 예시. 운영 경로를 넣지 않는다.
python -B ops/backup_retention.py --policy /approved-input/retention-policy.json --catalog /approved-input/synthetic-catalog.json --now 2026-11-25T00:00:00+00:00 --simulate
```

### 저장 공간과 후속 연계

다른 팀의 DB 1회 약 6MB·PDF 10GB 가정을 사용하면 로컬 7일 약 70GB,
외부 일일 PDF 약 70GB와 월간 PDF 약 60GB로 단순 합계 약 130GB이며 DB는 별도다.
현재 팀의 측정값이 아니다. 동일 객체의 일일/월간 중복 보호, 증가량·압축률·삭제 차단을 반영해 다시 계산해야 한다.
원본·DB·백업·압축·암호화·복호화 임시 공간과 Drive 스트리밍 캐시·오프라인·업로드 대기도 추가로 필요하다.
디스크 부족이나 disk_risk 입력은 보호 정책을 우회하는 삭제 권한이 아니다.
로컬 장기 누적 최소화와 실제 공간 예산·정리 허용 조건은 운영 승인 후 검토한다.

로그 보관은 운영 기록 메타데이터 진단이며 백업의 DB/PDF 세트 보호와 다르다.
디스크 감시는 여유 공간 관측일 뿐 안전한 삭제·복구 증거가 아니며 Drive 원격 용량도 대신하지 않는다.
Health Check 정상도 실제 복구 가능성이나 일관성 증거가 아니다.
세 모듈을 import/merge하지 않으며 공통 순수 함수는 후속으로 검토한다.

F19-3A는 백엔드 종료 PR·정확한 SHA·HTTP/문서 drain·다른 writer 차단 증거,
정상 종료 시간 예산·PostgreSQL 가동 유지·API 복구 확인이 먼저 필요하다.
F19-4는 launchd 02:30 KST, 로그인/재부팅·누락 실행·중복 방지와
백업/원격/월간 누락/서비스 복구/디스크 실패 알림 및 발송 ACK·재시도 계약을 별도 구현해야 한다.
이번 단계에서 서비스 제어·Drive·암호화 도구·메신저·스케줄을 실행하거나 등록하지 않았다.
API 또는 DB 장애 중에도 운영 실패 알림이 가능해야 한다는 조건을 F19-4에 유지한다.
동일 채널 사용이 동일 발송 모듈 사용을 뜻하지는 않는다. 발송 경계·인증·ACK·재시도는 백엔드와 협의하며 별도 발송기를 이번에 추가하지 않는다.


### F19-3C 최종 리뷰 보완

- 월간 누락이 있는 동안 만료된 과거 월간 세트 보호를 해제하던 조건을 보완했다.
- 최소/최신 세대 보호 기준을 지연 완료 시각이 아닌 생성 시각으로 수정했다.
- 부분 상태 손상을 탐지하는 state_id 및 안정적 완료 관측 이력을 추가했다.
- 현재 정책·입력 상태와 연결되지 않은 재검증, 재계산 체크섬을 붙인 불완전 계획 및 집계 불일치를 거부한다.
- 목록 순서만 바뀐 경우의 오탐을 줄이고 지원 날짜 범위를 벗어난 계획 TTL은 거부한다.
- 실제 삭제 경로, 운영 어댑터, 영속 Lock·월간 상태 저장은 추가하지 않았다.

PR #140은 merge commit 433840d0635b8a790fb46ff15a3ba7ab0b985b9e로 병합됐다.
최신 main의 DocumentIndexConfigTest에서 종료 직전 진입 작업을 기다리고 예약 작업이 취소되는 assertion을 정적으로 확인했다.
이는 이번에 JUnit을 실행한 결과가 아니다.
작성자가 추가한 답변에서도 문서 완료·DB 기록 실패·종료 timeout의 운영 판별 기준은 F19 통합 때 협의할 사항으로 남겼다.
API Compose stop_grace_period는 현재 30초이며 임의로 조정하지 않았다.
따라서 종료 코드 143/OOMKilled=false만으로 일관성 증거를 확정하지 않고 기존 서비스 제어 차단을 유지한다.

## F19-3A: 서비스 종료 증거 및 합성 제어 기반

이 절은 F19-3C 이후 추가한 초기 구현 기록이다. 실제 서비스 종료, 재기동,
DB 접속, HTTP 요청, 운영 백업을 수행하지 않았다. 합성 성공은 운영 증거가 아니다.

### 조사 기준과 PR #140

- F19 기준: `478dad322eb7ff910489cc1a002fdc41c334f7ef`.
- 원격 main: `e981522b64c65ffccfb46d2dc6e8a2c748f468fa`.
- PR #140 실제 병합: `433840d0635b8a790fb46ff15a3ba7ab0b985b9e`.
- 실제 PR HEAD: `6e4f40f1502d007dfdec904ab3865940f69abb4d`.
- 종전 리뷰 HEAD `094dedace6c7dc0a6df79768d8c59e039b802cd9`와 같지 않다.
- #142, #144는 병합됐고 #145, #146, #147은 조사 시 OPEN이다.
  미병합 모듈을 import하거나 운영 증거로 사용하지 않는다.

main의 `apps/api/build.gradle`은 Spring Boot 4.1.2를 선언한다.
`application.yaml`은 `server.shutdown: graceful`과
`spring.lifecycle.timeout-per-shutdown-phase: 90s`를 명시한다.
실제 배포 이미지가 이 소스와 동일한지는 별도 검증해야 한다.

`DocumentIndexJob.stopTakingWork()`는 최우선 종료 이벤트에서 volatile closing을
설정한다. 변경 이벤트와 synchronize가 이를 확인하고 신규 문서 작업을 받지 않는다.
closing 확인을 이미 통과한 작업이 존재할 수 있으며, 그 작업은 전용 scheduler가
종료 단계에서 기다려야 한다. `DocumentIndexConfig`는 단일 스레드와
`setExecuteExistingDelayedTasksAfterShutdownPolicy(false)`를 사용한다.
종료 시 지연 예약은 취소하며 모든 대기 작업을 실행해 없애는 방식이 아니다.

실제 병합 테스트는 closing 검사 직후 진입한 작업을 latch로 정지시키고 context
close가 200ms 안에 완료되지 않는지 검사한다. 작업 해제 후 완료, 대기 예약 취소,
process 1회 호출을 assertion한다. 종전 테스트보다 경합 검증이 강화됐다.
이 테스트는 mock DocumentIndexService를 사용한다. 실제 파일 처리, DB commit 실패,
HTTP drain, 종료 timeout, 컨테이너 강제 종료를 함께 검증하지는 않는다.
작성자 보고 시연 24.4초/16.4초/20.3초 및 JUnit 6건은 기존 보고 증적이며 이번 재실행 결과가 아니다.

### 문서 파일과 DB 종료 계약

`DocumentService`의 업로드·교체는 트랜잭션 안에서 새 파일을 저장한다.
확정 롤백일 때만 afterCompletion에서 새 파일을 지운다. 과거 버전은 보존한다.
삭제는 DB 상태와 비동기 작업을 예약하며 실제 파일 삭제는 후속 작업이다.
AFTER_COMMIT 이벤트 제출 거부는 DB 예약 상태를 남겨 재기동 때 복구할 수 있도록 한다.

`DocumentIndexService.process()`는 claim, 외부 색인/삭제와 파일 처리, finish 순서다.
`DocumentIndexRepository`의 REQUIRES_NEW 트랜잭션과 토큰·세대·lease 검사로
작업을 갱신한다. finish가 반환될 때 프록시 트랜잭션이 정상 commit됐다는 증거와,
실패한 경우의 처리 결과를 종료 승인에 연결해야 한다.
finish 실패는 Job이 RuntimeException을 잡아 경고할 수 있으므로, 작업 스레드가
끝났다는 사실만으로 DB 기록 완료를 승인할 수 없다. lease 만료 후 재시도 가능성과
이번 백업 일관성 승인은 서로 다르다.

종료 정책만으로 DB pool과 모든 scheduler의 실제 종료 순서를 검증했다고 보지 않는다.
문서 전용 외에도 일반·메신저·특일 scheduler가 존재하며 DB writer일 수 있다.
종료 이벤트, lifecycle phase, Bean 의존 관계, 실제 DB 연결 종료 순서와
진행 중 요청/작업의 commit·rollback을 격리 환경에서 확인해야 한다.

### 기존 계약 재사용과 구현 경계

신규 [서비스 제어 모듈](../../ops/backup_service_control.py)은 기존
`backup.ServiceControl`을 구현한다. 기존 `APIStopController`가
종료 의도 기록, receipt 확인, lease 검사, finally 복구, 실패/복구 오류 분리를 담당한다.
새로운 백업 오케스트레이터를 중복 구현하지 않는다.
`ops/backup.py`, 외부 저장, 보관 정책 코드는 변경하지 않았다.

합성 Adapter는 정확한 `{"scope": "synthetic_only"}` 설정과 인메모리
SyntheticRuntime만 허용한다. 실제 backup.create가 사용하는 설정은 거부한다.
운영 factory와 모듈 기본 실행은 `CONSISTENCY_ADAPTER_UNAVAILABLE`로 차단한다.
기존 backup.create의 기본 차단도 그대로다. 설정값이나 합성 true 플래그로 CLI 운영
차단을 풀 수 없다. Python 코드의 임의 monkeypatch를 보안 경계로 간주하지 않는다.

합성 시험은 기존 controller의 journal 및 durable stop intent 경계를 메모리 mock으로
대체한다. 실제 파일 저널·RootGuard·Lock·Publication 계약은 기존 F19-2 회귀로 검증한다.
합성 시험용 대체가 실제 영속성, 잠금 또는 서비스 제어를 구현한 것은 아니다.

### 서비스 동일성, 증거, 상태 전이

식별 튜플은 프로젝트, 서비스, 컨테이너 ID, 생성·시작 시각, restart count,
연속 이력 epoch를 포함한다. API와 DB 프로젝트를 확인하며 API만 제어한다.
소유권 토큰과 실행 Backup ID, 종료 의도 및 receipt가 서로 연결돼야 한다.
서비스 이름·컨테이너 이름만으로 동일성을 확정하지 않는다.

상태는 기존 controller를 보조하는 Adapter 프로토콜 상태다:
not_started → preflight_checked → stop_requested → drain_pending →
drain_verified → backup_in_progress → restart_required → restart_requested →
health_pending → service_recovered. 잘못된 순서와 객체 재사용은 거부한다.
실패/취소 및 복구 오류는 기존 execution journal의 별도 필드와 안전한 결과로 기록한다.
실패한 Adapter phase는 마지막 도달 단계이며 성공으로 승격하지 않는다.

종료 승인에는 HTTP drain, background drain, 종료 정책, 문서 파일 처리,
DB 상태 기록, 트랜잭션 종료, writer 목록 완전성 및 fencing이 각각 필요하다.
종료 코드 0/143, OOMKilled=false, stopped, HTTP 실패, 경과 시간,
로그 문구 하나는 해당 증거를 대신할 수 없다. 강제 종료/timeout/unknown은 차단한다.

백업 직전·중간·직후 lease에서 API 정지, PostgreSQL 실행, 동일성, 소유권,
writer fence와 deadline을 재확인한다. synthetic epoch는 정지 중 재실행 후 다시
정지된 경우처럼 끝점만으로 놓칠 변경을 나타낸다. 실제 Adapter에는 신뢰할 수 있는
연속 fencing/이벤트 이력이 필요하며, 반복 polling만으로 구간 전체를 증명하지 못한다.

원격 관리자 SQL, 운영 스크립트, 백업/복구 실행, 공유 PDF 경로 writer가 추가될 수 있다.
NLP에는 자체 색인·KB·캐시 쓰기가 있으므로 원본 PDF/DB 쓰기 권한과 공유 mount를
실제 배포에서 확인해야 한다. Web/Edge의 프록시 요청은 API 차단과 연결되지만,
서비스가 별도 writer가 아니라고 자동 단정하지 않는다.
writer 목록 완전성이 미확인이면 승인하지 않는다. 실제 권한/네트워크 fencing은 미구현이다.

### 실패 후 복구와 순서

종료 전 이미 stopped/unhealthy/unknown/restarting 또는 복수 컨테이너이면
정상 백업에 진입하지 않는다. 이미 중단된 API를 임의로 기동하지 않는다.
종료 요청 응답 유실/timeout 시 receipt를 재확인해 이 실행이 중단한 정확한
인스턴스에 대해서만 복구한다. 교체·다른 관리자 재기동·소유권 손실이면 임의 start 대신
복구 실패와 수동 확인 필요 상태를 남긴다.

DB/PDF 실패, 예외, 취소, 일반 deadline 만료 뒤에도 기존 finally 복구 책임이 유지된다.
일반 예산과 복구 예산은 분리한다. backup_error와 recovery_error를 함께 보존한다.
journal 기록 실패 때도 복구 시도를 생략하지 않는 기존 F19-2 정책을 유지한다.
SIGTERM/SIGINT 협력적 취소와 SIGKILL/전원 장애를 구분한다. 후자는 실제 영속 저널,
컨테이너 동일성·소유권 재확인 및 승인된 수동 복구 절차가 필요하다.

기존 F19-2 실제 순서는 정지 구간에서 dump·PDF 복사·기본 검사 후 API 재기동/health,
복사본 전체 해시 및 dump 최종 검사, Manifest·Publication 확정이다.
따라서 무결성 후처리·Publication 완료까지 API를 계속 중단시키지 않는다.
외부 저장과 보관 계획은 복구와 Publication 이후 별도 단계이며 이번에 자동 연결하지 않는다.
재기동/health 실패 시 정상 Publication과 후속 자동 진행을 차단한다.

### 시간 예산과 Health

운영 값은 미확정이다. Compose API stop_grace_period는 main에서 30초,
Spring은 단계당 90초다. 단계가 순차 실행되면 전체가 90초보다 길 수 있다.
문서 NLP read timeout 기본 60초와 DB finish 지연도 함께 고려해야 한다.
30초가 충분하다고 보거나 근거 없이 90/120초로 늘리지 않는다.

합성 기본값(초): overall 60, stop 10, drain 10, capture 20,
recovery 20, restart 10, health 10. 운영 권장 시간값이 아니다.
양수·유한 값만 허용하며 정확한 deadline 도달 시 중단한다.
단계 예산과 전체 예산을 함께 검사하고, 복구는 별도 시작 시각을 사용한다.
일반 cancellation은 복구를 취소하지 않는다. 협력적 검사이며 블로킹 OS 호출을
강제 중단하는 구현은 아니다.

Health는 예상 재기동 인스턴스, 실행 상태, 안정적인 로컬 연결 관계와 healthy 결과를 확인한다.
origin_verified=false를 출처 인증으로 승격하지 않으며, 상세 계약은 아래 최종 리뷰 기록을 따른다.
unhealthy/unknown/다른 응답/교체/timeout은 복구 성공이 아니다.
HTTP 응답은 DB·PDF 일관성, NLP 준비 또는 복구 가능성의 증거가 아니다.
PR #145 미병합 모듈은 import하지 않고 합성 health 경계를 사용한다.

### 출력과 운영 활성화 전 조건

결과는 고정 키의 JSON 호환 값만 반환한다. 원문 예외, env, URL, 절대 경로,
컨테이너/객체 식별 원문을 공개 결과에 포함하지 않는다.
simulated_success와 operational_evidence_verified/consistency_verified를 분리하며
실제 증거·Publication 승인·발송·license_review_complete는 모두 false다.
실제 Messenger는 구현하지 않는다. API/DB 장애 때도 같은 채널로 알릴 전달 계약은
백엔드와 F19-4에서 협의한다. 같은 채널과 같은 발송 모듈은 동일한 요구가 아니다.

운영 Adapter 활성화 전 다음을 확인해야 한다.

- 배포 source SHA와 실제 이미지 동일성, 활성 index profile/Compose overlay.
- HTTP·문서 작업·파일·DB commit 완료 및 실패를 식별하는 run-bound 증거.
- drain timeout/강제 종료 구분, stale/미래 증거 거부, 다른 writer fencing.
- 종료 phase/DB pool 순서와 최악 종료 시간 측정, Spring/Compose/F19 예산 합의.
- 업로드·교체·삭제 중 종료, DB commit 실패/지연, 강제 종료 및 재시작 복구 시연.
- 응답 유실, 인스턴스 교체, 호스트 장애 후 소유권 재확인 및 수동 복구.
- 운영 API 중단에 대한 별도 승인. 이번 구현은 이를 제공하거나 대체하지 않는다.

### F19-3A 최종 리뷰 보완 기록

운영 활성화가 아닌 합성 계약의 결함 보완이다. 기존 F19-2·3B·3C 코드는 변경하지 않았다.

- P1: writer fence·소유권·API/DB 상태가 바뀌었다 복원되는 경우 끝점 비교만으로 통과했다.
  합성 fixture의 일반 필드/사전 변경을 도메인별 단조 이력 counter로 기록한다.
  공개 epoch의 재사용·역행·초기화 및 값 복원도 관측 이력이 바뀌면 차단한다.
  API·소유권 이력 손실은 임의 재기동을 차단하고, DB/fence 손실은 백업을 차단하되
  동일성이 유지된 API의 복구 책임을 없애지 않는다.
- P1: 실패한 capture를 다시 호출해 확보 성공 플래그를 바꿀 수 있었다.
  최초 오류를 유지하고 정상 단계 재진입을 차단한다. 성공한 capture의 중복 호출도 거부한다.
  복구 경로는 별도로 허용하지만 복구 실패 뒤 같은 객체로 재시도하지 않는다.
- P1: restart의 response_lost fixture가 성공으로 처리됐다.
  해당 실행은 API가 running일 수 있어도 API_RESTART_RESPONSE_LOST로 기록하며,
  Health/Publication 승인과 자동 재시도를 차단한다. 별도 상태·소유권 재확인이 필요하다.
- P1: stop receipt가 유실되면 독립된 종료 책임을 복원할 수 없었다.
  side effect와 연결된 내부 stop claim을 분리하고 receipt 재조회 시 같은 run·인스턴스·
  소유권이 확인되는 경우에만 복원한다. stopped라는 이유만으로 claim을 만들지 않는다.
- P1: Health가 origin=true만 요구하여 PR #145와 연계할 수 없었다.
  예상 재기동 인스턴스·현재 run·최신 시각과 stable_local_binding을 함께 확인하면
  origin_verified=false인 합성 가용성 결과도 수용한다. 출처 인증을 true로 바꾸지 않는다.
- P1: capture 구간의 stale/future 증거 및 다른 run의 drain/Health 증거를 보완했다.
  drain context는 합성 run·소유권·API/DB 식별에 연결한다. Health는 허용된 필드와
  현재 run·컨테이너·service·관측 시각을 검사한다. 부분 증거는 승인하지 않는다.
- P2: 예산이 이미 만료된 뒤에도 다음 합성 작업을 먼저 실행했다.
  전체/복구 예산을 작업 전후 검사하고, stop side effect 전에도 전체 예산을 확인한다.
  복구 시작 시각은 재시도마다 초기화하지 않는다.
- P2: 고정 오류로 변환해도 예외 chain에 원문이 출력될 수 있었다.
  공개 오류는 고정 코드로 반환하며 Python traceback의 원인 출력도 억제한다.

#### Health 계약 구분

PR #145의 검토 기준은 `f3aebe7fc5ab5ee9403a90a6dec829f952b5f211`이다.
실제 host HTTP 경로는 origin_verified=false여도 신뢰된 로컬 호스트/daemon과 안정된
컨테이너 연결 관계로 운영 가용성을 판정한다. 이는 응답 출처의 완전한 인증이 아니다.
합성 Adapter는 이 구분을 유지하며, 다른 서비스·다른 컨테이너·다른 run·오래된 결과,
unhealthy/unknown/degraded/timeout 및 연결 관계 미확인은 복구 성공으로 처리하지 않는다.
같은 정상 응답을 내는 다른 프로세스를 응답 본문만으로 식별할 수 있다고 주장하지 않는다.
실제 운영 연계에는 로컬 호스트/daemon 신뢰 정책과 인스턴스 연결 검증이 필요하며,
이 조건의 승인이 없거나 더 강한 출처 증거가 필요하면 운영 Adapter를 계속 차단한다.

#### 복구 자료 및 승인 상태

기존 F19-2는 DB·PDF 확보 뒤 재기동/Health를 통과해야 후처리와 Publication에 진입한다.
재기동/Health 실패 시 확보한 데이터가 있어도 정상 백업으로 승격하지 않으며,
기존 incomplete 디렉터리·실행 저널·failure 기록은 자동 폐기하지 않는다.
새 합성 결과도 DB/PDF 확보 플래그를 유지하면서 Publication 승인=false를 반환한다.
실제 파일을 복구 자료로 채택하려면 무결성·출처·일관성을 별도로 확인해야 한다.
서비스 복구 성공 자체는 백업 성공이나 실제 restore 성공이 아니다.

이력 counter는 인메모리 합성 fixture를 검증하기 위한 장치다. 실제 잠금·영속 저널·
독립 감시·연속 fencing 또는 암호학적 증명이 아니다. Python 내부 객체, dict 기본 메서드,
코드 monkeypatch를 신뢰할 수 없는 실행 주체에 대한 보안 경계로 취급하지 않는다.
SIGKILL/전원 장애 이후에는 실제 영속 증거와 승인된 복구 절차가 필요하다.

회귀는 기존 104건에 최종 리뷰 재현·경계 테스트 45건을 추가했다.
운영 Docker/DB/HTTP/Drive/Messenger는 사용하지 않는다.
실제 종료 설정, writer 권한, 공유 경로, launchd 및 Messenger 연계는 변경하지 않는다.

- P1 추가: capture 후 호출자 예외가 발생해도 journal 오류를 생략한 result()가 합성 성공을
  반환할 수 있었다. SyntheticController는 기존 APIStopController.window를 그대로 위임하고
  정상 반환 여부만 기록한다. 공개 성공에는 controller 정상 완료도 필수이며,
  외부 예외·중단 뒤 복구 성공을 백업 성공으로 승격하지 않는다.

## F19-4: 일일 실행·실패 이벤트 기반 (합성 전용)

이번 절은 기존 단계의 구현 이력을 대체하지 않는다. 기준 도구 HEAD는
ed33e8952b5a55900e05feae6cd3921f8556c6ad이며 초기 통합 조사 main은
e64e656fe03b5db43eb7ec884c389b355866af47이다.
스케줄 기반은 새로 추가했지만 실제 운영 자동 실행·launchd 등록·발송은 미완료다.

### 현재 연결 범위와 운영 차단

ops/backup_scheduler.py의 기본 CLI 및 --scheduled-request는 고정된
CONSISTENCY_ADAPTER_UNAVAILABLE와 STORAGE_ADAPTER_UNAVAILABLE를 출력하고
종료 코드 2를 반환한다. 설정값·시간대·policy_approved=true만으로 차단을 해제할 수 없다.
CLI는 설정 파일·env·비밀값·운영 경로를 읽지 않는다. 실제 실행 어댑터는 없다.

Python simulate()는 합성 전용이다. F19-3A의 SyntheticController와 기존
APIStopController.window를 재사용한다. 도구가 생성한 전용 임시 디렉터리에만
기존 RootGuard·RunJournal을 사용하며 서비스·소스·저장소 경로를 입력받지 않는다.
DB dump와 PDF 복사는 실제로 수행하지 않고 capture_result의 합성 결과만 검증한다.
임시 저널은 실행 종료 시 정리되며 영속 장애 복구 기록으로 사용할 수 없다.

순서는 preflight → stop → drain → capture → restart → health →
publication → compression → encryption → external_copy → external_integrity → retention이다.
최초 여섯 단계는 기존 제어기, 후처리는 SyntheticPostprocess의 모의 단계 결과다.
실제 backup.create/verify·Publication·압축·age·Drive 복사와 자동으로 연결된 것은 아니다.
후처리의 모의 성공은 암호화·원격 업로드·배포 백업 검증 증거가 아니다.
기존 F19-3B 기능은 그대로 보존되며 이번 단계에서 복제하거나 운영 연결하지 않았다.
retention만 F19-3C plan(..., simulate=True)을 재사용한다.
미확정 정책·차단된 평가에서는 전체 합성 실행도 성공으로 처리하지 않는다.
실제 삭제는 없으며 보관 평가 executable=false를 유지한다.

### launchd 비활성 XML 생성

launchd_template()은 다음 필드의 사전을 받아 plist XML 바이트만 반환한다.
hour=2, minute=30, timezone=Asia/Seoul, account,
python, script, working_directory, output_directory가 필수다.
경로는 정규화된 POSIX 절대 경로이며 ../·원격 경로·제어 문자를 거부한다.
script의 파일명은 backup_scheduler.py로 제한한다.
지정 파일의 실제 존재·Python 버전·권한·계정·저장소 마운트는 검증하지 않는다.

생성 항목: StartCalendarInterval(Hour=2, Minute=30), Disabled=true,
RunAtLoad=false, KeepAlive=false, 절대 ProgramArguments와 WorkingDirectory.
stdout은 지정 output_directory 아래 backup-scheduler.jsonl이며 stderr는 /dev/null이다.
환경변수와 웹훅 원문은 포함하지 않는다. stdout은 구조화된 차단 결과만 출력한다.
출력 디렉터리의 소유권·최소 권한·회전 정책은 운영 적용 전 별도 설정해야 한다.
새 plist 파일은 저장소에 추가하지 않으며 함수 반환값도 이번 작업에서 설치하지 않는다.
macOS plutil/launchctl 및 실제 Python 실행 환경은 미검증이다.

현재 템플릿은 검토용 LaunchAgent 구조다. UserName은 없으며 설치한 로그인 사용자가 실행한다.
account는 설치 계정 검토에 필요한 선언값으로, 실제 계정 일치 증거가 아니다.
Google Drive 사용자 세션·스트리밍 마운트·접근 권한이 확인되지 않아
LaunchAgent 또는 LaunchDaemon을 운영 방식으로 확정하지 않았다.
LaunchDaemon은 로그인과 독립적이지만 사용자 Drive 세션 접근을 보장하지 않는다.
자동 로그인은 미확인이다. 재부팅 후 Docker Desktop·Drive·로그인 상태도 별도 검증해야 한다.

StartCalendarInterval은 호스트의 실제 로컬 시간대 영향을 받는다.
timezone=Asia/Seoul 선언은 OS 시간대 검증이 아니다.
운영 Mac의 유효 시간대와 전원·절전·로그인 상태를 확인하기 전 02:30 KST를 보장하지 않는다.
RunAtLoad/KeepAlive로 임의 재시도나 부팅 시 백업을 추가하지 않았다.
launchd의 절전 후 지연 실행·합쳐진 실행과 앱의 누락 일일 백업 보충 정책은 다르다.
누락 회차의 자동 보충·재실행은 미구현이며 팀 승인 사항이다.

### 실행 소유권과 시간 예산

RunRegistry는 thread Lock으로 동일 프로세스의 스케줄·수동 합성 요청을 직렬화한다.
하나의 active 실행만 허용하고 run_id 재사용을 거부한다. 기억한 ID는 최대 1,024개이며
상한 도달 시 실패하고 이전 ID를 삭제하거나 자동 초기화하지 않는다.
기본 registry는 모듈 내 공유 객체이며 명시적으로 별도 registry를 넘기면 서로 독립된다.
소유권 불일치 상태를 임의 해제하지 않는다. 호스트·프로세스 간 중복 실행 방지는 아니다.
기존 backup.create의 BundleLock은 변경하지 않았고 스케줄러가 이를 중첩 획득하지 않는다.
운영 연결 시 전체 후처리의 실행권·기존 백업 Lock과의 관계·영속 run ID 정책이 필요하다.
이전 프로세스의 장애·재부팅 후 중복 실행을 현재 registry로 탐지한다고 주장하지 않는다.

합성 overall_seconds는 0초 초과~3,600초 이하의 요청값이다.
F19-3A의 전체 예산과 요청 예산 중 작은 값을 적용한다.
서비스 복구는 기존 독립 recovery/restart/health 예산과 Cancellation.recovery를 재사용한다.
전체 deadline·취소가 발생해도 소유권이 확인된 서비스의 복구를 먼저 시도한다.
복구 실패·재기동 응답 유실은 성공으로 처리하지 않으며 자동 재시도하지 않는다.
초기부터 중단된 API는 기동하지 않고 PostgreSQL 종료 명령도 없다.
이 수치는 합성 예산이며 운영 종료 timeout 승인값이 아니다.
후처리 시간은 모의 runtime.now로 측정하며 OS 블로킹 작업의 hard timeout이 아니다.

### 결과 및 실패 이벤트 계약

result는 f19-schedule-result-v1, scope=synthetic_only이며
run_id, 요청 시각, trigger, 단계 목록, failures, service, retention,
API 중단 시간과 전체 합성 시간을 포함한다.
simulated_complete/0은 합성 흐름 완료만 뜻한다. failed/1은 합성 실패,
기본 운영 차단은 blocked/2이다.
local_complete·consistency_verified·external_verified·restore_verified·
publication_authorized·operational_execution·state_persistence_verified는 false다.
실제 백업 세트와 manifest의 성공 상태를 새로 만들거나 변경하지 않는다.

실패 분류에는 stop/drain/capture/restart/health, Publication, 압축, 암호화,
외부 복사·무결성, 보관 평가, timeout·취소·운영 어댑터 부재가 포함된다.
기존 DB/PDF 실패와 이후 recovery_error를 모두 보존한다.
예외 원문·웹훅·환경변수·컨테이너 ID·절대 경로를 공개 결과에 포함하지 않는다.

이벤트는 run_id·stage·고정 code를 도메인 구분 SHA-256으로 식별한다.
동일 실행의 동일 실패는 한 번만 포함하고 서로 다른 실패·새 실행은 구분한다.
occurred_at은 합성 요청 시각 기준이며 실제 장애 시각 증거가 아니다.
서비스 복구 상태·위험 수준·운영자 확인 필요 여부를 포함한다.
notification_generated=true와 notification_sent=false·delivery_verified=false를 분리한다.
이벤트 ID는 ACK나 발송권·위변조 인증이 아니다.
재알림·전달 실패·영속 Outbox·프로세스 간 중복 억제·exactly-once는 미구현이다.
CLI가 기본 차단되므로 운영 중 실패를 실제로 감지·전송하는 기능도 아직 없다.

### 기존 Messenger와의 역할 분리

조사 main의 MessengerWebhookClient는 DISCORD_WEBHOOK_URL 또는 SLACK_WEBHOOK_URL
중 하나만 사용한다. send()는 SENT/RETRYABLE_FAILURE/REJECTED/UNCONFIRMED/DISABLED를
구분하며 HTTP redirect를 따르지 않는다. 실제 환경변수 값은 조회하지 않았다.
MessengerDispatchJob은 messengerScheduler에서 매분 업무 알림 시각을 확인하고,
MessengerDispatchService는 DB의 deliveries.claim/finish에 의존한다.
인프라 실패 이벤트용 외부 API 계약은 조사한 구현에서 확인되지 않았다.

인프라는 백업 실패 감지·이벤트 생성, 백엔드는 기존 업무 알림을 담당한다.
같은 채널 요구가 기존 업무 발송 모듈의 직접 호출을 의미하지 않는다.
API·DB가 장애인 동안 백엔드만 경유하는 방식으로는 실패 알림을 보장할 수 없다.
별도 전송 어댑터·채널 설정 재사용·발송권·응답 유실·ACK·재알림 계약은 팀 협의 후 정한다.
백엔드 코드·DB·Webhook 설정은 변경하지 않았고 실제 메시지를 보내지 않는다.

### 운영 승인과 후속 검증

02:30 KST·launchd·외부 DB 14일/PDF 7일·월별 6개월·동일 알림 채널은
다른 팀 의뢰사 Q&A 참고값이며 현재 1팀이 직접 확정받은 정책·운영 활성화 승인 또는 장비 설정 완료가 아니다.
F19-3C 정책을 변경하지 않았으며 미확정 로컬 보관·월별 전체 대상·fallback은 자동 승인하지 않는다.
다른 팀 Q&A의 Drive 계정·공유 드라이브 연결 담당을 우리 팀의 확정 역할로 간주하지 않는다. 우리 팀 담당 확인과 실제 원격 업로드 증거가 필요하다.
로그 보관 PR과 디스크 감시 결과는 백업 삭제 권한으로 사용하지 않는다.

운영 적용 전에는 정상 종료 증거·writer fencing·서비스 복구·실제 local Publication,
age·외부 마운트/원격 검증·영속 실행 Lock·상태/Outbox·계정/시간대·누락 회차 정책,
최소 권한·디스크 여유·실제 시연 복구를 별도 승인하고 검증해야 한다.
실제 서비스 제어·압축·암호화·Drive·삭제·발송·launchd 등록은 이번 범위가 아니다.
기존 기능은 기존 모듈 테스트로, 새 순서·실패 이벤트·비활성 plist는
tests/infra/test_backup_scheduler.py의 합성 테스트로 검증한다.
Windows·WSL 통과를 macOS·ARM64·launchd 실제 운영 검증으로 확대하지 않는다.

### F19-4 최종 리뷰 보완 이력

이번 통합 기준 main은 e7dbe1b1ed426f4f433ac1e1ac1545e7e2cdfd8c다.
#147 병합본의 디스크 감시 테스트를 포함하고, 미병합 #146 로그 보관 테스트는 포함하지 않는다.
초기 74건을 유지하고 최종 리뷰 회귀 42건을 추가했다.

확인·보완한 항목은 모두 합성 기반의 안전성/진단 정확성 결함(P2)이다.
실제 운영 경로가 열린 P0/P1 결함으로 확대해 판단하지 않는다.

- 실패 이벤트 생성 예외 또는 잘못된 생성 결과가 최초 실패를 가리거나 그대로 남던 문제:
  원래 백업/복구 실패를 유지하고 notification 단계의 EVENT_GENERATION_FAILED를 추가한다.
  부분 이벤트 목록은 발행하지 않고 event_generation_failed=true, 전체 failed/1로 기록한다.
  이벤트 생성은 재시도하지 않으며 notification_sent/delivery_verified=false를 유지한다.
- 실행권 해제 중 KeyboardInterrupt가 결과 반환을 중단하던 문제:
  RUN_OWNERSHIP_UNKNOWN을 기존 실패와 함께 기록한다. 알 수 없는 실행권을 강제 해제하지 않는다.
- 복구 중 접수된 취소 뒤 Publication 모의 단계가 시작되던 문제:
  후처리 시작 전 취소 checkpoint를 추가해 서비스 복구 이후 새 후처리를 차단한다.
- 보관 평가 완료 이후 deadline/시간 역행 재검사 누락:
  후처리 전후 및 보관 평가 이후 동일한 전체 예산과 단조 시간 검사를 수행한다.
  협력적 합성 deadline이며 실제 OS 호출의 hard timeout으로 해석하지 않는다.
- 합성 관측 시각과 요청 기준 불일치:
  보관 평가 시각은 요청 시각 이상, 현재 합성 경과 시각 이하여야 한다.
  과거/미래 시각은 RETENTION_TIME_MISMATCH로 거부한다.
  테스트의 기존 보관 자료는 유지하면서 catalog 관측 시각만 해당 합성 실행에 맞췄다.
- 사용한 runtime/postprocessor 재입력 및 공개 모의 객체의 단계 건너뛰기/실패 후 재진입:
  실행 전 SIMULATION_REUSED로 거부하며 모의 후처리 객체도 순서와 실패 종단 상태를 강제한다.
- 출력의 최상위 키만 확인하던 문제:
  render에서 운영 검증 false 플래그, 상태/종료 코드, 단계, 중첩 서비스·이벤트 구조를 검증한다.
  변조된 운영 성공 플래그·알 수 없는 중첩 필드·모순된 합성 성공 결과는 거부한다.
- 이벤트 입력 타입·존재하지 않는 실행 ID 날짜·plist 제어문자:
  고정 오류로 거부하며 개인 경로·예외 원문을 출력하지 않는다.
  이벤트 ID는 여전히 도메인 구분 JSON 배열(run/stage/code)의 SHA-256이다.

receipt 소실만으로 재기동 금지를 기대한 초기 신규 테스트는 실제 소유권 계약과 달랐다.
기존 F19-3A는 유효한 stop_claim을 재확인할 수 있으면 해당 API를 한 번 복구한다.
이 경우와 실제 소유권을 상실해 재기동하면 안 되는 경우를 분리했다.
기존 F19-3A 코드나 기존 테스트의 안전 조건은 변경하지 않았다.

서로 다른 Registry/프로세스 사이의 배타성, 영속 실행권과 Outbox/ACK,
실제 서비스·암호화·저장·원격 검증·발송·macOS launchd는 계속 후속 범위다.
실제 비밀값이나 운영 경로를 조사하지 않았고, 운영 차단을 해제하지 않았다.

최종 검증 직전 #146도 병합되어 통합 기준을 다시 갱신했다.
최종 main은 8f567365b9bfae2bef369c262e430da3a51dd340이며
위 e7dbe1b 기준 검증은 중간 이력이다.
최종 후보에는 #146 로그 보관 87건과 #147 디스크 감시 124건을 모두 포함한다.
기존 기준 1,179건에 최종 리뷰 추가 42건을 합쳐 총 1,221건을 검증한다.
기존 F19 브랜치는 merge/rebase하지 않으며 별도 후보의 바이트와 tree로 확인한다.

### F19 최종 통합 리뷰 P2 보완: 공통 전체 deadline

유효 전체 예산은 검증된 서비스 overall과 요청 overall_seconds 중 작은 값이다.
서비스 예산은 최솟값 계산 전에 기존과 같은 유한 양수·타입·상한 계약으로 검사한다.
서비스 제어기의 begin을 공통 시작 시각으로 사용하며,
후처리의 절대 deadline은 이 시작 시각에 같은 유효 예산을 더한 값이다.
서비스 제어의 경과 시간 검사도 같은 begin과 유효 예산을 사용한다.
단계 전환이나 후처리 시작 시 시작 시각·예산·deadline을 초기화하지 않는다.

서비스 제어 완료 뒤 Publication 진입 전, 모든 모의 후처리 단계 전후,
보관 평가 전후와 최종 합성 성공 확정 전에 같은 deadline을 검사한다.
현재 시각이 deadline 이상이면 BACKUP_TIMEOUT으로 실패하며 simulated_complete를 반환하지 않는다.
전체 예산 만료나 취소 이후에도 소유권이 확인된 API 복구는 기존 독립 복구 예산으로 시도한다.
복구 성공은 백업 성공이 아니며, 복구 이후 전체 예산이 소진됐다면 후처리를 시작하지 않는다.

render는 기존 결과 필드로 확인 가능한 성공 시각 누락·중단 시간이 전체 시간보다 큰 모순을 거부한다.
결과에 포함되지 않은 deadline이나 실행 증거를 render가 독립 인증하는 것은 아니다.
이 deadline은 합성 clock과 checkpoint에 따른 협력적 제한이며 실제 OS 호출의 강제 종료 보장이 아니다.
운영 Adapter, 실제 백업·암호화·Drive·발송·launchd 실행 차단은 그대로 유지한다.

이번 수정은 기존 F19-4 116건을 유지하고 공통 예산·경계·누적 시간·복구·출력 모순 회귀 22건을 추가했다.
F19-4는 138건이며 최신 main 통합 회귀 대상은 기존 1,221건에 22건을 더한 1,243건이다.
서비스 단계의 전체 예산 만료 이벤트는 복구 이후의 단계가 아니라 실제 preflight/stop/drain/capture 단계로 기록한다.
요청 자체가 검증되지 않은 경우에는 기존처럼 실행 이벤트를 만들지 않는다.
