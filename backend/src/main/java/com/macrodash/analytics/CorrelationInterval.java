package com.macrodash.analytics;

/**
 * 상관계수의 95% 구간 — 표본끼리 이어지는 만큼(자기상관)과 변동성이 몰리는 만큼 표본 수를 줄여 잽니다(ADR 0062).
 *
 * <p>흔한 공식(피셔 변환, 폭 = 1.96 / √(n − 3))은 하루하루의 변화가 서로 독립이고 흔들림이 고르다고 봅니다. 시장의 변화는 흔들림이
 * 큰 날이 몰려 있어, 그 공식은 95%라고 적고도 실제로는 87% 안팎만 맞았습니다(모의 자료). 그래서 표본 수 자리에 두 가지로 줄인
 * <b>유효 표본</b>을 넣습니다. 두 보정을 곱한 것이라 교과서의 식이 아니고, 맞는지는 모의 자료로만 확인했습니다.
 *
 * <p>구간을 내지 못하면 흔한 공식으로 대신하지 않고 사유를 돌려줍니다.
 */
public final class CorrelationInterval {

    private CorrelationInterval() {
    }

    /** 구간의 수준(%). */
    public static final int LEVEL = 95;
    private static final double Z = 1.959963984540054;

    /** 이보다 적은 표본에서는 내지 않습니다 — 화면의 '표본이 n개뿐입니다' 경고와 같은 기준이고, 모의 실험의 가장 작은 표본입니다. */
    static final int MIN_SAMPLES = 30;
    static final int MIN_EFFECTIVE = 10;
    private static final double PERFECT = 1 - 1e-12;

    static final String CONSTANT = "한쪽 값이 변하지 않아 상관계수를 계산할 수 없습니다.";
    static final String LEVELS = "수준끼리는 추세 때문에 구간을 믿을 수 없어 내지 않습니다. 변화로 비교하세요.";
    static final String FEW_SAMPLES = "표본이 30개보다 적어 구간을 내지 않습니다.";
    static final String FEW_EFFECTIVE = "유효 표본이 10개보다 적어 구간을 내지 않습니다.";
    static final String ONE = "상관계수가 ±1이어서 구간이 없습니다.";

    /** 구간과 그 폭을 정한 유효 표본 수(표본 수를 넘지 않음). */
    public record Interval(double low, double high, double effectiveSamples) {

        public boolean includesZero() {
            return low <= 0 && high >= 0;
        }
    }

    /** 구간({@code interval}) 또는 내지 못한 사유({@code reason}) — 하나는 늘 null입니다. */
    public record Result(Interval interval, String reason) {
    }

    /**
     * @param x      계열 하나
     * @param y      다른 계열. 길이가 같아야 합니다
     * @param change 변화끼리의 비교인가. 수준끼리면 구간을 내지 않습니다 — 서로 상관없는 두 추세도 어떤 보정으로든 구간이 0을 벗어났습니다
     */
    public static Result of(double[] x, double[] y, boolean change) {
        int n = x.length;
        Double r = Correlation.pearson(x, y);
        if (r == null && n >= 3) {
            return new Result(null, CONSTANT);
        }
        if (!change) {
            return new Result(null, LEVELS);
        }
        if (n < MIN_SAMPLES) {
            return new Result(null, FEW_SAMPLES);
        }
        double effective = effectiveSamples(standardize(x), standardize(y), r);
        if (!(effective >= MIN_EFFECTIVE)) {
            return new Result(null, FEW_EFFECTIVE);
        }
        if (!(Math.abs(r) < PERFECT)) {
            return new Result(null, ONE);
        }
        return new Result(interval(r, effective), null);
    }

    static Interval interval(double r, double effective) {
        double center = 0.5 * Math.log((1 + r) / (1 - r));
        double half = Z / Math.sqrt(effective - 3);
        return new Interval(Math.tanh(center - half), Math.tanh(center + half), effective);
    }

    /** 표준화한 두 계열(모표준편차)의 유효 표본 수. */
    static double effectiveSamples(double[] zx, double[] zy, double r) {
        int n = zx.length;
        int lags = Math.max(5, (int) Math.floor(4 * Math.pow(n / 100.0, 2.0 / 9.0)));
        double a = 1;
        for (int k = 1; k <= lags; k++) {
            a += 2 * (1 - (double) k / n) * autocorrelation(zx, k) * autocorrelation(zy, k);
        }
        double byAutocorrelation = a <= 1 ? n : n / a;

        double v = 0;
        for (int t = 0; t < n; t++) {
            double u = zx[t] * zy[t] - r / 2 * (zx[t] * zx[t] + zy[t] * zy[t]);
            v += u * u;
        }
        v /= n;
        double byVolatility = v <= 0 ? n : Math.min(n, n * (1 - r * r) * (1 - r * r) / v);
        return Math.min(n, byAutocorrelation * byVolatility / n);
    }

    /** n − k가 아니라 n으로 나눕니다(ADR 0062의 모의 실험과 같은 식). */
    private static double autocorrelation(double[] z, int lag) {
        double sum = 0;
        for (int t = lag; t < z.length; t++) {
            sum += z[t] * z[t - lag];
        }
        return sum / z.length;
    }

    static double[] standardize(double[] values) {
        double mean = 0;
        for (double value : values) {
            mean += value;
        }
        mean /= values.length;
        double square = 0;
        for (double value : values) {
            square += (value - mean) * (value - mean);
        }
        double deviation = Math.sqrt(square / values.length);
        double[] out = new double[values.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = (values[i] - mean) / deviation;
        }
        return out;
    }
}
