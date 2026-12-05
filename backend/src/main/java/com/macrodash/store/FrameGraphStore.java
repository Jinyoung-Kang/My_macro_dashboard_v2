package com.macrodash.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.sql.Date;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 프레임 그래프의 판과 결정별 인용·펼치기 기록({@code paper_frame_graph_revs}·{@code paper_frame_refs}·{@code paper_decisions}의 열 둘, V48 —
 * ADR 0057). 백엔드가 쓰는 표입니다(ADR 0008 — 수집기는 읽지도 쓰지도 않음).
 *
 * <p>프레임 본문({@code paper_framework_versions})은 건드리지 않습니다. 그래프 문서는 판({@code rev})마다 통째로 남기고 지금 판은 가장 큰
 * {@code rev}입니다. V48 전의 DB에서는 {@link #ready()}가 거짓이고 읽기는 빈 값, 쓰기는 부르는 쪽이 먼저 {@link #ready()}를 봅니다 —
 * {@code PaperStore.ready()}에는 넣지 않습니다(넣으면 옛 스키마 동안 모의 매매 전체가 준비 중이 됨).
 */
@Repository
public class FrameGraphStore {

    /** 그래프 판 하나. {@code createdAt}은 DB가 채웁니다(넣을 때는 null). */
    public record Rev(int rev, int baseVersion, JsonNode body, String bodyHash, String mapRendered, int mapTokensEst,
                      String changelog, Long sourceProposalId, Instant createdAt) {
    }

    /** 결정 하나의 노드 기록 한 줄 — 역할은 TRIGGERED·LINKED·CITED, 종목은 주문에 붙은 인용이면 그 종목(아니면 빈 글). */
    public record Ref(String nodeId, String role, String ticker) {
    }

    /** 노드별 사용 집계({@code paper_frame_usage_v}) — 펼친 결정 수·인용한 결정 수·마지막으로 인용한 거래일(없으면 null). */
    public record Usage(String nodeId, int loadedDecisions, int citedDecisions, LocalDate lastCitedOn) {
    }

    private static final String REV_COLUMNS = "rev, base_version, body::text AS body, body_hash, map_rendered, map_tokens_est, "
            + "changelog, source_proposal_id, created_at";

    private final JdbcTemplate jdbc;
    private final SchemaCheck schema;
    private final ObjectMapper mapper;

    public FrameGraphStore(JdbcTemplate jdbc, SchemaCheck schema, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.mapper = mapper;
    }

    /** V48이 적용됐는가 — 표 둘과 결정 표의 열. 아니면 그래프·인용 기능만 꺼진 것으로 봅니다. */
    public boolean ready() {
        return schema.tableExists("paper_frame_graph_revs") && schema.tableExists("paper_frame_refs")
                && schema.columnExists("paper_decisions", "frame_activation");
    }

    /** 지금 판 — 가장 큰 rev. 판이 없거나 표가 없으면 empty(서비스가 빈 문서를 rev 0으로 시드). */
    public Optional<Rev> current() {
        if (!ready()) {
            return Optional.empty();
        }
        return jdbc.query("SELECT " + REV_COLUMNS + " FROM paper_frame_graph_revs ORDER BY rev DESC LIMIT 1", revMapper())
                .stream().findFirst();
    }

    /** 판 목록(최근 순) — 본문은 싣지 않습니다(화면의 판 이력용). */
    public List<Map<String, Object>> revSummaries(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (!ready()) {
            return out;
        }
        jdbc.query("SELECT rev, base_version, map_tokens_est, changelog, source_proposal_id, created_at FROM paper_frame_graph_revs "
                + "ORDER BY rev DESC LIMIT ?", rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rev", rs.getInt("rev"));
            row.put("baseVersion", rs.getInt("base_version"));
            row.put("mapTokensEst", rs.getInt("map_tokens_est"));
            row.put("changelog", rs.getString("changelog"));
            row.put("sourceProposalId", rs.getObject("source_proposal_id", Long.class));
            row.put("createdAt", rs.getTimestamp("created_at").toInstant());
            out.add(row);
        }, limit);
        return out;
    }

    /**
     * 새 판을 넣습니다 — 그 rev가 이미 있으면 넣지 않습니다(같은 번호를 두고 겹친 저장의 마지막 방어선).
     *
     * @return 이번에 넣었으면 true
     */
    public boolean insertIfAbsent(Rev rev) {
        String body = mapper.writeValueAsString(rev.body());
        return jdbc.update("INSERT INTO paper_frame_graph_revs (rev, base_version, body, body_hash, map_rendered, map_tokens_est, "
                        + "changelog, source_proposal_id) VALUES (?, ?, CAST(? AS jsonb), ?, ?, ?, ?, ?) ON CONFLICT (rev) DO NOTHING",
                ps -> {
                    ps.setInt(1, rev.rev());
                    ps.setInt(2, rev.baseVersion());
                    ps.setString(3, body);
                    ps.setString(4, rev.bodyHash());
                    ps.setString(5, rev.mapRendered());
                    ps.setInt(6, rev.mapTokensEst());
                    ps.setString(7, rev.changelog());
                    if (rev.sourceProposalId() == null) {
                        ps.setNull(8, Types.BIGINT);
                    } else {
                        ps.setLong(8, rev.sourceProposalId());
                    }
                }) == 1;
    }

    /**
     * 결정 하나의 그 역할 기록을 통째로 바꿉니다(같은 결정 행을 다시 쓰는 재시도에서 앞 시도의 기록이 남지 않게). 같은 (노드, 종목)은 한 줄입니다.
     * 표가 없으면 아무것도 하지 않습니다.
     */
    public void replaceRefs(long decisionId, String role, List<Ref> refs) {
        if (!ready()) {
            return;
        }
        jdbc.update("DELETE FROM paper_frame_refs WHERE decision_id = ? AND role = ?", decisionId, role);
        for (Ref ref : refs) {
            jdbc.update("INSERT INTO paper_frame_refs (decision_id, node_id, role, ticker) VALUES (?, ?, ?, ?) "
                    + "ON CONFLICT DO NOTHING", decisionId, ref.nodeId(), role, ref.ticker() == null ? "" : ref.ticker());
        }
    }

    /** 결정 행에 그 결정이 쓴 그래프 판과 펼치기·인용 기록을 적습니다(없으면 null). 열이 없으면 아무것도 하지 않습니다. */
    public void setDecisionFrame(long decisionId, Integer graphRev, JsonNode activation) {
        if (!ready()) {
            return;
        }
        String json = activation == null ? null : mapper.writeValueAsString(activation);
        jdbc.update("UPDATE paper_decisions SET frame_graph_rev = ?, frame_activation = CAST(? AS jsonb) WHERE id = ?", ps -> {
            if (graphRev == null) {
                ps.setNull(1, Types.INTEGER);
            } else {
                ps.setInt(1, graphRev);
            }
            ps.setString(2, json);
            ps.setLong(3, decisionId);
        });
    }

    /** 결정 하나의 기록(노드·역할·종목 순). 표가 없으면 빈 목록. */
    public List<Ref> refs(long decisionId) {
        if (!ready()) {
            return List.of();
        }
        return jdbc.query("SELECT node_id, role, ticker FROM paper_frame_refs WHERE decision_id = ? ORDER BY node_id, role, ticker",
                (rs, n) -> new Ref(rs.getString("node_id"), rs.getString("role"), rs.getString("ticker")), decisionId);
    }

    /** 결정 하나의 펼치기·인용 기록 열(없으면 empty). */
    public Optional<JsonNode> decisionActivation(long decisionId) {
        if (!ready()) {
            return Optional.empty();
        }
        List<String> rows = jdbc.query("SELECT frame_activation::text AS a FROM paper_decisions WHERE id = ?",
                (rs, n) -> rs.getString("a"), decisionId);
        return rows.isEmpty() || rows.get(0) == null ? Optional.empty() : Optional.of(mapper.readTree(rows.get(0)));
    }

    /** 노드별 사용 집계(노드 번호 → 집계). 기록이 없는 노드는 들어 있지 않습니다. 표가 없으면 빈 맵. */
    public Map<String, Usage> usage() {
        Map<String, Usage> out = new LinkedHashMap<>();
        if (!ready()) {
            return out;
        }
        jdbc.query("SELECT node_id, loaded_decisions, cited_decisions, last_cited_on FROM paper_frame_usage_v ORDER BY node_id", rs -> {
            Date last = rs.getDate("last_cited_on");
            out.put(rs.getString("node_id"), new Usage(rs.getString("node_id"), rs.getInt("loaded_decisions"),
                    rs.getInt("cited_decisions"), last == null ? null : last.toLocalDate()));
        });
        return out;
    }

    private RowMapper<Rev> revMapper() {
        return (rs, n) -> new Rev(rs.getInt("rev"), rs.getInt("base_version"), mapper.readTree(rs.getString("body")),
                rs.getString("body_hash"), rs.getString("map_rendered"), rs.getInt("map_tokens_est"), rs.getString("changelog"),
                rs.getObject("source_proposal_id", Long.class), rs.getTimestamp("created_at").toInstant());
    }
}
