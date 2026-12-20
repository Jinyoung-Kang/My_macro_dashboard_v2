package com.macrodash.feature.paper;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * 장중 판단 고정 일정 판(ADR 0039 — {@link IntradayPolicy#US_FIXED}·{@link IntradayPolicy#KR_FIXED})의 고정 시각 고르기(ADR 0039 덧붙임 2026-12-21,
 * 설정 {@value #US_KEY}·{@value #KR_KEY}). {@value #OPEN_AND_CLOSE}(기본)는 지금 그대로 개장 1시간 뒤·마감 40분 전 두 시각이고,
 * {@value #CLOSE_ONLY}는 마감 40분 전 한 시각만입니다. 고정 일정 스위치가 꺼진 계좌에는 뜻이 없습니다.
 *
 * <p>키가 없거나 값이 목록 밖이면 기본으로 읽습니다(이 키가 생기기 전 설정 행 — 배포만으로는 바뀌지 않음, 기본 판의 패킷은 바이트까지 그대로).
 */
final class IntradayFixedTimes {

    static final String US_KEY = "intradayFixedTimes";
    static final String KR_KEY = "kr.intradayFixedTimes";
    /** 개장 1시간 뒤·마감 40분 전 두 시각(ADR 0039 처음 결정). */
    static final String OPEN_AND_CLOSE = "OPEN_AND_CLOSE";
    /** 마감 40분 전 한 시각만(사용자 결정 2026-12-21). */
    static final String CLOSE_ONLY = "CLOSE_ONLY";
    static final String DEFAULT = OPEN_AND_CLOSE;
    static final List<String> OPTIONS = List.of(OPEN_AND_CLOSE, CLOSE_ONLY);

    private IntradayFixedTimes() {
    }

    /** 그 시장의 고정 시각이 마감 40분 전 하나뿐인가. null 본문·키 없음·목록 밖 값은 거짓(기본). */
    static boolean closeOnly(JsonNode body, boolean korea) {
        JsonNode value = body == null ? null : PaperSettingsService.valueAt(body, korea ? KR_KEY : US_KEY);
        return value != null && value.isString() && CLOSE_ONLY.equals(value.asString());
    }
}
