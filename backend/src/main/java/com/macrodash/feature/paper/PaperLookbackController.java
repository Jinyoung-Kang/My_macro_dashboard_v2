package com.macrodash.feature.paper;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 한국 규칙 계좌 되돌아보기(운영자 전용, ADR 0055) — 재선정 주기마다 남는 사실. 결정 기록 조회({@link PaperDecisionController})가 서비스를 다섯 개
 * 받고 있어 따로 둡니다.
 *
 * <pre>
 *  GET /api/paper/rules-lookback?market=KR   최근 주기부터 12주기(시장 값이 없거나 KR이 아니면 400)
 * </pre>
 *
 * <p>테이블이 없으면 500이 아니라 {@code available:false}입니다.
 */
@RestController
@RequestMapping("/api/paper")
public class PaperLookbackController {

    private final RulesLookbackService lookback;

    public PaperLookbackController(RulesLookbackService lookback) {
        this.lookback = lookback;
    }

    @GetMapping("/rules-lookback")
    public Map<String, Object> rulesLookback(@RequestParam(required = false) String market) {
        return lookback.lookback(market);
    }
}
