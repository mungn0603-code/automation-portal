# 과정·템플릿·담당 배정 API

## 현재 지원 범위

| 구현됨 | 미구현·후속 설계 |
| --- | --- |
| 템플릿 등록·조회·설정/활성 수정·기준 종류 전환, 과정 등록·목록·상세·이름/정원 수정 | — |
| 일정 수정·종료일 정정·이력, 배정 조회·일반/종료 과정 교체·진행/배정 필터, 과정 삭제·보관·복원 | — |
| [CSV 미리보기·적용·취소](course-import.md) | 본인 인계·타 조직 대리 지정 |

할 일 처리는 [할 일 API](tasks.md), 일정·재계산·선택 목록은 [일정·홈 API](schedule-and-home.md)를 따른다.

### 프론트의 과정 version 연동

| 작업 | version 조회 |
| --- | --- |
| 이름·정원 수정 | 관리자 과정 상세의 course.version |
| 일정 수정·종료일 정정 | schedule-context의 course.version |
| 배정 교체 | assignment-context의 course.version |

- 조회한 version을 그대로 전송하고 성공 후 서버 응답값으로 갱신한다. 직접 증가시키지 않는다. 무변경 성공은 version이 유지된다.
- 정보·일정·배정은 같은 과정 version을 공유한다. scheduleRevision은 일정 개정 번호이며 대체할 수 없다.
- 409이면 최신 정보·권한을 조회해 사용자 확인 후 요청을 재구성한다. version만 바꿔 자동 재시도하지 않는다.
- 409는 종료·보관·동일 값의 관리자 예외 요청에서도 발생하므로 모두 동시 수정으로 안내하지 않는다.

### 과정 응답 구조

- 과정 응답의 `isReadOnly`는 서버가 판정한 과정 정보 수정 제한이다. 할 일의 `isReadOnly`와 별개다.
- 과정 응답은 orgUnitId와 현재 조직명 orgUnitName을 제공한다.
- 응답의 `assignees[]`는 `areaId/areaName/userIds`와 표시용 `users` 배열을 가진다. 각 사용자는 `id/name/email/status`를 제공하며 비활성 담당자도 포함한다.
- 등록·배정 교체 **요청**은 기존 `areaId/userIds` 그대로이며 표시용 사용자 객체를 요청으로 받지 않는다.
- 할 일 상세의 공동 담당자 목록은 [할 일 응답](tasks.md)의 `task.assignees`를 따른다.

## 1. 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| 인증 | 기존 세션 쿠키. 호출 방식은 [인증 API](auth.md)의 CORS·쿠키 규칙을 따름 |
| ID | JSON 문자열. 사업·조직·영역·사용자는 이름 대신 ID로 참조 |
| 날짜 | `YYYY-MM-DD`. 서버 내부는 LocalDate, 업무 날짜는 KST 기준 |
| 시각 | 시각 필드를 제공할 때는 시간대 오프셋이 있는 ISO 8601 문자열 |
| JSON | camelCase, 빈 목록은 `[]`, 없는 선택값은 `null` |
| 오류 | [공통 오류 응답](errors.md)의 code/message/fieldErrors 형태 |
| 서버 계산 | lengthType, 월 주기, 할 일 마감, 보정 사유는 서버가 결정 |

### 권한

- 활성 사용자의 세션이 필요하며, 서버에서 역할과 대상 범위를 검사한다.
- 과정·템플릿 등록은 관리자만 할 수 있다.
- 비활성 담당자의 미완료 업무 재배정은 관리자·리더가 할 수 있다.
- 권한 거부는 403을 반환하며 로그인 상태를 유지한다.
- 이 문서의 템플릿 GET과 관리용 과정 GET은 관리자용이다. 리더·담당자의 업무 조회는 할 일 API의 범위 검사를 적용한다. 리더의 배정 교체는 허용된 재배정 범위만 대상으로 하며 관리자용 GET 권한을 부여하지 않는다.
- 리더의 배정 변경 화면은 `GET /api/courses/{courseId}/assignment-context`에서 과정 version과 현재 배정을 조회한다. 조회 허용만으로 배정 변경 권한을 부여하지 않는다.

### 과정 일정 수정 권한

과정 시작일·종료일 변경은 해당 과정 전체 영역의 미완료 업무 재계산에 적용한다.
종료일 당일까지 다음 권한을 적용하며, 서버는 저장 직전에 현재 역할·배정·과정 version을 검사한다.

| 역할 | 시작일·종료일 수정 범위 |
| --- | --- |
| 관리자 | 전체 과정 |
| 담당자 | 현재 ASSIGNEE 역할 범위 안에서 자신이 배정된 과정. 해당 과정의 어느 영역에든 현재 배정되어 있어야 함 |
| 조직 단위 리더 | ORG_UNIT 리더 역할에 지정된 조직의 과정 |
| 영역 리더 역할만 가진 사용자 | 수정 불가. 자기 조직 또는 다른 영역의 조회 권한만으로 일정 변경 권한을 부여하지 않음 |
| 열람 전용 | 수정 불가 |

복수 역할은 허용 범위를 합산한다. 영역 리더·열람 전용 역할이 함께 있어도 별도의 담당자·조직 단위 리더·관리자 권한을 충족하면 해당 범위에서 수정할 수 있다.
이 권한은 시작일·종료일 수정에 한정하며 과정 이름·정원 변경, 과정·템플릿 등록, 관리자용 GET 또는 담당 배정 변경 권한을 부여하지 않는다.
종료 과정은 아래 관리자 예외만 허용한다. 일정 수정용 조회·변경·이력과 종료일 정정 요청은 [일정·홈 API](schedule-and-home.md)의 **과정 일정 변경** 절을 따른다.

### 종료일 경과 시 읽기 전용

KST 오늘 > endDate이면 course.isReadOnly=true다. 종료일 당일까지는 기존 권한으로 수정하며 별도 종료 상태·처리 API는 없다.

- 종료 과정의 일반 정보·일정·배정 변경과 CSV 변경은 409 또는 행 오류다. 신규 등록은 과거 날짜도 허용한다.
- 관리자만 사유를 남겨 종료일 정정·종료 과정 배정 교체를 할 수 있다. 가능 여부는 canCorrectEndDate·canReplaceEndedAssignments로 판단한다.
- 종료일 정정은 미완료만 재계산하고, 배정 교체는 마감을 유지한다. 모두 완료 이력·스냅샷·실제 처리자를 보존한다.
- 과정 종료일·업무 마감일 경과만으로 할 일 완료·확인·취소·상시 메모를 제한하거나 데이터를 삭제·보관하지 않는다. 종료일 뒤 마감되는 월 주기 업무도 유지한다.
- isReadOnly=false는 변경 권한을 뜻하지 않는다. 요청마다 현재 역할·범위·날짜·version과 보관/대체 여부를 검사한다.
- 보관과 종료는 별개다. 복원한 뒤에도 종료일에 따른 과정 수정 제한은 유지한다.

### 리더의 조회·확인 범위

| 범위 | 조회 | 완료 확인·불일치 알림 해결 |
| --- | --- | --- |
| 조직 단위 리더의 자기 조직 | 전체 영역 허용 | 전체 영역 허용 |
| 영역 리더만 가진 사용자의 자기 조직 | 전체 영역 허용 | 지정 영역만 허용 |
| 영역 리더로 지정된 다른 조직의 해당 영역 | 허용 | 허용 |
| 다른 조직의 나머지 영역 | 별도 권한이 없으면 거부 | 별도 권한이 없으면 거부 |
| 폐쇄된 조직의 과정 | 리더·관리자 허용, 담당자·열람 전용 불가 | 기존 폐쇄 조직의 리더·관리자 처리 허용 규칙 적용 |

영역 리더의 지정 영역은 역할의 `area`로 판정한다. 담당·열람용 `user.areas`와 구분하며 담당 영역을 추가해도 리더 범위는 늘어나지 않는다.
조직 단위·영역 리더 역할을 함께 가진 사용자는 각 역할의 허용 범위를 합산한다.
조회·확인 권한은 과정·템플릿 등록·배정 변경 권한을 부여하지 않는다. 불일치 조회·해결 표시는 [불일치 API](task-issues.md)를 따른다. 조회와 실제 처리 범위를 구분하며 VIEWER는 해결할 수 없다.

## 2. API 목록

| 메서드 | 경로 | 용도 | 상태 |
| --- | --- | --- | --- |
| GET | `/api/admin/templates?businessId=1&page=0&size=20` | 사업의 템플릿 목록 | 구현 |
| GET | `/api/admin/templates/{templateId}` | 템플릿 상세 | 구현 |
| POST | `/api/admin/templates` | 템플릿 항목 등록 | 구현 |
| GET | `/api/admin/courses?businessId=1&page=0&size=20` | 사업의 과정 목록 | 구현 |
| GET | `/api/admin/courses/{courseId}` | 과정과 영역별 담당 배정 조회 | 구현 |
| GET | `/api/admin/courses/{courseId}/changes?page=0&size=20` | 통합 변경 이력·마지막 수정자·시각 | 구현 |
| POST | `/api/admin/courses` | 과정 등록과 할 일 자동 생성 | 구현 |
| PATCH | `/api/admin/courses/{courseId}` | 이름·정원 수정 | 구현 |
| PUT | `/api/admin/courses/{courseId}/assignees` | 과정의 전체 담당 배정 교체 | 구현 |
| GET | `/api/courses/{courseId}/assignment-context` | 관리자·허용 범위 리더의 배정 변경용 정보 조회 | 구현 |
| PUT | `/api/admin/courses/{courseId}/ended-assignees` | 관리자, 종료 과정의 사유 필수 배정 교체 | 구현 |
| DELETE | `/api/admin/courses/{courseId}?version=0` | 처리 이력에 따라 실제 삭제 또는 보관 | 구현 |
| POST | `/api/admin/courses/{courseId}/restore` | 보관 과정 복원 | 구현 |
| GET | `/api/admin/tags?businessId=1&page=0&size=20` | 템플릿 태그 선택 목록 | 구현 |
| POST | `/api/admin/tags` | 사업별 태그 등록 | 구현 |
| PATCH | `/api/admin/tags/{tagId}` | 이름·활성 상태 수정 | 구현 |
| GET | `/api/documents?businessId=1&page=0&size=20` | 문서 선택에 재사용하는 공개 문서 목록 | 구현 |

## 3. 템플릿 등록

`POST /api/admin/templates`

### 요청 예시

```json
{
  "businessId": "1",
  "templateKey": "T1-01",
  "areaId": "1",
  "title": "예시 업무 1",
  "phase": "준비",
  "referenceType": "COURSE_START",
  "defaultOffsetDays": -42,
  "longOffsetDays": -56,
  "shortOffsetDays": -35,
  "performer": "담당자",
  "systemName": null,
  "displayText": null,
  "tagIds": [],
  "documentIds": [],
  "requiresReview": true,
  "sortOrder": 0
}
```

| 필드 | 입력 규칙 |
| --- | --- |
| businessId, areaId | 필수. 존재하고 활성인 사업·영역 |
| templateKey | 필수, trim 후 1~100자. 같은 사업 안에서 고유 |
| title | 필수, trim 후 1~255자 |
| phase | 선택, 최대 50자 |
| referenceType | COURSE_START / COURSE_END / MONTH_END / ALWAYS |
| defaultOffsetDays | 선택 정수. 모든 과정에 공통으로 적용할 달력일 오프셋 |
| longOffsetDays, shortOffsetDays | 선택 정수. 장단기별 달력일 오프셋, 음수·0 허용 |
| performer, systemName, displayText | 선택 문자열. 빈 문자열은 null로 정규화 |
| requiresReview | boolean, 생략 시 false |
| sortOrder | 정수, 생략 시 0 |
| tagIds | 같은 사업의 태그 ID, 최대 100개. 생략·null이면 빈 목록 |
| documentIds | 최대 100개 문서 ID. 생략·null은 빈 목록. 선택·연결 규칙은 8절 |

등록 시 revision=1, version=0, isActive=true는 서버가 지정한다.

### 기준일·오프셋

- COURSE_START는 과정 시작일, COURSE_END는 과정 종료일, MONTH_END는 **월 주기의 종료일**을 기준일로 사용한다.
- 기본 오프셋과 장단기 오프셋이 함께 있으면 해당 장단기 값을 우선한다. 해당 값이 없으면 기본값을 사용한다.
- 날짜 기준 템플릿은 defaultOffsetDays가 있거나 longOffsetDays와 shortOffsetDays가 둘 다 있어야 한다. 부분 조건별 값과 기본값을 함께 주는 경우에도 이 선택 순서를 적용한다.
- ALWAYS는 세 오프셋을 모두 null로 받는다. 마감 없이 과정당 하나 생성하고 완료·리더 확인 대상에서 제외한다. requiresReview=true는 입력 오류다.

### 성공 응답 예시

`201 Created`, `Location: /api/admin/templates/11`

```json
{
  "template": {
    "id": "11",
    "businessId": "1",
    "templateKey": "T1-01",
    "areaId": "1",
    "title": "예시 업무 1",
    "phase": "준비",
    "referenceType": "COURSE_START",
    "defaultOffsetDays": -42,
    "longOffsetDays": -56,
    "shortOffsetDays": -35,
    "performer": "담당자",
    "systemName": null,
    "displayText": null,
    "tagIds": [],
    "documentIds": [],
    "requiresReview": true,
    "sortOrder": 0,
    "revision": 1,
    "version": 0,
    "isActive": true
  }
}
```

GET 상세도 같은 template 구조를 사용하며 비활성 템플릿도 ID로 조회할 수 있다.
수정은 [일정·홈 API](schedule-and-home.md)의 **템플릿 변경** 절을 따르며 조회한 version을 전송한다.
태그·연결 문서의 선택·연결 규칙은 8절을 따른다.

## 4. 과정 등록

`POST /api/admin/courses`

### 요청 예시

```json
{
  "businessId": "1",
  "externalKey": "C-EXAMPLE-01",
  "orgUnitId": "1",
  "name": "예시 과정 1",
  "startDate": "2027-01-31",
  "endDate": "2027-03-31",
  "capacity": 30,
  "assignees": [
    {"areaId": "1", "userIds": ["3", "4"]},
    {"areaId": "2", "userIds": []}
  ]
}
```

| 필드 | 입력 규칙 |
| --- | --- |
| businessId, orgUnitId | 필수. 존재하는 사업·조직 참조 |
| externalKey | 필수, trim 후 1~100자. 시스템 전체 고유 |
| name | 필수, trim 후 1~255자 |
| startDate, endDate | 필수 날짜. startDate ≤ endDate |
| capacity | 선택, null 또는 0 이상 정수 |
| assignees | 선택 배열, 생략 시 []. 형식은 5절 |

lengthType은 요청으로 받지 않는다. 서버가 양끝을 포함한 달력 일수로 계산한다.
180일 이상은 LONG, 180일 미만은 SHORT이며 주말·공휴일도 일수에 포함한다.
scheduleRevision=1, version=0, 보관/삭제 상태 없음은 서버가 지정한다.
신규 등록의 사업·조직·배정 영역은 활성 상태여야 한다.
폐쇄된 조직에는 신규 과정을 등록할 수 없으며 `400 VALIDATION_ERROR`, field=`orgUnitId`로 거부한다.
이 제한은 신규 등록에 적용하며 기존 폐쇄 조직 과정의 조회·처리 권한은 변경하지 않는다.

### 등록과 할 일 생성

과정·배정·할 일은 함께 저장하며 실패 시 전체 롤백한다. 해당 사업의 활성 템플릿으로 담당자 없는 영역도 생성한다.

| 기준 | 생성 수 |
| --- | --- |
| COURSE_START / COURSE_END / ALWAYS | 항목당 1개 |
| MONTH_END | 항목당 월 주기 수 |

날짜 기준은 선택 오프셋을 더한 뒤 이전 영업일로 보정하고 당시 템플릿 버전·내용·기간·날짜·보정 사유를 보존한다.
월 주기 자체는 보정하지 않으며 마지막 마감이 과정 종료일 뒤여도 유지한다. 상세는 [마감일 보정 계약](deadline-adjustment.md)을 따른다.
활성 템플릿이 없으면 generatedTaskCount=0이다.

### 성공 응답 예시

`201 Created`, `Location: /api/admin/courses/21`

예시는 월 주기 업무 2건과 단일 업무 2건을 생성한 경우다.

```json
{
  "course": {
    "id": "21",
    "businessId": "1",
    "externalKey": "C-EXAMPLE-01",
    "orgUnitId": "1",
    "orgUnitName": "조직 단위 1",
    "name": "예시 과정 1",
    "startDate": "2027-01-31",
    "endDate": "2027-03-31",
    "capacity": 30,
    "lengthType": "SHORT",
    "scheduleRevision": 1,
    "version": 0,
    "archivedAt": null,
    "isReadOnly": false,
    "assignees": [
      {
        "areaId": "1",
        "areaName": "영역 1",
        "userIds": ["3", "4"],
        "users": [
          {"id": "3", "name": "담당자 A", "email": "a@example.com", "status": "ACTIVE"},
          {"id": "4", "name": "담당자 B", "email": "b@example.com", "status": "ACTIVE"}
        ]
      },
      {"areaId": "2", "areaName": "영역 2", "userIds": [], "users": []}
    ]
  },
  "generatedTaskCount": 4
}
```

같은 externalKey로 다시 등록하면 409 CONFLICT를 반환한다.

## 5. 영역별 담당 배정 교체

### 배정 변경용 정보 조회

`GET /api/courses/{courseId}/assignment-context`

관리자 또는 전체 배정 조회가 허용되는 처리 범위의 리더만 호출한다. 일부 영역만 조회 가능한 사용자는 403이다.
200 응답은 과정 version·현재 배정·permissions를 제공한다. 변경 권한·후보는 저장 시 다시 검사한다.

```json
{
  "course": {
    "id": "21",
    "businessId": "1",
    "orgUnitId": "1",
    "orgUnitName": "조직 단위 1",
    "version": 0,
    "isReadOnly": false,
    "assignees": [
      {
        "areaId": "1",
        "areaName": "영역 1",
        "userIds": ["3", "4"],
        "users": [
          {"id": "3", "name": "담당자 A", "email": "a@example.com", "status": "ACTIVE"},
          {"id": "4", "name": "담당자 B", "email": "b@example.com", "status": "ACTIVE"}
        ]
      },
      {"areaId": "2", "areaName": "영역 2", "userIds": [], "users": []}
    ]
  },
  "permissions": {"canReplaceAssignments": true, "canReplaceEndedAssignments": false}
}
```

- users는 userIds와 같은 사용자를 ID 오름차순으로 제공하며 현재 이름·이메일·상태(ACTIVE/INACTIVE/PENDING)를 반환한다. 조직명·영역명은 현재 표시 이름이다. INACTIVE는 화면에 ‘비활성’으로 표시한다.
- 비활성 사용자·영역의 기존 배정도 유지한다. 신규 후보에는 ACTIVE만 제공한다.
- 없는 과정은 404다. 보관 과정의 현재 배정은 관리자만 읽기 전용으로 조회하며 두 배정 변경 권한은 모두 false다. 리더의 보관 과정 조회는 409다. 종료 과정의 일반 교체는 불가하다.
- canReplaceAssignments는 보관되지 않은 과정에서 종료일 당일까지 현재 역할로 변경 가능한 배정이 있을 때 true다. canReplaceEndedAssignments는 종료된 비보관 과정의 관리자만 true다.
- 리더의 전체 조회는 활성 영역과 현재 배정된 비활성 영역 모두를 읽을 수 있어야 허용한다. 교체 가능 표시는 활성 처리 영역의 INACTIVE 배정이 있을 때 제공한다.

### 전체 배정 교체

`PUT /api/admin/courses/{courseId}/assignees`

```json
{
  "version": 0,
  "assignees": [
    {"areaId": "1", "userIds": ["3", "4"]},
    {"areaId": "2", "userIds": []}
  ]
}
```

- 종료일이 지난 과정의 일반 배정 교체는 409 CONFLICT다. 관리자 사유 필수 예외는 1절의 관리자 예외 정책을 따른다. 조회 시점 이후 종료일이 경과한 경우도 변경 직전에 재검사한다.
- 요청의 assignees는 이 과정의 **전체 배정 목록**이다. 생략한 영역과 userIds=[]인 영역은 미배정으로 만든다. assignees 자체는 필수이며 []는 모든 배정 해제다.
- 추가·삭제되는 모든 배정에 변경 권한이 있어야 한다. 권한 밖의 기존 배정을 생략해 삭제할 수 없다.
- 같은 areaId 또는 같은 영역 안의 userId 중복은 400을 반환한다. 한 영역에 여러 사용자를 배정할 수 있다.
- 새 배정 후보는 ACTIVE이며 해당 과정 조직·영역의 ASSIGNEE 역할을 가진 사용자다. 기존 비활성 배정을 그대로 유지할 수는 있지만 새로 추가할 수는 없다.
- 관리자는 전체 영역의 일반 배정을 변경한다. 리더는 전체 배정 조회가 허용되는 과정에서 자신의 처리 범위 안에 있는 비활성 담당자 배정만 교체한다. 정상 담당자의 기존 배정이나 권한 밖 영역을 변경할 수 없다. 교체하는 영역에는 정상 후보가 최소 한 명 남아야 한다.
- 리더의 처리 범위는 1절의 확인 범위를 따르되, 종료 과정 예외는 관리자만 허용한다. 일정 수정의 조직 단위 리더 제한을 영역별 재배정 권한과 혼동하지 않는다.
- 배정 변경 전후와 처리자·시각을 기록한다. 배정 변경만으로 할 일을 복제하거나 완료 상태·과거 처리자 기록을 변경하지 않는다.
- 미완료 할 일은 새 배정 기준으로 노출한다. 공동 담당은 동일 할 일을 공유하고, 한 명이 완료하면 그 할 일은 완료된다.
- version·충돌 처리는 이 문서의 **프론트의 과정 version 연동** 절을 따른다.
- 과정·배정 수정과 감사 기록은 한 트랜잭션으로 처리한다. 월 주기·마감은 배정 변경만으로 재계산하지 않는다.
- 실제 차이만 과정 version을 증가시키며 유지되는 배정의 ID·생성 시각과 업무 version·스냅샷을 보존한다.

성공 응답은 `200`과 `{"course":{...},"permissions":{...},"assignmentChange":{"changedAreaCount":1,"assignmentChangedTaskCount":2}}`다.
course와 permissions는 assignment-context의 최소 구조를 사용하며, 현재 과정 version과 저장 후 권한을 반환한다.
changedAreaCount는 담당자 집합이 실제 바뀐 영역 수, assignmentChangedTaskCount는 그 영역의 기존 비대체 TODO 수다.
공동 담당자가 여러 명 바뀌어도 같은 업무는 한 번만 센다. DONE/REVIEWED와 새로 생성된 업무는 포함하지 않는다.
동일한 전체 배정을 다시 보내면 두 건수는 0이며 version·감사 기록을 늘리지 않는다. 이때도 현재 권한·상태·version은 검사한다.
배정 교체 응답은 최소 구조다. 관리자 상세는 4절의 전체 course를 반환하며 미배정 영역은 생략한다.

### 종료 과정 관리자 배정 교체

`PUT /api/admin/courses/{courseId}/ended-assignees`

일반 전체 배정 교체의 version/assignees에 필수 reason을 추가한다. reason은 trim 후 1~1000자다.
관리자만 호출하고 저장된 종료일이 KST 오늘보다 이전인 과정에서만 허용한다. 아직 종료되지 않았거나 보관된 과정은 409다.
배정 후보·중복·전체 목록 검증은 일반 교체와 같으며, 종료일·업무 마감은 변경하지 않는다.
실제 배정이 바뀌지 않는 요청은 409다. 변경 전후·실제 처리자·시각·사유를 보존하고 일반 교체와 같은 성공 응답을 반환한다.
완료 이력·처리 당시 스냅샷·원래 처리자는 유지한다. 현재 assignees 표시가 바뀌어도 완료 당시 담당자로 덮어쓰지 않는다.

본인 인계·후보가 없는 조직의 타 조직 대리 지정은 미지원이다. 기간·원배정 복귀·대리인 권한을 포함한 별도 후속 계약으로 다룬다.

## 6. 목록 조회

businessId는 필수다. page는 0부터 시작하며 기본값은 0, size는 1~100이며 기본값은 20이다.
접근 가능한 사업 범위에서 조회한다.
과정은 state=active(기본) 또는 archived로 보관 여부를 선택하고 ID 내림차순으로 반환한다. 템플릿은 sortOrder 오름차순 후 ID 오름차순으로 반환한다.
템플릿 목록의 state는 active(기본)·inactive·all이며, 비활성 템플릿은 state=inactive 또는 all로 조회한다.

```json
{
  "items": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0
}
```

과정 items의 원소는 4절의 course, 템플릿 items의 원소는 3절의 template 구조다.

### 과정명·외부 키 검색과 조직 필터

`GET /api/admin/courses?businessId=1&q=예시&orgUnitId=1&page=0&size=20`

- q는 선택이며 과정명 또는 외부 키의 부분 일치로 검색한다. 대소문자는 구분하지 않고 앞뒤 공백을 제거하며 생략·공백은 검색하지 않는다. %·_는 와일드카드가 아닌 일반 문자다.
- orgUnitId는 선택이며 지정한 조직의 과정만 조회한다. 기존 과정 확인을 위해 비활성·폐쇄 조직도 지정할 수 있고, 잘못된 ID·없는 조직은 400의 orgUnitId 필드 오류다.
- 검색과 조직 필터를 함께 지정하면 두 조건을 모두 적용한다. 사업·state 조건과 ID 내림차순 정렬은 유지한다.
- 필터를 먼저 적용한 뒤 페이지와 전체 건수를 계산한다. 일치하는 과정이 없으면 빈 items와 전체 건수 0을 반환한다.

### 과정 통합 변경 이력

`GET /api/admin/courses/{courseId}/changes?page=0&size=20`

활성 관리자만 조회한다. 기존 `schedule-changes`의 권한·응답은 유지하며 이 경로가 리더·담당자의 조회 범위를 확대하지 않는다.
보관 과정도 관리자 상세와 동일하게 조회할 수 있으며, 없거나 실제 삭제된 과정은 404다. page는 0부터, size는 기본 20·1~100이며 범위를 넘는 페이지는 빈 items를 반환한다.

```json
{
  "lastModifiedBy": {"id":"1","name":"관리자","role":"ADMIN"},
  "lastModifiedAt": "2026-11-12T03:00:00Z",
  "items": [{
    "id":"120", "source":"COURSE_UPDATE", "importJobId":null,
    "changes":[{"field":"name","before":"이전 과정명","after":"변경 과정명"}],
    "actor":{"id":"1","name":"관리자","role":"ADMIN"},
    "reason":null, "createdAt":"2026-11-12T03:00:00Z"
  }],
  "page":0, "size":20, "totalElements":1, "totalPages":1
}
```

- items는 변경 시각·이력 ID 내림차순이다. source는 COURSE_UPDATE / COURSE_ASSIGNMENTS_UPDATE / COURSE_ENDED_ASSIGNMENTS_UPDATE / SCHEDULE_UPDATE / END_DATE_CORRECTION / CSV_IMPORT / COURSE_ARCHIVE / COURSE_RESTORE다.
- changes는 실제 달라진 name·capacity·orgUnitId·startDate·endDate·assignees·archivedAt의 전후 값만 포함한다. capacity는 정수 또는 null, assignees는 저장 당시 영역별 userIds·users 구조이며 나머지는 문자열이다. 당시 이름·상태를 현재 배정으로 덮어쓰지 않는다. 예전 감사에 저장되지 않은 areaName·email은 null이며 현재 값으로 보충하지 않는다.
- actor와 lastModifiedBy의 이름은 현재 이름, role은 변경 당시 저장된 역할이다. 시스템 변경의 처리자와 저장되지 않은 역할은 null이다.
- reason은 종료일 정정·종료 과정의 예외 배정 교체에 저장된 사유다. 일반 정보·일정·배정 변경과 CSV 변경은 null이며 일반 배정 사유 입력을 새로 지원하지 않는다.
- CSV는 같은 작업에서 해당 과정의 정보·조직·배정·일정 변경을 한 이력으로 반환하며 importJobId를 제공한다. 일정 전용 감사와 중복 집계하지 않고, 기존 작업 전체 감사가 없는 일정 감사도 조회한다.
- 최초 등록·동일 값 저장·CSV의 신규 등록/무변경 행은 변경 이력에 포함하지 않는다. 감사에 남지 않은 과거 변경의 처리자·시각을 추정하지 않는다.
- lastModifiedBy·lastModifiedAt은 요청 페이지와 무관한 최신 변경이며, 조회 가능한 변경 이력이 없으면 모두 null이다. 과정 목록·상세 응답에 이 필드가 추가되는 것은 아니므로 마지막 수정 표시는 이 응답을 사용한다.
- 한 응답의 최신 변경·건수·항목은 같은 DB 스냅샷을 사용하며 성공 응답은 Cache-Control: no-store다.

### 과정 진행·배정 상태 필터

과정 목록 GET에서 아래 조건을 지원한다. state는 active(미보관, 기본)·archived(보관)를 지원하며 다른 값은 400이다.
state는 보관 여부, progressStatus는 날짜 기준 진행 상태이므로 서로 구분한다.

| 쿼리 | 값·의미 |
| --- | --- |
| progressStatus | 선택 UPCOMING/ONGOING/ENDED. 생략 시 전체 진행 상태 |
| hasUnassignedArea | 선택 true/false. 대상 영역 중 배정이 비어 있는 영역의 존재 여부 |
| hasInactiveAssignee | 선택 true/false. 현재 배정에 INACTIVE 사용자가 한 명 이상 있는지 |
| needsAssignmentReview | 선택 true/false. 미배정 영역 또는 INACTIVE 담당자가 있는지 |

UPCOMING은 KST 오늘 < 시작일, ONGOING은 시작일 ≤ 오늘 ≤ 종료일, ENDED는 종료일 < 오늘이다.
미배정 판정 대상은 해당 사업의 활성 템플릿에 등장하는 활성 영역과 현재 배정된 영역의 합집합이다.
대상 영역이 하나도 없으면 hasUnassignedArea=false다. 비활성 담당자가 배정되어 있으면 미배정으로 세지 않는다.
사용자가 보기 편하게 현재 배정의 비활성 사용자는 그대로 반환한다. PENDING을 INACTIVE로 임의 해석하지 않는다.
시안의 ‘배정 확인 필요한 것만 보기’ 체크박스는 `needsAssignmentReview=true`로 연결한다. 체크 해제 시 이 쿼리를 생략한다. false를 보내면 배정 확인이 필요하지 않은 과정만 반환한다.
needsAssignmentReview 안에서는 미배정·비활성 담당자를 OR로 판정하며, 개별 필터와 검색·조직·진행 상태는 AND로 결합한다.
생략한 불리언은 제한하지 않으며 false도 조건으로 적용한다.
필터는 페이지 조회와 totalElements/totalPages 계산 전에 서버에서 동일하게 적용한다.
정렬·page/size는 기존 목록 계약을 유지한다.

## 7. 과정 삭제·보관·복원

### 삭제·보관

`DELETE /api/admin/courses/{courseId}?version=0`을 지원한다.

관리자만 호출할 수 있다. DELETE는 version 쿼리가 필수이며 오래된 값은 409다.
완료·확인·취소 또는 상시 메모 이력이 하나라도 있으면 과정·할 일·배정·이력을 보존하고 보관한다.
이력이 없으면 연관된 미처리 할 일·배정을 포함해 실제 삭제한다. 삭제 감사 기록은 별도로 남긴다.
동시 완료·메모 등록과 경합해도 먼저 저장된 처리 이력을 보존한다.

성공은 200과 `{"courseId":"21","disposition":"ARCHIVED"}` 또는 `DELETED`다.
보관 중에는 일반 목록·홈 집계·알림에서 제외하고 업무·배정·일정 변경을 거부한다.

### 보관 과정 조회

관리자 목록에 `state=archived`를 지정하면 보관 과정만 반환한다. 검색·조직·진행·배정 필터와 페이지 계산은 미보관 목록과 같다.
과정 목록·상세의 `archivedAt`은 보관 시각이며 미보관이면 null이다. 보관 상세는 현재 배정을 유지하고 `isReadOnly=true`다.
보관 과정의 상세·할 일·처리 이력은 관리자만 조회할 수 있다. 통합 변경 이력의 `COURSE_ARCHIVE`·`COURSE_RESTORE`는 `archivedAt` 변경과 실제 처리자를 제공한다.

### 복원

복원은 `POST /api/admin/courses/{courseId}/restore`, body는 `{"version":1}`이다.
조회한 보관 과정 version이 필요하다. 생략·null·음수·지원하지 않는 필드는 400이다.
보관 해제와 version 갱신 후 200과 `{"course":{...},"recalculation":{...}}`를 반환한다.
보관 중 바뀐 템플릿·휴일을 미완료에 재적용한다. 상시 업무 표시도 현재 규칙에 맞추며 비활성 템플릿의 업무는 대체 표시한다. 완료 이력·스냅샷·상시 메모 원본은 유지한다.
사업·조직이 비활성이면 409로 거부한다. 폐쇄 조직은 복원해도 리더·관리자 조회 제한을 유지한다.
실제 삭제된 과정은 복원할 수 없으며 404다. 이미 보관된 과정의 삭제와 보관되지 않은 과정의 복원은 409다.
실패하면 삭제·보관·복원과 업무 반영·감사 기록을 모두 되돌린다.

## 8. 템플릿 태그·연결 문서

**문서 연결과 태그 등록·목록·템플릿 연결을 지원한다.**

문서 선택에는 `GET /api/documents?businessId=...`를 재사용한다. 선택 사업 또는 전체 사업 공통의 미삭제 문서를
기존 문서 목록 응답 형식과 ID 내림차순으로 제공한다. FILE·LINK 모두 연결할 수 있으며 색인 완료를 요구하지 않는다.

템플릿 등록·PATCH의 documentIds는 최대 100개의 중복 없는 문자열 ID다.
새로 연결하는 문서는 해당 활성 사업에 공개된 미삭제 문서여야 한다.
PATCH에서 생략은 유지, []는 전체 해제, null은 400이다. 기존 연결 문서가 삭제되거나 공개 범위가 바뀌어도
다른 설정을 저장하거나 기존 연결을 유지할 수 있으며, 연결을 제거한 뒤 다시 추가할 때는 새 연결 조건을 검사한다.
응답의 documentIds는 ID 오름차순이다.

할 일 생성 시 연결 ID를 별도로 보존하고, 템플릿 변경은 기존 비보관 과정의 TODO에 반영한다.
DONE·REVIEWED는 당시 연결을 유지하며 현재 템플릿과 다르면 불일치를 기록한다.
완료 취소로 TODO가 되면 기존 재계산 규칙에 따라 현재 연결을 반영한다.
할 일 목록·상세의 documents는 id/title/available 배열이다. 삭제·접근 불가 문서는 ID를 보존하되
available=false·title=null로 반환하고 URL·본문은 제공하지 않는다. 실제 파일 열람은 현재 문서 권한을 다시 검사한다.

템플릿 등록·PATCH의 tagIds는 같은 사업에 등록된 최대 100개의 중복 없는 문자열 ID다.
등록 시 생략·null은 빈 목록이다. PATCH는 생략 시 유지, []는 전체 해제, null은 400이다.
응답은 ID 오름차순이며 순서만 바꾼 요청은 변경으로 처리하지 않는다. 다른 사업·없는 태그와 새 비활성 태그 연결은 tagIds 필드의 400 오류다.
기존 비활성 태그는 생략·유지할 수 있으며, 해제한 뒤 다시 연결하려면 활성 상태여야 한다.
할 일 생성 시 태그 ID·이름을 복사하고 템플릿 변경은 미완료에 반영한다. 완료·확인 건은 당시 태그를 보존하며
차이는 불일치로 기록한다. 완료 취소 후에는 현재 태그를 반영한다. 할 일 목록·상세는 당시 태그를 표시하며 tagId로 필터링할 수 있다. 입력·응답은 [할 일 API](tasks.md)를 따른다.

`POST /api/admin/tags`는 활성 관리자용 `{"businessId":"1","name":"정산"}`이며 이름은 trim 후 1~50자,
사업 안에서 같은 이름은 409다. 등록 성공은 201과 `{"tag":{"id":"1","businessId":"1","name":"정산","isActive":true,"version":0}}`다.
`GET /api/admin/tags`는 활성 관리자용이며 businessId가 필수다. 활성 사업의 태그를 이름·ID 오름차순으로 반환한다. state=active가 기본이며 inactive/all로 비활성 태그도 관리할 수 있다.
목록 응답은 `{items,page,size,totalElements,totalPages}`이며 page=0, size=20이 기본값이고 size는 1~100이다.
없는 사업·비활성 사업은 businessId 필드의 400 오류다. 변경 요청에는 허용된 Origin이 필요하다.
`PATCH /api/admin/tags/{tagId}`는 활성 관리자가 현재 version과 name 또는 isActive를 보낸다.
예: `{"version":0,"name":"정산 자료"}` 또는 `{"version":1,"isActive":false}`.
생략은 유지, 명시적 null은 400이며 변경할 필드가 하나 이상 필요하다. 같은 값은 버전·감사를 늘리지 않는다.
오래된 버전과 같은 사업의 이름 중복은 409, 없는 태그는 404다. 소속 사업은 변경할 수 없다.

이름 변경은 연결된 템플릿의 개정을 올리고 비보관 과정의 미완료 업무에 반영한다.
완료·확인 건은 당시 이름을 보존하며 현재 규칙과 차이가 있으면 불일치를 기록한다.
응답은 변경 후 tag와 템플릿 수정 API와 같은 recalculation 건수를 반환한다.

비활성화는 기존 템플릿·업무 연결을 유지하고 새 템플릿 연결만 차단한다.
기존 템플릿에서 생성되는 새 업무에도 유지된 연결을 복사한다. isActive=true로 재활성화할 수 있다.
비활성 태그도 이름을 예약하며 같은 사업에 같은 이름으로 새 등록할 수 없다. 물리 삭제는 지원하지 않는다.

## 9. 오류

기존 인증 오류는 현재 [공통 오류 계약](errors.md)을 따른다.
사용자 세션은 일반 권한 거부·입력 오류·중복만으로 종료하지 않는다.

| HTTP | code | 상황 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | 날짜·필수값·길이·오프셋 조합·배정 후보·중복 입력·페이지 값 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE | 승인 대기·비활성 사용자 |
| 403 | ACCESS_DENIED | 활성 사용자이지만 해당 관리 작업 권한 없음 |
| 403 | ORIGIN_NOT_ALLOWED | 변경 요청 출처 오류 |
| 404 | NOT_FOUND | 경로의 과정·템플릿이 없거나 사용 가능한 대상이 아님 |
| 409 | CONFLICT | 외부 키/사업 내 템플릿 키·태그 이름 중복, 과정/템플릿 version 충돌, 종료일 경과 과정의 정보 수정 |

요청 body의 존재하지 않는 참조 ID는 해당 필드의 400 오류로 반환한다.
외부 키 충돌 오류에는 다른 사업 과정의 상세 내용을 포함하지 않는다.
필드 오류는 assignees[0].userIds처럼 요청 경로를 사용한다.

```json
{
  "code": "VALIDATION_ERROR",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [
    {"field": "endDate", "message": "종료일은 시작일보다 빠를 수 없습니다."}
  ]
}
```

템플릿 마감 계산이 날짜 범위를 벗어나면 시작일 기준은 `startDate`, 종료일·월 주기 기준은 `endDate`의 400 입력 오류를 반환한다.
