# NLP 지식 교체 API (`PUT /v1/kb`)

관리자가 의도·예시 질문·Q&A를 등록·수정·삭제하면 Spring이 **전체 목록**을 NLP에 보내 바로 반영하는 API다 (명세 F17).

- 대상: Spring(백엔드) 담당
- 기준: `nlp/app/main.py` (`feat/nlp/kb-reload` 브랜치)
- 합의(2026-11-06, 백엔드): Spring DB가 원본이다. NLP는 Spring DB를 직접 읽지 않는다. 인증은 `/v1/ask`와 같은 `X-Service-Token`이다

---

## 1. 요청

```http
PUT /v1/kb
X-Service-Token: <NLP_SERVICE_TOKEN>
Content-Type: application/json
```

```json
{
  "revision": 12,
  "intents": [
    {"intent_key": "annual_leave", "name": "연차 신청", "business": "", "target_type": "QA", "target": "QA-01"},
    {"intent_key": "my_tasks", "name": "내 할 일", "business": "", "target_type": "SCREEN", "target": "/tasks"}
  ],
  "examples": [
    {"intent_key": "annual_leave", "example": "연차 어떻게 신청해요"}
  ],
  "qa": [
    {"qa_key": "QA-01", "business": "사업 1;사업 2", "question": "연차는 어떻게 신청하나요?",
     "answer": "사용일 3영업일 전까지 ...", "source_doc": "사내 생활 안내서 (예시)", "source_page": 1,
     "similar_questions": ["내일 하루 쉬려면 어떻게 해요", "연차 쓰려면 누구한테 말해요"]}
  ]
}
```

| 필드 | 필수 | 설명 |
|---|---|---|
| `revision` | 예 | 지식 판 번호. 1 이상 정수. Spring이 지식을 바꿀 때마다 1씩 올린다 |
| `intents` | 예, 1개 이상 | `target_type`은 `QA`·`DOC`·`SCREEN`. `QA`면 `target`은 `qa_key`, `DOC`면 문서 제목, `SCREEN`이면 화면 경로 |
| `examples` | 예, 1개 이상 | `intent_key`는 `intents`에 있어야 한다 |
| `qa` | 아니오 | `source_page`는 정수 또는 `null`. `/v1/ask` 답의 `answer.source_page`로 그대로 나간다 |
| `business` | 아니오 | 전체 공통은 빈 문자열 `""`. 여러 사업은 `;`로 잇는다 (더미팩 형식) |
| `qa[].similar_questions` | 아니오 | 그 Q&A의 유사 질문 목록. 생략·빈 목록·제한은 아래 "유사 질문" 절 (초안, 11-13) |

`intents`·`examples`가 빈 목록이면 400이다. 의도나 예시 질문이 하나도 없으면 질문을 분류할 수 없어서다. Spring은 마지막 의도·예시 질문은 지우지 못하게 막는다(의도를 모두 비우는 운영은 지원하지 않는다).

필드 이름은 더미팩 CSV(`intents.csv`, `intent_examples.csv`, `qa.csv`)의 열 이름과 같다.

### 유사 질문 (`similar_questions`, 초안 11-13)

직원이 그 Q&A를 찾을 때 실제로 쓸 법한 다른 표현이다("비품 신청" Q&A에 "마우스 고장났는데 바꿔 줘요"). NLP는 이 문장들을 그 Q&A의 추가 검색 키로 쓴다. 질문과 Q&A 원문, 유사 질문 중 가장 가까운 값이 그 Q&A의 검색 점수가 된다(D-74). 답으로 내보내지는 않는다.

| 경우 | NLP 처리 |
|---|---|
| 필드 생략 (키 없음) | 그 Q&A는 NLP 지식 폴더 파일(`expected_questions.csv`의 `QA:<qa_key>` 행)을 그대로 쓴다. 필드를 아직 보내지 않는 Spring과도 맞는다 |
| 빈 목록 `[]` | 그 Q&A의 유사 질문을 쓰지 않는다. 파일에 있던 것도 쓰지 않는다(전체 삭제) |
| 목록 | 이 목록으로 바꾼다. 파일의 그 Q&A 행은 쓰지 않는다 |
| 같은 목록 안 중복 | 앞뒤 공백을 뺀 문장이 같으면 하나로 합친다(오류 아님) |

제한: Q&A 하나에 **최대 30개**, 문장마다 **1~200자**(앞뒤 공백 뺀 길이), 공백만 있는 문장은 안 된다. 어기면 400 `VALIDATION_ERROR`(`field: "qa"`, 메시지에 `qa_key`)이고 판 전체를 받지 않는다(다른 검증과 같다).

- 30개: 지금 더미팩은 Q&A마다 15개다. 두 배 여유를 둔다. 지식을 바꿀 때마다 전부 다시 임베딩하므로(Q&A 100개 × 30 = 3,000문장이면 수십 초로 추정, 측정 전) 위를 막는다
- 200자: 사무 질문 한 문장 길이. `/v1/ask` 질문 한도 500자보다 짧게 둔다
- 키: Spring은 유사 질문을 Q&A ID에 연결해 저장하고, NLP에는 그때의 `qa_key`와 함께 보낸다(11-13 백엔드). 키가 바뀌어도 목록은 따라간다
- 개인정보: NLP는 유사 질문에 개인정보 검사를 하지 않는다. 관리자 화면에서 질문 기록을 옮겨 적을 때 개인정보를 넣지 않도록 안내한다
- 문서 구절·화면의 예상 질문은 이번 범위가 아니다. NLP 파일로 둔다

## 2. 응답

**200은 새 지식으로 교체가 끝난 뒤에 돌려준다.** 교체하는 동안(더미팩 191문장 기준 약 2초, Windows x86 CPU) 들어온 질문은 이전 지식으로 답한다. Spring의 호출 제한 시간은 30초 이상을 권한다.

```json
{"revision": 12, "intents": 16, "qa": 14, "config_fingerprint": "6e1bd4befb3c"}
```

| HTTP | `code` | 언제 | Spring 처리 |
|---|---|---|---|
| 200 | — | 교체 완료. 지금과 같은 `revision`을 다시 보내도 200이고 다시 만들지 않는다 | 끝 |
| 400 | `VALIDATION_ERROR` | 형식 오류, 키 중복, 없는 의도·Q&A를 가리킴, Q&A는 있는데 Q&A 의도가 없음. `fieldErrors`에 항목과 키 | **재시도하지 않는다.** 데이터를 고친 뒤 새 판으로 보낸다 |
| 401 | `NLP_UNAUTHORIZED` | 토큰 없음·불일치 | 설정 확인 |
| 409 | `STALE_REVISION` | 보낸 판이 NLP에 반영된 판보다 오래됨 | **재시도하지 않는다.** 최신 판을 보냈는지 확인한다 |
| 500 | `KB_BUILD_FAILED` | 새 지식으로 엔진을 만들다 실패. 이전 지식은 그대로 쓴다 | 같은 판으로 재시도 |
| — | — | 시간 초과·연결 실패 | 같은 판으로 재시도 |

교체는 한 번에 하나씩 처리한다. 문서 색인(`POST /v1/index`, `DELETE /v1/index/{doc_id}`)도 같은 순서를 기다린다.

## 3. 재시도와 재시작 복구

- **재시도:** 같은 `revision`으로 다시 보내도 안전하다. 이미 반영된 판이면 200만 돌려준다. 재시도 간격·횟수는 Spring이 정한다(예: 1·5·30초 뒤 3번).
- **NLP 재시작:** NLP는 마지막으로 받은 판을 `NLP_DATA_DIR/kb/`에 저장하고, 재시작하면 그 판으로 뜬다. 받은 적이 없으면 시드 지식(`NLP_KB_DIR`)으로 뜨고 판 번호는 `null`이다.
- **맞추기:** `GET /health`가 `kb_revision`을 준다. Spring은 다음 때 이 값을 DB의 판 번호와 비교한다.
  - Spring이 시작할 때
  - 재시도를 다 써도 실패했을 때 (주기적으로)

| NLP `kb_revision` | Spring 처리 |
|---|---|
| `null` 또는 DB보다 낮음 | 전체 목록을 DB 판 번호로 다시 보낸다 |
| DB와 같음 | 할 일 없음 |
| DB보다 높음 | **자동으로 다시 보내지 않는다** (보내도 409). DB 복구 등으로 판이 어긋난 것이므로 오류로 기록하고 사람이 확인한다. DB 판 번호를 NLP보다 높게 올려 보내거나, NLP의 `NLP_DATA_DIR/kb/`를 지우고 재시작하면(`null`) 다시 맞출 수 있다 |

```json
{"status": "ok", "config_fingerprint": "6e1bd4befb3c", "kb_revision": 12}
```

## 4. 협의 필요

| 항목 | 내용 | 상태 |
|---|---|---|
| 기준값 | 확신 기준값은 앞으로 관리자 설정으로 관리한다. 이번에는 NLP 환경변수 값을 유지하고, 설정 기능을 구현할 때 전달 필드와 반영 방식을 따로 맞춘다 (11-06 백엔드) | **보류** |
| 비활성 항목 (11-12, PR #43 대조) | Spring은 의도·Q&A를 지우지 않고 비활성화한다. NLP에는 **활성 의도·그 예시·활성 Q&A만** 보낸다. Spring은 활성 의도가 비활성 Q&A를 가리키는 것을 허용하지만, 그 상태로 보내면 NLP가 "없는 Q&A를 가리킵니다" 400으로 판 전체를 거절한다. 이런 의도는 빼고 보내거나, Q&A를 비활성화할 때 화면에서 알린다. 비활성 의도의 예시를 보내도 "없는 의도" 400이다. 예시가 0개인 의도, 아직 색인 안 된 문서를 가리키는 DOC 의도는 그대로 받는다(200, 11-12 확인) | **전달 구현 때 확인** |
| 의도 정의 문장 | `intent_definitions.yaml`(D-63)은 Spring DB에 없고 `PUT /v1/kb`로도 오지 않는다. NLP 지식 폴더의 파일을 계속 쓴다. 정의 파일에 없는 새 의도도 예시로 순위·답이 나온다(11-12, 가짜 임베딩 테스트 환경에서 확인) | **현재** |
| 유사 질문 (11-13) | Spring이 Q&A별 목록을 저장하고 `similar_questions`로 보낸다. 등록·수정 요청에 목록을 함께 받아 전체 교체, 빈 목록은 전체 삭제(백엔드 제안). 시드는 `expected_questions.csv`의 `QA:` 행. 위 "유사 질문" 절의 생략·빈 목록·제한을 확인받는다. NLP 수신 구현과 Spring 후속 PR(#49 다음) | **초안, 확인 대기** |
| 사업별 필터 | NLP는 `business`를 저장만 하고 답을 거르지 않는다. 사용자가 볼 수 있는 Q&A·문서는 `/v1/ask`의 `allowed_qa_keys`·`allowed_doc_ids`로 Spring이 정한다 | **현재** |
