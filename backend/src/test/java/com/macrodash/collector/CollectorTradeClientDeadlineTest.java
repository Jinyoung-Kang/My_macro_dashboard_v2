package com.macrodash.collector;

import com.macrodash.collector.CollectorTradeClient.Outcome;
import com.macrodash.config.AppProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 실제 매매 요청의 시한과 결과 분류(QA-1151) — 주문·취소·조회 세 자리 모두에서 127.0.0.1의 가짜 수집기와만 말합니다.
 *
 * <p>주문·취소에서 NOT_SENT는 '토스로 나가지 않았음이 확실'이라 새 키로 다시 보낼 수 있는 분류입니다. 수집기에 닿은 요청이 NOT_SENT가 되면 같은 주문이 두 번 나갈 수
 * 있으므로, 시한을 거는 방식이 바뀌어도 이 분류는 그대로여야 합니다. 본문이 멎은 답에서 부른 스레드가 풀려나지 않으면 실제 매매 주기가 그날 다시 돌지 않습니다.
 */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CollectorTradeClientDeadlineTest {

    private static final String ORDER_ID = "TossOrd_SyntheticId-0001";
    private static final String ORDER_BODY = CollectorTradeClient.orderBody("3f2b8c1e-6a4d-4f7b-9c0e-123456789abc", "005930", "BUY", "DAY", 1,
            Instant.parse("2026-11-05T23:50:31Z"));
    /** 세 자리 모두가 온전히 읽는 답. */
    private static final String OK = "{\"ok\":true,\"orders\":[],\"outcome\":\"ACCEPTED\",\"orderId\":\"" + ORDER_ID + "\"}";
    private static final Duration LONG = Duration.ofSeconds(10);
    private static final Duration SHORT = Duration.ofSeconds(1);

    /** 결과 분류와 사유 코드 — 조회에는 분류가 없습니다(null). */
    private record Result(Outcome outcome, String code) {
    }

    /** 요청이 나가는 세 자리. */
    private enum Place {
        ORDER(client -> {
            CollectorTradeClient.OrderResult result = client.placeOrder(ORDER_BODY);
            return new Result(result.outcome(), result.code());
        }),
        CANCEL(client -> {
            CollectorTradeClient.CancelResult result = client.cancelOrder(ORDER_ID);
            return new Result(result.outcome(), result.code());
        }),
        READ(client -> new Result(null, client.openOrders().reason()));

        private final Function<CollectorTradeClient, Result> call;

        Place(Function<CollectorTradeClient, Result> call) {
            this.call = call;
        }

        Result call(CollectorTradeClient client) {
            return call.apply(client);
        }

        Result expect(Outcome outcome, String code) {
            return new Result(this == READ ? null : outcome, code);
        }
    }

    /** 가짜 수집기의 답 — 머리글은 늘 200이고, 본문을 다 보내거나 앞부분만 보낸 뒤 멎거나 끊습니다. */
    private enum Answer { WHOLE, STALLS, CUT }

    private final BlockingQueue<Answer> answers = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> requestBodies = new LinkedBlockingQueue<>();
    private final Queue<Socket> connections = new ConcurrentLinkedQueue<>();
    private final CountDownLatch clientLeft = new CountDownLatch(1);
    private ServerSocket server;
    private Thread acceptor;

    @BeforeEach
    void setUp() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        acceptor = Thread.ofVirtual().start(() -> {
            while (true) {
                try {
                    Socket socket = server.accept();
                    connections.add(socket);
                    Thread.ofVirtual().start(() -> serve(socket));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    @AfterEach
    void tearDown() throws Exception {
        server.close();
        acceptor.join();        // 받는 스레드가 빠져나와야 포트가 실제로 닫히고, 그 뒤에는 새 연결이 생기지 않음(QA-1146)
        for (Socket socket : connections) {
            socket.close();
        }
    }

    private void serve(Socket socket) {
        try (socket) {
            InputStream in = socket.getInputStream();
            while (true) {
                String body = readRequest(in);
                if (body == null) {
                    return;
                }
                requestBodies.add(body);
                Answer answer = answers.take();
                byte[] bytes = OK.getBytes(StandardCharsets.UTF_8);
                String head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + bytes.length + "\r\n\r\n";
                socket.getOutputStream().write(head.getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(bytes, 0, answer == Answer.WHOLE ? bytes.length : 10);
                socket.getOutputStream().flush();
                if (answer == Answer.STALLS && in.read() < 0) {
                    clientLeft.countDown();
                }
                if (answer != Answer.WHOLE) {
                    return;
                }
            }
        } catch (IOException e) {
            clientLeft.countDown();       // 상대가 연결을 버림(RST)
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** 요청 하나를 끝까지 읽고 본문을 돌려줍니다(본문이 없으면 빈 글). 연결이 끝났으면 null. */
    private static String readRequest(InputStream in) throws IOException {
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
        return new String(in.readNBytes(length), StandardCharsets.UTF_8);
    }

    private static CollectorTradeClient client(int port, Duration connect, Duration read) {
        AppProperties properties = new AppProperties();
        properties.setCollectorUrl("http://127.0.0.1:" + port);
        properties.setCollectorToken("test-service-token");
        return new CollectorTradeClient(properties, new ObjectMapper(), connect, read, read, read);
    }

    private CollectorTradeClient client(Duration read) {
        return client(server.getLocalPort(), LONG, read);
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("QA-1151: 머리글 200 뒤 본문이 멎음 — 시한에 끊고 결과 모름(collector-timeout), 요청은 한 번, 그 연결은 버리고 다음 요청은 나간다")
    void stalledBodyIsUnknownTimeout(Place place) throws Exception {
        CollectorTradeClient client = client(SHORT);
        answers.add(Answer.STALLS);

        long started = System.nanoTime();
        assertThat(place.call(client)).isEqualTo(place.expect(Outcome.UNKNOWN, "collector-timeout"));
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(6));
        assertThat(clientLeft.await(5, TimeUnit.SECONDS)).as("끊은 연결을 풀에 남기지 않음").isTrue();
        assertThat(requestBodies).as("다시 보내지 않음").hasSize(1);

        answers.add(Answer.WHOLE);
        assertThat(place.call(client)).isEqualTo(place.expect(Outcome.ACCEPTED, null));
        assertThat(requestBodies).hasSize(2).containsOnly(place == Place.ORDER ? ORDER_BODY : "");
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("본문 도중 끊긴 답 — 수집기에 닿은 뒤라 결과 모름(collector-io), 요청은 한 번")
    void cutBodyIsUnknown(Place place) {
        answers.add(Answer.CUT);
        assertThat(place.call(client(LONG))).isEqualTo(place.expect(Outcome.UNKNOWN, "collector-io"));
        assertThat(requestBodies).hasSize(1);
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("연결 거부 — 안 보냄(collector-unreachable)")
    void refusedConnectionIsNotSent(Place place) {
        assertThat(place.call(client(1, LONG, LONG))).isEqualTo(place.expect(Outcome.NOT_SENT, "collector-unreachable"));
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("연결 시한 초과 — 안 보냄(collector-unreachable). 요청 시한이 연결 시한보다 길거나 같거나(상태 조회가 둘 다 5초) 짧아도 같다")
    void connectTimeoutIsNotSent(Place place) throws IOException {
        Duration quick = Duration.ofMillis(300);
        List<Socket> waiting = new ArrayList<>();
        // 받지 않는 서버의 대기열을 채우면 리눅스는 새 연결 요청에 답하지 않습니다 — 외부로 나가지 않고 연결 시한을 만듭니다.
        try (ServerSocket busy = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assumeTrue(fill(busy, waiting), "이 PC에서는 대기열을 채워 연결 시한을 만들 수 없음 — 분류는 CollectorTradeClientTest.classification이 봄");
            Result notSent = place.expect(Outcome.NOT_SENT, "collector-unreachable");
            assertThat(place.call(client(busy.getLocalPort(), quick, LONG))).as("연결 시한이 먼저").isEqualTo(notSent);
            assertThat(place.call(client(busy.getLocalPort(), quick, quick))).as("둘이 같음").isEqualTo(notSent);
            assertThat(place.call(client(busy.getLocalPort(), LONG, quick))).as("요청 시한이 먼저").isEqualTo(notSent);
        } finally {
            for (Socket socket : waiting) {
                socket.close();
            }
        }
    }

    /** 새 연결이 답을 받지 못할 때까지 대기열을 채웁니다 — 채워지지 않으면 false. */
    private static boolean fill(ServerSocket busy, List<Socket> waiting) throws IOException {
        for (int i = 0; i < 20; i++) {
            Socket socket = new Socket();
            waiting.add(socket);
            try {
                socket.connect(new InetSocketAddress(busy.getInetAddress(), busy.getLocalPort()), 300);
            } catch (SocketTimeoutException e) {
                return true;
            }
        }
        return false;
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("기다리는 동안 중단 — 인터럽트 표시를 되살리고 결과 모름(collector-interrupted), 그 연결은 버린다")
    void interruptedWhileWaiting(Place place) throws Exception {
        answers.add(Answer.STALLS);
        FutureTask<Boolean> flagKept = new FutureTask<>(() -> {
            assertThat(place.call(client(LONG))).isEqualTo(place.expect(Outcome.UNKNOWN, "collector-interrupted"));
            return Thread.currentThread().isInterrupted();
        });
        Thread caller = Thread.ofPlatform().daemon().start(flagKept);
        assertThat(requestBodies.poll(5, TimeUnit.SECONDS)).as("요청이 수집기에 닿음").isNotNull();
        caller.interrupt();

        assertThat(flagKept.get(5, TimeUnit.SECONDS)).as("인터럽트 표시").isTrue();
        assertThat(clientLeft.await(5, TimeUnit.SECONDS)).as("취소해 연결을 버림").isTrue();
    }

    @ParameterizedTest
    @EnumSource(Place.class)
    @DisplayName("이미 중단된 스레드 — 보내지 않고 collector-interrupted, 인터럽트 표시는 남는다")
    void alreadyInterruptedSendsNothing(Place place) {
        CollectorTradeClient client = client(LONG);
        Thread.currentThread().interrupt();
        Result result = place.call(client);
        assertThat(Thread.interrupted()).as("인터럽트 표시").isTrue();
        assertThat(result).isEqualTo(place.expect(Outcome.UNKNOWN, "collector-interrupted"));

        answers.add(Answer.WHOLE);
        assertThat(place.call(client)).isEqualTo(place.expect(Outcome.ACCEPTED, null));
        assertThat(requestBodies).as("뒤에 부른 한 번만 나감").hasSize(1);
        assertThat(connections).hasSize(1);
    }

    @Test
    @DisplayName("보내기 실패의 원인마다 분류와 사유 코드가 HttpClient.send로 부를 때와 같다 — Error도 감싸서 돌려준다")
    void failureCausesKeepTheirClassification() {
        assertThat(classified(new HttpConnectTimeoutException("connect"))).isEqualTo(new Result(Outcome.NOT_SENT, "collector-unreachable"));
        assertThat(classified(new ConnectException("refused"))).isEqualTo(new Result(Outcome.NOT_SENT, "collector-unreachable"));
        assertThat(classified(new UnresolvedAddressException())).isEqualTo(new Result(Outcome.NOT_SENT, "collector-unreachable"));
        assertThat(classified(new HttpTimeoutException("read"))).isEqualTo(new Result(Outcome.UNKNOWN, "collector-timeout"));
        Result io = new Result(Outcome.UNKNOWN, "collector-io");
        assertThat(classified(new IOException("reset"))).isEqualTo(io);
        assertThat(classified(new IOException("wrapped", new ConnectException("inner")))).as("안쪽 원인으로 NOT_SENT가 되지 않음").isEqualTo(io);
        assertThat(classified(new IllegalArgumentException("x"))).isEqualTo(io);
        assertThat(classified(new IllegalStateException("x"))).isEqualTo(io);
        assertThat(classified(new StackOverflowError())).isEqualTo(io);
    }

    private static Result classified(Throwable cause) {
        IOException thrown = CollectorTradeClient.sendFailure(cause);
        return new Result(CollectorTradeClient.classify(thrown), CollectorTradeClient.transportCode(thrown));
    }
}
