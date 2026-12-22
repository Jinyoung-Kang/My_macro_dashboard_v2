"use client";

import { MultiLineSeries, SERIES_COLORS } from "@/components/charts";
import { type Column, DataTable, KpiStrip } from "@/components/patterns";
import { EmptyState, ErrorState, Freshness, Loading, Panel } from "@/components/ui";
import { useApi } from "@/hooks/useApi";
import { endpoints } from "@/lib/endpoints";
import { EMPTY, formatNumber } from "@/lib/format";
import { meetingsText, RATE_DIGITS, ratePathChartRows, ratePathKpis } from "@/lib/ratePath";
import { SOURCES } from "@/lib/sources";
import type { RatePathMonth, RatePathResponse } from "@/lib/types";

/** 달마다의 표 — 달(행 머리)·그 달 FOMC 성명일·종목·종가·평균 실효금리·일주일 전. 없는 값은 '—'(공용 표). */
const COLUMNS: readonly Column<RatePathMonth>[] = [
  { key: "month", header: "달", rowHeader: true, className: "whitespace-nowrap", cell: (row) => row.month },
  { key: "meetings", header: "FOMC 성명일", cell: (row) => meetingsText(row.meetings) },
  { key: "symbol", header: "종목", cell: (row) => row.symbol },
  { key: "price", header: "선물 종가", align: "right", cell: (row) => formatNumber(row.price, 4) },
  { key: "current", header: "평균 실효금리(%)", align: "right", cell: (row) => formatNumber(row.impliedRate, RATE_DIGITS) },
  { key: "weekAgo", header: "일주일 전(%)", align: "right", cell: (row) => formatNumber(row.impliedRateWeekAgo, RATE_DIGITS) },
];

/**
 * 금리 경로 — 연방기금선물로 계산한 달마다의 평균 실효금리(운영자 전용, ADR 0061).
 *
 * 백엔드는 저장본만 읽으므로 화면을 열어도 수집이 일어나지 않습니다. 하루에 한 번 바뀌는 자료라 화면을 열 때 한 번만 읽습니다.
 * 지금의 목표 범위와 EFFR은 그래프의 선이 아니라 타일로 둡니다 — 앞날의 달까지 평평하게 그으면 그 달의 값처럼 읽힙니다.
 */
export function RatePathSection() {
  const { data, loading, error, reload, refreshError } = useApi<RatePathResponse>(endpoints.macro.ratePath);

  return (
    <Panel
      region
      title="금리 경로"
      source={SOURCES.fedFundsFutures}
      subtitle="연방기금선물 종가로 계산한 달마다의 평균 실효금리입니다. 확률이나 연준의 예측이 아닙니다. 운영자에게만 보입니다."
      actions={data?.available ? <Freshness collectedAt={data.collectedAtKst} refreshError={refreshError} /> : undefined}
    >
      {loading && !data && <Loading label="금리 경로를 불러오는 중…" />}
      {error && <ErrorState message={error} onRetry={reload} />}
      {data && !data.available && <EmptyState message={data.reason ?? "아직 자료가 없습니다."} />}
      {data?.available && (
        <div className="flex min-w-0 flex-col gap-4">
          <KpiStrip label="지금의 정책금리" items={ratePathKpis(data.policy)} keepDates />
          <div className="min-w-0">
            <p className="mb-2 break-keep text-xs text-text-3">
              기준 {data.session ?? EMPTY} 종가(뉴욕), 일주일 전은 5거래일 앞 종가입니다. 값은 그 달 하루하루 실효금리의 평균에 대한 선물 가격이라, 회의가 달
              중간에 있으면 회의 앞뒤의 금리가 한 값에 섞입니다.
            </p>
            <MultiLineSeries
              data={ratePathChartRows(data.months)}
              series={[
                { key: "current", name: "기준일", color: SERIES_COLORS.blue, valueDigits: RATE_DIGITS },
                { key: "weekAgo", name: "일주일 전", color: SERIES_COLORS.orange, valueDigits: RATE_DIGITS },
              ]}
              unit="%"
              precision={RATE_DIGITS}
              grid
              ariaLabel="달마다의 평균 실효금리(연방기금선물) — 기준일과 일주일 전"
            />
          </div>
          <DataTable columns={COLUMNS} rows={data.months} rowKey={(row) => row.month} caption="달마다의 평균 실효금리" scrollHint="overflow" />
          {data.months.some((row) => row.meetings === null) && (
            <p className="break-keep text-xs text-text-3">{"FOMC 성명일이 '—'인 달은 회의가 없는 것이 아니라 일정을 아직 모르는 달입니다."}</p>
          )}
        </div>
      )}
    </Panel>
  );
}
