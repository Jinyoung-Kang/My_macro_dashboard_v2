/**
 * AI 리포트의 숫자 대조 한 줄(ADR 0058) — 응답의 `figureCheck`를 본문 앞에 한 줄로 보이고, '리포트 복사'의 글 끝에도 같은 줄을 붙입니다.
 * '번역 전 원문 복사'는 대조한 글이 아니라 그대로 둡니다. 칸이 없는 옛 응답이면 화면도 복사 글도 예전과 같습니다. 응답은 모두 합성 값입니다.
 */
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));
const clipboard = vi.hoisted(() => ({ copyText: vi.fn(async () => {}) }));
vi.mock("@/lib/clipboard", () => clipboard);

import type { AiResponse, FigureCheckResult } from "@/lib/types";
import AiReportPage from "../ai/report/page";

const READS: Record<string, unknown> = {
  "/api/ai/engines": {
    enabled: true,
    engines: [{ id: "auto", label: "자동", provider: "auto", model: null, description: "", available: true, unavailableReason: null }],
  },
  "/api/ai/report-types": { types: ["종합 매크로 브리핑"] },
};
const REPORT: AiResponse = { status: true, response: "합성 리포트 본문", reportType: "종합 매크로 브리핑", provider: "합성", latencyMs: 10 };
const MISSING: FigureCheckResult = {
  version: 1, total: 5, checked: 3, matched: 2, computed: 0, notChecked: 2, missingTotal: 1,
  missing: [{ text: "1,234.5", reason: "NOT_FOUND", line: null }], aiWrittenOnly: 0, truncated: false,
};
const NOTICE = "입력 자료에서 찾지 못한 숫자 1개: 1,234.5. 모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 있습니다.";

beforeEach(() => {
  api.apiPost.mockReset();
  clipboard.copyText.mockClear();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (path in READS ? Promise.resolve(READS[path]) : new Promise(() => {})));
});
afterEach(() => cleanup());

async function generated(reply: AiResponse) {
  api.apiPost.mockResolvedValue(reply);
  render(<AiReportPage />);
  const button = (await screen.findByRole("button", { name: "리포트 생성" })) as HTMLButtonElement;
  await waitFor(() => expect(button.disabled).toBe(false));
  fireEvent.click(button);
  await screen.findByText("합성 리포트 본문");
}

async function copied(label: string) {
  await act(async () => {
    fireEvent.click(screen.getByRole("button", { name: label }));
  });
  return clipboard.copyText.mock.lastCall as unknown;
}

describe("AI 리포트 — 숫자 대조 한 줄", () => {
  it("못 찾은 숫자를 본문 앞에 적는다 — 정리된 보기와 원문 보기 둘 다", async () => {
    await generated({ ...REPORT, figureCheck: MISSING });
    const beforeBody = () =>
      screen.getByText(NOTICE).compareDocumentPosition(screen.getByText("합성 리포트 본문")) & Node.DOCUMENT_POSITION_FOLLOWING;
    expect(beforeBody()).toBeTruthy();
    fireEvent.click(screen.getByRole("button", { name: "원문(Markdown) 보기" }));
    expect(screen.getByText("합성 리포트 본문").tagName).toBe("PRE");
    expect(beforeBody()).toBeTruthy();
  });

  it("리포트 복사는 글 끝에 같은 줄을 붙이고, 번역 전 원문 복사는 그대로", async () => {
    await generated({ ...REPORT, figureCheck: MISSING });
    expect(await copied("리포트 복사")).toEqual([`합성 리포트 본문\n\n---\n${NOTICE}`]);
    cleanup();

    await generated({ ...REPORT, originalResponse: "Synthetic body", figureCheck: null });
    expect(screen.getByText("숫자 대조를 하지 못했습니다")).toBeTruthy();
    expect(await copied("번역 전 원문 복사")).toEqual(["Synthetic body"]);
  });

  it("칸이 없는 옛 응답이면 줄도 없고 복사 글도 응답 그대로", async () => {
    await generated(REPORT);
    expect(screen.queryByText(/숫자/)).toBeNull();
    expect(await copied("리포트 복사")).toEqual(["합성 리포트 본문"]);
  });
});
