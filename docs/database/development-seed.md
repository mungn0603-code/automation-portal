# 개발용 데이터 시드

`developmentSeed`는 `apps/api/src/main/resources/seed/dummy-pack`에 포함한 운영 원본 CSV를 읽는다. 사업·조직·영역·사용자·역할·공휴일·템플릿·과정·처리 기록을 대상으로 한다.
일반 서버 시작 시 자동 실행하지 않는다.
과정의 할 일은 원본 템플릿과 휴일로 생성한 뒤 원본 처리 기록을 반영한다.
NLP 자료 입력과 전체 예시 데이터 삭제(N06)는 이 명령에 포함하지 않는다.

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

- 입력 원본은 백엔드 리소스 `apps/api/src/main/resources/seed/dummy-pack`의 `businesses.csv`, `org_units.csv`, `areas.csv`, `users.csv`, `user_roles.csv`, `holidays.csv`, `task_templates.csv`, `courses.csv`, `completion_logs.csv`다. 운영 제공 파일의 내용·열 형식·BOM을 변경하지 않고 복사한 파일이다.
- 기본 리소스 처리로 실행 클래스패스와 JAR에 함께 포함된다. 실행 디렉터리나 저장소 외부 경로에 의존하지 않으며 별도 Gradle 복사 설정은 사용하지 않는다. 원본 갱신 시 해당 9개 CSV도 같은 내용으로 갱신한다.
- 사업 2개·조직 4개·영역 3개·사용자 21명·역할 20행·휴일 41행을 반영한다. `lead01@example.com`의 조직 단위 1 리더와 영역 2 리더 역할을 모두 보존한다.
- 기존 사업·조직·영역은 이름 또는 코드로 찾아 원본 표시 순서·활성 상태를 맞춘다. 기존 계정은 이메일로 식별해 ID를 유지하고 원본 이름·상태·소속·영역·역할로 동기화한다.
- 원본에 없는 계정과 기존 과정·배정·할 일·처리 이력은 삭제하지 않는다. 이미 생성된 할 일의 마감은 휴일 입력만으로 재계산하지 않는다.
- 원본의 영역 리더 범위는 `user_roles.area_id`에 연결하고 담당·열람용 `user_areas`에 추가하지 않는다. 담당자는 소속 조직 범위, 열람 전용은 기존 담당자 화면 유형(`ASSIGNEE`)으로 변환한다. 원본에는 열람 전용 화면 유형 열이 없다.
- 조직 `public`을 `is_closed`로 변환하지 않는다. 기존 폐쇄 상태는 유지하고 새 조직은 기본값 false다. `public`과 영역 `delegation_enabled`는 원본에서 읽어 보존하지만 현재 DB 저장·기능 적용 대상은 아니다.
- 공휴일은 날짜·출처로 식별한다. `API`는 그대로, `수동`은 `MANUAL`로 저장한다. 원본에 없는 휴일은 삭제하지 않는다.
- 원본 템플릿 28개와 과정 20개·공동 배정을 입력한다. 장단기는 FAQ대로 양끝 포함 180일 기준으로 계산하며 원본 `length_type`은 참고값으로만 읽는다. 원본의 비활성·타 조직 과거 배정도 보존한다. 없는 이메일은 경고 후 해당 사용자만 미배정한다.
- 할 일 생성 후 원본 처리 기록 119행을 시각순으로 반영한다. `C-0017~1 / T1-15 / cycle_no=0`의 `2026-09-22T12:04:00+09:00` 취소 1건만 `user09@example.com` → `admin01@example.com`으로 매핑한다. 초기 레퍼런스의 본인 취소 시나리오를 FAQ 22번에 맞추기 위한 것으로, 해당 종료 조직에 원본 리더가 없어 관리자를 사용한다. 매핑은 실행 안내에 표시한다. 원본 CSV·두 완료의 처리자·모든 처리 시각·메모는 유지하며 완료 → 취소 → 재완료 3건을 모두 입력한다. 일반 DB 제약과 API 권한은 변경하지 않는다.
- 처리 기록은 원본 행의 고정 requestId로 중복을 방지한다. 기존 외부 키의 과정은 건너뛰므로 템플릿·휴일 변경이 기존 업무를 재생성하지 않는다. 완전히 동일한 시작 상태가 필요하면 개발 DB를 비우고 입력한다.
- 원본 템플릿의 태그·연결 문서는 현재 DB 연결 기능 미지원으로 원본 CSV에 보존하며 실행 시 안내한다.
- 전체 입력은 단일 트랜잭션이다. 중간 실패 시 이번 변경을 롤백한다. 재실행 시 계정·목록은 중복 생성하지 않고 휴일도 날짜·출처별 한 행을 유지한다.
- 프로그램 인자는 받지 않는다. 기존 최소 시드 사용자는 재실행 후 원본 이름·권한으로 변경되므로 다시 로그인한다.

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

## 로컬 개발 DB를 원본 데이터로 다시 준비

API 서버를 중지하고 저장소 루트에서 아래 명령을 실행한다. 현재 Compose DB의 `public` 스키마와 그 안의 기존 데이터·Flyway 이력을 모두 제거한다. DB 컨테이너와 데이터 폴더는 유지한다.

```sh
docker compose up -d db
docker compose exec db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public;"'
```

이후 IntelliJ의 `개발용 데이터 입력` 설정(`DevelopmentSeedCommand`)을 실행한다. Flyway가 V1~V5를 적용한 뒤 원본 시드를 입력한다. 정상 종료 후 API 서버를 실행하고 다시 로그인한다.
입력 전용 명령은 DB 초기화를 수행하지 않는다. 실제 DB 입력 성공 여부는 실행 로그와 조회 결과로 별도 확인한다.

### 영역 리더 지정 영역 분리 (V5)

영역 리더는 `user_roles.area_id`를 사용한다. 원본 `user_roles.csv`의 영역 범위를 직접 저장하고 `users.csv`의 담당 영역과 합치지 않는다.
V5는 원본에서 확인된 lead01@example.com의 영역 리더 역할만 이름이 정확히 `영역 2`인 영역에 연결한다.
다른 기존 영역 리더가 있으면 지정 영역을 추정하지 않고 마이그레이션을 중단한다. 해당 DB의 실제 역할 지정 근거를 확인해 명시적인 이관을 준비해야 한다.
기존 `user_areas`는 V5에서 일괄 삭제하지 않는다. 개발 시드를 재실행하면 원본 계정의 사용자 영역과 역할 영역을 각각 동기화한다.
