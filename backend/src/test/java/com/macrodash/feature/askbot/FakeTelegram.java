package com.macrodash.feature.askbot;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 시험용 가짜 텔레그램(127.0.0.1) — 확인하지 않은 글을 쌓아 두고, {@code offset}보다 앞의 글은 지운 뒤 남은 글을 돌려줍니다. 남은 글이 없는 긴 받기는 실제라면
 * 기다리는 자리라, 기다리지 않고 '기다림'으로만 적습니다. 토큰·번호·글은 모두 지어낸 값입니다.
 */
final class FakeTelegram implements AutoCloseable {

    static final String TOKEN = "1000001:FAKE-test-token";
    static final long CHAT = 1000000001L;
    static final ObjectMapper MAPPER = new ObjectMapper();

    /** 미리 정한 답 하나 — 받기·확인·보내기 가운데 {@code kind}에 한 번 씁니다. */
    private record Scripted(String kind, int status, String body) {
    }

    /** 일어난 차례 — '받기'·'기다림'·'확인 N'·'보내기'(시험이 AI 호출 등을 끼워 적음). */
    final List<String> events = new CopyOnWriteArrayList<>();
    final List<JsonNode> polls = new CopyOnWriteArrayList<>();
    final List<JsonNode> sent = new CopyOnWriteArrayList<>();
    /** HTTP/2로 올려 달라는 요청의 수 — 늘 0이어야 합니다. */
    final AtomicInteger upgrades = new AtomicInteger();
    private final List<String> queue = new ArrayList<>();
    private final List<Long> ids = new ArrayList<>();
    private final Deque<Scripted> script = new ArrayDeque<>();
    /** 닫을 때 풀립니다 — 본문을 멎게 하거나 긴 받기를 붙잡아 둔 처리기가 끝나게. */
    private final CountDownLatch released = new CountDownLatch(1);
    /** 긴 받기를 실제로 붙잡아 둘 때(스레드 시험) — 붙잡힌 순간 내려갑니다. */
    volatile CountDownLatch holding;
    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "fake-telegram");
        thread.setDaemon(true);
        return thread;
    });

    FakeTelegram() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(threads);
        server.createContext("/bot" + TOKEN + "/", this::handle);
        server.start();
    }

    String api() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    // ------------------------------------------------------------------ 준비

    synchronized void push(long updateId, String update) {
        ids.add(updateId);
        queue.add(update);
    }

    /** 다음에 올 그 종류의 호출 하나에 이 답을 줍니다. */
    synchronized void answerNext(String kind, int status, String body) {
        script.add(new Scripted(kind, status, body));
    }

    static String error(int status, String description) {
        return "{\"ok\":false,\"error_code\":" + status + ",\"description\":\"" + description + "\"}";
    }

    List<String> texts() {
        return sent.stream().map(node -> node.path("text").asString()).toList();
    }

    // ------------------------------------------------------------------ 처리

    private void handle(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestURI().getPath().replaceFirst(".*/", "");
        if (exchange.getRequestHeaders().containsKey("Upgrade")) {
            upgrades.incrementAndGet();
        }
        JsonNode request = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
        String kind = "sendMessage".equals(method) ? "보내기" : request.has("offset") ? "확인" : "받기";
        events.add("확인".equals(kind) ? "확인 " + (request.path("offset").asLong() - 1) : kind);
        if ("보내기".equals(kind)) {
            sent.add(request);
        } else {
            polls.add(request);
        }
        Scripted scripted = take(kind);
        if (scripted != null && scripted.status() == 0) {
            stall(exchange);
        } else if (scripted != null) {
            respond(exchange, scripted.status(), scripted.body());
        } else if ("보내기".equals(kind)) {
            respond(exchange, 200, "{\"ok\":true,\"result\":{\"message_id\":1}}");
        } else {
            String updates = updates(request);
            if ("[]".equals(updates) && request.path("timeout").asInt() > 0) {
                events.add("기다림");
                CountDownLatch held = holding;
                if (held != null) {
                    held.countDown();
                    await();
                }
            }
            respond(exchange, 200, "{\"ok\":true,\"result\":" + updates + "}");
        }
    }

    private synchronized Scripted take(String kind) {
        for (Scripted scripted : script) {
            if (scripted.kind().equals(kind)) {
                script.remove(scripted);
                return scripted;
            }
        }
        return null;
    }

    /** 실제 서버처럼 {@code offset} 앞의 글을 지우고, 남은 글을 {@code limit}개까지. */
    private synchronized String updates(JsonNode request) {
        while (request.has("offset") && !ids.isEmpty() && ids.getFirst() < request.path("offset").asLong()) {
            ids.removeFirst();
            queue.removeFirst();
        }
        return "[" + String.join(",", queue.subList(0, Math.min(queue.size(), request.path("limit").asInt()))) + "]";
    }

    /** 머리글과 한 글자만 보내고 본문이 멎은 서버. */
    private void stall(HttpExchange exchange) throws IOException {
        exchange.sendResponseHeaders(200, 100);
        exchange.getResponseBody().write('{');
        exchange.getResponseBody().flush();
        await();
        exchange.close();
    }

    private void await() {
        try {
            released.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Override
    public void close() {
        released.countDown();
        server.stop(0);
        threads.shutdownNow();
    }
}
