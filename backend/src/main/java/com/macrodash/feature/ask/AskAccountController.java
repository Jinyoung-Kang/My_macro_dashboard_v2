package com.macrodash.feature.ask;

import com.macrodash.support.AccountAnswerSource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 문답 화면의 계좌 카드(운영자 전용, ADR 0060) — {@code GET /api/ask/account?topic=REAL_STATUS|REAL_ORDERS|REAL_VALUATION|ISA_PENDING|ISA_BALANCE}.
 *
 * <p>읽기뿐이고 토스를 부르지 않습니다. 모르는 {@code topic}은 400, 그 밖에는 늘 200이고 꺼짐·읽지 못함은 {@code state}로 알립니다. 문답 스위치
 * ({@code ASK_ENABLED})와 상관없이 {@code ASK_ACCOUNT_CARDS_ENABLED}만 봅니다.
 */
@RestController
@RequestMapping("/api/ask/account")
public class AskAccountController {

    private final AskAccountCards cards;

    public AskAccountController(AskAccountCards cards) {
        this.cards = cards;
    }

    @GetMapping
    public AccountAnswerSource.Card card(@RequestParam(required = false) String topic) {
        return cards.card(topic);
    }
}
