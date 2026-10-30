"""물어보기 평가. 더미팩 eval_questions.csv로 분류·판정을 재고 결과 CSV와 보고서를 남긴다.

    python -m eval.run_eval [--model dragonkue/BGE-m3-ko]
"""
import argparse
import csv
import os
import time
from datetime import date
from pathlib import Path

import numpy as np

from app.engine import Engine, has_pii
from app.kb import read_csv
from app.main import load_embedder, seed_docs

PACK = Path(os.environ.get("DUMMY_PACK_DIR",
                           Path(__file__).resolve().parents[2] / "seed" / "dummy-pack"))
NO_ANSWER, PII = "답 없음", "개인정보 경고"


def judge(row: dict, t: float, dt: float) -> tuple[str, str | None]:
    """기록된 점수로 임계값별 판정을 다시 계산한다 (engine.ask와 같은 규칙)."""
    if row["pii"]:
        return "pii_warning", None
    if row["top_score"] >= t:
        return "answered", row["top_intent"]
    if row["passage_score"] >= dt:
        return "answered", None  # 문서 구절 답변
    return "no_answer", None


def is_correct(expected: str, status: str, intent: str | None) -> bool:
    if expected == PII:
        return status == "pii_warning"
    if expected == NO_ANSWER:
        return status == "no_answer"
    return status == "answered" and intent == expected


def summarize(rows: list[dict], t: float, dt: float) -> dict:
    ans = [r for r in rows if r["expected"] not in (NO_ANSWER, PII)]
    none = [r for r in rows if r["expected"] == NO_ANSWER]
    pii = [r for r in rows if r["expected"] == PII]
    j = {id(r): judge(r, t, dt) for r in rows}
    pct = lambda xs, f: 100 * sum(map(f, xs)) / len(xs) if xs else 0.0
    return {
        "답 있음 정답률": pct(ans, lambda r: is_correct(r["expected"], *j[id(r)])),
        "답 있음 오답률": pct(ans, lambda r: j[id(r)][0] == "answered" and j[id(r)][1] != r["expected"]),
        "답 있음 거절률": pct(ans, lambda r: j[id(r)][0] == "no_answer"),
        "답 없음 거절률": pct(none, lambda r: j[id(r)][0] == "no_answer"),
        "개인정보 경고율": pct(pii, lambda r: j[id(r)][0] == "pii_warning"),
        "전체 정답률": pct(rows, lambda r: is_correct(r["expected"], *j[id(r)])),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default="dragonkue/BGE-m3-ko")
    ap.add_argument("--threshold", type=float, default=0.55)
    ap.add_argument("--doc-threshold", type=float, default=0.6)
    args = ap.parse_args()

    embed = load_embedder(args.model)
    engine = Engine(embed, PACK / "07_물어보기", args.threshold, args.doc_threshold)
    seed_docs(engine, PACK / "08_문서")
    allowed = list(engine.docs)

    rows = []
    for q in read_csv(PACK / "07_물어보기" / "eval_questions.csv"):
        t0 = time.perf_counter()
        res = engine.ask(q["question"], allowed, list(engine.qa))
        ms = (time.perf_counter() - t0) * 1000
        qvec = embed([q["question"]])[0]
        ranked = engine.classify(qvec)
        passages = engine.search(q["question"], qvec, set(allowed), 3)
        rows.append({
            "question": q["question"], "expected": q["expected_intent"],
            "pii": has_pii(q["question"]),
            "status": res["status"], "intent": res["intent"],
            "top_intent": ranked[0][0], "top_score": round(ranked[0][1], 4),
            "top3": ";".join(i for i, _ in ranked[:3]),
            "passage_score": passages[0]["score"] if passages else -1.0,
            "passage_title": passages[0]["title"] if passages else "",
            "ms": round(ms, 1),
        })

    out = Path(__file__).resolve().parent / "results"
    out.mkdir(exist_ok=True)
    stamp = date.today().strftime("%Y%m%d")
    tag = args.model.replace("/", "_")
    with open(out / f"eval_{stamp}_{tag}.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)

    ans = [r for r in rows if r["expected"] not in (NO_ANSWER, PII)]
    top1 = 100 * np.mean([r["top_intent"] == r["expected"] for r in ans])
    top3 = 100 * np.mean([r["expected"] in r["top3"].split(";") for r in ans])
    p95 = float(np.percentile([r["ms"] for r in rows], 95))

    lines = [
        f"# 물어보기 평가 보고서 ({date.today()})", "",
        f"- 모델: `{args.model}`",
        f"- 질문: {len(rows)}개 (답 있음 {len(ans)}, 답 없음 "
        f"{sum(r['expected'] == NO_ANSWER for r in rows)}, 개인정보 "
        f"{sum(r['expected'] == PII for r in rows)})",
        f"- 의도 분류 top-1 {top1:.1f}%, top-3 {top3:.1f}% (임계값 무시, 답 있음 질문 기준)",
        f"- 응답 시간 p95 {p95:.0f}ms (CPU, 질문 1건, 임베딩 포함)", "",
        "## 임계값별 판정", "",
        "의도 임계값 t, 문서 구절 임계값 dt. dt=off는 문서 구절 답변을 끈 경우.", "",
    ]
    metrics = list(summarize(rows, 0.6, 0.6))
    lines += ["| t | dt | " + " | ".join(metrics) + " |",
              "|---|---|" + "---|" * len(metrics)]
    for t in np.arange(0.40, 0.91, 0.05):
        for dt in (0.5, 0.6, 0.7, float("inf")):
            s = summarize(rows, t, dt)
            dts = "off" if dt == float("inf") else f"{dt:.2f}"
            lines.append(f"| {t:.2f} | {dts} | " + " | ".join(f"{v:.1f}" for v in s.values()) + " |")

    t, dt = args.threshold, args.doc_threshold
    fails = [r for r in rows if not is_correct(r["expected"], *judge(r, t, dt))]
    lines += ["", f"## 실패 사례 (t={t}, dt={dt})", "",
              "| 질문 | 기대 | 판정 | 1위 의도(점수) | 구절 점수 |", "|---|---|---|---|---|"]
    for r in fails:
        st, it = judge(r, t, dt)
        lines.append(f"| {r['question']} | {r['expected']} | {st} {it or ''} | "
                     f"{r['top_intent']} ({r['top_score']}) | {r['passage_score']} |")
    lines += ["", "## 한계", "",
              "- 질문 73개 규모라 일반화 근거로 작다.",
              "- 문서 구절 정답 표시가 더미팩에 없어 Recall@5·MRR 등 구절 검색 지표는 재지 않았다."]
    (out / f"report_{stamp}_{tag}.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines[:8]))


if __name__ == "__main__":
    main()
