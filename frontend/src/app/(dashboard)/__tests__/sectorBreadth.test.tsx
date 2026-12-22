/**
 * 섹터 화면 맨 아래 '시장 폭 (S&P 500)'(ADR 0061) — 경로(GET /api/sector/breadth)가 운영자 전용이라 회원·데모·세션을 모를 때는 그리지도 부르지도 않는다.
 * 섹터 자료를 읽지 못해도 이 구역은 나오고, 모르는 값은 '—'와 까닭으로 둔다. 값은 지어낸 것입니다.
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SessionUserProvider } from "@/hooks/useSessionUser";
import type { SessionUser } from "@/lib/types";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), apiBase: () => "http://backend", UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
vi.mock("@/hooks/useLivePrices", () => ({ useLivePrices: () => ({ prices: {}, error: null }) }));
// 그림은 받은 값만 봅니다(jsdom은 크기가 없어 그리지 않음).
vi.mock("@/components/charts", () => ({
  HorizontalBars: () => <div data-chart="bars" />,
  MultiLineSeries: ({ data, domain, series }: { data: unknown[]; domain?: number[]; series: { key: string }[] }) => (
    <div data-testid="breadth-lines" data-rows={JSON.stringify(data)} data-domain={domain?.join("~")} data-keys={series.map((entry) => entry.key).join()} />
  ),
  SERIES_COLORS: { blue: "#000001", orange: "#000002", green: "#000003" },
}));

import SectorPage from "../sector/page";

const OWNER: SessionUser = { email: "owner@test.local", role: "OWNER", tier: "PRO" };
const MEMBER: SessionUser = { email: "member@test.local", role: "MEMBER", tier: "PRO" };
const DEMO: SessionUser = { email: null, role: "MEMBER", tier: "PRO", demo: true };
const PATH = "/api/sector/breadth";
const TITLE = "시장 폭 (S&P 500)";

const PERIODS = ["1W", "1M", "3M", "6M", "YTD", "1Y"];
const rotation = {
  available: true, periods: PERIODS, period: "1M", benchmark: "SPY", benchmarkReturns: Object.fromEntries(PERIODS.map((period) => [period, 1])),
  collectedAtKst: "2026-12-22 08:15 KST", ageSeconds: 60, stale: false, sectors: [], assetClasses: [],
};
const breadth = {
  available: true, reason: null, collectedAtKst: "2026-12-22 08:16 KST", source: "TradingView", session: "2026-12-21", total: 503, minValid: 450,
  windows: {
    "20": { valid: 503, above: 200, pct: 39.76, missing: [] },
    "50": { valid: 503, above: 210, pct: 41.75, missing: [] },
    "200": { valid: 431, above: null, pct: null, missing: ["FAKE1"] },
  },
  history: [{ date: "2026-12-21", pct20: 39.76, pct50: 41.75, pct200: null }],
};

let answers: Record<string, () => Promise<unknown>>;
const never = () => new Promise(() => {});
const show = (user: SessionUser | undefined) => render(<SessionUserProvider user={user}><SectorPage /></SessionUserProvider>);
const requests = () => api.apiGetShared.mock.calls.map(([path]) => String(path).split("?")[0]);
const section = () => within(screen.getByRole("region", { name: TITLE }));

beforeEach(() => {
  answers = { "/api/sector/rotation": () => Promise.resolve(rotation), [PATH]: () => Promise.resolve(breadth) };
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (answers[path.split("?")[0]] ?? never)());
});

afterEach(cleanup);

describe("누구에게 보이나", () => {
  it.each([["회원", MEMBER], ["데모", DEMO], ["세션을 모를 때", undefined]])("%s에게는 구역이 없고 요청도 0건", async (_, user) => {
    show(user);
    await screen.findByRole("heading", { name: /섹터 상세/ });
    expect(screen.queryByRole("region", { name: TITLE })).toBeNull();
    expect(requests()).toEqual(["/api/sector/rotation"]);
  });

  it("운영자에게는 한 번 읽어 맨 아래에 보이고, 기간을 바꿔도 다시 읽지 않는다", async () => {
    const { container } = show(OWNER);
    expect(await screen.findByText("39.76%")).toBeTruthy();
    expect(container.firstElementChild?.lastElementChild).toBe(screen.getByRole("region", { name: TITLE }));

    fireEvent.change(screen.getByLabelText("조회 기간"), { target: { value: "3M" } });
    await waitFor(() => expect(requests().filter((path) => path === "/api/sector/rotation")).toHaveLength(2));
    await screen.findByRole("heading", { name: /섹터 상세/ });
    expect(requests().filter((path) => path === PATH)).toHaveLength(1);
  });

  it("섹터 자료를 읽지 못해도 구역은 나온다 — 첫 읽기가 끝나기 전에는 두지 않는다(위에 표가 끼어들며 밀리지 않게)", async () => {
    let fail: (error: Error) => void = () => {};
    answers["/api/sector/rotation"] = () => new Promise((_, reject) => { fail = reject; });
    show(OWNER);
    expect(screen.queryByRole("region", { name: TITLE })).toBeNull();

    await act(async () => fail(new Error("백엔드 응답 오류")));
    expect(await screen.findByText("39.76%")).toBeTruthy();
  });
});

describe("무엇을 보이나", () => {
  it("타일 넷 — 비율·센 종목 수, 모자란 창은 '—'와 까닭, 세션과 수집 시각", async () => {
    show(OWNER);
    await screen.findByText("39.76%");

    const tile = (name: string) => within(section().getByRole("group", { name }));
    expect(tile("20일선 위 종목").getByText("200/503개")).toBeTruthy();
    expect(tile("50일선 위 종목").getByText("41.75%")).toBeTruthy();
    expect(tile("200일선 위 종목").getByText("—")).toBeTruthy();
    expect(tile("200일선 위 종목").getByText("유효 종목 431개 — 450개보다 적어 비웠습니다")).toBeTruthy();
    expect(tile("받은 종목").getByText("유효 20일 503 · 50일 503 · 200일 431")).toBeTruthy();
    expect(section().getByText("2026-12-21 세션")).toBeTruthy();
    expect(section().getByText(/2026-12-22 08:16/)).toBeTruthy();
  });

  it("기록이 하루뿐이면 선 대신 '기록 1일째', 이틀부터 0~100% 축의 세 선 — 비운 날은 null 그대로", async () => {
    const { unmount } = show(OWNER);
    expect(await screen.findByText(/기록 1일째/)).toBeTruthy();
    expect(screen.queryByTestId("breadth-lines")).toBeNull();
    unmount();

    const history = [{ date: "2026-12-18", pct20: 45.5, pct50: null, pct200: 51 }, ...breadth.history];
    answers[PATH] = () => Promise.resolve({ ...breadth, history });
    show(OWNER);
    const lines = await screen.findByTestId("breadth-lines");
    expect(JSON.parse(lines.dataset.rows ?? "")).toEqual(history);
    expect([lines.dataset.domain, lines.dataset.keys]).toEqual(["0~100", "pct20,pct50,pct200"]);
    expect(screen.queryByText(/일째/)).toBeNull();
  });

  it("자료가 없으면 백엔드의 까닭, 읽지 못하면 오류와 다시 시도 — 둘은 다른 글이다", async () => {
    answers[PATH] = () => Promise.resolve({ available: false, reason: "아직 자료가 없습니다." });
    const { unmount } = show(OWNER);
    expect(await screen.findByText("아직 자료가 없습니다.")).toBeTruthy();
    expect(section().queryByRole("group")).toBeNull();
    unmount();

    answers[PATH] = () => Promise.reject(new Error("시장 폭 응답 오류"));
    show(OWNER);
    expect(await screen.findByText("시장 폭 응답 오류")).toBeTruthy();
    answers[PATH] = () => Promise.resolve(breadth);
    fireEvent.click(section().getByRole("button", { name: /다시/ }));
    expect(await section().findByText("39.76%")).toBeTruthy();
  });
});
