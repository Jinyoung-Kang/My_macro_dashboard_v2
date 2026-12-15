/**
 * 모의매매 결정 로그 — 결정 기록을 다섯 건씩 쪽으로 나누고 왼쪽 묶음을 위쪽에 붙임(2026-12-15 사용자 요청 — 복기 기록과 같은 방식).
 *
 * 예전에는 최근 50건이 한 목록이었습니다 — 운영에서 한국 Claude 계좌는 줄 하나 198~438px(다섯 줄 1,442~1,862px·전체 약 17,000px), 규칙 계좌는 78~98px.
 * 붙어 있는 상세 칸(1,600~3,100px)의 화면 아래 부분은 목록 끝까지 내려야 보였습니다(잰 값은 작업대 진행 기록).
 *
 *  - 다섯 건씩: 쪽 단추('결정 기록 쪽')는 목록 아래 같은 왼쪽 묶음, 넓은 배치에서 그 묶음이 붙고 화면 높이 한도 안에서 목록만 스크롤
 *  - 거래일 묶음 머리는 그 쪽의 줄로 다시 묶음
 *  - 쪽을 넘기면 고름이 풀리고(안내 글) 상세를 저절로 읽지 않음 — 상세는 고를 때 그 결정 한 건만 한 번
 *  - 좁은 배치(대화상자): 쪽 단추는 쪽만 옮기고 대화상자를 열지 않음
 *  - 계좌를 바꾸면 첫 쪽부터, 다섯 건 이하면 쪽 단추 없음
 * jsdom은 배치를 계산하지 않아 붙음·넘침은 클래스로만 봅니다(실제 스크롤은 QA 스택 브라우저 확인).
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
// 매번 같은 객체를 돌려줘야 합니다 — 새 함수면 그것을 의존성으로 쓰는 effect가 끝없이 다시 돕니다.
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
vi.mock("@/components/charts", () => ({
  SERIES_COLORS: { blue: "#3987e5", orange: "#d95926", green: "#199e70" },
  LineChart: () => null,
  MultiLineSeries: () => null,
}));

import PaperPage from "@/components/screens/paper/PaperScreen";
import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

function book(code: string, over: Record<string, unknown> = {}) {
  return {
    code, kind: "BENCHMARK", label: code, status: "ACTIVE", startedOn: "2026-10-23", initialCash: 100000,
    cash: 50, nav: 100000, equityValue: 99950, exposurePct: 99.95, returnPct: 0,
    lastObservedAtKst: "2026-10-24 05:15", positions: 1, staleCount: 0, stats: null, benchmark: null, ...over,
  };
}

const OVERVIEW = {
  available: true, initialized: true, startDate: "2026-10-23", limits: [], jobs: [], pendingBackfill: [],
  books: [book("rules", { kind: "RULES", label: "규칙 계좌" }), book("claude", { kind: "CLAUDE", label: "Claude 계좌" }), book("bench_spy", { label: "SPY 계좌" })],
  navSeries: { dates: [], books: {} }, quotes: null, selection: null, gate: null,
};

function decision(id: number, bookCode: string, day: string, over: Record<string, unknown> = {}) {
  return {
    id, book: bookCode, asOfTradingDate: day, kind: "SCHEDULED", status: "NO_TRADE", decidedAtKst: `${day} 07:31`,
    model: null, frameworkVersion: null, settingsVersion: 1, selectionAsOf: day, targetExposurePct: null,
    summary: `결정 ${id}의 요약`, orderCount: 0, rejectedCount: 0, pricesFinal: true, error: null, ...over,
  };
}

function detail(row: ReturnType<typeof decision>) {
  return {
    available: true,
    decision: { ...row, packet: null, packetHash: null, usage: null, noteIds: null, latencyMs: 35, retryCount: 0, response: { notes: ["처리 메모 한 줄"] } },
    orders: [],
  };
}

/** 최근이 위 — 결정 20~14(일곱 건). 12-10에는 둘(정기 19·장중 확인 18)이라 다섯 줄의 끝이 거래일 12-08 가운데가 아닌 12-07에서 끊깁니다. */
const RULES_SEVEN = [
  decision(20, "rules", "2026-12-11"),
  decision(19, "rules", "2026-12-10"),
  decision(18, "rules", "2026-12-10", { kind: "CHECKPOINT", decidedAtKst: "2026-12-10 23:40" }),
  decision(17, "rules", "2026-12-09"),
  decision(16, "rules", "2026-12-08"),
  decision(15, "rules", "2026-12-07"),
  decision(14, "rules", "2026-12-04"),
];
const CLAUDE_SEVEN = [31, 32, 33, 34, 35, 36, 37].reverse().map((id) => decision(id, "claude", `2026-12-${String(id - 20).padStart(2, "0")}`));

/** 경로(정확히 일치) → 응답. 없는 경로는 끝나지 않는 요청. */
let reads: Record<string, unknown> = {};

beforeEach(() => {
  reads = {
    "/api/paper/overview": OVERVIEW,
    "/api/paper/decisions?book=rules&limit=50": { available: true, decisions: RULES_SEVEN },
    "/api/paper/decisions?book=claude&limit=50": { available: true, decisions: CLAUDE_SEVEN },
  };
  api.apiPost.mockReset();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (path in reads ? Promise.resolve(reads[path]) : new Promise(() => {})));
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

function stubWide() {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
}

const list = () => screen.getByRole("list", { name: "결정 기록" });
const keys = () => [...list().querySelectorAll("button[data-item-key]")].map((button) => button.getAttribute("data-item-key"));
const days = () => within(list()).getAllByRole("heading", { level: 3 }).map((heading) => heading.textContent);
const pager = () => screen.getByRole("navigation", { name: "결정 기록 쪽" });
const pageText = () => within(pager()).getByText(/^\d+\/\d+쪽$/).textContent;
const turn = (name: string) => fireEvent.click(within(pager()).getByRole("button", { name }));
const detailReads = () => api.apiGetShared.mock.calls.filter(([path]) => /^\/api\/paper\/decisions\/\d+$/.test(String(path))).map(([path]) => String(path));

describe("결정 기록 — 다섯 건씩 쪽으로, 왼쪽 묶음은 위쪽에 붙음", () => {
  it("넓은 화면: 일곱 건이면 다섯 건 + '1/2쪽' — 쪽 단추는 목록 아래 같은 묶음(붙음·화면 높이 한도), 거래일 머리는 그 쪽의 줄로", async () => {
    stubWide();
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });

    expect(keys()).toEqual(["20", "19", "18", "17", "16"]);
    expect(days()).toEqual(["거래일 2026-12-11", "거래일 2026-12-10", "거래일 2026-12-09", "거래일 2026-12-08"]);
    expect(pageText()).toBe("1/2쪽");
    const column = list().parentElement as HTMLElement;
    expect(column.hasAttribute("data-master-list")).toBe(true);
    expect(column.contains(pager())).toBe(true);
    expect(list().compareDocumentPosition(pager()) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(column.className.split(/\s+/)).toEqual(
      expect.arrayContaining(["self-start", "@min-[48rem]:sticky", "max-h-[calc(100dvh-5rem-var(--section-strip-h,0px))]"]),
    );
    expect(list().className.split(/\s+/)).toContain("overflow-y-auto");
    // 쪽 단추는 검사 칸 안이 아닙니다.
    expect(screen.getByRole("region", { name: "결정 기록 — 고른 줄 없음" }).contains(pager())).toBe(false);
    // 패널 설명이 다섯 건씩임을 적습니다.
    expect(screen.getByText(/다섯 건씩 나눠 보이고/)).toBeTruthy();
    // 열 때 상세를 읽지 않습니다.
    expect(detailReads()).toEqual([]);
  });

  it("넓은 화면: 고르면 그 결정 한 건을 한 번 읽고, 쪽을 넘기면 고름이 풀려 안내 글 — 첫 줄을 저절로 읽지 않는다", async () => {
    stubWide();
    reads["/api/paper/decisions/19"] = detail(RULES_SEVEN[1]);
    reads["/api/paper/decisions/14"] = detail(RULES_SEVEN[6]);
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });

    act(() => (list().querySelector('button[data-item-key="19"]') as HTMLButtonElement).click());
    const inspector = await screen.findByRole("region", { name: "결정 기록 — 2026-12-10 정기" });
    await within(inspector).findByRole("region", { name: "2026-12-10 정기 상세" });
    expect(detailReads()).toEqual(["/api/paper/decisions/19"]);

    turn("다음");
    expect(keys()).toEqual(["15", "14"]);
    expect(days()).toEqual(["거래일 2026-12-07", "거래일 2026-12-04"]);
    expect(pageText()).toBe("2/2쪽");
    expect(within(screen.getByRole("region", { name: "결정 기록 — 고른 줄 없음" })).getByText(/결정을 고르면 이 칸에/)).toBeTruthy();
    expect(detailReads()).toEqual(["/api/paper/decisions/19"]);

    act(() => (list().querySelector('button[data-item-key="14"]') as HTMLButtonElement).click());
    await screen.findByRole("region", { name: "결정 기록 — 2026-12-04 정기" });
    await waitFor(() => expect(detailReads()).toEqual(["/api/paper/decisions/19", "/api/paper/decisions/14"]));
    expect(pageText()).toBe("2/2쪽");

    // 첫 쪽으로 돌아와도 앞서 고른 결정을 되살리지 않습니다.
    turn("이전");
    expect(keys()).toEqual(["20", "19", "18", "17", "16"]);
    expect(screen.getByRole("region", { name: "결정 기록 — 고른 줄 없음" })).toBeTruthy();
    expect(detailReads()).toHaveLength(2);
  });

  it("좁은 화면: 쪽 단추는 쪽만 옮기고 대화상자를 열지 않는다 — 줄을 누르면 그 결정의 대화상자, 묶음은 붙지 않는다", async () => {
    reads["/api/paper/decisions/15"] = detail(RULES_SEVEN[5]);
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });
    expect(keys()).toHaveLength(5);
    expect((list().parentElement as HTMLElement).getAttribute("class")).toBe("min-w-0");

    turn("다음");
    expect(keys()).toEqual(["15", "14"]);
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(detailReads()).toEqual([]);

    fireEvent.click(list().querySelector('button[data-item-key="15"]') as HTMLButtonElement);
    const dialog = await screen.findByRole("dialog", { name: "2026-12-07 정기" });
    expect(detailReads()).toEqual(["/api/paper/decisions/15"]);

    // 닫은 뒤에도 쪽 단추가 쪽을 옮깁니다 — 닫힌 결정이 쪽을 붙잡지 않고, 대화상자가 다시 열리거나 상세를 다시 읽지 않습니다.
    fireEvent.keyDown(dialog, { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(pageText()).toBe("2/2쪽");
    turn("이전");
    expect(keys()).toEqual(["20", "19", "18", "17", "16"]);
    expect(screen.queryByRole("dialog")).toBeNull();
    expect(detailReads()).toEqual(["/api/paper/decisions/15"]);
  });

  // QA-1050 — 복기 기록의 QA-1049와 같은 원인입니다. 내려 읽다가 다른 결정을 고르면 격자를 머리로 올린 직후 그 결정의 상세를 읽는 동안 검사 칸이
  // '읽는 중' 한 줄(126px)로 줄어 격자가 목록 높이까지 줄고, 창이 크거나 줄이 적은 쪽에서는 스크롤 범위가 올린 자리보다 짧아져 화면이 위로 튀었습니다
  // (운영 1920×1000 미국 규칙 계좌 500 → 321px, 1440×800 마지막 쪽 두 줄 500 → 79px — 본문이 오면 스크롤 앵커링이 되돌림). jsdom에는 배치가 없어
  // 튐 자체는 재지 못하므로(브라우저 확인은 docs/qa/2026-12-15-defects.md) 고친 꼴만 봅니다: 옆 검사 칸에서 읽는 동안의 자리가 화면 높이 이상(조건 클래스).
  // 수정 전(재현 커밋에서는 it.fails): 자리 클래스가 없음.
  it.fails("QA-1050 넓은 화면: 결정 상세를 읽는 동안 옆 검사 칸의 '읽는 중' 자리는 화면 높이 이상이다", async () => {
    stubWide();
    // 결정 19·17의 상세는 오지 않습니다 — 읽는 중이 남습니다.
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });

    act(() => (list().querySelector('button[data-item-key="19"]') as HTMLButtonElement).click());
    const inspector = await screen.findByRole("region", { name: "결정 기록 — 2026-12-10 정기" });
    const loading = await within(inspector).findByText("결정 상세를 읽는 중…");
    expect(loading.closest("[data-side-inspector]")).toBe(inspector);
    expect((loading.parentElement as HTMLElement).className).toContain("in-data-side-inspector:min-h-dvh");
    // 다른 줄로 옮겨 읽는 동안도 같은 자리입니다.
    act(() => (list().querySelector('button[data-item-key="17"]') as HTMLButtonElement).click());
    const second = await screen.findByRole("region", { name: "결정 기록 — 2026-12-09 정기" });
    const again = await within(second).findByText("결정 상세를 읽는 중…");
    expect((again.parentElement as HTMLElement).className).toContain("in-data-side-inspector:min-h-dvh");
  });

  it.fails("QA-1050 좁은 화면: 대화상자의 '읽는 중'은 옆 검사 칸 표시 밖이라 자리가 커지지 않는다", async () => {
    // 결정 19의 상세는 오지 않습니다.
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });
    fireEvent.click(list().querySelector('button[data-item-key="19"]') as HTMLButtonElement);
    const dialog = await screen.findByRole("dialog", { name: "2026-12-10 정기" });
    const loading = await within(dialog).findByText("결정 상세를 읽는 중…");
    // 같은 조건 클래스이지만 조건(옆 검사 칸 안)이 맞지 않습니다 — 대화상자는 그 표시의 밖에 그려집니다.
    expect((loading.parentElement as HTMLElement).className).toContain("in-data-side-inspector:min-h-dvh");
    expect(loading.closest("[data-side-inspector]")).toBeNull();
    expect(document.querySelector("[data-side-inspector]")).toBeNull();
  });

  it("계좌를 바꾸면 첫 쪽부터 — 앞 계좌에서 보던 쪽을 이어받지 않는다", async () => {
    stubWide();
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });
    turn("다음");
    expect(pageText()).toBe("2/2쪽");

    fireEvent.change(screen.getByLabelText("계좌 고르기"), { target: { value: "claude" } });
    await waitFor(() => expect(keys()).toEqual(["37", "36", "35", "34", "33"]));
    expect(pageText()).toBe("1/2쪽");
  });

  it("다섯 건 이하면 쪽 단추가 없다", async () => {
    reads["/api/paper/decisions?book=rules&limit=50"] = { available: true, decisions: RULES_SEVEN.slice(0, 5) };
    render(<PaperPage initialTab="decisions" market="US" />);
    await screen.findByRole("list", { name: "결정 기록" });
    expect(keys()).toHaveLength(5);
    expect(screen.queryByRole("navigation", { name: "결정 기록 쪽" })).toBeNull();
  });
});
