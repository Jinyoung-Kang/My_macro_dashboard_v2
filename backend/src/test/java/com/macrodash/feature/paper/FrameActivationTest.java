package com.macrodash.feature.paper;

import com.macrodash.Golden;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 프레임의 조건부 펼치기(ADR 0057 단계 3)의 순수 계산 — 무엇을 전문으로 싣는지, 지도 모드의 글, 빈 번호가 남지 않는지, 설정 읽기, 결정 행의 기록.
 * 자료는 모두 합성입니다({@link FrameGraphTest#frame()} — 운영 프레임의 문장·제목·요약을 가져오지 않음).
 */
class FrameActivationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<ClaudeBookProfile> PROFILES = List.of(ClaudeBookProfile.US_CLAUDE, ClaudeBookProfile.KR_CLAUDE,
            ClaudeBookProfile.KR_CLAUDE2, ClaudeBookProfile.KR_CLAUDE2_CHECKPOINT, ClaudeBookProfile.US_CLAUDE2, ClaudeBookProfile.US_CLAUDE2_C2,
            ClaudeBookProfile.US_CLAUDE2_CHECKPOINT, ClaudeBookProfile.US_CLAUDE_FT, ClaudeBookProfile.US_CLAUDE2_FT,
            ClaudeBookProfile.KR_CLAUDE_FT, ClaudeBookProfile.KR_CLAUDE2_FT);
    private static final List<String> HARD = List.of("- 합성 하드 규칙 하나", "- 합성 하드 규칙 둘");
    private static final String FIXED = "## 합성 고정 문단\n합성 출력 형식.";
    private static final Pattern RULE_LINE = Pattern.compile("^- \\[((?:E[1-8]-R|P)\\d+)] ");
    private static final Pattern PRINCIPLE_LINE = Pattern.compile("^(P\\d+)\\. ");

    // ------------------------------------------------------------------ 도우미
    /** 주제도 요약도 없는 빈 그래프에 노드만 얹은 문서(지도 절이 없음). */
    private static ObjectNode bare() {
        return FrameGraph.empty(MAPPER, 7);
    }

    private static ObjectNode put(ObjectNode graph, String id, String load, Consumer<ObjectNode> change) {
        ObjectNode node = FrameGraphTest.node(id, null, load);
        change.accept(node);
        ((ArrayNode) graph.get("nodes")).add(node);
        return graph;
    }

    private static ObjectNode put(ObjectNode graph, String id, String load) {
        return put(graph, id, load, node -> {
        });
    }

    private static void scope(ObjectNode node, List<String> markets, List<String> calls) {
        ObjectNode scope = node.putObject("scope");
        ArrayNode m = scope.putArray("markets");
        markets.forEach(m::add);
        ArrayNode c = scope.putArray("calls");
        calls.forEach(c::add);
    }

    private static void link(ObjectNode graph, String from, String to, String type, String note) {
        ObjectNode link = ((ArrayNode) graph.get("links")).addObject();
        link.put("from", from).put("to", to).put("type", type);
        if (note == null) {
            link.putNull("note");
        } else {
            link.put("note", note);
        }
    }

    private static FrameActivation.Rendered render(JsonNode frame, JsonNode graph, String market, String call, int budget, Set<String> triggers,
                                                   Set<String> packetKeys) {
        return FrameActivation.render(new FrameActivation.Input(frame, 7, graph, market, call, HARD, FIXED, packetKeys, triggers, budget));
    }

    private static FrameActivation.Rendered kr(JsonNode graph, String call, int budget) {
        return render(FrameGraphTest.frame(), graph, "KR", call, budget, Set.of(), null);
    }

    private static int cost(String id, String sentence) {
        return FrameworkService.tokensEst("- [" + id + "] " + sentence);
    }

    private static List<String> lines(String text) {
        return List.of(text.split("\n"));
    }

    /** 글에서 읽은 구조 — 전문으로 실린 번호(원칙 줄·규칙 줄)와 그루터기 번호. 렌더링 코드의 결과 칸을 믿지 않고 글만 봅니다. */
    private record Parsed(Set<String> full, Set<String> stubs, List<String> headings) {
    }

    private static Parsed parse(String text) {
        Set<String> full = new LinkedHashSet<>();
        Set<String> stubs = new LinkedHashSet<>();
        List<String> headings = new ArrayList<>();
        String section = "";
        for (String line : lines(text)) {
            if (line.startsWith("## ")) {
                section = line;
                headings.add(line);
                continue;
            }
            Matcher rule = RULE_LINE.matcher(line);
            if (FrameActivation.STUB_HEADING.equals(section)) {
                if (rule.find()) {
                    stubs.add(rule.group(1));
                }
            } else if ("## 엔진".equals(section) || FrameActivation.EXPANDED_HEADING.equals(section)) {
                if (rule.find()) {
                    assertThat(full.add(rule.group(1))).as("전문이 두 번 실림: " + rule.group(1)).isTrue();
                }
            } else if ("## 원칙".equals(section)) {
                Matcher principle = PRINCIPLE_LINE.matcher(line);
                if (principle.find()) {
                    full.add(principle.group(1));
                }
            }
        }
        return new Parsed(full, stubs, headings);
    }

    /** 빈 번호가 없다 — 글 어디에든 적힌(본문에 있는) 번호는 전문이거나 그루터기이고, 둘은 겹치지 않으며, 결과 칸이 글과 같다. */
    private static void assertNoDanglingNumbers(JsonNode frame, FrameActivation.Rendered r, String label) {
        Set<String> known = FrameGraph.sentences(frame).keySet();
        Parsed parsed = parse(r.text());
        Set<String> mentioned = new LinkedHashSet<>(FrameGraph.mentions(r.text()));
        mentioned.retainAll(known);
        Set<String> covered = new LinkedHashSet<>(parsed.full());
        covered.addAll(parsed.stubs());
        assertThat(covered).as(label + " — 적힌 번호는 모두 전문이거나 그루터기").containsAll(mentioned);
        assertThat(java.util.Collections.disjoint(parsed.full(), parsed.stubs())).as(label + " — 전문과 그루터기는 겹치지 않음").isTrue();
        assertThat(parsed.stubs()).as(label + " — stubs 칸이 글과 같음").containsExactlyElementsOf(r.stubs());
        Set<String> rules = new LinkedHashSet<>(parsed.full());
        rules.removeIf(id -> id.startsWith("P"));
        Set<String> recorded = new LinkedHashSet<>(r.core());
        recorded.addAll(r.triggered());
        recorded.addAll(r.linked());
        assertThat(rules).as(label + " — 전문 규칙이 core·triggered·linked 칸과 같음").containsExactlyInAnyOrderElementsOf(recorded);
        assertThat(r.stubs()).as(label + " — 예산으로 자른 규칙은 그루터기로 남음").containsAll(r.cut());
        assertThat(r.hash()).isEqualTo(PacketBuilder.sha256(r.text()));
    }

    // ------------------------------------------------------------------ 빈 그래프
    @Test
    @DisplayName("빈 그래프(없음·빈 문서)의 지도 모드 글은 전체 로드와 글자까지 같다 — 계좌 프로필 11개 × 결정·장중, 캐시 블록을 나누는 자리도 같음")
    void emptyGraphRendersTheFullText() {
        for (JsonNode frame : List.of(FrameGraphTest.frame(), FrameworkService.interimBody(MAPPER))) {
            int rules = (int) FrameGraph.sentences(frame).keySet().stream().filter(id -> !id.startsWith("P")).count();
            for (ClaudeBookProfile profile : PROFILES) {
                for (boolean decisionCall : new boolean[] {true, false}) {
                    String full = FrameworkService.render(profile, frame, 7, null, decisionCall);
                    FrameworkService.Tail tail = FrameworkService.tail(profile, null, decisionCall);
                    for (JsonNode graph : new JsonNode[] {null, bare()}) {
                        FrameActivation.Rendered r = FrameActivation.render(new FrameActivation.Input(frame, 7, graph,
                                profile.market().code(), decisionCall ? FrameActivation.CALL_DECISION : FrameActivation.CALL_INTRADAY,
                                tail.hardRules(), tail.fixedRules(), null, Set.of(), 0));
                        assertThat(r.text()).as(profile.code() + " " + decisionCall).isEqualTo(full);
                        assertThat(r.sharedPrefix()).isEqualTo(FrameworkService.sharedPrefixLength(full));
                        assertThat(r.core()).hasSize(rules);
                        assertThat(r.triggered()).isEmpty();
                        assertThat(r.linked()).isEmpty();
                        assertThat(r.stubs()).isEmpty();
                        assertThat(r.cut()).isEmpty();
                        assertThat(r.outOfScope()).isZero();
                        assertThat(r.tokensEst()).isEqualTo(FrameworkService.tokensEst(full));
                    }
                }
            }
        }
    }

    @Test
    @DisplayName("모든 노드가 CORE·전체 범위인 그래프는 지도 절 하나만 더한다 — 원칙과 엔진 사이, 규칙 줄은 전체 로드 그대로")
    void allCoreGraphOnlyAddsTheMap() {
        ObjectNode graph = FrameGraphTest.graph();
        ((ObjectNode) graph.get("nodes").get(1)).put("load", "CORE");
        ((ArrayNode) graph.get("links")).removeAll();
        FrameActivation.Rendered r = kr(graph, FrameActivation.CALL_DECISION, 0);
        String full = String.join("\n", FrameworkService.flatten(List.of(
                "# 투자 OS — v7 (합성 프레임)", ClaudePrompts.ROLE, "## 원칙", "P1. 합성 원칙 하나.", "P2. 합성 원칙 둘(E1-R1의 상위 원칙).",
                FrameActivation.MAP_HEADING, FrameGraph.renderMap(graph, FrameGraphTest.frame()))));
        assertThat(r.text()).startsWith(full + "\n## 엔진\n");
        List<String> withoutMap = new ArrayList<>(lines(r.text()));
        int at = withoutMap.indexOf(FrameActivation.MAP_HEADING);
        withoutMap.subList(at, at + 1 + lines(FrameGraph.renderMap(graph, FrameGraphTest.frame())).size()).clear();
        assertThat(String.join("\n", withoutMap)).isEqualTo(kr(null, FrameActivation.CALL_DECISION, 0).text());
        // 호출마다 달라지는 절이 없으면 하드 규칙 제목 앞에서 나눔(전체 로드와 같은 규칙).
        assertThat(r.text().substring(r.sharedPrefix())).startsWith(FrameworkService.HARD_RULES_HEADING);
    }

    // ------------------------------------------------------------------ 범위
    @Test
    @DisplayName("범위가 맞지 않는 규칙은 전문에서 빠지고, 링크나 문장 안 참조로 닿아도 제목 한 줄로만 돌아온다 — 호출 종류와 시장 모두")
    void outOfScopeNodesComeBackOnlyAsStubs() {
        ObjectNode graph = bare();
        put(graph, "E6-R1", "CORE", node -> scope(node, List.of("KR", "US"), List.of("DECISION")));   // 장중에서 내림 — E1-R2가 번호로 적음
        put(graph, "E1-R3", "CORE", node -> scope(node, List.of("US"), List.of("DECISION", "INTRADAY")));   // 미국만 — 링크로 닿음
        put(graph, "E1-R4", "CORE", node -> scope(node, List.of("KR", "US"), List.of("DECISION")));   // 장중에서 내림 — 아무도 가리키지 않음
        link(graph, "E1-R1", "E1-R3", "PREMISE", null);

        FrameActivation.Rendered decision = kr(graph, FrameActivation.CALL_DECISION, 8_000);
        assertThat(decision.core()).containsExactly("E1-R1", "E1-R2", "E1-R4", "E6-R1", "E6-R2");
        assertThat(decision.stubs()).containsExactly("E1-R3");
        assertThat(decision.outOfScope()).isEqualTo(1);

        FrameActivation.Rendered intraday = kr(graph, FrameActivation.CALL_INTRADAY, 8_000);
        assertThat(intraday.core()).containsExactly("E1-R1", "E1-R2", "E6-R2");
        assertThat(intraday.linked()).isEmpty();
        assertThat(intraday.stubs()).containsExactly("E1-R3", "E6-R1");
        assertThat(intraday.outOfScope()).isEqualTo(3);
        assertThat(intraday.text()).contains("- [E6-R1] 합성 제목 E6-R1").doesNotContain("합성 규칙 마.");
        assertThat(intraday.text()).doesNotContain("E1-R4");   // 가리키는 곳이 없는 범위 밖 규칙은 글에 없음
        assertThat(intraday.text().substring(intraday.sharedPrefix())).startsWith(FrameActivation.STUB_HEADING + "\n- [E1-R3] ");
        assertNoDanglingNumbers(FrameGraphTest.frame(), intraday, "장중");

        FrameActivation.Rendered us = render(FrameGraphTest.frame(), graph, "US", FrameActivation.CALL_INTRADAY, 8_000, Set.of(), null);
        assertThat(us.core()).contains("E1-R3").doesNotContain("E6-R1", "E1-R4");
    }

    @Test
    @DisplayName("전문 규칙이 한 엔진에 하나도 없으면 그 엔진 제목 아래에 '없음' 줄을 적는다(빈 엔진은 '규칙 없음' 그대로)")
    void enginesWithoutFullRulesSayso() {
        ObjectNode graph = bare();
        for (String id : List.of("E6-R1", "E6-R2")) {
            put(graph, id, "CORE", node -> scope(node, List.of("US"), List.of("DECISION")));
        }
        List<String> text = lines(kr(graph, FrameActivation.CALL_DECISION, 0).text());
        assertThat(text.get(text.indexOf("### E6. 합성 엔진 6") + 1)).isEqualTo(FrameActivation.NO_FULL_LINE);
        assertThat(text.get(text.indexOf("### E2. 합성 엔진 2") + 1)).isEqualTo("- (규칙 없음)");
    }

    // ------------------------------------------------------------------ 조건·연결
    @Test
    @DisplayName("ON_TRIGGER 규칙: 조건이 켜지면 TRIGGERED, 실린 규칙의 링크·문장 안 참조로 한 단계 닿으면 LINKED, 닿지 않으면 글에 없다")
    void onTriggerNodesAreTriggeredLinkedOrAbsent() {
        ObjectNode graph = bare();
        put(graph, "E1-R3", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        put(graph, "E6-R1", "ON_TRIGGER");                     // E1-R2(CORE)가 번호로 적음 → LINKED(TEXT)
        put(graph, "E1-R4", "ON_TRIGGER");                     // E1-R3(조건이 켜져야 실림)의 전제 → 조건이 켜진 호출에서만 LINKED
        link(graph, "E1-R3", "E1-R4", "PREMISE", null);

        FrameActivation.Rendered off = kr(graph, FrameActivation.CALL_DECISION, 8_000);
        assertThat(off.triggered()).isEmpty();
        assertThat(off.linked()).containsExactly("E6-R1");
        assertThat(off.via()).containsEntry("E6-R1", "TEXT");
        assertThat(off.text()).doesNotContain("E1-R3", "E1-R4");
        assertThat(off.stubs()).isEmpty();

        FrameActivation.Rendered on = render(FrameGraphTest.frame(), graph, "KR", FrameActivation.CALL_DECISION, 8_000, Set.of("SYNTH_CODE"),
                null);
        assertThat(on.triggered()).containsExactly("E1-R3");
        assertThat(on.triggers()).containsExactly("SYNTH_CODE");
        assertThat(on.linked()).containsExactly("E1-R4", "E6-R1");
        assertThat(on.via()).containsEntry("E1-R4", "PREMISE").containsEntry("E6-R1", "TEXT");
        // 펼친 규칙은 CORE 규칙 뒤, 지침 앞에 본문 순서로 — 캐시 블록은 그 절 앞에서 나눔.
        assertThat(on.text().substring(on.sharedPrefix())).startsWith(FrameActivation.EXPANDED_HEADING
                + "\n- [E1-R3] 합성 규칙 다.\n- [E1-R4] 합성 규칙 라.\n- [E6-R1] 합성 규칙 마.\n## 지침\n");
        assertThat(parse(on.text()).headings()).containsExactly("## 원칙", "## 엔진", FrameActivation.EXPANDED_HEADING, "## 지침",
                FrameworkService.HARD_RULES_HEADING, "## 합성 고정 문단");
        assertNoDanglingNumbers(FrameGraphTest.frame(), on, "조건 켜짐");
    }

    @Test
    @DisplayName("연결은 한 단계만 — LINKED로 실린 규칙이 가리키는 ON_TRIGGER 규칙은 전문이 아니라 그루터기")
    void linkedNodesDoNotPullFurther() {
        ObjectNode graph = bare();
        put(graph, "E1-R2", "ON_TRIGGER");     // P2 … 아니라 E6-R2(CORE)가 번호로 적음 → LINKED. 문장이 E6-R1을 적음.
        put(graph, "E6-R1", "ON_TRIGGER");     // E1-R2에서만 닿음 → 두 단계째라 전문이 아님
        FrameActivation.Rendered r = kr(graph, FrameActivation.CALL_DECISION, 8_000);
        assertThat(r.linked()).containsExactly("E1-R2");
        assertThat(r.stubs()).containsExactly("E6-R1");
        assertNoDanglingNumbers(FrameGraphTest.frame(), r, "한 단계");
    }

    @Test
    @DisplayName("LINKED를 채우는 순서는 반증 → 긴장 → 전제 → 구체화 → 문장 안 참조 — 예산이 모자라면 앞 순서가 실리고 나머지는 cut과 그루터기")
    void linkedCandidatesFillByLinkRank() {
        ObjectNode graph = bare();
        for (String id : List.of("E1-R3", "E1-R4", "E6-R1", "E6-R2")) {
            put(graph, id, "ON_TRIGGER");
        }
        link(graph, "E1-R1", "E6-R2", "FALSIFIER", null);
        link(graph, "E1-R4", "E1-R1", "TENSION", "합성 조정 문장");      // 긴장은 어느 쪽이 실려도 다른 쪽을 부름(E1-R1이 실림 → E1-R4)
        link(graph, "E1-R1", "E1-R3", "REFINES", null);
        link(graph, "E1-R1", "E6-R1", "SUPPORTS", null);                 // 따라가지 않는 종류 — E6-R1은 문장 안 참조(E1-R2)로만 닿음
        int falsifier = cost("E6-R2", "합성 규칙 바(E1-R2 자신을 가리키는 E6-R2는 세지 않음).");
        int tension = cost("E1-R4", "합성 규칙 라.");

        FrameActivation.Rendered all = kr(graph, FrameActivation.CALL_DECISION, 8_000);
        assertThat(all.linked()).containsExactly("E1-R3", "E1-R4", "E6-R1", "E6-R2");
        assertThat(all.via()).containsEntry("E6-R2", "FALSIFIER").containsEntry("E1-R4", "TENSION").containsEntry("E1-R3", "REFINES")
                .containsEntry("E6-R1", "TEXT");

        FrameActivation.Rendered two = kr(graph, FrameActivation.CALL_DECISION, falsifier + tension);
        assertThat(two.linked()).containsExactly("E1-R4", "E6-R2");
        assertThat(two.cut()).containsExactly("E1-R3", "E6-R1");
        assertThat(two.stubs()).containsExactly("E1-R3", "E6-R1");
        assertNoDanglingNumbers(FrameGraphTest.frame(), two, "예산 둘");

        FrameActivation.Rendered none = kr(graph, FrameActivation.CALL_DECISION, 0);
        assertThat(none.linked()).isEmpty();
        assertThat(none.cut()).containsExactly("E6-R2", "E1-R4", "E1-R3", "E6-R1");
        assertThat(none.stubs()).containsExactly("E1-R3", "E1-R4", "E6-R1", "E6-R2");
        assertThat(none.text()).doesNotContain(FrameActivation.EXPANDED_HEADING);
        assertNoDanglingNumbers(FrameGraphTest.frame(), none, "예산 0");
    }

    @Test
    @DisplayName("예산은 순서대로 끊는다 — 한 번 넘친 뒤의 후보는 들어갈 만큼 작아도 cut(작은 것을 골라 끼워 넣지 않음), TRIGGERED가 LINKED보다 먼저")
    void budgetCutsStrictlyInOrder() {
        ObjectNode frame = FrameGraphTest.frame();
        ((ObjectNode) frame.get("engines").get(0).get("rules").get(2)).put("text", "합성 규칙 다 — " + "긴 문장 ".repeat(40));
        ObjectNode graph = bare();
        put(graph, "E1-R3", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        put(graph, "E1-R4", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        put(graph, "E6-R1", "ON_TRIGGER");
        int small = cost("E1-R4", "합성 규칙 라.") + cost("E6-R1", "합성 규칙 마.");

        FrameActivation.Rendered r = render(frame, graph, "KR", FrameActivation.CALL_DECISION, small, Set.of("SYNTH_CODE"), null);
        assertThat(r.triggered()).isEmpty();
        assertThat(r.linked()).isEmpty();
        assertThat(r.cut()).containsExactly("E1-R3", "E1-R4", "E6-R1");
        assertNoDanglingNumbers(frame, r, "넘침");
    }

    // ------------------------------------------------------------------ 링크 주석
    @Test
    @DisplayName("링크 주석: 긴장은 양쪽 줄에 상대 번호와 조정 문장, 반증은 출발 쪽 줄에 상대 번호 — 주석이 가리킨 번호가 전문이 아니면 그루터기")
    void tensionAndFalsifierAnnotations() {
        ObjectNode graph = bare();
        link(graph, "E1-R3", "E6-R2", "TENSION", "합성 조정\n문장");
        link(graph, "E1-R1", "E1-R4", "FALSIFIER", null);
        link(graph, "P1", "E1-R1", "PREMISE", null);                     // 글에 적지 않는 종류
        FrameActivation.Rendered both = kr(graph, FrameActivation.CALL_DECISION, 0);
        assertThat(lines(both.text())).contains("- [E1-R3] 합성 규칙 다. {긴장 E6-R2: 합성 조정 문장}",
                "- [E6-R2] 합성 규칙 바(E1-R2 자신을 가리키는 E6-R2는 세지 않음). {긴장 E1-R3: 합성 조정 문장}",
                "- [E1-R1] 합성 규칙 가. {반증 E1-R4}", "- [E1-R4] 합성 규칙 라.", "P1. 합성 원칙 하나.");
        assertThat(both.stubs()).isEmpty();

        put(graph, "E6-R2", "CORE", node -> scope(node, List.of("KR", "US"), List.of("DECISION")));
        put(graph, "E1-R4", "CORE", node -> scope(node, List.of("US"), List.of("DECISION", "INTRADAY")));
        FrameActivation.Rendered intraday = kr(graph, FrameActivation.CALL_INTRADAY, 0);
        assertThat(lines(intraday.text())).contains("- [E1-R3] 합성 규칙 다. {긴장 E6-R2: 합성 조정 문장}", "- [E1-R1] 합성 규칙 가. {반증 E1-R4}");
        assertThat(intraday.stubs()).containsExactly("E1-R4", "E6-R2");
        assertNoDanglingNumbers(FrameGraphTest.frame(), intraday, "주석");
    }

    @Test
    @DisplayName("긴장 링크는 방향과 상관없이 따라간다 — 한쪽이 실리면 ON_TRIGGER인 다른 쪽이 LINKED")
    void tensionIsFollowedBothWays() {
        for (boolean reversed : new boolean[] {false, true}) {
            ObjectNode graph = bare();
            put(graph, "E1-R4", "ON_TRIGGER");
            link(graph, reversed ? "E1-R4" : "E1-R1", reversed ? "E1-R1" : "E1-R4", "TENSION", "합성 조정 문장");
            FrameActivation.Rendered r = kr(graph, FrameActivation.CALL_DECISION, 8_000);
            assertThat(r.linked()).containsExactly("E1-R4");
            assertThat(lines(r.text())).contains("- [E1-R4] 합성 규칙 라. {긴장 E1-R1: 합성 조정 문장}",
                    "- [E1-R1] 합성 규칙 가. {긴장 E1-R4: 합성 조정 문장}");
        }
    }

    // ------------------------------------------------------------------ 그루터기
    @Test
    @DisplayName("그루터기는 글 전체에서 모은다 — 원칙 문장·지도 요약·지침·하드 규칙·고정 문단·그루터기 제목이 적은 번호까지(더 늘지 않을 때까지)")
    void stubsCoverEveryMentionInTheRenderedText() {
        ObjectNode frame = FrameGraphTest.frame();
        frame.put("guidance", "합성 지침(E6-R2 참고).");
        ObjectNode graph = FrameGraphTest.graph();
        ((ArrayNode) graph.get("nodes")).removeAll();
        ((ArrayNode) graph.get("links")).removeAll();
        ((ObjectNode) graph.get("topics").get(0)).put("summary", "합성 주제 요약 가(E1-R3 중심)");
        List<String> us = List.of("US");
        List<String> calls = List.of("DECISION", "INTRADAY");
        put(graph, "E1-R1", "CORE", node -> scope(node.put("title", "합성 제목 E1-R1(E6-R1과 짝)"), us, calls));   // P2가 적음, 제목이 E6-R1을 적음
        put(graph, "E6-R1", "CORE", node -> scope(node.put("title", "합성 제목 E6-R1(E1-R1과 짝)"), us, calls));   // 서로 가리키는 제목 — 끝남
        put(graph, "E6-R2", "CORE", node -> scope(node, us, calls));                                                // 지침이 적음
        put(graph, "E1-R3", "CORE", node -> scope(node, us, calls));                                                // 지도 요약이 적음
        put(graph, "E1-R4", "CORE", node -> scope(node, us, calls));                                                // 하드 규칙이 적음
        put(graph, "E1-R2", "CORE", node -> scope(node, us, calls));                                                // 고정 문단이 적음

        FrameActivation.Rendered r = FrameActivation.render(new FrameActivation.Input(frame, 7, graph, "KR", FrameActivation.CALL_DECISION,
                List.of("- 합성 하드 규칙(E1-R4)"), "## 합성 고정 문단\nE1-R2를 따른다.", null, Set.of(), 0));
        assertThat(r.core()).isEmpty();
        assertThat(r.stubs()).containsExactly("E1-R1", "E1-R2", "E1-R3", "E1-R4", "E6-R1", "E6-R2");
        assertThat(lines(r.text())).contains("- [E1-R1] 합성 제목 E1-R1(E6-R1과 짝)", "- [E6-R1] 합성 제목 E6-R1(E1-R1과 짝)");
        assertThat(parse(r.text()).headings()).containsExactly("## 원칙", FrameActivation.MAP_HEADING, "## 엔진", FrameActivation.STUB_HEADING,
                "## 지침", FrameworkService.HARD_RULES_HEADING, "## 합성 고정 문단");
        assertNoDanglingNumbers(frame, r, "글 전체");
    }

    @Test
    @DisplayName("제목이 없는 그루터기는 '(제목 없음)' — 그래프에 노드가 없는 규칙은 범위 밖이 될 수 없어 예산으로 잘린 때만 생긴다")
    void stubWithoutTitle() {
        ObjectNode graph = bare();
        put(graph, "E6-R1", "ON_TRIGGER", node -> node.put("title", ""));
        FrameActivation.Rendered r = kr(graph, FrameActivation.CALL_DECISION, 0);
        assertThat(lines(r.text())).contains("- [E6-R1] (제목 없음)");
    }

    // ------------------------------------------------------------------ 요구 자료
    @Test
    @DisplayName("요구 자료가 패킷에 없으면 missing에 적는다 — 전문으로 실린 노드만, 패킷 절 이름을 모르면(미리보기) 계산하지 않는다")
    void missingRequirements() {
        ObjectNode graph = bare();
        put(graph, "E1-R1", "CORE", node -> ((ArrayNode) node.get("requires")).add("11c_reading").add("99_absent"));
        put(graph, "E1-R3", "CORE", node -> ((ArrayNode) node.get("requires")).add("11c_reading"));
        put(graph, "E1-R4", "CORE", node -> {
            ((ArrayNode) node.get("requires")).add("99_absent");
            scope(node, List.of("US"), List.of("DECISION"));
        });
        FrameActivation.Rendered r = render(FrameGraphTest.frame(), graph, "KR", FrameActivation.CALL_DECISION, 0, Set.of(),
                Set.of("11c_reading", "1_meta"));
        assertThat(r.missing()).containsExactly(new FrameActivation.Missing("E1-R1", List.of("99_absent")));
        assertThat(kr(graph, FrameActivation.CALL_DECISION, 0).missing()).isEmpty();
    }

    // ------------------------------------------------------------------ 성질
    @Test
    @Timeout(20)
    @DisplayName("종류가 섞인 고리(전제 → 구체화 → 긴장)와 서로 가리키는 제목이 있어도 끝난다")
    void mixedLoopsTerminate() {
        ObjectNode graph = bare();
        for (String id : List.of("E1-R3", "E1-R4", "E6-R1")) {
            put(graph, id, "ON_TRIGGER", node -> node.put("title", "합성 제목(E1-R3·E1-R4·E6-R1)"));
        }
        link(graph, "E1-R3", "E1-R4", "PREMISE", null);
        link(graph, "E1-R4", "E6-R1", "REFINES", null);
        link(graph, "E6-R1", "E1-R3", "TENSION", "합성 조정 문장");
        for (int budget : new int[] {0, 20, 8_000}) {
            assertNoDanglingNumbers(FrameGraphTest.frame(), kr(graph, FrameActivation.CALL_DECISION, budget), "고리 " + budget);
        }
    }

    @Test
    @DisplayName("같은 입력이면 같은 글 — 두 번 렌더링한 글자와 해시가 같다")
    void renderingIsDeterministic() {
        ObjectNode graph = randomGraph(FrameGraphTest.frame(), new Random(11));
        FrameActivation.Rendered a = render(FrameGraphTest.frame(), graph, "KR", FrameActivation.CALL_INTRADAY, 40, Set.of("SYNTH_CODE"),
                Set.of("1_meta"));
        FrameActivation.Rendered b = render(FrameGraphTest.frame(), graph.deepCopy(), "KR", FrameActivation.CALL_INTRADAY, 40,
                Set.of("SYNTH_CODE"), Set.of("1_meta"));
        assertThat(a).isEqualTo(b);
    }

    @Test
    @DisplayName("빈 번호가 남지 않는다 — 무작위 그래프(범위·로드·링크·제목 속 번호) × 두 프레임 × 시장·호출 종류 × 예산 × 조건에서 적힌 번호는 "
            + "모두 전문이거나 그루터기")
    void noDanglingNumbersOnAnyGraph() {
        Random random = new Random(20261206);
        int checked = 0;
        for (JsonNode frame : List.of(FrameGraphTest.frame(), FrameworkService.interimBody(MAPPER))) {
            for (int i = 0; i < 40; i++) {
                ObjectNode graph = randomGraph(frame, random);
                for (String market : List.of("US", "KR")) {
                    for (String call : List.of(FrameActivation.CALL_DECISION, FrameActivation.CALL_INTRADAY)) {
                        for (int budget : new int[] {0, 60, 8_000}) {
                            Set<String> triggers = random.nextBoolean() ? Set.of("SYNTH_CODE") : Set.of();
                            FrameActivation.Rendered r = render(frame, graph, market, call, budget, triggers, Set.of("1_meta"));
                            assertNoDanglingNumbers(frame, r, "그래프 " + i + " " + market + " " + call + " 예산 " + budget);
                            checked++;
                        }
                    }
                }
            }
        }
        assertThat(checked).isEqualTo(2 * 40 * 2 * 2 * 3);
    }

    // ------------------------------------------------------------------ 닿지 않는 규칙(QA-1134)
    @Test
    @DisplayName("QA-1134: 어느 호출에도 전문으로 실리지 않는 규칙 — 조건은 모두 켜진 것으로 보고(조건이 있는 규칙과 거기서 한 단계 닿는 규칙은 넣지 않음), "
            + "두 단계째 규칙과 닿을 길이 없는 규칙만 본문 순서로 낸다. 그래프가 없거나 비었으면 빈 목록")
    void unreachableTurnsEveryConditionOn() {
        JsonNode frame = FrameGraphTest.frame();
        assertThat(FrameActivation.unreachable(frame, null)).isEmpty();
        assertThat(FrameActivation.unreachable(frame, bare())).isEmpty();

        ObjectNode graph = bare();
        put(graph, "E1-R4", "ON_TRIGGER");
        put(graph, "E1-R3", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        assertThat(FrameActivation.unreachable(frame, graph)).as("E1-R3은 조건이 켜지면 실림").containsExactly("E1-R4");
        link(graph, "E1-R3", "E1-R4", "SUPPORTS", null);
        assertThat(FrameActivation.unreachable(frame, graph)).as("근거 링크는 따라가지 않음").containsExactly("E1-R4");
        link(graph, "E1-R3", "E1-R4", "PREMISE", null);
        assertThat(FrameActivation.unreachable(frame, graph)).as("조건이 켜진 호출에서 E1-R3의 전제로 실림").isEmpty();

        ObjectNode steps = bare();
        put(steps, "E1-R2", "ON_TRIGGER");                     // E6-R2(CORE)의 문장이 번호로 적음 → 연결로 실림
        put(steps, "E6-R1", "ON_TRIGGER");                     // E1-R2의 문장에서만 닿음 → 두 단계째
        assertThat(FrameActivation.unreachable(frame, steps)).containsExactly("E6-R1");
    }

    @Test
    @DisplayName("QA-1134: 범위 — 한 시장·한 호출 종류에만 싣는 규칙은 닿는 규칙이고, 부르는 쪽과 불리는 쪽의 범위가 겹치지 않거나 복기·브리핑에만 싣게 한 "
            + "규칙은 지도 모드에서 전문이 될 수 없어 낸다(제목만 실려도 낸다)")
    void unreachableNeedsTheSourceInTheSameCall() {
        JsonNode frame = FrameGraphTest.frame();
        ObjectNode graph = bare();
        put(graph, "E1-R3", "CORE", node -> scope(node, List.of("KR"), List.of("DECISION")));
        put(graph, "E1-R4", "ON_TRIGGER", node -> scope(node, List.of("KR"), FrameGraph.CALLS));
        link(graph, "E1-R3", "E1-R4", "PREMISE", null);
        assertThat(FrameActivation.unreachable(frame, graph)).as("한국 결정에서 둘 다 실림").isEmpty();

        ObjectNode apart = bare();
        put(apart, "E1-R3", "CORE", node -> scope(node, List.of("US"), FrameGraph.CALLS));
        put(apart, "E1-R4", "ON_TRIGGER", node -> scope(node, List.of("KR"), FrameGraph.CALLS));
        link(apart, "E1-R3", "E1-R4", "PREMISE", null);
        put(apart, "E6-R2", "CORE", node -> scope(node, FrameGraph.MARKETS, List.of("REVIEW", "BRIEFING")));
        assertThat(kr(apart, FrameActivation.CALL_DECISION, 8_000).stubs()).as("E1-R2의 문장이 적어 제목만 실림").containsExactly("E6-R2");
        assertThat(FrameActivation.unreachable(frame, apart)).containsExactly("E1-R4", "E6-R2");
    }

    @Test
    @DisplayName("QA-1134: 무작위 그래프에서도 실제로 보낼 글과 어긋나지 않는다 — 낸 규칙은 어떤 시장·호출 종류·예산·조건의 글에도 전문이 없고, 내지 않은 규칙은 "
            + "예산이 넉넉하고 조건이 켜진 글 가운데 하나에는 전문이 있다")
    void unreachableAgreesWithTheRenderedText() {
        Random random = new Random(20261224);
        int listed = 0;
        for (JsonNode frame : List.of(FrameGraphTest.frame(), FrameworkService.interimBody(MAPPER))) {
            for (int i = 0; i < 40; i++) {
                ObjectNode graph = randomGraph(frame, random);
                Set<String> ever = new LinkedHashSet<>();
                Set<String> atBest = new LinkedHashSet<>();
                for (String market : FrameGraph.MARKETS) {
                    for (String call : List.of(FrameActivation.CALL_DECISION, FrameActivation.CALL_INTRADAY)) {
                        for (int budget : new int[] {0, 60, 1_000_000}) {
                            for (Set<String> triggers : List.of(Set.<String>of(), Set.of("SYNTH_CODE"))) {
                                Set<String> full = parse(render(frame, graph, market, call, budget, triggers, null).text()).full();
                                ever.addAll(full);
                                if (budget == 1_000_000 && !triggers.isEmpty()) {
                                    atBest.addAll(full);
                                }
                            }
                        }
                    }
                }
                List<String> unreachable = FrameActivation.unreachable(frame, graph);
                List<String> expected = new ArrayList<>(FrameGraph.sentences(frame).keySet());
                expected.removeAll(atBest);
                assertThat(unreachable).as("그래프 " + i).isEqualTo(expected);
                assertThat(java.util.Collections.disjoint(ever, unreachable)).as("그래프 " + i + " — 낸 규칙은 한 번도 전문이 아님").isTrue();
                listed += unreachable.size();
            }
        }
        assertThat(listed).as("낸 규칙이 있는 그래프가 섞여 있어야 뜻이 있음").isPositive();
    }

    /** 검사를 거치지 않은 무작위 그래프 — 렌더링은 저장 검사가 막는 모양(닿지 못하는 ON_TRIGGER, 순환)도 견뎌야 합니다. */
    private static ObjectNode randomGraph(JsonNode frame, Random random) {
        List<String> ids = new ArrayList<>(FrameGraph.sentences(frame).keySet());
        ObjectNode graph = bare();
        ((ArrayNode) graph.get("engineSummaries")).addObject().put("engine", "E1")
                .put("summary", "합성 엔진 요약(" + ids.get(random.nextInt(ids.size())) + ")");
        for (String id : ids) {
            if (random.nextInt(4) == 0) {
                continue;                                    // 노드가 없는 규칙 — 기본값(CORE·전체 범위)
            }
            boolean principle = id.startsWith("P");
            String load = principle || random.nextInt(3) > 0 ? "CORE" : "ON_TRIGGER";
            put(graph, id, load, node -> {
                String other = ids.get(random.nextInt(ids.size()));
                node.put("title", random.nextInt(3) == 0 ? "합성 제목(" + other + " 참고)" : "합성 제목");
                if (!principle) {
                    List<String> markets = switch (random.nextInt(4)) {
                        case 0 -> List.of("US");
                        case 1 -> List.of("KR");
                        default -> List.of("KR", "US");
                    };
                    List<String> calls = switch (random.nextInt(4)) {
                        case 0 -> List.of("DECISION");
                        case 1 -> List.of("INTRADAY");
                        default -> List.of("DECISION", "INTRADAY", "REVIEW", "BRIEFING");
                    };
                    scope(node, markets, calls);
                    if ("ON_TRIGGER".equals(load) && random.nextBoolean()) {
                        ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE");
                    }
                }
            });
        }
        List<String> types = List.of("PREMISE", "SUPPORTS", "REFINES", "EXAMPLE", "FALSIFIER", "TENSION");
        for (int i = 0; i < ids.size(); i++) {
            String from = ids.get(random.nextInt(ids.size()));
            String to = ids.get(random.nextInt(ids.size()));
            if (!from.equals(to)) {
                String type = types.get(random.nextInt(types.size()));
                link(graph, from, to, type, "TENSION".equals(type) ? "합성 조정 문장" : null);
            }
        }
        return graph;
    }

    // ------------------------------------------------------------------ 고정본
    @Test
    @DisplayName("지도 모드 고정본 — 합성 프레임·합성 그래프의 한국 결정 호출(지도 · CORE · 펼친 규칙 · 그루터기 · 지침 · 하드 규칙 · 고정 문단), "
            + "실제 계좌 프로필로 만들면 꼬리(하드 규칙 ~ 고정 문단)가 전체 로드의 꼬리와 글자까지 같다")
    void mapGolden() {
        ObjectNode frame = FrameGraphTest.frame();
        frame.put("guidance", "합성 지침 한 줄.\n합성 지침 두 줄.");
        ObjectNode graph = FrameGraphTest.graph();           // E1-R1 CORE, E6-R1 ON_TRIGGER, 긴장 E1-R3 ↔ E6-R2, 구체화 E1-R4 → E1-R3
        put(graph, "E6-R2", "CORE", node -> scope(node, List.of("US"), List.of("DECISION")));
        put(graph, "E1-R4", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        FrameActivation.Rendered r = render(frame, graph, "KR", FrameActivation.CALL_DECISION, 8_000, Set.of("SYNTH_CODE"), Set.of("1_meta"));
        assertThat(r.triggered()).containsExactly("E1-R4");
        assertThat(r.linked()).containsExactly("E6-R1");
        assertThat(r.stubs()).containsExactly("E6-R2");
        assertNoDanglingNumbers(frame, r, "고정본");
        Golden.assertMatches("frame-map-synthetic.txt", r.text());

        for (ClaudeBookProfile profile : PROFILES) {
            for (boolean decisionCall : new boolean[] {true, false}) {
                FrameworkService.Tail tail = FrameworkService.tail(profile, null, decisionCall);
                FrameActivation.Rendered real = FrameActivation.render(new FrameActivation.Input(frame, 7, graph, profile.market().code(),
                        decisionCall ? FrameActivation.CALL_DECISION : FrameActivation.CALL_INTRADAY, tail.hardRules(), tail.fixedRules(),
                        Set.of("1_meta"), Set.of("SYNTH_CODE"), 8_000));
                String full = FrameworkService.render(profile, frame, 7, null, decisionCall);
                assertThat(real.text()).as(profile.code()).endsWith(full.substring(FrameworkService.sharedPrefixLength(full)));
                assertNoDanglingNumbers(frame, real, profile.code());
            }
        }
    }

    // ------------------------------------------------------------------ 설정 읽기
    private static ObjectNode settings(String us, String usBook, String kr, String krBook) {
        ObjectNode body = MAPPER.createObjectNode();
        if (us != null) {
            body.put("frameActivation", us);
        }
        if (usBook != null) {
            body.put("frameActivationBook", usBook);
        }
        ObjectNode korea = body.putObject("kr");
        if (kr != null) {
            korea.put("frameActivation", kr);
        }
        if (krBook != null) {
            korea.put("frameActivationBook", krBook);
        }
        return body;
    }

    @Test
    @DisplayName("스위치 읽기: 시장별로 따로, 없거나 모르는 값은 OFF — ON은 지정한 계좌만 ON이고 같은 시장의 다른 계좌는 SHADOW, 계좌가 NONE이면 모두 SHADOW")
    void modeForProfile() {
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.KR_CLAUDE_FT, null)).isEqualTo(FrameActivation.Mode.OFF);
        assertThat(FrameActivation.modeFor(null, settings("ON", "claude", "ON", "kr_claude"))).isEqualTo(FrameActivation.Mode.OFF);
        ObjectNode off = settings(null, null, "켜기", "kr_claude");
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.KR_CLAUDE_FT, off)).isEqualTo(FrameActivation.Mode.OFF);
        assertThat(FrameActivation.anyMapBook(off)).isFalse();

        ObjectNode shadow = settings("OFF", "claude", "SHADOW", "kr_claude2");
        for (ClaudeBookProfile profile : PROFILES) {
            assertThat(FrameActivation.modeFor(profile, shadow)).as(profile.code())
                    .isEqualTo(Continuity.korea(profile) ? FrameActivation.Mode.SHADOW : FrameActivation.Mode.OFF);
        }
        assertThat(FrameActivation.anyMapBook(shadow)).isFalse();

        ObjectNode on = settings("OFF", "NONE", "ON", "kr_claude2");
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.KR_CLAUDE2_FT, on)).isEqualTo(FrameActivation.Mode.ON);
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.KR_CLAUDE2_CHECKPOINT, on)).isEqualTo(FrameActivation.Mode.ON);
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.KR_CLAUDE_FT, on)).isEqualTo(FrameActivation.Mode.SHADOW);
        assertThat(FrameActivation.modeFor(ClaudeBookProfile.US_CLAUDE2_FT, on)).isEqualTo(FrameActivation.Mode.OFF);
        assertThat(FrameActivation.anyMapBook(on)).isTrue();

        for (ObjectNode none : List.of(settings("ON", "NONE", "ON", null), settings("ON", "kr_claude", "ON", "claude"))) {
            for (ClaudeBookProfile profile : PROFILES) {
                assertThat(FrameActivation.modeFor(profile, none)).as(profile.code()).isEqualTo(FrameActivation.Mode.SHADOW);
            }
            assertThat(FrameActivation.anyMapBook(none)).isFalse();
        }
        assertThat(FrameActivation.anyMapBook(settings("ON", "claude2", "OFF", "kr_claude"))).isTrue();
    }

    @Test
    @DisplayName("펼치기 예산 읽기: 없거나 정수가 아니거나 범위 밖이면 기본값, 0은 0 그대로")
    void budgetSetting() {
        assertThat(FrameActivation.budget(null)).isEqualTo(FrameActivation.DEFAULT_BUDGET);
        ObjectNode body = MAPPER.createObjectNode();
        assertThat(FrameActivation.budget(body)).isEqualTo(FrameActivation.DEFAULT_BUDGET);
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, 0))).isZero();
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, 12_000))).isEqualTo(12_000);
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, -1))).isEqualTo(FrameActivation.DEFAULT_BUDGET);
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, FrameActivation.MAX_BUDGET + 1)))
                .isEqualTo(FrameActivation.DEFAULT_BUDGET);
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, "8000"))).isEqualTo(FrameActivation.DEFAULT_BUDGET);
        assertThat(FrameActivation.budget(body.put(FrameActivation.BUDGET_KEY, 8_000.5))).isEqualTo(FrameActivation.DEFAULT_BUDGET);
    }

    // ------------------------------------------------------------------ 결정 행의 기록
    @Test
    @DisplayName("결정 행의 기록(frame_activation): 고른 결과가 있으면 call·triggers·cut·stubs·missing·renderedHash·tokensEst, 실패하면 FULL과 사유만")
    void activationRecord() {
        ObjectNode graph = bare();
        put(graph, "E6-R1", "ON_TRIGGER", node -> ((ArrayNode) node.get("requires")).add("99_absent"));
        put(graph, "E1-R4", "ON_TRIGGER", node -> ((ArrayNode) node.get("appliesWhen")).add("SYNTH_CODE"));
        FrameActivation.Rendered r = render(FrameGraphTest.frame(), graph, "KR", FrameActivation.CALL_INTRADAY, cost("E1-R4", "합성 규칙 라."),
                Set.of("SYNTH_CODE"), Set.of("1_meta"));
        ObjectNode shadow = FrameActivation.activation(MAPPER, new FrameActivation.Use(FrameActivation.MODE_SHADOW, 3, r, null), null);
        assertThat(shadow.propertyNames()).containsExactly("mode", "call", "triggers", "cut", "stubs", "missing", "unknownRefs",
                "renderedHash", "tokensEst");
        assertThat(shadow.toString()).isEqualTo("{\"mode\":\"SHADOW\",\"call\":\"INTRADAY\",\"triggers\":[\"SYNTH_CODE\"],\"cut\":[\"E6-R1\"],"
                + "\"stubs\":[\"E6-R1\"],\"missing\":[],\"unknownRefs\":[],\"renderedHash\":\"" + r.hash() + "\",\"tokensEst\":" + r.tokensEst()
                + "}");

        FrameActivation.Rendered wide = render(FrameGraphTest.frame(), graph, "KR", FrameActivation.CALL_DECISION, 8_000, Set.of(),
                Set.of("1_meta"));
        FrameRefs.Cited cited = new FrameRefs.Cited(List.of(), List.of("E9-R9"), 2);
        ObjectNode map = FrameActivation.activation(MAPPER, new FrameActivation.Use(FrameActivation.MODE_MAP, 3, wide, null), cited);
        assertThat(map.get("mode").asString()).isEqualTo("MAP");
        assertThat(map.get("missing").toString()).isEqualTo("[{\"node\":\"E6-R1\",\"requires\":[\"99_absent\"]}]");
        assertThat(map.get("unknownRefs").toString()).isEqualTo("[\"E9-R9\"]");
        assertThat(map.get("droppedRefs").asInt()).isEqualTo(2);

        ObjectNode failed = FrameActivation.activation(MAPPER, new FrameActivation.Use(FrameRefs.MODE_FULL, null, null, "IllegalStateException"),
                null);
        assertThat(failed.toString()).isEqualTo("{\"mode\":\"FULL\",\"unknownRefs\":[],\"failed\":\"IllegalStateException\"}");
    }
}
