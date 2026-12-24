import { describe, expect, it } from "vitest";
import {
  FRAME_GRAPH_CHANGELOG_LIMIT,
  frameActivationReport,
  frameCitationRows,
  frameGraphDraftCheck,
  frameGraphDrift,
  frameGraphOutline,
  frameGraphRevRows,
  frameGraphUnreachable,
} from "@/lib/paperFrameGraph";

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

describe("프레임 그래프 — 조건부 펼치기 보고(ADR 0057 단계 3)", () => {
  const preview = (over: Record<string, unknown> = {}) => ({
    book: "kr_claude2", call: "DECISION", freeTiming: true, fullTokensEst: 1200, mapTokensEst: 1350,
    core: 10, triggered: 2, linked: 1, stubs: 3, cut: 0, outOfScope: 4, ...over,
  });

  it("보고가 없으면(옛 백엔드) null, 빈 보고는 빈 줄", () => {
    expect(frameActivationReport(undefined)).toBeNull();
    expect(frameActivationReport(null)).toBeNull();
    expect(frameActivationReport("OFF")).toBeNull();
    expect(frameActivationReport({})).toEqual({
      markets: [], mapping: false, budget: null, preview: [], shadow: [], shadowRecords: null, shadowLimit: null,
    });
  });

  it("시장 줄: 스위치 값의 이름과 그 값이 뜻하는 것 — 켬 + 계좌 없음은 지도 모드가 아님", () => {
    const report = frameActivationReport({
      markets: [
        { market: "US", mode: "OFF", book: "NONE" },
        { market: "KR", mode: "ON", book: "kr_claude2" },
      ],
      budget: 8000,
    });
    expect(report?.markets.map((line) => [line.label, line.value])).toEqual([
      ["미국 펼치기", "끔(OFF)"],
      ["한국 펼치기", "켬(ON)"],
    ]);
    expect(report?.markets[0].note).toContain("그래프를 읽지 않습니다");
    expect(report?.markets[1].note).toContain("지도 모드로 보내는 계좌: 한국 Claude 계좌2");
    expect(report?.mapping).toBe(true);
    expect(report?.budget).toBe(8000);

    const none = frameActivationReport({ markets: [{ market: "KR", mode: "ON", book: "NONE" }, { market: "US", mode: "SHADOW" }, { mode: "ON" }] });
    expect(none?.mapping).toBe(false);
    expect(none?.markets).toHaveLength(2);
    expect(none?.markets[0].note).toContain("지도 모드로 보내는 계좌가 없습니다(NONE)");
    expect(none?.markets[1].note).toContain("기록합니다");
    // 모르는 값은 받은 글자 그대로.
    expect(frameActivationReport({ markets: [{ market: "JP", mode: "HALF", book: "x" }] })?.markets[0]).toMatchObject({ label: "JP 펼치기", value: "HALF" });
  });

  it("미리보기 줄: 전체 로드 → 지도 모드 어림과 차이의 부호, 규칙 수 — 숫자가 아닌 칸이 있는 줄은 뺌", () => {
    const report = frameActivationReport({
      preview: [
        preview(),
        preview({ call: "INTRADAY", fullTokensEst: 1200, mapTokensEst: 900 }),
        preview({ book: "claude", fullTokensEst: 700, mapTokensEst: 700 }),
        preview({ book: "claude2", mapTokensEst: null }),
        preview({ book: "kr_claude", cut: "0" }),
        preview({ book: "kr_claude", fullTokensEst: -1 }),
        { call: "DECISION" },
      ],
    });
    expect(report?.preview).toEqual([
      {
        key: "kr_claude2 DECISION",
        label: "한국 Claude 계좌2 · 정기 결정",
        value: "전체 로드 어림 1,200토큰 → 지도 모드 어림 1,350토큰(+150)",
        note: "늘 싣는 규칙 10 · 조건·연결로 실은 규칙 3 · 제목만 3 · 예산 초과 0 · 범위 밖 4",
      },
      expect.objectContaining({ key: "kr_claude2 INTRADAY", value: "전체 로드 어림 1,200토큰 → 지도 모드 어림 900토큰(−300)" }),
      expect.objectContaining({ key: "claude DECISION", value: "전체 로드 어림 700토큰 → 지도 모드 어림 700토큰(±0)" }),
    ]);
  });

  it("그림자 기록 줄: 적힌 번호 가운데 전문이었을 수와 비율, 전문이 아니었을 번호는 여덟 개까지 — 적은 결정이 없으면 비율을 적지 않음", () => {
    const uncovered = Array.from({ length: 10 }, (_, index) => ({ node: `E1-R${index + 1}`, count: 10 - index }));
    const report = frameActivationReport({
      shadow: {
        records: 12, limit: 500,
        rows: [
          { book: "kr_claude2", call: "DECISION", decisions: 5, citingDecisions: 3, cited: 40, covered: 30, uncovered },
          { book: "kr_claude2", call: "INTRADAY", decisions: 7, citingDecisions: 0, cited: 0, covered: 0, uncovered: [] },
          { book: "kr_claude", call: "DECISION", decisions: 2, citingDecisions: 1, cited: 3, covered: 3, uncovered: [{ node: "E1-R1", count: 0 }, { count: 2 }] },
          { book: "claude", call: "DECISION", decisions: 1, citingDecisions: 1, cited: 2, covered: 3, uncovered: [] },
          { book: "claude2", call: "DECISION", decisions: 1, citingDecisions: 1, cited: null, covered: 0 },
        ],
      },
    });
    expect(report?.shadowRecords).toBe(12);
    expect(report?.shadowLimit).toBe(500);
    expect(report?.shadow.map((line) => line.key)).toEqual(["kr_claude2 DECISION", "kr_claude2 INTRADAY", "kr_claude DECISION"]);
    expect(report?.shadow[0].value).toBe("결정 5건 · 근거 번호를 적은 결정 3건");
    expect(report?.shadow[0].note).toBe(
      "적힌 번호 40개 가운데 지도 모드였어도 전문 30개(75%) — 전문이 아니었을 번호: E1-R1 ×10 · E1-R2 ×9 · E1-R3 ×8 · E1-R4 ×7 · E1-R5 ×6 · E1-R6 ×5 · E1-R7 ×4 · E1-R8 ×3 외 2개",
    );
    expect(report?.shadow[1].note).toContain("비율을 셀 수 없습니다");
    expect(report?.shadow[1].note).not.toContain("%");
    expect(report?.shadow[2].note).toBe("적힌 번호 3개 가운데 지도 모드였어도 전문 3개(100%)");
  });
});

describe("프레임 그래프 — 어긋남 줄(노드 없는 번호)", () => {
  const base = { frameVersion: 22, baseVersion: 21, graphEmpty: false };

  it("노드 없는 규칙이 있으면 '프레임 v N · 그래프 기준 판 M — 노드 없는 규칙 K개(번호들)'", () => {
    const drift = frameGraphDrift({ ...base, unmappedNodes: ["E6-R33"] });
    expect(drift?.text).toBe("프레임 v22 · 그래프 기준 판 21 — 노드 없는 규칙 1개(E6-R33)");
    expect(drift?.note).toContain("Claude가 읽는 글은 같지만");
    expect(drift?.count).toBe(1);
  });

  it("0개·칸 없음(옛 백엔드)·빈 그래프에서는 아무것도 없다", () => {
    expect(frameGraphDrift({ ...base, unmappedNodes: [] })).toBeNull();
    expect(frameGraphDrift({ ...base, unmappedNodes: undefined })).toBeNull();
    expect(frameGraphDrift({ ...base, unmappedNodes: "E6-R33" })).toBeNull();
    expect(frameGraphDrift({ ...base, unmappedNodes: ["P1", "E1-R1"], graphEmpty: true })).toBeNull();
  });

  it("원칙이 섞이면 '원칙·규칙'으로 적고, 번호는 받은 순서로 12개까지 — 나머지는 '외 n개'", () => {
    const mixed = frameGraphDrift({ ...base, unmappedNodes: ["P14", "E1-R30"] });
    expect(mixed?.text).toBe("프레임 v22 · 그래프 기준 판 21 — 노드 없는 원칙·규칙 2개(P14 · E1-R30)");
    expect(mixed?.note).toContain("노드 없는 원칙·규칙은");

    const many = frameGraphDrift({ ...base, unmappedNodes: Array.from({ length: 15 }, (_, index) => `E3-R${index + 1}`) });
    expect(many?.count).toBe(15);
    expect(many?.text).toContain("노드 없는 규칙 15개(E3-R1 · E3-R2 · ");
    expect(many?.text).toContain("E3-R12 외 3개)");
    expect(many?.text).not.toContain("E3-R13");
  });

  it("기준 판이 지금 판과 같아도 빠진 노드는 적고, 판 번호를 모르면 번호 없이 적는다", () => {
    expect(frameGraphDrift({ frameVersion: 22, baseVersion: 22, graphEmpty: false, unmappedNodes: ["E2-R5"] })?.text)
      .toBe("프레임 v22 · 그래프 기준 판 22 — 노드 없는 규칙 1개(E2-R5)");
    expect(frameGraphDrift({ frameVersion: undefined, baseVersion: null, graphEmpty: false, unmappedNodes: ["E2-R5", 7, null] })?.text)
      .toBe("노드 없는 규칙 1개(E2-R5)");
  });
});

describe("프레임 그래프 — 닿지 않는 규칙 줄(QA-1134)", () => {
  it("지도 모드의 어느 호출에도 전문이 없는 규칙이 있으면 개수와 번호를 한 줄로 — 전체 로드 호출에는 그대로 실린다고 함께 적는다", () => {
    const line = frameGraphUnreachable(["E1-R3", "E1-R4"]);
    expect(line?.text).toBe("지도 모드의 결정·장중 판단 어디에도 전문으로 실리지 않는 규칙 2개(E1-R3 · E1-R4)");
    expect(line?.note).toContain("제목만 실리거나 아예 빠집니다(전체 로드로 보내는 호출에는 그대로 실림)");
    expect(line?.note).toContain("바로 잇거나(연결로만 실리는 규칙에서 이으면 닿지 않음)");
    expect(line?.count).toBe(2);
  });

  it("0개이거나 칸이 없거나(옛 백엔드) 목록이 아니면 아무것도 없다", () => {
    expect(frameGraphUnreachable([])).toBeNull();
    expect(frameGraphUnreachable(undefined)).toBeNull();
    expect(frameGraphUnreachable(null)).toBeNull();
    expect(frameGraphUnreachable("E1-R3")).toBeNull();
    expect(frameGraphUnreachable([7, null])).toBeNull();
  });

  it("번호는 받은 순서로 12개까지 — 나머지는 '외 n개'", () => {
    const many = frameGraphUnreachable(Array.from({ length: 16 }, (_, index) => `E3-R${index + 1}`));
    expect(many?.count).toBe(16);
    expect(many?.text).toContain("규칙 16개(E3-R1 · E3-R2 · ");
    expect(many?.text).toContain("E3-R12 외 4개)");
    expect(many?.text).not.toContain("E3-R13");
  });
});
