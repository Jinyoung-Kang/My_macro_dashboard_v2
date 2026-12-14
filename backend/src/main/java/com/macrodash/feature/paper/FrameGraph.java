package com.macrodash.feature.paper;

import com.macrodash.support.Json;
import com.macrodash.support.Params;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 프레임 그래프 문서(ADR 0057 — {@code paper_frame_graph_revs.body})의 순수 계산: 형식·교차 검사, 문장 안 참조 뽑기, 지도 렌더링, 해시.
 * DB·설정·시계를 모릅니다(같은 입력이면 같은 결과).
 *
 * <p>그래프 문서는 프레임 본문(원칙·규칙의 문장) 옆에 붙는 분류·조건·링크·주제 요약입니다. 본문을 바꾸지 않고, 펼치기를 켜기 전에는 어떤
 * 호출의 입력에도 닿지 않습니다. 형식은 {@code frame-graph.schema.json}(시험 자원)과 같은 규칙이고, JSON 형식으로 못 막는 교차 규칙
 * (명세 §3-3)을 여기서 봅니다. 문서에 없는 노드는 기본값으로 읽습니다(늘 전문, 두 시장·모든 호출, 링크 없음) — 빈 문서면 지금과 같습니다.
 */
final class FrameGraph {

    private FrameGraph() {
    }

    static final int SCHEMA_VERSION = 1;
    static final String CORE = "CORE";
    static final String ON_TRIGGER = "ON_TRIGGER";
    static final String TENSION = "TENSION";
    static final List<String> LOADS = List.of(CORE, ON_TRIGGER);
    static final List<String> MARKETS = List.of("US", "KR");
    static final List<String> CALLS = List.of("DECISION", "INTRADAY", "REVIEW", "BRIEFING");
    static final List<String> LINK_TYPES = List.of("PREMISE", "SUPPORTS", "REFINES", "EXAMPLE", "FALSIFIER", TENSION);
    /** 펼칠 때 따라가는 링크 종류(명세 §3-2). */
    static final Set<String> FOLLOWED = Set.of("PREMISE", "FALSIFIER", TENSION, "REFINES");
    /** 순환하면 안 되는 링크 종류. */
    private static final List<String> ACYCLIC = List.of("PREMISE", "REFINES");

    static final int MAX_TOPICS = 400;
    static final int MAX_NODES = 2700;
    static final int MAX_LINKS = 10_000;

    static final Pattern NODE_ID = Pattern.compile("P[1-9][0-9]{0,2}|E[1-8]-R[1-9][0-9]{0,2}");
    static final Pattern TOPIC_ID = Pattern.compile("E[1-8]-T[1-9][0-9]{0,2}");
    private static final Pattern ENGINE_ID = Pattern.compile("E[1-8]");
    static final Pattern CONDITION = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");
    static final Pattern SECTION = Pattern.compile("[0-9]{1,2}[a-z]?_[a-zA-Z0-9_]{1,40}");
    /** 문장 안의 번호 참조. 범위({@code E3-R17~E3-R23}·{@code E3-R17~R23})는 사이 번호까지 풉니다. */
    private static final Pattern RANGE = Pattern.compile("(E[1-8])-R(\\d{1,3})\\s*~\\s*(?:E[1-8]-)?R(\\d{1,3})");
    private static final Pattern MENTION = Pattern.compile("E[1-8]-R\\d{1,3}|P\\d{1,3}");

    static final Set<String> TOP_KEYS = Set.of("schemaVersion", "baseVersion", "engineSummaries", "topics", "nodes", "links");
    static final Set<String> ENGINE_SUMMARY_KEYS = Set.of("engine", "summary");
    static final Set<String> TOPIC_KEYS = Set.of("id", "name", "summary");
    static final Set<String> NODE_KEYS = Set.of("id", "title", "topic", "load", "scope", "appliesWhen", "requires", "sources");
    static final Set<String> SCOPE_KEYS = Set.of("markets", "calls");
    static final Set<String> SOURCE_KEYS = Set.of("noteId", "ref");
    static final Set<String> LINK_KEYS = Set.of("from", "to", "type", "note");

    /** 검사 결과 — 키 순서를 고정해 다시 쓴 문서와 사유(비었으면 통과). */
    record Checked(ObjectNode body, List<String> errors) {
    }

    /** 문장 안 참조 한 쌍 — {@code from}의 문장이 {@code to}의 번호를 적었습니다. */
    record TextRef(String from, String to) {
    }

    /** 빈 문서 — 모든 노드가 기본값(지금과 같은 동작). */
    static ObjectNode empty(ObjectMapper mapper, int baseVersion) {
        ObjectNode out = mapper.createObjectNode();
        out.put("schemaVersion", SCHEMA_VERSION);
        out.put("baseVersion", baseVersion);
        out.putArray("engineSummaries");
        out.putArray("topics");
        out.putArray("nodes");
        out.putArray("links");
        return out;
    }

    /** 프레임 본문의 노드 번호 → 문장(원칙 먼저, 엔진·규칙 순). */
    static Map<String, String> sentences(JsonNode frameBody) {
        Map<String, String> out = new LinkedHashMap<>();
        for (JsonNode p : Json.array(frameBody, "principles")) {
            put(out, p);
        }
        for (JsonNode engine : Json.array(frameBody, "engines")) {
            for (JsonNode rule : Json.array(engine, "rules")) {
                put(out, rule);
            }
        }
        return out;
    }

    private static void put(Map<String, String> out, JsonNode node) {
        String id = Json.asText(node, "id");
        if (id != null) {
            String text = Json.asText(node, "text");
            out.put(id, text == null ? "" : text);
        }
    }

    /**
     * 문장 안 참조 — 원칙·규칙의 문장이 적은 다른 노드의 번호(본문에 있는 번호만, 자기 자신 제외, 쌍마다 한 번). 그래프 문서에 저장하지 않고
     * 본문에서 그때그때 뽑습니다(같은 본문 판이면 같은 결과). 순서는 본문의 노드 순, 그 안에서는 번호 글자순입니다.
     */
    static List<TextRef> textRefs(JsonNode frameBody) {
        Map<String, String> sentences = sentences(frameBody);
        List<TextRef> out = new ArrayList<>();
        for (Map.Entry<String, String> e : sentences.entrySet()) {
            for (String target : mentions(e.getValue())) {
                if (!target.equals(e.getKey()) && sentences.containsKey(target)) {
                    out.add(new TextRef(e.getKey(), target));
                }
            }
        }
        return out;
    }

    /**
     * 글에 적힌 번호(글자순, 겹치지 않게) — 범위 표기는 사이 번호까지 풉니다. 본문에 있는 번호인지는 가리지 않습니다(부른 쪽이 거름).
     * 문장 안 참조({@link #textRefs})와 지도 모드의 빈 번호 검사({@link FrameActivation})가 같은 규칙으로 읽습니다.
     */
    static Set<String> mentions(String text) {
        Set<String> found = new java.util.TreeSet<>();
        if (text == null || text.isEmpty()) {
            return found;
        }
        Matcher range = RANGE.matcher(text);
        while (range.find()) {
            int from = Integer.parseInt(range.group(2));
            int to = Integer.parseInt(range.group(3));
            for (int n = from; n <= to && n - from <= 999; n++) {
                found.add(range.group(1) + "-R" + n);
            }
        }
        Matcher mention = MENTION.matcher(text);
        while (mention.find()) {
            found.add(mention.group());
        }
        return found;
    }

    /**
     * 문서를 검사하고 키 순서를 고정해 다시 씁니다. {@code baseVersion}은 받은 값 대신 {@code frameVersion}(검사한 판)으로 적습니다.
     *
     * @param frameBody      지금 프레임 판의 본문(노드 번호의 기준)
     * @param conditionCodes 코드가 아는 조건 코드({@code appliesWhen}에 쓸 수 있는 값)
     */
    static Checked check(ObjectMapper mapper, JsonNode graph, JsonNode frameBody, int frameVersion, Set<String> conditionCodes) {
        List<String> errors = new ArrayList<>();
        ObjectNode out = empty(mapper, frameVersion);
        if (graph == null || !graph.isObject()) {
            errors.add("body: 그래프 문서(객체)가 없습니다");
            return new Checked(out, errors);
        }
        unknownKeys(graph, TOP_KEYS, "body", errors);
        JsonNode version = graph.get("schemaVersion");
        if (version == null || !version.isIntegralNumber() || version.asInt() != SCHEMA_VERSION) {
            errors.add("schemaVersion: " + SCHEMA_VERSION + "이어야 합니다");
        }
        Map<String, String> sentences = sentences(frameBody);

        // 엔진 요약
        Set<String> engines = new HashSet<>();
        for (JsonNode item : list(graph, "engineSummaries", 8, errors)) {
            String path = "engineSummaries[" + engines.size() + "]";
            if (!object(item, ENGINE_SUMMARY_KEYS, path, errors)) {
                continue;
            }
            String engine = text(item, "engine", path, 1, 2, errors);
            if (!ENGINE_ID.matcher(engine).matches()) {
                errors.add(path + ".engine: E1~E8이어야 합니다 — " + Params.echo(engine));
            } else if (!engines.add(engine)) {
                errors.add(path + ".engine: " + engine + "가 두 번 있습니다");
            }
            ObjectNode row = ((ArrayNode) out.get("engineSummaries")).addObject();
            row.put("engine", engine);
            row.put("summary", text(item, "summary", path, 1, 1000, errors));
        }

        // 주제
        Set<String> topics = new HashSet<>();
        int index = 0;
        for (JsonNode item : list(graph, "topics", MAX_TOPICS, errors)) {
            String path = "topics[" + index++ + "]";
            if (!object(item, TOPIC_KEYS, path, errors)) {
                continue;
            }
            String id = text(item, "id", path, 1, 12, errors);
            if (!TOPIC_ID.matcher(id).matches()) {
                errors.add(path + ".id: E{엔진}-T{번호} 형식이어야 합니다 — " + Params.echo(id));
            } else if (!topics.add(id)) {
                errors.add(path + ".id: " + id + "가 두 번 있습니다(id는 유일)");
            }
            ObjectNode row = ((ArrayNode) out.get("topics")).addObject();
            row.put("id", id);
            row.put("name", text(item, "name", path, 1, 100, errors));
            row.put("summary", text(item, "summary", path, 1, 300, errors));
        }

        // 노드
        Map<String, String> loads = new HashMap<>();
        Map<String, Boolean> triggered = new HashMap<>();
        index = 0;
        for (JsonNode item : list(graph, "nodes", MAX_NODES, errors)) {
            String path = "nodes[" + index++ + "]";
            if (!object(item, NODE_KEYS, path, errors)) {
                continue;
            }
            String id = text(item, "id", path, 1, 12, errors);
            boolean known = nodeId(id, path + ".id", sentences, errors);
            if (known && loads.containsKey(id)) {
                errors.add(path + ".id: " + id + "가 두 번 있습니다(id는 유일)");
            }
            boolean principle = id.startsWith("P");
            ObjectNode row = ((ArrayNode) out.get("nodes")).addObject();
            row.put("id", id);
            row.put("title", text(item, "title", path, 1, 200, errors));

            JsonNode topic = item.get("topic");
            if (topic == null || topic.isNull()) {
                row.putNull("topic");
            } else if (!topic.isString() || !TOPIC_ID.matcher(topic.asString()).matches()) {
                errors.add(path + ".topic: E{엔진}-T{번호} 형식이거나 null이어야 합니다");
                row.putNull("topic");
            } else {
                String t = topic.asString();
                if (principle) {
                    errors.add(path + ".topic: 원칙은 주제를 갖지 않습니다(null)");
                } else if (!topics.contains(t)) {
                    errors.add(path + ".topic: 주제 " + t + "가 topics에 없습니다");
                } else if (known && !t.startsWith(id.substring(0, 2) + "-")) {
                    errors.add(path + ".topic: " + id + "의 주제는 자기 엔진(" + id.substring(0, 2) + ")의 주제여야 합니다 — " + t);
                }
                row.put("topic", t);
            }

            String load = text(item, "load", path, 1, 20, errors);
            if (!LOADS.contains(load)) {
                errors.add(path + ".load: CORE·ON_TRIGGER 가운데 하나여야 합니다 — " + Params.echo(load));
            } else if (principle && !CORE.equals(load)) {
                errors.add(path + ".load: 원칙은 늘 CORE입니다");
            }
            row.put("load", load);

            ObjectNode scope = row.putObject("scope");
            JsonNode given = item.get("scope");
            if (given == null || !object(given, SCOPE_KEYS, path + ".scope", errors)) {
                if (given == null) {
                    errors.add(path + ".scope: 범위(markets·calls)가 없습니다");
                }
                scope.putArray("markets");
                scope.putArray("calls");
            } else {
                choices(given, "markets", MARKETS, path + ".scope", scope, errors);
                choices(given, "calls", CALLS, path + ".scope", scope, errors);
            }

            ArrayNode applies = row.putArray("appliesWhen");
            for (String code : strings(item, "appliesWhen", 8, CONDITION, path, errors)) {
                if (!conditionCodes.contains(code)) {
                    errors.add(path + ".appliesWhen: 모르는 조건 코드 " + Params.echo(code));
                }
                applies.add(code);
            }
            ArrayNode requires = row.putArray("requires");
            strings(item, "requires", 8, SECTION, path, errors).forEach(requires::add);

            ArrayNode sources = row.putArray("sources");
            int s = 0;
            for (JsonNode source : list(item, "sources", 20, path, errors)) {
                String at = path + ".sources[" + s++ + "]";
                if (!object(source, SOURCE_KEYS, at, errors)) {
                    continue;
                }
                JsonNode note = source.get("noteId");
                if (note == null || !note.isIntegralNumber() || !note.canConvertToLong() || note.asLong() < 1) {
                    errors.add(at + ".noteId: 메모 번호(1 이상의 정수)여야 합니다");
                    continue;
                }
                ObjectNode one = sources.addObject();
                one.put("noteId", note.asLong());
                JsonNode ref = source.get("ref");
                if (ref == null || ref.isNull()) {
                    one.putNull("ref");
                } else if (!ref.isString() || length(ref.asString()) > 200) {
                    errors.add(at + ".ref: 200자 이내의 글이거나 null이어야 합니다");
                    one.putNull("ref");
                } else {
                    one.put("ref", ref.asString());
                }
            }
            if (known) {
                loads.put(id, load);
                triggered.put(id, !applies.isEmpty());
            }
        }

        // 링크
        Set<String> seen = new HashSet<>();
        Map<String, Map<String, Set<String>>> byType = new HashMap<>();
        Set<String> reached = new HashSet<>();
        index = 0;
        for (JsonNode item : list(graph, "links", MAX_LINKS, errors)) {
            String path = "links[" + index++ + "]";
            if (!object(item, LINK_KEYS, path, errors)) {
                continue;
            }
            String from = text(item, "from", path, 1, 12, errors);
            String to = text(item, "to", path, 1, 12, errors);
            String type = text(item, "type", path, 1, 20, errors);
            boolean ends = nodeId(from, path + ".from", sentences, errors) & nodeId(to, path + ".to", sentences, errors);
            if (!LINK_TYPES.contains(type)) {
                errors.add(path + ".type: " + String.join("·", LINK_TYPES) + " 가운데 하나여야 합니다 — " + Params.echo(type));
            }
            if (ends && from.equals(to)) {
                errors.add(path + ": 자기 자신으로 가는 링크는 둘 수 없습니다(" + from + ")");
            }
            if (ends && !seen.add(from + " " + to + " " + type)) {
                errors.add(path + ": 같은 링크가 두 번 있습니다(" + from + " → " + to + ", " + type + ")");
            }
            ObjectNode row = ((ArrayNode) out.get("links")).addObject();
            row.put("from", from);
            row.put("to", to);
            row.put("type", type);
            JsonNode note = item.get("note");
            if (note == null || note.isNull()) {
                row.putNull("note");
                if (TENSION.equals(type)) {
                    errors.add(path + ".note: 긴장 링크에는 조정 문장이 있어야 합니다");
                }
            } else if (!note.isString() || length(note.asString()) > 1000) {
                errors.add(path + ".note: 1,000자 이내의 글이거나 null이어야 합니다");
                row.putNull("note");
            } else {
                String value = note.asString().strip();
                if (TENSION.equals(type) && value.isEmpty()) {
                    errors.add(path + ".note: 긴장 링크에는 조정 문장이 있어야 합니다");
                }
                row.put("note", value);
            }
            if (ends) {
                byType.computeIfAbsent(type, k -> new HashMap<>()).computeIfAbsent(from, k -> new LinkedHashSet<>()).add(to);
                if (FOLLOWED.contains(type)) {
                    reached.add(to);
                    if (TENSION.equals(type)) {
                        reached.add(from);       // 긴장은 서로 당기는 관계라 어느 쪽이 펼쳐져도 다른 쪽을 부릅니다
                    }
                }
            }
        }
        for (String type : ACYCLIC) {
            String cycle = cycle(byType.getOrDefault(type, Map.of()));
            if (cycle != null) {
                errors.add("links: " + type + " 링크가 순환합니다(" + cycle + ")");
            }
        }

        // 닿지 못하는 ON_TRIGGER 노드를 만들지 않습니다 — 조건이 있거나, 따라가는 링크나 문장 안 참조가 하나는 들어와야 합니다.
        for (TextRef ref : textRefs(frameBody)) {
            reached.add(ref.to());
        }
        for (Map.Entry<String, String> e : new TreeMap<>(loads).entrySet()) {
            if (ON_TRIGGER.equals(e.getValue()) && !triggered.get(e.getKey()) && !reached.contains(e.getKey())) {
                errors.add("nodes: " + e.getKey() + "는 ON_TRIGGER인데 조건(appliesWhen)도, 들어오는 링크·문장 안 참조도 없어 펼쳐질 길이 없습니다");
            }
        }
        return new Checked(out, errors);
    }

    /**
     * 프레임 본문에 없는 노드와 그 노드에 닿은 링크를 뺀 문서(없으면 null — 뺄 것이 없음). 프레임 판이 올라 규칙이 지워졌을 때 같은 트랜잭션에서
     * 새 그래프 판을 만드는 데 씁니다(명세 §3-3의 6). {@code baseVersion}은 새 프레임 판으로 적습니다.
     */
    static ObjectNode pruned(JsonNode graph, JsonNode frameBody, int frameVersion) {
        Set<String> ids = sentences(frameBody).keySet();
        ObjectNode out = (ObjectNode) graph.deepCopy();
        boolean changed = false;
        ArrayNode nodes = out.putArray("nodes");
        for (JsonNode node : Json.array(graph, "nodes")) {
            if (ids.contains(Json.asText(node, "id"))) {
                nodes.add(node);
            } else {
                changed = true;
            }
        }
        ArrayNode links = out.putArray("links");
        for (JsonNode link : Json.array(graph, "links")) {
            if (ids.contains(Json.asText(link, "from")) && ids.contains(Json.asText(link, "to"))) {
                links.add(link);
            } else {
                changed = true;
            }
        }
        if (!changed) {
            return null;
        }
        out.put("baseVersion", frameVersion);
        return out;
    }

    /**
     * 프레임 본문에는 있는데 그래프에 노드가 없는 번호(원칙 먼저, 엔진·규칙 순 — 본문 순서). 그래프는 프레임 판이 올라 원칙·규칙이 더해져도 따라가지
     * 않으므로(지워진 것만 {@link #pruned}가 뺌) 화면이 그 어긋남을 알리는 데 씁니다. 읽기만 하는 값입니다 — 노드가 없는 번호는 기본값(늘 전문)으로
     * 읽히므로 어떤 호출의 글도 이 목록으로 바뀌지 않습니다. 빈 문서면 본문의 모든 번호입니다.
     */
    static List<String> unmapped(JsonNode graph, JsonNode frameBody) {
        Set<String> mapped = new HashSet<>();
        for (JsonNode node : Json.array(graph, "nodes")) {
            String id = Json.asText(node, "id");
            if (id != null) {
                mapped.add(id);
            }
        }
        List<String> out = new ArrayList<>();
        for (String id : sentences(frameBody).keySet()) {
            if (!mapped.contains(id)) {
                out.add(id);
            }
        }
        return out;
    }

    /**
     * 지도 — 엔진 요약과 주제 요약을 글로(펼치기 모드에서 늘 싣는 글, 화면 미리보기). 요약도 주제도 없으면 빈 글입니다.
     * 모양: {@code ### E1. 엔진 이름 — 엔진 요약} 아래 {@code - [E1-T1] 주제 이름(규칙 n개): 주제 요약}. 엔진은 번호 순, 주제는 문서 순.
     */
    static String renderMap(JsonNode graph, JsonNode frameBody) {
        Map<String, String> summaries = new HashMap<>();
        for (JsonNode s : Json.array(graph, "engineSummaries")) {
            summaries.put(Json.asText(s, "engine"), Json.asText(s, "summary"));
        }
        Map<String, Integer> sizes = new HashMap<>();
        for (JsonNode node : Json.array(graph, "nodes")) {
            String topic = Json.asText(node, "topic");
            if (topic != null) {
                sizes.merge(topic, 1, Integer::sum);
            }
        }
        List<String> lines = new ArrayList<>();
        for (JsonNode engine : Json.array(frameBody, "engines")) {
            String id = Json.asText(engine, "id");
            List<String> topics = new ArrayList<>();
            for (JsonNode topic : Json.array(graph, "topics")) {
                String tid = Json.asText(topic, "id");
                if (tid != null && tid.startsWith(id + "-")) {
                    topics.add("- [" + tid + "] " + oneLine(Json.asText(topic, "name")) + "(규칙 " + sizes.getOrDefault(tid, 0) + "개): "
                            + oneLine(Json.asText(topic, "summary")));
                }
            }
            String summary = summaries.get(id);
            if (summary == null && topics.isEmpty()) {
                continue;
            }
            lines.add("### " + id + ". " + oneLine(Json.asText(engine, "name")) + (summary == null ? "" : " — " + oneLine(summary)));
            lines.addAll(topics);
        }
        return String.join("\n", lines);
    }

    /** 문서의 해시 — 객체의 키를 글자순으로 고정한 직렬화의 SHA-256(JSONB가 키 순서를 다시 정렬해도 같은 값). */
    static String hash(JsonNode graph) {
        StringBuilder out = new StringBuilder();
        canonical(graph, out);
        return PacketBuilder.sha256(out.toString());
    }

    private static void canonical(JsonNode node, StringBuilder out) {
        if (node.isObject()) {
            out.append('{');
            boolean first = true;
            for (String key : new java.util.TreeSet<>(node.propertyNames())) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(tools.jackson.databind.node.StringNode.valueOf(key)).append(':');
                canonical(node.get(key), out);
            }
            out.append('}');
        } else if (node.isArray()) {
            out.append('[');
            for (int i = 0; i < node.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                canonical(node.get(i), out);
            }
            out.append(']');
        } else {
            out.append(node);
        }
    }

    // ------------------------------------------------------------------ 검사 도우미
    private static boolean nodeId(String id, String path, Map<String, String> sentences, List<String> errors) {
        if (!NODE_ID.matcher(id).matches()) {
            errors.add(path + ": P{번호}·E{엔진}-R{번호} 형식이어야 합니다 — " + Params.echo(id));
            return false;
        }
        if (!sentences.containsKey(id)) {
            errors.add(path + ": " + id + "는 지금 프레임 판에 없는 번호입니다");
            return false;
        }
        return true;
    }

    private static boolean object(JsonNode node, Set<String> keys, String path, List<String> errors) {
        if (node == null || !node.isObject()) {
            errors.add(path + ": 객체여야 합니다");
            return false;
        }
        unknownKeys(node, keys, path, errors);
        return true;
    }

    private static void unknownKeys(JsonNode node, Set<String> allowed, String path, List<String> errors) {
        for (String key : node.propertyNames()) {
            if (!allowed.contains(key)) {
                errors.add(path + ": 모르는 키 " + Params.echo(key));
            }
        }
    }

    private static List<JsonNode> list(JsonNode holder, String field, int max, List<String> errors) {
        return list(holder, field, max, "body", errors);
    }

    private static List<JsonNode> list(JsonNode holder, String field, int max, String path, List<String> errors) {
        JsonNode value = holder.get(field);
        if (value == null || !value.isArray()) {
            errors.add(("body".equals(path) ? "" : path + ".") + field + ": 목록(배열)이 없습니다");
            return List.of();
        }
        if (value.size() > max) {
            errors.add(("body".equals(path) ? "" : path + ".") + field + ": " + max + "개까지입니다");
            return List.of();
        }
        List<JsonNode> out = new ArrayList<>();
        value.forEach(out::add);
        return out;
    }

    private static String text(JsonNode node, String field, String path, int min, int max, List<String> errors) {
        JsonNode value = node.get(field);
        if (value == null || !value.isString()) {
            errors.add(path + "." + field + ": 글이 없습니다");
            return "";
        }
        String text = value.asString().strip();
        int length = length(text);
        if (length < min || length > max) {
            errors.add(path + "." + field + ": " + min + "~" + max + "자여야 합니다(" + length + "자)");
        }
        return text;
    }

    private static List<String> strings(JsonNode node, String field, int max, Pattern format, String path, List<String> errors) {
        List<String> out = new ArrayList<>();
        for (JsonNode item : list(node, field, max, path, errors)) {
            if (!item.isString() || !format.matcher(item.asString()).matches()) {
                errors.add(path + "." + field + ": 형식이 틀린 값 " + Params.echo(item.isString() ? item.asString() : item.toString()));
            } else if (out.contains(item.asString())) {
                errors.add(path + "." + field + ": " + item.asString() + "가 두 번 있습니다");
            } else {
                out.add(item.asString());
            }
        }
        return out;
    }

    private static void choices(JsonNode holder, String field, List<String> allowed, String path, ObjectNode out, List<String> errors) {
        ArrayNode array = out.putArray(field);
        List<String> picked = new ArrayList<>();
        for (JsonNode item : list(holder, field, allowed.size(), path, errors)) {
            String value = item.isString() ? item.asString() : null;
            if (value == null || !allowed.contains(value)) {
                errors.add(path + "." + field + ": " + String.join("·", allowed) + " 가운데서 골라야 합니다");
            } else if (picked.contains(value)) {
                errors.add(path + "." + field + ": " + value + "가 두 번 있습니다");
            } else {
                picked.add(value);
            }
        }
        if (picked.isEmpty()) {
            errors.add(path + "." + field + ": 하나 이상 골라야 합니다");
        }
        // 고른 것을 정해진 순서로 적습니다(같은 선택이면 같은 문서).
        allowed.stream().filter(picked::contains).forEach(array::add);
    }

    /** 방향 그래프에서 순환 하나를 찾아 "A → B → A"로(없으면 null). */
    private static String cycle(Map<String, Set<String>> edges) {
        Map<String, Integer> state = new HashMap<>();
        for (String start : new java.util.TreeSet<>(edges.keySet())) {
            Deque<String> path = new ArrayDeque<>();
            String found = visit(start, edges, state, path);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static String visit(String node, Map<String, Set<String>> edges, Map<String, Integer> state, Deque<String> path) {
        Integer s = state.get(node);
        if (s != null && s == 2) {
            return null;
        }
        if (s != null) {
            List<String> loop = new ArrayList<>(path);
            java.util.Collections.reverse(loop);
            int at = loop.indexOf(node);
            return String.join(" → ", loop.subList(at, loop.size())) + " → " + node;
        }
        state.put(node, 1);
        path.push(node);
        for (String next : edges.getOrDefault(node, Set.of())) {
            String found = visit(next, edges, state, path);
            if (found != null) {
                return found;
            }
        }
        path.pop();
        state.put(node, 2);
        return null;
    }

    private static int length(String text) {
        return text == null ? 0 : text.codePointCount(0, text.length());
    }

    private static String oneLine(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }
}
