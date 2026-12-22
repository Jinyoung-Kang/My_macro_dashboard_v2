package com.macrodash.store;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/** 판정 기록의 입력 기준일 문자열 — DB 없이 도는 부분(저장은 {@link RegimeLogStoreDbTest}). */
class RegimeLogStoreTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static String stamp(String json) {
        return RegimeLogStore.inputStamp(MAPPER.readTree(json));
    }

    @Test
    @DisplayName("입력 기준일을 이름 순으로 잇는다 — 값이 바뀌어도 기준일이 같으면 같은 문자열, 기준일을 모르는 입력은 뺀다")
    void joinsAsOfDatesByName() {
        assertThat(stamp("""
                {"nfci":{"value":-0.4,"asOf":"2026-10-02"},"hyOas":{"value":2.8,"asOf":"2026-10-08"},
                 "liquidity4w":{"value":null,"asOf":null},"curve10y3m":{"value":0.4}}
                """)).isEqualTo("hyOas=2026-10-08;nfci=2026-10-02;");
        assertThat(stamp("{\"nfci\":{\"value\":9,\"asOf\":\"2026-10-02\"}}")).isEqualTo("nfci=2026-10-02;");
    }

    @Test
    @DisplayName("기준일이 하나도 없으면 null — 빈 문자열이면 '직전과 같은 입력'으로 읽혀 날을 세지 않게 된다")
    void nullWhenNothingIsKnown() {
        assertThat(RegimeLogStore.inputStamp(null)).isNull();
        assertThat(stamp("null")).isNull();
        assertThat(stamp("[]")).isNull();
        assertThat(stamp("{}")).isNull();
        assertThat(stamp("{\"nfci\":{\"value\":1,\"asOf\":null},\"hyOas\":3}")).isNull();
    }
}
