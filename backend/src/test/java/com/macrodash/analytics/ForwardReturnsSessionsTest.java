package com.macrodash.analytics;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/** 거래일로 세는 수익률(국면 전환 뒤의 움직임) — 출발은 기준일보다 뒤인 첫 종가, 끝은 저장된 종가로 n번째. */
class ForwardReturnsSessionsTest {

    /** 지어낸 종가 — 1월 1일(휴장)과 주말이 빠져 있습니다. */
    private static TreeMap<LocalDate, Double> prices() {
        TreeMap<LocalDate, Double> prices = new TreeMap<>();
        prices.put(LocalDate.of(2026, 12, 30), 100.0);
        prices.put(LocalDate.of(2026, 12, 31), 200.0);
        prices.put(LocalDate.of(2027, 1, 4), 210.0);
        prices.put(LocalDate.of(2027, 1, 5), 190.0);
        return prices;
    }

    @Test
    @DisplayName("출발일은 기준일 당일이 아니라 다음 종가 — 휴장일을 건너뛴다")
    void entryIsStrictlyAfter() {
        assertThat(ForwardReturns.sessionEntry(prices(), LocalDate.of(2026, 12, 30))).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(ForwardReturns.sessionEntry(prices(), LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 4));
    }

    @Test
    @DisplayName("뒤의 종가가 없거나 이력이 기준일보다 한참 뒤에 시작하면 출발일을 모른다(QA-013과 같은 규칙)")
    void unknownEntry() {
        assertThat(ForwardReturns.sessionEntry(prices(), LocalDate.of(2027, 1, 5))).isNull();
        assertThat(ForwardReturns.sessionEntry(new TreeMap<>(), LocalDate.of(2027, 1, 5))).isNull();
        assertThat(ForwardReturns.sessionEntry(prices(), LocalDate.of(2026, 12, 23))).isEqualTo(LocalDate.of(2026, 12, 30));
        assertThat(ForwardReturns.sessionEntry(prices(), LocalDate.of(2026, 12, 22))).isNull();
    }

    @Test
    @DisplayName("n번째 종가까지의 수익률 — 달력이 아니라 저장된 종가로 세고, 아직 지나지 않았으면 null")
    void countsStoredCloses() {
        LocalDate entry = LocalDate.of(2026, 12, 31);
        assertThat(ForwardReturns.sessionReturn(prices(), entry, 1)).isEqualTo(5.0, within(1e-9));
        assertThat(ForwardReturns.sessionReturn(prices(), entry, 2)).isEqualTo(-5.0, within(1e-9));
        assertThat(ForwardReturns.sessionReturn(prices(), entry, 3)).isNull();
        assertThat(ForwardReturns.sessionReturn(prices(), null, 1)).isNull();
    }
}
