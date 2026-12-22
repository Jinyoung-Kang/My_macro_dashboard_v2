import { render, screen } from "@testing-library/react";
import { describe, expect, it } from "vitest";

import { FigureCheckNote } from "@/components/patterns";
import type { FigureCheckResult } from "@/lib/types";

const FOUND: FigureCheckResult = {
  version: 1, total: 40, checked: 24, matched: 24, computed: 0, notChecked: 16, missingTotal: 0, missing: [], aiWrittenOnly: 0, truncated: false,
};

describe("FigureCheckNote — 숫자 대조 한 줄", () => {
  it("칸이 없는 옛 응답이면 그리지 않는다", () => {
    const { container } = render(<FigureCheckNote check={undefined} />);
    expect(container.childElementCount).toBe(0);
  });

  it("대조하지 못했으면 그 말을 적는다", () => {
    render(<FigureCheckNote check={null} />);
    expect(screen.getByText("숫자 대조를 하지 못했습니다").tagName).toBe("P");
  });

  it("못 찾은 숫자는 한 단계 진한 글색일 뿐 판정 색(경고·성공·등락)을 쓰지 않는다", () => {
    const { rerender } = render(<FigureCheckNote check={FOUND} className="mt-2" />);
    const quiet = screen.getByText(/모두 찾음/).className;
    expect(quiet.split(" ")).toEqual(expect.arrayContaining(["text-text-3", "mt-2"]));
    rerender(
      <FigureCheckNote check={{ ...FOUND, matched: 23, missingTotal: 1, missing: [{ text: "3.85%", reason: "NOT_FOUND", line: null }] }} />,
    );
    const notice = screen.getByText(/찾지 못한 숫자 1개: 3\.85%/).className;
    expect(notice.split(" ")).toContain("text-text-2");
    for (const line of [quiet, notice]) {
      expect(line).not.toMatch(/warn|danger|success|accent|text-(?:up|down)/);
    }
  });
});
