package com.macrodash.feature.askbot;

import com.macrodash.feature.ask.AskAnswer;
import com.macrodash.feature.ask.AskChannel;
import com.macrodash.feature.ask.AskQuestion;
import com.macrodash.feature.ask.AskService;
import com.macrodash.feature.paper.MarkdownV2Check;
import com.macrodash.feature.paper.PaperAskReader;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.support.AskSource;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.TooManyRequestsException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 문답 봇의 명령과 글. 종목·숫자는 모두 지어낸 값입니다. */
class TelegramAskCommandsTest {

    private static final String BASE = "https://dashboard.example.invalid/";
    /** MarkdownV2가 이스케이프를 요구하는 글자 모두. */
    private static final String NASTY = "_*[]()~`>#+-=|{}.!\\";

    private final PaperAskReader paper = mock(PaperAskReader.class);
    private final AskService asks = mock(AskService.class);
    private TelegramAskCommands commands;

    @BeforeEach
    void setUp() {
        commands = new TelegramAskCommands(paper, asks, BASE);
    }

    private static AskSource source(String title, Instant asOf, String href, Map<String, Object> body) {
        return new AskSource("test:" + title, title, asOf, href, false, body);
    }

    private static Map<String, Object> ordered(Object... pairs) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return out;
    }

    /** 고정 답 한 통 — 텔레그램이 받을 서식인지 보고 평문으로. */
    private String fixed(String text) {
        List<String> pieces = commands.fixed(text).orElseThrow();
        assertThat(pieces).hasSize(1);
        assertThat(MarkdownV2Check.problems(pieces.getFirst())).as(pieces.getFirst()).isEmpty();
        return PaperTelegram.plain(pieces.getFirst());
    }

    private static AskAnswer answer(List<AskAnswer.Line> lines, String cannotAnswer, List<AskAnswer.SourceView> sources, Map<String, Object> check) {
        return new AskAnswer(true, null, null, lines, cannotAnswer, sources, List.of("HOLDINGS"), "US", check, "claude-test", "2026-12-22 06:15 KST",
                new AskAnswer.Quota(3, 40));
    }

    // ------------------------------------------------------------------ 어느 길로 가나

    @Test
    @DisplayName("Start·도움말·모르는 명령은 도움말 — 기록도 AI도 부르지 않음")
    void helpAndUnknownCommands() {
        String help = fixed("/start");
        assertThat(help).contains("[문답] 도움말", "/holdings 보유", "질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요");
        for (String text : List.of("/help", "도움말", " 도움말 ", "/holding", "/왜 안 샀어?", "/HELP", "/help@test_bot", "/")) {
            assertThat(fixed(text)).as(text).isEqualTo(help);
        }
        verifyNoInteractions(paper, asks);
    }

    @Test
    @DisplayName("단추 글자만 온 글은 그 명령, 낱말이 더 있으면 질문 — 명령마다 자기 기록만 읽고 AI는 0회")
    void buttonsAreCommands() {
        for (List<String> pair : List.of(List.of("/status", "상태"), List.of("/holdings", "보유"), List.of("/decision", "결정"),
                List.of("/orders", "주문"), List.of("/fills", "체결"), List.of("/briefing", "브리핑"))) {
            assertThat(fixed(pair.get(1))).as(pair.get(1)).isEqualTo(fixed(pair.get(0)));
        }
        for (String market : List.of("US", "KR")) {
            verify(paper, times(2)).status(market);
            verify(paper, times(2)).holdings(market);
            verify(paper, times(2)).decisions(market);
            verify(paper, times(2)).orders(market);
            verify(paper, times(2)).fills(market);
            verify(paper, times(2)).briefingMessage(market);
        }
        verifyNoInteractions(asks);
        assertThat(commands.fixed("보유 종목이 왜 줄었어?")).isEmpty();
        assertThat(TelegramAskCommands.KEYBOARD.stream().flatMap(List::stream)).as("단추는 모두 명령").allSatisfy(button -> assertThat(commands.fixed(button)).isPresent());
    }

    @Test
    @DisplayName("명령 뒤에 시장을 적으면 그 시장만")
    void oneMarket() {
        fixed("/holdings 한국");
        fixed("/holdings kr");
        verify(paper, times(2)).holdings("KR");
        verify(paper, never()).holdings("US");
    }

    @Test
    @DisplayName("실제 계좌·ISA를 묻는 글은 화면 이름만 답함(주소·AI 없음). 낱말이 아니면 질문")
    void accountQuestionsStayOnScreen() {
        for (String text : List.of("KR ISA 잔고", "실제 보유 종목이 뭐야?")) {
            assertThat(fixed(text)).contains("화면에서만 볼 수 있습니다", "'실제 계좌'·'ISA 계좌' 탭").doesNotContain("http");
        }
        verifyNoInteractions(paper, asks);
        assertThat(commands.fixed("장중 재검토 스탑은 언제야?")).isEmpty();
    }

    // ------------------------------------------------------------------ 기록의 글

    @Test
    @DisplayName("본문은 받은 차례대로 '이름: 값' — 표·목록·깊은 칸도 읽히고, 모르는 값은 '—', 특수 글자는 그대로 보임")
    void rendersAnyBody() {
        Map<String, Object> body = ordered("노출", "44.2%", "모름", null, "빈 글", " ", "없는 목록", List.of(), "메모", "첫 문단.\n\n둘째 문단 " + NASTY,
                "현금", ordered("금액", "$1,234.50", "비중", null),
                "보유", List.of(ordered("종목", "AAA", "비중", "4.8%", "스탑", ordered("가격", "$118.40", "거리", "-5.99%")), ordered("종목", "BBB")),
                "사유", Arrays.asList("하나", null, List.of("둘", "셋")), "이름 " + NASTY, 3);
        when(paper.holdings("US")).thenReturn(List.of(source("시험 계좌 (미국) " + NASTY, Instant.parse("2026-12-21T21:10:00Z"), "/paper/us/holdings", body)));

        assertThat(fixed("/holdings us")).isEqualTo("""
                [문답] 보유

                시험 계좌 (미국) %1$s
                기준 2026-12-22 06:10 KST
                노출: 44.2%%
                모름: —
                빈 글: —
                없는 목록: 없음
                메모: 첫 문단.
                둘째 문단 %1$s
                현금:
                • 금액: $1,234.50
                • 비중: —
                보유:
                • 종목: AAA
                   └ 비중: 4.8%% · 스탑: (가격: $118.40, 거리: -5.99%%)
                • 종목: BBB
                사유:
                • 하나
                • —
                • 둘, 셋
                이름 %1$s: 3
                화면에서 보기 https://dashboard.example.invalid/paper/us/holdings""".formatted(NASTY));
    }

    @Test
    @DisplayName("기준 시각을 모르면 '—', 링크 앞부분이 비었거나 경로가 없으면 링크 없음, 자료가 없는 시장은 '자료 없음'")
    void missingParts() {
        when(paper.status("US")).thenReturn(Optional.of(source("미국", null, null, ordered("결정", "켜짐"))));
        assertThat(fixed("/status")).isEqualTo("[문답] 상태\n\n미국\n기준 —\n결정: 켜짐\n\n한국\n• 자료 없음");

        commands = new TelegramAskCommands(paper, asks, "");
        when(paper.status("US")).thenReturn(Optional.of(source("미국", null, "/paper/us", ordered("결정", "켜짐"))));
        assertThat(fixed("/status us")).isEqualTo("[문답] 상태\n\n미국\n기준 —\n결정: 켜짐");
    }

    @Test
    @DisplayName("브리핑은 보낸 글 그대로(이스케이프를 다시 하지 않음), 시장마다 따로 — 없으면 없다고 적음")
    void briefingAsSent() {
        when(paper.briefingMessage("US")).thenReturn(Optional.of("*미국* 3\\.8%"));
        when(paper.briefingMessage("KR")).thenReturn(Optional.of("*한국* 1\\.2%"));
        assertThat(commands.fixed("/briefing")).contains(List.of("*미국* 3\\.8%", "*한국* 1\\.2%"));

        when(paper.briefingMessage(anyString())).thenReturn(Optional.empty());
        assertThat(fixed("/briefing")).isEqualTo("보낸 마감 브리핑이 없습니다.");
    }

    @Test
    @DisplayName("길면 세 통까지 — 마지막 통은 줄 경계에서 줄이고 시장을 적으라고 안내")
    void atMostThreePieces() {
        List<Map<String, Object>> rows = IntStream.range(0, 400)
                .mapToObj(i -> ordered("종목", "TEST" + i, "비중", "1." + i + "%", "수익률", "+0.5%")).toList();
        when(paper.holdings("US")).thenReturn(List.of(source("시험 계좌", null, null, ordered("보유", rows))));

        List<String> pieces = commands.fixed("/holdings").orElseThrow();

        assertThat(pieces).hasSize(3).allSatisfy(piece -> {
            assertThat(piece.length()).isLessThanOrEqualTo(PaperTelegram.MAX_CHARS);
            assertThat(MarkdownV2Check.problems(piece)).isEmpty();
        });
        assertThat(PaperTelegram.plain(pieces.getLast())).endsWith("시장을 적으면 그 시장만 보냅니다(예: /holdings 한국).");
    }

    @Test
    @DisplayName("기록을 읽다 실패해도 답은 감 — 예외의 글은 싣지 않음")
    void readerFailure() {
        when(paper.fills("US")).thenThrow(new IllegalStateException("SELECT secret"));
        assertThat(fixed("/fills")).isEqualTo("자료를 읽지 못했습니다. 잠시 뒤 다시 보내 주세요.");
    }

    // ------------------------------------------------------------------ 자유 질문의 답

    @Test
    @DisplayName("답의 줄에 근거 번호(근거 목록의 차례), 인용한 근거만 링크와 함께, 찾지 못한 숫자 한 구역 — 모델 글은 이스케이프")
    void rendersAnAnswer() {
        List<AskAnswer.SourceView> sources = List.of(
                new AskAnswer.SourceView("a", "시험 결정", "2026-12-21 22:46 KST", "/paper/us/decisions", true),
                new AskAnswer.SourceView("b", "국면 판정", null, null, false),
                new AskAnswer.SourceView("c", "시험 보유 (미국)", null, null, true));
        Map<String, Object> check = Map.of("missing", List.of(Map.of("text", "3.85%", "reason", "NOT_FOUND"), Map.of("text", "+1.2%", "reason", "SIGN")));
        when(asks.ask(any(), eq(AskChannel.TELEGRAM))).thenReturn(answer(List.of(new AskAnswer.Line("새로 사지 않았습니다. " + NASTY, List.of("c", "a", "모르는 키")),
                new AskAnswer.Line("둘째 줄", List.of("c"))), "다음 결정은 자료에 없습니다.", sources, check));

        List<String> pieces = commands.ask(" 오늘 왜 안 샀어? ");

        assertThat(pieces).hasSize(1);
        assertThat(MarkdownV2Check.problems(pieces.getFirst())).isEmpty();
        assertThat(PaperTelegram.plain(pieces.getFirst())).isEqualTo("""
                [문답] 모의 매매 기록으로 답합니다
                AI 답 · claude-test · 2026-12-22 06:15 KST · 오늘 3/40건

                • 새로 사지 않았습니다. %s [3][1]
                • 둘째 줄 [3]

                자료로 답하지 못한 것
                다음 결정은 자료에 없습니다.

                근거
                [1] 시험 결정 https://dashboard.example.invalid/paper/us/decisions · 2026-12-21 22:46 KST
                [3] 시험 보유 (미국) · —

                숫자 대조
                줄마다 근거로 든 자료에서 찾지 못한 숫자: 3.85%%, +1.2%%(부호 다름).
                근거로 달지 않은 다른 자료의 숫자일 수도, 모델이 계산했거나 잘못 옮긴 값일 수도 있습니다.""".formatted(NASTY));
    }

    @Test
    @DisplayName("자료로 답할 수 없다는 답(줄 없음)도 서식이 맞음. 대조하지 못했거나 다 찾았으면 대조 구역 없음")
    void cannotAnswerOnly() {
        when(asks.ask(any(), any())).thenReturn(answer(List.of(), "자료에 없습니다.", List.of(), null));
        assertThat(commands.ask("질문")).singleElement().satisfies(piece -> {
            assertThat(MarkdownV2Check.problems(piece)).isEmpty();
            assertThat(PaperTelegram.plain(piece)).endsWith("자료로 답하지 못한 것\n자료에 없습니다.");
        });
    }

    @Test
    @DisplayName("답하지 못함·바쁨·상한·길이는 서버가 완성한 글 그대로, 그 밖의 예외는 고정 글(예외의 글 없음)")
    void refusals() {
        when(asks.ask(any(), any()))
                .thenReturn(new AskAnswer(false, "not_configured", "문답은 아직 쓸 수 없습니다.", List.of(), null, List.of(), List.of(), null, null, null, null, null))
                .thenThrow(new TooManyRequestsException("앞 질문에 답하는 중입니다.", Duration.ofSeconds(5)))
                .thenThrow(new InvalidRequestException("질문은 500자까지입니다."))
                .thenThrow(new IllegalStateException("SELECT secret"));

        assertThat(commands.ask("하나")).containsExactly("문답은 아직 쓸 수 없습니다\\.");
        assertThat(commands.ask("둘")).containsExactly("앞 질문에 답하는 중입니다\\.");
        assertThat(commands.ask("셋")).containsExactly("질문은 500자까지입니다\\.");
        assertThat(commands.ask("넷")).containsExactly("답을 만들지 못했습니다\\. 잠시 뒤 다시 물어 주세요\\.");
    }

    @Test
    @DisplayName("이어 묻기 — 바로 앞 질문의 주제·시장만 넘기고, 주제가 없는 답은 앞 것을 지우지 않음")
    void previousTopics() {
        when(asks.ask(any(), any())).thenReturn(answer(List.of(), "없음", List.of(), null))
                .thenReturn(new AskAnswer(false, "engine_failed", "실패", List.of(), null, List.of(), List.of(), null, null, null, null, null));
        commands.ask("첫 질문");
        commands.ask("둘째");
        commands.ask("셋째");

        ArgumentCaptor<AskQuestion> asked = ArgumentCaptor.forClass(AskQuestion.class);
        verify(asks, times(3)).ask(asked.capture(), eq(AskChannel.TELEGRAM));
        AskQuestion.Previous first = new AskQuestion.Previous(List.of("HOLDINGS"), "US");
        assertThat(asked.getAllValues()).containsExactly(new AskQuestion("첫 질문", null, null), new AskQuestion("둘째", null, first), new AskQuestion("셋째", null, first));
    }
}
