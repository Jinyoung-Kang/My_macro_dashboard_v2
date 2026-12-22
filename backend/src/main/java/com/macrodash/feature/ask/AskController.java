package com.macrodash.feature.ask;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 문답(운영자 전용, ADR 0059).
 *
 * <pre>
 *  GET  /api/ask/status   쓸 수 있는가·오늘 쓴 횟수·계좌 카드 스위치
 *  POST /api/ask          질문 하나 → 근거를 붙인 답(유료 모델 호출 한 번)
 * </pre>
 *
 * <p>답하지 못한 까닭은 200과 {@code available:false}·{@code reason}으로 답합니다. 질문이 틀리면 400, 처리 중·하루 상한이면 429입니다.
 */
@RestController
@RequestMapping("/api/ask")
public class AskController {

    private final AskService ask;

    public AskController(AskService ask) {
        this.ask = ask;
    }

    @GetMapping("/status")
    public AskStatus status() {
        return ask.status();
    }

    @PostMapping
    public AskAnswer ask(@RequestBody AskQuestion question) {
        return ask.ask(question, AskChannel.WEB);
    }
}
