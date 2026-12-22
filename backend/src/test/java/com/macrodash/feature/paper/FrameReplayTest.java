package com.macrodash.feature.paper;

import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.FrameReplay.Arm;
import com.macrodash.feature.paper.FrameReplay.Case;
import com.macrodash.feature.paper.FrameReplay.Diff;
import com.macrodash.feature.paper.FrameReplay.Reading;
import com.macrodash.feature.paper.FrameReplay.Summary;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * 재실행 대조 도구({@link FrameReplay}·{@link FrameReplayRunner})의 시험 — 합성 자료만 씁니다(운영 패킷·응답 없음). 운영 경로와 요청이 같은지는
 * {@code KrStartTest}(한국 정기 결정·장중 판단)와 {@code FreeTimingDecisionTest}(미국 정기 결정)의 대조 시험이 봅니다.
 */
class FrameReplayTest {

    private static final ObjectMapper MAPPER = PaperFixtures.MAPPER;
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T01:00:00Z"), ZoneOffset.UTC);
    private static final String PACKET = "{\"0_meta\":{\"합성\":1.50}}";

    private static JsonNode json(String text) {
        return MAPPER.readTree(text);
    }

    /** 한국 두 계좌의 자유 시점 판을 켠 합성 설정(단가는 기본값). */
    private static ObjectNode settings() {
        FakePaperStore store = new FakePaperStore();
        ObjectNode body = (ObjectNode) PaperFixtures.settings(store).defaultsJson().deepCopy();
        ObjectNode kr = (ObjectNode) body.get("kr");
        ((ObjectNode) kr.get("claude")).put("freeTiming", true);
        ((ObjectNode) kr.get("claude2")).put("freeTiming", true);
        return body;
    }

    private static FrameworkService.Frame frame() {
        return new FrameworkService.Frame(7, "ACTIVE", "", FrameworkService.interimBody(MAPPER), "", 0, "", null, null);
    }

    /** 둘째 규칙을 장중에서 내린 합성 그래프(결정 호출에는 전문, 장중 판단에는 첫 규칙이 가리키므로 제목 한 줄). */
    private static ObjectNode graph() {
        List<String> rules = FrameGraph.sentences(FrameworkService.interimBody(MAPPER)).keySet().stream().filter(id -> !id.startsWith("P"))
                .toList();
        ObjectNode graph = FrameGraph.empty(MAPPER, 7);
        ((ArrayNode) graph.get("engineSummaries")).addObject().put("engine", "E1").put("summary", "합성 엔진 요약");
        ObjectNode node = FrameGraphTest.node(rules.get(1), null, "CORE");
        node.putObject("scope").putArray("markets").add("KR").add("US");
        ((ObjectNode) node.get("scope")).putArray("calls").add("DECISION");
        ((ArrayNode) graph.get("nodes")).add(node);
        ((ArrayNode) graph.get("links")).addObject().put("from", rules.get(0)).put("to", rules.get(1)).put("type", "PREMISE").putNull("note");
        return graph;
    }

    private static Case scheduled(long id, String book) {
        return new Case(id, book, RuleBookService.SCHEDULED, PACKET, PacketBuilder.sha256(PACKET));
    }

    private static Case intraday(long id, String book) {
        return new Case(id, book, RuleBookService.INTRADAY_1, PACKET, PacketBuilder.sha256(PACKET));
    }

    private static String intradayReply(String action, String... orders) {
        return "{\"schemaVersion\":2,\"action\":\"" + action + "\",\"summary\":\"합성\",\"orders\":[" + String.join(",", orders)
                + "],\"noTradeReason\":" + (orders.length == 0 ? "\"관망\"" : "null") + ",\"nextCheckpoint\":null}";
    }

    private static String decisionReply(double exposure, String... orders) {
        return KrClaudeFixtures.decision(exposure, orders.length == 0 ? "관망" : null, orders)
                .replace(",\"confidence\":", ",\"checkpoints\":[],\"confidence\":");
    }

    @Test
    @DisplayName("보내기: 팔마다 그 시장의 펼치기 스위치만 바꾼 설정으로 운영 파이프라인을 부른다 — 전체 로드는 지금 글 그대로, 지도 모드는 후보 그래프의 글"
            + "(장중 판단에서 내린 규칙은 제목 한 줄), 결정 호출과 장중 판단은 스키마·effort가 다르다. 받은 설정은 건드리지 않는다")
    void sendUsesThePipelinePathPerArm() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        ObjectNode settings = settings();
        settings.put("intradayEffort", "medium");
        String before = settings.toString();
        Arm candidate = new Arm("내림", graph());
        fake.answer(decisionReply(20)).answer(decisionReply(20)).answer(intradayReply("KEEP")).answer(intradayReply("KEEP"));

        var full = FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, scheduled(1, PaperBooks.KR_CLAUDE), Arm.FULL);
        var map = FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, scheduled(1, PaperBooks.KR_CLAUDE), candidate);
        var fullIntraday = FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, intraday(2, PaperBooks.KR_CLAUDE), Arm.FULL);
        var mapIntraday = FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, intraday(2, PaperBooks.KR_CLAUDE), candidate);

        assertThat(settings.toString()).as("받은 설정은 그대로").isEqualTo(before);
        assertThat(List.of(full, map, fullIntraday, mapIntraday)).allSatisfy(attempt -> assertThat(attempt.succeeded()).isTrue());
        assertThat(fake.requests).hasSize(4).allSatisfy(request -> assertThat(request.user()).isEqualTo(PACKET));
        String fullText = FrameworkService.render(ClaudeBookProfile.KR_CLAUDE_FT, frame().body(), 7, settings, true);
        assertThat(fake.requests.get(0).system()).isEqualTo(fullText);
        assertThat(fake.splits.get(0)).isEqualTo(FrameworkService.sharedPrefixLength(fullText));
        assertThat(fake.limits).as("재실행도 운영 결정과 같은 출력 한도").containsOnly(ClaudeBookService.DECISION_MAX_TOKENS);
        assertThat(full.frameUse()).as("전체 로드 팔은 펼치기를 계산하지 않음").isNull();
        assertThat(fake.requests.get(1).system()).as("결정 호출 — 내린 규칙도 전문이라 지도 절만 더해짐").contains(FrameActivation.MAP_HEADING)
                .doesNotContain(FrameActivation.STUB_HEADING);
        assertThat(map.frameUse().mode()).isEqualTo(FrameActivation.MODE_MAP);
        assertThat(fake.requests.get(2).system()).isEqualTo(FrameworkService.render(ClaudeBookProfile.KR_CLAUDE_FT, frame().body(), 7, settings, false));
        assertThat(fake.requests.get(3).system()).as("장중 판단 — 내린 규칙은 제목 한 줄").contains(FrameActivation.STUB_HEADING);
        assertThat(fake.requests.get(3).system().length()).isLessThan(fake.requests.get(1).system().length());
        assertThat(fake.requests.get(0).schema()).isEqualTo(fake.requests.get(1).schema()).isNotEqualTo(fake.requests.get(2).schema());
        assertThat(fake.requests.get(2).schema()).isEqualTo(fake.requests.get(3).schema());
        assertThat(fake.requests.get(0).effort()).isEqualTo("high");
        assertThat(fake.requests.get(2).effort()).as("장중 판단만의 effort").isEqualTo("medium");
    }

    @Test
    @DisplayName("보내지 않는 경우: 다루지 않는 종류(출발·장중 확인), 자유 시점 판을 켜지 않은 계좌, 해시가 다른 패킷, 지도 모드로 보내지 못한 지도 모드 팔 — "
            + "앞의 셋은 호출 전에 멈춘다")
    void sendRefusesWhatItCannotReplayFaithfully() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        ObjectNode settings = settings();
        Case initial = new Case(1, PaperBooks.KR_CLAUDE, RuleBookService.INITIAL, PACKET, PacketBuilder.sha256(PACKET));
        assertThatThrownBy(() -> FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, initial, Arm.FULL))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("다루지 않는 결정 종류");
        assertThatThrownBy(() -> FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, scheduled(2, PaperBooks.CLAUDE), Arm.FULL))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("자유 시점 판을 켠 계좌만");
        Case tampered = new Case(3, PaperBooks.KR_CLAUDE, RuleBookService.SCHEDULED, PACKET + " ", PacketBuilder.sha256(PACKET));
        assertThatThrownBy(() -> FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, tampered, Arm.FULL))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("해시와 다릅니다");
        assertThat(fake.requests).isEmpty();
        assertThat(new Case(4, "x", "CHECKPOINT", PACKET, null).supported()).isFalse();
        assertThat(new Case(4, "x", RuleBookService.MANUAL, PACKET, null).decisionCall()).isTrue();
        assertThat(new Case(4, "x", RuleBookService.INTRADAY_3, PACKET, null).call()).isEqualTo(FrameActivation.CALL_INTRADAY);
        assertThat(new Case(4, "x", RuleBookService.SCHEDULED, PACKET, null).hashMatches()).as("해시가 없는 행은 맞는 것으로 치지 않음").isFalse();

        // 읽다가 터지는 그래프 — 계산이 실패하면 파이프라인은 전체 로드로 보내지만, 도구는 그 응답을 지도 모드로 세지 않습니다.
        fake.answer(decisionReply(20));
        Arm broken = new Arm("깨진 그래프", org.mockito.Mockito.mock(JsonNode.class, invocation -> {
            if ("deepCopy".equals(invocation.getMethod().getName())) {
                return invocation.getMock();                 // 저장소 대역이 넣을 때의 사본
            }
            throw new IllegalStateException("합성 실패");
        }));
        assertThatThrownBy(() -> FrameReplay.send(fake.ai, MAPPER, CLOCK, 240, frame(), settings, 30, scheduled(5, PaperBooks.KR_CLAUDE), broken))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("지도 모드로 보내지 못했습니다");
    }

    @Test
    @DisplayName("팔의 설정: 그 계좌의 시장 스위치만 바꾼다 — 한국은 kr 아래, 미국은 맨 위. 다른 시장의 값과 나머지 키는 그대로")
    void settingsForTouchesOnlyThatMarketsSwitch() {
        ObjectNode settings = settings();
        settings.put("frameActivation", "SHADOW");
        ((ObjectNode) settings.get("kr")).put("frameActivation", "ON").put("frameActivationBook", PaperBooks.KR_CLAUDE);
        JsonNode full = FrameReplay.settingsFor(settings, PaperBooks.KR_CLAUDE2, Arm.FULL);
        assertThat(FrameActivation.marketMode(full, true)).isEqualTo(FrameActivation.Mode.OFF);
        assertThat(FrameActivation.mapBook(full, true)).isEqualTo(FrameActivation.NONE);
        assertThat(FrameActivation.marketMode(full, false)).as("미국 값은 그대로").isEqualTo(FrameActivation.Mode.SHADOW);
        JsonNode map = FrameReplay.settingsFor(settings, PaperBooks.CLAUDE2, new Arm("a", graph()));
        assertThat(FrameActivation.marketMode(map, false)).isEqualTo(FrameActivation.Mode.ON);
        assertThat(FrameActivation.mapBook(map, false)).isEqualTo(PaperBooks.CLAUDE2);
        assertThat(FrameActivation.mapBook(map, true)).as("한국 값은 그대로").isEqualTo(PaperBooks.KR_CLAUDE);
        ObjectNode expected = settings.deepCopy();
        expected.put("frameActivation", "ON").put("frameActivationBook", PaperBooks.CLAUDE2);
        assertThat(map).isEqualTo(expected);
    }

    @Test
    @DisplayName("응답 견주기: 태도(stance·action), 목표 노출 차이, 주문 집합(종목·방향)의 겹침, 주문 유무 — 실패한 응답은 견주지 않고, 없는 칸은 null")
    void readingsAndDiffs() {
        Reading a = FrameReplay.read(json(decisionReply(20, KrClaudeFixtures.freeOrder("005930", "BUY", 5.0, null, "AT_MINUTE", "09:30"),
                KrClaudeFixtures.freeOrder("000660", "SELL", null, 0.5, "AT_MINUTE", "09:30"))));
        Reading b = FrameReplay.read(json(decisionReply(26.5, KrClaudeFixtures.freeOrder("005930", "BUY", 7.0, null, "AT_MINUTE", "10:00"),
                KrClaudeFixtures.freeOrder("035420", "BUY", 3.0, null, "AT_MINUTE", "10:00"))));
        assertThat(a.orders()).containsExactly("000660 SELL", "005930 BUY");
        assertThat(a.stance()).isEqualTo("NEUTRAL");
        assertThat(a.checkpoints()).isZero();
        assertThat(a.conditions()).as("그 칸이 없는 판").isNull();
        Diff diff = FrameReplay.diff(a, b);
        assertThat(diff.comparable()).isTrue();
        assertThat(diff.sameStance()).isTrue();
        assertThat(diff.exposureGap()).isCloseTo(6.5, within(1e-9));
        assertThat(diff.orderOverlap()).as("같은 종목·방향 하나 / 합쳐서 셋").isCloseTo(1.0 / 3, within(1e-9));
        assertThat(diff.sameTradeOrNot()).isTrue();

        Reading none = FrameReplay.read(json(decisionReply(20)));
        assertThat(FrameReplay.diff(none, none).orderOverlap()).as("둘 다 주문 없음 = 같음").isEqualTo(1.0);
        assertThat(FrameReplay.diff(a, none).sameTradeOrNot()).isFalse();
        assertThat(FrameReplay.diff(a, none).orderOverlap()).isZero();

        Reading keep = FrameReplay.read(json(intradayReply("KEEP")));
        Reading adjust = FrameReplay.read(json(intradayReply("REPLACE", KrClaudeFixtures.freeOrder("005930", "SELL", null, 1.0, "MARKET", null))));
        assertThat(keep.action()).isEqualTo("KEEP");
        assertThat(keep.targetExposurePct()).isNull();
        Diff intraday = FrameReplay.diff(keep, adjust);
        assertThat(intraday.sameStance()).isFalse();
        assertThat(intraday.exposureGap()).as("장중 판단에는 목표 노출 칸이 없음").isNull();

        assertThat(FrameReplay.read(null).ok()).isFalse();
        assertThat(FrameReplay.read(json("[1]")).ok()).isFalse();
        assertThat(FrameReplay.diff(a, Reading.failed())).isEqualTo(new Diff(false, null, null, null, null));
    }

    @Test
    @DisplayName("집계: 견줄 수 있는 쌍만으로 비율·평균 — 값이 하나도 없는 칸은 null(0으로 채우지 않음)")
    void summaries() {
        Diff same = new Diff(true, true, 0.0, 1.0, true);
        Diff apart = new Diff(true, false, 10.0, 0.5, false);
        Diff noExposure = new Diff(true, true, null, 1.0, true);
        Diff failed = new Diff(false, null, null, null, null);
        Summary summary = FrameReplay.summarize(List.of(same, apart, noExposure, failed));
        assertThat(summary.pairs()).isEqualTo(4);
        assertThat(summary.comparable()).isEqualTo(3);
        assertThat(summary.sameStanceShare()).isCloseTo(2.0 / 3, within(1e-9));
        assertThat(summary.meanExposureGap()).isEqualTo(5.0);
        assertThat(summary.maxExposureGap()).isEqualTo(10.0);
        assertThat(summary.meanOrderOverlap()).isCloseTo(2.5 / 3, within(1e-9));
        assertThat(summary.sameTradeOrNotShare()).isCloseTo(2.0 / 3, within(1e-9));
        assertThat(FrameReplay.line("합성", summary)).isEqualTo(
                "합성: 쌍 4 · 견줄 수 있는 쌍 3 · 태도 같음 67% · 목표 노출 차이 평균 5.0%p(최대 10.0%p) · 주문 겹침 평균 83% · 주문 유무 같음 67%");

        Summary empty = FrameReplay.summarize(List.of(failed));
        assertThat(empty).isEqualTo(new Summary(1, 0, null, null, null, null, null));
        assertThat(FrameReplay.line("빈", empty)).contains("태도 같음 —").contains("목표 노출 차이 평균 —(최대 —)");
        assertThat(FrameReplay.view(empty)).containsEntry("comparable", 0).containsEntry("meanExposureGap", null);
    }

    @Test
    @DisplayName("어림 비용: 운영 결정의 사용량에서 — 시스템 프롬프트 몫(캐시 읽기 + 쓰기)에 글자 수 비율을 곱해 캐시 쓰기(처음)나 읽기(이어서)로 세고, "
            + "단가는 그 설정의 pricing. 사용량 칸이 없거나 모르는 모델이면 null")
    void costEstimateFromProductionUsage() {
        ObjectNode settings = settings();
        JsonNode usage = json("{\"inputTokens\":10000,\"outputTokens\":2000,\"cacheReadTokens\":0,\"cacheWriteTokens\":60000}");
        PaperApiCalls.Pricing pricing = PaperApiCalls.Pricing.from(settings);
        assertThat(FrameReplay.estimateUsd(usage, "claude-sonnet-5-5", settings, 1.0, false))
                .isEqualTo(PaperApiCalls.estimateCostUsd("claude-sonnet-5-5", 10_000L, 2_000L, 0L, 60_000L, pricing));
        assertThat(FrameReplay.estimateUsd(usage, "claude-sonnet-5-5", settings, 1.0, true))
                .isEqualTo(PaperApiCalls.estimateCostUsd("claude-sonnet-5-5", 10_000L, 2_000L, 60_000L, 0L, pricing));
        assertThat(FrameReplay.estimateUsd(usage, "claude-sonnet-5-5", settings, 0.5, false))
                .isEqualTo(PaperApiCalls.estimateCostUsd("claude-sonnet-5-5", 10_000L, 2_000L, 0L, 30_000L, pricing));
        assertThat(FrameReplay.estimateUsd(json("{\"inputTokens\":1}"), "claude-sonnet-5-5", settings, 1.0, false)).isNull();
        assertThat(FrameReplay.estimateUsd(null, "claude-sonnet-5-5", settings, 1.0, false)).isNull();
        assertThat(FrameReplay.estimateUsd(usage, "모르는 모델", settings, 1.0, false)).isNull();
    }

    // ------------------------------------------------------------------ 실행부

    /** 합성 입력 폴더 — 한국 계좌1의 정기 결정 둘·장중 판단 하나와, 걸러질 건 넷. */
    private static void write(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("cases"));
        Files.createDirectories(dir.resolve("arms"));
        ObjectNode frame = MAPPER.createObjectNode().put("version", 7);
        frame.set("body", FrameworkService.interimBody(MAPPER));
        Files.writeString(dir.resolve("frame.json"), frame.toString());
        ObjectNode settings = MAPPER.createObjectNode().put("version", 30);
        settings.set("body", settings());
        Files.writeString(dir.resolve("settings.json"), settings.toString());
        Files.writeString(dir.resolve("arms/demote.json"), graph().toString());
        Files.writeString(dir.resolve("arms.json"),
                "[{\"name\":\"지도\",\"file\":\"arms/demote.json\",\"calls\":[\"DECISION\",\"INTRADAY\"]},"
                        + "{\"name\":\"장중만\",\"file\":\"arms/demote.json\",\"calls\":[\"INTRADAY\"]}]");
        one(dir, 11, PaperBooks.KR_CLAUDE, "SCHEDULED", 7, 30, PACKET, PACKET, decisionReply(20));
        one(dir, 12, PaperBooks.KR_CLAUDE, "SCHEDULED", 7, 30, PACKET, PACKET, decisionReply(20));
        one(dir, 13, PaperBooks.KR_CLAUDE, "INTRADAY_1", 7, 30, PACKET, PACKET, null);
        one(dir, 21, PaperBooks.KR_CLAUDE, "SCHEDULED", 6, 30, PACKET, PACKET, null);          // 다른 프레임 판
        one(dir, 22, PaperBooks.KR_CLAUDE, "SCHEDULED", 7, 29, PACKET, PACKET, null);          // 다른 설정 판
        one(dir, 23, PaperBooks.KR_CLAUDE, "INITIAL", 7, 30, PACKET, PACKET, null);            // 다루지 않는 종류
        one(dir, 24, PaperBooks.KR_CLAUDE, "SCHEDULED", 7, 30, PACKET, PACKET + "\n", null);    // 해시 불일치
        one(dir, 25, PaperBooks.CLAUDE, "SCHEDULED", 7, 30, PACKET, PACKET, null);             // 자유 시점 판 아님
    }

    private static void one(Path dir, long id, String book, String kind, int frame, int settings, String hashed, String text, String response)
            throws IOException {
        ObjectNode meta = MAPPER.createObjectNode().put("id", id).put("book", book).put("kind", kind)
                .put("packetHash", PacketBuilder.sha256(hashed)).put("frameworkVersion", frame).put("settingsVersion", settings);
        meta.set("usage", json("{\"inputTokens\":10000,\"outputTokens\":2000,\"cacheReadTokens\":0,\"cacheWriteTokens\":60000}"));
        meta.set("response", response == null ? null : json(response));
        Files.writeString(dir.resolve("cases").resolve(id + ".json"), meta.toString());
        Files.writeString(dir.resolve("cases").resolve(id + ".packet.txt"), text, StandardCharsets.UTF_8);
    }

    private static String printed(ByteArrayOutputStream bytes) {
        return bytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("점검(dry-run): 보내지 않고 건수·건너뛴 사유·팔마다 호출 수와 글자 수·어림 비용 범위만 낸다 — 프레임·설정 판이 다르거나 해시가 다른 건은 "
            + "건너뛰고, 계좌 × 호출 종류마다의 건수 상한은 최근 것부터")
    void dryRunCountsAndEstimatesWithoutSending(@TempDir Path dir) throws IOException {
        write(dir);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Map<String, Object> report = FrameReplayRunner.run(dir, null, MAPPER, CLOCK, Integer.MAX_VALUE, new PrintStream(bytes, true, StandardCharsets.UTF_8));

        assertThat(report).containsEntry("paid", false).containsEntry("cases", 3).containsEntry("frameVersion", 7).containsEntry("settingsVersion", 30);
        assertThat(report.get("skipped")).isEqualTo(Map.of("다른 프레임 판", 1, "다른 설정 판", 1, "다루지 않는 종류", 1, "해시 불일치", 1,
                "자유 시점 판 아님", 1));
        // 정기 결정 둘 × (전체 로드 둘 + 지도) + 장중 판단 하나 × (전체 로드 둘 + 지도 + 장중만).
        assertThat(report).containsEntry("calls", 2 * 3 + 4).containsEntry("unpricedCalls", 0);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> plan = (List<Map<String, Object>>) report.get("plan");
        assertThat(plan).extracting(row -> row.get("group") + " " + row.get("calls")).containsExactly(
                "kr_claude DECISION FULL 4", "kr_claude DECISION 지도 2", "kr_claude INTRADAY FULL 2", "kr_claude INTRADAY 지도 1",
                "kr_claude INTRADAY 장중만 1");
        Map<String, Object> decisionMap = plan.get(1);
        assertThat((int) decisionMap.get("armChars")).as("결정 호출 — 지도 절만큼 더해짐").isGreaterThan((int) decisionMap.get("fullChars"));
        assertThat(plan.get(3)).containsEntry("stubs", 1).containsEntry("outOfScope", 1);
        assertThat((double) report.get("estUsdLower")).isPositive().isLessThan((double) report.get("estUsdUpper"));
        assertThat(printed(bytes)).contains("다시 보낼 결정 3건").contains("보내지 않았습니다(점검만)").contains("호출 10번");
        assertThat(Files.exists(dir.resolve("out"))).as("점검은 아무것도 쓰지 않음").isFalse();

        Map<String, Object> limited = FrameReplayRunner.run(dir, null, MAPPER, CLOCK, 1, new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(limited).containsEntry("cases", 2).containsEntry("calls", 3 + 4);
        @SuppressWarnings("unchecked")
        Map<String, Integer> limitedSkips = (Map<String, Integer>) limited.get("skipped");
        assertThat(limitedSkips).containsEntry("건수 상한", 1);
        FrameReplayRunner.Inputs inputs = FrameReplayRunner.load(dir, MAPPER, 1);
        assertThat(inputs.cases()).extracting(loaded -> loaded.one().id()).as("최근 결정부터").containsExactly(12L, 13L);
    }

    @Test
    @DisplayName("유료 실행(가짜 호출): 건마다 전체 로드 둘을 이어 보내고 그 뒤 지도 모드 팔 — 잡음 바닥·운영 응답 참고·팔 대 전체 로드를 호출 종류별로 집계해 "
            + "out/ 아래에 응답과 함께 남긴다")
    void paidRunSendsEveryArmAndSummarizes(@TempDir Path dir) throws IOException {
        write(dir);
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        String buy = KrClaudeFixtures.freeOrder("005930", "BUY", 5.0, null, "AT_MINUTE", "09:30");
        // 결정 12: 전체 로드 20·20(주문 없음), 지도 30(매수) / 결정 11: 전체 로드 20·25, 지도 20 / 장중 13: KEEP·KEEP, 지도 KEEP, 장중만 REPLACE.
        fake.answer(decisionReply(20)).answer(decisionReply(20)).answer(decisionReply(30, buy))
                .answer(decisionReply(20)).answer(decisionReply(25)).answer(decisionReply(20))
                .answer(intradayReply("KEEP")).answer(intradayReply("KEEP")).answer(intradayReply("KEEP"))
                .answer(intradayReply("REPLACE", KrClaudeFixtures.freeOrder("005930", "SELL", null, 1.0, "MARKET", null)));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Map<String, Object> report = FrameReplayRunner.run(dir, fake.ai, MAPPER, CLOCK, Integer.MAX_VALUE, new PrintStream(bytes, true, StandardCharsets.UTF_8));

        assertThat(report).containsEntry("paid", true).containsEntry("sent", 10).doesNotContainKey("aborted");
        assertThat(fake.requests).hasSize(10);
        assertThat(fake.requests.get(0).system()).as("전체 로드 둘은 같은 글을 이어 보냄(둘째가 캐시를 읽게)").isEqualTo(fake.requests.get(1).system());
        assertThat(fake.requests.get(2).system()).contains(FrameActivation.MAP_HEADING);
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> summaries = (Map<String, Map<String, Object>>) report.get("summaries");
        assertThat(summaries.keySet()).containsExactly("DECISION 잡음 바닥(전체 로드 둘)", "DECISION 참고(운영 응답 대 전체 로드)", "DECISION 지도 대 전체 로드",
                "INTRADAY 잡음 바닥(전체 로드 둘)", "INTRADAY 지도 대 전체 로드", "INTRADAY 장중만 대 전체 로드");
        assertThat(summaries.get("DECISION 잡음 바닥(전체 로드 둘)")).containsEntry("pairs", 2).containsEntry("meanExposureGap", 2.5)
                .containsEntry("maxExposureGap", 5.0).containsEntry("sameTradeOrNotShare", 1.0);
        // 지도 대 전체 로드: 결정 12는 (30 대 20)×2, 결정 11은 (20 대 20)·(20 대 25) — 평균 6.25, 주문 유무는 넷 가운데 둘이 같음.
        assertThat(summaries.get("DECISION 지도 대 전체 로드")).containsEntry("pairs", 4).containsEntry("meanExposureGap", 6.25)
                .containsEntry("sameTradeOrNotShare", 0.5);
        assertThat(summaries.get("INTRADAY 지도 대 전체 로드")).containsEntry("sameStanceShare", 1.0).containsEntry("meanExposureGap", null);
        assertThat(summaries.get("INTRADAY 장중만 대 전체 로드")).containsEntry("sameStanceShare", 0.0).containsEntry("meanOrderOverlap", 0.0);
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> usage = (Map<String, Map<String, Object>>) report.get("usage");
        assertThat(usage.get("FULL")).containsEntry("calls", 6L).containsEntry("inputTokens", 6 * 21_000L);
        assertThat(report.get("estUsdSpent")).isNotNull();

        Path out;
        try (Stream<Path> runs = Files.list(dir.resolve("out"))) {
            out = runs.findFirst().orElseThrow();
        }
        try (Stream<Path> files = Files.list(out)) {
            assertThat(files.map(path -> path.getFileName().toString()).sorted().toList()).contains("12.FULL.0.json", "12.FULL.1.json",
                    "12.지도.2.json", "13.장중만.3.json", "summary.json").hasSize(11);
        }
        JsonNode saved = json(Files.readString(out.resolve("12.지도.2.json")));
        assertThat(saved.get("status").asString()).isEqualTo("OK");
        assertThat(saved.get("response").get("targetEquityExposurePct").asDouble()).isEqualTo(30.0);
        assertThat(printed(bytes)).contains("DECISION 잡음 바닥(전체 로드 둘): 쌍 2").contains("보낸 호출 10번");
    }

    @Test
    @DisplayName("유료 실행은 연달아 세 번 실패하면 멈춘다(키·한도 문제로 돈만 쓰지 않게) — 그때까지의 기록은 남긴다")
    void paidRunStopsAfterStraightFailures(@TempDir Path dir) throws IOException {
        write(dir);
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("UNAUTHORIZED", "합성 거절").fail("UNAUTHORIZED", "합성 거절").fail("UNAUTHORIZED", "합성 거절");
        Map<String, Object> report = FrameReplayRunner.run(dir, fake.ai, MAPPER, CLOCK, Integer.MAX_VALUE,
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(report).containsEntry("sent", 3).containsKey("aborted");
        assertThat(fake.requests).hasSize(3);
    }

    @Test
    @DisplayName("관문: 실행부는 입력 폴더 속성이 있어야만 돌고(CI·make test에는 없음), 이름이 기본 시험 패턴에 맞지 않으며, 도구는 시험 범위의 코드라 운영 이미지에 "
            + "들어가지 않는다. 유료 표시 값과 키 환경변수 이름은 문서에 적은 그대로")
    void runnerIsGatedAndStaysOutOfTheProductionImage() {
        EnabledIfSystemProperty gate = FrameReplayRunner.class.getAnnotation(EnabledIfSystemProperty.class);
        assertThat(gate).isNotNull();
        assertThat(gate.named()).isEqualTo("frameReplay.dir");
        assertThat(System.getProperty(FrameReplayRunner.DIR)).as("이 시험 실행에는 그 속성이 없음").isNull();
        String name = FrameReplayRunner.class.getSimpleName();
        assertThat(name.endsWith("Test") || name.endsWith("Tests") || name.endsWith("TestCase") || name.startsWith("Test")).isFalse();
        assertThat(Set.of(FrameReplay.class, FrameReplayRunner.class)).allSatisfy(type ->
                assertThat(type.getProtectionDomain().getCodeSource().getLocation().getPath()).contains("test-classes"));
        assertThat(FrameReplayRunner.PAID).isEqualTo("frameReplay.paid");
        assertThat(FrameReplayRunner.PAID_VALUE).isEqualTo("call-the-api");
        assertThat(FrameReplayRunner.KEY_ENV).isEqualTo("ANTHROPIC_API_KEY");
        assertThat(AiService.class.getProtectionDomain().getCodeSource().getLocation().getPath()).doesNotContain("test-classes");
    }
}
