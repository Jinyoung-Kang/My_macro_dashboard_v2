package com.macrodash.feature.ask;

import java.util.List;
import java.util.Map;

/**
 * {@code POST /api/ask}의 응답(ADR 0059) — 화면·텔레그램이 함께 씁니다. 모양은 시험 자료 {@code ask/answer-full.json}이 고정합니다.
 *
 * @param available      답했는가. 자료로 답할 수 없다고 답한 것({@code cannotAnswer})도 true
 * @param reason         답하지 못한 까닭({@code not_configured}·{@code account_question}·{@code no_sources}·{@code engine_failed}·
 *                       {@code no_grounded_answer}) — 답했으면 null
 * @param message        답하지 못했을 때 사용자에게 보일 완성된 문장 — 답했으면 null
 * @param lines          답의 줄 — 줄마다 근거({@code refs})가 있음
 * @param cannotAnswer   자료에 없어 답하지 못한 부분 — 없으면 null
 * @param sources        근거 목록(화면의 근거 번호는 이 순서)
 * @param topics         고른 주제 — 다음 질문의 {@code previous}로 돌려줌
 * @param market         고른 시장. 두 시장을 함께 다뤘으면 null
 * @param figureCheck    숫자 대조({@code support.FigureChecks}의 응답 칸) — 대조하지 못했으면 null
 * @param model          답한 모델 — 부르지 않았으면 null
 * @param generatedAtKst 답을 만든 시각(KST 글) — 부르지 않았으면 null
 */
public record AskAnswer(boolean available, String reason, String message,
                        List<Line> lines, String cannotAnswer, List<SourceView> sources, List<String> topics, String market,
                        Map<String, Object> figureCheck, String model, String generatedAtKst, Quota quota) {

    /** 답의 한 줄 — {@code refs}는 {@link SourceView#key}. */
    public record Line(String text, List<String> refs) {
    }

    /** 근거 하나 — {@code cited}는 남은 줄이 실제로 인용했는가. */
    public record SourceView(String key, String title, String asOfKst, String href, boolean cited) {
    }

    /** 오늘(KST) 쓴 횟수와 하루 상한. */
    public record Quota(int used, int limit) {
    }
}
