package com.macrodash.analytics;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 스탑 뒤 되돌릴 몫의 계산(계획 docs/specs/2026-12-24-stop-reentry-plan.md §3) — 손절로 줄어든 비중을 언제 얼마나 되돌릴 수 있는지를 장부의 숫자로
 * 셉니다. 여섯 값을 이 순서로 냅니다.
 *
 * <ol>
 *   <li><b>위험 비중</b> = 현금성을 뺀 보유 평가액 ÷ 순자산(투자 성향 글과 같은 정의).</li>
 *   <li><b>기준 비중</b> = 부르는 쪽이 줍니다(고른 투자 성향 범위의 아래 끝).</li>
 *   <li><b>차이</b> = 기준 비중 − 위험 비중(0보다 작으면 0).</li>
 *   <li><b>스탑마다</b> 뺀 비중 = 매도 금액 ÷ 체결 전 거래일의 순자산, 지난 거래일, 재진입 금지 마지막 날({@link TrailingStop#lockoutUntil}).</li>
 *   <li><b>기다리는 몫</b> = 다음 세션에도 재진입 금지 기간 안인 스탑이 뺀 비중의 합({@link TrailingStop#lockedOut} — 장부·검증기와 같은 함수).</li>
 *   <li><b>지금 되돌릴 몫</b> = 차이 − 기다리는 몫(0보다 작으면 0).</li>
 * </ol>
 *
 * <p>5·6번은 시험해 본 식이 아니라 계획의 제안입니다(D-2). 이 클래스는 숫자만 셉니다 — 주문을 내거나 막지 않습니다.
 *
 * <p><b>모르는 값은 null과 이유입니다</b>({@link Result#missing}) — 0으로 채우면 '되돌릴 것이 없음'과 '모름'이 섞입니다. 스탑이 없는 0과 체결 기록이
 * 빈 null도 나눕니다. 비중은 반올림하지 않은 값(%)입니다.
 */
public final class ReturnShare {

    private ReturnShare() {
    }

    /** {@link Result#missing}의 열쇠 — 값 이름 그대로. */
    public static final String RISK = "riskPct";
    public static final String GAP = "gapPct";
    public static final String WAITING = "waitingPct";
    public static final String RETURN_NOW = "returnNowPct";

    /** 보유 한 종목의 평가액과 현금성 여부. */
    public record Holding(double value, boolean cashLike) {
    }

    /** 스탑 매도 체결 한 건 — 종목, 체결한 거래일, 매도 금액. */
    public record Stop(String ticker, LocalDate filledOn, double amount) {
    }

    /**
     * @param asOf               기준 거래일(그 세션까지의 장부)
     * @param nav                지금 순자산. 장부가 없으면 null
     * @param holdings           지금 보유(없으면 빈 목록 — 위험 비중 0)
     * @param basePct            기준 비중(%)
     * @param stops              스탑 매도 체결 전부. null이면 체결 기록이 비어 셀 수 없음(스탑이 없는 것은 빈 목록)
     * @param navs               거래일 → 그날 순자산
     * @param lockoutTradingDays 재진입 금지 거래일 수
     */
    public record Input(LocalDate asOf, Double nav, List<Holding> holdings, double basePct, List<Stop> stops,
                        Map<LocalDate, Double> navs, int lockoutTradingDays) {
        public Input {
            Objects.requireNonNull(asOf, "기준 거래일이 없습니다");
            holdings = List.copyOf(holdings);
            stops = stops == null ? null : List.copyOf(stops);
            navs = Map.copyOf(navs);
        }
    }

    /**
     * 스탑 한 건이 뺀 비중.
     *
     * @param navDate            순자산을 본 날(체결일의 앞 거래일)
     * @param navBefore          그날 순자산. 그날 줄이 없거나 0 이하면 null
     * @param removedPct         뺀 비중(%) — {@code navBefore}가 null이면 null
     * @param elapsedTradingDays 체결일에서 기준 거래일까지 지난 거래일(체결일은 세지 않음)
     * @param lockedUntil        재진입 금지 마지막 날
     * @param waiting            다음 세션이 아직 금지 기간 안인가
     * @param reason             뺀 비중을 세지 못한 이유(셌으면 null)
     */
    public record StopShare(String ticker, LocalDate filledOn, double amount, LocalDate navDate, Double navBefore,
                            Double removedPct, int elapsedTradingDays, LocalDate lockedUntil, boolean waiting,
                            String reason) {
    }

    /**
     * @param nextSession 기준 거래일 다음 세션(이 값을 보는 결정의 주문이 체결될 날)
     * @param stops       스탑마다 한 줄(받은 순서). 체결 기록이 비었으면 빈 목록
     * @param missing     null인 값의 이름({@link #RISK}·{@link #GAP}·{@link #WAITING}·{@link #RETURN_NOW}) → 이유
     */
    public record Result(LocalDate nextSession, Double riskPct, double basePct, Double gapPct, List<StopShare> stops,
                         Double waitingPct, Double returnNowPct, Map<String, String> missing) {
    }

    /**
     * 여섯 값(클래스 설명).
     *
     * @param calendar 그 계좌 시장의 거래일 달력. 모르는 해에 닿으면 {@link CalendarUnavailableException}으로 멈춥니다(추측하지 않음)
     */
    public static Result of(TradingCalendar calendar, Input in) {
        Objects.requireNonNull(calendar, "거래일 달력이 없습니다");
        LocalDate nextSession = calendar.nextTradingDay(in.asOf());
        Map<String, String> missing = new LinkedHashMap<>();

        Double risk = null;
        Double gap = null;
        if (positive(in.nav())) {
            double held = 0;
            for (Holding h : in.holdings()) {
                held += h.cashLike() ? 0 : h.value();
            }
            risk = held / in.nav() * 100.0;
            gap = Math.max(0, in.basePct() - risk);
        } else {
            missing.put(RISK, "순자산을 알 수 없음");
            missing.put(GAP, "위험 비중을 알 수 없음");
        }

        List<StopShare> stops = new ArrayList<>();
        Double waiting = null;
        if (in.stops() == null) {
            missing.put(WAITING, "체결 기록이 비어 있음");
        } else {
            double sum = 0;
            List<String> unknown = new ArrayList<>();
            for (Stop s : in.stops()) {
                StopShare share = share(calendar, in, nextSession, s);
                stops.add(share);
                if (share.waiting() && share.removedPct() == null) {
                    unknown.add(share.ticker() + " " + share.filledOn());
                } else if (share.waiting()) {
                    sum += share.removedPct();
                }
            }
            if (unknown.isEmpty()) {
                waiting = sum;
            } else {
                missing.put(WAITING, "기다리는 스탑이 뺀 비중을 알 수 없음(" + String.join(", ", unknown) + ")");
            }
        }

        Double now = null;
        if (gap == null || waiting == null) {
            missing.put(RETURN_NOW, gap == null ? "차이를 알 수 없음" : "기다리는 몫을 알 수 없음");
        } else {
            now = remaining(in.basePct(), risk, waiting);
        }
        return new Result(nextSession, risk, in.basePct(), gap, List.copyOf(stops), waiting, now, missing);
    }

    /**
     * 되돌릴 몫(3·6번의 식) — 기준 비중에서 위험 비중과 기다리는 몫을 뺀 값(0보다 작으면 0). 결정이 낸 주문을 반영한 뒤의 몫도 이 식으로 셉니다.
     */
    public static double remaining(double basePct, double riskPct, double waitingPct) {
        return Math.max(0, Math.max(0, basePct - riskPct) - waitingPct);
    }

    private static StopShare share(TradingCalendar calendar, Input in, LocalDate nextSession, Stop s) {
        LocalDate navDate = calendar.previousTradingDay(s.filledOn());
        Double row = in.navs().get(navDate);
        Double navBefore = positive(row) ? row : null;
        LocalDate until = TrailingStop.lockoutUntil(calendar, s.filledOn(), in.lockoutTradingDays());
        return new StopShare(s.ticker(), s.filledOn(), s.amount(), navDate, navBefore,
                navBefore == null ? null : s.amount() / navBefore * 100.0,
                calendar.tradingDaysBetween(s.filledOn(), in.asOf()), until, TrailingStop.lockedOut(until, nextSession),
                navBefore == null ? navDate + " 순자산 " + (row == null ? "줄 없음" : "0 이하") : null);
    }

    private static boolean positive(Double value) {
        return value != null && Double.isFinite(value) && value > 0;
    }
}
