import type { FigureCheckResult } from "@/lib/types";

/** 서버가 보내는 못 찾은 표기의 상한(analytics.FigureCheck) — 이만큼 찼으면 정확한 개수를 모릅니다. */
const MISSING_CAP = 10;
/** 화면 한 줄에 적는 표기 수 — 나머지는 '외 N개'. */
const SHOWN = 5;

export interface FigureCheckText {
  /** `notice` = 못 찾은 숫자가 있음(읽어야 할 글), `quiet` = 옅은 한 줄. */
  tone: "notice" | "quiet";
  text: string;
}

/**
 * 숫자 대조 한 줄의 글(ADR 0058). 칸이 없는 옛 응답(`undefined`)이면 null — 아무것도 보이지 않습니다.
 *
 * '틀림'·'오류'·'검증됨'은 쓰지 않습니다. 못 찾은 숫자는 모델이 계산했거나 스스로 정한 기준일 때가 많고, 찾은 숫자도 맞는 항목에 붙었는지는
 * 모르기 때문입니다.
 */
export function figureCheckText(check: FigureCheckResult | null | undefined): FigureCheckText | null {
  if (check === undefined) {
    return null;
  }
  if (check === null) {
    return { tone: "quiet", text: "숫자 대조를 하지 못했습니다" };
  }
  const cut = check.truncated ? " 글이 길어 앞부분만 대조했습니다." : "";
  if (check.missingTotal > 0) {
    const many = check.missing.length >= MISSING_CAP;
    const shown = check.missing.slice(0, SHOWN).map((item) => (item.reason === "SIGN" ? `${item.text}(부호 다름)` : item.text));
    const rest = check.missing.length - shown.length;
    const tail = many ? " 외 여러 개" : rest > 0 ? ` 외 ${rest}개` : "";
    // 줄 번호가 있으면 줄마다 그 줄이 근거로 든 자료하고만 견준 것입니다 — 모델이 받은 다른 자료에는 있는 숫자일 수 있습니다.
    const perLine = check.missing.some((item) => item.line !== null);
    const where = perLine ? "줄마다 근거로 든 자료" : "입력 자료";
    const uncited = perLine ? "근거로 달지 않은 다른 자료의 숫자일 수도, " : "";
    return {
      tone: "notice",
      text:
        `${where}에서 찾지 못한 숫자 ${many ? `${MISSING_CAP}개 이상` : `${check.missing.length}개`}: ${shown.join(", ")}${tail}. ` +
        `${uncited}모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 있습니다.${cut}`,
    };
  }
  if (check.checked === 0) {
    return { tone: "quiet", text: `대조할 숫자가 없습니다${cut ? `.${cut}` : ""}` };
  }
  // 이 답이 스스로 정한 목표·기준값도 근거에 들어 있어(결정 상세), 그런 값에만 맞은 숫자는 따로 밝힙니다.
  const notes = [
    check.aiWrittenOnly > 0 ? `AI가 쓴 값에만 있는 ${check.aiWrittenOnly}개 포함` : null,
    check.notChecked > 0 ? `짧은 숫자·날짜 ${check.notChecked}개는 대조 안 함` : null,
  ].filter((note) => note !== null);
  const skipped = notes.length > 0 ? `(${notes.join(", ")})` : "";
  return { tone: "quiet", text: `숫자 ${check.checked}개를 입력 자료와 대조 — 모두 찾음${skipped}${cut ? `.${cut}` : ""}` };
}

/** 복사하는 글의 끝에 숫자 대조 한 줄을 붙입니다 — 밖으로 옮긴 글에도 같은 안내가 따라가게. 칸이 없으면 글 그대로. */
export function withFigureCheckLine(text: string, check: FigureCheckResult | null | undefined): string {
  const line = figureCheckText(check);
  return line === null ? text : `${text}\n\n---\n${line.text}`;
}
