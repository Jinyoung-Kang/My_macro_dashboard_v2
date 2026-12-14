package com.macrodash.feature.paper;

import com.macrodash.read.StoreReader;
import com.macrodash.store.PaperStore.Book;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 프레임 제안 승인의 '첫 효과' 안내({@link FrameApprovalHint}) — 시장별 다음 정기 결정 시각(결정 시각 전·결정 창 안·기한 뒤·주말·정규장 중, 개장 전 결정
 * 판을 끈 판과 켠 판), 쉬는 시장·달력 없음은 모름(null), 최근 7일 설정 변경. 읽기만 하는 계산입니다. 날짜는 2026-12-11(금)~12-15(화) 주변이고
 * 값은 모두 합성입니다.
 */
class FrameApprovalHintTest {

    private static final LocalDate KR_START = LocalDate.of(2026, 11, 30);

    private FakePaperStore store;
    private StoreReader reader;
    private PaperSettingsService settings;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        store.dbNow = kst("2026-12-01T09:00:00");
        settings = PaperFixtures.settings(store);
        store.initSettingsIfAbsent(settings.defaultsJson());
        reader = PaperFixtures.quietReader();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026, 2027));
        for (PaperBooks.Definition d : PaperBooks.KR) {
            store.books.put(d.code(), new Book(d.code(), d.kind(), d.label(), 100_000_000, null, PaperBooks.ACTIVE,
                    PaperFixtures.FRI_CLOSE, Book.MARKET_KR, Book.CURRENCY_KRW));
        }
    }

    /** KST 벽시계 글("2026-12-14T06:55:00") → 순간. */
    private static Instant kst(String local) {
        return java.time.LocalDateTime.parse(local).atZone(com.macrodash.Kst.ZONE).toInstant();
    }

    private static PaperConfig krConfig() {
        return new PaperConfig(true, PaperFixtures.FRI, 100_000, KR_START, PaperConfig.DEFAULT_KR_INITIAL_CASH);
    }

    private Map<String, Object> view(String nowKst) {
        return view(nowKst, krConfig());
    }

    private Map<String, Object> view(String nowKst, PaperConfig config) {
        return new FrameApprovalHint(store, new PaperMarkets(store, reader), config, Clock.fixed(kst(nowKst), ZoneOffset.UTC)).view();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> market(Map<String, Object> view, String code) {
        return ((List<Map<String, Object>>) view.get("markets")).stream().filter(row -> code.equals(row.get("market"))).findFirst()
                .orElseThrow();
    }

    /** 개장 전 결정 판(ADR 0039)을 켭니다 — 미국 개장 45분 전, 한국 개장 120분 전(운영 값과 같은 분). */
    private void decideBeforeOpen() {
        ObjectNode body = (ObjectNode) store.settings.body();
        body.put("decisionBeforeOpenMinutes", 45);
        ((ObjectNode) body.get("kr")).put("decisionBeforeOpenMinutes", 120);
    }

    @Test
    @DisplayName("끈 판(미국 세션 다음 날 07:30·기한 12:00): 결정 시각 전이면 그 세션의 결정, 창 안이면 창과 다음 세션의 결정, 기한 뒤면 다음 세션의 결정")
    void usNextDecisionAroundTheDecisionTime() {
        // 12-11(금) 세션은 12-12(토) 06:00 KST에 끝남 → 결정 순간 12-12 07:30 KST.
        Map<String, Object> before = market(view("2026-12-12T07:00:00"), "US");
        assertThat(before.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-11", "atKst", "2026-12-12 07:30 KST"));
        assertThat(before.get("openWindow")).isNull();
        assertThat(before.get("sessionOpen")).isEqualTo(false);
        assertThat(before.get("dormantReason")).isNull();

        Map<String, Object> inWindow = market(view("2026-12-12T08:00:00"), "US");
        assertThat(inWindow.get("openWindow")).isEqualTo(Map.of("tradingDate", "2026-12-11", "sinceKst", "2026-12-12 07:30 KST",
                "deadlineKst", "2026-12-12 12:00 KST"));
        assertThat(inWindow.get("nextDecision")).as("주말을 건너 12-14(월) 세션의 결정")
                .isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 07:30 KST"));

        Map<String, Object> after = market(view("2026-12-12T13:00:00"), "US");
        assertThat(after.get("openWindow")).isNull();
        assertThat(after.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 07:30 KST"));
    }

    @Test
    @DisplayName("끈 판 한국(세션 그날 22:30·기한 다음 날 01:00): 마감 뒤에는 그날 밤 결정, 창 안이면 창과 다음 세션의 결정")
    void krNextDecisionAroundTheDecisionTime() {
        Map<String, Object> evening = market(view("2026-12-14T16:00:00"), "KR");
        assertThat(evening.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-14 22:30 KST"));
        assertThat(evening.get("openWindow")).isNull();
        assertThat(evening.get("sessionOpen")).isEqualTo(false);

        Map<String, Object> night = market(view("2026-12-14T23:00:00"), "KR");
        assertThat(night.get("openWindow")).isEqualTo(Map.of("tradingDate", "2026-12-14", "sinceKst", "2026-12-14 22:30 KST",
                "deadlineKst", "2026-12-15 01:00 KST"));
        assertThat(night.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-15", "atKst", "2026-12-15 22:30 KST"));
    }

    @Test
    @DisplayName("개장 전 결정 판(12-14 06:55 KST — 제안 #18을 승인한 때): 한국은 5분 뒤 07:00, 미국은 그날 밤 22:45의 정기 결정이 첫 효과")
    void beforeOpenTimingOnTheIncidentMorning() {
        decideBeforeOpen();
        Map<String, Object> view = view("2026-12-14T06:55:00");

        assertThat(view.get("asOfKst")).isEqualTo("2026-12-14 06:55 KST");
        assertThat(market(view, "US").get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-11", "atKst", "2026-12-14 22:45 KST"));
        assertThat(market(view, "KR").get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-11", "atKst", "2026-12-14 07:00 KST"));
        assertThat(market(view, "KR").get("openWindow")).isNull();

        // 07:10 — 한국 결정 창 안(기한은 개장 30분 전): 창과 그다음 세션의 결정을 함께.
        Map<String, Object> kr = market(view("2026-12-14T07:10:00"), "KR");
        assertThat(kr.get("openWindow")).isEqualTo(Map.of("tradingDate", "2026-12-11", "sinceKst", "2026-12-14 07:00 KST",
                "deadlineKst", "2026-12-14 08:30 KST"));
        assertThat(kr.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 07:00 KST"));

        // 주말(12-12 토 13:00)에도 미국 금요일 세션의 결정은 월요일 개장 전입니다.
        assertThat(market(view("2026-12-12T13:00:00"), "US").get("nextDecision"))
                .isEqualTo(Map.of("tradingDate", "2026-12-11", "atKst", "2026-12-14 22:45 KST"));
    }

    @Test
    @DisplayName("정규장 중이면 sessionOpen이 참 — 다음 정기 결정은 그 세션이 끝난 뒤의 것(장중 판단이 먼저 새 판을 읽을 수 있음)")
    void sessionOpenDuringRegularHours() {
        decideBeforeOpen();
        Map<String, Object> kr = market(view("2026-12-14T10:00:00"), "KR");
        assertThat(kr.get("sessionOpen")).isEqualTo(true);
        assertThat(kr.get("openWindow")).isNull();
        assertThat(kr.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 07:00 KST"));

        // 12-15 00:30 KST = 뉴욕 12-14 10:30(정규장 중) — 22:45의 결정과 그 기한(15분)은 지났습니다.
        Map<String, Object> us = market(view("2026-12-15T00:30:00"), "US");
        assertThat(us.get("sessionOpen")).isEqualTo(true);
        assertThat(us.get("openWindow")).isNull();
        assertThat(us.get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 22:45 KST"));
        assertThat(market(view("2026-12-15T00:30:00"), "KR").get("sessionOpen")).isEqualTo(false);
    }

    @Test
    @DisplayName("쉬는 시장은 사유만, 공휴일 목록이 닿지 않는 달력은 모름(null) — 시각을 짐작하지 않고 미국 줄은 그대로 나온다")
    void dormantOrUnknownCalendarsGiveNoTimes() {
        // 한국 출발일 설정이 없고 한국 계좌가 시작 전 → 정기 작업이 쉼.
        store.books.clear();
        Map<String, Object> dormant = view("2026-12-14T06:55:00", PaperFixtures.config());
        assertThat(market(dormant, "KR").get("dormantReason")).isEqualTo(PaperConfig.KR_START_MISSING);
        assertThat(market(dormant, "KR").get("nextDecision")).isNull();
        assertThat(market(dormant, "KR").get("sessionOpen")).isNull();
        assertThat(market(dormant, "US").get("nextDecision")).isNotNull();

        // 2027년 공휴일 목록이 없으면 12월 중순의 앞 창(20거래일)이 달력 밖 — 결정 작업도 '달력 없음'으로 서는 때.
        setUp();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026));
        Map<String, Object> unknown = view("2026-12-14T06:55:00");
        assertThat(market(unknown, "KR").get("dormantReason")).isNull();
        assertThat(market(unknown, "KR").get("nextDecision")).isNull();
        assertThat(market(unknown, "KR").get("openWindow")).isNull();
        assertThat(market(unknown, "KR").get("sessionOpen")).isNull();
        // 끈 판의 미국: 12-11 세션의 결정(12-12 07:30)과 기한은 지났으므로 12-14 세션의 결정.
        assertThat(market(unknown, "US").get("nextDecision")).isEqualTo(Map.of("tradingDate", "2026-12-14", "atKst", "2026-12-15 07:30 KST"));
    }

    @Test
    @DisplayName("최근 설정 변경: 7일 안의 판만 최근 순으로(판·바뀐 키·시각 — 본문 없음), 처음 값(v1)과 7일보다 앞의 판은 뺀다")
    @SuppressWarnings("unchecked")
    void recentSettingsChangesWithinSevenDays() {
        store.dbNow = kst("2026-12-05T10:00:00");
        store.saveSettings(store.settings.body(), List.of("apiDailyCallCap"));                 // v2 — 9일 전
        store.dbNow = kst("2026-12-10T22:07:00");
        store.saveSettings(store.settings.body(), List.of("frameworkTokenBudget"));            // v3
        store.dbNow = kst("2026-12-14T16:45:00");
        store.saveSettings(store.settings.body(), List.of("intradayValues", "kr.intradayValues"));   // v4

        Map<String, Object> changes = (Map<String, Object>) view("2026-12-14T17:00:00").get("settingsChanges");

        assertThat(changes.get("days")).isEqualTo(7);
        assertThat(changes.get("truncated")).isEqualTo(false);
        assertThat((List<Map<String, Object>>) changes.get("rows")).containsExactly(
                Map.of("version", 4, "changedKeys", List.of("intradayValues", "kr.intradayValues"), "createdAtKst", "2026-12-14 16:45 KST"),
                Map.of("version", 3, "changedKeys", List.of("frameworkTokenBudget"), "createdAtKst", "2026-12-10 22:07 KST"));

        // 변경이 없으면 빈 목록(처음 값 v1은 변경이 아님).
        setUp();
        Map<String, Object> none = (Map<String, Object>) view("2026-12-02T09:00:00").get("settingsChanges");
        assertThat((List<?>) none.get("rows")).isEmpty();
        assertThat(none.get("truncated")).isEqualTo(false);
    }

    @Test
    @DisplayName("7일 안의 변경이 훑는 수(30판)를 넘으면 truncated — 보인 것이 전부가 아님을 알린다")
    @SuppressWarnings("unchecked")
    void manyRecentChangesAreMarkedTruncated() {
        store.dbNow = kst("2026-12-14T09:00:00");
        for (int i = 0; i < FrameApprovalHint.SETTINGS_SCAN + 1; i++) {
            store.saveSettings(store.settings.body(), List.of("apiDailyCallCap"));
        }
        Map<String, Object> changes = (Map<String, Object>) view("2026-12-14T17:00:00").get("settingsChanges");

        assertThat((List<?>) changes.get("rows")).hasSize(FrameApprovalHint.SETTINGS_SCAN);
        assertThat(changes.get("truncated")).isEqualTo(true);
    }
}
