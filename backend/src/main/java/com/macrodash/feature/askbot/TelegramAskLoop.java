package com.macrodash.feature.askbot;

import com.macrodash.feature.askbot.TelegramAskClient.Failure;
import com.macrodash.feature.paper.PaperTelegram;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

/**
 * 문답 봇의 받기 고리(ADR 0059) — 운영자와의 1:1 대화에서 온 글만 받아 차례로 답합니다. 긴 받기가 스레드 하나를 늘 잡으므로 정기 작업의 스레드 풀이 아니라
 * 자기 데몬 스레드에서 돕니다.
 *
 * <ul>
 *   <li><b>확인</b>: 고정 명령은 답을 보낸 뒤, 자유 질문은 AI를 부르기 <b>전에</b> 확인합니다 — 배포로 끊겨도 같은 질문에 두 번 돈을 쓰지 않습니다. 확인이
 *       실패하면 그 묶음을 놓고 다음 받기로 넘깁니다(뒤의 글을 확인하면 앞 글까지 함께 확인되므로 이어 가지 않음).</li>
 *   <li>버린 글·묵은 글·이미 처리한 글도 확인합니다 — 남겨 두면 다음 받기가 기다리지 않고 같은 글을 되풀이해 받습니다.</li>
 *   <li><b>정지</b>: 뿌리 컨텍스트가 닫히기 시작하면 표시를 하고 스레드를 깨웁니다. 그 뒤에는 확인도 AI 호출도 하지 않고, 진행 중인 답을 기다리지 않습니다
 *       (백엔드 정지 유예에 남는 시간이 없음).</li>
 * </ul>
 */
@Component
class TelegramAskLoop {

    private static final Logger log = LoggerFactory.getLogger(TelegramAskLoop.class);

    /** 이보다 오래된 글에는 답하지 않습니다(서버가 쉬는 동안 쌓인 질문을 뒤늦게 사지 않게). */
    static final Duration STALE = Duration.ofMinutes(10);
    static final Duration MAX_BACKOFF = Duration.ofSeconds(60);
    static final Duration CONFLICT_PAUSE = Duration.ofSeconds(5);
    static final Duration CONFLICT_LIMIT = Duration.ofMinutes(2);
    /** 통 사이 — 한 대화방에 초당 한 통(알림 작업과 같은 값). */
    static final Duration SPACING = Duration.ofMillis(1_100);
    static final int SEND_TRIES = 3;
    /** 이미 처리한 번호를 기억하는 수 — 확인이 실패해 다시 온 글을 가립니다. 번호의 크기로 가리지 않습니다(한 주 쉬면 무작위로 다시 정해짐). */
    static final int HANDLED_KEPT = 100;

    /** 쉬는 방법 — 시험이 바꿔 끼웁니다. */
    @FunctionalInterface
    interface Pause {
        void of(Duration duration) throws InterruptedException;
    }

    private final boolean enabled;
    private final boolean schedulerEnabled;
    private final String token;
    private final long chatId;
    private final String api;
    private final TelegramAskCommands commands;
    private final PaperTelegram ops;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Pause pause;

    private TelegramAskClient client;
    private volatile Thread thread;
    private volatile boolean closing;
    private final Deque<Long> handled = new ArrayDeque<>();
    private int failures;
    private Instant conflictSince;
    private boolean conflictTold;

    @Autowired
    TelegramAskLoop(@Value("${dashboard.ask.telegram.enabled:false}") boolean enabled,
                    @Value("${dashboard.ask.telegram.bot-token:}") String token,
                    @Value("${dashboard.paper.telegram-chat-id:}") String chatId,
                    @Value("${dashboard.scheduler.enabled:true}") boolean schedulerEnabled,
                    TelegramAskCommands commands, PaperTelegram ops, ObjectMapper mapper) {
        this(enabled, token, chatId, schedulerEnabled, commands, ops, mapper, TelegramAskClient.API, Clock.systemUTC(), Thread::sleep);
    }

    TelegramAskLoop(boolean enabled, String token, String chatId, boolean schedulerEnabled, TelegramAskCommands commands, PaperTelegram ops,
                    ObjectMapper mapper, String api, Clock clock, Pause pause) {
        this.enabled = enabled;
        this.token = token == null ? "" : token.strip();
        this.chatId = positive(chatId);
        this.schedulerEnabled = schedulerEnabled;
        this.commands = commands;
        this.ops = ops;
        this.mapper = mapper;
        this.api = api;
        this.clock = clock;
        this.pause = pause;
    }

    /** 1:1 대화방 번호는 양의 정수입니다(그룹은 음수). 아니면 0. */
    private static long positive(String chatId) {
        try {
            return chatId == null ? 0 : Math.max(0, Long.parseLong(chatId.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ 생명주기

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        if (!connect()) {
            return;
        }
        thread = new Thread(this::run, "telegram-ask");
        thread.setDaemon(true);
        thread.start();
        log.info("텔레그램 문답 켜짐 — 전용 스레드 하나");
    }

    /** 시작 조건 넷을 보고 봇 연결을 만듭니다. 하나라도 아니면 까닭을 적고 false(값은 적지 않음). */
    boolean connect() {
        if (!enabled) {
            log.info("텔레그램 문답 꺼짐 — TELEGRAM_ASK_ENABLED=false");
            return false;
        }
        if (token.isEmpty() || chatId == 0 || !schedulerEnabled) {
            log.warn("텔레그램 문답을 시작하지 않음 — TELEGRAM_ASK_BOT_TOKEN {} · TELEGRAM_CHAT_ID {} · 스케줄러(dashboard.scheduler.enabled)={}",
                    token.isEmpty() ? "없음" : "있음", chatId == 0 ? "양의 정수가 아님" : "있음", schedulerEnabled);
            return false;
        }
        client = new TelegramAskClient(api, token, chatId, mapper, TelegramAskClient.POLL_DEADLINE, TelegramAskClient.CALL_DEADLINE);
        return true;
    }

    /** 종료 이벤트는 웹 서버의 정상 종료 단계보다 먼저 옵니다. 자식 컨텍스트가 닫히는 것은 서버 종료가 아닙니다. */
    @EventListener
    public void stop(ContextClosedEvent event) {
        if (event.getApplicationContext().getParent() != null) {
            return;
        }
        closing = true;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private void run() {
        boolean on = true;
        while (on && !closing) {
            try {
                on = cycle();
            } catch (InterruptedException e) {
                // 닫힘이 깨운 것이면 고리의 조건에서 끝납니다.
            }
        }
    }

    // ------------------------------------------------------------------ 받기

    /**
     * 한 번 받아 처리합니다 — 실패하면 그에 맞게 쉽니다.
     *
     * @return 이어 돌아도 되면 true, 토큰이 거절돼 멈춰야 하면 false
     */
    boolean cycle() throws InterruptedException {
        try {
            process(client.poll());
            failures = 0;
            conflictSince = null;
            return true;
        } catch (Failure e) {
            return afterFailure(e);
        } catch (RuntimeException | Error e) {
            log.warn("텔레그램 문답 오류 — 이어서 받음: {}", e.getClass().getSimpleName());
            failures++;
            pause.of(backoff());
            return true;
        }
    }

    private void process(List<JsonNode> updates) throws Failure, InterruptedException {
        // 답하지 않고 지나온 글 가운데 마지막 번호 — 이것을 확인하면 그 앞도 함께 확인됩니다.
        Long toConfirm = null;
        int stale = 0;
        int dropped = 0;
        for (JsonNode update : updates) {
            long id = update.path("update_id").asLong();
            JsonNode message = update.path("message");
            boolean known = handled.contains(id);
            if (known || !accepted(message)) {
                dropped += known ? 0 : 1;
                toConfirm = id;
                continue;
            }
            if (isStale(message)) {
                stale++;
                toConfirm = id;
                continue;
            }
            if (stale > 0) {
                confirm(toConfirm);
                toConfirm = null;
                send(List.of(TelegramAskCommands.stale(stale)));
                stale = 0;
            }
            answer(id, message.path("text").asString());
            toConfirm = null;
        }
        if (toConfirm != null) {
            confirm(toConfirm);
        }
        if (stale > 0) {
            send(List.of(TelegramAskCommands.stale(stale)));
        }
        if (dropped > 0) {
            log.info("텔레그램 문답 — 받지 않는 글 {}건을 버림", dropped);
        }
    }

    /** 운영자가 이 봇과의 1:1 대화에 직접 쓴 글인가. 고친 글({@code edited_message})은 {@code message}가 없어 여기서 빠집니다. */
    private boolean accepted(JsonNode message) {
        return "private".equals(message.path("chat").path("type").asString(""))
                && message.path("chat").path("id").asLong(0) == chatId
                && message.path("from").path("id").asLong(0) == chatId
                && !message.path("from").path("is_bot").asBoolean(true)
                && !message.path("text").asString("").isBlank()
                && !message.has("forward_origin") && !message.has("forward_date");
    }

    private boolean isStale(JsonNode message) {
        return Instant.ofEpochSecond(message.path("date").asLong(0)).isBefore(clock.instant().minus(STALE));
    }

    private void answer(long id, String text) throws Failure, InterruptedException {
        Optional<List<String>> fixed = commands.fixed(text);
        if (fixed.isPresent()) {
            send(fixed.get());
            remember(id);
            confirm(id);
            return;
        }
        confirm(id);
        remember(id);
        stopIfClosing();
        send(commands.ask(text));
    }

    private void remember(long id) {
        handled.addLast(id);
        if (handled.size() > HANDLED_KEPT) {
            handled.removeFirst();
        }
    }

    private void confirm(long id) throws Failure, InterruptedException {
        stopIfClosing();
        client.confirm(id);
    }

    private void stopIfClosing() throws InterruptedException {
        if (closing) {
            throw new InterruptedException();
        }
    }

    // ------------------------------------------------------------------ 보내기

    /** 차례로 보냅니다. 끝내 보내지 못하면 적고 넘어갑니다 — 답 하나 때문에 받기가 멈추지 않게. */
    private void send(List<String> pieces) throws InterruptedException {
        for (int i = 0; i < pieces.size(); i++) {
            if (i > 0) {
                pause.of(SPACING);
            }
            for (int tried = 1; ; tried++) {
                stopIfClosing();
                try {
                    client.send(pieces.get(i));
                    break;
                } catch (Failure e) {
                    boolean passing = e.status == 0 || e.status == 429 || e.status >= 500;
                    if (!passing || tried == SEND_TRIES) {
                        log.warn("텔레그램 문답 답 보내기 실패({}/{}통째) — {}", i + 1, pieces.size(), e.getMessage());
                        return;
                    }
                    pause.of(e.status == 429 ? rest(e) : Duration.ofSeconds(tried));
                }
            }
        }
    }

    // ------------------------------------------------------------------ 실패

    private boolean afterFailure(Failure e) throws InterruptedException {
        if (e.status == 401 || e.status == 404) {
            log.error("텔레그램 문답을 멈춤 — {}", e.getMessage());
            tellOps("텔레그램 문답 봇이 멈췄습니다", "텔레그램이 봇 토큰을 거절했습니다(HTTP " + e.status
                    + "). TELEGRAM_ASK_BOT_TOKEN을 고치고 다시 배포하면 이어집니다. 알림 봇은 그대로 돕니다.");
            return false;
        }
        if (failures++ == 0) {
            log.warn("텔레그램 문답 받기 실패 — 쉬었다 다시: {}", e.getMessage());
        }
        if (e.status != 409) {
            pause.of(e.status == 429 ? rest(e) : backoff());
            return true;
        }
        Instant now = clock.instant();
        conflictSince = conflictSince == null ? now : conflictSince;
        boolean lasting = Duration.between(conflictSince, now).compareTo(CONFLICT_LIMIT) > 0;
        if (lasting && !conflictTold) {
            conflictTold = true;
            tellOps("텔레그램 문답 봇이 글을 받지 못하고 있습니다", "2분 넘게 HTTP 409입니다. 같은 봇 토큰을 다른 곳에서도 받고 있거나 웹훅이 걸려 있습니다. 1분마다 다시 해 봅니다.");
        }
        pause.of(lasting ? MAX_BACKOFF : CONFLICT_PAUSE);
        return true;
    }

    private static Duration rest(Failure e) {
        return e.retryAfter == null ? MAX_BACKOFF : e.retryAfter;
    }

    /** 1초에서 {@link #MAX_BACKOFF}까지 두 배씩. */
    private Duration backoff() {
        return Duration.ofSeconds(Math.min(MAX_BACKOFF.toSeconds(), 1L << Math.min(failures - 1, 6)));
    }

    /** 운영 봇으로 한 통 — 이 봇으로는 알릴 수 없는 일입니다. */
    private void tellOps(String title, String text) {
        String error = ops.send(PaperTelegram.message(PaperTelegram.title("운영", title), PaperTelegram.esc(text)));
        if (error != null) {
            log.warn("텔레그램 문답 상태를 운영 봇으로 알리지 못함 — {}", error);
        }
    }
}
