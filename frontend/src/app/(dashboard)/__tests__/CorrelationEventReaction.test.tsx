/**
 * 상관 화면의 '크게 움직인 뒤'(사건 뒤 반응, ADR 0054) — 고르기·표·표본 부족·실패·응답 전 자리.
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

import { endpoints } from "@/lib/endpoints";
import { EventReactionSection } from "../correlation/EventReactionSection";
import CorrelationPage from "../correlation/page";

const OPTIONS = {
  events: [
    { id: "fred:DGS10", label: "미국채 10년물", group: "금리", unit: "bp", moveKind: "change",
      thresholds: { "1": [5, 10], "5": [15, 25] }, from: "2016-07-27", to: "2026-11-25" },
    { id: "etf:UUP", label: "달러 인덱스 (UUP)", group: "통화", unit: "%", moveKind: "return",
      thresholds: { "1": [0.7, 1], "5": [2, 2.5] }, from: "2016-12-11", to: "2026-11-27" },
  ],
  responses: [
    { id: "etf:QQQ", label: "나스닥 100 (QQQ)", from: "2016-12-11", to: "2026-11-27" },
    { id: "etf:SPY", label: "S&P 500 (SPY)", from: "2016-12-11", to: "2026-11-27" },
  ],
  horizonsWeeks: [1, 4, 13],
  minSamples: 20,
  minIndependent: 3,
};

function cell(horizonWeeks: number, sufficient: boolean, mean: number | null, excess?: number | null) {
  return {
    horizonWeeks, count: sufficient ? 89 : 12, independent: sufficient ? 20 : 2, sufficient,
    mean, median: mean, winRate: mean === null ? null : 61, best: mean === null ? null : 7.25, worst: mean === null ? null : -6.5,
    ...(excess === undefined ? {} : { excessMean: excess, excessMedian: excess }),
  };
}

const AVAILABLE = {
  available: true,
  x: { id: "fred:DGS10", label: "미국채 10년물", unit: "bp" },
  y: { id: "etf:QQQ", label: "나스닥 100 (QQQ)" },
  move: 1, direction: "up", threshold: 10, horizonsWeeks: [1, 4, 13], minSamples: 20, minIndependent: 3,
  evaluatedFrom: "2016-12-12", evaluatedTo: "2026-11-25", eventCount: 89, pendingCount: 2,
  cells: [cell(1, true, 0.42, 0.11), cell(4, true, -1.3, -2.4), cell(13, false, null, null)],
  baseline: [cell(1, true, 0.31), cell(4, true, 1.1), cell(13, true, 3.4)],
  recent: [
    { date: "2026-11-20", knownOn: "2026-11-21", move: 12, returns: { "1": 0.5, "4": null, "13": null } },
    { date: "2026-10-02", knownOn: "2026-10-03", move: 11, returns: { "1": -1.25, "4": 2, "13": null } },
  ],
  rule: "미국채 10년물의 하루(전 관측 대비) 움직임이 10bp 이상 오른 날을 사건으로 보고, …",
  limits: ["미국채 10년물 이력이 2016-07-27부터라 재현 기간은 약 10.0년입니다.", "과거 성과는 미래 수익을 보장하지 않습니다."],
};

const DEFAULT_PATH = endpoints.insight.eventReaction({ x: "fred:DGS10", y: "etf:QQQ", move: "1", direction: "up", threshold: "10" });

/** 경로마다 답. 없는 경로는 끝나지 않는 요청. */
function answer(bodies: Record<string, unknown>) {
  api.apiGetShared.mockImplementation((path: string) =>
    path in bodies ? Promise.resolve(bodies[path]) : new Promise(() => {}));
}

beforeEach(() => {
  api.apiGetShared.mockReset();
  signal.token = 0;
});
afterEach(() => cleanup());

describe("크게 움직인 뒤 — 표", () => {
  it("기간마다 표본·평균·최고·최저·아무 때나·초과를 그리고, 표본이 부족한 줄은 숫자 대신 '표본 부족'", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS, [DEFAULT_PATH]: AVAILABLE });
    render(<EventReactionSection />);

    const table = await screen.findByRole("table", { name: /미국채 10년물이\(가\) 크게 움직인 뒤 나스닥 100 \(QQQ\) 수익률/ });
    const rows = within(table).getAllByRole("row").slice(1);
    expect(rows).toHaveLength(3);
    expect(within(rows[0]).getByRole("rowheader").textContent).toBe("1주 뒤");
    expect(rows[0].textContent).toContain("89건 · 독립 20");
    expect(rows[0].textContent).toContain("+0.42%");
    expect(rows[0].textContent).toContain("+7.25%");
    expect(rows[0].textContent).toContain("−6.50%");
    expect(rows[0].textContent).toContain("+0.31% · 61% 상승");
    expect(rows[0].textContent).toContain("+0.11%p");
    expect(rows[1].textContent).toContain("−1.30%");
    expect(rows[2].textContent).toContain("12건 · 독립 2");
    expect(rows[2].textContent).toContain("표본 부족");
    expect(rows[2].textContent).not.toContain("7.25");

    expect(screen.getByText(/사건 89건/).textContent).toContain("아직 13주가 지나지 않은 2건은 그 기간에서 빠짐");
    expect(screen.getByText(/10bp 이상 오른 날을 사건으로/)).toBeTruthy();
    expect(screen.getByText("과거 성과는 미래 수익을 보장하지 않습니다.")).toBeTruthy();
    expect(screen.getByText(/10년 누적 이력으로 계산합니다\(위 상관 구역과 기간이 다릅니다\)/)).toBeTruthy();
  });

  it("최근 사건은 접힌 목록 — 움직임은 bp 정수, 끝나지 않은 기간은 '—'", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS, [DEFAULT_PATH]: AVAILABLE });
    render(<EventReactionSection />);

    const summary = await screen.findByText("최근 사건 2건");
    expect(summary.closest("details")?.open).toBe(false);
    const recent = screen.getByRole("table", { name: /최근 사건 2건/ });
    const first = within(recent).getAllByRole("row")[1];
    expect(first.textContent).toContain("2026-11-20");
    expect(first.textContent).toContain("+12bp");
    expect(first.textContent).toContain("+0.50%");
    expect(first.textContent).toContain("—");
  });

  it("고를 수 있는 크기는 계열·기간의 목록 — 계열을 바꿔 예전 크기가 없으면 목록의 첫 값으로 부른다(400을 부르지 않음)", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS, [DEFAULT_PATH]: AVAILABLE });
    render(<EventReactionSection />);
    await screen.findByRole("option", { name: "달러 인덱스 (UUP)" });
    expect(within(screen.getByLabelText("크기")).getAllByRole("option").map((o) => o.textContent)).toEqual(["5bp 이상", "10bp 이상"]);

    fireEvent.change(screen.getByLabelText("사건 계열 (X)"), { target: { value: "etf:UUP" } });

    const expected = endpoints.insight.eventReaction({ x: "etf:UUP", y: "etf:QQQ", move: "1", direction: "up", threshold: "0.7" });
    await waitFor(() => expect(api.apiGetShared.mock.calls.map(([path]) => path)).toContain(expected));
    expect(api.apiGetShared.mock.calls.map(([path]) => path).some((path: string) => path.includes("x=etf%3AUUP") && path.includes("threshold=10"))).toBe(false);
    expect((screen.getByLabelText("크기") as HTMLSelectElement).value).toBe("0.7");
    expect(within(screen.getByLabelText("크기")).getAllByRole("option").map((o) => o.textContent)).toEqual(["0.7% 이상", "1% 이상"]);
  });

  it("한 주로 바꾸면 그 기간의 목록에서 고른다", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS, [DEFAULT_PATH]: AVAILABLE });
    render(<EventReactionSection />);
    await screen.findByRole("option", { name: "달러 인덱스 (UUP)" });

    fireEvent.change(screen.getByLabelText("움직임 기간"), { target: { value: "5" } });

    const expected = endpoints.insight.eventReaction({ x: "fred:DGS10", y: "etf:QQQ", move: "5", direction: "up", threshold: "15" });
    await waitFor(() => expect(api.apiGetShared.mock.calls.map(([path]) => path)).toContain(expected));
  });
});

describe("크게 움직인 뒤 — 응답 전·실패·계산하지 않음", () => {
  it("처음 읽는 동안은 표 높이만큼 자리를 잡는다", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS });
    render(<EventReactionSection />);
    const pending = await screen.findByRole("status", { name: "사건 뒤 수익률을 계산하는 중" });
    expect((pending.querySelector("[aria-hidden='true']") as HTMLElement).style.height).toBe("132px");
  });

  it("이력이 멈춘 계열은 계산하지 않았다는 안내", async () => {
    answer({
      [endpoints.insight.eventReactionOptions]: OPTIONS,
      [DEFAULT_PATH]: { ...AVAILABLE, available: false, stale: true, message: "미국채 10년물 이력이 2026-11-01에서 멈췄습니다(10일 넘게 새 값 없음)." },
    });
    render(<EventReactionSection />);
    expect(await screen.findByText(/이력이 2026-11-01에서 멈췄습니다/)).toBeTruthy();
    expect(screen.queryByRole("table")).toBeNull();
  });

  it("읽지 못하면 다시 시도 단추, 계열 목록을 읽지 못해도 기본 조합으로 부른다", async () => {
    api.apiGetShared.mockImplementation((path: string) =>
      path === endpoints.insight.eventReactionOptions
        ? Promise.reject(new Error("목록 연결 실패"))
        : path === DEFAULT_PATH ? Promise.reject(new Error("계산 연결 실패")) : new Promise(() => {}));
    render(<EventReactionSection />);
    expect(await screen.findByText(/계열 목록을 읽지 못했습니다 — 목록 연결 실패/)).toBeTruthy();
    expect(await screen.findByText(/계산 연결 실패/)).toBeTruthy();
    expect(screen.getAllByRole("button", { name: /다시 시도/ }).length).toBeGreaterThanOrEqual(2);
    expect((screen.getByLabelText("크기") as HTMLSelectElement).value).toBe("10");
  });
});

describe("상관 화면에 붙음", () => {
  it("상관 구역 아래에 이름 있는 영역 '크게 움직인 뒤'가 있다", async () => {
    answer({ [endpoints.insight.eventReactionOptions]: OPTIONS, [DEFAULT_PATH]: AVAILABLE });
    render(<CorrelationPage />);
    const region = await screen.findByRole("region", { name: "크게 움직인 뒤" });
    expect(within(region).getByLabelText("사건 계열 (X)")).toBeTruthy();
    expect(screen.getByLabelText("지표 X")).toBeTruthy();
  });
});
