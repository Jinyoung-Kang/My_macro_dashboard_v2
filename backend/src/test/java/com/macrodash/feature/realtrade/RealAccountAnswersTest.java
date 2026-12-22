package com.macrodash.feature.realtrade;

import com.macrodash.support.AccountAnswerSource.Card;
import com.macrodash.support.AccountAnswerSource.State;
import com.macrodash.support.AccountAnswerSource.Topic;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** 계좌 카드(ADR 0060)의 자리 — 꺼져 있으면 OFF, 켜져 있으면 읽는 코드가 아직 없어 UNAVAILABLE이고 어느 쪽이든 값이 없습니다. */
class RealAccountAnswersTest {

    @Test
    @DisplayName("스위치가 꺼지면 다섯 주제 모두 OFF, 켜지면 UNAVAILABLE — 값·기준 시각은 비고 제목·까닭·화면 경로만 있다")
    void carriesNoValues() {
        for (boolean enabled : new boolean[]{false, true}) {
            for (Topic topic : Topic.values()) {
                Card card = new RealAccountAnswers(enabled).card(topic);
                assertThat(card.topic()).isEqualTo(topic);
                assertThat(card.state()).as(topic + " " + enabled).isEqualTo(enabled ? State.UNAVAILABLE : State.OFF);
                assertThat(card.title()).isNotBlank();
                assertThat(card.asOf()).isNull();
                assertThat(card.basis()).isNull();
                assertThat(card.rows()).isEmpty();
                assertThat(card.tables()).isEmpty();
                assertThat(card.notes()).hasSize(1);
                assertThat(card.path()).isEqualTo(topic.name().startsWith("ISA_") ? "/paper/kr/isa" : "/paper/kr/real");
            }
        }
    }
}
