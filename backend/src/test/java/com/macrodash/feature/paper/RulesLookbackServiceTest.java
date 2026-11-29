package com.macrodash.feature.paper;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.StoreRepository;
import com.macrodash.store.StoreRepository.TimeseriesColumns;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 한국 규칙 계좌 되돌아보기 서비스(ADR 0055) — 합성 결정 응답(기한 지남·일시정지 행과 칸이 빠진 판 포함)으로 조립, 시장 값, 수집을 깨우지 않음,
 * 응답에 수량·금액이 없음. 시험 자료는 모두 지어낸 값입니다.
 */
class RulesLookbackServiceTest {

    private static final LocalDate S1 = LocalDate.of(2026, 10, 30);
    private static final LocalDate MISSED = LocalDate.of(2026, 11, 2);
    private static final LocalDate S2 = LocalDate.of(2026, 11, 3);   // 따라잡기 재선정
    private static final String FLOWS = "20일 외국인·기관 둘 다 순매도";

    private FakePaperStore store;
    private StoreReader reader;
    private StoreRepository repository;
    private RulesLookbackService service;
    private final List<Boolean> readsInQuiet = new ArrayList<>();
    private final List<Collection<String>> askedCodes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        store.initSettingsIfAbsent(PaperFixtures.settings(store).defaultsJson());
        reader = mock(StoreReader.class);
        AtomicBoolean inQuiet = new AtomicBoolean();
        when(reader.quietly(any())).thenAnswer(invocation -> {
            inQuiet.set(true);
            try {
                return ((Supplier<?>) invocation.getArgument(0)).get();
            } finally {
                inQuiet.set(false);
            }
        });
        when(reader.read(anyString(), anyLong(), any())).thenAnswer(invocation -> {
            readsInQuiet.add(inQuiet.get());
            return Datasets.SNAP_KR_HOLIDAYS.equals(invocation.getArgument(0)) ? Optional.of(KrFixtures.holidays(2026, 2027))
                    : Optional.empty();
        });
        repository = mock(StoreRepository.class);
        when(repository.readTimeseriesColumns(eq(Datasets.TS_KR_CLOSE_ADJ), anyCollection(), any(), any())).thenAnswer(invocation -> {
            Collection<String> ids = invocation.getArgument(1);
            askedCodes.add(List.copyOf(ids));
            Map<String, TimeseriesColumns> out = new LinkedHashMap<>();
            if (ids.contains(RulesLookbackService.INDEX)) {
                out.put(RulesLookbackService.INDEX, columns(Map.of(LocalDate.of(2026, 11, 4), 100.0, LocalDate.of(2026, 11, 16), 104.0)));
            }
            if (ids.contains("200002")) {
                out.put("200002", columns(Map.of(LocalDate.of(2026, 11, 9), 50.0, LocalDate.of(2026, 11, 16), 55.0)));
            }
            return out;
        });
        service = new RulesLookbackService(store, new PaperMarketData(reader, repository), new PaperMarkets(store, reader));
    }

    private static TimeseriesColumns columns(Map<LocalDate, Double> points) {
        List<LocalDate> days = points.keySet().stream().sorted().toList();
        int[] epoch = new int[days.size()];
        double[] values = new double[days.size()];
        for (int i = 0; i < days.size(); i++) {
            epoch[i] = Math.toIntExact(days.get(i).toEpochDay());
            values[i] = points.get(days.get(i));
        }
        return new TimeseriesColumns(epoch, values);
    }

    private long decision(LocalDate day, String kind, String status, String response) {
        return decision(PaperBooks.KR_RULES, day, kind, status, response);
    }

    private long decision(String book, LocalDate day, String kind, String status, String response) {
        try {
            return store.insertDecisionIfAbsent(new Decision(0, book, day, kind, null, status, null, null, 1, null, null, null, null,
                    null, PaperFixtures.MAPPER.readTree(response), null, null, null, false, 1L, 0)).orElseThrow();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private void fill(Long decisionId, String code, String side, String source, LocalDate asOf, String reasonJson, LocalDate filled,
                      int qty, double price) {
        JsonNode reason = PaperFixtures.MAPPER.readTree(reasonJson);
        long orderId = store.insertOrder(new Order(0, PaperBooks.KR_RULES, decisionId, code, side, qty, null, null, "NEXT_OPEN", source,
                PaperBooks.ORDER_FILLED, null, reason, asOf, Instant.parse("2026-11-01T00:00:00Z"), null, null));
        store.insertFill(new Fill(0, orderId, PaperBooks.KR_RULES, code, side, qty, price, price, 0, qty * price,
                Instant.parse("2026-11-01T00:00:00Z"), filled, "TEST", false, null));
    }

    /** 출발(3종목) → 재선정일 기한 지남 → 따라잡기 재선정(금지 둘 중 금지뿐 하나) → 수급 반전 매도·스탑. */
    private void ledger() {
        long initial = decision(S1, "INITIAL", "OK", """
                {"selection":{"maxNames":15,"candidates":[{"code":"200001"},{"code":"200002"},{"code":"200003"},{"code":"200004"}],
                  "exclusionCounts":{"수급 미달":90,"재무 미달":6},"targets":[{"code":"200001"},{"code":"200002"},{"code":"200003"}],
                  "stockWeightPct":100.0},
                 "input":{"lockedOut":[],"members":[
                   {"code":"200001","name":"가상종목일","reasons":[]},{"code":"200002","name":"가상종목이","reasons":[]},
                   {"code":"200003","name":"가상종목삼","reasons":[]}]},
                 "holdings":[],"settings":{"cashLikeTickers":["153130"]},
                 "valuation":{"cash":1.0,"nav":2.0}}""");
        decision(MISSED, "REBALANCE", "NO_TRADE", "{\"noTradeReason\":\"기한 지남\",\"pastDeadline\":true}");
        long rebalance = decision(S2, "REBALANCE", "OK", """
                {"selection":{"maxNames":25,"candidates":[{"code":"200002"},{"code":"200004"}],
                  "exclusionCounts":{"재진입 금지":2,"수급 미달":80},"targets":[{"code":"200002"},{"code":"200004"}],
                  "stockWeightPct":40.0},
                 "input":{"lockedOut":[{"code":"200005","until":"2026-11-20"},{"code":"200006","until":"2026-11-25"}],
                   "members":[{"code":"200002","name":"가상종목이","reasons":[]},{"code":"200004","name":"가상종목사","reasons":[]},
                     {"code":"200005","name":"가상종목오","reasons":[{"reason":"재진입 금지","sub":"재진입 금지","detail":"…"}]},
                     {"code":"200006","name":"가상종목육","reasons":[{"reason":"재진입 금지"},{"reason":"수급 미달"}]}]},
                 "holdings":[{"code":"200001","sell":false,"reasons":[]},{"code":"200003","sell":true,"reasons":["재선정 — 후보 밖"]}],
                 "settings":{"cashLikeTickers":["153130"]}}""");
        long daily = decision(LocalDate.of(2026, 11, 5), "SCHEDULED", "OK",
                "{\"holdings\":[{\"code\":\"200001\",\"sell\":true,\"reasons\":[\"" + FLOWS + "\"]}],\"selection\":{\"targets\":null}}");
        decision(LocalDate.of(2026, 11, 6), "SCHEDULED", "SKIPPED", "{\"summary\":\"일시정지 중\"}");
        decision(PaperBooks.RULES, S2, "REBALANCE", "OK", "{\"selection\":{\"maxNames\":5}}");   // 미국 규칙 계좌 — 읽지 않음

        fill(initial, "200001", "BUY", "RULE", S1, "{}", S1, 10, 100);
        fill(initial, "200002", "BUY", "RULE", S1, "{}", S1, 10, 60);
        fill(initial, "200003", "BUY", "RULE", S1, "{}", S1, 10, 20);
        fill(initial, "153130", "BUY", "RULE", S1, "{\"signal\":\"PARKING\"}", S1, 10, 1);
        fill(rebalance, "200003", "SELL", "RULE", S2, "{\"reasons\":[\"OUT_OF_CANDIDATES\"]}", LocalDate.of(2026, 11, 4), 10, 22);
        fill(daily, "200001", "SELL", "RULE", LocalDate.of(2026, 11, 5), "{\"reasons\":[\"FLOWS_BOTH_NEGATIVE\"]}",
                LocalDate.of(2026, 11, 6), 10, 90);
        fill(null, "200002", "SELL", "STOP", LocalDate.of(2026, 11, 6), "{\"trigger\":\"TRAILING_STOP\"}", LocalDate.of(2026, 11, 9), 10, 51);
    }

    @Test
    @DisplayName("시장 값 — 없거나 KR이 아니면 400(한국 규칙 계좌만), 테이블이 없으면 available:false")
    void marketAndReadiness() {
        assertThatThrownBy(() -> service.lookback(null)).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.lookback("US")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.lookback("kr")).isInstanceOf(InvalidRequestException.class);
        assertThat(service.lookback("KR")).containsEntry("available", true).containsEntry("cycles", List.of());
        store.ready = false;
        assertThat(service.lookback("KR")).containsEntry("available", false).containsKey("message");
    }

    @Test
    @DisplayName("합성 기록으로 조립 — 선정은 OK인 출발·재선정만(기한 지남·일시정지·미국 계좌 행은 빠짐), 귀속·금지뿐·수급 반전·실현 손익·이름")
    @SuppressWarnings("unchecked")
    void assemblesCyclesFromRecords() {
        ledger();
        Map<String, Object> out = service.lookback("KR");

        assertThat(out).containsEntry("available", true).containsEntry("book", PaperBooks.KR_RULES).containsEntry("indexCode", "069500");
        List<Map<String, Object>> cycles = (List<Map<String, Object>>) out.get("cycles");
        assertThat(cycles).extracting(c -> c.get("start")).containsExactly(S2.toString(), S1.toString());
        Map<String, Object> current = cycles.get(0);
        Map<String, Object> first = cycles.get(1);
        assertThat(current).containsEntry("ongoing", true).containsEntry("end", null).containsEntry("kind", "REBALANCE");
        assertThat(first).containsEntry("ongoing", false).containsEntry("end", MISSED.toString());

        assertThat((Map<String, Object>) current.get("selection")).containsEntry("maxNames", 25).containsEntry("candidates", 2)
                .containsEntry("targets", 2).containsEntry("stockWeightPct", 40.0);
        assertThat((Map<String, Object>) ((Map<String, Object>) current.get("selection")).get("exclusionCounts"))
                .containsEntry("재진입 금지", 2).containsEntry("수급 미달", 80);
        assertThat((Map<String, Object>) current.get("lockout")).containsEntry("locked", 2).containsEntry("lockOnly", 1)
                .containsEntry("firstRelease", "2026-11-20").containsEntry("lastRelease", "2026-11-25").containsEntry("openSlots", 23);
        assertThat((List<Map<String, Object>>) current.get("lockOnlyRows")).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("code", "200005").containsEntry("name", "가상종목오").containsEntry("until", "2026-11-20"));

        // 출발 주기: 따라잡기 재선정일(S2)의 후보 밖 매도
        assertThat((Map<String, Object>) first.get("exits")).containsEntry("outOfCandidates", 1).containsEntry("stop", 0)
                .containsEntry("total", 1);
        assertThat((List<Map<String, Object>>) first.get("realized")).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("exit", "OUT_OF_CANDIDATES").containsEntry("medianPct", 10.0));
        // 진행 중 주기: 수급 반전 매도(체결됨)와 스탑
        Map<String, Object> exits = (Map<String, Object>) current.get("exits");
        assertThat(exits).containsEntry("flowsReversal", 1).containsEntry("stop", 1).containsEntry("total", 2);
        assertThat((List<Map<String, Object>>) exits.get("stopDays")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("date", "2026-11-09").containsEntry("count", 1));
        assertThat((Map<String, Object>) current.get("reversal")).containsEntry("days", 1).containsEntry("sold", 1);
        assertThat((List<Map<String, Object>>) current.get("realized")).extracting(r -> r.get("exit"), r -> r.get("medianPct"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("STOP", -15.0), org.assertj.core.groups.Tuple.tuple("FLOWS_REVERSAL", -10.0));
        assertThat((List<Map<String, Object>>) current.get("stoppedRows")).singleElement().satisfies(row -> assertThat(row)
                .containsEntry("code", "200002").containsEntry("name", "가상종목이").containsEntry("stopDay", "2026-11-09")
                .containsEntry("realizedPct", -15.0).containsEntry("afterShortPct", 10.0).containsEntry("afterLongPct", null));
        // 진행 중 — 목표·지수의 기간 변화는 없음
        Map<String, Object> after = (Map<String, Object>) current.get("after");
        assertThat(after).containsEntry("to", null).containsEntry("indexPct", null).containsEntry("from", "2026-11-04");
        // 하루뿐인 출발 주기도 없음
        assertThat((Map<String, Object>) first.get("after")).containsEntry("indexPct", null);
    }

    @Test
    @DisplayName("응답에 수량·금액이 없음(실제 계좌가 따르는 계좌) — 코드·이름·날짜·%·건수만")
    void noQuantitiesOrAmounts() throws Exception {
        ledger();
        String json = PaperFixtures.MAPPER.writeValueAsString(service.lookback("KR"));
        for (String key : List.of("\"qty\"", "\"price\"", "\"nav\"", "\"cash\"", "\"gross\"", "\"weightPct\"", "\"marketCap\"")) {
            assertThat(json).as(key).doesNotContain(key);
        }
        assertThat(json).doesNotContain("153130");
    }

    @Test
    @DisplayName("수집을 깨우지 않음 — 저장본은 quietly 안에서만, 종가는 누적 시계열(kr_close_adj) 한 번, 지수·매도 종목 포함")
    void readsWithoutWakingCollection() {
        ledger();
        service.lookback("KR");
        assertThat(readsInQuiet).isNotEmpty().allMatch(Boolean::booleanValue);
        verify(reader, never()).readStored(anyString());
        verify(repository).readTimeseriesColumns(eq(Datasets.TS_KR_CLOSE_ADJ), anyCollection(), eq(S1), eq(null));
        verifyNoMoreInteractions(repository);
        assertThat(askedCodes).singleElement().satisfies(codes -> assertThat(codes)
                .contains("069500", "200001", "200002", "200003", "200004", "200005").doesNotContain("200006", "153130"));
    }
}
