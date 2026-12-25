package com.macrodash.feature.paper;

import com.macrodash.analytics.ReturnShare;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.OrderFill;
import com.macrodash.store.PaperStore.Position;
import com.macrodash.support.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 손절 뒤 다시 들어오는 길(ADR 0063, 계획 docs/specs/2026-12-24-stop-reentry-plan.md) — 두 시장의 Claude 계좌2가 스탑으로 줄어든 비중을 되돌릴 때 볼 값을 코드가
 * 장부에서 셉니다(식은 {@link ReturnShare}). 스위치는 미국 {@value #US_KEY}·한국 {@value #KR_KEY}, 값은 세 단계입니다.
 *
 * <ul>
 *   <li>{@link Mode#OFF}(기본): 세지 않습니다.</li>
 *   <li>{@link Mode#SHADOW}: 정기·수동 결정마다 센 값을 결정 기록의 응답 JSON({@value #KEY})에만 남깁니다. 보내는 글(시스템 프롬프트·응답 스키마·패킷)은
 *       OFF와 바이트까지 같습니다.</li>
 *   <li>{@link Mode#ON}: 정기·수동 결정이 센 값을 패킷({@value #SECTION}, 머리 {@code 1_basis.returnPath} = {@value #VERSION})으로 받고, 고정 문단 한 절
 *       ({@link ClaudePrompts#RETURN_PATH_SECTION})과 이유 칸({@value #REASON_KEY})이 있는 응답 스키마로 부릅니다. 기록에는 주문을 반영한 뒤의 값도
 *       남깁니다({@link #putAfter}).</li>
 * </ul>
 *
 * <p>ON인지는 패킷을 만들 때 한 번만 정하고, 그 뒤(시스템 프롬프트·응답 스키마·숫자 대조·재전송)는 모두 <b>보낸 패킷의 머리</b>를 봅니다
 * ({@link #inPacket}) — 세 가지가 어긋나는 결정이 생기지 않게. 출발 결정과 장중 판단의 패킷에는 그 표시가 없습니다.
 *
 * <p>자유 시점 판과 판단 이어받기를 켠 계좌2에만 듭니다({@link #modeFor}). 앞 스위치 없이 켠 값은 무시합니다(ADR 0051·0056과 같은 모양). 계좌1에는 고른
 * 투자 성향이 없어 기준 비중도 없습니다(계획 D-4).
 *
 * <p>센 값은 주문을 내거나 막지 않습니다. 이유 칸이 비어도 결정을 버리거나 주문을 거절하지 않고 기록에 표시만 합니다. 세다 실패해도 결정은 그대로
 * 진행합니다 — 기록에 이유를 남기고({@link #record}), 켠 판의 패킷은 값이 모두 null인 섹션을 싣습니다({@link #section}).
 *
 * <p>한계: 이미 걸렸지만 아직 체결되지 않은 STOP 주문의 종목은 보유로 셉니다(체결 기록에서 세므로). 한국 스탑 체결의 금액은 체결 행의 값이라 뒤에 온
 * 확정 조정({@code KrConfirmations})을 반영하지 않습니다. 금지 거래일 수는 지금 설정값이라, 스탑 뒤에 그 설정을 바꿨으면 장부의 재진입 금지 날과 다를 수
 * 있습니다.
 */
final class ReturnPath {

    private static final Logger log = LoggerFactory.getLogger(ReturnPath.class);

    private ReturnPath() {
    }

    /** 스위치의 값. */
    enum Mode {
        OFF, SHADOW, ON;

        static final List<String> OPTIONS = Arrays.stream(values()).map(Enum::name).toList();
        static final Mode DEFAULT = OFF;
    }

    static final String US_KEY = "claude2.returnPath";
    static final String KR_KEY = "kr.claude2.returnPath";
    /** 결정 기록 응답 JSON의 키 — SHADOW·ON으로 센 결정에만 있습니다({@code mode}로 가림). 켠 판의 패킷 머리({@code 1_basis})의 키도 같은 이름입니다. */
    static final String KEY = "returnPath";
    /** 켠 판의 결정 패킷 섹션(10_recentDecisions·10b_carried·10c_review 다음). */
    static final String SECTION = "10d_return";
    /** 패킷 머리 {@code 1_basis.returnPath}의 값 — 섹션 모양의 판. */
    static final int VERSION = 1;
    /** 켠 판의 응답 칸 — 주문 뒤에도 되돌릴 몫이 {@value #REASON_OVER_PCT}%p 넘게 남는 까닭. */
    static final String REASON_KEY = "returnReason";
    /** 이 값(%p)을 넘게 남으면 이유를 적습니다 — 이어받기 절이 두 노출의 차이를 적게 하는 문턱과 같은 값(고정 문단의 글자와 같아야 함 — 시험이 대조). */
    static final double REASON_OVER_PCT = 5;

    /** 켠 판의 미국 결정 응답 스키마 — 이어받기 판에 이유 칸 하나를 더한 것. */
    static final String US_SCHEMA_RESOURCE = "paper/us-decision-ft3-return.schema.json";
    /** 켠 판의 한국 결정 응답 스키마 — 이어받기 판에 이유 칸 하나를 더한 것. */
    static final String KR_SCHEMA_RESOURCE = "paper/kr-decision-ft3-return.schema.json";
    /** 규칙 인용(ADR 0057)도 켠 한국 결정의 응답 스키마 — 인용 판에 이유 칸 하나를 더한 것. */
    static final String KR_FRAME_REFS_SCHEMA_RESOURCE = "paper/kr-decision-ft4-return.schema.json";

    /**
     * 투자 성향 → 기준 비중(%) — 성향 글({@link ClaudePrompts#CLAUDE2_RISK_PROFILE_LINES})이 적은 위험자산 비중 범위의 아래 끝(계획 D-3). 글의 범위를
     * 고치면 이 표도 함께 고칩니다(대조 시험이 막음).
     */
    static final Map<String, Integer> BASE_PCT = Map.of("공격투자형", 80, "적극투자형", 60, "위험중립형", 40, "안정추구형", 20);

    /** 기록에 싣는 스탑 줄 — 최근 이 거래일 안, 이 수까지(새것부터). 합계는 모든 스탑으로 셉니다. */
    static final int ROW_TRADING_DAYS = 40;
    static final int MAX_ROWS = 12;
    private static final int FAILURE_CHARS = 200;

    /** 섹션이 싣는 값(기록과 같은 이름) — 기록의 나머지(기준일·순자산·성향)는 패킷의 다른 자리에 이미 있습니다. */
    private static final List<String> SECTION_FIELDS = List.of(ReturnShare.RISK, "basePct", ReturnShare.GAP, ReturnShare.WAITING,
            ReturnShare.RETURN_NOW);
    /** 섹션의 스탑 줄이 싣는 칸 — 손으로 다시 셀 때 쓰는 금액·순자산은 기록에만 있습니다. */
    private static final List<String> STOP_FIELDS = List.of("ticker", "filledOn", "removedPct", "elapsedTradingDays", "lockedUntil", "waiting",
            "reason");
    static final String NOTE = "코드가 장부로 센 값(비중은 순자산 대비 %, 몫은 %p). riskPct = 위험 비중(현금성을 뺀 보유 평가액 ÷ 순자산), basePct = 기준 비중"
            + "(이 계좌 투자 성향 범위의 아래 끝), gapPct = 차이(basePct − riskPct, 0보다 작으면 0), waitingPct = 기다리는 몫(다음 세션에도 재진입 금지 "
            + "기간 안인 스탑이 뺀 비중의 합), returnNowPct = 지금 되돌릴 몫(gapPct − waitingPct, 0보다 작으면 0). stops = 최근 " + ROW_TRADING_DAYS
            + "거래일의 스탑 " + MAX_ROWS + "줄까지(새것부터, 합계와 stopCount는 모든 스탑으로 셈): removedPct = 매도 금액 ÷ 체결 전 거래일 순자산, "
            + "elapsedTradingDays = 체결일에서 기준 거래일까지 지난 거래일, lockedUntil = 재진입 금지 마지막 날, waiting = 기다리는 몫에 들었는지. "
            + "null은 세지 못한 값이고 까닭은 missing에 있다";
    /** 계산이 실패한 결정의 섹션이 값마다 적는 까닭 — 예외 글은 기록에만 남기고 패킷에 싣지 않습니다. */
    static final String FAILED_REASON = "코드가 이번 결정에서 세지 못함";

    // ------------------------------------------------------------------ 설정 읽기
    /** 그 시장의 키. */
    static String key(boolean korea) {
        return korea ? KR_KEY : US_KEY;
    }

    /**
     * 그 계좌의 결정이 어느 판인가 — 두 시장의 계좌2이고, 자유 시점 판이고, 그 시장의 판단 이어받기를 켰을 때만 설정값이고 그 밖은 모두 OFF입니다.
     * 키가 없거나 세 값 밖이어도 OFF입니다(이 키가 생기기 전 설정 행 — 배포만으로는 바뀌지 않음).
     *
     * @param book       계좌 코드
     * @param freeTiming 그 결정이 자유 시점 판인가
     */
    static Mode modeFor(String book, boolean freeTiming, JsonNode settingsBody) {
        boolean korea = PaperBooks.KR_CLAUDE2.equals(book);
        if (!korea && !PaperBooks.CLAUDE2.equals(book) || !freeTiming || !Continuity.on(settingsBody, korea)) {
            return Mode.OFF;
        }
        JsonNode value = PaperSettingsService.valueAt(settingsBody, key(korea));
        if (value != null && value.isString()) {
            for (Mode mode : Mode.values()) {
                if (mode.name().equals(value.asString())) {
                    return mode;
                }
            }
        }
        return Mode.DEFAULT;
    }

    // ------------------------------------------------------------------ 기록
    /** 패킷이 그린 장부 — 센 값이 9_portfolio와 같은 보유·순자산을 보게 합니다. {@code nav}는 장부가 없으면 null. */
    record Ledger(Double nav, List<Position> positions) {
    }

    /**
     * 그 결정이 남길 기록 — SHADOW·ON인 정기·수동 결정만, 그 밖(OFF·출발 결정)은 null(기록에 칸이 없음). 장부 읽기나 계산이 실패하면 예외를 던지지 않고
     * 이유({@code failed})만 실은 기록을 돌려줍니다 — 결정은 이 값과 상관없이 진행합니다. ON이면 패킷의 섹션도 이 기록에서 만듭니다({@link #section}) —
     * 모델이 본 값과 기록이 갈리지 않게.
     *
     * @param kind 결정 종류 — 출발 결정(INITIAL)에는 되돌릴 비중이 없습니다
     */
    static Map<String, Object> record(PaperStore store, TradingCalendar calendar, String book, boolean freeTiming, JsonNode settingsBody,
                                      PaperSettings paper, LocalDate asOf, String kind, Ledger ledger) {
        Mode mode = modeFor(book, freeTiming, settingsBody);
        if (RuleBookService.INITIAL.equals(kind) || mode == Mode.OFF) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode.name());
        try {
            out.putAll(counted(store, calendar, book, settingsBody, paper, asOf, ledger));
        } catch (RuntimeException e) {
            log.warn("Claude {} 되돌릴 몫 계산 실패 — 기록에 이유만 남깁니다(결정은 그대로): {}", book, e.toString());
            out.put("failed", Continuity.clip(e.toString(), FAILURE_CHARS));
        }
        return out;
    }

    /** 켠 판으로 남긴 기록인가(SHADOW 기록과 기록 없음은 거짓) — 패킷·주간 복기·화면이 이것으로 가립니다. */
    static boolean on(JsonNode record) {
        return Mode.ON.name().equals(Json.asText(record, "mode"));
    }

    // ------------------------------------------------------------------ 켠 판의 패킷
    /**
     * 켠 판의 패킷 섹션 {@value #SECTION} — 그 결정의 기록에서 만듭니다. 켠 판이 아니면(기록이 null이거나 SHADOW) null이고 패킷에 아무것도 싣지
     * 않습니다. 계산이 실패했으면 값이 모두 null이고 까닭이 고정된 글({@link #FAILED_REASON})인 섹션입니다 — 고정 문단과 스키마는 이미 켠 판이라
     * 섹션을 빼지 않습니다.
     */
    static Map<String, Object> section(Map<String, Object> record) {
        if (record == null || !Mode.ON.name().equals(record.get("mode"))) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("note", NOTE);
        SECTION_FIELDS.forEach(field -> out.put(field, record.get(field)));
        if (record.containsKey("failed")) {
            Map<String, Object> missing = new LinkedHashMap<>();
            SECTION_FIELDS.forEach(field -> missing.put(field, FAILED_REASON));
            out.put("missing", missing);
        } else {
            out.put("missing", record.get("missing"));
        }
        out.put("lockoutTradingDays", record.get("lockoutTradingDays"));
        out.put("stopCount", record.get("stopCount"));
        List<Map<String, Object>> stops = new ArrayList<>();
        if (record.get("stops") instanceof List<?> rows) {
            for (Object row : rows) {
                Map<String, Object> shown = new LinkedHashMap<>();
                STOP_FIELDS.forEach(field -> shown.put(field, ((Map<?, ?>) row).get(field)));
                stops.add(shown);
            }
        }
        out.put("stops", stops);
        return out;
    }

    /** 그 패킷이 켠 판인가 — 머리 {@code 1_basis.returnPath}가 있음. 시스템 프롬프트·응답 스키마·숫자 대조가 이것 하나로 정해집니다. */
    static boolean inPacket(JsonNode packetBody) {
        JsonNode version = Json.child(Json.child(packetBody, PacketBuilder.BASIS), KEY);
        return version != null && version.isNumber();
    }

    // ------------------------------------------------------------------ 켠 판의 결정 기록
    /**
     * 켠 판 결정의 기록에 주문을 반영한 뒤의 값을 더합니다 — {@code riskAfterPct}(통과한 주문을 반영한 위험 비중), {@code remainingPct}(그래도 남는
     * 되돌릴 몫), {@code reasonMissing}(남은 몫이 {@value #REASON_OVER_PCT}%p를 넘는데 이유 칸이 비었는지). 남은 몫을 셀 수 없으면 뒤의 둘은 null입니다
     * (이유가 있어야 했는지 모름). 결정의 판정·주문·어긋남 표시는 이 값을 읽지 않습니다. SHADOW 기록과 기록 없음은 그대로 둡니다.
     *
     * @param response     결정 기록(검증된 응답 + 기록 칸)
     * @param riskAfterPct 통과한 주문을 반영한 위험 비중(현금성 제외, %)
     */
    static void putAfter(ObjectNode response, double riskAfterPct) {
        if (!(response.get(KEY) instanceof ObjectNode record) || !on(record)) {
            return;
        }
        Double base = Json.asDouble(record, "basePct");
        Double waiting = Json.asDouble(record, ReturnShare.WAITING);
        Double remaining = base == null || waiting == null ? null
                : PaperQueryService.round2(ReturnShare.remaining(base, riskAfterPct, waiting));
        String reason = Json.asText(response, REASON_KEY);
        record.put("riskAfterPct", PaperQueryService.round2(riskAfterPct));
        record.put("remainingPct", remaining);
        record.put("reasonMissing", remaining == null ? null : (Boolean) (remaining > REASON_OVER_PCT && (reason == null || reason.isBlank())));
    }

    /** 장부를 읽어 센 값 — 손으로 다시 셀 수 있게 결과와 재료(순자산·기준일·스탑마다의 금액과 순자산)를 함께 싣습니다. */
    private static Map<String, Object> counted(PaperStore store, TradingCalendar calendar, String book, JsonNode settingsBody,
                                               PaperSettings paper, LocalDate asOf, Ledger ledger) {
        String profile = PaperBooks.KR_CLAUDE2.equals(book) ? Claude2Settings.krRiskProfile(settingsBody)
                : Claude2Settings.from(settingsBody).riskProfile();
        List<ReturnShare.Holding> holdings = new ArrayList<>();
        for (Position p : ledger.positions()) {
            // 9_portfolio와 같은 가격(마지막 관측 가격, 없으면 평단).
            holdings.add(new ReturnShare.Holding(p.qty() * (p.lastPrice() != null ? p.lastPrice() : p.avgCost()),
                    paper.cashLike(p.ticker())));
        }
        List<OrderFill> fills = store.fillsWithOrders(book);
        List<ReturnShare.Stop> stops = fills.isEmpty() ? null : fills.stream()
                .filter(f -> PaperBooks.SOURCE_STOP.equals(f.order().source()) && PaperBooks.SELL.equals(f.fill().side()))
                .map(f -> new ReturnShare.Stop(f.fill().ticker(), f.fill().observationDate(), f.fill().gross())).toList();
        Map<LocalDate, Double> navs = new HashMap<>();
        for (NavRow row : store.navSeries(book)) {
            navs.put(row.tradingDate(), row.nav());
        }
        ReturnShare.Result r = ReturnShare.of(calendar, new ReturnShare.Input(asOf, ledger.nav(), holdings,
                Optional.ofNullable(BASE_PCT.get(profile)).orElseThrow(() -> new IllegalStateException("기준 비중이 없는 성향: " + profile)),
                stops, navs, paper.lockoutTradingDays()));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asOf", asOf.toString());
        out.put("nextSession", r.nextSession().toString());
        out.put("nav", PacketBuilder.decimal(ledger.nav(), 2));
        out.put("riskProfile", profile);
        out.put("riskPct", PacketBuilder.decimal(r.riskPct(), 2));
        out.put("basePct", PacketBuilder.decimal(r.basePct(), 2));
        out.put("gapPct", PacketBuilder.decimal(r.gapPct(), 2));
        out.put("waitingPct", PacketBuilder.decimal(r.waitingPct(), 2));
        out.put("returnNowPct", PacketBuilder.decimal(r.returnNowPct(), 2));
        out.put("missing", r.missing());
        out.put("lockoutTradingDays", paper.lockoutTradingDays());
        out.put("stopCount", stops == null ? null : stops.size());
        out.put("stops", rows(r.stops()));
        return out;
    }

    private static List<Map<String, Object>> rows(List<ReturnShare.StopShare> stops) {
        return stops.stream().filter(s -> s.elapsedTradingDays() <= ROW_TRADING_DAYS)
                .sorted(Comparator.comparing(ReturnShare.StopShare::filledOn).reversed().thenComparing(ReturnShare.StopShare::ticker))
                .limit(MAX_ROWS).map(s -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("ticker", s.ticker());
                    row.put("filledOn", s.filledOn().toString());
                    row.put("amount", PacketBuilder.decimal(s.amount(), 2));
                    row.put("navDate", s.navDate().toString());
                    row.put("navBefore", PacketBuilder.decimal(s.navBefore(), 2));
                    row.put("removedPct", PacketBuilder.decimal(s.removedPct(), 2));
                    row.put("elapsedTradingDays", s.elapsedTradingDays());
                    row.put("lockedUntil", s.lockedUntil().toString());
                    row.put("waiting", s.waiting());
                    row.put("reason", s.reason());
                    return row;
                }).toList();
    }
}
