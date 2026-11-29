package com.macrodash.feature.paper;

import com.macrodash.analytics.CarriedConditions;
import com.macrodash.store.PaperStore.IntradayPlan;
import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 달라진 것이 없으면 장중 판단을 부르지 않기(ADR 0056 결정 B — 스위치 {@value #US_KEY}·{@value #KR_KEY}, 기본 꺼짐). <b>앞선 사용자 결정 둘을 고칩니다</b> —
 * '세션당 최소 1회'(2026-11-06, ADR 0031)와 '고정 두 시각'(2026-11-13, ADR 0039): 켜면 그 두 약속이 '달라진 것이 있을 때만'으로 바뀝니다.
 *
 * <p><b>들 자리</b>: 장중 값 채우기({@link IntradayValues})를 켠 계좌의 고정 시각·보장 호출(계획 행 출처 {@value IntradayPlan#ORIGIN_GUARANTEE}, 수동 아님,
 * 사건이 붙지 않음 — {@link #applies}). 사건 행·사건이 붙은 행·운영자 당김·판단이 예약한 행은 늘 부릅니다.
 *
 * <p><b>건너뛰는 조건</b>({@link #judge} — 하나라도 어긋나면 부름, 판정은 그 판단에 보낼 패킷 바로 그것에서): ① 그 세션 결정의 조건과 보유 종목 조건 가운데
 * 장중 값({@value IntradayValues#INTRADAY})으로 매긴 것의 상태가 그 세션 결정 패킷의 값으로 매긴 상태와 같음(결정 때 값으로 매긴 것은 정의상 같음 — 결정 패킷에서
 * 그 이름의 값을 찾지 못하면 모름으로 보고 부름) ② 평가 불가인 조건이 없음 ③ 기준 시각이 아직 오지 않은 대기 주문이 없음 ④ 그 결정 뒤의 사건 뉴스
 * ({@code 3d_events.items})가 빈 목록(섹션이 없으면 — 뉴스 꺼짐·읽기 실패 — 모름으로 보고 부름) ⑤ 하루 상한 — 결정 D-3(사용자 기본값 2026-11-30)으로
 * 하루 전부를 건너뛸 수 있음(고정·보장 행 수 말고는 따로 세지 않음).
 *
 * <p><b>기록</b>: 건너뛴 행은 상태 SKIPPED·사유 {@value #REASON}로 시작하는 글(조건 수·상태 요약). 모델을 부르지 않으므로 결정 행은 없고 호출 번호도 쓰지
 * 않습니다. 보장 규칙은 이 행을 부른 판단과 같이 셉니다({@link IntradayScheduler#guaranteeTime} — 같은 세션에 보장 행을 다시 넣지 않음). 스위치를 끄면 다음
 * 세션부터 지금 그대로입니다.
 */
final class IntradaySkip {

    static final String US_KEY = "intradaySkipUnchanged";
    static final String KR_KEY = "kr.intradaySkipUnchanged";
    static final boolean DEFAULT = false;
    /** 건너뛴 계획 행의 사유 머리. */
    static final String REASON = "NO_CHANGE";

    /** 부르는 까닭(판정이 어긋난 첫 조건). */
    static final String CHANGED = "CHANGED";
    static final String UNEVALUABLE = "UNEVALUABLE";
    static final String NO_DECISION_VALUE = "NO_DECISION_VALUE";
    static final String PENDING_AHEAD = "PENDING_AHEAD";
    static final String EVENTS = "EVENTS";
    static final String EVENTS_UNKNOWN = "EVENTS_UNKNOWN";
    static final String NO_VALUES = "NO_VALUES";
    /** 판정 중 예외 — 판정 오류가 호출을 막지 않게 부름. */
    static final String JUDGE_ERROR = "JUDGE_ERROR";

    private IntradaySkip() {
    }

    /** 그 시장의 스위치 — 장중 값 채우기가 들 때만 듭니다(키가 없거나 불리언이 아니면 꺼짐). */
    static boolean on(JsonNode settingsBody, boolean korea) {
        if (!IntradayValues.on(settingsBody, korea)) {
            return false;
        }
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, korea ? KR_KEY : US_KEY);
        return value != null && value.isBoolean() ? value.booleanValue() : DEFAULT;
    }

    /** 건너뛸 수 있는 행인가 — 고정·보장 행(수동 아님)이고 사건이 붙지 않음. */
    static boolean applies(IntradayPlan plan) {
        return plan != null && IntradayPlan.ORIGIN_GUARANTEE.equals(plan.origin()) && !plan.manual() && plan.trigger() == null;
    }

    /** 그 계획 행이 이 기능으로 건너뛴 행인가(보장 규칙이 부른 판단과 같이 셈). */
    static boolean skipped(IntradayPlan plan) {
        return plan != null && PaperBooks.CHECKPOINT_SKIPPED.equals(plan.status()) && plan.reason() != null
                && plan.reason().startsWith(REASON);
    }

    /**
     * 판정.
     *
     * @param blocker 부르는 까닭(건너뛸 수 있으면 null)
     */
    record Verdict(boolean skip, String blocker, int conditions, int met, int notMet, int fromDecision) {

        /** 건너뛴 행의 사유. */
        String reason() {
            return REASON + " — 조건 " + conditions + "개가 결정 때와 같음(충족 " + met + "·미충족 " + notMet + ", 결정 때 값 " + fromDecision
                    + "), 기준 시각 전 대기 주문 없음, 결정 뒤 사건 뉴스 없음";
        }

        /** 판정하지 못함(부름). */
        static Verdict failed() {
            return new Verdict(false, JUDGE_ERROR, 0, 0, 0, 0);
        }

        /** 작업 기록 한 줄. */
        String note() {
            return skip ? "건너뛸 수 있음(" + conditions + "개 그대로)" : "부름(" + blocker + ")";
        }
    }

    /**
     * 보낼 패킷({@code packet})과 그 세션 결정 패킷({@code decisionPacket})으로 판정합니다(클래스 설명 ①~④).
     *
     * @param korea 한국 패킷인가(보유 행 자리·종목 열 이름)
     */
    static Verdict judge(JsonNode packet, JsonNode decisionPacket, boolean korea) {
        JsonNode carried = Json.child(packet, Continuity.INTRADAY_CARRIED);
        if (carried == null || Json.child(carried, "values") == null) {
            return new Verdict(false, NO_VALUES, 0, 0, 0, 0);
        }
        List<JsonNode> rows = new ArrayList<>(Json.array(carried, "conditions"));
        JsonNode portfolio = Json.child(packet, "4_portfolio");
        JsonNode positions = korea ? Json.child(Json.child(portfolio, "ledger"), "positions") : Json.child(portfolio, "positions");
        if (positions != null && positions.isArray()) {
            for (JsonNode position : positions) {
                rows.addAll(Json.array(Json.child(position, "checks"), "conditions"));
            }
        }
        Map<String, Double> decided = CarriedConditions.index(decisionValues(decisionPacket, korea));
        int met = 0;
        int notMet = 0;
        int fromDecision = 0;
        for (JsonNode row : rows) {
            String status = Json.asText(row, "status");
            if (CarriedConditions.UNEVALUABLE.equals(status) || status == null) {
                return new Verdict(false, UNEVALUABLE, rows.size(), met, notMet, fromDecision);
            }
            if (IntradayValues.DECISION.equals(Json.asText(row, "valueFrom"))) {
                fromDecision++;
            } else {
                CarriedConditions.Evaluated then = CarriedConditions.evaluate(new CarriedConditions.Condition(Json.asText(row, "metric"),
                        Json.asText(row, "op"), Json.asDouble(row, "level"), null), decided);
                if (CarriedConditions.UNEVALUABLE.equals(then.status())) {
                    return new Verdict(false, NO_DECISION_VALUE, rows.size(), met, notMet, fromDecision);
                }
                if (!then.status().equals(status)) {
                    return new Verdict(false, CHANGED, rows.size(), met, notMet, fromDecision);
                }
            }
            if (CarriedConditions.MET.equals(status)) {
                met++;
            } else {
                notMet++;
            }
        }
        for (JsonNode pending : Json.array(portfolio, "pending")) {
            if (CheckpointPacket.PENDING_AHEAD.equals(Json.asText(pending, "state"))) {
                return new Verdict(false, PENDING_AHEAD, rows.size(), met, notMet, fromDecision);
            }
        }
        JsonNode events = Json.child(packet, Continuity.INTRADAY_EVENTS);
        JsonNode items = Json.child(events, "items");
        if (items == null || !items.isArray()) {
            return new Verdict(false, EVENTS_UNKNOWN, rows.size(), met, notMet, fromDecision);
        }
        if (!items.isEmpty()) {
            return new Verdict(false, EVENTS, rows.size(), met, notMet, fromDecision);
        }
        return new Verdict(true, null, rows.size(), met, notMet, fromDecision);
    }

    /** 그 세션 결정 패킷이 본 값 — 매크로 값과 {@code 8_prices} 종가. */
    static Map<String, Double> decisionValues(JsonNode decisionPacket, boolean korea) {
        Map<String, Double> out = new LinkedHashMap<>(korea ? Continuity.krMacro(Json.child(decisionPacket, "3_kr_macro"))
                : Continuity.usMacro(Json.child(decisionPacket, "2_macroCards"), Json.child(decisionPacket, "4_regime")));
        Continuity.table(Json.child(decisionPacket, "8_prices"), korea ? "code" : "ticker", "close").forEach(out::putIfAbsent);
        return out;
    }
}
