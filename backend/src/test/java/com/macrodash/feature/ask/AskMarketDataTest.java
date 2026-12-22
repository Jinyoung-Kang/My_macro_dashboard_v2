package com.macrodash.feature.ask;

import com.macrodash.collector.CollectorClient;
import com.macrodash.config.AppProperties;
import com.macrodash.feature.insight.AnalyticsService;
import com.macrodash.feature.insight.RegimeLogService;
import com.macrodash.feature.institution.Sec13FService;
import com.macrodash.feature.macro.LiquidityService;
import com.macrodash.feature.macro.MacroService;
import com.macrodash.feature.macro.SectorService;
import com.macrodash.feature.positioning.CotService;
import com.macrodash.feature.positioning.KrFlowsService;
import com.macrodash.feature.positioning.KrxService;
import com.macrodash.feature.positioning.RadarService;
import com.macrodash.feature.snapshot.SnapshotTextService;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Snapshot;
import com.macrodash.store.StoreRepository;
import com.macrodash.support.AskSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 문답의 시장 자료 — 수집기를 부르지 않는가, 어느 절을 고르는가, 국면 자료에 사후 통계가 섞이지 않는가. */
class AskMarketDataTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CollectorClient collector = mock(CollectorClient.class);
    private final StoreRepository repository = mock(StoreRepository.class);

    /** 원본 데이터 글까지 실제 서비스로 만든 것 — 저장소와 수집기만 가짜. */
    private AskMarketData real() {
        AppProperties properties = mock(AppProperties.class);
        when(properties.resolvedReadMode()).thenReturn(AppProperties.ReadMode.AUTO);
        when(repository.readSnapshot(anyString())).thenReturn(Optional.empty());
        StoreReader store = new StoreReader(repository, collector, properties);
        KrxService krx = new KrxService(store, collector);
        SnapshotTextService texts = new SnapshotTextService(new MacroService(store, collector), new LiquidityService(store), new SectorService(store),
                new CotService(store), krx, new RadarService(store, repository, collector), new Sec13FService(store),
                new KrFlowsService(store, repository, krx));
        return new AskMarketData(store, texts, new AnalyticsService(store), mock(RegimeLogService.class));
    }

    private void stored(String name, Duration age) throws Exception {
        when(repository.readSnapshot(name)).thenReturn(Optional.of(new Snapshot(name, MAPPER.readTree("""
                {"source":"시험 자료","sourceKind":"daum","isHistorical":false,
                 "rows":[{"rank":1,"code":"999001","name":"가상종목","netAmountEok":123.4,"price":7000,"changePct":1.5}]}
                """), "json", "ok", null, Instant.now().minus(age))));
    }

    @Test
    @DisplayName("저장본이 하나도 없으면 시장 자료를 싣지 않고 수집기를 한 번도 부르지 않는다")
    void neverWakesTheCollectorWithoutSnapshots() {
        assertThat(real().sections("금리와 수급 어때", true)).isEmpty();
        verifyNoInteractions(collector);
    }

    @Test
    @DisplayName("수급 레이더의 세 저장본 가운데 하나만 없어도 싣지 않고, 셋이 다 있으면 다른 저장본이 없거나 오래됐어도 수집기를 부르지 않는다")
    void theTextReadsOnlyTheCheckedRadarSnapshots() throws Exception {
        AskMarketData data = real();
        for (String missing : AskMarketData.RADAR) {
            for (String name : AskMarketData.RADAR) {
                stored(name, Duration.ofDays(3));
            }
            when(repository.readSnapshot(missing)).thenReturn(Optional.empty());
            assertThat(data.sections("수급 어때", true)).as(missing).isEmpty();
        }
        for (String name : AskMarketData.RADAR) {
            stored(name, Duration.ofDays(3));
        }
        List<AskSource> sections = data.sections("수급 어때", true);

        assertThat(sections).extracting(AskSource::key).containsExactly("market:krx", "market:radar");
        assertThat(sections.get(1).body().toString()).contains("가상종목").contains("123.40억원").doesNotContain("=====");
        verifyNoInteractions(collector);
    }

    @Test
    @DisplayName("실제 원본 데이터 글의 절 제목이 고르는 목록과 하나도 어긋나지 않는다")
    void everySectionTitleExists() throws Exception {
        AskMarketData data = real();
        for (String name : AskMarketData.RADAR) {
            stored(name, Duration.ofHours(1));
        }
        assertThat(data.sections("금리 물가 위험 유동성 섹터 투기 수급 13f", true)).extracting(AskSource::key).containsExactly("market:macro",
                "market:advanced", "market:risk", "market:liquidity", "market:sector", "market:cot", "market:krx", "market:radar", "market:13f");
        assertThat(data.sections("수급", false)).as("미국만 물으면 한국 절은 빼고 기본 절로").extracting(AskSource::key)
                .containsExactly("market:macro", "market:risk");
    }

    @Test
    @DisplayName("절마다 읽는 법 줄을 함께 싣고, 꼬리와 다른 절은 섞이지 않으며, 수집 시각이 기준 시각이 된다")
    void sectionsAreCutCleanly() {
        StoreReader store = mock(StoreReader.class);
        when(store.quietly(org.mockito.ArgumentMatchers.any())).thenAnswer(in -> ((java.util.function.Supplier<?>) in.getArgument(0)).get());
        when(store.readStored(anyString())).thenAnswer(in -> Optional.of(new Snapshot(in.getArgument(0), MAPPER.createObjectNode(), "json", "ok", null, Instant.EPOCH)));
        SnapshotTextService texts = mock(SnapshotTextService.class);
        when(texts.fullText()).thenReturn("""
                [머리말]
                생성 시각: 2099-01-02 10:00 KST
                표기: 최신값 | 전일
                성격 표기: [추정치] 대용값
                ========================================================================

                ## 거시경제 매크로 지표
                - 수집 시각: 2099-01-02 09:30 KST
                ### 금리
                - 시험 10년물: 4.12%

                ## 기관 13F 포트폴리오
                - 13F 줄
                ========================================================================
                꼬리 안내
                """);
        AskMarketData data = new AskMarketData(store, texts, mock(AnalyticsService.class), mock(RegimeLogService.class));

        List<AskSource> found = data.sections("금리랑 13F", true);

        assertThat(found).extracting(AskSource::key).containsExactly("market:macro", "market:13f");
        AskSource macro = found.get(0);
        assertThat(macro.title()).isEqualTo("시장 자료 · 거시경제 매크로 지표");
        assertThat(macro.asOf()).isEqualTo(Instant.parse("2099-01-02T00:30:00Z"));
        assertThat(macro.body()).containsEntry("읽는 법", List.of("표기: 최신값 | 전일", "성격 표기: [추정치] 대용값"))
                .containsEntry("내용", List.of("- 수집 시각: 2099-01-02 09:30 KST", "### 금리", "- 시험 10년물: 4.12%"));
        assertThat(found.get(1).body()).containsEntry("내용", List.of("- 13F 줄"));
        assertThat(found.get(1).asOf()).isNull();
    }

    @Test
    @DisplayName("국면 자료는 판정과 입력, 최근 기록의 다섯 칸만 — 전환 뒤의 움직임(confirmed·afterBaseline)은 응답에 있어도 싣지 않는다")
    void regimeCarriesNoAfterTheFactStatistics() {
        AnalyticsService analytics = mock(AnalyticsService.class);
        Map<String, Map<String, Object>> inputs = new LinkedHashMap<>();
        inputs.put("curve10y3m", Map.of("value", -0.123, "asOf", "2099-01-02"));
        inputs.put("liquidity4w", Map.of("value", 0.0456, "asOf", "2099-01-01"));
        when(analytics.regimeNow()).thenReturn(new AnalyticsService.RegimeReading(
                com.macrodash.analytics.Regime.classify(-0.123, -0.4, 3.1, 0.0456), inputs));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("date", "2099-01-02");
        entry.put("code", "RECOVERY");
        entry.put("label", "회복");
        entry.put("inputs", MAPPER.valueToTree(Map.of("hyOas", Map.of("value", 3.1, "asOf", "2099-01-01"))));
        entry.put("missing", List.of());
        entry.put("ruleVersion", "v9");
        entry.put("confirmed", "전환확정표시");
        entry.put("afterBaseline", Map.of("SPY", 77.7));
        RegimeLogService log = mock(RegimeLogService.class);
        when(log.recent(anyInt(), anyBoolean())).thenReturn(Map.of("available", true, "entries", List.of(entry), "confirmed", "전환확정표시"));
        StoreReader store = mock(StoreReader.class);
        when(store.quietly(org.mockito.ArgumentMatchers.any())).thenAnswer(in -> ((java.util.function.Supplier<?>) in.getArgument(0)).get());

        AskSource regime = new AskMarketData(store, mock(SnapshotTextService.class), analytics, log).regime();

        assertThat(regime.key()).isEqualTo("regime");
        assertThat(regime.aiWritten()).isFalse();
        String body = regime.body().toString();
        assertThat(body).contains("-0.12%p").contains("+0.046조 달러").contains("회복(RECOVERY)").contains("하이일드 스프레드=3.10%p");
        assertThat(body).doesNotContain("전환확정표시", "77.7", "confirmed", "afterBaseline", "v9");
        verify(store, never()).readStored(anyString());
    }
}
