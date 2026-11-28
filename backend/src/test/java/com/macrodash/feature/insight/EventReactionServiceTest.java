package com.macrodash.feature.insight;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import com.macrodash.store.StoreRepository;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 사건 뒤 반응 응답(ADR 0054) — 목록 밖 입력은 400, 저장본 없음·멈춘 이력은 계산하지 않음, 수집을 깨우지 않음.
 */
class EventReactionServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate START = LocalDate.of(2024, 1, 1);
    private static final int DAYS = 700;

    /** 평일마다 한 점. 셋째 날마다 +3%·이튿날 되돌림 — 사건이 넉넉히 나오게. */
    private static List<StoreRepository.TimeseriesPoint> prices(LocalDate from, int days) {
        List<StoreRepository.TimeseriesPoint> out = new ArrayList<>();
        double value = 100;
        int index = 0;
        for (LocalDate date = from; out.size() < days; date = date.plusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) {
                continue;
            }
            value = index % 3 == 1 ? value * 1.03 : index % 3 == 2 ? value / 1.03 * 1.001 : value * 1.0005;
            out.add(new StoreRepository.TimeseriesPoint(date, value));
            index++;
        }
        return out;
    }

    private static LocalDate lastDate(List<StoreRepository.TimeseriesPoint> points) {
        return points.get(points.size() - 1).date();
    }

    private record Fixture(EventReactionService service, StoreRepository repository, StoreReader store) {
    }

    /** @param today 오늘(KST) — 이력이 멈췄는지 가르는 기준 */
    private static Fixture fixture(List<StoreRepository.TimeseriesPoint> spy, LocalDate today) {
        StoreRepository repository = mock(StoreRepository.class);
        when(repository.readTimeseries(anyString(), anyString(), any())).thenReturn(List.of());
        when(repository.readTimeseries(eq(Datasets.TS_EQUITY_CLOSE), eq("SPY"), any())).thenReturn(spy);
        when(repository.readTimeseries(eq(Datasets.TS_EQUITY_CLOSE), eq("QQQ"), any())).thenReturn(spy);
        List<StoreRepository.TimeseriesPoint> rates = new ArrayList<>();
        for (int i = 0; i < spy.size(); i++) {
            rates.add(new StoreRepository.TimeseriesPoint(spy.get(i).date(), 4.0 + (i % 2) * 0.12));
        }
        when(repository.readTimeseries(eq(Datasets.TS_FRED), eq("DGS10"), any())).thenReturn(rates);

        ObjectNode payload = MAPPER.createObjectNode();
        ArrayNode points = payload.putArray("points");
        for (StoreRepository.TimeseriesPoint point : spy) {
            points.addObject().put("date", point.date() + "T00:00:00-06:00").put("value", point.value() / 5);
        }
        StoreReader store = mock(StoreReader.class);
        when(store.readStored(anyString())).thenReturn(Optional.empty());
        when(store.readStored(Datasets.tickerHistory("^VIX", Datasets.VOLATILITY_STORE_PERIOD))).thenReturn(Optional.of(
                new Snapshot("ticker.VIX.5y", payload, "json", "ok", null, Instant.now())));
        Clock clock = Clock.fixed(today.atTime(12, 0).toInstant(ZoneOffset.ofHours(9)), ZoneOffset.UTC);
        return new Fixture(new EventReactionService(repository, store, clock), repository, store);
    }

    private static Fixture fresh() {
        List<StoreRepository.TimeseriesPoint> spy = prices(START, DAYS);
        return fixture(spy, lastDate(spy).plusDays(2));
    }

    @Test
    @DisplayName("목록 밖의 계열·기간·방향·크기는 400 — 크기는 목록의 값과 소수 그대로 맞춘다")
    void rejectsValuesOutsideLists() {
        EventReactionService service = fresh().service();
        assertThatThrownBy(() -> service.parse("etf:IWM", "etf:SPY", "1", "up", "1"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("사건 계열");
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SHY", "1", "up", "1"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("반응 계열");
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SPY", "2", "up", "1"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("움직임 기간");
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SPY", "1", "sideways", "1"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("방향");
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SPY", "1", "up", "1.5"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("가능: 1·2·3%");
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SPY", "1", "up", "abc"))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.parse("etf:SPY", "etf:SPY", "1", "up", "1".repeat(40)))
                .isInstanceOf(InvalidRequestException.class);

        assertThat(service.parse("etf:SPY", "etf:QQQ", "1", "up", "1.0").threshold()).isEqualTo(new BigDecimal("1"));
        assertThat(service.parse("etf:UUP", "etf:SPY", "1", "down", "0.7").threshold().toPlainString()).isEqualTo("0.7");
        assertThat(service.parse("fred:DGS10", "etf:SPY", "5", "abs", "25").cacheKey())
                .isEqualTo("fred:DGS10:etf:SPY:5:ABS:25");
    }

    @Test
    @DisplayName("기간별 표본·비교 기준·최근 사건을 내고, 표본이 부족한 칸은 수익률 대신 표본 수만 낸다")
    @SuppressWarnings("unchecked")
    void buildsReaction() {
        Fixture fixture = fresh();
        Map<String, Object> out = fixture.service().reaction(fixture.service().parse("etf:SPY", "etf:QQQ", "1", "up", "2"));

        assertThat(out.get("available")).isEqualTo(true);
        assertThat((int) out.get("eventCount")).isGreaterThan(100);
        List<Map<String, Object>> cells = (List<Map<String, Object>>) out.get("cells");
        assertThat(cells).extracting(cell -> cell.get("horizonWeeks")).containsExactly(1, 4, 13);
        assertThat(cells.get(0).get("sufficient")).isEqualTo(true);
        assertThat(cells.get(0).get("mean")).isNotNull();
        assertThat(cells.get(0).get("excessMean")).isNotNull();
        assertThat((List<Map<String, Object>>) out.get("baseline")).hasSize(3)
                .allSatisfy(cell -> assertThat(cell).doesNotContainKey("excessMean"));
        List<Map<String, Object>> recent = (List<Map<String, Object>>) out.get("recent");
        assertThat(recent).hasSize(EventReactionService.RECENT);
        assertThat((String) recent.get(0).get("date")).as("최근 순").isGreaterThan((String) recent.get(1).get("date"));
        assertThat((Map<String, Double>) recent.get(0).get("returns")).containsKeys("1", "4", "13");
        assertThat((String) out.get("rule")).contains("2% 이상 오른").contains("다음 거래일 종가");
        assertThat((List<String>) out.get("limits")).first().asString().contains("재현 기간");

        // 크게 3% 넘게 하락한 날은 없다 — 표본 0, 숫자는 null
        Map<String, Object> none = fixture.service().reaction(fixture.service().parse("etf:SPY", "etf:QQQ", "1", "down", "3"));
        Map<String, Object> week = ((List<Map<String, Object>>) none.get("cells")).get(0);
        assertThat(week.get("count")).isEqualTo(0);
        assertThat(week.get("sufficient")).isEqualTo(false);
        assertThat(week.get("mean")).isNull();
        assertThat(week.get("excessMean")).isNull();
    }

    @Test
    @DisplayName("FRED는 bp로 재고 다음 영업일에 안다 — 규칙 문장에 적는다")
    @SuppressWarnings("unchecked")
    void fredSeriesInBasisPoints() {
        Fixture fixture = fresh();
        Map<String, Object> out = fixture.service().reaction(fixture.service().parse("fred:DGS10", "etf:SPY", "1", "abs", "10"));
        assertThat(out.get("available")).isEqualTo(true);
        assertThat((String) out.get("rule")).contains("10bp 이상").contains("다음 영업일");
        Map<String, Object> first = ((List<Map<String, Object>>) out.get("recent")).get(0);
        assertThat(Math.abs((double) first.get("move"))).isEqualTo(12.0);
        assertThat(first.get("knownOn")).isNotEqualTo(first.get("date"));
    }

    @Test
    @DisplayName("저장본이 없으면 계산하지 않고 사유를 낸다")
    void missingStoredSeries() {
        Fixture fixture = fresh();
        Map<String, Object> out = fixture.service().reaction(fixture.service().parse("etf:GLD", "etf:SPY", "1", "up", "1"));
        assertThat(out.get("available")).isEqualTo(false);
        assertThat((String) out.get("message")).contains("금 (GLD)").contains("저장본이 없습니다");
    }

    @Test
    @DisplayName("끝 날이 10일 넘게 묵은 계열은 '이력이 멈춤' — 멈춘 이력으로 낸 표를 지금의 것처럼 보이지 않는다")
    void staleSeriesIsNotComputed() {
        List<StoreRepository.TimeseriesPoint> spy = prices(START, DAYS);
        Fixture stale = fixture(spy, lastDate(spy).plusDays(EventReactionService.STALE_DAYS + 1));
        Map<String, Object> out = stale.service().reaction(stale.service().parse("etf:SPY", "etf:QQQ", "1", "up", "1"));
        assertThat(out.get("available")).isEqualTo(false);
        assertThat(out.get("stale")).isEqualTo(true);
        assertThat((String) out.get("message")).contains("이력이 " + lastDate(spy) + "에서 멈췄습니다");

        Fixture edge = fixture(spy, lastDate(spy).plusDays(EventReactionService.STALE_DAYS));
        assertThat(edge.service().reaction(edge.service().parse("etf:SPY", "etf:QQQ", "1", "up", "1")).get("available"))
                .as("딱 10일은 아직 멈춤 아님").isEqualTo(true);
    }

    @Test
    @DisplayName("수집을 깨우지 않는다 — 누적 시계열과 저장본 읽기만(VIX 5년 저장본 포함)")
    void neverTriggersCollection() {
        Fixture fixture = fresh();
        fixture.service().options();
        fixture.service().reaction(fixture.service().parse("ticker:VIX", "etf:SPY", "5", "up", "15"));
        verify(fixture.store(), never()).read(anyString(), anyLong(), anyString());
        verify(fixture.store(), never()).collectedAt(any(), anyLong(), anyString());
        verify(fixture.store(), atLeastOnce()).readStored(Datasets.tickerHistory("^VIX", Datasets.VOLATILITY_STORE_PERIOD));
    }

    @Test
    @DisplayName("ETF 가격은 수집기가 다시 쓰는 10년 안쪽만 — 앞부분은 배당 반영이 멈춘 값")
    void pricesUseTheRewrittenWindow() {
        NavigableMap<LocalDate, Double> prices = new TreeMap<>();
        for (LocalDate date = LocalDate.of(2016, 10, 24); !date.isAfter(LocalDate.of(2026, 11, 27)); date = date.plusDays(1)) {
            prices.put(date, 1.0);
        }
        NavigableMap<LocalDate, Double> window = EventReactionService.recentWindow(prices);
        assertThat(window.firstKey()).isEqualTo(LocalDate.of(2016, 12, 11));
        assertThat(window.lastKey()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(EventReactionService.recentWindow(new TreeMap<>())).isEmpty();
    }

    @Test
    @DisplayName("목록 — 계열마다 임계값과 쓸 수 있는 기간, 기간·표본 기준")
    @SuppressWarnings("unchecked")
    void optionsListSeriesAndThresholds() {
        Map<String, Object> out = fresh().service().options();
        List<Map<String, Object>> events = (List<Map<String, Object>>) out.get("events");
        assertThat(events).hasSize(14);
        Map<String, Object> spy = events.get(0);
        assertThat(spy.get("id")).isEqualTo("etf:SPY");
        assertThat(spy.get("unit")).isEqualTo("%");
        assertThat(spy.get("moveKind")).isEqualTo("return");
        assertThat((Map<String, List<BigDecimal>>) spy.get("thresholds")).containsOnlyKeys("1", "5");
        assertThat(spy.get("from")).isNotNull();
        Map<String, Object> gld = events.stream().filter(e -> e.get("id").equals("etf:GLD")).findFirst().orElseThrow();
        assertThat(gld.get("from")).as("저장본 없음").isNull();
        Map<String, Object> dgs10 = events.stream().filter(e -> e.get("id").equals("fred:DGS10")).findFirst().orElseThrow();
        assertThat(dgs10.get("unit")).isEqualTo("bp");
        assertThat(dgs10.get("moveKind")).isEqualTo("change");
        assertThat((List<Map<String, Object>>) out.get("responses")).hasSize(18);
        assertThat(out.get("horizonsWeeks")).isEqualTo(new int[]{1, 4, 13});
        assertThat(out.get("minSamples")).isEqualTo(20);
    }

    @Test
    @DisplayName("임계값 목록은 계열·기간마다 둘 이상, 오름차순, 양수")
    void thresholdListsAreWellFormed() {
        for (EventReactionService.EventSeries series : EventReactionService.EVENTS) {
            for (int lag : EventReactionService.MOVES) {
                List<BigDecimal> levels = series.thresholds().get(lag);
                assertThat(levels).as(series.id() + " " + lag).hasSizeGreaterThanOrEqualTo(2).isSorted();
                assertThat(levels).allSatisfy(level -> assertThat(level.signum()).isPositive());
            }
        }
    }

    // ------------------------------------------------------------------ 수집기 목록과 대조
    private static final Path INDICATORS = Path.of("../collector/app/indicators.py");

    /** 수집기 파일의 튜플 상수에서 문자열 항목만. 주석(괄호가 든 설명 포함)은 먼저 지웁니다. */
    private static Set<String> tuple(String source, String name) {
        Matcher m = Pattern.compile("^" + name + "(?::[^=]*)? = \\(([^)]*)\\)", Pattern.MULTILINE | Pattern.DOTALL)
                .matcher(source.replaceAll("#[^\\n]*", ""));
        assertThat(m.find()).as(name).isTrue();
        Set<String> out = new LinkedHashSet<>();
        Matcher item = Pattern.compile("\"([A-Z0-9]+)\"").matcher(m.group(1));
        while (item.find()) {
            out.add(item.group(1));
        }
        return out;
    }

    @Test
    @DisplayName("사건·반응 계열의 ETF는 수집기의 고정 목록(PAPER_ETFS), FRED 계열은 수집 목록(FRED_ALL_SERIES)에 들어 있다")
    void seriesAreCollected() throws IOException {
        assumeTrue(Files.exists(INDICATORS), "collector/app/indicators.py를 찾을 수 없습니다");
        String source = Files.readString(INDICATORS);
        Set<String> paperEtfs = tuple(source, "PAPER_ETFS");
        Set<String> fred = new LinkedHashSet<>(tuple(source, "FRED_BASE_SERIES"));
        fred.addAll(tuple(source, "FRED_ADVANCED_SERIES"));
        assertThat(paperEtfs).contains("SPY", "QQQ", "XLRE");

        for (EventReactionService.EventSeries series : EventReactionService.EVENTS) {
            switch (series.source()) {
                case ETF -> assertThat(paperEtfs).as(series.id()).contains(series.key());
                case FRED -> assertThat(fred).as(series.id()).contains(series.key());
                case VIX -> assertThat(series.key()).isEqualTo("VIX");
            }
        }
        for (EventReactionService.ResponseSeries series : EventReactionService.RESPONSES) {
            assertThat(paperEtfs).as(series.id()).contains(series.ticker());
        }
    }
}
