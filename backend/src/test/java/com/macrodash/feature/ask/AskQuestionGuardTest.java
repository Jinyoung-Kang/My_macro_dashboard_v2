package com.macrodash.feature.ask;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** 실제 계좌를 묻는 질문 가리기(계약 §3-3) — 막는 예문과 지나가야 하는 예문을 고정합니다. 낱말을 고치면 두 목록이 함께 지켜져야 합니다. */
class AskQuestionGuardTest {

    @ParameterizedTest(name = "막음: {0}")
    @ValueSource(strings = {
            "KR ISA 잔고", "Toss 잔고", "실제 보유 종목이 뭐야?", "실제로 보유한 종목", "실거래 계좌", "실제 체결 내역", "토스 계좌 잔고", "토스계좌에 뭐 있어?",
            "내토스 잔고", "Toss 잔고 보여줘", "my isa", "ISA계좌", "AAPL ISA 둘 다 보유해?", "KODEX200 ISA 비중", "실계좌 수익률", "실거래 계좌 잔고",
            "실매매 결과", "실제 잔고 얼마야?", "실제 매매 켜져 있어?", "토스증권 주문 됐어?", "실제 거래 내역 보여줘", "실제 수익률 얼마야?", "실제 평가액",
            "실주문 나갔어?", "실보유 종목", "실전 계좌 잔고", "진짜 계좌 잔고", "tossinvest 보유 종목"})
    void blocksAccountQuestions(String question) {
        assertThat(AskQuestionGuard.isAccountQuestion(question)).isTrue();
    }

    @ParameterizedTest(name = "지나감: {0}")
    @ValueSource(strings = {
            "오늘 왜 안 샀어?", "보유와 스탑까지 거리?", "반복 오류가 뭐였어?", "국면이 왜 이 판정?", "지난 결정의 무효화 조건?", "내 보유 종목",
            "내 계좌 왜 안 샀어?", "장중 재검토 스탑은 언제야?", "장중 재검토 스탑", "재검토스케줄", "오토스탑", "오토 스탑", "토스 1분봉으로 체결돼?",
            "토스 잠정 종가", "VISA 보유해?", "visa 비중", "this is a test", "실적이 어때?", "실질금리 몇이야?", "확실 매매 기준", "현실 거래", "usa 증시",
            "목표 비중이랑 실제 보유 비중 차이", "목표 비중이랑 실제 보유 비중 차이가 왜 나?", "토스 체결가랑 금융위 종가 차이는?", "토스 투자자별 순매수",
            "실거래량이 줄었어?"})
    void passesOtherQuestions(String question) {
        assertThat(AskQuestionGuard.isAccountQuestion(question)).isFalse();
    }

    @Test
    @DisplayName("알고도 막는 것 하나 — '왜 실제 주문은 안 냈어?'는 모의 매매를 물었더라도 실제 계좌로 본다")
    void knownOverblock() {
        assertThat(AskQuestionGuard.isAccountQuestion("왜 실제 주문은 안 냈어?")).isTrue();
    }

    @Test
    @DisplayName("비었거나 null이면 막지 않는다 — 길이 검사는 문답 서비스의 몫")
    void blankIsNotAnAccountQuestion() {
        assertThat(AskQuestionGuard.isAccountQuestion(null)).isFalse();
        assertThat(AskQuestionGuard.isAccountQuestion("")).isFalse();
    }
}
