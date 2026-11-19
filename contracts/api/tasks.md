# 할 일 조회·처리 API

목록·상세·완료·확인·취소·이력·상시 메모 API는 구현되어 있다. 태그는 생성·반영 당시 ID·이름을 제공하고 연결 문서는 당시 ID와 현재 접근 가능 여부를 제공한다.

생성·공통 규칙은 [과정 API](courses-and-templates.md), 인증은 [인증 API](auth.md), 오류는 [공통 오류](errors.md)를 따른다.
재계산·홈은 [일정·홈 API](schedule-and-home.md)를 따른다.

## 1. API 목록

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/tasks` | 접근 가능한 할 일 목록 |
| GET | `/api/tasks/{taskId}` | 할 일 상세 |
| GET | `/api/tasks/{taskId}/actions` | 처리·취소 이력 |
| POST | `/api/tasks/{taskId}/complete` | 완료 |
| POST | `/api/tasks/{taskId}/review` | 리더 확인 |
| POST | `/api/tasks/bulk-review` | 선택 업무 일괄 확인 |
| POST | `/api/tasks/{taskId}/cancel-completion` | 완료 취소와 연결된 확인 해제 |
| POST | `/api/tasks/{taskId}/cancel-review` | 확인 취소 |
| GET | `/api/tasks/{taskId}/memos` | 상시 업무 메모 이력 조회 |
| POST | `/api/tasks/{taskId}/memos` | 상시 업무 메모 추가 |

## 2. 목록 조회

`GET /api/tasks?businessId=1&scope=mine&page=0&size=20`

| 쿼리 | 규칙 |
| --- | --- |
| businessId | 필수 사업 ID |
| scope | mine / all, 기본 mine. mine은 현재 사용자가 배정된 과정·영역, all은 조회 권한이 있는 전체 범위 |
| courseId, areaId | 선택 ID 필터 |
| tagId | 선택 태그 ID. 현재 템플릿이 아닌 업무에 저장된 태그 기준 |
| dueDateFrom, dueDateTo | 선택 최종 마감일 범위, 양끝 포함. 함께 지정하면 From ≤ To |
| status | 선택 TODO / DONE / REVIEWED |
| page, size | 기본 0 / 20. page ≥ 0, size는 1~100 |

모든 필터는 서버의 접근 범위와 교집합으로 적용한다. 형식이 올바른 없는 태그·다른 사업 태그는 빈 목록을 반환한다. all은 권한 확대 옵션이 아니다.
담당자는 자신에게 지정된 영역의 allowCrossAreaView=true일 때 자신의 배정 과정 안에서 다른 영역을 추가 조회할 수 있다. 조회 대상 업무 영역의 설정으로 판단하지 않는다. 다른 영역 조회는 완료·메모 작성 권한을 부여하지 않는다.

담당자의 소속 영역은 사용자당 1개를 전제로 한다. 영역이 없거나 복수로 지정된 데이터에서는 타 영역 추가 조회를 허용하지 않는다. 현재 배정된 영역 조회와 별도 리더·관리자 권한은 유지한다.

조회 범위는 복수 역할의 허용 범위를 합산한다.

| 역할 | 일반 조직의 조회 범위 |
| --- | --- |
| 관리자 | 전체 |
| 담당자 | ASSIGNEE 역할의 조직 안에서 현재 배정된 과정·영역. 같은 배정 과정의 다른 영역은 보는 담당자의 지정 영역 allowCrossAreaView=true인 경우 추가 허용 |
| 조직 단위 리더 | 리더 역할에 지정된 조직의 전체 영역 |
| 영역 리더 | 사용자 소속 조직의 전체 영역과 다른 조직의 지정 영역 |
| 열람 전용 | VIEWER 역할의 ALL/ORG_UNIT 범위. 담당자 화면 구분이면 사용자 지정 영역과 추가 교집합 |

폐쇄 조직은 실제 LEADER 또는 ADMIN 역할이 있는 사용자만 조회한다. 다른 조직의 리더도 조회할 수 있다.
VIEWER의 관리자·리더 화면 구분만으로 폐쇄 조직을 조회할 수 없다. 보관 과정 상세는 실제 ADMIN 역할만 허용한다.
종료일 경과는 조회 범위를 축소하지 않는다. 조회·scope 판정은 완료·확인·배정 변경 권한을 부여하지 않는다.

보관·삭제 과정과 재계산으로 대체된 할 일은 기본 목록에서 제외한다.
정렬은 dueDate 오름차순(null 마지막), id 오름차순이다.
날짜 범위를 지정하면 마감 없는 상시 업무는 결과에서 제외한다.

응답은 `items`, `page`, `size`, `totalElements`, `totalPages`를 반환한다.
빈 목록은 200과 items=[]다. 각 items 원소는 아래 task 구조를 사용한다.

## 3. 할 일 응답

상세 조회와 변경 성공 응답은 `200`과 다음 구조를 반환한다.

```json
{
  "task": {
    "id": "101",
    "businessId": "1",
    "courseId": "21",
    "courseName": "예시 과정 1",
    "orgUnitId": "1",
    "orgUnitName": "조직 1",
    "orgUnitClosed": false,
    "areaId": "1",
    "areaName": "영역 1",
    "assignees": [
      {"id": "3", "name": "담당자 A", "status": "ACTIVE"},
      {"id": "4", "name": "담당자 B", "status": "INACTIVE"}
    ],
    "isReadOnly": false,
    "supersededByTaskId": null,
    "title": "예시 업무 1",
    "performer": "담당자",
    "systemName": null,
    "displayText": null,
    "tags": [],
    "documents": [],
    "phase": "준비",
    "referenceType": "COURSE_START",
    "requiresReview": true,
    "canReviewInArea": true,
    "canReview": false,
    "occurrenceNo": 0,
    "periodStart": null,
    "periodEnd": null,
    "rawDueDate": "2026-10-05",
    "dueDate": "2026-10-02",
    "shiftReasons": ["WEEKEND", "HOLIDAY"],
    "shiftedDays": 3,
    "shiftDetails": [
      {"date": "2026-10-05", "reasons": ["HOLIDAY"]},
      {"date": "2026-10-04", "reasons": ["WEEKEND"]},
      {"date": "2026-10-03", "reasons": ["WEEKEND", "HOLIDAY"]}
    ],
    "status": "TODO",
    "isMyArea": true,
    "completedBy": null,
    "completedAt": null,
    "reviewedBy": null,
    "reviewedAt": null,
    "completionActionLogId": null,
    "reviewActionLogId": null,
    "version": 0
  }
}
```

- title·phase·referenceType·requiresReview와 날짜 계산 조건은 생성 시 저장한 값을 반환한다. 현재 템플릿 값으로 덮어쓰지 않는다.
- 날짜는 [마감일 보정 계약](deadline-adjustment.md)을 따른다. 조회 때 현재 공휴일로 과거 결과를 재계산하지 않는다.
- 과거 일반 업무에서 보정 상세가 저장되지 않았으면 shiftReasons/shiftDetails=null이다. 미보정을 뜻하는 빈 배열과 구분한다. rawDueDate/dueDate는 저장된 날짜이며 shiftedDays는 두 저장 날짜의 달력 일수 차이다. ALWAYS는 기존대로 빈 배열·0을 반환한다.
- MONTH_END만 occurrenceNo ≥ 1과 periodStart/periodEnd를 가지며, 다른 유형은 0과 null이다.
- ALWAYS는 rawDueDate/dueDate=null, shiftReasons/shiftDetails=[], shiftedDays=0이다. 완료·확인·임박 및 기한 지남 알림·진행률 대상에서 제외하고 6절의 메모 이력을 남긴다.
- assignees는 해당 과정·영역의 **현재 공동 담당자** 배열이며 id/name/status를 반환한다. user ID 오름차순이고 미배정은 []다. 다른 영역의 담당자는 포함하지 않는다.
- 기존 배정의 비활성 사용자도 assignees에 유지한다. status는 ACTIVE / INACTIVE / PENDING이며 INACTIVE는 화면에 ‘비활성’으로 표시한다. 신규 배정 후보 목록의 ACTIVE 제한과 구분한다.
- 담당 배정이 바뀌면 assignees는 현재 배정을 반환한다. 실제 완료·확인 처리자는 completedBy/reviewedBy, 과거 처리자는 이력의 actor로 구분한다.
- supersededByTaskId는 대체 원본에 연결된 현재 업무 ID이며 없으면 null이다. 연결된 업무는 별도 상세 조회로 현재 권한을 검사한다.
- orgUnitId/orgUnitName/orgUnitClosed는 과정의 현재 조직 정보다.
- canReviewInArea는 현재 사용자의 관리자·리더 확인 범위, canReview는 그 범위에서 확인이 필요한 DONE이며 보관·대체·상시 업무가 아닐 때 true다. 화면의 조회 전용 표시와 확인 버튼에 사용하며, 저장 시 권한·상태·버전을 다시 검사한다.
- isReadOnly는 과정의 보관/삭제 또는 할 일 대체 여부에 따른 업무 변경 제한이다. 서버가 판정하며 false여도 현재 사용자에게 변경 권한이 있다는 뜻은 아니다.
- 과정 종료일·업무 마감일 경과만으로 task.isReadOnly=true가 되지 않는다. course.isReadOnly는 과정 정보 수정 제한이므로 할 일 완료·확인·취소 권한을 대신하지 않는다.
- completedBy/reviewedBy는 취소 이력이 연결되지 않은 완료·확인 기록의 실제 actor이며 현재 유효한 처리의 `{"id":"3","name":"담당자 A"}` 또는 null이다. 취소 후에도 원래 처리자는 이력에 보존한다.
- performer/systemName/displayText는 생성 시 저장한 업무 수행자·사용 시스템·표기 문구다. completionActionLogId/reviewActionLogId는 현재 유효한 완료·확인 이력 ID이며 없으면 null이다. 취소 요청의 targetActionLogId로 사용한다.
- tags는 당시 태그의 id/name 배열이며 ID 오름차순이다. 현재 템플릿 연결이 바뀌어도 완료·확인 건의 저장 이름을 유지한다. documents는 생성·반영 당시 연결 ID와 현재 title/available을 가진 배열이다. 접근 불가·삭제 문서는 id/available=false만 반환하고 title은 null로 가린다. URL·본문은 별도 문서 권한 검사 후 제공한다.
- 관리자만 보관 과정의 상세·이력·메모를 조회할 수 있다. 복원 전에는 변경할 수 없다.
- DONE과 REVIEWED는 모두 완료 건수에 포함한다. requiresReview=false인 업무는 DONE으로 완료 처리를 마친다.
- isMyArea는 현재 배정 관계이며 변경 권한 전체를 뜻하지 않는다. 권한은 각 요청에서 서버가 다시 검사한다.
- 프론트는 dueDate와 한국의 오늘 날짜를 기준으로 D-day를 표시한다. 목업의 고정 deadlineLabel/deadlineStatus는 API 필드로 사용하지 않는다.

## 4. 완료·확인·취소

완료·확인·취소는 다음 요청 형식을 사용한다.

```json
{
  "version": 0,
  "requestId": "6fc59a9e-9d29-4f05-a9c4-791de664cc9f",
  "memo": null
}
```

version은 마지막 조회 값인 0 이상 정수, requestId는 요청별 UUID로 필수다.
취소 요청은 추가로 취소 대상의 targetActionLogId 문자열 ID를 필수로 받는다.
memo는 선택 문자열이며 trim 후 최대 500자, 빈 문자열은 null로 정규화한다. targetActionLogId는 양의 Long 범위 문자열 ID다.
처리자·역할·시각은 서버가 결정한다. 완료의 복수 역할은 관리자 → 범위 내 리더 → 배정 담당자 순이며, 확인은 관리자 → 범위 내 리더 순으로 실제 처리 역할을 기록한다. 클라이언트가 다른 사용자를 처리자로 지정할 수 없다.

| 작업 | 상태 전이 | 권한·조건 |
| --- | --- | --- |
| complete | TODO → DONE | 배정된 담당자. 리더·관리자의 대리 완료는 자신의 업무 처리 허용 범위 안에서만 허용 |
| review | DONE → REVIEWED | requiresReview=true인 할 일에 대해 범위 내 리더·관리자. 조직 리더는 지정 조직, 영역 리더는 지정 영역이며 폐쇄 조직은 실제 리더·관리자에게 허용 |
| cancel-completion | DONE 또는 REVIEWED → TODO | 아래 취소 권한표 적용. 연결된 유효 확인도 함께 해제 |
| cancel-review | REVIEWED → DONE | 아래 취소 권한표 적용 |

취소 권한은 원래 처리 당시 기록된 역할과 대상 범위를 함께 검사한다.

| 원래 처리 역할 | 취소 가능 역할 |
| --- | --- |
| ASSIGNEE | LEADER / ADMIN |
| LEADER | ADMIN |
| ADMIN | ADMIN |

담당자는 자신의 완료를 취소할 수 없고 리더도 LEADER로 처리한 자신의 기록을 취소할 수 없다.
REVIEWED 상태의 cancel-completion은 원래 완료와 현재 유효한 확인 **양쪽의 취소 역할·대상 범위**를 검사한다.
둘 중 하나라도 취소 권한이 없으면 403 ACCESS_DENIED로 거부하며 상태·이력을 변경하지 않는다.
targetActionLogId는 해당 작업의 현재 유효한 이력을 가리켜야 한다. 이미 취소되었거나 다른 종류의 이력이면 409다.
공동 담당은 하나의 할 일을 공유한다. 한 명이 완료하면 모두에게 같은 상태를 반환한다.
ALWAYS의 완료·확인·취소 요청은 거부한다. 대체된 할 일·보관/삭제 과정의 변경 요청도 거부한다.
과정 종료일이나 업무 마감일이 지나도 완료·확인·완료 취소·확인 취소는 기존 권한·상태 조건에 따라 허용한다.
권한·version·유효 이력·보관/대체 상태는 변경 트랜잭션 안에서 재검사하며 거부 시 상태·version·이력을 변경하지 않는다.

상태 갱신·version 증가·처리 이력을 하나의 트랜잭션으로 저장한다.
완료 이력에는 당시 업무·날짜·보정 결과 스냅샷을 보존한다.
취소는 원래 이력을 삭제하지 않고 대상 처리 ID, 취소자, 시각과 메모를 추가한다.
완료 취소와 확인 해제도 같은 트랜잭션에서 기록한다.
확인이 연결돼 있으면 CANCEL_COMPLETION과 연결된 CANCEL_REVIEW를 각각 남긴다. 둘 다 실제 요청자의 ID·처리 역할·시각과 원래 대상 이력 ID를 보존한다.
연결된 CANCEL_REVIEW에는 원인이 된 완료 취소의 causedByActionLogId를 기록한다. 원래 완료·확인 기록은 삭제하지 않는다.

### 일정 변경 후 완료 취소

템플릿 영역이 바뀌었으면 기존 task는 이전 영역의 스냅샷으로 대체 보존하고, 활성 템플릿일 때만 새 영역에 필요한 TODO를 생성한다.
취소 응답은 기존 task이며 이전 처리 이력을 새 task로 옮기지 않는다.

| 항목 | 처리 |
| --- | --- |
| 원래 완료 이력 | 당시 스냅샷 보존 |
| 완료 취소 후 마감 | 현재 일정·템플릿·휴일로 재계산. 비활성 템플릿도 취소는 허용하되 결과를 대체 표시 |
| 확인만 취소 | 완료 당시 마감 유지 |
| 월 주기 대응 | 실제 시작·종료일로 비교. 동일 기간 우선, 없으면 유일하게 겹치는 기간 사용. occurrenceNo는 현재 일정 번호 |
| 같은 현재 업무 존재 | 원본을 대체 TODO로 남기고 supersededByTaskId로 연결. 현재 업무의 상태·완료 이력 유지 |
| 대체된 원본 응답 | 기존 기간·마감, isReadOnly=true. 현재 업무는 연결 ID로 별도 권한 검사 후 조회 |
| 기준 종류 변경 | 원본은 당시 기준·기간·마감으로 대체 보존하고 현재 템플릿의 발생분 재구성. 유일한 현재 업무만 연결하며 여러 건이면 연결 ID는 null |
| 같은 월 기준의 대응 기간 없음/여러 개 | 409, 원본 상태·이력 유지 |

템플릿 변경 API의 기준 종류 전환은 아직 지원하지 않는다. 이미 기준이 달라진 업무의 완료 취소는 위 규칙을 따르며, 비활성 템플릿은 새 발생분을 생성하지 않는다. 기존 업무·이력을 삭제하거나 과거 기준으로 되돌리지 않는다.

서로 다른 requestId로 같은 version을 변경하면 하나만 성공하고 나머지는 409다.
요청 내용 비교는 최초 요청의 version과 정규화된 memo를 포함한다. 재전송할 때 version을 새 값으로 바꾸지 않는다.
같은 사용자의 동일 requestId·대상·작업·요청 내용 재전송은 이력을 중복 생성하지 않고 200과 현재 task를 반환한다.
재전송에도 현재 인증·해당 작업의 처리 권한을 검사한다. requestId를 다른 내용이나 다른 작업(완료/확인)에 재사용하면 409다.

## 5. 이력 조회

`GET /api/tasks/{taskId}/actions?page=0&size=20`

할 일 조회 권한을 검사하며 page/size와 목록 응답 형식은 2절과 같다.
createdAt 내림차순, id 내림차순으로 반환한다. 이력이 없거나 마지막 페이지를 넘으면 items=[]다.
상세와 같이 보관 과정은 관리자만 조회하며 대체 업무는 기존 조회 범위를 따른다.
actor.name은 현재 이름, actor.role은 처리 당시 기록된 역할이다. 내부 requestId와 taskSnapshot은 반환하지 않는다.
각 항목은 id, action, actor(id/name/role), targetActionLogId, causedByActionLogId, memo, createdAt을 가진다.
action은 COMPLETE / REVIEW / CANCEL_COMPLETION / CANCEL_REVIEW다.
causedByActionLogId는 완료 취소와 함께 생성된 CANCEL_REVIEW에서 원인 CANCEL_COMPLETION ID를 반환한다. 직접 취소와 V7 이전 미저장 기록은 null이다.
화면은 action과 actor로 누가 완료를 취소했는지 표시하고, 연결된 확인 해제도 별도로 표시한다.
취소된 원래 처리도 조회 결과에 남긴다.

## 6. 상시 업무 메모

완료 처리 없이 언제 업무를 확인했는지 작성자·시각·내용을 누적한다.
ALWAYS에만 사용하며 일반 할 일의 완료 메모는 4절의 memo를 사용한다.

### 등록

`POST /api/tasks/{taskId}/memos`

```json
{
  "requestId": "ddf9df19-532b-470c-a658-b8ce28949606",
  "content": "문의함을 확인했습니다."
}
```

content는 trim 후 1~2000자, requestId는 UUID로 필수다.
배정된 담당자 또는 해당 업무 처리 범위의 리더·관리자가 등록할 수 있다. 열람 전용은 등록할 수 없다.
작성자·처리 역할·작성 시각은 서버가 기록한다. 다른 사용자를 작성자로 지정할 수 없다.
대체된 할 일과 보관/삭제 과정에는 새 메모를 추가할 수 없다. 과정 종료일·업무 마감일 경과만으로 상시 메모 추가를 제한하지 않는다.

성공 시 `201 Created`, `Location: /api/tasks/{taskId}/memos/{memoId}`와 다음 본문을 반환한다.
Location은 생성한 메모의 식별 경로이며 개별 조회 API는 제공하지 않는다.

```json
{
  "memo": {
    "id": "501",
    "taskId": "101",
    "content": "문의함을 확인했습니다.",
    "actor": {"id": "3", "name": "담당자 A", "role": "ASSIGNEE"},
    "createdAt": "2026-11-04T10:00:00+09:00"
  }
}
```

메모 저장은 할 일의 TODO 상태와 version, 마감·진행률을 변경하지 않는다.
서로 다른 요청은 모두 누적하며 메모 수정·삭제 API는 제공하지 않는다.
현재 인증·작성 권한을 검사한 뒤 동일 사용자·requestId·대상·내용이면 현재 조회 권한도 검사하여 기존 메모를 200으로 반환한다.
재전송 판정은 상시 여부·대체·보관 등 신규 저장 상태 검사보다 먼저 수행한다. 저장 뒤 보관·대체되어도 현재 작성·조회 권한이 유지되면 재전송할 수 있다.
보관 과정은 관리자만 기존 결과를 조회할 수 있다. 담당 배정·역할 또는 조회 권한을 잃으면 재전송도 403이며 메모를 추가하지 않는다.
다른 내용에 같은 requestId를 재사용하면 409다. 중복 판정과 저장은 한 트랜잭션으로 처리한다. 메모 requestId는 메모 전체에서 유일하며 완료·확인·취소 요청과는 별도 저장한다.
동일 업무의 동시 요청은 과정→업무 잠금으로 순서를 정하며, 서로 다른 업무에서 같은 UUID를 동시에 쓰면 409로 거부한다.


### 조회

`GET /api/tasks/{taskId}/memos?page=0&size=20`

할 일 조회 권한을 검사한다. 다른 영역 열람 권한만 있는 사용자는 조회만 가능하다.
page/size와 목록 응답 형식은 2절과 같으며 각 items 원소는 위 memo 구조다.
createdAt 내림차순, id 내림차순으로 반환하고 기록이 없으면 items=[]다.
완료·확인 이력인 actions와 별도로 조회한다.

## 7. 오류

| HTTP | code | 상황 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | 필수값·ID·날짜 범위·상태·페이지·UUID·메모 길이 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE | 승인 대기·비활성 사용자 |
| 403 | ACCESS_DENIED | 조회·처리·취소 범위 또는 역할 위반 |
| 403 | ORIGIN_NOT_ALLOWED | 변경 요청 출처 오류 |
| 404 | NOT_FOUND | 없는 할 일 또는 해당 할 일에 속하지 않는 취소 대상 이력 |
| 409 | CONFLICT | 오래된 version, 현재 상태에서 불가능한 작업, 상시 업무 완료·확인·취소, 일반 업무의 상시 메모 API 사용, 대체·보관 업무 변경, requestId 재사용 충돌 |

오류 응답은 공통 code/message/fieldErrors 구조다. 403·409로 로그인 세션을 종료하지 않는다.
충돌 시 프론트는 최신 상세를 다시 조회하고 상태와 실행 가능한 동작을 갱신한다.

## 일괄 확인

`POST /api/tasks/bulk-review` — 관리자·리더가 선택한 업무 1~100건을 확인한다. 변경 요청에는 허용된 Origin이 필요하다.

```json
{
  "items": [
    {"taskId": "101", "version": 1, "requestId": "21000000-0000-0000-0000-000000000001", "memo": "확인"},
    {"taskId": "102", "version": 3, "requestId": "21000000-0000-0000-0000-000000000002", "memo": null}
  ]
}
```

각 항목은 개별 확인의 권한·상태·버전·메모·재전송 규칙을 따른다. 업무 ID와 requestId는 요청 안에서 중복할 수 없다.
한 건이라도 실패하면 이번 요청의 변경은 모두 롤백하며, 이전 요청에서 성공한 확인은 유지한다.

성공 응답은 요청 순서의 `{"items":[...TaskInfo]}`다. 재전송에는 업무별 최초 version·requestId·메모를 유지한다.
개별·일괄 확인 사이에서도 같은 항목의 requestId를 재사용할 수 있으며, 묶음 전체의 UUID는 따로 받지 않는다.

입력·건수·중복 오류는 400 VALIDATION_ERROR, 확인 권한 부족은 403 ACCESS_DENIED, 없는 업무는 404 NOT_FOUND,
오래된 버전·확인 불가 상태·requestId 재사용은 409 CONFLICT다. 인증·계정 상태 오류는 공통 인증 규칙을 따른다.

업무별 처리 오류는 `fieldErrors`에 실패 항목의 0부터 시작하는 인덱스를 전달한다.
예를 들어 두 번째 업무의 버전이 충돌하면 409 응답은 다음과 같다.

```json
{
  "code": "CONFLICT",
  "message": "이미 존재하거나 다른 요청으로 변경된 데이터입니다.",
  "fieldErrors": [{"field": "items[1]", "message": "이미 존재하거나 다른 요청으로 변경된 데이터입니다."}]
}
```

인증·계정 상태나 요청 전체의 오류에는 항목 인덱스가 없을 수 있다.
