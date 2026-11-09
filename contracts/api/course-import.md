# 과정 CSV 가져오기 API 계약

상태: CSV 미리보기 업로드·작업/행/누락 과정 조회·미리보기 취소 API 구현. 실제 적용 API는 아직 제공하지 않는다.
관리자 과정 등록·조회와 개발 시드 명령은 별도 기능이며 CSV 업로드 구현 완료를 의미하지 않는다.
V9에서 미리보기 작업·행의 JSON 스냅샷과 작업 version·적용/취소 결과를 보존할 저장 기반을 추가했다.
업로드용 파서는 UTF-8/BOM·헤더명·따옴표·레코드·파일/행 한도를 검사한다.
행 값 검증기는 필수값·길이·선택 사업 이름·날짜·정원·장단기와 파일 내 중복 외부 키를 검사하며, 오류와 경고를 행별로 모은다.
내부 미리보기 서비스는 과정·조직·담당자를 DB와 대조해 ADDED/CHANGED/UNCHANGED/ERROR를 판정하고 변경 전후 값·경고·누락 과정을 반환한다.
열 생략·빈 값과 종료·보관 과정 제한을 구분하며 과정·배정·할 일을 변경하지 않는다.
업로드는 작업·행을 한 트랜잭션에 저장하며 조회는 저장된 당시 결과를 반환한다.
현재 저장하는 내부 검증 스냅샷(schemaVersion=2)은 원래 헤더·사업과 모든 행의 비교 대상 과정 버전,
대상 비대체 업무의 상태·버전·참조 템플릿, 활성 템플릿 집합·버전·개정 번호, 휴일 날짜 및 영역 코드·활성 상태를 보존한다.
행별 정규화 입력에는 목적지 조직과 생략 열 유지까지 반영한 배정을, 공개 행 결과에는 변경 전후 값·오류·경고를 별도로 보존한다.
내부 재검사는 저장된 입력으로 현재 미리보기를 다시 구성하고, 모든 대상 과정을 ID 순으로 잠근 뒤
업무를 잠가 스냅샷·정규화 입력·공개 행 판정·경고를 대조한다. UNCHANGED 행도 검사하고 달라지면 409로 거부한다.
누락 과정은 적용 대상이 아니므로 저장된 과거 안내를 유지한다.
실제 적용 API·변경 저장·재전송·감사 연결은 아직 제공하지 않는다.
이전 schemaVersion=1 작업은 적용 기준이 부족하므로 실제 적용을 지원할 때 새 파일 미리보기가 필요하다.
신규 생성과 공통 계산을 사용하는 내부 재계산 서비스는 미완료 갱신·대체·생성과 완료 불일치 저장까지 연결했다.
이 서비스는 기존 변경 트랜잭션을 필수로 요구하며 CSV 업로드·실제 적용 HTTP에는 아직 연결하지 않았다.
현재 canApply는 PREVIEW이고 행 오류가 없는지를 나타내며 실제 적용 API 제공을 뜻하지 않는다.

인증·ID·공통 오류는 [과정 API](courses-and-templates.md)와 [공통 오류](errors.md),
일정 변경·재계산 결과는 [일정 API](schedule-and-home.md)를 따른다.

## 1. 권한과 경로

모든 경로는 활성 ADMIN 역할만 허용한다. 생성한 관리자 외의 관리자도 조회·적용·취소할 수 있다.
변경 요청에는 기존 Origin 검사를 적용하며 실제 처리자는 서버에서 결정한다.

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| POST | `/api/admin/courses/import?dryRun=true` | 파일 검증·미리보기 저장. 과정·배정·할 일은 변경하지 않음 |
| GET | `/api/admin/imports/{jobId}` | 미리보기 요약·적용 결과 조회 |
| GET | `/api/admin/imports/{jobId}/rows?page=0&size=20` | 파일 행별 판정·사유 조회 |
| GET | `/api/admin/imports/{jobId}/missing-courses?page=0&size=20` | 이번 파일에 없는 기존 과정 조회 |
| POST | `/api/admin/imports/{jobId}/apply` | 저장된 미리보기 전체 적용 |
| POST | `/api/admin/imports/{jobId}/cancel` | 미적용 작업 취소 |

현재 POST 미리보기·cancel과 GET 3종을 제공한다. apply 경로는 후속 구현 계약이다.

이 문서의 jobId는 과정 가져오기 작업이다. 다른 종류의 작업에 이 계약을 적용하지 않는다.
dryRun은 필수 true이며 생략·false는 400이다. 업로드와 동시에 실제 적용하는 경로는 제공하지 않는다.

## 2. CSV 입력

POST는 multipart/form-data의 `businessId`와 `file`을 필수로 받는다. 한 파일은 하나의 사업만 대상으로 한다.
사업은 활성 ID여야 하며 파일의 business 이름이 선택한 사업과 다르면 해당 행 오류다.
파일은 UTF-8(BOM 허용), 최대 10MiB·데이터 10,000행이며 헤더만 있거나 빈 레코드를 제외한 데이터 행이 없으면 400이다.
LF·CRLF, 따옴표 안 쉼표·줄바꿈·따옴표 이스케이프를 지원한다. 완전히 빈 레코드는 무시한다.
행 번호는 헤더를 1로 하는 CSV 레코드 번호다. 건너뛴 빈 레코드도 원래 번호에 포함하고 셀 안 줄바꿈은 레코드를 나누지 않는다.
구분자가 있는 빈 값 행은 건너뛰지 않고 필수값 오류를 표시할 대상으로 유지한다.

```csv
external_key,business,name,start_date,end_date,capacity,length_type,org_unit,assignee_area1,assignee_area2
C-EXAMPLE-01,사업 1,예시 과정,2027-01-31,2027-03-31,30,단기,조직 단위 1,user1@example.com;user2@example.com,
```

헤더명으로 읽으므로 열 순서는 자유다. 중복·알 수 없는 헤더, 필수 헤더 누락, 잘못된 UTF-8,
따옴표 구조·열 개수 오류처럼 행을 신뢰할 수 없는 파일은 400이며 작업을 저장하지 않는다.
외부 키·이름·이메일 등 셀 값은 앞뒤 공백을 제거한다.

| 열 | 규칙 |
| --- | --- |
| external_key | 필수 헤더·필수 값, 1~100자. 시스템 전체에서 고유하며 대소문자를 구분 |
| business | 필수 헤더·필수 값. 요청 businessId에 해당하는 활성 사업 이름과 일치 |
| name | 필수 헤더·필수 값, 1~255자 |
| start_date, end_date | 필수 헤더·필수 값. 엄격한 YYYY-MM-DD, 시작일 ≤ 종료일 |
| org_unit | 필수 헤더·필수 값. 존재하는 조직 이름. 신규 과정·조직 이동의 목적지는 활성·미폐쇄 조직 |
| capacity | 선택 헤더. 빈 값은 null, 그 외는 0 이상 정수 |
| length_type | 선택 헤더. 빈 값 또는 장기/단기. 실제 값은 양끝 포함 180일 기준으로 서버 계산 |
| assignee_{영역 코드} | 선택 헤더. 예: assignee_area1. 등록된 활성 영역 코드에 대응하며 이메일은 `;`로 구분 |

선택 헤더 생략 시 신규 과정은 정원 미지정·담당자 미배정이다. 기존 과정은 생략된 capacity·배정 영역을 유지한다.
헤더가 있으면 빈 capacity는 정원 제거, 빈 배정 셀은 해당 영역의 전체 배정 해제다.
배정 셀은 해당 영역의 전체 공동 담당 목록이다. 이메일은 앞뒤 공백 제거·소문자로 정규화하고 `;` 사이의 빈 토큰은 무시한다.
이메일 중복은 하나로 정규화하고 정렬 순서만 바뀐 경우는 변경으로 세지 않는다.
length_type이 날짜 계산과 다르면 경고를 표시하고 날짜 계산값을 사용한다. 다른 장단기 문자열은 오류다.
누락·미지정 배정 영역의 미완료 업무도 템플릿대로 생성한다.

행 값 검증은 존재하는 0001~9999년 날짜와 DB 정수 범위의 정원을 지원한다. 잘못된 날짜를 자동 보정하거나 정수 범위를 넘는 정원을 잘라내지 않는다.
파일 내 중복 외부 키는 파서가 앞뒤 공백을 정리한 값으로 비교하며 대소문자는 구분한다. 관련 행 모두 오류이고 첫 행·마지막 행을 임의로 채택하지 않는다.
내부 값 검증 결과가 정상이어도 DB 참조·현재 과정 비교를 통과한 것은 아니며, 파일 적용 가능 여부는 후속 미리보기에서 전체 행 오류를 합쳐 결정한다.

### 행 오류와 경고

- 같은 파일에서 정규화한 external_key가 중복되면 관련 행 모두 오류다. 첫 행·마지막 행을 임의로 선택하지 않는다.
- 다른 사업에 이미 같은 외부 키가 있으면 오류다. 다른 사업 과정의 ID·상세 정보는 응답에 포함하지 않는다.
- 같은 사업의 기존 키는 기존 과정 갱신, 새 키는 신규 등록이다. 파일에 없는 기존 과정은 삭제하지 않는다.
- 기존 종료 과정은 실질적으로 바뀌는 값이 있으면 오류다. 변경 없는 재입력은 UNCHANGED로 허용한다.
- 보관 과정은 같은 키로 재등록·수정·복원할 수 없으며 행 오류다.
- 없는 이메일은 UNKNOWN_ASSIGNEE 경고 후 그 이메일만 배정에서 제외한다. 같은 셀의 정상 공동 담당자는 유지한다.
- 존재하지만 비활성·승인 대기이거나 조직·영역·ASSIGNEE 역할이 맞지 않는 새 담당자는 행 오류다.
  기존 배정 그대로인 비활성 사용자는 유지할 수 있으며 새로 추가할 수는 없다.
- 신규 배정은 과정 조직·영역의 정상 후보만 허용한다. CSV를 타 조직 대리 지정이나 종료 과정 정정의 우회 경로로 사용하지 않는다.
- 조직 이동은 관리자 작업으로 미리보기에 변경 전후 조직·배정을 표시한다. 목적지에 맞지 않는 배정은 오류이며,
  배정 열 생략으로 유지되는 기존 담당자도 목적지 조직·영역 조건을 충족해야 한다.
- 경고만 있는 행은 적용할 수 있지만 모든 경고를 명시적으로 확인해야 한다. 오류가 하나라도 있으면 파일 전체 적용을 막는다.

오류 행만 건너뛰는 옵션은 제공하지 않는다. 오류를 수정한 파일로 새 미리보기를 생성한다.

## 3. 미리보기 응답과 조회

행의 값 오류는 HTTP 200 미리보기 안의 errors로 반환한다. 파일 자체를 해석할 수 없는 경우와 구분한다.

```json
{
  "job": {
    "id": "51", "kind": "COURSES", "status": "PREVIEW", "version": 0,
    "businessId": "1", "fileName": "courses.csv",
    "createdBy": {"id": "1", "name": "관리자"},
    "createdAt": "2026-11-09T10:00:00+09:00",
    "summary": {
      "totalRowCount": 4, "addedCount": 1, "changedCount": 1,
      "unchangedCount": 1, "errorRowCount": 1, "warningRowCount": 1,
      "missingCourseCount": 2
    },
    "canApply": false,
    "requiredWarningKeys": ["3:assignee_area1:UNKNOWN_ASSIGNEE"],
    "appliedAt": null, "appliedBy": null, "result": null
  }
}
```

status는 PREVIEW/APPLIED/CANCELLED다. 업로드 파일명은 경로를 제거한 표시용 이름이며 서버 파일 경로로 사용하지 않는다.
추가·변경·그대로·오류는 서로 배타적이며 합은 totalRowCount다. 경고 행은 이 구분과 별도로 센다.
canApply는 PREVIEW·errorRowCount=0일 때 true다. 경고 확인 여부와 적용 직전 충돌 검사는 별도다.
GET 요약은 같은 구조이며 업로드 내용을 바꾸는 API는 없다. 수정한 파일은 새 작업으로 미리보기한다.
미리보기는 정규화된 입력과 비교 대상의 과정 버전을 저장한다. 재계산 조건 저장은 실제 적용 구현 시 연결한다. 적용 요청의 클라이언트 입력으로 덮어쓰지 않는다.

행 목록은 items/page/size/totalElements/totalPages를 반환하며 원래 행 번호 오름차순이다.
page는 기본 0, size는 기본 20·1~100이다. 한 원소의 예시는 다음과 같다.

```json
{
  "rowNumber": 3, "externalKey": "C-EXAMPLE-01", "disposition": "CHANGED",
  "courseId": "21", "courseVersion": 0,
  "changes": [{"field": "end_date", "before": "2027-03-31", "after": "2027-04-30"}],
  "errors": [],
  "warnings": [{
    "key": "3:assignee_area1:UNKNOWN_ASSIGNEE", "code": "UNKNOWN_ASSIGNEE",
    "field": "assignee_area1", "message": "등록되지 않은 이메일은 배정에서 제외됩니다."
  }]
}
```

disposition은 ADDED/CHANGED/UNCHANGED/ERROR다. 신규·해결 불가 대상의 courseId/courseVersion은 null이다.
changes는 실제 달라지는 과정 필드·영역별 배정의 정규화된 변경 전후 값이며 값은 해당 필드의 문자열·숫자·배열·null이다.
errors는 code/field/message, warnings는 key/code/field/message를 제공한다. 여러 사유를 같은 행에 함께 반환한다.
warning key는 작업 안에서 유일한 서버 발급 불투명 문자열이며 클라이언트가 조립하지 않는다.
없는 이메일 여러 개가 같은 셀에 있으면 하나의 경고 항목에 제외 대상을 안내한다.
LENGTH_TYPE_MISMATCH 경고의 field는 length_type이며 날짜로 계산한 장단기를 안내한다.

missing-courses는 같은 사업의 보관되지 않은 기존 과정 중 이번 파일의 외부 키 집합에 없는 과정을 반환한다.
ID 오름차순 페이지이며 items는 id/externalKey/name을 가진다. summary의 missingCourseCount는 전체 대상 건수다.
이 목록은 미리보기 시점의 안내이며 추가·변경·오류 행 수나 적용 대상에 포함하지 않는다.

## 4. 실제 적용과 취소

실제 적용(apply)은 후속 구현 계약이며 아직 요청 경로를 제공하지 않는다. 이 절 마지막의 미리보기 취소(cancel)는 구현되어 있다.

```http
POST /api/admin/imports/51/apply
Content-Type: application/json
```

```json
{"version": 0, "confirmedWarningKeys": ["3:assignee_area1:UNKNOWN_ASSIGNEE"]}
```

version은 가져오기 작업의 version이며 과정 version과 구분한다. confirmedWarningKeys는 필수 배열이고 경고가 없으면 []다.
requiredWarningKeys와 중복 없이 정확히 일치해야 한다. 미확인·알 수 없는 경고 키와 skipErrorRows 등 지원하지 않는 필드는 400이다.
행 오류가 있는 작업은 409이며 정상 행도 적용하지 않는다. 경고 확인은 오류 무시 권한을 부여하지 않는다.

적용 직전에 다음을 다시 검사한다. 미리보기와 적용 계획이 달라졌으면 409이며 새 파일 미리보기를 요청한다.

1. 현재 관리자·계정·사업 상태와 작업 상태/version.
2. 기존 대상 과정 version·종료/보관 여부와 신규 키의 중복. UNCHANGED 행도 저장된 비교 대상에 포함한다.
3. 참조 사업·조직·영역·담당 후보, 경고 대상 이메일의 해석 결과.
4. 적용할 템플릿·휴일과 대상 업무 상태/version. 미리보기 뒤 완료·취소된 업무에 이전 계획을 적용하지 않는다.

과정→업무 순서로 잠그며 여러 과정·업무는 각각 ID 오름차순으로 처리한다. 신규 외부 키 중복은 DB 고유 제약으로도 차단한다.
과정·배정·업무·변경 이력·적용 결과·작업 상태는 하나의 트랜잭션으로 저장하며 일부 성공은 없다.
검증·재계산·저장 실패 시 모두 롤백하고 PREVIEW를 유지한다. 파일 업로드만으로 과정·업무를 저장하지 않는다.

- ADDED: 신규 등록과 동일한 템플릿 생성 규칙을 적용한다.
- CHANGED: 이름·정원만 바뀌면 업무를 재계산하지 않는다. 일정 변경 시 미완료만 재계산한다.
  조직·배정 변경만 있으면 미완료 업무의 현재 배정만 변경하며 마감을 재계산하지 않는다.
- UNCHANGED: 과정 version·일정 개정 번호·업무를 변경하지 않는다.
- 파일에 없는 과정: 아무 변경도 하지 않는다.

성공은 200과 최신 job이다. status=APPLIED, 작업 version을 1 증가시키고 appliedAt/appliedBy/result를 저장한다.
result는 다음 구조이며 모든 건수는 실제 적용 결과다.

```json
{
  "addedCount": 1, "changedCount": 1, "unchangedCount": 1,
  "assignmentChangedTaskCount": 2,
  "recalculation": {
    "updatedTaskCount": 3, "deadlineChangedTaskCount": 2, "createdTaskCount": 4,
    "supersededTaskCount": 1, "preservedCompletedTaskCount": 1, "mismatchCount": 1
  }
}
```

assignmentChangedTaskCount는 조직·배정 변경으로 담당자 집합이 실제 달라진 기존 비대체 TODO 수다.
새로 생성된 업무와 완료 업무는 제외한다. 업무별 공동 담당 수와 무관하게 한 번만 센다.
CSV의 여러 과정에서 나온 recalculation은 합산하되 작업 안의 같은 업무를 중복 집계하지 않는다.
적용 감사 기록 1건에 파일명·실제 처리자·시각·건수를 저장하고 변경된 과정별 변경 전후 값을 연결한다.

같은 작업의 적용 재전송은 최초 요청 version·확인한 경고 키가 같으면, 현재 관리자 권한 검사 후
200과 저장된 적용 결과를 반환한다. 적용·이력·업무를 다시 만들지 않으며 현재 과정 정보로 과거 결과를 덮어쓰지 않는다.
이미 적용된 작업에 다른 요청 내용을 보내거나 취소된 작업을 적용하면 409다.

`POST /api/admin/imports/{jobId}/cancel`은 `{"version":0}`을 받는다.
PREVIEW만 CANCELLED로 바꾸고 작업 version을 증가시키며 취소자·시각을 기록한다. 과정·업무에는 영향이 없다.
APPLIED/CANCELLED에 대한 취소, 오래된 작업 version은 409다. 같은 취소 재요청도 409이며 취소자·시각을 덮어쓰지 않는다.
취소는 작업 잠금으로 직렬화하며 후속 적용도 같은 잠금을 사용한다. 취소 후에도 저장된 작업·행·누락 과정은 조회할 수 있다.

## 5. 오류와 구현 범위

| HTTP | 상황 |
| --- | --- |
| 400 VALIDATION_ERROR | 파일·헤더·업로드 제한·요청 형식·경고 확인·페이지 오류 |
| 401/403 | 기존 세션·승인·계정·관리자·Origin 오류 |
| 404 NOT_FOUND | 없는 가져오기 작업 |
| 409 CONFLICT | 행 오류가 있는 작업 적용, 미리보기 이후 데이터 변경, 작업 상태·version 충돌 |
| 500 INTERNAL_ERROR | 예상하지 못한 재계산·저장 오류. 전체 롤백 |

파일 입력 오류의 field는 file, 선택 사업 오류는 businessId다. 행 오류는 미리보기 행의 CSV 헤더명으로 표시한다.
적용 충돌은 공통 CONFLICT 응답으로 안내하며 새 미리보기 후 다시 확인한다. 서버 내부 예외·저장 경로는 노출하지 않는다.
V9의 course_import_jobs는 요약·검증 기준·누락 과정·경고와 적용 요청/결과·취소 정보를, course_import_rows는 행별 입력·판정·오류·경고를 보존한다.
업로드는 두 저장 구조에 연결되어 있다. 취소는 작업 상태·취소자·시각만 변경한다. CSV의 실제 과정 변경·재계산 기준·적용 연결은 후속 구현이다. 내부 재계산 불일치는 기존 V1 task_issues에 저장한다. 일반 일정 변경·관리자 정정 이력은 V1 audit_logs에 연결했으며 CSV 적용의 감사·일정 이력 연결은 아직 구현하지 않았다.
기존 V1~V8을 수정하지 않는다. 이 문서는 구현·자동 테스트·수동 검증 완료를 의미하지 않는다.
