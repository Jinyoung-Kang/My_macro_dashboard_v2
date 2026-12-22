/**
 * 문답(/ask)의 메모리(hooks/useAsk — ADR 0059) — 한 번에 하나만 보내기와 비우기.
 *
 * 로그인 화면으로 가는 길이 모두 화면 안 이동이라, 비우지 않으면 질문과 답이 다음 로그인 뒤에도 보입니다. 비우는 자리는 셋입니다: 로그아웃 성공,
 * 로그아웃이 401(이미 끝난 세션), 레이아웃이 로그인으로 보낼 때(세션 끝남).
 */
import { act, cleanup, render, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const router = vi.hoisted(() => ({ push: vi.fn(), replace: vi.fn() }));
vi.mock("next/navigation", () => ({ useRouter: () => router, usePathname: () => "/ask" }));

import DashboardLayout from "@/app/(dashboard)/layout";
import { AskScreen } from "@/components/screens/ask/AskScreen";
import { clearAsk, useAsk } from "@/hooks/useAsk";
import { useLogout } from "@/hooks/useLogout";
import { askAnswerFull, askStatusOn } from "@/lib/__tests__/askFixtures";

const json = (body: unknown, code = 200) => new Response(JSON.stringify(body), { status: code, headers: { "Content-Type": "application/json" } });
const OWNER = { authenticated: true, readMode: "auto", noLogin: false, user: { email: "owner@test.local", role: "OWNER", tier: "PRO", local: false } };

let serve: Record<string, () => Promise<Response>>;

beforeEach(() => {
  clearAsk();
  router.push.mockReset();
  router.replace.mockReset();
  serve = {
    "/api/ask": async () => json(askAnswerFull()),
    "/api/ask/status": async () => json(askStatusOn()),
    "/api/auth/session": async () => json(OWNER),
    "/api/auth/logout": async () => json({ ok: true }),
    "/api/alerts/unread-count": async () => json({ unread: 0 }),
  };
  vi.stubGlobal("fetch", vi.fn((url: string) => {
    const reply = serve[new URL(url).pathname];
    return reply ? reply() : new Promise(() => {});
  }));
});
afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

/** 답 하나와 적던 글을 메모리에 둡니다. */
async function filled() {
  const hook = renderHook(() => useAsk());
  act(() => hook.result.current.setDraft("왜 안 샀어?"));
  await act(() => hook.result.current.ask());
  act(() => hook.result.current.setDraft("적던 글"));
  expect(hook.result.current.entries).toHaveLength(1);
  return hook;
}
const empty = { draft: "", pending: null, failure: null, entries: [] };

it("앞 질문이 끝나기 전에는 새로 보내지 않는다 — 훅 자신이 막는다", async () => {
  const { result } = renderHook(() => useAsk());
  act(() => result.current.setDraft("왜 안 샀어?"));
  await act(async () => { await Promise.all([result.current.ask(), result.current.ask()]); });
  expect(vi.mocked(fetch)).toHaveBeenCalledTimes(1);
});

describe("로그아웃", () => {
  it.each([
    ["성공", async () => json({ ok: true })],
    ["401(이미 끝난 세션)", async () => json({ message: "로그인이 필요합니다." }, 401)],
  ])("%s — 비우고 로그인 화면으로", async (_name, reply) => {
    const memory = await filled();
    serve["/api/auth/logout"] = reply;
    const { result } = renderHook(() => useLogout());
    await act(() => result.current.logout());
    expect(router.push).toHaveBeenCalledWith("/login");
    expect(memory.result.current).toMatchObject(empty);
  });

  it("연결 실패로 로그아웃하지 못했으면 그대로 둔다 — 세션이 남아 있을 수 있다", async () => {
    const memory = await filled();
    serve["/api/auth/logout"] = async () => { throw new TypeError("Failed to fetch"); };
    const { result } = renderHook(() => useLogout());
    await act(() => result.current.logout());
    expect(memory.result.current.entries).toHaveLength(1);
  });

  it("비운 뒤에 온 답은 버린다", async () => {
    const memory = renderHook(() => useAsk());
    let answer!: (response: Response) => void;
    serve["/api/ask"] = () => new Promise((resolve) => { answer = resolve; });
    act(() => memory.result.current.setDraft("왜 안 샀어?"));
    let done!: Promise<void>;
    act(() => { done = memory.result.current.ask(); });
    expect(memory.result.current.pending?.question).toBe("왜 안 샀어?");

    const { result } = renderHook(() => useLogout());
    await act(() => result.current.logout());
    await act(async () => { answer(json(askAnswerFull())); await done; });
    expect(memory.result.current).toMatchObject(empty);
  });
});

describe("세션 끝남", () => {
  it("화면의 요청이 401이면 레이아웃이 비우고 로그인 화면으로 보낸다", async () => {
    const memory = await filled();
    serve["/api/ask/status"] = async () => json({ message: "로그인이 필요합니다." }, 401);
    render(<DashboardLayout><AskScreen /></DashboardLayout>);
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/login"));
    expect(memory.result.current).toMatchObject(empty);
  });

  it("질문 자체가 401이어도 그 질문까지 비운다", async () => {
    render(<DashboardLayout><AskScreen /></DashboardLayout>);
    const box = await waitFor(() => {
      const found = document.querySelector("textarea");
      if (!found) throw new Error("입력칸이 아직 없습니다");
      return found;
    });
    serve["/api/ask"] = async () => json({ message: "로그인이 필요합니다." }, 401);
    const memory = renderHook(() => useAsk());
    act(() => memory.result.current.setDraft("왜 안 샀어?"));
    expect(box.value).toBe("왜 안 샀어?");
    await waitFor(() => expect([...document.querySelectorAll("button")].find((node) => node.textContent === "묻기")?.disabled).toBe(false));
    await act(async () => [...document.querySelectorAll("button")].find((node) => node.textContent === "묻기")!.click());
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/login"));
    expect(memory.result.current).toMatchObject(empty);
  });
});
