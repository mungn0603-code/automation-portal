# NLP 물어보기 API (`POST /v1/ask`)

Spring이 NLP 서비스에 사용자 질문을 넘기고 답을 받는 API다. 근거 형식(4절)과 되묻기(`clarify`) 처리(5절)가 이 문서의 핵심이다.

- 대상: Spring(백엔드) 담당
- 기준: `nlp/app/main.py`, `nlp/app/engine.py` (`feat/nlp/evidence-first` 브랜치, D-69. main 미반영 실험)
- 표시: **현재**는 구현됨, **제안**은 협의 후 구현
- 예시의 문서 ID, 답변 문장, 점수는 형식을 보여 주기 위한 값이다

---

## 1. 무엇이 바뀌었나 (D-69, 11-09)

NLP는 **근거 우선**으로 답한다. 질문과 가까운 근거(등록된 안내 Q&A, 문서 구절, 화면) 5개를 찾고, 판정 모델이 질문과 근거 원문을 함께 읽어 답이 들어 있는지 점수를 매긴다. 그 점수로 즉답·되묻기·답 없음을 정한다.

Spring에 영향이 있는 변경은 세 가지다.

| 변경 | 이전 | 지금 |
|---|---|---|
| 답 형식 | QA는 `source_doc`·`source_page`·`source_doc_id`·`source_quote`, DOC는 `passages[]` | **모든 근거가 같은 필드**: `type`, `doc_title`, `page`, `quote`, `doc_id` (4절) |
| 되묻기 후보 `candidates` | 의도 이름 목록. 고르면 `intent`를 넣어 다시 호출 | **근거 목록(답과 같은 형식)**. 고르면 그 근거를 그대로 보여 주고 `candidate_selected: true`로 알린다 (5절) |
| 요청 `intent` | 되묻기에서 고른 의도 | **없앰**. 보내도 무시한다 |

의도 순위는 `intents`로 따로 준다(명세 F21 상위 3개 포함률용). 화면에 보여 주지 않는다.

---

## 2. 호출

| 항목 | 값 |
|---|---|
| 메서드·경로 | `POST /v1/ask` |
| 인증 | `X-Service-Token: <NLP_SERVICE_TOKEN>` 헤더. 없거나 틀리면 401 |
| 호출 주체 | Spring만. 프론트엔드가 직접 부르지 않는다 |
| 상태 | NLP는 대화별 연속 답 없음 횟수와, `ASK_CONTEXT`를 켰을 때 직전 질문 원문 한 문장만 메모리에 둔다(`conversation_id` 기준, 5-3절). 그 밖의 값은 턴마다 모두 보낸다 |

### 요청

```json
{
  "query": "내일 하루 쉬려면 어떻게 하죠",
  "allowed_doc_ids": ["doc-1", "doc-2"],
  "allowed_qa_keys": ["QA-01", "QA-02"],
  "conversation_id": "chat-8f2c",
  "none_selected": false,
  "candidate_selected": false
}
```

| 필드 | 형식 | 필수 | 설명 |
|---|---|---|---|
| `query` | 문자열, 1~500자 | 예 | 사용자 질문 원문 |
| `allowed_doc_ids` | 문자열 배열 | 아니요 (기본 `[]`) | 이 사용자가 볼 수 있는 문서 ID. Spring이 계산한다 |
| `allowed_qa_keys` | 문자열 배열 | 아니요 (기본 `[]`) | 이 사용자가 볼 수 있는 Q&A 키. Spring이 계산한다 |
| `conversation_id` | 문자열 1~100자 또는 `null` | 아니요 (권장) | 대화(채팅창) 하나를 가리키는 값. Spring이 정한다. 채팅창을 새로 열면 새 값을 쓴다. 없으면 매번 첫 답 없음으로 안내한다 (5절) |
| `none_selected` | 불리언 | 아니요 (기본 `false`) | 되묻기 후보에서 "해당 없음"을 골랐다. NLP는 답을 찾지 않고 답 없음으로 센다 |
| `candidate_selected` | 불리언 | 아니요 (기본 `false`) | 되묻기 후보를 골랐다. NLP는 답을 찾지 않고 `answered`(`answer: null`)로 센다. `none_selected`와 함께 `true`면 400 |

- 허용 목록이 비어 있으면 그 종류(Q&A·문서)로는 답하지 않는다. "전체 허용"으로 해석하지 않는다.
- 권한 밖의 Q&A·문서는 검색 순위에도 들어가지 않는다. 화면 근거는 권한과 무관하다.

### 응답 공통 필드

| 필드 | 형식 | 설명 |
|---|---|---|
| `status` | `answered` / `clarify` / `no_answer` / `pii_warning` | 아래 3절 |
| `answer` | 근거 또는 `null` | `answered`일 때만 값이 있다. 4절 |
| `candidates` | 근거 배열 | `clarify`일 때 후보. 다른 상태에서는 `[]` |
| `intent` | 문자열 또는 `null` | 답한 근거의 의도. 문서 구절이면 `null`. 질문 기록용 |
| `confidence` | 숫자 또는 `null` | 근거 점수 최고점 (0~1, 판정 점수와 검색 코사인의 가중 합, D-70). 넷째 자리로 반올림한 값이고 판정은 반올림 전 값으로 한다. 화면 표시용이 아니다 |
| `intents` | 배열 | 의도 순위 상위 3개(`intent`, `name`, `confidence`). 권한 밖 의도는 빠진다. 명세 F21 평가·기록용이고 화면에 보여 주지 않는다 |
| `guide` | 객체 또는 `null` | 화면에 그대로 보여 줄 안내. `kind`(`more` / `rephrase` / `contact`)와 `text`. 5절 |
| `masked_query` | 문자열 | 모든 상태에 있다. 개인정보를 `[개인정보]`로 가린 질문이고, 감지한 것이 없으면 원문과 같다. 질문 기록에는 이 값만 저장한다. 직전 질문과 이어 붙여 찾았어도 지금 질문만 담는다 |
| `context_used` | 불리언 | 직전 질문과 이어 붙여 찾은 후보면 `true`(이때 `status`는 항상 `clarify`이고 `confidence`는 지금 질문만의 최고점). 5-3절 |

---

## 3. 상태별 Spring 처리

| `status` | 뜻 | Spring이 할 일 |
|---|---|---|
| `answered` | 답이 든 근거를 찾음 | `answer`와 그 아래 `guide.text`를 보여 준다 (4절) |
| `clarify` | 답이 있을 법한 근거는 있지만 확실하지 않음 | `candidates`와 "해당 없음"을 보여 준다 (5절) |
| `no_answer` | 근거를 찾지 못함 | `guide.text`를 보여 준다. `guide.kind`가 `contact`이면 대화를 끝낸다 |
| `pii_warning` | 질문에 개인정보가 있음 | 개인정보를 빼고 다시 입력하라고 안내한다. 답 없음으로 끝내지 않는다 |

---

## 4. 근거 형식 (`answer`, `candidates[]`)

모든 근거는 같은 필드를 갖는다. 그 종류에 없는 값은 `null`이다.

```json
{"type": "QA", "label": "연차는 어떻게 신청하나요?", "text": "사용일 3영업일 전까지 근태 시스템에서 ...",
 "doc_title": "사내 생활 안내서", "page": 1, "quote": "연차는 사용일 3영업일 전까지 ...", "doc_id": "doc-1",
 "path": null, "qa_key": "QA-01", "intent": "annual_leave", "score": 0.83}
```
```json
{"type": "DOC", "label": "정보 보안 수칙 > 3. 개인정보", "text": null,
 "doc_title": "정보 보안 수칙", "page": 3, "quote": "참여자 명단 등 개인정보가 들어간 파일은 ...", "doc_id": "doc-3",
 "path": null, "qa_key": null, "intent": null, "score": 0.77}
```
```json
{"type": "SCREEN", "label": "내 할 일 보기", "text": null, "doc_title": null, "page": null, "quote": null, "doc_id": null,
 "path": "/my-tasks", "qa_key": null, "intent": "my_tasks", "score": 0.71}
```

| 보여 줄 것 | 필드 | QA (등록된 안내) | DOC (문서) | SCREEN (화면) |
|---|---|---|---|---|
| 출처 종류 | `type` | `QA` | `DOC` | `SCREEN` |
| 답 | `text` / `quote` / `path` | 등록 답변 `text` | 원문 구절 `quote` | 화면 경로 `path` (Spring이 `base_path` 결합) |
| 문서 이름, 쪽 | `doc_title`, `page` | 등록된 출처 문서·쪽 | 그 구절의 문서·쪽 | 없음 |
| 인용 문구 | `quote` | 출처 문서·쪽에서 이 Q&A와 가장 가까운 원문 구절 | 구절 원문 | 없음 |
| 문서를 열 값 | `doc_id` | 출처 문서 id. 권한 밖이거나 색인되지 않았으면 `null`(이때 `quote`도 `null`) | 문서 id | 없음 |
| 후보 표시 이름 | `label` | 등록된 질문문 (예: "개인 카드로 낸 비용은 어떻게 돌려받나요?") | 문서 제목 > 구절 앞의 가장 가까운 절 제목 (예: "정보 보안 수칙 > 3. 개인정보"). 절 제목이 없으면 문서 제목 | 의도 이름 (예: "내 할 일 보기") |

- `score`는 근거 점수(0~1, 판정 점수와 검색 코사인의 가중 합)이고 화면 표시용이 아니다.
- 답은 등록 답변, 문서 원문, 화면 경로뿐이다. NLP는 문장을 새로 만들지 않는다 (D-07).

---

## 5. 되묻기와 안내 순서

```mermaid
flowchart TD
    Q["사용자 질문"] --> A["POST /v1/ask"]
    A -- "answered" --> OK["답 + 자세한 내용은 담당자에게 (guide: more, 횟수 0으로)"]
    A -- "no_answer, 연속 1번째" --> RE["다시 말씀해 주세요 (guide: rephrase)"]
    RE --> Q
    A -- "no_answer, 연속 2번째부터" --> H["담당자 안내 후 종료 (guide: contact)"]
    A -- "pii_warning" --> PW["개인정보 빼고 다시 입력 (횟수에 넣지 않음)"]
    PW --> Q
    A -- "clarify" --> C["근거 후보 + 해당 없음 (횟수에 넣지 않음)"]
    C -- "후보 선택" --> SHOW["그 근거를 그대로 보여 줌 + 같은 query + candidate_selected: true로 호출"]
    SHOW --> A
    C -- "해당 없음" --> N["같은 query + none_selected: true로 호출"]
    N --> A
```

### 5-1. `clarify` 후보

후보는 하나만 고르는 목록으로 보여 준다. 표시는 `label`과 출처(`doc_title`, `page`), 선택하면 그 근거를 `answered`의 `answer`처럼 보여 준다. 목록 끝에 "해당 없음"을 Spring(화면)이 항상 추가한다.

```
이 중 찾으시는 내용이 있나요?
( ) 연차는 어떻게 신청하나요?  — 사내 생활 안내서 1쪽
( ) 사내 생활 안내서 > 1. 휴가와 결근  — 1쪽
( ) 해당 없음
```

"해당 없음"이 필요한 이유: 주제는 같지만 답이 없는 질문(예: "연차 수당은 얼마예요")도 `clarify`로 올 수 있다.

### 5-2. 답 없음 순서와 `guide` (D-66)

순서는 NLP가 `conversation_id`별 **연속 답 없음 횟수**로 정한다. Spring·화면은 횟수를 세지 않고 `guide`를 그대로 보여 준다.

| 응답 | `guide.kind` | `guide.text` | 횟수 |
|---|---|---|---|
| `answered` | `more` | 자세한 내용은 담당자에게 문의해 주세요. | 0으로 |
| `no_answer` 연속 1번째 | `rephrase` | 찾으시는 답을 찾지 못했어요. 다시 말씀해 주세요. | +1 |
| `no_answer` 연속 2번째부터 | `contact` | 답을 찾지 못했어요. 담당자에게 문의해 주세요. | +1 |
| `clarify`, `pii_warning` | `null` | | 그대로 |

- "해당 없음"을 고르면 같은 `query`에 `none_selected: true`를 넣어 호출한다. NLP는 답을 찾지 않고 `no_answer`로 센다.
- 후보를 고르면 같은 `query`에 `candidate_selected: true`를 넣어 호출한다. NLP는 답을 찾지 않고 `answered`로 세어 횟수를 0으로 하고, `answer`는 `null`이다. Spring은 고른 후보를 답으로 보여 주고 그 아래 `guide.text`(`more`)를 붙인다.
- `conversation_id`를 보내지 않으면 매번 1번째로 보고 `rephrase`를 준다.
- 30분 동안 그 대화에 질문이 없으면 횟수를 버린다. NLP를 재시작해도 0부터다.
- 답 아래에 담당자 문의 안내를 항상 붙이는 이유: NLP는 문장을 만들지 않으므로(D-07) 질문 일부만 답하는 경우를 구분하지 못한다.

### 5-3. 문맥 후속 질문 (D-72, 기본 켬. `ASK_CONTEXT=0`이면 끔)

"그건 며칠 전까지예요?"처럼 앞 질문 없이는 알 수 없는 질문을 직전 질문과 이어 붙여 다시 찾는다.

- NLP가 `conversation_id`별로 **직전 질문 원문 한 문장**만 메모리에 둔다. 개인정보 경고가 아니면 매 턴 지금 질문으로 덮어쓰고, 개인정보 경고면 지운다. 후보 선택 알림(`candidate_selected`·`none_selected`)은 검색하지 않으므로 기억을 바꾸지 않는다. 로그에 남기지 않는다.
- 지금 질문만으로 즉답이 안 될 때만 "직전 + 지금"으로 다시 찾는다. 그 점수가 지금 질문만, 직전 질문만의 점수보다 모두 높을 때만 쓰고, **항상 `clarify`**로 준다(`context_used: true`). 이어 붙인 결과로 즉답하지 않는다.
- Spring·화면이 할 일은 없다. 채팅창을 새로 열면 새 `conversation_id`를 쓰면 기억이 리셋된다. 30분 동안 질문이 없으면 그 기억은 쓰지 않고, 그 뒤 처음 들어오는 `conversation_id` 요청 때 메모리에서 지운다(요청이 없는 동안에는 메모리에 남는다). NLP를 재시작하면 지워진다.

---

## 6. 오류

본문은 Spring 공통 형식 `{"code", "message", "fieldErrors"}`이다. 특정 입력 항목과 관계없는 오류는 `fieldErrors`가 `[]`이다. 오류 본문에 입력값은 되돌려주지 않는다.

| HTTP | `code` | 언제 | `fieldErrors` |
|---|---|---|---|
| 400 | `VALIDATION_ERROR` | `query`가 비었거나 500자 초과, 형식 오류 | 문제 항목마다 1개. 예: `field: "query"` |
| 401 | `NLP_UNAUTHORIZED` | 서비스 토큰 없음·불일치. 사용자 로그인 만료와 다르다 | `[]` |
| 404 | `NOT_FOUND` | 없는 문서 색인 삭제 | `[]` |
| 422 | `INVALID_FILE` | `POST /v1/index`의 `file`을 PDF로 읽을 수 없음(PDF가 아닌 파일, 빈 파일, 깨진 PDF). 기존 색인은 그대로 | `field: "file"`, `message: "PDF 아님"` |
| 422 | `NO_TEXT` | `POST /v1/index`의 PDF에 텍스트가 없음(스캔 PDF 등). 기존 색인은 그대로 | `field: "file"`, `message: "텍스트 없음"` |

```json
{
  "code": "VALIDATION_ERROR",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [{"field": "query", "message": "질문은 공백이 아닌 1자 이상 500자 이하여야 합니다."}]
}
```

---

## 7. 협의 필요

| 항목 | 내용 | 상태 |
|---|---|---|
| `matched_question` 추가 | 답에 쓴 등록 질문문을 응답에 더해 "이 내용을 찾으세요? 예/아니요" 한 번으로 확인한다. 기존 필드는 바꾸지 않고 하나만 더한다. `candidates` 항목에도 같은 값을 넣으면 토글에 "연차 신청 — 연차는 어떻게 신청하나요?"처럼 보여, 맞지 않는 후보를 사용자가 알아보고 "해당 없음"을 고르기 쉽다 (R-27) | **제안** |
| 후보 선택 결과 기록 | 질문 기록에 사용자가 고른 `intent`와 최종 응답의 `intent`를 따로 남긴다. 질문 내용은 `masked_query` 기준이다. NLP는 이 기록으로 의도 예시 문장을 보강한다 | 합의 (Spring 구현) |
| 오류 본문 형식 | 6절 | **현재** |
| `masked_query` 전 상태 반환 | 2절 | **현재** |

---

## 8. 그 밖의 NLP API

| 경로 | 용도 |
|---|---|
| `GET /health` | 상태 확인. 토큰 없이 호출한다. `config_fingerprint`(설정 지문)와 `kb_revision`(반영된 지식 판)을 함께 준다 |
| `POST /v1/search` | 문서 구절 검색. [nlp-search.md](nlp-search.md) |
| `POST /v1/index` | 문서 PDF 색인. multipart `doc_id`, `title`, `file` |
| `PUT /v1/kb` | 의도·예시·Q&A 전체 교체. [nlp-kb.md](nlp-kb.md) |
| `DELETE /v1/index/{doc_id}` | 문서 색인 삭제. 없으면 404 |

상세는 `nlp/docs/plan.md`와 `nlp/docs/architecture.md`에 있다.
