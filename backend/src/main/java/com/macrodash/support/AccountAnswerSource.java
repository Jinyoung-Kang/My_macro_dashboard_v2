package com.macrodash.support;

import java.time.Instant;
import java.util.List;

/**
 * 문답 화면의 계좌 카드(ADR 0060)가 읽는 통로 — 실제 계좌와 ISA의 <b>코드가 만든 읽기 전용 카드</b>.
 *
 * <p>구현은 {@code feature.realtrade} 하나이고 쓰는 곳은 {@code feature.ask}의 계좌 카드 하나입니다. 이 자료는 모델 입력·텔레그램 답·모의 매매로 가지
 * 않습니다 — 이 이름을 아는 파일을 {@code ArchitectureRulesTest.accountAnswersReachOnlyTheAskCards}가 넷으로 묶습니다.
 */
public interface AccountAnswerSource {

    /** 카드의 주제 — 요청의 {@code topic} 값과 같은 이름. */
    enum Topic { REAL_STATUS, REAL_ORDERS, REAL_VALUATION, ISA_PENDING, ISA_BALANCE }

    /** OK = 자료 있음 · OFF = 스위치가 꺼짐 · EMPTY = 보일 것이 없음 · UNAVAILABLE = 읽지 못함(값 없음). */
    enum State { OK, OFF, EMPTY, UNAVAILABLE }

    /** 이름과 값 한 줄 — 모르는 값은 null(화면은 '—'). */
    record Row(String label, String value) {
    }

    /** 표 하나 — 모르는 칸은 null. */
    record Table(String title, List<String> columns, List<List<String>> rows) {
    }

    /**
     * 카드 하나.
     *
     * @param asOf  값을 읽은 시각 — 모르면 null
     * @param basis 값의 기준 한 줄(직전 종가 기준 등) — 값이 없으면 null
     * @param notes 화면에 함께 적을 말(가격을 모르는 종목 등)
     * @param path  같은 자료를 보는 화면 안 경로
     */
    record Card(Topic topic, State state, String title, Instant asOf, String basis,
                List<Row> rows, List<Table> tables, List<String> notes, String path) {
    }

    /** 예외를 밖으로 던지지 않습니다 — RuntimeException이면 {@link State#UNAVAILABLE}(값 없음)이고 로그에는 클래스 이름만 적습니다. */
    Card card(Topic topic);
}
