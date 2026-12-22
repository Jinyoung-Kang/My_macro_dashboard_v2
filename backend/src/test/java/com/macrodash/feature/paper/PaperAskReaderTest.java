package com.macrodash.feature.paper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 문답이 읽는 통로의 자리(ADR 0059, 계약 커밋) — 만들기 전에는 모두 빈 값입니다(null이 아님). */
class PaperAskReaderTest {

    @Test
    @DisplayName("두 시장 모두 빈 목록·빈 값을 준다")
    void emptyUntilBuilt() {
        PaperAskReader reader = new PaperAskReader();
        for (String market : new String[]{"US", "KR"}) {
            assertThat(reader.decisions(market)).isEmpty();
            assertThat(reader.intraday(market)).isEmpty();
            assertThat(reader.holdings(market)).isEmpty();
            assertThat(reader.conditions(market)).isEmpty();
            assertThat(reader.review(market)).isEmpty();
            assertThat(reader.briefing(market)).isEmpty();
            assertThat(reader.orders(market)).isEmpty();
            assertThat(reader.fills(market)).isEmpty();
            assertThat(reader.status(market)).isEmpty();
            assertThat(reader.briefingMessage(market)).isEmpty();
        }
    }
}
