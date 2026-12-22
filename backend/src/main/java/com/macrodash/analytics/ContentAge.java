package com.macrodash.analytics;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

/**
 * 저장본 안에 든 <b>자료의 날짜</b>가 기다리는 날짜에 닿았는지(ADR 0061) — 순수 계산입니다. 수집 시각은 새것인데 출처가 옛 날짜를 돌려준 저장본(QA-1054)은
 * 수집 시각으로도 실행 기록으로도 보이지 않습니다.
 *
 * <p>기다리는 날짜는 지금 시각과 달력만으로 정해져, 처음 뒤진 시각을 기억하지 않아도 재기동 앞뒤의 답이 같습니다. 거래일은 늘 뒤로만 셉니다 — 앞으로 물으면
 * 다음 해 공휴일 목록이 아직 없는 연말마다 한국 판정이 멈춥니다.
 */
public final class ContentAge {

    /** {@code UNKNOWN}은 판정하지 못함(날짜를 읽지 못함·달력이 없는 해) — 알리지도 회복시키지도 않습니다. */
    public enum State { OK, AGED, UNKNOWN }

    private enum Kind { SESSION_DUE, NEXT_SESSION_DUE, SESSIONS_BEHIND, DAYS_OLD }

    /** 저장본 하나의 기한. 날짜와 시각은 모두 달력의 시간대({@link TradingCalendar#zone})입니다. */
    public record Rule(Kind kind, int amount, LocalTime at) {

        /** 세션 S의 자료는 S에서 달력일로 {@code days}일 뒤 {@code at}까지 와 있어야 합니다. */
        public static Rule dueAfterDays(int days, LocalTime at) {
            return new Rule(Kind.SESSION_DUE, days, at);
        }

        /** 세션 S의 자료는 S 다음 <b>거래일</b> {@code at}까지 와 있어야 합니다. */
        public static Rule dueNextSession(LocalTime at) {
            return new Rule(Kind.NEXT_SESSION_DUE, 0, at);
        }

        /** 마지막으로 끝난 세션보다 {@code sessions}세션 이상 뒤지면 멈춘 것입니다. */
        public static Rule sessionsBehind(int sessions) {
            return new Rule(Kind.SESSIONS_BEHIND, sessions, null);
        }

        /** 오늘에서 {@code days}일을 넘게 묵으면 멈춘 것입니다. */
        public static Rule olderThanDays(int days) {
            return new Rule(Kind.DAYS_OLD, days, null);
        }
    }

    private ContentAge() {
    }

    /**
     * 지금 있어야 할 가장 늦은 자료 날짜.
     *
     * @param calendar 그 저장본의 시장 달력. 없으면(열지 못함) null
     * @return 모르면(달력이 없음·공휴일 목록이 없는 해) null
     */
    public static LocalDate expected(Rule rule, Instant now, TradingCalendar calendar) {
        if (calendar == null) {
            return null;
        }
        LocalDate today = now.atZone(calendar.zone()).toLocalDate();
        try {
            return switch (rule.kind()) {
                case SESSION_DUE -> lastSessionDue(rule, now, today, calendar);
                case NEXT_SESSION_DUE -> calendar.previousTradingDay(lastSessionDue(rule, now, today, calendar));
                case SESSIONS_BEHIND -> {
                    LocalDate session = calendar.lastCompletedSession(now);
                    for (int i = 1; i < rule.amount(); i++) {
                        session = calendar.previousTradingDay(session);
                    }
                    yield session;
                }
                case DAYS_OLD -> today.minusDays(rule.amount());
            };
        } catch (CalendarUnavailableException | IllegalStateException e) {
            // 뒤엣것은 달력이 한 달 넘게 거래일을 찾지 못할 때 던집니다(TradingCalendar의 기본 메서드).
            return null;
        }
    }

    /** 거래일 가운데 '그날 + amount일의 at'이 이미 지난 가장 늦은 날(지난 그 순간 포함). */
    private static LocalDate lastSessionDue(Rule rule, Instant now, LocalDate today, TradingCalendar calendar) {
        LocalDate session = calendar.isTradingDay(today) ? today : calendar.previousTradingDay(today);
        while (session.plusDays(rule.amount()).atTime(rule.at()).atZone(calendar.zone()).toInstant().isAfter(now)) {
            session = calendar.previousTradingDay(session);
        }
        return session;
    }

    public static State judge(LocalDate latest, LocalDate expected) {
        if (latest == null || expected == null) {
            return State.UNKNOWN;
        }
        return latest.isBefore(expected) ? State.AGED : State.OK;
    }

    /** 날짜 글의 앞 10글자(시각·시간대가 붙은 표기도 받음). 읽을 수 없으면 null. */
    public static LocalDate date(String text) {
        if (text == null || text.length() < 10) {
            return null;
        }
        try {
            return LocalDate.parse(text.substring(0, 10));
        } catch (DateTimeException e) {
            return null;
        }
    }

    /** 항목마다의 끝 날짜(날짜 글 → 항목 수)에서 가장 많은 날짜, 같은 수면 더 새 날짜. 비었거나 그 글을 읽을 수 없으면 null. */
    public static LocalDate modal(Map<String, Integer> counts) {
        return counts.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> date(entry.getKey()))
                .orElse(null);
    }
}
