import { describe, expect, it } from "vitest";
import { frameCitationRows } from "@/lib/paperFrameGraph";

describe("프레임 그래프 — 인용 카드의 줄", () => {
  it("인용한 결정이 있는 노드만, 많이 인용된 순으로(같으면 원칙 먼저·엔진과 규칙 번호 순)", () => {
    const rows = frameCitationRows({
      "E6-R18": { loadedDecisions: 0, citedDecisions: 7, lastCitedOn: "2026-12-03" },
      "E8-R13": { loadedDecisions: 0, citedDecisions: 4, lastCitedOn: "2026-12-02" },
      "E1-R14": { loadedDecisions: 2, citedDecisions: 0, lastCitedOn: null },
      "E1-R5": { loadedDecisions: 0, citedDecisions: 4, lastCitedOn: null },
      P4: { loadedDecisions: 0, citedDecisions: 4, lastCitedOn: "2026-12-01" },
    });
    expect(rows.map((row) => row.nodeId)).toEqual(["E6-R18", "P4", "E1-R5", "E8-R13"]);
    expect(rows[0]).toEqual({ nodeId: "E6-R18", citedDecisions: 7, lastCitedOn: "2026-12-03" });
    expect(rows[2].lastCitedOn).toBeNull();
  });

  it("집계가 없으면 빈 목록", () => {
    expect(frameCitationRows(undefined)).toEqual([]);
    expect(frameCitationRows(null)).toEqual([]);
    expect(frameCitationRows({})).toEqual([]);
  });
});
