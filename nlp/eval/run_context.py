"""문맥 후속 질문 평가 (D-72). 두 턴짜리 쌍으로 기억 끔과 켬을 비교한다.

기억 켬은 서비스와 같이 1턴 원문과 1턴만의 최고점을 직전 질문으로 넘긴다. 채점은 2턴만, run_eval과 같은 답 내용 기준이다.
- follow: 2턴만으로는 알 수 없는 후속 질문. 정답 근거가 즉답되거나 되묻기 후보에 있어야 맞다
- switch_oos: 2턴이 범위 밖. "답 없음"으로 끝나야 정상
- switch_vague: 2턴이 다른 주제의 짧은 질문. 2턴 정답이 즉답되거나 후보에 있어야 맞다

    python -m eval.run_context                                  # 개발용 eval/context_pairs.csv
    python -m eval.run_context eval/context_pairs_test.csv      # 테스트
"""
import csv
import sys
import time
from pathlib import Path

import numpy as np

from app.engine import Engine
from app.kb import read_csv
from app.main import (ANSWER_RERANKER, ANSWER_RERANKER_REVISION, ASK_CANDIDATES, ASK_CLARIFY_THRESHOLD,
                      ASK_JUDGE_WEIGHT, ASK_THRESHOLD, EMBEDDING_MODEL, EMBEDDING_PREFIX, EMBEDDING_REVISION, load_embedder,
                      load_reranker, seed_docs)
from eval.run_eval import EVAL_DIR, NO_ANSWER, PACK, answerable, correct, gold_refs, ref

SETS = {"follow": ("이어지는 질문", "2턴이 앞 질문 없이는 알 수 없는 질문. 정답 근거가 나오면 정상"),
        "switch_oos": ("주제가 바뀐 범위 밖 질문", "2턴이 회사 지식에 없는 질문. \"답 없음\"으로 끝나면 정상"),
        "switch_vague": ("주제가 바뀐 짧은 질문", "2턴이 다른 주제를 짧게 물은 질문. 2턴 주제의 정답이 나오면 정상")}
ANS_LABELS = [("즉답 정답", "바로 답했고 맞음"), ("되묻기 후 정답", "되물었고 후보에 정답 있음"), ("오답", "바로 답했는데 틀림"),
              ("되묻기 실패", "되물었는데 후보에 정답 없음"), ("거절", "답 없음으로 끝남")]
OOS_LABELS = [("거절", "답 없음으로 끝남 (정상)"), ("되묻기", "엉뚱한 후보로 되물음"), ("즉답", "엉뚱한 답을 바로 내놓음")]


def refs_of(res: dict) -> list[str]:
    return [ref(res["answer"])] if res["status"] == "answered" else [ref(e) for e in res["candidates"]]


def outcome(row: dict, res: dict) -> str:
    st = res["status"]
    if not answerable(row):
        return {"no_answer": "거절", "clarify": "되묻기", "answered": "즉답"}[st]
    ok = correct(row, st, refs_of(res))
    return {("answered", True): "즉답 정답", ("clarify", True): "되묻기 후 정답", ("answered", False): "오답",
            ("clarify", False): "되묻기 실패"}.get((st, ok), "거절")


def good(r: dict, m: str) -> bool:
    """범위 밖 세트는 답 없음만 정상. 다른 세트의 답 없는 질문은 run_eval처럼 즉답하지 않으면 정상이다."""
    if r["kind"] == "switch_oos":
        return r[f"{m}_result"] == "거절"
    return r[f"{m}_result"] in ("즉답 정답", "되묻기 후 정답") or (not r["gold"] and r[f"{m}_result"] in ("거절", "되묻기"))


def main():
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else EVAL_DIR / "context_pairs.csv"
    embed = load_embedder(EMBEDDING_MODEL, EMBEDDING_REVISION, EMBEDDING_PREFIX)
    engine = Engine(embed, PACK / "07_물어보기", ASK_THRESHOLD, ASK_CLARIFY_THRESHOLD, ASK_CANDIDATES,
                    rules_file=PACK / "07_물어보기" / "intent_definitions.yaml",
                    judge=load_reranker(ANSWER_RERANKER, ANSWER_RERANKER_REVISION), judge_weight=ASK_JUDGE_WEIGHT)
    seed_docs(engine, PACK / "08_문서")
    allowed, allowed_qa = list(engine.docs), list(engine.qa)
    screen = set(engine.screens)

    rows = []
    for p in read_csv(path):
        row = {"expected": p["expected_intent"] or NO_ANSWER, "gold": gold_refs(p, p["expected_intent"] in screen)}
        prev = (p["turn1"], engine.ask(p["turn1"], allowed, allowed_qa).get("_top", 0.0))  # 반올림 전 점수
        out = {"kind": p["kind"], "turn1": p["turn1"], "turn2": p["turn2"], "gold": row["gold"]}
        for mode, pv in (("off", None), ("on", prev)):
            t0 = time.perf_counter()
            res = engine.ask(p["turn2"], allowed, allowed_qa, previous=pv)
            out[f"{mode}_ms"] = (time.perf_counter() - t0) * 1000
            out[f"{mode}_status"], out[f"{mode}_context"] = res["status"], res["context_used"]
            out[f"{mode}_result"], out[f"{mode}_refs"] = outcome(row, res), ";".join(refs_of(res))
        # 다시 찾기가 일어나는 턴(2턴만으로 즉답 아님)의 점수 차이: 이어 붙인 최고점 − max(2턴만, 1턴만). 0보다 커야 쓴다
        own = engine.ask(p["turn2"], allowed, allowed_qa)
        if own["status"] != "answered":
            joined = f"{p['turn1']} {p['turn2']}"
            alt = engine.judged(joined, embed([joined])[0], set(allowed), set(allowed_qa))
            out["margin"] = round((alt[0]["score"] if alt else 0.0) - max(own.get("_top", 0.0), prev[1]), 4)
        else:
            out["margin"] = ""
        rows.append(out)

    L = [f"# 문맥 후속 질문 평가 ({path.name})", "",
         f"즉답 기준 {ASK_THRESHOLD}, 되묻기 기준 {ASK_CLARIFY_THRESHOLD}, 판정 비중 {ASK_JUDGE_WEIGHT}. "
         "모든 쌍은 두 번 물어보고 2턴만 채점했다. 기억 끔 = 2턴만 보고 답함, 기억 켬 = 1턴을 기억한 채 2턴에 답함.", ""]
    for kind, (title, desc) in SETS.items():
        rs = [r for r in rows if r["kind"] == kind]
        if not rs:
            continue
        L += [f"## {title} {len(rs)}건", "", desc, "", "| 결과 | 기억 끔 | 기억 켬 |", "|---|---|---|"]
        if kind != "switch_oos":
            L.append(f"| **최종 정답** | **{sum(good(r, 'off') for r in rs)}** | **{sum(good(r, 'on') for r in rs)}** |")
        extra = [("되묻기", "답 없는 질문에 되물음 (정상)"), ("즉답", "답 없는 질문에 바로 답함")]
        for key, label in (OOS_LABELS if kind == "switch_oos" else ANS_LABELS + extra):
            on = sum(r["on_result"] == key for r in rs)
            off = sum(r["off_result"] == key for r in rs)
            if (key, label) in extra and not on + off:
                continue
            if key == "거절" and kind != "switch_oos" and any(not r["gold"] for r in rs):
                label += " (답 없는 질문이면 정상)"
            L.append(f"| {'**' + label + '**' if kind == 'switch_oos' and key == '거절' else label} | {off} | {on} |")
        L += [f"| 합계 | {len(rs)} | {len(rs)} |", ""]
    L += ["## 응답 시간 (2턴)", "", "| 지표 | 기억 끔 | 기억 켬 |", "|---|---|---|"]
    for q in (50, 95):
        L.append(f"| p{q} | {np.percentile([r['off_ms'] for r in rows], q):.0f}ms | "
                 f"{np.percentile([r['on_ms'] for r in rows], q):.0f}ms |")
    L += ["", "## 점수 차이 (다시 찾은 쌍)", "", "이어 붙인 최고점 − max(2턴만, 1턴만). 0보다 크면 이어 붙인 후보를 쓴다.", "",
          "| 세트 | 다시 찾은 쌍 | 0보다 큼 | 가장 작은 양수 | 가장 큰 값 |", "|---|---|---|---|---|"]
    for kind, (title, _) in SETS.items():
        ms = [r["margin"] for r in rows if r["kind"] == kind and r["margin"] != ""]
        pos = [m for m in ms if m > 0]
        L.append(f"| {title} | {len(ms)} | {len(pos)} | {min(pos) if pos else '-'} | {max(ms) if ms else '-'} |")
    L += ["", "## 기억 켬에서 틀린 쌍", "", "| 세트 | 1턴 | 2턴 | 결과 | 기억 끔 결과 | 점수 차이 | 보여 준 근거 |", "|---|---|---|---|---|---|---|"]
    L += [f"| {SETS[r['kind']][0]} | {r['turn1']} | {r['turn2']} | {r['on_result']} | {r['off_result']} | {r['margin']} | {r['on_refs']} |"
          for r in rows if not good(r, "on")]

    out = EVAL_DIR / "results" / "experiments"  # 새 세트의 실험 결과라 커밋하지 않는다 (.gitignore)
    out.mkdir(parents=True, exist_ok=True)
    with open(out / f"{path.stem}_eval.csv", "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0]))
        w.writeheader()
        w.writerows(rows)
    (out / f"{path.stem}_report.md").write_text("\n".join(L) + "\n", encoding="utf-8")
    print(out / f"{path.stem}_report.md")


if __name__ == "__main__":
    main()
