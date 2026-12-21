package com.macrodash.feature.paper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** 모든 알림이 같이 쓰는 글의 모양({@link PaperTelegram#title} 등) — 제목·구역·빈 줄, 특수 글자를 넣어도 텔레그램이 받을 서식. */
class PaperTelegramLayoutTest {

    /** MarkdownV2가 이스케이프를 요구하는 글자 모두와 흔한 값. */
    private static final String NASTY = "_*[]()~`>#+-=|{}.!\\ A&B<C> −1.5% (단기·채권)";

    @Test
    @DisplayName("제목 → 빈 줄 → 구역들 → 링크. 없는 구역(null·빈 글)은 빈 줄을 남기지 않음")
    void layout() {
        String text = PaperTelegram.message(PaperTelegram.title("분류", "제목") + "\n" + PaperTelegram.esc("맥락"), null, "",
                PaperTelegram.section("목록", PaperTelegram.item("매수", "가 1주"), PaperTelegram.sub("딸린 줄")),
                PaperTelegram.section("할 일", PaperTelegram.steps(List.of("하나", "둘"))), PaperTelegram.section("이름만"),
                PaperTelegram.link("보기", "https://example.invalid/a_b(c)"));

        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        assertThat(PaperTelegram.plain(text)).isEqualTo("[분류] 제목\n맥락\n\n목록\n• 매수 가 1주\n   └ 딸린 줄\n\n할 일\n1. 하나\n2. 둘\n\n이름만\n\n"
                + "보기 https://example.invalid/a_b(c)");
    }

    @Test
    @DisplayName("도우미마다 특수 글자를 이스케이프하고 표시는 한 줄 안에서 닫힘 — 평문으로 떼면 글자 그대로")
    void escapesEverywhere() {
        for (String text : List.of(PaperTelegram.title(NASTY, NASTY), PaperTelegram.field(NASTY, NASTY), PaperTelegram.item(NASTY),
                PaperTelegram.item(NASTY, NASTY), PaperTelegram.sub(NASTY).strip(), PaperTelegram.steps(List.of(NASTY, NASTY)),
                PaperTelegram.section(NASTY, PaperTelegram.item(NASTY)), PaperTelegram.sentences(NASTY), PaperTelegram.quote(NASTY + "\n" + NASTY))) {
            assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
            assertThat(PaperTelegram.plain(text)).contains(NASTY);
        }
    }

    @Test
    @DisplayName("검사 도우미 자체 — 이스케이프 빠짐·줄을 넘는 굵은 글씨·겹친 빈 줄을 잡음")
    void checkerCatchesProblems() {
        assertThat(MarkdownV2Check.problems("끝.")).isNotEmpty();
        assertThat(MarkdownV2Check.problems("*굵은\n글씨*")).isNotEmpty();
        assertThat(MarkdownV2Check.problems("가\n\n\n나")).isNotEmpty();
        assertThat(MarkdownV2Check.problems("*굵게* 끝\\.")).isEmpty();
    }
}
