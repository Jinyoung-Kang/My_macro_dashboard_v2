/**
 * 검색 상세 화면 — 종목(/s/…)·지표(/markets/i/…)·기관(/institutions/<CIK>)을 고정 응답으로 그려 본다.
 *  - 값 있음: 시세 히어로·핵심 지표·회사 개요·애널리스트 의견·뉴스(원문 새 창 링크)·13F 보유 기관(기관 상세 링크)·외부 링크
 *  - 값 없음: 조회하지 않음(store_only)·받지 못함은 그 이유, 모르는 값은 "—"(0으로 채우지 않음), http(s)가 아닌 주소는 링크로 두지 않음
 *  - AI 요약: 유료·운영자만 단추, 누를 때만 부르고 근거 번호를 출처 링크로, 무료 회원은 자물쇠 안내
 *  - 라우트: 시장·코드·CIK·지표 키 모양이 틀리면 404(notFound)
 *  - 종목 팝업 창: 이름 아래 간략한 기업 설명(업종·한국어 개요 앞부분·출처), 영문 원문이면 그렇게 적고, 개요가 없으면 그리지 않는다
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import type { ReactElement } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SessionUserProvider } from "@/hooks/useSessionUser";
import { endpoints } from "@/lib/endpoints";
import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";
import { macroOverview } from "@/lib/__tests__/homeFixtures";
import type { DetailQuote, SessionUser } from "@/lib/types";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
// 그림 대신 이름만 — 차트가 받은 행과 문지르기 함수는 마지막 것을 charts에 둡니다(지표 상세의 단위 배율 시험, QA-185).
const charts = vi.hoisted(() => ({ last: null as null | { data: Record<string, unknown>[]; onScrub?: (index: number | null) => void } }));
vi.mock("@/components/charts", () => ({
  LineChart: ({ ariaLabel, data, onScrub }: { ariaLabel?: string; data: Record<string, unknown>[]; onScrub?: (index: number | null) => void }) => {
    charts.last = { data, onScrub };
    return <div role="img" aria-label={ariaLabel} />;
  },
  // 기관 상세 개요 탭의 13F 비중 히트맵·비중 추이(선) — 이름만(그림은 jsdom에서 재지 못함).
  WeightHeatmap: ({ dates }: { dates: string[] }) => <div role="img" aria-label={`비중 히트맵 ${dates.length}분기`} />,
  MultiLineSeries: ({ ariaLabel }: { ariaLabel?: string }) => <div role="img" aria-label={ariaLabel} />,
}));
const navigation = vi.hoisted(() => ({
  notFound: vi.fn(() => {
    throw new Error("NEXT_NOT_FOUND");
  }),
}));
vi.mock("next/navigation", () => navigation);

import IndicatorDetailPage from "@/app/(dashboard)/markets/i/[id]/page";
import InstitutionDetailPage from "@/app/(dashboard)/institutions/[cik]/page";
import StockDetailPage from "@/app/(dashboard)/s/[market]/[code]/page";
import { IndicatorDetailScreen } from "../IndicatorDetailScreen";
import { InstitutionDetailScreen } from "../InstitutionDetailScreen";
import { StockDetailScreen } from "../StockDetailScreen";
import { StockQuickView } from "../StockQuickView";

const PRO: SessionUser = { email: "p@test.local", role: "MEMBER", tier: "PRO" };
const FREE: SessionUser = { email: "f@test.local", role: "MEMBER", tier: "FREE" };

let reads: Record<string, unknown> = {};

beforeEach(() => {
  vi.useFakeTimers({ toFake: ["Date"] });
  vi.setSystemTime(new Date("2026-11-01T14:30:00Z"));
  reads = {};
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => {
    if (!(path in reads)) return new Promise(() => {});
    const body = reads[path];
    return body instanceof Error ? Promise.reject(body) : Promise.resolve(body);
  });
  api.apiPost.mockReset();
  navigation.notFound.mockClear();
});
afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

/** 넓은 화면(lg 이상 — 왼쪽 메뉴가 보이는 폭)으로 — MasterDetail이 대화상자 대신 오른쪽 검사 칸을 씁니다. */
function stubWide() {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
}

function renderAs(user: SessionUser | undefined, page: ReactElement) {
  return render(<SessionUserProvider user={user}>{page}</SessionUserProvider>);
}

const requested = () => api.apiGetShared.mock.calls.map(([path]) => path as string);

/** 기관 보유 줄의 보조 글(클래스 · 동작 · 비중 변화) — 조각(span)으로 나뉘어 있어 보조 글 칸(text-xs)의 글 전체로 찾습니다(QA-586). */
const subline = (text: string) => (_: string, element: Element | null) => Boolean(element?.classList.contains("text-xs") && element.textContent === text);

function appleQuote(overrides: Partial<DetailQuote> = {}): DetailQuote {
  return {
    market: "us",
    code: "AAPL",
    yahooSymbol: "AAPL",
    name: "Apple Inc.",
    exchange: "NasdaqGS",
    currency: "USD",
    kind: "EQUITY",
    price: 344.63,
    previousClose: 348.91,
    change: -4.28,
    changePct: -1.2267,
    asOf: "2026-10-30T20:00:01+00:00",
    marketState: "CLOSED",
    stats: [
      { key: "marketCap", label: "시가총액", value: 5_029_592_301_568, text: null, unit: "money" },
      { key: "trailingPE", label: "PER", value: 39.517, text: null, unit: "x" },
      { key: "dividendYield", label: "배당수익률", value: null, text: null, unit: "pct" },
    ],
    profile: { sector: "Technology", industry: "Consumer Electronics", country: "United States", website: "https://www.apple.com", employees: 166000, summary: "Apple designs devices." },
    consensus: { targetMean: 360.5, recommendation: "buy", analysts: 41 },
    research: [],
    source: { label: "Yahoo Finance(yfinance)", url: "https://finance.yahoo.com/quote/AAPL" },
    error: null,
    fetchedAt: "2026-11-01T14:29:00+00:00",
    ...overrides,
  };
}

const QUOTE = endpoints.detail.quote("us", "AAPL");
const NEWS = endpoints.detail.news({ market: "us", code: "AAPL", q: "Apple Inc." });
const TICKER = endpoints.macro.ticker("AAPL", "1y");
const HOLDERS = endpoints.institution.guruHolders("APPLE");

function appleReads(): Record<string, unknown> {
  return {
    [QUOTE]: { available: true, quote: appleQuote() },
    [NEWS]: {
      available: true,
      news: {
        items: [
          { title: "Apple beats estimates", url: "https://news.example/a", publisher: "Reuters", publishedAt: "2026-11-01T12:30:00Z", source: "Google News" },
          { title: "Odd link", url: "javascript:alert(1)", publisher: null, publishedAt: null, source: "Yahoo Finance" },
        ],
        errors: { "네이버 증권": "HTTP 503" },
        error: null,
        fetchedAt: "2026-11-01T14:29:00Z",
      },
    },
    [TICKER]: { available: true, points: [{ date: "2026-10-29", close: 348.9 }, { date: "2026-10-30", close: 344.6 }] },
    [HOLDERS]: {
      available: true,
      query: "APPLE",
      rows: [{ institution: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", cik: "0001067983", name: "APPLE INC", cusip: "037833100", weight: 21.5, value: 60_000_000_000, reportDate: "2026-06-30" }],
    },
  };
}

describe("종목 상세 — 미국", () => {
  it("대상 머리(현재가·장 상태)·가격 차트 패널·핵심 지표·개요·의견·뉴스·13F 보유 기관·외부 링크·출처를 그린다", async () => {
    reads = appleReads();
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);

    const title = await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    // 대상 머리 — 코드는 고정폭 식별자 태그(명세 §3-6), 보조 글은 거래소·종류·통화
    const header = title.closest("header") as HTMLElement;
    expect(within(header).getByText("NasdaqGS · 주식 · USD")).toBeTruthy();
    expect(within(header).getByText("AAPL").className).toContain("font-mono");
    // 지금 값·장 상태는 대상 머리(작업대 대상 문법 — 히어로 자리), 차트·기간은 가운데 '개요' 탭의 가격 차트 패널(영역 이름 그대로)
    expect(within(header).getByText("344.63")).toBeTruthy();
    expect(within(header).getByText("장 마감")).toBeTruthy();
    expect(within(header).getByText("종목")).toBeTruthy();
    const hero = screen.getByRole("region", { name: "Apple Inc. 시세" });
    expect(await within(hero).findByRole("img", { name: "Apple Inc. 시세 가격 차트" })).toBeTruthy();
    expect(within(hero).getByRole("tablist", { name: "Apple Inc. 시세 차트 기간" })).toBeTruthy();
    // 시세 '출처 보기'는 오른쪽 '출처' 패널(새 창)
    const sources = screen.getByRole("heading", { level: 2, name: "출처" }).closest("section") as HTMLElement;
    const sourceLink = within(sources).getByRole("link", { name: /출처 보기/ });
    expect(sourceLink.getAttribute("href")).toBe("https://finance.yahoo.com/quote/AAPL");
    expect(sourceLink.getAttribute("target")).toBe("_blank");

    // 핵심 지표 — 단위대로, 모르는 값은 "—"
    const stats = screen.getByRole("heading", { name: "핵심 지표" }).closest("section") as HTMLElement;
    expect(within(stats).getByText("5.030조 달러")).toBeTruthy();
    expect(within(stats).getByText("39.52배")).toBeTruthy();
    expect(within(stats).getByText("—")).toBeTruthy();

    expect(screen.getByText("Consumer Electronics")).toBeTruthy();
    expect(screen.getByText("166,000명")).toBeTruthy();
    expect(screen.getByText("360.50 USD")).toBeTruthy();
    expect(screen.getByText("매수")).toBeTruthy();

    // 뉴스(가운데 '뉴스' 탭) — 원문 새 창 링크, http(s)가 아닌 주소는 글만, 실패한 출처는 한 줄
    fireEvent.click(screen.getByRole("tab", { name: "뉴스" }));
    const article = await screen.findByRole("link", { name: /Apple beats estimates/ });
    expect(article.getAttribute("href")).toBe("https://news.example/a");
    expect(article.getAttribute("target")).toBe("_blank");
    expect(article.getAttribute("rel")).toBe("noopener noreferrer");
    expect(screen.getByText("Reuters · 2시간 전 · Google News")).toBeTruthy();
    expect(screen.getByText("Odd link").closest("a")).toBeNull();
    expect(screen.getByText(/일부 출처를 받지 못했습니다 — 네이버 증권: HTTP 503/)).toBeTruthy();
    // 뉴스는 시세(회사 이름)를 읽은 뒤 한 번만 — 이름 없는 요청을 먼저 보내지 않는다
    expect(requested().filter((path) => path.startsWith("/api/detail/news"))).toEqual([NEWS]);

    // 13F 보유 기관(가운데 '보유 기관' 탭 — 목록-검사): 공시 이름으로 찾은 줄, 줄을 누르면 검사(좁은 화면 대화상자)에 '기관 상세 열기'
    fireEvent.click(screen.getByRole("tab", { name: "보유 기관" }));
    const list = await screen.findByRole("list", { name: "13F 보유 기관" });
    const holder = within(list).getByRole("button", { name: /버크셔 해서웨이 \(Berkshire Hathaway\)/ });
    expect(within(holder).getByText("21.50%")).toBeTruthy();
    fireEvent.click(holder);
    const dialog = await screen.findByRole("dialog", { name: "버크셔 해서웨이 (Berkshire Hathaway)" });
    expect(within(dialog).getByRole("link", { name: "기관 상세 열기" }).getAttribute("href")).toBe("/institutions/0001067983");
    expect(within(dialog).getByText("037833100").className).toContain("font-mono");
    fireEvent.keyDown(dialog, { key: "Escape" });

    const links = screen.getByRole("heading", { name: "다른 곳에서 보기" }).closest("section") as HTMLElement;
    expect(within(links).getAllByRole("link").map((link) => link.getAttribute("href"))).toEqual([
      "https://finance.yahoo.com/quote/AAPL",
      "https://www.google.com/finance?q=AAPL",
      "https://www.investing.com/search/?q=Apple%20Inc.",
      "https://www.sec.gov/cgi-bin/browse-edgar?action=getcompany&CIK=AAPL",
    ]);
  });

  it("넓은 화면의 보유 기관 — 줄을 고르면 대화상자 없이 검사 칸(목록 이름 — 줄 이름의 영역)에 속성과 '기관 상세 열기', j/k로 옮김", async () => {
    stubWide();
    reads = appleReads();
    (reads[HOLDERS] as { rows: unknown[] }).rows.push({
      institution: "합성 연기금", cik: "0000000012", name: "APPLE INC", cusip: "037833100", weight: 1.5, value: 4e9, reportDate: "2026-06-30",
    });
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    fireEvent.click(await screen.findByRole("tab", { name: "보유 기관" }));
    const list = await screen.findByRole("list", { name: "13F 보유 기관" });
    // 처음에는 고른 줄 없음(안내 글) — 보유 기관은 저절로 고르지 않음
    expect(screen.getByText(/줄을 고르면 이 칸에 자세한 값이 나옵니다/)).toBeTruthy();
    const [first, second] = within(list).getAllByRole("button");
    fireEvent.click(first);
    expect(screen.queryByRole("dialog")).toBeNull();
    const inspector = screen.getByRole("region", { name: "13F 보유 기관 — 버크셔 해서웨이 (Berkshire Hathaway)" });
    expect(first.getAttribute("aria-current")).toBe("true");
    expect(within(inspector).getByRole("link", { name: "기관 상세 열기" }).getAttribute("href")).toBe("/institutions/0001067983");
    expect(within(inspector).getByText("2026-06-30")).toBeTruthy();
    fireEvent.keyDown(first, { key: "j" });
    expect(document.activeElement).toBe(second);
    expect(screen.getByRole("region", { name: "13F 보유 기관 — 합성 연기금" })).toBeTruthy();
  });

  it("가운데 탭 — 개요·뉴스·보유 기관(리서치는 리포트가 있을 때만), 숨긴 탭의 뉴스·13F도 처음에 읽는다", async () => {
    reads = appleReads();
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    const tablist = screen.getByRole("tablist", { name: "Apple Inc. 내용" });
    expect(within(tablist).getAllByRole("tab").map((tab) => tab.textContent)).toEqual(["개요", "뉴스", "보유 기관"]);
    await waitFor(() => expect(requested()).toContain(NEWS));
    await waitFor(() => expect(requested()).toContain(HOLDERS));
    expect(screen.queryByRole("list", { name: "13F 보유 기관" })).toBeNull();
  });

  it("같은 Yahoo 심볼의 지표(매크로 카드)가 있으면 '연결'에 그 지표 상세, 정보 검색 대상(지수는 대상이 아니라 없음)", async () => {
    const GSPC = endpoints.detail.quote("us", "^GSPC");
    reads = {
      [GSPC]: { available: true, quote: appleQuote({ code: "^GSPC", yahooSymbol: "^GSPC", name: "S&P 500", kind: "INDEX", exchange: "SNP" }) },
      [endpoints.macro.overview(false)]: macroOverview(),
    };
    renderAs(PRO, <StockDetailScreen market="us" code="^GSPC" />);
    await screen.findByRole("heading", { level: 1, name: "S&P 500" });
    const links = (await screen.findByRole("heading", { level: 2, name: "연결" })).closest("section") as HTMLElement;
    expect(within(links).getByRole("link", { name: "S&P 500 지표 상세" }).getAttribute("href")).toBe("/markets/i/sp500");
    expect(within(links).queryByRole("link", { name: /정보 검색/ })).toBeNull();
    cleanup();

    // 미국 주식 — 정보 검색 대상 화면(us:<티커>)은 머리 동작과 '연결' 두 곳, 같은 심볼의 지표는 없음
    reads = { ...appleReads(), [endpoints.macro.overview(false)]: macroOverview() };
    renderAs(FREE, <StockDetailScreen market="us" code="AAPL" />);
    const title = await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    const header = title.closest("header") as HTMLElement;
    expect(within(header).getByRole("link", { name: "정보 검색에서 보기" }).getAttribute("href")).toBe("/search?e=us:AAPL&tab=timeline&range=30d");
    const connect = screen.getByRole("heading", { level: 2, name: "연결" }).closest("section") as HTMLElement;
    expect(within(connect).getAllByRole("link").map((link) => link.getAttribute("href"))).toEqual(["/search?e=us:AAPL&tab=timeline&range=30d"]);

    // 국내 종목은 매크로 개요를 읽지 않는다(매크로 카드 티커는 Yahoo 심볼)
    cleanup();
    api.apiGetShared.mockClear();
    renderAs(PRO, <StockDetailScreen market="kr" code="005930" />);
    await screen.findByRole("heading", { level: 1, name: "005930" });
    expect(requested()).not.toContain(endpoints.macro.overview(false));
  });

  it("한국어 개요(네이버 해외주식)가 있으면 제목은 한글 이름·영문은 보조 줄, 개요·업종·섹터·나라는 한국어, 출처 링크", async () => {
    reads = appleReads();
    reads[QUOTE] = {
      available: true,
      quote: appleQuote({
        nameKo: "애플",
        profile: { sector: "Technology", industry: "Consumer Electronics", country: "United States", website: null, employees: null,
          summary: "Apple designs devices.", summaryKo: "애플은 기기를 설계한다.\n서비스도 판다.", industryKo: "전화 및 소형 장치",
          koSource: { label: "네이버 증권 해외주식 기업 개요", url: "https://m.stock.naver.com/worldstock/stock/AAPL.O/overview" } },
      }),
    };
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    const koTitle = await screen.findByRole("heading", { level: 1, name: "애플" });
    expect(within(koTitle.closest("header") as HTMLElement).getByText("Apple Inc. · NasdaqGS · 주식 · USD")).toBeTruthy();
    expect(within(koTitle.closest("header") as HTMLElement).getByText("AAPL").className).toContain("font-mono");
    // 섹터·업종·나라는 왼쪽 '회사 개요' 속성, 사업 설명 글과 그 출처는 가운데 개요 탭의 '회사 소개'
    const card = screen.getByRole("heading", { name: "회사 개요" }).closest("section") as HTMLElement;
    expect(within(card).getByText("기술")).toBeTruthy();
    expect(within(card).getByText("전화 및 소형 장치")).toBeTruthy();
    expect(within(card).getByText("미국")).toBeTruthy();
    const about = screen.getByRole("heading", { name: "회사 소개" }).closest("section") as HTMLElement;
    expect(within(about).getByText(/애플은 기기를 설계한다/)).toBeTruthy();
    expect(within(about).queryByText("Apple designs devices.")).toBeNull();
    expect(within(about).getByRole("link", { name: /한국어 개요 출처/ }).getAttribute("href")).toBe(
      "https://m.stock.naver.com/worldstock/stock/AAPL.O/overview");
    expect(screen.queryByText("한국어 개요가 없어 Yahoo 영문 원문을 보입니다.")).toBeNull();
  });

  it("회사 소개 — 영문 원문이면 그렇게 적고, 10줄을 넘게 그려지면 접고 '자세히'로 편다(넘지 않으면 단추 없음)", async () => {
    reads = appleReads();
    const { unmount } = renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    let about = (await screen.findByRole("heading", { name: "회사 소개" })).closest("section") as HTMLElement;
    expect(within(about).getByText("Apple designs devices.")).toBeTruthy();
    expect(within(about).getByText("한국어 개요가 없어 Yahoo 영문 원문을 보입니다.")).toBeTruthy();
    // jsdom은 높이를 재지 않아(0) 넘치지 않음 — 단추 없이 다 보임
    expect(within(about).queryByRole("button", { name: "자세히" })).toBeNull();
    unmount();

    // 그린 높이가 접은 높이보다 크면(넘침) '자세히' — 누르면 펴고 '접기'
    const scroll = vi.spyOn(HTMLElement.prototype, "scrollHeight", "get").mockReturnValue(400);
    const client = vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockReturnValue(240);
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    about = (await screen.findByRole("heading", { name: "회사 소개" })).closest("section") as HTMLElement;
    const more = await within(about).findByRole("button", { name: "자세히" });
    const text = within(about).getByText("Apple designs devices.");
    expect(more.getAttribute("aria-expanded")).toBe("false");
    expect(more.getAttribute("aria-controls")).toBe(text.id);
    expect(text.className).toContain("line-clamp-[10]");
    fireEvent.click(more);
    expect(within(about).getByRole("button", { name: "접기" }).getAttribute("aria-expanded")).toBe("true");
    expect(text.className).not.toContain("line-clamp-[10]");
    scroll.mockRestore();
    client.mockRestore();
  });

  // QA-610: '자세히'·'접기'는 글자 셋·둘인 따로 선 글 단추라 TEXT_TARGET(높이 44px)만으로는 가로가 글 폭(42·28px)이었습니다 — lg 미만 누름 자리 44x44
  // (명세 §3)에 못 미침. 가로 하한(min-w-11)을 lg 미만에만 줍니다(넓은 화면은 글 폭 그대로). jsdom은 배치를 재지 않아 클래스로 봅니다(실제 크기는
  // 브라우저 측정). 수정 전(재현 커밋에서는 it.fails)에는 두 단추의 class 목록에 'min-w-11'·'lg:min-w-0'이 없었습니다.
  it("회사 소개 '자세히'·'접기' 단추는 lg 미만에서 가로도 44px(min-w-11), 넓은 화면은 글 폭(lg:min-w-0)", async () => {
    reads = appleReads();
    const scroll = vi.spyOn(HTMLElement.prototype, "scrollHeight", "get").mockReturnValue(400);
    const client = vi.spyOn(HTMLElement.prototype, "clientHeight", "get").mockReturnValue(240);
    try {
      renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
      const about = (await screen.findByRole("heading", { name: "회사 소개" })).closest("section") as HTMLElement;
      const classTokens = (element: Element) => (element.getAttribute("class") ?? "").split(/\s+/).filter(Boolean);
      const more = await within(about).findByRole("button", { name: "자세히" });
      expect(classTokens(more)).toEqual(expect.arrayContaining(["min-h-11", "lg:min-h-0", "min-w-11", "lg:min-w-0"]));
      fireEvent.click(more);
      const less = within(about).getByRole("button", { name: "접기" });
      expect(classTokens(less)).toEqual(expect.arrayContaining(["min-h-11", "lg:min-h-0", "min-w-11", "lg:min-w-0"]));
    } finally {
      scroll.mockRestore();
      client.mockRestore();
    }
  });

  it("뉴스는 한 쪽에 5건 — 이전·다음 단추와 쪽 표시", async () => {
    reads = appleReads();
    reads[NEWS] = {
      available: true,
      news: {
        items: Array.from({ length: 12 }, (_, at) => ({
          title: `기사 ${at + 1}`, url: `https://news.example/${at + 1}`, publisher: "연합인포맥스",
          publishedAt: "2026-11-01T12:30:00Z", source: "연합인포맥스",
        })),
        errors: {}, error: null, fetchedAt: "2026-11-01T14:29:00Z",
      },
    };
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    fireEvent.click(await screen.findByRole("tab", { name: "뉴스" }));
    expect(await screen.findByRole("link", { name: /기사 1\b/ })).toBeTruthy();
    const pager = screen.getByRole("navigation", { name: "뉴스 쪽" });
    expect(within(pager).getByText("1 / 3쪽 · 12건")).toBeTruthy();
    expect(screen.queryByRole("link", { name: /기사 6/ })).toBeNull();
    expect((within(pager).getByRole("button", { name: "이전" }) as HTMLButtonElement).disabled).toBe(true);
    fireEvent.click(within(pager).getByRole("button", { name: "다음" }));
    expect(screen.getByRole("link", { name: /기사 6/ })).toBeTruthy();
    expect(screen.queryByRole("link", { name: /기사 1\b/ })).toBeNull();
    fireEvent.click(within(pager).getByRole("button", { name: "다음" }));
    expect(within(pager).getByText("3 / 3쪽 · 12건")).toBeTruthy();
    expect((within(pager).getByRole("button", { name: "다음" }) as HTMLButtonElement).disabled).toBe(true);
  });

  it("AI 요약 — 누를 때만 부르고, 근거 번호를 출처 링크로 바꾼다", async () => {
    reads = appleReads();
    api.apiPost.mockResolvedValue({
      status: true,
      summary: "한 줄 요약: 애플은 하락 마감 [1]\n핵심:\n- 실적 상회 [2]",
      model: "claude-haiku-5-5",
      generatedAtKst: "2026-11-01 23:30 KST",
      cached: false,
      sources: [
        { n: 1, label: "시세·지표 — Yahoo Finance(yfinance)", url: "https://finance.yahoo.com/quote/AAPL" },
        { n: 2, label: "Reuters — Apple beats estimates", url: "https://news.example/a" },
      ],
      quota: { used: 1, limit: 20 },
      error: null,
    });
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    expect(api.apiPost).not.toHaveBeenCalled();

    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: "AI 요약 만들기" }));
    });
    expect(api.apiPost).toHaveBeenCalledWith("/api/detail/summary", { market: "us", code: "AAPL", q: "Apple Inc.", label: "Apple Inc." });
    const card = screen.getByRole("heading", { name: "AI 요약" }).closest("section") as HTMLElement;
    expect(within(card).getByText("한 줄 요약: 애플은 하락 마감")).toBeTruthy();
    expect(within(card).getByText("실적 상회")).toBeTruthy();
    const marks = within(card).getAllByRole("link", { name: /^\[\d\]/ });
    expect(marks.map((mark) => mark.getAttribute("href"))).toEqual(["https://finance.yahoo.com/quote/AAPL", "https://news.example/a"]);
    expect(within(within(card).getByRole("list", { name: "요약 근거" })).getAllByRole("listitem")).toHaveLength(2);
    expect(within(card).getByText("claude-haiku-5-5 · 2026-11-01 23:30 KST · 오늘 1/20건")).toBeTruthy();
  });

  it.fails("QA-1129: 시세를 읽는 동안에는 AI 요약을 부르지 않는다 — 회사 이름 없는 유료 요약이 나가지 않게", async () => {
    // 시세 응답이 오지 않음(reads에 없음 — 끝나지 않는 요청)
    api.apiPost.mockImplementation(() => new Promise(() => {}));
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    await act(async () => {});
    const button = screen.getByRole("button", { name: "AI 요약 만들기" }) as HTMLButtonElement;
    await act(async () => {
      fireEvent.click(button);
    });
    expect(api.apiPost).not.toHaveBeenCalled();
    expect(button.disabled).toBe(true);
  });

  it("QA-1129: 시세를 받지 못하면 코드만으로 AI 요약을 부를 수 있고, 시세를 다시 읽는 동안에도 단추가 잠기지 않는다", async () => {
    reads = { [QUOTE]: new Error("수집기 응답 없음") };
    api.apiPost.mockResolvedValue({ status: false, summary: null, model: null, generatedAtKst: null, cached: false, sources: [], quota: null, error: "가짜 오류" });
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    const retry = (await screen.findAllByRole("button", { name: "다시 시도" }))[0];
    const button = screen.getByRole("button", { name: "AI 요약 만들기" }) as HTMLButtonElement;
    expect(button.disabled).toBe(false);

    reads = {}; // 다시 읽기는 끝나지 않음
    button.focus();
    await act(async () => {
      fireEvent.click(retry);
    });
    expect(button.disabled).toBe(false);
    expect(document.activeElement).toBe(button);
    await act(async () => {
      fireEvent.click(button);
    });
    expect(api.apiPost).toHaveBeenCalledWith("/api/detail/summary", { market: "us", code: "AAPL", q: undefined, label: "AAPL" });
  });

  it("무료 회원에게는 요약 단추 대신 유료 등급 안내, 데모 열람은 쓰지 않는다는 안내", async () => {
    reads = appleReads();
    renderAs(FREE, <StockDetailScreen market="us" code="AAPL" />);
    await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    let card = screen.getByRole("heading", { name: "AI 요약" }).closest("section") as HTMLElement;
    expect(within(card).queryByRole("button")).toBeNull();
    expect(within(card).getByText("유료 등급 기능")).toBeTruthy();
    cleanup();

    renderAs({ email: null, role: "MEMBER", tier: "PRO", demo: true }, <StockDetailScreen market="us" code="AAPL" />);
    await screen.findByRole("heading", { level: 1, name: "Apple Inc." });
    card = screen.getByRole("heading", { name: "AI 요약" }).closest("section") as HTMLElement;
    expect(within(card).queryByRole("button")).toBeNull();
    expect(within(card).getByText("데모 열람에서는 AI 요약을 쓰지 않습니다.")).toBeTruthy();
  });

  it("시세를 조회하지 않으면(store_only) 그 이유를 적고, 값은 지어내지 않는다", async () => {
    reads = { [QUOTE]: { available: false, message: "store_only 모드에서는 외부 시세를 조회하지 않습니다." } };
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    expect(await screen.findByText("store_only 모드에서는 외부 시세를 조회하지 않습니다.")).toBeTruthy();
    expect(screen.getByRole("heading", { level: 1, name: "AAPL" })).toBeTruthy();
    // 회사 이름을 모르면 13F 보유 기관을 찾지 않는다
    expect(requested().some((path) => path.startsWith("/api/guru/holders"))).toBe(false);
  });

  // QA-190과 같은 원인: 시세 읽기가 실패했거나 조회하지 않으면(store_only) 히어로는 그 이유를 적지만, '핵심 지표' 카드는 시세가 없으면 늘 '불러오는 중'
  // (role=status, aria-busy)이었습니다. 카드도 그 이유를 적고, 실패면 다시 시도 단추가 있습니다 — 그 단추는 대상 머리에 하나입니다(좁은 화면에서
  // 왼쪽 칸이 처음에 접혀도 보이게 — 2026-11-16 결정 2 검토 지적, 지표 상세 QA-588과 같은 자리). 카드에는 까닭 글만 남습니다.
  it("QA-190 시세를 읽지 못했거나 조회하지 않으면 핵심 지표 카드도 '불러오는 중'이 아니라 그 이유(실패면 머리에 다시 시도)", async () => {
    reads = { [QUOTE]: { available: false, message: "store_only 모드에서는 외부 시세를 조회하지 않습니다." } };
    const { unmount } = renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    await screen.findAllByText("store_only 모드에서는 외부 시세를 조회하지 않습니다.");
    expect(screen.queryByRole("status", { name: "핵심 지표를 불러오는 중" })).toBeNull();
    expect(screen.getByText("시세를 받지 않아 핵심 지표가 없습니다.")).toBeTruthy();
    unmount();

    reads = { [QUOTE]: new Error("시세 서버가 응답하지 않습니다.") };
    renderAs(PRO, <StockDetailScreen market="us" code="AAPL" />);
    await waitFor(() => expect(screen.getAllByText("시세 서버가 응답하지 않습니다.").length).toBeGreaterThan(0));
    expect(screen.queryByRole("status", { name: "핵심 지표를 불러오는 중" })).toBeNull();
    const card = screen.getByRole("heading", { level: 2, name: "핵심 지표" }).closest("section") as HTMLElement;
    expect(within(card).getByText("시세를 읽지 못해 핵심 지표가 없습니다.")).toBeTruthy();
    expect(within(card).queryByRole("button", { name: "다시 시도" })).toBeNull();
    const header = screen.getByRole("heading", { level: 1, name: "AAPL" }).closest("header") as HTMLElement;
    const before = requested().filter((entry) => entry === QUOTE).length;
    fireEvent.click(within(header).getByRole("button", { name: "다시 시도" }));
    await waitFor(() => expect(requested().filter((entry) => entry === QUOTE)).toHaveLength(before + 1));
  });
});

describe("종목 상세 — 국내", () => {
  it("네이버 시세(원 정수)·증권사 리포트, 13F 보유 기관은 찾지 않는다, 외부 링크는 네이버가 먼저", async () => {
    const quote = appleQuote({
      market: "kr", code: "005930", yahooSymbol: "005930.KS", name: "삼성전자", exchange: "코스피", currency: "KRW", kind: "stock",
      price: 71200, change: -800, changePct: -1.11, marketState: "CLOSE",
      stats: [{ key: "per", label: "PER", value: null, text: "13.21배", unit: "text" }],
      profile: null, consensus: { targetMean: 89000, recommendation: "4.00", analysts: null },
      research: [{ title: "메모리 회복", broker: "키움증권", date: "2026-10-30", url: "https://finance.naver.com/research/company_read.naver?nid=1" }],
      source: { label: "네이버 증권", url: "https://m.stock.naver.com/domestic/stock/005930" },
    });
    reads = { [endpoints.detail.quote("kr", "005930")]: { available: true, quote } };
    renderAs(PRO, <StockDetailScreen market="kr" code="005930" />);

    expect(await screen.findByRole("region", { name: "삼성전자 시세" })).toBeTruthy();
    const header = screen.getByRole("heading", { level: 1, name: "삼성전자" }).closest("header") as HTMLElement;
    expect(within(header).getByText("71,200")).toBeTruthy();
    expect(within(header).getByText("원")).toBeTruthy();
    expect(screen.getByText("13.21배")).toBeTruthy();
    expect(screen.getByText("89,000 원")).toBeTruthy();
    expect(screen.getByText("평균 4.00 / 5")).toBeTruthy();
    // 증권사 리포트는 가운데 '리서치' 탭(리포트가 있을 때만), 13F 보유 기관 탭은 없음
    expect(screen.getAllByRole("tab").map((tab) => tab.textContent)).toEqual(expect.arrayContaining(["개요", "뉴스", "리서치"]));
    expect(screen.queryByRole("tab", { name: "보유 기관" })).toBeNull();
    fireEvent.click(screen.getByRole("tab", { name: "리서치" }));
    expect(screen.getByRole("link", { name: /메모리 회복/ }).getAttribute("href")).toBe("https://finance.naver.com/research/company_read.naver?nid=1");
    await waitFor(() => expect(requested()).toContain(endpoints.macro.ticker("005930.KS", "1y")));
    expect(requested().some((path) => path.startsWith("/api/guru/holders"))).toBe(false);
    const links = screen.getByRole("heading", { name: "다른 곳에서 보기" }).closest("section") as HTMLElement;
    expect(within(links).getAllByRole("link")[0].textContent).toContain("네이버 증권");
  });
});

describe("종목 팝업 창", () => {
  const trigger = <button type="button">AAPL 열기</button>;
  const koSource = { label: "네이버 증권 해외주식 기업 개요", url: "https://m.stock.naver.com/worldstock/stock/AAPL.O/overview" };

  it("이름 아래 간략한 기업 설명 — 업종(한국어)·개요 앞 문장들·출처, 전체 개요는 상세 화면", async () => {
    const summaryKo = "애플은 스마트폰, 개인용 컴퓨터, 태블릿, 웨어러블을 설계·제조·판매한다.\n제품은 iPhone, Mac, iPad를 포함한다.\n\n"
      + "서비스는 광고, AppleCare, 클라우드 서비스, 디지털 콘텐츠와 결제 서비스를 포함하며 앱스토어를 통해 다양한 앱을 판다.\n"
      + "고객이 애플리케이션과 책, 음악, 비디오, 게임, 팟캐스트를 찾아 내려받을 수 있는 플랫폼도 운영한다.";
    reads = { [QUOTE]: { available: true, quote: appleQuote({ nameKo: "애플",
      profile: { ...appleQuote().profile!, summaryKo, industryKo: "전화 및 소형 장치", koSource } }) } };
    renderAs(PRO, <StockQuickView market="us" code="AAPL" trigger={trigger} />);
    fireEvent.click(screen.getByRole("button", { name: "AAPL 열기" }));

    const brief = await screen.findByRole("region", { name: "기업 설명" });
    expect(within(brief).getByText("기술 · 전화 및 소형 장치")).toBeTruthy();
    // 160자 안의 문장까지(넷째 문장은 빠짐 — 줄바꿈은 공백)
    expect(within(brief).getByText("애플은 스마트폰, 개인용 컴퓨터, 태블릿, 웨어러블을 설계·제조·판매한다. 제품은 iPhone, Mac, iPad를 포함한다. "
      + "서비스는 광고, AppleCare, 클라우드 서비스, 디지털 콘텐츠와 결제 서비스를 포함하며 앱스토어를 통해 다양한 앱을 판다.")).toBeTruthy();
    expect(within(brief).queryByText(/팟캐스트/)).toBeNull();
    expect(within(brief).getByText("출처 네이버 증권 해외주식 기업 개요 · 전체 개요는 상세 화면")).toBeTruthy();
    expect(screen.getByRole("link", { name: "상세 화면 열기" }).getAttribute("href")).toBe("/s/us/AAPL");
  });

  it("한국어 개요가 없으면 영문 원문 앞부분이라고 적고, 개요가 없으면 설명을 그리지 않는다", async () => {
    reads = { [QUOTE]: { available: true, quote: appleQuote() } };
    const { unmount } = renderAs(PRO, <StockQuickView market="us" code="AAPL" trigger={trigger} />);
    fireEvent.click(screen.getByRole("button", { name: "AAPL 열기" }));
    const brief = await screen.findByRole("region", { name: "기업 설명" });
    expect(within(brief).getByText("Apple designs devices.")).toBeTruthy();
    expect(within(brief).getByText(/한국어 개요가 없어 영문 원문의 앞부분입니다/)).toBeTruthy();
    unmount();

    reads = { [QUOTE]: { available: true, quote: appleQuote({ profile: null }) } };
    renderAs(PRO, <StockQuickView market="us" code="AAPL" trigger={trigger} />);
    fireEvent.click(screen.getByRole("button", { name: "AAPL 열기" }));
    await screen.findByRole("link", { name: "상세 화면 열기" });
    await waitFor(() => expect(screen.getByText("Apple Inc.")).toBeTruthy());
    expect(screen.queryByRole("region", { name: "기업 설명" })).toBeNull();
  });
});

describe("지표 상세", () => {
  const KR_HOLIDAYS = "/api/calendar/kr-holidays";

  it("대상 머리(카드 값)·가격 차트 패널(Yahoo 차트)·같은 범주 지표(상세 링크)·뉴스 검색어·Yahoo 시세 상세 링크", async () => {
    reads = {
      [endpoints.macro.overview(false)]: macroOverview(),
      [KR_HOLIDAYS]: { available: true, years: {} },
      [endpoints.macro.ticker("^GSPC", "1y")]: { available: true, points: [{ date: "2026-10-29", close: 7600 }, { date: "2026-10-30", close: 7622.99 }] },
    };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="sp500" />);

    const title = await screen.findByRole("heading", { level: 1, name: "S&P 500" });
    // 지금 값은 대상 머리(작업대 대상 문법 — 히어로 자리), 차트·출처 캡션은 가운데 '개요' 탭의 가격 차트 패널(영역 이름은 지표 이름 그대로)
    const header = title.closest("header") as HTMLElement;
    expect(within(header).getByText("7,622.99")).toBeTruthy();
    expect(within(header).getByText("지표")).toBeTruthy();
    // 티커는 고정폭 식별자 태그, 보조 글은 범주
    expect(within(header).getByText("^GSPC").className).toContain("font-mono");
    expect(within(header).getByText("미국 주가지수 및 선물")).toBeTruthy();
    const hero = screen.getByRole("region", { name: "S&P 500" });
    // 출처 캡션은 선을 그린 뒤에만(QA-579 후속)
    expect(await within(hero).findByRole("img", { name: "S&P 500 가격 차트" })).toBeTruthy();
    expect(within(hero).getByText("차트: Yahoo Finance ^GSPC 일별 종가")).toBeTruthy();
    await waitFor(() => expect(requested()).toContain(endpoints.macro.ticker("^GSPC", "1y")));
    await waitFor(() => expect(requested()).toContain(endpoints.detail.news({ q: "S&P 500" })));
    expect(screen.getByRole("link", { name: /S&P 500 선물 \(ES\)/ }).getAttribute("href")).toBe("/markets/i/sp500_fut");
    expect(screen.getByRole("link", { name: "^GSPC 시세·핵심 지표 보기" }).getAttribute("href")).toBe("/s/us/%5EGSPC");
  });

  it("왼쪽 속성(범주·티커·카드 키 고정폭·전일·출처, 모르면 '—')·오른쪽 연결(정보 검색)·출처 패널", async () => {
    reads = { [endpoints.macro.overview(false)]: macroOverview(), [KR_HOLIDAYS]: { available: true, years: {} } };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="kospi200_night_scraped" />);
    await screen.findByRole("heading", { level: 1, name: "코스피200 야간선물" });

    const props = screen.getByRole("heading", { level: 2, name: "속성" }).closest("section") as HTMLElement;
    const row = (label: string) => within(props).getByText(label).closest("div") as HTMLElement;
    expect(within(row("범주")).getByText("아시아 주요 주가지수")).toBeTruthy();
    expect(within(row("카드 키")).getByText("kospi200_night_scraped").className).toContain("font-mono");
    // 티커가 없는 카드 — '—'(0이나 빈칸이 아님)
    expect(within(row("티커")).getByText("—")).toBeTruthy();
    expect(within(row("값 출처")).getByText("TradingView Scanner · 참고 시세")).toBeTruthy();

    // 차트가 없는 카드 — 차트 패널은 이유 한 줄, 출처 패널의 차트 줄은 '—'와 사유
    const hero = screen.getByRole("region", { name: "코스피200 야간선물" });
    expect(within(hero).getByText("이 카드는 Yahoo 티커가 없어 차트를 그리지 않습니다.")).toBeTruthy();
    const sources = screen.getByRole("heading", { level: 2, name: "출처" }).closest("section") as HTMLElement;
    expect(within(sources).getByText("차트를 그리지 않음")).toBeTruthy();

    const links = screen.getByRole("heading", { level: 2, name: "연결" }).closest("section") as HTMLElement;
    expect(within(links).getByRole("link", { name: "‘코스피200 야간선물’ 정보 검색" }).getAttribute("href")).toBe(
      `/search?q=${encodeURIComponent("코스피200 야간선물")}`,
    );
  });

  it("가운데 탭 — 개요·뉴스, 화살표는 포커스만 옮기고 누르면 연다. 숨긴 뉴스 탭도 처음에 읽는다", async () => {
    reads = { [endpoints.macro.overview(false)]: macroOverview(), [KR_HOLIDAYS]: { available: true, years: {} } };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="sp500" />);
    await screen.findByRole("heading", { level: 1, name: "S&P 500" });
    const tablist = screen.getByRole("tablist", { name: "S&P 500 내용" });
    const [overview, news] = within(tablist).getAllByRole("tab");
    expect(overview.getAttribute("aria-selected")).toBe("true");
    expect(news.textContent).toBe("뉴스");
    const panel = screen.getByRole("tabpanel", { name: "개요" });
    expect(overview.getAttribute("aria-controls")).toBe(panel.id);
    // 뉴스 탭을 열지 않아도 뉴스를 읽는다(요청 시점이 탭이 없던 때와 같음) — 숨긴 탭의 제목은 보이지 않음
    await waitFor(() => expect(requested()).toContain(endpoints.detail.news({ q: "S&P 500" })));
    expect(screen.queryByRole("heading", { name: "주요 뉴스" })).toBeNull();

    overview.focus();
    fireEvent.keyDown(overview, { key: "ArrowRight" });
    expect(document.activeElement).toBe(news);
    expect(news.getAttribute("aria-selected")).toBe("false");
    fireEvent.click(news);
    expect(news.getAttribute("aria-selected")).toBe("true");
    expect(screen.getByRole("tabpanel", { name: "뉴스" })).toBeTruthy();
    expect(screen.getByRole("heading", { name: "주요 뉴스" })).toBeTruthy();
    expect(screen.queryByRole("region", { name: "S&P 500" })).toBeNull();
    // 오갈 때 다시 읽지 않는다(모두 마운트된 채로 숨김만 바뀜)
    const newsCalls = requested().filter((path) => path.startsWith("/api/detail/news")).length;
    fireEvent.click(overview);
    expect(screen.getByRole("region", { name: "S&P 500" })).toBeTruthy();
    expect(requested().filter((path) => path.startsWith("/api/detail/news"))).toHaveLength(newsCalls);
  });

  it("뜻이 다른 티커(2년물 ZT=F)는 차트를 부르지 않고 이유를 적는다, 없는 키는 그렇게 말한다", async () => {
    const overview = macroOverview();
    overview.categories.push({
      id: "ust",
      title: "미국 국채 수익률",
      items: [{ key: "us02y", name: "미국채 2년물 수익률(%)", ticker: "ZT=F", status: "ok", priceStr: "3.512", market: "ust" }],
    });
    reads = { [endpoints.macro.overview(false)]: overview, [KR_HOLIDAYS]: { available: true, years: {} } };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="us02y" />);
    expect(await screen.findByText(/Yahoo 티커 ZT=F는 선물 가격이라 차트를 그리지 않습니다/)).toBeTruthy();
    expect(requested().some((path) => path.startsWith("/api/macro/ticker"))).toBe(false);
    // 뉴스 카드는 지표를 찾은 뒤 따로 부르므로 이유 문장보다 늦게 요청될 수 있다(간헐 실패 — 2026-11-02 검증)
    await waitFor(() => expect(requested()).toContain(endpoints.detail.news({ q: "미국채 2년물 수익률" })));
    cleanup();

    renderAs(PRO, <IndicatorDetailScreen indicatorKey="nope" />);
    expect(await screen.findByRole("heading", { level: 1, name: "지표를 찾지 못했습니다" })).toBeTruthy();
    expect(screen.getByRole("link", { name: "매크로 지표 전체 보기" }).getAttribute("href")).toBe("/macro");
  });

  // QA-185: 엔/원 카드는 100엔당(수집기 market.quote_scale이 1엔당 값에 100을 곱함)인데, 지표 상세 차트는 카드 티커 JPYKRW=X의 Yahoo 1엔당 원값을
  // 그대로 그려 차트·문지른 큰 숫자가 940에서 9.4로 바뀌었습니다. 차트 점에도 카드와 같은 배율 규칙(점마다 — 이미 100엔당이면 그대로)을 씁니다.
  it("QA-185 엔/원 100엔당 카드의 차트·문지른 값은 카드와 같은 단위(1엔당 점 × 100, 이미 100엔당인 점은 그대로)", async () => {
    const overview = macroOverview();
    overview.categories.push({
      id: "fx2",
      title: "환율",
      items: [{ key: "jpykrw", name: "엔/원 100엔당 (JPY/KRW)", ticker: "JPYKRW=X", status: "ok", priceStr: "940.12", deltaStr: "+1.20 (+0.13%)",
        market: "fx" }],
    });
    reads = {
      [endpoints.macro.overview(false)]: overview,
      [KR_HOLIDAYS]: { available: true, years: {} },
      [endpoints.macro.ticker("JPYKRW=X", "1y")]: { available: true, points: [
        { date: "2026-10-01", close: 9.31 }, { date: "2026-10-02", close: 935.5 }, { date: "2026-11-03", close: 9.41 },
      ] },
    };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="jpykrw" />);
    const hero = await screen.findByRole("region", { name: "엔/원 100엔당 (JPY/KRW)" });
    await waitFor(() => expect(within(hero).getByRole("img", { name: "엔/원 100엔당 (JPY/KRW) 가격 차트" })).toBeTruthy());
    const values = (charts.last?.data ?? []).map((row) => row.close as number);
    expect(values.map((value) => Math.round(value * 100) / 100)).toEqual([931, 935.5, 941]);
    act(() => charts.last?.onScrub?.(2));
    expect(within(hero).getByText("941.00")).toBeTruthy();
    expect(within(hero).queryByText("9.41")).toBeNull();
  });
});

describe("기관 상세", () => {
  it("13F 보고 평가액·분기 추이·상위 보유 종목·기관 소개·뉴스(영문 이름)·SEC 링크", async () => {
    reads = {
      [endpoints.institution.portfolio("0001067983", 8, 30)]: {
        available: true,
        cik: "0001067983",
        institution: { name: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", desc: "가치투자 포트폴리오" },
        collectedAtKst: "2026-11-01 09:00 KST",
        ageSeconds: 3600,
        quarters: [
          { filingDate: "2026-08-14", reportDate: "2026-06-30", totalValue: 280_000_000_000, holdingCount: 40 },
          { filingDate: "2026-05-15", reportDate: "2026-03-31", totalValue: 260_000_000_000, holdingCount: 41 },
        ],
        latest: { reportDate: "2026-06-30", filingDate: "2026-08-14", totalValue: 280_000_000_000 },
        holdings: [
          { name: "APPLE INC", cusip: "037833100", class: "COM", value: 60_000_000_000, shares: 300_000_000, weight: 21.5, weightDiff: -1.25, sharesDiff: null, action: "감소" },
          { name: "NEW CO", cusip: "000000000", class: "COM", value: null, shares: null, weight: null, weightDiff: null, sharesDiff: null, action: "신규" },
        ],
        weightHistory: { dates: ["2026-03-31", "2026-06-30"], series: { "APPLE INC": [22.75, 21.5], "NEW CO": [0, null] } },
      },
    };
    renderAs(PRO, <InstitutionDetailScreen cik="0001067983" />);

    const title = await screen.findByRole("heading", { level: 1, name: "버크셔 해서웨이 (Berkshire Hathaway)" });
    // 13F 보고 평가액·보고일은 대상 머리(히어로 자리), 분기 추이는 가운데 '개요' 탭의 '분기별 13F 보고 평가액' 패널(차트 이름 그대로)
    const header = title.closest("header") as HTMLElement;
    expect(within(header).getByText("2,800억 달러")).toBeTruthy();
    expect(within(header).getByText("13F 보고 평가액")).toBeTruthy();
    expect(within(header).getByText("보고 기준일 2026-06-30 · 공시일 2026-08-14")).toBeTruthy();
    expect(within(header).getByText("CIK 0001067983").className).toContain("font-mono");
    const hero = screen.getByRole("region", { name: "분기별 13F 보고 평가액" });
    expect(within(hero).getByRole("img", { name: "버크셔 해서웨이 (Berkshire Hathaway) 분기별 13F 보고 평가액" })).toBeTruthy();
    // 개요 탭 차례 — 분기별 평가액 추이 → 비중 히트맵 → 비중 추이(선) → AI 요약(2026-11-23 요청 — 13F 화면과 같은 두 패널, 같은 응답)
    const overview = screen.getByRole("tabpanel", { name: "개요" });
    expect(within(overview).getAllByRole("heading", { level: 2 }).map((heading) => heading.textContent)).toEqual([
      "분기별 13F 보고 평가액",
      "상위 종목 분기별 비중 히트맵",
      "상위 종목 분기별 비중 추이 (선)",
      expect.stringContaining("AI 요약"),
    ]);
    expect(within(overview).getByRole("img", { name: "비중 히트맵 2분기" })).toBeTruthy();
    expect(within(overview).getByRole("img", { name: "버크셔 해서웨이 (Berkshire Hathaway) 상위 종목 분기별 비중 추이" })).toBeTruthy();
    // 보유 종목(가운데 '보유 종목' 탭) — 13F 화면과 같은 '보유 종목 상세' 표: 이름 단추(종목 팝업)·비중, 모르는 값은 "—", 원화 환산용 원/달러를 읽음
    fireEvent.click(screen.getByRole("tab", { name: "보유 종목" }));
    const holdingsTab = screen.getByRole("tabpanel", { name: "보유 종목" });
    expect(within(holdingsTab).getByRole("heading", { level: 2, name: "보유 종목 상세 (기준일 2026-06-30)" })).toBeTruthy();
    const table = within(holdingsTab).getByRole("table");
    // 티커가 없는 줄은 공시 이름으로 찾은 후보를 고르는 창(13F 화면과 같은 HoldingQuickLink)
    expect(within(table).getByRole("button", { name: "APPLE INC 종목 후보 창 열기" })).toBeTruthy();
    expect(within(table).getByText("21.50%")).toBeTruthy();
    expect(within(table).getAllByText("—").length).toBeGreaterThan(0);
    expect(requested()).toContain(endpoints.macro.usdkrw);
    // 기관 소개는 왼쪽 속성의 긴 글 줄
    const props = screen.getByRole("heading", { level: 2, name: "속성" }).closest("section") as HTMLElement;
    expect(within(props).getByText("가치투자 포트폴리오")).toBeTruthy();
    expect(within(props).getByText("40종목")).toBeTruthy();
    await waitFor(() => expect(requested()).toContain(endpoints.detail.news({ q: "Berkshire Hathaway" })));
    expect(screen.getByRole("link", { name: /SEC EDGAR 13F 공시/ }).getAttribute("href")).toBe(
      "https://www.sec.gov/cgi-bin/browse-edgar?action=getcompany&CIK=0001067983&type=13F-HR",
    );
    // 연결 — 13F 포트폴리오와 정보 검색 대상 화면(cik:<10자리>), 머리 동작에도 같은 대상
    const connect = screen.getByRole("heading", { level: 2, name: "연결" }).closest("section") as HTMLElement;
    expect(within(connect).getAllByRole("link").map((link) => link.getAttribute("href"))).toEqual([
      "/institutions",
      "/search?e=cik:0001067983&tab=timeline&range=30d",
    ]);
    expect(within(header).getByRole("link", { name: "정보 검색에서 보기" }).getAttribute("href")).toBe("/search?e=cik:0001067983&tab=timeline&range=30d");
  });

  it("보유 종목 표 — 좁은 화면은 줄 맨 앞 단추가 대화상자(속성·정보 검색에서 찾기), 응답 30줄 모두와 개수 줄", async () => {
    // 백엔드가 비중 상위 30줄(topN)로 잘라 보내고, 전체 종목 수는 최신 분기 holdingCount(QA-585)
    const holdings = Array.from({ length: 30 }, (_, at) => ({
      name: `SYNTHETIC HOLDING ${at + 1}`, cusip: `00000${String(at).padStart(4, "0")}`, class: "COM", value: 1e9, shares: 1000 + at,
      weight: 3, weightDiff: at === 0 ? -12.345 : null, sharesDiff: at === 0 ? -500 : null, action: at === 0 ? "감소" : "유지",
    }));
    reads = {
      [endpoints.institution.portfolio("0001067983", 8, 30)]: {
        available: true, cik: "0001067983", institution: { name: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", desc: "" },
        quarters: [{ filingDate: "2026-08-14", reportDate: "2026-06-30", totalValue: 280e9, holdingCount: 32 }],
        latest: { reportDate: "2026-06-30", filingDate: "2026-08-14", totalValue: 280e9 }, holdings,
      },
    };
    renderAs(PRO, <InstitutionDetailScreen cik="0001067983" />);
    fireEvent.click(await screen.findByRole("tab", { name: "보유 종목" }));
    const inspect = await screen.findAllByRole("button", { name: /13F 줄 자세히$/ });
    expect(inspect).toHaveLength(30);
    expect(screen.getByText("32종목 가운데 비중 상위 30종목")).toBeTruthy();

    fireEvent.click(inspect[0]);
    const dialog = await screen.findByRole("dialog", { name: "SYNTHETIC HOLDING 1" });
    expect(within(dialog).getByText("\u2212500주")).toBeTruthy();
    expect(within(dialog).getByText("1,000주")).toBeTruthy();
    expect(within(dialog).getByRole("link", { name: "정보 검색에서 찾기" }).getAttribute("href")).toBe(`/search?q=${encodeURIComponent("SYNTHETIC HOLDING 1")}`);
  });

  it("넓은 화면의 보유 종목 — 처음에 첫 줄을 검사 칸에 보이고(대화상자 없음), 고른 줄이 바뀌면 검사 칸도", async () => {
    stubWide();
    reads = {
      [endpoints.institution.portfolio("0001067983", 8, 30)]: {
        available: true, cik: "0001067983", institution: { name: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", desc: "" },
        quarters: [], latest: { reportDate: "2026-06-30", filingDate: "2026-08-14", totalValue: 280e9 },
        holdings: [
          { name: "APPLE INC", cusip: "037833100", class: "COM", value: 60e9, shares: 300_000_000, weight: 21.5, weightDiff: -1.25, sharesDiff: null, action: "감소" },
          { name: "BANK AMER CORP", cusip: "060505104", class: "COM", value: 30e9, shares: 1e9, weight: 10.7, weightDiff: null, sharesDiff: null, action: "유지" },
        ],
      },
    };
    renderAs(PRO, <InstitutionDetailScreen cik="0001067983" />);
    fireEvent.click(await screen.findByRole("tab", { name: "보유 종목" }));
    const inspector = await screen.findByRole("region", { name: "보유 종목 자세히 — APPLE INC" });
    expect(within(inspector).getByText("037833100").className).toContain("font-mono");
    expect(within(inspector).getByText("\u22121.25%p")).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "BANK AMER CORP 13F 줄 자세히" }));
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(screen.getByRole("region", { name: "보유 종목 자세히 — BANK AMER CORP" })).toBeTruthy();
  });

  it("가운데 탭 — 개요·보유 종목·뉴스, 화살표는 포커스만 옮기고 누르면 연다", async () => {
    reads = {
      [endpoints.institution.portfolio("0001067983", 8, 30)]: {
        available: true, cik: "0001067983", institution: { name: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", desc: "" }, quarters: [], holdings: [],
      },
    };
    renderAs(PRO, <InstitutionDetailScreen cik="0001067983" />);
    await screen.findByRole("heading", { level: 1, name: "버크셔 해서웨이 (Berkshire Hathaway)" });
    const tablist = screen.getByRole("tablist", { name: "버크셔 해서웨이 (Berkshire Hathaway) 내용" });
    const tabs = within(tablist).getAllByRole("tab");
    expect(tabs.map((tab) => tab.textContent)).toEqual(["개요", "보유 종목", "뉴스"]);
    tabs[0].focus();
    fireEvent.keyDown(tabs[0], { key: "End" });
    expect(document.activeElement).toBe(tabs[2]);
    expect(tabs[0].getAttribute("aria-selected")).toBe("true");
    fireEvent.click(tabs[2]);
    expect(screen.getByRole("tabpanel", { name: "뉴스" })).toBeTruthy();
    // 2분기 미만이면 추이 대신 그 까닭(개요 탭)
    fireEvent.click(tabs[0]);
    expect(screen.getByText("분기가 둘 이상이어야 추이를 그립니다(지금 0분기).")).toBeTruthy();
    // 보유 종목이 없으면 그 글
    fireEvent.click(tabs[1]);
    expect(screen.getByText("보유 종목이 없습니다.")).toBeTruthy();
  });

  // QA-190: 13F 포트폴리오 읽기가 실패하면(추적하지 않는 CIK는 400, 백엔드 일시 실패) 히어로는 오류를 보였지만 상위 보유 종목 카드는 error를 보지 않아
  // '불러오는 중'(role=status, aria-busy)으로 남았습니다. 카드도 그 까닭을 적고, 다시 시도 단추는 늘 보이는 대상 머리에 하나입니다(보유 종목은 기본이
  // 아닌 탭이라 처음에 숨어 있음 — QA-609, 종목 상세 시세 실패와 같은 자리). 카드에는 까닭 글만 남습니다.
  it("QA-190 13F 포트폴리오를 읽지 못하면 상위 보유 종목 카드는 '불러오는 중'이 아니라 그 까닭(다시 시도는 머리에)", async () => {
    const path = endpoints.institution.portfolio("1234567", 8, 30);
    reads = { [path]: new Error("추적하지 않는 기관입니다.") };
    renderAs(PRO, <InstitutionDetailScreen cik="1234567" />);
    await waitFor(() => expect(screen.getAllByText("추적하지 않는 기관입니다.").length).toBeGreaterThan(0));
    // 상위 보유 종목은 가운데 '보유 종목' 탭(대상 문법 — P4)
    fireEvent.click(screen.getByRole("tab", { name: "보유 종목" }));
    expect(screen.queryByRole("status", { name: "보유 종목을 불러오는 중" })).toBeNull();
    const card = screen.getByRole("heading", { level: 2, name: "보유 종목 상세" }).closest("section") as HTMLElement;
    expect(within(card).getByText("13F 포트폴리오를 읽지 못해 보유 종목이 없습니다.")).toBeTruthy();
    expect(within(card).queryByRole("button", { name: "다시 시도" })).toBeNull();
    const header = screen.getByRole("heading", { level: 1, name: "CIK 1234567" }).closest("header") as HTMLElement;
    expect(within(header).getByText("추적하지 않는 기관입니다.")).toBeTruthy();
    fireEvent.click(within(header).getByRole("button", { name: "다시 시도" }));
    await waitFor(() => expect(requested().filter((entry) => entry === path)).toHaveLength(2));
  });
});

describe("라우트", () => {
  it("시장·코드·CIK·지표 키 모양이 틀리면 404, 맞으면 그 화면", async () => {
    await expect(StockDetailPage({ params: Promise.resolve({ market: "jp", code: "7203" }) })).rejects.toThrow("NEXT_NOT_FOUND");
    await expect(StockDetailPage({ params: Promise.resolve({ market: "kr", code: "5930" }) })).rejects.toThrow("NEXT_NOT_FOUND");
    await expect(InstitutionDetailPage({ params: Promise.resolve({ cik: "abc" }) })).rejects.toThrow("NEXT_NOT_FOUND");
    await expect(IndicatorDetailPage({ params: Promise.resolve({ id: "a%2Fb" }) })).rejects.toThrow("NEXT_NOT_FOUND");
    const page = await StockDetailPage({ params: Promise.resolve({ market: "us", code: "brk-b" }) });
    expect(page.props).toMatchObject({ market: "us", code: "BRK-B" });
  });
});

describe("뉴스 카드의 정보 검색 링크(ADR 0041)", () => {
  const newsCard = async () => (await screen.findByRole("heading", { name: "주요 뉴스" })).closest("section") as HTMLElement;
  // 뉴스는 가운데 '뉴스' 탭 안(작업대 대상 문법) — 사용자가 탭을 열면 보입니다.
  const openTab = async (name: string) => fireEvent.click(await screen.findByRole("tab", { name }));

  it("종목 — 회사 이름으로 정보 검색(/search?q=)", async () => {
    reads = appleReads();
    renderAs(FREE, <StockDetailScreen market="us" code="AAPL" />);
    await openTab("뉴스");
    const card = await newsCard();
    await waitFor(() =>
      expect(within(card).getByRole("link", { name: "정보 검색" }).getAttribute("href")).toBe(`/search?q=${encodeURIComponent("Apple Inc.")}`),
    );
  });

  it("기관 — 영문 이름, 지표 — 뉴스 검색어와 같은 말로", async () => {
    reads = { [endpoints.macro.overview(false)]: macroOverview(), "/api/calendar/kr-holidays": { available: true, years: {} } };
    renderAs(PRO, <IndicatorDetailScreen indicatorKey="sp500" />);
    await openTab("뉴스");
    expect(within(await newsCard()).getByRole("link", { name: "정보 검색" }).getAttribute("href")).toBe(`/search?q=${encodeURIComponent("S&P 500")}`);
    cleanup();

    // 기관 이름은 13F 포트폴리오 응답에만 있어, 받은 뒤에 영문 이름으로(받기 전에는 자리표시 'CIK …'로 부르지 않음 — QA-453).
    reads = {
      [endpoints.institution.portfolio("0001067983", 8, 30)]: {
        available: true,
        cik: "0001067983",
        institution: { name: "🇺🇸 버크셔 해서웨이 (Berkshire Hathaway)", desc: "" },
        quarters: [],
        holdings: [],
      },
    };
    renderAs(PRO, <InstitutionDetailScreen cik="0001067983" />);
    await openTab("뉴스");
    await waitFor(async () =>
      expect(within(await newsCard()).getByRole("link", { name: "정보 검색" }).getAttribute("href")).toBe(`/search?q=${encodeURIComponent("Berkshire Hathaway")}`),
    );
  });
});
