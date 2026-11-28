package com.macrodash.feature.insight;

import com.macrodash.read.ComputedCache;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 사건 뒤 반응(ADR 0054) — "X가 크게 움직인 날, 그 뒤 Y는 어땠나". 상관 분석 화면(/correlation)의 한 구역이 부릅니다.
 *
 * <pre>
 *  GET /api/analytics/event-reaction/options   고를 수 있는 계열·임계값·기간
 *  GET /api/analytics/event-reaction           사건 뒤 1·4·13주 수익률과 비교 기준
 * </pre>
 *
 * <p>상관·국면 경로({@link AnalyticsController})와 따로 둡니다 — 한 컨트롤러가 받는 서비스 수의 상한(RouteInventoryTest) 때문입니다.
 */
@RestController
@RequestMapping("/api")
public class EventReactionController {

    private final EventReactionService eventReaction;
    private final ComputedCache cache;

    public EventReactionController(EventReactionService eventReaction, ComputedCache cache) {
        this.eventReaction = eventReaction;
        this.cache = cache;
    }

    /** 사건 계열·반응 계열·임계값 목록과 계열마다 쓸 수 있는 기간. */
    @GetMapping("/analytics/event-reaction/options")
    public Map<String, Object> options() {
        return cache.get("analytics.event-reaction.options", eventReaction::options);
    }

    /**
     * X가 크게 움직인 날 뒤 Y의 1·4·13주 수익률과 비교 기준. 목록 밖 값은 400 — 캐시에 넣기 전에 검사해, 주소만으로 캐시 항목을
     * 늘리거나 임의의 계산을 시키지 못하게 합니다. '이력이 멈춤' 판정은 오늘 날짜에 기대지만 하루 단위라 캐시 수명(60초)보다 느리게 바뀝니다.
     */
    @GetMapping("/analytics/event-reaction")
    public Map<String, Object> reaction(@RequestParam String x, @RequestParam String y,
                                        @RequestParam String move, @RequestParam String direction,
                                        @RequestParam String threshold) {
        EventReactionService.Request request = eventReaction.parse(x, y, move, direction, threshold);
        return cache.get("analytics.event-reaction:" + request.cacheKey(), () -> eventReaction.reaction(request));
    }
}
