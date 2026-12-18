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
    engine = kb_engine()
    main.seed_docs(engine, PACK / "08_문서")
    with TestClient(main.create_app(engine)) as c:
        yield c


def everything(client):
    engine = client.app.state.engine
    return {"allowed_doc_ids": list(engine.docs), "allowed_qa_keys": list(engine.qa)}


def word_judge(pairs):
    """시험용 판정 모델: 질문 첫 낱말이 근거 원문에 있으면 0.9, 없으면 0.05."""
    return [0.9 if q.split()[0] in text else 0.05 for q, text in pairs]


def kb_engine(**kw):
    return Engine(bigram_embed, PACK / "07_물어보기", **{"threshold": 0.5, "clarify_threshold": 0.3,
                                                       "judge": word_judge, "judge_name": "word", **kw})


def test_health_fingerprint(client):
    r = client.get("/health").json()
    assert r["status"] == "ok" and r["config_fingerprint"] == client.app.state.engine.fingerprint


def test_fingerprint_follows_config():
    fp = kb_engine().fingerprint
    assert len(fp) == 12 and kb_engine().fingerprint == fp
    assert kb_engine(threshold=0.6).fingerprint != fp and kb_engine(clarify_threshold=0.2).fingerprint != fp
    assert kb_engine(model="other").fingerprint != fp and kb_engine(judge_name="other").fingerprint != fp
    assert kb_engine(judge=None).fingerprint != fp  # 판정 모델이 없으면 코사인으로 판정한다


def test_answer_by_judge_score_not_cosine():
    # 근거 우선 (D-69): 검색 코사인 1위가 아니라 판정 점수 1위 근거로 답한다. 판정 모델은 (질문, 근거 원문)을 함께 읽는다
    seen = []
    engine = kb_engine(judge=lambda pairs: seen.extend(pairs) or word_judge(pairs))
    q = "연차 어떻게 신청해요"
    found = engine.retrieve(bigram_embed([q])[0], set(), set(engine.qa))
    assert found[0][0]["qa_key"] != "QA-01"  # 코사인 1위는 다른 Q&A다 (글자 2-gram 시험 임베딩)
    r = engine.ask(q, [], list(engine.qa))
    assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01" and r["intent"] == "annual_leave"
    assert r["confidence"] == r["answer"]["score"] == 0.9 and r["candidates"] == []
    i = engine.qa_keys.index("QA-01")
    assert (q, engine.qa_texts[i]) in seen and engine.qa["QA-01"]["answer"] in engine.qa_texts[i]
    assert len({p for p in seen if p[0] == q}) == len(found)  # 검색 상위 TOP_K개를 모두 읽는다


def test_clarify_and_no_answer_bands():
    # 즉답 기준 미만이면 되묻기 기준 이상인 근거를 후보로, 그것도 없으면 답 없음 (D-69)
    engine = kb_engine(threshold=0.95)
    r = engine.ask("연차 어떻게 신청해요", [], list(engine.qa))
    assert r["status"] == "clarify" and r["answer"] is None
    assert [c["qa_key"] for c in r["candidates"]] == ["QA-01"]  # 0.9인 근거만. 0.05는 빠진다
    engine.clarify_threshold = 0.95
    r = engine.ask("연차 어떻게 신청해요", [], list(engine.qa))
    assert r["status"] == "no_answer" and r["candidates"] == [] and r["confidence"] == 0.9
    engine.clarify_threshold = 0.0  # 후보는 ASK_CANDIDATES개까지
    assert len(engine.ask("연차 어떻게 신청해요", [], list(engine.qa))["candidates"]) == engine.candidates


def test_cosine_judge_when_no_model():
    engine = kb_engine(judge=None, threshold=0.6)
    q = "내 할 일 보여줘"
    r = engine.ask(q, [], [])
    assert r["status"] == "answered" and r["answer"]["type"] == "SCREEN"
    assert r["answer"]["score"] == round(engine.retrieve(bigram_embed([q])[0], set(), set())[0][2], 4)


def test_hybrid_score_mixes_judge_and_cosine():
    # 근거 점수 = w × 판정 점수 + (1 − w) × 검색 코사인 (D-70). 판정 점수가 0이어도 코사인이 받친다
    q = "연차 어떻게 신청해요"
    engine = kb_engine(judge=lambda pairs: [0.0] * len(pairs), judge_weight=0.2)
    found = engine.retrieve(bigram_embed([q])[0], set(), set(engine.qa))
    scores = sorted(e["score"] for e in engine.judged(q, bigram_embed([q])[0], set(), set(engine.qa)))
    assert scores == sorted(0.8 * c for *_, c in found)
    assert kb_engine(judge_weight=0.2).fingerprint != kb_engine().fingerprint


def test_threshold_uses_unrounded_score():
    # 판정은 원점수로 한다. 0.639968은 반올림하면 0.64지만 즉답 기준 0.64 미만이라 되묻는다. 응답 점수만 반올림한다
    engine = kb_engine(judge=lambda pairs: [0.639968] * len(pairs), judge_weight=1.0, threshold=0.64)
    r = engine.ask("연차 어떻게 신청해요", [], list(engine.qa))
    assert r["status"] == "clarify" and r["confidence"] == 0.64 and r["candidates"][0]["score"] == 0.64
    engine.threshold = 0.639968
    assert engine.ask("연차 어떻게 신청해요", [], list(engine.qa))["status"] == "answered"  # 기준과 같으면 즉답


def test_doc_label_has_nearest_section(client):
    # 표시 이름: 문서 구절은 "문서 제목 > 가장 가까운 절 제목" (D-70)
    engine = client.app.state.engine
    labels = {(c["title"], c["page"]): c["section"] for c in engine._index[0]}
    assert labels[(SECURITY, 3)] == "3. 개인정보"
    assert labels[(SECURITY, 1)] == "1. 계정과 비밀번호"  # 앞에 제목이 없으면 구절 안의 첫 제목
    engine.index("t", "시험 문서", ["1. 첫 절\n첫 내용", "둘째 쪽 내용만 있음"])
    try:
        assert [c["section"] for c in engine.docs["t"]["chunks"]] == ["1. 첫 절", "1. 첫 절"]  # 앞 쪽의 절이 이어진다
    finally:
        engine.delete("t")
    threshold, engine.threshold = engine.threshold, 0.95
    try:
        r = client.post("/v1/ask", headers=H, json={"query": "개인정보 파일 외부로 보내도 되나요", **everything(client)}).json()
        assert r["candidates"][0]["label"] == f"{SECURITY} > 3. 개인정보"
    finally:
        engine.threshold = threshold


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
        assert c.app.state.engine.judge  # 근거 판정 모델은 기본으로 켜져 있다 (D-69)
    watching[0] = False
    assert any(p.endswith("intent_examples.csv") for p in opened)  # 감시가 실제로 동작했는지
    for name in ("eval_questions", "dev_answers", "eval_answers", "oos_near", "oos_far"):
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


def test_token_required(client):
    assert client.post("/v1/ask", json={"query": "연차"}).status_code == 401
    r = client.post("/v1/ask", json={"query": "연차"}, headers={"X-Service-Token": "wrong"})
    assert r.status_code == 401
    assert r.json() == {"code": "NLP_UNAUTHORIZED", "message": "서비스 토큰이 올바르지 않습니다.",
                        "fieldErrors": []}


def test_validation_error_format(client):
    for query in ("", "   ", "\n\t", "가" * 501):  # 공백만 있는 질문도 막는다. 안 막으면 가까운 근거가 후보로 나간다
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


def test_pii_edges():
    # 지명이 아닌 "~도 ~구"·"~시 ~구" 낱말, 날짜만 이어진 덩어리, IP 주소는 정상 질문이다
    for q in ("복지제도 연구 과제 지원 있나요", "업무 용도 도구 신청", "어느 정도 요구 되나요", "임시 도구 반납",
              "2026-11-13 2026-11-20 휴가 신청 가능해?", "프린터 192.168.100.200 연결"):
        assert not has_pii(q), q
    # 실제 주소·점으로 끊은 휴대전화·날짜 뒤 전화번호는 가린다
    for q, masked in (("010.1234.5678로 연락 주세요", "[개인정보]로 연락 주세요"),
                      ("경기도 가평군 상면 숙소", "[개인정보] 상면 숙소"),
                      ("부산광역시 해운대구 우동", "[개인정보] 우동"),
                      ("수원시 영통구 매탄동", "[개인정보] 매탄동"),
                      ("화성시 동탄구 영천동 거주합니다", "[개인정보] 영천동 거주합니다"),
                      ("2026-11-13 010-1234-5678 연락", "[개인정보] 연락")):
        assert mask_pii(q) == masked, q


def test_qa_answer(client):
    q = {"query": "연차 어떻게 신청해요"}
    r = client.post("/v1/ask", headers=H, json={**q, **everything(client)}).json()
    a, qa = r["answer"], client.app.state.engine.qa["QA-01"]
    assert r["status"] == "answered" and a["type"] == "QA" and a["qa_key"] == "QA-01"
    # 근거 4종: 출처 종류(type), 문서 이름·쪽, 인용, 문서를 열 값 (D-66, D-69)
    assert a["doc_title"] == "사내 생활 안내서 (예시)" and a["page"] == 1 and a["label"] == qa["question"]
    assert a["doc_id"] == a["doc_title"]  # 시드 문서는 제목이 doc_id
    page = client.app.state.engine.docs[a["doc_id"]]["pages"][0]
    assert a["text"] == qa["answer"] and a["quote"].split("\n")[0] in page
    assert r["intents"][0]["intent"] == "annual_leave"  # 의도 순위 (명세 F21, 판정에 쓰지 않음)
    # 출처 문서가 권한 밖이면 답은 주되 문서를 열 값과 인용은 주지 않는다
    a = client.post("/v1/ask", headers=H, json={**q, "allowed_qa_keys": ["QA-01"]}).json()["answer"]
    assert a["qa_key"] == "QA-01" and a["doc_id"] is None and a["quote"] is None


def test_guide_follows_conversation(client):
    # 첫 답 없음은 다시 말해 달라, 연속 두 번째는 담당자 안내, 답하면 처음부터 (D-66)
    miss, hit = {"query": "오늘 점심 메뉴 추천"}, {"query": "연차 어떻게 신청해요"}
    def ask(q, **kw):
        return client.post("/v1/ask", headers=H, json={**q, **kw}).json()
    def kind(r):
        return r["guide"] and r["guide"]["kind"]
    c = {"conversation_id": "c1"}
    assert kind(ask(miss, **c)) == "rephrase"
    assert kind(ask(miss, **c)) == "contact"
    assert kind(ask(miss, conversation_id="c2")) == "rephrase"  # 대화마다 따로 센다
    assert kind(ask(hit, **c, **everything(client))) == "more"
    assert kind(ask(miss, **c)) == "rephrase"
    # "해당 없음"도 답 없음으로 센다. 답을 찾지 않는다
    r = ask(hit, **c, **everything(client), none_selected=True)
    assert r["status"] == "no_answer" and r["answer"] is None and kind(r) == "contact"
    # 대화 id가 없으면 매번 첫 답 없음. 개인정보 경고는 안내도 횟수도 없다
    assert kind(ask(miss)) == "rephrase" and kind(ask(miss)) == "rephrase"
    assert ask({"query": "연차 010-1234-5678"}, **c)["guide"] is None


def test_context_rule():
    # 이어 붙인 점수가 지금 질문만·직전 질문만보다 모두 높고 c 이상일 때만 그 후보로 되묻는다. 즉답은 하지 않는다 (D-72)
    engine = kb_engine(threshold=0.7, clarify_threshold=0.3)
    scores = {"지금": 0.1, "직전 지금": 0.6}
    engine.judged = lambda q, *a: [{"intent": "annual_leave", "qa_key": q, "score": scores[q]}]
    def ask(prev):
        return engine.ask("지금", [], [], previous=prev)
    r = ask(("직전", 0.5))
    assert r["status"] == "clarify" and r["context_used"] and r["candidates"][0]["qa_key"] == "직전 지금"
    assert r["confidence"] == 0.1  # 지금 질문만의 최고점. 다음 턴의 직전 질문 점수가 된다
    assert ask(("직전", 0.6))["context_used"] is False  # 직전 질문만큼밖에 안 되면 지금 질문이 보탠 것이 없다
    assert ask(None)["status"] == "no_answer"
    scores["직전 지금"] = 0.95  # 즉답 기준을 넘어도 되묻기만
    assert ask(("직전", 0.5))["status"] == "clarify"
    scores["지금"] = 0.8  # 지금 질문만으로 즉답이면 다시 찾지 않는다
    assert ask(("직전", 0.5))["status"] == "answered" and not ask(("직전", 0.5))["context_used"]


def test_context_rounding_boundary():
    # 직전 점수는 반올림 전 값으로 넘겨 비교한다. 0.50004를 0.5로 넘기면 0.50002가 더 높다고 잘못 본다
    engine = kb_engine(threshold=0.7, clarify_threshold=0.3)
    scores = {"직전": 0.50004, "지금": 0.1, "직전 지금": 0.50002}
    engine.judged = lambda q, *a: [{"intent": "annual_leave", "qa_key": q, "score": scores[q]}]
    first = engine.ask("직전", [], [])
    assert first["_top"] == 0.50004 and first["confidence"] == 0.5  # 응답만 반올림
    assert engine.ask("지금", [], [], previous=("직전", first["_top"]))["context_used"] is False


def test_context_memory(client, monkeypatch):
    # 대화별로 직전 질문 원문과 그 점수만 기억한다. 꺼져 있거나 대화 id가 없으면 넘기지 않고, 개인정보 경고면 지운다 (D-72)
    engine, seen, tops = client.app.state.engine, [], []
    real = engine.ask

    def spy(q, d, k, previous=None):
        seen.append(previous)
        res = real(q, d, k, previous)
        tops.append(res.get("_top"))  # main이 응답에서 빼기 전의 반올림 전 점수
        return res
    monkeypatch.setattr(engine, "ask", spy)
    def ask(q, **kw):
        return client.post("/v1/ask", headers=H, json={"query": q, **everything(client), **kw}).json()
    c = {"conversation_id": "ctx1"}
    assert main.ASK_CONTEXT  # 기본으로 켠다
    monkeypatch.setattr(main, "ASK_CONTEXT", False)
    ask("연차 어떻게 신청해요", **c)
    ask("그건 며칠 전까지예요", **c)
    assert seen == [None, None]  # 꺼져 있으면 기억하지 않는다
    monkeypatch.setattr(main, "ASK_CONTEXT", True)
    r = ask("연차 어떻게 신청해요", **c)
    ask("그건 며칠 전까지예요")  # 대화 id 없음
    r2 = ask("그건 며칠 전까지예요", **c)
    assert seen[2:] == [None, None, ("연차 어떻게 신청해요", tops[2])]  # 응답 confidence(반올림값)가 아니라 원점수
    assert "_top" not in r
    assert r2["masked_query"] == "그건 며칠 전까지예요"
    ask("다음 질문", **c)
    assert seen[-1] == ("그건 며칠 전까지예요", tops[4])  # 이어 붙인 문장이 아니라 지금 질문만
    assert ask("연차 010-1234-5678", **c)["status"] == "pii_warning"
    ask("그건 며칠 전까지예요", **c)
    assert seen[-1] is None  # 개인정보 경고가 기억을 지웠다
    # 후보 선택 알림은 검색하지 않으니 기억을 바꾸지 않는다. 개인정보가 섞여도 원문을 남기지 않는다
    ask("연차 어떻게 신청해요", **c)
    kept = ("연차 어떻게 신청해요", tops[-1])
    ask("연차 010-1234-5678", **c, candidate_selected=True)
    ask("연차 010-1234-5678", **c, none_selected=True)
    ask("다음 질문", **c)
    assert seen[-1] == kept


def test_candidate_selected_resets_misses(client):
    # 답 없음 → 되묻기 → 후보를 골라 답을 봄 → 다음 답 없음은 처음부터(rephrase). Spring이 고른 사실을 알린다
    engine = client.app.state.engine
    miss = {"query": "오늘 점심 메뉴 추천", "conversation_id": "c3"}
    def ask(**kw):
        return client.post("/v1/ask", headers=H, json=kw).json()
    assert ask(**miss)["guide"]["kind"] == "rephrase"
    threshold, engine.threshold = engine.threshold, 0.95
    try:
        q = {"query": "개인정보 파일 외부로 보내도 되나요", "conversation_id": "c3", **everything(client)}
        r = ask(**q)
        assert r["status"] == "clarify" and r["guide"] is None
    finally:
        engine.threshold = threshold
    r = ask(**q, candidate_selected=True)
    assert r["status"] == "answered" and r["answer"] is None and r["guide"]["kind"] == "more"
    assert ask(**miss)["guide"]["kind"] == "rephrase"
    bad = client.post("/v1/ask", headers=H, json={**q, "none_selected": True, "candidate_selected": True})
    assert bad.status_code == 400 and bad.json()["code"] == "VALIDATION_ERROR"


def test_clarify_candidates_are_evidence(client):
    # 후보는 근거 그 자체다. 고르면 Spring이 그 근거를 보여 주고 NLP는 답을 다시 찾지 않는다 (D-69)
    engine = client.app.state.engine
    threshold, engine.threshold = engine.threshold, 0.95
    try:
        r = client.post("/v1/ask", headers=H, json={"query": "개인정보 파일 외부로 보내도 되나요", **everything(client)}).json()
        assert r["status"] == "clarify" and r["candidates"]
        c = r["candidates"][0]
        assert c["type"] == "DOC" and c["doc_title"] == SECURITY and c["page"] == 3 and c["doc_id"] == SECURITY
        assert "개인정보" in c["quote"] and c["score"] == 0.9
    finally:
        engine.threshold = threshold


def test_permission_filter_before_ranking(client):
    # 권한 밖 근거는 검색 순위에도 들어가지 않는다. 의도 순위에서도 이름이 빠진다
    engine = client.app.state.engine
    qvec = bigram_embed(["연차 어떻게 신청해요"])[0]
    found = engine.retrieve(qvec, {SECURITY}, {"QA-02"})
    assert found and all(e["doc_id"] == SECURITY or e["qa_key"] == "QA-02" or e["type"] == "SCREEN" for e, *_ in found)
    r = client.post("/v1/ask", headers=H, json={"query": "연차 어떻게 신청해요", "allowed_qa_keys": ["QA-02"]}).json()
    assert "annual_leave" not in [i["intent"] for i in r["intents"]]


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
    a = r["answer"]
    assert a["type"] == "SCREEN" and a["path"] == "/my-tasks" and a["intent"] == "my_tasks" and a["label"] == "내 할 일 보기"


def test_doc_only_from_allowed(client):
    q = {"query": "개인정보 파일 외부로 보내도 되나요"}
    r = client.post("/v1/ask", headers=H, json={**q, "allowed_doc_ids": [SECURITY]}).json()
    assert r["status"] == "answered" and r["answer"]["doc_id"] == SECURITY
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
    engine = Engine(lambda texts: calls.append(len(texts)) or bigram_embed(texts), PACK / "07_물어보기", threshold=0.5)
    calls.clear()
    for n in range(10):
        engine.index(f"d{n}", f"문서{n}", [f"구절 {n}번 내용"])
    assert calls == [1] * 10
    engine.delete("d3")
    assert calls == [1] * 10
    chunks, vecs = engine._index
    assert len(chunks) == len(vecs) == 9 and all(c["doc_id"] != "d3" for c in chunks)
    q = bigram_embed(["구절 7번 내용"])[0]
    assert engine.retrieve(q, set(engine.docs), set(), 1)[0][0]["doc_id"] == "d7"  # 벡터와 구절 순서가 맞는다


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
        ask = c.post("/v1/ask", headers=H, json={"query": "연차 어떻게 신청해요", "allowed_qa_keys": ["QA-01"]}).json()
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


def test_api_docs_screens_closed(client):
    # 명세 인수 조건: 문서 화면은 관리자만. NLP는 화면을 끄고 스키마만 코드에서 뽑는다
    for path in ("/docs", "/redoc", "/openapi.json"):
        assert client.get(path).status_code == 404
    assert "/v1/ask" in client.app.openapi()["paths"]


def test_expansions_raise_cosine_of_their_evidence(tmp_path):
    # 근거별 예상 질문(실험 ④)은 그 근거의 검색 코사인만 올린다. 판정 원문과 다른 근거 점수는 그대로다
    exp = tmp_path / "gen.csv"
    exp.write_text("evidence,question\nQA:QA-03,마우스 교체 신청\n", encoding="utf-8")
    q = "마우스 교체 신청"
    base, ext = kb_engine(), kb_engine(expansions_file=exp)
    qv = bigram_embed([q])[0]
    cos = {e["qa_key"]: c for e, _, c in base.retrieve(qv, set(), set(base.qa), k=99)}
    got = {e["qa_key"]: (t, c) for e, t, c in ext.retrieve(qv, set(), set(ext.qa), k=99)}
    assert got["QA-03"][1] > cos["QA-03"] and abs(got["QA-03"][1] - 1.0) < 1e-9
    assert all(abs(got[k][1] - c) < 1e-9 for k, c in cos.items() if k and k != "QA-03")
    assert got["QA-03"][0] == base.qa_texts[base.qa_keys.index("QA-03")]
    assert base.fingerprint != ext.fingerprint


def test_page_expansions_raise_only_closest_chunk(tmp_path):
    # 한 쪽이 여러 구절로 나뉘어도 쪽 단위 예상 질문은 원문 코사인이 가장 높은 구절 하나만 올린다 (PR #50 리뷰)
    exp = tmp_path / "gen.csv"
    exp.write_text("evidence,question\nDOC:문서:1,모니터 교체 신청\n", encoding="utf-8")
    page = "모니터 교체는 신청서를 올린다 " * 15 + "\n" + "주차 등록은 총무팀에 문의한다 " * 15
    base, ext = kb_engine(), kb_engine(expansions_file=exp)
    for e in (base, ext):
        assert e.index("d1", "문서", [page]) == 2
    qv = bigram_embed(["모니터 교체 신청"])[0]
    cos = {e["quote"][:2]: c for e, _, c in base.retrieve(qv, {"d1"}, set(), k=99) if e["type"] == "DOC"}
    got = {e["quote"][:2]: c for e, _, c in ext.retrieve(qv, {"d1"}, set(), k=99) if e["type"] == "DOC"}
    assert abs(got["모니"] - 1.0) < 1e-9 and got["모니"] > cos["모니"]
    assert abs(got["주차"] - cos["주차"]) < 1e-9


def test_thresholds_follow_expansions(monkeypatch):
    # 예상 질문을 끄면(파일 없음·빈 값) 기준값 기본도 끈 상태에서 고른 값으로 돌아간다 (D-71 ↔ D-74)
    import importlib
    try:
        monkeypatch.setenv("ASK_EXPANSIONS_FILE", "")
        importlib.reload(main)
        assert (main.ASK_THRESHOLD, main.ASK_CLARIFY_THRESHOLD) == (0.64, 0.44)
        monkeypatch.setenv("ASK_EXPANSIONS_FILE", str(PACK / "07_물어보기" / "expected_questions.csv"))
        importlib.reload(main)
        assert (main.ASK_THRESHOLD, main.ASK_CLARIFY_THRESHOLD) == (0.76, 0.52)
    finally:
        monkeypatch.undo()
        importlib.reload(main)


def test_search_ranks_allowed_passages(client):
    """문서 구절 검색: 허용 문서 구절만 코사인 내림차순. 필드 이름은 /v1/ask 근거와 같다."""
    engine = client.app.state.engine
    q = "개인정보 파일 외부로 보내도 되나요"
    r = client.post("/v1/search", headers=H, json={"query": q, "allowed_doc_ids": [SECURITY]})
    assert r.status_code == 200
    body = r.json()
    assert set(body) == {"results", "has_more", "not_indexed_doc_ids"} and body["not_indexed_doc_ids"] == []
    res = body["results"]
    assert res and all(set(x) == {"doc_id", "doc_title", "page", "quote", "score"} for x in res)
    assert {x["doc_id"] for x in res} == {SECURITY}
    chunks = [c for c in engine._index[0] if c["doc_id"] == SECURITY]
    want = sorted(float(bigram_embed([c["text"]])[0] @ bigram_embed([q])[0]) for c in chunks)[::-1]
    assert [x["score"] for x in res] == [round(s, 4) for s in want[:10]]
    assert res[0]["page"] == 3 and res[0]["quote"] in engine.docs[SECURITY]["pages"][2]
    assert body["has_more"] == (len(chunks) > 10)


def test_search_permission_filter_before_ranking(client):
    # 권한 밖 문서는 순위에도 들어가지 않는다. 허용 목록이 비면 결과도 없다 (D-04, D-05)
    engine = client.app.state.engine
    others = [d for d in engine.docs if d != SECURITY]
    q = "개인정보 파일 외부로 보내도 되나요"
    res = client.post("/v1/search", headers=H, json={"query": q, "allowed_doc_ids": others, "limit": 50}).json()
    assert res["results"] and SECURITY not in {x["doc_id"] for x in res["results"]}
    for body in ({"query": q}, {"query": q, "allowed_doc_ids": []}):
        assert client.post("/v1/search", headers=H, json=body).json() == \
            {"results": [], "has_more": False, "not_indexed_doc_ids": []}


def test_search_paging(client):
    engine = client.app.state.engine
    allowed = list(engine.docs)
    total = sum(len(d["chunks"]) for d in engine.docs.values())
    q = {"query": "연차 휴가", "allowed_doc_ids": allowed}
    full = client.post("/v1/search", headers=H, json={**q, "limit": 50}).json()
    assert len(full["results"]) == min(total, 50) and full["has_more"] == (total > 50)
    a = client.post("/v1/search", headers=H, json={**q, "limit": 3}).json()
    b = client.post("/v1/search", headers=H, json={**q, "limit": 3, "offset": 3}).json()
    assert a["has_more"] and a["results"] + b["results"] == full["results"][:6]
    last = client.post("/v1/search", headers=H, json={**q, "limit": 5, "offset": total - 2}).json()
    assert len(last["results"]) == 2 and last["has_more"] is False
    past = client.post("/v1/search", headers=H, json={**q, "offset": total + 5}).json()
    assert past["results"] == [] and past["has_more"] is False
    assert len(client.post("/v1/search", headers=H, json=q).json()["results"]) == min(total, 10)  # 기본 10개


def test_search_not_indexed_doc_ids(client):
    q = {"query": "연차", "allowed_doc_ids": ["없는-1", SECURITY, "없는-2", "없는-1"]}
    body = client.post("/v1/search", headers=H, json=q).json()
    assert body["not_indexed_doc_ids"] == ["없는-1", "없는-2"]  # 요청 순서, 중복 없이
    assert body["results"] and {x["doc_id"] for x in body["results"]} == {SECURITY}


def test_search_reindex_and_delete(client):
    # 같은 doc_id로 다시 색인하면 구절이 새 버전으로 바뀌고, 삭제하면 not_indexed로 나온다
    engine = client.app.state.engine
    q = {"query": "출장비 정산", "allowed_doc_ids": ["s1"]}
    engine.index("s1", "옛 문서", ["출장비 정산은 옛 규정을 따른다"])
    try:
        assert client.post("/v1/search", headers=H, json=q).json()["results"][0]["doc_title"] == "옛 문서"
        engine.index("s1", "새 문서", ["출장비 정산은 새 규정을 따른다"])
        res = client.post("/v1/search", headers=H, json=q).json()["results"]
        assert [(x["doc_title"], x["quote"]) for x in res] == [("새 문서", "출장비 정산은 새 규정을 따른다")]
    finally:
        engine.delete("s1")
    assert client.post("/v1/search", headers=H, json=q).json() == \
        {"results": [], "has_more": False, "not_indexed_doc_ids": ["s1"]}


def test_search_validation_and_token(client):
    assert client.post("/v1/search", json={"query": "연차"}).status_code == 401
    for body, field in (({"query": ""}, "query"), ({"query": "  "}, "query"), ({"query": "가" * 501}, "query"),
                        ({"query": "연차", "limit": 0}, "limit"), ({"query": "연차", "limit": 51}, "limit"),
                        ({"query": "연차", "offset": -1}, "offset")):
        r = client.post("/v1/search", headers=H, json=body)
        assert r.status_code == 400 and r.json()["code"] == "VALIDATION_ERROR"
        assert [e["field"] for e in r.json()["fieldErrors"]] == [field]
    assert client.post("/v1/search", headers=H, json={"query": "연차", "limit": 50}).status_code == 200


def test_eval_counts_top3_and_keeps_raw_score(client):
    """평가 API(F21): 정답 의도가 있는 문항만 포함률에 넣고, 개인정보 문항은 가린 문장만 돌려준다. 기억은 건드리지 않는다."""
    body = ("﻿question,expected_intent\n"
            "연차 어떻게 신청해요,annual_leave\n"
            "점심 메뉴 추천해 줘,답 없음\n"
            "제 번호 010-1234-5678로 연락 주세요,개인정보 경고\n"
            "주차 등록 방법,없는_의도\n")
    r = client.post("/v1/eval", json={"csv": body}, headers=H)
    assert r.status_code == 200
    res = r.json()
    rows = res["rows"]
    assert [x["expected"] for x in rows] == ["annual_leave", "답 없음", "개인정보 경고", "없는_의도"]
    assert res["scored"] == 2 and res["hits"] == int(rows[0]["hit"]) + int(rows[3]["hit"])
    assert rows[0]["hit"] and "annual_leave" in rows[0]["top3"] and len(rows[0]["top3"]) <= 3
    assert rows[2]["status"] == "pii_warning" and "010-1234-5678" not in rows[2]["masked_query"]
    assert rows[2]["top_score"] is None and rows[2]["top3"] == []
    assert res["unknown_intents"] == ["없는_의도"]
    engine = client.app.state.engine
    assert (res["answer_threshold"], res["clarify_threshold"]) == (engine.threshold, engine.clarify_threshold)
    # 원점수 그대로다. 기준값을 바꿔 다시 판정하는 화면이 반올림값으로 비교하지 않게 한다
    assert rows[0]["top_score"] == engine.ask("연차 어떻게 신청해요", list(engine.docs), list(engine.qa))["_top"]
    # 화면의 기준값 미리 보기 규칙(nlpAdminData.simulate)과 서버 판정이 같아야 한다
    for row in rows:
        if row["top_score"] is not None:
            a, c = engine.threshold, engine.clarify_threshold
            want = "answered" if row["top_score"] >= a else "clarify" if row["top_score"] >= c else "no_answer"
            assert row["status"] == want


@pytest.mark.parametrize("body", ["", "q,a\n질문,annual_leave\n", "question,intent\n",
                                  "question,intent\n" + "연차,annual_leave\n" * 201])
def test_eval_rejects_bad_csv(client, body):
    r = client.post("/v1/eval", json={"csv": body}, headers=H)
    assert r.status_code in (400, 422) and r.json()["code"] == "VALIDATION_ERROR"


def test_eval_rejects_unparsable_csv(client):
    """csv 모듈 오류(한 칸이 131072자 초과)는 500이 아니라 입력 오류다."""
    r = client.post("/v1/eval", json={"csv": 'question,intent\n"' + "가" * 140_000 + '",annual_leave\n'}, headers=H)
    assert r.status_code == 400 and r.json()["fieldErrors"][0]["field"] == "csv"


def test_eval_one_at_a_time(client, monkeypatch):
    """평가가 도는 중에 온 평가는 기다리지 않고 503. 겹쳐 돌면 직원 질문이 느려진다."""
    import threading
    started, release = threading.Event(), threading.Event()
    engine = client.app.state.engine
    real_ask = engine.ask

    def slow_ask(*a, **kw):
        started.set()
        release.wait(5)
        return real_ask(*a, **kw)

    monkeypatch.setattr(engine, "ask", slow_ask)
    body = {"csv": "question,intent\n연차 어떻게 신청해요,annual_leave\n"}
    first = {}
    t = threading.Thread(target=lambda: first.setdefault("r", client.post("/v1/eval", json=body, headers=H)))
    t.start()
    assert started.wait(5)
    second = client.post("/v1/eval", json=body, headers=H)
    release.set()
    t.join(10)
    assert second.status_code == 503 and second.json()["code"] == "EVAL_BUSY"
    assert first["r"].status_code == 200
    assert client.post("/v1/eval", json=body, headers=H).status_code == 200  # 끝나면 잠금이 풀린다


def test_eval_top3_ignores_ask_candidates(client, monkeypatch):
    """평가의 상위 3개 포함률은 운영 후보 개수(ASK_CANDIDATES)와 관계없이 실제 상위 3개 의도로 잰다."""
    engine = client.app.state.engine
    body = {"csv": "question,intent\n연차 어떻게 신청해요,annual_leave\n"}
    monkeypatch.setattr(engine, "candidates", 3)
    want = client.post("/v1/eval", json=body, headers=H).json()["rows"][0]["top3"]
    assert len(want) == 3
    for n in (1, 10):
        monkeypatch.setattr(engine, "candidates", n)
        assert client.post("/v1/eval", json=body, headers=H).json()["rows"][0]["top3"] == want


def test_eval_requires_token(client):
    assert client.post("/v1/eval", json={"csv": "question,intent\n연차,annual_leave\n"}).status_code == 401


def test_kb_replace_with_empty_qa(tmp_path, monkeypatch):
    """qa=[]로 PUT /v1/kb를 호출해도 빈 임베딩/vstack 오류가 나지 않고 POST /v1/ask가 정상 동작한다."""
    monkeypatch.setattr(main, "DATA_DIR", tmp_path)

    def strict_embed(texts):
        # 실제 SentenceTransformer.encode([])처럼 빈 입력에 1D 배열을 반환해도 안전해야 한다
        if not texts:
            return np.array([])
        return bigram_embed(texts)

    engine = Engine(strict_embed, PACK / "07_물어보기", threshold=0.5, clarify_threshold=0.3,
                    judge=word_judge, judge_name="word")
    with TestClient(main.create_app(engine)) as c:
        payload = {
            "revision": 1,
            "intents": [
                {"intent_key": "my_tasks", "name": "내 할 일 보기", "business": "",
                 "target_type": "SCREEN", "target": "/my-tasks"},
            ],
            "examples": [
                {"intent_key": "my_tasks", "example": "내 할 일 보여줘"},
            ],
            "qa": [],
        }
        r = c.put("/v1/kb", headers=H, json=payload)
        assert r.status_code == 200
        assert r.json()["qa"] == 0
        assert c.app.state.engine.qa_keys == []
        assert c.app.state.engine.qa_vecs.shape == (0, 512)

        ask_screen = c.post("/v1/ask", headers=H, json={"query": "내 할 일 보여줘"})
        assert ask_screen.status_code == 200
        assert ask_screen.json()["status"] == "answered"
        assert ask_screen.json()["answer"]["type"] == "SCREEN"

        ask_none = c.post("/v1/ask", headers=H, json={"query": "오늘 점심 메뉴 추천", "allowed_qa_keys": ["QA-01"]})
        assert ask_none.status_code == 200
        assert ask_none.json()["status"] == "no_answer"


def test_kb_replace_filters_stale_expansions(tmp_path, monkeypatch):
    """PUT /v1/kb 교체 시 삭제된 Q&A·화면 키의 예상 질문은 제외하고, 새 Q&A는 실시간 벡터로 답한다."""
    monkeypatch.setattr(main, "DATA_DIR", tmp_path)
    exp = tmp_path / "exp.csv"
    exp.write_text(
        "evidence,question\n"
        "QA:QA-01,휴가 신청 방법\n"
        "QA:QA-02,병가 신청 방법\n"
        "SCREEN:my_tasks,내 업무 화면\n"
        "SCREEN:removed_screen,사라진 화면\n"
        "DOC:시험 문서:1,문서 질문\n",
        encoding="utf-8",
    )
    engine = kb_engine(expansions_file=exp)
    assert "QA:QA-01" in engine.expansions and "QA:QA-02" in engine.expansions
    assert "SCREEN:my_tasks" in engine.expansions and "SCREEN:removed_screen" not in engine.expansions
    assert "DOC:시험 문서:1" in engine.expansions

    with TestClient(main.create_app(engine)) as c:
        payload = {
            "revision": 1,
            "intents": [
                {"intent_key": "annual_leave", "name": "연차 신청", "business": "",
                 "target_type": "QA", "target": "QA-01"},
                {"intent_key": "new_qa_intent", "name": "신규 안내", "business": "",
                 "target_type": "QA", "target": "QA-NEW"},
                {"intent_key": "my_tasks", "name": "내 할 일 보기", "business": "",
                 "target_type": "SCREEN", "target": "/my-tasks"},
            ],
            "examples": [
                {"intent_key": "annual_leave", "example": "연차 신청"},
                {"intent_key": "new_qa_intent", "example": "신규 사내 셔틀 안내"},
                {"intent_key": "my_tasks", "example": "내 할 일 보여줘"},
            ],
            "qa": [
                {"qa_key": "QA-01", "business": "", "question": "연차는 어떻게 신청하나요?",
                 "answer": "근태 시스템에서 신청합니다.", "source_doc": "", "source_page": None},
                {"qa_key": "QA-NEW", "business": "", "question": "셔틀버스 시간표는 어디 있나요?",
                 "answer": "사내 포털 공지사항에 있습니다.", "source_doc": "", "source_page": None},
            ],
        }
        r = c.put("/v1/kb", headers=H, json=payload)
        assert r.status_code == 200
        new_exp = c.app.state.engine.expansions
        assert "QA:QA-01" in new_exp
        assert "QA:QA-02" not in new_exp
        assert "SCREEN:my_tasks" in new_exp
        assert "DOC:시험 문서:1" in new_exp

        ask_new = c.post("/v1/ask", headers=H,
                         json={"query": "셔틀버스 시간표는 어디 있나요?", "allowed_qa_keys": ["QA-NEW"]})
        assert ask_new.status_code == 200
        assert ask_new.json()["status"] == "answered"
        assert ask_new.json()["answer"]["qa_key"] == "QA-NEW"


def test_index_rejects_invalid_doc_id_and_oversized_pdf(client, monkeypatch):
    """POST /v1/index는 공백/길이 초과 doc_id(400)와 최대 크기 초과 PDF(413)를 거절한다."""
    for bad_id in ("", "   ", "d" * (main.DOC_ID_MAX_LEN + 1)):
        r = client.post("/v1/index", headers=H, data={"doc_id": bad_id, "title": "제목"},
                        files={"file": ("a.pdf", b"%PDF-1.4", "application/pdf")})
        assert r.status_code == 400
        body = r.json()
        assert body["code"] == "VALIDATION_ERROR"
        assert [e["field"] for e in body["fieldErrors"]] == ["doc_id"]

    monkeypatch.setattr(main, "MAX_PDF_BYTES", 64)
    r = client.post("/v1/index", headers=H, data={"doc_id": "big-doc", "title": "큰 문서"},
                    files={"file": ("big.pdf", b"x" * 65, "application/pdf")})
    assert r.status_code == 413
    body = r.json()
    assert body["code"] == "PAYLOAD_TOO_LARGE"
    assert body["fieldErrors"][0]["field"] == "file"
    assert "big-doc" not in client.app.state.engine.docs and not main._doc_file("big-doc").exists()


def test_unhandled_exception_returns_structured_500(monkeypatch, caplog):
    """처리되지 않은 예외는 스택·내부 문구를 숨기고 Spring 형식의 500 JSON 오류를 반환한다."""
    engine = kb_engine()
    monkeypatch.setattr(engine, "ask", lambda *a, **kw: (_ for _ in ()).throw(RuntimeError("secret-boom")))
    with TestClient(main.create_app(engine), raise_server_exceptions=False) as c:
        with caplog.at_level("ERROR", logger="nlp"):
            r = c.post("/v1/ask", headers=H, json={"query": "연차 어떻게 신청해요"})
    assert r.status_code == 500
    assert r.json() == {"code": "INTERNAL_ERROR", "message": "서버 오류가 발생했습니다.", "fieldErrors": []}
    assert "secret-boom" not in r.text
    assert "unhandled error" in caplog.text


def test_conversation_state_is_bounded(monkeypatch):
    """misses·last 대화 상태는 상한을 넘으면 가장 오래된 대화부터 제거된다."""
    monkeypatch.setattr(main, "CONVERSATION_MAX_ENTRIES", 3)
    engine = kb_engine()
    seen_prev: dict[str, list] = {}
    real_ask = engine.ask

    def spy_ask(q, d, k, previous=None):
        seen_prev.setdefault(q, []).append(previous)
        return real_ask(q, d, k, previous)

    monkeypatch.setattr(engine, "ask", spy_ask)
    with TestClient(main.create_app(engine)) as c:
        def ask_miss(cid, q="오늘 점심 메뉴 추천"):
            return c.post("/v1/ask", headers=H, json={"query": q, "conversation_id": cid}).json()

        # 4개 대화를 넣으면 상한 3 때문에 가장 오래된 c1이 misses·last에서 밀려난다
        for cid in ("c1", "c2", "c3", "c4"):
            assert ask_miss(cid)["guide"]["kind"] == "rephrase"

        # c1은 제거되어 첫 답 없음(rephrase)이고 직전 문맥도 없다
        assert ask_miss("c1", q="c1-check")["guide"]["kind"] == "rephrase"
        assert seen_prev["c1-check"] == [None]

        # c4는 유지되어 연속 두 번째 답 없음(contact)이고 직전 문맥도 남아 있다
        assert ask_miss("c4", q="c4-check")["guide"]["kind"] == "contact"
        assert seen_prev["c4-check"][0] is not None and seen_prev["c4-check"][0][0] == "오늘 점심 메뉴 추천"

