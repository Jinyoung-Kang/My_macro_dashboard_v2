/**
 * MasterDetail — 붙는 왼쪽 묶음(`stickyList`)에서 묶음이 붙지 않은 채 격자가 붙는 선 위로 지나가 있을 때 줄을 고르는 경우(QA-1052). 줄은 합성입니다.
 *
 * 격자를 머리로 올리는 조건은 '묶음이 붙어 있음'(묶음의 위가 격자의 위보다 아래) 하나였습니다. 고른 줄이 없거나 고른 줄의 검사 내용이 묶음보다 짧으면 격자
 * 높이가 묶음 높이와 같아 묶음이 붙을 자리가 없고, 그래서 화면을 내려 격자가 붙는 선(스크롤 상자 위 + 묶음의 sticky top — 상단바 아래 16px, 목차 가로 줄이
 * 보이면 그 줄 아래 16px) 위로 지나가 있어도 조건이 늘 거짓이었습니다. 그 자리에서 보이는 줄을 고르면 검사 칸이 격자의 머리(화면 위 밖)부터 그려져 긴 내용이
 * 중간부터 보였습니다 — QA 스택 1440×800에서 메모 −157px(격자 −170px, 선 64px), 프레임 제안 −137px(격자 −150px, 선 95px — 목차 줄 31px), 결정 기록 Claude
 * 계좌는 상단바(48px) 밑 14px(격자 1px). 운영 1920×1000 메모는 −217px.
 *
 * jsdom은 배치를 계산하지 않아 선·붙음은 대역으로 봅니다: 스크롤 상자(<main style="overflow-y:auto">)와 묶음·격자의 getBoundingClientRect, 묶음의
 * position·top은 인라인 스타일(실제 화면은 클래스 — @min-[48rem]:sticky @min-[48rem]:top-[calc(var(--section-strip-h,0px)+1rem)]). 실제 스크롤은 QA 스택
 * 브라우저에서 쟀습니다(작업대 진행 기록).
 *
 * 그대로여야 하는 것(지킴 시험): 격자가 선 아래면(맨 위·조금만 내림) 그대로, 묶음이 붙는 배치가 아니면(대화상자 배치 — position이 sticky가 아님) 그대로,
 * 쪽 넘김은 묶음이 붙어 있을 때만(고른 줄이 없는 쪽 넘김은 검사 칸에 새로 보일 것이 없고, 올리면 쪽 단추가 누른 자리에서 달아남), 부르는 쪽이 직접 부르는
 * 길(복기 기록의 쪽 단추 — 둘째 인자 없음)도 묶음이 붙어 있을 때만.
 */
import { cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { WIDE_SHELL_MEDIA } from "@/lib/shellCommands";

import { MasterDetail, scrollStuckListToHead } from "../MasterDetail";

type Row = { id: string; name: string };
const SEVEN: Row[] = Array.from({ length: 7 }, (_, index) => ({ id: `r${index + 1}`, name: `줄 ${index + 1}` }));

/** 상단바 높이 — 스크롤 상자(main)의 위. */
const MAIN_TOP = 48;

const newScrollSpy = () => vi.fn<(arg?: boolean | ScrollIntoViewOptions) => void>();
let scrolled = newScrollSpy();

beforeEach(() => {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
  scrolled = newScrollSpy();
  Element.prototype.scrollIntoView = scrolled;
});

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  Reflect.deleteProperty(Element.prototype, "scrollIntoView");
});

/** 스크롤 상자 안에 그립니다 — `sticky`면 묶음에 붙는 배치의 스타일(top은 `stickyTop`)을 줍니다. */
function mount({ sticky = true, stickyTop = "16px" }: { sticky?: boolean; stickyTop?: string } = {}) {
  const view = render(
    <main style={{ overflowY: "auto" }}>
      <MasterDetail<Row>
        label="기록"
        items={SEVEN}
        itemKey={(row) => row.id}
        itemLabel={(row) => row.name}
        renderItem={(row) => <span>{row.name}</span>}
        renderDetail={(row) => <p>{`${row.name} 상세`}</p>}
        pageSize={5}
        stickyList
      />
    </main>,
  );
  const pane = view.container.querySelector("[data-master-list]") as HTMLElement;
  if (sticky) {
    pane.style.position = "sticky";
    pane.style.top = stickyTop;
  }
  return { pane, grid: pane.parentElement as HTMLElement, frame: (pane.parentElement as HTMLElement).parentElement as HTMLElement };
}

/** 스크롤 상자는 상단바 아래, 격자는 `gridTop`, 묶음은 `paneTop`(같으면 붙지 않음)에 있는 것처럼. */
function stubTops(gridTop: number, paneTop = gridTop) {
  vi.spyOn(Element.prototype, "getBoundingClientRect").mockImplementation(function (this: Element) {
    const top = this.tagName === "MAIN" ? MAIN_TOP : this.hasAttribute("data-master-list") ? paneTop : this.querySelector(":scope > [data-master-list]") ? gridTop : 0;
    return { top, bottom: top, left: 0, right: 0, width: 0, height: 0, x: 0, y: top, toJSON: () => ({}) } as DOMRect;
  });
}

const list = () => screen.getByRole("list", { name: "기록" });
const pick = (name: string) => fireEvent.click(within(list()).getByRole("button", { name }));

describe("QA-1052 — 묶음이 붙지 않은 채 격자가 붙는 선 위로 지나가 있을 때 줄을 고르면 격자를 머리로", () => {
  it.fails("고른 줄 없이 화면을 내린 채(격자 −170px, 선 64px) 보이는 줄을 고르면 격자를 block:start로 올린다", () => {
    const { grid } = mount();
    stubTops(-170);
    pick("줄 5");
    expect(screen.getByRole("region", { name: "기록 — 줄 5" })).toBeTruthy();
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(scrolled.mock.contexts[0]).toBe(grid);
    expect(scrolled).toHaveBeenCalledWith({ block: "start" });
  });

  it.fails("짧은 검사 내용의 줄을 고른 채(격자 높이 = 묶음 높이라 붙지 않음) 내린 뒤 다른 줄을 골라도 올린다", () => {
    const { grid } = mount();
    stubTops(400);
    pick("줄 1");
    expect(scrolled).not.toHaveBeenCalled();
    stubTops(-170);
    pick("줄 4");
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(scrolled.mock.contexts[0]).toBe(grid);
  });

  it.fails("목차 가로 줄이 보이는 화면은 선이 그 줄 아래 16px(묶음의 top 47px → 95px) — 격자 80px는 선 위", () => {
    mount({ stickyTop: "47px" });
    stubTops(80);
    pick("줄 2");
    expect(scrolled).toHaveBeenCalledTimes(1);
  });

  it.fails("j·k로 옮긴 고름도 같은 길 — 격자가 선 위면 올린다", () => {
    mount();
    stubTops(-40);
    const first = within(list()).getByRole("button", { name: "줄 1" });
    first.focus();
    fireEvent.keyDown(first, { key: "j" });
    expect(screen.getByRole("region", { name: "기록 — 줄 2" })).toBeTruthy();
    expect(scrolled).toHaveBeenCalledTimes(1);
  });
});

describe("QA-1052 — 그대로여야 하는 것", () => {
  it("격자가 선 아래면(맨 위 400px·조금 내린 300px·선 바로 그 자리 64px) 고를 때 스크롤하지 않는다", () => {
    mount();
    stubTops(400);
    pick("줄 5");
    stubTops(300);
    pick("줄 4");
    stubTops(MAIN_TOP + 16);
    pick("줄 3");
    expect(screen.getByRole("region", { name: "기록 — 줄 3" })).toBeTruthy();
    expect(scrolled).not.toHaveBeenCalled();
  });

  it("목차 가로 줄이 보이는 화면에서 격자가 그 선(95px) 아래 100px이면 그대로", () => {
    mount({ stickyTop: "47px" });
    stubTops(100);
    pick("줄 2");
    expect(scrolled).not.toHaveBeenCalled();
  });

  it("묶음이 붙는 배치가 아니면(position이 sticky가 아님) 격자가 위로 지나가 있어도 그대로", () => {
    mount({ sticky: false });
    stubTops(-170);
    pick("줄 5");
    expect(scrolled).not.toHaveBeenCalled();
  });

  it("고른 줄 없이 내린 채 쪽을 넘기면 스크롤하지 않는다 — 쪽 단추가 누른 자리에 그대로", () => {
    mount();
    stubTops(-170);
    fireEvent.click(within(screen.getByRole("navigation", { name: "기록 쪽" })).getByRole("button", { name: "다음" }));
    expect(within(list()).getAllByRole("button").map((button) => button.textContent)).toEqual(["줄 6", "줄 7"]);
    expect(scrolled).not.toHaveBeenCalled();
  });

  it("부르는 쪽이 직접 부르는 길(둘째 인자 없음 — 복기 기록의 쪽 단추)은 묶음이 붙어 있을 때만 올린다", () => {
    const { frame, grid } = mount();
    stubTops(-170);
    scrollStuckListToHead(frame);
    expect(scrolled).not.toHaveBeenCalled();
    stubTops(-170, MAIN_TOP + 16);
    scrollStuckListToHead(frame);
    expect(scrolled).toHaveBeenCalledTimes(1);
    expect(scrolled.mock.contexts[0]).toBe(grid);
  });

  it("묶음이 붙어 있으면(격자 −1,100px, 묶음 64px) 줄 고르기·쪽 넘김 모두 예전처럼 올린다", () => {
    mount();
    stubTops(-1100, MAIN_TOP + 16);
    pick("줄 3");
    expect(scrolled).toHaveBeenCalledTimes(1);
    fireEvent.click(within(screen.getByRole("navigation", { name: "기록 쪽" })).getByRole("button", { name: "다음" }));
    expect(scrolled.mock.calls.length).toBeGreaterThanOrEqual(2);
  });
});
