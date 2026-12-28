package com.macrodash.feature.paper;

import com.macrodash.analytics.FigureCheck;
import com.macrodash.feature.ai.AiService;
import com.macrodash.read.StoreReader;
import com.macrodash.store.BriefingStore;
import com.macrodash.store.Datasets;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 마감 브리핑 작업({@link PaperBriefingJob}, ADR 0039): 스위치(기본 꺼짐), 보낼 창(마감 + N분 ~ + 3시간), 세션에 한 번(Claude 한 번·행 하나),
 * 의견을 받지 못한 날의 사실만 보내기(호출 실패·형식 오류·상한 — 다시 부르지 않음), 보내기 실패 뒤 같은 글 다시 보내기, 한국은 한국 봇.
 *
 * <p>미국 세션 2026-11-12(목, EST — 마감 21:00Z, 브리핑 21:30Z), 한국 세션 2026-12-02(수 — 마감 15:30 KST, 브리핑 16:00 KST = 07:00Z).
 */
class PaperBriefingJobTest {

    private static final LocalDate US_SESSION = LocalDate.of(2026, 11, 12);
    private static final Instant US_DUE = Instant.parse("2026-11-12T21:30:00Z");
    private static final LocalDate KR_SESSION = LocalDate.of(2026, 12, 2);
    private static final Instant KR_DUE = Instant.parse("2026-12-02T07:00:00Z");
    private static final String ANSWER = "{\"schemaVersion\":1,\"headline\":\"금리가 지배한 하루\",\"reading\":\"해석\",\"accounts\":\"계좌 의견\","
            + "\"tomorrow\":[\"10년물 수준\"],\"strategy\":\"의견\",\"caveats\":null}";

    private FakePaperStore store;
    private StoreReader reader;
    private BriefingStore briefings;
    private AiService ai;
    private PaperTelegram telegram;
    private final Map<String, BriefingStore.Row> rows = new HashMap<>();
    private final List<String> sent = new ArrayList<>();
    private String sendError;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        store.dbNow = Instant.parse("2026-11-12T00:00:00Z");
        store.initSettingsIfAbsent(PaperFixtures.settings(store).defaultsJson());
        LocalDate started = LocalDate.of(2026, 11, 2);
        store.books.put(PaperBooks.CLAUDE, new Book(PaperBooks.CLAUDE, PaperBooks.KIND_CLAUDE, "Claude 계좌", 100_000, started,
                PaperBooks.ACTIVE, store.dbNow));
        store.states.put(PaperBooks.CLAUDE, new BookState(PaperBooks.CLAUDE, 100_000, 100_000, 0, 0, store.dbNow, store.dbNow,
                US_SESSION, store.dbNow));
        store.upsertNav(new NavRow(PaperBooks.CLAUDE, US_SESSION, 100_000, 100_000, 0, 0, true));
        reader = PaperFixtures.quietReader();
        ObjectNode macro = MAPPER.createObjectNode();
        macro.putArray("categories").addObject().putArray("items").addObject().put("key", "sp500").put("name", "S&P 500")
                .put("price", 6800.0).put("pct", -1.2);
        when(reader.readStored(Datasets.SNAP_MACRO_COLLECTED)).thenReturn(Optional.of(
                new Snapshot(Datasets.SNAP_MACRO_COLLECTED, macro, "json", "ok", null, US_DUE)));
        when(reader.read(eq(Datasets.SNAP_KR_HOLIDAYS), anyLong(), any())).thenReturn(Optional.of(KrFixtures.holidays(2026, 2027)));

        briefings = mock(BriefingStore.class);
        when(briefings.ready()).thenReturn(true);
        when(briefings.find(anyString(), any())).thenAnswer(in -> Optional.ofNullable(rows.get(in.getArgument(0) + " " + in.getArgument(1))));
        when(briefings.insertIfAbsent(any())).thenAnswer(in -> {
            BriefingStore.Row row = in.getArgument(0);
            return rows.putIfAbsent(row.market() + " " + row.sessionDate(), row) == null;
        });
        org.mockito.Mockito.doAnswer(in -> {
            String key = in.getArgument(0) + " " + in.getArgument(1);
            BriefingStore.Row r = rows.get(key);
            rows.put(key, new BriefingStore.Row(r.market(), r.sessionDate(), r.status(), r.facts(), r.response(), r.message(), r.model(),
                    r.usage(), r.error(), r.createdAt(), in.getArgument(2)));
            return null;
        }).when(briefings).markSent(anyString(), any(), any());
        ai = mock(AiService.class);
        answer(new AiService.StructuredResult(true, ANSWER, "end_turn", null, null, true, 9000L, 600L, 0L, 0L, 1200));
        telegram = mock(PaperTelegram.class);
        when(telegram.send(any(PaperTelegram.Channel.class), anyString())).thenAnswer(in -> {
            if (sendError == null) {
                sent.add(in.getArgument(0) + " " + in.getArgument(1));
            }
            return sendError;
        });
    }

    private void answer(AiService.StructuredResult result) {
        when(ai.structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt())).thenReturn(result);
    }

    private ObjectNode body() {
        return (ObjectNode) store.settings.body();
    }

    private void enable(boolean korea) {
        ObjectNode at = korea ? (ObjectNode) body().get("kr") : body();
        ((ObjectNode) at.get("briefing")).put("enabled", true);
    }

    private PaperBriefingJob.Result run(PaperMarket market, Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        PaperSettingsService settings = PaperFixtures.settings(store);
        PaperApiCalls calls = new PaperApiCalls(store, settings);
        FrameworkService framework = new FrameworkService(store, ai, settings, calls, MAPPER, 30, clock);
        return new PaperBriefingJob(store, briefings, reader, new PaperMarkets(store, reader), framework, calls, ai, telegram,
                PaperFixtures.config(), MAPPER, 30, clock).run(market);
    }

    private int aiCalls() {
        return org.mockito.Mockito.mockingDetails(ai).getInvocations().size();
    }

    @Test
    @DisplayName("스위치와 창: 기본 설정은 꺼짐(아무것도 읽지 않음) — 켜면 마감 + 30분 전에는 기다리고, 그 시각부터 세 시간 안에 한 번 만들어 보낸다. 그보다 "
            + "늦으면(서버가 오래 꺼져 있었음) 뒤늦게 보내지 않는다. 분 설정을 바꾸면 그 시각을 따른다")
    void switchAndWindow() {
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.OFF);
        verify(briefings, never()).find(anyString(), any());
        enable(false);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE.minusSeconds(1)).outcome()).isEqualTo(PaperBriefingJob.TOO_EARLY);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE.plus(PaperBriefingJob.WINDOW).plusSeconds(1)).outcome()).isEqualTo(PaperBriefingJob.TOO_LATE);
        assertThat(rows).isEmpty();
        assertThat(aiCalls()).isZero();

        ((ObjectNode) body().get("briefing")).put("afterCloseMinutes", 60);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE.plusSeconds(60)).outcome()).as("마감 60분 뒤로 옮김").isEqualTo(PaperBriefingJob.TOO_EARLY);
        PaperBriefingJob.Result result = run(UsPaperMarket.INSTANCE, US_DUE.plusSeconds(1800));
        assertThat(result.outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(result.session()).isEqualTo(US_SESSION);
    }

    @Test
    @DisplayName("세션에 한 번: 사실을 만들고 Claude를 한 번 불러 글을 미국 봇으로 보낸 뒤 행(OK·보낸 시각)과 작업 기록을 남긴다 — 다음 주기는 다시 부르지도 "
            + "보내지도 않는다. 호출은 하루 상한에 한 번 센다")
    void oncePerSession() {
        enable(false);
        PaperBriefingJob.Result first = run(UsPaperMarket.INSTANCE, US_DUE);
        assertThat(first.outcome()).isEqualTo(PaperBriefingJob.SENT);
        BriefingStore.Row row = rows.get("US " + US_SESSION);
        assertThat(row.status()).isEqualTo(BriefingStore.OK);
        assertThat(row.sentAt()).isEqualTo(US_DUE);
        assertThat(row.facts().get("session").asString()).isEqualTo(US_SESSION.toString());
        assertThat(row.facts().get("macro").get(0).get("key").asString()).isEqualTo("sp500");
        assertThat(row.response().get("headline").asString()).isEqualTo("금리가 지배한 하루");
        assertThat(row.usage().get("inputTokens").asLong()).isEqualTo(9000L);
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)).startsWith("US *\\[마감 브리핑\\] 미국 · 2026\\-11\\-12*").contains("금리가 지배한 하루").contains("*해석*")
                .contains(PaperTelegram.esc(Briefing.DISCLAIMER));
        assertThat(store.jobRuns).extracting(r -> r.job() + " " + r.outcome()).containsExactly("briefing SENT");
        assertThat(store.apiUsage.values()).extracting(u -> u.calls()).as("하루 호출 수에 한 번").containsExactly(1);

        assertThat(run(UsPaperMarket.INSTANCE, US_DUE.plusSeconds(60)).outcome()).isEqualTo(PaperBriefingJob.ALREADY_SENT);
        assertThat(aiCalls()).isEqualTo(1);
        assertThat(sent).hasSize(1);
        verify(ai, times(1)).structured(anyString(), org.mockito.ArgumentMatchers.startsWith(Briefing.PROMPT),
                org.mockito.ArgumentMatchers.contains(Briefing.INPUT_START), anyMap(), anyString(), anyInt());
    }

    @Test
    @DisplayName("의견을 받지 못한 날: 호출 실패·형식 오류·보내기 전 예외·하루 상한이면 사실만 담은 글(FACTS_ONLY, 까닭 한 줄)을 보내고 그 세션은 다시 "
            + "부르지 않는다")
    void factsOnlyWhenTheOpinionFails() {
        enable(false);
        answer(new AiService.StructuredResult(false, null, null, "TIMEOUT", "300초 안에 답이 없음", false, null, null, null, null, 300_000));
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        BriefingStore.Row row = rows.get("US " + US_SESSION);
        assertThat(row.status()).isEqualTo(BriefingStore.FACTS_ONLY);
        assertThat(row.response()).isNull();
        assertThat(row.error()).isEqualTo("[TIMEOUT] 300초 안에 답이 없음");
        assertThat(sent.get(0)).contains("의견은 싣지 못했습니다").contains("TIMEOUT").contains("S&P 500").doesNotContain("*해석*");
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE.plusSeconds(120)).outcome()).isEqualTo(PaperBriefingJob.ALREADY_SENT);
        assertThat(aiCalls()).as("재시도 없음").isEqualTo(1);

        rows.clear();
        answer(new AiService.StructuredResult(true, "{\"schemaVersion\":1,\"headline\":\"칸이 모자람\"}", "end_turn", null, null, true, 10L, 5L,
                0L, 0L, 10));
        run(UsPaperMarket.INSTANCE, US_DUE);
        assertThat(rows.get("US " + US_SESSION).error()).startsWith("응답 형식 오류");

        rows.clear();
        when(ai.structured(anyString(), anyString(), anyString(), anyMap(), anyString(), anyInt())).thenThrow(new IllegalStateException("키 없음"));
        run(UsPaperMarket.INSTANCE, US_DUE);
        assertThat(rows.get("US " + US_SESSION).error()).isEqualTo("호출을 보내지 못했습니다: 키 없음");

        rows.clear();
        int before = aiCalls();
        body().put("apiDailyCallCap", 5).put("apiScheduledReserve", 5);
        run(UsPaperMarket.INSTANCE, US_DUE);
        assertThat(rows.get("US " + US_SESSION).error()).as("정기 결정 몫의 예약은 쓰지 않음").startsWith("하루 호출 상한");
        assertThat(aiCalls()).isEqualTo(before);
    }

    @Test
    @DisplayName("숫자 대조(ADR 0058): 작업 기록에 대조한 수·못 찾은 수를 남기고, 저장한 글은 보낸 글과 같다 — 의견이 없는 날은 대조하지 않아 두 수가 null")
    void recordsTheFigureCheck() {
        enable(false);
        ObjectNode macro = MAPPER.createObjectNode();
        macro.putArray("categories").addObject().putArray("items").addObject().put("key", "sp500").put("name", "S&P 500")
                .put("price", 6812.34).put("pct", -1.23);
        when(reader.readStored(Datasets.SNAP_MACRO_COLLECTED)).thenReturn(Optional.of(
                new Snapshot(Datasets.SNAP_MACRO_COLLECTED, macro, "json", "ok", null, US_DUE)));
        answer(new AiService.StructuredResult(true, ANSWER.replace("\"해석\"", "\"지수는 1.23% 내렸고 금리는 7.77% 올랐다.\""), "end_turn", null, null, true,
                9000L, 600L, 0L, 0L, 1200));
        run(UsPaperMarket.INSTANCE, US_DUE);
        BriefingStore.Row row = rows.get("US " + US_SESSION);
        assertThat(sent).containsExactly("US " + row.message());
        tools.jackson.databind.JsonNode detail = store.jobRuns.get(0).detail();
        assertThat(detail.has("checked")).isTrue();
        assertThat(detail.has("missingTotal")).isTrue();
        if (FIGURE_CHECK_READY) {
            // 1.23%는 매크로 카드에 있고(부호를 적지 않은 숫자는 부호를 보지 않음) 7.77%는 자료에 없음
            assertThat(detail.get("checked").asInt()).isEqualTo(2);
            assertThat(detail.get("missingTotal").asInt()).isEqualTo(1);
            assertThat(PaperTelegram.plain(row.message())).contains("\n\n숫자 대조\n입력 자료에서 찾지 못한 숫자 1개: 7.77%.\n");
        }

        rows.clear();
        answer(new AiService.StructuredResult(false, null, null, "TIMEOUT", "300초 안에 답이 없음", false, null, null, null, null, 300_000));
        run(UsPaperMarket.INSTANCE, US_DUE);
        detail = store.jobRuns.get(1).detail();
        assertThat(detail.get("checked").isNull()).isTrue();
        assertThat(detail.get("missingTotal").isNull()).isTrue();
        assertThat(sent.get(1)).doesNotContain("숫자 대조");
    }

    /** 대조 클래스가 채워졌나 — 뼈대(늘 null)에서는 숫자를 단언하지 않습니다. */
    private static final boolean FIGURE_CHECK_READY = FigureCheck.check("5.25%", List.of(new FigureCheck.Source("s", false, "5.25%", List.of()))) != null;

    @Test
    @DisplayName("보내기 실패: 행은 남고 보낸 시각이 비어 다음 주기에 같은 글을 다시 보낸다 — Claude는 다시 부르지 않는다")
    void resendsWhenTelegramFails() {
        enable(false);
        sendError = "텔레그램 502";
        PaperBriefingJob.Result failed = run(UsPaperMarket.INSTANCE, US_DUE);
        assertThat(failed.outcome()).isEqualTo(PaperBriefingJob.SEND_FAILED);
        assertThat(failed.message()).isEqualTo("텔레그램 502");
        BriefingStore.Row row = rows.get("US " + US_SESSION);
        assertThat(row.sentAt()).isNull();
        assertThat(store.jobRuns).extracting(r -> r.outcome()).containsExactly(PaperBriefingJob.SEND_FAILED);

        sendError = null;
        PaperBriefingJob.Result again = run(UsPaperMarket.INSTANCE, US_DUE.plusSeconds(60));
        assertThat(again.outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(sent).containsExactly("US " + row.message());
        assertThat(rows.get("US " + US_SESSION).sentAt()).isEqualTo(US_DUE.plusSeconds(60));
        assertThat(aiCalls()).isEqualTo(1);
    }

    @Test
    @DisplayName("QA-1121 시장 값 저장본이 세션 마감 전에 받은 것이면 참고에 수집 시각을 한 줄 적는다 — 마감 뒤 저장본이면 붙지 않음")
    void saysWhenTheMarketValuesPredateTheClose() {
        ObjectNode macro = MAPPER.createObjectNode();
        macro.putArray("categories").addObject().putArray("items").addObject().put("key", "sp500").put("name", "S&P 500")
                .put("price", 6800.0).put("pct", -1.2);
        when(reader.readStored(Datasets.SNAP_MACRO_COLLECTED)).thenReturn(Optional.of(
                new Snapshot(Datasets.SNAP_MACRO_COLLECTED, macro, "json", "ok", null, Instant.parse("2026-11-12T20:00:00Z"))));
        enable(false);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(rows.get("US " + US_SESSION).facts().get("notes")).extracting(tools.jackson.databind.JsonNode::asString)
                .containsExactly("시장 값은 마감 전에 받은 것(수집 " + com.macrodash.Kst.stamp(Instant.parse("2026-11-12T20:00:00Z")) + ")");

        setUp();
        rows.clear();
        enable(false);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(rows.get("US " + US_SESSION).facts().get("notes")).isEmpty();
    }

    @Test
    @DisplayName("한국: 15:30 마감 + 30분(16:00 KST)에 한국 봇으로 — 장부가 그 세션을 아직 처리하지 않아(밤 처리) 그 참고가 실리고, 미국 스위치와 따로 켠다")
    void koreaUsesItsOwnSwitchAndBot() {
        store.books.put(PaperBooks.KR_CLAUDE, new Book(PaperBooks.KR_CLAUDE, PaperBooks.KIND_CLAUDE, "한국 Claude 계좌", 100_000_000,
                LocalDate.of(2026, 11, 2), PaperBooks.ACTIVE, store.dbNow, Book.MARKET_KR, "KRW"));
        store.states.put(PaperBooks.KR_CLAUDE, new BookState(PaperBooks.KR_CLAUDE, 100_000_000, 100_000_000, 0, 0, store.dbNow, store.dbNow,
                LocalDate.of(2026, 12, 1), store.dbNow));
        enable(false);
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE).outcome()).as("미국만 켬").isEqualTo(PaperBriefingJob.OFF);
        enable(true);
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE.minusSeconds(1)).outcome()).isEqualTo(PaperBriefingJob.TOO_EARLY);
        PaperBriefingJob.Result result = run(KrPaperMarket.INSTANCE, KR_DUE);
        assertThat(result.outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(result.session()).isEqualTo(KR_SESSION);
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)).startsWith("KR *\\[마감 브리핑\\] 한국 · 2026\\-12\\-02*").contains(PaperTelegram.item(Briefing.KR_LEDGER_NOTE));
        assertThat(rows).containsOnlyKeys("KR " + KR_SESSION);
        assertThat(store.jobRuns).extracting(r -> r.job()).containsExactly(KrPaperMarket.INSTANCE.jobName(PaperBriefingJob.JOB));
    }

    @Test
    @DisplayName("한국 장부 안내 글은 자료로 고름(ADR 0045 결정 11) — 그 세션 체결의 STOP 근거 intradayFill.mode가 SHADOW(대조만 — 장부는 밤)면 예전 글, ON(장중에 장부에 "
            + "적음)일 때만 장중 기록 판 글")
    void krLedgerNoteReadsTheIntradayRecordMode() {
        assertThat(krBriefingWithStop("SHADOW")).contains(PaperTelegram.item(Briefing.KR_LEDGER_NOTE))
                .doesNotContain(PaperTelegram.esc(Briefing.KR_LEDGER_NOTE_INTRADAY));
        setUp();
        assertThat(krBriefingWithStop("ON")).contains(PaperTelegram.item(Briefing.KR_LEDGER_NOTE_INTRADAY))
                .doesNotContain(PaperTelegram.esc(Briefing.KR_LEDGER_NOTE));
    }

    /** 한국 계좌에 그 세션(12-02) 감시 STOP 매도 체결 하나(근거 intradayFill.mode = {@code mode}), 그 세션 순자산 줄 없음 — 16:00 브리핑 글. */
    private String krBriefingWithStop(String mode) {
        rows.clear();
        sent.clear();
        store.books.put(PaperBooks.KR_CLAUDE, new Book(PaperBooks.KR_CLAUDE, PaperBooks.KIND_CLAUDE, "한국 Claude 계좌", 100_000_000,
                LocalDate.of(2026, 11, 2), PaperBooks.ACTIVE, store.dbNow, Book.MARKET_KR, "KRW"));
        store.states.put(PaperBooks.KR_CLAUDE, new BookState(PaperBooks.KR_CLAUDE, 100_000_000, 100_000_000, 0, 0, store.dbNow, store.dbNow,
                LocalDate.of(2026, 12, 1), store.dbNow));
        ObjectNode reason = MAPPER.createObjectNode().put("stopMode", PaperStopWatchJob.STOP_MODE);
        reason.putObject(KrIntradayFill.FIELD).put(KrIntradayFill.MODE, mode).put(KrIntradayFill.OUTCOME, KrIntradayFill.RECORD);
        long stop = store.insertOrder(new com.macrodash.store.PaperStore.Order(0, PaperBooks.KR_CLAUDE, null, "005930", PaperBooks.SELL, null, null,
                null, PaperBooks.MARKET, PaperBooks.SOURCE_STOP, PaperBooks.ORDER_FILLED, null, reason, LocalDate.of(2026, 12, 1),
                Instant.parse("2026-12-02T01:10:42Z"), KR_SESSION, Instant.parse("2026-12-02T01:15:20Z")));
        store.insertFill(new com.macrodash.store.PaperStore.Fill(0, stop, PaperBooks.KR_CLAUDE, "005930", PaperBooks.SELL, 10, 70_134.915, 70_170,
                5, 701_349.15, Instant.parse("2026-12-02T01:15:20Z"), KR_SESSION, KrTimedLadder.SOURCE_AT, false, Instant.parse("2026-12-02T01:15:21Z"),
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO));
        enable(true);
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(sent).hasSize(1);
        return sent.get(0);
    }

    @Test
    @DisplayName("QA-1159 결정 때의 값은 그 조건을 남긴 결정에서, 계좌마다 자기 결정에서 읽는다 — 같은 날 수동 결정이 뒤에 있으면 그 결정의 조건과 값, 다른 계좌의 값과 섞이지 않음. "
            + "패킷에 그 값이 없으면 '평가 불가'이고 결정 때의 값이라고 적지 않음")
    void decisionValuesComeFromTheDecisionThatLeftTheCondition() {
        store.books.put(PaperBooks.CLAUDE2, new Book(PaperBooks.CLAUDE2, PaperBooks.KIND_CLAUDE, "Claude 계좌2", 100_000,
                LocalDate.of(2026, 11, 2), PaperBooks.ACTIVE, store.dbNow, Book.MARKET_US, "USD"));
        store.states.put(PaperBooks.CLAUDE2, new BookState(PaperBooks.CLAUDE2, 100_000, 100_000, 0, 0, store.dbNow, store.dbNow,
                LocalDate.of(2026, 11, 11), store.dbNow));
        LocalDate asOf = LocalDate.of(2026, 11, 11);
        decisionLeaving(PaperBooks.CLAUDE, asOf, "hyOas", 3.5, regime(2.91));
        decisionLeaving(PaperBooks.CLAUDE, asOf, RuleBookService.MANUAL, "hyOas", 3.5, regime(3.9));
        decisionLeaving(PaperBooks.CLAUDE2, asOf, "hyOas", 3.5, regime(2.0));
        enable(false);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(conditionOf(PaperBooks.CLAUDE).get("current").asDouble()).as("뒤에 한 수동 결정의 값").isEqualTo(3.9);
        assertThat(conditionOf(PaperBooks.CLAUDE).get("status").asString()).isEqualTo("충족");
        assertThat(conditionOf(PaperBooks.CLAUDE2).get("current").asDouble()).as("계좌2 자기 결정의 값").isEqualTo(2.0);
        assertThat(conditionOf(PaperBooks.CLAUDE2).get("status").asString()).isEqualTo("미충족");

        setUp();
        rows.clear();
        decisionLeaving(PaperBooks.CLAUDE, asOf, "hyOas", 3.5, MAPPER.createObjectNode());
        enable(false);
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(onlyCondition("US " + US_SESSION).get("status").asString()).isEqualTo("평가 불가");
        assertThat(onlyCondition("US " + US_SESSION).has(Briefing.VALUE_FROM)).isFalse();
    }

    private tools.jackson.databind.JsonNode conditionOf(String code) {
        for (tools.jackson.databind.JsonNode book : rows.get("US " + US_SESSION).facts().get("books")) {
            if (code.equals(book.path("code").asString())) {
                assertThat(book.get("conditions")).hasSize(1);
                return book.get("conditions").get(0);
            }
        }
        throw new AssertionError("브리핑 사실에 계좌가 없음: " + code);
    }

    /** 그 세션을 목표로 한 정기 결정 한 건(기준 거래일 {@code asOf}) — 응답에 조건 하나, 패킷은 결정 때 값이 든 섹션 하나. */
    private void decisionLeaving(String code, LocalDate asOf, String metric, double level, ObjectNode packet) {
        decisionLeaving(code, asOf, RuleBookService.SCHEDULED, metric, level, packet);
    }

    private void decisionLeaving(String code, LocalDate asOf, String kind, String metric, double level, ObjectNode packet) {
        ObjectNode response = MAPPER.createObjectNode().put("schemaVersion", 3);
        response.putArray("conditions").addObject().put("metric", metric).put("op", "ABOVE").put("level", level).put("then", "다시 본다").putNull("ticker");
        store.insertDecisionIfAbsent(new com.macrodash.store.PaperStore.Decision(0, code, asOf, kind, store.dbNow, "OK",
                "claude-sonnet-5-6", 22, 40, asOf, 30.0, packet, null, null, response, null, null, List.of(), true, 1000L, 0));
    }

    private static ObjectNode regime(double hyOas) {
        ObjectNode packet = MAPPER.createObjectNode();
        packet.putObject("4_regime").putObject("inputs").putObject("hyOas").put("value", hyOas).put("asOf", "2026-11-10");
        return packet;
    }

    private static ObjectNode foreignNet(double session, double net5, double net20) {
        ObjectNode packet = MAPPER.createObjectNode();
        packet.putObject("3_kr_macro").putObject("investorFlows").putArray("rows").addObject().put("market", "KOSPI")
                .putObject("foreigner").put("sessionNet", session).put("net5", net5).put("net20", net20);
        return packet;
    }

    private tools.jackson.databind.JsonNode onlyCondition(String key) {
        tools.jackson.databind.JsonNode conditions = rows.get(key).facts().get("books").get(0).get("conditions");
        assertThat(conditions).hasSize(1);
        return conditions.get(0);
    }

    @Test
    @DisplayName("QA-1159 매크로 카드에 없는 하루 한 번 자료(미국 하이일드 스프레드·한국 외국인 순매수)에 걸린 조건도 그 세션 결정 때의 값으로 매긴다 — 결정 패킷은 "
            + "그 이름으로 조건을 매기는데 브리핑만 날마다 '평가 불가'였음")
    void conditionsOnDailyDataUseTheDecisionValue() {
        enable(false);
        decisionLeaving(PaperBooks.CLAUDE, LocalDate.of(2026, 11, 11), "hyOas", 3.5, regime(2.91));
        assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(onlyCondition("US " + US_SESSION).get("status").asString()).isEqualTo("미충족");
        assertThat(onlyCondition("US " + US_SESSION).get("current").asDouble()).isEqualTo(2.91);

        store.books.put(PaperBooks.KR_CLAUDE, new Book(PaperBooks.KR_CLAUDE, PaperBooks.KIND_CLAUDE, "한국 Claude 계좌", 100_000_000,
                LocalDate.of(2026, 11, 2), PaperBooks.ACTIVE, store.dbNow, Book.MARKET_KR, "KRW"));
        store.states.put(PaperBooks.KR_CLAUDE, new BookState(PaperBooks.KR_CLAUDE, 100_000_000, 100_000_000, 0, 0, store.dbNow, store.dbNow,
                LocalDate.of(2026, 12, 1), store.dbNow));
        enable(true);
        decisionLeaving(PaperBooks.KR_CLAUDE, LocalDate.of(2026, 12, 1), "kospiForeignNet5", 0, foreignNet(100, 1_234, -5_000));
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(onlyCondition("KR " + KR_SESSION).get("status").asString()).isEqualTo("충족");
        assertThat(onlyCondition("KR " + KR_SESSION).get("current").asDouble()).isEqualTo(1_234.0);
    }

    /** 한국 Claude 계좌가 069500을 들고 있고(장부 가격 79,300원 — 전날 밤 21:19 수집) 그 세션 결정이 '069500이 81,000원을 넘으면'을 남긴 장면. */
    private void krHoldingWithPriceCondition() {
        store.books.put(PaperBooks.KR_CLAUDE, new Book(PaperBooks.KR_CLAUDE, PaperBooks.KIND_CLAUDE, "한국 Claude 계좌", 100_000_000,
                LocalDate.of(2026, 11, 2), PaperBooks.ACTIVE, store.dbNow, Book.MARKET_KR, "KRW"));
        store.states.put(PaperBooks.KR_CLAUDE, new BookState(PaperBooks.KR_CLAUDE, 99_000_000, 99_793_000, 793_000, 0.79, store.dbNow, store.dbNow,
                LocalDate.of(2026, 12, 1), store.dbNow));
        store.upsertPosition(new com.macrodash.store.PaperStore.Position(PaperBooks.KR_CLAUDE, "069500", 10, 78_000, LocalDate.of(2026, 11, 20),
                store.dbNow, 79_300, store.dbNow, 79_300.0, Instant.parse("2026-12-01T12:19:00Z"), false, LocalDate.of(2026, 12, 1), 79_300, null));
        decisionLeaving(PaperBooks.KR_CLAUDE, LocalDate.of(2026, 12, 1), "069500", 81_000, MAPPER.createObjectNode());
        enable(true);
    }

    /** 장중 스탑 감시 저장본 — 069500의 봉 하나(그 봉의 세션·라벨(봉 끝)·종가). */
    private void krWatch(LocalDate session, String label, double close) {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.putObject("tickers").putObject("069500").put("session", session.toString()).putArray("bars").addObject()
                .put("label", label).put("o", close).put("h", close).put("l", close).put("c", close).put("v", 900);
        when(reader.readStored(Datasets.SNAP_PAPER_STOPWATCH_KR)).thenReturn(Optional.of(
                new Snapshot(Datasets.SNAP_PAPER_STOPWATCH_KR, payload, "json", "ok", null, Instant.parse("2026-12-02T06:20:21Z"))));
    }

    @Test
    @Disabled("QA-1165 — 수정 전에는 전날 밤 장부의 종가로 매기고 '(지금 …)'이라고 적음")
    @DisplayName("QA-1165 한국 마감 직후 브리핑의 종목 가격 조건은 그 세션 장중 감시의 마지막 가격으로 매기고 그 시각을 적는다 — 감시 값이 없으면 장부 가격의 날짜를 "
            + "밝힌다(전날 종가를 '지금'이라고 하지 않음)")
    void krPriceConditionsSayWhenThePriceIsFrom() {
        krHoldingWithPriceCondition();
        krWatch(KR_SESSION, "15:20", 81_230);
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(onlyCondition("KR " + KR_SESSION).get("status").asString()).as("그날 장중에 넘은 조건").isEqualTo("충족");
        assertThat(onlyCondition("KR " + KR_SESSION).get("current").asDouble()).isEqualTo(81_230.0);
        assertThat(sent.get(0)).contains(PaperTelegram.sub("069500 > 81,000 — 충족(15:20 장중 81,230)"));

        setUp();
        rows.clear();
        sent.clear();
        krHoldingWithPriceCondition();
        assertThat(run(KrPaperMarket.INSTANCE, KR_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
        assertThat(onlyCondition("KR " + KR_SESSION).get("current").asDouble()).as("감시 저장본이 없는 날").isEqualTo(79_300.0);
        assertThat(sent.get(0)).contains(PaperTelegram.sub("069500 > 81,000 — 미충족(12-01 종가 79,300)"));
    }

    @Test
    @Disabled("QA-1165 — 수정 전에는 마감 전에 받은 가격도 '(지금 …)'이라고 적음")
    @DisplayName("QA-1165 미국 장부가 마감 뒤 관측치를 아직 받지 못했으면 종목 가격 조건에 그 가격의 시각을 적는다 — 받은 날은 지금처럼 '(지금 …)'")
    void usPriceConditionsSayWhenTheLedgerIsBehind() {
        for (String at : List.of("2026-11-12T20:15:40Z", "2026-11-12T21:15:40Z")) {   // 뉴욕 15:15(장중)·16:15(마감 뒤)
            setUp();
            rows.clear();
            sent.clear();
            store.upsertPosition(new com.macrodash.store.PaperStore.Position(PaperBooks.CLAUDE, "AAA", 10, 100, LocalDate.of(2026, 11, 3), store.dbNow,
                    110, store.dbNow, 108.2, Instant.parse(at), false, US_SESSION, 108.2, null));
            decisionLeaving(PaperBooks.CLAUDE, LocalDate.of(2026, 11, 11), "AAA", 105, MAPPER.createObjectNode());
            enable(false);
            assertThat(run(UsPaperMarket.INSTANCE, US_DUE).outcome()).isEqualTo(PaperBriefingJob.SENT);
            assertThat(sent.get(0)).as(at).contains(PaperTelegram.sub("AAA > 105 — 충족("
                    + (at.contains("T20:") ? "15:15 ET 장중" : "지금") + " 108.2)"));
        }
    }
}
