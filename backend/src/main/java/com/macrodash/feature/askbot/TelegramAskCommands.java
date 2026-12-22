package com.macrodash.feature.askbot;

import com.macrodash.Kst;
import com.macrodash.feature.ask.AskAnswer;
import com.macrodash.feature.ask.AskChannel;
import com.macrodash.feature.ask.AskQuestion;
import com.macrodash.feature.ask.AskQuestionGuard;
import com.macrodash.feature.ask.AskService;
import com.macrodash.feature.paper.PaperAskReader;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.support.AskSource;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.TooManyRequestsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 문답 봇의 명령과 글(ADR 0059) — 고정 명령은 AI 없이 저장된 모의 매매 기록({@link PaperAskReader})으로, 그 밖의 글은 웹과 같은 문답({@link AskService})으로
 * 답합니다. 매매·설정을 바꾸는 명령은 없습니다.
 *
 * <p>답은 보낼 통의 목록입니다(최대 {@value #MAX_PIECES}통). 기록·모델의 글은 모두 {@link PaperTelegram#esc}를 거치고, 보낸 브리핑만 이미 서식이 든 글이라
 * 그대로 싣습니다. 실제 계좌를 묻는 글에는 AI를 부르지 않고 화면 이름만 답합니다.
 */
@Component
class TelegramAskCommands {

    private static final Logger log = LoggerFactory.getLogger(TelegramAskCommands.class);

    static final int MAX_PIECES = 3;
    /** 찾지 못한 숫자를 적는 수 — 화면·브리핑과 같습니다. */
    private static final int FIGURES_SHOWN = 5;
    private static final String CATEGORY = "문답";
    private static final String UNKNOWN = "—";

    /** 고정 명령 — 텔레그램의 명령 이름은 영문만 되어, 같은 일을 하는 한국어 단추를 함께 둡니다. */
    private enum Command {
        STATUS("/status", "상태"), HOLDINGS("/holdings", "보유"), DECISION("/decision", "결정"), ORDERS("/orders", "주문"),
        FILLS("/fills", "체결"), BRIEFING("/briefing", "브리핑"), HELP("/help", "도움말");

        final String name;
        final String button;

        Command(String name, String button) {
            this.name = name;
            this.button = button;
        }
    }

    /** 답마다 붙이는 단추판(줄마다 단추 글자) — 누르면 그 글자가 보통 글로 옵니다. */
    static final List<List<String>> KEYBOARD = List.of(buttons(Command.STATUS, Command.HOLDINGS, Command.DECISION),
            buttons(Command.ORDERS, Command.FILLS, Command.BRIEFING), buttons(Command.HELP));

    private static List<String> buttons(Command... commands) {
        return List.of(commands).stream().map(command -> command.button).toList();
    }

    private final PaperAskReader paper;
    private final AskService asks;
    private final String linkBase;
    /** 바로 앞 자유 질문의 주제·시장 — 이어 묻기에 하나만, 메모리에만 둡니다(받기 스레드만 씀). */
    private AskQuestion.Previous previous;

    TelegramAskCommands(PaperAskReader paper, AskService asks, @Value("${dashboard.paper.telegram-link-base:}") String linkBase) {
        this.paper = paper;
        this.asks = asks;
        this.linkBase = linkBase == null ? "" : linkBase.strip().replaceAll("/+$", "");
    }

    /** AI를 부르지 않는 답 — 명령·단추 글자·모르는 명령·실제 계좌 질문. 자유 질문이면 빈 값입니다({@link #ask}로). */
    Optional<List<String>> fixed(String text) {
        String[] words = text.strip().split("\\s+");
        // 단추 목록에서 고른 명령에는 봇 이름이 붙어 올 수 있습니다(/status@이름).
        String name = words[0].toLowerCase(Locale.ROOT).replaceFirst("@.*$", "");
        for (Command command : Command.values()) {
            if (command.name.equals(name) || command.button.equals(text.strip())) {
                return Optional.of(reply(command, markets(words)));
            }
        }
        if (name.startsWith("/")) {
            return Optional.of(List.of(help()));
        }
        return AskQuestionGuard.isAccountQuestion(text) ? Optional.of(List.of(accountOnlyOnScreen())) : Optional.empty();
    }

    /** 자유 질문의 답 — 유료 호출이 될 수 있어, 부르는 쪽이 그 글을 확인 처리한 뒤에만 부릅니다. */
    List<String> ask(String text) {
        try {
            AskAnswer answer = asks.ask(new AskQuestion(text.strip(), null, previous), AskChannel.TELEGRAM);
            if (answer.topics() != null && !answer.topics().isEmpty()) {
                previous = new AskQuestion.Previous(answer.topics(), answer.market());
            }
            return capped(List.of(answer.available() ? answered(answer) : PaperTelegram.esc(answer.message())),
                    "길어서 뒤를 줄였습니다. 질문을 좁혀 다시 물어 주세요.");
        } catch (TooManyRequestsException | InvalidRequestException e) {
            return List.of(PaperTelegram.esc(e.getMessage()));
        } catch (RuntimeException e) {
            log.warn("텔레그램 문답 실패 — {}", e.getClass().getSimpleName());
            return List.of(PaperTelegram.esc("답을 만들지 못했습니다. 잠시 뒤 다시 물어 주세요."));
        }
    }

    /** 오래 기다린 글에 답하지 않았다는 안내 한 통. */
    static String stale(int count) {
        return PaperTelegram.esc("받지 못하는 동안 온 글 " + count + "개에는 답하지 않았습니다. 필요하면 다시 보내 주세요.");
    }

    // ------------------------------------------------------------------ 고정 명령

    private List<String> reply(Command command, List<String> markets) {
        if (command == Command.HELP) {
            return List.of(help());
        }
        try {
            List<String> texts = command == Command.BRIEFING ? briefings(markets) : List.of(records(command, markets));
            return capped(texts, "길어서 뒤를 줄였습니다. 시장을 적으면 그 시장만 보냅니다(예: " + command.name + " 한국).");
        } catch (RuntimeException e) {
            log.warn("텔레그램 문답 {} 실패 — {}", command.name, e.getClass().getSimpleName());
            return List.of(PaperTelegram.esc("자료를 읽지 못했습니다. 잠시 뒤 다시 보내 주세요."));
        }
    }

    /** 명령 뒤에 적은 시장 — 없거나 모르는 말이면 둘 다. */
    private static List<String> markets(String[] words) {
        String market = words.length < 2 ? "" : words[1].toUpperCase(Locale.ROOT);
        return switch (market) {
            case "US", "미국" -> List.of("US");
            case "KR", "한국" -> List.of("KR");
            default -> List.of("US", "KR");
        };
    }

    private static String marketName(String market) {
        return "KR".equals(market) ? "한국" : "미국";
    }

    private static String help() {
        List<String> commands = new ArrayList<>();
        for (Command command : Command.values()) {
            commands.add(PaperTelegram.item(command.name, command.button));
        }
        commands.add(PaperTelegram.esc("명령 뒤에 시장을 적으면 그 시장만 보냅니다(예: /holdings 한국)."));
        return PaperTelegram.message(PaperTelegram.title(CATEGORY, "도움말") + "\n"
                        + PaperTelegram.esc("저장된 모의 매매 기록으로 답합니다. 매매나 설정을 바꾸는 명령은 없습니다."),
                PaperTelegram.section("명령(AI 없음)", commands),
                PaperTelegram.section("질문", PaperTelegram.esc("그 밖의 글은 질문으로 봅니다. 질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요.")));
    }

    private static String accountOnlyOnScreen() {
        return PaperTelegram.message(PaperTelegram.title(CATEGORY, "실제 계좌·ISA"),
                PaperTelegram.esc("실제 계좌와 ISA는 화면에서만 볼 수 있습니다. 모의매매(한국)의 '실제 계좌'·'ISA 계좌' 탭에서 보세요."));
    }

    private List<String> briefings(List<String> markets) {
        List<String> sent = markets.stream().flatMap(market -> paper.briefingMessage(market).stream()).toList();
        return sent.isEmpty() ? List.of(PaperTelegram.esc("보낸 마감 브리핑이 없습니다.")) : sent;
    }

    private String records(Command command, List<String> markets) {
        List<String> blocks = new ArrayList<>();
        blocks.add(PaperTelegram.title(CATEGORY, command == Command.ORDERS ? "대기 주문" : command.button));
        for (String market : markets) {
            List<AskSource> sources = switch (command) {
                case STATUS -> paper.status(market).stream().toList();
                case HOLDINGS -> paper.holdings(market);
                case DECISION -> paper.decisions(market);
                case ORDERS -> paper.orders(market);
                case FILLS -> paper.fills(market);
                case BRIEFING, HELP -> throw new IllegalArgumentException(command.name);
            };
            if (sources.isEmpty()) {
                blocks.add(PaperTelegram.section(marketName(market), PaperTelegram.item("자료 없음")));
            }
            sources.forEach(source -> blocks.add(record(source)));
        }
        return PaperTelegram.message(blocks);
    }

    /** 기록 하나 — 제목, 기준 시각, 본문, 화면 링크. */
    private String record(AskSource source) {
        List<String> lines = new ArrayList<>();
        lines.add(PaperTelegram.esc("기준 " + (source.asOf() == null ? UNKNOWN : Kst.stamp(source.asOf()))));
        lines.addAll(body(source.body()));
        if (linked(source.href())) {
            lines.add(PaperTelegram.link("화면에서 보기", linkBase + source.href()));
        }
        return PaperTelegram.section(oneLine(source.title()), lines);
    }

    /**
     * 본문을 받은 차례대로 '이름: 값'으로 — 칸 이름은 가정하지 않습니다. 표(칸이 여럿인 줄의 목록)는 줄마다 첫 칸을 목록 줄에, 나머지를 딸린 줄에 둡니다
     * (휴대폰 폭에서 읽히게).
     */
    private static List<String> body(Map<String, Object> body) {
        List<String> out = new ArrayList<>();
        for (Map.Entry<String, Object> entry : body.entrySet()) {
            String name = oneLine(entry.getKey()) + ":";
            switch (entry.getValue()) {
                case Map<?, ?> nested when !nested.isEmpty() -> {
                    out.add(PaperTelegram.bold(name));
                    nested.forEach((key, value) -> out.add(PaperTelegram.item(pair(key, value))));
                }
                case Collection<?> rows when !rows.isEmpty() -> {
                    out.add(PaperTelegram.bold(name));
                    rows.forEach(row -> out.addAll(row(row)));
                }
                case null, default -> out.add(PaperTelegram.field(name, text(entry.getValue())));
            }
        }
        return out;
    }

    private static List<String> row(Object row) {
        if (!(row instanceof Map<?, ?> cells) || cells.isEmpty()) {
            return List.of(PaperTelegram.item(text(row)));
        }
        List<String> pairs = cells.entrySet().stream().map(cell -> pair(cell.getKey(), cell.getValue())).toList();
        String first = PaperTelegram.item(pairs.getFirst());
        return pairs.size() == 1 ? List.of(first) : List.of(first, PaperTelegram.sub(String.join(" · ", pairs.subList(1, pairs.size()))));
    }

    private static String pair(Object name, Object value) {
        return oneLine(String.valueOf(name)) + ": " + text(value);
    }

    /** 값 하나의 글 — 모르는 값(null·빈 글)은 '—', 빈 목록은 '없음', 더 깊은 목록·표는 한 줄로 잇습니다. */
    private static String text(Object value) {
        return switch (value) {
            case null -> UNKNOWN;
            case Map<?, ?> nested -> nested.isEmpty() ? "없음"
                    : nested.entrySet().stream().map(cell -> pair(cell.getKey(), cell.getValue())).collect(Collectors.joining(", ", "(", ")"));
            case Collection<?> rows -> rows.isEmpty() ? "없음" : rows.stream().map(TelegramAskCommands::text).collect(Collectors.joining(", "));
            default -> {
                // 문단 사이의 빈 줄은 줄바꿈 하나로 — 구역은 빈 줄로 나누므로 값 안의 빈 줄이 구역처럼 보이지 않게.
                String text = String.valueOf(value).strip().replaceAll("\\s*\n\\s*", "\n");
                yield text.isEmpty() ? UNKNOWN : text;
            }
        };
    }

    private static String oneLine(String text) {
        return text.strip().replaceAll("\\s+", " ");
    }

    // ------------------------------------------------------------------ 자유 질문의 답

    /** 답 한 건 — 줄마다 근거 번호(근거 목록의 차례, 화면과 같음), 답하지 못한 것, 인용한 근거, 찾지 못한 숫자. */
    private String answered(AskAnswer answer) {
        List<AskAnswer.SourceView> sources = answer.sources();
        List<String> blocks = new ArrayList<>();
        List<String> made = new ArrayList<>();
        made.add(answer.model());
        made.add(answer.generatedAtKst());
        made.add(answer.quota() == null ? null : "오늘 " + answer.quota().used() + "/" + answer.quota().limit() + "건");
        blocks.add(PaperTelegram.title(CATEGORY, "모의 매매 기록으로 답합니다") + "\n"
                + PaperTelegram.esc("AI 답 · " + made.stream().filter(part -> part != null).collect(Collectors.joining(" · "))));
        List<String> keys = sources.stream().map(AskAnswer.SourceView::key).toList();
        blocks.add(answer.lines().stream().map(line -> PaperTelegram.item(text(line.text()) + refs(line.refs(), keys)))
                .collect(Collectors.joining("\n")));
        if (answer.cannotAnswer() != null) {
            blocks.add(PaperTelegram.section("자료로 답하지 못한 것", PaperTelegram.esc(text(answer.cannotAnswer()))));
        }
        List<String> cited = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++) {
            AskAnswer.SourceView source = sources.get(i);
            if (source.cited()) {
                String title = oneLine(source.title());
                cited.add(PaperTelegram.esc("[" + (i + 1) + "] ")
                        + (linked(source.href()) ? PaperTelegram.link(title, linkBase + source.href()) : PaperTelegram.esc(title))
                        + PaperTelegram.esc(" · " + (source.asOfKst() == null ? UNKNOWN : source.asOfKst())));
            }
        }
        if (!cited.isEmpty()) {
            blocks.add(PaperTelegram.section("근거", cited));
        }
        blocks.add(figures(answer.figureCheck()));
        return PaperTelegram.message(blocks);
    }

    private static String refs(List<String> refs, List<String> keys) {
        String numbers = refs.stream().map(keys::indexOf).filter(index -> index >= 0).map(index -> "[" + (index + 1) + "]").collect(Collectors.joining());
        return numbers.isEmpty() ? "" : " " + numbers;
    }

    /** 찾지 못한 숫자가 있을 때만 한 구역(ADR 0058) — 마감 브리핑과 같은 방식입니다. */
    private static String figures(Map<String, Object> check) {
        if (check == null || !(check.get("missing") instanceof List<?> missing) || missing.isEmpty()) {
            return null;
        }
        String shown = missing.stream().limit(FIGURES_SHOWN).map(row -> {
            Map<?, ?> item = (Map<?, ?>) row;
            return oneLine(String.valueOf(item.get("text"))) + ("SIGN".equals(item.get("reason")) ? "(부호 다름)" : "");
        }).collect(Collectors.joining(", "));
        return PaperTelegram.section("숫자 대조", PaperTelegram.esc("줄마다 근거로 든 자료에서 찾지 못한 숫자: " + shown
                        + (missing.size() > FIGURES_SHOWN ? " 외 더 있음." : ".")),
                PaperTelegram.esc("근거로 달지 않은 다른 자료의 숫자일 수도, 모델이 계산했거나 잘못 옮긴 값일 수도 있습니다."));
    }

    private boolean linked(String href) {
        return !linkBase.isEmpty() && href != null;
    }

    /** 통으로 나누고 최대 {@value #MAX_PIECES}통까지 — 넘으면 마지막 통을 줄 경계에서 줄이고 안내를 붙입니다. */
    private static List<String> capped(List<String> texts, String note) {
        List<String> pieces = texts.stream().flatMap(text -> PaperTelegram.parts(text).stream()).toList();
        if (pieces.size() <= MAX_PIECES) {
            return pieces;
        }
        String tail = "\n\n" + PaperTelegram.esc(note);
        String last = pieces.get(MAX_PIECES - 1);
        while (last.length() + tail.length() > PaperTelegram.MAX_CHARS) {
            last = last.substring(0, Math.max(0, last.lastIndexOf('\n')));
        }
        List<String> out = new ArrayList<>(pieces.subList(0, MAX_PIECES - 1));
        out.add((last.stripTrailing() + tail).strip());
        return out;
    }
}
