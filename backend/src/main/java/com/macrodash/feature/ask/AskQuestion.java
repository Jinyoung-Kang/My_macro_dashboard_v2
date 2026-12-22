package com.macrodash.feature.ask;

import java.util.List;

/**
 * {@code POST /api/ask}의 요청.
 *
 * @param question 질문(앞뒤 공백을 뺀 1~500자)
 * @param market   {@code null}·{@code US}·{@code KR}
 * @param previous 앞 답의 주제와 시장 — 없으면 null. <b>앞 답의 글은 받지 않습니다</b>
 */
public record AskQuestion(String question, String market, Previous previous) {

    /** 앞 답이 준 {@code topics}·{@code market}만. */
    public record Previous(List<String> topics, String market) {
    }
}
