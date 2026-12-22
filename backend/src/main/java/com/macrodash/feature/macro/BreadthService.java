package com.macrodash.feature.macro;

import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 시장 폭 — S&amp;P 500 종목 가운데 20·50·200일선 위에 있는 비율(운영자 화면 전용, ADR 0061). 모의 매매 패킷·AI 입력은 읽지 않습니다.
 *
 * <p><b>지금은 자리입니다</b> — 저장본({@code Datasets.SNAP_US_BREADTH})을 읽는 코드가 아직 없어 늘 '자료 없음'입니다. 읽을 때도 수집을 요청하지
 * 않는 읽기({@code StoreReader.readStored})만 씁니다({@link EconCalendarService}와 같은 까닭).
 */
@Service
public class BreadthService {

    public Map<String, Object> breadth() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", false);
        out.put("reason", "아직 자료가 없습니다.");
        return out;
    }
}
