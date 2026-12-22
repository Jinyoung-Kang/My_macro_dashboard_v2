"use client";

import { type KeyboardEvent, useEffect, useId, useRef } from "react";
import { Button, Callout, ErrorState, FOCUS_RING, inputClasses, PageHeader, Panel, useFocusAfterWrite } from "@/components/ui";
import { SpinnerIcon } from "@/components/ui/icons";
import { useApi } from "@/hooks/useApi";
import { useAsk, useSecondsSince } from "@/hooks/useAsk";
import { ASK_EXAMPLES, ASK_QUESTION_MAX, isAskSendKey } from "@/lib/ask";
import { endpoints } from "@/lib/endpoints";
import type { AskStatus } from "@/lib/types";
import { AccountCards } from "./AccountCards";
import { AskAnswerCard } from "./AskAnswerCard";

/**
 * 문답(/ask, 운영자 전용 — ADR 0059) — 입력칸이 위, 답은 최신이 위로 쌓입니다. 질문과 답은 hooks/useAsk의 메모리에만 있어 다른 화면에 다녀와도
 * 남고, 새로고침·로그아웃·세션 끝남에서 사라집니다.
 *
 * 계좌 카드 단추(ADR 0060)는 스위치가 따로라, 문답이 꺼져 있어도 켜져 있으면 보입니다.
 */
export function AskScreen() {
  const status = useApi<AskStatus>(endpoints.ask.status);
  const { draft, pending, failure, entries, ask, setDraft, clearFailure } = useAsk();
  const seconds = useSecondsSince(pending?.startedAt ?? null);
  const guideId = useId();
  // 답을 받으면 입력칸이 비어 누른 단추가 꺼집니다 — 포커스를 새 답(못 받았으면 그 안내)으로 옮깁니다.
  const afterWrite = useFocusAfterWrite();
  const resultRef = useRef<HTMLElement | null>(null);
  const setResult = (node: HTMLElement | null) => {
    resultRef.current = node;
  };

  // 질문이 끝나면(답이든 실패든) 오늘 쓴 횟수를 서버에서 다시 읽습니다 — 실패한 질문이 세어졌는지는 서버만 압니다.
  const { reload } = status;
  const asking = pending !== null;
  const wasAsking = useRef(false);
  useEffect(() => {
    if (wasAsking.current && !asking) void reload();
    wasAsking.current = asking;
  }, [asking, reload]);

  const off = status.data?.available === false || failure?.kind === "off";
  const ready = status.data?.available === true && !off;
  const accountCards = status.data?.accountCards === true;
  const quota = status.data?.quota ?? null;

  const send = async () => {
    if (!ready || asking || draft.trim() === "") return;
    const done = afterWrite(document.activeElement, () => resultRef.current);
    await ask();
    done();
  };
  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    if (!isAskSendKey(event.nativeEvent)) return;
    event.preventDefault();
    void send();
  };

  return (
    <div className="flex min-w-0 flex-col gap-3 lg:gap-4">
      <PageHeader title="문답" description="저장된 모의 매매 기록과 시장 자료로 질문에 답하는 화면입니다. 질문과 답은 저장하지 않습니다." />

      {status.error ? <ErrorState message={status.error} onRetry={() => void reload()} /> : null}

      <Panel title="질문">
        <div className="flex min-w-0 flex-col gap-3">
          {off ? (
            <div ref={setResult} tabIndex={-1} role="status" className="outline-none">
              <Callout title="문답을 쓸 수 없습니다">
                <p>
                  {failure?.kind === "off"
                    ? failure.text
                    : "스위치(ASK_ENABLED)가 꺼져 있거나, Claude 키·허용한 모델·운영자 계정이 없습니다."}
                </p>
                <Button
                  size="sm"
                  className="mt-2"
                  onClick={() => {
                    clearFailure();
                    void reload();
                  }}
                >
                  다시 확인
                </Button>
              </Callout>
            </div>
          ) : null}
          <textarea
            aria-label="질문"
            aria-describedby={guideId}
            value={draft}
            onChange={(event) => setDraft(event.target.value)}
            onKeyDown={onKeyDown}
            rows={3}
            maxLength={ASK_QUESTION_MAX}
            disabled={off}
            readOnly={asking}
            className={`w-full max-w-[72ch] ${inputClasses()} disabled:cursor-not-allowed disabled:opacity-50`}
          />
          <ul id={guideId} className="flex max-w-[72ch] flex-col gap-0.5 break-keep wrap-break-word text-xs text-text-2">
            <li>모의 매매 기록으로 답합니다</li>
            <li>앞 답을 기억하지 않습니다 — 앞 질문의 주제와 시장만 이어받습니다</li>
            <li>질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요</li>
          </ul>
          <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
            <Button variant="primary" onClick={() => void send()} disabled={!ready || draft.trim() === ""} busy={asking}>
              묻기
            </Button>
            <span className="text-xs text-text-3 tabular-nums">
              Ctrl(⌘)+Enter · {draft.length}/{ASK_QUESTION_MAX}자 · 오늘 쓴 횟수 {quota ? `${quota.used}/${quota.limit}` : "—"}
            </span>
          </div>
          {/* 늘 있는 상태 영역 — 낭독기가 바뀐 글을 듣게. 초는 1초마다 읽히지 않게 영역 밖에 둡니다. */}
          <div className={asking ? "flex flex-wrap items-center gap-2 text-sm text-text-2" : "sr-only"}>
            {asking ? <SpinnerIcon size={14} className="shrink-0 motion-safe:animate-spin" /> : null}
            <span role="status">{asking ? "자료를 읽고 답을 쓰는 중…" : entries.length > 0 && !failure ? "답을 받았습니다" : null}</span>
            {asking ? <span className="tabular-nums">{seconds}초 지남</span> : null}
          </div>
          {failure && failure.kind !== "off" ? (
            <div ref={setResult} tabIndex={-1} role="alert" className="outline-none">
              <Callout tone={failure.kind === "error" ? "danger" : "warn"}>
                <p>{failure.text}</p>
                {failure.kind === "error" ? <p>질문은 그대로 두었습니다. 오늘 쓴 횟수에 들어갔을 수 있고, 자동으로 다시 보내지 않습니다.</p> : null}
              </Callout>
            </div>
          ) : null}
          {entries.length === 0 && !asking && !off ? (
            <div role="group" aria-label="예시 질문" className="flex flex-wrap gap-2">
              {ASK_EXAMPLES.map((example) => (
                <Button key={example} size="sm" onClick={() => setDraft(example)}>
                  {example}
                </Button>
              ))}
            </div>
          ) : null}
        </div>
      </Panel>

      {accountCards ? (
        <Panel title="계좌 카드" subtitle="코드가 마지막으로 읽은 값을 보입니다. AI로 보내지 않고, 화면을 떠나면 사라집니다.">
          <AccountCards />
        </Panel>
      ) : null}

      {entries.length > 0 ? (
        <ol aria-label="받은 답" className="flex min-w-0 flex-col gap-3 lg:gap-4">
          {entries.map((entry, at) => (
            <li key={entry.id} ref={at === 0 && !failure ? setResult : undefined} tabIndex={-1} className={`min-w-0 rounded-card ${FOCUS_RING}`}>
              <AskAnswerCard entry={entry} accountCards={accountCards} />
            </li>
          ))}
        </ol>
      ) : null}
    </div>
  );
}
