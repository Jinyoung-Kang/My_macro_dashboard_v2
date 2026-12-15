/**
 * 모의 매매 — 프레임 탭 재배치(작업대 P6, 명세 §7-1 '프레임'): 목차(SectionIndex 2xl — 지금 판(하위 칸 = 렌더링 머리 절) · 제안 요청 · 제안 · 판 이력 · 두 판
 * 비교 · 직접 고치기), 렌더링 글을 펼친 본문(머리 절마다 닻 — 더 깊은 절은 그 닻 안), 제안 목록 기본 접힘(고른 제안만 검사 칸·대화상자), 주간 복기에서 연
 * 제안(focusProposalId)은 그 제안을 고르고 제안 절로 스크롤, 판 이력 검사 칸. 값은 모두 합성 값입니다.
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiDelete: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { FrameworkSection } from "@/components/screens/paper/FrameworkSection";
import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

/** QA 스택 v1과 같은 꼴 — 제목(#) 하나, 절(##) 셋, 엔진 머리(###) 둘. */
const RENDERED = [
  "# 투자 OS — v2 (합성 판)",
  "",
  "## 원칙",
  "1. 패킷의 숫자에서 출발한다.",
  "## 엔진",
  "### E1. 시장관",
  "- E1-R1 세 축으로 노출을 정한다.",
  "### E2. 인과관계",
  "- E2-R1 원인과 결과를 나눈다.",
  "## 출력(고정)",
  "JSON 하나만 낸다.",
].join("\n");

const BODY = { schemaVersion: 1, title: "합성 판", status: "USER", principles: [{ id: "P1", text: "패킷의 숫자에서 출발한다." }], engines: [], guidance: "" };
const V2 = {
  version: 2, status: "USER", title: "합성 판", body: BODY, rendered: RENDERED, tokensEst: 3600, overBudget: false,
  changelog: "제안 #4 승인", createdAtKst: "2026-11-01 09:00 KST",
};
const VERSIONS = [
  { version: 2, title: "합성 판", changelog: "제안 #4 승인", createdAtKst: "2026-11-01 09:00 KST", sourceProposalId: 4, status: "USER", tokensEst: 3600 },
  { version: 1, title: "투자 OS", changelog: "OS 원문 옮김", createdAtKst: "2026-10-25 02:37 KST", sourceProposalId: null, status: "USER", tokensEst: 3552 },
];

function proposal(id: number, status: string, baseVersion: number) {
  return {
    id, status, noteId: 10, model: "claude-sonnet-5-5", summary: `제안 ${id}의 요약 첫 줄\n둘째 줄`, operations: [], assessment: [],
    beforeAfter: null, error: null, createdAtKst: "2026-11-01 08:00 KST", decidedAtKst: null, resultVersion: null, baseVersion,
  };
}

/** 합성 그래프 — 주제 하나·노드 셋(원칙 하나)·링크 둘, 판 둘. */
const GRAPH = {
  available: true, graphReady: true, frameVersion: 2,
  current: {
    rev: 2, baseVersion: 2, bodyHash: "h", mapRendered: "### E1. 시장관", mapTokensEst: 9, changelog: "합성 변경 기록", createdAtKst: "2026-12-06 10:00 KST",
    body: {
      schemaVersion: 1, baseVersion: 2,
      engineSummaries: [{ engine: "E1", summary: "합성 엔진 요약" }],
      topics: [{ id: "E1-T1", name: "합성 주제", summary: "합성 주제 요약" }],
      nodes: [
        { id: "P1", title: "합성 원칙", topic: null, load: "CORE", scope: { markets: ["US", "KR"], calls: ["DECISION", "INTRADAY", "REVIEW", "BRIEFING"] }, appliesWhen: [], requires: [], sources: [] },
        { id: "E1-R1", title: "합성 제목 하나", topic: "E1-T1", load: "CORE", scope: { markets: ["US", "KR"], calls: ["DECISION", "INTRADAY", "REVIEW", "BRIEFING"] }, appliesWhen: [], requires: [], sources: [] },
        { id: "E1-R2", title: "합성 제목 둘", topic: "E1-T1", load: "CORE", scope: { markets: ["US", "KR"], calls: ["DECISION", "REVIEW", "BRIEFING"] }, appliesWhen: [], requires: [], sources: [] },
      ],
      links: [
        { from: "E1-R2", to: "E1-R1", type: "REFINES", note: null },
        { from: "E1-R2", to: "P1", type: "TENSION", note: "합성 조정 문장" },
      ],
    },
  },
  revs: [
    { rev: 0, baseVersion: 1, mapTokensEst: 0, changelog: "빈 그래프", sourceProposalId: null, createdAtKst: "2026-12-05 10:00 KST" },
    { rev: 2, baseVersion: 2, mapTokensEst: 9, changelog: "합성 변경 기록", sourceProposalId: null, createdAtKst: "2026-12-06 10:00 KST" },
  ],
  usage: {},
  textRefs: [],
};

let reads: Record<string, () => Promise<unknown>> = {};
const calls = () => (api.apiGetShared.mock.calls as unknown as [string][]).map(([path]) => path);

beforeEach(() => {
  reads = {
    "/api/paper/framework": () => Promise.resolve({ available: true, current: V2, versions: VERSIONS }),
    "/api/paper/framework/proposals": () =>
      Promise.resolve({ available: true, proposals: [proposal(5, "PENDING", 2), proposal(4, "APPROVED", 0), proposal(3, "REJECTED", 0)] }),
    "/api/paper/settings": () => Promise.resolve({ available: true, version: 2, body: { frameworkTokenBudget: 50000 }, defaults: {}, keys: [] }),
    "/api/paper/notes?includeExpired=false": () => Promise.resolve({ available: true, notes: [] }),
    "/api/paper/notes?includeExpired=false&market=KR": () => Promise.resolve({ available: true, market: "KR", notes: [] }),
    "/api/paper/framework/versions/2": () => Promise.resolve({ available: true, version: V2 }),
    "/api/paper/framework/versions/1": () => Promise.resolve({ available: true, version: { ...V2, version: 1, title: "투자 OS", rendered: "# 투자 OS — v1" } }),
  };
  window.history.replaceState(null, "", "/paper/us/framework");
  api.apiPost.mockReset();
  api.apiDelete.mockReset();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => (reads[path] ? reads[path]() : new Promise(() => {})));
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function stubWide() {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
}

describe("프레임 탭 재배치 — 목차·본문", () => {
  it("규칙 인용 카드(ADR 0057): 인용한 결정이 있는 노드만 많이 인용된 순으로, 그래프 판·문장 안 참조 수 — 표가 없으면 안내만", async () => {
    reads["/api/paper/framework/graph"] = () =>
      Promise.resolve({
        available: true, graphReady: true, frameVersion: 2,
        current: { rev: 0, baseVersion: 2, body: {}, bodyHash: "h", mapRendered: "", mapTokensEst: 0, changelog: "빈 그래프", createdAtKst: null },
        revs: [],
        usage: {
          "E1-R1": { loadedDecisions: 0, citedDecisions: 2, lastCitedOn: "2026-12-04" },
          P1: { loadedDecisions: 0, citedDecisions: 5, lastCitedOn: "2026-12-05" },
          "E2-R1": { loadedDecisions: 3, citedDecisions: 0, lastCitedOn: null },
        },
        textRefs: [{ from: "E1-R1", to: "P1" }],
      });
    const view = render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-citations")).toBeTruthy());
    const card = document.getElementById("paper-frame-citations") as HTMLElement;
    await waitFor(() => expect(within(card).getByText("5건")).toBeTruthy());
    expect(within(card).getByText("rev 0(프레임 v2 기준)")).toBeTruthy();
    expect(within(card).getByText("1쌍")).toBeTruthy();
    expect(within(card).getByText("마지막 인용 2026-12-05")).toBeTruthy();
    const text = card.textContent ?? "";
    expect(text.indexOf("P1")).toBeLessThan(text.indexOf("E1-R1"));
    expect(text).not.toContain("E2-R1");
    expect(text).toContain("적히지 않은 규칙이 결정에 쓰이지 않았다는 뜻은 아닙니다");
    view.unmount();

    reads["/api/paper/framework/graph"] = () => Promise.resolve({ available: true, graphReady: false });
    render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-citations")).toBeTruthy());
    const empty = document.getElementById("paper-frame-citations") as HTMLElement;
    await waitFor(() => expect(within(empty).getByText(/그래프·인용 표가 아직 없습니다/)).toBeTruthy());
  });

  it("그래프 카드(ADR 0057 단계 2): 엔진 → 주제 → 노드와 나가는 링크·기본값과 다른 점, 요약 수, 그래프 판 이력 — 빈 그래프는 안내만", async () => {
    reads["/api/paper/framework"] = () =>
      Promise.resolve({
        available: true,
        current: { ...V2, body: { ...BODY, engines: [{ id: "E1", name: "시장관", rules: [{ id: "E1-R1", text: "가" }, { id: "E1-R2", text: "나" }] }] } },
        versions: VERSIONS,
      });
    reads["/api/paper/framework/graph"] = () => Promise.resolve(GRAPH);
    const view = render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const card = document.getElementById("paper-frame-graph") as HTMLElement;
    await waitFor(() => expect(within(card).getByText("rev 2(프레임 v2 기준)")).toBeTruthy());
    expect(within(card).getByText("1개")).toBeTruthy();
    expect(within(card).getByText("3개 / 전체 3개")).toBeTruthy();
    expect(within(card).getByText("구체화 1 · 긴장 1")).toBeTruthy();
    expect(within(card).getByText("어림 9토큰(11자)")).toBeTruthy();
    expect(card.textContent).toContain("프레임 판 번호와 Claude가 읽는 글은 그대로");
    // 엔진 머리 — 프레임 본문의 엔진 이름과 주제·규칙 수.
    expect(within(card).getByText("E1 시장관 — 주제 1개 · 규칙 2개")).toBeTruthy();
    expect(within(card).getByText("원칙 1개")).toBeTruthy();
    const topic = within(card).getByRole("region", { name: "E1-T1 합성 주제" });
    expect(within(topic).getByText("합성 주제 요약")).toBeTruthy();
    const rows = within(within(topic).getByRole("list", { name: "E1-T1 규칙" })).getAllByRole("listitem").filter((item) => item.parentElement?.getAttribute("aria-label") === "E1-T1 규칙");
    expect(rows).toHaveLength(2);
    expect(rows[0].textContent).toContain("E1-R1");
    expect(rows[0].textContent).toContain("합성 제목 하나");
    expect(rows[0].textContent).toContain("받는 링크 1");
    expect(rows[1].textContent).toContain("전문 제외: 장중 판단");
    expect(rows[1].textContent).toContain("구체화 → E1-R1");
    expect(rows[1].textContent).toContain("긴장 → P1 — 합성 조정 문장");
    // 그래프 판 이력 — 최근 판 먼저, 지금 판 표시.
    const history = within(within(card).getByRole("list", { name: "그래프 판 이력" })).getAllByRole("listitem");
    expect(history.map((row) => row.textContent)).toEqual([
      expect.stringContaining("rev 2지금 판프레임 v2 기준수동 편집지도 어림 9토큰"),
      expect.stringContaining("rev 0프레임 v1 기준수동 편집"),
    ]);
    expect(history[0].textContent).toContain("합성 변경 기록");
    view.unmount();

    reads["/api/paper/framework/graph"] = () =>
      Promise.resolve({ ...GRAPH, current: { ...GRAPH.current, rev: 0, body: { schemaVersion: 1, baseVersion: 2, engineSummaries: [], topics: [], nodes: [], links: [] }, mapRendered: "", mapTokensEst: 0 }, revs: [] });
    render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const empty = document.getElementById("paper-frame-graph") as HTMLElement;
    await waitFor(() => expect(within(empty).getByText(/그래프가 비어 있습니다/)).toBeTruthy());
    expect(within(empty).getByText("0개 / 전체 3개")).toBeTruthy();
    expect(calls().filter((path) => path === "/api/paper/framework/graph")).toHaveLength(2);
  });

  it("그래프 수동 편집(JSON): 지금 문서를 펼쳐 고치고 바꾼 내용과 기준 판을 함께 보냄 — JSON이 아니거나 바꾼 내용이 없으면 막고, 서버가 거절한 문구는 그대로", async () => {
    reads["/api/paper/framework/graph"] = () => Promise.resolve(GRAPH);
    render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const card = document.getElementById("paper-frame-graph") as HTMLElement;
    fireEvent.click(await within(card).findByRole("button", { name: "그래프 편집 시작(JSON)" }));
    const form = within(card).getByRole("form", { name: "그래프 편집" });
    const json = within(form).getByLabelText("그래프 문서(JSON)") as HTMLTextAreaElement;
    expect(JSON.parse(json.value)).toEqual(GRAPH.current.body);
    const saveButton = within(form).getByRole("button", { name: "새 그래프 판 저장" }) as HTMLButtonElement;
    expect(saveButton.disabled).toBe(true);
    expect(within(form).getByText(/바꾼 내용\(changelog\)을 적으세요/)).toBeTruthy();

    fireEvent.change(json, { target: { value: "{ 깨진" } });
    expect(within(form).getByText(/JSON으로 읽을 수 없습니다/)).toBeTruthy();
    const edited = { ...GRAPH.current.body, links: [] };
    fireEvent.change(json, { target: { value: JSON.stringify(edited) } });
    fireEvent.change(within(form).getByLabelText(/바꾼 내용/), { target: { value: " 링크를 비움 " } });
    expect(saveButton.disabled).toBe(false);

    api.apiPost.mockRejectedValueOnce(new Error("그래프를 저장하지 않았습니다 — 합성 거절 문구"));
    fireEvent.click(saveButton);
    expect(within(form).getByText(/주제 1개 · 노드 3개 · 링크 0개/)).toBeTruthy();
    fireEvent.click(within(form).getByRole("button", { name: "저장 확인" }));
    await waitFor(() => expect(within(form).getByText("그래프를 저장하지 않았습니다 — 합성 거절 문구")).toBeTruthy());
    expect(api.apiPost).toHaveBeenCalledWith("/api/paper/framework/graph", { body: edited, changelog: "링크를 비움", baseRev: 2 });

    api.apiPost.mockResolvedValueOnce({ ok: true, rev: 3, mapTokensEst: 9 });
    fireEvent.click(within(form).getByRole("button", { name: "새 그래프 판 저장" }));
    fireEvent.click(within(form).getByRole("button", { name: "저장 확인" }));
    await waitFor(() => expect(within(card).getByText(/그래프 rev 3로 저장했습니다/)).toBeTruthy());
    expect(within(card).queryByRole("form", { name: "그래프 편집" })).toBeNull();
    // 저장(과 거절) 뒤 그래프를 다시 읽습니다 — 처음 한 번 + 두 번.
    expect(calls().filter((path) => path === "/api/paper/framework/graph")).toHaveLength(3);
  });

  it("조건부 펼치기 보고(ADR 0057 단계 3): 스위치·예산·미리보기·그림자 기록을 접이 구역에 — 보고가 없는 응답(옛 백엔드)에는 구역이 없고 저장 안내는 그대로", async () => {
    reads["/api/paper/framework/graph"] = () =>
      Promise.resolve({
        ...GRAPH,
        boundaryAckRequired: false,
        activation: {
          markets: [{ market: "US", mode: "OFF", book: "NONE" }, { market: "KR", mode: "SHADOW", book: "NONE" }],
          budget: 8000,
          preview: [
            { book: "kr_claude2", call: "DECISION", freeTiming: true, fullTokensEst: 1200, mapTokensEst: 1350, core: 10, triggered: 2, linked: 1, stubs: 3, cut: 0, outOfScope: 4 },
          ],
          shadow: { records: 5, limit: 500, rows: [{ book: "kr_claude2", call: "DECISION", decisions: 5, citingDecisions: 2, cited: 4, covered: 3, uncovered: [{ node: "E1-R2", count: 1 }] }] },
        },
      });
    const view = render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const card = document.getElementById("paper-frame-graph") as HTMLElement;
    await waitFor(() => expect(within(card).getByText("조건부 펼치기 — 스위치·미리보기·그림자 기록")).toBeTruthy());
    expect(within(card).getByText("끔(OFF)")).toBeTruthy();
    expect(within(card).getByText("기록만(SHADOW)")).toBeTruthy();
    expect(within(card).getByText("어림 8,000토큰")).toBeTruthy();
    const preview = within(card).getByRole("region", { name: "펼치기 미리보기" });
    expect(within(preview).getByText("한국 Claude 계좌2 · 정기 결정")).toBeTruthy();
    expect(within(preview).getByText("전체 로드 어림 1,200토큰 → 지도 모드 어림 1,350토큰(+150)")).toBeTruthy();
    const shadow = within(card).getByRole("region", { name: "펼치기 그림자 기록" });
    expect(shadow.textContent).toContain("최근 5건(많아도 500건까지)");
    expect(within(shadow).getByText("결정 5건 · 근거 번호를 적은 결정 2건")).toBeTruthy();
    expect(within(shadow).getByText("적힌 번호 4개 가운데 지도 모드였어도 전문 3개(75%) — 전문이 아니었을 번호: E1-R2 ×1")).toBeTruthy();
    // 지도 모드 계좌가 없으면 저장 안내는 그대로(경계 경고 없음).
    expect(card.textContent).toContain("프레임 판 번호와 Claude가 읽는 글은 그대로");
    expect(card.textContent).not.toContain("실험 조건의 경계");
    view.unmount();

    reads["/api/paper/framework/graph"] = () => Promise.resolve(GRAPH);
    render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const old = document.getElementById("paper-frame-graph") as HTMLElement;
    await waitFor(() => expect(within(old).getByText("rev 2(프레임 v2 기준)")).toBeTruthy());
    expect(within(old).queryByText("조건부 펼치기 — 스위치·미리보기·그림자 기록")).toBeNull();
  });

  it("지도 모드 계좌가 있을 때의 그래프 저장(ADR 0057 단계 3): 경계 경고를 보이고, 확인 칸을 눌러야 저장 확인이 열리며 boundaryAck를 함께 보냄", async () => {
    reads["/api/paper/framework/graph"] = () =>
      Promise.resolve({
        ...GRAPH,
        boundaryAckRequired: true,
        activation: { markets: [{ market: "US", mode: "OFF", book: "NONE" }, { market: "KR", mode: "ON", book: "kr_claude2" }], budget: 8000, preview: [], shadow: { records: 0, limit: 500, rows: [] } },
      });
    render(<FrameworkSection />);
    await waitFor(() => expect(document.getElementById("paper-frame-graph")).toBeTruthy());
    const card = document.getElementById("paper-frame-graph") as HTMLElement;
    await waitFor(() => expect(within(card).getByText(/그래프를 저장하면 그 계좌가 읽는 글이 다음 호출부터 바뀝니다\(실험 조건의 경계\)/)).toBeTruthy());
    expect(card.textContent).not.toContain("프레임 판 번호와 Claude가 읽는 글은 그대로");
    expect(within(card).getByText(/지도 모드로 보내는 계좌: 한국 Claude 계좌2/)).toBeTruthy();

    fireEvent.click(await within(card).findByRole("button", { name: "그래프 편집 시작(JSON)" }));
    const form = within(card).getByRole("form", { name: "그래프 편집" });
    const edited = { ...GRAPH.current.body, links: [] };
    fireEvent.change(within(form).getByLabelText("그래프 문서(JSON)"), { target: { value: JSON.stringify(edited) } });
    fireEvent.change(within(form).getByLabelText(/바꾼 내용/), { target: { value: "링크를 비움" } });
    fireEvent.click(within(form).getByRole("button", { name: "새 그래프 판 저장" }));
    const confirm = within(form).getByRole("button", { name: "저장 확인" }) as HTMLButtonElement;
    expect(confirm.disabled).toBe(true);
    fireEvent.click(confirm);
    expect(api.apiPost).not.toHaveBeenCalled();

    api.apiPost.mockResolvedValueOnce({ ok: true, rev: 3, mapTokensEst: 9 });
    fireEvent.click(within(form).getByRole("checkbox", { name: "이 저장이 지도 모드 계좌의 입력을 바꾸는 것을 확인했습니다" }));
    expect(confirm.disabled).toBe(false);
    fireEvent.click(confirm);
    await waitFor(() => expect(within(card).getByText(/그래프 rev 3로 저장했습니다/)).toBeTruthy());
    expect(api.apiPost).toHaveBeenCalledTimes(1);
    expect(api.apiPost).toHaveBeenCalledWith("/api/paper/framework/graph", { body: edited, changelog: "링크를 비움", baseRev: 2, boundaryAck: true });
  });

  it("목차: 지금 판(하위 칸 = 두 번 이상 나오는 머리 단계 ##)·제안 요청·제안·판 이력·규칙 인용·그래프·두 판 비교·직접 고치기, 더 깊은 절(###)은 그 ## 닻 안", async () => {
    render(<FrameworkSection />);
    const nav = await screen.findByRole("navigation", { name: "프레임 목차" });
    const [strip, column] = Array.from(nav.querySelectorAll<HTMLElement>(":scope > ul"));
    await waitFor(() => expect(within(strip).getByRole("link", { name: "제안 (3)" })).toBeTruthy());
    expect(within(strip).getAllByRole("link").map((link) => link.getAttribute("href"))).toEqual([
      "#paper-frame-current", "#paper-frame-request", "#paper-frame-proposals", "#paper-frame-versions", "#paper-frame-citations", "#paper-frame-graph",
      "#paper-frame-compare", "#paper-frame-edit",
    ]);
    expect(within(column).getAllByRole("link").map((link) => [link.textContent, link.getAttribute("href")])).toEqual([
      ["지금 판", "#paper-frame-current"],
      ["원칙", "#paper-frame-section-1"],
      ["엔진", "#paper-frame-section-2"],
      ["출력(고정)", "#paper-frame-section-5"],
      ["제안 요청", "#paper-frame-request"],
      ["제안 (3)3", "#paper-frame-proposals"],
      ["판 이력 (2)2", "#paper-frame-versions"],
      ["규칙 인용", "#paper-frame-citations"],
      ["그래프", "#paper-frame-graph"],
      ["두 판 비교", "#paper-frame-compare"],
      ["직접 고치기", "#paper-frame-edit"],
    ]);
    // 엔진(##) 닻 안에 E1·E2(###) 제목, 제목(#)은 지금 판 닻 안 하위 닻 밖.
    const engine = document.getElementById("paper-frame-section-2") as HTMLElement;
    expect(within(engine).getAllByRole("heading").map((heading) => [heading.tagName, heading.textContent])).toEqual([
      ["H4", "엔진"], ["H5", "E1. 시장관"], ["H5", "E2. 인과관계"],
    ]);
    const title = screen.getByRole("heading", { level: 3, name: "투자 OS — v2 (합성 판)" });
    expect(title.closest("#paper-frame-current")).not.toBeNull();
    expect(title.closest("[id^='paper-frame-section-']")).toBeNull();
    // 본문은 긴 글 글자(running)·서버 글 그대로(줄바꿈 유지).
    expect(within(engine).getByText("- E1-R1 세 축으로 노출을 정한다.").className).toContain("text-running");
  });

  it("새로 고친 주소의 #절(렌더링 머리 절)로 맞춤", async () => {
    window.history.replaceState(null, "", "/paper/us/framework#paper-frame-section-5");
    const scrolled: string[] = [];
    vi.spyOn(Element.prototype, "scrollIntoView").mockImplementation(function (this: Element) {
      scrolled.push(this.id);
    });
    render(<FrameworkSection />);
    await waitFor(() => expect(scrolled).toContain("paper-frame-section-5"));
  });
});

describe("프레임 탭 재배치 — 제안 기본 접힘", () => {
  it("넓은 화면: 처음은 목록 줄만('#번호 상태 요약 첫 줄') — 고르기 전에는 제안 상세·기준 판 읽기가 없고, 고르면 넓은 검사 칸에 그 제안", async () => {
    stubWide();
    render(<FrameworkSection />);
    const list = await screen.findByRole("list", { name: "제안 목록" });
    expect(within(list).getAllByRole("button").map((button) => button.textContent)).toEqual([
      "#5 승인 대기 제안 5의 요약 첫 줄", "#4 승인 제안 4의 요약 첫 줄", "#3 거절 제안 3의 요약 첫 줄",
    ]);
    const panel = screen.getByRole("region", { name: "제안 목록 — 고른 줄 없음" });
    expect(within(panel).queryByRole("article")).toBeNull();
    expect(screen.queryByRole("article")).toBeNull();
    // 두 판 비교는 v2·v1을 읽고(예전 그대로), 결정된 제안의 기준 판 v0은 고를 때까지 읽지 않습니다.
    expect(calls().filter((path) => path === "/api/paper/framework/versions/0")).toHaveLength(0);

    act(() => within(list).getByRole("button", { name: /^#4 / }).click());
    const shown = screen.getByRole("region", { name: "제안 목록 — 제안 #4" });
    expect(within(shown).getByRole("heading", { name: "제안 #4" })).toBeTruthy();
    expect(within(shown).getByRole("article", { name: "제안 #4" })).toBeTruthy();
    // 제안 상자는 검사 칸 틀이 맡아 제 테두리·제목을 그리지 않습니다(같은 제목이 두 번 나오지 않게).
    expect(within(shown).getAllByRole("heading", { name: "제안 #4" })).toHaveLength(1);
    await waitFor(() => expect(calls().filter((path) => path === "/api/paper/framework/versions/0")).toHaveLength(1));
    expect(api.apiPost).not.toHaveBeenCalled();
  });

  it("주간 복기에서 연 제안: 좁은 화면이면 그 제안의 대화상자를 열고(제목 포커스) '주간 복기에서 연 제안'·aria-current, 제안 절로 스크롤", async () => {
    const scrolled: string[] = [];
    vi.spyOn(Element.prototype, "scrollIntoView").mockImplementation(function (this: Element) {
      scrolled.push(this.id);
    });
    render(<FrameworkSection focusProposalId={4} />);
    const dialog = await screen.findByRole("dialog", { name: "제안 #4" });
    const article = within(dialog).getByRole("article", { name: "제안 #4" });
    expect(article.getAttribute("aria-current")).toBe("true");
    expect(within(article).getByText("주간 복기에서 연 제안")).toBeTruthy();
    // 잉크 2px 테두리는 지움(검사 칸·대화상자 틀이 맡음) — 뜻은 글과 aria-current.
    expect(article.className).not.toContain("ring-1");
    await waitFor(() => expect(document.activeElement?.textContent).toBe("제안 #4"));
    await waitFor(() => expect(scrolled).toContain("paper-frame-proposals"));
  });

  it("주간 복기에서 연 제안: 넓은 화면이면 검사 칸에 그 제안(대화상자 없음)", async () => {
    stubWide();
    render(<FrameworkSection focusProposalId={3} />);
    const shown = await screen.findByRole("region", { name: "제안 목록 — 제안 #3" });
    expect(within(shown).getByText("주간 복기에서 연 제안")).toBeTruthy();
    expect(screen.queryByRole("dialog")).toBeNull();
  });
});

describe("제안 목록 — 다섯 건씩 쪽으로, 왼쪽 묶음은 위쪽에 붙음(2026-12-15 사용자 요청 — 복기 기록과 같은 방식)", () => {
  /** 제안 일곱 건(최근이 위 — #7…#1): 첫 쪽 #7~#3, 둘째 쪽 #2·#1. */
  const SEVEN = [7, 6, 5, 4, 3, 2, 1].map((id) => proposal(id, id === 7 ? "PENDING" : "REJECTED", 2));
  // 대화상자가 열린 동안에는 목록이 낭독에서 빠지므로(aria-hidden) 이름으로 찾지 않고 DOM에서 찾습니다.
  const proposalList = () => document.querySelector('ul[aria-label="제안 목록"]') as HTMLElement;
  const ids = () => [...proposalList().querySelectorAll("button[data-item-key]")].map((button) => button.getAttribute("data-item-key"));
  const pagerOf = (hidden = false) => screen.getByRole("navigation", { name: "제안 목록 쪽", hidden });
  const pageText = (hidden = false) => within(pagerOf(hidden)).getByText(/^\d+\/\d+쪽$/).textContent;

  beforeEach(() => {
    reads["/api/paper/framework/proposals"] = () => Promise.resolve({ available: true, proposals: SEVEN });
  });

  it("넓은 화면: 다섯 건 + '1/2쪽', 개수 줄은 전체 수 — 쪽 단추는 목록 아래 같은 묶음(붙음·화면 높이 한도), 넘기면 고름이 풀린다", async () => {
    stubWide();
    render(<FrameworkSection />);
    await screen.findByRole("list", { name: "제안 목록" });
    expect(ids()).toEqual(["7", "6", "5", "4", "3"]);
    expect(pageText()).toBe("1/2쪽");
    // 개수 줄은 보이는 쪽이 아니라 전체 제안 수.
    const frame = proposalList().closest(".\\@container") as HTMLElement;
    expect(within(frame).getByText("7건")).toBeTruthy();
    const column = proposalList().parentElement as HTMLElement;
    expect(column.hasAttribute("data-master-list")).toBe(true);
    expect(column.contains(pagerOf())).toBe(true);
    expect(column.className.split(/\s+/)).toEqual(
      expect.arrayContaining(["self-start", "@min-[48rem]:sticky", "max-h-[calc(100dvh-5rem-var(--section-strip-h,0px))]"]),
    );
    expect(proposalList().className.split(/\s+/)).toContain("overflow-y-auto");
    expect(screen.getByText(/다섯 건씩 나눠 보이고/)).toBeTruthy();

    act(() => within(proposalList()).getByRole("button", { name: /^#6 / }).click());
    expect(screen.getByRole("region", { name: "제안 목록 — 제안 #6" })).toBeTruthy();
    fireEvent.click(within(pagerOf()).getByRole("button", { name: "다음" }));
    expect(ids()).toEqual(["2", "1"]);
    expect(pageText()).toBe("2/2쪽");
    expect(screen.getByRole("region", { name: "제안 목록 — 고른 줄 없음" })).toBeTruthy();
    expect(screen.queryByRole("article")).toBeNull();
    expect(api.apiPost).not.toHaveBeenCalled();
  });

  it("주간 복기에서 연 제안이 둘째 쪽이면: 넓은 화면은 쪽이 따라가 검사 칸에 그 제안", async () => {
    stubWide();
    render(<FrameworkSection focusProposalId={1} />);
    const shown = await screen.findByRole("region", { name: "제안 목록 — 제안 #1" });
    expect(within(shown).getByText("주간 복기에서 연 제안")).toBeTruthy();
    expect(ids()).toEqual(["2", "1"]);
    expect(pageText()).toBe("2/2쪽");
    expect(document.querySelector('button[data-item-key="1"]')?.getAttribute("aria-current")).toBe("true");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("주간 복기에서 연 제안이 둘째 쪽이면: 좁은 화면은 그 제안의 대화상자를 열고 목록도 그 쪽 — 닫아도 그 쪽 그대로", async () => {
    render(<FrameworkSection focusProposalId={1} />);
    const dialog = await screen.findByRole("dialog", { name: "제안 #1" });
    expect(within(dialog).getByText("주간 복기에서 연 제안")).toBeTruthy();
    expect(ids()).toEqual(["2", "1"]);
    expect(pageText(true)).toBe("2/2쪽");
    fireEvent.keyDown(dialog, { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(ids()).toEqual(["2", "1"]);
    // 닫은 뒤 쪽을 넘겨도 같은 제안의 대화상자가 다시 열리지 않습니다.
    fireEvent.click(within(pagerOf()).getByRole("button", { name: "이전" }));
    expect(ids()).toEqual(["7", "6", "5", "4", "3"]);
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("좁은 화면: 쪽 단추는 쪽만 옮기고 대화상자를 열지 않는다 — 묶음은 붙지 않는다", async () => {
    render(<FrameworkSection />);
    await screen.findByRole("list", { name: "제안 목록" });
    expect((proposalList().parentElement as HTMLElement).getAttribute("class")).toBe("min-w-0");
    fireEvent.click(within(pagerOf()).getByRole("button", { name: "다음" }));
    expect(ids()).toEqual(["2", "1"]);
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("다섯 건 이하면 쪽 단추가 없다", async () => {
    reads["/api/paper/framework/proposals"] = () => Promise.resolve({ available: true, proposals: SEVEN.slice(0, 3) });
    render(<FrameworkSection />);
    await screen.findByRole("list", { name: "제안 목록" });
    expect(ids()).toEqual(["7", "6", "5"]);
    expect(screen.queryByRole("navigation", { name: "제안 목록 쪽" })).toBeNull();
  });
});

describe("프레임 탭 재배치 — 판 이력", () => {
  it("넓은 화면: 판을 고르면 검사 칸에 판·제목·바꾼 내용·출처·만든 시각·토큰 — 새 요청 없음", async () => {
    stubWide();
    render(<FrameworkSection />);
    const history = await screen.findByRole("list", { name: "판 이력" });
    const before = calls().length;
    act(() => within(history).getAllByRole("button")[0].click());
    const shown = screen.getByRole("region", { name: "판 이력 — v2 — 합성 판" });
    const value = (label: string) => within(shown).getByText(label, { selector: "dt" }).parentElement?.querySelector("dd")?.textContent;
    expect(value("판")).toBe("v2 지금 판");
    expect(value("출처")).toBe("제안 #4 승인");
    expect(value("만든 시각")).toBe("2026-11-01 09:00");
    expect(value("렌더링 크기")).toBe("추정 3,600토큰");
    expect(calls().length).toBe(before);
  });
});
