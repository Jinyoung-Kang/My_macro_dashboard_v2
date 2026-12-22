import type { JSX } from "react";

import { figureCheckText } from "@/lib/figureCheck";
import type { FigureCheckResult } from "@/lib/types";

/**
 * 숫자 대조 한 줄(ADR 0058) — AI가 쓴 답 아래에 답의 숫자가 보낸 자료에 있었는지 적습니다. 글은 `lib/figureCheck`가 정합니다.
 *
 * 색으로 판정하지 않습니다. 모두 찾았어도 초록이 아니고(맞는 항목에 붙었는지는 모름), 못 찾았어도 경고색이 아닙니다(계산값·스스로 정한 기준일 때가
 * 많음) — 읽어야 할 글만 한 단계 진한 글색입니다. 칸이 없는 옛 응답이면 그리지 않습니다.
 */
export function FigureCheckNote({ check, className = "" }: { check: FigureCheckResult | null | undefined; className?: string }): JSX.Element | null {
  const line = figureCheckText(check);
  if (line === null) {
    return null;
  }
  return (
    <p className={`max-w-[72ch] min-w-0 break-keep wrap-break-word text-xs leading-relaxed ${line.tone === "notice" ? "text-text-2" : "text-text-3"} ${className}`.trimEnd()}>
      {line.text}
    </p>
  );
}
