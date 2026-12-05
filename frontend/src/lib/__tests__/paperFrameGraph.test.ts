import { describe, expect, it } from "vitest";
import { FRAME_GRAPH_CHANGELOG_LIMIT, frameCitationRows, frameGraphDraftCheck, frameGraphOutline, frameGraphRevRows } from "@/lib/paperFrameGraph";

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

const ALL_CALLS = ["DECISION", "INTRADAY", "REVIEW", "BRIEFING"];
function node(id: string, topic: string | null, extra: Record<string, unknown> = {}) {
  return { id, title: `${id} 제목`, topic, load: "CORE", scope: { markets: ["US", "KR"], calls: ALL_CALLS }, appliesWhen: [], requires: [], sources: [], ...extra };
}

describe("프레임 그래프 — 화면 묶음", () => {
  const body = {
    schemaVersion: 1,
    baseVersion: 3,
    engineSummaries: [{ engine: "E2", summary: "둘째 엔진 요약" }, { engine: "E1", summary: "첫 엔진 요약" }],
    topics: [
      { id: "E2-T1", name: "둘째 엔진 주제", summary: "요약 다" },
      { id: "E1-T1", name: "주제 가", summary: "요약 가" },
      { id: "E1-T2", name: "주제 나", summary: "요약 나" },
    ],
    nodes: [
      node("P1", null),
      node("E1-R1", "E1-T1"),
      node("E1-R2", "E1-T2", { load: "ON_TRIGGER", scope: { markets: ["KR"], calls: ["DECISION", "REVIEW"] }, requires: ["9b_riskMetrics"], appliesWhen: ["SYNTH_CODE"] }),
      node("E1-R3", "E1-T1"),
      node("E2-R1", "E2-T1"),
      node("E2-R2", null),
    ],
    links: [
      { from: "E1-R3", to: "E1-R1", type: "REFINES", note: null },
      { from: "E1-R3", to: "P1", type: "PREMISE", note: null },
      { from: "E2-R1", to: "E1-R1", type: "TENSION", note: "조정 문장" },
      { from: "P1", to: "E2-R1", type: "SUPPORTS", note: "" },
      { from: "E2-R1", to: "E1-R2", type: "SYNTH_TYPE", note: null },
      { from: "E2-R1", type: "PREMISE" },
    ],
  };

  it("엔진은 번호 순, 주제와 노드는 문서 순 — 원칙은 따로, 주제 없는 규칙은 엔진의 loose", () => {
    const outline = frameGraphOutline(body);
    expect(outline.empty).toBe(false);
    expect(outline.engines.map((engine) => [engine.engine, engine.summary, engine.nodeCount])).toEqual([
      ["E1", "첫 엔진 요약", 3],
      ["E2", "둘째 엔진 요약", 2],
    ]);
    expect(outline.engines[0].topics.map((topic) => [topic.id, topic.nodes.map((entry) => entry.id)])).toEqual([
      ["E1-T1", ["E1-R1", "E1-R3"]],
      ["E1-T2", ["E1-R2"]],
    ]);
    expect(outline.engines[1].loose.map((entry) => entry.id)).toEqual(["E2-R2"]);
    expect(outline.principles.map((entry) => entry.id)).toEqual(["P1"]);
    expect([outline.topicCount, outline.nodeCount, outline.linkCount]).toEqual([3, 6, 5]);
  });

  it("나가는 링크는 종류의 화면 이름과 덧붙임, 받는 링크는 수 — 모양이 어긋난 링크는 세지 않고, 모르는 종류는 글자 그대로 맨 뒤", () => {
    const outline = frameGraphOutline(body);
    const r3 = outline.engines[0].topics[0].nodes[1];
    expect(r3.links).toEqual([
      { to: "E1-R1", type: "REFINES", label: "구체화", note: null },
      { to: "P1", type: "PREMISE", label: "전제", note: null },
    ]);
    const r1 = outline.engines[0].topics[0].nodes[0];
    expect(r1.incoming).toBe(2);
    expect(outline.engines[1].topics[0].nodes[0].links[0]).toEqual({ to: "E1-R1", type: "TENSION", label: "긴장", note: "조정 문장" });
    expect(outline.principles[0].links[0].note).toBeNull();
    expect(outline.linkCounts).toEqual([
      { type: "PREMISE", label: "전제", count: 1 },
      { type: "SUPPORTS", label: "근거", count: 1 },
      { type: "REFINES", label: "구체화", count: 1 },
      { type: "TENSION", label: "긴장", count: 1 },
      { type: "SYNTH_TYPE", label: "SYNTH_TYPE", count: 1 },
    ]);
  });

  it("기본값(늘 전문·두 시장·모든 호출)과 다른 점만 글로", () => {
    const outline = frameGraphOutline(body);
    expect(outline.engines[0].topics[0].nodes[0].marks).toEqual([]);
    expect(outline.engines[0].topics[1].nodes[0].marks).toEqual([
      "조건이 맞을 때만 전문",
      "한국만",
      "전문 제외: 장중 판단·마감 브리핑",
      "조건: SYNTH_CODE",
      "요구 자료: 9b_riskMetrics",
    ]);
  });

  it("문서가 없거나 비었으면 empty — 모양이 어긋난 값에도 던지지 않음", () => {
    for (const value of [undefined, null, {}, "글", [], { nodes: "x", links: 3 }, { schemaVersion: 1, baseVersion: 1, engineSummaries: [], topics: [], nodes: [], links: [] }]) {
      const outline = frameGraphOutline(value);
      expect(outline.empty).toBe(true);
      expect(outline.engines).toEqual([]);
      expect(outline.linkCounts).toEqual([]);
    }
  });
});

describe("프레임 그래프 — 판 이력과 편집본 검사", () => {
  it("판 이력은 최근 판 먼저, 지금 판 표시 — 어긋난 줄은 건너뜀", () => {
    const rows = frameGraphRevRows(
      [
        { rev: 0, baseVersion: 1, mapTokensEst: 0, changelog: "빈 그래프", sourceProposalId: null, createdAtKst: null },
        { rev: 2, baseVersion: 2, mapTokensEst: 120, changelog: "둘째", sourceProposalId: 7, createdAtKst: "2026-12-06 10:00 KST" },
        { rev: "x", baseVersion: 2 },
        null,
      ],
      2,
    );
    expect(rows.map((row) => [row.rev, row.current, row.sourceProposalId, row.mapTokensEst])).toEqual([
      [2, true, 7, 120],
      [0, false, null, 0],
    ]);
    expect(frameGraphRevRows(undefined, null)).toEqual([]);
  });

  it("편집본: JSON 객체이고 네 목록이 있고 바꾼 내용이 있어야 저장 가능 — 크기를 함께 돌려줌", () => {
    const json = JSON.stringify({ schemaVersion: 1, baseVersion: 1, engineSummaries: [], topics: [{}], nodes: [{}, {}], links: [] });
    expect(frameGraphDraftCheck(json, "바꾼 내용")).toMatchObject({ canSave: true, errors: [], counts: { topics: 1, nodes: 2, links: 0 } });
    expect(frameGraphDraftCheck(json, "  ").errors).toEqual(["바꾼 내용(changelog)을 적으세요 — 그래프 판 이력에 남습니다."]);
    expect(frameGraphDraftCheck("", "x").errors[0]).toContain("비어 있습니다");
    expect(frameGraphDraftCheck("{ 깨진", "x").errors[0]).toContain("JSON으로 읽을 수 없습니다");
    expect(frameGraphDraftCheck("[1]", "x").errors[0]).toContain("JSON 객체여야");
    expect(frameGraphDraftCheck('{"nodes":[]}', "x").errors[0]).toContain("engineSummaries·topics·links");
    expect(frameGraphDraftCheck(json, "가".repeat(FRAME_GRAPH_CHANGELOG_LIMIT + 1)).canSave).toBe(false);
    expect(frameGraphDraftCheck(json, "가".repeat(FRAME_GRAPH_CHANGELOG_LIMIT)).canSave).toBe(true);
  });
});
