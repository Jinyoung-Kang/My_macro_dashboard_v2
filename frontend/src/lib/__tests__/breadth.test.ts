/**
 * 섹터 화면 '시장 폭'의 표시 규칙(lib/breadth) — 모자라 비운 창은 null과 까닭, 기록이 이틀보다 적으면 그래프 대신 글. 값은 지어낸 것입니다.
 */
import { describe, expect, it } from "vitest";
import { breadthHistoryNote, breadthKpis, breadthKpisPending } from "../breadth";
import type { BreadthData } from "../types";

const day = (date: string) => ({ date, pct20: 40, pct50: null, pct200: 50 });

const data = (over: Partial<BreadthData> = {}): BreadthData => ({
  available: true, reason: null, collectedAtKst: "2026-12-22 08:16 KST", source: "TradingView", session: "2026-12-21", total: 503, minValid: 450,
  windows: {
    "20": { valid: 503, above: 200, pct: 39.76, missing: [] },
    "50": { valid: 503, above: 0, pct: 0, missing: [] },
    "200": { valid: 431, above: null, pct: null, missing: ["FAKE1"] },
  },
  history: [], ...over,
});

describe("breadthKpis", () => {
  it("타일 넷 — 창마다의 비율과 센 종목 수, 받은 종목 수", () => {
    const tiles = breadthKpis(data());
    expect(tiles.map((tile) => tile.label)).toEqual(["20일선 위 종목", "50일선 위 종목", "200일선 위 종목", "받은 종목"]);
    expect(tiles[0].format?.(tiles[0].value as number)).toBe("39.76%");
    expect(tiles[0].note).toBe("200/503개");
    expect(tiles[3].value).toBe(503);
    expect(tiles[3].note).toBe("유효 20일 503 · 50일 503 · 200일 431");
  });

  it("유효 종목이 모자란 창은 0%가 아니라 null과 까닭이고, 진짜 0%는 값이다", () => {
    const tiles = breadthKpis(data());
    expect(tiles[2].value).toBeNull();
    expect(tiles[2].note).toBe("유효 종목 431개 — 450개보다 적어 비웠습니다");
    expect(tiles[1].value).toBe(0);
    expect(tiles[1].note).toBe("0/503개");
  });

  it("읽는 중 타일은 값이 온 뒤와 같은 이름 넷", () => {
    const pending = breadthKpisPending();
    expect(pending.map((tile) => tile.label)).toEqual(breadthKpis(data()).map((tile) => tile.label));
    expect(pending.every((tile) => tile.pending && tile.value === null)).toBe(true);
  });
});

describe("breadthHistoryNote", () => {
  it("하루치는 '기록 1일째', 없으면 없다고, 이틀부터는 그래프(null)", () => {
    expect(breadthHistoryNote([])).toBe("아직 쌓인 기록이 없습니다.");
    expect(breadthHistoryNote([day("2026-12-21")])).toContain("기록 1일째");
    expect(breadthHistoryNote([day("2026-12-18"), day("2026-12-21")])).toBeNull();
  });
});
