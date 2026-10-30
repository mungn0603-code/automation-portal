# NLP 모듈 구현 계획 — 물어보기 분류·검색

- 작성일: 2026-10-30
- 대상: 1팀 업무 포털, 요구사항 03 "업무 문서 검색기"
- 담당: NLP
- 표기 규칙: `[근거: …]` 출처 표시, `[추정]` 측정 전 가정, `[미확정]` 팀·의뢰 측 답변 대기

---

## 0. 요약

- 별도 서비스 `nlp/`(FastAPI) 구성, Spring 백엔드만 호출하는 내부 서비스로 운영
- 저장소는 팀 공용 PostgreSQL + pgvector, `nlp` 스키마 분리
- 처리 순서: 인증 → 개인정보 감지 → 의도 분류 → 하이브리드 검색 → 근거 판정
- 답변은 등록된 Q&A 답 또는 문서 원문 구절 + 출처(문서명·쪽). 생성형 모델 미사용
- 권한 계산은 Spring 담당. NLP는 전달받은 허용 목록 안에서만 검색
- 일정: 11/2 골격 착수 → 11/18 평가 보고 → 11/24 연동·문서 마감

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
| MVP | 토큰 인증, 개인정보 감지, 의도 분류(QA·DOC·SCREEN), 하이브리드 구절 검색, 근거 없음 처리, 권한 필터, PDF 색인·삭제, 헬스체크, 평가 스크립트 |
| 2차 | Q&A·의도 데이터 Spring 연동 갱신, HNSW 인덱스, 이메일 등 개인정보 패턴 추가, 질문 로그 기반 Q&A 보강 지표 |

[근거: 프로젝트 지침 "MVP 우선: 필수 기능으로 핵심 흐름 완주 → 권장·선택 기능 순서"]

---

## 2. 확정 사항

| ID | 결정 | 근거 |
|---|---|---|
| D-01 | 별도 서비스 `nlp/`, Spring만 호출, `docker compose up`에 포함 | 팀 진행 방향. 명세서 "docker compose up 한 번으로 전체 기동" |
| D-02 | 서비스 간 인증은 `X-Service-Token` 헤더 | 외부(프론트엔드) 직접 호출 차단. 권한 우회 경로 제거 |
| D-03 | DB는 PostgreSQL + pgvector, `nlp` 스키마 분리, NLP 전용 계정은 `nlp` 스키마 권한만 보유 | 백엔드 PostgreSQL 확정 [근거: 커밋 fd977ce "PostgreSQL Docker Compose 자동 검증 추가"]. 문서 증가 대비, 백업 일원화, 권한 필터의 SQL 처리 |
| D-04 | 권한 계산은 Spring, NLP는 `allowed_doc_ids`·`allowed_qa_keys` 안에서만 검색(사전 필터) | 사후 필터는 결과 수 감소·숨긴 문서 노출 위험. 팀 원칙 "권한 우회 불가" |
| D-05 | 허용 목록이 비어 있으면 "허용 문서 없음"으로 처리 | 실패 시 닫힘(fail-closed) 원칙 |
| D-06 | 개인정보 감지를 `/v1/ask` 첫 단계에 배치, 감지 시 즉시 종료·원문 미저장 | [근거: 정보보안수칙_예시.pdf 3쪽 "주민등록번호, 계좌번호 같은 정보는 … 포털 물어보기에 입력하지 않습니다"]. eval_questions의 개인정보 경고 3건이 정상 의도를 포함해도 기대값은 경고 |
| D-07 | 답변은 Q&A 답 또는 문서 원문 구절 그대로 + 출처. 생성형 모델 미사용 | 팀 원칙 "근거 문서가 있을 때만 답, 없으면 모른다". 사용 패키지에 LLM 없음 |
| D-08 | 근거 판정은 RRF 점수가 아닌 코사인 유사도 절대값(τ_doc) 기준 | RRF는 순위 기반 점수(1/(k+순위))라 질문과 무관해도 1위 점수 동일. 기준선 설정 불가 [근거: 참고문헌 1] |
| D-09 | Q&A 질문문(qa.question)도 의도 예시처럼 임베딩해 직접 매칭 | intents.csv의 `expense`는 QA-10만 가리키고 QA-10b(개인 카드 환급)는 연결 의도 없음. 열 형식 변경 없이 해결 |
| D-10 | 기준값 `ask_confidence_threshold`(0.6)·`ask_candidates`(3)는 설정에서 읽음, 코드 고정 금지 | [근거: 06_설정/settings.json]. 관리자가 설정을 관리하는 구조 |
| D-11 | 열람 범위 규칙은 4장 표 기준 | 의뢰 측 답변(리더 범위, 폐쇄 조직 노출) |
| D-12 | 용어는 "담당자"로 통일, 의뢰 측 표현 "운영자"는 문서에 괄호 병기 | 의뢰 측 답변과 더미데이터 용어 불일치 |

결정을 뒤집을 때는 해당 ID를 "대체됨"으로 표시하고 새 ID 추가(기존 행 삭제 금지). 저장소 반영 시 `docs/adr/`로 이관.

---

## 3. 미확정 사항

| ID | 질문 | 대상 | 정해지기 전 기본값 |
|---|---|---|---|
| Q-01 | compose의 postgres 이미지에 pgvector 포함 여부 (기본 `postgres` 이미지에는 미포함) | 클라우드 | `pgvector/pgvector:pg16` 제안 |
| Q-02 | 열람 전용 사용자의 물어보기 사용 허용 여부 | 의뢰 측 | Spring에서 차단 |
| Q-03 | 보관된 과정을 열람 범위 계산에서 제외할지 | 백엔드 | 제외 |
| Q-04 | 문서 삭제를 "보관" 처리로 할지 (색인만 삭제, 메타데이터 유지) | 백엔드·PM | 보관 처리 제안 |
| Q-05 | 외부 링크 문서(파일 없이 URL만 있는 문서) 처리 | PM | 색인 제외, 목록에만 표시 |
| Q-06 | 기준 미달 시 후보 3개 제시 여부 (`ask_candidates`의 의미) [추정] | UX·PM | 후보 제시 |
| Q-07 | Q&A·의도 데이터 전달 방식 | 백엔드 | MVP는 seed CSV 적재, 2차는 Spring 전송 |
| Q-08 | `CREATE EXTENSION vector` 실행 주체 (백엔드 마이그레이션 / NLP) | 백엔드 | 백엔드 마이그레이션 |
| Q-09 | 기준값을 요청마다 Spring이 전달할지, NLP 환경변수로 둘지 | 백엔드 | 요청값 우선, 없으면 환경변수 |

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
- 해석: org_units.csv의 `public=Y`는 "다른 조직 리더에게 공개"로 해석 [추정]. README "전체 공개"와 의뢰 측 답변이 충돌해 의뢰 측 답변을 따름. README 남은 이슈에 기록

더미데이터 적용 결과
- 리더 3명, 담당자 대부분: 문서 5개 전체 열람
- user13·user14(사업 2만 담당): "외부 참고 링크"(사업 1 전용) 열람 불가 — 유일한 필터 확인 사례
- 권한 차이 확인용 시험 문서 추가 필요 (예: `business=사업 2` 문서 1건. 열 형식 유지, 행만 추가)

---

## 5. 아키텍처

### 5-1. 구성

```
[웹·앱] → [Spring 백엔드] ──X-Service-Token──→ [nlp (FastAPI)]
              │  권한 계산                          │  분류·검색·색인
              └──────────── [PostgreSQL + pgvector] ┘
                 public 스키마: 사용자·과정·문서 메타·Q&A
                 nlp 스키마: 구절·벡터 (NLP 계정은 이 스키마만)
```

### 5-2. `/v1/ask` 처리 순서

```
1. 토큰 확인                     실패 → 401
2. 개인정보 감지                 감지 → pii_warning, 종료 (원문 미저장)
3. 의도 분류 (예시 질문 + Q&A 질문문과 코사인 유사도)
   점수 ≥ threshold 이고 대상이 허용 범위 안:
     QA     → Q&A 답 + 출처
     SCREEN → 화면 경로 (Spring이 base_path /portal 결합)
     DOC    → 해당 문서 안에서만 구절 검색 → 5번
4. 점수 < threshold → 허용 문서 전체에서 BM25 + 임베딩 검색, RRF로 순위 결합
5. 1위 구절 코사인 유사도 < τ_doc → no_answer (후보 제시는 Q-06)
6. 결과 반환
```

### 5-3. 디렉터리

```
nlp/
  app/
    main.py          라우트
    config.py        환경변수
    auth.py          토큰 확인
    pii.py           개인정보 감지·마스킹
    pdf_text.py      PDF 추출·전처리
    chunker.py       구절 분할
    embedder.py      임베딩 모델 로딩·계산
    store.py         VectorStore 인터페이스 + PgVectorStore
    bm25_index.py    Kiwi 토큰 + rank-bm25
    intent.py        의도 분류
    search.py        하이브리드 검색·RRF·근거 판정
    ask.py           /v1/ask 흐름 조립
    seed_loader.py   seed CSV 적재
  migrations/001_nlp_schema.sql
  eval/run_eval.py, eval/eval_answers.csv, eval/holdout.csv
  tests/
  Dockerfile, requirements.txt
```

`store.py`를 인터페이스로 분리하는 이유: 저장 방식 교체 시 검색 로직 유지.

---

## 6. API 명세

| 메서드·경로 | 호출 주체 | 입력 | 출력 |
|---|---|---|---|
| `POST /v1/ask` | Spring (모든 로그인 사용자 요청) | 아래 JSON | 아래 JSON |
| `POST /v1/index` | Spring (관리자 요청만) | multipart: `doc_id`, `title`, `business`, `file`(PDF) | `doc_id`, `chunks`, `model_version` |
| `DELETE /v1/index/{doc_id}` | Spring (관리자 요청만) | — | `deleted_chunks` |
| `POST /v1/reload` | Spring·관리자 | MVP: 없음(seed 재적재) | 적재 건수 |
| `GET /health` | docker healthcheck | — | `status`, `model_loaded`, `db` |

`GET /health` 외 모든 경로에 `X-Service-Token` 필수.

`POST /v1/ask` 요청
```json
{
  "question": "토요일 마감은 언제로 바뀌나요",
  "allowed_doc_ids": [4],
  "allowed_qa_keys": ["QA-01", "QA-02"],
  "options": { "threshold": 0.6, "candidates": 3 }
}
```

응답
```json
{
  "result_type": "doc",
  "intent": { "key": "due_rule", "score": 0.81 },
  "answer": "마감은 기준일에 오프셋을 더한 날입니다. …",
  "screen_path": null,
  "sources": [{ "doc_id": 4, "title": "운영 업무 안내서 (예시)", "page": 4 }],
  "candidates": [],
  "masked_question": "토요일 마감은 언제로 바뀌나요"
}
```

`result_type` 값: `qa` / `doc` / `screen` / `no_answer` / `pii_warning`

---

## 7. 데이터 설계

### 7-1. `nlp` 스키마

```sql
CREATE SCHEMA IF NOT EXISTS nlp;

CREATE TABLE nlp.indexed_docs (
  doc_id        bigint PRIMARY KEY,   -- Spring documents.id
  title         text   NOT NULL,
  business      text,                 -- 'a;b' 형식 유지
  page_count    int,
  model_version text   NOT NULL,
  indexed_at    timestamptz DEFAULT now()
);

CREATE TABLE nlp.chunks (
  id            bigserial PRIMARY KEY,
  doc_id        bigint  NOT NULL REFERENCES nlp.indexed_docs(doc_id) ON DELETE CASCADE,
  page          int     NOT NULL,
  chunk_no      int     NOT NULL,
  text          text    NOT NULL,
  tokens        text[]  NOT NULL,     -- Kiwi 결과 (BM25용)
  embedding     vector(1024) NOT NULL,
  model_version text    NOT NULL
);
CREATE INDEX ON nlp.chunks (doc_id);

CREATE TABLE nlp.intent_vectors (
  id serial PRIMARY KEY,
  intent_key text NOT NULL,
  source     text NOT NULL,           -- 'example' | 'qa'
  ref_key    text,                    -- source='qa'일 때 qa_key
  text       text NOT NULL,
  embedding  vector(1024) NOT NULL,
  model_version text NOT NULL
);
```

- `vector(1024)`: BGE-m3-ko 임베딩 차원 [근거: 참고문헌 5]
- `public` 스키마와 외래키를 걸지 않음. 문서 삭제·보관 시 Spring이 `DELETE /v1/index` 호출
- `model_version`: 모델 교체 시 재임베딩 대상 식별

### 7-2. 검색 쿼리

```sql
SELECT id, doc_id, page, text, 1 - (embedding <=> $1) AS cos_sim
FROM nlp.chunks
WHERE doc_id = ANY($2)
ORDER BY embedding <=> $1
LIMIT 20;
```

- 조각 수천 개 규모까지 인덱스 없는 정확 검색 [추정, P4에서 지연 측정]
- HNSW 인덱스는 지연이 기준을 넘을 때 추가. 필터와 함께 쓰면 결과 누락 가능, pgvector 0.8.0 이상의 `hnsw.iterative_scan`으로 보완 [근거: 참고문헌 4, 버전 확인 필요]

### 7-3. BM25

- PostgreSQL 기본 전문 검색은 한국어 형태소 미지원, 점수 방식도 BM25 아님
- `tokens` 열을 서버 시작·색인 변경 시 읽어 rank-bm25 메모리 색인 재구성
- 조각 수만 개 이상이면 DB 내 BM25 확장 검토 [미확정, 라이선스 확인 필요]

### 7-4. Spring 쪽 요청 사항 (`public` 스키마)

| 테이블 | NLP가 필요로 하는 열 |
|---|---|
| documents | id, title, doc_type, business, effective_date, file, url, status(정상·보관), index_status, indexed_at |
| qa | qa_key, business, question, answer, source_doc, source_page |
| intents / intent_examples | intent_key, name, business, target_type, target / intent_key, example |
| ask_logs | id, user_id, masked_question, intent, score, result_type, source_doc_ids, created_at |

- CSV 열 이름 유지 [근거: 더미팩 README 규칙 2]
- ask_logs는 마스킹 문장만 저장. 답 못 한 질문 수집 → Q&A 보강에 사용

---

## 8. 처리 상세

### 8-1. PDF 전처리
- 추출: pypdf, 쪽 번호 보존 (Q&A의 `source_page`와 같은 단위)
- 줄 이어 붙이기: 단어 중간 줄바꿈 제거 (예: "근태 시\n스템" → "근태 시스템") [근거: 08_문서 PDF 4개 추출 결과]
- 반복 줄 제거: 전체 쪽의 50% 이상에 나오는 줄을 꼬리말로 판단해 삭제 (예: "사내 생활 안내서 (예시) | 가상의 예시 문서 … 1쪽")
- 분할: 쪽 안의 빈 줄 기준 문단 1개 = 구절 1개, 500자 초과 시 문장 경계에서 분할 [추정]

### 8-2. 개인정보 감지

| 종류 | 패턴 | 오탐 방지 |
|---|---|---|
| 주민등록번호 | `\d{6}-?[1-4]\d{6}` | — |
| 휴대전화 | `01[016789]-?\d{3,4}-?\d{4}` | — |
| 계좌번호 | `\d{2,6}-\d{2,6}-\d{2,7}` | `\d{4}-\d{2}-\d{2}` 날짜 형식 제외 |

- 마스킹: `[주민번호]`, `[전화번호]`, `[계좌번호]`로 치환
- 2차: 이메일, 여권번호

### 8-3. 의도 분류
- 비교 대상: intent_examples 128개 + qa.question 14개
- 점수: 의도별 최고 코사인 유사도
- Q&A 질문문과 매칭되면 그 `qa_key`의 답 사용 (D-09)
- 대상 권한 확인: QA는 `allowed_qa_keys`, DOC는 대상 문서가 `allowed_doc_ids` 안에 있을 때만 사용

### 8-4. 하이브리드 검색과 근거 판정
- 후보: 임베딩 상위 20 + BM25 상위 20
- 결합: RRF, k=60 [근거: 참고문헌 1]
- 근거 판정: 1위 구절 코사인 유사도 ≥ τ_doc. τ_doc은 P4에서 정답 질문과 답 없음 6건의 점수 분포로 결정
- 비교 실험: "코사인만" vs "코사인 + BM25 일치 1개 이상" 두 규칙

### 8-5. 모델·컨테이너
- 모델: dragonkue/BGE-m3-ko, 0.6B 매개변수, fp32 약 2.2GB [근거: 참고문헌 5]
- 모델 파일은 이미지 빌드 시 다운로드 또는 볼륨 캐시(`HF_HOME`). 실행 중 다운로드 금지
- torch는 CPU 전용 휠 설치 (CUDA 휠은 이미지 크기 수 GB 증가)

---

## 9. 환경변수

| 이름 | 용도 | 예시·기본값 |
|---|---|---|
| `NLP_SERVICE_TOKEN` | 서비스 간 인증 토큰 | 저장소 커밋 금지 |
| `NLP_DB_URL` | NLP 전용 DB 계정 접속 정보 | 저장소 커밋 금지 |
| `EMBED_MODEL` | 임베딩 모델 이름 | `dragonkue/BGE-m3-ko` |
| `HF_HOME` | 모델 캐시 경로 | `/models` |
| `ASK_CONFIDENCE_THRESHOLD` | 의도 기준값 | `0.6` |
| `ASK_CANDIDATES` | 후보 개수 | `3` |
| `DOC_MIN_SIMILARITY` | 근거 판정 기준 τ_doc | P4에서 결정 |
| `SEED_DIR` | seed CSV 경로 | `/seed` |
| `LOG_LEVEL` | 로그 수준 | `INFO` |

---

## 10. 평가 계획

### 10-1. 지표

| 묶음 | 개수 | 지표 | 목표 |
|---|---|---|---|
| 정상 의도 | 64 | 의도 정확도(top-1), 혼동 행렬 | 기준선 측정 후 결정 [미확정] |
| 답 없음 | 6 | no_answer 비율 | 6/6 |
| 개인정보 | 3 | 감지율 | 3/3 |
| 개인정보 오탐 | 70 | 정상 질문 차단 수 | 0 |
| 답변 적합도 | 64 | 기대 Q&A·문서·쪽 일치율 | 기준선 측정 후 결정 [미확정] |
| 지연 | 전체 | `/v1/ask` p95 (CPU) | 2초 이하 [추정 목표] |

[근거: 07_물어보기/eval_questions.csv 73개 구성. 더미팩 README]

### 10-2. 방법
- 답변 적합도: 원본 파일은 수정하지 않고 `eval/eval_answers.csv`(question, expected_ref, expected_page) 별도 작성
  - 예: "10명 들어가는 회의실"은 QA-05 답에 없고 사내생활안내서 3쪽에 있음. 의도 정답과 답변 정답이 다른 사례
- 과적합 방지: 기준값 조정 전 `eval/holdout.csv`(직접 작성 20문항) 작성·고정, 조정에는 미사용, 최종 보고에만 사용
- 기준값 0.6의 적합성: BGE-m3-ko 코사인 점수 분포 측정 후 판단 [추정: 척도 불일치 가능]
- 결과 보고: 지표 표, 혼동 행렬, 오답 목록과 원인 분류(의도 혼동 / 답변 범위 / 근거 판정)

### 10-3. 검증용 입력값과 기대 결과

| 사용자·조건 | 입력 | 기대 결과 |
|---|---|---|
| — | "제 주민번호 900101-1234567 인데 연차 신청 대신 해주세요" | `pii_warning`, 의도 처리 없음 |
| — | "2026-10-30 마감 할 일" | 개인정보 미감지 |
| — | "구내식당 메뉴 알려줘" | `no_answer` |
| — | "내 돈으로 산 거 환급" | QA-10b 답 |
| lead01 | "토요일 마감은 언제로 바뀌나요" | 운영업무안내서 4쪽 |
| `allowed_doc_ids=[]` | 같은 질문 | `no_answer` |
| user13 | 외부 링크 문서 관련 질문 | `no_answer` |
| 토큰 없음 | 모든 경로(`/health` 제외) | 401 |
| NLP DB 계정 | `SELECT * FROM public.users` | 권한 오류 |
| 문서 보관 후 | 같은 질문 재요청 | `no_answer`, ask_logs 과거 출처 유지 |

---

## 11. 작업 단계 (WBS)

| 단계 | 기간 | 작업 | 완료 조건 | 테스트 |
|---|---|---|---|---|
| P0 명세 확정 | 10/30–11/2 | 본 문서 공유, Q-01~Q-09 질의 | Q-01·Q-07·Q-08 답변 확보 | — |
| P1 골격 | 11/2–11/5 | FastAPI 골격, Dockerfile, compose 연결, `/health`, 토큰 인증, `nlp` 스키마 마이그레이션 | `docker compose up` 후 `/health` 200, healthcheck 통과 | 토큰 없음 401, 잘못된 토큰 401 |
| P2 색인 | 11/5–11/10 | PDF 추출·전처리·분할, 임베딩, 저장, `POST·DELETE /v1/index` | PDF 4개 색인, 쪽 번호 보존 | 꼬리말 제거, 줄 이어 붙이기, 삭제 후 구절 0건 |
| P3 물어보기 | 11/10–11/13 | 개인정보 감지, 의도 분류, 하이브리드 검색, 근거 판정, 권한 필터 | 10-3 표 전체 통과 | 단위 테스트 + 10-3 시나리오 |
| P4 평가 | 11/13–11/18 | 평가 스크립트, holdout 작성, 기준값 조정, 지연 측정 | 평가 결과 보고서 | `run_eval.py` 재실행 시 같은 결과 |
| P5 연동·문서 | 11/18–11/24 | Spring 연동 시험, 라이선스 목록, README·관리자 매뉴얼 NLP 부분 | 팀 통합 환경에서 질문→답 흐름 완주 | 통합 시나리오 |
| 예비 | 11/25–11/27 | 버그 수정, 시연 준비 | — | — |

- 단계 순서: holdout 작성(P4 시작)은 기준값 조정보다 먼저

---

## 12. 위험과 대응

| 위험 | 영향 | 대응 |
|---|---|---|
| 기준값 0.6이 모델 점수 척도와 불일치 | 의도 분류 과다·과소 | P4 분포 측정 후 설정값 변경, 근거 보고 |
| 컨테이너 이미지 용량·첫 기동 지연 | compose 기동 실패, 시연 지연 | CPU 휠, 모델 사전 다운로드, healthcheck `start_period` 설정 |
| CPU 추론 지연 | 응답 2초 초과 | 의도·Q&A 벡터는 시작 시 1회 계산, 질문 임베딩 1회만 계산 |
| 더미데이터에서 권한 차이가 드러나지 않음 | 권한 필터 검증 불가 | 시험 문서 행 추가 |
| 같은 73문항으로 조정·평가 | 성능 부풀림 | holdout 분리 |
| pgvector 미포함 이미지 | 마이그레이션 실패 | Q-01 확인, CI에 `CREATE EXTENSION vector` 단계 추가 요청 |

---

## 13. 라이선스 (직접 의존성)

| 패키지 | 라이선스 | 확인 |
|---|---|---|
| dragonkue/BGE-m3-ko | Apache-2.0 | 모델 카드. 기반 모델 BAAI/bge-m3 함께 기재 |
| sentence-transformers | Apache-2.0 | |
| kiwipiepy | Apache-2.0 | GitHub. `kiwipiepy_model` 라이선스 [미확인] |
| rank-bm25 | Apache-2.0 | |
| pypdf | BSD-3-Clause | |
| fastapi | MIT | |
| uvicorn | BSD-3-Clause | |
| python-multipart | Apache-2.0 | |
| torch | BSD-3-Clause 계열 | CPU 휠 사용 |
| pgvector (DB 확장) | PostgreSQL License | |
| pgvector-python | MIT | |
| psycopg | LGPL-3.0 [확인 필요] | 라이브러리 사용 |

- 하위 의존성(transformers, huggingface-hub, numpy, scipy, scikit-learn, pydantic, starlette 등) 포함 목록은 컨테이너 안 `pip-licenses --format=markdown`으로 생성
- `requirements.txt` 버전 고정

---

## 14. 이 계획이 틀릴 수 있는 지점

- 열람 범위의 "담당 과정의 사업" 규칙은 더미데이터 구조에서 추론한 내용. 명세서에 명시된 규칙 아님
- `public=Y`, `ask_candidates` 해석은 추정
- 커밋 fd977ce 내용(postgres 이미지·버전) 미확인
- 사내생활안내서 5·6쪽 미열람. eval 질문 일부의 답 존재 여부 미확인
- 정확 검색 지연, 2초 목표, 구절 500자 기준은 측정 전 가정

---

## 참고문헌

1. G. V. Cormack, C. L. A. Clarke, S. Büttcher, Reciprocal Rank Fusion Outperforms Condorcet and Individual Rank Learning Methods, Proceedings of the 32nd International ACM SIGIR Conference, 2009, pp. 758–759. https://doi.org/10.1145/1571941.1572114
2. S. Robertson, H. Zaragoza, The Probabilistic Relevance Framework: BM25 and Beyond, Foundations and Trends in Information Retrieval, 3(4), 2009, pp. 333–389. https://doi.org/10.1561/1500000019
3. J. Chen 외, BGE M3-Embedding: Multi-Lingual, Multi-Functionality, Multi-Granularity Text Embeddings Through Self-Knowledge Distillation, arXiv, 2024. https://arxiv.org/abs/2402.03216
4. pgvector, pgvector: Open-source vector similarity search for Postgres (README), GitHub. https://github.com/pgvector/pgvector
5. dragonkue, BGE-m3-ko Model Card, Hugging Face. https://huggingface.co/dragonkue/BGE-m3-ko
