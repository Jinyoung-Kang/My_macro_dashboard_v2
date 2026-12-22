package com.macrodash.web;

import com.macrodash.feature.auth.AccessPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 경로별 접근 정책 — 컨트롤러가 여는 모든 경로가 표에 있고, 운영 경로는 운영자만(ADR 0010).
 */
class AccessPolicyTest {

    @Test
    @DisplayName("컨트롤러가 여는 경로가 접근 정책 표와 정확히 같다 — 새 경로는 누구에게 열지 정해야 빌드가 통과한다")
    void everyRouteIsClassified() throws ClassNotFoundException {
        assertThat(AccessPolicy.routes().keySet()).containsExactlyInAnyOrderElementsOf(RouteInventoryTest.declaredRoutes());
    }

    @Test
    @DisplayName("수집을 일으키거나 내부 상태를 보여 주는 경로는 운영자만, 로그인·가입·재설정·헬스체크만 공개")
    void sensitiveRoutesAreOwnerOnly() {
        assertThat(AccessPolicy.required("POST", "/api/status/refresh")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("POST", "/api/status/run/fred_series")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("POST", "/api/ai/test")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("GET", "/api/status/public-apis")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("GET", "/api/macro/fred/T10Y2Y")).isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.required("GET", "/api/macro/fred/T10Y2Y/extra")).as("표에 없으면 로그인만")
                .isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.routes().entrySet().stream()
                .filter(entry -> entry.getValue() == AccessPolicy.Access.PUBLIC).map(java.util.Map.Entry::getKey))
                .containsExactlyInAnyOrder("GET /api/health", "POST /api/auth/login", "GET /api/auth/session",
                        "POST /api/auth/signup", "POST /api/auth/verify", "POST /api/auth/reset/request",
                        "POST /api/auth/reset/confirm");
    }

    @Test
    @DisplayName("모의 매매 경로는 모두 운영자만(ADR 0010·0018) — 시장 단위 조회·실행(?market·본문 market, 2단계 F1)은 경로가 같아 같은 정책")
    void paperRoutesAreOwnerOnly() {
        java.util.List<String> paper = AccessPolicy.routes().keySet().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/paper/")).toList();
        assertThat(paper).hasSizeGreaterThan(30);
        paper.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route)
                .isEqualTo(AccessPolicy.Access.OWNER));
        for (String path : java.util.List.of("/api/paper/overview", "/api/paper/status", "/api/paper/reviews",
                "/api/paper/reviews/2026-10-31", "/api/paper/notes", "/api/paper/decisions")) {
            assertThat(AccessPolicy.required("GET", path)).as("GET " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
        // 쓰기·실행 POST(F1b — 초기화·리스크 점검·수동 결정·출발·복기 실행·메모 쓰기, ADR 0030 — 미국 체결 비용 소급).
        for (String path : java.util.List.of("/api/paper/init", "/api/paper/run/risk", "/api/paper/run/decision",
                "/api/paper/run/initial-decision", "/api/paper/reviews/run", "/api/paper/notes",
                "/api/paper/admin/cost-backfill")) {
            assertThat(AccessPolicy.required("POST", path)).as("POST " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
    }

    @Test
    @DisplayName("실제 계좌 경로(/api/brokerage, ADR 0025)는 모두 운영자만이고 GET뿐이다 — 쓰기를 열려면 새 ADR과 이 시험을 일부러 고쳐야 한다")
    void brokerageRoutesAreOwnerOnlyAndGetOnly() throws ClassNotFoundException {
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/brokerage/")).toList();
        java.util.List<String> listed = AccessPolicy.routes().keySet().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/brokerage/")).toList();
        assertThat(declared).as("컨트롤러가 여는 실제 계좌 경로").contains("GET /api/brokerage/account");
        assertThat(listed).containsExactlyInAnyOrderElementsOf(declared);
        declared.forEach(route -> assertThat(route).as("읽기 전용").startsWith("GET "));
        listed.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route)
                .isEqualTo(AccessPolicy.Access.OWNER));
        assertThat(AccessPolicy.required("GET", "/api/brokerage/account")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("HEAD", "/api/brokerage/account")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 못 봄").isFalse();
    }

    @Test
    @DisplayName("문답 경로(/api/ask, ADR 0059·0060)는 모두 운영자만이다 — 모의 매매 기록과 유료 모델 호출, 실제 계좌·ISA의 읽기 전용 카드. 쓰기는 질문 하나뿐")
    void askRoutesAreOwnerOnly() throws ClassNotFoundException {
        java.util.function.Predicate<String> ask = route -> {
            String path = route.split(" ")[1];
            return path.equals("/api/ask") || path.startsWith("/api/ask/");
        };
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream().filter(ask).toList();
        java.util.List<String> listed = AccessPolicy.routes().keySet().stream().filter(ask).toList();
        assertThat(declared).as("컨트롤러가 여는 문답 경로").containsExactlyInAnyOrder("GET /api/ask/status", "POST /api/ask", "GET /api/ask/account");
        assertThat(listed).containsExactlyInAnyOrderElementsOf(declared);
        listed.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route).isEqualTo(AccessPolicy.Access.OWNER));
        assertThat(AccessPolicy.required("GET", "/api/ask/account")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("HEAD", "/api/ask/account")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 못 봄").isFalse();
    }

    @Test
    @DisplayName("시장 폭·금리 경로(ADR 0061)는 비공식 출처의 자료라 운영자만이고 읽기뿐이다")
    void unofficialMarketDataIsOwnerOnly() {
        for (String path : java.util.List.of("/api/sector/breadth", "/api/macro/rate-path")) {
            assertThat(AccessPolicy.routes()).containsEntry("GET " + path, AccessPolicy.Access.OWNER);
            assertThat(AccessPolicy.required("HEAD", path)).as("HEAD " + path).isEqualTo(AccessPolicy.Access.OWNER);
            assertThat(AccessPolicy.routes().keySet().stream().filter(route -> route.endsWith(" " + path)).toList()).as(path).containsExactly("GET " + path);
        }
    }

    @Test
    @DisplayName("보안 공지 경로(/api/security, ADR 0046)는 모두 운영자만이다 — 운영 환경의 실제 버전 목록을 보여 줌, 쓰기는 '확인함' 표시 둘뿐")
    void securityRoutesAreOwnerOnly() throws ClassNotFoundException {
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/security/")).toList();
        java.util.List<String> listed = AccessPolicy.routes().keySet().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/security/")).toList();
        assertThat(declared).as("컨트롤러가 여는 보안 공지 경로").containsExactlyInAnyOrder("GET /api/security/notices",
                "GET /api/security/notices/{nttId}", "GET /api/security/inventory",
                "POST /api/security/notices/{nttId}/ack", "DELETE /api/security/notices/{nttId}/ack");
        assertThat(listed).containsExactlyInAnyOrderElementsOf(declared);
        listed.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route).isEqualTo(AccessPolicy.Access.OWNER));
        for (String path : java.util.List.of("/api/security/notices", "/api/security/notices/72310", "/api/security/inventory")) {
            assertThat(AccessPolicy.required("GET", path)).as("GET " + path).isEqualTo(AccessPolicy.Access.OWNER);
            assertThat(AccessPolicy.required("HEAD", path)).as("HEAD " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
        for (String method : java.util.List.of("POST", "DELETE")) {
            assertThat(AccessPolicy.required(method, "/api/security/notices/72310/ack")).as(method + " ack").isEqualTo(AccessPolicy.Access.OWNER);
        }
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 못 봄").isFalse();
    }

    @Test
    @DisplayName("실제 매매 경로(/api/realtrade, ADR 0028)는 모두 운영자만 — 실제 주문 상태를 바꾸는 POST도, 상태·예상 목록 GET도")
    void realtradeRoutesAreOwnerOnly() throws ClassNotFoundException {
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/realtrade/")).toList();
        java.util.List<String> listed = AccessPolicy.routes().keySet().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/realtrade/")).toList();
        assertThat(declared).as("컨트롤러가 여는 실제 매매 경로").containsExactlyInAnyOrder("GET /api/realtrade/status",
                "GET /api/realtrade/preview", "POST /api/realtrade/enable", "POST /api/realtrade/disable",
                "POST /api/realtrade/update", "POST /api/realtrade/resume");
        assertThat(listed).containsExactlyInAnyOrderElementsOf(declared);
        listed.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route).isEqualTo(AccessPolicy.Access.OWNER));
        for (String path : java.util.List.of("/api/realtrade/status", "/api/realtrade/preview")) {
            assertThat(AccessPolicy.required("GET", path)).as("GET " + path).isEqualTo(AccessPolicy.Access.OWNER);
            assertThat(AccessPolicy.required("HEAD", path)).as("HEAD " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
        for (String path : java.util.List.of("/api/realtrade/enable", "/api/realtrade/disable", "/api/realtrade/update",
                "/api/realtrade/resume")) {
            assertThat(AccessPolicy.required("POST", path)).as("POST " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 못 씀").isFalse();
    }

    @Test
    @DisplayName("ISA 계좌 경로(/api/manual/isa, ADR 0029)는 모두 운영자만 — 다른 증권사 실제 계좌의 잔고 GET도, 시작·잔고 고침·확인·건너뜀·되돌림 POST도")
    void manualAccountRoutesAreOwnerOnly() throws ClassNotFoundException {
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/manual/")).toList();
        java.util.List<String> listed = AccessPolicy.routes().keySet().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/manual/")).toList();
        assertThat(declared).as("컨트롤러가 여는 ISA 계좌 경로").containsExactlyInAnyOrder("GET /api/manual/isa", "POST /api/manual/isa/start",
                "POST /api/manual/isa/balance/total", "POST /api/manual/isa/balance/commission", "POST /api/manual/isa/positions",
                "POST /api/manual/isa/positions/{symbol}/delete", "POST /api/manual/isa/instructions/apply", "POST /api/manual/isa/instructions/{id}/skip",
                "POST /api/manual/isa/stop-instructions/{id}/skip", "POST /api/manual/isa/trades", "POST /api/manual/isa/trades/{id}/undo",
                "POST /api/manual/isa/trades/{id}");
        assertThat(listed).containsExactlyInAnyOrderElementsOf(declared);
        listed.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route).isEqualTo(AccessPolicy.Access.OWNER));
        assertThat(AccessPolicy.required("GET", "/api/manual/isa")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("HEAD", "/api/manual/isa")).isEqualTo(AccessPolicy.Access.OWNER);
        for (String path : java.util.List.of("/api/manual/isa/start", "/api/manual/isa/balance/total", "/api/manual/isa/balance/commission",
                "/api/manual/isa/positions", "/api/manual/isa/positions/005930/delete", "/api/manual/isa/instructions/apply",
                "/api/manual/isa/instructions/7/skip", "/api/manual/isa/trades", "/api/manual/isa/trades/7/undo", "/api/manual/isa/trades/7")) {
            assertThat(AccessPolicy.required("POST", path)).as("POST " + path).isEqualTo(AccessPolicy.Access.OWNER);
        }
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 못 봄").isFalse();
    }

    @Test
    @DisplayName("정보 검색 경로(/api/search, ADR 0041 결정 2·9, 계약 §7-8의 연결 보강 포함)는 회원 — 운영자 전용 줄과 글·논평 탭은 서비스가 거르고, 매체 제외 더하기·지우기와 AI 요약(계약 §9-6)·본문 보기와 그 번역(ADR 0043)만 운영자")
    void searchRoutesAreMember() throws ClassNotFoundException {
        java.util.List<String> declared = RouteInventoryTest.declaredRoutes().stream()
                .filter(route -> route.split(" ")[1].startsWith("/api/search/")).toList();
        java.util.List<String> owner = java.util.List.of("POST /api/search/excludes", "DELETE /api/search/excludes/{id}",
                "POST /api/search/summary", "POST /api/search/article", "POST /api/search/article/translate");
        assertThat(declared).containsExactlyInAnyOrder("GET /api/search/suggest", "GET /api/search/resolve",
                "GET /api/search/entity", "GET /api/search/feed", "GET /api/search/recent", "GET /api/search/watch",
                "POST /api/search/watch", "DELETE /api/search/watch/{id}", "PATCH /api/search/watch/{id}", "POST /api/search/watch/{id}/seen",
                "GET /api/search/excludes", "POST /api/search/excludes", "DELETE /api/search/excludes/{id}",
                "GET /api/search/links", "POST /api/search/summary", "POST /api/search/article", "POST /api/search/article/translate");
        declared.forEach(route -> assertThat(AccessPolicy.routes().get(route)).as(route)
                .isEqualTo(owner.contains(route) ? AccessPolicy.Access.OWNER : AccessPolicy.Access.MEMBER));
        for (String path : java.util.List.of("/api/search/suggest", "/api/search/resolve", "/api/search/entity", "/api/search/feed",
                "/api/search/recent", "/api/search/watch", "/api/search/excludes", "/api/search/links")) {
            assertThat(AccessPolicy.required("GET", path)).as("GET " + path).isEqualTo(AccessPolicy.Access.MEMBER);
            assertThat(AccessPolicy.required("HEAD", path)).as("HEAD " + path).isEqualTo(AccessPolicy.Access.MEMBER);
        }
        assertThat(AccessPolicy.required("POST", "/api/search/watch")).isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.required("DELETE", "/api/search/watch/12")).isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.required("PATCH", "/api/search/watch/12")).isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.required("POST", "/api/search/watch/12/seen")).isEqualTo(AccessPolicy.Access.MEMBER);
        assertThat(AccessPolicy.required("POST", "/api/search/excludes")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("DELETE", "/api/search/excludes/3")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("POST", "/api/search/summary")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.allows(AccessPolicy.Access.MEMBER, "MEMBER", "FREE")).as("무료 회원도 부름").isTrue();
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).as("유료 회원도 제외 목록·AI 요약은 못 씀").isFalse();
    }

    @Test
    @DisplayName("운영자는 모든 등급 경로를, 무료 회원은 운영·유료 경로를 못 쓴다")
    void allows() {
        assertThat(AccessPolicy.allows(AccessPolicy.Access.OWNER, "MEMBER", "PRO")).isFalse();
        assertThat(AccessPolicy.allows(AccessPolicy.Access.PRO, "MEMBER", "FREE")).isFalse();
        assertThat(AccessPolicy.allows(AccessPolicy.Access.PRO, "MEMBER", "PRO")).isTrue();
        assertThat(AccessPolicy.allows(AccessPolicy.Access.PRO, "OWNER", "FREE")).isTrue();
    }

    @Test
    @DisplayName("HEAD는 같은 경로의 GET과 같은 접근을 요구한다 — 스프링이 HEAD를 GET 처리기로 돌린다(QA-017)")
    void headFollowsGetPolicy() {
        AccessPolicy.routes().keySet().stream().filter(route -> route.startsWith("GET ")).forEach(route -> {
            String path = route.substring(4).replaceAll("\\{[^}]+}", "x");
            assertThat(AccessPolicy.required("HEAD", path)).as("HEAD " + path)
                    .isEqualTo(AccessPolicy.required("GET", path));
        });
        assertThat(AccessPolicy.required("HEAD", "/api/status")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("HEAD", "/api/admin/users")).isEqualTo(AccessPolicy.Access.OWNER);
        assertThat(AccessPolicy.required("HEAD", "/api/kr/stock-flows")).isEqualTo(AccessPolicy.Access.PRO);
    }

    @Test
    @DisplayName("유료 경로: AI 리포트·종목별 수급·13F 신규 매수·포트폴리오 위험. 사용자 관리는 운영자만")
    void paidAndAdminRoutes() {
        for (String route : java.util.List.of("POST /api/ai/report", "GET /api/kr/stock-flows",
                "GET /api/sec13f/new-buys", "GET /api/guru/risk")) {
            String[] parts = route.split(" ");
            assertThat(AccessPolicy.required(parts[0], parts[1])).as(route).isEqualTo(AccessPolicy.Access.PRO);
        }
        assertThat(AccessPolicy.required("POST", "/api/admin/users/7")).isEqualTo(AccessPolicy.Access.OWNER);
    }
}
