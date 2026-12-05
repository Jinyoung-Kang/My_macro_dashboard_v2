-- =============================================================================
-- V48__paper_frame_graph.sql  (2026-12-05)
-- 투자 OS 프레임 그래프(명세 docs/specs/2026-12-05-frame-graph-v2.md, ADR 0057) — 백엔드가 쓰는 표 둘과 열 둘, 보기 셋. 더하기만.
--
-- - 프레임 본문(paper_framework_versions.body, schemaVersion 1)은 바꾸지 않습니다. 규칙 문장은 지금처럼 '판'이 가지고, 이 파일은 그 옆의
--   연결·분류(그래프 문서)와 사용 기록만 더합니다. 그래프만 고치면 판 번호가 오르지 않습니다(시스템 프롬프트 글자 그대로 — 단, 펼치기를
--   ON으로 켠 계좌가 있으면 그래프 판도 그 계좌의 입력을 바꾸므로 실험 조건의 경계입니다. 명세 §9).
-- - paper_frame_graph_revs: 그래프 문서의 판. 프레임 판·설정 이력과 같은 방식으로 바꿀 때마다 rev를 올려 통째로 남깁니다(지금 판 = 가장 큰
--   rev). base_version은 이 문서를 검사한 프레임 판 번호(노드·링크의 id가 그 판에 모두 있음을 코드가 확인). body_hash는 코드가 키 순서를
--   고정해 만든 해시입니다(JSONB는 객체의 키 순서를 다시 정렬 — V10 packet_text·V12 input_text와 같은 이유로 해시는 코드가 만듦).
-- - paper_frame_refs: 결정 하나가 어떤 노드를 썼는가. role은 TRIGGERED(호출 종류·패킷 조건으로 펼친 노드)·LINKED(링크나 문장 안 참조를
--   따라 함께 펼친 노드)·CITED(응답이 근거로 적은 노드). ticker는 주문에 붙은 인용이면 그 종목, 결정 전체의 인용이면 빈 글입니다. 전체
--   로드(FULL)로 낸 결정은 CITED만, 그림자(SHADOW) 결정은 '켰다면 펼쳤을' TRIGGERED·LINKED도 남깁니다(frame_activation.mode로 구분).
--   node_id에는 외래 키를 두지 않습니다 — 번호는 재사용하지 않으므로 지워진 규칙도 기록에서는 그대로 읽혀야 합니다.
-- - paper_decisions.frame_graph_rev·frame_activation: 그 결정이 쓴 그래프 판과 펼치기 기록({mode, triggers, cut, stubs, missing,
--   unknownRefs, renderedHash, tokensEst}). 그래프를 쓰지 않은 결정은 둘 다 NULL입니다(지금까지의 모든 행).
-- - 보기(view)는 지금 그래프 판의 body를 행으로 풀어 SQL로 읽게 할 뿐입니다 — 따로 쓰는 표가 없어 문서와 어긋나지 않습니다.
-- - 쓰는 곳은 백엔드뿐입니다(ADR 0008 — store.PaperStore 또는 새 store.FrameGraphStore). 수집기는 읽지도 쓰지도 않습니다
--   (collector/tests/test_table_ownership.py에 새 표를 더할 것).
-- - 여러 번 실행해도 안전합니다(make db-test는 파일마다 매번 다시 실행): IF NOT EXISTS · CREATE OR REPLACE VIEW.
-- - 1판에서 뺀 것: 메모의 외부 출처 표(paper_note_sources — 노션 동기화는 범위 밖), 노드의 kind·causal 칸. 임베딩 표도 넣지 않습니다
--   (pgvector 확장이 지금 DB 이미지 postgres:16-alpine에 없음).
-- =============================================================================

CREATE TABLE IF NOT EXISTS paper_frame_graph_revs (
    rev                INTEGER     PRIMARY KEY CHECK (rev >= 0),
    base_version       INTEGER     NOT NULL REFERENCES paper_framework_versions (version),
    body               JSONB       NOT NULL,
    body_hash          TEXT        NOT NULL,
    map_rendered       TEXT        NOT NULL,                    -- 이 판의 '지도'(엔진·주제 요약) 렌더링 — 화면 미리보기·전후 비교용
    map_tokens_est     INTEGER     NOT NULL CHECK (map_tokens_est >= 0),
    changelog          TEXT        NOT NULL,
    source_proposal_id BIGINT      REFERENCES paper_framework_proposals (id) ON DELETE SET NULL,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE paper_decisions ADD COLUMN IF NOT EXISTS frame_graph_rev  INTEGER;
ALTER TABLE paper_decisions ADD COLUMN IF NOT EXISTS frame_activation JSONB;

CREATE TABLE IF NOT EXISTS paper_frame_refs (
    decision_id BIGINT NOT NULL REFERENCES paper_decisions (id) ON DELETE CASCADE,
    node_id     TEXT   NOT NULL CHECK (node_id ~ '^(P[1-9][0-9]{0,2}|E[1-8]-R[1-9][0-9]{0,2})$'),
    role        TEXT   NOT NULL CHECK (role IN ('TRIGGERED', 'LINKED', 'CITED')),
    ticker      TEXT   NOT NULL DEFAULT '',
    PRIMARY KEY (decision_id, node_id, role, ticker)
);
CREATE INDEX IF NOT EXISTS paper_frame_refs_node ON paper_frame_refs (node_id, role);

-- 지금 그래프 판의 노드 — 한 줄에 노드 하나.
CREATE OR REPLACE VIEW paper_frame_nodes_v AS
SELECT g.rev,
       n.id            AS node_id,
       n.title,
       n.topic         AS topic_id,
       n.load,
       n.scope,
       n."appliesWhen" AS applies_when,
       n.requires,
       n.sources
  FROM (SELECT rev, body FROM paper_frame_graph_revs ORDER BY rev DESC LIMIT 1) g,
       jsonb_to_recordset(g.body -> 'nodes')
           AS n(id TEXT, title TEXT, topic TEXT, load TEXT, scope JSONB, "appliesWhen" JSONB, requires JSONB, sources JSONB);

-- 지금 그래프 판의 링크 — 한 줄에 링크 하나.
CREATE OR REPLACE VIEW paper_frame_links_v AS
SELECT g.rev,
       l."from" AS from_id,
       l."to"   AS to_id,
       l.type,
       l.note
  FROM (SELECT rev, body FROM paper_frame_graph_revs ORDER BY rev DESC LIMIT 1) g,
       jsonb_to_recordset(g.body -> 'links') AS l("from" TEXT, "to" TEXT, type TEXT, note TEXT);

-- 노드별 사용 집계 — 몇 결정에서 펼쳐졌고(loaded) 몇 결정에서 근거로 적혔나(cited), 마지막으로 적힌 거래일.
CREATE OR REPLACE VIEW paper_frame_usage_v AS
SELECT r.node_id,
       count(DISTINCT r.decision_id) FILTER (WHERE r.role IN ('TRIGGERED', 'LINKED')) AS loaded_decisions,
       count(DISTINCT r.decision_id) FILTER (WHERE r.role = 'CITED')                  AS cited_decisions,
       max(d.as_of_trading_date)     FILTER (WHERE r.role = 'CITED')                  AS last_cited_on
  FROM paper_frame_refs r
  JOIN paper_decisions d ON d.id = r.decision_id
 GROUP BY r.node_id;
