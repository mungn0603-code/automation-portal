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


def test_doc_rule_answers_when_scores_fail(tmp_path):
    # 점수 판정에 떨어지면 구절 규칙으로 그 문서 쪽 원문을 준다. 허용 문서 밖이면 주지 않는다 (D-55)
    import os
    os.environ.setdefault("NLP_SERVICE_TOKEN", "test-token")
    from tests.test_api import PACK, bigram_embed
    from app.engine import Engine, rule_matches
    from app.main import seed_docs
    assert rule_matches({"any": [["발송", "보내"], ["택배", "우편"]]}, "우편 발송은 어떻게 해요")
    assert not rule_matches({"any": [["발송", "보내"], ["택배", "우편"]]}, "택배 보관함이 꽉 차면")
    assert rule_matches({"all": ["앞으로"], "any": ["마감"]}, "앞으로 2주 마감")
    rules = tmp_path / "rules.yaml"
    rules.write_text("rules:\n  - doc: 사내 생활 안내서 (예시)\n    page: 2\n    any: [[발송], [우편]]\n", encoding="utf-8")
    engine = Engine(bigram_embed, PACK / "07_물어보기", threshold=0.99, doc_threshold=0.99, rules_file=rules)
    seed_docs(engine, PACK / "08_문서")
    q = "우편 발송은 어떻게 해요"
    r = engine.ask(q, list(engine.docs), list(engine.qa))
    assert r["status"] == "answered" and r["answer"]["rule"] and {p["page"] for p in r["answer"]["passages"]} == {2}
    others = [d for d, v in engine.docs.items() if v["title"] != "사내 생활 안내서 (예시)"]
    assert engine.ask(q, others, list(engine.qa))["status"] != "answered"


def test_doc_intent_rule_passage_skips_answerable_check(tmp_path):
    # DOC 의도에서 구절 규칙으로 찾은 구절은 재순위 점수가 낮아서 온 것이라 답할 수 있나로 다시 막지 않는다 (D-55)
    import os
    os.environ.setdefault("NLP_SERVICE_TOKEN", "test-token")
    from tests.test_api import PACK, bigram_embed
    from app.engine import Engine
    from app.main import seed_docs
    rules = tmp_path / "rules.yaml"
    rules.write_text("rules:\n  - doc: 정보 보안 수칙 (예시)\n    page: 3\n    any: [밖으로]\n", encoding="utf-8")
    engine = Engine(bigram_embed, PACK / "07_물어보기", threshold=0.5, doc_threshold=0.0, rules_file=rules,
                    answer_scorer=lambda pairs: [0.0] * len(pairs), answerable_threshold=0.27, doc_rerank_threshold=0.82)
    seed_docs(engine, PACK / "08_문서")
    q = "참여자 명단 파일 밖으로 보내도 돼요"  # privacy 의도 예시 그대로라 1위가 privacy다
    r = engine.ask(q, list(engine.docs), list(engine.qa))
    assert r["intent"] == "privacy" and r["status"] == "answered" and r["answer"]["rule"]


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
