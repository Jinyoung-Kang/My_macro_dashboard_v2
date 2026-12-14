import { EMPTY } from "./format";
import { parseKstStamp } from "./paperLive";
import type { PaperFrameApprovalHint, PaperFrameApprovalHintMarket } from "./types/paper";

/**
 * 프레임 제안 승인 확인 상자의 '첫 효과' 안내(2026-12-14) — 서버 응답(`approvalHint`)을 화면 글로 옮깁니다. 읽기 전용 안내이고 승인 단추·확인 글·보내는 요청과
 * 무관합니다(승인을 막지 않음). 시각은 서버가 계산한 글자 그대로이고, 화면은 그 시각이 지났는지만 분 시계로 견줍니다(읽은 뒤 오래 열어 둔 화면).
 */

/** 한 판의 바뀐 키를 몇 개까지 적는가 — 넘으면 '외 n개'. */
export const APPROVAL_HINT_KEYS_SHOWN = 6;

export interface FrameApprovalHintLine {
  key: string;
  text: string;
}

export interface FrameApprovalHintView {
  title: string;
  /** 첫 효과 문장(늘 참 — 응답이 없어도 보임). */
  lead: string;
  /** 시장별 줄(다음 정기 결정·결정 창·정규장). 응답이 없으면 '읽지 못했습니다' 한 줄. */
  markets: FrameApprovalHintLine[];
  /** 최근 설정 변경의 머리 글 — 응답이 없으면 null. */
  settingsTitle: string | null;
  /** 최근 설정 변경 줄(최근 순). */
  settings: FrameApprovalHintLine[];
  /** 맺는 글(겹침의 뜻·한계·막지 않음). */
  note: string;
}

export const APPROVAL_HINT_TITLE = "첫 효과 안내";
export const APPROVAL_HINT_LEAD
  = "승인하면 바로 새 판이 되고, 그 뒤의 모든 Claude 호출(정기·수동 결정, 장중 판단, 주간 복기, 마감 브리핑)이 새 판을 읽습니다.";
export const APPROVAL_HINT_NOTE
  = "같은 결정에 다른 조건 변경의 첫 효과가 겹치면 효과를 가를 수 없습니다('실험 조건을 한 날 한 번'). 이 승인 뒤에 저장할 변경은 여기에 보이지 않습니다. "
  + "안내일 뿐 승인을 막지 않습니다.";
export const APPROVAL_HINT_UNREAD = "시장별 다음 정기 결정 시각과 최근 설정 변경은 읽지 못했습니다.";

const WEEKDAYS = ["일", "월", "화", "수", "목", "금", "토"];
const MARKET_LABELS: Readonly<Record<string, string>> = { US: "미국", KR: "한국" };

/** "2026-12-14" → "12-14(월)". 알아볼 수 없으면 받은 글자 그대로, 없으면 "—". */
function dayText(date: string | null | undefined): string {
  if (typeof date !== "string" || date === "") return EMPTY;
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
  if (!match) return date;
  const at = new Date(Date.UTC(Number(match[1]), Number(match[2]) - 1, Number(match[3])));
  if (Number.isNaN(at.getTime()) || at.getUTCDate() !== Number(match[3])) return date;
  return `${match[2]}-${match[3]}(${WEEKDAYS[at.getUTCDay()]})`;
}

/** "2026-12-14 22:45 KST" → "12-14(월) 22:45 KST". 형식이 다르면 받은 글자 그대로, 없으면 "—". */
function stampText(stamp: string | null | undefined): string {
  if (typeof stamp !== "string" || stamp === "") return EMPTY;
  const match = /^(\d{4}-\d{2}-\d{2}) (\d{2}:\d{2}) KST$/.exec(stamp);
  return match ? `${dayText(match[1])} ${match[2]} KST` : stamp;
}

/** 그 시각이 지났는가 — 지금이나 시각을 모르면 false(짐작하지 않음). */
function passed(stamp: string | null | undefined, now: Date | null): boolean {
  const at = parseKstStamp(stamp);
  return at !== null && now !== null && now.getTime() >= at;
}

function marketLines(row: PaperFrameApprovalHintMarket, now: Date | null): FrameApprovalHintLine[] {
  const label = MARKET_LABELS[row.market] ?? row.market;
  if (row.dormantReason) {
    return [{ key: `${row.market}-dormant`, text: `${label} — 정기 결정 없음: ${row.dormantReason}` }];
  }
  const next = row.nextDecision;
  if (!next?.atKst) {
    return [{ key: `${row.market}-next`, text: `${label} 다음 정기 결정: ${EMPTY}(거래일 달력을 읽지 못해 시각을 알 수 없습니다)` }];
  }
  const lines: FrameApprovalHintLine[] = [];
  const base = next.tradingDate ? `(기준 거래일 ${dayText(next.tradingDate).slice(0, 5)})` : "";
  lines.push({
    key: `${row.market}-next`,
    text: passed(next.atKst, now)
      ? `${label} 다음 정기 결정: ${stampText(next.atKst)}${base} — 이 시각이 지났습니다. 화면을 새로 고치면 다시 계산합니다.`
      : `${label} 다음 정기 결정: ${stampText(next.atKst)}${base}`,
  });
  const window = row.openWindow;
  if (window && !passed(window.deadlineKst, now)) {
    const of = window.tradingDate ? `기준 거래일 ${dayText(window.tradingDate).slice(0, 5)}, ` : "";
    lines.push({
      key: `${row.market}-window`,
      text: `${label} — 지금 결정 창 안(${of}${stampText(window.deadlineKst)} 전까지): 아직 나가지 않은 결정이 있으면 그 결정부터 새 판을 읽습니다.`,
    });
  }
  if (row.sessionOpen === true) {
    lines.push({
      key: `${row.market}-session`,
      text: `${label} — 지금 정규장 중: 남은 장중 판단이 있으면 그 호출이 정기 결정보다 먼저 새 판을 읽습니다.`,
    });
  }
  return lines;
}

function keysText(keys: readonly string[] | null | undefined): string {
  const list = Array.isArray(keys) ? keys.filter((key): key is string => typeof key === "string" && key !== "") : [];
  if (list.length === 0) return EMPTY;
  const shown = list.slice(0, APPROVAL_HINT_KEYS_SHOWN).join(" · ");
  return list.length > APPROVAL_HINT_KEYS_SHOWN ? `${shown} 외 ${list.length - APPROVAL_HINT_KEYS_SHOWN}개` : shown;
}

/**
 * 승인 확인 상자의 안내 글. 응답이 없으면(옛 서버·계산 실패) 첫 효과 문장과 '읽지 못했습니다'만 — 시각·변경을 짐작해 적지 않습니다.
 *
 * @param now 분 시계(마운트 전에는 null — 그동안은 받은 시각 그대로)
 */
export function frameApprovalHintView(hint: PaperFrameApprovalHint | null | undefined, now: Date | null): FrameApprovalHintView {
  const view: FrameApprovalHintView = {
    title: APPROVAL_HINT_TITLE,
    lead: APPROVAL_HINT_LEAD,
    markets: [{ key: "unread", text: APPROVAL_HINT_UNREAD }],
    settingsTitle: null,
    settings: [],
    note: APPROVAL_HINT_NOTE,
  };
  if (!hint) return view;

  const rows = Array.isArray(hint.markets) ? hint.markets : [];
  view.markets = rows.flatMap((row) => marketLines(row, now));
  if (view.markets.length === 0) view.markets = [{ key: "unread", text: APPROVAL_HINT_UNREAD }];

  const changes = hint.settingsChanges;
  if (changes) {
    const days = typeof changes.days === "number" ? changes.days : null;
    const span = days === null ? "최근" : `최근 ${days}일`;
    const list = Array.isArray(changes.rows) ? changes.rows : [];
    const asOf = hint.asOfKst ? ` · ${stampText(hint.asOfKst)} 기준` : "";
    if (list.length === 0) {
      view.settingsTitle = `${span} 안의 설정 변경이 없습니다${asOf}.`;
    } else {
      view.settingsTitle = `${span} 설정 변경 ${list.length}건${changes.truncated ? "(더 있을 수 있음 — 최근 판만 훑음)" : ""}${asOf}`;
      view.settings = list.map((row, index) => ({
        key: `settings-${row.version ?? index}`,
        text: `설정 v${row.version ?? EMPTY} · ${stampText(row.createdAtKst)} · ${keysText(row.changedKeys)}`,
      }));
    }
  }
  return view;
}
