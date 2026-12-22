package com.macrodash.web;

import com.macrodash.feature.auth.PasswordHasher;
import com.macrodash.store.UserStore;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 문답 경로의 권한과 길(실제 PostgreSQL 필요) — 회원은 403, 운영자는 200. 문답은 켜고 AI 키만 비워, 외부(유료) 호출 없이 '설정 안 됨'으로 끝납니다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@TestPropertySource(properties = {
        "spring.datasource.url=${TEST_DATABASE_URL:jdbc:postgresql://localhost:5432/macrodash_test}",
        "dashboard.password=test-password",
        "dashboard.owner-email=" + AskIntegrationTest.OWNER,
        "dashboard.read-mode=store_only",
        "dashboard.collector-url=http://localhost:1",
        "dashboard.ai.anthropic-api-key=", "dashboard.ai.nvidia-api-key=", "dashboard.ai.cerebras-api-key=",
        "dashboard.ai.cloudflare-account-id=", "dashboard.ai.cloudflare-api-token=", "dashboard.ai.gemini-api-key=",
        "dashboard.scheduler.enabled=false",
        "dashboard.paper.enabled=false",
        "dashboard.paper.kr.start-date=",
        "dashboard.ask.enabled=true"
})
class AskIntegrationTest {

    static final String OWNER = "owner@test.local";
    static final String MEMBER = "member@test.local";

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
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).as("테스트 전용 DB에서만").endsWith("_test");
        for (Map.Entry<String, String> user : Map.of(OWNER, "OWNER", MEMBER, "MEMBER").entrySet()) {
            if (users.findByEmail(user.getKey()).isEmpty()) {
                users.insert(user.getKey(), hasher.hash("test-password"), user.getValue(), "FREE", true);
            }
        }
    }

    private HttpHeaders login(String email) {
        ResponseEntity<String> response = rest.postForEntity(url("/api/auth/login"), Map.of("email", email, "password", "test-password"), String.class);
        HttpHeaders headers = new HttpHeaders();
        headers.add(HttpHeaders.COOKIE, response.getHeaders().getFirst(HttpHeaders.SET_COOKIE).split(";", 2)[0]);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private String url(String path) {
        return "http://localhost:" + port + path;
    }

    private ResponseEntity<JsonNode> call(HttpMethod method, String path, Object body, HttpHeaders headers) {
        return rest.exchange(url(path), method, new HttpEntity<>(body, headers), JsonNode.class);
    }

    @Test
    @DisplayName("회원은 상태도 질문도 403(required=OWNER)이고, 로그인 전에는 401이다")
    void membersAreRefused() {
        HttpHeaders member = login(MEMBER);
        ResponseEntity<JsonNode> status = call(HttpMethod.GET, "/api/ask/status", null, member);
        assertThat(status.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(status.getBody().path("required").asString()).isEqualTo("OWNER");
        assertThat(call(HttpMethod.POST, "/api/ask", Map.of("question", "오늘 왜 안 샀어?"), member).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.GET, "/api/ask/status", null, new HttpHeaders()).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("운영자는 200 — 키가 없으면 not_configured, 계좌 질문은 account_question이고 둘 다 세지 않는다. 빈 질문은 400이다")
    void ownerGetsAnswers() {
        HttpHeaders owner = login(OWNER);
        ResponseEntity<JsonNode> status = call(HttpMethod.GET, "/api/ask/status", null, owner);
        assertThat(status.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(status.getBody().path("available").asBoolean(true)).isFalse();
        assertThat(status.getBody().path("reason").asString()).isEqualTo("not_configured");
        int used = status.getBody().path("quota").path("used").asInt();

        ResponseEntity<JsonNode> answer = call(HttpMethod.POST, "/api/ask", Map.of("question", "오늘 왜 안 샀어?"), owner);
        assertThat(answer.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(answer.getBody().path("reason").asString()).isEqualTo("not_configured");
        ResponseEntity<JsonNode> account = call(HttpMethod.POST, "/api/ask", Map.of("question", "토스 계좌 잔고 얼마야?"), owner);
        assertThat(account.getBody().path("reason").asString()).isEqualTo("account_question");
        assertThat(account.getBody().path("quota").path("used").asInt()).isEqualTo(used);
        assertThat(call(HttpMethod.POST, "/api/ask", Map.of("question", " "), owner).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
