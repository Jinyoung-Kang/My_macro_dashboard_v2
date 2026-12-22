package com.macrodash.support;

import java.time.Instant;
import java.util.Map;

/**
 * 문답({@code /ask}, ADR 0059)의 답이 근거로 삼는 자료 하나 — 자료를 가진 기능이 만들고, 문답이 모델 입력·근거 목록·숫자 대조에 씁니다.
 *
 * <p>실제 계좌의 자료는 이 모양으로 만들지 않습니다(모델 입력으로 가는 길 — 계좌는 {@link AccountAnswerSource}의 카드로만).
 *
 * @param key       답의 줄이 가리키는 이름(예: {@code decision:US:claude}) — 한 답 안에서 겹치지 않음
 * @param title     화면의 근거 목록에 보이는 제목
 * @param asOf      자료의 기준 시각 — 모르면 null
 * @param href      그 자료를 보는 화면 안 경로({@code /paper/us/decisions}) — 없으면 null
 * @param aiWritten AI가 쓴 글인가(브리핑의 해석·의견 등) — 숫자 대조가 이런 자료에만 맞은 숫자를 따로 셉니다
 * @param body      자료 본문. 값은 <b>사람이 읽는 단위를 붙인 글</b>로 담습니다({@code "비중": "4.8%"}, {@code "외국인 순매수": "-1,234억 원"})
 *                  — 모델이 옮기는 글과 숫자 대조가 읽는 글이 같아집니다
 */
public record AskSource(String key, String title, Instant asOf, String href, boolean aiWritten, Map<String, Object> body) {
}
