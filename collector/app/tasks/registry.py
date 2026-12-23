"""
app/tasks/registry.py
태스크 목록 — 이름·속도군·함수·설명. 새 태스크는 여기에 한 줄.
"""
from __future__ import annotations

import logging
from .base import Task
from .bls_actuals import due as bls_due, task_us_bls_actuals
from .us_release import due as release_due, task_us_consensus_release
from .earnings_surprise import task_earnings_surprise
from .econ_calendar import task_econ_calendar_tradingview
from .fed_funds_futures import task_fed_funds_futures
from .filings import task_sec_13f, task_sec_13f_track_record
from .info import (
    blog_task, task_info_krx_daily, task_info_naver_flows, task_info_waedge_blogs, task_info_waedge_brief, task_info_waedge_people,
    task_info_wire_financialjuice,
)
from .fundamentals import task_sec_fundamentals
from .korea_public import task_dart_fundamentals, task_fsc_etf_prices, task_fsc_prices, task_kr_holidays
from .kr_calendar import task_kr_calendar
from .kr_news import due as kr_news_due, task_kr_news_headlines
from ..services.info_blogs import BLOGS
from .kr_paper import task_kr_paper_flows, task_kr_paper_price_history, task_kr_paper_quotes, task_kr_paper_universe
from .kr_paper_timed import task_kr_paper_timed
from .maintenance import task_run_log_retention
from .markets import task_macro_collected, task_radar_rankings, task_scraper_markets
from .news import due as news_due, task_news_headlines
from .paper import task_paper_price_history, task_paper_quotes
from .paper_bars import task_paper_bars_us
from .paper_stopwatch import task_paper_stopwatch_kr, task_paper_stopwatch_us
from .paper_watch import task_paper_watch_us
from .paper_watch_kr import task_paper_watch_kr
from .paper_live import task_paper_live_kr, task_paper_live_us
from .search_feeds import due as search_feeds_due, task_search_feeds
from .search_watch import ENTITIES_PER_WAKE as WATCH_PER_WAKE, task_search_watch
from .security import due as security_due, task_kisa_security_notices
from .series import (
    task_cot_history, task_daum_futures_trend, task_equity_history, task_fed_liquidity,
    task_fred_series, task_fx_history, task_krx_futures, task_sector_history, task_volatility_history,
)
from .toss import task_toss_market_flows, task_toss_radar_universe, task_toss_stock_flows
from .us_breadth import task_us_breadth
from .us_calendar import task_us_calendar
from .us_consensus import task_us_calendar_consensus

logger = logging.getLogger(__name__)


# ==============================================================================
# 태스크 목록 및 실행
# ==============================================================================
ALL_TASKS: tuple[Task, ...] = (
    Task("scraper_markets", "fast", task_scraper_markets, "TradingView/Yahoo 참고 시세", yahoo=True),
    Task("macro_collected", "fast", task_macro_collected, "매크로 카드 전 지표", yahoo=True),
    Task("radar_rankings", "fast", task_radar_rankings, "국내 수급 랭킹 (이력 누적)"),
    Task("fred_series", "slow", task_fred_series, "FRED 금리/신용 시계열 (이력 누적)"),
    Task("fed_liquidity", "slow", task_fed_liquidity, "연준 순유동성 (이력 누적)"),
    Task("krx_futures", "slow", task_krx_futures, "KRX 선물/미결제약정 (이력 누적)"),
    Task("sector_history", "slow", task_sector_history, "섹터·자산군 ETF 종가", yahoo=True),
    Task("fx_history", "slow", task_fx_history, "환율·달러인덱스 일별 종가", yahoo=True),
    Task("equity_history", "slow", task_equity_history, "13F 매핑 종목 일별 종가", yahoo=True),
    Task("paper_quotes", "slow", task_paper_quotes, "모의 매매 유니버스 최근 3개월 일봉 (장부 관측치)", yahoo=True),
    # 관측치 바로 뒤 — 같은 Yahoo 래치를 나눠 써서, 1분봉이 429를 받아도 그 회차 장부 관측치는 이미 받은 뒤입니다(명세 2026-10-30 §12-2).
    Task("paper_bars_us", "slow", task_paper_bars_us, "Claude 계좌2 시각 지정 체결·실행 감사 — 대기·최근 주문 종목의 메뉴 창 1분봉 (Yahoo)", yahoo=True),
    # 속도군 session(5분) — 장중 확인(MINUTE) 날 확인 시각 −15~+30분에만 외부를 부르고, 그 밖의 회차는 호출 없이 EmptyResult(명세 2026-10-30 §12-1).
    Task("paper_watch_us", "session", task_paper_watch_us, "Claude 계좌2 장중 확인 — MINUTE 확인 날 감시 종목 1분봉 (확인 시각 −15~+30분에만, Yahoo)", yahoo=True),
    Task("paper_watch_kr", "session", task_paper_watch_kr, "한국 Claude 계좌2 장중 확인 — 확인 날 감시 종목 1분봉 (확인 시각 뒤 한 번, 토스)"),
    # 장중 스탑 감시(ADR 0032) — 설정 stopWatch.mode·kr.stopWatch.mode가 SHADOW·ON이고 정규장일 때만 외부를 부르고(미국은 slow 군이 Yahoo를 쓰는
    # 동안 쉼), 그 밖은 호출 0회. 미국·한국 세션이 겹치지 않아 한 회차에 실제로 부르는 쪽은 하나입니다.
    Task("paper_stopwatch_us", "session", task_paper_stopwatch_us, "장중 스탑 감시 — 미국 모의 계좌 보유 종목 1분봉 (정규장 5분마다, 설정이 켜졌을 때만, Yahoo spark)", yahoo=True),
    Task("paper_stopwatch_kr", "session", task_paper_stopwatch_kr, "한국 장중 스탑 감시 — 한국 모의 계좌 보유 종목 1분봉·전일 종가 (정규장 5분마다, 설정이 켜졌을 때만, 토스)"),
    Task("paper_live_us", "live", task_paper_live_us, "장중 평가 — 미국 보유 종목 최신 1분봉 (화면이 볼 때만, 표시 전용)", yahoo=True),
    Task("paper_live_kr", "live", task_paper_live_kr, "장중 평가 — 한국 보유 종목 최신 1분봉 (화면이 볼 때만, 표시 전용)"),
    Task("us_calendar", "slow", task_us_calendar, "미국 발표·실적 일정 — FRED 릴리스·FOMC 상수·yfinance 실적일 (모의 매매 Claude 계좌 패킷)", yahoo=True),
    Task("us_calendar_consensus", "slow", task_us_calendar_consensus, "미국 지표 컨센서스 — Nasdaq 경제 캘린더, 동부 하루 1회·저장만 (패킷은 calendar.consensus를 켠 뒤)"),
    # 속도군 flex(탄력 주기 — ADR 0040): 1분 틱이 때가 된 피드가 있는 태스크만 부르고, 한 실행은 때가 된 피드만 조건부 요청으로 받습니다.
    Task("news_headlines", "flex", task_news_headlines,
         "사건 뉴스 RSS 헤드라인 — 인베스팅닷컴·연준·BLS·SEC, 피드마다 탄력 주기·조건부 요청, 7일 보관 (모의 매매 Claude 계좌 패킷)", due=news_due),
    Task("kr_news_headlines", "flex", task_kr_news_headlines,
         "한국 사건 뉴스 RSS 헤드라인 — 한국은행·재정경제부·국가데이터처·연합뉴스 마켓+, 피드마다 탄력 주기·조건부 요청, 7일 보관 (한국 Claude 계좌 패킷)",
         due=kr_news_due),
    # BLS 공식 발표치(ADR 0040 '단계 2 앞당김') — 동부 평일 08:30·10:00 발표 2~4분 뒤, 시리즈 11개를 한 요청으로. 저장만(패킷·화면 불변).
    Task("us_bls_actuals", "flex", task_us_bls_actuals,
         "미국 경제지표 BLS 공식 발표치 — CPI·고용·실업률·시급·PPI·JOLTS, 동부 평일 08:30·10:00 발표 직후 (저장만, Nasdaq 실제치와 대조)",
         due=bls_due),
    # 발표 직후 실제치(ADR 0040 단계 2) — 오늘(동부) 패킷 발표 시각 + 2~4분에 Nasdaq 오늘 줄만 다시(없으면 + 15~25분), 하루 8회까지.
    Task("us_consensus_release", "flex", task_us_consensus_release,
         "미국 지표 실제치 발표 직후 — Nasdaq 오늘 줄만 발표 시각 + 2~4분에 다시 받음(패킷 발표만, 하루 8회까지), 운영 서버면 TradingView 캘린더 일정도 당김",
         due=release_due),
    # 정보 검색의 새 피드 묶음(ADR 0041 결정 8) — 보도자료·경제지 RSS 12개, 사건 뉴스와 같은 flex 방식(로컬에서도 돎). 모의 매매 패킷은 읽지 않습니다.
    Task("search_feeds", "flex", task_search_feeds,
         "정보 검색 보도자료·경제지 RSS — 연준·ECB·영란은행·Bloomberg·MarketWatch·CNBC·Benzinga·Seeking Alpha·BBC·Economist·Nikkei Asia, "
         "피드마다 탄력 주기·조건부 요청, 90일 보관 (정보 검색 화면 — 모의 매매 패킷은 읽지 않음)",
         due=search_feeds_due),
    # 보안 공지(ADR 0046) — 보호나라 보안공지 목록 1쪽(메우는 중이면 메우기 쪽도) + 상세 최대 12건(요청 사이 3~6초), 사건 뉴스와 같은 flex 방식
    # (공용 세션·로컬에서도 돎). KST 6시간 구간마다 무작위 한 번 — 하루 최대 4번.
    Task("kisa_security_notices", "flex", task_kisa_security_notices,
         "보안 공지 — KISA 보호나라 보안공지 목록·상세(제품별 영향받는 버전 표), KST 6시간 구간마다 무작위 한 번(하루 최대 4번) (운영자 화면 '보안 공지')",
         due=security_due),
    Task("volatility_history", "slow", task_volatility_history, "VIX·MOVE 변동성 시계열", yahoo=True),
    # 세션마다 한 번 받는 새 시장 자료 둘(ADR 0061) — slow에 두고 태스크 안에서 때를 가립니다(us_calendar_consensus와 같은 방식). 때가 아니거나 이미 받은
    # 회차는 Idle(외부 호출 0회). 운영자 화면만 읽고 모의 매매 패킷·AI 입력은 읽지 않습니다.
    Task("us_breadth", "slow", task_us_breadth, "S&P 500 시장 폭 — 20·50·200일선 위 종목 비율 (TradingView, 세션마다 한 번·이력 누적, 운영자 화면 전용)"),
    Task("fed_funds_futures", "slow", task_fed_funds_futures,
         "연방기금선물 13개월 — 달마다의 평균 실효금리 100 − 종가, 지금 목표 범위·EFFR (Yahoo·FRED, 세션마다 한 번, 운영자 화면 전용)", yahoo=True),
    Task("cot_history", "slow", task_cot_history, "CFTC COT (주 1회 발표)"),
    Task("daum_futures_trend", "slow", task_daum_futures_trend, "Daum 선물 투자주체별 수급"),
    Task("fsc_prices", "slow", task_fsc_prices, "국내 공식 일별 시세 (금융위)"),
    # 주식시세 바로 뒤 — 같은 slow 바퀴에서 한국 확정가(주식 → ETF)가 토스 태스크보다 먼저 들어옵니다(v2 2단계 명세 §4-9).
    Task("fsc_etf_prices", "slow", task_fsc_etf_prices, "국내 ETF 공식 일별 시세 (금융위 증권상품시세)"),
    Task("toss_market_flows", "slow", task_toss_market_flows, "코스피·코스닥 투자자별 매매대금 (토스증권)"),
    Task("toss_stock_flows", "slow", task_toss_stock_flows, "레이더 종목 투자자별 매매동향 (토스증권)"),
    Task("toss_radar_universe", "slow", task_toss_radar_universe, "레이더 폴백 — 거래대금 상위 100종목 투자자 매매 (토스증권)"),
    # 한국 책(v2 2단계 B4) — 금융위·토스 태스크 뒤(명세 §4-9 순서). 유니버스는 외부 호출 0회(금융위 저장본으로 계산).
    Task("kr_paper_universe", "slow", task_kr_paper_universe, "한국 계좌 유니버스 — 금융위 최신 기준일 코스피 시총 상위 100 보통주 (외부 호출 없음)"),
    # 관측치 바로 앞 — 장부는 새 관측치(paper.kr.quotes)가 들어올 때만 처리하므로, 그 밤 처리 때 목표 세션 1분봉이 이미 있게(단계 2a).
    Task("kr_paper_timed", "slow", task_kr_paper_timed, "한국 Claude 계좌2 시각 지정 체결 — 매시·종가 대기 주문 종목의 목표 세션 1분봉 (토스, 세션 15:40 뒤)"),
    Task("kr_paper_quotes", "slow", task_kr_paper_quotes, "한국 계좌 관측치 — 수집 범위 토스 일봉 최근 5봉·1분봉 개장 봉 (KR 거래일 20:30 뒤 하루 1회)"),
    Task("kr_paper_flows", "slow", task_kr_paper_flows, "한국 계좌 종목별 수급 — 수집 범위 토스 투자자별 매매동향 (KR 거래일 20:30 뒤 하루 1회)"),
    Task("sec_13f", "weekly", task_sec_13f, "SEC 13F 기관 포트폴리오 (분기 공시)"),
    Task("sec_13f_track_record", "weekly", task_sec_13f_track_record, "13F 트랙레코드 후보 27곳 30분기 (모의 매매)"),
    Task("sec_fundamentals", "weekly", task_sec_fundamentals, "미국 종목 재무 SEC XBRL (모의 매매 Claude 계좌 패킷, 실행당 200 CIK)"),
    Task("earnings_surprise", "weekly", task_earnings_surprise, "어닝 서프라이즈 — yfinance 최근 4분기 EPS 실제치·컨센서스, 지우지 않고 누적 (모의 매매 Claude 계좌 패킷, 실행당 100종목)", yahoo=True),
    Task("kr_holidays", "weekly", task_kr_holidays, "한국 공휴일 (천문연 특일정보)"),
    Task("kr_calendar", "weekly", task_kr_calendar, "한국 거시 일정 — 금통위 상수·주요 발표 상수, 외부 호출 없음 (한국 Claude 계좌 패킷)"),
    Task("dart_fundamentals", "weekly", task_dart_fundamentals, "국내 종목 재무 (DART 사업보고서)"),
    Task("paper_price_history", "weekly", task_paper_price_history, "모의 매매 유니버스 10년 일별 종가 (이력 누적)", yahoo=True),
    Task("kr_paper_price_history", "weekly", task_kr_paper_price_history, "한국 계좌 종가 이력 — 수집 범위 토스 수정주가 1년 메우기·기준 바뀜 다시 받기"),
    Task("run_log_retention", "weekly", task_run_log_retention, "수집 실행 기록 정리 (보존 기간이 지난 것만)"),
    # 속도군 polite(비주기) — 차단 통과 수집 계층(ADR 0026). 주기로 돌지 않고 때가 된 태스크만 실행하며, 기동 직후에는 받지 않습니다.
    Task("econ_calendar_tradingview", "polite", task_econ_calendar_tradingview, "경제 캘린더 — TradingView 미국·한국 지표 일정·예상치·중요도 (3~6시간에 한 번, 운영자 화면 전용)"),
    # 정보 수집(ADR 0035) — 운영자 화면 '정보 수집'이 읽고, 블로그·waedge 글의 제목·앞부분은 Claude 패킷 11c_reading에도 실림(ADR 0036).
    # 운영 서버(POLITE_FETCH_ENABLED)에서만 돕니다.
    *(Task(blog.task, "polite", blog_task(blog),
           f"정보 수집 — {blog.label} RSS·본문 ({blog.minutes[0] // 60}~{blog.minutes[1] // 60}시간에 한 번, 운영자 화면 + 제목·앞부분은 Claude 패킷 11c_reading)")
      for blog in BLOGS),
    Task("info_waedge_brief", "polite", task_info_waedge_brief, "정보 수집 — waedge 시장 글·본문 (1~3시간에 한 번, 운영자 화면 + 제목·앞부분은 Claude 패킷 11c_reading)"),
    Task("info_waedge_people", "polite", task_info_waedge_people, "정보 수집 — waedge 거장 견해·글 (8~16시간에 한 번, 운영자 화면 + 제목·앞부분은 Claude 패킷 11c_reading)"),
    Task("info_waedge_blogs", "polite", task_info_waedge_blogs, "정보 수집 — waedge 해외 블로그 한국어 제목 (4~8시간에 한 번, 운영자 화면 + 제목·앞부분은 Claude 패킷 11c_reading)"),
    Task("info_wire_financialjuice", "polite", task_info_wire_financialjuice, "정보 수집 — Financial Juice 속보 RSS 제목·링크·시각 (25~70분에 한 번, 운영자 화면 전용)"),
    Task("info_naver_flows", "polite", task_info_naver_flows, "정보 수집 — 네이버 투자자별 매매동향·외국인·기관 매매상위 (정규장 40~90분·장 밖 3~6시간, 운영자 화면 전용)"),
    Task("info_krx_daily", "polite", task_info_krx_daily, "정보 수집 — KRX 정보데이터시스템(로그인) 투자자별 순매수 상위·시장 합계·외국인 보유·공매도 (거래일 18:30 뒤 하루 한 번, 레이더·정보 수집 화면)"),
    # 정보 검색의 관심 대상(ADR 0041 결정 9) — 등록된 대상마다 3~8시간에 한 번, 저장본 대조 + 구글·Bing 뉴스(호스트 하루 예산). 서버에서만.
    Task("search_watch", "polite", task_search_watch,
         "정보 검색 관심 대상 — 대상마다 3~8시간에 한 번 저장본 대조·구글·Bing 뉴스 RSS "
         f"(20~40분에 한 번 깨어 {WATCH_PER_WAKE}곳까지, 정보 검색 화면)"),
)

TASKS_BY_NAME = {task.name: task for task in ALL_TASKS}


