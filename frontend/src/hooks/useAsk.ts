"use client";

import { useCallback, useEffect, useState, useSyncExternalStore } from "react";
import { useRefreshSignal } from "@/hooks/useRefreshSignal";
import { apiPost, NetworkError, UnauthorizedError } from "@/lib/api";
import {
  ASK_ENTRIES_MAX,
  ASK_QUESTION_MAX,
  ASK_TIMEOUT_MS,
  askAnswerView,
  type AskFailure,
  askPrevious,
  askRequestFailure,
} from "@/lib/ask";
import { endpoints } from "@/lib/endpoints";
import type { AskAnswer, AskRequest } from "@/lib/types";

/** 받은 답 하나(답·답 없음·계좌 질문) — 꺼짐·바쁨·오류는 쌓지 않고 `failure`로 둡니다. */
export type AskEntry = { id: number; question: string; answer: AskAnswer };

/** 보낸 질문 — 지난 초는 `startedAt`으로 셉니다(다른 화면에 다녀와도 이어짐). */
export type AskPending = { question: string; startedAt: number };

type AskMemory = {
  /** 입력칸의 글 — 답을 받으면 비우고, 못 받으면(오류·429·꺼짐) 그대로 둡니다. 기다리는 동안 화면은 이 칸을 읽기 전용으로 둡니다. */
  draft: string;
  pending: AskPending | null;
  failure: AskFailure | null;
  /** 최신이 앞, 최대 20건. */
  entries: readonly AskEntry[];
};

/*
 * 질문과 답은 이 모듈의 메모리에만 있습니다(ADR 0059 — 저장하지 않음). 화면을 옮겨도 남고, 새로고침하면 사라지며, 로그아웃·세션 끝남에서
 * clearAsk가 비웁니다(hooks/useLogout, app/(dashboard)/layout — 화면 안 이동이라 스스로 사라지지 않음). 브라우저 저장소에 쓰지 않습니다.
 * 계좌 카드의 값은 여기에 넣지 않습니다(ADR 0060 — components/screens/ask/AccountCards의 상태에만).
 */
const EMPTY: AskMemory = { draft: "", pending: null, failure: null, entries: [] };

let memory: AskMemory = EMPTY;
let lastId = 0;
const listeners = new Set<() => void>();

function publish(change: Partial<AskMemory>): void {
  memory = { ...memory, ...change };
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

const read = (): AskMemory => memory;
const readNothing = (): AskMemory => EMPTY;

/** 질문·답·입력하던 글을 모두 비웁니다. 읽는 중이던 답은 와도 버립니다. */
export function clearAsk(): void {
  publish(EMPTY);
}

const setDraft = (draft: string): void => publish({ draft });
const clearFailure = (): void => publish({ failure: null });

/**
 * 문답(`POST /api/ask` — 유료 모델 호출 한 번). 누를 때만 부르고, 앞 질문이 끝나기 전에는 새로 보내지 않으며(서버도 429), 실패해도 다시 보내지
 * 않습니다. 앞 답은 주제와 시장만 넘깁니다. 세션이 끝났으면(401) 레이아웃에 알려 로그인 화면으로 보냅니다.
 */
export function useAsk() {
  const { notifyUnauthorized } = useRefreshSignal();
  const state = useSyncExternalStore(subscribe, read, readNothing);

  const ask = useCallback(async (): Promise<void> => {
    const question = memory.draft.trim();
    if (memory.pending !== null || question.length === 0 || question.length > ASK_QUESTION_MAX) return;
    const pending: AskPending = { question, startedAt: Date.now() };
    const body: AskRequest = { question, market: null, previous: askPrevious(memory.entries.map((entry) => entry.answer)) };
    publish({ pending, failure: null });
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      // apiPost의 시한은 응답 머리글까지만 걸립니다 — 본문이 멎어도 '읽는 중'이 끝나게 여기서 한 번 더 겁니다.
      const deadline = new Promise<never>((_resolve, reject) => {
        const late = () => reject(new NetworkError(`백엔드가 ${ASK_TIMEOUT_MS / 1000}초 안에 응답하지 않았습니다`, true));
        timer = setTimeout(late, ASK_TIMEOUT_MS);
      });
      const answer = await Promise.race([
        apiPost<AskAnswer>(endpoints.ask.question, body, { timeoutMs: ASK_TIMEOUT_MS }),
        deadline,
      ]);
      if (memory.pending !== pending) return; // 그 사이 비웠습니다(로그아웃·세션 끝남)
      const view = askAnswerView(answer);
      if (view === "off" || view === "error") {
        publish({ pending: null, failure: { kind: view, text: answer.message ?? "답을 만들지 못했습니다." } });
        return;
      }
      lastId += 1;
      publish({
        pending: null,
        draft: "",
        entries: [{ id: lastId, question, answer }, ...memory.entries].slice(0, ASK_ENTRIES_MAX),
      });
    } catch (error: unknown) {
      if (memory.pending === pending) publish({ pending: null, failure: askRequestFailure(error) });
      if (error instanceof UnauthorizedError) notifyUnauthorized();
    } finally {
      clearTimeout(timer);
    }
  }, [notifyUnauthorized]);

  return { ...state, ask, setDraft, clearFailure };
}

/** `startedAt`부터 지난 초(1초마다). 없으면 0. */
export function useSecondsSince(startedAt: number | null): number {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    if (startedAt === null) return;
    setNow(Date.now());
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [startedAt]);
  return startedAt === null ? 0 : Math.max(0, Math.floor((now - startedAt) / 1000));
}
