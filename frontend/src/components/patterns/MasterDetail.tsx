"use client";

import {
  useEffect,
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type FocusEvent,
  type JSX,
  type KeyboardEvent,
  type MouseEvent,
  type ReactNode,
} from "react";

import { Pager } from "@/components/Pager";
import { Dialog } from "@/components/ui/Dialog";
import { FOCUS_RING, SELECTED_BAR } from "@/components/ui/classes";
import { useSideBySide } from "@/hooks/useSideBySide";
import { useWideShell } from "@/hooks/useWideShell";
import { listKeyAction, SHELL_LIST_ATTR } from "@/lib/shortcuts";

import { InspectorHeadingScope } from "./InspectorFrame";

const DEFAULT_HINT = "줄을 고르면 이 칸에 자세한 값이 나옵니다(j/k·↑↓로 옮김).";

/**
 * 줄 단추 — 좁은 화면(lg 미만) 44px 누름 자리, 넓은 화면 32px(14/20 글 + 위 6px + 아래 5px + 구분선 1px, 마지막 줄은 위아래 6px — DataTable과 같은 셈).
 * 마우스를 올린 줄·고른 줄은 중립 바탕(surface-2)이고 고른 줄에는 왼쪽 3px 잉크 막대(SELECTED_BAR) — 데이터 영역이라 강조 파랑을 쓰지 않습니다(A1).
 */
const ROW = `relative flex min-h-11 w-full min-w-0 items-center gap-2 px-3 py-2 text-left text-body text-text hover:bg-surface-2 motion-safe:transition-colors lg:min-h-0 ${FOCUS_RING}`;
const ROW_LINED = "border-b border-border-subtle lg:pt-1.5 lg:pb-[5px]";
const ROW_LAST = "lg:py-1.5";

/**
 * 검사 칸 배치(`inspectorWidth`) — 옆 칸이 되는 틀 폭(rem)과 크기 질의 클래스. 기준 폭은 크기 질의와 같은 값이어야 합니다(useSideBySide가 같은 폭으로 동작을
 * 바꿈 — 바꾸면 둘을 함께 고칩니다). Tailwind가 클래스를 글로 찾으므로 통째로 적어 둡니다.
 * - narrow(기본): 틀 32rem(`@lg`)부터 목록 오른쪽에 15rem 검사 칸.
 * - wide(작업대 P6 — 결정 로그·제안처럼 검사 내용이 긴 목록): 틀 48rem부터 왼쪽 목록(16~22rem) + 오른쪽 넓은 검사 칸(나머지 폭).
 * 검사 칸은 옆에 놓이면 스크롤 영역 위쪽에 붙되, 긴 화면 목차의 가로 줄이 보이면 그 줄 아래 16px에 붙습니다(--section-strip-h — QA-657, InspectorFrame과 같음).
 */
const LAYOUT = {
  narrow: { minRem: 32, grid: "@lg:grid-cols-[minmax(0,1fr)_15rem]", panel: "@lg:sticky @lg:top-[calc(var(--section-strip-h,0px)+1rem)]" },
  wide: {
    minRem: 48,
    grid: "@min-[48rem]:grid-cols-[minmax(16rem,22rem)_minmax(0,1fr)]",
    panel: "@min-[48rem]:sticky @min-[48rem]:top-[calc(var(--section-strip-h,0px)+1rem)]",
  },
} as const;

/**
 * 붙는 왼쪽 묶음(`stickyList` — 옆 검사 칸 배치에서만)의 높이 한도와 그 안 목록의 스크롤. 한도 = 창 높이 − 상단바 48px − 붙는 자리 16px − 아래 여백 16px(5rem —
 * 긴 화면 목차의 세로 목록 COLUMN_SCROLL과 같은 셈) − 목차 가로 줄(--section-strip-h). 묶음이 그보다 길면(요약이 긴 결정 줄 — 다섯 줄이 1,400~1,900px)
 * 목록만 그 안에서 스크롤하고 아래 덧붙임(쪽 단추)은 늘 보입니다. 목록 끝에서 휠은 본문으로 이어집니다(overscroll-contain을 두지 않음 — 왼쪽 칸 위에서
 * 휠이 멈추지 않게). 스크롤 상자는 가로로도 자르므로 줄의 포커스 링(바깥 2px + 간격 2px)이 잘리지 않게 안쪽 여백 4px + 같은 크기의 음수 바깥 여백.
 */
const STICKY_PANE = "flex max-h-[calc(100dvh-5rem-var(--section-strip-h,0px))] flex-col";
const STICKY_PANE_LIST = "-m-1 min-h-0 overflow-y-auto p-1";
/**
 * 붙는 묶음을 쓰는 목록의 격자 — 고르거나 쪽을 넘길 때 올리는 자리. 틀이 아니라 격자입니다: 틀에는 격자 위에 개수 줄(20px)이 있을 수 있어, 틀을 올리면
 * 묶음이 붙는 자리보다 그만큼 아래에 놓여 높이 한도를 채운 묶음의 아래 끝(쪽 단추)이 화면을 넘습니다(1440×800 프레임 제안 — 4px, QA 스택에서 잼).
 * 격자를 올리면 묶음은 붙어 있던 그 자리 그대로입니다(목록은 움직이지 않고 검사 내용만 머리부터). 위쪽 여백은 16px뿐입니다: 목차 가로 줄이 보이는 화면은
 * 스크롤 상자가 그 줄 높이만큼 위쪽 스크롤 여백(scroll-padding-top — globals.css QA-643)을 이미 두므로, 둘을 더하면 붙는 자리(줄 아래 16px)와 같습니다.
 */
const STICKY_GRID = "scroll-mt-4";

/** 스크롤 상자인 조상을 가리는 overflow-y 값 — sticky가 기준으로 삼는 가장 가까운 조상과 같은 기준(visible·clip이 아닌 것). */
const SCROLL_BOX = /^(auto|scroll|hidden|overlay)$/;

/**
 * 붙는 왼쪽 묶음이 붙는 선의 화면 좌표 — 스크롤 상자의 위 + 묶음의 sticky top(상단바 아래 16px, 목차 가로 줄이 보이면 그 줄 아래 16px — LAYOUT의 panel).
 * 격자를 block:start로 올리면 놓이는 자리와 같습니다(STICKY_GRID). 묶음이 붙는 배치가 아니거나(대화상자 배치 — position이 sticky가 아님) top을 읽지 못하면 null.
 * 스크롤 상자인 조상이 없으면(문서가 스크롤) 창의 위(0)입니다.
 */
function stickyLine(pane: Element): number | null {
  const style = getComputedStyle(pane);
  if (style.position !== "sticky") return null;
  const offset = Number.parseFloat(style.top);
  if (!Number.isFinite(offset)) return null;
  let box = pane.parentElement;
  while (box !== null && !SCROLL_BOX.test(getComputedStyle(box).overflowY)) box = box.parentElement;
  return (box === null ? 0 : box.getBoundingClientRect().top) + offset;
}

/**
 * 붙어 있는 왼쪽 묶음(`stickyList`)의 격자를 머리로 올립니다 — 긴 검사 내용을 내려 읽다가 다른 줄을 고르거나 쪽을 넘길 때, 새 내용을 머리부터 보이게.
 * 묶음이 붙어 있을 때만(묶음의 위가 격자의 위보다 아래) 움직입니다 — 맨 위에서 고를 때는 그대로. 내용이 바뀌기 전에(누른 그 차례에) 부릅니다:
 * 바뀐 뒤에는 짧아진 문서에 스크롤이 먼저 당겨져 붙어 있었는지를 알 수 없습니다. `frame`은 목록-검사의 틀이나 그것을 감싼 요소
 * (부르는 쪽이 쪽 단추를 따로 그리는 복기 기록)이고, 올리는 것은 그 안의 격자입니다(STICKY_GRID). jsdom에는 scrollIntoView가 없어 있을 때만 부릅니다.
 *
 * `whenPassed`(QA-1052 — 줄을 고를 때만 참): 묶음이 붙어 있지 않아도 격자의 위가 붙는 선(stickyLine)보다 위로 지나가 있으면 올립니다. 고른 줄이 없거나 고른 줄의
 * 검사 내용이 묶음보다 짧으면 격자 높이가 묶음 높이와 같아 묶음이 붙을 자리가 없고, 위 조건은 늘 거짓입니다 — 그 자리에서 보이는 줄을 고르면 검사 칸이 화면 위
 * 밖의 머리부터 그려져 긴 내용이 중간부터 보였습니다(QA 스택 1440×800 메모 −157px). 한 방향만 봅니다: 격자가 선 아래면(맨 위·조금만 내림) 그대로입니다.
 * 쪽 넘김·고름 풀기·부르는 쪽의 직접 호출은 거짓 그대로입니다 — 그때는 검사 칸에 새로 보일 것이 없고(안내 글), 올리면 쪽 단추가 누른 자리에서 달아납니다.
 */
export function scrollStuckListToHead(frame: HTMLElement | null, whenPassed = false): void {
  const pane = frame?.querySelector("[data-master-list]") ?? null;
  const grid = pane?.parentElement ?? null;
  if (pane === null || grid === null || typeof grid.scrollIntoView !== "function") return;
  const gridTop = grid.getBoundingClientRect().top;
  let lift = pane.getBoundingClientRect().top - gridTop > 1;
  if (!lift && whenPassed) {
    const line = stickyLine(pane);
    lift = line !== null && gridTop < line - 1;
  }
  if (lift) grid.scrollIntoView({ block: "start" });
}

/** 날짜 묶음(`groupOf`) 하나 — 이어진 같은 key의 줄. key가 null이면 묶음 없이 목록에 바로 둡니다. */
export type MasterDetailGroup = { key: string; label: string; dateTime?: string };

/** 묶음 머리 — 누르지 않는 12px 보조 글(줄 글과 같은 왼쪽 여백), 날짜면 tabular-nums. 첫 묶음은 위 여백을 줄입니다. */
const GROUP_HEADING = "px-3 pb-1 text-xs font-semibold tabular-nums text-text-2";

/**
 * 목록-검사(작업대 실행 명세 §6 SplitPane/MasterDetail — 상세 화면의 보유 탭 등, P4): 왼쪽 목록에서 줄을 고르면 그 줄의 자세한 값을 검사 칸에.
 *
 * - 넓은 화면(lg 이상 — 왼쪽 메뉴가 보이는 폭, useWideShell)이고 이 틀의 폭이 32rem 이상이면: 목록 오른쪽에 검사 칸(15rem — 크기 질의 @container, 그래서 이
 *   부품의 바깥은 폭을 정해 주는 자리여야 합니다: 격자 minmax(0,1fr)·flex 늘임 등, 내용 폭에 맞춰 줄어드는 부모 안에서는 크기 질의 기준이 0으로 줄어듦).
 *   검사 칸은 이름 있는 영역 '{목록 이름} — {고른 줄 이름}'(낭독기 영역 목록에서 무엇을 위한 칸인지 보이게 — 고른 줄이 없으면 '{목록 이름} — 고른 줄 없음')이고,
 *   고른 줄 이름은 제목(기본 h3 — `headingLevel`)으로도 보입니다. 고른 줄이 없으면 안내 글(`inspectorHint`)입니다. 목록이 길어도 고른 줄의 내용이 화면 밖에서 바뀌지
 *   않게 검사 칸은 스크롤 영역 위쪽에 붙어 따라옵니다(sticky).
 *   고름이 포커스를 따라갑니다 — j/k·↑↓·Home·End가 포커스와 고름을 함께 옮기고, 누르기·Enter·Space도 고릅니다. Esc는 고른 줄이 있을 때만 고름을 풉니다.
 *   줄 단추는 고른 줄에 aria-current="true", 모든 줄에 aria-controls(검사 칸).
 * - 넓은 화면이라도 틀의 폭이 32rem 미만이면(1024~약 1053·1280~약 1357의 좁은 가운데 칸 — 기본 폭 나무 메뉴, 잰 값은 진행 기록 §P4) 검사 칸을 목록 아래에
 *   두지 않고 좁은 화면처럼 대화상자로 엽니다 — 아래로 쌓으면 30줄 목록에서 고름이 바뀐 내용이 약 1,350px 아래(화면 밖)에서 그려졌습니다. 폭은
 *   ResizeObserver로 재고(폭 0 — 숨긴 탭·시험 대역 — 이면 모름으로 두고 크기 질의 배치 그대로), 폭이 바뀌면 동작도 따라 바뀝니다.
 * - 좁은 화면(과 위의 좁은 틀): 목록만. 키는 포커스만 옮기고, 누르기·Enter·Space가 공용 대화상자(위쪽 고정·넓은 폭)로 검사 내용을 엽니다(줄 단추 aria-haspopup="dialog").
 *   닫으면 그 줄로 포커스가 돌아갑니다(대화상자의 여는 단추 되돌리기). Esc는 대화상자(Radix)가 닫습니다. 화면을 열 때 대화상자가 저절로 열리지 않게
 *   `autoSelectFirst`는 넓은 화면에서만 씁니다.
 * - 이 배치에서 옆 검사 칸 배치로 바뀌면(창을 넓힘·왼쪽 메뉴 접기) 사용자가 마지막으로 본 줄 — 열려 있던 대화상자의 줄, 없으면 포커스가 있는 줄 — 을
 *   고릅니다(대화상자는 닫힘). 그래서 바뀐 뒤에도 고름·포커스·Tab 정지점이 한 줄입니다(QA-590). 포커스가 목록 밖이면 앞서 고른 줄(없으면 autoSelectFirst의
 *   첫 줄) 그대로입니다. 고른 줄이 없고(옆 칸에서 Esc로 풂) 대화상자 배치 동안 이 목록에서 포커스를 옮기지도 대화상자를 열지도 않았으면 포커스 줄을 고르지
 *   않습니다 — 일부러 푼 고름이 폭만 바뀌어 되살아나지 않게(고른 줄이 없으니 포커스 줄이 Tab 정지점이라 갈라지지 않음).
 * - 목록 키는 목록에 포커스가 있을 때만 이 목록이 받습니다(셸 단축키 아님 — 판정은 lib/shortcuts listKeyAction, 도움말 창의 '목록' 묶음은 이 목록의
 *   data-shell-list 표지로 보임). 처리한 키만 기본 동작을 막습니다. Tab 정지점은 목록에 하나(roving tabindex — 고른 줄, 없으면 마지막 포커스 줄·첫 줄).
 * - 줄 내용(`renderItem`)은 단추 안이라 링크·단추를 넣지 않습니다 — 그런 것은 검사 칸(`renderDetail`)에 둡니다. 줄 안 조작이 필요하면 이 부품이 아니라 DataTable입니다.
 * - `autoSelectFirst`의 첫 줄은 보이는 고름일 뿐 `onSelectedKeyChange`를 부르지 않습니다(사용자가 고르거나 닫으면 그때부터 부름). Esc로 닫은 뒤에는 다시 저절로
 *   고르지 않습니다.
 * - 줄이 없으면 `emptyText`, 불러오는 중·오류면 `placeholder`(목록 대신). `count`는 목록 위 개수 줄('12건' — 함수면 그 글).
 * - 다시 읽기로 줄이 빠질 때의 포커스(QA-940): 포커스가 이 목록(줄 단추·옆 검사 칸·대화상자) 안에 있다가 그 요소가 사라져 <body>로 떨어지면 목록으로
 *   옮깁니다 — 옆 검사 칸 배치면 지금 고른 줄, 아니면 그 줄(아직 있으면)·빠진 줄의 다음 줄(없으면 앞 줄), 줄이 하나도 없으면 목록 머리(빈 안내 글 — 스크립트
 *   포커스 자리). 좁은 화면 대화상자는 그 줄이 빠지면 닫히고 여는 단추가 없어 공용 대화상자의 되돌리기가 하지 못했고, 옆 검사 칸은 내용이 바뀌어 그 안의
 *   요소가 사라졌습니다. 읽기가 바꾼 것이라 화면을 굴리지 않고(preventScroll), 부르는 쪽이 같은 차례에 옮기면(알림함 QA-866·QA-884) 그쪽이 먼저라
 *   한 차례 늦게 봅니다. 포커스가 목록 밖이거나 빈 곳을 눌러 떠났으면 옮기지 않습니다. 빠진 줄의 대화상자는 닫은 것으로 칩니다 — 같은 줄이 다시 와도
 *   저절로 다시 열지 않습니다. 불러오는 중·오류 자리표시(placeholder) 동안은 보지 않습니다.
 *
 * 작업대 P6이 더한 선택 prop(모두 기본값이면 위 동작 그대로):
 * - `inspectorWidth="wide"`: 틀 48rem부터 왼쪽 목록(16~22rem) + 오른쪽 넓은 검사 칸, 그 아래 폭은 대화상자(같은 넓은 폭·위쪽 고정)입니다.
 * - `groupOf`: 줄마다 묶음(날짜 등)을 돌려주면 이어진 같은 key의 줄을 한 묶음으로 — 목록 안에 `<li><hN id>머리</hN><ul aria-labelledby>줄…</ul></li>`
 *   (머리 단계 `groupHeadingLevel` 기본 4, `dateTime`이면 머리 글을 `<time>`으로). null을 돌려준 줄은 묶음 없이 목록에 바로 둡니다. 차례는 부르는 쪽 그대로이고,
 *   j/k·↑↓·Home·End·roving tabindex는 묶음을 건너 이어집니다(목록 표지 data-shell-list는 바깥 목록 하나).
 * - `dialogFocus="title"`: 대화상자를 열면 첫 포커스를 제목에(ui/Dialog initialFocus) — 긴 검사 내용을 제목부터 읽게.
 * - `revealSelectedInDialog`: 대화상자 배치에서 부르는 쪽이 `selectedKey`를 (사용자 누름이 아닌 길로) 바꾸면 그 줄의 대화상자를 엽니다 — 다른 화면에서 넘어온
 *   고름(모의매매 주간 복기 → 프레임 제안)이 좁은 화면에서도 보이게. 같은 키로는 한 번만 열고(닫은 뒤 다시 열지 않음), 그 키의 줄이 아직 없으면 줄이 생길 때 엽니다.
 *   옆 검사 칸 배치에서는 고른 줄이 검사 칸에 보이므로 열지 않습니다.
 * - `dialogDismissible={false}`(작업대 P6 검토 — QA-766): 대화상자를 Esc·바깥 누르기·닫기 단추로 닫지 못하게 합니다(ui/Dialog `dismissible`). 검사 칸 안에서
 *   서버에 쓰는 동안(모의 프레임 제안 승인·거절) 부르는 쪽이 `!busy`로 넘겨, 결과·오류가 나온 뒤에 닫게 합니다(공용 확인 창의 '확인은 결과가 나온 뒤 닫는다'와 같음).
 *   옆 검사 칸 배치로 바뀌어 대화상자가 닫히는 것(사용자가 닫는 것이 아님)은 그대로입니다.
 *
 * 2026-12-15(모의매매 복기 기록 — 사용자 요청)이 더한 선택 prop(둘 다 없으면 목록은 격자 칸에 바로 놓이고 DOM이 그대로):
 * - `listFooter`: 목록 아래, 같은 왼쪽 칸에 그리는 것(쪽 단추 등). 목록과 한 묶음(div)이 됩니다.
 * - `stickyList`: 옆 검사 칸 배치에서 그 왼쪽 묶음(목록 + `listFooter`)을 스크롤 영역 위쪽에 붙입니다(검사 칸과 같은 자리 — --section-strip-h 아래 16px).
 *   검사 내용이 화면보다 훨씬 긴 목록(주간 복기 — 수천 px)에서 내려 읽는 동안 목록이 화면 밖으로 올라가 왼쪽 칸이 비지 않게. 목록이 짧을 때(쪽으로 나눈 몇 줄)만 씁니다 —
 *   묶음에는 화면 높이 한도가 있어(STICKY_PANE) 그보다 길면 목록만 그 안에서 스크롤하고 아래 덧붙임·쪽 단추는 늘 보입니다. 붙어 있는 동안 줄을 고르거나
 *   고름을 풀면(누르기·j/k·Esc) 격자를 머리로 올립니다(scrollStuckListToHead) — 부르는 쪽이 고름을 바꾸는 길(자기 쪽 단추)은 부르는 쪽이 같은 함수를 부릅니다.
 *   묶음이 붙어 있지 않아도(고른 줄이 없거나 검사 내용이 짧아 격자 높이가 묶음 높이와 같음) 격자가 붙는 선 위로 지나가 있으면 줄을 고를 때 올립니다(QA-1052).
 *   고른 줄이 그 스크롤 상자 밖이면(다른 화면에서 넘어온 고름) 상자 안에서만 굴려 보이게 합니다.
 * - `pageSize`(결정 기록·프레임 제안 — 같은 날 사용자 요청): 목록을 그 줄 수씩 쪽으로 나누고 목록 아래 같은 왼쪽 칸에 쪽 단추(공용 Pager — 이름 '{목록 이름} 쪽',
 *   한 쪽뿐이면 없음)를 그립니다. 줄은 모두 넘겨받습니다 — `count`는 전체 수이고, 줄 키(j/k·Home·End)·Tab 정지점·빠진 줄의 포커스(QA-940)는 보이는 쪽 안에서 봅니다.
 *   쪽은 <b>닻이 있으면 그 줄의 쪽</b>입니다 — 옆 검사 칸 배치는 고른 줄, 대화상자 배치는 열린 대화상자의 줄. 그래서 부르는 쪽이 바꾼 고름(다른 화면에서 넘어온
 *   제안 — `revealSelectedInDialog` 포함)과 다시 읽기로 밀린 줄을 쪽이 따라가고, 읽던 검사 내용·대화상자가 쪽 밖으로 빠져 닫히지 않습니다. 닻이 없으면 마지막으로
 *   보인 쪽(범위를 넘으면 마지막 쪽)입니다. 쪽 단추는 쪽만 옮기고 고름을 풉니다(`onSelectedKeyChange(null)` — 옆 검사 칸은 안내 글로) — 첫 줄을 저절로 고르지
 *   않아 검사 내용을 읽는 요청이 쪽을 넘길 때 나가지 않고, 대화상자 배치에서 대화상자가 저절로 열리지 않습니다. 그래서 부르는 쪽은 null을 받아들여야 합니다
 *   (null을 첫 줄로 되돌리는 화면 — 복기 기록 — 은 `listFooter`에 자기 쪽 단추를 둡니다). 다른 목록으로 바뀌면(계좌 바꿈) 부르는 쪽이 key로 새로 그려 첫 쪽부터.
 */
export function MasterDetail<T>({
  label,
  items,
  itemKey,
  itemLabel,
  renderItem,
  renderDetail,
  selectedKey,
  onSelectedKeyChange,
  autoSelectFirst = false,
  count,
  emptyText = "표시할 항목이 없습니다.",
  placeholder,
  inspectorHint = DEFAULT_HINT,
  headingLevel = 3,
  inspectorWidth = "narrow",
  groupOf,
  groupHeadingLevel = 4,
  dialogFocus = "content",
  revealSelectedInDialog = false,
  dialogDismissible = true,
  listFooter,
  stickyList = false,
  pageSize,
}: {
  /** 목록 이름(ul aria-label) — 예 '상위 보유 종목'. */
  label: string;
  items: readonly T[];
  itemKey: (item: T) => string;
  /** 검사 칸 제목(기본 h3)·대화상자 이름 — 줄 단추 안에는 `renderItem`만 그립니다(줄 단추 이름은 그 글). */
  itemLabel: (item: T) => string;
  /** 줄 내용(단추 안 — 링크·단추를 넣지 않음). */
  renderItem: (item: T) => ReactNode;
  /** 검사 칸 내용(PropertyList·링크). */
  renderDetail: (item: T) => ReactNode;
  /** 주면 고른 줄을 부르는 쪽이 쥡니다. */
  selectedKey?: string | null;
  onSelectedKeyChange?: (key: string | null) => void;
  /** 넓은 화면에서 고른 줄이 없으면 첫 줄을 보입니다. */
  autoSelectFirst?: boolean;
  count?: boolean | ((count: number) => string);
  emptyText?: ReactNode;
  placeholder?: ReactNode;
  inspectorHint?: string;
  /** 넓은 화면 검사 칸 제목의 단계 — 기본 3(패널 h2 안의 목록). 목록이 화면 제목(h1) 바로 아래에 놓이면 2, 패널 안 작은 제목(h3) 아래면 4. */
  headingLevel?: 2 | 3 | 4;
  /** 검사 칸 배치 — narrow(기본 — 32rem부터 옆 15rem) 또는 wide(48rem부터 왼쪽 목록 + 오른쪽 넓은 검사 칸). */
  inspectorWidth?: "narrow" | "wide";
  /** 줄의 묶음(날짜 등) — 이어진 같은 key를 한 묶음으로. null이면 묶음 없이. */
  groupOf?: (item: T) => MasterDetailGroup | null;
  /** 묶음 머리의 단계 — 기본 4. */
  groupHeadingLevel?: 3 | 4;
  /** 대화상자를 열 때 첫 포커스 — 내용(기본) 또는 제목. */
  dialogFocus?: "content" | "title";
  /** 대화상자 배치에서 부르는 쪽이 selectedKey를 바꾸면 그 줄의 대화상자를 엽니다. */
  revealSelectedInDialog?: boolean;
  /** 대화상자를 사용자가 닫을 수 있는가(기본 참) — 검사 칸 안에서 서버에 쓰는 동안 거짓으로. */
  dialogDismissible?: boolean;
  /** 목록 아래, 같은 왼쪽 칸에 그리는 것(쪽 단추 등). */
  listFooter?: ReactNode;
  /** 옆 검사 칸 배치에서 왼쪽 묶음(목록 + listFooter)을 스크롤 영역 위쪽에 붙입니다 — 짧은 목록에만. */
  stickyList?: boolean;
  /** 주면 목록을 그 줄 수씩 쪽으로 나눕니다(쪽 단추는 목록 아래 같은 칸). 쪽을 넘기면 고름을 풉니다 — 부르는 쪽이 null을 받아들여야 합니다. */
  pageSize?: number;
}): JSX.Element {
  const wide = useWideShell();
  const Heading = headingLevel === 2 ? "h2" : headingLevel === 4 ? "h4" : "h3";
  const GroupHeading = groupHeadingLevel === 3 ? "h3" : "h4";
  const layout = LAYOUT[inspectorWidth];
  const frameRef = useRef<HTMLDivElement>(null);
  const side = useSideBySide(frameRef, wide, layout.minRem);
  // 검사 칸을 목록 옆에 두는가 — 넓은 화면이고 틀 폭이 32rem 이상(재지 못했으면 크기 질의 배치에 맡김). 아니면 좁은 화면처럼 대화상자로 엽니다.
  const inline = wide && side !== false;
  const baseId = useId();
  const inspectorId = `${baseId}-inspector`;
  const [ownSelected, setOwnSelected] = useState<string | null>(null);
  // 사용자가 직접 고르거나 닫은 뒤에는 첫 줄을 저절로 고르지 않습니다.
  const [autoOff, setAutoOff] = useState(false);
  const [focusKey, setFocusKey] = useState<string | null>(null);
  const [dialogKey, setDialogKey] = useState<string | null>(null);
  const buttons = useRef(new Map<string, HTMLButtonElement>());
  const inspectorRef = useRef<HTMLElement>(null);
  const emptyRef = useRef<HTMLDivElement>(null);
  const listRef = useRef<HTMLUListElement>(null);
  // 쪽(pageSize) — 닻(고른 줄·열린 대화상자의 줄)이 없을 때 보일 쪽. 아래 effect가 보이는 쪽을 따라 적어, 닻이 사라져도(Esc·대화상자 닫기) 쪽이 그대로입니다.
  const [heldPage, setHeldPage] = useState(1);

  const allKeys = items.map(itemKey);
  const chosen = selectedKey !== undefined ? selectedKey : ownSelected;
  const known = chosen !== null && allKeys.includes(chosen) ? chosen : null;
  const autoKey = inline && autoSelectFirst && !autoOff && allKeys.length > 0 ? allKeys[0] : null;
  // 옆 검사 칸의 고른 줄(검사 칸에 보이는 줄). 대화상자로 여는 배치에는 고른 줄이 없습니다.
  const current = inline ? (known ?? autoKey) : null;
  // 쪽으로 나누면(pageSize) 닻의 쪽, 닻이 없으면 쥔 쪽 — 아래부터 keys·shown은 보이는 쪽의 줄입니다(나누지 않으면 전체 그대로).
  const per = pageSize !== undefined && Number.isFinite(pageSize) && pageSize >= 1 ? Math.floor(pageSize) : null;
  const pages = per === null ? 1 : Math.max(1, Math.ceil(allKeys.length / per));
  const anchorKey = current ?? (!inline ? dialogKey : null);
  const anchorIndex = anchorKey === null ? -1 : allKeys.indexOf(anchorKey);
  const page = per === null ? 1 : anchorIndex >= 0 ? Math.floor(anchorIndex / per) + 1 : Math.min(Math.max(1, heldPage), pages);
  const pageStart = per === null ? 0 : (page - 1) * per;
  const shown = per === null ? items : items.slice(pageStart, pageStart + per);
  const keys = per === null ? allKeys : allKeys.slice(pageStart, pageStart + per);
  const currentItem = current === null ? null : shown[keys.indexOf(current)];
  const tabStop = current ?? (focusKey !== null && keys.includes(focusKey) ? focusKey : null) ?? keys[0] ?? null;
  const dialogIndex = !inline && dialogKey !== null ? keys.indexOf(dialogKey) : -1;
  const dialogItem = dialogIndex >= 0 ? shown[dialogIndex] : null;
  useEffect(() => {
    if (per !== null && heldPage !== page) setHeldPage(page);
  }, [per, heldPage, page]);

  // 붙어 있는 왼쪽 묶음의 격자를 머리로(위 scrollStuckListToHead) — 고름·쪽이 바뀌기 전, 누른 그 차례에. 줄을 고를 때는(whenPassed) 묶음이 붙어 있지 않아도
  // 격자가 붙는 선 위로 지나가 있으면 올립니다(QA-1052 — 고른 줄 없이·짧은 내용을 고른 채 화면을 내린 경우).
  const headIfStuck = (whenPassed = false) => {
    if (inline && stickyList) scrollStuckListToHead(frameRef.current, whenPassed);
  };

  const select = (key: string | null) => {
    headIfStuck(key !== null);
    setAutoOff(true);
    if (selectedKey === undefined) setOwnSelected(key);
    onSelectedKeyChange?.(key);
  };

  // 부르는 쪽이 바꾼 고름을 대화상자로 보이기(revealSelectedInDialog) — 마지막으로 본 키(같은 키로는 한 번만). 옆 칸 배치에서도 적어 두어, 그 키를 옆 칸에서
  // 본 뒤 좁아질 때 대화상자가 저절로 열리지 않게 합니다. 키의 줄이 아직 없으면(자료를 읽는 중) 적지 않고 줄이 생길 때 엽니다.
  // 줄이 있는지는 전체 줄로 봅니다(쪽으로 나눠도 다른 쪽의 줄을 엶 — 대화상자의 줄이 닻이라 쪽이 따라감).
  const revealed = useRef<string | null>(null);
  const keyList = keys.join("\n");
  const allKeyList = allKeys.join("\n");
  useEffect(() => {
    if (!revealSelectedInDialog) return;
    const key = selectedKey ?? null;
    if (key === null) {
      revealed.current = null;
      return;
    }
    if (revealed.current === key || !allKeyList.split("\n").includes(key)) return;
    revealed.current = key;
    if (!inline) setDialogKey(key);
  }, [revealSelectedInDialog, selectedKey, allKeyList, inline]);

  // 쪽이 바뀌면 붙는 묶음 안 목록의 스크롤을 맨 위로, 고른 줄이 그 스크롤 상자 밖이면(다른 화면에서 넘어온 고름 — 긴 줄의 쪽) 상자 안에서만 굴려 보이게 합니다.
  // 본문은 굴리지 않습니다(scrollIntoView를 쓰지 않음 — 부르는 쪽이 그 절로 옮기는 스크롤과 겹치지 않게). 스크롤 상자가 아닌 목록(한도 안)은 아무 일도 없습니다.
  const shownPage = useRef(page);
  useLayoutEffect(() => {
    const pane = listRef.current;
    if (pane === null) return;
    if (shownPage.current !== page) {
      shownPage.current = page;
      pane.scrollTop = 0;
    }
    if (!inline || !stickyList || current === null) return;
    const button = buttons.current.get(current);
    if (button === undefined) return;
    const box = pane.getBoundingClientRect();
    const rowBox = button.getBoundingClientRect();
    if (rowBox.top < box.top) pane.scrollTop -= box.top - rowBox.top;
    else if (rowBox.bottom > box.bottom) pane.scrollTop += Math.min(rowBox.top - box.top, rowBox.bottom - box.bottom);
  }, [page, current, inline, stickyList]);

  // 쪽 단추 — 쪽만 옮기고 고름을 풉니다(위 설명). 대화상자 배치에는 고른 줄이 없고 대화상자가 열린 동안은 쪽 단추를 누를 수 없습니다(모달).
  const onPage = (next: number) => {
    headIfStuck();
    setHeldPage(next);
    if (inline && current !== null) select(null);
  };

  // 직전 그리기의 배치(옆 검사 칸인가) — 첫 그리기는 null(바뀐 것으로 치지 않음). effect 안에서만 읽고 씁니다.
  const wasInline = useRef<boolean | null>(null);
  // 대화상자 배치로 바뀔 때의 포커스 줄(focusKey)과, 그 배치 동안 대화상자를 연 적이 있는가 — 넓어질 때 사용자가 그 배치에서 목록을 건드렸는지 봅니다.
  const narrowFocus = useRef<string | null>(null);
  const narrowOpened = useRef(false);
  // 대화상자 배치 → 옆 검사 칸 배치로 바뀌는 그리기(QA-590): 사용자가 마지막으로 본 줄을 고릅니다 — 열려 있던 대화상자의 줄, 없으면 포커스가 있는
  // 이 목록의 줄. 고르지 않으면 앞서 고른 줄이나 autoSelectFirst의 첫 줄이 고른 줄·Tab 정지점으로 남아 포커스 줄과 갈라졌습니다(포커스 링은 7번 줄,
  // 고른 막대·검사 칸은 0번 줄, Shift+Tab이 같은 목록의 0번 줄로). 포커스가 목록 밖이면 그대로(앞서 고른 줄·첫 줄)입니다.
  // 다만 고른 줄이 없고(옆 칸에서 Esc로 풂) 대화상자 배치 동안 포커스 줄이 그대로이며 대화상자도 열지 않았으면 고르지 않습니다 — 일부러 푼 고름이
  // 폭만 바뀌어 되살아나고 onSelectedKeyChange가 다시 불렸습니다(검토). 이때는 고른 줄이 없어 포커스 줄이 Tab 정지점이므로 갈라지지 않습니다.
  // 열려 있던 대화상자는 닫은 것으로 칩니다 — 그대로 두면 다시 좁아질 때 저절로 다시 열립니다. 이 그리기에서 대화상자는 이미 닫혀 그려지고(dialogItem은
  // 대화상자 배치에서만), 고름이 부르는 쪽(onSelectedKeyChange)에 닿으므로 그리는 중이 아니라 화면에 칠하기 전(layout effect)에 맞춥니다.
  // 줄이 있는지는 줄 단추 표(buttons — 이번 그리기의 줄)로 봅니다. 고르기는 select와 같은 일입니다(effect 의존을 값으로 두려고 풀어 씀).
  useLayoutEffect(() => {
    const before = wasInline.current;
    wasInline.current = inline;
    if (!inline) {
      if (before !== false) {
        narrowFocus.current = focusKey;
        narrowOpened.current = false;
      }
      if (dialogKey !== null) narrowOpened.current = true;
      return;
    }
    if (dialogKey !== null) setDialogKey(null);
    if (before !== false) return;
    const active = document.activeElement;
    const activeKey = active instanceof HTMLElement ? active.getAttribute("data-item-key") : null;
    const focused = activeKey !== null && buttons.current.get(activeKey) === active ? activeKey : null;
    // 포커스 줄을 따라 고르는가 — 고른 줄이 있거나(갈라짐 막기), 대화상자 배치 동안 포커스 줄이 바뀌었거나 대화상자를 열었으면.
    const followFocus = current !== null || focused !== narrowFocus.current || narrowOpened.current;
    const seen = (dialogKey !== null && buttons.current.has(dialogKey) ? dialogKey : null) ?? (followFocus ? focused : null);
    if (seen === null || seen === current) return;
    setAutoOff(true);
    if (selectedKey === undefined) setOwnSelected(seen);
    onSelectedKeyChange?.(seen);
  }, [inline, dialogKey, current, selectedKey, onSelectedKeyChange, focusKey]);

  // 다시 읽기로 줄이 빠질 때의 포커스(QA-940 — 위 설명). 이 목록 안에서 마지막으로 포커스를 받은 요소와 그 줄(대화상자는 DOM이 이 틀 밖이지만 React 이벤트는
  // 포털을 건너 이 틀까지 올라옴). 그 줄이 빠지면 빠진 차례의 다음 줄(없으면 앞 줄)을 함께 적어 둡니다(next — 타이머가 돌 때는 차례가 이미 바뀜).
  const lastFocus = useRef<{ element: Element; key: string | null; next: string | null } | null>(null);
  const hasPlaceholder = placeholder !== undefined && placeholder !== null && placeholder !== false;
  const hasListFooter = listFooter !== undefined && listFooter !== null && listFooter !== false;
  const onFrameFocus = (event: FocusEvent<HTMLDivElement>) => {
    const target: Element = event.target;
    const frame = frameRef.current;
    let key: string | null;
    if (frame !== null && frame.contains(target)) {
      const rowKey = target.getAttribute("data-item-key");
      if (rowKey !== null && buttons.current.get(rowKey) === target) key = rowKey;
      else if (inspectorRef.current?.contains(target)) key = current;
      else {
        lastFocus.current = null;
        return;
      }
    } else {
      key = dialogKey;
    }
    lastFocus.current = { element: target, key, next: null };
  };
  const onFrameBlur = (event: FocusEvent<HTMLDivElement>) => {
    const record = lastFocus.current;
    if (record === null || record.element !== event.target) return;
    // 다른 요소로 옮김 — 이 목록 안이면 onFocus가 새로 적습니다.
    if (event.relatedTarget !== null) {
      lastFocus.current = null;
      return;
    }
    // 옮겨 간 곳이 없음 — 요소가 사라졌거나(지킬 것), 빈 곳을 눌렀거나(<body> — 지움), 창 전환(포커스 요소 그대로 — 지킴).
    window.setTimeout(() => {
      if (lastFocus.current === record && record.element.isConnected && document.activeElement !== record.element) lastFocus.current = null;
    }, 0);
  };
  const keysRef = useRef<readonly string[]>([]);
  const currentRef = useRef<string | null>(current);
  const inlineRef = useRef(inline);
  useEffect(() => {
    if (hasPlaceholder) return undefined;
    const before = keysRef.current;
    const keys = keyList === "" ? [] : keyList.split("\n");
    keysRef.current = keys;
    currentRef.current = current;
    inlineRef.current = inline;
    // 대화상자의 줄이 빠짐 — 닫은 것으로 칩니다(다시 와도 저절로 열지 않음).
    if (!inline && dialogKey !== null && !keys.includes(dialogKey)) setDialogKey(null);
    const record = lastFocus.current;
    if (record === null) return undefined;
    if (record.key !== null && !keys.includes(record.key) && before.includes(record.key)) {
      const index = before.indexOf(record.key);
      record.next =
        before.slice(index + 1).find((key) => keys.includes(key)) ??
        before
          .slice(0, index)
          .reverse()
          .find((key) => keys.includes(key)) ??
        null;
    }
    let inner = 0;
    const outer = window.setTimeout(() => {
      inner = window.setTimeout(() => {
        if (lastFocus.current !== record || record.element.isConnected) return;
        const active = document.activeElement;
        if (active !== null && active !== document.body) return;
        lastFocus.current = null;
        const now = keysRef.current;
        const has = (key: string | null): key is string => key !== null && now.includes(key);
        const chosenNow = inlineRef.current ? currentRef.current : null;
        const key = has(chosenNow) ? chosenNow : has(record.key) ? record.key : has(record.next) ? record.next : (now[0] ?? null);
        const target = key === null ? emptyRef.current : (buttons.current.get(key) ?? null);
        target?.focus({ preventScroll: true });
      }, 0);
    }, 0);
    return () => {
      window.clearTimeout(outer);
      window.clearTimeout(inner);
    };
    // items — 줄 차례가 같아도 내용이 바뀌면(검사 칸 안 단추가 사라짐) 다시 봅니다.
  }, [hasPlaceholder, items, keyList, current, inline, dialogKey]);

  const onRowClick = (key: string, event: MouseEvent<HTMLButtonElement>) => {
    // 누르기가 포커스를 옮기지 않는 브라우저(사파리)에서도 대화상자를 닫은 뒤 이 줄로 돌아오게 먼저 포커스를 둡니다.
    event.currentTarget.focus();
    setFocusKey(key);
    if (inline) {
      if (key !== current) select(key);
    } else {
      setDialogKey(key);
    }
  };

  const onListKeyDown = (event: KeyboardEvent<HTMLUListElement>) => {
    const action = listKeyAction(event.nativeEvent);
    if (action === null || keys.length === 0) return;
    if (action === "close") {
      if (inline && current !== null) {
        event.preventDefault();
        select(null);
      }
      return;
    }
    const fromKey = (event.target as HTMLElement).closest?.("[data-item-key]")?.getAttribute("data-item-key") ?? tabStop;
    const from = fromKey === null ? -1 : keys.indexOf(fromKey);
    const last = keys.length - 1;
    const to =
      action === "first" ? 0 : action === "last" ? last : action === "next" ? Math.min(from + 1, last) : Math.max(from - 1, 0);
    event.preventDefault();
    const key = keys[to];
    buttons.current.get(key)?.focus();
    setFocusKey(key);
    if (inline && key !== current) select(key);
  };

  const countText =
    count === undefined || count === false ? null : typeof count === "function" ? count(items.length) : `${items.length.toLocaleString("ko-KR")}건`;

  let list: ReactNode;
  if (hasPlaceholder) {
    list = <div className="min-w-0">{placeholder}</div>;
  } else if (shown.length === 0) {
    // 안내 글은 낱말 사이에서 꺾습니다(공용 글 부품의 break-keep 규약 — 공백 없는 긴 글은 비상으로 꺾음, QA-661).
    // 줄이 모두 빠졌을 때 포커스를 받을 목록 머리(QA-940) — Tab 차례에는 없음(tabIndex -1).
    list = (
      <div ref={emptyRef} tabIndex={-1} className={`min-w-0 py-1 text-sm text-text-2 break-keep wrap-anywhere ${FOCUS_RING}`}>
        {emptyText}
      </div>
    );
  } else {
    const row = (item: T, index: number) => {
      const key = keys[index];
      const isCurrent = key === current;
      return (
        <li key={key} className="min-w-0">
          <button
            type="button"
            ref={(element) => {
              if (element) buttons.current.set(key, element);
              else buttons.current.delete(key);
            }}
            data-item-key={key}
            tabIndex={key === tabStop ? 0 : -1}
            aria-current={inline && isCurrent ? "true" : undefined}
            aria-controls={inline ? inspectorId : undefined}
            aria-haspopup={inline ? undefined : "dialog"}
            aria-expanded={inline ? undefined : dialogKey === key}
            onClick={(event) => onRowClick(key, event)}
            onFocus={() => setFocusKey(key)}
            className={`${ROW} ${index === shown.length - 1 ? ROW_LAST : ROW_LINED} ${isCurrent ? "bg-surface-2" : ""}`.trim()}
          >
            {isCurrent ? <span aria-hidden="true" className={SELECTED_BAR} /> : null}
            <span className="min-w-0 flex-1">{renderItem(item)}</span>
          </button>
        </li>
      );
    };
    list = (
      <ul
        ref={listRef}
        aria-label={label}
        {...{ [SHELL_LIST_ATTR]: "" }}
        onKeyDown={onListKeyDown}
        className={`flex min-w-0 flex-col ${inline && stickyList ? STICKY_PANE_LIST : ""}`.trim()}
      >
        {groupOf
          ? groupRuns(shown, groupOf).flatMap((run, runIndex) => {
              // 묶음 없는 줄(null)은 바깥 목록에 바로, 묶음은 머리(id) + 그 머리를 이름으로 하는 목록 — 한 겹 배열로 펼쳐 줄마다 key가 있게.
              if (run.group === null) return run.indexes.map((index) => row(shown[index], index));
              const headingId = `${baseId}-group-${run.indexes[0]}`;
              return [
                <li key={`group-${run.indexes[0]}`} className="min-w-0">
                  <GroupHeading id={headingId} className={`${GROUP_HEADING} ${runIndex === 0 ? "pt-1" : "pt-3"}`}>
                    {run.group.dateTime ? <time dateTime={run.group.dateTime}>{run.group.label}</time> : run.group.label}
                  </GroupHeading>
                  <ul aria-labelledby={headingId} className="flex min-w-0 flex-col">
                    {run.indexes.map((index) => row(shown[index], index))}
                  </ul>
                </li>,
              ];
            })
          : shown.map((item, index) => row(item, index))}
      </ul>
    );
  }

  return (
    <div ref={frameRef} onFocus={onFrameFocus} onBlur={onFrameBlur} className="@container min-w-0">
      {countText !== null && !hasPlaceholder ? <p className="mb-1 text-xs tabular-nums text-text-2">{countText}</p> : null}
      {/* 두 칸 격자는 검사 칸이 서거나(줄이 있음) 자리표시가 그 자리를 잡을 때만 — 줄이 없으면 검사 칸이 없어 안내 글이 왼쪽 칸에 갇히고 오른쪽 15rem이
          비었습니다(QA-661). 읽는 중·오류 자리표시는 값이 온 뒤의 목록 폭과 같게 두 칸 그대로(QA-651). */}
      <div className={`grid min-w-0 gap-3 ${inline && (hasPlaceholder || items.length > 0) ? layout.grid : ""} ${inline && stickyList ? STICKY_GRID : ""}`.replace(/\s+/g, " ").trim()}>
        {hasListFooter || stickyList || per !== null ? (
          // 왼쪽 묶음(목록 + 쪽 단추·아래 덧붙임) — 붙이면 self-start가 있어야 격자 칸 안에서 붙습니다(검사 칸과 같은 자리 클래스). 붙는 묶음은 높이 한도 안의
          // 세로 flex라 목록(ul)만 줄어 스크롤하고 쪽 단추는 줄지 않습니다.
          <div data-master-list="" className={`min-w-0 ${inline && stickyList ? `self-start ${layout.panel} ${STICKY_PANE}` : ""}`.trim()}>
            {list}
            {per !== null && !hasPlaceholder ? <Pager page={page} pages={pages} onChange={onPage} label={label} /> : null}
            {listFooter}
          </div>
        ) : (
          list
        )}
        {inline && !hasPlaceholder && items.length > 0 ? (
          // 옆에 놓이면 스크롤 영역 위쪽에 붙어 따라옵니다(긴 목록 아래쪽 줄을 골라도 검사 내용이 보임) — self-start가 있어야 격자 칸 안에서 붙습니다.
          // 긴 화면 목차의 가로 줄이 보이면 그 줄 아래 16px에 붙습니다(--section-strip-h — 목차가 적는 잰 줄 높이, 없으면 0 — QA-657, InspectorFrame과 같음).
          // data-side-inspector — 안의 내용이 '옆 검사 칸 안'을 CSS로 가릴 표시입니다(대화상자는 이 밖에 그려짐): 읽는 동안의 자리를 옆 칸에서만 키우는 데 씁니다(QA-1049).
          <section
            ref={inspectorRef}
            id={inspectorId}
            data-side-inspector=""
            aria-label={`${label} — ${currentItem !== null && currentItem !== undefined ? itemLabel(currentItem) : "고른 줄 없음"}`}
            className={`min-w-0 self-start rounded-control border border-border p-3 ${layout.panel}`}
          >
            {currentItem !== null && currentItem !== undefined ? (
              <>
                <Heading className="break-keep wrap-anywhere text-heading-sm text-text">{itemLabel(currentItem)}</Heading>
                <div className="mt-2 min-w-0">
                  <InspectorHeadingScope level={headingLevel}>{renderDetail(currentItem)}</InspectorHeadingScope>
                </div>
              </>
            ) : (
              <p className="text-sm text-text-2">{inspectorHint}</p>
            )}
          </section>
        ) : null}
      </div>
      {/* 좁은 화면·좁은 틀의 검사 대화상자 — 닫혀 있으면 내용이 DOM에 없습니다. 옆 검사 칸 배치로 바뀌면(dialogItem이 없어짐) 닫힙니다. */}
      <Dialog
        open={dialogItem !== null && dialogItem !== undefined}
        onOpenChange={(open) => {
          if (!open) setDialogKey(null);
        }}
        title={dialogItem !== null && dialogItem !== undefined ? itemLabel(dialogItem) : label}
        size="lg"
        placement="top"
        initialFocus={dialogFocus}
        dismissible={dialogDismissible}
      >
        {dialogItem !== null && dialogItem !== undefined ? (
          <div className="mt-3 min-w-0">
            <InspectorHeadingScope level={2}>{renderDetail(dialogItem)}</InspectorHeadingScope>
          </div>
        ) : null}
      </Dialog>
    </div>
  );
}

/** 이어진 같은 묶음 key의 줄 차례(줄 번호) — 묶음이 null인 줄은 그 줄 하나가 묶음 없는 차례입니다. */
function groupRuns<T>(items: readonly T[], groupOf: (item: T) => MasterDetailGroup | null): { group: MasterDetailGroup | null; indexes: number[] }[] {
  const runs: { group: MasterDetailGroup | null; indexes: number[] }[] = [];
  items.forEach((item, index) => {
    const group = groupOf(item);
    const last = runs[runs.length - 1];
    if (group !== null && last !== undefined && last.group !== null && last.group.key === group.key) last.indexes.push(index);
    else runs.push({ group, indexes: [index] });
  });
  return runs;
}
