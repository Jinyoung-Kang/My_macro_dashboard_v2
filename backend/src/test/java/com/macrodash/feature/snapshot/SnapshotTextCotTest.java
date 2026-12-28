package com.macrodash.feature.snapshot;

import com.macrodash.feature.institution.Sec13FService;
import com.macrodash.feature.macro.LiquidityService;
import com.macrodash.feature.macro.MacroService;
import com.macrodash.feature.macro.SectorService;
import com.macrodash.feature.positioning.CotService;
import com.macrodash.feature.positioning.KrFlowsService;
import com.macrodash.feature.positioning.KrxService;
import com.macrodash.feature.positioning.RadarService;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 원본 텍스트(AI 리포트·문답의 입력, 복사용)의 투기세력(COT) 구간. */
class SnapshotTextCotTest {

    @Test
    @Disabled("QA-1167 재현 — 기준일부터 센 날 수를 '8일 전 공시'라고 적는다")
    @DisplayName("QA-1167: 기준일부터 센 날 수는 '공시'가 아니라 '지남'으로 적는다")
    void daysSinceTheReportDateAreNotCalledThePublication() {
        // 2026-12-21(월) 기준분은 12-23(수)에 공시됐습니다. 12-29에 기준일부터는 8일, 공시부터는 6일입니다.
        Map<String, Object> gold = new LinkedHashMap<>();
        gold.put("asset", "금");
        gold.put("available", true);
        gold.put("date", "2026-12-21");
        gold.put("ageDays", 8L);
        CotService cot = mock(CotService.class);
        when(cot.overview()).thenReturn(Map.of("available", true, "assets", List.of(gold)));

        String text = new SnapshotTextService(
                mock(MacroService.class), mock(LiquidityService.class), mock(SectorService.class),
                cot, mock(KrxService.class), mock(RadarService.class),
                mock(Sec13FService.class), mock(KrFlowsService.class)).fullText();

        assertThat(text).contains("- 금 (기준일 2026-12-21, 8일 지남)\n");
        assertThat(text).doesNotContain("일 전 공시");
    }
}
