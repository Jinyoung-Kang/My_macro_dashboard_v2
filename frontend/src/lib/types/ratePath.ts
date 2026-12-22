/**
 * 백엔드 응답 계약 — 금리 경로(`GET /api/macro/rate-path`, 운영자 전용 — ADR 0061). 칸은 docs/API.md의 줄과
 * docs/specs/2026-12-22-ask-checks-contract.md §4-2 그대로입니다. 연방기금선물 종가에서 `100 − 종가`로 계산한 달마다의 평균 실효금리이고, 확률도 연준의
 * 예측도 아닙니다. 백엔드는 저장본만 읽습니다.
 *
 * 저장본이 없으면 `available`·`reason`만 옵니다 — 그 밖의 칸은 `available`이 true일 때만 읽습니다. 모르는 값은 null입니다(0으로 채우지 않음).
 */

/** 지금의 정책금리(FRED) — 받지 못한 칸만 null이고 선물 값과 따로 옵니다. */
export interface RatePathPolicy {
  /** 목표 범위 하단·상단(%). */
  targetLow: number | null;
  targetHigh: number | null;
  /** 목표 범위의 기준일(yyyy-MM-dd). */
  targetAsOf: string | null;
  /** 실효 연방기금금리(%). */
  effr: number | null;
  effrAsOf: string | null;
}

export interface RatePathMonth {
  /** 계약의 달(yyyy-MM). */
  month: string;
  symbol: string;
  /** 선물 종가. */
  price: number | null;
  /** `100 − 종가`(%) — 그 달의 평균 실효금리. */
  impliedRate: number | null;
  /** 5거래일 앞 종가로 같은 계산. */
  impliedRateWeekAgo: number | null;
  /** 그 달 FOMC 성명일(yyyy-MM-dd) — 회의가 없는 달은 빈 목록, 일정을 모르는 달은 null. */
  meetings: string[] | null;
}

export interface RatePathData {
  available: true;
  reason: string | null;
  collectedAtKst: string | null;
  source: string | null;
  /** 값의 기준 세션(yyyy-MM-dd). */
  session: string | null;
  policy: RatePathPolicy | null;
  months: RatePathMonth[];
}

export interface RatePathUnavailable {
  available: false;
  reason: string | null;
}

export type RatePathResponse = RatePathData | RatePathUnavailable;
