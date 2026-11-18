# 목록 관리 API

## 지원 범위

사업·조직·영역·문서 종류의 관리자 목록 조회·추가·이름/표시 순서/숨김 수정, 사업·조직·영역·문서 종류의 미사용 항목 삭제를 지원한다.
부재 대리는 후속 범위다.

활성 ADMIN만 호출하며 관리자 화면 열람 전용 VIEWER는 403이다. 변경 요청에는 허용된 Origin이 필요하다.
응답은 `no-store`이며 사업·조직·영역·문서 종류는 특정 선택 사업과 무관한 전체 기준 정보다.

## 사업 관리

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/businesses?state=all` | 표시 순서·ID 오름차순 관리 목록 |
| POST | `/api/admin/businesses` | 사업 추가 |
| PUT | `/api/admin/businesses/{businessId}` | 이름·순서·활성 상태 교체 |
| DELETE | `/api/admin/businesses/{businessId}?version=0` | 미사용 사업 실제 삭제 |

### 목록·응답

GET의 state는 all(기본)·active·inactive다. 페이지 없이 `{"items":[...]}`를 반환한다.
POST는 201, PUT은 200과 `{"business":{...}}`를 반환한다. 사업 정보 구조는 같다.

```json
{
  "business": {
    "id": "1",
    "name": "사업 1",
    "sortOrder": 0,
    "isActive": true,
    "version": 0,
    "courseCount": 12,
    "isInUse": true
  }
}
```

courseCount는 보관 과정을 포함한 연결 과정 수다. isInUse는 과정 외 참조도 포함한 사용 여부이며 true인 항목은 삭제 대신 숨김을 사용한다.

### 추가·변경

POST는 아래 세 필드를 모두 지정한다. PUT은 현재 version까지 모두 지정하며 속성 생략·null과 미지원 속성은 400이다.

```json
{
  "name": "사업 1",
  "sortOrder": 0,
  "isActive": true
}
```

name은 앞뒤 공백 제거 후 1~100자이며 대소문자를 구분한다. 숨긴 사업도 이름을 예약한다.
sortOrder는 0 이상 정수이며 같은 순서는 ID로 정렬한다. 한 항목의 순서를 바꿔도 다른 항목의 값은 자동 변경하지 않는다.

isActive=false는 일반 `GET /api/options/businesses`에서 숨긴다. true로 다시 표시할 수 있다.
기존 과정·업무·템플릿·문서·지식 연결은 유지하며 비활성 사업에 대한 기존 신규 등록·접근 제한은 그대로 적용한다.
실제 변경만 version과 관리자 감사 기록을 갱신한다. 같은 값은 200이며 버전·감사를 늘리지 않는다.

### 미사용 사업 삭제

현재 version 쿼리는 필수다. 활성·숨김 여부와 무관하게 참조가 없는 사업만 삭제하고 200과 `{"businessId":"1"}`을 반환한다.
삭제 후 해당 이름으로 새 사업을 만들 수 있으며 과거 감사 기록은 유지한다.

과정·템플릿·문서 공개 범위·Q&A 공개 범위·의도 공개 범위·질문 기록·CSV 가져오기 작업·태그 중 하나라도 연결돼 있으면 409다.
보관 과정, 삭제 표시된 문서, 비활성 원본, 취소된 가져오기 작업의 참조도 포함한다. 연결을 자동 해제하거나 함께 삭제하지 않는다.
isInUse는 조회 시점의 값이며 삭제할 때 현재 참조를 다시 확인한다. 동시에 새 참조가 저장된 경우도 외래 키로 보호한다.

### 오류

- 400 VALIDATION_ERROR: 잘못된 ID·state·입력 형식·누락/음수 version
- 401 UNAUTHENTICATED: 로그인 필요
- 403: 관리자 외 역할·승인 대기·비활성 계정·Origin 오류
- 404 NOT_FOUND: 없는 변경 대상 사업
- 409 CONFLICT: 숨긴 사업을 포함한 이름 중복·오래된 version·사용 중인 사업 삭제

409가 발생하면 목록을 다시 조회하고 최신 version으로 변경 여부를 확인한다.

## 조직 단위 관리

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/org-units?state=all` | 숨김·폐쇄 조직을 포함한 관리 목록 |
| POST | `/api/admin/org-units` | 미폐쇄 조직 추가 |
| PUT | `/api/admin/org-units/{orgUnitId}` | 이름·순서·활성 상태 교체 |
| DELETE | `/api/admin/org-units/{orgUnitId}?version=0` | 미사용 조직 실제 삭제 |

이름·순서·활성 여부의 입력과 state 필터·정렬·무변경 처리·오류 규칙은 사업 관리와 같다.
PUT에는 현재 조직 version과 name·sortOrder·isActive가 모두 필요하다. 이름 중복은 숨김·폐쇄 여부와 무관하게 409다.
GET은 `{"items":[...]}`, POST는 201, PUT은 200과 아래 구조를 반환한다.

```json
{
  "orgUnit": {
    "id": "1",
    "name": "조직 단위 1",
    "sortOrder": 0,
    "isActive": true,
    "isClosed": false,
    "version": 0,
    "courseCount": 12,
    "userCount": 4,
    "isInUse": true
  }
}
```

courseCount는 보관을 포함한 과정 수, userCount는 대기·비활성을 포함한 소속 사용자 수다.
isInUse는 소속·과정 외에 역할 범위 참조도 포함한다. 사용자·과정 수가 0이어도 역할에서 쓰는 조직이면 true다.

isActive=false는 등록용 조직 선택 목록에서 숨긴다. 기존 소속·과정·역할을 옮기거나 제거하지 않으며 조회용 선택 목록은 기존 권한 정책을 따른다.
isClosed는 기존 폐쇄 여부로 응답에만 제공한다. 요청에 넣으면 400이며 표시 설정을 바꾸거나 숨김을 해제해도 폐쇄 여부는 유지한다.
폐쇄 조직의 담당자 조회 제한·리더/관리자 예외·신규 과정/역할 지정 제한은 변경하지 않는다.

### 미사용 조직 삭제

현재 version 쿼리가 필요하며 활성·숨김·폐쇄 여부와 무관하게 참조가 없는 조직만 삭제한다.
성공은 200과 `{"orgUnitId":"1"}`이며, 같은 이름으로 새 조직을 만들 수 있다. 기존 감사 기록은 보존한다.

사용자 소속·과정·역할 범위 중 하나라도 연결돼 있으면 409다. 비활성·대기 사용자, 보관 과정, 소속 사용자 없이 역할 범위에서만 쓰는 경우도 포함한다.
참조를 자동으로 옮기거나 제거하지 않으며, 동시에 생기는 참조는 외래 키로 보호한다. 조회된 isInUse와 별개로 삭제 시 현재 사용 여부를 다시 검사한다.
버전·입력·대상 없음·권한 오류는 사업 삭제와 같다.

## 영역 관리

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/areas?state=all` | 숨긴 영역을 포함한 관리 목록 |
| POST | `/api/admin/areas` | 내부 코드를 자동 생성해 영역 추가 |
| PUT | `/api/admin/areas/{areaId}` | 이름·순서·활성·다른 영역 보기 설정 교체 |
| DELETE | `/api/admin/areas/{areaId}?version=0` | 미사용 영역 실제 삭제 |

이름·순서·활성 상태·state 필터·정렬·버전·오류 규칙은 사업 관리와 같다.
POST는 name·sortOrder·isActive·allowCrossAreaView를 모두 지정한다. PUT은 현재 version까지 모두 지정한다.
code는 서버에서 생성하는 읽기 전용 내부 식별자로 이름 변경과 무관하게 유지된다. code·부재 대리 등 미지원 속성을 보내면 400이다.
GET은 `{"items":[...]}`, POST는 201, PUT은 200과 아래 구조를 반환한다.

```json
{
  "area": {
    "id": "1",
    "code": "area-1",
    "name": "영역 1",
    "sortOrder": 0,
    "isActive": true,
    "allowCrossAreaView": false,
    "version": 0,
    "courseCount": 12,
    "userCount": 4,
    "isInUse": true
  }
}
```

courseCount는 해당 영역의 배정 또는 업무가 있는 중복 없는 과정 수다. 보관 과정·대체 업무도 포함한다.
userCount는 담당/열람 영역을 지정한 사용자 수이며 대기·비활성 사용자도 포함한다.
isInUse는 사용자 지정 영역·영역 리더 범위·과정 배정·템플릿·업무의 참조 중 하나라도 있으면 true다. 과정·사용자 수가 0이어도 true일 수 있다.

isActive=false는 등록용·사용자 관리용 선택 목록에서 숨긴다. 기존 지정 영역·리더 범위·배정·업무는 유지한다.
allowCrossAreaView는 **보는 담당자의 지정 영역**을 기준으로 같은 배정 과정 안에서 다른 영역을 조회하도록 허용한다.
조회 대상 영역의 값으로 판단하지 않으며 다른 과정 조회·완료·메모·확인 권한을 추가하지 않는다. 다음 요청부터 현재 DB 설정으로 판정한다.
부재 대리는 아직 지원하지 않는다.

### 미사용 영역 삭제

현재 version 쿼리를 보내면 활성·숨김 여부와 무관하게 참조가 없는 영역만 삭제하고 `200 {"areaId":"1"}`을 반환한다.
사용자 지정 영역·영역 리더 범위·과정 배정·템플릿·업무 참조가 있으면 409이며 숨김을 사용한다. 비활성 사용자·보관 과정·대체 업무의 참조도 포함한다.
연결을 자동 해제하지 않으며 삭제 시 현재 참조와 버전을 다시 검사한다. 삭제 후 같은 이름으로 새 영역을 만들 수 있고 기존 감사는 유지된다.
입력·대상 없음·권한 오류는 사업 삭제와 같다.

## 문서 종류 관리

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/document-types/management?state=all` | 숨긴 종류를 포함한 관리 목록 |
| POST | `/api/admin/document-types` | 문서 종류 추가 |
| PUT | `/api/admin/document-types/{documentTypeId}` | 이름·순서·활성 상태 교체 |
| DELETE | `/api/admin/document-types/{documentTypeId}?version=0` | 미사용 문서 종류 실제 삭제 |

기존 `GET /api/admin/document-types`는 문서 등록용 활성 종류의 id·name만 반환한다. 관리 목록과 구분한다.
이름·순서·활성 상태·state 필터·정렬·버전·오류 규칙은 사업 관리와 같다. POST는 name·sortOrder·isActive를 모두 보내며 PUT은 현재 version까지 지정한다.

```json
{
  "documentType": {
    "id": "1",
    "name": "안내서",
    "sortOrder": 0,
    "isActive": true,
    "version": 0,
    "documentCount": 2,
    "isInUse": true
  }
}
```

관리 목록은 같은 정보를 items 배열로 반환한다. documentCount는 삭제 표시 문서를 포함한 연결 문서 수이며 하나라도 있으면 isInUse=true다.
isActive=false는 문서 등록용 선택 목록에서 숨긴다. 기존 문서와 삭제 이력은 유지되며 조회 시 변경된 종류 이름을 표시한다.
종류 설정 변경은 문서 내용 판·색인 상태를 변경하지 않는다. 동일 설정은 종류 버전·감사를 늘리지 않는다.

### 미사용 문서 종류 삭제

현재 version 쿼리를 보내면 활성·숨김 여부와 무관하게 참조 없는 종류만 삭제하고 200과 `{"documentTypeId":"1"}`을 반환한다.
삭제 표시 문서도 참조에 포함하므로 isInUse=true이면 숨김을 사용한다. 연결 문서를 자동 삭제하거나 종류를 바꾸지 않는다.
삭제 시 현재 참조와 버전을 다시 검사하며 동시에 생기는 문서 연결도 외래 키로 보호한다. 삭제 후 같은 이름을 다시 사용할 수 있고 감사는 유지된다.
입력·대상 없음·권한·사용 중·버전 충돌 오류는 사업 삭제와 같다.
