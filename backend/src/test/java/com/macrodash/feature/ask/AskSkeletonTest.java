package com.macrodash.feature.ask;

import com.macrodash.support.AccountAnswerSource;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 문답의 자리(계약 커밋) — 만들기 전에는 '설정 안 됨'이라고 사실대로 답하고, 계좌 카드 스위치는 문답과 따로 보입니다. */
class AskSkeletonTest {

    @Test
    @DisplayName("상태는 쓸 수 없음(not_configured)·쓴 횟수 0·설정한 상한, 계좌 카드 스위치는 설정 값 그대로")
    void statusIsHonest() {
        assertThat(new AskController(new AskService(new AskConfig(true, "", "7", true))).status())
                .isEqualTo(new AskStatus(false, "not_configured", new AskAnswer.Quota(0, 7), true));
        assertThat(new AskService(new AskConfig(false, "", "", false)).status().accountCards()).isFalse();
    }

    @Test
    @DisplayName("질문하면 까닭과 문장만 있고 답·근거·숫자 대조·모델은 비어 있다")
    void answerIsHonest() {
        AskAnswer answer = new AskController(new AskService(new AskConfig(true, "", "", false))).ask(new AskQuestion("왜 안 샀어?", "US", null));
        assertThat(answer.available()).isFalse();
        assertThat(answer.reason()).isEqualTo("not_configured");
        assertThat(answer.message()).isNotBlank();
        assertThat(answer.lines()).isEmpty();
        assertThat(answer.sources()).isEmpty();
        assertThat(answer.figureCheck()).isNull();
        assertThat(answer.model()).isNull();
        assertThat(answer.quota()).isEqualTo(new AskAnswer.Quota(0, 40));
    }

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
