package com.macrodash.feature.askbot;

import com.macrodash.feature.askbot.TelegramAskClient.Failure;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.List;

import static com.macrodash.feature.askbot.FakeTelegram.CHAT;
import static com.macrodash.feature.askbot.FakeTelegram.MAPPER;
import static com.macrodash.feature.askbot.FakeTelegram.TOKEN;
import static com.macrodash.feature.askbot.FakeTelegram.error;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** 문답 봇의 Bot API 호출 — 가짜 텔레그램(127.0.0.1)과만 말합니다. */
@Timeout(60)
@ExtendWith(OutputCaptureExtension.class)
class TelegramAskClientTest {

    private static final Duration LONG = Duration.ofSeconds(50);
    private static final Duration SHORT = Duration.ofMillis(300);

    private FakeTelegram telegram;

    @BeforeEach
    void setUp() throws Exception {
        telegram = new FakeTelegram();
    }

    @AfterEach
    void tearDown() {
        telegram.close();
    }

    private TelegramAskClient client(String token, Duration poll, Duration call) {
        return new TelegramAskClient(telegram.api(), token, CHAT, MAPPER, poll, call);
    }

    @Test
    @DisplayName("HTTP/2로 올리지 않는다 — 시한에 끊은 요청의 죽은 연결을 다음 요청이 다시 쓰지 않게")
    void staysOnHttp1() throws Exception {
        client(TOKEN, LONG, LONG).poll();
        assertThat(telegram.polls).hasSize(1);
        assertThat(telegram.upgrades).hasValue(0);
    }

    @Test
    @DisplayName("받기는 50초 대기·글만(message)·offset 없음, 확인은 다음 번호로 기다리지 않는 받기")
    void requestShapes() throws Exception {
        telegram.push(41, "{\"update_id\":41}");
        TelegramAskClient client = client(TOKEN, LONG, LONG);

        assertThat(client.poll()).extracting(update -> update.path("update_id").asLong()).containsExactly(41L);
        client.confirm(41);
        assertThat(client.poll()).isEmpty();

        assertThat(telegram.polls.get(0)).isEqualTo(MAPPER.readTree("{\"timeout\":50,\"limit\":100,\"allowed_updates\":[\"message\"]}"));
        assertThat(telegram.polls.get(1)).isEqualTo(MAPPER.readTree("{\"offset\":42,\"timeout\":0,\"limit\":1,\"allowed_updates\":[\"message\"]}"));
        assertThat(TelegramAskClient.POLL_DEADLINE).as("긴 받기보다 길게").isGreaterThan(Duration.ofSeconds(TelegramAskClient.POLL_SECONDS));
    }

    @Test
    @DisplayName("보내기 — 설정의 대화방으로 MarkdownV2, 링크 미리보기 끔, 단추 일곱 개")
    void sendsToTheConfiguredChat() throws Exception {
        client(TOKEN, LONG, LONG).send("*굵게* 끝\\.");

        JsonNode body = telegram.sent.getFirst();
        assertThat(body.path("chat_id").asLong()).isEqualTo(CHAT);
        assertThat(body.path("text").asString()).isEqualTo("*굵게* 끝\\.");
        assertThat(body.path("parse_mode").asString()).isEqualTo("MarkdownV2");
        assertThat(body.path("link_preview_options").path("is_disabled").asBoolean()).isTrue();
        assertThat(body.path("reply_markup")).isEqualTo(MAPPER.readTree("""
                {"keyboard":[["상태","보유","결정"],["주문","체결","브리핑"],["도움말"]],"resize_keyboard":true,"is_persistent":true}"""));
    }

    @Test
    @DisplayName("서식을 거절하면(400) 표시를 떼고 평문으로 한 번 더 — 그것도 안 되면 실패")
    void retriesAsPlainText() throws Exception {
        telegram.answerNext("보내기", 400, error(400, "Bad Request: can't parse entities"));
        client(TOKEN, LONG, LONG).send("*굵게* 3\\.8%");

        assertThat(telegram.texts()).containsExactly("*굵게* 3\\.8%", "굵게 3.8%");
        assertThat(telegram.sent.get(1).has("parse_mode")).isFalse();

        telegram.answerNext("보내기", 400, error(400, "first"));
        telegram.answerNext("보내기", 400, error(400, "second"));
        Failure failure = catchThrowableOfType(Failure.class, () -> client(TOKEN, LONG, LONG).send("글"));
        assertThat(failure).hasMessage("HTTP 400 — second");
    }

    @Test
    @DisplayName("본문이 멎은 서버 — 머리글이 왔어도 전체 시한에서 끊음(받기·확인·보내기 모두)")
    void stalledBodyHitsTheDeadline() {
        for (String kind : new String[]{"받기", "확인", "보내기"}) {
            telegram.answerNext(kind, 0, "");
        }
        TelegramAskClient client = client(TOKEN, SHORT, SHORT);

        for (ThrowingCallable call : List.<ThrowingCallable>of(client::poll, () -> client.confirm(1), () -> client.send("글"))) {
            Failure failure = catchThrowableOfType(Failure.class, call);
            assertThat(failure.status).isZero();
            assertThat(failure).hasMessageContaining("300ms");
        }
    }

    @Test
    @DisplayName("429는 알려 준 쉴 시간을 읽고, 없으면 null. 200이어도 ok가 아니거나 읽을 수 없으면 실패")
    void readsFailures() {
        TelegramAskClient client = client(TOKEN, LONG, LONG);
        telegram.answerNext("받기", 429, "{\"ok\":false,\"description\":\"Too Many Requests\",\"parameters\":{\"retry_after\":17}}");
        telegram.answerNext("받기", 429, error(429, "Too Many Requests"));
        telegram.answerNext("받기", 502, "<html>bad gateway</html>");
        telegram.answerNext("받기", 200, "{\"ok\":false}");
        telegram.answerNext("받기", 200, "글이 아님");
        telegram.answerNext("받기", 200, "");

        assertThat(catchThrowableOfType(Failure.class, client::poll).retryAfter).isEqualTo(Duration.ofSeconds(17));
        assertThat(catchThrowableOfType(Failure.class, client::poll).retryAfter).isNull();
        assertThat(catchThrowableOfType(Failure.class, client::poll)).hasMessage("HTTP 502");
        for (int i = 0; i < 3; i++) {
            assertThat(catchThrowableOfType(Failure.class, client::poll).status).isZero();
        }
    }

    @Test
    @DisplayName("오류 글과 로그에 토큰이 없음 — 텔레그램 설명·연결 실패·시한 초과·주소로 못 쓰는 토큰")
    void neverShowsTheToken(CapturedOutput output) {
        telegram.answerNext("받기", 500, error(500, "failed /bot" + TOKEN + "/getUpdates"));
        telegram.answerNext("받기", 0, "");
        telegram.answerNext("보내기", 400, error(400, "bad " + TOKEN));
        telegram.answerNext("보내기", 500, error(500, "bad " + TOKEN));
        TelegramAskClient client = client(TOKEN, LONG, LONG);
        String broken = TOKEN + " 띄어 씀";
        TelegramAskClient nowhere = new TelegramAskClient("http://127.0.0.1:1", TOKEN, CHAT, MAPPER, LONG, LONG);

        List<Failure> failures = List.of(catchThrowableOfType(Failure.class, client::poll),
                catchThrowableOfType(Failure.class, client(TOKEN, SHORT, LONG)::poll),
                catchThrowableOfType(Failure.class, () -> client.send("글")), catchThrowableOfType(Failure.class, nowhere::poll),
                catchThrowableOfType(Failure.class, client(broken, LONG, LONG)::poll));

        assertThat(failures.getFirst()).hasMessage("HTTP 500 — failed /bot***/getUpdates");
        assertThat(failures.get(3)).hasMessageStartingWith("연결 실패(");
        for (Failure failure : failures) {
            StringWriter trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace));
            assertThat(trace.toString()).doesNotContain(TOKEN);
            assertThat(failure.getCause()).isNull();
        }
        assertThat(output.getAll()).doesNotContain(TOKEN);
    }
}
