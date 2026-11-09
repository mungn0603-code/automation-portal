# 일정 변경·홈 집계·선택 목록 API 초안

상태: 일정·홈은 설계 초안(일정 수정·종료 과정 관리자 예외 미구현) · 관리자 선택 목록·신규 배정 후보 GET은 구현

인증·ID·날짜·공통 오류는 [과정 API](courses-and-templates.md), 할 일 응답·권한은 [할 일 API](tasks.md)를 따른다.
운영 요구를 구현하기 위한 경로·필드·동기 처리 방식은 팀 설계 초안이다.

## 1. 일정·템플릿·공휴일 변경

| 메서드 | 경로 | 권한·용도 |
| --- | --- | --- |
| PATCH | `/api/admin/courses/{courseId}` | 관리자, 과정 정보·일정 변경 초안. 담당자·조직 단위 리더의 일정 수정 경로는 구현 전 확정 |
| PATCH | `/api/admin/templates/{templateId}` | 관리자, 템플릿 변경 |
| GET | `/api/holidays?from=2026-11-01&to=2026-11-30&page=0&size=100` | 활성 사용자, 공휴일·회사 휴무일 조회 |
| POST | `/api/admin/holidays` | 관리자, 수동 휴무일 등록 |
| PATCH | `/api/admin/holidays/{holidayId}` | 관리자, 수동 휴무일 변경 |
| DELETE | `/api/admin/holidays/{holidayId}?version=0` | 관리자, 수동 휴무일 삭제 |

### 과정 변경

시작일·종료일 수정 권한은 [과정 API의 일정 수정 권한](courses-and-templates.md#과정-일정-수정-권한--구현-예정)을 따른다.
해당 과정 배정 담당자·해당 과정 조직의 조직 단위 리더·관리자가 수정할 수 있고, 영역 리더 또는 열람 전용 역할만으로는 수정할 수 없다.
담당자·조직 단위 리더에게 이름·정원 변경이나 관리자용 과정 조회 권한을 부여하지 않는다.
아래 요청은 기존 관리자용 과정 변경 초안이다. 비관리자의 일정 수정 경로·요청·응답 구조는 구현 전에 확정하며 현재 호출 가능한 API가 아니다.

```json
{
  "version": 0,
  "name": "예시 과정 1",
  "startDate": "2027-02-01",
  "endDate": "2027-04-30",
  "capacity": 30
}
```

version 필수, 나머지는 변경할 필드만 받는다. name/startDate/endDate는 명시적 null 불가, capacity=null은 정원 제거다.
종료일 경과에 따른 과정 정보 수정 제한은 과정 API를 따른다. 변경 직전의 저장된 종료일과 현재 KST 날짜로 판정한다.
이미 종료일이 지난 과정은 일반 PATCH에서 종료일을 미래로 연장하는 요청도 409 CONFLICT로 거부한다. 요청값으로 날짜 검사를 우회하지 않는다.
종료일 오입력 정정은 관리자만 사유 필수로 허용하는 별도 예외이며 아직 미구현이다. 변경 전후 값·처리자·시각·사유를 보존하고 미완료만 재계산한다. 완료 이력·스냅샷은 유지하며 CSV로 이 예외를 적용하지 않는다. 예외의 요청 경로·사유 필드와 권한 응답은 구현 전에 확정한다.
종료일 당일까지는 기존 권한·version 검사를 적용한다.
최소 하나의 변경 필드를 지정한다. 사업·외부 키·조직 이동과 담당 배정은 이 요청으로 변경하지 않는다.
날짜·이름·정원 검증은 등록 규칙과 같다. 날짜가 실제로 달라지면 lengthType을 다시 계산하고 scheduleRevision을 증가시킨다.
성공은 200과 `{"course":{...},"recalculation":{...}}`이며 course는 과정 API 응답과 같다.

### 템플릿 변경

version 필수. 등록 필드 중 businessId/templateKey를 제외한 필드와 isActive를 선택적으로 받는다.
생략한 필드는 유지하고, 선택 필드의 명시적 null은 값을 제거한다. 필수 필드는 null 불가다.
변경 후 전체 필드 조합에 등록 검증을 적용한다. 성공 시 version과 revision을 증가시킨다.
성공은 200과 `{"template":{...},"recalculation":{...}}`다.
기존 템플릿의 내용·마감 규칙 변경은 기존 미완료에도 반영한다. 이후 등록 과정에만 적용하는 방식이 아니다.
비활성화 시 기존 미완료는 대체 이력으로 보존하고 활성 목록에서 제외한다. 완료 기록은 유지한다.
활성화 및 유형 변경 시 필요한 미완료 발생분을 생성하되 기존 완료 발생분을 중복 생성하지 않는다.
ALWAYS에 메모 이력이 있으면 해당 task와 메모를 보존하고, 유형 변경으로 생기는 일반 업무는 별도 task로 만든다.

### 공휴일·회사 휴무일

등록은 `{"date":"2026-11-05","name":"회사 휴무일"}`이며 date/name 필수, name은 trim 후 1~100자다.
source=MANUAL과 version=0은 서버가 설정한다. 성공은 201과 `{"holiday":{...},"recalculation":{...}}`다.
holiday는 id/date/name/source/version을 가진다. PATCH는 version 필수와 선택 date/name을 받는다.
수정은 200과 같은 구조, 삭제는 200과 `{"recalculation":{...}}`를 반환한다.
동일 date/source 중복은 409다. API 출처 행은 수동 수정·삭제할 수 없다.
조회 from/to는 필수이고 from ≤ to, page/size는 과정 API 규칙을 따른다. date/source/id 오름차순의 페이지 목록을 반환한다.
같은 날짜에 API·MANUAL 행이 있으면 둘 다 조회하지만 영업일 계산에서는 한 휴일로 취급한다.
공공데이터 자동 갱신도 동일 재계산 규칙을 적용한다. 외부 제공 API 호출·스케줄러 설정은 HTTP 수동 변경 요청과 분리한다.

### 공통 재계산 규칙

- 과정 일정 변경은 해당 과정, 템플릿 변경은 해당 템플릿을 적용한 과정, 휴일 변경은 영향을 받는 미완료 업무를 대상으로 한다.
- 과정 정보 수정의 종료일 제한을 업무 처리나 공통 규칙 변경에 의한 재계산 제한으로 확대하지 않는다. 템플릿·휴일 변경은 종료일 경과만으로 대상을 제외하지 않고 기존 미완료 재계산 규칙을 적용한다.
- TODO만 다시 계산한다. DONE/REVIEWED의 내용·기간·마감·보정·처리 스냅샷은 유지한다.
- 월 주기는 새 과정 일정에서 다시 나눈다. 남은 미완료 발생분을 재구성하고 더 이상 유효하지 않은 TODO는 삭제 대신 대체 표시한다. 완료 발생분은 원래 기간으로 보존하며 새 번호에 옮기지 않는다.
- 새 주기와 완료 주기의 대응은 기간으로 비교한다. 같은 기간의 완료 업무를 다시 만들지 않고, 기간이 달라 겹치거나 새 규칙과 불일치하면 관리자·범위 내 리더에게 불일치 알림을 남긴다.
- 불일치 알림의 조회와 해결 권한을 구분한다. 영역 리더만 가진 사용자는 자기 조직의 다른 영역 알림을 조회만 할 수 있고 지정 영역의 알림만 해결할 수 있다. 조직 단위 리더·복수 역할 합산·관리자 범위는 과정 API의 권한표를 따른다.
- 해결 표시는 완료 확인과 별개다. 해결자·시각·메모를 보존하며 원래 완료 기록이나 새 계산 결과를 덮어쓰지 않는다.
- 재계산은 적용 대상 템플릿 버전·주기·선택 오프셋·휴일 집합을 사용하며 보정 전후 날짜와 사유를 저장한다. 주기 자체는 보정하지 않고 과정 종료일 뒤 마감도 유지한다.
- 변경 전후·처리자·시각·재계산 결과를 감사 기록에 남긴다. 완료 이력은 다시 작성하지 않는다.
- 초안은 변경과 재계산을 한 트랜잭션으로 동기 처리한다. 실패 시 원래 변경도 롤백한다. 동시 완료·일정 변경은 같은 업무를 잠그고 처리하며 상태/version을 다시 확인한다.
- 공휴일 자동 수집 실패는 기존 휴일 집합을 유지하며 성공한 갱신만 반영한다. 부분 재계산 상태를 노출하지 않는다.

recalculation은 다음 구조다. 건수는 그 요청에서 실제로 처리한 task 기준이다.

```json
{
  "updatedTaskCount": 3,
  "createdTaskCount": 2,
  "supersededTaskCount": 1,
  "preservedCompletedTaskCount": 1,
  "mismatchCount": 1
}
```

## 2. 담당자 홈 집계

`GET /api/home/assignee?businessId=1&scope=mine&selectedDate=2026-11-04&month=2026-11&coursePage=0&courseSize=20&alertPage=0&alertSize=20`

businessId 필수, scope=mine/all(기본 mine), selectedDate는 KST 오늘, month는 선택일의 연월이 기본이다.
courseId는 내 과정 목록의 선택 필터, courseSort=deadline/name(기본 deadline)은 과정 정렬이다. 이 두 조건은 알림·달력·날짜별 업무 집계에 영향을 주지 않는다.
scope와 조회 권한은 할 일 API를 따른다. 담당자의 전체 보기는 보는 담당자 영역의 allowCrossAreaView 설정으로 제한하며 자신의 배정 과정 안에서만 허용한다. 기본 mine이며 N 담당자는 전체 보기 전환을 표시하지 않는다. month는 YYYY-MM, 페이지 크기는 1~100이다.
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
- summary/alerts는 scope와 무관하게 자신의 배정 업무 중 TODO 기준이다. todayCount는 오늘 마감, overdueCount는 오늘 이전, dueSoonCount는 오늘부터 임박 N영업일 이하 마감이다. N은 서버 설정이며 예시 2로 고정하지 않는다.
- alerts items는 할 일 응답 구조다. 기한 지남 → 오늘 → 임박 순, 각 그룹에서 dueDate/id 오름차순이다. 7일 내 마감 화면 표시는 별도 upcoming 분류로 표현하며 임박 건수와 중복 집계하지 않는다.
- calendar 원소는 `{"date":"2026-11-04","incompleteCount":2,"overdueCount":1}`이다. 요청 month와 scope 기준, TODO 최종 마감일별 집계이며 0건 날짜는 생략한다.
- dayTasks는 selectedDate의 mineCount/otherCount다. 실제 목록은 할 일 API에 같은 날짜 범위·scope를 전달해 페이지 조회한다. mine에서는 otherCount=0이다.
- courses items의 isReadOnly는 과정 정보 수정 제한이다. 개별 할 일의 isReadOnly와 구분한다. 종료일 경과 과정도 조회 범위에는 유지하며, 읽기 전용 판정만으로 업무를 완료 처리하거나 집계에서 제외하지 않는다.
- courses items는 과정 기본 정보와 completedCount/totalCount/nextTask를 가진다. DONE/REVIEWED는 완료, TODO는 미완료다. scope에 따라 자신의 영역 또는 조회 가능한 전체 영역을 집계한다.
- nextTask는 그 과정에서 자신의 영역인 TODO 중 가장 빠른 dueDate/id의 할 일 또는 null이다. 과정은 nextTask.dueDate 오름차순(null 마지막), id 오름차순이다.
- courseSort=name이면 과정명 오름차순 후 id 오름차순이다. scope=all에서도 조회 불가능한 영역은 진행률에 포함하지 않는다.
- 배정 과정이 없으면 빈 페이지·빈 달력과 0건 요약을 반환한다. 알림 0건은 오류가 아니다. 완료·배정·취소·재계산 후 재조회하면 새 결과를 반환한다.

## 3. 사업·조직·영역·배정 후보 선택 목록

현재 작업 브랜치는 options의 세 GET과 관리자 신규 과정 등록용 담당 배정 후보 GET을 구현했다.
일반 사용자별 options 범위, 리더·기존 과정의 재배정 후보 조회는 아직 미구현이다. 현재 비관리자의 options·후보 조회는 403 ACCESS_DENIED이며, 후보 조회에 courseId를 전달하면 400 VALIDATION_ERROR다.

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/options/businesses` | 접근 가능한 활성 사업 |
| GET | `/api/options/org-units?businessId=1` | 신규 과정 등록에 선택 가능한 활성·미폐쇄 조직 |
| GET | `/api/options/areas?businessId=1` | 해당 사업 화면에서 선택 가능한 활성 영역 |
| GET | `/api/admin/assignee-candidates?businessId=1&orgUnitId=1&areaId=1&page=0&size=20` | 등록·배정 변경 후보 |

options는 활성 사용자에게 서버의 접근 범위 안에서만 제공하며 `{"items":[{"id":"1","name":"사업 1"}]}` 형태다.
사업·조직·영역은 sortOrder/id 오름차순, 후보는 name/id 오름차순이다.
조직 선택 목록은 현재 관리자 신규 과정 등록용으로 폐쇄 조직을 제외한다. 기존 폐쇄 조직 과정의 조회 범위와는 구분한다.
현재 조직·영역은 전역 설정이므로 businessId만으로 별도의 소속 관계를 가정하지 않는다. 사업 접근 권한과 사용자 범위로 제한한다.
후보 조회는 관리자 또는 대상 범위의 배정 변경 권한을 가진 리더만 허용한다.
기존 과정 재배정은 courseId를 추가로 받으며 해당 과정의 사업·조직과 요청 조건이 일치해야 한다.
후보는 ACTIVE이고 해당 조직·영역의 ASSIGNEE 역할을 가진 사용자다. 결과는 id/name/email/orgUnitId/areaIds를 가진 페이지 목록이다.
키워드 q는 선택이며 이름·이메일 부분 검색, trim 후 최대 100자다. 후보 검색 결과가 없으면 빈 페이지다.
검색은 대소문자를 구분하지 않으며 `%`·`_`도 와일드카드가 아닌 문자 그대로 처리한다. 후보 사용자 소속과 ASSIGNEE 역할 범위 조직이 모두 orgUnitId와 일치하고 해당 areaId의 사용자 영역 연결이 있어야 한다.
areaIds는 후보의 활성 영역만 숫자 ID 오름차순으로 반환한다. 복수 역할이 있어도 후보는 사용자당 한 번만 반환한다.
이미 배정된 비활성 사용자는 후보 목록에서 제외하되 과정 상세의 기존 배정에는 남긴다.
과정 응답의 영역별 assignees[].users는 id/name/status를 가진다. 화면은 INACTIVE인 사용자에 ‘비활성’을 표시한다. 현재 제공 필드는 과정 API의 지원 범위를 따른다.
기존 배정 userIds는 저장 요청에 사용하고 users는 표시용이다. 신규 후보에는 비활성 사용자를 섞지 않는다.
종료일이 지난 과정은 기존 배정을 조회할 수 있지만 일반 배정 변경은 읽기 전용 기준에 따라 거부한다. 관리자 사유 필수 교체 예외는 과정 API의 구현 예정 정책을 따른다. 재배정 후보에 보여도 실제 변경 허가는 별도로 검사한다.
선택 목록은 변경 허가를 대신하지 않는다. 등록·변경 요청에서 활성 여부와 관계·권한을 다시 검사한다.

## 4. 오류

400 VALIDATION_ERROR: 날짜·필드·범위·후보 조건 오류. 403 ACCESS_DENIED: 역할·대상 범위 위반.
404 NOT_FOUND: 경로 대상 없음. 409 CONFLICT: 오래된 version·중복 휴일·변경 불가능한 보관 대상·종료일 경과 과정의 정보 수정·출처 위반.
기존 인증·Origin 오류 및 공통 오류 응답을 유지한다. 내부 재계산 실패는 500 INTERNAL_ERROR이며 트랜잭션을 롤백한다.

## 5. 저장 구조

V3의 템플릿 version과 V4의 생성 당시 템플릿 버전·마감 보정 상세 저장 구조는 추가돼 있다. 상시 메모는 V8에서 처리 이력·할 일 version과 분리해 저장한다. 휴일 version, 태그·연결 문서 관계, 보관 상태, 재계산 불일치 알림에 필요한 나머지 저장 구조는 후속 Flyway로 추가한다.
isReadOnly는 현재 날짜·기존 상태로 계산하며 별도 종료 상태 컬럼을 만들지 않는다. 사용자 이름·상태도 현재 사용자 정보에서 조회한다.
적용된 V1~V4를 수정하지 않는다. 이 초안은 해당 필드·테이블이나 HTTP API가 구현되었다는 의미가 아니다.
