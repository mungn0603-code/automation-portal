# 목록 관리 API

## 지원 범위

현재 관리자 사업 목록 조회·추가·이름/표시 순서/숨김 수정만 지원한다.
조직·영역·문서 종류 관리, 사용하지 않는 항목의 실제 삭제, 영역의 다른 영역 보기·부재 대리는 후속 범위다.

활성 ADMIN만 호출하며 관리자 화면 열람 전용 VIEWER는 403이다. 변경 요청에는 허용된 Origin이 필요하다.
응답은 `no-store`이며 사업은 특정 선택 사업과 무관한 전체 기준 정보다.

## 사업 관리

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/businesses?state=all` | 표시 순서·ID 오름차순 관리 목록 |
| POST | `/api/admin/businesses` | 사업 추가 |
| PUT | `/api/admin/businesses/{businessId}` | 이름·순서·활성 상태 교체 |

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
    "courseCount": 12
  }
}
```

courseCount는 보관 과정을 포함한 연결 과정 수다. 템플릿·문서·지식 등 다른 참조 수나 삭제 가능 여부를 뜻하지 않는다.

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

### 오류

- 400 VALIDATION_ERROR: 잘못된 ID·state·입력 형식
- 401 UNAUTHENTICATED: 로그인 필요
- 403: 관리자 외 역할·승인 대기·비활성 계정·Origin 오류
- 404 NOT_FOUND: 없는 변경 대상 사업
- 409 CONFLICT: 숨긴 사업을 포함한 이름 중복 또는 오래된 version

409가 발생하면 목록을 다시 조회하고 최신 version으로 변경 여부를 확인한다.
