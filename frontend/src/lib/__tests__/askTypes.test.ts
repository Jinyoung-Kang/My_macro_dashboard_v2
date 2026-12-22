/**
 * 문답(ADR 0059·0060) 응답 계약 — 백엔드가 고정한 응답 셋(backend/src/test/resources/ask/*.json)과 화면의 시험 자료(askFixtures)가 같은지 봅니다.
 *
 * 시험 자료에는 lib/types/ask의 타입이 붙어 있어, 백엔드가 칸을 더하거나 빼거나 이름을 바꾸면 여기가 빨갛고 자료를 맞추면 tsc가 타입을 함께 고치게 합니다.
 */
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

import { askAccountCard, askAnswerFull, askStatusOn } from "./askFixtures";

const backendFixture = (name: string): unknown =>
  JSON.parse(readFileSync(resolve(__dirname, "../../../../backend/src/test/resources/ask", name), "utf8"));

describe("문답 응답 계약 — 백엔드 고정본과 화면 시험 자료", () => {
  it("답 — answer-full.json", () => {
    expect(askAnswerFull()).toStrictEqual(backendFixture("answer-full.json"));
  });

  it("상태 — status.json", () => {
    expect(askStatusOn()).toStrictEqual(backendFixture("status.json"));
  });

  it("계좌 카드 — account-card.json", () => {
    expect(askAccountCard()).toStrictEqual(backendFixture("account-card.json"));
  });

  it("줄의 근거는 모두 근거 목록에 있고, 인용 표시는 줄이 실제로 인용한 근거와 같다", () => {
    const answer = askAnswerFull();
    const refs = new Set(answer.lines.flatMap((line) => line.refs));
    expect(answer.sources.filter((source) => source.cited).map((source) => source.key).sort()).toEqual([...refs].sort());
  });
});
