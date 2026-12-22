/** 금리 경로의 표시 규칙(lib/ratePath, ADR 0061) — 모르는 값은 null·'—'이고 0이나 옆 값으로 채우지 않는다. 금리는 지어낸 값. */
import { describe, expect, it } from "vitest";
import { meetingsText, ratePathChartRows, ratePathKpis } from "@/lib/ratePath";

const POLICY = { targetLow: 1, targetHigh: 1.25, targetAsOf: "2026-12-21", effr: 1.14, effrAsOf: "2026-12-18" };

describe("금리 경로 타일", () => {
  it("목표 범위와 EFFR — 기준일은 값마다 따로", () => {
    const [target, effr] = ratePathKpis(POLICY);
    expect(target).toMatchObject({ value: "1.00 ~ 1.25", unit: "%", asOf: "2026-12-21" });
    expect(effr).toMatchObject({ value: 1.14, unit: "%", asOf: "2026-12-18" });
  });

  it("받지 못한 값은 모름 — 하단이나 상단 하나만 없으면 그쪽만 '—'", () => {
    expect(ratePathKpis(null).map((item) => item.value)).toEqual([null, null]);
    expect(ratePathKpis({ ...POLICY, targetLow: null, targetHigh: null, effr: null }).map((item) => item.value)).toEqual([null, null]);
    expect(ratePathKpis({ ...POLICY, targetLow: null })[0].value).toBe("— ~ 1.25");
  });
});

describe("금리 경로 그래프·성명일", () => {
  it("달마다 기준일 값과 일주일 전 값, 모르면 null(선이 끊김)", () => {
    expect(ratePathChartRows([
      { month: "2026-12", symbol: "ZQZ26.CBT", price: 98.86, impliedRate: 1.14, impliedRateWeekAgo: null, meetings: ["2026-12-09"] },
      { month: "2027-01", symbol: "ZQF27.CBT", price: null, impliedRate: null, impliedRateWeekAgo: 1.2, meetings: null },
    ])).toEqual([{ date: "2026-12", current: 1.14, weekAgo: null }, { date: "2027-01", current: null, weekAgo: 1.2 }]);
  });

  it("회의 없는 달('없음')과 일정을 모르는 달('—')은 다른 글", () => {
    expect(meetingsText(["2026-12-09"])).toBe("12-09");
    expect(meetingsText(["2027-01-05", "2027-01-27"])).toBe("01-05, 01-27");
    expect(meetingsText([])).toBe("없음");
    expect(meetingsText(null)).toBe("—");
  });
});
