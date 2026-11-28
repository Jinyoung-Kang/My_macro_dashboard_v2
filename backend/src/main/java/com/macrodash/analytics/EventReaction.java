package com.macrodash.analytics;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;

/**
 * 사건 뒤 반응 — "X가 크게 움직인 날, 그 뒤 Y는 어땠나"(ADR 0054).
 *
 * <p><b>사건 판정</b>은 gs-quant 2.3.4(커밋 {@code 0e3cc8e}, Apache-2.0)의 사건 연구에서 정의만 읽고 새로 썼습니다(코드는 옮기지 않음):
 * 움직임은 1관측 또는 N관측 전 대비 변화, 방향은 상승(움직임 ≥ 임계값)·하락(≤ −임계값)·양쪽(|움직임| ≥ 임계값)이고 경계는 '이상'입니다
 * ({@code gs_quant/timeseries/_event_study/event_study_impact.py:213}). 맞춘 날짜가 같은 사건은 한 번만 셉니다(같은 파일 {@code :231}).
 *
 * <p><b>진입·표본·비교 기준은 우리 규칙</b>이고 gs-quant와 다릅니다.
 * <ul>
 *   <li>진입은 사건을 <b>안 날</b>({@link Known}) <b>다음 날 이후</b> 반응 계열의 첫 거래일 종가입니다({@link ForwardReturns#forwardReturn}).
 *       gs-quant의 '다음' 맞춤은 반응 계열이 그날 거래하면 같은 날로 맞추고(원본 시험 {@code test_event_study.py:1515}), 기본값은 사건일
 *       <b>까지</b>의 수익률입니다({@code :1605}) — 같은 날의 움직임이지 그 뒤의 반응이 아닙니다.</li>
 *   <li>이어진 사건은 매일 따로 세되(진입일이 같으면 한 번), 기간이 겹치지 않는 표본 수를 함께 냅니다({@link ForwardReturns#independent}).
 *       gs-quant는 겹치는 창을 그대로 둡니다({@code :1439}).</li>
 *   <li>표본 {@value RegimeBacktest#MIN_SAMPLES}건 또는 겹치지 않는 표본 {@value RegimeBacktest#MIN_INDEPENDENT}건 미만이면 '표본 부족'
 *       ({@link RegimeBacktest}와 같은 기준).</li>
 *   <li>비교 기준은 같은 기간의 <b>모든 날</b>을 같은 규칙(안 날·진입·같은 진입일 한 번)으로 잰 성적이고, 초과분을 함께 냅니다
 *       ({@link CotExtremes#baseline}과 같은 뜻).</li>
 * </ul>
 *
 * <p>재는 범위는 X의 움직임을 잴 수 있는 첫 날과 반응 계열 Y의 첫 날 가운데 늦은 날부터, 두 계열의 끝 날 가운데 이른 날까지입니다.
 */
public final class EventReaction {

    private EventReaction() {
    }

    /**
     * 퍼센트 경계의 허용 오차. 100 → 90은 −9.999999999999998%로 계산되어 '10% 넘게 하락'에서 빠집니다 — 소수 아홉째 자리 아래의
     * 차이는 같은 값으로 봅니다. bp는 정수라 영향이 없습니다.
     */
    static final double TOLERANCE = 1e-9;

    /** 움직임을 재는 방식. */
    public enum Measure {
        /** 가격 — 수익률(%). */
        PERCENT,
        /**
         * 금리·스프레드 — 수준(%)의 차이를 bp로. 수준 × 100을 <b>정수로 반올림한 뒤</b> 뺍니다. FRED 값은 소수 둘째 자리라
         * 4.30 − 4.25가 0.0499…로 계산되어 '5bp 이상'에서 빠지는 일을 막습니다.
         */
        BASIS_POINTS
    }

    /** 사건 방향. */
    public enum Direction {
        UP, DOWN, ABS
    }

    /** 관측일 → 사건을 안 날. */
    public enum Known {
        /** 가격·VIX — 그날 종가로 압니다. */
        SAME_DAY,
        /** 일별 FRED — 다음 영업일에 올라옵니다({@link PointInTime.Release#NEXT_BUSINESS_DAY}). */
        NEXT_BUSINESS_DAY
    }

    /**
     * 판정 조건.
     *
     * @param lag       몇 관측 전과 비교할지(하루 1, 한 주 5)
     * @param threshold 임계값(% 또는 bp, 양수)
     */
    public record Spec(int lag, Measure measure, Known known, Direction direction, double threshold) {
    }

    /**
     * 사건 하나.
     *
     * @param returns 기간마다의 수익률(%) — {@code horizons}와 같은 순서, 아직 기간이 끝나지 않았거나 가격을 모르면 null
     */
    public record Occurrence(LocalDate date, LocalDate knownOn, double move, List<Double> returns) {
    }

    /** 한 기간(N주)의 성적. */
    public record Cell(int horizonWeeks, ForwardReturns.Summary summary, int independent, boolean sufficient,
                       Double excessMean, Double excessMedian) {
    }

    /**
     * @param pending 가장 긴 기간이 아직 끝나지 않아 그 기간의 표본에서 빠진 사건 수
     */
    public record Result(LocalDate evaluatedFrom, LocalDate evaluatedTo, int[] horizons, List<Occurrence> events,
                         int pending, List<Cell> cells, List<Cell> baseline) {

        static Result empty(int[] horizons) {
            return new Result(null, null, horizons, List.of(), 0, List.of(), List.of());
        }
    }

    /** 1관측 사이의 움직임. 가격이 0이면 수익률을 말할 수 없어 null. */
    public static Double move(double current, double previous, Measure measure) {
        return switch (measure) {
            case PERCENT -> previous == 0.0 ? null : (current / previous - 1.0) * 100.0;
            case BASIS_POINTS -> (double) (Math.round(current * 100.0) - Math.round(previous * 100.0));
        };
    }

    /** 경계는 '이상'입니다. */
    public static boolean hit(double move, Direction direction, double threshold) {
        return switch (direction) {
            case UP -> move >= threshold - TOLERANCE;
            case DOWN -> move <= -threshold + TOLERANCE;
            case ABS -> Math.abs(move) >= threshold - TOLERANCE;
        };
    }

    public static LocalDate knownOn(LocalDate observed, Known known) {
        return known == Known.NEXT_BUSINESS_DAY
                ? PointInTime.availableOn(observed, PointInTime.Release.NEXT_BUSINESS_DAY)
                : observed;
    }

    /** 사건을 안 날 → 진입 기준일(이 날 이후 첫 거래일 종가). */
    static LocalDate entryFrom(LocalDate knownOn) {
        return knownOn.plusDays(1);
    }

    /**
     * 사건을 찾아 그 뒤 수익률을 잽니다.
     *
     * @param x        사건 계열(관측일 기준)
     * @param y        반응 계열의 일별 종가
     * @param horizons 기간(주), 오름차순
     */
    public static Result study(NavigableMap<LocalDate, Double> x, NavigableMap<LocalDate, Double> y, Spec spec,
                               int... horizons) {
        if (x == null || y == null || y.isEmpty() || spec.lag() < 1 || x.size() <= spec.lag() || horizons.length == 0) {
            return Result.empty(horizons);
        }
        List<Map.Entry<LocalDate, Double>> points = new ArrayList<>(x.entrySet());
        LocalDate from = latest(points.get(spec.lag()).getKey(), y.firstKey());
        LocalDate to = earliest(x.lastKey(), y.lastKey());
        if (from.isAfter(to)) {
            return Result.empty(horizons);
        }

        List<Occurrence> events = new ArrayList<>();
        List<Occurrence> everyDay = new ArrayList<>();
        Set<LocalDate> eventEntries = new HashSet<>();
        Set<LocalDate> dayEntries = new HashSet<>();
        for (int i = spec.lag(); i < points.size(); i++) {
            LocalDate date = points.get(i).getKey();
            if (date.isBefore(from) || date.isAfter(to)) {
                continue;
            }
            Double current = points.get(i).getValue();
            Double previous = points.get(i - spec.lag()).getValue();
            if (current == null || previous == null) {
                continue;
            }
            Double move = move(current, previous, spec.measure());
            if (move == null || !Double.isFinite(move)) {
                continue;
            }
            LocalDate known = knownOn(date, spec.known());
            LocalDate entryFrom = entryFrom(known);
            // 반응 계열의 휴장일이나 FRED의 발표 지연으로 서로 다른 날의 사건이 같은 진입일로 모이면 한 번만 셉니다 —
            // 같은 수익률을 두 번 세지 않게. 진입일을 아직 모르면(최근 사건) 진입 기준일로 가립니다.
            LocalDate entry = y.ceilingKey(entryFrom);
            LocalDate key = entry == null ? entryFrom : entry;
            Occurrence occurrence = null;
            if (dayEntries.add(key)) {
                occurrence = occurrence(date, known, move, y, horizons);
                everyDay.add(occurrence);
            }
            if (hit(move, spec.direction(), spec.threshold()) && eventEntries.add(key)) {
                events.add(occurrence != null ? occurrence : occurrence(date, known, move, y, horizons));
            }
        }

        List<Cell> baseline = cells(everyDay, null, horizons);
        List<Cell> cells = cells(events, baseline, horizons);
        int longest = horizons[horizons.length - 1];
        int pending = (int) events.stream()
                .filter(event -> entryFrom(event.knownOn()).plusWeeks(longest).isAfter(y.lastKey()))
                .count();
        return new Result(from, to, horizons, List.copyOf(events), pending, cells, baseline);
    }

    private static Occurrence occurrence(LocalDate date, LocalDate known, double move,
                                         NavigableMap<LocalDate, Double> y, int[] horizons) {
        List<Double> returns = new ArrayList<>();
        for (int weeks : horizons) {
            returns.add(ForwardReturns.forwardReturn(y, entryFrom(known), weeks));
        }
        return new Occurrence(date, known, move, java.util.Collections.unmodifiableList(returns));
    }

    private static List<Cell> cells(List<Occurrence> occurrences, List<Cell> baseline, int[] horizons) {
        List<LocalDate> starts = occurrences.stream().map(event -> entryFrom(event.knownOn())).toList();
        List<Cell> out = new ArrayList<>();
        for (int i = 0; i < horizons.length; i++) {
            int index = i;
            List<Double> returns = occurrences.stream().map(event -> event.returns().get(index)).toList();
            ForwardReturns.Summary summary = ForwardReturns.summarize(returns);
            int independent = ForwardReturns.independent(starts, returns, horizons[i]);
            boolean sufficient = summary.count() >= RegimeBacktest.MIN_SAMPLES
                    && independent >= RegimeBacktest.MIN_INDEPENDENT;
            ForwardReturns.Summary base = baseline == null ? null : baseline.get(i).summary();
            out.add(new Cell(horizons[i], summary, independent, sufficient,
                    base == null ? null : SeriesMath.difference(summary.mean(), base.mean()),
                    base == null ? null : SeriesMath.difference(summary.median(), base.median())));
        }
        return out;
    }

    private static LocalDate latest(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDate earliest(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }
}
