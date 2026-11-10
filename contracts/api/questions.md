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

질문·선택 알림 중계와 응답 변환 후 개인정보가 가려진 현재 질문과 결과를 저장한다.
기록에는 사용자·사업·채팅창 ID·요청 종류·결과 상태·문맥 사용 여부·당시 점수와 의도 순위·실제 반환 결과·서버 시각을 남긴다.
질문 내용은 NLP의 `masked_query`만 사용하며 이전 질문·결합 검색문·요청 원문으로 대체하지 않는다.
개인정보 경고도 마스킹된 값으로 기록한다. 통신 실패·응답 오류·권한 밖 근거는 기록하지 않는다.

일반 질문(`QUESTION`)과 선택 알림(`CANDIDATE_SELECTED` / `NONE_SELECTED`)은 별도 행으로 구분한다.
선택 알림을 새 질문으로 집계하거나 기존 질문의 결과를 덮어쓰지 않는다.
현재 요청에는 선택한 후보의 식별자가 없으므로 선택된 근거·의도를 추정해서 저장하지 않는다.
같은 채팅창 ID는 대화 그룹을 구분하며 특정 이전 질문과의 연결·사용자가 실제 표시한 후보의 식별은 아직 지원하지 않는다.

NLP 호출 뒤 기록 저장이 실패하면 500을 반환하며 정상 응답으로 숨기지 않는다. NLP에서는 이미 처리됐을 수 있으므로 자동 재시도하지 않는다.
기록은 기본적으로 자동 삭제하지 않는다. [관리자 목록 조회](#5-관리자-질문-기록-목록)는 제공하며 답 없음 처리·관리자 단건 삭제·보관 설정은 아직 제공하지 않는다.
문서·Q&A 등록·시드·색인·지식 동기화도 별도 연결이 필요하다. 자료가 없으면 해당 허용 목록은 빈 배열이다.
실제 NLP·Compose 통합 검증은 별도로 수행한다.


## 5. 관리자 질문 기록 목록

`GET /api/admin/questions`는 활성 관리자만 사용할 수 있다. 리더·담당자·역할 없는 사용자와 관리자 화면 열람 전용 사용자는 403이다.
세션이 없으면 401, 승인 대기·비활성 계정은 403이다.

| 쿼리 | 규칙 |
| --- | --- |
| businessId | 선택. 양수 bigint ID. 생략하면 전체 사업, 없는 사업이면 빈 목록. 비활성 사업의 과거 기록도 조회 가능 |
| status | 선택. answered / clarify / no_answer / pii_warning |
| requestType | 선택. QUESTION / CANDIDATE_SELECTED / NONE_SELECTED. 생략하면 모두 포함 |
| page | 기본 0. 0 이상이며 조회 가능한 페이지 범위 초과는 400 |
| size | 기본 20. 1~100 |

조건은 함께 적용하고 최신 기록 시각·ID 역순으로 반환한다.
질문 수만 볼 때는 requestType=QUESTION을 지정한다. totalElements는 조건에 해당하는 기록 행 수이며 선택 알림을 새 질문 수로 해석하지 않는다.

```json
{
  "items": [{
    "id": "10", "userId": "2", "businessId": "1",
    "conversationId": "66e8a852-59e5-4681-b681-36c43d267ee8",
    "requestType": "QUESTION", "maskedQuery": "[개인정보] 질문",
    "status": "no_answer", "intent": null, "confidence": null,
    "contextUsed": false, "createdAt": "2026-11-11T00:00:00Z"
  }],
  "page": 0, "size": 20, "totalElements": 1, "totalPages": 1
}
```

`200 OK`, `Cache-Control: no-store`다. 필터·페이지 오류는 `400 VALIDATION_ERROR`, 서버 오류는 `500 INTERNAL_ERROR`로 반환한다.
페이지 밖 조회도 200과 빈 items이며 필터의 totalElements·totalPages는 유지한다.
목록에는 마스킹 질문과 당시 메타데이터만 포함한다. 과거 답변·후보·의도 순위 스냅샷과 사용자 이메일은 반환하지 않는다.
답 없음 처리·단건 삭제·보관 설정과 과거 답변 상세 조회는 아직 지원하지 않는다.
