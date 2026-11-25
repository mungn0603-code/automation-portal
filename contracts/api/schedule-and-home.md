# 일정 변경·홈 집계·선택 목록 API

| 구현됨 | 미구현·후속 설계 |
| --- | --- |
| 과정 정보·일정 수정·종료일 정정·이력, 템플릿 기준 종류 전환, 일정/CSV·템플릿 변경 재계산, 공휴일 조회·관리·자동 수집 및 마감 보정 | — |
| 사업·조직·영역 선택 목록, 신규/기존 과정 배정 후보, 담당자·리더 홈 집계, 관리자·리더 불일치 조회·해결 표시 | — |

인증·ID·날짜는 [과정 API](courses-and-templates.md), 업무 권한은 [할 일 API](tasks.md), 오류는 [공통 오류](errors.md)를 따른다.

## 1. 일정·템플릿·공휴일 변경

| 메서드 | 경로 | 권한·용도 | 상태 |
| --- | --- | --- | --- |
| PATCH | `/api/admin/courses/{courseId}` | 관리자, 과정 이름·정원 변경 | 구현 |
| GET | `/api/courses/{courseId}/schedule-context` | 일정 수정용 날짜·과정 version·현재 권한 조회 | 구현 |
| PATCH | `/api/courses/{courseId}/schedule` | 해당 과정 배정 담당자·해당 조직의 조직 단위 리더·관리자, 시작일·종료일 변경 | 구현 |
| POST | `/api/admin/courses/{courseId}/end-date-corrections` | 관리자, 종료 과정의 사유 필수 종료일 정정 | 구현 |
| GET | `/api/courses/{courseId}/schedule-changes?page=0&size=20` | 일정 변경 이력 조회 | 구현 |
| PATCH | `/api/admin/templates/{templateId}` | 관리자, 템플릿 설정·활성 변경 | 구현 |
| GET | `/api/holidays?from=2026-11-01&to=2026-11-30&page=0&size=100` | 활성 사용자, 공휴일·회사 휴무일 조회 | 구현 |
| POST | `/api/admin/holidays` | 관리자, 수동 휴무일 등록 | 구현 |
| PATCH | `/api/admin/holidays/{holidayId}` | 관리자, 수동 휴무일 변경 | 구현 |
| DELETE | `/api/admin/holidays/{holidayId}?version=0` | 관리자, 수동 휴무일 삭제 | 구현 |

### 과정 이름·정원 변경

프론트의 조회 version 보관·저장 요청·성공 응답 반영·409 처리 방식은 [과정·템플릿 API](courses-and-templates.md)의 **프론트의 과정 version 연동** 절을 따른다. 일정 수정·관리자 종료일 정정에도 같은 흐름을 적용한다.

`PATCH /api/admin/courses/{courseId}`는 관리자만 호출하며 `version`과 선택 `name`, `capacity`를 받는다.
name은 trim 후 1~255자이며 null 불가, capacity는 0 이상 정수 또는 null(정원 제거)이다.
최소 하나의 변경 필드를 지정한다. 시작일·종료일·사업·외부 키·조직·담당 배정은 이 요청에서 변경하지 않는다.
종료·보관 과정은 409다. 성공은 200과 `{"course":{...}}`이며 과정 API의 관리자용 응답을 사용한다.
값이 실제로 달라질 때만 과정 version을 증가시키고 변경 이력을 남긴다. 일정 개정 번호·업무 마감은 바꾸지 않는다.
정보 수정 감사는 COURSE_UPDATE로 기록하며 일정 변경 이력 목록에는 포함하지 않는다. 관리자용 정보·배정·일정 통합 조회는 [과정·템플릿 API](courses-and-templates.md)의 **과정 통합 변경 이력** 절을 사용한다. 같은 값도 현재 관리자·종료/보관·version 검사를 생략하지 않는다.

### 과정 일정 변경

수정 역할·범위는 [과정·템플릿 API](courses-and-templates.md)의 **과정 일정 수정 권한** 절을 따른다.
담당자·조직 단위 리더에게 관리자용 정보 수정·조회 권한을 부여하지 않는다.

#### 수정용 정보 조회

`GET /api/courses/{courseId}/schedule-context`

일정 수정 역할·범위를 충족하는 사용자에게만 제공한다. 담당자는 현재 배정과 ASSIGNEE 역할 범위,
조직 단위 리더는 대상 과정 조직과 ORG_UNIT 역할 범위가 일치해야 한다. 종료 과정에서도 이 범위 안에서
날짜와 제한을 조회할 수 있지만 일반 수정은 할 수 없다. 폐쇄 조직은 담당자에게 공개하지 않으며,
조직 단위 리더는 이 작업에서도 자신에게 지정된 조직만 대상으로 한다.
보관 과정은 관리자만 읽기 전용으로 조회하며 두 일정 변경 권한은 모두 false다. 기존 조회 권한이 있는 비관리자의 보관 과정 조회는 409다.

```json
{
  "course": {
    "id": "21",
    "name": "예시 과정 1",
    "businessId": "1",
    "orgUnitId": "1",
    "startDate": "2027-01-31",
    "endDate": "2027-03-31",
    "version": 0,
    "isReadOnly": false
  },
  "permissions": {"canEditSchedule": true, "canCorrectEndDate": false}
}
```

canEditSchedule은 보관되지 않은 과정에서 종료일 당일까지 일반 일정을 변경할 수 있는지 나타낸다.
canCorrectEndDate는 종료일이 지난 과정에서 관리자 정정 가능 여부이며, 일반 isReadOnly와 별도로 사용한다.
서버가 현재 날짜·역할·범위로 계산하고 저장 시 재검사한다. 다른 영역의 담당자 목록은 반환하지 않는다.

#### 시작일·종료일 수정

`PATCH /api/courses/{courseId}/schedule`

```json
{
  "version": 0,
  "startDate": "2027-02-01",
  "endDate": "2027-04-30"
}
```

version은 0 이상인 과정 version으로 필수다. startDate/endDate 중 최소 하나를 지정하며, 생략은 기존 값 유지, 명시적 null은 400이다.
최종 startDate ≤ endDate여야 한다. 날짜는 엄격한 YYYY-MM-DD 형식이며 이름·정원·조직·배정 등 다른 변경 필드를 받지 않는다.
저장된 종료일이 KST 오늘보다 이전이면 미래로 연장해도 409다. 종료일 당일까지는 과거 날짜로 정정할 수 있다.
날짜가 실제로 달라질 때만 lengthType을 재계산하고 scheduleRevision과 과정 version을 각각 1 증가시킨다.
성공은 200과 `{"course":{...},"permissions":{...},"recalculation":{...}}`다.
course/permissions는 schedule-context와 같은 최소 구조이며, 저장 후 날짜와 권한을 반환한다.
동일 값은 200과 재계산 건수 0을 반환하고 version·이력은 유지한다. 권한·기존 종료일·version 검사는 동일하게 적용한다.

#### 종료 과정 종료일 정정

`POST /api/admin/courses/{courseId}/end-date-corrections`

```json
{"version": 1, "endDate": "2027-04-30", "reason": "종료일 오입력 정정"}
```

관리자만, 저장된 종료일이 KST 오늘보다 이전인 과정에 호출한다. version/endDate/reason은 필수다.
reason은 앞뒤 공백 제거 후 1~1000자이며, startDate 등 다른 필드는 받지 않는다.
새 종료일은 기존 시작일 이상이어야 하며 과거·오늘·미래 날짜를 모두 허용한다. 보관 과정에는 적용하지 않는다.
기존 종료일과 같거나 아직 종료되지 않은 과정은 409다. 일반 일정 변경과 같은 재계산·응답 구조를 사용한다.
변경 전후 날짜·실제 수정자·시각·사유를 보존하며 CSV에는 이 예외를 적용하지 않는다.

#### 일정 변경 이력

`GET /api/courses/{courseId}/schedule-changes?page=0&size=20`

schedule-context와 같은 조회 역할·범위를 검사하며 보관 과정은 409다. page는 0부터, size는 1~100이며 기본값은 0/20이다.
items/page/size/totalElements/totalPages 형태로 시각 내림차순, 같은 시각이면 ID 내림차순으로 반환한다.
items는 다음 구조이며 최초 등록·일정 무변경·배정만 변경한 작업은 포함하지 않는다.

```json
{
  "id": "101", "source": "SCHEDULE_UPDATE", "importJobId": null,
  "before": {"startDate": "2027-01-31", "endDate": "2027-03-31"},
  "after": {"startDate": "2027-02-01", "endDate": "2027-04-30"},
  "actor": {"id": "3", "name": "담당자 A", "role": "ASSIGNEE"},
  "reason": null, "createdAt": "2026-11-09T10:00:00+09:00"
}
```

source는 SCHEDULE_UPDATE/END_DATE_CORRECTION/CSV_IMPORT다. reason은 관리자 정정에서 필수, 그 외에는 null이다.
importJobId는 CSV_IMPORT에서만 값이 있다. 이름은 현재 이름, 역할·시각은 변경 당시 값이며 복수 역할은
관리자→해당 조직의 조직 단위 리더→배정 담당자 순으로 기록한다. 실패한 변경은 이력에 남기지 않는다.

### 템플릿 변경

`PATCH /api/admin/templates/{templateId}` — 활성 관리자만 호출하며 허용된 Origin이 필요하다.

```json
{"version":0,"title":"준비 서류 확인","defaultOffsetDays":-5,"phase":null}
```

version은 필수 0 이상 정수다. 등록 필드 중 businessId/templateKey를 제외한 필드와 isActive를 선택적으로 받는다.
변경할 필드는 하나 이상 지정하며 생략은 유지한다. 선택 필드의 명시적 null·빈 문자열은 값을 제거한다.
areaId/title/referenceType/requiresReview/sortOrder/isActive의 null은 400이다. 새로 선택하는 영역은 활성 상태여야 한다.
tagIds·documentIds는 생략 시 유지, []는 해제, null은 400이다.
태그·문서 선택·반영 규칙은 [과정·템플릿 API](courses-and-templates.md)의 **8. 템플릿 태그·연결 문서**를 따른다.
알 수 없는 필드와 사업·키 변경은 400이다.
현재 값과 합친 최종 설정에 등록과 같은 길이·오프셋 조합 검증을 적용한다.

성공은 200과 `{"template":{...},"recalculation":{...}}`다. template 구조는 [과정·템플릿 API](courses-and-templates.md)의 **3. 템플릿 등록** 절을 따른다.
실제 설정이 바뀔 때만 version과 revision을 각각 1 증가시키고 기존 과정의 해당 템플릿 업무에 반영한다.
종료일 경과 과정도 포함하며 보관 과정은 제외한다. 같은 값은 버전·개정·업무·감사를 유지하고 건수는 모두 0이다.
오래된 version은 같은 값을 보내도 409다.

기준 종류가 같은 일반 TODO는 ID를 유지하며 내용·마감을 갱신한다. DONE/REVIEWED는 원형을 보존한 채 템플릿 불일치를 기록한다.
비활성화 시 해당 미완료는 삭제하지 않고 대체 표시하며 활성 목록에서 제외한다.
재활성화하면 필요한 발생분을 생성하되 같은 기간의 기존 완료는 중복 생성하지 않는다.
상시 내용 수정은 같은 task에서 반영한다. 상시 비활성화는 기존 task·메모를 대체 이력으로 보존하고 추가 작성을 막으며,
재활성화 시 새 상시 task를 만든다. 이전 메모를 새 task로 옮기거나 삭제하지 않는다.

기준 종류(referenceType)는 COURSE_START·COURSE_END·MONTH_END·ALWAYS 간 전환할 수 있다.
ALWAYS로 바꾸려면 기존 defaultOffsetDays·longOffsetDays·shortOffsetDays를 모두 null로, requiresReview를 false로 보낸다.
ALWAYS에서 날짜 기준으로 바꾸려면 기본 오프셋 또는 장기·단기 오프셋 쌍이 필요하다. 생략 필드는 기존 값과 병합한 뒤 검증한다.

기준 전환 시 이전 TODO는 대체 보존하고 새 기준의 발생분을 생성한다. DONE/REVIEWED는 당시 기준으로 보존하고 새 기준과의 차이를 기록한다.
원래 기준으로 돌아오면 같은 실제 발생분의 완료 기록을 재사용하여 중복 생성하지 않는다. 이전 상시 메모는 원래 대체 업무에 유지한다.
전환 뒤 완료 취소는 [할 일 API](tasks.md)의 **일정 변경 후 완료 취소** 절을 따른다.

### 공휴일·회사 휴무일

목록은 활성 사용자에게 제공한다. `from`과 `to`는 필수이며 양 끝 날짜를 포함한다. 결과는 날짜·출처·ID 오름차순이다. 같은 날짜의 `API`·`MANUAL` 행은 각각 조회되며 영업일 계산에서는 한 휴일로 취급한다. 할 일의 보정 사유는 두 출처 모두 `HOLIDAY`다. 휴일 이름·출처는 목록의 해당 날짜에서 확인할 수 있다.

등록·수정·삭제는 관리자와 허용된 Origin이 필요하다. 목록과 저장 응답의 `holiday` 항목에는 `id`, `date`, `name`, `source`, `version`이 있다.

| 요청 | 입력 | 성공 응답 |
| --- | --- | --- |
| POST | `{"date":"2026-11-05","name":"회사 휴무일"}`. 이름은 앞뒤 공백 제거 후 1~100자 | 201, `holiday`와 `recalculation`. 출처 `MANUAL`, 최초 버전 0 |
| PATCH | 현재 `version`과 변경할 `date` 또는 `name`. 생략·null은 기존 값 유지 | 200, `holiday`와 `recalculation`. 같은 값이면 버전 유지 |
| DELETE | 쿼리의 현재 `version` | 200, 삭제한 `id`와 `recalculation` |

같은 날의 수동 휴무 중복, 버전 충돌, API 출처의 수동 수정·삭제는 409다. 수정·삭제할 대상을 찾을 수 없으면 404다.

휴일 날짜가 달라지면 미보관 과정의 영향받는 미완료 업무만 원래 계산일 기준으로 마감을 다시 보정한다. 이미 종료된 과정도 보관 상태가 아니면 대상이 될 수 있다. 이름만 바뀌거나 같은 날의 다른 출처가 남으면 업무 마감은 유지한다.

`recalculation.updatedTaskCount`는 마감 또는 보정 내역이 바뀐 업무 수이고, `deadlineChangedTaskCount`는 그중 최종 마감일이 바뀐 업무 수다. 휴일 변경과 업무 보정은 함께 반영되고 한쪽이 실패하면 함께 롤백된다.

공공데이터 자동 갱신은 `SPECIAL_DAY_API_KEY`에 발급받은 디코딩 키를 설정하면 켜진다. 기동 1분 뒤부터 시작해 이전 갱신 종료 24시간 뒤에 다시 실행한다. 한국 시간 기준 현재 월부터 12개월 뒤까지 조회하며 정상 갱신된 월의 API 출처만 반영한다. 실패한 월의 데이터와 수동 휴무는 유지한다. 기존 API 공휴일이 있는 월의 수집 결과가 비어 있으면 해당 월의 공휴일과 업무 마감을 유지한다.

### 공통 재계산 규칙

- TODO만 재계산한다. DONE/REVIEWED의 내용·기간·마감·보정·처리 스냅샷과 상시 메모는 보존한다.
- 현재 활성 템플릿 기준이므로 일정 변경만으로도 비활성 템플릿의 미완료가 대체되거나 새 활성 템플릿 업무가 생성될 수 있다.
- 월 주기는 새 일정으로 다시 나누고 유효하지 않은 TODO는 삭제 대신 대체 표시한다. 완료 발생분은 원래 기간에 보존하고 같은 기간으로 중복 생성하지 않는다. 겹침·규칙 불일치는 별도 기록한다.
- 적용 템플릿 버전·선택 오프셋·휴일 집합·보정 전후·사유를 저장한다. 주기 자체는 보정하지 않고 종료일 뒤 마감도 유지한다.
- 과정→업무 ID 순서로 잠그고 상태/version을 재검사한다. 변경·재계산·감사는 한 트랜잭션이며 실패 시 전체 롤백한다.
- 이전 기준의 완료가 남아 있어도 현재 템플릿 기준으로 미완료를 재구성한다. 기준·기간이 같은 완료 발생분은 중복 생성하지 않는다.

불일치 조회·해결 권한과 원래 완료 기록의 보존 규칙은 [불일치 API](task-issues.md)를 따른다.

recalculation 건수는 요청에서 실제 처리한 task 기준이다.

```json
{
  "updatedTaskCount": 3,
  "deadlineChangedTaskCount": 2,
  "createdTaskCount": 2,
  "supersededTaskCount": 1,
  "preservedCompletedTaskCount": 1,
  "mismatchCount": 1
}
```

| 필드 | 집계 기준 |
| --- | --- |
| updatedTaskCount | 대체하지 않고 내용·기간·마감 등 적용 결과가 실제 바뀐 기존 TODO 수. version·적용 개정 번호만 갱신한 건은 제외 |
| deadlineChangedTaskCount | updatedTaskCount 중 최종 dueDate가 바뀐 수. 새로 생성·대체된 업무는 제외 |
| createdTaskCount | 이번 재계산에서 새로 저장한 업무 수 |
| supersededTaskCount | 이번에 대체 표시한 기존 TODO 수 |
| preservedCompletedTaskCount | 대상 과정·템플릿 범위에서 그대로 보존한 DONE/REVIEWED 수 |
| mismatchCount | 이번 변경으로 새로 기록한 완료 업무 불일치 수. 같은 변경·업무의 중복 기록 제외 |

건수는 담당자 수가 아니라 task 수다. 마감 변경 안내에는 deadlineChangedTaskCount를 사용한다.
완료 업무는 현재 내용·마감을 덮어쓰지 않고 불일치 기록으로 구분한다.
CSV도 같은 재계산 규칙을 사용한다. [CSV 계약](course-import.md)을 따른다.

## 2. 담당자 홈 집계

현재 배정 과정과 기존 할 일 조회 권한으로 집계한다. 리더 홈은 아래 별도 API를 사용한다.

`GET /api/home/assignee?businessId=1&scope=mine&selectedDate=2026-11-04&month=2026-11&coursePage=0&courseSize=20&alertPage=0&alertSize=20`

businessId 필수, scope=mine/all(기본 mine), selectedDate는 KST 오늘, month는 선택일의 연월이 기본이다.
courseId는 내 과정 목록의 선택 필터, courseSort=deadline/name(기본 deadline)은 과정 정렬이다. 이 두 조건은 알림·달력·날짜별 업무 집계에 영향을 주지 않는다.
scope는 할 일 조회 권한을 따르며 all도 자신의 배정 과정 안에서만 허용한다. 타 영역 열람은 보는 담당자 영역의 allowCrossAreaView 설정을 따르며 N 담당자는 전체 보기 전환을 표시하지 않는다. month는 YYYY-MM, 페이지 크기는 1~100이다.
서버가 KST today와 임박 기준 dueSoonBusinessDays를 함께 반환한다.

```json
{
  "today": "2026-11-04",
  "dueSoonBusinessDays": 2,
  "summary": {"todayCount": 0, "overdueCount": 0, "dueSoonCount": 0},
  "alerts": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0},
  "calendar": [],
  "dayTasks": {"mineCount": 0, "otherCount": 0},
  "courses": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0}
}
```

- 집계는 페이지에 포함된 일부가 아닌 접근 가능한 전체 대상에서 계산한다. 삭제·보관·대체 업무와 ALWAYS는 업무 건수·알림·진행률에서 제외한다.
- summary/alerts는 scope와 무관하게 자신의 배정 업무 중 TODO 기준이다. todayCount는 오늘 마감, overdueCount는 오늘 이전, dueSoonCount는 오늘부터 임박 N영업일 이하 마감이다. N은 `HOME_DUE_SOON_BUSINESS_DAYS`(기본 2, 0~30)로 지정한다. 오늘은 0일이며 다음 날부터 주말·등록 공휴일을 제외하고 센다. todayCount는 dueSoonCount에도 포함된다.
- alerts items는 할 일 응답 구조다. 기한 지남 → 오늘 → 임박 순, 각 그룹에서 dueDate/id 오름차순이다. 7일 내 마감 화면 표시는 별도 upcoming 분류로 표현하며 임박 건수와 중복 집계하지 않는다.
- calendar 원소는 `{"date":"2026-11-04","incompleteCount":2,"overdueCount":2}`이다. 요청 month와 scope 기준, TODO 최종 마감일별 집계이며 0건 날짜는 생략한다.
- dayTasks는 selectedDate의 TODO 기준 mineCount/otherCount다. 실제 목록은 할 일 API에 같은 날짜 범위·scope를 전달해 페이지 조회한다. mine에서는 otherCount=0이다.
- courses items는 `course`(기존 과정 기본 정보), `completedCount`, `totalCount`, `nextTask`로 구성한다. `course.assignees`는 선택 범위에서 조회 가능한 영역만 포함한다. `course.isReadOnly`는 과정 정보 수정 제한이며 업무 처리 상태와 별개다. 종료일 경과 과정도 집계에 유지한다.
- DONE/REVIEWED는 완료, TODO는 미완료다. scope에 따라 자신의 영역 또는 조회 가능한 전체 영역을 집계한다.
- nextTask는 그 과정에서 자신의 영역인 TODO 중 가장 빠른 dueDate/id의 할 일 또는 null이다. 과정은 nextTask.dueDate 오름차순(null 마지막), id 오름차순이다.
- courseSort=name이면 과정명·id 오름차순이다.
- 업무가 없는 배정 과정은 0/0 진행률과 nextTask=null로 포함한다. 배정 과정이 없으면 빈 페이지·빈 달력과 0건 요약을 반환한다.

선택 사업이 없거나 비활성이면 404, 입력·페이지 범위가 잘못되면 400을 반환한다. 응답은 `Cache-Control: no-store`이며 기본값은 coursePage/alertPage=0, courseSize/alertSize=20이다.

### 리더 홈 집계

`GET /api/home/leader?businessId=1&alertPage=0&alertSize=20&reviewPage=0&reviewSize=20&coursePage=0&courseSize=20&recordPage=0&recordSize=20`

활성 관리자·리더만 호출한다. businessId는 필수 활성 사업 ID이며 각 목록은 독립적으로 페이지 조회한다.
선택 courseId와 courseSort=deadline/name(기본 deadline)은 과정 목록에만 적용한다.
페이지는 0부터, 크기는 1~100이고 기본값은 각각 0/20이다. 응답은 `Cache-Control: no-store`다.

```json
{
  "today": "2026-11-13",
  "dueSoonBusinessDays": 2,
  "summary": {
    "overdueCount": 0,
    "dueSoonCount": 0,
    "pendingReviewCount": 0,
    "overdueByArea": []
  },
  "alerts": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0},
  "pendingReviews": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0},
  "activeCourseCount": 0,
  "courses": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0},
  "records": {"items": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0}
}
```

- 관리자·리더 역할의 조회 범위로 집계한다. 복수 역할의 담당자·열람 전용 범위를 추가하지 않는다.
  영역 리더의 자기 조직 타 영역은 알림에 포함할 수 있지만 확인 대기는 실제 처리 영역으로 제한한다.
  폐쇄 조직은 기존 리더 조회·확인 범위를 따른다.
- 보관 과정·대체 업무·ALWAYS는 제외한다. 종료일이 지난 과정은 유지한다.
- overdueCount는 오늘 이전 마감 TODO, dueSoonCount는 오늘부터 N영업일까지 마감 TODO다.
  KST·임박 설정·휴일 계산은 담당자 홈과 같다. 전체 건수는 페이지와 무관하다.
- overdueByArea는 기한 지난 업무가 있는 영역만 `areaId/areaName/count`로 반환하며 영역 ID순이다.
  0건 영역의 화면 표시는 선택 목록과 함께 구성한다.
- alerts는 조회 가능한 기한 지남·임박 TODO를 dueDate/id 오름차순으로 반환한다.
  pendingReviews는 확인 필요 DONE 중 관리자·리더 처리 범위에 해당하는 업무를 ID 오름차순으로 반환한다.
  items는 공통 할 일 응답이며 현재 조직 정보·공동 담당자·실제 완료자·시각·version을 포함한다.
  canReviewInArea로 확인 범위 안인지, canReview로 현재 확인 버튼을 활성화할지 판정한다.
- pendingReviewCount는 pendingReviews.totalElements와 같다. 실제 처리는 [확인 API](tasks.md)를 사용한다.

- activeCourseCount는 조회 가능한 보관되지 않은 과정 중 `startDate ≤ today ≤ endDate`인 수다.
  과정 필터·정렬·페이지와 무관하다.
- courses.items는 `course`(기존 과정 응답), `orgUnitClosed`, `areas`, `overdueCount`, `nextTask`다.
  course.assignees에는 조회 가능한 영역의 공동 담당 배정만 포함한다.
  areas는 조회 가능한 영역만 `areaId/areaName/canReview/completedCount/totalCount`로 반환한다.
  canReview는 업무 상태와 별개인 영역 확인 권한이다.
  DONE·REVIEWED를 완료로 센다. 비활성 영역의 기존 업무도 유지하며 조회 가능한 빈 영역은 0/0이다.
  범위 밖 영역은 생략한다. 업무·배정이 없는 조회 가능 과정도 0/0·nextTask=null로 반환한다.
- nextTask는 조회 가능한 TODO 중 마감이 오늘 이후인 가장 빠른 dueDate/id 업무다.
  기한 지난 업무는 overdueCount에만 포함한다. deadline 정렬은 nextTask.dueDate 오름차순(null 마지막), 과정 ID순이다.
  name 정렬은 과정명·ID순이다. nextTask는 기존 할 일 응답이다.
- records.items는 `task`(기존 할 일 응답), `orgUnitId/orgUnitName/orgUnitClosed`, `canReview`, `completionMemo`다.
  현재 DONE·REVIEWED 중 취소되지 않은 완료 이력이 있는 업무만 반환하며,
  유효한 완료 시각 내림차순·완료 이력 ID 내림차순이다. 취소된 예전 완료는 제외하고 재완료 기록을 사용한다.
  completionMemo는 현재 유효한 완료 메모다. task와 래퍼의 canReview는 공통 할 일 응답과 같은 판정이다.
  전체 감사 이력·취소 이력은 기존 할 일 이력 API로 조회한다.

리더 역할이 없으면 403, 없는/비활성 사업은 404, 잘못된 입력·페이지 범위는 400이다.

## 3. 사업·조직·영역·배정 후보 선택 목록

사업·조직·영역·문서 종류 이름·표시 순서·숨김 설정은 [목록 관리 API](list-management.md)를 따른다.

사업 선택 목록은 승인된 활성 사용자에게 제공한다. 조직·영역은 기본 관리자 등록용이며 `purpose=read`로 현재 조회 범위의 선택 목록을 받는다.
courseId 없는 배정 후보 조회는 관리자만 허용하며, courseId를 전달하면 대상 과정의 배정 변경 권한을 검사한다.

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/options/businesses` | 접근 가능한 활성 사업 |
| GET | `/api/options/org-units?businessId=1` | 등록용 또는 현재 조회 범위의 조직 |
| GET | `/api/options/areas?businessId=1` | 등록용 또는 현재 조회 범위의 영역 |
| GET | `/api/options/user-areas` | 관리자·조직 단위 리더의 사용자 승인·설정용 활성 영역 |
| GET | `/api/admin/assignee-candidates?businessId=1&orgUnitId=1&areaId=1&page=0&size=20` | 등록·배정 변경 후보 |

options 응답은 `{"items":[{"id":"1","name":"사업 1"}]}` 형태다.
사업 선택 목록은 역할 유무와 관계없이 승인된 활성 사용자에게 모든 활성 사업을 제공한다.
역할의 조직·영역 범위와 과정 배정은 실제 조회·처리 API에서 검사하며 사업 선택으로 권한을 확대하지 않는다.
사업이 없으면 빈 배열이며 응답은 `Cache-Control: no-store`다. 승인 대기는403 APPROVAL_REQUIRED, 비활성 계정은403 ACCOUNT_INACTIVE다.
사업·조직·영역은 sortOrder/id 오름차순, 후보는 name/id 오름차순이다.
조직·영역의 `purpose`는 registration(기본값) 또는 read다. registration은 관리자 전용이며 활성·미폐쇄 조직과 활성 영역을 반환한다.
read는 활성 사용자가 `scope=mine|all`(기본 all)로 선택 사업의 비보관 과정에서 조회 가능한 조직·영역을 받는다.
현재 배정과 기존 업무 조회 권한을 적용하며, 업무가 없는 과정·조회 가능한 비활성/폐쇄 항목도 포함한다. 대상이 없으면 빈 목록이다.
두 목록은 표시 순서·ID순이며 응답은 `no-store`다. 예: `/api/options/areas?businessId=1&purpose=read&scope=all`.
조직·영역은 전역 설정이며 businessId와 소속 관계를 가정하지 않는다. 요청 사업은 활성 여부를 검사한다.

사용자 관리용 `user-areas`는 활성 관리자·소속 조직이 있는 활성 조직 단위 리더만 조회하며 사업 ID 없이 모든 활성 영역의 ID·이름을 반환한다.
과정 유무와 무관하고 표시 순서·ID 오름차순, 빈 목록은 `items=[]`, 응답은 `no-store`다.
선택 목록 조회는 역할 부여·업무 처리 권한을 확대하지 않는다.

후보 조회는 관리자 또는 대상 범위의 배정 변경 권한을 가진 리더만 허용한다.
기존 과정 재배정은 courseId를 추가로 받으며 해당 과정의 사업·조직과 요청 조건이 일치해야 한다.
관리자는 종료 과정 예외용 후보도 조회할 수 있다. 리더는 전체 배정 조회가 허용되고, 종료되지 않은 과정에서 자신의 처리 영역에 기존 INACTIVE 배정이 있어야 한다. 보관 과정은 409, 없는 과정은 404, 과정 조건 불일치는 400이다.
기존 과정의 사업·조직은 활성 선택 목록 여부 대신 저장된 과정 기준으로 확인한다. 새로 배정할 영역과 후보는 활성 상태여야 하며 실제 저장 시에도 권한·후보를 다시 검사한다.
후보는 ACTIVE이고 해당 조직·영역의 ASSIGNEE 역할을 가진 사용자다. 결과는 id/name/email/orgUnitId/areaIds를 가진 페이지 목록이다.
키워드 q는 선택이며 이름·이메일 부분 검색, trim 후 최대 100자다. 후보 검색 결과가 없으면 빈 페이지다.
검색은 대소문자를 구분하지 않으며 `%`·`_`도 와일드카드가 아닌 문자 그대로 처리한다. 후보 사용자 소속과 ASSIGNEE 역할 범위 조직이 모두 orgUnitId와 일치하고 해당 areaId의 사용자 영역 연결이 있어야 한다.
areaIds는 후보의 활성 영역만 숫자 ID 오름차순으로 반환한다. 복수 역할이 있어도 후보는 사용자당 한 번만 반환한다.
이미 배정된 비활성 사용자는 후보 목록에서 제외하되 과정 상세의 기존 배정에는 남긴다.
배정 표시·종료 과정 교체는 [과정·템플릿 API](courses-and-templates.md)의 **5. 영역별 담당 배정 교체** 절을 따른다.
선택 목록은 변경 허가를 대신하지 않는다. 등록·변경 요청에서 활성 여부와 관계·권한을 다시 검사한다.

## 4. 오류

400 VALIDATION_ERROR: 날짜·필드·범위·후보 조건 오류. 403 ACCESS_DENIED: 역할·대상 범위 위반.
404 NOT_FOUND: 경로 대상 없음. 409 CONFLICT: 오래된 version·중복 휴일·변경 불가능한 보관 대상·종료일 경과 과정의 정보 수정·출처 위반.
기존 인증·Origin 오류 및 공통 오류 응답을 유지한다. 내부 재계산 실패는 500 INTERNAL_ERROR이며 트랜잭션을 롤백한다.
