package com.macrodash.feature.auth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 경로마다 누가 부를 수 있는가 — 표 하나(ADR 0010).
 *
 * <p>모든 경로를 <b>빠짐없이</b> 적습니다. 기본값을 두지 않는 이유: 새 경로가 생겼을 때 조용히 "로그인한 누구나"로
 * 열리면, 운영 기능이나 유료 기능이 의도치 않게 공개됩니다. 컨트롤러 경로 목록과 이 표를 대조하는 테스트
 * ({@code AccessPolicyTest})가 빠진 경로를 빌드에서 막습니다. 표에 없는 경로(404가 될 요청)는 로그인만 요구합니다.
 *
 * <p>같은 경로 안의 범위 제한(무료는 최근 30건 등)은 이 표가 아니라 서비스가 사용자 등급을 받아 처리합니다.
 * 이 표는 "부를 수 있나"만 정합니다.
 */
public final class AccessPolicy {

    private AccessPolicy() {
    }

    public enum Access {
        /** 로그인 없이. */
        PUBLIC,
        /** 로그인한 누구나(무료 포함). */
        MEMBER,
        /** 유료 등급(운영자 포함). */
        PRO,
        /** 운영자만 — 수집을 일으키거나, 내부 상태·키 설정 여부를 보여 주거나, 유료 AI를 부르는 경로. */
        OWNER
    }

    private record Rule(String method, Pattern path, Access access) {
    }

    /** "메서드 경로" → 접근. 경로의 {이름}은 한 조각과 맞습니다. */
    static final Map<String, Access> ROUTES = new LinkedHashMap<>();

    static {
        public_("GET /api/health", "POST /api/auth/login", "GET /api/auth/session",
                "POST /api/auth/signup", "POST /api/auth/verify", "POST /api/auth/reset/request",
                "POST /api/auth/reset/confirm");
        member("POST /api/auth/logout", "POST /api/auth/logout-all", "GET /api/auth/sessions",
                "POST /api/auth/password", "POST /api/auth/delete");

        // 매크로 · 순유동성 · 로테이션
        member("GET /api/macro/overview", "GET /api/macro/risk", "GET /api/macro/advanced",
                "GET /api/macro/usdkrw", "GET /api/macro/fx", "GET /api/macro/fx/options",
                "GET /api/macro/scraped", "GET /api/macro/spread", "GET /api/macro/fred/{seriesId}",
                "GET /api/macro/ticker", "GET /api/liquidity",
                "GET /api/sector/rotation", "GET /api/sector/momentum");
        // 13F · 기관 스타일 · 스코어카드
        member("GET /api/sec13f/institutions", "GET /api/sec13f/portfolio", "GET /api/sec13f/consensus",
                "GET /api/guru/profiles", "GET /api/guru/similarity",
                "GET /api/guru/holders", "GET /api/stock/universe", "GET /api/stock/scorecard");
        // 유료 — 심화 분석(신규 매수 교집합·포트폴리오 위험)
        pro("GET /api/sec13f/new-buys", "GET /api/guru/risk");
        // COT · 파생 · 레이더 · 투자자별 매매 · 공공 API
        member("GET /api/cot/assets", "GET /api/cot/overview", "GET /api/cot/asset", "GET /api/cot/extremes",
                "GET /api/krx/futures", "GET /api/krx/investor-trend", "GET /api/krx/intraday",
                "GET /api/krx/oi-trend", "GET /api/krx/spot-futures",
                "GET /api/radar/options", "GET /api/radar/ranking", "GET /api/radar/consensus",
                "GET /api/radar/history",
                "GET /api/kr/investor-flows", "GET /api/calendar/kr-holidays",
                "GET /api/kr/fundamentals", "GET /api/kr/market-totals");
        // 상관 · 국면 · 사건 뒤 반응(ADR 0054) · 원본 텍스트
        member("GET /api/analytics/series", "GET /api/analytics/correlation", "GET /api/analytics/regime",
                "GET /api/analytics/regime/log", "GET /api/analytics/regime/track-record",
                "GET /api/analytics/event-reaction/options", "GET /api/analytics/event-reaction", "GET /api/snapshot/text");
        // AI (조회) · 토스 공개 시세
        member("GET /api/ai/engines", "GET /api/ai/report-types",
                "GET /api/ai/toss/exchange-rate", "GET /api/ai/toss/indices");
        // 유료 — 종목별 투자자 매매 이력, AI 리포트(유료 API, 하루 한도는 UsageService)
        pro("GET /api/kr/stock-flows", "POST /api/ai/report");
        // 검색 상세 화면 — 외부 정보(시세·뉴스·종목 찾기, 수집기 실시간 조회)는 회원, AI 요약(유료 API, 하루 한도)은 유료
        member("GET /api/detail/quote", "GET /api/detail/news", "GET /api/detail/symbols");
        pro("POST /api/detail/summary");
        // 화면 실시간 시세(ADR 0024 — 모의 매매 장중 카드·보유 표·종목 상세, 저장하지 않는 외부 조회 — 상세 시세와 같은 등급)
        member("GET /api/live/prices", "GET /api/live/prices/stream");
        // 정보 검색(ADR 0041 결정 2 — 상세 뉴스와 같은 회원). 운영자 전용 줄(수집 글·거장 견해·속보)과 글·논평 탭은 SearchService가
        // CurrentUser.isOwner()로 거르고, 데모·store_only는 외부를 부르지 않음. 연결 보강(links — 내부자 명단·법인 관계, 계약 §7-5)은 중계만
        member("GET /api/search/suggest", "GET /api/search/resolve", "GET /api/search/entity", "GET /api/search/feed",
                "GET /api/search/links");
        // 정보 검색 첫 화면·관심 대상(ADR 0041 결정 9) — 회원. 자기 줄만(남의 것 404), 상한 회원 10·운영자 50·서버 100은 SearchWatchService,
        // 데모의 등록·지우기·봤음·별칭과 알림 바꾸기(POST·DELETE·PATCH)는 데모 쓰기 금지 규칙이 막음(store_only의 등록·바꾸기는 서비스가 403).
        // 매체 제외 목록은 회원이 읽고 더하기·지우기는 운영자만
        member("GET /api/search/recent", "GET /api/search/watch", "POST /api/search/watch", "DELETE /api/search/watch/{id}",
                "PATCH /api/search/watch/{id}", "POST /api/search/watch/{id}/seen", "GET /api/search/excludes");
        owner("POST /api/search/excludes", "DELETE /api/search/excludes/{id}");
        // 13F 즐겨찾기 기관(ADR 0048) — 목록 읽기는 기관 목록(회원)에 함께 오고, 이름 검색·더하기·지우기는 운영자만.
        owner("GET /api/sec13f/favorites/search", "POST /api/sec13f/favorites", "PATCH /api/sec13f/favorites/{cik}",
                "DELETE /api/sec13f/favorites/{cik}");
        // 정보 검색 AI 요약(계약 §9-6) — 운영자만(유료 모델·번역과 함께 세는 하루 글자 상한). 데모의 POST는 데모 쓰기 금지 규칙이 먼저 막음
        owner("POST /api/search/summary");
        // 정보 검색 본문 보기(ADR 0043) — 운영자만(누를 때 외부 기사 한 건을 받음: 저작권·비용 — 번역·AI 요약과 같은 결정). 본문 번역도 저장하지 않음.
        // 데모의 POST는 데모 쓰기 금지 규칙이 먼저 막음
        owner("POST /api/search/article", "POST /api/search/article/translate");

        // 알림 — 규칙·알림함(등급별 규칙 수와 종류는 AlertService가 제한)
        member("GET /api/alerts/rules", "POST /api/alerts/rules", "POST /api/alerts/rules/{id}",
                "DELETE /api/alerts/rules/{id}", "GET /api/alerts/inbox", "GET /api/alerts/unread-count",
                "POST /api/alerts/inbox/read");

        // 운영 — 수집을 일으키거나 내부 상태·키 설정 여부를 보여 줌
        owner("GET /api/status", "GET /api/status/issues", "GET /api/status/tasks", "GET /api/status/history",
                "POST /api/status/refresh", "POST /api/status/run/{taskName}", "GET /api/status/public-apis",
                "POST /api/verification", "GET /api/radar/diagnostics", "GET /api/ai/toss/diagnostics",
                "POST /api/ai/test");
        // 경제 캘린더 — 차단 통과 수집 계층으로 받은 자료(ADR 0026). 운영자 한 명만 보는 화면이라는 조건(DATA_SOURCES §5)이라 회원에게 열지 않음
        owner("GET /api/macro/econ-calendar");
        // 시장 폭·금리 경로(ADR 0061) — 비공식 출처(TradingView·Yahoo)로 받은 자료라 경제 캘린더와 같은 까닭으로 회원에게 열지 않음. 저장본만 읽음
        owner("GET /api/sector/breadth", "GET /api/macro/rate-path");
        // 문답(ADR 0059) — 모의 매매 기록을 읽고 운영자 키로 유료 모델을 부름(하루 상한). 계좌 카드(ADR 0060)는 실제 계좌·ISA의 값을 읽기만 함(토스를 부르지 않음)
        owner("GET /api/ask/status", "POST /api/ask", "GET /api/ask/account");
        // 정보 수집(사이드바 '정보 수집', ADR 0035·0036) — 운영자 화면 전용, 저장본·수집기 상태만 읽음
        owner("GET /api/info/catalog", "GET /api/info/mechanism", "GET /api/info/items", "GET /api/info/items/{id}",
                "GET /api/info/headlines", "GET /api/info/sources", "GET /api/info/flows", "GET /api/info/gurus", "GET /api/info/krx");
        // 정보 수집 글의 한국어 번역(ADR 0037) — 유료 API(Claude Haiku)를 부르고 번역을 저장함. 수집은 일으키지 않음
        owner("POST /api/info/translate");
        // 보안 공지(메뉴 더보기 '보안 공지', ADR 0046) — 운영자 화면 전용, 수집기가 받아 둔 공지·서버 버전 목록(운영 환경의 실제 버전)을 읽기만 함. 쓰기 경로 없음
        owner("GET /api/security/notices", "GET /api/security/notices/{nttId}", "GET /api/security/inventory",
                "POST /api/security/notices/{nttId}/ack", "DELETE /api/security/notices/{nttId}/ack");
        // 사용자 관리
        owner("GET /api/admin/users", "POST /api/admin/users", "POST /api/admin/users/{id}", "GET /api/admin/audit");
        // 실제 계좌(토스증권, ADR 0025) — 운영자 개인 자산을 읽기만 함(주문 경로 없음, 저장하지 않음, 운영자의 토스 키로 외부 조회)
        owner("GET /api/brokerage/account");
        // 실제 매매(토스증권, ADR 0028) — 운영자의 실제 계좌가 모의 한국 책을 따라 주문함(돈이 움직임). 켜기류는 확인 글자 + 비밀번호, 끄기는 늘 받음
        owner("GET /api/realtrade/status", "GET /api/realtrade/preview", "POST /api/realtrade/enable",
                "POST /api/realtrade/disable", "POST /api/realtrade/update", "POST /api/realtrade/resume");
        // ISA 계좌(ADR 0029·0034) — 연결되지 않은 다른 증권사 계좌의 잔고와 다음 매매 지시(주문 없음). 실제 돈의 잔고라 운영자만, 장부 쓰기는 비밀번호 없음
        owner("GET /api/manual/isa", "POST /api/manual/isa/start", "POST /api/manual/isa/balance/total",
                "POST /api/manual/isa/balance/commission", "POST /api/manual/isa/positions", "POST /api/manual/isa/positions/{symbol}/delete",
                "POST /api/manual/isa/instructions/apply", "POST /api/manual/isa/instructions/{id}/skip", "POST /api/manual/isa/stop-instructions/{id}/skip",
                "POST /api/manual/isa/trades", "POST /api/manual/isa/trades/{id}/undo",
                "POST /api/manual/isa/trades/{id}");
        // 모의 매매 — 운영자 한 사람의 실험 장부. 초기화·리셋·리스크 실행·트랙레코드 재계산·결정·시작이 장부를 바꾸고,
        //    Claude 책의 결정·미리보기·시작은 운영자 키로 Claude를 부름(비용). 설정은 실험 조건을 바꿈
        owner("GET /api/paper/overview", "GET /api/paper/live", "GET /api/paper/status", "GET /api/paper/names",
                "GET /api/paper/books/{code}/positions",
                "GET /api/paper/books/{code}/orders", "GET /api/paper/books/{code}/fills",
                "GET /api/paper/books/{code}/nav", "GET /api/paper/books/{code}/execution", "POST /api/paper/init",
                "POST /api/paper/books/{code}/status",
                "POST /api/paper/books/{code}/reset", "POST /api/paper/books/{code}/restart-at-start-close",
                "POST /api/paper/run/kr-claude2-start",
                "POST /api/paper/corp-holds/release",
                "POST /api/paper/run/risk", "POST /api/paper/admin/cost-backfill", "GET /api/paper/track-record",
                "POST /api/paper/run/rerank", "GET /api/paper/decisions", "GET /api/paper/decisions/{id}",
                "POST /api/paper/run/decision", "POST /api/paper/run/initial-decision", "POST /api/paper/run/intraday",
                "GET /api/paper/settings", "POST /api/paper/settings", "GET /api/paper/settings/history");
        //    한국 규칙 계좌 되돌아보기(ADR 0055) — 모의 장부의 재선정 주기 요약(읽기만, 실제 계좌가 따르는 계좌의 종목)
        owner("GET /api/paper/rules-lookback");
        //    투자 OS 프레임·메모(단계 3b) — 프레임 판·제안 승인이 Claude 책의 시스템 프롬프트를 바꾸고, 제안은 Claude를 부름(비용)
        owner("GET /api/paper/framework", "GET /api/paper/framework/versions/{version}", "POST /api/paper/framework",
                "GET /api/paper/framework/proposals", "POST /api/paper/framework/proposals",
                "POST /api/paper/framework/proposals/{id}/approve", "POST /api/paper/framework/proposals/{id}/reject",
                "GET /api/paper/notes", "POST /api/paper/notes", "DELETE /api/paper/notes/{id}");
        //    프레임 그래프(ADR 0057) — 프레임 본문 옆의 분류·링크·주제 요약과 노드별 인용 수. 펼치기를 켠 계좌가 있으면 저장이 그 계좌의 입력을 바꿈
        owner("GET /api/paper/framework/graph", "POST /api/paper/framework/graph");
        //    주간 복기(2단계 D) — 지난 결정과 그 뒤 가격의 대조, 수동 실행은 Claude를 부름(비용)·프레임 제안을 낼 수 있음(승인은 위 경로)
        owner("GET /api/paper/reviews", "GET /api/paper/reviews/{weekEnding}", "POST /api/paper/reviews/run");
    }

    private static final List<Rule> RULES = new ArrayList<>();

    static {
        ROUTES.forEach((route, access) -> {
            String[] parts = route.split(" ", 2);
            String regex = Pattern.quote(parts[1]).replaceAll("\\{[^}]+}", "\\\\E[^/]+\\\\Q");
            RULES.add(new Rule(parts[0], Pattern.compile(regex), access));
        });
    }

    private static void public_(String... routes) {
        put(Access.PUBLIC, routes);
    }

    private static void member(String... routes) {
        put(Access.MEMBER, routes);
    }

    private static void pro(String... routes) {
        put(Access.PRO, routes);
    }

    private static void owner(String... routes) {
        put(Access.OWNER, routes);
    }

    private static void put(Access access, String... routes) {
        for (String route : routes) {
            if (ROUTES.put(route, access) != null) {
                throw new IllegalStateException("접근 정책에 같은 경로가 두 번: " + route);
            }
        }
    }

    /**
     * 이 요청에 필요한 접근. 표에 없으면(404가 될 요청) 로그인만 요구합니다.
     *
     * <p>HEAD는 같은 경로의 GET으로 봅니다 — 스프링은 HEAD를 GET 처리기로 돌리므로, 따로 보면 표에 없는 요청(로그인만)이
     * 되어 무료 회원이 운영자·유료 GET 처리기를 실행했습니다(QA-017).
     */
    public static Access required(String method, String path) {
        String effective = "HEAD".equalsIgnoreCase(method) ? "GET" : method;
        for (Rule rule : RULES) {
            if (rule.method().equalsIgnoreCase(effective) && rule.path().matcher(path).matches()) {
                return rule.access();
            }
        }
        return Access.MEMBER;
    }

    /** 이 사용자가 그 접근을 만족하는가. */
    public static boolean allows(Access required, String role, String tier) {
        return switch (required) {
            case PUBLIC, MEMBER -> true;
            case PRO -> "OWNER".equals(role) || "PRO".equals(tier);
            case OWNER -> "OWNER".equals(role);
        };
    }

    /** 표에 적힌 경로 전체(테스트·문서용, 읽기 전용). */
    public static Map<String, Access> routes() {
        return java.util.Collections.unmodifiableMap(ROUTES);
    }
}
