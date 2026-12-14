package com.macrodash.feature.paper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/** 프레임 그래프 문서의 순수 계산(ADR 0057) — 형식·교차 검사, 문장 안 참조, 지도, 해시, 지워진 노드 빼기. 글은 모두 합성입니다. */
class FrameGraphTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> CODES = Set.of("SYNTH_CODE");

    /** 합성 프레임 본문 — 원칙 P1·P2, E1에 규칙 넷, E6에 규칙 둘. E1-R2는 E1-R1과 E6-R1~R2를, P2는 E1-R1을 번호로 적습니다. */
    static ObjectNode frame() {
        ObjectNode body = MAPPER.createObjectNode();
        body.put("schemaVersion", 1);
        body.put("title", "합성 프레임");
        ArrayNode principles = body.putArray("principles");
        principles.addObject().put("id", "P1").put("text", "합성 원칙 하나.");
        principles.addObject().put("id", "P2").put("text", "합성 원칙 둘(E1-R1의 상위 원칙).");
        ArrayNode engines = body.putArray("engines");
        for (int i = 1; i <= 8; i++) {
            ObjectNode engine = engines.addObject();
            engine.put("id", "E" + i).put("name", "합성 엔진 " + i);
            ArrayNode rules = engine.putArray("rules");
            if (i == 1) {
                rules.addObject().put("id", "E1-R1").put("text", "합성 규칙 가.");
                rules.addObject().put("id", "E1-R2").put("text", "합성 규칙 나(E1-R1 보강, E6-R1~E6-R2와 같이 읽음, E9-R9·E1-R99는 없는 번호).");
                rules.addObject().put("id", "E1-R3").put("text", "합성 규칙 다.");
                rules.addObject().put("id", "E1-R4").put("text", "합성 규칙 라.");
            }
            if (i == 6) {
                rules.addObject().put("id", "E6-R1").put("text", "합성 규칙 마.");
                rules.addObject().put("id", "E6-R2").put("text", "합성 규칙 바(E1-R2 자신을 가리키는 E6-R2는 세지 않음).");
            }
        }
        body.put("guidance", "");
        return body;
    }

    /** 통과하는 합성 그래프 — 주제 둘, 노드 셋, 링크 둘. */
    static ObjectNode graph() {
        ObjectNode g = FrameGraph.empty(MAPPER, 7);
        ((ArrayNode) g.get("engineSummaries")).addObject().put("engine", "E1").put("summary", "합성 엔진 요약");
        ArrayNode topics = (ArrayNode) g.get("topics");
        topics.addObject().put("id", "E1-T1").put("name", "합성 주제 가").put("summary", "합성 주제 요약 가");
        topics.addObject().put("id", "E6-T1").put("name", "합성 주제 나").put("summary", "합성 주제 요약 나");
        ArrayNode nodes = (ArrayNode) g.get("nodes");
        nodes.add(node("E1-R1", "E1-T1", "CORE"));
        nodes.add(node("E6-R1", "E6-T1", "ON_TRIGGER"));
        ObjectNode principle = node("P1", null, "CORE");
        nodes.add(principle);
        ArrayNode links = (ArrayNode) g.get("links");
        links.addObject().put("from", "E1-R3").put("to", "E6-R2").put("type", "TENSION").put("note", "합성 조정 문장");
        links.addObject().put("from", "E1-R4").put("to", "E1-R3").put("type", "REFINES").putNull("note");
        return g;
    }

    static ObjectNode node(String id, String topic, String load) {
        ObjectNode n = MAPPER.createObjectNode();
        n.put("id", id).put("title", "합성 제목 " + id);
        if (topic == null) {
            n.putNull("topic");
        } else {
            n.put("topic", topic);
        }
        n.put("load", load);
        ObjectNode scope = n.putObject("scope");
        scope.putArray("markets").add("KR").add("US");
        scope.putArray("calls").add("DECISION").add("INTRADAY").add("REVIEW").add("BRIEFING");
        n.putArray("appliesWhen");
        n.putArray("requires");
        n.putArray("sources");
        return n;
    }

    private static List<String> errors(Consumer<ObjectNode> change) {
        ObjectNode g = graph();
        change.accept(g);
        return FrameGraph.check(MAPPER, g, frame(), 7, CODES).errors();
    }

    private static ObjectNode nodeAt(ObjectNode g, int i) {
        return (ObjectNode) g.get("nodes").get(i);
    }

    private static ObjectNode linkAt(ObjectNode g, int i) {
        return (ObjectNode) g.get("links").get(i);
    }

    @Test
    @DisplayName("빈 문서와 합성 문서는 통과하고, 다시 쓴 문서는 키 순서·선택 순서가 고정되며 baseVersion은 검사한 프레임 판으로 적힌다")
    void validDocumentsPassAndAreNormalized() {
        assertThat(FrameGraph.check(MAPPER, FrameGraph.empty(MAPPER, 0), frame(), 7, CODES).errors()).isEmpty();
        ObjectNode given = graph();
        given.put("baseVersion", 3);
        FrameGraph.Checked checked = FrameGraph.check(MAPPER, given, frame(), 7, CODES);

        assertThat(checked.errors()).isEmpty();
        assertThat(checked.body().get("baseVersion").asInt()).isEqualTo(7);
        assertThat(new ArrayList<>(checked.body().propertyNames()))
                .containsExactly("schemaVersion", "baseVersion", "engineSummaries", "topics", "nodes", "links");
        assertThat(checked.body().get("nodes").get(0).get("scope").get("markets").toString()).isEqualTo("[\"US\",\"KR\"]");
        assertThat(FrameGraph.check(MAPPER, checked.body(), frame(), 7, CODES).body()).isEqualTo(checked.body());
    }

    @Test
    @DisplayName("형식 위반은 사유와 함께 거절 — 모르는 키, 번호 모양, 길이, 종류, 원칙의 주제·ON_TRIGGER, 빈 범위, 긴장 링크의 빈 조정 문장")
    void formatViolationsAreRejected() {
        assertThat(errors(g -> g.put("extra", 1))).anyMatch(e -> e.contains("모르는 키"));
        assertThat(errors(g -> g.put("schemaVersion", 2))).anyMatch(e -> e.startsWith("schemaVersion"));
        assertThat(errors(g -> nodeAt(g, 0).put("kind", "CAUSAL"))).anyMatch(e -> e.contains("모르는 키"));
        assertThat(errors(g -> nodeAt(g, 0).put("id", "E9-R1"))).anyMatch(e -> e.contains("형식이어야"));
        assertThat(errors(g -> nodeAt(g, 0).put("title", ""))).anyMatch(e -> e.contains("title"));
        assertThat(errors(g -> nodeAt(g, 0).put("title", "가".repeat(201)))).anyMatch(e -> e.contains("1~200자"));
        assertThat(errors(g -> nodeAt(g, 0).put("load", "DORMANT"))).anyMatch(e -> e.contains("CORE·ON_TRIGGER"));
        assertThat(errors(g -> nodeAt(g, 2).put("load", "ON_TRIGGER"))).anyMatch(e -> e.contains("원칙은 늘 CORE"));
        assertThat(errors(g -> nodeAt(g, 2).put("topic", "E1-T1"))).anyMatch(e -> e.contains("원칙은 주제를 갖지"));
        assertThat(errors(g -> ((ObjectNode) nodeAt(g, 0).get("scope")).putArray("calls"))).anyMatch(e -> e.contains("하나 이상"));
        assertThat(errors(g -> ((ObjectNode) nodeAt(g, 0).get("scope")).putArray("markets").add("JP"))).anyMatch(e -> e.contains("US·KR"));
        assertThat(errors(g -> nodeAt(g, 0).putArray("requires").add("fundamentals"))).anyMatch(e -> e.contains("requires"));
        assertThat(errors(g -> nodeAt(g, 0).putArray("sources").addObject().put("noteId", 0).putNull("ref"))).anyMatch(e -> e.contains("noteId"));
        assertThat(errors(g -> linkAt(g, 0).putNull("note"))).anyMatch(e -> e.contains("조정 문장"));
        assertThat(errors(g -> linkAt(g, 0).put("note", "  "))).anyMatch(e -> e.contains("조정 문장"));
        assertThat(errors(g -> linkAt(g, 1).put("type", "REF"))).anyMatch(e -> e.contains("가운데 하나"));
        assertThat(errors(g -> ((ObjectNode) g.get("topics").get(0)).put("summary", "가".repeat(301)))).anyMatch(e -> e.contains("1~300자"));
        assertThat(FrameGraph.check(MAPPER, null, frame(), 7, CODES).errors()).isNotEmpty();
    }

    @Test
    @DisplayName("교차 규칙: 없는 번호, 겹친 번호, 다른 엔진의 주제, 없는 주제, 모르는 조건 코드, 겹친 링크, 자기 자신 링크, 전제·구체화의 순환")
    void crossRulesAreRejected() {
        assertThat(errors(g -> nodeAt(g, 0).put("id", "E1-R99"))).anyMatch(e -> e.contains("지금 프레임 판에 없는 번호"));
        assertThat(errors(g -> linkAt(g, 1).put("to", "E2-R1"))).anyMatch(e -> e.contains("없는 번호"));
        assertThat(errors(g -> nodeAt(g, 1).put("id", "E1-R1"))).anyMatch(e -> e.contains("두 번"));
        assertThat(errors(g -> nodeAt(g, 0).put("topic", "E6-T1"))).anyMatch(e -> e.contains("자기 엔진"));
        assertThat(errors(g -> nodeAt(g, 0).put("topic", "E1-T9"))).anyMatch(e -> e.contains("topics에 없습니다"));
        assertThat(errors(g -> nodeAt(g, 0).putArray("appliesWhen").add("UNKNOWN_CODE"))).anyMatch(e -> e.contains("모르는 조건 코드"));
        assertThat(errors(g -> nodeAt(g, 0).putArray("appliesWhen").add("SYNTH_CODE"))).isEmpty();
        assertThat(errors(g -> ((ArrayNode) g.get("links")).add(linkAt(g, 1).deepCopy()))).anyMatch(e -> e.contains("같은 링크"));
        assertThat(errors(g -> linkAt(g, 1).put("to", "E1-R4"))).anyMatch(e -> e.contains("자기 자신"));
        assertThat(errors(g -> ((ArrayNode) g.get("links")).addObject().put("from", "E1-R3").put("to", "E1-R4").put("type", "REFINES")
                .putNull("note"))).anyMatch(e -> e.contains("REFINES 링크가 순환"));
        assertThat(errors(g -> {
            ((ArrayNode) g.get("links")).addObject().put("from", "E1-R1").put("to", "E1-R2").put("type", "PREMISE").putNull("note");
            ((ArrayNode) g.get("links")).addObject().put("from", "E1-R2").put("to", "E1-R1").put("type", "PREMISE").putNull("note");
        })).anyMatch(e -> e.contains("PREMISE 링크가 순환"));
        // 순환은 종류마다 따로 봅니다 — 구체화(E1-R4 → E1-R3)와 반대 방향의 전제(E1-R3 → E1-R4)는 함께 있을 수 있습니다.
        assertThat(errors(g -> ((ArrayNode) g.get("links")).addObject().put("from", "E1-R3").put("to", "E1-R4").put("type", "PREMISE")
                .putNull("note"))).isEmpty();
    }

    @Test
    @DisplayName("닿지 못하는 ON_TRIGGER 노드는 만들 수 없다 — 조건이 있거나, 따라가는 링크(긴장은 양쪽)나 문장 안 참조가 들어오면 된다")
    void onTriggerNodesMustBeReachable() {
        // E6-R1은 E1-R2의 문장이 번호로 적어(범위 E6-R1~E6-R2) 닿습니다 — 합성 그래프가 통과하는 까닭.
        assertThat(errors(g -> { })).isEmpty();
        // E1-R4는 어디서도 가리키지 않고 조건도 없습니다(나가는 REFINES 링크만 있음).
        assertThat(errors(g -> ((ArrayNode) g.get("nodes")).add(node("E1-R4", "E1-T1", "ON_TRIGGER"))))
                .anyMatch(e -> e.contains("E1-R4는 ON_TRIGGER인데"));
        assertThat(errors(g -> ((ArrayNode) g.get("nodes")).add(((ObjectNode) node("E1-R4", "E1-T1", "ON_TRIGGER"))
                .set("appliesWhen", MAPPER.createArrayNode().add("SYNTH_CODE"))))).isEmpty();
        // E1-R3은 REFINES가 들어오고, 긴장 링크의 from 쪽이기도 합니다.
        assertThat(errors(g -> ((ArrayNode) g.get("nodes")).add(node("E1-R3", "E1-T1", "ON_TRIGGER")))).isEmpty();
        // SUPPORTS·EXAMPLE은 따라가지 않습니다.
        assertThat(errors(g -> {
            ((ArrayNode) g.get("nodes")).add(node("E1-R4", "E1-T1", "ON_TRIGGER"));
            ((ArrayNode) g.get("links")).addObject().put("from", "E1-R1").put("to", "E1-R4").put("type", "SUPPORTS").putNull("note");
        })).anyMatch(e -> e.contains("E1-R4는 ON_TRIGGER인데"));
    }

    @Test
    @DisplayName("문장 안 참조: 본문에 있는 번호만, 자기 자신은 빼고, 범위 표기는 사이 번호까지 — 본문 순서로")
    void textRefsComeFromTheSentences() {
        List<FrameGraph.TextRef> refs = FrameGraph.textRefs(frame());

        assertThat(refs).containsExactly(new FrameGraph.TextRef("P2", "E1-R1"), new FrameGraph.TextRef("E1-R2", "E1-R1"),
                new FrameGraph.TextRef("E1-R2", "E6-R1"), new FrameGraph.TextRef("E1-R2", "E6-R2"),
                new FrameGraph.TextRef("E6-R2", "E1-R2"));
    }

    @Test
    @DisplayName("지도: 엔진 번호 순으로 요약과 주제를 적고(주제의 규칙 수 포함), 요약도 주제도 없는 엔진은 빼며, 빈 그래프의 지도는 빈 글")
    void mapRendersSummariesAndTopics() {
        assertThat(FrameGraph.renderMap(FrameGraph.empty(MAPPER, 7), frame())).isEmpty();
        assertThat(FrameGraph.renderMap(graph(), frame())).isEqualTo("""
                ### E1. 합성 엔진 1 — 합성 엔진 요약
                - [E1-T1] 합성 주제 가(규칙 1개): 합성 주제 요약 가
                ### E6. 합성 엔진 6
                - [E6-T1] 합성 주제 나(규칙 1개): 합성 주제 요약 나""");
    }

    @Test
    @DisplayName("해시는 키 순서와 무관하고 내용이 바뀌면 달라진다")
    void hashIgnoresKeyOrder() throws Exception {
        JsonNode a = MAPPER.readTree("{\"b\":[1,{\"y\":\"가\",\"x\":null}],\"a\":\"글\"}");
        JsonNode b = MAPPER.readTree("{\"a\":\"글\",\"b\":[1,{\"x\":null,\"y\":\"가\"}]}");
        JsonNode c = MAPPER.readTree("{\"a\":\"글\",\"b\":[1,{\"x\":null,\"y\":\"나\"}]}");

        assertThat(FrameGraph.hash(a)).isEqualTo(FrameGraph.hash(b)).hasSize(64).isNotEqualTo(FrameGraph.hash(c));
    }

    @Test
    @DisplayName("프레임에서 지워진 노드와 그 노드에 닿은 링크만 빼고 baseVersion을 새 판으로 — 뺄 것이 없으면 null")
    void prunedDropsMissingNodesAndTheirLinks() {
        assertThat(FrameGraph.pruned(graph(), frame(), 8)).isNull();
        ObjectNode shrunk = frame();
        ((ArrayNode) shrunk.get("engines").get(5).get("rules")).remove(1);        // E6-R2를 지운 판

        ObjectNode pruned = FrameGraph.pruned(graph(), shrunk, 8);

        assertThat(pruned.get("baseVersion").asInt()).isEqualTo(8);
        assertThat(pruned.get("nodes")).hasSize(3);
        assertThat(pruned.get("links")).hasSize(1);
        assertThat(pruned.get("links").get(0).get("type").asString()).isEqualTo("REFINES");
        assertThat(pruned.get("topics")).hasSize(2);
        assertThat(FrameGraph.check(MAPPER, pruned, shrunk, 8, CODES).errors()).isEmpty();
    }

    @Test
    @DisplayName("노드 없는 번호: 본문에는 있는데 그래프에 노드가 없는 원칙·규칙을 본문 순서로 — 빈 문서면 전부, 다 있으면 빈 목록, 링크만 닿은 번호도 노드가 없으면 센다")
    void unmappedListsFrameIdsWithoutANode() {
        // 합성 그래프의 노드는 E1-R1·E6-R1·P1 셋 — E1-R3·E1-R4·E6-R2는 링크의 끝이지만 노드가 없습니다.
        assertThat(FrameGraph.unmapped(graph(), frame())).containsExactly("P2", "E1-R2", "E1-R3", "E1-R4", "E6-R2");
        assertThat(FrameGraph.unmapped(FrameGraph.empty(MAPPER, 7), frame()))
                .containsExactly("P1", "P2", "E1-R1", "E1-R2", "E1-R3", "E1-R4", "E6-R1", "E6-R2");
        assertThat(FrameGraph.unmapped(null, frame())).hasSize(8);

        ObjectNode full = graph();
        ArrayNode nodes = (ArrayNode) full.get("nodes");
        for (String id : List.of("P2", "E1-R2", "E1-R3", "E1-R4", "E6-R2")) {
            nodes.add(node(id, null, "CORE"));
        }
        assertThat(FrameGraph.unmapped(full, frame())).isEmpty();

        // 프레임 판이 올라 규칙이 하나 더해지면 그 번호만 남습니다(그래프는 그대로).
        ObjectNode grown = frame();
        ((ArrayNode) grown.get("engines").get(5).get("rules")).addObject().put("id", "E6-R3").put("text", "합성 규칙 사.");
        assertThat(FrameGraph.unmapped(full, grown)).containsExactly("E6-R3");
    }

    @Test
    @DisplayName("형식 파일(frame-graph.schema.json)과 코드의 상수가 같다 — 키 목록·고르는 값·상한·번호 모양")
    void schemaFileMatchesTheCode() throws Exception {
        JsonNode schema;
        try (InputStream in = getClass().getResourceAsStream("/paper/frame-graph.schema.json")) {
            schema = MAPPER.readTree(in);
        }
        JsonNode defs = schema.get("$defs");
        assertThat(names(schema.get("required"))).isEqualTo(FrameGraph.TOP_KEYS);
        assertThat(names(defs.get("node").get("required"))).isEqualTo(FrameGraph.NODE_KEYS);
        assertThat(new HashSet<>(defs.get("node").get("properties").propertyNames())).isEqualTo(FrameGraph.NODE_KEYS);
        assertThat(names(defs.get("link").get("required"))).isEqualTo(FrameGraph.LINK_KEYS);
        assertThat(names(defs.get("topic").get("required"))).isEqualTo(FrameGraph.TOPIC_KEYS);
        assertThat(names(defs.get("engineSummary").get("required"))).isEqualTo(FrameGraph.ENGINE_SUMMARY_KEYS);
        JsonNode node = defs.get("node").get("properties");
        assertThat(names(node.get("load").get("enum"))).isEqualTo(Set.copyOf(FrameGraph.LOADS));
        assertThat(names(node.get("scope").get("properties").get("markets").get("items").get("enum"))).isEqualTo(Set.copyOf(FrameGraph.MARKETS));
        assertThat(names(node.get("scope").get("properties").get("calls").get("items").get("enum"))).isEqualTo(Set.copyOf(FrameGraph.CALLS));
        assertThat(names(defs.get("link").get("properties").get("type").get("enum"))).isEqualTo(Set.copyOf(FrameGraph.LINK_TYPES));
        assertThat(schema.get("properties").get("schemaVersion").get("const").asInt()).isEqualTo(FrameGraph.SCHEMA_VERSION);
        assertThat(schema.get("properties").get("topics").get("maxItems").asInt()).isEqualTo(FrameGraph.MAX_TOPICS);
        assertThat(schema.get("properties").get("nodes").get("maxItems").asInt()).isEqualTo(FrameGraph.MAX_NODES);
        assertThat(schema.get("properties").get("links").get("maxItems").asInt()).isEqualTo(FrameGraph.MAX_LINKS);
        assertThat(defs.get("nodeId").get("pattern").asString()).isEqualTo("^(" + FrameGraph.NODE_ID.pattern() + ")$");
        assertThat(defs.get("topicId").get("pattern").asString()).isEqualTo("^" + FrameGraph.TOPIC_ID.pattern() + "$");
        assertThat(node.get("appliesWhen").get("items").get("pattern").asString()).isEqualTo("^" + FrameGraph.CONDITION.pattern() + "$");
        assertThat(node.get("requires").get("items").get("pattern").asString()).isEqualTo("^" + FrameGraph.SECTION.pattern() + "$");
    }

    private static Set<String> names(JsonNode array) {
        Set<String> out = new HashSet<>();
        array.forEach(item -> out.add(item.asString()));
        return out;
    }
}
