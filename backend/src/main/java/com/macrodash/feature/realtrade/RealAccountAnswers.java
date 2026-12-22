package com.macrodash.feature.realtrade;

import com.macrodash.support.AccountAnswerSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 문답 화면의 계좌 카드({@link AccountAnswerSource}, ADR 0060)의 구현 — 실제 매매와 ISA의 서비스가 가진 값만 읽는 자리입니다(토스를 부르지 않음).
 *
 * <p><b>지금은 자리입니다</b> — 스위치({@code ASK_ACCOUNT_CARDS_ENABLED}, 기본 꺼짐)가 꺼져 있으면 {@link AccountAnswerSource.State#OFF}, 켜져 있으면
 * 읽는 코드가 아직 없어 {@link AccountAnswerSource.State#UNAVAILABLE}입니다. 어느 쪽이든 값은 싣지 않습니다.
 */
@Component
class RealAccountAnswers implements AccountAnswerSource {

    private static final String REAL_PATH = "/paper/kr/real";
    private static final String ISA_PATH = "/paper/kr/isa";

    private final boolean enabled;

    RealAccountAnswers(@Value("${dashboard.ask.account-cards-enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public Card card(Topic topic) {
        return enabled ? empty(topic, State.UNAVAILABLE, "계좌 카드의 자료를 아직 읽지 못합니다.")
                : empty(topic, State.OFF, "계좌 카드가 꺼져 있습니다(ASK_ACCOUNT_CARDS_ENABLED).");
    }

    /** 값이 없는 카드 — 제목과 같은 자료를 보는 화면 경로만. */
    private static Card empty(Topic topic, State state, String note) {
        return new Card(topic, state, title(topic), null, null, List.of(), List.of(), List.of(note), path(topic));
    }

    private static String title(Topic topic) {
        return switch (topic) {
            case REAL_STATUS -> "실제 매매 상태";
            case REAL_ORDERS -> "실제 주문";
            case REAL_VALUATION -> "실제 계좌 평가";
            case ISA_PENDING -> "ISA 지시";
            case ISA_BALANCE -> "ISA 잔고";
        };
    }

    private static String path(Topic topic) {
        return switch (topic) {
            case REAL_STATUS, REAL_ORDERS, REAL_VALUATION -> REAL_PATH;
            case ISA_PENDING, ISA_BALANCE -> ISA_PATH;
        };
    }
}
