/**
 * 사건 뒤 반응(ADR 0054)의 표기 — React를 모르는 순수 함수(ADR 0004).
 *
 * 표는 국면 판정 성과(lib/regime trackRecordRow)와 같은 읽는 법입니다: 표본이 부족하면 수익률 칸에 숫자 대신 '표본 부족',
 * 표본 수와 겹치지 않는 표본 수는 언제나 적습니다. 음수 글자는 −(U+2212), 모르는 값은 '—'.
 */
import { EMPTY, formatNumber, formatSignedMinus } from "./format";
import type { EventOccurrence, EventReactionOptions, TrackRecordCell } from "./types";

/** 움직임 기간 고르기 — 값은 API의 move. */
export const MOVES = [
  { value: "1", label: "하루" },
  { value: "5", label: "한 주 (5관측)" },
] as const;

/** 방향 고르기 — 값은 API의 direction. */
export const DIRECTIONS = [
  { value: "up", label: "상승" },
  { value: "down", label: "하락" },
  { value: "abs", label: "양쪽 (크기만)" },
] as const;

/** 첫 응답 전에도 부를 수 있는 기본 조합(목록에 있는 값 — 서버 목록과 어긋나면 목록이 온 뒤 첫 값으로 바뀜). */
export const DEFAULT_PICK = { x: "fred:DGS10", y: "etf:QQQ", move: "1", direction: "up", threshold: "10" } as const;

function signed(value: number | null | undefined, digits: number, suffix: string): string {
  return value === null || value === undefined || !Number.isFinite(value) ? EMPTY : `${formatSignedMinus(value, digits).text}${suffix}`;
}

/** 임계값 글 — '2%', '0.7%', '10bp'. */
export function thresholdLabel(value: number, unit: string): string {
  return `${String(value)}${unit}`;
}

/** 사건의 움직임 — %는 소수 둘째 자리, bp는 정수(서버가 정수로 냄). */
export function moveText(value: number, unit: string): string {
  return signed(value, unit === "bp" ? 0 : 2, unit);
}

/**
 * 지금 고른 (계열, 기간)에서 쓸 임계값 — 목록에 있으면 그 값, 없으면 목록의 첫 값. 계열·기간을 바꾸면 예전 크기가 새 목록에 없을 수 있어
 * 그대로 부르면 400입니다. 목록을 아직 모르면 고른 값 그대로(기본 조합은 목록에 있는 값). 목록이 비었으면 null(부르지 않음).
 */
export function effectiveThreshold(options: EventReactionOptions | null | undefined, x: string, move: string, wanted: string): string | null {
  if (!options) return wanted;
  const levels = options.events.find((entry) => entry.id === x)?.thresholds[move] ?? [];
  if (levels.length === 0) return null;
  return levels.some((level) => String(level) === wanted) ? wanted : String(levels[0]);
}

function baselineText(base: TrackRecordCell | undefined): string {
  if (!base || base.mean === null) return EMPTY;
  const win = base.winRate === null ? EMPTY : `${formatNumber(base.winRate, 0)}% 상승`;
  return `${signed(base.mean, 2, "%")} · ${win}`;
}

/** 표의 한 줄(기간). 표본이 부족하면 수익률 칸은 '표본 부족'과 '—'. */
export function eventReactionRow(cell: TrackRecordCell, base: TrackRecordCell | undefined) {
  const samples = `${cell.count.toLocaleString("ko-KR")}건 · 독립 ${cell.independent}`;
  const horizon = `${cell.horizonWeeks}주 뒤`;
  if (!cell.sufficient) {
    return {
      horizon, samples, sufficient: false, mean: "표본 부족", median: EMPTY, winRate: EMPTY, best: EMPTY, worst: EMPTY,
      baseline: baselineText(base), excess: EMPTY,
    };
  }
  return {
    horizon,
    samples,
    sufficient: true,
    mean: signed(cell.mean, 2, "%"),
    median: signed(cell.median, 2, "%"),
    winRate: cell.winRate === null ? EMPTY : `${formatNumber(cell.winRate, 0)}%`,
    best: signed(cell.best, 2, "%"),
    worst: signed(cell.worst, 2, "%"),
    baseline: baselineText(base),
    excess: signed(cell.excessMean, 2, "%p"),
  };
}

/** 최근 사건 한 줄 — 기간마다 수익률, 아직 끝나지 않았으면 '—'. */
export function recentRow(event: EventOccurrence, unit: string, horizons: number[]) {
  return {
    date: event.date,
    knownOn: event.knownOn === event.date ? "그날" : event.knownOn,
    move: moveText(event.move, unit),
    returns: horizons.map((weeks) => signed(event.returns[String(weeks)], 2, "%")),
  };
}
