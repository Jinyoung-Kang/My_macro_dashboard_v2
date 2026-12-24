/**
 * 프레임 그래프 카드의 어긋남 줄(2026-12-14) — 그래프는 프레임 판이 올라 원칙·규칙이 더해져도 따라가지 않습니다(지워진 것만 서버가 뺌). 12-14에 제안 승인으로
 * 프레임 v22(E6-R33)가 생겼는데 그래프는 기준 판 21 그대로였고 화면에는 판 번호만 견주는 작은 주석뿐이라 세션이 서버를 읽다가 찾았습니다.
 * 서버가 '본문에는 있는데 그래프에 노드가 없는 번호'(unmappedNodes)를 보내면 카드가 한 줄로 알리고, 0개·빈 그래프·칸 없는 응답에서는 그리지 않습니다.
 * 닿지 않는 규칙 줄(QA-1134): 지도 모드의 어느 호출에도 전문으로 실리지 않는 규칙(unreachableNodes)은 노드가 다 있어도 생기므로 따로 한 줄로 알립니다.
 * 읽기 전용 안내입니다(편집·저장 단추는 그대로). 값은 모두 합성 값입니다.
 */
import { cleanup, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => {
  class UnauthorizedError extends Error {}
  return { apiGet: vi.fn(), apiPost: vi.fn(), apiDelete: vi.fn(), apiGetShared: vi.fn(), UnauthorizedError };
});
vi.mock("@/lib/api", () => api);

import { FrameGraphCard } from "@/components/screens/paper/FrameGraphCard";
import type { PaperFrameGraphResponse } from "@/lib/types/paper";

const ALL_CALLS = ["DECISION", "INTRADAY", "REVIEW", "BRIEFING"];
const NODE = { id: "P1", title: "합성 제목", topic: null, load: "CORE", scope: { markets: ["US", "KR"], calls: ALL_CALLS }, appliesWhen: [], requires: [], sources: [] };

function graph(patch: Partial<PaperFrameGraphResponse> & { nodes?: unknown[] } = {}): PaperFrameGraphResponse {
  const { nodes = [NODE], ...rest } = patch;
  return {
    available: true,
    graphReady: true,
    frameVersion: 22,
    current: {
      rev: 4, baseVersion: 21, bodyHash: "합성", mapRendered: "", mapTokensEst: 0, changelog: "합성 판", createdAtKst: "2026-12-10 22:58 KST",
      body: { schemaVersion: 1, baseVersion: 21, engineSummaries: [], topics: [], nodes, links: [] },
    },
    revs: [],
    usage: {},
    textRefs: [],
    boundaryAckRequired: false,
    ...rest,
  };
}

function show(data: PaperFrameGraphResponse) {
  render(<FrameGraphCard graph={{ data, loading: false, error: null, reload: () => {} }} totalNodes={2} engineNames={{ E6: "합성 엔진" }} />);
}

const OLD_NOTE = /그 뒤 생긴 원칙·규칙은 그래프에 없어/;

afterEach(() => {
  cleanup();
});

describe("프레임 그래프 카드 — 어긋남 줄", () => {
  it("노드 없는 규칙이 있으면 판 번호·개수·번호를 한 줄로 보이고, 판 번호만 견주던 옛 주석은 그리지 않는다", () => {
    show(graph({ unmappedNodes: ["E6-R33"] }));
    expect(screen.getByText("프레임 v22 · 그래프 기준 판 21 — 노드 없는 규칙 1개(E6-R33)")).toBeTruthy();
    expect(screen.getByText(/늘 전문으로 실려 Claude가 읽는 글은 같지만/)).toBeTruthy();
    expect(screen.queryByText(OLD_NOTE)).toBeNull();
    // 안내일 뿐 — 편집 단추는 그대로 열려 있습니다.
    expect((screen.getByRole("button", { name: "그래프 편집 시작(JSON)" }) as HTMLButtonElement).disabled).toBe(false);
  });

  it("0개면 판이 달라도 아무것도 보이지 않는다(문장만 고친 판)", () => {
    show(graph({ unmappedNodes: [] }));
    expect(screen.queryByText(/노드 없는/)).toBeNull();
    expect(screen.queryByText(OLD_NOTE)).toBeNull();
    expect(screen.getByText("rev 4(프레임 v21 기준)")).toBeTruthy();
  });

  it("빈 그래프는 모든 번호가 노드 없음이지만 줄을 그리지 않는다 — 비어 있다는 글이 따로 있다", () => {
    show(graph({ nodes: [], unmappedNodes: ["P1", "E6-R33"] }));
    expect(screen.queryByText(/노드 없는/)).toBeNull();
    expect(screen.getByText(/그래프가 비어 있습니다/)).toBeTruthy();
  });

  it("칸이 없는 응답(옛 백엔드)은 예전 그대로 — 판 번호가 다르면 옛 주석만", () => {
    show(graph());
    expect(screen.queryByText(/노드 없는/)).toBeNull();
    expect(screen.getByText(OLD_NOTE)).toBeTruthy();
  });
});

describe("프레임 그래프 카드 — 닿지 않는 규칙 줄(QA-1134)", () => {
  const LINE = "지도 모드의 결정·장중 판단 어디에도 전문으로 실리지 않는 규칙 2개(E1-R3 · E1-R4)";

  it("노드가 다 있어 어긋남 줄이 없어도 따로 한 줄로 보이고, 편집 단추는 그대로다", () => {
    show(graph({ unmappedNodes: [], unreachableNodes: ["E1-R3", "E1-R4"] }));
    expect(screen.getByText(LINE)).toBeTruthy();
    expect(screen.queryByText(/노드 없는/)).toBeNull();
    expect((screen.getByRole("button", { name: "그래프 편집 시작(JSON)" }) as HTMLButtonElement).disabled).toBe(false);
  });

  it("어긋남 줄과 함께 있으면 두 줄이 따로 보인다", () => {
    show(graph({ unmappedNodes: ["E6-R33"], unreachableNodes: ["E1-R3", "E1-R4"] }));
    expect(screen.getByText("프레임 v22 · 그래프 기준 판 21 — 노드 없는 규칙 1개(E6-R33)")).toBeTruthy();
    expect(screen.getByText(LINE)).toBeTruthy();
  });

  it("0개이거나 칸이 없는 응답(옛 백엔드)이면 아무것도 보이지 않는다", () => {
    show(graph({ unmappedNodes: [], unreachableNodes: [] }));
    expect(screen.queryByText(/전문으로 실리지 않는 규칙/)).toBeNull();
    cleanup();
    show(graph({ unmappedNodes: [] }));
    expect(screen.queryByText(/전문으로 실리지 않는 규칙/)).toBeNull();
    expect(screen.getByText("rev 4(프레임 v21 기준)")).toBeTruthy();
  });
});
