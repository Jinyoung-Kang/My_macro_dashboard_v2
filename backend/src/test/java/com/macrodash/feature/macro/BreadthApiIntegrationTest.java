package com.macrodash.feature.macro;

import com.macrodash.feature.auth.PasswordHasher;
import com.macrodash.store.Datasets;
import com.macrodash.store.UserStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 시장 폭 경로의 접근과 실제 읽기(실제 PostgreSQL 필요) — 회원 403, 운영자는 저장본이 없어도 200. 이 시험만의 계정과 행을 만들고 끝나면 지웁니다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@TestPropertySource(properties = {
        "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://localhost:5432/macrodash_test}",
        "dashboard.local-no-login=false",
        "dashboard.demo-viewer-token=",
        // 첫 계정 만들기(빈 테이블일 때 OWNER_EMAIL로)가 셸 환경으로 테스트 DB에 계정을 만들지 않게 비웁니다.
        "dashboard.owner-email=", "dashboard.password=",
        "dashboard.read-mode=store_only",
        "dashboard.collector-url=http://localhost:1",
        "dashboard.scheduler.enabled=false",
        "dashboard.paper.enabled=false"
})
class BreadthApiIntegrationTest {

    private static final String OWNER = "breadth-it-owner@test.local";
    private static final String MEMBER = "breadth-it-member@test.local";
    private static final String PASSWORD = "test-password";

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    UserStore users;

    @Autowired
    PasswordHasher hasher;

    @BeforeEach
    void setUp() {
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).as("테스트 전용 DB에서만 돕니다").endsWith("_test");
        cleanUp();
        users.insert(OWNER, hasher.hash(PASSWORD), "OWNER", "FREE", true);
        users.insert(MEMBER, hasher.hash(PASSWORD), "MEMBER", "FREE", true);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM snapshots WHERE name = ?", Datasets.SNAP_US_BREADTH);
        jdbc.update("DELETE FROM timeseries WHERE dataset = ?", Datasets.TS_US_BREADTH);
        jdbc.update("DELETE FROM users WHERE email IN (?, ?)", OWNER, MEMBER);
    }

    @Test
    @DisplayName("회원은 403, 운영자는 저장본이 없으면 200 available:false, 있으면 저장본의 값과 기록")
    void ownerOnlyAndStoredValues() {
        ResponseEntity<JsonNode> denied = get(MEMBER);
        assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(denied.getBody().path("required").asString()).isEqualTo("OWNER");

        ResponseEntity<JsonNode> empty = get(OWNER);
        assertThat(empty.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(empty.getBody().path("available").asBoolean(true)).isFalse();
        assertThat(empty.getBody().path("reason").asString()).isNotBlank();

        jdbc.update("INSERT INTO snapshots (name, payload, kind, status, collected_at) VALUES (?, ?::jsonb, 'json', 'ok', now())",
                Datasets.SNAP_US_BREADTH, """
                        {"contract": 1, "source": "TradingView", "session": "2026-12-21", "total": 503, "minValid": 450,
                         "windows": {"20": {"valid": 503, "above": 200, "pct": 39.76, "missing": []},
                                     "50": {"valid": 503, "above": 210, "pct": 41.75, "missing": []},
                                     "200": {"valid": 449, "above": null, "pct": null, "missing": []}}}""");
        jdbc.update("INSERT INTO timeseries (dataset, series_id, obs_date, value) VALUES (?, 'pct20', DATE '2026-12-21', 39.76)",
                Datasets.TS_US_BREADTH);

        JsonNode body = get(OWNER).getBody();
        assertThat(body.path("available").asBoolean()).isTrue();
        assertThat(body.path("windows").path("200").get("pct").isNull()).isTrue();
        assertThat(body.path("history").size()).isEqualTo(1);
        assertThat(body.path("history").get(0).path("date").asString()).isEqualTo("2026-12-21");
        assertThat(body.path("history").get(0).path("pct20").asDouble()).isEqualTo(39.76);
        assertThat(body.path("history").get(0).get("pct50").isNull()).isTrue();
    }

    private ResponseEntity<JsonNode> get(String email) {
        ResponseEntity<String> login = rest.postForEntity(url("/api/auth/login"), Map.of("email", email, "password", PASSWORD), String.class);
        assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, login.getHeaders().get(HttpHeaders.SET_COOKIE).get(0).split(";")[0]);
        return rest.exchange(url("/api/sector/breadth"), HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }
}
