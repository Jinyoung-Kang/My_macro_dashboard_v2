/**
 * 상세 화면 공용 AI 요약 카드의 숫자 대조 한 줄(ADR 0058) — 본문과 근거 목록 사이. 칸이 없는 옛 응답이면 그리지 않습니다. 응답은 모두 합성 값입니다.
 */
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { SessionUserProvider } from "@/hooks/useSessionUser";
import type { DetailSummaryResponse, FigureCheckResult, SessionUser } from "@/lib/types";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { AiSummaryCard } from "../DetailParts";

const PRO: SessionUser = { email: "p@test.local", role: "MEMBER", tier: "PRO" };
const SUMMARY: DetailSummaryResponse = {
  status: true, summary: "한 줄 요약: 합성 요약 [1]", model: "test-model", generatedAtKst: "2026-11-15 12:00 KST", cached: false,
  sources: [{ n: 1, label: "합성 출처", url: "https://news.example/1" }], error: null,
};
const MISSING: FigureCheckResult = {
  version: 1, total: 4, checked: 3, matched: 2, computed: 0, notChecked: 1, missingTotal: 1,
  missing: [{ text: "1,234.5", reason: "NOT_FOUND", line: null }], aiWrittenOnly: 0, truncated: false,
};

beforeEach(() => api.apiPost.mockReset());
afterEach(cleanup);

async function summarized(reply: DetailSummaryResponse) {
  api.apiPost.mockResolvedValue(reply);
  render(
    <SessionUserProvider user={PRO}>
      <AiSummaryCard request={{ q: "합성 기관", label: "합성 기관" }} />
    </SessionUserProvider>,
  );
  const card = screen.getByRole("heading", { name: "AI 요약" }).closest("section") as HTMLElement;
  await act(async () => {
    fireEvent.click(within(card).getByRole("button", { name: "AI 요약 만들기" }));
  });
  return card;
}

describe("AI 요약 카드 — 숫자 대조 한 줄", () => {
  it("못 찾은 숫자를 본문 아래, 근거 목록 앞에 적는다", async () => {
    const card = await summarized({ ...SUMMARY, figureCheck: MISSING });
    const note = within(card).getByText(/^입력 자료에서 찾지 못한 숫자 1개: 1,234\.5\. /);
    const following = Node.DOCUMENT_POSITION_FOLLOWING;
    expect(within(card).getByText("한 줄 요약: 합성 요약").compareDocumentPosition(note) & following).toBeTruthy();
    expect(note.compareDocumentPosition(within(card).getByRole("list", { name: "요약 근거" })) & following).toBeTruthy();
  });

  it("칸이 없는 옛 응답이면 줄이 없다", async () => {
    const card = await summarized(SUMMARY);
    expect(within(card).getByText("한 줄 요약: 합성 요약")).toBeTruthy();
    expect(within(card).queryByText(/숫자 \d|숫자 대조|대조할/)).toBeNull();
  });
});
