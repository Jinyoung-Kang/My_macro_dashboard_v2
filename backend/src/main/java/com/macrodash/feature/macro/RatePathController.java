package com.macrodash.feature.macro;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 금리 경로(운영자 전용, ADR 0061) — 저장본만 읽고, 자료가 없어도 200과 {@code available:false}로 답합니다. */
@RestController
@RequestMapping("/api/macro/rate-path")
public class RatePathController {

    private final RatePathService ratePath;

    public RatePathController(RatePathService ratePath) {
        this.ratePath = ratePath;
    }

    @GetMapping
    public Map<String, Object> ratePath() {
        return ratePath.ratePath();
    }
}
