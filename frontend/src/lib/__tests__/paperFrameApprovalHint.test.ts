import { describe, expect, it } from "vitest";

import {
  APPROVAL_HINT_KEYS_SHOWN,
  APPROVAL_HINT_LEAD,
  APPROVAL_HINT_NOTE,
  APPROVAL_HINT_UNREAD,
  frameApprovalHintView,
} from "@/lib/paperFrameApprovalHint";
import type { PaperFrameApprovalHint } from "@/lib/types";

/** 승인 첫 효과 안내의 화면 글 — 값은 모두 합성입니다(2026-12-14 아침을 본뜬 시각). */
const HINT: PaperFrameApprovalHint = {
  asOfKst: "2026-12-14 06:55 KST",
  markets: [
    { market: "US", dormantReason: null, sessionOpen: false, openWindow: null, nextDecision: { tradingDate: "2026-12-11", atKst: "2026-12-14 22:45 KST" } },
    { market: "KR", dormantReason: null, sessionOpen: false, openWindow: null, nextDecision: { tradingDate: "2026-12-11", atKst: "2026-12-14 07:00 KST" } },
  ],
  settingsChanges: {
    days: 7,
    rows: [
      { version: 34, changedKeys: ["intradayValues"], createdAtKst: "2026-12-13 16:45 KST" },
      { version: 33, changedKeys: ["frameworkTokenBudget"], createdAtKst: "2026-12-10 22:07 KST" },
    ],
    truncated: false,
  },
};

/** KST 벽시계 → Date. */
const kst = (text: string) => new Date(`${text}+09:00`);
const texts = (lines: { text: string }[]) => lines.map((line) => line.text);

describe("frameApprovalHintView", () => {
  it("시장별 다음 정기 결정과 최근 설정 변경을 받은 시각 그대로 적는다", () => {
    const view = frameApprovalHintView(HINT, kst("2026-12-14T06:56:00"));

    expect(view.lead).toBe(APPROVAL_HINT_LEAD);
    expect(texts(view.markets)).toEqual([
      "미국 다음 정기 결정: 12-14(월) 22:45 KST(기준 거래일 12-11)",
      "한국 다음 정기 결정: 12-14(월) 07:00 KST(기준 거래일 12-11)",
    ]);
    expect(view.settingsTitle).toBe("최근 7일 설정 변경 2건 · 12-14(월) 06:55 KST 기준");
    expect(texts(view.settings)).toEqual([
      "설정 v34 · 12-13(일) 16:45 KST · intradayValues",
      "설정 v33 · 12-10(목) 22:07 KST · frameworkTokenBudget",
    ]);
    expect(view.note).toBe(APPROVAL_HINT_NOTE);
    expect(view.note).toContain("승인을 막지 않습니다");
  });

  it("결정 창 안·정규장 중이면 그 줄을 더하고, 읽은 뒤 지난 시각은 지났다고 적는다", () => {
    const hint: PaperFrameApprovalHint = {
      asOfKst: "2026-12-14 07:10 KST",
      markets: [
        { market: "US", sessionOpen: true, openWindow: null, nextDecision: { tradingDate: "2026-12-14", atKst: "2026-12-15 22:45 KST" } },
        {
          market: "KR",
          sessionOpen: false,
          openWindow: { tradingDate: "2026-12-11", sinceKst: "2026-12-14 07:00 KST", deadlineKst: "2026-12-14 08:30 KST" },
          nextDecision: { tradingDate: "2026-12-14", atKst: "2026-12-15 07:00 KST" },
        },
      ],
      settingsChanges: { days: 7, rows: [], truncated: false },
    };

    const view = frameApprovalHintView(hint, kst("2026-12-14T07:11:00"));
    expect(texts(view.markets)).toEqual([
      "미국 다음 정기 결정: 12-15(화) 22:45 KST(기준 거래일 12-14)",
      "미국 — 지금 정규장 중: 남은 장중 판단이 있으면 그 호출이 정기 결정보다 먼저 새 판을 읽습니다.",
      "한국 다음 정기 결정: 12-15(화) 07:00 KST(기준 거래일 12-14)",
      "한국 — 지금 결정 창 안(기준 거래일 12-11, 12-14(월) 08:30 KST 전까지): 아직 나가지 않은 결정이 있으면 그 결정부터 새 판을 읽습니다.",
    ]);
    expect(view.settingsTitle).toBe("최근 7일 안의 설정 변경이 없습니다 · 12-14(월) 07:10 KST 기준.");
    expect(view.settings).toEqual([]);

    // 화면을 오래 열어 두어 창의 기한과 다음 결정 시각이 지났으면: 창 줄은 빼고, 결정 줄은 지났다고.
    const later = frameApprovalHintView(hint, kst("2026-12-15T07:05:00"));
    expect(texts(later.markets)).toContain("한국 다음 정기 결정: 12-15(화) 07:00 KST(기준 거래일 12-14) — 이 시각이 지났습니다. 화면을 새로 고치면 다시 계산합니다.");
    expect(texts(later.markets).some((text) => text.includes("결정 창 안"))).toBe(false);

    // 분 시계가 아직 없으면(마운트 전) 받은 그대로.
    expect(texts(frameApprovalHintView(hint, null).markets)).toHaveLength(4);
  });

  it("쉬는 시장은 사유를, 달력을 모르는 시장은 —로 적는다(시각을 짐작하지 않음)", () => {
    const view = frameApprovalHintView(
      {
        asOfKst: "2026-12-14 06:55 KST",
        markets: [
          { market: "US", dormantReason: null, sessionOpen: null, openWindow: null, nextDecision: null },
          { market: "KR", dormantReason: "합성 사유 — 한국 계좌가 없습니다", sessionOpen: null, openWindow: null, nextDecision: null },
        ],
        settingsChanges: null,
      },
      null,
    );
    expect(texts(view.markets)).toEqual([
      "미국 다음 정기 결정: —(거래일 달력을 읽지 못해 시각을 알 수 없습니다)",
      "한국 — 정기 결정 없음: 합성 사유 — 한국 계좌가 없습니다",
    ]);
    expect(view.settingsTitle).toBeNull();
  });

  it("응답이 없으면 첫 효과 문장과 '읽지 못했습니다'만 — 바뀐 키가 많으면 줄이고, 더 있으면 알린다", () => {
    for (const missing of [null, undefined]) {
      const view = frameApprovalHintView(missing, kst("2026-12-14T06:56:00"));
      expect(view.lead).toBe(APPROVAL_HINT_LEAD);
      expect(texts(view.markets)).toEqual([APPROVAL_HINT_UNREAD]);
      expect(view.settingsTitle).toBeNull();
      expect(view.settings).toEqual([]);
    }

    const keys = Array.from({ length: APPROVAL_HINT_KEYS_SHOWN + 3 }, (_, index) => `key${index + 1}`);
    const many = frameApprovalHintView(
      { markets: [], settingsChanges: { days: 7, rows: [{ version: 9, changedKeys: keys, createdAtKst: "2026-12-14 09:00 KST" }], truncated: true } },
      null,
    );
    expect(texts(many.markets)).toEqual([APPROVAL_HINT_UNREAD]);
    expect(many.settingsTitle).toBe("최근 7일 설정 변경 1건(더 있을 수 있음 — 최근 판만 훑음)");
    expect(texts(many.settings)).toEqual(["설정 v9 · 12-14(월) 09:00 KST · key1 · key2 · key3 · key4 · key5 · key6 외 3개"]);
  });
});
