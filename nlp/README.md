# NLP: 물어보기 서비스 (MVP)

Spring 백엔드만 호출하는 내부 FastAPI 서비스. 답변 문장을 생성하지 않고 등록 답변(QA), 문서 원문 발췌, 화면 경로만 돌려준다.

처음 본다면 [docs/architecture.md](docs/architecture.md)부터 읽는다. 설계 근거와 결정 사항은 [docs/plan.md](docs/plan.md)에 있다.

## MVP 범위

| 포함 | 제외 (다음 단계) |
|---|---|
| 개인정보 입력 감지 → 경고 | 멀티턴 문맥 (지금은 대화별 답 없음 횟수만, D-66) |
| 근거 검색: Q&A·문서 구절·화면을 임베딩 코사인으로 상위 5개 (D-69) | 답 문장 생성 (D-07) |
| 근거 판정: 판정 모델 점수로 즉답·되묻기(근거 후보)·답 없음 (D-69) | DB 저장 (지금은 메모리 + JSON 파일, pgvector는 쓰지 않음, D-36) |
| 의도 순위 상위 3개 (명세 F21, 판정에는 안 씀) | BM25·하이브리드 검색, 로지스틱 회귀 순위 (D-56에서 제거) |
| 허용 문서(`allowed_doc_ids`)·허용 QA(`allowed_qa_keys`) 밖 답변 제외 | |
| PDF 색인·삭제 API, 평가 스크립트 | |
| 의도 정의 YAML (핵심 명사로 순서 조정, 정의 문장 임베딩), 설정 지문 | |

다른 역할과 겹치지 않도록 `nlp/` 밖 파일(`compose.yaml`, `.env.example`, DB 스키마, Spring 코드)은 건드리지 않았다. 통합에 필요한 내용은 아래 "연동" 절에 정리했다.

## 처리 흐름 (`POST /v1/ask`, 근거 우선 D-69)

1. 질문에 숫자 10자리 이상(주민등록번호·전화·계좌), 이메일, 여권번호, 주소가 있으면 `pii_warning`과 해당 부분을 `[개인정보]`로 가린 `masked_query`를 돌려준다 (D-34). 이름은 막지 않는다. 질문 원문은 로그에 남기지 않는다.
2. **검색:** 허용된 근거를 질문과 임베딩 코사인으로 비교해 상위 5개를 찾는다. 근거는 세 가지다. 권한 필터는 순위를 매기기 전에 적용한다.
   - 등록된 안내(Q&A): `allowed_qa_keys` 안의 Q&A. 질문문+답변+그 의도의 정의·상황 문장을 한 덩어리로 본다 (D-71)
   - 문서 구절: `allowed_doc_ids` 안의 문서 구절(400자 이하 조각)
   - 화면: SCREEN 의도. 이름과 의도 정의·상황 문장(`ASK_RULES_FILE`의 `정의`, `상황·조건`)
3. **판정:** 판정 모델 `ANSWER_RERANKER`가 (질문, 근거 원문) 5쌍을 읽어 0~1 점수를 매긴다. 근거 점수는 `ASK_JUDGE_WEIGHT`(w) × 판정 점수 + (1 − w) × 검색 코사인이다(D-70). 판정 모델이 정답 근거를 0점 가까이 줄 때 코사인이 받친다. 근거 점수 최고점이 `ASK_CONFIDENCE_THRESHOLD` 이상이면 그 근거로 `answered`, 아니면 `ASK_CLARIFY_THRESHOLD` 이상인 근거를 최대 `ASK_CANDIDATES`개 후보로 `clarify`, 하나도 없으면 `no_answer`다.
4. 후보는 근거 그 자체다. 사용자가 고르면 Spring이 그 근거를 그대로 보여 주고 `candidate_selected: true`로 알려 답 없음 횟수를 지운다. "해당 없음"은 `none_selected: true`로 보내 답 없음으로 센다 (D-66).

후보 표시 이름 `label`은 Q&A면 등록된 질문문, 화면이면 의도 이름, 문서 구절이면 "문서 제목 > 가장 가까운 절 제목"(구절 앞의 숫자로 시작하는 제목 줄)이다 (D-70). 모든 근거는 같은 필드를 갖는다: 출처 종류(`type`: `QA` 등록된 안내 / `DOC` 문서 / `SCREEN` 화면), 문서 이름·쪽(`doc_title`, `page`), 인용(`quote`), 문서를 열 값(`doc_id`). Q&A는 등록 답변(`text`)도 준다. 형식은 [contracts/api/nlp-ask.md](../contracts/api/nlp-ask.md).

의도 순위(`intents`, 예시·Q&A 질문문·정의 문장과의 코사인, 핵심 명사가 순서를 바꿈 D-63)는 명세 F21의 상위 3개 포함률을 위해 따로 내보내고 판정에는 쓰지 않는다. 예전의 "다룰 수 있나(예시 코사인)"·"답할 수 있나(Q&A 하나와 비교)"·"구절 판정(실패 뒤 대체 경로)" 세 단계는 이 판정 하나로 바뀌었다 (D-69).

## API

모든 `/v1/*` 요청에 `X-Service-Token` 헤더가 필요하다 (없거나 틀리면 401). `doc_id`는 문자열이다.

```jsonc
// POST /v1/ask
{ "query": "연차 어떻게 신청해요", "allowed_doc_ids": ["7", "12"], "allowed_qa_keys": ["QA-01", "QA-02"],
  "conversation_id": "chat-8f2c", "none_selected": false }
// 두 목록 모두 빠지거나 비면 해당 QA·문서는 답하지 않는다 (fail-closed). 화면 근거는 목록과 무관하다

// 응답 (D-69)
{
  "status": "answered",            // answered | clarify | no_answer | pii_warning
  "intent": "annual_leave",        // 답한 근거의 의도. 문서 구절이면 null
  "confidence": 0.83,              // 판정 점수 최고점 (0~1). 화면 표시용이 아니다
  "answer": {                      // 근거 하나. clarify의 candidates[]도 같은 형식
    "type": "QA",                  // QA(등록된 안내) | DOC(문서) | SCREEN(화면)
    "label": "연차는 어떻게 신청하나요?", "text": "사용일 3영업일 전까지 ...",   // text는 QA만
    "doc_title": "사내 생활 안내서 (예시)", "page": 1, "quote": "연차는 사용일 3영업일 전까지 ...", "doc_id": "7",
    "path": null, "qa_key": "QA-01", "intent": "annual_leave", "score": 0.83
  },
  "candidates": [],                // clarify일 때 근거 후보
  "intents": [ { "intent": "annual_leave", "name": "연차 신청", "confidence": 0.91 } ],   // 의도 순위 (명세 F21, 판정에 안 씀)
  "guide": { "kind": "more", "text": "자세한 내용은 담당자에게 문의해 주세요." },
  "masked_query": "연차 어떻게 신청해요"   // 모든 상태에 있다. 감지한 개인정보가 없으면 원문과 같다 (D-45)
}

// 오류 (D-46). 400 VALIDATION_ERROR, 401 NLP_UNAUTHORIZED, 404 NOT_FOUND
{ "code": "VALIDATION_ERROR", "message": "입력값을 확인해 주세요.",
  "fieldErrors": [ { "field": "query", "message": "질문은 1자 이상 500자 이하여야 합니다." } ] }
```

| API | 용도 |
|---|---|
| `POST /v1/index` (multipart: `doc_id`, `title`, `file`=PDF) | 문서 등록·교체. `NLP_DATA_DIR`에 텍스트를 저장해 재시작 후에도 유지. PDF로 읽을 수 없으면 422 `INVALID_FILE`, 텍스트가 없으면(스캔 PDF 등) 422 `NO_TEXT`. 둘 다 기존 색인은 그대로 |
| `DELETE /v1/index/{doc_id}` | 문서 삭제 (없으면 404) |
| `PUT /v1/kb` (JSON: `revision`, `intents`, `examples`, `qa`) | 의도·예시·Q&A 전체 교체. 새 엔진을 다 만든 뒤 바꿔 끼우고 200을 준다. 받은 판은 `NLP_DATA_DIR/kb/`에 저장해 재시작해도 유지한다. 같은 판은 다시 만들지 않고, 오래된 판은 409 `STALE_REVISION` (D-59, [계약서](../contracts/api/nlp-kb.md)) |
| `GET /health` | 상태 확인 (토큰 불필요). `config_fingerprint`는 지식 파일·규칙·모델·설정값의 지문이다. 평가 보고서 맨 위의 지문과 같으면 같은 조건이다. `kb_revision`은 반영된 지식 판(시드 지식이면 `null`) |

API 문서 화면(`/docs`, `/redoc`, `/openapi.json`)은 끈다. 명세 인수 조건이 "문서 화면은 관리자만 열람"이라 NLP가 직접 보여 주지 않는다. 코드에서 만든 OpenAPI 파일은 `nlp/`에서 아래처럼 뽑는다. 모델은 불러오지 않는다.

```bash
NLP_SERVICE_TOKEN=x python -c "import json; from app.main import create_app; print(json.dumps(create_app().openapi(), ensure_ascii=False, indent=2))" > openapi.json
```

Q&A 근거의 `doc_id`·`quote`는 `qa.csv`의 `source_doc`(문서 제목)과 색인할 때 넣은 `title`이 같아야 채워진다 (D-66).

## 실행

```bash
cd nlp
python -m venv .venv
.venv/Scripts/python -m pip install torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu   # Linux/mac은 .venv/bin/python
.venv/Scripts/python -m pip install -r requirements-dev.txt

# 서버 (개발: 더미팩 PDF를 제목=doc_id로 자동 색인)
NLP_SERVICE_TOKEN=dev NLP_SEED_DOCS_DIR=../seed/dummy-pack/08_문서 \
  .venv/Scripts/python -m uvicorn app.main:create_app --factory --port 8000

.venv/Scripts/python -m pytest -q tests   # 모델 없이 동작 검사
.venv/Scripts/python -m eval.run_eval    # 실제 모델로 평가 → eval/results/ (세트·모델별로 같은 파일을 덮어쓴다. `--tag`를 붙이면 `eval/results/experiments/`에 쓰고 커밋하지 않는다)
```

테스트와 평가는 기본으로 `seed/dummy-pack`을 읽는다. 더미팩 지식은 원본(예시 128개)이고 의도 정의 파일이 있어 기본으로 켜진다(D-67). 세트 구성은 아래 "평가 세트" 절(D-69). 다른 더미팩을 쓰려면 `DUMMY_PACK_DIR=<경로>`를 지정한다.

로컬 실행은 첫 실행 때 임베딩·재순위 모델(둘이 합쳐 약 0.94GB)을 `HF_HOME`에 내려받는다. Docker 이미지는 내려받지 않는다(아래 Docker 절).

## 환경변수

| 이름 | 기본값 | 설명 |
|---|---|---|
| `NLP_SERVICE_TOKEN` | (필수) | Spring과 공유. 비어 있으면 시작하지 않는다 |
| `NLP_KB_DIR` | `../seed/dummy-pack/07_물어보기` | `intents.csv`, `intent_examples.csv`, `qa.csv` 위치 |
| `NLP_DATA_DIR` | `./data` | 색인한 문서 텍스트 저장 위치 |
| `NLP_SEED_DOCS_DIR` | (비움) | 개발용. 운영에서는 비워 둔다 |
| `EMBEDDING_MODEL` | `dragonkue/multilingual-e5-small-ko-v2` | 바꾸면 `EMBEDDING_REVISION`·`EMBEDDING_PREFIX`·기준값도 함께 바꾼다 (D-53) |
| `EMBEDDING_REVISION` | `fcfc26bf355882620c48df58be112275bd756f50` | 모델 커밋 해시. 모델을 바꾸면 함께 바꾼다 (D-35) |
| `EMBEDDING_PREFIX` | `query: ` | 입력 앞말. e5 계열이 요구한다. BGE 계열은 빈 값 (D-53) |
| `ASK_CONFIDENCE_THRESHOLD` | `0.64` | 즉답 기준. 근거 점수(0~1) 최고점이 이 값 이상이면 그 근거로 답한다 (D-69, D-70). `settings.json`(0.6)과 비교는 평가 보고서에 있다 |
| `ASK_CLARIFY_THRESHOLD` | `0.44` | 되묻기 기준. 즉답하지 않을 때 근거 점수가 이 값 이상인 근거를 후보로 보여 주고, 없으면 답 없음 (D-69, D-70, D-71) |
| `ASK_JUDGE_WEIGHT` | `0.2` | 근거 점수에서 판정 점수 비중 w. 나머지 1 − w는 검색 코사인. 두 기준값과 함께 개발용 128건·범위 밖 두 세트로 고른 값이라 같이 바꾼다 (D-70) |
| `ASK_RULES_FILE` | `$NLP_KB_DIR/intent_definitions.yaml` (없으면 비움) | 의도 정의 파일(D-63, 기본으로 켬 D-67). 의도 순위(`intents`, 명세 F21)의 핵심 명사 순서와 대표 문장, Q&A·화면 근거에 붙는 정의·상황 문장에 쓴다 (D-69, D-71). 비우면 끈다 |
| `ANSWER_RERANKER` | `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1` | 근거 판정 모델. (질문, 근거 원문)을 읽어 점수는 시그모이드로 0~1. 비우면 검색 코사인을 판정 점수로 쓰므로 두 기준값도 코사인 기준으로 함께 바꾼다 (D-53, D-69) |
| `ANSWER_RERANKER_REVISION` | `1427fd652930e4ba29e8149678df786c240d8825` | 판정 모델 커밋 해시. 모델을 바꾸면 함께 바꾼다 |
| `ASK_CANDIDATES` | `3` | 되묻기 후보 근거 수, 의도 순위 수 (`settings.json`의 `ask_candidates`) |
| `ASK_CONTEXT` | `1` | 문맥 후속 질문. 0이면 끈다. 대화별 직전 질문 원문을 메모리에 두고, 지금 질문이 불확실하면 "직전 + 지금"으로 다시 찾아 되묻는다 (D-72) |
| `HF_HOME` | (Docker `/models`) | 모델 캐시 위치 |
| `HF_HUB_OFFLINE` | (Docker `1`) | 1이면 캐시에 없는 모델을 내려받지 않고 실패한다 |

모든 값은 부팅 때 한 번 읽고 재시작 전까지 바뀌지 않는다 (D-29). 지식(의도·예시·Q&A)만 `PUT /v1/kb`로 재시작 없이 바뀐다 (D-59).

## 관리자 메모: 지식 파일을 고쳤을 때

운영에서는 관리자 화면에서 고치면 Spring이 `PUT /v1/kb`로 보낸다. 시드 지식은 `intents.csv`, `intent_examples.csv`, `qa.csv`, 규칙 파일(`ASK_RULES_FILE`) 수정 → 서비스 재시작(`NLP_DATA_DIR/kb/`에 받은 판이 있으면 그쪽이 먼저다) → `python -m eval.run_eval` → 보고서의 오답률 확인.

## 평가 세트

| 층 | 파일 | 용도 |
|---|---|---|
| 개발용 | `eval/dev_answers.csv` (더미팩 예시 128문장) | 기준값을 고른다 (D-69). 엔진이 판정에 예시를 쓰지 않아 개발용 질문이 됐다. 답 내용 정답은 예시의 의도에서 기계적으로 만들었다 |
| 테스트 | 더미팩 `eval_questions.csv` 73문항 + `eval/eval_answers.csv` | 기준값을 고를 때 보지 않는다. 수정하지 않는다. 이전 구조에서 여러 번 봐서 독립 세트는 아니다 |
| 범위 밖 | `eval/oos_near.csv` 50건, `eval/oos_far.csv` 50건 (D-40) | 기준값 선택의 제약(즉답 0, far 되묻기 10건 이하, D-71) |
| 사용 안 함 | `eval/holdout.csv`, `eval/dev_answerable.csv`, `eval/final_test.csv`, `eval/sealed/`, `eval/overfit/` | 이전 구조의 조정·봉인 세트. 기록으로 남긴다 |

`python -m eval.run_eval`은 네 세트를 한 번에 재고 세트마다 `eval_<모델>_<세트>.csv`와 `report_<모델>_<세트>.md`를 쓴다. 보고서는 현재 설정과 settings.json 기준값(0.6)을 같은 표에 두고, 근거 검색 상위 k 포함률, 범위 밖 AUROC, 기준값별 표, 틀린 문항을 적는다. 선택 규칙(범위 밖 즉답 0, far 되묻기 10건 이하, 개발용 즉답 오답 0에서 개발용 최종 정답 최대)의 결과도 함께 적는다. `--reranker <모델> --tag <이름>`으로 판정 모델을 비교한다. 추출형 QA 판정(`--extractive`)은 D-69에서 기각해 코드를 지웠다.

운영 측이 평가 세트를 주면 `python -m eval.run_eval --questions <파일.csv>`로 테스트 73문항 대신 그 세트를 잰다. 열은 `question,intent`(명세 코드 7)나 `question,expected_intent`를 받고, `expected_qa`·`expected_doc`·`expected_page` 열이 있으면 답 내용으로 채점한다. 열이 없으면 `eval/eval_answers.csv`에서 같은 질문의 정답을 찾고, 거기에도 없는 질문은 의도 상위 3개 포함률에만 넣는다(보고서 머리에 "답 내용 정답 모름 N"). 결과는 `eval/results/experiments/`에 `<파일 이름>`을 붙여 쓴다. 73문항을 `question,intent`로 바꿔 넣으면 커밋한 테스트 보고서와 판정·정답 수가 같다(11-11 확인, 점수 넷째 자리 흔들림만 다름).

범위 밖 라벨 기준: 등록된 답변 안에 질문의 답이 없으면 주제가 같아도 `답 없음`이다.

- `oos_near.csv`: 16개 의도마다 주제는 같지만 Q&A와 PDF 4개 어디에도 답이 없는 질문 3건(출장·경비는 4건). `near_intent`는 주제가 겹치는 의도
- `oos_far.csv`: 16개 의도 어느 주제에도 속하지 않는 질문. `far_kind`가 `company`(회사 일이지만 지식에 없음) 30건, `general`(회사와 무관) 20건
- 두 세트 모두 원본·holdout·dev_answerable 질문과 의도 예시 문장과 겹치지 않는다

| 범위 밖 세트 (11-02, 답할 수 있나 판정 D-42 적용 전. 적용 후는 아래 절) | 설정값 t=0.60 | t=0.60, c=0.58, 규칙 |
|---|---|---|
| near 즉답 | 32/50 | 32/50 |
| near 되묻기 | 0/50 | 4/50 |
| near 거절 | 18/50 | 14/50 |
| far 즉답 | 5/50 | 5/50 |
| far 되묻기 | 0/50 | 1/50 |
| far 거절 | 45/50 | 44/50 |

### 헷갈리는 의도 쌍과 예시 보강 전후 (D-60, 11-06)

개발용 73문항에서 코사인 1위가 틀린 답 있는 질문은 4건이었다. 모두 아래 두 묶음이다.

| 질문 | 기대 의도 | 보강 전 1위 | 보강 후 1위 |
|---|---|---|---|
| 노트북 거치대 신청 방법 | supplies | wifi | supplies |
| 카드 쓴 거 언제까지 올려야 해요 | expense | annual_leave | annual_leave |
| 출장 다녀와서 영수증 처리 | expense | business_trip | expense |
| 내 돈으로 산 거 환급 | expense | education_support | expense |

`intent_examples.csv`에 예시 8개를 더했다(expense 5, supplies 3). 질문 문장을 그대로 넣지 않고, 헷갈린 원인 낱말(노트북, 출장 뒤 비용, 결제 내역 기한, 환급)을 그 의도 쪽 표현으로 썼다. 평가 질문과 같은 문장은 없다.

개발용 (기대 의도가 있는 64건, 답 있음 62건)

| 지표 | 보강 전 | 보강 후 |
|---|---|---|
| 의도 상위 1개 | 60/64 | 63/64 |
| 의도 상위 3개 | 62/64 | 64/64 |
| 답 있음 정답 | 56/62 | 58/62 |
| 즉답 정답 | 25/62 | 25/62 |
| 되묻기 후 정답 | 31/62 | 33/62 |
| 답 있음 거절 | 5/62 | 4/62 |
| 즉답 오답 | 0 | 0 |

봉인 세트 v3 (기대 의도가 있는 46건)

| 지표 | 보강 전 | 보강 후 |
|---|---|---|
| 의도 상위 1개 | 44/46 | 44/46 |
| 의도 상위 3개 | 45/46 | 45/46 |
| 답 있음 정답 | 39/46 | 39/46 |
| 즉답 정답 | 30/46 | 30/46 |
| 즉답 오답 | 0 | 0 |

범위 밖 (각 50건)

| 지표 | near 보강 전 | near 보강 후 | far 보강 전 | far 보강 후 |
|---|---|---|---|---|
| 즉답 | 0 | 0 | 0 | 0 |
| 되묻기 | 41 | 42 | 7 | 7 |
| 거절 | 9 | 8 | 43 | 43 |

- far는 처음에 되묻기 8·거절 42로 적었다. 평가 스크립트가 반올림한 점수(넷째 자리)로 다시 판정해 "명절 선물 언제 나와요"(supplies 0.6499…, c=0.65 미달, 서비스는 `no_answer`)를 되묻기로 셌다. 반올림 없이 다시 판정하도록 고쳐 보강 전후 모두 다시 쟀다(11-09).
- 개발용은 좋아졌지만 실패를 보고 쓴 예시라 낙관적이다. 봉인 세트는 그대로다. 봉인 세트의 헷갈린 쌍(due_rule↔business_trip, my_tasks↔due_rule)은 다른 쌍이라 이번 보강과 겹치지 않는다. 일반화 효과는 확인하지 못했다.
- "카드 쓴 거 언제까지 올려야 해요"는 보강 뒤에도 1위가 annual_leave(0.6821)다. 규칙(`카드` → expense, +0.05)을 더해도 expense가 0.6818이라 순서가 바뀌지 않는다. 되묻기 후보 2번째가 expense라 고르면 맞는 답을 받는다(되묻기 후 정답).
- near 1건("전기차 충전기 몇 대 있어요", 주차 주제)이 거절에서 되묻기로 바뀌었다. 새 예시 "노트북 충전기 하나 더 받고 싶어요" 때문에 supplies가 후보로 올라왔다. 즉답은 아니라 엉뚱한 답은 생기지 않는다.

### 구절 검색 방식 비교 (D-48, 11-06 지금 모델로 다시 잼)

문서 구절을 찾는 세 방식의 상위 k개 포함률(Recall@k)이다. 지금 모델(e5-small-ko-v2)로 쟀고, 권한은 전체 허용, 상위 5개, 의도·임계값과 무관하다. 정답 구절이 하나라 Recall@k는 상위 k개 안에 정답 구절이 든 질문 수다.

개발용 (더미팩 73문항 중 구절 정답이 있는 58건)

| 지표 | 키워드만 (BM25) | 임베딩만 (채택) | 하이브리드 (RRF) |
|---|---|---|---|
| Recall@1 | 42/58 | 55/58 | 51/58 |
| Recall@3 | 49/58 | 57/58 | 54/58 |
| Recall@5 | 50/58 | 57/58 | 56/58 |
| MRR@5 | 0.785 | 0.966 | 0.914 |

봉인 세트 v3 (구절 정답이 있는 44건)

| 지표 | 키워드만 (BM25) | 임베딩만 (채택) | 하이브리드 (RRF) |
|---|---|---|---|
| Recall@1 | 40/44 | 43/44 | 42/44 |
| Recall@3 | 42/44 | 44/44 | 43/44 |
| Recall@5 | 42/44 | 44/44 | 44/44 |
| MRR@5 | 0.932 | 0.989 | 0.972 |

- 두 세트 모두 임베딩만 쓰는 방식이 가장 높다. 그래서 키워드·하이브리드 코드는 지웠다(D-56). 임베딩만 열은 지금 `eval/results/` 보고서의 "문서 구절 검색" 표와 같다.
- 문서 4개, 구절 수십 개 규모라 일반화 근거로는 약하다. 문서가 늘면 다시 잰다.
- 다시 재는 법: 세 방식 코드가 남아 있는 마지막 커밋 `87a06c8`(e5-small 채택 뒤, D-56 제거 전)을 따로 꺼내 돌린다. 한 번 돌리면 세 방식을 모두 잰다.

```bash
git worktree add ../wt-search 87a06c8
cp nlp/eval/final_test.csv ../wt-search/nlp/eval/final_test.csv   # 그 커밋의 봉인 세트는 v2라 v3로 바꾼다
cd ../wt-search/nlp
python -m eval.run_eval --tag search                                   # 개발용
python -m eval.run_eval --questions eval/final_test.csv --tag search   # 봉인 세트
# 결과: eval/results/report_*_search.md 의 "문서 구절 검색" 표
```

### 모델 교체 (D-53, 11-04)

임베딩 `dragonkue/multilingual-e5-small-ko-v2`, 재순위 `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1`. 정답은 답 내용 기준(D-52)이고, 되묻기는 후보를 골라 맞는 답을 받으면 정답이다. 교체 전은 BGE-m3-ko + bge-reranker-v2-m3(dt=0.4, dr=0.7, a=0.5)다. 메모리·시간은 Windows x86 CPU에서 잰 값이다. 결과 파일은 `eval/results/report_dragonkue_multilingual-e5-small-ko-v2*.md`, 후보 비교는 커밋 `b7182df`의 `*_e5_norr`·`*_bge_mini` 등 태그 파일과 [decisions.md](docs/decisions.md) D-53이다.

| 지표 | 교체 전 | 교체 후 |
|---|---|---|
| 모델·문서 로딩 후 메모리 | 5.81GiB | **2.50GiB** |
| `engine.ask` p50 / p95 (개발용) | 1.0초 / 8.4초 | **0.21초 / 0.37초** |
| 개발용 답 있음 정답 (/62) | 52 | 50 |
| 그중 즉답 / 되묻기 후 | 26 / 26 | 18 / 32 |
| 개발용 즉답 오답 | 0 | 0 |
| near 즉답 (/50, 모두 오답) | 0 | 0 |
| near 되묻기 (/50) | 32 | 44 |
| far 즉답 (/50) | 0 | 0 |
| far 되묻기 (/50) | 6 | 26 |
| 봉인 세트 v2 정답 (/46, 참고) | 43 | 40 |
| 봉인 세트 v2 즉답 오답 | 0 | 1 |

- 이후 D-54(t=0.7, c=0.65)로 개발용 정답 46/62(즉답 16), near 되묻기 41, far 되묻기 8, 즉답 오답 0.
- 이어 구절 규칙(D-55)으로 개발용 정답 56/62(즉답 25), 즉답 오답 0, near·far는 그대로.
- 봉인 세트 v3(D-57, 한 번만 잼): 정답 39/46(즉답 30), 즉답 오답 0, 답 없음 6건 즉답 0, 전체 오답 0/55, 구절 Recall@1 0.977, p95 0.78초, 메모리 2.48GiB. 설정값(t=0.6 코사인만, 구절 하한 0.66)은 같은 39/46이지만 즉답 오답 6건, 전체 오답 10/55다(T-17). 실패는 R-36.
- 메모리 −3.3GiB, 응답 p95 8.4초 → 0.37초. 대가는 즉답이 줄고 되묻기가 는 것이다. 범위 밖 질문도 거절 대신 되묻기로 가는 비율이 크게 늘었다(R-33).
- 봉인 세트 v2는 실패 사례를 이미 본 세트라 참고값이다. 새 오답 1건은 "택배 보내려면 어디에 맡기나요"에 QA-04(받는 쪽 안내)를 즉답한 것이다.

### 답할 수 있나 판정 (D-42, 11-02)

73문항과 범위 밖 두 세트. t=0.6, c=0.58, 규칙 켬은 그대로 두고 a만 바꿨다.

| 지표 | off | a=0.001 | a=0.005 | a=0.01 | a=0.02 | a=0.05 (채택) |
|---|---|---|---|---|---|---|
| 73문항 즉답 정답 (/64) | 57 | 50 | 44 | 42 | 38 | 37 |
| 73문항 되묻기 (/64) | 4 | 11 | 17 | 19 | 23 | 24 |
| 73문항 즉답 오답 (/64) | 0 | 0 | 0 | 0 | 0 | 0 |
| near 즉답 (/50) | 32 | 22 | 15 | 13 | 8 | 4 |
| far 즉답 (/50) | 5 | 1 | 0 | 0 | 0 | 0 |

- 채택 a=0.05: 잘못 즉답(near+far) 37건 → 4건, 대신 답 있는 질문 20건이 즉답에서 되묻기로 바뀐다. 되묻기는 한 번 더 고르는 비용이지만 엉뚱한 답은 사용자가 틀린 안내를 믿게 하므로 줄이는 쪽을 택했다 (D-42).
- 되묻기 후보에는 모두 정답 의도가 있다. 사용자가 고르면 답을 받는다.
- 응답 시간 p95: 73문항 기준 254ms → 988~1439ms (CPU, 재순위 1쌍 추가, 측정마다 다름). 목표 2초 안이지만 여유가 작다.
- 재순위 점수가 0에 가까운 답 있는 질문은 대부분 구어 표현이다 (예: "포스트잇 주문하고 싶어요" ↔ 비품 신청 답변). 재순위 모델은 "답하는가"가 아니라 "관련 있는가"를 배운 모델이라 표현 차이에 약하다.

### DOC 의도 구절 기준 (R-13, 11-03)

t=0.6, c=0.58, dt=0.6, a=0.05, 규칙 켬. 결과 파일은 커밋 `b7182df`의 `eval/results/report_dragonkue_BGE-m3-ko*.md`.

| 지표 | R-13 전 | R-13 후 |
|---|---|---|
| 73문항 즉답 정답 (/64) | 37 | 31 |
| 73문항 되묻기 (/64) | 24 | 23 |
| 73문항 거절 (/64) | 3 | 10 |
| 73문항 즉답 오답 (/64) | 0 | 0 |
| near 즉답 (/50) | 4 | 4 |
| near 되묻기 (/50) | 32 | 28 |
| near 거절 (/50) | 14 | 18 |
| far 즉답 (/50) | 0 | 0 |

- 새로 거절된 답 있는 질문 7건은 privacy 3, due_rule 4다. 1위 의도와 문서는 맞지만 구절 코사인이 0.34~0.57이라 dt=0.6에 못 미친다 (R-29).
- 응답 시간 p95: 73문항 688ms (CPU, 이번 측정).

아래 요약 표의 `oos_near.csv`는 재구성 전 35건 기준이다.

## 평가 결과 요약 (2026-11-02, 커밋 `f6ea49e`의 `eval/results/report_20261102_*.md`)

개발용 네 세트 합계. 개인정보 질문 제외, CPU, 문서 구절 임계값 0.6. 기본값 재선정(D-32).

| 지표 (답 있음 96, 범위 밖 45) | 설정값 t=0.60 | 이전 t=0.66, c=0.55, m=0.03 | 채택 t=0.60, c=0.58, 규칙 |
|---|---|---|---|
| 답 있음 즉답 정답 | 84 | 70 | **84** |
| 답 있음 즉답 오답 | 3 | 0 | **0** |
| 답 있음 거절 | 9 | 1 | **6** |
| 답 있음 되묻기 | 0 | 25 | **6** |
| 범위 밖에 즉답 | 22 | 12 | **22** |
| 범위 밖에 되묻기 | 0 | 19 | **3** |
| 범위 밖 거절 | 23 | 14 | **20** |

| 세트별 채택 | 즉답 정답 | 즉답 오답 | 거절 | 되묻기 | 범위 밖 즉답 | 범위 밖 되묻기 | 범위 밖 거절 |
|---|---|---|---|---|---|---|---|
| 원본 `eval_questions.csv` | 57/64 | 0 | 3 | 4 | 0/6 | 0/6 | 6/6 |
| `holdout.csv` | 15/16 | 0 | 0 | 1 | 0/4 | 0/4 | 4/4 |
| `dev_answerable.csv` | 12/16 | 0 | 3 | 1 | 해당 없음 | 해당 없음 | 해당 없음 |
| `oos_near.csv` | 해당 없음 | 해당 없음 | 해당 없음 | 해당 없음 | 22/35 | 3/35 | 10/35 |

- 되묻기 6건 모두 후보 1순위가 정답이다.
- 대가: 범위 밖 즉답이 이전 설정보다 10건 많다(R-09).
- 도입 단계별 비교는 [decisions.md](docs/decisions.md) D-32, D-33에 있다.
- 한계: 규칙은 개발용 오답을 보고 썼고 값도 개발용에서 골랐다. 독립된 최종 테스트 세트는 없다 (D-38).

## 이전 평가 결과 (2026-10-31, 커밋 `f6ea49e`의 `eval/results/report_20261031_*.md`)

개발용 네 세트 합계. 개인정보 질문 제외, CPU, 문서 구절 임계값 0.6. 3단계 판정(D-26) 적용.

| 지표 (답 있음 96, 범위 밖 45) | 설정값 t=0.60 | 변경 전 t=0.60, m=0.03 | 변경 후 t=0.66, c=0.55, m=0.03 |
|---|---|---|---|
| 답 있음 즉답 정답 | 84 | 80 | **70** |
| 답 있음 즉답 오답 | 3 | 1 | **0** |
| 답 있음 거절 | 9 | 9 | **1** |
| 답 있음 되묻기 | 0 | 6 | **25** |
| 되묻기 후보에 정답 포함 | 0 | 6 | **25** |
| 범위 밖에 즉답 | 22 | 21 | **12** |
| 범위 밖에 되묻기 | 0 | 1 | **19** |
| 범위 밖 거절 | 23 | 23 | **14** |

| 세트별 변경 후 | 즉답 정답 | 즉답 오답 | 거절 | 되묻기 | 범위 밖 즉답 | 범위 밖 되묻기 | 범위 밖 거절 |
|---|---|---|---|---|---|---|---|
| 원본 `eval_questions.csv` | 47/64 | 0 | 1 | 16 | 0/6 | 1/6 | 5/6 |
| `holdout.csv` | 12/16 | 0 | 0 | 4 | 0/4 | 0/4 | 4/4 |
| `dev_answerable.csv` | 11/16 | 0 | 0 | 5 | 해당 없음 | 해당 없음 | 해당 없음 |
| `oos_near.csv` | 해당 없음 | 해당 없음 | 해당 없음 | 해당 없음 | 12/35 | 18/35 | 5/35 |

- 대가: 답 있는 질문의 26%(25/96)가 한 번 더 고른다. 범위 밖 질문 19건도 후보를 보므로 화면에 "해당 없음"이 필요하다.
- 한계: 0.66과 0.55는 개발용 세트에서 고른 값이라 수치가 낙관적이다. 사용자가 후보를 고르는지는 화면 연동 후 확인한다. 범위 밖 12건은 여전히 단정해 답한다(R-09).

## 이전 평가 결과 (2026-10-30, 커밋 `f6ea49e`의 `eval/results/report_20261030_*.md`)

개발용 네 세트 합계. 개인정보 질문 제외, CPU, 문서 구절 임계값 0.6. 보강은 예시 문장 49개 추가(D-24).

| 지표 (답 있음 96, 범위 밖 45) | 보강 전 t=0.60 (설정값) | 보강 전 t=0.55 | 보강 후 t=0.60 |
|---|---|---|---|
| 답 있음 정답 | 73 | 82 | **84** |
| 답 있음 오답 | 5 | 8 | **3** |
| 답 있음 거절 | 18 | 6 | **9** |
| 범위 밖에 답함 | 22 | 29 | **22** |

| 세트별 보강 후 t=0.60 | 답 있음 정답 | 답 있음 오답 | 답 있음 거절 | 범위 밖에 답함 |
|---|---|---|---|---|
| 원본 `eval_questions.csv` | 57/64 | 2 | 5 | 0/6 |
| `holdout.csv` | 15/16 | 0 | 1 | 0/4 |
| `dev_answerable.csv` | 12/16 | 1 | 3 | 해당 없음 |
| `oos_near.csv` | 해당 없음 | 해당 없음 | 해당 없음 | 22/35 |

점수 차이 규칙(D-25). 위 표는 규칙 적용 전이다. 되묻기 6건은 모두 후보 3개 안에 정답이 있다.

| 지표 (답 있음 96, 범위 밖 45) | t=0.60 | t=0.60 + 점수 차이 0.03 |
|---|---|---|
| 답 있음 정답 | 84 | 80 |
| 답 있음 오답 | 3 | **1** |
| 답 있음 거절 | 9 | 9 |
| 답 있음 되묻기 | 0 | 6 |
| 범위 밖에 답함 | 22 | 21 |

- 의도 분류 top-1: 원본 95.3%, holdout 100%, `dev_answerable` 81.2% (임계값 적용 전)
- 응답 시간 p95 약 260~800ms (질문 1건, 임베딩 포함. 측정할 때마다 PC 부하에 따라 차이 큼)
- 예시를 추가하면서 범위 밖 최고 점수가 0.549에서 0.574로 올라 t=0.55에서는 범위 밖 답변이 생긴다. 그래서 설정값 0.6으로 되돌렸다. 여유는 0.026이다.
- 한계: 예시는 개발용 실패 사례를 본 뒤 작성해 수치가 낙관적이다. 독립된 최종 테스트 세트는 없다 (D-38). 같은 주제의 범위 밖 질문은 임계값으로 막지 못한다(R-09). 구절 정답이 없어 Recall@5·MRR은 재지 않았다. KURE-v1, bge-m3 비교는 아직 안 했다.

## 연동 (다른 역할 확인 필요)

**백엔드 (Spring)**
- 로그인 사용자의 허용 문서 ID를 계산해 `allowed_doc_ids`로 보낸다 (문자열).
- 문서 업로드·수정 시 `POST /v1/index`, 삭제 시 `DELETE /v1/index/{doc_id}`를 호출한다. PDF 파일을 그대로 넘기면 된다.
- 질문 기록에는 상태와 관계없이 원문 대신 `masked_query`를 저장한다. `pii_warning`이면 경고를 보여 준다 (D-34, D-45). 규칙에 걸리지 않는 이름 등은 가려지지 않는다 (D-23, R-10).
- `clarify`면 `candidates`와 "해당 없음"을 보여 준다. 후보를 고르면 그 근거를 답으로 보여 주고 같은 질문에 `candidate_selected: true`를 넣어 다시 호출한다. "해당 없음"이면 같은 질문에 `none_selected: true`를 넣어 다시 호출하고 응답의 `guide.text`를 그대로 보여 준다. 연속 답 없음 횟수는 NLP가 `conversation_id`별로 세어 처음엔 다시 말해 달라, 두 번째부터 담당자 안내를 준다 (D-66). 후보는 하나만 고르는 토글 목록으로 보여 주고 "해당 없음"은 항상 넣는다 ([contracts/api/nlp-ask.md](../contracts/api/nlp-ask.md) 5절). `clarify`는 73문항 기준 답 있는 질문 64건 중 23건, 범위 밖 near 50건 중 28건이다 (11-03, D-42, R-27). 이 화면이 없으면 답 있는 23건은 답을 받지 못하고, "해당 없음"이 없으면 near 28건은 맞지 않는 답을 고르게 된다.
- 로그인 사용자가 볼 수 있는 QA 키를 `qa.csv`의 `business` 열 기준으로 계산해 `allowed_qa_keys`로 보낸다. 보내지 않으면 QA 답변은 나가지 않는다.

**클라우드 (compose)** — compose 파일은 클라우드가 `infra/compose/` 아래 NLP 구성으로 만든다(11-06 합의). NLP 이미지가 지키는 약속은 다음과 같다.

| 항목 | 값 |
|---|---|
| 포트 | 컨테이너 8000. 밖으로 열지 않고 Spring만 compose 네트워크로 호출한다. 개발 때만 `127.0.0.1:8000` |
| 필수 환경변수 | `NLP_SERVICE_TOKEN` (Spring과 같은 값) |
| `/models` | 모델 캐시(`HF_HOME`). 미리 받아 둔다. 실행 중에는 내려받지 않는다(`HF_HUB_OFFLINE=1`). 약 0.94GB. 모델명·revision이 고정이라 다시 받을 수 있어 백업 제외 가능 |
| `/data` | 색인한 문서 텍스트(`docs/`)와 Spring이 보낸 지식 판(`kb/`). 수 MB |
| `/kb` | 시드 지식(더미팩 `07_물어보기`, 읽기 전용). `PUT /v1/kb`를 한 번이라도 받으면 `/data/kb/`가 먼저다 |
| healthcheck | 이미지에 들어 있다. `GET /health` 200이면 정상. uvicorn은 모델을 다 읽은 뒤에야 포트를 열어 그 전에는 연결이 거절된다. 로딩 27.5초(Windows x86), `start_period` 120초 |
| 메모리 | 로딩 후 약 2.5GiB (Windows x86). M1 장비가 없어 운영 장비 값은 측정 불가 (R-34, 한계) |

모델 미리 받기 (한 번만, `<모델 폴더>`는 `/models`에 붙일 호스트 폴더):

```bash
docker build -t ax-nlp ./nlp
docker run --rm -e HF_HUB_OFFLINE=0 -v <모델 폴더>:/models ax-nlp \
  python -c "import app.main as m; m.load_embedder(m.EMBEDDING_MODEL, m.EMBEDDING_REVISION); m.load_reranker(m.ANSWER_RERANKER, m.ANSWER_RERANKER_REVISION)"
```

설계 초안과 달라진 점: pgvector를 쓰지 않아 DB 이미지 교체가 필요 없다. 지금 코드는 DB에 연결하지 않지만 `nlp` 스키마 저장으로 전환할 예정이라 전용 계정은 필요하다 (D-36). 분류 클래스는 초안의 3종 대신 더미팩 의도 16개를 따른다. `my_tasks`는 화면 경로(`/my-tasks`)를 돌려주므로 Spring이 따로 조회하지 않아도 된다.

## 남은 이슈

모든 남은 문제는 [docs/troubleshooting.md](docs/troubleshooting.md) 2장의 R 번호(R-01~R-28)로 관리한다. 구분별 요약은 [docs/plan.md](docs/plan.md) 15장이다.

## 라이선스 (패키지 메타데이터 기준)

| 패키지 | 라이선스 |
|---|---|
| dragonkue/multilingual-e5-small-ko-v2 | Apache-2.0 (Hugging Face API, 기반 intfloat/multilingual-e5-small MIT) |
| cross-encoder/mmarco-mMiniLMv2-L12-H384-v1 | Apache-2.0 (Hugging Face API) |
| psutil (개발용) | BSD-3-Clause |
| sentence-transformers | Apache-2.0 |
| kiwipiepy | Apache-2.0 |
| PyYAML | MIT |
| scikit-learn (개발용, 평가 AUROC) | BSD-3-Clause |
| pypdf | BSD-3-Clause |
| fastapi | MIT |
| uvicorn | BSD-3-Clause |
| python-multipart | Apache-2.0 |
| torch | BSD-3-Clause 외 (메타데이터에 Apache-2.0, MIT 등 복수 표기) |
