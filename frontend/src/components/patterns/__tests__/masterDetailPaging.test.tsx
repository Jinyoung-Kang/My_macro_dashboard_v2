/**
 * MasterDetail — 쪽 나누기(`pageSize`)와 붙는 왼쪽 묶음(`stickyList`)의 높이 한도·머리로 올리기(2026-12-15 — 모의매매 결정 기록·프레임 제안, 사용자 요청).
 *
 *  - 쪽: 줄은 모두 넘겨받고 보이는 쪽만 그린다 — 개수 줄은 전체 수, 쪽 단추(공용 Pager — '{목록 이름} 쪽')는 목록 아래 같은 왼쪽 묶음. 한 쪽뿐이면 쪽 단추 없음
 *  - 쪽은 닻을 따라간다 — 옆 검사 칸 배치는 고른 줄(부르는 쪽이 바꾼 고름·다시 읽기로 밀린 줄 포함), 대화상자 배치는 열린 대화상자의 줄(revealSelectedInDialog 포함).
 *    닻이 사라져도(Esc·대화상자 닫기) 보이던 쪽 그대로
 *  - 쪽 단추는 쪽만 옮기고 고름을 푼다(onSelectedKeyChange(null) — 첫 줄을 저절로 고르지 않음). 대화상자 배치에서는 고름을 건드리지 않고 대화상자도 열지 않는다
 *  - 줄 키(j/k·End)는 보이는 쪽 안에서
 *  - 붙는 묶음: 옆 검사 칸 배치에서만 높이 한도(창 − 5rem − 목차 줄) 안의 세로 flex, 목록(ul)이 그 안에서 스크롤(overscroll-contain 없음), 격자에 위쪽 여백
 *  - 붙어 있는 동안 줄을 고르거나 쪽을 넘기면 격자를 머리로(scrollIntoView block:start — 개수 줄 아래, 묶음이 붙어 있던 그 자리) — 제자리면 그대로
 *  - 둘 다 주지 않으면 DOM이 그대로(왼쪽 묶음·쪽 단추 없음)
 * jsdom은 배치를 계산하지 않아 붙음·넘침은 클래스와 getBoundingClientRect 대역으로만 봅니다(실제 스크롤은 QA 스택 브라우저 확인 — 작업대 진행 기록).
 */
import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

import { MasterDetail, scrollStuckListToHead } from "../MasterDetail";

type Row = { id: string; name: string };

const rowsOf = (count: number, from = 1): Row[] => Array.from({ length: count }, (_, index) => ({ id: `r${from + index}`, name: `줄 ${from + index}` }));
const SEVEN = rowsOf(7);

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

type Props = Partial<Parameters<typeof MasterDetail<Row>>[0]>;

function view(props: Props = {}) {
  return (
    <MasterDetail<Row>
      label="기록"
      items={SEVEN}
      itemKey={(row) => row.id}
      itemLabel={(row) => row.name}
      renderItem={(row) => <span>{row.name}</span>}
      renderDetail={(row) => <p>{`${row.name} 상세`}</p>}
      pageSize={5}
      {...props}
    />
  );
}

const list = () => screen.getByRole("list", { name: "기록" });
const names = () => within(list()).getAllByRole("button").map((button) => button.textContent);
const pager = () => screen.getByRole("navigation", { name: "기록 쪽" });
const pageText = () => within(pager()).getByText(/^\d+\/\d+쪽$/).textContent;
/** 대화상자가 열린 동안(나머지 화면이 낭독에서 빠짐)의 쪽 글. */
const pageTextBehindDialog = () =>
  within(screen.getByRole("navigation", { name: "기록 쪽", hidden: true })).getByText(/^\d+\/\d+쪽$/).textContent;
const turn = (name: string) => fireEvent.click(within(pager()).getByRole("button", { name }));

describe("MasterDetail — 쪽 나누기(pageSize)", () => {
  it("보이는 쪽의 줄만 그리고 개수 줄은 전체 수 — 쪽 단추는 목록 아래 같은 왼쪽 묶음, 한 쪽뿐이면 쪽 단추가 없다", () => {
    const { rerender } = render(view({ count: true }));
    expect(names()).toEqual(["줄 1", "줄 2", "줄 3", "줄 4", "줄 5"]);
    expect(screen.getByText("7건")).toBeTruthy();
    expect(pageText()).toBe("1/2쪽");
    const column = list().parentElement as HTMLElement;
    expect(column.hasAttribute("data-master-list")).toBe(true);
    expect(column.contains(pager())).toBe(true);
    expect(list().compareDocumentPosition(pager()) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    // Tab 정지점은 보이는 쪽의 첫 줄 하나.
    expect(within(list()).getAllByRole("button").map((button) => button.tabIndex)).toEqual([0, -1, -1, -1, -1]);

    rerender(view({ count: true, items: rowsOf(5) }));
    expect(names()).toHaveLength(5);
    expect(screen.queryByRole("navigation", { name: "기록 쪽" })).toBeNull();
  });

  it("읽는 중·오류 자리표시와 빈 목록에는 쪽 단추가 없다", () => {
    const { rerender } = render(view({ placeholder: <p>읽는 중</p> }));
    expect(screen.queryByRole("navigation", { name: "기록 쪽" })).toBeNull();
    rerender(view({ items: [] }));
    expect(screen.queryByRole("navigation", { name: "기록 쪽" })).toBeNull();
    expect(screen.getByText("표시할 항목이 없습니다.")).toBeTruthy();
  });

  it("대화상자 배치: 쪽 단추는 쪽만 옮긴다 — 고름을 건드리지 않고 대화상자도 열지 않으며, 줄을 누르면 그 줄의 대화상자", async () => {
    const onSelectedKeyChange = vi.fn();
    render(view({ onSelectedKeyChange }));
    turn("다음");
    expect(names()).toEqual(["줄 6", "줄 7"]);
    expect(pageText()).toBe("2/2쪽");
    expect(onSelectedKeyChange).not.toHaveBeenCalled();
    expect(screen.queryByRole("dialog")).toBeNull();

    fireEvent.click(within(list()).getByRole("button", { name: "줄 7" }));
    expect(await screen.findByRole("dialog", { name: "줄 7" })).toBeTruthy();
    // 닫아도 보이던 쪽 그대로입니다(여는 줄이 남아 포커스가 돌아갈 곳이 있음).
    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(pageText()).toBe("2/2쪽");
    // 닫은 뒤에는 닻이 없어 쪽 단추가 다시 쪽을 옮깁니다(닫힌 대화상자의 줄이 쪽을 붙잡지 않고, 대화상자가 다시 열리지도 않음).
    turn("이전");
    expect(names()).toEqual(["줄 1", "줄 2", "줄 3", "줄 4", "줄 5"]);
    expect(pageText()).toBe("1/2쪽");
    expect(screen.queryByRole("dialog")).toBeNull();
  });

  it("옆 검사 칸 배치: 쪽 단추는 고름을 풀고(onSelectedKeyChange(null) — 안내 글) 첫 줄을 저절로 고르지 않는다, Esc로 풀어도 보이던 쪽 그대로", () => {
    stubWide();
    const onSelectedKeyChange = vi.fn();
    render(view({ onSelectedKeyChange }));
    fireEvent.click(within(list()).getByRole("button", { name: "줄 2" }));
    expect(screen.getByRole("region", { name: "기록 — 줄 2" })).toBeTruthy();
    expect(onSelectedKeyChange).toHaveBeenLastCalledWith("r2");

    turn("다음");
    expect(names()).toEqual(["줄 6", "줄 7"]);
    expect(onSelectedKeyChange).toHaveBeenLastCalledWith(null);
    expect(screen.getByRole("region", { name: "기록 — 고른 줄 없음" })).toBeTruthy();
    expect(within(list()).getAllByRole("button").some((button) => button.getAttribute("aria-current") === "true")).toBe(false);

    // 고른 줄이 없을 때 쪽을 넘기면 고름 알림이 다시 나가지 않습니다.
    const calls = onSelectedKeyChange.mock.calls.length;
    turn("이전");
    expect(pageText()).toBe("1/2쪽");
    expect(onSelectedKeyChange.mock.calls.length).toBe(calls);

    turn("다음");
    fireEvent.click(within(list()).getByRole("button", { name: "줄 7" }));
    fireEvent.keyDown(within(list()).getByRole("button", { name: "줄 7" }), { key: "Escape" });
    expect(screen.getByRole("region", { name: "기록 — 고른 줄 없음" })).toBeTruthy();
    expect(pageText()).toBe("2/2쪽");
  });

  it("옆 검사 칸 배치: 쪽이 고른 줄을 따라간다 — 부르는 쪽이 바꾼 고름, 다시 읽기로 다음 쪽으로 밀린 줄(읽던 검사 내용이 빠지지 않음)", () => {
    stubWide();
    const { rerender } = render(view({ selectedKey: "r6" }));
    expect(names()).toEqual(["줄 6", "줄 7"]);
    expect(screen.getByText("줄 6 상세")).toBeTruthy();

    rerender(view({ selectedKey: "r2" }));
    expect(pageText()).toBe("1/2쪽");
    expect(within(list()).getByRole("button", { name: "줄 2" }).getAttribute("aria-current")).toBe("true");

    // 새 줄 넷이 위에 생겨 줄 2가 여섯째(둘째 쪽)로 밀림 — 쪽이 따라가 검사 칸은 줄 2 그대로.
    rerender(view({ selectedKey: "r2", items: [...rowsOf(4, 101), ...SEVEN] }));
    expect(pageText()).toBe("2/3쪽");
    expect(within(list()).getByRole("button", { name: "줄 2" }).getAttribute("aria-current")).toBe("true");
    expect(screen.getByText("줄 2 상세")).toBeTruthy();
  });

  it("대화상자 배치: revealSelectedInDialog의 고름이 다른 쪽이어도 그 줄의 대화상자를 열고 쪽이 따라가며, 열린 대화상자의 줄이 밀려도 닫히지 않는다", async () => {
    const { rerender } = render(view({ selectedKey: null, revealSelectedInDialog: true }));
    rerender(view({ selectedKey: "r7", revealSelectedInDialog: true }));
    expect(await screen.findByRole("dialog", { name: "줄 7" })).toBeTruthy();
    expect(pageTextBehindDialog()).toBe("2/2쪽");
    expect(document.querySelector('button[data-item-key="r7"]')?.getAttribute("aria-expanded")).toBe("true");

    // 새 줄 넷 — 줄 7이 열한째(셋째 쪽)로 밀려도 대화상자는 그대로입니다.
    rerender(view({ selectedKey: "r7", revealSelectedInDialog: true, items: [...rowsOf(4, 101), ...SEVEN] }));
    expect(screen.getByRole("dialog", { name: "줄 7" })).toBeTruthy();
    expect(pageTextBehindDialog()).toBe("3/3쪽");

    fireEvent.keyDown(screen.getByRole("dialog"), { key: "Escape" });
    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(pageText()).toBe("3/3쪽");
  });

  it("줄 키는 보이는 쪽 안에서 — End는 그 쪽의 마지막 줄, 그 줄에서 j는 그대로", () => {
    stubWide();
    render(view());
    const first = within(list()).getByRole("button", { name: "줄 1" });
    first.focus();
    fireEvent.keyDown(first, { key: "End" });
    expect(document.activeElement?.textContent).toBe("줄 5");
    fireEvent.keyDown(document.activeElement as HTMLElement, { key: "j" });
    expect(document.activeElement?.textContent).toBe("줄 5");
    expect(pageText()).toBe("1/2쪽");
  });

  it("줄이 줄어 쥔 쪽이 범위를 넘으면 마지막 쪽", () => {
    const { rerender } = render(view());
    turn("다음");
    expect(pageText()).toBe("2/2쪽");
    rerender(view({ items: rowsOf(3) }));
    expect(names()).toEqual(["줄 1", "줄 2", "줄 3"]);
    expect(screen.queryByRole("navigation", { name: "기록 쪽" })).toBeNull();
  });
});

describe("MasterDetail — 붙는 왼쪽 묶음(stickyList)의 높이 한도", () => {
  it("옆 검사 칸 배치: 묶음은 붙고(self-start·sticky) 창 높이 한도 안의 세로 flex, 목록이 그 안에서 스크롤(overscroll-contain 없음) — 격자에 위쪽 여백", () => {
    stubWide();
    const { container } = render(view({ stickyList: true, inspectorWidth: "wide", count: true }));
    const column = list().parentElement as HTMLElement;
    expect(column.className.split(/\s+/)).toEqual(
      expect.arrayContaining([
        "self-start", "@min-[48rem]:sticky", "@min-[48rem]:top-[calc(var(--section-strip-h,0px)+1rem)]",
        "flex", "flex-col", "max-h-[calc(100dvh-5rem-var(--section-strip-h,0px))]",
      ]),
    );
    expect(list().className.split(/\s+/)).toEqual(expect.arrayContaining(["min-h-0", "overflow-y-auto", "-m-1", "p-1"]));
    expect(list().className).not.toContain("overscroll");
    // 올리는 자리는 개수 줄 아래의 격자(틀이 아님) — 위쪽 여백은 16px, 목차 줄 높이는 스크롤 상자의 scroll-padding-top이 따로 더합니다(globals.css).
    const grid = column.parentElement as HTMLElement;
    expect(grid.className.split(/\s+/)).toEqual(expect.arrayContaining(["grid", "scroll-mt-4"]));
    expect(grid.className).not.toMatch(/\s{2,}/);
    expect((container.firstElementChild as HTMLElement).getAttribute("class")).toBe("@container min-w-0");
    expect(grid.previousElementSibling?.textContent).toBe("7건");
    // 쪽 단추는 스크롤하는 목록 밖(묶음 안) — 목록을 굴려도 남습니다.
    expect(list().contains(pager())).toBe(false);
    expect(column.contains(pager())).toBe(true);
  });

  it("대화상자 배치: 묶음은 붙지 않고 높이 한도·안쪽 스크롤·격자의 위쪽 여백도 없다", () => {
    render(view({ stickyList: true, inspectorWidth: "wide" }));
    const column = list().parentElement as HTMLElement;
    expect(column.getAttribute("class")).toBe("min-w-0");
    expect(list().getAttribute("class")).toBe("flex min-w-0 flex-col");
    expect((column.parentElement as HTMLElement).getAttribute("class")).toBe("grid min-w-0 gap-3");
  });

  it("둘 다 주지 않으면 왼쪽 묶음·쪽 단추가 없고 목록은 격자에 바로 — 목록·틀 클래스 글이 그대로", () => {
    stubWide();
    const { container } = render(view({ pageSize: undefined }));
    expect(container.querySelector("[data-master-list]")).toBeNull();
    expect(screen.queryByRole("navigation")).toBeNull();
    expect(names()).toHaveLength(7);
    expect(list().getAttribute("class")).toBe("flex min-w-0 flex-col");
    expect((container.firstElementChild as HTMLElement).getAttribute("class")).toBe("@container min-w-0");
    expect((list().parentElement as HTMLElement).className.split(/\s+/)).toContain("grid");
  });
});

/** 묶음이 격자 위보다 `stuckBy`px 아래(붙어 있음)인 것처럼 — 왼쪽 묶음만 top을 내리고 나머지는 0. */
function stubStuck(stuckBy: number) {
  vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
    const top = this.hasAttribute("data-master-list") ? stuckBy : 0;
    return { top, bottom: top, left: 0, right: 0, width: 0, height: 0, x: 0, y: top, toJSON: () => ({}) } as DOMRect;
  });
}

describe("MasterDetail — 붙어 있는 동안 고르거나 쪽을 넘기면 틀을 머리로", () => {
  it("scrollStuckListToHead: 묶음이 격자 위보다 아래면 격자를 block:start로 올리고, 제자리면 그대로 — 묶음이 없으면 아무 일도 없다", () => {
    stubWide();
    const { container } = render(view({ stickyList: true, count: true }));
    const frame = container.firstElementChild as HTMLElement;
    const scrolled = vi.fn();
    const grid = (frame.querySelector("[data-master-list]") as HTMLElement).parentElement as HTMLElement;
    grid.scrollIntoView = scrolled;
    // 틀(개수 줄 포함)은 올리지 않습니다.
    frame.scrollIntoView = () => {
      throw new Error("틀을 올리면 안 됩니다");
    };

    stubStuck(0);
    scrollStuckListToHead(frame);
    expect(scrolled).not.toHaveBeenCalled();

    stubStuck(640);
    scrollStuckListToHead(frame);
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(scrolled).toHaveBeenCalledWith({ block: "start" });
    // 틀을 감싼 요소를 넘겨도(복기 기록) 그 안의 격자를 올립니다.
    const wrapper = frame.parentElement as HTMLElement;
    scrollStuckListToHead(wrapper);
    expect(scrolled).toHaveBeenCalledTimes(2);

    const bare = document.createElement("div");
    bare.scrollIntoView = scrolled;
    scrollStuckListToHead(bare);
    scrollStuckListToHead(null);
    expect(scrolled).toHaveBeenCalledTimes(2);
  });

  it("붙어 있을 때 다른 줄을 고르거나 쪽을 넘기면 격자를 올린다 — 붙지 않는 목록(stickyList 없음)은 올리지 않는다", () => {
    stubWide();
    const scrolled = vi.fn();
    Element.prototype.scrollIntoView = scrolled;
    stubStuck(640);
    const { unmount } = render(view({ stickyList: true }));
    act(() => within(list()).getByRole("button", { name: "줄 3" }).click());
    expect(scrolled).toHaveBeenCalledTimes(1);
    turn("다음");
    // 쪽 넘김 한 번 + 그 안에서 고름을 푸는 한 번(같은 자리로 — 두 번째는 실제 화면에서 이미 머리라 움직이지 않음).
    expect(scrolled.mock.calls.length).toBeGreaterThanOrEqual(2);
    expect(scrolled.mock.contexts.every((element) => (element as Element).className.split(/\s+/).includes("grid"))).toBe(true);
    unmount();

    scrolled.mockClear();
    render(view());
    act(() => within(list()).getByRole("button", { name: "줄 3" }).click());
    turn("다음");
    expect(scrolled).not.toHaveBeenCalled();
    Reflect.deleteProperty(Element.prototype, "scrollIntoView");
  });
});
