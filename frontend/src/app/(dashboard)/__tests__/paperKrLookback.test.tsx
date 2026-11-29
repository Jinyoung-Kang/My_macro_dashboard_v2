/**
 * 모의매매(한국) 종목 선정 탭의 '재선정 되돌아보기'(ADR 0055) — 합성 응답만.
 *
 *  - 응답 전: 이름 있는 구역(제목 그대로) 안에 읽는 중 표시
 *  - 빈 기록·테이블 없음·오류(다시 시도)
 *  - 자료: 주기마다 제목·칸, 진행 중 주기는 '주기가 끝나면 셉니다', 모르는 값은 '—', 음수는 −(U+2212), 종목 목록은 접힌 표
 *  - 종목 선정 탭을 열 때만 한 번 읽음(개요 탭에서는 읽지 않음)
 */
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
vi.mock("@/components/charts", () => ({
  SERIES_COLORS: { blue: "#3987e5", orange: "#d95926", green: "#199e70" },
  MultiLineSeries: () => null,
  DonutChart: () => null,
}));

import PaperPage from "@/components/screens/paper/PaperScreen";

const OVERVIEW = {
  available: true, market: "KR", currency: "KRW", dormantReason: null, initialized: true, pendingBackfill: [],
  startDate: "2026-10-29", books: [], navSeries: { dates: [], books: {} }, quotes: null, selection: null, gate: null,
  claudeExposureSeries: [], frameworkBoundaries: [], limits: [], jobs: [],
};

const stat = (n: number, of: number, meanPct: number | null, medianPct: number | null) => ({ n, of, meanPct, medianPct });

/** 지어낸 주기 둘 — 진행 중(재선정) · 끝난 주기(출발). */
const LOOKBACK = {
  available: true, market: "KR", book: "kr_rules", indexCode: "069500", afterDays: [5, 10], maxCycles: 12,
  cycles: [
    {
      start: "2026-11-18", kind: "REBALANCE", end: null, ongoing: true,
      selection: { maxNames: 25, candidates: 10, targets: 10, stockWeightPct: 40, exclusionCounts: { "수급 미달": 70, "재진입 금지": 7 } },
      lockout: { locked: 7, lockOnly: 4, firstRelease: "2026-12-04", lastRelease: "2026-12-21", openSlots: 15 },
      exits: { total: 5, stop: 5, outOfCandidates: 0, flowsReversal: 0, other: 0, stopDays: [{ date: "2026-11-20", count: 1 }, { date: "2026-11-23", count: 4 }] },
      realized: [{ exit: "STOP", n: 5, of: 5, meanPct: -9.4, medianPct: -9.12 }],
      reversal: { days: 0, sold: 0 },
      after: {
        stoppedShort: stat(1, 5, 1.2, 1.2), stoppedLong: stat(0, 5, null, null), from: "2026-11-19", to: null,
        targets: stat(0, 10, null, null), lockOnly: stat(0, 4, null, null), indexPct: null,
      },
      stoppedRows: [
        { code: "900001", name: "가상종목일", stopDay: "2026-11-20", realizedPct: -8.5, afterShortPct: 1.2, afterLongPct: null },
      ],
      lockOnlyRows: [{ code: "900002", name: "가상종목이", until: "2026-12-04", changePct: null }],
    },
    {
      start: "2026-10-30", kind: "INITIAL", end: "2026-10-30", ongoing: false,
      selection: { maxNames: 15, candidates: 16, targets: 15, stockWeightPct: 100, exclusionCounts: null },
      lockout: { locked: 0, lockOnly: 0, firstRelease: null, lastRelease: null, openSlots: 0 },
      exits: { total: 1, stop: 0, outOfCandidates: 1, flowsReversal: 0, other: 0, stopDays: [] },
      realized: [{ exit: "OUT_OF_CANDIDATES", n: 1, of: 1, meanPct: 3.1, medianPct: 3.1 }],
      reversal: { days: 0, sold: 0 },
      after: {
        stoppedShort: stat(0, 0, null, null), stoppedLong: stat(0, 0, null, null), from: "2026-11-02", to: "2026-10-30",
        targets: stat(0, 15, null, null), lockOnly: stat(0, 0, null, null), indexPct: null,
      },
      stoppedRows: [], lockOnlyRows: [],
    },
  ],
};

let reads: Record<string, () => Promise<unknown>> = {};

beforeEach(() => {
  reads = {
    "/api/paper/overview?market=KR": () => Promise.resolve(OVERVIEW),
    "/api/paper/decisions?book=kr_rules&limit=50": () => Promise.resolve({ available: true, decisions: [] }),
  };
  api.apiPost.mockReset();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => {
    const key = Object.keys(reads).sort((a, b) => b.length - a.length).find((prefix) => path === prefix || path.startsWith(`${prefix}`));
    return key ? reads[key]() : Promise.reject(new Error(`예상하지 않은 경로 ${path}`));
  });
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

const PATH = "/api/paper/rules-lookback?market=KR";
const renderSelection = () => render(<PaperPage market="KR" initialTab="selection" />);
const lookbackCalls = () => api.apiGetShared.mock.calls.filter(([path]) => path === PATH).length;

describe("재선정 되돌아보기", () => {
  it("응답 전: 이름 있는 구역 안에 읽는 중 표시", async () => {
    reads[PATH] = () => new Promise(() => {});
    renderSelection();
    const region = await screen.findByRole("region", { name: "재선정 되돌아보기" });
    expect(within(region).getByText("재선정 되돌아보기를 읽는 중…")).toBeTruthy();
    expect(within(region).getByText(/모의 매매의 입력이 아닙니다/)).toBeTruthy();
  });

  it("빈 기록", async () => {
    reads[PATH] = () => Promise.resolve({ available: true, cycles: [] });
    renderSelection();
    expect(await screen.findByText("아직 선정 기록이 없습니다 — 첫 주기는 출발 결정부터입니다.")).toBeTruthy();
  });

  it("테이블 없음", async () => {
    reads[PATH] = () => Promise.resolve({ available: false, message: "모의 매매 테이블이 아직 없습니다." });
    renderSelection();
    const region = await screen.findByRole("region", { name: "재선정 되돌아보기" });
    expect(await within(region).findByText("모의 매매 테이블이 아직 없습니다.")).toBeTruthy();
  });

  it("오류: 다시 시도하면 다시 읽음", async () => {
    let fail = true;
    reads[PATH] = () => (fail ? Promise.reject(new Error("되돌아보기 응답 500")) : Promise.resolve({ available: true, cycles: [] }));
    renderSelection();
    const region = await screen.findByRole("region", { name: "재선정 되돌아보기" });
    expect(await within(region).findByText("되돌아보기 응답 500")).toBeTruthy();
    fail = false;
    fireEvent.click(within(region).getByRole("button", { name: "다시 시도" }));
    expect(await within(region).findByText(/아직 선정 기록이 없습니다/)).toBeTruthy();
  });

  it("자료: 주기 제목·칸, 진행 중은 '주기가 끝나면 셉니다', 모르는 값은 '—', 음수는 −, 종목 목록은 접힌 표", async () => {
    reads[PATH] = () => Promise.resolve(LOOKBACK);
    renderSelection();
    const region = await screen.findByRole("region", { name: "재선정 되돌아보기" });
    const cycles = await within(region).findByRole("list", { name: "재선정 주기" });
    const items = within(cycles).getAllByRole("listitem");
    expect(items).toHaveLength(2);
    expect(within(region).getByText("2주기")).toBeTruthy();

    const current = items[0];
    expect(within(current).getByRole("heading", { name: /재선정 2026-11-18 ~ 진행 중/ })).toBeTruthy();
    expect(within(current).getByText("한도 25 · 후보 10 · 목표 종목 10")).toBeTruthy();
    expect(within(current).getByText("수급 미달 70 · 재진입 금지 7")).toBeTruthy();
    expect(within(current).getByText("7종목(금지뿐 4) · 빈 자리 15 · 풀리는 날 2026-12-04 ~ 2026-12-21")).toBeTruthy();
    expect(within(current).getByText("5건 — 스탑 5 · 후보 밖 0 · 수급 반전 0")).toBeTruthy();
    expect(within(current).getByText("2026-11-20 1건 · 2026-11-23 4건")).toBeTruthy();
    expect(within(current).getByText("스탑 중앙값 −9.12% (5/5건)")).toBeTruthy();
    expect(within(current).getByText("5거래일 중앙값 +1.20% (1/5종목) · 10거래일 — (0/5종목)")).toBeTruthy();
    expect(within(current).getAllByText("주기가 끝나면 셉니다")).toHaveLength(3);
    expect(within(current).getByText("2026-11-19 → 진행 중")).toBeTruthy();

    const fold = within(current).getByText("종목 목록 — 스탑된 종목 1 · 금지뿐 종목 1").closest("details");
    expect(fold).not.toBeNull();
    expect(fold?.hasAttribute("open")).toBe(false);
    fireEvent.click(within(current).getByText("종목 목록 — 스탑된 종목 1 · 금지뿐 종목 1"));
    await waitFor(() => expect(fold?.hasAttribute("open")).toBe(true));
    const stopped = within(fold as HTMLElement).getByRole("table", { name: "스탑된 종목" });
    expect(within(stopped).getByText("900001")).toBeTruthy();
    expect(within(stopped).getByText("−8.50%")).toBeTruthy();
    expect(within(stopped).getAllByText("—").length).toBeGreaterThan(0);
    expect(within(fold as HTMLElement).getByRole("table", { name: "금지뿐 종목" })).toBeTruthy();

    const first = items[1];
    expect(within(first).getByRole("heading", { name: "출발 2026-10-30 ~ 2026-10-30" })).toBeTruthy();
    // 하루뿐인 출발 주기 — 구간·목표·지수 칸은 '구간 없음'(금지뿐은 종목이 없어 그 글)
    expect(within(first).getAllByText("구간 없음 — 주기가 하루뿐")).toHaveLength(3);
    expect(within(first).getByText("재선정 후보 밖 중앙값 +3.10% (1/1건)")).toBeTruthy();
    expect(within(first).getByText("스탑 없음")).toBeTruthy();
    expect(within(first).getByText("금지뿐 종목 없음")).toBeTruthy();
    expect(within(first).queryByText(/종목 목록 —/)).toBeNull();
    // 빠진 사유 칸이 없던 결정은 '—'
    expect(within(first).getByText("—")).toBeTruthy();
  });

  it("종목 선정 탭을 열 때만 한 번 읽음", async () => {
    reads[PATH] = () => Promise.resolve(LOOKBACK);
    render(<PaperPage market="KR" initialTab="overview" />);
    await waitFor(() => expect(api.apiGetShared).toHaveBeenCalled());
    expect(lookbackCalls()).toBe(0);
    cleanup();
    renderSelection();
    await screen.findByRole("list", { name: "재선정 주기" });
    expect(lookbackCalls()).toBe(1);
  });
});
