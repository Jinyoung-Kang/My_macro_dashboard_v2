package com.macrodash.analytics;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.function.IntToDoubleFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 상관계수의 95% 구간(ADR 0062) — 공식의 값, 유효 표본의 방향, 내지 않는 경우. 기대값은 계약의 식을 따로(파이썬으로) 구현해 얻었습니다.
 */
class CorrelationIntervalTest {

    private static double[] series(int n, IntToDoubleFunction value) {
        double[] out = new double[n];
        for (int i = 0; i < n; i++) {
            out[i] = value.applyAsDouble(i);
        }
        return out;
    }

    private static double effective(double[] x, double[] y) {
        return CorrelationInterval.effectiveSamples(CorrelationInterval.standardize(x), CorrelationInterval.standardize(y),
                Correlation.pearson(x, y));
    }

    /** 스무 개마다 흔들림이 다섯 배로 커졌다 돌아오는 짝 — 두 보정이 모두 걸립니다. */
    private static double burst(int t) {
        return 1 + 4 * ((t / 20) % 2);
    }

    private static final double[] BURST_X = series(120, t -> ((t * 37) % 101 - 50) * burst(t));
    private static final double[] BURST_Y = series(120, t -> BURST_X[t] + ((t * 53) % 97 - 48) * burst(t));

    @Test
    @DisplayName("손계산 — r 0.5, 유효 표본 103이면 0.3393 ~ 0.6324 (폭 1.96 / √100)")
    void fisherInterval() {
        CorrelationInterval.Interval interval = CorrelationInterval.interval(0.5, 103);

        assertThat(interval.low()).isEqualTo(0.3393, within(1e-4));
        assertThat(interval.high()).isEqualTo(0.6324, within(1e-4));
        assertThat(interval.includesZero()).isFalse();
    }

    @Test
    @DisplayName("따로 구현한 식과 같은 값 — 자기상관만 걸리는 짝, 변동성 몰림까지 걸리는 짝")
    void matchesIndependentImplementation() {
        double[] x = series(60, t -> (t * 37) % 101);
        double[] y = series(60, t -> x[t] + (t * 53) % 97);
        CorrelationInterval.Interval plain = CorrelationInterval.of(x, y, true).interval();
        assertThat(plain.effectiveSamples()).isEqualTo(46.95576341358575, within(1e-9));
        assertThat(plain.low()).isEqualTo(0.6097813206514392, within(1e-12));
        assertThat(plain.high()).isEqualTo(0.8616772847137282, within(1e-12));

        CorrelationInterval.Interval burst = CorrelationInterval.of(BURST_X, BURST_Y, true).interval();
        assertThat(burst.effectiveSamples()).isEqualTo(62.04551483802539, within(1e-9));
        assertThat(burst.low()).isEqualTo(0.6258586909928189, within(1e-12));
        assertThat(burst.high()).isEqualTo(0.8467945160425131, within(1e-12));
    }

    @Test
    @DisplayName("x와 y를 바꿔도 같고, 부호를 뒤집으면 구간도 뒤집힌다")
    void symmetric() {
        CorrelationInterval.Interval xy = CorrelationInterval.of(BURST_X, BURST_Y, true).interval();
        CorrelationInterval.Interval yx = CorrelationInterval.of(BURST_Y, BURST_X, true).interval();
        assertThat(yx.low()).isEqualTo(xy.low(), within(1e-12));
        assertThat(yx.high()).isEqualTo(xy.high(), within(1e-12));

        CorrelationInterval.Interval flipped = CorrelationInterval.of(BURST_X, series(120, t -> -BURST_Y[t]), true).interval();
        assertThat(flipped.low()).isEqualTo(-xy.high(), within(1e-12));
        assertThat(flipped.high()).isEqualTo(-xy.low(), within(1e-12));
    }

    @Test
    @DisplayName("유효 표본은 표본 수를 넘지 않는다 — 두 계열의 자기상관이 반대로 서로 지워도")
    void effectiveSamplesNeverExceedSamples() {
        double[] alternating = series(60, t -> (t % 2) * 2 - 1 + ((t * 37) % 101) / 100.0);
        double[] steady = series(60, t -> (t * 37) % 101);
        assertThat(effective(alternating, steady)).isEqualTo(60);
    }

    @Test
    @DisplayName("모의 실험 — 변동성이 몰리는 변화 250개에서 구간이 참값 0.5를 95% 안팎 담고, 흔한 공식은 90%도 못 담는다(씨앗 고정)")
    void coverageUnderVolatilityClustering() {
        Random random = new Random(20261222);
        int runs = 1000;
        int covered = 0;
        int plain = 0;
        for (int run = 0; run < runs; run++) {
            double[] x = new double[250];
            double[] y = new double[250];
            double logVariance = 0;
            for (int t = -200; t < 250; t++) {
                logVariance = 0.95 * logVariance + 0.25 * random.nextGaussian();
                double a = random.nextGaussian();
                double b = 0.5 * a + Math.sqrt(0.75) * random.nextGaussian();
                if (t >= 0) {
                    x[t] = Math.exp(logVariance / 2) * a;
                    y[t] = Math.exp(logVariance / 2) * b;
                }
            }
            double r = Correlation.pearson(x, y);
            covered += contains(CorrelationInterval.of(x, y, true).interval(), 0.5);
            plain += contains(CorrelationInterval.interval(r, 250), 0.5);
        }
        assertThat(covered / (double) runs).isBetween(0.92, 0.97);
        assertThat(plain / (double) runs).isLessThan(0.90);
    }

    private static int contains(CorrelationInterval.Interval interval, double value) {
        return interval.low() <= value && value <= interval.high() ? 1 : 0;
    }

    @Test
    @DisplayName("내지 않는 경우와 사유 — 값이 변하지 않음, 수준 비교, 표본 30개 미만, 유효 표본 10개 미만, ±1")
    void reasons() {
        double[] noise = series(40, t -> (t * 37) % 101);
        double[] other = series(40, t -> (t * 53) % 97);
        assertReason(noise, series(40, t -> 5.0), true, CorrelationInterval.CONSTANT);
        assertReason(noise, series(40, t -> 5.0), false, CorrelationInterval.CONSTANT);
        assertReason(noise, other, false, CorrelationInterval.LEVELS);
        assertReason(new double[0], new double[0], true, CorrelationInterval.FEW_SAMPLES);
        assertReason(series(2, t -> t), series(2, t -> 5.0), true, CorrelationInterval.FEW_SAMPLES);
        assertReason(series(29, t -> noise[t]), series(29, t -> other[t]), true, CorrelationInterval.FEW_SAMPLES);
        assertThat(CorrelationInterval.of(series(30, t -> noise[t]), series(30, t -> other[t]), true).interval())
                .as("30개부터는 냄").isNotNull();
        // 한 방향으로만 가는 변화 둘 — 자기상관이 커서 40개가 열 개 몫도 되지 않습니다.
        assertReason(series(40, t -> t + noise[t] / 50), series(40, t -> t + other[t] / 50), true,
                CorrelationInterval.FEW_EFFECTIVE);
        assertReason(noise, series(40, t -> 2 * noise[t]), true, CorrelationInterval.ONE);
        assertReason(noise, series(40, t -> -2 * noise[t]), true, CorrelationInterval.ONE);
    }

    private static void assertReason(double[] x, double[] y, boolean change, String reason) {
        CorrelationInterval.Result result = CorrelationInterval.of(x, y, change);
        assertThat(result.interval()).isNull();
        assertThat(result.reason()).isEqualTo(reason);
        assertThat(reason).as("추정 계열의 표시와 헷갈리지 않게").doesNotContain("추정");
    }

    @Test
    @DisplayName("0을 품는가 — 끝이 0에 닿아도 품은 것")
    void includesZero() {
        assertThat(new CorrelationInterval.Interval(-0.1, 0.2, 50).includesZero()).isTrue();
        assertThat(new CorrelationInterval.Interval(0, 0.2, 50).includesZero()).isTrue();
        assertThat(new CorrelationInterval.Interval(0.001, 0.2, 50).includesZero()).isFalse();
        assertThat(new CorrelationInterval.Interval(-0.2, -0.001, 50).includesZero()).isFalse();
    }
}
