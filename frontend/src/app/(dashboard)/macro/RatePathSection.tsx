"use client";

import { EmptyState, ErrorState, Loading, Panel } from "@/components/ui";
import { useApi } from "@/hooks/useApi";
import { endpoints } from "@/lib/endpoints";
import { SOURCES } from "@/lib/sources";
import type { RatePathResponse } from "@/lib/types";

/**
 * 금리 경로 — 연방기금선물로 계산한 달마다의 평균 실효금리(운영자 전용, ADR 0061).
 *
 * 지금은 자리만 있습니다. 백엔드가 아직 늘 `available: false`로 답해 '자료 없음'만 보이고, 표와 그래프는 자료를 받는 작업이 여기에 채웁니다.
 * 백엔드는 저장본만 읽으므로 화면을 열어도 수집이 일어나지 않습니다. 하루에 한 번 바뀌는 자료라 화면을 열 때 한 번만 읽습니다.
 */
export function RatePathSection() {
  const { data, loading, error, reload } = useApi<RatePathResponse>(endpoints.macro.ratePath);

  return (
    <Panel
      region
      title="금리 경로"
      source={SOURCES.fedFundsFutures}
      subtitle="연방기금선물 종가로 계산한 달마다의 평균 실효금리입니다. 확률이나 연준의 예측이 아닙니다. 운영자에게만 보입니다."
    >
      {loading && !data && <Loading label="금리 경로를 불러오는 중…" />}
      {error && <ErrorState message={error} onRetry={reload} />}
      {data && !data.available && <EmptyState message={data.reason ?? "아직 자료가 없습니다."} />}
    </Panel>
  );
}
