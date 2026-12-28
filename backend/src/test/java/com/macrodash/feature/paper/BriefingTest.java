package com.macrodash.feature.paper;

import com.macrodash.analytics.CarriedConditions;
import com.macrodash.analytics.FigureCheck;
import com.macrodash.analytics.KrxCalendar;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.analytics.UsMarketCalendar;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.DecisionSummary;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Position;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 마감 브리핑의 순수 부분({@link Briefing}, ADR 0039): 설정 읽기, 사실 조립(없는 값은 null·조건은 코드가 매김·장부가 뒤처진 계좌의 참고), 글 만들기
 * (사실 줄 + 의견, 의견이 없으면 사실만), 응답 스키마.
 */
class BriefingTest {

    private static final LocalDate SESSION = LocalDate.of(2026, 11, 12);
    private static final LocalDate PREVIOUS = LocalDate.of(2026, 11, 11);
    private static final Instant CLOSE = Instant.parse("2026-11-12T21:00:00Z");
    private static final Instant NOW = Instant.parse("2026-11-12T21:30:00Z");
    /** 마감 뒤 관측치를 받은 때(뉴욕 16:15:40 — 서울로는 다음 날 새벽이라 두 시장 모두 그 세션 종가가 나온 뒤). */
    private static final Instant SEEN = Instant.parse("2026-11-12T21:15:40Z");
    private static final TradingCalendar NYSE = UsMarketCalendar.CALENDAR;
    private static final TradingCalendar KRX = new KrxCalendar(KrPaperMarket.holidaysByYear(KrFixtures.holidaysPayload(2026, 2027)), List.of(),
            Map.of());

    private static JsonNode card(String key, String name, Double price, Double pct) {
        ObjectNode node = MAPPER.createObjectNode().put("key", key).put("name", name);
        node.put("price", price);
        node.put("pct", pct);
        return node;
    }

    private static Position position(String code, String ticker, int qty, double avgCost, Double last) {
        return position(code, ticker, qty, avgCost, last, last == null ? null : SEEN);
    }

    private static Position position(String code, String ticker, int qty, double avgCost, Double last, Instant at) {
        return new Position(code, ticker, qty, avgCost, PREVIOUS, CLOSE, avgCost, null, last, at, false, null, 0, null);
    }

    private static List<Briefing.BookData> books() {
        Book claude = new Book(PaperBooks.CLAUDE, PaperBooks.KIND_CLAUDE, "Claude 계좌", 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        Book rules = new Book(PaperBooks.RULES, PaperBooks.KIND_RULES, "규칙 계좌", 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        List<NavRow> nav = List.of(new NavRow(PaperBooks.CLAUDE, PREVIOUS, 100_000, 60_000, 40_000, 40.0, true),
                new NavRow(PaperBooks.CLAUDE, SESSION, 99_000, 55_000, 44_000, 44.444, true));
        Fill stopFill = new Fill(1, 7, PaperBooks.CLAUDE, "AAA", "SELL", 5, 108.12345, 108.2, 2.5, 540.6, CLOSE, SESSION, "YAHOO", false, CLOSE);
        Order pending = new Order(9, PaperBooks.CLAUDE, 5L, "BBB", "BUY", null, 10.0, null, "AT_MINUTE", "CLAUDE", PaperBooks.ORDER_PENDING,
                null, null, SESSION, NOW, null, null, LocalTime.of(9, 40));
        DecisionSummary decision = new DecisionSummary(5, PaperBooks.CLAUDE, PREVIOUS, RuleBookService.SCHEDULED, CLOSE, "OK",
                "claude-sonnet-5-5", 15, 26, PREVIOUS, 45.0, "금리 부담으로 노출을 줄인다", null, true, 1, 0);
        List<CarriedConditions.Condition> conditions = List.of(
                new CarriedConditions.Condition("us10y", CarriedConditions.ABOVE, 5.1, "노출 축소 검토"),
                new CarriedConditions.Condition("AAA", CarriedConditions.BELOW, 100.0, "매도 검토", "AAA"),
                new CarriedConditions.Condition("cpi", CarriedConditions.ABOVE, 3.0, "직접 확인"));
        Briefing.BookData one = new Briefing.BookData(claude, new BookState(PaperBooks.CLAUDE, 55_000, 99_000, 44_000, 44.444, CLOSE, CLOSE,
                SESSION, CLOSE), nav, List.of(position(PaperBooks.CLAUDE, "AAA", 10, 100, 110.0), position(PaperBooks.CLAUDE, "ZZZ", 0, 50, 51.0),
                position(PaperBooks.CLAUDE, "NOP", 3, 20, null)), List.of(stopFill), List.of(7L), List.of(pending), List.of(decision), conditions);
        // 규칙 계좌 — 장부가 그 세션을 아직 처리하지 않음(순자산 줄이 전날까지).
        Briefing.BookData two = new Briefing.BookData(rules, new BookState(PaperBooks.RULES, 101_000, 101_000, 0, 0, CLOSE, CLOSE, PREVIOUS,
                CLOSE), List.of(new NavRow(PaperBooks.RULES, PREVIOUS, 101_000, 101_000, 0, 0, true)), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of());
        return List.of(one, two);
    }

    private static JsonNode facts(boolean korea) {
        List<JsonNode> macro = List.of(card("us10y", "미 10년", 5.125, 0.5), card("sp500", "S&P 500", 6800.12, -1.23),
                card("gold", "금", null, null), card("vix", "VIX", 20.0, 3.0));
        return facts(macro, books(), korea);
    }

    private static JsonNode facts(List<JsonNode> macro, List<Briefing.BookData> books, boolean korea) {
        return facts(macro, books, SESSION, null, korea);
    }

    /** 작업({@link PaperBriefingJob})과 같은 차례 — 종목 가격을 고르고({@link Briefing#prices}) 사실을 만듦. */
    private static JsonNode facts(List<JsonNode> macro, List<Briefing.BookData> books, LocalDate session, JsonNode watch, boolean korea) {
        PaperMarket market = korea ? KrPaperMarket.INSTANCE : UsPaperMarket.INSTANCE;
        return MAPPER.valueToTree(Briefing.facts(market.code(), session, PREVIOUS, CLOSE, NOW, macro, null, books,
                Briefing.prices(market, korea ? KRX : NYSE, session, books, watch, korea), korea));
    }

    @Test
    @DisplayName("설정: 기본은 꺼짐·마감 30분 뒤 — 키가 없거나 형이 틀리거나 범위 밖(0~480)이면 꺼짐·기본 분, 시장별로 따로 읽음")
    void settings() {
        assertThat(Briefing.Settings.from(null, false)).isEqualTo(new Briefing.Settings(false, 30));
        ObjectNode body = MAPPER.createObjectNode();
        body.set("briefing", MAPPER.valueToTree(Briefing.defaultsBody()));
        assertThat(Briefing.Settings.from(body, false)).isEqualTo(new Briefing.Settings(false, 30));
        ((ObjectNode) body.get("briefing")).put("enabled", true).put("afterCloseMinutes", 45);
        body.putObject("kr").putObject("briefing").put("enabled", "true").put("afterCloseMinutes", 481);
        assertThat(Briefing.Settings.from(body, false)).isEqualTo(new Briefing.Settings(true, 45));
        assertThat(Briefing.Settings.from(body, true)).as("글자 true·범위 밖 분").isEqualTo(new Briefing.Settings(false, 30));
        ((ObjectNode) body.get("kr").get("briefing")).put("enabled", true).put("afterCloseMinutes", 330);
        assertThat(Briefing.Settings.from(body, true)).isEqualTo(new Briefing.Settings(true, 330));
    }

    @Test
    @DisplayName("사실: 매크로 카드는 정한 순서·정한 키만(값이 없으면 null), 계좌는 그 세션 순자산·일 변화·노출·보유(수량 0 제외)·체결(스탑 표시)·대기 주문·"
            + "그 세션 결정, 남긴 조건은 코드가 카드·보유 가격으로 매김 — 순자산 줄이 없는 계좌는 직전 값과 참고 한 줄(0으로 채우지 않음)")
    void factsAreBuiltByCode() {
        JsonNode facts = facts(false);
        assertThat(facts.get("market").asString()).isEqualTo("US");
        assertThat(facts.get("session").asString()).isEqualTo("2026-11-12");
        assertThat(facts.get("macro")).extracting(c -> c.get("key").asString()).as("US_MACRO 순서 — 목록에 없는 vix는 뺌")
                .containsExactly("sp500", "us10y", "gold");
        assertThat(facts.get("macro").get(2).get("price").isNull()).isTrue();

        JsonNode claude = facts.get("books").get(0);
        assertThat(claude.get("nav").asDouble()).isEqualTo(99_000.0);
        assertThat(claude.get("navDate").asString()).isEqualTo("2026-11-12");
        assertThat(claude.get("dayPct").asDouble()).isEqualTo(-1.0);
        assertThat(claude.get("exposurePct").asDouble()).isEqualTo(44.44);
        assertThat(claude.get("positionCount").asInt()).isEqualTo(2);
        assertThat(claude.get("positions")).extracting(p -> p.get("ticker").asString()).containsExactly("AAA", "NOP");
        assertThat(claude.get("positions").get(0).get("weightPct").asDouble()).isEqualTo(1.11);
        assertThat(claude.get("positions").get(0).get("unrealizedPct").asDouble()).isEqualTo(10.0);
        assertThat(claude.get("positions").get(1).get("weightPct").isNull()).as("마지막 가격이 없는 보유").isTrue();
        assertThat(claude.get("fills").get(0).toString())
                .isEqualTo("{\"ticker\":\"AAA\",\"side\":\"SELL\",\"qty\":5,\"price\":108.1235,\"stop\":true}");
        assertThat(claude.get("pending").get(0).toString())
                .isEqualTo("{\"ticker\":\"BBB\",\"side\":\"BUY\",\"timing\":\"AT_MINUTE\",\"at\":\"09:40\",\"source\":\"CLAUDE\"}");
        assertThat(claude.get("decisions").get(0).get("summary").asString()).isEqualTo("금리 부담으로 노출을 줄인다");
        assertThat(claude.get("conditions")).extracting(c -> c.get("metric").asString() + " " + c.get("status").asString())
                .containsExactly("us10y " + CarriedConditions.MET, "AAA " + CarriedConditions.NOT_MET, "cpi " + CarriedConditions.UNEVALUABLE);
        assertThat(claude.get("conditions").get(0).get("current").asDouble()).isEqualTo(5.125);
        assertThat(claude.get("conditions").get(2).get("current").isNull()).isTrue();
        assertThat(claude.get("conditions").get(1).get("ticker").asString()).as("종목을 붙인 조건(이어받기 판 2)").isEqualTo("AAA");
        assertThat(claude.get("conditions").get(0).has("ticker")).as("계좌 전체 조건은 이 칸이 없음").isFalse();

        JsonNode rules = facts.get("books").get(1);
        assertThat(rules.get("nav").asDouble()).as("직전 처리 기준").isEqualTo(101_000.0);
        assertThat(rules.get("navDate").asString()).isEqualTo("2026-11-11");
        assertThat(rules.get("dayPct").isNull()).as("그 세션 줄이 없으면 일 변화를 만들지 않음").isTrue();
        assertThat(facts.get("notes")).extracting(JsonNode::asString).containsExactly("장부가 이 세션을 아직 처리하지 않은 계좌가 있음 — 그 계좌의 순자산·체결은 직전 처리 기준");
        assertThat(facts(true).get("notes")).extracting(JsonNode::asString).as("한국 — 밤 장부 처리 전").contains(Briefing.KR_LEDGER_NOTE);
        assertThat(List.of(Briefing.KR_LEDGER_NOTE, Briefing.KR_LEDGER_NOTE_INTRADAY)).as("싣는 노출·평가가 언제 가격인지(QA-1165)")
                .allSatisfy(note -> assertThat(note).endsWith("그때까지 노출·보유 비중·평가손익은 직전 장부 처리 때의 종가 기준입니다."));
        assertThat(facts(List.of(), List.of(), false).get("notes").get(0).asString()).isEqualTo("매크로 카드 저장본이 없어 시장 값을 싣지 못함");
    }

    @Test
    @DisplayName("ADR 0045 — 한국 장부 안내는 자료로 고름: 그 세션 줄이 없는 계좌의 체결에 장중 기록 스탑(근거 intradayFill.mode = ON)이 있을 때만 장중 반영 글, "
            + "없으면 예전 글 그대로(설정을 저장한 날에도 엇갈리지 않음)")
    void krLedgerNoteFollowsTheIntradayRecord() {
        Book rules = new Book(PaperBooks.KR_RULES, PaperBooks.KIND_RULES, "한국 규칙 계좌", 100_000_000, SESSION, PaperBooks.ACTIVE, CLOSE,
                Book.MARKET_KR, Book.CURRENCY_KRW);
        Fill stop = new Fill(1, 7, PaperBooks.KR_RULES, "005930", "SELL", 10, 70_170, 70_170, 0, 701_700, CLOSE, SESSION, "TOSS_1M_AT", false,
                CLOSE);
        BookState state = new BookState(PaperBooks.KR_RULES, 5_700_000, 5_700_000, 0, 0, CLOSE, CLOSE, PREVIOUS, CLOSE);
        List<NavRow> nav = List.of(new NavRow(PaperBooks.KR_RULES, PREVIOUS, 5_000_000, 4_300_000, 700_000, 14.0, true));
        Briefing.BookData recorded = new Briefing.BookData(rules, state, nav, List.of(), List.of(stop), List.of(7L), List.of(), List.of(), List.of(),
                Map.of(), List.of(7L));
        Briefing.BookData night = new Briefing.BookData(rules, state, nav, List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
        JsonNode on = facts(List.of(), List.of(recorded), true);
        JsonNode off = facts(List.of(), List.of(night), true);
        assertThat(on.get("notes")).extracting(JsonNode::asString).contains(Briefing.KR_LEDGER_NOTE_INTRADAY).doesNotContain(Briefing.KR_LEDGER_NOTE);
        assertThat(on.get("books").get(0).get("fills").get(0).get("stop").asBoolean()).isTrue();
        assertThat(on.get("books").get(0).get("navDate").asString()).as("표시 날짜는 직전 처리일(ADR 0045 알려진 차이)").isEqualTo(PREVIOUS.toString());
        assertThat(off.get("notes")).extracting(JsonNode::asString).contains(Briefing.KR_LEDGER_NOTE).doesNotContain(Briefing.KR_LEDGER_NOTE_INTRADAY);
    }

    @Test
    @DisplayName("글: 제목·고지·한 줄·시장·계좌(체결·대기·조건)·참고 뒤에 의견 다섯 칸 — 값은 모두 MarkdownV2로 이스케이프하고 이모지가 없다. 의견이 없으면 "
            + "사실과 그 까닭만")
    void messageJoinsFactsAndOpinion() {
        ObjectNode response = MAPPER.createObjectNode().put("schemaVersion", 1).put("headline", "금리가 지배한 하루.")
                .put("reading", "10년물 5.1% 돌파가 밸류에이션을 눌렀다 — 다음 날 되돌리면 이 해석은 틀렸다.")
                .put("accounts", "조건대로 절반을 줄인 판단은 일관됐다.").put("strategy", "재진입은 조건이 풀린 뒤에 따진다.");
        response.putArray("tomorrow").add("10년물 5.1% 아래 복귀 여부").add(" ");
        response.putNull("caveats");
        String text = Briefing.message(facts(false), response, null);
        List<String> lines = text.lines().toList();
        assertThat(lines.get(0)).isEqualTo("*\\[마감 브리핑\\] 미국 · 2026\\-11\\-12*");
        assertThat(lines.get(1)).isEqualTo(PaperTelegram.esc(Briefing.DISCLAIMER));
        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        assertThat(PaperTelegram.plain(text)).contains("\n\n한 줄\n금리가 지배한 하루.\n\n시장\n")
                .contains("\n• S&P 500 6,800 (-1.23%)\n").contains("\n• 미 10년 5.125 (+0.50%)\n").contains("\n• 금 —")
                .contains("\n\nClaude 계좌\n• 순자산 99,000 (-1.00%)\n• 노출 44.44% · 보유 2종목\n")
                .contains("\n• 체결 1건\n   └ AAA 매도 5주 @108.124(스탑)\n")
                .contains("\n• 대기 주문 1건\n   └ BBB 매수 · 지정 시각 09:40 ET\n")
                .contains("\n• 조건 3건\n   └ us10y > 5.1 — 충족(지금 5.125)\n   └ [AAA] AAA < 100 — 미충족(지금 110)\n   └ cpi > 3 — 평가 불가\n")
                .contains("\n\n규칙 계좌\n• 순자산 101,000\n• 노출 0% · 보유 0종목\n")
                .contains("\n\n참고\n• 장부가 이 세션을 아직 처리하지 않은 계좌가 있음")
                .contains("\n\n해석\n").contains("\n\n계좌 판단\n").contains("\n\n다음 세션에 볼 것\n1. 10년물 5.1% 아래 복귀 여부\n\n")
                .contains("\n\n매매 의견(주문 아님)\n").doesNotContain("\n한계\n").as("빈 항목은 뺌").doesNotContain("2. ");
        assertThat(text.codePoints().filter(cp -> cp >= 0x1F000).count()).as("이모지 없음").isZero();

        String factsOnly = Briefing.message(facts(true), null, "하루 호출 상한에 닿아 Claude를 부르지 않았습니다");
        assertThat(MarkdownV2Check.problems(factsOnly)).as(factsOnly).isEmpty();
        assertThat(PaperTelegram.plain(factsOnly)).startsWith("[마감 브리핑] 한국 · 2026-11-12\n")
                .contains("\n\n의견\n의견은 싣지 못했습니다 — 하루 호출 상한에 닿아 Claude를 부르지 않았습니다").doesNotContain("\n해석\n")
                .contains("\n• " + Briefing.KR_LEDGER_NOTE);
        assertThat(Briefing.userMessage("{\"a\":1}")).contains(Briefing.INPUT_START + "\n{\"a\":1}\n" + Briefing.INPUT_END);
    }

    @Test
    @DisplayName("QA-1121 수집에 실패해 이어받은 카드는 이전 값으로 적는다 — 그 카드와 그 값에 걸린 조건에만 표시·시각이 붙고, 나머지 글은 그대로")
    void carriedOverCardsAreMarked() {
        ObjectNode stale = (ObjectNode) card("us10y", "미 10년", 5.125, 0.5);
        stale.put("isStale", true).put("lastTs", "2026-11-11 05:59 KST (TradingView 수집 시각)");
        ObjectNode fresh = (ObjectNode) card("sp500", "S&P 500", 6800.12, -1.23);
        fresh.put("isStale", false).put("lastTs", "2026-11-13 05:59 KST");
        JsonNode facts = facts(List.of(stale, fresh), books(), false);

        assertThat(facts.get("macro").get(1).toString()).isEqualTo("{\"key\":\"us10y\",\"name\":\"미 10년\",\"price\":5.125,\"pct\":0.5,"
                + "\"isStale\":true,\"lastTs\":\"2026-11-11 05:59 KST (TradingView 수집 시각)\"}");
        assertThat(facts.get("macro").get(0).toString()).as("정상 카드의 모양은 그대로")
                .isEqualTo("{\"key\":\"sp500\",\"name\":\"S&P 500\",\"price\":6800.12,\"pct\":-1.23}");
        JsonNode conditions = facts.get("books").get(0).get("conditions");
        assertThat(conditions.get(0).get("status").asString()).as("판정은 지금처럼 — 결정 패킷과 말이 달라지지 않게").isEqualTo(CarriedConditions.MET);
        assertThat(conditions.get(0).get("isStale").asBoolean()).isTrue();
        assertThat(conditions.get(1).has("isStale")).as("보유 종목 가격에 걸린 조건").isFalse();

        String text = Briefing.message(facts, null, null);
        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        assertThat(PaperTelegram.plain(text)).contains("\n• S&P 500 6,800 (-1.23%)\n")
                .contains("\n• 미 10년 5.125 — 이전 값 · 2026-11-11 05:59 KST (TradingView 수집 시각)\n")
                .contains("us10y > 5.1 — 충족(이전 값 5.125)").contains("[AAA] AAA < 100 — 미충족(지금 110)");
    }

    @Test
    @DisplayName("QA-1123 조건은 싣는 목록 밖의 값으로도 매긴다 — 평가액 9번째부터의 보유 종목과 싣지 않는 매크로 카드. 싣는 보유·카드는 그대로")
    void conditionsSeeEveryHoldingAndCard() {
        Book claude = new Book(PaperBooks.CLAUDE, PaperBooks.KIND_CLAUDE, "Claude 계좌", 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        List<Position> positions = new java.util.ArrayList<>();
        List<CarriedConditions.Condition> conditions = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {      // 평가액이 큰 차례 T0(100)…T9(91) — T8·T9는 싣는 8종목 밖
            String ticker = "T" + i;
            positions.add(position(PaperBooks.CLAUDE, ticker, 10, 100, 100.0 - i));
            conditions.add(new CarriedConditions.Condition(ticker, CarriedConditions.BELOW, 95.0, "매도 검토", ticker));
        }
        positions.add(position(PaperBooks.CLAUDE, "OLD", 0, 100, 90.0));
        conditions.add(new CarriedConditions.Condition("OLD", CarriedConditions.BELOW, 95.0, "이미 판 종목", "OLD"));
        conditions.add(new CarriedConditions.Condition("us30y", CarriedConditions.ABOVE, 5.0, "노출 축소 검토"));
        conditions.add(new CarriedConditions.Condition("usdkrw", CarriedConditions.ABOVE, 1_400.0, "환율 확인"));
        ObjectNode stale = (ObjectNode) card("us30y", "미 30년", 5.2, 0.1);
        stale.put("isStale", true).put("lastTs", "2026-11-11 05:59 KST");
        JsonNode facts = facts(List.of(card("sp500", "S&P 500", 6800.12, -1.23), stale, card("usdkrw", "원/달러", 1_410.0, 0.2)),
                List.of(new Briefing.BookData(claude, new BookState(PaperBooks.CLAUDE, 5_000, 100_000, 95_000, 95.0, CLOSE, CLOSE, SESSION, CLOSE),
                        List.of(), positions, List.of(), List.of(), List.of(), List.of(), conditions)), false);

        JsonNode book = facts.get("books").get(0);
        assertThat(book.get("positions")).as("싣는 보유는 그대로 8종목").hasSize(Briefing.MAX_POSITIONS);
        assertThat(facts.get("macro")).extracting(c -> c.get("key").asString()).as("싣는 카드도 그대로").containsExactly("sp500");
        assertThat(book.get("conditions")).extracting(c -> c.get("metric").asString() + " " + c.get("status").asString() + " " + c.get("current"))
                .endsWith("T8 " + CarriedConditions.MET + " 92.0", "T9 " + CarriedConditions.MET + " 91.0", "OLD " + CarriedConditions.UNEVALUABLE + " null",
                        "us30y " + CarriedConditions.MET + " 5.2", "usdkrw " + CarriedConditions.MET + " 1410.0");
        assertThat(book.get("conditions").get(11).get("isStale").asBoolean()).as("이어받은 카드의 조건은 이전 값(QA-1121)").isTrue();
        assertThat(book.get("conditions").get(12).has("isStale")).isFalse();
    }

    @Test
    @DisplayName("QA-1159 하루 한 번 자료의 조건은 그 세션 결정 때의 값으로 매기고 valueFrom=DECISION·'(결정 때 …)'로 밝힘 — 지금 값이 있으면 지금 값이 먼저이고 표시가 "
            + "없으며, 결정 때 값이 없는 이름은 평가 불가 그대로")
    void dailyDataConditionsSayTheyUseTheDecisionValue() {
        Book claude = new Book(PaperBooks.CLAUDE, PaperBooks.KIND_CLAUDE, "Claude 계좌", 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        List<CarriedConditions.Condition> conditions = List.of(
                new CarriedConditions.Condition("hyOas", CarriedConditions.ABOVE, 3.5, "노출 축소 검토"),
                new CarriedConditions.Condition("HYOAS", CarriedConditions.BELOW, 3.0, "매도 검토", "AAA"),
                new CarriedConditions.Condition("us10y", CarriedConditions.ABOVE, 5.1, "금리 확인"),
                new CarriedConditions.Condition("cpi", CarriedConditions.ABOVE, 3.0, "직접 확인"));
        JsonNode facts = facts(List.of(card("us10y", "미 10년", 5.125, 0.5)),
                List.of(new Briefing.BookData(claude, null, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), conditions,
                        Map.of("hyOas", 2.91, "us10y", 4.9), List.of())), false);

        JsonNode rows = facts.get("books").get(0).get("conditions");
        assertThat(rows).extracting(c -> c.get("status").asString() + " " + c.get("current") + " " + c.path("valueFrom").asString("-"))
                .containsExactly(CarriedConditions.NOT_MET + " 2.91 DECISION", CarriedConditions.MET + " 2.91 DECISION", CarriedConditions.MET + " 5.125 -",
                        CarriedConditions.UNEVALUABLE + " null -");
        assertThat(Briefing.message(facts, null, null, null))
                .contains(PaperTelegram.sub("hyOas > 3.5 — 미충족(결정 때 2.91)")).contains(PaperTelegram.sub("[AAA] HYOAS < 3 — 충족(결정 때 2.91)"))
                .contains(PaperTelegram.sub("us10y > 5.1 — 충족(지금 5.125)")).contains(PaperTelegram.sub("cpi > 3 — 평가 불가"));
    }

    /** 종목 하나를 든 계좌 하나 — 조건은 그 종목이 100을 넘으면. */
    private static Briefing.BookData holding(String code, String ticker, Double last, Instant at) {
        Book book = new Book(code, PaperBooks.KIND_CLAUDE, code, 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        return new Briefing.BookData(book, null, List.of(), List.of(position(code, ticker, 10, 100, last, at)), List.of(), List.of(), List.of(), List.of(),
                List.of(new CarriedConditions.Condition(ticker, CarriedConditions.ABOVE, 100.0, "다시 본다")));
    }

    /** 장중 스탑 감시 저장본 — 종목마다 봉 목록('라벨 종가 거래량'). */
    private static ObjectNode watch(LocalDate session, String ticker, String... bars) {
        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode entry = payload.putObject("tickers").putObject(ticker).put("session", session.toString());
        tools.jackson.databind.node.ArrayNode array = entry.putArray("bars");
        for (String bar : bars) {
            String[] parts = bar.split(" ");
            array.addObject().put("label", parts[0]).put("c", Double.parseDouble(parts[1])).put("v", Integer.parseInt(parts[2]));
        }
        return payload;
    }

    /** 그 계좌들의 첫 조건 — '상태 값 valueFrom valueAt'(칸이 없으면 -)과 텔레그램에 적는 괄호. */
    private static String priced(List<Briefing.BookData> books, LocalDate session, JsonNode watch, boolean korea) {
        JsonNode facts = facts(List.of(), books, session, watch, korea);
        JsonNode c = facts.get("books").get(0).get("conditions").get(0);
        String line = PaperTelegram.plain(Briefing.message(facts, null, null)).lines().filter(l -> l.contains(" > 100 — ")).findFirst().orElseThrow();
        return c.get("status").asString() + " " + c.path("valueFrom").asString("-") + " " + line.substring(line.indexOf(" — ") + 3 + c.get("status").asString().length());
    }

    @Test
    @DisplayName("QA-1165 한국 장부 가격의 때 — 그 세션 20:30 뒤에 받은 것만 '지금'이고, 그 전에 받은 것은 받은 시각과 상관없이 그때 나와 있던 마지막 종가의 날짜(낮에 "
            + "다시 저장된 저장본·주말·휴장일 포함). 시각을 모르면 '시각 모름'")
    void krLedgerPricesCarryTheirCloseDate() {
        LocalDate monday = LocalDate.of(2026, 12, 28);
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("2026-12-24T21:19:00+09:00", "LEDGER (12-24 종가 110)");
        expected.put("2026-12-25T21:19:00+09:00", "LEDGER (12-24 종가 110)");    // 성탄절 휴장 — 전날 종가
        expected.put("2026-12-27T10:00:00+09:00", "LEDGER (12-24 종가 110)");    // 일요일
        expected.put("2026-12-28T10:00:00+09:00", "LEDGER (12-24 종가 110)");    // 그날 낮에 전날 자료로 다시 저장(QA-331)
        expected.put("2026-12-28T15:45:00+09:00", "LEDGER (12-24 종가 110)");    // 정규장 마감 뒤여도 장부는 밤 수집의 종가뿐
        expected.put("2026-12-28T20:29:59+09:00", "LEDGER (12-24 종가 110)");
        expected.put("2026-12-28T20:30:00+09:00", "- (지금 110)");
        expected.put("2026-12-28T21:19:00+09:00", "- (지금 110)");
        expected.forEach((at, text) -> assertThat(priced(List.of(holding(PaperBooks.KR_CLAUDE, "069500", 110.0, java.time.OffsetDateTime.parse(at).toInstant())),
                monday, null, true)).as(at).isEqualTo("충족 " + text));
        assertThat(priced(List.of(holding(PaperBooks.KR_CLAUDE, "069500", 110.0, null)), monday, null, true)).isEqualTo("충족 LEDGER (시각 모름 110)");
        JsonNode unknown = facts(List.of(), List.of(holding(PaperBooks.KR_CLAUDE, "069500", 110.0, null)), monday, null, true)
                .get("books").get(0).get("conditions").get(0);
        assertThat(unknown.get(Briefing.VALUE_AT).isNull()).as("모르는 때는 null").isTrue();
    }

    @Test
    @DisplayName("QA-1165 미국 장부 가격의 때 — 그 세션 마감 15분 뒤부터 받은 것만 '지금'(조기 폐장일은 그날 마감), 정규장에 받은 것은 뉴욕 시각(다른 날이면 날짜까지), 장 밖에 "
            + "받은 것은 그때 나와 있던 마지막 종가의 날짜")
    void usLedgerPricesCarryTheirTime() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("2026-11-10T21:15:40Z", "LEDGER (11-10 종가 110)");
        expected.put("2026-11-11T14:15:40Z", "LEDGER (11-10 종가 110)");          // 뉴욕 09:15 — 개장 전
        expected.put("2026-11-11T20:15:40Z", "LEDGER (11-11 15:15 ET 장중 110)");  // 앞 세션의 장중
        expected.put("2026-11-12T01:15:40Z", "LEDGER (11-11 종가 110)");          // 앞 세션 마감 뒤(뉴욕 20:15)
        expected.put("2026-11-12T14:30:00Z", "LEDGER (09:30 ET 장중 110)");
        expected.put("2026-11-12T20:15:40Z", "LEDGER (15:15 ET 장중 110)");
        expected.put("2026-11-12T21:14:59Z", "LEDGER (16:14 ET 장중 110)");        // 지연 시세라 마감 15분 뒤까지는 종가가 아님
        expected.put("2026-11-12T21:15:00Z", "- (지금 110)");
        expected.forEach((at, text) -> assertThat(priced(List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, Instant.parse(at))), SESSION, null, false)).as(at)
                .isEqualTo("충족 " + text));
        LocalDate early = LocalDate.of(2026, 11, 27);   // 추수감사절 다음 날 — 뉴욕 13:00 마감
        assertThat(priced(List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, Instant.parse("2026-11-27T18:14:59Z"))), early, null, false))
                .isEqualTo("충족 LEDGER (13:14 ET 장중 110)");
        assertThat(priced(List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, Instant.parse("2026-11-27T18:15:00Z"))), early, null, false))
                .isEqualTo("충족 - (지금 110)");
        assertThat(priced(List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, Instant.parse("2026-11-26T18:00:00Z"))), early, null, false))
                .as("추수감사절 13:00 — 휴장일이라 장중이 아님").isEqualTo("충족 LEDGER (11-25 종가 110)");
        assertThat(priced(List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, Instant.parse("2026-11-14T15:00:00Z"))), LocalDate.of(2026, 11, 16), null, false))
                .as("토요일 10:00").isEqualTo("충족 LEDGER (11-13 종가 110)");
        // 보통 날의 조건 줄은 글자까지 예전 그대로(새 칸 없음).
        assertThat(facts(List.of(), List.of(holding(PaperBooks.CLAUDE, "AAA", 110.0, SEEN)), false).get("books").get(0).get("conditions").toString())
                .isEqualTo("[{\"metric\":\"AAA\",\"op\":\"ABOVE\",\"level\":100.0,\"then\":\"다시 본다\",\"current\":110.0,\"status\":\"충족\"}]");
    }

    @Test
    @DisplayName("QA-1165 장중 감시 값 — 그 세션의 이어받지 않은 항목에서 거래가 있던 마지막 봉의 값과 시각으로 매긴다. 그 세션 종가가 장부에 있으면 장부가 먼저이고, 다른 세션·"
            + "이어받은 항목·거래 없는 봉뿐이면 장부 가격의 날짜로 적는다")
    void krWatchPricesJudgeTheConditionBeforeTheNightClose() {
        LocalDate monday = LocalDate.of(2026, 12, 28);
        Instant night = java.time.OffsetDateTime.parse("2026-12-24T21:19:00+09:00").toInstant();
        List<Briefing.BookData> books = List.of(holding(PaperBooks.KR_CLAUDE, "069500", 95.0, night));
        assertThat(priced(books, monday, watch(monday, "069500", "15:19 101 5", "15:20 102 7"), true)).as("판정도 그 값으로").isEqualTo("충족 WATCH (15:20 장중 102)");
        assertThat(priced(books, monday, watch(monday, "069500", "15:14 101 5", "15:20 102 0"), true)).as("거래 없는 봉은 건너뛰고 실제 봉의 시각을 적음")
                .isEqualTo("충족 WATCH (15:14 장중 101)");
        assertThat(priced(books, monday, watch(LocalDate.of(2026, 12, 24), "069500", "15:20 102 7"), true)).as("앞 세션의 감시 저장본")
                .isEqualTo("미충족 LEDGER (12-24 종가 95)");
        ObjectNode carried = watch(monday, "069500", "15:20 102 7");
        ((ObjectNode) carried.get("tickers").get("069500")).put("isStale", true);
        assertThat(priced(books, monday, carried, true)).as("이번에 못 받아 이어받은 항목").isEqualTo("미충족 LEDGER (12-24 종가 95)");
        assertThat(priced(books, monday, watch(monday, "069500", "15:20 102 0"), true)).as("거래 없는 봉뿐").isEqualTo("미충족 LEDGER (12-24 종가 95)");
        assertThat(priced(books, monday, watch(monday, "005930", "15:20 102 7"), true)).as("다른 종목만 있음").isEqualTo("미충족 LEDGER (12-24 종가 95)");
        // 밤 장부 처리 뒤에 만든 브리핑 — 종가가 감시 값보다 먼저.
        assertThat(priced(List.of(holding(PaperBooks.KR_CLAUDE, "069500", 95.0, java.time.OffsetDateTime.parse("2026-12-28T21:19:00+09:00").toInstant())),
                monday, watch(monday, "069500", "15:20 102 7"), true)).isEqualTo("미충족 - (지금 95)");
        // 장부에 가격이 아직 없는 보유도 감시 값이 있으면 매김. 둘 다 없으면 평가 불가.
        assertThat(priced(List.of(holding(PaperBooks.KR_CLAUDE, "069500", null, null)), monday, watch(monday, "069500", "15:20 102 7"), true))
                .isEqualTo("충족 WATCH (15:20 장중 102)");
        assertThat(priced(List.of(holding(PaperBooks.KR_CLAUDE, "069500", null, null)), monday, null, true)).isEqualTo("평가 불가 - ");
    }

    @Test
    @DisplayName("QA-1165 값을 고르는 자리 — 들고 있지 않은 종목은 감시 저장본에 있어도 평가 불가, 여러 계좌가 들면 가장 늦게 받은 장부 가격, 매크로 카드와 이름이 같으면 카드 값이 "
            + "먼저이고 때를 적지 않음")
    void onlyHeldTickersAndTheLatestLedgerPrice() {
        LocalDate monday = LocalDate.of(2026, 12, 28);
        Book sold = new Book(PaperBooks.KR_CLAUDE, PaperBooks.KIND_CLAUDE, "한국 Claude 계좌", 100_000, PREVIOUS, PaperBooks.ACTIVE, CLOSE);
        Briefing.BookData gone = new Briefing.BookData(sold, null, List.of(), List.of(position(PaperBooks.KR_CLAUDE, "069500", 0, 100, 110.0)), List.of(),
                List.of(), List.of(), List.of(), List.of(new CarriedConditions.Condition("069500", CarriedConditions.ABOVE, 100.0, "다시 본다")));
        assertThat(priced(List.of(gone), monday, watch(monday, "069500", "15:20 102 7"), true)).as("이미 판 종목").isEqualTo("평가 불가 - ");

        Briefing.BookData behind = holding(PaperBooks.CLAUDE, "AAA", 95.0, Instant.parse("2026-11-12T19:15:40Z"));
        Briefing.BookData unpriced = holding(PaperBooks.CLAUDE2, "AAA", null, null);
        Briefing.BookData fresh = holding(PaperBooks.RULES, "AAA", 110.0, SEEN);
        assertThat(priced(List.of(behind, unpriced, fresh), SESSION, null, false)).as("한 계좌만 뒤처짐").isEqualTo("충족 - (지금 110)");
        assertThat(priced(List.of(fresh, unpriced, behind), SESSION, null, false)).as("차례와 상관없음").isEqualTo("충족 - (지금 110)");
        assertThat(priced(List.of(unpriced, behind), SESSION, null, false)).as("가격이 있는 보유").isEqualTo("미충족 LEDGER (14:15 ET 장중 95)");

        Briefing.BookData gold = holding(PaperBooks.CLAUDE, "GOLD", 95.0, Instant.parse("2026-11-12T19:15:40Z"));
        JsonNode condition = facts(List.of(card("gold", "금", 4_100.0, 0.1)), List.of(gold), false).get("books").get(0).get("conditions").get(0);
        assertThat(condition.get("current").asDouble()).as("카드 값(예전부터 카드가 먼저)").isEqualTo(4_100.0);
        assertThat(condition.has(Briefing.VALUE_FROM)).as("장부 가격의 때를 카드 값에 붙이지 않음").isFalse();
    }

    private static ObjectNode opinion() {
        ObjectNode response = MAPPER.createObjectNode().put("schemaVersion", 1).put("headline", "금리가 지배한 하루.").put("reading", "해석이다.")
                .put("accounts", "계좌 이야기다.").put("strategy", "의견이다.").put("caveats", "한계다.");
        response.putArray("tomorrow").add("볼 것 하나").add("볼 것 둘");
        return response;
    }

    /** 대조의 응답 칸 — 화면이 읽는 것과 같은 모양(support.FigureChecks). {@code sign}번째까지는 부호가 다른 것. */
    private static Map<String, Object> check(boolean truncated, int sign, String... missing) {
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (String text : missing) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("text", text);
            row.put("reason", rows.size() < sign ? "SIGN" : "NOT_FOUND");
            row.put("line", null);
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checked", 12);
        out.put("missingTotal", missing.length);
        out.put("missing", rows);
        out.put("truncated", truncated);
        return out;
    }

    @Test
    @DisplayName("숫자 대조(ADR 0058): 못 찾은 숫자가 있을 때만 글 맨 끝에 한 구역 — 대조하지 못했거나(null) 못 찾은 것이 없으면 인자 셋짜리와 바이트까지 같다. 의견이 없는 "
            + "글에는 붙지 않는다")
    void figureCheckAddsOneSectionOnlyWhenSomethingIsMissing() {
        String plain = Briefing.message(facts(false), opinion(), null);
        assertThat(Briefing.message(facts(false), opinion(), null, null)).isEqualTo(plain);
        assertThat(Briefing.message(facts(false), opinion(), null, check(true, 0))).as("모두 찾음 — 잘렸어도 줄 없음").isEqualTo(plain);

        String text = Briefing.message(facts(false), opinion(), null, check(false, 1, "-1.25%", "5.3%"));
        assertThat(text).startsWith(plain + "\n\n");
        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        assertThat(PaperTelegram.plain(text.substring(plain.length()))).isEqualTo("\n\n숫자 대조\n입력 자료에서 찾지 못한 숫자 2개: -1.25%(부호 다름), 5.3%.\n"
                + "모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 있습니다.");

        String factsOnly = Briefing.message(facts(false), null, "까닭");
        assertThat(Briefing.message(facts(false), null, "까닭", check(false, 0, "5.3%"))).isEqualTo(factsOnly);
    }

    @Test
    @DisplayName("숫자 대조의 글은 화면(figureCheckText)과 같은 규칙 — 다섯 개까지 적고 나머지는 '외 N개', 열 개가 찼으면 '10개 이상'·'외 여러 개', 글이 잘렸으면 그 한 "
            + "줄. 표기에 서식 글자가 있어도 그대로 보인다")
    void figureCheckWordingFollowsTheScreen() {
        assertThat(figures(check(false, 0, "1.11", "2.22", "3.33", "4.44", "5.55"))).startsWith(
                "입력 자료에서 찾지 못한 숫자 5개: 1.11, 2.22, 3.33, 4.44, 5.55.\n").doesNotContain("외 ");
        assertThat(figures(check(false, 0, "1.11", "2.22", "3.33", "4.44", "5.55", "6.66", "7.77"))).startsWith(
                "입력 자료에서 찾지 못한 숫자 7개: 1.11, 2.22, 3.33, 4.44, 5.55 외 2개.\n").doesNotContain("6.66");
        assertThat(figures(check(true, 0, "1.11", "2.22", "3.33", "4.44", "5.55", "6.66", "7.77", "8.88", "9.99", "10.1"))).isEqualTo(
                "입력 자료에서 찾지 못한 숫자 10개 이상: 1.11, 2.22, 3.33, 4.44, 5.55 외 여러 개.\n모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 "
                        + "있습니다.\n글이 길어 앞부분만 대조했습니다.");
        assertThat(figures(check(false, 0, "+3.21%p", "$1,234.5", "(2.34배)", "1_000\n조"))).startsWith(
                "입력 자료에서 찾지 못한 숫자 4개: +3.21%p, $1,234.5, (2.34배), 1_000 조.\n");
    }

    /** 그 대조로 만든 글의 '숫자 대조' 구역(이름 줄 아래, 이스케이프를 푼 글). 서식이 맞는지도 봅니다. */
    private static String figures(Map<String, Object> check) {
        String text = Briefing.message(facts(false), opinion(), null, check);
        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        String head = "\n\n" + PaperTelegram.bold("숫자 대조") + "\n";
        return text.substring(text.indexOf(head) + head.length()).replace("\\", "");
    }

    @Test
    @DisplayName("숫자 대조 구역도 텔레그램 상한(4,000자)에서 자르지 않는다 — 글이 넘치면 줄 경계에서 다음 통으로 넘어가고, 이으면 원래 글이다")
    void figureCheckSectionIsNeverCutByTheTelegramLimit() {
        ObjectNode response = opinion();
        String base = Briefing.message(facts(false), response, null);
        response.put("caveats", "가".repeat(PaperTelegram.MAX_CHARS - base.length()));
        Map<String, Object> check = check(true, 0, "1.11", "2.22", "3.33", "4.44", "5.55", "6.66", "7.77", "8.88", "9.99", "10.1");
        String text = Briefing.message(facts(false), response, null, check);
        List<String> parts = PaperTelegram.parts(text);
        assertThat(PaperTelegram.parts(Briefing.message(facts(false), response, null))).as("구역이 없으면 한 통").hasSize(1);
        assertThat(parts).hasSize(2).allSatisfy(part -> assertThat(part.length()).isLessThanOrEqualTo(PaperTelegram.MAX_CHARS));
        assertThat(String.join("\n", parts)).isEqualTo(text);
        assertThat(parts.get(1)).contains(PaperTelegram.esc("외 여러 개.")).endsWith(PaperTelegram.esc("앞부분만 대조했습니다."));
    }

    @Test
    @DisplayName("숫자 대조의 답은 모델이 쓴 칸 전부(빈 칸·판 번호는 뺌), 근거는 보낸 사실 글자 그대로와 시스템 프롬프트 — 억 원으로 적힌 외국인 순매수 조건만 원으로 바꿔 따로 "
            + "알린다")
    void figureCheckAnswerAndSources() {
        ObjectNode response = opinion();
        assertThat(Briefing.answer(response)).isEqualTo("금리가 지배한 하루.\n\n해석이다.\n\n계좌 이야기다.\n\n볼 것 하나\n\n볼 것 둘\n\n의견이다.\n\n한계다.");
        response.putNull("caveats");
        assertThat(Briefing.answer(response)).endsWith("의견이다.");

        ObjectNode facts = MAPPER.createObjectNode();
        tools.jackson.databind.node.ArrayNode conditions = facts.putArray("books").addObject().putArray("conditions");
        conditions.addObject().put("metric", "kospiForeignNet5").put("level", -12_345).put("current", 6_789.5);
        conditions.addObject().put("metric", "kosdaqForeignNet").put("level", 321).putNull("current");
        conditions.addObject().put("metric", "usdkrw").put("level", 1_456.7).put("current", 1_449.8);
        List<FigureCheck.Source> sources = Briefing.sources(facts, facts.toString(), "시스템 글");
        assertThat(sources).extracting(FigureCheck.Source::id).containsExactly("facts", "prompt");
        assertThat(sources).noneMatch(FigureCheck.Source::aiWritten);
        assertThat(sources.get(0).text()).isEqualTo(facts.toString());
        assertThat(sources.get(1).text()).isEqualTo("시스템 글");
        assertThat(sources.get(0).numbers()).extracting(FigureCheck.Num::unit).containsOnly(FigureCheck.Unit.KRW);
        assertThat(sources.get(0).numbers()).extracting(n -> n.sign() + String.valueOf(Math.round(n.value())))
                .containsExactly("-1234500000000", "+678950000000", "+32100000000");
        assertThat(sources.get(1).numbers()).isEmpty();
    }

    @Test
    @DisplayName("응답 스키마: 여섯 칸과 판 1 — 길이·개수를 넘거나 칸이 빠지면 막고, caveats는 null을 받는다. 지시문의 길이는 스키마와 같다")
    void schema() {
        StructuredSchema schema = StructuredSchema.load(Briefing.SCHEMA_RESOURCE);
        ObjectNode ok = MAPPER.createObjectNode().put("schemaVersion", 1).put("headline", "한 줄").put("reading", "해석")
                .put("accounts", "계좌").put("strategy", "의견");
        ok.putArray("tomorrow").add("볼 것");
        ok.putNull("caveats");
        assertThat(schema.validate(ok)).isEmpty();
        ObjectNode longHeadline = ok.deepCopy().put("headline", "가".repeat(121));
        assertThat(schema.validate(longHeadline)).isNotEmpty();
        ObjectNode many = ok.deepCopy();
        for (int i = 0; i < 5; i++) {
            ((tools.jackson.databind.node.ArrayNode) many.get("tomorrow")).add("더");
        }
        assertThat(schema.validate(many)).isNotEmpty();
        ObjectNode missing = ok.deepCopy();
        missing.remove("strategy");
        assertThat(schema.validate(missing)).isNotEmpty();
        assertThat(schema.validate(ok.deepCopy().put("schemaVersion", 2))).isNotEmpty();
        assertThat(schema.forApi()).isNotNull();
        assertThat(Briefing.PROMPT).as("결정 때의 값을 오늘 확인된 것으로 쓰지 않게(QA-1159)").contains(Briefing.VALUE_FROM + "이 DECISION이면");
        assertThat(Briefing.PROMPT).as("장중 감시 값·앞 가격을 종가로 쓰지 않게(QA-1165)").contains(Briefing.VALUE_FROM + "이 " + Briefing.WATCH + "이면")
                .contains(Briefing.LEDGER + "이면 모의 장부에 남은 앞 가격").contains("언제 것인지는 " + Briefing.VALUE_AT);
        assertThat(Briefing.PROMPT).contains("120자 이내").contains("700자 이내").contains("500자 이내").contains("160자 이내").contains("300자 이내")
                .contains("모의 매매의 입력으로 쓰이지 않는다");
        Map<String, Object> defaults = Briefing.defaultsBody();
        assertThat(defaults).containsEntry("enabled", false).containsEntry("afterCloseMinutes", 30);
    }
}
