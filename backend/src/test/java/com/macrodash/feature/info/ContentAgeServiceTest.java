package com.macrodash.feature.info;

import com.macrodash.analytics.ContentAge.State;
import com.macrodash.analytics.KrxCalendar;
import com.macrodash.analytics.UsMarketCalendar;
import com.macrodash.feature.info.ContentAgeService.Age;
import com.macrodash.feature.info.ContentAgeService.Check;
import com.macrodash.feature.paper.MarketCalendars;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 자료 날짜 점검의 표와 읽기(ADR 0061) — 저장본은 메모리 대역이고 값은 지어낸 것입니다. DB에서 꺼내는 SQL은 {@code StoreRepositoryContentDateDbTest}. */
class ContentAgeServiceTest {

    /** QA-1054의 수집 시각 — 2026-12-16 15:17 KST. */
    private static final Instant NOW = Instant.parse("2026-12-16T06:17:00Z");

    private StoreReader reader;
    private MarketCalendars calendars;
    private PaperTelegram telegram;
    private final Map<String, Instant> collected = new HashMap<>();
    private ContentAgeService service;

    @BeforeEach
    void setUp() {
        reader = mock(StoreReader.class);
        calendars = mock(MarketCalendars.class);
        telegram = mock(PaperTelegram.class);
        when(telegram.configured()).thenReturn(true);
        when(calendars.us()).thenReturn(UsMarketCalendar.CALENDAR);
        when(calendars.kr()).thenReturn(new KrxCalendar(Map.of(2026, List.of(LocalDate.of(2026, 12, 25))), List.of()));
        when(reader.readStoredCollectedAt(anyCollection())).thenAnswer(call -> {
            Map<String, Instant> out = new HashMap<>(collected);
            out.keySet().retainAll(call.<Collection<String>>getArgument(0));
            return out;
        });
        service = new ContentAgeService(reader, calendars, telegram);
    }

    private void text(String name, String path, String date, Instant at) {
        collected.put(name, at);
        when(reader.readStoredText(name, path)).thenReturn(date);
    }

    private void entries(String name, String group, String path, Map<String, Integer> counts, Instant at) {
        collected.put(name, at);
        when(reader.readStoredEntryDates(name, group, path)).thenReturn(counts);
    }

    private void fred(String id, String date) {
        text(Datasets.fredSeries(id), "{points,-1,date}", date, NOW);
    }

    @Test
    @DisplayName("QA-1054: 방금 받은 종가 저장본의 끝 봉이 하루 전이면 그 태스크의 사건 하나 — 이름·받은 날짜·기다리는 날짜가 사유에")
    void agedQuotesBecomeAnIncident() {
        entries(Datasets.SNAP_PAPER_QUOTES, "tickers", "{dates,-1}", Map.of("2026-12-14", 600, "2026-12-15", 4), NOW);

        Check check = service.check(NOW);

        assertThat(check.tasks()).containsEntry("paper_quotes", State.AGED);
        assertThat(check.incidents()).singleElement().satisfies(incident -> {
            assertThat(incident.key()).isEqualTo("paper_quotes|aged");
            assertThat(incident.kind()).isEqualTo("aged");
            assertThat(incident.kindLabel()).isEqualTo("자료 날짜가 멈춤");
            assertThat(incident.reason()).isEqualTo("paper.quotes 2026-12-14(기다리는 날짜 2026-12-15)");
            assertThat(incident.episode()).isEqualTo("2026-12-14");
            assertThat(incident.since()).isNull();
        });
    }

    @Test
    @DisplayName("한 태스크의 여러 저장본은 사건 하나 — 이름은 셋까지, 회차는 가장 이른 자료 날짜")
    void oneIncidentPerTask() {
        fred("DGS2", "2026-12-04");
        fred("DGS10", "2026-12-03");
        fred("DGS30", "2026-12-04");
        fred("T10YIE", "2026-12-04");
        fred("DGS3MO", "2026-12-15");

        assertThat(service.check(NOW).incidents()).singleElement().satisfies(incident -> {
            assertThat(incident.task()).isEqualTo("fred_series");
            assertThat(incident.reason()).contains("fred.series.DGS2 ", "fred.series.DGS10 ", "fred.series.DGS30 ").endsWith(" 외 1")
                    .doesNotContain("T10YIE", "DGS3MO");
            assertThat(incident.episode()).isEqualTo("2026-12-03");
        });
    }

    @Test
    @DisplayName("한 번도 저장되지 않은 저장본은 UNKNOWN으로 보이되 사건도 회복도 만들지 않고, 저장된 뒤 새로 저장되지 않으면 멈춘 것이 된다")
    void neverStoredThenNotSaved() {
        Age missing = service.ages(NOW).get(Datasets.SNAP_US_BREADTH);
        assertThat(missing.collectedAt()).isNull();
        assertThat(missing.state()).isEqualTo(State.UNKNOWN);
        assertThat(service.check(NOW).incidents()).isEmpty();
        assertThat(service.check(NOW).tasks()).containsEntry("us_breadth", State.UNKNOWN);

        // 세션마다 한 번 받는 태스크: 받지 못한 다음 회차가 '할 일 없음'으로 끝나 실행 기록은 정상이고 저장본만 옛 세션에 남습니다.
        text(Datasets.SNAP_US_BREADTH, "{session}", "2026-12-14", Instant.parse("2026-12-14T23:10:00Z"));
        Instant beforeDeadline = Instant.parse("2026-12-16T11:59:00Z");      // 뉴욕 06:59
        assertThat(service.check(beforeDeadline).tasks()).containsEntry("us_breadth", State.OK);
        assertThat(service.check(beforeDeadline.plusSeconds(60)).incidents()).singleElement().satisfies(incident -> {
            assertThat(incident.key()).isEqualTo("us_breadth|aged");
            assertThat(incident.reason()).contains("market.breadth.spx 2026-12-14(기다리는 날짜 2026-12-15)", SourceIncidents.NOT_SAVED_MARK);
        });
    }

    @Test
    @DisplayName("순유동성은 채우기 전 날짜 — 주간 두 시계열 가운데 묵은 쪽으로 보고, 그 칸이 없는 옛 저장본은 UNKNOWN")
    void netLiquidityUsesComponentDates() {
        text(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WALCL}", "2026-12-09", NOW);
        when(reader.readStoredText(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WTREGEN}")).thenReturn("2026-12-02");
        Age age = service.ages(NOW).get(Datasets.SNAP_FED_LIQUIDITY);
        assertThat(age.contentDate()).isEqualTo("2026-12-02");
        assertThat(age.state()).isEqualTo(State.AGED);

        when(reader.readStoredText(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WTREGEN}")).thenReturn(null);
        collected.put(Datasets.SNAP_FED_LIQUIDITY, NOW.plusSeconds(1));
        assertThat(service.ages(NOW).get(Datasets.SNAP_FED_LIQUIDITY).state()).isEqualTo(State.UNKNOWN);
        assertThat(service.check(NOW).tasks()).containsEntry("fed_liquidity", State.UNKNOWN);
    }

    @Test
    @DisplayName("QA-1163: 연준이 목요일 발표를 연휴 뒤 월요일로 미룬 주는 정상이고, 발표를 거른 주는 다음 발표 전에 알린다")
    void netLiquidityWaitsForAHolidayRelease() {
        // 12-24(목) 연방정부 휴무와 12-25(금) 성탄절로 12-16(수) 값 다음의 H.4.1이 12-28(월) 16:30(뉴욕)으로 밀렸습니다. 2020년에도 12-28(월)이었습니다.
        assertThat(netLiquidity("2026-12-16", "2026-12-28T14:04:30+09:00")).as("거짓 알림이 난 시각").isEqualTo(State.OK);
        assertThat(netLiquidity("2026-12-16", "2026-12-28T16:29:00-05:00")).as("발표 직전").isEqualTo(State.OK);
        assertThat(netLiquidity("2020-12-16", "2020-12-28T16:29:00-05:00")).as("2020년의 발표 직전").isEqualTo(State.OK);

        // 평소 주: 12-02(수) 값 다음의 발표는 12-10(목). 거르면 그다음 발표 12-17(목)보다 하루 앞서 멈춘 것이 됩니다.
        assertThat(netLiquidity("2026-12-02", "2026-12-10T16:29:00-05:00")).isEqualTo(State.OK);
        assertThat(netLiquidity("2026-12-02", "2026-12-15T23:59:59-05:00")).as("13일째").isEqualTo(State.OK);
        assertThat(netLiquidity("2026-12-02", "2026-12-16T00:00:00-05:00")).as("14일째").isEqualTo(State.AGED);
    }

    /** 두 주간 시계열의 끝 날짜가 모두 {@code date}인 저장본을 {@code now}에 본 판정. */
    private State netLiquidity(String date, String now) {
        Instant at = OffsetDateTime.parse(now).toInstant();
        text(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WALCL}", date, at);
        when(reader.readStoredText(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WTREGEN}")).thenReturn(date);
        return service.ages(at).get(Datasets.SNAP_FED_LIQUIDITY).state();
    }

    @Test
    @DisplayName("수집 시각이 그대로면 다시 읽지 않고, 바뀐 저장본만 다시 읽는다 — 읽지 못한 것은 기억하지 않는다")
    void readsOnlyWhatChanged() {
        entries(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}", Map.of("2026-12-15", 104), NOW);
        text(Datasets.SNAP_FSC_PRICES_META, "{latestBasDt}", "2026-12-15", NOW);
        service.ages(NOW);
        service.ages(NOW.plusSeconds(300));
        verify(reader, times(1)).readStoredEntryDates(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}");

        entries(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}", Map.of("2026-12-16", 104), NOW.plusSeconds(600));
        assertThat(service.ages(NOW).get(Datasets.SNAP_KR_PAPER_QUOTES).contentDate()).isEqualTo("2026-12-16");
        verify(reader, times(1)).readStoredText(Datasets.SNAP_FSC_PRICES_META, "{latestBasDt}");

        collected.put(Datasets.SNAP_FSC_PRICES_META, NOW.plusSeconds(900));
        when(reader.readStoredText(Datasets.SNAP_FSC_PRICES_META, "{latestBasDt}")).thenThrow(new IllegalStateException("DB")).thenReturn("2026-12-16");
        assertThat(service.ages(NOW).get(Datasets.SNAP_FSC_PRICES_META).state()).isEqualTo(State.UNKNOWN);
        assertThat(service.ages(NOW).get(Datasets.SNAP_FSC_PRICES_META).contentDate()).isEqualTo("2026-12-16");
    }

    @Test
    @DisplayName("한국 달력을 열지 못하면 한국 저장본만 UNKNOWN이고 미국 판정은 그대로다")
    void calendarFailureStaysInItsMarket() {
        when(calendars.kr()).thenThrow(new IllegalStateException("공휴일 저장본 없음"));
        entries(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}", Map.of("2026-12-01", 104), NOW);
        entries(Datasets.SNAP_FX_HISTORY, "series", "{dates,-1}", Map.of("2026-12-14", 4), NOW);

        Check check = service.check(NOW);

        assertThat(check.tasks()).containsEntry("kr_paper_quotes", State.UNKNOWN).containsEntry("fx_history", State.AGED);
    }

    @Test
    @DisplayName("한국 관측치는 받으려던 세션이 아니라 받은 봉의 날짜로 본다 — 앞날 봉만 오면 23:30부터 멈춘 것")
    void koreanQuotesUseTheReceivedBars() {
        entries(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}", Map.of("2026-12-15", 104), NOW);
        Instant due = Instant.parse("2026-12-16T14:30:00Z");      // KST 23:30

        assertThat(service.check(due.minusSeconds(60)).tasks()).containsEntry("kr_paper_quotes", State.OK);
        assertThat(service.check(due.plusSeconds(60)).tasks()).containsEntry("kr_paper_quotes", State.AGED);
    }

    @Test
    @DisplayName("COT는 여섯 계약 가운데 가장 묵은 날짜로 본다 — 한 계약만 멈춰도 멈춘 것")
    void cotUsesTheOldestContract() {
        entries(Datasets.SNAP_COT_HISTORY, "assets", "{rows,-1,date}", Map.of("2026-12-08", 6), NOW);
        assertThat(service.check(NOW).tasks()).containsEntry("cot_history", State.OK);

        entries(Datasets.SNAP_COT_HISTORY, "assets", "{rows,-1,date}", Map.of("2026-12-08", 5, "2026-08-04", 1), NOW.plusSeconds(1));
        assertThat(service.check(NOW).incidents()).singleElement()
                .satisfies(incident -> assertThat(incident.reason()).contains("cot.multi_asset 2026-08-04"));
    }

    @Test
    @DisplayName("기한을 정하지 않은 저장본은 날짜만 보이고 사건·판정을 만들지 않는다")
    void watchedOnly() {
        text(Datasets.SNAP_KRX_FUTURES, "{rows,-1,date}", "2025-01-02", NOW);

        Age age = service.ages(NOW).get(Datasets.SNAP_KRX_FUTURES);
        assertThat(age.contentDate()).isEqualTo("2025-01-02");
        assertThat(age.state()).isNull();
        assertThat(age.expected()).isNull();
        assertThat(service.ages(NOW)).doesNotContainKey(Datasets.SNAP_INFO_KRX_DAILY);
        assertThat(service.check(NOW).incidents()).isEmpty();
        assertThat(service.check(NOW).tasks()).doesNotContainKey("krx_futures");
    }

    @Test
    @DisplayName("운영 봇 값이 없으면(로컬·QA) 사건은 없고 저장본도 읽지 않는다 — 상태 화면의 칸은 그래도 채운다")
    void noIncidentsWithoutOpsBot() {
        when(telegram.configured()).thenReturn(false);
        entries(Datasets.SNAP_PAPER_QUOTES, "tickers", "{dates,-1}", Map.of("2026-12-01", 600), NOW);

        assertThat(service.check(NOW).incidents()).isEmpty();
        verify(reader, never()).readStoredCollectedAt(any());
        assertThat(service.ages(NOW).get(Datasets.SNAP_PAPER_QUOTES).state()).isEqualTo(State.AGED);
    }

    @Test
    @DisplayName("표의 태스크는 모두 출처 목록에 이름이 있다 — 알림에 태스크 코드가 그대로 나가지 않는다")
    void everyTaskHasALabel() {
        verify(reader, never()).readStoredText(anyString(), anyString());
        assertThat(service.check(NOW).tasks().keySet()).hasSize(12)
                .allSatisfy(task -> assertThat(InfoSources.label(task)).isNotEqualTo(task));
        assertThat(service.check(NOW.plus(Duration.ofDays(1))).incidents()).isEmpty();
    }
}
