package com.macrodash.feature.paper;

import com.macrodash.feature.ai.AiService;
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
    @DisplayName("펼치기를 ON으로 켠 시장이 있으면 확인 값 없이는 저장하지 않는다(그 계좌의 입력이 바뀌는 저장) — 꺼져 있으면 확인 값이 필요 없다")
    void savingWhileActivationIsOnNeedsTheBoundaryAck() {
        service.view();
        assertThat(service.activationOn()).isFalse();
        ObjectNode settingsBody = (ObjectNode) store.settings().orElseThrow().body().deepCopy();
        ((ObjectNode) settingsBody.get("kr")).put("frameActivation", "ON");
        store.saveSettings(settingsBody, List.of("kr.frameActivation"));

        assertThat(service.activationOn()).isTrue();
        assertThatThrownBy(() -> service.save(FrameGraphTest.graph(), "고침", 0, null)).isInstanceOf(InvalidRequestException.class)
                .hasMessageContaining("boundaryAck");
        assertThat(service.save(FrameGraphTest.graph(), "고침", 0, true).get("rev")).isEqualTo(1);
    }

    @Test
    @DisplayName("그래프 표가 없는 DB(V48 전): 보기는 graphReady:false로 답하고 저장은 ok:false — 프레임 저장은 그대로 된다")
    void withoutTheTablesOnlyTheGraphIsOff() {
        graphs.ready = false;

        Map<String, Object> view = service.view();
        assertThat(view.get("available")).isEqualTo(true);
        assertThat(view.get("graphReady")).isEqualTo(false);
        assertThat(view.get("current")).isNull();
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
