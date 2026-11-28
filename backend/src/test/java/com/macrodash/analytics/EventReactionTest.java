package com.macrodash.analytics;

import com.macrodash.analytics.EventReaction.Direction;
import com.macrodash.analytics.EventReaction.Known;
import com.macrodash.analytics.EventReaction.Measure;
import com.macrodash.analytics.EventReaction.Spec;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 사건 뒤 반응(ADR 0054) — 사건 판정은 gs-quant의 정의, 진입·표본·비교 기준은 우리 규칙.
 */
class EventReactionTest {

    private static final LocalDate MON = LocalDate.of(2026, 1, 5);   // 월요일

    /** 평일마다 값을 넣은 가격(값 = 100 + 순번 — 어느 날 종가인지 수익률로 알아볼 수 있게). */
    private static NavigableMap<LocalDate, Double> weekdays(LocalDate from, int days) {
        NavigableMap<LocalDate, Double> out = new TreeMap<>();
        int index = 0;
        for (LocalDate date = from; out.size() < days; date = date.plusDays(1)) {
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                out.put(date, 100.0 + index++);
            }
        }
        return out;
    }

    private static NavigableMap<LocalDate, Double> series(LocalDate from, double... values) {
        NavigableMap<LocalDate, Double> out = new TreeMap<>();
        for (int i = 0; i < values.length; i++) {
            out.put(from.plusDays(i), values[i]);
        }
        return out;
    }

    private static Spec spec(Direction direction, double threshold) {
        return new Spec(1, Measure.PERCENT, Known.SAME_DAY, direction, threshold);
    }

    @Test
    @DisplayName("gs-quant 원본 시험(test_event_study.py:1605)의 기대값 — 100→120→119→121, 상승 10%면 사건은 둘째 날 하나")
    void gsQuantDefinition() {
        NavigableMap<LocalDate, Double> x = series(MON, 100, 120, 119, 121);
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);

        assertThat(EventReaction.study(x, y, spec(Direction.UP, 10), 1).events())
                .extracting(EventReaction.Occurrence::date).containsExactly(MON.plusDays(1));
        assertThat(EventReaction.study(x, y, spec(Direction.DOWN, 10), 1).events()).isEmpty();
        assertThat(EventReaction.study(x, y, spec(Direction.ABS, 1), 1).events())
                .as("+20%, -0.83%(빠짐), +1.68%")
                .extracting(EventReaction.Occurrence::date).containsExactly(MON.plusDays(1), MON.plusDays(3));
    }

    @Test
    @DisplayName("경계는 '이상' — 100→90은 계산상 -9.999…%여도 '10% 넘게 하락'에 든다")
    void boundaryIsInclusive() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        assertThat(EventReaction.study(series(MON, 100, 90), y, spec(Direction.DOWN, 10), 1).events()).hasSize(1);
        assertThat(EventReaction.study(series(MON, 100, 110), y, spec(Direction.UP, 10), 1).events()).hasSize(1);
        assertThat(EventReaction.study(series(MON, 100, 109.99), y, spec(Direction.UP, 10), 1).events()).isEmpty();
        assertThat(EventReaction.study(series(MON, 100, 90.01), y, spec(Direction.ABS, 10), 1).events()).isEmpty();
    }

    @Test
    @DisplayName("bp는 수준 × 100을 정수로 반올림한 뒤 뺀다 — 4.25→4.30은 5bp(이상)")
    void basisPointsAreIntegers() {
        assertThat(4.30 - 4.25).as("실수 차이는 5bp 아래").isLessThan(0.05);
        assertThat(EventReaction.move(4.30, 4.25, Measure.BASIS_POINTS)).isEqualTo(5.0);
        assertThat(EventReaction.move(4.03, 4.10, Measure.BASIS_POINTS)).isEqualTo(-7.0);

        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        Spec fiveUp = new Spec(1, Measure.BASIS_POINTS, Known.SAME_DAY, Direction.UP, 5);
        assertThat(EventReaction.study(series(MON, 4.25, 4.30), y, fiveUp, 1).events()).hasSize(1);
        assertThat(EventReaction.study(series(MON, 4.25, 4.29), y, fiveUp, 1).events()).isEmpty();
    }

    @Test
    @DisplayName("한 주 움직임은 5관측 전 대비")
    void weeklyMoveUsesFiveObservations() {
        NavigableMap<LocalDate, Double> x = series(MON, 100, 101, 102, 103, 104, 106, 106);
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        Spec weekly = new Spec(5, Measure.PERCENT, Known.SAME_DAY, Direction.UP, 5);

        EventReaction.Result result = EventReaction.study(x, y, weekly, 1);
        assertThat(result.events()).extracting(EventReaction.Occurrence::date)
                .as("6/100 = 6% 와 106/101 = 4.95%(빠짐)").containsExactly(MON.plusDays(5));
        assertThat(result.events().get(0).move()).isCloseTo(6.0, within(1e-9));
    }

    @Test
    @DisplayName("진입은 안 날 '다음 날 이후' 첫 거래일 — 반응 계열이 그날 거래해도 같은 날로 맞추지 않는다(gs-quant :1515와 다름)")
    void entryIsTheDayAfterKnown() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        // 월요일(사건) → 진입은 화요일 종가(101), 1주 뒤 화요일 종가(106)
        EventReaction.Result result = EventReaction.study(series(MON.minusDays(1), 100, 120), y,
                spec(Direction.UP, 10), 1);

        assertThat(result.events()).hasSize(1);
        assertThat(result.events().get(0).knownOn()).isEqualTo(MON);
        assertThat(result.events().get(0).returns().get(0)).isCloseTo((106.0 / 101.0 - 1) * 100, within(1e-9));
    }

    @Test
    @DisplayName("FRED 일별은 다음 영업일에 안다 — 금요일 사건은 월요일에 알고 화요일 종가에 진입")
    void fredIsKnownNextBusinessDay() {
        LocalDate friday = MON.plusDays(4);
        NavigableMap<LocalDate, Double> x = new TreeMap<>();
        x.put(MON.plusDays(3), 4.00);
        x.put(friday, 4.20);
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        Spec rates = new Spec(1, Measure.BASIS_POINTS, Known.NEXT_BUSINESS_DAY, Direction.UP, 15);

        EventReaction.Occurrence event = EventReaction.study(x, y, rates, 1).events().get(0);
        assertThat(event.date()).isEqualTo(friday);
        assertThat(event.knownOn()).isEqualTo(MON.plusWeeks(1));
        // 화요일(다음 주) = 순번 6 → 106, 그 1주 뒤 화요일 = 111
        assertThat(event.returns().get(0)).isCloseTo((111.0 / 106.0 - 1) * 100, within(1e-9));
    }

    @Test
    @DisplayName("서로 다른 사건이 같은 진입일로 모이면 한 번만 센다 — 반응 계열의 금요일 휴장")
    void sameEntryIsCountedOnce() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);
        y.remove(MON.plusDays(4));                    // 첫 주 금요일 휴장
        NavigableMap<LocalDate, Double> x = new TreeMap<>();
        x.put(MON.plusDays(1), 4.00);                 // 화
        x.put(MON.plusDays(2), 4.20);                 // 수 +20bp → 목에 앎 → 금 이후 → 월
        x.put(MON.plusDays(3), 4.40);                 // 목 +20bp → 금에 앎 → 토 이후 → 월
        Spec rates = new Spec(1, Measure.BASIS_POINTS, Known.NEXT_BUSINESS_DAY, Direction.UP, 15);

        EventReaction.Result result = EventReaction.study(x, y, rates, 1);
        assertThat(result.events()).extracting(EventReaction.Occurrence::date).containsExactly(MON.plusDays(2));
    }

    @Test
    @DisplayName("아직 기간이 끝나지 않은 최근 사건은 표본에서 빠지고 따로 센다")
    void pendingEventsAreCountedSeparately() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 30);
        NavigableMap<LocalDate, Double> x = series(MON, 100, 120, 100, 120);
        x.put(y.lastKey().minusDays(1), 100.0);
        x.put(y.lastKey(), 130.0);                    // 마지막 날 사건 — 1주 뒤 가격이 아직 없음

        EventReaction.Result result = EventReaction.study(x, y, spec(Direction.UP, 10), 1);
        assertThat(result.events()).hasSize(3);
        assertThat(result.pending()).isEqualTo(1);
        assertThat(result.cells().get(0).summary().count()).isEqualTo(2);
        assertThat(result.evaluatedTo()).isEqualTo(y.lastKey());
    }

    @Test
    @DisplayName("반응 계열이 시작하기 전의 사건은 재현 기간 밖")
    void eventsBeforeResponseHistoryAreOutside() {
        NavigableMap<LocalDate, Double> x = series(MON.minusDays(10), 100, 120, 100, 120, 100, 120, 100, 120, 100, 120,
                100, 120, 100, 120, 100, 120);
        NavigableMap<LocalDate, Double> y = weekdays(MON, 200);

        EventReaction.Result result = EventReaction.study(x, y, spec(Direction.UP, 10), 1);
        assertThat(result.evaluatedFrom()).isEqualTo(MON);
        assertThat(result.events()).allSatisfy(event -> assertThat(event.date()).isAfterOrEqualTo(MON));
    }

    @Test
    @DisplayName("표본 20건·겹치지 않는 표본 3건 미만이면 '부족', 비교 기준은 모든 날, 초과는 평균의 차이")
    void sufficiencyBaselineAndExcess() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 400);
        NavigableMap<LocalDate, Double> x = new TreeMap<>();
        int index = 0;
        for (LocalDate date : y.keySet()) {
            // 열흘마다 한 번 +5%, 나머지 날은 그대로
            x.put(date, index % 10 == 0 ? 105.0 : 100.0);
            index++;
        }
        EventReaction.Result many = EventReaction.study(x, y, spec(Direction.UP, 5), 1, 4);
        EventReaction.Cell week = many.cells().get(0);
        assertThat(week.summary().count()).isGreaterThanOrEqualTo(RegimeBacktest.MIN_SAMPLES);
        assertThat(week.sufficient()).isTrue();
        assertThat(many.baseline().get(0).summary().count()).as("비교 기준은 모든 날").isGreaterThan(300);
        assertThat(week.excessMean()).isCloseTo(week.summary().mean() - many.baseline().get(0).summary().mean(),
                within(1e-12));

        // 이어진 사흘의 사건은 1주 기간이 겹친다 — 표본 3, 겹치지 않는 표본 1
        NavigableMap<LocalDate, Double> burst = series(MON, 100, 106, 112, 119, 119);
        EventReaction.Cell few = EventReaction.study(burst, y, spec(Direction.UP, 5), 1).cells().get(0);
        assertThat(few.summary().count()).isEqualTo(3);
        assertThat(few.independent()).isEqualTo(1);
        assertThat(few.sufficient()).isFalse();
    }

    @Test
    @DisplayName("반응 계열이 없거나 움직임을 잴 관측이 모자라면 빈 결과")
    void emptyInputs() {
        NavigableMap<LocalDate, Double> y = weekdays(MON, 50);
        assertThat(EventReaction.study(series(MON, 100), y, spec(Direction.UP, 1), 1).events()).isEmpty();
        assertThat(EventReaction.study(series(MON, 100, 120), new TreeMap<>(), spec(Direction.UP, 1), 1)
                .evaluatedFrom()).isNull();
        assertThat(EventReaction.study(series(MON, 100, 120), y, spec(Direction.UP, 1)).cells()).isEqualTo(List.of());
    }
}
