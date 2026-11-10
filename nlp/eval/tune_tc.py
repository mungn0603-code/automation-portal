"""t·c 다시 고르기 (D-61). 고르는 규칙은 결과를 보기 전에 이 파일과 decisions.md D-61에 적었다.

조정 세트 결과 CSV(run_eval --tag)를 읽어 기록한 점수로 다시 판정한다. a·dr·dt·m은 고정이다.

    python -m eval.run_eval --tag orig --questions eval/final_test.csv   # holdout, dev_answerable, oos_near, oos_far도
    python -m eval.tune_tc --tag orig

규칙
1. 제약: 범위 밖(oos_near·oos_far) 즉답 0건, 답 있는 조정 세트(final_test·holdout·dev_answerable) 즉답 오답 0건,
   oos_far 되묻기 5건(10%) 이하.
2. 목표: final_test 답 있음 정답(즉답 + 되묻기 후 정답, 답 내용 기준) 최대. holdout·dev_answerable은 의도 기준이라 제약에만 쓴다.
3. 동점이면 final_test 즉답 정답이 많은 쪽, 그다음 t가 큰 쪽, 그다음 c가 큰 쪽(보수적).

--far-clarify-max -1 이면 1의 oos_far 되묻기 상한을 끈다 (D-64). 되묻기는 사용자에게 선택지를 주므로 범위 밖에도 허용하고,
범위 밖은 즉답만 막는다. 동점 규칙 3 때문에 같은 정답이면 c가 큰 쪽(되묻기가 적은 쪽)을 고른다.

--a-dr 이면 t·c를 서비스 기본값으로 고정하고 a(답할 수 있나)와 dr(구절 재순위)을 0.00~1.00에서 고른다 (D-65).
제약과 목표는 1·2와 같다(oos_far 되묻기 상한은 --far-clarify-max를 따른다). 동점이면 즉답 정답이 많은 쪽, 그다음 dr이 큰 쪽,
그다음 a가 큰 쪽(보수적).
"""
import argparse
import csv
import sys
from pathlib import Path

import numpy as np

from app.main import ASK_ANSWERABLE_THRESHOLD, DOC_RERANK_THRESHOLD, DOC_THRESHOLD
from eval.run_eval import INF, NO_ANSWER, PII, answer_ok, answerable, decide

MODEL = "dragonkue_multilingual-e5-small-ko-v2"
POS, OOS = ("final_test", "holdout", "dev_answerable"), ("oos_near", "oos_far")
ALWAYS = {"gold_refs", "top_ref", "base_ref", "pass_ref"}
GRID = [round(x, 2) for x in np.arange(0.50, 0.901, 0.01)]


def typed(r: dict) -> dict:
    """결과 CSV 한 행을 run_eval이 쓰던 값으로 되돌린다. 빈 칸은 그 행에 기록이 없던 열이라 뺀다.
    모든 행에 늘 있는 답 내용 열만 빈 문자열로 둔다. top_ref_rr 등을 빈 값으로 남기면 decide가 top_ref로 돌아가지 못한다."""
    out = {}
    for k, v in r.items():
        if v == "" and k not in ALWAYS:
            continue
        if v in ("True", "False"):
            out[k] = v == "True"
            continue
        try:
            out[k] = v if "ref" in k else float(v)
        except ValueError:
            out[k] = v
    return out


def count(rows, cfg):
    j = [(r, *decide(r, *cfg)) for r in rows]
    wrong = sum(st == "answered" and not answer_ok(r, st, it, ref) for r, st, it, ref in j)
    ans = [(r, st, it, ref) for r, st, it, ref in j if answerable(r)]
    return {"오답": wrong, "정답": sum(answer_ok(r, st, it, ref) for r, st, it, ref in ans),
            "즉답 정답": sum(st == "answered" and answer_ok(r, st, it, ref) for r, st, it, ref in ans),
            "되묻기": sum(st == "clarify" for _, st, _, _ in j), "질문": len(rows)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", required=True)
    ap.add_argument("--far-clarify-max", type=int, default=5, help="oos_far 되묻기 상한. -1이면 끈다 (D-64)")
    ap.add_argument("--a-dr", action="store_true", help="t·c 고정, a·dr을 고른다 (D-65)")
    args = ap.parse_args()
    res = Path(__file__).resolve().parent / "results" / "experiments"
    sets = {}
    for name in POS + OOS:
        f = res / f"eval_{MODEL}_{name}_{args.tag}.csv"
        sets[name] = [typed(r) for r in csv.DictReader(open(f, encoding="utf-8-sig"))]
        assert all(r["expected"] == NO_ANSWER for r in sets[name]) or name in POS, name
    fixed = dict(dt=DOC_THRESHOLD, m=0.0, a=ASK_ANSWERABLE_THRESHOLD, dr=DOC_RERANK_THRESHOLD)

    def stats(t, c):
        cfg = (t, fixed["dt"], fixed["m"], c, fixed["a"], fixed["dr"])
        return {name: count(rows, cfg) for name, rows in sets.items()}

    if args.a_dr:
        from app.main import ASK_CLARIFY_THRESHOLD, ASK_THRESHOLD
        t, c = ASK_THRESHOLD, ASK_CLARIFY_THRESHOLD
        unit = [round(x, 2) for x in np.arange(0.0, 1.001, 0.01)]
        ok = []
        for a in unit:
            for dr in unit:
                cfg = (t, fixed["dt"], fixed["m"], c, a, dr)
                s = {name: count(rows, cfg) for name, rows in sets.items()}
                if (all(s[n]["오답"] == 0 for n in POS + OOS)
                        and (args.far_clarify_max < 0 or s["oos_far"]["되묻기"] <= args.far_clarify_max)):
                    ok.append((s["final_test"]["정답"], s["final_test"]["즉답 정답"], dr, a, s))
        if not ok:
            sys.exit("제약을 지키는 a·dr이 없다")
        *_, dr, a, s = max(ok, key=lambda x: x[:4])
        best = max(x[0] for x in ok)
        print(f"고른 값: a={a}, dr={dr} (고정 t={t}, c={c}, dt={fixed['dt']}, m={fixed['m']}), 제약을 지키는 조합 {len(ok)}개, "
              f"최대 정답 {best}을 내는 dr 범위 {min(x[2] for x in ok if x[0] == best)}~{max(x[2] for x in ok if x[0] == best)}")
        print("| 세트 | 질문 | 즉답 오답 | 답 있음 정답 | 즉답 정답 | 되묻기 |\n|---|---|---|---|---|---|")
        for n, v in s.items():
            print(f"| {n} | {v['질문']} | {v['오답']} | {v['정답']} | {v['즉답 정답']} | {v['되묻기']} |")
        return

    ok = []
    for t in GRID:
        for c in [x for x in GRID if x <= t] + [INF]:
            s = stats(t, c)
            if (all(s[n]["오답"] == 0 for n in POS + OOS) and (args.far_clarify_max < 0 or s["oos_far"]["되묻기"] <= args.far_clarify_max)):
                ok.append((s["final_test"]["정답"], s["final_test"]["즉답 정답"], t, c if c != INF else 9.0, c, s))
    if not ok:
        sys.exit("제약을 지키는 t·c가 없다")
    *_, t, _, c, s = max(ok, key=lambda x: x[:4])
    print(f"고른 값: t={t}, c={'off' if c == INF else c} (고정 {fixed}), 제약을 지키는 조합 {len(ok)}개")
    print("| 세트 | 질문 | 즉답 오답 | 답 있음 정답 | 즉답 정답 | 되묻기 |\n|---|---|---|---|---|---|")
    for n, v in s.items():
        print(f"| {n} | {v['질문']} | {v['오답']} | {v['정답']} | {v['즉답 정답']} | {v['되묻기']} |")


if __name__ == "__main__":
    main()
