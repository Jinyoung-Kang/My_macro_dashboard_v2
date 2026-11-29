/**
 * 한국 규칙 계좌 되돌아보기(ADR 0055 — `/paper/kr` 종목 선정 탭의 '재선정 되돌아보기')의 표기. 숫자·판정은 서버 값이고 여기서는 글만 고릅니다(ADR 0004).
 * 모르는 값은 "—"입니다(0으로 채우지 않음).
 */
import { EMPTY, formatSignedMinus } from "./format";
import type { PaperLookbackCycle, PaperLookbackExit, PaperLookbackStat } from "./types";

/** 청산 사유의 이름. */
export const LOOKBACK_EXIT_LABEL: Record<PaperLookbackExit, string> = {
  STOP: "스탑",
  OUT_OF_CANDIDATES: "재선정 후보 밖",
  FLOWS_REVERSAL: "수급 반전",
  OTHER: "그 밖",
};

/** 화면 머리의 설명 — 무엇을 세고 무엇이 아닌지. */
export const LOOKBACK_NOTE =
  "재선정(또는 출발)부터 다음 재선정 전날까지를 한 주기로, 결정 기록·체결·수정 종가에 이미 있는 사실만 셉니다. 재선정일의 '후보 밖' 매도와 그날 스탑은 끝나는 주기에 셉니다. "
  + "실현 손익은 체결가끼리(비용 제외)입니다. '그 뒤' 칸은 수정 종가끼리 견준 종목의 가격 변화라 스탑·비중·비용을 넣지 않았고, 계좌가 벌었을 금액이 아닙니다. "
  + "이 요약은 모의 매매의 입력이 아닙니다 — 결정·규칙 계산이 읽지 않습니다.";

/** 하루뿐인 주기(출발 주기처럼 선정 다음 거래일이 주기 끝 뒤)의 그 뒤 사실 칸. */
const NO_SPAN = "구간 없음 — 주기가 하루뿐";

export interface LookbackCell {
  key: string;
  label: string;
  value: string;
}

export interface LookbackStockRow {
  key: string;
  code: string;
  name: string;
  date: string;
  values: string[];
}

export interface LookbackCycleView {
  key: string;
  /** 주기 제목 — '재선정 2026-11-18 ~ 진행 중'. */
  title: string;
  ongoing: boolean;
  cells: LookbackCell[];
  stopped: LookbackStockRow[];
  lockOnly: LookbackStockRow[];
  /** 접힌 종목 표의 머리 — 둘 다 없으면 null. */
  foldSummary: string | null;
}

/** 부호 있는 %(−는 U+2212). */
export function lookbackPct(value: number | null | undefined): string {
  return value === null || value === undefined || !Number.isFinite(value) ? EMPTY : `${formatSignedMinus(value, 2).text}%`;
}

function count(value: number | null | undefined, unit = ""): string {
  return value === null || value === undefined ? EMPTY : `${value}${unit}`;
}

/** 요약 하나 — '평균 +1.20% · 중앙값 +0.80% (8/10종목)', 값이 하나도 없으면 '— (0/10종목)'. */
function stat(value: PaperLookbackStat | null, withMean: boolean, unit: string): string {
  if (!value) return EMPTY;
  const tail = `(${value.n}/${value.of}${unit})`;
  if (value.n === 0) return `${EMPTY} ${tail}`;
  const median = `중앙값 ${lookbackPct(value.medianPct)}`;
  return withMean ? `평균 ${lookbackPct(value.meanPct)} · ${median} ${tail}` : `${median} ${tail}`;
}

function kindLabel(kind: string): string {
  return kind === "INITIAL" ? "출발" : kind === "REBALANCE" ? "재선정" : kind;
}

/** 주기 하나의 칸과 종목 표. */
export function lookbackCycleView(cycle: PaperLookbackCycle): LookbackCycleView {
  const s = cycle.selection;
  const l = cycle.lockout;
  const e = cycle.exits;
  const a = cycle.after;
  const exclusions = s.exclusionCounts
    ? Object.entries(s.exclusionCounts).sort((x, y) => y[1] - x[1] || x[0].localeCompare(y[0], "ko")).map(([reason, n]) => `${reason} ${n}`)
    : [];
  const release = l.firstRelease && l.lastRelease
    ? (l.firstRelease === l.lastRelease ? l.firstRelease : `${l.firstRelease} ~ ${l.lastRelease}`)
    : null;
  const exitParts = [`스탑 ${e.stop}`, `후보 밖 ${e.outOfCandidates}`, `수급 반전 ${e.flowsReversal}`];
  if (e.other > 0) exitParts.push(`그 밖 ${e.other}`);
  const realized = cycle.realized.map((row) => `${LOOKBACK_EXIT_LABEL[row.exit] ?? row.exit} ${stat(row, false, "건")}`);
  // 끝난 주기인데 선정 다음 거래일이 주기 끝보다 늦거나 같으면(출발 주기처럼 하루뿐) 셀 구간이 없습니다 — 서버도 값을 내지 않음(null).
  const noSpan = !cycle.ongoing && a.from !== null && a.to !== null && a.to <= a.from;
  const span = noSpan ? NO_SPAN : a.from ? `${a.from} → ${a.to ?? "진행 중"}` : EMPTY;
  const windowValue = (value: PaperLookbackStat | null) => (cycle.ongoing ? "주기가 끝나면 셉니다" : noSpan ? NO_SPAN : stat(value, true, "종목"));

  const cells: LookbackCell[] = [
    { key: "selection", label: "선정", value: `한도 ${count(s.maxNames)} · 후보 ${count(s.candidates)} · 목표 종목 ${count(s.targets)}` },
    { key: "stockWeight", label: "주식 목표 비중", value: s.stockWeightPct === null ? EMPTY : `${s.stockWeightPct}%` },
    { key: "exclusions", label: "빠진 사유(종목 수)", value: s.exclusionCounts === null ? EMPTY : exclusions.length ? exclusions.join(" · ") : "없음" },
    {
      key: "lockout",
      label: "재진입 금지",
      value: l.locked === null ? EMPTY : `${l.locked}종목(금지뿐 ${count(l.lockOnly)}) · 빈 자리 ${count(l.openSlots)}${release ? ` · 풀리는 날 ${release}` : ""}`,
    },
    { key: "exits", label: "청산(주식 매도)", value: `${e.total}건 — ${exitParts.join(" · ")}` },
    {
      key: "stopDays",
      label: "스탑 날",
      value: e.stopDays.length ? e.stopDays.map((d) => `${d.date} ${d.count}건`).join(" · ") : "없음",
    },
    { key: "realized", label: "실현 손익(체결가끼리)", value: realized.length ? realized.join(" · ") : "청산 없음" },
    {
      key: "reversal",
      label: "수급 반전 해당",
      value: cycle.reversal.days === 0 ? "없음" : `${cycle.reversal.days}일(종목·날) · 매도 체결 ${cycle.reversal.sold}`,
    },
    {
      key: "afterStop",
      label: "스탑 뒤 가격(중앙값)",
      value: e.stop === 0 ? "스탑 없음" : `5거래일 ${stat(a.stoppedShort, false, "종목")} · 10거래일 ${stat(a.stoppedLong, false, "종목")}`,
    },
    { key: "window", label: "가격 변화 구간", value: span },
    { key: "targets", label: "목표 종목 가격 변화", value: windowValue(a.targets) },
    { key: "lockOnlyAfter", label: "금지뿐 종목 가격 변화", value: l.lockOnly === 0 ? "금지뿐 종목 없음" : windowValue(a.lockOnly) },
    { key: "index", label: "지수(069500)", value: cycle.ongoing ? "주기가 끝나면 셉니다" : noSpan ? NO_SPAN : lookbackPct(a.indexPct) },
  ];

  const stopped = cycle.stoppedRows.map((row, index) => ({
    key: `${row.code}-${row.stopDay}-${index}`,
    code: row.code,
    name: row.name ?? EMPTY,
    date: row.stopDay,
    values: [lookbackPct(row.realizedPct), lookbackPct(row.afterShortPct), lookbackPct(row.afterLongPct)],
  }));
  const lockOnly = cycle.lockOnlyRows.map((row, index) => ({
    key: `${row.code}-${index}`,
    code: row.code,
    name: row.name ?? EMPTY,
    date: row.until ?? EMPTY,
    values: [cycle.ongoing ? EMPTY : lookbackPct(row.changePct)],
  }));
  const foldParts = [];
  if (stopped.length) foldParts.push(`스탑된 종목 ${stopped.length}`);
  if (lockOnly.length) foldParts.push(`금지뿐 종목 ${lockOnly.length}`);

  return {
    key: `${cycle.kind}-${cycle.start}`,
    title: `${kindLabel(cycle.kind)} ${cycle.start} ~ ${cycle.end ?? "진행 중"}`,
    ongoing: cycle.ongoing,
    cells,
    stopped,
    lockOnly,
    foldSummary: foldParts.length ? `종목 목록 — ${foldParts.join(" · ")}` : null,
  };
}
