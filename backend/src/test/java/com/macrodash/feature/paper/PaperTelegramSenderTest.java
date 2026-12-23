package com.macrodash.feature.paper;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 알림을 실제로 보내는 길({@link PaperTelegram#httpSender}) — 127.0.0.1의 가짜 서버와만 말합니다.
 *
 * <p>보내기는 정기 작업 스레드에서 돌고, 실제 매매 작업도 주기 앞뒤에서 이 길로 보냅니다. 여기서 끝나지 않으면 그날 주문이 멈춥니다(QA-1122).
 */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class PaperTelegramSenderTest {

    private static final String TOKEN = "TEST-TOKEN";
    private static final Duration DEADLINE = Duration.ofSeconds(1);
    private static final String OK = "{\"ok\":true}";

    /** 답 하나 — 본문을 다 보내거나, 머리글과 첫 글자만 보내고 멈춥니다. */
    private record Answer(int status, String body, boolean stalls) {
    }

    private final BlockingQueue<Answer> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> requestLines = new LinkedBlockingQueue<>();
    private final CountDownLatch clientLeft = new CountDownLatch(1);
    private ServerSocket server;
    private Thread acceptor;

    @BeforeEach
    void setUp() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        acceptor = Thread.ofVirtual().start(() -> {
            while (!server.isClosed()) {
                try {
                    Socket socket = server.accept();
                    Thread.ofVirtual().start(() -> serve(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    @AfterEach
    void tearDown() throws IOException {
        server.close();
    }

    private void serve(Socket socket) {
        try (socket) {
            InputStream in = socket.getInputStream();
            while (true) {
                String head = readHead(in);
                if (head == null) {
                    return;
                }
                requestLines.add(head);
                Answer answer = answers.take();
                byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 " + answer.status() + " X\r\nContent-Type: application/json\r\nContent-Length: " + body.length + "\r\n\r\n";
                socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(body, 0, answer.stalls() ? 1 : body.length);
                socket.getOutputStream().flush();
                if (answer.stalls()) {
                    if (in.read() < 0) {
                        clientLeft.countDown();
                    }
                    return;
                }
            }
        } catch (IOException e) {
            clientLeft.countDown();       // 상대가 연결을 버림(RST)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 요청 하나를 본문까지 읽고 머리글을 돌려줍니다. 연결이 끝났으면 null. */
    private static String readHead(InputStream in) throws IOException {
        StringBuilder head = new StringBuilder();
        while (!head.toString().endsWith("\r\n\r\n")) {
            int c = in.read();
            if (c < 0) {
                return null;
            }
            head.append((char) c);
        }
        int length = head.toString().lines().map(line -> line.split(":", 2)).filter(pair -> pair[0].equalsIgnoreCase("content-length"))
                .mapToInt(pair -> Integer.parseInt(pair[1].strip())).findFirst().orElse(0);
        in.readNBytes(length);
        return head.toString();
    }

    /** 실제 길로 보내되 주소만 가짜 서버로 바꾼 봇. */
    private PaperTelegram telegram(Duration deadline) {
        PaperTelegram.Sender real = PaperTelegram.httpSender(deadline);
        URI local = URI.create("http://127.0.0.1:" + server.getLocalPort() + "/bot" + TOKEN + "/sendMessage");
        return new PaperTelegram(TOKEN, "1", Map.of(), JsonMapper.builder().build(), (uri, json) -> real.post(local, json));
    }

    @Test
    @DisplayName("QA-1122: 머리글만 오고 본문이 멎은 답 — 시한에 끊고 실패로 돌려주며, 그 연결은 버리고 다음 글은 나간다")
    void stalledBodyHitsTheDeadline() throws Exception {
        PaperTelegram telegram = telegram(DEADLINE);
        answers.add(new Answer(200, OK, true));

        long started = System.nanoTime();
        String failure = telegram.send("글");
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));

        assertThat(failure).startsWith("HttpTimeoutException: ").contains("1000ms").doesNotContain(TOKEN).doesNotContain("127.0.0.1");
        assertThat(clientLeft.await(5, TimeUnit.SECONDS)).as("끊은 연결을 풀에 남기지 않음").isTrue();

        answers.add(new Answer(200, OK, false));
        assertThat(telegram.send("글")).isNull();
        assertThat(requestLines).hasSize(2);
    }

    @Test
    @DisplayName("온전한 답과 거절은 그대로 — 200이면 보냄, 거절은 상태와 사유, 연결 실패는 종류")
    void repliesAreReadAsBefore() throws Exception {
        PaperTelegram telegram = telegram(Duration.ofSeconds(10));
        answers.add(new Answer(200, OK, false));
        assertThat(telegram.send("글")).isNull();

        answers.add(new Answer(403, "{\"ok\":false,\"description\":\"Forbidden: bot was blocked\"}", false));
        assertThat(telegram.send("글")).isEqualTo("HTTP 403 — Forbidden: bot was blocked");

        server.close();
        acceptor.join();        // 받는 스레드가 빠져나와야 포트가 실제로 닫힘(QA-1146 — 그 전에는 가짜 서버가 요청을 받아 답 없이 붙들고 있음)
        PaperTelegram unreachable = telegram(Duration.ofSeconds(10));
        assertThat(unreachable.send("글")).startsWith("ConnectException").doesNotContain(TOKEN);
    }
}
