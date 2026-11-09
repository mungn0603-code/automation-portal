"""의도 예시 leave-one-out (D-62, D-63). 예시 하나를 빼고 나머지 예시·Q&A 질문문(·정의 문장)으로 분류한다.

봉인한 73건을 보지 않고 판단을 비교하기 위한 측정이다. 지식 파일, 의도 정의 파일, 서비스 모델만 읽는다.
핵심 명사는 예시를 보고 썼으므로 빠진 예시의 명사도 목록에 남는다. 명사 쪽 수치는 낙관적이다.

    python -m eval.loo_examples [--rules 의도정의.yaml] [--tag 이름]   # results/experiments/loo_examples[_이름].csv
"""
import argparse
import csv
from collections import Counter
from pathlib import Path

import numpy as np

from app.engine import Engine
from app.main import EMBEDDING_MODEL, EMBEDDING_PREFIX, EMBEDDING_REVISION, load_embedder
from eval.run_eval import PACK


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--rules", type=Path)
    ap.add_argument("--tag", default="")
    args = ap.parse_args()
    engine = Engine(load_embedder(EMBEDDING_MODEL, EMBEDDING_REVISION, EMBEDDING_PREFIX), PACK / "07_물어보기",
                    threshold=1.0, doc_threshold=1.0, rules_file=args.rules)
    examples = [r["example"] for r in csv.DictReader(
        (PACK / "07_물어보기" / "intent_examples.csv").open(encoding="utf-8-sig"))]
    rows = []
    for i, text in enumerate(examples):  # 앞 len(examples)개가 예시, 뒤는 Q&A 질문문 (Engine.__init__)
        keep = np.arange(len(engine.ex_intents)) != i
        sims = engine.ex_vecs[keep] @ engine.ex_vecs[i]
        best: dict[str, float] = {}
        for intent, s in zip(np.array(engine.ex_intents)[keep], sims):
            best[intent] = max(best.get(intent, -1.0), float(s))
        ranked = engine.reorder(text, sorted(best.items(), key=lambda x: -x[1]))
        true = engine.ex_intents[i]
        rank = [k for k, _ in ranked].index(true) + 1
        rows.append({"example": text, "intent": true, "rank": rank,
                     "top1": ranked[0][0], "top1_score": round(ranked[0][1], 4),
                     "top2": ranked[1][0], "top2_score": round(ranked[1][1], 4)})

    out = Path(__file__).resolve().parent / "results" / "experiments" / f"loo_examples{'_' + args.tag if args.tag else ''}.csv"
    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)

    n = len(rows)
    print(f"예시 {n}개: 1위 {sum(r['rank'] == 1 for r in rows)}, 2위 {sum(r['rank'] == 2 for r in rows)}, "
          f"3위 {sum(r['rank'] == 3 for r in rows)}, 4위 이하 {sum(r['rank'] > 3 for r in rows)}")
    # 정답이 2위이고 1위가 다른 의도인 쌍. 두 의도 규칙이 다룰 수 있는 경우는 이것뿐이다
    pairs = Counter((r["intent"], r["top1"]) for r in rows if r["rank"] == 2)
    print("\n| 정답(prefer) | 1위(over) | 건수 | 예시 |\n|---|---|---|---|")
    for (a, b), c in pairs.most_common():
        ex = " / ".join(r["example"] for r in rows if r["rank"] == 2 and (r["intent"], r["top1"]) == (a, b))
        print(f"| {a} | {b} | {c} | {ex} |")
    print("\n4위 이하:", [(r["example"], r["intent"], r["top1"]) for r in rows if r["rank"] > 3])


if __name__ == "__main__":
    main()
