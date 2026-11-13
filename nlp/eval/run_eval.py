"""물어보기 평가 (근거 우선, D-69). 네 세트를 한 번에 재고 결과 CSV와 보고서를 남긴다.

- 개발용 `eval/dev_answers.csv`: 더미팩 예시 128문장. 엔진은 판정에 예시를 쓰지 않으므로 개발용 질문으로 쓴다. 기준값은 이 세트와 범위 밖 두 세트로 고른다
- 테스트 `07_물어보기/eval_questions.csv` 73문항 + 답 내용 정답 `eval/eval_answers.csv`. 기준값을 고를 때 보지 않는다
- 범위 밖 `eval/oos_near.csv`·`eval/oos_far.csv` 각 50건 (D-40)

    python -m eval.run_eval                                  # 서비스 기본값으로 재고 기준값 선택 규칙의 결과도 적는다
    python -m eval.run_eval --reranker <모델> --tag <이름>    # 판정 모델 비교. 결과는 results/experiments/ (커밋 안 함)
    python -m eval.run_eval --questions <운영 측 세트.csv>     # 테스트 대신 그 세트를 잰다. 결과는 results/experiments/
"""
import argparse
import csv
import json
import os
import sys
import time
from datetime import date
from pathlib import Path

import numpy as np
from sklearn.metrics import roc_auc_score

from app.engine import TOP_K, Engine, has_pii
from app.kb import read_csv
from app.main import (ANSWER_RERANKER, ANSWER_RERANKER_REVISION, ASK_CANDIDATES, ASK_CLARIFY_THRESHOLD,
                      ASK_JUDGE_WEIGHT, ASK_THRESHOLD, EMBEDDING_MODEL, EMBEDDING_PREFIX, EMBEDDING_REVISION, load_embedder,
                      load_reranker, seed_docs)

PACK = Path(os.environ.get("DUMMY_PACK_DIR", Path(__file__).resolve().parents[2] / "seed" / "dummy-pack"))
EVAL_DIR = Path(__file__).resolve().parent
NO_ANSWER, PII = "답 없음", "개인정보 경고"
SPEC_TOP3 = 0.8  # 명세 합격 기준: 의도 상위 3개 포함률 0.8 이상
GRID = [round(float(x), 2) for x in np.arange(0.01, 1.0, 0.01)]
FAR_CLARIFY_MAX = 10  # far 되묻기 상한 (D-71, 이전 5건 D-69). 없으면 c가 0으로 내려가 모든 질문에 후보를 보여 준다


def ref(e: dict) -> str:
    """근거의 내용 식별자. Q&A는 키, 문서 구절은 문서·쪽, 화면은 SCREEN."""
    return {"QA": lambda: f"QA:{e['qa_key']}", "DOC": lambda: f"DOC:{e['doc_title']}:{e['page']}",
            "SCREEN": lambda: "SCREEN"}[e["type"]]()


def gold_refs(q: dict, screen: bool) -> str:
    """정답으로 인정할 근거. 기대 Q&A 중 하나, 또는 기대 문서·쪽 구절 중 하나. 빈 값이면 답 근거 없음."""
    if screen:
        return "SCREEN"
    refs = [f"QA:{k}" for k in q.get("expected_qa", "").split(";") if k]
    refs += [f"DOC:{q['expected_doc']}:{p}" for p in q.get("expected_page", "").split(";") if q.get("expected_doc") and p]
    return ";".join(refs)


def decide(row: dict, a: float, c: float, n: int = ASK_CANDIDATES) -> tuple[str, list[str]]:
    """기록한 판정 점수로 기준값별 판정을 다시 한다 (engine.ask와 같은 규칙). (상태, 즉답 근거 또는 후보 근거)."""
    if row["pii"]:
        return "pii_warning", []
    found = row["judged"]  # [(근거, 점수)] 점수 높은 순
    if not found:
        return "no_answer", []
    if found[0][1] >= a:
        return "answered", [found[0][0]]
    cands = [r for r, s in found if s >= c][:n]
    return ("clarify", cands) if cands else ("no_answer", [])


def read_questions(path: Path) -> list[dict]:
    """평가 질문. 운영 측 형식(명세 코드 7의 `question,intent`)도 받는다. 열 이름은 `expected_intent`로 맞춘다."""
    return [{"expected_intent": q.get("intent", ""), **q} for q in read_csv(path)]


def answerable(row: dict) -> bool:
    return row["expected"] not in (NO_ANSWER, PII) and bool(row["gold"])


def correct(row: dict, status: str, refs: list[str]) -> bool:
    """답 내용 기준. 즉답은 내보낸 근거가 정답이어야 하고, 되묻기는 후보에 정답 근거가 있으면 정답이다.
    답 근거가 없는 질문은 즉답하지 않으면 맞다(되묻기는 '해당 없음'으로 빠져나갈 수 있다)."""
    if row["expected"] == PII:
        return status == "pii_warning"
    if not answerable(row):
        return status in ("no_answer", "clarify")
    gold = row["gold"].split(";")
    return status in ("answered", "clarify") and any(r in gold for r in refs)


def summarize(rows: list[dict], a: float, c: float) -> dict[str, tuple[int, int]]:
    """지표 이름 → (건수, 분모). 답 내용 정답을 모르는 행(gold None, --questions 세트)은 뺀다."""
    rows = [r for r in rows if r["gold"] is not None]
    ans = [r for r in rows if answerable(r)]
    none = [r for r in rows if r["expected"] != PII and not answerable(r)]
    pii = [r for r in rows if r["expected"] == PII]
    d = {id(r): decide(r, a, c) for r in rows}
    ok = {id(r): correct(r, *d[id(r)]) for r in rows}
    st = lambda r: d[id(r)][0]
    cnt = lambda xs, f: (sum(map(f, xs)), len(xs))
    return {
        "최종 정답률": cnt(ans, lambda r: ok[id(r)]),
        "즉답 정답률": cnt(ans, lambda r: ok[id(r)] and st(r) == "answered"),
        "되묻기 후 정답률": cnt(ans, lambda r: ok[id(r)] and st(r) == "clarify"),
        "답 있음 오답률": cnt(ans, lambda r: st(r) == "answered" and not ok[id(r)]),
        "되묻기 실패율": cnt(ans, lambda r: st(r) == "clarify" and not ok[id(r)]),
        "답 있음 거절률": cnt(ans, lambda r: st(r) == "no_answer"),
        "답 없음 거절률": cnt(none, lambda r: st(r) == "no_answer"),
        "답 없음 되묻기율": cnt(none, lambda r: st(r) == "clarify"),
        "답 없음 즉답률": cnt(none, lambda r: st(r) == "answered"),
        "개인정보 경고율": cnt(pii, lambda r: st(r) == "pii_warning"),
        "전체 되묻기율": cnt(rows, lambda r: st(r) == "clarify"),
        "전체 오답률": cnt(rows, lambda r: st(r) == "answered" and not ok[id(r)]),
        "전체 정답률": cnt(rows, lambda r: ok[id(r)]),
    }


def pct(v: tuple[int, int]) -> str:
    return f"{100 * v[0] / v[1]:.1f}% ({v[0]}/{v[1]})" if v[1] else "-"


def choose(dev: list[dict], near: list[dict], far: list[dict]) -> tuple[tuple[float, float] | None, int]:
    """기준값 선택 규칙 (D-69). 범위 밖 near·far 즉답 0, far 되묻기 FAR_CLARIFY_MAX건 이하, 개발용 즉답 오답 0을 지키는
    조합 중 개발용 최종 정답이 가장 많은 것. 같으면 즉답 정답이 많은 것, 그다음 큰 즉답 기준, 그다음 큰 되묻기 기준.
    far 상한이 없으면 되묻기 기준이 0으로 가 모든 질문에 후보를 보여 준다(처음 실행에서 확인)."""
    best, key, n = None, None, 0
    for a in GRID:
        for c in [x for x in GRID if x <= a] + [0.0]:
            if any(decide(r, a, c)[0] == "answered" for r in near + far):
                continue
            if sum(decide(r, a, c)[0] == "clarify" for r in far) > FAR_CLARIFY_MAX:
                continue
            s = summarize(dev, a, c)
            if s["답 있음 오답률"][0]:
                continue
            n += 1
            k = (s["최종 정답률"][0], s["즉답 정답률"][0], a, c)
            if key is None or k > key:
                best, key = (a, c), k
    return best, n


def recall(rows: list[dict], key: str, k: int) -> tuple[int, int]:
    """답 있는 질문 중 정답 근거가 상위 k개 안에 있는 건수. key는 retrieved(코사인 순) 또는 judged(판정 순)."""
    ans = [r for r in rows if answerable(r) and not r["pii"]]
    return sum(any(x[0] in r["gold"].split(";") for x in r[key][:k]) for r in ans), len(ans)


def rss_gib() -> float | None:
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
    """평가에서 같은 (질문, 원문) 쌍을 다시 읽을 때 점수를 기억한다. 결과는 같다."""
    memo: dict[tuple[str, str], float] = {}

    def score(pairs):
        todo = [p for p in dict.fromkeys(pairs) if p not in memo]
        if todo:
            memo.update(zip(todo, (float(x) for x in scorer(todo))))
        return np.array([memo[p] for p in pairs])
    return score


def load_extractive(name: str, revision: str | None = None, context_first: bool = False, max_span: int = 30):
    """추출형 QA 모델을 판정 모델로 쓴다(실험용). 점수는 sigmoid(최고 답 구간 점수 - 답 없음 점수).
    답 없음 점수는 [CLS] 위치의 시작+끝 점수다. SQuAD 2.0에서 BERT가 쓴 판정(s_hat > s_null + τ)과 같다 (Devlin 외 2019, 4.3절).
    context_first는 (원문, 질문) 순서로 학습한 모델용이다(ainize/klue-bert-base-mrc는 이 순서여야 답 구간을 맞힌다)."""
    import torch
    from transformers import AutoModelForQuestionAnswering, AutoTokenizer
    tok = AutoTokenizer.from_pretrained(name, revision=revision)
    model = AutoModelForQuestionAnswering.from_pretrained(name, revision=revision).eval()
    side = 0 if context_first else 1

    def score(pairs):
        out = []
        for i in range(0, len(pairs), 16):
            qs, cs = [p[0] for p in pairs[i:i + 16]], [p[1] for p in pairs[i:i + 16]]
            enc = (tok(cs, qs, truncation="only_first", max_length=512, padding=True, return_tensors="pt") if context_first
                   else tok(qs, cs, truncation="only_second", max_length=512, padding=True, return_tensors="pt"))
            with torch.no_grad():
                o = model(**enc)
            for b in range(len(qs)):
                ctx = torch.tensor([j for j, s in enumerate(enc.sequence_ids(b)) if s == side])
                st, en = o.start_logits[b][ctx], o.end_logits[b][ctx]
                span = st[:, None] + en[None, :]
                n = len(ctx)
                ok = torch.triu(torch.ones(n, n, dtype=torch.bool)) & ~torch.triu(torch.ones(n, n, dtype=torch.bool), max_span)
                best = span.masked_fill(~ok, float("-inf")).max()
                null = o.start_logits[b][0] + o.end_logits[b][0]
                # 차이가 10을 넘으면 sigmoid가 1.0으로 붙어(점수는 소수 넷째 자리까지) 순서가 사라진다. 10으로 나눠도 순서는 같다
                out.append(float(torch.sigmoid((best - null) / 10)))
        return np.array(out)
    return score


def settings_threshold() -> float:
    """더미팩 settings.json의 확신 기준값. 보고서는 현재 설정을 항상 이 값과 비교한다."""
    return json.loads((PACK / "06_설정" / "settings.json").read_text(encoding="utf-8-sig"))["ask_confidence_threshold"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=EMBEDDING_MODEL)
    ap.add_argument("--revision", help="모델 커밋 해시. 기본 모델은 서비스와 같은 값, 다른 모델은 최신")
    ap.add_argument("--embedding-prefix", help='기본 모델은 서비스와 같은 값, 다른 모델은 빈 값. e5 계열은 "query: "')
    ap.add_argument("--reranker", default=ANSWER_RERANKER, help="근거 판정 모델. 빈 값이면 코사인으로 판정")
    ap.add_argument("--reranker-revision", help="기본 모델은 서비스와 같은 값, 다른 모델은 최신")
    ap.add_argument("--extractive", action="store_true", help="판정 모델이 추출형 QA 모델이다 (실험용)")
    ap.add_argument("--context-first", action="store_true", help="추출형 QA 모델 입력을 (원문, 질문) 순서로")
    ap.add_argument("--threshold", type=float, default=ASK_THRESHOLD, help="즉답 기준")
    ap.add_argument("--clarify-threshold", type=float, default=ASK_CLARIFY_THRESHOLD, help="되묻기 기준")
    ap.add_argument("--judge-weight", type=float, default=ASK_JUDGE_WEIGHT, help="근거 점수에서 판정 점수 비중 w (D-70)")
    rules = PACK / "07_물어보기" / "intent_definitions.yaml"
    ap.add_argument("--rules", type=lambda s: Path(s) if s else None, default=rules if rules.exists() else None,
                    help="의도 정의 파일 (의도 순위에만 쓴다, D-63)")
    ap.add_argument("--tag", default="", help="실험 결과 파일 이름에 붙이고 results/experiments/에 쓴다")
    ap.add_argument("--expand", type=Path, help="근거별 예상 질문 CSV(evidence,question). 검색 코사인에 더한다 (실험 ④)")
    ap.add_argument("--questions", type=Path, help="테스트 세트 대신 잴 세트. 운영 측 형식 `question,intent`도 받는다 (명세 코드 7)")
    args = ap.parse_args()

    revision = args.revision or (EMBEDDING_REVISION if args.model == EMBEDDING_MODEL else None)
    prefix = args.embedding_prefix if args.embedding_prefix is not None else (EMBEDDING_PREFIX if args.model == EMBEDDING_MODEL else "")
    model_id = f"{args.model}@{revision or 'latest'}"
    rr_rev = args.reranker_revision or (ANSWER_RERANKER_REVISION if args.reranker == ANSWER_RERANKER else None)
    judge_id = f"{args.reranker}@{rr_rev or 'latest'}" if args.reranker else ""
    mem_start = rss_gib()
    embed = load_embedder(args.model, revision, prefix)
    engine = Engine(embed, PACK / "07_물어보기", args.threshold, args.clarify_threshold, ASK_CANDIDATES,
                    model=f"{model_id}|{prefix}", rules_file=args.rules,
                    judge=cached(load_extractive(args.reranker, rr_rev, args.context_first) if args.extractive
                                 else load_reranker(args.reranker, rr_rev))
                    if args.reranker else None, judge_name=judge_id, judge_weight=args.judge_weight,
                    expansions_file=args.expand)
    seed_docs(engine, PACK / "08_문서")
    mem_loaded = rss_gib()
    allowed, allowed_qa = list(engine.docs), list(engine.qa)
    screen = set(engine.screens)
    test_gold = {r["question"]: r for r in read_csv(EVAL_DIR / "eval_answers.csv")}

    def measure(q: dict, gold: str) -> dict:
        t0 = time.perf_counter()
        res = engine.ask(q["question"], allowed, allowed_qa)
        ms = (time.perf_counter() - t0) * 1000
        pii = has_pii(q["question"])
        qvec = None if pii else embed([q["question"]])[0]
        retrieved = [] if pii else [(ref(e), cos) for e, _, cos in engine.retrieve(qvec, set(allowed), set(allowed_qa))]
        judged = [] if pii else [(ref(e), e["score"]) for e in engine.judged(q["question"], qvec, set(allowed), set(allowed_qa))]
        return {"question": q["question"], "expected": q["expected_intent"], "gold": gold, "pii": pii,
                "status": res["status"], "retrieved": retrieved, "judged": judged,
                "top3": [i["intent"] for i in res["intents"]], "ms": round(ms, 1)}

    def run(path: Path, gold_of) -> list[dict]:
        rows = [measure(q, gold_of(q)) for q in read_questions(path)]
        # 기준값별 표는 기록한 점수로 다시 판정한 값이다. 현재 설정에서 실제 판정과 다르면 표를 믿을 수 없다
        bad = [r["question"] for r in rows if decide(r, args.threshold, args.clarify_threshold)[0] != r["status"]]
        if bad:
            sys.exit(f"다시 판정한 결과가 실제 판정과 다름 {len(bad)}건 ({path.name}): {bad[:3]}")
        return rows

    def test_gold_of(q):
        g = test_gold.get(q["question"])
        return gold_refs(g or {}, q["expected_intent"] in screen)

    def given_gold_of(q):
        """--questions 세트: 행의 정답 열, 없으면 eval_answers.csv의 같은 질문. 둘 다 없으면 None(의도 상위 3개만 잰다)."""
        if q["expected_intent"] in (NO_ANSWER, PII):
            return ""
        if q["expected_intent"] in screen:
            return "SCREEN"
        if "expected_qa" in q or "expected_doc" in q:
            return gold_refs(q, False)
        g = test_gold.get(q["question"])
        return gold_refs(g, False) if g else None

    sets = {
        "dev": run(EVAL_DIR / "dev_answers.csv", lambda q: gold_refs(q, q["expected_intent"] in screen)),
        "test": run(args.questions, given_gold_of) if args.questions else run(PACK / "07_물어보기" / "eval_questions.csv", test_gold_of),
        "oos_near": run(EVAL_DIR / "oos_near.csv", lambda q: ""),
        "oos_far": run(EVAL_DIR / "oos_far.csv", lambda q: ""),
    }
    chosen, n_pass = choose(sets["dev"], sets["oos_near"], sets["oos_far"])

    out = EVAL_DIR / "results"
    tag = args.model.replace("/", "_")  # 같은 조건은 같은 파일을 덮어쓴다. 이전 결과는 git 이력으로 본다
    if args.questions:
        ROLE["test"] = f"`--questions {args.questions.name}`. 기준값을 고를 때 보지 않는다"
        args.tag ="_".join(filter(None, [args.questions.stem, args.tag]))  # 커밋한 테스트 결과를 덮어쓰지 않는다
    if args.tag:
        tag += f"_{args.tag}"
        out = out / "experiments"  # 태그 붙은 실험 결과는 커밋하지 않는다 (.gitignore)
    out.mkdir(parents=True, exist_ok=True)
    a, c, base_a = args.threshold, args.clarify_threshold, settings_threshold()
    base_c = min(c, base_a)
    pos = [r for r in sets["dev"] + sets["test"] if answerable(r)]
    for name, rows in sets.items():
        with open(out / f"eval_{tag}_{name}.csv", "w", encoding="utf-8-sig", newline="") as f:
            w = csv.DictWriter(f, fieldnames=list(rows[0]))
            w.writeheader()
            for r in rows:
                w.writerow({**r, "retrieved": ";".join(f"{x}|{s}" for x, s in r["retrieved"]),
                            "judged": ";".join(f"{x}|{s}" for x, s in r["judged"]), "top3": ";".join(r["top3"])})
        (out / f"report_{tag}_{name}.md").write_text("\n".join(report(
            name, rows, sets, a, c, base_a, base_c, chosen, n_pass, engine.fingerprint, model_id, prefix, judge_id, args.judge_weight,
            pos, (mem_start, mem_loaded, peak_rss_gib()))) + "\n", encoding="utf-8")
    print(f"현재 a={a} c={c}, 선택 규칙 결과 {chosen} (통과 {n_pass}개). 보고서: {out}")


ROLE = {"dev": "개발용 (예시 128문장). 기준값은 이 세트와 범위 밖 두 세트로 고른다",
        "test": "테스트 (원본 평가 73문항). 기준값을 고를 때 보지 않는다. 다만 이전 구조에서 여러 번 봤다(D-61~D-65)",
        "oos_near": "범위 밖 near 50건 (주제는 같고 답이 없음). 기준값 선택에 쓴다",
        "oos_far": "범위 밖 far 50건 (어느 주제도 아님). 기준값 선택에 쓴다"}
KEYS = ["최종 정답률", "즉답 정답률", "되묻기 후 정답률", "답 있음 오답률", "되묻기 실패율", "답 있음 거절률",
        "답 없음 거절률", "답 없음 되묻기율", "답 없음 즉답률", "개인정보 경고율", "전체 되묻기율", "전체 오답률", "전체 정답률"]


def report(name, rows, sets, a, c, base_a, base_c, chosen, n_pass, fp, model_id, prefix, judge_id, w, pos, mem) -> list[str]:
    cur, base = summarize(rows, a, c), summarize(rows, base_a, base_c)
    has_ans = any(answerable(r) for r in rows)
    ms = [r["ms"] for r in rows]
    lines = [
        f"# 물어보기 평가 보고서: {name} ({date.today()})", "",
        f"- 설정 지문: `{fp}` (같은 지식 파일·설정으로 띄운 서비스의 `GET /health`와 같아야 한다)",
        f"- 구조: 근거 우선 (D-69). 허용된 근거(Q&A·문서 구절·화면)를 임베딩 코사인으로 {TOP_K}개 찾고, 판정 모델이 (질문, 근거)를 읽은 점수로 판정한다",
        f"- 검색 모델: `{model_id}`" + (f", 입력 앞말 `{prefix}`" if prefix else ""),
        "- 판정 모델: " + (f"`{judge_id}`, 근거 점수 = {w} × 판정 점수 + {round(1 - w, 2)} × 검색 코사인 (D-70)" if judge_id else "없음(코사인으로 판정)"),
        f"- 세트: {ROLE[name]}",
        f"- 질문 {len(rows)}개: 답 있음 {sum(map(answerable, rows))}, "
        f"답 없음 {sum(r['gold'] is not None and r['expected'] != PII and not answerable(r) for r in rows)}, "
        f"개인정보 {sum(r['expected'] == PII for r in rows)}"
        + (f", 답 내용 정답 모름 {unknown}(의도 상위 3개만 잼)" if (unknown := sum(r["gold"] is None for r in rows)) else ""),
        f"- 기준값: 즉답 a={a}, 되묻기 c={c}. 선택 규칙 결과는 a={chosen[0]}, c={chosen[1]} (규칙을 지키는 조합 {n_pass}개)"
        if chosen else f"- 기준값: 즉답 a={a}, 되묻기 c={c}. 선택 규칙을 지키는 조합 없음", "",
        "정답 기준은 답 내용이다. 즉답은 내보낸 근거가 기대 Q&A 또는 기대 문서·쪽이어야 하고, 되묻기는 후보에 정답 근거가 있으면 정답이다"
        "(사용자가 그 후보를 고르면 그 근거가 바로 보인다). 답 근거가 없는 질문은 즉답하지 않으면 맞다.", "",
    ]
    if name in ("dev", "test"):
        ans = [r for r in rows if r["expected"] not in (NO_ANSWER, PII)]
        hit = sum(r["expected"] in r["top3"] for r in ans)
        lines += ["## 명세 합격 기준", "", "| 지표 | 값 | 기준 | 판정 |", "|---|---|---|---|",
                  (f"| 의도 상위 3개 포함률 | {hit / len(ans):.3f} ({hit}/{len(ans)}) | {SPEC_TOP3} 이상 | "
                   f"{'통과' if hit / len(ans) >= SPEC_TOP3 else '**미달**'} |") if ans
                  else f"| 의도 상위 3개 포함률 | - (0/0) | {SPEC_TOP3} 이상 | 평가 대상 없음 (답 없음·개인정보 문항만 있음) |", "",
                  "의도 순위는 예시·Q&A 질문문·정의 문장과의 코사인에 핵심 명사 순서를 더한 것이고 판정에는 쓰지 않는다."
                  + (" 개발용은 예시 그 자체라 100%가 당연하다." if name == "dev" else ""), ""]
    lines += [f"## 현재 설정 결과와 설정값 비교", "",
              f"설정값 열은 settings.json의 확신 기준값 {base_a}를 즉답 기준에 넣은 것이다(되묻기 기준 {base_c}).", "",
              f"| 지표 | 설정값 a={base_a}, c={base_c} | 현재 a={a}, c={c} |", "|---|---|---|"]
    lines += [f"| {k} | {pct(base[k])} | {pct(cur[k])} |" for k in KEYS if base[k][1]]
    lines += ["", f"응답 시간 p50 {np.percentile(ms, 50):.0f}ms, p95 {np.percentile(ms, 95):.0f}ms (CPU, `engine.ask` 1건). "
              f"메모리 시작 {fmt_gib(mem[0])}, 모델·문서 로딩 후 {fmt_gib(mem[1])}, 최대 {fmt_gib(mem[2])}.", ""]
    if has_ans:
        lines += ["## 근거 검색 (기준값과 무관)", "", "답 있는 질문 중 정답 근거가 상위 k개 안에 있는 비율. 코사인 순은 검색, 판정 순은 판정 모델이 다시 매긴 순서다.", "",
                  "| 상위 k | 코사인 순 | 판정 순 |", "|---|---|---|"]
        lines += [f"| {k} | {pct(recall(rows, 'retrieved', k))} | {pct(recall(rows, 'judged', k))} |" for k in (1, 3, TOP_K)]
        lines += [""]
    if name in ("dev", "test") and has_ans:  # 양성이 없으면 AUROC를 못 잰다
        neg = {k: [r for r in sets[k] if not r["pii"]] for k in ("oos_near", "oos_far")}
        top = lambda r: r["judged"][0][1] if r["judged"] else 0.0
        cos = lambda r: r["retrieved"][0][1] if r["retrieved"] else 0.0
        mine = [r for r in rows if answerable(r) and not r["pii"]]
        auroc = lambda f, xs: roc_auc_score([1] * len(mine) + [0] * len(xs), [f(r) for r in mine + xs])
        lines += ["## 답 있는 질문과 범위 밖 가르기 (AUROC, 기준값과 무관)", "", f"양성은 이 세트의 답 있는 질문 {len(mine)}건. 0.5는 무작위, 1은 완벽.", "",
                  "| 점수 | oos_near | oos_far |", "|---|---|---|",
                  f"| 판정 점수 최고점 | {auroc(top, neg['oos_near']):.3f} | {auroc(top, neg['oos_far']):.3f} |",
                  f"| 검색 코사인 최고점 | {auroc(cos, neg['oos_near']):.3f} | {auroc(cos, neg['oos_far']):.3f} |", ""]
    lines += [f"## 즉답 기준 a를 바꾸면 (c={c} 고정, c > a면 c=a)", "", "| a | " + " | ".join(KEYS) + " |", "|---|" + "---|" * len(KEYS)]
    for x in sorted({*[round(v, 2) for v in np.arange(0.05, 1.0, 0.05)], a, base_a}):
        s = summarize(rows, x, min(c, x))
        lines.append(f"| {x}{' ←' if x == a else ''}{' 설정값' if x == base_a else ''} | " + " | ".join(pct(s[k]) for k in KEYS) + " |")
    lines += ["", f"## 되묻기 기준 c를 바꾸면 (a={a} 고정)", "", "| c | " + " | ".join(KEYS) + " |", "|---|" + "---|" * len(KEYS)]
    for x in sorted({0.0, *[round(v, 2) for v in np.arange(0.05, a + 1e-9, 0.05)], c, a}):
        s = summarize(rows, a, x)
        lines.append(f"| {x}{' ←' if x == c else ''}{' (되묻기 끔)' if x == a else ''} | " + " | ".join(pct(s[k]) for k in KEYS) + " |")
    fails = []
    for r in rows:
        if r["gold"] is None:
            continue
        st, refs = decide(r, a, c)
        if not correct(r, st, refs) or (answerable(r) and st == "no_answer"):
            fails.append(f"| {r['question']} | {r['gold'] or '답 없음'} | {st} | {';'.join(refs)} | "
                         + "; ".join(f"{x} {s:.4f}" for x, s in r["judged"][:3]) + " |")
    lines += ["", f"## 틀린 것과 답 있는데 거절한 것 {len(fails)}건 (a={a}, c={c})", ""]
    lines += ["| 질문 | 정답 근거 | 판정 | 내보낸 근거 | 판정 상위 3개 |", "|---|---|---|---|---|", *fails] if fails else ["없음."]
    lines += ["", "## 한계", "",
              "- 개발용 정답은 예시의 의도에서 기계적으로 만들었다(Q&A 의도는 그 Q&A와 출처 쪽, DOC 의도는 지정 문서의 해당 쪽, 화면 의도는 화면). "
              "예시가 Q&A·문서에 없는 세부를 물어도 그 근거를 정답으로 센다.",
              "- 테스트 73문항은 이전 구조(D-61~D-67)에서 여러 번 봤다. 독립 세트가 아니다.",
              "- 1문항이 답 있음 기준 1~2%p를 움직이는 규모다. 문서 4개·구절 19개라 검색 지표가 높게 나오기 쉽다."]
    return lines


if __name__ == "__main__":
    main()
