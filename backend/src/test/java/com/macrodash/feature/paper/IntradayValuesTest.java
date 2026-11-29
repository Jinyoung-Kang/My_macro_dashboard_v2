package com.macrodash.feature.paper;

import com.macrodash.store.Snapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 장중 값 채우기(ADR 0056)의 스위치·한국 카드 문지기·값 표 — 합성 자료만.
 */
class IntradayValuesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final LocalDate SESSION = LocalDate.of(2026, 12, 2);
    private static final Instant ASSEMBLED = Instant.parse("2026-12-02T01:01:30Z");

    private static ObjectNode body(boolean continuity, Boolean values, boolean korea) {
        ObjectNode body = MAPPER.createObjectNode();
        ObjectNode scope = korea ? body.putObject("kr") : body;
        scope.put("continuity", continuity);
        if (values != null) {
            scope.put("intradayValues", values);
        }
        return body;
    }

    @Test
    @DisplayName("스위치 — 키가 없거나 불리언이 아니면 꺼짐, 판단 이어받기가 꺼져 있으면 켜도 들지 않음, 시장별로 따로")
    void switchNeedsContinuity() {
        assertThat(IntradayValues.on(null, false)).isFalse();
        assertThat(IntradayValues.on(body(true, null, false), false)).isFalse();
        assertThat(IntradayValues.on(body(true, true, false), false)).isTrue();
        assertThat(IntradayValues.on(body(false, true, false), false)).as("이어받기 꺼짐").isFalse();
        assertThat(IntradayValues.on(body(true, true, true), true)).isTrue();
        assertThat(IntradayValues.on(body(true, true, true), false)).as("한국만 켬").isFalse();
        ObjectNode text = body(true, null, false);
        text.put("intradayValues", "true");
        assertThat(IntradayValues.on(text, false)).as("글자는 불리언이 아님").isFalse();
    }

    private static Snapshot cards(Instant collectedAt, String status, boolean stale, String lastTs) {
        ObjectNode payload = MAPPER.createObjectNode();
        ObjectNode item = payload.putArray("categories").addObject().putArray("items").addObject();
        item.put("key", "usdkrw").put("price", 1412.5).put("status", status).put("isStale", stale).put("lastTs", lastTs);
        payload.withArray("categories").get(0).withArray("items").addObject().put("key", "jpykrw").put("price", 930.0)
                .put("status", "ok").put("lastTs", "2026-12-02 10:00 KST");
        return new Snapshot("macro.collected", payload, "json", "ok", null, collectedAt);
    }

    @Test
    @DisplayName("한국 카드 문지기 — 원/달러만, 상태 ok·이어받은 값 아님·카드 시각이 그 세션 날짜·저장본이 조립 전 15분 안일 때만(아니면 아무것도 쓰지 않음)")
    void krCardsGate() {
        Instant fresh = ASSEMBLED.minusSeconds(80);
        IntradayValues.KrCards ok = IntradayValues.KrCards.of(cards(fresh, "ok", false, "2026-12-02 10:00 KST"), ASSEMBLED, SESSION);
        assertThat(ok.values()).containsExactly(Map.entry("usdkrw", 1412.5));
        assertThat(ok.lastTs()).containsEntry("usdkrw", "2026-12-02 10:00 KST");
        assertThat(ok.collectedAt()).isEqualTo(fresh);
        assertThat(IntradayValues.KrCards.of(cards(fresh, "error", false, "2026-12-02 10:00 KST"), ASSEMBLED, SESSION).values()).isEmpty();
        assertThat(IntradayValues.KrCards.of(cards(fresh, "ok", true, "2026-12-02 10:00 KST"), ASSEMBLED, SESSION).values()).isEmpty();
        assertThat(IntradayValues.KrCards.of(cards(fresh, "ok", false, "2026-11-28 07:09 KST"), ASSEMBLED, SESSION).values())
                .as("지난 거래일 시세(주말에 멈춘 값)").isEmpty();
        assertThat(IntradayValues.KrCards.of(cards(ASSEMBLED.plusSeconds(1), "ok", false, "2026-12-02 10:01 KST"), ASSEMBLED, SESSION))
                .as("조립 뒤에 수집").isEqualTo(IntradayValues.KrCards.NONE);
        assertThat(IntradayValues.KrCards.of(cards(ASSEMBLED.minusSeconds(16 * 60), "ok", false, "2026-12-02 09:45 KST"), ASSEMBLED,
                SESSION)).as("15분 넘게 묵음").isEqualTo(IntradayValues.KrCards.NONE);
        assertThat(IntradayValues.KrCards.of(null, ASSEMBLED, SESSION)).isEqualTo(IntradayValues.KrCards.NONE);
    }

    @Test
    @DisplayName("값 표 — 장중 값이 먼저, 결정 때 값은 정해 둔 이름만(대소문자 무시), 출처를 가름")
    void tableAllowList() {
        IntradayValues.Table us = IntradayValues.us(Map.of("vix", 17.2, "AAPL", 230.0),
                MAPPER.readTree("{\"2_macroCards\":{\"cards\":{\"items\":[{\"key\":\"us10y\",\"price\":5.2},{\"key\":\"vix\",\"price\":16.0}]}},"
                        + "\"4_regime\":{\"inputs\":{\"hyOas\":{\"value\":3.35}}}}"), 41L, null);
        assertThat(us.decision()).containsOnlyKeys("hyOas");
        assertThat(us.merged()).containsEntry("vix", 17.2).containsEntry("hyOas", 3.35).doesNotContainKey("us10y");
        assertThat(us.from("HYOAS")).isEqualTo(IntradayValues.DECISION);
        assertThat(us.from("vix")).isEqualTo(IntradayValues.INTRADAY);
        assertThat(us.from("us10y")).isNull();

        IntradayValues.Table kr = IntradayValues.kr(Map.of("005930", 60500.0), IntradayValues.KrCards.NONE,
                MAPPER.readTree("{\"3_kr_macro\":{\"fx\":{\"items\":[{\"key\":\"usdkrw\",\"close\":1385.5}]},\"investorFlows\":{\"rows\":"
                        + "[{\"market\":\"KOSPI\",\"foreigner\":{\"sessionNet\":-1.0,\"net5\":-2.0,\"net20\":3.0}}]}}}"), 51L);
        assertThat(kr.decision()).containsOnlyKeys("kospiForeignNet", "kospiForeignNet5", "kospiForeignNet20");
        assertThat(kr.from("usdkrw")).as("환율 일봉 종가는 결정 때 값으로 채우지 않음").isNull();
        assertThat(kr.from("005930")).isEqualTo(IntradayValues.INTRADAY);
    }
}
