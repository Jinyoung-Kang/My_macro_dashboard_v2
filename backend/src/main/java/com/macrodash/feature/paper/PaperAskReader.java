package com.macrodash.feature.paper;

import com.macrodash.support.AskSource;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
 * 문답(ADR 0059)이 모의 매매 기록을 읽는 유일한 통로 — 화면 문답과 텔레그램 문답이 함께 씁니다. 장부·결정·설정을 바꾸지 않습니다.
 *
 * <p>스스로 {@code StoreReader.quietly}로 감싸 수집을 깨우지 않고, 표가 없으면 빈 값을 줍니다. 목록은 계좌마다 하나입니다({@link #briefing}만 다름).
 * {@code market}은 {@code US}·{@code KR}입니다.
 *
 * <p><b>지금은 자리입니다</b> — 읽는 코드가 아직 없어 모두 빈 값입니다.
 */
@Service
public class PaperAskReader {

    /** 계좌마다 최근 정기 결정. */
    public List<AskSource> decisions(String market) {
        return List.of();
    }

    /** 계좌마다 그 세션의 장중 판단. */
    public List<AskSource> intraday(String market) {
        return List.of();
    }

    /** 계좌마다 보유와 스탑. */
    public List<AskSource> holdings(String market) {
        return List.of();
    }

    /** 계좌마다 보유 논거·무효화 조건과 이어받은 조건. */
    public List<AskSource> conditions(String market) {
        return List.of();
    }

    /** 최근 주간 복기. */
    public Optional<AskSource> review(String market) {
        return Optional.empty();
    }

    /** 최근 마감 브리핑 — 많아야 둘: 코드가 만든 사실(aiWritten=false)과 AI의 해석(aiWritten=true, 없으면 뺌). */
    public List<AskSource> briefing(String market) {
        return List.of();
    }

    /** 계좌마다 대기 주문 — 텔레그램 명령 전용. */
    public List<AskSource> orders(String market) {
        return List.of();
    }

    /** 계좌마다 최근 체결 — 텔레그램 명령 전용. */
    public List<AskSource> fills(String market) {
        return List.of();
    }

    /** 정기 작업의 상태 — 텔레그램 명령 전용. */
    public Optional<AskSource> status(String market) {
        return Optional.empty();
    }

    /** 최근 마감 브리핑의 보낸 글 그대로(텔레그램 서식 포함) — 텔레그램 {@code /briefing} 전용. */
    public Optional<String> briefingMessage(String market) {
        return Optional.empty();
    }
}
