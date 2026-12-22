package com.macrodash.feature.macro;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import com.macrodash.support.Json;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 금리 경로 — 연방기금선물 종가에서 {@code 100 − 종가}로 계산한 달마다의 평균 실효금리(운영자 화면 전용, ADR 0061). 확률도 연준의 예측도 아닙니다.
 * 모의 매매 패킷·AI 입력은 읽지 않습니다.
 *
 * <p>계산은 수집기가 저장할 때 하고 여기서는 저장본({@link Datasets#SNAP_FED_FUNDS_FUTURES})을 <b>읽기만</b> 합니다. 화면 조회가 수집을 일으키지 않게
 * {@link StoreReader#readStored}만 씁니다.
 */
@Service
public class RatePathService {

    private final StoreReader store;

    public RatePathService(StoreReader store) {
        this.store = store;
    }

    /** @return {@code available}·{@code reason}, 자료가 있으면 수집 시각과 저장본의 칸 그대로(없는 값은 null) */
    public Map<String, Object> ratePath() {
        Optional<Snapshot> snapshot = store.readStored(Datasets.SNAP_FED_FUNDS_FUTURES);
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode payload = snapshot.map(Snapshot::payload).orElse(null);
        if (Json.array(payload, "months").isEmpty()) {
            out.put("available", false);
            out.put("reason", "아직 자료가 없습니다.");
            return out;
        }
        out.put("available", true);
        out.put("reason", null);
        snapshot.get().putFreshness(out);
        out.put("source", Json.asText(payload, "source"));
        out.put("session", Json.asText(payload, "session"));
        out.put("policy", payload.get("policy"));
        out.put("months", payload.get("months"));
        return out;
    }
}
