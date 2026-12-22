package com.macrodash.analytics;

import com.macrodash.analytics.ContentAge.Rule;
import com.macrodash.analytics.ContentAge.State;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 자료 날짜의 기한과 판정(ADR 0061) — 기다리는 날짜의 경계(시각·주말·휴장·조기 폐장), 모르는 것의 처리, QA-1054의 재현과 평소 모습. */
class ContentAgeTest {

    private static final TradingCalendar US = UsMarketCalendar.CALENDAR;
    /** 2026년만 아는 한국 달력 — 성탄절(금)만 넣었고 연말휴장은 12-31(목). */
    private static final TradingCalendar KR = new KrxCalendar(Map.of(2026, List.of(LocalDate.of(2026, 12, 25))), List.of());
    private static final Rule US_CLOSE = Rule.dueAfterDays(1, LocalTime.of(1, 0));
    private static final Rule KR_CLOSE = Rule.dueAfterDays(0, LocalTime.of(23, 30));
    private static final Rule FSC = Rule.dueNextSession(LocalTime.of(19, 0));

    private static Instant at(String offsetDateTime) {
        return OffsetDateTime.parse(offsetDateTime).toInstant();
    }

    private static State judge(Rule rule, String now, String latest, TradingCalendar calendar) {
        return ContentAge.judge(ContentAge.date(latest), ContentAge.expected(rule, at(now), calendar));
    }

    @Test
    @DisplayName("QA-1054: 2026-12-16 15:17 KST에 받은 종가의 끝 봉이 12-14면 멈춘 것 — 기다리는 세션은 12-15")
    void qa1054IsAged() {
        assertThat(ContentAge.expected(US_CLOSE, at("2026-12-16T15:17:00+09:00"), US)).isEqualTo("2026-12-15");
        assertThat(judge(US_CLOSE, "2026-12-16T15:17:00+09:00", "2026-12-14", US)).isEqualTo(State.AGED);
        assertThat(judge(US_CLOSE, "2026-12-16T15:17:00+09:00", "2026-12-15", US)).isEqualTo(State.OK);
    }

    @ParameterizedTest(name = "{0} 끝 봉 {1}")
    @CsvSource({
            // 평소 뉴욕 20시 뒤 한두 시간 끝 봉이 빠지는 시간
            "2026-12-16T11:17:00+09:00, 2026-12-14",
            "2026-12-16T00:59:59-05:00, 2026-12-14",
            // 주말과 월요일 낮 — 금요일 봉
            "2026-12-19T23:00:00-05:00, 2026-12-18",
            "2026-12-21T12:00:00-05:00, 2026-12-18",
            // 추수감사절(11-26)과 그다음 조기 폐장일(11-27) 밤
            "2026-11-27T02:00:00-05:00, 2026-11-25",
            "2026-11-27T20:30:00-05:00, 2026-11-25",
            "2026-11-28T00:30:00-05:00, 2026-11-25",
            // 성탄 전야 조기 폐장(12-24)과 성탄절
            "2026-12-24T22:00:00-05:00, 2026-12-23",
            "2026-12-25T12:00:00-05:00, 2026-12-24",
            "2026-12-28T12:00:00-05:00, 2026-12-24",
    })
    @DisplayName("평소의 끝 봉 후퇴·주말·휴장일·조기 폐장 밤은 멈춘 것이 아니다")
    void normalDaysAreOk(String now, String latest) {
        assertThat(judge(US_CLOSE, now, latest, US)).isEqualTo(State.OK);
    }

    @Test
    @DisplayName("미국 종가의 기한은 다음 달력일 뉴욕 01:00 — 그 순간부터 그 세션을 기다리고, 서머타임 전환 앞뒤에도 벽시계 시각이다")
    void usDeadlineEdge() {
        assertThat(ContentAge.expected(US_CLOSE, at("2026-12-16T00:59:59-05:00"), US)).isEqualTo("2026-12-14");
        assertThat(ContentAge.expected(US_CLOSE, at("2026-12-16T01:00:00-05:00"), US)).isEqualTo("2026-12-15");
        assertThat(ContentAge.expected(US_CLOSE, at("2026-12-19T01:00:00-05:00"), US)).isEqualTo("2026-12-18");
        assertThat(ContentAge.expected(US_CLOSE, at("2026-10-30T01:00:00-04:00"), US)).isEqualTo("2026-10-29");
        assertThat(ContentAge.expected(US_CLOSE, at("2026-11-03T01:00:00-05:00"), US)).isEqualTo("2026-11-02");
    }

    @Test
    @DisplayName("한국 종가는 거래일 당일 23:30 KST, 금융위 시세는 다음 거래일 19:00 KST까지")
    void koreanDeadlines() {
        assertThat(ContentAge.expected(KR_CLOSE, at("2026-12-22T23:29:59+09:00"), KR)).isEqualTo("2026-12-21");
        assertThat(ContentAge.expected(KR_CLOSE, at("2026-12-22T23:30:00+09:00"), KR)).isEqualTo("2026-12-22");
        assertThat(ContentAge.expected(KR_CLOSE, at("2026-12-25T23:59:00+09:00"), KR)).isEqualTo("2026-12-24");

        assertThat(ContentAge.expected(FSC, at("2026-12-22T18:59:59+09:00"), KR)).isEqualTo("2026-12-18");
        assertThat(ContentAge.expected(FSC, at("2026-12-22T19:00:00+09:00"), KR)).isEqualTo("2026-12-21");
        // 12-24(목)의 시세는 성탄절과 주말을 지난 12-28(월) 19:00까지 기다립니다.
        assertThat(ContentAge.expected(FSC, at("2026-12-28T18:00:00+09:00"), KR)).isEqualTo("2026-12-23");
        assertThat(ContentAge.expected(FSC, at("2026-12-28T19:00:00+09:00"), KR)).isEqualTo("2026-12-24");
    }

    @Test
    @DisplayName("FRED 일별은 마지막으로 끝난 세션보다 4세션 이상 뒤질 때만 멈춘 것 — 3세션은 채권 휴장이 낀 평소")
    void sessionsBehind() {
        Rule fred = Rule.sessionsBehind(4);
        String friday = "2026-12-18T17:00:00-05:00";                 // 끝난 세션 12-18(금)
        assertThat(judge(fred, friday, "2026-12-15", US)).isEqualTo(State.OK);
        assertThat(judge(fred, friday, "2026-12-14", US)).isEqualTo(State.AGED);
    }

    @Test
    @DisplayName("묵은 날 수는 넘을 때만 멈춘 것이고, 오늘은 달력의 시간대로 센다")
    void daysOld() {
        Rule weekly = Rule.olderThanDays(11);
        String lateNewYork = "2026-12-22T23:00:00-05:00";            // 서울은 이미 12-23
        assertThat(judge(weekly, lateNewYork, "2026-12-11", US)).isEqualTo(State.OK);
        assertThat(judge(weekly, lateNewYork, "2026-12-10", US)).isEqualTo(State.AGED);
    }

    @Test
    @DisplayName("공휴일 목록이 없는 해·달력 없음·읽을 수 없는 날짜는 UNKNOWN — 멈췄다고도 정상이라고도 하지 않는다")
    void unknown() {
        assertThat(ContentAge.expected(KR_CLOSE, at("2027-01-05T23:40:00+09:00"), KR)).isNull();
        assertThat(judge(KR_CLOSE, "2027-01-05T23:40:00+09:00", "2020-01-02", KR)).isEqualTo(State.UNKNOWN);
        assertThat(judge(US_CLOSE, "2026-12-16T15:17:00+09:00", "2020-01-02", null)).isEqualTo(State.UNKNOWN);
        TradingCalendar broken = new KrxCalendar(Map.of(2026, LocalDate.of(2026, 10, 1).datesUntil(LocalDate.of(2026, 12, 23)).toList()), List.of());
        assertThat(judge(KR_CLOSE, "2026-12-22T12:00:00+09:00", "2020-01-02", broken)).as("거래일을 찾지 못하는 달력").isEqualTo(State.UNKNOWN);
        for (String text : new String[]{null, "", "2026-12", "20261215", "2026-13-01T00:00", "모름모름모름모름모름"}) {
            assertThat(judge(US_CLOSE, "2026-12-16T15:17:00+09:00", text, US)).as("%s", text).isEqualTo(State.UNKNOWN);
        }
        assertThat(ContentAge.date("2026-12-15T00:00:00-05:00")).isEqualTo("2026-12-15");
    }

    @Test
    @DisplayName("연말에도 다음 해 한국 공휴일을 묻지 않는다 — 12-31(연말휴장)에 12-30을 기다림")
    void yearEndDoesNotLookAhead() {
        assertThat(ContentAge.expected(KR_CLOSE, at("2026-12-31T23:50:00+09:00"), KR)).isEqualTo("2026-12-30");
        assertThat(ContentAge.expected(FSC, at("2026-12-31T23:50:00+09:00"), KR)).isEqualTo("2026-12-29");
    }

    @Test
    @DisplayName("묶음의 날짜는 가장 많은 날짜, 같은 수면 새 날짜 — 한두 종목의 거래정지가 전체를 멈춘 것으로 만들지 않는다")
    void modal() {
        assertThat(ContentAge.modal(Map.of("2026-12-15", 600, "2026-12-14", 4))).isEqualTo("2026-12-15");
        assertThat(ContentAge.modal(Map.of("2026-12-15", 4, "2026-12-14", 600))).isEqualTo("2026-12-14");
        assertThat(ContentAge.modal(Map.of("2026-12-15", 2, "2026-12-14", 2))).isEqualTo("2026-12-15");
        assertThat(ContentAge.modal(Map.of())).isNull();
    }
}
