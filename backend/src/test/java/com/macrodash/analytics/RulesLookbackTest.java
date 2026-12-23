package com.macrodash.analytics;

import com.macrodash.analytics.RulesLookback.Cycle;
import com.macrodash.analytics.RulesLookback.Exit;
import com.macrodash.analytics.RulesLookback.Locked;
import com.macrodash.analytics.RulesLookback.ReversalDay;
import com.macrodash.analytics.RulesLookback.Selection;
import com.macrodash.analytics.RulesLookback.Trade;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * 한국 규칙 계좌 되돌아보기(ADR 0055)의 순수 계산 — 합성 자료만(종목 코드·가격은 지어낸 값).
 */
class RulesLookbackTest {

    /** 2026 천문연 공휴일 + 임시휴장 11-25(행 수로 세면 틀리는 날을 만들려고). */
    private static final KrxCalendar CAL = new KrxCalendar(Map.of(2026, KrxFixtures.kasiHolidays(2026)),
            List.of(LocalDate.of(2026, 11, 25)));
    private static final String INDEX = "900000";
    private static final LocalDate S1 = LocalDate.of(2026, 10, 30);   // 금 — 출발
    private static final LocalDate S2 = LocalDate.of(2026, 11, 2);    // 월 — 재선정
    private static final LocalDate S3 = LocalDate.of(2026, 11, 18);   // 수 — 재선정(진행 중)

    private static Selection selection(LocalDate date, String kind, List<String> targets) {
        return new Selection(date, kind, 15, 16, targets, 100.0, Map.of("수급 미달", 70, "재무 미달", 14), List.of(), List.of());
    }

    private static Trade buy(long id, String code, LocalDate day, int qty, double price) {
        return new Trade(id, code, true, null, day, day, qty, price);
    }

    private static Trade ruleSell(long id, String code, LocalDate decision, int qty, double price, String... reasons) {
        return new Trade(id, code, false, RulesLookback.exitOf("RULE", List.of(reasons)), decision, CAL.nextTradingDay(decision),
                qty, price);
    }

    private static Trade stop(long id, String code, LocalDate fill, int qty, double price) {
        return new Trade(id, code, false, Exit.STOP, fill, fill, qty, price);
    }

    @Test
    @DisplayName("주기 나누기와 귀속 — S < e ≤ 다음 S: 재선정일의 '후보 밖' 매도와 그날 장중 스탑은 끝나는 주기, 최근 주기부터, 마지막은 진행 중")
    void cyclesAndAttribution() {
        List<Selection> selections = List.of(selection(S3, "REBALANCE", List.of("100005")),
                selection(S1, "INITIAL", List.of("100001", "100002", "100003", "100004")), selection(S2, "REBALANCE", List.of("100002")));
        List<Trade> trades = List.of(
                buy(1, "100001", S1, 10, 100), buy(2, "100002", S1, 10, 100), buy(3, "100003", S1, 10, 100), buy(4, "100004", S1, 10, 100),
                ruleSell(5, "100001", S2, 10, 110, "OUT_OF_CANDIDATES"),               // 재선정일 S2 → 출발 주기
                stop(6, "100002", LocalDate.of(2026, 11, 9), 10, 90),                 // S2 주기
                stop(7, "100004", S3, 10, 95),                                        // S3 당일 장중 스탑 → S2 주기
                ruleSell(8, "100003", S3, 10, 120, "OUT_OF_CANDIDATES"),               // 재선정일 S3 → S2 주기
                buy(9, "100005", LocalDate.of(2026, 11, 19), 10, 50),
                stop(10, "100005", LocalDate.of(2026, 11, 20), 10, 46));              // S3 주기

        List<Cycle> cycles = RulesLookback.cycles(selections, trades, List.of(), Map.of(), CAL, INDEX);

        assertThat(cycles).extracting(Cycle::start).containsExactly(S3, S2, S1);
        assertThat(cycles).extracting(Cycle::ongoing).containsExactly(true, false, false);
        assertThat(cycles.get(0).end()).isNull();
        assertThat(cycles.get(1).end()).as("다음 선정의 전 거래일").isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(cycles.get(2).end()).as("출발 주기는 하루뿐").isEqualTo(S1);

        assertThat(cycles.get(2).exits().outOfCandidates()).isEqualTo(1);
        assertThat(cycles.get(2).exits().stop()).isZero();
        assertThat(cycles.get(1).exits().stop()).isEqualTo(2);
        assertThat(cycles.get(1).exits().outOfCandidates()).isEqualTo(1);
        assertThat(cycles.get(1).exits().stopDays()).containsExactly(Map.entry(LocalDate.of(2026, 11, 9), 1), Map.entry(S3, 1));
        assertThat(cycles.get(0).exits().stop()).isEqualTo(1);
        assertThat(cycles.get(0).exits().total()).isEqualTo(1);
        assertThat(cycles.get(0).selection().targets()).isEqualTo(1);
    }

    @Test
    @DisplayName("청산 사유 — 출처 STOP은 스탑, 수급 반전과 후보 밖을 함께 가지면 수급 반전, 사유가 없으면 그 밖")
    void exitReasons() {
        assertThat(RulesLookback.exitOf("STOP", List.of("OUT_OF_CANDIDATES"))).isEqualTo(Exit.STOP);
        assertThat(RulesLookback.exitOf("RULE", List.of("OUT_OF_CANDIDATES", "FLOWS_BOTH_NEGATIVE"))).isEqualTo(Exit.FLOWS_REVERSAL);
        assertThat(RulesLookback.exitOf("RULE", List.of("OUT_OF_CANDIDATES"))).isEqualTo(Exit.OUT_OF_CANDIDATES);
        assertThat(RulesLookback.exitOf("RULE", List.of())).isEqualTo(Exit.OTHER);
        assertThat(RulesLookback.exitOf("RULE", null)).isEqualTo(Exit.OTHER);
    }

    @Test
    @DisplayName("실현 손익 — 보유가 0이 된 뒤의 매수 체결가 수량 가중 평균 대비(손계산), 다시 산 뒤는 새 진입가, 진입 체결이 없으면 null")
    void realizedAgainstWeightedEntry() {
        List<Trade> trades = new ArrayList<>(List.of(
                buy(1, "100001", LocalDate.of(2026, 11, 3), 10, 100),
                buy(2, "100001", LocalDate.of(2026, 11, 4), 30, 120),     // 평균 (1000 + 3600) / 40 = 115
                stop(3, "100001", LocalDate.of(2026, 11, 9), 40, 103.5),  // 103.5 / 115 − 1 = −10%
                buy(4, "100001", LocalDate.of(2026, 11, 20), 5, 80),
                ruleSell(5, "100001", LocalDate.of(2026, 11, 23), 5, 88, "OUT_OF_CANDIDATES"),   // 88 / 80 − 1 = +10%
                ruleSell(6, "100009", LocalDate.of(2026, 11, 23), 5, 50, "OUT_OF_CANDIDATES"))); // 진입 없음

        Map<Long, Double> pnl = RulesLookback.realizedPct(trades);

        assertThat(pnl.get(3L)).isCloseTo(-10.0, within(1e-9));
        assertThat(pnl.get(5L)).isCloseTo(10.0, within(1e-9));
        assertThat(pnl).containsKey(6L);
        assertThat(pnl.get(6L)).isNull();

        List<Cycle> cycles = RulesLookback.cycles(List.of(selection(S2, "REBALANCE", List.of("100001"))), trades, List.of(),
                Map.of(), CAL, INDEX);
        RulesLookback.Stat outOfCandidates = cycles.get(0).realized().get(Exit.OUT_OF_CANDIDATES);
        assertThat(outOfCandidates.of()).isEqualTo(2);
        assertThat(outOfCandidates.n()).as("진입을 찾지 못한 매도는 값 없이 대상 수에만").isEqualTo(1);
        assertThat(outOfCandidates.median()).isCloseTo(10.0, within(1e-9));
        assertThat(cycles.get(0).realized().get(Exit.STOP).median()).isCloseTo(-10.0, within(1e-9));
        assertThat(cycles.get(0).realized()).doesNotContainKey(Exit.FLOWS_REVERSAL);
    }

    @org.junit.jupiter.api.Disabled("QA-1138 재현 — 다음 커밋에서 고침")
    @Test
    @DisplayName("QA-1138: 보유 중 액면분할·병합으로 매도 수량이 산 수량과 다르면 그 매도의 손익은 모름(null), 다시 산 뒤는 새 진입가로")
    void realizedIsUnknownWhenTheLedgerChangedTheHoldingBetweenFills() {
        List<Trade> split = List.of(
                buy(1, "100001", LocalDate.of(2026, 11, 3), 10, 100_000),
                stop(2, "100001", LocalDate.of(2026, 11, 9), 20, 50_000),          // 2대 1 분할 뒤 전량 — 실제 손익 0%
                buy(3, "100001", LocalDate.of(2026, 11, 20), 5, 50_000),
                stop(4, "100001", LocalDate.of(2026, 11, 24), 5, 55_000));         // 55,000 / 50,000 − 1 = +10%
        Map<Long, Double> afterSplit = RulesLookback.realizedPct(split);
        assertThat(afterSplit).containsKey(2L);
        assertThat(afterSplit.get(2L)).as("분할 뒤 매도").isNull();
        assertThat(afterSplit.get(4L)).isCloseTo(10.0, within(1e-9));

        List<Trade> merge = List.of(
                buy(1, "100001", LocalDate.of(2026, 11, 3), 10, 1_000),
                stop(2, "100001", LocalDate.of(2026, 11, 9), 1, 10_000),           // 10대 1 병합 뒤 전량
                buy(3, "100001", LocalDate.of(2026, 11, 20), 5, 10_000),
                stop(4, "100001", LocalDate.of(2026, 11, 24), 5, 9_000));          // 9,000 / 10,000 − 1 = −10%
        Map<Long, Double> afterMerge = RulesLookback.realizedPct(merge);
        assertThat(afterMerge).containsKey(2L);
        assertThat(afterMerge.get(2L)).as("병합 뒤 매도").isNull();
        assertThat(afterMerge.get(4L)).as("남은 추적 수량이 새 진입가에 섞이지 않음").isCloseTo(-10.0, within(1e-9));
    }

    @Test
    @DisplayName("그 뒤 사실 — N거래일 뒤는 달력으로 정한 날짜의 종가(행 수가 아님), 종가가 없으면 null, 목표·금지뿐·지수는 S 다음 거래일 → 주기 끝")
    void afterFactsUseCalendarDates() {
        LocalDate stopDay = LocalDate.of(2026, 11, 20);   // 금
        Map<String, Map<LocalDate, Double>> closes = new HashMap<>();
        TreeMap<LocalDate, Double> a = new TreeMap<>();
        a.put(stopDay, 100.0);
        a.put(LocalDate.of(2026, 11, 23), 101.0);
        a.put(LocalDate.of(2026, 11, 24), 102.0);
        a.put(LocalDate.of(2026, 11, 25), 999.0);   // 임시휴장일에 잘못 들어간 행 — 행 수로 세면 다섯째가 11-27
        a.put(LocalDate.of(2026, 11, 26), 103.0);
        a.put(LocalDate.of(2026, 11, 27), 104.0);
        a.put(LocalDate.of(2026, 11, 30), 110.0);   // 달력으로 5거래일 뒤(11-25 휴장)
        closes.put("100001", a);
        // 목표·금지뿐·지수: S2 다음 거래일(11-03) → 주기 끝(11-17)
        closes.put("100002", Map.of(LocalDate.of(2026, 11, 3), 50.0, LocalDate.of(2026, 11, 17), 55.0));
        closes.put("100003", Map.of(LocalDate.of(2026, 11, 3), 40.0, LocalDate.of(2026, 11, 17), 30.0));
        closes.put("100004", Map.of(LocalDate.of(2026, 11, 3), 20.0));   // 끝 종가 없음
        closes.put("100006", Map.of(LocalDate.of(2026, 11, 3), 10.0, LocalDate.of(2026, 11, 17), 12.0));
        closes.put(INDEX, Map.of(LocalDate.of(2026, 11, 3), 200.0, LocalDate.of(2026, 11, 17), 210.0));

        Selection s2 = new Selection(S2, "REBALANCE", 25, 10, List.of("100002", "100003", "100004"), 40.0, null,
                List.of(new Locked("100006", LocalDate.of(2026, 11, 27)), new Locked("100007", LocalDate.of(2026, 11, 20))),
                List.of("100006"));
        List<Trade> trades = List.of(buy(1, "100001", LocalDate.of(2026, 11, 10), 10, 120), stop(2, "100001", stopDay, 10, 100));
        List<Cycle> cycles = RulesLookback.cycles(List.of(s2, selection(LocalDate.of(2026, 12, 1), "REBALANCE", List.of())),
                trades, List.of(), closes, CAL, INDEX);
        Cycle cycle = cycles.get(1);

        assertThat(cycle.stopped()).hasSize(1);
        assertThat(cycle.stopped().get(0).afterShortPct()).as("11-30 종가 110 / 100").isCloseTo(10.0, within(1e-9));
        assertThat(cycle.stopped().get(0).afterLongPct()).as("10거래일 뒤(12-07) 종가 없음").isNull();
        assertThat(cycle.after().stoppedShort().n()).isEqualTo(1);
        assertThat(cycle.after().stoppedLong().n()).isZero();
        assertThat(cycle.after().stoppedLong().of()).isEqualTo(1);
        assertThat(cycle.after().stoppedLong().median()).isNull();

        // 이 주기는 12-01 선정 전까지 — 주기 끝 11-30. 그 끝 종가는 목표 종목에 없음
        Selection closed = new Selection(S2, "REBALANCE", 25, 10, List.of("100002", "100003", "100004"), 40.0, null,
                s2.lockedOut(), List.of("100006"));
        List<Cycle> fixed = RulesLookback.cycles(List.of(closed, selection(LocalDate.of(2026, 11, 18), "REBALANCE", List.of())),
                List.of(), List.of(), closes, CAL, INDEX);
        Cycle c = fixed.get(1);
        assertThat(c.after().from()).isEqualTo(LocalDate.of(2026, 11, 3));
        assertThat(c.after().to()).isEqualTo(LocalDate.of(2026, 11, 17));
        assertThat(c.after().targets().of()).isEqualTo(3);
        assertThat(c.after().targets().n()).as("끝 종가가 없는 종목은 빠짐").isEqualTo(2);
        assertThat(c.after().targets().mean()).as("(+10% + −25%) / 2").isCloseTo(-7.5, within(1e-9));
        assertThat(c.after().targets().median()).isCloseTo(-7.5, within(1e-9));
        assertThat(c.after().lockOnly().median()).isCloseTo(20.0, within(1e-9));
        assertThat(c.after().index()).isCloseTo(5.0, within(1e-9));
        assertThat(c.lockOnly()).singleElement().satisfies(row -> {
            assertThat(row.code()).isEqualTo("100006");
            assertThat(row.until()).isEqualTo(LocalDate.of(2026, 11, 27));
            assertThat(row.changePct()).isCloseTo(20.0, within(1e-9));
        });
    }

    @Test
    @DisplayName("진행 중 주기와 하루뿐인 주기의 그 뒤 사실(목표·금지뿐·지수)은 null — 0으로 채우지 않음")
    void ongoingAndSingleSessionHaveNoWindow() {
        Map<String, Map<LocalDate, Double>> closes = Map.of("100001", Map.of(S1, 10.0, S2, 11.0, LocalDate.of(2026, 11, 3), 12.0),
                INDEX, Map.of(S1, 10.0, S2, 11.0, LocalDate.of(2026, 11, 3), 12.0));
        List<Cycle> cycles = RulesLookback.cycles(List.of(selection(S1, "INITIAL", List.of("100001")),
                selection(S2, "REBALANCE", List.of("100001"))), List.of(), List.of(), closes, CAL, INDEX);

        Cycle ongoing = cycles.get(0);
        assertThat(ongoing.ongoing()).isTrue();
        assertThat(ongoing.after().to()).isNull();
        assertThat(ongoing.after().index()).isNull();
        assertThat(ongoing.after().targets().n()).isZero();
        assertThat(ongoing.after().targets().mean()).isNull();

        Cycle single = cycles.get(1);
        assertThat(single.end()).isEqualTo(S1);
        assertThat(single.after().from()).isEqualTo(S2);
        assertThat(single.after().index()).as("시작일 다음 거래일이 주기 끝보다 뒤").isNull();
        assertThat(single.after().targets().median()).isNull();
    }

    @Test
    @DisplayName("재진입 금지 — 금지 수·금지뿐 수·가장 먼저/늦게 풀리는 날·빈 자리(한도 − 목표), 칸이 없던 결정은 null")
    void lockoutFacts() {
        Selection s = new Selection(S3, "REBALANCE", 25, 10, List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10"), 40.0,
                Map.of("재진입 금지", 7), List.of(new Locked("A", LocalDate.of(2026, 12, 4)), new Locked("B", LocalDate.of(2026, 12, 21)),
                new Locked("C", LocalDate.of(2026, 12, 7))), List.of("A", "C"));
        Cycle cycle = RulesLookback.cycles(List.of(s), List.of(), List.of(), Map.of(), CAL, INDEX).get(0);

        assertThat(cycle.lockout().locked()).isEqualTo(3);
        assertThat(cycle.lockout().lockOnly()).isEqualTo(2);
        assertThat(cycle.lockout().firstRelease()).isEqualTo(LocalDate.of(2026, 12, 4));
        assertThat(cycle.lockout().lastRelease()).isEqualTo(LocalDate.of(2026, 12, 21));
        assertThat(cycle.lockout().openSlots()).isEqualTo(15);
        assertThat(cycle.selection().exclusionCounts()).containsEntry("재진입 금지", 7);

        Selection bare = new Selection(S3, "REBALANCE", null, null, null, null, null, null, null);
        Cycle empty = RulesLookback.cycles(List.of(bare), List.of(), List.of(), Map.of(), CAL, INDEX).get(0);
        assertThat(empty.selection().targets()).isNull();
        assertThat(empty.selection().exclusionCounts()).isNull();
        assertThat(empty.lockout().locked()).isNull();
        assertThat(empty.lockout().lockOnly()).isNull();
        assertThat(empty.lockout().openSlots()).isNull();
        assertThat(empty.after().targets()).isNull();
        assertThat(empty.after().lockOnly()).isNull();
        assertThat(empty.lockOnly()).isEmpty();
    }

    @Test
    @DisplayName("수급 반전 — 해당한 날(종목·날)을 세고, 그 결정의 수급 반전 매도가 체결됐는지, 다음 재선정일의 것은 끝나는 주기로")
    void reversalDays() {
        List<ReversalDay> days = List.of(new ReversalDay(LocalDate.of(2026, 11, 5), "100001"),
                new ReversalDay(LocalDate.of(2026, 11, 6), "100002"), new ReversalDay(S3, "100003"),
                new ReversalDay(S2, "100009"));   // S2 당일 = 출발 주기
        List<Trade> trades = List.of(buy(1, "100001", S1, 1, 10), buy(2, "100003", S1, 1, 10),
                ruleSell(3, "100001", LocalDate.of(2026, 11, 5), 1, 9, "FLOWS_BOTH_NEGATIVE"),
                ruleSell(4, "100003", S3, 1, 9, "OUT_OF_CANDIDATES", "FLOWS_BOTH_NEGATIVE"));
        List<Cycle> cycles = RulesLookback.cycles(List.of(selection(S1, "INITIAL", List.of()), selection(S2, "REBALANCE", List.of()),
                selection(S3, "REBALANCE", List.of())), trades, days, Map.of(), CAL, INDEX);

        assertThat(cycles.get(1).reversal().days()).isEqualTo(3);
        assertThat(cycles.get(1).reversal().sold()).isEqualTo(2);
        assertThat(cycles.get(1).exits().flowsReversal()).isEqualTo(2);
        assertThat(cycles.get(1).exits().outOfCandidates()).as("두 사유를 함께 가진 매도는 수급 반전으로 한 번").isZero();
        assertThat(cycles.get(2).reversal().days()).isEqualTo(1);
        assertThat(cycles.get(2).reversal().sold()).isZero();
        assertThat(cycles.get(0).reversal().days()).isZero();
    }

    @Test
    @DisplayName("최근 12주기까지, 같은 날짜의 선정은 하나, 선정이 없으면 빈 목록, 달력이 모르는 해는 null(던지지 않음)")
    void limitsAndUnknownYear() {
        List<Selection> many = new ArrayList<>();
        LocalDate day = LocalDate.of(2026, 1, 5);
        for (int i = 0; i < 14; i++) {
            many.add(selection(day, "REBALANCE", List.of()));
            day = CAL.addTradingDays(day, 10);
        }
        many.add(selection(many.get(13).date(), "REBALANCE", List.of("X")));
        List<Cycle> cycles = RulesLookback.cycles(many, List.of(), List.of(), Map.of(), CAL, INDEX);
        assertThat(cycles).hasSize(RulesLookback.MAX_CYCLES);
        assertThat(cycles.get(0).start()).isEqualTo(many.get(13).date());
        assertThat(cycles.get(0).selection().targets()).as("같은 날짜는 뒤의 것").isEqualTo(1);
        assertThat(RulesLookback.cycles(List.of(), List.of(), List.of(), Map.of(), CAL, INDEX)).isEmpty();

        KrxCalendar only2026 = new KrxCalendar(Map.of(2026, KrxFixtures.kasiHolidays(2026)), List.of());
        LocalDate late = LocalDate.of(2026, 12, 28);
        Map<String, Map<LocalDate, Double>> closes = Map.of("100001", Map.of(late, 10.0));
        List<Cycle> lateCycles = RulesLookback.cycles(List.of(selection(LocalDate.of(2026, 12, 1), "REBALANCE", List.of())),
                List.of(buy(1, "100001", LocalDate.of(2026, 12, 2), 1, 10), stop(2, "100001", late, 1, 9)), List.of(), closes,
                only2026, INDEX);
        assertThat(lateCycles.get(0).stopped().get(0).afterShortPct()).isNull();
        assertThat(lateCycles.get(0).stopped().get(0).realizedPct()).isCloseTo(-10.0, within(1e-9));
    }
}
