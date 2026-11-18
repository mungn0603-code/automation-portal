# 인증·사용자 관리 API

로그인·현재 사용자 조회·로그아웃과 업무 API의 세션·계정 상태 검사, 사용자 조회·가입 승인·권한 설정을 제공한다.

| 메서드 | 경로 | 인증 | 설명 |
| --- | --- | --- | --- |
| POST | `/api/auth/test-login` | 불필요 | 시험 로그인 |
| GET | `/api/auth/me` | 세션 쿠키 | 현재 사용자 조회 |
| POST | `/api/auth/logout` | 불필요 | 로그아웃 |

시험 로그인은 `AUTH_MODE=test`에서만 제공한다. 기본값은 비활성이며, 시험 모드에서는 환경변수 `TEST_LOGIN_PASSWORD`에 공통 시험 비밀번호를 설정해야 한다. 시험 모드에서 비밀번호가 없거나 공백뿐이면 애플리케이션 시작 시 실패한다. 비밀번호는 저장소·로그에 남기지 않는다.

개발 중 Swagger는 로그인 없이 `http://localhost:8080/swagger-ui/index.html`에서 확인할 수 있다. 서버가 실행 중이어야 하며, `localhost`는 접속하는 PC 자신을 가리킨다.

## 공통 규칙

| 항목 | 규칙 |
| --- | --- |
| 기준 경로 | `/api/auth` |
| JSON | 요청·응답 `application/json`, 필드명 camelCase |
| ID | DB bigint를 JSON 문자열로 반환. 프론트에서 숫자로 변환하지 않는다 |
| 상태 | `PENDING`, `ACTIVE`, `INACTIVE` |
| 목록·빈 값 | 목록은 빈 배열 `[]`, 없는 단일 관계는 `null` |
| 캐시 | 인증 응답은 `Cache-Control: no-store` |
| 권한 검사 | 서버에서 현재 DB 상태·권한으로 검사. 응답의 역할 정보는 화면 구성용 |

### 공통 오류

응답은 code/message/fieldErrors이며 분기·화면 처리는 [공통 오류](errors.md)를 따른다. 입력값·비밀번호·내부 예외는 반환하지 않는다.

## 시험 로그인

`POST /api/auth/test-login` — 인증 없이 호출 가능.

### 요청

```json
{
  "email": "member@example.com",
  "password": "example-only-password",
  "name": "테스트 사용자"
}
```

`password`에는 별도로 전달받은 공통 시험 비밀번호를 입력한다.

| 필드 | 타입 | 필수 | 규칙 |
| --- | --- | --- | --- |
| `email` | string | 예 | 앞뒤 공백 제거·소문자 변환 후 이메일 형식 검증, 최대 255자 |
| `password` | string | 예 | 빈 문자열 불가. 공백 제거 없이 서버 공통 시험 비밀번호와 비교 |
| `name` | string | 신규 사용자만 | 앞뒤 공백 제거 후 1~100자. 기존 사용자는 생략 가능하며, 전달해도 저장된 이름을 변경하지 않음 |

### 동작

- 기존 `ACTIVE`·`PENDING` 사용자는 저장된 정보로 로그인한다.
- 신규 이메일은 `PENDING`, 조직 미지정, 영역·역할 없음으로 생성한다. 같은 이메일로 재요청해도 중복 생성하지 않는다.
- 신규·기존 사용자 모두 성공 시 `200`과 세션 쿠키를 반환한다.
- 비밀번호 불일치는 계정 상태에 관계없이 `401 INVALID_CREDENTIALS`를 반환한다.

### 성공 응답 — 승인 대기

```json
{
  "user": {
    "id": "21",
    "email": "member@example.com",
    "name": "테스트 사용자",
    "status": "PENDING",
    "orgUnit": null,
    "areas": [],
    "roles": []
  }
}
```

### 성공 응답 — 활성 사용자

```json
{
  "user": {
    "id": "2",
    "email": "lead01@example.com",
    "name": "리더 A",
    "status": "ACTIVE",
    "orgUnit": { "id": "1", "name": "조직 단위 1" },
    "areas": [],
    "roles": [
      {
        "role": "LEADER",
        "scopeType": "ORG_UNIT",
        "leaderType": "ORG_UNIT",
        "viewerTargetRole": null,
        "orgUnit": { "id": "1", "name": "조직 단위 1" },
        "area": null
      }
    ]
  }
}
```

### 사용자 응답 필드

| 필드 | 타입 | 설명 |
| --- | --- | --- |
| `user.id` | string | 사용자 ID |
| `user.email` | string | 정규화된 이메일 |
| `user.name` | string | 표시 이름 |
| `user.status` | string | 이 API의 성공 응답은 `ACTIVE` 또는 `PENDING` |
| `user.orgUnit` | object 또는 null | 소속 조직의 `id`, `name`. 미지정 시 null |
| `user.areas` | array | 담당·열람용 영역의 `id`, `name`, `allowCrossAreaView`. 미지정 시 빈 배열. 리더 범위와 별도 |
| `user.roles` | array | 역할과 범위. 복수 역할 가능, 배열 순서에 의존하지 않음 |
| `user.roles[].role` | string | `ASSIGNEE`, `LEADER`, `ADMIN`, `VIEWER` |
| `user.roles[].leaderType` | string 또는 null | LEADER는 `ORG_UNIT` / `AREA` 필수. 저장된 리더 유형을 반환. 다른 역할은 null |
| `user.roles[].viewerTargetRole` | string 또는 null | VIEWER는 `ASSIGNEE` / `LEADER` / `ADMIN` 필수. 열람할 화면 종류이며 해당 역할의 쓰기 권한은 부여하지 않음. 다른 역할은 null |
| `user.roles[].scopeType` | string | `ALL` 또는 `ORG_UNIT` |
| `user.roles[].area` | object 또는 null | 영역 리더의 지정 영역 `id`, `name`. 다른 역할은 null |
| `user.roles[].orgUnit` | object 또는 null | 역할 범위 조직의 `id`, `name`. `ALL`이면 null |

- 소속 조직(user.orgUnit)과 역할 범위 조직(roles[].orgUnit)은 별개다. 복수 역할의 허용 범위는 합산하며 PENDING의 roles는 []다.
- user.areas는 담당·열람용이다. 영역 리더는 roles[].area로 범위를 판단하며 담당 영역 추가로 리더 권한이 늘어나지 않는다.
- allowCrossAreaView는 **보는 담당자**의 타 영역 조회 설정이다. 소속 영역이 정확히 하나이고 true이면 자신의 배정 과정 안에서만 추가 조회한다. 완료·메모 권한은 부여하지 않는다.
- 화면 전환은 true일 때 mine/all(기본 mine)을 제공하고 false이면 숨긴다. 영역이 없거나 복수이면 타 영역 추가 조회는 불가하며 별도 리더·관리자 권한은 유지한다.
- VIEWER의 viewerTargetRole은 열람 화면 구분이며 쓰기 권한을 부여하지 않는다. 실제 업무 권한은 [할 일 API](tasks.md)를 따른다.

### 실패 응답

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | `VALIDATION_ERROR` | JSON 오류, 이메일·비밀번호 입력 오류, 신규 사용자 이름 누락·형식 오류 |
| 401 | `INVALID_CREDENTIALS` | 시험 비밀번호 불일치 |
| 403 | `ACCOUNT_INACTIVE` | 올바른 비밀번호로 비활성 계정 로그인 시도 |
| 403 | `ORIGIN_NOT_ALLOWED` | Origin 누락·허용 목록 불일치 |
| 404 | `TEST_LOGIN_DISABLED` | 시험 로그인 모드가 아님 |
| 415 | `HTTP_415` | JSON이 아닌 Content-Type |
| 500 | `INTERNAL_ERROR` | 예상하지 못한 서버 오류 |

## 현재 사용자 조회

`GET /api/auth/me` — 세션 쿠키 필요. 요청 본문 없음.

- 성공: `200`, 로그인과 동일한 `{ "user": ... }` 구조.
- `PENDING`도 호출 가능하다. 승인 대기 화면의 상태 확인에 사용한다.
- 현재 상태·조직·영역·역할을 반환한다. 승인 결과는 재로그인 없이 반영된다.
- 세션 없음·만료·삭제된 사용자: `401 UNAUTHENTICATED`.
- 로그인 후 계정이 비활성화된 경우: 세션 무효화 후 `403 ACCOUNT_INACTIVE`.

## 로그아웃

`POST /api/auth/logout` — 요청 본문 없음.

- 성공: `204 No Content`. JSON 본문 없음.
- 서버 세션 무효화 및 세션 쿠키 삭제.
- 허용된 Origin의 요청이면 세션이 없거나 만료되어도 `204`로 처리한다.
- Origin 누락·불일치는 `403 ORIGIN_NOT_ALLOWED`. 로그인 세션을 변경하지 않는다.

## 오류별 화면 처리

| 상태 | HTTP / code | 프론트 동작 |
| --- | --- | --- |
| 세션 없음·만료 | 401 / `UNAUTHENTICATED` | 사용자 상태 초기화 후 로그인 화면 |
| 승인 대기 | 403 / `APPROVAL_REQUIRED` | 승인 대기 화면 |
| 비활성 계정 | 403 / `ACCOUNT_INACTIVE` | 사용자 상태 초기화 후 로그인 불가 안내 |
| 활성이나 해당 권한 없음 | 403 / `ACCESS_DENIED` | 접근 불가 안내. 로그인 상태 유지 |

`PENDING`은 내 정보 조회·로그아웃을 허용하지만 업무 데이터 조회·변경은 차단한다. 프론트의 화면 제한과 별개로 서버가 검사한다.

업무 API는 세션의 사용자 ID로 현재 DB 상태를 검사하고 각 기능에서 역할·대상 범위를 추가 검사한다.
로그인·현재 사용자 조회·로그아웃은 업무 승인 검사에서 제외한다. 업무 변경 요청에는 허용된 Origin이 필요하다.

## 세션·프론트 연동

### 세션 계약

- 쿠키 이름: `JSESSIONID`. 프론트 JavaScript에서 직접 읽거나 저장하지 않는다.
- `HttpOnly`, `Path=/`, `SameSite=Lax`, Domain 미지정(호스트 전용).
- HTTPS 환경은 `SESSION_COOKIE_SECURE=true`로 설정한다. 기본값 false는 로컬 HTTP 개발용이다.
- 유휴 만료 시간: 마지막 세션 사용 요청 이후 4시간. 서버가 세션을 사용하는 요청을 기준으로 판단한다.
- 최대 유지 시간: 로그인 성공 시점부터 12시간. 요청을 계속 보내도 최대 유지 시간은 연장하지 않는다.
- 두 만료 조건 중 먼저 도달한 시점에 세션을 만료시키며, 이후 인증이 필요한 요청은 `401 UNAUTHENTICATED`로 처리한다.
- 브라우저 유지용 영구 쿠키는 발급하지 않는다.
- 로그인 성공 시 세션 ID 갱신. 로그아웃 시 같은 Path·Domain 조건으로 쿠키 삭제.
- 응답 본문에는 세션 ID·인증 토큰을 넣지 않는다.

`/me`와 업무 API의 정상 세션 확인은 유휴 기준만 갱신한다. 정확히 4시간·12시간에 도달하면 만료다.
사용자 ID나 시간 정보가 없거나 잘못된 세션도 무효화하며 다시 로그인해야 한다. 재로그인 성공 시 새 세션과 시간 기준을 발급한다.
계정 비활성화는 기존과 같이 다음 인증 확인 요청에서 차단한다. 비활성화 없이 관리자가 다른 사용자의 로그인만 강제로 종료하는 기능은 제공하지 않는다.

### 프론트 요청 예시

```ts
const API_BASE_URL = "http://localhost:8080"; // 각자 로컬 백엔드
const response = await fetch(`${API_BASE_URL}/api/auth/test-login`, {
  method: "POST",
  credentials: "include",
  headers: { "Content-Type": "application/json" },
  body: JSON.stringify({ email, password, name }),
});

// 204 응답은 response.json()을 호출하지 않는다.
```

`/me`와 `/logout`을 포함해 세션을 사용하는 모든 요청에 `credentials: "include"`를 적용한다. Axios는 `withCredentials: true`를 사용한다.

### 연결 설정

- 각자 PC에서 프론트 `http://localhost:5173`, 백엔드 `http://localhost:8080`을 실행한다.
- 프론트는 백엔드 주소를 포함한 `http://localhost:8080/api/auth/...`로 직접 호출한다. Vite 프록시는 필요하지 않다.
- CORS는 `/api/**`에 적용하며, 허용한 Origin에만 해당 Origin 값과 `Access-Control-Allow-Credentials: true`를 반환한다.
- CORS와 변경 요청의 Origin 검사는 `AUTH_ALLOWED_ORIGINS`를 함께 사용한다. 기본값은 `http://localhost:5173,http://localhost:8080`이며 쉼표로 구분하고 끝 슬래시 없이 입력한다.
- GET·HEAD·POST·PUT·PATCH·DELETE·OPTIONS와 요청 헤더 Content-Type·Accept를 허용한다. JSON POST의 OPTIONS 사전 요청은 세션 없이 처리한다.
- 허용되지 않은 Origin은 CORS 단계에서 거부되며, 브라우저는 오류 응답 본문을 읽지 못할 수 있다. CORS 단계의 요청 거부를 공통 JSON 오류로 가정하지 않는다.
- 변경 요청에 Origin이 없으면 공통 검사에서 `403 ORIGIN_NOT_ALLOWED`를 반환한다. 브라우저는 Origin을 자동 전송하며, curl 등 HTTP 도구에서는 직접 지정한다.
- 호스트는 `localhost`로 통일하고 `127.0.0.1`과 혼용하지 않는다. 서로 다른 포트의 로컬 호출은 현재 SameSite=Lax 쿠키로 처리한다.
- 다른 site의 배포 주소에 연결할 때는 CORS뿐 아니라 쿠키 정책도 해당 환경에 맞춰 별도로 검토한다.
- 프론트가 5173 이외의 포트로 실행되면 실제 Origin을 `AUTH_ALLOWED_ORIGINS`에 추가한다.
- 다른 PC의 백엔드에 연결하는 경우 localhost 대신 해당 서버 주소를 사용한다. 현재 개발 기준은 각자 로컬 실행이다.
- 로그인은 JSON만 허용한다. 다른 Content-Type은 `415 HTTP_415`다.

## 화면 흐름

1. 앱 시작·새로고침: `/me` 호출. `ACTIVE`이면 업무 화면, `PENDING`이면 승인 대기 화면, `401`이면 로그인 화면.
2. 로그인: `200`의 `user.status`로 같은 분기 적용. 인증 성공만으로 업무 화면에 진입하지 않는다.
3. 승인 대기 화면: “리더나 관리자의 승인을 기다리는 중입니다” 안내, 승인 상태 확인(`/me`), 로그아웃 제공. 상태 확인은 버튼 방식으로 시작하고 자동 polling은 하지 않는다.
4. 승인 후 `/me`가 `ACTIVE`를 반환하면 업무 화면으로 이동한다.
5. 네트워크·500 오류는 일시 오류로 안내하고 재시도 가능하게 한다. 인증 만료로 단정하지 않는다.

## 관리자 사용자 조회

활성 관리자 전용이며 응답은 `Cache-Control: no-store`다.

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/admin/users` | 사용자 검색 |
| GET | `/api/admin/users/{userId}` | 사용자 상세 |

목록은 선택 `status=PENDING|ACTIVE|INACTIVE`, `orgUnitId`(현재 소속), `role=ASSIGNEE|LEADER|ADMIN|VIEWER`, `q`, `page`, `size`를 받는다.
생략한 필터는 전체이며, `q`는 trim 후 최대 100자의 이름·이메일 부분 검색이다. 대소문자를 구분하지 않고 `%`·`_`도 문자 그대로 검색한다.
`page`는 0부터, `size`는 1~100이며 기본값은 0/20이다. 생성 시각·ID 내림차순으로 반환한다.

목록 응답은 items/page/size/totalElements/totalPages, 상세는 `{"user":{...}}`다.
사용자 필드는 id/email/name/status/version/orgUnit/areas/roles/createdAt/updatedAt이다.
조직·영역·역할 구조는 로그인 응답과 같으며, 승인 대기·비활성 대상의 저장된 설정도 포함한다. 소속 미지정은 `orgUnit=null`이다.
`updatedAt`은 계정 기본 정보의 변경 시각이다. 잘못된 입력은 400, 없는 상세 사용자는 404다.

## 가입 승인

활성 관리자·조직 단위 리더가 PENDING 사용자의 소속·영역·역할을 지정하고 ACTIVE로 승인한다. 응답은 `no-store`이며 POST에는 허용된 Origin이 필요하다.

| 메서드 | 경로 | 응답 |
| --- | --- | --- |
| GET | `/api/users/{userId}/approval-context?orgUnitId=3` | userId/email/name/version/orgUnitId |
| POST | `/api/users/{userId}/approval` | `{"user":{...}}`, 사용자 상세와 같은 구조·새 version |

영역 리더 역할만으로는 사용자 관리·승인이 불가하며, 관리자 또는 조직 단위 리더 역할을 함께 가지면 해당 역할의 권한을 적용한다.
관리자는 전체 조직에서 승인할 수 있다. 조직 단위 리더는 자기 소속 조직을 지정해야 하며, 기존 타 조직 소속 대상은 승인할 수 없다.
조직 단위 리더는 자기 조직의 ASSIGNEE·조직 리더(LEADER, leaderType=ORG_UNIT) 역할만 부여할 수 있다.
영역 리더(leaderType=AREA) 역할은 관리자만 부여한다. 승인 정보 조회도 같은 조직 범위를 검사한다.

```json
{
  "version": 0,
  "orgUnitId": "3",
  "areaIds": ["4"],
  "roles": [
    {"role": "ASSIGNEE", "scopeType": "ORG_UNIT", "leaderType": null, "viewerTargetRole": null, "areaId": null}
  ]
}
```

`version`은 조회한 0 이상의 값이다. `areaIds`는 필수 배열(최대 1개), `roles`는 1~20개이며 중복은 허용하지 않는다.
담당 영역 선택지는 [선택 목록 API](schedule-and-home.md)의 **3. 사업·조직·영역·배정 후보 선택 목록** 절에 있는 `/api/options/user-areas`를 사용한다.
지정 조직은 활성·미폐쇄, 지정 영역은 활성 상태여야 한다. 요청한 전체 설정으로 기존 승인 대기 설정을 교체한다.

| 역할 | scopeType | 추가 필수 값 |
| --- | --- | --- |
| ADMIN | ALL | 없음 |
| ASSIGNEE | ORG_UNIT | 소속 조직, areaIds 1개 |
| LEADER | ORG_UNIT | 소속 조직, leaderType. AREA 리더는 roles[].areaId |
| VIEWER | ALL 또는 ORG_UNIT | viewerTargetRole. ORG_UNIT은 소속 조직, ASSIGNEE 열람은 areaIds 1개 |

`leaderType`은 LEADER, `viewerTargetRole`은 VIEWER, `roles[].areaId`는 AREA 리더에게만 지정한다.
리더 지정 영역은 공통 `areaIds`와 별개다. 조직 범위 역할이 없는 관리자 승인은 `orgUnitId=null`을 허용한다.

잘못된 입력·참조 설정은 400, 권한·조직 범위 위반은 403, 없는 사용자는 404다.
대상이 PENDING이 아니거나 버전이 다르면 409이며, 승인 후 같은 요청도 409다. 승인된 사용자는 `/me` 재조회로 현재 상태·역할을 확인한다.

## 기존 사용자 설정 변경

`PUT /api/admin/users/{userId}/settings` — 활성 관리자 전용이며 허용된 Origin이 필요하다.

```json
{
  "version": 1,
  "status": "INACTIVE",
  "orgUnitId": "3",
  "areaIds": ["4"],
  "roles": [
    {"role": "ASSIGNEE", "scopeType": "ORG_UNIT", "leaderType": null, "viewerTargetRole": null, "areaId": null}
  ]
}
```

조회한 `version`과 변경 후 전체 `status`, `areaIds`, `roles`를 보낸다. `areaIds`는 최대 1개이며 담당자·담당자 열람 역할에는 정확히 1개가 필요하다.
기존 복수 영역은 조회할 수 있지만 설정을 저장할 때는 1개 이하로 정리해야 한다. `status`는 ACTIVE 또는 INACTIVE다.
조직·영역·역할의 구조와 개수 제한은 [인증·사용자 관리 API](auth.md)의 **가입 승인** 절과 같다.
기존 비활성 영역·비활성/폐쇄 조직의 설정은 유지할 수 있고, 새로 지정할 참조는 활성 상태여야 한다.

성공은 200과 `{"user":{...}}`이며 응답은 `no-store`다. 실제 변경 시 버전이 증가하고 동일 설정은 버전을 유지한다.
조직·역할 변경이나 비활성화 후에도 기존 과정 배정·처리 이력은 보존한다. 현재 세션은 다음 요청부터 변경된 권한·상태를 적용한다.

잘못된 입력은 400, 관리자 권한 위반은 403, 없는 사용자는 404다.
승인 대기 대상·오래된 버전·마지막 활성 관리자의 비활성화나 관리자 역할 회수는 409다.

## 관리 범위 조회·역할 추가

활성 관리자·조직 단위 리더가 호출하며 응답은 `no-store`다. 관리자는 전체, 조직 단위 리더의 일반 사용자 조회·역할 부여는 실제 자기 소속 조직으로 제한한다.
리더의 타 조직 업무 확인 권한이나 폐쇄 조직 예외는 사용자 관리에 적용하지 않는다.

| 메서드 | 경로 | 용도 |
| --- | --- | --- |
| GET | `/api/users` | 관리 범위 사용자 검색 |
| GET | `/api/users/{userId}` | 관리 범위 사용자 상세 |
| POST | `/api/users/{userId}/roles` | 기존 역할을 보존하고 요청 역할만 추가 |

조회 필터·정렬·응답은 [인증·사용자 관리 API](auth.md)의 **관리자 사용자 조회** 절과 같다.
`GET /api/users?status=PENDING`은 조직 단위 리더도 소속 미지정·타 조직을 포함한 전체 승인 대기자를 조회한다.
승인 대기 상세도 조회할 수 있으며, 상태를 생략한 일반 목록은 기존 자기 조직 범위를 유지한다.
조직 단위 리더가 다른 `orgUnitId`를 필터로 지정하거나 자기 조직 밖의 활성·비활성 사용자를 상세 조회하면 403이다.
대기자 조회와 승인 가능 범위는 다르며, 승인은 **가입 승인** 절의 조직·역할 제한을 따른다.

역할 추가는 허용된 Origin과 조회한 `version`, 추가할 `roles`를 보낸다. 역할 구조는 [인증·사용자 관리 API](auth.md)의 **가입 승인** 절과 같다.
조직 단위 리더는 자기 조직의 다른 사용자에게 ASSIGNEE·조직 리더(LEADER, leaderType=ORG_UNIT) 역할만 추가할 수 있다.
조직 단위 리더의 자기 대상 요청과 영역 리더 역할 추가는 403이다. 관리자는 자기 대상 요청과 영역 리더 역할 부여를 허용한다.
조직 범위 역할은 대상의 현재 소속 조직에 부여한다.
새 역할의 조직은 활성·미폐쇄, 리더 지정 영역은 활성 상태여야 한다. 새 담당자·담당자 열람 역할은 기존 공통 영역이 정확히 하나이고 활성 상태여야 한다.

요청 역할은 1~20개이며 중복을 허용하지 않는다. 추가 후 전체 역할도 최대 20개다.
기존 역할·영역·배정은 유지하며 새 역할이 있으면 사용자 버전이 증가한다. 이미 가진 역할만 요청하면 버전을 유지한다.
성공은 200과 `{"user":{...}}`다. 잘못된 입력·참조 설정은 400, 권한·조직 범위 위반은 403, 없는 사용자는 404,
승인 대기 대상·오래된 버전은 409다.
