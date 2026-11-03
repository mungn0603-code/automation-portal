"""ASK_INTENT_SCORER=logreg의 C를 고른다. 평가 질문은 쓰지 않고 의도 예시 + QA 질문문만 5겹 교차 검증한다.

    python -m eval.tune_logreg
"""
from pathlib import Path

from sklearn.linear_model import LogisticRegression
from sklearn.model_selection import StratifiedKFold, cross_val_score

from app.engine import Engine
from app.main import EMBEDDING_MODEL, EMBEDDING_REVISION, load_embedder
from eval.run_eval import PACK


def main():
    engine = Engine(load_embedder(EMBEDDING_MODEL, EMBEDDING_REVISION), Path(PACK) / "07_물어보기", 0.6, 0.6)
    cv = StratifiedKFold(5, shuffle=True, random_state=0)
    for c in (0.1, 1, 3, 10, 30, 100, 300, 1000):
        clf = LogisticRegression(C=c, max_iter=2000, random_state=0)
        print(c, round(float(cross_val_score(clf, engine.ex_vecs, engine.ex_intents, cv=cv).mean()), 4))


if __name__ == "__main__":
    main()
