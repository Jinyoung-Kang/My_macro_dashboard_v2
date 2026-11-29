package com.macrodash.feature.paper;

import com.macrodash.analytics.CarriedConditions;
import com.macrodash.store.PaperStore.IntradayPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 달라진 것이 없으면 장중 판단을 부르지 않기(ADR 0056 결정 B)의 판정 — 다섯 조건의 경계(하나라도 어긋나면 부름)·들 자리·스위치. 합성 자료만.
 */
class IntradaySkipTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    /** 그 세션 결정 패킷(미국) — 카드 vix 18, 국면 hyOas 3.35, 8_prices AAPL 240. */
    private static final JsonNode US_DECISION = MAPPER.readTree("""
            {"2_macroCards":{"cards":{"items":[{"key":"vix","price":18.0}]}},"4_regime":{"inputs":{"hyOas":{"value":3.35}}},
             "8_prices":{"columns":["ticker","role","date","close"],"rows":[["AAPL","HOLDING","2026-10-30",240.0]]}}""");

    private static ObjectNode packet(String conditions, String checks, String pending, String events) {
        String text = "{\"3c_carried\":{\"conditions\":" + conditions + ",\"values\":{\"intraday\":{}}},"
                + "\"4_portfolio\":{\"positions\":[{\"ticker\":\"AAPL\",\"checks\":" + checks + "}],\"pending\":" + pending + "}"
                + (events == null ? "" : ",\"3d_events\":" + events) + "}";
        return (ObjectNode) MAPPER.readTree(text);
    }

    private static String row(String metric, String op, double level, String status, String from) {
        return "{\"metric\":\"" + metric + "\",\"op\":\"" + op + "\",\"level\":" + level + ",\"current\":1,\"valueFrom\":"
                + (from == null ? "null" : "\"" + from + "\"") + ",\"status\":\"" + status + "\"}";
    }

    private static final String QUIET_CONDITIONS = "[" + row("vix", "ABOVE", 17.0, CarriedConditions.MET, "INTRADAY") + ","
            + row("hyOas", "ABOVE", 3.0, CarriedConditions.MET, "DECISION") + "]";
    private static final String QUIET_CHECKS = "{\"conditions\":[" + row("AAPL", "BELOW", 200.0, CarriedConditions.NOT_MET, "INTRADAY") + "]}";
    private static final String NO_EVENTS = "{\"items\":[]}";

    @Test
    @DisplayName("건너뜀 — 장중 값으로 매긴 조건의 상태가 결정 패킷 값으로 매긴 상태와 같고, 평가 불가·기준 시각 전 대기 주문·사건 뉴스가 없음(보유 행 checks 포함, "
            + "결정 때 값으로 매긴 줄은 정의상 같음) — 사유에 수를 적음")
    void skipsWhenNothingChanged() {
        IntradaySkip.Verdict verdict = IntradaySkip.judge(packet(QUIET_CONDITIONS, QUIET_CHECKS,
                "[{\"state\":\"" + CheckpointPacket.PENDING_DUE + "\"}]", NO_EVENTS), US_DECISION, false);
        assertThat(verdict.skip()).isTrue();
        assertThat(verdict.blocker()).isNull();
        assertThat(verdict.conditions()).isEqualTo(3);
        assertThat(verdict.met()).isEqualTo(2);
        assertThat(verdict.notMet()).isEqualTo(1);
        assertThat(verdict.fromDecision()).isEqualTo(1);
        assertThat(verdict.reason()).startsWith(IntradaySkip.REASON + " — 조건 3개");
        assertThat(IntradaySkip.judge(packet("[]", "null", "[]", NO_EVENTS), US_DECISION, false).skip()).as("조건이 없어도").isTrue();
    }

    @Test
    @DisplayName("부름 — 상태가 바뀜(결정 때 미충족 → 지금 충족)·평가 불가·결정 패킷에 그 값이 없음·기준 시각 전 대기 주문·사건 뉴스 있음·섹션 없음(모름)·값 채우기 끈 판")
    void callsOnAnyDifference() {
        String changed = "[" + row("vix", "ABOVE", 19.0, CarriedConditions.MET, "INTRADAY") + "]";   // 결정 때 18 > 19 아님
        assertThat(IntradaySkip.judge(packet(changed, "null", "[]", NO_EVENTS), US_DECISION, false).blocker())
                .isEqualTo(IntradaySkip.CHANGED);
        String unknown = "[" + row("us10y", "ABOVE", 5.0, CarriedConditions.UNEVALUABLE, null) + "]";
        assertThat(IntradaySkip.judge(packet(unknown, "null", "[]", NO_EVENTS), US_DECISION, false).blocker())
                .isEqualTo(IntradaySkip.UNEVALUABLE);
        String noDecisionValue = "[" + row("MSFT", "ABOVE", 500.0, CarriedConditions.MET, "INTRADAY") + "]";
        assertThat(IntradaySkip.judge(packet(noDecisionValue, "null", "[]", NO_EVENTS), US_DECISION, false).blocker())
                .isEqualTo(IntradaySkip.NO_DECISION_VALUE);
        String changedCheck = "{\"conditions\":[" + row("AAPL", "BELOW", 245.0, CarriedConditions.NOT_MET, "INTRADAY") + "]}";
        assertThat(IntradaySkip.judge(packet(QUIET_CONDITIONS, changedCheck, "[]", NO_EVENTS), US_DECISION, false).blocker())
                .as("보유 행 조건 — 결정 때 240 < 245 충족, 지금 미충족").isEqualTo(IntradaySkip.CHANGED);
        assertThat(IntradaySkip.judge(packet(QUIET_CONDITIONS, QUIET_CHECKS, "[{\"state\":\"" + CheckpointPacket.PENDING_AHEAD + "\"}]",
                NO_EVENTS), US_DECISION, false).blocker()).isEqualTo(IntradaySkip.PENDING_AHEAD);
        assertThat(IntradaySkip.judge(packet(QUIET_CONDITIONS, QUIET_CHECKS, "[]", "{\"items\":[{\"title\":\"x\"}]}"), US_DECISION,
                false).blocker()).isEqualTo(IntradaySkip.EVENTS);
        assertThat(IntradaySkip.judge(packet(QUIET_CONDITIONS, QUIET_CHECKS, "[]", null), US_DECISION, false).blocker())
                .isEqualTo(IntradaySkip.EVENTS_UNKNOWN);
        assertThat(IntradaySkip.judge(packet(QUIET_CONDITIONS, QUIET_CHECKS, "[]", "{\"text\":\"꺼짐\"}"), US_DECISION, false).blocker())
                .as("items가 없는 섹션(꺼짐·자료 없음)").isEqualTo(IntradaySkip.EVENTS_UNKNOWN);
        ObjectNode noValues = packet(QUIET_CONDITIONS, QUIET_CHECKS, "[]", NO_EVENTS);
        ((ObjectNode) noValues.get("3c_carried")).remove("values");
        assertThat(IntradaySkip.judge(noValues, US_DECISION, false).blocker()).isEqualTo(IntradaySkip.NO_VALUES);
    }

    @Test
    @DisplayName("한국 패킷 그대로 — 보유 행은 4_portfolio.ledger.positions, 감시 밖 종목 조건이 평가 불가면 부름; 카드 값이 결정 때 환율과 다른 상태면 부름")
    void judgesTheRealKrPacket() {
        KrCheckpointPacket.Inputs in = KrIntradayContinuityPacketTest.inputs();
        JsonNode night = PacketBuilder.readSent(in.night().packetText(), MAPPER);
        IntradayValues.KrCards cards = new IntradayValues.KrCards(java.util.Map.of("usdkrw", 1412.5), null, java.util.Map.of());
        JsonNode body = KrCheckpointPacket.build(in, MAPPER, KrIntradayContinuityPacketTest.extra().withValues(cards)).body();
        assertThat(IntradaySkip.judge(body, night, true).blocker()).as("원/달러 1412.5 충족 — 결정 때 1385.5는 미충족").isEqualTo(IntradaySkip.CHANGED);
        assertThat(IntradaySkip.decisionValues(night, true)).containsEntry("usdkrw", 1385.5).containsEntry("005930", 61000.0)
                .containsEntry("kospiForeignNet5", -3500.0);
    }

    @Test
    @DisplayName("한국 빌더 출력 그대로 — 조건이 조용해도 기준 시각 전 대기 주문이 있으면 PENDING_AHEAD, 그것이 없고 사건 뉴스가 있으면 EVENTS, 둘 다 없으면 건너뜀")
    void realKrPacketBoundaries() {
        KrCheckpointPacket.Inputs base = KrIntradayContinuityPacketTest.inputs();
        com.macrodash.store.PaperStore.Decision n = base.night();
        com.macrodash.store.PaperStore.Decision quiet = new com.macrodash.store.PaperStore.Decision(n.id(), n.bookCode(),
                n.asOfTradingDate(), n.kind(), n.decidedAt(), n.status(), n.model(), n.frameworkVersion(), n.settingsVersion(),
                n.selectionAsOf(), n.targetExposurePct(), null, null, null, MAPPER.readTree("""
                        {"summary":"조용한 밤","conditions":[{"metric":"005930","op":"BELOW","level":50000.0,"then":"매도 검토"},
                                                          {"metric":"kospiForeignNet5","op":"BELOW","level":0.0,"then":"매수 보류"}]}"""),
                null, null, List.of(), true, 900L, 0, n.packetText());
        JsonNode night = PacketBuilder.readSent(n.packetText(), MAPPER);
        java.util.function.BiFunction<List<com.macrodash.store.PaperStore.Order>, List<Object>, JsonNode> build = (pending, items) -> {
            KrCheckpointPacket.Inputs in = new KrCheckpointPacket.Inputs(base.checkpoint(), base.asOf(), quiet, base.state(), base.positions(),
                    pending, base.watch(), base.quotes(), base.frameworkVersion(), base.settingsVersion(), base.calendar(), base.assembledAt(),
                    base.free(), false, false);
            java.util.Map<String, Object> events = new java.util.LinkedHashMap<>();
            events.put("source", "news_headline");
            events.put("items", items);
            return KrCheckpointPacket.build(in, MAPPER, new Continuity.Intraday(java.util.Map.of(), events, java.util.Map.of())
                    .withValues(IntradayValues.KrCards.NONE)).body();
        };
        assertThat(IntradaySkip.judge(build.apply(base.pending(), List.of()), night, true).blocker()).as("13:30 지정 시각 매수 대기")
                .isEqualTo(IntradaySkip.PENDING_AHEAD);
        assertThat(IntradaySkip.judge(build.apply(List.of(), List.of(java.util.Map.of("title", "반도체 수출 증가"))), night, true).blocker())
                .isEqualTo(IntradaySkip.EVENTS);
        IntradaySkip.Verdict verdict = IntradaySkip.judge(build.apply(List.of(), List.of()), night, true);
        assertThat(verdict.skip()).isTrue();
        assertThat(verdict.conditions()).isEqualTo(2);
        assertThat(verdict.fromDecision()).as("수급은 결정 때 값").isEqualTo(1);
    }

    @Test
    @DisplayName("들 자리 — 고정·보장 행(GUARANTEE)·수동 아님·사건 없음만, 건너뛴 행은 사유 머리로 가림, 스위치는 값 채우기가 들 때만")
    void appliesSkippedAndSwitch() {
        LocalDate e = LocalDate.of(2026, 12, 2);
        IntradayPlan guarantee = IntradayPlan.planned("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L, null,
                IntradayPlan.ORIGIN_GUARANTEE, null);
        assertThat(IntradaySkip.applies(guarantee)).isTrue();
        assertThat(IntradaySkip.applies(IntradayPlan.planned("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L,
                null, IntradayPlan.ORIGIN_GUARANTEE, MAPPER.readTree("{\"events\":[{}]}")))).as("사건이 붙은 보장 행").isFalse();
        assertThat(IntradaySkip.applies(IntradayPlan.planned("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L,
                null, IntradayPlan.ORIGIN_EVENT, null))).isFalse();
        assertThat(IntradaySkip.applies(IntradayPlan.planned("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", true, 1L,
                null))).as("운영자 당김").isFalse();
        assertThat(IntradaySkip.applies(IntradayPlan.planned("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L,
                null))).as("결정의 예약").isFalse();

        IntradayPlan skipped = new IntradayPlan("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L, null, null,
                PaperBooks.CHECKPOINT_SKIPPED, IntradaySkip.REASON + " — 조건 0개", null, null, null, null, IntradayPlan.ORIGIN_GUARANTEE, null);
        assertThat(IntradaySkip.skipped(skipped)).isTrue();
        IntradayPlan other = new IntradayPlan("claude", e, 1, LocalTime.of(10, 30), "MINUTE", List.of(), "q", "ft-1", false, 1L, null, null,
                PaperBooks.CHECKPOINT_SKIPPED, "BOOK_NOT_ACTIVE", null, null, null, null, IntradayPlan.ORIGIN_GUARANTEE, null);
        assertThat(IntradaySkip.skipped(other)).isFalse();

        ObjectNode body = MAPPER.createObjectNode().put("continuity", true).put("intradaySkipUnchanged", true);
        assertThat(IntradaySkip.on(body, false)).as("값 채우기 꺼짐").isFalse();
        body.put("intradayValues", true);
        assertThat(IntradaySkip.on(body, false)).isTrue();
        assertThat(IntradaySkip.on(body, true)).as("한국 키 없음").isFalse();
    }
}
