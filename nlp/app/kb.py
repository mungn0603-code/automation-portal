"""물어보기 지식 파일(CSV)과 문서(PDF) 읽기."""
import csv
import hashlib
import json
import re
from functools import cache
from pathlib import Path

import yaml
from kiwipiepy import Kiwi
from pypdf import PdfReader


def read_csv(path: Path) -> list[dict]:
    # 더미팩 CSV는 UTF-8 BOM 포함
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def write_csv(path: Path, fields: list[str], rows: list[dict]) -> None:
    with open(path, "w", encoding="utf-8-sig", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        w.writerows(rows)


def read_rules(path: Path) -> dict:
    """의도 정의 파일 (D-63): 물음 명사 {명사: 기본 의도 또는 None}, intents [{intent, 정의, 주제 명사, 상황·조건, ...}]."""
    return yaml.safe_load(path.read_text(encoding="utf-8")) or {}


def morphs(text: str) -> list[tuple[str, str, int, int]]:
    """형태소 (형태, 품사, 원문 시작, 원문 끝). 핵심 명사는 글자 포함이 아니라 형태소 경계로 맞춘다 (출산 ≠ 출장)."""
    return [(t.form, t.tag, t.start, t.start + t.len) for t in _kiwi().tokenize(text)]


def fingerprint(files: list[Path], settings: dict) -> str:
    """파일 내용과 설정값의 SHA-256 앞 12자리. 평가 결과와 운영 설정이 같은지 맞춰 볼 때 쓴다 (D-29)."""
    h = hashlib.sha256(json.dumps(settings, sort_keys=True).encode())
    for f in files:
        h.update(f.read_bytes())
    return h.hexdigest()[:12]


def pdf_pages(source) -> list[str]:
    """PDF 경로 또는 파일 객체 → 페이지별 텍스트. 머리말·꼬리말을 빼고 줄바꿈된 문장을 잇는다."""
    pages = [page.extract_text() or "" for page in PdfReader(source).pages]
    pages = [[ln.strip() for ln in p.split("\n") if ln.strip()] for p in pages]
    repeated = _repeated_lines(pages)
    return ["\n".join(_join_lines([ln for ln in p if _shape(ln) not in repeated])) for p in pages]


def _shape(line: str) -> str:
    return re.sub(r"\d+", "#", line)  # "1 쪽"과 "2 쪽"을 같은 줄로 본다


def _repeated_lines(pages: list[list[str]]) -> set[str]:
    """전체 쪽의 절반 이상에 나오는 줄 = 머리말·꼬리말·쪽 번호 (plan 8-1). 한 쪽짜리는 판단하지 않는다."""
    if len(pages) < 2:
        return set()
    counts: dict[str, int] = {}
    for p in pages:
        for s in {_shape(ln) for ln in p}:
            counts[s] = counts.get(s, 0) + 1
    return {s for s, n in counts.items() if n >= len(pages) / 2}


_SENTENCE_END = re.compile(r"[.?!:]$")
_HEADING = re.compile(r"^(\d+[.)]|[-•·▪*])\s")


def _join_lines(lines: list[str]) -> list[str]:
    """폭에 맞춰 줄바꿈된 줄을 문단으로 잇는다. 문장 끝(.?!:)이나 제목·글머리 줄에서 문단을 끊는다.

    ponytail: 문장 부호 기준이라 표·목록이 많은 PDF는 줄이 잘못 이어질 수 있다. 그런 문서가 오면 규칙 추가.
    """
    out: list[str] = []
    for ln in lines:
        prev = out[-1] if out else ""
        if prev and not _SENTENCE_END.search(prev) and not _HEADING.match(prev) \
                and not _HEADING.match(ln):
            out[-1] = prev + (" " if _space_between(prev, ln) else "") + ln
        else:
            out.append(ln)
    return out


@cache
def _kiwi() -> Kiwi:
    return Kiwi()


def _space_between(left: str, right: str) -> bool:
    """줄 경계에 띄어쓰기가 있었는지 Kiwi 띄어쓰기 교정으로 판단한다 ("근태 시|스템" → 붙임, "개인정보가|들어간" → 띄움).

    교정은 경계 주변 글자만 보고, 결과 문장은 원문 그대로 둔다 (교정이 경계 밖 띄어쓰기도 바꾸기 때문).
    """
    left, right = left[-8:], right[:8]
    spaced = _kiwi().space(left + right, reset_whitespace=False)
    n = len(left.replace(" ", ""))
    for i, ch in enumerate(spaced):
        if ch != " ":
            n -= 1
            if n == 0:
                return spaced[i + 1: i + 2] == " "
    return False


def split_page(text: str, max_chars: int = 400) -> list[str]:
    """페이지 텍스트를 빈 줄·줄바꿈 기준으로 묶어 max_chars 이하 조각으로 나눈다."""
    lines = [ln.strip() for ln in re.split(r"\n+", text) if ln.strip()]
    chunks, buf = [], ""
    for ln in lines:
        if buf and len(buf) + len(ln) + 1 > max_chars:
            chunks.append(buf)
            buf = ln
        else:
            buf = f"{buf}\n{ln}" if buf else ln
    if buf:
        chunks.append(buf)
    return chunks
