/**
 * 문답(/ask, 운영자 전용 — ADR 0059·0060) 화면의 순수 함수(ADR 0004) — 응답을 화면의 상태로 가르고, 글·경로·키를 정합니다.
 *
 * 화면의 상태는 계약(docs/specs/2026-12-22-ask-checks-contract.md) §3-5의 여덟 가지입니다. 서버가 완성해 준 글(429·오류의 message)은 고쳐 쓰지 않습니다.
 */
import { endpoints } from "./endpoints";
import type { AskAccountTopic, AskAnswer, AskPrevious } from "./types";

/** 질문의 글자 수 상한(서버와 같음 — 넘으면 400). */
export const ASK_QUESTION_MAX = 500;
/** 답을 기다리는 한도 — 넘으면 오류로 끝내고 다시 보내지 않습니다. */
export const ASK_TIMEOUT_MS = 90_000;
/** 화면 메모리에 두는 답의 수. */
export const ASK_ENTRIES_MAX = 20;

/** 예시 질문 — 누르면 입력칸만 채웁니다. */
export const ASK_EXAMPLES = [
  "오늘 왜 안 샀어?",
  "보유 종목마다 스탑까지 얼마나 남았어?",
  "지난 결정의 무효화 조건은 뭐야?",
  "최근 복기에서 반복된 오류가 뭐였어?",
] as const;

/** 계좌 카드 단추 — 차례와 이름. */
export const ASK_ACCOUNT_TOPICS: readonly { topic: AskAccountTopic; label: string }[] = [
  { topic: "REAL_STATUS", label: "실제 매매 상태" },
  { topic: "REAL_ORDERS", label: "실제 주문" },
  { topic: "REAL_VALUATION", label: "실제 계좌 평가" },
  { topic: "ISA_PENDING", label: "ISA 대기 지시" },
  { topic: "ISA_BALANCE", label: "ISA 잔고" },
];

/** 200 응답이 화면에서 뜻하는 것 — 답·답 없음·계좌 질문은 목록에 쌓고, 꺼짐·오류는 입력칸 옆의 안내입니다. */
export type AskAnswerView = "answer" | "none" | "account" | "off" | "error";

export function askAnswerView(answer: AskAnswer): AskAnswerView {
  if (answer.reason === "account_question") return "account";
  if (answer.reason === "not_configured") return "off";
  if (answer.available) return answer.lines.length > 0 ? "answer" : "none";
  // 모르는 사유는 오류로 봅니다 — '자료에 답이 없음'으로 읽히면 안 됩니다.
  return answer.reason === "no_sources" || answer.reason === "no_grounded_answer" ? "none" : "error";
}

/** 답을 받지 못한 까닭 — `busy`(429)와 `rejected`(그 밖의 4xx)는 서버가 준 글 그대로, `error`만 횟수가 쓰였을 수 있습니다. */
export interface AskFailure {
  kind: "off" | "busy" | "rejected" | "error";
  text: string;
}

/** 요청 실패 → 안내. 상태는 ApiError의 status 칸으로 읽습니다(연결 실패·시간 초과는 0, 칸이 없으면 모름). */
export function askRequestFailure(error: unknown): AskFailure {
  const status = typeof error === "object" && error !== null ? (error as { status?: unknown }).status : undefined;
  const text = error instanceof Error && error.message ? error.message : "답을 받지 못했습니다.";
  if (status === 429) return { kind: "busy", text };
  if (typeof status === "number" && status >= 400 && status < 500) return { kind: "rejected", text };
  return { kind: "error", text };
}

/** 다음 질문에 넘길 앞 답의 주제·시장 — 주제가 있는 가장 최근 답(`answers`는 최신이 앞). 없으면 null. 답의 글은 넘기지 않습니다. */
export function askPrevious(answers: readonly AskAnswer[]): AskPrevious | null {
  const last = answers.find((answer) => answer.topics.length > 0);
  return last ? { topics: last.topics, market: last.market } : null;
}

/** 줄이 인용한 근거의 번호 — `sources`의 차례(1부터), 작은 번호부터. 목록에 없는 근거는 뺍니다. */
export function askRefNumbers(refs: readonly string[], sources: AskAnswer["sources"]): number[] {
  return sources.flatMap((source, at) => (refs.includes(source.key) ? [at + 1] : []));
}

/** 이 대시보드 안의 경로만 링크로 씁니다 — 다른 사이트로 가는 주소(`https:`·`//`)와 빈 값은 null. */
export function askHref(href: string | null): string | null {
  return href !== null && /^\/(?![/\\])/.test(href) ? href : null;
}

/** 계좌 카드 한 장의 주소. */
export function askAccountPath(topic: AskAccountTopic): string {
  return `${endpoints.ask.account}?topic=${topic}`;
}

/** 보내는 키인가 — Ctrl(⌘)+Enter. 한글 조합 중(isComposing·keyCode 229)의 Enter는 입력기가 씁니다. */
export function isAskSendKey(event: { key: string; ctrlKey: boolean; metaKey: boolean; isComposing?: boolean; keyCode?: number }): boolean {
  if (event.isComposing || event.keyCode === 229) return false;
  return event.key === "Enter" && (event.ctrlKey || event.metaKey);
}
