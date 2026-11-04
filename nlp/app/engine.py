"""물어보기 엔진: 개인정보 검사 → 의도 분류 → 대상(QA·문서·화면) 반환 → 문서 구절 검색 → 판정.

답변 문장을 생성하지 않는다. 등록 답변, 문서 원문 발췌, 화면 경로만 돌려준다.
"""
import re
import threading
from pathlib import Path
from typing import Callable

import numpy as np
from rank_bm25 import BM25Okapi

from .kb import _kiwi, fingerprint, read_csv, read_rules, split_page

Embed = Callable[[list[str]], np.ndarray]  # 정규화된 벡터 (n, dim)
PairScorer = Callable[[list[tuple[str, str]]], np.ndarray]  # (질문, 답 원문) 쌍 → 0~1 점수

RRF_K = 60
CANDIDATE_POOL = 20
RERANK_TOP = 3
PASSAGE_TOP = 5  # 구절 판정 때 재순위 모델로 다시 읽는 검색 상위 개수 (D-50)
LOGREG_C = 3  # eval/tune_logreg.py: 의도 예시 5겹 교차 검증 최고값

# 숫자 10자리 이상(하이픈 허용): 주민등록번호, 휴대전화, 계좌번호. 날짜(8자리)는 걸리지 않는다.
_DIGIT_RUN = re.compile(r"\d[\d\- ]{8,}\d")
_EMAIL = re.compile(r"[\w.+-]+@[\w-]+\.[\w.]+")
# 여권번호: M12345678, M123A4567 꼴
_PASSPORT = re.compile(r"(?<![A-Za-z0-9])[A-Z]\d{3}[A-Z0-9]\d{4}(?![A-Za-z0-9])")
# 주소: 도로명+번호, 번지, N동 N호, 시·도+구·군
_ADDRESS = (re.compile(r"[가-힣0-9]+(?:로|길)\s?\d+(?:-\d+)?(?:번길)?(?![가-힣0-9])"),
            re.compile(r"[가-힣0-9]+(?:동|리)\s?\d+(?:-\d+)?번지"),
            re.compile(r"\d+동\s?\d+호"),
            re.compile(r"(?:특별시|광역시|[가-힣]+시|[가-힣]+도)\s?[가-힣]+(?:구|군)(?=\s)"))
PII_MASK = "[개인정보]"


def mask_pii(text: str) -> str:
    """감지한 개인정보만 가린다. 이어진 주소 조각은 하나로 합친다."""
    for r in (_EMAIL, _PASSPORT, *_ADDRESS):
        text = r.sub(PII_MASK, text)
    text = _DIGIT_RUN.sub(lambda m: PII_MASK if len(re.sub(r"\D", "", m[0])) >= 10 else m[0], text)
    return re.sub(rf"{re.escape(PII_MASK)}(?:\s*{re.escape(PII_MASK)})+", PII_MASK, text)


def has_pii(text: str) -> bool:
    return mask_pii(text) != text


SEARCH_MODES = ("vector", "bm25", "hybrid")


def rule_matches(rule: dict, query: str) -> bool:
    """all: 낱말이 모두 있다. any: 하나 이상 있다. any에 목록의 목록을 주면 각 묶음에서 하나 이상 있어야 한다."""
    groups = rule.get("any") or []
    if groups and not isinstance(groups[0], list):
        groups = [groups]
    return all(w in query for w in rule.get("all", [])) and all(any(w in query for w in g) for g in groups)


class Engine:
    def __init__(self, embed: Embed, kb_dir: Path, threshold: float,
                 doc_threshold: float, candidates: int = 3, margin: float = 0.0,
                 clarify_threshold: float = float("inf"), model: str = "", bm25_weight: float = 0.0,
                 rules_file: Path | None = None, scorer: str = "cosine",
                 answer_scorer: PairScorer | None = None, answerable_threshold: float = 0.0, reranker: str = "",
                 search_mode: str = "vector", doc_rerank_threshold: float = 0.0):
        if scorer not in ("cosine", "logreg"):
            raise ValueError(f"알 수 없는 scorer: {scorer}")
        if search_mode not in SEARCH_MODES:
            raise ValueError(f"알 수 없는 search_mode: {search_mode}")
        self.scorer = scorer
        self.search_mode = search_mode
        self.embed = embed
        self.bm25_weight = bm25_weight
        rules = read_rules(rules_file) if rules_file else []
        self.rules = [r for r in rules if "intent" in r]  # 의도 순서 규칙
        self.doc_rules = [r for r in rules if "doc" in r]  # 구절 규칙 (D-55)
        self.threshold = threshold
        self.doc_threshold = doc_threshold
        self.candidates = candidates
        self.margin = margin
        self.clarify_threshold = clarify_threshold
        self.answer_scorer = answer_scorer
        self.answerable_threshold = answerable_threshold
        self.doc_rerank_threshold = doc_rerank_threshold
        self.kiwi = _kiwi()
        self._lock = threading.Lock()
        # 평가 질문은 읽지 않는다. 부팅 결과는 지식 파일과 설정만으로 정해진다 (D-29)
        self.fingerprint = fingerprint(
            [kb_dir / f for f in ("intents.csv", "intent_examples.csv", "qa.csv")] + ([rules_file] if rules_file else []),
            {"model": model, "threshold": threshold, "clarify_threshold": clarify_threshold,
             "doc_threshold": doc_threshold, "candidates": candidates, "margin": margin,
             "bm25_weight": bm25_weight, "scorer": scorer, "search_mode": search_mode,
             "reranker": reranker if answer_scorer else "", "answerable_threshold": answerable_threshold,
             "doc_rerank_threshold": doc_rerank_threshold if answer_scorer else None})

        self.intents = {r["intent_key"]: r for r in read_csv(kb_dir / "intents.csv")}
        for rule in self.rules:
            if rule["intent"] not in self.intents:
                raise ValueError(f"규칙 파일에 없는 의도: {rule['intent']}")
        self.qa = {r["qa_key"]: r for r in read_csv(kb_dir / "qa.csv")}
        examples = read_csv(kb_dir / "intent_examples.csv")
        self.ex_intents = [r["intent_key"] for r in examples]
        self.ex_vecs = embed([r["example"] for r in examples])

        # Q&A 질문문도 의도 예시로 넣는다 (plan D-09). 어떤 의도에도 연결되지 않은 QA(예: QA-10b)는
        # 질문문이 가장 가까운 QA 의도에 붙인다. 한 의도에 QA가 여럿이면 질문문+답변과 가장 가까운 것을 답한다.
        qa_intent = {r["target"]: k for k, r in self.intents.items() if r["target_type"] == "QA"}
        qa_keys = list(self.qa)
        qa_vecs = embed([self.qa[k]["question"] for k in qa_keys])
        qa_intents = [qa_intent.get(k) or next(i for i, _ in self.classify(v) if i in qa_intent.values())
                      for k, v in zip(qa_keys, qa_vecs)]
        self.ex_intents += qa_intents
        self.ex_vecs = np.vstack([self.ex_vecs, qa_vecs])
        self.ex_bm25 = BM25Okapi([self.tokens(t) or [""] for t in
                                  [r["example"] for r in examples] + [self.qa[k]["question"] for k in qa_keys]])
        self.intent_qas: dict[str, list[str]] = {}
        for k, i in zip(qa_keys, qa_intents):
            self.intent_qas.setdefault(i, []).append(k)
        # 질문문만 비교하면 "식대 한도"처럼 답변에만 있는 내용을 못 잡는다
        self.qa_vecs = dict(zip(qa_keys, embed(
            [f"{self.qa[k]['question']} {self.qa[k]['answer']}" for k in qa_keys])))

        self.clf = None
        if scorer == "logreg":
            from sklearn.linear_model import LogisticRegression
            self.clf = LogisticRegression(C=LOGREG_C, max_iter=2000, random_state=0).fit(self.ex_vecs, self.ex_intents)

        self.docs: dict[str, dict] = {}  # doc_id -> {"title", "pages", "chunks", "vecs", "tokens"}
        self._index = ([], np.zeros((0, self.ex_vecs.shape[1])), None)

    # ---------- 색인 ----------
    def tokens(self, text: str) -> list[str]:
        # 명사·동사·형용사 어근·외국어·숫자만 남긴다
        return [t.form for t in self.kiwi.tokenize(text)
                if t.tag.startswith(("NN", "VV", "VA", "XR", "SL", "SN"))]

    def index(self, doc_id: str, title: str, pages: list[str]) -> int:
        chunks = [{"doc_id": doc_id, "title": title, "page": p, "text": text}
                  for p, page in enumerate(pages, start=1) for text in split_page(page)]
        texts = [c["text"] for c in chunks]
        with self._lock:
            # 이 문서만 임베딩하고 다른 문서의 벡터·토큰은 재사용한다 (R-14)
            self.docs[doc_id] = {"title": title, "pages": pages, "chunks": chunks,
                                 "vecs": self.embed(texts) if texts else np.zeros((0, self.ex_vecs.shape[1])),
                                 "tokens": [self.tokens(t) or [""] for t in texts]}
            self._rebuild()
        return len(chunks)

    def delete(self, doc_id: str) -> bool:
        with self._lock:
            found = self.docs.pop(doc_id, None) is not None
            if found:
                self._rebuild()
        return found

    def _rebuild(self):
        # ponytail: BM25는 전체를 다시 만든다(토큰은 재사용). 문서가 수천 개로 늘면 D-36 DB 저장 때 함께 바꾼다
        docs = list(self.docs.values())
        chunks = [c for d in docs for c in d["chunks"]]
        vecs = np.vstack([d["vecs"] for d in docs]) if chunks else np.zeros((0, self.ex_vecs.shape[1]))
        bm25 = BM25Okapi([t for d in docs for t in d["tokens"]]) if chunks else None
        self._index = (chunks, vecs, bm25)  # 한 번에 교체해 검색 중인 요청과 섞이지 않게 한다

    # ---------- 검색 ----------
    def classify(self, qvec: np.ndarray) -> list[tuple[str, float]]:
        """의도별 최고 예시 유사도, 내림차순."""
        sims = self.ex_vecs @ qvec
        best: dict[str, float] = {}
        for intent, s in zip(self.ex_intents, sims):
            best[intent] = max(best.get(intent, -1.0), float(s))
        return sorted(best.items(), key=lambda x: -x[1])

    def rank(self, query: str, qvec: np.ndarray) -> list[tuple[str, float]]:
        """코사인 상위 RERANK_TOP개 의도의 순서만 바꾼다. 점수는 코사인 그대로 돌려준다 (D-30).

        순서는 "어느 의도인가"에만 쓴다. "다룰 수 있나"는 ask에서 코사인 최고점으로 따로 본다 (D-39).
        """
        ranked = self.classify(qvec)
        if not (self.bm25_weight or self.rules or self.clf):
            return ranked
        top = ranked[:RERANK_TOP]
        order = dict(top)
        if self.clf:
            proba = dict(zip(self.clf.classes_, self.clf.predict_proba(qvec.reshape(1, -1))[0]))
            order = {i: float(proba[i]) for i in order}
        if self.bm25_weight:
            bm = self.ex_bm25.get_scores(self.tokens(query))
            best = {i: max((b for e, b in zip(self.ex_intents, bm) if e == i), default=0.0) for i in order}
            low, high = min(best.values()), max(best.values())
            for i in order:  # 상위 3개 안에서 0~1로 맞춘다
                order[i] += self.bm25_weight * ((best[i] - low) / (high - low) if high > low else 0.0)
        for rule in self.rules:
            if rule["intent"] in order and rule_matches(rule, query):
                order[rule["intent"]] += rule["bonus"]
        return sorted(top, key=lambda x: -order[x[0]]) + ranked[RERANK_TOP:]

    def search(self, query: str, qvec: np.ndarray, allowed: set[str], k: int,
               mode: str | None = None) -> list[dict]:
        """허용 문서 안에서 구절을 찾는다. score는 방식과 관계없이 벡터 유사도.

        mode(기본 self.search_mode): "vector"는 코사인 순위, "bm25"는 BM25 순위, "hybrid"는 각 상위 20개를
        RRF로 합친다. 기본값은 구절 정답 비교(R-30)로 hybrid에서 vector로 바꿨다 (D-48).
        """
        chunks, vecs, bm25 = self._index
        ok = [i for i, c in enumerate(chunks) if c["doc_id"] in allowed]
        if not ok:
            return []
        cos = vecs @ qvec
        by_vec = sorted(ok, key=lambda i: -cos[i])[:CANDIDATE_POOL]
        bm = bm25.get_scores(self.tokens(query))
        by_bm25 = [i for i in sorted(ok, key=lambda i: -bm[i])[:CANDIDATE_POOL] if bm[i] > 0]

        rrf: dict[int, float] = {}
        for ranking in {"hybrid": (by_vec, by_bm25), "vector": (by_vec,), "bm25": (by_bm25,)}[mode or self.search_mode]:
            for rank, i in enumerate(ranking, start=1):
                rrf[i] = rrf.get(i, 0.0) + 1.0 / (RRF_K + rank)
        top = sorted(rrf, key=lambda i: -rrf[i])[:k]
        return [{"doc_id": chunks[i]["doc_id"], "title": chunks[i]["title"],
                 "page": chunks[i]["page"], "snippet": chunks[i]["text"],
                 "score": round(float(cos[i]), 4)} for i in top]

    # ---------- 질문 처리 ----------
    def ask(self, query: str, allowed_doc_ids: list[str], allowed_qa_keys: list[str],
            selected_intent: str | None = None) -> dict:
        """허용 목록은 Spring이 계산한다. 비어 있으면 해당 QA·문서는 답하지 않는다(fail-closed).

        세 가지를 따로 본다 (D-39, D-42).
        - 다룰 수 있나: 순서 조정 전 코사인 최고점을 threshold·clarify_threshold와 비교한다.
        - 어느 의도인가: 조정한 순서의 1위. 규칙 등이 코사인 1위를 뒤집었거나 코사인 1, 2위 차이가
          margin보다 작으면 확실하지 않다고 본다.
        - 답할 수 있나: 즉답할 답 원문과 질문을 재순위 모델로 함께 읽은 점수가 answerable_threshold 미만이면
          주제는 맞아도 이 답이 질문에 답하지 않는다고 본다. 사용자가 고른 의도에는 적용하지 않는다.
        세 가지를 모두 통과하면 즉답, 다룰 수 있는데 의도가 불확실하거나 답할 수 없거나 clarify_threshold 이상
        threshold 미만이면 되묻기, 그 아래면 문서 구절 검색으로 넘어간다.
        되묻기는 clarify로 후보를 돌려주고, 사용자가 후보를 고르면 같은 질문에 intent를 넣어 다시 호출한다.
        대화 상태는 저장하지 않는다.
        """
        # Spring은 상태와 관계없이 원문 대신 masked_query를 질문 기록에 저장한다 (D-34, D-45)
        masked = mask_pii(query)
        if masked != query:
            return {"status": "pii_warning", "intent": None, "confidence": None,
                    "answer": None, "candidates": [], "masked_query": masked}

        qvec = self.embed([query])[0]
        ranked = self.rank(query, qvec)
        allowed, allowed_qa = set(allowed_doc_ids), set(allowed_qa_keys)
        # 권한 밖 의도는 이름도 보여 주지 않는다. 고르더라도 답이 나가지 않는 후보다
        cands = [{"intent": i, "name": self.intents[i]["name"], "confidence": round(s, 4)}
                 for i, s in ranked[: self.candidates] if self._permitted(i, allowed, allowed_qa)]
        cosine = sorted((s for _, s in ranked), reverse=True)
        scope = cosine[0]  # 다룰 수 있나. 순서 조정과 무관하다
        sure = ranked[0][1] == scope and scope - cosine[1] >= self.margin  # 어느 의도인가
        result = {"status": "no_answer", "intent": None, "confidence": round(scope, 4),
                  "answer": None, "candidates": cands, "masked_query": masked}

        target = None
        if selected_intent in self.intents:
            target = selected_intent
        elif scope >= self.threshold and sure:
            target = ranked[0][0]
        elif scope >= self.threshold or scope >= self.clarify_threshold:  # 다룰 수 있는데 의도가 불확실, 또는 되묻기 구간
            # 후보가 하나만 남으면 그 후보 자기 점수로 판정한다. 0개면 아래 문서 검색으로 넘어간다 (D-31)
            only = cands[0]["confidence"] if len(cands) == 1 else None
            if only is not None and only >= self.threshold:
                target = cands[0]["intent"]
            elif len(cands) > 1 or (only is not None and only >= self.clarify_threshold):
                return {**result, "status": "clarify"}

        if target:
            answer = self.answer_for(target, query, qvec, allowed, allowed_qa)
            if answer and answer["type"] == "QA" and self.answer_score(query, target, answer) < self.answerable_threshold:
                # 등록된 Q&A 답이 질문에 답하지 않으면 그 Q&A의 출처 문서에서 구절을 찾는다 (D-50).
                # 구절도 미달이면 즉답하지 않고 되묻는다. 사용자가 고른 의도는 Q&A 답을 그대로 준다 (D-42)
                ids = {d for d, v in self.docs.items() if v["title"] == answer["source_doc"]} & allowed
                doc = self.passage_answer(query, qvec, ids)
                if doc:
                    return {**result, "status": "answered", "intent": target, "answer": doc}
                if selected_intent not in self.intents:
                    return {**result, "status": "clarify"}
            elif answer and selected_intent not in self.intents and self.answer_score(query, target, answer) < self.answerable_threshold:
                # 주제와 의도는 맞지만 답이 질문에 답하지 않는다. 단정하지 않고 후보와 "해당 없음"으로 넘긴다
                return {**result, "status": "clarify"}
            if answer:
                return {**result, "status": "answered", "intent": target, "answer": answer}
            # 대상 QA·문서가 권한 밖이거나 없으면 아래 문서 검색으로 넘어간다

        doc = self.passage_answer(query, qvec, allowed)
        if doc:
            return {**result, "status": "answered", "answer": doc}
        return result

    def passage_answer(self, query: str, qvec: np.ndarray, ids: set[str]) -> dict | None:
        """허용 문서 ids에서 구절 답을 찾는다. 1위 구절 코사인이 doc_threshold 이상이어야 하고(D-08),
        재순위 모델이 있으면 상위 PASSAGE_TOP개를 (질문, 구절)로 다시 읽어 가장 높은 구절이
        doc_rerank_threshold 이상이어야 한다 (D-50). 통과하면 재순위 순서로 돌려준다."""
        passages = self.search(query, qvec, ids, max(PASSAGE_TOP, self.candidates))
        if not passages or passages[0]["score"] < self.doc_threshold:
            return self.rule_passage(query, qvec, ids)
        if self.answer_scorer:
            rr = self.answer_scorer([(query, p["snippet"]) for p in passages])
            passages = [{**p, "rerank": round(float(s), 4)}
                        for p, s in sorted(zip(passages, rr), key=lambda x: -x[1])]
            if passages[0]["rerank"] < self.doc_rerank_threshold:
                return self.rule_passage(query, qvec, ids)
        return {"type": "DOC", "passages": passages[: self.candidates]}

    def rule_passage(self, query: str, qvec: np.ndarray, ids: set[str]) -> dict | None:
        """점수 판정에 떨어진 질문을 구절 규칙으로 한 번 더 본다 (D-55). 규칙의 낱말이 질문에 있고 그 문서가
        허용 목록 ids 안에 있으면 그 쪽의 구절을 원문 그대로 준다. 첫 번째로 맞는 규칙만 쓴다."""
        for rule in self.doc_rules:
            if not rule_matches(rule, query):
                continue
            for d in ids:
                doc = self.docs.get(d)
                if doc and doc["title"] == rule["doc"]:
                    idx = [i for i, c in enumerate(doc["chunks"]) if c["page"] == rule["page"]]
                    if idx:
                        cos = doc["vecs"][idx] @ qvec
                        return {"type": "DOC", "rule": True, "passages": [
                            {"doc_id": d, "title": doc["title"], "page": rule["page"],
                             "snippet": doc["chunks"][i]["text"], "score": round(float(s), 4)}
                            for s, i in sorted(zip(cos, idx), key=lambda x: -x[0])][: self.candidates]}
        return None

    def answer_for(self, intent: str, query: str, qvec: np.ndarray, allowed: set[str],
                   allowed_qa: set[str]) -> dict | None:
        qa_keys = self.intent_qas.get(intent)
        qa_key = max(qa_keys, key=lambda k: self.qa_vecs[k] @ qvec) if qa_keys else None
        return self._target(intent, query, qvec, allowed, allowed_qa, qa_key)

    def answer_score(self, query: str, intent: str, answer: dict) -> float:
        """답 원문이 질문에 답하는가. 재순위 모델이 없으면 1.0 (판정 끔)."""
        if not self.answer_scorer:
            return 1.0
        if answer["type"] == "QA":
            qa = self.qa[answer["qa_key"]]
            text = f"{qa['question']} {qa['answer']}"
        elif answer["type"] == "DOC":
            text = answer["passages"][0]["snippet"]
        else:  # ponytail: 화면은 답 원문이 없어 의도 이름으로 잰다. 화면 설명이 생기면 그것으로 바꾼다
            text = self.intents[intent]["name"]
        return float(self.answer_scorer([(query, text)])[0])

    def _permitted(self, intent: str, allowed: set[str], allowed_qa: set[str]) -> bool:
        """_target이 답을 낼 수 있는 의도인가. 허용 목록이 비면 QA·DOC 의도는 전부 빠진다."""
        row = self.intents[intent]
        if self.intent_qas.get(intent):
            return not allowed_qa.isdisjoint(self.intent_qas[intent])
        if row["target_type"] == "DOC":
            return any(self.docs.get(d, {}).get("title") == row["target"] for d in allowed)
        return row["target_type"] == "SCREEN"

    def _target(self, intent: str, query: str, qvec: np.ndarray, allowed: set[str],
                allowed_qa: set[str], qa_key: str | None = None) -> dict | None:
        row = self.intents[intent]
        kind, target = ("QA", qa_key) if qa_key else (row["target_type"], row["target"])
        if kind == "QA":
            if target not in allowed_qa:
                return None
            qa = self.qa[target]
            return {"type": "QA", "qa_key": target, "text": qa["answer"],
                    "source_doc": qa["source_doc"] or None,
                    "source_page": int(qa["source_page"]) if qa["source_page"] else None}
        if kind == "SCREEN":
            return {"type": "SCREEN", "path": target}
        if kind == "DOC":
            ids = {d for d, v in self.docs.items() if v["title"] == target} & allowed
            # 전체 문서 검색과 같은 기준을 둔다. 미달이면 None으로 넘겨 전체 검색 후 no_answer (R-13, D-08, D-50)
            return self.passage_answer(query, qvec, ids)
        return None
