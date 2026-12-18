# 물어보기 NLP 서비스

사내 질문에 맞는 근거(등록된 안내·문서 구절·화면 경로)를 찾아 **그대로** 돌려주는 내부 FastAPI 서비스다.

답 문장을 새로 만들지 않는다. 확신이 높으면 바로 답하고, 애매하면 후보를 보여 되묻고, 맞는 근거가 없으면 없다고 말한다. 멋피스 백엔드(Spring)만 호출하고 밖으로 열지 않는다. 포털 전체 소개는 [저장소 README](../README.md)에 있다.

| 항목 | 내용 |
|---|---|
| 상태 | 질문 응답·구절 검색·문서 색인·지식 교체·평가 API 완료. Spring이 질문·본문 검색·색인·지식 송신·평가를 호출한다. 실제 모델로 compose 전체를 띄운 시험은 아직이다 ([연동](#연동)) |
| 정확도 | 처음 보는 봉인 세트 v4에서 답 있는 질문 90건 중 89건 최종 정답(98.9%), 그중 틀린 근거를 바로 준 경우 0건 ([평가](#평가)) |
| 약점 | 주제는 같고 답이 없는 질문(near)을 일부 바로 답한다. 봉인 v4 3/25, v5 6/35 ([한계](#한계와-쓰면-안-되는-곳)) |
| 실행 환경 | CPU만, 유료 외부 AI 없음. 내려받은 모델 2개(약 0.94GB), 로딩 후 메모리 약 2.5GiB |
| 번호 읽는 법 | D-숫자는 결정([docs/decisions.md](docs/decisions.md)), R-숫자는 이슈([docs/troubleshooting.md](docs/troubleshooting.md)) |

## 역할별 읽을 곳

| 읽는 사람 | 먼저 볼 곳 |
|---|---|
| 처음 보는 사람 | [무엇을 하나](#무엇을-하나) → [동작 방식](#동작-방식) → [docs/architecture.md](docs/architecture.md) |
| 백엔드 (Spring) | [API](#api), [연동](#연동), 계약서 [nlp-ask](../contracts/api/nlp-ask.md)·[nlp-search](../contracts/api/nlp-search.md)·[nlp-kb](../contracts/api/nlp-kb.md) |
| 클라우드 | [연동](#연동)의 컨테이너 약속, [설정](#설정), [infra/compose/nlp.yaml](../infra/compose/nlp.yaml) |
| 관리자·PM | [docs/admin-manual.md](docs/admin-manual.md) (지식 고치기, 문서 올리기, 답 없음 처리, 평가 다시 재기) |
| 평가·리뷰 | [평가](#평가), [한계](#한계와-쓰면-안-되는-곳), [docs/evaluation.md](docs/evaluation.md), [docs/files.md](docs/files.md) (파일별 설명) |
| NLP 유지보수 | [빠른 시작](#빠른-시작), [설정](#설정), [docs/decisions.md](docs/decisions.md), [docs/accuracy-log.md](docs/accuracy-log.md) |

## 목차

- [무엇을 하나](#무엇을-하나)
- [동작 방식](#동작-방식)
- [빠른 시작](#빠른-시작)
- [API](#api)
- [설정](#설정)
- [평가](#평가)
- [한계와 쓰면 안 되는 곳](#한계와-쓰면-안-되는-곳)
- [연동](#연동)
- [문서](#문서)

## 무엇을 하나

| 응답 상태 | 언제 | 사용자에게 보이는 것 |
|---|---|---|
| 즉답 `answered` | 근거 점수 최고점이 즉답 기준 이상 | 근거 하나와 출처(문서명·쪽 또는 화면 경로) |
| 되묻기 `clarify` | 되묻기 기준 이상인 근거가 있음 | 후보 최대 3개와 "해당 없음" |
| 답 없음 `no_answer` | 기준을 넘는 근거가 없음 | 처음이면 "다시 말씀해 주세요", 같은 대화에서 두 번째부터 담당자 문의 안내 |
| 개인정보 경고 `pii_warning` | 질문에 주민등록번호·전화·계좌·이메일·여권번호·주소가 있음 | 경고와 가린 질문. 검색하지 않는다 |

근거는 세 종류다. 등록된 안내(Q&A), PDF 문서 구절, 화면 경로.

관리자는 포털의 **물어보기 관리** 화면에서 의도·Q&A를 고치고, 답 없음 질문을 처리하고, 통계와 평가를 본다. 저장하면 백엔드가 이 서비스로 지식을 보낸다([관리자 안내](docs/admin-manual.md)).

![물어보기 관리 화면의 의도 탭](../docs/images/admin-intents.png)

<sub>시드 데이터로 NLP 없이 찍어 위쪽 반영 상태가 `반영 대기`로 보인다.</sub>

| 하는 것 | 하지 않는 것 |
|---|---|
| 개인정보 감지와 가리기 | 답 문장 생성·요약. 근거 원문만 보여 준다 (D-07) |
| 근거 검색과 판정 → 즉답·되묻기·답 없음 | 권한 계산. Spring이 보낸 허용 목록만 쓴다 (D-04) |
| 사용자가 볼 수 없는 문서·Q&A는 순위 전에 뺌 | 대화 전체 문맥. 직전 질문 하나만 쓴다 (D-72) |
| 문서 구절 검색 (문서 화면 본문 검색용) | DB 저장. 메모리와 JSON 파일만 쓰고 pgvector는 쓰지 않는다 (D-36) |
| 의도 순위 상위 3개 (명세 F21. 판정에는 안 씀) | 키워드·하이브리드 검색. 평가에서 임베딩만 쓰는 쪽이 가장 높았다 (D-56) |
| PDF 색인·삭제, 지식 전체 교체, 관리자 평가 | 실행 중 모델 내려받기 |

## 동작 방식

```mermaid
flowchart LR
  Q["질문 + 허용 목록<br/>(Spring이 보냄)"] --> P{"개인정보?"}
  P -- 있음 --> W["pii_warning<br/>+ 가린 질문"]
  P -- 없음 --> S["검색<br/>허용된 근거 중 임베딩 코사인 상위 5개<br/>(근거 원문·예상 질문 중 가까운 값)"]
  S --> J["판정<br/>근거 점수 = 0.2 × 판정 모델 + 0.8 × 코사인"]
  J -- "최고점 0.76 이상" --> A["answered<br/>근거 하나"]
  J -- "0.52 이상인 근거가 있음" --> C["clarify<br/>후보 최대 3개"]
  J -- "없음" --> N["no_answer<br/>+ 안내 문구"]
```

1. **개인정보:** 숫자 10자리 이상(주민등록번호·전화·계좌), 이메일, 여권번호, 주소를 `[개인정보]`로 가린다(D-34). 이름은 막지 않는다. 질문 원문은 로그에 남기지 않는다.
2. **검색:** 허용된 근거만 질문과 비교한다. 권한 필터는 순위를 매기기 전에 건다.
   - Q&A: `allowed_qa_keys` 안의 Q&A. 질문문 + 답변 + 그 의도의 정의·상황 문장을 한 덩어리로 본다 (D-71)
   - 문서 구절: `allowed_doc_ids` 안의 문서를 400자 이하로 나눈 조각
   - 화면: 화면으로 답하는 의도. 이름 + 의도 정의·상황 문장
   - 근거마다 직원이 물을 법한 예상 질문(`expected_questions.csv`, 근거당 15개)도 비교해, 근거 원문과 예상 질문 중 더 가까운 값을 그 근거의 코사인으로 쓴다. "마우스 교체"처럼 근거에 없는 표현을 "비품" 근거로 잇는다 (D-74)
3. **판정:** 판정 모델(cross-encoder)이 (질문, 근거) 5쌍에 0~1 점수를 매기고, 검색 코사인과 섞어 근거 점수를 만든다(D-70). 판정 모델이 정답 근거에 0점 가까이 줄 때 코사인이 받친다.
4. **되묻기 후:** 후보는 근거 그 자체라, 고르면 Spring이 그 근거를 그대로 보여 준다. 지금 질문이 애매하면 직전 질문과 합쳐 다시 찾는다(`context_used: true`, D-72).

후보 이름 `label`은 Q&A면 등록된 질문문, 화면이면 의도 이름, 문서 구절이면 "문서 제목 > 가장 가까운 절 제목"이다. 자세한 구조는 [docs/architecture.md](docs/architecture.md) 2장에 있다.

| 구성 | 모델 | 고정 revision |
|---|---|---|
| 검색 (임베딩) | [`dragonkue/multilingual-e5-small-ko-v2`](https://huggingface.co/dragonkue/multilingual-e5-small-ko-v2) | `fcfc26b` |
| 판정 (cross-encoder) | [`cross-encoder/mmarco-mMiniLMv2-L12-H384-v1`](https://huggingface.co/cross-encoder/mmarco-mMiniLMv2-L12-H384-v1) | `1427fd6` |

## 빠른 시작

Python 3.12(Docker 이미지와 같은 버전)와 CPU만 있으면 된다. 첫 실행 때 모델 두 개(합쳐 약 0.94GB)를 `HF_HOME`에 내려받는다.

**1. 설치**

```bash
cd nlp
python -m venv .venv
source .venv/bin/activate          # Windows Git Bash: source .venv/Scripts/activate, PowerShell: .venv\Scripts\Activate.ps1
pip install torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu
pip install -r requirements-dev.txt
```

**2. 실행.** 개발용으로 더미팩 PDF 4개를 문서 제목을 `doc_id`로 삼아 자동 색인한다. 모델 로딩과 색인이 끝나야 포트가 열린다(11-12 개발 PC에서 약 2분).

```bash
NLP_SERVICE_TOKEN=dev NLP_SEED_DOCS_DIR=../seed/dummy-pack/08_문서 \
  python -m uvicorn app.main:create_app --factory --port 8000
```

**3. 확인.** 질문을 하나 보낸다.

```bash
curl -s -X POST http://127.0.0.1:8000/v1/ask \
  -H "X-Service-Token: dev" -H "Content-Type: application/json" \
  -d '{"query": "연차 어떻게 신청해요", "allowed_qa_keys": ["QA-01", "QA-02"],
       "allowed_doc_ids": ["사내 생활 안내서 (예시)"], "conversation_id": "demo-1"}'
```

```jsonc
// 11-12 실제 응답 (긴 값은 줄임)
{
  "status": "answered",
  "intent": "annual_leave",
  "confidence": 0.8034,
  "answer": {
    "type": "QA", "label": "연차는 어떻게 신청하나요?",
    "text": "사용일 3영업일 전까지 근태 시스템(시스템 D)에서 신청하고 리더가 승인합니다. ...",
    "doc_title": "사내 생활 안내서 (예시)", "page": 1, "quote": "...", "doc_id": "사내 생활 안내서 (예시)",
    "path": null, "qa_key": "QA-01", "intent": "annual_leave", "score": 0.8034
  },
  "candidates": [],
  "intents": [{ "intent": "annual_leave", "name": "연차 신청", "confidence": 1.0 }],
  "masked_query": "연차 어떻게 신청해요",
  "context_used": false,
  "guide": { "kind": "more", "text": "자세한 내용은 담당자에게 문의해 주세요." }
}
```

같은 조건에서 "회사 근처 맛집 추천해 주세요"는 `no_answer`와 `guide.kind: "rephrase"`("찾으시는 답을 찾지 못했어요. 다시 말씀해 주세요.")를 돌려준다.

**4. 테스트와 평가**

```bash
python -m pytest -q tests     # 모델 없이 동작 검사 (CI가 PR마다 실행)
python -m eval.run_eval       # 실제 모델로 네 세트 평가 → eval/results/
```

테스트와 평가는 기본으로 `seed/dummy-pack`을 읽는다. 다른 더미팩은 `DUMMY_PACK_DIR=<경로>`로 지정한다.

## API

모든 `/v1/*` 요청에 `X-Service-Token` 헤더가 필요하다(없거나 틀리면 401). 요청·응답 형식 전체는 계약서에 있다.

| API | 하는 일 | 계약서 |
|---|---|---|
| `POST /v1/ask` | 질문에 답한다. 위 [빠른 시작](#빠른-시작) 예시 | [nlp-ask](../contracts/api/nlp-ask.md) |
| `POST /v1/search` (JSON: `query`, `allowed_doc_ids`, `limit`, `offset`) | 문서 구절 검색. 허용 문서의 구절을 임베딩 코사인 순으로 준다(`limit` 기본 10·최대 50). 기준값으로 자르지 않는다. 색인에 없는 허용 문서는 `not_indexed_doc_ids`로 알린다 | [nlp-search](../contracts/api/nlp-search.md) |
| `POST /v1/index` (multipart: `doc_id`, `title`, `file`=PDF) | 문서 등록·교체. 텍스트를 `NLP_DATA_DIR`에 저장해 재시작해도 남는다. `doc_id`가 비어 있거나 128자를 넘으면 400 `VALIDATION_ERROR`, 파일이 `NLP_MAX_PDF_BYTES`(기본 10MB)를 넘으면 413 `PAYLOAD_TOO_LARGE`, PDF가 아니면 422 `INVALID_FILE`, 글자가 없으면(스캔 PDF 등) 422 `NO_TEXT`. 실패 시 기존 색인은 그대로 둔다 | [nlp-ask](../contracts/api/nlp-ask.md) |
| `DELETE /v1/index/{doc_id}` | 문서 삭제. 없으면 404 | [nlp-ask](../contracts/api/nlp-ask.md) |
| `PUT /v1/kb` (JSON: `revision`, `intents`, `examples`, `qa`) | 의도·예시·Q&A 전체 교체. 새 엔진을 다 만든 뒤 바꿔 끼운다. 받은 판은 `NLP_DATA_DIR/kb/`에 저장한다. 같은 판은 다시 만들지 않고, 오래된 판은 409 `STALE_REVISION` (D-59). 교체 시 오프라인 예상 질문(`expected_questions.csv`) 중 삭제되거나 존재하지 않는 Q&A·화면 키 항목은 자동으로 걸러내고 현재 일치하는 키에만 적용하며, 새로 추가된 Q&A는 즉시 실시간 질문·답변 벡터로 검색된다 | [nlp-kb](../contracts/api/nlp-kb.md) |
| `POST /v1/eval` (JSON: `csv`) | 관리자 평가 화면용. `question,intent` CSV(200건까지)를 현재 지식 전체로 묻고 문항별 상위 3개 의도·판정·최고점(원점수)과 상위 3개 포함 수를 준다. `intent`가 비었거나 `답 없음`·`개인정보 경고`인 문항은 포함률에서 뺀다. 기준값·문맥 기억은 바꾸지 않는다. 한 번에 하나만 재고, 진행 중이면 503 `EVAL_BUSY` | [nlp-management](../contracts/api/nlp-management.md) |
| `GET /health` | 상태 확인(토큰 불필요). `config_fingerprint`는 지식·모델·설정의 지문이라 평가 보고서의 지문과 같으면 같은 조건이다. `kb_revision`은 반영된 지식 판(시드 지식이면 `null`) | |

`POST /v1/ask` 요청 필드

| 필드 | 뜻 |
|---|---|
| `query` | 질문, 1~500자 |
| `allowed_doc_ids`, `allowed_qa_keys` | 이 사용자가 볼 수 있는 문서 ID·Q&A 키(문자열). 빠지거나 비면 그 종류는 답하지 않는다. "전체 허용"으로 해석하지 않는다. 화면 근거는 목록과 무관하다 |
| `conversation_id` | 채팅창 하나를 가리키는 값. 연속 답 없음 횟수와 직전 질문을 이 값으로 기억한다 |
| `candidate_selected` / `none_selected` | 되묻기 후보를 골랐다 / "해당 없음"을 골랐다. 같은 `query`로 다시 보낸다 |

오류는 Spring 형식을 따른다(D-46): `{"code": "VALIDATION_ERROR", "message": "...", "fieldErrors": [{"field": "query", "message": "..."}]}`. 코드는 400 `VALIDATION_ERROR`, 401 `NLP_UNAUTHORIZED`, 404 `NOT_FOUND`, 413 `PAYLOAD_TOO_LARGE`, 500 `INTERNAL_ERROR`다.

Q&A 근거의 `doc_id`·`quote`는 `qa.csv`의 `source_doc`(문서 제목)과 색인할 때 넣은 `title`이 같아야 채워진다(D-66).

API 문서 화면(`/docs`, `/redoc`, `/openapi.json`)은 꺼 두었다. 명세가 "문서 화면은 관리자만 열람"이라서다. OpenAPI 파일은 `nlp/`에서 아래처럼 뽑는다. 모델은 불러오지 않는다.

```bash
NLP_SERVICE_TOKEN=x python -c "import json; from app.main import create_app; print(json.dumps(create_app().openapi(), ensure_ascii=False, indent=2))" > openapi.json
```

## 설정

모든 값은 시작할 때 한 번 읽는다(D-29). 지식(의도·예시·Q&A)만 `PUT /v1/kb`로 재시작 없이 바뀐다.

**꼭 넣을 값과 경로**

| 이름 | 기본값 | 설명 |
|---|---|---|
| `NLP_SERVICE_TOKEN` | (필수) | Spring과 같은 값. 비어 있으면 시작하지 않는다 |
| `NLP_KB_DIR` | `../seed/dummy-pack/07_물어보기` | `intents.csv`, `intent_examples.csv`, `qa.csv`, `intent_definitions.yaml`, `expected_questions.csv` 위치 |
| `NLP_DATA_DIR` | `./data` | 색인한 문서 텍스트와 Spring이 보낸 지식 판 저장 위치 |
| `NLP_SEED_DOCS_DIR` | (비움) | 개발용 자동 색인 폴더. 운영에서는 비워 둔다 |
| `NLP_MAX_PDF_BYTES` | `10485760` (10MB) | `POST /v1/index` 업로드 PDF 최대 바이트 크기. 초과 시 413 `PAYLOAD_TOO_LARGE` |
| `HF_HOME` | (Docker `/models`) | 모델 캐시 위치 |
| `HF_HUB_OFFLINE` | (Docker `1`) | 1이면 캐시에 없는 모델을 내려받지 않고 실패한다 |

**판정 기준과 동작.** 앞의 세 값(즉답 기준, 되묻기 기준, 판정 비중)은 개발용 128건과 범위 밖 두 세트로 함께 고른 값이라 **같이 바꾼다** (D-70, D-71)

| 이름 | 기본값 | 설명 |
|---|---|---|
| `ASK_CONFIDENCE_THRESHOLD` | `0.76` (예상 질문 끔이면 `0.64`) | 즉답 기준(D-74). 근거 점수 최고점이 이 값 이상이면 답한다. 명세 `settings.json`의 0.6과 비교는 [평가](#평가)에 있다 |
| `ASK_CLARIFY_THRESHOLD` | `0.52` (예상 질문 끔이면 `0.44`) | 되묻기 기준(D-74). 이 값 이상인 근거를 후보로 보여 주고, 없으면 답 없음 |
| `ASK_JUDGE_WEIGHT` | `0.2` | 근거 점수에서 판정 모델 비중. 나머지는 검색 코사인 |
| `ASK_CANDIDATES` | `3` | 되묻기 후보 수, 의도 순위 수 (`settings.json`의 `ask_candidates`) |
| `ASK_CONTEXT` | `1` | 이어지는 질문. 0이면 끈다 (D-72) |
| `ASK_RULES_FILE` | `$NLP_KB_DIR/intent_definitions.yaml` | 의도 정의 파일(D-63, D-67). 의도 순위와 근거에 붙는 정의·상황 문장에 쓴다. 비우면 끈다 |
| `ASK_EXPANSIONS_FILE` | `$NLP_KB_DIR/expected_questions.csv` | 근거별 오프라인 예상 질문(doc2query, D-74). 현재 지식에 일치하는 Q&A·화면 키에만 적용되며(삭제된 키는 `PUT /v1/kb` 교체 시 자동 제외), 새로 추가된 Q&A는 즉시 실시간 질문·답변 벡터를 사용한다. 비우면 끈다. 기준값을 따로 주지 않으면 끌 때 즉답·되묻기 기준도 0.64·0.44로 돌아간다 |

**모델.** 바꾸면 revision·앞말·기준값도 함께 바꾼다 (D-35, D-53)

| 이름 | 기본값 | 설명 |
|---|---|---|
| `EMBEDDING_MODEL` | `dragonkue/multilingual-e5-small-ko-v2` | 검색 모델 |
| `EMBEDDING_REVISION` | `fcfc26bf355882620c48df58be112275bd756f50` | 검색 모델 커밋 해시 |
| `EMBEDDING_PREFIX` | `query: ` | 입력 앞말. e5 계열이 요구한다. BGE 계열은 빈 값 |
| `ANSWER_RERANKER` | `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1` | 판정 모델. 비우면 검색 코사인을 판정 점수로 쓰므로 기준값도 코사인 기준으로 다시 고른다 |
| `ANSWER_RERANKER_REVISION` | `1427fd652930e4ba29e8149678df786c240d8825` | 판정 모델 커밋 해시 |

## 평가

**요약 (D-74 설정, 11-13 측정):**

- 명세 합격 기준인 의도 상위 3개 포함률은 **1.000(64/64)**, 기준 0.8 이상이다.
- 처음 보는 봉인 세트 v4에서 답 있는 질문 **90건 중 89건 최종 정답(98.9%)**, 틀린 근거를 바로 준 경우 0건이다.
- 주제는 같고 답이 없는 near 질문은 봉인 v4 25건 중 3건, 봉인 v5 35건 중 6건에 바로 답했다(R-39).
- 명세 `settings.json`의 확신 기준 0.6을 그대로 즉답 기준에 쓰면 near 50건 중 24건에 바로 답해 쓸 수 없다.

결과 파일은 `eval/results/report_dragonkue_multilingual-e5-small-ko-v2_<세트>.md`, 설정 지문은 `27d8b2b6c549`다. 실패 건별 원인, 봉인 v5 표, 검색 방식 비교는 [docs/evaluation.md](docs/evaluation.md), 고도화 경위(시도·기각·참고 문헌)는 [docs/accuracy-log.md](docs/accuracy-log.md)에 있다.

### 채점 기준

정답 기준은 답 내용이다. 즉답은 내보낸 근거가 기대 Q&A나 기대 문서·쪽이어야 맞고, 되묻기는 후보에 정답 근거가 있으면 맞는다(사용자가 고를 수 있으므로). **최종 정답 = 즉답 정답 + 되묻기 후 정답**이다. 기준값은 "범위 밖 즉답 0, far 되묻기 10건 이하, 개발용 즉답 오답 0"을 지키는 조합 중 개발용 최종 정답이 가장 높은 것으로 골랐다(D-71).

### 평가 세트

| 층 | 파일 | 용도 |
|---|---|---|
| 개발용 | `eval/dev_answers.csv` (더미팩 예시 128문장) | 기준값을 고른다 (D-69) |
| 봉인 v4 | `eval/sealed/test_v4.csv` 143건 (답 있음 90, near 25, far 20, 개인정보 8) | 독립 작성, 조정에 쓰지 않음. 11-13에 한 번 쟀다 (D-73) |
| 봉인 v5 | `eval/sealed/test_v5.csv` 75건 (답 있음 30, near 35, far 10) | 11-18 D-75 검토에 썼다. 이제 본 세트다 |
| 테스트 | 더미팩 `eval_questions.csv` 73문항 + `eval/eval_answers.csv` | 기준값을 고를 때 보지 않고, 고치지 않는다. 이전 구조에서 여러 번 봤다(R-40) |
| 범위 밖 near | `eval/oos_near.csv` 50건 | 16개 의도와 주제는 같지만 Q&A·PDF 어디에도 답이 없는 질문 (D-40) |
| 범위 밖 far | `eval/oos_far.csv` 50건 | 어느 의도 주제에도 속하지 않는 질문. 회사 일 30, 회사와 무관 20 |
| 쓰지 않음 | `eval/holdout.csv`, `eval/dev_answerable.csv`, `eval/final_test.csv`, `eval/sealed/oos_*`, `eval/overfit/` | 이전 구조의 세트. 기록으로 남긴다 |

### 결과

봉인 v4, 답 있음 (90건). D-74 전은 예상 질문 끔·a=0.64·c=0.44다

| 지표 | D-74 전 | 현재 a=0.76, c=0.52 |
|---|---|---|
| **최종 정답** (즉답 정답 + 되묻기 후 정답) | 85/90 (94.4%) | **89/90 (98.9%)** |
| 즉답 정답 | 57 | 59 |
| 되묻기 후 정답 | 28 | 30 |
| 즉답 오답 | 1 | 0 |
| 되묻기 실패 (후보에 정답 없음) | 1 | 1 |
| 거절 | 3 | 0 |

봉인 v4, 범위 밖과 개인정보

| 지표 | D-74 전 | 현재 |
|---|---|---|
| near 25: 즉답(오답) / 되묻기 / 거절 | 3 / 20 / 2 | 3 / 21 / 1 |
| far 20: 즉답(오답) / 되묻기 / 거절 | 0 / 2 / 18 | 0 / 3 / 17 |
| 개인정보 8: 경고 | 8 | 8 |

테스트 73문항. 설정값 열은 `settings.json`의 확신 기준 0.6을 즉답 기준에 넣은 것이다

| 지표 | 설정값 a=0.6, c=0.52 | D-74 전 a=0.64, c=0.44 | 현재 a=0.76, c=0.52 |
|---|---|---|---|
| **최종 정답** (답 있음 62) | 59/62 | 56/62 | **60/62** |
| 즉답 정답 | 50 | 16 | 19 |
| 되묻기 후 정답 | 9 | 40 | 41 |
| 즉답 오답 | 1 | 0 | 0 |
| 되묻기 실패 | 0 | 1 | 0 |
| 거절 | 2 | 5 | 2 |
| 답 없음 8: 즉답(오답) / 되묻기 / 거절 | 2 / 3 / 3 | 0 / 3 / 5 | 1 / 4 / 3 |
| 개인정보 경고 | 3/3 | 3/3 | 3/3 |

범위 밖 (각 50건, 조정에 쓴 세트)

| 지표 | near 설정값 | near 현재 | far 설정값 | far 현재 |
|---|---|---|---|---|
| 거절 | 7 | 7 | 42 | 42 |
| 되묻기 | 19 | 43 | 8 | 8 |
| 즉답 (오답) | 24 | 0 | 0 | 0 |

- 예상 질문을 켜자 표현 차이(포스트잇·마우스 → 비품)로 거절하던 질문이 정답으로 바뀌었다. 봉인 v4 거절 3 → 0, 테스트 거절 5 → 2.
- 대신 주제가 같은 근거를 주지만 물은 세부는 근거에 없는 질문에 바로 답하는 경우가 남았다(R-39). 엉뚱한 즉답 합계는 봉인 v4와 테스트를 합쳐 D-74 전 4건, 현재 4건으로 같고, 최종 정답은 8건 늘었다.
- 응답 시간 `engine.ask` 1건 p50 373ms, p95 613ms(평가 실행 중, Windows x86 CPU). 같은 프로세스에서 D-74 전과 번갈아 재면 p95 583 → 558ms로 늘지 않았다. 모델·문서 로딩 후 메모리 2.50GiB.

### 다시 재기

```bash
python -m eval.run_eval                                   # 개발용·테스트·near·far 네 세트 → eval/results/
python -m eval.run_eval --questions <파일.csv>             # 운영 측 세트 → eval/results/experiments/
python -m eval.run_eval --questions <파일.csv> --expand ""  # 예상 질문 끄고 재기
```

운영 측 세트의 열은 `question,intent`(명세 코드 7)이고, `expected_qa`·`expected_doc`·`expected_page` 열이 있으면 답 내용으로도 채점한다. 기준값을 따로 주지 않으면 서비스처럼 예상 질문 끔일 때 0.64·0.44로 돈다. 관리자 화면(S14 평가 탭)에서는 `POST /v1/eval`로 같은 형식의 CSV를 잰다.

## 한계와 쓰면 안 되는 곳

**쓰면 안 되는 곳.** 근거에 없는 내용을 추론하거나 여러 근거를 엮어야 답이 되는 질문, 등록되지 않은 규정에 대한 확답. 이 서비스는 등록된 근거를 찾아 보여 줄 뿐이고, 근거가 질문의 세부(양식·금액·시점)까지 담고 있는지는 사용자가 원문을 보고 판단해야 한다.

제출 전에 알아야 할 것만 적는다. 전체 목록은 [docs/troubleshooting.md](docs/troubleshooting.md) 2장이고, 세트별 한계는 각 평가 보고서의 "한계" 절에 있다.

| 번호 | 내용 | 상태 |
|---|---|---|
| R-39 | 주제는 같고 답이 없는 near 질문을 잘 못 가린다. 봉인 v4 3/25, v5 6/35를 즉답했다 | 대부분은 되묻기로 가 "해당 없음"으로 빠진다. 즉답 기준을 0.83으로 올리는 안(D-75)은 맞는 즉답을 너무 많이 잃어 기각했다. 판정 모델 미세조정(⑧)은 일반화 확인 전이다 ([docs/accuracy-log.md](docs/accuracy-log.md)) |
| R-40 | 테스트 73문항과 봉인 v4·v5는 이미 봤다 | 다음 실험의 최종 확인에는 새 봉인 세트(v6)가 필요하다 |
| R-38 | 판정 모델이 일부 정답 근거에 0점 가까이 준다 | 근거 점수에 검색 코사인을 섞어 받친다 (D-70) |
| R-34 | 운영 장비(M1)에서 속도·메모리를 재지 않았다 | 장비가 없어 한계로 둔다. 수치는 모두 Windows x86 CPU 값이다 |
| R-17, R-20 | 실제 모델로 Docker 이미지를 빌드해 compose 전체를 띄운 시험이 없다 | compose 정의 [infra/compose/nlp.yaml](../infra/compose/nlp.yaml)는 있다. 스텁으로 Spring 연동만 확인했다 ([nlp-compose-draft](../docs/deployment/nlp-compose-draft.md)) |
| R-23 | 400자를 넘는 한 문단은 나누지 않는다 | 더미팩 PDF의 가장 긴 구절은 315자라 지금은 해당 없음 |

평가 세트를 AI 에이전트가 썼기 때문에 실제 직원 질문과 말투·분포가 다를 수 있다. 실제 질문 기록이 쌓이면 그것으로 다시 재야 한다.

## 연동

`nlp/` 밖 파일(`compose.yaml`, DB 스키마, Spring 코드)은 이 폴더에서 고치지 않고, 필요한 일을 여기와 계약서에 적는다.

| 연동 항목 | 상태 |
|---|---|
| 질문 중계, 허용 목록 계산, 질문 기록·답 없음 처리 | Spring 구현됨 |
| 문서 업로드·삭제 때 `POST /v1/index`, `DELETE /v1/index/{doc_id}` 호출 | Spring 구현됨 (`DOCUMENT_INDEX_ENABLED`) |
| 지식 교체 `PUT /v1/kb` 송신 | Spring 구현됨. 관리 화면에서 고치면 자동 반영하고 실패하면 다시 시도한다 (`NLP_KNOWLEDGE_SYNC_ENABLED`) |
| 관리자 평가 `POST /v1/eval`, 질문 통계 | Spring·화면(S14) 구현됨 |
| 문서 본문 검색 `POST /v1/search` | Spring 연동 완료 |
| compose의 nlp 서비스 | [infra/compose/nlp.yaml](../infra/compose/nlp.yaml) (profile `nlp`). 실제 모델 기동은 미검증 |

**백엔드 (Spring)가 지키는 것**

- 로그인 사용자가 볼 수 있는 문서 ID를 `allowed_doc_ids`, 활성 Q&A 공개 사업 기준으로 계산한 Q&A 키를 `allowed_qa_keys`로 보낸다. 보내지 않으면 그 종류는 답하지 않는다.
- 질문 기록에는 상태와 관계없이 원문 대신 `masked_query`를 저장한다. `pii_warning`이면 경고를 보여 준다(D-34, D-45). 규칙에 걸리지 않는 이름 등은 가려지지 않는다(R-10).
- `clarify`면 후보를 하나만 고르는 목록으로 보여 주고 "해당 없음"을 항상 넣는다. 후보를 고르면 그 근거를 보여 주고 같은 질문에 `candidate_selected: true`, "해당 없음"이면 `none_selected: true`로 다시 부른 뒤 `guide.text`를 그대로 보여 준다(D-66, 계약서 5절).
- 이 되묻기 화면이 꼭 필요하다. 테스트 답 있는 질문 62건 중 41건이 되묻기 후 정답이다. "해당 없음"이 없으면 near 질문에 맞지 않는 답을 고르게 된다.
- `conversation_id`는 채팅창을 새로 열 때마다 새 값을 쓴다.

**클라우드 (compose)가 지킬 약속**

| 항목 | 값 |
|---|---|
| 포트 | 컨테이너 8000. 밖으로 열지 않고 Spring만 compose 네트워크로 부른다. 개발 때만 `127.0.0.1:8000` |
| 필수 환경변수 | `NLP_SERVICE_TOKEN` (Spring과 같은 값) |
| `/models` | 모델 캐시(`HF_HOME`), 약 0.94GB. 미리 받아 두고 실행 중에는 내려받지 않는다(`HF_HUB_OFFLINE=1`). 모델명·revision이 고정이라 다시 받을 수 있어 백업에서 빼도 된다 |
| `/data` | 색인한 문서 텍스트(`docs/`)와 Spring이 보낸 지식 판(`kb/`). 수 MB. 백업 대상 |
| `/kb` | 시드 지식(더미팩 `07_물어보기`, 읽기 전용). `PUT /v1/kb`를 한 번이라도 받으면 `/data/kb/`가 먼저다 |
| healthcheck | `GET /health` 200이면 정상. 모델을 다 읽은 뒤에야 포트가 열린다. 로딩 27.5초(Windows x86), `start_period` 120초 |
| 메모리 | 로딩 후 약 2.5GiB (Windows x86). 운영 장비(M1) 값은 재지 못했다 (R-34) |
| 소스 무결성 | `nlp/app`·lock을 바꾸면 같은 PR에서 [nlp_source_manifest.json](../infra/scripts/nlp_source_manifest.json)을 갱신한다. CI가 해시를 검사한다 ([nlp-source-integrity](../docs/deployment/nlp-source-integrity.md)) |

모델 미리 받기 (한 번만. `<모델 폴더>`는 `/models`에 붙일 호스트 폴더):

```bash
docker build -t ax-nlp ./nlp
docker run --rm -e HF_HUB_OFFLINE=0 -v <모델 폴더>:/models ax-nlp \
  python -c "import app.main as m; m.load_embedder(m.EMBEDDING_MODEL, m.EMBEDDING_REVISION); m.load_reranker(m.ANSWER_RERANKER, m.ANSWER_RERANKER_REVISION)"
```

## 문서

| 문서 | 내용 |
|---|---|
| [docs/architecture.md](docs/architecture.md) | 구조, 데이터 흐름, 저장과 지식 갱신 |
| [docs/admin-manual.md](docs/admin-manual.md) | 관리자 안내: 지식 고치기, 문서 올리기, 답 없음 처리, 평가 |
| [docs/evaluation.md](docs/evaluation.md) | 평가 상세: 봉인 v5, 오답 분석, 검색 방식 비교 |
| [docs/accuracy-log.md](docs/accuracy-log.md) | 정확도 고도화 시도·결과·기각 이유, 참고 문헌 |
| [docs/eval-history.md](docs/eval-history.md) | 이전 구조의 평가 기록 |
| [docs/decisions.md](docs/decisions.md) | 결정 기록 (D-숫자) |
| [docs/troubleshooting.md](docs/troubleshooting.md) | 이슈 기록 (R-숫자) |
| [docs/files.md](docs/files.md) | 파일별 설명 |
| [docs/licenses.md](docs/licenses.md) | 모델 2개와 패키지 12개의 라이선스. 설치 버전은 `requirements.lock`에 고정 |

담당: 문규남 ([mungn0603-code](https://github.com/mungn0603-code)). 팀 전체는 [저장소 README](../README.md#팀)에 있다.
