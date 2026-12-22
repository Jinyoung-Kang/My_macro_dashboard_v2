/**
 * 결정 상세의 숫자 대조(ADR 0058) — 응답 최상위 칸 `figureCheck`를 '판단' 부분의 끝에 한 줄로 그린다. 검사한 모델 응답이 있을 때만 그리고, 칸이 없는
 * 옛 응답에는 아무것도 적지 않는다. 글은 `lib/figureCheck`가 정하고 여기서는 자리와 넘김만 본다. 값은 모두 합성 값입니다.
 */
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiDelete: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
// 매번 같은 객체를 돌려줘야 합니다 — 새 함수면 그것을 의존성으로 쓰는 effect가 끝없이 다시 돕니다.
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
vi.mock("@/components/charts", () => ({
  SERIES_COLORS: { blue: "#3987e5", orange: "#d95926", green: "#199e70" },
  LineChart: () => null,
  MultiLineSeries: () => null,
  DonutChart: () => null,
}));

import PaperPage from "@/components/screens/paper/PaperScreen";
import type { FigureCheckResult } from "@/lib/types";

const CHECK: FigureCheckResult = {
  version: 1, total: 9, checked: 6, matched: 4, computed: 0, notChecked: 3, missingTotal: 2,
  missing: [{ text: "-1.25%", reason: "SIGN", line: null }, { text: "4,321", reason: "NOT_FOUND", line: null }],
  aiWrittenOnly: 0, truncated: false,
};
const LINE = /입력 자료에서 찾지 못한 숫자 2개: -1\.25%\(부호 다름\), 4,321\./;
/** 숫자 대조 한 줄 — 어떤 글이든. */
const ANY_LINE = /입력 자료|숫자 대조|대조할 숫자/;

const RESPONSE = { schemaVersion: 2, stance: "NEUTRAL", summary: "합성 요약", targetEquityExposurePct: 40, orders: [], noTradeReason: "합성 까닭", watchlist: [] };

let reads: Record<string, unknown> = {};

beforeEach(() => {
  reads = {};
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (path in reads ? Promise.resolve(reads[path]) : new Promise(() => {})));
});
afterEach(() => cleanup());

/** 결정 하나를 열어 그 상세의 '판단' 부분을 돌려준다. `top`은 응답 최상위에 더할 칸. */
async function judgement(top: Record<string, unknown>, over: Record<string, unknown> = {}, response: unknown = RESPONSE): Promise<HTMLElement> {
  const book = {
    code: "claude", kind: "CLAUDE", label: "Claude 계좌", status: "ACTIVE", startedOn: "2026-10-23", initialCash: 100000, cash: 50, nav: 100000,
    equityValue: 99950, exposurePct: 99.95, returnPct: 0, lastObservedAtKst: "2026-10-24 05:15", positions: 1, staleCount: 0, stats: null, benchmark: null,
  };
  const row = {
    id: 7, book: "claude", asOfTradingDate: "2026-10-23", kind: "SCHEDULED", status: "NO_TRADE", decidedAtKst: "2026-10-24 09:12", model: null,
    frameworkVersion: null, settingsVersion: 1, selectionAsOf: null, targetExposurePct: 40, summary: "합성 요약", orderCount: 0, rejectedCount: 0,
    pricesFinal: true, error: null, ...over,
  };
  reads["/api/paper/overview"] = {
    available: true, initialized: true, startDate: "2026-10-23", limits: [], jobs: [], pendingBackfill: [],
    books: [{ ...book, code: "rules", kind: "RULES", label: "규칙 계좌" }, book], navSeries: { dates: [], books: {} }, quotes: null, selection: null, gate: null,
  };
  for (const code of ["rules", "claude"]) {
    reads[`/api/paper/decisions?book=${code}&limit=50`] = { available: true, decisions: code === "claude" ? [row] : [] };
  }
  reads["/api/paper/decisions/7"] = {
    available: true, orders: [],
    decision: { ...row, packet: null, packetHash: null, usage: null, noteIds: null, latencyMs: 35, retryCount: 0, response },
    ...top,
  };
  render(<PaperPage initialTab="decisions" market="US" />);
  fireEvent.change(await screen.findByLabelText("계좌 고르기"), { target: { value: "claude" } });
  await waitFor(() => expect(document.querySelector('button[data-item-key="7"]')).not.toBeNull());
  fireEvent.click(document.querySelector<HTMLButtonElement>('button[data-item-key="7"]')!);
  return within(await screen.findByRole("region", { name: /2026-10-23 .* 상세/ })).getByRole("region", { name: "판단" });
}

describe("결정 상세의 숫자 대조", () => {
  it("칸이 있으면 '판단' 부분의 마지막 줄로 그린다 — 요약·주문 없음 사유 다음", async () => {
    const part = await judgement({ figureCheck: CHECK });
    const note = within(part).getByText(LINE);
    expect(within(part).getByText("합성 까닭").compareDocumentPosition(note) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(part.textContent?.endsWith(note.textContent ?? "")).toBe(true);
  });

  it("주문이 있으면 아래 표의 주문 근거도 함께 견줬다고 알린다 — 못 찾은 숫자가 위 글에 없을 수 있다", async () => {
    const both = "숫자 대조는 위 글과 아래 주문의 근거를 함께 봅니다.";
    const orders = [{ ticker: "TEST", side: "BUY", targetWeightPct: 5, thesis: "합성 근거 4,321", timing: "OPEN" }];
    expect(within(await judgement({ figureCheck: CHECK }, {}, { ...RESPONSE, orders, noTradeReason: null })).getByText(both)).toBeTruthy();
    cleanup();
    expect(within(await judgement({ figureCheck: CHECK })).queryByText(both)).toBeNull();
    cleanup();
    expect(within(await judgement({ figureCheck: null }, {}, { ...RESPONSE, orders, noTradeReason: null })).queryByText(both)).toBeNull();
  });

  it("null이면 대조하지 못했다고 적고, 칸이 없는 옛 응답이면 아무것도 적지 않는다", async () => {
    expect(within(await judgement({ figureCheck: null })).getByText("숫자 대조를 하지 못했습니다")).toBeTruthy();
    cleanup();
    expect(within(await judgement({})).queryByText(ANY_LINE)).toBeNull();
  });

  it("모델 응답이 없는 기록(형식 오류)에는 그리지 않는다", async () => {
    const part = await judgement({ figureCheck: null }, { status: "FORMAT_ERROR" }, { summary: "형식 오류" });
    expect(within(part).queryByText(ANY_LINE)).toBeNull();
  });

  it("장중 판단·장중 확인도 같은 자리에 같은 규칙으로 그린다", async () => {
    const intraday = { schemaVersion: 1, action: "KEEP", summary: "합성 유지", orders: [], noTradeReason: "합성 까닭" };
    expect(within(await judgement({ figureCheck: CHECK }, { kind: "INTRADAY_1" }, intraday)).getByText(LINE)).toBeTruthy();
    cleanup();
    expect(within(await judgement({ figureCheck: CHECK }, { kind: "CHECKPOINT" }, intraday)).getByText(LINE)).toBeTruthy();
  });
});
