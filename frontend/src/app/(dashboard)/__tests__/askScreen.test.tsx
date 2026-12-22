/**
 * 문답(/ask, 운영자 전용 — ADR 0059)의 자리 — 화면이 채워지기 전에는 준비되지 않았다고만 말하고, 서버에 묻지 않습니다.
 */
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiGetShared: vi.fn(), apiBase: () => "http://backend", UnauthorizedError };
});
vi.mock("@/lib/api", () => api);

import AskPage from "../ask/page";

afterEach(cleanup);

it("머리글과 '문답이 아직 준비되지 않았습니다.' 한 줄 — 입력칸·단추 없음, 요청 0건", () => {
  render(<AskPage />);

  expect(screen.getByRole("heading", { level: 1, name: "문답" })).toBeTruthy();
  expect(screen.getByText("문답이 아직 준비되지 않았습니다.")).toBeTruthy();
  expect(screen.queryByRole("textbox")).toBeNull();
  expect(screen.queryByRole("button")).toBeNull();
  for (const call of [api.apiGet, api.apiPost, api.apiGetShared]) expect(call).not.toHaveBeenCalled();
});
