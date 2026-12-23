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

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
    void percentileIsUnknownWhenLatestIsUnknown() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<JsonNode> rows = new ArrayList<>();
        for (int week = 1; week <= 10; week++) {
            rows.add(mapper.readTree("{\"date\": \"2026-08-%02d\", \"ncNet\": %d}".formatted(week, week * 100)));
        }
        rows.add(mapper.readTree("{\"date\": \"2026-08-20\", \"ncNet\": null}"));

        Map<String, Object> summary = new CotService(mock(StoreReader.class)).summarize("Gold", rows);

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
}
