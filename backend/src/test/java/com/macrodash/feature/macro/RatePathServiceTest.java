package com.macrodash.feature.macro;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** 금리 경로 읽기(ADR 0061) — 저장본만 읽고 수집을 일으키지 않는다, 없는 값은 null 그대로. 가격과 금리는 지어낸 값. */
class RatePathServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final StoreReader store = mock(StoreReader.class);

    private Map<String, Object> read(String json) {
        when(store.readStored(Datasets.SNAP_FED_FUNDS_FUTURES)).thenReturn(Optional.ofNullable(json).map(text -> new Snapshot(
                Datasets.SNAP_FED_FUNDS_FUTURES, MAPPER.readTree(text), "json", "ok", null, Instant.parse("2026-12-21T23:15:00Z"))));
        return new RatePathController(new RatePathService(store)).ratePath();
    }

    @Test
    @DisplayName("저장본의 칸을 그대로 내보내고 모르는 값은 null — 수집을 요청하는 읽기는 쓰지 않는다")
    void servesTheStoredSnapshotAsIs() {
        Map<String, Object> out = read("""
                {"contract": 1, "source": "Yahoo Finance", "session": "2026-12-21",
                 "policy": {"targetLow": 1.0, "targetHigh": 1.25, "targetAsOf": "2026-12-21", "effr": null, "effrAsOf": null},
                 "months": [{"month": "2026-12", "symbol": "ZQZ26.CBT", "price": 98.86, "impliedRate": 1.14, "impliedRateWeekAgo": null, "meetings": ["2026-12-09"]},
                            {"month": "2028-01", "symbol": "ZQF28.CBT", "price": null, "impliedRate": null, "impliedRateWeekAgo": null, "meetings": null}]}
                """);

        verify(store).readStored(Datasets.SNAP_FED_FUNDS_FUTURES);
        verifyNoMoreInteractions(store);
        assertThat(out).containsOnlyKeys("available", "reason", "collectedAtKst", "ageSeconds", "source", "session", "policy", "months");
        assertThat(out).containsEntry("available", true).containsEntry("reason", null)
                .containsEntry("collectedAtKst", "2026-12-22 08:15 KST")
                .containsEntry("source", "Yahoo Finance").containsEntry("session", "2026-12-21");
        JsonNode policy = (JsonNode) out.get("policy");
        assertThat(policy.get("targetHigh").asDouble()).isEqualTo(1.25);
        assertThat(policy.get("effr").isNull()).as("받지 못한 금리는 0이 아니라 null").isTrue();
        JsonNode months = (JsonNode) out.get("months");
        assertThat(months.size()).isEqualTo(2);
        assertThat(months.get(0).get("impliedRate").asDouble()).isEqualTo(1.14);
        assertThat(months.get(1).get("impliedRate").isNull()).isTrue();
        assertThat(months.get(1).get("meetings").isNull()).as("일정을 모르는 달은 빈 목록이 아니라 null").isTrue();
    }

    @Test
    @DisplayName("저장본이 없거나 달 목록이 없으면 '자료 없음'과 까닭뿐이다")
    void unavailableWithoutMonths() {
        for (String json : new String[]{null, "{\"session\": \"2026-12-21\"}", "{\"months\": []}", "{\"months\": {}}"}) {
            assertThat(read(json)).as(String.valueOf(json)).containsOnlyKeys("available", "reason")
                    .containsEntry("available", false).containsEntry("reason", "아직 자료가 없습니다.");
        }
    }
}
