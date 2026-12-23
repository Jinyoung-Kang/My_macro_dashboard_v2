package com.macrodash.feature.paper;

import com.macrodash.analytics.NewsEvents;
import com.macrodash.store.InfoStore;
import com.macrodash.store.SchemaCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
    @DisplayName("QA-1113 운영에 있는 분류 값만으로도 한국 결정에 waedge 시장 글이 실린다 — kr.info.latest를 켜면 분류와 상관없이 최신 두 편")
    void QA_1113_koreaGetsTheLatestTwoBriefs() {
        brief("a", "마켓 브리핑", "시장 · 마켓 브리핑", 1, true);
        brief("b", "분류를 읽지 못한 글", null, 2, true);
        brief("c", "핵심 뉴스", "시장 · 오늘의 핵심뉴스", 3, true);
        brief("d", "해외 소식", "시장 · 해외 소식", 4, true);

        assertThat(titles(settings(Map.of("latest", true)), true)).containsExactly("마켓 브리핑", "분류를 읽지 못한 글");
    }

    @Test
    @DisplayName("QA-1113 켠 판의 두 편은 전체에서 앞선 두 편 — 본문을 다 받은 글 먼저, 그 안에서 최신순. 국내 표시가 든 글과 아닌 글이 섞여도 한 줄로 세운다")
    void QA_1113_latestTwoAcrossCategories() {
        brief("a", "본문을 못 받은 가장 새 글", "시장 · 해외 소식", 1, false);
        brief("b", "국내 하나", "시장 · 국내", 3, true);
        brief("c", "해외 하나", "시장 · 마켓 브리핑", 2, true);
        brief("d", "국내 둘", "시장 · 국내", 4, true);
        brief("e", "해외 둘", "▲", 5, true);
        assertThat(titles(settings(Map.of("latest", true)), true)).containsExactly("해외 하나", "국내 하나");

        brief("f", "국내 셋", "시장 · 국내", 1, true);
        brief("g", "국내 넷", "시장 · 국내", 1, true);
        assertThat(titles(settings(Map.of("latest", true)), true)).as("앞선 둘이 모두 한 무리여도").containsExactly("국내 셋", "국내 넷");
    }

    @Test
    @DisplayName("QA-1113 끈 판(키 없음·false·불이 아닌 값)은 예전 그대로 국내 분류만, kr.info.packet을 끄면 켠 판도 싣지 않고, 창에 글이 없으면 싣지 않는다")
    void QA_1113_offKeepsTheOldFilter() {
        assertThat(titles(settings(Map.of("latest", true)), true)).as("창에 글이 없음").isNull();
        brief("a", "마켓 브리핑", "시장 · 마켓 브리핑", 1, true);
        for (JsonNode off : List.of(settings(null), settings(Map.of("latest", false)), settings(Map.of("latest", "true")), settings(Map.of("packet", true)))) {
            assertThat(titles(off, true)).as(off.toString()).isNull();
        }
        brief("b", "국내 글", "시장 · 국내", 2, true);
        assertThat(titles(settings(null), true)).containsExactly("국내 글");
        assertThat(titles(settings(Map.of("latest", true, "packet", false)), true)).isNull();
    }

    @Test
    @DisplayName("QA-1113 한국 스위치는 미국 섹션을 바꾸지 않는다 — 제목에 코스피가 있어도 분류가 국내가 아니면 지금처럼 실리고, 켜기 전후의 섹션이 같다")
    void QA_1113_usSectionIsUntouched() {
        brief("a", "국내 분류", "시장 · 국내", 1, true);
        brief("b", "코스피를 언급한 세계 시황", "시장 · 마켓 브리핑", 2, true);
        brief("c", "분류 없는 글", null, 3, true);
        assertThat(titles(settings(null), false)).containsExactly("코스피를 언급한 세계 시황", "분류 없는 글");
        assertThat(ReadingSection.read(info, settings(Map.of("latest", true)), false, WINDOW, false, null))
                .isEqualTo(ReadingSection.read(info, settings(null), false, WINDOW, false, null));
    }
}
