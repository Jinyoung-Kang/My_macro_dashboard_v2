package com.macrodash.feature.realtrade;

import com.macrodash.feature.paper.MarkdownV2Check;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.store.RealTradeStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 매매 텔레그램 글({@link RealTradeNotices}, 명세 2026-11-06 §7.4 — 건수·상태만) — 이벤트 detail에 종목·수량·금액·주문 번호가 들어 있어도 글에는 고정
 * 문구·상태·건수·사유 코드만 나갑니다. 값은 합성입니다.
 */
class RealTradeNoticesTest {

    /** detail에 일부러 섞는 민감 값 — 글에 나오면 안 됨. */
    private static final Map<String, Object> SENSITIVE = Map.of("symbol", "005930", "quantity", 37, "amount", 1234567,
            "orderId", "TOSS-ORDER-1", "accountSeq", "99887766", "price", "70000");

    /** 표시를 뗀 글 — 서식 자체는 {@code markdownShape}가 봅니다. */
    private static String text(RealTradeStore.Event event) {
        String text = RealTradeNotices.text(event);
        if (text == null) {
            return null;
        }
        assertThat(MarkdownV2Check.problems(text)).as(text).isEmpty();
        return PaperTelegram.plain(text);
    }

    private static RealTradeStore.Event event(String kind, Map<String, Object> detail) {
        Map<String, Object> all = new LinkedHashMap<>(SENSITIVE);
        all.putAll(detail);
        JsonNode node = RealTradeFixtures.MAPPER.valueToTree(all);
        return new RealTradeStore.Event(1, "KR", Instant.EPOCH, kind, null, node, true, null);
    }

    @Test
    @DisplayName("종류마다 고정 문구 + 상태 + 건수 + 사유 코드 — 종목·수량·금액·주문 번호·계좌 값 없음, 이모지 없음")
    void texts() {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("HALT", "[실제 매매] 멈춤\n\n사유 unknown-order");
        expected.put("BUYS_PAUSED", "[실제 매매] 매수 멈춤\n\n사유 unknown-order");
        expected.put("SKIP_DAY", "[실제 매매] 오늘 쉼\n\n사유 unknown-order");
        expected.put("ENABLE", "[실제 매매] 켜짐\n\n전체 맞추기는 다음 맞추기에서 합니다.\n오늘 남은 장중 주문과 장중 스탑은 바로 따라 합니다.");   // QA-347
        expected.put("DISABLE", "[실제 매매] 끄기\n\n새 주문 멈춤 · 미체결 취소 중");
        expected.put("UPDATE", "[실제 매매] 설정 바뀜");
        expected.put("RESUME", "[실제 매매] 멈춤 해제");
        expected.put("RESTORED", "[실제 매매] 복원 뒤 멈춤\n\n사유 restored");
        for (Map.Entry<String, String> e : expected.entrySet()) {
            assertThat(text(event(e.getKey(), Map.of("reason", "unknown-order")))).as(e.getKey()).isEqualTo(e.getValue());
        }
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "NEXT_CLOSE", "accepted", 2, "filled", 1, "missed", 1,
                "skipped", 0, "blocked", 1, "deferred", 0, "reasons", Map.of("opposite-pending", 1)))))
                .isEqualTo("[실제 매매] 종가 따라 하기\n\n접수 2 · 체결 1 · 놓침 1\n건너뜀 0 · 막힘 1 · 미룸 0");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "MIRROR", "accepted", 1, "unknown", 2))))
                .as("QA-346 — 결과 모름 건수는 있을 때만").isEqualTo("[실제 매매] 장중 따라 하기\n\n접수 1 · 체결 0 · 놓침 0\n건너뜀 0 · 막힘 0 · 미룸 0 · 결과 모름 2");
        assertThat(text(event("STOPPED", Map.of("unresolved", 2))))
                .isEqualTo("[실제 매매] 꺼짐\n\n취소로 끝남 0 · 체결로 끝남 0\n\n확인 필요 2건");
        assertThat(text(event("STOPPED", Map.of("canceled", 3, "filled", 1, "other", 1, "unresolved", 0))))
                .as("끈 뒤 끝난 방식을 나눠 — '정리 끝'으로 단정하지 않음").isEqualTo("[실제 매매] 꺼짐\n\n취소로 끝남 3 · 체결로 끝남 1 · 그 밖 1");
        assertThat(text(event("CANCEL_GAVE_UP", Map.of("count", 2))))
                .isEqualTo("[실제 매매] 취소 못 함\n\n남은 주문 2건\n\n할 일\n1. 토스증권 앱에서 직접 취소하세요.");
        assertThat(text(event("PASSWORD_FAILED", Map.of("consecutive", 5, "locked", true))))
                .isEqualTo("[실제 매매] 비밀번호 틀림\n\n연속 5회 · 30분 잠금");
        assertThat(text(event("SKIPPED", Map.of("reason", "opposite-pending", "count", 2))))
                .isEqualTo("[실제 매매] 건너뜀\n\n사유 opposite-pending\n건수 2건");
        assertThat(text(event("STOP_SELL", Map.of("sent", 2, "blocked", 1, "missed", 0))))
                .as("장중 스탑 매도(ADR 0033) — 건수만").isEqualTo("[실제 매매] 스탑 매도\n\n보냄 2 · 막힘 1 · 놓침 0");
        assertThat(text(event("UNAVAILABLE", Map.of("reason", "calendar-unavailable"))))
                .as("QA-342 — 개장이 가깝도록 장 운영 정보·수집기 상태를 못 받음(사유 코드만)")
                .isEqualTo("[실제 매매] 준비 안 됨\n\n사유 calendar-unavailable\n\n개장이 가까운데 주문을 낼 준비가 안 됐습니다.\n받는 대로 이어서 따라 합니다.");
        assertThat(text(event("SKIP_DAY", Map.of("reason", "market-closed", "paperOpen", true))))
                .as("QA-342 — 토스만 휴장이라 답한 날").isEqualTo("[실제 매매] 오늘 쉼\n\n사유 market-closed\n\n모의 달력은 거래일입니다.\n토스 장 운영 정보를 확인하세요.");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3))))
                .isEqualTo("[실제 매매] 개장 10분 뒤 맞추기\n\n접수 3 · 체결 0 · 놓침 0\n건너뜀 0 · 막힘 0 · 미룸 0");
        // 재선정 다음 묶음의 회전율 예외(ADR 0028 덧붙임 2026-11-19) — 고정 글뿐, detail의 %·배율·개수 칸을 싣지 않음
        Map<String, Object> exempt = new LinkedHashMap<>();
        exempt.put("decisionDate", "2026-12-08");
        exempt.put("turnoverPct", 116.65);
        exempt.put("checkTurnoverPct", 116.65);
        exempt.put("bookDriftPct", 120.0);
        exempt.put("accountDriftPct", 3.21);
        exempt.put("dailyShortPct", 0.0);
        exempt.put("priceRatio", 1.042);
        exempt.put("nameJumpPct", 6.67);
        exempt.put("nameCutPct", 0.0);
        exempt.put("stockNames", 15);
        exempt.put("deriskPct", -46.67);
        exempt.put("investedPct", 100.0);
        exempt.put("allowancePct", 140.0);
        String exemptText = text(event("TURNOVER_EXEMPT", exempt));
        assertThat(exemptText).isEqualTo(
                "[실제 매매] 회전율 예외\n\n규칙 계좌 재선정 다음 맞추기입니다.\n계좌 어긋남·가격·종목·노출·하루 한도 확인을 통과해 보냈습니다.");
        assertThat(exemptText).doesNotContainPattern("[0-9]");
        assertThat(text(event("UNAVAILABLE", Map.of("reason", "rebalance-check-unavailable", "date", "2026-12-09"))))
                .as("재선정 예외 판정 오류 — 묶음을 미루는 중, 스탑 매도는 계속")
                .isEqualTo("[실제 매매] 준비 안 됨\n\n사유 rebalance-check-unavailable\n\n"
                        + "재선정 다음 맞추기의 회전율 예외를 판정하지 못해 이번 맞추기 묶음을 미루고 있습니다.\n스탑 매도는 계속합니다.");
        Map<String, Object> halted = new LinkedHashMap<>(exempt);
        halted.put("reason", "turnover");
        halted.put("rebalanceCheck", "account-drift");
        halted.put("uncounted", 2);
        assertThat(text(event("HALT", halted))).as("회전율 멈춤 글은 지금처럼 사유 코드뿐").isEqualTo("[실제 매매] 멈춤\n\n사유 turnover");

        for (String kind : List.of("HALT", "WINDOW_SUMMARY", "SKIPPED", "PASSWORD_FAILED", "STOPPED", "CANCEL_GAVE_UP", "SKIP_DAY", "ENABLE",
                "STOP_SELL", "RESTRICTED", "UNAVAILABLE", "TURNOVER_EXEMPT", "SOMETHING_NEW")) {
            String text = text(event(kind, Map.of("reason", "x")));
            assertThat(text).as(kind).isNotNull().doesNotContain("005930", "37주", "1234567", "1,234,567", "TOSS-ORDER-1", "99887766", "70000");
            assertThat(text.codePoints().noneMatch(cp -> Character.getType(cp) == Character.OTHER_SYMBOL)).as(kind + " 이모지 없음").isTrue();
        }
    }

    @Test
    @org.junit.jupiter.api.Disabled("QA-1153 재현 — 다음 커밋에서 고침")
    @DisplayName("QA-1153: 스탑 매도 글의 '덜 체결 n'은 있을 때만 붙음(0이면 예전 글 그대로) — 뿌리 번호는 적지 않음")
    void stopSellUnfilled() {
        assertThat(text(event("STOP_SELL", Map.of("sent", 0, "blocked", 0, "missed", 1, "unfilled", 1, "roots", List.of(901, 902)))))
                .isEqualTo("[실제 매매] 스탑 매도\n\n보냄 0 · 막힘 0 · 놓침 1 · 덜 체결 1");
        assertThat(text(event("STOP_SELL", Map.of("sent", 1, "blocked", 0, "missed", 0, "unfilled", 0))))
                .isEqualTo("[실제 매매] 스탑 매도\n\n보냄 1 · 막힘 0 · 놓침 0");
    }

    @Test
    @DisplayName("창 요약의 줄임 구절(ADR 0028 덧붙임 2026-11-27) — 줄임이 0이거나 칸이 없으면 예전 글 그대로, 1 이상이면 건수와 순자산 대비 부족 %만")
    void windowSummaryReducedPhrase() {
        String plain = "[실제 매매] 개장 10분 뒤 맞추기\n\n접수 3 · 체결 0 · 놓침 0\n건너뜀 0 · 막힘 0 · 미룸 0";
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3)))).isEqualTo(plain);
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3, "reduced", 0, "reducedPct", 1.5))))
                .as("0이면 % 칸이 있어도 글 불변").isEqualTo(plain);
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3, "reduced", "둘", "reducedPct", 1.5))))
                .as("정수가 아니면 0").isEqualTo(plain);
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3, "reduced", 2, "reducedPct", 1.5))))
                .isEqualTo(plain + "\n\n• 현금 부족으로 줄여 낸 매수 2건\n   └ 부족 순자산의 1.50%");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "accepted", 3, "unknown", 1, "reduced", 1,
                "reducedPct", new java.math.BigDecimal("0.04"))))).endsWith("결과 모름 1\n\n• 현금 부족으로 줄여 낸 매수 1건\n   └ 부족 순자산의 0.04%");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "reduced", 1, "reducedPct", "005930 37주"))))
                .as("%가 숫자가 아니면 건수만 — 다른 글이 실리지 않음").endsWith("\n\n• 현금 부족으로 줄여 낸 매수 1건");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC_AT", "reduced", 1, "reducedPct", 1234567))))
                .as("범위(0~100) 밖 숫자는 싣지 않음").endsWith("\n\n• 현금 부족으로 줄여 낸 매수 1건");
    }

    @Test
    @DisplayName("QA-349: 끄기 알림 — 바로 꺼졌으면(to OFF) '꺼짐'과 미체결 없음, 끄는 중(STOPPING)이거나 to가 없으면 '미체결 취소 중'")
    void disableNoticeFollowsResultingState() {
        assertThat(text(event("DISABLE", Map.of("from", "LIVE", "to", "OFF"))))
                .isEqualTo("[실제 매매] 끄기\n\n꺼짐 · 이 기능의 미체결 주문 없음");
        assertThat(text(event("DISABLE", Map.of("from", "LIVE", "to", "STOPPING"))))
                .isEqualTo("[실제 매매] 끄기\n\n새 주문 멈춤 · 미체결 취소 중");
        assertThat(text(event("DISABLE", Map.of("from", "HALTED", "to", "꺼짐 <b>"))))
                .as("모르는 값은 예전 글 — detail의 글자를 그대로 싣지 않음").isEqualTo("[실제 매매] 끄기\n\n새 주문 멈춤 · 미체결 취소 중");
    }

    @Test
    @DisplayName("사유 코드가 코드 모양이 아니면(토스 오류 문구 등) 'unknown', 건수가 정수가 아니면 0")
    void sanitizes() {
        assertThat(text(event("HALT", Map.of("reason", "토스 오류 문구 <script>"))))
                .isEqualTo("[실제 매매] 멈춤\n\n사유 unknown");
        assertThat(text(event("WINDOW_SUMMARY", Map.of("window", "SYNC", "accepted", "5개", "filled", 2.5))))
                .isEqualTo("[실제 매매] 시가 맞추기\n\n접수 0 · 체결 0 · 놓침 0\n건너뜀 0 · 막힘 0 · 미룸 0");
        assertThat(text(new RealTradeStore.Event(1, "KR", Instant.EPOCH, "bad kind", null, null, true, null))).isNull();
    }

    @Test
    @DisplayName("서식 — 제목은 MarkdownV2 굵은 글씨, 사유 코드의 하이픈은 이스케이프")
    void markdownShape() {
        assertThat(RealTradeNotices.text(event("HALT", Map.of("reason", "unknown-order")))).isEqualTo("*\\[실제 매매\\] 멈춤*\n\n*사유* unknown\\-order");
    }
}
