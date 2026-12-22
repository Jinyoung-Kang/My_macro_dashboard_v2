"use client";

import { MultiLineSeries, SERIES_COLORS } from "@/components/charts";
import { KpiStrip } from "@/components/patterns";
import { EmptyState, ErrorState, Freshness, Loading, Panel } from "@/components/ui";
import { firstLoadPending, useApi } from "@/hooks/useApi";
import { breadthHistoryNote, breadthKpis, breadthKpisPending } from "@/lib/breadth";
import { endpoints } from "@/lib/endpoints";
import { SOURCES } from "@/lib/sources";
import type { BreadthResponse } from "@/lib/types";

const TITLE = "시장 폭 (S&P 500)";

/**
 * 시장 폭 — S&P 500 종목 가운데 20·50·200일선 위에 있는 비율(운영자 전용, ADR 0061). 부르는 쪽(sector/page.tsx)이 운영자일 때만 그립니다.
 *
 * 백엔드는 저장본만 읽으므로 화면을 열어도 수집이 일어나지 않습니다. 하루에 한 번 바뀌는 자료라 화면을 열 때 한 번만 읽습니다.
 */
export function BreadthSection() {
  const read = useApi<BreadthResponse>(endpoints.macro.sectorBreadth);
  const { data, loading, error, reload, refreshError } = read;
  const available = data?.available ? data : null;
  const historyNote = available ? breadthHistoryNote(available.history) : null;

  return (
    <Panel
      region
      title={TITLE}
      count={available?.session ? `${available.session} 세션` : undefined}
      source={SOURCES.tradingView}
      subtitle="20·50·200일 이동평균 위에서 끝난 종목의 비율입니다. 구성 종목과 이동평균은 TradingView 값이고, 미국 장 마감 뒤 하루 한 번 받습니다. 운영자에게만 보입니다."
      actions={<Freshness collectedAt={available?.collectedAtKst} refreshError={refreshError} pending={firstLoadPending(read)} />}
    >
      {firstLoadPending(read) && <KpiStrip label="이동평균선 위에 있는 종목" items={breadthKpisPending()} />}
      {loading && !data && !firstLoadPending(read) && <Loading label="시장 폭을 불러오는 중…" />}
      {error && <ErrorState message={error} onRetry={reload} />}
      {data && !data.available && <EmptyState message={data.reason ?? "아직 자료가 없습니다."} />}
      {available && (
        <>
          <KpiStrip label="이동평균선 위에 있는 종목" items={breadthKpis(available)} />
          <div className="mt-4">
            {historyNote ? (
              <p className="text-sm text-text-2 break-keep">{historyNote}</p>
            ) : (
              <>
                <MultiLineSeries
                  data={available.history.map((day) => ({ ...day }))}
                  series={[
                    { key: "pct20", name: "20일선 위", color: SERIES_COLORS.blue },
                    { key: "pct50", name: "50일선 위", color: SERIES_COLORS.orange },
                    { key: "pct200", name: "200일선 위", color: SERIES_COLORS.green },
                  ]}
                  unit="%"
                  precision={0}
                  domain={[0, 100]}
                  grid
                  ariaLabel="S&P 500 종목 가운데 20·50·200일선 위에 있는 비율 추이"
                />
                <p className="mt-2 text-xs text-text-3 break-keep">수집을 시작한 날부터의 기록입니다. 받지 못한 세션은 빠져 있습니다.</p>
              </>
            )}
          </div>
        </>
      )}
    </Panel>
  );
}
