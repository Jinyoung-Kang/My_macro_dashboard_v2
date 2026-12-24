package com.macrodash.feature.paper;

import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 프레임의 조건부 펼치기(ADR 0057 단계 3 — 스위치 {@code frameActivation}·{@code kr.frameActivation}, 기본 OFF)의 순수 계산: 어느 규칙을 전문으로
 * 실을지 고르고, 지도 모드(MAP)의 시스템 프롬프트를 만들고, 결정 행에 남길 기록을 만듭니다. DB·시계를 모릅니다(같은 입력이면 같은 결과).
 *
 * <p><b>세 값</b>({@link StopWatchMode}의 선례): OFF는 지금 그대로(그래프를 읽지 않음), SHADOW는 지금 그대로 보내고 '켰다면 무엇을 실었을지'만
 * 기록하며, ON은 그 시장에서 지정한 계좌 하나({@code frameActivationBook}·{@code kr.frameActivationBook})만 지도 모드로 보냅니다. ON인데 계좌가
 * {@value #NONE}이면 그 시장은 SHADOW로 읽습니다(지도 모드로 가는 계좌가 없음). ON인 시장의 다른 Claude 계좌도 SHADOW입니다.
 *
 * <p><b>무엇을 전문으로 싣나</b>(명세 §5-1): 원칙 전부 · 범위({@code scope})가 그 시장·호출 종류를 포함하는 CORE 규칙 · 범위가 맞고 조건이 켜진
 * ON_TRIGGER 규칙(TRIGGERED) · 그 규칙들에서 따라가는 링크나 문장 안 참조로 한 단계 닿는, 범위가 맞는 ON_TRIGGER 규칙(LINKED). 범위가 맞지 않는
 * 규칙은 링크나 참조로 닿아도 전문으로 올리지 않고 제목 한 줄(그루터기)로만 싣습니다 — 호출 종류로 내린 규칙이 참조를 타고 되돌아오지 않게.
 * 펼치기 예산을 넘는 규칙은 조용히 빼지 않고 {@code cut}에 적습니다(한 번 넘친 뒤의 후보는 모두 {@code cut} — 순서가 뜻을 가짐).
 *
 * <p><b>빈 번호를 남기지 않습니다</b>(명세 §5-2): 렌더링한 글 어디에든(원칙·지도·규칙 줄·링크 주석·지침·하드 규칙·고정 문단) 적힌 번호가 전문으로
 * 실리지 않았으면 그 규칙을 그루터기로 싣습니다. 그루터기는 예산으로 자르지 않습니다.
 *
 * <p>그래프가 비었으면(모든 노드가 기본값) 지도 모드의 글은 전체 로드의 글과 글자까지 같습니다.
 */
final class FrameActivation {

    private FrameActivation() {
    }

    /** 스위치의 값. */
    enum Mode {
        OFF, SHADOW, ON;

        static final List<String> OPTIONS = Arrays.stream(values()).map(Enum::name).toList();
        static final Mode DEFAULT = OFF;
    }

    static final String US_KEY = "frameActivation";
    static final String KR_KEY = "kr.frameActivation";
    /** ON일 때 지도 모드로 가는 계좌(그 시장의 Claude 계좌 가운데 하나, 기본 {@value #NONE}). */
    static final String US_BOOK_KEY = "frameActivationBook";
    static final String KR_BOOK_KEY = "kr.frameActivationBook";
    static final String NONE = "NONE";
    static final List<String> US_BOOKS = List.of(NONE, PaperBooks.CLAUDE, PaperBooks.CLAUDE2);
    static final List<String> KR_BOOKS = List.of(NONE, PaperBooks.KR_CLAUDE, PaperBooks.KR_CLAUDE2);
    /** 펼치기 예산(어림 토큰) — 조건·연결로 더 싣는 규칙(TRIGGERED·LINKED)의 합. CORE와 그루터기는 세지 않습니다. 두 시장이 함께 씁니다. */
    static final String BUDGET_KEY = "frameActivationTokenBudget";
    static final int DEFAULT_BUDGET = 8_000;
    static final int MAX_BUDGET = 60_000;

    static final String CALL_DECISION = "DECISION";
    static final String CALL_INTRADAY = "INTRADAY";

    /** 결정 행 기록({@code frame_activation.mode})의 값 — 전체 로드는 {@link FrameRefs#MODE_FULL}. */
    static final String MODE_SHADOW = "SHADOW";
    static final String MODE_MAP = "MAP";
    static final String ROLE_TRIGGERED = "TRIGGERED";
    static final String ROLE_LINKED = "LINKED";

    static final String MAP_HEADING = "## 지도(엔진·주제 요약 — 규칙 전체의 목차)";
    static final String EXPANDED_HEADING = "## 펼친 규칙(이번 호출의 조건·연결로 더 실은 규칙)";
    static final String STUB_HEADING = "## 제목만 실은 규칙(이번 호출에는 전문을 싣지 않음 — 번호와 제목만)";
    static final String NO_FULL_LINE = "- (이번 호출에 전문으로 실은 규칙 없음 — 위 지도와 아래 제목 참고)";

    /** LINKED를 채우는 순서(명세 §5-1의 4) — 반증 → 긴장 → 전제 → 구체화 → 문장 안 참조. */
    private static final List<String> LINK_ORDER = List.of("FALSIFIER", FrameGraph.TENSION, "PREMISE", "REFINES");
    private static final int TEXT_REF_RANK = LINK_ORDER.size();

    // ------------------------------------------------------------------ 설정 읽기
    /** 그 시장의 스위치 값(없거나 틀리면 OFF). */
    static Mode marketMode(JsonNode settingsBody, boolean korea) {
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, korea ? KR_KEY : US_KEY);
        if (value != null && value.isString()) {
            for (Mode mode : Mode.values()) {
                if (mode.name().equals(value.asString())) {
                    return mode;
                }
            }
        }
        return Mode.DEFAULT;
    }

    /** 그 시장에서 지도 모드로 가는 계좌(없거나 그 시장의 Claude 계좌가 아니면 {@value #NONE}). */
    static String mapBook(JsonNode settingsBody, boolean korea) {
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, korea ? KR_BOOK_KEY : US_BOOK_KEY);
        String text = value != null && value.isString() ? value.asString() : NONE;
        return (korea ? KR_BOOKS : US_BOOKS).contains(text) ? text : NONE;
    }

    /**
     * 그 계좌 프로필의 호출이 어느 판인가 — 시장이 OFF면 OFF, SHADOW면 SHADOW, ON이면 지정한 계좌만 ON이고 나머지는 SHADOW(계좌가 {@value #NONE}이면
     * 모두 SHADOW). 프로필의 종류(자유 시점 판·장중 확인 판)는 가리지 않습니다 — 그 시장의 모든 Claude 계좌 호출입니다.
     */
    static Mode modeFor(ClaudeBookProfile profile, JsonNode settingsBody) {
        if (profile == null) {
            return Mode.OFF;
        }
        boolean korea = Continuity.korea(profile);
        Mode mode = marketMode(settingsBody, korea);
        if (mode == Mode.ON && !profile.code().equals(mapBook(settingsBody, korea))) {
            return Mode.SHADOW;
        }
        return mode;
    }

    /** 지도 모드로 가는 계좌가 하나라도 있는가 — 그동안의 그래프 저장은 그 계좌의 입력을 바꿉니다(실험 조건의 경계, 명세 §9-1). */
    static boolean anyMapBook(JsonNode settingsBody) {
        for (boolean korea : new boolean[] {false, true}) {
            if (marketMode(settingsBody, korea) == Mode.ON && !NONE.equals(mapBook(settingsBody, korea))) {
                return true;
            }
        }
        return false;
    }

    /** 펼치기 예산(어림 토큰) — 없거나 범위 밖이면 기본값. */
    static int budget(JsonNode settingsBody) {
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, BUDGET_KEY);
        if (value != null && value.isIntegralNumber() && value.canConvertToInt() && value.asInt() >= 0 && value.asInt() <= MAX_BUDGET) {
            return value.asInt();
        }
        return DEFAULT_BUDGET;
    }

    // ------------------------------------------------------------------ 고르기와 렌더링
    /**
     * 지도 모드 렌더링의 입력.
     *
     * @param graph      그래프 문서(null이면 빈 문서 — 모든 노드가 기본값)
     * @param market     시장 코드({@code US}·{@code KR})
     * @param call       호출 종류({@value #CALL_DECISION}·{@value #CALL_INTRADAY})
     * @param hardRules  하드 규칙 줄(전체 로드와 같은 줄)
     * @param fixedRules 끝의 고정 문단(전체 로드와 같은 글)
     * @param packetKeys 패킷의 절 이름(null이면 {@code missing}을 계산하지 않음 — 미리보기)
     * @param triggers   켜진 조건 코드
     * @param budget     펼치기 예산(어림 토큰)
     */
    record Input(JsonNode frameBody, int version, JsonNode graph, String market, String call, List<String> hardRules, String fixedRules,
                 Set<String> packetKeys, Set<String> triggers, int budget) {
    }

    /** 자료가 패킷에 없는 노드 — {@code requires}의 절 가운데 없는 것. */
    record Missing(String node, List<String> requires) {
    }

    /**
     * 고른 결과와 지도 모드의 글.
     *
     * @param core         범위가 맞는 CORE 규칙(원칙 제외)
     * @param triggered    조건으로 실은 규칙
     * @param linked       연결로 실은 규칙
     * @param via          {@code linked}의 노드 → 닿은 길(링크 종류 또는 {@code TEXT})
     * @param stubs        제목만 실은 규칙
     * @param cut          예산을 넘어 전문으로 싣지 못한 규칙(가리킨 규칙이 있으면 {@code stubs}에도 있음)
     * @param outOfScope   범위가 맞지 않아 전문에서 빠진 규칙의 수
     * @param sharedPrefix 캐시 블록을 나누는 자리(글자 수) — 호출마다 달라지는 절(펼친 규칙·그루터기)이 있으면 그 앞, 없으면 하드 규칙 제목 앞
     */
    record Rendered(String market, String call, List<String> core, List<String> triggered, List<String> linked, Map<String, String> via,
                    List<String> stubs, List<String> cut, List<Missing> missing, List<String> triggers, int outOfScope,
                    String text, int sharedPrefix, String hash, int tokensEst) {

        /** 전문으로 실린 규칙인가(원칙은 늘 전문이라 여기 없음). */
        boolean full(String id) {
            return core.contains(id) || triggered.contains(id) || linked.contains(id);
        }
    }

    private record Node(String title, String load, Set<String> markets, Set<String> calls, List<String> appliesWhen, List<String> requires) {
    }

    private record Link(String from, String to, String type, String note) {
    }

    /** 지도 모드의 글과 그 기록(클래스 설명). */
    static Rendered render(Input in) {
        Map<String, String> sentences = FrameGraph.sentences(in.frameBody());
        List<String> order = new ArrayList<>(sentences.keySet());
        Map<String, Integer> position = new HashMap<>();
        for (int i = 0; i < order.size(); i++) {
            position.put(order.get(i), i);
        }
        Map<String, Node> nodes = nodes(in.graph(), sentences.keySet());
        List<Link> links = links(in.graph(), sentences.keySet());
        Set<String> triggers = in.triggers() == null ? Set.of() : in.triggers();

        // 1. 원칙 전부 · 범위가 맞는 CORE · 조건이 켜진 ON_TRIGGER
        Set<String> principles = new LinkedHashSet<>();
        List<String> core = new ArrayList<>();
        List<String> triggerable = new ArrayList<>();
        Set<String> outOfScope = new LinkedHashSet<>();
        Set<String> waiting = new LinkedHashSet<>();          // 범위는 맞지만 조건이 꺼진 ON_TRIGGER — 연결로만 실림
        for (String id : order) {
            if (id.startsWith("P")) {
                principles.add(id);
                continue;
            }
            Node node = nodes.get(id);
            if (node != null && !(node.markets().contains(in.market()) && node.calls().contains(in.call()))) {
                outOfScope.add(id);
            } else if (node == null || FrameGraph.CORE.equals(node.load())) {
                core.add(id);
            } else if (node.appliesWhen().stream().anyMatch(triggers::contains)) {
                triggerable.add(id);
            } else {
                waiting.add(id);
            }
        }
        // 2. 예산 — TRIGGERED 먼저. 한 번 넘치면 그 뒤 후보는 모두 cut(순서가 뜻을 가지므로 작은 것을 골라 끼워 넣지 않음).
        int budget = Math.max(0, in.budget());
        int used = 0;
        boolean over = false;
        List<String> triggered = new ArrayList<>();
        List<String> cut = new ArrayList<>();
        for (String id : triggerable) {
            int cost = FrameworkService.tokensEst(ruleLine(id, sentences.get(id), List.of()));
            if (!over && used + cost <= budget) {
                triggered.add(id);
                used += cost;
            } else {
                over = true;
                cut.add(id);
            }
        }
        // 3. 연결로 한 단계 — 씨앗(원칙·CORE·TRIGGERED)에서 따라가는 링크와 문장 안 참조. 범위 밖은 그루터기로만.
        Set<String> seeds = new LinkedHashSet<>(principles);
        seeds.addAll(core);
        seeds.addAll(triggered);
        Map<String, Integer> rank = new HashMap<>();
        Set<String> reachedOutOfScope = new LinkedHashSet<>();
        for (Link link : links) {
            int r = LINK_ORDER.indexOf(link.type());
            if (r < 0) {
                continue;
            }
            if (seeds.contains(link.from())) {
                reach(link.to(), r, waiting, outOfScope, rank, reachedOutOfScope);
            }
            if (FrameGraph.TENSION.equals(link.type()) && seeds.contains(link.to())) {
                reach(link.from(), r, waiting, outOfScope, rank, reachedOutOfScope);   // 긴장은 어느 쪽이 실려도 다른 쪽을 부름
            }
        }
        for (FrameGraph.TextRef ref : FrameGraph.textRefs(in.frameBody())) {
            if (seeds.contains(ref.from())) {
                reach(ref.to(), TEXT_REF_RANK, waiting, outOfScope, rank, reachedOutOfScope);
            }
        }
        List<String> candidates = new ArrayList<>(rank.keySet());
        candidates.sort(Comparator.<String>comparingInt(rank::get).thenComparingInt(position::get));
        List<String> linked = new ArrayList<>();
        Map<String, String> via = new LinkedHashMap<>();
        for (String id : candidates) {
            int cost = FrameworkService.tokensEst(ruleLine(id, sentences.get(id), List.of()));
            if (!over && used + cost <= budget) {
                linked.add(id);
                used += cost;
            } else {
                over = true;
                cut.add(id);
            }
        }
        linked.sort(Comparator.comparingInt(position::get));
        for (String id : linked) {
            int r = rank.get(id);
            via.put(id, r == TEXT_REF_RANK ? "TEXT" : LINK_ORDER.get(r));
        }
        Set<String> full = new LinkedHashSet<>(seeds);
        full.addAll(linked);

        // 4. 글 — 그루터기 절을 뺀 나머지를 먼저 만들고, 거기 적힌 번호 가운데 전문이 아닌 것을 그루터기로.
        Map<String, List<String>> notes = annotations(links, full);
        List<String> head = new ArrayList<>();
        head.add("# 투자 OS — v" + in.version() + " (" + FrameworkService.oneLine(Json.asText(in.frameBody(), "title")) + ")");
        head.add(ClaudePrompts.ROLE);
        head.add("## 원칙");
        if (principles.isEmpty()) {
            head.add("(없음)");
        }
        for (String id : principles) {
            head.add(FrameworkService.oneLine(id) + ". " + FrameworkService.oneLine(sentences.get(id)) + suffix(notes.get(id)));
        }
        String map = in.graph() == null ? "" : FrameGraph.renderMap(in.graph(), in.frameBody());
        if (!map.isEmpty()) {
            head.add(MAP_HEADING);
            head.add(map);
        }
        head.add("## 엔진");
        Set<String> coreSet = Set.copyOf(core);
        for (JsonNode engine : Json.array(in.frameBody(), "engines")) {
            head.add("### " + FrameworkService.oneLine(Json.asText(engine, "id")) + ". " + FrameworkService.oneLine(Json.asText(engine, "name")));
            List<JsonNode> rules = Json.array(engine, "rules");
            if (rules.isEmpty()) {
                head.add("- (규칙 없음)");
                continue;
            }
            boolean any = false;
            for (JsonNode rule : rules) {
                String id = Json.asText(rule, "id");
                if (id != null && coreSet.contains(id)) {
                    head.add(ruleLine(id, sentences.get(id), notes.get(id)));
                    any = true;
                }
            }
            if (!any) {
                head.add(NO_FULL_LINE);
            }
        }
        List<String> expanded = new ArrayList<>(triggered);
        expanded.addAll(linked);
        expanded.sort(Comparator.comparingInt(position::get));
        List<String> middle = new ArrayList<>();
        if (!expanded.isEmpty()) {
            middle.add(EXPANDED_HEADING);
            for (String id : expanded) {
                middle.add(ruleLine(id, sentences.get(id), notes.get(id)));
            }
        }
        List<String> tail = new ArrayList<>();
        tail.add("## 지침");
        String guidance = FrameworkService.multiLine(Json.asText(in.frameBody(), "guidance"));
        tail.add(guidance.isEmpty() ? "(없음)" : guidance);
        List<String> closing = new ArrayList<>();
        closing.add(FrameworkService.HARD_RULES_HEADING);
        closing.addAll(in.hardRules());
        closing.add(in.fixedRules());

        Set<String> stubSet = new LinkedHashSet<>(reachedOutOfScope);
        stubSet.addAll(cut);
        for (List<String> part : List.of(head, middle, tail, closing)) {
            for (String chunk : part) {
                addMentions(chunk, sentences.keySet(), full, stubSet);
            }
        }
        // 그루터기의 제목이 또 다른 번호를 적었으면 그것도(더 늘지 않을 때까지 — 노드 수가 유한해 끝남).
        boolean grew = true;
        while (grew) {
            grew = false;
            for (String id : List.copyOf(stubSet)) {
                int before = stubSet.size();
                addMentions(title(nodes.get(id)), sentences.keySet(), full, stubSet);
                grew |= stubSet.size() > before;
            }
        }
        List<String> stubs = new ArrayList<>(stubSet);
        stubs.sort(Comparator.comparingInt(position::get));
        List<String> stubLines = new ArrayList<>();
        if (!stubs.isEmpty()) {
            stubLines.add(STUB_HEADING);
            for (String id : stubs) {
                stubLines.add("- [" + id + "] " + title(nodes.get(id)));
            }
        }

        List<String> headLines = FrameworkService.flatten(head);
        List<String> rest = new ArrayList<>(middle);
        rest.addAll(stubLines);
        rest.addAll(tail);
        rest.addAll(closing);
        List<String> all = new ArrayList<>(headLines);
        all.addAll(FrameworkService.flatten(rest));
        String text = String.join("\n", all);
        // 호출마다 달라지는 절이 있으면 그 앞(머리 ~ 원칙 ~ 지도 ~ CORE 규칙)까지가 함께 쓰는 앞부분(명세 §5-3), 없으면 전체 로드와 같은 자리.
        int sharedPrefix = middle.isEmpty() && stubLines.isEmpty() ? FrameworkService.sharedPrefixLength(text)
                : String.join("\n", headLines).length() + 1;

        List<Missing> missing = new ArrayList<>();
        if (in.packetKeys() != null) {
            for (String id : full) {
                Node node = nodes.get(id);
                if (node == null) {
                    continue;
                }
                List<String> absent = node.requires().stream().filter(section -> !in.packetKeys().contains(section)).toList();
                if (!absent.isEmpty()) {
                    missing.add(new Missing(id, absent));
                }
            }
        }
        List<String> on = triggers.stream().sorted().toList();
        return new Rendered(in.market(), in.call(), List.copyOf(core), List.copyOf(triggered), List.copyOf(linked), via, List.copyOf(stubs),
                List.copyOf(cut), List.copyOf(missing), on, outOfScope.size(), text, sharedPrefix, PacketBuilder.sha256(text),
                FrameworkService.tokensEst(text));
    }

    /** 지도 모드로 보낼 수 있는 호출 종류 — 주간 복기·브리핑은 스위치가 어느 값이어도 전체 로드입니다(ADR 0057 결정 8). */
    private static final List<String> MAP_CALLS = List.of(CALL_DECISION, CALL_INTRADAY);

    /**
     * 지도 모드의 어느 호출에도 전문으로 실리지 않는 규칙(본문 순서) — 두 시장 × 결정·장중 판단마다 그래프에 적힌 조건을 모두 켜고 예산 없이
     * {@link #render}를 불러, 한 번도 전문({@link Rendered#full})이 아닌 번호만 남깁니다. 판정을 따로 만들지 않아 실제로 실리는 것과 어긋나지 않습니다.
     * 예산을 늘리면 전문이 줄지 않고 예산이 넉넉하면 조건을 더 켜도 줄지 않으므로, 여기 나온 번호는 어떤 조건·예산에서도 전문이 아닙니다.
     *
     * <p>원칙은 늘 전문이라 넣지 않고, 예산 때문에 잘리는 규칙도 넣지 않습니다. 설정·계좌·스위치와 무관한 그래프의 성질입니다 — 전체 로드로 보내는
     * 호출에는 이 규칙들도 그대로 실립니다. 저장 검사({@link FrameGraph#check})는 들어오는 링크·참조가 있는지만 보고 그 출발이 실리는지는 보지 않으며,
     * 프레임 글이 바뀌어 부르던 번호가 사라져도 다시 돌지 않습니다(QA-1134).
     *
     * @param graph 그래프 문서(null이면 빈 문서 — 모든 규칙이 전문이라 빈 목록)
     */
    static List<String> unreachable(JsonNode frameBody, JsonNode graph) {
        Set<String> left = new LinkedHashSet<>(FrameGraph.sentences(frameBody).keySet());
        left.removeIf(id -> id.startsWith("P"));
        Set<String> conditions = new LinkedHashSet<>();
        for (JsonNode node : Json.array(graph, "nodes")) {
            conditions.addAll(strings(node, "appliesWhen", List.of()));
        }
        for (String market : FrameGraph.MARKETS) {
            for (String call : MAP_CALLS) {
                if (left.isEmpty()) {
                    return List.of();                         // 모두 한 번은 실림(내린 규칙이 없는 그래프는 첫 호출에서 끝남)
                }
                // 꼬리(하드 규칙·고정 문단)는 그루터기에만 영향을 주므로 비워 둡니다.
                left.removeIf(render(new Input(frameBody, 0, graph, market, call, List.of(), "", null, conditions, Integer.MAX_VALUE))::full);
            }
        }
        return List.copyOf(left);
    }

    private static void reach(String target, int rank, Set<String> waiting, Set<String> outOfScope, Map<String, Integer> best,
                              Set<String> reachedOutOfScope) {
        if (outOfScope.contains(target)) {
            reachedOutOfScope.add(target);
        } else if (waiting.contains(target)) {
            best.merge(target, rank, Math::min);
        }
    }

    /** 글에 적힌 번호 가운데 본문에 있고 전문이 아닌 것을 {@code into}에 더합니다. */
    private static void addMentions(String text, Set<String> known, Set<String> full, Set<String> into) {
        for (String id : FrameGraph.mentions(text)) {
            if (known.contains(id) && !full.contains(id)) {
                into.add(id);
            }
        }
    }

    /** 규칙 한 줄 — {@code - [E1-R29] 문장 {긴장 E6-R27: 조정 문장} {반증 E1-R27}}(주석은 있을 때만). */
    private static String ruleLine(String id, String sentence, List<String> notes) {
        return "- [" + FrameworkService.oneLine(id) + "] " + FrameworkService.oneLine(sentence) + suffix(notes);
    }

    private static String suffix(List<String> notes) {
        return notes == null || notes.isEmpty() ? "" : " " + String.join(" ", notes);
    }

    /**
     * 전문으로 실린 노드의 줄에 붙이는 링크 주석 — 긴장 링크는 양쪽 줄에 상대 번호와 조정 문장을, 반증 링크는 출발 쪽 줄에 상대 번호를. 다른 종류의
     * 링크는 글에 적지 않습니다(고르는 데만 씀). 주석이 가리킨 번호도 빈 번호 검사의 대상입니다.
     */
    private static Map<String, List<String>> annotations(List<Link> links, Set<String> full) {
        Map<String, List<String>> out = new HashMap<>();
        for (Link link : links) {
            if (FrameGraph.TENSION.equals(link.type())) {
                String note = FrameworkService.oneLine(link.note());
                if (full.contains(link.from())) {
                    out.computeIfAbsent(link.from(), k -> new ArrayList<>()).add("{긴장 " + link.to() + ": " + note + "}");
                }
                if (full.contains(link.to())) {
                    out.computeIfAbsent(link.to(), k -> new ArrayList<>()).add("{긴장 " + link.from() + ": " + note + "}");
                }
            } else if ("FALSIFIER".equals(link.type()) && full.contains(link.from())) {
                out.computeIfAbsent(link.from(), k -> new ArrayList<>()).add("{반증 " + link.to() + "}");
            }
        }
        return out;
    }

    private static String title(Node node) {
        String title = node == null ? "" : FrameworkService.oneLine(node.title());
        return title.isEmpty() ? "(제목 없음)" : title;
    }

    private static Map<String, Node> nodes(JsonNode graph, Set<String> known) {
        Map<String, Node> out = new HashMap<>();
        for (JsonNode node : Json.array(graph, "nodes")) {
            String id = Json.asText(node, "id");
            if (id == null || !known.contains(id)) {
                continue;
            }
            JsonNode scope = node.get("scope");
            out.put(id, new Node(Json.asText(node, "title"), Json.asText(node, "load"), strings(scope, "markets", FrameGraph.MARKETS),
                    strings(scope, "calls", FrameGraph.CALLS), List.copyOf(strings(node, "appliesWhen", List.of())),
                    List.copyOf(strings(node, "requires", List.of()))));
        }
        return out;
    }

    /** 글 목록 — 칸이 없으면 {@code fallback}(범위가 없는 노드는 모든 시장·모든 호출로 읽음). */
    private static Set<String> strings(JsonNode holder, String field, List<String> fallback) {
        JsonNode value = holder == null ? null : holder.get(field);
        if (value == null || !value.isArray()) {
            return new LinkedHashSet<>(fallback);
        }
        Set<String> out = new LinkedHashSet<>();
        for (JsonNode item : value) {
            if (item.isString()) {
                out.add(item.asString());
            }
        }
        return out;
    }

    private static List<Link> links(JsonNode graph, Set<String> known) {
        List<Link> out = new ArrayList<>();
        for (JsonNode link : Json.array(graph, "links")) {
            String from = Json.asText(link, "from");
            String to = Json.asText(link, "to");
            String type = Json.asText(link, "type");
            if (from != null && to != null && type != null && known.contains(from) && known.contains(to)) {
                out.add(new Link(from, to, type, Json.asText(link, "note")));
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 그림자 기록의 재현율
    /**
     * 지도 모드였다면 그 번호가 전문으로 실렸는가 — 결정 행의 기록만으로 봅니다(다시 렌더링하지 않음): 원칙이거나, 그 결정이 본 그래프 판에서 범위가
     * 그 시장·호출 종류를 포함하는 CORE 규칙(그래프에 노드가 없는 규칙 포함)이거나, 그 결정의 TRIGGERED·LINKED 줄에 있는 규칙.
     *
     * @param graph    그 결정이 본 그래프 판의 문서(null이면 빈 문서 — 모든 규칙이 전문)
     * @param expanded 그 결정의 TRIGGERED·LINKED 노드
     */
    static boolean fullUnderMap(String id, JsonNode graph, String market, String call, Set<String> expanded) {
        if (id == null) {
            return false;
        }
        if (id.startsWith("P") || expanded.contains(id)) {
            return true;
        }
        for (JsonNode node : Json.array(graph, "nodes")) {
            if (id.equals(Json.asText(node, "id"))) {
                JsonNode scope = node.get("scope");
                return FrameGraph.CORE.equals(Json.asText(node, "load")) && strings(scope, "markets", FrameGraph.MARKETS).contains(market)
                        && strings(scope, "calls", FrameGraph.CALLS).contains(call);
            }
        }
        return true;
    }

    /**
     * 한 계좌·호출 종류의 그림자 기록 집계 — 펼치기를 계산한 결정 수, 그 가운데 근거 번호를 적은 결정 수, 적힌 번호(결정마다 서로 다른 번호) 수와
     * 그 가운데 지도 모드였어도 전문으로 실렸을 수. {@code uncovered}는 전문이 아니었을 번호별 횟수입니다(많은 순).
     */
    record Recall(String book, String call, int decisions, int citingDecisions, int cited, int covered, Map<String, Integer> uncovered) {
    }

    /** 한 결정의 기록을 {@link Recall} 집계에 더할 때 쓰는 누적기. */
    static final class RecallCount {
        private final String book;
        private final String call;
        private int decisions;
        private int citing;
        private int cited;
        private int covered;
        private final Map<String, Integer> uncovered = new HashMap<>();

        RecallCount(String book, String call) {
            this.book = book;
            this.call = call;
        }

        /** 결정 한 건 — {@code citedNodes}는 그 결정이 근거로 적은 서로 다른 번호, {@code expanded}는 TRIGGERED·LINKED 노드. */
        void add(Set<String> citedNodes, JsonNode graph, String market, Set<String> expanded) {
            decisions++;
            if (citedNodes.isEmpty()) {
                return;
            }
            citing++;
            for (String id : citedNodes) {
                cited++;
                if (fullUnderMap(id, graph, market, call, expanded)) {
                    covered++;
                } else {
                    uncovered.merge(id, 1, Integer::sum);
                }
            }
        }

        Recall result() {
            Map<String, Integer> sorted = new LinkedHashMap<>();
            uncovered.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .forEach(e -> sorted.put(e.getKey(), e.getValue()));
            return new Recall(book, call, decisions, citing, cited, covered, sorted);
        }
    }

    // ------------------------------------------------------------------ 결정 행의 기록
    /**
     * 한 호출이 쓴 프레임 — 보낼 때 잡은 그래프 판과 고른 결과. 결정 행을 쓸 때 그대로 기록합니다(기록 시점에 그래프를 다시 읽지 않음 — 호출하는
     * 사이 그래프가 저장돼도 그 결정이 본 판이 남음).
     *
     * @param mode     {@value #MODE_SHADOW}(전체 로드로 보냄)·{@value #MODE_MAP}(지도 모드로 보냄)·{@link FrameRefs#MODE_FULL}(인용 칸만 켠 결정이거나, 계산에 실패해 전체
     *                 로드로 보냄)
     * @param graphRev 보낼 때의 그래프 판(읽지 못했으면 null)
     * @param rendered 고른 결과(계산하지 않았거나 실패했으면 null)
     * @param failed   계산에 실패했으면 그 사유(아니면 null)
     */
    record Use(String mode, Integer graphRev, Rendered rendered, String failed) {
    }

    /**
     * 결정 행에 남기는 기록({@code frame_activation}) — {@code {mode, call, triggers, cut, stubs, missing:[{node, requires}], unknownRefs, droppedRefs?,
     * renderedHash, tokensEst, failed?}}. SHADOW의 {@code renderedHash}·{@code tokensEst}는 '켰다면 보냈을 글'의 것입니다.
     *
     * @param cited 응답의 인용(인용 칸이 없는 응답이면 null)
     */
    static ObjectNode activation(ObjectMapper mapper, Use use, FrameRefs.Cited cited) {
        ObjectNode out = mapper.createObjectNode();
        out.put("mode", use.mode());
        Rendered r = use.rendered();
        if (r != null) {
            out.put("call", r.call());
            add(out.putArray("triggers"), r.triggers());
            add(out.putArray("cut"), r.cut());
            add(out.putArray("stubs"), r.stubs());
            ArrayNode missing = out.putArray("missing");
            for (Missing m : r.missing()) {
                ObjectNode row = missing.addObject();
                row.put("node", m.node());
                add(row.putArray("requires"), m.requires());
            }
        }
        add(out.putArray("unknownRefs"), cited == null ? List.of() : cited.unknown());
        if (cited != null && cited.dropped() > 0) {
            out.put("droppedRefs", cited.dropped());
        }
        if (r != null) {
            out.put("renderedHash", r.hash());
            out.put("tokensEst", r.tokensEst());
        }
        if (use.failed() != null) {
            out.put("failed", use.failed());
        }
        return out;
    }

    private static void add(ArrayNode array, List<String> values) {
        values.forEach(array::add);
    }
}
