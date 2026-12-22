/**
 * 매크로 화면(/macro)의 절 주소 — 정본 하나(P5a). 매크로 화면의 절 닻(SectionAnchor id)과 목차가 같은 id를 씁니다. React를 모르는 순수 모듈(ADR 0004).
 *
 * 다른 화면이 매크로로 잇는 링크(국면 화면의 '연결')는 절 조각 없이 화면 경로(`macroPath`)로 갑니다 — 매크로 화면은 자료가 온 뒤 위 절들이 자라 해시
 * 스크롤이 그 절에 머물지 않고, 주소를 바로 열면 셸이 그린 뒤에 닻이 생겨 스크롤하지 않습니다(QA-641). 화면 안 목차는 절 id로 같은 화면의
 * 조각(`#id`)을 씁니다(components/patterns SectionIndex).
 *
 * id는 소문자·하이픈만(주소 조각 그대로 — 인코딩 없음)이고 'macro-'로 시작해 다른 화면의 id와 겹치지 않습니다. 절을 더하거나 이름을 바꾸면 여기와 매크로
 * 화면의 목차를 함께 고칩니다(옛 주소의 조각은 브라우저가 무시할 뿐 화면은 열림 — 맨 위).
 */
import { TABS } from "./nav";

export const MACRO_SECTIONS = {
  indicators: "macro-indicators",
  fx: "macro-fx",
  spreads: "macro-spreads",
  ratePath: "macro-rate-path",
  risk: "macro-risk",
  advanced: "macro-advanced",
  single: "macro-single",
  scraped: "macro-scraped",
  calendar: "macro-calendar",
} as const;

export type MacroSection = keyof typeof MACRO_SECTIONS;

/**
 * 절 이름 — 매크로 화면 목차 칸의 이름(lib/macroScreen macroIndexItems)이자, 다른 화면이 매크로로 잇는 링크 글이 어느 절인지 적을 때 쓰는 이름(국면 '연결').
 * 두 곳이 같은 이름이어야 링크를 따라간 사용자가 목차에서 그 절을 찾습니다.
 */
export const MACRO_SECTION_LABELS: Readonly<Record<MacroSection, string>> = {
  indicators: "지표",
  fx: "환율 비교",
  spreads: "장단기 금리차",
  ratePath: "금리 경로",
  risk: "신용·변동성",
  advanced: "심화 지표",
  single: "단독 차트",
  scraped: "비공식 시세",
  calendar: "경제 캘린더",
};

/** 매크로 화면 경로 — 메뉴 표(lib/nav TABS)의 시장 탭 '매크로 지표' 항목. 메뉴 표가 경로의 정본이라 여기서 다시 적지 않습니다. */
export function macroPath(): string {
  const item = TABS.find((tab) => tab.key === "markets")?.items.find((entry) => entry.label === "매크로 지표");
  return item?.href ?? "/macro";
}

