package com.macrodash.analytics;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * COT 백테스트의 수익률 시작점 — QA-012, QA-013.
 *
 * <p>QA-012: COT 기준일은 화요일이고 공시는 금요일입니다. 화요일 종가부터 수익률을 재면, 공시 전
 * 사흘(수·목·금)의 움직임을 "신호를 보고 들어간 결과"로 셉니다 — 미래 정보입니다.
 *
 * <p>QA-013: 가격 이력이 시작되기 전의 신호는 첫 가격일로 당겨 계산됐습니다(`ceilingEntry`).
 * 2024-08의 신호가 2024-10-09 종가에서 출발한 수익률로 집계됩니다.
 */
class CotBacktestQaTest {

    /** 2020-01-07(화)부터 주간 60개. 마지막 하나만 극단 롱. */
    private static List<LocalDate> tuesdays() {
        List<LocalDate> dates = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            dates.add(LocalDate.of(2020, 1, 7).plusWeeks(i));
        }
        return dates;
    }

    private static List<Double> netWithLastExtreme() {
        List<Double> net = new ArrayList<>();
        for (int i = 0; i < 59; i++) {
            net.add(100.0 - i);   // 줄곧 내려가 앞쪽에는 극단 롱이 없음
        }
        net.add(10_000.0);
        return net;
    }

    @Test
    @DisplayName("QA-012: 수익률은 공시(금) 다음 거래일 종가에서 출발한다")
    void entryAfterRelease() {
        List<LocalDate> dates = tuesdays();
        LocalDate asOf = dates.get(59);                        // 2021-02-23(화)
        TreeMap<LocalDate, Double> prices = new TreeMap<>();
        prices.put(asOf, 100.0);                               // 화: 기준일
        prices.put(asOf.plusDays(1), 150.0);                   // 수~금: 공시 전에 이미 오름
        prices.put(asOf.plusDays(3), 150.0);                   // 금: 공시일
        prices.put(asOf.plusDays(6), 150.0);                   // 다음 월: 진입
        prices.put(asOf.plusDays(28), 160.0);
        prices.put(asOf.plusDays(6 + 28), 165.0);              // 진입 4주 뒤

        List<CotExtremes.Event> events =
                CotExtremes.findEvents(dates, netWithLastExtreme(), prices, 20, 95, 5, 4);

        CotExtremes.Event last = events.get(events.size() - 1);
        assertThat(last.date()).isEqualTo(asOf);
        assertThat(last.forwardReturns().get("4w"))
                .as("150 → 165. 화요일 100에서 재면 +60%%로 부풀려짐")
                .isEqualTo(10.0, within(1e-9));
    }

    @Test
    @DisplayName("QA-013: 가격 이력이 시작되기 전의 신호는 수익률을 모른다(null)")
    void signalBeforePriceHistoryIsUnknown() {
        TreeMap<LocalDate, Double> prices = new TreeMap<>();
        LocalDate first = LocalDate.of(2024, 10, 9);
        for (int i = 0; i < 200; i++) {
            prices.put(first.plusDays(i), 100.0 + i);
        }

        assertThat(ForwardReturns.forwardReturn(prices, LocalDate.of(2024, 8, 13), 13))
                .as("8월 신호를 10-09 종가에서 출발시키면 안 됨")
                .isNull();
    }

    /** 2025년 가을 연방정부 셧다운과 그해 연말 휴무로 늦게 공시된 주(기준일 → 공시일) — CFTC 특별 공지 2025-12-09, 12-23 기준분은 12-19 공지. */
    private static final Map<LocalDate, LocalDate> LATE_2025 = Map.ofEntries(
            late("2025-09-30", "2025-11-19"), late("2025-10-07", "2025-11-21"), late("2025-10-14", "2025-11-25"),
            late("2025-10-21", "2025-12-02"), late("2025-10-28", "2025-12-05"), late("2025-11-04", "2025-12-09"),
            late("2025-11-10", "2025-12-10"), late("2025-11-18", "2025-12-12"), late("2025-11-25", "2025-12-15"),
            late("2025-12-02", "2025-12-17"), late("2025-12-09", "2025-12-19"), late("2025-12-16", "2025-12-23"),
            late("2025-12-23", "2025-12-31"));

    private static Map.Entry<LocalDate, LocalDate> late(String asOf, String release) {
        return Map.entry(LocalDate.parse(asOf), LocalDate.parse(release));
    }

    @Test
    @Disabled("QA-1166 재현 — 늦게 공시된 주도 기준일 4일 뒤에서 출발한다")
    @DisplayName("QA-1166: 늦게 공시된 주는 공시 다음 날부터, 제때 공시된 주는 기준일 4일 뒤부터 출발한다")
    void entryWaitsForLateReleases() {
        LATE_2025.forEach((asOf, release) ->
                assertThat(CotExtremes.entryDate(asOf)).as(asOf.toString()).isEqualTo(release.plusDays(1)));
        assertThat(CotExtremes.entryDate(LocalDate.of(2025, 9, 23))).as("셧다운 직전 주").isEqualTo(LocalDate.of(2025, 9, 27));
        assertThat(CotExtremes.entryDate(LocalDate.of(2026, 1, 6))).as("따라잡은 뒤").isEqualTo(LocalDate.of(2026, 1, 10));
        assertThat(CotExtremes.entryDate(LocalDate.of(2026, 12, 14))).as("주 2회").isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    @Disabled("QA-1166 재현 — 늦게 공시된 주도 기준일 4일 뒤에서 출발한다")
    @DisplayName("QA-1166: 공시가 밀린 사이의 움직임은 신호의 성과도, 비교 기준 '아무 때나'의 성과도 아니다")
    void moveBeforeALateReleaseIsNotCounted() {
        List<LocalDate> dates = new ArrayList<>();
        for (int i = 59; i >= 0; i--) {
            dates.add(LocalDate.of(2025, 10, 14).minusWeeks(i));
        }
        TreeMap<LocalDate, Double> prices = new TreeMap<>();
        for (LocalDate day = LocalDate.of(2025, 10, 14); day.isBefore(LocalDate.of(2026, 2, 1)); day = day.plusDays(1)) {
            // 10-14 기준분은 11-25(화)에 공시 — 그날까지 100, 다음 날부터 200, 그 4주 뒤(12-24)부터 220.
            prices.put(day, !day.isAfter(LocalDate.of(2025, 11, 25)) ? 100.0 : day.isBefore(LocalDate.of(2025, 12, 24)) ? 200.0 : 220.0);
        }

        List<CotExtremes.Event> events = CotExtremes.findEvents(dates, netWithLastExtreme(), prices, 20, 95, 5, 4);

        assertThat(events.getLast().date()).isEqualTo(LocalDate.of(2025, 10, 14));
        assertThat(events.getLast().forwardReturns().get("4w"))
                .as("200 → 220. 10-18에서 재면 100 → 100이라 0%").isEqualTo(10.0, within(1e-9));
        assertThat(CotExtremes.baseline(List.of(LocalDate.of(2025, 10, 14)), prices, 4).mean()).isEqualTo(10.0, within(1e-9));
    }
}
