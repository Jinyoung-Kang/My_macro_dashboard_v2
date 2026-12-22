package com.macrodash.feature.ask;

import com.macrodash.support.AccountAnswerSource;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 계좌 카드 경로가 받는 주제(계약 커밋). 문답의 흐름은 {@link AskServiceTest}가 봅니다. */
class AskSkeletonTest {

    @Test
    @DisplayName("계좌 카드는 다섯 주제만 — 없음·빈 값·소문자·모르는 주제는 400이고 카드를 읽지 않는다")
    void accountTopics() {
        List<AccountAnswerSource.Topic> asked = new ArrayList<>();
        AskAccountController controller = new AskAccountController(new AskAccountCards(topic -> {
            asked.add(topic);
            return new AccountAnswerSource.Card(topic, AccountAnswerSource.State.OFF, "", null, null, List.of(), List.of(), List.of(), "/");
        }));
        for (AccountAnswerSource.Topic topic : AccountAnswerSource.Topic.values()) {
            assertThat(controller.card(topic.name()).topic()).isEqualTo(topic);
        }
        assertThat(asked).containsExactly(AccountAnswerSource.Topic.values());
        for (String bad : new String[]{null, "", "isa_balance", "TOSS", "REAL_STATUS "}) {
            assertThatThrownBy(() -> controller.card(bad)).as("'" + bad + "'").isInstanceOf(InvalidRequestException.class).hasMessageContaining("topic");
        }
        assertThat(asked).hasSize(5);
    }
}
