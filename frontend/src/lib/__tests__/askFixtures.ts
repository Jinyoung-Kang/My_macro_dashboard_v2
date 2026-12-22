/**
 * 문답(/ask) 화면 테스트의 고정 응답 — 백엔드의 고정본 backend/src/test/resources/ask/*.json과 같은 내용(가짜 값)입니다. 같은지는
 * askTypes.test.ts가 보고, 타입(lib/types/ask)에 맞는지는 tsc가 봅니다. 백엔드 고정본을 고치면 여기도 함께 고칩니다.
 *
 * 테스트 파일이 아니라 자료라 vitest가 따로 돌리지 않습니다(이름이 *.test.ts가 아님). 함수마다 새 객체를 돌려줘 고쳐 써도 서로 섞이지 않습니다.
 */
import type { AskAccountCard, AskAnswer, AskStatus } from "../types";

/** answer-full.json — 줄 둘·근거 셋(인용하지 않은 근거 하나는 시각·링크 모름)·답하지 못한 부분·숫자 대조가 모두 있는 답. */
export function askAnswerFull(): AskAnswer {
  return {
    available: true,
    reason: null,
    message: null,
    lines: [
      {
        text: "Claude 계좌는 12-21 세션 결정에서 새로 사지 않았습니다. 목표 노출은 45%이고 지금 노출은 44.2%라 더 살 폭이 작다고 적었습니다.",
        refs: ["decision:US:claude", "holdings:US:claude"],
      },
      {
        text: "보유 AAA의 스탑은 $118.40이고 지금 가격 $125.95에서 -5.99% 거리입니다. 결정문은 신용 스프레드 3.85%를 관망의 이유로 들었습니다.",
        refs: ["holdings:US:claude", "decision:US:claude"],
      },
    ],
    cannotAnswer: "다음 결정에서 살지는 자료에 없습니다.",
    sources: [
      {
        key: "decision:US:claude",
        title: "Claude 계좌(미국) 정기 결정 · 2026-12-21 세션",
        asOfKst: "2026-12-21 22:46 KST",
        href: "/paper/us/decisions",
        cited: true,
      },
      {
        key: "holdings:US:claude",
        title: "Claude 계좌(미국) 보유와 스탑",
        asOfKst: "2026-12-22 06:10 KST",
        href: "/paper/us/holdings",
        cited: true,
      },
      { key: "regime", title: "국면 판정", asOfKst: null, href: null, cited: false },
    ],
    topics: ["DECISION", "HOLDINGS", "REGIME"],
    market: "US",
    figureCheck: {
      version: 1,
      total: 7,
      checked: 5,
      matched: 3,
      computed: 1,
      notChecked: 2,
      missingTotal: 1,
      missing: [{ text: "3.85%", reason: "NOT_FOUND", line: 1 }],
      aiWrittenOnly: 1,
      truncated: false,
    },
    model: "claude-sonnet-5-6",
    generatedAtKst: "2026-12-22 06:15 KST",
    quota: { used: 3, limit: 40 },
  };
}

/** status.json — 문답과 계좌 카드가 모두 켜진 상태. */
export function askStatusOn(): AskStatus {
  return { available: true, reason: null, quota: { used: 3, limit: 40 }, accountCards: true };
}

/** account-card.json — ISA 잔고 카드. 가격을 모르는 종목이 있어 평가액과 그 칸이 null입니다. */
export function askAccountCard(): AskAccountCard {
  return {
    topic: "ISA_BALANCE",
    state: "OK",
    title: "ISA 잔고",
    asOf: "2026-12-22T06:30:00Z",
    basis: "직전 종가 기준 — 화면의 ISA 탭은 실시간 가격이라 다를 수 있습니다",
    rows: [
      { label: "현금", value: "1,000,000원" },
      { label: "평가액", value: null },
    ],
    tables: [
      {
        title: "보유",
        columns: ["종목", "수량", "직전 종가", "평가액"],
        rows: [
          ["가짜종목A(000001)", "10주", "10,000원", "100,000원"],
          ["가짜종목B(000002)", "5주", null, null],
        ],
      },
    ],
    notes: ["가격을 모르는 종목 1개: 가짜종목B(000002)"],
    path: "/paper/kr/isa",
  };
}
