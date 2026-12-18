"""NLP 내부 서비스. Spring 백엔드만 호출한다(서비스 토큰 필요)."""
import csv
import io
import json
import logging
import os
import secrets
import shutil
import threading
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Literal

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, UploadFile
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field
from pypdf.errors import PyPdfError
from starlette.exceptions import HTTPException as StarletteHTTPException

from .engine import Engine, mask_pii
from .kb import pdf_pages, read_csv, split_page, write_csv

log = logging.getLogger("nlp")

SERVICE_TOKEN = os.environ.get("NLP_SERVICE_TOKEN", "")
KB_DIR = Path(os.environ.get("NLP_KB_DIR", "../seed/dummy-pack/07_물어보기"))
DATA_DIR = Path(os.environ.get("NLP_DATA_DIR", "./data"))
SEED_DOCS_DIR = os.environ.get("NLP_SEED_DOCS_DIR", "")  # 개발용. 운영에서는 비워 둔다
EMBEDDING_MODEL = os.environ.get("EMBEDDING_MODEL", "dragonkue/multilingual-e5-small-ko-v2")  # D-53
# 모델이 갱신되면 점수가 달라지므로 커밋 해시로 고정한다. 모델을 바꾸면 이 값도 함께 바꾼다 (D-35)
EMBEDDING_REVISION = os.environ.get("EMBEDDING_REVISION", "fcfc26bf355882620c48df58be112275bd756f50")
EMBEDDING_PREFIX = os.environ.get("EMBEDDING_PREFIX", "query: ")  # e5 계열 입력 앞말. BGE 계열은 빈 값
# 판정 기준 (D-69, D-70). 근거 점수 = w × 판정 점수 + (1 − w) × 검색 코사인. 최고점이 즉답 기준 이상이면 즉답,
# 되묻기 기준 이상인 근거가 있으면 되묻는다. w와 두 기준은 개발용 128건과 범위 밖 두 세트로 함께 고른 값이라 같이 바꾼다
ASK_JUDGE_WEIGHT = float(os.environ.get("ASK_JUDGE_WEIGHT", "0.2"))
ASK_CANDIDATES = int(os.environ.get("ASK_CANDIDATES", "3"))
# 문맥 후속 질문 (D-72, 기본 켬). 1이면 대화별 직전 질문을 메모리에 두고, 지금 질문이 불확실할 때 "직전 + 지금"으로 다시 찾아 되묻는다
ASK_CONTEXT = os.environ.get("ASK_CONTEXT", "1") == "1"
# 의도 정의 파일. 업무 낱말이 들어 있어 지식 폴더에 둔다. 있으면 켜고, 비우면 끈다 (D-58, D-63, D-67). 의도 순위에만 쓴다
_KB_RULES = KB_DIR / "intent_definitions.yaml"
ASK_RULES_FILE = os.environ.get("ASK_RULES_FILE", str(_KB_RULES) if _KB_RULES.exists() else "")
# 근거별 예상 질문 (doc2query, D-74). 근거 id마다 직원이 물을 법한 질문. 검색 코사인을 원문과 예상 질문 중 가까운 값으로 매긴다.
# 지식 폴더에 있으면 켜고, 비우면 끈다. 운영에서는 Q&A 유사 질문을 Spring이 PUT /v1/kb로 보낸다(11-13 합의, 계약 초안)
_KB_EXPANSIONS = KB_DIR / "expected_questions.csv"
ASK_EXPANSIONS_FILE = os.environ.get("ASK_EXPANSIONS_FILE", str(_KB_EXPANSIONS) if _KB_EXPANSIONS.exists() else "")
# 즉답·되묻기 기준. 예상 질문을 켜고 고른 값(D-74)과 끄고 고른 값(D-71)이 달라, 지정하지 않으면 켬·끔에 맞춰 고른다.
# 파일이 없는 지식 폴더로 띄워도 켠 상태의 기준값으로 돌지 않게 한다
def ask_thresholds(expansions: bool) -> tuple[float, float]:
    """(즉답, 되묻기) 기준. 환경변수로 주지 않으면 예상 질문 켬·끔에 맞춘 값. 평가 스크립트도 같은 규칙을 쓴다"""
    return (float(os.environ.get("ASK_CONFIDENCE_THRESHOLD", "0.76" if expansions else "0.64")),
            float(os.environ.get("ASK_CLARIFY_THRESHOLD", "0.52" if expansions else "0.44")))


ASK_THRESHOLD, ASK_CLARIFY_THRESHOLD = ask_thresholds(bool(ASK_EXPANSIONS_FILE))
# 근거 판정 모델. 비우면 검색 코사인을 판정 점수로 쓴다(그때는 기준값도 코사인 기준으로 바꾼다). 커밋 해시로 고정한다
ANSWER_RERANKER = os.environ.get("ANSWER_RERANKER", "cross-encoder/mmarco-mMiniLMv2-L12-H384-v1")  # D-53
ANSWER_RERANKER_REVISION = os.environ.get("ANSWER_RERANKER_REVISION", "1427fd652930e4ba29e8149678df786c240d8825")
SEARCH_MAX_LIMIT = 50  # 문서 구절 검색(/v1/search) 한 번에 주는 구절 수 상한

# 관리자 평가 화면(F21). 한 번에 재는 질문 수 상한. 요청 하나가 Spring 문서용 응답 제한 시간(기본 60초) 안에 끝나게 둔다
EVAL_MAX_ROWS = 200
EVAL_MAX_CHARS = 200_000
EVAL_NO_INTENT = {"답 없음", "개인정보 경고"}  # 정답 의도가 없는 문항. run_eval과 같은 표기


def load_embedder(name: str, revision: str | None = None, prefix: str = ""):
    """prefix는 e5 계열처럼 입력 앞에 붙일 말을 요구하는 모델용이다(예: "query: "). 질문·예시·구절에 모두 붙인다."""
    from sentence_transformers import SentenceTransformer
    model = SentenceTransformer(name, revision=revision, device="cpu")
    return lambda texts: model.encode([prefix + t for t in texts], normalize_embeddings=True, batch_size=16)


def load_reranker(name: str, revision: str | None = None):
    from sentence_transformers import CrossEncoder
    import torch
    # 모델마다 원점수(logit)를 내거나 시그모이드를 거친 값을 낸다. 기준값 뜻이 같도록 항상 시그모이드로 0~1을 맞춘다 (D-53)
    model = CrossEncoder(name, revision=revision, device="cpu", max_length=512, activation_fn=torch.nn.Sigmoid())
    return lambda pairs: model.predict(pairs, batch_size=16)


def _doc_file(doc_id: str) -> Path:
    return DATA_DIR / "docs" / f"{doc_id.encode().hex()}.json"


def saved_kb() -> tuple[int | None, Path]:
    """PUT /v1/kb로 마지막에 받은 지식의 판 번호와 위치. 받은 적이 없으면 시드 지식(NLP_KB_DIR)."""
    pointer = DATA_DIR / "kb" / "current.json"
    if not pointer.exists():
        return None, KB_DIR
    cur = json.loads(pointer.read_text(encoding="utf-8"))
    return cur["revision"], DATA_DIR / "kb" / cur["dir"]


def kb_problems(intents: list[dict], examples: list[dict], qa: list[dict]) -> list[dict]:
    """엔진을 만들기 전에 서로 가리키는 키가 맞는지 본다. 키 이름은 업무 식별자라 메시지에 넣는다."""
    out = []
    keys, qa_keys = [i["intent_key"] for i in intents], [q["qa_key"] for q in qa]
    for name, ks in (("intents", keys), ("qa", qa_keys)):
        if dup := sorted({k for k in ks if ks.count(k) > 1}):
            out.append({"field": name, "message": f"키가 중복됩니다: {', '.join(dup)}"})
    if bad := sorted({e["intent_key"] for e in examples} - set(keys)):
        out.append({"field": "examples", "message": f"없는 의도를 가리킵니다: {', '.join(bad)}"})
    if bad := sorted(i["target"] for i in intents if i["target_type"] == "QA" and i["target"] not in qa_keys):
        out.append({"field": "intents", "message": f"없는 Q&A를 가리킵니다: {', '.join(bad)}"})
    if qa and not any(i["target_type"] == "QA" for i in intents):  # Q&A를 붙일 의도가 하나는 있어야 한다
        out.append({"field": "intents", "message": "Q&A 의도가 없습니다"})
    return out


def seed_docs(engine: Engine, docs_dir: Path):
    """더미팩 documents.csv의 PDF를 제목을 doc_id로 삼아 색인한다(개발·평가용)."""
    for row in read_csv(docs_dir / "documents.csv"):
        if row["file"]:
            engine.index(row["title"], row["title"], pdf_pages(docs_dir / row["file"]))


def error(status: int, code: str, message: str, field_errors: list[dict] | None = None) -> JSONResponse:
    """오류 본문은 Spring 형식에 맞춘다 (D-46). 특정 입력 항목과 관계없으면 fieldErrors는 []."""
    return JSONResponse(status_code=status,
                        content={"code": code, "message": message, "fieldErrors": field_errors or []})


# 응답의 안내 문구 (D-66). 답 문장이 아니라 고정 안내라 NLP가 문장을 만들지 않는다는 원칙(D-07)과 부딪히지 않는다
GUIDES = {"more": "자세한 내용은 담당자에게 문의해 주세요.",
          "rephrase": "찾으시는 답을 찾지 못했어요. 다시 말씀해 주세요.",
          "contact": "답을 찾지 못했어요. 담당자에게 문의해 주세요."}
CONVERSATION_TTL = 1800  # 초. 이만큼 질문이 없으면 그 대화의 답 없음 횟수를 버린다
CONVERSATION_MAX_ENTRIES = 2000  # 메모리 상한. 초과하면 가장 오래된 대화를 버린다
DOC_ID_MAX_LEN = 128  # POST /v1/index doc_id 최대 길이
MAX_PDF_BYTES = int(os.environ.get("NLP_MAX_PDF_BYTES", str(10 * 1024 * 1024)))  # 업로드 PDF 최대 크기(기본 10MB)

HTTP_ERRORS = {401: ("NLP_UNAUTHORIZED", "서비스 토큰이 올바르지 않습니다."),
               404: ("NOT_FOUND", "대상을 찾을 수 없습니다.")}
FIELD_MESSAGES = {"query": "질문은 공백이 아닌 1자 이상 500자 이하여야 합니다."}


def create_app(engine: Engine | None = None) -> FastAPI:
    if not SERVICE_TOKEN:
        raise RuntimeError("NLP_SERVICE_TOKEN이 비어 있습니다")
    logging.basicConfig(level=logging.INFO)  # uvicorn은 이 로거를 설정하지 않아 없으면 info가 나가지 않는다

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        nonlocal engine
        if engine is None:
            app.state.kb_revision, kb_dir = saved_kb()
            engine = Engine(load_embedder(EMBEDDING_MODEL, EMBEDDING_REVISION, EMBEDDING_PREFIX), kb_dir,
                            ASK_THRESHOLD, ASK_CLARIFY_THRESHOLD, ASK_CANDIDATES,
                            model=f"{EMBEDDING_MODEL}@{EMBEDDING_REVISION}|{EMBEDDING_PREFIX}",  # 앞말도 점수를 바꾸므로 지문에 넣는다
                            rules_file=Path(ASK_RULES_FILE) if ASK_RULES_FILE else None,
                            expansions_file=Path(ASK_EXPANSIONS_FILE) if ASK_EXPANSIONS_FILE else None,
                            judge=load_reranker(ANSWER_RERANKER, ANSWER_RERANKER_REVISION) if ANSWER_RERANKER else None,
                            judge_name=f"{ANSWER_RERANKER}@{ANSWER_RERANKER_REVISION}", judge_weight=ASK_JUDGE_WEIGHT)
            for f in sorted((DATA_DIR / "docs").glob("*.json")):
                d = json.loads(f.read_text(encoding="utf-8"))
                engine.index(d["doc_id"], d["title"], d["pages"])
            if SEED_DOCS_DIR:
                seed_docs(engine, Path(SEED_DOCS_DIR))
        app.state.engine = engine
        log.info("config_fingerprint=%s kb_revision=%s", engine.fingerprint, app.state.kb_revision)
        yield

    def check_token(x_service_token: str = Header(default="")):
        if not secrets.compare_digest(x_service_token, SERVICE_TOKEN):
            raise HTTPException(status_code=401)

    # 문서 화면은 관리자만 연다(명세 인수 조건). 화면은 끄고 스키마는 app.openapi()로 파일로 뽑는다 (README "API")
    app = FastAPI(title="automation-portal NLP", lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    app.state.kb_revision = None  # 엔진을 넘겨받은 경우(테스트)는 시드 지식
    write_lock = threading.Lock()  # 지식 교체와 문서 색인·삭제가 섞이지 않게 한 번에 하나씩
    # 대화별 연속 답 없음 횟수와 마지막 시각. 질문 내용은 저장하지 않는다 (D-66)
    # ponytail: 메모리에만 둔다. 재시작하면 횟수가 0부터, 프로세스를 여럿 띄우면 DB(nlp 스키마)로 옮긴다
    misses: dict[str, tuple[int, float]] = {}
    # 대화별 직전 질문 원문, 그 질문만의 최고점, 시각 (D-72). ASK_CONTEXT를 켰을 때만 쓰고, 개인정보 경고면 지운다. 로그에 남기지 않는다
    last: dict[str, tuple[str, float, float]] = {}
    misses_lock = threading.Lock()

    def _put_bounded(store: dict, key: str, value: tuple) -> None:
        store.pop(key, None)
        store[key] = value
        limit = max(CONVERSATION_MAX_ENTRIES, 0)
        while len(store) > limit:
            store.pop(next(iter(store)))

    def guide(conversation_id: str | None, status: str) -> dict | None:
        """첫 답 없음은 다시 말해 달라, 연속 두 번째부터 담당자 안내. 답하면 횟수를 지운다.
        되묻기·개인정보 경고는 횟수에 넣지 않는다. 대화 id가 없으면 매번 첫 답 없음으로 본다."""
        if status not in ("answered", "no_answer"):
            return None
        now = time.monotonic()
        with misses_lock:
            for k in [k for k, (_, t) in misses.items() if now - t > CONVERSATION_TTL]:
                del misses[k]
            if status == "answered":
                misses.pop(conversation_id, None)
                kind = "more"
            else:
                n = misses.get(conversation_id, (0, 0))[0] + 1 if conversation_id else 1
                if conversation_id:
                    _put_bounded(misses, conversation_id, (n, now))
                kind = "rephrase" if n == 1 else "contact"
        return {"kind": kind, "text": GUIDES[kind]}

    @app.exception_handler(StarletteHTTPException)
    async def http_error(request, exc: StarletteHTTPException):
        code, message = HTTP_ERRORS.get(exc.status_code, ("HTTP_ERROR", "요청을 처리할 수 없습니다."))
        return error(exc.status_code, code, message)

    @app.exception_handler(RequestValidationError)
    async def validation_error(request, exc: RequestValidationError):
        # loc는 ("body", "query")처럼 온다. 입력값은 개인정보가 섞일 수 있어 돌려주지 않는다
        fields = dict.fromkeys(str(e["loc"][-1]) for e in exc.errors() if len(e["loc"]) > 1)
        return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                     [{"field": f, "message": FIELD_MESSAGES.get(f, "값의 형식이 올바르지 않습니다.")}
                      for f in fields])

    @app.exception_handler(Exception)
    async def unhandled_error(request, exc: Exception):
        log.exception("unhandled error path=%s", request.url.path)
        return error(500, "INTERNAL_ERROR", "서버 오류가 발생했습니다.")

    class AskRequest(BaseModel):
        query: str = Field(min_length=1, max_length=500)
        allowed_doc_ids: list[str] = []
        allowed_qa_keys: list[str] = []
        conversation_id: str | None = Field(default=None, min_length=1, max_length=100)
        none_selected: bool = False  # 되묻기 후보에서 "해당 없음"을 골랐다
        candidate_selected: bool = False  # 되묻기 후보를 골라 답을 봤다. 연속 답 없음 횟수를 지운다

    @app.get("/health")
    def health():
        return {"status": "ok", "config_fingerprint": app.state.engine.fingerprint,
                "kb_revision": app.state.kb_revision}

    @app.post("/v1/ask", dependencies=[Depends(check_token)])
    def ask(req: AskRequest):
        t0 = time.perf_counter()
        if not req.query.strip():  # 공백만 있으면 가장 가까운 근거가 후보로 나간다. Spring도 막지만 여기서도 거른다
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "query", "message": FIELD_MESSAGES["query"]}])
        if req.none_selected and req.candidate_selected:
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "candidate_selected", "message": "none_selected와 함께 쓸 수 없습니다."}])
        cid = req.conversation_id if ASK_CONTEXT else None
        prev = None
        if cid:
            with misses_lock:  # 읽어 둔 값으로 판정하고 끝에서 덮어쓴다. 같은 대화가 동시에 오면 나중에 끝난 쪽이 남는다
                now = time.monotonic()
                for k in [k for k, (*_, t) in last.items() if now - t > CONVERSATION_TTL]:
                    del last[k]
                prev = last[cid][:2] if cid in last else None
        if req.none_selected or req.candidate_selected:  # 답을 찾지 않는다. 고른 결과만 센다
            res = {"status": "answered" if req.candidate_selected else "no_answer", "intent": None,
                   "confidence": None, "answer": None, "candidates": [], "intents": [],
                   "masked_query": mask_pii(req.query), "context_used": False}
        else:
            res = app.state.engine.ask(req.query, req.allowed_doc_ids, req.allowed_qa_keys, previous=prev)
        top = res.pop("_top", 0.0)  # 응답의 confidence는 반올림값이라 비교에 쓰지 않는다
        # 후보 선택 알림은 검색하지 않았으니 기억을 바꾸지 않는다. 점수가 없고 개인정보 경고도 거치지 않는다
        if cid and not (req.none_selected or req.candidate_selected):
            with misses_lock:
                if res["status"] == "pii_warning":
                    last.pop(cid, None)
                else:  # 이어 붙인 문장이 아니라 지금 질문 원문만 기억한다
                    _put_bounded(last, cid, (req.query, top, time.monotonic()))
        res["guide"] = guide(req.conversation_id, res["status"])
        # 질문 원문은 개인정보가 섞일 수 있어 기록하지 않는다. 직전 질문도 마찬가지로 쓰였는지만 남긴다
        log.info("ask status=%s intent=%s context=%s ms=%.0f", res["status"], res["intent"], res["context_used"],
                 (time.perf_counter() - t0) * 1000)
        return res

    class SearchRequest(BaseModel):
        query: str = Field(min_length=1, max_length=500)
        allowed_doc_ids: list[str] = []
        limit: int = Field(default=10, ge=1, le=SEARCH_MAX_LIMIT)
        offset: int = Field(default=0, ge=0)

    @app.post("/v1/search", dependencies=[Depends(check_token)])
    def search(req: SearchRequest):
        """문서 구절 검색. 질문에 답하지 않고 허용 문서의 구절을 점수 순으로 준다. 기준값으로 자르지 않는다."""
        if not req.query.strip():
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "query", "message": FIELD_MESSAGES["query"]}])
        results, has_more, indexed = app.state.engine.search(req.query, req.allowed_doc_ids, req.limit, req.offset)
        # 허용 목록에 있지만 색인이 없는 문서. 요청 순서대로, 중복 없이
        not_indexed = list(dict.fromkeys(d for d in req.allowed_doc_ids if d not in indexed))
        # 검색어는 개인정보가 섞일 수 있어 기록하지 않는다
        log.info("search results=%d has_more=%s not_indexed=%d", len(results), has_more, len(not_indexed))
        return {"results": results, "has_more": has_more, "not_indexed_doc_ids": not_indexed}

    @app.post("/v1/index", dependencies=[Depends(check_token)])
    def index(doc_id: str = Form(), title: str = Form(), file: UploadFile = File()):
        if not doc_id.strip() or len(doc_id) > DOC_ID_MAX_LEN:
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "doc_id",
                           "message": f"doc_id는 공백이 아닌 1자 이상 {DOC_ID_MAX_LEN}자 이하여야 합니다."}])
        buf = io.BytesIO()
        read_bytes = 0
        limit = MAX_PDF_BYTES
        while chunk := file.file.read(min(64 * 1024, limit - read_bytes + 1)):
            read_bytes += len(chunk)
            if read_bytes > limit:
                return error(413, "PAYLOAD_TOO_LARGE", "파일 크기가 제한을 초과했습니다.",
                             [{"field": "file", "message": f"최대 {limit}바이트까지 업로드할 수 있습니다."}])
            buf.write(chunk)
        buf.seek(0)
        try:
            pages = pdf_pages(buf)
        except PyPdfError:  # PDF가 아닌 파일, 빈 파일, 깨진 PDF. 기존 색인은 그대로 둔다
            return error(422, "INVALID_FILE", "PDF 파일을 읽을 수 없습니다.",
                         [{"field": "file", "message": "PDF 아님"}])
        if not any(split_page(p) for p in pages):  # 스캔 PDF 등. 기존 색인은 그대로 둔다 (R-15, 명세 Q6)
            return error(422, "NO_TEXT", "문서에서 텍스트를 찾을 수 없습니다.",
                         [{"field": "file", "message": "텍스트 없음"}])
        path = _doc_file(doc_id)
        path.parent.mkdir(parents=True, exist_ok=True)
        with write_lock:
            path.write_text(json.dumps({"doc_id": doc_id, "title": title, "pages": pages},
                                       ensure_ascii=False), encoding="utf-8")
            chunks = app.state.engine.index(doc_id, title, pages)
        return {"doc_id": doc_id, "pages": len(pages), "chunks": chunks}

    @app.delete("/v1/index/{doc_id}", dependencies=[Depends(check_token)])
    def delete(doc_id: str):
        with write_lock:
            _doc_file(doc_id).unlink(missing_ok=True)
            found = app.state.engine.delete(doc_id)
        if not found:
            raise HTTPException(status_code=404)
        return {"doc_id": doc_id, "deleted": True}

    eval_lock = threading.Lock()

    class EvalRequest(BaseModel):
        csv: str = Field(min_length=1, max_length=EVAL_MAX_CHARS)

    @app.post("/v1/eval", dependencies=[Depends(check_token)])
    def evaluate(req: EvalRequest):
        """관리자 평가 화면용. `question,intent` CSV(run_eval의 운영 측 형식)를 현재 지식 전체로 묻고 상위 3개 포함률을 잰다.
        기억(문맥)과 안내 횟수는 건드리지 않는다. 기준값은 바꾸지 않고, 화면이 기준값을 바꿔 볼 수 있게 원점수를 준다."""
        try:
            rows = list(csv.DictReader(io.StringIO(req.csv.lstrip("\ufeff"))))
        except csv.Error:  # 한 칸이 csv 기본 한도(131072자)를 넘는 경우 등. 500으로 새지 않게 입력 오류로 돌려준다
            rows = []
        if not rows or "question" not in rows[0] or not ({"intent", "expected_intent"} & rows[0].keys()):
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "csv", "message": "question, intent 열이 있는 CSV여야 합니다."}])
        rows = [r for r in rows if (r.get("question") or "").strip()]
        if not rows or len(rows) > EVAL_MAX_ROWS:
            return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.",
                         [{"field": "csv", "message": f"질문은 1~{EVAL_MAX_ROWS}건이어야 합니다."}])
        # 200건이면 수십 초 걸린다. Spring이 시간 초과로 끊은 뒤 다시 보내도 겹쳐 돌지 않게 한 번에 하나만 잰다.
        # 겹치면 직원 질문(/v1/ask)이 느려진다
        if not eval_lock.acquire(blocking=False):
            return error(503, "EVAL_BUSY", "다른 평가가 진행 중입니다. 잠시 후 다시 시도해 주세요.")
        try:
            return run_eval(rows)
        finally:
            eval_lock.release()

    def run_eval(rows: list[dict]) -> dict:
        engine = app.state.engine  # 평가 중 지식이 바뀌어도 한 엔진으로 끝까지 잰다
        # D-04 예외: 관리자 평가는 지식 전체의 의도 순위를 잰다(run_eval과 같은 조건). 응답에는 의도 키·가린 질문·점수만 있고
        # 답변·구절은 없어 권한 밖 내용이 나가지 않는다. Spring이 관리자만 호출하게 막는다
        allowed, allowed_qa = list(engine.docs), list(engine.qa)
        out = []
        for r in rows:
            expected = (r.get("intent") or r.get("expected_intent") or "").strip()
            # ASK_CANDIDATES(운영 후보 개수)와 관계없이 실제 상위 3개 의도로 잰다
            res = engine.ask(r["question"], allowed, allowed_qa, intent_count=3)
            top3 = [i["intent"] for i in res["intents"]]
            # top_score는 반올림하지 않는다. 화면이 기준값을 바꿔 다시 판정할 때 원점수로 비교해야 한다.
            # 근거가 하나도 없으면(confidence 없음) 기준값과 관계없이 답 없음이라 null로 준다. 0.0이면 기준 0에서 즉답으로 보인다
            top = res.get("_top") if res["confidence"] is not None else None
            out.append({"masked_query": res["masked_query"], "expected": expected, "top3": top3,
                        "hit": expected in top3, "status": res["status"], "top_score": top})
        scored = [o for o in out if o["expected"] and o["expected"] not in EVAL_NO_INTENT]
        log.info("eval rows=%d scored=%d", len(out), len(scored))
        return {"answer_threshold": engine.threshold, "clarify_threshold": engine.clarify_threshold,
                "scored": len(scored), "hits": sum(o["hit"] for o in scored),
                "unknown_intents": sorted({o["expected"] for o in scored} - set(engine.intents)), "rows": out}

    class KbIntent(BaseModel):
        intent_key: str = Field(min_length=1)
        name: str
        business: str = ""  # 전체 공통은 빈 문자열
        target_type: Literal["QA", "DOC", "SCREEN"]
        target: str

    class KbExample(BaseModel):
        intent_key: str
        example: str = Field(min_length=1)

    class KbQa(BaseModel):
        qa_key: str = Field(min_length=1)
        business: str = ""
        question: str = Field(min_length=1)
        answer: str
        source_doc: str = ""
        source_page: int | None = None

    class KbRequest(BaseModel):
        revision: int = Field(ge=1)
        intents: list[KbIntent] = Field(min_length=1)
        examples: list[KbExample] = Field(min_length=1)
        qa: list[KbQa] = []

    @app.put("/v1/kb", dependencies=[Depends(check_token)])
    def put_kb(req: KbRequest):
        """지식 전체를 교체한다. 새 엔진을 다 만든 뒤 바꿔 끼우므로 그동안 질문은 이전 지식으로 답한다."""
        kb = req.model_dump()
        def done(engine):
            return {"revision": app.state.kb_revision, "intents": len(engine.intents),
                    "qa": len(engine.qa), "config_fingerprint": engine.fingerprint}
        with write_lock:
            cur = app.state.kb_revision
            if req.revision == cur:  # 같은 판을 다시 보내면(재시도) 다시 만들지 않는다
                return done(app.state.engine)
            if cur is not None and req.revision < cur:
                return error(409, "STALE_REVISION", "이미 더 새로운 지식이 반영되어 있습니다.",
                             [{"field": "revision", "message": f"현재 판은 {cur}입니다"}])
            if problems := kb_problems(kb["intents"], kb["examples"], kb["qa"]):
                return error(400, "VALIDATION_ERROR", "입력값을 확인해 주세요.", problems)
            store = DATA_DIR / "kb"
            target = store / f"r{req.revision}"
            shutil.rmtree(target, ignore_errors=True)
            target.mkdir(parents=True)
            write_csv(target / "intents.csv", list(KbIntent.model_fields), kb["intents"])
            write_csv(target / "intent_examples.csv", list(KbExample.model_fields), kb["examples"])
            write_csv(target / "qa.csv", list(KbQa.model_fields), kb["qa"])
            try:
                engine = app.state.engine.with_kb(target)
            except Exception:  # 이전 지식은 그대로 둔다. Spring은 같은 판으로 다시 보낸다
                log.exception("kb build failed revision=%s", req.revision)
                shutil.rmtree(target, ignore_errors=True)
                return error(500, "KB_BUILD_FAILED", "지식을 반영하지 못했습니다. 이전 지식으로 답합니다.")
            # 재시작해도 이 판으로 뜨도록 가리키는 파일을 한 번에 바꾼다
            tmp = store / "current.json.tmp"
            tmp.write_text(json.dumps({"revision": req.revision, "dir": target.name}), encoding="utf-8")
            os.replace(tmp, store / "current.json")
            app.state.engine, app.state.kb_revision = engine, req.revision
            for old in store.glob("r*"):
                if old != target:
                    shutil.rmtree(old, ignore_errors=True)
            # 잠금 안에서 응답을 만들어야 판 번호와 건수·지문이 같은 판에서 나온다
            log.info("kb replaced revision=%s intents=%d qa=%d", req.revision, len(engine.intents), len(engine.qa))
            return done(engine)

    return app
