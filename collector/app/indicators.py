"""
app/indicators.py
수집 대상 정의 (구버전 config.py의 지표 매핑 부분).

[구버전과 달라진 점 — 의도한 개선]
구버전은 지표 이름에 표시용 마크다운을 섞어 넣었습니다.

    "달러 인덱스 (DXY) :gray[[실시간]]": "DX-Y.NYB"

그래서 화면에 쓰려면 정규식으로 태그를 벗겨야 했고, 중첩 대괄호 때문에
차트 목록에 "달러 인덱스 (DXY) ]" 처럼 닫는 괄호가 남는 버그가 있었습니다
(구버전 services/macro_service.py clean_tag_ui의 주석 참고).

또 국채 보정은 **표시 이름 문자열**을 키로 삼았습니다(BOND_SCRAPER_KEY_MAP).
이름을 한 글자만 고쳐도 보정이 조용히 끊깁니다.

여기서는 지표마다 변하지 않는 `key`를 두고, 표시 이름과 지연(delay)을
필드로 분리합니다. 화면은 태그를 벗길 필요가 없고, 보정은 key로 연결됩니다.
"""
from __future__ import annotations

# ==============================================================================
# 1. 거시경제 매크로 지표 카테고리
# ==============================================================================
# delay: Yahoo가 밝힌 이 티커의 시세 지연(분, 응답의 exchangeDataDelayedBy — 2026-10-19 확인). 화면 배지 문구
#        ("실시간"·"10분 지연")는 delay_label이 이 값으로 만듭니다. 예전에는 배지 문구를 손으로 적어 실제와
#        달랐습니다(QA-137) — DXY(ICE 선물, 10분)를 '실시간', 코스피·닛케이(20분)와 S&P 500·나스닥 100 지수(지연
#        없음)를 '15분 지연'으로 표기. 카테고리 부제는 수집할 때 종목 배지를 요약합니다(macro_cards.summarize_notes).
# market: 이 값이 거래되는 시장(거래 시간표 id). 화면이 "개장/마감" 배지를 계산합니다
#         (frontend/src/lib/marketSessions.ts — id와 거래 시간·출처가 거기 있습니다).
#         개장 여부는 "보는 시각"에 따라 바뀌므로 수집 시점에 계산해 저장하지 않습니다.
MACRO_CATEGORIES = [
    {
        "id": "fx",
        "title": "💵 통화 및 환율",
        "items": [
            {"key": "dxy", "market": "fx", "name": "달러 인덱스 (DXY)", "ticker": "DX-Y.NYB", "delay": 10,
             "unit": "pt"},
            {"key": "usdkrw", "market": "fx", "name": "원/달러 (USD/KRW)", "ticker": "KRW=X", "delay": 0,
             "unit": "원"},
            {"key": "usdjpy", "market": "fx", "name": "달러/엔 (USD/JPY)", "ticker": "JPY=X", "delay": 0,
             "unit": "엔"},
            {"key": "jpykrw", "market": "fx", "name": "엔/원 100엔당 (JPY/KRW)", "ticker": "JPYKRW=X",
             "delay": 0, "unit": "원"},
        ],
    },
    {
        # 카드는 보정 단계(macro_cards.apply_bond_override)가 TradingView 수익률로 바꿉니다. 아래 delay는 보정이
        # 실패해 Yahoo 원본이 남을 때의 지연입니다(ZT=F는 선물 가격이라 그때 '수집 실패').
        "id": "ust",
        "title": "🏛️ 미국 국채 수익률",
        "items": [
            {"key": "us02y", "market": "ust", "name": "미국채 2년물 수익률(%)", "ticker": "ZT=F", "delay": 10},
            {"key": "us10y", "market": "ust", "name": "미국채 10년물 수익률(%)", "ticker": "^TNX", "delay": 15},
            {"key": "us30y", "market": "ust", "name": "미국채 30년물 수익률(%)", "ticker": "^TYX", "delay": 15},
        ],
    },
    {
        "id": "commodity",
        "title": "🛢️ 원자재",
        "items": [
            {"key": "wti", "market": "cme", "name": "WTI 원유 ($)", "ticker": "CL=F", "delay": 10},
            {"key": "brent", "market": "ice_brent", "name": "브렌트유 ($)", "ticker": "BZ=F", "delay": 10},
            {"key": "gold", "market": "cme", "name": "금 선물 ($)", "ticker": "GC=F", "delay": 10},
        ],
    },
    {
        "id": "us_equity",
        "title": "🇺🇸 미국 주가지수 및 선물",
        "items": [
            {"key": "sp500", "market": "nyse", "name": "S&P 500", "ticker": "^GSPC", "delay": 0},
            {"key": "sp500_fut", "market": "cme", "name": "S&P 500 선물 (ES)", "ticker": "ES=F", "delay": 10},
            {"key": "ndx", "market": "nyse", "name": "나스닥 100", "ticker": "^NDX", "delay": 0},
            {"key": "ndx_fut", "market": "cme", "name": "나스닥 선물 (NQ)", "ticker": "NQ=F", "delay": 10},
        ],
    },
    {
        "id": "asia_equity",
        "title": "🌏 아시아 주요 주가지수",
        "items": [
            {"key": "kospi", "market": "krx", "name": "코스피 (KOSPI)", "ticker": "^KS11", "delay": 20},
            {"key": "nikkei", "market": "tse", "name": "닛케이 225 (Nikkei)", "ticker": "^N225", "delay": 20},
            {"key": "shanghai", "market": "sse", "name": "상하이 종합 (SSE)", "ticker": "000001.SS", "delay": 15},
            {"key": "hsi", "market": "hkex", "name": "항셍 지수 (HSI)", "ticker": "^HSI", "delay": 15},
        ],
    },
]

# 같은 종목의 TradingView 실시간 시세로 먼저 채울 카드 → 참고 시세(services/scraper.py SCRAPER_MARKETS)의 key.
# 2026-10-19 공개 응답의 update_mode가 "streaming"(실시간)인 것만 둡니다(QA-138). 실시간 값을 못 받으면 Yahoo 카드가
# 그대로 남고 배지는 그 지연입니다(macro_cards.apply_realtime_quotes).
# 넣지 않은 것과 이유 — 원/달러·달러/엔·S&P 500·나스닥 100 지수는 Yahoo가 이미 실시간. 상하이 종합(TradingView도 15분),
# CME·NYMEX·COMEX 선물(TradingView도 10분)은 실시간 공개 시세가 없습니다. 금 현물(OANDA:XAUUSD)·원유 CFD는 실시간이지만
# 선물과 다른 상품이라 넣지 않습니다.
REALTIME_QUOTES = {
    "dxy": "dxy",              # TVC:DXY      (Yahoo DX-Y.NYB 10분 지연)
    "jpykrw": "jpykrw",        # FX_IDC:JPYKRW (Yahoo JPYKRW=X는 지연은 없지만 호가가 드물어 마지막 분봉이 몇 분씩 지남)
    "kospi": "kospi",          # KRX:KOSPI    (Yahoo ^KS11 20분 지연, 분봉이 장 마감 30분 전에 끊김)
    "nikkei": "nikkei",        # TVC:NI225    (Yahoo ^N225 20분 지연)
    "hsi": "hang_seng",        # TVC:HSI      (Yahoo ^HSI 15분 지연)
}

# 한 카테고리 안에서 종목마다 지연이 다를 때의 부제. 하나로 뭉뚱그려 적으면 어느 카드에도 맞지 않는 말이 됩니다.
MIXED_DELAY_NOTE = "종목마다 다름 — 카드 배지 참고"


def delay_label(minutes: int | None) -> str | None:
    """지연(분) → 화면 배지 문구. 모르면 None(배지 없음) — 모르는 지연을 '실시간'으로 적지 않습니다."""
    if minutes is None:
        return None
    return "실시간" if minutes == 0 else f"{minutes}분 지연"


# 야간선물/해외 지수선물 스크래핑 결과가 주입되는 카테고리
SCRAPED_INJECT_CATEGORY = "asia_equity"

# 주입할 선물 카드. key는 services/scraper.py SCRAPER_MARKETS의 key입니다.
# fallback: 선물 조회가 실패했을 때 대신 보여 줄 같은 거래소의 지수. 이름에 "(선물 대체)",
#           배지에 "선물 조회 실패"를 적어 지수 값임을 숨기지 않습니다.
#
# 코스피200 야간선물 — 예전 이름의 "(CME 연계)"는 뺐습니다. 2025-06-09부터 KRX가
# 야간 파생상품 시장(18:00~06:00)을 직접 운영합니다(Korea Times 2025-06-09 보도).
SCRAPED_FUTURES = (
    {"key": "kospi200_night", "name": "코스피200 야간선물", "market": "krx_futures"},
    {"key": "nikkei_fut", "name": "닛케이225 선물", "market": "ose_futures",
     "fallback": {"key": "nikkei", "name": "닛케이225 지수 (선물 대체)",
                  "market": "tse"}},
    {"key": "hsi_fut", "name": "항셍 선물", "market": "hkex_futures",
     "fallback": {"key": "hang_seng", "name": "항셍 지수 (선물 대체)",
                  "market": "hkex"}},
)

# ==============================================================================
# 1-1. 환율 비교 차트 (여러 계열 겹쳐 보기)
# ==============================================================================
# 위 fx 카테고리와 **같은 티커**를 씁니다. 차트만 따로 티커를 고르면 카드의
# 최근값과 차트의 끝값이 어긋나고, 보는 사람은 둘 중 무엇이 맞는지 알 수
# 없습니다. 목록을 복사하지 않고 그때그때 꺼내 오는 이유입니다.
FX_HISTORY_PERIOD = "5y"


def fx_history_specs() -> list[dict]:
    """환율 비교 차트가 쓸 계열 정의 (매크로 카드 fx 카테고리 그대로)."""
    for category in MACRO_CATEGORIES:
        if category["id"] == "fx":
            return [dict(item) for item in category["items"]]
    return []


# TradingView Scanner 수익률로 덮어쓸 지표.
# ZT=F는 2년 국채 **선물 가격**(~100pt)이라 "수익률(%)" 라벨과 단위가 맞지
# 않습니다. Scanner의 실제 수익률로 수집 시점에 한 번 보정해, 화면·AI 텍스트·
# 스프레드 계산이 모두 같은 값을 보게 합니다.
BOND_SCANNER_KEYS = ("us02y", "us10y", "us30y")

# 이 가운데 yfinance 원본이 **선물 가격**이라 보정 없이는 수익률로 쓸 수 없는 키.
# 보정에 실패하면 카드를 '수집 실패'로 둡니다 — 101.5(가격)를 101.5%(수익률)로
# 보여 주는 것보다 낫습니다. 10년·30년의 원본(^TNX·^TYX)은 이미 수익률입니다.
BOND_PRICE_ONLY_KEYS = ("us02y",)

# 보정 실패 시 전일 종가를 채워 줄 FRED 공식 일별 확정치.
BOND_FRED_FALLBACK = {
    "us02y": "DGS2",
    "us10y": "DGS10",
    "us30y": "DGS30",
}


# ==============================================================================
# 2. SEC 13F 주요 기관
# ==============================================================================
INSTITUTIONS = [
    {"key": "nps", "name": "🇰🇷 국민연금 (National Pension Service)", "cik": "0001608046",
     "desc": "글로벌 자산배분 및 미국 대형 우량주 중심 장기 투자"},
    {"key": "norges", "name": "🇳🇴 노르웨이 국부펀드 (Norges Bank / GPFG)", "cik": "0001374170",
     "desc": "세계 최대 규모의 글로벌 국부펀드, 인덱스형 거인"},
    {"key": "cppib", "name": "🇨🇦 캐나다 연금투자위원회 (CPPIB)", "cik": "0001283718",
     "desc": "캐나다 연금을 운용하는 대형 연기금, 글로벌 자산배분 중심"},
    {"key": "apg", "name": "🇳🇱 네덜란드 연금자산운용 (APG Asset Management)", "cik": "0001434819",
     "desc": "네덜란드 최대 연기금 자산운용사, 글로벌 분산투자"},
    {"key": "pif", "name": "🇸🇦 사우디 국부펀드 (Public Investment Fund - PIF)", "cik": "0001767640",
     "desc": "대규모 글로벌 전략적 투자, 공격적 성장 베팅"},
    {"key": "blackrock", "name": "🇺🇸 블랙록 (BlackRock)", "cik": "0002012383",
     "desc": "세계 최대 자산운용사, 광범위한 글로벌 자산군"},
    # 그룹은 2026-03-31 분기부터 13F-NT(신고 위임)만 내고, 보유는 자회사 둘이 나눠 신고합니다(2026-10-20 EDGAR 확인 —
    # 둘의 합 $6.90조가 그룹의 2025-12-31 공시와 같음). 그룹 이후 분기는 둘을 증권별로 합칩니다(QA-140,
    # services/sec13f.merge_filers). 저장 이름은 그룹 CIK 그대로라 백엔드·화면은 바뀌지 않습니다.
    {"key": "vanguard", "name": "🇺🇸 뱅가드 (Vanguard Group)", "cik": "0000102909",
     "merge_ciks": ("0002100119", "0002100121"),   # Vanguard Capital Management · Vanguard Portfolio Management
     "desc": "글로벌 인덱스 펀드의 거두, 시장 전체를 아우르는 포트폴리오 (2026년부터 자회사 둘의 공시 합산)"},
    {"key": "berkshire", "name": "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", "cik": "0001067983",
     "desc": "가치투자 포트폴리오, 핵심 우량주 집중"},
    {"key": "duquesne", "name": "🇺🇸 듀케인 패밀리 오피스 (Duquesne Family Office)", "cik": "0001536411",
     "desc": "스탠리 드러켄밀러, 테크 트렌드 포착형 매크로 운용"},
    {"key": "fisher", "name": "🇺🇸 피셔 자산운용 (Fisher Asset Management)", "cik": "0000850529",
     "desc": "켄 피셔의 글로벌 성장주·빅테크 중심 탑다운 롱온리 전략"},
    {"key": "bridgewater", "name": "🇺🇸 브리지워터 어소시에이츠 (Bridgewater)", "cik": "0001350694",
     "desc": "레이 달리오 설립, 올웨더 및 글로벌 매크로 헤지펀드"},
    {"key": "scion", "name": "🇺🇸 사이언 자산운용 (Scion Asset Management)", "cik": "0001649339",
     "desc": "마이클 버리의 역발상 딥밸류 및 숏/롱 전략"},
]


# ==============================================================================
# 2-1. 모의 매매 — 트랙레코드 후보 기관 (명세 R8·D21, 설계 §4-0 ①)
# ==============================================================================
# 액티브·롱 편향 운용사 27곳. CIK는 2026-10-24 단계 0에서 EDGAR 회사 검색 + submissions JSON으로 하나씩 확인했습니다
# (docs/specs/2026-10-24-paper-trading-step0.md 표 A). 인덱스·준인덱스(뱅가드·블랙록·노르웨이·국민연금 등)와 퀀트·멀티전략·
# 마켓메이커(시타델·르네상스 등)는 13F 롱 보유가 실체를 왜곡해 넣지 않습니다.
#
# predecessors — 같은 운용 주체가 CIK를 바꿔 신고하는 경우의 옛 CIK. 옛 CIK의 마지막 보고 분기까지 + 지금 CIK의 그 뒤 분기를
# 잇습니다(services/sec13f.chain_predecessors). 겹치는 분기는 옛 CIK — 퍼싱 스퀘어 Inc.(PSI)는 2025-06-30~2026-03-31에
# 자기 몫(하워드 휴스 지분)만 신고했고, 펀드 전체는 PSCM이 신고했습니다.
#
# 이 목록 자체가 "오늘 살아 있고 이름이 알려진 운용사"라 생존 편향이 있습니다(명세 §6-6). 사이언은 2025-09-30 분기가
# 마지막 공시라 재선정일마다 "최신 분기 공시 없음"으로 빠집니다(R5) — 목록에는 남겨 사유를 보입니다.
TRACK_RECORD_FILERS: tuple[dict, ...] = (
    # ── 가치·집중 ──
    {"cik": "0001067983", "name": "버크셔 해서웨이 (Berkshire Hathaway)", "style": "가치·집중"},
    {"cik": "0001061768", "name": "바우포스트 (Baupost Group)", "style": "가치·집중"},
    {"cik": "0002026053", "name": "퍼싱 스퀘어 (Pershing Square)", "style": "가치·집중",
     "predecessors": ("0001336528",)},   # Pershing Square Capital Management, L.P. — 2026-03-31 분기까지
    {"cik": "0001040273", "name": "서드 포인트 (Third Point)", "style": "가치·집중"},
    {"cik": "0001489933", "name": "그린라이트 캐피털 (Greenlight Capital / DME)", "style": "가치·집중",
     "predecessors": ("0001079114",)},   # Greenlight Capital Inc — 2023-12-31 분기까지, 이후 DME Capital Management
    {"cik": "0001656456", "name": "아팔루사 (Appaloosa)", "style": "가치·집중"},
    {"cik": "0001112520", "name": "에이커 캐피털 (Akre Capital)", "style": "가치·집중"},
    {"cik": "0001720792", "name": "루안 커니프 (Ruane Cunniff · Sequoia)", "style": "가치·집중"},
    {"cik": "0000200217", "name": "닷지 앤 콕스 (Dodge & Cox)", "style": "가치·집중"},
    {"cik": "0001036325", "name": "데이비스 (Davis Selected Advisers)", "style": "가치·집중"},
    {"cik": "0001096343", "name": "마켈 (Markel Group)", "style": "가치·집중"},
    {"cik": "0001709323", "name": "히말라야 캐피털 (Himalaya Capital)", "style": "가치·집중"},
    {"cik": "0000860643", "name": "가드너 루소 앤 퀸 (Gardner Russo & Quinn)", "style": "가치·집중"},
    {"cik": "0001649339", "name": "사이언 (Scion Asset Management)", "style": "가치·집중"},
    # ── 성장·테크 ──
    {"cik": "0001167483", "name": "타이거 글로벌 (Tiger Global)", "style": "성장·테크"},
    {"cik": "0001061165", "name": "론 파인 (Lone Pine Capital)", "style": "성장·테크"},
    {"cik": "0001103804", "name": "바이킹 글로벌 (Viking Global)", "style": "성장·테크"},
    {"cik": "0001135730", "name": "코투 (Coatue Management)", "style": "성장·테크"},
    {"cik": "0001541617", "name": "알티미터 (Altimeter Capital)", "style": "성장·테크"},
    {"cik": "0001747057", "name": "D1 캐피털 (D1 Capital Partners)", "style": "성장·테크"},
    {"cik": "0000934639", "name": "매버릭 (Maverick Capital)", "style": "성장·테크"},
    {"cik": "0001088875", "name": "베일리 기퍼드 (Baillie Gifford)", "style": "성장·테크"},
    {"cik": "0001536411", "name": "듀케인 패밀리 오피스 (Duquesne Family Office)", "style": "성장·테크"},
    {"cik": "0000850529", "name": "피셔 자산운용 (Fisher Asset Management)", "style": "성장·테크"},
    # ── 매크로 (13F는 주식 롱만 보임) ──
    {"cik": "0001350694", "name": "브리지워터 (Bridgewater Associates)", "style": "매크로"},
    {"cik": "0001029160", "name": "소로스 (Soros Fund Management)", "style": "매크로"},
    {"cik": "0000923093", "name": "튜더 (Tudor Investment)", "style": "매크로"},
)


# ==============================================================================
# 3. S&P 500 11개 섹터 ETF
# ==============================================================================
SECTOR_ETFS = {
    "XLK": {"name": "정보기술 (Technology)", "type": "공격 / 성장"},
    "XLC": {"name": "통신서비스 (Communication)", "type": "공격 / 성장"},
    "XLY": {"name": "임의소비재 (Consumer Discretionary)", "type": "경기민감 / 성장"},
    "XLI": {"name": "산업재 (Industrials)", "type": "경기민감 / 가치"},
    "XLF": {"name": "금융 (Financials)", "type": "경기민감 / 가치"},
    "XLB": {"name": "소재 (Materials)", "type": "경기민감 / 원자재"},
    "XLE": {"name": "에너지 (Energy)", "type": "경기민감 / 원자재"},
    "XLV": {"name": "헬스케어 (Health Care)", "type": "방어주"},
    "XLP": {"name": "필수소비재 (Consumer Staples)", "type": "방어주"},
    "XLU": {"name": "유틸리티 (Utilities)", "type": "방어주 / 배당"},
    "XLRE": {"name": "부동산 (Real Estate)", "type": "방어주 / 금리민감"},
}


# ==============================================================================
# 4. 글로벌 자산군 ETF
# ==============================================================================
ASSET_CLASS_ETFS = {
    "SPY": {"name": "미국 대형주 (S&P 500)", "category": "주식"},
    "QQQ": {"name": "미국 기술주 (Nasdaq 100)", "category": "주식"},
    "IWM": {"name": "미국 중소형주 (Russell 2000)", "category": "주식"},
    "EEM": {"name": "신흥국 주식 (Emerging Markets)", "category": "주식"},
    "TLT": {"name": "미국 20년+ 장기국채", "category": "채권"},
    "IEF": {"name": "미국 7-10년 중기국채", "category": "채권"},
    "SHY": {"name": "미국 1-3년 단기국채", "category": "채권"},
    "GLD": {"name": "금 (Gold)", "category": "원자재"},
    "USO": {"name": "원유 (WTI Crude Oil)", "category": "원자재"},
    "DBA": {"name": "농산물 (Agriculture)", "category": "원자재"},
    "UUP": {"name": "미국 달러 인덱스 ETF", "category": "통화"},
}


# ==============================================================================
# 5. 로테이션 모멘텀 대상
# ==============================================================================
ROTATION_SECTORS = {
    "정보기술": "XLK", "금융": "XLF", "헬스케어": "XLV", "임의소비재": "XLY",
    "산업재": "XLI", "통신서비스": "XLC", "에너지": "XLE", "필수소비재": "XLP",
    "부동산": "XLRE", "유틸리티": "XLU", "소재": "XLB",
}

ROTATION_ASSET_CLASSES = {
    "미국 주식": "SPY", "글로벌 주식": "ACWI", "미국 장기국채": "TLT",
    "미국 중기국채": "IEF", "하이일드채권": "HYG", "금": "GLD",
    "원유": "USO", "달러": "UUP", "원자재 종합": "DBC",
}


def all_rotation_tickers() -> tuple[str, ...]:
    """섹터·자산군 화면이 쓰는 전체 티커 (중복 제거, 정렬)."""
    return tuple(sorted(set(
        list(SECTOR_ETFS)
        + list(ASSET_CLASS_ETFS)
        + list(ROTATION_SECTORS.values())
        + list(ROTATION_ASSET_CLASSES.values())
        + ["SPY"]
    )))


# ==============================================================================
# 5-1. 모의 알고리즘 매매 (운영자 전용 기능)
# ==============================================================================
# 모의 매매 유니버스의 ETF(명세 D8): 섹터 11 + 현금성·헷지 6 + 벤치마크 2
# 위 로테이션 목록을 그대로 쓰지 않는 이유: 그 목록은 화면 구성을 따라 바뀌고(IWM·EEM·USO·DBA·ACWI·HYG …), 화면을
# 고칠 때 모의 매매의 매매 대상이 조용히 따라 바뀌면 안 됩니다. 여기는 명세 D8이 정한 것만 둡니다.
# SPY·QQQ는 13F 매핑표에도 있지만 벤치마크 책(SPY 100%, SPY 60·SHY 40)이 매핑표와 무관하게 늘 받도록 여기 둡니다.
PAPER_ETFS: tuple[str, ...] = ("XLK", "XLC", "XLY", "XLI", "XLF", "XLV", "XLP", "XLE", "XLB", "XLU", "XLRE",
                               "SHY", "UUP", "GLD", "DBC", "TLT", "IEF", "SPY", "QQQ")


# ==============================================================================
# 6. CFTC COT 자산
# ==============================================================================
COT_ASSETS = {
    "S&P 500 E-Mini": {"code": "13874A", "category": "주식"},
    "NASDAQ 100 E-Mini": {"code": "209742", "category": "주식"},
    "미국 국채 10년물": {"code": "043602", "category": "채권"},
    "달러 인덱스": {"code": "098662", "category": "통화"},
    "WTI 원유": {"code": "067651", "category": "원자재"},
    "금": {"code": "088691", "category": "원자재"},
}

COT_YEARS = 3
# 저장본이 덮는 주 수 — 행 수가 아닙니다(주 2회 발표). 백엔드 CotService.WEEKS와 같아야 합니다.
COT_WEEKS = int(COT_YEARS * 52 + 10)


# ==============================================================================
# 7. FRED 시리즈
# ==============================================================================
# 화면이 직접 쓰는 기본 시리즈
FRED_BASE_SERIES = (
    "DGS2", "DGS10", "DGS30", "DGS3MO",
    "BAMLH0A0HYM2",   # 하이일드 OAS
    "STLFSI4",        # 세인트루이스 연준 금융스트레스
    "CPF3M",          # 3M 금융 CP
)

# 심화 지표. 30Y-3M은 FRED에 시리즈가 없어 DGS30 − DGS3MO로 백엔드가 계산합니다.
FRED_ADVANCED_SERIES = (
    "T10Y3M",       # 장단기 금리차 10Y-3M — 뉴욕 연준 침체확률 모델의 스프레드
    "DFII10",       # 10년 실질금리 (TIPS)
    "T10YIE",       # 10년 기대인플레이션 (BEI)
    "BAMLC0A0CM",   # 투자등급(IG) 회사채 스프레드
    "NFCI",         # 시카고 연준 금융상황지수
)

FRED_ALL_SERIES = FRED_BASE_SERIES + FRED_ADVANCED_SERIES

# 연준 순유동성 구성 시리즈
LIQUIDITY_SERIES = ("WALCL", "WTREGEN", "RRPONTSYD")
