"""
app/catalog.py
데이터셋 이름과 신선도 기준의 단일 출처.

수집기(Python)와 백엔드(Java)가 **같은 문자열**을 써야 하므로 한쪽에서
오타가 나면 "수집은 되는데 화면에 안 보이는" 버그가 생깁니다. 구버전
services/datasets.py가 같은 이유로 존재했고, 이 파일이 그 역할을 잇습니다.

Java 쪽 대응 파일: backend/src/main/java/com/macrodash/store/Datasets.java
두 파일은 같은 문자열을 정의하며, 백엔드 테스트가 대조 검증합니다.
"""
from __future__ import annotations

# ==============================================================================
# 스냅샷 (최신 상태 1건)
# ==============================================================================
SNAP_MACRO_COLLECTED = "macro.collected"        # 매크로 카드 + 2Y/10Y 금리
SNAP_SCRAPER_MARKETS = "macro.scraper_markets"  # TradingView/Yahoo 참고 시세
SNAP_FED_LIQUIDITY = "liquidity.fed_net"        # 연준 순유동성
SNAP_KRX_FUTURES = "krx.futures_history"        # KOSPI200 선물 시계열
SNAP_SECTOR_HISTORY = "sector.etf_history"      # 섹터/자산군 ETF 종가
SNAP_FX_HISTORY = "macro.fx_history"            # 환율·달러인덱스 일별 종가 (겹쳐 보기)
SNAP_EQUITY_HISTORY = "equity.price_history"    # 13F 매핑 종목 일별 종가 + 이름→티커 매핑표
SNAP_COT_HISTORY = "cot.multi_asset"            # CFTC COT 통합
SNAP_KR_HOLIDAYS = "calendar.kr_holidays"       # 한국 공휴일 (천문연 특일정보) — 거래소 휴장 판정
SNAP_DART_CORP_CODES = "kr.dart_corp_codes"     # DART 고유번호 ↔ 종목코드 (상장사만)
# DART 사업보고서 주요계정 — 한국 책 수집 범위(먼저)와 수급 레이더 종목. 회사마다 마지막으로 받은 보고서 하나(rceptNo 포함)만 둡니다.
# 한국 책은 rceptNo 앞 8자리(접수일)가 기준일 이하인 회사만 씁니다 — 규칙은 백엔드 Datasets.SNAP_DART_FUNDAMENTALS(v2 명세 §4-5 B8).
SNAP_DART_FUNDAMENTALS = "kr.dart_fundamentals"
SNAP_FSC_PRICES_META = "kr.fsc_prices_meta"     # 금융위 시세 최신 기준일·시장 합계 (종목별 값은 observations)
SNAP_TOSS_MARKET_FLOWS = "kr.toss_market_flows" # 코스피·코스닥 투자자별 매매대금 (토스증권 공식, 일별)
SNAP_TOSS_RADAR_UNIVERSE = "kr.toss_radar_universe"  # 거래대금 상위 100종목의 투자자 매매 (레이더 폴백용)
SNAP_PAPER_QUOTES = "paper.quotes"      # 모의 매매 유니버스 최근 3개월 일봉(장중 마지막 봉 = 지연 시세) — 장부 관측치
# 모의 매매 한국 책의 장부 관측치(v2 2단계 B4) — 수집 범위의 토스 일봉 최근 5봉(adjusted=false 원시 시고저종·거래량·출처, 같은 날 수정 종가·
# 수정 비율)·1분봉 개장 봉(09:01·10:01 라벨)·종목 상태(NXT·KRX 정지)·종목별 받은 시각. 미국 paper.quotes와 모양이 다릅니다 —
# 계약(contract 1)은 docs/specs/2026-10-26-v2-kr-paper-spec.md §9 'paper.kr.quotes 계약'. KR 거래일 D 20:30 KST 뒤 하루 1회.
SNAP_KR_PAPER_QUOTES = "paper.kr.quotes"
# 한국 Claude 계좌2 시각 지정 체결(단계 2a)의 1분봉 — 매시·종가 대기 주문 종목의 목표 세션 창·창 뒤 첫 거래 봉·마감 봉, 한국 실행 감사(단계 2c)의
# 계좌1·2 최근 결정 주문 종목도(개장 창 포함 — tasks/kr_paper_timed.py 머리말).
SNAP_KR_PAPER_TIMED = "paper.kr.timed"
# 모의 매매 장중 평가(표시 전용 — 체결·스탑·확정 순자산은 쓰지 않음) — 보유 종목(백엔드 표 paper_positions를 읽기만)의 최신 1분봉 가격과
# 봉 시각. 정기 수집이 없고(속도군 live) 운영자가 모의 매매 화면을 보는 정규장 동안 백엔드가 요청합니다(live 읽기 60초 하한).
# {market, source, scope, tickers: {T: {price, at(ISO), isStale?}}, missing, error}. 미국 Yahoo(yfinance) 1분봉, 한국 토스 1분봉.
SNAP_PAPER_LIVE_US = "paper.live.us"
SNAP_PAPER_LIVE_KR = "paper.live.kr"
# 미국 Claude 계좌2(체결 시점 실험)의 1분봉 — 단계 0 측정(명세 docs/specs/2026-10-30-claude-book2-timing-design.md §7-1·§12-1, ADR 0022).
# 수집 범위(Claude 계좌1·계좌2의 대기 주문 ∪ 최근 8일 주문 ∪ 계좌2 보유 — 백엔드 표를 읽기만, + 지연 기준 SPY)의 종목·세션(최근 3, 뉴욕 날짜)마다
# 메뉴 창(09:30·10:00~15:00 ET, 각 T~T+4분) 1분봉·창마다 T 뒤 첫 거래 봉·첫/마지막 봉·검증용 일봉 시가와 저장본의 지연 lagSeconds.
# 모양(contract 1)은 app/tasks/paper_bars.py 머리말. slow(매시) — paper.quotes 바로 뒤. 장부·패킷은 읽지 않습니다(읽는 곳은 실행 감사 작업, 단계 0-4).
SNAP_PAPER_BARS_US = "paper.bars.us"
# 미국 Claude 계좌2 단계 2 장중 확인 감시(명세 2026-10-30 §12-1, ADR 0022) — 계좌2의 오늘 세션 MINUTE 확인(백엔드 표 paper_checkpoints를 읽기만)
# 감시 목록 ∪ 계좌2 보유·대기 ∪ {SPY, QQQ}의 최근 완성 1분봉 30개·당일 시고저·저장본 지연. 확인 시각 −15~+30분에만 받음(session, 5분).
# 모양(contract 1)은 app/tasks/paper_watch.py 머리말. 장중 확인 패킷·예상 상태 가격에만 쓰이고 장부 체결은 읽지 않습니다.
SNAP_PAPER_WATCH_US = "paper.watch.us"
# 한국 Claude 계좌2 단계 2b 장중 확인 감시(명세 2026-11-02 §10) — 계좌2의 오늘 확인(백엔드 표 paper_checkpoints를 읽기만) 감시 목록 ∪ 보유·대기 ∪
# 069500의 최근 완성 토스 1분봉 30개·지난 기준 시각 창·저장본 지연. 확인 시각 T ~ +20분에 한 번(session, 5분). 모양(contract 1)은
# app/tasks/paper_watch_kr.py 머리말. 장중 확인 패킷·예상 상태 가격에만 쓰이고 장부 체결은 읽지 않습니다.
SNAP_PAPER_WATCH_KR = "paper.watch.kr"
# 모의 장중 스탑 감시(ADR 0032) — 미국·한국 모의 책(규칙·Claude 계좌1·2, 벤치마크 제외)의 보유 종목(백엔드 표 paper_positions를 읽기만)과
# 기준 종목(SPY·069500)의 그날 완성 1분봉 최근 40개·그날 첫 봉·전일 종가. 설정 stopWatch.mode·kr.stopWatch.mode가 SHADOW·ON일 때 정규장
# 동안만 받음(session, 5분). 모양(contract 1)은 app/tasks/paper_stopwatch.py 머리말. 백엔드 장중 스탑 감시 작업·장부의 대체 스탑 판정이 읽습니다.
SNAP_PAPER_STOPWATCH_US = "paper.stopwatch.us"
SNAP_PAPER_STOPWATCH_KR = "paper.stopwatch.kr"
SNAP_TRACK_RECORD_INDEX = "sec.13f.track_record_index"  # 모의 매매 트랙레코드 후보 기관 목록·기관별 수집 진행률(q30)
SNAP_US_FUNDAMENTALS_STATUS = "us.fundamentals.status"  # 모의 매매 미국 재무(SEC XBRL) 회사별 수집 상태 — 사실은 observations us.fundamentals
# 모의 매매 Claude 계좌 패킷 1b_calendar의 원자료(2단계 A) — 거시 발표일(FRED 릴리스·FOMC 상수, 앞으로 45일)과 유니버스 종목
# (ETF 제외)의 다음 실적 발표일(yfinance). 기준일 창·보유·후보 고르기는 백엔드가 합니다.
SNAP_US_CALENDAR = "calendar.us_events"
# 모의 매매 한국 책 Claude 계좌 패킷 1b_calendar의 한국 거시 일정(v2 2단계 B9·K20) — 금통위 상수·연 1회 손으로 옮기는 주요 발표 상수
# (앞으로 45일, KST). calendar.us_events와 같은 모양(macro.events·horizon, 금통위는 macro.bok, 발표 상수는 macro.releases — 날짜를 옮기지
# 않은 발표는 status '일정 미확인'), 실적·컨센서스는 null + 사유. 외부 호출 없음.
SNAP_KR_CALENDAR = "calendar.kr_events"
# 미국 경제 지표 컨센서스(v2 2단계 B9·K22 — Nasdaq api/calendar/economicevents, 비공식 참고). 수집기는 **저장만** — 패킷 1b_calendar에
# 싣는 것은 설정 calendar.consensus를 한국 책 출발일에 켠 뒤(백엔드 미국 패킷이 켜졌을 때만 읽음, E1b). {forDate, days: {동부 날짜: {rows: [{name, timeEt, forecast, previous, actual, unit,
# …Text, importance null}], fetchedAt, isStale?}}, failed}. 미국 동부 오늘부터 18일 안의 평일, 하루 1회.
SNAP_US_CONSENSUS = "calendar.us_consensus"
# 미국 경제지표의 BLS 공식 발표치(ADR 0040 '단계 2 앞당김' — api.bls.gov, 공식). 동부 평일 08:30·10:00 발표 직후에 받아 **저장만** 합니다 —
# 결정 패킷·화면은 읽지 않습니다(패킷의 실제치는 calendar.us_consensus 그대로). 모양은 app/tasks/bls_actuals.py 머리말.
SNAP_US_BLS_ACTUALS = "calendar.us_bls_actuals"
# 경제 캘린더(미국·한국 지표 일정과 예상치·이전치·실제치·중요도 — TradingView, 비공식). 차단 통과 수집 계층(ADR 0026)으로 받고 운영자 화면만
# 읽습니다 — Claude 결정 패킷은 읽지 않습니다(패킷의 캘린더는 calendar.us_events·calendar.kr_events·calendar.us_consensus 그대로).
# 모양(contract 1)은 app/tasks/econ_calendar.py 머리말. polite 속도군(3~6시간에 한 번, 기동 직후에는 받지 않음).
SNAP_ECON_CALENDAR_TV = "calendar.econ.tradingview"
# 정보 수집(ADR 0035) — 운영자 화면 '정보 수집'만 읽습니다(Claude 패킷·한국 규칙 계좌는 읽지 않음). polite 속도군·서버에서만.
# 네이버 투자자별 매매동향(코스피·코스닥 일자별)과 외국인·기관 순매수·순매도 상위(당일) — 모양(contract 1)은 app/services/info_naver.py 머리말.
SNAP_INFO_NAVER_FLOWS = "info.naver.flows"
# waedge 거장 화면의 투자자별 시장 견해(강세·중립·약세 점수·요약) — 모양(contract 1)은 app/services/info_waedge.py 머리말.
SNAP_INFO_WAEDGE_GURUS = "info.waedge.gurus"
# KRX 정보데이터시스템(로그인, ADR 0036) — 기준일의 투자자별 거래실적(시장 합계)·외국인 보유 상위·공매도 거래·잔고 상위. 모양(contract 1)은
# app/tasks/info.py의 task_info_krx_daily. 투자자별 순매수 상위는 아래 관측치에.
SNAP_INFO_KRX_DAILY = "info.krx.daily"
# 모의 매매 Claude 계좌 패킷 11b_events(2단계 B)의 수집 상태 — 피드별 성공·실패와 사유, 7일 보관 건수, 마지막 수집 시각.
# 헤드라인 자체는 observations news_headline에 있습니다.
SNAP_NEWS_STATUS = "news.headlines.status"
# 모의 매매 한국 책 Claude 계좌 패킷 11b_events(v2 2단계 B9)의 한국 사건 헤드라인 수집 상태 — news.headlines.status와 같은 칸 + 피드별
# 시각 형식(timeFormat)·형식이 다른 시각 수(skippedBadTime). 헤드라인 자체는 observations kr_news_headline에 있습니다.
SNAP_KR_NEWS_STATUS = "kr.news.headlines.status"
# 정보 검색의 새 피드 묶음(ADR 0041 결정 8, 계약 §6-1)의 수집 상태 — news.headlines.status와 같은 피드별 줄(tasks/news_feeds 모듈 설명 '상태')과
# 90일 보관 건수. 글 자체는 observations search_feed_headline에 있습니다. 모의 매매 패킷은 읽지 않습니다.
SNAP_SEARCH_FEEDS_STATUS = "search.feeds.status"
# 모의 매매 Claude 계좌 패킷 8b_fundamentals의 EPS 서프라이즈(2단계 C)의 수집 상태 — 종목별 받은 시각·저장 행 수·최신 발표일·오류와
# 실행 집계(universe·covered·withEstimate4·fetchedThisRun·failedThisRun). 분기 값 자체는 observations us.earnings_surprise에 있습니다.
SNAP_EARNINGS_SURPRISE_STATUS = "us.earnings_surprise.status"
# S&P 500 시장 폭(ADR 0061 — TradingView america/scan, 비공식) — 20·50·200일선 위에 있는 종목의 비율. 세션(뉴욕 날짜)마다 한 번, slow(매시) 안에서
# 태스크가 때를 가림. 모양(contract 1)은 docs/specs/2026-12-22-ask-checks-contract.md §4-1. 운영자 화면(섹터)만 읽습니다 — 모의 매매 패킷·AI 입력은
# 읽지 않습니다(백엔드 구조 시험). 비율의 이력은 아래 timeseries spx_breadth에.
SNAP_US_BREADTH = "market.breadth.spx"
# 연방기금선물 13개월의 종가와 그 달 평균 실효금리 100 − 종가(ADR 0061 — Yahoo) + 지금 목표 범위·EFFR(FRED). 세션마다 한 번, slow 안에서 태스크가 때를
# 가림. 모양(contract 1)은 같은 계약서 §4-2 — 확률이 아니고 연준의 예측도 아닙니다. 운영자 화면(매크로)만 읽고 패킷·AI 입력은 읽지 않습니다.
# Yahoo에서 과거를 다시 받을 수 있어 누적하지 않습니다.
SNAP_FED_FUNDS_FUTURES = "market.fed_funds_futures"

# 변동성 지수(^VIX / ^MOVE)는 가장 긴 기간으로 한 번 저장하고, 짧은 기간
# 요청은 잘라 씁니다 (13F에서 q1을 q8에서 유도하는 것과 같은 방식).
VOLATILITY_STORE_PERIOD = "5y"

# 모의 매매(운영자 전용 기능)의 가격 기간. 관측치(paper.quotes)는 장부가 마지막 봉을 체결·평가에 쓰고, 앞부분은 10년 이력
# (12시간 주기)에 아직 들어오지 않은 최근 종가를 메웁니다 — 1시간마다 받으므로 짧게 둡니다. 10년 이력은 트랙레코드 7년 창 + 여유.
# 기존 equity.price_history(5년·138종목)를 10년·유니버스 전체로 키우지 않은 이유는 docs/specs/2026-10-24-paper-trading-spec.md D23
# (한 저장본이 16MB 기준·백엔드 힙을 넘음).
PAPER_QUOTES_PERIOD = "3mo"
PAPER_HISTORY_PERIOD = "10y"


def snap_daum_futures_trend(lookback_days: int) -> str:
    """
    Daum 선물 투자주체별 매매동향.

    접미사 .CONTRACT는 "계약수 기준"임을 명시합니다. 금액(억원) 모드는
    Daum이 제공하지 않아 제거됐지만(응답이 계약수 그대로였고 1억으로 나눠
    화면이 전부 0이 됐습니다), 예전 키의 저장본과 섞이지 않도록 남깁니다.
    """
    return f"krx.daum_futures_trend.d{lookback_days}.CONTRACT"


def snap_ticker_history(symbol: str, period: str) -> str:
    safe = symbol.replace("^", "").replace("=", "_").replace(".", "_")
    return f"ticker.{safe}.{period}"


def snap_cot_contract(contract_code: str, limit: int) -> str:
    return f"cot.contract.{contract_code}.l{limit}"


def snap_sec_13f(cik: str, max_quarters: int) -> str:
    return f"sec.13f.{cik}.q{max_quarters}"


def snap_fred_series(series_id: str) -> str:
    return f"fred.series.{series_id}"


def snap_radar_scanner(
    market: str,
    investor: str,
    trade_type: str,
    interval_type: str,
) -> str:
    return f"radar.scanner.{market}.{investor}.{trade_type}.{interval_type}"


# ==============================================================================
# 누적 이력 (timeseries / observations)
# ==============================================================================
TS_FRED = "fred"                # series_id = FRED 시리즈 ID
TS_KRX_FUTURES = "krx_futures"  # series_id = 종가/거래량/미결제약정
TS_LIQUIDITY = "fed_liquidity"  # series_id = WALCL/WTREGEN/RRP_M/Net_Liquidity_M
# S&P 500 시장 폭의 이력 — 날짜 = 세션(뉴욕), series_id = pct20/pct50/pct200/valid20/valid50/valid200. 유효 종목이 모자란 창은 쓰지 않습니다.
TS_US_BREADTH = "spx_breadth"

OBS_RADAR = "radar_ranking"     # 날짜별 수급 상위 종목 (과거 조회 불가 소스)
# KRX 정보데이터시스템(로그인, ADR 0036)의 투자자별 순매수·순매도 상위 50(확정치) — entity = "시장|투자주체|순매수·순매도|종목코드".
# 수급 레이더가 과거 날짜와 여섯 투자주체의 확정 순위로 읽습니다(외부 호출 없이 저장본만).
OBS_KRX_INVESTOR_RANK = "krx_investor_rank"
# 기능을 없애 더 쓰지 않는 누적 데이터셋. 수집기가 기동할 때 지웁니다.
#   molit_apt — 서울 아파트 실거래 (2026-09 제거)
RETIRED_OBSERVATION_DATASETS = ("molit_apt",)
OBS_FSC_PRICE = "fsc_price"     # 금융위 공식 일별 시세 (entity = 6자리 종목코드)
# 금융위 ETF 일별 시세(증권상품시세 getETFPriceInfo_V2, v2 2단계 B3·K15). entity = 6자리 코드(영문 섞임 포함), obs_date = 기준일,
# payload {code, name, close, open, high, low, volume, tradingValue, marketCap, nav, netAssets, listedUnits, indexName, indexClose, basDt}.
# 주식시세(fsc_price)에는 ETF가 없습니다. 모의 매매 한국 책의 ETF 확정가(069500·153130 — 체결 확정 조정·순자산 확정)가 읽습니다. 400일 보존.
OBS_FSC_ETF_PRICE = "fsc_etf_price"
# 모의 매매 한국 책의 유니버스 U(v2 2단계 B4·K3) — 금융위 최신 기준일 B(< 오늘)의 코스피 시가총액 상위 100 보통주. entity = 6자리 코드,
# obs_date = B, payload {code, name, rank, marketCap, listedShares, close, rule}. 그날 U에 든 종목만 씁니다(날짜마다 통째로 교체).
# 한국 수집 범위(끈적 목록 = 보존 400일 안에 한 번이라도 든 종목)의 근거이고, 백엔드는 저장본을 그대로 읽어 결정 행에 동결합니다.
OBS_KR_PAPER_UNIVERSE = "kr_paper_universe"
TS_FSC_MARKET = "fsc_market"    # 시장별 합계 시가총액·거래대금 (series = "KOSPI.marketCap" 등)
OBS_TOSS_STOCK_FLOW = "toss_stock_flow"  # 종목별 일별 투자자 매매동향 (토스증권 공식, entity = 종목코드)
# 모의 매매 한국 책의 종목별 수급(v2 2단계 B4) — 수집 범위의 토스 투자자별 매매동향(주, KRX·NXT 통합). entity = 코드, obs_date = 기록 날짜,
# payload = toss_stock_flow와 같은 칸(투자자 4분류·기관 세부 7·외국인 보유율·토스 updatedAt) + code + fetchedAt. KR 거래일 D 20:30 KST 뒤
# 하루 1회, 400일 보존. 같은 날짜는 나중 판으로 덮이므로 결정은 그때 읽은 값과 updatedAt을 결정 행에 동결합니다(명세 K26).
OBS_KR_PAPER_FLOW = "kr_paper_flow"
# 위 수급의 종목별 수집 상태 — {session, universeDate, scope, codes: {code: {status OK·NO_RECORDS, fetchedAt, records, latestDate,
# latestUpdatedAt, isStale?}}}. 그날 다시 부르지 않는 기준이고, 백엔드가 '호출 실패'와 '응답에 없음'을 가르는 근거입니다.
SNAP_KR_PAPER_FLOWS_STATUS = "kr.paper_flows.status"
TS_EQUITY_CLOSE = "equity_close"        # 모의 매매 유니버스 10년 일별 종가(수정주가), series_id = 야후 티커
# 모의 매매 한국 책의 종가 이력(v2 2단계 B4) — 토스 adjusted=true 일봉 종가(NXT 종목은 KRX+NXT 통합가), series_id = 6자리 코드.
# kr_paper_price_history(weekly)가 1년을 메우고 kr_paper_quotes가 날마다 최근 5봉을 덧붙입니다. 수정주가 기준이 바뀌면(분할·병합)
# 덧붙이지 않고 저장 구간 전체를 새 기준으로 다시 받습니다 — 옛 기준과 새 기준이 한 시계열에 섞이지 않게. 지우지 않습니다.
TS_KR_CLOSE_ADJ = "kr_close_adj"
# 모의 매매 미국 종목 재무(SEC XBRL Company Facts, 명세 D28). entity = 티커, obs_date = 공시일(filed) —
# payload {"cik": [...], "facts": [...]}는 그날 처음 낸(또는 값이 바뀐) 사실 묶음. 백엔드는 obs_date ≤ 기준일만 읽습니다.
OBS_US_FUNDAMENTALS = "us.fundamentals"
# 모의 매매 사건 뉴스 헤드라인(RSS 제목·링크·출처·시각과 피드가 준 요약 — 2단계 B·D29, 요약은 ADR 0037). entity = 정규화한 제목(공백 하나로·
# 앞뒤 공백 제거·casefold)의 sha256 앞 16자, obs_date = 발행 시각의 UTC 날짜, payload {title, link, source, feed, feeds, publishedAt, fetchedAt,
# summary(피드가 줄 때만 — 정보 수집 화면용, 패킷은 읽지 않음)}.
# 같은 제목은 7일 안에 다시 넣지 않고(날짜가 달라도), 7일이 지난 행은 태스크가 지웁니다. 거르기·패킷 창은 백엔드가 합니다.
OBS_NEWS_HEADLINE = "news_headline"
# 모의 매매 한국 책 사건 헤드라인(v2 2단계 B9·K21 — 한국은행·재정경제부·국가데이터처·연합뉴스 마켓+ RSS 제목·링크·시각과 피드가 준 요약 — ADR 0037,
# payload에 summary가 줄 때만 더해짐). 미국 news_headline과
# 따로입니다. entity = news_headline과 같은 제목 해시, obs_date = 발행 KST 날짜, payload {title, link, source, feed, feeds, publishedAt(날짜만 주는
# 피드는 null), publishedDate, timePrecision(second·minute·date), knownAt, fetchedAt}. knownAt = '알 수 있는 시각' — 시각이 있으면 발행 시각,
# 날짜만이면 min(처음 받은 시각, 그 KST 날짜 다음 자정)(명세 §4-11, 룩어헤드 없음). 7일이 지난 행은 태스크가 지웁니다.
OBS_KR_NEWS_HEADLINE = "kr_news_headline"
# 정보 검색의 새 피드 묶음(ADR 0041 결정 8, 계약 §6-1 — 보도자료·경제지 RSS 12개, services/search_feeds). 사건 뉴스 두 데이터셋과 따로이고
# **모의 매매 패킷은 읽지 않습니다**(백엔드 구조 시험). entity = 같은 글 키(원문 주소면 info_text.item_id, 없으면 제목 앞 24자 — 정보 검색 규칙 4),
# obs_date = 작성 시각(없으면 처음 받은 시각)의 UTC 날짜, payload {title, summary(피드의 description·summary만, 300자 — 본문 칸 안 씀), url,
# publisher(피드 설정의 매체 이름), publisherDomain, feed, publishedAt(없으면 null), fetchedAt(처음 받은 시각), timeBasis(published·fetched),
# lang}. 90일 안에 이미 있는 글은 다시 넣지 않고, 90일이 지난 행은 태스크가 지웁니다. 2년 밖·중국어 제목은 넣지 않습니다.
OBS_SEARCH_FEED_HEADLINE = "search_feed_headline"
# 모의 매매 어닝 서프라이즈(yfinance quoteSummary earnings.earningsChart, 2단계 C·D36). entity = 티커, obs_date = 실제 발표 시각
# (reportedDate)의 미국 동부 날짜 — 백엔드가 obs_date ≤ 기준일로 시점(PIT)을 자릅니다. payload {periodEnd, actual, estimate,
# surprisePct, currency, smallBase, reportedAt, source}. (날짜, 티커)마다 upsert(나중에 받은 값이 추정치를 채우거나 고침), 지우지 않음.
OBS_US_EARNINGS_SURPRISE = "us.earnings_surprise"

# 기간으로 지워도 되는 누적 데이터셋은 태스크가 스스로 보존 기한을 두는 fsc_price·fsc_etf_price·toss_stock_flow·kr_paper_universe·kr_paper_flow(각 400일)·
# news_headline·kr_news_headline(7일)·search_feed_headline(90일 — ADR 0041)뿐입니다(QA-070).
# radar_ranking(다시 받을 수 없음, ADR 0005)·fred·fed_liquidity(증분 적재, 판정 성과가 전 구간을 씀, ADR 0009)·
# krx_futures(원천이 최근 40일만 줌)·fsc_market(보충은 최근 7일만 함)·equity_close(모의 매매 트랙레코드가 10년 창을 통째로 쓰고,
# 상장폐지되면 야후가 그 종목의 과거 종가를 더 주지 않음)·us.fundamentals(사실은 공시로 쌓이기만 하고, 그 시점 값을 고르려면
# 옛 공시일 행이 있어야 함)·us.earnings_surprise(출처가 최근 4분기만 줘 지우면 다시 받을 수 없음)·spx_breadth(출처가 지금 구성 종목의 지금 값만 줘
# 지난 세션을 다시 셀 수 없음)는 기간이 지나도 지우지 않습니다.


# ==============================================================================
# 신선도 기준 (초)
# ==============================================================================
MAX_AGE_REALTIME = 15 * 60      # 장중 시세성 (수집 주기 5분의 3배)
MAX_AGE_DAILY = 6 * 60 * 60     # 일별 확정치 (FRED/KRX 마감)
MAX_AGE_SLOW = 24 * 60 * 60     # 분기 공시(13F) 등 거의 변하지 않는 데이터

# 13F 수집기가 저장하는 최대 분기 수. q1은 q8의 앞부분을 잘라 만듭니다.
MAX_TRACKED_QUARTERS = 8

# 모의 매매 트랙레코드 후보 기관(indicators.TRACK_RECORD_FILERS)의 13F 분기 수 — 저장 이름은 snap_sec_13f(cik, 30).
# 7년 창(28분기) + 공시 지연 여유: 재선정일에는 최신 분기 공시가 아직 없을 수 있고(마감 45일), 창의 첫 구간은 창 시작 전에
# 낸 공시로 시작합니다. 기존 13F 화면(q8)과 따로 받습니다.
TRACK_RECORD_QUARTERS = 30
