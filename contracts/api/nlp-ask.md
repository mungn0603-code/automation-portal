# NLP 물어보기 API (`POST /v1/ask`)

Spring이 NLP 서비스에 사용자 질문을 넘기고 답을 받는 API다. 되묻기(`clarify`) 처리가 이 문서의 핵심이다.

- 대상: Spring(백엔드) 담당
- 기준: `nlp/app/main.py`, `nlp/app/engine.py` (`feature/nlp` 브랜치)
- 표시: **현재**는 구현됨, **제안**은 협의 후 구현
- 예시의 문서 ID, 답변 문장, 점수는 형식을 보여 주기 위한 값이다

---

## 1. 왜 되묻기를 처리해야 하나

NLP는 엉뚱한 답을 막으려고, 확신이 없으면 바로 답하지 않고 후보를 돌려준다(`status: "clarify"`). 평가 질문 73개 기준 결과는 다음과 같다.

| 결과 | 건수 |
|---|---|
| 바로 답함 | 31 |
| 되물음 | 23 |
| 모른다고 함 | 10 |
| 엉뚱한 답 | 0 |

(답 있는 질문 64건 기준, 11-03) 되물은 23건은 모두 후보 안에 정답이 있다. Spring이 `clarify`를 `no_answer`처럼 처리하면 이 23건이 사용자에게 "모르겠습니다"로 보인다.

---

## 2. 호출

| 항목 | 값 |
|---|---|
| 메서드·경로 | `POST /v1/ask` |
| 인증 | `X-Service-Token: <NLP_SERVICE_TOKEN>` 헤더. 없거나 틀리면 401 |
| 호출 주체 | Spring만. 프론트엔드가 직접 부르지 않는다 |
| 상태 | NLP는 대화별 연속 답 없음 횟수만 저장한다(`conversation_id` 기준, 질문 내용은 저장하지 않음). 그 밖의 값은 턴마다 모두 보낸다 |

### 요청

```json
{
  "query": "내일 하루 쉬려면 어떻게 하죠",
  "allowed_doc_ids": ["doc-1", "doc-2"],
  "allowed_qa_keys": ["QA-01", "QA-02"],
  "intent": null,
  "conversation_id": "chat-8f2c",
  "none_selected": false
}
```

| 필드 | 형식 | 필수 | 설명 |
|---|---|---|---|
| `query` | 문자열, 1~500자 | 예 | 사용자 질문 원문 |
| `allowed_doc_ids` | 문자열 배열 | 아니요 (기본 `[]`) | 이 사용자가 볼 수 있는 문서 ID. Spring이 계산한다 |
| `allowed_qa_keys` | 문자열 배열 | 아니요 (기본 `[]`) | 이 사용자가 볼 수 있는 Q&A 키. Spring이 계산한다 |
| `intent` | 문자열 또는 `null` | 아니요 | 사용자가 되묻기 후보에서 고른 의도. 처음 질문에는 보내지 않는다 |
| `conversation_id` | 문자열 1~100자 또는 `null` | 아니요 (권장) | 대화(채팅창) 하나를 가리키는 값. Spring이 정한다. 없으면 매번 첫 답 없음으로 안내한다 (5절) |
| `none_selected` | 불리언 | 아니요 (기본 `false`) | 되묻기 후보에서 "해당 없음"을 골랐다. NLP는 답을 찾지 않고 답 없음으로 센다. `intent`와 함께 보내면 400 |

- 허용 목록이 비어 있으면 그 종류(Q&A·문서)로는 답하지 않는다. "전체 허용"으로 해석하지 않는다.
- 권한 밖의 Q&A·문서는 답으로 나가지 않고, 그 의도는 후보 이름에도 나오지 않는다.

### 응답 공통 필드

| 필드 | 형식 | 설명 |
|---|---|---|
| `status` | `answered` / `clarify` / `no_answer` / `pii_warning` | 아래 3절 |
| `intent` | 문자열 또는 `null` | 답한 의도. `answered`에서 의도를 정해 답했을 때 값이 있다. 답 종류(`answer.type`)는 QA·SCREEN뿐 아니라 DOC일 수도 있다 (그 의도의 문서 구절로 답했거나, Q&A 답이 질문에 맞지 않아 출처 문서 구절로 넘어간 경우). 의도 없이 전체 문서에서 구절을 찾은 DOC는 `null`이다 |
| `confidence` | 숫자 또는 `null` | 질문이 등록된 주제와 얼마나 가까운지 (0~1). 화면 표시용이 아니다 |
| `answer` | 객체 또는 `null` | `answered`일 때만 값이 있다. 아래 4절 |
| `candidates` | 배열 | 후보 의도. 각 항목은 `intent`, `name`, `confidence`. `clarify`일 때 보여 준다 |
| `guide` | 객체 또는 `null` | 화면에 그대로 보여 줄 안내. `kind`(`more` / `rephrase` / `contact`)와 `text`. 5절 |
| `masked_query` | 문자열 | 모든 상태에 있다. 개인정보를 `[개인정보]`로 가린 질문이고, 감지한 것이 없으면 원문과 같다. 질문 기록에는 상태와 관계없이 이 값만 저장한다. 이름처럼 감지 규칙에 없는 정보는 가려지지 않는다 |

---

## 3. 상태별 Spring 처리

| `status` | 뜻 | Spring이 할 일 |
|---|---|---|
| `answered` | 답을 찾음 | `answer`와 그 아래 `guide.text`를 보여 준다 (4절) |
| `clarify` | 어느 쪽인지 확실하지 않음 | `candidates`와 "해당 없음"을 보여 준다 (5절) |
| `no_answer` | 근거를 찾지 못함 | `guide.text`를 보여 준다. `guide.kind`가 `contact`이면 대화를 끝낸다 |
| `pii_warning` | 질문에 개인정보가 있음 | 개인정보를 빼고 다시 입력하라고 안내한다. 답 없음으로 끝내지 않는다 |

`clarify`일 때 `candidates`는 1개 이상이다. `no_answer`, `answered`에도 `candidates`가 들어 있을 수 있지만 보여 주지 않는다.

---

## 4. `answer` 형식

`answer.type`에 따라 필드가 다르다.

**QA**: 등록된 Q&A 답변

```json
{"type": "QA", "qa_key": "QA-01", "text": "연차는 근태 시스템에서 ...", "source_doc": "근태 안내서", "source_page": 2,
 "source_doc_id": "doc-1", "source_quote": "연차는 사용일 3영업일 전까지 ..."}
```

| 필드 | 형식 | 설명 |
|---|---|---|
| `source_doc`, `source_page` | 문자열·숫자, 없을 수 있음 | 등록된 출처 문서 이름과 쪽 |
| `source_doc_id` | 문자열 또는 `null` | 출처 문서를 열 값. 출처 문서가 권한 밖이거나 색인되지 않았으면 `null` |
| `source_quote` | 문자열 또는 `null` | 출처 문서·쪽의 원문 구절 중 이 Q&A와 가장 가까운 것. `null` 조건은 위와 같다 |

**DOC**: 문서 원문 구절. 최대 3개

```json
{"type": "DOC", "passages": [
  {"doc_id": "doc-1", "title": "근태 안내서", "page": 3, "snippet": "토요일 마감은 ...", "score": 0.71, "rerank": 0.83}
]}
```

| 필드 | 형식 | 설명 |
|---|---|---|
| `passages[].score` | 숫자 | 질문과 구절의 코사인 점수 |
| `passages[].rerank` | 숫자, 없을 수 있음 | 재순위 점수. 재순위 모델이 켜져 있을 때만 있다 |

- 구절 순서: `rerank`가 있으면 `rerank` 높은 순이다. 이때 `score`만 보면 순서가 뒤바뀌어 보일 수 있다. `rerank`가 없으면 `score` 높은 순이다.
- `score`, `rerank`는 화면 표시용이 아니다. 예전의 `rule` 필드는 구절 규칙 제거로 더 이상 오지 않는다 (D-62). Spring은 순서를 바꾸지 않고 받은 순서대로 보여 준다.

**SCREEN**: 포털 화면 경로

```json
{"type": "SCREEN", "path": "/my-tasks"}
```

- 답은 등록 답변, 문서 원문, 화면 경로뿐이다. NLP는 문장을 새로 만들지 않는다.
- QA·DOC에는 출처(문서명, 쪽)를 함께 보여 준다.

근거 항목별 필드:

| 근거 | QA | DOC (`passages[]`마다) |
|---|---|---|
| 출처 종류 | `type` = `QA` (등록된 안내) | `type` = `DOC` (문서) |
| 문서 이름, 쪽 | `source_doc`, `source_page` | `title`, `page` |
| 인용 문구 | `source_quote` | `snippet` |
| 문서를 열 값 | `source_doc_id` | `doc_id` |

---

## 5. 되묻기 흐름

```mermaid
flowchart TD
    Q["사용자 질문"] --> A["POST /v1/ask"]
    A -- "answered" --> OK["답 + 자세한 내용은 담당자에게 (guide: more, 횟수 0으로)"]
    A -- "no_answer, 연속 1번째" --> RE["다시 말씀해 주세요 (guide: rephrase)"]
    RE --> Q
    A -- "no_answer, 연속 2번째부터" --> H["담당자 안내 후 종료 (guide: contact)"]
    A -- "pii_warning" --> PW["개인정보 빼고 다시 입력 (횟수에 넣지 않음)"]
    PW --> Q
    A -- "clarify" --> C["후보 + 해당 없음 표시 (횟수에 넣지 않음)"]
    C -- "후보 선택" --> R["같은 query + intent로 다시 호출"]
    R --> A
    C -- "해당 없음" --> N["같은 query + none_selected: true로 호출"]
    N --> A
```

### 5-1. 첫 질문 → `clarify`

```json
{
  "status": "clarify",
  "intent": null,
  "confidence": 0.6512,
  "answer": null,
  "candidates": [
    {"intent": "annual_leave", "name": "연차 신청", "confidence": 0.6512},
    {"intent": "sick_leave", "name": "병가와 갑작스러운 결근", "confidence": 0.5981}
  ]
}
```

후보는 하나만 고르는 토글(라디오) 목록으로 보여 준다. 표시는 `name`, 선택 값은 `intent`다. 목록 끝에 "해당 없음"을 Spring(화면)이 항상 추가한다. 후보가 1개여도 빼지 않는다.

"해당 없음"이 필요한 이유: 주제는 같지만 등록된 답이 없는 질문(예: "연차 수당은 얼마예요")도 `clarify`로 온다. 평가 기준 범위 밖 near 50건 중 28건이다. 이때 후보("연차 신청")를 고르면 질문과 맞지 않는 답이 나간다 (R-27). 사용자가 빠져나갈 선택지가 "해당 없음"뿐이다.

```
이 중 찾으시는 내용이 있나요?
( ) 연차 신청
( ) 병가와 갑작스러운 결근
( ) 해당 없음
```

### 5-2. 후보 선택 → 다시 호출

```json
{
  "query": "내일 하루 쉬려면 어떻게 하죠",
  "allowed_doc_ids": ["doc-1", "doc-2"],
  "allowed_qa_keys": ["QA-01", "QA-02"],
  "intent": "annual_leave"
}
```

- `query`는 첫 질문과 같은 값을 보낸다.
- 허용 목록은 이 시점에 다시 계산해 보낸다.
- `intent`가 있으면 NLP는 확신 판정을 건너뛰고 그 의도의 답을 찾는다. 개인정보 검사와 권한 필터는 그대로 거친다.
- 고른 의도의 답이 권한 밖이면 `no_answer`가 올 수 있다.
- 등록되지 않은 `intent`를 보내면 400이다.

### 5-3. 답 없음 순서와 `guide` (D-66)

순서는 NLP가 `conversation_id`별 **연속 답 없음 횟수**로 정한다. Spring·화면은 횟수를 세지 않고 `guide`를 그대로 보여 준다.

| 응답 | `guide.kind` | `guide.text` | 횟수 |
|---|---|---|---|
| `answered` | `more` | 자세한 내용은 담당자에게 문의해 주세요. | 0으로 |
| `no_answer` 연속 1번째 | `rephrase` | 찾으시는 답을 찾지 못했어요. 다시 말씀해 주세요. | +1 |
| `no_answer` 연속 2번째부터 | `contact` | 답을 찾지 못했어요. 담당자에게 문의해 주세요. | +1 |
| `clarify`, `pii_warning` | `null` | | 그대로 |

- "해당 없음"을 고르면 같은 `query`에 `none_selected: true`를 넣어 호출한다. NLP는 답을 찾지 않고 `no_answer`로 센다.
- 후보를 골라 다시 호출한 결과가 `no_answer`여도 똑같이 센다.
- `conversation_id`를 보내지 않으면 매번 1번째로 보고 `rephrase`를 준다.
- 30분 동안 그 대화에 질문이 없으면 횟수를 버린다. NLP를 재시작해도 0부터다.
- 답 아래에 담당자 문의 안내를 항상 붙이는 이유: NLP는 문장을 만들지 않으므로(D-07) 질문 일부만 답하는 경우를 구분하지 못한다. 예: "영어 학원비도 지원돼요"에는 교육비 규정(외부 강의 포함)을, "빔프로젝터 있는 방 잡고 싶어요"에는 회의실 예약 방법을 답한다.

### 5-4. 후보 화면을 아직 만들지 못했을 때 (최소안)

후보 이름을 글자로 나열하고 "아래 중 하나로 다시 질문해 주세요"라고 안내한다. `clarify`를 `no_answer`와 같이 "모르겠습니다"로만 처리하지 않는다.

---

## 6. 오류

본문은 Spring 공통 형식 `{"code", "message", "fieldErrors"}`이다. 특정 입력 항목과 관계없는 오류는 `fieldErrors`가 `[]`이다. 오류 본문에 입력값은 되돌려주지 않는다.

| HTTP | `code` | 언제 | `fieldErrors` |
|---|---|---|---|
| 400 | `VALIDATION_ERROR` | `query`가 비었거나 500자 초과, 형식 오류 | 문제 항목마다 1개. 예: `field: "query"` |
| 400 | `UNKNOWN_INTENT` | 등록되지 않은 `intent` | `field: "intent"` |
| 401 | `NLP_UNAUTHORIZED` | 서비스 토큰 없음·불일치. 사용자 로그인 만료와 다르다 | `[]` |
| 404 | `NOT_FOUND` | 없는 문서 색인 삭제 | `[]` |
| 422 | `INVALID_FILE` | `POST /v1/index`의 `file`을 PDF로 읽을 수 없음(PDF가 아닌 파일, 빈 파일, 깨진 PDF). 기존 색인은 그대로 | `field: "file"`, `message: "PDF 아님"` |
| 422 | `NO_TEXT` | `POST /v1/index`의 PDF에 텍스트가 없음(스캔 PDF 등). 기존 색인은 그대로 | `field: "file"`, `message: "텍스트 없음"` |

```json
{
  "code": "VALIDATION_ERROR",
  "message": "입력값을 확인해 주세요.",
  "fieldErrors": [{"field": "query", "message": "질문은 1자 이상 500자 이하여야 합니다."}]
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
| `POST /v1/index` | 문서 PDF 색인. multipart `doc_id`, `title`, `file` |
| `PUT /v1/kb` | 의도·예시·Q&A 전체 교체. [nlp-kb.md](nlp-kb.md) |
| `DELETE /v1/index/{doc_id}` | 문서 색인 삭제. 없으면 404 |

상세는 `nlp/docs/plan.md`와 `nlp/docs/architecture.md`에 있다.
