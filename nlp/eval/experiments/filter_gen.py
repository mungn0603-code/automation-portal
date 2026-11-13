"""실험 ④ 변형 B: 예상 질문 중 근거와 관련도가 낮은 것을 근거별로 버린다 (Doc2Query--, Gospodinov 외 2023).

관련도 = 지금 판정 모델이 (예상 질문, 근거 원문)에 준 점수. 근거별 하위 DROP 비율을 버린다.
    python -m eval.experiments.filter_gen  →  eval/experiments/gen_questions_filtered.csv
"""
import csv
import json
from pathlib import Path

from app.main import ANSWER_RERANKER, ANSWER_RERANKER_REVISION, load_reranker

DROP = 0.3
HERE = Path(__file__).parent


def main():
    text = {e["id"]: e["text"] for e in json.loads((HERE / "evidence.json").read_text(encoding="utf-8"))}
    with open(HERE.parents[2] / "seed" / "dummy-pack" / "07_물어보기" / "expected_questions.csv", encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    scores = load_reranker(ANSWER_RERANKER, ANSWER_RERANKER_REVISION)([(r["question"], text[r["evidence"]]) for r in rows])
    keep = []
    for ev in dict.fromkeys(r["evidence"] for r in rows):
        group = sorted(((s, r) for s, r in zip(scores, rows) if r["evidence"] == ev), key=lambda x: -x[0])
        keep += [r for _, r in group[: round(len(group) * (1 - DROP))]]
    with open(HERE / "gen_questions_filtered.csv", "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, ["evidence", "question"])
        w.writeheader()
        w.writerows(keep)
    print(f"{len(rows)} → {len(keep)}")


if __name__ == "__main__":
    main()
