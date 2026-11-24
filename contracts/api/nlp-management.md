# Spring 관리자용 NLP 지식 관리 API

프론트에서 호출하는 Spring `/api/admin/nlp/**` 관리 API다.

활성 관리자에게 제공한다. 관리자 화면 열람 전용 계정도 실제 관리자 역할이 필요하다.
현재 의도·초기 예시 등록, 의도·예시 통합 수정과 의도·예시·지식 판 조회를 제공한다. Q&A 목록·편집 상세 조회·등록·수정·비활성화도 제공한다. 의도·Q&A는 삭제 대신 비활성화하며 원본 저장이 확정된 뒤 NLP에 자동 반영한다.
저장 컬럼과 대상 연결은 [Spring 저장 구조](nlp-spring-storage.md), 지식 전송은 [NLP 지식 교체 계약](nlp-kb.md)을 따른다.

## 1. 공통 페이지

| 쿼리 | 규칙 |
| --- | --- |
| page | 기본 0. 0 이상 정수, 조회 가능한 페이지 범위를 초과하면 400 |
| size | 기본 20. 1~100 |

items와 page·size·totalElements·totalPages를 반환한다. ID는 문자열이며 항목 ID 오름차순이다.
한 응답의 전체 건수·항목·연결 정보는 같은 DB 스냅샷에서 조회한다. 서로 다른 페이지 요청 사이에는 다른 관리자의 변경이 반영될 수 있다.
페이지 범위를 넘으면 빈 items와 전체 건수를 반환한다. 모든 성공 응답은 Cache-Control: no-store다.

## 2. 의도 목록

`GET /api/admin/nlp/intents`

비활성 의도·사업과 색인 대기·삭제된 문서의 대상 연결도 관리 정보로 조회한다.
검색용 허용 목록은 질문 API에서 별도로 계산한다.

| items 필드 | 의미 |
| --- | --- |
| id / intentKey / name | Spring 의도 ID / NLP 키 / 표시 이름 |
| businessScope | ALL / SELECTED |
| businesses | 지정 공개 사업의 id·name·active. 사업 ID 순 |
| target | type(QA / DOC / SCREEN)과 종류별 연결 값 |
| active | 의도 활성 상태 |
| exampleCount | 해당 의도의 등록 예시 수 |

대상은 QA면 qaId·qaKey, DOC면 documentId·documentTitle, SCREEN이면 path를 채운다. 다른 종류의 값은 null이다.

## 3. 의도별 예시

`GET /api/admin/nlp/intents/{intentId}/examples`

intentId는 목록에서 받은 Spring 의도 ID다. 응답은 intentId와 공통 페이지 구조를 사용한다.
items의 각 항목은 예시 id와 example(원문)을 포함한다.
기존 의도의 예시가 없으면 200·빈 목록이고, 의도 자체가 없으면 404다. 비활성 의도의 예시도 조회한다.

## 4. 지식 판 조회

`GET /api/admin/nlp/knowledge`

Spring 원본 지식의 revision과 updatedAt을 반환한다. 초기 판은 1이다.

```json
{"revision": 1, "updatedAt": "2026-11-11T00:00:00Z"}
```

이 응답의 revision은 Spring DB 기준이다. NLP 반영 여부는 아래 상태 조회를 사용한다.
의도·초기 예시 등록, 의도·예시 내용 변경과 Q&A 등록·내용 변경 시 판을 1 증가시킨다. 개발 시드도 원본 내용·공개 사업·예시가 바뀌면 실행당 판을 한 번 증가시키고, 무변경 재실행은 판을 유지한다. 변경이 확정되면 최신 전체 목록 전송을 예약한다.

### NLP 반영 상태·재시도

`GET /api/admin/nlp/knowledge/sync`

```json
{
  "revision": 12,
  "status": "RETRYING",
  "nlpRevision": 11,
  "attempts": 1,
  "error": "RETRYABLE",
  "checkedAt": "2026-11-13T00:00:00Z",
  "nextAttemptAt": "2026-11-13T00:00:01Z"
}
```

| 필드 | 의미 |
| --- | --- |
| revision | Spring 원본 판 |
| status | PENDING 대기, SYNCING 확인·전송 중, SYNCED 마지막 확인에서 일치, RETRYING 자동 재시도 대기, FAILED 확인·조치 필요 |
| nlpRevision | 마지막으로 확인한 NLP 판. 미확인 또는 시드 지식이면 null |
| attempts | 현재 판의 연속 실패 횟수. 성공·원본 변경·수동 재시도 시 초기화 |
| error | INVALID_KNOWLEDGE·UNAUTHORIZED·STALE_REVISION·BAD_RESPONSE·RETRYABLE·INTERNAL_ERROR. 정상·대기는 null |
| checkedAt | 마지막 상태 확인·반영 시도 시각. 미시도이면 null |
| nextAttemptAt | 다음 시도 예정 시각. FAILED는 다음 상태 확인 예정 시각 |

저장 성공은 NLP 반영 완료를 뜻하지 않는다. 전송 중 새 변경이 저장되면 최신 판을 이어서 반영하며, 자동 반영 실패로 원본을 취소하거나 판을 올리지는 않는다.
일시 장애는 1·5·30초 뒤 재시도하고 이후에는 1분 간격으로 복구를 계속 확인한다. 정상 반영 뒤에도 1분마다 NLP 판을 확인하며 시드·낮은 판으로 재시작했다면 전체 지식을 다시 보낸다.
잘못된 지식 데이터는 같은 판을 자동 재전송하지 않는다. 인증·잘못된 응답 오류는 설정·배포 상태가 회복되면 같은 판으로 자동 재시도한다. NLP 판이 더 높을 때는 자동으로 덮어쓰지 않는다. 상태 조회는 외부 서버를 즉시 호출하는 대신 마지막 확인 결과를 반환하므로 `checkedAt`을 함께 표시한다.

`POST /api/admin/nlp/knowledge/retry`

설정·연결을 확인한 뒤 최신 원본의 재시도를 예약한다. 요청 본문은 없고 성공은 빈 본문의 `202 Accepted`다.
일반 재시도는 원본 판을 유지한다. `STALE_REVISION`이고 확인된 NLP 판이 현재 Spring 판 이상이면 NLP 판보다 1 큰 새 판으로 현재 Spring 지식을 반영한다. DB만 복원·초기화한 경우에는 현재 Spring 지식이 반영할 원본인지 확인한 뒤 요청한다. 새 판을 만들 수 없는 번호 범위 초과는 409다.
반영 결과는 상태 조회로 확인한다.
자동 반영을 비활성화한 서버에서는 예약도 실행되지 않는다. 오류는 공통 401·403·409·500을 따른다.

## 5. 의도·초기 예시 등록

`POST /api/admin/nlp/intents`

```json
{
  "revision": 1,
  "intentKey": "annual_leave",
  "name": "연차 신청",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "targetType": "SCREEN",
  "qaId": null,
  "documentId": null,
  "path": "/my-tasks",
  "active": true,
  "examples": ["연차는 어디서 신청하나요?"]
}
```

- revision은 지식 판 조회에서 받은 양수다. 판 충돌·intentKey 중복은 409이며 최신 목록과 판을 확인한 뒤 재요청한다.
- intentKey·name은 공백이 아닌 문자열이며 각각 최대 100·255자다. 키는 대소문자와 공백을 포함한 입력 그대로 비교·저장한다.
- businessScope은 ALL 또는 SELECTED다. businessIds는 필수 목록이며 ALL이면 비어 있어야 하고 SELECTED이면 중복 없는 활성 사업 ID가 하나 이상 필요하다.
- targetType은 QA·DOC·SCREEN 중 하나다. QA는 존재하는 qaId, DOC는 삭제되지 않은 documentId, SCREEN은 path만 채우고 나머지 연결 값은 null로 둔다. 문서 색인 준비 여부·Q&A 활성 상태와 의도 활성 상태는 별개다.
- path는 `/`로 시작하는 내부 경로다. `//` 시작·`://`·역슬래시·제어 문자는 허용하지 않는다. 공개 대상의 실제 접근 권한은 질문 API에서 별도로 검사한다.
- active와 examples는 필수다. examples는 빈 목록도 허용하며 각 원문은 공백이 아닌 최대 500자 문자열이다. 같은 의도 안의 동일 원문은 중복 등록할 수 없다.
- 모든 ID는 선행 0 없는 양수 문자열이며 DB ID 범위 안이어야 한다.

성공 시 201과 `{"id":"17","revision":2}`를 반환한다. 의도·공개 사업·예시·판 증가·감사는 함께 저장되며 실패하면 모두 롤백된다.

## 6. 의도·예시 통합 수정

`PUT /api/admin/nlp/intents/{intentId}`

의도 정보와 해당 의도에 속한 **전체 예시 목록**을 함께 전달한다. intentId는 수정할 Spring 의도 ID다.
편집 초기값은 [NLP 지식 관리 API](nlp-management.md)의 **7. 의도·예시 편집 상세 조회** 절에서 받은 의도·전체 예시·revision을 사용한다.
의도 필드의 입력 길이·공개 사업·답변 대상·키 중복 규칙은 등록과 같으며 현재 의도 자신의 키는 중복에서 제외한다.
새로 연결하는 사업은 활성 상태여야 하고 변경하는 답변 대상은 현재 유효해야 한다. 기존 사업·대상 연결은 비활성·삭제 상태여도 그대로 유지해 저장하거나 의도를 비활성화할 수 있다.

```json
{
  "revision": 2,
  "intentKey": "annual_leave",
  "name": "연차 신청",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "targetType": "SCREEN",
  "qaId": null,
  "documentId": null,
  "path": "/my-tasks",
  "active": true,
  "examples": [
    {"id": "101", "example": "연차는 어디서 신청하나요?"},
    {"example": "휴가 신청 방법 알려주세요"}
  ]
}
```

examples는 필수 목록이며 항목마다 공백이 아닌 최대 500자 example을 지정한다.

- 기존 항목은 현재 의도에 속한 id를 지정한다. 원문을 수정해도 ID와 생성 시각을 유지한다.
- 신규 항목은 id를 생략하거나 null로 지정한다.
- 요청 목록에서 빠진 기존 항목은 삭제한다. 편집 상세 조회에서 받은 **전체 예시 목록**을 편집해 전달해야 한다.
- ID 중복·다른 의도의 ID·존재하지 않는 ID·원문 중복은 400이다. 예시의 표시 순서는 저장하지 않는다.
- 빈 목록으로 기존 예시를 모두 제거하려면 다른 활성 의도에 예시가 하나 이상 남아 있어야 하며, 없으면 409다. 비활성 의도의 예시는 남은 예시로 세지 않는다.
- 의도 자체는 active=false로 비활성화한다. 비활성화 시에도 유지할 예시를 목록에 포함해야 한다.

성공 시 200으로 의도 ID·지식 판과 저장 후 전체 예시를 ID 순으로 반환한다. 신규 예시 ID도 포함한다.

```json
{"id":"17","revision":3,"examples":[{"id":"101","example":"연차는 어디서 신청하나요?"},{"id":"129","example":"휴가 신청 방법 알려주세요"}]}
```

내용이 같으면 현재 판과 예시를 반환하고 저장·판 증가·감사를 생략한다. 사업·예시 목록 순서 차이는 내용 변경으로 보지 않는다.
무변경 요청도 현재 revision과 입력·참조 유효성 검사를 통과해야 한다.
의도·예시 저장, 판 1 증가, 전후 감사는 하나의 트랜잭션으로 처리하며 실패하면 함께 롤백한다. 의도 생성 시각은 유지한다.
NLP 반영 결과는 [NLP 지식 관리 API](nlp-management.md)의 **NLP 반영 상태·재시도** 절에서 확인한다.

## 7. 의도·예시 편집 상세 조회

`GET /api/admin/nlp/intents/{intentId}`

활성 관리자가 편집할 의도 정보·전체 예시·전체 지식 revision을 한 번에 조회한다.
셋은 같은 DB 스냅샷 기준이며, 조회 중 다른 관리자가 저장해도 서로 다른 시점의 내용을 섞어 반환하지 않는다.
별도 지식 판 조회나 예시 페이지 조회 없이 이 응답으로 편집을 시작한다.

```json
{
  "id": "17",
  "revision": 2,
  "intentKey": "annual_leave",
  "name": "연차 신청",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "targetType": "SCREEN",
  "qaId": null,
  "documentId": null,
  "path": "/my-tasks",
  "active": true,
  "examples": [
    {"id": "101", "example": "연차는 어디서 신청하나요?"}
  ]
}
```

id를 제외한 필드는 통합 수정 요청과 같은 구조다. 사업 ID는 오름차순이며 ALL이면 businessIds는 빈 목록이다.
examples는 페이지 구분 없이 예시 ID 순으로 모두 반환한다. 예시가 없으면 빈 목록이며 의도 자체가 없으면 404다.
비활성 의도, 비활성 사업·삭제된 문서를 참조하는 의도도 조회할 수 있다. 수정 시 새로 연결하는 사업·대상의 유효성을 검사하며 기존 연결은 유지할 수 있다.
조회는 지식 판·감사를 변경하지 않는다.

## 8. 프론트 의도 편집·저장 흐름

1. 목록에서 의도를 선택하면 편집 상세를 조회한다. 성공하기 전에는 저장을 막고 실패 응답을 빈 예시 목록으로 대체하지 않는다.
2. 상세 응답의 id는 URL에 사용할 값으로 보관하고, 나머지 필드를 편집 초기값으로 복사한다. 원본과 편집본을 분리해 취소·변경 여부 확인에 사용한다.
3. 화면에서는 임시 편집만 한다. 의도만 수정하면 기존 예시를 모두 유지하고, 예시만 수정하면 의도 정보는 그대로 유지한다.
4. 저장 시 `PUT /api/admin/nlp/intents/{id}`로 편집한 의도 정보와 **전체 examples**, 상세 조회에서 받은 revision을 보낸다. 저장 중에는 중복 저장과 추가 편집을 막는다.
5. 성공 응답의 revision과 examples로 원본·편집본을 갱신한다. 신규 항목도 이제 서버가 발급한 예시 ID를 사용한다. 같은 저장 요청을 신규 id=null 상태로 반복하지 않는다.
6. 취소 시 임시 편집을 버린다. 서버에는 저장 요청 전까지 변경이 없다.

```javascript
// 편집 진입: 상세 한 번으로 의도·전체 예시·revision을 함께 받는다.
const detail = await getIntentDetail(intentId);
const { id, ...initialForm } = detail;
let original = structuredClone(initialForm);
let form = structuredClone(initialForm);

// 저장 버튼: form에는 PUT 명세의 필드만 유지한다.
const saved = await updateIntent(id, form);
form.revision = saved.revision;
form.examples = saved.examples;
original = structuredClone(form);
```

위 함수는 각 GET·PUT 호출을 나타내는 예시다. API 오류 시에는 성공 갱신 코드를 실행하지 않는다.

| 화면 조작 | examples 전송 방식 |
| --- | --- |
| 기존 예시 유지·수정 | 기존 id를 유지하고 example 원문을 전달 |
| 신규 예시 추가 | id를 생략하거나 null로 전달. 화면 전용 임시 키는 요청에서 제외 |
| 예시 삭제 | 해당 항목을 전체 목록에서 제외 |
| 의도 정보만 수정·숨김 | 기존 전체 예시를 유지. 숨김은 active=false |
| 예시만 수정 | 의도 정보를 유지하고 전체 편집 결과를 전달 |

목록 화면과 예시 페이지 조회는 탐색·열람용이다. 해당 페이지의 일부 예시를 통합 수정에 보내면 나머지는 삭제 대상이 되므로 편집 초기값으로 사용하지 않는다.

오류 처리:

- 400: 입력·필드 오류를 표시하고 편집 내용을 유지한다.
- 404: 편집 대상이 없음을 알리고 목록으로 돌아갈 수 있게 한다.
- 409: 판 충돌·키 중복·마지막 예시 제거가 원인일 수 있다. 입력한 내용을 보존하고 상세를 다시 조회해 최신 원본과 비교한 뒤 사용자가 수정·재저장하도록 한다. **최신 revision만 기존 편집본에 덮어써 자동 재시도하지 않는다.**
- 통신 오류·5xx: 편집 내용을 보존한다. 저장 결과가 불확실하면 상세를 다시 조회해 실제 반영 여부를 확인한 뒤 다시 저장한다.

revision은 특정 의도만의 버전이 아니라 전체 지식 판이므로 다른 의도의 변경으로도 충돌할 수 있다.

## 9. Q&A 목록 조회

`GET /api/admin/nlp/qa`

공통 page·size를 사용하며 Q&A ID 순으로 반환한다. 비활성 Q&A·사업과 삭제된 출처 문서도 관리 정보로 포함한다.
질문 API의 검색 허용 목록과는 별개이며 실제 관리자만 전체 관리 정보를 볼 수 있다.

| items 필드 | 의미 |
| --- | --- |
| id / qaKey | Spring Q&A ID / NLP Q&A 키 |
| question | 등록 질문 원문 |
| businessScope | ALL / SELECTED |
| businesses | 지정 공개 사업의 id·name·active. 사업 ID 순, ALL이면 빈 목록 |
| source | 출처 문서의 documentId·documentTitle·page·deleted. 출처가 없으면 null |
| active | Q&A 활성 상태 |

출처 문서가 있어도 쪽수 미지정이면 source.page는 null이다. source.deleted는 출처 문서의 삭제 여부다.
목록에는 답변 원문을 포함하지 않으며 선택한 Q&A의 상세에서 조회한다.
범위를 넘는 페이지는 빈 items와 전체 건수를 반환한다.

## 10. Q&A 편집 상세 조회

`GET /api/admin/nlp/qa/{qaId}`

qaId는 목록에서 받은 Spring Q&A ID이며 선행 0 없는 양수 문자열이다.
Q&A 질문·답변 원문, 공개 사업, 출처와 전체 지식 revision을 같은 DB 스냅샷에서 반환한다.
비활성 Q&A와 비활성 사업·삭제된 출처 문서의 연결도 조회하며, 없는 Q&A는 404다.

```json
{
  "id": "7",
  "revision": 4,
  "qaKey": "QA-01",
  "question": "연차는 어디서 신청하나요?",
  "answer": "내 할 일 화면에서 연차 신청 항목을 확인하세요.",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "sourceDocumentId": "9",
  "sourcePage": 3,
  "active": true
}
```

businessIds는 ID 순이고 ALL이면 빈 목록이다. 출처가 없으면 sourceDocumentId·sourcePage 모두 null이며 문서만 지정하고 쪽수가 없으면 sourcePage는 null이다.
질문·답변의 줄바꿈 등 원문을 그대로 반환한다. revision은 의도 상세와 같은 **전체 지식 판**이며 NLP 반영 완료를 뜻하지 않는다.
조회는 지식 판·감사를 변경하지 않는다.

프론트는 Q&A 목록에서 항목을 선택한 뒤 상세를 조회해 질문·답변·공개 범위·출처의 초기값을 구성한다.
상세 조회 실패를 빈 답변이나 신규 Q&A로 취급하지 않는다. 신규 등록은 POST, 기존 Q&A 수정·비활성화는 PUT을 사용한다. 물리 삭제 API는 제공하지 않는다.
의도와 Q&A는 각각의 공개 범위를 가지며 Q&A 상세 응답에 연결된 의도를 중첩 저장하는 기능은 없다.

## 11. Q&A 등록

`POST /api/admin/nlp/qa`

활성 관리자가 원문·공개 범위·선택 출처를 등록한다. 등록 화면을 열 때 `GET /api/admin/nlp/knowledge`로 revision을 조회하고 저장 시 그대로 전달한다.

```json
{
  "revision": 4,
  "qaKey": "QA-NEW",
  "question": "연차는 어디서 신청하나요?",
  "answer": "내 할 일 화면에서 연차 신청 항목을 확인하세요.",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "sourceDocumentId": "9",
  "sourcePage": 3,
  "active": true
}
```

- revision은 조회한 전체 지식 판인 양수다. 다른 지식 변경으로도 충돌할 수 있다.
- qaKey는 공백이 아닌 최대 100자 문자열이다. 기존 비활성 Q&A도 포함해 입력 그대로 동일한 키가 있으면 409다.
- question·answer는 공백이 아닌 원문이며 줄바꿈을 포함해 그대로 저장한다.
- businessScope은 ALL 또는 SELECTED다. 필수 목록 businessIds는 ALL이면 비어 있어야 하고 SELECTED이면 중복 없는 활성 사업 ID가 하나 이상 필요하다.
- sourceDocumentId는 선택 사항이다. 지정하면 존재하고 삭제되지 않은 문서여야 하며 색인 완료 여부는 제한하지 않는다.
- sourcePage는 생략·null 또는 양수다. 쪽수만 지정할 수 없으며 문서만 지정하고 쪽수를 생략할 수 있다.
- active는 필수 boolean이다. 비활성 상태로도 등록할 수 있다.
- 모든 ID는 선행 0 없는 양수 문자열이며 DB ID 범위 안이어야 한다.

Q&A 공개 범위와 출처 문서 공개 범위는 독립적이다. 출처 연결로 문서 열람 권한이 추가되지는 않는다.
의도는 이 요청에서 함께 생성하거나 수정하지 않는다. 특정 의도의 답변 대상으로 연결하려면 등록 후 반환된 Q&A id를 의도 편집의 qaId로 지정한다.

성공 시 201과 `{"id":"7","revision":5}`를 반환한다. Q&A·공개 사업 저장, 지식 판 1 증가, 생성 감사는 같은 트랜잭션이며 실패하면 함께 롤백된다.

프론트는 저장 중 중복 제출을 막고, 성공 후 반환된 id로 상세를 조회해 등록 결과를 확인한다.
이어서 의도를 연결한다면 의도 편집 상세에서 최신 revision을 받아 사용한다.
400·404는 입력 또는 출처 선택을 고치고, 409는 입력을 보존한 채 판 충돌·키 중복 여부를 확인한다.
통신 오류로 성공 여부가 불명확하면 같은 키의 Q&A가 등록됐는지 목록·상세에서 확인한 뒤 다시 저장한다.
최신 revision만 덮어써 자동 재시도하거나 동일 Q&A를 새 키로 중복 생성하지 않는다.

## 12. Q&A 수정·비활성화

`PUT /api/admin/nlp/qa/{qaId}`

활성 관리자가 기존 Q&A의 전체 편집 결과를 저장한다. 요청 필드는 등록 POST와 같으며 입력·공개 사업·출처 규칙도 동일하다.
기존 비활성 Q&A를 포함해 다른 Q&A와 qaKey가 같으면 409이고, 현재 Q&A 자신의 키는 중복에서 제외한다.

- 질문·답변·공개 범위·사업·출처·활성 상태를 모두 전달한다. 출처 제거는 sourceDocumentId·sourcePage를 모두 null로 지정한다.
- active=false는 비활성화, true는 활성화다. 비활성화도 다른 필드와 현재 revision을 함께 전달하는 전체 저장이다.
- Q&A ID·생성 시각과 기존 의도 연결은 유지한다. 키를 바꿔도 연결된 의도를 따로 다시 지정할 필요가 없다.
- Q&A 비활성화는 검색 허용 대상에서 제외하며 연결된 의도의 활성 상태를 자동으로 바꾸지 않는다. 의도 편집은 별도 API를 사용한다.
- 새로 연결하는 사업은 활성 상태여야 하고 변경하는 출처는 미삭제 문서여야 한다. 기존 사업·출처 연결은 비활성·삭제 상태여도 유지해 저장하거나 Q&A를 비활성화할 수 있다. 출처 문서가 같으면 쪽수만 변경할 수도 있다.

성공 시 200과 `{"id":"7","revision":6}`을 반환한다. 실제 내용 변경이 있으면 원본·사업 교체, 지식 판 1 증가, 전후 감사가 같은 트랜잭션으로 저장된다.
내용이 같거나 사업 목록 순서만 바뀌었으면 현재 판을 반환하고 원본·변경 시각·감사는 유지한다. 무변경 요청도 현재 판과 입력·참조 유효성 검사를 통과해야 한다.

프론트 편집 흐름:

1. 편집 진입 시 `GET /api/admin/nlp/qa/{qaId}`를 호출해 원본과 편집본을 분리해 보관한다. 별도 판 조회 결과나 목록 항목을 상세와 합쳐 초기값을 만들지 않는다.
2. 응답의 id를 제외한 필드를 편집본으로 사용한다. 질문·답변·사업·출처·활성 상태 중 바꾸려는 값만 화면에서 변경하고 나머지 값은 유지한다.
3. 저장 시 상세에서 받은 revision과 전체 편집본을 PUT으로 전송한다. 비활성화 버튼도 active=false로 바꾼 전체 편집본을 보낸다.
4. 성공하면 반환된 revision으로 편집본·원본을 갱신하고 목록의 표시도 갱신한다. 저장 중에는 중복 제출과 추가 편집을 막는다.
5. 400·404는 입력·출처 또는 Q&A 존재 여부를 확인한다. 409는 판 충돌·키 중복이 원인일 수 있으므로 편집을 보존하고 최신 상세와 비교한 뒤 다시 저장한다. 최신 revision만 덮어써 자동 재시도하지 않는다.
6. 통신 오류로 결과가 불명확하면 상세를 다시 조회해 저장 여부를 확인한다. 입력값을 버리거나 POST로 새 Q&A를 만들지 않는다.

```javascript
const { id, ...initialForm } = await getQaDetail(qaId);
let original = structuredClone(initialForm);
let form = structuredClone(initialForm);
// 원문 수정, 출처 변경 또는 form.active = false 등 임시 편집
const saved = await updateQa(id, form);
form.revision = saved.revision;
original = structuredClone(form);
```

함수는 GET·PUT 호출을 나타내는 예시이며 오류 시 성공 갱신 코드를 실행하지 않는다.

## 13. 오류

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | ID·페이지·등록/수정 입력 및 연결 조건 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED | 계정 상태·관리자 역할 제한 |
| 404 | NOT_FOUND | 조회·수정할 의도 없음·조회·수정할 Q&A 없음·등록/수정 답변 대상 없음·등록/수정 출처 문서 없음/삭제됨 |
| 409 | CONFLICT | 지식 판 충돌·의도/Q&A 키 중복·다른 활성 의도에 예시가 없는 상태에서 전체 예시 제거 |
| 500 | INTERNAL_ERROR | 서버 처리 오류 |

오류 응답 구조는 [공통 오류](errors.md)를 따른다.

## 14. 물어보기 평가

`POST /api/admin/nlp/eval` — 활성 관리자·허용 Origin이 필요하다. 요청·결과는 저장하지 않는다.

```json
{"csv": "question,intent
연차는 어디서 신청해요,annual_leave
점심 메뉴 추천해 줘,답 없음
"}
```

- csv는 공백이 아닌 20만 자 이하 문자열이다. 첫 줄에 `question`과 `intent`(또는 `expected_intent`) 열이 있어야 하고 질문은 1~200건이다. UTF-8 BOM은 무시한다.
- NLP `POST /v1/eval`로 그대로 전달한다. NLP는 현재 지식 전체(모든 문서·Q&A)로 묻고, 기준값과 대화 문맥은 바꾸지 않는다.
- 응답 제한 시간은 문서 색인용(`NLP_DOCUMENT_READ_TIMEOUT`, 기본 60초)을 쓴다.

```json
{
  "answer_threshold": 0.76, "clarify_threshold": 0.52, "scored": 1, "hits": 1, "unknown_intents": [],
  "rows": [
    {"masked_query": "연차는 어디서 신청해요", "expected": "annual_leave", "top3": ["annual_leave", "sick_leave"],
     "hit": true, "status": "answered", "top_score": 0.8123456},
    {"masked_query": "점심 메뉴 추천해 줘", "expected": "답 없음", "top3": ["welfare"],
     "hit": false, "status": "no_answer", "top_score": 0.31}
  ]
}
```

| 필드 | 의미 |
| --- | --- |
| scored / hits | 정답 의도가 있는 문항 수 / 그중 상위 3개 의도에 정답이 있는 수. 상위 3개 포함률 = hits / scored. intent가 비었거나 `답 없음`·`개인정보 경고`인 문항은 뺀다 |
| unknown_intents | 현재 지식에 없는 정답 의도 키. 오타이거나 숨긴 의도일 수 있다 |
| rows | 입력 순서. masked_query는 개인정보를 가린 질문, status는 현재 기준값의 판정 |
| top_score | 근거 최고점 원점수(반올림 안 함). 개인정보 경고이거나 근거가 하나도 없으면 null(기준값과 관계없이 그 판정 그대로). 화면에서 기준값을 바꿔 볼 때 `top_score ≥ 즉답 기준`이면 즉답, 아니고 `≥ 되묻기 기준`이면 되묻기, 아니면 답 없음으로 다시 판정한다. 실제 기준값은 바꾸지 않는다(D-29) |

오류: 400 VALIDATION_ERROR(field `csv`), 401·403 공통, NLP 연결 실패·다른 평가 진행 중 503 `NLP_UNAVAILABLE`, 시간 초과 504 `NLP_TIMEOUT`, 그 밖의 NLP 오류 502 `NLP_BAD_RESPONSE`.
