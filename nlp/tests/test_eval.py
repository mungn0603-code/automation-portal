"""평가 판정·채점 확인 (근거 우선, D-69)."""
from eval.run_eval import FAR_CLARIFY_MAX, NO_ANSWER, PII, choose, correct, decide, gold_refs, read_questions, recall, report, summarize

ROW = {"question": "q", "expected": "x", "pii": False, "gold": "QA:QA-01;DOC:문서A:2",
       "retrieved": [("DOC:문서A:2", 0.8), ("QA:QA-01", 0.7), ("QA:QA-02", 0.6)],
       "judged": [("QA:QA-02", 0.6), ("DOC:문서A:2", 0.3), ("QA:QA-01", 0.1)]}


def test_decide_bands():
    assert decide(ROW, 0.5, 0.2) == ("answered", ["QA:QA-02"])  # 판정 점수 1위로 즉답
    assert decide(ROW, 0.7, 0.2) == ("clarify", ["QA:QA-02", "DOC:문서A:2"])  # 되묻기 기준 이상만 후보
    assert decide(ROW, 0.7, 0.0, n=1) == ("clarify", ["QA:QA-02"])  # 후보 수 상한
    assert decide(ROW, 0.7, 0.65) == ("no_answer", [])
    assert decide({**ROW, "judged": []}, 0.5, 0.2) == ("no_answer", [])
    assert decide({**ROW, "pii": True}, 0.5, 0.2) == ("pii_warning", [])


def test_correct_by_content():
    assert not correct(ROW, "answered", ["QA:QA-02"])  # 다른 근거면 오답
    assert correct(ROW, "answered", ["DOC:문서A:2"])
    assert correct(ROW, "clarify", ["QA:QA-02", "QA:QA-01"])  # 후보에 정답 근거가 있으면 정답
    assert not correct(ROW, "no_answer", [])
    none = {**ROW, "gold": ""}  # 답 근거 없음: 즉답만 틀린다
    assert correct(none, "clarify", ["QA:QA-02"]) and correct(none, "no_answer", []) and not correct(none, "answered", ["x"])
    assert correct({**ROW, "expected": "개인정보 경고"}, "pii_warning", [])


def test_gold_refs():
    assert gold_refs({}, True) == "SCREEN"
    assert gold_refs({"expected_qa": "QA-10;QA-10b", "expected_doc": "B", "expected_page": "2;3"}, False) \
        == "QA:QA-10;QA:QA-10b;DOC:B:2;DOC:B:3"
    assert gold_refs({"expected_qa": "", "expected_doc": "", "expected_page": ""}, False) == ""


def test_recall_and_summary():
    assert recall([ROW], "retrieved", 1) == (1, 1) and recall([ROW], "judged", 1) == (0, 1)
    assert recall([ROW], "judged", 2) == (1, 1)
    s = summarize([ROW, {**ROW, "expected": "답 없음", "gold": ""}], 0.5, 0.2)
    assert s["즉답 정답률"] == (0, 1) and s["답 있음 오답률"] == (1, 1) and s["답 없음 즉답률"] == (1, 1)
    assert summarize([ROW], 0.7, 0.2)["최종 정답률"] == (1, 1)  # 되묻기 후 정답도 최종 정답


def test_choose_keeps_constraints():
    near = [{**ROW, "expected": "답 없음", "gold": "", "judged": [("QA:QA-09", 0.4)]}]
    far = [{**ROW, "expected": "답 없음", "gold": "", "judged": [("QA:QA-09", 0.2)]}] * (FAR_CLARIFY_MAX + 1)
    (a, c), n = choose([ROW], near, far)
    assert n and a > 0.6 and c > 0.2  # near 즉답 0(a > 0.4), 개발용 오답 0(a > 0.6), far 되묻기 상한(c > 0.2)
    assert decide(ROW, a, c)[0] == "clarify"  # 최종 정답이 가장 많은 조합: 후보에 정답 근거가 들어간다


def test_questions_set_intent_column_and_unknown_gold(tmp_path):
    # 운영 측 형식 question,intent를 받고, 답 내용 정답을 모르는 행(gold None)은 내용 지표에서 뺀다
    p = tmp_path / "ops.csv"
    p.write_text("question,intent\n연차 며칠이에요,annual_leave\n", encoding="utf-8")
    assert read_questions(p) == [{"expected_intent": "annual_leave", "question": "연차 며칠이에요", "intent": "annual_leave"}]
    s = summarize([ROW, {**ROW, "gold": None}], 0.5, 0.2)
    assert s["답 있음 오답률"] == (1, 1) and s["전체 오답률"] == (1, 1) and s["답 없음 즉답률"] == (0, 0)


def test_report_without_answerable_questions():
    """--questions 세트가 답 없음·개인정보 문항뿐이어도 보고서가 끝까지 나온다 (PR #42 리뷰)."""
    rows = [{**ROW, "expected": NO_ANSWER, "gold": "", "top3": [], "ms": 1.0},
            {**ROW, "expected": PII, "gold": "", "pii": True, "top3": [], "ms": 1.0}]
    lines = report("test", rows, {"oos_near": rows, "oos_far": rows}, 0.5, 0.2, 0.6, 0.2, None, 0,
                   "fp", "m", "", None, 0.5, 0.0, (None, None, None))
    assert any("평가 대상 없음" in line for line in lines) and not any("AUROC" in line for line in lines)
    assert "## 한계" in lines
