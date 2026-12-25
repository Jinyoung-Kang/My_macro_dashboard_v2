package com.macrodash.feature.paper;

import com.macrodash.analytics.TradingCalendar;
import com.macrodash.analytics.UsMarketCalendar;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.Lockout;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.OrderFill;
import com.macrodash.store.PaperStore.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 손절 뒤 다시 들어오는 길({@link ReturnPath}) — 기준 비중 표와 성향 글의 대조, 스위치 읽기, 장부에서 세어 남기는 기록. 식의 손계산은
 * {@code ReturnShareTest}, 보내는 글이 그대로인지는 {@code PacketBuilderTest}·{@code KrPacketBuilderTest}·{@code FreeTimingDecisionTest}·
 * {@code KrStartTest}가 봅니다.
 */
class ReturnPathTest {

    private static final TradingCalendar US = UsMarketCalendar.CALENDAR;
    private static final LocalDate MON = PaperFixtures.MON;
    private static final String C2 = PaperBooks.CLAUDE2;
    private static final Pattern RANGE = Pattern.compile("위험자산 비중은 보통 (\\d+)~(\\d+)%");

    private FakePaperStore store;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
    }

    // ------------------------------------------------------------------ 재료(다른 시험도 씀)
    /** 체결 하나 — 근거 주문의 출처({@code source})와 매매 방향, 체결일, 금액(= 수량 100 × 가격). */
    static void fill(FakePaperStore store, String book, String ticker, String side, String source, LocalDate day, double gross) {
        Instant at = day.atTime(15, 0).toInstant(java.time.ZoneOffset.UTC);
        long order = store.insertOrder(new Order(0, book, null, ticker, side, 100, null, null, PaperBooks.IMMEDIATE, source,
                PaperBooks.ORDER_FILLED, null, null, day, at, day.plusDays(7), at));
        store.insertFill(new Fill(0, order, book, ticker, side, 100, gross / 100, gross / 100, 0, gross, at, day, "paper.quotes", false, at));
    }

    static void stop(FakePaperStore store, String book, String ticker, LocalDate day, double gross) {
        fill(store, book, ticker, PaperBooks.SELL, PaperBooks.SOURCE_STOP, day, gross);
    }

    static void nav(FakePaperStore store, String book, LocalDate day, double nav) {
        store.nav.computeIfAbsent(book, k -> new TreeMap<>()).put(day, new NavRow(book, day, nav, nav, 0, 0, true));
    }

    private static Position holding(String ticker, int qty, double avgCost, Double lastPrice) {
        return new Position(C2, ticker, qty, avgCost, PaperFixtures.FRI, PaperFixtures.FRI_CLOSE, avgCost, PaperFixtures.FRI_CLOSE,
                lastPrice, PaperFixtures.FRI_CLOSE, false, PaperFixtures.FRI, avgCost, null);
    }

    private static JsonNode us(String mode) {
        return MAPPER.readTree("{\"continuity\":true,\"claude2\":{\"returnPath\":\"" + mode + "\",\"riskProfile\":\"적극투자형\"}}");
    }

    private Map<String, Object> record(JsonNode body, String kind, ReturnPath.Ledger ledger) {
        return ReturnPath.record(store, US, C2, true, body, PaperSettings.from(body), MON, kind, ledger);
    }

    /** 기록의 숫자(패킷처럼 정수로 떨어지면 정수로 적힘) — null이면 null. */
    private static Double number(Map<String, Object> record, String key) {
        assertThat(record).containsKey(key);
        return record.get(key) == null ? null : ((Number) record.get(key)).doubleValue();
    }

    // ------------------------------------------------------------------ 기준 비중
    @Test
    @DisplayName("기준 비중 = 성향 글이 적은 위험자산 비중 범위의 아래 끝(계획 D-3) — 성향 넷이 같고, 글의 범위를 고치면 이 시험이 표도 고치게 한다")
    void baseIsTheLowerEndOfTheProfileText() {
        Map<String, Integer> fromText = new LinkedHashMap<>();
        ClaudePrompts.CLAUDE2_RISK_PROFILE_LINES.forEach((profile, line) -> {
            Matcher m = RANGE.matcher(line);
            assertThat(m.find()).as("범위 문장이 있어야 함: " + profile).isTrue();
            fromText.put(profile, Integer.parseInt(m.group(1)));
            assertThat(Integer.parseInt(m.group(1))).isLessThan(Integer.parseInt(m.group(2)));
            assertThat(m.find()).as("범위 문장은 하나: " + profile).isFalse();
        });
        assertThat(ReturnPath.BASE_PCT).isEqualTo(fromText).containsOnlyKeys(Claude2Settings.RISK_PROFILES);
        assertThat(ReturnPath.BASE_PCT).containsEntry("공격투자형", 80).containsEntry("적극투자형", 60)
                .containsEntry("위험중립형", 40).containsEntry("안정추구형", 20);
    }

    // ------------------------------------------------------------------ 스위치
    @Test
    @DisplayName("스위치: 계좌2 + 자유 시점 판 + 그 시장의 이어받기일 때만 — 키가 없거나 세 값 밖이면 OFF, 시장마다 따로, 다른 계좌는 늘 OFF")
    void modeNeedsAccountTwoFreeTimingAndContinuity() {
        JsonNode shadow = us("SHADOW");
        assertThat(ReturnPath.modeFor(C2, true, shadow)).isEqualTo(ReturnPath.Mode.SHADOW);
        assertThat(ReturnPath.modeFor(C2, true, us("ON"))).isEqualTo(ReturnPath.Mode.ON);
        assertThat(ReturnPath.modeFor(C2, true, us("OFF"))).isEqualTo(ReturnPath.Mode.OFF);
        assertThat(ReturnPath.modeFor(C2, false, shadow)).as("자유 시점 판이 아님").isEqualTo(ReturnPath.Mode.OFF);
        assertThat(ReturnPath.modeFor(C2, true, MAPPER.readTree("{\"claude2\":{\"returnPath\":\"SHADOW\"}}"))).as("이어받기 꺼짐")
                .isEqualTo(ReturnPath.Mode.OFF);
        for (String bad : List.of("\"shadow\"", "true", "null", "1", "\"\"")) {
            assertThat(ReturnPath.modeFor(C2, true, MAPPER.readTree("{\"continuity\":true,\"claude2\":{\"returnPath\":" + bad + "}}")))
                    .as(bad).isEqualTo(ReturnPath.Mode.OFF);
        }
        assertThat(ReturnPath.modeFor(C2, true, MAPPER.readTree("{\"continuity\":true}"))).as("키가 없는 옛 행").isEqualTo(ReturnPath.Mode.OFF);
        assertThat(ReturnPath.modeFor(C2, true, null)).isEqualTo(ReturnPath.Mode.OFF);

        JsonNode kr = MAPPER.readTree("{\"kr\":{\"continuity\":true,\"claude2\":{\"returnPath\":\"SHADOW\"}}}");
        assertThat(ReturnPath.modeFor(PaperBooks.KR_CLAUDE2, true, kr)).isEqualTo(ReturnPath.Mode.SHADOW);
        assertThat(ReturnPath.modeFor(C2, true, kr)).as("한국 키는 미국 계좌에 들지 않음").isEqualTo(ReturnPath.Mode.OFF);
        assertThat(ReturnPath.modeFor(PaperBooks.KR_CLAUDE2, true, shadow)).as("미국 키는 한국 계좌에 들지 않음").isEqualTo(ReturnPath.Mode.OFF);
        JsonNode both = MAPPER.readTree("{\"continuity\":true,\"claude2\":{\"returnPath\":\"SHADOW\"},"
                + "\"kr\":{\"continuity\":true,\"claude2\":{\"returnPath\":\"SHADOW\"}}}");
        for (String other : List.of(PaperBooks.CLAUDE, PaperBooks.KR_CLAUDE, PaperBooks.RULES, PaperBooks.KR_RULES)) {
            assertThat(ReturnPath.modeFor(other, true, both)).as(other).isEqualTo(ReturnPath.Mode.OFF);
        }
        assertThat(ReturnPath.Mode.DEFAULT).isEqualTo(ReturnPath.Mode.OFF);
    }

    @Test
    @DisplayName("설정 키 — 두 시장 모두 OFF·SHADOW·ON 가운데 하나, 기본 OFF, 규칙 계좌 영향 없음. ON도 저장은 받고, 다른 값은 거절")
    void settingKeys() {
        PaperSettingsService settings = PaperFixtures.settings(store);
        settings.current();
        for (String key : List.of(ReturnPath.US_KEY, ReturnPath.KR_KEY)) {
            PaperSettingKeys.Spec spec = PaperSettingKeys.find(key).orElseThrow();
            assertThat(spec.type()).isEqualTo(PaperSettingKeys.Type.CHOICE);
            assertThat(spec.options()).containsExactly("OFF", "SHADOW", "ON");
            assertThat(spec.affectsRules()).isFalse();
            assertThat(PaperSettingsService.valueAt(settings.defaultsJson(), key).asString()).isEqualTo("OFF");
            for (String value : List.of("SHADOW", "ON", "OFF")) {
                assertThat(settings.update(MAPPER.valueToTree(Map.of(key, value))).get("changedKeys")).isEqualTo(List.of(key));
                assertThat(PaperSettingsService.valueAt(store.settings.body(), key).asString()).isEqualTo(value);
            }
            assertThatThrownBy(() -> settings.update(MAPPER.valueToTree(Map.of(key, "켬"))))
                    .hasMessageContaining("OFF · SHADOW · ON");
        }
        assertThat(PaperSettingKeys.find(ReturnPath.KR_KEY).orElseThrow().description())
                .contains("실제 매매에는 따르는 책이 한국 계좌2일 때만 번짐");
    }

    // ------------------------------------------------------------------ 기록
    @Test
    @DisplayName("기록: SHADOW인 정기·수동 결정만 — OFF·ON·출발 결정은 null. ON은 값만 있고 아직 동작이 없어 SHADOW처럼 남기지도 않는다")
    void onlyShadowIsRecorded() {
        ReturnPath.Ledger ledger = new ReturnPath.Ledger(100_000.0, List.of());
        for (String kind : List.of(RuleBookService.SCHEDULED, RuleBookService.MANUAL)) {
            assertThat(record(us("SHADOW"), kind, ledger)).as(kind).containsEntry("mode", "SHADOW").doesNotContainKey("failed");
            assertThat(record(us("OFF"), kind, ledger)).isNull();
            assertThat(record(us("ON"), kind, ledger)).as("ON은 다음 단계").isNull();
        }
        assertThat(record(us("SHADOW"), RuleBookService.INITIAL, ledger)).isNull();
    }

    @Test
    @DisplayName("기록의 값 — 현금성(SHY)은 위험에서 빼고, 관측 가격이 없는 보유는 평단으로, 스탑은 STOP 매도 체결만(판단 매도·STOP 아닌 매수 제외), "
            + "금액은 체결 금액·순자산은 체결 전 거래일. 성향이 바뀌면 기준이 바뀐다")
    void countsFromTheLedger() {
        LocalDate thu = LocalDate.of(2026, 10, 22);
        nav(store, C2, LocalDate.of(2026, 10, 21), 90_000);
        nav(store, C2, thu, 95_000);
        stop(store, C2, "AAA", thu, 4_500);                                                       // 4,500 ÷ 90,000 = 5%
        fill(store, C2, "BBB", PaperBooks.SELL, "CLAUDE", thu, 9_000);                            // 판단 매도 — 스탑이 아님
        fill(store, C2, "CCC", PaperBooks.BUY, "CLAUDE", thu, 9_000);
        stop(store, PaperBooks.CLAUDE, "ZZZ", thu, 50_000);                                       // 다른 계좌의 스탑

        Map<String, Object> r = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0,
                List.of(holding("SHY", 500, 80, 82.0), holding("CCC", 100, 90, 101.0), holding("DDD", 100, 99, null))));

        assertThat(r.keySet()).containsExactly("mode", "asOf", "nextSession", "nav", "riskProfile", "riskPct", "basePct", "gapPct",
                "waitingPct", "returnNowPct", "missing", "lockoutTradingDays", "stopCount", "stops");
        JsonNode json = MAPPER.valueToTree(r);
        assertThat(json.path("asOf").asString()).isEqualTo("2026-10-26");
        assertThat(json.path("nextSession").asString()).isEqualTo("2026-10-27");
        assertThat(json.path("riskProfile").asString()).isEqualTo("적극투자형");
        assertThat(json.path("riskPct").asDouble()).as("(100 × 101 + 100 × 99) ÷ 100,000").isEqualTo(20.0);
        assertThat(json.path("basePct").asDouble()).isEqualTo(60);
        assertThat(json.path("gapPct").asDouble()).isEqualTo(40);
        assertThat(json.path("waitingPct").asDouble()).isEqualTo(5);
        assertThat(json.path("returnNowPct").asDouble()).isEqualTo(35);
        assertThat(json.path("missing").isEmpty()).isTrue();
        assertThat(json.path("lockoutTradingDays").asInt()).isEqualTo(20);
        assertThat(json.path("stopCount").asInt()).isEqualTo(1);
        assertThat(json.path("stops").size()).isEqualTo(1);
        assertThat(json.path("stops").get(0).toString()).isEqualTo("{\"ticker\":\"AAA\",\"filledOn\":\"2026-10-22\",\"amount\":4500,"
                + "\"navDate\":\"2026-10-21\",\"navBefore\":90000,\"removedPct\":5,\"elapsedTradingDays\":2,"
                + "\"lockedUntil\":\"2026-11-19\",\"waiting\":true,\"reason\":null}");

        JsonNode aggressive = MAPPER.readTree("{\"continuity\":true,\"claude2\":{\"returnPath\":\"SHADOW\",\"riskProfile\":\"공격투자형\"}}");
        Map<String, Object> other = record(aggressive, RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));
        assertThat(number(other, "basePct")).isEqualTo(80);
        assertThat(number(other, "gapPct")).isEqualTo(80);
    }

    @Test
    @DisplayName("비어 있는 것은 null과 이유 — 체결 기록이 하나도 없으면 스탑 수·기다리는 몫이 null, 장부가 없으면 위험 비중이 null(0으로 채우지 않음)")
    void unknownStaysNull() {
        Map<String, Object> noFills = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));
        assertThat(number(noFills, "riskPct")).isZero();
        assertThat(number(noFills, "gapPct")).isEqualTo(60);
        assertThat(noFills).containsEntry("stopCount", null).containsEntry("waitingPct", null).containsEntry("returnNowPct", null);
        assertThat(noFills.get("missing").toString()).contains("waitingPct=체결 기록이 비어 있음");

        fill(store, C2, "CCC", PaperBooks.BUY, "CLAUDE", LocalDate.of(2026, 10, 22), 9_000);
        Map<String, Object> noStops = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(null, List.of()));
        assertThat(number(noStops, "waitingPct")).as("체결은 있고 스탑은 없음 = 센 0").isZero();
        assertThat(noStops).containsEntry("stopCount", 0)
                .containsEntry("nav", null).containsEntry("riskPct", null).containsEntry("gapPct", null).containsEntry("returnNowPct", null);
        assertThat(noStops.get("missing").toString()).contains("riskPct=순자산을 알 수 없음");
    }

    @Test
    @DisplayName("스탑 줄은 최근 40거래일·12줄까지(새것부터), 합계와 스탑 수는 전부로 센다")
    @SuppressWarnings("unchecked")
    void rowsAreCappedButSumsAreNot() {
        LocalDate day = LocalDate.of(2026, 10, 23);
        nav(store, C2, LocalDate.of(2026, 10, 22), 100_000);
        for (int i = 0; i < 15; i++) {
            stop(store, C2, String.format("T%02d", i), day, 1_000);                               // 15건 × 1%
        }
        LocalDate forty = LocalDate.of(2026, 8, 28);                                              // 10-26까지 40거래일(노동절 9-7 휴장)
        assertThat(US.tradingDaysBetween(forty, MON)).isEqualTo(40);
        stop(store, C2, "OLD", LocalDate.of(2026, 8, 27), 1_000);

        Map<String, Object> r = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));

        assertThat(r).containsEntry("stopCount", 16);
        assertThat(number(r, "waitingPct")).isEqualTo(15);
        assertThat((List<Map<String, Object>>) r.get("stops")).hasSize(ReturnPath.MAX_ROWS).extracting(row -> row.get("ticker"))
                .startsWith("T00", "T01").doesNotContain("OLD");

        FakePaperStore few = new FakePaperStore();
        stop(few, C2, "EDGE", forty, 1_000);
        stop(few, C2, "OLD", LocalDate.of(2026, 8, 27), 1_000);
        store = few;
        Map<String, Object> edge = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));
        assertThat((List<Map<String, Object>>) edge.get("stops")).extracting(row -> row.get("ticker")).containsExactly("EDGE");
        assertThat(edge).containsEntry("stopCount", 2);
        assertThat(number(edge, "waitingPct")).as("금지가 끝난 스탑의 순자산을 몰라도 합계는 셈").isZero();
    }

    @Test
    @DisplayName("읽기나 계산이 실패하면 예외 대신 이유만 남긴다 — 저장소가 던져도, 달력이 모르는 해에 닿아도 결정은 이 값과 상관없이 진행한다")
    void failureIsRecordedNotThrown() {
        store = new FakePaperStore() {
            @Override
            public List<OrderFill> fillsWithOrders(String code) {
                throw new org.springframework.dao.DataAccessResourceFailureException("합성 장애 " + "x".repeat(400));
            }
        };
        Map<String, Object> broken = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));
        assertThat(broken).containsOnlyKeys("mode", "failed").containsEntry("mode", "SHADOW");
        assertThat(broken.get("failed").toString()).contains("합성 장애").hasSizeLessThanOrEqualTo(201);

        FakePaperStore kr = new FakePaperStore();
        stop(kr, PaperBooks.KR_CLAUDE2, "005930", LocalDate.of(2026, 12, 16), 1_000_000);
        JsonNode body = MAPPER.readTree("{\"kr\":{\"continuity\":true,\"claude2\":{\"returnPath\":\"SHADOW\"}}}");
        TradingCalendar only2026 = new com.macrodash.analytics.KrxCalendar(KrPaperMarket.holidaysByYear(KrFixtures.holidaysPayload(2026)),
                List.of(), Map.of());
        Map<String, Object> unknownYear = ReturnPath.record(kr, only2026, PaperBooks.KR_CLAUDE2, true, body, PaperSettings.from(body),
                LocalDate.of(2026, 12, 17), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000_000.0, List.of()));
        assertThat(unknownYear).containsOnlyKeys("mode", "failed");
        assertThat(unknownYear.get("failed").toString()).contains("2027");
    }

    @Test
    @DisplayName("금지 마지막 날은 장부의 재진입 금지 줄과 같다 — 장부가 판 스탑 하나로 lockedUntil = paper_lockouts의 날짜, 금액 = 체결 금액")
    void lockedUntilMatchesTheLedgersLockout() {
        PaperMarketData marketData = mock(PaperMarketData.class);
        when(marketData.history(anyCollection(), any(), any())).thenReturn(Map.of());
        PaperFixtures.activeBook(store, C2, PaperBooks.KIND_CLAUDE, 0, null);
        PaperFixtures.position(store, C2, "AAA", 100, 95, 100, 100.0, PaperFixtures.FRI, 100);
        nav(store, C2, PaperFixtures.FRI, 10_000);
        new PaperLedgerService(store, marketData, MAPPER).process(PaperFixtures.quotes(PaperFixtures.MON_INTRADAY,
                PaperFixtures.bar("AAA", PaperFixtures.FRI, 100, MON, 91.9)));
        Lockout lockout = store.lockouts(C2).get(0);

        Map<String, Object> r = record(us("SHADOW"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(9_176.0, store.positions(C2)));

        JsonNode row = MAPPER.valueToTree(r).path("stops").get(0);
        assertThat(row.path("ticker").asString()).isEqualTo(lockout.ticker());
        assertThat(row.path("lockedUntil").asString()).isEqualTo(lockout.untilTradingDate().toString()).isEqualTo("2026-11-23");
        assertThat(row.path("amount").asDouble()).as("100 × 91.9 × 0.9995 = 9,185.405").isEqualTo(9_185.41, offset(0.011));
        assertThat(row.path("removedPct").asDouble()).isEqualTo(91.85, offset(0.011));
        assertThat(row.path("elapsedTradingDays").asInt()).isZero();
    }
}
