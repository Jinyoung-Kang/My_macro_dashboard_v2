/**
 * QA-1051 — 모의 메모 탭에서 '만료한 메모도 보기'를 누르면 새 목록을 읽는 동안 목록 전체가 '메모를 읽는 중…' 한 줄로 바뀌던 결함. 목록 주소가 바뀌면 값을
 * 비우는 읽기 훅(useApi — 새 라벨 아래 옛 숫자를 막는 규칙) 때문에 목록-검사가 통째로 내려갔다 다시 그려져, 읽던 메모의 고름이 풀리고 문서가 줄어 큰 창에서는
 * 내려 둔 화면이 읽는 동안 위로 당겨졌습니다(1920×1000 — 150px → 25px → 150px, QA 스택·운영에서 잼). 같은 목록의 거르기만 바뀌는 것이므로 새 응답이 올 때까지
 * 앞 목록을 그대로 둡니다. 새 주소의 읽기가 실패하면 앞 목록을 내리고 오류 상자만 보입니다(체크된 상자 아래 옛 목록이 '만료 포함'으로 읽히지 않게).
 * 값은 모두 합성 값입니다.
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

const NOTE = {
  id: 21, kind: "MARKET", asOfDate: "2026-10-28", expiresOn: "2026-11-02", title: "외국인 반도체 매수", body: "반도체 순매수 지속",
  archived: false, active: true, createdAtKst: "2026-10-28 21:10 KST",
};
const OTHER = { ...NOTE, id: 22, title: "환율", body: "원/달러 1,420" };
const EXPIRED = { ...NOTE, id: 20, title: "지난 메모", body: "지난 주 시황", asOfDate: "2026-10-20", expiresOn: "2026-10-23", active: false };

const VALID = "/api/paper/notes?includeExpired=false";
const WITH_EXPIRED = "/api/paper/notes?includeExpired=true";

/** '만료 포함' 목록의 응답 — 시험이 쥐고 있다가 끝냅니다. */
let expired: { resolve: (value: unknown) => void; reject: (error: Error) => void };

beforeEach(() => {
  vi.stubGlobal(
    "matchMedia",
    (query: string) =>
      ({ matches: query === WIDE_SHELL_MEDIA, media: query, addEventListener: () => {}, removeEventListener: () => {} }) as unknown as MediaQueryList,
  );
  api.apiGetShared.mockReset();
  api.apiGetShared.mockImplementation((path: string) => {
    if (path === VALID) return Promise.resolve({ available: true, referenceDate: "2026-10-28", notes: [NOTE, OTHER] });
    if (path === WITH_EXPIRED) {
      return new Promise((resolve, reject) => {
        expired = { resolve, reject };
      });
    }
    if (path.startsWith("/api/paper/settings")) return Promise.resolve({ available: true, version: 2, body: {}, defaults: {}, keys: [] });
    return new Promise(() => {});
  });
});

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
});

describe("QA-1051 — '만료한 메모도 보기'를 눌러 다시 읽는 동안 앞 목록을 그대로 둔다", () => {
  it.fails("읽는 동안 목록·고른 메모의 검사 칸·기준일 안내가 그대로이고, 응답이 오면 만료한 메모 줄이 더해지며 고름이 남는다", async () => {
    render(<NotesSection startDate="2026-10-23" />);
    const list = await screen.findByRole("list", { name: "메모" });
    fireEvent.click(within(list).getAllByRole("button")[0]);
    await screen.findByRole("region", { name: "메모 — #21 외국인 반도체 매수" });

    fireEvent.click(screen.getByLabelText("만료한 메모도 보기"));
    await waitFor(() => expect(api.apiGetShared).toHaveBeenCalledWith(WITH_EXPIRED, 0));

    // 읽는 동안 — 같은 목록(다시 만들지 않음)과 고른 메모가 그대로, '읽는 중' 한 줄로 바뀌지 않습니다.
    expect(screen.queryByText("메모를 읽는 중…")).toBeNull();
    expect(screen.getByRole("list", { name: "메모" })).toBe(list);
    expect(within(list).getAllByRole("button")).toHaveLength(2);
    expect(screen.getByRole("region", { name: "메모 — #21 외국인 반도체 매수" })).toBeTruthy();
    expect(screen.getByText(/유효 여부는 2026-10-28 기준/)).toBeTruthy();

    await act(async () => {
      expired.resolve({ available: true, referenceDate: "2026-10-28", notes: [NOTE, OTHER, EXPIRED] });
    });
    await waitFor(() => expect(within(screen.getByRole("list", { name: "메모" })).getAllByRole("button")).toHaveLength(3));
    expect(screen.getByRole("list", { name: "메모" })).toBe(list);
    expect(screen.getByRole("region", { name: "메모 — #21 외국인 반도체 매수" })).toBeTruthy();
    expect(screen.queryByText("메모를 읽는 중…")).toBeNull();
  });

  it("새 목록의 읽기가 실패하면 앞 목록을 내리고 오류 상자만 보인다", async () => {
    render(<NotesSection startDate="2026-10-23" />);
    await screen.findByRole("list", { name: "메모" });

    fireEvent.click(screen.getByLabelText("만료한 메모도 보기"));
    await waitFor(() => expect(api.apiGetShared).toHaveBeenCalledWith(WITH_EXPIRED, 0));
    await act(async () => {
      expired.reject(new Error("서버가 응답하지 않습니다"));
    });

    expect(await screen.findByText(/서버가 응답하지 않습니다/)).toBeTruthy();
    expect(screen.queryByRole("list", { name: "메모" })).toBeNull();
    expect((screen.getByLabelText("만료한 메모도 보기") as HTMLInputElement).checked).toBe(true);
  });
});
