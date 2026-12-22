/**
 * 계좌 카드(ADR 0060) — 단추 다섯, 네 상태, 모르는 값은 '—', 다시 누르면 새로 읽음, 앞 카드의 값이 다른 카드의 값으로 보이지 않음, 화면을 떠나면
 * 사라지고 답 메모리에 없음. 값은 모두 지어낸 것입니다.
 */
import { act, cleanup, fireEvent, render, renderHook, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { clearAsk, useAsk } from "@/hooks/useAsk";
import { askAccountCard, askStatusOn } from "@/lib/__tests__/askFixtures";
import { ASK_ACCOUNT_TOPICS } from "@/lib/ask";
import type { AskAccountCard } from "@/lib/types";

import { AccountCards, AccountCardView } from "../AccountCards";
import { AskScreen } from "../AskScreen";

let paths: string[];
let reply: () => Promise<Response>;
const json = (body: unknown, code = 200) => new Response(JSON.stringify(body), { status: code, headers: { "Content-Type": "application/json" } });
const settle = () => act(async () => {});
const press = async (name: string) => {
  fireEvent.click(screen.getByRole("button", { name }));
  await settle();
};

beforeEach(() => {
  clearAsk();
  paths = [];
  reply = async () => json(askAccountCard());
  vi.stubGlobal("fetch", vi.fn(async (url: string) => {
    const { pathname, search } = new URL(url);
    if (pathname === "/api/ask/status") return json(askStatusOn());
    paths.push(pathname + search);
    return reply();
  }));
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("단추", () => {
  it("누르기 전에는 읽지 않고, 단추마다 그 주제의 카드를 읽는다", async () => {
    render(<AccountCards />);
    await settle();
    expect(paths).toEqual([]);
    for (const { label } of ASK_ACCOUNT_TOPICS) await press(label);
    expect(paths).toEqual([
      "/api/ask/account?topic=REAL_STATUS",
      "/api/ask/account?topic=REAL_ORDERS",
      "/api/ask/account?topic=REAL_VALUATION",
      "/api/ask/account?topic=ISA_PENDING",
      "/api/ask/account?topic=ISA_BALANCE",
    ]);
  });

  it("다시 누르면 새로 읽는다", async () => {
    render(<AccountCards />);
    await press("ISA 잔고");
    await press("ISA 잔고");
    expect(paths).toHaveLength(2);
  });

  it("읽는 동안과 실패하면 앞 카드를 보이지 않고, 실패는 오류로 보인다", async () => {
    render(<AccountCards />);
    await press("ISA 잔고");
    expect(screen.getByText("1,000,000원")).toBeTruthy();

    let fail!: (response: Response) => void;
    reply = () => new Promise((resolve) => { fail = resolve; });
    await press("실제 주문");
    expect(screen.queryByText("1,000,000원")).toBeNull();
    expect(screen.getByText("계좌 카드를 읽는 중…")).toBeTruthy();

    fail(json({ message: "가짜 실패" }, 500));
    await settle();
    expect(screen.queryByText("1,000,000원")).toBeNull();
    expect(within(screen.getByRole("alert")).getByText("가짜 실패")).toBeTruthy();
  });
});

describe("카드", () => {
  it("OK — 값·표·메모·기준·읽은 시각(KST)·화면 링크, 모르는 값은 '—'", () => {
    render(<AccountCardView card={askAccountCard()} />);
    const card = screen.getByRole("article", { name: "ISA 잔고" });
    expect(card.textContent).toContain("읽은 시각 2026-12-22 15:30");
    expect(card.textContent).toContain("직전 종가 기준");
    const values = [...card.querySelectorAll("dd")].map((node) => node.textContent);
    expect(values[0]).toBe("1,000,000원");
    expect(values[1]).toContain("—");
    const rows = within(within(card).getByRole("table")).getAllByRole("row");
    expect(rows).toHaveLength(3);
    expect(rows[1].textContent).toContain("100,000원");
    expect(within(rows[2]).getAllByText("—")).toHaveLength(2);
    expect(within(card).getByText("가격을 모르는 종목 1개: 가짜종목B(000002)")).toBeTruthy();
    expect(within(card).getByRole("link").getAttribute("href")).toBe("/paper/kr/isa");
  });

  const blank = (state: AskAccountCard["state"]): AskAccountCard => ({
    ...askAccountCard(), state, asOf: null, basis: null, rows: [], tables: [], notes: [`${state}의 가짜 메모`],
  });

  it.each([
    ["OFF", "꺼짐", "계좌 카드가 꺼져 있습니다."],
    ["EMPTY", "자료 없음", "보일 자료가 없습니다."],
    ["UNAVAILABLE", "읽지 못함", "값을 읽지 못했습니다."],
  ] as const)("%s — 상태마다 다른 글과 메모, 화면 링크, 읽은 시각은 '—'", (state, tag, text) => {
    render(<AccountCardView card={blank(state)} />);
    const card = screen.getByRole("article");
    expect(within(card).getByText(tag, { exact: false, selector: "h3 span" })).toBeTruthy();
    expect(within(card).getByText(text)).toBeTruthy();
    expect(within(card).getByText(`${state}의 가짜 메모`)).toBeTruthy();
    expect(card.textContent).toContain("읽은 시각 —");
    expect(card.querySelector("dl, table")).toBeNull();
    expect(within(card).getByRole("link")).toBeTruthy();
  });
});

it("카드의 값은 답 메모리에 없고, 화면을 떠나면 사라진다", async () => {
  const view = render(<AskScreen />);
  await settle();
  await press("ISA 잔고");
  expect(screen.getByText("1,000,000원")).toBeTruthy();

  const { result } = renderHook(() => useAsk());
  expect(result.current.entries).toEqual([]);
  expect(JSON.stringify(result.current)).not.toContain("1,000,000원");

  view.unmount();
  render(<AskScreen />);
  await settle();
  expect(screen.queryByText("1,000,000원")).toBeNull();
  expect(paths).toHaveLength(1);
});
