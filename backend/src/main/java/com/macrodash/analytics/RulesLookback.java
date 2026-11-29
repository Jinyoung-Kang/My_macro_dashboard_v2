package com.macrodash.analytics;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 한국 규칙 계좌 되돌아보기(ADR 0055) — 재선정 주기마다 남는 사실을 결정 기록·체결·수정 종가에서 셉니다. 순수 계산이고, <b>모의 매매의 입력이
 * 아닙니다</b>(결정 패킷·복기 입력·규칙 계산이 이 결과를 읽지 않음 — {@code ArchitectureRulesTest}). 가정 계산('다른 폭이었다면')은 하지 않습니다.
 *
 * <pre>
 *  주기 k = 선정 S(k)부터 다음 선정 S(k+1)의 전 거래일까지(마지막은 진행 중)
 *  청산·수급 반전 = S(k) &lt; e ≤ S(k+1)인 사건 — 재선정일의 '후보 밖' 매도와 그날 스탑은 끝나는 주기로
 *     e: 규칙 매도 = 그 결정의 거래일, 스탑 = 체결 봉 날짜, 수급 반전 = 그 결정의 거래일
 *  실현 손익 = 매도 체결가 / 진입가 − 1 (진입가 = 마지막으로 보유가 0이 된 뒤의 매수 체결가 수량 가중 평균, 비용 제외)
 *  그 뒤 사실 = 수정 종가끼리: 스탑 날 종가 → 5·10거래일 뒤 종가, S(k) 다음 거래일 종가 → 주기 끝 종가(목표 종목·금지뿐 종목·지수)
 * </pre>
 *
 * <p>값이 없으면 {@code null}입니다(그 날의 종가가 없음·기간이 아직 안 참·시작일과 끝날이 같음·진입 체결을 찾지 못함). 0으로 채우지 않습니다.
 * N거래일 뒤는 달력으로 날짜를 정하고 그 날짜의 종가가 있어야 합니다(저장된 N번째 행이 아님).
 */
public final class RulesLookback {

    /** 응답에 싣는 주기 수(최근부터). */
    public static final int MAX_CYCLES = 12;
    /** 스탑 뒤 사실의 거래일 수. */
    public static final int AFTER_SHORT = 5;
    public static final int AFTER_LONG = 10;
    /** 주문 출처 — 스탑. */
    public static final String SOURCE_STOP = "STOP";

    private RulesLookback() {
    }

    /** 청산 사유. 한 매도가 '후보 밖'과 '수급 반전'을 함께 가지면 수급 반전(재선정이 아니어도 그날 팔렸을 사유 — ADR 0055 결정 3). */
    public enum Exit {
        STOP, OUT_OF_CANDIDATES, FLOWS_REVERSAL, OTHER
    }

    /** 재진입 금지 종목 하나와 풀리는 날. */
    public record Locked(String code, LocalDate until) {
    }

    /**
     * 선정한 결정 하나(출발·재선정, 상태 OK). 칸이 없던 결정은 그 칸이 null입니다.
     *
     * @param targets  목표 종목 코드({@code selection.targets} — 이미 보유한 종목 포함)
     * @param lockOnly 빠진 사유가 '재진입 금지' 하나뿐인 구성원 코드
     */
    public record Selection(LocalDate date, String kind, Integer maxNames, Integer candidates, List<String> targets,
                            Double stockWeightPct, Map<String, Integer> exclusionCounts, List<Locked> lockedOut,
                            List<String> lockOnly) {

        public Selection {
            Objects.requireNonNull(date, "date");
            targets = targets == null ? null : List.copyOf(targets);
            exclusionCounts = exclusionCounts == null ? null : Map.copyOf(exclusionCounts);
            lockedOut = lockedOut == null ? null : List.copyOf(lockedOut);
            lockOnly = lockOnly == null ? null : List.copyOf(lockOnly);
        }
    }

    /**
     * 체결된 주식 주문 하나(153130·현금성 종목은 부르는 쪽이 뺌).
     *
     * @param exit       매도의 청산 사유({@link #exitOf}), 매수는 null
     * @param signalDate 매도가 주기에 들어가는 날 — 규칙 매도는 그 결정의 거래일, 스탑은 체결 봉 날짜. 매수는 체결 봉 날짜
     */
    public record Trade(long orderId, String code, boolean buy, Exit exit, LocalDate signalDate, LocalDate fillDate, int qty,
                        double price) {

        public Trade {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(fillDate, "fillDate");
            if (!buy) {
                Objects.requireNonNull(exit, "exit");
                Objects.requireNonNull(signalDate, "signalDate");
            }
        }
    }

    /** 보유 종목이 수급 반전 조건('20일 외국인·기관 둘 다 순매도')에 해당한 결정 하나. */
    public record ReversalDay(LocalDate date, String code) {
    }

    /**
     * 값 묶음의 요약.
     *
     * @param n  값이 있는 수
     * @param of 대상 수(값이 없는 것 포함)
     */
    public record Stat(int n, int of, Double mean, Double median) {

        static Stat of(List<Double> values, int of) {
            ForwardReturns.Summary summary = ForwardReturns.summarize(values);
            return new Stat(summary.count(), of, summary.mean(), summary.median());
        }
    }

    public record SelectionFacts(Integer maxNames, Integer candidates, Integer targets, Double stockWeightPct,
                                 Map<String, Integer> exclusionCounts) {
    }

    /** @param openSlots 빈 자리 = 한도 − 목표 종목 */
    public record LockoutFacts(Integer locked, Integer lockOnly, LocalDate firstRelease, LocalDate lastRelease, Integer openSlots) {
    }

    /** @param stopDays 스탑 날짜별 건수(날짜 순) */
    public record ExitFacts(int stop, int outOfCandidates, int flowsReversal, int other, Map<LocalDate, Integer> stopDays) {

        public int total() {
            return stop + outOfCandidates + flowsReversal + other;
        }
    }

    /** @param sold 그 가운데 그 결정의 수급 반전 매도가 체결된 수 */
    public record ReversalFacts(int days, int sold) {
    }

    /**
     * 그 뒤 사실(수정 종가끼리, %). {@code from}·{@code to}는 목표·금지뿐·지수 구간(S 다음 거래일 → 주기 끝), 진행 중이면 {@code to}가 null.
     */
    public record AfterFacts(Stat stoppedShort, Stat stoppedLong, LocalDate from, LocalDate to, Stat targets, Stat lockOnly,
                             Double index) {
    }

    public record StoppedRow(String code, LocalDate stopDay, Double realizedPct, Double afterShortPct, Double afterLongPct) {
    }

    public record LockOnlyRow(String code, LocalDate until, Double changePct) {
    }

    /**
     * 주기 하나.
     *
     * @param end      주기 끝(다음 선정의 전 거래일), 진행 중이면 null
     * @param realized 청산 사유별 실현 손익(%) — 사유가 있었던 것만
     */
    public record Cycle(LocalDate start, String kind, LocalDate end, boolean ongoing, SelectionFacts selection,
                        LockoutFacts lockout, ExitFacts exits, Map<Exit, Stat> realized, ReversalFacts reversal,
                        AfterFacts after, List<StoppedRow> stopped, List<LockOnlyRow> lockOnly) {
    }

    /**
     * 주문 출처와 매도 사유(열거 이름 — {@link KrRules.SellReason})로 청산 사유를 가릅니다.
     */
    public static Exit exitOf(String source, Collection<String> sellReasons) {
        if (SOURCE_STOP.equals(source)) {
            return Exit.STOP;
        }
        Collection<String> reasons = sellReasons == null ? List.of() : sellReasons;
        if (reasons.contains(KrRules.SellReason.FLOWS_BOTH_NEGATIVE.name())) {
            return Exit.FLOWS_REVERSAL;
        }
        if (reasons.contains(KrRules.SellReason.OUT_OF_CANDIDATES.name())) {
            return Exit.OUT_OF_CANDIDATES;
        }
        return Exit.OTHER;
    }

    /**
     * 주기별 요약, 최근 주기부터 {@value #MAX_CYCLES}개까지.
     *
     * @param selections 선정한 결정(날짜 순이 아니어도 됨 — 같은 날짜는 뒤의 것)
     * @param trades     체결된 주식 주문 전부(실현 손익의 진입가를 찾으려고 주기 밖 것도 받음)
     * @param reversals  수급 반전에 해당한 보유(종목·날)
     * @param closes     종목 코드 → 날짜 → 수정 종가
     * @param calendar   한국 거래일 달력
     * @param indexCode  지수 종목 코드(069500)
     */
    public static List<Cycle> cycles(List<Selection> selections, List<Trade> trades, List<ReversalDay> reversals,
                                     Map<String, ? extends Map<LocalDate, Double>> closes, TradingCalendar calendar,
                                     String indexCode) {
        Objects.requireNonNull(calendar, "calendar");
        TreeMap<LocalDate, Selection> byDate = new TreeMap<>();
        for (Selection selection : selections == null ? List.<Selection>of() : selections) {
            byDate.put(selection.date(), selection);
        }
        if (byDate.isEmpty()) {
            return List.of();
        }
        Map<String, ? extends Map<LocalDate, Double>> prices = closes == null ? Map.of() : closes;
        List<Trade> fills = trades == null ? List.of() : trades;
        Map<Long, Double> realized = realizedPct(fills);
        List<Trade> sells = fills.stream().filter(t -> !t.buy()).toList();
        List<ReversalDay> flags = reversals == null ? List.of() : reversals;

        List<Selection> ordered = new ArrayList<>(byDate.values());
        int first = Math.max(0, ordered.size() - MAX_CYCLES);
        List<Cycle> out = new ArrayList<>();
        for (int i = ordered.size() - 1; i >= first; i--) {
            Selection selection = ordered.get(i);
            LocalDate next = i + 1 < ordered.size() ? ordered.get(i + 1).date() : null;
            out.add(cycle(selection, next, sells, realized, flags, prices, calendar, indexCode));
        }
        return List.copyOf(out);
    }

    private static Cycle cycle(Selection selection, LocalDate next, List<Trade> sells, Map<Long, Double> realized,
                               List<ReversalDay> flags, Map<String, ? extends Map<LocalDate, Double>> prices,
                               TradingCalendar calendar, String indexCode) {
        LocalDate start = selection.date();
        boolean ongoing = next == null;
        LocalDate end = ongoing ? null : safe(() -> calendar.previousTradingDay(next));

        Integer targetCount = selection.targets() == null ? null : selection.targets().size();
        SelectionFacts selectionFacts = new SelectionFacts(selection.maxNames(), selection.candidates(), targetCount,
                selection.stockWeightPct(), selection.exclusionCounts() == null ? null : new TreeMap<>(selection.exclusionCounts()));

        LocalDate firstRelease = null;
        LocalDate lastRelease = null;
        Map<String, LocalDate> until = new HashMap<>();
        if (selection.lockedOut() != null) {
            for (Locked locked : selection.lockedOut()) {
                if (locked.until() != null) {
                    until.put(locked.code(), locked.until());
                    firstRelease = firstRelease == null || locked.until().isBefore(firstRelease) ? locked.until() : firstRelease;
                    lastRelease = lastRelease == null || locked.until().isAfter(lastRelease) ? locked.until() : lastRelease;
                }
            }
        }
        Integer openSlots = selection.maxNames() == null || targetCount == null ? null : selection.maxNames() - targetCount;
        LockoutFacts lockout = new LockoutFacts(selection.lockedOut() == null ? null : selection.lockedOut().size(),
                selection.lockOnly() == null ? null : selection.lockOnly().size(), firstRelease, lastRelease, openSlots);

        // 청산 — S < e ≤ 다음 S
        List<Trade> exits = sells.stream().filter(t -> within(t.signalDate(), start, next))
                .sorted(Comparator.comparing(Trade::signalDate).thenComparing(Trade::orderId)).toList();
        EnumMap<Exit, Integer> counts = new EnumMap<>(Exit.class);
        Map<LocalDate, Integer> stopDays = new TreeMap<>();
        Map<Exit, List<Double>> pnl = new EnumMap<>(Exit.class);
        for (Trade trade : exits) {
            counts.merge(trade.exit(), 1, Integer::sum);
            pnl.computeIfAbsent(trade.exit(), k -> new ArrayList<>()).add(realized.get(trade.orderId()));
            if (trade.exit() == Exit.STOP) {
                stopDays.merge(trade.signalDate(), 1, Integer::sum);
            }
        }
        ExitFacts exitFacts = new ExitFacts(counts.getOrDefault(Exit.STOP, 0), counts.getOrDefault(Exit.OUT_OF_CANDIDATES, 0),
                counts.getOrDefault(Exit.FLOWS_REVERSAL, 0), counts.getOrDefault(Exit.OTHER, 0), stopDays);
        Map<Exit, Stat> realizedByExit = new EnumMap<>(Exit.class);
        pnl.forEach((exit, values) -> realizedByExit.put(exit, Stat.of(values, values.size())));

        // 수급 반전 — 그 결정의 매도가 체결됐는지
        int reversalDays = 0;
        int reversalSold = 0;
        for (ReversalDay day : flags) {
            if (!within(day.date(), start, next)) {
                continue;
            }
            reversalDays++;
            boolean sold = exits.stream().anyMatch(t -> t.exit() == Exit.FLOWS_REVERSAL && t.code().equals(day.code())
                    && t.signalDate().equals(day.date()));
            reversalSold += sold ? 1 : 0;
        }

        // 그 뒤 사실
        List<StoppedRow> stopped = new ArrayList<>();
        List<Double> shortAfter = new ArrayList<>();
        List<Double> longAfter = new ArrayList<>();
        for (Trade trade : exits) {
            if (trade.exit() != Exit.STOP) {
                continue;
            }
            LocalDate day = trade.signalDate();
            Double base = close(prices, trade.code(), day);
            Double later5 = after(prices, calendar, trade.code(), day, AFTER_SHORT, base);
            Double later10 = after(prices, calendar, trade.code(), day, AFTER_LONG, base);
            shortAfter.add(later5);
            longAfter.add(later10);
            stopped.add(new StoppedRow(trade.code(), day, realized.get(trade.orderId()), later5, later10));
        }
        LocalDate from = safe(() -> calendar.nextTradingDay(start));
        LocalDate to = end;
        boolean window = from != null && to != null && to.isAfter(from);
        List<Double> targetChanges = new ArrayList<>();
        if (selection.targets() != null) {
            for (String code : selection.targets()) {
                targetChanges.add(window ? change(prices, code, from, to) : null);
            }
        }
        List<LockOnlyRow> lockOnlyRows = new ArrayList<>();
        List<Double> lockOnlyChanges = new ArrayList<>();
        if (selection.lockOnly() != null) {
            for (String code : selection.lockOnly()) {
                Double value = window ? change(prices, code, from, to) : null;
                lockOnlyChanges.add(value);
                lockOnlyRows.add(new LockOnlyRow(code, until.get(code), value));
            }
        }
        AfterFacts after = new AfterFacts(Stat.of(shortAfter, shortAfter.size()), Stat.of(longAfter, longAfter.size()), from, to,
                selection.targets() == null ? null : Stat.of(targetChanges, targetChanges.size()),
                selection.lockOnly() == null ? null : Stat.of(lockOnlyChanges, lockOnlyChanges.size()),
                window && indexCode != null ? change(prices, indexCode, from, to) : null);

        return new Cycle(start, selection.kind(), end, ongoing, selectionFacts, lockout, exitFacts, realizedByExit,
                new ReversalFacts(reversalDays, reversalSold), after, List.copyOf(stopped), List.copyOf(lockOnlyRows));
    }

    /**
     * 매도마다 진입가 대비 손익(%) — 종목마다 체결 봉 날짜·주문 번호 순으로 걸으며, 보유가 0이 된 뒤의 매수 체결가를 수량으로 가중 평균합니다.
     * 진입 체결이 없으면(보유 0에서 매도) 그 매도는 값이 없습니다.
     */
    static Map<Long, Double> realizedPct(List<Trade> trades) {
        Map<String, List<Trade>> byCode = new LinkedHashMap<>();
        for (Trade trade : trades) {
            byCode.computeIfAbsent(trade.code(), k -> new ArrayList<>()).add(trade);
        }
        Map<Long, Double> out = new HashMap<>();
        for (List<Trade> list : byCode.values()) {
            list.sort(Comparator.comparing(Trade::fillDate).thenComparing(Trade::orderId));
            long qty = 0;
            double cost = 0;
            for (Trade trade : list) {
                if (trade.buy()) {
                    qty += trade.qty();
                    cost += trade.qty() * trade.price();
                    continue;
                }
                if (qty <= 0 || cost <= 0 || !(trade.price() > 0)) {
                    out.put(trade.orderId(), null);
                    continue;
                }
                double average = cost / qty;
                out.put(trade.orderId(), (trade.price() / average - 1.0) * 100.0);
                long sold = Math.min(qty, trade.qty());
                cost -= average * sold;
                qty -= sold;
                if (qty <= 0) {
                    qty = 0;
                    cost = 0;
                }
            }
        }
        return out;
    }

    /** S &lt; day ≤ next(없으면 끝없음). */
    private static boolean within(LocalDate day, LocalDate start, LocalDate next) {
        return day != null && day.isAfter(start) && (next == null || !day.isAfter(next));
    }

    private static Double close(Map<String, ? extends Map<LocalDate, Double>> prices, String code, LocalDate day) {
        Map<LocalDate, Double> series = prices.get(code);
        if (series == null || day == null) {
            return null;
        }
        Double value = series.get(day);
        return value == null || !Double.isFinite(value) || value <= 0 ? null : value;
    }

    private static Double after(Map<String, ? extends Map<LocalDate, Double>> prices, TradingCalendar calendar, String code,
                                LocalDate day, int days, Double base) {
        if (base == null) {
            return null;
        }
        LocalDate target = safe(() -> calendar.addTradingDays(day, days));
        Double later = close(prices, code, target);
        return later == null ? null : (later / base - 1.0) * 100.0;
    }

    private static Double change(Map<String, ? extends Map<LocalDate, Double>> prices, String code, LocalDate from, LocalDate to) {
        Double base = close(prices, code, from);
        Double later = close(prices, code, to);
        return base == null || later == null ? null : (later / base - 1.0) * 100.0;
    }

    /** 달력이 그 해를 모르면(또는 날짜가 거래일이 아니어서 던지면) null — 지어낸 날짜로 세지 않습니다. */
    private static LocalDate safe(java.util.function.Supplier<LocalDate> step) {
        try {
            return step.get();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
