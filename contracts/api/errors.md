# 공통 오류 응답

Spring API의 오류 응답 형식과 화면 처리 기준을 정의한다.
현재 구현 기준은 [ErrorResponse](../../apps/api/src/main/java/com/team1/portal/global/exception/ErrorResponse.java),
[ErrorCode](../../apps/api/src/main/java/com/team1/portal/global/exception/ErrorCode.java),
[GlobalExceptionHandler](../../apps/api/src/main/java/com/team1/portal/global/exception/GlobalExceptionHandler.java)다.

## 1. 응답 형식

오류는 HTTP 상태 코드와 함께 `application/json`으로 반환한다.
공통 예외 처리기의 응답에는 `Cache-Control: no-store`를 적용한다.

```json
{
  "code": "VALIDATION_ERROR",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [
    {
      "field": "name",
      "message": "최초 로그인 시 이름을 1~100자로 입력해 주세요."
    }
  ]
}
```

| 필드 | 타입 | 규칙 |
| --- | --- | --- |
| `code` | string | 오류 종류를 식별하는 값. 클라이언트 분기 기준 |
| `message` | string | 사용자 안내 문구. 문자열 비교로 분기하지 않음 |
| `fieldErrors` | array | 입력 항목별 오류 목록. 해당 오류가 없으면 `[]`, null·생략하지 않음 |
| `fieldErrors[].field` | string | 오류가 있는 요청 필드명 |
| `fieldErrors[].message` | string | 해당 입력란에 표시할 안내 문구 |

`fieldErrors`의 순서는 의미가 없다. 필드명으로 해당 입력란에 연결한다.
잘못된 JSON 등 특정 입력란을 식별할 수 없는 오류는 `fieldErrors: []`로 반환한다.
요청 원문, 입력된 비밀번호·토큰, SQL, 스택 추적과 내부 예외 문구는 오류 응답에 포함하지 않는다.

날짜·숫자의 형식 변환 실패도 `400 VALIDATION_ERROR`와 해당 필드명으로 반환한다.
이때 안내 문구는 `입력 형식을 확인해 주세요.`이며 내부 변환 예외 문구는 반환하지 않는다.

과정·템플릿·담당 후보·할 일 목록은 조회 가능한 페이지 범위를 초과하면
`400 VALIDATION_ERROR`와 `page` 필드 오류를 반환한다.

## 2. 현재 오류 코드

| HTTP | code | 의미 |
| --- | --- | --- |
| 400 | `VALIDATION_ERROR` | 입력 형식·필수값·길이 오류 또는 잘못된 JSON |
| 401 | `INVALID_SERVICE_TOKEN` | 연동 API의 서비스 토큰 없음·불일치·폐기 |
| 401 | `UNAUTHENTICATED` | 사용자 세션 없음·만료, 유효하지 않은 세션 또는 삭제된 사용자 |
| 401 | `INVALID_CREDENTIALS` | 공통 시험 비밀번호 불일치 |
| 403 | `APPROVAL_REQUIRED` | 승인 대기 사용자의 업무 API 접근 |
| 403 | `ACCOUNT_INACTIVE` | 비활성 계정 |
| 403 | `ORIGIN_NOT_ALLOWED` | 변경 요청의 Origin 누락·불일치 |
| 403 | `ACCESS_DENIED` | 활성 사용자이지만 해당 작업의 역할·범위가 허용되지 않음 |
| 404 | `NOT_FOUND` | 조회 대상이 없거나 사용 가능한 대상이 아님 |
| 409 | `CONFLICT` | 고유 키 중복 또는 변경 충돌 |
| 404 | `TEST_LOGIN_DISABLED` | 시험 로그인 모드 비활성 |
| 500 | `INTERNAL_ERROR` | 예상하지 못한 서버 처리 오류 |
| 502 | `NLP_BAD_RESPONSE` | NLP HTTP 오류, 응답 형식 오류 또는 상태·필수 필드 불일치 |
| 503 | `NLP_UNAVAILABLE` | NLP 연결 실패 또는 NLP의 429·503 응답 |
| 504 | `NLP_TIMEOUT` | NLP 연결·응답 제한 시간 초과 또는 NLP의 504 응답 |

별도 코드가 없는 Spring MVC HTTP 오류는 원래 상태·응답 헤더를 유지하고
`HTTP_{상태 코드}`로 반환한다. 예: `405 HTTP_405`, `415 HTTP_415`.
`Allow`처럼 원래 오류가 제공한 헤더도 유지한다.
이 형식은 공통 예외 처리기를 거치는 오류에 적용되며, 프록시·컨테이너에서 생성한 오류 본문까지 보장하지 않는다.

## 3. 클라이언트 처리

| 응답 | 처리 |
| --- | --- |
| `VALIDATION_ERROR` | 필드 오류는 해당 입력란 아래 표시. 특정 필드가 없으면 공통 안내 |
| `INVALID_CREDENTIALS` | 로그인 입력 오류 안내. 기존 세션을 오류만으로 초기화하지 않음 |
| `UNAUTHENTICATED` | 사용자 상태를 초기화하고 로그인 화면으로 이동 |
| `APPROVAL_REQUIRED` | 승인 대기 화면. 로그인 상태 유지, `/me`로 승인 상태 확인 |
| `ACCOUNT_INACTIVE` | 로그인 불가 안내. 기존 로그인 사용자의 상태 초기화 |
| `ORIGIN_NOT_ALLOWED` | 요청 출처 설정 확인. 로그인 만료로 처리하지 않음 |
| 네트워크 오류·500 | 일시 오류 안내와 재시도 제공. 로그인 만료로 처리하지 않음 |

`PENDING` 사용자의 로그인·`/me`는 정상 응답 `200`이다.
`APPROVAL_REQUIRED`는 업무 API 접근 시 반환한다.

`403 ACCESS_DENIED`는 로그인은 유지하고 접근 불가 안내를 표시한다. 모든 403을 로그아웃으로 처리하지 않는다.
`404 NOT_FOUND`는 대상 없음으로 안내하고, `409 CONFLICT`는 현재 데이터·version을 재조회한 뒤 입력을 갱신하도록 안내한다. 요청을 그대로 자동 재전송하지 않는다.
인증 API별 동작은 [인증 API](auth.md)를 따른다.

NLP 오류 코드는 [물어보기 API](questions.md)에 적용한다. 허용 목록 밖의 응답 근거도 `502 NLP_BAD_RESPONSE`로 처리한다.
NLP의 401·403은 서버 간 인증·설정 문제이므로 `502 NLP_BAD_RESPONSE`로 변환하며 사용자 세션을 만료시키지 않는다.
리다이렉트와 그 밖의 NLP 비정상 HTTP 응답도 502로 처리한다.
오류 본문·호스트·토큰·질문 원문과 파싱 예외 내용은 공통 오류에 포함하지 않는다.
NLP 오류는 답 없음(`no_answer`)과 구분해 안내하고 로그인 상태를 유지한다.
서버·클라이언트 모두 질문 요청을 자동 재전송하지 않는다. 시간 초과여도 NLP에서는 이미 처리했을 수 있으므로
사용자가 재시도를 선택하도록 한다.

## 4. 구현 시 적용

- 업무 오류는 `BusinessException`과 해당 `ErrorCode`로 전달한다.
- 특정 입력 항목의 오류가 있으면 `ErrorResponse.FieldError` 목록을 함께 전달한다.
- `@Valid` 요청 검증 오류는 공통 예외 처리기가 필드 목록으로 변환한다.
- 새 오류 코드를 추가할 때 HTTP 상태와 클라이언트 처리 기준을 함께 문서화한다.
