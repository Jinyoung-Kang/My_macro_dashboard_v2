package com.macrodash.feature.paper;

import com.macrodash.analytics.TradingCalendar;
import org.springframework.stereotype.Component;

/**
 * 두 시장의 거래일 달력을 다른 기능에 내주는 창 — 달력을 새로 만들지 않고 정기 작업·화면 조회와 같은 길({@link PaperMarkets#open})로 엽니다.
 * 그래서 한국 달력에는 공휴일 저장본과 설정의 임시휴장이 그대로 들어 있습니다.
 *
 * <p>부를 때마다 그때의 저장본·설정으로 새로 엽니다(수집은 깨우지 않음) — 판정 한 번에 한 벌을 받아 쓰세요. 한국 달력은 공휴일 목록이 없는 해를 물으면
 * {@link com.macrodash.analytics.CalendarUnavailableException}을 던집니다({@link TradingCalendar}의 '모르는 날').
 */
@Component
public class MarketCalendars {

    private final PaperMarkets markets;

    MarketCalendars(PaperMarkets markets) {
        this.markets = markets;
    }

    /** 미국(NYSE) 달력. */
    public TradingCalendar us() {
        return calendar(UsPaperMarket.INSTANCE.code());
    }

    /** 한국(KRX) 달력. */
    public TradingCalendar kr() {
        return calendar(KrPaperMarket.INSTANCE.code());
    }

    private TradingCalendar calendar(String market) {
        return markets.open(markets.of(market).orElseThrow()).calendar();
    }
}
