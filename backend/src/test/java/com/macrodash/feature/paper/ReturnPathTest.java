package com.macrodash.feature.paper;

import com.macrodash.Golden;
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
import tools.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
 * 손절 뒤 다시 들어오는 길({@link ReturnPath}, ADR 0063) — 기준 비중 표와 성향 글의 대조, 스위치 읽기, 장부에서 세어 남기는 기록, 켠 판(ON)의 섹션·고정
 * 문단·응답 스키마·주문 뒤 기록. 식의 손계산은 {@code ReturnShareTest}, 끈 판·SHADOW의 글이 그대로인지와 켠 판의 패킷·요청은
 * {@code PacketBuilderTest}·{@code KrPacketBuilderTest}·{@code FreeTimingDecisionTest}·{@code KrStartTest}, 복기 입력은 {@code ReviewServiceTest}·
 * {@code KrReviewServiceTest}가 봅니다.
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
        assertThat(PaperSettingKeys.find(ReturnPath.US_KEY).orElseThrow().description()).as("설정 화면의 설명이 켠 판의 칸 이름을 적음")
                .contains(ReturnPath.SECTION).contains(ReturnPath.REASON_KEY).contains("5%p 넘게").doesNotContain("아직 동작이 없음");
    }

    // ------------------------------------------------------------------ 기록
    @Test
    @DisplayName("기록: SHADOW·ON인 정기·수동 결정만 — OFF와 출발 결정은 null. ON의 기록은 mode 말고는 SHADOW와 같다(같은 계산)")
    void shadowAndOnAreRecorded() {
        ReturnPath.Ledger ledger = new ReturnPath.Ledger(100_000.0, List.of());
        for (String kind : List.of(RuleBookService.SCHEDULED, RuleBookService.MANUAL)) {
            assertThat(record(us("SHADOW"), kind, ledger)).as(kind).containsEntry("mode", "SHADOW").doesNotContainKey("failed");
            assertThat(record(us("OFF"), kind, ledger)).isNull();
            Map<String, Object> on = record(us("ON"), kind, ledger);
            assertThat(on).as(kind).containsEntry("mode", "ON");
            Map<String, Object> shadow = record(us("SHADOW"), kind, ledger);
            on.remove("mode");
            shadow.remove("mode");
            assertThat(on).isEqualTo(shadow);
        }
        assertThat(record(us("SHADOW"), RuleBookService.INITIAL, ledger)).isNull();
        assertThat(record(us("ON"), RuleBookService.INITIAL, ledger)).as("출발 결정에는 되돌릴 비중이 없음").isNull();
        assertThat(ReturnPath.on(MAPPER.readTree("{\"mode\":\"ON\"}"))).isTrue();
        for (String not : List.of("{\"mode\":\"SHADOW\"}", "{}", "null", "[]", "\"ON\"")) {
            assertThat(ReturnPath.on(MAPPER.readTree(not))).as(not).isFalse();
        }
        assertThat(ReturnPath.on(null)).isFalse();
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

    // ------------------------------------------------------------------ 켠 판의 섹션
    @Test
    @DisplayName("켠 판의 섹션 10d_return — 기록에서만 만들어 같은 값이고, 손으로 다시 셀 때 쓰는 금액·순자산은 싣지 않는다. OFF·SHADOW는 섹션이 없다")
    void sectionShowsTheRecordedCounts() {
        LocalDate thu = LocalDate.of(2026, 10, 22);
        nav(store, C2, LocalDate.of(2026, 10, 21), 90_000);
        stop(store, C2, "AAA", thu, 4_500);
        ReturnPath.Ledger ledger = new ReturnPath.Ledger(100_000.0, List.of(holding("CCC", 100, 90, 101.0)));

        Map<String, Object> on = record(us("ON"), RuleBookService.SCHEDULED, ledger);
        JsonNode section = MAPPER.valueToTree(ReturnPath.section(on));

        assertThat(new ArrayList<>(section.propertyNames())).containsExactly("note", "riskPct", "basePct", "gapPct", "waitingPct", "returnNowPct",
                "missing", "lockoutTradingDays", "stopCount", "stops");
        JsonNode recorded = MAPPER.valueToTree(on);
        for (String field : List.of("riskPct", "basePct", "gapPct", "waitingPct", "returnNowPct", "missing", "lockoutTradingDays", "stopCount")) {
            assertThat(section.get(field)).as(field).isEqualTo(recorded.get(field));
        }
        assertThat(section.get("riskPct").asDouble()).isEqualTo(10.1);
        assertThat(section.get("returnNowPct").asDouble()).as("60 − 10.1 − 5").isEqualTo(44.9);
        assertThat(section.get("stops").get(0).toString()).isEqualTo("{\"ticker\":\"AAA\",\"filledOn\":\"2026-10-22\",\"removedPct\":5,"
                + "\"elapsedTradingDays\":2,\"lockedUntil\":\"2026-11-19\",\"waiting\":true,\"reason\":null}");
        assertThat(section.get("note").asString()).as("설명이 섹션의 칸을 모두 말함").contains("riskPct").contains("basePct").contains("gapPct")
                .contains("waitingPct").contains("returnNowPct").contains("removedPct").contains("elapsedTradingDays").contains("lockedUntil")
                .contains("missing").contains("최근 40거래일의 스탑 12줄까지");

        assertThat(ReturnPath.section(record(us("SHADOW"), RuleBookService.SCHEDULED, ledger))).isNull();
        assertThat(ReturnPath.section(record(us("OFF"), RuleBookService.SCHEDULED, ledger))).isNull();
        assertThat(ReturnPath.section(null)).isNull();
    }

    @Test
    @DisplayName("켠 판에서 세지 못하면 — 섹션은 그대로 싣되 값이 모두 null이고 까닭이 고정된 글이다(예외 글은 패킷에 싣지 않고 기록에만)")
    void failedCountStillSendsTheSection() {
        store = new FakePaperStore() {
            @Override
            public List<OrderFill> fillsWithOrders(String code) {
                throw new org.springframework.dao.DataAccessResourceFailureException("합성 장애 — 내부 주소 같은 글");
            }
        };
        Map<String, Object> broken = record(us("ON"), RuleBookService.SCHEDULED, new ReturnPath.Ledger(100_000.0, List.of()));
        assertThat(broken).containsOnlyKeys("mode", "failed").containsEntry("mode", "ON");

        JsonNode section = MAPPER.valueToTree(ReturnPath.section(broken));

        assertThat(section.toString()).doesNotContain("합성 장애");
        for (String field : List.of("riskPct", "basePct", "gapPct", "waitingPct", "returnNowPct")) {
            assertThat(section.has(field)).as(field).isTrue();
            assertThat(section.get(field).isNull()).as(field).isTrue();
            assertThat(section.get("missing").get(field).asString()).isEqualTo(ReturnPath.FAILED_REASON);
        }
        assertThat(section.get("stopCount").isNull()).isTrue();
        assertThat(section.get("stops").isEmpty()).isTrue();
    }

    @Test
    @DisplayName("켠 판인지는 보낸 패킷의 머리(1_basis.returnPath = 숫자) 하나로 안다 — 없거나 다른 모양이면 끈 판")
    void variantIsReadFromThePacketHead() {
        assertThat(ReturnPath.inPacket(MAPPER.readTree("{\"1_basis\":{\"returnPath\":1}}"))).isTrue();
        for (String not : List.of("{\"1_basis\":{}}", "{\"1_basis\":{\"returnPath\":null}}", "{\"1_basis\":{\"returnPath\":\"1\"}}",
                "{\"10d_return\":{}}", "{}", "null")) {
            assertThat(ReturnPath.inPacket(MAPPER.readTree(not))).as(not).isFalse();
        }
        assertThat(ReturnPath.inPacket(null)).isFalse();
    }

    // ------------------------------------------------------------------ 켠 판의 고정 문단과 스키마
    private static ObjectNode settings(boolean krFrameRefs) {
        return (ObjectNode) MAPPER.readTree("{\"continuity\":true,\"claude2\":{\"freeTiming\":true,\"returnPath\":\"ON\"},"
                + "\"kr\":{\"continuity\":true,\"frameRefs\":" + krFrameRefs + ",\"claude2\":{\"freeTiming\":true,\"returnPath\":\"ON\"}}}");
    }

    @Test
    @DisplayName("고정 문단: 패킷이 켠 판인 결정 호출에만 출력 절 바로 앞(다른 절들 다음)에 한 절이 붙고, 그 절을 빼면 끈 판과 바이트까지 같다 — 장중 판단은 그대로, "
            + "설정이 ON이어도 패킷이 켠 판이 아니면 붙지 않는다. 한국은 규칙 인용을 켠 판·끈 판 모두")
    void promptSectionOnlyOnDecisionCalls() {
        JsonNode frame = FrameworkService.interimBody(MAPPER);
        String section = ClaudePrompts.RETURN_PATH_SECTION;
        for (boolean refs : new boolean[] {false, true}) {
            ObjectNode body = settings(refs);
            assertThat(FrameworkService.render(frame, 0, body)).as("프레임 저장 때의 크기 어림은 계좌마다 붙는 절을 세지 않음 — 이어받기·반복 오류 절과 같음")
                    .doesNotContain("손절 뒤 다시 들어오는 길").doesNotContain("## 이어받기(고정)");
            for (ClaudeBookProfile profile : List.of(ClaudeBookProfile.US_CLAUDE2_FT, ClaudeBookProfile.KR_CLAUDE2_FT)) {
                String base = FrameworkService.render(profile, frame, 0, body, true);
                String on = FrameworkService.render(profile, frame, 0, body, true, true);
                assertThat(base).as("설정만으로는 붙지 않음 — 패킷이 정함").doesNotContain("손절 뒤 다시 들어오는 길");
                assertThat(FrameworkService.render(profile, frame, 0, body, true, false)).isEqualTo(base);
                assertThat(on).as(profile.code()).isNotEqualTo(base);
                assertThat(on.replace(section, "")).as("절 하나만 더한 글").isEqualTo(base);
                assertThat(on.indexOf(section)).as("출력 절 바로 앞")
                        .isEqualTo(on.indexOf(ClaudePrompts.OUTPUT_HEADER) - section.length())
                        .isGreaterThan(on.indexOf("## 이어받기(고정)")).isGreaterThan(on.indexOf("## 근거로 쓴 원칙·규칙 번호(고정)"))
                        .isGreaterThan(on.indexOf("## 투자 성향"));
                assertThat(on.contains("## 근거로 쓴 원칙·규칙 번호(고정)")).isEqualTo(refs && profile == ClaudeBookProfile.KR_CLAUDE2_FT);
                assertThat(FrameworkService.render(profile, frame, 0, body, false, true)).as("장중 판단(결정 호출이 아님)은 그대로")
                        .isEqualTo(FrameworkService.render(profile, frame, 0, body, false));
                assertThat(FrameworkService.sharedPrefixLength(on)).as("캐시로 나누는 앞부분도 그대로")
                        .isEqualTo(FrameworkService.sharedPrefixLength(base));
            }
        }
        Golden.assertMatches("render-us-ft-claude2-v0-return-path.txt",
                FrameworkService.render(ClaudeBookProfile.US_CLAUDE2_FT, frame, 0, settings(false), true, true));
        Golden.assertMatches("render-kr-ft-claude2-v0-return-path.txt",
                FrameworkService.render(ClaudeBookProfile.KR_CLAUDE2_FT, frame, 0, settings(true), true, true));
    }

    @Test
    @DisplayName("고정 문단의 숫자와 칸 이름은 코드·스키마와 같다 — 5%p, 400자, 패킷 섹션과 응답 칸 이름. 계획 §3에서 정한 뜻(기본은 되돌리는 쪽·프레임의 확대 조건보다 먼저·"
            + "주문을 내거나 막지 않음)을 적는다")
    void promptMatchesTheCode() throws Exception {
        String section = ClaudePrompts.RETURN_PATH_SECTION;
        assertThat(section).contains("5%p 넘게 남으면").contains("400자 이내").contains(ReturnPath.SECTION).contains(ReturnPath.REASON_KEY)
                .contains("riskPct").contains("basePct").contains("gapPct").contains("waitingPct").contains("returnNowPct")
                .contains("이 점은 위 프레임의 확대 조건보다 우선한다").contains("재진입 금지 종목은 여전히 살 수 없다")
                .contains("코드는 이 값으로 주문을 내거나 막지 않는다").contains("desiredEquityExposurePct");
        assertThat(ReturnPath.REASON_OVER_PCT).isEqualTo(5);
        for (String resource : RETURN_SCHEMAS.keySet()) {
            assertThat(schema(resource).at("/properties/returnReason/maxLength").asInt()).as(resource).isEqualTo(400);
        }
        assertThatThrownBy(() -> ClaudePrompts.withReturnPath("출력 절 없음")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ClaudePrompts.withReturnPath(ClaudePrompts.OUTPUT_HEADER + "\n" + ClaudePrompts.OUTPUT_HEADER))
                .isInstanceOf(IllegalStateException.class);
    }

    /** 켠 판의 응답 스키마 → 그 바탕(끈 판) — 미국 이어받기 판, 한국 이어받기 판, 한국 규칙 인용 판. */
    private static final Map<String, String> RETURN_SCHEMAS = Map.of(
            ReturnPath.US_SCHEMA_RESOURCE, ClaudeDecisionPipeline.US_CONTINUITY_SCHEMA_RESOURCE,
            ReturnPath.KR_SCHEMA_RESOURCE, ClaudeDecisionPipeline.KR_CONTINUITY_SCHEMA_RESOURCE,
            ReturnPath.KR_FRAME_REFS_SCHEMA_RESOURCE, FrameRefs.KR_SCHEMA_RESOURCE);

    private static JsonNode schema(String resource) throws Exception {
        try (InputStream in = ReturnPathTest.class.getResourceAsStream("/" + resource)) {
            return MAPPER.readTree(in);
        }
    }

    private static List<String> names(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(item.asString()));
        return out;
    }

    @Test
    @DisplayName("응답 스키마 셋: 저마다 바탕 판에 returnReason(글 또는 null, 400자, 필수) 한 칸만 exposurePlan 바로 다음에 더한 것 — 빼면 바탕과 글자 순서까지 같다")
    void schemasAddExactlyOneField() throws Exception {
        for (Map.Entry<String, String> pair : RETURN_SCHEMAS.entrySet()) {
            ObjectNode extended = (ObjectNode) schema(pair.getKey());
            ObjectNode properties = (ObjectNode) extended.get("properties");
            assertThat(properties.get(ReturnPath.REASON_KEY)).isEqualTo(MAPPER.readTree("{\"type\":[\"string\",\"null\"],\"maxLength\":400}"));
            List<String> order = new ArrayList<>(properties.propertyNames());
            assertThat(order.indexOf(ReturnPath.REASON_KEY)).as(pair.getKey()).isEqualTo(order.indexOf("exposurePlan") + 1);
            List<String> required = names(extended.get("required"));
            assertThat(required.indexOf(ReturnPath.REASON_KEY)).isEqualTo(required.indexOf("exposurePlan") + 1);

            properties.remove(ReturnPath.REASON_KEY);
            required.remove(ReturnPath.REASON_KEY);
            extended.set("required", MAPPER.valueToTree(required));
            assertThat(extended.toString()).as(pair.getKey() + " − returnReason = " + pair.getValue()).isEqualTo(schema(pair.getValue()).toString());
        }
        Golden.assertMatches("decision-schema-forapi-us-ft3-return.json",
                Golden.prettyJson(StructuredSchema.load(ReturnPath.US_SCHEMA_RESOURCE).forApi()));
        Golden.assertMatches("decision-schema-forapi-kr-ft3-return.json",
                Golden.prettyJson(StructuredSchema.load(ReturnPath.KR_SCHEMA_RESOURCE).forApi()));
        Golden.assertMatches("decision-schema-forapi-kr-ft4-return.json",
                Golden.prettyJson(StructuredSchema.load(ReturnPath.KR_FRAME_REFS_SCHEMA_RESOURCE).forApi()));
    }

    // ------------------------------------------------------------------ 켠 판의 주문 뒤 기록
    private static ObjectNode response(String record, String reason) {
        return (ObjectNode) MAPPER.readTree("{\"returnReason\":" + reason + ",\"returnPath\":" + record + "}");
    }

    @Test
    @DisplayName("주문 뒤 기록: 남은 몫 = 기준 − 주문 뒤 위험 비중 − 기다리는 몫(0보다 작으면 0), 5%p를 넘는데 이유가 비면 reasonMissing — 딱 5%p이거나 이유가 있으면 "
            + "거짓, 셀 수 없으면 null(거짓이 아님). SHADOW와 기록 없음은 그대로")
    void afterOrdersTheRecordSaysWhatRemains() {
        String record = "{\"mode\":\"ON\",\"basePct\":80,\"waitingPct\":15}";
        ObjectNode r = response(record, "null");
        ReturnPath.putAfter(r, 40.004);
        assertThat(r.get("returnPath").toString()).as("80 − 40 − 15 = 25")
                .isEqualTo("{\"mode\":\"ON\",\"basePct\":80,\"waitingPct\":15,\"riskAfterPct\":40.0,\"remainingPct\":25.0,\"reasonMissing\":true}");

        for (Object[] c : new Object[][] {{40.0, "\"12월 2일 CPI를 보고 나눠 간다\"", 25.0, false}, {40.0, "\"  \"", 25.0, true}, {60.0, "null", 5.0, false},
                {59.98, "null", 5.02, true}, {70.0, "null", 0.0, false}, {95.0, "null", 0.0, false}}) {
            ObjectNode each = response(record, (String) c[1]);
            ReturnPath.putAfter(each, (Double) c[0]);
            assertThat(each.at("/returnPath/remainingPct").asDouble()).as("위험 " + c[0]).isEqualTo((Double) c[2]);
            assertThat(each.at("/returnPath/reasonMissing").asBoolean()).as("위험 " + c[0] + " 이유 " + c[1]).isEqualTo(c[3]);
        }

        for (String unknown : List.of("{\"mode\":\"ON\",\"basePct\":80,\"waitingPct\":null}", "{\"mode\":\"ON\",\"failed\":\"합성 장애\"}")) {
            ObjectNode each = response(unknown, "null");
            ReturnPath.putAfter(each, 10);
            assertThat(each.at("/returnPath/riskAfterPct").asDouble()).isEqualTo(10);
            assertThat(each.get("returnPath").has("remainingPct")).isTrue();
            assertThat(each.at("/returnPath/remainingPct").isNull()).as(unknown).isTrue();
            assertThat(each.at("/returnPath/reasonMissing").isNull()).as("있어야 했는지 모름").isTrue();
        }

        ObjectNode shadow = response("{\"mode\":\"SHADOW\",\"basePct\":80,\"waitingPct\":15}", "null");
        String before = shadow.toString();
        ReturnPath.putAfter(shadow, 10);
        assertThat(shadow.toString()).isEqualTo(before);
        ObjectNode none = (ObjectNode) MAPPER.readTree("{\"summary\":\"s\"}");
        ReturnPath.putAfter(none, 10);
        assertThat(none.toString()).isEqualTo("{\"summary\":\"s\"}");
    }
}
