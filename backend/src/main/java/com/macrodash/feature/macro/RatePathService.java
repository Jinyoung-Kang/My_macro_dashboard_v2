package com.macrodash.feature.macro;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 금리 경로 — 연방기금선물 종가에서 {@code 100 − 종가}로 계산한 달마다의 평균 실효금리(운영자 화면 전용, ADR 0061). 확률도 연준의 예측도 아닙니다.
 * 모의 매매 패킷·AI 입력은 읽지 않습니다.
 *
 * <p><b>지금은 자리입니다</b> — 저장본({@code Datasets.SNAP_FED_FUNDS_FUTURES})을 읽는 코드가 아직 없어 늘 '자료 없음'입니다. 읽을 때도 수집을
 * 요청하지 않는 읽기({@code StoreReader.readStored})만 씁니다.
 */
@Service
public class RatePathService {

    public Map<String, Object> ratePath() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", false);
        out.put("reason", "아직 자료가 없습니다.");
        return out;
    }
}
