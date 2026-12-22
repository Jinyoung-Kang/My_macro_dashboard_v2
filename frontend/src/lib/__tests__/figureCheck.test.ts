import { describe, expect, it } from "vitest";

import { figureCheckText, withFigureCheckLine } from "@/lib/figureCheck";
import type { FigureCheckMissing, FigureCheckResult } from "@/lib/types";

const FOUND: FigureCheckResult = {
  version: 1, total: 40, checked: 24, matched: 23, computed: 1, notChecked: 16, missingTotal: 0, missing: [], aiWrittenOnly: 0, truncated: false,
};
const miss = (text: string, reason: FigureCheckMissing["reason"] = "NOT_FOUND"): FigureCheckMissing => ({ text, reason, line: null });
const lost = (missing: FigureCheckMissing[], extra: Partial<FigureCheckResult> = {}): FigureCheckResult => ({
  ...FOUND, matched: 23 - missing.length, missing, missingTotal: missing.length, ...extra,
});

describe("figureCheckText — 숫자 대조 한 줄", () => {
  it("칸이 없는 옛 응답이면 아무것도 보이지 않고, null이면 대조하지 못했다고 적는다", () => {
    expect(figureCheckText(undefined)).toBeNull();
    expect(figureCheckText(null)).toEqual({ tone: "quiet", text: "숫자 대조를 하지 못했습니다" });
  });

  it("모두 찾으면 개수와 견주지 않은 개수를 함께 적는다", () => {
    expect(figureCheckText(FOUND)).toEqual({
      tone: "quiet", text: "숫자 24개를 입력 자료와 대조 — 모두 찾음(짧은 숫자·날짜 16개는 대조 안 함)",
    });
    expect(figureCheckText({ ...FOUND, total: 24, notChecked: 0 })?.text).toBe("숫자 24개를 입력 자료와 대조 — 모두 찾음");
  });

  it("AI가 쓴 값에만 있던 숫자는 '모두 찾음'에 섞지 않고 밝힌다", () => {
    expect(figureCheckText({ ...FOUND, aiWrittenOnly: 4 })?.text)
      .toBe("숫자 24개를 입력 자료와 대조 — 모두 찾음(AI가 쓴 값에만 있는 4개 포함, 짧은 숫자·날짜 16개는 대조 안 함)");
    expect(figureCheckText({ ...FOUND, total: 24, notChecked: 0, aiWrittenOnly: 4 })?.text)
      .toBe("숫자 24개를 입력 자료와 대조 — 모두 찾음(AI가 쓴 값에만 있는 4개 포함)");
  });

  it("줄마다 근거가 다른 답은 그 줄이 근거로 든 자료하고만 견줬다고 적는다", () => {
    expect(figureCheckText(lost([{ ...miss("1,240"), line: 1 }]))?.text).toBe(
      "줄마다 근거로 든 자료에서 찾지 못한 숫자 1개: 1,240. 근거로 달지 않은 다른 자료의 숫자일 수도, 모델이 계산했거나 스스로 정한 기준일 수도, "
        + "잘못 옮긴 값일 수도 있습니다.",
    );
  });

  it("견줄 숫자가 하나도 없으면 '모두 찾음'이라고 하지 않는다", () => {
    expect(figureCheckText({ ...FOUND, total: 16, checked: 0, matched: 0, computed: 0 })).toEqual({ tone: "quiet", text: "대조할 숫자가 없습니다" });
  });

  it("못 찾은 숫자를 적힌 그대로 보이고 까닭을 단정하지 않는다", () => {
    expect(figureCheckText(lost([miss("3.85%"), miss("1,240")]))).toEqual({
      tone: "notice",
      text: "입력 자료에서 찾지 못한 숫자 2개: 3.85%, 1,240. 모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 있습니다.",
    });
    expect(figureCheckText(lost([miss("-1,234억 원", "SIGN")]))?.text).toContain("숫자 1개: -1,234억 원(부호 다름). ");
  });

  it("같은 표기가 되풀이돼도 개수는 표기 수로 센다 — 적힌 것과 개수가 어긋나지 않게", () => {
    expect(figureCheckText(lost([miss("3.85%")], { missingTotal: 3 }))?.text).toContain("숫자 1개: 3.85%. ");
  });

  it("다섯 개까지 적고 나머지는 '외 N개', 상한까지 찼으면 '10개 이상'", () => {
    const seven = ["101", "102", "103", "104", "105", "106", "107"].map((text) => miss(text));
    expect(figureCheckText(lost(seven))?.text).toContain("숫자 7개: 101, 102, 103, 104, 105 외 2개. ");
    const ten = Array.from({ length: 10 }, (_, at) => miss(String(201 + at)));
    expect(figureCheckText(lost(ten, { missingTotal: 31 }))?.text).toContain("숫자 10개 이상: 201, 202, 203, 204, 205 외 여러 개. ");
  });

  it("앞부분만 읽었으면 어느 글에나 그렇게 덧붙인다", () => {
    const cut = "글이 길어 앞부분만 대조했습니다.";
    for (const check of [FOUND, lost([miss("3.85%")]), { ...FOUND, checked: 0, matched: 0, computed: 0 }]) {
      expect(figureCheckText({ ...check, truncated: true })?.text).toMatch(new RegExp(`\\. ${cut}$`));
      expect(figureCheckText(check)?.text).not.toContain(cut);
    }
  });

  it("판정하는 낱말을 쓰지 않는다", () => {
    for (const check of [null, FOUND, lost([miss("3.85%"), miss("+1", "SIGN")])]) {
      expect(figureCheckText(check)?.text).not.toMatch(/틀림|틀린|오류|검증|정확/);
    }
  });
});

describe("withFigureCheckLine — 복사하는 글의 끝", () => {
  it("칸이 있으면 같은 글을 끝에 붙이고, 없으면 글 그대로", () => {
    expect(withFigureCheckLine("본문", undefined)).toBe("본문");
    expect(withFigureCheckLine("본문", null)).toBe("본문\n\n---\n숫자 대조를 하지 못했습니다");
    expect(withFigureCheckLine("본문", FOUND)).toBe(`본문\n\n---\n${figureCheckText(FOUND)?.text}`);
  });
});
