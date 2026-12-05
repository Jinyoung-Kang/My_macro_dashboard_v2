package com.macrodash.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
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

    private static final Logger log = LoggerFactory.getLogger(FrameGraphStore.class);

    private final JdbcTemplate jdbc;
    private final SchemaCheck schema;
    private final ObjectMapper mapper;
    private final TransactionTemplate nested;

    public FrameGraphStore(JdbcTemplate jdbc, SchemaCheck schema, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.schema = schema;
        this.mapper = mapper;
        // 바깥 트랜잭션 안이면 저장점(savepoint), 아니면 자기 트랜잭션 — recordCitations가 씁니다.
        this.nested = new TransactionTemplate(new DataSourceTransactionManager(jdbc.getDataSource()));
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    /**
     * 결정 한 건의 인용 기록(역할의 줄 바꿔 넣기 + 결정 행의 그래프 판·펼치기 기록)을 따로 떼어 적습니다 — 결정·주문을 저장하는 트랜잭션 안에서
     * 불리면 저장점 안에서, 아니면 자기 트랜잭션으로. <b>실패하면 이 기록만 되돌리고 false</b>를 돌려줍니다: 인용은 보조 기록이라 이것 때문에 결정이
     * 사라지면 안 됩니다(ADR 0057 결정 5). PostgreSQL은 오류가 난 트랜잭션의 나머지 문장을 모두 거절하므로, 저장점 없이 예외만 잡으면 바깥의 결정
     * 저장까지 되돌려집니다. 그래프 판이 아직 한 행도 없으면 결정 행의 {@code frame_graph_rev}는 null입니다(빈 그래프와 같은 뜻).
     *
     * @return 적었으면 true, 표가 없거나(V48 전) 적다가 실패했으면 false
     */
    public boolean recordCitations(long decisionId, String role, List<Ref> refs, JsonNode activation) {
        if (!ready()) {
            return false;
        }
        try {
            nested.executeWithoutResult(status -> {
                replaceRefs(decisionId, role, refs);
                setDecisionFrame(decisionId, current().map(Rev::rev).orElse(null), activation);
            });
            return true;
        } catch (RuntimeException e) {
            log.warn("프레임 인용 기록을 남기지 못했습니다(결정 {} — 결정과 주문은 그대로 저장): {}", decisionId, e.toString());
            return false;
        }
    }

    /**
     * 결정 한 건이 쓴 프레임의 기록 — 준 역할마다 노드 줄을 바꿔 넣고(주지 않은 역할의 줄은 그대로), 결정 행에 그래프 판과 펼치기 기록을 적습니다.
     * {@link #recordCitations}와 같은 저장점 규칙이고(실패하면 이 기록만 되돌리고 false), 그래프 판은 부른 쪽이 줍니다 — 보낼 때 잡은 판이라
     * 호출하는 사이 그래프가 저장돼도 그 결정이 본 판이 남습니다.
     *
     * @return 적었으면 true, 표가 없거나(V48 전) 적다가 실패했으면 false
     */
    public boolean recordFrame(long decisionId, Integer graphRev, Map<String, List<Ref>> byRole, JsonNode activation) {
        if (!ready()) {
            return false;
        }
        try {
            nested.executeWithoutResult(status -> {
                byRole.forEach((role, refs) -> replaceRefs(decisionId, role, refs));
                setDecisionFrame(decisionId, graphRev, activation);
            });
            return true;
        } catch (RuntimeException e) {
            log.warn("프레임 기록을 남기지 못했습니다(결정 {} — 결정과 주문은 그대로 저장): {}", decisionId, e.toString());
            return false;
        }
    }

    /** 그 번호의 판(없거나 표가 없으면 empty) — 지난 결정이 본 판으로 다시 계산할 때 읽습니다. */
    public Optional<Rev> rev(int rev) {
        if (!ready()) {
            return Optional.empty();
        }
        return jdbc.query("SELECT " + REV_COLUMNS + " FROM paper_frame_graph_revs WHERE rev = ?", revMapper(), rev).stream().findFirst();
    }

    /**
     * 펼치기 기록이 있는 결정 한 건(단계 3의 보고가 읽음) — 결정 번호·계좌·그 결정이 본 그래프 판·기록({@code frame_activation})·노드 줄.
     */
    public record FrameRecord(long decisionId, String bookCode, Integer graphRev, JsonNode activation, List<Ref> refs) {
        public FrameRecord {
            refs = refs == null ? List.of() : List.copyOf(refs);
        }
    }

    /**
     * 펼치기를 계산한 결정(기록의 {@code mode}가 SHADOW·MAP)을 최근 것부터 {@code limit}건 — 결정마다 노드 줄(CITED·TRIGGERED·LINKED)을 함께.
     * 표가 없으면 빈 목록.
     */
    public List<FrameRecord> frameRecords(int limit) {
        if (!ready()) {
            return List.of();
        }
        record Row(long id, String book, Integer rev, String activation) {
        }
        List<Row> rows = jdbc.query("SELECT id, book_code, frame_graph_rev, frame_activation::text AS a FROM paper_decisions "
                        + "WHERE frame_activation->>'mode' IN ('SHADOW', 'MAP') ORDER BY id DESC LIMIT ?",
                (rs, n) -> new Row(rs.getLong("id"), rs.getString("book_code"), rs.getObject("frame_graph_rev", Integer.class),
                        rs.getString("a")), Math.max(1, limit));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Ref>> refs = new LinkedHashMap<>();
        Long[] ids = rows.stream().map(Row::id).toArray(Long[]::new);
        jdbc.query(con -> {
            java.sql.PreparedStatement ps = con.prepareStatement("SELECT decision_id, node_id, role, ticker FROM paper_frame_refs "
                    + "WHERE decision_id = ANY (?) ORDER BY decision_id, node_id, role, ticker");
            ps.setArray(1, con.createArrayOf("bigint", ids));
            return ps;
        }, rs -> {
            refs.computeIfAbsent(rs.getLong("decision_id"), k -> new ArrayList<>())
                    .add(new Ref(rs.getString("node_id"), rs.getString("role"), rs.getString("ticker")));
        });
        List<FrameRecord> out = new ArrayList<>();
        for (Row row : rows) {
            out.add(new FrameRecord(row.id(), row.book(), row.rev(), mapper.readTree(row.activation()), refs.getOrDefault(row.id(), List.of())));
        }
        return out;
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
