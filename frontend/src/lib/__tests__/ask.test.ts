/**
 * 문답 화면의 순수 함수(lib/ask — ADR 0059) — 응답을 상태로 가르기, 실패의 갈래, 앞 답에서 넘기는 것, 근거 번호, 화면 안 경로, 보내는 키.
 */
import { describe, expect, it } from "vitest";

import { askAnswerView, askHref, askPrevious, askRefNumbers, askRequestFailure, isAskSendKey } from "@/lib/ask";
import { ApiError, NetworkError } from "@/lib/api";
import type { AskReason } from "@/lib/types";

import { askAnswerFull } from "./askFixtures";

const refused = (reason: AskReason | null) => ({ ...askAnswerFull(), available: false, reason, message: "가짜 안내", lines: [], cannotAnswer: null });

describe("askAnswerView — 200 응답의 뜻", () => {
  it("줄이 있으면 답, 없으면 답 없음", () => {
    expect(askAnswerView(askAnswerFull())).toBe("answer");
    expect(askAnswerView({ ...askAnswerFull(), lines: [] })).toBe("none");
  });

  it("사유마다 정해진 상태 — 모르는 사유와 사유 없음은 '답 없음'이 아니라 오류", () => {
    expect(askAnswerView(refused("not_configured"))).toBe("off");
    expect(askAnswerView(refused("account_question"))).toBe("account");
    expect(askAnswerView(refused("no_sources"))).toBe("none");
    expect(askAnswerView(refused("no_grounded_answer"))).toBe("none");
    expect(askAnswerView(refused("engine_failed"))).toBe("error");
    expect(askAnswerView(refused(null))).toBe("error");
    expect(askAnswerView(refused("새로 생긴 사유" as AskReason))).toBe("error");
  });
});

describe("askRequestFailure — 요청 실패의 갈래", () => {
  it("429는 바쁨, 그 밖의 4xx는 거절 — 서버 글 그대로", () => {
    expect(askRequestFailure(new ApiError("앞 질문에 답하는 중입니다.", 429))).toEqual({ kind: "busy", text: "앞 질문에 답하는 중입니다." });
    expect(askRequestFailure(new ApiError("질문은 500자까지입니다.", 400))).toEqual({ kind: "rejected", text: "질문은 500자까지입니다." });
  });

  it("5xx·연결 실패·시간 초과·모르는 예외는 오류", () => {
    expect(askRequestFailure(new ApiError("서버 오류", 500)).kind).toBe("error");
    expect(askRequestFailure(new NetworkError("연결하지 못했습니다")).kind).toBe("error");
    expect(askRequestFailure(new NetworkError("90초 안에 응답하지 않았습니다", true)).kind).toBe("error");
    expect(askRequestFailure("글")).toEqual({ kind: "error", text: "답을 받지 못했습니다." });
  });
});

describe("askPrevious — 다음 질문에 넘기는 것", () => {
  it("주제가 있는 가장 최근 답의 주제와 시장만 — 답의 글은 넘기지 않는다", () => {
    const older = { ...askAnswerFull(), topics: ["REVIEW" as const], market: "KR" as const };
    expect(askPrevious([askAnswerFull(), older])).toEqual({ topics: ["DECISION", "HOLDINGS", "REGIME"], market: "US" });
    expect(askPrevious([{ ...askAnswerFull(), topics: [] }, older])).toEqual({ topics: ["REVIEW"], market: "KR" });
    expect(askPrevious([])).toBeNull();
  });
});

describe("askRefNumbers · askHref", () => {
  it("번호는 근거 목록의 차례(1부터) — 목록에 없는 근거는 뺀다", () => {
    const { sources } = askAnswerFull();
    expect(askRefNumbers(["holdings:US:claude", "decision:US:claude"], sources)).toEqual([1, 2]);
    expect(askRefNumbers(["regime", "없는 근거"], sources)).toEqual([3]);
  });

  it("이 대시보드 안의 경로만 링크", () => {
    expect(askHref("/paper/us/decisions")).toBe("/paper/us/decisions");
    for (const bad of [null, "", "https://example.test/a", "//example.test/a", "/\\example.test", "javascript:alert(1)", "paper"]) {
      expect(askHref(bad), String(bad)).toBeNull();
    }
  });
});

describe("isAskSendKey", () => {
  const key = { key: "Enter", ctrlKey: false, metaKey: false };
  it("Ctrl·⌘과 함께 누른 Enter만 — 한글 조합 중이면 아니다", () => {
    expect(isAskSendKey({ ...key, ctrlKey: true })).toBe(true);
    expect(isAskSendKey({ ...key, metaKey: true })).toBe(true);
    expect(isAskSendKey(key)).toBe(false);
    expect(isAskSendKey({ ...key, ctrlKey: true, isComposing: true })).toBe(false);
    expect(isAskSendKey({ ...key, ctrlKey: true, keyCode: 229 })).toBe(false);
    expect(isAskSendKey({ ...key, key: "a", ctrlKey: true })).toBe(false);
  });
});
