import type { PaperFrameNodeUsage } from "@/lib/types/paper";

/** 인용 카드의 한 줄 — 노드 번호, 인용한 결정 수, 마지막 인용 거래일. */
export interface FrameCitationRow {
  nodeId: string;
  citedDecisions: number;
  lastCitedOn: string | null;
}

/**
 * 노드별 사용 집계를 인용 카드의 줄로 — 인용한 결정이 하나라도 있는 노드만, 많이 인용된 순(같으면 번호의 자연 순: 원칙 먼저, 엔진·규칙 번호 순).
 * 집계가 없으면 빈 목록입니다.
 */
export function frameCitationRows(usage: Record<string, PaperFrameNodeUsage> | null | undefined): FrameCitationRow[] {
  if (!usage) return [];
  return Object.entries(usage)
    .filter(([, value]) => Number.isFinite(value?.citedDecisions) && value.citedDecisions > 0)
    .map(([nodeId, value]) => ({ nodeId, citedDecisions: value.citedDecisions, lastCitedOn: value.lastCitedOn ?? null }))
    .sort((a, b) => b.citedDecisions - a.citedDecisions || nodeOrder(a.nodeId) - nodeOrder(b.nodeId) || a.nodeId.localeCompare(b.nodeId));
}

/** 번호의 자연 순 — P1 < P2 < … < E1-R1 < E1-R2 < … < E8-R{n}. 모양이 다르면 맨 뒤. */
function nodeOrder(nodeId: string): number {
  const principle = /^P(\d+)$/.exec(nodeId);
  if (principle) return Number(principle[1]);
  const rule = /^E(\d)-R(\d+)$/.exec(nodeId);
  if (rule) return Number(rule[1]) * 10_000 + Number(rule[2]);
  return Number.MAX_SAFE_INTEGER;
}

/** 링크 종류의 화면 이름(ADR 0057 — 그래프 문서의 `links[].type`). 모르는 종류는 받은 글자 그대로 보입니다. */
export const FRAME_LINK_LABELS: Record<string, string> = {
  PREMISE: "전제",
  SUPPORTS: "근거",
  REFINES: "구체화",
  EXAMPLE: "사례",
  FALSIFIER: "반증 조건",
  TENSION: "긴장",
};

/** 호출 종류의 화면 이름(`nodes[].scope.calls`). */
const FRAME_CALL_LABELS: Record<string, string> = {
  DECISION: "정기 결정",
  INTRADAY: "장중 판단",
  REVIEW: "주간 복기",
  BRIEFING: "마감 브리핑",
};
const FRAME_MARKET_LABELS: Record<string, string> = { US: "미국", KR: "한국" };

/** 노드에서 나가는 링크 한 줄. */
export interface FrameGraphLinkView {
  to: string;
  type: string;
  /** 종류의 화면 이름(전제·근거·구체화·사례·반증 조건·긴장). */
  label: string;
  /** 조정 문장·덧붙임(긴장 링크는 반드시 있음). 없으면 null. */
  note: string | null;
}

/** 그래프의 노드 한 줄 — 기본값(늘 전문·두 시장·모든 호출)과 다른 점만 `marks`에 글로 담습니다. */
export interface FrameGraphNodeView {
  id: string;
  title: string;
  marks: string[];
  links: FrameGraphLinkView[];
  /** 이 노드를 가리키는 링크 수. */
  incoming: number;
}

export interface FrameGraphTopicView {
  id: string;
  name: string;
  summary: string;
  nodes: FrameGraphNodeView[];
}

export interface FrameGraphEngineView {
  engine: string;
  summary: string | null;
  topics: FrameGraphTopicView[];
  /** 주제가 없거나 문서에 없는 주제를 가리키는 규칙 노드(검사를 지난 문서에는 없음). */
  loose: FrameGraphNodeView[];
  nodeCount: number;
}

/** 그래프 카드가 그리는 묶음 — 엔진 → 주제 → 노드(나가는 링크 포함), 원칙, 종류별 링크 수. */
export interface FrameGraphOutline {
  /** 요약·주제·노드·링크가 하나도 없는 문서(빈 그래프 — 모든 노드가 기본값). */
  empty: boolean;
  engines: FrameGraphEngineView[];
  principles: FrameGraphNodeView[];
  topicCount: number;
  nodeCount: number;
  linkCount: number;
  linkCounts: { type: string; label: string; count: number }[];
}

function record(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
}

function list(value: unknown): Record<string, unknown>[] {
  return Array.isArray(value) ? value.map(record).filter((item): item is Record<string, unknown> => item !== null) : [];
}

function text(value: unknown): string | null {
  return typeof value === "string" && value.trim() !== "" ? value : null;
}

function strings(value: unknown): string[] {
  return Array.isArray(value) ? value.filter((item): item is string => typeof item === "string") : [];
}

/** 기본값과 다른 점 — 조건부 전문, 빠진 시장·호출 종류, 조건 코드, 요구 자료. */
function nodeMarks(node: Record<string, unknown>): string[] {
  const marks: string[] = [];
  if (node.load === "ON_TRIGGER") marks.push("조건이 맞을 때만 전문");
  const scope = record(node.scope);
  if (scope) {
    const markets = strings(scope.markets);
    const missingMarkets = Object.keys(FRAME_MARKET_LABELS).filter((market) => !markets.includes(market));
    if (Array.isArray(scope.markets) && missingMarkets.length > 0 && markets.length > 0) {
      marks.push(`${markets.map((market) => FRAME_MARKET_LABELS[market] ?? market).join("·")}만`);
    }
    const calls = strings(scope.calls);
    const missingCalls = Object.keys(FRAME_CALL_LABELS).filter((call) => !calls.includes(call));
    if (Array.isArray(scope.calls) && missingCalls.length > 0) {
      marks.push(`전문 제외: ${missingCalls.map((call) => FRAME_CALL_LABELS[call]).join("·")}`);
    }
  }
  const applies = strings(node.appliesWhen);
  if (applies.length > 0) marks.push(`조건: ${applies.join("·")}`);
  const requires = strings(node.requires);
  if (requires.length > 0) marks.push(`요구 자료: ${requires.join("·")}`);
  return marks;
}

/**
 * 그래프 문서(`current.body`)를 화면 묶음으로 — 모양이 어긋난 항목은 건너뜁니다(서버가 검사를 지난 문서만 저장하지만, 화면은 받은 글을 믿지 않음).
 * 엔진은 번호 순, 주제와 노드는 문서 순입니다. 문서가 없거나 비었으면 `empty`.
 */
export function frameGraphOutline(body: unknown): FrameGraphOutline {
  const doc = record(body) ?? {};
  const topics = list(doc.topics);
  const nodes = list(doc.nodes);
  const links = list(doc.links);
  const summaries = new Map<string, string>();
  for (const item of list(doc.engineSummaries)) {
    const engine = text(item.engine);
    const summary = text(item.summary);
    if (engine && summary) summaries.set(engine, summary);
  }

  const outgoing = new Map<string, FrameGraphLinkView[]>();
  const incoming = new Map<string, number>();
  const typeCounts = new Map<string, number>();
  let linkCount = 0;
  for (const link of links) {
    const from = text(link.from);
    const to = text(link.to);
    const type = text(link.type);
    if (!from || !to || !type) continue;
    linkCount += 1;
    typeCounts.set(type, (typeCounts.get(type) ?? 0) + 1);
    incoming.set(to, (incoming.get(to) ?? 0) + 1);
    const row = { to, type, label: FRAME_LINK_LABELS[type] ?? type, note: text(link.note) };
    outgoing.set(from, [...(outgoing.get(from) ?? []), row]);
  }

  const views: { view: FrameGraphNodeView; topic: string | null }[] = [];
  for (const node of nodes) {
    const id = text(node.id);
    if (!id) continue;
    views.push({
      view: { id, title: text(node.title) ?? id, marks: nodeMarks(node), links: outgoing.get(id) ?? [], incoming: incoming.get(id) ?? 0 },
      topic: text(node.topic),
    });
  }

  const engineIds = new Set<string>(summaries.keys());
  const topicViews: FrameGraphTopicView[] = [];
  for (const topic of topics) {
    const id = text(topic.id);
    if (!id) continue;
    topicViews.push({
      id,
      name: text(topic.name) ?? id,
      summary: text(topic.summary) ?? "",
      nodes: views.filter((entry) => entry.topic === id).map((entry) => entry.view),
    });
    engineIds.add(engineOf(id));
  }
  const topicIds = new Set(topicViews.map((topic) => topic.id));
  const principles = views.filter((entry) => /^P\d+$/.test(entry.view.id)).map((entry) => entry.view);
  const rules = views.filter((entry) => !/^P\d+$/.test(entry.view.id));
  for (const entry of rules) engineIds.add(engineOf(entry.view.id));

  const engines: FrameGraphEngineView[] = [...engineIds]
    .filter((engine) => /^E\d$/.test(engine))
    .sort()
    .map((engine) => {
      const own = topicViews.filter((topic) => engineOf(topic.id) === engine);
      const loose = rules
        .filter((entry) => engineOf(entry.view.id) === engine && (entry.topic === null || !topicIds.has(entry.topic)))
        .map((entry) => entry.view);
      return {
        engine,
        summary: summaries.get(engine) ?? null,
        topics: own,
        loose,
        nodeCount: own.reduce((sum, topic) => sum + topic.nodes.length, 0) + loose.length,
      };
    });

  const order = Object.keys(FRAME_LINK_LABELS);
  const linkCounts = [...typeCounts.entries()]
    .map(([type, count]) => ({ type, label: FRAME_LINK_LABELS[type] ?? type, count }))
    .sort((a, b) => rank(order, a.type) - rank(order, b.type) || a.type.localeCompare(b.type));

  return {
    empty: summaries.size === 0 && topicViews.length === 0 && views.length === 0 && linkCount === 0,
    engines,
    principles,
    topicCount: topicViews.length,
    nodeCount: views.length,
    linkCount,
    linkCounts,
  };
}

/** 번호의 엔진 부분 — `E3-T2`·`E3-R14` → `E3`. */
function engineOf(id: string): string {
  return id.split("-")[0];
}

function rank(order: string[], type: string): number {
  const index = order.indexOf(type);
  return index < 0 ? order.length : index;
}

/** 그래프 변경 기록의 길이 상한(서버 `FrameGraphService.CHANGELOG_MAX`와 같음 — 서버가 다시 검사). */
export const FRAME_GRAPH_CHANGELOG_LIMIT = 10_000;

/** 그래프 판 이력의 한 줄. */
export interface FrameGraphRevRow {
  rev: number;
  baseVersion: number;
  mapTokensEst: number | null;
  changelog: string;
  /** 제안 승인으로 생긴 판이면 그 제안 번호(수동 편집·시드는 null). */
  sourceProposalId: number | null;
  createdAtKst: string | null;
  current: boolean;
}

/** 그래프 판 목록을 최근 판 먼저로 — 모양이 어긋난 줄은 건너뜁니다. */
export function frameGraphRevRows(revs: unknown, currentRev: number | null | undefined): FrameGraphRevRow[] {
  return list(revs)
    .filter((row) => Number.isInteger(row.rev) && Number.isInteger(row.baseVersion))
    .map((row) => ({
      rev: row.rev as number,
      baseVersion: row.baseVersion as number,
      mapTokensEst: typeof row.mapTokensEst === "number" && Number.isFinite(row.mapTokensEst) ? row.mapTokensEst : null,
      changelog: text(row.changelog) ?? "",
      sourceProposalId: Number.isInteger(row.sourceProposalId) ? (row.sourceProposalId as number) : null,
      createdAtKst: text(row.createdAtKst),
      current: row.rev === currentRev,
    }))
    .sort((a, b) => b.rev - a.rev);
}

/** 그래프 편집본(JSON 글과 변경 기록)을 보내기 전에 본 결과 — 형식만 봅니다(번호·순환 같은 교차 규칙은 서버가 검사해 문구로 돌려줌). */
export interface FrameGraphDraftCheck {
  /** 읽어 낸 문서(JSON이 아니거나 객체가 아니면 null). */
  body: unknown | null;
  errors: string[];
  canSave: boolean;
  /** 읽어 낸 문서의 크기(주제·노드·링크 수) — 저장 확인 문구에 씁니다. 못 읽었으면 null. */
  counts: { topics: number; nodes: number; links: number } | null;
}

export function frameGraphDraftCheck(json: string, changelog: string): FrameGraphDraftCheck {
  const errors: string[] = [];
  let body: unknown | null = null;
  let counts: FrameGraphDraftCheck["counts"] = null;
  if (json.trim() === "") {
    errors.push("그래프 문서(JSON)가 비어 있습니다.");
  } else {
    try {
      const parsed: unknown = JSON.parse(json);
      const doc = record(parsed);
      if (!doc) {
        errors.push("그래프 문서는 JSON 객체여야 합니다({ … }).");
      } else {
        body = parsed;
        const missing = ["engineSummaries", "topics", "nodes", "links"].filter((key) => !Array.isArray(doc[key]));
        if (missing.length > 0) errors.push(`목록이어야 하는 칸이 없거나 목록이 아닙니다: ${missing.join("·")}`);
        else counts = { topics: (doc.topics as unknown[]).length, nodes: (doc.nodes as unknown[]).length, links: (doc.links as unknown[]).length };
      }
    } catch (error) {
      errors.push(`JSON으로 읽을 수 없습니다 — ${error instanceof Error ? error.message : "형식 오류"}`);
    }
  }
  const changes = changelog.trim();
  if (changes === "") errors.push("바꾼 내용(changelog)을 적으세요 — 그래프 판 이력에 남습니다.");
  else if ([...changes].length > FRAME_GRAPH_CHANGELOG_LIMIT) {
    errors.push(`바꾼 내용(changelog)은 ${FRAME_GRAPH_CHANGELOG_LIMIT.toLocaleString("ko-KR")}자 이내여야 합니다.`);
  }
  return { body, errors, canSave: errors.length === 0, counts };
}

/** 펼치기 스위치 값의 화면 이름(설정 frameActivation·kr.frameActivation). 모르는 값은 받은 글자 그대로. */
export const FRAME_ACTIVATION_MODE_LABELS: Record<string, string> = {
  OFF: "끔(OFF)",
  SHADOW: "기록만(SHADOW)",
  ON: "켬(ON)",
};

const FRAME_BOOK_LABELS: Record<string, string> = {
  claude: "미국 Claude 계좌1",
  claude2: "미국 Claude 계좌2",
  kr_claude: "한국 Claude 계좌1",
  kr_claude2: "한국 Claude 계좌2",
};

/** 그림자 기록 줄에 적는 '전문이 아니었을 번호'의 수 — 나머지는 '외 N개'. */
const UNCOVERED_SHOWN = 8;

/** 펼치기 보고의 한 줄(이름·값·덧붙임). */
export interface FrameActivationLine {
  key: string;
  label: string;
  value: string;
  note?: string;
}

/** 펼치기 보고의 화면 모양 — 시장별 스위치 줄, 예산, 미리보기 줄, 그림자 기록 줄. */
export interface FrameActivationReport {
  markets: FrameActivationLine[];
  /** 지도 모드로 보내는 계좌가 하나라도 있는가(스위치 ON + 계좌 지정). */
  mapping: boolean;
  budget: number | null;
  preview: FrameActivationLine[];
  shadow: FrameActivationLine[];
  /** 읽은 그림자 기록 수와 상한(서버가 보내지 않으면 null). */
  shadowRecords: number | null;
  shadowLimit: number | null;
}

const COUNT_TEXT = (value: number) => value.toLocaleString("ko-KR");

function int(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) && Number.isInteger(value) && value >= 0 ? value : null;
}

function bookCallLabel(book: string, call: string): string {
  return `${FRAME_BOOK_LABELS[book] ?? book} · ${FRAME_CALL_LABELS[call] ?? call}`;
}

/**
 * 펼치기 보고(GET /api/paper/framework/graph의 `activation`)를 화면 줄로 — 응답을 그대로 믿지 않고, 숫자가 아닌 칸이 있는 줄은 뺍니다(없는 숫자를
 * 만들지 않음). 보고가 없으면(옛 백엔드) null.
 *
 * <ul>
 *   <li>미리보기: `전체 로드 어림 A토큰 → 지도 모드 어림 B토큰(차이)`와 전문·연결·제목만·예산 초과·범위 밖 규칙 수</li>
 *   <li>그림자 기록: 결정 수와, 근거 번호를 적은 결정이 있으면 적힌 번호 가운데 지도 모드였어도 전문이었을 수 — 적은 결정이 없으면 비율을 적지 않습니다</li>
 * </ul>
 */
export function frameActivationReport(activation: unknown): FrameActivationReport | null {
  if (typeof activation !== "object" || activation === null) return null;
  const source = activation as Record<string, unknown>;
  const markets: FrameActivationLine[] = [];
  let mapping = false;
  for (const row of list(source.markets)) {
    const market = text(row.market);
    const mode = text(row.mode);
    if (!market || !mode) continue;
    const book = text(row.book) ?? "NONE";
    const chosen = book !== "NONE";
    if (mode === "ON" && chosen) mapping = true;
    markets.push({
      key: market,
      label: `${FRAME_MARKET_LABELS[market] ?? market} 펼치기`,
      value: FRAME_ACTIVATION_MODE_LABELS[mode] ?? mode,
      note:
        mode === "ON"
          ? chosen
            ? `지도 모드로 보내는 계좌: ${FRAME_BOOK_LABELS[book] ?? book} — 그 시장의 다른 Claude 계좌는 지금 그대로 보내고 기록만 남깁니다.`
            : "지도 모드로 보내는 계좌가 없습니다(NONE) — 기록만 남기는 것과 같습니다."
          : mode === "SHADOW"
            ? "지금 그대로 보내고, 켰다면 무엇을 전문으로 실었을지만 결정마다 기록합니다."
            : "그래프를 읽지 않습니다(지금 그대로).",
    });
  }
  const preview: FrameActivationLine[] = [];
  for (const row of list(source.preview)) {
    const book = text(row.book);
    const call = text(row.call);
    const full = int(row.fullTokensEst);
    const map = int(row.mapTokensEst);
    const counts = [row.core, row.triggered, row.linked, row.stubs, row.cut, row.outOfScope].map(int);
    if (!book || !call || full === null || map === null || counts.some((value) => value === null)) continue;
    const [core, triggered, linked, stubs, cut, outOfScope] = counts as number[];
    const diff = map - full;
    const expanded = triggered + linked;
    preview.push({
      key: `${book} ${call}`,
      label: bookCallLabel(book, call),
      value: `전체 로드 어림 ${COUNT_TEXT(full)}토큰 → 지도 모드 어림 ${COUNT_TEXT(map)}토큰(${diff > 0 ? "+" : diff < 0 ? "−" : "±"}${COUNT_TEXT(Math.abs(diff))})`,
      note: `늘 싣는 규칙 ${COUNT_TEXT(core)} · 조건·연결로 실은 규칙 ${COUNT_TEXT(expanded)} · 제목만 ${COUNT_TEXT(stubs)} · 예산 초과 ${COUNT_TEXT(cut)} · 범위 밖 ${COUNT_TEXT(outOfScope)}`,
    });
  }
  const shadowSource = typeof source.shadow === "object" && source.shadow !== null ? (source.shadow as Record<string, unknown>) : {};
  const shadow: FrameActivationLine[] = [];
  for (const row of list(shadowSource.rows)) {
    const book = text(row.book);
    const call = text(row.call);
    const decisions = int(row.decisions);
    const citing = int(row.citingDecisions);
    const cited = int(row.cited);
    const covered = int(row.covered);
    if (!book || !call || decisions === null || citing === null || cited === null || covered === null || covered > cited) continue;
    const uncovered = list(row.uncovered)
      .map((one) => ({ node: text(one.node), count: int(one.count) }))
      .filter((one): one is { node: string; count: number } => one.node !== null && one.count !== null && one.count > 0);
    let note: string;
    if (cited === 0) {
      note = "근거 번호를 적은 결정이 없어 비율을 셀 수 없습니다(인용 칸을 켠 한국 정기 결정만 번호를 적습니다).";
    } else {
      const percent = Math.round((covered / cited) * 100);
      note = `적힌 번호 ${COUNT_TEXT(cited)}개 가운데 지도 모드였어도 전문 ${COUNT_TEXT(covered)}개(${percent}%)`;
      if (uncovered.length > 0) {
        const shown = uncovered.slice(0, UNCOVERED_SHOWN).map((one) => `${one.node} ×${COUNT_TEXT(one.count)}`).join(" · ");
        const rest = uncovered.length - UNCOVERED_SHOWN;
        note += ` — 전문이 아니었을 번호: ${shown}${rest > 0 ? ` 외 ${COUNT_TEXT(rest)}개` : ""}`;
      }
    }
    shadow.push({
      key: `${book} ${call}`,
      label: bookCallLabel(book, call),
      value: `결정 ${COUNT_TEXT(decisions)}건 · 근거 번호를 적은 결정 ${COUNT_TEXT(citing)}건`,
      note,
    });
  }
  return {
    markets,
    mapping,
    budget: int(source.budget),
    preview,
    shadow,
    shadowRecords: int(shadowSource.records),
    shadowLimit: int(shadowSource.limit),
  };
}

/** 어긋남 줄과 닿지 않는 규칙 줄에 번호를 적는 최대 개수 — 넘는 만큼은 '외 n개'로 줄입니다. */
export const FRAME_GRAPH_DRIFT_IDS_SHOWN = 12;

/** 번호 목록을 괄호 안 글로 — 받은 순서로 {@link FRAME_GRAPH_DRIFT_IDS_SHOWN}개까지, 나머지는 '외 n개'. */
function shownIds(ids: string[]): string {
  const rest = ids.length - FRAME_GRAPH_DRIFT_IDS_SHOWN;
  return `${ids.slice(0, FRAME_GRAPH_DRIFT_IDS_SHOWN).join(" · ")}${rest > 0 ? ` 외 ${COUNT_TEXT(rest)}개` : ""}`;
}

/** 그래프 어긋남 한 줄(카드 맨 위) — 무엇이 어긋났는지(`text`)와 그 뜻(`note`). */
export interface FrameGraphDrift {
  text: string;
  note: string;
  /** 노드 없는 번호의 수. */
  count: number;
}

/**
 * 그래프가 프레임 판을 따라오지 못한 곳 — 서버가 보낸 '본문에는 있는데 그래프에 노드가 없는 번호'(`unmappedNodes`)를 한 줄로.
 * 어긋날 때만 값이 있습니다: 칸이 없거나(옛 백엔드) 0개이거나 그래프가 비어 있으면(모든 번호가 기본값이라는 글이 따로 있음) null.
 * 판 번호는 그래프 응답의 것을 씁니다(프레임 응답과는 요청이 따로라 승인 직후 잠깐 다를 수 있음). 번호는 받은 순서(본문 순서)대로
 * {@link FRAME_GRAPH_DRIFT_IDS_SHOWN}개까지 적습니다.
 */
export function frameGraphDrift(input: {
  frameVersion: unknown;
  baseVersion: unknown;
  unmappedNodes: unknown;
  graphEmpty: boolean;
}): FrameGraphDrift | null {
  if (!Array.isArray(input.unmappedNodes) || input.graphEmpty) return null;
  const ids = strings(input.unmappedNodes);
  if (ids.length === 0) return null;
  const kind = ids.some((id) => id.startsWith("P")) ? "원칙·규칙" : "규칙";
  const frame = int(input.frameVersion);
  const base = int(input.baseVersion);
  const head = [frame === null ? null : `프레임 v${frame}`, base === null ? null : `그래프 기준 판 ${base}`].filter((part) => part !== null).join(" · ");
  const body = `노드 없는 ${kind} ${COUNT_TEXT(ids.length)}개(${shownIds(ids)})`;
  return {
    text: head ? `${head} — ${body}` : body,
    note: `노드 없는 ${kind}은 늘 전문으로 실려 Claude가 읽는 글은 같지만, 지도의 규칙 수·제목·링크에서는 빠집니다 — 아래 그래프 편집에서 노드를 더하면 맞춰집니다.`,
    count: ids.length,
  };
}

/** 지도 모드에서 닿지 않는 규칙 한 줄 — 어느 규칙인지(`text`)와 그 뜻(`note`). */
export interface FrameGraphUnreachable {
  text: string;
  note: string;
  /** 닿지 않는 규칙의 수. */
  count: number;
}

/**
 * 지도 모드의 어느 호출에도 전문으로 실리지 않는 규칙(서버의 `unreachableNodes` — 조건이 모두 켜지고 예산이 넉넉해도 그런 것만)을 한 줄로(QA-1134).
 * 노드가 없는 번호를 알리는 어긋남 줄({@link frameGraphDrift})과는 다른 사실이라 따로 냅니다. 칸이 없거나(옛 백엔드) 0개면 null.
 */
export function frameGraphUnreachable(unreachableNodes: unknown): FrameGraphUnreachable | null {
  const ids = strings(unreachableNodes);
  if (ids.length === 0) return null;
  return {
    text: `지도 모드의 결정·장중 판단 어디에도 전문으로 실리지 않는 규칙 ${COUNT_TEXT(ids.length)}개(${shownIds(ids)})`,
    note:
      "조건이 모두 켜지고 펼치기 예산이 넉넉해도 그렇습니다 — 지도 모드로 보내는 계좌에는 제목만 실리거나 아예 빠집니다(전체 로드로 보내는 호출에는 그대로 실림). "
      + "아래 그래프 편집에서 늘 전문으로 되돌리거나, 같은 시장·호출에 늘 전문으로 실리는 원칙·규칙에서 전제·구체화·반증 조건·긴장 링크를 바로 잇거나(연결로만 실리는 규칙에서 이으면 닿지 않음), 범위를 넓히면 없어집니다.",
    count: ids.length,
  };
}
