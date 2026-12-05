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
