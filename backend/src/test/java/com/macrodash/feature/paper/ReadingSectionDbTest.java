package com.macrodash.feature.paper;

import com.macrodash.analytics.NewsEvents;
import com.macrodash.store.InfoStore;
import com.macrodash.store.SchemaCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 수집 글 섹션(11c)을 진짜 질의({@link InfoStore#recentForPacket})에서 고르기까지 이어서 봅니다 — 실제 테스트 DB(macrodash_test). 패킷 시험은 질의를
 * 흉내 내고 저장소 시험은 고르기를 보지 않아, 운영에 없는 분류 값('… · 국내')으로 쓴 표본이 QA-1113을 가렸습니다. 여기의 분류는 <b>운영에 실제로 있는
 * 값</b>(2026-12-23 집계)입니다. 창을 1999년에 두어 다른 시험의 행과 섞이지 않습니다.
 */
class ReadingSectionDbTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant TO = Instant.parse("1999-03-03T13:30:00Z");
    private static final NewsEvents.Window WINDOW = new NewsEvents.Window(TO.minusSeconds(24 * 3600), TO);

    private JdbcTemplate jdbc;
    private InfoStore info;

    @BeforeEach
    void setUp() {
        String url = System.getenv().getOrDefault("TEST_DATABASE_URL", "jdbc:postgresql://localhost:5432/macrodash_test");
        assertThat(url).as("테스트 DB만 씁니다").endsWith("_test");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, System.getenv().getOrDefault("DATABASE_USER", "macro"),
                System.getenv().getOrDefault("DATABASE_PASSWORD", "macro")));
        info = new InfoStore(jdbc, new SchemaCheck(jdbc), MAPPER);
        cleanUp();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM info_items WHERE id LIKE 'test-qa1113-%'");
    }

    /** waedge 시장 글 한 편 — {@code hoursBefore}시간 전에 쓰였고 바로 받음. */
    private void brief(String id, String title, String category, int hoursBefore, boolean full) {
        ObjectNode meta = MAPPER.createObjectNode();
        if (category != null) {
            meta.put("category", category);
        }
        Timestamp at = Timestamp.from(TO.minusSeconds(3600L * hoursBefore));
        jdbc.update("INSERT INTO info_items (id, source, kind, url, title, published_at, first_seen_at, summary, body, body_status, meta) "
                        + "VALUES (?, 'waedge.brief', 'article', ?, ?, ?, ?, ?, ?, ?, ?::jsonb)",
                "test-qa1113-" + id, "https://example.org/" + id, title, at, at, "요약 " + id, full ? "본문" : null,
                full ? "full" : "none", meta.toString());
    }

    private static JsonNode settings(Map<String, Object> krInfo) {
        return MAPPER.valueToTree(krInfo == null ? Map.of() : Map.of("kr", Map.of("info", krInfo)));
    }

    /** 섹션에 실린 제목(순서대로). 섹션이 없으면 null. */
    private List<String> titles(JsonNode settings, boolean korea) {
        Map<String, Object> section = ReadingSection.read(info, settings, false, WINDOW, korea, null);
        return section == null ? null : section.get("text").toString().lines().filter(line -> line.startsWith("[제목] "))
                .map(line -> line.substring("[제목] ".length())).toList();
    }

    @Test
    @Disabled("QA-1113 — 운영의 waedge 분류 값에는 국내 표시가 없어 한국 섹션이 늘 비어 있음(다음 커밋에서 고침)")
    @DisplayName("QA-1113 운영에 있는 분류 값만으로도 한국 결정에 waedge 시장 글이 실린다 — kr.info.latest를 켜면 분류와 상관없이 최신 두 편")
    void QA_1113_koreaGetsTheLatestTwoBriefs() {
        brief("a", "마켓 브리핑", "시장 · 마켓 브리핑", 1, true);
        brief("b", "분류를 읽지 못한 글", null, 2, true);
        brief("c", "핵심 뉴스", "시장 · 오늘의 핵심뉴스", 3, true);
        brief("d", "해외 소식", "시장 · 해외 소식", 4, true);

        assertThat(titles(settings(Map.of("latest", true)), true)).containsExactly("마켓 브리핑", "분류를 읽지 못한 글");
    }
}
