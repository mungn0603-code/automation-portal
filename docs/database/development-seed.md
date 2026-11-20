# 개발용 데이터 입력

`developmentSeed`는 서버 시작과 분리된 일회성 명령이다. 입력 후 종료하며 시드 일괄 삭제는 지원하지 않는다.
처음 실행할 때 Flyway 마이그레이션이 먼저 적용된다.

## 1. 실행

DB 실행과 macOS·Windows 환경변수 설정은 [백엔드 실행 안내](../development/backend-local.md#4-백엔드-실행)를 따른다.
필수값은 `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`이며 IDE·터미널에 직접 전달한다. `.env`만으로 로컬 Java에 적용되지 않는다.

| 방법 | 실행 |
| --- | --- |
| IntelliJ | 서버 실행 설정 복제 → Main class `com.team1.portal.global.seed.DevelopmentSeedCommand`, 프로그램 인자 없음 |
| macOS·Linux (`apps/api`에서) | `bash ./gradlew developmentSeed` |
| Windows PowerShell (`apps/api`에서) | `.\gradlew.bat developmentSeed` |

종료 코드 0과 `개발 데이터 입력: ...`, `템플릿 ... 과정 ... 할 일 ... 처리 이력 ...` 로그를 확인한다.
시드가 성공한 뒤 일반 `PortalApplication` 서버를 실행한다. 실제 비밀번호는 문서·공유 실행 설정에 저장하지 않는다.

## 2. 입력 범위

원본은 백엔드 리소스 [seed/dummy-pack](../../apps/api/src/main/resources/seed/dummy-pack/)의 CSV 13개다.
클래스패스·JAR에 포함되므로 작업 디렉터리나 저장소 외부 자료에 의존하지 않는다. 원본 갱신 시 이 복사본도 함께 맞춘다.

| 데이터 | 원본 행 수 | 처리 |
| --- | --- | --- |
| 사업 / 조직 / 영역 | 2 / 4 / 3 | 이름·코드로 기존 행을 찾고 표시 순서·활성·영역 설정 동기화 |
| 사용자 / 역할 | 21 / 20 | 이메일로 ID 유지, 이름·상태·조직·담당 영역·복수 역할 동기화 |
| 공휴일 | 41 | 날짜·출처로 추가/이름 갱신. API 유지, 수동은 MANUAL로 변환 |
| 템플릿 / 과정 | 28 / 20 | 템플릿 반영, 없는 외부 키의 과정·배정·할 일 생성 |
| 처리 기록 | 119 | 원본 시각순으로 반영, 고정 requestId로 중복 방지 |
| 의도 / 예시 질문 | 16 / 128 | 의도 키·예시 원문으로 기존 ID 유지, Q&A·문서·화면 대상과 사업 연결 반영 |
| 문서 / Q&A | 5 / 14 | 제목·Q&A 키로 ID 유지, 출처·쪽수·공개 사업 연결. 파일 문서는 최초 PENDING |

원본 파일은 businesses / org_units / areas / users / user_roles / holidays / task_templates / courses / completion_logs / documents / qa / intents / intent_examples.csv다.
전체 입력은 한 트랜잭션이며 중간 실패 시 이번 변경을 롤백한다. DB가 이미 채워져 있으면 신규 생성 수는 표의 원본 행 수와 다르다.

문서는 메타데이터만 입력한다. PDF 업로드·NLP 색인은 수행하지 않는다. 운영 원본 PDF는 저장소의 `seed/dummy-pack/08_문서/`에 있다. NLP의 개발용 자동 색인은 제목을 ID로 사용하므로, Spring의 문서 검색에는 DB 문서 ID로 별도 색인하고 실제 성공 후 READY로 전환해야 한다. Q&A는 NLP가 읽는 원본 `qa_key`와 연결되어 문서 색인 전에도 허용 목록에 포함된다.

## 3. 재실행 시 주의

- NLP 원본 반영은 관리 API와 같은 전체 지식 판을 잠근 뒤 진행한다. 문서·Q&A·의도·예시·공개 사업이 실제로 바뀌면 전체 revision을 실행당 한 번 증가시키며, 같은 내용의 재실행은 판과 판 변경 시각을 유지한다. 시드 실행 전 열어 둔 관리 화면은 다시 조회한 뒤 저장한다. 지식 변경 시 전송 대기도 함께 저장한다. 시드 명령에서는 NLP를 호출하지 않고 다음 일반 서버 실행에서 반영한다.

- 원본 의도의 이름·대상·공개 사업·활성 상태를 반영하고 예시 질문을 추가한다. 기존에 추가한 의도·예시는 삭제하지 않는다.
- 원본 Q&A와 문서 종류·시행일·파일·URL·공개 사업을 동기화한다. 같은 파일은 색인 상태를 유지하고, 파일·URL·출처 종류가 바뀌면 판을 올려 FILE은 PENDING, LINK는 UNSUPPORTED로 전환한다. 시행일·Q&A 출처·쪽수의 빈 값은 null로 저장한다.
- 원본 계정·목록·템플릿을 동기화한다. 수동으로 바꾼 사용자 이름·권한과 템플릿 내용·오프셋이 원본 값으로 돌아갈 수 있다. 재실행 후 다시 로그인한다.
- 원본에 없는 계정·휴일과 기존 과정·배정·업무·처리 이력은 삭제하지 않는다. 같은 외부 키의 과정은 건너뛴다.
- 기존 업무는 템플릿·휴일 반영만으로 재생성·재계산하지 않는다. 수정한 기존 과정을 원본 상태로 되돌리는 명령이 아니다.
- 영역 리더는 user_roles.area_id, 담당·열람 영역은 user_areas로 분리한다. `lead01@example.com`의 조직 단위 1 + 영역 2 리더 역할을 유지한다.
- 조직 public을 is_closed로 변환하지 않는다. 기존 폐쇄 상태는 유지하며 신규 조직은 미폐쇄다. 원본 public·delegation_enabled는 현재 기능에 적용하지 않는다.
- 장단기는 양끝 포함 180일 기준으로 계산하며 원본 length_type은 참고값이다. 비활성·타 조직의 과거 배정은 보존하고 없는 이메일만 경고 후 제외한다.
- 원본 CSV의 태그·문서는 시드에서 자동 연결하지 않는다. 필요한 연결은 템플릿 등록·수정 API에서 지정한다. PDF 4개는 시드 자원으로 포함하며 일반 서버가 DB 문서 ID로 색인한다. 공유 시드 PDF 자체는 문서 삭제로 제거하지 않는다.

### 원본 취소 기록 1건의 처리자 매핑

`C-0017~1 / T1-15 / cycle_no=0`, `2026-09-22T12:04:00+09:00`의 취소 처리자만
user09@example.com에서 admin01@example.com으로 매핑한다. 담당자 본인 취소를 허용하지 않는 FAQ 22번에 맞추며 해당 조직의 원본 리더가 없어 관리자를 사용한다.
원본 CSV·완료 처리자·모든 시각·메모는 바꾸지 않고 완료→취소→재완료를 모두 입력한다. 일반 API 권한도 변경하지 않는다.

## 4. 입력 후 확인

[Swagger 로그인](../development/backend-local.md#5-swagger에서-로그인-확인) 후 관리자로 선택 목록을 조회한다. 사업 ID는 응답값을 사용한다.

```text
GET /api/options/businesses
GET /api/options/org-units?businessId=실제사업ID
GET /api/options/areas?businessId=실제사업ID
GET /api/admin/courses?businessId=실제사업ID
```

DB에서 확인하려면 저장소 루트에서 접속한다.

```sh
docker compose exec db sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
```

```sql
SELECT u.email, u.name, u.status, o.name AS organization,
       r.role, r.scope_type, r.leader_type, r.area_id, r.viewer_target_role
FROM users u
LEFT JOIN org_units o ON o.id = u.org_unit_id
LEFT JOIN user_roles r ON r.user_id = u.id
ORDER BY u.email, r.id;
```

`\q`로 종료한다. 시드 생성 수와 실제 조회 결과를 함께 확인한다.

## 5. 본인 로컬 DB를 원본 상태로 초기화

**현재 Compose DB의 public 스키마·모든 데이터·Flyway 이력을 삭제한다.** 초기화해도 되는 본인 개발 DB에서만 사용한다.
보존할 데이터가 있으면 [백업·복구](../runbooks/postgresql-backup-restore.md)를 먼저 진행하고 API 서버를 중지한다.

저장소 루트에서 실행한다. 컨테이너와 데이터 폴더는 유지한다.

```sh
docker compose up -d db
docker compose exec db sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "DROP SCHEMA public CASCADE; CREATE SCHEMA public;"'
```

이후 1절의 시드를 실행하면 최신 Flyway 마이그레이션과 원본 데이터가 다시 입력된다. 성공 후 서버를 시작하고 재로그인한다.
시드 명령 자체는 DB를 초기화하지 않는다. V2/V5 이관 실패는 [기존 DB 확인](v2-migration.md)을 참고한다.

## 성능 측정용 데이터

성능 검증용 데이터는 별도 PostgreSQL 테스트 DB를 연결하고 `apps/api`에서 `./gradlew performanceSeed`로 생성합니다. 전용 사업 한 곳에 과정 300개와 업무 20,000개를 저장하고 사업 ID를 출력합니다. 같은 DB에서 다시 실행하면 건수를 확인하고 중복 생성 없이 종료합니다. 시험 로그인 계정은 `perf-admin@example.com`, `perf-leader@example.com`, `perf-assignee@example.com`입니다.

### 주요 API 부하 측정

성능 시드를 넣은 PostgreSQL에 Spring 서버를 연결하고 시험 로그인 모드로 기동합니다. 서버와 같은 시험 비밀번호를 로컬 셸의 `TEST_LOGIN_PASSWORD` 환경변수에 설정합니다. 기본 로그인 Origin은 `http://localhost:8080`입니다. 서버에서 다른 Origin을 허용했다면 `--origin`에 해당 값을 지정합니다.

저장소 루트에서 성능 시드의 사업 ID를 전달해 실행합니다.

```sh
python3 -B tests/performance/measure_api.py --business-id 1 --output /tmp/ax-performance.json
```

관리자 과정 목록, 담당자 업무 목록·홈, 리더 홈을 API별로 따로 측정합니다. 기본 동시 요청 수는 8이며 API별 준비 요청 10건과 측정 요청 100건을 보냅니다. 로그인과 시드 건수 확인은 측정에서 제외하고 TCP 연결부터 응답 본문을 모두 읽기까지 측정합니다. 준비·측정 중 오류가 있거나 p95가 500ms를 넘으면 실패로 표시합니다.

결과 JSON에는 API별 p95와 오류 건수, 요청 조건, 측정 스크립트 체크아웃의 Git 커밋이 들어갑니다. 서버를 별도 체크아웃에서 기동했다면 제출 결과에 서버 커밋을 함께 기록합니다.
