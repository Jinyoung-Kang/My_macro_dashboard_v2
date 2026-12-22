/**
 * 매크로 화면의 '금리 경로'(운영자 전용, ADR 0061)가 고정하는 것.
 *  - 화면을 열 때 `GET /api/macro/rate-path`를 한 번 읽고 백엔드가 준 까닭을 그대로 보인다(까닭이 없으면 '아직 자료가 없습니다.')
 *  - 읽는 중·읽지 못함은 '자료 없음'과 다른 글이다(읽지 못하면 다시 시도 단추)
 *  - 자료가 있으면 지금 정책금리(목표 범위·EFFR)와 기준일, 달마다의 표, '그 달 평균에 대한 선물 가격'이라는 한 줄을 보인다. 모르는 값은 '—'
 *  - 표와 그림의 이름은 확률·예측으로 읽히지 않는다(부제가 '확률이나 연준의 예측이 아닙니다'라고 적는 한 곳만 예외)
 * 가격과 금리는 모두 지어낸 값입니다.
 */
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), apiBase: () => "http://backend", UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { RatePathSection } from "../macro/RatePathSection";

const section = () => within(screen.getByRole("region", { name: "금리 경로" }));

beforeEach(() => {
  api.apiGetShared.mockReset();
});

afterEach(cleanup);

const DATA = {
  available: true,
  reason: null,
  collectedAtKst: "2026-12-22 08:15 KST",
  source: "Yahoo Finance",
  session: "2026-12-21",
  policy: { targetLow: 1, targetHigh: 1.25, targetAsOf: "2026-12-21", effr: null, effrAsOf: null },
  months: [
    { month: "2026-12", symbol: "ZQZ26.CBT", price: 98.8625, impliedRate: 1.138, impliedRateWeekAgo: 1.188, meetings: ["2026-12-09"] },
    { month: "2027-02", symbol: "ZQG27.CBT", price: 98.9, impliedRate: 1.1, impliedRateWeekAgo: null, meetings: [] },
    { month: "2028-01", symbol: "ZQF28.CBT", price: null, impliedRate: null, impliedRateWeekAgo: null, meetings: null },
  ],
};

describe("금리 경로 자료", () => {
  it("표 — 달·성명일·종목·종가·평균 실효금리·일주일 전, 모르는 값은 '—'이고 회의 없는 달과 다르다", async () => {
    api.apiGetShared.mockResolvedValue(DATA);
    render(<RatePathSection />);

    const table = within(await section().findByRole("table", { name: "달마다의 평균 실효금리" }));
    const texts = table.getAllByRole("row").map((row) => Array.from(row.querySelectorAll("th, td"), (cell) => cell.textContent?.replace("—값 없음", "—")));
    expect(texts).toEqual([
      ["달", "FOMC 성명일", "종목", "선물 종가", "평균 실효금리(%)", "일주일 전(%)"],
      ["2026-12", "12-09", "ZQZ26.CBT", "98.8625", "1.138", "1.188"],
      ["2027-02", "없음", "ZQG27.CBT", "98.9000", "1.100", "—"],
      ["2028-01", "—", "ZQF28.CBT", "—", "—", "—"],
    ]);
    expect(section().getByText(/일정을 아직 모르는 달입니다/)).toBeTruthy();
  });

  it("지금의 정책금리와 기준일, 수집 시각, 한 달 평균이라는 설명을 함께 보인다 — 받지 못한 EFFR은 '—'", async () => {
    api.apiGetShared.mockResolvedValue(DATA);
    render(<RatePathSection />);

    const target = await section().findByRole("group", { name: "연준 목표 범위" });
    expect(target.textContent).toContain("1.00 ~ 1.25%");
    expect(target.textContent).toContain("2026-12-21");
    expect(within(section().getByRole("group", { name: "실효 연방기금금리(EFFR)" })).getByText("—")).toBeTruthy();
    expect(section().getByText(/하루하루 실효금리의 평균에 대한 선물 가격/).textContent).toMatch(/기준 2026-12-21 종가.*회의가 달 중간에 있으면 회의 앞뒤의 금리가 한 값에/);
    expect(section().getByText("2026-12-22 08:15")).toBeTruthy();
    expect(section().queryByText("아직 자료가 없습니다.")).toBeNull();
  });

  it("확률·전망·예측으로 읽히는 글은 '아닙니다'라고 적는 부제뿐이다", async () => {
    api.apiGetShared.mockResolvedValue(DATA);
    render(<RatePathSection />);

    await section().findByRole("table");
    const region = screen.getByRole("region", { name: "금리 경로" });
    const labels = Array.from(region.querySelectorAll("[aria-label]"), (node) => node.getAttribute("aria-label"));
    const text = [region.textContent, ...labels].join(" ").replace("확률이나 연준의 예측이 아닙니다", "");
    expect(text).not.toMatch(/확률|예측|전망|시장이 보는/);
  });

  it("일정을 모르는 달이 없으면 '—' 설명도 없다", async () => {
    api.apiGetShared.mockResolvedValue({ ...DATA, months: DATA.months.slice(0, 2) });
    render(<RatePathSection />);

    await section().findByRole("table");
    expect(section().queryByText(/일정을 아직 모르는/)).toBeNull();
  });
});

describe("금리 경로 — 자료가 없거나 읽지 못할 때", () => {
  it("한 번 읽고 백엔드가 준 까닭을 보인다", async () => {
    api.apiGetShared.mockResolvedValue({ available: false, reason: "아직 자료가 없습니다." });
    render(<RatePathSection />);

    expect(section().getByText("금리 경로를 불러오는 중…")).toBeTruthy();
    expect(section().queryByText("아직 자료가 없습니다.")).toBeNull();
    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
    expect(api.apiGetShared.mock.calls.map(([path]) => path)).toEqual(["/api/macro/rate-path"]);
  });

  it("까닭이 없으면 '아직 자료가 없습니다.'", async () => {
    api.apiGetShared.mockResolvedValue({ available: false, reason: null });
    render(<RatePathSection />);

    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
  });

  it("읽지 못하면 '자료 없음'이 아니라 오류와 다시 시도 단추 — 누르면 다시 읽는다", async () => {
    api.apiGetShared.mockRejectedValueOnce(new Error("백엔드 응답 오류"));
    api.apiGetShared.mockResolvedValue({ available: false, reason: "아직 자료가 없습니다." });
    render(<RatePathSection />);

    expect(await section().findByText("백엔드 응답 오류")).toBeTruthy();
    expect(section().queryByText("아직 자료가 없습니다.")).toBeNull();

    await act(async () => {
      fireEvent.click(section().getByRole("button", { name: /다시/ }));
    });
    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
    expect(section().queryByText("백엔드 응답 오류")).toBeNull();
  });
});
