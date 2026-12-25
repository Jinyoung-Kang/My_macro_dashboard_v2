package com.macrodash.feature.paper;

import com.macrodash.analytics.ReturnShare;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.OrderFill;
import com.macrodash.store.PaperStore.Position;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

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
 * 손절 뒤 다시 들어오는 길(계획 docs/specs/2026-12-24-stop-reentry-plan.md) — 두 시장의 Claude 계좌2가 스탑으로 줄어든 비중을 되돌릴 때 볼 값을 코드가
 * 장부에서 셉니다(식은 {@link ReturnShare}). 스위치는 미국 {@value #US_KEY}·한국 {@value #KR_KEY}, 값은 세 단계입니다.
 *
 * <ul>
 *   <li>{@link Mode#OFF}(기본): 세지 않습니다.</li>
 *   <li>{@link Mode#SHADOW}: 정기·수동 결정마다 센 값을 결정 기록의 응답 JSON({@value #KEY})에만 남깁니다. 보내는 글(시스템 프롬프트·응답 스키마·패킷)은
 *       OFF와 바이트까지 같습니다.</li>
 *   <li>{@link Mode#ON}: 값만 있고 동작은 아직 없습니다 — 저장돼 있어도 OFF와 같습니다(SHADOW처럼 기록하지도 않음). 센 값을 패킷과 고정 문단에 싣는
 *       판은 계획의 단계 2입니다.</li>
 * </ul>
 *
 * <p>자유 시점 판과 판단 이어받기를 켠 계좌2에만 듭니다({@link #modeFor}). 앞 스위치 없이 켠 값은 무시합니다(ADR 0051·0056과 같은 모양). 계좌1에는 고른
 * 투자 성향이 없어 기준 비중도 없습니다(계획 D-4).
 *
 * <p>센 값은 주문을 내거나 막지 않습니다. 세다 실패해도 결정은 그대로 진행하고 기록에 이유를 남깁니다({@link #record}).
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
    /** 결정 기록 응답 JSON의 키 — SHADOW로 센 결정에만 있습니다. */
    static final String KEY = "returnPath";

    /**
     * 투자 성향 → 기준 비중(%) — 성향 글({@link ClaudePrompts#CLAUDE2_RISK_PROFILE_LINES})이 적은 위험자산 비중 범위의 아래 끝(계획 D-3). 글의 범위를
     * 고치면 이 표도 함께 고칩니다(대조 시험이 막음).
     */
    static final Map<String, Integer> BASE_PCT = Map.of("공격투자형", 80, "적극투자형", 60, "위험중립형", 40, "안정추구형", 20);

    /** 기록에 싣는 스탑 줄 — 최근 이 거래일 안, 이 수까지(새것부터). 합계는 모든 스탑으로 셉니다. */
    static final int ROW_TRADING_DAYS = 40;
    static final int MAX_ROWS = 12;
    private static final int FAILURE_CHARS = 200;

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
     * 그 결정이 남길 기록 — SHADOW인 정기·수동 결정만, 그 밖(OFF·ON·출발 결정)은 null(기록에 칸이 없음). 장부 읽기나 계산이 실패하면 예외를 던지지 않고
     * 이유({@code failed})만 실은 기록을 돌려줍니다 — 결정은 이 값과 상관없이 진행합니다.
     *
     * @param kind 결정 종류 — 출발 결정(INITIAL)에는 되돌릴 비중이 없습니다
     */
    static Map<String, Object> record(PaperStore store, TradingCalendar calendar, String book, boolean freeTiming, JsonNode settingsBody,
                                      PaperSettings paper, LocalDate asOf, String kind, Ledger ledger) {
        if (RuleBookService.INITIAL.equals(kind) || modeFor(book, freeTiming, settingsBody) != Mode.SHADOW) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", Mode.SHADOW.name());
        try {
            out.putAll(counted(store, calendar, book, settingsBody, paper, asOf, ledger));
        } catch (RuntimeException e) {
            log.warn("Claude {} 되돌릴 몫 계산 실패 — 기록에 이유만 남깁니다(결정은 그대로): {}", book, e.toString());
            out.put("failed", Continuity.clip(e.toString(), FAILURE_CHARS));
        }
        return out;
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
