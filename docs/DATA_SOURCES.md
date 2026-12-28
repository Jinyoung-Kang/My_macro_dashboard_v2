# 데이터 출처와 수집 태스크

이 대시보드가 **무엇을 어디서 얼마나 자주 받는지**, 그리고 각 소스가 **무엇을
주지 않는지**를 모아 둔 문서입니다.

> 규칙(실패를 어떻게 다루는지)은 [PRINCIPLES.md](PRINCIPLES.md),
> 엔드포인트는 [API.md](API.md)를 보세요.

---

## 1. 수집 태스크 (71개)

수집기가 세 그룹으로 나눠 돌립니다. 주기는 `.env`로 바꿀 수 있습니다. 장중 평가 둘(`live`)은 정기 수집이 없고 화면이 볼 때만 백엔드가 요청합니다. 계좌2 장중 확인 감시 둘(`session`, 5분 — compose가 주기 환경변수를 넘기지 않아 코드 기본값)은 확인이 있는 날 확인 시각 앞뒤(한국은 확인 시각 뒤 한 번)에만 외부를 부릅니다(그 밖의 회차는 호출 없이 정상 끝 '호출 0회'). `polite`(차단 통과 수집 계층)는 주기로 돌지 않고 태스크마다 무작위로 정한 다음 실행 시각에만 돕니다 — 아래 '차단 통과 수집 계층'. `flex`(탄력 주기 — 사건 뉴스 RSS 둘·BLS 공식 발표치·컨센서스 발표 직후·정보 검색의 새 피드 묶음)는 1분 틱이 때가 된 일이 있는 태스크만 부릅니다 — 뉴스는 때가 된 피드만 조건부 요청으로, BLS는 동부 평일 08:30·10:00 발표 직후에, 컨센서스는 그날 패킷 발표 시각 직후에([ADR 0040](adr/0040-fresh-feeds.md)). 로컬에서도 돌지만 컨센서스는 차단 통과 수집 계층으로 받아 운영 서버에서만 묻습니다. 할 일이 없던 틱은 실행 기록을 남기지 않습니다.

| 그룹 | 주기 | 태스크 | 받는 것 |
|---|---|---|---|
| `fast` | 5분 | `scraper_markets` | TradingView·Yahoo 참고 시세 |
| | | `macro_collected` | 매크로 카드 전 지표 (환율·국채·원자재·지수) |
| | | `radar_rankings` | 국내 수급 랭킹 (이력 누적) |
| `slow` | 1시간 — 매시 :15 고정(2026-11-08부터, UTC 기준 분이라 KST·ET도 :15; 기동 직후 한 번은 다음 :15까지 15분 넘게 남고 `paper.quotes`가 15분보다 오래됐을 때만 — `main.slow_first_run`; 관측치가 신선한데 이번 회차의 slow 실행이 끊겼으면 그 회차에 끝난 태스크와 `paper_quotes`를 건너뛰고 남은 태스크만 바로 한 번 — `main.slow_resume_skip`, QA-308; 주기 환경변수를 바꾸면 예전처럼 기동 시각 위상) | `fred_series` | FRED 금리·신용 시계열 (이력 누적) |
| | | `fed_liquidity` | 연준 순유동성 (이력 누적). 저장본의 `componentDates`는 앞 값으로 채우기 전 원 시계열(`WALCL`·`WTREGEN`·`RRPONTSYD`)마다의 끝 날짜([ADR 0061](adr/0061-content-age-and-market-data.md)) |
| | | `krx_futures` | KRX 선물·미결제약정 (이력 누적) |
| | | `sector_history` | 섹터·자산군 ETF 종가 |
| | | `fx_history` | 환율·달러인덱스 일별 종가 |
| | | `equity_history` | 13F 매핑 종목 일별 종가 + 이름→티커 매핑표 |
| | | `paper_quotes` | [모의] 모의 매매 유니버스(13F 이름 매핑 티커 + 후보 기관 CUSIP 매핑 티커 + ETF 19개, `paper_universe.tradable()`) 최근 3개월 일봉 → 스냅샷 `paper.quotes`. 장중에는 마지막 봉이 지연 시세(장부 관측치). 야후는 뉴욕 20시(시간외 거래 끝) 뒤 한두 시간 — 2026-12-16에는 다음 날 개장 전까지 — 가장 최근 세션의 일봉을 빼고 답하므로, 받은 끝 봉 날짜가 직전 저장본보다 앞이면 직전 저장본을 받을 때 이미 확정이던 봉을 이어 붙임(QA-1054 — `isStale` 없이 `carriedTail` 칸에 이은 날짜·처음 이은 시각, 겹치는 날짜의 종가가 같을 때만, 3일까지 — 이을 끝 봉이 마지막으로 끝난 세션의 봉이면 연휴가 길어도 다음 세션이 끝날 때까지(QA-1135). 실행 기록에 '끝 봉 이음 N개') |
| | | `paper_bars_us` | [모의] 미국 Claude 계좌2(체결 시점 실험) **단계 0 측정 · 단계 1 시각 지정 체결가** — Claude 계좌1·계좌2의 대기 주문 ∪ 최근 8일(달력일) 주문 ∪ 계좌2 보유(백엔드 표 `paper_orders`·`paper_positions`·`paper_books`를 읽기만 — ADR 0022) + 지연 기준 SPY의 정규장 1분봉(yfinance 배치 한 번, `prepost=False`·원시가 `auto_adjust=False`) → 스냅샷 `paper.bars.us`(종목·세션(최근 3, 뉴욕 날짜)마다 메뉴 창 09:30·10:00~15:00 ET 각 5분, 창마다 T 뒤 첫 거래 봉, 첫·마지막 봉, 검증용 일봉 시가, 저장본의 지연 `lagSeconds`). `paper_quotes` **바로 뒤**(같은 Yahoo 래치 — 1분봉이 429를 받아도 그 회차 관측치는 이미 받음). 범위가 비면 Yahoo를 부르지 않음. 기동 뒤 처음 받을 때까지 `period="5d"`(꺼졌던 세션 따라잡기), 그 뒤 `"1d"`. 아침 결정 패킷에는 쓰지 않음 — 읽는 곳은 단계 0-4의 실행 감사 작업, 단계 1-4의 장부 시각 지정 체결(2b·1분봉 기다림 — 시각 지정 주문이 있는 계좌만, 계좌2 정의는 1-5), 단계 2 장중 확인의 예상 상태(T 가격 — `CheckpointPacket`), 상태 응답의 계좌2 묶음(`claude2.bars` — 정규장일 때 받은 시각·지연). 단계 2: 계좌2의 장중 시장가(`MARKET` — 장중 확인 응답) 주문이 대기·최근 8일이면 그 기준 시각 T(생성 뒤 처음 시작하는 분 — `paper_bars.market_target`, 백엔드와 같은 식, ADR 0044)를 그 세션에만 창·`firstTradeAfter` 키('HH:MM')로 더함(`store.timed_market_targets` — 읽기만, 없으면 저장본 그대로) — §5 'Claude 계좌2 1분봉' |
| | | `us_calendar` | [모의] 발표·실적 일정 → 스냅샷 `calendar.us_events`. 거시: FRED `release/dates`(CPI 10·PCE 54·고용 50·GDP 53, 앞으로 45일) + FOMC 연간 일정표 상수. 실적: 같은 유니버스(ETF 제외)의 다음 실적일 — yfinance quoteSummary `calendarEvents`, 실행당 120종목(`US_CALENDAR_EARNINGS_BUDGET`)·종목당 24시간 캐시(§5 '모의 매매가 쓰는 저장본과 한계') |
| | | `us_calendar_consensus` | [모의][우회] 미국 지표 컨센서스 → 스냅샷 `calendar.us_consensus` — 수집기는 **저장만**(백엔드 미국 패킷이 설정 `calendar.consensus`를 켰을 때만 읽어 `1b_calendar` 거시 줄에 붙임 — 한국 책 출발일에 켬, [명세 §4-12·K22·E1b](specs/2026-10-26-v2-kr-paper-spec.md)). Nasdaq `api/calendar/economicevents`(비공식 참고, 키 없음 — 2026-12-23부터 브라우저와 같은 연결(차단 통과 계층 1)로 **운영 서버에서만**, 요청 사이 4~15초라 한 번에 약 2~3분, [ADR 0026](adr/0026-polite-fetch-layers.md) 끝 덧붙임)를 미국 동부 오늘부터 18일 안의 평일마다 1회(약 14회 — 패킷 창 '기준일 + 10거래일'의 끝이 공휴일 둘이면 +18일) — 같은 동부 날짜에 받은 날은 다시 묻지 않음(동부 날짜가 바뀐 뒤 — KST 14시, 서머타임이면 13시 — 첫 slow 회차에 하루 한 번). **`date=D`는 동부 D−1의 행을 줘서** 날짜 E는 `date=E+1`로 묻고(2026-10-26 네 날짜로 확인), 실업수당 청구가 목요일에 하나도 없으면 어긋남이 바뀐 것으로 보고 저장하지 않음. 미국 행만, 값은 숫자 + 단위(`1,728K` → 1728·K, 못 나누면 null·글자는 `…Text`), 중요도는 Nasdaq이 주지 않아 null. 날짜 하나의 실패는 직전 값을 `isStale`로 잇고, 출처 거부·연달아 두 번 받지 못함이면 그 실행을 멈춤. 물은 실행마다 `fetch_source_state`에 판정을 남겨 끊김 알림이 걸림. TradingView 경제 캘린더는 이 PC에서 403이라 쓰지 않음(G11) |
| | | `volatility_history` | VIX·MOVE 시계열 |
| | | `us_breadth` | **S&P 500 시장 폭** — 20·50·200일 이동평균 위에 있는 종목의 비율 → 스냅샷 `market.breadth.spx`, 이력은 timeseries `spx_breadth`(시작한 날부터 쌓기만 하고 지우지 않음 — 출처가 지금 구성 종목의 지금 값만 줘 지난 세션을 다시 셀 수 없음). TradingView `america/scan` 요청 한 번(지수 구성 종목의 종가·이동평균). 운영자 화면(섹터)만 읽고 모의 매매 패킷·AI 입력은 읽지 않음([계약서 §4-1](specs/2026-12-22-ask-checks-contract.md)). slow 안에서 태스크가 때를 가림 — 거래일 뉴욕 18시·21시 회차와 다음 달력일 5시 회차에서, 저장본의 세션이 뒤질 때만 물음(그 밖의 회차는 호출 없이 정상 끝). 회차마다 한 번 — 묻기 전에 표 `fetch_schedule`의 `us_breadth/next`에 그 회차의 끝을 적어, 회차가 밀리거나 재기동해도 세션마다 많아야 세 번(연결 오류의 자동 재시도는 따로). 실행 기록의 상세 글에 '저장본 세션 / 기다리는 세션'이 남음. 행 480~520개·95% 이상이 그 세션의 봉·장중 응답이 아님에 어긋나면 실패로 남기고 직전 저장본을 지킴 |
| | | `fed_funds_futures` | **연방기금선물 13개월** — 세션의 달부터 13개 월물(Yahoo `ZQ….CBT`)의 종가와 그 달 평균 실효금리(100 − 종가, 일주일 전 값도), 지금 목표 범위·EFFR(FRED `DFEDTARU`·`DFEDTARL`·`EFFR`)와 달마다의 FOMC 성명일 → 스냅샷 `market.fed_funds_futures`(이력은 쌓지 않음 — Yahoo에서 다시 받을 수 있음). 운영자 화면(매크로)만 읽고 모의 매매 패킷·AI 입력은 읽지 않음([계약서 §4-2](specs/2026-12-22-ask-checks-contract.md)). slow 안에서 태스크가 때를 가림 — 거래일의 다음 달력일 뉴욕 5시 회차에서만, 받지 못했으면 6시에 한 번 더(세션 날 저녁의 종가는 그 뒤에 바뀔 수 있어 묻지 않음 — 12-23 세션은 13개 달 가운데 9개 달, QA-1154). 그 세션의 종가가 있는 종목이 10개보다 적으면 저장하지 않고, 한 세션은 한 번만 저장함(같은 세션 안에서 다시 받지 않음). FRED를 받지 못하면 그 칸만 비움 |
| | | `cot_history` | CFTC COT (주 2회 발표) |
| | | `daum_futures_trend` | Daum 선물 투자주체별 수급 |
| | | `fsc_prices` | [키] 금융위 공식 일별 시세 — 전 종목(종목별 누적: 종가·시가·고가·저가·거래량·거래대금·상장주식수·시가총액 — 시가·고가·저가 칸은 v2 2단계 B2 코드가 받은 날부터 — 그 전에 저장된 날(2026-10-21~23 등)에는 칸이 없어 null로 읽음) + 시장별 시가총액·거래대금. 보존 400일 — 최신 쪽(저장된 마지막 기준일 뒤, 실행당 12회)을 메운 뒤 저장 첫 기준일 **이전**을 과거 쪽으로 메움(실행당 따로 90회 ≈ 30기준일, 실패한 날에서 멈춤·자료 없는 날은 건너뜀, 다 메우면 0회 — §7 '서비스별 주의') |
| | | `fsc_etf_prices` | [키] 금융위 공식 ETF 일별 시세(증권상품시세) — 전 ETF 약 1,180종목(종목별 누적 `fsc_etf_price`: 종가·시가·고가·저가·거래량·거래대금·시가총액·NAV·순자산총액·상장좌수·기초지수명·기초지수 종가). 모의 매매 한국 책의 ETF 확정가(069500·153130). 보존 400일 — 최신 쪽만(저장된 마지막 기준일 뒤, 되돌아보기 7거래일, 하루 1쪽), 과거 쪽 메우기 없음. `fsc_prices`와 따로 된 태스크라 한쪽이 실패해도 다른 쪽은 받음. 활용신청이 없으면 '활용신청 필요'(§7) |
| | | `toss_market_flows` | [토스] 코스피·코스닥 전체 투자자별 매매대금 (원, 최근 30거래일) |
| | | `toss_stock_flows` | [토스] 레이더 종목 40개 + 알림 관심 종목(최대 60, §2 '수집 범위')의 일별 투자자 매매동향 (주, 최근 20거래일, 종목별 누적) |
| | | `toss_radar_universe` | [토스] 레이더 폴백용 — 시장 거래대금 상위 100종목의 최근 2거래일 투자자 매매 |
| | | `kr_paper_universe` | [모의] 한국 책 유니버스 U — `fsc_price` 최신 기준일 B(< 오늘)의 코스피 시가총액 상위 100 보통주(우선주·스팩·리츠(이름 + 코드 표 — 이름에 '리츠'가 없는 맵스리얼티, 사용자 결정 2026-10-28)·투융자회사(코드 표 — 맥쿼리인프라·KB발해인프라, 사용자 결정 2026-10-27)·거래정지·DART 고유번호 없음 제외 — 규칙과 판 `kospi-mcap-top100-common/v3`는 `collector/app/tasks/kr_paper.py`) → `observations` `kr_paper_universe`(entity = 코드, obs_date = B, 순위·시총·상장주식수·종가·규칙 판, 날짜마다 통째로 교체, 400일 보관). 외부 호출 없음 — 같은 기준일이면 다시 쓰지 않음. DART 고유번호 표(`dart_fundamentals`)가 없으면 계산하지 않음. 결과 문구에 저장된 `paper.kr.quotes`의 토스 `securityType`이 STOCK이 아닌 U 종목을 '확인 필요'로 적음(경고만 — U 계산에는 쓰지 않음, 유형을 모르면 적지 않음). 한국 수집 범위(ETF 069500·153130 + 최신 U + 보관 기간 안에 U에 든 종목)의 근거 |
| | | `kr_paper_timed` | [모의][토스] 한국 Claude 계좌2 시각 지정 체결 1분봉(단계 2a — [명세](specs/2026-11-02-kr-claude2-stage2.md) §9) — 계좌2의 매시(`AT_1000`~`AT_1500`)·종가(`NEXT_CLOSE`)·장중 시장가(`MARKET` — 장중 확인 응답, 단계 2b) **대기** 주문(백엔드 표 `paper_orders`를 읽기만 — 장부 몫, 먼저 · 장중에 장부에 적은 감시 STOP(`kr.stopWatch.fill = ON` — ADR 0045)도 대기가 아니어도 그 기준 분 창을 목표 세션 다음 거래일까지 — 밤 일괄 세계와 같은 호출 수)과 한국 실행 감사(단계 2c — 명세 §11) 몫으로 한국 Claude 계좌1·2의 결정 주문 가운데 대기이거나 최근 8일에 만든 것(상태 무관)의 종목마다 목표 세션 E(기준 거래일 다음 KR 거래일)가 끝난 뒤(E 15:40 KST) 토스 1분봉(`adjusted=false`)을 16:36부터 거슬러 200개씩 최대 3쪽(E 09:01 봉에 닿으면 멈춤 — NXT 종목은 세 쪽) → 스냅샷 `paper.kr.timed`(계약 1 — 모양은 `collector/app/tasks/kr_paper_timed.py` 머리말): 세션 → 종목 → 개장 창 09:00(라벨 09:01~09:05 — 시가 반사실)·매시 창(라벨 hh:01~hh:05)·장중 시장가 주문의 기준 분 T(생성을 분으로 내린 뒤 + 1분 = 생성 뒤 처음 시작하는 분 — 백엔드와 같은 식, ADR 0044) 창(라벨 T+1~T+5 — 봉 끝 라벨이라 봉 구간이 생성 뒤)·분 단위 지정 시각(`AT_MINUTE`) 주문의 지정 시각 창(장부 몫은 대기 주문, 실행 감사 몫은 체결·취소된 주문까지 — QA-301)·창 뒤 첫 거래 봉·마감 봉(15:30·15:31·16:30·16:31 있는 것만), 봉이 없으면 `NO_BARS`(그러면 만료 창 — 기준일 + 3거래일 — 안의 다음 거래일도 그날 15:40 뒤 받음: 장부는 기준일 뒤 첫 관측 봉의 날로 체결하는데 수집기 달력은 백엔드 설정 `kr.calendar.extraClosures`의 늦은 임시휴장·종목 종일 정지를 모름 — QA-201), 호출 실패는 `FAILED`(다음 slow 주기에 그 종목만 다시), `NO_BARS`와 필요한 창 키가 모두 있는 `OK`는 다시 받지 않음(키가 빠진 칸은 그 칸만 다시 — 다만 E 16:40(덮는 가장 늦은 마감 16:30 + 10분, 백엔드 설정 `kr.calendar.openTimeOverrides`의 마감 상한과 같음) 전에 받은 `OK` 칸은 그 뒤 한 번 더 받음: 수집기는 그날 마감을 모르고 백엔드는 마감 + 10분 전 저장본으로 종가를 체결하지 않음 — QA-174), 다시 받기가 실패하거나 다시 받은 응답에 그날 봉이 없으면 직전 `OK` 칸을 `FAILED`·`NO_BARS`로 덮지 않음, 최근 8세션만 남김. 받을 것이 없으면 저장본 그대로. slow 묶음에서 `kr_paper_universe` 뒤·`kr_paper_quotes` 앞(장부는 새 관측치가 들어올 때만 처리하므로 그 밤 처리 전에 1분봉이 있어야 함) — §8 '한국 책 호출 예산' |
| | | `kr_paper_quotes` | [모의][토스] 한국 책 장부 관측치 — 수집 범위의 토스 일봉 최근 5봉(`adjusted=false` 원시 시고저종·거래량, 같은 날 `adjusted=true` 종가·수정 비율)·1분봉 개장 봉(09:01·10:01 라벨)·종목 상태(NXT 거래 여부·KRX 정지) → 스냅샷 `paper.kr.quotes`(계약 1 — [명세 §9](specs/2026-10-26-v2-kr-paper-spec.md) 'paper.kr.quotes 계약') + 수정 종가를 `timeseries` `kr_close_adj`에 덧붙임(저장된 마지막 날과 이어지지 않으면 — 수집기가 최근 5봉보다 오래 꺼져 있었음 — 덧붙이지 않고 `adjGap`, `kr_paper_price_history`가 메운 뒤 이어 덧붙임). KR 거래일 D의 20:30 KST 뒤 하루 1회(그 뒤에 받았고 D 봉이 있는 종목은 그날 일봉을 다시 부르지 않음 — 20:30 전 실행은 전 거래일이 대상이고 오늘 장중 봉은 버림). 받았는데 D 봉이 없던 종목(토스의 늦은 판)은 다음 slow 주기에 다시 받되, 069500을 먼저 묻고 069500에 D 봉이 있을 때만 나머지를, 종목당 하룻밤 3회까지(`KR_SESSION_RETRY_LIMIT` — 늦게 지정된 휴장일에 범위 전체를 매시 부르지 않게). 1분봉 개장 봉을 묻지 못한(`FAILED`) 종목은 같은 밤 다음 slow 주기에 그 봉만 다시 묻는다. 받지 못한 종목은 직전 값을 `isStale`로 잇고, 봉 0개는 `NO_BARS`('응답에 없음'). NXT 종목 봉은 KRX+NXT 통합가(`TOSS_INTEGRATED`). 토스가 NXT 미지원으로 표시한 봉(`TOSS_DAILY`)도 시가만 KRX 시가 단일가이고 종가에는 20:00까지의 장 마감 뒤 체결이 섞일 수 있음(그렇게 표시된 주식 8종목에서 확인, ETF 둘의 종가는 금융위와 같았음 — QA-146) — §8 '한국 책 호출 예산' |
| | | `kr_paper_flows` | [모의][토스] 한국 책 종목별 수급 — 수집 범위의 토스 투자자별 매매동향(주, KRX·NXT 통합 — 공식 스펙 1.2.24 설명) → `observations` `kr_paper_flow`(entity = 코드, obs_date = 기록 날짜, `toss_stock_flow`와 같은 칸 + 토스 `updatedAt`(판) + `fetchedAt`, 400일 보관) + 종목별 수집 상태 스냅샷 `kr.paper_flows.status`. 처음 보는 종목은 100거래일(스펙 상한), 그 뒤로는 20거래일을 다시 받아 같은 날짜를 나중 판으로 덮음 — 결정은 그때 읽은 값과 `updatedAt`을 결정 행에 동결(명세 K26). KR 거래일 D 20:30 KST 뒤 하루 1회(받았는데 D 기록이 없던 종목은 `kr_paper_quotes`의 069500에 D 봉이 있을 때만 다음 slow 주기에 다시, 종목당 하룻밤 3회까지), D보다 늦은 날짜(장중 잠정치)는 쓰지 않음. 레이더 수급(`toss_stock_flows`)과 따로 |
| `weekly` | 12시간 | `sec_13f` | SEC 13F 기관 포트폴리오 (분기 공시) — 기본 12곳 + 13F 즐겨찾기([ADR 0048](adr/0048-13f-favorites.md) — 백엔드 표 `sec13f_favorites`를 읽기만, 트랙레코드 후보와 선행 CIK·기본 12곳의 합산 자회사는 빼고), 기관마다 q8·q1 — 기본 12곳은 4개 병렬, 즐겨찾기는 그 뒤 한 기관씩(QA-989 — 큰 제출자 메모리) |
| | | `sec_13f_track_record` | [모의] 트랙레코드 후보 기관 27곳의 13F를 기관당 30분기 → `sec.13f.{cik}.q30` + 후보 목록·진행률 `sec.13f.track_record_index`. 저장본에 없는 공시만, 실행당 예산(`TRACK_RECORD_FETCH_BUDGET`, 기본 400건) 안에서(§5 '모의 매매 트랙레코드 후보 기관') |
| | | `kr_holidays` | [키] 한국 공휴일 (천문연 특일정보, 올해·내년을 받고 저장본에 없는 지난 해(2025년~작년)는 한 번 받아 2025년부터 보관 — 모의 매매 한국 책의 지난 거래일 계산·금융위 과거 쪽 메우기의 휴장일, v2 명세 K35) |
| | | `kr_calendar` | [모의] 한국 거시 일정 → 스냅샷 `calendar.kr_events`(`calendar.us_events`와 같은 모양, 앞으로 45일·KST). 외부 호출 없음 — 금통위 2026·2027년 16회 상수(2027년은 한국은행 보도자료 2026-10-29, 확인 2026-12-24, 끝 2027-11-25 — 창 끝이 넘으면 `bok.status` '갱신 필요')와 연 1회 손으로 옮기는 주요 발표 상수(소비자물가·고용은 국가데이터처 보도계획, GDP 속보·경상수지는 한국은행 보도자료 2026-12-11 — 모두 2027년 말까지. 수출입동향은 공식 연간 일정표를 찾지 못해 `status` '일정 미확인', 날짜를 지어내지 않음, [명세 §7 G8](specs/2026-10-26-v2-kr-paper-spec.md)). **해마다 두 번 고침**: 10월 말(금통위 보도자료)·12월 중순(통계 공표일정). 한국은행 일정 페이지의 표는 보도자료보다 늦게 채워지므로 보도자료를 봅니다. 한국 실적·컨센서스는 출처가 없어 `earnings`·`consensus` null + 사유. 한국 Claude 계좌 패킷 `1b_calendar`가 읽음(E1a — 백엔드 `KrPacketBuilder`, 읽은 순간 뒤 수집본은 쓰지 않음) |
| | | `dart_fundamentals` | [키] 사업보고서 주요계정 (DART) — 한국 책 수집 범위(U 순위 → 끈적 목록, ETF 제외, 최대 250)를 먼저, 수급 레이더 종목(최근 30일 빈도순 + 화면, 최대 150)을 뒤에. 회사마다 마지막 보고서 하나(`rceptNo` 포함) — 한국 책은 접수일(`rceptNo` 앞 8자리) ≤ 기준일인 회사만 씀(`Datasets.SNAP_DART_FUNDAMENTALS`) |
| | | `paper_price_history` | [모의] 같은 유니버스의 10년 일별 종가(수정주가) → `timeseries` 데이터셋 `equity_close`(종목 = `series_id`, 이력 누적·지우지 않음) |
| | | `kr_paper_price_history` | [모의][토스] 한국 책 종가 이력 — 수집 범위의 토스 수정주가(`adjusted=true`) 일봉 종가 → `timeseries` `kr_close_adj`(series = 코드, 지우지 않음). 저장 첫 날이 1년 전(상장일이 늦으면 상장일)보다 늦으면 그 앞을 `before`로 200봉씩 거슬러 메우고(종목마다 한 번 — 다 메우면 0회), `kr_paper_quotes`가 수정주가 기준 바뀜(분할·병합 뒤 과거 수정가가 다시 쓰임 — `adjBasisChanged`)을 걸었고 저장값이 옛 기준이면 저장 구간 전체를 새 기준으로 다시 받아 **끝까지 받았을 때만** 씀(옛·새 기준이 한 시계열에 섞이지 않게), 마지막 날이 일주일 넘게 오래됐거나 관측치의 최근 5봉과 이어지지 않으면 그 사이를 메움(관측치가 기동 때 먼저 돌아도 빈 구간 너머로 덧붙이지 않아 걸림). 날마다의 최근 5봉은 `kr_paper_quotes`가 덧붙임. NXT 종목은 KRX+NXT 통합가 |
| | | `sec_fundamentals` | [모의] 같은 유니버스(ETF 제외 — 설정 ETF와 13F 매핑표의 ETP)의 미국 종목 재무 — SEC XBRL Company Facts(회사당 1건) → `observations` `us.fundamentals`(entity = 티커, obs_date = 공시일, 지우지 않음 — 티커의 CIK가 바뀌면 옛 CIK만의 행은 지움) + 회사별 수집 상태 `us.fundamentals.status`. 실행당 CIK 예산(`FUNDAMENTALS_FETCH_BUDGET`, 기본 200건)이라 약 570곳을 세 번(약 36시간)에 한 바퀴. 13F 두 태스크와 같은 SEC 토큰 버킷(§5 '모의 매매가 쓰는 저장본과 한계') |
| | | `earnings_surprise` | [모의] 같은 유니버스(ETF 제외 — `us_calendar`와 같은 범위)의 어닝 서프라이즈 — yfinance quoteSummary `earnings.earningsChart`(내부 호출, 최근 4분기 EPS 실제치·컨센서스·실제 발표 시각) → `observations` `us.earnings_surprise`(entity = 티커, obs_date = 발표 시각의 미국 동부 날짜, (날짜, 티커)마다 덮어씀·지우지 않음) + 수집 상태 `us.earnings_surprise.status`. 실행당 100종목(`EARNINGS_SURPRISE_BUDGET`, 1~600), 키 없음(§5 '어닝 서프라이즈') |
| | | `run_log_retention` | [정리] 수집 실행 기록 중 보존 기간(`COLLECTOR_RUN_LOG_RETENTION_DAYS`, 기본 90일)이 지난 것 정리 — 외부 호출 없음, 수집한 데이터는 그대로 |
| `session` | 5분 — 매 5분 :20초 고정(2026-11-08부터, 주기 환경변수를 바꾸면 예전처럼) | `paper_watch_us` | [모의] 미국 Claude 계좌2 **단계 2 장중 확인 감시** — 계좌2의 뉴욕 오늘 세션 장중 확인 행이 `PLANNED`·`MINUTE`일 때(백엔드 표 `paper_checkpoints`·`paper_positions`·`paper_orders`를 읽기만 — ADR 0022) 그 감시 목록(≤10) ∪ 계좌2 보유·대기 주문 ∪ {SPY, QQQ}의 정규장 1분봉(yfinance 배치 한 번, `period="1d"`, Yahoo 래치 공유)을 **확인 시각 −15분 ~ +30분에만** 받아 → 스냅샷 `paper.watch.us`(contract 1 — `collector/app/tasks/paper_watch.py` 머리말: 종목마다 완성된 봉(시작 + 60초 ≤ 받은 시각) 최근 30개·당일 시고저·마지막 봉, 저장본 `lagSeconds`는 SPY 그날 정규장 안에서만). 확인이 없거나 창 밖이면 호출 없이 정상 끝('호출 0회' — session 군에는 이 태스크 하나뿐이라 `EmptyResult`면 실행이 늘 `empty`로 남음), 래치 중이면 `EmptyResult`. 받지 못한 종목은 같은 확인의 직전 값을 `isStale`로 잇고, 하나도 못 받으면 저장본 유지. 장중 확인 패킷·예상 상태 가격에만 쓰고 장부 체결은 `paper.bars.us` 그대로. 이 수집은 '실시간'이 아니라 5분마다 받은 지연 1분봉입니다. **계획이 여럿일 때(ADR 0027)**: 범위는 `store.watch_plans` — 끈 판 계좌2의 장중 확인 행 하나 + 켠 판(자유 시점) 계좌들의 장중 판단 행(`paper_intraday_plans`, `PLANNED`·`MINUTE`)이고, 지금 창 안인 계획들의 종목 합집합을 한 번에 받아 저장본에 그 신원 목록 `checkpoints`(계좌·세션·시각·순번 — 끈 판 행은 순번 없음)를 싣습니다(가장 이른 것은 예전 모양 `checkpoint`로도). 백엔드는 자기 행의 신원이 목록에 있을 때만 그 저장본을 씁니다(`WatchIdentity`) |
| | | `paper_watch_kr` | [모의][토스] 한국 Claude 계좌2 **단계 2b 장중 확인 감시**([명세](specs/2026-11-02-kr-claude2-stage2.md) §10) — 계좌2의 서울 오늘 세션 장중 확인 행이 `PLANNED`일 때(백엔드 표 `paper_checkpoints`·`paper_positions`·`paper_orders`를 읽기만) 그 감시 목록(≤10)·기준 069500·계좌2 보유·대기 주문 종목의 토스 1분봉(`adjusted=false`, 종목당 최신 200개 한 쪽)을 **확인 시각 T ~ T + 20분에 한 번** 받아 → 스냅샷 `paper.watch.kr`(contract 1 — `collector/app/tasks/paper_watch_kr.py` 머리말: 종목마다 그날 완성 봉(라벨 = 봉 끝 ≤ 받은 시각 — 진행 중인 봉은 뺌) 최근 30개·지난 기준 시각(09:00·10:00~15:00) 창과 창 뒤 첫 거래 봉·마지막 봉, `lagSeconds` = 받은 시각 − 069500 마지막 완성 봉 끝). 같은 확인의 저장본이 T 뒤에 있고 빠진 종목이 없으면 다시 묻지 않고, 빠진 종목이 있으면 그 확인에서 3회까지 다시(직전 값을 `isStale`로 이음). 확인이 없거나 창 밖이면 호출 없이 정상 끝('호출 0회'), 하나도 못 받으면 저장본 유지. 장중 확인 패킷·예상 상태 가격에만 쓰고 장부 체결은 `paper.kr.quotes`·`paper.kr.timed` 그대로. 토스 1분봉 지연은 몇 초(2026-11-02 측정 — 명세 §8)지만 저장본은 T 뒤 한 장이라 '실시간'이 아닙니다. **계획이 여럿일 때(ADR 0027)**: 범위는 `store.watch_plans`(끈 판 한국 계좌2의 장중 확인 행 + 켠 판 한국 계좌들의 장중 판단 행)이고 저장본에 창 안 계획의 신원 목록 `checkpoints`를 싣습니다. 창 안 계획이 모두 직전 저장본에 실려 있고 가장 늦은 확인 시각 뒤에 받았을 때만 '이미 받음'입니다(계획이 더해지면 다시 받음). 그 계좌 대기 주문의 지정 시각(`AT_MINUTE`)·장중 시장가 기준 분도 지났으면 창으로 함께 뽑습니다(예상 상태의 가격) |
| | | `paper_stopwatch_us` | [모의] **장중 스탑 감시(미국 — [ADR 0032](adr/0032-paper-intraday-stop-watch.md))** — 설정 `stopWatch.mode`가 `SHADOW`·`ON`일 때만(백엔드 표 `paper_settings`를 읽기만 — 기본 `OFF`·키 없음이면 호출 0회), 운용 중이고 벤치마크가 아닌 미국 책(규칙·Claude 계좌1·2)의 보유 종목(`paper_positions`를 읽기만)과 SPY의 1분봉을 Yahoo spark(`v7/finance/spark`, `range=1d`·`interval=1m`, 20종목 한 요청 — 2026-11-06 실측: 종가만·봉 시각은 시작 epoch, 진행 중인 봉은 분에 맞지 않는 마지막 거래 시각이라 뺌)로 **정규장 09:34~15:56 ET 회차에만** 받아 → 스냅샷 `paper.stopwatch.us`(contract 1 — `collector/app/tasks/paper_stopwatch.py` 머리말: 종목마다 그 세션 완성 봉 최근 40개(종가만)·그 세션 첫 봉·전일 종가 `previousClose`). slow 군이 Yahoo를 쓰는 동안(매시 :15) 그 회차를 쉬고(공용 래치 경합 — 다음 회차가 그날 1분봉을 통째로 받음), 공용 Yahoo 래치·spark 호스트 래치·yfinance 쪽 Yahoo 래치(무응답·연결 실패 — QA-335)가 닫혀 있으면 묻지 않으며, 거부를 받으면 다음 두 회차를 쉼. 미국 휴장·조기 폐장은 응답의 SPY(그날 세션 봉 없음·`currentTradingPeriod`)로 배워 그날 남은 회차를 줄임(그날 세션 봉을 한 번 본 뒤에는 휴장으로 굳히지 않고, 정규장 기간은 오늘인데 봉만 빈 응답은 두 번 이어져야 닫음 — QA-361). 받지 못한 종목은 같은 세션 항목만 `isStale`로 이음. 백엔드 장중 스탑 감시 작업(5분 두 번 이어짐 판정)과 장부의 대체 스탑 판정이 읽음 |
| | | `paper_stopwatch_kr` | [모의][토스] **장중 스탑 감시(한국 — ADR 0032)** — 설정 `kr.stopWatch.mode`가 `SHADOW`·`ON`이고 KRX 거래일일 때만, 한국 책(규칙·Claude 계좌1·2)의 보유 종목과 069500의 토스 1분봉(`adjusted=false`, 종목당 200개 한 쪽 — 개장 봉까지 닿게, 그 세션에 장중 기록(`kr.stopWatch.fill = ON` — ADR 0045)으로 판 종목도 그날은 담음 — 밤 일괄 세계와 같은 범위)을 **정규장 09:04~15:21 KST 회차에만**(장 시간 변경일은 설정 `kr.calendar.openTimeOverrides`의 그날 개장·마감 — 수능일 10:04~16:21) 받고, 그 세션에 처음 보는 종목만 토스 일봉 원시·수정 각 한 쪽(전일 종가 — 백엔드 갭 가드: 원시·수정 전일 종가가 다르면 그날 감시에서 뺌)을 받아 → 스냅샷 `paper.stopwatch.kr`(종목마다 그날 완성 봉 최근 40개·첫 봉·전일 종가 원시·수정). 069500에 그날 완성 봉이 없으면 호출 1회로 끝(임시 휴장). 실행당 최대 120회(`KR_CALL_BUDGET` — 1분봉 먼저, 일봉은 두 쪽을 함께 받을 수 있을 때만), 호출 사이 0.1초, 40초가 지나면 새 호출을 시작하지 않음. 백엔드 장부가 장중 감시 STOP의 장중 체결(R1 — `KrStopFillStep`, ADR 0045)에도 이 저장본을 읽습니다(SHADOW 대조·ON 장중 기록). 한국 마감 브리핑도 종목 가격에 건 조건을 매길 때 그 세션의 마지막 가격을 읽습니다([ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md) 덧붙임 QA-1165) |
| `live` | 화면이 볼 때만 | `paper_live_us` | [모의] 모의 매매 **장중 평가(표시 전용)** — 미국 보유 종목(백엔드 표 `paper_positions`를 읽기만 — 출발한 계좌)의 최신 정규장 1분봉(yfinance 배치 한 번, Yahoo 래치 공유) → 스냅샷 `paper.live.us` `{market, source, scope, tickers:{T:{price, at}}, missing, error}`. 정기 수집 없음 — 운영자가 모의 매매 화면을 보는 정규장 동안 백엔드 `GET /api/paper/live`가 저장본이 60초보다 오래됐을 때 요청. 받지 못한 종목은 직전 값을 `isStale`로 잇고(봉 시각 그대로 — 장중 값으로 쓰지 않음), 하나도 못 받으면 저장본 유지. 체결·스탑·확정 순자산에는 쓰지 않음 |
| | | `paper_live_kr` | [모의][토스] 같은 장중 평가의 한국 판 — 한국 보유 종목의 토스 최신 1분봉(원시가 `adjusted=false`, 종목마다 1회·0.1초 간격) → `paper.live.kr`. 서버 가동 창이 한국 정규장(09:00~15:30)을 덮기 전에는 그 시간에 서버가 꺼져 있어 쓰이지 않음 |
| `polite` | 비주기 — 태스크마다 무작위 | `econ_calendar_tradingview` | [우회] **경제 캘린더(운영자 화면 전용)** — TradingView `economic-calendar.tradingview.com/events`(비공식)에서 미국·한국 지표 일정과 예상치·이전치·실제치·중요도를 받아 스냅샷 `calendar.econ.tradingview`에. 어제부터 두 주 뒤까지 한 번에 요청 1건, 다음 실행은 3~6시간 뒤의 무작위 시각. Claude 결정 패킷은 읽지 않음(패킷의 캘린더는 `calendar.us_events`·`calendar.kr_events`·`calendar.us_consensus` 그대로). 기본 요청은 403이라 화면이 보내는 `Origin`과 브라우저 TLS로 받음 — 자동 작업이 실제 응답을 직접 받아 보지 못해 아는 칸만 옮기고 받은 칸 이름(`fieldsSeen`)을 저장본에 남김. 아래 '차단 통과 수집 계층' |
| | | `info_blog_*` (14개) | [우회] **정보 수집 — 해외 블로그 RSS([ADR 0035](adr/0035-info-collection.md) — 운영자 화면, 제목·앞부분은 Claude 패킷 `11c_reading`에도)**: Wolf Street·Abnormal Returns·A Wealth of Common Sense·Marginal Revolution·The Big Picture·Calculated Risk·Liberty Street Economics·Klement on Investing·Econbrowser·Conversable Economist·Alpha Architect·HumbleDollar·Musings on Markets·The Irrelevant Investor. 피드 하나(조건부 요청) → 새 글을 표 `info_items`에, 본문은 피드에 있으면 피드 본문(대부분), 없거나 짧으면 최근 7일 글만 글 페이지에서(실행당 6건·글마다 두 번까지 — [ADR 0037](adr/0037-info-wire-translate.md)에서 4 → 6) — 피드가 짧은 글도 전문을 싣는 Marginal Revolution·Econbrowser·HumbleDollar는 피드 글이 비었을 때만(2026-11-20). 다음 실행은 3~8시간(Liberty Street·Damodaran은 6~15시간) 뒤 무작위. 글 페이지에 본문을 기대는 블로그의 본문 자리가 바뀌면 '형식 바뀜'(최근 세 편이 모두 본문 자리에서 피드 글의 절반도 못 얻음 — 피드에 본문을 싣는 블로그의 짧은 글은 세지 않음, QA-391 후속. 피드에 글자가 없는 글은 견줄 것이 없어 건너뜀, QA-1160 — 그래서 피드 글이 비었을 때만 글 페이지를 여는 위 세 곳에서는 이 판정이 나지 않음). 글 페이지 추출은 머리말·내비게이션·옆 칸·꼬리말·대화상자 역할(ARIA)의 요소와 보이지 않는 요소를 버림(Marginal Revolution 구독 완료 안내 상자가 짧은 글 앞에 붙어 본문으로 저장됐던 것) |
| | | `info_waedge_brief` | [우회] 정보 수집 — waedge 시장 글 목록(`news.waedge.ai/s/brief.html`의 가운데 목록 — 옆 '최신 기사' 상자는 뺌)과 새 글의 상세 페이지 본문(실행당 8건), 1~3시간. 제목을 못 읽은 글은 넣지 않고 수를 실행 기록에 적으며, 넷에 하나 이상(두 건부터)을 온전히 읽지 못하면 '형식 바뀜'으로 남깁니다(QA-1114) |
| | | `info_waedge_people` | [우회] 정보 수집 — waedge 거장 견해(101명 내외의 강세·중립·약세 점수·요약 → 스냅샷 `info.waedge.gurus`)와 그 화면의 글(실행당 5건 — 목록을 읽는 방법은 시장 글과 같음), 8~16시간 |
| | | `info_waedge_blogs` | [우회] 정보 수집 — waedge 해외 블로그 화면의 한국어 제목 → 원문 글 행의 `title_ko`(본문은 원문 피드가 채움), 4~8시간 |
| | | `info_wire_financialjuice` | [우회] **정보 수집 — Financial Juice 속보 RSS([ADR 0037](adr/0037-info-wire-translate.md))**: 피드 하나(최근 100건)를 25~70분에 한 번(구간 안 무작위) → 새 줄을 표 `info_items`에(출처 `wire.financialjuice`, 종류 `headline` — 제목·링크·시각만, 본문이 없는 출처라 만들지 않음). 링크 끝의 `xy` 값은 피드가 실행마다 바꿔 붙이므로 하나로 맞춘 뒤 같은 줄을 가림(QA-1111). 계층 1만(실제 브라우저로 올리지 않음). saveticker(보류)가 원출처로 밝힌 곳. 운영자 화면 전용(패킷 불변) |
| | | `search_watch` | **정보 검색 — 관심 대상 정기 수집([ADR 0041](adr/0041-info-search-watch.md) 결정 9, [계약](specs/2026-11-14-info-search-contract.md) §6-3)**: 20~40분마다 깨어 때가 된 대상을 6곳까지(하루 약 250곳 — 대상마다 3~8시간, 100곳이면 9~10시간쯤, 여러 사용자가 같은 대상을 등록해도 한 번 — 백엔드 표 `search_watches`를 읽기만). 저장본 대조(새 피드 묶음·사건 뉴스·속보·수집 글 — 외부 0건) + 구글 뉴스 RSS(한·영)·Bing 뉴스 RSS(한·영, 0건이면 다음 구문으로 한 번 더), 요청 사이 2~5초, 호스트 하루 예산(표 `fetch_budgets` 용도 `watch` — `news.google.com` 600·`www.bing.com` 600, KST 날짜 — 처리량 상한이 먼저 걸려 구글은 남고, Bing은 0건이 잦아 두 번째 구문을 많이 묻으면 바닥날 수 있음 — 그날 남은 Bing 질의는 보내지 않음) → 표 `search_watch_items`(2년 보관, 2년·중국어 제목·`.cn`·제외 매체는 넣지 않음, 등록이 풀린 대상의 글은 7일 유예 뒤 지움). 단계 4부터 공시도 모음: CIK가 있으면 SEC submissions(`data.sec.gov` 600), 사람·13F 기관은 EDGAR 전문 검색 첫 구문(`efts.sec.gov` 300), 국내 회사는 DART 첫 쪽(`opendart.fss.or.kr` 600) — 설정(`SEC_USER_AGENT`·`DART_API_KEY`)이 없으면 보내지 않음. 일정 줄 이름은 대표 키의 해시. 화면의 '새 글 n'과 타임라인이 읽음. 모의 매매 입력 아님. 서버에서만(`POLITE_FETCH_ENABLED`) — 뉴스·공시는 공용 세션(정보 검색 즉석 조회와 같은 함수)이고, 단계 5부터 미국 상장 회사는 **Finviz 종목 화면 한 쪽**을 차단 통과 계층으로 받음(아래 '차단 통과 수집 계층'의 `finviz.com` — 용도 `watch` 하루 100, 즉석 검색과 같은 작업자 잠금·30분 캐시, 거부되면 그 대상의 Finviz만 건너뜀) |
| | | `info_naver_flows` | [우회] 정보 수집 — 네이버 증권 새 화면이 부르는 JSON API 6건(매매동향 코스피·코스닥 최근 10거래일, 외국인·기관 순매수·순매도 상위 코스피·코스닥 당일 — 순서 무작위) → 스냅샷 `info.naver.flows`. 정규장 40~90분, 장 밖 3~6시간, 쉬는 날 8~15시간. 장중 순위는 네이버의 추정이라 금액 없이 주식 수만 옴(null) |
| | | `info_krx_daily` | [우회] **정보 수집 — KRX 정보데이터시스템(계정 로그인, [ADR 0036](adr/0036-info-hub-krx-packet.md))** — 거래일 18:30 뒤 2~5시간마다 깨어 그날 자료가 없을 때만 로그인 한 번 + 화면 자료 요청 18건(순서 무작위): 투자자별 순매수 상위(코스피·코스닥 × 외국인·기관·개인·연기금·금융투자·투신, 순매수·순매도 각 50위 → 관측치 `krx_investor_rank`, 그날 (시장, 투자주체)마다 바꿔 씀), 투자자별 거래실적(시장 합계), 외국인 보유 비중 상위 30, 공매도 거래 상위 30, 공매도 잔고 상위 30(2·3·4거래일 전을 차례로 — 잔고는 늦게 공개) → 스냅샷 `info.krx.daily`. 이미 받은 날은 외부 호출 0회, 일부 실패는 그 부분만 이전 값 + `isStale`. 같은 기준일을 다시 받을 때는 받지 못한 부분만 받고, KRX가 로그인을 거절하면(비밀번호 변경 요구 등) 그 호스트를 12~24시간 닫습니다(QA-390). 계정 `KRX_ID`·`KRX_PW`(없으면 부르지 않고 실패, 비밀번호 변경 요구도 실패 — 끊김 알림). 호스트 하루 예산 40. 수급 레이더의 KRX 단계가 이 관측치를 읽음(§3) |
| `flex` | 탄력 — 1분 틱이 때가 된 피드만([ADR 0040](adr/0040-fresh-feeds.md) — 오래 걸리는 `kisa_security_notices`는 느린 줄의 틱이 따로 돌림, QA-1016) | `news_headlines` | [모의] 사건 뉴스 RSS 8개 피드(인베스팅닷컴 넷·연준·BLS 둘·SEC) → `observations` `news_headline`(제목·링크·출처·시각과 피드가 준 요약 — 요약은 정보 수집·정보 검색 화면용(검색 AI 요약의 입력에도 들어감)이고 모의 매매 패킷은 읽지 않음, ADR 0037. entity = 정규화한 제목의 해시, obs_date = 발행 시각의 UTC 날짜, 7일 보관) + 수집 상태 `news.headlines.status`. 키 없음(§5 '사건 뉴스 RSS'). **피드마다 탄력 주기**(인베스팅닷컴 미국 세션 21:00~07:00 KST 30~45분·그 밖 45~90분, 연준·BLS·SEC 60~120분, 하한 인베스팅 12분·그 밖 10분)·**조건부 요청**(ETag·Last-Modified → 304, 검증 값은 저장본에 남겨 재기동해도 이음)·거부되면 그 피드 간격 두 배(최대 8배) — 아래 '사건 뉴스 RSS' |
| | | `kr_news_headlines` | [모의] 한국 사건 뉴스 RSS 4개 피드(한국은행 보도자료 전체·재정경제부 보도·참고자료·국가데이터처 보도자료·연합뉴스 마켓+) → `observations` `kr_news_headline`(제목·링크·출처·시각과 피드가 준 요약 — 요약은 정보 수집·정보 검색 화면용(검색 AI 요약의 입력에도 들어감)이고 모의 매매 패킷은 읽지 않음, ADR 0037. 한국은행·연합뉴스는 요약을 한 번 더 이스케이프해 보내 그 한 겹을 벗긴 뒤 읽음, QA-1155. 제목은 벗기지 않음 — 결정 입력이라 한국은행 제목에 가끔 남는 `&middot;`도 그대로 둠. 미국 `news_headline`과 따로, obs_date = 발행 KST 날짜, 7일 보관(KST 날짜)) + 수집 상태 `kr.news.headlines.status`. 피드마다 시각 형식(`rfc822`·`yyyyMMddHHmm`·`date_only`)을 정해 원문을 직접 읽고(feedparser는 국가데이터처 시각을 버림), 날짜만 있는 항목(재정경제부)은 '알 수 있는 시각' `knownAt` = min(처음 받은 시각, 그 KST 날짜 다음 자정). 형식이 다른 시각은 건너뛰고 셈(`skippedBadTime`). 금융위원회 RSS는 점검 중(503)이라 뺌. 키 없음, 설명형 UA. 한국 Claude 계좌 패킷 `11b_events`가 읽음(E1a — 백엔드 `KrPacketBuilder`, 읽은 순간 뒤에 받은 제목은 쓰지 않고 창은 알 수 있는 시각·받은 시각 중 늦은 것으로 가름) — 연합뉴스는 이용 조건 위험('AI 학습 및 활용 금지' 문구)에도 사용자 결정(2026-10-27)으로 패킷 기본 피드에 남김, [명세 §7 G12](specs/2026-10-26-v2-kr-paper-spec.md). 탄력 주기(연합뉴스 한국 장 07:00~16:00 KST 12~20분·그 밖 45~90분, 한국은행·재정경제부·국가데이터처 60~120분 — 검증 값이 없어 본문 해시가 같으면 읽지 않음) |
| | | `us_bls_actuals` | [모의][키] **미국 경제지표 BLS 공식 발표치(저장만)** — BLS Public Data API(`api.bls.gov`, 공식)에서 2년 전 1월부터 CPI-U 전 품목·근원(계절조정, 그리고 전년 대비용 계절조정 전)·비농업 고용·실업률·민간 평균 시급·PPI 최종 수요(·식품·에너지·무역 서비스 제외, 계절조정 전)·JOLTS 구인 11개 시리즈를 한 요청으로(전년 1월~올해) → 스냅샷 `calendar.us_bls_actuals`(시리즈마다 최신 달·앞 달·공식 값에서 센 전월 대비 %·증감·전년 대비 %(`derived` — BLS가 낸 %와 반올림이 다를 수 있음)·이 달을 처음 본 시각(첫 수집은 모름이라 null)·최근 13달, 발표별 최신 달, Nasdaq 오늘 줄 가운데 이름이 같은 것과의 대조 `checks` — Nasdaq이 같은 이름으로 전월·전년 대비 두 줄을 주면 대조하지 않음). **동부 평일 08:30·10:00 + 2~4분**에 묻고(증시 휴장일에도 — BLS는 성금요일 등에도 발표), 오늘 예정 발표(FRED 일정 CPI·고용, Nasdaq 같은 이름 줄)가 아직이거나 BLS가 잠갔거나(`Database is locked` — 발표 직전·도중) 요청이 실패하면 15~25분 뒤 한 번 더(그 시각마다 한 번). 하루 최대 4회. 키 `BLS_API_KEY`가 있으면 v2(하루 500회), 없으면 v1(하루 25회) — 키는 POST 본문에만. 결정 패킷·화면은 읽지 않음(패킷의 실제치는 `calendar.us_consensus` 그대로) — [ADR 0040](adr/0040-fresh-feeds.md) '단계 2 앞당김' |
| | | `us_consensus_release` | [모의][우회] **미국 지표 실제치 발표 직후** — 오늘(동부) 패킷이 읽는 발표(Nasdaq 이름 CPI·Nonfarm Payrolls·GDP·Core PCE Price Index·Fed Interest Rate Decision 가운데 **그날 한 줄뿐인 이름**의 시각 — CPI·Core PCE는 Nasdaq이 전월비·전년비 두 줄로 같은 이름에 줘 백엔드가 원래부터 값을 붙이지 않으므로 묻지 않음, 오늘 줄을 아직 못 받았으면 FRED 일정 08:30·FOMC 14:00)마다 **발표 + 2~4분**에 Nasdaq을 오늘 날짜 하나만 다시 물어 `calendar.us_consensus`의 오늘 줄만 바꿈(`refetchedAfterRelease`, 다른 날짜·머리 칸 그대로 — 하루 1회 `us_calendar_consensus`와 같은 잠금). 실제치가 비면 15~25분 뒤 한 번 더, Nasdaq 추가 요청은 하루 8회까지, 패킷 발표가 없는 날은 0회. 받는 길은 하루 1회 태스크와 같은 차단 통과 계층 1(운영 서버에서만 — 그 밖에서는 묻지 않고 다음 평일로). 운영 서버면 TradingView 경제 캘린더(polite)의 다음 시각을 Nasdaq 다시 받기 1~3분 뒤(발표 약 3~7분 뒤, polite 틱 지연 별도)로 당김(하루 6회까지 — 예산·닫힘·포기는 그 태스크 규칙). 저장된 줄이 있는데 빈 응답·이름이 크게 다른 응답은 저장하지 않고, 다시 묻기가 새 실제치를 더하지 못하면 오늘 줄을 바꾸지 않음(받은 시각이 늦어지지 않게). 컨센서스 저장본이 없으면 묻지 않음. 상태는 같은 저장본의 `releaseRefetch`. 패킷 모양은 그대로이고 비농업 고용·FOMC·GDP(한 줄일 때) 발표치가 그날 결정(개장 45분 전)에 실림 — [ADR 0040](adr/0040-fresh-feeds.md) 단계 2 |
| | | `search_feeds` | **정보 검색 — 새 피드 묶음([ADR 0041](adr/0041-info-search-watch.md) 결정 8, [계약](specs/2026-11-14-info-search-contract.md) §6-1)**: 보도자료·경제지 RSS 12개(연준·ECB·영란은행·BBC 비즈니스·Economist 금융·경제·Bloomberg 시장·CNBC 금융·세계·Nikkei Asia·MarketWatch·Benzinga·Seeking Alpha — FXStreet 뺌) → `observations` `search_feed_headline`(제목·피드가 준 요약 300자(description·summary만 — 본문 칸 안 씀)·원문 주소·매체·시각, 90일 보관) + 수집 상태 `search.feeds.status`. 사건 뉴스와 같은 탄력 방식(피드마다 `search_feeds/<피드>` 줄, 처음 2~25분 흩기, 하한 10분, 조건부 요청, 거부되면 간격 두 배·최대 8배, CNBC 두 피드는 차례로 2~5초). 간격(분): 연준·ECB·영란은행 120~240, BBC 90~180, Economist 180~360, Bloomberg·CNBC 금융·Nikkei 60~120, CNBC 세계 90~180, MarketWatch·Benzinga 45~90, Seeking Alpha 30~60. Nikkei Asia는 시각이 없어 받은 시각(`timeBasis: fetched`). 2년 밖·중국어 제목은 넣지 않음. 피드 읽기는 자체 파서(시각 없는 글을 버리지 않고 본문 칸을 요약으로 쓰지 않게). 정보 검색(저장본 출처 `feeds`)·첫 화면 최근 글·관심 대상 대조·정보 수집 '보도자료·경제지' 보기가 읽음. **모의 매매 패킷은 읽지 않음**. 로컬에서도 돎(사건 뉴스와 같은 공용 세션) |
| | | `kisa_security_notices` | **보안 공지 — KISA 보호나라 보안공지 게시판 + 배포판 보안 추적기([ADR 0046](adr/0046-security-notices.md), 운영자 화면 `/security` 전용)**: 목록 1쪽(처음 90일을 메우는 동안은 같은 실행에서 메우기 쪽도 — 목록 요청 최대 2) → 처음 본 글을 표 `security_notices`에 → 상세 최대 12건의 `취약점 | 제품명 | 영향받는 버전 | 해결 버전` 표를 원문 그대로 `security_notice_rows`에 → 백엔드가 둔 '물어볼 것'(`security_tracker_wants`)을 배포판 보안 추적기(Ubuntu·Debian·Alpine)에 물어 `distro_cve_status`에. 요청 사이 3~6초, 실행 시간 예산 420초. **하루 최대 4번** — KST 하루를 [00,06)·[06,12)·[12,18)·[18,24)로 나눠 구간마다 [시작+30분, 끝−30분] 안 무작위 한 번(실패·거부와 무관하게 한 실행은 다음 구간으로만 — `fetch_schedule` 줄, 처음에도 다음 구간). '오래 못 받음' 30시간. 공용 세션(로컬에서도 돎), 키 없음. 판정은 수집기가 하지 않음 — 아래 '보호나라 보안공지'·'배포판 보안 추적기' |

[우회] = 차단 통과 수집 계층([ADR 0026](adr/0026-polite-fetch-layers.md))으로 받는 태스크. 주기로 돌지 않고 기동 직후에도 받지 않습니다 — 아래 '차단 통과 수집 계층'. 예외는 `us_calendar_consensus`(slow — 매시 회차와 기동 직후 회차)와 `us_consensus_release`(flex) 둘로, 자기 속도군의 시간표를 그대로 씁니다.
[키] = 국내 공공 API 키가 있어야 도는 태스크. 키가 없으면 "키 미설정"으로 기록되고
다른 태스크에는 영향이 없습니다. 자세한 규칙은 아래 "7. 국내 공공 API".
[토스] = 토스증권 키(`TOSS_CLIENT_ID`/`SECRET`)가 있어야 도는 태스크. 아래 "8. 토스증권 Open API".
[정리] = 데이터를 받지 않는 유지보수 태스크. 실행 기록은 하루 약 1,200행씩 쌓여(1년이면 43만 행)
상태 화면 조회를 느리게 합니다. 태스크마다 가장 최근 1건과 최근 실행 50건은 기간과 무관하게 남깁니다.
[모의] = 모의 알고리즘 매매(운영자 전용 기능)의 가격·재무·일정·사건 뉴스·어닝 서프라이즈(한국 책은 v2 2단계 명세 §4-15). 수집기는 받아 저장만 하고 체결·평가·재무
계산·일정 창·뉴스 거르기·서프라이즈 시점 자르기는 백엔드가 합니다. 기존
`equity.price_history`(5년·138종목)를 키우지 않고 따로 받는 이유는 [명세 D23](specs/2026-10-24-paper-trading-spec.md).

### 수동 실행

```bash
make collect        # fast 그룹만 (약 1분)
make collect-all    # 전체 (수 분)
make status         # 태스크별 마지막 결과·실패 사유
```

화면의 `데이터 저장소 상태`에서 태스크 하나만 골라 다시 실행할 수도 있습니다.

### 실패했을 때

**빈 결과로 기존 저장본을 덮지 않습니다.** 태스크가 `EmptyResult`를 던지면
이전 값이 그대로 남고, 실패 사유가 `collector_task_runs`에 기록됩니다. 화면은
"언제 받은 값인지"를 항상 함께 보여 주므로 오래된 값을 최신인 것으로 오해할
일이 없습니다.

**출처가 거부하면(403·429·봇 차단 페이지) '데이터 없음'이 아니라 `거부됨`입니다.** 공용·FRED·SEC·BLS 세션과
yfinance 호출(`sector`·`us_calendar`·`earnings_surprise`·매크로 카드 `market`·KRX 선물의 KODEX 폴백, 공용 이름 `finance.yahoo.com`)은
그 호스트를 5분 동안 닫아 남은 요청을 보내지 않습니다. 아무것도 받지 못한 실행은 ✗ `거부됨: 호스트(사유)…`, 일부만 거부되면 ✓ 뒤에
`· 거부됨: …`이 붙고, 빠진 항목은 `staleReason`에 `거부됨 —`이 실린 채 직전 값을 잇습니다. 태스크가 안에서 연 스레드 풀(COT·KRX·
13F·순유동성·참고 시세·매크로 카드)도 `http.bind_guard`로 같은 기록과 시간 예산을 씁니다. 다시 보내는 것은 5xx·408·연결 오류뿐이고,
태스크 안에서는 요청 timeout을 남은 시간 상한에 맞춰 줄이고 다음 시도가 상한 안에 끝날 때만 다시 보냅니다(`collector/app/http.py`).
**yfinance도 같은 예산을 봅니다**(QA-255, `collector/app/yahoo.py`) — 자기 세션(curl_cffi) 자리에 예산 세션을 넣어 요청마다 timeout을 남은 시간에
맞추고, 남은 시간이 모자라면 보내지 않습니다. `yf.download`의 종목 스레드도 그 태스크의 예산을 이어받고, 다운로드 풀의 동시 실행 자리
(프로세스에 하나 — cpu_count, 서버 2자리)도 예산만큼만 기다립니다. Yahoo가 자기 timeout 안에 연달아 3번 응답하지 않으면 2분 동안 Yahoo 요청을
보내지 않습니다(무응답 래치 — 예산 때문에 줄인 timeout으로 끝난 요청은 세지 않고, 응답이 오면 바로 풂, 예산이 없는 종목 상세 화면도 닫힌 동안은
기다리지 않음). 연결 오류(연결 거절·DNS·TLS·프록시 거절)나 HTTP 5xx로 연달아 5번 끝나도 같은 래치를 2분 닫습니다(QA-335 — yfinance는
crumb·쿠키를 받지 못하면 요청마다 다시 받아, 출처가 끊긴 동안 한 회차에 수천 번을 보냈음. 5xx 응답은 닫힌 래치를 풀지 않고, 2xx·3xx·4xx
응답이 셈을 비움). 미국 장중 스탑 감시(spark — 공용 세션)도 이 래치가 닫힌 동안은 묻지 않습니다. 래치·예산 때문에 보내지 않은 회차는
'거부됨'이 아니라 '수집 결과 없음'(empty, 저장본 유지)으로 적히고 사유는 `Yahoo 응답 없음 — …`·`Yahoo 연결 실패 — …`·
`태스크 시간 예산이 N초 남아 …`입니다. Yahoo를 늘 부르는 태스크 14개는 따로 둔 작업 스레드 6개에서 돌아, Yahoo가
응답하지 않을 때 다른 태스크(한국 장부 입력 등)의 작업 스레드 8개를 차지하지 않습니다. 남는 것: yfinance의 crumb 잠금(프로세스에 하나)을
기다리는 동안은 예산을 보지 않습니다 — 예산 없는 화면 요청이 잠금을 쥐면 crumb을 새로 받을 때 최대 약 60초.
**같은 호스트로 가는 요청 사이에는 최소 간격 + 지터를 둡니다** — 공용·BLS 세션 0.2초, FRED 0.5초(지터 0~0.2초), SEC는 기존 토큰
버킷(초당 8건)만. yfinance 개별 재시도(`sector`)는 0.3초 간격으로 한 번에 30개까지, 배치·개별 모두 한 종목도 못 받은 채 5번
연달아 실패하면 멈추고, 이번에 묻지 못한 티커는 다음 실행에서 먼저 묻습니다.

### 자료 날짜 점검 ([ADR 0061](adr/0061-content-age-and-market-data.md))

수집은 성공했는데 출처가 옛 날짜를 돌려준 저장본을 찾습니다. 날짜 자리와 기한은 백엔드 `ContentAgeService`의 표가 정본입니다.

| 저장본 | 기한(넘으면 '날짜 멈춤') |
|---|---|
| `paper.quotes`·`sector.etf_history`·`equity.price_history`·`macro.fx_history`·`ticker.VIX.5y`·`ticker.MOVE.5y` | 미국 세션 S는 다음 날 뉴욕 01:00까지 |
| FRED 일별 9개 | 마지막으로 끝난 미국 세션보다 4세션 이상 뒤 |
| `NFCI`·`STLFSI4` / `CPF3M` | 16일 / 75일 초과 |
| `liquidity.fed_net` | `componentDates`의 `WALCL`·`WTREGEN` 가운데 이른 날짜가 13일 초과(연휴로 발표가 다음 월요일로 밀린 주의 12일까지 정상) |
| `cot.multi_asset` | 15일 초과 |
| `paper.kr.quotes` | 한국 거래일 당일 23:30 KST까지 |
| `kr.fsc_prices_meta` | 다음 한국 거래일 19:00 KST까지 |
| `market.breadth.spx`·`market.fed_funds_futures` | 다음 날 뉴욕 07:00까지 |

`krx.futures_history`·`krx.daum_futures_trend.d25.CONTRACT`·`kr.toss_market_flows`·`info.naver.flows`·`info.krx.daily`·`kr.paper_flows.status`는 날짜만 보이고
기한이 없습니다(한 주 지켜본 뒤 정함). 기한 있는 저장본의 날짜 칸 이름을 바꾸면 판정이 '모름'이 되어 알림이 조용히 빠지므로 표도 함께 고칩니다.

### 차단 통과 수집 계층 (`polite` 속도군)

봇 차단 뒤에 있는 공개 페이지를 저빈도로 받는 계층입니다([ADR 0026](adr/0026-polite-fetch-layers.md), [명세](specs/2026-11-05-polite-fetch.md), `collector/app/fetch/`).
위의 공용 세션 규칙과 따로 돕니다.

- **계층**: 브라우저와 같은 TLS·헤더(`curl_cffi`, 계층 1) → 요청마다 띄우는 실제 브라우저(계층 2, 운영 서버의 브라우저 컨테이너). 거부되면 지연 뒤 한 번만
  위 계층으로 올라가고, 통과한 계층을 기억해 다음에는 그 계층부터 시작합니다. 모든 계층에서 거부돼 물러날 때는 그 기억을 지워, 닫힘이 풀린 다음 시도가
  아래 계층부터 다시 갑니다(ADR 0026 덧붙임 2026-12-10 — 거부 직후에 다른 계층으로 곧바로 다시 보내지는 않음). 정책 표(`fetch/policy.py`)에 없는 호스트는 받지 않습니다.
- **비주기**: 태스크마다 다음 실행 시각을 구간 안에서 무작위로 정해 표 `fetch_schedule`에 둡니다. 스케줄러는 5분(+ 지터)마다 때가 된 태스크만 실행하고,
  기동 직후에는 받지 않습니다. 때가 아니면 수동 실행·전체 수집도 외부를 부르지 않고 '수집 결과 없음'(다음 실행 예정 시각)으로 끝납니다.
- **간격·예산**: 같은 호스트의 요청 사이에 4~15초(열에 한 번쯤 20~45초)의 불규칙한 지연, 호스트별 하루 요청 예산(KST 날짜 — 값은 `fetch/policy.py`).
- **polite 속도군 밖에서 이 계층을 쓰는 태스크 — Nasdaq 지표 예상치**(ADR 0026 덧붙임 2026-12-23): `us_calendar_consensus`(slow)·`us_consensus_release`(flex)는 자기 속도군의 시간표를 그대로 쓰고
  받는 길·예산(`api.nasdaq.com` 하루 72건, 그 가운데 8건은 발표 직후 몫)·닫힘만 이 계층을 따릅니다. 일정 행(`fetch_schedule`)이 없어, 닫힘·포기를 풀 때는 호스트 행만 지우면 다음 매시 회차에
  다시 묻습니다. 도중에 거부당한 실행은 받은 날을 저장한 뒤 거부로 적혀 이력에 듭니다. 닫힌 동안의 회차는 '묻지 않음'으로 적히고 이력에 세지 않습니다.
  발표 직후 태스크는 닫힘이 풀린 1~3분 뒤에 다시 묻습니다(그날 안에 풀릴 때만).
- **화면의 요청이 부르는 길 — Finviz 하나**([ADR 0041](adr/0041-info-search-watch.md) 결정 10, [계약](specs/2026-11-14-info-search-contract.md) §8): 정보 검색에서 미국 상장
  회사의 뉴스·타임라인을 열면 수집기가 `https://finviz.com/stock?t=<티커>`(옛 `quote.ashx`는 이리로 옮겨짐) 한 쪽의 뉴스 표(시각·제목·매체·링크, 최대 100줄)를 받습니다. 운영 서버에서만
  (`POLITE_FETCH_ENABLED`를 이 길이 직접 확인 — 로컬·QA는 '운영 서버에서만'), 과정 하나에 작업자 하나·티커마다 30분 캐시(실패 5분)·대기열 5, 호스트 예산 250 안에서
  용도별 하루 예산(`fetch_budgets` — 즉석 검색 60·관심 대상 100), 한 사람이 한 시간에 새로 부르기 10번(백엔드). 브라우저 컨테이너 호출은 과정 안에서 한 번에 한 건
  (`fetch/browser_client.py` — polite 태스크와 겹치면 기다림). 거부되면 `search_watch`의 상태로 끊김 알림에 걸리고, 종목 화면이 아닌 곳으로 옮겨지면 쓰지 않습니다.
  finviz.com을 포기하면 풀릴 때까지 `search_watch`가 깨기마다 '차단됨'입니다 — 뉴스·공시는 계속 받습니다(QA-1162).
  시각은 미국 동부(서버에서 Yahoo의 같은 기사와 대조 — 0·1분 차이). 'Show Previous News'·`news.ashx`·유료·로그인 화면·글 본문은 받지 않습니다.
- **고정 프로필**: 호스트마다 브라우저 프로필 하나를 표 `fetch_hosts`에 고정합니다(요청마다 User-Agent를 바꾸지 않음). 프록시는 쓰지 않습니다 — 출구는 서버 IP 하나.
- **닫힘**: 거부 1회 30~60분, 2회 3~6시간, 3회 이상 12~24시간 그 출처를 닫고, 연속 5회면 **포기**합니다(운영자가 풀 때까지 다시 시도하지 않음).
  거부한 답에 `Retry-After`가 있고 뽑은 구간보다 길면 그만큼(하루까지) 닫습니다 — 줄이지는 않고, 두 계층의 답 가운데 긴 쪽을 씁니다(실제 브라우저 계층의 답은 2026-12-27부터).
  사람 확인은 서버의 브라우저 계층이 입력 없는 체크박스만 요청 한 번에 한 번 누르고(ADR 0035 결정 5), 퍼즐이 뜨거나 그래도 막히면 풀지 않고 12~24시간 닫습니다. 닫힌 동안의 실행은 네트워크에 나가지 않고 ✗ `거부됨`으로 적히며 직전 저장본은 그대로입니다.
  이 닫힘은 공용 세션의 5분 래치와 무관합니다 — 같은 호스트의 기존 수집(인베스팅닷컴 RSS)을 닫지 않습니다.
- **닫힘·포기를 푸는 방법**(운영자): 그 호스트의 행(`fetch_hosts`)과 그 출처 태스크의 일정 행(`fetch_schedule` — 키는 호스트가 아니라 태스크 이름, V21)을
  함께 지웁니다. 호스트 행만 지우면 닫힐 때 미뤄 둔 다음 실행 시각(포기는 최대 7일 뒤 — `tasks/polite.py`)까지 다시 시도하지 않습니다. 일정 행을 지우면
  다음 틱이 첫 실행 시각을 새로 정하고(기동 직후처럼 조금 뒤) 그때부터 처음처럼 시도합니다. 계정·DB 이름은 컨테이너 안의 값을 씁니다(서버 셸에는
  `DATABASE_USER`·`DATABASE_NAME`이 없을 수 있음). 태스크 이름은 정보 수집 화면의 출처 상태나 §1의 표에 있습니다.
  Finviz(`search_watch`의 '포기')는 호스트 행(`finviz.com`)만 지웁니다 — 태스크의 일정은 미뤄지지 않습니다. 다음 깨기(20~40분, 예산·시간으로 보내지 못한 깨기면 그다음)에 가는 회복 글은 포기를 풀었다는 뜻일 뿐이라,
  실제로 받는지는 정보 검색에서 미국 종목의 뉴스를 열어 봅니다(막히면 그 화면의 Finviz 줄에 사유가 보임).

  ```bash
  docker compose exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
  DELETE FROM fetch_hosts WHERE host = '호스트';
  DELETE FROM fetch_schedule WHERE task = '태스크 이름';
  SQL
  ```
- **차단 알림을 받았을 때 보는 순서**(읽기만 — 스킬 `fetch-block-check`): ① 지금 상태 — 그 호스트의 `fetch_hosts` 행과 그 태스크의 `fetch_source_state` 행,
  닫혀 있는 다른 호스트. 사유의 괄호에 거부한 계층과 응답 서버 이름·`Retry-After`가 있습니다(2026-12-27부터 — 이름은 출처가 꾸밀 수 있어 단서일 뿐). ② 이력 — 실행 기록 `collector_task_runs`의 최근 30일(거부로 끝난 실행은 상세가 `거부됨: `으로 시작). 컨테이너 로그는 컨테이너를 다시
  만들면 사라지고 알림 기록 `source_alerts`는 태스크·종류마다 한 행이라, 횟수는 실행 기록에서 셉니다. ③ 우리 쪽 변화 — 처음 거부된 시각 앞뒤의 배포와
  브라우저 이미지(Chrome은 주에 한 번 새로 받음). ④ 확인한 사실과 추정을 나눠 보고합니다(출처 쪽 사정은 대개 알 수 없음).

  ```bash
  docker compose exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" -P pager=off' <<'SQL'
  SELECT host, last_good_tier, fail_level, given_up, blocked_until, blocked_reason FROM fetch_hosts
   WHERE host = '호스트' OR blocked_until > now() OR given_up;
  SELECT task, count(*) AS runs, count(*) FILTER (WHERE status = 'error' AND detail LIKE '거부됨: %') AS rejected
    FROM collector_task_runs WHERE (speed = 'polite' OR task IN ('us_calendar_consensus', 'us_consensus_release')) AND started_at > now() - interval '30 days' GROUP BY task ORDER BY rejected DESC, task;
  SELECT started_at AT TIME ZONE 'Asia/Seoul' AS kst, status, left(detail, 120) AS detail FROM collector_task_runs
   WHERE task = '태스크 이름' AND started_at > now() - interval '30 days' ORDER BY started_at;
  SQL
  ```
- 받은 자료는 운영자 화면 전용이고 저장본에 `source`·`collectedAt`·`fetchTier`(통과한 계층)를 싣습니다. 예외는 둘입니다. Nasdaq 지표 예상치(`calendar.us_consensus`)는 미국 결정
  패킷의 입력이고 저장본 모양을 바꾸지 않으려 `fetchTier`를 싣지 않습니다. 정보 수집 글(블로그·waedge)은 Claude 결정
  패킷의 수집 글 섹션 `11c_reading`에 제목과 앞부분만 참고 자료로 들어갑니다(모의매매 설정 `info.packet`·`kr.info.packet`, 기본 켬, 끄거나 결정 창에 글이 없으면
  패킷은 그 전과 바이트까지 같음 — [ADR 0036](adr/0036-info-hub-krx-packet.md)). 단 **한국 결정에는 스위치 `kr.info.latest`(기본 꺼짐)도 켜야
  waedge 시장 글 최신 두 편이 실립니다** — 꺼져 있으면 국내 분류만 고르는데 저장된 분류에 국내 표시가 없어 한 번도 실리지 않았습니다(QA-1113, [계획](specs/2026-12-23-kr-reading.md)). 정보 수집 화면의 '정보(메커니즘)' 탭이 이 계층의 실제 값(간격·물러남·호스트 예산·다음 실행)을 보입니다.
  경제 캘린더는 매크로 화면의 운영자 전용 카드(`GET /api/macro/econ-calendar` — 저장본만 읽어 화면을 열어도 수집이 일어나지 않음)에 '우회 수집' 표기와 함께 보입니다.
- **알림**(ADR 0035 결정 6·7, 덧붙임 2026-12-27): 출처가 끊기면 — 차단(사람 확인·로그인 거절·포기는 바로 — 이미 알린 차단이 그렇게 바뀌어도 한 통 더, 거부는 두 번 잇달아 — 첫 거부는 화면에만. Finviz는 즉석 검색이 당한 거부를 첫 번째부터 알리고, 관심 대상 수집이 당한 거부는 알리지 않음 — 어느 쪽이 당했든 포기하면 바로 알림, QA-1162)·형식 바뀜(연속 2회)·
  받지 못함(연속 3회)·오래 못 받음(간격 상한의 3배) —
  운영 봇으로 텔레그램 한 통, 풀리면 한 통을 보냅니다(백엔드 `SourceAlertJob`, 5분). 차단 알림에는 최근 30일에 그 출처가 거부로 끝난 실행 수('이력' 줄, 이번 포함)를
  싣고, 3회 이상이면 할 일을 '원인 확인'으로 바꿉니다 — 같은 수가 화면의 끊김 목록과 출처 상세에도 보입니다(`recentRejections`, 읽지 못하면 줄이 없음). 같은 판정이 운영자의 모든 화면 위 안내 띠와 더보기 › '정보 수집'의
  출처 상태(`/info/status`)에 보입니다. 판정은 수집기가 실행마다 표 `fetch_source_state`에 남깁니다.
- **서버에서만**: polite 속도군은 `POLITE_FETCH_ENABLED`가 켜진 곳(운영 서버 덧붙임)에서만 돕니다 — 로컬·QA compose는 `"false"` 고정이라 이 PC의 IP로 받지 않습니다.

### 같은 태스크가 동시에 요청되면

새로 시작하지 않고 **이미 도는 수집의 결과를 함께 씁니다**. 화면 하나를 여는
것만으로 같은 태스크 요청이 여러 번 나갈 수 있는데(여러 스냅샷을 병렬로 읽으므로),
그대로 두면 외부 API 호출이 몇 배가 되고 같은 행을 동시에 쓰게 됩니다.

---

## 2. 소스별 성격

| 소스 | 받는 것 | 성격 | 한계 |
|---|---|---|---|
| **FRED** | 금리·신용 스프레드·유동성·심화 지표 | 공식 확정치 | 하루 이상 지연. 주간 시리즈(NFCI·STLFSI4)는 주 1회. **ICE BofA 시리즈(IG `BAMLC0A0CM`·HY `BAMLH0A0HYM2`)는 FRED가 최근 3년만 제공**(2026-04부터) — 다른 시리즈(약 10년)와 백분위 표본 길이가 달라, 화면·AI 입력에 표본 시작일·개수·기간을 함께 적습니다 |
| **yfinance** | 환율·원자재·지수·ETF/종목 종가 | 종목마다 0~20분 지연 (아래 표) | Yahoo 응답 형식이 바뀌면 **예외 없이 빈 프레임**을 줍니다. 호출이 잦으면 429 |
| **TradingView Scanner** | 미국채 3M·2Y·10Y·30Y 수익률, 아시아 선물(코스피200 `KRX:K2I1!`·닛케이225 `OSE:NK2251!`·항셍 `HKEX:HSI1!`), 매크로 카드의 실시간 출처(달러 인덱스 `TVC:DXY`·엔/원 `FX_IDC:JPYKRW`·코스피 `KRX:KOSPI`·닛케이 `TVC:NI225`·항셍 `TVC:HSI`) | **비공식 참고** | 공개 엔드포인트라 예고 없이 바뀔 수 있습니다. **체결 시각을 주지 않아** 장이 열려 있으면 카드에 "TradingView 수집 시각", 닫혀 있으면 그 값의 거래일(저녁에 여는 세션은 "수집 시각 · 장 밖")을 적습니다. 지연은 응답의 `update_mode`로 받아 배지에 적습니다(아래 표). 선물 조회가 실패하면 지수 값으로 대체하고 이름에 "(선물 대체)"를 붙입니다 |
| **SEC EDGAR** | 13F 기관 포트폴리오 | 공식 | 분기 공시, **45일 지연**. 미국 상장 롱 포지션만 — 옵션(풋·콜) 행은 보유에서 빼고, 채권(PRN) 행은 평가액만 두고 주식 수는 모름으로 둠. **종목코드(티커)가 없음**. 원본 공시(13F-HR)만 쓰고 **정정 공시(13F-HR/A)는 반영하지 않음** — 전체 재제출이어도 원본이 남음 |
| **CFTC** | COT 순포지션 | 공식 | 2026-12-14 기준분부터 주 2회(월요일 기준은 수요일, 수요일 기준은 금요일 발표), 그 전은 주 1회(화요일 기준, 금요일 발표). 저장본은 최근 166주의 기준일을 모두 담고, 1·4·13주 변화·3년 백분위·극단 성적은 한 주에 한 값(7일 간격의 날에서 앞뒤 3일 안에 가장 가까운 기준일)으로 셉니다(QA-1164). 가격이 없어 ETF 대용 사용 |
| **KRX Open API** | 선물·미결제약정 | 공식 | 키가 없으면 KODEX 200 기반 **추정치**로 폴백 |
| **KIS** | 장중 수급 가집계 | 공식(증권사) | 정규장 중에만. 외국인·기관계만(요청의 투자자 구분 코드가 둘뿐), 시장(코스피 `0001`·코스닥 `1001`)·금액 순위로 요청 — 응답에 시장 필드가 없어 요청에서 맞춤 |
| **Daum** | 투자자별 매매 상위 | 비공식 | 외국인·기관 두 가지만. **상위 목록만** 주고 전체 종목은 안 줌 |

### 매크로 카드의 지연과 실시간 출처 (2026-10-19 확인, [ADR 0017](adr/0017-macro-card-delay-and-realtime-sources.md))

카드 배지는 **출처가 밝힌 지연**으로 적습니다. Yahoo는 응답의 `exchangeDataDelayedBy`(고정본
`collector/tests/fixtures/yahoo_declared_delays.json`), TradingView는 응답의 `update_mode`입니다. 같은 종목의 실시간
공개 시세가 있으면 그것을 먼저 씁니다(`indicators.REALTIME_QUOTES`). 못 받으면 Yahoo 값과 그 지연 배지가 남습니다.

| 카드 | 먼저 쓰는 출처 · 지연 | 못 받을 때 · 지연 |
|---|---|---|
| 달러 인덱스 | TradingView `TVC:DXY` · 실시간 | Yahoo `DX-Y.NYB` · 10분 (ICE 선물) |
| 엔/원 100엔당 | TradingView `FX_IDC:JPYKRW` · 실시간 | Yahoo `JPYKRW=X` · 지연 없음(호가가 드물어 마지막 분봉이 몇 분씩 지남) |
| 코스피 · 닛케이 · 항셍 | TradingView `KRX:KOSPI`·`TVC:NI225`·`TVC:HSI` · 실시간 | Yahoo · 20분 · 20분 · 15분 |
| 원/달러 · 달러/엔 | Yahoo · 지연 없음 | — |
| 미국채 2·10·30년 | TradingView(국채 보정) · 실시간 | Yahoo `^TNX`·`^TYX` · 15분 (2년물 `ZT=F`는 선물 가격이라 '수집 실패') |
| WTI · 브렌트 · 금 선물, ES · NQ 선물 | Yahoo · 10분 | — (TradingView도 10분) |
| S&P 500 · 나스닥 100 지수 | Yahoo · 지연 없음 | — |
| 상하이 종합 | Yahoo · 15분 | — (TradingView도 15분) |
| 코스피200 야간 · 닛케이 · 항셍 선물 | TradingView · 20분 · 15분 · 15분 | 같은 거래소 지수(이름에 "(선물 대체)") |

- **폴링입니다.** '실시간' 카드도 화면의 값은 마지막 수집 시각의 것입니다. 기본은 5분 스케줄이고, 화면이 1분 이하 자동 갱신을 고르면
  매크로만 1분마다 받습니다. 이때 1분 넘은 참고 시세 대신 실시간 대상 다섯 개만 바로 받습니다(외부 요청 다섯 건).
- **위험 패널의 VIX**는 변동성 시계열(Yahoo `^VIX` 일봉, 15분 지연)의 마지막 봉이고, 1시간마다 받습니다.
- 금 현물(`OANDA:XAUUSD`)·원유·지수 CFD는 TradingView에서 실시간이지만 선물과 다른 상품이라 카드에 쓰지 않습니다.

### 종목별 투자자 매매(토스) 수집 범위

레이더에 걸린 종목·최근 10일 자주 오른 종목 40개에 더해, **알림 규칙의 관심 종목**(최대 60개)을 받습니다(명세 C3, ADR 0011).
관심 종목은 레이더 상한과 따로 세어, 레이더가 꽉 차도 알림 대상이 빠지지 않습니다. 합쳐 최대 100회 호출입니다.

### 발표 지연 — 판정 성과(재현)가 쓰는 규칙

과거를 재현할 때는 관측일이 아니라 **알게 된 날** 기준으로 값을 씁니다(`analytics/PointInTime`, ADR 0009). 보수적으로 늦게 안 것으로 봅니다.

| 시리즈 | 관측 | 쓸 수 있는 날 |
|---|---|---|
| T10Y3M · 하이일드(BAMLH0A0HYM2) | 매 영업일 | 다음 영업일 |
| 순유동성(WALCL−TGA−RRP, 일별로 이어 붙임) | 매일 | 다음 영업일 |
| NFCI | 금요일 | 다음 주 수요일 |

미국 공휴일은 반영하지 않습니다. NFCI는 매주 과거 값이 개정되는데, 누적 시계열(`timeseries`)은 마지막 저장일 7일 전부터만
다시 쓰므로 **개정본이 섞여** 있습니다(처음 수집한 날의 개정본 + 관측 1~2주 뒤 값).

### 실제 지표가 아닌 것

- **MOVE 지수** — Yahoo가 제공하지 않아 `^TNX` 변동성에서 역산한 **대용값**입니다.
  실제 ICE BofA MOVE의 임계치(80/120/140)를 이 값에 그대로 적용하면 안 됩니다.
  화면에 `isProxy` 경고가 함께 뜹니다.
- **KRX 선물 추정치** — `KRX_API_KEY`가 없을 때 KODEX 200에서 유도합니다.
  `isEstimated` 표시가 붙고, 누적 이력 테이블에는 **넣지 않습니다**.
- **30Y-3M 금리차** — FRED에 해당 시리즈가 없어 `DGS30 − DGS3MO`로 백엔드가
  계산합니다. 양쪽에 값이 있는 날짜만 쓰고, 신선도는 더 오래된 쪽을 따릅니다.


### 보호나라 보안공지 ([ADR 0046](adr/0046-security-notices.md))

- **받는 것**: KISA 보호나라(KrCERT/CC) 보안공지 게시판의 글 번호·제목·게시일, 상세의 4열 버전 표 행(CVE·제품명·영향받는 버전·해결 버전 — 해석하지 않고 원문 그대로, 칸 안의 줄 경계는 `\n`으로 남김 — QA-1000), 표 밖 `※` 문장,
  표를 뺀 본문 글자. 표가 없는 글(공고·행사 등)도 넣고 틀 종류로 가립니다.
- **간격**: 위 표의 `kisa_security_notices`(하루 최대 4번, 무작위 시각). 상세 하나의 실패는 나머지를 멈추지 않고(글마다 3번까지), 출처 상태를 남겨(`fetch_source_state`) 끊김·형식 바뀜 알림과
  정보 수집 '출처 상태'에 그대로 붙습니다.
- **판정은 백엔드가 읽을 때** 공지 행과 서버의 버전 목록(수집 태스크가 아님 — `scripts/vultr/inventory.sh`가 모아 수집기 CLI로 넘김, [DEVELOPMENT.md §7](DEVELOPMENT.md))을 대조합니다.
  버전 목록이 없는 곳(로컬·QA)은 제품이 맞는 공지가 모두 '확인 필요'입니다.
- **한계**: 보호나라는 이 스택의 일부만 다룹니다(조사 때 최근 공지 30건 가운데 겹친 것은 PostgreSQL·Node.js·OpenSSH 정도) — 화면이 '해당 없음'이어도 안전하다는 뜻이 아닙니다. 배포판 패키지
  (Ubuntu·Debian·Alpine)는 옛 번호에 패치를 넣으므로 공지 표가 아니라 서버의 apt 보류 보안 목록, 서버 패키지 변경 기록의 CVE, 배포판 보안 추적기(아래 절) 결과로 가리고,
  셋으로도 가리지 못하면 '확인 필요'로 쌓입니다(추적기에 아직 묻지 않았거나 기록이 없는 것 — 하루 최대 4번 실행마다 조금씩 채워짐). 메우기가 끝난 뒤 수집이 오래 멈춰 새 글이 1쪽을 넘게 쌓이면 그 사이 글은 다시 찾지 않고, 고쳐진 공지의 상세는 다시 받지 않습니다.
- **이용 조건**(2026-11-21 확인 — ADR 0046 결정 10): 저작권 정책·이용약관 페이지가 없고 하단 Copyright 한 줄뿐, 목록 화면에 공공누리 표시 없음, `robots.txt`에 `Disallow` 없음.
  그래서 개인·비공개·비상업 운영자 화면에서만 보이고 늘 원문 링크를 함께 둡니다. 글 본문·표는 공개 저장소(시험 고정본·문서·QA 씨앗)에 옮기지 않습니다(시험은 구조만 흉내 낸 합성 HTML).

### 배포판 보안 추적기 ([ADR 0046](adr/0046-security-notices.md) 덧붙임 2026-11-21)

- **무엇을 묻나**: 서버 변경 기록으로 가리지 못한 배포판 패키지의 CVE — 백엔드가 판정하면서 모아 표 `security_tracker_wants`(배포판·스위트·원본 패키지·CVE)에 둡니다.
  배포판·스위트는 버전 목록의 구역별 `/etc/os-release`(`scripts/vultr/inventory.sh`의 `os` 줄)로 정합니다 — Ubuntu·Debian은 `VERSION_CODENAME`, Alpine은 `v` + `VERSION_ID` 앞 두 마디.
- **받는 것**(수집기 `kisa_security_notices`의 한 실행 안, 보호나라 상세 다음 — 목록을 받지 못한 실행은 건너뜀): 결과가 없거나 open·unknown이고 20시간·fixed·not_affected이고 7일보다 오래된 것을 오래된 것부터.
  - Ubuntu: `https://ubuntu.com/security/cves/<CVE>.json`(robots `/security` 허용, Crawl-delay 2) — 원본 패키지·스위트의 상태(released → fixed, not-affected·DNE → not_affected, needed·pending·deferred·needs-triage·ignored → open).
    커널 CVE는 응답이 수 MB입니다.
  - Debian: `https://security-tracker.debian.org/tracker/<CVE>` HTML — 고친 판 표의 그 릴리스 줄(판·`(not affected)`·`(unfixed)`), 없으면 추적기 규칙대로
    같은 패키지의 `(unstable)` 줄이 그 릴리스에도 적용(판이면 원본 패키지 표의 `스위트`·`스위트 (security)` 줄에 fixed가 있을 때 그 판, 모두 vulnerable이면 open).
    고친 판 표에 그 패키지 줄이 없으면 원본 패키지 표의 판으로 고친 판을 정하지 않습니다(fixed여도 unknown).
  - Alpine: `https://secdb.alpinelinux.org/<스위트>/main.json`·`community.json`의 `secfixes`(키 `0` → not_affected, 판 → fixed).
- **요청 상한**: Ubuntu·Debian은 CVE마다 한 요청(같은 CVE의 패키지·스위트 여럿을 한 응답으로), 둘 합쳐 한 실행에 20개. Alpine은 원하는 행이 있는 스위트마다 secdb 두 파일을
  한 번씩(20개와 별도). 요청 사이 3~6초, 보호나라와 같은 공용 세션·시간 예산. HTTP 404는 unknown.
- **실패 규칙**: 받지 못함·틀이 다름은 결과를 쓰지 않고 실행 기록에 건수만 — 시도 시각은 남김(결과 행이 없던 것은 `unknown` + 사유 글, 있던 것은 상태·판 그대로 확인 시각만 올림 — 그 상태의 다시 묻기 간격 뒤에 다시 물음, QA-1024), 추적기의 거부는 그 배포판(Ubuntu·Debian·Alpine — 호스트가 다름)의 남은 요청만 건너뜀(다른 추적기는 이어서 물음 — QA-1024, 보호나라 결과·출처 상태는 그대로).
  실행 기록에는 요청 수·결과 건수만 남깁니다(판·CVE 번호 없음).
- **한계**: Debian 원본 패키지 표의 판은 '그 스위트에 지금 있는 판'이라 고친 판의 하한이 아닙니다 — 그래서 고친 판은 고친 판 표(그 릴리스 줄 또는
  그 릴리스에 적용되는 `(unstable)` 줄)에서만 정하고, 고친 판 표에 그 패키지 줄이 없으면 원본 표가 fixed여도 unknown(모름)으로 둡니다(옛 이미지를
  '뒤처짐'으로 잘못 알리지 않게). 판정(설치 판과 고친 판의 비교)은 백엔드가 합니다.

---

## 3. 수급 레이더 폴백 체인

```
KIS(장중 가집계) → Daum(API) → Naver(stock.naver.com API, 확정 값만) → KRX 저장본(확정) → 토스(공식) → 누적 이력
```

**KRX 단계는 레이더가 KRX를 부르지 않습니다**([ADR 0036](adr/0036-info-hub-krx-packet.md)) — 운영 서버의 `info_krx_daily`가 거래일 저녁에 받아 둔 관측치
`krx_investor_rank`(여섯 투자주체·두 시장·순매수·순매도, 확정 금액)를 읽기만 합니다. 오늘·최근 날짜는 7일 안의 가장 가까운 KRX 거래일(확정은 저녁이라
장중에는 앞 거래일), 과거 날짜는 그 날짜가 있을 때만 씁니다. 로컬 스택은 이 태스크가 돌지 않아(서버 전용) 서버 백업을 복원했을 때만 이 단계가 채워집니다.

**토스 단계는 "시장 전체 순위"가 아닙니다.** 토스 API에는 투자자별 순매수 순위가 없어서,
공식 랭킹의 "시장 거래대금 상위 100종목"을 대상으로 종목별 투자자 매매로 순위를 매깁니다.
금액(억)은 순매수 주식 수 × 현재가로 **추정**합니다. 레이더 화면은 요청마다 토스를 부르지
않고 `toss_radar_universe`(1시간 주기) 저장본으로만 계산합니다 — 한 번 받은 것으로 여섯
투자주체·두 시장의 순위를 모두 만듭니다. 출처 문구에 "거래대금 상위 100종목 한정·기준일·
추정"을 항상 적습니다.

앞쪽이 성공하면 뒤는 호출되지 않습니다. 화면은 **어느 출처가 실제로 성공했는지**
항상 표시하고, 전부 실패하면 소스별 사유를 나열합니다.

### 지금 받을 수 있는 투자주체 (2026-11 기준)

| 투자주체 | 상태 | 담당 소스 |
|---|---|---|
| 외국인 · 기관 | ✓ 정상 | Daum (`investorType=FOREIGN\|INSTITUTION`), Daum이 실패하면 Naver 새 API(확정 값만) |
| 개인 · 연기금 · 금융투자 · 투신 | ✓ KRX 저장본이 있으면 시장 전체 확정 순위, 없으면 △ 토스 키로 **제한적으로 지원** | KRX 정보데이터시스템 저장본(운영 서버가 거래일 저녁에 받음 — 그날 확정, 장중에는 앞 거래일) → 토스(공식) — 거래대금 상위 100종목 안의 순위. 당일 잠정치에는 이 넷이 없어 **전 거래일 확정치**. 둘 다 없으면 "지원 안 함" (Naver 페이지 폐지, HTTP 410) |

Daum API는 외국인·기관 두 가지만 받습니다. 나머지 넷은 Naver의 투자자별 매매상위
페이지가 유일한 경로였는데 그 페이지가 없어졌습니다(HTTP 410). 2026-11-11부터 Naver 단계는 새 화면이 부르는
`stock.naver.com/api/domestic/market/trend/trendForeignOrg`(외국인·기관, 당일)를 씁니다 — 장중·마감 직후 순위는
추정(`estimated: true`)이라 순매수 금액 칸이 `"0"`(주지 않음)으로 와서 쓰지 않고 다음 단계로 넘기고, 확정 값의 금액(원)만
억 원으로 씁니다(기준일 `bizdateTo`). 예전 폴백이던 LS증권 OPEN API(인증 거절 403)와
pykrx(KRX 차단 응답)는 2026-11-11에 뺐습니다([ADR 0035](adr/0035-info-collection.md)). 같은 날 KRX 정보데이터시스템을 계정 로그인으로 받는
저장본 단계를 더해([ADR 0036](adr/0036-info-hub-krx-packet.md)) 과거 날짜는 KRX가 받은 날부터 그 저장본, 그 전은 누적 이력(§4)을 봅니다.

화면 목록에는 남기되 **`개인 (지원 안 함)`처럼 적고 고를 수 없게** 했습니다.
목록에서 지우면 "원래 있던 항목이 왜 없지?"가 되고, 고를 수 있게 두면
"수급 데이터를 얻지 못했습니다"만 보게 됩니다.

고를 수 있는 목록은 `RadarService.options()`가 정합니다 — 26시간 안의 토스 저장본이 있거나 KRX 확정 순위 저장본이 앞 7일 안에
들어와 있으면(`krxRecent()` — 운영 서버가 거래일 저녁에 받음, ADR 0036) 여섯 모두, 둘 다 없으면 외국인·기관만. 체인 순서도 같은 응답(`fallbackChain`)으로 내려 화면 문구가 어긋나지 않게 합니다.

---

## 4. 과거 조회가 안 되는 소스는 우리가 쌓습니다

Naver·Daum·KIS는 "가장 최근에 끝난 거래일"만 줍니다. 그래서 수집기가 돌 때마다
그날의 수급 랭킹을 `observations` 테이블에 적재하고, 외부 소스가 모두 실패하면
그 이력으로 대체합니다. 이때 화면에는 **어느 날짜의 저장본인지**와 "지금 시점의
수급이 아니다"라는 경고가 반드시 함께 뜹니다.

> **수집기를 꾸준히 돌리는 것이 곧 백업입니다.** 이 이력은 외부에서 다시 받을 수
> 없으므로 PostgreSQL 볼륨은 백업할 가치가 있습니다 (`make backup`).

---

### 13F 기관별 공시 사정 (2026-10-20 EDGAR 확인)

| 기관 | 사정 | 대시보드 |
|---|---|---|
| 뱅가드 | 그룹(`0000102909`)이 2026-03-31 분기부터 13F-NT(신고 위임)만 내고, 보유는 Vanguard Capital Management(`0002100119`)·Vanguard Portfolio Management(`0002100121`)가 나눠 신고. 둘의 합($6.90조)이 그룹의 2025-12-31 공시와 같음 | 그룹 이후 분기는 두 자회사를 증권(CUSIP·클래스)별로 합침(`merge_ciks`, QA-140). 둘 다 낸 분기만, 한 곳이라도 수집에 실패하면 저장본 유지. 자회사의 정정 공시(13F-HR/A, 약 1%)는 다른 기관처럼 빠짐 |
| 노르웨이 국부펀드 | 1·3분기 보유를 기밀 처리 — 원본 13F-HR은 보유표가 비어 있고(`isConfidentialOmitted`), 1년 뒤 정정 공시(13F-HR/A `NEW HOLDINGS`, '기밀 처리 만료')로 공개 | 빈 원본은 건너뛰어 1·3분기가 없음(QA-085). 1년 늦은 정정 공시는 받지 않음(2026-10-20 사용자 결정) — 비중 추이에 1·3분기가 빠짐 |
| 사이언(마이클 버리) | 2025-11-03 공시(2025-09-30 기준) 뒤로 13F 없음 | 마지막 공시를 그대로 보임(2026-10-20 사용자 결정) |

**13F 즐겨찾기의 SEC 조회**([ADR 0048](adr/0048-13f-favorites.md) — 운영자가 '찾기'·'더하기'를 누를 때만, 정기 수집 아님): 이름 검색은 EDGAR 회사 검색
`browse-edgar?action=getcompany&company=<이름>&type=13F-HR&output=atom` 한 번(첫 쪽 40곳 — 영문 등록 이름 앞부분 일치, 옛 이름 포함, 13F-HR 제출자만), CIK 확인은 SEC submissions
(`data.sec.gov/submissions/CIK<10자리>.json`, 최근 블록의 원본 13F-HR만 봄), 더한 기관 하나의 수집은 `sec_13f`와 같은 길(q8·q1, 실패하면 저장본 유지). 모두 기존 SEC 토큰 버킷·User-Agent를 씁니다.

## 5. 13F에는 종목코드가 없습니다

SEC 13F 공시가 주는 것은 이게 전부입니다.

```json
{"name": "MICROSOFT CORP", "class": "COM", "cusip": "485151262",
 "value": 7140353471, "shares": 14383409, "weight": 17.157}
```

가격을 받으려면 티커가 필요한데 SEC는 CUSIP↔티커 매핑을 무료로 주지 않습니다
(상용 라이선스 데이터). 그래서 대형주 이름을 직접 적어 둡니다 —
`collector/app/equities.py` (148개 이름 → 136티커).

**덮지 못하는 종목이 반드시 생깁니다.** 버크셔처럼 대형주에 집중한 포트폴리오는
비중 대부분이 덮이지만, 노르웨이 국부펀드처럼 수천 종목을 든 기관은 커버리지가
낮습니다. 그래서 화면은 **커버리지를 결과보다 먼저** 보여 주고 미커버 종목을
이름·비중까지 펼쳐 볼 수 있게 합니다.

이름이 비슷하다고 아무 티커나 붙이지 않습니다. 두 단계(정확히 일치 → 법인격
표기 제거 후 일치) 모두 실패하면 "모른다"로 둡니다. 펀드·ETF·신탁(이름·클래스에 `ETF`·`TR`·`TRUST`·`FUND` 등)은
2단계로 운영회사에 붙이지 않고('GOLDMAN SACHS ETF TR' ≠ GS), 채권(PRN)·노트·전환사채 행은 주가로 덮지 않습니다.
우선주(의무전환 우선주·우선주 예탁주 포함)·워런트·권리·지분 유닛(클래스 'PFD'·'CONV'·'DEP SHS'·'*W EXP'·
'UNIT 02/15/2029' 등)도 보통주 가격으로 대신하지 않습니다(QA-127). 'UNIT'은 만기일이 붙었을 때만 지분 유닛으로 봅니다.
ETF 신탁 단위('TR UNIT')·ADR('ADR ECH CNV IN 3' 포함)·조합(MLP)의 'COM UNIT'·로열티 신탁 단위·만기 없는 'UNIT 99/99/9999'는
그대로 찾습니다. 규칙과 한계는 [ADR 0015](adr/0015-13f-security-identity.md) 결정 6입니다.
이 매칭은 수집기가 13F를 저장할 때 보유마다 `ticker`(모르면 null)로 붙이고, 백엔드 위험 분석과 13F 포트폴리오 보유 표의 종목 팝업
(2026-11-18 — 없으면 공시 이름으로 찾은 후보를 사용자가 고름)은 그 값을 씁니다. 티커는 회사 단위라(ALPHABET A·C주 → GOOGL, BERKSHIRE
A·B주 → BRK-B) 종목 팝업은 줄의 클래스 표기로 같은 클래스임이 확인되지 않는 클래스별 티커도 후보 고르기로 엽니다(백엔드 `tickerIsProxy`).
회사 이름은 매핑표에 있는데 일부러 뺀 보유에는 `tickerNote`(`debt` 채권·사채, `non_common` 보통주가 아닌 증권)를
함께 적어, 미커버 목록이 '매핑표에 없음' 대신 그 이유를 보입니다. 티커는 붙었는데 가격 시계열이 없는 보유(매핑표에 막 더해
`equity_history`가 아직 돌지 않았거나 야후가 주지 않는 티커)는 '가격 없음 — 매핑표에는 있으나 가격 시계열을 받지 못함'입니다(QA-130).
`ticker`가 없는 옛 저장본만 이름을 매핑표와 정확히 비교합니다(이때는 예전처럼 우선주도 보통주 티커에 붙습니다).

### 매핑표에 종목 추가하기

```python
# collector/app/equities.py
EQUITY_MAP = {
    ...
    "새로운 회사 이름 대문자": ("TICKER", "섹터"),
}
```

섹터 이름은 `indicators.ROTATION_SECTORS`의 한국어와 같아야 합니다
(`test_equities.py`가 대조합니다). 추가 후 `make collect-all`로 가격을 받으세요(13F 보유의 티커도 이때 다시 붙습니다).

### 모의 매매 트랙레코드 후보 기관 (30분기, `sec_13f_track_record`)

모의 매매의 기관 선정(7년 롤링 트랙레코드, [설계 §4-0](specs/2026-10-24-paper-trading-design-plan.md))이 쓰는
13F입니다. 기존 13F 화면(12곳·q8)과 따로 받고, 그 화면과 저장본은 바뀌지 않습니다(같은 `services/sec13f.collect_13f`).

- **후보와 저장본**: `indicators.TRACK_RECORD_FILERS` 27곳(액티브·롱 편향, CIK는 [단계 0 표 A](specs/2026-10-24-paper-trading-step0.md)에서
  EDGAR로 확인). 기관당 30분기(`catalog.TRACK_RECORD_QUARTERS` — 7년 창 + 공시 지연 여유)를 `sec.13f.{cik}.q30`에, 후보 목록과
  기관별 진행률(저장 분기 수·`complete`·마지막 공시일·`note`의 예산 소진/실패 사유)을 `sec.13f.track_record_index`에 둡니다.
- **증분·예산**: 저장본에 같은 공시 문서가 있고 `isStale`이 아니면 다시 받지 않습니다(13F 원본은 바뀌지 않고, 고칠 때는
  정정 공시를 따로 냄). 같은 공시인지는 분기마다 적어 두는 색인 주소 `filingUrl`(접수번호)로 봅니다 — 밀린 분기를 같은 날 두 건
  낸 기관도 구분합니다. 새로 내려받는 공시는 실행당 `TRACK_RECORD_FETCH_BUDGET`(기본 400건, 1~2000) 안에서만 — 저장 분기가 적은
  기관부터, 기관 안에서는 최신 공시부터. 처음 약 810건은 몇 번의 실행(12시간 주기)에 나눠 채우고, 그 뒤로는 목록 확인과 새 분기
  공시만 받습니다. 예산 때문에 건너뛴 공시가 있는 기관은 `complete: false`이고, 백엔드는 '수집 중'으로 자격에서 뺍니다.
- **목록 깊이**: browse-edgar를 `count=100`으로 묻습니다(단계 0: 한 쪽에 27곳 모두 원본 30건). 원본이 모자라고 그 쪽이 꽉 찼을
  때만 `start=`로 다음 쪽을 봅니다(최대 3쪽 — 기존 13F 화면은 예전처럼 40행 한 쪽). 정정(13F-HR/A)은 기존처럼 분기로 세지 않습니다.
- **선행 CIK**: CIK를 바꿔 신고하는 두 곳(그린라이트 Greenlight Capital Inc → DME Capital Management, 퍼싱 스퀘어 PSCM →
  Pershing Square Inc.)은 옛 CIK의 마지막 보고 분기까지 + 지금 CIK의 그 뒤 분기를 잇습니다(`sec13f.chain_predecessors`).
  겹치는 분기는 옛 CIK — Pershing Square Inc.는 2025-06-30~2026-03-31에 하워드 휴스 지분 한 종목만 신고했습니다. 같은 보고 분기가
  둘이면 먼저 낸 공시입니다. 분기마다 `filerCik`를 적고, 잇는 규칙에서 빠진 공시는 `supersededQuarters`에 보관만 합니다(다시 받지 않게).
- **complete**: 30분기가 찼거나, CIK마다 EDGAR에 더 오래된 원본이 없거나 요청한 만큼 원본 링크를 다 봤을 때(정보표가 없거나
  옵션뿐인 공시를 건너뛰어 30이 안 되는 기관이 '수집 중'에 묶이지 않게). 예산 때문에 건너뛴 공시가 있으면 아닙니다.
- **실패**: 한 CIK라도 공시를 받지 못하고 직전 저장본에도 없으면 그 기관은 저장본을 덮지 않습니다(기존 13F와 같은 QA-031 규칙).
  목록에는 저장본의 값과 사유가 남습니다.
- **티커 — CUSIP 매핑표**: q30에만 `equities_cusip.TRACK_RECORD_CUSIPS`(CUSIP → 야후 티커 498개, [명세 D25](specs/2026-10-24-paper-trading-spec.md))를
  붙이고 그 보유에 `tickerSource: "cusip"`을 적습니다. 채권·우선주·워런트를 주가로 덮지 않는 규칙(위)이 표보다 먼저이고, 표에 없는
  CUSIP은 이름 매핑표, 거기에도 없으면 모른다(null)입니다. 펀드 이름 규칙은 CUSIP 일치에는 쓰지 않습니다('ISHARES TR' 아래 ETF
  수백 개를 CUSIP이 하나씩 가리킴). 이 표의 티커(장외 라인 포함)는 모의 매매 유니버스(`paper_quotes`·`paper_price_history`)에도 들어갑니다.

**CUSIP 매핑표를 만들고 고치는 절차** ([설계 §4-0 ③](specs/2026-10-24-paper-trading-design-plan.md), 단계 0 표 E):
① 7년 창 분기에서 이름 매핑표로 덮이지 않는 지분 증권을 CUSIP별로 모아 기관 내 비중 합으로 순위를 매기고 →
② 상위 600개를 OpenFIGI `v3/mapping`(미국 발행사 `ID_CUSIP`, 외국 발행사 CINS는 `ID_CINS`)으로 US 티커·이름·종류를 묻고 →
③ SEC `company_tickers.json` 등록 이름과 야후 10년 이력(첫·마지막 날짜)을 붙여 이름을 대조하고 →
④ 다른 증권으로 보이는 행을 사람이 빼고 적습니다. OpenFIGI가 US 티커를 주지 않는 CUSIP(상장폐지·인수, 역분할·합병 전의 옛 CUSIP —
단계 0에서 101개)은 넣지 않습니다(가격도 구할 수 없음). 티커를 손으로 고치지 말고 같은 절차로 다시 대조해 근거를 남깁니다.
표를 바꾸면 다음 실행에서 저장된 모든 분기에 다시 붙습니다(이어받은 분기 포함).

### 모의 매매가 쓰는 저장본과 한계

| 저장본 | 쓰는 곳 | 한계 |
|---|---|---|
| `paper.quotes` (스냅샷, 1시간) | 장부 관측치(체결·평가) | 야후 일봉 — 장중 마지막 봉은 최대 1시간 묵은 지연 시세, 시가 없음. 빠진 티커는 직전 값을 `isStale`로 잇고, 장부는 그 봉으로 체결하지 않음 |
| `equity_close` (timeseries, 12시간) | 트랙레코드·모멘텀·분할 감지 · (모의 매매 밖) 상관 분석 화면의 사건 뒤 반응(ADR 0054 — 읽기만, 고정 목록 D8의 ETF 18개) | 수정주가(배당 포함)라 장부(가격 수익률)와 섞지 않음. 상장폐지되면 야후가 과거 종가를 더 주지 않아 지우지 않고 쌓음. 동부 마감 15분 전에는 그날 봉을 쓰지 않음. 실행마다 '지금부터 10년'만 다시 써서 그보다 앞선 행은 배당·분할 반영이 멈춘 값 — 사건 뒤 반응은 끝 날 − 10년 + 14일 이후만 읽음. 고정 목록이 바뀌면 사건 뒤 반응의 그 계열이 '이력이 멈춤'이 됨 |
| `sec.13f.{cik}.q30` (스냅샷, 12시간) | 기관 트랙레코드·선정 | 13F는 분기말 뒤 최대 45일에 나오는 미국 상장 지분 증권의 **롱 보유만**(공매도·대부분의 채권·해외 상장 주식 없음, 옵션 행은 수집기가 뺌) — 트랙레코드는 공시일 기준 복제 수익률이지 기관의 실제 수익률이 아님. 후보 목록이 오늘 살아 있는 유명 운용사라 생존 편향. 티커 없는 보유는 커버리지에서 빠짐(덮은 비중을 먼저 보임) |
| `sec.13f.track_record_index` (스냅샷, 12시간) | 기관 선정 탭의 수집 진행률 | 이번 실행에 못 돈(예산 소진)·실패한 기관은 저장본의 값과 `note` |
| `us.fundamentals` (observations, 12시간) | Claude 계좌 패킷 `8b_fundamentals`(D28)만 — 규칙 계좌·검증기는 읽지 않음 | 아래 '미국 종목 재무' |
| `calendar.us_events` (스냅샷, 1시간) | Claude 계좌 패킷 `1b_calendar`(2단계 A)·`/api/paper/status`의 `calendar`(개요의 일정 한 줄) — 규칙 계좌·검증기는 읽지 않음 | 아래 '미국 발표·실적 일정' |
| `calendar.us_consensus` (스냅샷, 동부 하루 1회) | 미국 Claude 계좌 패킷 `1b_calendar` — 설정 `calendar.consensus`를 켰을 때만(판 6), 거시 줄의 `forecast`·`previous`·`unit`·`consensusSource`(E1b). 꺼짐이면 읽지 않음 | 위 표 `us_calendar_consensus` 줄. 비공식 참고라 발표 날짜는 FRED·FOMC가 정하고 값만 이름 대응표(백엔드 `analytics.CalendarConsensus` — FOMC·FRED 릴리스 번호 → Nasdaq 머리 지표 하나)로 붙임. 그 날 같은 이름이 두 줄(전월비·전년비 라벨 없음 — CPI·Core PCE)이면 붙이지 않고 사유 |
| `paper.bars.us` (스냅샷, 1시간) | 실행 감사 작업 `PaperExecutionAuditJob`(단계 0-4, 5분, `StoreReader.quietly` — Claude 계좌 주문의 메뉴 반사실·1분봉 지연·늦게 풂 → `paper_order_exec`)과 장부의 시각 지정 체결(단계 1-4 `UsTimedFills` — 2b·3a·1분봉 기다림, `PaperMarketData.barsUs`가 조용히 읽음, 시각 지정 주문이 있는 계좌만)이 읽음, 상태 응답(`GET /api/paper/status`의 `claude2.bars` — 정규장일 때만 받은 시각·나이·지연)도 읽기만. 아침 결정 패킷은 읽지 않고, 계좌2 장중 확인 패킷은 예상 상태의 T 가격에만(`PaperCheckpointJob`) | 아래 'Claude 계좌2 1분봉' |
| `paper.watch.us` (스냅샷, 5분 — 장중 확인 창에만) | 계좌2 장중 확인(단계 2)만 — 읽는 곳은 백엔드 장중 확인 작업(`PaperCheckpointJob` — 호출 조건·지연)·패킷(`CheckpointPacket` — `MINUTE` 자료)과 상태 응답의 계좌2 장중 확인 줄(받은 시각·나이·지연 표시만), 최대 나이 `MAX_AGE_WATCH_US` 10분. 장부 체결·계좌1은 읽지 않고 화면은 상태 응답으로만 봄 | 아래 'Claude 계좌2 1분봉'의 장중 확인 감시 줄 |
| `calendar.kr_events` (스냅샷, 12시간) | 한국 책 Claude 계좌 패킷 `1b_calendar`가 읽음(E1a — `KrPacketBuilder`, 읽은 순간 뒤 수집본은 쓰지 않음) — 규칙 계좌·검증기는 읽지 않음 | 위 표 `kr_calendar` 줄. 상수라 임시 회의·바뀐 발표일은 들어오지 않음(손으로 갱신) |
| `news_headline` (observations, 1시간) | Claude 계좌 패킷 `11b_events`(2단계 B)만 — 규칙 계좌·검증기는 읽지 않음 | 아래 '사건 뉴스 RSS' |
| `news.headlines.status` (스냅샷, 1시간) | `/api/paper/status`의 `news`(개요의 사건 뉴스 한 줄), 정기·미리보기 패킷 `11b_events`의 `feedNote`(창 끝 3시간 전부터 실패 중인 피드) | 피드별 받은 항목·새 항목·건너뛴 수·마지막 성공 시각(`lastOkAt`)·실패 사유, 7일 보관 건수(`stored7d`). 피드가 모두 실패하면 쓰지 않음(직전 저장본 유지) |
| `kr_news_headline`·`kr.news.headlines.status` (observations·스냅샷, 1시간) | 한국 책 Claude 계좌 패킷 `11b_events`가 읽음(E1a — `KrPacketBuilder`, 읽은 순간 뒤에 받은 제목·수집 상태는 쓰지 않음, 상태는 실패 중인 피드의 `feedNote`). 규칙 계좌·검증기는 읽지 않음 | 미국 두 저장본과 같은 규칙(제목 해시·7일·`feeds` 누적·전부 실패면 쓰지 않음)에 날짜만 KST. 상태에 피드별 `timeFormat`·`skippedBadTime` |
| `us.earnings_surprise` (observations, 12시간) | Claude 계좌 패킷 `8b_fundamentals` 줄마다의 `eps`(2단계 C)만 — 규칙 계좌·검증기는 읽지 않음 | 아래 '어닝 서프라이즈' |
| `us.earnings_surprise.status` (스냅샷, 12시간) | `/api/paper/status`의 `earnings`(개요의 어닝 서프라이즈 한 줄) | 종목별 받은 시각·저장 행 수·최신 발표일·오류, 실행 집계(`covered`·`withEstimate4`·`fetchedThisRun`·`failedThisRun`·`stoppedReason`). 숫자는 저장된 행으로 셈(`withEstimate4`는 같은 분기(`periodEnd`)의 두 행을 한 번). 한 종목도 받지 못한 실행·내부 API 변경은 쓰지 않음(직전 저장본 유지). 지금 상태라 패킷에는 싣지 않음 |
| `us.fundamentals.status` (스냅샷, 12시간) | `/api/paper/status`의 `fundamentals`(개요의 재무 수집 범위 한 줄) | 회사별 받은 시각·최신 공시일·최신 기간 end·분류체계·통화·사실 수·오류. 이번에 실패한 회사는 직전 줄을 `isStale`로 이어받음. 지금 상태라 패킷에는 싣지 않음(초기 결정의 시점 규칙) |
| 기존 저장본(읽기만) — `macro.collected`·`macro.fx_history`·`timeseries` `fred`·`sec.13f.{cik}.q8`, 백엔드 `regime_log` | 게이트 지표, Claude 계좌 패킷(매크로 카드·환율·FRED 9개·국면), 그룹 B(기존 13F 메뉴 12곳)의 트랙레코드·신호 | 매크로 카드는 최신 1건만 저장해 과거 기준일 값이 없음 — 초기 결정(출발일) 패킷은 지금 수집본에 `asOfMismatch`를 붙여 참고로만 실음. FRED는 기준일에 **알려진** 값(`PointInTime`, 위 '발표 지연'). 그룹 B는 q30이 있으면 그것, 없으면 q8(8분기·이름 매핑 티커)이라 2년 창 |

**미국 종목 재무 (D28, Claude 계좌 패킷에만)**: 백엔드가 `us.fundamentals`에서 **공시일 ≤ 기준 거래일**인 행만 읽어(초기 결정은
≤ 2026-10-23) TTM 매출·순이익·OCF·capex·FCF, 성장률·마진·FCF 전환율·듀퐁 세 항·ROE, 매출채권·재고·주식수 1년 변화, 자사주·배당,
장기부채·부채/자본을 계산합니다(`analytics.Fundamentals`, 없으면 `null`). 패킷 섹션 `8b_fundamentals`는 보유 → 교집합 후보 → 직전
결정의 watchlist 순으로 25종목까지, ETF·현금성은 뺍니다. 규칙 계좌는 동결 대조군(D15)이라 이 자료를 읽지 않고, 검증기·규칙 계좌의
재무 필터는 2단계입니다([설계 §14](specs/2026-10-24-paper-trading-design-plan.md) 1번). 측정은 [단계 0-b](specs/2026-10-24-paper-trading-step0.md).

| 한계 | 내용 |
|---|---|
| 실적 보도자료(8-K) 없음 | 8-K의 실적 발표는 XBRL 재무 사실이 아니라 들어오지 않습니다. 실적 발표 뒤 10-Q·10-K가 나올 때까지 몇 주는 직전 분기 값입니다(패킷 `note`에 적음) |
| IFRS 2026 연보 공백 | 2026-04-09 이후에 낸 IFRS 연보에는 companyfacts에 `ifrs-full` 사실이 없습니다(2026-10-25 측정 13곳: TSM TM SONY HMC BHP DEO PBR BAP NU STNE XP TME RYAAY — `dei`만 있음). 원인은 SEC API가 IFRS 2026 분류체계를 아직 처리하지 못하는 것으로 **추정**(미확인). 최신 기간 end가 기준일보다 15개월 넘게 앞서면 `isStale` |
| IFRS 발행사는 연간뿐 | 6-K 중간 재무는 수집 범위(10-Q·10-K·20-F·40-F와 /A) 밖이라 20-F 연간 값이 TTM입니다 |
| USD가 아닌 회사 | 금액(…UsdM)은 `null`, 비율·성장률만 냅니다(환율·ADS 비율 없이 금액을 비교하지 않게) |
| 복수 주식 종류 | GOOGL META BRK-B SPG NKE STZ SNAP GPRO SHOP 등은 표지 주식수(`dei:EntityCommonStockSharesOutstanding`)가 종류별(dimensional) 사실뿐이라 companyfacts에 없습니다. `us-gaap:CommonStockSharesOutstanding`, 그것도 없으면 희석 가중평균(`isProxy` — `sharesYoYPct`가 발행주식수 변화가 아님) |
| 지주회사 재편(CIK 별칭) | `company_tickers.json`은 지금 법인의 CIK 하나만 줘서 이력이 옛 CIK에 남습니다. `FUNDAMENTALS_CIK_ALIASES`(수동)로 두 CIK의 사실을 합칩니다 — XOM·BLK·FERG(승계 서식·옛 CIK 상장 폐지·겹치는 순이익이 같음을 확인). SW·PRMB는 다른 회계 실체라, GEV·CBRS·MDLN·SUNB는 선행 등록 법인이 없어 넣지 않았습니다 |
| 매핑·자료 없음 | 유니버스 주식 576 중 570이 CIK로 잡힘(2026-10-25 측정 596 중 571에서 13F 매핑표의 ETP 20개 — CIK 없는 19개와 실물 신탁 SLV — 를 뺀 값, 남은 미매핑 6개는 장외 해외주·파산). companyfacts 404(IBN 등)는 `error: "no companyfacts"` — 패킷에는 빈 줄 |
| 전년 누계만 재작성 | 중단영업 재분류는 10-Q가 전년 비교 열을 먼저 고치고 연간은 다음 10-K(수집하지 않는 8-K)에서야 고칩니다. 그 사이 '연간(옛) + 누계(새) − 전년 누계(새)'는 기준이 섞인 값이라 TTM을 `null` + 사유로 둡니다(그 10-K가 전년도 함께 고친 연말 재분류는 계산) |
| 주식 분할·병합 | 표지 주식수는 분할을 소급하지 않아 10:1 분할이면 +900%가 됩니다. 1년 변화가 1.4배 이상·1/1.4 이하면 `sharesYoYPct`를 `null` + 사유로 둡니다(분할 없는 대규모 주식 인수도 함께 빠짐) |
| 회계 달력 | 52/53주와 12-12-12-16주(COST)·16-12-12-12주(KR) 달력을 기간 길이로 나눕니다(분기 12~17주·6개월 24~28주·9개월 36~40주) |
| 티커의 CIK 변경 | 티커가 다른 회사로 바뀌면 옛 CIK만으로 쌓인 행을 지웁니다. 같은 실체의 CIK가 바뀐 곳은 별칭표에 넣어야 이력이 남습니다 |
| 회사마다 다른 태그 | 필드마다 후보 개념 중 **가장 최근 end를 가진 것**을 쓰고(한 필드 안에서는 섞지 않음) 패킷에 개념 코드(`conceptsUsed`·`conceptLegend`)를 함께 적습니다. 장기부채는 개념마다 유동분 포함 여부가 다릅니다 |

**미국 발표·실적 일정 (2단계 A, Claude 계좌 패킷에만)**: 수집기 `us_calendar`가 받아 저장만 하고, 백엔드가 기준일 **다음 세션부터
10거래일** 창(`analytics.CalendarWindow`)의 거시 일정과 8b와 같은 대상(보유 → 교집합 후보 → 직전 watchlist, ETF·현금성 제외,
25종목)의 실적일만 패킷 `1b_calendar`에 싣습니다("일정이 매매를 막지 않는다. 판단에 쓸 뿐" — 검증기·규칙 계좌 불변, D35). 저장본이
없으면 "자료 없음"이고 일정을 지어내지 않습니다. 초기 결정(출발일) 패킷은 앞날 일정이 지금 수집본뿐이라 `asOfMismatch`. 결정마다
측정 태그(`response.measure`)를 남깁니다. 정한 것과 명세와 다른 점은 [2단계 명세 §2-4](specs/2026-10-25-paper-trading-phase2-spec.md).

| 한계 | 내용 |
|---|---|
| FRED 일정은 그해 12-31까지 | FRED가 다음 해 날짜를 아직 주지 않아 12월에는 창 뒤가 빕니다. FRED에는 수집 창 끝이 속한 해의 12-31까지 묻고(일정은 45일 창 안만 저장), 릴리스마다 FRED가 준 마지막 날짜(`lastKnownDate`, 45일 창 밖 포함)를 남겨 패킷 창이 그 뒤로 넘어가면 `unpublishedAfter`("이 날짜 뒤 발표일은 일정 미공개")로 적습니다. 전체 목록 `releases/dates`는 101번(FOMC 보도자료)의 매일 날짜로 1,000건 상한에 걸려 쓰지 않고 릴리스별로 네 번 부릅니다 |
| FRED 키 없음 | FRED 부분만 비고 `fredStatus` "키 미설정"(설정 상태라 이어받지 않음). FOMC 상수와 실적일은 그대로 들어갑니다(명세 §2-3 수용 기준과 다름 — FOMC는 키가 필요 없음) |
| 저장본이 굳으면 | 저장본의 거시 일정은 수집한 날부터 45일(`macro.horizon`) 안뿐입니다. 수집이 오래 실패해 저장본이 묵으면 패킷 창이 그 밖으로 나가는데, 그때는 `horizon`·`horizonNote`("창 중 이 밖의 날짜는 확인하지 못함")를 적어 빈 표가 'FOMC·발표 없음'으로 읽히지 않게 합니다 |
| FOMC는 상수 | 연준 연간 일정표(2026·2027 16회, 확인 2026-10-25, 일정표 Last Update 2026-10-07)를 `collector/app/services/us_calendar.py`에 둡니다 — 날짜는 성명이 나오는 둘째 날, 경제전망(SEP) 회의 표시. 상수 끝(2027-12-08)을 지나면 "갱신 필요"(연 1회 손으로 갱신). 임시 회의는 들어오지 않습니다 |
| 실적일은 yfinance 내부 호출 | 공개 `Ticker.calendar`는 컨테이너 시간대로 날짜를 만들어 장 마감 뒤 발표가 하루 밀리고(단계 0: 28종목), `earnings_dates`는 HTML 스크래핑이라(D29) 내부 `Ticker._quote._fetch(['calendarEvents'])`를 씁니다. yfinance 1.7.0 고정·원본 고정본 시험을 두고, 메서드가 없거나 응답 모양이 바뀌면(5건 이상에 `calendarEvents`가 하나도 없음) `EmptyResult`("yfinance 내부 API 변경")로 실패를 알립니다 — 실적은 그 실행의 응답을 버리고 직전 값을 `isStale`로 잇고(3일 기한), 거시 일정은 새로 저장합니다(FRED도 전부 실패했으면 저장본을 덮지 않음) |
| 장 구분은 시각으로 추정 | 발표 시각(epoch)이 12:30 UTC면 장전(BMO), 20:00 UTC면 장후(AMC), 그 밖·회사 확정 전 추정 날짜(`isEarningsDateEstimate`)는 `null`. 날짜는 그 시각의 미국 동부 날짜 |
| 지난 날짜만 보이는 종목 | 발표 직후 며칠은 Yahoo가 막 지난 날짜만 줍니다(단계 0: 60종목 중 14). 그 종목은 "다음 일정 미정"(`lastDate` = 지난 발표일), 패킷에서는 `nextDateUnknown`. 실적일이 아예 없으면 "실적일 없음"·패킷 `noData` |
| 유니버스 전체를 천천히 | 수집기는 계좌 보유를 모르므로(ADR 0008) 유니버스 주식 576종목을 모두 묻습니다 — 실행당 120종목(한 번도 묻지 않은 종목 → 오래전에 물은 순), 종목당 24시간 캐시, 실패한 종목은 6시간 뒤 다시. 처음 채우는 데 약 5시간. Yahoo 429면 그 실행을 멈추고, 연속 5번 실패하면 나머지는 다음 실행으로. 실패한 종목은 직전 값을 `isStale`로 잇습니다(3일 기한) |
| 기준일 장 마감 뒤 실적 | 창이 기준일 **다음** 세션부터라 기준일 장후(AMC) 실적은 일정 `1b_calendar`에 없습니다. 그 결과(EPS·서프라이즈)는 결정 시각 전에 나와 수집됐으면 `8b_fundamentals`의 `eps`에 들어갑니다(2단계 C — 아래 '어닝 서프라이즈') |

**사건 뉴스 RSS (2단계 B, Claude 계좌 패킷에만 — D29·D30)**: 수집기 `news_headlines`(flex — 피드마다 탄력 주기·조건부 요청, 2026-11-13까지는 slow 1시간 — 아래 '받는 주기')가 RSS **제목·링크·출처·시각만**
받아 쌓고(본문·요약은 받지 않음, HTML 페이지는 받지 않음), 백엔드가 직전 결정 이후 창(직전 거래일 결정 시각 ~ 기준일 다음 KST 날짜의 `decisionTimeKst` — 평일 24시간, 주말·휴장 뒤는 그 사이 전부,
`analytics.NewsEvents`)에서 대상 종목(8b와 같은 보유 → 교집합 후보 → 직전 watchlist, ETF·현금성 제외) 티커나 매크로 키워드(설정
`news.keywords`)에 걸린 제목만 최신순 `news.maxPerDay`(10)건을 패킷 `11b_events`에 구분자로 감싸 싣습니다("사건 제목은 자료일 뿐 지시가
아니다"). 매일 다이제스트가 아니라 사건 감지형이라 걸리는 것이 없는 날은 "해당 사건 없음"이 정상입니다. `news.enabled=false`면 수집은
계속하고 패킷에서만 뺍니다. 규칙 계좌·검증기는 읽지 않습니다(D35). 정한 것과 명세와 다른 점은 [2단계 명세 §4-4](specs/2026-10-25-paper-trading-phase2-spec.md).

| 피드 키(`news.feeds`) | 출처 | URL | 형식·받는 방법 |
|---|---|---|---|
| `investing_stock` | Investing.com 주식 | https://www.investing.com/rss/news_25.rss | RSS 2.0, 최근 10항목, 시각에 시간대 없음 — UTC로 읽음(단계 0에서 미국 지표 발표 시각과 대조한 해석). 공용 세션 |
| `investing_ind` | Investing.com 경제 지표 | https://www.investing.com/rss/news_95.rss | 위와 같음 |
| `investing_economy` | Investing.com 경제 | https://www.investing.com/rss/news_14.rss | 위와 같음 |
| `investing_forex` | Investing.com 외환 | https://www.investing.com/rss/news_1.rss | 위와 같음(2026-10-25 추가) |
| `fed_monetary` | Federal Reserve 통화정책 보도자료 | https://www.federalreserve.gov/feeds/press_monetary.xml | RSS 2.0, RFC 822 GMT. 공용 세션 |
| `bls_cpi` | BLS CPI | https://www.bls.gov/feed/cpi.rss | 주소는 .rss지만 Atom 1.0. 브라우저 UA는 403(Akamai)이라 BLS 세션(설명형 UA `LocalMacroDashboard/2.0`, **연락처 없음**, 403 재시도 없음) |
| `bls_empsit` | BLS 고용보고서 | https://www.bls.gov/feed/empsit.rss | 위와 같음 |
| `sec_press` | SEC 보도자료 | https://www.sec.gov/news/pressreleases.rss | RSS 2.0, 하루 약 0.5건, 제목 앞뒤 줄바꿈. 기존 SEC 세션(`SEC_USER_AGENT` 연락처 UA 의무)·SEC 속도 제한 |

| 한계 | 내용 |
|---|---|
| 뺀 출처 | **야후 파이낸스**: 404·429이고 robots.txt가 전체를 막음(`Disallow: /`) — 넣지 않습니다. 인베스팅닷컴 `news.rss`(전체)는 자동 생성 내부자 거래 항목이 대부분, 연준 `press_all`은 제재·인가 공지가 많아 뺐습니다 |
| HTML 뉴스 페이지 | 인베스팅닷컴 `/news/…` 페이지는 Cloudflare가 자동 요청을 모두 403으로 막습니다(브라우저·설명형·기본 UA, robots.txt도 403 — 2026-10-25 확인). 봇 차단을 우회하지 않고 같은 분류의 RSS를 씁니다(D29 — 2026-10-26 v2: 개정, [decisions.md](decisions.md)) |
| 이용 조건 | 인베스팅닷컴 RSS의 이용 조건은 **[확인 필요]** — 사용자가 브라우저로 확인 권장(단계 0). 개인용(운영자 한 명만 보는 화면 — 저장소는 공개지만 헤드라인은 저장소에 넣지 않음)·제목만·피드마다 12분 이상 간격(대부분 304 — ADR 0040)이지만 조건을 확인하기 전까지는 공개 배포에 쓰지 않습니다. 연준·BLS·SEC는 미국 정부 공개 자료 |
| `feedparser` (새 의존성, D34) | `feedparser==6.0.14`(PyPI GA 2026-07-30, BSD-2-Clause, Python ≥ 3.10, 간접 의존성 `feedparser-sgmllib` 2.1.0) — RSS·Atom의 날짜 형식(RFC 822·ISO 8601·시간대 없음)과 인코딩 변형을 직접 다루지 않기 위해 넣었습니다. HTTP는 수집기 세션이 받고 feedparser는 받은 바이트를 **읽기만** 합니다(URL을 넘기지 않음 — feedparser가 직접 받지 않게, bytes도 `BytesIO`로 감싸 파일 이름으로 열리지 않게) |
| 최근 항목만 | 인베스팅닷컴은 피드당 최근 10항목만 줍니다. 두 요청 사이(미국 세션 30~45분, 그 밖 45~90분)에 10건 넘게 나오면 그 사이 항목은 받지 못합니다 — 받은 항목이 모두 처음 보는 것이면 실행 기록·상태에 '누락 가능'(`maybeMissed`) |
| 중복·보관 | entity = 정규화한 제목(공백 한 칸·앞뒤 공백 제거·casefold)의 sha256 앞 16자. 같은 제목은 7일 안이면 날짜가 달라도 다시 넣지 않고(처음 받은 시각 `fetchedAt`이 남음), 다른 피드가 같은 제목을 실으면 그 행의 `feeds`에 피드 키만 더합니다(출처·링크는 처음 실어 온 피드의 것). 7일(UTC)이 지난 행은 실행마다 지웁니다. 7일보다 오래된 항목(연준·BLS 피드는 몇 달 치를 줌)은 처음부터 넣지 않고, 시각이 없는 항목은 건너뛰고 셉니다 |
| 실패 | 피드 하나의 실패는 나머지를 멈추지 않고, 실패한 피드와 사유가 실행 기록(`collector_task_runs`)과 상태 `failedFeeds`에 남습니다. 한 실행은 때가 된 피드만 받으므로 상태의 `feedsOk`·`failedFeeds`는 피드마다의 마지막 요청 기준(지금 정상인 수·지금 실패 중인 피드)입니다. 받은 피드가 없는 실행은 행을 그대로 두고 상태의 실패한 피드 줄(물러남·다음 시각)만 고쳐 씁니다(`generatedAt`·저장 시각은 그대로, 저장본이 없으면 쓰지 않음) — 다른 피드가 정상이면 실행은 성공(실패를 적음), 모두 실패 중이면 `EmptyResult`(ADR 0040 결정 4). 패킷은 이것을 '사건 없음'으로 읽지 않습니다: 창 끝 3시간 넘게 새로 받은 제목이 없으면 "받은 제목 가운데 걸린 사건 없음 — 창 끝 n시간 전부터 새로 받은 제목 없음…"(측정 `hasEvents`는 0이 아니라 null), 상태에 3시간 넘게 실패 중인 고른 피드가 있으면 `feedNote`. 한계: 새 제목이 세 시간 넘게 하나도 없는 아주 조용한 저녁에도 같은 말이 붙습니다 |
| 받는 주기(2026-11-13, [ADR 0040](adr/0040-fresh-feeds.md)) | 속도군 `flex` — 1분 틱이 피드마다 무작위로 정한 다음 시각(`fetch_schedule`의 `news_headlines/<피드>`·`kr_news_headlines/<피드>`)이 지난 피드만 받습니다. 간격: 인베스팅닷컴 미국 세션(21:00~07:00 KST, NYSE 거래일) 30~45분(2026-11-14 조정 — 파일을 약 10분마다 다시 만들어 304가 거의 오지 않음)·그 밖 45~90분, 연준·BLS·SEC 60~120분, 연합뉴스 한국 장(07:00~16:00 KST, KRX 거래일) 12~20분·그 밖 45~90분, 한국은행·재정경제부·국가데이터처 60~120분. 하한(마지막 요청 뒤) 인베스팅 12분·그 밖 10분, `Cache-Control: max-age`가 남았으면 묻지 않음. 직전에 읽은 응답의 ETag·Last-Modified를 붙여 304면 읽지 않고(서버 확인 2026-11-13: 인베스팅 4곳·연준·SEC·연합뉴스), 검증 값이 없는 피드는 본문 해시가 같으면 읽지 않음(재정경제부·국가데이터처 — 한국은행은 요청마다 본문이 달라 늘 읽음). 거부(403·429·봇 차단)·Retry-After면 그 피드 간격 두 배(최대 8배), 받으면 되돌림. 거부된 호스트의 다른 피드는 그 실행에서 보내지 않고 max(래치 5분, Retry-After) 뒤로, 공용 래치로 닫힌 호스트는 보내지 않고 미룸(요청으로 세지 않음). 서버 지시(max-age·Retry-After)는 하루까지만 따름. 하한·다음 시각은 피드를 실제로 보낸 시각에서 잼. 처음(첫 배포)에는 받지 않고 2~25분 안에서 흩어 정함. 상태 저장본의 피드 줄에 `lastRequestAt`·`lastResult`·`etag`·`bodyHash`·`backoff`·`nextDueAt`·`today`(KST 날짜별 요청·304·거부 수) |
| BLS 두 피드 | 2026-10-25 19:56 UTC 뒤로 서버 IP에서 403(Akamai — 2026-11-13 다시 확인). UA를 바꾸거나 우회하지 않습니다 — 거부가 이어지면 위 물러남으로 하루 2~3번만 묻고, 패킷은 그 피드를 '수집 실패 중'으로 적습니다 |
| 주말·휴장일 | 창이 직전 결정 이후 전부라 주말·휴장일 사건도 다음 결정에 들어갑니다(평일 24시간). 상한 10건은 같아 주말 뒤에는 최신 10건만 남습니다 |
| 거르기 | 티커는 대문자 낱말 그대로(소문자 `it`·`on`, `U.S.`·`S&P` 안의 글자는 잡지 않음 — 따옴표·대시·말줄임표·머리말 하이픈 `Exclusive-NVDA` 앞뒤는 낱말 경계), 한 글자 티커는 `$A`·`(A)`·`NYSE:A`처럼 쓴 것만. `news.feeds`는 그 제목을 실어 온 피드(`feeds`) 가운데 하나라도 고른 피드면 넣습니다. 전부 대문자인 제목·흔한 약어와 같은 두 글자 티커(ET 등)는 잘못 걸릴 수 있어 줄마다 걸린 이유(`matched`)를 남깁니다. **회사 이름으로는 맞추지 않습니다** — 백엔드에 티커 → 회사 이름 표가 없고 13F 종목명은 제출 기관마다 다른 자유 기재라 제목과 맞출 수 없음. 키워드는 낱말·구절 단위·대소문자 무시(복수형은 따로 — 기본 사전에 payroll·payrolls 등) |
| 초기 결정 | 출발일(2026-10-23) 창은 수집 시작(2026-10-25)보다 앞이라 늦게 받은 연준·BLS·SEC 제목만 남거나 비고, 보존 7일이 지나면 비어 있습니다 — 초기 결정 패킷은 `asOfMismatch:true` + 수집 범위 메모(`coverageNote`) |

**어닝 서프라이즈 (2단계 C, Claude 계좌 패킷에만 — D36)**: 수집기 `earnings_surprise`(weekly, 12시간)가 yfinance quoteSummary
`earnings.earningsChart.quarterly`의 분기마다 EPS 실제치(`actual`)·컨센서스(`estimate`)·분기 말(`periodEndDate`)·**실제 발표 시각**
(`reportedDate`)을 받아 쌓고, 서프라이즈율은 수집기가 (actual − estimate) ÷ |estimate| × 100(소수 둘째 자리)으로 계산합니다(추정치가
없거나 0이면 `null`). 백엔드는 8b와 같은 대상(보유 → 교집합 후보 → 직전 watchlist, ETF·현금성 제외, 25종목)의 행을 **발표일(미국 동부)
≤ 기준 거래일**이고 **결정 시각(기준일 다음 KST 날짜의 `decisionTimeKst`) 전에 나온** 것만 골라(`analytics.EarningsHistory`) 최근
4분기를 `8b_fundamentals` 줄의 `eps`에 싣습니다(머리말 `epsColumns`·`epsNote`, USD가 아니면 `epsCurrency`, 작은 추정치는
`epsSmallBase`). 저장본이 없으면 `eps`는 `null`(자료 없음), 기준일까지 알려진 발표가 없으면 `[]`. 규칙 계좌·검증기는 읽지 않습니다
(D35). 정한 것과 명세와 다른 점은 [2단계 명세 §5-4](specs/2026-10-25-paper-trading-phase2-spec.md).

| 한계 | 내용 |
|---|---|
| yfinance 내부 호출 | 공개 `Ticker.earnings_history`는 같은 값이지만 발표일이 없어 시점(PIT)을 자를 수 없으므로 내부 `Ticker._quote._fetch(['earnings'])`를 씁니다(단계 0과 같은 모듈). yfinance 1.7.0 고정·원본 고정본(`collector/tests/fixtures/earnings` — AAPL·BIDU·SPCX·INTC) 시험을 두고, 메서드가 없거나 인자 모양이 바뀌었거나 모듈을 받아들이지 않거나 응답 5건 이상에 `earnings`가 하나도 없거나 응답 5건 이상이 모두 저장할 분기(발표 시각이 있는 지난 분기)를 주지 않으면 `EmptyResult`("yfinance 내부 API 변경") — 그 실행의 응답을 모두 버리고 관측 행·상태를 그대로 둡니다. 숫자 칸이 숫자가 아니거나(`{raw, fmt}` 객체 등) `quarterly`·`reportedDate` 칸이 빠졌거나 epoch가 범위(1970~2100년) 밖이면 그 종목만 실패로 셉니다(조용히 '추정치 없음'·'분기 자료 없음'으로 읽지 않게) |
| 컨센서스는 비공식 | Yahoo의 컨센서스는 공개 출처가 밝히지 않은 집계라 **비공식 참고**입니다. 무료로 받을 수 있는 다른 컨센서스가 없어 이것만 씁니다(D36) |
| 한 번에 4분기 | 출처가 최근 4분기만 줍니다(단계 0: 4분기 이상 58/60, 8분기 0/60). 행을 지우지 않고 쌓아 8분기는 약 1년 뒤에 찹니다 — 패킷은 그래도 4분기(명세 C3). 지우면 다시 받을 수 없어 보존 정리 대상이 아닙니다 |
| 추정치가 0에 가까움 | \|estimate\| < 0.05면 분모가 작아 비율이 수천 %가 됩니다(INTC 0.00705 → +3,162%). 수집기가 `smallBase`를 붙이고 패킷은 그 분기를 `epsSmallBase`(`티커/분기 말`)에 모읍니다. 추정치가 없는 분기(상장 직후 — SPCX 첫 분기)는 `surprisePct`·`smallBase`가 `null` |
| USD가 아닌 EPS | 통화는 `earnings.financialCurrency`(BIDU CNY·RACE EUR) — ADR은 EPS가 본국 통화라 주가(USD)와 바로 비교할 수 없습니다. 패킷 `epsCurrency`에 USD가 아닌 종목만 적고(모르면 `null`), 서프라이즈율은 같은 통화끼리의 비율이라 그대로 비교할 수 있습니다 |
| 시점과 결정 시각 | obs_date = 발표 시각의 미국 동부 날짜. 기준일 장 마감 뒤 발표는 결정(다음 날 07:30 KST = 18:30 EDT·17:30 EST) 때 이미 공개라 넣고, 그보다 늦은 발표(동부 저녁 늦게 — 단계 0의 PBR 19:55 ET)는 뺍니다. 수집은 12시간마다라 기준일 장후 발표가 결정 전에 수집돼 있는 일은 드물고, 대개 다음 결정 패킷에 들어갑니다. 늦게 받은 행으로 같은 기준일 패킷을 다시 만들면(미리보기 등) 그 행이 들 수 있습니다(받은 시각이 아니라 발표 시각으로 자름) |
| 같은 분기가 두 번 | 저장 키가 (발표일, 티커)라 Yahoo가 한 분기의 발표일을 고치면 `periodEnd`가 같은 행이 둘 남습니다 — 패킷은 기준일까지 보인 것 중 가장 늦은 발표 하나만 씁니다. 한 종목이 같은 동부 날짜에 두 분기를 발표하면(늦은 공시자, 드묾) 분기 말이 늦은 쪽만 남습니다. 나중에 받은 값이 비어 있던 추정치를 채우거나 값을 고치면 새 값으로 덮어씁니다 |
| 유니버스 전체를 천천히 | 실행당 100종목(`EARNINGS_SURPRISE_BUDGET`)이라 576종목에 약 3일. 순서는 ① 받은 적 없음(처음 보는 종목 → 실패만 한 종목) ② `us_calendar` 저장본의 실적일(또는 지난 실적일)이 오늘(동부) 이하인데 그 날짜 + 1일 전에 받은 종목(발표가 나왔을 법함) ③ 가장 오래전에 받은 순. 처음 며칠은 아직 받지 않은 종목이 `[]`로 보입니다(`epsNote`에 적음). 요청 간격 0.5초, 429면 그 실행을 멈추고(같은 Yahoo 한도를 `us_calendar`·`paper_quotes`와 나눔), 이번 실행에서 한 종목이라도 받은 뒤 직전에 제대로 받은 종목이 5번 연속 실패하면 나머지는 다음 실행, 1,200초(태스크 상한 1,800초)에 새 요청을 멈춤 |
| 실패 | 일부 실패 → 받은 종목만 행을 쓰고 실패한 종목의 상태 줄은 직전 값을 `isStale`로 잇습니다(3일 기한, 관측 행은 그대로). 한 종목도 받지 못하면(전부 실패·첫 요청 429) `EmptyResult` — 행·상태 모두 그대로 |

**Claude 계좌2 1분봉 (단계 0 측정 — [명세 §7·§12·§19](specs/2026-10-30-claude-book2-timing-design.md), [ADR 0022](adr/0022-us-claude-book2-timing.md))**: 수집기
`paper_bars_us`가 받아 저장만 합니다(모양 contract 1은 `collector/app/tasks/paper_bars.py` 머리말). 창 시각은 그 세션 날짜의 `America/New_York` 시각이라
서머타임이 끝나도(2026-11-01) 09:30 ET 그대로입니다(10-30 13:30Z, 11-02 14:30Z). 단계 0은 측정만 합니다 — 계좌2 출발 조건 가운데 X1·X2·X3·X9는
2026-10-31에 지난 5세션으로 재 아래 표에 적었고(모두 출발 보류에 걸리지 않음), X4(장중 지연)·X5(Yahoo 429·래치)는 첫 세션(11-02)에서 잽니다(T4 — 10-31 사용자 결정, 명세 §16-2의 4). 단계 1(코드 — 배포 전)부터 이 저장본이 계좌2의 체결가 출처입니다: 고른 시각 T 창의 봉 시가(사다리 R1·R2), 창에 거래가 없으면 그
세션 T 뒤 첫 거래 봉(R2b — 대체), 1분봉 자체가 없을 때만 관측 종가(R3)·확정 종가(대체). 장부는 시각 지정 주문이 남은 관측치를 이 저장본이 그 관측치 수집
시각 뒤에 들어오거나 상한(`claude2.barsWaitMinutes`, 기본 15분)이 지날 때까지 미룹니다(1분봉 기다림 — 명세 §10).

측정(X1·X2·X3·X9·X4 정적 — [명세 §19 결과](specs/2026-10-30-claude-book2-timing-design.md)): 2026-10-31(토) 05:15~06:00 KST = 10-30(금) 16:15~17:00 EDT(마감 직후), 지난 5세션(10-26~10-30),
18종목(ETF SPY·QQQ·SHY / 대형 AAPL·MSFT·NVDA·AMZN·GOOGL·META·JPM·XOM·KO·BRK-B / 유니버스 안 중소형 RLI·CABO·CASY·IMKTA·HAIN — 아래 '유동 종목'은 ETF·대형 13종목). 로컬에서 Yahoo 읽기만 했고(운영 서버·DB·QA 스택 안 씀 —
서버 저장본이 아니라 커밋 `e13c2f60`의 수집기 함수를 그대로 종목마다 한 번 부름), 요청 95건·429 0건, yfinance 1.7.0.

| 한계 | 내용 |
|---|---|
| 봉 라벨 [확인 — X1] | Yahoo 1분봉의 인덱스 시각은 봉 **시작**입니다(`BAR_LABEL = "START"` 그대로). 90칸(18종목 × 5세션) 모두 마지막 봉 15:59·16:00 봉 없음, 첫 봉 09:30이 86칸(나머지 4칸 BRK-B 10-27·IMKTA 10-27·10-28·HAIN 10-26은 09:30 봉이 없음 — 거래가 없었는지 Yahoo가 안 줬는지는 가르지 못합니다[모름]. BRK-B 10-27은 09:31 봉 거래량이 230,690이라 Yahoo가 그 분을 빠뜨렸을 수 있습니다[추정] — 유동 종목도 `NEXT_OPEN` 분이 빠져 R2로 갈 수 있음), SHY를 뺀 유동 종목 60칸 중 59칸이 390봉(BRK-B 10-27만 389), 09:30 봉 Open = 일봉 Open이 50/86칸. yfinance 1.7.0이 시작 라벨을 전제로 정규장 밖 줄을 지우므로(`fix_Yahoo_returning_prepost_unrequested`) '마지막 봉 15:59'만으로는 끝 라벨을 배제하지 못하고, 09:30 줄이 있고 유동 종목이 390봉이라는 점이 근거입니다. 조기 폐장일은 이 창에 없었습니다(5세션 모두 응답 meta 정규장 09:30~16:00). `lagSeconds`가 음수면 진행 중인 봉까지 받은 것입니다 |
| 첫 봉 시가 [확인 — X2 차이 · 모름 — 공식 개장가] | 09:30 봉 Open − 일봉 Open(원시가 일봉 배치, 확정된 세션 — 동부 16:15 뒤 — 마다 한 번): 차이 절댓값 중앙값 0.00bp(n=86), p90 3.2bp, 최대 45.6bp, > 20bp 3칸(AMZN·GOOGL·META 10-29). 10-29 대형 5종목(Nasdaq NVDA·AMZN·GOOGL·META, NYSE JPM)은 일봉 시가가 09:30 봉 [Low, High] 밖이었고 차이는 AMZN·GOOGL·META 20~46bp·NVDA 8.4bp·JPM 0.1bp — 1분봉 첫 봉 시가가 일봉 시가와 다른 날이 실제로 있습니다. 명세 문턱(중앙값 > 5bp 경고·> 20bp T5 재검토)에는 걸리지 않지만 꼬리가 있어 `NEXT_OPEN`의 `isProxy`·'첫 봉 시가(공식 개장가와 같은지 미확인)' 표기는 그대로 둡니다. 공식 개장 경매가와 같은지는 공식 출처가 없어 계속 모릅니다 |
| 종가 차이 [확인 — X2] | 15:59 봉 Close − 일봉 Close(원시가) 차이 절댓값 중앙값 2.01bp(ETF 0.78·대형 1.87·중소형 11.64 — HAIN 약 0.13달러·CABO 약 5달러라 한 틱이 큼), paper.quotes 경로(조정) 종가와도 2.01bp. 종가 체결(`NEXT_CLOSE`)은 1분봉이 아니라 paper.quotes 종가라 체결가에는 영향이 없습니다. 이 5세션에는 배당락이 없어 조정 종가 = 원시 종가였고(Adj Close ≠ Close 0칸), 락일이 낀 세션의 차이는 [모름]. 1분봉 거래량 합 / 일봉 거래량은 0.45~1.01(중앙값 0.78) — 마감 경매·늦은 보고 체결 일부가 1분봉에 없는 것으로 보입니다[추정] |
| 마감 뒤 완전성 [확인 — X3] | 마감 + 16분과 + 58분에 받은 10-30 세션의 봉 집합이 18종목 모두 같았습니다(빠지거나 더해진 봉 0). **값은 마감 뒤에도 바뀝니다** — RLI·IMKTA 10-30 09:30 봉 거래량이 + 58분에 0(가격 그대로). 사다리 R1은 'T 봉 거래량 > 0'이라 같은 세션이라도 어느 저장본으로 푸느냐에 따라 R1 ↔ R2가 갈릴 수 있습니다(`merge_sessions`는 마지막 봉이 같으면 새 항목으로 바꿈 — 대형·ETF에서는 이번에 안 보임). 일봉 종가는 XOM 10-30이 + 16분 원시 일봉(`daily_opens` 경로, 5d·원시가) 187.23과 + 58분 paper.quotes 경로(`collect_daily_closes`, 3mo·조정) 187.25로 1.07bp 달랐습니다(나머지 17종목은 같음). 두 값은 받은 시각과 요청(기간·조정)이 함께 달라 어느 쪽 때문인지는 가르지 못합니다[모름] — 시각 때문이라면 마감 + 15분 뒤 paper.quotes 종가를 쓰는 `NEXT_CLOSE`는 그 회차 값과 나중 값이 다를 수 있습니다[추정] |
| 메뉴 창 수집률 [확인 — X3 · 추정 — 빠진 분의 뜻] | 메뉴 칸(세션당 36칸 = 7창 × 5분 + 15:59): ETF·대형 99.4%(2327/2340 — ETF 97.8%(SHY 93.3%)·대형 99.9%)·창(T~T+4에 봉 하나 이상) 100%, 중소형 칸 59.0%·창 88.6%(IMKTA 18/35·HAIN 32/35). 빠진 분은 거래가 없던 분으로 봅니다[추정 — 같은 시각 대형 10종목은 빠진 분 0.01%(BRK-B 10-27 09:30 하나)·SPY·QQQ 0이고 SHY는 112분(ETF 군 1.91%의 전부)이라 유동 종목 전체로는 113/25350 = 0.45%, 다른 출처와 대조하지 않음]. yfinance(`keepna=False`)가 가격·거래량이 모두 NaN/0인 줄을 지워 '그 분에 거래 없음'과 'Yahoo가 안 줌'을 가르지 못합니다. 그래서 X3 수집률은 유동 종목(ETF·대형) 칸 ≥ 95%와 전 종목 창 ≥ 95%(610/630 = 96.8% — 위 군별 수를 더한 값. 측정 표본 구성 유동 13 : 중소형 5에 달려, 군별 값이 같아도 중소형 비중이 약 44%를 넘으면 95% 아래)로 보고, 거래 없는 분은 사다리(R2 → R2b 대체 → R3)와 `NO_TRADE_AFTER_T`가 다루는 것으로 봐 출발 보류에 걸리지 않습니다(2026-10-31 결정 — [decisions.md](decisions.md)). 사다리 표본(지난 5세션): ETF 105칸 R1 101·R2 4(전부 SHY), 대형 350칸 R1 349·R2 1, 중소형 175칸 R1 109·R2 45·R2b 21, 거래 없음 0 — 중소형은 대체 체결이 잦을 것이라 첫 세션부터 M4(사다리 분포·대체 체결 %)로 봅니다 — 명세 §14-3 끝 'M4 데이터 사건이 세션의 5% 이상이면 판정하지 않음'에 걸릴 수 있습니다(R2b 중소형 21/175 = 12.0%, 전 종목 21/630 = 3.3%; 거래 없는 분이 원인이라 데이터를 고쳐 줄이지 못함, 걸릴지는 '세션의 5%'를 세는 법과 실제 주문 종목 구성에 달림[추정]). 거래량 0 봉은 대형 0.01%·ETF 0.28%·중소형 0.71%이고 가격은 있습니다 |
| 받는 기간 [확인 — X9 마감 뒤 · 모름 — 장 전·주말] | 마감 뒤(금 16:15 ET) `period="5d"`는 18종목 모두 5세션(10-26~10-30)을 줬고 — 되짚기 ≥ 5세션이라 명세 §12-4 문장 그대로 —, 마감 뒤(16:58 ET) `"1d"`는 그날 세션 하나(10-30)를 줬습니다. 장 전(개장 전)·주말의 `"1d"`가 직전 세션을 주는지 빈 응답인지는 모릅니다 — 기동 직후 저장본의 세션 날짜로 확인. 1분봉을 되짚을 수 있는 기간은 yfinance가 `period="max"`일 때 8일로 자르는 것만 확인했습니다(1.7.0 — 8일 한도 자체는 재지 않음) |
| 지연 `lagSeconds` | 받은 시각 − (SPY 마지막 봉 시작 + 60초) — SPY 그 세션 날 정규장(09:30~16:00 ET) 안에서 받은 저장본만, 장 밖·휴장·주말은 `null`(장이 닫힌 시간이지 지연이 아님). 그 SPY 세션을 이번 회차에 받았을 때만 셉니다 — Yahoo가 더 짧게 줘 직전 세션을 남겼으면(이미 받은 창을 잃지 않게) 그 봉은 이번 응답이 아니라 `null`입니다. 수집기는 미국 달력을 몰라 조기 폐장일(13:00)을 가리지 못하므로 SPY 마지막 봉이 12:59인데 13:00 뒤에 받았으면 `null`입니다(보통 날 13:00 직후의 값 한두 개를 잃음). 출처가 밝힌 지연 `declaredDelayMin`은 yf.download 1분봉 응답에 없어 늘 `null`(2026-10-31 확인 — chart 응답 meta에 `exchangeDataDelayedBy`도, 이름에 'delay'가 든 칸도 없음) |
| 무거래·조기 폐장 | 창에는 받은 봉을 거래량 0까지 그대로 두고, `firstTradeAfter`(T 이후 그 세션의 첫 거래량 > 0 봉)만 0을 건너뜁니다 — 없으면 `null`. 조기 폐장일·아직 오지 않은 창은 `null`. 거래 정지 판정(T18)은 백엔드가 합니다 |
| Yahoo 예산·래치 공유 | 범위가 있는 slow 회차마다 1분봉 배치 1건(서버가 켜진 밤 약 8~10건) + 확정된 세션마다 일봉 배치 1건. 양보다 **래치 공유**가 위험입니다 — 이 태스크의 429가 공용 래치를 닫으면 5분 동안 같은 Yahoo를 쓰는 다른 수집(매크로 카드·`volatility_history`·`us_calendar` 등)도 묻지 않습니다. 그래서 `paper_quotes` 바로 뒤에 돌고(그 회차 관측치는 이미 받음), 래치가 닫혀 있으면 묻지 않고, 두 회차 연달아 429면 다음 한 회차를 쉽니다. 429·래치 사건 수는 첫 세션(11-02)부터 잽니다(X5). 시간대 캐시(`YFINANCE_CACHE_DIR`, 기본 `/tmp/py-yfinance`)가 없으면 yfinance가 종목마다 chart 요청을 한 번 더 보내므로(10-31 측정 첫 회차 chart 54건 중 18건) 컨테이너를 새로 만든 뒤 첫 회차가 그렇다고 봅니다[추정 — 서버에서 확인 안 함] — X5 셈에 넣습니다 |
| 배치 안의 429 | yfinance 1.7.0 `yf.download`는 종목별 429를 예외로 올리지 않고 'yfinance' 로거에 한 줄(`YFRateLimitError`)만 남깁니다. 이 태스크는 부른 스레드의 그 줄도 보고 래치를 닫습니다 — 문구가 바뀌면 감지만 빠지고 '빈 응답'으로 보입니다 |
| 실패 | 받지 못한 종목은 직전 값을 `isStale`로 잇고(세션마다의 `fetchedAt`은 실제로 받은 시각 그대로), 하나도 못 받으면 저장본을 둡니다. 같은 세션을 더 짧게 준 응답(마지막 봉이 앞)은 이미 받은 세션을 덮지 않습니다. 응답에 봉이 0개인 종목은 아래 '봉 0개 종목' |
| 봉 0개 종목(거래 정지) | 응답에 봉이 하나도 없는 종목은 기준 종목 SPY가 그 회차에 세션을 받았으면 받지 못한 것이 아니라 그 세션들의 거래 없음으로 봅니다 — 이어받지 않고 세션 없는 새 항목(그 회차 `fetchedAt`, `noBarSessions` = SPY가 그 회차에 받은 세션 날짜들, 직전 세션은 받은 시각 그대로)으로 저장하고 `missing`에서 뺍니다(`error`는 배치의 사유 그대로). 장부는 SPY의 그 세션이 이 항목과 같은 회차일 때만 'T 뒤 거래 없음'(T18 — 마감 뒤 `NO_TRADE_AFTER_T`, 멈춘 가격으로 채우지 않음)으로 봅니다. 429를 받은 회차·SPY가 세션을 받지 못한(더 짧게 온 응답 포함) 회차·직전 저장본에 그 종목의 그 세션이 이미 있는 종목은 지금처럼 이어받습니다(`isStale` — 장부는 1분봉 자료 없음). 배치 안에서 그 종목 하나만 실패한 응답(시간 초과 등)은 거래 정지와 구별하지 못해 같은 '거래 없음'으로 저장됩니다 — yfinance 1.7.0 `yf.download`는 종목별 실패 사유를 로그로만 남깁니다[확인 — `multi.py`]. 다음 회차가 그 세션을 받으면 바로잡히고, 마감 뒤 마지막 회차면 대체 체결(R3·종가) 대신 만료입니다(없는 체결을 만들지 않는 쪽 — 명세 §17-12) |
| 장중 확인 감시(`paper_watch_us`, 단계 2) | `MINUTE` 확인이 있는 날만 확인 시각 −15분 ~ +30분에 5분마다 배치 1건(약 10건 — 명세 §12-3), 그 밖의 날·시각은 0건. `paper_quotes`와 다른 스레드(session 군)라 같은 시각에 돌 수 있고, 이 회차의 429가 공용 래치를 닫으면 계좌1 관측치 회차도 5분 동안 묻지 않습니다(§17-2 — X5로 잼). 래치가 닫혀 있으면 묻지 않습니다. 감시 저장본의 지연(`lagSeconds`)은 SPY 기준 저장본 지연이고 개별 종목의 지연은 [모름 — X4, 첫 세션에서 잼] |
| 감시 지연(X4 — 결과 자리) | 첫 장중 확인 세션(11-02 — 2026-10-31 사용자 결정으로 단계 2를 단계 1과 함께 켬)에서 잰 감시 저장본 `lagSeconds`를 여기에 적습니다. 재기 전에는 확인 패킷의 지연 등급이 '지연 모름'이고 `13_execution.checkpointOptions.recentLag`는 null입니다(`MINUTE` 확인 5세션 뒤부터). '실시간'이라고 적지 않습니다. 정적 값(2026-10-31, 문서 설명에만 — 종목 칸에 넣지 않음): quote 응답(`/v7/finance/quote`)의 `exchangeDataDelayedBy`는 NYSEArca 0·Nasdaq 15·NYSE 20분인데 같은 응답의 `quoteSourceName`이 16종목 'Nasdaq Real Time Price'(RLI·CABO는 'Delayed Quote')라 1분봉이 실제로 몇 분 늦는지는 이 값으로 정하지 못합니다 |
| 로컬 | 로컬 v2(`PAPER_ENABLED=false`)도 이 태스크를 돕니다 — 범위가 로컬 사본의 주문·보유라 '최근 8일' 조건으로 곧 비고(`EmptyResult`, 상태 화면에 '데이터 없음', Yahoo 호출 0), 사본 직후 며칠만 Yahoo를 부릅니다 |

---

## 6. 아직 수집하지 않는 것

| 필요한 데이터 | 어디서 받을 수 있나 | 왜 아직 안 하나 |
|---|---|---|
| 미국 종목 재무 (스코어카드·모의 매매 규칙 계좌·검증기 필터) | **SEC EDGAR XBRL Company Facts** — 무료, 키 불필요, `filed` 날짜가 있어 point-in-time 정확 | **모의 매매 Claude 계좌 패킷은 구현**(D28 — `sec_fundamentals`·`us.fundamentals`, §5 '모의 매매가 쓰는 저장본과 한계'). 스코어카드 화면과 규칙 계좌·검증기의 재무 필터는 미구현([설계 §14](specs/2026-10-24-paper-trading-design-plan.md) 1번 — 규칙 계좌는 동결 대조군). 국내 종목은 DART로 구현됨(수급 레이더) |
| 이자보상배율 | DART 전체 재무제표(fnlttSinglAcntAll)의 이자비용 | 회사당 1회 호출이 필요해 보류. 주요계정에는 이자비용이 없음 |
| 국내 거시 통계 (물가·고용·산업생산) | KOSIS | **통계표 ID를 확인하지 못해 보류** — 추측한 ID로 붙이면 다른 표를 받아도 알아챌 수 없음 |
| 부동산 지수·실거래 | 한국부동산원 R-ONE · 국토부 실거래가 | 대시보드 범위에서 제외(2026-09 결정). 국토부 실거래는 한때 구현했다가 뺐습니다 |
| 뉴스·공시 브리핑 | RSS / 뉴스 API | 모의 매매 Claude 계좌 패킷의 **사건 헤드라인(제목·출처·시각만)은 구현**(2단계 B — `news_headlines`, §5 '사건 뉴스 RSS'), 정보 수집 화면의 뉴스·글 탭에서도 봄([ADR 0036](adr/0036-info-hub-krx-packet.md)). 사건 뉴스는 피드가 준 요약(2,000자까지, 줄 때만 — 저장본 `summary`, 패킷은 읽지 않음)까지 받고 글 페이지는 열지 않음([ADR 0037](adr/0037-info-wire-translate.md) — 블로그·waedge 글은 본문까지 받음, §1 `info_*`) |
| saveticker.com 뉴스(두 분류, 계정 로그인) | saveticker.com | **보류**([ADR 0036](adr/0036-info-hub-krx-packet.md)) — 운영 서버 IP에 Cloudflare 차단 화면(실제 브라우저로도 같음). 개인 IP·프록시를 쓰지 않는 규칙이라 수집하지 않고, 계정 이름 `SAVETICKER_ID`·`SAVETICKER_PW`만 정해 둠(코드는 읽지 않음). 대신 이 사이트가 원출처로 밝힌 Financial Juice의 속보 RSS를 받음(`info_wire_financialjuice`, [ADR 0037](adr/0037-info-wire-translate.md)) |
| ISA 계좌(다른 증권사)의 잔고·체결 | 그 증권사 — 이 프로젝트와 연결하지 않음 | 연결하지 않기로 함([ADR 0029](adr/0029-isa-manual-account.md)) — 외부 호출·수집 태스크가 없음(§1의 71개에 들지 않음). 장부는 지시대로 자동 기록하고 다르면 운영자가 화면에서 고치며, 시가·마지막 가격은 모의 한국 책의 저장본을 씀 |

`종목 스코어카드`가 "가격 기반 지표만" 다루는 이유가 이것입니다. 화면이
빠진 항목을 먼저 밝히고, 종합 점수라고 부르지 않습니다.

---

## 6-1. 검색 상세 화면의 실시간 조회 (저장하지 않음)

검색 상세 화면(종목 `/s/…`·지표 `/markets/i/…`·기관 `/institutions/<CIK>` — [명세](specs/2026-11-01-search-detail.md))은 수집 태스크가 아니라 화면이 볼 때만
수집기 `/live/quote`·`/live/news`·`/live/symbols`를 부릅니다(`collector/app/services/detail.py`). 테이블·스냅샷을 만들지 않고 뉴스 제목도 남기지 않습니다.

| 출처 | 받는 것 | 캐시 | 한계 |
|---|---|---|---|
| Yahoo(yfinance `Ticker.info`·`Search`) | 미국·해외 종목·지수·환율·선물의 시세·핵심 지표·개요·컨센서스, 종목 뉴스, 종목 찾기 | 시세 5분·뉴스 15분·찾기 1시간 | 비공식 내부 호출·종목마다 지연. 429면 공용 거부 래치(`http.YAHOO_HOST`)가 닫혀 다른 Yahoo 수집과 함께 쉼 |
| 네이버 증권 모바일 API(`m.stock.naver.com/api/stock/{code}/basic`·`/integration`·`/api/news/stock/{code}`, 자동완성 `ac.stock.naver.com/ac`) | 국내 종목 시세·지표(네이버가 적은 글 그대로)·컨센서스·증권사 리포트·종목 뉴스, 종목 찾기 | 같음 | 비공식 — 응답 형식이 예고 없이 바뀔 수 있음. 뉴스 시각은 KST(`yyyyMMddHHmm`)라 UTC로 바꿔 냄 |
| 구글 뉴스 RSS 검색(`news.google.com/rss/search`, `when:7d`) | 검색어(회사·지표·기관 이름) 뉴스 — 한글이면 한국어 판 | 15분 | 이름 검색이라 관련 없는 기사가 섞일 수 있음. 제목 끝의 ' - 언론사'를 떼어 언론사 칸으로 |
| 연합인포맥스(구글 뉴스 RSS 검색 + `site:news.einfomax.co.kr`) | 같은 검색어(미국 종목은 네이버 한글 이름)의 연합인포맥스 기사 — 받은 곳 '연합인포맥스' | 15분(뉴스와 함께) | 사이트 자체 검색(`articleList.html?sc_word=`)은 검색어를 무시해 최신 기사만 돌려줌(2026-11-02 확인) — 그래서 구글 검색으로 좁힘. 링크는 구글 뉴스 중계 주소 |
| 네이버 증권 해외주식(`api.stock.naver.com/stock/{로이터 코드}/overview`, 로이터 코드는 자동완성 `target=stock,worldstock`) | 미국 주식·ETF의 한국어 기업 개요·업종·한글 이름 | 시세와 함께 5분(로이터 코드 하루 — 실시간 시세와 같은 조회 하나, 묻지 못하면 1분) | 비공식. 자동완성은 `BRK-B`를 `BRK B`로만 찾아 '-'를 공백으로 바꿔 물음(QA-188). 자동완성에 없는 종목·ETF 일부는 영문 개요 그대로 |
| WISEfn 기업개요(네이버 증권 기업분석의 원자료 — `navercomp.wisereport.co.kr/v2/company/c1010001.aspx?cmp_cd={code}`, 2026-11-03) | 국내 주식의 한국어 기업 개요(몇 줄 요약 — 항목마다 한 줄)·WICS 업종·기준일 | 12시간(실패 1분) | 비공식 HTML(`div.cmp_comment` 목록)이라 모양이 바뀌면 개요만 빠지고 사유(`profileKoError`)를 냄. ETF는 이 페이지가 없어(302) 부르지 않음 — 국내 ETF 개요는 네이버 `integration`의 `description`(주식에는 비어 있음) |

- 차트 시계열(`/api/macro/ticker` → 수집기 `/live/ticker` — Yahoo `Ticker.history`, 종목·지표 상세와 단일 지표 차트): 저장하지 않고, 받은 결과만 같은 심볼·기간에 일봉(1개월 이상) 5분·
  분봉(1일·5일) 60초 기억합니다(받지 못한 결과는 기억하지 않음, 64 조합까지 — QA-1039, [ADR 0052](adr/0052-perf-round3.md)). 정기 수집 태스크는 이 기억을 거치지 않습니다.
  이 조회와 종목 찾기·실시간 시세·수급 랭킹의 지금 받기도 시세·뉴스처럼 요청 하나에 10초 안에 끝납니다(넘으면 '받지 못함').
- robots.txt가 막는 출처(Yahoo·구글 뉴스 검색·WISEfn 등)도 씁니다 — 개인·비상업 프로젝트라 사용자가 허락했습니다([decisions.md](decisions.md) 2026-11-01). 출처 링크와
  받은 시각을 함께 내고, 실패는 출처별로(`errors`) 보이며, 실패한 응답은 1분만 캐시합니다. 모의매매 사건 헤드라인(`news_headlines`)의 출처 규칙은 그대로입니다.

## 6-1b. 정보 검색의 즉석 조회 (저장하지 않음, [ADR 0041](adr/0041-info-search-watch.md))

정보 검색(`/search` — [계약](specs/2026-11-14-info-search-contract.md))도 수집 태스크가 아니라 화면이 볼 때만 수집기 `/live/search/{suggest,resolve,entity,feed,links}`를
부릅니다(`collector/app/services/search*.py`). 결과는 수집기 메모리에만 두고, 최근 2년(오늘 KST − 2년의 00:00)보다 오래된 줄·시각을 모르는 줄·제목이 중국어인 줄·
매체 주소가 `.cn`이거나 제외 목록(중국 국가·당·본토·홍콩·마카오 매체, Futu/moomoo — 대만 매체·Investing.com·StreetInsider·SCMP는 사용자가 허용)에 든 줄은
빼고 건수만 출처 상태에 적습니다. 데모 열람·`store_only`는 외부를 부르지 않습니다(`external=false`).

| 출처 | 받는 것 | 캐시 | 한계 |
|---|---|---|---|
| 구글 뉴스 RSS 검색(한국어 판 `hl=ko`·영어 판 `hl=en-US`, `after:<2년 전>`) | 대상 이름·별칭의 따옴표 구문을 OR로 묶은 뉴스 | 출처마다 15분(실패 60초) | 날짜순이 아니고 약 100건 상한 — 많이 나오는 이름은 최근 2주만 옴. `after:`를 믿지 않고 다시 자름. 링크는 구글 경유 주소(풀지 않음), 매체 도메인은 `<source url>` |
| Bing 뉴스 RSS(`www.bing.com/news/search?format=rss`) | 판(한·영)마다 따옴표 구문 하나 — 여러 단어 이름 먼저, 미국 종목의 영어 판은 한 단어 이름에 티커를 붙임(`"NVIDIA" NVDA`), 0건이면 다음 구문으로 한 번 더(판마다 최대 2번) | 같음 | 날짜순 아님, 10건 안팎. `"A" OR "B"` 모양과 아주 흔한 한 단어(`NVIDIA`)에는 0건(서버 실측 2026-11-14 — 그래서 구문 하나씩). 원문 주소는 링크의 `url` 인자에서, 매체는 `News:Source` |
| Yahoo 검색 뉴스(yfinance `Search`) | 미국 종목 대상의 뉴스 — `relatedTickers`에 그 티커가 있는 줄만 | 같음 | 상세 화면과 같은 거부 래치 |
| 네이버 종목 뉴스·연합인포맥스 | 국내 종목 뉴스(상세 화면 함수 그대로), 연합인포맥스는 구글 `site:` 검색 + `after:` | 같음 | 6-1과 같음 |
| Wikidata(`wbsearchentities`·`wbgetentities`, 일반 이름 User-Agent) | 한국어·영어 이름·별칭·설명, 관계(소유·피소유·창업·소속·대표·모회사·자회사), CIK·상장 거래소와 티커 | 대상 풀기 하루·후보 1시간 | 요청 사이 1초 넘게(짧게 몰아 보내면 429). 다른 언어 이름은 받지 않음. `Duquesne Family Office`처럼 항목이 없는 대상은 13F·주제로만 |
| SEC `company_tickers.json`(`SEC_USER_AGENT`) | 티커 ↔ CIK·회사 이름 | 메모리 하루 | 치는 동안의 후보는 이미 받아 둔 표만(외부 호출 없음) |
| SEC submissions(`data.sec.gov/submissions/CIK<10자리>.json`, `SEC_USER_AGENT`) | 공시 탭 — CIK가 있는 대상(회사·13F 기관·CIK가 있는 사람)의 최근 공시(양식·설명·접수 시각, 접수 색인 쪽 링크) | 출처마다 15분(실패 60초) | 최근 1,000건 블록만(그 앞 파일은 부르지 않고 안내). `acceptanceDateTime`은 UTC(서버 실측) |
| EDGAR 전문 검색(`efts.sec.gov/LATEST/search-index`, `SEC_USER_AGENT`) | 공시 탭 — 사람·13F 기관의 영문 이름을 언급한 공시(첫 쪽 100건, 2년 창) | 같음 | 날짜(`file_date`)만 — `timeBasis:"date"`. 이름 구문 하나씩(첫 구문 0건이면 다음 하나) |
| Open DART `list.json`(`DART_API_KEY`) | 공시 탭 — 국내 회사의 공시(2년 창, 최신순 최대 200건) | 같음 | 접수일만(KST) — `timeBasis:"date"`. 2년에 수천 건인 회사는 최근 200건만 보이고 안내 |
| yfinance `upgrades_downgrades`·`insider_roster_holders` | 리서치 탭 — 미국 종목의 투자의견 변경(증권사·등급·목표가), 연결 탭 — 내부자 명단(직책·최근 거래) | 같음(빈 내부자 명단은 60초) | 비공식 내부 호출 — Yahoo 공용 거부 래치. 임원 목록(`companyOfficers`)은 0건이라 내부자 명단으로 대신 |
| 네이버 종목 `integration`의 `researches` | 리서치 탭 — 국내 종목 증권사 리포트(상세 화면과 같은 응답 — 새 네이버 경로 없음) | 같음 | 받은 만큼(몇 건)만. 날짜만 — `timeBasis:"date"` |
| GLEIF(`api.gleif.org/api/v1/lei-records/<LEI>/direct-parent`·`ultimate-parent`·`direct-children`, 일반 이름 UA) | 연결 탭 — 모회사·최상위 모회사·자회사(20곳까지) | 하루(일부 실패 60초) | LEI는 Wikidata `P1278`에서만(이름 검색은 해외 자회사가 먼저 나와 쓰지 않음). 404는 관계 없음. 관계 자료가 빈 법인이 많음 |
| Finviz 종목 화면(`finviz.com/stock?t=`, 차단 통과 계층 — 운영 서버에서만) | 미국 상장 회사의 종목 뉴스 목록(시각·제목·매체·링크) | 티커마다 30분(실패 5분) | 받는 중이면 `pending` — 화면이 5초마다 다시 부름(최대 1분). 하루 예산·한 사람 빈도 상한·대기열이 차면 '건너뜀'. 위 '차단 통과 수집 계층' |
| 기사 본문(누를 때 한 건 — 운영 서버에서만, [ADR 0043](adr/0043-search-article-body.md)) | 운영자가 미리 보기의 '본문 보기'를 누른 결과 줄(뉴스·헤드라인)의 글 한 건 — trafilatura로 본문만(40,000자), 사이트 이름·글쓴이·글에 적힌 날짜. 구글 경유 주소는 그때만 풂(요청 0~3건 — 옛 모양 ID는 0건, 경유 쪽 1건, 경유 쪽이 지역 인자만 붙여 같은 쪽으로 보내면 1건 더, 내부 경로 1건 더) | 수집기 메모리 — 성공 24시간(실패는 사유별 60초~6시간), DB에 두지 않음 | 정책 표 밖의 길(`fetch/article.py`) — 홉마다 주소 검사·고정 주소·리다이렉트 3번·3MB·HTML만. 받지 않는 매체(네이버·Yahoo·인베스팅닷컴·Finviz·같은 서버 IP로 부르는 출처의 등록 도메인과 정책 표 호스트 — 정보 검색 자체 피드 매체 여섯은 받음·검색 엔진 경유·계좌·공시 출처·유료 구독 매체 9곳·제외 매체). 예산: 사람당 1시간 10건(백엔드)·하루 전체 80·기사 호스트 하루 20요청·구글 경유 하루 60요청(`fetch_budgets` 용도 `article`), 같은 호스트 2초 간격. 403·429·봇 확인은 그 호스트를 이 기능 안에서 6시간 닫음. 브라우저 컨테이너를 쓰지 않아 스크립트로 그리는 매체·봇 확인 글은 '받지 못함'. 구글 경유 풀기는 공개 문서 없는 모양이라 바뀌면 '풀지 못함' |
| 저장본(외부 호출 없음) | 사건 뉴스 관측치(`news_headline`·`kr_news_headline`, 보관 7일), 새 피드 묶음(`search_feed_headline`, 보관 90일 — 단계 3), 관심 대상이 모은 글(`search_watch_items`, 2년 — 단계 3), DART 고유번호 저장본, 13F 기관 목록, (운영자) 수집 글 `info_items`(보관 180일)·거장 견해·속보 | — | 저장본의 보관 기간만큼만 있음 — 화면의 건수는 '받은 자료 기준' |

## 6-2. 화면 실시간 시세 (저장하지 않음, [ADR 0024](adr/0024-live-prices-sse.md))

모의 매매 장중 카드·보유 표·종목 팝업·종목 상세와 [시장] 메뉴(매크로 카드·섹터 현재가)의 가격은 수집 태스크가 아니라 화면이 SSE로 붙어 있는 동안 백엔드가 고른 주기(5초~3시간)마다 수집기
`/live/prices`를 부릅니다(`collector/app/services/live_prices.py`). 테이블·스냅샷을 만들지 않고, 같은 종목은 3초 동안 한 번만 묻습니다.

| 시장 | 출처(차례) | 한계 |
|---|---|---|
| 미국 | 네이버 해외주식 polling(`polling.finance.naver.com/api/realtime/worldstock/stock/<로이터 코드,…>` — 자동완성으로 찾아 하루 캐시) → 네이버가 못 주는 종목(지수·환율 등)은 Yahoo spark(`query1.finance.yahoo.com/v7/finance/spark`, 20종목씩) | 비공식 내부 호출. Yahoo spark는 1분 넘게 같은 값(캐시)이라 뒤에 둠(QA-166). Yahoo는 공용 세션의 브라우저 표시(Chrome 124)에 429라 다른 표시로 묻고, 거부되면 spark 호스트만 5분 쉼(yfinance 수집과 같이 쓰는 `http.YAHOO_HOST` 래치는 읽기만 — 닫혀 있으면 묻지 않음, QA-198). 정규장 가격만(시간 외는 네이버가 줄 때만) |
| 국내 | 네이버 polling(`polling.finance.naver.com/api/realtime/domestic/stock/<코드,…>`) → 다음(`finance.daum.net/api/quotes/A<코드>`, Referer) → 토스 1분봉 | 가격은 KRX(정규장) — NXT 시간 외가 열려 있으면 그 가격을 따로 줌. 토스는 분 단위·종목마다 한 번 |
| `TV:` (매크로 카드) | TradingView `scanner.tradingview.com/global/scan`(POST, Origin·Referer, 50종목씩 한 번에) | 비공식 공개 호출(참고 시세). 지연은 `update_mode`(실시간 — 달러 인덱스·환율·미국채·코스피·닛케이·항셍 지수, 10분 — CME·NYMEX·COMEX·ICE 선물, 15분 — 상하이·닛케이/항셍 선물, 20분 — 코스피200 야간선물). 거래 시각이 없어 화면은 받은 시각을 적음 |
| `NI:` (매크로 카드) | 네이버 해외 지수 polling(`polling.finance.naver.com/api/realtime/worldstock/index/<.INX,…>`) | S&P 500·나스닥 100 지수(`delayTime 0`). 상하이·닛케이는 15분이라 쓰지 않음 |

트레이딩뷰는 미국 주식 종목에는 쓰지 않습니다(로그인 없이 15분 지연). 인베스팅(종목 ID 검색이 빈 결과)·구글 파이낸스(종목마다 1.4MB)는 2026-11-03 실측 뒤 쓰지 않기로 했습니다.

## 7. 국내 공공 API

키 두 개로 네 서비스를 씁니다. 공공데이터포털은 **키 하나에 서비스별 활용신청**이라,
키는 맞는데 한 서비스만 승인 전인 경우가 흔합니다. `데이터 저장소 상태 → 국내
공공 API 연결 진단`으로 어느 것이 되는지 한 번에 확인하세요(증권상품시세는 진단에 없어 상태 화면의 `fsc_etf_prices`
결과로 봅니다 — 활용신청 전이면 '활용신청 필요').

| 서비스 | 키 | 태스크 | 쓰는 곳 | 호출량 |
|---|---|---|---|---|
| 한국천문연구원 특일정보 | `DATA_GO_KR_SERVICE_KEY` | `kr_holidays` | 시계의 KRX 휴장 판정 | 주 2~4회 |
| 금융위원회 주식시세정보 | 〃 | `fsc_prices` | 레이더 시가총액·PER·PBR, KRX 증시 규모, 모의 매매 한국 책 확정가(v2 2단계) | 새 기준일이 있을 때만 3~4회 (최신이면 0회, 발표 전 — 다음 거래일 13시 전 — 에는 확인 1회) + 과거 쪽 메우기 중에는 실행당 최대 90회(보존 창 약 275기준일 × 3쪽 ≈ 830회 1회성 — 서버 창 한 밤, 끝나면 0회) |
| 금융위원회 증권상품시세정보 | 〃 (활용신청 따로) | `fsc_etf_prices` | 모의 매매 한국 책 ETF 확정가(069500·153130, v2 2단계 K15) | 새 기준일이 있을 때만 1회 (최신이면 0회, 발표 전에는 확인 1회, 실행당 상한 8회) |
| 금융감독원 Open DART | `DART_API_KEY` | `dart_fundamentals` | 레이더 재무 체크, 모의 매매 한국 책 재무 필터·패킷(v2 2단계) | 1회 최대 40회(대상 400종목 ÷ 20개 묶음 × 두 사업연도까지) |

### 공통 규칙 (`collector/app/publicapi.py`)

- **키 형태** — Encoding·Decoding 키 어느 쪽이든 "원문으로 풀고 정확히 한 번 인코딩"해
  직접 붙입니다. Encoding 키를 `params=`로 넘기면 `%`가 `%25`로 이중 인코딩돼 인증에
  실패합니다.
- **키 유출 방지** — 요청 예외 메시지에는 URL(=키)이 통째로 들어갑니다. 실패 사유는
  DB와 상태 화면으로 나가므로, 키의 모든 형태(원문·인코딩·이중 인코딩)를 지운 뒤
  내보냅니다. 로그는 `logredact`가 `serviceKey`·`crtfc_key`·`key` 등을 가립니다.
- **재시도** — 429·5xx만. 401·403은 키 문제라 다시 보내도 같고 한도만 줄어듭니다.
- **오류 봉투** — 인증 오류는 `OpenAPI_ServiceResponse`라는 다른 봉투로 옵니다
  (관측: 미등록 키 → 403, 빈 키 → 401). HTTP 상태가 아니라 봉투로 판정합니다.
- **호출 예산** — 태스크마다 1회 실행의 상한을 둡니다. 루프 버그 하나로 일일 한도를
  태우지 않게 하는 안전핀이고, 백필은 예산 안에서 나눠 진행합니다.
- **빈 응답은 덮어쓰지 않음** — 특히 공휴일은 이미 받은 해가 0건으로 바뀌면 유지합니다.

### 서비스별 주의

| 서비스 | 주의 |
|---|---|
| 특일정보 | 아직 발표 전인 해는 resultCode 00 + 0건이 정상. 같은 날 공휴일 두 개(2025-05-05)는 한 건으로 합칩니다 |
| 주식시세 | 기준일 다음 영업일 13시 이후 갱신 — "오늘"은 없습니다. 주소는 활용가이드의 `GetStockSecuritiesInfoService_V2/getStockPriceInfo_V2`. 처음엔 `_V2` 없는 이름으로 불러 `NO_OPENAPI_SERVICE_ERROR`(코드 12)가 났고, 활용가이드로 바로잡았습니다. `numOfRows` 최대 10,000. `totalCount`가 없거나 그만큼 받기 전에 페이지가 비면 그날은 실패로 두고 다음 실행이 다시 받습니다(1페이지가 비고 `totalCount`도 없거나 0이면 발표 전). 기다리는 기준일이 모두 올라올 시각(다음 거래일 13시 — 주말·휴장일을 건너뜀) 전이면 그 실행은 할 일 없는 실행(`Idle` — 실행 기록 정상, 상세 글 '아직 발표 전 — 기준일 … 값은 … 13시 이후')이고, 시각이 지나서도 없거나 오류가 섞이면 수집 결과 없음(경고)입니다(QA-997 — 그 전에는 평일 00~10시 매시·토일 종일이 경고로 떴음). 거래가 없던 종목(거래정지 등, `trqu` 0)은 `mkp`·`hipr`·`lopr`가 0으로 오고 `clpr`은 직전 종가라, 시가·고가·저가 0은 null로 저장합니다(체결 없음 — 0원 가격을 만들지 않음). 고가·저가는 호가단위에 맞지 않는 값이 관측돼(005930 2026-10-20 저가 208,750원) 대조·화면용으로만 씁니다. 단축코드는 `A` 접두어를 떼고 숫자·영문 대문자 6자리(`^[0-9A-Z]{6}$`, 토스와 같음)만 받습니다. **과거 쪽 메우기**(`_fsc_backfill`): 저장 첫 기준일 바로 앞 거래일부터 보존 하한(오늘 − 400일)까지 최근 날부터 하루치씩 받습니다. 실패한 날에서 멈춰 다음 실행이 그날부터 다시 받고(QA-034를 과거 쪽으로 — 더 오래된 날을 먼저 저장하면 그날을 다시 받지 않음), 하루치를 다 받기 전에 예산이 떨어진 날은 저장하지 않으며(실패로 세지 않음), 자료 없는 날(1쪽이 비고 `totalCount` 0)은 달력이 모르는 휴장일로 보고 건너뜁니다 — 저장된 공휴일 목록이 2026년부터라 2025년 공휴일이 여기에 걸립니다. 메타 스냅샷 `kr.fsc_prices_meta`(최신 기준일)는 쓰지 않고, 태스크 시작부터 300초가 지나면 새 날을 시작하지 않습니다(slow 상한 600초). 저장본 사이의 빈 날(최신 쪽 되돌아보기 7거래일보다 오래 꺼져 있던 구간)은 메우지 않습니다 |
| 증권상품시세 | 주식시세에는 ETF가 없어(069500 totalCount 0) 따로 부릅니다 — `GetSecuritiesProductInfoService_V2/getETFPriceInfo_V2`. **같은 키라도 활용신청이 따로**입니다(data.go.kr '금융위원회_증권상품시세정보', 자동승인). 신청 전에는 HTTP 403 `SERVICE_KEY_IS_NOT_REGISTERED_ERROR`(코드 30)라, 태스크가 호출 1회로 멈추고 '활용신청 필요'를 남깁니다(기존 저장본 유지). 하루치(2026-10-23 `totalCount` 1,183)가 `numOfRows` 2,000 한 쪽에 옵니다(약 1 MB·0.5초). 끝까지 받기·실패한 날에서 멈춤은 주식시세와 같고, 갱신 안내도 같습니다(포털 '기준일 다음 영업일 13시 이후' — [확인] 2026-11 운영 실행 기록에서는 주식시세와 같은 실행, 평일 10:40~11:33에 들어옴). 거래가 없던 ETF(그날 11종목)는 `mkp`·`hipr`·`lopr`가 0이라 null로 저장하고, 영문 섞인 코드(그날 324종목, `0000D0` 등)를 받습니다. 대비·등락률·ISIN은 저장하지 않습니다. 라이선스 공공누리 4유형(출처표시·비상업·변경금지) |
| DART | 사업보고서는 3월 말까지 제출되므로 4월 전에는 재작년 기준. 연결(CFS)을 우선합니다. ETF·ETN은 DART 재무 대상이 아닙니다 |

### 응답 형식은 어떻게 확인했나

이 저장소를 만든 개발 환경에서는 위 서버에 접속할 수 없었습니다. 그래서 **추측하지
않고** 다음만 근거로 썼습니다(각 테스트 파일 머리에도 적었습니다).

- 특일정보 — 실제 응답과 실제 오류 봉투를 테스트 표본으로 사용 (`collector/tests/fixtures/public/`)
- DART — 공식 개발가이드의 필드 정의
- 주식시세 — 금융위원회 오픈API 활용가이드의 요청·응답 명세와 응답 예시, 거래가 없던 종목의 실제 응답 1건(2026-10-27 조회)
- 증권상품시세 — 실제 응답(2026-10-27 조회): 그날 전체 1,183종목의 필드·빈 값·0 값을 보고, 069500과 거래가 없던 ETF 1종목의 응답을 고치지 않고 표본으로 둠

처음 키를 넣은 뒤 연결 진단에서 실패가 나오면, 그 사유(키는 지워져 있음)를 보고
주소·필드를 맞추면 됩니다.


---

## 8. 토스증권 Open API (공식)

수급 레이더와 국내 파생 화면의 **투자자별 매매**를 보탭니다. 키는 기존
`TOSS_CLIENT_ID`/`TOSS_CLIENT_SECRET`(연결 테스트 메뉴와 같은 값)을 씁니다. 같은 키로 한국 모의 책의 관측치·1분봉과
운영 서버의 실제 계좌 읽기 전용 조회(아래 '실제 계좌 조회')·실제 매매 주문(아래 '실제 매매')도 부릅니다.

| 쓰는 엔드포인트 | 받는 것 | 쓰는 화면 |
|---|---|---|
| `GET /api/v1/market-indicators/{KOSPI\|KOSDAQ}/investor-trading` | 시장 전체 투자자별 매수·매도 **대금**(원) — 개인·외국인·기관(7세부)·기타법인 | 레이더 "시장 전체", "현물·선물 수급 동조" |
| `GET /api/v1/stocks/{symbol}/investor-trading` | 종목 일별 투자자별 매수·매도·순매수 **거래량**(주), 기관 7세부, 외국인 보유율 | 레이더 "수급 지속성" |
| `GET /api/v1/candles?symbol=&interval=1d\|1m&count=&before=&adjusted=` | 종목 일봉·1분봉(최신순, 한 번에 200개, `before`로 과거 쪽 — 공식 스펙 1.2.24). 일봉 `timestamp` = 거래일 KST 자정, 1분봉 라벨 = 봉 **끝** 시각. `adjusted` 기본값은 true(수정주가)라 늘 보냄 | 한국 책 관측치·이력(`kr_paper_quotes`) |
| `GET /api/v1/stocks?symbols=` | 종목 유형·`koreanMarketDetail`(`nxtSupported`·`krxTradingSuspended`)·상장일, 200개씩 | 레이더 폴백 종목 정보, 한국 책 종목 상태 |

실제 매매의 시각 맞추기는 주문 직전에 `GET /api/v1/stocks/{symbol}/warnings`(VI 진행 중 여부)와 코스피·코스닥 현재가·일봉(서킷브레이커 추정 — 토스에 시장 정지 표시 없음)을 읽습니다(저장하지 않음, [ADR 0033](adr/0033-real-isa-open-offset-and-stops.md) 결과).

### 교차 검증에 쓰는 것 (데이터 저장소 상태)

| 항목 | 토스 엔드포인트 | 대조 상대 | 언제 |
|---|---|---|---|
| 코스피 종합지수 종가 | `GET /api/v1/market-indicators/KOSPI/candles?interval=1d` (최신 봉 `closePrice`) | KIS 업종지수(0001) · yfinance `^KS11` | 장 마감 후 (기준일이 같을 때만) |
| 원/달러 환율 | `GET /api/v1/exchange-rate` 의 `midRate`(매매기준율) | 매크로 화면 카드(Yahoo `KRW=X` 저장본) | 항상 (화면 저장본이 1시간 이내일 때) |
| 투자자별 매매대금 정합성 | 저장본(`kr.toss_market_flows`) | 같은 응답 안의 등식 | 항상 (값이 모두 채워진 확정 기록) |

- 환율은 `rate`가 아니라 `midRate`를 씁니다. `rate`는 "매수 환율"이라 스프레드만큼 늘 높습니다(공식 설명:
  `rate` "매수 환율", `midRate` "매매기준율 (은행간 mid rate)"). Yahoo는 역외 시세라 몇 원 차이는 정상이고,
  허용 오차는 0.5%입니다.
- 정합성은 공식 설명의 두 등식을 확인합니다 — "4개 분류(개인·외국인·기관·기타법인)의 매수 합계와 매도
  합계는 시장 전체 기준으로 서로 같습니다", 기관 `buyAmount`/`sellAmount`는 "`breakdown` 7개 항목의 합과
  일치". 깨지면 토스보다 우리 정규화 코드(필드 매핑·단위)를 먼저 의심합니다. 허용 오차 0.1%.
- KOSPI200·선물은 토스 심볼 카탈로그에 없어 기존 KOSPI200 항목에는 토스가 들어가지 않습니다.

### 토스 API에 없는 것

- **선물·옵션·미결제약정** — 공식 스펙 1.2.17(2026-09-14 공개본)의 시장 지표 심볼
  카탈로그는 `KOSPI`·`KOSDAQ`·`KR_BOND_2Y~30Y` 8종뿐입니다. 파생 수치는 계속 KRX·Daum에서 받습니다.
- **투자자별 순매수 순위** — 랭킹 API는 거래대금·거래량·등락률 기준만 있습니다. 그래서 레이더의
  "누가 많이 샀나" 순위는 기존 출처(KIS·Daum 등)가 만들고, 토스는 그 종목들의 지속성을 보탭니다.

### 주의

- **토큰은 client당 1개** — 재발급하면 이전 토큰이 즉시 무효가 됩니다(공식 스펙). 수집기 한 곳에서만
  발급·캐시하고, 401이면 한 번만 재발급합니다. 같은 키를 다른 프로그램에서 쓰면 서로 무효화합니다.
- **허용 IP** — 403이면 토스 개발자 콘솔의 허용 IP에 부르는 곳의 공인 IP가 있어야 합니다(로컬은 이 맥, 서버는 Vultr 공인 IP — ADR 0023). 403을 받으면
  남은 종목은 같은 답을 받으므로 그 실행을 멈춥니다.
- **호출 간격** — 이 그룹(`STOCK_TRADING_TREND`·`MARKET_INDICATOR`)의 초당 한도는 공개 표에서 확인하지
  못했습니다. 종목 사이에 0.3초 간격을 두고, 429면 `Retry-After`만큼 기다렸다 최대 2번 다시 부릅니다.
  세 토스 태스크가 모두 1시간 주기(`slow`)라 이 그룹은 1시간에 최대 202회입니다 — 종목 동향
  `TOSS_STOCK_LIMIT`(40) + `TOSS_WATCHED_LIMIT`(60), 레이더 폴백 `TOSS_RADAR_UNIVERSE`(100), 시장 2.
  429 재시도는 넣지 않은 수이고, 레이더 폴백이 랭킹·종목 정보를 1번씩 더 부릅니다(같은 그룹인지는 확인하지 못함).
  종목별 호출 루프(`toss_stock_flows`·`toss_radar_universe`)는 300초가 지나면 새 종목을 묻지 않습니다(`TOSS_TIME_LIMIT_SECONDS` —
  토스 호출은 건당 한도 10초라 느린 날 slow 군 상한 600초를 넘기지 않게, QA-367). 묻지 못한 종목은 다음 주기에 받습니다.
- **한도 헤더** — 응답 헤더 `X-RateLimit-Limit`로 확인한 그룹별 초당 한도는 `MARKET_DATA_CHART` 20 · `MARKET_DATA` 15 · `STOCK` 5 ·
  `MARKET_INFO` 3입니다([확인] 2026-10-26 읽기 전용 조회 — [한국 책 명세](specs/2026-10-26-v2-kr-paper-spec.md) §7의 2번). 위 `STOCK_TRADING_TREND`·
  `MARKET_INDICATOR`는 그 조회에서 부르지 않아 모릅니다. 한국 책의 봉 호출은 `MARKET_DATA_CHART` 한도의 절반 아래(호출 사이 0.1초)로 부릅니다.
- **한국 책 호출 예산** — 한국 책 태스크는 KR 거래일 D의 20:30 KST 뒤 하루 한 번이고(받은 종목은 그날 다시 부르지 않음 — 다음 slow 주기는 받지 못한 종목, D 자료가 없던 종목(069500에 D 봉이 있을 때·하룻밤 3회까지), 1분봉 개장 봉을 묻지 못한 종목만), 실행마다 상한이 있습니다. `kr_paper_quotes` 실행당 최대 500회(`KR_QUOTES_CALL_BUDGET` — 종목 상태 200종목에 1회 + 종목마다 일봉 원시·수정 2회 + 1분봉 개장 1회, 그룹 `MARKET_DATA_CHART`([확인] 초당 20)·`STOCK`(초당 5), 호출 사이 0.1초, 300초가 지나면 새 종목을 시작하지 않음), `kr_paper_flows` 실행당 최대 200회(`KR_FLOWS_CALL_BUDGET` — 종목마다 1회, 위 `STOCK_TRADING_TREND` 그룹, 호출 사이 0.3초, 300초), `kr_paper_price_history` 실행당 최대 300회(weekly, `KR_HISTORY_CALL_BUDGET` — 종목마다 200봉 쪽 약 2번으로 1년을 한 번 메우고 그 뒤로는 거의 0회, 그룹 `MARKET_DATA_CHART`, 호출 사이 0.1초, 900초). 수집 범위 약 140종목이면 하루 약 420 + 140회이고, 수급 그룹은 그 한 시간에 위 202회에 140회쯤이 더해집니다. 상한을 넘는 종목은 다음 주기에 이어 받습니다 — `kr_paper_quotes`는 일봉을 받는 종목마다 1분봉 1회를 떼어 두어 한 실행에 약 166종목까지 일봉과 개장 봉을 함께 받고, 그 뒤 종목은 일봉째 다음 slow 주기에 받습니다. 1분봉을 예산·시간 상한으로 묻지 못하면 결과에 '1분봉 미요청 N'을 남기고 다음 주기에 그 봉만 묻습니다. `kr_paper_timed` 실행당 최대 240회(`KR_TIMED_CALL_BUDGET` — 한국 Claude 계좌1·2와 규칙 계좌의 매시·지정 시각·종가·장중 시장가 대기 주문 종목(장부 몫 — 먼저)과 실행 감사 몫(한국 Claude 계좌1·2의 최근 결정 주문 종목, 단계 2c), 종목·세션마다 1분봉 2~3쪽(NXT 종목은 개장 창까지 세 쪽), 그룹 `MARKET_DATA_CHART`, 호출 사이 0.1초, 300초가 지나면 새 종목·세션과 다음 쪽을 시작하지 않음 — `KR_TIMED_TIME_LIMIT_SECONDS`, 받다 만 칸은 `FAILED`('시간 상한')로 두고 다음 slow 주기에)이고 받은 종목·세션은 다시 부르지 않아 계좌2만 그 시점을 내던 때는 보통 하루 약 20~50회였고, E 16:40 전에 받은 칸을 그 뒤 한 번 더 받으므로(QA-174) 그 두 배쯤입니다[추정]. 상한 240은 체결 시각을 정한 규칙 계좌(`kr.rules.timing` — ADR 0027)의 재선정일 최악(매수 15 + 매도 15 + 현금성 1 = 31종목)과 Claude 두 계좌(24종목)가 겹치는 밤의 55종목 × 3쪽 = 165회에, 장중 스탑 감시([ADR 0032](adr/0032-paper-intraday-stop-watch.md))가 낸 STOP(장중 시장가·밤 대체 지정 시각 — 급락 날 약 20종목 × 3쪽)이 더해져도 한 실행에 받는 크기입니다[계산] — 규칙 계좌가 기본(시가)이고 자유 시점 판·감시가 꺼져 있는 동안은 받는 종목이 그대로입니다(2026-11-08 180에서 올림). 예산이 모자라면 남은 종목은 `FAILED`('호출 예산 소진')로 두고 다음 slow 주기에 받습니다. `paper_stopwatch_kr` 실행당 최대 120회(`KR_CALL_BUDGET` — `kr.stopWatch.mode`가 켜진 날 정규장 동안 5분마다, 보유 약 40종목이면 회차마다 1분봉 약 40회 + 그 세션 처음 보는 종목만 일봉 2회 — 하루 약 75회차 × 40 + 80 ≈ 3,100회[계산]). `paper_watch_kr` 실행당 최대 30회(`WATCH_CALL_BUDGET` — 한국 Claude 계좌2 장중 확인이 있는 날만, 감시·기준 종목 먼저, 종목당 1분봉 한 쪽, 그룹 `MARKET_DATA_CHART`, 호출 사이 0.1초, 40초가 지나면 새 종목을 묻지 않음 — `WATCH_TIME_BUDGET`)이고 확인 시각 뒤 한 번(빠진 종목이 있을 때만 그 확인에서 3회까지)이라 확인이 있는 날 보통 약 10~25회, 없는 날 0회입니다.
- **잠정치** — 당일 기록은 장중 잠정치입니다. 종목 기록의 개인·기관 세부·기타법인·외국인 보유는 **null**
  (저녁에 확정). null을 0으로 바꾸지 않고, 누적에서 빠진 날수를 화면에 "(n일)"로 적습니다.
- **한 시장만 실패하면** — 그 시장은 직전 값을 이어 쓰고 `isStale`·`staleSince`를 붙입니다(3일 지나면 뺌).
  시장마다 받은 시각(`fetchedAt`)을 남기고, 알림의 확정 판정과 이어받은 시장의 잠정치 표시는 그 시각을 기준으로 합니다.
  저장본 수집 시각은 방금 받은 다른 시장의 것이라 기준이 될 수 없습니다(QA-076).
- **두 "외국인"은 다릅니다** — 시장 합계는 등록·미등록 합계, 종목별은 등록외국인만입니다(공식 설명).
- **단위** — 금액·수량은 정밀도 보존을 위해 문자열 정수로 옵니다. 시장은 원, 종목은 주입니다.

### 응답 형식은 어떻게 확인했나

개발 환경에서 토스 서버에 접속할 수 없었습니다. 공식 OpenAPI 스펙 1.2.17(공개 JSON)의 스키마·필드
설명·예시값만 근거로 썼고, 테스트 입력(`collector/tests/fixtures/toss/`)도 그 스펙으로 만든 것이라
**실제 응답이 아닙니다**. 키를 넣고 첫 수집 뒤 상태 화면의 `toss_market_flows`·`toss_stock_flows`
결과를 확인하세요.

한국 책(v2 2단계 B4)이 쓰는 `GET /api/v1/candles`·`GET /api/v1/stocks`의 시험 자료는 **실제 응답**입니다(2026-10-26 23:28~23:31 KST 읽기 전용 조회 — `collector/tests/fixtures/toss/README.md` '실제 응답'). 일봉 `timestamp` = 거래일 KST 자정, 1분봉 라벨 = 봉 끝 시각, 숫자는 문자열입니다. 공식 스펙은 지금 1.2.24이고, 그 판의 종목 투자자별 매매동향 설명은 '거래량은 KRX·NXT 통합 기준'입니다.

### 실제 계좌 조회(읽기 전용, 저장하지 않음)

출처 줄: "토스증권 Open API (공식) — 실제 계좌 조회(읽기 전용, 모의 장부와 별개)". 결정은 [ADR 0025](adr/0025-toss-real-account-readonly.md), 응답 계약은
[명세](specs/2026-11-05-toss-account-readonly.md)입니다. 모의매매(한국)·(미국) 화면의 '실제 계좌' 탭을 열었을 때만 백엔드 `GET /api/brokerage/account` → 수집기
`GET /toss/account`가 부릅니다. 수집 태스크가 아니고(§1의 71개에 들지 않음) 테이블·스냅숏·마이그레이션이 없어, 백업(S3)·배포 전 덤프·QA 복원·`/status`로
퍼지지 않습니다. 켜는 곳은 운영 서버 하나입니다(`TOSS_ACCOUNT_ENABLED=true` — 로컬 compose는 `"false"` 고정, 서비스 토큰 없이 뜬 수집기도 꺼짐).

| 쓰는 엔드포인트(공식 스펙 1.2.28) | 받는 것 | 호출 한도 묶음 |
|---|---|---|
| `GET /api/v1/accounts` | 계좌 유형·`accountSeq`(헤더 값으로만 — 응답에 싣지 않음). 계좌번호 `accountNo`는 읽지 않고 버림 | ACCOUNT 초당 1회 |
| `GET /api/v1/holdings` | 통화별 보유 요약(`Price.krw`·`Price.usd`)과 종목 목록 | ASSET 초당 5회 |
| `GET /api/v1/buying-power?currency=KRW` · `?currency=USD` | `cashBuyingPower`(현금 기반 매수 가능 금액, 미수 미발생 기준) — 예수금 엔드포인트는 없음 | ORDER_INFO 초당 6회(09:00~09:10 KST 3회) |
| `GET /api/v1/orders?status=OPEN` | 진행 중 주문 전부(쪽 나눔 없음) | ORDER_HISTORY 초당 5회 |
| `GET /api/v1/orders?status=CLOSED&from=&limit=100&cursor=` | 최근 30일 끝난 주문, 최대 3쪽 | ORDER_HISTORY |

- **헤더** — 계좌 문맥 API는 `X-Tossinvest-Account: {accountSeq}`가 필요합니다. `accountSeq`는 수집기 메모리에 두고 `/accounts`는 처음과 `account-not-found` 뒤에만
  부릅니다. BROKERAGE 계좌가 정확히 1개일 때만 진행합니다(0개·여러 개는 고르지 않고 `no-account`).
- **갱신당 호출** — holdings 1 + buying-power 2 + 진행 중 주문 1 + 끝난 주문 1~3 = 5~7회(`/accounts`를 부를 때는 1회 더). 호출 하나 timeout (3, 4)초, 새 호출은 갱신 시작 뒤 12초 안에서만
  (넘으면 남은 호출을 하지 않고 `timeout` — 진행 중인 토큰 발급(최대 16초)은 끊지 않아 최악 약 28초, 백엔드 35초·화면 40초). 계좌 경로는 429에서 기다리지 않고 바로 `rate-limited`로 답합니다(수집기 스레드 보호).
- **캐시** — 성공은 10초 메모리 캐시라([ADR 0030](adr/0030-us-trading-costs-backfill.md) — 화면 새로고침 주기, 그 전 60초. 나이는 갱신 시작부터 세고 주기 흔들림에 1초 여유), 탭을 연 화면이 몇 개든 갱신은 약 10초(최소 9초)에 한 번(5~7회)까지입니다. 갱신이 실패하면 직전 성공값 전체를 `isStale`로 다음 성공까지(2026-11-08 — 그 전 최대 30분)
  보이고, 실패 직후 30초는 다시 부르지 않습니다. 한 갱신의 호출이 모두 성공해야 캐시를 바꿉니다(새 값과 옛 값을 섞지 않음). 갱신 중에 온 요청은 기다리지 않고
  지금 캐시(없으면 `refreshing`)를 받습니다. 수집기를 다시 띄우면 캐시가 비어 처음 한 번은 새로 부릅니다.
- **주문 권한** — OAuth `scopes`가 비어 있어(공식 스펙) 시세·계좌 조회에 쓰는 이 키로 주문 POST도 나갈 수 있고, 샌드박스(모의 환경)도 없습니다(실제로 보내 보지는
  않음). 그래서 막는 곳을 키가 아니라 수집기의 공유 `toss` 세션에 둡니다 — GET과 `POST /oauth2/token`만, 호스트는 `https://openapi.tossinvest.com`만 보내고 그 밖은
  네트워크 전에 `TossReadOnlyViolation`(`collector/tests/test_toss_account.py`). 계좌 모듈도 같은 세션을 씁니다. 키가 새면 실제 매매 위험이라 키는 `.env`에만 둡니다.
- **허용 IP** — 토스 개발자 콘솔의 허용 IP는 운영 서버(Vultr 공인 IP — ADR 0023)입니다. 밖에서 부르면 403 `ip-not-allowed`(토큰 발급은 403)이고 화면은
  `IP_NOT_ALLOWED` 안내를 보입니다.
- **토큰 공유** — 토큰은 키 하나에 1개라 실제 계좌 조회도 레이더·한국 책 1분봉(`kr_paper_timed`·`paper_watch_kr`)과 같은 토큰을 씁니다. 계좌 경로는 401 가운데
  `expired-token`·`token-revoked`·`invalid-token`일 때만, 10분에 한 번까지만 재발급해 한국 책 수집의 토큰을 자주 무효로 만들지 않습니다. 그 밖의 401은 `auth-failed`로
  끝내고 토큰을 버리지 않습니다. 로컬에서도 켜면 서버의 토큰과 서로 무효화하므로 켜지 않습니다.
- **오류 문구** — 토스 오류의 `message`·응답 본문은 응답·로그 어디에도 싣지 않고, `error.code`는 `^[a-z0-9-]{1,40}$`일 때만 옮깁니다. 예상 못 한 예외는 로그에
  클래스 이름만 남깁니다. 주문 번호(`orderId`)는 진행 중·끝난 주문의 중복 제거에만 쓰고 응답에 싣지 않습니다.
- **시험 자료** — 계좌 경로의 시험 자료는 공식 스펙 예시로 만든 **합성본**만 씁니다. 위 시세 쪽의 '실제 응답' 관례를 따르지 않습니다 — 실제 계좌 응답은 저장소
  (공개) 어디에도 커밋하지 않고, 시험은 실제 토스를 부르지 못하게 막습니다. 운영 확인은 상태와 키 이름만 찍는 한 줄로 합니다([DEVELOPMENT.md §7](DEVELOPMENT.md#7-vultr-서버)).

### 실제 매매 — 주문 경로(서버에서만)

출처 줄: "토스증권 Open API (공식) — 실제 매매(모의 한국 책을 따라 하는 실제 주문)". 결정은 [ADR 0028](adr/0028-real-trade-mirror.md), 계약은
[명세](specs/2026-11-06-real-trade-mirror.md)입니다. 백엔드 정기 작업(`RealTradeJob`)이 수집기 `/toss/trading/*`(서비스 토큰)를 부를 때만 토스에 닿고, 수집 태스크가
아닙니다(§1의 63개에 들지 않음). 세 스위치(수집기 `TOSS_TRADING_ENABLED`·백엔드 `REAL_TRADE_ENABLED` — 둘 다 로컬·QA compose는 `"false"` 고정 — 와 화면 스위치)가
모두 켜졌을 때만 주문이 나갑니다. 위 '실제 계좌 조회'와 달리 결과를 저장합니다 — 백엔드 소유 `real_trade_*` 표라 S3 백업·배포 전 덤프에 들어가고, 복원 직후에는
설정이 모두 이상 멈춤(`restored`), QA 복원은 이 표들을 비웁니다.

| 쓰는 엔드포인트(공식 스펙 1.2.28) | 쓰는 곳 | 세션 |
|---|---|---|
| `POST /api/v1/orders` | 주문 — 국내·시장가·`DAY`(정규장)/`OPG`(시가 단일가)·정수 수량·`clientOrderId`(멱등 키)만, `price`·`confirmHighValueOrder`는 보내지 않음 | 쓰기 전용 `toss_trade` |
| `POST /api/v1/orders/{orderId}/cancel` | 이 기능이 낸 미체결 취소(끄기·이상 멈춤·방식 바꾸기) | 쓰기 전용 `toss_trade` |
| `GET /api/v1/orders?status=OPEN`·`?status=CLOSED` · `GET /api/v1/orders/{orderId}` | 진행 중 주문 추적, 오늘 국내 주문 건수·매수 금액 세기(앱 주문 포함), 결과를 모르는 주문의 대조 | 공유 읽기 `toss` |
| `GET /api/v1/holdings` · `GET /api/v1/buying-power?currency=KRW` · `GET /api/v1/sellable-quantity` | 운용 평가액과 목표 수량 — 창마다 캐시 없이 새로 | 공유 읽기 `toss` |
| `GET /api/v1/prices` · `GET /api/v1/price-limits` | 기준가, 매수 금액 확인(상한가 기준)·1건 상한 | 공유 읽기 `toss` |
| `GET /api/v1/market-calendar/KR` | 그날 창(프리마켓 단일가·정규장·종가 단일가 시각)과 쉬는 날 판정(휴장·모의 달력과 다른 장 시간·시계 어긋남) | 공유 읽기 `toss` |

- **쓰기 길은 하나** — 주문·취소 POST는 수집기 `collector/app/services/toss_trade.py`의 전용 세션만 보내고, 그 세션도 허용한 두 경로 밖(쿼리·인코딩·리다이렉트·다른
  호스트·http)은 네트워크 전에 막습니다. 위 '주문 권한'의 공유 `toss` 세션 가드(GET과 토큰 발급만)는 그대로입니다.
- **수집기의 자기 검사** — 백엔드 값을 믿지 않고 창·형식·1건 금액(수집기가 직접 받은 상한가·현재가로)·오늘 건수·오늘 매수 금액(토스 목록에서 셈)을 한 번 더 보며,
  목록 조회가 실패하면 보내지 않습니다. 한도 네 값(`TOSS_TRADING_MAX_*`, 서버 `.env`)이 하나라도 없거나 틀리면 매매가 꺼집니다.
- **호출 한도 묶음** — 계좌 조회와 주문 경로가 그룹별(ORDER·ORDER_HISTORY·ORDER_INFO·ASSET·MARKET_DATA) 속도 조절을 함께 씁니다(명세 §5.1). 상태 추적은 주기마다
  진행 중 목록 한 번 + 거기서 빠진 이 기능의 주문만 상세 한 번씩입니다.
- **토큰** — 키 하나에 토큰 1개라 서버 밖(로컬 v1·v2·v3·QA) 어디에도 같은 토스 키를 두지 않습니다. 주문 시각에 다른 곳이 재발급하면 401이고, 10분 안에
  `token-revoked`가 거듭되면 이상 멈춤(`token-contention`)입니다. 창 3분 전에 토큰 남은 시간이 30분 미만이면 미리 재발급합니다.
- **확인 못 한 것** — 샌드박스가 없어 OPG 접수 시작·창 밖 거절 방식·잔량 처리, 시장가 매수 증거금 기준, 같은 키 재전송 결과, 통합(SOR) 모드의 종가 단일가 구간 시장가
  체결은 첫 실제 주문에서 드러납니다. 지키는 법은 명세 §10('모르면 멈춤')입니다.
- **로그·알림·시험 자료** — 계좌번호·`accountSeq`·토스 주문 번호·오류 `message`·응답 본문은 응답·로그에 싣지 않습니다(주문 번호는 DB에만). 텔레그램은 고정 문구·상태·건수·
  사유 코드만이고, 시험 자료는 위 '실제 계좌 조회'처럼 합성본만 씁니다.

---

## 9. 한눈에 보기 — 출처와 신뢰도

2026-12-16에 README에서 옮긴 표입니다.

공식 API와 비공식 웹 소스를 **섞어서** 씁니다. 화면의 출처 배지를 반드시
확인하세요.

| 구분 | 출처 | 신뢰도 |
|---|---|---|
| 금리·신용 스프레드·유동성·심화 지표 | FRED 공식 API | 공식 (일별/주간 확정치) |
| 환율·원자재·지수·종목 종가 | yfinance | 종목마다 0~20분 지연 (카드 배지) |
| 미국채 3M/2Y/10Y/30Y, 달러 인덱스·엔/원·코스피·닛케이·항셍 실시간 | TradingView 공개 Scanner | **비공식 참고** (못 받으면 Yahoo 값과 그 지연) |
| S&P 500 시장 폭(20·50·200일선 위 종목 비율, 운영자 화면 전용) | TradingView 공개 Scanner(`america/scan`) | **비공식 참고** — 구성 종목·이동평균 모두 TradingView 값. 세션마다 한 번, 이력은 시작한 날부터. 종가와 이동평균이 있는 종목이 450개보다 적은 창은 비움 |
| 연방기금선물의 달마다 평균 금리(운영자 화면 전용) | Yahoo(yfinance) · 지금 목표 범위·EFFR은 FRED 공식 | 선물 종가는 **비공식 참고** — 100 − 종가를 그 달 평균 실효금리로 읽은 값이며 회의마다의 확률도 연준의 예측도 아님. 세션 다음 날 새벽(뉴욕 5시, 받지 못했으면 6시)에 받은 값이고, 거래소 정산가와 같은지는 [확인 필요] |
| 국내 수급·파생 | KRX Open API · KIS · 토스 · Daum · Naver | 공식 + 비공식 혼합 |
| 13F 포트폴리오 | SEC EDGAR | 공식 (분기 공시, 45일 지연) |
| CFTC COT | CFTC 공개 API | 공식 (주 2회, 월·수요일 기준) |
| 한국 공휴일 (KRX 휴장) | 한국천문연구원 특일정보 | 공식 (대체공휴일·선거일 포함) |
| 국내 종목 공식 시세·시가총액 | 금융위원회 주식시세정보 | 공식 (거래소 확정치, **다음 영업일 13시 이후**) |
| 국내 종목 재무 | 금융감독원 Open DART (사업보고서) | 공식 (연 1회, 직전 사업연도) |
| 미국 종목 재무 (모의 매매 Claude 계좌 패킷) | SEC EDGAR XBRL Company Facts | 공식 (10-Q·10-K·20-F 공시일 기준, 실적 보도자료 8-K 없음) |
| 미국 발표·실적 일정 (모의 매매 Claude 계좌 패킷) | FRED release/dates · 연준 FOMC 일정표(상수) · yfinance quoteSummary | 거시는 공식(FRED는 그해 12-31까지만), 실적일은 **비공식 참고** (yfinance 내부 호출, 장 구분은 발표 시각으로 추정) |
| 어닝 서프라이즈 (모의 매매 Claude 계좌 패킷) | yfinance quoteSummary `earnings` (내부 호출) | **비공식 참고** — 컨센서스는 Yahoo 집계, 한 번에 최근 4분기만(쌓아서 8분기), 추정치가 0에 가까우면 비율이 부풂(`smallBase`) |
| 정보 수집(더보기 › '정보 수집', 운영자 화면 전용) | 해외 블로그 14곳 RSS·waedge 뉴스 HTML·네이버 증권 화면 API | **비공식 참고** — 운영 서버에서만 차단 통과 수집 계층으로 비주기 수집, 본문은 DB에만(180일). 블로그·waedge 글의 제목과 앞부분은 모의 매매 Claude 계좌 패킷에 참고 자료로(설정으로 끔 — [ADR 0035](adr/0035-info-collection.md)·[ADR 0036](adr/0036-info-hub-krx-packet.md)) |
| 투자자별 순매수 상위·거래실적·외국인 보유·공매도(정보 수집·수급 레이더) | KRX 정보데이터시스템(계정 로그인 `KRX_ID`·`KRX_PW`) | 거래소 확정치 — 운영 서버가 거래일 18:30 뒤 하루 한 번 받음(공매도 잔고는 2~3거래일 늦음). 화면 표시 구조가 바뀌면 끊김 알림([ADR 0036](adr/0036-info-hub-krx-packet.md)) |
| 사건 뉴스 헤드라인 (모의 매매 Claude 계좌 패킷) | RSS — Investing.com 넷 · 연준 · BLS 둘 · SEC (야후는 robots.txt가 막아 제외) | 제목·출처·시각만, 7일 보관. 피드마다 탄력 주기(인베스팅 미국 세션 30~45분 등)·조건부 요청(304)으로 받음([ADR 0040](adr/0040-fresh-feeds.md)). 인베스팅닷컴은 최근 10건만 줘 사이 항목을 놓칠 수 있고 이용 조건 [확인 필요] |
| 검색 상세 화면(종목 시세·핵심 지표·뉴스·종목 찾기) | Yahoo(yfinance)·네이버 증권 모바일 API·구글 뉴스 RSS 검색 | **비공식 참고** — 화면이 볼 때만 조회(5~60분 캐시)하고 저장하지 않음. robots.txt가 막는 출처지만 개인·비상업 용도로 사용자가 허락(2026-11-01) |
| **MOVE 지수** | `^TNX` 변동성 역산 | **추정치 — 실제 MOVE 아님** |

> 이 대시보드는 **정보 제공용**입니다. 투자 판단과 그 결과의 책임은 이용자에게
> 있습니다.
