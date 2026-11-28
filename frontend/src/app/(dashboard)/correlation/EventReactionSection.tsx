"use client";

import { useState } from "react";
import { type Column, DataTable, Skeleton } from "@/components/patterns";
import { Callout, ErrorState, FOCUS_RING, Freshness, Loading, Panel, Select } from "@/components/ui";
import { ChevronDownIcon } from "@/components/ui/icons";
import { firstLoadPending, useApi } from "@/hooks/useApi";
import { useRemembered } from "@/hooks/useRemembered";
import { endpoints } from "@/lib/endpoints";
import {
  DEFAULT_PICK,
  DIRECTIONS,
  MOVES,
  effectiveThreshold,
  eventReactionRow,
  recentRow,
  thresholdLabel,
} from "@/lib/eventReaction";
import { EMPTY } from "@/lib/format";
import { SOURCES } from "@/lib/sources";
import type { EventReactionOptions, EventReactionResponse } from "@/lib/types";

type Row = ReturnType<typeof eventReactionRow>;
type RecentRow = ReturnType<typeof recentRow>;

/** 첫 응답 전의 선택지 — 기본 조합만(목록이 오면 바뀜). */
const DEFAULT_EVENTS = [{ value: DEFAULT_PICK.x, label: "미국채 10년물" }];
const DEFAULT_RESPONSES = [{ value: DEFAULT_PICK.y, label: "나스닥 100 (QQQ)" }];
const DEFAULT_HORIZONS = [1, 4, 13];

/** 표 높이(머리 + 세 줄)와 같은 응답 전 자리 — 값이 와도 아래가 밀리지 않게(QA-1042의 규칙). */
const TABLE_HEIGHT = 132;

/**
 * 표의 열 — 국면 판정 성과(TrackRecordSection)와 같은 읽는 법에 최고·최저를 더합니다. 기간이 행 머리이고, 짧은 글 열은 줄을 바꾸지 않습니다
 * (좁은 칸에서 '13주 / 뒤'로 꺾이지 않게 — QA-673과 같음). 표본이 부족한 줄의 '표본 부족'과 비교 기준(아무 때나)은 보조 글색입니다.
 */
const COLUMNS: readonly Column<Row>[] = [
  { key: "horizon", header: "기간", rowHeader: true, cell: (row) => row.horizon, className: "whitespace-nowrap" },
  { key: "samples", header: "표본", cell: (row) => row.samples, className: "whitespace-nowrap" },
  {
    key: "mean",
    header: "평균",
    align: "right",
    cell: (row) => <span className={row.sufficient ? "" : "text-text-3"}>{row.mean}</span>,
  },
  { key: "median", header: "중앙값", align: "right", cell: (row) => row.median },
  { key: "winRate", header: "상승 비율", align: "right", cell: (row) => row.winRate },
  { key: "best", header: "최고", align: "right", cell: (row) => row.best },
  { key: "worst", header: "최저", align: "right", cell: (row) => row.worst },
  {
    key: "baseline",
    header: "비교: 아무 때나",
    align: "right",
    cell: (row) => <span className="text-text-3">{row.baseline}</span>,
  },
  { key: "excess", header: "초과(평균)", align: "right", cell: (row) => row.excess },
];

function recentColumns(horizons: number[]): readonly Column<RecentRow>[] {
  return [
    { key: "date", header: "사건일", rowHeader: true, cell: (row) => row.date, className: "whitespace-nowrap tabular-nums" },
    { key: "knownOn", header: "안 날", cell: (row) => row.knownOn, className: "whitespace-nowrap tabular-nums" },
    { key: "move", header: "움직임", align: "right", cell: (row) => row.move },
    ...horizons.map((weeks, index) => ({
      key: `r${weeks}`,
      header: `${weeks}주 뒤`,
      align: "right" as const,
      cell: (row: RecentRow) => row.returns[index],
    })),
  ];
}

/**
 * 크게 움직인 뒤 — "X가 크게 움직인 날, 그 뒤 Y는 어땠나"(ADR 0054).
 *
 * 위 상관 구역과 달리 10년 누적 이력(ETF 수정 종가·FRED 누적 시계열 — VIX는 5년 저장본)을 읽어 자기 계열 목록을 씁니다. 크기는 정해 둔 목록에서만
 * 고르고, 표는 국면 판정 성과와 같은 읽는 법(표본 부족이면 숫자 대신 '표본 부족', 겹치지 않는 표본 수, 아무 때나와 초과)입니다. 한계 문구는 늘 보입니다.
 */
export function EventReactionSection() {
  // 목록(계열·임계값)은 배포 때만 바뀌어 자동 갱신하지 않습니다.
  const options = useApi<EventReactionOptions>(endpoints.insight.eventReactionOptions);
  const [x, setX] = useState<string>(DEFAULT_PICK.x);
  const [y, setY] = useState<string>(DEFAULT_PICK.y);
  const [move, setMove] = useState<string>(DEFAULT_PICK.move);
  const [direction, setDirection] = useState<string>(DEFAULT_PICK.direction);
  const [wanted, setWanted] = useState<string>(DEFAULT_PICK.threshold);

  // 목록은 마지막으로 받은 것을 이어 씁니다 — 새로 읽는 동안 선택지가 기본 하나로 줄지 않게(QA-101과 같음).
  const list = useRemembered(options.data ?? undefined) ?? null;
  const threshold = effectiveThreshold(list, x, move, wanted);
  const read = useApi<EventReactionResponse>(
    threshold === null ? null : endpoints.insight.eventReaction({ x, y, move, direction, threshold }),
    600_000,
  );
  const { data, loading, error, reload, refreshError } = read;

  const event = list?.events.find((entry) => entry.id === x) ?? null;
  const unit = event?.unit ?? (x.startsWith("fred:") ? "bp" : "%");
  const eventOptions = list
    ? list.events.map((entry) => ({ value: entry.id, label: entry.label, group: entry.group }))
    : DEFAULT_EVENTS;
  const responseOptions = list ? list.responses.map((entry) => ({ value: entry.id, label: entry.label })) : DEFAULT_RESPONSES;
  const levels = event?.thresholds[move] ?? (threshold ? [Number(threshold)] : []);
  const horizons = data?.horizonsWeeks ?? list?.horizonsWeeks ?? DEFAULT_HORIZONS;
  const cells = data?.cells ?? [];
  const baseline = data?.baseline ?? [];
  const recent = data?.recent ?? [];

  return (
    <Panel
      title="크게 움직인 뒤"
      region
      source={SOURCES.eventReaction}
      subtitle="아래는 10년 누적 이력으로 계산합니다(위 상관 구역과 기간이 다릅니다). X가 정해 둔 크기 이상 움직인 날 뒤 Y가 어땠는지, 아무 날에나 들어갔을 때와 견줍니다."
      actions={<Freshness refreshError={refreshError} />}
    >
      <div className="flex flex-col gap-4">
        {/* 넓은 화면은 세 칸 — 다섯 칸이면 1024 폭에서 칸이 약 145px라 '투자등급(IG) 스프레드' 같은 이름이 고르기 안에서 잘림. */}
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          <Select label="사건 계열 (X)" value={x} onChange={setX} options={eventOptions} />
          <Select label="반응 계열 (Y)" value={y} onChange={setY} options={responseOptions} />
          <Select label="움직임 기간" value={move} onChange={setMove} options={MOVES.map((entry) => ({ ...entry }))} />
          <Select label="방향" value={direction} onChange={setDirection} options={DIRECTIONS.map((entry) => ({ ...entry }))} />
          <Select
            label="크기"
            value={threshold ?? ""}
            onChange={setWanted}
            options={levels.map((level) => ({ value: String(level), label: `${thresholdLabel(level, unit)} 이상` }))}
          />
        </div>
        {options.error && <ErrorState message={`계열 목록을 읽지 못했습니다 — ${options.error}`} onRetry={options.reload} />}

        {loading && !data && (firstLoadPending(read) ? <Skeleton height={TABLE_HEIGHT} label="사건 뒤 수익률을 계산하는 중" /> : <Loading label="사건 뒤 수익률을 계산하는 중…" />)}
        {error && <ErrorState message={error} onRetry={reload} />}
        {data && !data.available && <Callout tone="warn">{data.message ?? "계산할 수 없습니다."}</Callout>}

        {data?.available && (
          <>
            <p className="break-keep text-[13px] leading-5 text-text-2">
              {data.x.label} → {data.y.label} · 사건 {(data.eventCount ?? 0).toLocaleString("ko-KR")}건 ·{" "}
              <span className="tabular-nums">
                {data.evaluatedFrom ?? EMPTY} ~ {data.evaluatedTo ?? EMPTY}
              </span>
              {data.pendingCount ? ` · 아직 ${horizons[horizons.length - 1]}주가 지나지 않은 ${data.pendingCount}건은 그 기간에서 빠짐` : ""}
            </p>
            <DataTable
              caption={`${data.x.label}이(가) 크게 움직인 뒤 ${data.y.label} 수익률`}
              rows={cells.map((cell, index) => eventReactionRow(cell, baseline[index]))}
              rowKey={(row) => row.horizon}
              columns={COLUMNS}
              scrollHint="overflow"
            />
            <Callout tone="info">
              {data.rule} 표본이 {data.minSamples}건 미만이거나 겹치지 않는 표본이 {data.minIndependent}개 미만이면 수익률을 내지 않고{" "}
              <strong>표본 부족</strong>으로 둡니다.
            </Callout>
            <ul className="list-disc space-y-1 pl-5 text-xs text-text-3">
              {data.limits.map((limit) => (
                <li key={limit}>{limit}</li>
              ))}
            </ul>
            {recent.length > 0 && (
              // 처음에는 접어 둡니다 — 머리는 해석 기준표 접기(매크로)와 같은 꼴(펼치면 화살표가 뒤집힘).
              <details className="group min-w-0">
                {/* 누름 자리는 좁은 화면 44px·넓은 화면 24px — 공용 TEXT_TARGET은 lg 이상에서 글 높이(20px)라 화면 감사 기준 24px에 모자람. */}
                <summary
                  className={`inline-flex min-h-11 w-fit cursor-pointer list-none items-center gap-1 rounded-sm text-sm font-semibold text-text-2 hover:text-text lg:min-h-6 [&::-webkit-details-marker]:hidden ${FOCUS_RING}`}
                >
                  최근 사건 {recent.length}건
                  <ChevronDownIcon size={14} className="motion-safe:transition-transform group-open:rotate-180" />
                </summary>
                <div className="mt-2 min-w-0">
                  <DataTable
                    caption={`최근 사건 ${recent.length}건 — 움직임과 그 뒤 수익률`}
                    rows={recent.map((entry) => recentRow(entry, data.x.unit, horizons))}
                    rowKey={(row) => row.date}
                    columns={recentColumns(horizons)}
                    scrollHint="overflow"
                  />
                </div>
              </details>
            )}
          </>
        )}
      </div>
    </Panel>
  );
}
