import type { ReactNode } from "react";
import { FigureCheckNote } from "@/components/patterns";
import { LINK_CLASSES, Panel } from "@/components/ui";
import { IntentLink } from "@/components/ui/IntentLink";
import type { AskEntry } from "@/hooks/useAsk";
import { askAnswerView, askHref, askRefNumbers } from "@/lib/ask";
import { formatKst } from "@/lib/format";
import { parseInline } from "@/lib/markdown";
import { paperTabPath } from "@/lib/paperRoutes";
import type { AskAnswer } from "@/lib/types";
import { AccountCards } from "./AccountCards";

const TEXT = "max-w-[72ch] min-w-0 break-keep wrap-break-word";

/**
 * 질문 하나와 그 답(ADR 0059) — 답·답 없음·계좌 질문. 모델이 쓴 글은 글로만 그리고(굵은 글과 코드만), 링크는 서버가 근거에 붙인 화면 안 경로만 씁니다.
 *
 * @param accountCards 계좌 카드를 쓸 수 있는가 — 계좌를 물은 질문에 카드 단추를 둘지, 같은 자료의 화면 링크를 둘지 가릅니다.
 */
export function AskAnswerCard({ entry, accountCards }: { entry: AskEntry; accountCards: boolean }) {
  const { question, answer } = entry;
  const view = askAnswerView(answer);
  const meta = [answer.model, answer.generatedAtKst ? formatKst(answer.generatedAtKst) : null].filter(Boolean).join(" · ");
  return (
    <Panel region title={<span className={`block whitespace-pre-wrap ${TEXT}`}>{question}</span>}>
      <div className="flex min-w-0 flex-col gap-3">
        {view === "account" ? (
          <>
            {answer.message ? <p className={`${TEXT} text-sm text-text`}>{answer.message}</p> : null}
            {accountCards ? <AccountCards /> : <AccountLinks />}
          </>
        ) : null}
        {view === "answer" ? <AnswerLines answer={answer} /> : null}
        {view === "none" ? <p className="text-sm text-text">자료에서 답을 찾지 못했습니다</p> : null}
        {view === "none" && !answer.cannotAnswer && answer.message ? <p className={`${TEXT} text-sm text-text-2`}>{answer.message}</p> : null}
        {view !== "account" && answer.cannotAnswer ? (
          <p className={`${TEXT} text-sm text-text-2`}>
            <span className="font-semibold">자료로 답할 수 없는 부분</span> · {inline(answer.cannotAnswer)}
          </p>
        ) : null}
        {/* 줄이 없으면 대조한 답도 없습니다 — '대조를 하지 못했습니다'가 답이 있었던 것처럼 읽히지 않게 줄이 있을 때만. */}
        {view === "answer" ? <FigureCheckNote check={answer.figureCheck} /> : null}
        {answer.sources.length > 0 ? <Sources sources={answer.sources} /> : null}
        {meta ? <p className="text-xs text-text-3">{meta}</p> : null}
      </div>
    </Panel>
  );
}

function AnswerLines({ answer }: { answer: AskAnswer }) {
  return (
    <ul aria-label="답" className="flex min-w-0 flex-col gap-2">
      {answer.lines.map((line, at) => {
        const numbers = askRefNumbers(line.refs, answer.sources);
        return (
          <li key={at} className={`${TEXT} text-sm leading-6 text-text`}>
            {inline(line.text)}
            {numbers.length > 0 ? (
              <span className="text-xs text-text-3 tabular-nums">
                {" "}
                <span className="sr-only">근거 </span>
                {numbers.map((number) => `[${number}]`).join("")}
              </span>
            ) : null}
          </li>
        );
      })}
    </ul>
  );
}

/** 근거 목록 — 번호는 서버가 준 차례입니다. 모델이 읽었지만 답이 인용하지 않은 자료도 남기고 그렇게 적습니다. */
function Sources({ sources }: { sources: AskAnswer["sources"] }) {
  return (
    <section aria-label="근거" className="flex min-w-0 flex-col gap-1 border-t border-border-subtle pt-2">
      <h3 className="text-[13px] font-semibold text-text-2">근거</h3>
      <ol className="flex min-w-0 flex-col gap-0.5">
        {sources.map((source, at) => {
          const href = askHref(source.href);
          return (
            <li key={source.key} className="flex min-w-0 flex-wrap items-baseline gap-x-2 text-[13px] text-text-2">
              <span className="text-xs text-text-3 tabular-nums">[{at + 1}]</span>
              {href ? (
                <IntentLink href={href} className={`${LINK_CLASSES} min-w-0 break-keep wrap-break-word`}>
                  {source.title}
                </IntentLink>
              ) : (
                <span className="min-w-0 break-keep wrap-break-word">{source.title}</span>
              )}
              <span className="text-xs text-text-3 tabular-nums">기준 {formatKst(source.asOfKst)}</span>
              {source.cited ? null : <span className="text-xs text-text-3">인용하지 않음</span>}
            </li>
          );
        })}
      </ol>
    </section>
  );
}

/** 계좌 카드가 꺼져 있을 때 — 같은 자료를 보는 화면으로. */
function AccountLinks() {
  return (
    <p className="flex flex-wrap gap-x-4 text-sm">
      <IntentLink href={paperTabPath("real", "KR")} className={LINK_CLASSES}>
        실제 계좌 화면
      </IntentLink>
      <IntentLink href={paperTabPath("isa", "KR")} className={LINK_CLASSES}>
        ISA 계좌 화면
      </IntentLink>
    </p>
  );
}

/** 굵은 글과 코드만 꾸밉니다 — 제목·표·링크 표기는 글자 그대로 둡니다. */
function inline(text: string): ReactNode {
  return parseInline(text).map((part, at) =>
    part.bold ? (
      <strong key={at} className="font-semibold">
        {part.text}
      </strong>
    ) : part.code ? (
      <code key={at} className="rounded-sm bg-bg px-1 py-0.5 text-[12px]">
        {part.text}
      </code>
    ) : (
      <span key={at}>{part.text}</span>
    ),
  );
}
