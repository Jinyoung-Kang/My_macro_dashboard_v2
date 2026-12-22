/**
 * 백엔드 응답 계약 — 스코어카드·상관·국면.
 *
 * 값이 없을 수 있는 필드는 전부 `| null`입니다. 프런트는 그 null을 그대로 "—"로 표시하고,
 * 절대 0으로 바꾸지 않습니다. 가져올 때는 `@/lib/types`(배럴)를 그대로 쓰면 됩니다.
 */
/** 종목 스코어카드 (가격 기반 지표만). */
export interface ScorecardResponse {
  available: boolean;
  message?: string;
  symbol: string;
  name: string | null;
  sector: string | null;
  benchmark: string;
  years: number;
  universeLabel: string;
  universeSize?: number;
  /** 이 카드에 <b>없는</b> 것. 응답이 먼저 말합니다. */
  missing: string[];
  caveat: string;
  collectedAtKst?: string;
  ageSeconds?: number;
  stale?: boolean;
  metrics?: ScorecardMetric[];
  /** 5개 지표 백분위의 평균. "종합 점수"가 아닙니다. */
  priceScore?: number | null;
  scoredCount?: number;
  raw?: {
    momentum1m: number | null;
    momentum6m: number | null;
    beta: number | null;
    samples: number;
  };
}

export interface ScorecardMetric {
  label: string;
  how: string;
  value: number | null;
  unit: string;
  /** 유니버스 백분위. 비교 대상이 10개 미만이면 null입니다. */
  score: number | null;
  direction: string;
}

export interface StockUniverseResponse {
  available: boolean;
  message?: string;
  universeLabel?: string;
  rows: { ticker: string; name: string; sector: string | null }[];
}

// ------------------------------------------------- 상관관계 · 국면
export interface SeriesRef {
  id: string;
  label: string;
  group: string;
  unit: string;
  source: string;
  /**
   * 상관 응답의 x·y에만 옵니다 — 이 계열을 추정치로 읽었는가(예: KODEX 200 기반 KOSPI200 선물). 참이면 `source`가 추정 출처로 바뀌어 오고,
   * 그 계열로 낸 상관계수도 추정치입니다(QA-634). 계열 목록(`/api/analytics/series`)에는 없습니다 — 추정 여부는 읽을 때 정해집니다.
   */
  isEstimated?: boolean;
}

/** 상관계수의 95% 구간(변화끼리만). effectiveSamples는 자기상관·변동성 몰림만큼 줄인 표본 수입니다. */
export interface CorrelationInterval {
  level: number;
  low: number;
  high: number;
  effectiveSamples: number;
  includesZero: boolean;
}

export interface CorrelationResponse {
  available: boolean;
  message?: string;
  x?: SeriesRef;
  y?: SeriesRef;
  mode: "change" | "level";
  window: number;
  /** 전체 구간 상관계수. 계산할 수 없으면 null입니다(0이 아닙니다). */
  overall: number | null;
  /** 내지 못했으면 null이고 사유는 intervalReason. 계산하기 전에 돌아온 응답에는 칸이 없습니다. */
  interval?: CorrelationInterval | null;
  intervalReason?: string | null;
  samples: number;
  firstDate?: string | null;
  lastDate?: string | null;
  rolling?: { date: string; value: number | null }[];
  scatter?: { date: string; x: number; y: number }[];
  notes?: string[];
}

export interface RegimeSignal {
  id: string;
  label: string;
  value: number | null;
  unit: string;
  state: string;
  reading: string;
  healthy: boolean;
}

export interface RegimeVerdict {
  code: "EXPANSION" | "LATE" | "RECOVERY" | "CONTRACTION" | "UNKNOWN";
  label: string;
  summary: string;
  growthAxis: string;
  liquidityAxis: string;
  signals: RegimeSignal[];
  missing: string[];
}

export interface RegimeResponse {
  available: boolean;
  asOf?: string | null;
  verdict?: RegimeVerdict;
  timeline?: { date: string; code: string; label: string }[];
  episodes?: { code: string; label: string; start: string; end: string; weeks: number }[];
  note?: string;
}

/** 국면 판정 라이브 기록의 입력 하나 — 값을 모르면 value가 null. */
export interface RegimeLogInput {
  value: number | null;
  asOf: string | null;
}

/** 전환이 확정된 뒤 한 자산의 움직임 — 확정 다음 거래일 종가(entryDate)부터. 아직 지나지 않은 기간과 모르는 가격은 null. */
export interface RegimeLogAfter {
  asset: string;
  label: string;
  entryDate: string | null;
  returns: { sessions: number; pct: number | null }[];
}

/** 비교 기준 — 기록을 시작한 날부터의 모든 거래일을 출발일로 한 평균. days는 기간이 다 지난 출발일 수. */
export interface RegimeLogBaseline {
  asset: string;
  sessions: number;
  meanPct: number | null;
  days: number;
}

export interface RegimeLogEntry {
  date: string;
  code: RegimeVerdict["code"];
  label: string;
  inputs: Partial<Record<"curve10y3m" | "nfci" | "hyOas" | "liquidity4w", RegimeLogInput>>;
  missing: string[];
  ruleVersion: string;
  /** 이날 국면 전환이 확정됐을 때만 — 알림과 같은 판정(새 입력 세 번 연속). */
  confirmed?: { from: RegimeVerdict["code"]; fromLabel: string; startedOn: string; after: RegimeLogAfter[] };
}

export interface RegimeLogResponse {
  available: boolean;
  message?: string;
  startedOn?: string | null;
  count?: number;
  recordHourKst?: number;
  /** 무료 등급이라 최근 N건만 받은 경우. */
  limitedTo?: number;
  entries?: RegimeLogEntry[];
  /** 무료 등급은 SPY만. */
  afterBaseline?: RegimeLogBaseline[];
  note?: string;
}

/** 국면 판정 성과의 한 칸(국면 × 기간). 표본이 부족하면 수익률 값은 null이고 sufficient=false. */
export interface TrackRecordCell {
  horizonWeeks: number;
  count: number;
  independent: number;
  sufficient: boolean;
  mean: number | null;
  median: number | null;
  winRate: number | null;
  best: number | null;
  worst: number | null;
  excessMean?: number | null;
  excessMedian?: number | null;
}

export interface TrackRecordRegime {
  code: RegimeVerdict["code"];
  label: string;
  weeks: number;
  episodes: number;
  cells: TrackRecordCell[];
}

export interface TrackRecordResponse {
  available: boolean;
  /** 무료 등급이라 이 자산을 볼 수 없는 경우. */
  locked?: boolean;
  message?: string;
  asset: string;
  assetLabel: string;
  assets: { ticker: string; label: string }[];
  horizons: number[];
  limits: string[];
  evaluatedFrom?: string | null;
  evaluatedTo?: string | null;
  evaluatedWeeks?: number;
  knownWeeks?: number;
  priceFrom?: string;
  priceTo?: string;
  minSamples?: number;
  minIndependent?: number;
  start?: TrackRecordRegime[];
  all?: TrackRecordRegime[];
  baseline?: TrackRecordCell[];
  rule?: string;
}

/** 사건 뒤 반응(ADR 0054)에서 고를 수 있는 사건 계열 — 임계값은 움직임 기간("1"·"5")마다 정해 둔 목록(% 또는 bp). */
export interface EventSeriesOption {
  id: string;
  label: string;
  group: string;
  unit: "%" | "bp";
  /** return = 수익률, change = 수준의 차이. */
  moveKind: "return" | "change";
  thresholds: Record<string, number[]>;
  from: string | null;
  to: string | null;
}

export interface EventReactionOptions {
  events: EventSeriesOption[];
  responses: { id: string; label: string; from: string | null; to: string | null }[];
  horizonsWeeks: number[];
  minSamples: number;
  minIndependent: number;
}

/** 최근 사건 한 건 — 수익률은 기간("1"·"4"·"13")마다, 아직 끝나지 않았으면 null. */
export interface EventOccurrence {
  date: string;
  knownOn: string;
  move: number;
  returns: Record<string, number | null>;
}

export interface EventReactionResponse {
  available: boolean;
  message?: string;
  /** 계열의 끝 날이 10일 넘게 묵어 계산하지 않음. */
  stale?: boolean;
  x: { id: string; label: string; unit: "%" | "bp" };
  y: { id: string; label: string };
  move: number;
  direction: "up" | "down" | "abs";
  threshold: number;
  horizonsWeeks: number[];
  minSamples: number;
  minIndependent: number;
  limits: string[];
  evaluatedFrom?: string;
  evaluatedTo?: string;
  eventCount?: number;
  pendingCount?: number;
  /** 국면 성과와 같은 모양의 칸(최고·최저 포함). */
  cells?: TrackRecordCell[];
  baseline?: TrackRecordCell[];
  recent?: EventOccurrence[];
  rule?: string;
}

