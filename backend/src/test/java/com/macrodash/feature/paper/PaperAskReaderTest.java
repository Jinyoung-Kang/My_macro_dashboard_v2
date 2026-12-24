package com.macrodash.feature.paper;

import com.macrodash.read.StoreReader;
import com.macrodash.store.BriefingStore;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.IntradayPlan;
import com.macrodash.store.PaperStore.Lockout;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Position;
import com.macrodash.store.PaperStore.Review;
import com.macrodash.support.AskSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.macrodash.feature.paper.PaperFixtures.FRI;
import static com.macrodash.feature.paper.PaperFixtures.FRI_CLOSE;
import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static com.macrodash.feature.paper.PaperFixtures.MON;
import static com.macrodash.feature.paper.PaperFixtures.TUE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 문답이 모의 매매 기록을 읽는 통로(ADR 0059) — 어느 결정을 고르는가, 단위를 글로 적는가, 무엇을 싣지 않는가. 값은 지어낸 것입니다. */
class PaperAskReaderTest {

    /** 화요일 장중(11:00 ET). */
    private static final Instant NOW = Instant.parse("2026-10-27T15:00:00Z");
    private static final LocalDate KR_THU = LocalDate.of(2026, 10, 29);

    private FakePaperStore store;
    private BriefingStore briefings;
    private PaperMarketData marketData;
    private StoreReader reader;
    private PaperAskReader ask;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        briefings = mock(BriefingStore.class);
        when(briefings.ready()).thenReturn(true);
        when(briefings.latest(anyString())).thenReturn(Optional.empty());
        marketData = mock(PaperMarketData.class);
        when(marketData.history(anyCollection(), any(), any())).thenReturn(Map.of());
        when(marketData.sourcedCloseOn(anyString(), any())).thenReturn(Optional.empty());
        when(marketData.quotes(any())).thenReturn(Optional.empty());
        when(marketData.krNames()).thenReturn(Map.of("005930", "가상전자"));
        reader = PaperFixtures.quietReader();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026, 2027));
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        PaperQueryService query = new PaperQueryService(store, marketData, reader, PaperFixtures.settings(store), PaperFixtures.config(), clock);
        ask = new PaperAskReader(store, briefings, query, new PaperMarkets(store, reader), reader, clock);
        book("claude", PaperBooks.KIND_CLAUDE, "Claude 계좌1", Book.MARKET_US, PaperBooks.ACTIVE);
    }

    private void book(String code, String kind, String label, String market, String status) {
        String currency = Book.MARKET_KR.equals(market) ? Book.CURRENCY_KRW : Book.CURRENCY_USD;
        store.books.put(code, new Book(code, kind, label, 100_000, FRI, status, FRI_CLOSE, market, currency));
        store.states.put(code, new BookState(code, 55_000.5, 100_234.56, 45_234.06, 45.13, NOW, NOW, null, null));
    }

    private static JsonNode json(String text) {
        return MAPPER.readTree(text);
    }

    private long decide(String book, LocalDate asOf, String kind, String at, String status, String response, JsonNode packet) {
        return store.insertDecisionIfAbsent(new Decision(0, book, asOf, kind, Instant.parse(at), status, null, 1, 1, null, 45.0,
                packet == null ? json("{}") : packet, "h", null, response == null ? null : json(response), null, "오류글표식", null, true, null, 0, null))
                .orElseThrow();
    }

    private Order order(String book, Long decision, String ticker, String side, Integer qty, Double weight, String source, String status, String reject,
                        String reason, LocalDate asOf) {
        boolean stop = PaperBooks.SOURCE_STOP.equals(source);     // 미국 장부의 스탑은 관측가로 바로 팔아 만료일이 없습니다
        return new Order(0, book, decision, ticker, side, qty, weight, null, stop ? PaperBooks.IMMEDIATE : PaperBooks.NEXT_OPEN, source, status, reject,
                reason == null ? null : json(reason), asOf, NOW, stop ? null : asOf.plusDays(7), null);
    }

    private static JsonNode golden(String name) throws IOException {
        try (InputStream in = PaperAskReaderTest.class.getResourceAsStream("/paper/golden/" + name)) {
            return MAPPER.readTree(in);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(AskSource source, String name) {
        return (List<Map<String, Object>>) source.body().get(name);
    }

    @Test
    @DisplayName("표가 없으면 두 시장 모두 빈 값이고 아무것도 읽지 않는다. 표는 있는데 기록이 없으면 결정·복기·브리핑이 빈다")
    void emptyWithoutTables() {
        assertThat(ask.decisions("US")).isEmpty();
        assertThat(ask.intraday("US")).isEmpty();
        assertThat(ask.conditions("US")).isEmpty();
        assertThat(ask.review("US")).isEmpty();
        assertThat(ask.briefing("US")).isEmpty();
        assertThat(ask.briefingMessage("US")).isEmpty();

        store.ready = false;
        when(briefings.ready()).thenReturn(false);
        for (String market : List.of("US", "KR")) {
            assertThat(ask.decisions(market)).isEmpty();
            assertThat(ask.holdings(market)).isEmpty();
            assertThat(ask.orders(market)).isEmpty();
            assertThat(ask.fills(market)).isEmpty();
            assertThat(ask.status(market)).isEmpty();
            assertThat(ask.review(market)).isEmpty();
            assertThat(ask.briefing(market)).isEmpty();
            assertThat(ask.heldNames(market)).isEmpty();
        }
        verify(briefings, org.mockito.Mockito.times(2)).latest("US");
        verify(briefings, never()).latest("KR");
    }

    @Test
    @DisplayName("재선정 날의 규칙 계좌는 그날의 REBALANCE가 최근 결정이다 — 앞날의 정기 결정이 아니다")
    void rebalanceDayIsTheLatestDecision() {
        book("rules", PaperBooks.KIND_RULES, "규칙 계좌", Book.MARKET_US, PaperBooks.ACTIVE);
        decide("rules", FRI, RuleBookService.SCHEDULED, "2026-10-24T00:00:00Z", "NO_TRADE", "{\"summary\":\"금요일은 유지\"}", null);
        long id = decide("rules", MON, RuleBookService.REBALANCE, "2026-10-27T13:46:00Z", "OK",
                "{\"summary\":\"재선정함\",\"notes\":[\"AAA는 가격이 없어 사지 못함\"]}", null);
        store.insertOrder(order("rules", id, "BBB", "BUY", null, 9.95, "RULE", "FILLED", null, "{\"text\":\"가상 기관 세 곳 보유\"}", MON));

        AskSource source = ask.decisions("US").stream().filter(s -> s.key().equals("decision:US:rules")).findFirst().orElseThrow();

        assertThat(source.title()).isEqualTo("규칙 계좌(미국) 재선정 · 2026-10-27 세션");
        assertThat(source.aiWritten()).as("규칙 계좌의 글은 코드가 씀").isFalse();
        assertThat(source.asOf()).isEqualTo(Instant.parse("2026-10-27T13:46:00Z"));
        assertThat(source.href()).isEqualTo("/paper/us/decisions");
        assertThat(source.body()).containsEntry("요약", "재선정함").containsEntry("목표 주식 노출", "45%")
                .containsEntry("메모", List.of("AAA는 가격이 없어 사지 못함"));
        assertThat(rows(source, "주문")).containsExactly(Map.of("종목", "BBB", "구분", "매수", "크기", "목표 비중 9.95%", "시점", "다음 세션 시가", "상태", "체결"));
        assertThat(rows(source, "주문의 근거")).containsExactly(Map.of("종목", "BBB", "구분", "매수", "근거", "가상 기관 세 곳 보유"));
    }

    @Test
    @DisplayName("정기 결정과 더 나중의 수동 결정을 함께 싣고, 거절된 주문의 사유와 코드가 낸 스탑 매도를 적으며, 오류 원문은 싣지 않는다")
    void manualRejectedAndStops() {
        long regular = decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "OK",
                "{\"summary\":\"정기 요약\",\"exposureRationale\":\"불확실\",\"noTradeReason\":null}", null);
        decide("claude", MON, RuleBookService.INTRADAY_1, "2026-10-27T14:30:00Z", "NO_TRADE", "{\"summary\":\"장중 요약\"}", null);
        decide("claude", MON, RuleBookService.MANUAL, "2026-10-27T14:50:00Z", "NO_TRADE", "{\"summary\":\"수동 요약\",\"noTradeReason\":\"더 볼 것\"}", null);
        store.insertOrder(order("claude", regular, "AAA", "BUY", null, 7.0, "CLAUDE", "REJECTED", "현금 부족",
                "{\"thesis\":\"현금흐름\",\"invalidation\":\"마진 하락\"}", MON));
        filled(order("claude", null, "ZZZ", "SELL", 3, null, PaperBooks.SOURCE_STOP, "FILLED", null,
                "{\"trigger\":\"TRAILING_STOP\",\"stopPrice\":92,\"observedPrice\":91.5,\"barDate\":\"2026-10-26\"}", MON), MON);
        filled(order("claude", null, "OLD", "SELL", 2, null, PaperBooks.SOURCE_STOP, "FILLED", null, null, FRI), FRI);

        AskSource source = ask.decisions("US").get(0);

        assertThat(source.aiWritten()).isTrue();
        assertThat(source.body()).containsEntry("종류", "정기 결정").containsEntry("요약", "정기 요약").containsEntry("노출의 근거", "불확실")
                .containsEntry("수동 결정 요약", "수동 요약").containsEntry("수동 결정 주문을 내지 않은 까닭", "더 볼 것").containsEntry("수동 결정 주문", "없음");
        assertThat(rows(source, "주문").get(0)).containsEntry("상태", "검증에서 거절").containsEntry("거절 사유", "현금 부족");
        assertThat(rows(source, "주문의 근거").get(0)).containsEntry("근거", "현금흐름").containsEntry("무효화 조건", "마진 하락");
        assertThat(rows(source, "결정 없이 코드가 낸 주문(스탑 등)")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("종목", "ZZZ").containsEntry("크기", "3주").containsEntry("상태", "체결")
                        .containsEntry("스탑이 걸린 날", MON.toString()).containsEntry("체결한 날", MON.toString())
                        .containsEntry("스탑 가격", "$92").containsEntry("스탑이 걸린 가격(슬리피지를 얹어 바로 체결)", "$91.5")
                        .doesNotContainKeys("근거", "산 뒤 최고가"));
        assertThat(source.body().toString()).doesNotContain("오류글표식", "장중 요약", "OLD");
    }

    @Test
    @DisplayName("장중 감시가 판 스탑은 기준일이 앞 거래일이라도 다음 정기 결정까지 실리고, 그다음 결정부터 빠진다")
    void intradayStopSurvivesTheNextDecision() {
        // PaperStopWatchJob이 적는 모양 — 월요일 세션에 팔았고 기준일은 금요일, 만료일이 월요일입니다.
        filled(new Order(0, "claude", null, "ZZZ", "SELL", null, null, null, PaperBooks.AT_MINUTE, PaperBooks.SOURCE_STOP, "FILLED", null,
                json("{\"stopMode\":\"" + PaperStopWatchJob.STOP_MODE + "\",\"barDate\":\"2026-10-26\",\"note\":\"장중 감시 트레일링 스탑\"}"), FRI, NOW, MON, null,
                LocalTime.of(11, 5)), MON);
        decide("claude", FRI, RuleBookService.SCHEDULED, "2026-10-26T13:46:00Z", "NO_TRADE", "{\"summary\":\"월요일 세션\"}", null);
        assertThat(rows(ask.decisions("US").get(0), "결정 없이 코드가 낸 주문(스탑 등)")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("종목", "ZZZ").containsEntry("체결한 날", MON.toString())
                        .containsEntry("시점", "지정 시각 11:05 ET").containsEntry("근거", "장중 감시 트레일링 스탑"));
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{\"summary\":\"화요일 세션\"}", null);
        assertThat(ask.decisions("US").get(0).body().toString()).contains("화요일 세션", "ZZZ");
        decide("claude", TUE, RuleBookService.SCHEDULED, "2026-10-28T13:46:00Z", "NO_TRADE", "{\"summary\":\"수요일 세션\"}", null);
        assertThat(ask.decisions("US").get(0).body().toString()).contains("수요일 세션").doesNotContain("ZZZ");
    }

    @Test
    @DisplayName("한국의 밤 스탑은 걸린 날과 체결한 날을 따로 적고, 체결한 날의 다음 정기 결정까지 싣는다 — 거래정지로 밀린 것과 아직 대기인 것도 빠지지 않는다")
    void nightStopBelongsToTheSessionItWasFilled() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        LocalDate fri = LocalDate.of(2026, 10, 30);
        LocalDate mon = LocalDate.of(2026, 11, 2);
        LocalDate tue = LocalDate.of(2026, 11, 3);
        // PaperLedgerService가 적는 두 모양 — 감시가 덮지 못한 종목(지정 시각)과 감시를 끈 판(다음 거래일 시가). 기준일은 감지한 목요일입니다.
        filled(nightStop("005930", PaperBooks.AT_MINUTE, "FILLED"), fri);
        filled(nightStop("000660", PaperBooks.NEXT_OPEN, "FILLED"), mon);
        store.insertOrder(nightStop("000270", PaperBooks.NEXT_OPEN, "PENDING"));
        store.insertOrder(nightStop("105560", PaperBooks.NEXT_OPEN, "CANCELLED"));

        decide("kr_claude", fri, RuleBookService.SCHEDULED, "2026-11-01T22:50:00Z", "NO_TRADE", "{}", null);
        List<Map<String, Object>> stops = krStops();
        assertThat(stops).extracting(row -> row.get("종목")).containsExactlyInAnyOrder("가상전자(005930)", "000660", "000270", "105560");
        assertThat(stops).allSatisfy(row -> assertThat(row).containsEntry("스탑이 걸린 날", KR_THU.toString()).containsEntry("산 뒤 최고가", "80,000원")
                .containsEntry("스탑 가격", "73,600원").containsEntry("스탑이 걸린 가격(체결가 아님)", "73,000원")
                .containsEntry("근거", "밤 잠정 종가 — 다음 거래일 시가(NEXT_OPEN) 매도, 체결 때 금융위 2026-10-29 종가로 다시 판정"));
        assertThat(stops).filteredOn(row -> "가상전자(005930)".equals(row.get("종목"))).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("체결한 날", fri.toString()).containsEntry("시점", "지정 시각 09:10 KST"));
        assertThat(stops).filteredOn(row -> "000270".equals(row.get("종목"))).singleElement().satisfies(row -> assertThat(row).doesNotContainKey("체결한 날"));

        decide("kr_claude", mon, RuleBookService.SCHEDULED, "2026-11-02T22:50:00Z", "NO_TRADE", "{}", null);
        assertThat(krStops()).as("금요일에 판 것과 취소한 것만 빠짐").extracting(row -> row.get("종목")).containsExactlyInAnyOrder("000660", "000270");
        decide("kr_claude", tue, RuleBookService.SCHEDULED, "2026-11-03T22:50:00Z", "NO_TRADE", "{}", null);
        assertThat(krStops()).as("대기만 남음").extracting(row -> row.get("종목")).containsExactly("000270");
    }

    private List<Map<String, Object>> krStops() {
        return rows(ask.decisions("KR").get(0), "결정 없이 코드가 낸 주문(스탑 등)");
    }

    private static Order nightStop(String ticker, String timing, String status) {
        boolean minute = PaperBooks.AT_MINUTE.equals(timing);
        return new Order(0, "kr_claude", null, ticker, "SELL", null, null, null, timing, PaperBooks.SOURCE_STOP, status, null,
                json("{" + (minute ? "\"stopMode\":\"" + PaperLedgerService.STOP_MODE_NIGHT_FALLBACK + "\"," : "")
                        + "\"highWatermark\":80000,\"stopPrice\":73600,\"observedPrice\":73000,\"barDate\":\"2026-10-29\","
                        + "\"detection\":\"밤 잠정 종가 — 다음 거래일 시가(NEXT_OPEN) 매도, 체결 때 금융위 2026-10-29 종가로 다시 판정\"}"),
                KR_THU, NOW, LocalDate.of(2026, 11, 3), null, minute ? LocalTime.of(9, 10) : null);
    }

    private void filled(Order order, LocalDate day) {
        long id = store.insertOrder(order);
        store.insertFill(new Fill(0, id, order.bookCode(), order.ticker(), order.side(), 3, 91.5, 91.5, 0, 274.5, NOW, day, "t", false, NOW));
    }

    @Test
    @DisplayName("정기 결정보다 앞선 수동 결정은 싣지 않는다")
    void olderManualIsLeftOut() {
        decide("claude", MON, RuleBookService.MANUAL, "2026-10-27T01:00:00Z", "NO_TRADE", "{\"summary\":\"앞선 수동\"}", null);
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{\"summary\":\"정기\"}", null);
        assertThat(ask.decisions("US").get(0).body().toString()).contains("정기").doesNotContain("앞선 수동");
    }

    @Test
    @DisplayName("비교 기준 계좌와 시작 전 계좌는 어느 목록에도 없다")
    void skipsBenchmarksAndUnstartedBooks() {
        book("bench_spy", PaperBooks.KIND_BENCHMARK, "SPY 계좌", Book.MARKET_US, PaperBooks.ACTIVE);
        book("claude2", PaperBooks.KIND_CLAUDE, "Claude 계좌2", Book.MARKET_US, PaperBooks.NOT_STARTED);
        assertThat(ask.holdings("US")).extracting(AskSource::key).containsExactly("holdings:US:claude");
        assertThat(ask.orders("US")).extracting(AskSource::key).containsExactly("orders:US:claude");
        assertThat(ask.holdings("KR")).isEmpty();
    }

    @Test
    @DisplayName("장중 판단은 최근 정기 결정과 같은 세션의 것만 — 하지 않은 판단은 까닭을 적는다")
    void intradayOfTheSameSession() {
        decide("claude", FRI, RuleBookService.INTRADAY_1, "2026-10-26T15:00:00Z", "NO_TRADE", "{\"summary\":\"어제 장중\"}", null);
        long regular = decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{\"summary\":\"정기\"}", null);
        assertThat(ask.intraday("US")).as("아직 장중 판단이 없음").isEmpty();
        decide("claude", MON, RuleBookService.INTRADAY_1, "2026-10-27T14:30:00Z", "NO_TRADE", "{\"summary\":\"오늘 장중\",\"noTradeReason\":\"조건 그대로\"}", null);
        store.upsertPlannedIntradayPlan(IntradayPlan.planned("claude", TUE, 2, LocalTime.of(15, 20), "MINUTE", List.of(), "질문", "BASE", false, regular, null));

        AskSource source = ask.intraday("US").get(0);

        assertThat(source.title()).isEqualTo("Claude 계좌1(미국) 장중 판단 · 2026-10-27 세션");
        assertThat(rows(source, "장중 판단")).singleElement().satisfies(row -> assertThat(row).containsEntry("요약", "오늘 장중")
                .containsEntry("주문을 내지 않은 까닭", "조건 그대로").containsEntry("주문", "없음"));
        assertThat(rows(source, "하지 않은 판단")).containsExactly(Map.of("확인 시각", "15:20 ET", "상태", "예정"));
    }

    @Test
    @DisplayName("보유: 달러와 원, 비율의 단위를 글로 적고 모르는 가격은 '—'다. 가격은 장부의 마지막 값이라고 밝힌다")
    void holdingsCarryUnits() {
        store.upsertPosition(new Position("claude", "NEW", 10, 1_234.5, MON, NOW, 1_240, NOW, null, null, false, MON, 1_234.5, null));
        store.upsertPosition(new Position("claude", "AAA", 100, 40, FRI, FRI_CLOSE, 48, FRI_CLOSE, 45.0, FRI_CLOSE, true, FRI, 40, null));

        AskSource us = ask.holdings("US").get(0);

        assertThat(us.asOf()).isEqualTo(NOW);
        assertThat(us.aiWritten()).isFalse();
        assertThat(us.body()).containsEntry("순자산", "$100,234.56").containsEntry("현금", "$55,000.5").containsEntry("주식 노출(현금성 종목 포함)", "45.13%");
        assertThat(us.body().get("참고").toString()).contains("실시간 시세가 아님");
        Map<String, Object> known = rows(us, "보유 종목").stream().filter(r -> r.get("종목").equals("AAA")).findFirst().orElseThrow();
        assertThat(known).containsEntry("평균 매수가", "$40").containsEntry("마지막 가격", "$45 (이전 값)").containsEntry("평가손익률", "+12.5%")
                .containsEntry("수량", "100주").containsKey("스탑 가격");
        Map<String, Object> unknown = rows(us, "보유 종목").stream().filter(r -> r.get("종목").equals("NEW")).findFirst().orElseThrow();
        assertThat(unknown).containsEntry("마지막 가격", "—").containsEntry("평가손익률", "—").containsEntry("평균 매수가", "$1,234.5");

        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        store.upsertPosition(new Position("kr_claude", "005930", 20, 71_200, FRI, FRI_CLOSE, 72_000, FRI_CLOSE, 70_000.0, FRI_CLOSE, false, FRI, 71_200, null));
        AskSource kr = ask.holdings("KR").get(0);
        assertThat(kr.title()).as("이름에 시장이 있으면 되풀이하지 않음").isEqualTo("한국 Claude 계좌1 보유와 스탑");
        assertThat(kr.body()).containsEntry("현금", "55,000.5원");
        assertThat(rows(kr, "보유 종목").get(0)).containsEntry("종목", "가상전자(005930)").containsEntry("평균 매수가", "71,200원").containsEntry("평가손익률", "-1.69%");

        assertThat(ask.heldNames("KR")).containsExactly(Map.entry("005930", "가상전자"));
        assertThat(ask.heldNames("US")).containsOnlyKeys("AAA", "NEW").containsEntry("AAA", "AAA");
    }

    // ------------------------------------------------------------------ QA-1152 보유 자료의 스탑 매도
    /** 보유 자료에서 장부에 체결로 적히지 않은 스탑 매도의 칸. */
    private static final String STOPS = "대기 중이거나 체결 없이 끝난 스탑 매도(체결된 것은 '재진입 금지'에)";
    private static final LocalDate KR_FRI = LocalDate.of(2026, 10, 30);

    /** 한국 금요일 세션 — 아침 정기 결정 뒤 10:20에 장중 감시가 스탑을 냄({@link PaperStopWatchJob}이 적는 모양). 보유의 가격은 전날 밤 것이라 스탑보다 위입니다. */
    private Order krStopDay() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        store.upsertPosition(new Position("kr_claude", "005930", 100, 48_000, FRI, FRI_CLOSE, 55_000, FRI_CLOSE, 53_000.0, FRI_CLOSE, false, KR_THU, 53_000, null));
        decide("kr_claude", KR_THU, RuleBookService.SCHEDULED, "2026-10-29T22:50:00Z", "NO_TRADE", "{}", null);
        long id = store.insertOrder(new Order(0, "kr_claude", null, "005930", "SELL", null, null, null, PaperBooks.MARKET, PaperBooks.SOURCE_STOP,
                PaperBooks.ORDER_PENDING, null, json("{\"stopMode\":\"" + PaperStopWatchJob.STOP_MODE + "\",\"stopPct\":8,\"highWatermark\":55000,"
                + "\"stopPrice\":50600,\"observedPrice\":50100,\"barDate\":\"2026-10-30\",\"note\":\"장중 감시 트레일링 스탑\"}"), KR_THU,
                Instant.parse("2026-10-30T01:20:40Z"), KR_FRI, null));
        return store.orders.get(id);
    }

    @Test
    @DisplayName("QA-1152 보유: 장중에 걸려 밤 장부를 기다리는 스탑을 보유 종목보다 앞에 싣고, 걸린 가격이 체결가가 아니라는 것과 체결을 적는 때를 밝힌다")
    void waitingStopIsInHoldings() {
        krStopDay();
        // 거절된 주문이 쌓여도 대기 스탑이 '없음'이 되지 않습니다(최근 주문 수로 자르지 않음).
        for (int i = 0; i < 60; i++) {
            store.insertOrder(new Order(0, "kr_claude", null, "000660", "BUY", null, 5.0, null, PaperBooks.MARKET, "CLAUDE", "REJECTED", "현금 부족", null, KR_THU,
                    Instant.parse("2026-10-30T05:50:00Z"), KR_FRI, null));
        }

        AskSource source = ask.holdings("KR").get(0);

        assertThat(rows(source, STOPS)).singleElement().satisfies(row -> assertThat(row).containsEntry("종목", "가상전자(005930)").containsEntry("상태", "대기")
                .containsEntry("시점", "장중 시장가 10:21 KST").containsEntry("스탑이 걸린 날", "2026-10-30").containsEntry("감지한 시각", "2026-10-30 10:20 KST")
                .containsEntry("스탑 가격", "50,600원").containsEntry("스탑이 걸린 가격(체결가 아님)", "50,100원")
                .containsEntry("체결 여부를 적는 때", "2026-10-30 20:30 KST 뒤 장부 처리 때(장중 기록 설정을 켰으면 그보다 먼저 적힐 수 있음)"));
        assertThat(rows(source, "보유 종목")).as("장부에는 아직 보유").singleElement().satisfies(row -> assertThat(row).containsEntry("스탑 가격 대비 마지막 가격", "+4.74%"));
        assertThat(source.body().get("참고(대기 스탑)").toString()).contains("체결을 적을 때까지 '보유 종목'에 남음", "지난 장부 처리 때 값");
        assertThat(source.body()).containsEntry("재진입 금지", "없음");
        assertThat(source.body().keySet().stream().toList()).as("길이를 넘으면 뒤의 줄부터 빠짐").containsSubsequence(STOPS, "참고(대기 스탑)", "보유 종목");
    }

    @Test
    @DisplayName("QA-1152 보유: 체결로 적힌 스탑은 재진입 금지 줄에만 있고, 스탑 칸은 체결된 것을 빼고 본 '없음'이라고 적는다")
    void recordedStopIsOnlyInLockouts() {
        Order stop = krStopDay();
        store.markOrderFilled(stop.id(), Instant.parse("2026-10-30T12:05:00Z"));
        store.deletePosition("kr_claude", "005930");
        store.upsertLockout(new Lockout("kr_claude", "005930", LocalDate.of(2026, 11, 27), PaperLedgerService.stopLockoutText(stop, KR_FRI, 49_850)));
        store.upsertLockout(new Lockout("kr_claude", "000270", KR_THU, "지난 스탑"));

        AskSource source = ask.holdings("KR").get(0);

        assertThat(source.body()).containsEntry(STOPS, "없음(끝난 것은 2026-10-29 세션부터 봄)").containsEntry("보유 종목", "없음").doesNotContainKey("참고(대기 스탑)");
        assertThat(rows(source, "재진입 금지")).as("최근 것이 앞 — 길이를 넘으면 뒤의 줄부터 빠짐").hasSize(2).first().satisfies(row -> assertThat(row).containsEntry("종목", "가상전자(005930)")
                .hasEntrySatisfying("까닭", text -> assertThat(text.toString()).contains("장중 감시", "2026-10-30 체결 49850")));
    }

    @Test
    @DisplayName("QA-1152 보유: 만료·취소로 끝난 스탑은 상태에 맞는 이름의 까닭과 함께 결정 자료와 같은 세션까지 싣고, 적히지 않을 체결의 때와 모르는 값은 적지 않는다")
    void closedStopsFollowTheDecisionWindow() {
        Order stop = krStopDay();
        store.markOrderStatus(stop.id(), PaperBooks.ORDER_EXPIRED, "NO_SESSION_BARS — 그 세션의 봉이 없음");
        store.insertOrder(new Order(0, "kr_claude", null, "000270", "SELL", null, null, null, PaperBooks.NEXT_OPEN, PaperBooks.SOURCE_STOP, PaperBooks.ORDER_CANCELLED,
                "STOP_NOT_CONFIRMED — 확정 종가가 스탑가 위", json("{\"barDate\":\"2026-10-29\"}"), KR_THU, Instant.parse("2026-10-29T12:06:00Z"),
                LocalDate.of(2026, 11, 3), null));

        List<Map<String, Object>> stops = rows(ask.holdings("KR").get(0), STOPS);
        assertThat(stops).filteredOn(row -> "가상전자(005930)".equals(row.get("종목"))).singleElement().satisfies(row -> assertThat(row).containsEntry("상태", "만료")
                .containsEntry("만료 사유", "NO_SESSION_BARS — 그 세션의 봉이 없음").containsEntry("스탑 가격", "50,600원").doesNotContainKeys("거절 사유", "체결 여부를 적는 때"));
        assertThat(stops).filteredOn(row -> "000270".equals(row.get("종목"))).singleElement().satisfies(row -> assertThat(row).containsEntry("상태", "취소")
                .containsEntry("취소 사유", "STOP_NOT_CONFIRMED — 확정 종가가 스탑가 위")
                .doesNotContainKeys("거절 사유", "스탑 가격", "스탑이 걸린 가격(체결가 아님)", "산 뒤 최고가", "체결 여부를 적는 때"));
        assertThat(ask.holdings("KR").get(0).body()).as("대기가 없음").doesNotContainKey("참고(대기 스탑)");

        decide("kr_claude", KR_FRI, RuleBookService.SCHEDULED, "2026-11-01T22:50:00Z", "NO_TRADE", "{}", null);
        assertThat(rows(ask.holdings("KR").get(0), STOPS)).as("다음 정기 결정 뒤에도 어제 것은 남음").hasSameSizeAs(krStops()).hasSize(2);
        decide("kr_claude", LocalDate.of(2026, 11, 2), RuleBookService.SCHEDULED, "2026-11-02T22:50:00Z", "NO_TRADE", "{}", null);
        assertThat(ask.holdings("KR").get(0).body()).containsEntry(STOPS, "없음(끝난 것은 2026-11-02 세션부터 봄)");
    }

    @Test
    @DisplayName("QA-1152 보유: 스탑이 없으면 두 칸 모두 '없음'이고, 정기 결정이 없는 계좌는 대기만 봤다고 적는다")
    void noStops() {
        assertThat(ask.holdings("US").get(0).body()).containsEntry(STOPS, "없음(정기 결정이 없어 대기만 봄)").containsEntry("재진입 금지", "없음");
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{}", null);
        store.insertOrder(order("claude", null, "AAA", "BUY", null, 7.0, "MANUAL", PaperBooks.ORDER_PENDING, null, null, MON));
        store.insertOrder(order("claude", null, "BBB", "SELL", 5, null, "CLAUDE", PaperBooks.ORDER_PENDING, null, null, MON));
        assertThat(ask.holdings("US").get(0).body()).as("스탑이 아닌 대기 주문은 매도라도 싣지 않음").containsEntry(STOPS, "없음(끝난 것은 2026-10-26 세션부터 봄)");
    }

    @Test
    @DisplayName("QA-1152 보유: 미국 스탑은 한 시간마다 적힌다고 밝히고, 관측가로 바로 판 스탑은 재진입 금지 줄에만 있다")
    void usStops() {
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{}", null);
        store.insertOrder(new Order(0, "claude", null, "ZZZ", "SELL", null, null, null, PaperBooks.MARKET, PaperBooks.SOURCE_STOP, PaperBooks.ORDER_PENDING, null,
                json("{\"stopMode\":\"" + PaperStopWatchJob.STOP_MODE + "\",\"stopPrice\":92,\"observedPrice\":91.5,\"barDate\":\"2026-10-27\"}"), MON,
                Instant.parse("2026-10-27T14:35:20Z"), TUE, null));
        filled(order("claude", null, "YYY", "SELL", 3, null, PaperBooks.SOURCE_STOP, "FILLED", null, "{\"stopPrice\":10,\"observedPrice\":9.5}", TUE), TUE);
        store.upsertLockout(new Lockout("claude", "YYY", LocalDate.of(2026, 11, 3), "트레일링 스탑 −8%: 최고가 $10.87 → 관측가 $9.5 (2026-10-27)"));

        AskSource source = ask.holdings("US").get(0);

        assertThat(rows(source, STOPS)).singleElement().satisfies(row -> assertThat(row).containsEntry("종목", "ZZZ").containsEntry("시점", "장중 시장가 10:36 ET")
                .containsEntry("스탑이 걸린 날", "2026-10-27").containsEntry("감지한 시각", "2026-10-27 23:35 KST").containsEntry("스탑이 걸린 가격(체결가 아님)", "$91.5")
                .containsEntry("체결 여부를 적는 때", "다음 장부 처리 때(시세를 한 시간마다 받은 뒤)"));
        assertThat(rows(source, "재진입 금지")).singleElement().satisfies(row -> assertThat(row).containsEntry("종목", "YYY"));
    }

    @Test
    @DisplayName("QA-1152 결정: 취소·만료의 까닭을 '거절 사유'라고 적지 않는다")
    void reasonIsNamedByStatus() {
        long id = decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "OK", "{}", null);
        store.insertOrder(order("claude", id, "AAA", "BUY", null, 7.0, "CLAUDE", PaperBooks.ORDER_CANCELLED, "다음 결정이 대신함", null, MON));
        store.insertOrder(order("claude", id, "BBB", "BUY", null, 7.0, "CLAUDE", PaperBooks.ORDER_EXPIRED, "그 세션에 체결되지 못함", null, MON));
        store.insertOrder(order("claude", id, "CCC", "BUY", null, 7.0, "CLAUDE", "REJECTED", "현금 부족", null, MON));
        List<Map<String, Object>> orders = rows(ask.decisions("US").get(0), "주문");
        assertThat(orders.get(0)).containsEntry("상태", "취소").containsEntry("취소 사유", "다음 결정이 대신함").doesNotContainKey("거절 사유");
        assertThat(orders.get(1)).containsEntry("상태", "만료").containsEntry("만료 사유", "그 세션에 체결되지 못함").doesNotContainKey("거절 사유");
        assertThat(orders.get(2)).containsEntry("상태", "검증에서 거절").containsEntry("거절 사유", "현금 부족");
    }

    @Test
    @DisplayName("QA-1152 한국의 대기 주문은 밤에 체결을 적기 전이라는 한 줄을 결정·장중 판단·대기 주문에 붙인다 — 대기가 없거나 미국이면 붙이지 않는다")
    void koreanPendingOrdersCarryTheLedgerNote() {
        Order stop = krStopDay();
        decide("kr_claude", KR_THU, RuleBookService.INTRADAY_1, "2026-10-30T05:50:00Z", "NO_TRADE", "{}", null);
        for (AskSource source : List.of(ask.decisions("KR").get(0), ask.intraday("KR").get(0), ask.orders("KR").get(0))) {
            assertThat(source.body().get("참고")).as(source.title()).isEqualTo("한국 장부는 체결을 거래일 20:30 KST 뒤에 한꺼번에 적음(장중 감시 스탑은 장중 기록 설정을 켰으면 먼저 적힐 수 있음)"
                    + " — 시각이 지난 주문의 '대기'는 아직 적지 않은 것이고, 체결되지 않았다는 뜻이 아님");
            assertThat(source.body().keySet().stream().toList()).as("주문보다 앞").startsWith("계좌", "참고");
        }
        store.markOrderFilled(stop.id(), Instant.parse("2026-10-30T12:05:00Z"));
        for (AskSource source : List.of(ask.decisions("KR").get(0), ask.intraday("KR").get(0), ask.orders("KR").get(0))) {
            assertThat(source.body()).as(source.title()).doesNotContainKey("참고");
        }
        long id = decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "OK", "{}", null);
        store.insertOrder(order("claude", id, "AAA", "BUY", null, 7.0, "CLAUDE", PaperBooks.ORDER_PENDING, null, null, MON));
        assertThat(ask.decisions("US").get(0).body()).as("미국은 매시 적음").doesNotContainKey("참고");
    }

    /** 한국 장부가 {@code collectedAt}에 받은 저장본까지 처리한 상태(null이면 처리한 적 없음). */
    private void krProcessed(String collectedAt) {
        Instant at = collectedAt == null ? null : Instant.parse(collectedAt);
        store.states.put("kr_claude", new BookState("kr_claude", 55_000.5, 100_234.56, 45_234.06, 45.13, at, at, null, null));
    }

    private Order krAt(Long decision, String ticker, String side, String source, LocalTime at, String reason, LocalDate asOf, LocalDate expires) {
        return new Order(0, "kr_claude", decision, ticker, side, null, null, null, PaperBooks.AT_MINUTE, source, PaperBooks.ORDER_PENDING, null, json(reason), asOf,
                Instant.parse("2026-10-29T22:50:00Z"), expires, null, at);
    }

    private static final String PASSED = "대기(장부가 2026-10-30 세션까지 처리했지만 체결되지 않음 — 뒤의 처리에서 체결되거나 만료)";

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 한국: 겨눈 세션의 밤 처리가 끝났는데도 대기인 주문은 '아직 적지 않은 것'이 아니라 그 처리에서 체결되지 않은 것이라고 적는다")
    void pendingAfterTheNightIsNotUnrecorded() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        decide("kr_claude", KR_THU, RuleBookService.SCHEDULED, "2026-10-29T22:50:00Z", "OK", "{}", null);
        long intraday = decide("kr_claude", KR_THU, RuleBookService.INTRADAY_1, "2026-10-30T05:50:00Z", "OK", "{}", null);
        store.insertOrder(krAt(intraday, "000660", "BUY", "CLAUDE", LocalTime.of(10, 47), "{}", KR_THU, LocalDate.of(2026, 11, 3)));

        for (String before : new String[]{null, "2026-10-29T12:05:00Z", "2026-10-30T11:29:59Z"}) {
            krProcessed(before);
            assertThat(rows(ask.orders("KR").get(0), "대기 주문").get(0)).as("마지막 처리 " + before).containsEntry("상태", "대기");
            assertThat(ask.orders("KR").get(0).body()).as("마지막 처리 " + before).containsKey("참고");
        }
        krProcessed("2026-10-30T11:30:00Z");
        assertThat(rows(ask.orders("KR").get(0), "대기 주문").get(0)).containsEntry("상태", PASSED);
        assertThat(rows(ask.intraday("KR").get(0), "장중 판단").get(0).get("주문").toString()).as("칸 이름 없이 이어 적어도 읽힘").contains(PASSED);
        for (AskSource source : List.of(ask.decisions("KR").get(0), ask.intraday("KR").get(0), ask.orders("KR").get(0))) {
            assertThat(source.body()).as(source.title()).doesNotContainKey("참고");
        }

        // 다음 세션을 겨눈 주문이 섞이면 머리의 한 줄은 '대기'뿐인 그 주문만 말합니다.
        store.insertOrder(krAt(intraday, "000270", "BUY", "CLAUDE", LocalTime.of(9, 10), "{}", KR_FRI, LocalDate.of(2026, 11, 4)));
        AskSource mixed = ask.orders("KR").get(0);
        assertThat(rows(mixed, "대기 주문")).extracting(row -> row.get("종목") + " " + row.get("상태")).containsExactlyInAnyOrder("000660 " + PASSED, "000270 대기");
        assertThat(mixed.body().get("참고").toString()).contains("상태가 '대기'뿐이면 그 처리 전");
    }

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 보유: 겨눈 세션의 밤 처리가 끝났는데도 대기인 스탑에는 지난 날짜를 '체결 여부를 적는 때'로 적지 않는다")
    void pendingStopAfterTheNightHasNoPastDate() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        store.insertOrder(nightStop("000270", PaperBooks.NEXT_OPEN, "PENDING"));     // 목요일 밤에 감지 — 금요일 시가를 겨눔
        krProcessed("2026-10-29T12:05:00Z");
        assertThat(rows(ask.holdings("KR").get(0), STOPS).get(0)).containsEntry("상태", "대기").containsEntry("체결 여부를 적는 때", "2026-10-30 20:30 KST 뒤 장부 처리 때");
        krProcessed("2026-10-30T12:05:00Z");
        assertThat(rows(ask.holdings("KR").get(0), STOPS).get(0)).containsEntry("상태", PASSED).containsEntry("체결 여부를 적는 때", "다음 장부 처리 때");
    }

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 한국: 달력이 모르는 해라 겨눈 세션을 셀 수 없으면 처리 전이라고도 처리했다고도 하지 않는다")
    void pendingWithoutACalendarIsUnknown() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        LocalDate last = LocalDate.of(2027, 12, 31);
        store.insertOrder(krAt(null, "000270", "SELL", PaperBooks.SOURCE_STOP, LocalTime.of(9, 10), "{}", last, LocalDate.of(2028, 1, 5)));
        krProcessed("2027-12-31T12:05:00Z");
        assertThat(rows(ask.holdings("KR").get(0), STOPS).get(0)).containsEntry("상태", "대기(겨눈 세션의 밤 처리가 끝났는지 모름)")
                .containsEntry("체결 여부를 적는 때", "다음 장부 처리 때");
        assertThat(ask.orders("KR").get(0).body()).doesNotContainKey("참고");
    }

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 보유: 장중에 먼저 적힐 수 있다는 말은 장중 시장가 스탑에만 붙는다 — 감시가 낸 지정 시각·종가 스탑은 설정을 켜도 밤에 적힌다(ADR 0045)")
    void onlyMarketStopsMayBeRecordedIntraday() {
        krStopDay();
        String watch = "{\"stopMode\":\"" + PaperStopWatchJob.STOP_MODE + "\",\"barDate\":\"2026-10-30\"}";
        store.insertOrder(krAt(null, "000270", "SELL", PaperBooks.SOURCE_STOP, LocalTime.of(9, 10), watch, KR_THU, KR_FRI));
        store.insertOrder(new Order(0, "kr_claude", null, "105560", "SELL", null, null, null, PaperBooks.NEXT_CLOSE, PaperBooks.SOURCE_STOP, PaperBooks.ORDER_PENDING,
                null, json(watch), KR_THU, Instant.parse("2026-10-30T06:22:00Z"), KR_FRI, null));
        assertThat(rows(ask.holdings("KR").get(0), STOPS)).extracting(row -> row.get("종목") + " " + row.get("체결 여부를 적는 때")).containsExactlyInAnyOrder(
                "가상전자(005930) 2026-10-30 20:30 KST 뒤 장부 처리 때(장중 기록 설정을 켰으면 그보다 먼저 적힐 수 있음)",
                "000270 2026-10-30 20:30 KST 뒤 장부 처리 때", "105560 2026-10-30 20:30 KST 뒤 장부 처리 때");
        assertThat(ask.orders("KR").get(0).body().get("참고").toString()).contains("장중 시장가로 낸 감시 스탑은");
    }

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 결정: 거절된 주문이 쌓여도 대기 스탑이 '왜 팔았어?'의 자료에서 빠지지 않는다 — 보유 자료와 같은 스탑을 본다")
    void waitingStopIsInDecisionsToo() {
        krStopDay();
        for (int i = 0; i < 60; i++) {
            store.insertOrder(new Order(0, "kr_claude", null, "000660", "BUY", null, 5.0, null, PaperBooks.MARKET, "CLAUDE", "REJECTED", "현금 부족", null, KR_THU,
                    Instant.parse("2026-10-30T05:50:00Z"), KR_FRI, null));
        }
        assertThat(rows(ask.holdings("KR").get(0), STOPS)).singleElement().satisfies(row -> assertThat(row).containsEntry("종목", "가상전자(005930)"));
        assertThat(krStops()).as("길이를 넘으면 뒤의 줄부터 빠지므로 대기가 앞").first().satisfies(row -> assertThat(row).containsEntry("종목", "가상전자(005930)")
                .containsEntry("상태", "대기").doesNotContainKey("체결가"));
        assertThat(krStops()).as("같은 주문을 두 번 싣지 않음").filteredOn(row -> "가상전자(005930)".equals(row.get("종목"))).hasSize(1);
    }

    @Test
    @Disabled("QA-1152 재현 — 다음 커밋이 고침")
    @DisplayName("QA-1152 결정: 체결된 스탑은 체결가를 따로 적고, 미국 시간별 스탑의 걸린 가격은 관측가라고 부른다")
    void filledStopHasItsFillPrice() {
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE", "{}", null);
        long id = store.insertOrder(order("claude", null, "YYY", "SELL", 3, null, PaperBooks.SOURCE_STOP, "FILLED", null, "{\"stopPrice\":10,\"observedPrice\":9.5}", TUE));
        store.insertFill(new Fill(0, id, "claude", "YYY", "SELL", 3, 9.48, 9.5, 20, 28.44, NOW, TUE, "t", false, NOW));
        assertThat(rows(ask.decisions("US").get(0), "결정 없이 코드가 낸 주문(스탑 등)")).singleElement().satisfies(row -> assertThat(row).containsEntry("체결가", "$9.48")
                .containsEntry("스탑이 걸린 관측가(체결가는 여기서 슬리피지를 뺀 값)", "$9.5").containsEntry("체결한 날", TUE.toString()));
    }

    @Test
    @DisplayName("조건: 보유 논거와 결정 때의 값을 싣고, 종목을 붙인 조건을 두 번 적지 않으며, 규칙 계좌에는 없다")
    void conditionsFromThePacket() throws IOException {
        book("rules", PaperBooks.KIND_RULES, "규칙 계좌", Book.MARKET_US, PaperBooks.ACTIVE);
        decide("rules", MON, RuleBookService.SCHEDULED, "2026-10-27T00:00:00Z", "NO_TRADE", "{}", golden("packet-us-ft-claude-continuity-scheduled.json"));
        decide("claude", MON, RuleBookService.SCHEDULED, "2026-10-27T13:46:00Z", "NO_TRADE",
                "{\"exposurePlan\":\"나눠서\",\"conditions\":[{\"metric\":\"us10y\",\"op\":\"ABOVE\",\"level\":4.75,\"then\":\"줄임\",\"ticker\":\"\"},"
                        + "{\"metric\":\"BBB\",\"op\":\"BELOW\",\"level\":10,\"then\":\"매도\",\"ticker\":\"BBB\"}]}",
                golden("packet-us-ft-claude-continuity-scheduled.json"));

        AskSource source = ask.conditions("US").get(0);

        assertThat(ask.conditions("US")).hasSize(1);
        assertThat(source.aiWritten()).isTrue();
        assertThat(rows(source, "보유 종목의 논거")).containsExactly(Map.of("종목", "BBB", "산 결정의 기준일", "2026-10-23", "논거", "현금흐름 무결성",
                "무효화 조건", "유가 급락 시 논거 폐기"));
        assertThat(rows(source, "보유 종목의 조건")).hasSize(2).last().satisfies(row -> assertThat(row).containsEntry("조건", "brent 90 아래")
                .containsEntry("결정 때 값", "82.5").containsEntry("충족 여부", "충족"));
        assertThat(rows(source, "앞 결정에서 이어받은 조건")).extracting(row -> row.get("조건") + " " + row.get("결정 때 값") + " " + row.get("충족 여부"))
                .containsExactly("us10y 5 위 5.05 충족", "cpi 3 위 — 평가 불가");
        assertThat(rows(source, "이번 결정이 새로 남긴 조건").get(0)).containsEntry("조건", "us10y 4.75 위").doesNotContainKeys("결정 때 값", "종목");
        assertThat(rows(source, "이번 결정이 새로 남긴 조건").get(1)).containsEntry("종목", "BBB");
        assertThat(source.body()).containsEntry("노출을 바꿀 계획", "나눠서");
        assertThat(source.body().get("참고").toString()).contains("2026-10-27 22:46 KST");
    }

    @Test
    @DisplayName("조건의 외국인 순매수만 억 원을 붙인다 — 다른 값의 단위는 짐작하지 않는다")
    void onlyForeignNetHasAKnownUnit() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        decide("kr_claude", KR_THU, RuleBookService.SCHEDULED, "2026-10-29T13:30:00Z", "NO_TRADE", "{}", json("""
                {"10b_carried":{"conditions":[
                  {"metric":"kospiForeignNet5","op":"BELOW","level":-12345,"then":"줄임","ticker":null,"current":-8000.5,"status":"미충족"},
                  {"metric":"usdkrw","op":"ABOVE","level":1360,"then":"현금","ticker":null,"current":1364,"status":"충족"}]}}"""));
        AskSource source = ask.conditions("KR").get(0);
        assertThat(source.title()).contains("기준일 2026-10-29");
        assertThat(rows(source, "앞 결정에서 이어받은 조건")).extracting(row -> row.get("조건") + " / " + row.get("결정 때 값"))
                .containsExactly("kospiForeignNet5 -12,345억 원 아래 / -8,000.5억 원", "usdkrw 1,360 위 / 1,364");
    }

    @Test
    @DisplayName("한국 결정의 겨눈 세션은 휴장을 건너뛴 다음 거래일이고, 휴일을 모르는 해는 기준일로 적는다")
    void targetSessionFollowsTheKoreanCalendar() {
        book("kr_claude", PaperBooks.KIND_CLAUDE, "한국 Claude 계좌1", Book.MARKET_KR, PaperBooks.ACTIVE);
        decide("kr_claude", LocalDate.of(2026, 12, 24), RuleBookService.SCHEDULED, "2026-12-27T22:50:00Z", "NO_TRADE", "{}", null);
        assertThat(ask.decisions("KR").get(0).title()).as("12-25 성탄절과 주말").isEqualTo("한국 Claude 계좌1 정기 결정 · 2026-12-28 세션");
        assertThat(ask.decisions("KR").get(0).asOf()).isEqualTo(Instant.parse("2026-12-27T22:50:00Z"));

        KrFixtures.stubHolidays(reader, null);
        AskSource unknown = ask.decisions("KR").get(0);
        assertThat(unknown.title()).isEqualTo("한국 Claude 계좌1 정기 결정 · 기준일 2026-12-24");
        assertThat(unknown.body()).doesNotContainKey("겨눈 세션");
    }

    @Test
    @DisplayName("복기: 더 나중에 실패한 주가 있어도 정상으로 끝난 가장 최근 주를 싣는다")
    void latestGoodReview() {
        review(LocalDate.of(2026, 10, 16), Review.OK, "{\"recurringErrors\":[\"오래된 것\"]}");
        review(FRI, Review.OK, "{\"recurringErrors\":[\"늦은 매도\"],\"keep\":[],\"watchItems\":[\"금리\"],\"verdicts\":[]}");
        review(LocalDate.of(2026, 10, 30), "API_ERROR", null);

        AskSource source = ask.review("US").orElseThrow();

        assertThat(source.key()).isEqualTo("review:US");
        assertThat(source.aiWritten()).isTrue();
        assertThat(source.body()).containsEntry("복기한 주의 마지막 거래일", "2026-10-23").containsEntry("반복된 오류", List.of("늦은 매도"))
                .containsEntry("지킬 것", "없음").containsEntry("지켜볼 것", List.of("금리"));
        assertThat(ask.review("KR")).isEmpty();
    }

    private void review(LocalDate week, String status, String response) {
        store.insertReviewIfAbsent(new Review(week, 1, json("{}"), "{}", response == null ? null : json(response), null, "m", null, status, null, null, 1, 0, NOW,
                Book.MARKET_US));
    }

    @Test
    @DisplayName("브리핑: 사실과 AI 해석을 따로 싣고, 사실에 섞인 결정 요약·조건(모델의 글)은 뺀다. 보낸 글은 고치지 않고 그대로 준다")
    void briefingIsSplitByAuthor() {
        JsonNode facts = json("""
                {"market":"US","session":"2026-10-26","closeKst":"2026-10-27 05:00 KST","macro":[{"key":"vix","name":"가상지수","price":17.25,"pct":-3.4},
                  {"key":"x","name":"빈 값","price":null,"pct":null}],
                 "books":[{"code":"claude","label":"Claude 계좌1","nav":100234.56,"navDate":"2026-10-26","dayPct":0.42,"exposurePct":45.1,
                   "positions":[{"ticker":"AAA","weightPct":4.5,"unrealizedPct":12.5}],"fills":[],"pending":[],
                   "decisions":[{"summary":"결정요약표식"}],"conditions":[{"metric":"us10y","then":"조건표식"}]}],"notes":[]}""");
        when(briefings.latest("US")).thenReturn(Optional.of(new BriefingStore.Row("US", MON, "SENT", facts,
                json("{\"headline\":\"한 줄\",\"reading\":\"해석\",\"accounts\":\"계좌 글\",\"tomorrow\":[\"볼 것\"],\"strategy\":\"\",\"caveats\":\"한계\"}"),
                "<b>보낸 글</b>", "m", null, null, NOW, NOW)));

        List<AskSource> found = ask.briefing("US");

        assertThat(found).extracting(AskSource::key).containsExactly("briefing:US:facts", "briefing:US:response");
        assertThat(found).extracting(AskSource::aiWritten).containsExactly(false, true);
        assertThat(found.get(0).body().toString()).contains("가상지수 17.25 (전일 대비 -3.4%)").contains("빈 값 —").contains("$100,234.56 (2026-10-26 기준)")
                .contains("+0.42%").contains("AAA 비중 4.5% 평가손익률 +12.5%").doesNotContain("결정요약표식", "조건표식");
        assertThat(found.get(1).body()).containsEntry("해석", "해석").containsEntry("다음 거래일에 볼 것", List.of("볼 것")).doesNotContainKey("전략 의견");
        assertThat(ask.briefingMessage("US")).contains("<b>보낸 글</b>");
    }

    @Test
    @DisplayName("QA-1121 브리핑의 이어받은 시장 값은 문답 자료에서도 이전 값으로 적는다(등락률을 오늘 것처럼 적지 않음)")
    void carriedOverMarketValuesAreMarked() {
        when(briefings.latest("US")).thenReturn(Optional.of(new BriefingStore.Row("US", MON, "FACTS_ONLY", json("""
                {"session":"2026-10-26","macro":[{"key":"us10y","name":"미 10년","price":4.612,"pct":0.8,"isStale":true,"lastTs":"2026-10-23 05:59 KST"},
                  {"key":"vix","name":"가상지수","price":17.25,"pct":-3.4}]}"""), null, null, null, null, null, NOW, null)));
        assertThat(ask.briefing("US")).singleElement().satisfies(s -> assertThat(s.body().toString())
                .contains("미 10년 4.612 — 이전 값 · 2026-10-23 05:59 KST").doesNotContain("+0.8%").contains("가상지수 17.25 (전일 대비 -3.4%)"));
    }

    @Test
    @DisplayName("해석을 만들지 못한 브리핑은 사실 하나뿐이고, 보낸 글이 없으면 빈 값이다")
    void factsOnlyBriefing() {
        when(briefings.latest("US")).thenReturn(Optional.of(new BriefingStore.Row("US", MON, "FACTS_ONLY", json("{\"session\":\"2026-10-26\"}"), null, null,
                null, null, "오류글표식", NOW, null)));
        assertThat(ask.briefing("US")).singleElement().satisfies(s -> assertThat(s.body().toString()).contains("시장 값=없음").doesNotContain("오류글표식"));
        assertThat(ask.briefingMessage("US")).isEmpty();
    }

    @Test
    @DisplayName("텔레그램 명령의 자료: 대기 주문만, 최근 체결, 정기 작업의 상태")
    void commandSources() {
        assertThat(ask.orders("US").get(0).body()).containsEntry("대기 주문", "없음");
        assertThat(ask.fills("US").get(0).body()).containsEntry("최근 체결", "없음");
        long filled = store.insertOrder(order("claude", null, "AAA", "BUY", 12, null, "CLAUDE", "FILLED", null, null, MON));
        store.insertOrder(order("claude", null, "BBB", "BUY", null, 5.0, "CLAUDE", "PENDING", null, null, MON));
        store.insertFill(new Fill(0, filled, "claude", "AAA", "BUY", 12, 45.25, 45.2, 10, 543, NOW, TUE, "t", false, NOW, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));

        assertThat(rows(ask.orders("US").get(0), "대기 주문")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("종목", "BBB").containsEntry("상태", "대기").containsEntry("만료일", "2026-11-02"));
        AskSource fills = ask.fills("US").get(0);
        assertThat(fills.asOf()).isEqualTo(NOW);
        assertThat(rows(fills, "최근 체결")).containsExactly(Map.of("종목", "AAA", "구분", "매수", "수량", "12주", "체결가", "$45.25",
                "체결 시각", "2026-10-28 00:00 KST"));

        AskSource status = ask.status("US").orElseThrow();
        assertThat(status.key()).isEqualTo("status:US");
        assertThat(status.body()).containsEntry("정기 작업", "켜짐").containsEntry("가격 수집 시각", "—").containsKey("오늘 AI 호출");
    }

    @Test
    @DisplayName("모든 자료의 값은 글·글의 목록·칸이 글인 줄의 목록뿐이다 — 텔레그램과 프롬프트가 같은 규칙으로 그린다")
    void bodiesAreTextOnly() throws IOException {
        manualRejectedAndStops();
        store.upsertPosition(new Position("claude", "AAA", 100, 40, FRI, FRI_CLOSE, 48, FRI_CLOSE, 45.0, FRI_CLOSE, true, FRI, 40, null));
        List<AskSource> all = new ArrayList<>(ask.decisions("US"));
        all.addAll(ask.intraday("US"));
        all.addAll(ask.holdings("US"));
        all.addAll(ask.orders("US"));
        all.addAll(ask.fills("US"));
        ask.status("US").ifPresent(all::add);
        assertThat(all).hasSize(6).allSatisfy(source -> source.body().values().forEach(PaperAskReaderTest::textOnly));
    }

    private static void textOnly(Object value) {
        if (value instanceof List<?> list) {
            assertThat(list).isNotEmpty();
            list.forEach(row -> {
                if (row instanceof Map<?, ?> cells) {
                    assertThat(cells.values()).allSatisfy(cell -> assertThat(cell).isInstanceOf(String.class));
                } else {
                    assertThat(row).isInstanceOf(String.class);
                }
            });
        } else {
            assertThat(value).isInstanceOf(String.class);
        }
    }
}
