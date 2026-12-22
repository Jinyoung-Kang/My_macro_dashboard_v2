package com.macrodash.feature.macro;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 시장 폭·금리 경로의 자리(ADR 0061, 계약 커밋) — 만들기 전에는 '자료 없음'과 까닭만 답하고 숫자를 싣지 않습니다. */
class BreadthRatePathSkeletonTest {

    @Test
    @DisplayName("두 경로 모두 available:false와 까닭뿐이다")
    void answersWithoutNumbers() {
        for (Map<String, Object> body : List.of(new BreadthController(new BreadthService()).breadth(),
                new RatePathController(new RatePathService()).ratePath())) {
            assertThat(body).containsOnlyKeys("available", "reason").containsEntry("available", false);
            assertThat(body.get("reason")).asString().isNotBlank();
        }
    }
}
