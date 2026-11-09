"""구절 검색 지표 계산 확인 (detail.md W-07 검증: 정답 순위 [1, 3, 없음] → MRR 0.444)."""
from eval.run_eval import hit_rank, mrr, ndcg


def test_mrr_ndcg():
    assert round(mrr([1, 3, 0]), 3) == 0.444
    assert mrr([]) == 0.0
    assert round(ndcg([1, 3, 0]), 3) == 0.5  # (1 + 1/log2(4) + 0) / 3


def test_hit_rank_any_expected_page():
    ps = [{"title": "A", "page": 1}, {"title": "B", "page": 2}, {"title": "A", "page": 3}]
    assert hit_rank(ps, "A", "3") == 3
    assert hit_rank(ps, "A", "2;3") == 3
    assert hit_rank(ps, "B", "2;3") == 2
    assert hit_rank(ps, "C", "1") == 0


def test_answer_ok_content():
    from eval.run_eval import answer_ok, gold_refs
    gold = {"expected_qa": "", "expected_doc": "문서A", "expected_page": "2;3"}
    row = {"expected": "x", "top3": "x;y;z", "gold_refs": gold_refs(gold, False),
           "top_ref": "QA:QA-01", "pass_ref": "DOC:문서A:3", "pick_ok": False}
    assert not answer_ok(row, "answered", "x")  # 의도는 맞아도 Q&A 답 내용이 다르면 오답
    assert answer_ok(row, "answered", None)  # 기대 쪽 구절이면 정답
    assert not answer_ok(row, "clarify", None)  # 골라도 틀린 답
    assert answer_ok({**row, "pick_ok": True}, "clarify", None)  # 후보에 있고 고르면 맞는 답
    assert not answer_ok({**row, "pick_ok": True, "top3": "y;z;w"}, "clarify", None)
    nogold = {**row, "gold_refs": ""}  # 답 근거가 없으면 답 없음처럼 본다
    assert answer_ok(nogold, "clarify", None) and not answer_ok(nogold, "answered", "x")
    assert gold_refs(None, True) == "SCREEN"
    assert gold_refs({"expected_qa": "QA-10;QA-10b", "expected_doc": "B", "expected_page": "2"}, False) \
        == "QA:QA-10;QA:QA-10b;DOC:B:2"


def test_qa_falls_back_to_source_doc_passage():
    # Q&A 답이 질문에 맞지 않으면 그 Q&A 출처 문서의 구절로 답한다 (D-50). 구절도 미달이면 되묻는다
    import os
    os.environ.setdefault("NLP_SERVICE_TOKEN", "test-token")
    from tests.test_api import PACK, bigram_embed
    from app.engine import Engine
    from app.main import seed_docs
    qa_low = lambda pairs: [0.0 if "반차" in text else 0.9 for _, text in pairs]  # QA-01 답에는 "반차"가 있다
    engine = Engine(bigram_embed, PACK / "07_물어보기", threshold=0.5, doc_threshold=0.0,
                    answer_scorer=qa_low, answerable_threshold=0.5, doc_rerank_threshold=0.7)
    seed_docs(engine, PACK / "08_문서")
    q = "연차 어떻게 신청해요"
    r = engine.ask(q, list(engine.docs), list(engine.qa))
    assert r["status"] == "answered" and r["intent"] == "annual_leave" and r["answer"]["type"] == "DOC"
    assert {p["title"] for p in r["answer"]["passages"]} == {engine.qa["QA-01"]["source_doc"]}  # 출처 문서 안에서만
    engine.doc_rerank_threshold = 0.95  # 구절도 미달이면 되묻는다
    assert engine.ask(q, list(engine.docs), list(engine.qa))["status"] == "clarify"
    # 사용자가 고른 의도는 구절이 미달이어도 Q&A 답을 준다 (D-42)
    r = engine.ask(q, list(engine.docs), list(engine.qa), "annual_leave")
    assert r["status"] == "answered" and r["answer"]["qa_key"] == "QA-01"


def test_spec_format_eval_set(tmp_path):
    # 운영 측 평가 세트(명세 코드 7: question,intent)는 답 내용 정답이 없어 의도 기준으로 잰다
    from eval.run_eval import answer_ok, read_questions, summarize
    f = tmp_path / "ops.csv"
    f.write_text("question,intent\n연차 신청,annual_leave\n", encoding="utf-8-sig")
    assert read_questions(f) == [{"expected_intent": "annual_leave", "question": "연차 신청", "intent": "annual_leave"}]
    row = {"expected": "annual_leave", "top3": "sick_leave;annual_leave;x", "pii": False}
    assert answer_ok(row, "answered", "annual_leave") and not answer_ok(row, "answered", "sick_leave")
    assert answer_ok(row, "clarify", None)  # 후보에 정답 의도가 있으면 정답
    assert not answer_ok({**row, "top3": "a;b;c"}, "clarify", None)
    assert not answer_ok(row, "answered", None)  # 의도 없는 구절 답은 확인할 수 없어 오답
    assert summarize([{**row, "base_score": 0.9, "base_intent": "annual_leave", "top_intent": "annual_leave",
                       "base_margin": 0.1, "top_ref": "QA:QA-01"}], 0.7, 0.0)["즉답 정답률"] == 100


def test_mixed_set_separates_no_gold_info_from_no_evidence():
    # 정답표에 없는 질문(gold_refs 없음)은 의도 기준, 정답표에 있는데 칸이 빈 질문(gold_refs "")은 답 근거 없음
    from eval.run_eval import answer_ok, answerable, summarize
    base = {"expected": "annual_leave", "top3": "annual_leave;x;y", "pii": False, "base_score": 0.9,
            "base_intent": "annual_leave", "top_intent": "annual_leave", "base_margin": 0.1, "top_ref": "QA:QA-01",
            "pass_ref": "", "pick_ok": False}
    noinfo = dict(base)
    noevid = {**base, "gold_refs": ""}
    content = {**base, "gold_refs": "QA:QA-01"}
    assert answerable(noinfo) and not answerable(noevid)
    assert answer_ok(noinfo, "answered", "annual_leave") and not answer_ok(noinfo, "no_answer", None)
    assert not answer_ok(noevid, "answered", "annual_leave") and answer_ok(noevid, "no_answer", None)
    s = summarize([noinfo, content, noevid], 0.7, 0.0)
    assert s["즉답 정답률"] == 100 and s["답 없음 거절률"] == 0  # 답 있음 2건 모두 정답, 답 근거 없음 1건은 즉답
