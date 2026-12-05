"use client";

import { type PropertyItem, PropertyList } from "@/components/patterns";
import { Callout, ErrorState, Loading, Panel } from "@/components/ui";
import { useApi } from "@/hooks/useApi";
import { endpoints } from "@/lib/endpoints";
import { PAPER_SOURCES } from "@/lib/paper";
import { frameCitationRows } from "@/lib/paperFrameGraph";
import type { PaperFrameGraphResponse } from "@/lib/types/paper";

/**
 * 규칙 인용 카드(ADR 0057) — 결정 응답이 근거로 적은 원칙·규칙 번호를 노드별로 센 것과 그래프 판·문장 안 참조 수. 읽기만 합니다.
 * 인용은 응답이 스스로 적은 것이라, 적히지 않은 규칙이 쓰이지 않았다는 뜻은 아닙니다(카드에 그대로 적음).
 */
export function FrameCitationsCard({ totalNodes }: { totalNodes: number | null }) {
  const graph = useApi<PaperFrameGraphResponse>(endpoints.paper.frameGraph);
  return (
    <Panel
      title="규칙 인용"
      subtitle="결정 응답이 근거로 적은 원칙·규칙 번호(인용한 결정 수) — 한국 결정의 인용 칸 스위치(kr.frameRefs)를 켠 동안에만 쌓입니다."
      source={PAPER_SOURCES.framework}
    >
      {graph.loading && !graph.data && <Loading label="인용 기록을 읽는 중…" />}
      {graph.error && <ErrorState message={graph.error} onRetry={graph.reload} />}
      {graph.data && !graph.data.available && <Callout tone="warn">인용 기록을 읽을 수 없습니다.</Callout>}
      {graph.data?.available && graph.data.graphReady === false && (
        <Callout tone="neutral">그래프·인용 표가 아직 없습니다(스키마 적용 전) — 프레임의 다른 기능은 그대로입니다.</Callout>
      )}
      {graph.data?.available && graph.data.graphReady !== false && <Body data={graph.data} totalNodes={totalNodes} />}
    </Panel>
  );
}

function Body({ data, totalNodes }: { data: PaperFrameGraphResponse; totalNodes: number | null }) {
  const rows = frameCitationRows(data.usage);
  const summary: PropertyItem[] = [
    { label: "인용된 원칙·규칙", value: totalNodes === null ? `${rows.length.toLocaleString("ko-KR")}개` : `${rows.length.toLocaleString("ko-KR")}개 / 전체 ${totalNodes.toLocaleString("ko-KR")}개` },
    { label: "그래프 판", value: data.current ? `rev ${data.current.rev}(프레임 v${data.current.baseVersion} 기준)` : null, emptyReason: "아직 없음" },
    { label: "문장 안 참조", value: data.textRefs ? `${data.textRefs.length.toLocaleString("ko-KR")}쌍` : null, emptyReason: "서버가 보내지 않음" },
  ];
  const items: PropertyItem[] = rows.map((row) => ({
    label: row.nodeId,
    key: row.nodeId,
    value: `${row.citedDecisions.toLocaleString("ko-KR")}건`,
    note: row.lastCitedOn ? `마지막 인용 ${row.lastCitedOn}` : undefined,
  }));
  return (
    <div className="space-y-3">
      <PropertyList items={summary} dense />
      <p className="text-caption text-text-2">
        인용은 응답이 스스로 적은 것입니다 — 적히지 않은 규칙이 결정에 쓰이지 않았다는 뜻은 아닙니다.
      </p>
      {items.length === 0 ? (
        <p className="text-sm text-text-3">아직 인용 기록이 없습니다.</p>
      ) : (
        <PropertyList items={items} dense />
      )}
    </div>
  );
}
