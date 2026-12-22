package com.macrodash.support;

import com.macrodash.analytics.FigureCheck;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 숫자 대조({@link FigureCheck})의 결과를 응답 칸 {@code figureCheck}로 바꿉니다 — AI 답을 내보내는 자리가 모두 같은 모양을 씁니다(ADR 0058).
 *
 * <p>대조는 답에 딸린 참고입니다. 대조하다 예외가 나도 답은 그대로 나가야 하므로 여기서 삼키고 null을 줍니다(화면은 '대조하지 못했습니다'로 적음).
 * 로그에는 자리 이름·개수·예외 종류만 남깁니다 — 답과 자료의 글은 적지 않습니다.
 */
public final class FigureChecks {

    /** 응답 칸의 판 — 칸의 뜻이 바뀌면 올립니다. */
    public static final int VERSION = 1;

    private static final Logger log = LoggerFactory.getLogger(FigureChecks.class);

    private FigureChecks() {
    }

    /**
     * @param site  자리 이름(로그에만 씀 — ai-report·search-summary 등)
     * @param check 대조. 자료를 모으는 일까지 넣어 두면 그 예외도 여기서 막힙니다
     * @return 응답 칸. 예외이거나 자료가 비었으면 null
     */
    public static Map<String, Object> view(String site, Supplier<FigureCheck.Result> check) {
        FigureCheck.Result result;
        try {
            result = check.get();
        } catch (RuntimeException e) {
            log.warn("숫자 대조 실패 — {} · {}", site, e.getClass().getSimpleName());
            return null;
        }
        if (result == null) {
            return null;
        }
        log.info("숫자 대조 — {} · 전체 {} · 대조 {} · 계산값 {} · 못 찾음 {}", site, result.total(), result.checked(), result.computed(),
                result.missingTotal());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", VERSION);
        out.put("total", result.total());
        out.put("checked", result.checked());
        out.put("matched", result.matched());
        out.put("computed", result.computed());
        out.put("notChecked", result.notChecked());
        out.put("missingTotal", result.missingTotal());
        List<Map<String, Object>> missing = new ArrayList<>();
        for (FigureCheck.Missing item : result.missing()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("text", item.text());
            row.put("reason", item.reason().name());
            row.put("line", item.line());
            missing.add(row);
        }
        out.put("missing", missing);
        out.put("aiWrittenOnly", result.aiWrittenOnly());
        out.put("truncated", result.truncated());
        return out;
    }
}
