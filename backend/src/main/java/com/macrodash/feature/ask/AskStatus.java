package com.macrodash.feature.ask;

/**
 * {@code GET /api/ask/status}의 응답 — 모양은 시험 자료 {@code ask/status.json}이 고정합니다.
 *
 * @param available    질문을 받을 수 있는가
 * @param reason       받을 수 없는 까닭({@code not_configured}) — 받을 수 있으면 null
 * @param accountCards 계좌 카드 스위치({@code ASK_ACCOUNT_CARDS_ENABLED}) — 문답이 꺼져 있어도 따로 켜짐
 */
public record AskStatus(boolean available, String reason, AskAnswer.Quota quota, boolean accountCards) {
}
