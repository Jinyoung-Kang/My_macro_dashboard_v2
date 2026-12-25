package com.macrodash.analytics;

import com.macrodash.analytics.ReturnShare.Holding;
import com.macrodash.analytics.ReturnShare.Input;
import com.macrodash.analytics.ReturnShare.Result;
import com.macrodash.analytics.ReturnShare.Stop;
import com.macrodash.analytics.ReturnShare.StopShare;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.offset;

/**
 * 되돌릴 몫의 손계산(계획 docs/specs/2026-12-24-stop-reentry-plan.md §3·§6). 기대값은 모두 손으로 센 숫자입니다. 미국은 실제 뉴욕 달력, 한국은 KRX
 * 휴장일 자료({@link KrxFixtures})로 만든 달력입니다.
 */
class ReturnShareTest {

    private static final TradingCalendar US = UsMarketCalendar.CALENDAR;
    private static final TradingCalendar KR = new KrxCalendar(Map.of(2026, KrxFixtures.kasiHolidays(2026)), List.of());
    private static final LocalDate MON = LocalDate.of(2026, 10, 26);

    private static LocalDate day(int month, int day) {
        return LocalDate.of(2026, month, day);
    }

    /** 순자산 100,000에 위험자산 {@code risky}를 든 계좌, 기준 비중 80, 금지 20거래일. */
    private static Input input(LocalDate asOf, double risky, List<Stop> stops, Map<LocalDate, Double> navs) {
        return new Input(asOf, 100_000.0, List.of(new Holding(risky, false)), 80, stops, navs, 20);
    }

    @Test
    @DisplayName("계획의 예: 기준 80·지금 30, 스탑 12거래일 전 8%·23거래일 전 10% → 차이 50, 기다리는 몫 8, 지금 되돌릴 몫 42")
    void planExample() {
        // 10-26에서 거꾸로: 10-23(1) 22 21 20 19(5) 16 15 14 13 12(10) 9 8(12) … 9-23(23) — 콜럼버스 데이(10-12)는 뉴욕 증시가 엽니다.
        // 뺀 비중은 지금 순자산이 아니라 체결 전 거래일의 순자산으로: 8,800 ÷ 110,000 = 8%, 12,000 ÷ 120,000 = 10%.
        Result r = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("BBB", day(9, 23), 12_000), new Stop("AAA", day(10, 8), 8_800)),
                Map.of(day(9, 22), 120_000.0, day(10, 7), 110_000.0)));

        assertThat(r.nextSession()).isEqualTo(day(10, 27));
        assertThat(r.riskPct()).isCloseTo(30, offset(1e-9));
        assertThat(r.basePct()).isEqualTo(80);
        assertThat(r.gapPct()).isCloseTo(50, offset(1e-9));
        assertThat(r.stops()).extracting(StopShare::ticker, StopShare::elapsedTradingDays, StopShare::navDate, StopShare::waiting)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("BBB", 23, day(9, 22), false),
                        org.assertj.core.groups.Tuple.tuple("AAA", 12, day(10, 7), true));
        assertThat(r.stops().get(0).removedPct()).isCloseTo(10, offset(1e-9));
        assertThat(r.stops().get(1).removedPct()).isCloseTo(8, offset(1e-9));
        assertThat(r.waitingPct()).isCloseTo(8, offset(1e-9));
        assertThat(r.returnNowPct()).isCloseTo(42, offset(1e-9));
        assertThat(r.missing()).isEmpty();
    }

    @Test
    @DisplayName("위험 비중은 현금성을 뺀다 — SHY 40,000·주식 25,000 + 10,000(순자산 100,000)은 35%. 보유가 없으면 0(모름이 아님)")
    void cashLikeIsNotRisk() {
        Result r = ReturnShare.of(US, new Input(MON, 100_000.0, List.of(new Holding(40_000, true), new Holding(25_000, false),
                new Holding(10_000, false)), 60, List.of(), Map.of(), 20));
        assertThat(r.riskPct()).isCloseTo(35, offset(1e-9));
        assertThat(r.gapPct()).isCloseTo(25, offset(1e-9));

        Result empty = ReturnShare.of(US, new Input(MON, 100_000.0, List.of(), 60, List.of(), Map.of(), 20));
        assertThat(empty.riskPct()).isZero();
        assertThat(empty.gapPct()).isEqualTo(60);
        assertThat(empty.missing()).isEmpty();
    }

    @Test
    @DisplayName("기준을 넘은 비중은 차이 0 — 기다리는 스탑이 있어도 지금 되돌릴 몫은 음수가 되지 않는다. 기다리는 몫이 차이보다 커도 0")
    void neverNegative() {
        List<Stop> stops = List.of(new Stop("AAA", day(10, 23), 15_000));
        Map<LocalDate, Double> navs = Map.of(day(10, 22), 100_000.0);
        Result over = ReturnShare.of(US, input(MON, 92_000, stops, navs));
        assertThat(over.riskPct()).isCloseTo(92, offset(1e-9));
        assertThat(over.gapPct()).isZero();
        assertThat(over.waitingPct()).isCloseTo(15, offset(1e-9));
        assertThat(over.returnNowPct()).isZero();

        Result covered = ReturnShare.of(US, input(MON, 70_000, stops, navs));
        assertThat(covered.gapPct()).isCloseTo(10, offset(1e-9));
        assertThat(covered.returnNowPct()).as("차이 10 − 기다리는 몫 15").isZero();
    }

    @Test
    @DisplayName("스탑이 없으면 기다리는 몫 0(센 값), 체결 기록이 비면 null과 이유 — 둘을 섞지 않는다")
    void noStopsIsNotUnknown() {
        Result none = ReturnShare.of(US, input(MON, 30_000, List.of(), Map.of()));
        assertThat(none.waitingPct()).isZero();
        assertThat(none.returnNowPct()).isCloseTo(50, offset(1e-9));
        assertThat(none.missing()).isEmpty();

        Result unknown = ReturnShare.of(US, input(MON, 30_000, null, Map.of()));
        assertThat(unknown.gapPct()).as("보유와 순자산으로 세는 값은 그대로").isCloseTo(50, offset(1e-9));
        assertThat(unknown.waitingPct()).isNull();
        assertThat(unknown.returnNowPct()).isNull();
        assertThat(unknown.stops()).isEmpty();
        assertThat(unknown.missing()).containsOnlyKeys(ReturnShare.WAITING, ReturnShare.RETURN_NOW)
                .containsEntry(ReturnShare.WAITING, "체결 기록이 비어 있음").containsEntry(ReturnShare.RETURN_NOW, "기다리는 몫을 알 수 없음");
    }

    @Test
    @DisplayName("같은 종목 두 번 스탑 — 체결마다 자기 날짜와 자기 순자산으로 따로 센다(금지가 끝난 첫 스탑은 빠지고, 둘 다 안이면 더함)")
    void sameTickerTwice() {
        Map<LocalDate, Double> navs = Map.of(day(9, 14), 100_000.0, day(10, 14), 80_000.0, day(10, 20), 50_000.0);
        Result r = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("AAA", day(9, 15), 9_000), new Stop("AAA", day(10, 21), 5_000)), navs));
        assertThat(r.stops()).extracting(StopShare::waiting).containsExactly(false, true);
        assertThat(r.waitingPct()).as("5,000 ÷ 50,000").isCloseTo(10, offset(1e-9));
        assertThat(r.returnNowPct()).isCloseTo(40, offset(1e-9));

        Result both = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("AAA", day(10, 15), 4_000), new Stop("AAA", day(10, 21), 5_000)), navs));
        assertThat(both.waitingPct()).as("4,000 ÷ 80,000 + 5,000 ÷ 50,000").isCloseTo(15, offset(1e-9));
    }

    @Test
    @DisplayName("금지 마지막 날과 그다음 날(추수감사절이 낀 20거래일) — 11-02 스탑은 12-01까지. 다음 세션이 12-01인 결정(지난 거래일 19)은 기다림, 12-02인 결정(20)은 아님")
    void lastLockedDayAndTheDayAfter() {
        // 11-03(1) 4 5 6(4) 9(5) … 13(9) 16(10) … 20(14) 23(15) 24 25(17) [26 휴장] 27(18) 30(19) 12-01(20). 휴장을 세면 11-30.
        List<Stop> stops = List.of(new Stop("AAA", day(11, 2), 10_000));
        Map<LocalDate, Double> navs = Map.of(day(10, 30), 100_000.0);

        Result last = ReturnShare.of(US, input(day(11, 30), 30_000, stops, navs));
        assertThat(last.nextSession()).isEqualTo(day(12, 1));
        assertThat(last.stops().get(0).lockedUntil()).isEqualTo(day(12, 1)).isEqualTo(TrailingStop.lockoutUntil(US, day(11, 2), 20));
        assertThat(last.stops().get(0).navDate()).as("월요일 스탑의 앞 거래일은 금요일").isEqualTo(day(10, 30));
        assertThat(last.stops().get(0).elapsedTradingDays()).isEqualTo(19);
        assertThat(last.stops().get(0).waiting()).isTrue();
        assertThat(last.returnNowPct()).isCloseTo(40, offset(1e-9));

        Result after = ReturnShare.of(US, input(day(12, 1), 30_000, stops, navs));
        assertThat(after.nextSession()).isEqualTo(day(12, 2));
        assertThat(after.stops().get(0).elapsedTradingDays()).isEqualTo(20);
        assertThat(after.stops().get(0).waiting()).isFalse();
        assertThat(after.waitingPct()).isZero();
        assertThat(after.returnNowPct()).isCloseTo(50, offset(1e-9));
    }

    @Test
    @DisplayName("한국 달력 — 추석(9-24·25)·개천절 대체(10-5)·한글날(10-9)이 낀 20거래일: 9-21 스탑은 10-23까지(휴장을 세면 10-19)")
    void koreanHolidays() {
        // 9-22(1) 23(2) [24·25] 28(3) 29 30(5) 10-1 2(7) [5] 6(8) 7 8(10) [9] 12(11) … 16(15) 19(16) … 22(19) 23(20)
        List<Stop> stops = List.of(new Stop("005930", day(9, 21), 6_000_000));
        Map<LocalDate, Double> navs = Map.of(day(9, 18), 100_000_000.0);
        for (LocalDate asOf : List.of(day(9, 23), day(10, 22))) {
            Result r = ReturnShare.of(KR, input(asOf, 30_000, stops, navs));
            assertThat(r.stops().get(0).lockedUntil()).isEqualTo(day(10, 23));
            assertThat(r.waitingPct()).as(asOf + " 결정").isCloseTo(6, offset(1e-9));
        }
        assertThat(ReturnShare.of(KR, input(day(9, 23), 30_000, stops, navs)).nextSession()).as("추석 뒤 첫 거래일").isEqualTo(day(9, 28));
        assertThat(ReturnShare.of(KR, input(day(10, 22), 30_000, stops, navs)).stops().get(0).elapsedTradingDays()).isEqualTo(19);
        assertThat(ReturnShare.of(KR, input(day(10, 23), 30_000, stops, navs)).waitingPct()).isZero();
    }

    @Test
    @DisplayName("순자산 줄이 빠진 날 — 기다리는 스탑이면 그 비중·기다리는 몫·지금 되돌릴 몫이 null과 이유(가까운 날로 대신하지 않음), 금지가 끝난 스탑이면 합계는 그대로")
    void missingNavRow() {
        Map<LocalDate, Double> navs = Map.of(day(10, 6), 100_000.0, day(10, 8), 100_000.0, day(10, 21), 100_000.0);
        Result r = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("AAA", day(10, 8), 8_000), new Stop("BBB", day(10, 22), 5_000)), navs));
        StopShare first = r.stops().get(0);
        assertThat(first.navDate()).isEqualTo(day(10, 7));
        assertThat(first.navBefore()).isNull();
        assertThat(first.removedPct()).isNull();
        assertThat(first.reason()).isEqualTo("2026-10-07 순자산 줄 없음");
        assertThat(r.stops().get(1).removedPct()).isCloseTo(5, offset(1e-9));
        assertThat(r.stops().get(1).reason()).isNull();
        assertThat(r.gapPct()).isCloseTo(50, offset(1e-9));
        assertThat(r.waitingPct()).as("아는 5%만 더해 작게 말하지 않음").isNull();
        assertThat(r.returnNowPct()).isNull();
        assertThat(r.missing()).containsEntry(ReturnShare.WAITING, "기다리는 스탑이 뺀 비중을 알 수 없음(AAA 2026-10-08)");

        Result old = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("AAA", day(9, 10), 8_000), new Stop("BBB", day(10, 22), 5_000)), navs));
        assertThat(old.stops().get(0).removedPct()).isNull();
        assertThat(old.waitingPct()).isCloseTo(5, offset(1e-9));
        assertThat(old.returnNowPct()).isCloseTo(45, offset(1e-9));
        assertThat(old.missing()).isEmpty();

        Result zero = ReturnShare.of(US, input(MON, 30_000, List.of(new Stop("AAA", day(10, 8), 8_000)), Map.of(day(10, 7), 0.0)));
        assertThat(zero.stops().get(0).removedPct()).as("0으로 나누지 않음").isNull();
        assertThat(zero.stops().get(0).reason()).isEqualTo("2026-10-07 순자산 0 이하");
    }

    @Test
    @DisplayName("순자산을 모르거나 0 이하면 위험 비중·차이·지금 되돌릴 몫이 null과 이유 — 스탑으로 세는 기다리는 몫은 그대로")
    void unknownNav() {
        for (Double nav : new Double[]{null, 0.0, -5.0, Double.NaN}) {
            Result r = ReturnShare.of(US, new Input(MON, nav, List.of(new Holding(30_000, false)), 80,
                    List.of(new Stop("AAA", day(10, 22), 5_000)), Map.of(day(10, 21), 100_000.0), 20));
            assertThat(r.riskPct()).as("nav " + nav).isNull();
            assertThat(r.gapPct()).isNull();
            assertThat(r.returnNowPct()).isNull();
            assertThat(r.waitingPct()).isCloseTo(5, offset(1e-9));
            assertThat(r.missing()).containsExactlyInAnyOrderEntriesOf(Map.of(ReturnShare.RISK, "순자산을 알 수 없음",
                    ReturnShare.GAP, "위험 비중을 알 수 없음", ReturnShare.RETURN_NOW, "차이를 알 수 없음"));
        }
    }

    @Test
    @DisplayName("달력이 모르는 해에 닿으면 멈춘다 — 휴장일을 추측해 금지 마지막 날을 지어내지 않음(2027 휴장일이 없는 달력의 12월 중순 스탑)")
    void unknownYearStops() {
        Input in = input(day(12, 17), 30_000, List.of(new Stop("005930", day(12, 16), 5_000)), Map.of(day(12, 15), 100_000.0));
        assertThatThrownBy(() -> ReturnShare.of(KR, in)).isInstanceOf(CalendarUnavailableException.class);
    }
}
