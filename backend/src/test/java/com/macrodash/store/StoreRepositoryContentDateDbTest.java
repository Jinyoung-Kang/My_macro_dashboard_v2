package com.macrodash.store;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 저장본의 끝 날짜를 DB에서 꺼내는 두 질의(ADR 0061) — 저장본마다의 실제 모양. 테스트 DB의 이름표({@code t.…}) 저장본만 만들고 지웁니다. */
class StoreRepositoryContentDateDbTest {

    private static final String NAME = "t.content-date";

    private JdbcTemplate jdbc;
    private StoreRepository repository;

    @BeforeEach
    void setUp() {
        String url = System.getenv().getOrDefault("TEST_DATABASE_URL", "jdbc:postgresql://localhost:5432/macrodash_test");
        assertThat(url).as("테스트 DB만 씁니다").endsWith("_test");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url, System.getenv().getOrDefault("DATABASE_USER", "macro"),
                System.getenv().getOrDefault("DATABASE_PASSWORD", "macro")));
        repository = new StoreRepository(jdbc, new ObjectMapper());
        cleanUp();
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM snapshots WHERE name LIKE 't.%'");
    }

    private void put(String json) {
        jdbc.update("INSERT INTO snapshots (name, payload) VALUES (?, ?::jsonb) ON CONFLICT (name) DO UPDATE SET payload = EXCLUDED.payload", NAME, json);
    }

    @Test
    @DisplayName("글 칸 — 배열 끝(points·rows)·바로 아래 칸(session)·중첩 칸(componentDates), 없는 자리와 없는 저장본은 null")
    void textByPath() {
        put("""
                {"session":"2026-12-15","points":[{"date":"2026-12-14"},{"date":"2026-12-15T00:00:00-05:00"}],
                 "componentDates":{"WALCL":"2026-12-09"},"rows":[]}""");

        assertThat(repository.readSnapshotText(NAME, "{session}")).isEqualTo("2026-12-15");
        assertThat(repository.readSnapshotText(NAME, "{points,-1,date}")).isEqualTo("2026-12-15T00:00:00-05:00");
        assertThat(repository.readSnapshotText(NAME, "{componentDates,WALCL}")).isEqualTo("2026-12-09");
        assertThat(repository.readSnapshotText(NAME, "{componentDates,WTREGEN}")).isNull();
        assertThat(repository.readSnapshotText(NAME, "{rows,-1,date}")).isNull();
        assertThat(repository.readSnapshotText("t.none", "{session}")).isNull();
    }

    @Test
    @DisplayName("항목별 끝 날짜 — 이어 쓴 항목(isStale)은 빼고, 이은 끝 봉(carriedTail)은 출처가 준 날짜로 센다(QA-1054)")
    void entryDates() {
        put("""
                {"tickers":{
                  "AAA":{"dates":["2026-12-11","2026-12-14"]},
                  "BBB":{"dates":["2026-12-11","2026-12-14","2026-12-15"],"carriedTail":{"dates":["2026-12-15"],"since":"2026-12-16T00:00:00Z"}},
                  "CCC":{"dates":["2026-12-11","2026-12-14","2026-12-15"],"carriedTail":null,"isStale":false},
                  "DDD":{"dates":["2026-12-01"],"isStale":true},
                  "EEE":{"dates":[]},
                  "FFF":null}}""");

        assertThat(repository.readSnapshotEntryDates(NAME, "tickers", "{dates,-1}"))
                .isEqualTo(Map.of("2026-12-14", 2, "2026-12-15", 1));
    }

    @Test
    @DisplayName("항목 안의 목록 — COT는 끝 줄(rows,-1), 토스·네이버는 첫 줄(0), 묶음이 없거나 객체가 아니면 빈 표")
    void nestedAndMissingGroups() {
        put("""
                {"assets":{"gold":{"rows":[{"date":"2026-12-01"},{"date":"2026-12-08"}]},"oil":{"rows":[{"date":"2026-12-08"}]}},
                 "markets":{"KOSPI":{"records":[{"date":"2026-12-16"},{"date":"2026-12-15"}]}},"tickers":[]}""");

        assertThat(repository.readSnapshotEntryDates(NAME, "assets", "{rows,-1,date}")).isEqualTo(Map.of("2026-12-08", 2));
        assertThat(repository.readSnapshotEntryDates(NAME, "markets", "{records,0,date}")).isEqualTo(Map.of("2026-12-16", 1));
        assertThat(repository.readSnapshotEntryDates(NAME, "tickers", "{dates,-1}")).isEmpty();
        assertThat(repository.readSnapshotEntryDates(NAME, "none", "{dates,-1}")).isEmpty();
        assertThat(repository.readSnapshotEntryDates("t.none", "tickers", "{dates,-1}")).isEmpty();
    }
}
