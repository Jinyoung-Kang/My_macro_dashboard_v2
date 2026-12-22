import { formatNumber, withMinusSign } from "./format";
import type { CorrelationInterval } from "./types";

/** 상관계수의 세기를 말로 옮깁니다. 숫자만 보면 0.35가 큰지 작은지 알기 어렵습니다. */
export function correlationStrength(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(value)) {
    return "계산할 수 없습니다.";
  }
  const magnitude = Math.abs(value);
  const direction = value > 0 ? "같은 방향" : "반대 방향";
  if (magnitude < 0.2) {
    return "거의 무관합니다.";
  }
  if (magnitude < 0.4) {
    return `약하게 ${direction}으로 움직였습니다.`;
  }
  if (magnitude < 0.6) {
    return `어느 정도 ${direction}으로 움직였습니다.`;
  }
  return `뚜렷하게 ${direction}으로 움직였습니다.`;
}

/**
 * 상관계수가 추정치인가 — 두 계열 가운데 하나라도 추정치로 읽었으면(응답 x·y의 isEstimated) 그 상관계수도 추정치입니다(QA-634).
 * 화면은 상관계수 옆에 '추정' 배지를 늘 보입니다(PRINCIPLES '추정치는 isEstimated와 함께').
 */
export function correlationEstimated(pair: { x?: { isEstimated?: boolean } | null; y?: { isEstimated?: boolean } | null } | null | undefined): boolean {
  return Boolean(pair?.x?.isEstimated || pair?.y?.isEstimated);
}

/** 상관계수 타일의 보조 글 — 구간에 0이 들어 있으면 방향을 말하지 않고, 아니면(구간이 없을 때도) 세기와 방향. */
export function correlationReading(overall: number | null | undefined, interval: CorrelationInterval | null | undefined): string {
  return interval?.includesZero ? "95% 구간에 0이 들어 있어 방향을 말하기 어렵습니다." : correlationStrength(overall);
}

/** 구간의 글 — 소수 둘째 자리에서 바깥쪽으로(낮은 끝은 내림, 높은 끝은 올림) 맞춥니다. 반올림하면 −0.004가 0.00이 되어 0을 지나는 구간이 닿기만 한 것처럼 보입니다. */
export function intervalText(interval: Pick<CorrelationInterval, "low" | "high">): string {
  const bound = (value: number) => withMinusSign(formatNumber(value / 100, 2));
  return `${bound(Math.floor(interval.low * 100))} ~ ${bound(Math.ceil(interval.high * 100))}`;
}
