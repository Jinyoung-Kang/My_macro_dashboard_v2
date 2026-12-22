package com.macrodash.feature.ask;

import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 문답(ADR 0059) — 질문 하나에 저장된 자료만 읽어 근거를 붙여 답합니다. 화면({@link AskController})과 텔레그램이 함께 씁니다.
 *
 * <p><b>지금은 자리입니다</b> — 자료를 읽지도 모델을 부르지도 않고 늘 {@value #NOT_CONFIGURED}로 답합니다. 쓴 횟수가 0인 것도 부르는 길이 없어서입니다.
 * 계좌 카드 스위치는 설정 값에서 바로 읽습니다 — 모델 입력을 만드는 이 클래스가 계좌 카드 클래스를 알면 안 됩니다
 * ({@code ArchitectureRulesTest.askModelInputDoesNotKnowAccounts}).
 */
@Service
public class AskService {

    /** 꺼짐·키 없음·허용 목록 밖 — 모델을 부르기 전에 정합니다. */
    static final String NOT_CONFIGURED = "not_configured";

    private final AskConfig config;

    public AskService(AskConfig config) {
        this.config = config;
    }

    /** {@code GET /api/ask/status}. */
    public AskStatus status() {
        return new AskStatus(false, NOT_CONFIGURED, quota(), config.accountCards());
    }

    /**
     * 질문 하나에 답합니다.
     *
     * @throws com.macrodash.support.TooManyRequestsException 다른 질문 처리 중·하루 상한(글은 완성된 문장)
     * @throws com.macrodash.support.InvalidRequestException  질문 길이·시장 값
     */
    public AskAnswer ask(AskQuestion question, AskChannel channel) {
        return new AskAnswer(false, NOT_CONFIGURED, "문답은 아직 쓸 수 없습니다.", List.of(), null, List.of(), List.of(), null, null, null, null,
                quota());
    }

    private AskAnswer.Quota quota() {
        return new AskAnswer.Quota(0, config.dailyLimit());
    }
}
