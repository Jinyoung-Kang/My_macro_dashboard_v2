/**
 * 백엔드 응답 계약 — 수집 상태·검증·진단.
 *
 * 값이 없을 수 있는 필드는 전부 `| null`입니다. 프런트는 그 null을 그대로 "—"로 표시하고,
 * 절대 0으로 바꾸지 않습니다. 가져올 때는 `@/lib/types`(배럴)를 그대로 쓰면 됩니다.
 */
export interface TaskSummary {
  task: string;
  speed: string | null;
  status: "ok" | "empty" | "error";
  startedAt: string | null;
  durationMs: number | null;
  detail: string | null;
}

export interface StatusResponse {
  readMode: string;
  collectorReachable: boolean;
  message?: string;
  keys?: Record<string, boolean>;
  intervals?: Record<string, number>;
  missingDatasets?: { name: string; label: string }[];
  lastRun?: {
    id?: number;
    startedAt?: string;
    finishedAt?: string;
    status?: string;
    okCount?: number;
    failCount?: number;
    detail?: string;
    pid?: number;
    groupName?: string;
  } | null;
  lastRunStatus?: string;
  taskSummary?: TaskSummary[];
  timeseriesRows?: number;
  observationRows?: number;
  snapshots?: {
    name: string;
    status: string;
    error: string | null;
    collectedAt: string | null;
    ageSeconds?: number;
    stale?: boolean;
    /** 자료의 끝 날짜(수집 시각이 아님 — ADR 0061). 점검하지 않는 저장본·읽을 수 없는 날짜는 null, 이 칸이 없는 옛 응답도 받습니다. */
    contentDate?: string | null;
    /** 지금 있어야 할 가장 늦은 자료 날짜. 기한을 정하지 않았거나 달력을 모르면 null. */
    contentExpected?: string | null;
    contentState?: "OK" | "AGED" | "UNKNOWN" | null;
  }[];
  radarHistoryDates?: string[];
}

export interface VerificationResult {
  name: string;
  verdict: "match" | "mismatch" | "skipped" | "error";
  label: string;
  tolerancePct: number | null;
  diffPct: number | null;
  note: string | null;
  readings: { source: string; ok: boolean; value: number | null; detail: string | null }[];
}

export interface VerificationResponse {
  available: boolean;
  message?: string;
  checkedAt?: string;
  headline?: string;
  matchCount?: number;
  mismatchCount?: number;
  errorCount?: number;
  skippedCount?: number;
  keys?: { krx: boolean; kis: boolean; toss?: boolean };
  results?: VerificationResult[];
  exitCode?: number;
}

export interface DiagnosticsResponse {
  available: boolean;
  message?: string;
  checkedAt?: string;
  sources?: Record<
    string,
    { ok: boolean; stage: string; message: string; sample?: unknown }
  >;
}

/** GET /api/status/public-apis — 국내 공공 API 연결 진단 (키 값은 들어 있지 않음). */
export interface PublicApiDiagnosticsResponse {
  available: boolean;
  message?: string;
  checkedAt?: string;
  keys?: Record<string, boolean>;
  apis?: { label: string; configured: boolean; ok: boolean; detail: string | null; elapsedMs: number | null }[];
}

/** GET /api/status/issues — 수집 오류·경고 모음. text는 복사용(비밀값 가림). */
export interface StatusIssuesResponse {
  generatedAt: string;
  collectorReachable: boolean;
  lookbackHours: number;
  lastRunStatus?: string | null;
  /** missingDatasets는 수집기에 닿지 못하면 null(모름) — 기대 목록은 수집기만 압니다. */
  counts: { errors: number; warnings: number; recentGroups: number; missingDatasets: number | null };
  current: { level: "error" | "warning"; task: string; status: string; at: string; detail: string }[];
  recent: { level: "error" | "warning"; task: string; count: number; firstAt: string; at: string; detail: string }[];
  /** 수집기에 닿지 못하면 null(모름). */
  missing: string[] | null;
  text: string;
}
