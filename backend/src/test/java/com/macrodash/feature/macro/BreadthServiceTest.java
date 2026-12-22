package com.macrodash.feature.macro;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import com.macrodash.store.StoreRepository;
import com.macrodash.store.StoreRepository.TimeseriesPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 시장 폭 읽기(ADR 0061) — 저장본과 기록만 읽고 수집을 일으키지 않는다, 모르는 값은 null 그대로. 값과 종목 이름은 지어낸 것입니다. */
class BreadthServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final StoreReader store = mock(StoreReader.class);
    private final StoreRepository repository = mock(StoreRepository.class);

    private Map<String, Object> answer(String json) {
        when(store.readStored(Datasets.SNAP_US_BREADTH)).thenReturn(Optional.ofNullable(json).map(text -> new Snapshot(
                Datasets.SNAP_US_BREADTH, MAPPER.readTree(text), "json", "ok", null, Instant.parse("2026-12-21T23:16:00Z"))));
        Map<String, Object> out = new BreadthController(new BreadthService(store, repository)).breadth();
        verify(store, never()).read(anyString(), anyLong(), any());
        return out;
    }

    private void series(String name, TimeseriesPoint... points) {
        when(repository.readTimeseries(Datasets.TS_US_BREADTH, name, null)).thenReturn(List.of(points));
    }

    private static TimeseriesPoint point(String date, double value) {
        return new TimeseriesPoint(LocalDate.parse(date), value);
    }

    @Test
    @DisplayName("저장본의 값을 그대로, 기록은 날짜마다 세 창으로 — 모자란 창과 빠진 날은 null이고 0으로 채우지 않는다")
    void servesTheStoredValues() {
        series("pct20", point("2026-12-18", 45.5), point("2026-12-21", 39.76));
        series("pct50", point("2026-12-21", 41.75));
        series("pct200", point("2026-12-18", 51.0));

        Map<String, Object> out = answer("""
                {"contract": 1, "source": "TradingView", "session": "2026-12-21", "total": 503, "minValid": 450,
                 "windows": {"20": {"valid": 503, "above": 200, "pct": 39.76, "missing": []},
                             "50": {"valid": 503, "above": 210, "pct": 41.75, "missing": []},
                             "200": {"valid": 449, "above": null, "pct": null, "missing": ["FAKE1"]}}}
                """);

        assertThat(out).containsOnlyKeys("available", "reason", "collectedAtKst", "source", "session", "total", "minValid", "windows", "history")
                .containsEntry("available", true).containsEntry("reason", null)
                .containsEntry("collectedAtKst", "2026-12-22 08:16 KST")
                .containsEntry("source", "TradingView").containsEntry("session", "2026-12-21");
        JsonNode body = MAPPER.valueToTree(out);
        assertThat(body.path("total").asInt()).isEqualTo(503);
        assertThat(body.path("minValid").asInt()).isEqualTo(450);
        assertThat(body.path("windows").path("20").path("pct").asDouble()).isEqualTo(39.76);
        assertThat(body.path("windows").path("200").get("pct").isNull()).isTrue();
        assertThat(body.path("windows").path("200").get("above").isNull()).isTrue();
        assertThat(body.path("history")).isEqualTo(MAPPER.readTree("""
                [{"date": "2026-12-18", "pct20": 45.5, "pct50": null, "pct200": 51.0},
                 {"date": "2026-12-21", "pct20": 39.76, "pct50": 41.75, "pct200": null}]
                """));
    }

    @Test
    @DisplayName("저장본이 없으면 available:false와 까닭뿐 — 숫자를 싣지 않고 수집도 요청하지 않는다")
    void missingSnapshotIsUnavailable() {
        Map<String, Object> out = answer(null);

        assertThat(out).containsOnlyKeys("available", "reason").containsEntry("available", false);
        assertThat(out.get("reason")).asString().isNotBlank();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"windows\": null}", "{\"windows\": []}", "null"})
    @DisplayName("저장본의 모양이 다르면 '자료 없음'")
    void unreadableSnapshotIsUnavailable(String json) {
        assertThat(answer(json)).containsOnlyKeys("available", "reason").containsEntry("available", false);
    }
}
