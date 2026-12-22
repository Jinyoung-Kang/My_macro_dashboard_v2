"""
app/tasks/ — 수집 작업 정의(패키지).

예전 tasks.py(1,300줄)를 기능별 모듈로 나눴습니다. 바깥에서는 지금처럼 `app.tasks.X`로 씁니다 — 이 파일이
모듈들의 이름을 다시 내보냅니다. 테스트가 모듈 전역(store·상수)을 바꿔 끼울 때는 그 이름이 실제로 쓰이는
모듈(`app.tasks.toss` 등)을 대상으로 해야 합니다.

  base · markets(fast) · series · filings · fundamentals · korea_public · toss · kr_paper · kr_news · kr_calendar · us_consensus · us_breadth · fed_funds_futures ·
  maintenance · registry · runner
  polite(비주기 일정) · econ_calendar(polite) · flex(탄력 주기) · news_feeds(사건 뉴스 피드의 탄력 주기·조건부 요청)

[작업군과 주기 — 구버전과 동일]
  fast   (5분)  : scraper_markets · macro_collected · radar_rankings
  slow   (1시간): fred_series · fed_liquidity · krx_futures · sector_history · fx_history ·
                  volatility_history · us_breadth · fed_funds_futures(둘은 세션마다 한 번 — 태스크 안에서 때를 가림, ADR 0061) ·
                  cot_history · daum_futures_trend · fsc_prices · fsc_etf_prices
  weekly (12시간): sec_13f · kr_holidays · dart_fundamentals
  session (5분) : paper_watch_us(계좌2 장중 확인 감시 — 확인 시각 앞뒤에만 외부 호출) · paper_watch_kr(한국 계좌2 장중 확인 감시 — 확인 시각 뒤 한 번) ·
                  paper_stopwatch_us·paper_stopwatch_kr(장중 스탑 감시 — 설정이 켜졌을 때 정규장 동안만, ADR 0032)
  polite (비주기): econ_calendar_tradingview — 차단 통과 수집 계층(ADR 0026). 태스크마다 다음 실행 시각을 무작위로 정하고 때가 된 것만 실행
  flex   (탄력)  : news_headlines · kr_news_headlines — 1분 틱이 때가 된 피드가 있는 태스크만 실행, 피드마다 무작위 간격·조건부 요청(ADR 0040).
                  us_bls_actuals — BLS 공식 발표치, 동부 평일 08:30·10:00 발표 직후. us_consensus_release — Nasdaq 오늘 줄 발표 직후.
                  로컬에서도 돎(polite와 달리 공용 세션) — us_consensus_release만 차단 통과 계층이라 운영 서버에서만 물음

[규칙]
- 수집이 예외 없이 끝났지만 쓸 데이터가 없으면 EmptyResult로 **실패 집계**
  합니다. 이것을 성공으로 보고하면 "✓ 0/10 수집" 같은 모순된 로그가 남고
  운영자가 장애를 알아채지 못합니다.
- 다만 할 일이 없는 실행(받을 것이 없음·아직 때가 아님 — 외부를 부르지 않음)은 실패가 아니므로 Idle(EmptyResult의 하위 종류)로
  끝내 정상(ok)으로 적고 까닭은 상세 글에 남깁니다(QA-996 — 상태 화면에 늘 경고로 떴음). 받으려다 못 받은 것은 EmptyResult 그대로.
- 빈 결과로 **기존 저장본을 덮어쓰지 않습니다.** 네트워크 일시 장애로 어제
  받아 둔 데이터를 날리면 안 됩니다.
- 추정치(isEstimated=true)는 **누적 테이블에 넣지 않습니다.** 한 번 섞이면
  실제 확정치와 구분할 수 없습니다.
"""
from __future__ import annotations

from .. import catalog, equities, http, indicators, krcalendar, macro_cards, publicapi, settings, store  # noqa: F401 — 테스트·main이 tasks.store 등으로 씁니다
from ..services import (  # noqa: F401 — 테스트가 tasks.sector_service 등을 바꿔 끼웁니다
    cot as cot_service,
    dart as dart_service,
    fred as fred_service,
    fsc as fsc_service,
    kasi as kasi_service,
    krx as krx_service,
    liquidity as liquidity_service,
    market as market_service,
    radar as radar_service,
    scraper as scraper_service,
    sec13f as sec_service,
    sector as sector_service,
    toss as toss_service,
)

from .base import (  # noqa: F401
    KST,
    RADAR_COMBINATIONS,
    DAUM_TREND_LOOKBACK,
    EmptyResult,
    Idle,
    _reason_suffix,
    Task,
)
from .markets import (  # noqa: F401
    STALE_NOTE,
    _USABLE_STATUSES,
    _carry_over_failed_items,
    _previous_payload,
    task_scraper_markets,
    task_macro_collected,
    task_radar_rankings,
)
from .series import (  # noqa: F401
    task_fred_series,
    TIMESERIES_OVERLAP_DAYS,
    _recent_points,
    FRED_SHRINK_MIN_STORED,
    FRED_SHRINK_RATIO,
    _fred_stored_point_count,
    _is_shrunken,
    task_fed_liquidity,
    task_krx_futures,
    task_sector_history,
    task_fx_history,
    task_equity_history,
    task_volatility_history,
    task_cot_history,
    task_daum_futures_trend,
)
from .filings import (  # noqa: F401
    task_sec_13f,
)
from .korea_public import (  # noqa: F401
    task_kr_holidays,
    FSC_CALL_BUDGET,
    FSC_LOOKBACK_DAYS,
    FSC_RETENTION_DAYS,
    FSC_BACKFILL_CALL_BUDGET,
    FSC_BACKFILL_TIME_LIMIT_SECONDS,
    _fsc_candidate_dates,
    _fsc_backfill_dates,
    task_fsc_prices,
    FSC_ETF_CALL_BUDGET,
    FSC_ETF_TIME_LIMIT_SECONDS,
    FSC_ETF_NOT_REGISTERED,
    task_fsc_etf_prices,
    DART_UNIVERSE_LIMIT,
    DART_UNIVERSE_DAYS,
    DART_KR_SCOPE_LIMIT,
    DART_CALL_BUDGET,
    _CORP_CODES_MAX_AGE,
    _dart_universe,
    _dart_radar_codes,
    _dart_corp_codes,
    _latest_annual_year,
    task_dart_fundamentals,
)
from .toss import (  # noqa: F401
    TOSS_MARKET_DAYS,
    TOSS_STOCK_DAYS,
    TOSS_STOCK_LIMIT,
    TOSS_WATCHED_LIMIT,
    TOSS_STOCK_SPACING,
    TOSS_STOCK_RETENTION_DAYS,
    _KR_CODE,
    task_toss_market_flows,
    _toss_universe,
    task_toss_stock_flows,
    TOSS_RADAR_UNIVERSE,
    task_toss_radar_universe,
)
from .kr_paper import (  # noqa: F401
    KR_UNIVERSE_SIZE,
    KR_UNIVERSE_RULE,
    KR_SCOPE_ETFS,
    task_kr_paper_universe,
    kr_scope,
    KR_COLLECT_AFTER,
    KR_QUOTES_BARS,
    KR_QUOTES_CALL_BUDGET,
    KR_QUOTES_TIME_LIMIT_SECONDS,
    kr_target_session,
    task_kr_paper_quotes,
    KR_FLOWS_CALL_BUDGET,
    task_kr_paper_flows,
    KR_HISTORY_CALL_BUDGET,
    task_kr_paper_price_history,
)
from .kr_paper_timed import (  # noqa: F401
    task_kr_paper_timed,
)
from .paper_watch_kr import (  # noqa: F401
    task_paper_watch_kr,
)
from .paper_stopwatch import (  # noqa: F401
    task_paper_stopwatch_kr,
    task_paper_stopwatch_us,
)
from .maintenance import (  # noqa: F401
    task_run_log_retention,
)
from .us_calendar import (  # noqa: F401
    task_us_calendar,
)
from .us_consensus import (  # noqa: F401
    task_us_calendar_consensus,
)
from .us_breadth import (  # noqa: F401
    task_us_breadth,
)
from .fed_funds_futures import (  # noqa: F401
    task_fed_funds_futures,
)
from .news import (  # noqa: F401
    task_news_headlines,
)
from .kr_news import (  # noqa: F401
    task_kr_news_headlines,
)
from .bls_actuals import (  # noqa: F401
    task_us_bls_actuals,
)
from .us_release import (  # noqa: F401
    task_us_consensus_release,
)
from .kr_calendar import (  # noqa: F401
    task_kr_calendar,
)
from .earnings_surprise import (  # noqa: F401
    task_earnings_surprise,
)
from .econ_calendar import (  # noqa: F401
    task_econ_calendar_tradingview,
)
from .registry import (  # noqa: F401
    ALL_TASKS,
    TASKS_BY_NAME,
)
from .runner import (  # noqa: F401
    _COALESCE_WAIT_SECONDS,
    _inflight,
    _inflight_lock,
    _InFlight,
    run_task,
    _wait_for_inflight,
    EMPTY_PREFIX,
    REJECTED_PREFIX,
    _run_status,
    TASK_DEADLINE_SECONDS,
    _task_threads,
    deadline_for,
    _execute_task,
    _log_late_finish,
    run_group,
    run_polite_due,
    run_flex_due,
)
from . import base, bls_actuals, earnings_surprise, econ_calendar, fed_funds_futures, filings, flex, fundamentals, korea_public, kr_calendar, kr_news, kr_paper, maintenance, markets, news, news_feeds, polite, registry, runner, series, toss, us_breadth, us_calendar, us_consensus, us_release  # noqa: F401,E402
