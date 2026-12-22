package com.macrodash.feature.paper;

import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.read.StoreReader;
import com.macrodash.store.PaperStore.SettingsRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 다른 기능에 내주는 두 시장의 달력({@link MarketCalendars}) — 정기 작업·화면 조회와 같은 길로 열어, 한국 휴장(공휴일 저장본·설정의 임시휴장)이 그대로 드는지 봅니다. */
class MarketCalendarsTest {

    /** 2026-10-09(금) — 한글날: KRX 휴장, 미국 거래일. */
    private static final LocalDate HANGUL_DAY = LocalDate.of(2026, 10, 9);
    /** 2026-11-26(목) — 추수감사절: 미국 휴장, KRX 거래일. */
    private static final LocalDate THANKSGIVING = LocalDate.of(2026, 11, 26);

    private FakePaperStore store;
    private MarketCalendars calendars;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        StoreReader reader = PaperFixtures.quietReader();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026, 2027));
        calendars = new MarketCalendars(new PaperMarkets(store, reader));
    }

    @Test
    @DisplayName("두 시장의 휴장이 섞이지 않는다 — 한글날은 한국만, 추수감사절은 미국만 휴장")
    void holidaysOfEachMarket() {
        assertThat(calendars.kr().isTradingDay(HANGUL_DAY)).isFalse();
        assertThat(calendars.us().isTradingDay(HANGUL_DAY)).isTrue();
        assertThat(calendars.kr().isTradingDay(THANKSGIVING)).isTrue();
        assertThat(calendars.us().isTradingDay(THANKSGIVING)).isFalse();
    }

    @Test
    @DisplayName("설정에 임시휴장을 넣으면 다음에 여는 한국 달력부터 휴장이다 — 미국 달력은 그대로")
    void extraClosuresFromSettings() {
        LocalDate day = LocalDate.of(2026, 11, 30);
        assertThat(calendars.kr().isTradingDay(day)).isTrue();

        ObjectNode body = PaperFixtures.MAPPER.createObjectNode();
        body.putObject("kr").putObject("calendar").putArray("extraClosures").add(day.toString());
        store.settings = new SettingsRow(1, body, Instant.EPOCH);

        assertThat(calendars.kr().isTradingDay(day)).isFalse();
        assertThat(calendars.us().isTradingDay(day)).isTrue();
    }

    @Test
    @DisplayName("공휴일 목록이 없는 해의 한국 날짜는 지어내지 않고 '모름' 예외를 던진다")
    void unknownYearIsNotGuessed() {
        assertThatThrownBy(() -> calendars.kr().isTradingDay(LocalDate.of(2029, 3, 5))).isInstanceOf(CalendarUnavailableException.class);
    }
}
