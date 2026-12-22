package com.macrodash.feature.askbot;

import com.macrodash.feature.paper.PaperTelegram;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 문답 봇의 Bot API 호출(ADR 0059) — 받기·확인·보내기 셋뿐입니다. 알림 봇({@link PaperTelegram})과 토큰이 다르고, 토큰이 비면 운영 봇으로 넘어가지 않습니다.
 *
 * <ul>
 *   <li><b>시한</b>은 응답 전체에 겁니다({@code sendAsync(…).get(시한)} 뒤 취소) — {@code HttpRequest.timeout}은 머리글까지만 재서, 본문이 멎으면 끝없이
 *       기다립니다.</li>
 *   <li><b>토큰</b>은 주소에 들어갑니다. 예외의 글과 원인을 싣지 않고 종류 이름만 남기며(주소가 든 예외가 있음), 텔레그램이 준 설명에서도 지웁니다.</li>
 * </ul>
 */
class TelegramAskClient {

    private static final Logger log = LoggerFactory.getLogger(TelegramAskClient.class);

    static final String API = "https://api.telegram.org";
    static final int POLL_SECONDS = 50;
    static final Duration POLL_DEADLINE = Duration.ofSeconds(65);
    static final Duration CALL_DEADLINE = Duration.ofSeconds(10);
    private static final int DESCRIPTION_CHARS = 200;

    /** 호출 하나의 실패. {@code status}는 HTTP 상태이고, 답을 받지 못했으면(연결 실패·시한 초과·읽을 수 없는 답) 0입니다. */
    static final class Failure extends Exception {
        final int status;
        /** 429가 알려 준 쉴 시간 — 없으면 null. */
        final Duration retryAfter;

        Failure(int status, String message, Duration retryAfter) {
            super(message, null, false, false);
            this.status = status;
            this.retryAfter = retryAfter;
        }
    }

    private final String api;
    private final String token;
    private final long chatId;
    private final ObjectMapper mapper;
    private final Duration pollDeadline;
    private final Duration callDeadline;
    /**
     * HTTP/1.1로 고정합니다. HTTP/2는 시한에서 끊어도 스트림만 취소되고 연결은 풀에 남아, 말없이 죽은 연결이면 다음 요청들도 같은 연결로 나가 몇 분을 더 멈춥니다.
     * HTTP/1.1은 취소하면 그 연결을 버립니다.
     */
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(CALL_DEADLINE).build();

    TelegramAskClient(String api, String token, long chatId, ObjectMapper mapper, Duration pollDeadline, Duration callDeadline) {
        this.api = api;
        this.token = token;
        this.chatId = chatId;
        this.mapper = mapper;
        this.pollDeadline = pollDeadline;
        this.callDeadline = callDeadline;
    }

    /**
     * 확인하지 않은 글을 받습니다(없으면 {@value #POLL_SECONDS}초까지 기다림). {@code offset}은 싣지 않습니다 — 한 주 넘게 글이 없으면 번호가 무작위로 다시
     * 정해져, 앞 번호를 실으면 작아진 번호의 글을 놓칩니다.
     */
    List<JsonNode> poll() throws Failure, InterruptedException {
        List<JsonNode> out = new ArrayList<>();
        getUpdates(null, POLL_SECONDS, 100, pollDeadline).forEach(out::add);
        return out;
    }

    /** 이 글까지 확인 처리합니다 — 다음 번호로 부르는 것이 확인입니다(따로 확인하는 호출이 없음). 함께 온 뒤의 글은 버리지 않고 다음 {@link #poll}이 다시 받습니다. */
    void confirm(long updateId) throws Failure, InterruptedException {
        getUpdates(updateId + 1, 0, 1, callDeadline);
    }

    private JsonNode getUpdates(Long offset, int timeoutSeconds, int limit, Duration deadline) throws Failure, InterruptedException {
        ObjectNode payload = mapper.createObjectNode();
        if (offset != null) {
            payload.put("offset", offset);
        }
        payload.put("timeout", timeoutSeconds);
        payload.put("limit", limit);
        payload.putArray("allowed_updates").add("message");
        return call("getUpdates", payload, deadline);
    }

    /**
     * 글 한 통(MarkdownV2, {@link PaperTelegram#MAX_CHARS}자 이하)을 환경변수의 대화방으로 보냅니다. 서식을 거절하면(400) 평문으로 한 번 더 — 알림 봇과 같은
     * 방식입니다.
     */
    void send(String text) throws Failure, InterruptedException {
        try {
            sendMessage(text, true);
        } catch (Failure e) {
            if (e.status != 400) {
                throw e;
            }
            sendMessage(PaperTelegram.plain(text), false);
            log.warn("텔레그램이 MarkdownV2 서식을 거절해 평문으로 보냈습니다 — {}", e.getMessage());
        }
    }

    private void sendMessage(String text, boolean markdown) throws Failure, InterruptedException {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("chat_id", chatId);
        payload.put("text", text);
        if (markdown) {
            payload.put("parse_mode", "MarkdownV2");
        }
        payload.putObject("link_preview_options").put("is_disabled", true);
        ObjectNode keyboard = payload.putObject("reply_markup");
        keyboard.set("keyboard", mapper.valueToTree(TelegramAskCommands.KEYBOARD));
        keyboard.put("resize_keyboard", true);
        keyboard.put("is_persistent", true);
        call("sendMessage", payload, callDeadline);
    }

    /** 한 번 부르고 {@code result}를 돌려줍니다. */
    private JsonNode call(String method, ObjectNode payload, Duration deadline) throws Failure, InterruptedException {
        HttpResponse<String> response = post(method, mapper.writeValueAsString(payload), deadline);
        JsonNode body = read(response.body());
        if (response.statusCode() != 200) {
            JsonNode retryAfter = body == null ? null : body.path("parameters").path("retry_after");
            throw new Failure(response.statusCode(), "HTTP " + response.statusCode() + describe(body),
                    retryAfter != null && retryAfter.isNumber() ? Duration.ofSeconds(retryAfter.asLong()) : null);
        }
        if (body == null || !body.path("ok").asBoolean(false)) {
            throw new Failure(0, "텔레그램의 답을 읽을 수 없음", null);
        }
        return body.path("result");
    }

    private HttpResponse<String> post(String method, String json, Duration deadline) throws Failure, InterruptedException {
        CompletableFuture<HttpResponse<String>> pending = null;
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(api + "/bot" + token + "/" + method))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8)).build();
            pending = http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return pending.get(deadline.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new Failure(0, deadline.toMillis() + "ms 안에 답이 끝나지 않음", null);
        } catch (ExecutionException e) {
            throw new Failure(0, "연결 실패(" + e.getCause().getClass().getSimpleName() + ")", null);
        } catch (IllegalArgumentException e) {
            // 토큰에 주소로 쓸 수 없는 글자가 있음 — 예외의 글에 토큰이 든 주소가 그대로 있어 싣지 않습니다.
            throw new Failure(404, "봇 토큰으로 주소를 만들 수 없음", null);
        } finally {
            if (pending != null) {
                pending.cancel(true);
            }
        }
    }

    private JsonNode read(String body) {
        try {
            return mapper.readTree(body);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 오류 본문의 설명(있으면) — 토큰은 지웁니다. */
    private String describe(JsonNode body) {
        String description = body == null ? null : body.path("description").asString(null);
        if (description == null) {
            return "";
        }
        description = description.replace(token, "***");
        return " — " + (description.length() > DESCRIPTION_CHARS ? description.substring(0, DESCRIPTION_CHARS) : description);
    }
}
