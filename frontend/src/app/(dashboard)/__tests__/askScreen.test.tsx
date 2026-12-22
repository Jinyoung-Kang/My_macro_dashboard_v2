/**
 * 문답 화면(/ask, 운영자 전용 — ADR 0059·0060, 계약 docs/specs/2026-12-22-ask-checks-contract.md §3-5).
 *
 * 상태 여덟(처음·꺼짐·읽는 중·답·답 없음·계좌 질문·바쁨·오류), 보내는 키(한글 조합 중 Enter 무시), 화면 이동 뒤 유지, 자동 재시도 없음,
 * 앞 답은 주제와 시장만 넘김, 화면 메모리의 상한을 봅니다. 응답은 가짜 fetch이고 lib/api는 실제 것이라 429·시간 초과도 실제 길로 지나갑니다.
 */
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import { clearAsk } from "@/hooks/useAsk";
import { askAccountCard, askAnswerFull, askStatusOn } from "@/lib/__tests__/askFixtures";
import type { AskAnswer, AskReason, AskRequest, AskStatus } from "@/lib/types";

import AskPage from "../ask/page";

let status: AskStatus;
/** 질문 요청의 응답 — 부를 때마다 하나씩 앞에서 꺼냅니다. */
let replies: (() => Promise<Response>)[];
let asked: AskRequest[];
let paths: string[];

const json = (body: unknown, code = 200) => new Response(JSON.stringify(body), { status: code, headers: { "Content-Type": "application/json" } });
const refused = (reason: AskReason, message: string | null): AskAnswer => ({
  ...askAnswerFull(), available: false, reason, message, lines: [], cannotAnswer: null, sources: [], topics: [], market: null, figureCheck: null, model: null,
  generatedAtKst: null,
});

beforeEach(() => {
  clearAsk();
  status = { ...askStatusOn(), accountCards: false };
  replies = [];
  asked = [];
  paths = [];
  vi.stubGlobal("fetch", vi.fn(async (url: string, init: RequestInit) => {
    const path = new URL(url).pathname + new URL(url).search;
    paths.push(`${init.method} ${path}`);
    if (path === "/api/ask/status") return json(status);
    if (path.startsWith("/api/ask/account")) return json(askAccountCard());
    if (path !== "/api/ask") throw new Error(`모르는 경로 ${path}`);
    asked.push(JSON.parse(String(init.body)));
    const reply = replies.shift();
    if (!reply) throw new Error("준비한 응답이 없습니다");
    return reply();
  }));
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const box = () => screen.getByRole<HTMLTextAreaElement>("textbox", { name: "질문" });
const askButton = () => screen.getByRole<HTMLButtonElement>("button", { name: "묻기" });
const settle = () => act(async () => {});

async function open() {
  const view = render(<AskPage />);
  await settle();
  return view;
}

async function askNow(question: string) {
  fireEvent.change(box(), { target: { value: question } });
  fireEvent.click(askButton());
  await settle();
}

/** 끝내기 전까지 오지 않는 응답. */
function deferred(): { reply: () => Promise<Response>; resolve: (response: Response) => void } {
  let resolve!: (response: Response) => void;
  const promise = new Promise<Response>((done) => { resolve = done; });
  return { reply: () => promise, resolve };
}

describe("처음", () => {
  it("예시 질문 넷과 안내 셋 — 예시는 입력칸만 채우고 보내지 않는다", async () => {
    await open();

    expect(screen.getByRole("heading", { level: 1, name: "문답" })).toBeTruthy();
    expect(screen.getByText("모의 매매 기록으로 답합니다")).toBeTruthy();
    expect(screen.getByText(/앞 답을 기억하지 않습니다/)).toBeTruthy();
    expect(screen.getByText("질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요")).toBeTruthy();
    expect(screen.getByText(/오늘 쓴 횟수 3\/40/)).toBeTruthy();
    expect(askButton().disabled).toBe(true);

    const examples = within(screen.getByRole("group", { name: "예시 질문" })).getAllByRole("button");
    expect(examples).toHaveLength(4);
    fireEvent.click(examples[0]);
    expect(box().value).toBe(examples[0].textContent);
    await settle();
    expect(asked).toEqual([]);
  });

  it("횟수를 모르면 '—' — 0으로 채우지 않는다", async () => {
    status = { ...status, quota: null };
    await open();
    expect(screen.getByText(/오늘 쓴 횟수 —/)).toBeTruthy();
  });
});

describe("꺼짐", () => {
  it("상태가 꺼짐이면 사유를 보이고 입력칸을 잠근다 — 계좌 카드는 스위치가 따로라 그대로 보인다", async () => {
    status = { available: false, reason: "not_configured", quota: { used: 0, limit: 40 }, accountCards: true };
    await open();

    expect(screen.getByText("문답을 쓸 수 없습니다")).toBeTruthy();
    expect(box().disabled).toBe(true);
    expect(askButton().disabled).toBe(true);
    expect(screen.queryByRole("group", { name: "예시 질문" })).toBeNull();
    expect(within(screen.getByRole("group", { name: "계좌 카드" })).getAllByRole("button")).toHaveLength(5);
  });

  it("답이 not_configured면 그 글을 보이고 잠근 뒤, '다시 확인'으로 푼다", async () => {
    replies = [async () => json(refused("not_configured", "가짜 사유 — 쓸 수 없습니다."))];
    await open();
    await askNow("왜 안 샀어?");

    expect(screen.getByText("가짜 사유 — 쓸 수 없습니다.")).toBeTruthy();
    expect(box().disabled).toBe(true);
    expect(box().value).toBe("왜 안 샀어?");

    fireEvent.click(screen.getByRole("button", { name: "다시 확인" }));
    await settle();
    expect(box().disabled).toBe(false);
  });
});

describe("읽는 중", () => {
  it("지난 초를 보이고 새로 보내지 않으며, 다른 화면에 다녀와도 이어지고 그 사이 온 답도 남는다", async () => {
    vi.useFakeTimers();
    const first = deferred();
    replies = [first.reply];
    const view = await open();
    await askNow("왜 안 샀어?");

    expect(screen.getByText("자료를 읽고 답을 쓰는 중…")).toBeTruthy();
    expect(box().readOnly).toBe(true);
    await act(() => vi.advanceTimersByTimeAsync(7_000));
    expect(screen.getByText("7초 지남")).toBeTruthy();
    fireEvent.click(askButton());
    fireEvent.keyDown(box(), { key: "Enter", ctrlKey: true });
    expect(asked).toHaveLength(1);

    view.unmount();
    await vi.advanceTimersByTimeAsync(5_000);
    const again = await open();
    expect(screen.getByText("12초 지남")).toBeTruthy();

    again.unmount();
    first.resolve(json(askAnswerFull()));
    await vi.advanceTimersByTimeAsync(0);
    await open();
    expect(screen.getByRole("region", { name: "왜 안 샀어?" })).toBeTruthy();
    expect(screen.queryByText(/초 지남/)).toBeNull();
    expect(asked).toHaveLength(1);
  });
});

describe("답", () => {
  it("줄과 근거 번호, 근거 목록(제목·기준 시각·링크), 숫자 대조, 모델과 시각", async () => {
    replies = [async () => json(askAnswerFull())];
    await open();
    await askNow("왜 안 샀어?");

    const card = screen.getByRole("region", { name: "왜 안 샀어?" });
    const lines = within(within(card).getByRole("list", { name: "답" })).getAllByRole("listitem");
    expect(lines).toHaveLength(2);
    expect(lines[0].textContent).toContain("새로 사지 않았습니다");
    expect(lines[0].textContent).toContain("[1][2]");

    const sources = within(within(card).getByRole("region", { name: "근거" })).getAllByRole("listitem");
    expect(sources).toHaveLength(3);
    expect(within(sources[0]).getByRole("link").getAttribute("href")).toBe("/paper/us/decisions");
    expect(sources[0].textContent).toContain("기준 2026-12-21 22:46");
    // 경로·시각을 모르는 근거는 링크 없이 '—', 인용하지 않은 자료는 그렇게 적습니다.
    expect(within(sources[2]).queryByRole("link")).toBeNull();
    expect(sources[2].textContent).toContain("기준 —");
    expect(sources[2].textContent).toContain("인용하지 않음");
    expect(sources[0].textContent).not.toContain("인용하지 않음");

    expect(within(card).getByText(/줄마다 근거로 든 자료에서 찾지 못한 숫자 1개: 3\.85%/)).toBeTruthy();
    expect(within(card).getByText(/다음 결정에서 살지는 자료에 없습니다/)).toBeTruthy();
    expect(within(card).getByText("claude-sonnet-5-6 · 2026-12-22 06:15")).toBeTruthy();
    expect(box().value).toBe("");
  });

  it("숫자 대조가 null이면 하지 못했다고 적는다", async () => {
    replies = [async () => json({ ...askAnswerFull(), figureCheck: null })];
    await open();
    await askNow("왜 안 샀어?");
    expect(screen.getByText("숫자 대조를 하지 못했습니다")).toBeTruthy();
  });

  it("모델이 쓴 링크·태그는 글자 그대로, 다른 사이트로 가는 근거 경로는 링크로 만들지 않는다", async () => {
    const answer = askAnswerFull();
    answer.lines = [{ text: "**굵게** [여기](https://evil.test) <b>태그</b>", refs: [] }];
    answer.sources[0].href = "https://evil.test";
    answer.sources[1].href = "//evil.test";
    replies = [async () => json(answer)];
    await open();
    await askNow("왜 안 샀어?");

    const card = screen.getByRole("region", { name: "왜 안 샀어?" });
    expect(within(card).queryAllByRole("link")).toEqual([]);
    expect(card.textContent).toContain("[여기](https://evil.test) <b>태그</b>");
    expect(card.querySelector("strong")?.textContent).toBe("굵게");
  });

  it("최신이 위로 쌓이고, 다음 질문에는 앞 답의 주제와 시장만 넘기며, 질문마다 오늘 쓴 횟수를 다시 읽는다", async () => {
    replies = [async () => json(askAnswerFull()), async () => json(askAnswerFull())];
    await open();
    await askNow("첫 질문");
    status = { ...status, quota: { used: 5, limit: 40 } };
    await askNow("  둘째 질문  ");

    const cards = within(screen.getByRole("list", { name: "받은 답" })).getAllByRole("heading", { level: 2 }).map((node) => node.textContent);
    expect(cards).toEqual(["둘째 질문", "첫 질문"]);
    expect(asked).toEqual([
      { question: "첫 질문", market: null, previous: null },
      { question: "둘째 질문", market: null, previous: { topics: ["DECISION", "HOLDINGS", "REGIME"], market: "US" } },
    ]);
    expect(screen.getByText(/오늘 쓴 횟수 5\/40/)).toBeTruthy();
  });

  it("20건까지만 남긴다", async () => {
    replies = Array.from({ length: 21 }, () => async () => json(askAnswerFull()));
    await open();
    for (let at = 1; at <= 21; at += 1) await askNow(`질문 ${at}`);
    expect(screen.getByRole("region", { name: "질문 21" })).toBeTruthy();
    expect(screen.getByRole("region", { name: "질문 2" })).toBeTruthy();
    expect(screen.queryByRole("region", { name: "질문 1" })).toBeNull();
  });
});

describe("답 없음", () => {
  it("줄 없이 cannotAnswer만 오면 못 찾았다고 적고 그 까닭을 보인다 — 숫자 대조 줄은 없다", async () => {
    replies = [async () => json({ ...askAnswerFull(), lines: [], figureCheck: null, cannotAnswer: "가짜 까닭입니다." })];
    await open();
    await askNow("내일 뭐 사?");
    expect(screen.getByText("자료에서 답을 찾지 못했습니다")).toBeTruthy();
    expect(screen.getByText(/가짜 까닭입니다/)).toBeTruthy();
    expect(screen.queryByText(/숫자 대조/)).toBeNull();
  });

  it.each(["no_sources", "no_grounded_answer"] as const)("%s도 같은 글", async (reason) => {
    replies = [async () => json(refused(reason, "가짜 서버 글"))];
    await open();
    await askNow("왜?");
    expect(screen.getByText("자료에서 답을 찾지 못했습니다")).toBeTruthy();
    expect(screen.getByText("가짜 서버 글")).toBeTruthy();
    expect(screen.queryByRole("alert")).toBeNull();
  });
});

describe("계좌 질문", () => {
  it("카드가 켜져 있으면 답 자리에 카드 단추 다섯", async () => {
    status = { ...status, accountCards: true };
    replies = [async () => json(refused("account_question", "계좌는 카드로만 보입니다."))];
    await open();
    await askNow("KR ISA 잔고");

    const card = screen.getByRole("region", { name: "KR ISA 잔고" });
    expect(within(card).getByText("계좌는 카드로만 보입니다.")).toBeTruthy();
    expect(within(within(card).getByRole("group", { name: "계좌 카드" })).getAllByRole("button")).toHaveLength(5);
  });

  it("카드가 꺼져 있으면 단추 대신 화면 링크", async () => {
    replies = [async () => json(refused("account_question", "계좌는 카드로만 보입니다."))];
    await open();
    await askNow("KR ISA 잔고");

    const card = screen.getByRole("region", { name: "KR ISA 잔고" });
    expect(screen.queryByRole("group", { name: "계좌 카드" })).toBeNull();
    expect(within(card).getAllByRole("link").map((link) => link.getAttribute("href"))).toEqual(["/paper/kr/real", "/paper/kr/isa"]);
  });
});

describe("바쁨·상한", () => {
  it("429면 서버가 준 글 그대로 — 질문은 남고 횟수 안내는 붙이지 않으며 답 목록에 쌓지 않는다", async () => {
    replies = [async () => json({ error: "too_many_requests", message: "앞 질문에 답하는 중입니다." }, 429)];
    await open();
    await askNow("왜 안 샀어?");

    const alert = screen.getByRole("alert");
    expect(within(alert).getByText("앞 질문에 답하는 중입니다.")).toBeTruthy();
    expect(alert.textContent).not.toContain("횟수");
    expect(box().value).toBe("왜 안 샀어?");
    expect(screen.queryByRole("list", { name: "받은 답" })).toBeNull();
  });
});

describe("오류", () => {
  it.each([
    ["engine_failed", async () => json(refused("engine_failed", "가짜 엔진 오류"))],
    ["5xx", async () => json({ error: "internal", message: "가짜 엔진 오류" }, 500)],
  ] as const)("%s — 질문은 그대로, 횟수가 쓰였을 수 있다고 적고 다시 보내지 않는다", async (_name, reply) => {
    replies = [reply];
    await open();
    await askNow("왜 안 샀어?");

    const alert = screen.getByRole("alert");
    expect(within(alert).getByText("가짜 엔진 오류")).toBeTruthy();
    expect(alert.textContent).toContain("횟수에 들어갔을 수 있고");
    expect(box().value).toBe("왜 안 샀어?");
    expect(asked).toHaveLength(1);
  });

  it("90초 안에 답이 없으면 끊고 오류로 끝낸다", async () => {
    vi.useFakeTimers();
    replies = [];
    await open();
    vi.mocked(fetch).mockImplementationOnce((_url, init) => new Promise((_resolve, reject) => {
      init?.signal?.addEventListener("abort", () => reject(new DOMException("aborted", "AbortError")));
    }));
    await askNow("왜 안 샀어?");
    await act(() => vi.advanceTimersByTimeAsync(89_000));
    expect(screen.queryByRole("alert")).toBeNull();
    await act(() => vi.advanceTimersByTimeAsync(1_000));

    expect(screen.getByRole("alert").textContent).toContain("90초 안에 응답하지 않았습니다");
    expect(box().value).toBe("왜 안 샀어?");
    await act(() => vi.advanceTimersByTimeAsync(300_000));
    expect(paths.filter((path) => path === "POST /api/ask")).toEqual([]);
  });

  it("머리글만 오고 본문이 멎어도 90초에 끝내고 다시 물을 수 있다", async () => {
    vi.useFakeTimers();
    replies = [async () => new Response(new ReadableStream({
      start(controller) { controller.enqueue(new TextEncoder().encode('{"available":')); },
    }), { status: 200, headers: { "Content-Type": "application/json" } })];
    await open();
    await askNow("왜 안 샀어?");
    await act(() => vi.advanceTimersByTimeAsync(90_000));

    expect(screen.getByRole("alert").textContent).toContain("90초 안에 응답하지 않았습니다");
    expect(box().readOnly).toBe(false);
    expect(box().value).toBe("왜 안 샀어?");
  });

  it("상태를 읽지 못하면 오류를 보이고 보내지 않는다", async () => {
    vi.mocked(fetch).mockImplementation(async () => json({ message: "가짜 상태 오류" }, 500));
    await open();
    expect(screen.getByText("가짜 상태 오류")).toBeTruthy();
    fireEvent.change(box(), { target: { value: "왜?" } });
    fireEvent.keyDown(box(), { key: "Enter", ctrlKey: true });
    await settle();
    expect(asked).toEqual([]);
  });
});

describe("보내는 키", () => {
  it("한글 조합 중의 Ctrl+Enter와 그냥 Enter는 보내지 않고, 조합이 끝난 Ctrl+Enter·⌘+Enter는 보낸다", async () => {
    replies = [async () => json(askAnswerFull()), async () => json(askAnswerFull())];
    await open();
    fireEvent.change(box(), { target: { value: "왜 안 샀어" } });

    fireEvent.keyDown(box(), { key: "Enter", ctrlKey: true, isComposing: true });
    fireEvent.keyDown(box(), { key: "Enter", ctrlKey: true, keyCode: 229 });
    fireEvent.keyDown(box(), { key: "Enter" });
    await settle();
    expect(asked).toHaveLength(0);

    fireEvent.keyDown(box(), { key: "Enter", ctrlKey: true });
    await settle();
    expect(asked).toHaveLength(1);
    fireEvent.change(box(), { target: { value: "또 왜" } });
    fireEvent.keyDown(box(), { key: "Enter", metaKey: true });
    await settle();
    expect(asked).toHaveLength(2);
  });
});

it("단추로 물으면 답을 받은 뒤 포커스가 새 답으로 간다(비워진 입력칸 때문에 단추가 꺼짐)", async () => {
  replies = [async () => json(askAnswerFull())];
  await open();
  fireEvent.change(box(), { target: { value: "왜 안 샀어?" } });
  askButton().focus();
  fireEvent.click(askButton());
  await settle();
  expect(document.activeElement?.tagName).toBe("LI");
  expect(document.activeElement?.textContent).toContain("왜 안 샀어?");
});
