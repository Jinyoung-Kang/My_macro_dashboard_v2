/**
 * 저장소 상태의 '자료 날짜'(ADR 0061) — 수집 시각이 새것이어도 받은 자료의 날짜가 멈췄으면 주의 태그와 기다리는 날짜를 보이고, 모르는 것을 정상으로
 * 보이지 않으며, 점검 대상인데 아직 저장되지 않은 이름은 '저장본 없음'으로 보입니다.
 */
import { cleanup, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { endpoints } from "@/lib/endpoints";
import StatusPage from "../status/page";

const fresh = { status: "ok", error: null, ageSeconds: 60, stale: false, collectedAt: "2026-12-16T06:17:00Z" };
const SNAPSHOTS = [
  { ...fresh, name: "paper.quotes", contentDate: "2026-12-14", contentExpected: "2026-12-15", contentState: "AGED" },
  { ...fresh, name: "macro.fx_history", contentDate: "2026-12-15", contentExpected: "2026-12-15", contentState: "OK" },
  { ...fresh, name: "liquidity.fed_net", contentDate: null, contentExpected: "2026-12-05", contentState: "UNKNOWN" },
  { ...fresh, name: "krx.futures_history", contentDate: "2026-12-16", contentExpected: null, contentState: null },
  { ...fresh, name: "macro.overview" },
  {
    name: "market.breadth.spx", status: "missing", error: null, collectedAt: null,
    contentDate: null, contentExpected: "2026-12-15", contentState: "UNKNOWN",
  },
];

beforeEach(() => {
  const reads: Record<string, unknown> = {
    [endpoints.status.overview]: { readMode: "auto", collectorReachable: true, taskSummary: [], snapshots: SNAPSHOTS },
  };
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (path in reads ? Promise.resolve(reads[path]) : new Promise(() => {})));
});
afterEach(() => cleanup());

async function cells(name: string): Promise<HTMLTableCellElement[]> {
  const table = await screen.findByRole("region", { name: "스냅샷 신선도 (좌우 스크롤)" });
  return [...(within(table).getByText(name).closest("tr") as HTMLTableRowElement).cells];
}

describe("저장소 상태 — 자료 날짜", () => {
  it("멈춘 줄에만 '날짜 멈춤'과 기다리는 날짜, 모르는 줄은 '판정 못 함', 점검하지 않는 줄은 '—'", async () => {
    render(<StatusPage />);
    const aged = (await cells("paper.quotes"))[4];
    expect(aged.textContent).toContain("2026-12-14");
    expect(within(aged).getByText("날짜 멈춤")).toBeTruthy();
    expect(aged.textContent).toContain("기다리는 날짜 2026-12-15");

    expect((await cells("macro.fx_history"))[4].textContent).toBe("2026-12-15");
    expect((await cells("liquidity.fed_net"))[4].textContent).toBe("— (판정 못 함)");
    expect((await cells("krx.futures_history"))[4].textContent).toBe("2026-12-16");
    expect((await cells("macro.overview"))[4].textContent).toBe("—값 없음");       // 이 칸이 없는 응답
  });

  it("점검 대상인데 저장본이 없으면 '저장본 없음'(중립) — 정상이나 오류로 보이지 않는다", async () => {
    render(<StatusPage />);
    const row = await cells("market.breadth.spx");
    expect(row[1].textContent).toContain("저장본 없음");
    expect(row[3].textContent).toBe("—값 없음");
    expect(row[4].textContent).toBe("—값 없음");
  });
});
