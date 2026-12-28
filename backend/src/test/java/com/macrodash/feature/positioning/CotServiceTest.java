package com.macrodash.feature.positioning;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Snapshot;
import com.macrodash.support.InvalidRequestException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.ToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CotServiceTest {

    @Test
    @DisplayName("lookbackWeeks는 8~520주로 접는다 — Integer.MAX_VALUE가 lookback+8을 넘치게 하지 않는다")
    void lookbackIsClamped() {
        assertThat(CotService.effectiveLookback(Integer.MAX_VALUE)).isEqualTo(CotService.MAX_LOOKBACK_WEEKS);
        assertThat(CotService.effectiveLookback(0)).isEqualTo(52);     // 기본값
        assertThat(CotService.effectiveLookback(-5)).isEqualTo(52);
        assertThat(CotService.effectiveLookback(3)).isEqualTo(8);
        assertThat(CotService.effectiveLookback(104)).isEqualTo(104);
        assertThat(CotService.effectiveLookback(104) + 8).isPositive();
    }

    @Test
    @DisplayName("percentile이 NaN이면 400 — 조용히 이벤트 0건으로 끝내지 않는다")
    void nanPercentileIsRejected() {
        CotService service = new CotService(mock(StoreReader.class));

        assertThatThrownBy(() -> service.extremes("Gold", Double.NaN, 52))
                .isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> service.extremes("Gold", Double.POSITIVE_INFINITY, 52))
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("QA-061: 최신 주 순포지션을 모르면 백분위도 모름 — 직전 주의 백분위를 최신 날짜 옆에 찍지 않는다")
    void percentileIsUnknownWhenLatestIsUnknown() {
        ArrayNode rows = rows(LocalDate.of(2026, 12, 14), LocalDate::toEpochDay);
        rows.addObject().put("date", "2026-12-21").putNull("ncNet");
        List<JsonNode> list = new ArrayList<>();
        rows.forEach(list::add);
        CotService service = new CotService(mock(StoreReader.class));

        Map<String, Object> summary = service.summarize("금", list);

        assertThat(service.summarize("금", list.subList(0, list.size() - 1)).get("percentile")).as("직전 주까지면 나오는 자료").isEqualTo(100.0);
        assertThat(summary.get("ncNet")).isNull();
        assertThat(summary.get("percentile")).isNull();
    }

    @Test
    @DisplayName("QA-1127: 극단 포지션의 기준 글 — 백분위 95는 '상위 5% 이내'·'하위 5% 이내', 소수는 첫째 자리까지")
    @SuppressWarnings("unchecked")
    void extremeRulesNameTheTailNotThePercentile() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode cot = mapper.createObjectNode();
        ObjectNode history = mapper.createObjectNode();
        ObjectNode gold = history.putObject("tickers").putObject("GLD");
        ArrayNode rows = cot.putArray("rows");
        ArrayNode dates = gold.putArray("dates");
        ArrayNode closes = gold.putArray("close");
        for (int week = 0; week < 30; week++) {
            LocalDate day = LocalDate.of(2026, 1, 6).plusWeeks(week);
            rows.addObject().put("date", day.toString()).put("ncNet", 1000.0 + week);
            dates.add(day.plusDays(6).toString());
            closes.add(100.0 + week);
        }
        StoreReader store = mock(StoreReader.class);
        when(store.read(anyString(), anyLong(), eq("cot_history")))
                .thenReturn(Optional.of(new Snapshot("cot", cot, "json", "ok", null, Instant.now())));
        when(store.read(anyString(), anyLong(), eq("sector_history")))
                .thenReturn(Optional.of(new Snapshot("sector", history, "json", "ok", null, Instant.now())));
        CotService service = new CotService(store);

        Map.of(95.0, "5", 97.5, "2.5", 99.9, "0.1").forEach((percentile, tail) -> {
            Map<String, Object> out = service.extremes("금", percentile, 8);
            assertThat(out).as(String.valueOf(out.get("message"))).containsEntry("available", true);
            assertThat((List<Map<String, Object>>) out.get("sides")).extracting(side -> side.get("rule")).containsExactly(
                    "비상업 순포지션이 과거 8주 중 상위 " + tail + "% 이내", "비상업 순포지션이 과거 8주 중 하위 " + tail + "% 이내");
        });
    }

    /**
     * COT의 기준일 — 2023-10-31부터 화요일마다 주 1회(2025-11-11 휴일 주만 앞날인 월요일), 2026-12-14부터 월·수요일 주 2회. 2026-12-21까지면 운영 저장본과
     * 같은 166행입니다.
     */
    private static List<LocalDate> reportDates(LocalDate last) {
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate tuesday = LocalDate.of(2023, 10, 31); !tuesday.isAfter(LocalDate.of(2026, 12, 8)); tuesday = tuesday.plusWeeks(1)) {
            dates.add(tuesday.equals(LocalDate.of(2025, 11, 11)) ? tuesday.minusDays(1) : tuesday);
        }
        for (LocalDate monday = LocalDate.of(2026, 12, 14); !monday.isAfter(last); monday = monday.plusWeeks(1)) {
            dates.add(monday);
            if (!monday.plusDays(2).isAfter(last)) {
                dates.add(monday.plusDays(2));
            }
        }
        return dates;
    }

    private static ArrayNode rows(LocalDate last, ToDoubleFunction<LocalDate> net) {
        ArrayNode rows = new ObjectMapper().createArrayNode();
        reportDates(last).forEach(date -> rows.addObject().put("date", date.toString()).put("ncNet", net.applyAsDouble(date)));
        return rows;
    }

    private static Map<String, Object> summary(LocalDate last, ToDoubleFunction<LocalDate> net) {
        List<JsonNode> list = new ArrayList<>();
        rows(last, net).forEach(list::add);
        return new CotService(mock(StoreReader.class)).summarize("금", list);
    }

    /** 1·4·13주 변화가 견준 두 기준일 사이의 날 수 — 순포지션을 날짜 번호로 두면 변화 값이 곧 날 수입니다. */
    private static List<Object> spans(LocalDate last) {
        Map<String, Object> summary = summary(last, LocalDate::toEpochDay);
        return List.of(summary.get("change1w"), summary.get("change4w"), summary.get("change13w"));
    }

    @Test
    @DisplayName("QA-1164: 주 2회 발표에서도 1·4·13주 변화는 7·28·91일 앞에 가장 가까운 기준일과 견준다")
    void changesSpanTheWeeksTheyName() {
        assertThat(spans(LocalDate.of(2026, 12, 8))).as("주 1회였던 때").containsExactly(7.0, 28.0, 91.0);
        assertThat(spans(LocalDate.of(2026, 12, 16))).as("12-08 · 11-17 · 09-15(화)와").containsExactly(8.0, 29.0, 92.0);
        assertThat(spans(LocalDate.of(2026, 12, 21))).as("12-14(월) · 11-24 · 09-22(화)와").containsExactly(7.0, 27.0, 90.0);
        assertThat(spans(LocalDate.of(2027, 6, 30))).as("주 2회만 남은 때").containsExactly(7.0, 28.0, 91.0);
    }

    @Test
    @DisplayName("QA-1164: 3년 백분위는 최신 기준일에서 156주 앞까지, 한 주에 한 값으로만 센다")
    void percentileCountsEachWeekOnceWithinThreeYears() {
        // 156주보다 앞선 여덟 주와 같은 주의 수요일 값만 최신 값보다 큽니다 — 셈에 들면 100%가 아닙니다.
        Map<String, Object> summary = summary(LocalDate.of(2026, 12, 21), date -> date.equals(LocalDate.of(2026, 12, 21)) ? 50
                : date.isBefore(LocalDate.of(2023, 12, 22)) || date.equals(LocalDate.of(2026, 12, 16)) ? 100 : 0);

        assertThat(summary.get("percentile")).isEqualTo(100.0);
    }

    /** 그 COT 행과, 앞뒤로 넉넉한 평일 종가(날마다 다름 — 출발일이 바뀌면 수익률도 바뀜)가 있는 저장본으로 만든 금의 극단 성적(52주·상하위 5%). */
    private static Map<String, Object> goldExtremes(ArrayNode rows) {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode cot = mapper.createObjectNode();
        cot.set("rows", rows);
        ObjectNode history = mapper.createObjectNode();
        ObjectNode gold = history.putObject("tickers").putObject("GLD");
        ArrayNode dates = gold.putArray("dates");
        ArrayNode closes = gold.putArray("close");
        for (LocalDate day = LocalDate.of(2023, 10, 2); day.isBefore(LocalDate.of(2027, 6, 1)); day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                dates.add(day.toString());
                closes.add(100 + 10 * Math.sin(day.toEpochDay() / 30.0));
            }
        }
        StoreReader store = mock(StoreReader.class);
        when(store.read(anyString(), anyLong(), eq("cot_history")))
                .thenReturn(Optional.of(new Snapshot("cot", cot, "json", "ok", null, Instant.now())));
        when(store.read(anyString(), anyLong(), eq("sector_history")))
                .thenReturn(Optional.of(new Snapshot("sector", history, "json", "ok", null, Instant.now())));
        return new CotService(store).extremes("금", 95, 52);
    }

    /** 신호가 고르게 나오는 물결 — 2026-12-14(주 2회의 시작) 뒤에도 신호가 있습니다. */
    private static final ToDoubleFunction<LocalDate> WAVE = date -> 1000 * Math.cos(date.toEpochDay() / 40.0) + date.toEpochDay() % 7;

    @SuppressWarnings("unchecked")
    private static List<String> longSignals(Map<String, Object> extremes) {
        return ((List<Map<String, Object>>) extremes.get("recentEvents")).stream()
                .filter(event -> "극단 롱".equals(event.get("side"))).map(event -> String.valueOf(event.get("date"))).toList();
    }

    @SuppressWarnings("unchecked")
    private static int count(Map<String, Object> extremes, String column) {
        Map<String, Object> longSide = ((List<Map<String, Object>>) extremes.get("sides")).getFirst();
        return (int) ((Map<String, Object>) longSide.get(column)).get("count");
    }

    @Test
    @DisplayName("QA-1164: 같은 주의 월·수요일 값이 모두 극단이어도 신호는 한 번이고, 비교 기준 '아무 때나'도 한 주에 한 번 센다")
    void aWeekIsOneSignal() {
        // 줄곧 내려오다 마지막 두 주만 가장 높습니다 — 12-14(월)·12-16(수)·12-21(월).
        Map<String, Object> out = goldExtremes(rows(LocalDate.of(2026, 12, 21),
                date -> date.isBefore(LocalDate.of(2026, 12, 14)) ? -date.toEpochDay() : date.toEpochDay()));

        assertThat(longSignals(out)).containsExactly("2026-12-21", "2026-12-14");
        assertThat(count(out, "h4")).isEqualTo(2);
        assertThat(count(out, "baseline4")).as("2023-10-31 주부터 2026-12-21 주까지").isEqualTo(165);
    }

    @Test
    @DisplayName("QA-1164: 수요일 기준값이 하나 더 나와도 지난 신호와 비교 기준은 그대로다")
    void aWednesdayReportDoesNotRewriteHistory() {
        Map<String, Object> monday = goldExtremes(rows(LocalDate.of(2027, 3, 1), WAVE));
        Map<String, Object> wednesday = goldExtremes(rows(LocalDate.of(2027, 3, 3), WAVE));

        assertThat(longSignals(monday)).as("주 2회가 된 뒤의 신호가 있어야 뜻이 있음").contains("2027-02-08");
        assertThat(wednesday.get("sides")).isEqualTo(monday.get("sides"));
        assertThat(wednesday.get("recentEvents")).isEqualTo(monday.get("recentEvents"));
    }

    @Test
    @DisplayName("QA-1164: 값이 빈 주 — 월요일 값이 비면 그 주의 다른 기준일로 세고, 주가 통째로 비면 백분위의 표본과 '아무 때나'에서 빼며, 아는 주가 모자라면 판정하지 않는다")
    @SuppressWarnings("unchecked")
    void weeksWithoutAValueAreNotCounted() {
        ArrayNode rows = rows(LocalDate.of(2027, 3, 1), WAVE);
        rows.forEach(row -> {
            if (List.of("2026-06-16", "2027-02-08").contains(row.get("date").asString(""))) {
                ((ObjectNode) row).putNull("ncNet");
            }
        });
        ArrayNode recent = new ObjectMapper().createArrayNode();
        rows.forEach(row -> {
            if (row.get("date").asString("").compareTo("2026-01-13") >= 0) {
                recent.add(row);
            }
        });

        Map<String, Object> out = goldExtremes(rows);

        assertThat(longSignals(out).getFirst()).as("02-08(월)이 비어 02-10(수)로").isEqualTo("2027-02-10");
        assertThat(count(out, "baseline4")).as("2023-10-31 주부터 2027-03-01 주까지 175주에서 빈 한 주를 뺌").isEqualTo(174);
        assertThat(((List<Map<String, Object>>) out.get("recentEvents")).stream().filter(event -> "2026-10-06".equals(event.get("date"))))
                .as("앞 52주 가운데 아는 주 51 + 그 주").singleElement().extracting(event -> event.get("percentile")).isEqualTo(100.0 / 52);
        assertThat(goldExtremes(recent)).as("자리는 60주지만 아는 주는 59주").containsEntry("available", false);

        List<JsonNode> list = new ArrayList<>();
        rows.forEach(list::add);
        assertThat(new CotService(mock(StoreReader.class)).summarize("금", list).get("percentile"))
                .as("3년 백분위 — 최신 값과 그 앞 156주에서 빈 한 주를 뺀 156주 가운데 최신 값 이하가 131주").isEqualTo(131 / 156.0 * 100);
    }

    @Test
    @DisplayName("QA-1164: 저장본이 156주 앞까지 덮지 못하면 '3년 백분위'는 모름이고, 1·4·13주 변화는 그대로 낸다")
    void percentileNeedsThreeYears() {
        List<JsonNode> all = new ArrayList<>();
        rows(LocalDate.of(2026, 12, 21), LocalDate::toEpochDay).forEach(all::add);
        CotService service = new CotService(mock(StoreReader.class));
        // 156주 앞의 자리는 2023-12-25(월) — 앞뒤 3일 안의 첫 행은 2023-12-26(화)입니다.
        List<JsonNode> enough = all.stream().filter(row -> row.get("date").asString("").compareTo("2023-12-26") >= 0).toList();
        List<JsonNode> short3y = enough.subList(1, enough.size());

        assertThat(service.summarize("금", enough).get("percentile")).isEqualTo(100.0);
        assertThat(service.summarize("금", short3y).get("percentile")).isNull();
        assertThat(service.summarize("금", short3y).get("change13w")).isEqualTo(90.0);
    }

    @Test
    @DisplayName("QA-1164: 최신 기준일의 값을 모르면 같은 주의 앞 기준일 값이 있어도 변화·백분위는 모름이다")
    void latestUnknownMeansUnknownChanges() {
        List<JsonNode> list = new ArrayList<>();
        ArrayNode rows = rows(LocalDate.of(2026, 12, 14), LocalDate::toEpochDay);
        rows.addObject().put("date", "2026-12-16").putNull("ncNet");
        rows.forEach(list::add);

        Map<String, Object> summary = new CotService(mock(StoreReader.class)).summarize("금", list);

        assertThat(summary.get("date")).isEqualTo("2026-12-16");
        assertThat(summary.get("change1w")).isNull();
        assertThat(summary.get("change4w")).isNull();
        assertThat(summary.get("change13w")).isNull();
        assertThat(summary.get("percentile")).isNull();
    }
}
