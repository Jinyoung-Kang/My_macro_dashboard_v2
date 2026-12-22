"use client";

import { useState } from "react";
import { DataTable, Empty, PropertyList } from "@/components/patterns";
import { Button, ErrorState, LINK_CLASSES, Loading, Tag } from "@/components/ui";
import { IntentLink } from "@/components/ui/IntentLink";
import { useAsyncAction } from "@/hooks/useAsyncAction";
import { apiGet } from "@/lib/api";
import { ASK_ACCOUNT_TOPICS, askAccountPath, askHref } from "@/lib/ask";
import { formatKst } from "@/lib/format";
import type { AskAccountCard, AskAccountState, AskAccountTable, AskAccountTopic } from "@/lib/types";

/**
 * 계좌 카드(ADR 0060) — 단추를 누르면 코드가 만든 카드 한 장을 읽습니다. 모델을 거치지 않습니다.
 *
 * 카드의 값은 이 부품의 상태에만 둡니다 — 문답의 답 메모리(hooks/useAsk)에 넣지 않고, 화면을 떠나면 사라지며, 다시 누르면 새로 읽습니다. 새로 읽는
 * 동안과 실패했을 때는 앞 카드를 보이지 않습니다(다른 카드의 값이 고른 단추의 값으로 읽히지 않게).
 */
export function AccountCards() {
  const [picked, setPicked] = useState<AskAccountTopic | null>(null);
  const { run, busy, result, error } = useAsyncAction(
    (topic: AskAccountTopic) => apiGet<AskAccountCard>(askAccountPath(topic)),
    "계좌 카드를 읽지 못했습니다.",
  );
  const read = (topic: AskAccountTopic) => {
    setPicked(topic);
    void run(topic);
  };
  return (
    <div className="flex min-w-0 flex-col gap-3">
      <div role="group" aria-label="계좌 카드" className="flex flex-wrap gap-2">
        {ASK_ACCOUNT_TOPICS.map(({ topic, label }) => (
          <Button key={topic} busy={busy} onClick={() => read(topic)}>
            {label}
          </Button>
        ))}
      </div>
      <div role="status" className={busy ? undefined : "sr-only"}>
        {busy ? <Loading label="계좌 카드를 읽는 중…" /> : result && !error ? `${result.title} 카드를 읽었습니다` : null}
      </div>
      {!busy && error && picked ? (
        <div role="alert">
          <ErrorState message={error} onRetry={() => read(picked)} />
        </div>
      ) : null}
      {!busy && !error && result ? <AccountCardView card={result} /> : null}
    </div>
  );
}

/** 카드가 비었을 때의 글 — 읽지 못한 것과 보일 것이 없는 것을 가릅니다. */
const STATE_TEXT: Record<Exclude<AskAccountState, "OK">, { tag: string; text: string }> = {
  OFF: { tag: "꺼짐", text: "계좌 카드가 꺼져 있습니다." },
  EMPTY: { tag: "자료 없음", text: "보일 자료가 없습니다." },
  UNAVAILABLE: { tag: "읽지 못함", text: "값을 읽지 못했습니다." },
};

/** 카드 한 장 — 모르는 값은 '—'. 표의 글은 서버가 단위까지 붙여 준 그대로입니다. */
export function AccountCardView({ card }: { card: AskAccountCard }) {
  const state = card.state === "OK" ? null : STATE_TEXT[card.state];
  const path = askHref(card.path);
  return (
    <article aria-label={card.title} className="flex min-w-0 flex-col gap-3 rounded-control border border-border p-3">
      <header className="flex min-w-0 flex-col gap-0.5">
        <h3 className="flex flex-wrap items-center gap-2 text-sm font-semibold text-text">
          {card.title}
          {state ? <Tag tone={card.state === "UNAVAILABLE" ? "warn" : "neutral"}>{state.tag}</Tag> : null}
        </h3>
        <p className="break-keep wrap-break-word text-xs text-text-3">
          읽은 시각 {formatKst(card.asOf)}
          {card.basis ? ` · ${card.basis}` : null}
        </p>
      </header>
      {state ? <p className="text-sm text-text-2">{state.text}</p> : null}
      {card.rows.length > 0 ? (
        <div className="max-w-md">
          <PropertyList dense items={card.rows.map((row, at) => ({ key: String(at), label: row.label, value: row.value }))} />
        </div>
      ) : null}
      {card.tables.map((table, at) => (
        <AccountTable key={at} table={table} />
      ))}
      {card.notes.length > 0 ? (
        <ul className="flex max-w-[72ch] flex-col gap-0.5 break-keep wrap-break-word text-xs text-text-2">
          {card.notes.map((note, at) => (
            <li key={at}>{note}</li>
          ))}
        </ul>
      ) : null}
      {path ? (
        <p>
          <IntentLink href={path} className={`${LINK_CLASSES} text-sm`}>
            화면에서 자세히 보기
          </IntentLink>
        </p>
      ) : null}
    </article>
  );
}

function AccountTable({ table }: { table: AskAccountTable }) {
  return (
    <section className="flex min-w-0 flex-col gap-1">
      <h4 className="text-[13px] font-semibold text-text-2">{table.title}</h4>
      <DataTable
        dense
        caption={table.title}
        rows={table.rows.map((cells, at) => ({ key: String(at), cells }))}
        rowKey={(row) => row.key}
        columns={table.columns.map((header, at) => ({ key: String(at), header, cell: (row: { cells: (string | null)[] }) => row.cells[at] ?? <Empty /> }))}
      />
    </section>
  );
}
