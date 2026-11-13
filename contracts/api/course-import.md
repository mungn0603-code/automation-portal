# 과정 CSV 가져오기 API 계약

관리자용 CSV 미리보기·조회·적용·취소 API다. 미리보기는 실제 과정을 변경하지 않으며, 적용은 파일 전체를 처리한다.

인증·ID는 [과정 API](courses-and-templates.md), 오류는 [공통 오류](errors.md), 재계산은 [일정 API](schedule-and-home.md)를 따른다.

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

dryRun은 필수 true이며 생략·false는 400이다. 업로드와 동시에 실제 적용하는 경로는 제공하지 않는다.

## 2. CSV 입력

POST는 multipart/form-data의 `businessId`와 `file`을 필수로 받는다. 한 파일은 하나의 사업만 대상으로 한다.
사업은 등록된 ID여야 하며 파일의 business 이름이 선택한 사업과 다르면 해당 행 오류다.
비활성 사업에는 신규 과정을 등록할 수 없으며 해당 행을 INVALID_BUSINESS 오류로 판정한다. 같은 사업의 기존 과정 재입력·수정은 비활성 사업에서도 허용하되 종료·보관·배정 등 나머지 검증은 유지한다.
파일은 UTF-8(BOM 허용), 최대 10MiB·데이터 10,000행이며 헤더만 있거나 빈 레코드를 제외한 데이터 행이 없으면 400이다.
LF·CRLF, 따옴표 안 쉼표·줄바꿈·따옴표 이스케이프를 지원한다. 완전히 빈 레코드는 무시한다.
행 번호는 헤더를 1로 하는 CSV 레코드 번호다. 건너뛴 빈 레코드도 원래 번호에 포함하고 셀 안 줄바꿈은 레코드를 나누지 않는다.
구분자가 있는 빈 값 행은 건너뛰지 않고 필수값 오류를 표시할 대상으로 유지한다.

```csv
external_key,business,name,start_date,end_date,capacity,length_type,org_unit,assignee_area1,assignee_area2,assignee_area3
C-EXAMPLE-01,사업 1,예시 과정,2027-01-31,2027-03-31,30,단기,조직 단위 1,user01@example.com;user02@example.com,user07@example.com,user09@example.com
```

헤더명으로 읽으므로 열 순서는 자유다. 중복·알 수 없는 헤더, 필수 헤더 누락, 잘못된 UTF-8·셀/파일명의 NUL 문자,
따옴표 구조·열 개수 오류처럼 행을 신뢰할 수 없는 파일은 400이며 작업을 저장하지 않는다.
외부 키·이름·이메일 등 셀 값은 앞뒤 공백을 제거한다.

| 영문 헤더 | 한글 표시명 | 규칙 |
| --- | --- | --- |
| external_key | 외부 키 | 필수 헤더·필수 값, 1~100자. 시스템 전체에서 고유하며 대소문자를 구분 |
| business | 사업명 | 필수 헤더·필수 값. 요청 businessId에 해당하는 사업 이름과 일치 |
| name | 과정명 | 필수 헤더·필수 값, 1~255자 |
| start_date, end_date | 시작일·종료일 | 필수 헤더·필수 값. 엄격한 YYYY-MM-DD, 시작일 ≤ 종료일 |
| org_unit | 조직명 | 필수 헤더·필수 값. 존재하는 조직 이름. 신규 과정·조직 이동의 목적지는 활성·미폐쇄 조직 |
| capacity | 정원 | 선택 헤더. 빈 값은 null, 그 외는 0 이상 정수 |
| length_type | 장단기 구분 | 선택 헤더. 빈 값 또는 장기/단기. 실제 값은 양끝 포함 180일 기준으로 서버 계산 |
| assignee_{영역 코드} | 해당 영역 담당자 이메일 | 선택 헤더. 예: assignee_area1. 등록된 활성 영역 코드에 대응하며 이메일은 `;`로 구분 |

선택 헤더 생략 시 신규 과정은 정원 미지정·담당자 미배정이다. 기존 과정은 생략된 capacity·배정 영역을 유지한다.
헤더가 있으면 빈 capacity는 정원 제거, 빈 배정 셀은 해당 영역의 전체 배정 해제다.
배정 셀은 해당 영역의 전체 공동 담당 목록이다. 이메일은 앞뒤 공백 제거·소문자로 정규화하고 `;` 사이의 빈 토큰은 무시한다.
이메일 중복은 하나로 정규화하고 정렬 순서만 바뀐 경우는 변경으로 세지 않는다.
length_type이 날짜 계산과 다르면 경고를 표시하고 날짜 계산값을 사용한다. 다른 장단기 문자열은 오류다.
누락·미지정 배정 영역의 미완료 업무도 템플릿대로 생성한다.

날짜는 0001~9999년, 정원은 DB 정수 범위(0~2,147,483,647)를 지원한다. 범위를 벗어난 값은 오류다.

### 행 오류와 경고

- trim한 external_key가 파일 안에서 중복되면 관련 행 모두 오류다. 대소문자는 구분한다.
- 다른 사업에 이미 같은 외부 키가 있으면 오류다. 다른 사업 과정의 ID·상세 정보는 응답에 포함하지 않는다.
- 같은 사업의 기존 키는 기존 과정 갱신, 새 키는 신규 등록이다. 파일에 없는 기존 과정은 삭제하지 않는다.
- 기존 종료 과정은 실질적으로 바뀌는 값이 있으면 오류다. 변경 없는 재입력은 UNCHANGED로 허용한다.
- 보관 과정은 같은 키로 재등록·수정·복원할 수 없으며 행 오류다.
- 없는 이메일은 UNKNOWN_ASSIGNEE 경고 후 그 이메일만 배정에서 제외한다. 같은 셀의 정상 공동 담당자는 유지한다.
- 존재하지만 비활성·승인 대기이거나 조직·영역·ASSIGNEE 역할이 맞지 않는 새 담당자는 행 오류다.
  기존 배정 그대로인 비활성 사용자는 유지할 수 있으며 새로 추가할 수는 없다.
- 신규·조직 이동은 활성·미폐쇄 조직만 허용하며 실패 시 org_unit 오류로 원인을 안내한다. 기존 조직을 유지하는 재입력·수정에는 이 제한을 적용하지 않는다.
- 조직 이동은 관리자 작업으로 미리보기에 변경 전후 조직·배정을 표시한다. 목적지에 맞지 않는 배정은 오류이며,
  배정 열 생략으로 유지되는 기존 담당자도 목적지 조직·영역 조건을 충족해야 한다.
  생략된 기존 배정의 영역이 비활성이면 org_unit에 INVALID_ASSIGNEE를 반환하며 해당 영역과 이동 차단 원인을 안내한다.
  비활성 영역은 CSV 배정 헤더로 지정할 수 없으므로, 기존 과정의 배정 변경에서 해제한 뒤 새 미리보기를 만든다.
- 경고만 있는 행은 적용할 수 있지만 모든 경고를 명시적으로 확인해야 한다. 오류가 하나라도 있으면 파일 전체 적용을 막는다.

오류 행만 건너뛰는 옵션은 제공하지 않는다. 오류를 수정한 파일로 새 미리보기를 생성한다.

### 다운로드용 예시 파일

공식 예시 파일은 [courses_template.csv](../../apps/web/public/templates/courses_template.csv)다. UTF-8 BOM·CRLF 형식으로 헤더와 작성 예시 1행을 제공한다.
프론트 정적 파일 경로는 `/templates/courses_template.csv`이며 내려받기 버튼에 연결한다. 별도 다운로드 API는 사용하지 않는다. 프론트를 하위 경로에 배포하면 해당 base 경로를 앞에 붙인다.

다운로드 화면의 ‘CSV 작성 안내’에는 위 표의 한글 표시명과 입력 규칙을 함께 제공한다. 영역별 배정 열은 실제 영역 이름과 영문 헤더를 함께 안내한다. 예: `영역 1 담당자 이메일 — assignee_area1`.
CSV 첫 행의 영문 헤더는 열 식별자이므로 한글로 바꾸지 않도록 안내한다. 한글 설명은 CSV 안에 넣으면 데이터 행으로 처리되므로 화면에서 제공한다.

사용자는 헤더를 유지하고 예시 행을 실제 과정 데이터로 바꾼 뒤 필요한 행을 추가한다. 입력 파일에 설명 행을 추가하지 않는다.
예시의 사업·조직명과 담당자 이메일은 등록된 실제 값으로 바꾸고, 새 과정은 고유 external_key를 사용한다. 기존 키를 사용하면 기존 과정 수정으로 판정된다.
배정 헤더의 area1·area2·area3은 기본 운영 예시의 영역 코드다. 실제 활성 영역 코드에 맞게 변경하거나 불필요한 배정 열은 삭제한다. 배정 열의 생략과 빈 셀의 차이는 위 입력 규칙을 따른다.
작성한 파일은 기존 업로드 API로 미리보기한 뒤 오류·경고와 변경 내용을 확인하고 적용한다.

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
경고 확인 규칙:

- `key`는 작업 안에서 유일한 서버 발급 불투명 문자열이다. 해석·조립하거나 사용자 입력으로 받지 않는다.
- 화면에는 행 번호·field·message를 표시한다. 페이지 밖의 경고도 조회해 사용자가 전체 내용을 확인할 수 있게 한다.
- 사용자 확인 후 해당 key를 화면 상태에 보관하고 confirmedWarningKeys로 그대로 보낸다. requiredWarningKeys 수신만으로 자동 확인·제출하지 않는다.
- 새 미리보기에서는 이전 확인 상태·키를 버린다. canApply=true는 경고 확인 완료를 뜻하지 않는다.
- UNKNOWN_ASSIGNEE는 같은 셀의 제외 이메일을 한 항목으로 안내한다. LENGTH_TYPE_MISMATCH는 length_type 필드에 계산된 장단기를 안내한다.

missing-courses는 같은 사업의 보관되지 않은 기존 과정 중 이번 파일의 외부 키 집합에 없는 과정을 반환한다.
ID 오름차순 페이지이며 items는 id/externalKey/name을 가진다. summary의 missingCourseCount는 전체 대상 건수다.
이 목록은 미리보기 시점의 안내이며 추가·변경·오류 행 수나 적용 대상에 포함하지 않는다.

## 4. 실제 적용과 취소

```http
POST /api/admin/imports/51/apply
Content-Type: application/json
```

```json
{"version": 0, "confirmedWarningKeys": ["3:assignee_area1:UNKNOWN_ASSIGNEE"]}
```

version은 가져오기 작업의 version이며 과정 version과 구분한다. confirmedWarningKeys는 필수 배열이고 경고가 없으면 []다.
최초 요청에는 미리보기의 job.version을 사용하고 성공 후 응답 job으로 화면 상태를 갱신한다. 직접 version을 증가시키지 않는다.
동일 적용 재전송에는 최초 요청의 version·confirmedWarningKeys를 유지한다.
409가 발생하면 최신 작업 상태를 조회하고 안내한다. 미리보기 기준 변경이면 새 파일 미리보기를 만들고 변경 내용·경고를 다시 확인하며, version만 바꿔 자동 재시도하지 않는다.
requiredWarningKeys와 중복 없이 정확히 일치해야 한다. 미확인·알 수 없는 경고 키와 skipErrorRows 등 지원하지 않는 필드는 400이다.
행 오류가 있는 작업은 409이며 정상 행도 적용하지 않는다. 경고 확인은 오류 무시 권한을 부여하지 않는다.

적용 직전에 다음을 다시 검사한다. 미리보기와 적용 계획이 달라졌으면 409이며 새로 미리보기를 요청한다.

1. 현재 관리자·계정·사업 상태와 작업 상태/version.
2. 기존 대상 과정 version·종료/보관 여부와 신규 키의 중복. UNCHANGED 행도 저장된 비교 대상에 포함한다.
3. 참조 사업·조직·영역·담당 후보, 경고 대상 이메일의 해석 결과.
4. 신규 생성·일정 변경에 사용할 템플릿·휴일, 일정 변경 대상 업무의 상태/version. 해당 업무가 미리보기 뒤 완료·확인·취소되면 409로 거부한다. 무변경·정보·조직·배정만 변경하는 과정의 업무 상태는 비교하지 않는다.

과정·배정·업무·변경 이력·적용 결과·작업 상태는 하나의 트랜잭션으로 저장하며 일부 성공은 없다.
검증·재계산·저장 실패 시 모두 롤백하고 PREVIEW를 유지한다.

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
감사에 파일명·실제 처리자·시각·건수·변경 전후를 보존한다. 기존 과정의 일정이 바뀐 경우만 CSV_IMPORT 일정 이력을 남긴다.

같은 작업의 적용 재전송은 최초 요청 version·확인한 경고 키가 같으면, 현재 관리자 권한 검사 후
200과 저장된 적용 결과를 반환한다. 적용·이력·업무를 다시 만들지 않으며 현재 과정 정보로 과거 결과를 덮어쓰지 않는다.
이미 적용된 작업에 다른 요청 내용을 보내거나 취소된 작업을 적용하면 409다.

`POST /api/admin/imports/{jobId}/cancel`은 `{"version":0}`을 받는다.
PREVIEW만 CANCELLED로 바꾸고 작업 version을 증가시키며 취소자·시각을 기록한다. 과정·업무에는 영향이 없다.
APPLIED/CANCELLED에 대한 취소, 오래된 작업 version은 409다. 같은 취소 재요청도 409이며 취소자·시각을 덮어쓰지 않는다.
적용과 취소는 같은 작업 잠금으로 직렬화한다. 취소 후에도 저장된 작업·행·누락 과정은 조회할 수 있다.

## 5. 오류

| HTTP | 상황 |
| --- | --- |
| 400 VALIDATION_ERROR | 파일·헤더·업로드 제한·요청 형식·경고 확인·페이지 오류 |
| 401/403 | 기존 세션·승인·계정·관리자·Origin 오류 |
| 404 NOT_FOUND | 없는 가져오기 작업 |
| 409 CONFLICT | 행 오류가 있는 작업 적용, 미리보기 이후 데이터 변경, 작업 상태·version 충돌 |
| 500 INTERNAL_ERROR | 예상하지 못한 재계산·저장 오류. 전체 롤백 |

파일 입력 오류의 field는 file, 선택 사업 오류는 businessId다. 행 오류는 미리보기 행의 CSV 헤더명으로 표시한다.
적용 충돌은 공통 CONFLICT 응답으로 안내하며 새 미리보기 후 다시 확인한다. 서버 내부 예외·저장 경로는 노출하지 않는다.
