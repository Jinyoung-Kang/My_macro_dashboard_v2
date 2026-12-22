package com.macrodash.feature.insight;

import com.macrodash.feature.alert.AlertEvaluator;
import com.macrodash.read.StoreReader;
import com.macrodash.store.AlertStore;
import com.macrodash.store.Datasets;
import com.macrodash.store.RegimeLogStore;
import com.macrodash.store.Snapshot;
import com.macrodash.store.StoreRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 국면 전환 뒤의 움직임(ADR 0062) — 전환은 알림과 같은 판정, 움직임은 확정 다음 거래일 종가부터, 무료 회원은 SPY만.
 *
 * <p>기록은 2099-03-02(월)부터 날마다 하나씩이고 가격은 모두 지어낸 값입니다.
 */
class RegimeTransitionAfterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate DAY = LocalDate.of(2099, 3, 2);
    /** 확장 → (하루만 후퇴 경계) → 침체 경계(7일째부터 — 10일째에 확정: 8일째 기록은 직전과 같은 입력이라 세지 않음) → 회복(20일째에 확정). */
    private static final LocalDate FIRST_CHANGE = DAY.plusDays(10);
    private static final LocalDate SECOND_CHANGE = DAY.plusDays(20);

    /** 최근 순 기록. */
    private static List<RegimeLogStore.Entry> entries() {
        List<RegimeLogStore.Entry> out = new ArrayList<>();
        for (int day = 0; day < 60; day++) {
            String code = day == 3 ? "LATE" : day < 7 ? "EXPANSION" : day < 18 ? "CONTRACTION" : "RECOVERY";
            int asOf = day == 8 ? 7 : day;
            out.add(0, new RegimeLogStore.Entry(DAY.plusDays(day), code, code + " 이름", MAPPER.valueToTree(
                    Map.of("nfci", Map.of("value", -0.4, "asOf", DAY.plusDays(asOf).toString()))), List.of(), "v1"));
        }
        return out;
    }

    private static RegimeLogStore logStore() {
        RegimeLogStore store = mock(RegimeLogStore.class);
        List<RegimeLogStore.Entry> entries = entries();
        when(store.ready()).thenReturn(true);
        when(store.recent(anyInt())).thenAnswer(call -> entries.subList(0, Math.min(call.<Integer>getArgument(0), entries.size())));
        when(store.firstDate()).thenReturn(Optional.of(DAY));
        when(store.count()).thenReturn((long) entries.size());
        return store;
    }

    private static void prices(ObjectNode tickers, String ticker, LocalDate from, double... closes) {
        ObjectNode frame = tickers.putObject(ticker);
        ArrayNode dates = frame.putArray("dates");
        ArrayNode close = frame.putArray("close");
        for (int i = 0; i < closes.length; i++) {
            dates.add(from.plusDays(i).toString());
            close.add(closes[i]);
        }
    }

    @SuppressWarnings("unchecked")
    private static StoreReader store(JsonNode payload, String collectedAt) {
        StoreReader store = mock(StoreReader.class);
        when(store.quietly(any())).thenAnswer(call -> ((Supplier<Object>) call.getArgument(0)).get());
        when(store.readStored(Datasets.SNAP_EQUITY_HISTORY)).thenReturn(Optional.of(new Snapshot(
                Datasets.SNAP_EQUITY_HISTORY, payload, "json", "ok", null, Instant.parse(collectedAt))));
        return store;
    }

    /** 첫 전환 확정일 전날부터 여섯 날의 종가. 확정일(200)이 아니라 다음 날(100)이 출발입니다. 마지막 날(900)은 수집한 날의 장중 봉. */
    private static StoreReader store() {
        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode tickers = payload.putObject("tickers");
        prices(tickers, "SPY", FIRST_CHANGE.minusDays(1), 50, 200, 100, 103, 99, 900);
        prices(tickers, "069500.KS", FIRST_CHANGE.minusDays(1), 10, 10, 10, 11, 12, 13);
        // 뉴욕으로는 마지막 봉과 같은 날(03-16)이고 한국으로는 다음 날(03-17) — SPY의 마지막 봉만 아직 종가가 아닙니다.
        return store(payload, "2099-03-16T19:00:00Z");
    }

    private static JsonNode recent(RegimeLogStore log, StoreReader store, int limit, boolean pro) {
        return MAPPER.valueToTree(new RegimeLogService(mock(AnalyticsService.class), store, log, MAPPER, Clock.systemUTC())
                .recent(limit, pro));
    }

    private static JsonNode entry(JsonNode response, LocalDate date) {
        for (JsonNode entry : response.path("entries")) {
            if (entry.path("date").asString().equals(date.toString())) {
                return entry;
            }
        }
        throw new AssertionError("없는 날: " + date);
    }

    private static List<String> confirmedDates(JsonNode response) {
        List<String> out = new ArrayList<>();
        response.path("entries").forEach(entry -> {
            if (entry.has("confirmed")) {
                out.add(entry.path("date").asString() + ":" + entry.path("confirmed").path("from").asString() + ">"
                        + entry.path("code").asString());
            }
        });
        return out;
    }

    @Test
    @DisplayName("전환 목록은 알림 평가가 만드는 사건과 같다")
    void transitionsEqualAlertEvents() {
        AlertStore alerts = mock(AlertStore.class);
        when(alerts.ready()).thenReturn(true);
        when(alerts.enabledRules("REGIME_CHANGE")).thenReturn(List.of(
                new AlertStore.Rule(1L, 7L, "REGIME_CHANGE", MAPPER.createObjectNode(), true, Instant.EPOCH)));
        RegimeLogStore alertLog = logStore();
        RegimeLogStore screenLog = logStore();
        new AlertEvaluator(alerts, alertLog, store(), mock(StoreRepository.class), MAPPER).evaluate();
        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(alerts, atLeastOnce())
                .insertEvent(eq("REGIME_CHANGE"), keys.capture(), any(), anyString(), anyString(), any());

        List<String> shown = confirmedDates(recent(screenLog, store(), 3650, true));

        // 두 쪽의 800은 따로 적혀 있습니다 — 한쪽만 바뀌면 기록이 그 수를 넘은 뒤 화면과 알림의 전환이 갈립니다.
        verify(alertLog).recent(800);
        verify(screenLog).recent(800);
        assertThat(shown).containsExactlyInAnyOrderElementsOf(
                keys.getAllValues().stream().map(key -> key.substring("regime:".length())).toList());
        assertThat(shown).containsExactly(SECOND_CHANGE + ":CONTRACTION>RECOVERY", FIRST_CHANGE + ":EXPANSION>CONTRACTION");
    }

    @Test
    @DisplayName("응답의 행 수(limit)가 줄어도 남은 행의 전환은 그대로 — 화면 행만으로 세지 않는다")
    void transitionsDoNotDependOnLimit() {
        // 최근 40건은 20일째부터 — 이 안에서만 세면 회복이 '첫 확정'이라 전환이 아닙니다.
        assertThat(confirmedDates(recent(logStore(), store(), 40, true))).containsExactly(SECOND_CHANGE + ":CONTRACTION>RECOVERY");
        assertThat(confirmedDates(recent(logStore(), store(), 39, true))).isEmpty();
    }

    @Test
    @DisplayName("움직임은 확정 다음 거래일 종가부터 — 지나지 않은 기간은 null, 수집한 날의 장중 봉은 종가로 세지 않는다")
    void movesStartAfterConfirmation() {
        StoreReader store = store();
        JsonNode response = recent(logStore(), store, 3650, true);
        JsonNode confirmed = entry(response, FIRST_CHANGE).path("confirmed");

        assertThat(confirmed.propertyNames()).containsExactly("from", "fromLabel", "startedOn", "after");
        assertThat(confirmed.path("fromLabel").asString()).isEqualTo("EXPANSION 이름");
        assertThat(confirmed.path("startedOn").asString()).isEqualTo(DAY.plusDays(7).toString());
        assertThat(confirmed.path("after")).hasSize(2);

        JsonNode spy = confirmed.path("after").get(0);
        assertThat(spy.propertyNames()).containsExactly("asset", "label", "entryDate", "returns");
        assertThat(spy.path("asset").asString()).isEqualTo("SPY");
        assertThat(spy.path("label").asString()).isEqualTo("S&P 500 (SPY)");
        assertThat(spy.path("entryDate").asString()).isEqualTo(FIRST_CHANGE.plusDays(1).toString());
        assertThat(spy.path("returns").valueStream().map(cell -> cell.path("sessions").asInt()).toList()).containsExactly(1, 5, 20);
        assertThat(spy.path("returns").get(0).path("pct").asDouble()).isEqualTo(3.0, within(1e-9));
        assertThat(spy.path("returns").get(1).path("pct").isNull()).isTrue();

        assertThat(confirmed.path("after").get(1).path("asset").asString()).isEqualTo("069500.KS");
        assertThat(confirmed.path("after").get(1).path("returns").get(0).path("pct").asDouble()).isEqualTo(10.0, within(1e-9));
        assertThat(response.path("afterBaseline").get(0).path("days").asInt()).as("SPY — 장중 봉 빼고 다섯 종가").isEqualTo(4);
        assertThat(response.path("afterBaseline").get(3).path("days").asInt()).as("KODEX 200 — 여섯 종가 모두").isEqualTo(5);
        verify(store, never()).read(anyString(), anyLong(), any());   // 수집을 깨우지 않음
    }

    @Test
    @DisplayName("첫 기록일이 가격 수집일과 같거나 뒤여도 기록은 그대로 — 비교 기준만 0일·null")
    void logStartingOnOrAfterTheLastCollection() {
        for (LocalDate first : List.of(LocalDate.of(2099, 3, 16), LocalDate.of(2099, 3, 18))) {
            RegimeLogStore log = logStore();
            when(log.firstDate()).thenReturn(Optional.of(first));
            JsonNode response = recent(log, store(), 90, true);
            assertThat(response.path("available").asBoolean()).isTrue();
            assertThat(response.path("afterBaseline").get(0).path("days").asInt()).isZero();
            assertThat(response.path("afterBaseline").get(0).path("meanPct").isNull()).isTrue();
        }
    }

    @Test
    @DisplayName("앞 저장본에서 이어받은 가격은 마지막 봉을 빼고 쓴다 — 언제 받았는지 몰라 장중 값일 수 있다")
    void carriedOverFrameDropsItsLastBar() {
        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode tickers = payload.putObject("tickers");
        prices(tickers, "SPY", FIRST_CHANGE.plusDays(1), 100, 103);
        prices(tickers, "069500.KS", FIRST_CHANGE.plusDays(1), 100, 103);
        ((ObjectNode) tickers.get("SPY")).put("isStale", true);
        JsonNode after = entry(recent(logStore(), store(payload, "2099-04-01T00:00:00Z"), 3650, true), FIRST_CHANGE)
                .path("confirmed").path("after");

        assertThat(after.get(0).path("entryDate").asString()).isEqualTo(FIRST_CHANGE.plusDays(1).toString());
        assertThat(after.get(0).path("returns").get(0).path("pct").isNull()).isTrue();
        assertThat(after.get(1).path("returns").get(0).path("pct").asDouble()).isEqualTo(3.0, within(1e-9));
    }

    @Test
    @DisplayName("비교 기준은 기록을 시작한 날부터의 모든 출발일 평균 — 그 전의 가격은 세지 않고, 지난 것이 없으면 0이 아니라 null")
    void baselineStartsWithTheLog() {
        ObjectNode payload = MAPPER.createObjectNode();
        // 기록 시작 이틀 전부터: 앞의 두 출발일(+100%·+400%)은 빠지고 +10%·+20%만 남습니다.
        prices(payload.putObject("tickers"), "SPY", DAY.minusDays(2), 10, 20, 100, 110, 132);
        JsonNode baseline = recent(logStore(), store(payload, "2099-04-01T00:00:00Z"), 90, true).path("afterBaseline");

        assertThat(baseline).hasSize(6);
        assertThat(baseline.get(0).propertyNames()).containsExactly("asset", "sessions", "meanPct", "days");
        assertThat(baseline.get(0).path("meanPct").asDouble()).isEqualTo(15.0, within(1e-9));
        assertThat(baseline.get(0).path("days").asInt()).isEqualTo(2);
        assertThat(baseline.get(1).path("sessions").asInt()).isEqualTo(5);
        assertThat(baseline.get(1).path("meanPct").isNull()).isTrue();
        assertThat(baseline.get(1).path("days").asInt()).isZero();
        assertThat(baseline.get(3).path("asset").asString()).isEqualTo("069500.KS");
        assertThat(baseline.get(3).path("meanPct").isNull()).as("가격 없음").isTrue();
    }

    @Test
    @DisplayName("무료 회원은 SPY만 — 전환 뒤의 움직임도 비교 기준도")
    void freeMembersSeeOnlySpy() {
        // 무료의 최근 30건에 전환이 들도록 기록을 20일째까지로 줄입니다.
        RegimeLogStore log = mock(RegimeLogStore.class);
        List<RegimeLogStore.Entry> entries = entries().subList(39, 60);
        when(log.ready()).thenReturn(true);
        when(log.recent(anyInt())).thenReturn(entries);
        when(log.firstDate()).thenReturn(Optional.of(DAY));

        JsonNode free = recent(log, store(), 90, false);
        assertThat(confirmedDates(free)).hasSize(2);
        for (LocalDate date : List.of(FIRST_CHANGE, SECOND_CHANGE)) {
            assertThat(entry(free, date).path("confirmed").path("after").valueStream().map(row -> row.path("asset").asString()).toList())
                    .containsExactly("SPY");
        }
        assertThat(free.path("afterBaseline").valueStream().map(row -> row.path("asset").asString()).distinct().toList())
                .containsExactly("SPY");
        assertThat(free.toString()).doesNotContain("069500");
    }

    @Test
    @DisplayName("가격 저장본이 없거나 읽지 못해도 기록과 전환은 그대로 — 출발일과 움직임만 null")
    void missingPricesKeepTheLog() {
        StoreReader none = mock(StoreReader.class);
        StoreReader broken = mock(StoreReader.class);
        when(broken.readStored(anyString())).thenThrow(new IllegalStateException("시험"));
        for (StoreReader store : List.of(none, broken)) {
            JsonNode response = recent(logStore(), store, 3650, true);
            assertThat(response.path("available").asBoolean()).isTrue();
            assertThat(response.path("entries")).hasSize(60);
            JsonNode spy = entry(response, FIRST_CHANGE).path("confirmed").path("after").get(0);
            assertThat(spy.path("entryDate").isNull()).isTrue();
            assertThat(spy.path("returns")).hasSize(3).allMatch(cell -> cell.path("pct").isNull());
            assertThat(response.path("afterBaseline")).hasSize(6).allMatch(cell -> cell.path("meanPct").isNull());
        }
    }
}
