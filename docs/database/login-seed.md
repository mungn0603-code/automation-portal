# 로그인 테스트용 최소 데이터

조직 2개·영역 1개·사용자 6종과 사용자 영역·역할 연결만 입력한다.
전체 예시 데이터 입력·삭제(N06), 성능시험용 대용량 데이터 생성은 별도 작업이다.

## IntelliJ에서 실행

1. Run → Edit Configurations에서 기존 서버 실행 설정을 복제한다.
2. Main class를 `com.team1.portal.domain.auth.seed.LoginSeedCommand`로 바꾼다.
3. Environment variables에 아래 DB 설정을 유지하고 실행한다. 프로그램 인자는 비워 둔다.

| 환경변수 | 값 |
| --- | --- |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/automation_portal_dev` (로컬 개발 DB 기준) |
| `SPRING_DATASOURCE_USERNAME` | 실제 DB 접속 계정 |
| `SPRING_DATASOURCE_PASSWORD` | 해당 계정의 비밀번호 |

환경변수는 실행 설정별로 확인한다. URL 값은 따옴표 없이 `jdbc:postgresql://`로 시작해야 한다.
비밀번호를 문서나 공유 실행 설정에 저장하지 않는다.

## 터미널에서 실행

IntelliJ 실행 설정의 환경변수는 터미널에 자동 전달되지 않는다.
같은 DB 환경변수 3개를 터미널에 설정한 뒤 `apps/api`에서 실행한다.

### macOS (zsh)

```bash
export SPRING_DATASOURCE_URL='jdbc:postgresql://localhost:5432/automation_portal_dev'
export SPRING_DATASOURCE_USERNAME='실제 DB 계정명'

# macOS 기본 zsh: 비밀번호를 화면에 표시하지 않고 입력
read -s 'SPRING_DATASOURCE_PASSWORD?DB 비밀번호: '
echo
export SPRING_DATASOURCE_PASSWORD

bash ./gradlew loginSeed
```

### Windows (PowerShell)

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://localhost:5432/automation_portal_dev'
$env:SPRING_DATASOURCE_USERNAME = '실제 DB 계정명'

# 비밀번호를 화면에 표시하지 않고 입력
$seedDbPassword = Read-Host 'DB 비밀번호' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $seedDbPassword).Password
Remove-Variable seedDbPassword

.\gradlew.bat loginSeed
```

DB 컨테이너의 환경변수나 `.env` 파일은 로컬 Java 실행에 자동 전달되지 않는다.
위 명령의 계정명은 실제 값으로 바꾼다.

## 입력 범위와 확인

웹 서버 없이 입력 후 종료한다. 일반 서버 시작 시에는 자동 입력하지 않는다.
기존 조직·영역·사용자는 재사용하고 덮어쓰지 않으며, 재실행해도 중복 생성하지 않는다.
이 명령은 `seed_records`에 생성 ID를 기록하지 않고, 삭제 기능도 제공하지 않는다.
전체 시드 작업에서 이 데이터와 충돌하지 않도록 재사용·식별 방식을 함께 정한다.

Docker Desktop의 PostgreSQL 컨테이너 Exec에서 접속한다.

```sh
psql -U "$POSTGRES_USER" -d automation_portal_dev
```

```sql
SELECT u.email, u.name, u.status, o.name AS organization,
       r.role, r.scope_type, r.leader_type, r.viewer_target_role
FROM users u
LEFT JOIN org_units o ON o.id = u.org_unit_id
LEFT JOIN user_roles r ON r.user_id = u.id
ORDER BY u.email;
```

첫 입력은 조직 2·영역 1·사용자 6개, 재실행은 모두 0개 신규 생성이 기준이다.
기존 데이터를 재사용하면 첫 입력에서도 생성 수가 적을 수 있다. `psql` 종료는 `\q`다.

## 실행 확인 (2026-11-03)

로컬 PostgreSQL 17.11의 `automation_portal_dev`에서 다음을 확인했다.

- IntelliJ 실행 로그에서 조직 2·영역 1·사용자 6개 신규 생성과 종료 코드 0 확인.
- DB 조회에서 사용자 6명의 상태·조직·역할·리더 유형·열람 대상이 정의와 일치.
- 같은 설정의 재실행에서 신규 생성 수가 모두 0개인 것을 실행자가 확인.

터미널의 Gradle 실행은 DB URL 설정 오류로 실패했으며, 성공을 확인한 방식은 IntelliJ 실행이다.
