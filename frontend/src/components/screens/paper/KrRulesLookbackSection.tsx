"use client";

import { DataTable } from "@/components/patterns";
import { Callout, ErrorState, Freshness, Loading, Panel } from "@/components/ui";
import { useApi } from "@/hooks/useApi";
import { endpoints } from "@/lib/endpoints";
import { PAPER_SOURCES } from "@/lib/paper";
import { LOOKBACK_NOTE, type LookbackCycleView, type LookbackStockRow, lookbackCycleView } from "@/lib/paperKrLookback";
import type { PaperRulesLookbackResponse } from "@/lib/types";
import { DetailFold } from "./DetailFold";

const TITLE = "재선정 되돌아보기";

/**
 * 한국 규칙 계좌 되돌아보기(ADR 0055) — 종목 선정 탭의 선정 구역 아래. 재선정 주기마다 선정·재진입 금지·청산·실현 손익·수급 반전·그 뒤 사실을 한 묶음으로,
 * 스탑된 종목·금지뿐 종목은 접힌 표로 보입니다(결정 D-3·D-4). 이 탭을 열 때만 한 번 읽습니다. 숫자·판정은 서버 값이고 글은 lib/paperKrLookback이 고릅니다.
 *
 * 제목은 응답 전에도 그대로인 이름 있는 영역이라(연기 시험의 구역 규칙), 읽는 중·실패·빈 기록 모두 같은 패널 안에 그립니다.
 */
export function KrRulesLookbackSection() {
  const lookback = useApi<PaperRulesLookbackResponse>(endpoints.paper.rulesLookbackKr, 300_000);
  const cycles = lookback.data?.available ? (lookback.data.cycles ?? []) : [];

  return (
    <Panel
      title={TITLE}
      region
      subtitle={LOOKBACK_NOTE}
      count={lookback.data?.available ? `${cycles.length}주기` : undefined}
      source={PAPER_SOURCES.krLookback}
      actions={<Freshness refreshError={lookback.refreshError} />}
    >
      {lookback.loading && !lookback.data ? (
        <Loading label="재선정 되돌아보기를 읽는 중…" />
      ) : lookback.error ? (
        <ErrorState message={lookback.error} onRetry={lookback.reload} />
      ) : !lookback.data ? null : !lookback.data.available ? (
        <Callout tone="warn">{lookback.data.message ?? "결정 기록을 읽을 수 없습니다."}</Callout>
      ) : cycles.length === 0 ? (
        <p className="text-sm text-text-3">아직 선정 기록이 없습니다 — 첫 주기는 출발 결정부터입니다.</p>
      ) : (
        <ol aria-label="재선정 주기" className="flex flex-col gap-5">
          {cycles.map((cycle) => (
            <CycleItem key={`${cycle.kind}-${cycle.start}`} view={lookbackCycleView(cycle)} />
          ))}
        </ol>
      )}
    </Panel>
  );
}

function CycleItem({ view }: { view: LookbackCycleView }) {
  return (
    <li className="flex flex-col gap-2 border-t border-border pt-4 first:border-t-0 first:pt-0">
      <h3 className="text-sm font-semibold text-text">{view.title}</h3>
      <dl className="grid grid-cols-1 gap-x-5 gap-y-2 text-xs sm:grid-cols-2 lg:grid-cols-3">
        {view.cells.map((cell) => (
          <div key={cell.key} className="min-w-0">
            <dt className="text-text-3">{cell.label}</dt>
            <dd className="break-keep tabular-nums font-semibold text-text">{cell.value}</dd>
          </div>
        ))}
      </dl>
      {view.foldSummary && (
        <DetailFold summary={view.foldSummary} desktopTarget>
          <div className="mt-2 flex flex-col gap-3">
            {view.stopped.length > 0 && (
              <StockTable caption="스탑된 종목" dateHeader="스탑 날" valueHeaders={["실현 손익", "5거래일 뒤", "10거래일 뒤"]} rows={view.stopped} />
            )}
            {view.lockOnly.length > 0 && (
              <StockTable caption="금지뿐 종목" dateHeader="풀리는 날" valueHeaders={["주기 가격 변화"]} rows={view.lockOnly} />
            )}
          </div>
        </DetailFold>
      )}
    </li>
  );
}

function StockTable({ caption, dateHeader, valueHeaders, rows }: {
  caption: string;
  dateHeader: string;
  valueHeaders: string[];
  rows: LookbackStockRow[];
}) {
  return (
    <div className="flex min-w-0 flex-col gap-1">
      <p className="text-xs font-semibold text-text-2">{caption}</p>
      <DataTable<LookbackStockRow>
        caption={caption}
        dense
        count={(n) => `${n}종목`}
        rows={rows}
        rowKey={(row) => row.key}
        columns={[
          {
            key: "code",
            header: "종목",
            rowHeader: true,
            className: "whitespace-nowrap",
            cell: (row) => (
              <span>
                <span className="font-semibold text-text">{row.code}</span> <span className="text-text-2">{row.name}</span>
              </span>
            ),
          },
          { key: "date", header: dateHeader, className: "whitespace-nowrap", cell: (row) => row.date },
          ...valueHeaders.map((header, index) => ({
            key: `v${index}`,
            header,
            align: "right" as const,
            className: "whitespace-nowrap tabular-nums",
            cell: (row: LookbackStockRow) => row.values[index],
          })),
        ]}
      />
    </div>
  );
}
