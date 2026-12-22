"""
tests/test_task_registry.py
태스크 목록의 수 — 한 곳에서만 셉니다.

예전에는 태스크를 더한 시험 파일마다 같은 수를 단언해(16곳) 태스크 하나를 더할 때마다 모두 고쳐야 했습니다. 각 파일은 자기 태스크의 등록·
속도군·순서와 '이름이 겹치지 않음'만 보고, 수는 여기서 봅니다. 문서의 태스크 수(CLAUDE.md, README.md, docs/DATA_SOURCES.md §1)도 이 수와
같아야 합니다.
"""
from __future__ import annotations

import inspect

from app import catalog, store, tasks

# 장중 평가 paper_live_us·paper_live_kr, 2단계 A의 us_calendar·B의 news_headlines·C의 earnings_surprise, v2 B3의 fsc_etf_prices,
# v2 B4의 kr_paper_universe·kr_paper_quotes·kr_paper_flows·kr_paper_price_history, v2 B9의 kr_calendar·kr_news_headlines·us_calendar_consensus,
# 계좌2 단계 0의 paper_bars_us·단계 2의 paper_watch_us, 한국 계좌2 단계 2a의 kr_paper_timed·2b의 paper_watch_kr,
# 차단 통과 수집 계층(ADR 0026, polite)의 econ_calendar_tradingview, 장중 스탑 감시(ADR 0032)의 paper_stopwatch_us·paper_stopwatch_kr,
# 정보 수집(ADR 0035, polite)의 블로그 14·waedge 3·네이버 1, KRX 정보데이터시스템(ADR 0036)의 info_krx_daily,
# 속보(ADR 0037)의 info_wire_financialjuice, BLS 공식 발표치(ADR 0040)의 us_bls_actuals, 발표 직후 실제치(ADR 0040 단계 2)의 us_consensus_release,
# 정보 검색(ADR 0041 단계 3)의 새 피드 묶음 search_feeds(flex)·관심 대상 search_watch(polite), 보안 공지(ADR 0046)의 kisa_security_notices(flex),
# 새 시장 자료(ADR 0061)의 us_breadth·fed_funds_futures(slow)까지.
EXPECTED_TASKS = 71


def test_태스크_수와_이름():
    assert len(tasks.ALL_TASKS) == len(tasks.TASKS_BY_NAME) == EXPECTED_TASKS


def test_새_시장_자료_두_태스크의_등록():
    """
    S&P 500 시장 폭·연방기금선물(ADR 0061, 계약서 2026-12-22 §1-4) — slow에 두고 태스크 안에서 때를 가립니다. 연방기금선물만 Yahoo 표시(따로 둔 작업
    스레드·장중 감시의 쉼). 자리는 volatility_history 바로 뒤 — 다른 태스크 쌍의 바로 다음 자리를 고정한 시험들 사이에 끼우지 않습니다.
    """
    breadth, futures = tasks.TASKS_BY_NAME["us_breadth"], tasks.TASKS_BY_NAME["fed_funds_futures"]
    assert (breadth.speed, breadth.yahoo, breadth.run) == ("slow", False, tasks.task_us_breadth)
    assert (futures.speed, futures.yahoo, futures.run) == ("slow", True, tasks.task_fed_funds_futures)
    names = [task.name for task in tasks.ALL_TASKS]
    after = names.index("volatility_history") + 1
    assert names[after:after + 2] == ["us_breadth", "fed_funds_futures"]


def test_새_시장_자료의_저장본_이름():
    # 백엔드 store/Datasets.java와 같은 글자(DatasetsParityTest가 대조).
    assert catalog.SNAP_US_BREADTH == "market.breadth.spx"
    assert catalog.TS_US_BREADTH == "spx_breadth"
    assert catalog.SNAP_FED_FUNDS_FUTURES == "market.fed_funds_futures"


def test_새_시장_자료는_누락_목록에_넣지_않는다():
    """정기 수집이 꺼진 QA와 첫 회차 전에는 늘 비어 있어, 넣으면 '있어야 하는데 없는 데이터셋'에 늘 걸립니다(컨센서스 태스크와 같음)."""
    source = inspect.getsource(store.missing_datasets)
    assert "SNAP_MACRO_COLLECTED" in source, "기대 목록이 다른 함수로 옮겨졌으면 이 시험도 그 함수를 보게 고칩니다"
    for name in ("SNAP_US_CONSENSUS", "SNAP_US_BREADTH", "SNAP_FED_FUNDS_FUTURES"):
        assert name not in source
    for value in (catalog.SNAP_US_BREADTH, catalog.SNAP_FED_FUNDS_FUTURES):
        assert value not in source
