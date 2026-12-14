/**
 * 프레임 제안 승인 확인 상자의 '첫 효과 안내'(2026-12-14) — 12-14에 제안 승인(v22)의 미국 첫 효과가 같은 날 켠 설정의 첫 효과와 한 세션에 겹쳤는데, 승인 화면은
 * 언제부터 결정에 들어가는지와 최근 설정 변경을 보여 주지 않았습니다. 확인 상자에 시장별 다음 정기 결정 시각과 최근 7일 설정 변경이 보이되, 안내일 뿐이라
 * 확인 글(취소 단추의 설명)·단추·보내는 요청은 그대로이고, 안내가 없어도(옛 응답·계산 실패) 승인할 수 있어야 합니다. 값은 모두 합성 값입니다.
 */
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiDelete: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { FrameworkSection } from "@/components/screens/paper/FrameworkSection";
import { APPROVAL_HINT_LEAD, APPROVAL_HINT_UNREAD } from "@/lib/paperFrameApprovalHint";
import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

const BODY = {
  schemaVersion: 1, title: "합성 판", status: "USER", principles: [{ id: "P1", text: "패킷의 숫자에서 출발한다." }],
  engines: [{ id: "E1", name: "시장관", rules: [{ id: "E1-R1", text: "세 축으로 노출을 정한다.", addedIn: 0, sourceNoteId: null }] }],
  guidance: "",
};
const V2 = {
  version: 2, status: "USER", title: "합성 판", body: BODY, rendered: "# 투자 OS — v2 (합성 판)\n## 원칙\n1. 패킷의 숫자에서 출발한다.",
  tokensEst: 3600, overBudget: false, changelog: "직접 고침", createdAtKst: "2026-11-01 09:00 KST",
};
const VERSIONS = [{ version: 2, title: "합성 판", changelog: "직접 고침", createdAtKst: "2026-11-01 09:00 KST", sourceProposalId: null }];
const PROPOSAL = {
  id: 7, status: "PENDING", noteId: 10, model: "claude-sonnet-5-5", summary: "제안 7의 요약", assessment: [], beforeAfter: null, error: null,
  operations: [{ op: "ADD_RULE", target: "E1", text: "VIX 30 이상이면 노출을 줄인다.", why: "원문 3절" }],
  createdAtKst: "2026-11-01 08:00 KST", decidedAtKst: null, resultVersion: null, baseVersion: 2,
};
/** 먼 앞날의 시각 — 시험이 도는 시각과 무관하게 '지났습니다'가 붙지 않게. */
const HINT = {
  asOfKst: "2099-12-14 06:55 KST",
  markets: [
    { market: "US", dormantReason: null, sessionOpen: false, openWindow: null, nextDecision: { tradingDate: "2099-12-11", atKst: "2099-12-14 22:45 KST" } },
    { market: "KR", dormantReason: null, sessionOpen: false, openWindow: null, nextDecision: { tradingDate: "2099-12-11", atKst: "2099-12-14 07:00 KST" } },
  ],
  settingsChanges: { days: 7, rows: [{ version: 34, changedKeys: ["intradayValues"], createdAtKst: "2099-12-13 16:45 KST" }], truncated: false },
};

let proposalsBody: Record<string, unknown> = {};
const reads: Record<string, () => Promise<unknown>> = {
  "/api/paper/framework": () => Promise.resolve({ available: true, current: V2, versions: VERSIONS }),
  "/api/paper/framework/proposals": () => Promise.resolve(proposalsBody),
  "/api/paper/settings": () => Promise.resolve({ available: true, version: 2, body: { frameworkTokenBudget: 50000 }, defaults: {}, keys: [] }),
  "/api/paper/notes?includeExpired=false": () => Promise.resolve({ available: true, notes: [] }),
};

beforeEach(() => {
  window.history.replaceState(null, "", "/paper/us/framework");
  proposalsBody = { available: true, proposals: [PROPOSAL], approvalHint: HINT };
  api.apiPost.mockReset();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (reads[path] ? reads[path]() : new Promise(() => {})));
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

async function openProposal() {
  render(<FrameworkSection />);
  const list = await screen.findByRole("list", { name: "제안 목록" });
  fireEvent.click(within(list).getByRole("button", { name: /^#7 / }));
  return screen.findByRole("region", { name: "제안 목록 — 제안 #7" });
}

describe("제안 승인 확인 상자의 첫 효과 안내", () => {
  it("승인 확인을 열면 시장별 다음 정기 결정과 최근 설정 변경이 보이고, 승인 요청은 그대로 나간다", async () => {
    api.apiPost.mockResolvedValue({ ok: true, version: 3, tokensEst: 3700, overBudget: false });
    const inspector = await openProposal();
    // 확인을 열기 전에는 안내가 없습니다(확인 상자 안에만).
    expect(within(inspector).queryByRole("region", { name: "첫 효과 안내" })).toBeNull();

    fireEvent.click(within(inspector).getByRole("button", { name: "제안 #7 승인" }));
    const hint = await within(inspector).findByRole("region", { name: "첫 효과 안내" });
    expect(hint.textContent).toContain(APPROVAL_HINT_LEAD);
    expect(within(hint).getByText("미국 다음 정기 결정: 12-14(월) 22:45 KST(기준 거래일 12-11)")).toBeTruthy();
    expect(within(hint).getByText("한국 다음 정기 결정: 12-14(월) 07:00 KST(기준 거래일 12-11)")).toBeTruthy();
    expect(within(hint).getByText("최근 7일 설정 변경 1건 · 12-14(월) 06:55 KST 기준")).toBeTruthy();
    expect(within(hint).getByText("설정 v34 · 12-13(일) 16:45 KST · intradayValues")).toBeTruthy();
    expect(hint.textContent).toContain("안내일 뿐 승인을 막지 않습니다.");

    // 취소 단추의 설명은 여전히 확인 글 하나(QA-767) — 안내가 그 설명에 섞이지 않습니다.
    const cancel = within(inspector).getByRole("button", { name: "취소" });
    const describedBy = cancel.getAttribute("aria-describedby") ?? "";
    expect(hint.contains(document.getElementById(describedBy))).toBe(false);
    expect(document.getElementById(describedBy)?.textContent).not.toContain("다음 정기 결정");

    const confirm = within(inspector).getByRole("button", { name: "승인 확인" });
    expect((confirm as HTMLButtonElement).disabled).toBe(false);
    await act(async () => {
      fireEvent.click(confirm);
    });
    expect(api.apiPost).toHaveBeenCalledTimes(1);
    expect(api.apiPost).toHaveBeenCalledWith("/api/paper/framework/proposals/7/approve");
  });

  it("거절 확인에는 안내가 없다", async () => {
    const inspector = await openProposal();
    fireEvent.click(within(inspector).getByRole("button", { name: "제안 #7 거절" }));
    await within(inspector).findByRole("button", { name: "거절 확인" });
    expect(within(inspector).queryByRole("region", { name: "첫 효과 안내" })).toBeNull();
  });

  it("안내가 없는 응답(옛 서버·계산 실패)이어도 승인할 수 있고, 시각을 짐작해 적지 않는다", async () => {
    proposalsBody = { available: true, proposals: [PROPOSAL] };
    api.apiPost.mockResolvedValue({ ok: true, version: 3, tokensEst: 3700, overBudget: false });
    const inspector = await openProposal();
    fireEvent.click(within(inspector).getByRole("button", { name: "제안 #7 승인" }));
    const hint = await within(inspector).findByRole("region", { name: "첫 효과 안내" });
    expect(within(hint).getByText(APPROVAL_HINT_UNREAD)).toBeTruthy();
    expect(hint.textContent).not.toContain("다음 정기 결정:");

    await act(async () => {
      fireEvent.click(within(inspector).getByRole("button", { name: "승인 확인" }));
    });
    expect(api.apiPost).toHaveBeenCalledWith("/api/paper/framework/proposals/7/approve");
  });
});
