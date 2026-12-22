"use client";

import { type ReactNode, useEffect, useId, useRef, useState } from "react";
import { DataTable, InspectorSubheading, type PropertyItem, PropertyList, Timeline, type TimelineEntry } from "@/components/patterns";
import { Button, buttonClasses, Callout, ErrorState, FOCUS_RING, Freshness, Loading, Panel, SEGMENT_TRACK, segmentClasses } from "@/components/ui";
import type { ActionBarItem } from "@/components/ui/ActionBar";
import { ClockIcon } from "@/components/ui/icons";
import { IntradayPlansPanel } from "@/components/screens/paper/IntradayPlansPanel";
import { firstLoadPending, useApi } from "@/hooks/useApi";
import { useAsyncAction } from "@/hooks/useAsyncAction";
import { useElapsedSeconds } from "@/hooks/useElapsedSeconds";
import { useMinuteClock } from "@/hooks/useMinuteClock";
import { apiPost } from "@/lib/api";
import { endpoints } from "@/lib/endpoints";
import { EMPTY } from "@/lib/format";
import { FIRST_ANSWER_CAP_MS } from "@/lib/info";
import {
  bookOptions,
  candidatesNote,
  claude2CheckpointLine,
  claude2WindowLines,
  krClaude2CheckpointLine,
  CLAUDE_COST_NOTE,
  claudeDecisionView,
  type ClosedSignalRow,
  type ContributionRow,
  decisionBookNote,
  decisionBooks,
  decisionKindLabel,
  decisionMeta,
  decisionOrdersText,
  decisionRunBlocked,
  decisionStatusBadge,
  DECISION_VIEWS,
  type DecisionViewKey,
  formatRatioPercent,
  isTimedBook,
  jsonTitle,
  orderReasonText,
  orderSizeText,
  orderStatusBadge,
  PAPER_SOURCES,
  type PoolRow,
  prettyJson,
  type RankingRow,
  resolveDecisionBook,
  ruleDecisionView,
  runDecisionResultView,
  selectedBadge,
  sideClass,
  sideLabel,
  type SignalCandidateRow,
  type SignalEventRow,
  type SkippedRow,
  storedText,
  timingLabel,
} from "@/lib/paper";
import {
  krDecisionBookNote,
  krDecisionExtras,
  krDecisionKindLabel,
  krDecisionRunBlocked,
  krDecisionWindowText,
  krLatestJudgedGates,
  krManualDecisionNote,
  krPricesFinalText,
  krRuleDecisionView,
  krStartRecords,
} from "@/lib/paperKr";
import type { PaperMarketCode } from "@/lib/paperMarket";
import { type DecisionTimelineRow, decisionTimelineEntries, PAPER_LIST_PAGE_SIZE } from "@/lib/paperTimeline";
import type {
  PaperBookSummary,
  PaperDecisionDetailResponse,
  PaperDecisionsResponse,
  PaperDecisionSummary,
  PaperJobRun,
  PaperOrder,
  PaperRunDecisionResult,
  PaperSettingsResponse,
  PaperStatusResponse,
} from "@/lib/types";
import { DetailFold } from "./DetailFold";
import { TickerName } from "./TickerName";
import { Claude2CheckpointLine, Claude2WindowList } from "./Claude2StartSection";
import { ClaudeDecisionBody } from "./ClaudeDecisionBody";
import { GateIndicatorBody } from "./GateIndicatorBody";
import { KrGateTable, KrRuleDecisionBody } from "./KrRuleDecisionBody";
import { PaperBadge, PaperBadges } from "./PaperBadge";
import { PaperTabAccount, PaperTabActions } from "./PaperTabHeader";
import { ReviewsSection } from "./ReviewsSection";

/** 결정 목록에 보일 최근 건수. */
const RECENT_LIMIT = 50;

/** 머리 동작 '지금 결정 실행'의 키(ActionBar data-action) — 확인 상자를 닫으면 이 단추로 포커스를 돌립니다. */
const RUN_ACTION = "decision-run";

/**
 * 결정 로그 탭 — 책(규칙·Claude)을 골라 거래일마다의 결정 기록을 시각순 목록(거래일 묶음)으로 봅니다. 줄을 고르면 그 결정의 상세(규칙 책: 선정·신호 풀·
 * 13F 신호 이벤트·매수 후보와 점수 기여·매도 신호·주문·고르지 못한 후보·게이트 참고, Claude 책: 판단·제안 주문·검증·사용량·입력 패킷)를 검사 칸(좁은
 * 화면은 대화상자)에 그때 읽습니다 — 목록 50건의 상세를 미리 다 읽으면 신호 이벤트·패킷이 수백 줄씩 붙어 탭이 무거워집니다.
 *
 * Claude 책의 '지금 결정 실행'은 Claude를 한 번 부르므로(비용·하루 호출 상한) 확인 단계를 한 번 거칩니다.
 *
 * 숫자는 결정 기록(서버 계산) 그대로이고, 화면은 기관 이름을 붙이고 표로 늘어놓기만 합니다(ADR 0004). 책 목록은 개요 응답에서
 * 받습니다(page.tsx) — 수동 결정이 성공하면 이 탭의 목록과 개요(onChanged)를 함께 다시 읽습니다(결정이 주문을 내면 책 카드가 바뀜).
 *
 * 탭 맨 위의 '결정 기록 · 주간 복기'로 Claude 계좌의 주간 복기({@link ReviewsSection}, 2단계 D)를 봅니다 — 복기는 계좌를 고르지 않습니다
 * (Claude 계좌만). 복기가 낸 제안을 누르면 프레임 탭으로 옮겨 그 제안을 강조합니다(onOpenProposal, page.tsx).
 *
 * <b>한국</b>(`market` "KR", 2단계 명세 §4-16 F2): 계좌는 kr_rules·kr_claude, 수동 결정은 kr_claude만(확인 창에 수동 호출 문턱·결정 창 —
 * POST run/decision?market=KR). 상세는 한국 규칙 계좌 본문(KrRuleDecisionBody — 여섯 게이트·기한 지남·선정·보유 매도 판정)과 Claude 본문에 한국
 * 칸(게이트·기한 지남 건너뜀·출발·사건 줄)을 더하고, 결정 목록 아래 '출발·게이트 기록'(상태 응답 작업 기록)을 둡니다.
 */
export function DecisionsSection({
  books,
  onChanged,
  initialBook = "",
  onOpenProposal,
  market = "US",
}: {
  books: PaperBookSummary[];
  onChanged: () => void;
  /** 처음 고를 계좌 코드(개요의 계좌 상세에서 넘어올 때). 목록에 없으면 기본 계좌로 엽니다. */
  initialBook?: string;
  /** 주간 복기의 제안 링크 — 프레임 탭으로 옮겨 그 제안을 강조합니다. */
  onOpenProposal?: (id: number) => void;
  /** 화면의 시장 — 한국은 한국 계좌·수동 결정 경로(?market=KR)·한국 상세. 미국 화면은 예전 그대로. */
  market?: PaperMarketCode;
}) {
  const korea = market === "KR";
  const [view, setView] = useState<DecisionViewKey>("decisions");
  const [picked, setPicked] = useState(initialBook);
  const code = resolveDecisionBook(picked, books);
  const list = useApi<PaperDecisionsResponse>(code ? endpoints.paper.decisions(code, RECENT_LIMIT) : null, 60_000);

  // 성공 결과는 그것을 받은 계좌와 한 값으로 쥡니다 — 성공했을 때만 적고 새 실행을 시작할 때 비웁니다(QA-1026). useAsyncAction의 result는 다음 실행이
  // 진행 중이거나 실패해도 앞 결과를 남겨, 규칙 계좌의 결과 글이 Claude 계좌의 실행 아래에 보였습니다.
  const [ran, setRan] = useState<{ book: string; result: PaperRunDecisionResult } | null>(null);
  const run = useAsyncAction(
    async (book: string) => {
      const result = await apiPost<PaperRunDecisionResult>(
        korea ? endpoints.paper.market("KR").runDecision : endpoints.paper.runDecision, { book },
      );
      setRan({ book, result });
      return result;
    },
    "결정을 내지 못했습니다.",
  );
  const elapsed = useElapsedSeconds(run.busy);
  // 버튼 결과는 그 책을 보고 있을 때만 — 다른 책으로 바꾼 뒤 옛 책의 결과가 새 책 이름 아래 남지 않게(보유 탭과 같음).
  const [ranFor, setRanFor] = useState<string | null>(null);
  // 넓은 배치(옆 검사 칸)에서 고른 결정(줄 키 = 결정 번호). 좁은 배치는 줄을 누르면 대화상자로 열고 고름을 쥐지 않습니다(목록-검사). 계좌를 바꾸면 비웁니다.
  const [openKey, setOpenKey] = useState<string | null>(null);
  // Claude 책 수동 결정의 확인 단계 — 어느 책에서 열었는지(책을 바꾸면 닫힌 것으로 봄).
  const [confirmingFor, setConfirmingFor] = useState<string | null>(null);
  // 한국 — 출발·게이트 기록(작업 기록)과 수동 호출 문턱(호출 사용량), 확인 창의 결정 창(설정). 미국 Claude 계좌2를 고르면 — 결정 창 세 줄(상태 응답
  // claude2 묶음: 다음 결정·개장 전 컷오프·이번 결정 주기 호출 / 상한 — 출발 뒤에는 출발 카드가 없어 여기서 봄, 화면 점검 권장 ⓐ).
  const timed = !korea && isTimedBook(code);
  // 미국 계좌1(claude)도 상태를 읽습니다 — 자유 시점 판을 켰을 때의 장중 판단 묶음(status.intraday, ADR 0027). 꺼져 있으면 그 칸이 없어 그리지 않습니다.
  const status = useApi<PaperStatusResponse>(
    korea ? endpoints.paper.market("KR").status : timed || code === "claude" ? endpoints.paper.status : null, 60_000,
  );
  // 분 시계 — 다음 결정 시각이 지났으면 '결정 창 열림'(출발 카드와 같은 줄, lib/paper claude2WindowLines).
  const now = useMinuteClock();
  const settings = useApi<PaperSettingsResponse>(korea && confirmingFor !== null && confirmingFor === code
    ? endpoints.paper.settings : null);
  // 화면 안 확인 상자(Claude 계좌) — 머리 동작이 aria-controls로 가리키는 id. 열면 '취소'로(공용 확인 창 규칙 — 실수로 Enter를 눌러도 쓰기가 나가지 않게,
  // 확인 글은 그 단추의 설명으로 읽힘 — QA-767), 닫으면 머리 동작으로 포커스.
  const confirmId = `${useId()}-decision-confirm`;
  const confirmTextId = `${confirmId}-text`;
  const confirmCancelRef = useRef<HTMLButtonElement>(null);
  const focusAfter = useRef<"confirm" | "action" | null>(null);
  useEffect(() => {
    const target = focusAfter.current;
    if (target === "confirm") {
      if (!confirmCancelRef.current) return;
      focusAfter.current = null;
      confirmCancelRef.current.focus();
      return;
    }
    if (target !== "action") return;
    const action = document.querySelector<HTMLButtonElement>(`button[data-action="${RUN_ACTION}"]`);
    if (!action || action.disabled) return;
    focusAfter.current = null;
    // 확인 상자가 사라져 포커스를 잃었을 때만 옮깁니다 — 결정을 기다리는 동안 다른 곳으로 간 포커스는 그대로 둡니다.
    const active = document.activeElement;
    if (active === null || active === document.body || !active.isConnected) action.focus();
  });

  // 한국 '출발·게이트 기록' 패널은 결정 기록이 처음 한 번 온 뒤(값·오류)부터 그립니다(QA-955) — 목록 건수를 응답 전에 알 수 없어, 목록 위에 그려 두면
  // 목록이 짧을 때(출발 직후 등) 화면 높이 자리가 줄며 이 패널이 위로 올라왔습니다. 작업 기록은 지금처럼 이 섹션이 바로 읽습니다(요청 시각 그대로).
  const [listSettled, setListSettled] = useState(false);
  // 보기를 바꿀 때 지킬 보기 영역 높이(QA-957 — changeView)와 그 영역.
  const [viewKeep, setViewKeep] = useState<number | null>(null);
  const viewAreaRef = useRef<HTMLDivElement>(null);
  const listDone = list.data !== null || list.error !== null;
  useEffect(() => {
    if (listDone) setListSettled(true);
  }, [listDone]);
  // 결정 기록이 상한(lib/info FIRST_ANSWER_CAP_MS — 정보 수집 화면 QA-897·929와 같은 2초) 안에 답하지 않으면 목록 없이도 그 패널을 그립니다(QA-972) — 화면의
  // 읽기(useApi)에는 시간 한도가 없어, 답하지 않고 연결도 끊기지 않으면 이미 받은 작업 기록과 그 오류·다시 시도 칸이 끝내 그려지지 않았습니다. 목록 자리
  // (화면 높이 — QA-955)는 그대로라 패널은 그 아래이고, 상한을 넘겨 목록이 오면 그때 짧은 목록이면 패널이 올라올 수 있습니다.
  const [recordsCapOver, setRecordsCapOver] = useState(false);
  useEffect(() => {
    if (!korea || listSettled || recordsCapOver) return;
    const timer = window.setTimeout(() => setRecordsCapOver(true), FIRST_ANSWER_CAP_MS);
    return () => window.clearTimeout(timer);
  }, [korea, listSettled, recordsCapOver]);

  if (!code) {
    return (
      <Callout tone="neutral">
        {korea
          ? "결정을 내는 한국 계좌가 아직 없습니다 — 출발일이 정해지면 개요 탭의 '한국 초기화'로 규칙·Claude 계좌가 생깁니다(쉬는 사유는 위 경고)."
          : "결정을 내는 계좌가 아직 없습니다 — 개요 탭에서 초기화하면 규칙 계좌·Claude 계좌가 생깁니다."}
      </Callout>
    );
  }

  const book = books.find((entry) => entry.code === code) ?? null;
  const blocked = korea ? krDecisionRunBlocked(book) : decisionRunBlocked(book);
  const runView = ran !== null && ran.book === code ? runDecisionResultView(ran.result) : null;
  const runError = run.error && ranFor === code ? run.error : null;
  const claude = book?.kind === "CLAUDE";
  const confirming = claude && confirmingFor === code;
  // 한국 규칙 계좌는 수동 결정이 없어 단추를 그리지 않습니다(막힌 까닭은 아래 안내).
  const showRun = !korea || claude;
  const statusJobs = status.data?.available ? (status.data.jobs ?? []) : null;
  const manualLimit = status.data?.available ? (status.data.apiUsage?.today?.manualLimit ?? null) : null;
  const windowLines = timed && status.data?.available && status.data.claude2 ? claude2WindowLines(status.data.claude2, now) : null;

  const runNow = async () => {
    setRanFor(code);
    setRan(null);
    // 끝나면 머리 동작으로 포커스를 되돌립니다 — 확인 상자(Claude 계좌)가 사라지거나, 실행 중 단추가 막혀(규칙 계좌 — 크롬은 막힌 단추의 포커스를 문서로
    // 놓음) 포커스를 잃었을 때만(QA-771).
    focusAfter.current = "action";
    const ok = await run.run(code);
    setConfirmingFor(null);
    if (ok) {
      void list.reload();
      onChanged();
    }
  };
  const pickBook = (value: string) => {
    setPicked(value);
    setOpenKey(null);
  };
  const openConfirm = () => {
    focusAfter.current = "confirm";
    setConfirmingFor(code);
  };
  const cancelConfirm = () => {
    focusAfter.current = "action";
    setConfirmingFor(null);
  };

  // 머리 칸(작업대 P6 — PaperTabHeader)의 계좌 고르기 선택지와 '지금 결정 실행'. 복기 보기도 같은 꼴의 보이지 않는 자리로 그립니다(QA-957 — 아래).
  const accountOptions = bookOptions(decisionBooks(books));
  const headerActions: ActionBarItem[] = showRun ? [{
    id: RUN_ACTION,
    label: run.busy ? `결정 중… ${elapsed}초` : "지금 결정 실행",
    // Claude 계좌는 화면 안 확인 상자를 엽니다(비용·하루 상한) — 규칙 계좌는 지금처럼 바로 실행.
    onSelect: () => (claude ? openConfirm() : void runNow()),
    disabled: run.busy || blocked !== null || confirming,
    expanded: claude ? confirming : undefined,
    controls: claude ? confirmId : undefined,
  }] : [];
  // 보기를 바꾸면 보기 영역(세그먼트 + 그 보기)이 누른 때의 화면 아래 끝까지는 남게 합니다(QA-957) — 복기 보기(읽는 중 한 줄 등)가 짧으면 문서가 줄며
  // 스크롤이 위로 당겨져 누른 단추가 아래로 움직였습니다. 머리 칸은 두 보기가 같은 꼴이라(복기는 보이지 않는 자리) 단추 위쪽 높이도 그대로입니다.
  const changeView = (key: DecisionViewKey) => {
    const area = viewAreaRef.current;
    if (area) setViewKeep(Math.max(0, Math.ceil(window.scrollY + window.innerHeight - (area.getBoundingClientRect().top + window.scrollY))));
    setView(key);
  };
  const viewAreaStyle = viewKeep === null ? undefined : { minHeight: `${viewKeep}px` };
  const views = (
    <div role="group" aria-label="결정 로그 보기" className={`inline-flex w-fit ${SEGMENT_TRACK}`}>
      {DECISION_VIEWS.map((entry) => {
        const active = entry.key === view;
        return (
          <button
            key={entry.key}
            type="button"
            aria-pressed={active}
            onClick={() => changeView(entry.key)}
            // 공용 세그먼트 — 고른 것은 트랙 위 표면 칩 + 굵게(색만으로 고름을 전하지 않음, aria-pressed가 읽어 줌). 높이(좁은 화면 44px)는
            // segmentClasses가 정하고 여기서는 여백·글자 크기만 붙입니다.
            className={`px-3 text-[13px] lg:px-2.5 ${segmentClasses(active)} ${FOCUS_RING}`}
          >
            {entry.label}
          </button>
        );
      })}
    </div>
  );
  if (view === "reviews") {
    return (
      <>
        {/* 복기는 계좌를 고르지 않습니다 — 머리 칸에는 결정 기록 보기와 같은 꼴의 보이지 않는 자리(낭독·포커스 없음)만 둬, 보기를 바꿔도 머리 높이가
            그대로입니다(QA-957 — 예전에는 칸이 비며 세그먼트가 390 −52px·1024 −38px 올라감). */}
        <PaperTabAccount reserve value={code} options={accountOptions} onChange={pickBook} />
        <PaperTabActions reserve label="결정 동작" actions={headerActions} />
        <div ref={viewAreaRef} data-decision-view="reviews" className="flex flex-col gap-6" style={viewAreaStyle}>
          {views}
          <ReviewsSection onOpenProposal={onOpenProposal} market={market} books={books} />
        </div>
      </>
    );
  }

  return (
    <>
      {/* 머리 칸(작업대 P6 — PaperTabHeader): 계좌 고르기와 '지금 결정 실행'. 고르기·실행 상태와 확인 상자·결과 알림은 아래 '결정' 칸에 그대로 둡니다.
          한국 규칙 계좌는 수동 결정이 없어 동작이 없습니다(빈 목록 — 머리에 그리지 않음). */}
      <PaperTabAccount value={code} options={accountOptions} onChange={pickBook} />
      <PaperTabActions label="결정 동작" actions={headerActions} />
      <div ref={viewAreaRef} data-decision-view="decisions" className="flex flex-col gap-6" style={viewAreaStyle}>
        {views}
        <Panel
          title="결정"
          source={korea ? PAPER_SOURCES.krDecisions : PAPER_SOURCES.decisions}
          actions={<Freshness refreshError={list.refreshError} />}
        >
          {/* 머리 '지금 결정 실행'의 결과·오류는 늘 그려 둔 알림 영역(role=status) 안 — 단추가 머리로 옮겨 결과 글과 떨어졌고 끝나면 포커스가 머리로 돌아가므로,
              이 영역이 없으면 낭독기 사용자는 비용이 드는 쓰기의 성공·실패를 듣지 못합니다(보유·체결 탭과 같음 — QA-771). 패널 본문 맨 앞 — 긴 계좌 설명·결정 창
              아래에 두면 좁은 화면에서 머리 단추를 누른 첫 화면 밖에 떴습니다(QA-813). 비어 있으면 높이·간격이 없습니다. */}
          <div role="status" className="mb-3 flex flex-col gap-2 empty:mb-0">
            {runError && <Callout tone="warn">{runError}</Callout>}
            {runView && <Callout tone={runView.tone}>{runView.text}</Callout>}
          </div>
          <p className="text-xs leading-relaxed text-text-3">{korea ? krDecisionBookNote(book?.kind, book?.code) : decisionBookNote(book?.kind, book?.code)}</p>
          {windowLines && <Claude2WindowList lines={windowLines} className="mt-3" />}
          {windowLines && <Claude2CheckpointLine line={claude2CheckpointLine(status.data?.available ? status.data.claude2 : null)} />}
          {/* 한국 계좌2(단계 2b) — 그 계좌를 골랐을 때 '오늘 장중 확인' 한 줄(상태 응답 kr_claude2, 칸이 없는 백엔드면 줄 없음). */}
          {korea && code === "kr_claude2" && (
            <Claude2CheckpointLine line={krClaude2CheckpointLine(status.data?.available ? status.data.kr_claude2 : null)} />
          )}
          {/* 자유 시점 판의 장중 판단(ADR 0027) — 그 계좌의 스위치가 켜져 있거나 계획 행이 있을 때만(상태 응답 intraday). */}
          {claude && status.data?.available && (
            <IntradayPlansPanel
              intraday={status.data.intraday}
              book={code}
              bookLabel={book?.label}
              market={market}
              onChanged={() => {
                void status.reload();
                onChanged();
              }}
            />
          )}
          {timed && status.error && <p className="mt-2 text-xs text-warn">계좌2 결정 창을 읽지 못했습니다 — {status.error}</p>}
          {blocked && showRun && <p className="mt-2 text-xs text-warn">{blocked}</p>}
          {confirming && (
            <div id={confirmId} className="mt-3 flex flex-col gap-3 rounded-control border border-warn/30 bg-warn-tint px-4 py-3">
              <p id={confirmTextId} className="text-sm leading-relaxed text-warn">Claude를 지금 부를까요? {CLAUDE_COST_NOTE}</p>
              {korea && (
                <p id={`${confirmTextId}-kr`} className="text-xs leading-relaxed text-warn">
                  {krManualDecisionNote(manualLimit, krDecisionWindowText(settings.data?.available ? settings.data.body : null))}
                </p>
              )}
              <div className="flex flex-wrap items-center gap-2">
                <Button variant="primary" onClick={() => void runNow()} disabled={run.busy}>
                  {run.busy ? `결정 중… ${elapsed}초` : "결정 실행 확인"}
                </Button>
                <button
                  ref={confirmCancelRef}
                  type="button"
                  onClick={cancelConfirm}
                  disabled={run.busy}
                  aria-describedby={korea ? `${confirmTextId} ${confirmTextId}-kr` : confirmTextId}
                  className={buttonClasses()}
                >
                  취소
                </button>
              </div>
            </div>
          )}
        </Panel>

        <Panel
          title={`결정 기록 (최근 ${RECENT_LIMIT}건)`}
          subtitle={korea
            ? "KR 거래일마다 종류별로 한 건(같은 세션 다시 돌아도 새로 만들지 않음). 다섯 건씩 나눠 보이고, 결정을 고르면 그 결정의 자료 게이트·기한 지남·선정·주문을 봅니다."
            : "거래일마다 종류별로 한 건(같은 날 다시 돌아도 새로 만들지 않음). 다섯 건씩 나눠 보이고, 결정을 고르면 그 결정의 선정·신호·주문·게이트(참고)를 봅니다."}
          source={korea ? PAPER_SOURCES.krDecisions : PAPER_SOURCES.decisions}
        >
          {list.loading && !list.data && (
            // 처음 읽는 동안은 화면 높이 이상의 자리(QA-955 — QA-892 순위와 같음): 한 줄이던 때는 목록이 오며 첫 화면 안에 들어온
            // 아래 패널(한국 '출발·게이트 기록')을 밀었습니다. 2026-12-15부터 목록은 다섯 줄씩이지만 줄 높이를 응답 전에 알 수 없어(요약 길이에 따라
            // 다섯 줄이 약 520~1,900px) 자리는 그대로 화면 높이입니다 — 아래 패널은 목록이 온 뒤에 그리므로(listSettled) 짧은 목록이 와도 밀리는 것이 없습니다
            // (상한을 넘겨 목록이 오는 QA-972의 경우만 패널이 올라옴). 실패 뒤 다시 읽는 동안은 한 줄(QA-655). 이 화면에서 목록을 한 번이라도 받았으면(listSettled)
            // 계좌를 바꿔 다시 읽는 동안도 한 줄 — 바꿀 때마다 화면 높이 자리가 생겼다 짧은 목록에 다시 줄며 아래 패널이 오르내렸습니다(QA-971).
            firstLoadPending(list) && !listSettled ? (
              <div className="min-h-dvh">
                <Loading label="결정 기록을 읽는 중…" />
              </div>
            ) : (
              <Loading label="결정 기록을 읽는 중…" />
            )
          )}
          {list.error && <ErrorState message={list.error} onRetry={list.reload} />}
          {list.data && !list.data.available && <Callout tone="warn">{list.data.message ?? "결정 기록을 읽을 수 없습니다."}</Callout>}
          {list.data?.available && (
            <DecisionTimeline
              // 계좌마다 따로 그립니다(key) — 다른 계좌의 목록이 앞 계좌에서 보던 쪽에서 시작하지 않게(쪽은 목록-검사가 쥠).
              key={code}
              rows={list.data.decisions ?? []}
              showExposure={claude}
              market={market}
              selectedKey={openKey}
              onSelectedKeyChange={setOpenKey}
            />
          )}
        </Panel>

        {korea && (listSettled || listDone || recordsCapOver) && (
          <KrStartRecordsCard
            jobs={statusJobs}
            loading={status.loading && !status.data}
            error={status.error}
            onRetry={status.reload}
          />
        )}
      </div>
    </>
  );
}

/**
 * 한국 출발·게이트 기록(작업 기록 — 상태 응답 최근 30건): 출발 기록(`kr.decision` 상세 `start:true` — 기다림·미룸·오류·출발)의 미룬 날·사유·과금
 * 호출(결정 행 없이 과금된 Claude 호출)·시도 번호와, 그 세션 마지막 게이트 판정(규칙 계좌 몫 rulesGates·Claude 계좌 몫 claudeGates — 기한 지남 행이
 * 다시 읽는 칸). 값은 기록 그대로입니다.
 */
function KrStartRecordsCard({
  jobs,
  loading,
  error,
  onRetry,
}: {
  jobs: readonly PaperJobRun[] | null;
  loading: boolean;
  error: string | null;
  onRetry: () => void;
}) {
  const records = krStartRecords(jobs);
  const judged = krLatestJudgedGates(jobs);
  return (
    <Panel
      title="출발·게이트 기록"
      subtitle="작업 기록(최근 30건)의 출발 기록 — 출발이 자료를 기다리거나 미뤄진 세션·사유·과금 호출(결정 행 없이 과금된 호출 — 사용량에 셈)과, 그 세션 마지막 자료 게이트 판정입니다."
      source={`${PAPER_SOURCES.krDecisions} · ${PAPER_SOURCES.jobs}`}
    >
      {loading && <Loading label="작업 기록을 읽는 중…" />}
      {error && <ErrorState message={error} onRetry={onRetry} />}
      {jobs && (
        <div className="flex flex-col gap-4">
          {records.length === 0 ? (
            <p className="text-sm text-text-3">출발 기록이 없습니다 — 출발일 밤 결정 창에서 출발이 자료를 기다리거나 미뤄지면 여기에 남습니다.</p>
          ) : (
            <ul aria-label="출발 기록" className="flex flex-col gap-1.5 text-xs">
              {records.map((record) => (
                // 시각은 자릿수를 맞추고, 결과 코드(START_POSTPONED 등 서버 식별자)는 시스템 고정폭(명세 §3-6). 글은 그대로입니다.
                <li key={record.key} className="break-keep leading-relaxed text-text-2">
                  <span className="whitespace-nowrap font-semibold text-text">
                    <span className="tabular-nums">{record.at}</span> <span className="font-mono">{record.outcome}</span>
                  </span>
                  {record.parts.length > 0 && <span> · {record.parts.join(" · ")}</span>}
                </li>
              ))}
            </ul>
          )}
          {judged.map((entry) => (
            <section key={entry.label} aria-label={`${entry.label} 마지막 게이트 판정`} className="flex flex-col gap-1">
              <h3 className="text-sm font-semibold text-text">
                {entry.label} 마지막 게이트 판정 — 세션 {entry.session} · {entry.judgedAt}
              </h3>
              <KrGateTable rows={entry.rows} label={`${entry.label} 게이트`} />
            </section>
          ))}
        </div>
      )}
    </Panel>
  );
}

/**
 * 결정 기록 — 공용 시각순 목록(Timeline, 작업대 P6 — 명세 §7-1·W13). 거래일 묶음 머리 아래 결정마다 한 줄(시각 열 = 결정 시각, 종류 태그 — 장중 확인·장중 판단은
 * 시계 아이콘, 요약 = 상태 배지·주문 수·목표 노출(Claude 계좌)·가격·서버 요약·오류 — 값은 lib/paperTimeline). 줄을 고르면 그 결정의 상세를 표 밖의 검사 칸에
 * 그립니다 — 틀이 48rem 이상인 넓은 화면은 목록 오른쪽 넓은 칸, 그 밖(좁은 화면·좁은 틀)은 위쪽 대화상자(첫 포커스 제목). 예전에는 820px 표의 colSpan 칸
 * 안에 그려 좁은 화면에서 상세가 화면 밖으로 넓어졌습니다(QA-747). 상세는 고를 때(대화상자는 열 때) 그 결정 한 건만 한 번 읽습니다 — 화면을 열 때 저절로
 * 고르지 않습니다(autoSelectFirst 끔).
 *
 * 2026-12-15(사용자 요청 — 복기 기록과 같은 방식): 다섯 건씩 쪽으로 나누고(목록-검사 `pageSize` — 쪽 단추는 목록 아래 같은 왼쪽 칸, 쪽은 고른 결정·열린 대화상자의
 * 결정을 따라가고 쪽을 넘기면 고름을 풂 — 상세를 저절로 읽지 않음), 넓은 배치에서 그 왼쪽 묶음을 위쪽에 붙입니다(`stickyList` — 화면 높이 한도 안에서 목록만 스크롤).
 * 예전에는 최근 50건이 한 목록(Claude 계좌는 줄 하나 198~438px — 약 17,000px)이라, 붙어 있는 상세 칸(1,600~3,100px)의 화면 아래 부분은 목록 끝까지 내려야
 * 보였습니다(잰 값은 작업대 진행 기록). 거래일 묶음 머리는 쪽마다 그 쪽의 줄로 다시 묶습니다(한 거래일이 두 쪽에 걸리면 머리가 두 쪽에 모두 있음).
 */
function DecisionTimeline({
  rows,
  showExposure,
  market,
  selectedKey,
  onSelectedKeyChange,
}: {
  rows: PaperDecisionSummary[];
  /** Claude 책이면 요약에 목표 노출을 더합니다(규칙 책은 늘 비는 값이라 두지 않음). */
  showExposure: boolean;
  market: PaperMarketCode;
  selectedKey: string | null;
  onSelectedKeyChange: (key: string | null) => void;
}) {
  const korea = market === "KR";
  const lines = decisionTimelineEntries(rows, { market, showExposure });
  const byKey = new Map(lines.map((line) => [line.key, line]));
  const entries: TimelineEntry[] = lines.map((line) => ({
    key: line.key,
    at: line.at,
    dateTime: line.dateTime,
    kind: { label: line.kind, icon: line.intraday ? <ClockIcon size={12} /> : undefined },
    summary: <DecisionLineSummary line={line} />,
    title: line.title,
  }));
  return (
    <Timeline
      label="결정 기록"
      entries={entries}
      renderDetail={(entry) => {
        const line = byKey.get(entry.key);
        // 결정마다 따로 그립니다(key) — 같은 자리에서 다른 결정을 그릴 때 앞 결정의 접기 열림 상태가 넘어가지 않게(QA-765와 같은 까닭).
        return line ? <DecisionDetail key={line.id} id={line.id} market={market} /> : null;
      }}
      groupBy={(entry) => byKey.get(entry.key)?.group ?? null}
      groupHeadingLevel={3}
      inspectorWidth="wide"
      dialogFocus="title"
      selectedKey={selectedKey}
      onSelectedKeyChange={onSelectedKeyChange}
      pageSize={PAPER_LIST_PAGE_SIZE}
      stickyList
      inspectorHint="결정을 고르면 이 칸에 그 결정의 상세를 읽어 보입니다(j/k·↑↓로 옮김)."
      emptyText={korea
        ? "아직 결정 기록이 없습니다 — 한국 네 계좌가 출발하면(개요의 '출발 지금 실행' 또는 출발일 밤 정기 출발) 출발 결정부터 KR 거래일마다 결정 창에서 남깁니다."
        : "아직 결정 기록이 없습니다 — 계좌를 시작한 뒤 거래일마다(KST 07:30 이후) 결정 작업이 남깁니다."}
    />
  );
}

/** 결정 줄의 요약 — 1행 상태 배지·주문 수·목표 노출·가격(13px 보조 글), 2행 서버 요약(없으면 '—'), 저장된 오류는 주의색 한 줄. 줄 단추 안이라 링크·단추가 없습니다. */
function DecisionLineSummary({ line }: { line: DecisionTimelineRow }) {
  return (
    <span className="flex min-w-0 flex-col gap-0.5">
      <span className="flex flex-wrap items-center gap-x-2 gap-y-1 text-[13px] tabular-nums text-text-2">
        <PaperBadge badge={line.status} />
        <span className="whitespace-nowrap">주문 {line.orders}</span>
        {line.exposure !== null && <span className="whitespace-nowrap">목표 노출 {line.exposure}</span>}
        <span className="whitespace-nowrap">
          가격 <span className={line.price.className} title={line.price.title}>{line.price.label}</span>
        </span>
      </span>
      {line.error && <span className="text-xs leading-snug text-warn">{line.error}</span>}
      <span className={line.summary ? "text-text" : "text-text-3"}>{line.summary ?? EMPTY}</span>
    </span>
  );
}

/**
 * 결정 한 건의 상세 — 검사 칸(넓은 틀)이나 대화상자(좁은 화면·좁은 틀)에 그려질 때 GET /api/paper/decisions/{id}를 한 번 읽습니다(결정 기록은 바뀌지 않아
 * 자동 갱신하지 않음). 맨 위는 속성 목록(상태·주문과 결정 시각·선정 기준일·설정 버전·가격·있을 때만 붙는 모델·프레임·목표 노출·소요·재시도·패킷 해시·
 * 참조 메모·계좌2 입력 동결 — lib/paper decisionMeta; 거래일·종류는 검사 칸 제목), 저장된 오류는 주의 상자입니다.
 * Claude 책 기록이면 판단·제안 주문·검증·사용량을, 규칙 책 기록이면 선정·신호 표를 그립니다. 둘 다 아닌 모양이면 표 대신 원본 JSON만
 * 보입니다 — 모르는 모양을 빈 표로 그리면 "신호 없음"으로 읽힙니다.
 */
function DecisionDetail({ id, market }: { id: number; market: PaperMarketCode }) {
  const korea = market === "KR";
  const { data, loading, error, reload } = useApi<PaperDecisionDetailResponse>(endpoints.paper.decision(id));

  // 읽는 동안의 자리는 옆 검사 칸(목록-검사의 data-side-inspector 안)에서만 화면 높이 이상입니다(QA-1050 — 복기 기록의 QA-1049와 같은 까닭). 내려 읽다가
  // 다른 결정을 고르면 격자를 머리로 올리는데, 그 직후 검사 칸이 한 줄(126px)로 줄면 격자가 목록 높이까지 줄어 큰 창·줄이 적은 쪽에서 스크롤 범위가
  // 올린 자리보다 짧아졌습니다(1920×1000에서 500 → 321px로 튀었다 돌아옴). 대화상자 배치는 그 표시 밖이라 한 줄 그대로입니다.
  if (loading && !data) {
    return (
      <div className="in-data-side-inspector:min-h-dvh">
        <Loading label="결정 상세를 읽는 중…" />
      </div>
    );
  }
  if (error) return <ErrorState message={error} onRetry={reload} />;
  if (!data) return null;
  if (!data.available) return <Callout tone="warn">{data.message ?? "결정 기록을 읽을 수 없습니다."}</Callout>;
  const decision = data.decision ?? null;
  if (!decision) return <Callout tone="warn">결정 기록을 찾지 못했습니다.</Callout>;

  const claude = claudeDecisionView({
    book: decision.book,
    status: decision.status,
    kind: decision.kind,
    response: decision.response,
    usage: decision.usage,
    targetExposurePct: decision.targetExposurePct,
    exposureMismatch: decision.exposureMismatch,
    figureCheck: data.figureCheck,
  });
  const view = ruleDecisionView(decision.response);
  // 한국 규칙 계좌 기록은 한국 본문(KrRuleDecisionBody — 메모 포함)으로 그립니다. 미국 신호 표(13F)는 한국 기록에 그리지 않습니다.
  const krRules = korea ? krRuleDecisionView(decision.book, decision.response) : null;
  // 규칙 책 표(선정·신호·게이트)는 규칙 책 기록에만 — Claude 기록에 참고용 gate 같은 키가 있어도 빈 신호 표를 그리지 않습니다.
  // 처리 메모(notes)는 두 책 모두 그대로 보입니다.
  const rules = !korea && view.recognized && !claude.recognized;
  const selection = claude.recognized || korea ? null : view.selection;
  const kindLabel = korea ? krDecisionKindLabel : decisionKindLabel;
  const meta = decisionMeta(decision).map((cell) => (korea && cell.key === "pricesFinal"
    ? { ...cell, value: krPricesFinalText(decision.pricesFinal).label, title: krPricesFinalText(decision.pricesFinal).title }
    : cell));
  // 마우스 설명(title — 프레임 판 제목·입력 동결 설명)이 있는 칸은 값 글을 그 설명을 단 span으로 둡니다.
  const properties: PropertyItem[] = [
    { key: "status", label: "상태", value: <PaperBadge badge={decisionStatusBadge(decision.status, decision.kind)} /> },
    { key: "orders", label: "주문", value: decisionOrdersText(decision) },
    ...meta.map((cell): PropertyItem => ({
      key: cell.key,
      label: cell.label,
      value: cell.title && cell.value !== EMPTY ? <span title={cell.title}>{cell.value}</span> : cell.value,
    })),
  ];
  const orders = data.orders ?? [];
  const response = prettyJson(decision.response);
  const packet = prettyJson(decision.packet);
  const raw = typeof decision.responseRaw === "string" && decision.responseRaw ? decision.responseRaw : null;

  return (
    <section aria-label={`${decision.asOfTradingDate} ${kindLabel(decision.kind)} 상세`} className="flex flex-col gap-4">
      <PropertyList items={properties} dense />
      {decision.error && <Callout tone="warn">오류 — {storedText(decision.error)}</Callout>}

      {claude.recognized && (
        <ClaudeDecisionBody
          view={claude}
          kr={korea ? { extras: krDecisionExtras(decision.response), packet: decision.packet } : undefined}
        />
      )}

      {krRules?.recognized && <KrRuleDecisionBody view={krRules} />}

      {view.notes.length > 0 && !krRules?.recognized && (
        <Part title="처리 메모">
          <ul aria-label="결정 메모" className="list-disc space-y-0.5 pl-5 text-xs text-text-2">
            {view.notes.map((note, index) => <li key={`${index}-${note}`}>{note}</li>)}
          </ul>
        </Part>
      )}

      {selection && (
        <Part
          title={`선정 — ${selection.asOf} 기준`}
          note={selection.groupANames !== null || selection.pool.length > 0
            ? [
              selection.groupANames !== null ? `그룹 A: ${selection.groupANames}.` : null,
              selection.groupBNames !== null ? `그룹 B: ${selection.groupBNames}.` : null,
              `신호 풀(A ∪ B)과 기관 가중은 선정 때 값입니다${
                selection.groupWeightA !== null ? `(그룹 A 몫 ${formatRatioPercent(selection.groupWeightA)})` : ""
              }. 순위표는 그룹마다 선정 때의 상위 10입니다(공시일 기준 복제 수익률).`,
            ].filter(Boolean).join(" ")
            : `신호 기관: ${selection.selectedNames}. 순위표는 선정 때의 상위 10입니다(공시일 기준 복제 수익률).`}
        >
          {/* 그룹 섞기(D27) 뒤 기록은 신호 풀 표와 그룹별 순위표, 그 전 기록은 순위표 하나 — 결정 기록은 바뀌지 않는 이력이라 둘 다 그립니다. */}
          {selection.pool.length > 0 && (
            <DataTable<PoolRow>
              caption="신호 풀"
              dense
              scrollHint
              rows={selection.pool}
              rowKey={(row) => row.key}
              columns={[
                { key: "name", header: "기관", className: "break-keep", cell: (row) => row.name },
                {
                  key: "group",
                  header: "그룹",
                  className: "break-keep",
                  cell: (row) => (row.group ? <PaperBadges badges={[row.group]} /> : <span className="text-text-3">{EMPTY}</span>),
                },
                { key: "rankA", header: "그룹 A 순위", align: "right", cell: (row) => row.rankA },
                { key: "rankB", header: "그룹 B 순위", align: "right", cell: (row) => row.rankB },
                { key: "weight", header: "기관 가중", align: "right", cell: (row) => row.weight },
              ]}
            />
          )}
          {selection.rankingA.length > 0 && (
            <Part title="그룹 A 순위표">
              <RankingTable rows={selection.rankingA} label="그룹 A 순위표" />
            </Part>
          )}
          {selection.rankingB.length > 0 && (
            <Part title="그룹 B 순위표">
              <RankingTable rows={selection.rankingB} label="그룹 B 순위표" />
            </Part>
          )}
          {(selection.ranking.length > 0
            || (selection.pool.length === 0 && selection.rankingA.length === 0)) && (
            <RankingTable rows={selection.ranking} label="순위표" />
          )}
        </Part>
      )}

      {rules && (
        <>
          <Part
            title="13F 신호 이벤트"
            note="신호 기관마다 선정 기준일까지 공시된 최신 분기와 바로 앞 분기를 비교한 결과입니다. 비중은 그 기관 13F 총액 대비."
          >
            <DataTable<SignalEventRow>
              caption="13F 신호 이벤트"
              dense
              scrollHint
              rows={view.events}
              rowKey={(row) => row.key}
              emptyText="신호 이벤트가 없습니다 — 신호 기관의 최신 분기에 신규 편입·확대·전량 매도가 없었습니다."
              columns={[
                { key: "filer", header: "기관(순위)", className: "break-keep", cell: (row) => <span className="text-xs">{row.filer}</span> },
                { key: "ticker", header: "종목", className: "break-keep", cell: (row) => <span className="font-semibold text-text">{row.ticker}</span> },
                {
                  key: "action",
                  header: "행동",
                  className: "whitespace-nowrap",
                  cell: (row) => <span className={row.actionKey === "CLOSED" ? "text-down" : "text-up"}>{row.action}</span>,
                },
                { key: "sharesChange", header: "주식 수 변화", align: "right", cell: (row) => row.sharesChange },
                { key: "weight", header: "비중", align: "right", cell: (row) => row.weight },
                { key: "previousWeight", header: "직전 비중", align: "right", cell: (row) => row.previousWeight },
              ]}
            />
          </Part>

          <Part title="매수 후보" note={candidatesNote(decision.kind)}>
            {view.allocation && <p className="text-xs leading-relaxed text-text-2">{view.allocation}</p>}
            <DataTable<SignalCandidateRow>
              caption="매수 후보"
              dense
              scrollHint
              rows={view.candidates}
              rowKey={(row) => row.ticker}
              emptyText="매수 후보가 없습니다 — 여러 기관이 함께 신규 편입·확대한 종목이 없었습니다."
              columns={[
                { key: "ticker", header: "종목", className: "break-keep", cell: (row) => <span className="font-semibold text-text">{row.ticker}</span> },
                { key: "buyers", header: "매수 기관(순위)", className: "break-keep", cell: (row) => <span className="text-xs">{row.buyers}</span> },
                { key: "buyerCount", header: "기관 수", align: "right", cell: (row) => row.buyerCount },
                // 섞은 뒤 기록은 점수 순, 섞기 전 기록은 순위 합 순이라 정렬 기준 칸을 기록 모양에 맞춥니다.
                view.scored
                  ? { key: "score", header: "점수", align: "right", cell: (row) => row.score }
                  : { key: "rankSum", header: "순위 합", align: "right", cell: (row) => row.rankSum },
                { key: "combinedWeight", header: "합산 비중", align: "right", cell: (row) => row.combinedWeight },
              ]}
            />
          </Part>

          {view.scored && (
            <Part title="점수 기여" note={view.convictionNote ?? undefined}>
              <DataTable<ContributionRow>
                caption="점수 기여"
                dense
                scrollHint
                rows={view.contributions}
                rowKey={(row) => row.key}
                emptyText="점수 기여 기록이 없습니다."
                columns={[
                  { key: "ticker", header: "종목", className: "break-keep", cell: (row) => <span className="font-semibold text-text">{row.ticker}</span> },
                  { key: "filer", header: "기관(순위)", className: "break-keep", cell: (row) => <span className="text-xs">{row.filer}</span> },
                  {
                    key: "group",
                    header: "그룹",
                    className: "break-keep",
                    cell: (row) => (row.group ? <PaperBadges badges={[row.group]} /> : <span className="text-text-3">{EMPTY}</span>),
                  },
                  { key: "filerWeight", header: "기관 가중", align: "right", cell: (row) => row.filerWeight },
                  { key: "conviction", header: "확신도", align: "right", cell: (row) => row.conviction },
                  { key: "points", header: "점수 기여", align: "right", cell: (row) => row.points },
                ]}
              />
            </Part>
          )}

          <Part title="전량 매도한 기관" note="보유 종목을 신호 기관 여러 곳이 전량 매도하면 매도 신호입니다.">
            <DataTable<ClosedSignalRow>
              caption="전량 매도한 기관"
              dense
              rows={view.closed}
              rowKey={(row) => row.ticker}
              emptyText="전량 매도가 없습니다."
              columns={[
                { key: "ticker", header: "종목", className: "break-keep", cell: (row) => <span className="font-semibold text-text">{row.ticker}</span> },
                { key: "filers", header: "기관(순위)", className: "break-keep", cell: (row) => <span className="text-xs">{row.filers}</span> },
                { key: "count", header: "기관 수", align: "right", cell: (row) => row.count },
              ]}
            />
          </Part>
        </>
      )}

      <Part
        title="주문"
        note={claude.recognized
          ? "이 결정이 장부에 남긴 주문입니다 — 검증을 통과한 주문은 대기(체결 전), 거절된 주문은 거절과 사유로 남습니다. 대기 주문이 "
            + "집행 전에 취소되면(다음 결정이 대신함·일시정지) 취소와 사유가 보입니다. 근거는 모델이 쓴 문장입니다."
          : korea
            // 출발 결정의 주문은 설정과 상관없이 시가(백엔드 KrRuleBookService 출발 경로 — NEXT_OPEN 고정, QA-313 뒤 리뷰).
            ? decision.kind === "INITIAL"
              ? "이 결정이 낸 주문입니다 — 출발 결정의 주문은 설정 kr.rules.timing과 상관없이 다음 KR 거래일 시가(KRX 시가 단일가) 주문입니다"
                + "(각 주문의 '체결 시점' 칸). 근거에 점수(순위)·매도 사유·남는 현금이 남습니다."
              : "이 결정이 낸 주문입니다 — 체결 시점은 설정 kr.rules.timing을 따릅니다(기본 다음 KR 거래일 시가 — KRX 시가 단일가, 지정 시각·"
                + "종가면 그 결정의 주문 전부를 다음 거래일의 그 시각에 — 각 주문의 '체결 시점' 칸). 근거에 점수(순위)·매도 사유·남는 현금이 남습니다."
            : "이 결정이 낸 주문입니다. 근거에 어느 기관(그룹·순위·가중)의 어떤 행동이 이 주문을 냈는지가 남습니다."}
      >
        <DataTable<PaperOrder>
          caption="주문"
          dense
          scrollHint
          rows={orders}
          rowKey={(row) => String(row.id)}
          emptyText="이 결정은 주문을 내지 않았습니다."
          columns={[
            { key: "ticker", header: "종목", className: "break-keep", cell: (row) => <span className="font-semibold text-text"><TickerName code={row.ticker} /></span> },
            { key: "side", header: "방향", className: "whitespace-nowrap", cell: (row) => <span className={sideClass(row.side)}>{sideLabel(row.side)}</span> },
            { key: "size", header: "크기", align: "right", cell: (row) => orderSizeText(row) },
            {
              key: "status",
              header: "상태",
              className: "break-keep",
              cell: (row) => (
                <span className="flex flex-wrap items-center gap-1">
                  <PaperBadges badges={[orderStatusBadge(row.status)]} />
                  {row.rejectReason && <span className="text-xs text-warn">{row.rejectReason}</span>}
                </span>
              ),
            },
            { key: "timing", header: "체결 시점", className: "whitespace-nowrap", cell: (row) => timingLabel(row.timing, market, row.targetLocal) },
            { key: "expires", header: "만료", className: "whitespace-nowrap", cell: (row) => row.expiresOn ?? EMPTY },
            {
              key: "reason",
              header: "근거",
              className: "break-keep",
              cell: (row) => (
                <span className="text-xs text-text-3" title={jsonTitle(row.reason)}>{orderReasonText(row.reason, 120)}</span>
              ),
            },
          ]}
        />
      </Part>

      {view.skipped.length > 0 && !krRules?.recognized && (
        <Part title="고르지 못한 후보" note="매수 후보였지만 주문을 내지 않은 종목과 서버가 남긴 사유입니다.">
          <DataTable<SkippedRow>
            caption="고르지 못한 후보"
            dense
            rows={view.skipped}
            rowKey={(row) => row.key}
            columns={[
              { key: "ticker", header: "종목", className: "break-keep", cell: (row) => row.ticker },
              { key: "reason", header: "사유", className: "break-keep", cell: (row) => <span className="text-xs text-text-2">{row.reason}</span> },
            ]}
          />
        </Part>
      )}

      {rules && (
        <Part title="게이트 (참고)">
          <GateIndicatorBody gate={view.gate} compact />
        </Part>
      )}

      {response && (
        <DetailFold summary="결정 기록 원본(JSON)">
          <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs text-text-2">{response}</pre>
        </DetailFold>
      )}
      {raw && (
        <DetailFold summary="모델 응답 원문">
          <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs text-text-2">{raw}</pre>
        </DetailFold>
      )}
      {packet && (
        <DetailFold summary="입력 패킷(JSON)">
          <pre className="mt-2 max-h-96 overflow-auto whitespace-pre-wrap break-all text-xs text-text-2">{packet}</pre>
        </DetailFold>
      )}
    </section>
  );
}

/** 선정 때의 순위표(상위 10) — 순위·기관·선정·CAGR·초과·샤프. 섞기 전 순위표와 그룹별 순위표가 같은 모양입니다. */
function RankingTable({ rows, label }: { rows: RankingRow[]; label: string }) {
  return (
    <DataTable<RankingRow>
      caption={label}
      dense
      scrollHint
      rows={rows}
      rowKey={(row) => row.cik}
      emptyText="순위표가 없습니다."
      columns={[
        { key: "rank", header: "순위", align: "right", cell: (row) => row.rank },
        { key: "name", header: "기관", className: "break-keep", cell: (row) => row.name },
        {
          key: "selected",
          header: "선정",
          className: "break-keep",
          cell: (row) => {
            const badge = selectedBadge(row);
            return badge ? <PaperBadges badges={[badge]} /> : <span className="text-text-3">{EMPTY}</span>;
          },
        },
        { key: "cagr", header: "CAGR", align: "right", cell: (row) => row.cagr },
        { key: "excess", header: "초과(SPY 대비)", align: "right", cell: (row) => row.excess },
        { key: "sharpe", header: "샤프", align: "right", cell: (row) => row.sharpe },
      ]}
    />
  );
}

/** 상세 안의 한 부분 — 제목·설명·내용. 제목이 영역 이름이 되어(aria-label) 표마다 따로 찾을 수 있습니다.
 * 제목은 검사 칸 제목 바로 아래 단계(InspectorSubheading — 옆 칸 h4·대화상자 h3, 작업대 P6 검토 — 예전 h3은 옆 칸 제목 h3과 같은 단계였음). */
function Part({ title, note, children }: { title: string; note?: string; children: ReactNode }) {
  return (
    <section aria-label={title} className="flex flex-col gap-1">
      <InspectorSubheading fallback="h3" className="text-sm font-semibold text-text">{title}</InspectorSubheading>
      {note && <p className="text-xs leading-relaxed text-text-3">{note}</p>}
      {children}
    </section>
  );
}

