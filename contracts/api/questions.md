# 물어보기 API

화면은 Spring의 `POST /api/questions`를 호출한다. NLP 서버 주소·서비스 토큰·허용 목록은 서버에서 관리한다.
NLP 서비스 간 요청은 [NLP ask 계약](nlp-ask.md), 오류 형식은 [공통 오류](errors.md)를 따른다.
NLP 담당자용 테이블·식별자·공개 범위는 [Spring 저장 구조](nlp-spring-storage.md)를 따른다.

## 1. 권한과 요청

활성 역할이 있는 로그인 사용자에게 제공하며 열람 전용 사용자도 이용할 수 있다.
승인 대기·비활성·역할 없는 사용자는 거부한다. 변경 요청의 허용 Origin과 세션 쿠키가 필요하다.
선택한 활성 사업의 자료만 검색한다.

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
| `query` | string | 필수. 공백이 아닌 1~500자. 유니코드 코드 포인트 기준 |
| `conversationId` | UUID 또는 null | 첫 질문은 생략·null. 응답 ID를 같은 채팅창의 후속 질문·선택 알림에 사용 |
| `noneSelected` | boolean | 생략·null이면 false. 후보에서 해당 없음 선택 |
| `candidateSelected` | boolean | 생략·null이면 false. 후보를 선택해 화면에서 해당 근거를 표시했다는 알림 |

선택 알림에는 기존 `conversationId`가 필요하고 두 선택을 동시에 true로 지정할 수 없다.
선택 알림의 `query`는 후보를 받았던 질문과 같은 값으로 보낸다.
허용 문서·Q&A 목록은 서버가 계산한다.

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
FILE 문서의 PDF 원본은 로그인 상태에서 `GET /api/documents/{documentId}/file?businessId=...`로 열람한다. 열람 시 선택 사업의 공개 범위를 다시 검사한다. 자세한 입력·응답은 [문서 API](documents.md)를 따른다.

## 3. 결과 처리와 오류

| status | 화면 처리 |
| --- | --- |
| answered | answer와 guide 표시. 후보 선택 알림의 answer=null이면 기존 선택 근거 유지 |
| clarify | candidates와 해당 없음 표시. 후보를 고르면 근거를 표시하고 candidateSelected=true로 알림 |
| no_answer | guide 표시. rephrase는 재질문, contact는 담당자 안내 후 종료 |
| pii_warning | 개인정보를 빼고 재입력하도록 안내 |

같은 채팅창 ID라도 사용자·사업이 다르면 문맥을 공유하지 않는다.

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | 질문·ID·선택·페이지·필터 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED / ORIGIN_NOT_ALLOWED | 계정·역할·Origin 제한 |
| 404 | NOT_FOUND | 질문 API의 없거나 비활성인 사업, 관리 API의 없는 기록 |
| 409 | CONFLICT | 답 없음이 아닌 기록 처리·보관 설정 버전 불일치 |
| 502 | NLP_BAD_RESPONSE | 잘못된 NLP 응답·서버 간 인증 오류·권한 밖 근거 |
| 503 | NLP_UNAVAILABLE | NLP 연결 실패·일시 이용 불가 |
| 504 | NLP_TIMEOUT | NLP 시간 초과 |
| 500 | INTERNAL_ERROR | 기록·감사 저장 등 서버 오류 |

NLP 오류는 로그인 만료나 답 없음으로 처리하지 않는다. 상세 오류 형식은 [공통 오류](errors.md)를 따른다.
질문 내용은 현재 masked_query만 저장하며 기본 자동 삭제는 없다. 선택 알림은 일반 질문과 구분한다.
기록 저장 실패는 500이다. NLP에서 이미 처리했을 수 있으므로 자동 재시도하지 않는다.

## 4. 관리자 질문 기록 목록

`GET /api/admin/questions` — 활성 관리자만 허용하며 관리자 화면 열람 전용은 거부한다.

| 쿼리 | 규칙 |
| --- | --- |
| businessId | 선택. 양수 bigint. 생략 시 비활성 사업 포함 전체, 없는 사업이면 빈 목록 |
| status | 선택. answered / clarify / no_answer / pii_warning |
| requestType | 선택. QUESTION / CANDIDATE_SELECTED / NONE_SELECTED. 생략 시 모두 포함 |
| handled | 선택. false는 미처리 답 없음, true는 처리된 답 없음. status와 모순되면 빈 목록 |
| page | 기본 0. 음수·조회 범위 초과는 400 |
| size | 기본 20. 1~100 |

최신 시각·ID 순으로 반환한다. totalElements는 필터 결과 행 수다. 질문만 셀 때는 requestType=QUESTION을 사용한다.

```json
{
  "items": [{
    "id": "10", "userId": "2", "businessId": "1",
    "conversationId": "66e8a852-59e5-4681-b681-36c43d267ee8",
    "requestType": "QUESTION", "maskedQuery": "[개인정보] 질문",
    "status": "no_answer", "intent": null, "confidence": null,
    "contextUsed": false, "handledBy": null, "handledAt": null, "createdAt": "2026-11-11T00:00:00Z"
  }],
  "page": 0, "size": 20, "totalElements": 1, "totalPages": 1
}
```

페이지 밖 조회도 200·빈 items와 전체 건수를 반환한다. 목록에 과거 답변·후보 스냅샷과 사용자 이메일은 포함하지 않는다.

## 5. 답 없음 질문 처리

`POST /api/admin/questions/{questionId}/handle` — 활성 관리자·허용 Origin이 필요하며 요청 본문은 없다.
no_answer 기록 한 건을 처리한다. NONE_SELECTED의 답 없음도 가능하며 같은 대화의 다른 기록은 유지한다.

```json
{"id": "10", "handledBy": "1", "handledAt": "2026-11-11T00:00:00Z"}
```

최초 처리자·시각을 저장하고 중복 요청에도 같은 정보를 반환한다. 목록의 handledBy·handledAt은 미처리일 때 null이다.
원래 질문·결과는 유지하며 처리 상태와 질문 내용 없는 감사 이력을 한 트랜잭션으로 저장한다.
200은 처리 완료·중복 요청, 404는 기록 없음, 409는 no_answer가 아닌 기록이다.

모든 성공 응답은 `Cache-Control: no-store`다.
처리 취소·과거 답변 상세 조회는 아직 제공하지 않는다.
의도·예시·Q&A 관리는 [NLP 지식 관리 API](nlp-management.md)를 따른다. 문서 등록·열람·색인·삭제는 [문서 API](documents.md)를 따른다.
현재 선택 알림에는 후보 식별자가 없어 선택된 근거·의도와 이전 질문 연결은 기록하지 않는다.

## 6. 질문 기록 단건 삭제

`DELETE /api/admin/questions/{questionId}` — 활성 관리자·허용 Origin이 필요하며 요청 본문은 없다.
상태·처리 여부와 관계없이 관리자가 선택한 한 건을 영구 삭제한다. 미처리 답 없음의 자동 보관 정책과는 별개인 수동 삭제다.

성공은 빈 본문의 `204 No Content`다. 없는 기록·삭제 후 재요청은 404이며 감사 이력을 추가하지 않는다.
질문·결과 스냅샷은 제거하고 감사에는 삭제자·시각·대상 ID만 남긴다. 삭제와 감사 저장은 한 트랜잭션이며 실패하면 500이다.
권한·입력 오류는 공통 오류 표를 따른다. 같은 대화의 다른 기록과 NLP 메모리 문맥은 변경하지 않는다.


## 7. 질문 기록 보관 설정

활성 관리자만 조회·변경한다. 초기값은 삭제 안 함이다. 보관 설정은 전체 사업에 공통으로 적용한다.
정리는 서버 시작 1분 후부터 이전 실행 완료 후 10분 간격으로 최대 1,000건씩 실행한다. 실행 간격·건수·활성 여부는 서버 설정으로 조정한다. 설정 API 호출 자체는 기록을 삭제하지 않는다.

`GET /api/admin/questions/retention`은 현재 설정을 반환한다.

```json
{"version": 0, "retentionDays": null, "updatedBy": null, "updatedAt": "2026-11-11T00:00:00Z"}
```

`PUT /api/admin/questions/retention`은 허용 Origin과 조회한 version이 필요하다.

```json
{"version": 0, "retentionDays": 180}
```

| 입력 | 규칙 |
| --- | --- |
| version | 필수. 0 이상 정수, 조회한 설정 버전 |
| retentionDays | null·생략이면 삭제 안 함. 설정하면 1 이상의 int 범위 일수 |

변경 결과는 GET과 같은 구조다. 실제 변경만 버전·변경자·시각과 감사 기록을 갱신한다.
같은 값은 기존 정보를 반환하고, 버전이 다르면 같은 값이어도 409다.

내부 정리는 생성 시각이 현재 시각에서 보관 일수(1일=24시간)를 뺀 기준보다 이전인 기록만 삭제한다. 경계 시각의 기록과 미처리 no_answer는 보존한다. 처리된 no_answer는 생성 시각을 기준으로 정리 대상이 된다.

매 배치마다 현재 설정을 확인하며 null이면 삭제하지 않는다. 다른 요청이 처리 중인 기록은 건너뛰고 다음 실행에서 다시 확인한다. 자동 정리 감사에는 시스템 실행과 삭제 건수·적용 기간·기준 시각만 남긴다. NLP 문맥 TTL은 이 설정과 별개다.

실행 설정은 [백엔드 로컬 실행](../../docs/development/backend-local.md)의 질문 기록 정기 정리 안내를 따른다. 실패한 배치는 롤백하며 다음 주기에 다시 시도한다. 개발용 시드 실행과 자동 테스트에서는 정기 작업을 등록하지 않는다.

## 8. 질문 통계

`GET /api/admin/questions/stats` — 활성 관리자만 허용한다.

| 쿼리 | 규칙 |
| --- | --- |
| businessId | 선택. 양수 ID. 생략 시 비활성 사업 포함 전체, 없는 사업이면 모두 0 |
| days | 기본 30. 1~365. 요청 시각에서 days×24시간 전부터 요청 시각 전까지 집계 |

```json
{
  "from": "2026-10-12T00:00:00Z", "to": "2026-11-11T00:00:00Z",
  "counts": {"questions": 120, "answered": 80, "clarify": 25, "noAnswer": 13, "piiWarning": 2,
             "candidateSelected": 18, "noneSelected": 4},
  "topIntents": [{"intentKey": "annual_leave", "name": "연차 신청", "count": 21}],
  "topNoAnswer": [{"maskedQuery": "법인카드 분실 신고는?", "count": 3, "lastAskedAt": "2026-11-10T03:00:00Z"}]
}
```

- counts의 결과별 건수는 일반 질문(QUESTION)만 센다. 선택 알림은 candidateSelected·noneSelected로 따로 센다.
- 후보 선택률은 candidateSelected / clarify다. 같은 질문에서 여러 번 고르면 각각 세므로 근사값이다.
- topIntents는 바로 답한 일반 질문의 최종 의도별 상위 10개다. name은 현재 의도 이름이며 지금 없는 키면 null이다.
- topNoAnswer는 답 없음 일반 질문을 마스킹 문장이 같은 것끼리 묶은 상위 10개다. 처리 여부와 관계없이 센다.
- 보관 설정으로 지워진 기록은 세지 않는다. 성공 응답은 `Cache-Control: no-store`다.
