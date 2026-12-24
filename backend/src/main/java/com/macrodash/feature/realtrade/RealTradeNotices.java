package com.macrodash.feature.realtrade;

import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.store.RealTradeStore;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 실제 매매 텔레그램 글(명세 §7.4 — 사용자 결정 2026-11-06 '건수·상태만'). 글은 고정 문구 + 상태 + 건수 + 사유 코드뿐이고 <b>종목·수량·금액·계좌 식별자를
 * 쓰지 않습니다</b> — 이벤트 detail에 무엇이 들어 있든 여기서 읽는 칸은 사유 코드(코드 모양일 때만)·창 이름·건수(정수)와 창 요약의
 * 줄임 부족 %(0~100의 숫자일 때만)뿐입니다. 서식은 모의 알림과 같은
 * 텔레그램 MarkdownV2(굵은 제목 — {@code PaperTelegram}이 서식 거절 때 평문으로 다시 보냄). 이모지 없음.
 */
final class RealTradeNotices {

    private RealTradeNotices() {
    }

    static final String CATEGORY = "실제 매매";
    /** 이벤트 종류 — 저장소 목록 밖에 이 기능이 쓰는 것. */
    static final String EVENT_STOPPED = "STOPPED";
    static final String EVENT_SKIPPED = "SKIPPED";
    /** 취소를 상한까지 보내도 이 기능의 토스 주문이 살아 있음 — 사람이 앱에서 취소(건수만). */
    static final String EVENT_CANCEL_GAVE_UP = "CANCEL_GAVE_UP";
    /** 장중 스탑 매도(ADR 0033 결정 2) — 한 주기의 보냄·막힘·놓침 건수와, 있을 때만 덜 체결 건수(QA-1153). 종목·수량 없음. */
    static final String EVENT_STOP_SELL = "STOP_SELL";
    /**
     * 규칙 계좌 재선정 다음 묶음이 회전율 60% 멈춤 대신 예외로 나감(ADR 0028 덧붙임 2026-11-19 — {@code RealTradeJob#rebalanceCheck}). 글은 고정 문구뿐이고
     * detail의 %·배율·개수 칸은 읽지 않습니다.
     */
    static final String EVENT_TURNOVER_EXEMPT = "TURNOVER_EXEMPT";

    /** 시각 맞추기가 VI·서킷브레이커 등으로 미뤄짐 — 사유 코드만. */
    static final String EVENT_RESTRICTED = "RESTRICTED";
    /**
     * 켜짐인데 개장이 가깝거나 장중에 주문을 낼 준비가 안 됨(QA-342 — 토스 장 운영 정보·수집기 매매 상태를 받지 못함) — 사유 코드만. 끊김이 3분 이어질 때,
     * 끊김마다 한 번, 같은 사유는 30분에 한 번까지({@code RealTradeJob#noteUnavailable}).
     */
    static final String EVENT_UNAVAILABLE = "UNAVAILABLE";
    /** 쉼 이벤트 근거의 칸 — 토스는 휴장이라 답했는데 모의 달력은 거래일(QA-342). */
    static final String DETAIL_PAPER_OPEN = "paperOpen";

    private static final Pattern CODE = Pattern.compile("^[a-z0-9-]{1,40}$");
    private static final Pattern KIND = Pattern.compile("^[A-Z][A-Z_]{1,39}$");

    /** 창 요약의 창 이름(명세 §7.4 예 '시가 맞추기'). */
    private static final Map<String, String> WINDOW_LABEL = Map.of(
            RealTradePlanner.WINDOW_SYNC, "시가 맞추기",
            RealTradePlanner.WINDOW_SYNC_AT, "개장 10분 뒤 맞추기",
            RealTradePlanner.WINDOW_FOLLOWUP, "시가 뒤 마무리",
            RealTradePlanner.WINDOW_MIRROR, "장중 따라 하기",
            RealTradePlanner.WINDOW_CLOSE, "종가 따라 하기");

    /** 이벤트 → 글. 알릴 글이 없는 종류면 null(보낸 것으로 표시). */
    static String text(RealTradeStore.Event event) {
        JsonNode detail = event.detail();
        String kind = event.kind() == null ? "" : event.kind();
        return switch (kind) {
            case RealTradeStore.EVENT_HALT -> notice("멈춤", reason(detail));
            case RealTradeStore.EVENT_BUYS_PAUSED -> notice("매수 멈춤", reason(detail));
            case RealTradeStore.EVENT_SKIP_DAY -> notice("오늘 쉼", reason(detail), detail != null && detail.path(DETAIL_PAPER_OPEN).asBoolean(false)
                    ? text("모의 달력은 거래일입니다.\n토스 장 운영 정보를 확인하세요.") : null);
            case RealTradeStore.EVENT_WINDOW_SUMMARY -> notice(windowLabel(detail), text(counts(detail)), reduced(detail));
            // 켠 날에도 장중 따라 하기와 스탑 매도는 바로 나갑니다 — 전체 맞추기(묶음)만 다음 맞추기 창에서(QA-347)
            case RealTradeStore.EVENT_ENABLE -> notice("켜짐", text("전체 맞추기는 다음 맞추기에서 합니다.\n오늘 남은 장중 주문과 장중 스탑은 바로 따라 합니다."));
            case RealTradeStore.EVENT_DISABLE -> notice("끄기", text(disabled(detail)));
            case EVENT_STOPPED -> notice("꺼짐", text(stopped(detail)), unresolved(detail));
            case EVENT_STOP_SELL -> notice("스탑 매도", text(stopCounts(detail)));
            case EVENT_RESTRICTED -> notice("매매 제한으로 대기", reason(detail),
                    text("풀리면 시장가로 맞춥니다.\n창 안에 못 맞추면 다음 맞추기가 메웁니다."));
            case EVENT_UNAVAILABLE -> notice("준비 안 됨", reason(detail), text(unavailableLine(detail)));
            case EVENT_TURNOVER_EXEMPT -> notice("회전율 예외",
                    text("규칙 계좌 재선정 다음 맞추기입니다.\n계좌 어긋남·가격·종목·노출·하루 한도 확인을 통과해 보냈습니다."));
            case EVENT_CANCEL_GAVE_UP -> notice("취소 못 함", PaperTelegram.field("남은 주문", count(detail, "count") + "건"),
                    PaperTelegram.section("할 일", PaperTelegram.steps(List.of("토스증권 앱에서 직접 취소하세요."))));
            case RealTradeStore.EVENT_UPDATE -> title("설정 바뀜");
            case RealTradeStore.EVENT_RESUME -> title("멈춤 해제");
            case RealTradeStore.EVENT_RESTORED -> notice("복원 뒤 멈춤", PaperTelegram.field("사유", "restored"));
            case RealTradeStore.EVENT_PASSWORD_FAILED -> notice("비밀번호 틀림", text("연속 " + count(detail, "consecutive") + "회"
                    + (detail != null && detail.path("locked").asBoolean(false) ? " · 30분 잠금" : "")));
            case EVENT_SKIPPED -> notice("건너뜀", reason(detail) + "\n" + PaperTelegram.field("건수", count(detail, "count") + "건"));
            default -> KIND.matcher(kind).matches() ? title(kind) : null;
        };
    }

    /**
     * '준비 안 됨'의 설명 — 재선정 예외 판정 오류({@code RealTradeJob#UNAVAILABLE_REBALANCE})는 그 묶음을 미루는 중이라는 글, 그 밖은 예전 글(사유 코드를
     * 고정 글자와 비교만 함).
     */
    private static String unavailableLine(JsonNode detail) {
        if (RealTradeJob.UNAVAILABLE_REBALANCE.equals(code(detail, "reason"))) {
            return "재선정 다음 맞추기의 회전율 예외를 판정하지 못해 이번 맞추기 묶음을 미루고 있습니다.\n스탑 매도는 계속합니다.";
        }
        return "개장이 가까운데 주문을 낼 준비가 안 됐습니다.\n받는 대로 이어서 따라 합니다.";
    }

    private static String title(String label) {
        return PaperTelegram.title(CATEGORY, label);
    }

    /** 제목 + 구역들(이미 서식을 갖춘 글 — 없는 구역은 null). 모양은 모든 알림과 같은 도우미({@link PaperTelegram#message(String...)}). */
    private static String notice(String label, String... blocks) {
        return PaperTelegram.message(title(label), PaperTelegram.message(blocks));
    }

    private static String text(String body) {
        return PaperTelegram.esc(body);
    }

    private static String reason(JsonNode detail) {
        return PaperTelegram.field("사유", code(detail, "reason"));
    }

    private static String windowLabel(JsonNode detail) {
        String window = detail == null ? null : detail.path("window").asString(null);
        return window == null ? "창 요약" : WINDOW_LABEL.getOrDefault(window, "창 요약");
    }

    private static String counts(JsonNode detail) {
        int unknown = count(detail, "unknown");   // 전송 결과를 아직 모르는 주문(재전송·대조 중) — 있을 때만 적음(QA-346)
        return "접수 " + count(detail, "accepted") + " · 체결 " + count(detail, "filled") + " · 놓침 " + count(detail, "missed")
                + "\n건너뜀 " + count(detail, "skipped") + " · 막힘 " + count(detail, "blocked") + " · 미룸 " + count(detail, "deferred")
                + (unknown > 0 ? " · 결과 모름 " + unknown : "");
    }

    /** 스탑 매도의 건수 — '덜 체결'(낸 주문이 창이 끝나도록 전량 체결되지 않았고 보유가 남음 — QA-1153)은 있을 때만 적음. */
    private static String stopCounts(JsonNode detail) {
        int unfilled = count(detail, RealTradeJob.STOP_UNFILLED);
        return "보냄 " + count(detail, "sent") + " · 막힘 " + count(detail, "blocked") + " · 놓침 " + count(detail, "missed")
                + (unfilled > 0 ? " · 덜 체결 " + unfilled : "");
    }

    /**
     * 창 요약의 줄임 구절(ADR 0028 덧붙임 2026-11-27) — 현금이 모자라 줄여서 낸 마무리 매수가 있을 때만 한 줄(건수와 순자산 대비 부족 %뿐). 0이거나
     * 칸이 없으면 null(그 구역 없음). %는 0 이상 100 이하의 숫자일 때만 적습니다.
     */
    private static String reduced(JsonNode detail) {
        int n = count(detail, RealTradeJob.DETAIL_REDUCED);
        if (n <= 0) {
            return null;
        }
        JsonNode pct = detail.get(RealTradeJob.DETAIL_REDUCED_PCT);
        String tail = "";
        if (pct != null && pct.isNumber()) {
            BigDecimal value = pct.decimalValue();
            if (value.signum() >= 0 && value.compareTo(BigDecimal.valueOf(100)) <= 0) {
                tail = "\n" + PaperTelegram.sub("부족 순자산의 " + value.setScale(2, RoundingMode.HALF_UP).toPlainString() + "%");
            }
        }
        return PaperTelegram.item("현금 부족으로 줄여 낸 매수 " + n + "건") + tail;
    }

    /**
     * 끄기 알림의 본문 — 이 기능의 미종료 주문이 없어 바로 꺼졌으면(이벤트 {@code to}가 정확히 OFF) 그렇게 적습니다(QA-349). 그런 끄기에는 뒤따르는
     * '꺼짐' 알림({@link #EVENT_STOPPED} — 끄는 중을 거칠 때만 나옴)이 없어, 예전 글 '미체결 취소 중'이 마지막 알림으로 남았습니다. {@code to}가
     * 끄는 중이거나 없거나 모르는 값이면 예전 글 그대로입니다(값은 고정 글자와 비교만 하고 글에 싣지 않음).
     */
    private static String disabled(JsonNode detail) {
        JsonNode to = detail == null ? null : detail.get("to");
        boolean off = to != null && to.isString() && RealTradeStore.STATE_OFF.equals(to.asString());
        return off ? "꺼짐 · 이 기능의 미체결 주문 없음" : "새 주문 멈춤 · 미체결 취소 중";
    }

    /** 끈 뒤 끝난 이 기능의 주문을 끝난 방식으로 나눈 건수(정리 결과를 단정하지 않게 — '그 밖'은 있을 때만). */
    private static String stopped(JsonNode detail) {
        int other = count(detail, "other");
        return "취소로 끝남 " + count(detail, "canceled") + " · 체결로 끝남 " + count(detail, "filled") + (other > 0 ? " · 그 밖 " + other : "");
    }

    private static String unresolved(JsonNode detail) {
        int n = count(detail, "unresolved");
        return n > 0 ? PaperTelegram.field("확인 필요", n + "건") : null;
    }

    /** 정수 건수 — 정수가 아니면 0(글에 다른 값이 실리지 않게). */
    private static int count(JsonNode detail, String field) {
        JsonNode node = detail == null ? null : detail.get(field);
        return node != null && node.isIntegralNumber() && node.canConvertToInt() ? Math.max(0, node.asInt()) : 0;
    }

    /** 사유 코드 — 코드 모양일 때만(아니면 'unknown'). */
    private static String code(JsonNode detail, String field) {
        JsonNode node = detail == null ? null : detail.get(field);
        if (node == null || !node.isString()) {
            return "unknown";
        }
        String value = node.asString();
        return CODE.matcher(value).matches() ? value : "unknown";
    }
}
