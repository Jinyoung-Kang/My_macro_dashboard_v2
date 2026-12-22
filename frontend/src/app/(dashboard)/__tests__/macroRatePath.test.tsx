/**
 * 매크로 화면의 '금리 경로' 자리(운영자 전용, ADR 0061) — 백엔드가 아직 '자료 없음'만 답하는 동안 화면이 고정하는 것.
 *  - 화면을 열 때 `GET /api/macro/rate-path`를 한 번 읽고 백엔드가 준 까닭을 그대로 보인다(까닭이 없으면 '아직 자료가 없습니다.')
 *  - 읽는 중·읽지 못함은 '자료 없음'과 다른 글이다(읽지 못하면 다시 시도 단추)
 */
import { act, cleanup, fireEvent, render, screen, within } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), apiBase: () => "http://backend", UnauthorizedError };
});
vi.mock("@/lib/api", () => api);
const signal = vi.hoisted(() => ({ token: 0, reloadAll: () => {}, notifyUnauthorized: () => {} }));
vi.mock("@/hooks/useRefreshSignal", () => ({ useRefreshSignal: () => signal }));

import { RatePathSection } from "../macro/RatePathSection";

const section = () => within(screen.getByRole("region", { name: "금리 경로" }));

beforeEach(() => {
  api.apiGetShared.mockReset();
});

afterEach(cleanup);

describe("금리 경로 자리", () => {
  it("한 번 읽고 백엔드가 준 까닭을 보인다", async () => {
    api.apiGetShared.mockResolvedValue({ available: false, reason: "아직 자료가 없습니다." });
    render(<RatePathSection />);

    expect(section().getByText("금리 경로를 불러오는 중…")).toBeTruthy();
    expect(section().queryByText("아직 자료가 없습니다.")).toBeNull();
    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
    expect(api.apiGetShared.mock.calls.map(([path]) => path)).toEqual(["/api/macro/rate-path"]);
  });

  it("까닭이 없으면 '아직 자료가 없습니다.'", async () => {
    api.apiGetShared.mockResolvedValue({ available: false, reason: null });
    render(<RatePathSection />);

    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
  });

  it("읽지 못하면 '자료 없음'이 아니라 오류와 다시 시도 단추 — 누르면 다시 읽는다", async () => {
    api.apiGetShared.mockRejectedValueOnce(new Error("백엔드 응답 오류"));
    api.apiGetShared.mockResolvedValue({ available: false, reason: "아직 자료가 없습니다." });
    render(<RatePathSection />);

    expect(await section().findByText("백엔드 응답 오류")).toBeTruthy();
    expect(section().queryByText("아직 자료가 없습니다.")).toBeNull();

    await act(async () => {
      fireEvent.click(section().getByRole("button", { name: /다시/ }));
    });
    expect(await section().findByText("아직 자료가 없습니다.")).toBeTruthy();
    expect(section().queryByText("백엔드 응답 오류")).toBeNull();
  });
});
