"""실험 ⑧: 판정 모델(mmarco)을 예상 질문(답 있음)과 어려운 오답(주제만 같음)으로 미세조정한다.

    python -m eval.experiments.finetune_judge <출력 폴더> [--half]
--half: 근거를 시드로 절반만 골라 학습(변형 B, 일반화 확인). 학습한 근거 목록은 출력 폴더의 train_evidence.json.
설정은 사전 등록 값으로 고정한다(accuracy-log ⑧). 평가 세트는 읽지 않는다.
"""
import json
import os
import random
import sys
from pathlib import Path

import numpy as np
import torch

from app.engine import Engine
from app.kb import read_csv
from app.main import (ANSWER_RERANKER, ANSWER_RERANKER_REVISION, EMBEDDING_MODEL, EMBEDDING_PREFIX,
                      EMBEDDING_REVISION, load_embedder)
from eval.run_eval import PACK, seed_docs

EPOCHS, LR, BATCH, WARMUP, SEED, NOISE = 3, 2e-5, 16, 0.1, 42, 0.93
MICRO = int(os.environ.get("FT_MICRO_BATCH", BATCH))  # 한 번에 모델에 넣는 쌍 수. 학습 결과에는 영향 없음
HERE = Path(__file__).parent


def judge_texts(eng: Engine, embed, rows: list[dict]) -> list[str]:
    """근거 id별 판정 원문. 엔진과 같다. 문서 쪽은 그 쪽 구절 중 질문과 코사인이 가장 높은 구절."""
    qv = embed([r["question"] for r in rows])
    chunks, vecs = eng._index
    out = []
    for r, v in zip(rows, qv):
        kind, key = r["evidence"].split(":", 1)
        if kind == "QA":
            out.append(eng.qa_texts[eng.qa_keys.index(key)])
        elif kind == "SCREEN":
            out.append(eng.screen_texts[eng.screens.index(key)])
        else:
            title, page = key.rsplit(":", 1)
            idx = [i for i, c in enumerate(chunks) if c["title"] == title and c["page"] == int(page)]
            out.append(chunks[max(idx, key=lambda i: float(vecs[i] @ v))]["text"])
    return out


def main():
    out_dir, half = Path(sys.argv[1]), "--half" in sys.argv
    random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
    embed = load_embedder(EMBEDDING_MODEL, EMBEDDING_REVISION, EMBEDDING_PREFIX)
    kb = PACK / "07_물어보기"
    eng = Engine(embed, kb, 0.76, 0.52, rules_file=kb / "intent_definitions.yaml")
    seed_docs(eng, PACK / "08_문서")

    pos = read_csv(kb / "expected_questions.csv")
    neg = read_csv(HERE / "hard_negatives.csv")
    # 예상 질문과 거의 같은 오답 예시는 답이 있을 수 있어 뺀다 (⑤에서 찾은 규칙)
    sim = embed([r["question"] for r in neg]) @ embed([r["question"] for r in pos]).T
    neg = [r for r, s in zip(neg, sim.max(1)) if s < NOISE]
    evidence = sorted({r["evidence"] for r in pos})
    if half:
        evidence = sorted(random.Random(SEED).sample(evidence, len(evidence) // 2))
        pos = [r for r in pos if r["evidence"] in evidence]
        neg = [r for r in neg if r["evidence"] in evidence]
    data = list(zip([r["question"] for r in pos + neg], judge_texts(eng, embed, pos + neg),
                    [1.0] * len(pos) + [0.0] * len(neg)))
    print(f"근거 {len(evidence)} | 양성 {len(pos)} | 음성 {len(neg)} (노이즈 제외 후)")

    from sentence_transformers import CrossEncoder
    ce = CrossEncoder(ANSWER_RERANKER, revision=ANSWER_RERANKER_REVISION, device="cpu", max_length=512)
    model, tok = ce.model, ce.tokenizer
    steps = EPOCHS * -(-len(data) // BATCH)
    opt = torch.optim.AdamW(model.parameters(), lr=LR)
    sched = torch.optim.lr_scheduler.LambdaLR(  # 선형 워밍업 후 선형 감소 (transformers 기본과 같은 모양)
        opt, lambda s: s / max(1, WARMUP * steps) if s < WARMUP * steps else max(0.0, (steps - s) / (steps * (1 - WARMUP))))
    loss_fn = torch.nn.BCEWithLogitsLoss()
    model.train()
    for ep in range(EPOCHS):
        random.Random(SEED + ep).shuffle(data)
        total = 0.0
        for b in range(0, len(data), BATCH):
            batch = data[b:b + BATCH]
            # 메모리가 부족하면 작게 나눠 기울기를 모은다. 배치 평균 손실과 같은 값이다(드롭아웃 난수만 다름)
            for m in range(0, len(batch), MICRO):
                q, t, y = zip(*batch[m:m + MICRO])
                enc = tok(list(q), list(t), truncation="only_second", max_length=512, padding=True, return_tensors="pt")
                loss = loss_fn(model(**enc).logits.view(-1), torch.tensor(y)) * len(y) / len(batch)
                loss.backward()
                total += loss.item() * len(batch)
            opt.step(); sched.step(); opt.zero_grad()
        print(f"에포크 {ep + 1}/{EPOCHS} 평균 손실 {total / len(data):.4f}", flush=True)
    model.eval()
    ce.save(str(out_dir))
    (out_dir / "train_evidence.json").write_text(json.dumps(evidence, ensure_ascii=False, indent=1), encoding="utf-8")
    (out_dir / "train_questions.json").write_text(json.dumps([q for q, _, _ in data], ensure_ascii=False), encoding="utf-8")


if __name__ == "__main__":
    main()
