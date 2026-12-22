package com.macrodash.feature.ask;

import com.macrodash.Kst;
import com.macrodash.analytics.FigureCheck;
import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.PaperAskReader;
import com.macrodash.store.UsageStore;
import com.macrodash.store.UserStore;
import com.macrodash.support.AskSource;
import com.macrodash.support.FigureChecks;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Json;
import com.macrodash.support.Params;
import com.macrodash.support.TooManyRequestsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 문답(ADR 0059) — 질문 하나에 저장된 자료만 읽어 근거를 붙여 답합니다. 화면({@link AskController})과 텔레그램이 함께 씁니다.
 *
 * <p>주제와 시장은 코드가 낱말로 고르고({@link AskTopic}), 모델은 한 번만 부릅니다 — 다시 부르거나 다른 모델로 넘어가지 않습니다. 질문과 답은 저장하지
 * 않고 로그에도 남기지 않으며(주제·글자 수·토큰·걸린 시간만), 모의 매매의 입력이 되지 않습니다.
 *
 * <p>계좌 카드 스위치는 설정 값에서 바로 읽습니다 — 모델 입력을 만드는 이 클래스가 계좌 카드 클래스를 알면 안 됩니다
 * ({@code ArchitectureRulesTest.askModelInputDoesNotKnowAccounts}).
 */
@Service
public class AskService {

    private static final Logger log = LoggerFactory.getLogger(AskService.class);

    /** 꺼짐·키 없음·허용 목록 밖·운영자 계정 없음 — 모델을 부르기 전에 정합니다. */
    static final String NOT_CONFIGURED = "not_configured";
    static final String ACCOUNT_QUESTION = "account_question";
    static final String NO_SOURCES = "no_sources";
    static final String ENGINE_FAILED = "engine_failed";
    static final String NO_GROUNDED_ANSWER = "no_grounded_answer";

    static final int MAX_QUESTION = 500;
    static final int MAX_LINES = 10;
    static final int MAX_TEXT = 300;
    static final int TIMEOUT_SECONDS = 60;
    /** 하루 횟수를 세는 이름({@link UsageStore}). */
    static final String KIND = "ask";
    private static final String EFFORT = "medium";
    /** 다른 질문을 처리하는 중일 때 다시 물을 때까지. */
    private static final Duration BUSY_RETRY = Duration.ofSeconds(15);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AskConfig config;
    private final AiService ai;
    private final PaperAskReader paper;
    private final AskMarketData marketData;
    private final UsageStore usage;
    private final UserStore users;
    private final ObjectMapper mapper;
    private final Clock clock;
    /** 한 번에 하나 — 운영자 한 명이 두 화면에서 같은 질문을 두 번 사지 않게. */
    private final ReentrantLock answering = new ReentrantLock();

    @Autowired
    public AskService(AskConfig config, AiService ai, PaperAskReader paper, AskMarketData marketData, UsageStore usage, UserStore users,
                      ObjectMapper mapper) {
        this(config, ai, paper, marketData, usage, users, mapper, Clock.systemUTC());
    }

    /** 테스트용 — 시계를 바꿉니다. */
    AskService(AskConfig config, AiService ai, PaperAskReader paper, AskMarketData marketData, UsageStore usage, UserStore users,
               ObjectMapper mapper, Clock clock) {
        this.config = config;
        this.ai = ai;
        this.paper = paper;
        this.marketData = marketData;
        this.usage = usage;
        this.users = users;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** {@code GET /api/ask/status}. */
    public AskStatus status() {
        Long owner = owner();
        boolean usable = unusable(owner) == null;
        return new AskStatus(usable, usable ? null : NOT_CONFIGURED, quota(owner), config.accountCards());
    }

    /**
     * 질문 하나에 답합니다.
     *
     * @throws TooManyRequestsException 다른 질문 처리 중·하루 상한(글은 완성된 문장)
     * @throws InvalidRequestException  질문 길이·시장 값
     */
    public AskAnswer ask(AskQuestion request, AskChannel channel) {
        String question = request == null || request.question() == null ? "" : request.question().strip();
        if (question.isEmpty() || question.length() > MAX_QUESTION) {
            throw new InvalidRequestException("질문은 1~" + MAX_QUESTION + "자로 적어 주세요.");
        }
        String requested = request.market() == null ? null : Params.oneOf("market", request.market(), List.of(AskTopic.US, AskTopic.KR));
        Long owner = owner();
        if (AskQuestionGuard.isAccountQuestion(question)) {
            log.info("문답 {}: 계좌 낱말이 있어 모델을 부르지 않음(질문 {}자)", channel, question.length());
            return refused(ACCOUNT_QUESTION, accountMessage(channel), List.of(), null, owner);
        }
        String unusable = unusable(owner);
        if (unusable != null) {
            return refused(NOT_CONFIGURED, unusable, List.of(), null, owner);
        }
        if (!answering.tryLock()) {
            throw new TooManyRequestsException("앞 질문에 답하는 중입니다.", BUSY_RETRY);
        }
        try {
            return answer(question, requested, request.previous(), channel, owner);
        } finally {
            answering.unlock();
        }
    }

    private AskAnswer answer(String question, String requested, AskQuestion.Previous previous, AskChannel channel, long owner) {
        List<AskTopic> topics = AskTopic.choose(question, previous == null ? null : previous.topics());
        Map<String, String> korean = paper.heldNames(AskTopic.KR);
        Set<String> koreanNames = new LinkedHashSet<>(korean.keySet());
        koreanNames.addAll(korean.values());
        List<String> markets = AskTopic.markets(requested, question, paper.heldNames(AskTopic.US).keySet(), koreanNames,
                previous == null ? null : previous.market());
        List<String> names = topics.stream().map(Enum::name).toList();
        String market = markets.size() == 1 ? markets.get(0) : null;

        List<String> absent = new ArrayList<>();
        List<AskSource> sources = gather(topics, markets, question, absent);
        if (sources.isEmpty()) {
            log.info("문답 {}: 주제 {} · 시장 {} — 읽을 자료 없음", channel, names, markets);
            return refused(NO_SOURCES, "이 질문에 쓸 저장된 자료가 없습니다. 기록이 쌓인 뒤 다시 물어 주세요.", names, market, owner);
        }
        byte[] random = new byte[6];
        RANDOM.nextBytes(random);
        AskPrompt.Prompt prompt = AskPrompt.build(question, sources, absent, clock.instant(), HexFormat.of().formatHex(random));

        LocalDate day = Kst.today(clock);      // 자정을 넘겨 끝나도 센 날에서 되돌립니다
        if (!usage.tryIncrement(owner, day, KIND, config.dailyLimit())) {
            ZonedDateTime now = Kst.now(clock);
            throw new TooManyRequestsException("오늘 질문 " + config.dailyLimit() + "건을 모두 썼습니다. 자정(KST)에 다시 풀립니다.",
                    Duration.between(now, now.toLocalDate().plusDays(1).atStartOfDay(Kst.ZONE)));
        }
        AiService.StructuredResult result = ai.structured(config.model(), AskPrompt.SYSTEM, prompt.user(), AskPrompt.SCHEMA, EFFORT, TIMEOUT_SECONDS);
        // 실패의 글(result.error)은 적지 않습니다 — AiService가 스스로 적습니다.
        log.info("문답 {}: 주제 {} · 시장 {} · 질문 {}자 · 자료 {}건 · 보낸 글 {}자 · 토큰 {}/{} · {}ms · {}", channel, names, markets, question.length(),
                prompt.sent().size(), prompt.user().length(), result.inputTokens(), result.outputTokens(), result.latencyMs(),
                result.ok() ? "답함" : result.errorKind());
        if (!result.ok()) {
            if (!result.charged()) {
                usage.decrement(owner, day, KIND);
            }
            String blocked = blocked(result.errorKind());
            return blocked != null ? refused(NOT_CONFIGURED, blocked, names, market, owner)
                    : refused(ENGINE_FAILED, failure(result.errorKind()), names, market, owner);
        }

        JsonNode response = parse(result.text());
        List<Checked> lines = lines(response, prompt.sent());
        String cannotAnswer = clean(Json.asText(response, "cannotAnswer"));
        if (lines.isEmpty() && cannotAnswer.isEmpty()) {
            return refused(NO_GROUNDED_ANSWER, "근거를 붙인 답을 만들지 못했습니다. 계좌나 종목을 적어 더 좁게 물어 주세요.", names, market, owner);
        }
        Set<String> cited = new LinkedHashSet<>();
        lines.forEach(line -> line.sources().forEach(s -> cited.add(s.source().key())));
        FigureCheck.Source asked = new FigureCheck.Source("question", false, question, List.of());
        return new AskAnswer(true, null, null,
                lines.stream().map(line -> new AskAnswer.Line(line.text(), line.sources().stream().map(s -> s.source().key()).toList())).toList(),
                cannotAnswer.isEmpty() ? null : cannotAnswer,
                prompt.sent().stream().map(s -> view(s.source(), cited)).toList(), names, market,
                FigureChecks.view("ask", () -> FigureCheck.checkLines(lines.stream().map(line -> {
                    List<FigureCheck.Source> from = new ArrayList<>(line.sources().stream().map(AskPrompt.Sent::figures).toList());
                    from.add(asked);
                    return new FigureCheck.Line(line.text(), from);
                }).toList())),
                config.model(), Kst.stamp(clock.instant()), quota(owner));
    }

    private static AskAnswer.SourceView view(AskSource source, Set<String> cited) {
        return new AskAnswer.SourceView(source.key(), source.title(), source.asOf() == null ? null : Kst.stamp(source.asOf()), source.href(),
                cited.contains(source.key()));
    }

    // ------------------------------------------------------------------ 자료
    /**
     * 주제 순서로 모으되 결정은 맨 뒤에 — 상한을 넘으면 뒤의 자료부터 빠지는데, 결정이 가장 길고 '왜'만 있어도 함께 골라져('국면이 왜 이 판정?') 정작 물은
     * 자료를 밀어낼 수 있습니다. 한 자료를 읽지 못해도 나머지로 답하고, 빠진 이름은 모델에 알립니다.
     */
    private List<AskSource> gather(List<AskTopic> topics, List<String> markets, String question, List<String> absent) {
        List<AskSource> out = new ArrayList<>();
        for (AskTopic topic : topics.stream().sorted(Comparator.comparing(t -> t == AskTopic.DECISION)).toList()) {
            switch (topic) {
                case DECISION -> {
                    markets.forEach(m -> add(out, absent, name(m) + " 결정", () -> paper.decisions(m)));
                    markets.forEach(m -> add(out, absent, name(m) + " 장중 판단", () -> paper.intraday(m)));
                }
                case HOLDINGS -> markets.forEach(m -> add(out, absent, name(m) + " 보유", () -> paper.holdings(m)));
                case CONDITIONS -> markets.forEach(m -> add(out, absent, name(m) + " 조건", () -> paper.conditions(m)));
                case REVIEW -> markets.forEach(m -> add(out, absent, name(m) + " 주간 복기", () -> paper.review(m).stream().toList()));
                case REGIME -> add(out, absent, "국면 판정", () -> List.of(marketData.regime()));
                case MARKET -> add(out, absent, "시장 자료", () -> marketData.sections(question, markets.contains(AskTopic.KR)));
                case BRIEFING -> markets.forEach(m -> add(out, absent, name(m) + " 마감 브리핑", () -> paper.briefing(m)));
            }
        }
        return out;
    }

    private static void add(List<AskSource> out, List<String> absent, String name, Supplier<? extends Collection<AskSource>> read) {
        Collection<AskSource> found = List.of();
        try {
            found = read.get();
        } catch (RuntimeException e) {
            log.warn("문답 자료 읽기 실패 — {} · {}", name, e.getClass().getSimpleName());
        }
        if (found.isEmpty()) {
            absent.add(name);
        }
        out.addAll(found);
    }

    private static String name(String market) {
        return AskTopic.KR.equals(market) ? "한국" : "미국";
    }

    // ------------------------------------------------------------------ 응답 검사
    /** 검사를 지난 줄과 그 줄이 인용한 자료. */
    private record Checked(String text, List<AskPrompt.Sent> sources) {
    }

    private JsonNode parse(String text) {
        try {
            return mapper.readTree(text);
        } catch (JacksonException e) {
            log.warn("문답 응답이 JSON이 아님({}자)", text.length());
            return mapper.createObjectNode();
        }
    }

    /** 모르는 번호를 버리고, 남은 근거가 없는 줄과 빈 줄은 줄째 버립니다. */
    private static List<Checked> lines(JsonNode response, List<AskPrompt.Sent> sent) {
        List<Checked> out = new ArrayList<>();
        for (JsonNode line : Json.array(response, "lines")) {
            Set<AskPrompt.Sent> refs = new LinkedHashSet<>();
            for (JsonNode ref : Json.array(line, "refs")) {
                if (ref.isIntegralNumber() && ref.canConvertToInt() && ref.asInt() >= 1 && ref.asInt() <= sent.size()) {
                    refs.add(sent.get(ref.asInt() - 1));
                }
            }
            String text = clean(Json.asText(line, "text"));
            if (!text.isEmpty() && !refs.isEmpty() && out.size() < MAX_LINES) {
                out.add(new Checked(text, List.copyOf(refs)));
            }
        }
        return out;
    }

    /** 공백을 한 칸으로 줄이고 상한에서 자릅니다 — 숫자가 잘려 다른 숫자가 되지 않게 띄어쓰기에서. */
    private static String clean(String text) {
        String flat = text == null ? "" : text.replaceAll("(?U)[\\s\\p{Cntrl}]+", " ").strip();
        if (flat.length() <= MAX_TEXT) {
            return flat;
        }
        int space = flat.lastIndexOf(' ', MAX_TEXT - 1);
        return flat.substring(0, space > 0 ? space : MAX_TEXT - 1) + "…";
    }

    // ------------------------------------------------------------------ 상태·상한
    private Long owner() {
        return users.ready() ? users.firstOwner().map(UserStore.User::id).orElse(null) : null;
    }

    /** 부를 수 없는 까닭(사용자에게 보일 문장) — 부를 수 있으면 null. */
    private String unusable(Long owner) {
        if (!config.enabled()) {
            return "문답이 꺼져 있습니다.";
        }
        String blocked = blocked(ai.structuredUnusable(config.model()).orElse(null));
        return blocked != null ? blocked : owner == null ? "운영자 계정이 없어 문답을 쓸 수 없습니다." : null;
    }

    private static String blocked(String kind) {
        return "NOT_ALLOWED".equals(kind) ? "이 배포의 허용 모델 목록(AI_ENGINES)에 문답 모델이 없습니다."
                : "NO_KEY".equals(kind) ? "AI 키(ANTHROPIC_API_KEY)가 없어 문답을 쓸 수 없습니다." : null;
    }

    private static String failure(String kind) {
        return switch (kind == null ? "" : kind) {
            case "TIMEOUT" -> TIMEOUT_SECONDS + "초 안에 답을 받지 못했습니다. 더 좁게 물어 주세요.";
            case "MAX_TOKENS" -> "답이 너무 길어 끝맺지 못했습니다. 더 좁게 물어 주세요.";
            case "REFUSAL" -> "모델이 이 질문에 답하지 않았습니다. 다르게 물어 주세요.";
            case "RATE_LIMIT" -> "AI 호출 한도에 걸렸습니다. 잠시 뒤 다시 물어 주세요.";
            default -> "AI 호출이 실패했습니다. 잠시 뒤 다시 물어 주세요.";
        };
    }

    private String accountMessage(AskChannel channel) {
        String where = channel == AskChannel.WEB && config.accountCards() ? "계좌 카드에서 보세요." : "화면의 모의매매 '실제 계좌'·'ISA 계좌' 탭에서만 볼 수 있습니다.";
        return "실제 계좌의 자료는 AI에 보내지 않습니다. " + where;
    }

    private AskAnswer refused(String reason, String message, List<String> topics, String market, Long owner) {
        return new AskAnswer(false, reason, message, List.of(), null, List.of(), topics, market, null, null, null, quota(owner));
    }

    /** 운영자 계정이 없으면 셀 곳이 없어 null입니다. */
    private AskAnswer.Quota quota(Long owner) {
        return owner == null ? null : new AskAnswer.Quota(usage.count(owner, Kst.today(clock), KIND), config.dailyLimit());
    }
}
