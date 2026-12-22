/**
 * 백엔드 응답 계약 — 숫자 대조 칸 `figureCheck`(ADR 0058). AI가 쓴 답이 붙는 응답의 최상위에 같은 모양으로 실립니다.
 *
 * 숫자가 보낸 자료 어딘가에 있는지만 봅니다 — 맞는 항목에 붙었는지는 모르므로 '맞음'·'틀림'으로 읽지 않습니다.
 * 응답에서 칸이 `null`이면 대조하지 못한 것이고, 칸 자체가 없으면 이 칸이 생기기 전의 응답(옛 캐시)입니다.
 */
export interface FigureCheckMissing {
  /** 답에 적힌 그대로의 숫자(단위 포함). */
  text: string;
  /** 자료에 없음(`NOT_FOUND`) · 같은 크기가 반대 부호로만 있음(`SIGN`). */
  reason: "NOT_FOUND" | "SIGN";
  /** 답의 몇 번째 줄인지(0부터). 줄이 없는 답이면 null. */
  line: number | null;
}

export interface FigureCheckResult {
  version: number;
  /** 답에서 읽은 숫자 전부 — `checked + notChecked`. */
  total: number;
  /** 견준 숫자 — `matched + computed + missingTotal`. */
  checked: number;
  matched: number;
  /** 가까이 적힌 두 숫자의 차·합·비율로 나오는 값. */
  computed: number;
  /** 짧은 숫자·날짜·번호처럼 견주지 않은 것. */
  notChecked: number;
  /** 못 찾은 숫자(같은 표기가 되풀이되면 나온 만큼). */
  missingTotal: number;
  /** 못 찾은 표기 — 같은 표기는 한 번만, 나온 순서로 최대 10개. */
  missing: FigureCheckMissing[];
  /** 찾은 숫자 가운데 AI가 쓴 값(앞선 AI 글, 결정 상세에서는 그 답 자신의 목표·기준값)에만 있던 것. */
  aiWrittenOnly: number;
  /** 답이나 자료가 길어 앞부분만 읽음. */
  truncated: boolean;
}
