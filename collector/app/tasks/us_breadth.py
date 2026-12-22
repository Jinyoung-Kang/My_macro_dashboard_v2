"""
app/tasks/us_breadth.py
slow 그룹(세션마다 한 번) — S&P 500 시장 폭: 20·50·200일선 위에 있는 종목의 비율(ADR 0061). 운영자 화면(섹터)만 읽습니다 — 모의 매매 패킷·AI 입력은
읽지 않습니다.

**지금은 자리만 있습니다** — 이름·속도군·저장본 이름을 먼저 고정한 커밋의 것이라 늘 Idle로 끝나고, 외부를 부르지도 저장하지도 않습니다.
수집은 시장 폭 작업이 docs/specs/2026-12-22-ask-checks-contract.md §4-1(요청·때·저장 조건·모양)대로 채웁니다.

[저장] 스냅샷 ``catalog.SNAP_US_BREADTH`` · 누적 timeseries ``catalog.TS_US_BREADTH`` — 쓰는 모듈은 여기 하나(tests/test_table_ownership.py)
[실패 규칙] 때가 아니거나 이미 받은 회차는 Idle(정상으로 기록), 물었는데 받지 못했거나 저장 조건에 어긋나면 EmptyResult(저장본 그대로).
"""
from __future__ import annotations

from .base import Idle


def task_us_breadth() -> str:
    """S&P 500 시장 폭 — 아직 받지 않습니다(모듈 설명)."""
    raise Idle("시장 폭 수집은 아직 붙이지 않음(자리만) — 외부 호출 0회")
