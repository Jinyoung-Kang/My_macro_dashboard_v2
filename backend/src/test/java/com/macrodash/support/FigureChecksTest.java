package com.macrodash.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.macrodash.analytics.FigureCheck;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FigureChecksTest {

    @Test
    @DisplayName("결과를 정해진 칸 이름과 차례로 바꾼다")
    void mapsEveryField() {
        FigureCheck.Result result = new FigureCheck.Result(40, 24, 21, 1, 16, 2,
                List.of(new FigureCheck.Missing("3.85%", FigureCheck.Reason.NOT_FOUND, 0),
                        new FigureCheck.Missing("+1,240", FigureCheck.Reason.SIGN, null)), 3, true);

        Map<String, Object> view = FigureChecks.view("시험", () -> result);

        assertThat(view.keySet()).containsExactly("version", "total", "checked", "matched", "computed", "notChecked", "missingTotal", "missing",
                "aiWrittenOnly", "truncated");
        assertThat(view).containsEntry("version", 1).containsEntry("total", 40).containsEntry("checked", 24).containsEntry("matched", 21)
                .containsEntry("computed", 1).containsEntry("notChecked", 16).containsEntry("missingTotal", 2).containsEntry("aiWrittenOnly", 3)
                .containsEntry("truncated", true);
        List<?> missing = (List<?>) view.get("missing");
        assertThat(missing).hasSize(2);
        assertThat((Map<?, ?>) missing.get(0)).isEqualTo(Map.of("text", "3.85%", "reason", "NOT_FOUND", "line", 0));
        // 줄이 없는 답은 칸을 빼지 않고 null로 둔다 — 화면이 두 모양을 가르지 않게.
        assertThat(((Map<?, ?>) missing.get(1)).containsKey("line")).isTrue();
        assertThat(((Map<?, ?>) missing.get(1)).get("line")).isNull();
    }

    @Test
    @DisplayName("대조하지 못했으면 null — 예외가 답을 막지 않는다")
    void failureBecomesNull() {
        assertThat(FigureChecks.view("시험", () -> {
            throw new IllegalStateException("자료 글");
        })).isNull();
        assertThat(FigureChecks.view("시험", () -> null)).isNull();
    }
}
