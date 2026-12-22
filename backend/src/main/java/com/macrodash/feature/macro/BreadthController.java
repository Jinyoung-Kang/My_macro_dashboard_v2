package com.macrodash.feature.macro;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 시장 폭(운영자 전용, ADR 0061) — 저장본만 읽고, 자료가 없어도 200과 {@code available:false}로 답합니다. */
@RestController
@RequestMapping("/api/sector/breadth")
public class BreadthController {

    private final BreadthService breadth;

    public BreadthController(BreadthService breadth) {
        this.breadth = breadth;
    }

    @GetMapping
    public Map<String, Object> breadth() {
        return breadth.breadth();
    }
}
