package com.macrodash.feature.paper;

import com.macrodash.analytics.KrxCalendar;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.JobRun;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.support.InvalidRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 한국 출발(2단계 명세 §4-8·K28, 결정 d13 — C1c, 규칙 계좌 몫은 D1b): S 22:30 결정 작업이 규칙 계좌(INITIAL — 재선정과 같은 계산)와 벤치마크 두
 * 계좌의 출발 결정·{@code NEXT_OPEN} 주문을 한 트랜잭션으로 쓰고(Claude E2는 갈고리 — 시작 전 그대로), 자료 게이트(§4-9 ②④⑤⑥) 미달이면 기다리며,
 * 기한 S+1 01:00이 지나면 내지 않고 다음 KR 거래일로 미룬다. 규칙 계좌 재료는 {@link KrRulesFixtures#standardThrough}(S = 11-30이면 후보 다섯).
 */
class KrStartTest {

    /** 한국 출발일 S — 2026-11-30(월). 직전 거래일 11-27(금), 다음 거래일 12-01(화). */
    private static final LocalDate S = LocalDate.of(2026, 11, 30);
    private static final LocalDate PREV = LocalDate.of(2026, 11, 27);
    private static final LocalDate NEXT = LocalDate.of(2026, 12, 1);

    private FakePaperStore store;
    private StoreReader reader;
    private PaperMarketData marketData;
    private KrFixtures.MovableClock clock;
    private PaperDecisionJob job;
    private final AtomicBoolean failShortBond = new AtomicBoolean();
    /** 심는 쓰기 실패(DB 순간 장애) — 참이면 장중 판단 계획 행의 DONE 표시가 한 번 실패합니다(QA-363). */
    private final AtomicBoolean failIntradayDone = new AtomicBoolean();
    /** 심는 읽기 실패 — 참이면 되돌릴 몫({@link ReturnPath})이 읽는 체결 기록이 실패합니다(결정 경로에서 이 읽기를 쓰는 곳은 그 계산뿐). */
    private final AtomicBoolean failReturnPath = new AtomicBoolean();
    private KrRulesFixtures rulesData;
    /** 실제 한국 Claude 경로({@link #realClaude})의 출발 재시도 전 기다림 — 실제로 기다리지 않고 시계를 옮기며 남김(사용자 결정 w12). */
    private KrClaudeFixtures.FakeSleeper sleeper;
    /** 가짜 저장소(유니버스·수급 읽기 — 읽은 횟수를 보는 시험이 씀). */
    private com.macrodash.store.StoreRepository repository;

    private static Instant kst(String dateTime) {
        return ZonedDateTime.of(LocalDateTime.parse(dateTime), KrxCalendar.SEOUL).toInstant();
    }

    private static PaperConfig config() {
        return new PaperConfig(true, PaperFixtures.FRI, 100_000, S, PaperConfig.DEFAULT_KR_INITIAL_CASH);
    }

    @BeforeEach
    void setUp() {
        // 153130 주문 넣기를 실패시킬 수 있는 가짜 저장소(트랜잭션 되돌림 시험).
        store = new FakePaperStore() {
            @Override
            public long insertOrder(Order o) {
                if (failShortBond.get() && PaperBooks.KR_BENCH_MIX.equals(o.bookCode())
                        && PaperBooks.KR_SHORT_BOND.equals(o.ticker())) {
                    throw new IllegalStateException("시험용 주문 실패");
                }
                return super.insertOrder(o);
            }

            @Override
            public int markIntradayPlan(String code, LocalDate session, int slot, String fromStatus, String status, String reason,
                                        Long intradayDecisionId, Integer lagSeconds, Instant calledAt) {
                if (PaperBooks.CHECKPOINT_DONE.equals(status) && failIntradayDone.compareAndSet(true, false)) {
                    throw new org.springframework.dao.TransientDataAccessResourceException("시험: DONE 쓰기 중 DB 순간 장애");
                }
                return super.markIntradayPlan(code, session, slot, fromStatus, status, reason, intradayDecisionId, lagSeconds, calledAt);
            }

            @Override
            public List<com.macrodash.store.PaperStore.OrderFill> fillsWithOrders(String code) {
                if (failReturnPath.get()) {
                    throw new org.springframework.dao.TransientDataAccessResourceException("시험: 체결 기록 읽기 중 DB 순간 장애");
                }
                return super.fillsWithOrders(code);
            }
        };
        reader = PaperFixtures.quietReader();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026, 2027));
        repository = mock(com.macrodash.store.StoreRepository.class);
        // 금융위 시장 구분(체결 비용의 종목 구분) — 표준 U 주식 모두 코스피(S+1 시가 체결 — 다음 밤 정기 결정의 게이트 ①).
        when(repository.latestObservationDate(Datasets.OBS_FSC_PRICE)).thenReturn(PREV);
        when(repository.readObservationsFor(eq(Datasets.OBS_FSC_PRICE), any(LocalDate.class), anyCollection()))
                .thenAnswer(invocation -> {
                    java.util.Collection<String> codes = invocation.getArgument(2);
                    Map<String, JsonNode> out = new LinkedHashMap<>();
                    codes.forEach(code -> out.put(code, PaperFixtures.MAPPER.createObjectNode().put("market", "KOSPI")));
                    return out;
                });
        rulesData = KrRulesFixtures.standardThrough(NEXT, LocalDate.of(2026, 11, 26), PREV, S);
        rulesData.install(repository, reader);
        marketData = new PaperMarketData(reader, repository);
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);
        clock = new KrFixtures.MovableClock(kst("2026-11-27T12:00"));
        // 한국 초기화(설정 행 판 1 — 한국 묶음 포함 · 네 계좌 시작 전).
        new PaperAdminService(store, marketData, reader, PaperFixtures.settings(store), ledger, config(),
                PaperFixtures.MAPPER, clock).initKr();
        job = new PaperDecisionJob(store, reader, marketData, ledger, mock(PaperSelectionService.class),
                mock(RuleBookService.class), mock(ClaudeBookService.class), PaperFixtures.settings(store), config(),
                PaperFixtures.MAPPER, clock);
        sessionData(S, PREV, everyCodeOn(S));
    }

    /** 수집 범위 열 종목(ETF 둘 + 표준 U 중 주식 여덟) 모두 마지막 봉이 그날. */
    private static Map<String, LocalDate> everyCodeOn(LocalDate day) {
        Map<String, LocalDate> out = new LinkedHashMap<>();
        for (String code : List.of("069500", "153130", "005930", "000660", "373220", "207940", "005380", "000270",
                "068270", "105560")) {
            out.put(code, day);
        }
        return out;
    }

    private void sessionData(LocalDate session, LocalDate fscLatest, Map<String, LocalDate> lastBars) {
        KrFixtures.stub(reader, Datasets.SNAP_KR_PAPER_QUOTES, KrFixtures.snapshot(Datasets.SNAP_KR_PAPER_QUOTES,
                KrFixtures.quotesPayload(session, lastBars), kst(session + "T21:57")));
        KrFixtures.stub(reader, Datasets.SNAP_FSC_PRICES_META, KrFixtures.snapshot(Datasets.SNAP_FSC_PRICES_META,
                KrFixtures.fscMeta(fscLatest), kst(session + "T21:56")));
    }

    private PaperDecisionJob.Result runAt(String kstDateTime) {
        clock.set(kst(kstDateTime));
        return job.run(KrPaperMarket.INSTANCE);
    }

    private List<JobRun> krRuns() {
        return store.jobRuns.stream().filter(r -> r.job().equals("kr.decision")).toList();
    }

    private static List<String> gateStatuses(JsonNode gates) {
        List<String> out = new java.util.ArrayList<>();
        gates.forEach(g -> out.add(g.path("gate").asString() + " " + g.path("status").asString()));
        return out;
    }

    /** 결정 작업이 출발 결과를 남기는 것처럼 작업 기록 한 줄({@code kr.decision}). */
    private void recordAsTheJob(KrStartPipeline.Result result, Instant at) {
        store.recordJobRun("kr.decision", at, at, result.outcome(), PaperFixtures.MAPPER.valueToTree(result.detail()));
    }

    /** 재기동 — 새 장부·결정 작업(메모리 비움), 같은 저장소·저장본·시계. */
    private void restart() {
        job = new PaperDecisionJob(store, reader, marketData, new PaperLedgerService(store, marketData, PaperFixtures.MAPPER),
                mock(PaperSelectionService.class), mock(RuleBookService.class), mock(ClaudeBookService.class),
                PaperFixtures.settings(store), config(), PaperFixtures.MAPPER, clock);
    }

    /**
     * 실제 한국 Claude 경로(E2b — {@link KrClaudeFixtures})의 결정 작업으로 바꿈(네 계좌 몫 모두 운영 것). 재기동을 흉내 낼 때도 같은 가짜 AI로 새
     * 작업·새 서비스를 만듭니다(메모리 비움).
     */
    private void realClaude(KrClaudeFixtures.FakeAi fake) {
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);
        sleeper = new KrClaudeFixtures.FakeSleeper(clock);
        claudeService = KrClaudeFixtures.service(store, reader, repository, marketData, ledger, config(), clock, fake.ai, sleeper);
        job = new PaperDecisionJob(store, reader, marketData, ledger, mock(PaperSelectionService.class),
                mock(RuleBookService.class), claudeService, PaperFixtures.settings(store), config(), PaperFixtures.MAPPER, clock);
    }

    /** {@link #realClaude}가 만든 Claude 서비스(한국 계좌2 출발 시험이 직접 부름). */
    private ClaudeBookService claudeService;

    /** 매크로 카드 저장본 — 한국 패킷 1_basis.markets.cards 네 장(카드 시각 = 그날 22:25 KST), 수집 시각 {@code collectedAt}. */
    private void macroCards(LocalDate day, Instant collectedAt) {
        tools.jackson.databind.node.ObjectNode macro = PaperFixtures.MAPPER.createObjectNode();
        tools.jackson.databind.node.ArrayNode items = macro.putArray("categories").addObject().putArray("items");
        for (String key : KrPacketBuilder.CARD_KEYS) {
            items.addObject().put("key", key).put("name", key).put("price", 100.0).put("prevValue", 99.0).put("pct", 1.01)
                    .put("lastTs", day + " 22:25 KST").put("isStale", false).put("source", "시험용");
        }
        KrFixtures.stub(reader, Datasets.SNAP_MACRO_COLLECTED, KrFixtures.snapshot(Datasets.SNAP_MACRO_COLLECTED, macro,
                collectedAt));
    }

    private static void assertNotStarted(FakePaperStore store) {
        assertThat(store.books.values()).filteredOn(b -> b.market().equals("KR"))
                .allSatisfy(b -> assertThat(b.status()).as(b.code()).isEqualTo(PaperBooks.NOT_STARTED));
    }

    private List<Decision> krDecisions() {
        return store.decisions.values().stream().filter(d -> d.bookCode().startsWith("kr_")).toList();
    }

    @Test
    @DisplayName("S 22:30 — 규칙 계좌(재선정과 같은 계산)·벤치마크 두 계좌의 INITIAL 결정·NEXT_OPEN 주문(기준 거래일 S, 만료 S+3거래일)·운용 전환·S 순자산 1억(확정)을 한 트랜잭션으로, Claude는 시작 전(가짜 Claude 서비스라 그 몫 없음 — 네 계좌는 fourBooksStartTogether)")
    void startsRulesAndBenchmarksAtS2230() {
        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(result.tradingDate()).isEqualTo(S);
        assertThat(krDecisions()).extracting(Decision::bookCode).containsExactly("kr_rules", "kr_bench_k200", "kr_bench_mix");
        for (Decision d : krDecisions()) {
            assertThat(d.kind()).isEqualTo(RuleBookService.INITIAL);
            assertThat(d.status()).isEqualTo("OK");
            assertThat(d.asOfTradingDate()).isEqualTo(S);
            assertThat(d.settingsVersion()).as("그 실행이 읽은 판").isEqualTo(store.settings.version());
            assertThat(d.pricesFinal()).as("금융위 확정 전").isFalse();
            assertThat(d.model()).isNull();
            assertThat(d.response().path("timing").asString()).isEqualTo("NEXT_OPEN");
            assertThat(d.response().path("configuredStartDate").asString()).isEqualTo("2026-11-30");
            assertThat(d.response().path("postponed").asBoolean()).isFalse();
            assertThat(d.response().path("gates").size()).isEqualTo(5);
        }
        assertThat(krDecisions()).extracting(Decision::targetExposurePct).as("규칙 = 후보 다섯 × 100/15, 벤치마크 = 비중 합")
                .containsExactly(33.3333, 100.0, 100.0);
        // 규칙 계좌 출발 = S의 재선정과 같은 계산 — 주기 r(S) = 11-02(11월 첫 거래일), 입력 S(U 기준일 11-27).
        Decision rules = krDecisions().get(0);
        assertThat(rules.selectionAsOf()).isEqualTo(S);
        assertThat(rules.response().path("cycleDate").asString()).isEqualTo("2026-11-02");
        assertThat(rules.response().path("selectionAsOf").asString()).isEqualTo("2026-11-30");
        assertThat(rules.response().path("catchUp").asBoolean()).isFalse();
        assertThat(rules.response().path("input").path("universe").path("baseDate").asString()).isEqualTo("2026-11-27");
        List<Order> ruleOrders = store.orders.values().stream().filter(o -> o.bookCode().equals("kr_rules")).toList();
        // 153130: 현금 1억 − 다섯 종목 6,666,700원 × (1 + 6.5bp) = 66,644,833.225원 → 66.644833225% − 여유 0.5%p = 66.1448%.
        assertThat(ruleOrders).extracting(Order::ticker, Order::side, Order::targetWeightPct).containsExactly(
                org.assertj.core.groups.Tuple.tuple("000660", "BUY", 6.6667),
                org.assertj.core.groups.Tuple.tuple("005930", "BUY", 6.6667),
                org.assertj.core.groups.Tuple.tuple("005380", "BUY", 6.6667),
                org.assertj.core.groups.Tuple.tuple("105560", "BUY", 6.6667),
                org.assertj.core.groups.Tuple.tuple("000270", "BUY", 6.6667),
                org.assertj.core.groups.Tuple.tuple("153130", "BUY", 66.1448));
        assertThat(ruleOrders).allSatisfy(o -> assertThat(o.source()).isEqualTo("RULE"));
        List<Order> orders = store.orders.values().stream().filter(o -> o.bookCode().startsWith("kr_bench")).toList();
        assertThat(orders).extracting(Order::bookCode, Order::ticker, Order::targetWeightPct).containsExactly(
                org.assertj.core.groups.Tuple.tuple("kr_bench_k200", "069500", 100.0),
                org.assertj.core.groups.Tuple.tuple("kr_bench_mix", "069500", 60.0),
                org.assertj.core.groups.Tuple.tuple("kr_bench_mix", "153130", 40.0));
        assertThat(orders).allSatisfy(o -> assertThat(o.source()).isEqualTo("BENCHMARK"));
        assertThat(store.orders.values()).allSatisfy(o -> {
            assertThat(o.timing()).isEqualTo("NEXT_OPEN");
            assertThat(o.status()).isEqualTo("PENDING");
            assertThat(o.asOfTradingDate()).isEqualTo(S);
            assertThat(o.expiresOn()).as("S + 3거래일").isEqualTo(LocalDate.of(2026, 12, 3));
            assertThat(o.qty()).as("수량은 시가 체결 때").isNull();
            assertThat(o.decisionId()).isNotNull();
        });
        assertThat(orders).allSatisfy(o -> assertThat(o.side()).isEqualTo("BUY"));
        for (String started : List.of("kr_rules", "kr_bench_k200", "kr_bench_mix")) {
            Book book = store.books.get(started);
            assertThat(book.status()).isEqualTo(PaperBooks.ACTIVE);
            assertThat(book.startedOn()).isEqualTo(S);
            assertThat(store.navSeries(started)).singleElement().satisfies(row -> {
                assertThat(row.tradingDate()).isEqualTo(S);
                assertThat(row.nav()).isEqualTo(100_000_000);
                assertThat(row.cash()).isEqualTo(100_000_000);
                assertThat(row.pricesFinal()).isTrue();
            });
            assertThat(store.states.get(started).lastNavTradingDate()).isEqualTo(S);
        }
        assertThat(store.books.get("kr_claude").status()).as("Claude 몫 없음(가짜 Claude 서비스 — 실제 경로는 fourBooksStartTogether)")
                .isEqualTo(PaperBooks.NOT_STARTED);
        assertThat(store.navSeries("kr_claude")).isEmpty();
        assertThat(store.fills).as("사후 체결 없음(K28)").isEmpty();

        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.STARTED);
            JsonNode detail = run.detail();
            assertThat(detail.path("start").asBoolean()).isTrue();
            assertThat(detail.path("tradingDate").asString()).isEqualTo("2026-11-30");
            assertThat(detail.path("deadlineKst").asString()).contains("2026-12-01 01:00");
            assertThat(detail.path("books").path("kr_rules").path("orders").size()).isEqualTo(6);
            assertThat(detail.path("books").path("kr_claude").asString()).contains("이 파이프라인에 없음").contains("따라 출발하지 않음");
            assertThat(detail.path("books").path("kr_bench_mix").path("orders").size()).isEqualTo(2);
            assertThat(detail.path("gates").get(1).path("gate").asString()).isEqualTo("③");
            assertThat(detail.path("gates").get(1).path("status").asString()).isEqualTo("PASS");
            assertThat(detail.path("gates").get(1).path("note").asString())
                    .as("규칙 계좌 입력과 같은 읽기 — U 기준일 11-27").contains("U 8/8").contains("U 기준일 2026-11-27");
        });

        // 같은 밤 다음 주기 — 출발한 장부라 다시 내지 않음(규칙 계좌는 출발일 = 초기 결정이 그날 결정, Claude는 시작 전).
        PaperDecisionJob.Result again = runAt("2026-11-30T22:40");
        assertThat(again.outcome()).isEqualTo(PaperDecisionJob.ALREADY_DECIDED);
        assertThat(krDecisions()).hasSize(3);
        assertThat(store.orders).hasSize(9);
    }

    @Test
    @DisplayName("K28(E2b) — S 22:30 결정 작업이 네 계좌(규칙·Claude·벤치마크 둘)를 한 트랜잭션으로 출발: Claude는 정기 결정과 같은 조립의 출발 패킷(INITIAL — S 밤 판, 동결본 = 보낸 패킷, 카드 asOfMismatch=false·읽은 순간 22:30)으로 정기 작업 몫(수동 13회째 뒤에도)을 써 한 번 부르고, 통과 주문은 S+1 시가 대기·거절은 사유, 네 계좌 운용·출발일 S·S 순자산 1억")
    void fourBooksStartTogether() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null),
                KrClaudeFixtures.order("999999", "BUY", 5.0, null)));
        realClaude(fake);
        macroCards(S, kst("2026-11-30T22:25"));
        LocalDate todayKst = S;
        store.apiUsage.put(todayKst, new com.macrodash.store.PaperStore.ApiUsage(todayKst, 13, 0, 0, 0, 0));

        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(krDecisions()).allSatisfy(d -> {
            assertThat(d.kind()).isEqualTo(RuleBookService.INITIAL);
            assertThat(d.asOfTradingDate()).isEqualTo(S);
            assertThat(d.settingsVersion()).isEqualTo(store.settings.version());
            assertThat(d.pricesFinal()).isFalse();
            assertThat(d.response().path("configuredStartDate").asString()).isEqualTo("2026-11-30");
            assertThat(d.response().path("postponed").asBoolean()).isFalse();
            assertThat(d.response().path("gates").size()).isEqualTo(5);
        });
        Decision claude = krDecisions().get(1);
        assertThat(claude.status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(claude.model()).isEqualTo("claude-sonnet-5-6");
        assertThat(claude.retryCount()).isZero();
        assertThat(claude.response().path("startCalls").asInt()).isEqualTo(1);
        assertThat(fake.requests).singleElement().satisfies(request -> {
            assertThat(request.user()).as("결정 행 동결본 = 보낸 패킷 글자").isEqualTo(claude.packetText());
            assertThat(request.system()).contains("우선순위(고정)").doesNotContain("주문 최소 $");
            assertThat(request.schema().toString()).contains("NEXT_OPEN").doesNotContain("NEXT_OBSERVATION");
            assertThat(request.timeoutSeconds()).as("기한(01:00)까지 2시간 반 — 설정 대기 한도 그대로")
                    .isEqualTo(ClaudeBookService.DEFAULT_TIMEOUT_SECONDS);
        });
        JsonNode basis = claude.packet().path("1_basis");
        assertThat(basis.path("market").asString()).isEqualTo("KR");
        assertThat(basis.path("readAtKst").asString()).as("읽은 순간 = 그 실행의 지금(규칙 계좌 입력과 같음)")
                .isEqualTo("2026-11-30 22:30 KST");
        assertThat(basis.path("markets").path("cards")).hasSize(4).allSatisfy(card ->
                assertThat(card.path("asOfMismatch").asBoolean()).as(card.path("key").asString() + " — S 밤 판").isFalse());
        assertThat(store.apiUsage(todayKst).map(com.macrodash.store.PaperStore.ApiUsage::calls))
                .as("정기 작업 — 상한 − 예약(13) 뒤에도 부름").contains(14);
        List<Order> claudeOrders = store.orders.values().stream().filter(o -> o.bookCode().equals("kr_claude")).toList();
        assertThat(claudeOrders).extracting(Order::ticker, Order::status, Order::rejectReason, Order::timing,
                Order::targetWeightPct, Order::expiresOn).containsExactly(
                org.assertj.core.groups.Tuple.tuple("005930", "PENDING", null, "NEXT_OPEN", 8.0, LocalDate.of(2026, 12, 3)),
                org.assertj.core.groups.Tuple.tuple("999999", "REJECTED", "OUT_OF_UNIVERSE", "NEXT_OPEN", 5.0, null));
        assertThat(claudeOrders).allSatisfy(o -> {
            assertThat(o.decisionId()).isEqualTo(claude.id());
            assertThat(o.source()).isEqualTo("CLAUDE");
            assertThat(o.asOfTradingDate()).isEqualTo(S);
        });
        for (String code : List.of("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix")) {
            assertThat(store.books.get(code).status()).as(code).isEqualTo(PaperBooks.ACTIVE);
            assertThat(store.books.get(code).startedOn()).as(code).isEqualTo(S);
            assertThat(store.navSeries(code)).as(code + " S 마감 순자산 1억").singleElement()
                    .satisfies(nav -> assertThat(nav.nav()).isEqualTo(100_000_000.0));
        }
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.STARTED);
            assertThat(run.detail().path("books").path("kr_claude").path("decisionId").asLong()).isEqualTo(claude.id());
            assertThat(run.detail().path("books").path("kr_claude").path("orders").size()).isEqualTo(2);
        });

        assertThat(runAt("2026-11-30T22:40").outcome()).as("출발한 장부 — 같은 밤 다시 내지 않음")
                .isEqualTo(PaperDecisionJob.ALREADY_DECIDED);
        assertThat(fake.requests).hasSize(1);
    }

    @Test
    @DisplayName("K28(E2b) — 네 계좌 출발 다음 밤(S+1 22:30)이 Claude 계좌의 첫 정기 결정: 출발 주문이 S+1 시가에 체결된 뒤(게이트 ① 통과) 그 실행의 관측치로 SCHEDULED, 출발 결정 주문은 이달 재량 주문에 세지 않음")
    void firstScheduledClaudeDecisionFollowsTheStart() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);

        fake.answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result next = runAt("2026-12-01T22:30");

        assertThat(next.outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(store.orders.values()).filteredOn(o -> o.bookCode().equals("kr_claude") && o.asOfTradingDate().equals(S))
                .as("출발 주문은 S+1 시가에 체결된 뒤").singleElement()
                .satisfies(o -> assertThat(o.status()).isEqualTo(PaperBooks.ORDER_FILLED));
        Decision claude = next.claude();
        assertThat(claude.kind()).isEqualTo(RuleBookService.SCHEDULED);
        assertThat(claude.asOfTradingDate()).isEqualTo(NEXT);
        assertThat(claude.status()).isEqualTo(ClaudeBookService.STATUS_NO_TRADE);
        assertThat(claude.response().path("gates").get(0).path("status").asString()).as("① kr_claude").isEqualTo("PASS");
        assertThat(claude.response().path("monthlyDiscretionaryOrders").asInt()).as("출발 결정 주문은 세지 않음(E1a)").isZero();
        assertThat(claude.packet().path("9_portfolio").toString()).contains("005930");
        assertThat(fake.requests).hasSize(2);
    }

    @Test
    @DisplayName("한국 Claude 계좌2 출발(사용자 결정 2026-11-02) — 계좌 행을 만들고, 계좌1 출발 패킷(계좌 몫만 바꿈)으로 한 번 부르고, 통과 주문을 출발일 금융위 "
            + "확정 종가로 사후 체결(운용·출발일 S), 금융위 S 시세가 아직 없으면 부르지 않고 400")
    void krClaude2StartsFromAccount1PacketAtTheStartClose() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        clock.set(kst("2026-12-01T14:00"));

        // 금융위 S 시세가 아직 없음(최신 기준일 PREV) — Claude를 부르지 않음.
        assertThatThrownBy(() -> claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("금융위 확정 시세가 아직 없습니다");
        assertThat(fake.requests).hasSize(1);
        assertThatThrownBy(() -> claudeService.startKrClaude2("kr_claude")).isInstanceOf(InvalidRequestException.class);

        when(repository.latestObservationDate(Datasets.OBS_FSC_PRICE)).thenReturn(S);
        when(repository.latestObservationDate(Datasets.OBS_FSC_ETF_PRICE)).thenReturn(S);
        when(repository.readObservationSeries(eq(Datasets.OBS_FSC_PRICE), anyCollection(), any(LocalDate.class)))
                .thenAnswer(invocation -> {
                    java.util.Collection<String> codes = invocation.getArgument(1);
                    Map<String, List<JsonNode>> out = new LinkedHashMap<>();
                    codes.forEach(code -> out.put(code, List.of(PaperFixtures.MAPPER.createObjectNode().put("obsDate", S.toString())
                            .put("close", 71_000).put("volume", 1_000_000).put("listedShares", 5_000_000_000L)
                            .put("open", 70_500).put("market", "KOSPI"))));
                    return out;
                });
        fake.answer(KrClaudeFixtures.decision(9, null, KrClaudeFixtures.claude2Order("005930", "BUY", 10.0, null, PaperBooks.NEXT_OPEN)));

        ClaudeBookService.KrClaude2Started started = claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2);

        assertThat(fake.requests).hasSize(2);
        assertThat(fake.requests.get(1).user()).as("계좌1 출발 패킷의 계좌 몫만 바뀜").contains("\"book\":\"kr_claude2\"")
                .contains("한국 책(kr_claude2)이다").doesNotContain("\"book\":\"kr_claude\"")
                .contains("종가(금융위 확정 종가)로 사후 체결된다");
        assertThat(fake.requests.get(1).system()).contains("## 투자 성향(사용자 선택 — 공격투자형)");
        Decision decision = started.decision();
        assertThat(decision.bookCode()).isEqualTo(PaperBooks.KR_CLAUDE2);
        assertThat(decision.kind()).isEqualTo(RuleBookService.INITIAL);
        assertThat(decision.asOfTradingDate()).isEqualTo(S);
        assertThat(decision.response().path("packetFromDecision").asLong()).isEqualTo(
                store.decisionFor(PaperBooks.KR_CLAUDE, S, RuleBookService.INITIAL).orElseThrow().id());
        assertThat(started.restart()).isNotNull();
        assertThat(store.fillsOf(PaperBooks.KR_CLAUDE2)).singleElement().satisfies(f -> {
            assertThat(f.ticker()).isEqualTo("005930");
            assertThat(f.price()).isEqualTo(71_000.0);
            assertThat(f.priceSource()).isEqualTo(KrConfirmed.SOURCE_FSC);
            assertThat(f.backfill()).isTrue();
            assertThat(f.observationDate()).isEqualTo(S);
        });
        Book book = store.books.get(PaperBooks.KR_CLAUDE2);
        assertThat(book.status()).isEqualTo(PaperBooks.ACTIVE);
        assertThat(book.startedOn()).isEqualTo(S);
        assertThat(book.label()).isEqualTo("한국 Claude 계좌2");
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).filteredOn(o -> o.timing().equals(PaperBooks.NEXT_OPEN))
                .allSatisfy(o -> assertThat(o.rejectReason()).isEqualTo(StartCloseRestart.CANCEL_REASON));
        assertThatThrownBy(() -> claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2)).as("이미 시작함")
                .isInstanceOf(InvalidRequestException.class);
    }

    @Test
    @DisplayName("한국 Claude 계좌2 토스 종가 출발(사용자 결정 2026-11-02) — 금융위 S 시세가 없어도 지금 한국 관측치(S 밤 판)의 S 봉 종가로 사후 "
            + "체결(행 출처 토스), 출발 패킷의 체결 문장은 토스 잠정 종가, 모르는 출처는 부르지 않고 400")
    void krClaude2StartsAtTheTossClose() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        clock.set(kst("2026-12-01T05:00"));
        assertThatThrownBy(() -> claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2, "NAVER"))
                .isInstanceOf(InvalidRequestException.class).hasMessageContaining("가격 출처");
        fake.answer(KrClaudeFixtures.decision(9, null, KrClaudeFixtures.claude2Order("005930", "BUY", 10.0, null, PaperBooks.NEXT_OPEN)));

        ClaudeBookService.KrClaude2Started started = claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2, StartCloseRestart.SOURCE_TOSS);

        assertThat(fake.requests).hasSize(2);
        assertThat(fake.requests.get(1).user()).contains("종가(토스 잠정 종가 — NXT 종목은 20:00까지의 통합가)로 사후 체결된다")
                .doesNotContain("금융위 확정 종가)로 사후 체결");
        assertThat(store.fillsOf(PaperBooks.KR_CLAUDE2)).singleElement().satisfies(f -> {
            assertThat(f.ticker()).isEqualTo("005930");
            assertThat(f.price()).as("S 봉 토스 종가").isEqualTo(10_200.0);
            assertThat(f.priceSource()).startsWith("TOSS");
            assertThat(f.backfill()).isTrue();
            assertThat(f.observationDate()).isEqualTo(S);
        });
        assertThat(started.decision().response().path("startNote").asString()).contains("토스 종가");
        assertThat(store.books.get(PaperBooks.KR_CLAUDE2).status()).isEqualTo(PaperBooks.ACTIVE);
        assertThat(store.navSeries(PaperBooks.KR_CLAUDE2)).filteredOn(n -> n.tradingDate().equals(S)).singleElement()
                .satisfies(n -> assertThat(n.pricesFinal()).isFalse());
    }

    @Test
    @DisplayName("QA-165: 한국 Claude 계좌2 출발이 S 밤 관측치보다 24시간 넘게 뒤(금요일 밤 → 월요일 새벽)여도 신선도는 계좌1 출발 결정 순간(입력 동결)으로 "
            + "보아 주문을 거절하지 않고 출발일 종가로 사후 체결")
    void qa165Claude2StartLongAfterTheStartNight() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        clock.set(kst("2026-12-02T05:10"));   // S 밤 관측치(11-30 21:57)보다 31시간 뒤
        fake.answer(KrClaudeFixtures.decision(9, null, KrClaudeFixtures.claude2Order("005930", "BUY", 10.0, null, PaperBooks.NEXT_OPEN)));

        ClaudeBookService.KrClaude2Started started = claudeService.startKrClaude2(PaperBooks.KR_CLAUDE2, StartCloseRestart.SOURCE_TOSS);

        assertThat(started.decision().response().path("validation").get(0).path("rejectReason").isNull())
                .as("STALE_INPUT 아님").isTrue();
        assertThat(started.decision().status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(store.fillsOf(PaperBooks.KR_CLAUDE2)).singleElement()
                .satisfies(f -> assertThat(f.price()).isEqualTo(10_200.0));
    }

    @Test
    @DisplayName("한국 자유 시점 판(ADR 0027 결정 2) — kr.claude.freeTiming·kr.claude2.freeTiming을 켠 밤 결정: 두 계좌 모두 켠 판 시스템 프롬프트(하드 규칙 시점 줄·timing 줄)·"
            + "패킷 문장·응답 스키마(atLocal)로 부르고, AT_MINUTE 주문은 target_local과 함께 대기(만료는 기준일 + 3거래일 그대로), 종가 단일가 시간의 시각(15:20)은 "
            + "거절 행. 켠 판 계좌2는 기존 장중 확인 계획 행을 만들지 않음")
    void krFreeTimingDecisionsUseTheOnVariant() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        store.books.put(PaperBooks.KR_CLAUDE2, new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL,
                100_000_000, S, PaperBooks.ACTIVE, null, Book.MARKET_KR, Book.CURRENCY_KRW));
        com.macrodash.store.PaperStore.BookState first = store.states.get(PaperBooks.KR_CLAUDE);
        store.states.put(PaperBooks.KR_CLAUDE2, new com.macrodash.store.PaperStore.BookState(PaperBooks.KR_CLAUDE2, 100_000_000, 100_000_000, 0, 0,
                first.lastObservedAt(), first.lastProcessedCollectedAt(), S, null));
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        ((tools.jackson.databind.node.ObjectNode) kr.get("claude2")).put("freeTiming", true);
        ((tools.jackson.databind.node.ObjectNode) kr.get("claude")).put("freeTiming", true);

        fake.answer(KrClaudeFixtures.decision(10, null, KrClaudeFixtures.freeOrder("005930", "BUY", 10.0, null, PaperBooks.AT_MINUTE, "10:47")))
                .answer(KrClaudeFixtures.decision(10, null,
                        KrClaudeFixtures.freeOrder("005930", "BUY", 10.0, null, PaperBooks.AT_MINUTE, "15:15"),
                        KrClaudeFixtures.freeOrder("000660", "BUY", 5.0, null, PaperBooks.AT_MINUTE, "15:14")));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result next = runAt("2026-12-01T22:30");

        assertThat(next.outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(fake.requests).as("출발 1 + 계좌1 + 계좌2").hasSize(3);
        for (int i : new int[]{1, 2}) {
            KrClaudeFixtures.Request request = fake.requests.get(i);
            assertThat(request.system()).as("켠 판 시스템 프롬프트 " + i).contains(ClaudePrompts.KR_FT_TIMING_LINES)
                    .contains("- 체결 시점은 AT_MINUTE(다음 거래일의 지정한 분, 개장 10분 뒤 ~ 종가 단일가 시작 5분 전 앞 — atLocal에 한국 시간 "
                            + "HH:MM)뿐")
                    .doesNotContain("NEXT_OPEN뿐").doesNotContain("AT_1000").doesNotContain("## 장중 확인(고정)");
            assertThat(request.user()).as("켠 판 패킷 문장 " + i).contains(KrPacketBuilder.KR_FT_TIMING_LINE)
                    .contains(KrPacketBuilder.KR_FT_ALLOCATION_LINE).contains("\"variant\":\"freeTiming\"").contains("\"lastKst\":\"15:14\"");
            assertThat(request.schema().toString()).as("켠 판 스키마 " + i).contains("atLocal").contains("AT_MINUTE").contains("checkpoints=")
                    .doesNotContain("AT_1000").as("끈 판의 요청 칸(checkpoint — 단수·atKst)은 없음").doesNotContain("checkpoint=")
                    .doesNotContain("atKst");
            assertThat(request.system()).as("켠 판 장중 판단 절 " + i).contains("## 장중 판단(고정)").contains("1_basis.intraday");
        }
        assertThat(fake.requests.get(1).system()).as("계좌1에는 성향 절 없음").doesNotContain("## 투자 성향");
        assertThat(fake.requests.get(2).system()).contains("## 투자 성향(사용자 선택 — 공격투자형)");

        Decision one = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), one.id())).singleElement()
                .satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.AT_MINUTE);
                    assertThat(o.targetLocal()).isEqualTo(java.time.LocalTime.of(10, 47));
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                    assertThat(o.expiresOn()).as("한국은 기준일 + 3거래일 그대로").isEqualTo(LocalDate.of(2026, 12, 4));
                    assertThat(KrTimedLadder.targetOn(o, LocalDate.of(2026, 12, 2), new com.macrodash.analytics.KrxCalendar(
                            KrPaperMarket.holidaysByYear(KrFixtures.holidaysPayload(2026, 2027)), java.util.List.of(), java.util.Map.of())))
                            .as("장부가 세는 기준 시각 = 12-02 10:47 KST").isEqualTo(java.time.Instant.parse("2026-12-02T01:47:00Z"));
                });
        Decision two = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        java.util.List<com.macrodash.store.PaperStore.Order> second = store.ordersOf(PaperBooks.KR_CLAUDE2).stream()
                .filter(o -> java.util.Objects.equals(o.decisionId(), two.id())).toList();
        assertThat(second).extracting(o -> o.ticker() + " " + o.timing() + " " + o.status() + " " + o.targetLocal())
                .as("Claude 계좌의 지정 시각은 15:14까지(ADR 0050 — 종가 단일가 시작 5분 전 앞)")
                .containsExactly("005930 AT_MINUTE REJECTED 15:15", "000660 AT_MINUTE PENDING 15:14");
        assertThat(second.get(0).rejectReason()).isEqualTo(com.macrodash.analytics.OrderValidator.MALFORMED);
        assertThat(second.get(0).reason().path("validation").asString()).contains("09:10~15:14 KST");
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, LocalDate.of(2026, 12, 2))).as("켠 판은 기존 장중 확인 계획 행을 쓰지 않음").isEmpty();
    }

    @Test
    @DisplayName("한국 Claude 계좌2(사용자 결정 2026-11-02) — 운용 중이면 같은 밤 계좌1 다음에 따로 정기 결정: 같은 관측치·자료 게이트, 패킷의 계좌 몫은 "
            + "kr_claude2(자기 장부), 시스템 프롬프트에 투자 성향 절(기본 공격투자형·현금성 153130), 계좌1 결정·주문은 넣지 않음; 단계 2a — 계좌2만 체결 "
            + "시점 메뉴(고정 문단·패킷 문장·응답 스키마)로 매시 주문(AT_1000 + executionNote)을 받아 대기로 둠")
    void krClaude2DecidesIndependentlyAfterAccount1() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        // 계좌2 — 출발 작업이 남기는 모양(운용·출발일 S·현금만, 관측치 처리 기억은 계좌1과 같음)
        store.books.put(PaperBooks.KR_CLAUDE2, new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL,
                100_000_000, S, PaperBooks.ACTIVE, null, Book.MARKET_KR, Book.CURRENCY_KRW));
        com.macrodash.store.PaperStore.BookState first = store.states.get(PaperBooks.KR_CLAUDE);
        store.states.put(PaperBooks.KR_CLAUDE2, new com.macrodash.store.PaperStore.BookState(PaperBooks.KR_CLAUDE2, 100_000_000, 100_000_000, 0, 0,
                first.lastObservedAt(), first.lastProcessedCollectedAt(), S, null));

        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.withCheckpoint(KrClaudeFixtures.decision(10, null,
                KrClaudeFixtures.claude2Order("005930", "BUY", 10.0, null, PaperBooks.AT_1000)), "11:00", "005930"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result next = runAt("2026-12-01T22:30");

        assertThat(next.outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(fake.requests).as("출발 1 + 계좌1 + 계좌2").hasSize(3);
        Decision second = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        assertThat(second.status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), second.id())).singleElement()
                .satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.AT_1000);
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                    assertThat(o.reason().path("executionNote").asString()).isEqualTo("AT_1000 고른 이유");
                });
        assertThat(second.packet().path("1_basis").path("book").asString()).isEqualTo(PaperBooks.KR_CLAUDE2);
        assertThat(second.packet().path("9_portfolio").path("book").asString()).isEqualTo(PaperBooks.KR_CLAUDE2);
        assertThat(second.packet().path("9_portfolio").toString()).as("계좌1의 보유·주문은 넣지 않음").doesNotContain("005930");
        assertThat(second.response().path("gates").get(0).path("status").asString()).as("① kr_claude2").isEqualTo("PASS");
        assertThat(fake.requests.get(2).system()).contains("## 투자 성향(사용자 선택 — 공격투자형)").contains("현금성(153130)을 뺀");
        assertThat(fake.requests.get(1).system()).as("계좌1에는 성향 절 없음").doesNotContain("## 투자 성향");
        assertThat(fake.requests.get(2).system()).contains(ClaudePrompts.KR_CLAUDE2_TIMING_LINES).contains("## 체결(고정)");
        assertThat(fake.requests.get(1).system()).as("계좌1 고정 문단은 메뉴 없음").doesNotContain("AT_1000").contains(ClaudePrompts.KR_TIMING_LINE);
        assertThat(fake.requests.get(2).user()).contains(KrPacketBuilder.KR_CLAUDE2_TIMING_LINE)
                .contains(KrPacketBuilder.KR_CLAUDE2_ALLOCATION_LINE).contains(KrPacketBuilder.KR_CLAUDE2_TIMED_FILL_LINE);
        assertThat(fake.requests.get(1).user()).as("계좌1 패킷은 메뉴 문장 없음").doesNotContain("AT_1000")
                .contains(KrPacketBuilder.timingLine());
        assertThat(store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED)).isPresent();
        // 장중 확인 요청(단계 2b) — 목표 세션 E(12-02)의 PLANNED 행(서울 시각 11:00, 피드 MINUTE, 감시 목록), 응답에 계획을 남김
        com.macrodash.store.PaperStore.Checkpoint planned = store.checkpoint(PaperBooks.KR_CLAUDE2, LocalDate.of(2026, 12, 2)).orElseThrow();
        assertThat(planned.atLocal()).isEqualTo(java.time.LocalTime.of(11, 0));
        assertThat(planned.feed()).isEqualTo(ExecutionSection.FEED_MINUTE);
        assertThat(planned.watch()).containsExactly("005930");
        assertThat(planned.status()).isEqualTo(PaperBooks.CHECKPOINT_PLANNED);
        assertThat(planned.sourceDecisionId()).isEqualTo(second.id());
        assertThat(second.response().path("checkpointPlan").path("atKst").asString()).isEqualTo("11:00");
        assertThat(second.response().path("checkpointPlan").path("status").asString()).isEqualTo(PaperBooks.CHECKPOINT_PLANNED);
        assertThat(second.response().path("checkpointVerdict").path("accepted").asBoolean()).isTrue();
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE, LocalDate.of(2026, 12, 2))).as("계좌1은 장중 확인 없음").isEmpty();
        assertThat(fake.requests.get(2).system()).contains(ClaudePrompts.KR_CLAUDE2_CHECKPOINT_SECTION);
        assertThat(fake.requests.get(1).system()).as("계좌1 고정 문단에는 장중 확인 절 없음").doesNotContain("## 장중 확인");
        assertThat(fake.requests.get(2).user()).contains(KrPacketBuilder.KR_CLAUDE2_CHECKPOINT_LINE);
        assertThat(fake.requests.get(1).user()).doesNotContain("checkpoint");
    }

    // ------------------------------------------------------------------ 한국 Claude 계좌2 장중 확인(단계 2b — 명세 2026-11-02 §10)
    /** 장중 확인 목표 세션 E(밤 결정 12-01 → 12-02). */
    private static final LocalDate E = LocalDate.of(2026, 12, 2);

    /** 출발 → 계좌2 출발 상태 → 12-01 밤 계좌2 결정(장중 확인 11:00·감시 005930, 주문은 인자). 그 밤 계좌2 결정을 돌려줍니다. */
    private Decision krClaude2NightWithCheckpoint(KrClaudeFixtures.FakeAi fake, String... orders) {
        return krClaude2NightWithCheckpoint(fake, (Instant) null, orders);
    }

    /**
     * {@link #krClaude2NightWithCheckpoint(KrClaudeFixtures.FakeAi, String...)} — {@code nightDecidedAt}이 있으면 12-01 밤 실행 바로 앞에 가짜
     * 저장소의 DB 시각({@code dbNow})을 그 시각으로 옮겨, 밤 결정 행의 {@code decidedAt}이 기본값(10-26)이 아니라 그 시각이 되게 합니다(운영 DB는
     * decided_at = now()). 그 뒤 쓰는 주문·상태 행 시각도 이 값이라, 장중 확인을 돌리기 전에 부르는 쪽이 확인 시각으로 다시 옮깁니다.
     */
    private Decision krClaude2NightWithCheckpoint(KrClaudeFixtures.FakeAi fake, Instant nightDecidedAt, String... orders) {
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        store.books.put(PaperBooks.KR_CLAUDE2, new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL,
                100_000_000, S, PaperBooks.ACTIVE, null, Book.MARKET_KR, Book.CURRENCY_KRW));
        com.macrodash.store.PaperStore.BookState first = store.states.get(PaperBooks.KR_CLAUDE);
        store.states.put(PaperBooks.KR_CLAUDE2, new com.macrodash.store.PaperStore.BookState(PaperBooks.KR_CLAUDE2, 100_000_000,
                100_000_000, 0, 0, first.lastObservedAt(), first.lastProcessedCollectedAt(), S, null));
        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.withCheckpoint(
                KrClaudeFixtures.decision(10, null, orders), "11:00", "005930"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        if (nightDecidedAt != null) {
            store.dbNow = nightDecidedAt;
        }
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        return store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow();
    }

    /** 그 확인(12-02 11:00)의 감시 저장본 — 기준 069500·005930(10:00 창 시가 70,100)·000660, 받은 시각 {@code collectedAt}, 지연 5초. */
    private void watchKr(Instant collectedAt) {
        watchKr(E, collectedAt);
    }

    /** {@link #watchKr(Instant)}를 확인 세션 {@code session}으로. */
    private void watchKr(LocalDate session, Instant collectedAt) {
        tools.jackson.databind.node.ObjectNode payload = PaperFixtures.MAPPER.createObjectNode();
        payload.put("contract", 1).put("reference", "069500").put("fetchedAt", collectedAt.toString()).put("lagSeconds", 5);
        payload.putObject("checkpoint").put("book", PaperBooks.KR_CLAUDE2).put("sessionDate", session.toString()).put("atKst", "11:00");
        tools.jackson.databind.node.ObjectNode tickers = payload.putObject("tickers");
        for (String code : List.of("069500", "005930", "000660")) {
            tools.jackson.databind.node.ObjectNode t = tickers.putObject(code);
            t.put("session", session.toString());
            t.putArray("bars").addObject().put("label", "11:00").put("o", 70_500).put("h", 70_600).put("l", 70_400).put("c", 70_550)
                    .put("v", 900);
            t.putObject("windows").putArray("10:00").addObject().put("label", "10:01").put("open", 70_100).put("volume", 300);
            t.putObject("firstAfter");
            t.putObject("lastBar").put("label", "11:00").put("c", 70_550).put("v", 900);
        }
        payload.putArray("missing");
        KrFixtures.stub(reader, Datasets.SNAP_PAPER_WATCH_KR, KrFixtures.snapshot(Datasets.SNAP_PAPER_WATCH_KR, payload, collectedAt));
    }

    private PaperKrCheckpointJob checkpointJob() {
        return new PaperKrCheckpointJob(store, reader, marketData, claudeService,
                new PaperLedgerService(store, marketData, PaperFixtures.MAPPER), config(), PaperFixtures.MAPPER, clock);
    }

    private static final String KEEP = "{\"schemaVersion\":2,\"action\":\"KEEP\",\"summary\":\"밤 판단 유지\",\"orders\":[],"
            + "\"noTradeReason\":\"흐름이 밤 가정과 같음\"}";

    @Test
    @DisplayName("한국 장중 확인(2b) — 창(T+2분) 전·감시 저장본 전에는 부르지 않고, T 뒤 저장본이 오면 한 번 불러 KEEP → 결정 CHECKPOINT(NO_TRADE)·행 DONE(지연 5초), 패킷에 감시 봉·예상 장부(10:00 매수를 그 창 시가로 체결로 봄)·밤 12_hardRules")
    void krCheckpointKeep() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        Decision night = krClaude2NightWithCheckpoint(fake,
                KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();

        clock.set(kst("2026-12-02T11:01"));
        assertThat(checkpoint.run().changes()).as("창 시작(T + 2분) 전").isEmpty();
        clock.set(kst("2026-12-02T11:03"));
        assertThat(checkpoint.run().changes()).as("감시 저장본이 아직 없음 — 기다림").isEmpty();
        assertThat(fake.requests).hasSize(calls);

        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer(KEEP);
        clock.set(kst("2026-12-02T11:04"));
        assertThat(checkpoint.run().changes()).containsKey(E.toString());

        assertThat(fake.requests).hasSize(calls + 1);
        Decision cp = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT).orElseThrow();
        assertThat(cp.status()).isEqualTo(ClaudeBookService.STATUS_NO_TRADE);
        assertThat(cp.response().path("checkpoint").path("atKst").asString()).isEqualTo("11:00");
        assertThat(cp.response().path("checkpoint").path("lagSeconds").asInt()).isEqualTo(5);
        com.macrodash.store.PaperStore.Checkpoint row = store.checkpoint(PaperBooks.KR_CLAUDE2, E).orElseThrow();
        assertThat(row.status()).isEqualTo(PaperBooks.CHECKPOINT_DONE);
        assertThat(row.checkpointDecisionId()).isEqualTo(cp.id());
        assertThat(row.lagSeconds()).isEqualTo(5);
        assertThat(fake.requests.get(calls).system()).as("밤 결정과 같은 시스템 프롬프트").isEqualTo(fake.requests.get(calls - 1).system());
        JsonNode packet = cp.packet();
        assertThat(packet.path("1_basis").path("sourceDecisionId").asLong()).isEqualTo(night.id());
        assertThat(packet.path("1_basis").path("remainingTimings").toString()).contains("MARKET").contains("AT_1200")
                .doesNotContain("AT_1100");
        assertThat(packet.path("5_feed").path("tickers").path("005930").path("bars").get(0).get(0).asString()).isEqualTo("11:00");
        assertThat(packet.path(PacketBuilder.HARD_RULES)).isEqualTo(night.packet().path(PacketBuilder.HARD_RULES));
        JsonNode assumed = cp.response().path("expectedState").path("assumedFills");
        assertThat(assumed).singleElement().satisfies(a -> assertThat(a.toString()).contains("005930").contains("70100"));
        assertThat(cp.response().path("expectedState").path("note").asString()).isEqualTo(KrExpectedState.NOTE);
        assertThat(store.jobRuns).as("행을 바꾼 주기만 한국 접두어 기록으로").anySatisfy(r -> assertThat(r.job()).isEqualTo("kr.checkpoint"));

        clock.set(kst("2026-12-02T11:10"));
        checkpoint.run();
        assertThat(fake.requests).as("세션당 한 번").hasSize(calls + 1);
    }

    @Test
    @DisplayName("고정본(QA-362): 한국 계좌2 끈 판의 장중 확인 패킷 글자 — 밤 결정(10:00 매수 대기·11:00 확인 예약) 뒤 11:04에 조립한 패킷을 바이트로 얼림, "
            + "보낸 글자는 결정 행의 동결본과 같음")
    void goldenKrClaude2CheckpointPacket() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer(KEEP);
        clock.set(kst("2026-12-02T11:04"));

        assertThat(checkpoint.run().changes()).containsKey(E.toString());

        assertThat(fake.requests).hasSize(calls + 1);
        String sent = fake.requests.get(calls).user();
        com.macrodash.Golden.assertMatches("packet-kr-claude2-checkpoint.json", sent);
        Decision cp = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT).orElseThrow();
        assertThat(cp.packetText()).as("결정 행 동결본 = 보낸 패킷 글자").isEqualTo(sent);
        assertThat(cp.packet().path("1_basis").path("variant").isMissingNode()).as("끈 판 — 판 표시 없음").isTrue();
    }

    /** 운영자 초기화가 장부에 하는 일(PaperAdminService.reset) — 그 계좌의 결정·주문·계획·보유를 지우고 시작 전 현금 계좌로. */
    private void resetKrBook(String code) {
        store.resetBook(code);
        store.updateBookStatus(code, PaperBooks.NOT_STARTED);
        store.states.put(code, new com.macrodash.store.PaperStore.BookState(code, 100_000_000, 100_000_000, 0, 0, null, null, null, null));
    }

    /** 초기화 뒤 다시 출발한 계좌 — 운용 중, 같은 기준 거래일의 새 밤 결정 행(새 번호). */
    private void restartKrBook(String code) {
        store.updateBookStatus(code, PaperBooks.ACTIVE);
        store.insertDecisionIfAbsent(new Decision(0, code, NEXT, RuleBookService.SCHEDULED, null, "OK", "claude-test", 1,
                store.settings.version(), null, 40.0, null, null, null, PaperFixtures.MAPPER.createObjectNode(), null, null, null, false,
                null, 0)).orElseThrow();
    }

    @Test
    @DisplayName("QA-286 한국 장중 확인 — 호출하는 사이 계좌2를 초기화하면 비운 계좌에 리셋 전 결정 행을 남기지 않음(KEEP 응답 + 초기화). 과금된 호출은 "
            + "사용량에만")
    void krCheckpointResetDuringCallLeavesNoDecision() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer(KEEP);
        fake.duringCall = () -> resetKrBook(PaperBooks.KR_CLAUDE2);
        clock.set(kst("2026-12-02T11:04"));

        var outcome = checkpoint.run();

        assertThat(fake.requests).hasSize(calls + 1);
        assertThat(store.decisions.values()).as("비운 계좌에 결정 행 없음").noneMatch(d -> PaperBooks.KR_CLAUDE2.equals(d.bookCode()));
        assertThat(outcome.changes().values()).anySatisfy(change -> assertThat(change).startsWith("RESET_DURING_CALL"));
    }

    @Test
    @DisplayName("QA-286 한국 장중 확인 — 호출하는 사이 초기화 뒤 다시 출발한 계좌2에 옛 예약의 REPLACE 응답을 적용하지 않음(결정 행·주문 없음)")
    void krCheckpointResetAndRestartDuringCallAppliesNothing() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1400));
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer("{\"schemaVersion\":2,\"action\":\"REPLACE\",\"summary\":\"오후로 바꿈\",\"orders\":["
                + KrClaudeFixtures.claude2Order("000660", "BUY", 5.0, null, PaperBooks.MARKET) + "],\"noTradeReason\":null}");
        fake.duringCall = () -> {
            resetKrBook(PaperBooks.KR_CLAUDE2);
            restartKrBook(PaperBooks.KR_CLAUDE2);
        };
        clock.set(kst("2026-12-02T11:04"));

        checkpoint.run();

        assertThat(fake.requests).hasSize(calls + 1);
        assertThat(store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT)).as("옛 예약의 응답은 새 계좌의 결정이 아님").isEmpty();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).as("다시 출발한 계좌에 옛 응답의 주문 없음").isEmpty();
    }

    @Test
    @DisplayName("한국 장중 확인(2b) — REPLACE: 기준 시각이 지난 10:00 주문은 남기고 아직 오지 않은 14:00 주문만 '장중 확인이 대신함'으로 취소, 새 장중 시장가(MARKET) 주문을 대기로(기준 거래일 = 밤 결정의 d)")
    void krCheckpointReplace() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake,
                KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000),
                KrClaudeFixtures.claude2Order("000660", "BUY", 5.0, null, PaperBooks.AT_1400));
        Order ten = store.ordersOf(PaperBooks.KR_CLAUDE2).stream().filter(o -> PaperBooks.AT_1000.equals(o.timing())).findFirst().orElseThrow();
        Order two = store.ordersOf(PaperBooks.KR_CLAUDE2).stream().filter(o -> PaperBooks.AT_1400.equals(o.timing())).findFirst().orElseThrow();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer("{\"schemaVersion\":2,\"action\":\"REPLACE\",\"summary\":\"000660 대신 373220\",\"orders\":["
                + KrClaudeFixtures.claude2Order("373220", "BUY", 5.0, null, PaperBooks.MARKET) + "],\"noTradeReason\":null}");
        clock.set(kst("2026-12-02T11:04"));
        checkpointJob().run();

        Decision cp = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT).orElseThrow();
        assertThat(cp.status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(cp.response().path("applied").asBoolean()).isTrue();
        assertThat(cp.response().path("supersededOrders").toString()).isEqualTo("[" + two.id() + "]");
        assertThat(store.orders.get(two.id()).status()).isEqualTo(PaperBooks.ORDER_CANCELLED);
        assertThat(store.orders.get(ten.id()).status()).as("기준 시각이 지난 주문은 체결 예정").isEqualTo(PaperBooks.ORDER_PENDING);
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), cp.id()))
                .singleElement().satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.MARKET);
                    assertThat(o.ticker()).isEqualTo("373220");
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                    assertThat(o.asOfTradingDate()).isEqualTo(NEXT);
                });
    }

    @Test
    @DisplayName("QA-172: 휴장(주말) 다음 세션의 장중 확인 REPLACE — 밤 결정이 본 관측치 그대로라 새 주문을 받음(예전에는 지금 시각까지의 나이 24시간으로 세어 전부 STALE_INPUT)")
    void krCheckpointReplaceAfterClosure() {
        // 12-02를 임시휴장으로 — 12-01 밤 결정의 장중 확인 세션이 12-03이 되고, 12-01 21:57 관측치는 그때 37시간 지남(금요일 밤 → 월요일과 같은 모양).
        LocalDate after = closeE();
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        Decision night = krClaude2NightWithCheckpoint(fake, kst("2026-12-01T22:30"),
                KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000),
                KrClaudeFixtures.claude2Order("000660", "BUY", 5.0, null, PaperBooks.AT_1400));
        // 전제: 밤 결정 순간 = 실제 밤(12-01 22:30 — 관측치 12-01 21:57보다 33분 뒤). '밤 결정 순간으로 셈'은 아래 반대 경우가 가름.
        assertThat(night.decidedAt()).isEqualTo(kst("2026-12-01T22:30"));
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, after)).as("확인 세션 = 휴장 다음 거래일").isPresent();
        Order two = store.ordersOf(PaperBooks.KR_CLAUDE2).stream().filter(o -> PaperBooks.AT_1400.equals(o.timing())).findFirst().orElseThrow();
        watchKr(after, kst("2026-12-03T11:00:40"));
        fake.answer("{\"schemaVersion\":2,\"action\":\"REPLACE\",\"summary\":\"000660 대신 373220\",\"orders\":["
                + KrClaudeFixtures.claude2Order("373220", "BUY", 5.0, null, PaperBooks.MARKET) + "],\"noTradeReason\":null}");
        store.dbNow = kst("2026-12-03T11:04");   // 확인 결정·새 주문의 DB 시각 = 확인 시각(주문 createdAt이 MARKET 기준 시각을 정함)
        clock.set(kst("2026-12-03T11:04"));
        checkpointJob().run();

        Decision cp = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT).orElseThrow();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), cp.id()))
                .singleElement().satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.MARKET);
                    assertThat(o.rejectReason()).as("밤 결정이 본 관측치 그대로 — STALE_INPUT 아님").isNull();
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                });
        assertThat(cp.status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(cp.response().path("inputsStale").asBoolean(true)).as("검증 응답의 신선도 판정").isFalse();
        assertThat(store.orders.get(two.id()).status()).isEqualTo(PaperBooks.ORDER_CANCELLED);
    }

    @Test
    @DisplayName("QA-172 반대 경우: 밤 결정 순간에 관측치가 이미 묵었으면(다음 거래일 22:35 뒤) 장중 확인 REPLACE의 새 주문은 여전히 STALE_INPUT — 신선도 기준이 "
            + "밤 결정 순간이지 지금 시각이나 '절대 묵지 않는' 시각(EPOCH·관측치 수집 시각)이 아님")
    void krCheckpointReplaceStaysStaleWhenNightInputsWereOld() {
        LocalDate after = closeE();
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        // 밤 결정 행의 decided_at(DB 시각)을 12-03 22:35로 — 관측치(12-01 세션)의 다음 거래일 22:35라 묵기 시작하는 순간. 실제 한국 결정은 기한 안이라
        // 이런 간격이 생기지 않지만, 장중 확인 검증이 쓰는 기준 시각만 가르려고 나머지(관측치·감시 저장본·응답·확인 시각 11:04)는 위 QA-172 시험과 같게 둡니다.
        Decision night = krClaude2NightWithCheckpoint(fake, kst("2026-12-03T22:35"),
                KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000),
                KrClaudeFixtures.claude2Order("000660", "BUY", 5.0, null, PaperBooks.AT_1400));
        assertThat(night.decidedAt()).isEqualTo(kst("2026-12-03T22:35"));
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, after)).as("확인 세션 = 휴장 다음 거래일").isPresent();
        watchKr(after, kst("2026-12-03T11:00:40"));
        fake.answer("{\"schemaVersion\":2,\"action\":\"REPLACE\",\"summary\":\"000660 대신 373220\",\"orders\":["
                + KrClaudeFixtures.claude2Order("373220", "BUY", 5.0, null, PaperBooks.MARKET) + "],\"noTradeReason\":null}");
        store.dbNow = kst("2026-12-03T11:04");
        clock.set(kst("2026-12-03T11:04"));
        checkpointJob().run();

        Decision cp = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.CHECKPOINT).orElseThrow();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE2)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), cp.id()))
                .singleElement().satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.MARKET);
                    assertThat(o.rejectReason()).as("밤 결정 순간에 이미 묵은 관측치").isEqualTo("STALE_INPUT");
                    assertThat(o.status()).isEqualTo("REJECTED");
                });
        assertThat(cp.response().path("inputsStale").asBoolean(false)).as("검증 응답의 신선도 판정").isTrue();
        assertThat(cp.status()).isEqualTo(ClaudeBookService.STATUS_NO_TRADE);
    }

    // ------------------------------------------------------------------ 한국 장중 판단(자유 시점 판 — ADR 0027 결정 3)
    private PaperKrIntradayJob intradayJob() {
        return new PaperKrIntradayJob(store, reader, marketData, claudeService,
                new PaperLedgerService(store, marketData, PaperFixtures.MAPPER), config(), PaperFixtures.MAPPER, clock);
    }

    /** 출발 → 계좌2 운용 상태 → 두 계좌의 자유 시점 판 스위치를 켬. */
    private void startWithFreeTiming(KrClaudeFixtures.FakeAi fake) {
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        store.books.put(PaperBooks.KR_CLAUDE2, new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL,
                100_000_000, S, PaperBooks.ACTIVE, null, Book.MARKET_KR, Book.CURRENCY_KRW));
        com.macrodash.store.PaperStore.BookState first = store.states.get(PaperBooks.KR_CLAUDE);
        store.states.put(PaperBooks.KR_CLAUDE2, new com.macrodash.store.PaperStore.BookState(PaperBooks.KR_CLAUDE2, 100_000_000,
                100_000_000, 0, 0, first.lastObservedAt(), first.lastProcessedCollectedAt(), S, null));
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        ((tools.jackson.databind.node.ObjectNode) kr.get("claude2")).put("freeTiming", true);
        ((tools.jackson.databind.node.ObjectNode) kr.get("claude")).put("freeTiming", true);
    }

    /** 자유 시점 판 결정 응답에 장중 판단 예약({@code checkpoints} — 배열 글자 그대로)을 더함. */
    private static String withCheckpoints(String decision, String checkpoints) {
        return decision.replace(",\"confidence\":", ",\"checkpoints\":" + checkpoints + ",\"confidence\":");
    }

    /** 감시 저장본 — 신원 목록({@code identities} — '계좌 시각 순번')과 069500·005930·000660의 봉·09:00 창(시가 70,100). */
    private void watchKrPlans(Instant collectedAt, String... identities) {
        watchKrPlans(E, collectedAt, identities);
    }

    /** {@link #watchKrPlans(Instant, String...)}를 판단 세션 {@code session}으로. */
    private void watchKrPlans(LocalDate session, Instant collectedAt, String... identities) {
        tools.jackson.databind.node.ObjectNode payload = PaperFixtures.MAPPER.createObjectNode();
        payload.put("contract", 1).put("reference", "069500").put("fetchedAt", collectedAt.toString()).put("lagSeconds", 4);
        tools.jackson.databind.node.ArrayNode list = payload.putArray("checkpoints");
        for (String identity : identities) {
            String[] parts = identity.split(" ");
            list.addObject().put("book", parts[0]).put("sessionDate", session.toString()).put("atKst", parts[1])
                    .put("slot", Integer.parseInt(parts[2]));
        }
        payload.set("checkpoint", ((tools.jackson.databind.node.ObjectNode) list.get(0).deepCopy()).without("slot"));
        String label = KrTimedLadder.label(collectedAt.atZone(com.macrodash.analytics.KrxCalendar.SEOUL).toLocalTime().withSecond(0));
        tools.jackson.databind.node.ObjectNode tickers = payload.putObject("tickers");
        for (String code : List.of("069500", "005930", "000660", "005380", "373220")) {
            tools.jackson.databind.node.ObjectNode t = tickers.putObject(code);
            t.put("session", session.toString());
            t.putArray("bars").addObject().put("label", label).put("o", 70_500).put("h", 70_600).put("l", 70_400).put("c", 70_550)
                    .put("v", 900);
            tools.jackson.databind.node.ObjectNode windows = t.putObject("windows");
            windows.putArray("09:00").addObject().put("label", "09:01").put("open", 70_100).put("volume", 300);
            // 켠 판(kr-ft-2부터)의 가장 이른 지정 시각 09:10 창 — 시가가 없는 판의 '이미 지난 주문'은 이 창 가격으로 어림.
            windows.putArray("09:10").addObject().put("label", "09:11").put("open", 70_100).put("volume", 300);
            t.putObject("firstAfter");
            t.putObject("lastBar").put("label", label).put("c", 70_550).put("v", 900);
        }
        payload.putArray("missing");
        KrFixtures.stub(reader, Datasets.SNAP_PAPER_WATCH_KR, KrFixtures.snapshot(Datasets.SNAP_PAPER_WATCH_KR, payload, collectedAt));
    }

    private static String intradayReply(String action, String next, String... orders) {
        return "{\"schemaVersion\":2,\"action\":\"" + action + "\",\"summary\":\"장중 판단\",\"orders\":[" + String.join(",", orders)
                + "],\"noTradeReason\":" + (orders.length == 0 ? "\"관망\"" : "null") + ",\"nextCheckpoint\":" + next + "}";
    }

    @Test
    @DisplayName("QA-363 한국 장중 판단 — 응답 뒤 쓰기가 실패해 남긴 결정 행(API_ERROR·AFTER_RESPONSE)도 재시도 수 0(장중 판단은 재시도가 없는 종류)이고 "
            + "다시 부르지 않음")
    void krIntradayAfterResponseFailureIsNotARetry() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "09:10")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        PaperKrIntradayJob intraday = intradayJob();
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        fake.answer(intradayReply("KEEP", null));
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        failIntradayDone.set(true);

        intraday.run();

        assertThat(fake.requests).hasSize(calls + 1);
        Decision d = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(d.status()).isEqualTo(ClaudeBookService.STATUS_API_ERROR);
        assertThat(d.response().path("failure").path("stage").asString()).isEqualTo("AFTER_RESPONSE");
        assertThat(d.retryCount()).as("장중 판단은 한 번만 부름 — 재시도 수 0").isZero();
        clock.set(kst("2026-12-02T09:16"));
        intraday.run();
        assertThat(fake.requests).as("과금된 응답 — 다시 부르지 않음").hasSize(calls + 1);
    }

    /** 켠 판 계좌1의 밤 결정(09:10 판단 예약·09:10 매수 대기) 뒤, 09:14에 그 계획의 감시 저장본이 온 상태 — 다음 {@code intraday.run()}이 한 번 부름. */
    private int krIntradayReadyToCall(KrClaudeFixtures.FakeAi fake) {
        startWithFreeTiming(fake);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        return calls;
    }

    @Test
    @DisplayName("QA-286 한국 장중 판단 — 호출하는 사이 계좌1을 초기화하면 비운 계좌에 리셋 전 결정 행을 남기지 않음(KEEP 응답 + 초기화). 과금된 호출은 "
            + "사용량에만")
    void krIntradayResetDuringCallLeavesNoDecision() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        int calls = krIntradayReadyToCall(fake);
        PaperKrIntradayJob intraday = intradayJob();
        fake.answer(intradayReply("KEEP", null));
        fake.duringCall = () -> resetKrBook(PaperBooks.KR_CLAUDE);

        var outcome = intraday.run();

        assertThat(fake.requests).hasSize(calls + 1);
        assertThat(store.decisions.values()).as("비운 계좌에 결정 행 없음").noneMatch(d -> PaperBooks.KR_CLAUDE.equals(d.bookCode()));
        assertThat(outcome.changes().values()).anySatisfy(change -> assertThat(change).startsWith("RESET_DURING_CALL"));
    }

    @Test
    @DisplayName("QA-286 한국 장중 판단 — 호출하는 사이 초기화 뒤 다시 출발한 계좌1에 옛 예약의 REPLACE 응답을 적용하지 않음(결정 행·주문·다음 예약 없음)")
    void krIntradayResetAndRestartDuringCallAppliesNothing() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        int calls = krIntradayReadyToCall(fake);
        PaperKrIntradayJob intraday = intradayJob();
        fake.answer(intradayReply("REPLACE", "{\"at\":\"10:30\",\"watch\":[\"005930\"],\"question\":\"수급이 이어지나\"}",
                KrClaudeFixtures.freeOrder("000660", "BUY", 5.0, null, PaperBooks.MARKET, null)));
        fake.duringCall = () -> {
            resetKrBook(PaperBooks.KR_CLAUDE);
            restartKrBook(PaperBooks.KR_CLAUDE);
        };

        intraday.run();

        assertThat(fake.requests).hasSize(calls + 1);
        assertThat(store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1)).as("옛 예약의 응답은 새 계좌의 결정이 아님").isEmpty();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE)).as("다시 출발한 계좌에 옛 응답의 주문 없음").isEmpty();
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).as("옛 응답의 다음 예약도 없음").isEmpty();
    }

    @Test
    @DisplayName("한국 장중 판단(ADR 0027 결정 3) — 켠 판 계좌1의 밤 결정이 09:10·13:00 판단을 예약 → 09:13에 그 계획의 감시 저장본이 오면 한 번 부름(밤 결정과 "
            + "같은 시스템 프롬프트·한국 장중 판단 스키마·패킷의 계좌·순번·남은 시점). REPLACE: 이미 지난 09:10 지정 시각 주문(켠 판의 가장 이른 분)은 남기고 "
            + "13:30 지정 시각 주문만 대신함 — 한국 시각을 미국 표로 세지 않음. 새 장중 시장가 주문은 대기, nextCheckpoint가 둘째 예약(13:00)을 10:30으로 바꿈")
    void krIntradayJudgmentReplacesAndReschedules() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "09:10"),
                        KrClaudeFixtures.freeOrder("000660", "BUY", 5.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"13:00\",\"watch\":[\"000660\"],\"question\":\"오후 확인\"},"
                                + "{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        Decision night = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.atLocal() + " " + p.feed() + " "
                + p.watch() + " " + p.status() + " " + p.variant()).as("시각 순으로 순번 — 한국은 늘 감시 1분봉")
                .containsExactly("1 09:10 MINUTE [005930] PLANNED kr-ft-3", "2 13:00 MINUTE [000660] PLANNED kr-ft-3");
        assertThat(night.response().path("intradayPlan").path("planned").get(0).path("atKst").asString()).isEqualTo("09:10");
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE2, E)).as("계좌2는 예약하지 않음").isEmpty();
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, E)).as("끈 판의 장중 확인 표는 쓰지 않음").isEmpty();
        Order open = store.ordersOf(PaperBooks.KR_CLAUDE).stream().filter(o -> java.util.Objects.equals(o.decisionId(), night.id())
                && java.time.LocalTime.of(9, 10).equals(o.targetLocal())).findFirst().orElseThrow();
        assertThat(open.status()).as("밤 결정의 09:10 지정 시각 주문은 대기").isEqualTo(PaperBooks.ORDER_PENDING);
        Order afternoon = store.ordersOf(PaperBooks.KR_CLAUDE).stream().filter(o -> java.util.Objects.equals(o.decisionId(), night.id())
                && java.time.LocalTime.of(13, 30).equals(o.targetLocal())).findFirst().orElseThrow();
        PaperKrIntradayJob intraday = intradayJob();
        int calls = fake.requests.size();
        // 장중 판단만 medium(공유 키 intradayEffort — ADR 0031 결정 6), 밤 결정은 effort(high) 그대로.
        ((tools.jackson.databind.node.ObjectNode) store.settings.body()).put(IntradayPolicy.EFFORT, "medium");

        clock.set(kst("2026-12-02T09:11"));
        assertThat(intraday.run().changes()).as("창 시작(T + 2분) 전").isEmpty();
        clock.set(kst("2026-12-02T09:13"));
        watchKrPlans(kst("2026-12-02T09:10:30"), PaperBooks.KR_CLAUDE2 + " 09:10 1");
        assertThat(intraday.run().changes()).as("다른 계좌 계획의 저장본 — 기다림").isEmpty();
        assertThat(fake.requests).hasSize(calls);

        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE2 + " 09:10 1", PaperBooks.KR_CLAUDE + " 09:10 1");
        fake.answer(intradayReply("REPLACE", "{\"at\":\"10:30\",\"watch\":[\"373220\"],\"question\":\"수급이 이어지나\"}",
                KrClaudeFixtures.freeOrder("373220", "BUY", 5.0, null, PaperBooks.MARKET, null)));
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        assertThat(intraday.run().changes()).containsKey("kr_claude " + E + " #1");

        assertThat(fake.requests).hasSize(calls + 1);
        KrClaudeFixtures.Request request = fake.requests.get(calls);
        assertThat(request.system()).as("밤 결정과 같은 시스템 프롬프트(켠 판)").isEqualTo(fake.requests.get(calls - 2).system())
                .contains("## 장중 판단(고정)");
        assertThat(request.effort()).as("장중 판단은 intradayEffort").isEqualTo("medium");
        assertThat(fake.requests.get(calls - 2).effort()).as("밤 결정은 effort").isEqualTo("high");
        assertThat(request.schema().toString()).contains("nextCheckpoint=").contains("AT_MINUTE").contains("KEEP")
                .doesNotContain("AT_1000").doesNotContain("stance");
        Decision d = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        JsonNode basis = d.packet().path("1_basis");
        assertThat(basis.path("book").asString()).isEqualTo(PaperBooks.KR_CLAUDE);
        assertThat(basis.path("decisionKind").asString()).isEqualTo("INTRADAY_1");
        assertThat(basis.path("variant").asString()).isEqualTo(PacketBuilder.VARIANT_FREE);
        assertThat(basis.path("fixedRules").asString()).isEqualTo(KrPacketBuilder.KR_FREE_FIXED_RULES_VERSION);
        assertThat(basis.path("slot").asInt()).isEqualTo(1);
        assertThat(basis.path("sourceDecisionId").asLong()).isEqualTo(night.id());
        assertThat(basis.path("remainingTimings").toString()).as("그날 종가는 받지 않음(ADR 0050)").isEqualTo("[\"MARKET\",\"AT_MINUTE\"]");
        assertThat(basis.path("atMinute").path("firstKst").asString()).as("09:14 + 60초 뒤의 다음 분").isEqualTo("09:16");
        assertThat(basis.path("atMinute").path("lastKst").asString()).as("종가 단일가 시작 5분 전 앞").isEqualTo("15:14");
        assertThat(basis.path("nextCheckpoint").path("available").asBoolean()).isTrue();
        assertThat(basis.path("nextCheckpoint").path("firstKst").asString()).as("09:10 + 20분").isEqualTo("09:30");
        assertThat(basis.path("nextCheckpoint").path("lastKst").asString()).isEqualTo("14:50");
        assertThat(basis.path("origin").asString()).as("밤 결정의 예약").isEqualTo("RESERVED");
        assertThat(basis.path("remainingJudgments").asInt()).as("세션당 2 − 순번 1").isEqualTo(1);
        assertThat(basis.path("nextCheckpoint").path("replaces").toString()).as("다음 순번의 남은 예약(13:00)")
                .isEqualTo("{\"atKst\":\"13:00\",\"origin\":\"RESERVED\"}");
        assertThat(basis.path("nextCheckpoint").path("laterReserved").isNull()).as("세션당 2 — 그 뒤 예약 없음").isTrue();
        assertThat(d.packet().path("2_request").path("trigger").isNull()).isTrue();
        assertThat(d.packet().path("0_instructions").path("lines").get(0).asString()).startsWith("장중 판단이다");
        assertThat(d.packet().path("0_instructions").path("lines").toString()).contains("2_request.trigger").contains("1_basis.origin");
        assertThat(d.packet().path("5_feed").path("tickers").propertyNames()).as("이 계획의 감시·보유·대기·기준 종목만 — 373220은 다른 계획의 것")
                .containsExactlyInAnyOrder("069500", "005930", "000660", "005380");
        assertThat(d.packet().path(PacketBuilder.HARD_RULES)).isEqualTo(night.packet().path(PacketBuilder.HARD_RULES));

        assertThat(d.status()).isEqualTo(ClaudeBookService.STATUS_OK);
        assertThat(d.response().path("applied").asBoolean()).isTrue();
        assertThat(d.response().path("supersededOrders").toString()).isEqualTo("[" + afternoon.id() + "]");
        assertThat(store.orders.get(open.id()).status()).as("09:10 지정 시각은 이미 지남 — 체결 예정으로 남김").isEqualTo(PaperBooks.ORDER_PENDING);
        assertThat(store.orders.get(afternoon.id()).status()).isEqualTo(PaperBooks.ORDER_CANCELLED);
        assertThat(d.response().path("expectedState").path("assumedFills")).singleElement()
                .satisfies(a -> assertThat(a.toString()).contains("005380").contains("70100"));
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), d.id())).singleElement()
                .satisfies(o -> {
                    assertThat(o.timing()).isEqualTo(PaperBooks.MARKET);
                    assertThat(o.ticker()).isEqualTo("373220");
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                    assertThat(o.asOfTradingDate()).isEqualTo(NEXT);
                });
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.atLocal() + " " + p.watch() + " "
                + p.status() + " " + p.sourceDecisionId() + " " + p.requestedByDecisionId()).containsExactly(
                "1 09:10 [005930] DONE " + night.id() + " null", "2 10:30 [373220] PLANNED " + night.id() + " " + d.id());
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(0).lagSeconds()).isEqualTo(4);
        assertThat(d.response().path("intradayPlan").path("planned").get(0).path("atKst").asString()).isEqualTo("10:30");
        assertThat(store.jobRuns).anySatisfy(r -> assertThat(r.job()).isEqualTo("kr.intraday"));

        clock.set(kst("2026-12-02T09:20"));
        intraday.run();
        assertThat(fake.requests).as("순번마다 한 번").hasSize(calls + 1);
        assertThat(checkpointJob().run().planned()).as("끈 판의 장중 확인 작업은 장중 판단 계획 행을 보지 않음").isZero();
    }

    @Test
    @DisplayName("QA-1056: 개장 전 결정(ADR 0039 — kr.decisionBeforeOpenMinutes 70)이 휴장 뒤 아침 07:50에 나면 그 정기 결정의 주문과, 그 결정을 "
            + "기준으로 신선도를 세는 09:10 장중 판단 REPLACE의 새 주문을 모두 받음 — 관측치는 앞 거래일 밤에 받은 것뿐이라 나이로는 24시간이 넘음")
    void krMorningDecisionAfterClosureAndItsIntradayReplaceAreAccepted() {
        // 12-02를 임시휴장으로 — 12-01 세션의 결정이 12-03 07:50에 나고, 12-01 21:57 관측치는 그때 33시간 53분 지남(금요일 밤 → 월요일 아침과 같은 모양).
        LocalDate after = closeE();
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr")).put("decisionBeforeOpenMinutes", 70);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        store.dbNow = kst("2026-12-03T07:50");

        assertThat(runAt("2026-12-03T07:50").outcome()).isEqualTo(PaperDecisionJob.DECIDED);

        Decision morning = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        assertThat(morning.decidedAt()).as("전제: 결정 순간 = 휴장 뒤 아침").isEqualTo(kst("2026-12-03T07:50"));
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), morning.id()))
                .singleElement().satisfies(o -> {
                    assertThat(o.rejectReason()).as("정기 결정의 주문").isNull();
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                });
        assertThat(morning.response().path("inputsStale").asBoolean(true)).isFalse();

        watchKrPlans(after, kst("2026-12-03T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        fake.answer(intradayReply("REPLACE", null, KrClaudeFixtures.freeOrder("373220", "BUY", 5.0, null, PaperBooks.MARKET, null)));
        clock.set(kst("2026-12-03T09:14"));
        store.dbNow = kst("2026-12-03T09:14");
        intradayJob().run();

        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(store.ordersOf(PaperBooks.KR_CLAUDE)).filteredOn(o -> java.util.Objects.equals(o.decisionId(), judged.id()))
                .singleElement().satisfies(o -> {
                    assertThat(o.rejectReason()).as("그 세션 장중 판단의 새 주문").isNull();
                    assertThat(o.status()).isEqualTo(PaperBooks.ORDER_PENDING);
                });
        assertThat(judged.response().path("inputsStale").asBoolean(true)).isFalse();
    }

    @Test
    @DisplayName("QA-309 한국: 세션당 3·밤 결정의 예약 09:10·11:00·13:00 — 첫 판단 패킷의 nextCheckpoint 끝은 그대로 남는 셋째 13:00 − 20분(12:40)이고 "
            + "laterReserved로 실림. 셋째와 20분 안(12:50)인 nextCheckpoint는 버리고 행은 그대로(순번 순 = 시각 순)")
    void krNextCheckpointKeepsTheLaterReservation() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr")).put("intradayMaxPerSession", 3);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(8, "관망"), "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"첫 확인\"},"
                        + "{\"at\":\"11:00\",\"watch\":[\"005930\"],\"question\":\"둘째 확인\"},"
                        + "{\"at\":\"13:00\",\"watch\":[\"005930\"],\"question\":\"셋째 확인\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.atLocal() + " " + p.status())
                .containsExactly("1 09:10 PLANNED", "2 11:00 PLANNED", "3 13:00 PLANNED");
        PaperKrIntradayJob intraday = intradayJob();

        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        fake.answer(intradayReply("KEEP", "{\"at\":\"12:50\",\"watch\":[\"005930\"],\"question\":\"오후 확인\"}"));
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        assertThat(intraday.run().changes()).containsKey("kr_claude " + E + " #1");

        Decision d = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        JsonNode options = d.packet().path("1_basis").path("nextCheckpoint");
        assertThat(options.path("available").asBoolean()).isTrue();
        assertThat(options.path("firstKst").asString()).isEqualTo("09:30");
        assertThat(options.path("lastKst").asString()).as("셋째 13:00 − 20분").isEqualTo("12:40");
        assertThat(options.path("replaces").toString()).isEqualTo("{\"atKst\":\"11:00\",\"origin\":\"RESERVED\"}");
        assertThat(options.path("laterReserved").toString()).isEqualTo("{\"atKst\":\"13:00\",\"origin\":\"RESERVED\"}");
        assertThat(d.packet().path("1_basis").path("remainingJudgments").asInt()).isEqualTo(2);
        JsonNode view = d.response().path("intradayPlan");
        assertThat(view.path("planned").size()).isZero();
        assertThat(view.path("rejected").get(0).path("reason").asString()).startsWith("CHECKPOINT_INVALID").contains("13:00 KST");
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.atLocal() + " " + p.status())
                .containsExactly("1 09:10 DONE", "2 11:00 PLANNED", "3 13:00 PLANNED");
    }

    @Test
    @DisplayName("한국 장중 판단 — 세션당 횟수 설정(kr.intradayMaxPerSession) 0이면 부르지 않고 창 뒤 SKIPPED INTRADAY_OFF, 창을 놓치면 EXPIRED, 응답이 "
            + "실패하면 결정 행(API_ERROR)·계획 행 DONE으로 끝내고 다시 부르지 않음")
    void krIntradayOffMissedAndNoRetry() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        String both = "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"첫 확인\"},"
                + "{\"at\":\"11:00\",\"watch\":[\"005930\"],\"question\":\"둘째 확인\"}]";
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(8, "관망"), both))
                .answer(withCheckpoints(KrClaudeFixtures.decision(8, "관망"), both));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        PaperKrIntradayJob intraday = intradayJob();
        int calls = fake.requests.size();
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");

        // 09:10 판단 — 횟수 0: 창 안에서는 그대로, 창 뒤 SKIPPED.
        kr.put("intradayMaxPerSession", 0);
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1", PaperBooks.KR_CLAUDE2 + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        assertThat(intraday.run().changes()).isEmpty();
        clock.set(kst("2026-12-02T09:31"));
        intraday.run();
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(0).reason()).isEqualTo(PaperIntradayJob.INTRADAY_OFF);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE2, E).get(0).status()).isEqualTo(PaperBooks.CHECKPOINT_SKIPPED);
        assertThat(fake.requests).hasSize(calls);

        // 11:00 판단 — 계좌1은 응답 실패(재시도 없음), 계좌2는 감시 저장본이 끝까지 없어 놓침.
        kr.put("intradayMaxPerSession", 2);
        watchKrPlans(kst("2026-12-02T11:00:40"), PaperBooks.KR_CLAUDE + " 11:00 2");
        fake.fail("API_ERROR", "overloaded");
        clock.set(kst("2026-12-02T11:03"));
        store.dbNow = kst("2026-12-02T11:03");
        intraday.run();
        Decision failed = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_2).orElseThrow();
        assertThat(failed.status()).isEqualTo("API_ERROR");
        assertThat(failed.response().path("summary").asString()).contains("장중 판단 재시도 없음");
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(1).status()).isEqualTo(PaperBooks.CHECKPOINT_DONE);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(1).reason()).isEqualTo("API_ERROR — 재시도 없음");
        clock.set(kst("2026-12-02T11:21"));
        intraday.run();
        assertThat(fake.requests).as("다시 부르지 않음").hasSize(calls + 1);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE2, E).get(1).status()).isEqualTo(PaperBooks.CHECKPOINT_EXPIRED);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE2, E).get(1).reason()).isEqualTo(PaperCheckpointJob.NO_WATCH_SNAPSHOT);
    }

    @Test
    @DisplayName("한국 보장 1회(kr.intradayMinPerSession 1 — ADR 0031 결정 4): 밤 결정이 장중 판단을 예약하지 않은 세션 — 11:30 KST 전에는 넣지 않고, "
            + "11:30에 두 계좌에 보장 행(11:31·감시 1분봉·출처 GUARANTEE·밤 결정)을 넣음 → 그 계획의 감시 저장본이 오면 정기 문턱으로 한 번 부름(결정 응답 "
            + "checkpoint.origin GUARANTEE), 부른 뒤에는 다시 넣지 않음")
    void krGuaranteesOneJudgmentByMidSession() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        Decision night = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).as("밤 결정은 예약하지 않음").isEmpty();
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr")).put("intradayMinPerSession", 1);
        PaperKrIntradayJob intraday = intradayJob();
        int calls = fake.requests.size();

        clock.set(kst("2026-12-02T11:29"));
        store.dbNow = kst("2026-12-02T11:29");
        assertThat(intraday.run().changes()).as("11:30 KST 전").isEmpty();
        clock.set(kst("2026-12-02T11:30"));
        store.dbNow = kst("2026-12-02T11:30");
        assertThat(intraday.run().changes()).containsEntry(PaperBooks.KR_CLAUDE + " " + E + " #1", "PLANNED GUARANTEE 11:31 KST")
                .containsEntry(PaperBooks.KR_CLAUDE2 + " " + E + " #1", "PLANNED GUARANTEE 11:31 KST");
        com.macrodash.store.PaperStore.IntradayPlan made = store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(0);
        assertThat(made.origin()).isEqualTo(com.macrodash.store.PaperStore.IntradayPlan.ORIGIN_GUARANTEE);
        assertThat(made.feed()).isEqualTo(ExecutionSection.FEED_MINUTE);
        assertThat(made.manual()).isFalse();
        assertThat(made.sourceDecisionId()).isEqualTo(night.id());
        assertThat(made.variant()).isEqualTo(KrPacketBuilder.KR_FREE_FIXED_RULES_VERSION);

        watchKrPlans(kst("2026-12-02T11:31:40"), PaperBooks.KR_CLAUDE + " 11:31 1", PaperBooks.KR_CLAUDE2 + " 11:31 1");
        fake.answer(intradayReply("KEEP", null)).answer(intradayReply("KEEP", null));
        clock.set(kst("2026-12-02T11:34"));
        store.dbNow = kst("2026-12-02T11:34");
        intraday.run();
        assertThat(fake.requests).hasSize(calls + 2);
        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(judged.response().path("checkpoint").path("origin").asString())
                .isEqualTo(com.macrodash.store.PaperStore.IntradayPlan.ORIGIN_GUARANTEE);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.status()).containsExactly("1 DONE");

        clock.set(kst("2026-12-02T12:10"));
        store.dbNow = kst("2026-12-02T12:10");
        intraday.run();
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).as("부른 뒤 — 다시 넣지 않음").hasSize(1);
        assertThat(fake.requests).hasSize(calls + 2);
    }

    @Test
    @DisplayName("한국 고정 일정(kr.intradayFixed — ADR 0039): 보장 최소 횟수가 0이어도 작업이 실행을 열어 개장 1시간 뒤(10:00)·마감 40분 전(14:50)에 두 "
            + "계좌에 한 행씩 넣는다(출처 GUARANTEE·질문은 고정 시각의 것) — 그 시각 2분 전부터 넣고, 판단 응답의 nextCheckpoint는 받지 않으며, "
            + "14:50 행은 받는 범위의 끝에 그대로 든다")
    void krFixedScheduleInsertsRowsAtTheTwoTimes() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr")).put("intradayFixed", true).put("intradayMaxPerSession", 3);
        assertThat(store.settings.body().get("kr").get("intradayMinPerSession").asInt()).as("보장은 꺼진 그대로").isZero();
        PaperKrIntradayJob intraday = intradayJob();
        int calls = fake.requests.size();

        clock.set(kst("2026-12-02T09:57"));
        store.dbNow = kst("2026-12-02T09:57");
        assertThat(intraday.run().changes()).as("10:00의 2분 전까지는 넣지 않음").isEmpty();
        clock.set(kst("2026-12-02T09:58"));
        store.dbNow = kst("2026-12-02T09:58");
        assertThat(intraday.run().changes()).containsEntry(PaperBooks.KR_CLAUDE + " " + E + " #1", "PLANNED GUARANTEE 10:00 KST")
                .containsEntry(PaperBooks.KR_CLAUDE2 + " " + E + " #1", "PLANNED GUARANTEE 10:00 KST");
        com.macrodash.store.PaperStore.IntradayPlan made = store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(0);
        assertThat(made.origin()).isEqualTo(com.macrodash.store.PaperStore.IntradayPlan.ORIGIN_GUARANTEE);
        assertThat(made.question()).isEqualTo(IntradayScheduler.FIXED_QUESTION_OPEN);

        // 판단이 다음 판단을 예약해도(nextCheckpoint 11:00) 고정 일정 판은 받지 않는다 — 다음 행은 코드가 14:50에 넣는다.
        watchKrPlans(kst("2026-12-02T10:00:40"), PaperBooks.KR_CLAUDE + " 10:00 1", PaperBooks.KR_CLAUDE2 + " 10:00 1");
        String next = "{\"at\":\"11:00\",\"watch\":[\"005930\"],\"question\":\"한 번 더\"}";
        fake.answer(intradayReply("KEEP", next)).answer(intradayReply("KEEP", next));
        clock.set(kst("2026-12-02T10:03"));
        store.dbNow = kst("2026-12-02T10:03");
        intraday.run();
        assertThat(fake.requests).hasSize(calls + 2);
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E)).extracting(p -> p.slot() + " " + p.status()).as("예약 행이 생기지 않음")
                .containsExactly("1 DONE");
        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(judged.packet().toString()).contains("고정 시각의 판단");

        clock.set(kst("2026-12-02T12:00"));
        store.dbNow = kst("2026-12-02T12:00");
        assertThat(intraday.run().changes()).as("세션 중간에는 넣지 않음").isEmpty();
        clock.set(kst("2026-12-02T14:48"));
        store.dbNow = kst("2026-12-02T14:48");
        assertThat(intraday.run().changes()).containsEntry(PaperBooks.KR_CLAUDE + " " + E + " #2", "PLANNED GUARANTEE 14:50 KST")
                .containsEntry(PaperBooks.KR_CLAUDE2 + " " + E + " #2", "PLANNED GUARANTEE 14:50 KST");
        assertThat(store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(1).question()).isEqualTo(IntradayScheduler.FIXED_QUESTION_CLOSE);
    }

    @Test
    @DisplayName("한국 사건(kr.intradayEvents·kr.stopWatch.mode SHADOW — ADR 0031 결정 7): 꺼져 있으면 감시 저장본을 읽지 않음. 켜면 새 감시 저장본의 "
            + "069500 +1.75% → 두 계좌에 사건 행(지금 + 1분·감시 1분봉·출처 EVENT·밤 결정)을 넣음 — 보유의 유효 최고가(금융위 확정 시세)를 읽어도 막히지 않음")
    void krEventsAddAJudgment() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        Decision night = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        tools.jackson.databind.node.ObjectNode payload = PaperFixtures.MAPPER.createObjectNode();
        payload.put("contract", 1).put("market", "KR").put("reference", "069500").put("fetchedAt", "2026-12-02T01:05:20Z");
        tools.jackson.databind.node.ObjectNode index = payload.putObject("tickers").putObject("069500");
        index.put("session", E.toString());
        index.putObject("prevClose").put("raw", 40_000).put("adjusted", 40_000);
        index.putObject("day").putObject("first").put("label", "09:01").put("o", 40_100);
        index.putArray("bars").addObject().put("label", "10:05").put("o", 40_650).put("h", 40_720).put("l", 40_640).put("c", 40_700)
                .put("v", 900);
        KrFixtures.stub(reader, Datasets.SNAP_PAPER_STOPWATCH_KR, KrFixtures.snapshot(Datasets.SNAP_PAPER_STOPWATCH_KR, payload,
                kst("2026-12-02T10:05:20")));
        PaperKrIntradayJob intraday = intradayJob();
        clock.set(kst("2026-12-02T10:05:40"));
        store.dbNow = kst("2026-12-02T10:05:40");
        assertThat(intraday.run().changes()).as("사건 꺼짐(기본)").isEmpty();

        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("intradayEvents", true);
        ((tools.jackson.databind.node.ObjectNode) kr.get("stopWatch")).put("mode", "SHADOW");
        assertThat(intraday.run().changes()).containsEntry(PaperBooks.KR_CLAUDE + " " + E + " #1",
                "PLANNED EVENT 10:06 KST — INDEX_MOVE 069500 UP +1.75%").containsEntry(PaperBooks.KR_CLAUDE2 + " " + E + " #1",
                "PLANNED EVENT 10:06 KST — INDEX_MOVE 069500 UP +1.75%");
        com.macrodash.store.PaperStore.IntradayPlan made = store.intradayPlans(PaperBooks.KR_CLAUDE, E).get(0);
        assertThat(made.origin()).isEqualTo(com.macrodash.store.PaperStore.IntradayPlan.ORIGIN_EVENT);
        assertThat(made.feed()).isEqualTo(ExecutionSection.FEED_MINUTE);
        assertThat(made.sourceDecisionId()).isEqualTo(night.id());
        assertThat(made.trigger().get("events").get(0).get("barKst").asString()).isEqualTo("10:05");
        clock.set(kst("2026-12-02T10:06:30"));
        store.dbNow = kst("2026-12-02T10:06:30");
        assertThat(intraday.run().changes()).as("같은 저장본·같은 사건 — 다시 쓰지 않음").isEmpty();

        // 감시를 ON으로 — 그 계획의 감시 저장본이 오면 부르고, 패킷에 사건(2_request.trigger)·출처·1_basis.stopWatch가 실림.
        ((tools.jackson.databind.node.ObjectNode) kr.get("stopWatch")).put("mode", "ON");
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T10:06:40"), PaperBooks.KR_CLAUDE + " 10:06 1", PaperBooks.KR_CLAUDE2 + " 10:06 1");
        fake.answer(intradayReply("KEEP", null)).answer(intradayReply("KEEP", null));
        clock.set(kst("2026-12-02T10:08:10"));
        store.dbNow = kst("2026-12-02T10:08:10");
        intraday.run();
        assertThat(fake.requests).hasSize(calls + 2);
        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        JsonNode basis = judged.packet().path("1_basis");
        assertThat(basis.path("origin").asString()).isEqualTo("EVENT");
        assertThat(basis.path("stopWatch").path("mode").asString()).isEqualTo("ON");
        assertThat(basis.path("stopWatch").path("rule").asString()).isEqualTo(StopWatch.rule(true));
        assertThat(judged.packet().path("2_request").path("trigger").path("events").get(0).path("ticker").asString()).isEqualTo("069500");
        assertThat(judged.packet().path("2_request").path("trigger").path("rule").asString()).isEqualTo(IntradayScheduler.eventRule(true));
        assertThat(judged.response().path("checkpoint").path("origin").asString()).isEqualTo("EVENT");
    }

    @Test
    @DisplayName("고정본: 한국 자유 시점 판 장중 판단 패킷(kr.stopWatch.mode ON) 글자 — 켠 판 계좌1의 밤 결정(09:10 판단 예약·13:30 매수 대기) 뒤 09:14에 "
            + "조립한 패킷을 바이트로 얼림(지시문의 MARKET 문장·1_basis.stopWatch.rule·1_basis.atMinute), 보낸 글자는 결정 행의 동결본과 같음")
    void goldenKrFreeIntradayPacketWithStopWatch() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON");
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));

        intradayJob().run();

        assertThat(fake.requests).hasSize(calls + 1);
        String sent = fake.requests.get(calls).user();
        com.macrodash.Golden.assertMatches("packet-kr-ft-intraday-stopwatch.json", sent);
        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(judged.packetText()).as("결정 행 동결본 = 보낸 패킷 글자").isEqualTo(sent);
        JsonNode basis = judged.packet().path("1_basis");
        assertThat(basis.path("variant").asString()).isEqualTo(PacketBuilder.VARIANT_FREE);
        assertThat(basis.path("stopWatch").path("rule").asString()).isEqualTo(StopWatch.rule(true));
    }

    @Test
    @DisplayName("장중 값 채우기(ADR 0056) 연결 — 한국 이어받기와 kr.intradayValues를 켜면 장중 판단이 매크로 카드 저장본을 수집 없이 읽어(쓸 카드가 없으면 원/달러 "
            + "미사용) 1_basis.intradayValues·3c_carried의 값 출처를 실음")
    void krIntradayValuesFollowTheSettingsRow() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("continuity", true).put("intradayValues", true);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body()).put(IntradayValues.US_KEY, true);
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));

        intradayJob().run();

        assertThat(fake.requests).hasSize(calls + 1);
        JsonNode packet = PaperFixtures.MAPPER.readTree(fake.requests.get(calls).user());
        assertThat(packet.get("1_basis").get("intradayValues").asInt()).isEqualTo(1);
        JsonNode values = packet.get(Continuity.INTRADAY_CARRIED).get("values");
        assertThat(values.get("intraday").get("cards").get(0).get("used").asBoolean()).as("카드 저장본 없음").isFalse();
        assertThat(values.get("decision").get("names").get(0).asString()).isEqualTo("kospiForeignNet");
        // 장중 판단은 카드 저장본을 수집 요청 없는 읽기(readStored)로만 — 밤 결정 조립의 읽기와 따로.
        org.mockito.Mockito.verify(reader, org.mockito.Mockito.times(1)).readStored(com.macrodash.store.Datasets.SNAP_MACRO_COLLECTED);
    }

    /** 이어받기 판 응답에 인용 칸을 더한 글(ft4) — 자유 시점 판 응답({@link KrClaudeFixtures#decision})에 이어받기 세 칸과 frameRefs, 주문마다 ruleRefs. */
    private static String withFrameRefs(String decision, String frameRefs, String ruleRefs) {
        return decision.replace(",\"watchlist\":", ",\"desiredEquityExposurePct\":20,\"exposurePlan\":null,\"conditions\":[],\"frameRefs\":"
                + frameRefs + ",\"watchlist\":").replace(",\"invalidation\":", ",\"ruleRefs\":" + ruleRefs + ",\"invalidation\":");
    }

    @Test
    @DisplayName("규칙 인용 칸(ADR 0057 — 설정 kr.frameRefs): 켠 한국 정기 결정은 인용 칸이 있는 스키마와 그 절이 붙은 시스템 프롬프트로 부르고, 응답의 번호를 "
            + "결정별 기록으로 남긴다(본문에 없는 번호는 버리고 따로 적음 — 결정은 그대로 저장). 끈 판이 그대로인 것은 FrameRefsTest와 기존 고정본이 지킨다")
    void krFrameRefsAreRequestedAndRecorded() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        FakeFrameGraphStore graphs = new FakeFrameGraphStore();
        claudeService.setFrameGraphStore(graphs);
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("continuity", true);
        JsonNode frame = FrameworkService.interimBody(PaperFixtures.MAPPER);
        String principle = frame.get("principles").get(0).get("id").asString();
        String rule = frame.get("engines").get(0).get("rules").get(0).get("id").asString();

        kr.put("frameRefs", true);
        int off = fake.requests.size();
        fake.answer(withFrameRefs(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[\"" + principle + "\",\"" + rule + "\",\"E9-R9\"]", "[\"" + rule + "\"]"))
                .answer(withFrameRefs(KrClaudeFixtures.decision(8, "관망"), "[]", "[]"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);

        KrClaudeFixtures.Request first = fake.requests.get(off);
        assertThat(first.system()).contains("## 근거로 쓴 원칙·규칙 번호(고정)");
        assertThat(first.schema().toString()).contains(FrameRefs.FIELD).contains(FrameRefs.ORDER_FIELD);
        Decision decided = store.decisions.descendingMap().values().stream()
                .filter(d -> PaperBooks.KR_CLAUDE.equals(d.bookCode())).findFirst().orElseThrow();
        assertThat(decided.status()).isEqualTo("OK");
        assertThat(decided.response().get(FrameRefs.FIELD)).hasSize(3);
        assertThat(graphs.refs(decided.id())).containsExactly(new com.macrodash.store.FrameGraphStore.Ref(principle, "CITED", ""),
                new com.macrodash.store.FrameGraphStore.Ref(rule, "CITED", ""),
                new com.macrodash.store.FrameGraphStore.Ref(rule, "CITED", "005380"));
        JsonNode activation = graphs.decisionActivation(decided.id()).orElseThrow();
        assertThat(activation.get("mode").asString()).isEqualTo("FULL");
        assertThat(activation.get("unknownRefs").get(0).asString()).isEqualTo("E9-R9");
        Decision second = store.decisions.descendingMap().values().stream()
                .filter(d -> PaperBooks.KR_CLAUDE2.equals(d.bookCode())).findFirst().orElseThrow();
        assertThat(graphs.refs(second.id())).as("빈 목록도 기록은 남음(인용 없음)").isEmpty();
        assertThat(graphs.decisionActivation(second.id())).isPresent();

        // 인용 칸은 다음 입력으로 넘어가지 않는다 — 다음 결정의 이어받기 칸·장중 판단의 조건·결정 요약은 응답에서 정해 둔 칸만 골라 싣고,
        // 주문 행의 사유에도 들지 않는다(복기 입력은 주문 행과 응답의 정해 둔 칸으로 만든다).
        String carried = PaperFixtures.MAPPER.valueToTree(List.of(Continuity.carried(decided, Map.of(), List.of()),
                Continuity.intradayCarried(decided, Map.of()), Continuity.intradayDecision(decided))).toString();
        assertThat(carried).contains("005380").doesNotContain(FrameRefs.FIELD).doesNotContain(FrameRefs.ORDER_FIELD);
        assertThat(store.ordersByDecision(decided.id())).isNotEmpty().allSatisfy(order ->
                assertThat(String.valueOf(order.reason())).doesNotContain(FrameRefs.ORDER_FIELD));
    }

    // ------------------------------------------------------------------ 프레임 펼치기(ADR 0057 단계 3 — 설정 kr.frameActivation)
    /** 한 장면의 결과 — 밤 정기 결정 둘(계좌1·계좌2)과 계좌1의 09:10 장중 판단, 그 요청 셋(부른 순서)과 캐시 블록을 나눈 자리. */
    private record FrameRun(List<KrClaudeFixtures.Request> requests, List<Integer> splits, FakeFrameGraphStore graphs, Decision night,
                            Decision night2, Decision intraday, String linked, String scoped, List<Integer> orderCounts) {

        KrClaudeFixtures.Request requestOf(Decision decision) {
            return requests.stream().filter(r -> r.user().equals(decision.packetText())).findFirst().orElseThrow();
        }

        int splitOf(Decision decision) {
            return splits.get(requests.indexOf(requestOf(decision)));
        }

        JsonNode activation(Decision decision) {
            return graphs.decisionActivation(decision.id()).orElseThrow();
        }

        Object rev(Decision decision) {
            return graphs.frames.get(decision.id())[0];
        }
    }

    private static com.macrodash.store.FrameGraphStore.Rev graphRev(int rev, JsonNode body) {
        return new com.macrodash.store.FrameGraphStore.Rev(rev, 1, body, "hash-" + rev, "", 0, "시험", null, null);
    }

    /**
     * 같은 장면을 그 스위치 값으로 처음부터 다시 돌립니다(가짜 저장소·시계·수집본을 새로 만들어 결정 번호와 패킷이 장면마다 같음) — 스위치만 다른 두
     * 장면의 요청을 글자로 견줄 수 있게. 그래프 판 4: 첫 엔진의 둘째 규칙은 ON_TRIGGER(첫 규칙의 반증 링크로 닿음 → LINKED), 셋째 규칙은 결정 호출에만
     * 싣는 CORE(장중 판단에서는 첫 규칙의 전제 링크로 닿아 그루터기).
     */
    private FrameRun frameRun(String mode, String book, java.util.function.BiConsumer<KrClaudeFixtures.FakeAi, FakeFrameGraphStore> prepare) {
        setUp();
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        List<String> rules = FrameGraph.sentences(FrameworkService.interimBody(PaperFixtures.MAPPER)).keySet().stream()
                .filter(id -> !id.startsWith("P")).toList();
        String first = rules.get(0);
        String linked = rules.get(1);
        String scoped = rules.get(2);
        tools.jackson.databind.node.ObjectNode graph = FrameGraph.empty(PaperFixtures.MAPPER, 1);
        tools.jackson.databind.node.ArrayNode nodes = (tools.jackson.databind.node.ArrayNode) graph.get("nodes");
        nodes.add(FrameGraphTest.node(linked, null, "ON_TRIGGER"));
        tools.jackson.databind.node.ObjectNode decisionOnly = FrameGraphTest.node(scoped, null, "CORE");
        decisionOnly.putObject("scope").putArray("markets").add("KR").add("US");
        ((tools.jackson.databind.node.ObjectNode) decisionOnly.get("scope")).putArray("calls").add("DECISION");
        nodes.add(decisionOnly);
        tools.jackson.databind.node.ArrayNode links = (tools.jackson.databind.node.ArrayNode) graph.get("links");
        links.addObject().put("from", first).put("to", linked).put("type", "FALSIFIER").putNull("note");
        links.addObject().put("from", first).put("to", scoped).put("type", "PREMISE").putNull("note");
        FakeFrameGraphStore graphs = new FakeFrameGraphStore();
        graphs.insertIfAbsent(graphRev(4, graph));
        claudeService.setFrameGraphStore(graphs);
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        if (mode != null) {
            kr.put("frameActivation", mode);
        }
        if (book != null) {
            kr.put("frameActivationBook", book);
        }
        prepare.accept(fake, graphs);
        int from = fake.requests.size();
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));
        intradayJob().run();
        assertThat(fake.requests).as("밤 결정 둘 + 장중 판단 하나").hasSize(from + 3);
        Decision night = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        Decision night2 = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        Decision intraday = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        return new FrameRun(List.copyOf(fake.requests.subList(from, from + 3)), List.copyOf(fake.splits.subList(from, from + 3)), graphs,
                night, night2, intraday, linked, scoped, List.of(store.ordersByDecision(night.id()).size(),
                store.ordersByDecision(night2.id()).size(), store.ordersByDecision(intraday.id()).size()));
    }

    private FrameRun frameRun(String mode, String book) {
        return frameRun(mode, book, (fake, graphs) -> {
        });
    }

    private static void assertSameRequests(FrameRun actual, FrameRun expected) {
        assertThat(actual.requests()).as("모델·시스템 프롬프트·패킷·스키마·effort·시간 제한").isEqualTo(expected.requests());
        assertThat(actual.splits()).as("캐시 블록을 나눈 자리").isEqualTo(expected.splits());
        List<Decision> theirs = List.of(expected.night(), expected.night2(), expected.intraday());
        List<Decision> ours = List.of(actual.night(), actual.night2(), actual.intraday());
        for (int i = 0; i < ours.size(); i++) {
            assertThat(ours.get(i).id()).isEqualTo(theirs.get(i).id());
            assertThat(ours.get(i).status()).isEqualTo(theirs.get(i).status());
            assertThat(ours.get(i).packetText()).isEqualTo(theirs.get(i).packetText());
            assertThat(ours.get(i).response()).isEqualTo(theirs.get(i).response());
        }
        assertThat(actual.orderCounts()).as("결정마다 주문 수").isEqualTo(expected.orderCounts()).first().isEqualTo(1);
    }

    @Test
    @DisplayName("프레임 펼치기 OFF·SHADOW: 꺼진 호출은 그래프 저장소를 부르지 않고 기록도 없다. SHADOW는 OFF와 글자까지 같은 요청(시스템 프롬프트·나눈 자리·"
            + "패킷·스키마)을 보내고 '켰다면 무엇을 실었을지'만 남긴다 — 정기 결정 둘과 장중 판단 모두, 보낼 때의 그래프 판과 LINKED 노드, 호출 종류")
    void krFrameActivationShadowSendsTheSameRequestAndOnlyRecords() {
        FrameRun off = frameRun(null, null);
        assertThat(off.graphs().currentReads).as("꺼진 호출은 그래프를 읽지 않음").isZero();
        assertThat(off.graphs().frames).isEmpty();
        assertThat(off.graphs().refs).isEmpty();
        FrameRun explicitOff = frameRun("OFF", PaperBooks.KR_CLAUDE);
        assertThat(explicitOff.graphs().currentReads).as("OFF면 계좌를 골라 두어도 읽지 않음").isZero();
        assertSameRequests(explicitOff, off);

        for (String[] setting : new String[][] {{"SHADOW", null}, {"SHADOW", PaperBooks.KR_CLAUDE}, {"ON", null}, {"ON", "NONE"}}) {
            FrameRun shadow = frameRun(setting[0], setting[1]);
            assertSameRequests(shadow, off);
            assertThat(shadow.graphs().currentReads).as("호출마다 한 번").isEqualTo(3);
            for (Decision decision : List.of(shadow.night(), shadow.night2(), shadow.intraday())) {
                JsonNode activation = shadow.activation(decision);
                assertThat(activation.get("mode").asString()).as(setting[0] + " " + setting[1]).isEqualTo("SHADOW");
                assertThat(shadow.rev(decision)).isEqualTo(4);
                assertThat(shadow.graphs().refs(decision.id())).containsExactly(
                        new com.macrodash.store.FrameGraphStore.Ref(shadow.linked(), "LINKED", ""));
                assertThat(activation.get("renderedHash").asString()).as("'켰다면 보냈을 글'의 해시 — 보낸 글과 다름")
                        .isNotEqualTo(PacketBuilder.sha256(shadow.requestOf(decision).system()));
                assertThat(activation.get("failed")).isNull();
            }
            assertThat(shadow.activation(shadow.night()).get("call").asString()).isEqualTo("DECISION");
            assertThat(shadow.activation(shadow.night()).get("stubs")).isEmpty();
            assertThat(shadow.activation(shadow.intraday()).get("call").asString()).isEqualTo("INTRADAY");
            assertThat(shadow.activation(shadow.intraday()).get("stubs").toString()).isEqualTo("[\"" + shadow.scoped() + "\"]");
            assertThat(shadow.activation(shadow.night()).get("missing")).as("requires를 적은 노드가 없음").isEmpty();
        }
    }

    @Test
    @DisplayName("프레임 펼치기 ON: 지정한 계좌의 호출만 지도 모드의 글로 보내고(펼친 규칙·그루터기 절, 그 절 앞에서 캐시 블록을 나눔) 같은 시장의 다른 계좌는 "
            + "전체 로드 그대로(SHADOW 기록). 패킷·스키마는 OFF와 같고, SHADOW가 적어 둔 해시는 ON이 실제로 보낸 글의 해시와 같다")
    void krFrameActivationOnSendsTheMapOnlyForTheChosenBook() {
        FrameRun off = frameRun(null, null);
        FrameRun shadow = frameRun("SHADOW", null);
        FrameRun on = frameRun("ON", PaperBooks.KR_CLAUDE);

        for (int i = 0; i < 3; i++) {
            assertThat(on.requests().get(i).user()).as("패킷은 그대로").isEqualTo(off.requests().get(i).user());
            assertThat(on.requests().get(i).schema()).as("응답 스키마는 그대로").isEqualTo(off.requests().get(i).schema());
            assertThat(on.requests().get(i).effort()).isEqualTo(off.requests().get(i).effort());
        }
        assertThat(on.requestOf(on.night2())).as("지정하지 않은 계좌2는 전체 로드").isEqualTo(off.requestOf(off.night2()));
        assertThat(on.splitOf(on.night2())).isEqualTo(off.splitOf(off.night2()));
        assertThat(on.activation(on.night2()).get("mode").asString()).isEqualTo("SHADOW");

        String night = on.requestOf(on.night()).system();
        String full = off.requestOf(off.night()).system();
        assertThat(night).isNotEqualTo(full).contains(FrameActivation.EXPANDED_HEADING + "\n- [" + on.linked() + "] ")
                .doesNotContain(FrameActivation.STUB_HEADING);
        assertThat(night.substring(on.splitOf(on.night()))).as("호출마다 달라지는 절 앞에서 나눔").startsWith(FrameActivation.EXPANDED_HEADING);
        assertThat(night).as("꼬리(하드 규칙 ~ 고정 문단)는 전체 로드와 글자까지 같음")
                .endsWith(full.substring(FrameworkService.sharedPrefixLength(full)));
        JsonNode activation = on.activation(on.night());
        assertThat(activation.get("mode").asString()).isEqualTo("MAP");
        assertThat(activation.get("renderedHash").asString()).isEqualTo(PacketBuilder.sha256(night))
                .isEqualTo(shadow.activation(shadow.night()).get("renderedHash").asString());
        assertThat(on.rev(on.night())).isEqualTo(4);
        assertThat(on.graphs().refs(on.night().id())).containsExactly(new com.macrodash.store.FrameGraphStore.Ref(on.linked(), "LINKED", ""));

        String intraday = on.requestOf(on.intraday()).system();
        assertThat(intraday).as("장중 판단은 결정 호출에만 싣는 규칙을 제목 한 줄로").contains(FrameActivation.STUB_HEADING + "\n- [" + on.scoped() + "] 합성 제목 ")
                .contains(FrameActivation.EXPANDED_HEADING + "\n- [" + on.linked() + "] ").contains("## 장중 판단(고정)");
        assertThat(night).as("결정 호출은 그 규칙을 전문으로").contains("\n- [" + on.scoped() + "] ").doesNotContain("합성 제목 " + on.scoped());
        assertThat(on.activation(on.intraday()).get("mode").asString()).isEqualTo("MAP");
        assertThat(on.activation(on.intraday()).get("renderedHash").asString()).isEqualTo(PacketBuilder.sha256(intraday))
                .isEqualTo(shadow.activation(shadow.intraday()).get("renderedHash").asString());
        assertThat(on.night().status()).isEqualTo(off.night().status());
        assertThat(store.ordersByDecision(on.night().id())).hasSize(1);
    }

    @Test
    @DisplayName("프레임 펼치기 — 그래프를 읽지 못하면(예외) 로그만 남기고 전체 로드로 보낸다: 요청은 OFF와 같고 결정·주문은 그대로, 기록은 FULL과 실패 사유. "
            + "기록 저장이 실패해도(저장소가 false) 결정은 남는다")
    void krFrameActivationFailureFallsBackToTheFullText() {
        FrameRun off = frameRun(null, null);
        for (String book : new String[] {null, PaperBooks.KR_CLAUDE}) {
            FrameRun failed = frameRun(book == null ? "SHADOW" : "ON", book, (fake, graphs) -> graphs.failReads = true);
            assertSameRequests(failed, off);
            for (Decision decision : List.of(failed.night(), failed.night2(), failed.intraday())) {
                assertThat(failed.activation(decision).toString())
                        .isEqualTo("{\"mode\":\"FULL\",\"unknownRefs\":[],\"failed\":\"IllegalStateException\"}");
                assertThat(failed.rev(decision)).isNull();
                assertThat(failed.graphs().refs(decision.id())).isEmpty();
            }
        }
        FrameRun unsaved = frameRun("ON", PaperBooks.KR_CLAUDE, (fake, graphs) -> graphs.failCitations = true);
        assertThat(unsaved.night().status()).isEqualTo(off.night().status());
        assertThat(store.ordersByDecision(unsaved.night().id())).hasSize(1);
        assertThat(unsaved.graphs().frames).isEmpty();
        FrameRun noTable = frameRun("ON", PaperBooks.KR_CLAUDE, (fake, graphs) -> graphs.ready = false);
        assertSameRequests(noTable, off);
        assertThat(noTable.graphs().frames).as("표가 없는 DB — 전체 로드로 보내고 적지 않음").isEmpty();
    }

    @Test
    @DisplayName("프레임 펼치기 — 기록하는 그래프 판은 보낼 때 읽은 판: 호출하는 사이 새 판이 저장돼도 그 결정에는 보낼 때의 판과 그 판으로 고른 노드가 남는다")
    void krFrameActivationRecordsTheGraphRevReadWhenSending() {
        FrameRun run = frameRun("SHADOW", null, (fake, graphs) -> fake.duringCall = () ->
                graphs.insertIfAbsent(graphRev(5, FrameGraph.empty(PaperFixtures.MAPPER, 1))));
        Decision firstCalled = run.requests().get(0).user().equals(run.night().packetText()) ? run.night() : run.night2();
        Decision secondCalled = firstCalled == run.night() ? run.night2() : run.night();
        assertThat(run.rev(firstCalled)).isEqualTo(4);
        assertThat(run.graphs().refs(firstCalled.id())).extracting(com.macrodash.store.FrameGraphStore.Ref::nodeId).containsExactly(run.linked());
        assertThat(run.rev(secondCalled)).isEqualTo(5);
        assertThat(run.graphs().refs(secondCalled.id())).as("빈 그래프 판 — 연결로 실을 것이 없음").isEmpty();
    }

    @Test
    @DisplayName("프레임 펼치기 — 같은 글로 다시 보내는 재시도(출발의 API 오류)는 첫 호출이 고른 결과를 그대로 쓴다(그래프를 다시 읽지 않음)")
    void krFrameActivationRetryReusesTheFirstSelection() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("API_ERROR", "overloaded").answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        FakeFrameGraphStore graphs = new FakeFrameGraphStore();
        graphs.insertIfAbsent(graphRev(4, FrameGraph.empty(PaperFixtures.MAPPER, 1)));
        claudeService.setFrameGraphStore(graphs);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr")).put("frameActivation", "ON")
                .put("frameActivationBook", PaperBooks.KR_CLAUDE);
        fake.duringCall = () -> graphs.insertIfAbsent(graphRev(5, FrameGraph.empty(PaperFixtures.MAPPER, 1)));

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);

        assertThat(fake.requests).as("첫 호출 + 재시도").hasSize(2);
        assertThat(fake.requests.get(1)).isEqualTo(fake.requests.get(0));
        assertThat(fake.splits.get(1)).isEqualTo(fake.splits.get(0));
        assertThat(graphs.currentReads).isEqualTo(1);
        Decision start = store.decisions.values().stream().filter(d -> PaperBooks.KR_CLAUDE.equals(d.bookCode())).findFirst().orElseThrow();
        assertThat(graphs.frames.get(start.id())[0]).as("첫 호출이 읽은 판").isEqualTo(4);
        assertThat(graphs.decisionActivation(start.id()).orElseThrow().get("mode").asString()).isEqualTo("MAP");
        // 빈 그래프의 지도 모드 글에는 지도·펼친 규칙·그루터기 절이 없다(전체 로드와 글자까지 같음 — FrameActivationTest가 프로필마다 견줌).
        assertThat(fake.requests.get(0).system()).contains("\n## 엔진\n").doesNotContain(FrameActivation.MAP_HEADING)
                .doesNotContain(FrameActivation.EXPANDED_HEADING).doesNotContain(FrameActivation.STUB_HEADING);
        assertThat(fake.splits.get(0)).isEqualTo(FrameworkService.sharedPrefixLength(fake.requests.get(0).system()));
        assertThat(fake.limits).as("한국 결정도 같은 출력 한도(QA-1057)").containsOnly(ClaudeBookService.DECISION_MAX_TOKENS);
    }

    /** 그 결정을 재실행 대조 도구로 다시 보낸 요청과 캐시 블록 자리 — 결정 행의 패킷 글자·해시, 그 장면의 프레임·설정으로. */
    private Object[] replayed(Decision decision, FrameReplay.Arm arm) {
        KrClaudeFixtures.FakeAi again = new KrClaudeFixtures.FakeAi();
        again.fail("API_ERROR", "대조만");
        FrameworkService.Frame frame = new FrameworkService.Frame(decision.frameworkVersion(), "ACTIVE", "",
                FrameworkService.interimBody(PaperFixtures.MAPPER), "", 0, "", null, null);
        FrameReplay.send(again.ai, PaperFixtures.MAPPER, clock, 240, frame, store.settings.body(), store.settings.version(),
                new FrameReplay.Case(decision.id(), decision.bookCode(), decision.kind(), decision.packetText(), decision.packetHash()), arm);
        return new Object[] {again.requests.get(0), again.splits.get(0)};
    }

    private static void assertSameRequest(Object[] replayed, FrameRun run, Decision decision) {
        KrClaudeFixtures.Request tool = (KrClaudeFixtures.Request) replayed[0];
        KrClaudeFixtures.Request sent = run.requestOf(decision);
        assertThat(tool.model()).isEqualTo(sent.model());
        assertThat(tool.system()).as("시스템 프롬프트 — 글자까지").isEqualTo(sent.system());
        assertThat(tool.user()).as("패킷 — 글자까지").isEqualTo(sent.user());
        assertThat(tool.schema()).as("응답 스키마").isEqualTo(sent.schema());
        assertThat(tool.effort()).isEqualTo(sent.effort());
        assertThat(replayed[1]).as("캐시 블록을 나눈 자리").isEqualTo(run.splitOf(decision));
    }

    @Test
    @DisplayName("재실행 대조 도구(FrameReplay)가 보내는 요청은 운영 경로가 보낸 것과 같다 — 한국 정기 결정(두 계좌)과 장중 판단을, 전체 로드는 스위치를 "
            + "끈 장면과, 지도 모드는 그 계좌를 켠 장면과 견줌(모델·시스템 프롬프트·캐시 블록 자리·패킷·스키마·effort). 도구가 요청을 따로 조립해 어긋나는 것을 막는다")
    void frameReplayToolSendsWhatThePipelineSends() {
        FrameRun off = frameRun(null, null);
        for (Decision decision : List.of(off.night(), off.night2(), off.intraday())) {
            assertSameRequest(replayed(decision, FrameReplay.Arm.FULL), off, decision);
        }

        FrameRun on = frameRun("ON", PaperBooks.KR_CLAUDE);
        FrameReplay.Arm candidate = new FrameReplay.Arm("후보", on.graphs().current().orElseThrow().body());
        assertSameRequest(replayed(on.night(), candidate), on, on.night());
        assertSameRequest(replayed(on.intraday(), candidate), on, on.intraday());
        assertSameRequest(replayed(on.night2(), FrameReplay.Arm.FULL), on, on.night2());
        // 켠 장면의 설정(ON·계좌1)으로도 전체 로드 팔은 끈 장면의 글 — 팔이 스위치를 정한다.
        assertThat(((KrClaudeFixtures.Request) replayed(on.night(), FrameReplay.Arm.FULL)[0]).system())
                .isEqualTo(off.requestOf(off.night()).system());
    }

    @Test
    @DisplayName("규칙 인용 칸: 인용 기록이 실패해도(저장소가 false) 결정과 주문은 그대로 저장된다 — 인용 때문에 결정을 버리지 않음(ADR 0057 결정 5)")
    void krFrameRefsFailureKeepsTheDecision() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        FakeFrameGraphStore graphs = new FakeFrameGraphStore();
        graphs.failCitations = true;
        claudeService.setFrameGraphStore(graphs);
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("continuity", true).put("frameRefs", true);
        fake.answer(withFrameRefs(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")), "[\"P1\"]", "[\"P1\"]"))
                .answer(withFrameRefs(KrClaudeFixtures.decision(8, "관망"), "[]", "[]"));
        sessionData(NEXT, S, everyCodeOn(NEXT));

        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);

        Decision decided = store.decisions.descendingMap().values().stream()
                .filter(d -> PaperBooks.KR_CLAUDE.equals(d.bookCode())).findFirst().orElseThrow();
        assertThat(decided.status()).isEqualTo("OK");
        assertThat(store.ordersByDecision(decided.id())).isNotEmpty();
        assertThat(graphs.refs(decided.id())).isEmpty();
    }

    // ------------------------------------------------------------------ 손절 뒤 다시 들어오는 길(설정 kr.claude2.returnPath)
    /** 이어받기 판 응답 — 자유 시점 판 응답에 이어받기 세 칸을 더함(조건 하나 — 다음 패킷의 10b_carried·3c_carried가 읽는 칸). */
    private static String withContinuity(String decision) {
        return withContinuity(decision, "");
    }

    /** 켠 판(ON)의 한국 계좌2 응답 — 이어받기 판에 이유 칸을 더함. */
    private static String withReturnReason(String decision) {
        return withContinuity(decision, "\"returnReason\":null,");
    }

    private static String withContinuity(String decision, String more) {
        return decision.replace(",\"watchlist\":", ",\"desiredEquityExposurePct\":60,\"exposurePlan\":\"수급을 보고 나눠 늘린다\"," + more + "\"conditions\":"
                + "[{\"metric\":\"kospiForeignNet\",\"op\":\"ABOVE\",\"level\":0,\"then\":\"비중 확대 검토\",\"ticker\":\"\"}],\"watchlist\":");
    }

    /** 한 장면의 결과 — 첫 밤 결정 둘, 한국 계좌2의 다음 날 09:10 장중 판단, 둘째 밤 결정 둘의 요청(부른 순서)과 그 결정들. */
    private record ReturnRun(List<KrClaudeFixtures.Request> requests, Decision first1, Decision first2, Decision intraday, Decision second2,
                             List<Order> orders) {
    }

    /**
     * 같은 장면을 그 스위치 값으로 처음부터 다시 돌립니다 — 한국 계좌2에 스탑 체결 하나(11-30)와 그 앞 거래일의 순자산 줄을 심고, 밤 결정 → 다음 날 장중 판단 →
     * 다음 밤 결정까지. 스위치만 다른 두 장면의 요청을 글자로 견줍니다.
     */
    private ReturnRun returnRun(String mode) {
        return returnRun(mode, false);
    }

    /** {@link #returnRun(String)}를 규칙 인용(ADR 0057 — {@code kr.frameRefs})도 켠 판으로. */
    private ReturnRun returnRun(String mode, boolean frameRefs) {
        java.util.function.UnaryOperator<String> book1 = text -> frameRefs ? withFrameRefs(text, "[]", "[]") : withContinuity(text);
        java.util.function.UnaryOperator<String> book2 = text -> {
            String reply = "ON".equals(mode) ? withReturnReason(text) : withContinuity(text);
            return frameRefs ? reply.replace(",\"watchlist\":", ",\"frameRefs\":[],\"watchlist\":")
                    .replace(",\"invalidation\":", ",\"ruleRefs\":[],\"invalidation\":") : reply;
        };
        setUp();
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("continuity", true);
        if (frameRefs) {
            kr.put("frameRefs", true);
        }
        ((tools.jackson.databind.node.ObjectNode) kr.get("claude2")).put("returnPath", mode);
        ReturnPathTest.nav(store, PaperBooks.KR_CLAUDE2, PREV, 100_000_000);
        ReturnPathTest.stop(store, PaperBooks.KR_CLAUDE2, "000660", S, 7_000_000);
        int from = fake.requests.size();
        fake.answer(book1.apply(KrClaudeFixtures.decision(8, "관망")))
                .answer(book2.apply(withCheckpoints(KrClaudeFixtures.decision(15, null,
                                KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]")));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        Decision first1 = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        Decision first2 = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow();
        List<Order> orders = store.ordersByDecision(first2.id());

        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE2 + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));
        intradayJob().run();
        Decision intraday = store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.INTRADAY_1).orElseThrow();

        // 둘째 밤 — 13:30 주문은 1분봉 없이 기다리면 게이트 ①이 결정을 막으므로(QA-173) 취소해 둡니다. 두 장면이 똑같이 합니다.
        orders.forEach(o -> store.markOrderStatus(o.id(), PaperBooks.ORDER_CANCELLED, "시험: 둘째 밤 준비"));
        store.dbNow = kst("2026-12-02T22:30");
        fake.answer(book1.apply(KrClaudeFixtures.decision(8, "관망"))).answer(book2.apply(KrClaudeFixtures.decision(10, "관망")));
        eNightData();
        assertThat(runAt("2026-12-02T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(fake.requests).as("첫 밤 둘 + 장중 판단 하나 + 둘째 밤 둘").hasSize(from + 5);
        return new ReturnRun(List.copyOf(fake.requests.subList(from, from + 5)), first1, first2, intraday,
                store.decisionFor(PaperBooks.KR_CLAUDE2, E, RuleBookService.SCHEDULED).orElseThrow(), orders);
    }

    private static JsonNode withoutReturnPath(Decision decision) {
        tools.jackson.databind.node.ObjectNode copy = (tools.jackson.databind.node.ObjectNode) decision.response().deepCopy();
        copy.remove(ReturnPath.KEY);
        return copy;
    }

    @Test
    @DisplayName("손절 뒤 다시 들어오는 길 SHADOW — 보내는 글(모델·시스템 프롬프트·패킷·스키마)이 OFF와 바이트까지 같고, 그 결정이 남긴 기록이 다음 날 장중 판단과 "
            + "다음 밤 결정의 입력에도 들지 않는다. 센 값은 계좌2의 정기 결정 기록에만")
    void krReturnPathShadowOnlyRecords() {
        ReturnRun off = returnRun("OFF");
        ReturnRun shadow = returnRun("SHADOW");

        assertThat(shadow.requests()).as("밤 결정 둘·장중 판단·다음 밤 결정 둘").isEqualTo(off.requests());
        assertThat(shadow.requests().toString()).doesNotContain(ReturnPath.KEY).doesNotContain("returnNowPct");
        assertThat(shadow.requests().get(4).user()).as("다음 밤 패킷은 앞 결정을 실제로 이어받은 글").contains("수급을 보고 나눠 늘린다");

        for (Decision d : List.of(off.first1(), off.first2(), off.intraday(), off.second2(), shadow.first1(), shadow.intraday())) {
            assertThat(d.response().has(ReturnPath.KEY)).as(d.bookCode() + " " + d.kind()).isFalse();
        }
        JsonNode counted = shadow.first2().response().get(ReturnPath.KEY);
        assertThat(counted.get("mode").asString()).isEqualTo("SHADOW");
        assertThat(counted.has("failed")).isFalse();
        assertThat(counted.get("asOf").asString()).isEqualTo(NEXT.toString());
        assertThat(counted.get("nextSession").asString()).isEqualTo(E.toString());
        assertThat(counted.get("riskPct").asDouble()).as("현금만 든 계좌").isZero();
        assertThat(counted.get("gapPct").asDouble()).isEqualTo(80);
        assertThat(counted.get("waitingPct").asDouble()).as("7,000,000 ÷ 100,000,000").isEqualTo(7);
        assertThat(counted.get("returnNowPct").asDouble()).isEqualTo(73);
        assertThat(shadow.second2().response().get(ReturnPath.KEY).get("stops").get(0).get("elapsedTradingDays").asInt())
                .as("11-30 스탑에서 12-02까지").isEqualTo(2);

        assertThat(withoutReturnPath(shadow.first2())).as("그 칸을 빼면 응답 기록이 같음").isEqualTo(off.first2().response());
        assertThat(shadow.first2().status()).isEqualTo(off.first2().status()).isEqualTo("OK");
        assertThat(shadow.first2().packetText()).isEqualTo(off.first2().packetText());
        assertThat(shadow.first2().packetHash()).isEqualTo(off.first2().packetHash());
        assertThat(shadow.orders()).isEqualTo(off.orders()).isNotEmpty().allSatisfy(o ->
                assertThat(String.valueOf(o.reason())).doesNotContain(ReturnPath.KEY));
    }

    /** 응답 스키마의 최상위 칸 이름(순서대로). */
    private static List<String> schemaFields(KrClaudeFixtures.Request request) {
        JsonNode schema = PaperFixtures.MAPPER.valueToTree(request.schema());
        return new java.util.ArrayList<>(schema.get("properties").propertyNames());
    }

    @Test
    @DisplayName("손절 뒤 다시 들어오는 길 ON(ADR 0063) — 한국 계좌2의 밤 정기 결정 둘만 바뀐다(패킷 10d_return·고정 문단·이유 칸이 있는 스키마 — 규칙 인용을 끈 판은 "
            + "ft3, 켠 판은 ft4 위의 파일). 계좌1의 결정과 계좌2의 장중 판단은 OFF와 바이트까지 같고, 주문도 같다. 이유 칸은 다음 입력으로 넘어가지 않는다")
    void krReturnPathOnChangesOnlyTheSecondAccountsDecisions() {
        for (boolean refs : new boolean[] {false, true}) {
            ReturnRun off = returnRun("OFF", refs);
            ReturnRun on = returnRun("ON", refs);
            String variant = refs ? "규칙 인용 켬" : "규칙 인용 끔";

            for (int i : new int[] {0, 2, 3}) {
                assertThat(on.requests().get(i)).as(variant + " — 계좌1 첫 밤·계좌2 장중 판단·계좌1 둘째 밤: " + i).isEqualTo(off.requests().get(i));
            }
            for (int i : new int[] {1, 4}) {
                KrClaudeFixtures.Request request = on.requests().get(i);
                KrClaudeFixtures.Request before = off.requests().get(i);
                assertThat(request.system()).contains(ClaudePrompts.RETURN_PATH_SECTION);
                assertThat(request.system().replace(ClaudePrompts.RETURN_PATH_SECTION, "")).as(variant).isEqualTo(before.system());
                JsonNode packet = PaperFixtures.MAPPER.readTree(request.user());
                assertThat(ReturnPath.inPacket(packet)).isTrue();
                assertThat(packet.get(ReturnPath.SECTION).get("basePct").asInt()).isEqualTo(80);
                List<String> fields = schemaFields(request);
                assertThat(fields).contains(ReturnPath.REASON_KEY);
                assertThat(fields.contains(FrameRefs.FIELD)).as(variant).isEqualTo(refs);
                fields.remove(ReturnPath.REASON_KEY);
                assertThat(fields).isEqualTo(schemaFields(before));
            }
            tools.jackson.databind.node.ObjectNode first = (tools.jackson.databind.node.ObjectNode) PaperFixtures.MAPPER.readTree(
                    on.requests().get(1).user());
            first.remove(ReturnPath.SECTION);
            ((tools.jackson.databind.node.ObjectNode) first.get(PacketBuilder.BASIS)).remove(ReturnPath.KEY);
            assertThat(PaperFixtures.MAPPER.writeValueAsString(first)).as("첫 밤 패킷 − 더한 것 = OFF").isEqualTo(off.requests().get(1).user());

            assertThat(on.orders()).as("이유가 비어도 주문은 그대로").isEqualTo(off.orders()).isNotEmpty();
            assertThat(on.first2().status()).isEqualTo("OK");
            assertThat(on.first1().response().has(ReturnPath.KEY)).isFalse();
            assertThat(on.intraday().response().has(ReturnPath.KEY)).isFalse();
            JsonNode recorded = on.first2().response().get(ReturnPath.KEY);
            assertThat(recorded.get("mode").asString()).isEqualTo("ON");
            assertThat(recorded.get("riskAfterPct").asDouble()).as("005380 6%").isEqualTo(6);
            assertThat(recorded.get("remainingPct").asDouble()).as("80 − 6 − 7").isEqualTo(67);
            assertThat(recorded.get("reasonMissing").asBoolean()).isTrue();
            assertThat(on.requests().subList(2, 5).toString()).as("다음 입력에 이유 칸 값이나 기록이 실리지 않음 — 스키마·프롬프트 글자 말고는")
                    .doesNotContain("reasonMissing").doesNotContain("riskAfterPct");
        }
    }

    @Test
    @DisplayName("켠 판에서 되돌릴 몫을 세지 못하면(체결 기록 읽기 장애) — 결정과 주문은 그대로 나가고, 패킷에는 값이 null인 섹션과 고정된 까닭만, 기록에는 실패 이유와 "
            + "주문 뒤 위험 비중만 남는다(남은 몫은 모름)")
    void krReturnPathOnSurvivesACountingFailure() {
        ReturnRun off = returnRun("OFF");
        failReturnPath.set(true);
        ReturnRun broken;
        try {
            broken = returnRun("ON");
        } finally {
            failReturnPath.set(false);
        }

        assertThat(broken.orders()).isEqualTo(off.orders()).isNotEmpty();
        assertThat(broken.first2().status()).isEqualTo("OK");
        assertThat(broken.requests().get(1).system()).contains(ClaudePrompts.RETURN_PATH_SECTION);
        assertThat(broken.requests().get(1).user()).doesNotContain("DB 순간 장애");
        JsonNode section = PaperFixtures.MAPPER.readTree(broken.requests().get(1).user()).get(ReturnPath.SECTION);
        assertThat(section.get("returnNowPct").isNull()).isTrue();
        assertThat(section.get("missing").get("returnNowPct").asString()).isEqualTo(ReturnPath.FAILED_REASON);
        JsonNode record = broken.first2().response().get(ReturnPath.KEY);
        assertThat(new java.util.ArrayList<>(record.propertyNames())).containsExactly("mode", "failed", "riskAfterPct", "remainingPct", "reasonMissing");
        assertThat(record.get("failed").asString()).contains("DB 순간 장애");
        assertThat(record.get("riskAfterPct").asDouble()).isEqualTo(6);
        assertThat(record.get("remainingPct").isNull()).isTrue();
        assertThat(record.get("reasonMissing").isNull()).isTrue();
    }

    @Test
    @DisplayName("되돌릴 몫 계산이 실패해도(체결 기록 읽기 장애) 결정·주문은 OFF와 같게 저장되고, 기록에는 이유만 남는다")
    void krReturnPathFailureKeepsTheDecision() {
        ReturnRun off = returnRun("OFF");
        failReturnPath.set(true);
        ReturnRun broken;
        try {
            broken = returnRun("SHADOW");
        } finally {
            failReturnPath.set(false);
        }

        assertThat(broken.requests()).isEqualTo(off.requests());
        assertThat(broken.orders()).isEqualTo(off.orders()).isNotEmpty();
        assertThat(broken.first2().status()).isEqualTo("OK");
        assertThat(withoutReturnPath(broken.first2())).isEqualTo(off.first2().response());
        JsonNode record = broken.first2().response().get(ReturnPath.KEY);
        assertThat(new java.util.ArrayList<>(record.propertyNames())).containsExactly("mode", "failed");
        assertThat(record.get("failed").asString()).contains("체결 기록 읽기 중 DB 순간 장애");
    }

    /** 한국 장중 판단의 건너뛰기 장면(ADR 0056 결정 B) — 밤 결정 둘은 관망, 걸리지 않는 합성 제목 하나(사건 뉴스 = 빈 목록), 계좌1에 고정 행 하나. */
    private long krSkipScene(boolean skip, JsonNode trigger) {
        tools.jackson.databind.node.ObjectNode headline = PaperFixtures.MAPPER.createObjectNode();
        Instant known = kst("2026-12-02T09:30");
        headline.put("entity", "n-quiet").put("title", "날씨가 맑음").put("link", "https://example.test/n-quiet").put("source", "연합뉴스")
                .put("feed", "yna_market").put("publishedAt", known.toString()).put("publishedDate", "2026-12-02")
                .put("timePrecision", "second").put("knownAt", known.toString()).put("fetchedAt", kst("2026-12-02T09:35").toString())
                .put("obsDate", "2026-12-02");
        headline.putArray("feeds").add("yna_market");
        when(repository.readObservationsBetween(eq(com.macrodash.store.Datasets.OBS_KR_NEWS_HEADLINE), any(LocalDate.class),
                org.mockito.ArgumentMatchers.isNull())).thenAnswer(invocation -> new java.util.ArrayList<>(List.of(headline.deepCopy())));
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr");
        kr.put("continuity", true).put("intradayValues", true).put("intradaySkipUnchanged", skip);
        long night = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.SCHEDULED).orElseThrow().id();
        store.intradayPlans.clear();
        com.macrodash.store.PaperStore.IntradayPlan fixed = IntradayScheduler.fixedRow(PaperBooks.KR_CLAUDE, LocalDate.of(2026, 12, 2), 1,
                new IntradayScheduler.Fixed(java.time.LocalTime.of(10, 0), 0), true, night);
        store.upsertPlannedIntradayPlan(new com.macrodash.store.PaperStore.IntradayPlan(fixed.bookCode(), fixed.sessionDate(), fixed.slot(), fixed.atLocal(), fixed.feed(),
                fixed.watch(), fixed.question(), fixed.variant(), fixed.manual(), fixed.sourceDecisionId(), null, null, fixed.status(), null,
                null, null, null, null, fixed.origin(), trigger));
        watchKrPlans(kst("2026-12-02T10:00:40"), PaperBooks.KR_CLAUDE + " 10:00 1");
        clock.set(kst("2026-12-02T10:04"));
        store.dbNow = kst("2026-12-02T10:04");
        return night;
    }

    @Test
    @DisplayName("달라진 것이 없으면 부르지 않기(ADR 0056 결정 B) — 한국 작업: 건너뛰기를 끈 판은 부르고 판정만 기록, 켠 판은 조용한 고정 행을 SKIPPED·NO_CHANGE"
            + "(호출 없음), 사건이 붙은 고정 행은 판정하지 않고 부름")
    void krSkipsAQuietFixedRow() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();

        krSkipScene(false, null);
        fake.answer(intradayReply("KEEP", null));
        PaperIntradayJob.Outcome off = intradayJob().run();
        assertThat(fake.requests).hasSize(calls + 1);
        assertThat(off.changes().values()).anyMatch(v -> v.contains("건너뛰기 판정 건너뛸 수 있음"));

        store.decisions.values().removeIf(d -> d.kind().startsWith("INTRADAY_"));
        krSkipScene(true, null);
        PaperIntradayJob.Outcome on = intradayJob().run();
        assertThat(fake.requests).as("부르지 않음").hasSize(calls + 1);
        com.macrodash.store.PaperStore.IntradayPlan skipped = store.intradayPlans(PaperBooks.KR_CLAUDE, LocalDate.of(2026, 12, 2)).get(0);
        assertThat(skipped.status()).isEqualTo(PaperBooks.CHECKPOINT_SKIPPED);
        assertThat(skipped.reason()).startsWith(IntradaySkip.REASON);
        assertThat(on.changes().values()).anyMatch(v -> v.contains(IntradaySkip.REASON));

        krSkipScene(true, PaperFixtures.MAPPER.readTree("{\"events\":[{\"type\":\"INDEX_MOVE\",\"ticker\":\"069500\"}]}"));
        fake.answer(intradayReply("KEEP", null));
        PaperIntradayJob.Outcome evented = intradayJob().run();
        assertThat(fake.requests).hasSize(calls + 2);
        assertThat(evented.changes().values()).noneMatch(v -> v.contains("건너뛰기 판정"));
    }

    @Test
    @DisplayName("고정본: 한국 자유 시점 판 장중 판단 패킷(감시 ON·장중 기록 kr.stopWatch.fill ON — ADR 0045) — 같은 장면에서 바뀐 것은 스탑 문장의 반영 시점 구절"
            + "(12_hardRules·1_basis.stopWatch.rule)과 4_portfolio.ledger.note뿐(되돌리면 packet-kr-ft-intraday-stopwatch.json과 바이트까지 같음)")
    void goldenKrFreeIntradayPacketWithStopFill() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON").put("fill", "ON");
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));

        intradayJob().run();

        String sent = fake.requests.get(calls).user();
        com.macrodash.Golden.assertMatches("packet-kr-ft-intraday-stopwatch-fill.json", sent);
        assertThat(sent.split(java.util.regex.Pattern.quote(StopWatch.KR_FILL_PHRASE), -1)).as("스탑 구절 두 번").hasSize(3);
        assertThat(sent.split(java.util.regex.Pattern.quote(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL), -1)).as("장부 글 한 번").hasSize(2);
        String off = new String(com.macrodash.Golden.resourceBytes("paper/golden/packet-kr-ft-intraday-stopwatch.json"),
                java.nio.charset.StandardCharsets.UTF_8).stripTrailing();   // 고정본 파일 끝 줄바꿈
        assertThat(sent.replace(StopWatch.KR_FILL_PHRASE, StopWatch.KR_NIGHT_PHRASE)
                .replace(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL, KrCheckpointPacket.LEDGER_NOTE)).isEqualTo(off);
    }

    @Test
    @DisplayName("QA-791: 그 세션에 장중 기록 판(ON)이 감시 스탑 매도를 장부에 적은 뒤 같은 세션에 kr.stopWatch.fill을 OFF로 바꾸면, 장중 판단 패킷의 장부 글"
            + "(4_portfolio.ledger.note)은 자료로 골라 장중 기록 판 글이고 스탑 문장(1_basis.stopWatch.rule)은 설정대로 밤 판 — 장부 글만 되돌리면 "
            + "packet-kr-ft-intraday-stopwatch.json과 바이트까지 같음")
    void ledgerNoteFollowsTheIntradayRecordAfterSwitchingOff() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON").put("fill", "OFF");
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        // 그 세션(E) 아침에 장중 기록 판이 계좌1의 감시 스탑 매도를 적고 OFF로 바꾼 장면 — 이 시험은 장부 글 고르기만 보므로 주문·체결 행만 넣음(보유·현금은 그대로).
        tools.jackson.databind.node.ObjectNode reason = PaperFixtures.MAPPER.createObjectNode().put("stopMode", PaperStopWatchJob.STOP_MODE);
        reason.putObject(KrIntradayFill.FIELD).put(KrIntradayFill.MODE, "ON").put(KrIntradayFill.OUTCOME, KrIntradayFill.RECORD);
        long stop = store.insertOrder(new Order(0, PaperBooks.KR_CLAUDE, null, "000660", PaperBooks.SELL, null, null, null, PaperBooks.MARKET,
                PaperBooks.SOURCE_STOP, PaperBooks.ORDER_PENDING, null, reason, NEXT, kst("2026-12-02T09:00:40"), E, null));
        store.insertFill(new com.macrodash.store.PaperStore.Fill(0, stop, PaperBooks.KR_CLAUDE, "000660", PaperBooks.SELL, 1, 200_000, 200_000, 0,
                200_000, kst("2026-12-02T09:13:20"), E, KrTimedLadder.SOURCE_AT, false, kst("2026-12-02T09:13:21"), java.math.BigDecimal.ZERO,
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO));
        store.markOrderFilled(stop, kst("2026-12-02T09:13:20"));
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));

        intradayJob().run();

        String sent = fake.requests.get(calls).user();
        Decision judged = store.decisionFor(PaperBooks.KR_CLAUDE, NEXT, RuleBookService.INTRADAY_1).orElseThrow();
        assertThat(judged.packet().path("4_portfolio").path("ledger").path("note").asString()).as("장부에 장중 기록 스탑이 있음 — 자료로 고름")
                .isEqualTo(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL);
        assertThat(judged.packet().path("1_basis").path("stopWatch").path("rule").asString()).as("스탑 문장은 설정(OFF)대로 밤 판")
                .isEqualTo(StopWatch.rule(true));
        String off = new String(com.macrodash.Golden.resourceBytes("paper/golden/packet-kr-ft-intraday-stopwatch.json"),
                java.nio.charset.StandardCharsets.UTF_8).stripTrailing();   // 고정본 파일 끝 줄바꿈
        assertThat(sent.replace(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL, KrCheckpointPacket.LEDGER_NOTE)).isEqualTo(off);
    }

    @Test
    @DisplayName("ADR 0045 대조 판: 한국 자유 시점 판 장중 판단 패킷(감시 ON·기록 kr.stopWatch.fill SHADOW) — 같은 장면의 고정본 packet-kr-ft-intraday-stopwatch.json과 "
            + "바이트까지 같음(SHADOW는 AI 입력을 바꾸지 않음)")
    void shadowKeepsTheKrFreeIntradayPacketBytes() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        startWithFreeTiming(fake);
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON").put("fill", "SHADOW");
        fake.answer(withCheckpoints(KrClaudeFixtures.decision(15, null,
                        KrClaudeFixtures.freeOrder("005380", "BUY", 6.0, null, PaperBooks.AT_MINUTE, "13:30")),
                        "[{\"at\":\"09:10\",\"watch\":[\"005930\"],\"question\":\"시가 갭이 유지되나\"}]"))
                .answer(KrClaudeFixtures.decision(8, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.DECIDED);
        int calls = fake.requests.size();
        watchKrPlans(kst("2026-12-02T09:10:40"), PaperBooks.KR_CLAUDE + " 09:10 1");
        clock.set(kst("2026-12-02T09:14"));
        store.dbNow = kst("2026-12-02T09:14");
        fake.answer(intradayReply("KEEP", null));

        intradayJob().run();

        com.macrodash.Golden.assertMatches("packet-kr-ft-intraday-stopwatch.json", fake.requests.get(calls).user());
    }

    @Test
    @DisplayName("ADR 0045 끈 판 장중 확인 패킷(계좌2 끈 판): 장중 확인 때 설정이 감시 ON·기록 SHADOW면 고정본 packet-kr-claude2-checkpoint.json과 바이트까지 같고, "
            + "기록 ON이면 장부 글(4_portfolio.ledger.note)만 장중 기록 판 글(되돌리면 같은 고정본) — 12_hardRules는 밤 결정 패킷에서 복사되므로 이 시험은 장중 확인이 "
            + "읽는 설정만 바꿈")
    void krClaude2CheckpointPacketWithStopFill() {
        assertThat(claude2CheckpointPacket("SHADOW")).as("SHADOW — 바이트 그대로").isEqualTo(goldenText("packet-kr-claude2-checkpoint.json"));
        setUp();
        String on = claude2CheckpointPacket("ON");
        assertThat(on.split(java.util.regex.Pattern.quote(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL), -1)).as("장부 글 한 번").hasSize(2);
        assertThat(on).doesNotContain(StopWatch.KR_FILL_PHRASE);
        assertThat(on.replace(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL, KrCheckpointPacket.LEDGER_NOTE))
                .isEqualTo(goldenText("packet-kr-claude2-checkpoint.json"));
    }

    @Test
    @DisplayName("ADR 0045·QA-791 끈 판 장중 확인 쪽: 그 세션에 장중 기록 판(ON)이 계좌2의 감시 스탑 매도를 장부에 적은 뒤 같은 세션에 kr.stopWatch.fill을 "
            + "OFF로 바꿔도 끈 판 장중 확인 패킷의 장부 글은 자료로 골라 장중 기록 판 글 — 장부 글만 되돌리면 packet-kr-claude2-checkpoint.json과 바이트까지 같음")
    void krClaude2CheckpointLedgerNoteFollowsTheIntradayRecordAfterSwitchingOff() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON").put("fill", "OFF");
        // 그 세션(E) 아침에 장중 기록 판이 계좌2의 감시 스탑 매도를 적고 OFF로 바꾼 장면 — 이 시험은 장부 글 고르기만 보므로 주문·체결 행만 넣음(보유·현금은 그대로).
        tools.jackson.databind.node.ObjectNode reason = PaperFixtures.MAPPER.createObjectNode().put("stopMode", PaperStopWatchJob.STOP_MODE);
        reason.putObject(KrIntradayFill.FIELD).put(KrIntradayFill.MODE, "ON").put(KrIntradayFill.OUTCOME, KrIntradayFill.RECORD);
        long stop = store.insertOrder(new Order(0, PaperBooks.KR_CLAUDE2, null, "000660", PaperBooks.SELL, null, null, null, PaperBooks.MARKET,
                PaperBooks.SOURCE_STOP, PaperBooks.ORDER_PENDING, null, reason, NEXT, kst("2026-12-02T09:00:40"), E, null));
        store.insertFill(new com.macrodash.store.PaperStore.Fill(0, stop, PaperBooks.KR_CLAUDE2, "000660", PaperBooks.SELL, 1, 200_000, 200_000, 0,
                200_000, kst("2026-12-02T09:13:20"), E, KrTimedLadder.SOURCE_AT, false, kst("2026-12-02T09:13:21"), java.math.BigDecimal.ZERO,
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO));
        store.markOrderFilled(stop, kst("2026-12-02T09:13:20"));
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer(KEEP);
        clock.set(kst("2026-12-02T11:04"));

        assertThat(checkpoint.run().changes()).containsKey(E.toString());

        String sent = fake.requests.get(calls).user();
        assertThat(sent.split(java.util.regex.Pattern.quote(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL), -1)).as("장부에 장중 기록 스탑이 있음 — 자료로 고름")
                .hasSize(2);
        assertThat(sent).as("스탑 문장은 설정(OFF)대로 밤 판").doesNotContain(StopWatch.KR_FILL_PHRASE);
        assertThat(sent.replace(KrCheckpointPacket.LEDGER_NOTE_INTRADAY_FILL, KrCheckpointPacket.LEDGER_NOTE))
                .isEqualTo(goldenText("packet-kr-claude2-checkpoint.json"));
    }

    /** {@link #goldenKrClaude2CheckpointPacket}의 장면을 장중 확인 때 감시 ON·기록 {@code fill}로 돌려 보낸 패킷 글자. */
    private String claude2CheckpointPacket(String fill) {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().get("kr").get("stopWatch")).put("mode", "ON").put("fill", fill);
        PaperKrCheckpointJob checkpoint = checkpointJob();
        int calls = fake.requests.size();
        watchKr(kst("2026-12-02T11:00:40"));
        fake.answer(KEEP);
        clock.set(kst("2026-12-02T11:04"));
        assertThat(checkpoint.run().changes()).containsKey(E.toString());
        return fake.requests.get(calls).user();
    }

    private static String goldenText(String name) {
        return new String(com.macrodash.Golden.resourceBytes("paper/golden/" + name), java.nio.charset.StandardCharsets.UTF_8).stripTrailing();
    }

    @Test
    @DisplayName("ADR 0044: 한국 자유 시점 판 장중 판단 패킷(감시 ON) 고정본에서 바뀐 것은 지시문의 MARKET 문장과 스탑 문장의 체결 시점 구절(12_hardRules·"
            + "1_basis.stopWatch.rule)뿐 — 되돌리면 ADR 0044 전 고정본(같은 시험이 지금 글로 처음 만든 것)과 바이트까지 같다")
    void onlyTheMarketAndStopSentencesChangedInTheKrIntradayPacket() {
        String now = new String(com.macrodash.Golden.resourceBytes("paper/golden/packet-kr-ft-intraday-stopwatch.json"),
                java.nio.charset.StandardCharsets.UTF_8);
        String market = "MARKET은 응답 뒤 주문을 만든 다음 처음 시작하는 분(1분 안)의 1분봉 시가(그 분이 마감 10분 전 이후면 거절)";
        String stop = "감지 뒤 처음 시작하는 분(1분 안)의 1분봉 시가로 전량 매도한다";
        assertThat(now.split(java.util.regex.Pattern.quote(market), -1)).as("MARKET 문장 한 번").hasSize(2);
        assertThat(now.split(java.util.regex.Pattern.quote(stop), -1)).as("스탑 구절 두 번").hasSize(3);
        assertThat(now).doesNotContain("생성 + 60초가 지난 첫 분").doesNotContain("감지 + 60초 뒤 첫 분");
        String before = now.replace(market, "MARKET은 응답 뒤 생성 + 60초가 지난 첫 분의 1분봉 시가(그 분이 마감 10분 전 이후면 거절)")
                .replace(stop, "감지 + 60초 뒤 첫 분의 1분봉 시가로 전량 매도한다");
        assertThat(com.macrodash.Golden.sha256(before)).isEqualTo("63be40bad10447b1a78158be42e186411ab7e5a9ed253ffb158cf631e4d2b5ef");
    }

    /** 확인 세션 E(12-02)를 설정 임시휴장으로 — 12-01 밤 결정의 장중 확인 세션이 12-03이 됨. 그 세션(12-03)을 돌려줍니다. 밤 실행·dbNow를 옮기기 전에 부름. */
    private LocalDate closeE() {
        tools.jackson.databind.node.ObjectNode body = (tools.jackson.databind.node.ObjectNode) store.settings.body().deepCopy();
        tools.jackson.databind.node.ObjectNode kr = (tools.jackson.databind.node.ObjectNode) body.path("kr");
        tools.jackson.databind.node.ObjectNode calendar = kr.has("calendar")
                ? (tools.jackson.databind.node.ObjectNode) kr.get("calendar") : kr.putObject("calendar");
        calendar.putArray("extraClosures").add(E.toString());
        store.saveSettings(body, List.of("kr.calendar.extraClosures"));
        return LocalDate.of(2026, 12, 3);
    }

    @Test
    @DisplayName("QA-192: 한국 결정의 장부·자료 게이트 오류(규칙 계좌 입력 읽기 고장)는 그 세션 결정을 낼 차례인 계좌2 오류 횟수에도 셈 — 세 번이면 GAVE_UP")
    void qa192LedgerAndGateErrorsCountForAccount2() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(8, null, KrClaudeFixtures.order("005930", "BUY", 8.0, null)));
        realClaude(fake);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        store.books.put(PaperBooks.KR_CLAUDE2, new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL,
                100_000_000, S, PaperBooks.ACTIVE, null, Book.MARKET_KR, Book.CURRENCY_KRW));
        com.macrodash.store.PaperStore.BookState first = store.states.get(PaperBooks.KR_CLAUDE);
        store.states.put(PaperBooks.KR_CLAUDE2, new com.macrodash.store.PaperStore.BookState(PaperBooks.KR_CLAUDE2, 100_000_000,
                100_000_000, 0, 0, first.lastObservedAt(), first.lastProcessedCollectedAt(), S, null));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        doThrow(new IllegalStateException("수급 읽기 고장")).when(repository)
                .readObservationSeries(eq(Datasets.OBS_KR_PAPER_FLOW), anyCollection(), any(LocalDate.class));

        for (String at : List.of("2026-12-01T22:30", "2026-12-01T22:40", "2026-12-01T22:50")) {
            assertThat(runAt(at).outcome()).as(at).isEqualTo(PaperDecisionJob.ERROR);
        }
        JsonNode attempts = krRuns().getLast().detail().path("attempts");
        assertThat(runAt("2026-12-01T23:00").outcome()).isEqualTo(PaperDecisionJob.GAVE_UP);
        assertThat(attempts.path(PaperBooks.KR_CLAUDE2).asInt()).as("계좌2 횟수").isEqualTo(PaperDecisionJob.MAX_ATTEMPTS);
        assertThat(fake.requests).as("출발 한 번 — 오류 동안 Claude를 부르지 않음").hasSize(1);
    }

    /** E(12-02) 밤 자료 — 관측치(모든 종목 E 봉)·금융위(12-01)·U 여덟 종목의 E 수급(20:21 판, 21:18에 받음). 1분봉(paper.kr.timed)은 넣지 않음. */
    private void eNightData() {
        sessionData(E, NEXT, everyCodeOn(E));
        for (String code : List.of("005930", "000660", "373220", "207940", "005380", "068270", "105560", "000270")) {
            rulesData.flow(code, E, 1_000L, 1_000L, E + "T20:21:26.000+09:00", kst(E + "T21:18"));
        }
    }

    @Test
    @DisplayName("QA-173: 한국 계좌2의 매시·종가·장중 시장가 대기 주문이 목표 세션 E의 1분봉을 기다리는 밤(paper.kr.timed 칸이 아직 없음 — 실패·예산 소진 등)에는 "
            + "게이트 ①이 그 계좌 결정을 막음 — 그 밤 결정이 '다음 결정이 대신함'으로 취소하지 않고 주문은 대기 그대로(다음 관측치에 E 봉으로 풂, 명세 §3·§4)")
    void qa173TimedOrdersWaitingForMinuteBarsHoldGateOne() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake,
                KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000),
                KrClaudeFixtures.claude2Order("000660", "BUY", 5.0, null, PaperBooks.NEXT_CLOSE));
        // 장중 확인 REPLACE가 E 장중에 낸 장중 시장가(기준일 = 밤 결정의 d) — 모양만(확인 작업은 krCheckpointReplace가 봄)
        long market = store.insertOrder(new Order(0, PaperBooks.KR_CLAUDE2, null, "373220", PaperBooks.BUY, null, 5.0, null,
                PaperBooks.MARKET, PacketBuilder.SOURCE_CLAUDE, PaperBooks.ORDER_PENDING, null, null, NEXT, kst("2026-12-02T10:31"),
                LocalDate.of(2026, 12, 4), null));
        List<Long> timed = store.ordersOf(PaperBooks.KR_CLAUDE2).stream().filter(o -> !PaperBooks.NEXT_OPEN.equals(o.timing()))
                .map(Order::id).toList();
        assertThat(timed).hasSize(3).contains(market);

        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(10, "관망"));
        eNightData();
        runAt("2026-12-02T22:30");

        assertThat(store.decisionFor(PaperBooks.KR_CLAUDE, E, RuleBookService.SCHEDULED)).as("계좌1은 따로 결정").isPresent();
        assertThat(store.decisionFor(PaperBooks.KR_CLAUDE2, E, RuleBookService.SCHEDULED)).as("계좌2는 ①에서 기다림").isEmpty();
        assertThat(timed).allSatisfy(id -> assertThat(store.orders.get(id).status()).as("주문 " + id + " — 취소하지 않음")
                .isEqualTo(PaperBooks.ORDER_PENDING));
        JsonNode detail = krRuns().getLast().detail();
        assertThat(detail.path(PaperBooks.KR_CLAUDE2).asString())
                .contains("① kr_claude2 — 기준일 < " + E + "인 대기 주문 3건");
    }

    @Test
    @DisplayName("QA-173: 장부가 1분봉 사다리로 '체결하지 않음(만료까지)'이라 본 시각 지정 주문(E 1분봉 OK인데 10:00 뒤 정규장 거래 없음)은 그 주문 하나에 "
            + "그날 표시를 남겨 게이트 ①이 기다리지 않음 — 만료(기준일 + 3거래일)까지 계좌2 결정이 막히지 않음")
    void qa173UnfillableTimedOrderDoesNotHoldGateOne() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        Order ten = store.ordersOf(PaperBooks.KR_CLAUDE2).stream().filter(o -> PaperBooks.AT_1000.equals(o.timing())).findFirst()
                .orElseThrow();
        tools.jackson.databind.node.ObjectNode payload = PaperFixtures.MAPPER.createObjectNode().put("contract", 1);
        tools.jackson.databind.node.ObjectNode entry = payload.putObject("sessions").putObject(E.toString()).putObject("005930")
                .put("status", "OK").put("fetchedAt", "2026-12-02T06:41:00+00:00");
        entry.putObject("windows").putArray("10:00");
        entry.putObject("firstAfter").putNull("10:00");
        entry.putObject("closes");
        KrFixtures.stub(reader, Datasets.SNAP_KR_PAPER_TIMED, KrFixtures.snapshot(Datasets.SNAP_KR_PAPER_TIMED, payload,
                kst("2026-12-02T15:41")));

        fake.answer(KrClaudeFixtures.decision(8, "관망")).answer(KrClaudeFixtures.decision(10, "관망"));
        eNightData();
        runAt("2026-12-02T22:30");

        Decision second = store.decisionFor(PaperBooks.KR_CLAUDE2, E, RuleBookService.SCHEDULED).orElseThrow();
        JsonNode first = second.response().path("gates").get(0);
        assertThat(first.path("status").asString()).isEqualTo("PASS");
        assertThat(first.path("note").asString()).startsWith("kr_claude2").contains("#" + ten.id() + " BUY 005930")
                .contains("장부가 이번 관측치로는 보류").contains("10:00 뒤 정규장 거래 없음").contains("체결하지 않음(만료까지)")
                .contains("기다리지 않음");
    }

    @Test
    @DisplayName("한국 장중 확인(2b) — 감시 저장본이 창 끝(T + 20분)까지 없으면 부르지 않고 EXPIRED NO_WATCH_SNAPSHOT, 스위치 kr.claude2.checkpoints를 끄면 창 끝에 SKIPPED CHECKPOINTS_OFF")
    void krCheckpointMissedOrOff() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        krClaude2NightWithCheckpoint(fake, KrClaudeFixtures.claude2Order("005930", "BUY", 8.0, null, PaperBooks.AT_1000));
        int calls = fake.requests.size();
        PaperKrCheckpointJob checkpoint = checkpointJob();
        clock.set(kst("2026-12-02T11:05"));
        checkpoint.run();
        clock.set(kst("2026-12-02T11:21"));
        checkpoint.run();
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, E).orElseThrow().reason()).startsWith("NO_WATCH_SNAPSHOT");
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, E).orElseThrow().status()).isEqualTo(PaperBooks.CHECKPOINT_EXPIRED);

        // 다음 세션 계획을 손으로 하나 더 두고 스위치를 끔 — 창 안에서는 그대로, 창 끝에 SKIPPED.
        LocalDate next = LocalDate.of(2026, 12, 3);
        store.upsertPlannedCheckpoint(new com.macrodash.store.PaperStore.Checkpoint(PaperBooks.KR_CLAUDE2, next,
                java.time.LocalTime.of(13, 0), ExecutionSection.FEED_MINUTE, List.of("005930"), "q",
                store.decisionFor(PaperBooks.KR_CLAUDE2, NEXT, RuleBookService.SCHEDULED).orElseThrow().id(), null,
                PaperBooks.CHECKPOINT_PLANNED, null, null, null, null, null));
        ((tools.jackson.databind.node.ObjectNode) store.settings.body().path("kr").path("claude2")).put("checkpoints", false);
        clock.set(kst("2026-12-03T13:05"));
        checkpoint.run();
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, next).orElseThrow().status()).isEqualTo(PaperBooks.CHECKPOINT_PLANNED);
        clock.set(kst("2026-12-03T13:21"));
        checkpoint.run();
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, next).orElseThrow().status()).isEqualTo(PaperBooks.CHECKPOINT_SKIPPED);
        assertThat(store.checkpoint(PaperBooks.KR_CLAUDE2, next).orElseThrow().reason()).isEqualTo(PaperKrCheckpointJob.CHECKPOINTS_OFF);
        assertThat(fake.requests).hasSize(calls);
    }

    @Test
    @DisplayName("K28(E2b) — 출발 패킷은 읽은 순간(S 22:30) 뒤에 수집된 저장본을 쓰지 않음: 22:31에 수집된 매크로 카드·선물 일봉은 빠지고 사유가 남음(결정 시각 전 S 밤 판만 — §5 출발)")
    void claudeStartPacketLeavesOutSnapshotsAfterTheReadInstant() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        macroCards(S, kst("2026-11-30T22:31"));
        tools.jackson.databind.node.ObjectNode futures = PaperFixtures.MAPPER.createObjectNode();
        futures.putArray("rows").addObject().put("date", S.toString()).put("contractName", "코스피200 F 202612 (주간)")
                .put("futuresClose", 560.0);
        KrFixtures.stub(reader, Datasets.SNAP_KRX_FUTURES, KrFixtures.snapshot(Datasets.SNAP_KRX_FUTURES, futures,
                kst("2026-11-30T22:31")));

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);

        Decision claude = krDecisions().get(1);
        assertThat(claude.bookCode()).isEqualTo("kr_claude");
        assertThat(claude.status()).as("통과 주문 없음 — 현금만 든 채 출발").isEqualTo(ClaudeBookService.STATUS_NO_TRADE);
        assertThat(claude.packet().path("1_basis").path("markets").path("missing").asString()).contains("읽은 순간 뒤에 수집됨");
        assertThat(claude.packet().path("1_basis").path("markets").has("cards")).isFalse();
        assertThat(claude.packet().path("1_basis").path("futures").path("daily").path("missing").asString())
                .startsWith(KrPacketBuilder.LATE_SNAPSHOT);
        assertThat(store.books.get("kr_claude").status()).isEqualTo(PaperBooks.ACTIVE);
    }

    @Test
    @DisplayName("K28(E2b) — Claude 출발이 하루 상한(정기 작업 몫까지 30회)에 막히면 부르지 않고 네 계좌 모두 출발하지 않음(쓰기 없음) → 미룸 한 번, 다음 KR 거래일 22:30에 네 계좌가 함께 출발(바뀐 출발일 = 결정 행 기준 거래일, postponed)")
    void claudeCapPostponesAllFourBooks() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        realClaude(fake);
        store.apiUsage.put(S, new com.macrodash.store.PaperStore.ApiUsage(S, 30, 0, 0, 0, 0));

        PaperDecisionJob.Result capped = runAt("2026-11-30T22:30");

        assertThat(capped.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(capped.message()).contains("kr_claude").contains("일일 호출 상한(30회").contains("2026-12-01");
        assertThat(fake.requests).isEmpty();
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(store.navSeries("kr_bench_k200")).isEmpty();
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("reason").asString()).contains("출발 계획 실패").contains("kr_claude")
                    .contains("일일 호출 상한");
            assertThat(run.detail().path("postponedTo").asString()).isEqualTo("2026-12-01");
        });
        assertThat(runAt("2026-11-30T22:40").outcome()).as("그 세션은 다시 계획하지 않음").isEqualTo(PaperDecisionJob.START_POSTPONED);

        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result started = runAt("2026-12-01T22:30");

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(krDecisions()).allSatisfy(d -> {
            assertThat(d.asOfTradingDate()).isEqualTo(NEXT);
            assertThat(d.response().path("postponed").asBoolean()).isTrue();
            assertThat(d.response().path("configuredStartDate").asString()).isEqualTo("2026-11-30");
        });
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(NEXT);
        assertThat(store.apiUsage(NEXT).map(com.macrodash.store.PaperStore.ApiUsage::calls)).contains(1);
    }

    @Test
    @DisplayName("K28(E2b) — Claude 출발 API 오류는 같은 계획 안에서 한 번 더 부르고(재시도 1회), 그래도 실패면 네 계좌 모두 미룸(사유에 재시도 1회 뒤) — 같은 창에서 재기동해도 다시 계획하지 않고(Claude를 다시 부르지 않음, 미룸 기록 한 번), 거절(refusal)은 다시 부르지 않음")
    void claudeErrorAfterOneRetryPostponesAndIsNotReplanned() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("API_ERROR", "overloaded").fail("API_ERROR", "overloaded again");
        realClaude(fake);

        PaperDecisionJob.Result failed = runAt("2026-11-30T22:30");

        assertThat(failed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("첫 호출 + 재시도 1회").hasSize(2);
        assertThat(failed.message()).contains("Claude 출발 호출 실패(API 오류, 재시도 1회 뒤)").contains("overloaded again");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).as("과금됐을 수 있는 호출 둘").contains(2);

        realClaude(fake);   // 같은 창에서 재기동
        PaperDecisionJob.Result again = runAt("2026-11-30T22:40");
        assertThat(again.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(again.message()).contains("그 세션은 이미 미뤘음");
        assertThat(fake.requests).as("Claude를 다시 부르지 않음(K28 '다음 KR 거래일로')").hasSize(2);
        assertThat(krRuns()).as("미룸 기록은 재기동을 넘어 한 번").extracting(JobRun::outcome)
                .containsExactly(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns().get(0).detail().path("reason").asString()).contains("재시도 1회 뒤");

        // 다음 KR 거래일 — 거절은 같은 입력이면 같은 답이라 다시 부르지 않고 바로 미룸.
        fake.fail("REFUSAL", "안전 분류기 거절");
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result refused = runAt("2026-12-01T22:30");
        assertThat(refused.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(refused.message()).contains("Claude가 거절함(refusal)").doesNotContain("재시도");
        assertThat(fake.requests).hasSize(3);
        assertNotStarted(store);
    }

    @Test
    @DisplayName("K28(묶음 E 리뷰) — Claude 출발 API 오류의 재시도는 첫 호출의 패킷을 그대로 다시 보냄: 첫 호출 중에 매크로 카드가 다시 수집돼(22:35 — 읽은 순간 뒤) 저장본이 바뀌어도 재시도 패킷 = 첫 패킷(카드 넷), 결정 행 동결본도 같음")
    void claudeStartRetrySendsTheFirstPacket() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("API_ERROR", "overloaded").answer(KrClaudeFixtures.decision(0, "관망"));
        macroCards(S, kst("2026-11-30T22:25"));
        fake.duringCall = () -> macroCards(S, kst("2026-11-30T22:35"));   // fast 그룹이 첫 호출 중에 카드 저장본을 다시 씀
        realClaude(fake);

        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(fake.requests).as("첫 호출 + 재시도 1회").hasSize(2);
        assertThat(fake.requests.get(1).user()).as("재시도 패킷 = 첫 패킷").isEqualTo(fake.requests.get(0).user());
        assertThat(fake.requests.get(1).system()).isEqualTo(fake.requests.get(0).system());
        Decision claude = krDecisions().get(1);
        assertThat(claude.bookCode()).isEqualTo("kr_claude");
        assertThat(claude.retryCount()).isEqualTo(1);
        assertThat(claude.packetText()).isEqualTo(fake.requests.get(0).user());
        assertThat(claude.packet().path("1_basis").path("markets").path("cards")).as("읽은 순간에 있던 카드").hasSize(4);
    }

    @Test
    @DisplayName("K28·§9 'E2 — 출발 갈고리의 기한'(E2b) — Claude 출발 호출의 대기 한도는 기한까지 남은 시간(00:58이면 120초)으로 묶이고, 호출이 기한을 넘겨 끝나면 쓰기 트랜잭션이 막아 어느 계좌에도 쓰지 않음, 기한까지 최소 대기 한도 60초가 남지 않았으면(0.6초) 부르지 않고 미룸(w12)")
    void claudeStartCallIsBoundedByTheDeadline() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        fake.duringCall = () -> clock.set(kst("2026-12-01T01:01"));   // 호출이 기한을 넘겨 끝남
        realClaude(fake);

        PaperDecisionJob.Result late = runAt("2026-12-01T00:58");

        assertThat(late.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).singleElement().satisfies(request ->
                assertThat(request.timeoutSeconds()).as("기한 01:00 − 00:58").isEqualTo(120));
        assertThat(late.message()).contains("출발 계획이 기한을 넘겨 끝남(2026-12-01 01:01 KST)");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);

        sessionData(NEXT, S, everyCodeOn(NEXT));
        clock.set(kst("2026-12-02T00:59").plusMillis(59_400));   // 기한(12-02 01:00)까지 0.6초
        PaperDecisionJob.Result noTime = job.run(KrPaperMarket.INSTANCE);
        assertThat(noTime.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(noTime.message()).contains("kr_claude").contains("까지 0초 — 최소 대기 한도 60초보다 짧아 Claude를 부르지 않음");
        assertThat(fake.requests).as("부르지 않음").hasSize(1);
        assertNotStarted(store);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12 — Claude 출발 호출의 최소 대기 한도 60초: 기한(S+1 01:00)까지 59초면 부르지 않고 네 계좌 모두 미룸(사유와 함께 저장 — 같은 창에서 재기동해도 다시 부르지 않음), 다음 KR 거래일 기한까지 정확히 60초면 대기 한도 60초로 불러 네 계좌가 함께 출발")
    void claudeStartNeedsSixtySecondsBeforeTheDeadline() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);

        PaperDecisionJob.Result tooLate = runAt("2026-12-01T00:59:01");   // 기한 12-01 01:00까지 59초

        assertThat(tooLate.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("부르지 않음").isEmpty();
        assertThat(tooLate.message()).contains("kr_claude")
                .contains("출발 기한(2026-12-01 01:00 KST)까지 59초 — 최소 대기 한도 60초보다 짧아 Claude를 부르지 않음");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(store.apiUsage(NEXT)).as("호출 수를 잡지 않음").isEmpty();
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("reason").asString()).contains("출발 계획 실패").contains("kr_claude")
                    .contains("최소 대기 한도 60초보다 짧아 Claude를 부르지 않음");
            assertThat(run.detail().path("postponedTo").asString()).isEqualTo("2026-12-01");
            assertThat(run.detail().has("calls")).as("과금 호출 없음").isFalse();
        });

        realClaude(fake);   // 같은 창에서 재기동
        PaperDecisionJob.Result again = runAt("2026-12-01T00:59:30");
        assertThat(again.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(again.message()).contains("그 세션은 이미 미뤘음");
        assertThat(fake.requests).isEmpty();
        assertThat(krRuns()).as("미룸 기록은 한 번").hasSize(1);

        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result started = runAt("2026-12-02T00:59:00");   // 기한 12-02 01:00까지 정확히 60초

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(fake.requests).singleElement().satisfies(request ->
                assertThat(request.timeoutSeconds()).as("대기 한도 = 기한까지 남은 60초").isEqualTo(60));
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(krDecisions()).allSatisfy(d -> assertThat(d.asOfTradingDate()).isEqualTo(NEXT));
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(NEXT);
    }

    /** 한국 출발 패킷을 만드는 동안(매크로 카드 저장본 읽기 — 한국 패킷만 읽음) 시계를 {@code to}로 한 번 옮김(저장본은 없음). */
    private void clockMovesWhileBuildingThePacket(Instant to) {
        AtomicBoolean moved = new AtomicBoolean();
        when(reader.read(eq(Datasets.SNAP_MACRO_COLLECTED), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.nullable(String.class))).thenAnswer(invocation -> {
                    if (moved.compareAndSet(false, true)) {
                        clock.set(to);
                    }
                    return java.util.Optional.empty();
                });
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 최소 대기 한도 60초와 대기 한도는 요청을 보내기 직전에 잼: 계획을 시작할 때 70초였어도 패킷을 만드는 동안 55초가 되면 부르지 않고(잡은 호출을 돌려놓음) 미룸, 120초에서 시작해 패킷을 만드는 동안 90초가 되면 대기 한도 90초")
    void claudeStartMeasuresTheDeadlineRightBeforeTheRequest() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        clockMovesWhileBuildingThePacket(kst("2026-12-01T00:59:05"));   // 기한 12-01 01:00까지 55초

        PaperDecisionJob.Result tooLate = runAt("2026-12-01T00:58:50");   // 계획을 시작할 때는 70초

        assertThat(tooLate.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("요청 직전에 55초 — 부르지 않음").isEmpty();
        assertThat(tooLate.message()).contains("kr_claude")
                .contains("출발 기한(2026-12-01 01:00 KST)까지 55초 — 최소 대기 한도 60초보다 짧아 Claude를 부르지 않음");
        assertThat(store.apiUsage(NEXT).map(com.macrodash.store.PaperStore.ApiUsage::calls).orElse(0))
                .as("잡은 호출을 돌려놓음").isZero();
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run ->
                assertThat(run.detail().has("calls")).as("과금 호출 없음").isFalse());

        sessionData(NEXT, S, everyCodeOn(NEXT));
        clockMovesWhileBuildingThePacket(kst("2026-12-02T00:58:30"));   // 기한 12-02 01:00까지 90초
        PaperDecisionJob.Result started = runAt("2026-12-02T00:58:00");   // 계획을 시작할 때는 120초

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(fake.requests).singleElement().satisfies(request ->
                assertThat(request.timeoutSeconds()).as("요청 직전에 잰 남은 시간").isEqualTo(90));
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(NEXT);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12 — Claude 출발 호출이 429(RATE_LIMIT)면 30초 기다린 뒤(가짜 기다림 — 시계만 옮김) 첫 호출의 패킷 그대로 한 번만 다시 부르고, 성공하면 네 계좌가 함께 출발(결정 행 재시도 1·호출 2회)")
    void claudeStartRateLimitWaitsThirtySecondsThenRetriesOnce() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);

        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(sleeper.sleeps).as("429 뒤 한 번 30초").containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(fake.requests).as("첫 호출 + 기다린 재시도 1회").hasSize(2);
        assertThat(fake.requests.get(1).user()).as("재시도 패킷 = 첫 패킷").isEqualTo(fake.requests.get(0).user());
        assertThat(fake.requests).extracting(KrClaudeFixtures.Request::timeoutSeconds).containsExactly(300, 300);
        Decision claude = krDecisions().get(1);
        assertThat(claude.bookCode()).isEqualTo("kr_claude");
        assertThat(claude.retryCount()).isEqualTo(1);
        assertThat(claude.response().path("startCalls").asInt()).isEqualTo(2);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).as("429도 호출 수에 셈").contains(2);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 429 뒤 기다리기 전에 하루 상한(정기 작업 몫)을 먼저 봄: 그 429가 그날 마지막 자리(30회째)를 썼으면 잠금을 쥔 채 30초 기다리지 않고 바로 네 계좌 모두 미룸(호출 1회)")
    void claudeStartRateLimitOnTheLastCallOfTheDayDoesNotWait() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        store.apiUsage.put(S, new com.macrodash.store.PaperStore.ApiUsage(S, 29, 0, 0, 0, 0));

        PaperDecisionJob.Result capped = runAt("2026-11-30T22:30");

        assertThat(capped.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(sleeper.sleeps).as("상한이 남지 않아 기다리지 않음").isEmpty();
        assertThat(fake.requests).as("429 한 번").hasSize(1);
        assertThat(capped.message()).contains("kr_claude")
                .contains("일일 호출 상한(30회, KST 2026-11-30)에 닿아 Claude를 부르지 않았습니다")
                .contains("(첫 호출 API 오류 뒤 재시도)");
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).contains(30);
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run ->
                assertThat(run.detail().path("calls").path("kr_claude").path("calls").asInt()).isEqualTo(1));
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 기다리기 전의 상한은 기다린 뒤의 KST 날짜로 봄: 23:59:45의 429가 11-30의 마지막 자리를 썼어도 30초 뒤(12-01)는 새 날 상한이라 기다려 다시 부르고 네 계좌가 출발(호출 수 11-30에 20·12-01에 1)")
    void claudeStartRateLimitBeforeMidnightRetriesOnTheNewDay() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        store.apiUsage.put(S, new com.macrodash.store.PaperStore.ApiUsage(S, 19, 0, 0, 0, 0));

        PaperDecisionJob.Result started = runAt("2026-11-30T23:59:45");

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(sleeper.sleeps).containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(fake.requests).as("429 + 자정 뒤 재시도").hasSize(2);
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).contains(20);
        assertThat(store.apiUsage(NEXT).map(com.macrodash.store.PaperStore.ApiUsage::calls)).as("재시도는 새 날에 셈").contains(1);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(S);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 429 뒤 30초 기다린 재시도가 다시 429면 더 기다리거나 부르지 않고 네 계좌 모두 미룸: 호출 2회·기다림 한 번, 사유 '429 뒤 30초 기다린 재시도 1회 뒤', 미룸 기록의 calls에 429 둘")
    void claudeStartRateLimitTwiceIsNotRetriedAgain() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        // 세 번째 답(정상)은 '한 번만'이 깨지면 출발해 버리게 둔 덫.
        fake.rateLimited().rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);

        PaperDecisionJob.Result postponed = runAt("2026-11-30T22:30");

        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("첫 호출 + 기다린 재시도 1회").hasSize(2);
        assertThat(sleeper.sleeps).as("기다림 한 번").containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(postponed.message()).contains("kr_claude")
                .contains("Claude 출발 호출 실패(API 오류, 429 뒤 30초 기다린 재시도 1회 뒤)");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            JsonNode claude = run.detail().path("calls").path("kr_claude");
            assertThat(claude.path("calls").asInt()).isEqualTo(2);
            assertThat(claude.path("attempts")).extracting(a -> a.path("errorKind").asString())
                    .containsExactly("RATE_LIMIT", "RATE_LIMIT");
        });
    }

    @Test
    @DisplayName("K28·사용자 결정 w12 — 429가 기한까지 90초(기다림 30초 + 최소 대기 한도 60초) 미만에 나면 기다리지 않고 다시 부르지 않으며 네 계좌 모두 미룸(사유·호출 기록과 함께 저장 — 재기동 뒤에도 다시 부르지 않음), 정확히 90초면 30초 기다려 대기 한도 60초로 다시 불러 출발")
    void claudeStartRateLimitNearTheDeadlineIsNotRetried() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited();
        realClaude(fake);

        PaperDecisionJob.Result postponed = runAt("2026-12-01T00:58:31");   // 기한 12-01 01:00까지 89초

        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).singleElement().satisfies(request ->
                assertThat(request.timeoutSeconds()).as("첫 호출의 대기 한도 = 남은 89초").isEqualTo(89));
        assertThat(sleeper.sleeps).as("기다리지 않음").isEmpty();
        assertThat(postponed.message()).contains("kr_claude").contains("Claude 출발 호출 실패(API 오류 — 429 속도 제한, "
                + "출발 기한(2026-12-01 01:00 KST)까지 89초라 30초 기다린 뒤 최소 대기 한도 60초가 남지 않아 다시 부르지 않음)");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("reason").asString()).contains("429 속도 제한");
            assertThat(run.detail().path("calls").path("kr_claude").path("calls").asInt()).isEqualTo(1);
            assertThat(run.detail().path("calls").path("kr_claude").path("attempts").get(0).path("errorKind").asString())
                    .isEqualTo("RATE_LIMIT");
        });

        realClaude(fake);   // 같은 창에서 재기동
        assertThat(runAt("2026-12-01T00:59:00").message()).contains("그 세션은 이미 미뤘음");
        assertThat(fake.requests).as("다시 부르지 않음").hasSize(1);

        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result started = runAt("2026-12-02T00:58:30");   // 기한 12-02 01:00까지 정확히 90초

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(sleeper.sleeps).containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(fake.requests.subList(1, 3)).extracting(KrClaudeFixtures.Request::timeoutSeconds)
                .as("90초 → 기다린 뒤 60초").containsExactly(90, 60);
        assertThat(krDecisions()).allSatisfy(d -> assertThat(d.asOfTradingDate()).isEqualTo(NEXT));
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(NEXT);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 기다린 뒤에는 미리 센 값이 아니라 그때의 시계로 최소 대기 한도를 다시 잼: 90초에서 난 429 뒤 기다림이 1초 늦게 끝나(31초) 59초가 남으면 다시 부르지 않고 미룸(호출 1회)")
    void claudeStartRateLimitWaitThatEndsLateIsMeasuredAgain() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        sleeper.overshoot = java.time.Duration.ofSeconds(1);

        PaperDecisionJob.Result postponed = runAt("2026-12-01T00:58:30");   // 기한 12-01 01:00까지 정확히 90초

        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(sleeper.sleeps).as("90초라 기다림").containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(fake.requests).as("기다린 뒤 59초 — 다시 부르지 않음").singleElement()
                .satisfies(request -> assertThat(request.timeoutSeconds()).isEqualTo(90));
        assertThat(postponed.message()).contains("kr_claude").contains(
                "출발 기한(2026-12-01 01:00 KST)까지 59초 — 최소 대기 한도 60초보다 짧아 Claude를 다시 부르지 않음(첫 호출 API 오류)");
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run ->
                assertThat(run.detail().path("calls").path("kr_claude").path("calls").asInt()).isEqualTo(1));
    }

    @Test
    @DisplayName("K28·사용자 결정 w12(묶음 E 3차 리뷰) — 429 뒤 기다림이 끊기면(InterruptedException — 종료·재배포) 다시 부르지 않고 그 세션을 미룸(지금 구현 — 저장된 미룸, 호출 1회, 인터럽트 표시를 되살림), 같은 창에서 재기동해도 다시 부르지 않음")
    void claudeStartInterruptedWaitPostponesTheSession() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.rateLimited().answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        sleeper.interrupt = true;

        PaperDecisionJob.Result postponed;
        boolean interrupted;
        try {
            postponed = runAt("2026-11-30T22:30");
        } finally {
            interrupted = Thread.interrupted();   // 읽고 지움 — 같은 스레드의 다음 시험에 남기지 않음
        }

        assertThat(interrupted).as("인터럽트 표시를 되살림").isTrue();
        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(sleeper.sleeps).containsExactly(java.time.Duration.ofSeconds(30));
        assertThat(fake.requests).as("429 한 번 — 다시 부르지 않음").hasSize(1);
        assertThat(postponed.message()).contains("kr_claude")
                .contains("Claude 출발 호출 실패(API 오류 — 429 뒤 재시도를 기다리다 끊겨 다시 부르지 않음)");
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("calls").path("kr_claude").path("calls").asInt()).isEqualTo(1);
        });

        realClaude(fake);   // 같은 창에서 재기동(새 기다림 — 끊기지 않음)
        PaperDecisionJob.Result again = runAt("2026-11-30T22:40");
        assertThat(again.message()).contains("그 세션은 이미 미뤘음");
        assertThat(fake.requests).as("다시 부르지 않음").hasSize(1);
        assertThat(sleeper.sleeps).isEmpty();
        assertThat(krRuns()).as("미룸 기록은 한 번").hasSize(1);
    }

    @Test
    @DisplayName("K28·사용자 결정 w12 — 429가 아닌 API 오류(5xx·529)는 예전처럼 기다리지 않고 바로 한 번 더 부름 — 그 재시도에도 최소 대기 한도 60초(첫 호출이 끝났을 때 55초면 다시 부르지 않고 미룸)")
    void claudeStartServerErrorRetriesAtOnce() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("HTTP", "HTTP 500 (api_error)");
        fake.duringCall = () -> clock.set(kst("2026-12-01T00:59:05"));   // 첫 호출이 00:59:05에 끝남 — 기한까지 55초
        realClaude(fake);

        PaperDecisionJob.Result postponed = runAt("2026-12-01T00:58:50");

        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).hasSize(1);
        assertThat(sleeper.sleeps).isEmpty();
        assertThat(postponed.message()).contains("까지 55초 — 최소 대기 한도 60초보다 짧아 Claude를 다시 부르지 않음(첫 호출 API 오류)");
        assertNotStarted(store);

        fake.fail("HTTP", "HTTP 529 (overloaded_error) — Anthropic 서버가 과부하입니다. 잠시 후 다시 시도하세요.")
                .answer(KrClaudeFixtures.decision(0, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result started = runAt("2026-12-01T22:30");

        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(fake.requests).as("첫 호출 + 바로 재시도").hasSize(3);
        assertThat(sleeper.sleeps).as("기다리지 않음").isEmpty();
        assertThat(fake.requests.get(2).user()).isEqualTo(fake.requests.get(1).user());
        assertThat(krDecisions().get(1).retryCount()).isEqualTo(1);
        assertThat(store.books.get("kr_claude").startedOn()).isEqualTo(NEXT);
    }

    @Test
    @DisplayName("Claude 몫이 '아직 없음'이면(가짜 Claude 서비스) 규칙·벤치마크만 출발하고 Claude는 뒤따라 출발하지 않음 — 다음 밤은 정기 결정(규칙 계좌 12월 주기 REBALANCE)")
    void claudeNotYetStaysNotStarted() {
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);

        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result next = runAt("2026-12-01T22:30");

        assertThat(next.outcome()).as("출발 판정(모두 시작 전)이 거짓 — 정기 결정").isEqualTo(PaperDecisionJob.DECIDED);
        assertThat(store.orders.values()).filteredOn(o -> o.bookCode().equals("kr_rules") && o.asOfTradingDate().equals(S))
                .as("게이트 ① — 출발 주문이 S+1 시가에 체결된 뒤(그 실행이 장부를 처리)").isNotEmpty()
                .allSatisfy(o -> assertThat(o.status()).isEqualTo(PaperBooks.ORDER_FILLED));
        assertThat(next.rules().response().path("gates").get(0).path("status").asString()).isEqualTo("PASS");
        assertThat(next.rules().kind()).as("12-01 = 12월 첫 거래일 — 새 주기").isEqualTo(RuleBookService.REBALANCE);
        assertThat(next.rules().response().path("cycleDate").asString()).isEqualTo("2026-12-01");
        assertThat(store.books.get("kr_claude").status()).isEqualTo(PaperBooks.NOT_STARTED);
        assertThat(krRuns()).extracting(JobRun::outcome).containsExactly(PaperDecisionJob.STARTED, PaperDecisionJob.DECIDED);
        assertThat(krRuns().get(1).detail().path("claude").asString()).contains("시작 전");
    }

    @Test
    @DisplayName("출발 결정의 입력은 결정 시각(S 22:30) 전에 알 수 있던 것만 — S 당일 기준일 U·S 뒤 날짜·22:30 뒤에 다시 받은 수급은 쓰지 않음(initialPacketHasNothingAfterAsOf의 한국판)")
    void startInputsHaveNothingAfterTheDecision() {
        rulesData.member(S, 1, "999999", "미래종목", 1_000_000_000L);
        rulesData.flow("005930", S, 9_999_999L, 9_999_999L, "2026-12-01T06:50:04.000+09:00", kst("2026-11-30T23:00"));
        // 게이트 ③(U 90%)이 005930 하나 빠진 채 통과하도록 U를 열 종목으로(9/10) — 더한 둘은 S까지 수급, 둘 다 순매도.
        for (LocalDate base : rulesData.universe.keySet()) {
            rulesData.member(base, 9, "035420", "NAVER", 160_000_000L).member(base, 10, "035720", "카카오", 440_000_000L);
        }
        rulesData.flows("035420", S, 30, -1_000, -1_000).flows("035720", S, 30, -1_000, -1_000);

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);

        Decision rules = krDecisions().get(0);
        JsonNode input = rules.response().path("input");
        assertThat(input.path("readAtKst").asString()).isEqualTo("2026-11-30 22:30 KST");
        assertThat(input.path("universe").path("baseDate").asString()).isEqualTo("2026-11-27");
        assertThat(input.path("members")).extracting(m -> m.path("code").asString()).doesNotContain("999999");
        assertThat(input.path("excludedFlowRecords").toString())
                .as("12-01 기록 8종목, 22:30 뒤에 받은 S 기록 하나").isEqualTo("{\"afterSession\":8,\"fetchedAfterRead\":1}");
        assertThat(rules.response().toString()).doesNotContain("9999999").doesNotContain("미래종목");
        for (JsonNode member : input.path("members")) {
            assertThat(member.path("flows").toString()).doesNotContain("2026-12-01");
            if (member.path("flows").path("sessionFetchedAt").isString()) {
                assertThat(Instant.parse(member.path("flows").path("sessionFetchedAt").asString()))
                        .isBeforeOrEqualTo(kst("2026-11-30T22:30"));
            }
        }
        assertThat(store.orders.values()).filteredOn(o -> o.bookCode().equals("kr_rules"))
                .extracting(Order::ticker).as("005930은 S 기록이 결정 뒤 판뿐 — 자료 부족").doesNotContain("005930");
    }

    @Test
    @DisplayName("규칙 계좌 출발 계획이 실패하면(계좌 상태 없음) 어느 계좌에도 쓰지 않고 그 세션을 미룸 — 사유에 규칙 계좌와 원인")
    void rulesLegFailurePostponesTheStart() {
        store.states.remove(PaperBooks.KR_RULES);

        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(result.message()).contains("kr_rules").contains("상태가 없습니다");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(store.books.values()).filteredOn(b -> b.market().equals("KR"))
                .allSatisfy(b -> assertThat(b.status()).isEqualTo(PaperBooks.NOT_STARTED));
        assertThat(krRuns()).singleElement().satisfies(run ->
                assertThat(run.detail().path("reason").asString()).contains("규칙 계좌 출발 계획 실패"));
    }

    @Test
    @DisplayName("K28(묶음 E 리뷰) — 과금되는 Claude 몫은 다른 몫(규칙·벤치마크)을 모두 계획한 뒤에 부름: 규칙 계좌 계획이 실패하면 Claude를 부르지 않고(호출 0·사용량 0) 미룸, 사유에 '부르지 않음', 다음 KR 거래일에 네 계좌가 함께 출발(결정 행 순서는 그대로)")
    void claudeIsNotCalledWhenAnotherLegFails() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        realClaude(fake);
        com.macrodash.store.PaperStore.BookState rulesState = store.states.remove(PaperBooks.KR_RULES);

        PaperDecisionJob.Result result = runAt("2026-11-30T22:30");

        assertThat(result.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("Claude를 부르지 않음").isEmpty();
        assertThat(store.apiUsage(S)).isEmpty();
        assertThat(result.message()).contains("kr_rules").contains("상태가 없습니다")
                .contains("다른 계좌의 출발 계획이 실패해 부르지 않음: kr_claude");
        assertNotStarted(store);

        store.states.put(PaperBooks.KR_RULES, rulesState);
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(fake.requests).hasSize(1);
    }

    @Test
    @DisplayName("E0(사용자 결정 v3) 재기동 — 계획 실패로 미룬 세션은 같은 창에서 백엔드를 다시 띄워도 다시 계획하지 않음(저장된 미룸 기록): 계좌 상태가 돌아와도 그 세션은 출발하지 않고 미룸 기록도 한 번, 다음 KR 거래일 창에서 출발")
    void postponedSessionIsNotReplannedAfterARestart() {
        com.macrodash.store.PaperStore.BookState saved = store.states.remove(PaperBooks.KR_RULES);
        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).readObservationSeries(
                eq(Datasets.OBS_KR_PAPER_FLOW), anyCollection(), any(LocalDate.class));

        restart();
        store.states.put(PaperBooks.KR_RULES, saved);   // 이제는 계획이 될 수 있어도 — 그 세션은 이미 미룸(K28 '다음 KR 거래일로')
        PaperDecisionJob.Result again = runAt("2026-11-30T22:40");

        assertThat(again.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(again.message()).contains("그 세션은 이미 미뤘음").contains("2026-12-01");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).readObservationSeries(
                eq(Datasets.OBS_KR_PAPER_FLOW), anyCollection(), any(LocalDate.class));
        assertThat(krRuns()).as("미룸 기록은 재기동을 넘어 세션마다 한 번").singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("reason").asString()).contains("규칙 계좌 출발 계획 실패");
        });

        restart();
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::asOfTradingDate).containsOnly(NEXT);
    }

    @Test
    @DisplayName("E0(사용자 결정 v3) 재기동 — 기한까지 ⑤로 기다린 세션은 기한 직후 백엔드를 다시 띄워도 미룸 사유가 그 창의 마지막 기다림(저장된 기다림 줄), 미룸 기록은 재기동을 넘어 한 번")
    void postponementReasonSurvivesARestart() {
        Map<String, LocalDate> noAnchor = everyCodeOn(S);
        noAnchor.put("069500", PREV);
        sessionData(S, PREV, noAnchor);
        assertThat(runAt("2026-11-30T23:50").outcome()).isEqualTo(PaperDecisionJob.START_WAITING);

        restart();
        PaperDecisionJob.Result postponed = runAt("2026-12-01T01:00");
        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(postponed.message()).contains("⑤").contains("069500");
        restart();
        assertThat(runAt("2026-12-01T01:10").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);

        assertThat(krRuns()).extracting(JobRun::outcome)
                .containsExactly(PaperDecisionJob.START_WAITING, PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns().get(1).detail().path("reason").asString()).contains("⑤").contains("069500");
    }

    @Test
    @DisplayName("게이트 ③ — D 앞 기준일의 U가 없으면(수집기 kr_paper_universe 전) 계획 실패가 아니라 기다림: 쓰기 없음·기다림 한 줄, U가 들어오면 그 창에서 출발, 끝내 없으면 기한 뒤 미룸(사유 ③ — 그 기다림 줄에서)")
    void missingUniverseWaitsAtGateThree() {
        java.util.TreeMap<LocalDate, List<tools.jackson.databind.node.ObjectNode>> saved = new java.util.TreeMap<>(rulesData.universe);
        rulesData.universe.clear();

        PaperDecisionJob.Result waiting = runAt("2026-11-30T22:30");
        assertThat(waiting.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(waiting.message()).contains("③").contains("U·수급을 읽지 못함").contains("kr_paper_universe")
                .doesNotContain("②").doesNotContain("④").doesNotContain("⑤");
        assertThat(krDecisions()).isEmpty();
        assertThat(krRuns()).as("기다림은 그 세션 기다림 한 줄(E0)").singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
            assertThat(run.detail().path("reason").asString()).contains("③").contains("kr_paper_universe");
            assertThat(gateStatuses(run.detail().path("gates"))).contains("③ FAIL");
        });

        PaperDecisionJob.Result postponed = runAt("2026-12-01T01:00");
        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns()).extracting(JobRun::outcome)
                .containsExactly(PaperDecisionJob.START_WAITING, PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns().get(1).detail().path("reason").asString()).contains("③").contains("kr_paper_universe");

        // 다음 KR 거래일 창 — U가 들어와 있으면 출발(같은 읽기로 ③ 통과)
        rulesData.universe.putAll(saved);
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
    }

    @Test
    @DisplayName("게이트 ③ — U 90% 미만에 장 마감 뒤 판(15:35 이후)·세부 칸이 있으면 기다림: 장중 판 하나(7/8)·세부 칸 없는 판 하나는 미달, 저녁 판이 오면 같은 창에서 출발하고 결정 행 ③에 U 8/8")
    void flowsGateNeedsTheEveningVersion() {
        rulesData.flow("005930", S, 100_000L, 50_000L, "2026-11-30T14:58:03.000+09:00", kst("2026-11-30T21:18"));

        PaperDecisionJob.Result intraday = runAt("2026-11-30T22:30");
        assertThat(intraday.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(intraday.message()).contains("③ U 7/8").contains("15:35 전 판 1(005930)").contains("90% 미만");

        rulesData.flow("005930", S, 100_000L, 50_000L, "2026-11-30T20:21:26.000+09:00", kst("2026-11-30T22:31"));
        rulesData.flows.get("005930").get(S).remove("breakdown");
        PaperDecisionJob.Result noDetail = runAt("2026-11-30T22:40");
        assertThat(noDetail.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(noDetail.message()).contains("③ U 7/8").contains("세부 칸 없음 1(005930)");

        rulesData.flow("005930", S, 100_000L, 50_000L, "2026-11-30T20:21:26.000+09:00", kst("2026-11-30T22:45"));
        assertThat(runAt("2026-11-30T22:50").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).allSatisfy(d -> assertThat(d.response().path("gates").get(1).path("note").asString())
                .contains("U 8/8"));
        assertThat(krRuns()).as("이어진 기다림 둘은 한 줄(E0 — 마지막 사유, 두 주기)").extracting(JobRun::outcome)
                .containsExactly(PaperDecisionJob.START_WAITING, PaperDecisionJob.STARTED);
        assertThat(krRuns().get(0).detail().path("reason").asString()).contains("세부 칸 없음 1(005930)");
        assertThat(krRuns().get(0).detail().path("checks").asInt()).isEqualTo(2);
        assertThat(krRuns().get(0).startedAt()).isEqualTo(kst("2026-11-30T22:30"));
        assertThat(krRuns().get(0).finishedAt()).as("줄의 끝 = 마지막 기다림").isEqualTo(kst("2026-11-30T22:40"));
    }

    @Test
    @DisplayName("게이트 ③ 문턱 — U 10종목 중 9(90%)에 저녁 판이면 통과(문턱 포함), 그 빠진 종목은 규칙 계좌 입력에서도 자료 부족(같은 읽기)")
    void flowsGateAtNinetyPercentPasses() {
        for (LocalDate base : rulesData.universe.keySet()) {
            rulesData.member(base, 9, "035420", "NAVER", 160_000_000L).member(base, 10, "035720", "카카오", 440_000_000L);
        }
        rulesData.flows("035420", S, 30, -1_000, -1_000).flows("035720", PREV, 30, -1_000, -1_000);   // 카카오는 S 기록 없음

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        Decision rules = krDecisions().get(0);
        assertThat(rules.response().path("gates").get(1).path("note").asString()).contains("U 9/10")
                .contains("D 기록 없음 1(035720)");
        JsonNode kakao = null;
        for (JsonNode member : rules.response().path("input").path("members")) {
            if ("035720".equals(member.path("code").asString())) {
                kakao = member;
            }
        }
        assertThat(kakao).isNotNull();
        assertThat(kakao.path("candidate").asBoolean()).isFalse();
        assertThat(kakao.path("reasons").toString()).contains("자료 부족");
    }

    @Test
    @DisplayName("출발일 전·결정 시각 전에는 내지 않음 — 기록도 없음")
    void notBeforeTheWindow() {
        assertThat(runAt("2026-11-27T22:40").outcome()).as("S 전 세션(11-27)").isEqualTo(PaperDecisionJob.TOO_EARLY);
        assertThat(runAt("2026-11-30T22:29").outcome()).isEqualTo(PaperDecisionJob.TOO_EARLY);
        assertThat(runAt("2026-11-30T15:40").message()).contains("출발 결정 시각");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(krRuns()).isEmpty();
    }

    @Test
    @DisplayName("한 트랜잭션 — 마지막 계좌(60/40)의 주문을 넣다 실패하면 먼저 쓴 규칙·KODEX 200 계좌의 결정·주문·운용 전환·순자산 줄까지 모두 되돌리고 ERROR 기록, 다음 주기에 출발")
    void startIsAtomic() {
        failShortBond.set(true);
        PaperDecisionJob.Result failed = runAt("2026-11-30T22:30");

        assertThat(failed.outcome()).isEqualTo(PaperDecisionJob.ERROR);
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(store.books.values()).filteredOn(b -> b.market().equals("KR"))
                .allSatisfy(b -> assertThat(b.status()).isEqualTo(PaperBooks.NOT_STARTED));
        assertThat(store.nav.values()).allSatisfy(rows -> assertThat(rows).isEmpty());
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.ERROR);
            assertThat(run.detail().path("start").asBoolean()).isTrue();
            assertThat(run.detail().path("error").asString()).contains("시험용 주문 실패");
        });

        failShortBond.set(false);
        assertThat(runAt("2026-11-30T22:40").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(store.orders).as("규칙 6 + 벤치마크 3").hasSize(9);
    }

    @Test
    @DisplayName("§4-10(묶음 E 리뷰) — 결정 행 없이 끝난 출발의 과금된 Claude 호출은 그 작업 기록에서 셈: 미룸(API 오류 두 번)·쓰기 오류 뒤 미룸(묶음 E 2차 리뷰) 기록의 calls.kr_claude = 호출 수·호출마다 상태·과금·토큰·추정 비용")
    void startRecordsCountTheChargedClaudeCalls() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.fail("API_ERROR", "overloaded").fail("API_ERROR", "overloaded again");
        realClaude(fake);

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);

        assertThat(krRuns()).singleElement().satisfies(run -> {
            JsonNode calls = run.detail().path("calls").path("kr_claude");
            assertThat(calls.path("calls").asInt()).isEqualTo(2);
            assertThat(calls.path("isEstimated").asBoolean()).isTrue();
            assertThat(calls.path("attempts")).hasSize(2).allSatisfy(a -> {
                assertThat(a.path("status").asString()).isEqualTo(ClaudeBookService.STATUS_API_ERROR);
                assertThat(a.path("charged").asBoolean()).isTrue();
                assertThat(a.path("errorKind").asString()).isEqualTo("API_ERROR");
            });
        });

        // 다음 KR 거래일 — Claude 응답을 받은 뒤 쓰기 트랜잭션이 실패(그 세션 미룸 — chargedStartWriteFailurePostponesTheSession): 기록에 그 호출(토큰·추정 비용).
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        failShortBond.set(true);
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns()).last().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("error").asString()).as("오류 문구는 그대로").startsWith("IllegalStateException 시험용 주문 실패");
            JsonNode calls = run.detail().path("calls").path("kr_claude");
            assertThat(calls.path("calls").asInt()).isEqualTo(1);
            JsonNode attempt = calls.path("attempts").get(0);
            assertThat(attempt.path("status").asString()).isEqualTo("RESPONDED");
            assertThat(attempt.path("inputTokens").asLong()).isEqualTo(21_000);
            assertThat(attempt.path("outputTokens").asLong()).isEqualTo(3_100);
            assertThat(attempt.path("estCostUsd").asDouble()).as("기본 sonnet 단가 (21,000×2 + 3,100×10 + 7,800×0.1)/1e6")
                    .isCloseTo(0.07378, org.assertj.core.api.Assertions.within(1e-9));
        });
        assertNotStarted(store);
    }

    @Test
    @DisplayName("K28·사용자 결정 v3(묶음 E 2차 리뷰) — 과금된 Claude 출발 계획 뒤 쓰기가 실패하면 그 세션을 저장된 미룸으로: ERROR 대신 START_POSTPONED(사유 '출발 쓰기 오류'·오류 문구·calls), 22:40과 재기동 뒤 22:50에도 다시 계획하지 않아 Claude 호출은 1회, 미룸 기록 한 번, 다음 KR 거래일 창에서 네 계좌 출발")
    void chargedStartWriteFailurePostponesTheSession() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망")).answer(KrClaudeFixtures.decision(0, "관망"))
                .answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        failShortBond.set(true);

        PaperDecisionJob.Result failed = runAt("2026-11-30T22:30");

        assertThat(failed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(failed.message()).contains("출발 쓰기 오류").contains("시험용 주문 실패").contains("2026-12-01");
        assertThat(fake.requests).hasSize(1);
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("reason").asString()).contains("출발 쓰기 오류")
                    .contains("IllegalStateException 시험용 주문 실패");
            assertThat(run.detail().path("postponedTo").asString()).isEqualTo("2026-12-01");
            assertThat(run.detail().path("calls").path("kr_claude").path("calls").asInt()).isEqualTo(1);
        });

        assertThat(runAt("2026-11-30T22:40").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).as("같은 창에서 다시 계획하지 않음").hasSize(1);
        realClaude(fake);   // 같은 창에서 재기동
        PaperDecisionJob.Result again = runAt("2026-11-30T22:50");
        assertThat(again.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(again.message()).contains("그 세션은 이미 미뤘음");
        assertThat(fake.requests).as("재기동해도 Claude를 다시 부르지 않음").hasSize(1);
        assertThat(krRuns()).as("미룸 기록은 재기동을 넘어 한 번").extracting(JobRun::outcome)
                .containsExactly(PaperDecisionJob.START_POSTPONED);
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).contains(1);

        failShortBond.set(false);
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(fake.requests).hasSize(2);
    }

    @Test
    @DisplayName("C1c·사용자 결정 v3(묶음 E 2차 리뷰) — 출발 오류 횟수는 그 세션의 저장된 출발 ERROR 기록 수: 쓰기 오류 세 번(과금 몫 없음 — attempt 1·2·3) 뒤에는 쓰기가 나아도 기한까지 쉬고, 같은 창에서 재기동해도 다시 시도하지 않음, 기한 뒤 미룸")
    void startErrorCountSurvivesARestart() {
        failShortBond.set(true);
        for (String at : List.of("2026-11-30T22:30", "2026-11-30T22:40", "2026-11-30T22:50")) {
            assertThat(runAt(at).outcome()).as(at).isEqualTo(PaperDecisionJob.ERROR);
        }
        assertThat(krRuns()).extracting(run -> run.detail().path("attempt").asInt()).containsExactly(1, 2, 3);

        failShortBond.set(false);
        assertThat(runAt("2026-11-30T23:00").message()).contains("출발 오류가 상한만큼");
        restart();   // 같은 창에서 재기동 — 오류 세 번은 저장된 기록이라 그대로
        PaperDecisionJob.Result rested = runAt("2026-11-30T23:10");
        assertThat(rested.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(rested.message()).contains("출발 오류가 상한만큼");
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);

        assertThat(runAt("2026-12-01T01:10").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns()).extracting(JobRun::outcome).containsExactly(PaperDecisionJob.ERROR, PaperDecisionJob.ERROR,
                PaperDecisionJob.ERROR, PaperDecisionJob.START_POSTPONED);
        sessionData(NEXT, S, everyCodeOn(NEXT));
        assertThat(runAt("2026-12-01T22:30").outcome()).as("다음 세션은 오류 횟수 0부터").isEqualTo(PaperDecisionJob.STARTED);
    }

    @Test
    @DisplayName("자료 게이트 — ⑤ 069500 S 봉 없음·② 범위 90% 미만·② 관측치 세션이 S가 아님·④ 금융위 기준일이 직전 거래일이 아님이면 기다림(쓰기 없음, 이어진 기다림은 기록 한 줄)")
    void waitsForSessionData() {
        Map<String, LocalDate> noAnchor = everyCodeOn(S);
        noAnchor.put("069500", PREV);
        sessionData(S, PREV, noAnchor);
        PaperDecisionJob.Result anchor = runAt("2026-11-30T22:30");
        assertThat(anchor.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(anchor.message()).contains("⑤").contains("069500").doesNotContain("②");

        Map<String, LocalDate> eight = everyCodeOn(S);
        eight.put("005930", PREV);
        eight.put("000660", null);
        sessionData(S, PREV, eight);
        assertThat(runAt("2026-11-30T22:40").message()).contains("②").contains("8/10");
        sessionData(PREV, PREV, everyCodeOn(PREV));
        assertThat(runAt("2026-11-30T22:50").message()).contains("②").contains("관측치 세션 2026-11-27");
        sessionData(S, LocalDate.of(2026, 11, 26), everyCodeOn(S));
        assertThat(runAt("2026-11-30T23:00").message()).contains("④").contains("2026-11-26");
        assertThat(krDecisions()).isEmpty();
        assertThat(krRuns()).as("기다림 넷은 한 줄(E0) — 마지막 판정").singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
            assertThat(run.detail().path("checks").asInt()).isEqualTo(4);
            assertThat(run.detail().path("reason").asString()).contains("④").contains("2026-11-26").doesNotContain("⑤");
            assertThat(gateStatuses(run.detail().path("gates"))).as("장부 전 게이트 넷").containsExactly("② PASS", "④ FAIL",
                    "⑤ PASS", "⑥ PASS");
        });
    }

    @Test
    @DisplayName("출발도 싼 게이트 ②④⑤⑥ 먼저 — 관측치 세션이 S가 아닌 주기(10분마다)에는 규칙 계좌 입력(U·20일 수급·DART)을 읽지 않고 기다림, 통과하면 그 주기에 한 번 읽음")
    void cheapGatesFirstAtStart() {
        sessionData(PREV, PREV, everyCodeOn(PREV));
        for (String at : List.of("2026-11-30T22:30", "2026-11-30T22:40")) {
            PaperDecisionJob.Result waiting = runAt(at);
            assertThat(waiting.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
            assertThat(waiting.message()).contains("②").contains("관측치 세션 2026-11-27");
        }
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).readObservationSeries(
                eq(Datasets.OBS_KR_PAPER_FLOW), anyCollection(), any(LocalDate.class));
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).latestObservationDateBefore(
                eq(Datasets.OBS_KR_PAPER_UNIVERSE), any(LocalDate.class));

        sessionData(S, PREV, everyCodeOn(S));
        assertThat(runAt("2026-11-30T22:50").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        org.mockito.Mockito.verify(repository, org.mockito.Mockito.times(1)).readObservationSeries(
                eq(Datasets.OBS_KR_PAPER_FLOW), anyCollection(), any(LocalDate.class));
    }

    @Test
    @DisplayName("출발도 관측치 저장본을 시장 파서가 읽지 못하면(계약 판 2) ② 미달로 기다림 — 원문 머리·봉으로는 ②⑤가 통과해도 그 저장본으로 출발하지 않음(쓰기 없음, 기다림 한 줄)")
    void unreadableObservationWaitsAtStart() {
        KrFixtures.stub(reader, Datasets.SNAP_KR_PAPER_QUOTES, KrFixtures.snapshot(Datasets.SNAP_KR_PAPER_QUOTES,
                KrFixtures.quotesPayload(S, everyCodeOn(S)).put("contract", 2), kst(S + "T21:57")));

        PaperDecisionJob.Result waiting = runAt("2026-11-30T22:30");

        assertThat(waiting.outcome()).isEqualTo(PaperDecisionJob.START_WAITING);
        assertThat(waiting.message()).contains("②").contains("계약 판 2").doesNotContain("⑤");
        assertThat(krDecisions()).isEmpty();
        assertThat(krRuns()).extracting(JobRun::outcome).containsExactly(PaperDecisionJob.START_WAITING);
    }

    @Test
    @DisplayName("게이트 ② 문턱 — 수집 범위 9/10(90%)에 S 봉이면 통과(문턱 포함)")
    void coverageAtNinetyPercentPasses() {
        Map<String, LocalDate> nine = everyCodeOn(S);
        nine.put("005930", PREV);
        sessionData(S, PREV, nine);

        assertThat(runAt("2026-11-30T22:30").outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(krDecisions().get(0).response().path("gates").get(0).path("note").asString()).contains("9/10");
    }

    @Test
    @DisplayName("기한 S+1 01:00 — 게이트가 끝까지 미달이면 미룸을 한 번 기록하고 다음 KR 거래일 22:30에 출발(바뀐 출발일 = 결정 행의 기준 거래일, postponed=true)")
    void postponesToTheNextTradingDay() {
        Map<String, LocalDate> noAnchor = everyCodeOn(S);
        noAnchor.put("069500", PREV);
        sessionData(S, PREV, noAnchor);
        assertThat(runAt("2026-11-30T23:50").outcome()).isEqualTo(PaperDecisionJob.START_WAITING);

        PaperDecisionJob.Result postponed = runAt("2026-12-01T01:00");
        assertThat(postponed.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(postponed.message()).contains("2026-12-01").contains("⑤");
        assertThat(runAt("2026-12-01T01:10").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns()).extracting(JobRun::outcome).as("기다림 한 줄 + 미룸은 세션마다 한 번")
                .containsExactly(PaperDecisionJob.START_WAITING, PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns().get(1)).satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("tradingDate").asString()).isEqualTo("2026-11-30");
            assertThat(run.detail().path("postponedTo").asString()).isEqualTo("2026-12-01");
            assertThat(run.detail().path("reason").asString()).contains("⑤");
        });
        assertThat(krDecisions()).isEmpty();
        assertThat(runAt("2026-12-01T21:00").outcome()).as("다음 창 전").isEqualTo(PaperDecisionJob.TOO_EARLY);

        sessionData(NEXT, S, everyCodeOn(NEXT));
        PaperDecisionJob.Result started = runAt("2026-12-01T22:30");
        assertThat(started.outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(started.tradingDate()).isEqualTo(NEXT);
        assertThat(krDecisions()).allSatisfy(d -> {
            assertThat(d.asOfTradingDate()).isEqualTo(NEXT);
            assertThat(d.response().path("postponed").asBoolean()).isTrue();
            assertThat(d.response().path("configuredStartDate").asString()).isEqualTo("2026-11-30");
        });
        assertThat(store.orders.values()).as("규칙 계좌 주문도").allSatisfy(o -> {
            assertThat(o.asOfTradingDate()).isEqualTo(NEXT);
            assertThat(o.expiresOn()).isEqualTo(LocalDate.of(2026, 12, 4));
        });
        assertThat(krDecisions().get(0).response().path("input").path("universe").path("baseDate").asString())
                .as("미룬 출발의 규칙 계좌 입력 = 그날(12-01) 자료").isEqualTo("2026-11-30");
        assertThat(store.books.get("kr_bench_k200").startedOn()).isEqualTo(NEXT);
        assertThat(krRuns()).extracting(JobRun::outcome).containsExactly(PaperDecisionJob.START_WAITING,
                PaperDecisionJob.START_POSTPONED, PaperDecisionJob.STARTED);
        assertThat(krRuns().get(2).detail().path("postponed").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("출발은 S+1 01:00 뒤에는 어떤 경우에도 내지 않음 — 그 밤 첫 실행이 01:05(게이트는 모두 통과)여도 미룸")
    void neverStartsAfterTheDeadline() {
        PaperDecisionJob.Result late = runAt("2026-12-01T01:05");

        assertThat(late.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(store.books.get("kr_bench_k200").status()).isEqualTo(PaperBooks.NOT_STARTED);
    }

    @Test
    @DisplayName("미룬 세션의 정기 실행 로그는 처음 한 번만 INFO — 기한 뒤 10분마다 나오는 같은 미룸은 DEBUG(작업 기록도 한 번)")
    void postponedSessionLogsOnce() {
        ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory
                .getLogger(PaperDecisionJob.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        ch.qos.logback.classic.Level saved = logger.getLevel();
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
        try {
            for (String at : List.of("2026-12-01T01:05", "2026-12-01T01:15", "2026-12-01T01:25")) {
                clock.set(kst(at));
                job.scheduledRun();
            }

            assertThat(appender.list).filteredOn(e -> e.getFormattedMessage().contains("미룹니다"))
                    .extracting(ch.qos.logback.classic.spi.ILoggingEvent::getLevel).containsExactly(
                            ch.qos.logback.classic.Level.INFO, ch.qos.logback.classic.Level.DEBUG,
                            ch.qos.logback.classic.Level.DEBUG);
            assertThat(krRuns()).extracting(JobRun::outcome).containsExactly(PaperDecisionJob.START_POSTPONED);
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(saved);
        }
    }

    @Test
    @DisplayName("계좌 몫 하나라도 계획 실패(E2의 Claude 실패 자리) — 어느 계좌에도 쓰지 않고 그 세션을 미룸으로 기록")
    void failedLegPostponesAllBooks() {
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);
        KrStartPipeline plain = new KrStartPipeline(store, reader, marketData, ledger, config(), PaperFixtures.MAPPER);
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        KrStartPipeline.Leg claudeFails = new KrStartPipeline.Leg() {
            @Override
            public String book() {
                return PaperBooks.KR_CLAUDE;
            }

            @Override
            public KrStartPipeline.Plan plan(MarketRun run, LocalDate session, Instant deadline,
                                             KrDecisionGates.Checked gates) {
                calls.incrementAndGet();
                return KrStartPipeline.Plan.failed(PaperBooks.KR_CLAUDE, "시험용 호출 실패(재시도 1회 뒤)");
            }
        };
        KrStartPipeline pipeline = new KrStartPipeline(store, reader, marketData, ledger, config(), PaperFixtures.MAPPER, List.of(
                claudeFails, plain.benchmarkLeg(PaperBooks.KR_BENCH_K200), plain.benchmarkLeg(PaperBooks.KR_BENCH_MIX)));
        MarketRun run = new PaperMarkets(store, reader).open(KrPaperMarket.INSTANCE);

        KrStartPipeline.Result result = pipeline.run(run, kst("2026-11-30T22:30"));

        assertThat(result.outcome()).isEqualTo(KrStartPipeline.START_POSTPONED);
        assertThat(result.record()).isTrue();
        assertThat(result.detail().get("reason").toString()).contains("kr_claude").contains("시험용 호출 실패");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(store.books.get("kr_bench_k200").status()).isEqualTo(PaperBooks.NOT_STARTED);
        KrStartPipeline.Result unrecorded = pipeline.run(run, kst("2026-11-30T22:40"));
        assertThat(unrecorded.outcome()).as("그 세션은 다시 계획하지 않음(이 프로세스의 방어선 — 미룸 기록을 아직 쓰지 못함)")
                .isEqualTo(KrStartPipeline.START_POSTPONED);
        assertThat(unrecorded.record()).as("저장된 미룸 기록이 없으면 다음 주기에 다시 남김").isTrue();
        recordAsTheJob(unrecorded, kst("2026-11-30T22:40"));   // 결정 작업이 남기는 미룸 기록
        KrStartPipeline.Result again = pipeline.run(run, kst("2026-11-30T22:50"));
        assertThat(again.outcome()).isEqualTo(KrStartPipeline.START_POSTPONED);
        assertThat(again.record()).as("그 세션 미룸은 한 번 기록(저장된 기록이 판정)").isFalse();
        assertThat(calls.get()).as("계획(Claude 호출 자리)은 한 번").isEqualTo(1);
        assertThat(krDecisions()).isEmpty();
    }

    @Test
    @DisplayName("계획이 기한(S+1 01:00)을 넘겨 끝나면(E2의 긴 Claude 호출 자리) 쓰기 트랜잭션이 다시 보고 어느 계좌에도 쓰지 않음 — 계좌 몫은 그 기한을 받음, 그 세션은 미룸")
    void slowPlanPastTheDeadlineWritesNothing() {
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);
        KrStartPipeline plain = new KrStartPipeline(store, reader, marketData, ledger, config(), PaperFixtures.MAPPER);
        List<Instant> deadlines = new java.util.ArrayList<>();
        KrStartPipeline.Leg slowClaude = new KrStartPipeline.Leg() {
            @Override
            public String book() {
                return PaperBooks.KR_CLAUDE;
            }

            @Override
            public KrStartPipeline.Plan plan(MarketRun run, LocalDate session, Instant deadline,
                                             KrDecisionGates.Checked gates) {
                deadlines.add(deadline);
                clock.set(kst("2026-12-01T01:02"));   // 호출이 기한을 넘겨 끝남
                return KrStartPipeline.Plan.notYet(PaperBooks.KR_CLAUDE, "시험용 — 계획은 냈지만 늦음");
            }
        };
        KrStartPipeline pipeline = new KrStartPipeline(store, reader, marketData, ledger, config(), PaperFixtures.MAPPER, clock,
                List.of(slowClaude, plain.benchmarkLeg(PaperBooks.KR_BENCH_K200), plain.benchmarkLeg(PaperBooks.KR_BENCH_MIX)));
        clock.set(kst("2026-11-30T22:30"));
        MarketRun run = new PaperMarkets(store, reader).open(KrPaperMarket.INSTANCE);

        KrStartPipeline.Result result = pipeline.run(run, kst("2026-11-30T22:30"));

        assertThat(deadlines).containsExactly(kst("2026-12-01T01:00"));
        assertThat(result.outcome()).isEqualTo(KrStartPipeline.START_POSTPONED);
        assertThat(result.record()).isTrue();
        assertThat(result.detail().get("reason").toString()).contains("기한을 넘겨 끝남").contains("2026-12-01 01:02");
        assertThat(krDecisions()).isEmpty();
        assertThat(store.orders).isEmpty();
        assertThat(store.books.get("kr_bench_k200").status()).isEqualTo(PaperBooks.NOT_STARTED);
        assertThat(store.navSeries("kr_bench_k200")).isEmpty();
    }

    @Test
    @DisplayName("출발 뒤 S+1 밤 관측치(계약 1, C2b) — 벤치마크 두 계좌가 S+1 시가(1분봉 09:01)에 체결: 069500 100% · 069500 60% → 153130 40%(현금성 마지막), 비용 칸, 그날 잠정 순자산 = 현금 + 수량 × 토스 종가")
    void benchmarksFillAtTheNextOpen() {
        store.dbNow = kst("2026-11-30T22:30");   // 주문 생성 = 출발 트랜잭션 시각
        runAt("2026-11-30T22:30");
        KrFixtures.Payload payload = new KrFixtures.Payload(NEXT);
        payload.etf("069500", kst("2026-12-01T21:57")).bar(S, 94_000.0, 94_500.0, 30_000_000)
                .bar(NEXT, 95_300.0, 95_400.0, 31_000_000).minute("OK", "09:01", 95_000.0, 380_000, "10:01", 95_100.0, 9_000);
        payload.etf("153130", kst("2026-12-01T21:57")).bar(S, 107_990.0, 108_000.0, 40_000)
                .bar(NEXT, 108_010.0, 108_020.0, 41_000).minute("OK", "09:01", 108_000.0, 2_000);
        KrFixtures.stub(reader, Datasets.SNAP_KR_PAPER_QUOTES, payload.snapshot(kst("2026-12-01T22:01")));
        MarketRun run = new PaperMarkets(store, reader, List.of(KrPaperMarket.INSTANCE)).open(KrPaperMarket.INSTANCE);
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);

        PaperLedgerService.Outcome outcome = ledger.process(run, marketData.quotes(run).orElseThrow());

        assertThat(outcome.errors()).isEmpty();
        assertThat(outcome.booksProcessed()).contains("kr_bench_k200", "kr_bench_mix");
        assertThat(store.orders.values()).filteredOn(o -> o.bookCode().startsWith("kr_bench"))
                .allSatisfy(o -> assertThat(o.status()).isEqualTo(PaperBooks.ORDER_FILLED));
        // 069500 100%: 1억 안에서 비용 포함 → 1,051주(금액 99,845,000 · 수수료 14,976 · 슬리피지 49,922), 현금 90,102.
        assertThat(store.fillsOf("kr_bench_k200")).singleElement().satisfies(f -> {
            assertThat(f.qty()).isEqualTo(1_051);
            assertThat(f.price()).isEqualTo(95_000);
            assertThat(f.priceSource()).isEqualTo("TOSS_1M_OPEN");
            assertThat(f.observationDate()).isEqualTo(NEXT);
            assertThat(f.fee()).isEqualByComparingTo("14976");
            assertThat(f.slippageCost()).isEqualByComparingTo("49922");
        });
        assertThat(store.states.get("kr_bench_k200").cash()).isEqualTo(90_102);
        // 60/40: 069500 6천만 원 안 631주(현금 40,016,037) → 153130은 그 뒤 순자산(평가 = 체결가) 99,961,037의 40% 안 369주.
        assertThat(store.fillsOf("kr_bench_mix")).extracting(f -> f.ticker() + " " + f.qty())
                .containsExactly("069500 631", "153130 369");
        assertThat(store.states.get("kr_bench_mix").cash()).isEqualTo(138_134);
        assertThat(store.navSeries("kr_bench_k200")).extracting(NavRow::tradingDate).containsExactly(S, NEXT);
        NavRow next = store.navSeries("kr_bench_k200").get(1);
        assertThat(next.nav()).as("현금 + 1,051주 × 95,400").isEqualTo(90_102 + 1_051 * 95_400.0);
        assertThat(next.pricesFinal()).as("토스 잠정가 — 금융위 확정은 C3").isFalse();
        assertThat(next.nav() / 100_000_000 - 1).as("출발가 대비 ETF 가격 변화(+0.42%)와 비용 오차 이내")
                .isCloseTo(95_400.0 / 95_000 - 1, org.assertj.core.data.Offset.offset(0.001));
    }

    @Test
    @DisplayName("출발 판정 — 한국 계좌가 모두 시작 전일 때만(한 계좌라도 운용·일시정지면 출발한 장부), 미국 묶음은 늘 아님")
    void pendingOnlyWhileEveryKoreanBookIsNotStarted() {
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, PaperFixtures.MAPPER);
        KrStartPipeline pipeline = new KrStartPipeline(store, reader, marketData, ledger, config(), PaperFixtures.MAPPER);
        assertThat(pipeline.pending(KrPaperMarket.INSTANCE)).isTrue();
        assertThat(pipeline.pending(UsPaperMarket.INSTANCE)).isFalse();
        assertThat(pipeline.pending(TestKrMarket.INSTANCE)).as("한국 묶음 그 자체일 때만").isFalse();
        store.updateBookStatus(PaperBooks.KR_BENCH_MIX, PaperBooks.PAUSED);
        assertThat(pipeline.pending(KrPaperMarket.INSTANCE)).isFalse();
        store.books.clear();
        assertThat(pipeline.pending(KrPaperMarket.INSTANCE)).as("계좌 없음").isFalse();
    }

    // ------------------------------------------------------------------ 수동 출발 단추(F1b)

    /** 출발 단추 경로(POST /api/paper/run/initial-decision?market=KR — 2단계 명세 §4-8, F1b) — 지금의 결정 작업으로. */
    private PaperDecisionController route() {
        return new PaperDecisionController(new PaperQueryService(store, marketData, reader, PaperFixtures.settings(store),
                config(), clock), job, mock(RuleBookService.class), mock(ClaudeBookService.class),
                new PaperMarkets(store, reader));
    }

    private Map<String, Object> pressAt(String kstDateTime) {
        clock.set(kst(kstDateTime));
        return route().runInitialDecision("KR", null);
    }

    @SuppressWarnings("unchecked")
    private static List<Object> decisionIds(Map<String, Object> out) {
        return ((List<Map<String, Object>>) out.get("decisions")).stream().map(d -> d.get("id")).toList();
    }

    private static void assertRefused(Runnable press, String message) {
        org.assertj.core.api.Assertions.assertThatThrownBy(press::run)
                .isInstanceOf(com.macrodash.support.InvalidRequestException.class).hasMessageContaining(message);
    }

    @Test
    @DisplayName("F1b 수동 출발 단추 — 창 안(S 22:35)에서 정기 출발과 같은 파이프라인(게이트 ②~⑥·한 트랜잭션)으로 출발: {ok, market, outcome STARTED, decisions, books, record(manual)}, 작업 기록은 STARTED 한 줄(manual:true). 다시 누르면 아무것도 하지 않고 그 출발 기록(ALREADY_STARTED — 같은 결정·같은 기록), 정기 작업도 ALREADY_DECIDED")
    void manualStartIsTheScheduledStartAndIsIdempotent() {
        Map<String, Object> out = pressAt("2026-11-30T22:35");

        assertThat(out.keySet()).containsExactly("ok", "market", "outcome", "tradingDate", "message", "decisions", "books",
                "record");
        assertThat(out).containsEntry("ok", true).containsEntry("market", "KR")
                .containsEntry("outcome", PaperDecisionJob.STARTED).containsEntry("tradingDate", "2026-11-30");
        assertThat(krDecisions()).extracting(Decision::bookCode).containsExactly("kr_rules", "kr_bench_k200", "kr_bench_mix");
        assertThat(decisionIds(out)).containsExactlyElementsOf(krDecisions().stream().map(d -> (Object) d.id()).toList());
        assertThat(((List<?>) out.get("books")).stream().map(b -> String.valueOf(((Map<?, ?>) b).get("code"))).toList())
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        JsonNode record = (JsonNode) out.get("record");
        assertThat(record.path("manual").asBoolean()).isTrue();
        assertThat(record.path("start").asBoolean()).isTrue();
        assertThat(gateStatuses(record.path("gates"))).containsExactly("② PASS", "③ PASS", "④ PASS", "⑤ PASS", "⑥ PASS");
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.STARTED);
            assertThat(run.detail().path("manual").asBoolean()).isTrue();
        });
        int orders = store.orders.size();

        Map<String, Object> again = pressAt("2026-11-30T22:40");
        assertThat(again).containsEntry("ok", true).containsEntry("outcome", PaperDecisionJob.ALREADY_STARTED)
                .containsEntry("tradingDate", "2026-11-30");
        assertThat(decisionIds(again)).isEqualTo(decisionIds(out));
        assertThat(again.get("record")).as("남아 있는 STARTED 기록 그대로").isEqualTo(krRuns().get(0).detail());
        assertThat(store.orders).hasSize(orders);
        assertThat(krRuns()).as("다시 누름은 기록하지 않음").hasSize(1);
        assertThat(runAt("2026-11-30T22:50").outcome()).isEqualTo(PaperDecisionJob.ALREADY_DECIDED);
        assertThat(pressAt("2026-12-02T12:00")).as("다음 날 낮에 눌러도 그 출발 기록")
                .containsEntry("outcome", PaperDecisionJob.ALREADY_STARTED).containsEntry("tradingDate", "2026-11-30");
    }

    @Test
    @DisplayName("F1b 수동 출발 단추는 창 밖에서 어떤 경우에도 출발을 내지 않음 — 출발일 전·결정 시각 전·출발 기한(S+1 01:00) 뒤는 400이고 기록도 남기지 않음(미룸 기록은 정기 작업이 한 번), 미룬 세션은 단추도 400")
    void manualStartOnlyInsideTheWindow() {
        sessionData(PREV, LocalDate.of(2026, 11, 26), everyCodeOn(PREV));
        assertRefused(() -> pressAt("2026-11-27T22:40"), "한국 출발일 2026-11-30 전");
        sessionData(S, PREV, everyCodeOn(S));
        assertRefused(() -> pressAt("2026-11-30T21:00"), "출발 결정 시각 2026-11-30 22:30 KST 전");
        assertRefused(() -> pressAt("2026-12-01T01:00"), "출발 결정 창(2026-11-30 22:30 KST ~ 2026-12-01 01:00 KST 전)이 지났습니다");
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).as("단추는 미룸을 기록하지 않음").isEmpty();

        assertThat(runAt("2026-12-01T01:05").outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().has("manual")).isFalse();
        });
        assertRefused(() -> pressAt("2026-12-01T01:10"), "창");
        assertThat(krRuns()).hasSize(1);
    }

    @Test
    @DisplayName("F1b 수동 출발 단추 — 자료 게이트 미달이면 400(쓰기·기다림 줄 없음), 자료가 오면 같은 창에서 출발. book·preview를 보내면 400(네 계좌 함께 — 미리보기 없음)")
    void manualStartNeedsTheGates() {
        sessionData(S, LocalDate.of(2026, 11, 26), everyCodeOn(S));
        assertRefused(() -> pressAt("2026-11-30T22:35"), "자료 게이트 미달");
        assertRefused(() -> pressAt("2026-11-30T22:35"), "④");
        assertThat(krRuns()).isEmpty();
        assertThat(krDecisions()).isEmpty();
        for (PaperDecisionController.InitialDecisionRequest body : List.of(
                new PaperDecisionController.InitialDecisionRequest(PaperBooks.KR_RULES, null),
                new PaperDecisionController.InitialDecisionRequest(null, true),
                new PaperDecisionController.InitialDecisionRequest(null, false))) {
            assertRefused(() -> route().runInitialDecision("KR", body), "book·preview 없이");
        }

        sessionData(S, PREV, everyCodeOn(S));
        assertThat(pressAt("2026-11-30T22:45")).containsEntry("outcome", PaperDecisionJob.STARTED);
    }

    @Test
    @DisplayName("F1b 수동 출발 단추의 Claude 몫은 수동 호출 문턱(상한 30 − 예약 7 = 23): 그날 23회를 썼으면 부르지 않고 네 계좌 모두 미룸(ok:false·START_POSTPONED, 기록 manual:true — 정기 출발은 23 뒤에도 부름, fourBooksStartTogether), 그 세션은 단추도 정기 작업도 다시 계획하지 않음")
    void manualStartUsesTheManualCallLimit() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        macroCards(S, kst("2026-11-30T22:25"));
        store.apiUsage.put(S, new com.macrodash.store.PaperStore.ApiUsage(S, 23, 0, 0, 0, 0));

        Map<String, Object> out = pressAt("2026-11-30T22:35");

        assertThat(out).containsEntry("ok", false).containsEntry("outcome", PaperDecisionJob.START_POSTPONED);
        assertThat((String) out.get("message")).contains("kr_claude").contains("수동 호출은 23회까지")
                .contains("apiScheduledReserve").contains("2026-12-01");
        assertThat(fake.requests).isEmpty();
        assertThat(krDecisions()).isEmpty();
        assertNotStarted(store);
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.START_POSTPONED);
            assertThat(run.detail().path("manual").asBoolean()).isTrue();
            assertThat(run.detail().path("reason").asString()).contains("정기 작업 몫 7회");
        });

        assertRefused(() -> pressAt("2026-11-30T22:40"), "이미 다음 KR 거래일로 미뤘습니다");
        assertThat(runAt("2026-11-30T22:50").outcome()).as("정기 작업도 다시 계획하지 않음(E0)")
                .isEqualTo(PaperDecisionJob.START_POSTPONED);
        assertThat(fake.requests).isEmpty();
        assertThat(krRuns()).hasSize(1);
    }

    @Test
    @DisplayName("F1b 수동 출발 단추 — 그날 12회를 썼으면 13회째로 Claude를 한 번 불러 네 계좌가 함께 출발(실제 한국 Claude 경로)")
    void manualStartStartsFourBooksUnderTheManualLimit() {
        KrClaudeFixtures.FakeAi fake = new KrClaudeFixtures.FakeAi();
        fake.answer(KrClaudeFixtures.decision(0, "관망"));
        realClaude(fake);
        macroCards(S, kst("2026-11-30T22:25"));
        store.apiUsage.put(S, new com.macrodash.store.PaperStore.ApiUsage(S, 12, 0, 0, 0, 0));

        Map<String, Object> out = pressAt("2026-11-30T22:35");

        assertThat(out).containsEntry("ok", true).containsEntry("outcome", PaperDecisionJob.STARTED);
        assertThat(krDecisions()).extracting(Decision::bookCode)
                .containsExactly("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix");
        assertThat(fake.requests).hasSize(1);
        assertThat(store.apiUsage(S).map(com.macrodash.store.PaperStore.ApiUsage::calls)).contains(13);
        for (String code : List.of("kr_rules", "kr_claude", "kr_bench_k200", "kr_bench_mix")) {
            assertThat(store.books.get(code).status()).as(code).isEqualTo(PaperBooks.ACTIVE);
        }
    }

    @Test
    @DisplayName("F1b 수동 출발 단추 — 과금 몫 없는 쓰기 오류는 정기 출발과 같은 출발 오류 기록(ERROR·start·attempt 1·manual — 그 세션 출발 오류 횟수에 셈, ok:false), 오류가 풀리면 다시 눌러 출발")
    void manualStartWriteErrorIsAStartError() {
        failShortBond.set(true);

        Map<String, Object> failed = pressAt("2026-11-30T22:35");

        assertThat(failed).containsEntry("ok", false).containsEntry("outcome", PaperDecisionJob.ERROR);
        assertThat((String) failed.get("message")).contains("시험용 주문 실패");
        assertThat(krRuns()).singleElement().satisfies(run -> {
            assertThat(run.outcome()).isEqualTo(PaperDecisionJob.ERROR);
            assertThat(run.detail().path("start").asBoolean()).isTrue();
            assertThat(run.detail().path("manual").asBoolean()).isTrue();
            assertThat(run.detail().path("attempt").asInt()).isEqualTo(1);
        });
        assertThat(KrStartPipeline.startErrors(krRuns())).isEqualTo(1);
        assertThat(krDecisions()).as("한 트랜잭션 — 되돌림").isEmpty();

        failShortBond.set(false);
        assertThat(pressAt("2026-11-30T22:40")).containsEntry("outcome", PaperDecisionJob.STARTED);
    }
}
