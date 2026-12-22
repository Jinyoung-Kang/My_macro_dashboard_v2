package com.macrodash.feature.insight;

import com.macrodash.Kst;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.function.IntToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 상관 응답의 95% 구간 칸(ADR 0062) — 변화끼리에만 값, 내지 못하면 null과 사유, 계산하기 전에 돌아가는 응답에는 칸이 없음.
 */
class CorrelationIntervalResponseTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int POINTS = 80;

    private static Optional<Snapshot> points(String name, IntToDoubleFunction value) {
        ObjectNode payload = MAPPER.createObjectNode();
        ArrayNode array = payload.putArray("points");
        for (int i = 0; i < POINTS; i++) {
            array.addObject().put("date", Kst.today().minusDays(POINTS - i).toString()).put("value", value.applyAsDouble(i));
        }
        return Optional.of(new Snapshot(name, payload, "json", "ok", null, Instant.now()));
    }

    /** 지어낸 계열 — DGS10·DGS2는 들쭉날쭉한 값, T10Y3M은 변하지 않는 값. 나머지는 저장본 없음. */
    private static AnalyticsService service() {
        StoreReader store = mock(StoreReader.class);
        when(store.read(anyString(), anyLong(), anyString())).thenReturn(Optional.empty());
        when(store.read(eq(Datasets.fredSeries("DGS10")), anyLong(), anyString()))
                .thenReturn(points("a", i -> (i * 37) % 101));
        when(store.read(eq(Datasets.fredSeries("DGS2")), anyLong(), anyString()))
                .thenReturn(points("b", i -> (i * 37) % 101 + (i * 53) % 97));
        when(store.read(eq(Datasets.fredSeries("T10Y3M")), anyLong(), anyString()))
                .thenReturn(points("c", i -> 1.0));
        return new AnalyticsService(store);
    }

    private static JsonNode correlation(String x, String y, String mode) {
        return MAPPER.valueToTree(service().correlation(x, y, 20, 1, mode));
    }

    @Test
    @DisplayName("변화끼리면 다섯 칸 — 상관계수를 품고, 유효 표본은 표본 수를 넘지 않고, 사유는 null")
    void changesHaveInterval() {
        JsonNode response = correlation("fred:DGS10", "fred:DGS2", "change");

        JsonNode interval = response.path("interval");
        assertThat(interval.propertyNames()).containsExactly("level", "low", "high", "effectiveSamples", "includesZero");
        assertThat(interval.path("level").asInt()).isEqualTo(95);
        assertThat(interval.path("low").asDouble()).isLessThan(response.path("overall").asDouble());
        assertThat(interval.path("high").asDouble()).isGreaterThan(response.path("overall").asDouble());
        assertThat(interval.path("effectiveSamples").asDouble()).isBetween(10.0, response.path("samples").asDouble());
        assertThat(interval.path("includesZero").isBoolean()).isTrue();
        assertThat(response.has("intervalReason")).isTrue();
        assertThat(response.path("intervalReason").isNull()).isTrue();
    }

    @Test
    @DisplayName("수준끼리·한쪽이 변하지 않는 계열은 null과 사유 — 사유에 '추정'을 쓰지 않음(추정 계열의 표시와 헷갈림)")
    void reasonInsteadOfInterval() {
        JsonNode level = correlation("fred:DGS10", "fred:DGS2", "level");
        assertThat(level.path("available").asBoolean()).isTrue();
        assertReason(level, "수준끼리는");

        JsonNode constant = correlation("fred:DGS10", "fred:T10Y3M", "change");
        assertThat(constant.path("available").asBoolean(true)).isFalse();
        assertReason(constant, "한쪽 값이 변하지 않아");
    }

    private static void assertReason(JsonNode response, String start) {
        assertThat(response.has("interval")).isTrue();
        assertThat(response.path("interval").isNull()).isTrue();
        assertThat(response.path("intervalReason").asString()).startsWith(start).doesNotContain("추정");
    }

    @Test
    @DisplayName("계산하기 전에 돌아가는 응답(모르는 계열·같은 계열·저장본 없음)에는 칸이 없다")
    void earlyReturnsHaveNoInterval() {
        for (List<String> pair : List.of(List.of("없는:계열", "etf:SPY"), List.of("fred:DGS2", "fred:DGS2"),
                List.of("fred:DGS10", "etf:SPY"))) {
            JsonNode response = correlation(pair.get(0), pair.get(1), "change");
            assertThat(response.path("available").asBoolean(true)).as("%s", pair).isFalse();
            assertThat(response.has("interval")).as("%s", pair).isFalse();
            assertThat(response.has("intervalReason")).as("%s", pair).isFalse();
        }
    }
}
