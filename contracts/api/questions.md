# 물어보기 API

화면은 Spring의 `POST /api/questions`를 호출한다. NLP 서버 주소·서비스 토큰·허용 목록은 서버에서 관리한다.
NLP 서비스 간 요청은 [NLP ask 계약](nlp-ask.md), 오류 형식은 [공통 오류](errors.md)를 따른다.

## 1. 권한과 요청

활성 역할이 있는 로그인 사용자에게 제공하며 열람 전용 사용자도 이용할 수 있다.
승인 대기·비활성·역할 없는 사용자는 거부한다. 변경 요청의 허용 Origin과 세션 쿠키가 필요하다.
사업별 사용자 소속을 따로 두지 않으며 활성 사업을 선택한다. 자료 범위는 선택한 사업으로 제한한다.

```http
POST /api/questions
Content-Type: application/json
Origin: http://localhost:5173
Cookie: JSESSIONID=...
```

```json
{
  "businessId": "1",
  "query": "업무 등록 절차를 알려주세요",
  "conversationId": null,
  "noneSelected": false,
  "candidateSelected": false
}
```

| 필드 | 형식 | 규칙 |
| --- | --- | --- |
| `businessId` | string | 필수. 양수 bigint 범위의 활성 사업 ID |
| `query` | string | 필수. 공백이 아닌 1~500자. NLP와 동일하게 유니코드 코드 포인트 기준으로 센다. 이모지는 코드 포인트 구성에 따라 여러 자일 수 있다 |
| `conversationId` | UUID 또는 null | 첫 질문은 생략·null. 응답 ID를 같은 채팅창의 후속 질문·선택 알림에 사용 |
| `noneSelected` | boolean | 생략·null이면 false. 후보에서 해당 없음 선택 |
| `candidateSelected` | boolean | 생략·null이면 false. 후보를 선택해 화면에서 해당 근거를 표시했다는 알림 |

선택 알림에는 기존 `conversationId`가 필요하고 두 선택을 동시에 true로 지정할 수 없다.
선택 알림의 `query`는 후보를 받았던 질문과 같은 값으로 보낸다.
허용 문서 ID·Q&A 키는 요청 입력으로 받지 않으며 서버가 현재 사업의 자료로 계산한다.

## 2. 응답

`200 OK`, `Cache-Control: no-store`.

```json
{
  "conversationId": "66e8a852-59e5-4681-b681-36c43d267ee8",
  "status": "answered",
  "answer": {
    "type": "QA",
    "label": "업무 등록 안내",
    "text": "등록된 안내 답변",
    "docTitle": "업무 안내서",
    "page": 2,
    "quote": "근거 원문 구절",
    "docId": "7",
    "path": null,
    "qaKey": "QA-01"
  },
  "candidates": [],
  "guide": {"kind": "more", "text": "추가 질문을 입력해 주세요."},
  "contextUsed": false
}
```

예시 ID·문구는 형식 안내용이다. `answer`와 `candidates[]`는 같은 근거 구조다.

| 필드 | 설명 |
| --- | --- |
| `conversationId` | 현재 채팅창 ID. 새 채팅창·화면 새로고침에서는 이전 값을 재사용하지 않음 |
| `status` | `answered` / `clarify` / `no_answer` / `pii_warning` |
| `answer` | 즉답 근거. 후보 선택 알림은 answered여도 null |
| `candidates` | 되묻기 근거 목록. 받은 순서 유지 |
| `guide` | nullable 안내. `kind`는 more / rephrase / contact, `text`는 화면 안내 |
| `contextUsed` | 직전 문맥으로 찾은 후보이면 true. 이때 status는 clarify |

| 근거 필드 | 설명 |
| --- | --- |
| `type` | QA(등록 답변) / DOC(문서 구절) / SCREEN(내부 화면 경로) |
| `label` | 후보 표시 이름 |
| `text` | QA 답변. 다른 종류는 null |
| `docTitle`, `page`, `quote`, `docId` | 출처 문서명·쪽·인용·문서 ID. 없는 값은 null. 권한 밖 문서 ID는 반환하지 않음 |
| `path` | SCREEN의 내부 상대 경로. 목적지 API에서도 권한 검사 필요 |
| `qaKey` | QA 식별 키. 다른 종류는 null |

NLP 검색 점수·의도 순위·질문 원문·내부 문맥 식별자는 화면 응답에 포함하지 않는다.
문서 ID가 있어도 문서 파일 열람 API는 아직 제공하지 않는다.

## 3. 화면 흐름

| 결과 | 처리 |
| --- | --- |
| answered | answer와 guide 표시. 후보 선택 알림의 빈 answer로 기존 선택 근거를 지우지 않음 |
| clarify | candidates와 해당 없음 표시. 후보를 고르면 받은 근거를 그대로 표시하고 candidateSelected=true로 알림 |
| no_answer | guide 표시. rephrase는 재질문, contact는 담당자 안내 후 대화 종료 |
| pii_warning | 개인정보를 빼고 다시 입력하도록 안내. 답 없음으로 합치지 않음 |

같은 채팅창 ID라도 사용자나 선택 사업이 다르면 NLP 문맥을 공유하지 않는다.
후보 선택 알림은 기존 후보를 다시 검색하는 요청이 아니다.
자동 재시도하지 않는다. 시간 초과 때도 NLP가 이미 처리했을 수 있다.

## 4. 오류와 현재 지원 범위

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | 질문·사업 ID·대화 UUID·선택 입력 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED / ORIGIN_NOT_ALLOWED | 계정·역할·Origin 제한 |
| 404 | NOT_FOUND | 없거나 비활성인 사업 |
| 502 | NLP_BAD_RESPONSE | 잘못된 응답, 서버 간 인증 오류, 허용 범위 밖 근거·외부 화면 경로 |
| 503 | NLP_UNAVAILABLE | 연결 실패·일시 이용 불가 |
| 504 | NLP_TIMEOUT | 연결·응답 제한 시간 초과 |
| 500 | INTERNAL_ERROR | 예상하지 못한 서버 오류 |

NLP 서비스 오류를 사용자 로그인 만료나 답 없음으로 처리하지 않는다.

현재는 질문·선택 알림 중계와 응답 변환을 제공한다. 질문 기록 저장·조회·답 없음 처리·보관 설정은 아직 제공하지 않는다.
문서·Q&A 등록·시드·색인·지식 동기화도 별도 연결이 필요하다. 자료가 없으면 해당 허용 목록은 빈 배열이다.
실제 NLP·Compose 통합 검증은 별도로 수행한다.
