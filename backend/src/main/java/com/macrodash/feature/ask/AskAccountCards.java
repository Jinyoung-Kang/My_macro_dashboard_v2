package com.macrodash.feature.ask;

import com.macrodash.support.AccountAnswerSource;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Params;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;

/**
 * 문답 화면의 계좌 카드(ADR 0060) — {@link AccountAnswerSource}를 쓰는 유일한 클래스. 코드가 만든 카드를 그대로 돌려줄 뿐이고, 모델 입력
 * ({@link AskService})·텔레그램으로 건네지 않습니다.
 */
@Service
public class AskAccountCards {

    private static final List<String> TOPICS = Arrays.stream(AccountAnswerSource.Topic.values()).map(Enum::name).toList();

    private final AccountAnswerSource source;

    public AskAccountCards(AccountAnswerSource source) {
        this.source = source;
    }

    /**
     * 주제 하나의 카드.
     *
     * @throws InvalidRequestException 모르는 주제(없음·소문자 포함)
     */
    public AccountAnswerSource.Card card(String topic) {
        return source.card(AccountAnswerSource.Topic.valueOf(Params.oneOf("topic", topic, TOPICS)));
    }
}
