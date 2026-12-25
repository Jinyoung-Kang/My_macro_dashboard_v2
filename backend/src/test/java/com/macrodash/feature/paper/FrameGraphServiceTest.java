package com.macrodash.feature.paper;

import com.macrodash.feature.ai.AiService;
import com.macrodash.store.FrameGraphStore;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 프레임 그래프의 판(ADR 0057) — 빈 문서 시드, 수동 편집의 판 쌓기와 거절, 프레임 판·렌더링이 그대로임, 규칙이 지워진 판에서 그래프 정리.
 * 글은 모두 합성입니다.
 */
class FrameGraphServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-05T03:00:00Z");

    private FakePaperStore store;
    private FakeFrameGraphStore graphs;
    private FrameworkService framework;
    private FrameGraphService service;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        store.dbNow = NOW;
        PaperSettingsService settings = PaperFixtures.settings(store);
        store.initSettingsIfAbsent(settings.defaultsJson());
        graphs = new FakeFrameGraphStore();
        framework = new FrameworkService(store, new AiService(240, 60, 180), settings, new PaperApiCalls(store, settings), MAPPER, 30,
                Clock.fixed(NOW, ZoneOffset.UTC));
        framework.setGraphStore(graphs);
        service = new FrameGraphService(store, graphs, framework, MAPPER);
        // 합성 프레임을 v1로 저장(임시 v0 위에) — 규칙 번호의 기준.
        framework.save(FrameGraphTest.frame().put("status", "USER"), "합성 프레임", framework.current().version());
    }

    private Map<String, Object> current() {
        @SuppressWarnings("unchecked")
        Map<String, Object> current = (Map<String, Object>) service.view().get("current");
        return current;
    }

    @Test
    @DisplayName("판이 없으면 빈 문서를 rev 0으로 시드하고, 보기에는 지도(빈 글)·사용 집계·문장 안 참조가 함께 나온다")
    void seedsAnEmptyGraphAndShowsTextRefs() {
        Map<String, Object> view = service.view();

        assertThat(view.get("available")).isEqualTo(true);
        assertThat(view.get("graphReady")).isEqualTo(true);
        assertThat(current().get("rev")).isEqualTo(0);
        assertThat(((JsonNode) current().get("body")).get("nodes")).isEmpty();
        assertThat(current().get("mapRendered")).isEqualTo("");
        assertThat((List<?>) view.get("unreachableNodes")).as("빈 그래프는 모든 규칙이 늘 전문").isEmpty();
        assertThat((List<?>) view.get("textRefs")).hasSize(5);
        assertThat((Map<?, ?>) view.get("usage")).isEmpty();
        assertThat(graphs.revs).hasSize(1);
        service.view();
        assertThat(graphs.revs).as("다시 읽어도 시드는 한 번").hasSize(1);
    }

    @Test
    @DisplayName("그래프만 고친 저장: rev가 하나 오르고 지도가 남지만 프레임 판 번호와 시스템 프롬프트 렌더링은 글자 그대로다")
    void savingTheGraphLeavesTheFrameworkUntouched() {
        FrameworkService.Frame before = framework.current();
        String rendered = framework.systemPrompt(before);

        Map<String, Object> saved = service.save(FrameGraphTest.graph(), "주제와 링크를 처음 넣음", 0, null);

        assertThat(saved.get("ok")).isEqualTo(true);
        assertThat(saved.get("rev")).isEqualTo(1);
        assertThat(current().get("rev")).isEqualTo(1);
        assertThat((String) current().get("mapRendered")).contains("[E1-T1] 합성 주제 가");
        assertThat((int) saved.get("mapTokensEst")).isPositive();
        assertThat(((JsonNode) current().get("body")).get("baseVersion").asInt()).isEqualTo(before.version());
        assertThat(framework.current().version()).isEqualTo(before.version());
        assertThat(framework.systemPrompt(framework.current())).isEqualTo(rendered);
        assertThat((List<?>) service.view().get("revs")).hasSize(2);
    }

    /** 모든 Claude 계좌 프로필(시장 기본·계좌2·확인 판·자유 시점 판)의 결정 호출과 장중 판단 호출 시스템 프롬프트 — 지금 프레임 판·지금 설정으로. */
    private List<String> allPrompts() {
        FrameworkService.Frame frame = framework.current();
        JsonNode settingsBody = store.settings().orElseThrow().body();
        List<String> out = new java.util.ArrayList<>();
        for (ClaudeBookProfile profile : List.of(ClaudeBookProfile.US_CLAUDE, ClaudeBookProfile.KR_CLAUDE, ClaudeBookProfile.KR_CLAUDE2,
                ClaudeBookProfile.KR_CLAUDE2_CHECKPOINT, ClaudeBookProfile.US_CLAUDE2, ClaudeBookProfile.US_CLAUDE2_C2,
                ClaudeBookProfile.US_CLAUDE2_CHECKPOINT, ClaudeBookProfile.US_CLAUDE_FT, ClaudeBookProfile.US_CLAUDE2_FT,
                ClaudeBookProfile.KR_CLAUDE_FT, ClaudeBookProfile.KR_CLAUDE2_FT)) {
            out.add(FrameworkService.render(profile, frame.body(), frame.version(), settingsBody, true));
            out.add(FrameworkService.render(profile, frame.body(), frame.version(), settingsBody, false));
        }
        return out;
    }

    @Test
    @DisplayName("단계 2 받아들임: 그래프를 채워 저장해도(그리고 한 번 더 고쳐도) 모든 계좌 프로필의 결정·장중 시스템 프롬프트가 글자 그대로다")
    void savingTheGraphLeavesEveryProfilesPromptUntouched() {
        List<String> before = allPrompts();
        int version = framework.current().version();

        service.save(FrameGraphTest.graph(), "주제와 링크를 처음 넣음", 0, null);
        ObjectNode second = FrameGraphTest.graph();
        ((ArrayNode) second.get("links")).addObject().put("from", "E1-R2").put("to", "E1-R1").put("type", "PREMISE").putNull("note");
        service.save(second, "전제 링크를 더함", 1, null);

        assertThat(current().get("rev")).isEqualTo(2);
        assertThat(framework.current().version()).isEqualTo(version);
        assertThat(allPrompts()).isEqualTo(before);
    }

    @Test
    @DisplayName("거절: 변경 기록 없음, 기준 판 없음·다름, 검사 위반 — 거절된 저장은 판을 만들지 않는다")
    void rejectedSavesCreateNoRevision() {
        service.view();
        assertThatThrownBy(() -> service.save(FrameGraphTest.graph(), " ", 0, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("변경 기록");
        assertThatThrownBy(() -> service.save(FrameGraphTest.graph(), "고침", null, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("baseRev");
        assertThatThrownBy(() -> service.save(FrameGraphTest.graph(), "고침", 3, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("다른 그래프 판이 먼저");
        ObjectNode bad = FrameGraphTest.graph();
        ((ObjectNode) bad.get("nodes").get(0)).put("id", "E1-R99");
        assertThatThrownBy(() -> service.save(bad, "고침", 0, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("지금 프레임 판에 없는 번호");
        assertThat(graphs.revs).hasSize(1);
    }

    @Test
    @DisplayName("단계 2 받아들임: 저장이 거절되면 두 문서 모두 그대로다 — 그래프 판·본문 해시와 프레임 판·시스템 프롬프트")
    void rejectedSavesLeaveBothDocumentsUntouched() {
        service.save(FrameGraphTest.graph(), "주제와 링크를 처음 넣음", 0, null);
        Object hash = current().get("bodyHash");
        FrameworkService.Frame frame = framework.current();
        String prompt = framework.systemPrompt(frame);

        ObjectNode cyclic = FrameGraphTest.graph();
        ((ArrayNode) cyclic.get("links")).addObject().put("from", "E1-R3").put("to", "E1-R4").put("type", "REFINES").putNull("note");
        assertThatThrownBy(() -> service.save(cyclic, "순환을 넣음", 1, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("그래프를 저장하지 않았습니다");
        ObjectNode tension = FrameGraphTest.graph();
        ((ObjectNode) tension.get("links").get(0)).putNull("note");
        assertThatThrownBy(() -> service.save(tension, "조정 문장을 뺌", 1, null)).isInstanceOf(InvalidRequestException.class);

        assertThat(graphs.revs).hasSize(2);
        assertThat(current().get("rev")).isEqualTo(1);
        assertThat(current().get("bodyHash")).isEqualTo(hash);
        assertThat(framework.current().version()).isEqualTo(frame.version());
        assertThat(framework.systemPrompt(framework.current())).isEqualTo(prompt);
    }

    @Test
    @DisplayName("지도 모드로 가는 계좌가 있으면(펼치기 ON + 계좌 지정) 확인 값 없이는 저장하지 않는다(그 계좌의 입력이 바뀌는 저장) — 꺼져 있거나 SHADOW이거나 "
            + "ON이어도 계좌가 NONE이면 확인 값이 필요 없다")
    void savingWhileActivationIsOnNeedsTheBoundaryAck() {
        service.view();
        assertThat(service.activationOn()).isFalse();
        ObjectNode settingsBody = (ObjectNode) store.settings().orElseThrow().body().deepCopy();
        ((ObjectNode) settingsBody.get("kr")).put("frameActivation", "ON");
        settingsBody.put("frameActivation", "SHADOW").put("frameActivationBook", PaperBooks.CLAUDE2);
        store.saveSettings(settingsBody, List.of("kr.frameActivation", "frameActivation", "frameActivationBook"));
        assertThat(service.activationOn()).as("ON이어도 계좌가 NONE이면 모두 SHADOW, 미국은 SHADOW").isFalse();
        assertThat(service.save(FrameGraphTest.graph(), "고침", 0, null).get("rev")).isEqualTo(1);

        ((ObjectNode) settingsBody.get("kr")).put("frameActivationBook", PaperBooks.KR_CLAUDE2);
        store.saveSettings(settingsBody, List.of("kr.frameActivationBook"));
        assertThat(service.activationOn()).isTrue();
        assertThatThrownBy(() -> service.save(FrameGraphTest.graph(), "또 고침", 1, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("boundaryAck");
        assertThat(service.save(FrameGraphTest.graph(), "또 고침", 1, true).get("rev")).isEqualTo(2);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> activation() {
        return (Map<String, Object>) service.view().get("activation");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @Test
    @DisplayName("펼치기 보고(미리보기): 계좌 × 호출 종류마다 전체 로드와 지도 모드의 어림 토큰과 규칙 수 — 빈 그래프면 둘이 같고, 자유 시점 판을 켠 계좌만 "
            + "장중 판단 줄이 있으며, 호출 종류로 내린 규칙은 장중 줄에서만 빠진다. 스위치 값·지정 계좌·예산도 함께 나온다")
    void activationPreviewPerBookAndCall() {
        Map<String, Object> empty = activation();
        assertThat(rows(empty.get("markets"))).extracting(m -> m.get("market") + " " + m.get("mode") + " " + m.get("book"))
                .containsExactly("US OFF NONE", "KR OFF NONE");
        assertThat(empty.get("budget")).isEqualTo(FrameActivation.DEFAULT_BUDGET);
        assertThat(service.view().get("boundaryAckRequired")).isEqualTo(false);
        assertThat(rows(empty.get("preview"))).extracting(r -> r.get("book") + " " + r.get("call"))
                .containsExactly("claude DECISION", "claude2 DECISION", "kr_claude DECISION", "kr_claude2 DECISION");
        assertThat(rows(empty.get("preview"))).allSatisfy(row -> {
            assertThat(row.get("mapTokensEst")).as("빈 그래프 — 지도 모드 글이 전체 로드와 같음").isEqualTo(row.get("fullTokensEst"));
            assertThat(row.get("core")).isEqualTo(6);
            assertThat(row.get("stubs")).isEqualTo(0);
            assertThat(row.get("outOfScope")).isEqualTo(0);
        });

        ObjectNode settingsBody = (ObjectNode) store.settings().orElseThrow().body().deepCopy();
        ObjectNode kr = (ObjectNode) settingsBody.get("kr");
        ((ObjectNode) kr.get("claude")).put("freeTiming", true);
        kr.put("frameActivation", "ON").put("frameActivationBook", PaperBooks.KR_CLAUDE);
        settingsBody.put(FrameActivation.BUDGET_KEY, 0);
        store.saveSettings(settingsBody, List.of("kr.claude.freeTiming", "kr.frameActivation", "kr.frameActivationBook", FrameActivation.BUDGET_KEY));
        ObjectNode graph = FrameGraphTest.graph();           // E6-R1 ON_TRIGGER(E1-R2가 번호로 적음)
        ObjectNode decisionOnly = FrameGraphTest.node("E1-R4", "E1-T1", "CORE");
        decisionOnly.putObject("scope").putArray("markets").add("KR").add("US");
        ((ObjectNode) decisionOnly.get("scope")).putArray("calls").add("DECISION");
        ((tools.jackson.databind.node.ArrayNode) graph.get("nodes")).add(decisionOnly);
        service.save(graph, "장중에서 내린 규칙 하나", 0, true);

        Map<String, Object> view = activation();
        assertThat(service.view().get("boundaryAckRequired")).isEqualTo(true);
        assertThat(rows(view.get("markets")).get(1)).containsEntry("mode", "ON").containsEntry("book", PaperBooks.KR_CLAUDE);
        assertThat(view.get("budget")).isEqualTo(0);
        List<Map<String, Object>> preview = rows(view.get("preview"));
        assertThat(preview).extracting(r -> r.get("book") + " " + r.get("call") + " " + r.get("freeTiming"))
                .containsExactly("claude DECISION false", "claude2 DECISION false", "kr_claude DECISION true", "kr_claude INTRADAY true",
                        "kr_claude2 DECISION false");
        assertThat(service.view().get("unreachableNodes")).as("예산 0으로 잘린 E6-R1도, 결정 호출에만 싣는 E1-R4도 닿을 길은 있음").isEqualTo(List.of());
        Map<String, Object> decision = preview.get(2);
        Map<String, Object> intraday = preview.get(3);
        assertThat(decision).containsEntry("core", 5).containsEntry("linked", 0).containsEntry("cut", 1).containsEntry("stubs", 1)
                .containsEntry("outOfScope", 0);
        assertThat(intraday).containsEntry("core", 4).containsEntry("outOfScope", 1).containsEntry("cut", 1);
        assertThat((int) intraday.get("stubs")).as("예산 0으로 잘린 E6-R1과, 긴장 링크로 닿은 범위 밖 규칙은 없음").isEqualTo(1);
        assertThat((int) decision.get("mapTokensEst")).as("지도 절만큼 더해짐").isGreaterThan((int) decision.get("fullTokensEst") - 40);
    }

    @Test
    @DisplayName("펼치기 보고(미리보기)는 손절 뒤 다시 들어오는 길(ADR 0063)을 켠 계좌2의 결정 호출에만 그 절의 크기를 더한다 — SHADOW와 장중 판단·다른 계좌는 그대로")
    void activationPreviewCountsTheReturnPathSection() {
        ObjectNode settingsBody = (ObjectNode) store.settings().orElseThrow().body().deepCopy();
        settingsBody.put("continuity", true);
        for (String group : List.of("claude", "claude2")) {
            ((ObjectNode) settingsBody.get(group)).put("freeTiming", true);
        }
        ObjectNode claude2 = (ObjectNode) settingsBody.get("claude2");
        Map<String, List<Map<String, Object>>> byMode = new java.util.LinkedHashMap<>();
        for (String mode : List.of("OFF", "SHADOW", "ON")) {
            claude2.put("returnPath", mode);
            store.saveSettings(settingsBody.deepCopy(), List.of(ReturnPath.US_KEY));
            byMode.put(mode, rows(activation().get("preview")));
        }

        assertThat(byMode.get("SHADOW")).isEqualTo(byMode.get("OFF"));
        int section = FrameworkService.tokensEst(ClaudePrompts.RETURN_PATH_SECTION);
        for (int i = 0; i < byMode.get("OFF").size(); i++) {
            Map<String, Object> off = byMode.get("OFF").get(i);
            Map<String, Object> on = byMode.get("ON").get(i);
            boolean second = PaperBooks.CLAUDE2.equals(off.get("book")) && "DECISION".equals(off.get("call"));
            for (String size : List.of("fullTokensEst", "mapTokensEst")) {
                assertThat((int) on.get(size) - (int) off.get(size)).as(off.get("book") + " " + off.get("call") + " " + size)
                        .isBetween(second ? section - 1 : 0, second ? section + 1 : 0);
            }
        }
    }

    @Test
    @DisplayName("펼치기 보고(그림자 기록): 계좌 × 호출 종류마다 결정 수·근거를 적은 결정 수·적힌 번호 수와 지도 모드였어도 전문이었을 수 — 그 결정이 본 "
            + "그래프 판으로 판정하고, 전문이 아니었을 번호를 횟수와 함께 낸다. 계산에 실패한 기록(call 없음)은 세지 않는다")
    void activationShadowRecall() {
        assertThat(((Map<?, ?>) activation().get("shadow")).get("records")).isEqualTo(0);
        ObjectNode graph = FrameGraphTest.graph();           // rev 1: E6-R1 ON_TRIGGER
        ObjectNode decisionOnly = FrameGraphTest.node("E1-R4", "E1-T1", "CORE");
        decisionOnly.putObject("scope").putArray("markets").add("KR").add("US");
        ((ObjectNode) decisionOnly.get("scope")).putArray("calls").add("DECISION");
        ((tools.jackson.databind.node.ArrayNode) graph.get("nodes")).add(decisionOnly);
        service.save(graph, "장중에서 내린 규칙 하나", 0, null);
        ObjectNode shadowDecision = MAPPER.createObjectNode().put("mode", "SHADOW").put("call", "DECISION");
        ObjectNode shadowIntraday = MAPPER.createObjectNode().put("mode", "SHADOW").put("call", "INTRADAY");
        ObjectNode failed = MAPPER.createObjectNode().put("mode", "SHADOW");
        FrameGraphStore.Ref linked = new FrameGraphStore.Ref("E6-R1", "LINKED", "");
        // 결정 1: 원칙·CORE·연결로 실린 규칙·결정 호출에만 싣는 규칙을 적음 — 모두 전문. 같은 번호의 종목별 줄은 한 번만 셈.
        graphs.records.add(new FrameGraphStore.FrameRecord(11, PaperBooks.KR_CLAUDE, 1, shadowDecision, List.of(linked,
                new FrameGraphStore.Ref("P1", "CITED", ""), new FrameGraphStore.Ref("E1-R1", "CITED", ""),
                new FrameGraphStore.Ref("E1-R1", "CITED", "005930"), new FrameGraphStore.Ref("E6-R1", "CITED", ""),
                new FrameGraphStore.Ref("E1-R4", "CITED", ""))));
        // 결정 2: 연결로 실리지 않은 ON_TRIGGER 규칙을 적음 — 전문이 아니었음.
        graphs.records.add(new FrameGraphStore.FrameRecord(12, PaperBooks.KR_CLAUDE, 1, shadowDecision, List.of(
                new FrameGraphStore.Ref("E6-R1", "CITED", ""), new FrameGraphStore.Ref("E1-R2", "CITED", ""))));
        // 결정 3: 근거를 적지 않음(인용 칸이 없는 판).
        graphs.records.add(new FrameGraphStore.FrameRecord(13, PaperBooks.KR_CLAUDE, 1, shadowDecision, List.of(linked)));
        // 장중 판단: 결정 호출에만 싣는 규칙은 전문이 아님. 그래프 판 0(빈 문서)으로 본 기록은 모든 규칙이 전문.
        graphs.records.add(new FrameGraphStore.FrameRecord(14, PaperBooks.KR_CLAUDE, 1, shadowIntraday, List.of(
                new FrameGraphStore.Ref("E1-R4", "CITED", ""))));
        graphs.records.add(new FrameGraphStore.FrameRecord(15, PaperBooks.KR_CLAUDE, 0, shadowIntraday, List.of(
                new FrameGraphStore.Ref("E1-R4", "CITED", ""), new FrameGraphStore.Ref("E6-R1", "CITED", ""))));
        graphs.records.add(new FrameGraphStore.FrameRecord(16, PaperBooks.CLAUDE2, null, failed, List.of()));

        Map<?, ?> shadow = (Map<?, ?>) activation().get("shadow");
        assertThat(shadow.get("records")).isEqualTo(6);
        assertThat(shadow.get("limit")).isEqualTo(FrameGraphService.SHADOW_RECORDS);
        List<Map<String, Object>> rows = rows(shadow.get("rows"));
        assertThat(rows).extracting(r -> r.get("book") + " " + r.get("call")).containsExactly("kr_claude DECISION", "kr_claude INTRADAY");
        assertThat(rows.get(0)).containsEntry("decisions", 3).containsEntry("citingDecisions", 2).containsEntry("cited", 6)
                .containsEntry("covered", 5);
        assertThat(rows.get(0).get("uncovered").toString()).isEqualTo("[{node=E6-R1, count=1}]");
        assertThat(rows.get(1)).containsEntry("decisions", 2).containsEntry("citingDecisions", 2).containsEntry("cited", 3)
                .containsEntry("covered", 2);
        assertThat(rows.get(1).get("uncovered").toString()).isEqualTo("[{node=E1-R4, count=1}]");
    }

    @Test
    @DisplayName("노드 없는 번호(unmappedNodes): 프레임 판이 올라 규칙이 더해지면 그 번호가 나오고 그래프 기준 판은 그대로 — 그래프에 노드를 더하면 빈 목록, 렌더링은 내내 같다")
    void unmappedNodesFollowTheFrameAndTheGraph() {
        ObjectNode full = FrameGraphTest.graph();
        ArrayNode nodes = (ArrayNode) full.get("nodes");
        for (String id : List.of("P2", "E1-R2", "E1-R3", "E1-R4", "E6-R2")) {
            nodes.add(FrameGraphTest.node(id, null, "CORE"));
        }
        assertThat((List<?>) service.view().get("unmappedNodes")).as("빈 그래프는 본문의 모든 번호").hasSize(8);
        service.save(full, "모든 번호에 노드", 0, null);
        assertThat((List<?>) service.view().get("unmappedNodes")).isEmpty();

        // 프레임 판이 오름(규칙 하나 추가) — 그래프는 따라가지 않습니다(지워진 것이 없어 그래프 판도 그대로).
        int frameVersion = framework.current().version();
        ObjectNode grown = FrameGraphTest.frame().put("status", "USER");
        ((ArrayNode) grown.get("engines").get(5).get("rules")).addObject().put("id", "E6-R3").put("text", "합성 규칙 사.");
        framework.save(grown, "E6-R3을 더함", frameVersion);
        String rendered = framework.systemPrompt(framework.current());

        Map<String, Object> view = service.view();
        assertThat(view.get("frameVersion")).isEqualTo(frameVersion + 1);
        assertThat(current().get("rev")).isEqualTo(1);
        assertThat(current().get("baseVersion")).as("그래프 기준 판은 저장한 때의 프레임 판").isEqualTo(frameVersion);
        assertThat(view.get("unmappedNodes")).isEqualTo(List.of("E6-R3"));

        // 그래프에 그 노드를 더하면 맞춰집니다 — 프레임 판과 시스템 프롬프트는 글자 그대로.
        nodes.add(FrameGraphTest.node("E6-R3", null, "CORE"));
        service.save(full, "E6-R3 노드", 1, null);
        view = service.view();
        assertThat((List<?>) view.get("unmappedNodes")).isEmpty();
        assertThat(current().get("baseVersion")).isEqualTo(frameVersion + 1);
        assertThat(framework.current().version()).isEqualTo(frameVersion + 1);
        assertThat(framework.systemPrompt(framework.current())).isEqualTo(rendered);
    }

    @Test
    @DisplayName("QA-1134: 조건부로 내린 규칙을 번호로 부르던 문장이 프레임 판이 올라 사라지면 그 번호가 unreachableNodes에 나온다 — 그래프 판은 그대로라 "
            + "저장 검사도 지워진 노드 정리도 이 변화를 보지 않는다")
    void aRuleWhoseOnlyMentionIsGoneIsReportedAsUnreachable() {
        service.save(FrameGraphTest.graph(), "E6-R1은 ON_TRIGGER — E1-R2의 문장이 번호로 부름", 0, null);
        assertThat(service.view().get("unreachableNodes")).as("부르는 문장이 있으면 연결로 실림").isEqualTo(List.of());

        ObjectNode silent = FrameGraphTest.frame().put("status", "USER");
        ((ObjectNode) silent.get("engines").get(0).get("rules").get(1)).put("text", "합성 규칙 나(E1-R1 보강).");
        framework.save(silent, "E1-R2의 문장에서 E6-R1~E6-R2를 뺌", framework.current().version());

        Map<String, Object> view = service.view();
        assertThat(current().get("rev")).as("지워진 번호가 없어 그래프 판은 그대로").isEqualTo(1);
        assertThat(view.get("unmappedNodes")).as("노드는 있으므로 어긋남 줄로는 알 수 없음").isEqualTo(List.of("P2", "E1-R2", "E1-R3", "E1-R4", "E6-R2"));
        assertThat(view.get("unreachableNodes")).isEqualTo(List.of("E6-R1"));
    }

    @Test
    @DisplayName("QA-1134: 조건부로 내린 두 규칙을 서로만 이으면 저장 검사는 지나지만(들어오는 링크가 있음) 어느 호출에도 전문으로 실리지 않는다 — 둘 다 unreachableNodes에 "
            + "본문 순서로 나온다")
    void twoLoweredRulesLinkedOnlyToEachOtherAreReportedAsUnreachable() {
        ObjectNode graph = FrameGraph.empty(MAPPER, 0);
        ArrayNode nodes = (ArrayNode) graph.get("nodes");
        nodes.add(FrameGraphTest.node("E1-R4", null, "ON_TRIGGER"));
        nodes.add(FrameGraphTest.node("E1-R3", null, "ON_TRIGGER"));
        ((ArrayNode) graph.get("links")).addObject().put("from", "E1-R4").put("to", "E1-R3").put("type", "TENSION").put("note", "합성 조정 문장");

        assertThat(service.save(graph, "서로만 이은 두 규칙", 0, null).get("ok")).as("저장 검사는 조이지 않음").isEqualTo(true);

        assertThat(service.view().get("unreachableNodes")).isEqualTo(List.of("E1-R3", "E1-R4"));
    }

    @Test
    @DisplayName("그래프 표가 없는 DB(V48 전): 보기는 graphReady:false로 답하고 저장은 ok:false — 프레임 저장은 그대로 된다")
    void withoutTheTablesOnlyTheGraphIsOff() {
        graphs.ready = false;

        Map<String, Object> view = service.view();
        assertThat(view.get("available")).isEqualTo(true);
        assertThat(view.get("graphReady")).isEqualTo(false);
        assertThat(view.get("current")).isNull();
        assertThat((List<?>) view.get("unmappedNodes")).as("그래프 판이 없으면 어긋남도 세지 않음").isEmpty();
        assertThat((List<?>) view.get("unreachableNodes")).as("그래프 판이 없으면 모두 전체 로드").isEmpty();
        assertThat(service.save(FrameGraphTest.graph(), "고침", 0, null)).containsEntry("ok", false).containsEntry("graphReady", false);
        ObjectNode next = FrameGraphTest.frame().put("status", "USER");
        assertThat(framework.save(next, "그대로 다시 저장", framework.current().version()).get("ok")).isEqualTo(true);
    }

    @Test
    @DisplayName("프레임 판이 올라 규칙이 지워지면 그 노드와 닿은 링크를 뺀 그래프 판이 함께 생기고, 지워진 것이 없으면 그래프 판은 그대로다")
    void removingARuleFromTheFrameworkPrunesTheGraph() {
        service.save(FrameGraphTest.graph(), "주제와 링크", 0, null);
        int frameVersion = framework.current().version();

        ObjectNode same = FrameGraphTest.frame().put("status", "USER");
        ((ObjectNode) same.get("principles").get(0)).put("text", "합성 원칙 하나(고침).");
        framework.save(same, "문장만 고침", frameVersion);
        assertThat(graphs.revs.lastKey()).as("지워진 노드가 없으면 그래프 판은 그대로").isEqualTo(1);

        ObjectNode shrunk = same.deepCopy();
        ((ArrayNode) shrunk.get("engines").get(5).get("rules")).remove(1);        // E6-R2를 지움 — 긴장 링크의 한쪽
        framework.save(shrunk, "E6-R2를 지움", frameVersion + 1);

        assertThat(graphs.revs.lastKey()).isEqualTo(2);
        JsonNode body = graphs.revs.lastEntry().getValue().body();
        assertThat(body.get("baseVersion").asInt()).isEqualTo(frameVersion + 2);
        assertThat(body.get("links")).hasSize(1);
        assertThat(graphs.revs.lastEntry().getValue().changelog()).contains("지워진 노드");
    }
}
