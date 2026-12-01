/**
 * ISA 계좌(연결되지 않은 다른 증권사 계좌를 한국 규칙 계좌 메커니즘으로 '지시 + 직접 매매' — ADR 0029·0034)의 표기·입력 검사 — React를 모르는 순수 함수(ADR 0004).
 *
 * 이 파일은 lib/format과 응답 계약 lib/types/isa만 가져옵니다. 모의·홈·실제 계좌 조회(brokerage)·실제 매매(realtrade) 모듈과 서로 가져오지 않습니다
 * (components/screens/isa/__tests__/isaBoundary.test.ts). 잔고 숫자(현금·평가액·손익·비중)는 백엔드가 계산한 값을 그대로 찍고, 화면이 계산하는 것은
 * 입력 창의 어림과, 보유 종목의 실시간 가격(표시 전용 — ADR 0024)을 받았을 때 그 가격으로 다시 센 평가액·손익·비중(`isaValuation` — 받은 가격이 없으면 서버 값 그대로)뿐입니다.
 * 모르는 값은 "—"이고 0으로 채우지 않습니다.
 */
import { EMPTY, formatKst, formatKstSeconds, formatNumber, formatSigned } from "./format";
import type {
  IsaApplyItem,
  IsaApplyRequest,
  IsaCommissionRequest,
  IsaDecimal,
  IsaDirectTradeRequest,
  IsaEditTradeRequest,
  IsaInstructionItem,
  IsaInstructions,
  IsaPosition,
  IsaPositionRequest,
  IsaStartPosition,
  IsaStartRequest,
  IsaStopInstruction,
  IsaSummary,
  IsaTotalRequest,
  IsaTrade,
  IsaUnpriced,
  IsaWaiting,
} from "./types/isa";

/** 칸의 배너 글(명세 §8 그대로). */
export const ISA_BANNER = "연결되지 않은 다른 증권사 계좌 — 이 화면과 텔레그램의 지시를 보고 직접 매매합니다(주문 기능 없음)";

/** 카드의 출처 한 줄. */
export const ISA_SOURCE =
  "이 대시보드의 ISA 계좌 잔고(PostgreSQL manual_*) — 지시는 한국 규칙 계좌의 다음 맞추기(시가 또는 개장 10분 뒤) 목표 비중·장중 스탑(대시보드 계산), 평가는 실시간 가격(표시 전용 — 못 받은 종목은 밤 관측치 종가)";

/** 수수료·세금 안내. */
export const COST_NOTE =
  "수수료는 화면에서 바꾼 요율, 세금은 코스피 거래세+농특세 0.20%·코스닥 0.20%·ETF 0%(매도만, 원 미만 절사)로 어림합니다. 수수료는 '확인' 창에서 실제 값으로 고칠 수 있습니다.";

/** 장전 동시호가 길이 — 개장 30분 전부터(텔레그램 글 ManualAccountNotices와 같음). */
const AUCTION_MINUTES = 30;

/** 개장 시각을 모를 때의 시각(보통 날 09:00). */
const DEFAULT_OPEN = "09:00";

/** 개장 시각(ISO) → 서울 벽시계 "HH:mm". 못 읽으면 null. */
function openClock(open: string | null | undefined): string | null {
  const input = kstInputFromIso(open);
  return input === "" ? null : input.slice(11, 16);
}

/** 시각 맞추기 지시의 시각(ISO) → 서울 벽시계 "HH:mm"(예 "09:10"). 없거나 못 읽으면 null. */
export function targetClock(targetAt: string | null | undefined): string | null {
  return openClock(targetAt);
}

/**
 * 지시 칸의 매매 안내(텔레그램 글과 같은 뜻 — 명세 §4). 동시호가 구간은 그 세션 개장 시각(instructions.open)의 30분 전부터 개장까지
 * — 장 시간 변경일(수능일 10:00 개장 등)에도 맞게. 개장 시각을 모르면 보통 날(08:30~09:00). 개장 10분 뒤 시각 맞추기 지시
 * (instructions.targetAt — ADR 0033)면 'HH:MM 이후 시장가' 안내입니다.
 */
export function tradeGuide(open: string | null | undefined, targetAt?: string | null): string {
  const at = openClock(targetAt);
  if (at !== null) {
    return `${at} 이후 시장가로 내면 규칙 계좌와 같은 때(${at})에 체결됩니다. 장중 스탑이 걸리면 텔레그램으로 따로 알립니다. 매매했으면 '확인'을 눌러 실제 수량·체결 금액·수수료를 적으세요 — 적은 값으로 잔고에 바로 반영합니다.`;
  }
  const end = openClock(open) ?? DEFAULT_OPEN;
  const minutes = (Number(end.slice(0, 2)) * 60 + Number(end.slice(3, 5)) - AUCTION_MINUTES + 24 * 60) % (24 * 60);
  const start = `${String(Math.floor(minutes / 60)).padStart(2, "0")}:${String(minutes % 60).padStart(2, "0")}`;
  return `장전 동시호가(${start}~${end})에 시장가로 내면 규칙 계좌와 같은 시가에 체결됩니다. 매매했으면 '확인'을 눌러 실제 수량·체결 금액·수수료를 적으세요 — 적은 값으로 잔고에 바로 반영합니다.`;
}

/** '못 만듦'(UNAVAILABLE) 세션의 안내 — 사유 코드(instructions.reason)별로, 모르는 사유·없음은 단정하지 않는 문구. */
export function unavailableText(reason: string | null | undefined): string {
  switch (reason) {
    case "timed-orders":
      return "규칙 계좌가 시가 밖 시점으로 주문해 ISA는 이번 세션 시가 지시를 만들지 않았습니다(지시 시각 — 시가·개장 10분 뒤 — 밖의 주문) — 이번 세션은 매매하지 않고 다음 결정을 기다립니다.";
    case "stops-pending":
      return "앞 세션 장중 스탑 매도 지시가 개장까지 대기 중(확인·건너뜀 전)이라 이 세션의 매매 지시를 만들지 않았습니다 — 그 매도를 잔고가 아직 몰라, 지금 잔고로 계산하면 같은 보유를 다시 지시할 수 있어서입니다. 아래 '장중 스탑 매도 지시'에서 실제로 팔았으면 '확인', 팔지 않았으면 '건너뜀'을 누르면 다음 세션 지시부터 만듭니다.";
    case "cash-negative":
      return "현금이 음수라 이 세션의 매매 지시를 만들지 않았습니다 — 잔고(현금·보유)가 실제와 맞는지 확인해 고치세요. 음수인 동안 다음 세션 지시도 만들지 않습니다(규칙 계좌의 손절 매도 지시와 장중 스탑 매도 지시만 그대로 나옵니다 — 이 세션에는 개장 전에 지시할 손절 매도가 없었습니다).";
    default:
      return "이 세션의 지시를 만들지 못했습니다 — 이번 세션은 매매하지 않고 다음 결정을 기다립니다. 까닭이 있으면 요약 칸의 안내에 적혀 있습니다.";
  }
}

/**
 * 다음 세션 지시를 아직 만들지 않은 사유(응답 waiting) 가운데 지시 카드에 띄울 글 — 현금이 음수라 만들지 않은 것(cash-negative, QA-381)만. 결정 대기·장부 반영 대기처럼
 * 밤마다 지나가는 사유는 요약 칸의 안내 목록에만 두고 null을 돌려줍니다. 손절 매도 지시는 현금이 음수여도 만들므로(QA-381 후속) 이 사유는 지시할 손절 매도가 없어
 * 세션 행을 만들지 않은 때에만 옵니다 — 손절 지시만 만든 세션은 stopOnlyText가 맡습니다.
 */
export function waitingText(waiting: IsaWaiting | null | undefined): string | null {
  if (waiting?.reason !== "cash-negative") {
    return null;
  }
  const session = sessionLabel(waiting.session);
  return `${session === EMPTY ? "다음 세션" : session} 매매 지시를 만들지 않았습니다 — 현금이 음수입니다. 잔고(현금·보유)가 실제와 맞는지 확인해 고치면 다음 주기(10분 안)에 지시를 만듭니다. 규칙 계좌의 손절 매도 지시는 현금이 음수여도 만듭니다 — 지금은 이 세션에 지시할 손절 매도가 없고, 장중 스탑 매도 지시도 그대로 나옵니다.`;
}

/**
 * 대기 중(PLANNED)인 장중 스탑 매도 지시가 있을 때 요약 카드 아래에 띄우는 안내 — 스탑 지시 카드가 화면 맨 아래라(사용자 요청 2026-12-02) 스크롤하지 않아도
 * 알 수 있게. 없으면 null. 건수만 적습니다(종목·금액 없음).
 */
export function stopsPendingNotice(stops: readonly Pick<IsaStopInstruction, "status">[] | null | undefined): string | null {
  const pending = (stops ?? []).filter((stop) => stop.status === "PLANNED").length;
  return pending < 1 ? null : `대기 중인 장중 스탑 매도 지시 ${pending}건 — 화면 맨 아래 '장중 스탑 매도 지시'에서 '확인'이나 '건너뜀'을 누르세요.`;
}

/**
 * 앞 세션 장중 스탑 매도 지시가 대기 중이라 다음 세션 지시를 만들지 않은 사유(응답 waiting.reason = stops-pending — QA-990)의 지시 카드 글. 정기 작업의 사유는 다음
 * 주기(최대 10분)에야 바뀌므로, 화면에 대기 중(PLANNED) 스탑 지시가 하나도 없으면(방금 모두 확인·건너뜀) 바로 null — 처리한 뒤에도 '대기 중'이 남지 않게. 건수만 적습니다.
 */
export function stopsWaitingText(
  waiting: IsaWaiting | null | undefined,
  stops: readonly Pick<IsaStopInstruction, "status">[] | null | undefined,
): string | null {
  if (waiting?.reason !== "stops-pending") {
    return null;
  }
  const pending = (stops ?? []).filter((stop) => stop.status === "PLANNED").length;
  if (pending < 1) {
    return null;
  }
  const session = sessionLabel(waiting.session);
  return `${session === EMPTY ? "다음 세션" : session} 매매 지시를 만들지 않았습니다 — 장중 스탑 매도 지시 ${pending}건이 대기 중입니다(확인·건너뜀 전). 그 매도를 잔고가 아직 몰라 지금 잔고로 계산하면 같은 보유를 다시 지시할 수 있습니다. 아래 '장중 스탑 매도 지시'에서 실제로 팔았으면 '확인', 팔지 않았으면 '건너뜀'을 누르면 다음 주기(10분 안)에 지시를 만듭니다.`;
}

/**
 * 손절 매도 지시만 만든 세션(instructions.status = PLANNED · reason = cash-negative — QA-381 후속, ADR 0034 결정 5 개정의 덧붙임)의 지시 카드 안내 — 현금이 음수라
 * 비중 계산으로 나오는 매매는 만들지 않고, 규칙 계좌가 손절(STOP)로 파는 종목의 매도만 만든 세션입니다. 나머지를 채우면 서버가 사유를 지우므로 null이 됩니다.
 * 개장 뒤에도 그 세션의 사실이라 그대로 보입니다. 다만 나머지 지시는 개장 전에만 채워지므로(정기 작업은 개장한 세션을 다시 계산하지 않음), 응답의 서버 시각(serverTime)이
 * 그 세션 개장 시각(instructions.open) 이후이면 '개장 전에 고치면 만든다' 대신 '이 세션의 나머지는 만들지 않는다'로 끝냅니다. 두 시각 가운데 하나라도 모르면 개장 전 글입니다
 * (조건문이라 틀리지 않음 — 시각을 지어내지 않음). 금액을 넣지 않습니다.
 */
export function stopOnlyText(
  instructions: Pick<IsaInstructions, "status" | "reason" | "open"> | null | undefined,
  serverTime?: string | null,
): string | null {
  if (instructions?.status !== "PLANNED" || instructions.reason !== "cash-negative") {
    return null;
  }
  const head = "현금이 음수라 이 세션은 손절 매도 지시만 만들었습니다 — 아래 매도는 규칙 계좌가 트레일링 스탑(손절)으로 파는 종목이고, 나머지 매매 지시는 만들지 않았습니다.";
  const open = typeof instructions.open === "string" ? Date.parse(instructions.open) : Number.NaN;
  const now = typeof serverTime === "string" ? Date.parse(serverTime) : Number.NaN;
  if (Number.isFinite(open) && Number.isFinite(now) && now >= open) {
    return `${head} 이미 개장해 이 세션의 나머지 지시는 만들지 않습니다 — 잔고(현금·보유)를 고치면 다음 세션 지시부터 만듭니다.`;
  }
  return `${head} 개장 전에 잔고(현금·보유)를 고치면 다음 주기(10분 안)에 나머지 지시를 만듭니다.`;
}

const STOP_TIMING: Readonly<Record<string, string>> = {
  MARKET: "장중 시장가",
  AT_MINUTE: "장중 시장가",
  NEXT_CLOSE: "종가 단일가 시장가",
};

/** 장중 스탑 지시의 매도 방식 — 장중 시장가·종가 단일가 시장가(그 세션 마감 10분 전~마감 — stopWindowText). 모르는 값은 받은 글자 그대로. */
export function stopTimingLabel(timing: string | null | undefined): string {
  if (typeof timing !== "string" || timing.trim() === "") {
    return EMPTY;
  }
  return STOP_TIMING[timing] ?? timing;
}

/** 종가 단일가 길이 — 정규장 마감 10분 전부터(텔레그램 글 ManualAccountNotices·백엔드 SessionWindows.KR_CLOSING_AUCTION과 같음). */
const CLOSING_AUCTION_MINUTES = 10;

/**
 * 장중 스탑 지시 한 줄의 매도 창 — 그 세션 시각에서 셉니다(QA-314 — 예전에는 카드 안내가 09:10·15:20~15:30 고정이라 장 시간 변경일에 틀렸음).
 * 종가 단일가(NEXT_CLOSE)는 기준 시각(서버 targetAt — 그 세션 마감)의 10분 전부터 마감까지('16:20~16:30' — 수능일), 장중 시장가(MARKET·AT_MINUTE)는
 * 기준 시각 이후('10:10 이후' — 개장 10분 뒤 전에 걸린 스탑은 그 세션 첫 분). 텔레그램 글(ManualAccountNotices.stop)과 같은 시각입니다. 기준 시각이나
 * 방식을 모르면 "—"(시각을 지어내지 않음).
 */
export function stopWindowText(item: Pick<IsaStopInstruction, "timing" | "targetAt">): string {
  const at = openClock(item.targetAt);
  if (at === null) {
    return EMPTY;
  }
  if (item.timing === "NEXT_CLOSE") {
    const minutes = (Number(at.slice(0, 2)) * 60 + Number(at.slice(3, 5)) - CLOSING_AUCTION_MINUTES + 24 * 60) % (24 * 60);
    return `${String(Math.floor(minutes / 60)).padStart(2, "0")}:${String(minutes % 60).padStart(2, "0")}~${at}`;
  }
  return item.timing === "MARKET" || item.timing === "AT_MINUTE" ? `${at} 이후` : EMPTY;
}

/**
 * 장중 스탑 카드 아래 안내 — 시각은 줄마다의 매도 창(stopWindowText)이 그 세션 시각으로 적으므로 여기에는 고정 시각을 넣지 않습니다(QA-314). 스탑 지시는 마감이 지나도
 * 닫히지 않고 확인·건너뜀 전까지 대기 중입니다(QA-990 — ADR 0034 결정 7 개정).
 */
export const STOP_GUIDE =
  "장중 시장가는 알림을 받으면 바로(개장 10분 뒤 전에 걸린 스탑은 그 시각 이후), 종가 단일가는 마감 10분 전부터 마감까지 시장가로 매도하세요 — "
  + "줄마다 '매도 창'이 그 세션의 시각입니다(장 시간 변경일은 그날 개장·마감 기준). 매매했으면 '확인'을 눌러 실제 수량·체결 금액·수수료를 적으세요 — 적은 값으로 잔고에 바로 반영합니다. "
  + "매매하지 않았으면 '건너뜀'을 누르세요. 스탑 지시는 마감이 지나도 닫히지 않고 둘 가운데 하나를 누를 때까지 '대기 중'이며, 앞 세션 스탑 지시가 대기 중이면 다음 매매 지시를 만들지 않고 기다립니다.";

const AUTO_NOTE: Readonly<Record<string, string>> = {
  "not-notified": "마감까지 알리지 못해 건너뜀",
  expired: "마감까지 확인하지 않아 닫힘",
  "no-holding": "보유 없음",
  restart: "새로 시작하며 닫힘",
  "not-trading": "거래일이 아니게 되어 닫힘",
  restored: "DB 복원으로 건너뜀",
};

/** 지시·스탑 지시가 닫힌 까닭. 없으면 "—", 모르는 값은 받은 글자 그대로. */
export function autoNoteLabel(note: string | null | undefined): string {
  if (typeof note !== "string" || note.trim() === "") {
    return EMPTY;
  }
  return AUTO_NOTE[note] ?? note;
}

/**
 * 스탑 지시가 닫힌 까닭 — 종가 단일가 지시(NEXT_CLOSE)의 확인 기한은 그 세션 마감이 아니라 다음 세션 지시를 만들 때(못 만들면 다음 세션 개장)라서
 * (QA-382 — ADR 0034 결정 7 개정) 기한이 지나 닫힌 것(expired)을 '마감까지'로 적지 않습니다. 그 밖은 autoNoteLabel과 같습니다.
 */
export function stopAutoNoteLabel(item: Pick<IsaStopInstruction, "timing" | "autoNote">): string {
  if (item.autoNote === "expired" && item.timing === "NEXT_CLOSE") {
    return "다음 지시를 만들 때까지 확인하지 않아 닫힘";
  }
  return autoNoteLabel(item.autoNote);
}

/** 장중 스탑 지시의 알림 칸 — 보낸 시각("알림 11:32"), 보내기 전이면 "—". */
export function stopNotifiedText(item: Pick<IsaStopInstruction, "notifiedAt">): string {
  return typeof item.notifiedAt === "string" && item.notifiedAt.trim() !== "" ? `알림 ${kstShort(item.notifiedAt)}` : "보내기 전";
}

/** 지시를 만든 뒤 잔고가 바뀌었는데 다시 계산하지 않았을 때(instructions.ledgerChanged)의 경고. */
export const BALANCE_CHANGED_TEXT = "지시를 만든 뒤 잔고가 바뀌었습니다 — 수량을 다시 확인하세요.";

/** 숫자 또는 숫자 글자 → 숫자. 읽지 못하면 null(0으로 채우지 않음). */
export function toNumber(value: unknown): number | null {
  if (typeof value === "number") {
    return Number.isFinite(value) ? value : null;
  }
  if (typeof value === "string" && value.trim() !== "") {
    const parsed = Number(value.trim());
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

/** 원 단위 금액("1,234,567원"). 모르면 "—"(단위 없이). */
export function formatWon(value: unknown): string {
  const number = toNumber(value);
  return number === null ? EMPTY : `${formatNumber(number, 0)}원`;
}

/** 부호를 붙인 원 단위 금액("+12,345원"·"-12,345원"). 모르면 "—". */
export function formatSignedWon(value: unknown): string {
  const number = toNumber(value);
  return number === null ? EMPTY : `${formatSigned(number, 0)}원`;
}

/** 주당 가격 — 원 단위 호가라 정수면 0자리, 소수가 있으면(사용자가 고친 값) 둘째 자리까지. 모르면 "—". */
export function formatPrice(value: unknown): string {
  const number = toNumber(value);
  return number === null ? EMPTY : `${formatNumber(number, Number.isInteger(number) ? 0 : 2)}원`;
}

/** 수량(주) — 정수면 0자리, 아니면 둘째 자리까지. 모르면 "—". */
export function formatShares(value: unknown): string {
  const number = toNumber(value);
  return number === null ? EMPTY : formatNumber(number, Number.isInteger(number) ? 0 : 2);
}

/** 비중(%) — 부호 없이 둘째 자리("12.34%"). 모르면 "—". */
export function formatWeight(value: unknown): string {
  const number = toNumber(value);
  return number === null ? EMPTY : `${formatNumber(number, 2)}%`;
}

/** 받은 글자의 이름표 — 모르는 값은 받은 글자 그대로(지어내지 않음), 없으면 "—". */
function labelOf(table: Readonly<Record<string, string>>, code: string | null | undefined): string {
  if (typeof code !== "string" || code.trim() === "") {
    return EMPTY;
  }
  return table[code] ?? code;
}

/** 방향 — 매수·매도. */
export function sideLabel(side: string | null | undefined): string {
  return labelOf({ BUY: "매수", SELL: "매도" }, side);
}

const INSTRUCTION_STATUS: Readonly<Record<string, string>> = {
  PLANNED: "미확인",
  RECORDED: "확인함(잔고 반영)",
  SKIPPED: "건너뜀",
  SUPERSEDED: "새 지시로 바뀜",
};

/** 지시 한 줄의 상태 이름표. */
export function instructionStatusLabel(status: string | null | undefined): string {
  return labelOf(INSTRUCTION_STATUS, status);
}

/** 장중 스탑 지시 한 줄의 상태 이름표 — 확인·건너뜀 전(PLANNED)은 기한 없이 '대기 중'(QA-990), 나머지는 지시와 같습니다. */
export function stopStatusLabel(status: string | null | undefined): string {
  return status === "PLANNED" ? "대기 중" : instructionStatusLabel(status);
}

const SESSION_STATUS: Readonly<Record<string, string>> = { PLANNED: "지시 있음", NONE: "지시 없음", UNAVAILABLE: "못 만듦" };

/** 세션 상태 이름표(지시 있음·지시 없음·못 만듦). */
export function sessionStatusLabel(status: string | null | undefined): string {
  return labelOf(SESSION_STATUS, status);
}

const ACCOUNT_STATE: Readonly<Record<string, string>> = { ACTIVE: "운용 중", PAUSED: "일시정지" };

/** 계좌 상태 이름표. */
export function accountStateLabel(state: string | null | undefined): string {
  return labelOf(ACCOUNT_STATE, state);
}

/** 종목 칸 — "이름 코드" 또는 코드만. */
export function symbolText(symbol: string | null | undefined, name: string | null | undefined): string {
  if (!symbol) {
    return name || EMPTY;
  }
  return name ? `${name} ${symbol}` : symbol;
}

const WEEKDAYS = ["일", "월", "화", "수", "목", "금", "토"];

/**
 * 지시 한 줄의 매매 시점 머리 — 세션이 있으면 '11/10(화) 시가 ' 또는 개장 10분 뒤 시각 맞추기 지시(targetAt — ADR 0033)면 '11/10(화) 09:10 이후 시장가 ',
 * 세션이 없으면(다음 세션 지시 표 — 칸 제목이 세션을 적음) 빈 글자. 건너뜀 확인 창이 씁니다(QA-324 — 예전에는 시각 맞추기 지시도 '시가').
 */
export function instructionWhenText(item: Pick<IsaInstructionItem, "session" | "targetAt">): string {
  if (!item.session) return "";
  const at = targetClock(item.targetAt);
  return `${sessionLabel(item.session)} ${at ? `${at} 이후 시장가` : "시가"} `;
}

/** 세션 날짜 "YYYY-MM-DD" → "11/09(월)". 알아볼 수 없으면 받은 글자 그대로, 없으면 "—". */
export function sessionLabel(session: string | null | undefined): string {
  if (typeof session !== "string" || session.trim() === "") {
    return EMPTY;
  }
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(session.trim());
  if (!match) {
    return session;
  }
  const date = new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3])));
  if (Number.isNaN(date.getTime()) || date.getUTCDate() !== Number(match[3])) {
    return session;
  }
  return `${match[2]}/${match[3]}(${WEEKDAYS[date.getUTCDay()]})`;
}

/** 시각 → 서울 시각 "MM/DD HH:mm"(formatKst의 분까지 글에서 해를 뗌). 알아볼 수 없으면 formatKst 그대로, 없으면 "—". */
export function kstShort(value: string | null | undefined): string {
  const full = formatKst(value);
  const match = /^\d{4}-(\d{2})-(\d{2}) (\d{2}:\d{2})$/.exec(full);
  return match ? `${match[1]}/${match[2]} ${match[3]}` : full;
}

/** 알림 칸 — "아침 11/09 08:00 · 장 중반 11/09 12:15 · 마감 전 11/09 15:00", 보낸 적이 없으면 "보내기 전". */
export function notifiedText(item: Pick<IsaInstructionItem, "notifiedMorningAt" | "notifiedMiddayAt" | "notifiedPrecloseAt">): string {
  const parts: string[] = [];
  if (item.notifiedMorningAt) parts.push(`아침 ${kstShort(item.notifiedMorningAt)}`);
  if (item.notifiedMiddayAt) parts.push(`장 중반 ${kstShort(item.notifiedMiddayAt)}`);
  if (item.notifiedPrecloseAt) parts.push(`마감 전 ${kstShort(item.notifiedPrecloseAt)}`);
  return parts.length > 0 ? parts.join(" · ") : "보내기 전";
}

/** 가격을 몰라 평가에서 뺀 종목들 — "이름 코드, 코드". 없으면 null. */
export function unpricedText(list: readonly IsaUnpriced[] | null | undefined): string | null {
  const names = (list ?? [])
    .map((item) => (typeof item === "string" ? item.trim() : symbolText(item?.symbol ?? null, item?.name ?? null)))
    .filter((text) => text !== "" && text !== EMPTY);
  return names.length > 0 ? names.join(", ") : null;
}

/** '확인'을 보이는가 — 아직 확인하지 않은 지시만. */
export function canConfirm(item: Pick<IsaInstructionItem, "status">): boolean {
  return item.status === "PLANNED";
}

/**
 * 장중 스탑 지시 표의 줄 차례 — 대기 중(확인·건너뜀을 기다리는) 줄 먼저, 나머지는 받은 차례(서버가 번호 내림차순으로 줌) 그대로(QA-1027).
 * 표는 5줄씩 쪽을 나눠, 오래된 대기 줄이 닫힌 줄 뒤(2쪽 이후)로 밀리면 지시 카드가 "아래에서 누르세요"라고 하는데 첫 쪽에 누를 줄이 없었습니다 —
 * 그동안 다음 세션 지시도 만들어지지 않습니다(QA-990). 대기 줄끼리·닫힌 줄끼리의 차례는 바꾸지 않습니다.
 */
export function stopsPendingFirst<T extends Pick<IsaStopInstruction, "status">>(rows: readonly T[]): T[] {
  return [...rows.filter((row) => canConfirm(row)), ...rows.filter((row) => !canConfirm(row))];
}

/** 장 중반·마감 전 확인 알림 안내(지시 표 아래). */
export const MIDDAY_GUIDE =
  "이 시스템은 다른 증권사의 실제 매매를 볼 수 없습니다. 매매했으면 '확인'을 눌러 실제 수량·체결 금액·수수료를 적으세요 — 적은 값으로 잔고에 바로 반영합니다. 그날 정규장 절반(보통 12:15)과 마감 30분 전(보통 15:00)까지 확인하지 않은 지시는 텔레그램으로 한 번씩 더 알립니다. 체결 값이 다르면 매매 내역의 '고치기'로 고치고, 잘못 눌렀으면 매매 내역에서 되돌리세요.";

/** 건너뜀을 보이는가 — 아직 확인하지 않은 지시만. */
export function canSkip(item: Pick<IsaInstructionItem, "status">): boolean {
  return item.status === "PLANNED";
}

// ---------------------------------------------------------------- 실시간 평가(명세 2026-11-06-us-costs-backfill §6)

/** 종목 하나의 실시간 가격(화면 표시 전용 — ADR 0024) — 가격과 그 가격의 시각(ISO, 출처가 밝힌 기준 시각 — 모르면 받은 시각). */
export interface IsaLiveQuote {
  price: number;
  at: string | null;
}

/** 평가한 잔고 한 줄 — 가격·평가액·손익·비중은 실시간 가격(있으면) 또는 서버가 준 직전 종가로 다시 센 값. */
export interface IsaPositionView extends IsaPosition {
  /** 가격의 출처 — 실시간(live)·서버가 준 직전 종가(close)·모름(null). */
  priceSource: "live" | "close" | null;
  /** 실시간 가격의 시각(ISO) — 직전 종가·모름이면 null. */
  priceAt: string | null;
}

/** 요약·잔고를 한 기준으로 평가한 결과 — 받은 실시간 가격이 없으면 서버 값 그대로(`live` 0). */
export interface IsaValuation {
  positions: IsaPositionView[];
  cash: number | null;
  marketValue: number | null;
  totalAsset: number | null;
  purchaseTotal: number | null;
  profitLoss: number | null;
  profitLossPct: number | null;
  /** 가격을 몰라 평가에서 뺀 종목(실시간도 직전 종가도 없음). 받은 가격이 없으면 서버 목록 그대로. */
  unpriced: IsaUnpriced[];
  /** 실시간 가격으로 평가한 종목 수. */
  live: number;
  /** 서버가 준 직전 종가로 둔 종목 수. */
  close: number;
  /** 기준 시각 — 평가에 쓴 실시간 가격의 시각 중 가장 이른 것(ISO). 실시간 가격이 없거나 시각을 모르면 null. */
  basisAt: string | null;
}

/** 누적 손익 — 금액·원금(추정)·원금 대비 %. 재료를 모르면 null(0으로 채우지 않음). */
export interface IsaCumulative {
  profitLoss: number | null;
  principal: number | null;
  profitLossPct: number | null;
}

/**
 * 누적 손익(사용자 요청 2026-12-02 — 원금과 비교한 손익) = 지금 평가손익 + 매매 내역의 실현 손익 합 − 매수 수수료 합. 입출금 기록이 없어(ADR 0034) 원금을 따로
 * 받지 않고 잔고와 매매 내역에서 거꾸로 셉니다: 원금(추정) = 총 평가액 − 누적 손익(= 현금 + 매입 금액 합 − 실현 손익 합 + 매수 수수료 합). 매매는 이 값을 바꾸지
 * 않고, '총 잔고 다시 맞추기'(현금을 다시 셈 — 입출금뿐 아니라 배당·이자·세금 정산도 여기로 들어옴)나 잔고 행을 손으로 고친 몫만큼만 원금이 움직입니다(그 몫은 손익에 안 잡힘). 평가손익은 화면이 실시간 가격으로 다시 센 값(`valuation`)을 써서 옆의
 * 평가손익 타일과 맞습니다. 평가손익·실현 손익 합·매수 수수료 합 중 하나라도 모르면 금액이 null, 총 평가액을 모르거나 원금이 0 이하이면 %가 null입니다.
 */
export function isaCumulative(valuation: Pick<IsaValuation, "profitLoss" | "totalAsset">, summary: IsaSummary | null | undefined): IsaCumulative {
  const realized = toNumber(summary?.realizedPnlTotal);
  const buyFees = toNumber(summary?.buyFeesTotal);
  if (valuation.profitLoss === null || realized === null || buyFees === null) {
    return { profitLoss: null, principal: null, profitLossPct: null };
  }
  const profitLoss = valuation.profitLoss + realized - buyFees;
  const principal = valuation.totalAsset === null ? null : valuation.totalAsset - profitLoss;
  return { profitLoss, principal, profitLossPct: principal !== null && principal > 0 ? (profitLoss / principal) * 100 : null };
}

/** 누적 손익 타일 아래의 설명 — 무엇을 더하고 뺀 값인지, 원금이 추정이라는 것. */
export const CUMULATIVE_NOTE =
  "누적 손익 = 평가손익 + 매매 내역의 실현 손익 합 − 매수 수수료(시작 이후). 원금은 입출금 기록이 없어 총 평가액 − 누적 손익으로 거꾸로 센 추정값입니다 — '총 잔고 다시 맞추기'나 잔고 행 고치기로 바뀐 몫(입출금뿐 아니라 배당·이자·세금 정산도)은 손익이 아니라 원금 변화로 잡힙니다.";

/** 쓸 수 있는 가격인가 — 0보다 큰 유한한 수. */
function usablePrice(value: unknown): value is number {
  return typeof value === "number" && Number.isFinite(value) && value > 0;
}

/**
 * 잔고 + 요약 + 실시간 가격(종목 코드 → 가격) → 평가. 실시간 가격을 하나라도 받았으면 평가액 = Σ 수량 × 가격(실시간, 못 받은 종목은 서버가 준 직전 종가), 총 잔고 = 현금 + 평가액,
 * 손익 = 평가액 − 매입 금액 합(가격을 모르는 보유가 남으면 null — 서버와 같음), 비중 = 평가액(종목) ÷ 총 잔고로 다시 셉니다. 받은 가격이 없으면 서버 값을 그대로 돌려줍니다(같은 값을
 * 화면에서 다시 세어 반올림이 어긋나지 않게). 가격을 모르는 종목은 평가에서 빼고(0으로 채우지 않음) `unpriced`에 둡니다. 서버 지시는 이 값을 쓰지 않습니다(직전 종가 그대로).
 */
export function isaValuation(
  positions: readonly IsaPosition[] | null | undefined,
  summary: IsaSummary | null | undefined,
  quotes: Readonly<Record<string, IsaLiveQuote>>,
): IsaValuation {
  const rows = positions ?? [];
  const quoteOf = (symbol: string): IsaLiveQuote | null => {
    const quote = Object.hasOwn(quotes, symbol) ? quotes[symbol] : null;
    return quote && usablePrice(quote.price) ? quote : null;
  };
  const cash = toNumber(summary?.cash);
  const purchaseTotal = toNumber(summary?.purchaseTotal);
  const live = rows.filter((row) => quoteOf(row.symbol) !== null).length;

  if (live === 0) {
    const views: IsaPositionView[] = rows.map((row) => ({
      ...row,
      priceSource: toNumber(row.lastPrice) === null ? null : "close",
      priceAt: null,
    }));
    return {
      positions: views,
      cash,
      marketValue: toNumber(summary?.marketValue),
      totalAsset: toNumber(summary?.totalAsset),
      purchaseTotal,
      profitLoss: toNumber(summary?.profitLoss),
      profitLossPct: toNumber(summary?.profitLossPct),
      unpriced: [...(summary?.unpriced ?? [])],
      live: 0,
      close: views.filter((row) => row.priceSource === "close").length,
      basisAt: null,
    };
  }

  const priced = rows.map((row) => {
    const quote = quoteOf(row.symbol);
    const close = toNumber(row.lastPrice);
    const price = quote ? quote.price : close;
    const quantity = toNumber(row.quantity);
    const value = price !== null && quantity !== null ? quantity * price : null;
    return { row, quote, price, value, source: quote ? ("live" as const) : close === null ? null : ("close" as const) };
  });
  const marketValue = priced.reduce((sum, entry) => sum + (entry.value ?? 0), 0);
  const totalAsset = cash === null ? null : cash + marketValue;
  const hasUnpriced = priced.some((entry) => entry.value === null && (toNumber(entry.row.quantity) ?? 0) > 0);
  const profitLoss = hasUnpriced || purchaseTotal === null ? null : marketValue - purchaseTotal;
  const profitLossPct = profitLoss === null || purchaseTotal === null || purchaseTotal <= 0 ? null : (profitLoss / purchaseTotal) * 100;
  let basis: number | null = null;
  let basisAt: string | null = null;
  for (const entry of priced) {
    const at = entry.quote?.at ? Date.parse(entry.quote.at) : NaN;
    if (Number.isFinite(at) && (basis === null || at < basis)) {
      basis = at;
      basisAt = entry.quote?.at ?? null;
    }
  }
  return {
    positions: priced.map(({ row, quote, price, value, source }) => {
      const purchase = toNumber(row.purchaseAmount);
      const pnl = value !== null && purchase !== null ? value - purchase : null;
      return {
        ...row,
        lastPrice: price,
        marketValue: value,
        profitLoss: pnl,
        profitLossPct: pnl !== null && purchase !== null && purchase > 0 ? (pnl / purchase) * 100 : null,
        weightPct: value !== null && totalAsset !== null && totalAsset > 0 ? (value / totalAsset) * 100 : null,
        priceSource: source,
        priceAt: quote?.at ?? null,
      };
    }),
    cash,
    marketValue,
    totalAsset,
    purchaseTotal,
    profitLoss,
    profitLossPct,
    unpriced: priced.filter((entry) => entry.value === null).map(({ row }) => ({ symbol: row.symbol, name: row.name })),
    live,
    close: priced.filter((entry) => entry.source === "close").length,
    basisAt,
  };
}

/** 체결 입력 창의 칸. */
export type IsaConfirmField = "quantity" | "amount" | "price" | "fee";

/**
 * 체결 입력 창의 한 줄(2026-11-09 사용자 결정) — 수량·체결 금액(총액)·평균 단가·수수료. 금액을 고치면 평균 단가가, 평균 단가를 고치면 금액이 따라 바뀌고, 수수료는 직접
 * 고치기 전까지 수수료율로 다시 셉니다. 채워 둔 값을 그대로 보내면 가격 출처는 live·close, 금액을 고치면 user입니다.
 * 수량을 고치면 마지막으로 직접 적은 칸({@link IsaConfirmLine.entered})을 지킵니다 — 금액을 적었으면 금액을 두고 단가를, 단가를 적었거나 채워 둔 값이면 단가를 두고
 * 금액을 다시 셉니다(QA-352 — 증권사 총액을 적은 뒤 수량을 고쳐도 그 총액이 조용히 덮어써지지 않게).
 */
export interface IsaConfirmLine {
  key: string;
  instructionId: number | null;
  stopInstructionId: number | null;
  side: string;
  symbol: string;
  name: string | null;
  /** 지시 수량(참고 — 고치기 창은 null). */
  instructed: number | null;
  quantity: string;
  amount: string;
  price: string;
  fee: string;
  feeEdited: boolean;
  /** 사용자가 마지막으로 직접 적은 칸 — 채워 둔 값 그대로면 null. 고치기 창은 저장된 체결 금액(실제로 움직인 돈)이 기준이라 처음부터 "amount". */
  entered: "amount" | "price" | null;
  source: "live" | "close" | "user";
  /** 벗어나면 경고할 참고 가격(실시간, 없으면 기준가·직전 종가). */
  refPrice: number | null;
  /** 고치기 창의 시각(datetime-local 값, KST "YYYY-MM-DDTHH:mm") — 확인 창은 없음(2026-11-24). */
  at?: string | null;
  /** 고치기 창을 열 때의 시각 — 같으면 시각을 보내지 않습니다(초까지 적힌 원래 시각을 분으로 깎지 않게). */
  atOriginal?: string | null;
}

/** 수수료 어림 — 금액 × 수수료율(%), 원 미만 절사. 수수료율을 모르면 0. */
export function estimateFee(amount: number, commissionPct: number | null): number {
  return commissionPct === null ? 0 : Math.floor((amount * commissionPct) / 100);
}

const wonText = (value: number): string => String(Math.round(value));
const priceText = (value: number): string => String(Number(value.toFixed(2)));

function confirmLine(
  ids: { key: string; instructionId: number | null; stopInstructionId: number | null },
  who: { side: string; symbol: string; name: string | null },
  quantity: number | null,
  quote: IsaLiveQuote | null,
  fallback: number | null,
  commissionPct: number | null,
): IsaConfirmLine {
  const live = quote && usablePrice(quote.price) ? quote.price : null;
  const price = live ?? fallback;
  const amount = price !== null && quantity !== null ? Math.round(price * quantity) : null;
  return {
    ...ids,
    ...who,
    instructed: quantity,
    quantity: quantity === null ? "" : String(quantity),
    amount: amount === null ? "" : String(amount),
    price: price === null ? "" : priceText(price),
    fee: amount === null ? "" : String(estimateFee(amount, commissionPct)),
    feeEdited: false,
    entered: null,
    source: live !== null ? "live" : "close",
    refPrice: price,
  };
}

/** 다음 매매 지시 → 체결 입력 한 줄(실시간 가격, 없으면 지시 기준가로 채움). */
export function confirmLineFromInstruction(item: IsaInstructionItem, quotes: Readonly<Record<string, IsaLiveQuote>>, commissionPct: number | null): IsaConfirmLine {
  return confirmLine(
    { key: `i-${item.id}`, instructionId: item.id, stopInstructionId: null },
    { side: item.side, symbol: item.symbol, name: item.name },
    toNumber(item.quantity),
    Object.hasOwn(quotes, item.symbol) ? quotes[item.symbol] : null,
    toNumber(item.refPrice),
    commissionPct,
  );
}

/** 장중 스탑 지시 → 체결 입력 한 줄(실시간 가격, 없으면 잔고의 현재가로 채움). */
export function confirmLineFromStop(
  row: IsaStopInstruction,
  quotes: Readonly<Record<string, IsaLiveQuote>>,
  fallback: number | null,
  commissionPct: number | null,
): IsaConfirmLine {
  return confirmLine(
    { key: `s-${row.id}`, instructionId: null, stopInstructionId: row.id },
    { side: row.side, symbol: row.symbol, name: row.name },
    toNumber(row.quantity),
    Object.hasOwn(quotes, row.symbol) ? quotes[row.symbol] : null,
    fallback,
    commissionPct,
  );
}

/** 매매 내역 → 고치기 한 줄(적어 둔 값 그대로 — 수수료는 그 값을 유지). */
export function confirmLineFromTrade(trade: IsaTrade): IsaConfirmLine {
  const amount = toNumber(trade.amount);
  const price = toNumber(trade.price);
  const quantity = toNumber(trade.quantity);
  const fee = toNumber(trade.fee);
  return {
    key: `t-${trade.id}`,
    instructionId: null,
    stopInstructionId: null,
    side: trade.side,
    symbol: trade.symbol,
    name: trade.name,
    instructed: null,
    quantity: quantity === null ? "" : String(quantity),
    amount: amount === null ? "" : wonText(amount),
    price: price === null ? "" : priceText(price),
    fee: fee === null ? "" : String(fee),
    feeEdited: true,
    entered: "amount",
    source: "user",
    refPrice: price,
    at: kstInputFromIso(trade.at),
    atOriginal: kstInputFromIso(trade.at),
  };
}

/**
 * 칸 하나를 고친 줄 — 금액 ↔ 평균 단가 ↔ 수량을 맞추고, 직접 고치지 않은 수수료를 다시 셉니다. 읽지 못하는 입력은 그대로 두고 다른 칸은 건드리지 않습니다.
 * 수량을 고칠 때는 마지막으로 직접 적은 칸이 금액이면 금액을 지키고 단가를 다시 셉니다(QA-352).
 */
export function updateConfirmLine(line: IsaConfirmLine, field: IsaConfirmField, value: string, commissionPct: number | null): IsaConfirmLine {
  const next: IsaConfirmLine = { ...line, [field]: value };
  if (field === "fee") return { ...next, feeEdited: true };
  if (field !== "quantity") {
    next.source = "user";
    next.entered = field;
  }
  const quantity = parseDecimal(next.quantity, { maxDecimals: 0 });
  if (next.entered === "amount") {
    const amount = parseDecimal(next.amount, { maxDecimals: AMOUNT_DECIMALS });
    if (amount !== null && amount > 0 && quantity !== null && quantity > 0) next.price = priceText(amount / quantity);
  } else {
    const price = parseDecimal(next.price, { maxDecimals: PRICE_DECIMALS });
    if (price !== null && price > 0 && quantity !== null && quantity > 0) next.amount = wonText(price * quantity);
  }
  if (!next.feeEdited) {
    const amount = parseDecimal(next.amount, { maxDecimals: AMOUNT_DECIMALS });
    if (amount !== null) next.fee = String(estimateFee(amount, commissionPct));
  }
  return next;
}

/** 참고 가격에서 10% 넘게 벗어나면 경고 글(총액·단가를 바꿔 적었을 때 바로 보이게) — 막지는 않습니다(±40%는 서버가 거절). */
function priceWarning(line: Pick<IsaConfirmLine, "price" | "refPrice">): string | null {
  const price = parseDecimal(line.price, { maxDecimals: PRICE_DECIMALS });
  if (price === null || price <= 0 || line.refPrice === null || line.refPrice <= 0) return null;
  const gap = (price / line.refPrice - 1) * 100;
  return Math.abs(gap) < 10 ? null : `평균 단가가 참고 가격 ${formatPrice(line.refPrice)}보다 ${formatNumber(Math.abs(gap), 1)}% ${gap > 0 ? "높습니다" : "낮습니다"} — 총액과 단가 칸을 확인하세요.`;
}

/** 수수료 경고의 문턱(QA-355) — 체결 금액 대비 비율(%)과 절대 금액(원)을 둘 다 넘을 때. 서버는 max(금액의 5%, 1,000원)을 넘으면 거절합니다. */
const FEE_WARN_PCT = 1;
const FEE_WARN_WON = 100;

/**
 * 수수료가 체결 금액의 1%를 넘고 100원을 넘으면 경고 글(평균 단가나 금액을 수수료 칸에 적었을 때 바로 보이게). 수수료율이 0이거나 모르면 어림값이 0이라 어림값의
 * 배수로 재지 않고, 아주 작은 매매의 최소 수수료는 절대 금액 문턱으로 지나갑니다.
 */
function feeWarning(line: Partial<Pick<IsaConfirmLine, "amount" | "fee">>): string | null {
  if (line.amount === undefined || line.fee === undefined) return null;
  const amount = parseDecimal(line.amount, { maxDecimals: AMOUNT_DECIMALS });
  const fee = parseDecimal(line.fee, { maxDecimals: AMOUNT_DECIMALS });
  if (amount === null || amount <= 0 || fee === null || fee <= FEE_WARN_WON) return null;
  const pct = (fee / amount) * 100;
  return pct <= FEE_WARN_PCT ? null : `수수료가 체결 금액의 ${formatNumber(pct, 1)}%입니다 — 평균 단가나 금액을 수수료 칸에 적지 않았는지 확인하세요.`;
}

/** 줄의 경고 글 — 평균 단가(참고 가격에서 10% 넘게 벗어남)와 수수료(금액의 1%·100원 넘음, QA-355). 둘 다면 이어 붙이고, 없으면 null. */
export function confirmLineWarning(line: Pick<IsaConfirmLine, "price" | "refPrice"> & Partial<Pick<IsaConfirmLine, "amount" | "fee">>): string | null {
  const texts = [priceWarning(line), feeWarning(line)].filter((text): text is string => text !== null);
  return texts.length === 0 ? null : texts.join(" ");
}

/** 줄 하나의 수량·금액·수수료 읽기 — 문제가 있으면 errors에 글을 더하고 null. */
function readConfirmLine(line: IsaConfirmLine, errors: string[]): { quantity: number; amount: number; fee: number } | null {
  const who = symbolText(line.symbol, line.name);
  const quantity = parseDecimal(line.quantity, { maxDecimals: 0 });
  const amount = parseDecimal(line.amount, { maxDecimals: AMOUNT_DECIMALS });
  const fee = line.fee.trim() === "" ? 0 : parseDecimal(line.fee, { maxDecimals: AMOUNT_DECIMALS });
  if (quantity === null || quantity <= 0) errors.push(`${who} — 수량은 1 이상의 정수 주입니다.`);
  if (amount === null || amount <= 0) errors.push(`${who} — 체결 금액(총액)을 적으세요.`);
  if (fee === null) errors.push(`${who} — 수수료는 0 이상의 원 단위 금액입니다.`);
  return quantity !== null && quantity > 0 && amount !== null && amount > 0 && fee !== null ? { quantity, amount, fee } : null;
}

/** 체결 입력 → POST /api/manual/isa/instructions/apply 본문. */
export function buildApplyRequest(lines: readonly IsaConfirmLine[]): Checked<IsaApplyRequest> {
  if (lines.length === 0) return { ok: false, errors: ["반영할 줄이 없습니다."] };
  const errors: string[] = [];
  const items: IsaApplyItem[] = [];
  for (const line of lines) {
    const read = readConfirmLine(line, errors);
    if (read) {
      const id = line.instructionId !== null ? { instructionId: line.instructionId } : { stopInstructionId: line.stopInstructionId as number };
      items.push({ ...id, ...read, priceSource: line.source });
    }
  }
  return errors.length > 0 ? { ok: false, errors } : { ok: true, body: { items } };
}

/**
 * 고치기 창의 시각 → 보낼 ISO(KST 시간대). 바꾸지 않았으면 undefined(보내지 않음). 빈 칸·모양이 틀림·지금보다 뒤면 errors에 글을 더하고 null.
 * `now`는 시험용(기본 지금).
 */
function readTradeTime(line: IsaConfirmLine, errors: string[], now: number): string | undefined | null {
  if (line.at === undefined || line.at === null || line.at === line.atOriginal) return undefined;
  const text = line.at.trim();
  const match = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(:\d{2})?$/.exec(text);
  if (!match) {
    errors.push("시각을 날짜와 시각(KST)으로 넣으세요.");
    return null;
  }
  const iso = `${match[1]}${match[2] ?? ":00"}+09:00`;
  const at = Date.parse(iso);
  if (Number.isNaN(at)) {
    errors.push("시각을 날짜와 시각(KST)으로 넣으세요.");
    return null;
  }
  if (at > now) {
    errors.push("앞으로의 시각은 적을 수 없습니다 — 체결한 시각을 넣으세요.");
    return null;
  }
  return iso;
}

/** 매매 고치기 → POST /api/manual/isa/trades/{id} 본문(시각 칸을 바꿨으면 `at`도). */
export function buildEditTradeRequest(line: IsaConfirmLine, now: number = Date.now()): Checked<IsaEditTradeRequest> {
  const errors: string[] = [];
  const read = readConfirmLine(line, errors);
  const at = readTradeTime(line, errors, now);
  if (!read || at === null) return { ok: false, errors };
  return { ok: true, body: at === undefined ? read : { ...read, at } };
}

// ---------------------------------------------------------------- 지시 없는 매매(2026-11-24)

/** 지시 없는 매매 창의 칸. */
export type IsaDirectTradeField = "side" | "symbol" | "quantity" | "amount" | "fee";

/** 지시 없는 매매 창의 입력(글자 그대로) — 지시와 다른 종목을 사고판 날. 수수료는 직접 고치기 전까지 체결 금액 × 수수료율로 다시 셉니다. */
export interface IsaDirectTradeForm {
  side: "BUY" | "SELL";
  symbol: string;
  quantity: string;
  amount: string;
  fee: string;
  feeEdited: boolean;
}

/** 빈 입력 — 방향은 매도부터(지시와 다른 종목을 판 날이 처음 쓰임새). */
export function emptyDirectTradeForm(): IsaDirectTradeForm {
  return { side: "SELL", symbol: "", quantity: "", amount: "", fee: "", feeEdited: false };
}

/** 칸 하나를 고친 입력 — 체결 금액을 고치면 직접 고치지 않은 수수료를 수수료율로 다시 셉니다(읽지 못하는 금액이면 수수료 칸을 비움). */
export function updateDirectTradeForm(form: IsaDirectTradeForm, field: IsaDirectTradeField, value: string, commissionPct: number | null): IsaDirectTradeForm {
  if (field === "side") return { ...form, side: value === "BUY" ? "BUY" : "SELL" };
  const next: IsaDirectTradeForm = { ...form, [field]: value };
  if (field === "fee") return { ...next, feeEdited: true };
  if (field === "amount" && !next.feeEdited) {
    const amount = parseDecimal(value, { maxDecimals: AMOUNT_DECIMALS });
    next.fee = amount === null || amount <= 0 ? "" : String(estimateFee(amount, commissionPct));
  }
  return next;
}

/** 입력한 종목에 맞는 보유 줄(코드 또는 표시 이름이 같음, 앞뒤 공백 무시) — 없으면 null. */
export function directTradeHolding<T extends Pick<IsaPosition, "symbol" | "name">>(form: Pick<IsaDirectTradeForm, "symbol">, positions: readonly T[]): T | null {
  const typed = form.symbol.trim();
  if (typed === "") return null;
  return positions.find((row) => row.symbol === typed || (row.name ?? "").trim() === typed) ?? null;
}

/** 평균 단가(체결 금액 ÷ 수량) — 두 칸을 읽지 못하면 null. */
export function directTradePrice(form: Pick<IsaDirectTradeForm, "quantity" | "amount">): number | null {
  const quantity = parseDecimal(form.quantity, { maxDecimals: 0 });
  const amount = parseDecimal(form.amount, { maxDecimals: AMOUNT_DECIMALS });
  return quantity === null || quantity <= 0 || amount === null || amount <= 0 ? null : amount / quantity;
}

/** 지시 없는 매매 입력 → POST /api/manual/isa/trades 본문. 수수료 칸이 비면 보내지 않습니다(서버가 수수료율로). 종목 해석·보유·가격 범위는 서버가 봅니다. */
export function buildDirectTradeRequest(form: IsaDirectTradeForm): Checked<IsaDirectTradeRequest> {
  const errors: string[] = [];
  const symbol = form.symbol.trim();
  const quantity = parseDecimal(form.quantity, { maxDecimals: 0 });
  const amount = parseDecimal(form.amount, { maxDecimals: AMOUNT_DECIMALS });
  const feeText = form.fee.trim();
  const fee = feeText === "" ? null : parseDecimal(feeText, { maxDecimals: AMOUNT_DECIMALS });
  if (symbol === "") errors.push("종목(이름 또는 여섯 자리 코드)을 넣으세요.");
  if (quantity === null || quantity <= 0) errors.push("수량은 1 이상의 정수 주입니다.");
  if (amount === null || amount <= 0) errors.push("체결 금액(총액)을 적으세요.");
  if (feeText !== "" && fee === null) errors.push("수수료는 0 이상의 원 단위 금액입니다.");
  if (errors.length > 0) {
    return { ok: false, errors };
  }
  return {
    ok: true,
    body: { side: form.side, symbol, quantity: quantity as number, amount: amount as number, ...(fee !== null ? { fee } : {}) },
  };
}

/** 매매 내역 한 줄의 근거 — 다음 매매 지시·장중 스탑 지시의 '확인' 또는 지시 없이 적은 매매. */
export function tradeOriginLabel(trade: Pick<IsaTrade, "instructionId" | "stopInstructionId">): string {
  if (trade.stopInstructionId !== null && trade.stopInstructionId !== undefined) return "스탑 지시";
  if (trade.instructionId !== null && trade.instructionId !== undefined) return "매매 지시";
  return "지시 없음";
}

/** 기준 시각 글 — "2026-11-06 14:31:05 KST"(초까지). 실시간 가격이 없거나 시각을 모르면 "—". */
export function isaBasisText(valuation: Pick<IsaValuation, "basisAt">): string {
  const text = formatKstSeconds(valuation.basisAt);
  return text === EMPTY ? EMPTY : `${text} KST`;
}

/** 기준 시각 옆 한 줄 — 몇 종목이 실시간이고 몇 종목이 직전 종가인지, 실시간 가격이 없으면 직전 종가로 평가한다는 것. */
export function isaBasisNote(valuation: Pick<IsaValuation, "live" | "close">): string {
  if (valuation.live === 0) {
    return "실시간 가격을 아직 받지 못해 서버가 준 직전 종가(밤 관측치)로 평가";
  }
  const close = valuation.close > 0 ? ` · 직전 종가 ${valuation.close}종목` : "";
  return `실시간 ${valuation.live}종목${close} — 평가액·손익·비중만 다시 계산(지시는 직전 종가)`;
}

/** 시각 글자 → 정렬 값(ms). 못 읽으면 null(정렬에서 맨 뒤). */
export function timeSortValue(value: string | null | undefined): number | null {
  if (typeof value !== "string" || value.trim() === "") {
    return null;
  }
  const parsed = Date.parse(value.trim().replace(/\[.*\]$/, ""));
  return Number.isFinite(parsed) ? parsed : null;
}

// ---------------------------------------------------------------- 입력 검사

/** 종목 코드 — DB 검사와 같은 모양(숫자 하나 + 숫자·대문자 다섯). */
export const SYMBOL_PATTERN = /^[0-9][0-9A-Z]{5}$/;

/**
 * 숫자 입력 → 숫자. 천 단위 쉼표("10,000,000")는 자리가 맞을 때만 받고, 소수는 `maxDecimals` 자리까지. 음수는 `allowNegative`일 때만.
 * 빈 칸·모양이 틀림·자릿수 넘침 → null.
 */
export function parseDecimal(text: string, options: { maxDecimals: number; allowNegative?: boolean }): number | null {
  const trimmed = text.trim();
  const match = /^(-)?(\d{1,3}(?:,\d{3})+|\d+)(?:\.(\d+))?$/.exec(trimmed);
  if (!match) {
    return null;
  }
  if (match[1] && !options.allowNegative) {
    return null;
  }
  if (match[3] && match[3].length > options.maxDecimals) {
    return null;
  }
  const value = Number(trimmed.replace(/,/g, ""));
  return Number.isFinite(value) ? value : null;
}

/** 수량 — DB NUMERIC(20,6)과 같은 소수 여섯째 자리까지. */
const QUANTITY_DECIMALS = 6;
/** 가격 — NUMERIC(20,4). */
const PRICE_DECIMALS = 4;
/** 금액·수수료·세금 — NUMERIC(20,2). */
const AMOUNT_DECIMALS = 2;

/** 시각 글자(ISO) → datetime-local 입력값(서울 시각 "YYYY-MM-DDTHH:mm"). 시간대가 없으면 KST로 읽고, 못 읽으면 "". */
export function kstInputFromIso(value: string | null | undefined): string {
  if (typeof value !== "string" || value.trim() === "") {
    return "";
  }
  const text = value.trim().replace(/\[.*\]$/, "");
  if (!/^\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}/.test(text)) {
    return "";
  }
  if (!/(Z|[+-]\d{2}:?\d{2})$/.test(text)) {
    return `${text.slice(0, 10)}T${text.slice(11, 16)}`;
  }
  const parsed = new Date(text);
  if (Number.isNaN(parsed.getTime())) {
    return "";
  }
  try {
    const parts = Object.fromEntries(
      new Intl.DateTimeFormat("en-CA", {
        timeZone: "Asia/Seoul",
        year: "numeric",
        month: "2-digit",
        day: "2-digit",
        hour: "2-digit",
        minute: "2-digit",
        hourCycle: "h23",
      })
        .formatToParts(parsed)
        .map((part) => [part.type, part.value]),
    );
    return `${parts.year}-${parts.month}-${parts.day}T${parts.hour}:${parts.minute}`;
  } catch {
    return "";
  }
}

/** 보내기 전 검사 결과 — 보낼 본문 또는 사람이 고칠 것 목록. */
export type Checked<T> = { ok: true; body: T } | { ok: false; errors: string[] };

/** 시작 창의 한 줄(글자 그대로). */
export interface IsaStartLine {
  symbol: string;
  quantity: string;
  purchaseAmount: string;
}

/** 빈 줄. */
export function emptyStartLine(): IsaStartLine {
  return { symbol: "", quantity: "", purchaseAmount: "" };
}

/** 실시간 가격 칸(비었으면 뺌). */
function withPrices<T extends object>(body: T, prices: Readonly<Record<string, number>> | undefined): T & { prices?: Record<string, number> } {
  const entries = Object.entries(prices ?? {}).filter(([, price]) => usablePrice(price));
  return entries.length > 0 ? { ...body, prices: Object.fromEntries(entries) } : body;
}

/**
 * 시작 창 입력 → POST /api/manual/isa/start 본문. 총 잔고는 0보다 큰 원, 줄마다 종목(이름 또는 코드)·수량(0보다 큰 수)·매입 금액(0 이상의 원). 비어 있는 줄은 건너뜁니다(종목이 없으면 현금만으로 시작).
 */
export function buildStartRequest(input: {
  totalAsset: string;
  lines: readonly IsaStartLine[];
  prices?: Readonly<Record<string, number>>;
}): Checked<IsaStartRequest> {
  const errors: string[] = [];
  const total = parseDecimal(input.totalAsset, { maxDecimals: AMOUNT_DECIMALS });
  if (total === null || total <= 0) errors.push("총 잔고(총평가금액)는 0보다 큰 원 단위 금액입니다(예: 10,000,000).");
  const positions: IsaStartPosition[] = [];
  input.lines.forEach((line, index) => {
    if (line.symbol.trim() === "" && line.quantity.trim() === "" && line.purchaseAmount.trim() === "") {
      return;
    }
    const where = `${index + 1}번째 줄`;
    const quantity = parseDecimal(line.quantity, { maxDecimals: QUANTITY_DECIMALS });
    const purchase = parseDecimal(line.purchaseAmount, { maxDecimals: AMOUNT_DECIMALS });
    const problems: string[] = [];
    if (line.symbol.trim() === "") problems.push("종목(이름 또는 여섯 자리 코드)");
    if (quantity === null || quantity <= 0) problems.push("수량은 0보다 큰 수");
    if (purchase === null || purchase < 0) problems.push("매입 금액은 0 이상의 원");
    if (problems.length > 0) {
      errors.push(`${where}: ${problems.join(", ")}`);
      return;
    }
    positions.push({ symbol: line.symbol.trim(), quantity: quantity as number, purchaseAmount: purchase as number });
  });
  if (errors.length > 0) {
    return { ok: false, errors };
  }
  return { ok: true, body: withPrices({ totalAsset: total as number, positions }, input.prices) };
}

/** 고치기 창의 입력(글자 그대로). */
export interface IsaPositionForm {
  symbol: string;
  name: string;
  quantity: string;
  price: string;
}

/** 빈 입력(행 추가). */
export function emptyPositionForm(): IsaPositionForm {
  return { symbol: "", name: "", quantity: "", price: "" };
}

/** 숫자를 입력칸 글자로(모르면 빈 칸). */
function inputText(value: unknown): string {
  const number = toNumber(value);
  return number === null ? "" : String(number);
}

/** 잔고 한 줄 → 고치기 창 입력(가격은 평균 매입가). */
export function positionFormFromRow(row: IsaPosition): IsaPositionForm {
  return { symbol: row.symbol, name: row.name ?? "", quantity: inputText(row.quantity), price: inputText(row.avgPrice) };
}

/** 고치기 창의 '매입 금액 = 수량 × 가격' — 두 칸을 읽지 못하면 null. */
export function positionFormAmount(form: IsaPositionForm): number | null {
  const quantity = parseDecimal(form.quantity, { maxDecimals: QUANTITY_DECIMALS });
  const price = parseDecimal(form.price, { maxDecimals: PRICE_DECIMALS });
  return quantity === null || price === null ? null : quantity * price;
}

/** 고치기 창 입력 → POST /api/manual/isa/positions 본문. `originalSymbol`이 있으면 그 행을 고칩니다(코드가 바뀌면 옮김 — 없는 값은 서버가 봄). */
export function buildPositionRequest(form: IsaPositionForm, originalSymbol?: string | null): Checked<IsaPositionRequest> {
  const errors: string[] = [];
  const symbol = form.symbol.trim();
  const quantity = parseDecimal(form.quantity, { maxDecimals: QUANTITY_DECIMALS });
  const price = parseDecimal(form.price, { maxDecimals: PRICE_DECIMALS });
  if (symbol === "") errors.push("종목(이름 또는 여섯 자리 코드)을 넣으세요.");
  if (quantity === null || quantity <= 0) errors.push("수량은 0보다 큰 수입니다.");
  if (price === null || price <= 0) errors.push("가격(평균 매입가)은 0보다 큰 원 단위 가격입니다.");
  if (errors.length > 0) {
    return { ok: false, errors };
  }
  const name = form.name.trim();
  return {
    ok: true,
    body: {
      ...(originalSymbol ? { originalSymbol } : {}),
      symbol,
      ...(name !== "" ? { name } : {}),
      quantity: quantity as number,
      price: price as number,
    },
  };
}

/** 총 잔고 다시 맞추기 입력 → 본문. */
export function buildTotalRequest(text: string, prices?: Readonly<Record<string, number>>): Checked<IsaTotalRequest> {
  const total = parseDecimal(text, { maxDecimals: AMOUNT_DECIMALS });
  if (total === null || total <= 0) {
    return { ok: false, errors: ["총 잔고(총평가금액)는 0보다 큰 원 단위 금액입니다."] };
  }
  return { ok: true, body: withPrices({ totalAsset: total }, prices) };
}

/** 수수료율 입력(%) → 본문. 0 이상 1 이하. */
export function buildCommissionRequest(text: string): Checked<IsaCommissionRequest> {
  const pct = parseDecimal(text, { maxDecimals: 6 });
  if (pct === null || pct < 0 || pct > 1) {
    return { ok: false, errors: ["수수료율은 0~1% 사이의 값입니다(예: 0.015)."] };
  }
  return { ok: true, body: { commissionPct: pct } };
}

// ---------------------------------------------------------------- 서버 오류

/** 서버 오류 코드(400 invalid-request, 404 not-found, 409 already-started·not-started·already-recorded). */
export const ISA_ERROR_CODES = ["invalid-request", "not-found", "already-started", "not-started", "already-recorded"] as const;

/** 현금이 음수일 때의 경고(요약 카드) — 잔고 쓰기는 막지 않습니다. 음수인 동안 정기 작업은 다음 매매 지시를 만들지 않습니다(QA-381 — 손절 매도 지시와 장중 스탑 지시는 그대로). */
export const NEGATIVE_CASH_TEXT = "현금이 음수입니다 — 매수가 현금을 넘었거나 잔고 숫자가 실제와 다를 수 있습니다. 총 잔고를 다시 맞추거나 잔고를 고치세요. 음수인 동안 다음 매매 지시를 만들지 않습니다(규칙 계좌의 손절 매도 지시와 장중 스탑 매도 지시만 그대로 나옵니다).";

export type IsaErrorCode = (typeof ISA_ERROR_CODES)[number];

/**
 * 요청 오류 → 서버 오류 코드. lib/api의 ApiError는 서버 본문의 `error`를 `code` 칸으로 나릅니다 — 그 칸이 있으면 그것만 정확히 비교하고(아는 코드가
 * 아니면 null), 없을 때만 문구(message) 안의 코드 글자를 찾습니다. 모르면 null — 화면은 서버 문구를 그대로 보입니다.
 */
export function isaErrorCode(error: unknown): IsaErrorCode | null {
  if (!error || typeof error !== "object") {
    return null;
  }
  const { code, message } = error as { code?: unknown; message?: unknown };
  if (typeof code === "string" && code !== "") {
    return ISA_ERROR_CODES.find((known) => known === code) ?? null;
  }
  if (typeof message === "string") {
    return ISA_ERROR_CODES.find((known) => message.includes(known)) ?? null;
  }
  return null;
}

/** 오류 코드별 문구 — 서버 문구(fallback)가 무엇이 틀렸는지 적으면 덧붙입니다. */
export function isaErrorText(code: IsaErrorCode | null, fallback: string | null): string {
  const detail = fallback && fallback.trim() !== "" ? fallback.trim() : null;
  switch (code) {
    case "invalid-request":
      return `입력이 올바르지 않습니다${detail ? ` — ${detail}` : ". 칸을 확인하세요."}`;
    case "not-found":
      return "그 행이나 지시를 찾지 못했습니다 — 그사이 지워졌을 수 있어 화면을 다시 읽었습니다.";
    case "already-started":
      return "이미 시작한 계좌입니다 — 시작은 한 번만 됩니다. 화면을 다시 읽었습니다.";
    case "not-started":
      return "아직 시작하지 않은 계좌입니다 — 먼저 '시작'으로 총 잔고와 보유를 넣으세요.";
    case "already-recorded":
      return "이미 확인한 지시입니다 — 화면을 다시 읽었습니다. 잘못 눌렀으면 매매 내역에서 되돌리세요.";
    default:
      return detail ?? "요청을 처리하지 못했습니다.";
  }
}

/**
 * 쓰기가 시간 한도를 넘겨 끊겼을 때의 안내(QA-1035) — 서버가 요청을 받아 처리했을 수 있어 화면은 계좌를 다시 읽고, 사용자가 내역을 보고 판단하게 합니다.
 */
export function isaTimeoutText(seconds: number): string {
  return `응답이 ${seconds}초 안에 오지 않았습니다 — 처리됐을 수 있습니다. 화면을 다시 읽었으니 매매 내역과 잔고를 확인하고, 반영되지 않았을 때만 다시 하세요.`;
}

/** 지시 없는 매매 적기 창이 시간 초과 뒤에 덧붙이는 안내 — 같은 창·같은 값이면 같은 요청 열쇠로 다시 나갑니다. */
export const DIRECT_TRADE_RETRY_TEXT =
  "이 창에서 값을 그대로 두고 다시 눌러도 두 번 적히지 않습니다(같은 요청으로 보냅니다). 창을 닫고 다시 적거나 값을 고치면 새 매매로 적으니 매매 내역을 먼저 확인하세요.";

/** 다시 보낸 지시 없는 매매가 이미 처리돼 있었을 때(응답 `replayed`)의 안내. */
export const DIRECT_TRADE_REPLAYED_TEXT = "앞서 보낸 요청이 이미 처리돼 있었습니다 — 매매는 한 번만 적혔습니다(매매 내역의 '지시 없음').";

/**
 * 지시 없는 매매 적기의 요청 열쇠(QA-1035) — 서버가 받는 모양(글자·숫자·'-'·'_' 8~64자). `crypto.randomUUID`가 없는 환경(보안 맥락이 아닌 주소·옛 브라우저)은
 * `getRandomValues`로, 그것도 없으면 시각과 `Math.random`으로 만듭니다 — 보안 값이 아니라 한 계좌 안에서 요청을 가르는 이름표입니다.
 */
export function newIsaRequestId(): string {
  const source: Partial<Pick<Crypto, "randomUUID" | "getRandomValues">> | undefined = globalThis.crypto;
  if (source && typeof source.randomUUID === "function") {
    return source.randomUUID();
  }
  const bytes = new Uint8Array(16);
  if (source && typeof source.getRandomValues === "function") {
    source.getRandomValues(bytes);
  } else {
    for (let index = 0; index < bytes.length; index += 1) bytes[index] = Math.floor(Math.random() * 256);
  }
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("");
  return `r${Date.now().toString(36)}-${hex}`;
}

/** 이 오류 뒤에 화면을 다시 읽어야 하는가(화면이 서버와 어긋났다는 뜻 — 없는 행·이미 시작·시작 전·이미 적힌 지시). */
export function isaErrorNeedsReload(code: IsaErrorCode | null): boolean {
  return code === "not-found" || code === "already-started" || code === "not-started" || code === "already-recorded";
}
