package com.macrodash.feature.ask;

import com.macrodash.support.AccountAnswerSource.Card;
import com.macrodash.support.AccountAnswerSource.State;
import com.macrodash.support.AccountAnswerSource.Topic;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 계좌 카드 경로(ADR 0060) — 다섯 주제만 받고, 카드는 구현이 준 그대로이며 담아 두지 않습니다. */
class AskAccountCardsTest {

    @Test
    @DisplayName("다섯 주제의 카드를 그대로 돌려주고 부를 때마다 새로 읽는다(캐시 없음). 그 밖의 주제는 400이고 읽지 않는다")
    void topics() {
        List<Card> made = new ArrayList<>();
        AskAccountController controller = new AskAccountController(new AskAccountCards(topic -> {
            made.add(new Card(topic, State.OK, "", null, null, List.of(), List.of(), List.of(), "/"));
            return made.getLast();
        }));
        for (Topic topic : Topic.values()) {
            Card first = controller.card(topic.name());
            assertThat(first.topic()).isEqualTo(topic);
            assertThat(first).isSameAs(made.getLast());
            assertThat(controller.card(topic.name())).as("두 번째도 새로 읽음").isNotSameAs(first).isSameAs(made.getLast());
        }
        int read = made.size();
        for (String bad : new String[]{null, "", "isa_balance", "TOSS", "REAL_STATUS "}) {
            assertThatThrownBy(() -> controller.card(bad)).as("'" + bad + "'").isInstanceOf(InvalidRequestException.class).hasMessageContaining("topic");
        }
        assertThat(made).hasSize(read);
    }
}
