/**
 * 금리 경로(매크로 화면, 운영자 전용 — ADR 0061)의 표시 규칙. 값은 그 달 하루하루 실효금리의 평균에 대한 선물 가격(`100 − 종가`)입니다 — 확률이나 예측으로
 * 읽히는 이름을 붙이지 않습니다.
 */
import { EMPTY, formatNumber } from "./format";
import type { KpiItem } from "./kpi";
import type { RatePathMonth, RatePathPolicy } from "./types";

/** 달마다의 금리 자릿수 — 수집기가 계산해 저장하는 자릿수(소수 셋째 자리)와 같습니다. */
export const RATE_DIGITS = 3;

/** 지금의 정책금리 두 타일 — 목표 범위(하단 ~ 상단)와 EFFR. 받지 못한 값은 '—'이고 기준일은 값마다 따로입니다. */
export function ratePathKpis(policy: RatePathPolicy | null): KpiItem[] {
  const { targetLow = null, targetHigh = null, targetAsOf = null, effr = null, effrAsOf = null } = policy ?? {};
  return [
    {
      key: "target",
      label: "연준 목표 범위",
      value: targetLow === null && targetHigh === null ? null : `${formatNumber(targetLow)} ~ ${formatNumber(targetHigh)}`,
      unit: "%",
      source: "FRED DFEDTARL·DFEDTARU",
      asOf: targetAsOf,
    },
    { key: "effr", label: "실효 연방기금금리(EFFR)", value: effr, unit: "%", source: "FRED EFFR", asOf: effrAsOf },
  ];
}

/** 그래프의 줄 — 달마다 기준 세션 값과 일주일 전 값(모르면 null이라 선이 끊김). */
export function ratePathChartRows(months: readonly RatePathMonth[]): { date: string; current: number | null; weekAgo: number | null }[] {
  return months.map((row) => ({ date: row.month, current: row.impliedRate, weekAgo: row.impliedRateWeekAgo }));
}

/** FOMC 성명일 칸 — 'MM-DD'(달은 줄 머리가 나름). 회의가 없는 달은 '없음', 일정을 모르는 달은 '—'(둘은 다른 뜻). */
export function meetingsText(meetings: readonly string[] | null): string {
  if (meetings === null) {
    return EMPTY;
  }
  return meetings.length === 0 ? "없음" : meetings.map((day) => day.slice(5)).join(", ");
}
