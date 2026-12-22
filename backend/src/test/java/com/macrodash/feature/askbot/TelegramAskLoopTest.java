package com.macrodash.feature.askbot;

import com.macrodash.feature.ask.AskAnswer;
import com.macrodash.feature.ask.AskChannel;
import com.macrodash.feature.ask.AskQuestion;
import com.macrodash.feature.ask.AskService;
import com.macrodash.feature.paper.MarkdownV2Check;
import com.macrodash.feature.paper.PaperAskReader;
import com.macrodash.feature.paper.PaperTelegram;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigUtils;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.env.MapPropertySource;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.macrodash.feature.askbot.FakeTelegram.CHAT;
import static com.macrodash.feature.askbot.FakeTelegram.MAPPER;
import static com.macrodash.feature.askbot.FakeTelegram.TOKEN;
import static com.macrodash.feature.askbot.FakeTelegram.error;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 문답 봇의 받기 고리 — 가짜 텔레그램(127.0.0.1)과 가짜 문답 서비스로. 대부분은 받기 한 번({@code cycle})을 시험 스레드에서 돌리고, 쉬는 시간은 재지 않고
 * 적기만 합니다. 스레드는 닫힘 시험에서만 띄우며 신호(래치)로 맞춥니다.
 */
@Timeout(60)
@ExtendWith(OutputCaptureExtension.class)
class TelegramAskLoopTest {

    private static final Instant NOW = Instant.parse("2026-12-22T03:00:00Z");
    private static final String QUESTION = "오늘 왜 안 샀어?";

    private final PaperAskReader paper = mock(PaperAskReader.class);
    private final AskService asks = mock(AskService.class);
    private final PaperTelegram ops = mock(PaperTelegram.class);
    private final List<Duration> pauses = new ArrayList<>();
    private volatile Instant now = NOW;
    private FakeTelegram telegram;
    private TelegramAskLoop loop;

    @BeforeEach
    void setUp() throws Exception {
        telegram = new FakeTelegram();
        when(asks.ask(any(), any())).thenAnswer(call -> {
            telegram.events.add("AI");
            return answer("답입니다");
        });
        loop = loop(true, TOKEN, Long.toString(CHAT), true);
        assertThat(loop.connect()).isTrue();
    }

    @AfterEach
    void tearDown() {
        telegram.close();
    }

    private TelegramAskLoop loop(boolean enabled, String token, String chatId, boolean scheduler) {
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        };
        return new TelegramAskLoop(enabled, token, chatId, scheduler, new TelegramAskCommands(paper, asks, ""), ops, MAPPER, telegram.api(), clock,
                pauses::add);
    }

    private static AskAnswer answer(String text) {
        return new AskAnswer(true, null, null, List.of(new AskAnswer.Line(text, List.of())), null, List.of(), List.of("DECISION"), null, null, "claude-test",
                "2026-12-22 12:00 KST", new AskAnswer.Quota(1, 40));
    }

    /** 운영자가 1:1 대화에 쓴 글 하나. */
    private void push(long id, String text) {
        push(id, text, NOW);
    }

    private void push(long id, String text, Instant at) {
        telegram.push(id, update(id, "message", "private", CHAT, CHAT, false, at, "\"text\":\"" + text + "\""));
    }

    private static String update(long id, String kind, String chatType, long chat, long from, boolean bot, Instant at, String rest) {
        return "{\"update_id\":" + id + ",\"" + kind + "\":{\"message_id\":1,\"date\":" + at.getEpochSecond() + ",\"chat\":{\"id\":" + chat + ",\"type\":\""
                + chatType + "\"},\"from\":{\"id\":" + from + ",\"is_bot\":" + bot + "}," + rest + "}}";
    }

    private void verifyAsked(int times) {
        verify(asks, times(times)).ask(any(), any());
    }

    // ------------------------------------------------------------------ 확인의 차례

    @Test
    @DisplayName("자유 질문은 AI를 부르기 전에 확인, 고정 명령은 답을 보낸 뒤 확인. 확인한 뒤의 받기에는 offset이 없음")
    void confirmOrder() throws Exception {
        push(41, QUESTION);
        push(42, "보유");
        assertThat(loop.cycle()).isTrue();
        assertThat(loop.cycle()).isTrue();

        assertThat(telegram.events).containsExactly("받기", "확인 41", "AI", "보내기", "보내기", "확인 42", "받기", "기다림");
        assertThat(telegram.texts().get(0)).contains("답입니다");
        assertThat(telegram.polls.getLast().has("offset")).isFalse();
        verify(asks).ask(new AskQuestion(QUESTION, null, null), AskChannel.TELEGRAM);
        assertThat(pauses).isEmpty();
    }

    @Test
    @DisplayName("Start·모르는 명령·단추 글자·실제 계좌 질문은 AI 0회 — 답하고 확인")
    void fixedRepliesNeverCallTheModel() throws Exception {
        List<String> texts = List.of("/start", "/holding", "상태", "보유", "결정", "주문", "체결", "브리핑", "도움말", "ISA 잔고 알려 줘");
        for (int i = 0; i < texts.size(); i++) {
            push(100 + i, texts.get(i));
        }
        loop.cycle();

        assertThat(telegram.sent).hasSize(texts.size());
        assertThat(telegram.events).doesNotContain("AI").endsWith("보내기", "확인 109");
        verifyNoInteractions(asks);
    }

    @Test
    @DisplayName("확인이 실패하면 AI 0회·뒤의 글도 건드리지 않음 — 다음 받기에서 다시 받아 한 번만 부름")
    void noModelCallWithoutConfirmation() throws Exception {
        push(41, QUESTION);
        push(42, "보유");
        telegram.answerNext("확인", 500, error(500, "restart"));
        assertThat(loop.cycle()).isTrue();

        assertThat(telegram.events).containsExactly("받기", "확인 41");
        verifyAsked(0);
        assertThat(pauses).containsExactly(Duration.ofSeconds(1));

        loop.cycle();
        assertThat(telegram.events).endsWith("받기", "확인 41", "AI", "보내기", "보내기", "확인 42");
        verifyAsked(1);
    }

    @Test
    @DisplayName("명령의 확인이 실패해 같은 글이 다시 와도 두 번 답하지 않고 확인만 다시 함")
    void answeredCommandIsOnlyConfirmedAgain() throws Exception {
        push(41, "보유");
        telegram.answerNext("확인", 502, "");
        loop.cycle();
        loop.cycle();

        assertThat(telegram.events).containsExactly("받기", "보내기", "확인 41", "받기", "확인 41");
        assertThat(telegram.sent).hasSize(1);
    }

    @Test
    @DisplayName("같은 질문을 두 번 사지 않음 — 확인한 글이 다시 와도 번호로 가림")
    void neverBuysTheSameQuestionTwice() throws Exception {
        push(41, QUESTION);
        loop.cycle();
        push(41, QUESTION);
        loop.cycle();

        verifyAsked(1);
        assertThat(telegram.events).endsWith("받기", "확인 41");
    }

    @Test
    @DisplayName("번호가 작아진 글도 받음 — 크기가 아니라 같은 값인지로만 가림")
    void acceptsSmallerNumbers() throws Exception {
        push(900_000, "보유");
        loop.cycle();
        push(12, QUESTION);
        loop.cycle();

        verifyAsked(1);
        assertThat(telegram.events).endsWith("받기", "확인 12", "AI", "보내기");
    }

    @Test
    @DisplayName("답을 끝내 보내지 못한 명령도 확인하고 넘어감 — 잠깐의 실패는 세 번까지, 429는 알려 준 만큼 쉼")
    void failedSendIsConfirmed() throws Exception {
        push(41, "보유");
        push(42, "주문");
        telegram.answerNext("보내기", 502, "");
        telegram.answerNext("보내기", 429, "{\"ok\":false,\"parameters\":{\"retry_after\":7}}");
        telegram.answerNext("보내기", 502, "");
        telegram.answerNext("보내기", 403, error(403, "bot was blocked"));
        assertThat(loop.cycle()).isTrue();

        assertThat(telegram.events).containsExactly("받기", "보내기", "보내기", "보내기", "확인 41", "보내기", "확인 42");
        assertThat(pauses).containsExactly(Duration.ofSeconds(1), Duration.ofSeconds(7));
    }

    @Test
    @DisplayName("여러 통이면 차례로, 통 사이를 쉼")
    void spacesPieces() throws Exception {
        when(asks.ask(any(), any())).thenReturn(answer("가나다라마바사 ".repeat(1_000)));
        push(41, QUESTION);
        loop.cycle();

        assertThat(telegram.sent).hasSize(3);
        assertThat(pauses).containsExactly(TelegramAskLoop.SPACING, TelegramAskLoop.SPACING);
    }

    // ------------------------------------------------------------------ 받는 글

    @Test
    @DisplayName("허용 목록 — 다른 대화방·다른 사람·그룹·봇·전달·고친 글·글 없는 글은 답 없이 버리고 건수만 적음. 버린 글만 있어도 확인해 다음 받기가 기다림")
    void dropsEverythingElse(CapturedOutput output) throws Exception {
        String text = "\"text\":\"비밀 낱말\"";
        long stranger = 2000000002L;
        telegram.push(1, update(1, "message", "private", stranger, stranger, false, NOW, text));
        telegram.push(2, update(2, "message", "private", CHAT, stranger, false, NOW, text));
        telegram.push(3, update(3, "message", "private", stranger, CHAT, false, NOW, text));
        telegram.push(4, update(4, "message", "group", CHAT, CHAT, false, NOW, text));
        telegram.push(5, update(5, "message", "private", CHAT, CHAT, true, NOW, text));
        telegram.push(6, update(6, "message", "private", CHAT, CHAT, false, NOW, text + ",\"forward_origin\":{\"type\":\"user\"}"));
        telegram.push(7, update(7, "edited_message", "private", CHAT, CHAT, false, NOW, text));
        telegram.push(8, update(8, "message", "private", CHAT, CHAT, false, NOW, "\"photo\":[]"));
        telegram.push(9, "{\"update_id\":9,\"callback_query\":{\"data\":\"비밀 낱말\"}}");
        loop.cycle();
        loop.cycle();

        assertThat(telegram.events).containsExactly("받기", "확인 9", "받기", "기다림");
        assertThat(telegram.sent).isEmpty();
        verifyNoInteractions(asks, paper);
        assertThat(output.getAll()).contains("9건을 버림").doesNotContain("비밀 낱말", Long.toString(stranger), Long.toString(CHAT));
    }

    @Test
    @DisplayName("10분 넘은 글은 답하지 않고, 확인한 뒤 한 통으로 묶어 알림. 딱 10분은 답함")
    void bundlesStaleMessages() throws Exception {
        push(41, QUESTION, NOW.minus(TelegramAskLoop.STALE).minusSeconds(1));
        push(42, "/start", NOW.minus(Duration.ofHours(5)));
        push(43, "도움말", NOW.minus(TelegramAskLoop.STALE));
        loop.cycle();

        assertThat(telegram.events).containsExactly("받기", "확인 42", "보내기", "보내기", "확인 43");
        assertThat(telegram.texts().get(0)).contains("온 글 2개에는 답하지 않았습니다");
        verifyAsked(0);

        push(44, QUESTION, NOW.minus(Duration.ofHours(1)));
        loop.cycle();
        assertThat(telegram.events).endsWith("받기", "확인 44", "보내기");
        verifyAsked(0);
    }

    @Test
    @DisplayName("답은 들어온 글이 아니라 설정의 대화방으로 — 로그에 질문과 답이 없음")
    void repliesOnlyToTheConfiguredChat(CapturedOutput output) throws Exception {
        push(41, QUESTION);
        loop.cycle();
        assertThat(telegram.sent).extracting(body -> body.path("chat_id").asLong()).containsExactly(CHAT);
        assertThat(output.getAll()).doesNotContain(QUESTION, "답입니다", TOKEN, Long.toString(CHAT));
    }

    // ------------------------------------------------------------------ 실패

    @Test
    @DisplayName("5xx·읽을 수 없는 답은 1초에서 60초까지 두 배씩 물러나고, 한 번 되면 처음으로")
    void backsOff() throws Exception {
        for (int i = 0; i < 8; i++) {
            telegram.answerNext("받기", 502, "");
            assertThat(loop.cycle()).isTrue();
        }
        assertThat(pauses).extracting(Duration::toSeconds).containsExactly(1L, 2L, 4L, 8L, 16L, 32L, 60L, 60L);

        loop.cycle();
        telegram.answerNext("받기", 200, "읽을 수 없음");
        loop.cycle();
        assertThat(pauses.getLast()).isEqualTo(Duration.ofSeconds(1));
        verifyNoInteractions(ops);
    }

    @Test
    @DisplayName("429는 알려 준 만큼, 안 알려 주면 60초")
    void waitsAsTold() throws Exception {
        telegram.answerNext("받기", 429, "{\"ok\":false,\"parameters\":{\"retry_after\":33}}");
        telegram.answerNext("받기", 429, "{\"ok\":false}");
        loop.cycle();
        loop.cycle();
        assertThat(pauses).containsExactly(Duration.ofSeconds(33), Duration.ofSeconds(60));
    }

    @Test
    @DisplayName("409는 5초 뒤 다시, 2분을 넘기면 운영 봇으로 한 번 알리고 1분마다")
    void conflict() throws Exception {
        for (Duration at : List.of(Duration.ZERO, Duration.ofMinutes(2), Duration.ofSeconds(121), Duration.ofMinutes(5))) {
            now = NOW.plus(at);
            telegram.answerNext("받기", 409, error(409, "Conflict"));
            assertThat(loop.cycle()).isTrue();
        }
        assertThat(pauses).extracting(Duration::toSeconds).containsExactly(5L, 5L, 60L, 60L);
        ArgumentCaptor<String> told = ArgumentCaptor.forClass(String.class);
        verify(ops, times(1)).send(told.capture());
        assertThat(told.getValue()).contains("409").doesNotContain(TOKEN);
    }

    @Test
    @DisplayName("401·404는 멈추고 운영 봇으로 한 번 알림(토큰 없음) — 확인에서 나도 같음")
    void stopsWhenTheTokenIsRefused(CapturedOutput output) throws Exception {
        telegram.answerNext("받기", 401, error(401, "Unauthorized " + TOKEN));
        assertThat(loop.cycle()).isFalse();
        push(41, QUESTION);
        telegram.answerNext("확인", 404, error(404, "Not Found"));
        assertThat(loop.cycle()).isFalse();

        ArgumentCaptor<String> told = ArgumentCaptor.forClass(String.class);
        verify(ops, times(2)).send(told.capture());
        assertThat(told.getAllValues()).allSatisfy(text -> assertThat(text).contains("멈췄습니다").doesNotContain(TOKEN));
        assertThat(told.getAllValues()).allSatisfy(text -> assertThat(MarkdownV2Check.problems(text)).isEmpty());
        assertThat(output.getAll()).doesNotContain(TOKEN);
        verifyAsked(0);
        assertThat(pauses).isEmpty();
    }

    // ------------------------------------------------------------------ 시작과 정지

    @Test
    @DisplayName("스위치·토큰·대화방(양의 정수)·스케줄러 가운데 하나라도 아니면 시작하지 않음 — 경고에 값이 없음")
    void startConditions(CapturedOutput output) {
        String chat = Long.toString(CHAT);
        for (TelegramAskLoop off : List.of(loop(false, TOKEN, chat, true), loop(true, " ", chat, true), loop(true, null, chat, true),
                loop(true, TOKEN, "", true), loop(true, TOKEN, null, true), loop(true, TOKEN, "-" + chat, true), loop(true, TOKEN, "0", true),
                loop(true, TOKEN, "비밀방", true), loop(true, TOKEN, chat, false))) {
            off.start();
            assertThat(off.connect()).isFalse();
        }
        assertThat(Thread.getAllStackTraces().keySet()).extracting(Thread::getName).doesNotContain("telegram-ask");
        assertThat(telegram.events).isEmpty();
        assertThat(output.getAll()).contains("텔레그램 문답을 시작하지 않음").doesNotContain(TOKEN, chat, "비밀방");
    }

    @Test
    @DisplayName("긴 받기를 기다리는 중에 뿌리 컨텍스트가 닫히면 바로 끝남. 자식 컨텍스트가 닫히는 것은 무시")
    void stopsWhileWaiting() throws Exception {
        telegram.holding = new CountDownLatch(1);
        loop.start();
        assertThat(telegram.holding.await(30, TimeUnit.SECONDS)).isTrue();
        Thread thread = loopThread();

        try (GenericApplicationContext root = new GenericApplicationContext(); GenericApplicationContext child = new GenericApplicationContext(root)) {
            loop.stop(new ContextClosedEvent(child));
            assertThat(thread.isInterrupted()).isFalse();
            loop.stop(new ContextClosedEvent(root));
        }
        thread.join(30_000);

        assertThat(thread.isAlive()).isFalse();
        assertThat(thread.isDaemon()).isTrue();
        assertThat(telegram.events).containsExactly("받기", "기다림");
    }

    @Test
    @DisplayName("닫힌 뒤에는 확인·AI 호출·보내기 0회 — 진행 중이던 답도 보내지 않음")
    void nothingAfterClosing() throws Exception {
        CountDownLatch asked = new CountDownLatch(1);
        doAnswer(call -> {
            asked.countDown();
            // 깨우기(인터럽트)를 받을 때까지 답을 만드는 중 — 받은 뒤에는 답을 돌려줍니다.
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return answer("늦은 답");
        }).when(asks).ask(any(), any());
        push(41, QUESTION);
        push(42, QUESTION);
        loop.start();
        assertThat(asked.await(30, TimeUnit.SECONDS)).isTrue();
        Thread thread = loopThread();
        try (GenericApplicationContext root = new GenericApplicationContext()) {
            loop.stop(new ContextClosedEvent(root));
        }
        thread.join(30_000);

        assertThat(thread.isAlive()).isFalse();
        assertThat(telegram.events).containsExactly("받기", "확인 41");
        verifyAsked(1);
    }

    @Test
    @DisplayName("받아 온 글이 있어도 닫힘 표시 뒤에는 확인하지 않음")
    void noConfirmationAfterClosing() throws Exception {
        push(41, QUESTION);
        try (GenericApplicationContext root = new GenericApplicationContext()) {
            loop.stop(new ContextClosedEvent(root));
        }
        assertThatThrownBy(loop::cycle).isInstanceOf(InterruptedException.class);
        assertThat(telegram.events).containsExactly("받기");
        verify(asks, never()).ask(any(), any());
    }

    @Test
    @DisplayName("스프링 빈으로 뜨고 기동 이벤트에서 시작 조건을 봄 — 설정 이름 넷을 실제로 읽음")
    void wiresAsBeans(CapturedOutput output) {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("dashboard.ask.telegram.enabled", "true",
                    "dashboard.ask.telegram.bot-token", TOKEN, "dashboard.paper.telegram-chat-id", "" + CHAT, "dashboard.scheduler.enabled", "false")));
            context.registerBean(PaperAskReader.class, () -> paper);
            context.registerBean(AskService.class, () -> asks);
            context.registerBean(PaperTelegram.class, () -> ops);
            context.registerBean(ObjectMapper.class, () -> MAPPER);
            AnnotationConfigUtils.registerAnnotationConfigProcessors(context);
            context.registerBean(TelegramAskCommands.class);
            context.registerBean(TelegramAskLoop.class);
            context.refresh();
            context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));
        }
        assertThat(output.getAll()).contains("TELEGRAM_ASK_BOT_TOKEN 있음 · TELEGRAM_CHAT_ID 있음 · 스케줄러(dashboard.scheduler.enabled)=false");
        verifyNoInteractions(ops);
    }

    private static Thread loopThread() {
        return Thread.getAllStackTraces().keySet().stream().filter(thread -> "telegram-ask".equals(thread.getName())).findFirst().orElseThrow();
    }
}
