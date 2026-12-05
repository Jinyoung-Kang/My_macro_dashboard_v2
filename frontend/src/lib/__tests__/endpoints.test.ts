import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";
import { endpoints } from "../endpoints";

/** 서버가 받는 것: 경로 + (이름, 디코딩한 값) 목록(순서 포함). 인코딩 표기 차이는 무시합니다. */
function received(url: string) {
  const parsed = new URL(url, "http://backend");
  return { path: decodeURIComponent(parsed.pathname), params: [...parsed.searchParams.entries()] };
}

/**
 * 예전 화면 코드의 주소 조립식(before)을 그대로 옮겨 적고, 새 함수(after)와 같은 값으로 부릅니다.
 * 값은 화면이 실제로 쓰는 모양입니다. 서버가 받는 경로·파라미터가 같아야 합니다.
 */
type Case = { name: string; before: string; after: string };
const s = (value: string): string => value;   // 조건식이 상수로 접히지 않게

const CASES: Case[] = [
  ...[true, false].map((live) => ({
    name: `macro.overview live=${live}`,
    before: `/api/macro/overview${live ? "?live=true" : ""}`,
    after: endpoints.macro.overview(live),
  })),
  ...[["usdkrw", "dxy"], []].map((selected) => ({
    name: `macro.fx ${selected.length}개`,
    before: `/api/macro/fx?ids=${selected.join(",")}&period=${"5y"}&mode=${"index"}`,
    after: endpoints.macro.fx(selected, "5y", "index"),
  })),
  { name: "macro.fred", before: `/api/macro/fred/${"T10Y2Y"}?years=10`, after: endpoints.macro.fred("T10Y2Y", 10) },
  { name: "macro.ticker", before: `/api/macro/ticker?symbol=${encodeURIComponent("^VIX")}&period=${"6mo"}`,
    after: endpoints.macro.ticker("^VIX", "6mo") },
  { name: "liquidity", before: `/api/liquidity?years=${"5"}`, after: endpoints.macro.liquidity("5") },
  { name: "info.items 종류·검색", before: `/api/info/items?kind=blog&q=${encodeURIComponent("rates & 금리")}&page=1&size=10`,
    after: endpoints.info.items({ kind: "blog", q: " rates & 금리 ", page: 1, size: 10 }) },
  { name: "info.items 출처·쪽", before: "/api/info/items?source=waedge.brief&page=3&size=10",
    after: endpoints.info.items({ source: "waedge.brief", q: "", page: 3, size: 10 }) },
  { name: "info.headlines", before: "/api/info/headlines?set=kr&feed=bok_press&page=2&size=10",
    after: endpoints.info.headlines({ set: "kr", feed: "bok_press", page: 2, size: 10 }) },
  { name: "info.krx", before: `/api/info/krx?market=KOSDAQ&investor=${encodeURIComponent("연기금")}&tradeType=${encodeURIComponent("순매도")}`,
    after: endpoints.info.krx("KOSDAQ", "연기금", "순매도") },
  { name: "info.item", before: "/api/info/items/0123456789abcdef01234567", after: endpoints.info.item("0123456789abcdef01234567") },
  // 보안 공지(ADR 0046) — 거르기가 없으면 인자를 빼고(전체), 검색어는 앞뒤 공백을 떼어 값 하나로.
  { name: "security.notices 전체", before: "/api/security/notices?page=1&size=20",
    after: endpoints.security.notices({ verdict: undefined, reason: undefined, q: "", page: 1, size: 20 }) },
  { name: "security.notices 판정·사유·검색", before: `/api/security/notices?verdict=check&reason=NO_INVENTORY&q=${encodeURIComponent("CVE-2099 & 가짜")}&page=2&size=20`,
    after: endpoints.security.notices({ verdict: "check", reason: "NO_INVENTORY", q: " CVE-2099 & 가짜 ", page: 2, size: 20 }) },
  { name: "security.notices 확인함 거르기", before: "/api/security/notices?verdict=check&ack=acked&page=1&size=20",
    after: endpoints.security.notices({ verdict: "check", ack: "acked", page: 1, size: 20 }) },
  { name: "security.notice", before: "/api/security/notices/900001", after: endpoints.security.notice("900001") },
  { name: "security.noticeAck", before: "/api/security/notices/900001/ack", after: endpoints.security.noticeAck(900001) },
  { name: "detail.quote", before: `/api/detail/quote?market=us&code=${encodeURIComponent("BRK-B")}`,
    after: endpoints.detail.quote("us", "BRK-B") },
  { name: "detail.news 종목·검색어", before: `/api/detail/news?market=kr&code=005930&q=${encodeURIComponent("삼성전자")}`,
    after: endpoints.detail.news({ market: "kr", code: "005930", q: "삼성전자" }) },
  { name: "detail.news 검색어만", before: `/api/detail/news?q=${encodeURIComponent("Berkshire Hathaway")}`,
    after: endpoints.detail.news({ q: "Berkshire Hathaway" }) },
  { name: "detail.symbols", before: `/api/detail/symbols?q=${encodeURIComponent("삼성")}`, after: endpoints.detail.symbols("삼성") },
  // 정보 검색(ADR 0041) — 대상 키의 ':'와 주제 글의 공백·'&'도 값 하나로 갑니다.
  { name: "search.suggest", before: `/api/search/suggest?q=${encodeURIComponent("엔비디아 & co")}`,
    after: endpoints.search.suggest("엔비디아 & co") },
  { name: "search.resolve", before: `/api/search/resolve?q=${encodeURIComponent("Ken Griffin")}`,
    after: endpoints.search.resolve("Ken Griffin") },
  { name: "search.entity", before: `/api/search/entity?e=${encodeURIComponent("us:NVDA")}`, after: endpoints.search.entity("us:NVDA") },
  { name: "search.feed", before: `/api/search/feed?e=${encodeURIComponent("topic:AI 반도체")}&tab=news`,
    after: endpoints.search.feed("topic:AI 반도체", "news") },
  // 정보 검색 단계 3(계약 §6-4) — '지금 새로 받기'는 refresh=1(주지 않으면 빼서 캐시를 씀), 관심 대상·매체 제외는 번호 아래.
  { name: "search.feed refresh", before: `/api/search/feed?e=${encodeURIComponent("us:NVDA")}&tab=timeline&refresh=1`,
    after: endpoints.search.feed("us:NVDA", "timeline", true) },
  { name: "search.feed refresh 없음", before: `/api/search/feed?e=${encodeURIComponent("us:NVDA")}&tab=timeline`,
    after: endpoints.search.feed("us:NVDA", "timeline", false) },
  { name: "search.watchItem", before: `/api/search/watch/${7}`, after: endpoints.search.watchItem(7) },
  { name: "search.watchSeen", before: `/api/search/watch/${7}/seen`, after: endpoints.search.watchSeen(7) },
  { name: "search.exclude", before: `/api/search/excludes/${3}`, after: endpoints.search.exclude(3) },
  { name: "institution.favoriteSearch", before: "/api/sec13f/favorites/search?q=fake%20capital", after: endpoints.institution.favoriteSearch("fake capital") },
  { name: "institution.favorite", before: "/api/sec13f/favorites/0009900001", after: endpoints.institution.favorite("0009900001") },
  // 정보 검색 단계 4(계약 §7-5) — 연결 보강(내부자·법인 관계)은 연결 탭을 열 때 따로.
  { name: "search.links", before: `/api/search/links?e=${encodeURIComponent("wd:Q182477")}`, after: endpoints.search.links("wd:Q182477") },
  { name: "live.prices", before: `/api/live/prices?items=${encodeURIComponent("US:AAPL,KR:005930")}`,
    after: endpoints.live.prices(["US:AAPL", "KR:005930"]) },
  { name: "live.stream", before: `/api/live/prices/stream?items=${encodeURIComponent("US:^GSPC,US:KRW=X")}&interval=5`,
    after: endpoints.live.stream(["US:^GSPC", "US:KRW=X"], 5) },
  { name: "sector", before: `/api/sector/rotation?period=${"1M"}`, after: endpoints.macro.sectorRotation("1M") },
  { name: "13f.portfolio", before: `/api/sec13f/portfolio?cik=${"0001067983"}&quarters=${"8"}&topN=${"15"}`,
    after: endpoints.institution.portfolio("0001067983", "8", "15") },
  ...[[s("0001067983,0001336528"), s("2026-06-30")], [s(""), s("")]].map(([ciks, reportDate]) => ({
    name: `13f.consensus ciks=${ciks || "없음"}`,
    before: `/api/sec13f/consensus?minHolders=${"3"}&topN=40${
      ciks ? `&ciks=${ciks}` : ""
    }${reportDate ? `&reportDate=${reportDate}` : ""}`,
    after: endpoints.institution.consensus({ minHolders: "3", topN: 40, ciks, reportDate }),
  })),
  ...[s("2026-06-30"), s("")].map((reportDate) => ({
    name: `13f.newBuys reportDate=${reportDate || "없음"}`,
    before: `/api/sec13f/new-buys?minHolders=${"2"}` +
      (reportDate ? `&reportDate=${encodeURIComponent(reportDate)}` : ""),
    after: endpoints.institution.newBuys("2", reportDate),
  })),
  { name: "guru.holders", before: `/api/guru/holders?q=${encodeURIComponent("APPLE INC")}`,
    after: endpoints.institution.guruHolders("APPLE INC") },
  { name: "guru.risk", before: `/api/guru/risk?cik=${"0001067983"}&benchmark=${"SPY"}&years=${"1"}`,
    after: endpoints.institution.guruRisk("0001067983", "SPY", "1") },
  { name: "scorecard", before: `/api/stock/scorecard?symbol=${"AAPL"}&benchmark=${"SPY"}&years=${"1"}`,
    after: endpoints.insight.scorecard("AAPL", "SPY", "1") },
  { name: "correlation",
    before: `/api/analytics/correlation?x=${encodeURIComponent("liquidity:net")}&y=${encodeURIComponent("etf:QQQ")}` +
      `&window=${"60"}&years=${"5"}&mode=${"change"}`,
    after: endpoints.insight.correlation({ x: "liquidity:net", y: "etf:QQQ", window: "60", years: "5", mode: "change" }) },
  { name: "regime", before: `/api/analytics/regime?years=${"5"}`, after: endpoints.insight.regime("5") },
  { name: "alerts.rule", before: `/api/alerts/rules/${3}`, after: endpoints.alerts.rule(3) },
  { name: "alerts.inbox", before: `/api/alerts/inbox?limit=${50}`, after: endpoints.alerts.inbox(50) },
  { name: "admin.user", before: `/api/admin/users/${7}`, after: endpoints.admin.user(7) },
  { name: "admin.audit", before: `/api/admin/audit?limit=${100}`, after: endpoints.admin.audit(100) },
  { name: "regimeLog", before: `/api/analytics/regime/log?limit=${"90"}`, after: endpoints.insight.regimeLog(90) },
  { name: "regimeTrackRecord", before: `/api/analytics/regime/track-record?asset=${encodeURIComponent("069500.KS")}`,
    after: endpoints.insight.regimeTrackRecord("069500.KS") },
  { name: "eventReaction", before: `/api/analytics/event-reaction?x=${encodeURIComponent("etf:UUP")}&y=${encodeURIComponent("etf:XLRE")}&move=5&direction=abs&threshold=2.5`,
    after: endpoints.insight.eventReaction({ x: "etf:UUP", y: "etf:XLRE", move: "5", direction: "abs", threshold: "2.5" }) },
  { name: "cot.asset", before: `/api/cot/asset?name=${encodeURIComponent("S&P 500 E-Mini")}`,
    after: endpoints.positioning.cotAsset("S&P 500 E-Mini") },
  { name: "cot.extremes",
    before: `/api/cot/extremes?name=${encodeURIComponent("S&P 500 E-Mini")}` + `&percentile=${"90"}&lookbackWeeks=${"156"}`,
    after: endpoints.positioning.cotExtremes("S&P 500 E-Mini", "90", "156") },
  { name: "krx.futures", before: "/api/krx/futures?days=60", after: endpoints.positioning.krxFutures(60) },
  { name: "krx.intraday", before: "/api/krx/intraday?minutes=30", after: endpoints.positioning.krxIntraday(30) },
  { name: "radar.ranking",
    before: `/api/radar/ranking?market=${"KOSPI"}&investor=${encodeURIComponent("외국인")}` +
      `&tradeType=${encodeURIComponent("순매수")}&intervalType=${"DAY"}&topN=${"30"}`,
    after: endpoints.positioning.radarRanking({ market: "KOSPI", investor: "외국인", tradeType: "순매수", intervalType: "DAY", topN: "30" }) },
  { name: "radar.consensus",
    before: `/api/radar/consensus?market=${"KOSDAQ"}&tradeType=${encodeURIComponent("순매도")}` +
      `&intervalType=${"DAY"}&topN=${"30"}`,
    after: endpoints.positioning.radarConsensus({ market: "KOSDAQ", tradeType: "순매도", intervalType: "DAY", topN: "30" }) },
  ...[s("2026-09-25"), s("")].map((date) => ({
    name: `radar.history obsDate=${date || "없음"}`,
    before: `/api/radar/history?market=${encodeURIComponent("KOSPI")}&investor=${encodeURIComponent(
      "외국인",
    )}&tradeType=${encodeURIComponent("순매수")}&latest=true${date ? `&obsDate=${date}` : ""}`,
    after: endpoints.positioning.radarHistory({ market: "KOSPI", investor: "외국인", tradeType: "순매수", obsDate: date }),
  })),
  { name: "kr.stockFlows", before: `/api/kr/stock-flows?codes=${"005930,000660"}`,
    after: endpoints.positioning.stockFlows("005930,000660") },
  { name: "kr.fundamentals", before: `/api/kr/fundamentals?codes=${"005930,000660"}`,
    after: endpoints.publicData.fundamentals("005930,000660") },
  { name: "kr.marketTotals", before: "/api/kr/market-totals?days=180", after: endpoints.publicData.marketTotals(180) },
  { name: "publicApis", before: `/api/status/public-apis?run=${3}`, after: endpoints.publicData.apiStatus(3) },
  { name: "status.refresh", before: "/api/status/refresh?runFast=true", after: endpoints.status.refresh(true) },
  { name: "status.run", before: `/api/status/run/${"macro_collected"}`, after: endpoints.status.runTask("macro_collected") },
  { name: "status.history", before: `/api/status/history?task=${encodeURIComponent("macro_collected")}&limit=1`,
    after: endpoints.status.history("macro_collected", 1) },
  { name: "ai.test", before: `/api/ai/test?engineId=${"auto"}&prompt=${encodeURIComponent("연결 확인 & 한 문장")}`,
    after: endpoints.ai.test("auto", "연결 확인 & 한 문장") },
  { name: "toss.diagnostics", before: `/api/ai/toss/diagnostics?run=${2}`, after: endpoints.toss.diagnostics(2) },
  { name: "toss.exchangeRate", before: "/api/ai/toss/exchange-rate?base=USD&quote=KRW",
    after: endpoints.toss.exchangeRate("USD", "KRW") },
  { name: "toss.indices", before: "/api/ai/toss/indices?symbols=KOSPI,KOSDAQ", after: endpoints.toss.indices("KOSPI,KOSDAQ") },
  { name: "paper.positions", before: "/api/paper/books/rules/positions", after: endpoints.paper.positions("rules") },
  { name: "paper.orders", before: "/api/paper/books/claude/orders?limit=50", after: endpoints.paper.orders("claude", 50) },
  { name: "paper.fills", before: "/api/paper/books/bench_spy/fills?limit=50", after: endpoints.paper.fills("bench_spy", 50) },
  { name: "paper.nav", before: "/api/paper/books/bench_mix/nav", after: endpoints.paper.nav("bench_mix") },
  { name: "paper.execution", before: "/api/paper/books/claude/execution?limit=50", after: endpoints.paper.execution("claude", 50) },
  { name: "paper.bookStatus", before: "/api/paper/books/rules/status", after: endpoints.paper.bookStatus("rules") },
  { name: "paper.bookReset", before: "/api/paper/books/claude/reset", after: endpoints.paper.bookReset("claude") },
  ...[s("2026-10-23"), s("")].map((asOf) => ({
    name: `paper.trackRecord asOf=${asOf || "없음"}`,
    before: `/api/paper/track-record${asOf ? `?asOf=${asOf}` : ""}`,
    after: endpoints.paper.trackRecord(asOf),
  })),
  { name: "paper.decisions", before: "/api/paper/decisions?book=rules&limit=50", after: endpoints.paper.decisions("rules", 50) },
  { name: "paper.decision", before: `/api/paper/decisions/${12}`, after: endpoints.paper.decision(12) },
  { name: "paper.frameworkVersion", before: `/api/paper/framework/versions/${0}`, after: endpoints.paper.frameworkVersion(0) },
  { name: "paper.approveProposal", before: `/api/paper/framework/proposals/${5}/approve`, after: endpoints.paper.approveProposal(5) },
  { name: "paper.rejectProposal", before: `/api/paper/framework/proposals/${5}/reject`, after: endpoints.paper.rejectProposal(5) },
  ...[true, false].map((includeExpired) => ({
    name: `paper.notes includeExpired=${includeExpired}`,
    before: `/api/paper/notes?includeExpired=${includeExpired}`,
    after: endpoints.paper.notes(includeExpired),
  })),
  { name: "paper.archiveNote", before: `/api/paper/notes/${9}`, after: endpoints.paper.archiveNote(9) },
  { name: "paper.review", before: `/api/paper/reviews/${"2026-10-30"}`, after: endpoints.paper.review("2026-10-30") },
  // 시장 단위 경로(2단계 명세 §4-16): 미국은 옛 주소 그대로(?market 없음), 한국은 ?market=KR(메모 목록은 includeExpired 뒤).
  { name: "paper.market(US).overview", before: "/api/paper/overview", after: endpoints.paper.market("US").overview },
  { name: "paper.market(KR).overview", before: "/api/paper/overview?market=KR", after: endpoints.paper.market("KR").overview },
  { name: "paper.market(US).live", before: "/api/paper/live", after: endpoints.paper.market("US").live },
  { name: "paper.market(KR).live", before: "/api/paper/live?market=KR", after: endpoints.paper.market("KR").live },
  { name: "paper.market(US).names", before: "/api/paper/names", after: endpoints.paper.market("US").names },
  { name: "paper.market(KR).names", before: "/api/paper/names?market=KR", after: endpoints.paper.market("KR").names },
  { name: "paper.market(KR).status", before: "/api/paper/status?market=KR", after: endpoints.paper.market("KR").status },
  { name: "paper.market(KR).init", before: "/api/paper/init?market=KR", after: endpoints.paper.market("KR").init },
  { name: "paper.market(KR).runRisk", before: "/api/paper/run/risk?market=KR", after: endpoints.paper.market("KR").runRisk },
  { name: "paper.market(KR).runInitialDecision", before: "/api/paper/run/initial-decision?market=KR",
    after: endpoints.paper.market("KR").runInitialDecision },
  ...[true, false].map((includeExpired) => ({
    name: `paper.market(KR).notes includeExpired=${includeExpired}`,
    before: `/api/paper/notes?includeExpired=${includeExpired}&market=KR`,
    after: endpoints.paper.market("KR").notes(includeExpired),
  })),
  { name: "paper.market(KR).reviews", before: "/api/paper/reviews?market=KR", after: endpoints.paper.market("KR").reviews },
  { name: "paper.market(KR).review", before: `/api/paper/reviews/${"2026-10-30"}?market=KR`,
    after: endpoints.paper.market("KR").review("2026-10-30") },
  { name: "paper.market(KR).runReview", before: "/api/paper/reviews/run?market=KR", after: endpoints.paper.market("KR").runReview },
  // 토스증권 실제 계좌(읽기 전용, ADR 0025) — 시장 쪽 하나(원화 KR·달러 US).
  { name: "brokerage.account(KR)", before: "/api/brokerage/account?market=KR", after: endpoints.brokerage.account("KR") },
  { name: "brokerage.account(US)", before: "/api/brokerage/account?market=US", after: endpoints.brokerage.account("US") },
  // 실제 매매(ADR 0028) — 상태(시장 쪽 하나)와 켜기 창의 예상 목록(책 코드).
  { name: "realtrade.status(KR)", before: "/api/realtrade/status?market=KR", after: endpoints.realtrade.status("KR") },
  { name: "realtrade.status(US)", before: "/api/realtrade/status?market=US", after: endpoints.realtrade.status("US") },
  { name: "realtrade.preview(KR, kr_claude2)", before: "/api/realtrade/preview?market=KR&sourceBook=kr_claude2",
    after: endpoints.realtrade.preview("KR", "kr_claude2") },
  // ISA 계좌(ADR 0034) — 보유 지우기·지시 건너뜀·되돌리기.
  { name: "isa.deletePosition", before: "/api/manual/isa/positions/005930/delete", after: endpoints.isa.deletePosition("005930") },
  { name: "isa.skipInstruction", before: `/api/manual/isa/instructions/${8}/skip`, after: endpoints.isa.skipInstruction(8) },
  { name: "isa.skipStopInstruction", before: `/api/manual/isa/stop-instructions/${6}/skip`, after: endpoints.isa.skipStopInstruction(6) },
  { name: "isa.undoTrade", before: `/api/manual/isa/trades/${9}/undo`, after: endpoints.isa.undoTrade(9) },
];

describe("API 경로 — 예전 조립식과 서버가 받는 값이 같다", () => {
  it.each(CASES)("$name", ({ before, after }) => {
    expect(received(after)).toEqual(received(before));
  });
});

describe("값 인코딩", () => {
  it("&·공백이 들어가도 파라미터가 쪼개지지 않는다", () => {
    const url = endpoints.insight.scorecard("BRK.B & CO", "S P Y", "1");
    expect(received(url).params).toEqual([["symbol", "BRK.B & CO"], ["benchmark", "S P Y"], ["years", "1"]]);
  });

  it("경로 조각도 인코딩한다", () => {
    expect(endpoints.status.runTask("a/b")).toBe("/api/status/run/a%2Fb");
    // 책 코드의 "/"가 경로를 바꾸지 않게 — 그대로 붙이면 "../init"이 /api/paper/init/reset으로 풀립니다.
    expect(endpoints.paper.bookReset("../init")).toBe("/api/paper/books/..%2Finit/reset");
  });
});

describe("모의 매매 설정 경로", () => {
  it("설정 저장은 읽기와 같은 경로에 POST하고, 이력은 그 아래", () => {
    expect(endpoints.paper.saveSettings).toBe(endpoints.paper.settings);
    expect(endpoints.paper.settings).toBe("/api/paper/settings");
    expect(endpoints.paper.settingsHistory).toBe("/api/paper/settings/history");
  });
});

describe("모의 매매 프레임·메모 경로", () => {
  it("수동 편집·제안 요청·메모 쓰기는 읽기와 같은 경로에 POST, 승인·거절·보관은 번호 아래", () => {
    expect(endpoints.paper.saveFramework).toBe(endpoints.paper.framework);
    expect(endpoints.paper.saveFrameGraph).toBe(endpoints.paper.frameGraph);
    expect(endpoints.paper.framework).toBe("/api/paper/framework");
    expect(endpoints.paper.propose).toBe(endpoints.paper.proposals);
    expect(endpoints.paper.proposals).toBe("/api/paper/framework/proposals");
    expect(endpoints.paper.createNote).toBe("/api/paper/notes");
    expect(endpoints.paper.archiveNote(12)).toBe("/api/paper/notes/12");
    expect(endpoints.paper.approveProposal(12)).toBe("/api/paper/framework/proposals/12/approve");
  });
});

describe("모의 매매 시장 단위 경로", () => {
  it("미국(market('US'))은 옛 키와 글자까지 같다 — 미국 화면 호출부·테스트 mock이 경로로 맞춤", () => {
    const us = endpoints.paper.market("US");
    expect(us.overview).toBe(endpoints.paper.overview);
    expect(us.status).toBe(endpoints.paper.status);
    expect(us.init).toBe(endpoints.paper.init);
    expect(us.runRisk).toBe(endpoints.paper.runRisk);
    expect(us.runDecision).toBe(endpoints.paper.runDecision);
    expect(us.runInitialDecision).toBe(endpoints.paper.runInitialDecision);
    expect(us.reviews).toBe(endpoints.paper.reviews);
    expect(us.runReview).toBe(endpoints.paper.runReview);
    for (const includeExpired of [true, false]) expect(us.notes(includeExpired)).toBe(endpoints.paper.notes(includeExpired));
    expect(us.review("2026-10-30")).toBe(endpoints.paper.review("2026-10-30"));
  });

  it("한국은 끝에 ?market=KR — 같은 경로에 시장 값만 더함(메모 쓰기는 본문 market이라 createNote 그대로)", () => {
    const kr = endpoints.paper.market("KR");
    expect(kr.overview).toBe("/api/paper/overview?market=KR");
    expect(kr.runDecision).toBe("/api/paper/run/decision?market=KR");
    expect(kr.notes(true)).toBe("/api/paper/notes?includeExpired=true&market=KR");
    expect(kr.review("2026-10-30")).toBe("/api/paper/reviews/2026-10-30?market=KR");
    expect(endpoints.paper.createNote).toBe("/api/paper/notes");
  });
});

describe("정보 검색 관심 대상·매체 제외 경로(계약 §6-4)", () => {
  it("목록·등록은 같은 경로(GET·POST), 지우기·봤음은 번호 아래 — 첫 화면 최근 글과 제외 목록은 따로", () => {
    expect(endpoints.search.watch).toBe("/api/search/watch");
    expect(endpoints.search.watchItem(12)).toBe("/api/search/watch/12");
    // 별칭·알림 고치기(PATCH — 계약 §9-4·9-5)도 지우기와 같은 경로를 씁니다(함수를 따로 두지 않음).
    expect(endpoints.search.watchSeen(12)).toBe("/api/search/watch/12/seen");
    expect(endpoints.search.recent).toBe("/api/search/recent");
    expect(endpoints.search.excludes).toBe("/api/search/excludes");
    expect(endpoints.search.exclude(4)).toBe("/api/search/excludes/4");
    // refresh를 주지 않으면 지금까지와 글자까지 같은 주소(캐시 키·시험 mock이 경로로 맞춤).
    expect(endpoints.search.feed("us:NVDA", "news")).toBe("/api/search/feed?e=us%3ANVDA&tab=news");
    expect(endpoints.search.feed("us:NVDA", "news", true)).toBe("/api/search/feed?e=us%3ANVDA&tab=news&refresh=1");
  });

  it("연결 보강(계약 §7-5)은 대상 키 하나만 — 공시·리서치는 feed의 탭 이름", () => {
    expect(endpoints.search.links("us:NVDA")).toBe("/api/search/links?e=us%3ANVDA");
    expect(endpoints.search.feed("kr:005930", "filings")).toBe("/api/search/feed?e=kr%3A005930&tab=filings");
    expect(endpoints.search.feed("us:NVDA", "research")).toBe("/api/search/feed?e=us%3ANVDA&tab=research");
  });

  it("AI 요약(계약 §9-6 — 운영자)은 인자 없는 POST 경로 하나 — 대상·탭·기간은 본문 {e, tab, range}", () => {
    expect(endpoints.search.summary).toBe("/api/search/summary");
  });

  it("본문 보기(운영자 — ADR 0043)는 인자 없는 POST 경로 둘 — ref는 본문(주소는 보내지 않음)", () => {
    expect(endpoints.search.article).toBe("/api/search/article");
    expect(endpoints.search.articleTranslate).toBe("/api/search/article/translate");
  });
});

describe("실제 계좌 경로(ADR 0025)", () => {
  it("읽기 경로 하나뿐이고 /api/paper 밖 — 주문·취소 경로가 없다", () => {
    expect(Object.keys(endpoints.brokerage)).toEqual(["account"]);
    expect(endpoints.brokerage.account("KR")).toBe("/api/brokerage/account?market=KR");
    expect(endpoints.brokerage.account("US")).toBe("/api/brokerage/account?market=US");
  });
});

describe("실제 매매 경로(ADR 0028)", () => {
  it("/api/realtrade 아래 읽기 둘(상태·예상 목록)과 쓰기 넷(켜기·끄기·설정 바꾸기·멈춤 해제) — 실제 계좌 조회 경로와 따로", () => {
    expect(Object.keys(endpoints.realtrade)).toEqual(["status", "preview", "enable", "disable", "update", "resume"]);
    expect(endpoints.realtrade.status("KR")).toBe("/api/realtrade/status?market=KR");
    expect(endpoints.realtrade.preview("KR", "kr_rules")).toBe("/api/realtrade/preview?market=KR&sourceBook=kr_rules");
    expect([endpoints.realtrade.enable, endpoints.realtrade.disable, endpoints.realtrade.update, endpoints.realtrade.resume]).toEqual([
      "/api/realtrade/enable", "/api/realtrade/disable", "/api/realtrade/update", "/api/realtrade/resume",
    ]);
    // 책 코드는 인코딩합니다(값이 쿼리를 쪼개지 않게).
    expect(endpoints.realtrade.preview("KR", "a&b")).toBe("/api/realtrade/preview?market=KR&sourceBook=a%26b");
  });
});

describe("ISA 계좌 경로(ADR 0029)", () => {
  it("/api/manual/isa 아래 읽기 하나와 쓰기(시작·총 잔고·수수료율·보유 고침·지우기·확인·건너뜀·지시 없는 매매·되돌리기) — 증권사 주문 경로가 없다", () => {
    expect(Object.keys(endpoints.isa)).toEqual(["account", "start", "total", "commission", "position", "deletePosition", "apply", "skipInstruction", "skipStopInstruction", "recordTrade", "undoTrade", "editTrade"]);
    expect([endpoints.isa.account, endpoints.isa.start, endpoints.isa.total, endpoints.isa.commission, endpoints.isa.position, endpoints.isa.apply]).toEqual([
      "/api/manual/isa", "/api/manual/isa/start", "/api/manual/isa/balance/total", "/api/manual/isa/balance/commission", "/api/manual/isa/positions",
      "/api/manual/isa/instructions/apply",
    ]);
    expect(endpoints.isa.deletePosition("005930")).toBe("/api/manual/isa/positions/005930/delete");
    expect(endpoints.isa.skipInstruction(3)).toBe("/api/manual/isa/instructions/3/skip");
    expect(endpoints.isa.skipStopInstruction(4)).toBe("/api/manual/isa/stop-instructions/4/skip");
    expect(endpoints.isa.recordTrade).toBe("/api/manual/isa/trades");
    expect(endpoints.isa.undoTrade(5)).toBe("/api/manual/isa/trades/5/undo");
    expect(endpoints.isa.editTrade(5)).toBe("/api/manual/isa/trades/5");
  });
});

describe("모의 매매 주간 복기 경로", () => {
  it("목록 아래에 주(날짜)별 한 건과 수동 실행", () => {
    expect(endpoints.paper.reviews).toBe("/api/paper/reviews");
    expect(endpoints.paper.review("2026-10-30")).toBe("/api/paper/reviews/2026-10-30");
    expect(endpoints.paper.runReview).toBe("/api/paper/reviews/run");
  });
});

/** endpoints의 잎(문자열 경로·경로를 만드는 함수)을 모읍니다. */
function leaves(value: unknown, out = { strings: [] as string[], functions: 0 }) {
  if (typeof value === "string") out.strings.push(value);
  else if (typeof value === "function") out.functions += 1;
  else if (value && typeof value === "object") Object.values(value).forEach((v) => leaves(v, out));
  return out;
}

/** 쿼리를 뗀 경로. 동적 조각은 문서 표기로 바꿉니다. */
const documentedForm = (url: string) => new URL(url, "http://backend").pathname
  .replace(/^\/api\/macro\/fred\/[^/]+$/, "/api/macro/fred/{seriesId}")
  .replace(/^\/api\/status\/run\/[^/]+$/, "/api/status/run/{taskName}")
  .replace(/^\/api\/admin\/users\/[^/]+$/, "/api/admin/users/{id}")
  .replace(/^\/api\/alerts\/rules\/[^/]+$/, "/api/alerts/rules/{id}")
  .replace(/^\/api\/paper\/books\/[^/]+\/(positions|orders|fills|nav|execution|status|reset)$/, "/api/paper/books/{code}/$1")
  .replace(/^\/api\/paper\/decisions\/[^/]+$/, "/api/paper/decisions/{id}")
  .replace(/^\/api\/paper\/framework\/versions\/[^/]+$/, "/api/paper/framework/versions/{version}")
  .replace(/^\/api\/paper\/framework\/proposals\/[^/]+\/(approve|reject)$/, "/api/paper/framework/proposals/{id}/$1")
  .replace(/^\/api\/paper\/notes\/[^/]+$/, "/api/paper/notes/{id}")
  .replace(/^\/api\/paper\/reviews\/(?!run$)[^/]+$/, "/api/paper/reviews/{weekEnding}")
  .replace(/^\/api\/manual\/isa\/positions\/[^/]+\/delete$/, "/api/manual/isa/positions/{symbol}/delete")
  .replace(/^\/api\/manual\/isa\/instructions\/[^/]+\/skip$/, "/api/manual/isa/instructions/{id}/skip")
  .replace(/^\/api\/manual\/isa\/stop-instructions\/[^/]+\/skip$/, "/api/manual/isa/stop-instructions/{id}/skip")
  .replace(/^\/api\/manual\/isa\/trades\/[^/]+\/undo$/, "/api/manual/isa/trades/{id}/undo")
  .replace(/^\/api\/manual\/isa\/trades\/[^/]+$/, "/api/manual/isa/trades/{id}")
  .replace(/^\/api\/info\/items\/[^/]+$/, "/api/info/items/{id}")
  .replace(/^\/api\/security\/notices\/[^/]+\/ack$/, "/api/security/notices/{nttId}/ack")
  .replace(/^\/api\/security\/notices\/[^/]+$/, "/api/security/notices/{nttId}")
  .replace(/^\/api\/search\/watch\/[^/]+\/seen$/, "/api/search/watch/{id}/seen")
  .replace(/^\/api\/search\/watch\/[^/]+$/, "/api/search/watch/{id}")
  .replace(/^\/api\/search\/excludes\/[^/]+$/, "/api/search/excludes/{id}")
  .replace(/^\/api\/sec13f\/favorites\/(?!search$)[^/]+$/, "/api/sec13f/favorites/{cik}");

describe("docs/API.md 백엔드 표와 대조", () => {
  it("화면이 부르는 경로는 모두 문서(= 백엔드 경로 목록 테스트가 대조하는 표)에 있다", () => {
    const doc = readFileSync(resolve(__dirname, "../../../../docs/API.md"), "utf8");
    // 표 형식 두 가지: `GET /api/x`(POST·DELETE·PATCH도) 또는 | GET | `/api/x` |
    const documented = new Set([...doc.matchAll(/`(?:(?:GET|POST|DELETE|PATCH) )?(\/api\/[^`?\s]*)/g)].map((m) => m[1]));
    expect(documented.size).toBeGreaterThan(50);

    const { strings, functions } = leaves(endpoints);
    const paths = [...strings, ...CASES.map(({ after }) => after)].map(documentedForm);
    expect(paths.filter((path) => !documented.has(path))).toEqual([]);
    // 경로를 만드는 함수는 모두 위 CASES에 한 줄 이상 있습니다. 새 함수를 만들었다면 CASES에 추가하고 이 숫자를 고치세요.
    expect(functions).toBe(86);
  });
});
