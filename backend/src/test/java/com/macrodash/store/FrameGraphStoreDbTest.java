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
}
