"""물어보기 지식 파일(CSV)과 문서(PDF) 읽기."""
import csv
import re
from pathlib import Path

from pypdf import PdfReader


def read_csv(path: Path) -> list[dict]:
    # 더미팩 CSV는 UTF-8 BOM 포함
    with open(path, encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def pdf_pages(source) -> list[str]:
    """PDF 경로 또는 파일 객체 → 페이지별 텍스트."""
    return [page.extract_text() or "" for page in PdfReader(source).pages]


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
