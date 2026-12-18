"""물어보기 엔진: 개인정보 검사 → 근거 검색 → 근거 판정 (D-69).

근거는 등록된 Q&A, 문서 구절, 화면 세 가지다. 허용된 근거를 임베딩으로 찾고(검색), 판정 모델이
(질문, 근거 원문)을 함께 읽어 답이 들어 있는지 잰다(판정). 답 문장을 생성하지 않는다. 근거 원문만 돌려준다.
의도 순위는 명세 F21(상위 3개 포함률)용으로 따로 내보내며 판정에 쓰지 않는다.
"""
import logging
import re
import threading
from pathlib import Path
from typing import Callable

import numpy as np

from .kb import fingerprint, morphs, read_csv, read_rules, split_page

Embed = Callable[[list[str]], np.ndarray]  # 정규화된 벡터 (n, dim)
PairScorer = Callable[[list[tuple[str, str]]], np.ndarray]  # (질문, 근거 원문) 쌍 → 0~1 점수

TOP_K = 5  # 판정 모델로 다시 읽는 검색 상위 근거 개수 (D-50의 PASSAGE_TOP과 같은 값)

# 숫자 10자리 이상(하이픈·공백 허용): 주민등록번호, 휴대전화, 계좌번호. 날짜(8자리)는 걸리지 않는다.
_DIGIT_RUN = re.compile(r"\d[\d\- ]{8,}\d")
# 날짜만 이어진 덩어리("2026-11-13 2026-11-20")는 10자리를 넘어도 개인정보가 아니다
_DATES = re.compile(r"\d{4}-\d{1,2}-\d{1,2}(?:\s+\d{4}-\d{1,2}-\d{1,2})*")
# 점으로 끊은 휴대전화: 010.1234.5678. 점을 숫자 덩어리 전체에 허용하면 IP 주소·금액까지 걸려 휴대전화 꼴만 본다
_DOT_PHONE = re.compile(r"(?<![\d.])01\d\.\d{3,4}\.\d{4}(?![\d.])")
_EMAIL = re.compile(r"[\w.+-]+@[\w-]+\.[\w.]+")
# 여권번호: M12345678, M123A4567 꼴
_PASSPORT = re.compile(r"(?<![A-Za-z0-9])[A-Z]\d{3}[A-Z0-9]\d{4}(?![A-Za-z0-9])")
# 주소: 도로명+번호, 번지, N동 N호, 시·도+구·군
_ADDRESS = (re.compile(r"[가-힣0-9]+(?:로|길)\s?\d+(?:-\d+)?(?:번길)?(?![가-힣0-9])"),
            re.compile(r"[가-힣0-9]+(?:동|리)\s?\d+(?:-\d+)?번지"),
            re.compile(r"\d+동\s?\d+호"),
            # 시·도 + 구·군. "[가-힣]+도"로 두면 "복지제도 연구", "용도 도구"가 걸려 실제 지명만 둔다.
            # 구가 있는 시는 광역시와 아래 13곳뿐이고(화성시는 2026-02 구 설치), 군은 도 아래에만 있다
            re.compile(r"(?:(?:서울|부산|대구|인천|광주|대전|울산)(?:특별시|광역시|시)"
                       r"|(?:수원|성남|안양|부천|안산|고양|용인|화성|청주|천안|전주|포항|창원)시"
                       r"|(?:경기|강원|충청[남북]|충[남북]|전라[남북]|전[남북]|경상[남북]|경[남북]|제주)(?:특별자치)?도)"
                       r"\s?[가-힣]+(?:구|군)(?=\s)"))
PII_MASK = "[개인정보]"
# 절 제목 줄: "5. 경조사", "3) 회의실"처럼 숫자로 시작하는 짧은 줄 (D-70)
# ponytail: 번호 붙은 짧은 목록 항목도 제목으로 잡힌다. 문서에 제목 표식(스타일)이 오면 그것으로
_SECTION = re.compile(r"^\d+[.)]\s*\S.{0,38}$")
log = logging.getLogger("nlp")


def mask_pii(text: str) -> str:
    """감지한 개인정보만 가린다. 이어진 주소 조각은 하나로 합친다."""
    for r in (_EMAIL, _PASSPORT, _DOT_PHONE, *_ADDRESS):
        text = r.sub(PII_MASK, text)
    text = _DIGIT_RUN.sub(lambda m: PII_MASK if len(re.sub(r"\D", "", m[0])) >= 10
                          and not _DATES.fullmatch(m[0].strip()) else m[0], text)
    return re.sub(rf"{re.escape(PII_MASK)}(?:\s*{re.escape(PII_MASK)})+", PII_MASK, text)


def has_pii(text: str) -> bool:
    return mask_pii(text) != text


class Engine:
    def __init__(self, embed: Embed, kb_dir: Path, threshold: float, clarify_threshold: float = float("inf"),
                 candidates: int = 3, model: str = "", rules_file: Path | None = None,
                 judge: PairScorer | None = None, judge_name: str = "", judge_weight: float = 1.0,
                 expansions_file: Path | None = None):
        self._kw = {k: v for k, v in locals().items() if k != "self"}  # with_kb가 같은 설정으로 다시 만든다
        self.embed = embed
        spec = read_rules(rules_file) if rules_file else {}  # 의도 정의 파일 (D-63)
        self.threshold = threshold  # 즉답 기준: 근거 점수 최고점이 이 값 이상이면 그 근거로 답한다
        self.clarify_threshold = clarify_threshold  # 되묻기 기준: 이 값 이상인 근거를 후보로 보여 준다
        self.candidates = candidates
        self.judge = judge  # 없으면 검색 코사인을 근거 점수로 쓴다
        # 근거 점수 = w × 판정 점수 + (1 − w) × 검색 코사인 (D-70). 판정 모델이 정답 근거를 0점 가까이 줄 때 코사인이 받친다
        self.judge_weight = judge_weight
        self._lock = threading.Lock()
        # 평가 질문은 읽지 않는다. 부팅 결과는 지식 파일과 설정만으로 정해진다 (D-29)
        self.fingerprint = fingerprint(
            [kb_dir / f for f in ("intents.csv", "intent_examples.csv", "qa.csv")] + ([rules_file] if rules_file else [])
            + ([expansions_file] if expansions_file else []),
            {"model": model, "threshold": threshold, "clarify_threshold": clarify_threshold,
             "candidates": candidates, "top_k": TOP_K, "judge": judge_name if judge else "",
             "judge_weight": judge_weight if judge else None})

        self.intents = {r["intent_key"]: r for r in read_csv(kb_dir / "intents.csv")}
        self.qa = {r["qa_key"]: r for r in read_csv(kb_dir / "qa.csv")}

        # ---- 의도 순위 (명세 F21). 예시·Q&A 질문문·정의 문장과의 코사인. 판정에 쓰지 않는다 ----
        examples = read_csv(kb_dir / "intent_examples.csv")
        self.ex_intents = [r["intent_key"] for r in examples]
        self.ex_vecs = embed([r["example"] for r in examples])
        # Q&A 질문문도 의도 예시로 넣는다 (D-09). 어떤 의도에도 연결되지 않은 QA(예: QA-10b)는 질문문이 가장 가까운 QA 의도에 붙인다
        qa_intent = {r["target"]: k for k, r in self.intents.items() if r["target_type"] == "QA"}
        qa_keys = list(self.qa)
        if qa_keys:
            qa_q_vecs = embed([self.qa[k]["question"] for k in qa_keys])
            self.qa_intent = {k: qa_intent.get(k) or next(i for i, _ in self.classify(v) if i in qa_intent.values())
                              for k, v in zip(qa_keys, qa_q_vecs)}
            self.ex_intents += [self.qa_intent[k] for k in qa_keys]
            self.ex_vecs = np.vstack([self.ex_vecs, qa_q_vecs])
        else:
            self.qa_intent = {}
        self.intent_qas: dict[str, list[str]] = {}
        for k in qa_keys:
            self.intent_qas.setdefault(self.qa_intent[k], []).append(k)
        # 의도 정의 (D-63). 지식에 없는 의도는 경고 후 넘겨 부팅은 멈추지 않는다
        defs = [d for d in spec.get("intents") or [] if d.get("intent") in self.intents]
        for d in spec.get("intents") or []:
            if d not in defs:
                log.warning("지식에 없는 의도라 정의를 넘김: %s", d.get("intent"))
        texts = [(d["intent"], t) for d in defs for t in [d.get("정의"), *(d.get("상황·조건") or [])] if t]
        if texts:
            self.ex_intents += [i for i, _ in texts]
            self.ex_vecs = np.vstack([self.ex_vecs, embed([t for _, t in texts])])
        # 핵심 명사: {띄어쓰기 뺀 명사: [(의도, 주제 여부)]}. 물음 명사는 기본 의도가 있는 것만 둔다
        self.nouns: dict[str, list[tuple[str, bool]]] = {}
        for d in defs:
            for n in d.get("주제 명사") or []:
                self.nouns.setdefault(str(n).replace(" ", ""), []).append((d["intent"], True))
        for n, i in (spec.get("물음 명사") or {}).items():
            if i in self.intents:
                self.nouns.setdefault(str(n).replace(" ", ""), []).append((i, False))
        self.rules = bool(self.nouns or texts)

        # ---- 근거 (D-69). Q&A는 질문문+답변, 화면은 이름. 둘 다 그 의도의 정의·상황·조건 문장을 붙인다 (D-71).
        # 일상 표현("차로 출근", "오늘 처리할 업무")이 등록 문구와 달라도 의도 정의 문장으로 이어진다. 문서 구절은 index()로 들어온다 ----
        anchor = {d["intent"]: " ".join(t for t in [d.get("정의"), *(d.get("상황·조건") or [])] if t) for d in defs}
        self.qa_keys = qa_keys
        self.qa_texts = [" ".join(t for t in (self.qa[k]["question"], self.qa[k]["answer"], anchor.get(self.qa_intent[k])) if t)
                         for k in qa_keys]
        self.qa_vecs = embed(self.qa_texts) if self.qa_keys else np.zeros((0, self.ex_vecs.shape[1]))
        self.screens = [k for k, r in self.intents.items() if r["target_type"] == "SCREEN"]
        # ponytail: 화면 근거는 이름과 의도 정의 문장뿐이다. 화면 설명이 지식에 생기면 그것으로 바꾼다
        self.screen_texts = [". ".join(t for t in (self.intents[k]["name"], anchor.get(k)) if t) for k in self.screens]
        self.screen_vecs = embed(self.screen_texts) if self.screens else np.zeros((0, self.ex_vecs.shape[1]))

        # 근거별 예상 질문 (doc2query, 실험 ④). 근거 id(QA:키, DOC:문서 제목:쪽, SCREEN:의도)마다 질문 벡터 묶음.
        # 검색 코사인은 근거 원문과 그 근거의 예상 질문 중 가장 가까운 값이다. 판정 모델은 지금처럼 근거 원문을 읽는다
        self.expansions: dict[str, np.ndarray] = {}
        if expansions_file:
            valid_screens = set(self.screens)
            groups: dict[str, list[str]] = {}
            for r in read_csv(expansions_file):
                ev = r["evidence"]
                if ev.startswith("QA:") and ev.removeprefix("QA:") not in self.qa:
                    continue
                if ev.startswith("SCREEN:") and ev.removeprefix("SCREEN:") not in valid_screens:
                    continue
                groups.setdefault(ev, []).append(r["question"])
            self.expansions = {k: embed(v) for k, v in groups.items()}

        self.docs: dict[str, dict] = {}  # doc_id -> {"title", "pages", "chunks", "vecs"}
        self._index = ([], np.zeros((0, self.ex_vecs.shape[1])))

    # ---------- 색인 ----------
    def index(self, doc_id: str, title: str, pages: list[str]) -> int:
        chunks, section = [], None
        for p, page in enumerate(pages, start=1):
            for text in split_page(page):
                # 구절 시작보다 앞(앞 쪽 포함)의 가장 가까운 절 제목. 구절이 제목 줄로 시작하면 그 제목 (D-70).
                # 앞에 제목이 없으면(문서 첫머리) 구절 안의 첫 제목: 1쪽은 "문서 제목·안내문" 줄 다음에 "1. ..."이 온다
                lines = text.split("\n")
                heads = [ln for ln in lines if _SECTION.match(ln)]
                start = lines[0] if _SECTION.match(lines[0]) else section or (heads[0] if heads else None)
                chunks.append({"doc_id": doc_id, "title": title, "page": p, "text": text, "section": start})
                section = heads[-1] if heads else section
        texts = [c["text"] for c in chunks]
        with self._lock:
            # 이 문서만 임베딩하고 다른 문서의 벡터는 재사용한다 (R-14)
            self.docs[doc_id] = {"title": title, "pages": pages, "chunks": chunks,
                                 "vecs": self.embed(texts) if texts else np.zeros((0, self.ex_vecs.shape[1]))}
            self._rebuild()
        return len(chunks)

    def delete(self, doc_id: str) -> bool:
        with self._lock:
            found = self.docs.pop(doc_id, None) is not None
            if found:
                self._rebuild()
        return found

    def with_kb(self, kb_dir: Path) -> "Engine":
        """같은 설정·모델로 지식만 바꾼 새 엔진. 색인한 문서는 다시 임베딩하지 않고 넘긴다."""
        # ponytail: 예시·Q&A는 전부 다시 임베딩한다(더미팩 191문장 2.1초). 수천 건이 되면 문장별 벡터 캐시
        new = Engine(**{**self._kw, "kb_dir": kb_dir})
        with self._lock:
            new.docs = dict(self.docs)
        new._rebuild()
        return new

    def _rebuild(self):
        docs = list(self.docs.values())
        chunks = [c for d in docs for c in d["chunks"]]
        vecs = np.vstack([d["vecs"] for d in docs]) if chunks else np.zeros((0, self.ex_vecs.shape[1]))
        self._index = (chunks, vecs)  # 한 번에 교체해 검색 중인 요청과 섞이지 않게 한다

    # ---------- 의도 순위 (명세 F21, 판정에 쓰지 않음) ----------
    def classify(self, qvec: np.ndarray) -> list[tuple[str, float]]:
        """의도별 최고 예시 유사도, 내림차순."""
        sims = self.ex_vecs @ qvec
        best: dict[str, float] = {}
        for intent, s in zip(self.ex_intents, sims):
            best[intent] = max(best.get(intent, -1.0), float(s))
        return sorted(best.items(), key=lambda x: -x[1])

    def noun_intent(self, query: str) -> str | None:
        """질문의 핵심 명사가 가리키는 의도 (D-63). 없으면 None.

        1. 형태소 단위로 맞춘다. 2. 수단의 "~로/으로"가 붙은 명사는 뺀다(택배로 개인정보 → 개인정보).
        3. 주제 명사가 있으면 맨 뒤(머리) 주제 명사, 같은 자리면 긴 것. 4. 없으면 기본 의도가 있는 물음 명사 중 맨 뒤.
        """
        toks = morphs(query)
        hits = []
        for s in range(len(toks)):
            for e in range(s + 1, min(s, len(toks)) + 6):  # 형태소 5개까지 묶어 원문 글자로 맞춘다
                if e > len(toks):
                    break
                if e < len(toks) and toks[e][:2] in (("로", "JKB"), ("으로", "JKB")):  # 수단 "~로"
                    continue
                for intent, topic in self.nouns.get(query[toks[s][2]:toks[e - 1][3]].replace(" ", ""), []):
                    hits.append((topic, e, e - s, intent))
        return max(hits)[3] if hits else None

    def rank(self, query: str, qvec: np.ndarray) -> list[tuple[str, float]]:
        """의도 순위. 핵심 명사가 가리키는 의도를 맨 앞에 두고 점수는 코사인 그대로다 (D-63)."""
        ranked = self.classify(qvec)
        intent = self.noun_intent(query) if self.nouns else None
        i = next((k for k, (name, _) in enumerate(ranked) if name == intent), 0)
        return [ranked[i], *ranked[:i], *ranked[i + 1:]] if i else ranked

    def _permitted(self, intent: str, allowed: set[str], allowed_qa: set[str]) -> bool:
        """그 의도의 근거가 허용 범위에 있나. 허용 목록이 비면 QA·DOC 의도는 전부 빠진다."""
        row = self.intents[intent]
        if self.intent_qas.get(intent):
            return not allowed_qa.isdisjoint(self.intent_qas[intent])
        if row["target_type"] == "DOC":
            return any(self.docs.get(d, {}).get("title") == row["target"] for d in allowed)
        return row["target_type"] == "SCREEN"

    # ---------- 근거 검색·판정 ----------
    def retrieve(self, qvec: np.ndarray, allowed: set[str], allowed_qa: set[str],
                 k: int = TOP_K) -> list[tuple[dict, str, float]]:
        """허용된 근거를 코사인 순으로 k개. (근거, 판정에 넘길 원문, 코사인). 권한 필터는 순위 계산 전에 적용한다.
        코사인은 반올림하지 않는다. 판정·정렬은 원점수로 하고 응답에 넣을 때만 반올림한다."""
        chunks, vecs = self._index
        pool = [("DOC", i) for i, c in enumerate(chunks) if c["doc_id"] in allowed]
        pool += [("QA", i) for i, q in enumerate(self.qa_keys) if q in allowed_qa]
        pool += [("SCREEN", i) for i in range(len(self.screens))]  # 화면은 권한과 무관하다
        if not pool:
            return []
        cos = {"DOC": vecs @ qvec, "QA": self.qa_vecs @ qvec, "SCREEN": self.screen_vecs @ qvec}
        if self.expansions:
            ids = {"DOC": lambda i: f"DOC:{chunks[i]['title']}:{chunks[i]['page']}",
                   "QA": lambda i: f"QA:{self.qa_keys[i]}", "SCREEN": lambda i: f"SCREEN:{self.screens[i]}"}
            # 문서 예상 질문은 쪽 단위라, 한 쪽이 여러 구절이면 원문 코사인이 가장 높은 구절 하나만 올린다.
            # ponytail: 질문과 가장 가까운 구절을 고르는 근사. 예상 질문이 구절 단위로 오면 구절 id로 바꾼다
            best: dict[str, tuple[str, int]] = {}
            for kind, i in pool:
                key = ids[kind](i)
                if key in self.expansions and (key not in best or cos[kind][i] > cos[best[key][0]][best[key][1]]):
                    best[key] = (kind, i)
            for key, (kind, i) in best.items():
                cos[kind][i] = max(cos[kind][i], float((self.expansions[key] @ qvec).max()))
        top = sorted(pool, key=lambda x: -cos[x[0]][x[1]])[:k]
        return [(*self._evidence(kind, i, allowed, chunks), float(cos[kind][i])) for kind, i in top]

    def search(self, query: str, allowed_doc_ids: list[str], limit: int, offset: int) -> tuple[list[dict], bool, set[str]]:
        """문서 구절 검색 (/v1/search). 허용 문서의 구절을 질문과의 임베딩 코사인 내림차순으로 offset부터 limit개.
        권한 필터는 순위 계산 전에 적용하고, 허용 목록이 비면 결과도 없다. 판정 모델·예상 질문·기준값은 쓰지 않는다.
        돌려주는 값: (구절, 뒤에 더 있는지, 색인에 있는 허용 문서 id). 정렬은 원점수로 하고 응답에 넣을 때만 반올림한다."""
        chunks, vecs = self._index  # 한 사본으로 끝까지 본다. 그사이 색인이 바뀌어도 다른 문서 구절이 섞이지 않는다
        allowed = set(allowed_doc_ids)
        hits = [i for i, c in enumerate(chunks) if c["doc_id"] in allowed]
        indexed = {chunks[i]["doc_id"] for i in hits}
        if not hits:
            return [], False, indexed
        cos = vecs[hits] @ self.embed([query])[0]
        order = np.argsort(-cos, kind="stable")  # 같은 점수면 색인 순서(문서·쪽 순)
        page = [{"doc_id": chunks[hits[j]]["doc_id"], "doc_title": chunks[hits[j]]["title"],
                 "page": chunks[hits[j]]["page"], "quote": chunks[hits[j]]["text"], "score": round(float(cos[j]), 4)}
                for j in order[offset:offset + limit]]
        return page, offset + limit < len(hits), indexed

    def judged(self, query: str, qvec: np.ndarray, allowed: set[str], allowed_qa: set[str]) -> list[dict]:
        """검색한 근거를 판정 점수 높은 순으로. 점수(score)는 답이 들어 있는 정도, 판정 모델이 없으면 코사인."""
        found = self.retrieve(qvec, allowed, allowed_qa)
        if not found:
            return []
        cos = [c for *_, c in found]
        if self.judge:
            w = self.judge_weight
            scores = [w * float(j) + (1 - w) * c for j, c in zip(self.judge([(query, text) for _, text, _ in found]), cos)]
        else:
            scores = cos
        return sorted(({**e, "score": float(s)} for (e, _, _), s in zip(found, scores)),
                      key=lambda e: -e["score"])

    def _evidence(self, kind: str, i: int, allowed: set[str], chunks: list[dict]) -> tuple[dict, str]:
        """근거 하나의 응답 형식과 판정 원문. 출처 종류(type), 문서 이름·쪽(doc_title·page), 인용(quote),
        문서를 열 값(doc_id)을 모든 근거가 같은 이름으로 갖는다. 없는 값은 None."""
        e = dict.fromkeys(("type", "label", "text", "doc_title", "page", "quote", "doc_id", "path", "qa_key", "intent"))
        if kind == "DOC":
            c = chunks[i]  # retrieve가 권한을 거른 같은 색인 사본. 그사이 색인이 바뀌어도 다른 문서 구절이 나가지 않는다
            # 표시 이름: Q&A는 등록 질문문, 화면은 의도 이름, 문서 구절은 "문서 제목 > 절 제목" (D-70)
            label = f"{c['title']} > {c['section']}" if c.get("section") else c["title"]
            e.update(type="DOC", label=label, doc_title=c["title"], page=c["page"], quote=c["text"], doc_id=c["doc_id"])
            return e, c["text"]
        if kind == "QA":
            k = self.qa_keys[i]
            qa = self.qa[k]
            page = int(qa["source_page"]) if qa["source_page"] else None
            doc_id, quote = self.qa_source(k, page, allowed)
            e.update(type="QA", label=qa["question"], text=qa["answer"], doc_title=qa["source_doc"] or None, page=page,
                     quote=quote, doc_id=doc_id, qa_key=k, intent=self.qa_intent[k])
            return e, self.qa_texts[i]
        k = self.screens[i]
        e.update(type="SCREEN", label=self.intents[k]["name"], path=self.intents[k]["target"], intent=k)
        return e, self.screen_texts[i]

    def qa_source(self, qa_key: str, page: int | None, allowed: set[str]) -> tuple[str | None, str | None]:
        """Q&A 출처 문서를 열 doc_id와 인용 구절. 출처 문서·쪽의 구절 중 질문문+답변과 가장 가까운 것을 원문 그대로 준다.
        출처 문서가 권한 밖이거나 색인되지 않았으면 (None, None) (D-66)."""
        # ponytail: 출처를 문서 제목으로 찾는다. 제목이 같은 문서가 여럿이면 가장 가까운 구절의 문서. 지식에 doc_id가 오면 그것으로
        chunks, vecs = self._index
        hits = [i for i, c in enumerate(chunks) if c["title"] == self.qa[qa_key]["source_doc"]
                and c["doc_id"] in allowed and (page is None or c["page"] == page)]
        if not hits:
            return None, None
        v = self.qa_vecs[self.qa_keys.index(qa_key)]
        best = max(hits, key=lambda i: float(vecs[i] @ v))
        return chunks[best]["doc_id"], chunks[best]["text"]

    # ---------- 질문 처리 ----------
    def ask(self, query: str, allowed_doc_ids: list[str], allowed_qa_keys: list[str],
            previous: tuple[str, float] | None = None, intent_count: int | None = None) -> dict:
        """근거 우선 판정 (D-69). 허용 목록은 Spring이 계산한다. 비어 있으면 그 종류의 근거로 답하지 않는다(fail-closed).

        1. 허용된 근거(Q&A·문서 구절·화면)를 임베딩 코사인으로 TOP_K개 찾는다.
        2. 판정 모델이 (질문, 근거 원문)을 함께 읽은 점수와 검색 코사인을 judge_weight로 섞어 근거 점수를 매긴다 (D-70).
        3. 근거 점수 최고점 ≥ threshold면 그 근거로 즉답, 아니면 clarify_threshold 이상인 근거를 후보로 되묻고, 없으면 답 없음.
        후보는 근거 그 자체라 사용자가 고르면 Spring이 그 근거를 보여 준다. 답을 다시 찾지 않는다.
        점수는 원점수로 판정하고 응답에 넣을 때만 넷째 자리로 반올림한다.
        4. 즉답이 아니고 직전 질문(previous = (원문, 그 질문만의 최고점))이 있으면 "직전 + 지금"으로 다시 찾는다.
           그 최고점이 지금 질문만의 최고점과 직전 질문만의 최고점보다 모두 높고 clarify_threshold 이상이면 그 후보로 되묻는다.
           이어 붙인 결과로는 즉답하지 않는다 (D-72).
        """
        # Spring은 상태와 관계없이 원문 대신 masked_query를 질문 기록에 저장한다 (D-34, D-45). 이어 붙인 문장은 넣지 않는다
        masked = mask_pii(query)
        result = {"status": "no_answer", "intent": None, "confidence": None, "answer": None,
                  "candidates": [], "intents": [], "masked_query": masked, "context_used": False}
        if masked != query:
            return {**result, "status": "pii_warning"}

        qvec = self.embed([query])[0]
        allowed, allowed_qa = set(allowed_doc_ids), set(allowed_qa_keys)
        # 권한 밖 의도는 이름도 보여 주지 않는다. intent_count는 평가가 운영 후보 개수와 관계없이 상위 N개를 볼 때 쓴다
        n = self.candidates if intent_count is None else intent_count
        result["intents"] = [{"intent": i, "name": self.intents[i]["name"], "confidence": round(s, 4)}
                             for i, s in self.rank(query, qvec)[:n] if self._permitted(i, allowed, allowed_qa)]
        found = self.judged(query, qvec, allowed, allowed_qa)
        # 판정은 원점수로 하고 응답에 넣을 때만 반올림한다. 0.639968이 0.64로 올라 즉답되지 않게
        def out(e):
            return {**e, "score": round(e["score"], 4)}
        top = found[0]["score"] if found else 0.0
        result["_top"] = top  # 반올림 전 최고점. main이 꺼내 다음 턴 비교에 쓰고 응답에서는 뺀다
        if found:
            result["confidence"] = round(top, 4)
            if top >= self.threshold:
                return {**result, "status": "answered", "intent": found[0]["intent"], "answer": out(found[0])}
        if previous:
            prev_text, prev_top = previous
            joined = f"{prev_text} {query}"
            alt = self.judged(joined, self.embed([joined])[0], allowed, allowed_qa)
            # 직전 질문만의 점수보다도 높아야 한다. 지금 질문이 보탠 것 없이 직전 질문 덕에 오른 점수는 쓰지 않는다
            if alt and alt[0]["score"] > max(top, prev_top) and alt[0]["score"] >= self.clarify_threshold:
                cands = [out(e) for e in alt if e["score"] >= self.clarify_threshold][: self.candidates]
                # confidence는 지금 질문만의 최고점으로 둔다. 다음 턴이 이 값을 직전 질문 점수로 쓴다
                return {**result, "status": "clarify", "candidates": cands, "context_used": True}
        cands = [out(e) for e in found if e["score"] >= self.clarify_threshold][: self.candidates]
        return {**result, "status": "clarify", "candidates": cands} if cands else result
