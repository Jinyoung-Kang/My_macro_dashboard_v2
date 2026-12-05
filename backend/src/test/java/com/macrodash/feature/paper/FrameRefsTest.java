package com.macrodash.feature.paper;

import com.macrodash.Golden;
import com.macrodash.store.FrameGraphStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 결정 응답의 규칙 인용 칸(ADR 0057 — 스위치 {@code kr.frameRefs}) — 스위치 조건, 스키마가 이어받기 판에 두 칸만 더한 것임, 고정 문단의 절이 결정
 * 호출에만 붙음(끈 판·장중 판단은 글자 그대로), 응답에서 인용을 읽는 규칙. 글은 합성입니다.
 */
class FrameRefsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static ObjectNode settings(boolean continuity, boolean frameRefs) {
        ObjectNode body = MAPPER.createObjectNode();
        ObjectNode kr = body.putObject("kr");
        kr.put("continuity", continuity).put("frameRefs", frameRefs);
        kr.putObject("claude").put("freeTiming", true);
        kr.putObject("claude2").put("freeTiming", true);
        body.put("continuity", true).put("frameRefs", true);          // 미국 키는 없음 — 있어도 읽지 않음
        return body;
    }

    private static JsonNode schema(String resource) throws Exception {
        try (InputStream in = FrameRefsTest.class.getResourceAsStream("/" + resource)) {
            return MAPPER.readTree(in);
        }
    }

    @Test
    @DisplayName("스위치: 한국 자유 시점 판이고 판단 이어받기와 kr.frameRefs가 모두 켜졌을 때만 — 미국·끈 판·이어받기 꺼짐·글자 값은 꺼짐")
    void onlyKoreanFreeTimingWithContinuity() {
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE_FT, settings(true, true))).isTrue();
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE2_FT, settings(true, true))).isTrue();
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE_FT, settings(false, true))).as("이어받기 꺼짐").isFalse();
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE_FT, settings(true, false))).isFalse();
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE, settings(true, true))).as("끈 판").isFalse();
        assertThat(FrameRefs.on(ClaudeBookProfile.US_CLAUDE_FT, settings(true, true))).as("미국").isFalse();
        ObjectNode text = settings(true, true);
        ((ObjectNode) text.get("kr")).put("frameRefs", "true");
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE_FT, text)).isFalse();
        assertThat(FrameRefs.on(ClaudeBookProfile.KR_CLAUDE_FT, null)).isFalse();
        assertThat(FrameRefs.DEFAULT).isFalse();
    }

    @Test
    @DisplayName("응답 스키마: 인용 판(ft4)은 이어받기 판(ft3)에 frameRefs와 orders[].ruleRefs 두 칸만 더한 것 — 둘 다 필수 문자열 배열이고 개수·길이 제한이 없다")
    void schemaAddsExactlyTwoFields() throws Exception {
        ObjectNode base = (ObjectNode) schema(ClaudeDecisionPipeline.KR_CONTINUITY_SCHEMA_RESOURCE);
        ObjectNode extended = (ObjectNode) schema(FrameRefs.KR_SCHEMA_RESOURCE);
        JsonNode list = MAPPER.readTree("{\"type\":\"array\",\"items\":{\"type\":\"string\"}}");
        ObjectNode properties = (ObjectNode) extended.get("properties");
        ObjectNode order = (ObjectNode) properties.get("orders").get("items");

        assertThat(properties.get(FrameRefs.FIELD)).as("인용 때문에 결정이 형식 오류가 되지 않게 제한 없음").isEqualTo(list);
        assertThat(order.get("properties").get(FrameRefs.ORDER_FIELD)).isEqualTo(list);
        assertThat(names(extended.get("required"))).endsWith(FrameRefs.FIELD);
        assertThat(names(order.get("required"))).endsWith(FrameRefs.ORDER_FIELD);

        properties.remove(FrameRefs.FIELD);
        ((ObjectNode) order.get("properties")).remove(FrameRefs.ORDER_FIELD);
        remove(extended, FrameRefs.FIELD);
        remove(order, FrameRefs.ORDER_FIELD);
        assertThat(extended).as("두 칸을 빼면 이어받기 판 스키마").isEqualTo(base);
        assertThat(StructuredSchema.load(FrameRefs.KR_SCHEMA_RESOURCE).forApi()).isNotEmpty();
    }

    private static List<String> names(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(item -> out.add(item.asString()));
        return out;
    }

    private static void remove(ObjectNode holder, String name) {
        List<String> kept = names(holder.get("required"));
        kept.remove(name);
        holder.set("required", MAPPER.valueToTree(kept));
    }

    @Test
    @DisplayName("고정 문단: 인용 절은 스위치를 켠 한국 결정 호출에만 출력 절 바로 앞에 붙는다 — 끈 판·장중 판단(결정 호출이 아님)·미국은 글자 그대로")
    void sectionAppearsOnlyOnDecisionCallsWhenOn() {
        JsonNode frame = FrameworkService.interimBody(MAPPER);
        ObjectNode on = settings(true, true);
        ObjectNode off = settings(true, false);
        for (ClaudeBookProfile profile : List.of(ClaudeBookProfile.KR_CLAUDE_FT, ClaudeBookProfile.KR_CLAUDE2_FT)) {
            String base = FrameworkService.render(profile, frame, 0, off, true);
            String decision = FrameworkService.render(profile, frame, 0, on, true);

            assertThat(FrameworkService.render(profile, frame, 0, on, false)).as(profile.code() + " — 장중 판단은 그대로").isEqualTo(base);
            assertThat(FrameworkService.render(profile, frame, 0, on)).as("결정 호출 표시가 없으면 그대로").isEqualTo(base);
            assertThat(decision).isNotEqualTo(base).contains(ClaudePrompts.FRAME_REFS_SECTION.strip());
            assertThat(decision.replace(ClaudePrompts.FRAME_REFS_SECTION, "")).as("절 하나만 더한 글").isEqualTo(base);
            assertThat(decision.indexOf("## 근거로 쓴 원칙·규칙 번호(고정)")).as("출력 절 바로 앞")
                    .isEqualTo(decision.indexOf(ClaudePrompts.OUTPUT_HEADER) - ClaudePrompts.FRAME_REFS_SECTION.length())
                    .isGreaterThan(decision.indexOf("## 이어받기(고정)"));
        }
        assertThat(FrameworkService.render(ClaudeBookProfile.US_CLAUDE_FT, frame, 0, on, true)).as("미국은 스위치가 없음")
                .isEqualTo(FrameworkService.render(ClaudeBookProfile.US_CLAUDE_FT, frame, 0, off, true));
        assertThat(ClaudePrompts.FRAME_REFS_SECTION).contains("frameRefs").contains("ruleRefs").contains("쓴 것이 없으면 빈 목록");
        Golden.assertMatches("render-kr-ft-claude2-v0-frame-refs.txt",
                FrameworkService.render(ClaudeBookProfile.KR_CLAUDE2_FT, frame, 0, on, true));
    }

    @Test
    @DisplayName("응답 읽기: 본문에 있는 번호만 기록 줄이 되고(결정 전체는 빈 종목, 주문은 그 종목), 없는 번호·빈 글은 버려 따로 적으며, 같은 줄은 한 번 — 칸이 없으면 null")
    void readsCitationsAndSetsAsideUnknownOnes() throws Exception {
        JsonNode frame = FrameGraphTest.frame();
        JsonNode response = MAPPER.readTree("""
                {"frameRefs":["P1","E1-R2","E1-R2"," E6-R1 ","E9-R9","","규칙 없음 — 아주 긴 글자"],
                 "orders":[{"ticker":"005930","ruleRefs":["E1-R2","E1-R77"]},{"ticker":"000660","ruleRefs":[]}]}""");

        FrameRefs.Cited cited = FrameRefs.read(response, frame);

        assertThat(cited.refs()).containsExactly(new FrameGraphStore.Ref("P1", "CITED", ""), new FrameGraphStore.Ref("E1-R2", "CITED", ""),
                new FrameGraphStore.Ref("E6-R1", "CITED", ""), new FrameGraphStore.Ref("E1-R2", "CITED", "005930"));
        assertThat(cited.unknown()).containsExactly("E9-R9", "규칙 없음 — 아주 긴…", "E1-R77");
        assertThat(cited.dropped()).isZero();
        JsonNode activation = FrameRefs.activation(MAPPER, cited);
        assertThat(activation.get("mode").asString()).isEqualTo("FULL");
        assertThat(activation.get("unknownRefs")).hasSize(3);
        assertThat(activation.has("droppedRefs")).isFalse();
        assertThat(FrameRefs.read(MAPPER.readTree("{\"orders\":[]}"), frame)).as("끈 판의 응답").isNull();
        assertThat(FrameRefs.read(MAPPER.readTree("{\"frameRefs\":[]}"), frame).refs()).isEmpty();
    }
}
