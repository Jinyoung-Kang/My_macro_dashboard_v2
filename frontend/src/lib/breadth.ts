/**
 * 섹터 화면의 '시장 폭' 구역(ADR 0061)의 표시 규칙 — React 없이 시험합니다(ADR 0004 규칙 3). 모르는 값은 null(화면 "—")이고 0으로 채우지 않습니다.
 */
import { formatNumber, formatWithUnit } from "./format";
import type { KpiItem } from "./kpi";
import type { BreadthData, BreadthHistoryPoint, BreadthWindowKey } from "./types";

/** 이동평균 창 차례 — 타일·그래프·종목 수 글이 함께 씁니다. */
const WINDOWS: readonly BreadthWindowKey[] = ["20", "50", "200"];

/** 그래프를 그리는 데 필요한 기록 일수 — 하루치는 선이 되지 않습니다. */
const MIN_HISTORY_DAYS = 2;

const windowLabel = (key: BreadthWindowKey) => `${key}일선 위 종목`;
const TOTAL_LABEL = "받은 종목";

/** 타일 넷 — 창마다의 비율(아래 줄은 센 종목 수, 모자라 비운 창은 그 까닭)과 받은 종목 수(아래 줄은 창마다 이동평균이 있는 종목 수). */
export function breadthKpis(data: BreadthData): KpiItem[] {
  return [
    ...WINDOWS.map((key): KpiItem => {
      const row = data.windows[key];
      const short = row.pct === null;
      return {
        key,
        label: windowLabel(key),
        value: row.pct,
        format: (value: number) => formatWithUnit(value, 2, "%"),
        note: short ? `유효 종목 ${row.valid}개 — ${data.minValid ?? "정한 수"}개보다 적어 비웠습니다` : `${row.above}/${row.valid}개`,
        emptyReason: short ? "유효 종목 부족" : null,
      };
    }),
    {
      key: "total",
      label: TOTAL_LABEL,
      value: data.total,
      format: (value: number) => formatNumber(value, 0),
      unit: "개",
      note: `유효 ${WINDOWS.map((key) => `${key}일 ${data.windows[key].valid}`).join(" · ")}`,
    },
  ];
}

/** 처음 읽는 동안의 타일 — 같은 이름의 자리표시 넷(아래 한 줄 자리까지). */
export function breadthKpisPending(): KpiItem[] {
  return [...WINDOWS.map((key) => ({ key: key as string, label: windowLabel(key) })), { key: "total", label: TOTAL_LABEL }].map((tile) => ({
    ...tile,
    value: null,
    pending: true,
    pendingLines: 1,
  }));
}

/** 기록이 이틀보다 적으면 그래프 대신 적는 글, 그릴 수 있으면 null. */
export function breadthHistoryNote(history: readonly BreadthHistoryPoint[]): string | null {
  if (history.length >= MIN_HISTORY_DAYS) return null;
  if (history.length === 0) return "아직 쌓인 기록이 없습니다.";
  return `기록 ${history.length}일째 — 이틀치부터 선으로 그립니다.`;
}
