"""구절 검색 지표 계산 확인 (detail.md W-07 검증: 정답 순위 [1, 3, 없음] → MRR 0.444)."""
from eval.run_eval import hit_rank, mrr, ndcg


def test_mrr_ndcg():
    assert round(mrr([1, 3, 0]), 3) == 0.444
    assert mrr([]) == 0.0
    assert round(ndcg([1, 3, 0]), 3) == 0.5  # (1 + 1/log2(4) + 0) / 3


def test_hit_rank_any_expected_page():
    ps = [{"title": "A", "page": 1}, {"title": "B", "page": 2}, {"title": "A", "page": 3}]
    assert hit_rank(ps, "A", "3") == 3
    assert hit_rank(ps, "A", "2;3") == 3
    assert hit_rank(ps, "B", "2;3") == 2
    assert hit_rank(ps, "C", "1") == 0
