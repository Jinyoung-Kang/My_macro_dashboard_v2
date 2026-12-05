package com.macrodash.store;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 프레임 그래프 표(V48, ADR 0057) — 실제 테스트 DB(macrodash_test)에서 판 쌓기와 결정별 인용 기록, 사용 집계 보기를 확인합니다.
 *
 * <p>운영 DB로 돌지 않도록 이름이 {@code _test}로 끝나는지 먼저 확인합니다. 합성 책·판 번호(900000대)만 쓰고 그것만 지웁니다.
 */
class FrameGraphStoreDbTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String BOOK = "fg_synthetic_book";
    private static final int FRAME = 900_001;

    private JdbcTemplate jdbc;
    private FrameGraphStore store;

    @BeforeEach
    void setUp() {
        String url = System.getenv().getOrDefault("TEST_DATABASE_URL", "jdbc:postgresql://localhost:5432/macrodash_test");
        assertThat(url).as("테스트 DB만 씁니다").endsWith("_test");
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url,
                System.getenv().getOrDefault("DATABASE_USER", "macro"), System.getenv().getOrDefault("DATABASE_PASSWORD", "macro"));
        jdbc = new JdbcTemplate(dataSource);
        store = new FrameGraphStore(jdbc, new SchemaCheck(jdbc), MAPPER);
        cleanUp();
        jdbc.update("INSERT INTO paper_framework_versions (version, body, rendered, rendered_tokens_est, changelog) "
                + "VALUES (?, '{}'::jsonb, '', 0, '합성')", FRAME);
        jdbc.update("INSERT INTO paper_books (code, kind, label, initial_cash) VALUES (?, 'CLAUDE', '합성 책', 1000)", BOOK);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM paper_frame_graph_revs WHERE rev >= 900000");
        jdbc.update("DELETE FROM paper_books WHERE code = ?", BOOK);          // 결정·인용 기록은 따라 지워짐
        jdbc.update("DELETE FROM paper_framework_versions WHERE version = ?", FRAME);
    }

    private static ObjectNode body(String title) {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("schemaVersion", 1);
        body.put("baseVersion", FRAME);
        body.putArray("engineSummaries");
        body.putArray("topics");
        ObjectNode node = body.putArray("nodes").addObject();
        node.put("id", "E1-R1");
        node.put("title", title);
        body.putArray("links");
        return body;
    }

    private long decision(LocalDate day) {
        return jdbc.queryForObject("INSERT INTO paper_decisions (book_code, as_of_trading_date, kind, status, settings_version) "
                + "VALUES (?, ?, 'SCHEDULED', 'NO_TRADE', 1) RETURNING id", Long.class, BOOK, java.sql.Date.valueOf(day));
    }

    @Test
    @DisplayName("판은 번호마다 한 행 — 같은 번호를 다시 넣으면 무시되고, 지금 판은 가장 큰 번호이며 본문·해시·지도가 그대로 읽힌다")
    void revisionsStackAndTheLatestIsCurrent() {
        assertThat(store.ready()).isTrue();
        assertThat(store.insertIfAbsent(new FrameGraphStore.Rev(900_000, FRAME, body("첫 판"), "h1", "지도 1", 3, "처음", null, null))).isTrue();
        assertThat(store.insertIfAbsent(new FrameGraphStore.Rev(900_000, FRAME, body("덮어쓰기"), "hx", "x", 9, "겹침", null, null))).isFalse();
        assertThat(store.insertIfAbsent(new FrameGraphStore.Rev(900_001, FRAME, body("둘째 판"), "h2", "지도 2", 4, "고침", null, null))).isTrue();

        FrameGraphStore.Rev current = store.current().orElseThrow();
        assertThat(current.rev()).isEqualTo(900_001);
        assertThat(current.baseVersion()).isEqualTo(FRAME);
        assertThat(current.body().get("nodes").get(0).get("title").asString()).isEqualTo("둘째 판");
        assertThat(current.bodyHash()).isEqualTo("h2");
        assertThat(current.mapRendered()).isEqualTo("지도 2");
        assertThat(current.mapTokensEst()).isEqualTo(4);
        assertThat(current.createdAt()).isNotNull();
        assertThat(store.revSummaries(2)).extracting(row -> row.get("rev")).containsExactly(900_001, 900_000);
        assertThat(store.revSummaries(2).get(1).get("changelog")).isEqualTo("처음");
    }

    @Test
    @DisplayName("인용 기록은 결정·역할 단위로 통째로 바뀌고(재시도), 사용 집계는 인용한 결정 수와 마지막 거래일을 노드별로 센다 — 결정 행에는 그래프 판과 기록이 남는다")
    void citationsReplacePerDecisionAndRollUpPerNode() {
        long first = decision(LocalDate.of(1999, 1, 4));
        long second = decision(LocalDate.of(1999, 1, 5));
        store.replaceRefs(first, "CITED", List.of(new FrameGraphStore.Ref("E6-R18", "CITED", ""),
                new FrameGraphStore.Ref("E6-R18", "CITED", "SYNA"), new FrameGraphStore.Ref("P4", "CITED", "")));
        store.replaceRefs(first, "CITED", List.of(new FrameGraphStore.Ref("E6-R18", "CITED", "")));       // 재시도 — 앞 기록을 지움
        store.replaceRefs(second, "CITED", List.of(new FrameGraphStore.Ref("E6-R18", "CITED", ""),
                new FrameGraphStore.Ref("E6-R18", "CITED", ""), new FrameGraphStore.Ref("E8-R13", "CITED", "SYNB")));

        assertThat(store.refs(first)).containsExactly(new FrameGraphStore.Ref("E6-R18", "CITED", ""));
        assertThat(store.refs(second)).hasSize(2);
        FrameGraphStore.Usage r18 = store.usage().get("E6-R18");
        assertThat(r18.citedDecisions()).isEqualTo(2);
        assertThat(r18.loadedDecisions()).isZero();
        assertThat(r18.lastCitedOn()).isEqualTo(LocalDate.of(1999, 1, 5));
        assertThat(store.usage()).doesNotContainKey("P4");

        ObjectNode activation = MAPPER.createObjectNode();
        activation.put("mode", "FULL");
        activation.putArray("unknownRefs").add("E9-R1");
        store.setDecisionFrame(first, 900_000, activation);
        assertThat(store.decisionActivation(first).orElseThrow().get("unknownRefs").get(0).asString()).isEqualTo("E9-R1");
        assertThat(jdbc.queryForObject("SELECT frame_graph_rev FROM paper_decisions WHERE id = ?", Integer.class, first)).isEqualTo(900_000);
        assertThat(store.decisionActivation(second)).isEmpty();
    }

    @Test
    @DisplayName("인용 기록은 저장점 안에서 — 적다가 실패해도(번호 모양 제약 위반) 바깥 트랜잭션의 결정 저장은 그대로 이어지고 커밋된다. 성공하면 줄과 결정 행의 기록이 함께 남는다")
    void citationFailureDoesNotPoisonTheDecisionTransaction() {
        org.springframework.transaction.support.TransactionTemplate outer = new org.springframework.transaction.support.TransactionTemplate(
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(jdbc.getDataSource()));
        ObjectNode activation = MAPPER.createObjectNode();
        activation.put("mode", "FULL");
        activation.putArray("unknownRefs");

        long[] ids = outer.execute(status -> {
            long bad = decision(LocalDate.of(1999, 2, 1));
            boolean recorded = store.recordCitations(bad, "CITED", List.of(new FrameGraphStore.Ref("E6-R18", "CITED", ""),
                    new FrameGraphStore.Ref("번호 아님", "CITED", "")), activation);
            assertThat(recorded).as("제약 위반 — 이 기록만 되돌림").isFalse();
            // 오류가 난 트랜잭션이면 PostgreSQL이 이 문장부터 거절한다 — 저장점으로 되돌렸으므로 그대로 이어진다.
            long good = decision(LocalDate.of(1999, 2, 2));
            assertThat(store.recordCitations(good, "CITED", List.of(new FrameGraphStore.Ref("P4", "CITED", "")), activation)).isTrue();
            return new long[]{bad, good};
        });

        assertThat(jdbc.queryForObject("SELECT count(*) FROM paper_decisions WHERE id IN (?, ?)", Integer.class, ids[0], ids[1]))
                .as("두 결정 모두 커밋됨").isEqualTo(2);
        assertThat(store.refs(ids[0])).as("실패한 기록은 한 줄도 남지 않음(앞의 올바른 줄도 함께 되돌림)").isEmpty();
        assertThat(store.decisionActivation(ids[0])).isEmpty();
        assertThat(store.refs(ids[1])).containsExactly(new FrameGraphStore.Ref("P4", "CITED", ""));
        assertThat(store.decisionActivation(ids[1]).orElseThrow().get("mode").asString()).isEqualTo("FULL");
        Integer currentRev = store.current().map(FrameGraphStore.Rev::rev).orElse(null);
        assertThat(jdbc.queryForObject("SELECT frame_graph_rev FROM paper_decisions WHERE id = ?", Integer.class, ids[1]))
                .as("그때의 그래프 판(한 행도 없으면 null)").isEqualTo(currentRev);
    }

    @Test
    @DisplayName("프레임 기록(단계 3): 준 역할의 줄만 바꿔 넣고 결정 행에 부른 쪽이 준 그래프 판을 적는다(지금 판이 아니라 보낼 때의 판) — 재시도는 앞 줄을 지우고, "
            + "사용 집계는 펼친 결정 수(TRIGGERED·LINKED)와 인용한 결정 수를 따로 센다. 번호로 지난 판을 읽는다")
    void frameRecordKeepsTheRevTheCallerReadAndReplacesPerRole() {
        store.insertIfAbsent(new FrameGraphStore.Rev(900_000, FRAME, body("첫 판"), "h1", "", 0, "처음", null, null));
        store.insertIfAbsent(new FrameGraphStore.Rev(900_001, FRAME, body("둘째 판"), "h2", "", 0, "고침", null, null));
        long first = decision(LocalDate.of(1999, 3, 1));
        long second = decision(LocalDate.of(1999, 3, 2));
        ObjectNode activation = MAPPER.createObjectNode();
        activation.put("mode", "SHADOW");

        java.util.Map<String, List<FrameGraphStore.Ref>> byRole = new java.util.LinkedHashMap<>();
        byRole.put("CITED", List.of(new FrameGraphStore.Ref("P4", "CITED", "")));
        byRole.put("TRIGGERED", List.of(new FrameGraphStore.Ref("E1-R3", "TRIGGERED", "")));
        byRole.put("LINKED", List.of(new FrameGraphStore.Ref("E6-R18", "LINKED", ""), new FrameGraphStore.Ref("E8-R13", "LINKED", "")));
        assertThat(store.recordFrame(first, 900_000, byRole, activation)).isTrue();
        assertThat(store.recordFrame(second, null, java.util.Map.of("LINKED", List.of(new FrameGraphStore.Ref("E6-R18", "LINKED", ""))),
                activation)).isTrue();
        // 재시도 — LINKED만 다시 줌: 그 역할의 앞 줄은 지워지고 다른 역할의 줄은 그대로.
        assertThat(store.recordFrame(first, 900_000, java.util.Map.of("LINKED", List.of(new FrameGraphStore.Ref("E6-R18", "LINKED", ""))),
                activation)).isTrue();

        assertThat(store.refs(first)).containsExactlyInAnyOrder(new FrameGraphStore.Ref("P4", "CITED", ""),
                new FrameGraphStore.Ref("E1-R3", "TRIGGERED", ""), new FrameGraphStore.Ref("E6-R18", "LINKED", ""));
        assertThat(jdbc.queryForObject("SELECT frame_graph_rev FROM paper_decisions WHERE id = ?", Integer.class, first))
                .as("지금 판(900001)이 아니라 부른 쪽이 준 판").isEqualTo(900_000);
        assertThat(jdbc.queryForObject("SELECT frame_graph_rev FROM paper_decisions WHERE id = ?", Integer.class, second)).isNull();
        assertThat(store.decisionActivation(second).orElseThrow().get("mode").asString()).isEqualTo("SHADOW");
        FrameGraphStore.Usage linked = store.usage().get("E6-R18");
        assertThat(linked.loadedDecisions()).isEqualTo(2);
        assertThat(linked.citedDecisions()).isZero();
        assertThat(store.usage().get("E1-R3").loadedDecisions()).isEqualTo(1);
        assertThat(store.usage().get("P4").citedDecisions()).isEqualTo(1);

        assertThat(store.rev(900_000).orElseThrow().body().get("nodes").get(0).get("title").asString()).isEqualTo("첫 판");
        assertThat(store.rev(899_999)).isEmpty();
        // 번호 모양 제약 위반 — 이 기록만 되돌리고 false(앞서 적은 줄은 그대로).
        assertThat(store.recordFrame(first, 900_001, java.util.Map.of("LINKED", List.of(new FrameGraphStore.Ref("번호 아님", "LINKED", ""))),
                activation)).isFalse();
        assertThat(store.refs(first)).hasSize(3);
        assertThat(jdbc.queryForObject("SELECT frame_graph_rev FROM paper_decisions WHERE id = ?", Integer.class, first)).isEqualTo(900_000);
    }

    @Test
    @DisplayName("펼치기 기록 읽기(단계 3 보고): 기록의 mode가 SHADOW·MAP인 결정만 최근 것부터, 결정마다 그때의 그래프 판과 노드 줄을 함께 — 인용만 적은 "
            + "결정(mode FULL)은 빠지고, 줄이 없는 결정은 빈 목록, 상한을 지킨다")
    void frameRecordsReadOnlyShadowAndMapDecisionsNewestFirst() {
        store.insertIfAbsent(new FrameGraphStore.Rev(900_000, FRAME, body("첫 판"), "h1", "", 0, "처음", null, null));
        long shadow = decision(LocalDate.of(1999, 3, 1));
        long full = decision(LocalDate.of(1999, 3, 2));
        long map = decision(LocalDate.of(1999, 3, 3));
        long bare = decision(LocalDate.of(1999, 3, 4));
        ObjectNode shadowBody = MAPPER.createObjectNode().put("mode", "SHADOW").put("call", "DECISION");
        ObjectNode mapBody = MAPPER.createObjectNode().put("mode", "MAP").put("call", "INTRADAY");
        store.recordFrame(shadow, 900_000, java.util.Map.of("CITED", List.of(new FrameGraphStore.Ref("P4", "CITED", "")),
                "LINKED", List.of(new FrameGraphStore.Ref("E6-R18", "LINKED", ""))), shadowBody);
        store.recordFrame(full, 900_000, java.util.Map.of("CITED", List.of(new FrameGraphStore.Ref("P4", "CITED", ""))),
                MAPPER.createObjectNode().put("mode", "FULL"));
        store.recordFrame(map, null, java.util.Map.of("TRIGGERED", List.of(new FrameGraphStore.Ref("E1-R3", "TRIGGERED", ""))), mapBody);
        store.recordFrame(bare, 900_000, java.util.Map.of(), shadowBody);

        java.util.Set<Long> mine = java.util.Set.of(shadow, full, map, bare);
        List<FrameGraphStore.FrameRecord> records = store.frameRecords(10_000).stream().filter(r -> mine.contains(r.decisionId())).toList();
        assertThat(records).extracting(FrameGraphStore.FrameRecord::decisionId).containsExactly(bare, map, shadow);
        assertThat(records.get(0).refs()).isEmpty();
        assertThat(records.get(0).graphRev()).isEqualTo(900_000);
        assertThat(records.get(1).graphRev()).isNull();
        assertThat(records.get(1).activation().get("call").asString()).isEqualTo("INTRADAY");
        assertThat(records.get(1).refs()).containsExactly(new FrameGraphStore.Ref("E1-R3", "TRIGGERED", ""));
        assertThat(records.get(2).bookCode()).isEqualTo(BOOK);
        assertThat(records.get(2).refs()).containsExactlyInAnyOrder(new FrameGraphStore.Ref("P4", "CITED", ""),
                new FrameGraphStore.Ref("E6-R18", "LINKED", ""));
        assertThat(store.frameRecords(1)).extracting(FrameGraphStore.FrameRecord::decisionId).containsExactly(bare);
    }
}
