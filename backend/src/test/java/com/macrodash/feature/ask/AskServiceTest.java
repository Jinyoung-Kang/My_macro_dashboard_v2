package com.macrodash.feature.ask;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.PaperAskReader;
import com.macrodash.store.UsageStore;
import com.macrodash.store.UserStore;
import com.macrodash.support.AskSource;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.TooManyRequestsException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 문답 서비스의 흐름 — 까닭마다의 응답, 하루 상한을 세고 되돌리는 자리, 근거 검사, 로그. 값은 모두 지어낸 것입니다. */
class AskServiceTest {

    private static final long OWNER = 7L;
    /** 23:59:30 KST — 부르는 사이에 날짜가 바뀌는 장면을 만들 수 있게. */
    private static final Instant NOW = Instant.parse("2026-12-22T14:59:30Z");
    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);
    private static final AskSource DECISION = new AskSource("decision:US:claude", "시험 계좌 정기 결정", Instant.parse("2026-12-21T13:46:00Z"),
            "/paper/us/decisions", true, Map.of("요약", "자료글표식 목표 노출 45.5%"));
    private static final AskSource INTRADAY = new AskSource("intraday:US:claude", "시험 계좌 장중 판단", null, null, true, Map.of("요약", "순자산 $123,456"));

    private final AiService ai = mock(AiService.class);
    private final PaperAskReader paper = mock(PaperAskReader.class);
    private final AskMarketData marketData = mock(AskMarketData.class);
    private final UsageStore usage = mock(UsageStore.class);
    private final UserStore users = mock(UserStore.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final Logger root = (Logger) LoggerFactory.getLogger("com.macrodash");
    private Level before;
    private Instant now = NOW;
    private int used;

    @BeforeEach
    void setUp() {
        before = root.getLevel();
        root.setLevel(Level.DEBUG);
        logs.start();
        root.addAppender(logs);
        when(users.ready()).thenReturn(true);
        when(users.firstOwner()).thenReturn(Optional.of(new UserStore.User(OWNER, "owner@example.invalid", "x", "OWNER", "PRO", null, null)));
        when(ai.structuredUnusable(anyString())).thenReturn(Optional.empty());
        when(usage.tryIncrement(anyLong(), any(), anyString(), anyInt())).thenAnswer(in -> used < in.<Integer>getArgument(3) && ++used > 0);
        when(usage.count(anyLong(), any(), anyString())).thenAnswer(in -> used);
        doAnswer(in -> --used).when(usage).decrement(anyLong(), any(), anyString());
        when(paper.decisions("US")).thenReturn(List.of(DECISION));
        when(paper.intraday("US")).thenReturn(List.of(INTRADAY));
        reply("{\"lines\":[{\"text\":\"목표 노출은 45.5%입니다.\",\"refs\":[1]}],\"cannotAnswer\":null}");
    }

    @AfterEach
    void tearDown() {
        root.detachAppender(logs);
        root.setLevel(before);
    }

    private AskService service(boolean enabled) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(in -> now);
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        when(clock.withZone(any())).thenAnswer(in -> Clock.fixed(now, in.getArgument(0)));
        return new AskService(new AskConfig(enabled, AskConfig.DEFAULT_MODEL, 3, true), ai, paper, marketData, usage, users, new ObjectMapper(), clock);
    }

    private AskAnswer ask(String question) {
        return service(true).ask(new AskQuestion(question, "US", null), AskChannel.WEB);
    }

    private void reply(String json) {
        result(new AiService.StructuredResult(true, json, "end_turn", null, null, true, 1_000L, 200L, 0L, 0L, 900));
    }

    private void result(AiService.StructuredResult result) {
        doReturn(result).when(ai).structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt());
    }

    private void neverCalled() {
        verify(ai, never()).structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt());
        verify(usage, never()).tryIncrement(anyLong(), any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("답: 번호를 자료의 이름으로 바꾸고, 보낸 자료 모두를 순서대로 돌려주며 인용한 것만 표시하고, 인용한 자료로 숫자를 대조한다")
    void answers() {
        AskAnswer answer = ask("  오늘 왜 안 샀어?  ");

        assertThat(answer.available()).isTrue();
        assertThat(answer.lines()).containsExactly(new AskAnswer.Line("목표 노출은 45.5%입니다.", List.of("decision:US:claude")));
        assertThat(answer.sources()).containsExactly(
                new AskAnswer.SourceView("decision:US:claude", "시험 계좌 정기 결정", "2026-12-21 22:46 KST", "/paper/us/decisions", true),
                new AskAnswer.SourceView("intraday:US:claude", "시험 계좌 장중 판단", null, null, false));
        assertThat(answer.topics()).containsExactly("DECISION");
        assertThat(answer.market()).isEqualTo("US");
        assertThat(answer.figureCheck()).containsEntry("checked", 1).containsEntry("matched", 1).containsEntry("aiWrittenOnly", 1);
        assertThat(answer.model()).isEqualTo(AskConfig.DEFAULT_MODEL);
        assertThat(answer.generatedAtKst()).isEqualTo("2026-12-22 23:59 KST");
        assertThat(answer.quota()).isEqualTo(new AskAnswer.Quota(1, 3));
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(ai, times(1)).structured(eq(AskConfig.DEFAULT_MODEL), eq(AskPrompt.SYSTEM), user.capture(), eq(AskPrompt.SCHEMA), eq("medium"), eq(60));
        assertThat(user.getValue()).contains("오늘 왜 안 샀어?").contains("자료글표식");
        verify(usage).tryIncrement(OWNER, DAY, "ask", 3);
    }

    @Test
    @DisplayName("숫자 대조는 그 줄이 인용한 자료와 질문으로만 — 다른 자료에 있는 숫자는 못 찾은 숫자다")
    void figuresAreCheckedAgainstCitedSourcesOnly() {
        reply("{\"lines\":[{\"text\":\"순자산은 $123,456입니다.\",\"refs\":[1]},{\"text\":\"순자산은 $123,456, 물은 값은 $98,765입니다.\",\"refs\":[2]}],\"cannotAnswer\":null}");

        Map<String, Object> check = ask("왜 $98,765에 샀어?").figureCheck();

        assertThat(check).containsEntry("matched", 2).containsEntry("missingTotal", 1);
        assertThat(check.get("missing").toString()).contains("$123,456").contains("line=0");
    }

    @Test
    @DisplayName("근거 없는 줄·모르는 번호만 든 줄·빈 줄은 버린다. 남은 줄은 열 줄·줄당 300자까지이고 숫자 중간에서 자르지 않는다")
    void dropsUngroundedLines() {
        String many = IntStream.range(0, 15).mapToObj(i -> "{\"text\":\"근거 있는 줄 " + i + "\",\"refs\":[1]}").collect(Collectors.joining(","));
        reply("{\"lines\":[{\"text\":\"근거 없음\",\"refs\":[]},{\"text\":\"모르는 번호\",\"refs\":[0,3,99,-1]},{\"text\":\"글자 번호\",\"refs\":[\"1\",1.5]},"
                + "{\"text\":\"  \",\"refs\":[1]},{\"text\":\"둘 다\",\"refs\":[2,99,2,1]}," + many + "],\"cannotAnswer\":null}");

        AskAnswer answer = ask("왜 안 샀어?");

        assertThat(answer.lines()).hasSize(10);
        assertThat(answer.lines().get(0)).isEqualTo(new AskAnswer.Line("둘 다", List.of("intraday:US:claude", "decision:US:claude")));
        assertThat(answer.lines()).extracting(AskAnswer.Line::text).doesNotContain("근거 없음", "모르는 번호", "글자 번호");

        reply("{\"lines\":[{\"text\":\"" + "가".repeat(290) + " 1,234,567,890원\",\"refs\":[1]}],\"cannotAnswer\":null}");
        assertThat(ask("왜 안 샀어?").lines().get(0).text()).isEqualTo("가".repeat(290) + "…");
    }

    @Test
    @DisplayName("근거 있는 줄이 없으면 no_grounded_answer(셈) — cannotAnswer만 있으면 답한 것이다(available true, 줄 없음, 셈)")
    void ungroundedAndCannotAnswer() {
        reply("{\"lines\":[{\"text\":\"근거 없음\",\"refs\":[9]}],\"cannotAnswer\":\" \"}");
        AskAnswer none = ask("왜 안 샀어?");
        assertThat(none.available()).isFalse();
        assertThat(none.reason()).isEqualTo("no_grounded_answer");
        assertThat(none.message()).isNotBlank();
        assertThat(none.quota().used()).isEqualTo(1);

        reply("{\"lines\":[],\"cannotAnswer\":\"자료에 없습니다.\"}");
        AskAnswer cannot = ask("왜 안 샀어?");
        assertThat(cannot.available()).isTrue();
        assertThat(cannot.reason()).isNull();
        assertThat(cannot.lines()).isEmpty();
        assertThat(cannot.cannotAnswer()).isEqualTo("자료에 없습니다.");
        assertThat(cannot.figureCheck()).as("견줄 줄이 없음").isNull();
        assertThat(cannot.quota().used()).isEqualTo(2);

        reply("JSON이 아님");
        assertThat(ask("왜 안 샀어?").reason()).isEqualTo("no_grounded_answer");
    }

    @Test
    @DisplayName("호출 실패는 engine_failed — 과금되지 않은 실패만 되돌리고, 다시 부르지 않는다")
    void unchargedFailuresAreGivenBack() {
        result(new AiService.StructuredResult(false, null, null, "IO", "실패글표식", false, null, null, null, null, 10));
        AskAnswer free = ask("왜 안 샀어?");
        assertThat(free.reason()).isEqualTo("engine_failed");
        assertThat(free.message()).doesNotContain("실패글표식");
        assertThat(free.topics()).containsExactly("DECISION");
        assertThat(free.quota().used()).isZero();
        verify(ai, times(1)).structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt());

        result(new AiService.StructuredResult(false, null, null, "TIMEOUT", "실패글표식", true, null, null, null, null, 60_000));
        AskAnswer charged = ask("왜 안 샀어?");
        assertThat(charged.message()).contains("60초");
        assertThat(charged.quota().used()).isEqualTo(1);
        verify(usage, times(1)).decrement(OWNER, DAY, "ask");
    }

    @Test
    @DisplayName("부르는 사이에 자정을 넘겨도 센 날에서 되돌린다")
    void givesBackOnTheDayItCounted() {
        when(ai.structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt())).thenAnswer(in -> {
            now = NOW.plusSeconds(60);
            return new AiService.StructuredResult(false, null, null, "TIMEOUT", null, false, null, null, null, null, 60_000);
        });
        ask("왜 안 샀어?");
        verify(usage).decrement(OWNER, DAY, "ask");
    }

    @Test
    @DisplayName("계좌 낱말이 있으면 모델도 자료도 부르지 않고 안내만 한다 — 문답이 꺼져 있어도 같다")
    void accountQuestionsNeverReachTheModel() {
        for (boolean enabled : new boolean[]{true, false}) {
            AskAnswer answer = service(enabled).ask(new AskQuestion("토스 계좌 잔고 얼마야?", null, null), AskChannel.WEB);
            assertThat(answer.reason()).isEqualTo("account_question");
            assertThat(answer.message()).contains("계좌 카드");
            assertThat(answer.sources()).isEmpty();
        }
        assertThat(service(true).ask(new AskQuestion("토스 계좌 잔고 얼마야?", null, null), AskChannel.TELEGRAM).message()).contains("화면");
        neverCalled();
        verifyNoInteractions(paper, marketData);
    }

    @Test
    @DisplayName("꺼짐·키 없음·허용 목록 밖·운영자 계정 없음은 부르기 전에 not_configured — 세지 않는다")
    void notConfigured() {
        assertThat(service(false).ask(new AskQuestion("왜?", null, null), AskChannel.WEB).reason()).isEqualTo("not_configured");
        assertThat(service(false).status()).isEqualTo(new AskStatus(false, "not_configured", new AskAnswer.Quota(0, 3), true));
        assertThat(service(true).status()).isEqualTo(new AskStatus(true, null, new AskAnswer.Quota(0, 3), true));
        for (String kind : List.of("NO_KEY", "NOT_ALLOWED")) {
            when(ai.structuredUnusable(anyString())).thenReturn(Optional.of(kind));
            assertThat(ask("왜?").reason()).as(kind).isEqualTo("not_configured");
            assertThat(service(true).status().available()).isFalse();
        }
        when(ai.structuredUnusable(anyString())).thenReturn(Optional.empty());
        when(users.firstOwner()).thenReturn(Optional.empty());
        assertThat(ask("왜?").reason()).isEqualTo("not_configured");
        assertThat(ask("왜?").quota()).as("셀 계정이 없음").isNull();
        when(users.ready()).thenReturn(false);
        assertThat(service(true).status()).isEqualTo(new AskStatus(false, "not_configured", null, true));
        neverCalled();
    }

    @Test
    @DisplayName("읽을 자료가 없으면 no_sources(세지 않음). 자료 하나를 읽다 실패하면 나머지로 답하고 그 이름을 모델에 알린다")
    void missingSources() {
        when(paper.decisions("US")).thenThrow(new IllegalStateException("자료글표식"));
        assertThat(ask("왜 안 샀어?").available()).isTrue();
        ArgumentCaptor<String> user = ArgumentCaptor.forClass(String.class);
        verify(ai).structured(anyString(), anyString(), user.capture(), anyMap(), anyString(), anyInt());
        assertThat(user.getValue()).contains("읽지 못한 자료: 미국 결정");

        when(paper.intraday("US")).thenReturn(List.of());
        AskAnswer answer = ask("왜 안 샀어?");
        assertThat(answer.reason()).isEqualTo("no_sources");
        assertThat(answer.quota().used()).isEqualTo(1);
        verify(ai, times(1)).structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt());
    }

    @Test
    @DisplayName("결정 자료가 길어도 함께 물은 국면을 밀어내지 않는다 — 결정은 맨 뒤에 모아 뒤부터 빠진다")
    void longDecisionsDoNotPushOutTheRest() {
        when(marketData.regime()).thenReturn(new AskSource("regime", "국면 판정", null, "/regime", false, Map.of("지금 판정", "회복")));
        when(paper.decisions("US")).thenReturn(IntStream.range(0, 9)
                .mapToObj(i -> new AskSource("decision:" + i, "시험 결정 " + i, null, null, true, Map.of("요약", "가".repeat(5_900)))).toList());

        AskAnswer answer = ask("국면이 왜 이 판정?");

        assertThat(answer.topics()).containsExactly("DECISION", "REGIME");
        assertThat(answer.sources()).hasSizeLessThan(10).first().extracting(AskAnswer.SourceView::key).isEqualTo("regime");
    }

    @Test
    @DisplayName("하루 상한이면 429 — 설정한 건수와 자정까지의 시간, 모델은 부르지 않는다")
    void dailyLimit() {
        used = 3;
        TooManyRequestsException refused = catchThrowableOfType(TooManyRequestsException.class, () -> ask("왜 안 샀어?"));
        assertThat(refused).hasMessage("오늘 질문 3건을 모두 썼습니다. 자정(KST)에 다시 풀립니다.");
        assertThat(refused.retryAfter()).isEqualTo(Duration.ofSeconds(30));
        verify(ai, never()).structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt());
    }

    @Test
    @DisplayName("앞 질문에 답하는 중이면 429(세지 않음), 끝나면 다시 받는다")
    void oneAtATime() {
        AskService service = service(true);
        AskQuestion question = new AskQuestion("왜 안 샀어?", "US", null);
        when(ai.structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt())).thenAnswer(in -> {
            Throwable[] seen = new Throwable[1];
            Thread other = new Thread(() -> {
                try {
                    service.ask(question, AskChannel.TELEGRAM);
                } catch (RuntimeException e) {
                    seen[0] = e;
                }
            });
            other.start();
            other.join(5_000);
            assertThat(seen[0]).isInstanceOf(TooManyRequestsException.class).hasMessage("앞 질문에 답하는 중입니다.");
            return new AiService.StructuredResult(true, "{\"lines\":[],\"cannotAnswer\":\"없음\"}", "end_turn", null, null, true, 1L, 1L, 0L, 0L, 1);
        });
        assertThat(service.ask(question, AskChannel.WEB).available()).isTrue();
        assertThat(used).isEqualTo(1);
        reply("{\"lines\":[],\"cannotAnswer\":\"없음\"}");
        assertThat(service.ask(question, AskChannel.WEB).available()).isTrue();
    }

    @Test
    @DisplayName("질문 길이(공백 뺀 1~500자)와 시장 값이 틀리면 400")
    void badRequests() {
        AskService service = service(true);
        for (AskQuestion bad : new AskQuestion[]{null, new AskQuestion(null, null, null), new AskQuestion("  ", null, null),
                new AskQuestion("가".repeat(501), null, null), new AskQuestion("왜?", "us", null), new AskQuestion("왜?", "", null)}) {
            assertThatThrownBy(() -> service.ask(bad, AskChannel.WEB)).as(String.valueOf(bad)).isInstanceOf(InvalidRequestException.class);
        }
        neverCalled();
        assertThat(service.ask(new AskQuestion(" " + "왜".repeat(500) + " ", "US", null), AskChannel.WEB).available()).isTrue();
    }

    @Test
    @DisplayName("두 시장을 함께 다룬 답은 market이 null이고, 앞 질문의 주제와 시장을 이어받는다")
    void previousAndBothMarkets() {
        when(paper.review("KR")).thenReturn(Optional.of(new AskSource("review:KR", "복기", null, null, true, Map.of("반복된 오류", "없음"))));
        AskAnswer followed = service(true).ask(new AskQuestion("그럼 다른 건?", null, new AskQuestion.Previous(List.of("REVIEW", "없는주제"), "KR")), AskChannel.WEB);
        assertThat(followed.topics()).containsExactly("REVIEW");
        assertThat(followed.market()).isEqualTo("KR");

        AskAnswer both = service(true).ask(new AskQuestion("왜 안 샀어?", null, null), AskChannel.WEB);
        assertThat(both.available()).isTrue();
        assertThat(both.market()).isNull();
        verify(paper).decisions("KR");
    }

    @Test
    @DisplayName("로그에는 질문·답·자료·실패의 글과 이메일이 없고, 주제와 글자 수는 있다")
    void logsCarryNoText() {
        String question = "질문글표식 왜 안 샀어?";
        reply("{\"lines\":[{\"text\":\"답글표식 45.5%\",\"refs\":[1]}],\"cannotAnswer\":\"답글표식\"}");
        ask(question);
        reply("답글표식 JSON 아님");
        ask(question);
        result(new AiService.StructuredResult(false, null, null, "REFUSAL", "실패글표식", true, 1L, 1L, null, null, 10));
        ask(question);
        when(paper.decisions("US")).thenThrow(new IllegalStateException("자료글표식"));
        used = 0;
        ask(question);
        ask("질문글표식 토스 계좌 잔고");

        String text = logs.list.stream().map(e -> e.getFormattedMessage() + (e.getThrowableProxy() == null ? "" : e.getThrowableProxy().getMessage()))
                .collect(Collectors.joining("\n"));
        assertThat(text).contains("DECISION").contains("질문 " + question.length() + "자").contains("REFUSAL");
        assertThat(text).doesNotContain("질문글표식", "답글표식", "자료글표식", "실패글표식", "example.invalid", "왜 안 샀어");
    }
}
