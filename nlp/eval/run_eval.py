"""물어보기 평가. 더미팩 eval_questions.csv로 분류·판정을 재고 결과 CSV와 보고서를 남긴다.

성능 측정은 원본 73문항으로 하고, 범위 밖은 oos_near·oos_far 각 50건으로 잰다 (D-41).

    python -m eval.run_eval [--model dragonkue/BGE-m3-ko]  # 73문항 + 범위 밖 두 세트 AUROC
    python -m eval.run_eval --questions eval/oos_near.csv  # 범위 밖 세트 하나의 판정 상세 (oos_far도 같다)
"""
import argparse
import csv
import sys
import json
import os
import time
from datetime import date
from pathlib import Path

import numpy as np
from sklearn.metrics import roc_auc_score

from app.engine import PASSAGE_TOP, Engine, has_pii
from app.kb import read_csv
from app.main import (ANSWER_RERANKER, ANSWER_RERANKER_REVISION, ASK_ANSWERABLE_THRESHOLD,
                      ASK_CLARIFY_THRESHOLD, ASK_THRESHOLD, DOC_RERANK_THRESHOLD, DOC_THRESHOLD,
                      DOC_THRESHOLD_NO_RERANKER, EMBEDDING_PREFIX,
                      EMBEDDING_MODEL, EMBEDDING_REVISION, load_embedder, load_reranker, seed_docs)

PACK = Path(os.environ.get("DUMMY_PACK_DIR",
                           Path(__file__).resolve().parents[2] / "seed" / "dummy-pack"))
NO_ANSWER, PII = "답 없음", "개인정보 경고"
EVAL_DIR = Path(__file__).resolve().parent


INF = float("inf")
SPEC_TOP3 = 0.8  # 명세 합격 기준: 의도 상위 3개 포함률 0.8 이상


def decide(row: dict, t: float, dt: float, m: float = 0.0, c: float = INF, r: float = -INF,
           dr: float | None = None) -> tuple[str, str | None, str]:
    """기록된 점수로 임계값별 판정과 내보낼 답 내용을 다시 계산한다 (engine.ask와 같은 규칙, D-39, D-42, D-50).

    r은 답할 수 있나 기준, dr은 구절 재순위 기준이다. dr이 None이면 구절은 코사인(dt)만 본다(재순위 끔).
    돌려주는 세 번째 값은 내보낼 답 내용(answer_ref)이다. 기록이 없으면 빈 문자열.
    """
    if row["pii"]:
        return "pii_warning", None, ""
    on = dr is not None
    ref = lambda k: row.get(f"{k}_rr", row.get(k, "")) if on else row.get(k, "")
    gate = lambda cos, rr, cos_default: row.get(cos, cos_default) >= dt and (not on or row.get(rr, -INF) >= dr)
    scope = row["base_score"]  # 다룰 수 있나: 순서 조정 전 코사인 최고점
    sure = row["top_intent"] == row["base_intent"] and row["base_margin"] >= m  # 어느 의도인가
    if scope >= t and sure:
        # DOC 의도만 target 값이 있다. QA·화면은 구절 기준과 무관 (R-13)
        target_ok = row.get("target_passage", INF) >= dt and (not on or row.get("target_rr", INF) >= dr)
        if target_ok:
            # 재순위가 켜지면 DOC 의도 답은 재순위 최고 구절이라 그 점수로 본다
            if (row["target_rr"] if on and "target_rr" in row else row.get("answer_score", 1.0)) < r:
                if gate("src_cos", "src_rr", -1.0):  # Q&A 답이 안 맞으면 출처 문서 구절 (D-50)
                    return "answered", row["top_intent"], ref("src_ref")
                return "clarify", None, ""  # 주제·의도는 맞지만 답이 질문에 답하지 않는다
            return "answered", row["top_intent"], ref("top_ref")
    elif scope >= t or scope >= c:  # 다룰 수 있는데 의도가 불확실, 또는 되묻기 구간
        return "clarify", None, ""
    if gate("passage_score", "pass_rr", -1.0):
        return "answered", None, ref("pass_ref")  # 문서 구절 답변
    return "no_answer", None, ""


def judge(row: dict, *cfg) -> tuple[str, str | None]:
    """decide의 판정만. cfg는 t, dt, m, c, r, dr."""
    return decide(row, *cfg)[:2]


def is_correct(expected: str, status: str, intent: str | None) -> bool:
    if expected == PII:
        return status == "pii_warning"
    if expected == NO_ANSWER:
        return status in ("no_answer", "clarify")  # 되묻기는 틀린 답을 단정하지 않는다
    return status == "answered" and intent == expected


def outcome(expected: str, status: str, intent: str | None) -> str:
    """기준선과 비교할 때 쓰는 판정 이름. 범위 밖 되묻기도 정답이 아니라 후보로 센다."""
    if status == "clarify":
        return "후보"
    if is_correct(expected, status, intent):
        return "정답"
    return "거절" if status == "no_answer" else "오답"


def answer_ref(answer: dict | None) -> str:
    """답의 내용 식별자. Q&A는 키, 문서 구절은 1위 구절의 문서·쪽, 화면 이동은 SCREEN."""
    if not answer:
        return ""
    if answer["type"] == "QA":
        return f"QA:{answer['qa_key']}"
    if answer["type"] == "DOC":
        p = answer["passages"][0]
        return f"DOC:{p['title']}:{p['page']}"
    return "SCREEN"


def gold_refs(gold: dict | None, screen: bool) -> str:
    """정답으로 인정할 답 내용. 기대 Q&A 중 하나, 또는 기대 문서·쪽 구절 중 하나 (eval_answers.csv)."""
    if screen:
        return "SCREEN"
    if not gold:
        return ""
    refs = [f"QA:{k}" for k in gold["expected_qa"].split(";") if k]
    refs += [f"DOC:{gold['expected_doc']}:{pg}" for pg in gold["expected_page"].split(";") if gold["expected_doc"] and pg]
    return ";".join(refs)


def answer_ok(row: dict, status: str, intent: str | None, ref: str | None = None) -> bool:
    """답 내용 기준 정답. 즉답은 내보낸 답이 기대 Q&A·문서·쪽과 맞아야 하고, 되묻기는 후보에 정답 의도가 있고
    사용자가 그것을 골랐을 때 받는 답이 맞으면 정답이다. 답 근거가 없는 질문은 답 없음처럼 즉답하지 않아야 맞다.
    답 내용 기록이 없는 행(답 내용 정답이 없는 세트)은 의도 기준이다. 되묻기는 후보에 정답 의도가 있으면 정답이다."""
    if "gold_refs" not in row:
        if status == "clarify" and row["expected"] not in (NO_ANSWER, PII):
            return row["expected"] in row["top3"].split(";")
        return is_correct(row["expected"], status, intent)
    expected = row["expected"]
    if expected == PII:
        return status == "pii_warning"
    if expected == NO_ANSWER or not row["gold_refs"]:
        return status in ("no_answer", "clarify")
    gold = row["gold_refs"].split(";")
    if status == "answered":
        return (ref if ref is not None else row["top_ref"] if intent else row["pass_ref"]) in gold
    if status == "clarify":
        return expected in row["top3"].split(";") and row["pick_ok"]
    return False


def answerable(row: dict) -> bool:
    """답 내용 기준으로 답이 있는 질문인가. 기록이 없으면 의도 기준."""
    if row["expected"] in (NO_ANSWER, PII):
        return False
    return bool(row["gold_refs"]) if "gold_refs" in row else True


def read_questions(path: Path) -> list[dict]:
    """평가 질문. 운영 측 형식(명세 코드 7의 `question,intent`)도 받는다. 열 이름은 `expected_intent`로 맞춘다."""
    return [{"expected_intent": q.get("intent", ""), **q} for q in read_csv(path)]


def hit_rank(passages: list[dict], doc: str, pages: str) -> int:
    """기대 문서·쪽(여러 쪽이면 그중 하나)과 맞는 첫 구절의 순위. 없으면 0."""
    want = {(doc, int(p)) for p in pages.split(";")}
    return next((i for i, p in enumerate(passages, start=1) if (p["title"], p["page"]) in want), 0)


def mrr(ranks: list[int]) -> float:
    """순위 0은 못 찾음. [1, 3, 0] → 0.444"""
    return float(np.mean([1 / r if r else 0.0 for r in ranks])) if ranks else 0.0


def ndcg(ranks: list[int]) -> float:
    """정답 구절 1개, 이진 관련도라 IDCG=1이다. 순위 0은 못 찾음. [1, 3, 0] → 0.5"""
    return float(np.mean([1 / np.log2(r + 1) if r else 0.0 for r in ranks])) if ranks else 0.0




# 즉답할 의도에 따라 달라지는 기록. 1위가 뒤집힌 행은 코사인 1위 의도 값을 base_ 접두어로 따로 남긴다
INTENT_KEYS = ("target_passage", "answer_score", "target_rr", "top_ref_rr", "src_cos", "src_rr", "src_ref")


def cosine_row(r: dict) -> dict:
    """순서 조정(규칙)을 뺀 순수 코사인 기록. 답·점수도 코사인 1위 의도의 것으로 바꾼다."""
    out = {**r, "top_intent": r["base_intent"], "top_score": r["base_score"], "top_margin": r["base_margin"],
           **({"top_ref": r["base_ref"]} if "base_ref" in r else {})}
    if r["base_intent"] != r["top_intent"]:
        for k in INTENT_KEYS:  # 조정 후 의도 값을 지운다. 코사인 1위 의도에 없는 값(예: QA 의도의 target_rr)이 남지 않게
            out.pop(k, None)
            if f"base_{k}" in r:
                out[k] = r[f"base_{k}"]
    return out


def changes(rows: list[dict], base: tuple, cur: tuple) -> list[tuple[dict, str, str]]:
    """기준선(순수 코사인, base 설정)과 현재 설정의 판정이 달라진 문항."""
    out = []
    for r in rows:
        raw = cosine_row(r)
        before = outcome(r["expected"], *judge(raw, *base))
        after = outcome(r["expected"], *judge(r, *cur))
        if before != after or (after == "오답" and raw["top_intent"] != r["top_intent"]):
            out.append((r, before, after))
    return out


def summarize(rows: list[dict], t: float, dt: float, m: float = 0.0, c: float = float("inf"),
              r: float = float("-inf"), dr: float | None = None) -> dict:
    """답 내용 기준 지표 (answer_ok). 되묻기는 고르면 맞는 답을 받을 때 정답으로 센다."""
    ans = [x for x in rows if answerable(x)]
    none = [x for x in rows if x["expected"] != PII and not answerable(x)]
    pii = [x for x in rows if x["expected"] == PII]
    j = {id(x): decide(x, t, dt, m, c, r, dr) for x in rows}
    ok = {id(x): answer_ok(x, *j[id(x)]) for x in rows}
    st = lambda x: j[id(x)][0]
    pct = lambda xs, f: 100 * sum(map(f, xs)) / len(xs) if xs else 0.0
    return {
        "최종 정답률": pct(ans, lambda x: ok[id(x)]),
        "즉답 정답률": pct(ans, lambda x: ok[id(x)] and st(x) == "answered"),
        "되묻기 후 정답률": pct(ans, lambda x: ok[id(x)] and st(x) == "clarify"),
        "답 있음 오답률": pct(ans, lambda x: st(x) == "answered" and not ok[id(x)]),
        "되묻기 실패율": pct(ans, lambda x: st(x) == "clarify" and not ok[id(x)]),
        "답 있음 거절률": pct(ans, lambda x: st(x) == "no_answer"),
        "답 없음 거절률": pct(none, lambda x: st(x) == "no_answer"),
        "답 없음 되묻기율": pct(none, lambda x: st(x) == "clarify"),
        "개인정보 경고율": pct(pii, lambda x: st(x) == "pii_warning"),
        "전체 되묻기율": pct(rows, lambda x: st(x) == "clarify"),
        "전체 오답률": pct(rows, lambda x: st(x) == "answered" and not ok[id(x)]),
        "전체 정답률": pct(rows, lambda x: ok[id(x)]),
    }


def histogram(values: list[float], edges: list[float]) -> list[int]:
    """구간별 건수. i번 칸은 edges[i-1] 이상 edges[i] 미만이고, 첫 칸은 아래로, 마지막 칸은 위로 열려 있다."""
    counts = [0] * (len(edges) + 1)
    for v in values:
        counts[int(np.searchsorted(edges, v, side="right"))] += 1
    return counts


def bin_labels(edges: list[float]) -> list[str]:
    return [f"< {edges[0]:g}"] + [f"{lo:g} ~ {hi:g}" for lo, hi in zip(edges, edges[1:])] + [f">= {edges[-1]:g}"]


def confusions(rows: list[dict]) -> list[tuple[str, str, str, int]]:
    """답 있는 질문 중 코사인 1위나 순서 조정 후 1위가 틀린 (기대, 코사인 1위, 조정 후 1위) 조합과 건수. 임계값과 무관하다."""
    pairs: dict[tuple[str, str, str], int] = {}
    for r in rows:
        if r["expected"] in (NO_ANSWER, PII) or r["expected"] == r["base_intent"] == r["top_intent"]:
            continue
        key = (r["expected"], r["base_intent"], r["top_intent"])
        pairs[key] = pairs.get(key, 0) + 1
    return sorted(((*k, n) for k, n in pairs.items()), key=lambda x: (-x[3], x[:3]))


def per_intent(rows: list[dict], *cfg) -> dict[str, dict[str, int]]:
    """의도별 건수. cfg는 judge의 t, dt, m, c, r, dr. "다른 질문이 이 의도로 즉답"은 기대가 다른 질문(답 없음 포함)이 이 의도로 즉답된 건수."""
    out: dict[str, dict[str, int]] = {}
    blank = lambda: {"질문": 0, "코사인 1위 맞음": 0, "조정 후 1위 맞음": 0, "즉답 정답": 0,
                     "되묻기": 0, "거절": 0, "다른 의도로 즉답": 0, "다른 질문이 이 의도로 즉답": 0}
    for r in rows:
        if r["expected"] == PII:
            continue
        st, it = judge(r, *cfg)
        if st == "answered" and it and it != r["expected"]:
            out.setdefault(it, blank())["다른 질문이 이 의도로 즉답"] += 1
        if r["expected"] == NO_ANSWER:
            continue
        s = out.setdefault(r["expected"], blank())
        s["질문"] += 1
        s["코사인 1위 맞음"] += r["base_intent"] == r["expected"]
        s["조정 후 1위 맞음"] += r["top_intent"] == r["expected"]
        s["즉답 정답"] += st == "answered" and it == r["expected"]
        s["되묻기"] += st == "clarify"
        s["거절"] += st == "no_answer"
        s["다른 의도로 즉답"] += st == "answered" and it != r["expected"]
    return dict(sorted(out.items()))


def rss_gib() -> float | None:
    """현재 프로세스 상주 메모리(GiB). psutil이 없으면 None."""
    try:
        import psutil
    except ImportError:
        return None
    return psutil.Process().memory_info().rss / 2**30


def peak_rss_gib() -> float | None:
    """프로세스 최대 상주 메모리(GiB). Windows는 peak_wset, macOS·Linux는 ru_maxrss."""
    try:
        import resource
        peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
        return peak / 2**30 if sys.platform == "darwin" else peak / 2**20
    except ImportError:
        try:
            import psutil
        except ImportError:
            return None
        return getattr(psutil.Process().memory_info(), "peak_wset", 0) / 2**30


def fmt_gib(v: float | None) -> str:
    return f"{v:.2f}GiB" if v is not None else "측정 안 됨(psutil 없음)"


def cached(scorer):
    """같은 (질문, 원문) 쌍을 여러 경로에서 다시 읽으므로 점수를 기억한다. 평가 전용, 결과는 같다."""
    memo: dict[tuple[str, str], float] = {}

    def score(pairs):
        todo = [p for p in dict.fromkeys(pairs) if p not in memo]
        if todo:
            memo.update(zip(todo, (float(x) for x in scorer(todo))))
        return np.array([memo[p] for p in pairs])
    return score


def settings_threshold() -> float:
    """더미팩 settings.json이 준 의도 임계값. 보고서는 현재 설정을 항상 이 값과 비교한다."""
    settings = json.loads((PACK / "06_설정" / "settings.json").read_text(encoding="utf-8-sig"))
    return settings["ask_confidence_threshold"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=EMBEDDING_MODEL)
    ap.add_argument("--revision", help="모델 커밋 해시. 기본 모델은 서비스와 같은 값, 다른 모델은 최신")
    ap.add_argument("--threshold", type=float, default=ASK_THRESHOLD)
    ap.add_argument("--clarify-threshold", type=float, default=ASK_CLARIFY_THRESHOLD)
    ap.add_argument("--doc-threshold", type=float, default=DOC_THRESHOLD)
    ap.add_argument("--doc-rerank-threshold", type=float, default=DOC_RERANK_THRESHOLD, help="구절 재순위 기준 dr (D-50)")
    ap.add_argument("--margin", type=float, default=0.0)
    rules = PACK / "07_물어보기" / "intent_definitions.yaml"
    ap.add_argument("--rules", type=lambda s: Path(s) if s else None, default=rules if rules.exists() else None,
                    help="기본은 지식 폴더의 규칙 파일(없으면 끔). 의도 정의 파일 (D-63)")
    ap.add_argument("--reranker", default=ANSWER_RERANKER, help="답할 수 있나 판정 모델. 빈 값이면 끈다")
    ap.add_argument("--reranker-revision", help="기본 모델은 서비스와 같은 값, 다른 모델은 최신")
    ap.add_argument("--answerable-threshold", type=float, default=ASK_ANSWERABLE_THRESHOLD)
    ap.add_argument("--embedding-prefix", help='기본 모델은 서비스와 같은 값(EMBEDDING_PREFIX), 다른 모델은 빈 값. e5 계열은 "query: "')
    ap.add_argument("--tag", default="", help="실험 결과 파일이 덮어쓰이지 않게 이름에 붙인다")
    ap.add_argument("--questions", type=Path, default=PACK / "07_물어보기" / "eval_questions.csv")
    ap.add_argument("--oos", type=Path, nargs="*", default=[EVAL_DIR / "oos_near.csv", EVAL_DIR / "oos_far.csv"],
                    help="AUROC의 음성(답하면 안 되는 질문) 세트")
    args = ap.parse_args()

    revision = args.revision or (EMBEDDING_REVISION if args.model == EMBEDDING_MODEL else None)
    model_id = f"{args.model}@{revision or 'latest'}"
    mem_start = rss_gib()
    prefix = args.embedding_prefix if args.embedding_prefix is not None else (EMBEDDING_PREFIX if args.model == EMBEDDING_MODEL else "")
    embed = load_embedder(args.model, revision, prefix)
    rr_rev = args.reranker_revision or (ANSWER_RERANKER_REVISION if args.reranker == ANSWER_RERANKER else None)
    reranker_id = f"{args.reranker}@{rr_rev or 'latest'}" if args.reranker else ""
    engine = Engine(embed, PACK / "07_물어보기", args.threshold, args.doc_threshold, margin=args.margin,
                    clarify_threshold=args.clarify_threshold, model=f"{model_id}|{prefix}",  # 서비스 지문과 같은 형식
                    rules_file=args.rules,
                    answer_scorer=cached(load_reranker(args.reranker, rr_rev)) if args.reranker else None,
                    answerable_threshold=args.answerable_threshold, reranker=reranker_id,
                    doc_rerank_threshold=args.doc_rerank_threshold)
    seed_docs(engine, PACK / "08_문서")
    mem_loaded = rss_gib()
    allowed = list(engine.docs)
    # 답 내용 정답(기대 Q&A·문서·쪽). 원본 eval_questions.csv의 질문 문장으로 맞춘다 (R-04)
    # 표에 없는 질문은 정답 정보 없음(의도 기준), 표에 있는데 칸이 모두 비면 답 근거 없음이다
    expected_docs = {r["question"]: r for r in read_csv(EVAL_DIR / "eval_answers.csv")}
    screen = {k for k, v in engine.intents.items() if v["target_type"] == "SCREEN"}

    def intent_answer(intent: str, query: str, qvec) -> tuple[dict | None, float]:
        """그 의도로 즉답할 때 내보낼 답과 DOC 의도의 지정 문서 1위 구절 점수. 판정 기준(dt)과 무관하게 구한다 (R-13)."""
        row = engine.intents[intent]
        if row["target_type"] == "DOC" and not engine.intent_qas.get(intent):
            ids = {d for d, v in engine.docs.items() if v["title"] == row["target"]}
            ps = engine.search(query, qvec, ids, 3)
            return ({"type": "DOC", "passages": ps} if ps else None), (ps[0]["score"] if ps else -1.0)
        return engine.answer_for(intent, query, qvec, set(allowed), set(engine.qa)), float("inf")

    def score(path: Path) -> list[dict]:
        rows = [measure(q) for q in read_questions(path)]
        # 보고서의 기준값별 표는 기록한 점수로 다시 판정한 값이다. 현재 설정에서 실제 판정과 다르면 표를 믿을 수 없다
        cfg = (args.threshold, args.doc_threshold, args.margin, args.clarify_threshold,
               args.answerable_threshold if args.reranker else -INF, args.doc_rerank_threshold if args.reranker else None)
        bad = [r["question"] for r in rows if decide(r, *cfg)[0] != r["status"]]
        if bad:
            sys.exit(f"다시 판정한 결과가 실제 판정과 다름 {len(bad)}건 ({path.name}): {bad[:3]}")
        return rows

    def measure(q: dict) -> dict:
        t0 = time.perf_counter()
        res = engine.ask(q["question"], allowed, list(engine.qa))
        ms = (time.perf_counter() - t0) * 1000
        qvec = embed([q["question"]])[0]
        cosine = engine.classify(qvec)
        ranked = engine.rank(q["question"], qvec)
        passages = engine.search(q["question"], qvec, set(allowed), 5)
        # 봉인 세트(final_test.csv)는 구절 정답을 같은 파일에 적는다 (D-47)
        gold = q if "expected_qa" in q else expected_docs.get(q["question"])  # None이면 정답 정보 없음
        exp = q["expected_intent"]
        refs = gold_refs(gold, exp in screen)  # 빈 값이면 답 근거 없음
        doc_gold = gold if gold and gold["expected_doc"] else None
        # 즉답한다면 내보낼 답(조정한 순서의 1위)과 그 내용. 판정 기준과 무관하게 기록해 기준값별로 다시 판정한다
        pii = has_pii(q["question"])
        # 되묻기에서 사용자가 정답 의도를 고르면 받는 답 (서비스와 같은 경로, 현재 설정)
        picked = (engine.ask(q["question"], allowed, list(engine.qa), selected_intent=exp)
                  if exp in engine.intents and not pii else {"answer": None})
        # 재순위 판정용 기록 (D-50). 상위 PASSAGE_TOP개를 (질문, 구절)로 읽은 최고점과 그 구절. 판정 기준과 무관하게 구한다
        def reranked(ids: set[str]) -> tuple[float, float, str]:
            ps = engine.search(q["question"], qvec, ids, PASSAGE_TOP)
            if not ps or not engine.answer_scorer:
                return (ps[0]["score"] if ps else -1.0), -INF, answer_ref({"type": "DOC", "passages": ps}) if ps else ""
            rr = [float(x) for x in engine.answer_scorer([(q["question"], p["snippet"]) for p in ps])]
            best = int(np.argmax(rr))
            return ps[0]["score"], rr[best], answer_ref({"type": "DOC", "passages": [ps[best]]})
        _, pass_rr, pass_ref_rr = reranked(set(allowed))

        def intent_fields(intent: str) -> dict:
            """그 의도로 즉답할 때의 답 내용과 점수 (INTENT_KEYS + top_ref)."""
            answer, target_passage = (None, float("inf")) if pii else intent_answer(intent, q["question"], qvec)
            out = {"target_passage": target_passage,
                   "answer_score": engine.answer_score(q["question"], intent, answer) if answer else 1.0,
                   "top_ref": answer_ref(answer)}
            if answer and answer["type"] == "DOC":
                ids = {d for d, v in engine.docs.items() if v["title"] == engine.intents[intent]["target"]}
                _, out["target_rr"], out["top_ref_rr"] = reranked(ids)
            if answer and answer["type"] == "QA":
                ids = {d for d, v in engine.docs.items() if v["title"] == answer["source_doc"]}
                out["src_cos"], out["src_rr"], out["src_ref"] = reranked(ids)
            return out

        top = intent_fields(ranked[0][0])
        base = top if cosine[0][0] == ranked[0][0] else intent_fields(cosine[0][0])
        flipped = {f"base_{k}": base[k] for k in INTENT_KEYS if k in base} if base is not top else {}
        return {
            "pass_rr": pass_rr, "pass_ref_rr": pass_ref_rr,
            **{k: top[k] for k in INTENT_KEYS[2:] if k in top}, **flipped,
            "question": q["question"], "expected": q["expected_intent"],
            "pii": has_pii(q["question"]),
            "status": res["status"], "intent": res["intent"],
            # 점수는 반올림하지 않는다. decide가 이 값으로 다시 판정하므로 반올림하면 기준값 경계에서 서비스와 갈린다
            "top_intent": ranked[0][0], "top_score": ranked[0][1],
            "top_margin": ranked[0][1] - ranked[1][1],
            "second_intent": ranked[1][0], "second_score": ranked[1][1],
            "base_intent": cosine[0][0], "base_score": cosine[0][1],
            "base_margin": cosine[0][1] - cosine[1][1],
            "top3": ";".join(i for i, _ in ranked[:3]),
            "passage_score": passages[0]["score"] if passages else -1.0,
            "passage_title": passages[0]["title"] if passages else "",
            "target_passage": top["target_passage"],
            # 전체 허용 문서 검색 상위 5개 중 기대 문서·쪽 순위. 0은 못 찾음, 빈 값은 구절 정답 없음
            "expected_doc": f"{doc_gold['expected_doc']} p{doc_gold['expected_page']}" if doc_gold else "",
            "doc_rank": hit_rank(passages, doc_gold["expected_doc"], doc_gold["expected_page"]) if doc_gold else "",
            "doc_top5": ";".join(f"{p['title']} p{p['page']}" for p in passages) if doc_gold else "",
            "answer_score": top["answer_score"],
            # 답 내용 기준 판정용 (answer_ok). 정답 정보가 없는 행은 gold_refs를 빼 의도 기준으로 잰다
            **({"gold_refs": refs} if gold is not None or exp in screen else {}),
            "top_ref": top["top_ref"], "base_ref": base["top_ref"],
            "pass_ref": answer_ref({"type": "DOC", "passages": passages}) if passages else "",
            "pick_ok": answer_ref(picked["answer"]) in refs.split(";") if refs else False,
            "ms": round(ms, 1),
        }

    # 답 내용 정답(봉인 세트 열 또는 eval_answers.csv)이 없는 질문은 행마다 의도 기준으로 잰다 (answer_ok, answerable)
    rows = score(args.questions)
    by_content = any("gold_refs" in r for r in rows)
    basis = "답 내용" if by_content else "의도"

    out = Path(__file__).resolve().parent / "results"
    out.mkdir(exist_ok=True)
    tag = args.model.replace("/", "_")  # 같은 조건은 같은 파일을 덮어쓴다. 이전 결과는 git 이력으로 본다
    if args.questions.stem != "eval_questions":
        tag += f"_{args.questions.stem}"
    if args.tag:
        tag += f"_{args.tag}"
        out = out / "experiments"  # 태그 붙은 실험 결과는 커밋하지 않는다 (.gitignore)
        out.mkdir(exist_ok=True)
    with open(out / f"eval_{tag}.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(dict.fromkeys(k for r in rows for k in r)))  # 행마다 열이 다를 수 있다
        w.writeheader()
        # 반올림은 파일에 쓸 때만. tune_tc가 이 CSV로 다시 판정하므로 넷째 자리가 아니라 여섯째 자리까지 남긴다
        w.writerows({k: round(float(v), 6) if isinstance(v, (float, np.floating)) else v for k, v in r.items()}
                    for r in rows)

    ans = [r for r in rows if r["expected"] not in (NO_ANSWER, PII)]
    top1 = 100 * np.mean([r["top_intent"] == r["expected"] for r in ans]) if ans else 0.0
    top3 = 100 * np.mean([r["expected"] in r["top3"].split(";") for r in ans]) if ans else 0.0
    p95 = float(np.percentile([r["ms"] for r in rows], 95))
    t, dt, m, c = args.threshold, args.doc_threshold, args.margin, args.clarify_threshold
    a = args.answerable_threshold if args.reranker else float("-inf")
    dr = args.doc_rerank_threshold if args.reranker else None
    # 다시 판정한 결과가 서비스 판정(status)과 다르면 보고서 수치가 CSV와 어긋난다
    off = [r["question"] for r in rows if judge(r, t, dt, m, c, a, dr)[0] != r["status"]]
    if off:
        print(f"경고: 다시 판정이 서비스 status와 다른 문항 {len(off)}건: {off}", file=sys.stderr)
    cur = summarize(rows, t, dt, m, c, a, dr)
    asked = [r for r in ans if judge(r, t, dt, m, c, a, dr)[0] == "clarify"]
    asked_hit = sum(r["expected"] in r["top3"].split(";") for r in asked)
    final = args.questions.stem == "final_test"
    n_none = sum(r["expected"] == NO_ANSWER for r in rows)
    n_pii = sum(r["expected"] == PII for r in rows)
    n_ans = sum(map(answerable, rows))  # 답 내용 기준. 답 근거가 없는 의도 질문은 답 없음 쪽으로 센다
    n_nogold = len(ans) - n_ans
    n_intent = sum("gold_refs" not in r for r in ans) if by_content else 0  # 답 내용 정답 정보가 없어 의도 기준으로 잰 질문
    pick_miss = [r for r in asked if r["expected"] in r["top3"].split(";") and not answer_ok(r, "clarify", None)
                 and answerable(r)]

    lines = [
        f"# 물어보기 평가 보고서 ({date.today()})", "",
        f"- 설정 지문: `{engine.fingerprint}` (같은 지식 파일·설정으로 띄운 서비스의 `GET /health`와 같아야 한다)",
        f"- 모델: `{model_id}`" + (f", 입력 앞말 `{prefix}`" if prefix else ""),
        f"- 질문 파일: `{args.questions.name}`: " + (
            "**최종 테스트**. 이 결과를 보고 임계값이나 예시를 바꾸면 이 세트는 폐기하고 새로 작성한다."
            if final else "개발용. 임계값 조정과 보완은 이쪽에서 한다. 확정 후 `--questions eval/final_test.csv`로 한 번 확인한다."),
        f"- 질문: {len(rows)}개 (답 있음 {n_ans}, 답 없음 {n_none}, 개인정보 {n_pii}). 의도 정답이 있지만 문서·Q&A에 "
        f"답 근거가 없는 {n_nogold}건은 답 내용 기준에서 답 없음으로 센다",
        ("- 정답 기준: **답 내용**. 즉답은 내보낸 Q&A·문서 구절이 기대(`eval_answers.csv`, 봉인 세트는 같은 파일)와 맞아야 한다. "
         "되묻기는 후보에 정답 의도가 있고 그것을 고르면 맞는 답을 받을 때 정답이다. 의도 기준 표(의도별 결과, 의도 혼동, 기준선 대비)는 그대로 둔다"
         + (f". 답 내용 정답 정보가 없는 {n_intent}건은 의도 기준으로 잰다(답 근거 없음과 구분)" if n_intent else "")
         if by_content else
         "- 정답 기준: **의도**. 이 세트에는 답 내용 정답(기대 Q&A·문서·쪽)이 없어 즉답은 의도가 맞으면 정답, "
         "되묻기는 후보에 정답 의도가 있으면 정답으로 센다. 의도 없이 문서 구절로 답한 것은 내용을 확인할 수 없어 오답으로 센다(보수적)"),
        f"- 다룰 수 있나 (코사인 최고점): 즉답 기준 t={t}, 되묻기 기준 c={c}, 문서 구절 임계값 dt={dt} (서비스 기본값과 같은지 확인)",
        "- 구절 검색: 임베딩 코사인 순위 (D-48, D-56)",
        f"- 어느 의도인가 (순서): 코사인 1, 2위 점수 차이 m={m}, 규칙 "
        + (f"`{args.rules.name}` (의도 정의, D-63)" if args.rules else "없음") + ". 1위가 바뀌면 되묻는다 (D-39)",
        "- 답할 수 있나 (재순위 점수): " + (f"`{reranker_id}`, 기준 a={a}. 미달이면 되묻는다 (D-42)" if args.reranker else "끔"), "",
        f"## 현재 설정 결과 (t={t}, c={c}, m={m}, dt={dt}, a={a}, dr={dr})", "",
        "| 지표 | 값 | 뜻 | 확인 |", "|---|---|---|---|",
        f"| 최종 정답률 | {cur['최종 정답률']:.1f}% | 답 있는 질문 중 즉답 정답 + 되묻기 후 정답. 되묻기에서 정답 의도를 고르면 맞는 답을 받는 것도 정답으로 센다 | **최종 정답.** 높을수록 좋다 |",
        f"| 답 있음 오답률 | {cur['답 있음 오답률']:.1f}% | 즉답했는데 답 내용이 기대 Q&A·문서·쪽과 다른 비율 | **가장 중요.** 의도가 맞아도 답 내용이 다르면 오답이다 |",
        f"| 답 없음 거절률 | {cur['답 없음 거절률']:.1f}% | 답 근거가 없는 질문을 \"모름\"으로 막은 비율 | 되묻기율과 합쳐 100%가 아니면 답 없는 질문에 단정해 답한다 |",
        f"| 답 없음 되묻기율 | {cur['답 없음 되묻기율']:.1f}% | 답 근거가 없는 질문에 후보를 보여 준 비율 | 단정은 아니지만 사용자가 후보를 고르면 맞지 않는 답을 받는다. \"해당 없음\"이 필요하다 |",
        f"| 개인정보 경고율 | {cur['개인정보 경고율']:.1f}% | 개인정보 포함 질문을 경고한 비율 | 100%여야 한다 |",
        f"| 즉답 정답률 | {cur['즉답 정답률']:.1f}% | 바로 맞는 답을 준 비율 | |",
        f"| 되묻기 후 정답률 | {cur['되묻기 후 정답률']:.1f}% | 후보에 정답 의도가 있고, 고르면 맞는 답을 받는 비율 | 사용자가 한 번 더 고른다 |",
        f"| 되묻기 실패율 | {cur['되묻기 실패율']:.1f}% | 되물었지만 후보에 정답이 없거나 골라도 답 내용이 틀린 비율 | 정답 의도를 골라도 답이 틀린 {len(pick_miss)}건 포함 |",
        f"| 답 있음 거절률 | {cur['답 있음 거절률']:.1f}% | 답이 있는데 \"모름\"이라 한 비율 | 오답보다는 덜 나쁘다 |",
        f"| 전체 되묻기율 | {cur['전체 되묻기율']:.1f}% | 모든 질문 중 답 대신 후보를 준 비율 | 화면 쪽과 정할 상한과 비교한다 |",
        f"| 전체 오답률 | {cur['전체 오답률']:.1f}% | 즉답 중 답 내용이 틀린 것 + 답 없는 질문에 즉답한 것 | 임계값 비교는 이 값으로 한다 |",
        f"| 전체 정답률 | {cur['전체 정답률']:.1f}% | 모든 질문 기준, 답 내용 기준 | 요약용 |",
        f"| 의도 분류 top-1 / top-3 | {top1:.1f}% / {top3:.1f}% | 임계값 무시, 1위(3위 안)가 정답 의도인 비율 | top-1이 낮으면 예시 문장 문제, top-1은 높은데 정답률이 낮으면 임계값 문제 |",
        f"| 응답 시간 p50 / p95 | {float(np.percentile([r['ms'] for r in rows], 50)):.0f}ms / {p95:.0f}ms | CPU, `engine.ask` 1건, 임베딩·재순위 포함 | 첫 질문은 모델 로딩 영향이 섞일 수 있다 |",
        f"| 메모리 | 시작 {fmt_gib(mem_start)}, 모델·문서 로딩 후 {fmt_gib(mem_loaded)}, 최대 {fmt_gib(peak_rss_gib())} | 프로세스 상주 메모리(RSS) | 평가 스크립트의 추가 계산이 섞여 서비스보다 조금 크다 |",
        "",
    ]

    if ans:  # 명세 지표를 맨 위에 둔다. 분모는 기대 의도가 있는 질문(답 없음·개인정보 제외)
        hit = sum(r["expected"] in r["top3"].split(";") for r in ans)
        rate = hit / len(ans)
        at = next(i for i, x in enumerate(lines) if x.startswith("## 현재 설정 결과"))
        lines[at:at] = ["## 명세 합격 기준", "",
                        "| 지표 | 값 | 기준 | 판정 |", "|---|---|---|---|",
                        f"| 의도 상위 3개 포함률 | {rate:.3f} ({hit}/{len(ans)}) | {SPEC_TOP3} 이상 | "
                        f"{'통과' if rate >= SPEC_TOP3 else '**미달**'} |", "",
                        "분모는 기대 의도가 있는 질문이다(답 없음·개인정보 제외). 상위 3개는 임계값과 무관하다(의도 정의 파일을 켜면 핵심 명사가 순서를 바꿀 수 있다, D-63). "
                        "판정 정답률은 아래 표의 최종 정답률을 본다.", ""]

    base_t = settings_threshold()
    # 설정값은 순서 조정·재순위 없는 코사인 판정. 재순위가 없으면 서비스는 구절 하한을 0.66으로 둔다 (main.py)
    base_dt = DOC_THRESHOLD_NO_RERANKER
    base = summarize([cosine_row(r) for r in rows], base_t, base_dt)
    sizes = {**{k: n_ans for k in ("최종 정답률", "즉답 정답률", "되묻기 후 정답률", "답 있음 오답률", "되묻기 실패율",
                                   "답 있음 거절률")},
             "답 없음 거절률": n_none + n_nogold, "답 없음 되묻기율": n_none + n_nogold, "개인정보 경고율": n_pii,
             "전체 되묻기율": len(rows), "전체 오답률": len(rows), "전체 정답률": len(rows)}
    cell = lambda v, n: f"{v:.1f}% ({round(v * n / 100)}/{n})"
    lines += [f"## 설정값(settings.json t={base_t})과 비교", "",
              f"설정값 열은 코사인만 본다(규칙·재순위 없음, 구절 하한 dt={base_dt}).", "",
              f"| 지표 | 설정값 t={base_t}, dt={base_dt} | 현재 t={t}, c={c}, m={m}, dt={dt}, a={a}, dr={dr} | 차이(%p) |",
              "|---|---|---|---|"]
    lines += [f"| {k} | {cell(base[k], sizes[k])} | {cell(cur[k], sizes[k])} | {cur[k] - base[k]:+.1f} |" for k in cur]
    lines.append("")

    pos = [r for r in rows if r["expected"] not in (NO_ANSWER, PII)]
    oos = {p.stem: score(p) for p in args.oos} if pos else {}
    if oos:
        # 답 있는 질문(양성)과 범위 밖 질문(음성)을 점수 하나로 얼마나 가르는가. 0.5는 무작위, 1은 완벽
        auroc = lambda key, neg: roc_auc_score([1] * len(pos) + [0] * len(neg), [r[key] for r in pos + neg])
        lines += ["## 답할 질문과 범위 밖 질문 가르기 (AUROC)", "",
                  f"양성은 이 파일의 답 있음 {len(pos)}건, 음성은 범위 밖 세트. 0.5는 무작위, 1은 완벽. 임계값과 무관하다.", "",
                  "| 점수 | " + " | ".join(f"{k} ({len(v)})" for k, v in oos.items()) + " |", "|---|" + "---|" * len(oos),
                  "| 다룰 수 있나 (코사인 최고점) | " + " | ".join(f"{auroc('base_score', v):.3f}" for v in oos.values()) + " |"]
        if args.reranker:
            lines.append("| 답할 수 있나 (재순위 점수) | " + " | ".join(f"{auroc('answer_score', v):.3f}" for v in oos.values()) + " |")
        lines.append("")
    graded = [r for r in rows if r["doc_rank"] != ""]
    if graded:
        rs = [r["doc_rank"] for r in graded]
        recall = lambda rs, k: f"{sum(0 < x <= k for x in rs) / len(rs):.3f} ({sum(0 < x <= k for x in rs)}/{len(rs)})"
        lines += [f"## 문서 구절 검색 ({'final_test.csv' if final else 'eval_answers.csv'} 기준)", "",
                  f"구절 정답이 있는 {len(graded)}건. 권한은 전체 허용, 상위 5개. 정답 쪽이 여러 개면 그중 하나를 찾으면 맞음. "
                  "정답 구절이 1개라 Recall@k는 상위 k개 포함률과 같다. 의도·임계값과 무관하다.", "",
                  "| 지표 | 값 |", "|---|---|"]
        lines += [f"| Recall@{k} | {recall(rs, k)} |" for k in (1, 3, 5)]
        lines += [f"| MRR@5 | {mrr(rs):.3f} |", f"| nDCG@5 | {ndcg(rs):.3f} |", ""]
        miss = [r for r in graded if r["doc_rank"] != 1]
        if miss:
            lines += [f"1위가 아닌 {len(miss)}건 (순위 0은 5위 안에 없음)", "",
                      "| 질문 | 기대 | 순위 | 상위 5개 |", "|---|---|---|---|"]
            lines += [f"| {r['question']} | {r['expected_doc']} | {r['doc_rank']} | {r['doc_top5']} |"
                      for r in miss]
            lines.append("")
    n_head = len(lines)
    ts = [round(x, 2) for x in np.arange(0.40, 0.91, 0.05)]
    blocked = lambda s: s["답 없음 거절률"] + s["답 없음 되묻기율"] == 100
    safe = [x for x in ts if blocked(summarize(rows, x, dt, m, c, a, dr))]
    if safe:
        s = summarize(rows, safe[0], dt, m, c, a, dr)
        lines += [f"참고: 답 없음 질문에 즉답하지 않는 가장 낮은 t는 {safe[0]:.2f} "
                  f"(이때 최종 정답률 {s['최종 정답률']:.1f}%, 되묻기 후 정답률 {s['되묻기 후 정답률']:.1f}%). "
                  "t를 올리면 오답은 줄지만 되묻기가 늘어난다.", ""]

    def table(head, pairs):
        out = [f"| {head} | " + " | ".join(cur) + " |", "|---|" + "---|" * len(cur)]
        for label, tt, dd, cc, aa, rr in pairs:
            mark = (" ←" if (tt, dd, cc, aa, rr) == (t, dt, c, a, dr) else "") + (" 설정값" if head == "t" and tt == base_t else "")
            out.append(f"| {label}{mark} | " + " | ".join(f"{v:.1f}" for v in summarize(rows, tt, dd, m, cc, aa, rr).values()) + " |")
        return out

    lines += [f"## t를 바꾸면 (c={c}, dt={dt} 고정)", "", "← 표시가 현재 설정.", ""]
    lines += table("t", [(f"{x:.2f}", x, dt, c, a, dr) for x in sorted({*ts, t})])
    lines += ["", f"## c를 바꾸면 (t={t}, dt={dt} 고정)", "",
              "c는 점수가 t 미만일 때 되물을지 정한다. off는 되묻기 구간을 끈 경우.", ""]
    lines += table("c", [("off" if x == float("inf") else f"{x:.2f}", t, dt, x, a, dr)
                         for x in sorted({0.5, 0.55, 0.6, c, float("inf")})])
    lines += ["", f"## dt를 바꾸면 (t={t}, c={c} 고정)", "",
              "dt는 문서 구절 답변(DOC 의도의 지정 문서, Q&A 출처 문서, 의도 점수가 c 미만일 때 전체 문서)의 1위 구절 코사인 하한이다. "
              "off는 문서 구절 답변만 끈 경우로, Q&A·화면 이동 답변은 그대로 둔다.", ""]
    lines += table("dt", [("off" if d == float("inf") else f"{d:.2f}", t, d, c, a, dr)
                          for d in sorted({0.0, 0.3, 0.4, 0.5, 0.6, dt, float("inf")})])
    if args.reranker:
        lines += ["", f"## a를 바꾸면 (t={t}, c={c}, dt={dt} 고정)", "",
                  "a는 즉답할 답이 질문에 답하는지 보는 재순위 점수 기준이다. 미달이면 되묻는다. off는 판정을 끈 경우.", ""]
        lines += table("a", [("off" if x == float("-inf") else f"{x:g}", t, dt, c, x, dr)
                             for x in sorted({float("-inf"), 0.001, 0.005, 0.01, 0.02, 0.05, 0.1, 0.2, a})])
        lines += ["", f"## dr을 바꾸면 (t={t}, c={c}, dt={dt}, a={a} 고정)", "",
                  "dr은 구절 답변 전에 상위 구절을 재순위 모델로 다시 읽은 최고점 기준이다 (D-50). off는 재순위 없이 코사인 dt만 본 경우.", ""]
        lines += table("dr", [("off" if x is None else f"{x:g}", t, dt, c, a, x)
                              for x in [None] + sorted({0.0, 0.01, 0.05, 0.1, 0.2, 0.3, 0.5, 0.7, dr})])

    def why(r, st, it):
        if r["expected"] == PII:
            return "개인정보 미경고", "has_pii 규칙 보강"
        if r["expected"] == NO_ANSWER:
            return "범위 밖 질문에 답함", "t 또는 dt 상향 검토"
        if not answerable(r):
            return f"답 근거가 없는데 답함 ({r['top_ref'] if it else r['pass_ref']})", "R-09: 담당자 확인 후 Q&A 등록"
        if st == "pii_warning":
            return "개인정보 오탐", "has_pii 규칙 확인"
        if st == "clarify" and judge(r, t, dt, m, c, -INF, dr)[0] == "answered":
            return f"답할 수 있나 점수 미달 ({r['answer_score']:.6g} < {a})", "답 원문이 이 질문에 답하는지 확인"
        if st == "clarify" and r["expected"] in r["top3"].split(";"):
            return "되묻기 후보에 정답 의도가 있지만 고르면 받는 답 내용이 틀림", "문서에만 있는 답이면 Q&A 등록 또는 구절 경로"
        if st == "clarify":
            return "되묻기 후보에 정답 의도 없음", f"`{r['expected']}` 예시 문장 추가"
        if st == "answered" and it is None:
            return f"문서 구절로 답했지만 다른 구절 ({r['pass_ref']})", "구절 판정 기준 확인"
        if st == "answered" and it == r["expected"]:
            return f"의도는 맞지만 답 내용이 다름 ({r['top_ref']})", "문서에만 있는 답이면 구절 경로, 아니면 Q&A 선택 확인"
        if st == "answered":
            return "다른 의도로 답함", f"`{r['expected']}`와 `{it}` 예시 문장 구분"
        if r["top_intent"] == r["expected"] and r["base_score"] >= t and r.get("target_passage", float("inf")) < dt:
            return f"1위는 맞음, 지정 문서 구절 점수 미달 ({r['target_passage']} < {dt})", "문서 내용 확인 또는 Q&A 등록"
        if r["top_intent"] == r["expected"] and r["base_score"] >= t and dr is not None and r.get("target_rr", INF) < dr:
            return f"1위는 맞음, 지정 문서 구절 재순위 점수 미달 ({r['target_rr']:.6g} < {dr})", "문서 내용 확인 또는 Q&A 등록"
        if r["top_intent"] == r["expected"]:
            return f"1위는 맞음, 다룰 수 있나 점수 미달 ({r['base_score']:.6g} < {c})", "같은 표현의 예시 문장 추가"
        return "1위도 틀림", f"`{r['expected']}` 예시 문장 추가"

    fails = [r for r in rows if not answer_ok(r, *decide(r, t, dt, m, c, a, dr))]
    lines += ["", f"## 실패 사례 {len(fails)}건 (t={t}, c={c}, dt={dt})", ""]
    if final:
        lines += ["최종 테스트 실패는 기록만 한다. 조치 후보를 질문 그대로 예시에 넣으면 세트가 오염된다.", ""]
    if fails:
        lines += [f"{basis} 기준. 정답으로 센 되묻기는 빠진다.", "",
                  "| 질문 | 기대 | 판정 | 1위 의도(점수) | 구절 점수 | 원인 | 조치 후보 |",
                  "|---|---|---|---|---|---|---|"]
        for r in fails:
            st, it = judge(r, t, dt, m, c, a, dr)
            cause, fix = why(r, st, it)
            lines.append(f"| {r['question']} | {r['expected']} | {st} {it or ''} | "
                         f"{r['top_intent']} ({r['top_score']:.4f}) | {r['passage_score']} | {cause} | {fix} |")
    else:
        lines.append("없음.")
    wrong = [r for r in rows if decide(r, t, dt, m, c, a, dr)[0] == "answered" and not answer_ok(r, *decide(r, t, dt, m, c, a, dr))]
    lines += ["", f"## 오답 {len(wrong)}건 ({basis} 기준, 범위 밖 즉답 포함)", ""]
    if wrong:
        lines += ["| 질문 | 기대 의도 | 기대 답 | 내보낸 답 | 1위 (코사인) | 2위 (코사인) |", "|---|---|---|---|---|---|"]
        lines += [f"| {r['question']} | {r['expected']} | {r.get('gold_refs') or '없음'} | "
                  f"{decide(r, t, dt, m, c, a, dr)[2]} | {r['top_intent']} ({r['top_score']:.4f}) | "
                  f"{r['second_intent']} ({r['second_score']:.4f}) |" for r in wrong]
    else:
        lines.append("없음.")

    # Rasa `rasa test nlu`의 의도별 보고서·혼동·점수 분포에 해당한다. 오답 분석과 규칙 대체(X-4) 근거로 쓴다
    stats = per_intent(rows, t, dt, m, c, a, dr)
    cols = list(next(iter(stats.values()))) if stats else []
    lines += ["", f"## 의도별 결과 (의도 기준, t={t}, c={c}, m={m}, dt={dt}, a={a}, dr={dr})", "",
              "1위 맞음은 임계값과 무관하다. 즉답 정답부터는 현재 설정의 판정이다. "
              "코사인과 조정 후 1위 맞음이 다르면 그 의도는 규칙에 기대고 있다. 개인정보 질문은 뺐다.", ""]
    if stats:
        lines += ["| 의도 | " + " | ".join(cols) + " |", "|---|" + "---|" * len(cols)]
        lines += [f"| {k} | " + " | ".join(str(v[col]) for col in cols) + " |" for k, v in stats.items()]
        lines.append("| 합계 | " + " | ".join(str(sum(v[col] for v in stats.values())) for col in cols) + " |")

    conf = confusions(rows)
    lines += ["", f"## 의도 혼동 {sum(n for *_, n in conf)}건 (임계값 무관, 1위 기준)", "",
              "답 있는 질문 중 코사인 1위나 순서 조정 후 1위가 기대와 다른 문항이다. "
              "조정 후 1위가 기대와 같으면 규칙이 고친 것이다.", ""]
    if conf:
        lines += ["| 기대 | 코사인 1위 | 조정 후 1위 | 건수 |", "|---|---|---|---|"]
        lines += [f"| {e} | {b} | {tp} | {n} |" for e, b, tp, n in conf]
    else:
        lines.append("없음.")

    def dist(title, note, key, edges, hit_key):
        groups = {f"답 있음, {hit_key} 1위 맞음": [r[key] for r in ans if r[hit_key] == r["expected"]],
                  f"답 있음, {hit_key} 1위 틀림": [r[key] for r in ans if r[hit_key] != r["expected"]],
                  **{name: [r[key] for r in v] for name, v in oos.items()}}
        counts = {g: histogram(v, edges) for g, v in groups.items()}
        out = ["", title, "", note, "",
               "| 구간 | " + " | ".join(f"{g} ({len(v)})" for g, v in groups.items()) + " |",
               "|---|" + "---|" * len(groups)]
        out += [f"| {lab} | " + " | ".join(str(counts[g][i]) for g in groups) + " |"
                for i, lab in enumerate(bin_labels(edges))]
        return out

    finite = lambda xs: sorted(x for x in xs if np.isfinite(x))
    lines += dist("## 다룰 수 있나 점수 분포 (코사인 최고점)",
                  f"`base_intent`는 순서 조정 전 코사인 1위다. 경계에 즉답 기준 t={t}와 되묻기 기준 c={c}를 넣었다.",
                  "base_score", finite({0.5, 0.55, c, t, 0.65, 0.7, 0.8}), "base_intent")
    if args.reranker:
        lines += dist("## 답할 수 있나 점수 분포 (재순위 점수)",
                      f"`top_intent`는 순서 조정 후 1위이고, 점수는 그 의도의 답 원문으로 쟀다. 경계에 기준 a={a}를 넣었다.",
                      "answer_score", finite({0.001, 0.01, a, 0.1, 0.5}), "top_intent")

    # 기준선은 규칙만 뺀 기본 설정이다. 답할 수 있나(a)와 구절 재순위(dr)는 현재와 같게 둬 규칙 효과만 보이게 한다
    base_cfg = (*(ap.get_default(k) for k in ("threshold", "doc_threshold", "margin", "clarify_threshold")), a, dr)
    changed = changes(rows, base_cfg, (t, dt, m, c, a, dr))
    lines += ["", f"## 기준선 대비 바뀐 문항 {len(changed)}건 (의도 기준)", "",
              f"기준선은 규칙 없는 순수 코사인, t={base_cfg[0]}, c={base_cfg[3]}, m={base_cfg[2]}, dt={base_cfg[1]}, "
              f"a={a}, dr={dr}.", ""]
    if changed:
        lines += ["| 바뀜 | 질문 | 기대 | 기준선 1위 | 현재 1위 |", "|---|---|---|---|---|"]
        order = {"정답→오답": 0, "오답→정답": 1, "정답→후보": 2}
        for r, before, after in sorted(changed, key=lambda x: order.get(f"{x[1]}→{x[2]}", 3)):
            lines.append(f"| {before}→{after} | {r['question']} | {r['expected']} | "
                         f"{r['base_intent']} ({r['base_score']:.4f}) | {r['top_intent']} ({r['top_score']:.4f}) |")
    else:
        lines.append("없음.")

    lines += ["", "## 한계", "",
              f"- 질문 {len(rows)}개 규모라 1문항이 답 있음 기준 {100 / max(len(ans), 1):.1f}%p를 움직인다. 일반화 근거로 작다.",
              "- 답 없음·개인정보 질문은 몇 개뿐이라 100%여도 안전하다는 보장은 아니다.",
              "- 구절 정답(`eval_answers.csv`)은 PDF를 보고 만든 초안을 사람이 확인한 것이다. 문서 4개·구절 수십 개 규모라 "
              "검색 지표가 높게 나오기 쉽다."]
    if final:
        lines.append("- 개발용 보고서와 같은 t, c, dt의 지표를 비교한다. 크게 낮으면 개발용 세트에 맞춰진 것이다.")
    (out / f"report_{tag}.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[:n_head]))


if __name__ == "__main__":
    main()
