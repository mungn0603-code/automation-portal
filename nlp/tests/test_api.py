"""API 동작 검사. 실제 임베딩 모델 대신 글자 2-gram 해시 벡터를 쓴다."""
import io
import os
import sys
import zlib
from pathlib import Path

import numpy as np
import pytest

os.environ["NLP_SERVICE_TOKEN"] = "test-token"

from fastapi.testclient import TestClient  # noqa: E402

from app import main  # noqa: E402
from app.engine import Engine, has_pii, mask_pii  # noqa: E402
from eval.run_eval import bin_labels, changes, confusions, histogram, judge, per_intent  # noqa: E402

PACK = Path(os.environ.get("DUMMY_PACK_DIR",
                           Path(__file__).resolve().parents[2] / "seed" / "dummy-pack"))
H = {"X-Service-Token": "test-token"}
SECURITY = "정보 보안 수칙 (예시)"


def bigram_embed(texts):
    out = np.zeros((len(texts), 512))
    for n, t in enumerate(texts):
        t = t.replace(" ", "")
        for a, b in zip(t, t[1:]):
            out[n, zlib.crc32((a + b).encode()) % 512] += 1  # hash()는 실행마다 달라 순위가 흔들린다
    return out / np.maximum(np.linalg.norm(out, axis=1, keepdims=True), 1e-9)


@pytest.fixture(scope="module")
def client(tmp_path_factory):
    main.DATA_DIR = tmp_path_factory.mktemp("data")
    engine = Engine(bigram_embed, PACK / "07_물어보기", threshold=0.5, doc_threshold=0.3)
    main.seed_docs(engine, PACK / "08_문서")
    with TestClient(main.create_app(engine)) as c:
        yield c


def everything(client):
    engine = client.app.state.engine
    return {"allowed_doc_ids": list(engine.docs), "allowed_qa_keys": list(engine.qa)}


def kb_engine(**kw):
    return Engine(bigram_embed, PACK / "07_물어보기", **{"threshold": 0.5, "doc_threshold": 0.3, **kw})


def test_health_fingerprint(client):
    r = client.get("/health").json()
    assert r["status"] == "ok" and r["config_fingerprint"] == client.app.state.engine.fingerprint


def test_fingerprint_follows_config():
    fp = kb_engine().fingerprint
    assert len(fp) == 12 and kb_engine().fingerprint == fp
    assert kb_engine(margin=0.01).fingerprint != fp
    assert kb_engine(model="other").fingerprint != fp
    on = lambda pairs: [1.0] * len(pairs)
    assert kb_engine(answer_scorer=on, reranker="r").fingerprint != fp
    assert kb_engine(answer_scorer=on, reranker="r", answerable_threshold=0.5).fingerprint != kb_engine(answer_scorer=on, reranker="r").fingerprint


def test_unanswerable_answer_is_not_given_directly():
    # 주제와 의도가 맞아도 답 원문이 질문에 답하지 않으면 즉답하지 않고 되묻는다 (D-42)
    seen = []
    low = lambda pairs: seen.extend(pairs) or [0.0] * len(pairs)
    engine = kb_engine(answer_scorer=low, answerable_threshold=0.5)
    q = "연차 어떻게 신청해요"
    r = engine.ask(q, [], list(engine.qa))
    assert r["status"] == "clarify" and r["answer"] is None
    assert r["candidates"][0]["intent"] == "annual_leave"
    assert seen[0][0] == q and engine.qa["QA-01"]["answer"] in seen[0][1]  # 질문과 답 원문을 함께 읽는다
    # 사용자가 고른 의도에는 적용하지 않는다
    r = engine.ask(q, [], list(engine.qa), "annual_leave")
    assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01"
    # 기준 이상이면 그대로 답한다
    engine.answerable_threshold = 0.0
    assert engine.ask(q, [], list(engine.qa))["status"] == "answered"


def test_boot_never_reads_eval_questions(monkeypatch, tmp_path):
    # 파일 열기를 감사 훅으로 감시한다. 훅은 지울 수 없어 watching으로 끈다
    opened, watching = [], [True]
    sys.addaudithook(lambda ev, a: opened.append(str(a[0])) if ev == "open" and watching[0] else None)
    loaded = []
    monkeypatch.setattr(main, "load_embedder", lambda name, revision, prefix="": loaded.append(revision) or bigram_embed)
    monkeypatch.setattr(main, "load_reranker", lambda name, revision: loaded.append(revision) or (lambda pairs: [1.0] * len(pairs)))
    monkeypatch.setattr(main, "KB_DIR", PACK / "07_물어보기")
    monkeypatch.setattr(main, "DATA_DIR", tmp_path)
    monkeypatch.setattr(main, "SEED_DOCS_DIR", str(PACK / "08_문서"))
    with TestClient(main.create_app()) as c:
        assert c.get("/health").status_code == 200
        assert c.app.state.engine.rules  # 의도 정의는 더미팩 지식 폴더에 있어 기본으로 켜진다 (D-67)
        assert loaded == [main.EMBEDDING_REVISION, main.ANSWER_RERANKER_REVISION]  # 모델 버전을 고정한다 (D-35, D-42)
        assert c.app.state.engine.answer_scorer  # 답할 수 있나 판정은 기본으로 켜져 있다 (D-42)
    watching[0] = False
    assert any(p.endswith("intent_examples.csv") for p in opened)  # 감시가 실제로 동작했는지
    for name in ("eval_questions", "holdout", "oos_near", "oos_far", "dev_answerable", "final_test"):
        assert not any(name in p for p in opened), name


DEFS = """
물음 명사: {비밀번호: password, 마감: null}
intents:
  - {intent: wifi, 주제 명사: [와이파이, 인터넷, 연결]}
  - {intent: privacy, 주제 명사: [개인정보]}
  - {intent: parcel, 주제 명사: [택배]}
  - {intent: expense, 주제 명사: [식대, 정산, 출장비]}
  - {intent: business_trip, 주제 명사: [출장]}
  - {intent: family_event, 주제 명사: [출산], 정의: "결혼·출산·장례 같은 경조사"}
  - {intent: nope, 주제 명사: [없는말]}
"""


def test_noun_intent_structure(tmp_path, caplog):
    # 핵심 명사 판단 순서 (D-63): 형태소 단위, 수단 "~로" 제외, 맨 뒤 주제 명사, 주제 > 물음 명사, 기본 의도 없으면 None
    rules = tmp_path / "defs.yaml"
    rules.write_text(DEFS, encoding="utf-8")
    engine = kb_engine(rules_file=rules)
    cases = {"와이파이 비밀번호 뭐예요": "wifi", "비밀번호 바꿔야 해요": "password",
             "택배로 개인정보 서류 보내도 돼요": "privacy", "출장 식대 정산": "expense", "출장비 정산 기한": "expense",
             "출산 축하금 있나요": "family_event", "출장 가려면": "business_trip", "인터넷이 안 돼요": "wifi",
             "마감이 언제예요": None, "오늘 점심 뭐 먹지": None}
    for q, want in cases.items():
        assert engine.noun_intent(q) == want, q
    assert "nope" in caplog.text  # 지식에 없는 의도는 경고 후 넘긴다
    assert len(engine.ex_intents) == len(kb_engine().ex_intents) + 1  # 정의 문장 1개가 대표 문장으로 들어간다


def test_noun_moves_intent_to_top_keeping_scores(tmp_path):
    q = "인터넷 신청 방법"
    plain = kb_engine()
    cosine = plain.classify(bigram_embed([q])[0])
    rules = tmp_path / "defs.yaml"
    rules.write_text("intents:\n  - {intent: wifi, 주제 명사: [인터넷]}\n", encoding="utf-8")
    engine = kb_engine(rules_file=rules)
    ranked = engine.rank(q, bigram_embed([q])[0])
    assert ranked[0][0] == "wifi" and dict(ranked) == dict(cosine)  # 순서만 바뀌고 점수는 코사인 그대로
    assert [x for x in ranked if x[0] != "wifi"] == [x for x in cosine if x[0] != "wifi"]
    assert engine.fingerprint != plain.fingerprint


def test_reordered_top_is_not_answered_directly(monkeypatch):
    # 코사인 1위를 뒤집은 의도는 점수가 기준을 넘어도 즉답하지 않는다 (D-30)
    engine = kb_engine(clarify_threshold=0.1)
    q = "연차 어떻게 신청해요"
    cosine = engine.classify(bigram_embed([q])[0])
    monkeypatch.setattr(engine, "rank", lambda *_: [cosine[1], cosine[0], *cosine[2:]])
    engine.threshold = 0.0
    r = engine.ask(q, [], list(engine.qa))
    assert r["status"] == "clarify" and r["answer"] is None


def test_scope_uses_cosine_top_not_reordered_score(monkeypatch):
    # 뒤집힌 의도 점수가 되묻기 기준 아래여도 코사인 최고점이 기준 이상이면 되묻는다 (D-39)
    engine = kb_engine()
    q = "연차 어떻게 신청해요"
    cosine = engine.classify(bigram_embed([q])[0])
    monkeypatch.setattr(engine, "rank", lambda *_: [cosine[1], cosine[0], *cosine[2:]])
    engine.threshold = 2.0
    engine.clarify_threshold = (cosine[0][1] + cosine[1][1]) / 2
    r = engine.ask(q, [], list(engine.qa))
    assert r["status"] == "clarify" and r["candidates"][0]["intent"] == cosine[1][0]
    assert r["confidence"] == round(cosine[0][1], 4)


def test_token_required(client):
    assert client.post("/v1/ask", json={"query": "연차"}).status_code == 401
    r = client.post("/v1/ask", json={"query": "연차"}, headers={"X-Service-Token": "wrong"})
    assert r.status_code == 401
    assert r.json() == {"code": "NLP_UNAUTHORIZED", "message": "서비스 토큰이 올바르지 않습니다.",
                        "fieldErrors": []}


def test_validation_error_format(client):
    for query in ("", "가" * 501):
        r = client.post("/v1/ask", headers=H, json={"query": query})
        assert r.status_code == 400
        body = r.json()
        assert body["code"] == "VALIDATION_ERROR"
        assert [e["field"] for e in body["fieldErrors"]] == ["query"]
    # 입력값을 오류 본문에 되돌려주지 않는다
    r = client.post("/v1/ask", headers=H, json={"query": "가" * 501})
    assert "가" * 501 not in r.text
    assert client.delete("/v1/index/none", headers=H).json()["code"] == "NOT_FOUND"


def test_pii_warning(client):
    r = client.post("/v1/ask", headers=H, json={"query": "계좌번호 110-123-456789 로 넣어주세요"})
    assert r.json()["status"] == "pii_warning"
    assert r.json()["masked_query"] == "계좌번호 [개인정보] 로 넣어주세요"


def test_masked_query_on_every_status(client):
    # 감지된 개인정보가 없으면 원문과 같다. Spring은 상태와 관계없이 이 값만 저장한다 (D-45)
    for q in ("내 할 일 보여줘", "연차 어떻게 신청해요", "오늘 점심 메뉴 추천"):
        r = client.post("/v1/ask", headers=H, json={"query": q, **everything(client)}).json()
        assert r["masked_query"] == q, r["status"]


def test_mask_pii():
    for q, masked in (("제 주민번호 900101-1234567 인데요", "제 주민번호 [개인정보] 인데요"),
                      ("연락처 010-1234-5678, 메일 a.b@example.com", "연락처 [개인정보], 메일 [개인정보]"),
                      ("여권 M123A4567 로 출장 신청", "여권 [개인정보] 로 출장 신청"),
                      ("서울시 강남구 테헤란로 123 으로 보내주세요", "[개인정보] 으로 보내주세요"),
                      ("101동 1203호로 보내주세요", "[개인정보]로 보내주세요")):
        assert mask_pii(q) == masked, q
    # 감지되지 않는 문장은 그대로 둔다
    for q in ("2026-10-29 마감 할 일", "홍길동 과장 연락처 알려줘", "3층 201호 회의실"):
        assert mask_pii(q) == q, q


def test_has_pii():
    assert has_pii("제 주민번호 900101-1234567")
    assert has_pii("연락처 010-1234-5678")
    assert has_pii("메일 a.b@example.com")
    assert not has_pii("2026-10-29 마감 할 일")
    assert has_pii("여권번호 M12345678 입니다") and has_pii("여권 M123A4567 로 출장 신청")
    assert has_pii("서울시 강남구 테헤란로 123 으로 보내주세요") and has_pii("101동 1203호로 보내주세요")
    # 이름은 업무 질문에 자주 나와 막지 않는다 (D-23)
    for q in ("홍길동 과장 연락처 알려줘", "제 이름은 이영희입니다",
              "회사 주소 알려주세요", "3층 201호 회의실", "OFFICE-GUEST 비번", "서울시 출장비"):
        assert not has_pii(q), q


def test_qa_answer(client):
    q = {"query": "연차 어떻게 신청해요"}
    r = client.post("/v1/ask", headers=H, json={**q, **everything(client)}).json()
    assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01"
    assert len(r["candidates"]) == 3
    # 근거: 출처 문서를 열 doc_id와 그 쪽의 원문 구절 (D-66)
    a = r["answer"]
    assert a["source_doc"] == "사내 생활 안내서 (예시)" and a["source_page"] == 1
    assert a["source_doc_id"] == a["source_doc"]  # 시드 문서는 제목이 doc_id
    page = client.app.state.engine.docs[a["source_doc_id"]]["pages"][0]
    assert a["source_quote"] and a["source_quote"].split("\n")[0] in page
    # 출처 문서가 권한 밖이면 답은 주되 문서를 열 값과 인용은 주지 않는다
    a = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": ["QA-01"]}).json()["answer"]
    assert a["qa_key"] == "QA-01" and a["source_doc_id"] is None and a["source_quote"] is None


def test_guide_follows_conversation(client):
    # 첫 답 없음은 다시 말해 달라, 연속 두 번째는 담당자 안내, 답하면 처음부터 (D-66)
    miss, hit = {"query": "개인정보 파일 외부로 보내도 되나요"}, {"query": "연차 어떻게 신청해요"}
    ask = lambda q, **kw: client.post("/v1/ask", headers=H, json={**q, **kw}).json()
    kind = lambda r: r["guide"] and r["guide"]["kind"]
    c = {"conversation_id": "c1"}
    assert kind(ask(miss, **c)) == "rephrase"
    assert kind(ask(miss, **c)) == "contact"
    assert kind(ask(miss, conversation_id="c2")) == "rephrase"  # 대화마다 따로 센다
    assert kind(ask(hit, **c, **everything(client))) == "more"
    assert kind(ask(miss, **c)) == "rephrase"
    # "해당 없음"도 답 없음으로 센다. 답을 찾지 않는다
    r = ask(hit, **c, **everything(client), none_selected=True)
    assert r["status"] == "no_answer" and r["answer"] is None and kind(r) == "contact"
    assert client.post("/v1/ask", headers=H, json={**hit, "none_selected": True, "intent": "annual_leave"}).status_code == 400
    # 대화 id가 없으면 매번 첫 답 없음. 개인정보 경고는 안내도 횟수도 없다
    assert kind(ask(miss)) == "rephrase" and kind(ask(miss)) == "rephrase"
    assert ask({"query": "연차 010-1234-5678"}, **c)["guide"] is None


def test_clarify_and_selected_intent(client):
    engine = client.app.state.engine
    q = {"query": "연차 어떻게 신청해요", **everything(client)}
    engine.margin = 1.0
    try:
        r = client.post("/v1/ask", headers=H, json=q).json()
        assert r["status"] == "clarify" and r["answer"] is None and len(r["candidates"]) == 3
        r = client.post("/v1/ask", headers=H, json={**q, "intent": "annual_leave"}).json()
        assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01"
        # 후보를 골라도 권한 필터는 그대로 적용한다
        r = client.post("/v1/ask", headers=H, json={"query": q["query"], "intent": "annual_leave"}).json()
        assert r["status"] == "no_answer"
        # 없는 의도는 조용히 무시하지 않는다
        r = client.post("/v1/ask", headers=H, json={**q, "intent": "nope"})
        assert r.status_code == 400 and r.json()["code"] == "UNKNOWN_INTENT"
        assert r.json()["fieldErrors"][0]["field"] == "intent"
        # 개인정보 검사가 먼저다
        r = client.post("/v1/ask", headers=H, json={**q, "query": "연차 010-1234-5678", "intent": "annual_leave"}).json()
        assert r["status"] == "pii_warning" and r["answer"] is None
    finally:
        engine.margin = 0.0


def test_clarify_candidates_are_permission_filtered(client):
    engine = client.app.state.engine
    q = {"query": "연차 어떻게 신청해요"}
    qvec = bigram_embed([q["query"]])[0]
    top3 = [i for i, _ in engine.classify(qvec)[:3]]
    qa_of = lambda i: engine.intent_qas[i]
    assert all(i in engine.intent_qas for i in top3)  # 아래 조합은 세 후보가 모두 QA 의도일 때만 맞다
    engine.margin = 1.0
    try:
        # 두 후보만 허용: 권한 밖 후보는 이름도 나가지 않는다
        r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": qa_of(top3[0]) + qa_of(top3[1])}).json()
        assert r["status"] == "clarify" and [c["intent"] for c in r["candidates"]] == top3[:2]
        # 하나만 남고 그 점수가 즉답 기준 이상이면 답한다
        r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": qa_of(top3[0])}).json()
        assert r["status"] == "answered" and r["intent"] == top3[0]
        # 하나만 남아도 점수가 되묻기 구간이면 그 후보만 되묻고, 그 아래면 답하지 않는다
        scores = {c["intent"]: c["confidence"] for c in r["candidates"]}
        threshold, clarify = engine.threshold, engine.clarify_threshold
        engine.threshold = scores[top3[0]] + 0.01
        engine.clarify_threshold = scores[top3[0]] - 0.01
        r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": qa_of(top3[0])}).json()
        assert r["status"] == "clarify" and [c["intent"] for c in r["candidates"]] == top3[:1]
        engine.threshold, engine.clarify_threshold = threshold, clarify
        # 하나도 안 남으면 답하지 않는다 (fail-closed)
        r = client.post("/v1/ask", headers=H, json=q).json()
        assert r["status"] == "no_answer" and r["candidates"] == []
    finally:
        engine.margin = 0.0


def test_clarify_band(client):
    # 즉답 기준과 되묻기 기준 사이면 되묻고, 되묻기 기준 아래면 거절한다 (D-26)
    engine = client.app.state.engine
    q = {"query": "연차 어떻게 신청해요", **everything(client)}
    score = client.post("/v1/ask", headers=H, json=q).json()["confidence"]
    threshold = engine.threshold
    engine.threshold = score + 0.02
    try:
        engine.clarify_threshold = score - 0.01
        r = client.post("/v1/ask", headers=H, json=q).json()
        assert r["status"] == "clarify" and r["answer"] is None and len(r["candidates"]) == 3
        r = client.post("/v1/ask", headers=H, json={**q, "intent": "annual_leave"}).json()
        assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01"
        engine.clarify_threshold = score + 0.01
        assert client.post("/v1/ask", headers=H, json=q).json()["status"] == "no_answer"
    finally:
        engine.threshold, engine.clarify_threshold = threshold, float("inf")


def test_judge_clarify_band():
    row = {"pii": False, "top_intent": "a", "top_score": 0.6, "top_margin": 0.2, "passage_score": 0.0,
           "base_intent": "a", "base_score": 0.6, "base_margin": 0.2}
    assert judge(row, 0.66, 0.6, 0.03, 0.55) == ("clarify", None)
    assert judge({**row, "base_score": 0.7}, 0.66, 0.6, 0.03, 0.55) == ("answered", "a")
    assert judge({**row, "base_score": 0.5}, 0.66, 0.6, 0.03, 0.55) == ("no_answer", None)
    assert judge(row, 0.66, 0.6) == ("no_answer", None)  # 되묻기 기준이 없으면 예전 규칙
    # 다룰 수 있나는 코사인 최고점, 어느 의도인가는 순서로 따로 본다 (D-39)
    flipped = {**row, "top_intent": "b", "top_score": 0.5, "base_score": 0.7}
    assert judge(flipped, 0.66, 0.6, 0.0, 0.55) == ("clarify", None)
    assert judge({**flipped, "base_score": 0.5}, 0.66, 0.6, 0.0, 0.55) == ("no_answer", None)
    # 답할 수 있나 점수가 a 미만이면 즉답 대신 되묻는다 (D-42)
    sure = {**row, "base_score": 0.7, "answer_score": 0.001}
    assert judge(sure, 0.66, 0.6, 0.0, 0.55, 0.01) == ("clarify", None)
    assert judge(sure, 0.66, 0.6, 0.0, 0.55) == ("answered", "a")
    # DOC 의도의 지정 문서 구절이 dt 미만이면 전체 검색으로 넘어가고, 거기서도 미달이면 거절한다 (R-13)
    doc = {**row, "base_score": 0.7, "target_passage": 0.5}
    assert judge(doc, 0.66, 0.6, 0.0, 0.55) == ("no_answer", None)
    assert judge({**doc, "passage_score": 0.65}, 0.66, 0.6, 0.0, 0.55) == ("answered", None)
    assert judge(doc, 0.66, 0.4, 0.0, 0.55) == ("answered", "a")
    # dt=off는 문서 구절 답변만 끈다. QA·화면 의도는 그대로 답한다
    off = float("inf")
    assert judge(doc, 0.66, off, 0.0, 0.55) == ("no_answer", None)
    assert judge({**row, "base_score": 0.7}, 0.66, off, 0.0, 0.55) == ("answered", "a")


def test_changes_against_baseline():
    row = {"question": "q", "expected": "a", "pii": False, "passage_score": 0.0,
           "top_intent": "a", "top_score": 0.65, "top_margin": 0.1,
           "base_intent": "b", "base_score": 0.7, "base_margin": 0.1}
    cfg = (0.66, 0.6, 0.03, 0.55)
    # 순서 조정이 코사인 1위를 뒤집으면 즉답하지 않고 되묻는다
    assert [(a, b) for _, a, b in changes([row], cfg, cfg)] == [("오답", "후보")]
    assert changes([{**row, "top_intent": "b"}], cfg, cfg) == []
    close = {**row, "top_intent": "a", "base_intent": "a", "base_margin": 0.01}
    assert [(a, b) for _, a, b in changes([close], (0.66, 0.6, 0.0, 0.55), cfg)] == [("정답", "후보")]


def test_doc_intent_passage_threshold(client):
    # DOC 의도로 답할 때도 구절 점수가 기준 미만이면 답하지 않는다 (R-13). 사용자가 고른 의도도 같다
    engine = client.app.state.engine
    q = {"query": "개인정보 들어간 파일 보내도 돼요", **everything(client), "intent": "privacy"}
    r = client.post("/v1/ask", headers=H, json=q).json()
    assert r["status"] == "answered" and r["answer"]["type"] == "DOC"
    doc_threshold = engine.doc_threshold
    engine.doc_threshold = r["answer"]["passages"][0]["score"] + 0.01
    try:
        r = client.post("/v1/ask", headers=H, json=q).json()
        assert r["status"] == "no_answer" and r["answer"] is None
    finally:
        engine.doc_threshold = doc_threshold


def test_histogram_bins():
    edges = [0.5, 0.6]
    # 경계값은 위 칸에 들어간다: 0.5는 "0.5 ~ 0.6", 0.6은 ">= 0.6"
    assert histogram([0.1, 0.5, 0.59, 0.6, 0.9], edges) == [1, 2, 2]
    assert bin_labels(edges) == ["< 0.5", "0.5 ~ 0.6", ">= 0.6"]


def test_confusions_and_per_intent():
    base = {"pii": False, "passage_score": 0.0, "top_margin": 0.1, "base_margin": 0.1, "base_score": 0.7}
    rows = [
        {**base, "expected": "a", "base_intent": "a", "top_intent": "a"},  # 맞음
        {**base, "expected": "a", "base_intent": "b", "top_intent": "a"},  # 규칙이 고침 → 되묻기 (D-39)
        {**base, "expected": "b", "base_intent": "a", "top_intent": "a"},  # 오답
        {**base, "expected": "답 없음", "base_intent": "a", "top_intent": "a"},  # 범위 밖에 즉답
        {**base, "expected": "개인정보 경고", "pii": True, "base_intent": "a", "top_intent": "a"},
    ]
    assert confusions(rows) == [("a", "b", "a", 1), ("b", "a", "a", 1)]
    s = per_intent(rows, 0.6, 0.6)
    assert s["a"]["질문"] == 2 and s["a"]["코사인 1위 맞음"] == 1 and s["a"]["조정 후 1위 맞음"] == 2
    assert s["a"]["즉답 정답"] == 1 and s["a"]["되묻기"] == 1
    assert s["a"]["다른 질문이 이 의도로 즉답"] == 2  # b 질문 1건 + 답 없음 1건, 개인정보는 세지 않는다
    assert s["b"]["다른 의도로 즉답"] == 1 and s["b"]["즉답 정답"] == 0


def test_qa_question_match(client):
    # 의도에 연결되지 않은 QA-10b도 질문문 일치로 답한다 (D-09). 권한 필터는 그대로 적용
    q = {"query": "개인 카드로 낸 비용은 어떻게 돌려받나요?"}
    r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": ["QA-10", "QA-10b"]}).json()
    assert r["intent"] == "expense" and r["answer"]["qa_key"] == "QA-10b"
    r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": ["QA-10"]}).json()
    assert r["answer"] is None or r["answer"].get("qa_key") != "QA-10b"


def test_qa_only_from_allowed(client):
    # 허용 목록에 없거나 비어 있으면 QA 답을 주지 않는다 (fail-closed)
    q = {"query": "연차 어떻게 신청해요"}
    for keys in (["QA-02"], []):
        r = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": keys}).json()
        assert r["status"] == "no_answer" and r["answer"] is None


def test_screen_answer(client):
    r = client.post("/v1/ask", headers=H, json={"query": "내 할 일 보여줘"}).json()
    assert r["answer"] == {"type": "SCREEN", "path": "/my-tasks"}


def test_doc_only_from_allowed(client):
    q = {"query": "개인정보 파일 외부로 보내도 되나요"}
    r = client.post("/v1/ask", headers=H, json={**q, "allowed_doc_ids": [SECURITY]}).json()
    assert r["status"] == "answered"
    assert {p["doc_id"] for p in r["answer"]["passages"]} == {SECURITY}
    r = client.post("/v1/ask", headers=H, json={**q, "allowed_doc_ids": []}).json()
    assert r["status"] == "no_answer"


def test_pdf_cleanup():
    from app.kb import pdf_pages
    pages = pdf_pages(PACK / "08_문서" / "사내생활안내서_예시.pdf")
    text = "\n".join(pages)
    assert "실제 규정 아님" not in text and "1 쪽" not in pages[0]  # 머리말·쪽 번호 제거
    assert "근태 시스템에 병가" in text      # 단어 중간 줄바꿈은 붙인다
    assert "개인정보가 들어간" in text       # 단어 사이 줄바꿈은 띄운다
    assert "1. 휴가와 결근\n연차는" in pages[0]  # 제목 줄은 잇지 않는다


def test_index_and_delete(client):
    from pypdf import PdfWriter
    buf = io.BytesIO()
    w = PdfWriter()
    w.add_blank_page(100, 100)
    w.write(buf)
    r = client.post("/v1/index", headers=H, data={"doc_id": "99", "title": "빈 문서"},
                    files={"file": ("a.pdf", buf.getvalue(), "application/pdf")})
    # 텍스트 없는 PDF는 거절하고 저장·색인하지 않는다 (R-15)
    assert r.status_code == 422 and r.json()["code"] == "NO_TEXT"
    assert r.json()["fieldErrors"] == [{"field": "file", "message": "텍스트 없음"}]
    assert "99" not in client.app.state.engine.docs and not main._doc_file("99").exists()
    # PDF가 아닌 파일은 500이 아니라 422로 거절한다
    for body in (b"hello", b""):
        r = client.post("/v1/index", headers=H, data={"doc_id": "99", "title": "글자 파일"},
                        files={"file": ("a.pdf", body, "application/pdf")})
        assert r.status_code == 422 and r.json()["code"] == "INVALID_FILE"
    assert "99" not in client.app.state.engine.docs and not main._doc_file("99").exists()
    client.app.state.engine.index("99", "시험 문서", ["본문"])
    assert client.delete("/v1/index/99", headers=H).status_code == 200
    assert client.delete("/v1/index/99", headers=H).status_code == 404


def test_index_embeds_only_changed_doc():
    # 색인·삭제 때 바뀐 문서만 임베딩한다 (R-14)
    calls = []
    engine = Engine(lambda texts: calls.append(len(texts)) or bigram_embed(texts),
                    PACK / "07_물어보기", threshold=0.5, doc_threshold=0.3)
    calls.clear()
    for n in range(10):
        engine.index(f"d{n}", f"문서{n}", [f"구절 {n}번 내용"])
    assert calls == [1] * 10
    engine.delete("d3")
    assert calls == [1] * 10
    chunks, vecs = engine._index
    assert len(chunks) == len(vecs) == 9 and all(c["doc_id"] != "d3" for c in chunks)
    q = bigram_embed(["구절 7번 내용"])[0]
    assert engine.search("구절 7번 내용", q, set(engine.docs), 1)[0]["doc_id"] == "d7"  # 벡터와 구절 순서가 맞는다


def kb_payload(revision, **change):
    from app.kb import read_csv
    d = PACK / "07_물어보기"
    qa = [{**q, "source_page": int(q["source_page"]) if q["source_page"] else None} for q in read_csv(d / "qa.csv")]
    return {"revision": revision, "intents": read_csv(d / "intents.csv"),
            "examples": read_csv(d / "intent_examples.csv"), "qa": qa, **change}


def test_kb_replace(tmp_path, monkeypatch):
    # Spring이 지식 전체를 판 번호와 함께 보내면 새 엔진으로 바꿔 끼운다. 문서 색인은 그대로 넘긴다
    monkeypatch.setattr(main, "DATA_DIR", tmp_path)
    engine = kb_engine()
    engine.index("d1", "시험 문서", ["본문"])
    with TestClient(main.create_app(engine)) as c:
        body = kb_payload(1)
        body["qa"][0]["answer"] = "바뀐 연차 답변"
        assert c.put("/v1/kb", json=body).status_code == 401
        r = c.put("/v1/kb", headers=H, json=body)
        assert r.status_code == 200 and r.json()["revision"] == 1
        new = c.app.state.engine
        assert new is not engine and "d1" in new.docs and c.get("/health").json()["kb_revision"] == 1
        ask = c.post("/v1/ask", headers=H, json={"query": "연차 어떻게 신청해요", "allowed_qa_keys": ["QA-01"],
                                                "intent": "annual_leave"}).json()
        assert ask["answer"]["text"] == "바뀐 연차 답변"
        # 같은 판을 다시 보내면(재시도) 다시 만들지 않고, 더 오래된 판은 거절한다
        assert c.put("/v1/kb", headers=H, json=body).status_code == 200 and c.app.state.engine is new
        assert c.put("/v1/kb", headers=H, json=kb_payload(2)).status_code == 200
        r = c.put("/v1/kb", headers=H, json=kb_payload(1))
        assert r.status_code == 409 and r.json()["code"] == "STALE_REVISION"
        # 키가 맞지 않으면 거절하고 이전 지식으로 계속 답한다
        bad = kb_payload(3, examples=[{"intent_key": "nope", "example": "아무 말"}])
        r = c.put("/v1/kb", headers=H, json=bad)
        assert r.status_code == 400 and r.json()["fieldErrors"][0]["field"] == "examples"
        assert c.get("/health").json()["kb_revision"] == 2
    # 재시작하면 마지막에 받은 판으로 뜬다. 지난 판 폴더는 지운다
    assert main.saved_kb() == (2, tmp_path / "kb" / "r2")
    assert sorted(p.name for p in (tmp_path / "kb").iterdir()) == ["current.json", "r2"]
