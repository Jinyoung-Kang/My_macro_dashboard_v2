package com.macrodash.feature.ask;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.macrodash.feature.ask.AskTopic.BRIEFING;
import static com.macrodash.feature.ask.AskTopic.CONDITIONS;
import static com.macrodash.feature.ask.AskTopic.DECISION;
import static com.macrodash.feature.ask.AskTopic.HOLDINGS;
import static com.macrodash.feature.ask.AskTopic.MARKET;
import static com.macrodash.feature.ask.AskTopic.REGIME;
import static com.macrodash.feature.ask.AskTopic.REVIEW;
import static org.assertj.core.api.Assertions.assertThat;

/** 질문의 주제와 시장 고르기 — 대표 질문 다섯과 그 표현 변형. */
class AskTopicTest {

    private static final Set<String> US_HELD = Set.of("NVDA", "IT");
    private static final Set<String> KR_HELD = Set.of("005930", "삼성전자");

    private static List<AskTopic> topics(String question) {
        return AskTopic.choose(question, null);
    }

    private static List<String> markets(String question) {
        return AskTopic.markets(null, question, US_HELD, KR_HELD, null);
    }

    @Test
    @DisplayName("대표 질문 다섯과 표현 변형이 같은 주제를 고른다")
    void representativeQuestions() {
        Map.of(
                List.of("오늘 왜 안 샀어?", "오늘은 왜 관망이야", "매수 주문이 없는 까닭은?", "어제 판 종목이 뭐야", "안사고 넘어간 이유 알려줘"), DECISION,
                List.of("보유와 스탑까지 거리?", "스탑까지 얼마나 남았어?", "지금 뭐 들고 있어?", "보유 비중 알려줘", "수익률 어때", "손절선이 어디야"), HOLDINGS,
                List.of("지난 결정의 무효화 조건?", "무효화 조건에 걸린 종목 있어?", "충족된 조건은?", "논거가 아직 살아 있나"), CONDITIONS,
                List.of("반복 오류가 뭐였어?", "지난주 복기에서 되풀이한 실수는?", "반복된 오류 알려줘", "지켜볼 것이 뭐였지"), REVIEW,
                List.of("국면이 왜 이 판정?", "지금 국면이 뭐야?", "국면 판정 근거", "장단기 역전됐어?"), REGIME)
                .forEach((questions, topic) -> questions.forEach(q -> assertThat(topics(q)).as(q).contains(topic)));
        assertThat(topics("오늘 왜 안 샀어?")).containsExactly(DECISION);
        assertThat(topics("환율이랑 유동성 어때")).containsExactly(MARKET);
        assertThat(topics("어제 마감 브리핑 요약")).containsExactly(BRIEFING);
        for (String question : List.of("마감 전 판단", "마감 40분 전 판단 결과 알려줘", "마감 40분 전에 뭐라고 판단했어?", "마감 1시간 전 판단")) {
            assertThat(topics(question)).as(question + " — 장 마감 전은 브리핑이 아니라 장중 판단").contains(DECISION).doesNotContain(BRIEFING);
        }
        assertThat(topics("오늘 마감 어땠어")).containsExactly(BRIEFING);
        assertThat(topics("국면 판단 알려줘")).as("국면의 판단은 결정이 아님").containsExactly(REGIME);
        assertThat(topics("회사지분 비중")).as("낱말 속의 '사지'").doesNotContain(DECISION);
    }

    @Test
    @DisplayName("계약의 낱말 예가 모두 그 주제를 고른다")
    void contractWords() {
        Map.of(DECISION, "왜 샀 팔 매수 매도 주문 결정 관망", HOLDINGS, "보유 스탑 손절 비중 수익률", CONDITIONS, "무효화 조건 논거 충족",
                REVIEW, "복기 반복 오류 실수", REGIME, "국면 판정 장단기 신용", MARKET, "금리 환율 유동성 섹터 수급", BRIEFING, "브리핑 마감")
                .forEach((topic, words) -> List.of(words.split(" ")).forEach(word -> assertThat(topics(word)).as(word).contains(topic)));
    }

    @Test
    @DisplayName("낱말이 없으면 앞 질문의 주제(모르는 이름은 버림), 그것도 없으면 결정·보유·국면")
    void fallsBackToThePreviousTopics() {
        assertThat(AskTopic.choose("그럼 다른 건?", List.of("REVIEW", "ACCOUNT", "CONDITIONS"))).containsExactly(CONDITIONS, REVIEW);
        assertThat(AskTopic.choose("그럼 다른 건?", List.of("ACCOUNT"))).isEqualTo(AskTopic.DEFAULT);
        assertThat(AskTopic.choose("그럼 다른 건?", null)).containsExactly(DECISION, HOLDINGS, REGIME);
        assertThat(AskTopic.choose("스탑은?", List.of("REVIEW"))).as("낱말이 있으면 앞 주제를 섞지 않음").containsExactly(HOLDINGS);
    }

    @Test
    @DisplayName("시장은 요청 → 글자 → 종목 → 앞 질문 → 둘 다")
    void markets() {
        assertThat(AskTopic.markets("KR", "미국 계좌는 왜 안 샀어?", US_HELD, KR_HELD, "US")).as("요청이 먼저").containsExactly("KR");
        assertThat(markets("미국은 왜 안 샀어?")).containsExactly("US");
        assertThat(markets("코스피 왜 팔았어")).containsExactly("KR");
        assertThat(markets("US 계좌 보유")).containsExactly("US");
        assertThat(markets("미국이랑 한국 둘 다")).containsExactly("US", "KR");
        assertThat(markets("미국장 왜 안 샀어?")).as("'미국장' 속의 '국장'은 한국이 아님").containsExactly("US");
        assertThat(markets("국장 왜 안 샀어?")).containsExactly("KR");
        assertThat(markets("미국장이랑 국장 보유")).containsExactly("US", "KR");
        assertThat(markets("삼성전자 스탑은?")).containsExactly("KR");
        assertThat(markets("005930 왜 샀어")).containsExactly("KR");
        assertThat(markets("000660 왜 안 샀어")).as("보유하지 않아도 여섯 자리 코드").containsExactly("KR");
        assertThat(markets("nvda 왜 샀어")).containsExactly("US");
        assertThat(markets("순자산이 100,000달러였나")).as("쉼표 든 숫자는 종목 코드가 아님").containsExactly("US", "KR");
        for (String amount : List.of("순자산 100000달러 넘었어?", "순자산 100000 달러 넘었어?", "순자산 $100000 넘었어?")) {
            assertThat(markets(amount)).as(amount).containsExactly("US", "KR");
        }
        assertThat(markets("000660만 왜 안 샀어")).containsExactly("KR");
        assertThat(markets("000660 주가 어때")).containsExactly("KR");
        assertThat(markets("what is it")).as("두 글자 티커는 대문자일 때만").containsExactly("US", "KR");
        assertThat(markets("IT 왜 샀어")).containsExactly("US");
        assertThat(markets("because of status")).as("낱말 속 us").containsExactly("US", "KR");
        assertThat(AskTopic.markets(null, "왜 안 샀어?", US_HELD, KR_HELD, "KR")).containsExactly("KR");
        assertThat(AskTopic.markets(null, "왜 안 샀어?", US_HELD, KR_HELD, "JP")).as("모르는 앞 시장").containsExactly("US", "KR");
        assertThat(markets("왜 안 샀어?")).containsExactly("US", "KR");
    }
}
