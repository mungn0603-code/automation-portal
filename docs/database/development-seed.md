# 개발용 데이터 시드

`developmentSeed` 한 번으로 사업 → 조직·영역 → 사용자·역할을 입력한다.
일반 서버 시작 시 자동 실행하지 않으며, 기존 데이터는 덮어쓰지 않는다.
전체 예시 데이터 입력·삭제(N06), 과정·템플릿·할 일·공휴일 입력은 아직 별도 구현 대상이다.

## IntelliJ에서 실행

1. Run → Edit Configurations에서 기존 서버 실행 설정을 복제한다.
2. Main class를 `com.team1.portal.global.seed.DevelopmentSeedCommand`로 바꾼다.
3. Environment variables에 아래 DB 설정을 유지한다. 작업 디렉터리는 저장소 루트 또는 `apps/api`, 프로그램 인자는 비워 둔다.
4. 실행 후 종료 코드 0과 신규 생성 개수를 확인한다.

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

bash ./gradlew developmentSeed
```

### Windows (PowerShell)

```powershell
$env:SPRING_DATASOURCE_URL = 'jdbc:postgresql://localhost:5432/automation_portal_dev'
$env:SPRING_DATASOURCE_USERNAME = '실제 DB 계정명'

# 비밀번호를 화면에 표시하지 않고 입력
$seedDbPassword = Read-Host 'DB 비밀번호' -AsSecureString
$env:SPRING_DATASOURCE_PASSWORD = [System.Net.NetworkCredential]::new('', $seedDbPassword).Password
Remove-Variable seedDbPassword

.\gradlew.bat developmentSeed
```

DB 컨테이너의 환경변수나 `.env` 파일은 로컬 Java 실행에 자동 전달되지 않는다.
위 명령의 계정명은 실제 값으로 바꾼다.

## 입력 범위와 재실행

- 모든 입력 데이터는 `apps/api/src/main/resources/seed/development/`의 businesses.csv·org-units.csv·areas.csv·users.csv를 사용한다. 실행 위치와 무관하게 클래스패스에서 읽는다.
- 사업 값은 운영 제공 목록을 옮겼고, 조직·영역·사용자·역할은 기존 최소 시드와 같은 값이다. 운영 더미팩 전체를 입력하는 명령은 아니다.
- 모든 CSV와 조직·영역 참조·역할을 검증한 후 입력을 한 트랜잭션으로 실행한다. 뒤 단계가 실패하면 이번 실행에서 입력한 앞 단계 데이터도 롤백한다.
- 사업 이름이 이미 있으면 정렬·활성 상태를 변경하지 않는다. 기존 조직·영역·사용자도 재사용하고 덮어쓰지 않는다.
- 빈 DB 최초 실행은 사업 2·조직 2·영역 1·사용자 6개 신규 생성, 재실행은 모두 0개가 기준이다.
- 이전 로그인 시드만 실행한 DB에서는 사업 2개만 추가된다. 기존 사업도 있으면 신규 생성 수는 더 적다.
- CSV별 고정 헤더와 UTF-8 BOM을 지원한다. 사업 active와 영역 allowCrossAreaView는 Y/N, 사용자 상태·역할은 enum 코드다. 여러 영역 코드는 세미콜론으로 구분한다. 따옴표·쉼표·줄바꿈을 포함한 필드는 거부한다.
- 프로그램 인자는 받지 않는다. 데이터 수정은 개발용 CSV에서 하고 기존 DB 값은 재실행으로 덮어쓰지 않는다.
- `seed_records`에 생성 ID를 기록하거나 데이터를 삭제하는 기능은 아직 없다. 시드 명령을 동시에 실행하지 않는다.
- 실행 진입점은 `DevelopmentSeedCommand`와 Gradle `developmentSeed`뿐이다. 기존 로그인 전용 명령·프로필은 제거했다. 내부 입력 서비스도 `global.seed`에 모았다.

## 입력 후 확인

서버를 실행하고 관리자로 로그인한 뒤 사업·조직·영역 선택 목록을 조회한다.

```text
GET /api/options/businesses
GET /api/options/org-units?businessId=실제사업ID
GET /api/options/areas?businessId=실제사업ID
```

사업 ID는 응답에서 확인하며 고정값을 가정하지 않는다.

## 로그인 데이터 조회 확인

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

`psql` 종료는 `\q`다.

## 이전 로그인 시드 검증 기록 (2026-11-03)

아래는 통합 이전 로그인 시드의 결과이며 통합 명령의 실제 DB 실행 결과가 아니다.
로컬 PostgreSQL 17.11의 `automation_portal_dev`에서 다음을 확인했다.

- IntelliJ 실행 로그에서 조직 2·영역 1·사용자 6개 신규 생성과 종료 코드 0 확인.
- DB 조회에서 사용자 6명의 상태·조직·역할·리더 유형·열람 대상이 정의와 일치.
- 같은 설정의 재실행에서 신규 생성 수가 모두 0개인 것을 실행자가 확인.

터미널의 Gradle 실행은 DB URL 설정 오류로 실패했으며, 성공을 확인한 방식은 IntelliJ 실행이다.
