/**
 * 모의매매 메모 — 메모 목록을 다섯 건씩 쪽으로 나누고 넓은 검사 칸 옆에서 왼쪽 묶음을 위쪽에 붙임(2026-12-16 사용자 결정 — 결정 기록·프레임 제안 목록과 같은 방식).
 *
 * 예전에는 모든 메모가 한 목록이고 검사 칸이 15rem(본문 폭 214px)이었습니다 — 운영에서 10,158자 방법론 메모의 검사 칸이 15,280px이라 스크롤을 따라 붙지 못했고,
 * 목록 아래쪽 줄의 긴 메모를 고르면 머리가 화면 위 2,136px 밖이었습니다(잰 값은 작업대 진행 기록).
 *
 *  - 다섯 건씩: 쪽 단추('메모 쪽')는 목록 아래 같은 왼쪽 묶음, 넓은 배치에서 그 묶음이 붙고 화면 높이 한도 안에서 목록만 스크롤
 *  - 쪽을 넘기면 고름이 풀리고(안내 글) 첫 줄을 저절로 고르지 않음
 *  - 좁은 배치(대화상자): 쪽 단추는 쪽만 옮기고 대화상자를 열지 않음, 묶음은 붙지 않음
 *  - 보관으로 줄이 빠져도 보던 쪽 그대로, 다섯 건 이하면 쪽 단추 없음
 * jsdom은 배치를 계산하지 않아 붙음·넘침은 클래스로만 봅니다(실제 스크롤은 QA 스택 브라우저 확인). 값은 모두 합성 값입니다.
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

import { NotesSection } from "@/components/screens/paper/NotesSection";
import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

const note = (id: number) => ({
  id, kind: "INSIGHT", asOfDate: "2026-12-10", expiresOn: null, title: `합성 방법론 메모 ${id}`, body: `합성 본문 ${id}`,
  archived: false, active: true, createdAtKst: "2026-12-10 21:10 KST",
});
/** 서버가 주는 차례(최근 것부터) — 일곱 건. */
const SEVEN = [907, 906, 905, 904, 903, 902, 901].map(note);

/** 지금 서버에 있는 메모 — 보관하면 그 줄을 뺍니다. */
let stored = SEVEN;

function stubWide() {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
}

const list = () => screen.getByRole("list", { name: "메모" });
/** 보이는 줄의 메모 번호 — 줄 키는 '차례-번호'(lib/paper noteRows)라 번호만 떼어 봅니다. */
const keys = () => [...list().querySelectorAll("button[data-item-key]")].map((button) => (button.getAttribute("data-item-key") ?? "").replace(/^\d+-/, ""));
const pager = () => screen.getByRole("navigation", { name: "메모 쪽" });
const pageText = () => within(pager()).getByText(/^\d+\/\d+쪽$/).textContent;
const turn = (name: string) => fireEvent.click(within(pager()).getByRole("button", { name }));
const row = (id: number) => list().querySelector(`button[data-item-key$="-${id}"]`) as HTMLButtonElement;

beforeEach(() => {
  stored = SEVEN;
  api.apiDelete.mockReset();
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => {
    if (path.startsWith("/api/paper/notes")) return Promise.resolve({ available: true, referenceDate: "2026-12-10", notes: stored });
    if (path.startsWith("/api/paper/settings")) return Promise.resolve({ available: true, version: 2, body: {}, defaults: {}, keys: [] });
    return new Promise(() => {});
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("메모 목록 — 다섯 건씩 쪽으로, 넓은 검사 칸 옆에서 왼쪽 묶음은 위쪽에 붙음", () => {
  it("넓은 화면: 일곱 건이면 다섯 건 + '1/2쪽' — 쪽 단추는 목록 아래 같은 묶음(붙음·화면 높이 한도), 격자는 48rem부터 넓은 검사 칸", async () => {
    stubWide();
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });

    expect(keys()).toEqual(["907", "906", "905", "904", "903"]);
    expect(pageText()).toBe("1/2쪽");
    const column = list().parentElement as HTMLElement;
    expect(column.hasAttribute("data-master-list")).toBe(true);
    expect(column.contains(pager())).toBe(true);
    expect(list().compareDocumentPosition(pager()) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(column.className.split(/\s+/)).toEqual(
      expect.arrayContaining(["self-start", "@min-[48rem]:sticky", "max-h-[calc(100dvh-5rem-var(--section-strip-h,0px))]"]),
    );
    expect(list().className.split(/\s+/)).toContain("overflow-y-auto");
    // 넓은 검사 칸 — 왼쪽 목록 16~22rem + 나머지 폭(예전 15rem 검사 칸이 아님).
    expect((column.parentElement as HTMLElement).className.split(/\s+/)).toContain("@min-[48rem]:grid-cols-[minmax(16rem,22rem)_minmax(0,1fr)]");
    // 쪽 단추는 검사 칸 안이 아니고, 열 때 고른 메모는 없습니다.
    const inspector = screen.getByRole("region", { name: "메모 — 고른 줄 없음" });
    expect(inspector.contains(pager())).toBe(false);
    expect(within(inspector).getByText(/메모를 고르면 이 칸에/)).toBeTruthy();
  });

  it("넓은 화면: 쪽을 넘기면 고름이 풀려 안내 글 — 첫 줄을 저절로 고르지 않고, 돌아와도 앞서 고른 메모를 되살리지 않는다", async () => {
    stubWide();
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });

    fireEvent.click(row(906));
    await screen.findByRole("region", { name: "메모 — #906 합성 방법론 메모 906" });

    turn("다음");
    expect(keys()).toEqual(["902", "901"]);
    expect(pageText()).toBe("2/2쪽");
    expect(within(screen.getByRole("region", { name: "메모 — 고른 줄 없음" })).getByText(/메모를 고르면 이 칸에/)).toBeTruthy();

    fireEvent.click(row(901));
    const inspector = await screen.findByRole("region", { name: "메모 — #901 합성 방법론 메모 901" });
    expect(within(inspector).getByText("합성 본문 901")).toBeTruthy();
    expect(pageText()).toBe("2/2쪽");

    turn("이전");
    expect(keys()).toEqual(["907", "906", "905", "904", "903"]);
    expect(screen.getByRole("region", { name: "메모 — 고른 줄 없음" })).toBeTruthy();
  });

  it("넓은 화면: 둘째 쪽의 메모를 보관하면 줄이 빠지고 보던 쪽 그대로다", async () => {
    stubWide();
    api.apiDelete.mockImplementation((path: string) => {
      stored = stored.filter((item) => `/api/paper/notes/${item.id}` !== path);
      return Promise.resolve({ ok: true });
    });
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });
    turn("다음");
    fireEvent.click(row(902));
    const inspector = await screen.findByRole("region", { name: "메모 — #902 합성 방법론 메모 902" });
    fireEvent.click(within(inspector).getByRole("button", { name: "보관 #902" }));
    await act(async () => {
      fireEvent.click(within(inspector).getByRole("button", { name: "보관 확인" }));
    });
    expect(api.apiDelete).toHaveBeenCalledWith("/api/paper/notes/902");

    await waitFor(() => expect(keys()).toEqual(["901"]));
    expect(pageText()).toBe("2/2쪽");
  });

  it("좁은 화면: 쪽 단추는 쪽만 옮기고 대화상자를 열지 않는다 — 줄을 누르면 그 메모의 대화상자, 묶음은 붙지 않는다", async () => {
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });
    expect(keys()).toHaveLength(5);
    expect((list().parentElement as HTMLElement).getAttribute("class")).toBe("min-w-0");

    turn("다음");
    expect(keys()).toEqual(["902", "901"]);
    expect(screen.queryByRole("dialog")).toBeNull();

    fireEvent.click(row(902));
    const dialog = await screen.findByRole("dialog", { name: "#902 합성 방법론 메모 902" });
    expect(within(dialog).getByText("합성 본문 902")).toBeTruthy();

    // 닫은 뒤에도 쪽 단추가 쪽을 옮깁니다 — 닫힌 메모가 쪽을 붙잡지 않고 대화상자가 다시 열리지 않습니다.
    fireEvent.keyDown(dialog, { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(pageText()).toBe("2/2쪽");
    turn("이전");
    expect(keys()).toEqual(["907", "906", "905", "904", "903"]);
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("다섯 건 이하면 쪽 단추가 없다", async () => {
    stored = SEVEN.slice(0, 5);
    stubWide();
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });
    expect(keys()).toHaveLength(5);
    expect(screen.queryByRole("navigation", { name: "메모 쪽" })).toBeNull();
  });
});
