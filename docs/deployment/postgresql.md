# PostgreSQL 17 개발 환경

현재 Compose는 PostgreSQL 서비스 `db`만 실행합니다. React, Spring Boot,
NLP, Flyway 전용 서비스와 업무 테이블 생성 SQL은 포함하지 않습니다.

## 1. 환경변수 준비

프로젝트 루트에서 실행합니다. `.env`가 이미 있으면 복사하거나 덮어쓰지 말고
필요한 항목만 확인합니다. 실제 비밀번호를 채팅, 실행 결과, Git에 포함하지 않습니다.

Windows PowerShell에서 `.env`가 **없을 때만** 다음으로 예시 파일을 복사하고
암호학적 난수 비밀번호를 생성할 수 있습니다. 비밀번호는 화면에 출력하지 않습니다.

```powershell
if (Test-Path -LiteralPath .env) { throw '.env가 이미 있습니다. 기존 값을 유지하세요.' }
$example = [System.IO.File]::ReadAllText((Join-Path (Get-Location) '.env.example'))
$passwordBytes = New-Object byte[] 32
$random = [System.Security.Cryptography.RandomNumberGenerator]::Create()
try { $random.GetBytes($passwordBytes) } finally { $random.Dispose() }
$dbPassword = [BitConverter]::ToString($passwordBytes).Replace('-', '').ToLowerInvariant()
$envText = $example.Replace('POSTGRES_PASSWORD=', 'POSTGRES_PASSWORD=' + $dbPassword)
$envPath = Join-Path (Get-Location) '.env'
$envBytes = [System.Text.UTF8Encoding]::new($false).GetBytes($envText)
$envStream = [System.IO.File]::Open($envPath, [System.IO.FileMode]::CreateNew)
try { $envStream.Write($envBytes, 0, $envBytes.Length) } finally { $envStream.Dispose() }
Remove-Variable dbPassword,envText,example,envBytes,passwordBytes
git check-ignore .env
```

이미 `.env`가 준비돼 있다면 위 코드를 다시 실행하지 않습니다. Spring Boot에 전달할
비밀번호는 로컬 `.env`를 안전하게 확인해 사용하고 로그나 공유 문서에 복사하지 않습니다.

| 변수 | 용도 | 기본값/조건 |
| --- | --- | --- |
| `POSTGRES_DB` | 최초 생성할 DB | `automation_portal_dev` |
| `POSTGRES_USER` | 최초 생성할 DB 계정 | `automation_portal` |
| `POSTGRES_PASSWORD` | DB 비밀번호 | 필수, 빈 값 불가 |
| `POSTGRES_DATA_DIR` | 호스트 데이터 폴더 | 필수, 예시는 `./infra/runtime/postgres` |

쉘에 같은 이름의 환경변수가 있으면 `.env`보다 우선할 수 있으므로 충돌을 확인합니다.
`.env`를 Spring Boot가 자동으로 읽는 것은 아닙니다. 로컬 IDE나 실행 환경에서
백엔드가 사용하는 설정 이름에 맞춰 명시적으로 전달해야 합니다.

## 2. 데이터 경로

공식 `postgres:17`의 데이터 경로 `/var/lib/postgresql/data`에 바인드 마운트합니다.
PostgreSQL 18 이상용 경로와 혼동하지 않습니다. `platform`을 고정하지 않아 공식
이미지의 호스트 아키텍처에 맞는 AMD64/ARM64 변형을 사용합니다.

- Windows Docker Desktop에서 실행: 예시 상대 경로 또는 `C:/...` 경로를 사용합니다.
- WSL Ubuntu에서 실행: `/home/<사용자>/...` 같은 Linux 파일시스템 경로를 권장합니다.
- Mac/Colima에서 실행: `/Users/<사용자>/...`의 일반 폴더를 사용하고 Colima의
  쓰기 가능한 공유 경로인지 확인합니다. 실제 Mac 실행은 별도 검증이 필요합니다.
- Windows와 WSL을 오갈 때 경로 표현을 그대로 재사용하지 말고 어느 쉘에서
  Compose를 실행하는지 먼저 확인합니다.
- `./infra/runtime/postgres`는 기존 `.gitignore`로 제외됩니다. 다른 저장소 내부
  경로를 선택했다면 `git check-ignore <경로>/PG_VERSION`으로 제외 여부를 확인합니다.
- 기존 PostgreSQL 데이터가 있는 폴더는 임의로 지우거나 다른 메이저 버전으로 열지 않습니다.

## 3. 실행과 상태 확인

```powershell
docker compose config --quiet
docker compose up -d db
docker compose ps db
docker compose exec -T db pg_isready -h 127.0.0.1 -p 5432 -U automation_portal -d automation_portal_dev
```

`config --quiet`는 설정을 검사하되 해석된 비밀번호를 출력하지 않습니다.
일반 `docker compose config`, `config --environment`, 전체 컨테이너 inspect 결과는
비밀번호가 보일 수 있으므로 공유하지 않습니다.

상태가 `healthy`인지 확인합니다. Healthcheck는 접속 준비 확인이며, 실제 비밀번호
인증 성공이나 Flyway 완료를 의미하지 않습니다. 5432 포트를 다른 프로그램이 사용하면
임의로 그 프로그램을 종료하거나 설정을 바꾸지 말고 충돌을 먼저 확인합니다.

### 실제 비밀번호 인증 확인

컨테이너의 서비스 주소 `db`로 TCP 접속합니다. 내부 `127.0.0.1`은 기본 설정에서
trust 인증일 수 있어 비밀번호 확인 용도로 사용하지 않습니다. 비밀번호는 출력하지 않습니다.

```powershell
'SELECT current_database(), current_user;' | docker compose exec -T db sh -c 'export PGPASSWORD=$POSTGRES_PASSWORD; exec psql -h db -p 5432 -U automation_portal -d automation_portal_dev -v ON_ERROR_STOP=1'
```

호스트에 `psql`이 설치돼 있다면 아래 명령은 Windows의 공개 포트까지 포함해 검증합니다.
비밀번호는 프롬프트에 입력합니다.

```powershell
psql -h localhost -p 5432 -U automation_portal -d automation_portal_dev -W -c "SELECT current_database(), current_user;"
```

## 4. 종료와 재시작

```powershell
docker compose stop db
docker compose up -d db
```

`stop`은 데이터를 유지하면서 서비스를 종료합니다. `restart: unless-stopped`는
Docker가 실행 중일 때 적용되며, 수동 중지한 서비스를 자동으로 다시 켜지는 않습니다.
Mac 재부팅 후 Colima가 실행되는지는 별도로 구성·검증해야 합니다.

## 5. 컨테이너 재생성 검증

기존 저장 폴더와 바인드 마운트가 맞는지 확인한 후, PostgreSQL 내장 Large Object에
검증값을 저장하고 컨테이너 재생성 전후로 같은 값이 조회되는지 확인할 수 있습니다.
업무 테이블이나 Flyway 파일을 만들지 않습니다. 검증용 객체의 OID와 결과를 기록하며
객체 삭제도 별도 승인 없이 수행하지 않습니다.

컨테이너 재생성은 잠시 DB 연결을 끊으므로 팀원이 사용 중이면 먼저 조율합니다.
`docker compose up -d --force-recreate db`는 같은 바인드 경로를 유지한 상태에서만
실행합니다. 데이터 폴더 삭제나 볼륨 삭제 옵션은 사용하지 않습니다.

## 6. Spring Boot 연결

| 실행 위치 | JDBC URL |
| --- | --- |
| 로컬 PC의 Spring Boot | `jdbc:postgresql://localhost:5432/automation_portal_dev` |
| 추후 같은 Compose의 Spring Boot | `jdbc:postgresql://db:5432/automation_portal_dev` |

계정은 `automation_portal`, 비밀번호는 로컬 `.env`의 값입니다. 백엔드가 Spring 표준 변수를
사용한다면 `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`로 전달합니다. 최종 이름은 백엔드 설정과 맞춥니다.

추후 Spring Boot 서비스에 `depends_on: db: condition: service_healthy` 구조를
적용하고, Flyway는 Spring Boot 시작 과정에서 실행합니다. 현재는 DB만 있으므로
이 의존 설정이나 별도 마이그레이션 서비스를 추가하지 않습니다.

빈 데이터 폴더의 최초 실행에서만 공식 이미지가 DB와 계정을 초기화합니다.
이미 초기화된 폴더를 유지한 채 `.env` 비밀번호나 DB 이름을 바꾸어도 기존 DB의 값이
자동 변경되지는 않습니다. 재초기화를 위해 데이터를 지우지 말고 변경 절차를 협의합니다.

`POSTGRES_USER`로 생성하는 계정은 개발용 초기 관리자 권한을 갖습니다.
운영용 최소 권한 계정과 Flyway 권한 분리는 백엔드와 추후 협의합니다.

## 7. 백엔드 담당자에게 전달할 실행 설정

백엔드가 Spring 표준 환경변수를 사용한다면 로컬 IDE의 실행 환경에 다음을 설정합니다.
소스나 `application.yml`에 실제 비밀번호를 고정하지 않습니다.

| 변수 | 로컬 Spring Boot | 추후 같은 Compose의 Spring Boot |
| --- | --- | --- |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/automation_portal_dev` | `jdbc:postgresql://db:5432/automation_portal_dev` |
| `SPRING_DATASOURCE_USERNAME` | `automation_portal` | `automation_portal` |
| `SPRING_DATASOURCE_PASSWORD` | 로컬 `.env`의 `POSTGRES_PASSWORD` 값 | Compose에서 `${POSTGRES_PASSWORD}`로 명시 전달 |

환경변수 이름은 백엔드의 실제 설정과 맞춥니다. `.env`는 Compose 치환용이며
로컬 Spring Boot에 자동 전달되지 않습니다. 비밀번호는 승인된 로컬 설정/보안 경로로
전달하고 PR·채팅·스크린샷에 붙이지 않습니다. Flyway, 실행 프로필, DB 접속 SQL 시험은
백엔드 담당자 범위이며 이 인프라 작업에서 중복 구현하지 않습니다.

DB 스키마 자동 생성 방식이나 테스트 데이터 자동 삽입을 추가하지 않습니다.
이미 데이터가 있는 DB의 초기화·계정 변경은 별도 협의합니다.

백업과 원본을 건드리지 않는 격리 복원 절차는
[백업·복원 실행서](../runbooks/postgresql-backup-restore.md)를 참고합니다.
최신 업무·권한 해석은 [10월 29일 질의응답 정리](../requirements/qa-2026-10-29.md)를 따릅니다.
