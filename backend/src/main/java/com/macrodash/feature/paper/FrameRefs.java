package com.macrodash.feature.paper;

import com.macrodash.store.FrameGraphStore;
import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 결정 응답의 규칙 인용 칸(ADR 0057 — 스위치 {@code kr.frameRefs}, 기본 꺼짐). 켠 한국 Claude 계좌의 정기·수동 결정은 응답에 근거로 쓴 프레임의
 * 원칙·규칙 번호를 적습니다({@code frameRefs} — 결정 전체, {@code orders[].ruleRefs} — 그 주문). 코드는 그 번호를 기록만 합니다 — 주문을 내거나
 * 막지 않고, 검증기·장부·하드 규칙은 그대로입니다.
 *
 * <p><b>무엇을 재나</b>: 어느 규칙이 눈에 띄게 쓰이는가입니다. 인용은 모델이 스스로 적은 것이라, 적히지 않은 규칙이 결정에 작용하지 않았다는
 * 뜻은 아닙니다(명세 §8의 한계).
 *
 * <p><b>범위</b>: 판단 이어받기(ADR 0038)를 켠 한국 계좌의 결정 호출뿐입니다 — 이어받기 판 스키마({@code kr-decision-ft3})에 두 칸을 더한
 * {@code kr-decision-ft4}를 씁니다. 장중 판단·주간 복기·브리핑과 미국 계좌는 그대로입니다. 끈 판은 프롬프트·스키마·패킷이 바이트까지 그대로입니다.
 */
final class FrameRefs {

    private FrameRefs() {
    }

    static final String KR_KEY = "kr.frameRefs";
    /** 이 키가 생기기 전 행·빈 본문의 값. */
    static final boolean DEFAULT = false;
    /** 이어받기 판에 인용 칸을 더한 한국 결정 응답 스키마. */
    static final String KR_SCHEMA_RESOURCE = "paper/kr-decision-ft4.schema.json";
    static final String FIELD = "frameRefs";
    static final String ORDER_FIELD = "ruleRefs";
    static final String ROLE_CITED = "CITED";
    /**
     * 한 결정에서 기록하는 인용 줄의 상한 — 스키마에는 개수·길이 제한을 두지 않습니다(검사에서 걸리면 결정 전체가 형식 오류가 되므로 — 인용 때문에
     * 결정을 버리지 않음). 이 수를 넘는 줄과 길이 {@value #MAX_ID_CHARS}자를 넘는 글은 기록하지 않고 버린 수만 남깁니다.
     */
    static final int MAX_REFS = 60;
    static final int MAX_ID_CHARS = 12;
    /** 전체 로드로 낸 결정의 기록 표시({@code frame_activation.mode}). */
    static final String MODE_FULL = "FULL";

    /** 그 프로필의 결정이 이 판인가 — 한국 자유 시점 판이고, 판단 이어받기와 이 스위치가 모두 켜짐. */
    static boolean on(ClaudeBookProfile profile, JsonNode settingsBody) {
        if (profile == null || !profile.freeTiming() || !Continuity.korea(profile) || !Continuity.on(profile, settingsBody)) {
            return false;
        }
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, KR_KEY);
        return value != null && value.isBoolean() ? value.booleanValue() : DEFAULT;
    }

    /** 응답에서 읽은 인용 — 본문에 있는 번호의 기록 줄과, 본문에 없어 버린 글. */
    record Cited(List<FrameGraphStore.Ref> refs, List<String> unknown, int dropped) {
    }

    /**
     * 응답의 인용 칸을 읽습니다. 본문({@code frameBody})에 없는 번호는 형식 오류로 치지 않고 {@code unknown}에 모읍니다(인용 오타로 결정을 버리지
     * 않음). 같은 (번호, 종목)은 한 줄입니다.
     *
     * @return 응답에 인용 칸이 없으면(끈 판) null
     */
    static Cited read(JsonNode response, JsonNode frameBody) {
        if (response == null || !response.has(FIELD)) {
            return null;
        }
        Set<String> known = FrameGraph.sentences(frameBody).keySet();
        Set<FrameGraphStore.Ref> refs = new LinkedHashSet<>();
        Set<String> unknown = new LinkedHashSet<>();
        collect(response.get(FIELD), "", known, refs, unknown);
        for (JsonNode order : Json.array(response, "orders")) {
            String ticker = Json.asText(order, "ticker");
            collect(order.get(ORDER_FIELD), ticker == null ? "" : ticker, known, refs, unknown);
        }
        List<FrameGraphStore.Ref> kept = new ArrayList<>(refs);
        int dropped = Math.max(0, kept.size() - MAX_REFS);
        return new Cited(kept.subList(0, kept.size() - dropped), new ArrayList<>(unknown), dropped);
    }

    private static void collect(JsonNode list, String ticker, Set<String> known, Set<FrameGraphStore.Ref> refs, Set<String> unknown) {
        if (list == null || !list.isArray()) {
            return;
        }
        for (JsonNode item : list) {
            String id = item.isString() ? item.asString().strip() : "";
            if (known.contains(id)) {
                refs.add(new FrameGraphStore.Ref(id, ROLE_CITED, ticker));
            } else if (!id.isEmpty() && unknown.size() < MAX_REFS) {
                unknown.add(id.length() > MAX_ID_CHARS ? id.substring(0, MAX_ID_CHARS) + "…" : id);
            }
        }
    }

    /** 결정 행에 남기는 기록({@code frame_activation}) — 전체 로드로 낸 결정이라 펼친 것은 없고 버린 인용만 적습니다. */
    static ObjectNode activation(ObjectMapper mapper, Cited cited) {
        ObjectNode out = mapper.createObjectNode();
        out.put("mode", MODE_FULL);
        ArrayNode unknown = out.putArray("unknownRefs");
        cited.unknown().forEach(unknown::add);
        if (cited.dropped() > 0) {
            out.put("droppedRefs", cited.dropped());
        }
        return out;
    }
}
