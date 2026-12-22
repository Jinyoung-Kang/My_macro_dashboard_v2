/**
 * 백엔드 응답 계약 — 시장 폭(`GET /api/sector/breadth`, 운영자 전용 — ADR 0061). 칸은 docs/API.md의 줄과
 * docs/specs/2026-12-22-ask-checks-contract.md §4-1 그대로입니다. S&P 500 종목 가운데 20·50·200일선 위에 있는 비율이고, 백엔드는 저장본만 읽습니다.
 *
 * 저장본이 없으면 `available`·`reason`만 옵니다 — 그 밖의 칸은 `available`이 true일 때만 읽습니다. 모르는 값은 null입니다(0으로 채우지 않음).
 */

/** 이동평균 창(거래일) — 늘 셋입니다. */
export type BreadthWindowKey = "20" | "50" | "200";

export interface BreadthWindow {
  /** 종가와 이동평균이 모두 있는 종목 수. */
  valid: number;
  /** 이동평균선 위의 종목 수 — `valid`가 `minValid`보다 적으면 null. */
  above: number | null;
  /** `above / valid`(%) — `valid`가 `minValid`보다 적으면 null. */
  pct: number | null;
  /** 이동평균이 없는 종목(상장한 지 얼마 안 된 종목 등). */
  missing: string[];
}

/** 쌓인 기록 하루 — 종목이 모자랐던 창은 null. */
export interface BreadthHistoryPoint {
  /** 미국 세션 날짜(yyyy-MM-dd). */
  date: string;
  pct20: number | null;
  pct50: number | null;
  pct200: number | null;
}

export interface BreadthData {
  available: true;
  reason: string | null;
  collectedAtKst: string | null;
  source: string | null;
  /** 값의 기준 세션(yyyy-MM-dd). */
  session: string | null;
  /** 받은 종목 수. */
  total: number | null;
  /** 비율을 내는 데 필요한 종목 수의 하한. */
  minValid: number | null;
  windows: Record<BreadthWindowKey, BreadthWindow>;
  history: BreadthHistoryPoint[];
}

export interface BreadthUnavailable {
  available: false;
  reason: string | null;
}

export type BreadthResponse = BreadthData | BreadthUnavailable;
