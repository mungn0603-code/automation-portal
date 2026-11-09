# NLP 모듈 구현 계획 — 물어보기 분류·검색

- 작성일: 2026-10-30
- 갱신일: 2026-11-02 (커밋 `765a8bf`까지의 구현 반영)
- 대상: 1팀 업무 포털, 요구사항 03 "업무 문서 검색기"
- 담당: NLP
- 표기 규칙: `[근거: …]` 출처 표시, `[추정]` 측정 전 가정, `[미확정]` 팀·의뢰 측 답변 대기
- 관련 문서: 처음 읽는다면 [architecture.md](architecture.md), 결정 상태와 D-13 이후 결정은 [decisions.md](decisions.md), 해결한 문제와 남은 문제(R-xx)는 [troubleshooting.md](troubleshooting.md)
- 갱신 원칙: API·환경변수·디렉터리는 현재 코드 기준으로 고쳤다. 뒤집힌 결정은 지우지 않고 상태를 표시했다.

---

## 0. 요약

- 별도 서비스 `nlp/`(FastAPI) 구성, Spring 백엔드만 호출하는 내부 서비스로 운영
- 저장소: 현재는 메모리 색인 + JSON 파일(D-13). `nlp` 스키마 저장으로 전환 예정이며 pgvector는 쓰지 않음(D-36)
- 처리 순서: 인증 → 개인정보 감지 → 의도 분류·순서 조정 → 즉답 또는 되묻기 → (의도 미달 시) 구절 검색(임베딩, D-48) → 근거 판정
- 답변은 등록된 Q&A 답 또는 문서 원문 구절 + 출처(문서명·쪽). 생성형 모델 미사용
- 권한 계산은 Spring 담당. NLP는 전달받은 허용 목록(`allowed_doc_ids`·`allowed_qa_keys`) 안에서만 답함
- 일정: 11/2 골격 착수 → 11/18 평가 보고 → 11/24 연동·문서 마감
- 진행 상황(11/02): 분류·검색·색인·평가와 되묻기·규칙이 구현됨. 남은 일은 compose 연동, 컨테이너 마무리, R-29 판정 기준 결정, DB 저장 전환, 연동·문서 (11장, 16장)

---

## 1. 목표와 범위

### 1-1. 제출물 (4주차)

| 구분 | 제출물 |
|---|---|
| NLP 직무 | 물어보기 분류·검색 모듈, 평가 스크립트, 평가 결과 보고 |
| 팀 공통 | README의 NLP 부분(환경변수 표·API 목록·AI 활용 기록·남은 이슈), 의존성 라이선스 목록, 관리자 매뉴얼의 문서·Q&A 관리 부분 |

[근거: 프로젝트 명세서 요약본 3·4장]

### 1-2. MVP와 2차 범위

| 범위 | 기능 |
|---|---|
| MVP | 토큰 인증, 개인정보 감지, 의도 분류(더미팩 의도 16개), 되묻기, 보조 규칙, 설정 지문, Q&A 질문문 매칭, 구절 검색(임베딩, D-48), 근거 없음 처리, 권한 필터(문서·QA), PDF 색인·삭제, 헬스체크, 평가 스크립트 |
| 2차 | `nlp` 스키마 저장(D-36), Q&A·의도 데이터 Spring 연동 갱신(`PUT /v1/kb`), 요청별 기준값(`options`), 질문 로그 기반 Q&A 보강 지표 |

[근거: 프로젝트 지침 "MVP 우선: 필수 기능으로 핵심 흐름 완주 → 권장·선택 기능 순서"]

---

## 2. 확정 사항

설계 단계 결정. 현재 상태와 구현 중 추가된 결정(D-13~D-38)은 [decisions.md](decisions.md)에 있다.

| ID | 결정 | 근거 |
|---|---|---|
| D-01 | 별도 서비스 `nlp/`, Spring만 호출, `docker compose up`에 포함 | 팀 진행 방향. 명세서 "docker compose up 한 번으로 전체 기동" |
| D-02 | 서비스 간 인증은 `X-Service-Token` 헤더 | 외부(프론트엔드) 직접 호출 차단. 권한 우회 경로 제거 |
| D-03 | **대체 → D-36** (이전: 보류 → D-13). DB는 PostgreSQL + pgvector, `nlp` 스키마 분리, NLP 전용 계정은 `nlp` 스키마 권한만 보유 | 백엔드 PostgreSQL 확정 [근거: 커밋 fd977ce "PostgreSQL Docker Compose 자동 검증 추가"]. 보류 사유: MVP 규모에서 불필요, 클라우드 답변(10/30) "추가 확장이 필요한 경우 전환" |
| D-04 | 권한 계산은 Spring, NLP는 `allowed_doc_ids`·`allowed_qa_keys` 안에서만 검색(사전 필터) | 사후 필터는 결과 수 감소·숨긴 문서 노출 위험. 팀 원칙 "권한 우회 불가" |
| D-05 | 허용 목록이 비어 있거나 누락되면 해당 문서·QA로 답하지 않음 | 실패 시 닫힘(fail-closed) 원칙 |
| D-06 | 개인정보 감지를 `/v1/ask` 첫 단계에 배치, 감지 시 즉시 종료·원문 미저장. **가린 질문 저장은 D-34** | [근거: 정보보안수칙_예시.pdf 3쪽 "주민등록번호, 계좌번호 같은 정보는 … 포털 물어보기에 입력하지 않습니다"]. eval_questions의 개인정보 경고 3건이 정상 의도를 포함해도 기대값은 경고 |
| D-07 | 답변은 Q&A 답 또는 문서 원문 구절 그대로 + 출처. 생성형 모델 미사용 | 팀 원칙 "근거 문서가 있을 때만 답, 없으면 모른다". 사용 패키지에 LLM 없음 |
| D-08 | 근거 판정은 RRF 점수가 아닌 코사인 유사도 절대값(τ_doc) 기준 | RRF는 순위 기반 점수(1/(k+순위))라 질문과 무관해도 1위 점수 동일. 기준선 설정 불가 [근거: 참고문헌 1] |
| D-09 | Q&A 질문문(qa.question)도 의도 예시처럼 임베딩해 직접 매칭 (구현 방식은 D-15) | intents.csv의 `expense`는 QA-10만 가리키고 QA-10b(개인 카드 환급)는 연결 의도 없음. 열 형식 변경 없이 해결 |
| D-10 | **변경 → D-14, D-24, D-26, D-32**. 기준값은 설정(환경변수)에서 읽음, 코드 고정 금지. 의도 기준값 기본값은 `settings.json`과 같은 0.6 (D-32) | [근거: 06_설정/settings.json]. 근거는 10-6 |
| D-11 | 열람 범위 규칙은 4장 표 기준 | 의뢰 측 답변(리더 범위, 폐쇄 조직 노출) |
| D-12 | 용어는 "담당자"로 통일, 의뢰 측 표현 "운영자"는 문서에 괄호 병기 | 의뢰 측 답변과 더미데이터 용어 불일치 |

결정을 뒤집을 때는 해당 ID를 "대체됨"으로 표시하고 새 ID 추가(기존 행 삭제 금지). 결정 기록은 `docs/adr/` 대신 [decisions.md](decisions.md) 한 파일로 관리한다.

---

## 3. 미확정 사항

| ID | 질문 | 대상 | 현재 처리 |
|---|---|---|---|
| Q-01 | compose의 postgres 이미지에 pgvector 포함 여부 | 클라우드 | **답변 받음(10/30)**: 추가 확장이 필요할 때 전환. **pgvector를 쓰지 않기로 해 해당 없음 (D-36)** |
| Q-02 | 열람 전용 사용자의 물어보기 사용 허용 여부 | 의뢰 측 | Spring에서 차단 |
| Q-03 | 보관된 과정을 열람 범위 계산에서 제외할지 | 백엔드 | 제외 |
| Q-04 | 문서 삭제를 "보관" 처리로 할지 (색인만 삭제, 메타데이터 유지) | 백엔드·PM | 보관 처리 제안. NLP는 `DELETE /v1/index/{doc_id}`로 색인만 삭제 |
| Q-05 | 외부 링크 문서(파일 없이 URL만 있는 문서) 처리 | PM | 색인 제외, 목록에만 표시 |
| Q-06 | 기준 미달 시 후보 3개 제시 여부 (`ask_candidates`의 의미) [추정] | UX·PM | 응답에 `candidates`(상위 3개 의도 중 권한 안의 것)를 포함 (D-31). `clarify` 후보 화면은 Spring·UX 구현 필요 |
| Q-07 | Q&A·의도 데이터 전달 방식 | 백엔드 | MVP는 seed CSV(`NLP_KB_DIR`) 읽기. 목표는 Spring이 `PUT /v1/kb`로 전송 ([architecture.md](architecture.md) 4절). NLP 계정의 `public` 접근이 막혀 직접 읽을 수 없음. Spring 합의 필요 |
| Q-08 | `CREATE EXTENSION vector` 실행 주체 | 백엔드 | pgvector를 쓰지 않아 해당 없음 (D-36). 대신 `nlp` 테이블 생성 주체(소유자 역할 마이그레이션)를 백엔드·클라우드와 합의 |
| Q-09 | 기준값을 요청마다 Spring이 전달할지, NLP 환경변수로 둘지 | 백엔드 | MVP는 환경변수만. 요청 필드(`options`)는 2차 |
| Q-10 | API 필드·응답 형식(6장, 현재 코드 기준)을 Spring이 그대로 받을지 | 백엔드 | 코드 기준으로 plan 갱신 완료(11/02, 요청 `intent`, 응답 `clarify` 포함). Spring 확인 대기 (R-08) |

---

## 4. 권한: 물어보기 열람 범위

Spring이 `allowed_doc_ids`·`allowed_qa_keys`를 계산하는 규칙.

| 역할 | 범위에 넣는 과정 | 열람 가능 문서·Q&A | 색인 API 호출 |
|---|---|---|---|
| 담당자(운영자) | 배정 과정 − 폐쇄 조직 과정 − 보관 과정 | 공통(`business` 빈칸) + 해당 과정의 사업 | 불가 |
| 리더 | 자기 조직 과정 + 폐쇄 조직 과정 − 보관 과정 | 공통 + 해당 과정의 사업 | 불가 |
| 관리자 | 전체 | 전체 | 가능 |
| 열람 전용 | [미확정, Q-02] | [미확정] | 불가 |
| 비활성·승인 대기 | 로그인 불가 | 없음 | 불가 |

근거
- 역할 기능: 담당자는 배정 과정 처리, 리더는 자기 조직 과정 확인, 관리자는 문서·Q&A 등록 (팀 정리)
- 리더는 자기 조직 과정을 영역과 무관하게 열람, 다른 조직 과정은 열람 불가, 폐쇄 조직 과정은 열람·처리 가능 (의뢰 측 답변, 명세서 추가사항 B보다 우선)
- 폐쇄 조직은 관리자·리더에게만 노출, 담당자·열람 전용에게 비노출 (의뢰 측 답변)
- 문서·Q&A 권한 열은 역할이 아닌 `business` (documents.csv, qa.csv)
- 해석: org_units.csv의 `public=Y`는 "다른 조직 리더에게 공개"로 해석 [추정]. README "전체 공개"와 의뢰 측 답변이 충돌해 의뢰 측 답변을 따름 (R-28)

더미데이터 적용 결과
- 리더 3명, 담당자 대부분: 문서 5개 전체 열람
- user13·user14(사업 2만 담당): "외부 참고 링크"(사업 1 전용) 열람 불가 — 유일한 필터 확인 사례
- QA-01은 `business=사업 1;사업 2`라 QA 권한 필터 확인에 쓸 수 있음
- 권한 차이 확인용 시험 문서 추가 필요 (예: `business=사업 2` 문서 1건. 열 형식 유지, 행만 추가)

---

## 5. 아키텍처

### 5-1. 구성 (MVP)

```
[웹·앱] → [Spring 백엔드] ──X-Service-Token──→ [nlp (FastAPI)]
              │  권한 계산                          │  분류·검색·색인 (메모리)
              │                                     └─ NLP_DATA_DIR: 색인한 문서 텍스트(JSON)
              └── [PostgreSQL] 사용자·과정·문서 메타·Q&A·ask_logs (NLP는 접근하지 않음)
```

전환 후에는 NLP가 같은 PostgreSQL의 `nlp` 스키마에 구절·벡터를 저장한다 ([architecture.md](architecture.md) 3절, D-36).

### 5-2. `/v1/ask` 처리 순서

```
1. 토큰 확인                     실패 → 401
2. 개인정보 감지                 감지 → pii_warning + masked_query, 종료 (원문 미저장·미기록, D-34)
3. 의도 분류 (의도 예시 177개 + Q&A 질문문 14개와 코사인 유사도, 의도별 최고값)
   코사인 상위 3개 의도 안에서 순서 조정 (규칙. 점수는 코사인 그대로, D-30). 권한 밖 의도는 후보에서 제외 (D-31)
   1위 점수 ≥ ASK_CONFIDENCE_THRESHOLD (코사인 1, 2위 차이 < ASK_MARGIN이거나 규칙이 1위를 바꿨으면 clarify, 종료. 점수는 순서 조정 전 코사인 최고점, D-39):
     QA     → 그 의도의 QA 중 "질문문+답변"과 가장 가까운 QA (D-15). allowed_qa_keys 밖이면 4번으로
     SCREEN → 화면 경로 (Spring이 base_path /portal 결합)
     DOC    → 대상 문서가 allowed_doc_ids 안일 때만 그 문서 안에서 구절 검색. 없으면 4번으로
     답할 수 있나: (질문, 답 원문) 재순위 점수 < ASK_ANSWERABLE_THRESHOLD → Q&A면 출처 문서 구절(5번 기준), 없으면 clarify, 종료. 사용자가 고른 의도는 구절이 없으면 Q&A 답 (D-42, D-50)
   ASK_CLARIFY_THRESHOLD ≤ 1위 점수 < ASK_CONFIDENCE_THRESHOLD → clarify, 종료 (D-26, D-32)
4. 허용 문서 전체에서 임베딩 코사인 순위로 구절 검색 (D-48. 이전 BM25(Kiwi) + 임베딩 RRF(k=60)는 D-56에서 코드 제거)
5. 1위 구절 코사인 ≥ DOC_ANSWER_THRESHOLD 이고 상위 5개 재순위 최고점 ≥ DOC_RERANK_THRESHOLD → 구절 답변(재순위 순서) (D-50)
   미달이면 no_answer (구절 규칙 D-55는 D-62에서 제거)
   3번의 DOC 의도·Q&A 출처 문서 구절도 같은 기준(5번 + 구절 규칙)이다
6. 결과 반환 (candidates: 상위 3개 의도 중 권한 안의 것)
```

### 5-3. 디렉터리 (현재)

```
nlp/
  app/
    main.py          라우트, 환경변수, 토큰 확인, 모델 로딩
    engine.py        개인정보 감지, 의도 분류·순서 조정, 되묻기, QA 선택, 구절 검색·구절 규칙, 근거 판정
    kb.py            CSV·규칙 읽기, 설정 지문, PDF 추출·전처리(D-18), 구절 분할
  eval/run_eval.py, eval/holdout.csv, eval/final_test.csv, eval/eval_answers.csv, eval/results/
  tests/test_api.py
  docs/architecture.md, docs/plan.md, docs/decisions.md, docs/troubleshooting.md
  Dockerfile, requirements.txt, requirements-dev.txt
```

초안의 13개 파일 분리(`config.py`, `auth.py`, `store.py` 인터페이스 등)는 하지 않았다. 코드가 작아 3개 파일로 충분하고, `store.py` 인터페이스는 DB 저장 전환 때 필요해지면 만든다.

---

## 6. API 명세 (현재 코드 기준)

| 메서드·경로 | 호출 주체 | 입력 | 출력 |
|---|---|---|---|
| `POST /v1/ask` | Spring (모든 로그인 사용자 요청) | 아래 JSON | 아래 JSON |
| `POST /v1/index` | Spring (관리자 요청만) | multipart: `doc_id`, `title`, `file`(PDF) | `doc_id`, `pages`, `chunks`. PDF로 읽을 수 없으면 422 `INVALID_FILE`, 텍스트 없으면 422 `NO_TEXT` |
| `DELETE /v1/index/{doc_id}` | Spring (관리자 요청만) | — | `doc_id`, `deleted` (없으면 404) |
| `GET /health` | docker healthcheck | — | `status`, `config_fingerprint` (D-29) |
| `PUT /v1/kb` | Spring (Q&A·의도 변경 시) | `revision`, 의도·예시·Q&A 전체 | 교체 완료 후 `revision`, 건수, `config_fingerprint`. 오래된 판 409 (D-59, `contracts/api/nlp-kb.md`) |

`GET /health` 외 모든 경로에 `X-Service-Token` 필수. `doc_id`는 문자열.

`POST /v1/ask` 요청
```json
{
  "query": "토요일 마감은 언제로 바뀌나요",
  "allowed_doc_ids": ["4"],
  "allowed_qa_keys": ["QA-01", "QA-02"],
  "intent": null
}
```

`intent`는 선택 필드다. 사용자가 `clarify` 후보에서 고른 의도를 넣으면 분류를 건너뛴다. 개인정보 검사와 권한 필터는 그대로 적용한다.

응답
```json
{
  "status": "answered",
  "intent": "due_rule",
  "confidence": 0.81,
  "answer": {
    "type": "DOC",
    "passages": [{ "doc_id": "4", "title": "운영 업무 안내서 (예시)", "page": 4, "snippet": "마감은 기준일에 오프셋을 더한 날입니다. …", "score": 0.72 }]
  },
  "candidates": [{ "intent": "due_rule", "name": "마감일 당김 규칙", "confidence": 0.81 }]
}
```

- `status`: `answered` / `clarify` / `no_answer` / `pii_warning`. `clarify`면 `candidates`를 보여 주고, 사용자가 고르면 같은 질문에 `intent`를 넣어 다시 호출한다. 없는 의도면 400 (D-31)
- `answer.type`: `QA`(`qa_key`, `text`, `source_doc`, `source_page`) / `DOC`(`passages`) / `SCREEN`(`path`)
- 초안과 다른 점: `question`→`query`, `result_type`→`status`+`answer.type`. 가린 질문은 모든 응답에 `masked_query`로 준다 (D-34, D-45). `options`는 2차(Q-09)

---

## 7. 데이터 설계

### 7-1. MVP 저장 (D-13)

- 의도·Q&A: 시작 시 `NLP_KB_DIR`의 CSV(`intents.csv`, `intent_examples.csv`, `qa.csv`)를 읽어 메모리에 임베딩
- 문서: `POST /v1/index` 때 쪽별 텍스트를 `NLP_DATA_DIR/docs/*.json`에 저장, 시작 시 다시 읽어 색인
- 색인(구절·벡터)은 메모리에만 있고 문서 추가·삭제 때마다 전체 재구성
- 한계: 문서·구절이 늘면 재구성 시간과 메모리가 늘어남 (R-14, D-36) [추정, 측정 필요]

### 7-2. 2차: `nlp` 스키마 (pgvector 전환 시) — 대체됨

**D-36으로 대체됨.** pgvector를 쓰지 않으므로 `vector(1024)`, `<=>` 쿼리, HNSW는 적용하지 않는다. 현재 설계는 [architecture.md](architecture.md) 3절이다. 아래는 기록으로 남긴다.

```sql
CREATE SCHEMA IF NOT EXISTS nlp;

CREATE TABLE nlp.indexed_docs (
  doc_id        text   PRIMARY KEY,   -- Spring documents.id (문자열로 전달)
  title         text   NOT NULL,
  business      text,                 -- 'a;b' 형식 유지
  page_count    int,
  model_version text   NOT NULL,
  indexed_at    timestamptz DEFAULT now()
);

CREATE TABLE nlp.chunks (
  id            bigserial PRIMARY KEY,
  doc_id        text    NOT NULL REFERENCES nlp.indexed_docs(doc_id) ON DELETE CASCADE,
  page          int     NOT NULL,
  chunk_no      int     NOT NULL,
  text          text    NOT NULL,
  tokens        text[]  NOT NULL,     -- Kiwi 결과 (BM25용)
  embedding     vector(1024) NOT NULL,
  model_version text    NOT NULL
);
CREATE INDEX ON nlp.chunks (doc_id);
```

- `vector(1024)`: BGE-m3-ko 임베딩 차원 [근거: 참고문헌 5]
- `public` 스키마와 외래키를 걸지 않음. 문서 삭제·보관 시 Spring이 `DELETE /v1/index` 호출
- `model_version`: 모델 교체 시 재임베딩 대상 식별
- 의도·Q&A 벡터는 191개라 DB에 두지 않고 시작 시 계산해도 됨 [추정]

검색 쿼리
```sql
SELECT id, doc_id, page, text, 1 - (embedding <=> $1) AS cos_sim
FROM nlp.chunks
WHERE doc_id = ANY($2)
ORDER BY embedding <=> $1
LIMIT 20;
```

- 조각 수천 개 규모까지 인덱스 없는 정확 검색 [추정]
- HNSW 인덱스는 지연이 기준을 넘을 때 추가. 필터와 함께 쓰면 결과 누락 가능, pgvector 0.8.0 이상의 `hnsw.iterative_scan`으로 보완 [근거: 참고문헌 4, 버전 확인 필요]

### 7-3. BM25 (D-56으로 제거, 기록으로 남긴다)

- PostgreSQL 기본 전문 검색은 한국어 형태소 미지원, 점수 방식도 BM25 아님
- MVP: 구절을 Kiwi로 토큰화(명사·동사·형용사 어근·외국어·숫자)해 rank-bm25 메모리 색인
- DB 저장 후: 저장된 구절로 서버 시작·색인 변경 시 메모리 색인 재구성. 조각 수만 개 이상이면 DB 내 BM25 확장 검토 [미확정, 라이선스 확인 필요]

### 7-4. Spring 쪽 요청 사항 (`public` 스키마)

| 테이블 | NLP가 필요로 하는 열 |
|---|---|
| documents | id, title, doc_type, business, effective_date, file, url, status(정상·보관), index_status, indexed_at |
| qa | qa_key, business, question, answer, source_doc, source_page |
| intents / intent_examples | intent_key, name, business, target_type, target / intent_key, example |
| ask_logs | id, user_id, question(개인정보 경고 건은 `masked_query` 저장, D-34), intent, confidence, status, source_doc_ids, created_at |

- CSV 열 이름 유지 [근거: 더미팩 README 규칙 2]
- ask_logs는 답 못 한 질문 수집 → Q&A 보강에 사용
- DOC 대상 의도는 `intents.csv`의 `target`(문서 제목)과 색인 시 `title`이 같아야 연결됨

---

## 8. 처리 상세

### 8-1. PDF 전처리 (D-18, 규칙 기반)

- 추출: pypdf, 쪽 번호 보존 (Q&A의 `source_page`와 같은 단위)
- 반복 줄 제거: 전체 쪽의 50% 이상에 나오는 줄을 머리말·꼬리말로 판단해 삭제. 숫자는 `#`로 바꿔 비교해 쪽 번호도 제거. 1쪽짜리 PDF는 판단 안 함
- 줄 이어 붙이기: 문장 부호(`.?!:`)로 끝나지 않는 줄은 다음 줄과 이음. 번호·글머리 줄은 잇지 않음
- 줄 경계 띄어쓰기: 경계 앞뒤 8글자만 Kiwi 띄어쓰기 교정으로 판단 ("근태 시|스템" → 붙임, "개인정보가|들어간" → 띄움). 본문 띄어쓰기는 원문 유지
- 분할: 문단을 400자 이하로 묶어 구절 1개. 400자를 넘는 한 문단은 나누지 않음 (R-23)

### 8-2. 개인정보 감지 (D-17, D-23, D-34)

- 규칙: 숫자 10자리 이상(하이픈·공백 허용), 이메일, 여권번호, 주소. 이름은 막지 않음 (D-23)
- 주민등록번호·휴대전화·계좌번호를 한 규칙으로 덮음. 날짜(`2026-10-30`, 8자리)는 걸리지 않음
- 초안의 종류별 정규식은 쓰지 않음. 감지한 부분은 `[개인정보]`로 가려 `masked_query`로 돌려줌 (D-34)
- 알려진 누락·오탐은 R-10. 실제 코드·사무실 표기 형식을 확인한 뒤 조정

### 8-3. 의도 분류 (D-09, D-15, D-16, D-30, D-32)

- 분류 클래스: 더미팩 `intents.csv` 의도 16개. `target_type`으로 QA·DOC·SCREEN 결정
- 비교 대상: intent_examples 177개 + qa.question 14개, 의도별 최고 코사인 유사도
- 순서 조정: 의도 정의 파일(`ASK_RULES_FILE`)의 핵심 명사가 가리키는 의도를 맨 앞에 둔다 (D-63). 판정은 두 가지로 나눈다 (D-39). 다룰 수 있나는 순서 조정 전 코사인 최고점으로, 어느 의도인가는 조정한 순서로 본다. 1위가 바뀌면 즉답하지 않고 되묻는다
- 판정: 코사인 0.70 이상 즉답, 0.65 이상 0.70 미만 되묻기, 그 아래는 문서 구절 검색 (D-54)
- 답할 수 있나: 즉답 직전 (질문, 답 원문) 재순위 점수 0.27 미만이면 Q&A는 출처 문서 구절, 없으면 되묻기 (D-42, D-50, D-53). 모델 `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1`
- 연결 의도가 없는 QA(QA-10b)는 질문문이 가장 가까운 QA 의도에 붙임 (결과: `expense`)
- 한 의도에 QA가 여럿이면 "질문문+답변" 임베딩과 가장 가까운 QA 선택
- 권한 확인: QA는 `allowed_qa_keys`, DOC는 대상 문서가 `allowed_doc_ids` 안에 있을 때만 사용

### 8-4. 구절 검색과 근거 판정

- 기본: 허용 문서 안에서 임베딩 코사인 순위 (D-48, 11/04)
- BM25만·하이브리드(RRF k=60 [근거: 참고문헌 1])는 비교(R-30) 후 D-56에서 코드를 지웠다. 비교 결과는 아래 줄과 decisions.md D-48
- 근거 판정(D-50): 1위 구절 코사인 ≥ τ_doc(`DOC_ANSWER_THRESHOLD`, 0 = 끔, 하한) 그리고 상위 5개 재순위 최고점 ≥ `DOC_RERANK_THRESHOLD`(0.82) (D-53). 코사인만으로는 맞는 구절과 범위 밖 질문을 잘 가르지 못한다(near AUROC 코사인 0.654, 재순위 0.826)
- 검색 방식 비교(11/04, 구절 정답 58건 상위 5개): 키워드만 MRR@5 0.785, 임베딩만 0.961, 하이브리드 0.914. 하이브리드가 임베딩만보다 낮다 (R-30). 봉인 세트(44건) MRR@5: 키워드만 0.669, 임베딩만 0.890, 하이브리드 0.828. 개발용(58건): 0.785, 0.961, 0.914. 당시 dt=0.6(BGE-m3-ko)에서는 세 방식의 최종 판정이 두 세트 모두 같았다

### 8-5. 모델·컨테이너

- 임베딩 모델: dragonkue/multilingual-e5-small-ko-v2, 0.12B 매개변수, fp32 약 0.47GB (D-53). 교체 전 dragonkue/BGE-m3-ko 0.57B [근거: 참고문헌 5]
- 재순위 모델: cross-encoder/mmarco-mMiniLMv2-L12-H384-v1, 0.12B 매개변수, 약 0.47GB (D-53). 교체 전 BAAI/bge-reranker-v2-m3 0.57B. 임베딩 모델과 같이 `HF_HOME` 볼륨에 미리 받아야 한다 (D-42)
- 메모리(Windows x86 CPU, 프로세스 RSS): 모델·문서 로딩 후 2.51GiB, 교체 전 5.81GiB. 모델 없이 torch·Kiwi 등 기본 약 1.5GiB. 운영 장비 M1 iMac 16GB에서 NLP 3~4GiB 이내 목표 [미측정]
- torch는 CPU 전용 휠 `2.15.0` 고정 설치 (D-19)
- 모델 파일: 현재 Dockerfile은 첫 기동 때 `/models`(HF_HOME) 볼륨에 내려받음. 계획(실행 중 다운로드 금지)과 다름 → 빌드 시 다운로드 또는 볼륨 사전 적재로 변경 필요 (R-18)

---

## 9. 환경변수 (현재 코드 기준)

| 이름 | 용도 | 기본값 |
|---|---|---|
| `NLP_SERVICE_TOKEN` | 서비스 간 인증 토큰. 비어 있으면 시작하지 않음 | (필수, 저장소 커밋 금지) |
| `NLP_KB_DIR` | `intents.csv`·`intent_examples.csv`·`qa.csv` 위치 | `../seed/dummy-pack/07_물어보기` (Docker `/kb`) |
| `NLP_DATA_DIR` | 색인한 문서 텍스트 저장 위치 | `./data` (Docker `/data`) |
| `NLP_SEED_DOCS_DIR` | 개발용 더미 PDF 자동 색인. 운영에서는 비움 | (비움) |
| `EMBEDDING_MODEL` | 임베딩 모델 이름 | `dragonkue/multilingual-e5-small-ko-v2` (D-53) |
| `EMBEDDING_REVISION` | 임베딩 모델 커밋 해시. 모델을 바꾸면 함께 바꾼다 (D-35) | `fcfc26bf355882620c48df58be112275bd756f50` |
| `EMBEDDING_PREFIX` | 입력 앞말 (e5 계열) | `query: ` (D-53) |
| `HF_HOME` | 모델 캐시 경로 | (Docker `/models`) |
| `ASK_CONFIDENCE_THRESHOLD` | 즉답 기준 | `0.7` (D-54) |
| `ASK_CLARIFY_THRESHOLD` | 되묻기 기준 | `0.65` (D-54) |
| `ASK_MARGIN` | 1, 2위 점수 차이 기준 | `0` (D-32) |
| `ASK_RULES_FILE` | 의도 정의 파일(핵심 명사·정의 문장). 비우면 끔 | `$NLP_KB_DIR/intent_definitions.yaml` (없으면 비움). 더미팩에 두어 기본으로 켬 (D-32, D-58, D-67) |
| `DOC_ANSWER_THRESHOLD` | 구절 코사인 하한 τ_doc | `0`. `ANSWER_RERANKER`를 비우면 `0.66` (D-50, D-53) |
| `DOC_RERANK_THRESHOLD` | 구절 재순위 점수 기준 | `0.82` (D-50, D-53) |
| `ASK_CANDIDATES` | 후보·구절 개수 | `3` |
| `ANSWER_RERANKER` | 답할 수 있나 판정 재순위 모델. 점수는 시그모이드로 0~1. 비우면 끔 | `cross-encoder/mmarco-mMiniLMv2-L12-H384-v1` (D-42, D-53) |
| `ANSWER_RERANKER_REVISION` | 재순위 모델 커밋 해시 | `1427fd652930e4ba29e8149678df786c240d8825` |
| `ASK_ANSWERABLE_THRESHOLD` | 답할 수 있나 기준 (재순위 점수 0~1) | `0.27` (D-42, D-51, D-53) |

초안에서 바뀐 이름: `EMBED_MODEL`→`EMBEDDING_MODEL`, `DOC_MIN_SIMILARITY`→`DOC_ANSWER_THRESHOLD`, `SEED_DIR`→`NLP_KB_DIR`·`NLP_SEED_DOCS_DIR`. `NLP_DB_URL`은 2차. `LOG_LEVEL`은 미구현.

---

## 10. 평가 계획

### 10-1. 지표

| 묶음 | 개수 | 지표 | 목표 | 현재(11/02, 기본값) |
|---|---|---|---|---|
| 정상 의도 | 64 | 의도 정확도(top-1), 오답률, 거절률 | 오답률 최소 우선 (D-21) | top-1 100%, 정답 89.1%, 오답 0%, 거절 4.7%, 되묻기 6.2% (규칙이 개발용 기반이라 낙관적) |
| 답 없음 | 6 | no_answer 비율 | 6/6 | 6/6 |
| 개인정보 | 3 | 감지율 | 3/3 | 3/3 |
| 개인정보 오탐 | 70 | 정상 질문 차단 수 | 0 | 0 |
| 답변 적합도 | 64 | 기대 Q&A·문서·쪽 일치율 | 기준선 측정 후 결정 [미확정] | 구절(58건, 11/04): Recall@5 0.983, MRR@5 0.914. Q&A 일치율 미측정 |
| 지연 | 전체 | `/v1/ask` p95 (CPU) | 2초 이하 [추정 목표] | 약 0.24~0.8초, 측정마다 편차 큼 (R-05) |

[근거: 07_물어보기/eval_questions.csv 73개 구성. 더미팩 README]

### 10-2. 방법
- 답변 적합도: 원본 파일은 수정하지 않고 `eval/eval_answers.csv`(question, expected_qa, expected_doc, expected_page) 별도 작성 [11/04 작성]. Q&A 답에 없고 문서에만 있으면 expected_qa를 비우고, 둘 다 없으면 둘 다 비운다
  - 예: "10명 들어가는 회의실"은 QA-05 답에 없고 사내생활안내서 3쪽에 있음. 의도 정답과 답변 정답이 다른 사례
- 과적합 방지: `eval/holdout.csv` 22문항은 여러 번 봐서 개발용으로 옮겼다. 별도 최종 테스트 세트는 만들지 않고 원본 73문항으로 보고하며, 조정에 함께 쓴 세트라 낙관적임을 밝힌다 (D-38)
- 결과 보고: `eval/results/report_*.md`. 현재 설정 결과·지표 해설·실패 원인 자동 분류 포함. 혼동 행렬은 미포함

### 10-3. 검증용 입력값과 기대 결과

| 사용자·조건 | 입력 | 기대 결과 | 확인 |
|---|---|---|---|
| — | "제 주민번호 900101-1234567 인데 연차 신청 대신 해주세요" | `pii_warning`, 의도 처리 없음, `masked_query`에 주민번호 없음 | 평가 스크립트(경고), 단위 테스트(가림) |
| — | "2026-10-30 마감 할 일" | 개인정보 미감지 | 단위 테스트 |
| — | "구내식당 메뉴 알려줘" | `no_answer` | 평가 스크립트 |
| — | "내 돈으로 산 거 환급" | QA-10b 답 | 수동 확인(실제 모델) |
| lead01 | "토요일 마감은 언제로 바뀌나요" | 운영업무안내서 4쪽 | 수동 확인(실제 모델, 엔진 직접 호출). 사용자별 허용 목록은 Spring 연동 때 확인 |
| `allowed_doc_ids=[]`, `allowed_qa_keys=[]` | 같은 질문 | `no_answer` | 단위 테스트(문서·QA 각각) |
| user13 | 외부 링크 문서 관련 질문 | `no_answer` | Spring 연동 필요 |
| 토큰 없음 | 모든 경로(`/health` 제외) | 401 | 단위 테스트(`/v1/ask`만) |
| 권한 밖 의도가 후보에 있음 | 되묻기 대상 질문 | 후보에서 제외, 1개 남으면 자기 점수로 판정, 0개면 `no_answer` | 단위 테스트 |
| `intent`에 없는 의도 | 아무 질문 | 400 | 단위 테스트 |
| `intent` 지정 + 개인정보 | 개인정보 포함 질문 | `pii_warning` | 단위 테스트 |
| 문서 보관 후 | 같은 질문 재요청 | `no_answer`, ask_logs 과거 출처 유지 | Spring 연동 필요 |

NLP DB 계정 권한 시나리오(`SELECT * FROM public.users` → 권한 오류)는 DB 저장 전환과 함께 확인한다.

### 10-4. 결과 요약 (10/30)

| 지표 (답 있음 96, 범위 밖 45) | 보강 전 t=0.60 (설정값) | 보강 전 t=0.55 | 보강 후 t=0.60 |
|---|---|---|---|
| 답 있음 정답 | 73 | 82 | **84** |
| 답 있음 오답 | 5 | 8 | **3** |
| 답 있음 거절 | 18 | 6 | **9** |
| 범위 밖에 답함 | 22 | 29 | **22** |

- 개발용 네 세트 합계. 보강은 예시 문장 49개 추가 (D-24)
- 여유가 작음: 다른 주제 범위 밖 최고 0.574, t=0.6과 0.026 차이 (R-03)
- 개발용 세트와 추가 예시를 같은 작성자가 썼음. 독립 세트는 없음 (R-02, D-38)

### 10-5. 결과 요약 (10/31, 3단계 판정)

| 지표 (답 있음 96, 범위 밖 45) | 설정값 t=0.60 | 변경 전 t=0.60, m=0.03 | 변경 후 t=0.66, c=0.55, m=0.03 |
|---|---|---|---|
| 답 있음 즉답 정답 | 84 | 80 | **70** |
| 답 있음 즉답 오답 | 3 | 1 | **0** |
| 답 있음 거절 | 9 | 9 | **1** |
| 답 있음 되묻기 | 0 | 6 | **25** |
| 범위 밖에 즉답 | 22 | 21 | **12** |
| 범위 밖에 되묻기 | 0 | 1 | **19** |
| 범위 밖 거절 | 23 | 23 | **14** |

- 되묻기 25건 모두 후보 3개 안에 정답이 있다. 사용자가 고르는지는 화면 연동 후 확인한다
- 상세와 한계는 decisions.md D-26

### 10-6. 결과 요약 (11/02, 기본값 재선정)

| 지표 (답 있음 96, 범위 밖 45) | 설정값 t=0.60 | 이전 t=0.66, c=0.55, m=0.03 | 채택 t=0.60, c=0.58, 규칙 |
|---|---|---|---|
| 답 있음 즉답 정답 | 84 | 70 | **84** |
| 답 있음 즉답 오답 | 3 | 0 | **0** |
| 답 있음 거절 | 9 | 1 | **6** |
| 답 있음 되묻기 | 0 | 25 | **6** |
| 범위 밖에 즉답 | 22 | 12 | **22** |
| 범위 밖에 되묻기 | 0 | 19 | **3** |
| 범위 밖 거절 | 23 | 14 | **20** |

- 되묻기 6건 모두 후보 1순위가 정답이다. 범위 밖 즉답은 이전 설정보다 10건 많다
- 도입 단계별 비교와 한계는 decisions.md D-32, D-33

---

## 11. 작업 단계 (WBS)

| 단계 | 기간 | 작업 | 완료 조건 | 테스트 | 상태(11/02) |
|---|---|---|---|---|---|
| P0 명세 확정 | 10/30–11/2 | 본 문서 공유, Q-01~Q-10 질의 | Q-01·Q-07·Q-08 답변 확보 | — | **일부**: Q-01·Q-08 해당 없음(D-36), Q-07 기본값 사용, Q-10 Spring 확인 대기 |
| P1 골격 | 11/2–11/5 | FastAPI 골격, Dockerfile, compose 연결, `/health`, 토큰 인증 | `docker compose up` 후 `/health` 200, healthcheck 통과 | 토큰 없음 401, 잘못된 토큰 401 | **일부**: 골격·Dockerfile·`/health`·인증 완료. compose 연결·healthcheck·Docker 빌드 확인 남음. 스키마 마이그레이션은 DB 저장 전환 때 (D-36) |
| P2 색인 | 11/5–11/10 | PDF 추출·전처리·분할, 임베딩, 저장, `POST·DELETE /v1/index` | PDF 4개 색인, 쪽 번호 보존 | 꼬리말 제거, 줄 이어 붙이기, 삭제 후 구절 0건 | **대부분 완료**: 400자 초과 문단 분할 남음 |
| P3 물어보기 | 11/10–11/13 | 개인정보 감지, 의도 분류, 구절 검색, 근거 판정, 권한 필터 | 10-3 표 전체 통과 | 단위 테스트 + 10-3 시나리오 | **대부분 완료**: 되묻기·후보 권한 필터 포함. 10-3 중 Spring 연동이 필요한 시나리오 2건 남음, 수동 확인 2건은 자동화 전 |
| P4 평가 | 11/13–11/18 | 평가 스크립트, holdout 작성, 기준값 조정, 지연 측정 | 평가 결과 보고서 | `run_eval.py` 재실행 시 같은 결과 | **일부(앞당김)**: 스크립트·기준값·혼동 의도 처리 완료. 원본 73문항 최종 확인·답변 적합도·모델 비교·지연 반복 측정 남음 |
| P5 연동·문서 | 11/18–11/24 | Spring 연동 시험, 라이선스 목록, README·관리자 매뉴얼 NLP 부분 | 팀 통합 환경에서 질문→답 흐름 완주 | 통합 시나리오 | **미착수**: README NLP 부분 일부 작성 |
| 예비 | 11/25–11/27 | 버그 수정, 시연 준비 | — | — | — |

- 단계 순서: 보고 수치는 기준값 확정 뒤 원본 73문항으로 낸다 (D-38)

---

## 12. 위험과 대응

| 위험 | 영향 | 대응 |
|---|---|---|
| 기준값이 모델 점수 척도와 불일치 | 의도 분류 과다·과소 | t=0.60, c=0.58 (D-32). 경계에 걸린 문항이 있어 질문이 늘면 재측정 (R-03) |
| 컨테이너 이미지 용량·첫 기동 지연 | compose 기동 실패, 시연 지연 | CPU 휠(완료), 모델 사전 다운로드(미완), healthcheck `start_period` 설정(미완) |
| CPU 추론 지연 | 응답 2초 초과 | 의도·Q&A 벡터는 시작 시 1회 계산, 질문 임베딩 1회만 계산 (구현됨). 재순위는 즉답 직전 1쌍만 계산, p95 약 1.0~1.4초 (R-05) |
| 더미데이터에서 권한 차이가 드러나지 않음 | 권한 필터 검증 불가 | 시험 문서 행 추가 |
| 같은 질문으로 조정·평가 | 성능 부풀림 | 독립 세트 없음 (D-38). 낙관적임을 보고에 밝히고 실사용 로그로 확인 (R-02) |
| 규칙이 개발용 오답에 맞춰짐 | 새 질문에서 효과 미확인 | 순서가 뒤집히면 즉답하지 않음. 실사용 로그로 재검토 (R-11) |
| 답 없는 질문에 답함 | 틀린 안내 (near 50개 중 4개, far 0개) | 답할 수 있나 판정 (D-42), 담당자 확인 후 Q&A 등록, 화면에 "해당 없음" (R-09) |
| 문서 증가 시 메모리 색인 재구성 비용 | 색인 API 지연, 메모리 부족 | 바뀐 문서만 임베딩(R-14), 벡터를 `nlp` 스키마에 저장 (D-36) |
| Spring과 API 규격 불일치 | 연동 지연 | 6장 공유, Q-10 확인 |

---

## 13. 라이선스 (직접 의존성)

| 패키지 | 라이선스 | 확인 |
|---|---|---|
| dragonkue/multilingual-e5-small-ko-v2 | Apache-2.0 | Hugging Face API. 기반 intfloat/multilingual-e5-small(MIT) 함께 기재 (D-53) |
| cross-encoder/mmarco-mMiniLMv2-L12-H384-v1 | Apache-2.0 | Hugging Face API. 답할 수 있나·구절 판정 (D-53) |
| psutil (개발용) | BSD-3-Clause | 평가 메모리 측정 |
| sentence-transformers | Apache-2.0 | |
| kiwipiepy | Apache-2.0 | GitHub. `kiwipiepy_model` 라이선스 [미확인] (R-22) |
| pypdf | BSD-3-Clause | |
| fastapi | MIT | |
| uvicorn | BSD-3-Clause | |
| python-multipart | Apache-2.0 | |
| PyYAML | MIT | 패키지 메타데이터. `6.0.3` |
| scikit-learn (개발용) | BSD-3-Clause | 패키지 메타데이터. `1.9.1`. 평가 AUROC만 쓴다 (D-56) |
| numpy | BSD-3-Clause 외 (0BSD, MIT, Zlib, CC0-1.0 포함) | 패키지 메타데이터 |
| torch | BSD-3-Clause 계열 | CPU 휠 `2.15.0` |
| pgvector (DB 확장) | PostgreSQL License | 쓰지 않음 (D-36) |
| pgvector-python | MIT | 쓰지 않음 (D-36) |
| psycopg | LGPL-3.0 [확인 필요] | 2차 |

- 하위 의존성(transformers, huggingface-hub, scipy, pydantic, starlette 등) 포함 목록은 컨테이너 안 `pip-licenses --format=markdown`으로 생성 [미실시]
- `requirements.txt`는 직접 의존성만 버전 고정. 하위 의존성은 미고정 (R-21)

---

## 14. 이 계획이 틀릴 수 있는 지점

- 열람 범위의 "담당 과정의 사업" 규칙은 더미데이터 구조에서 추론한 내용. 명세서에 명시된 규칙 아님
- `public=Y`, `ask_candidates` 해석은 추정
- 커밋 fd977ce 내용(postgres 이미지·버전) 미확인
- 2초 목표, 메모리 색인의 확장 한계는 측정 전 가정
- 개발용 세트는 작성자가 예시를 본 뒤 썼으므로 실제 사용자 질문보다 쉬울 수 있음
- 보조 규칙의 효과는 개발용에서만 확인함 (R-11)

---

## 15. 남은 이슈

모든 항목은 troubleshooting.md 2장의 R 번호로 관리한다. 이 표는 구분별 요약이다.

| 구분 | 이슈 | 관련 |
|---|---|---|
| 평가 | 답 없는 질문에 답함 (near 50개 중 4개, D-42로 32개에서 줄임) | R-09 |
| 판정 | 범위 밖 질문의 되묻기에서 후보를 고르면 맞지 않는 답이 나감 (near 28개) | R-27 |
| 평가 | 규칙 효과는 개발용에서만 확인, 새 질문에서 확인 필요 | R-01, R-11 |
| 평가 | 독립 세트 없음(D-38), 임계값 여유 작음 | R-02, R-03 |
| 판정 | DOC 의도 정답 7건이 구절 점수 미달로 거절 (R-13 해결의 대가) | R-29 |
| 처리 | 고른 의도의 권한 밖 Q&A | R-16 |
| 평가 | 지연 측정 편차, 운영 장비 미측정 | R-05, R-34 |
| 판정 | D-53 뒤 되묻기 증가, 범위 밖도 되묻기로 감 | R-33 |
| 연동 | `compose.yaml`에 nlp 서비스 미등록 (클라우드 협의) | R-17 |
| 연동 | Spring과 API 규격 확인 (`clarify`, 요청 `intent`, 후보 권한 필터 포함) | R-08, Q-10, D-31 |
| 컨테이너 | 모델을 첫 기동 때 내려받음 (계획: 실행 중 다운로드 금지) | R-18 |
| 컨테이너 | Dockerfile healthcheck 없음, `/health`가 모델 로딩 여부를 알려 주지 않음 | R-19 |
| 컨테이너 | Docker 이미지 빌드 미확인 (`torch==2.15.0` CPU 휠 설치, `COPY config` 포함) | R-20 |
| 의존성 | 하위 의존성 미고정 (lock 파일 없음) | R-21 |
| 의존성 | `kiwipiepy_model` 라이선스 미확인, 전체 라이선스 목록 미생성 | R-22 |
| 처리 | 400자 초과 문단 미분할, 표·목록 PDF 줄 잇기 | R-23, R-06 |
| 처리 | Kiwi 인스턴스 하나를 질문 처리와 PDF 전처리가 함께 씀(`c541086`부터). 동시 사용 시 스레드 안전성 미확인 (색인 중 질문이 들어올 때 해당) | R-24 |
| 처리 | 전처리 전에 색인한 `NLP_DATA_DIR` 문서는 정리 전 텍스트 → 재색인 필요 | R-25 |
| 데이터 | 권한 차이 확인용 시험 문서 행 추가 | R-26 |
| 데이터 | `org_units.csv` `public=Y` 해석 확인 | R-28 |

---

## 16. 주차별 할 일

| 주차 | 기간 | WBS | 할 일 | 협업 |
|---|---|---|---|---|
| 1주차 | 11/2–11/8 | P1 마무리, P2 마무리 | compose `nlp` 서비스 정의 제안·반영 (볼륨 `/kb`·`/data`·`/models`, 포트 비공개)<br>모델 사전 다운로드 방식 결정·적용<br>Dockerfile healthcheck(`start_period`), `/health`에 모델 로딩 여부<br>Docker 빌드·기동 확인<br>하위 의존성 lock 파일<br>400자 초과 문단 문장 경계 분할<br>API 규격(6장) Spring 공유·확인 (Q-10) | 클라우드: compose·볼륨<br>백엔드: API 규격 |
| 2주차 | 11/9–11/15 | P3 마무리, P4 | 10-3 수동 확인 2건(QA-10b, 토요일 마감)을 실제 모델 평가에 포함, 토큰 401 테스트를 색인 API까지 확대<br>권한 시험 문서 행 추가 후 필터 확인<br>답 없는 세부 질문을 담당자 확인 후 Q&A 등록 (R-09)<br>~~`eval/eval_answers.csv` 작성, Recall@5·MRR 측정~~ (11/04 완료, R-04), τ_doc 결정 (R-29) | 백엔드: 시험 문서 |
| 3주차 | 11/16–11/22 | P4 보고(11/18), P5 시작 | KURE-v1·bge-m3 비교 (R-07)<br>같은 조건 지연 반복 측정 (R-05)<br>원본 73문항으로 확인, 평가 결과 보고서 제출<br>Spring 연동 시험 (문서 업로드→색인→질문→답, 권한 목록 전달) | 백엔드: 연동 시험 |
| 4주차 | 11/23–11/27 | P5 마감(11/24), 예비 | 컨테이너에서 `pip-licenses` 목록 생성, `kiwipiepy_model` 라이선스 확인<br>README NLP 부분 마무리 (AI 활용 기록, 남은 이슈)<br>관리자 매뉴얼 문서·Q&A 관리 부분<br>통합 시나리오(user13, 문서 보관 후 재질문) 확인<br>버그 수정, 시연 준비 | 전체 |

- R-13은 11/03 해결. 그 대가인 R-29 결정은 11/18 보고 전에 끝낸다. 전체 순서는 [architecture.md](architecture.md) 8절
- pgvector는 쓰지 않음. `nlp` 스키마 저장 전환은 권한 PR 병합 후 진행 (D-36)

---

## 참고문헌

1. G. V. Cormack, C. L. A. Clarke, S. Büttcher, Reciprocal Rank Fusion Outperforms Condorcet and Individual Rank Learning Methods, Proceedings of the 32nd International ACM SIGIR Conference, 2009, pp. 758–759. https://doi.org/10.1145/1571941.1572114
2. S. Robertson, H. Zaragoza, The Probabilistic Relevance Framework: BM25 and Beyond, Foundations and Trends in Information Retrieval, 3(4), 2009, pp. 333–389. https://doi.org/10.1561/1500000019
3. J. Chen 외, BGE M3-Embedding: Multi-Lingual, Multi-Functionality, Multi-Granularity Text Embeddings Through Self-Knowledge Distillation, arXiv, 2024. https://arxiv.org/abs/2402.03216
4. pgvector, pgvector: Open-source vector similarity search for Postgres (README), GitHub. https://github.com/pgvector/pgvector
5. dragonkue, BGE-m3-ko Model Card, Hugging Face. https://huggingface.co/dragonkue/BGE-m3-ko
