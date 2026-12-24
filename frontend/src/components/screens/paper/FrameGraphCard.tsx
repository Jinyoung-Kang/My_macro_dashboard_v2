"use client";

import { useState } from "react";
import { type PropertyItem, PropertyList } from "@/components/patterns";
import { Button, Callout, ErrorState, inputClasses, Loading, Panel, Tag } from "@/components/ui";
import { DetailFold } from "@/components/screens/paper/DetailFold";
import { useAsyncAction } from "@/hooks/useAsyncAction";
import { apiPost } from "@/lib/api";
import { endpoints } from "@/lib/endpoints";
import { formatKst } from "@/lib/format";
import { PAPER_SOURCES } from "@/lib/paper";
import {
  frameActivationReport,
  frameGraphDraftCheck,
  frameGraphDrift,
  type FrameGraphEngineView,
  type FrameGraphLinkView,
  type FrameGraphNodeView,
  frameGraphOutline,
  frameGraphRevRows,
  frameGraphUnreachable,
} from "@/lib/paperFrameGraph";
import type { PaperFrameGraphResponse, PaperFrameGraphSaveResult } from "@/lib/types/paper";

/** 프레임 탭이 한 번 읽어 인용 카드와 함께 넘기는 그래프 응답(요청은 하나). */
export interface FrameGraphRead {
  data: PaperFrameGraphResponse | null;
  loading: boolean;
  error: string | null;
  reload: () => void | Promise<void>;
}

const COUNT = (value: number) => value.toLocaleString("ko-KR");

/**
 * 프레임 그래프 카드(ADR 0057 단계 2) — 그래프 문서를 엔진 → 주제 → 원칙·규칙 노드로 묶어 보이고(노드마다 나가는 링크와 기본값과 다른 점),
 * 그래프 판 이력과 수동 편집(JSON)을 둡니다. 그래프는 프레임 본문(문장)과 따로 판이 올라가고, 저장해도 프레임 판 번호와 Claude가 읽는 글은 그대로입니다
 * (그래프를 읽는 렌더링은 조건부 펼치기를 켠 계좌뿐 — 카드에 그대로 적음). 엔진 이름과 규칙 수는 프레임 본문에서 받습니다.
 * 단계 3: 조건부 펼치기의 스위치 값·미리보기(계좌 × 호출 종류의 어림 토큰)·그림자 기록 집계를 읽기 전용으로 보이고, 지도 모드로 가는 계좌가 있는 동안의
 * 저장은 '그 계좌의 입력이 바뀜'을 확인받습니다(서버의 boundaryAck).
 * 어긋남 줄(2026-12-14): 그래프는 프레임 판이 올라 원칙·규칙이 더해져도 따라가지 않으므로, 노드 없는 번호가 있으면 '프레임 v N · 그래프 기준 판 M —
 * 노드 없는 규칙 K개(번호들)'를 요약 아래에 보입니다(없으면 아무것도 없음 — 안내일 뿐 저장을 막지 않음).
 * 닿지 않는 규칙 줄(2026-12-24, QA-1134): 지도 모드의 어느 호출에도 전문으로 실리지 않는 규칙이 있으면 따로 한 줄 — 노드는 다 있어도 생기는 일이라 어긋남 줄과 합치지 않습니다.
 */
export function FrameGraphCard({
  graph,
  totalNodes,
  engineNames,
}: {
  graph: FrameGraphRead;
  totalNodes: number | null;
  engineNames: Record<string, string>;
}) {
  return (
    <Panel
      title="프레임 그래프"
      subtitle="원칙·규칙을 주제로 묶고 서로의 관계(전제·근거·구체화·사례·반증 조건·긴장)를 적은 문서 — 프레임 본문과 따로 판이 올라갑니다."
      source={PAPER_SOURCES.framework}
    >
      {graph.loading && !graph.data && <Loading label="그래프를 읽는 중…" />}
      {graph.error && <ErrorState message={graph.error} onRetry={graph.reload} />}
      {graph.data && !graph.data.available && <Callout tone="warn">그래프를 읽을 수 없습니다.</Callout>}
      {graph.data?.available && graph.data.graphReady === false && (
        <Callout tone="neutral">그래프 표가 아직 없습니다(스키마 적용 전) — 프레임의 다른 기능은 그대로입니다.</Callout>
      )}
      {graph.data?.available && graph.data.graphReady !== false && (
        <Body data={graph.data} totalNodes={totalNodes} engineNames={engineNames} onSaved={() => void graph.reload()} />
      )}
    </Panel>
  );
}

function Body({
  data,
  totalNodes,
  engineNames,
  onSaved,
}: {
  data: PaperFrameGraphResponse;
  totalNodes: number | null;
  engineNames: Record<string, string>;
  onSaved: () => void;
}) {
  const current = data.current ?? null;
  const outline = frameGraphOutline(current?.body);
  const revs = frameGraphRevRows(data.revs, current?.rev);
  // 응답을 그대로 믿지 않습니다 — 지도 글이 없는 응답(옛 백엔드·어긋난 값)에도 카드는 그려집니다.
  const mapLength = typeof current?.mapRendered === "string" ? current.mapRendered.length : 0;
  // 어긋남(읽기 전용 안내): 서버가 '본문에는 있는데 그래프에 노드가 없는 번호'를 보내면 그것으로 한 줄을 그립니다(0개·빈 그래프면 없음). 판 번호만 견주는
  // 옛 주석은 그 칸이 없는 응답(옛 백엔드)에서만 — 판이 달라도 노드는 다 있을 수 있고(문장만 고친 판), 판이 같아도 빠진 노드가 있을 수 있습니다.
  const drift = frameGraphDrift({ frameVersion: data.frameVersion, baseVersion: current?.baseVersion, unmappedNodes: data.unmappedNodes, graphEmpty: outline.empty });
  const behind = !Array.isArray(data.unmappedNodes) && current !== null && typeof data.frameVersion === "number" && current.baseVersion !== data.frameVersion;
  const unreachable = frameGraphUnreachable(data.unreachableNodes);
  const report = frameActivationReport(data.activation);
  const mapping = data.boundaryAckRequired === true;
  const summary: PropertyItem[] = [
    {
      label: "그래프 판",
      value: current ? `rev ${current.rev}(프레임 v${current.baseVersion} 기준)` : null,
      emptyReason: "아직 없음",
      note: behind ? `지금 프레임은 v${data.frameVersion}입니다 — 그 뒤 생긴 원칙·규칙은 그래프에 없어 기본값으로 다룹니다.` : undefined,
    },
    { label: "주제", value: `${COUNT(outline.topicCount)}개` },
    {
      label: "분류한 원칙·규칙",
      value: totalNodes === null ? `${COUNT(outline.nodeCount)}개` : `${COUNT(outline.nodeCount)}개 / 전체 ${COUNT(totalNodes)}개`,
    },
    {
      label: "링크",
      value: `${COUNT(outline.linkCount)}개`,
      note: outline.linkCounts.length > 0 ? outline.linkCounts.map((entry) => `${entry.label} ${COUNT(entry.count)}`).join(" · ") : undefined,
    },
    {
      label: "지도 크기",
      value: mapLength > 0 && typeof current?.mapTokensEst === "number" ? `어림 ${COUNT(current.mapTokensEst)}토큰(${COUNT(mapLength)}자)` : null,
      emptyReason: "지도 없음",
      note: "지도 = 엔진·주제 요약의 글. 조건부 펼치기를 켠 계좌의 프롬프트에만 들어갑니다.",
    },
  ];
  return (
    <div className="space-y-3">
      <PropertyList items={summary} dense />
      {drift ? <Callout tone="warn" title={drift.text}>{drift.note}</Callout> : null}
      {unreachable ? <Callout tone="warn" title={unreachable.text}>{unreachable.note}</Callout> : null}
      {mapping ? (
        <Callout tone="warn">
          지도 모드로 보내는 계좌가 있습니다 — 그래프를 저장하면 그 계좌가 읽는 글이 다음 호출부터 바뀝니다(실험 조건의 경계). 프레임 판 번호는 그대로입니다.
        </Callout>
      ) : (
        <p className="text-caption text-text-2">
          그래프는 분류와 관계의 기록입니다 — 저장해도 프레임 판 번호와 Claude가 읽는 글은 그대로이고, 조건부 펼치기를 켠 계좌가 생기기 전에는 어떤 결정의
          입력에도 들어가지 않습니다.
        </p>
      )}
      {outline.empty ? (
        <p className="text-sm text-text-3">
          그래프가 비어 있습니다 — 모든 원칙·규칙이 기본값(늘 전문·두 시장·모든 호출)이고 주제·링크가 없습니다.
        </p>
      ) : (
        <div className="space-y-2">
          {outline.principles.length > 0 && (
            <DetailFold summary={`원칙 ${COUNT(outline.principles.length)}개`} desktopTarget>
              <NodeList nodes={outline.principles} label="원칙" />
            </DetailFold>
          )}
          {outline.engines.map((engine) => (
            <EngineFold key={engine.engine} engine={engine} name={engineNames[engine.engine] ?? null} />
          ))}
        </div>
      )}
      <DetailFold summary={`그래프 판 이력 ${COUNT(revs.length)}판`} desktopTarget>
        {revs.length === 0 ? (
          <p className="mt-2 text-xs text-text-3">판 목록이 없습니다.</p>
        ) : (
          <ul aria-label="그래프 판 이력" className="mt-2 divide-y divide-border">
            {revs.map((row) => (
              <li key={row.rev} className="py-1.5">
                <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
                  <span className="font-semibold tabular-nums text-text">{`rev ${row.rev}`}</span>
                  {row.current ? <Tag>지금 판</Tag> : null}
                  <span className="text-text-3">{`프레임 v${row.baseVersion} 기준`}</span>
                  <span className="text-text-3">{row.sourceProposalId === null ? "수동 편집" : `제안 #${row.sourceProposalId} 승인`}</span>
                  {row.mapTokensEst !== null && row.mapTokensEst > 0 ? <span className="text-text-3">{`지도 어림 ${COUNT(row.mapTokensEst)}토큰`}</span> : null}
                  <span className="tabular-nums text-text-3">{formatKst(row.createdAtKst)}</span>
                </div>
                {row.changelog ? <p className="mt-0.5 break-words text-text-2">{row.changelog}</p> : null}
              </li>
            ))}
          </ul>
        )}
      </DetailFold>
      {report ? <ActivationFold report={report} /> : null}
      <GraphEdit data={data} onSaved={onSaved} />
    </div>
  );
}

/**
 * 조건부 펼치기의 보고(읽기만) — 시장별 스위치, 계좌 × 호출 종류의 미리보기, 그림자 기록 집계. 스위치는 설정 화면에서 시장별로 따로 저장합니다
 * (여기서는 바꾸지 않음). 어림 토큰은 글자 수로 센 값이라 실제 사용량보다 낮습니다 — 줄끼리 견주는 데만 씁니다.
 */
function ActivationFold({ report }: { report: ReturnType<typeof frameActivationReport> & object }) {
  const switches: PropertyItem[] = [
    ...report.markets.map((line) => ({ label: line.label, key: line.key, value: line.value, note: line.note })),
    {
      label: "펼치기 예산",
      value: report.budget === null ? null : `어림 ${COUNT(report.budget)}토큰`,
      emptyReason: "서버가 보내지 않음",
      note: "조건·연결로 더 싣는 규칙의 합 — 넘는 규칙은 제목만 싣고 기록에 남깁니다.",
    },
  ];
  return (
    <DetailFold summary="조건부 펼치기 — 스위치·미리보기·그림자 기록" desktopTarget>
      <div className="mt-2 space-y-3">
        <PropertyList items={switches} dense />
        <section aria-label="펼치기 미리보기">
          <h4 className="text-sm font-semibold text-text">미리보기(지금 프레임·지금 그래프)</h4>
          <p className="mt-0.5 text-caption text-text-2">
            지도 모드로 보냈다면 글이 얼마나 되는지입니다 — 어림 토큰은 글자 수로 센 값이라 실제 사용량보다 낮습니다. 지도는 더해지는 글이라, 호출 종류나
            조건으로 내린 규칙이 있어야 줄어듭니다.
          </p>
          {report.preview.length === 0 ? (
            <p className="mt-1 text-sm text-text-3">미리보기가 없습니다.</p>
          ) : (
            <PropertyList items={report.preview.map((line) => ({ label: line.label, key: line.key, value: line.value, note: line.note }))} dense />
          )}
        </section>
        <section aria-label="펼치기 그림자 기록">
          <h4 className="text-sm font-semibold text-text">그림자 기록</h4>
          <p className="mt-0.5 text-caption text-text-2">
            {`기록만(SHADOW)이나 켬(ON)인 동안 결정마다 남긴 것${
              report.shadowRecords === null ? "" : ` — 최근 ${COUNT(report.shadowRecords)}건${report.shadowLimit !== null ? `(많아도 ${COUNT(report.shadowLimit)}건까지)` : ""}`
            }. 응답이 근거로 적은 번호가 지도 모드였어도 전문으로 실렸을지를 봅니다.`}
          </p>
          {report.shadow.length === 0 ? (
            <p className="mt-1 text-sm text-text-3">아직 그림자 기록이 없습니다.</p>
          ) : (
            <PropertyList items={report.shadow.map((line) => ({ label: line.label, key: line.key, value: line.value, note: line.note }))} dense />
          )}
        </section>
      </div>
    </DetailFold>
  );
}

function EngineFold({ engine, name }: { engine: FrameGraphEngineView; name: string | null }) {
  const head = `${engine.engine}${name ? ` ${name}` : ""} — 주제 ${COUNT(engine.topics.length)}개 · 규칙 ${COUNT(engine.nodeCount)}개`;
  return (
    <DetailFold summary={head} desktopTarget>
      <div className="mt-2 space-y-3">
        {engine.summary ? <p className="break-words text-text-2">{engine.summary}</p> : null}
        {engine.topics.map((topic) => (
          <section key={topic.id} aria-label={`${topic.id} ${topic.name}`}>
            <h4 className="flex flex-wrap items-baseline gap-x-2 text-sm font-semibold text-text">
              <span className="font-mono text-xs font-normal text-text-3">{topic.id}</span>
              {topic.name}
              <span className="text-xs font-normal text-text-3">{`규칙 ${COUNT(topic.nodes.length)}개`}</span>
            </h4>
            {topic.summary ? <p className="mt-0.5 break-words text-text-2">{topic.summary}</p> : null}
            <NodeList nodes={topic.nodes} label={`${topic.id} 규칙`} />
          </section>
        ))}
        {engine.loose.length > 0 && (
          <section aria-label={`${engine.engine} 주제 없는 규칙`}>
            <h4 className="text-sm font-semibold text-text">주제 없는 규칙</h4>
            <NodeList nodes={engine.loose} label={`${engine.engine} 주제 없는 규칙`} />
          </section>
        )}
      </div>
    </DetailFold>
  );
}

function NodeList({ nodes, label }: { nodes: FrameGraphNodeView[]; label: string }) {
  if (nodes.length === 0) return <p className="mt-1 text-text-3">노드가 없습니다.</p>;
  return (
    <ul aria-label={label} className="mt-1 divide-y divide-border">
      {nodes.map((node) => (
        <li key={node.id} className="py-1.5">
          <div className="flex flex-wrap items-baseline gap-x-2 gap-y-1">
            <span className="font-mono text-text-2">{node.id}</span>
            {node.title !== node.id ? <span className="min-w-0 break-words text-text">{node.title}</span> : null}
            {node.marks.map((mark) => <Tag key={mark}>{mark}</Tag>)}
            {node.incoming > 0 ? <span className="text-text-3">{`받는 링크 ${COUNT(node.incoming)}`}</span> : null}
          </div>
          <LinkLines links={node.links} />
        </li>
      ))}
    </ul>
  );
}

/** 나가는 링크 — 덧붙임이 없는 것은 종류별 한 줄(받는 번호들), 덧붙임(조정 문장)이 있는 것은 링크마다 한 줄. */
function LinkLines({ links }: { links: FrameGraphLinkView[] }) {
  if (links.length === 0) return null;
  const plain = new Map<string, string[]>();
  for (const link of links) {
    if (link.note === null) plain.set(link.label, [...(plain.get(link.label) ?? []), link.to]);
  }
  const noted = links.filter((link) => link.note !== null);
  return (
    <ul className="mt-0.5 space-y-0.5 pl-3 text-text-2">
      {[...plain.entries()].map(([label, targets]) => (
        <li key={label}>
          <span className="text-text-3">{`${label} → `}</span>
          <span className="font-mono">{targets.join(" · ")}</span>
        </li>
      ))}
      {noted.map((link) => (
        <li key={`${link.type}-${link.to}`} className="break-words">
          <span className="text-text-3">{`${link.label} → `}</span>
          <span className="font-mono">{link.to}</span>
          {` — ${link.note}`}
        </li>
      ))}
    </ul>
  );
}

const FORM_LABEL = "flex flex-col gap-1 text-[13px] text-text-2";

/**
 * 그래프 수동 편집(JSON) — 지금 그래프 판의 문서를 글로 펼쳐 고치고, 바꾼 내용과 함께 저장하면 새 그래프 판이 됩니다(프레임 판은 그대로).
 * 화면은 JSON 형식만 보고, 번호·주제·순환 같은 교차 규칙은 서버가 검사해 문구로 돌려줍니다(거절되면 아무것도 저장되지 않음).
 * 편집을 시작한 뒤 다른 그래프 판이 생기면 저장을 막습니다(서버도 baseRev로 대조).
 */
function GraphEdit({ data, onSaved }: { data: PaperFrameGraphResponse; onSaved: () => void }) {
  const current = data.current ?? null;
  const [draft, setDraft] = useState<{ baseRev: number; json: string; changelog: string } | null>(null);
  const [confirming, setConfirming] = useState(false);
  // 지도 모드로 가는 계좌가 있으면 이 저장이 그 계좌의 입력을 바꿉니다 — 확인 칸을 눌러야 저장하고, 서버에도 확인 값을 보냅니다(없으면 400).
  const boundary = data.boundaryAckRequired === true;
  const [acked, setAcked] = useState(false);
  const save = useAsyncAction(
    (payload: { body: unknown; changelog: string; baseRev: number; boundaryAck?: boolean }) => apiPost<PaperFrameGraphSaveResult>(endpoints.paper.saveFrameGraph, payload),
    "그래프를 저장하지 못했습니다.",
  );
  const saved = save.result;

  if (!draft) {
    return (
      <div className="space-y-2">
        <Button
          onClick={() => {
            if (!current) return;
            setDraft({ baseRev: current.rev, json: JSON.stringify(current.body, null, 2), changelog: "" });
            setConfirming(false);
            setAcked(false);
          }}
          disabled={!current}
        >
          그래프 편집 시작(JSON)
        </Button>
        {saved && (
          <Callout tone={saved.ok ? "neutral" : "warn"}>
            {saved.ok
              ? boundary
                ? `그래프 rev ${saved.rev ?? "—"}로 저장했습니다 — 지도 모드 계좌가 읽는 글은 다음 호출부터 이 판을 따릅니다(프레임 판 번호는 그대로).`
                : `그래프 rev ${saved.rev ?? "—"}로 저장했습니다 — 프레임 판 번호와 Claude가 읽는 글은 그대로입니다.`
              : "그래프 표가 없어 저장하지 못했습니다."}
          </Callout>
        )}
      </div>
    );
  }

  const check = frameGraphDraftCheck(draft.json, draft.changelog);
  const moved = current !== null && current.rev !== draft.baseRev;
  const canSave = check.canSave && !moved && !save.busy;
  const change = (patch: Partial<{ json: string; changelog: string }>) => {
    setDraft((value) => (value ? { ...value, ...patch } : value));
    // 확인을 연 뒤 또 고치면 확인을 닫습니다 — 확인한 내용과 저장할 내용이 달라지지 않게.
    setConfirming(false);
    setAcked(false);
  };
  const submit = async () => {
    const ok = await save.run({
      body: check.body,
      changelog: draft.changelog.trim(),
      baseRev: draft.baseRev,
      ...(boundary ? { boundaryAck: true } : {}),
    });
    setConfirming(false);
    setAcked(false);
    if (ok) setDraft(null);
    // 실패해도 다시 읽습니다 — 다른 창에서 그래프 판이 생겨 거절됐으면 아래 안내가 뜹니다(편집본은 그대로).
    onSaved();
  };

  return (
    <form
      aria-label="그래프 편집"
      className="flex flex-col gap-3 rounded-control border border-border px-3 py-3"
      onSubmit={(event) => {
        event.preventDefault();
        if (canSave) setConfirming(true);
      }}
    >
      <p className="text-caption text-text-2">{`기준 그래프 판 rev ${draft.baseRev} — 저장하면 rev ${draft.baseRev + 1}이 됩니다. Claude를 부르지 않습니다(비용 없음).`}</p>
      <label className={FORM_LABEL}>
        그래프 문서(JSON)
        <textarea
          value={draft.json}
          rows={16}
          spellCheck={false}
          onChange={(event) => change({ json: event.target.value })}
          className={`w-full font-mono text-xs ${inputClasses()}`}
        />
      </label>
      <label className={FORM_LABEL}>
        바꾼 내용(changelog — 그래프 판 이력에 남음)
        <input type="text" value={draft.changelog} onChange={(event) => change({ changelog: event.target.value })} className={`w-full ${inputClasses()}`} />
      </label>
      {moved && (
        <Callout tone="warn">
          {`편집을 시작한 뒤 그래프 판이 바뀌었습니다(기준 rev ${draft.baseRev} → 지금 rev ${current?.rev}) — 그대로 저장하면 새 판의 변경이 사라집니다. 편집을 다시 시작하세요.`}
        </Callout>
      )}
      {check.errors.length > 0 && (
        <ul aria-label="저장 전 확인" className="list-disc pl-5 text-xs text-warn">
          {check.errors.map((error) => <li key={error}>{error}</li>)}
        </ul>
      )}
      {confirming ? (
        <div className="flex flex-col gap-3 rounded-control border border-warn/30 bg-warn-tint px-4 py-3">
          <p className="text-sm leading-relaxed text-warn">
            {`새 그래프 판으로 저장할까요? ${check.counts ? `주제 ${COUNT(check.counts.topics)}개 · 노드 ${COUNT(check.counts.nodes)}개 · 링크 ${COUNT(check.counts.links)}개. ` : ""}`}
            {boundary
              ? "지도 모드로 보내는 계좌가 있어, 저장하면 그 계좌가 읽는 글이 다음 호출부터 바뀝니다(실험 조건의 경계 — ADR 0018에 적을 일). 프레임 판 번호는 그대로입니다. "
              : "프레임 판 번호와 Claude가 읽는 글은 그대로입니다. "}
            번호·주제·순환 검사는 서버가 하고, 거절되면 아무것도 저장되지 않습니다.
          </p>
          {boundary && (
            <label className="flex items-start gap-2 text-sm text-warn">
              <input type="checkbox" checked={acked} onChange={(event) => setAcked(event.target.checked)} className="mt-1" />
              이 저장이 지도 모드 계좌의 입력을 바꾸는 것을 확인했습니다
            </label>
          )}
          <div className="flex flex-wrap items-center gap-2">
            <Button variant="primary" onClick={() => void submit()} disabled={save.busy || (boundary && !acked)}>
              {save.busy ? "저장 중…" : "저장 확인"}
            </Button>
            <Button onClick={() => { setConfirming(false); setAcked(false); }} disabled={save.busy}>취소</Button>
          </div>
        </div>
      ) : (
        <div className="flex flex-wrap items-center gap-2">
          <Button type="submit" variant="primary" disabled={!canSave}>새 그래프 판 저장</Button>
          <Button onClick={() => setDraft(null)} disabled={save.busy}>편집 그만두기</Button>
        </div>
      )}
      {/* 서버의 400 문구(없는 번호·순환·긴장 링크의 조정 문장 등)를 그대로 — 무엇이 틀렸는지 서버가 적어 보냅니다. */}
      {save.error && <Callout tone="warn">{save.error}</Callout>}
    </form>
  );
}
