package com.macrodash.feature.ask;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 실제 계좌(토스·ISA)를 묻는 질문인지 낱말로 가립니다 — 맞으면 모델을 부르지 않고 계좌 카드(웹)나 화면 이름(텔레그램)으로 안내합니다. 스위치와 상관없이
 * 늘 돕니다.
 *
 * <p>소문자로만 바꾸고 <b>공백은 없애지 않습니다</b> — 없애면 'KR ISA 잔고'를 놓치고 '재검토 스탑'을 잡습니다. '토스'는 시세 출처를 가리키는 말(토스 1분봉·
 * 토스 종가 등)이 뒤따르면 지나갑니다.
 *
 * <p>알고도 두는 것 하나: '왜 실제 주문은 안 냈어?'는 모의 매매를 물었더라도 막힙니다. 이 저장소에서 '실제 주문'은 토스 주문이고, 낱말로는 두 뜻을 가를 수
 * 없습니다. 낱말만으로 다 가리지는 못합니다 — 놓쳐도 계좌 자료가 모델로 가는 길은 없고, 남는 위험(모의 자료로 만든 답을 실제 계좌의 답으로 읽음)은 시스템
 * 글의 지시와 화면의 '모의 매매 기록으로 답합니다' 표시가 함께 맡습니다(ADR 0060).
 */
public final class AskQuestionGuard {

    private static final Pattern ACCOUNT = Pattern.compile(
            "(?<![오검])토스(?!\\s*(?:증권\\s*)?(?:잠정|종가|시가|1분봉|일봉|분봉|시세|가격|수급|체결가|투자자별))"
                    + "|(?<![a-z])toss(?![a-z])|tossinvest|(?<![a-z0-9])isa(?![a-z])"
                    + "|(?<![가-힣])실\\s*(?:계좌|거래(?!량|일)|매매|잔고|보유|주문)"
                    + "|실제(?:로)?\\s*(?:계좌|매매|거래(?!량|일)|주문|잔고|보유(?!\\s*비중)|체결(?!가)|수익|손익|평가)"
                    + "|실전\\s*(?:계좌|매매)|진짜\\s*계좌");

    private AskQuestionGuard() {
    }

    /** 실제 계좌를 묻는 질문이면 true. 비었거나 null이면 false입니다(질문 길이 검사는 {@link AskService}). */
    public static boolean isAccountQuestion(String question) {
        return question != null && ACCOUNT.matcher(question.toLowerCase(Locale.ROOT)).find();
    }
}
