package com.macrodash.feature.paper;

import com.macrodash.analytics.KrxCalendar;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.PaperStore;
import com.macrodash.store.SchemaCheck;
import com.macrodash.store.StoreRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

/**
 * 한국 출발(C1c, 규칙 계좌 몫 D1b)을 실제 테스트 DB(macrodash_test)의 표로 — 출발 결정(INITIAL)·{@code NEXT_OPEN} 주문(V14 CHECK, 출처 RULE·
 * BENCHMARK)·운용 전환·1억 원 순자산 줄이 제약을 통과하는지. 가짜 저장소로는 CHECK(주문 시점·출처·결정 종류)·NUMERIC 자리를 알 수 없습니다.
 * 한국 계좌({@code kr_*})는 시작·끝에 지우고(장부는 외래키로 함께), 설정 행은 이 시험이 만들었을 때만 지웁니다. 저장본(관측치·금융위 메타·
 * 유니버스·수급·DART)은 가짜 읽기로 넣습니다(수집기 표에 쓰지 않음).
 */
class KrStartDbTest {

    private static final LocalDate S = LocalDate.of(2026, 11, 30);

    private JdbcTemplate jdbc;
    private PaperStore store;
    private boolean settingsExisted;
    private Long jobRunsFrom;

    @BeforeEach
    void setUp() {
        String url = System.getenv().getOrDefault("TEST_DATABASE_URL",
                "jdbc:postgresql://localhost:5432/macrodash_test");
        assertThat(url).as("테스트 DB만 씁니다").endsWith("_test");
        jdbc = new JdbcTemplate(new DriverManagerDataSource(url,
                System.getenv().getOrDefault("DATABASE_USER", "macro"),
                System.getenv().getOrDefault("DATABASE_PASSWORD", "macro")));
        store = new PaperStore(jdbc, MAPPER, new SchemaCheck(jdbc));
        assumeTrue(store.ready(), "테스트 DB에 paper_* 표가 없습니다 — make db-test");
        settingsExisted = store.settings().isPresent();
        if (!settingsExisted) {
            store.initSettingsIfAbsent(new PaperSettingsService(store, MAPPER).defaultsJson());
        }
        deleteKrBooks();
        Long max = jdbc.queryForObject("SELECT COALESCE(MAX(id), 0) FROM paper_job_runs", Long.class);
        jobRunsFrom = max == null ? 0 : max;
    }

    @AfterEach
    void tearDown() {
        if (jdbc == null || store == null || !store.ready()) {
            return;
        }
        deleteKrBooks();
        if (jobRunsFrom != null) {
            jdbc.update("DELETE FROM paper_job_runs WHERE job = 'kr.decision' AND id > ?", jobRunsFrom);
        }
        if (!settingsExisted) {
            jdbc.update("DELETE FROM paper_settings");
            jdbc.update("DELETE FROM paper_settings_history WHERE version = 1");
        }
    }

    private void deleteKrBooks() {
        jdbc.update("DELETE FROM paper_books WHERE code IN ('kr_rules', 'kr_claude', 'kr_claude2', 'kr_bench_k200', 'kr_bench_mix')");
    }

    @Test
    @DisplayName("S 22:30 출발 — 결정 셋(규칙·벤치마크 둘)·NEXT_OPEN 주문 아홉(RULE 여섯·BENCHMARK 셋)·운용 전환·S 순자산 1억이 실제 표의 제약을 통과하고, 다시 돌려도 한 번")
    void startRowsPassDbConstraints() {
        for (PaperBooks.Definition d : PaperBooks.KR) {
            if (PaperBooks.createdSeparately(d.code())) {
                continue;   // 한국 Claude 계좌2는 자기 출발 작업이 만듦(한국 초기화와 같게)
            }
            assertThat(store.insertBookIfAbsent(new PaperStore.Book(d.code(), d.kind(), d.label(), 100_000_000, null,
                    PaperBooks.NOT_STARTED, null, PaperStore.Book.MARKET_KR, PaperStore.Book.CURRENCY_KRW))).isTrue();
            store.upsertState(new PaperStore.BookState(d.code(), 100_000_000, 100_000_000, 0, 0, null, null, null, null));
        }
        StoreReader reader = PaperFixtures.quietReader();
        KrFixtures.stubHolidays(reader, KrFixtures.holidays(2026, 2027));
        Map<String, LocalDate> bars = new LinkedHashMap<>();
        for (String code : List.of("069500", "153130", "005930", "000660", "373220", "207940", "005380", "068270",
                "105560", "000270")) {
            bars.put(code, S);
        }
        KrFixtures.stub(reader, Datasets.SNAP_KR_PAPER_QUOTES, KrFixtures.snapshot(Datasets.SNAP_KR_PAPER_QUOTES,
                KrFixtures.quotesPayload(S, bars), ZonedDateTime.of(LocalDateTime.parse("2026-11-30T21:57"),
                        KrxCalendar.SEOUL).toInstant()));
        KrFixtures.stub(reader, Datasets.SNAP_FSC_PRICES_META, KrFixtures.snapshot(Datasets.SNAP_FSC_PRICES_META,
                KrFixtures.fscMeta(LocalDate.of(2026, 11, 27)), null));
        StoreRepository repository = mock(StoreRepository.class);
        KrRulesFixtures.standardThrough(S, LocalDate.of(2026, 11, 26), LocalDate.of(2026, 11, 27)).install(repository, reader);
        PaperMarketData marketData = new PaperMarketData(reader, repository);
        PaperLedgerService ledger = new PaperLedgerService(store, marketData, MAPPER);
        PaperConfig config = new PaperConfig(true, PaperFixtures.FRI, 100_000, S, PaperConfig.DEFAULT_KR_INITIAL_CASH);
        Clock night = Clock.fixed(ZonedDateTime.of(LocalDateTime.parse("2026-11-30T22:31"), KrxCalendar.SEOUL)
                .toInstant(), ZoneOffset.UTC);
        PaperDecisionJob job = new PaperDecisionJob(store, reader, marketData, ledger, mock(PaperSelectionService.class),
                mock(RuleBookService.class), mock(ClaudeBookService.class), new PaperSettingsService(store, MAPPER), config,
                MAPPER, night);

        assertThat(job.run(KrPaperMarket.INSTANCE).outcome()).isEqualTo(PaperDecisionJob.STARTED);
        assertThat(job.run(KrPaperMarket.INSTANCE).outcome()).isEqualTo(PaperDecisionJob.ALREADY_DECIDED);

        assertThat(jdbc.queryForList("SELECT book_code || ' ' || kind || ' ' || status || ' ' || as_of_trading_date "
                + "|| ' ' || target_exposure_pct::text || ' ' || prices_final FROM paper_decisions "
                + "WHERE book_code LIKE 'kr\\_%' ORDER BY book_code", String.class)).containsExactly(
                "kr_bench_k200 INITIAL OK 2026-11-30 100.0000 false",
                "kr_bench_mix INITIAL OK 2026-11-30 100.0000 false",
                "kr_rules INITIAL OK 2026-11-30 33.3333 false");
        assertThat(jdbc.queryForObject("SELECT selection_as_of::text || ' ' || (response->>'cycleDate') FROM paper_decisions "
                + "WHERE book_code = 'kr_rules'", String.class)).as("출발 = 그 주기의 매수 결정(K33)").isEqualTo("2026-11-30 2026-11-02");
        assertThat(jdbc.queryForList("SELECT book_code || ' ' || ticker || ' ' || timing || ' ' || source || ' ' || status "
                + "|| ' ' || target_weight_pct::text || ' ' || as_of_trading_date || ' ' || expires_on "
                + "FROM paper_orders WHERE book_code LIKE 'kr\\_%' ORDER BY book_code, ticker", String.class))
                .containsExactly(
                        "kr_bench_k200 069500 NEXT_OPEN BENCHMARK PENDING 100.0000 2026-11-30 2026-12-03",
                        "kr_bench_mix 069500 NEXT_OPEN BENCHMARK PENDING 60.0000 2026-11-30 2026-12-03",
                        "kr_bench_mix 153130 NEXT_OPEN BENCHMARK PENDING 40.0000 2026-11-30 2026-12-03",
                        "kr_rules 000270 NEXT_OPEN RULE PENDING 6.6667 2026-11-30 2026-12-03",
                        "kr_rules 000660 NEXT_OPEN RULE PENDING 6.6667 2026-11-30 2026-12-03",
                        "kr_rules 005380 NEXT_OPEN RULE PENDING 6.6667 2026-11-30 2026-12-03",
                        "kr_rules 005930 NEXT_OPEN RULE PENDING 6.6667 2026-11-30 2026-12-03",
                        "kr_rules 105560 NEXT_OPEN RULE PENDING 6.6667 2026-11-30 2026-12-03",
                        "kr_rules 153130 NEXT_OPEN RULE PENDING 66.1448 2026-11-30 2026-12-03");
        assertThat(jdbc.queryForList("SELECT code || ' ' || status || ' ' || COALESCE(started_on::text, '-') "
                + "FROM paper_books WHERE code LIKE 'kr\\_%' ORDER BY code", String.class)).containsExactly(
                "kr_bench_k200 ACTIVE 2026-11-30", "kr_bench_mix ACTIVE 2026-11-30", "kr_claude NOT_STARTED -",
                "kr_rules ACTIVE 2026-11-30");
        assertThat(jdbc.queryForList("SELECT book_code || ' ' || trading_date || ' ' || nav::text || ' ' || prices_final "
                + "FROM paper_nav_daily WHERE book_code LIKE 'kr\\_%' ORDER BY book_code", String.class))
                .containsExactly("kr_bench_k200 2026-11-30 100000000.0000 true",
                        "kr_bench_mix 2026-11-30 100000000.0000 true", "kr_rules 2026-11-30 100000000.0000 true");
        assertThat(jdbc.queryForList("SELECT outcome FROM paper_job_runs WHERE job = 'kr.decision' AND id > ?",
                String.class, jobRunsFrom)).isEqualTo(List.of(PaperDecisionJob.STARTED));
    }

    // ------------------------------------------------------------------ QA-1048: 운영 줄 한 번 고치기(V49)
    private static final LocalDate KR_START_DAY = LocalDate.of(2026, 10, 30);

    private void startedBook(String code) {
        PaperBooks.Definition d = PaperBooks.KR.stream().filter(def -> def.code().equals(code)).findFirst().orElseThrow();
        store.insertBookIfAbsent(new PaperStore.Book(code, d.kind(), d.label(), 100_000_000, KR_START_DAY, PaperBooks.ACTIVE, null,
                PaperStore.Book.MARKET_KR, PaperStore.Book.CURRENCY_KRW));
    }

    /** 출발일 사후 체결 매수 한 건 — 유출 = gross + fee + slippage(세금 0). */
    private void startFill(String code, String ticker, double gross, String fee, String slippage) {
        long order = store.insertOrder(new PaperStore.Order(0, code, null, ticker, PaperBooks.BUY, null, 10.0, null,
                "BACKFILL", "RULE", PaperBooks.ORDER_FILLED, null, null, KR_START_DAY, null, null, null));
        store.insertFill(new PaperStore.Fill(0, order, code, ticker, PaperBooks.BUY, 1, gross, gross, 0, gross,
                java.time.Instant.parse("2026-10-30T06:30:00Z"), KR_START_DAY,
                "TOSS_DAILY", true, null, new java.math.BigDecimal(fee), java.math.BigDecimal.ZERO, new java.math.BigDecimal(slippage)));
    }

    private static PaperStore.NavRow allCash(String code, LocalDate day) {
        return new PaperStore.NavRow(code, day, 100_000_000, 100_000_000, 0, 0, true);
    }

    // 수정 전 실패: 마이그레이션 파일이 없음(V49).
    @Test
    @DisplayName("QA-1048: V49는 '전액 현금·확정'으로 남은 2026-10-30 출발일 줄을 그 계좌의 사후 체결 유출 합이 맞을 때만 고친다 — 체결이 다르거나 없는 계좌·이미 다른 값인 줄·다른 날 줄은 그대로, 두 번 실행해도 같음")
    void v49RepairsStaleStartNavRows() throws Exception {
        java.nio.file.Path file = java.nio.file.Path.of("../db/migrations/V49__paper_kr_start_nav_repair.sql");
        LocalDate next = LocalDate.of(2026, 11, 2);
        // kr_claude: 묵은 줄 + 운영과 같은 유출 합(51,691,733 — 체결 둘) → 고침. 다음 날 줄은 그대로.
        startedBook("kr_claude");
        store.upsertNav(allCash("kr_claude", KR_START_DAY));
        store.upsertNav(new PaperStore.NavRow("kr_claude", next, 100_183_887, 48_308_267, 51_875_620, 51.7804, true));
        startFill("kr_claude", "005930", 21_736_400, "3260", "10868");
        startFill("kr_claude", "153130", 29_921_760, "4486", "14959");
        // kr_rules: 묵은 줄이지만 체결의 유출 합이 다름(다른 DB) → 그대로.
        startedBook("kr_rules");
        store.upsertNav(allCash("kr_rules", KR_START_DAY));
        startFill("kr_rules", "005930", 98_000_000, "14700", "49000");
        // kr_bench_k200: 유출 합은 맞지만 줄이 이미 다른 값(다시 쓰인 줄) → 그대로.
        startedBook("kr_bench_k200");
        store.upsertNav(new PaperStore.NavRow("kr_bench_k200", KR_START_DAY, 99_935_078, 55_078, 99_880_000, 99.9449, false));
        startFill("kr_bench_k200", "069500", 99_880_000, "14982", "49940");
        // kr_bench_mix: 묵은 줄, 체결 없음(다시 출발시키지 않은 DB) → 그대로.
        startedBook("kr_bench_mix");
        store.upsertNav(allCash("kr_bench_mix", KR_START_DAY));

        String sql = java.nio.file.Files.readString(file);
        jdbc.execute(sql);
        jdbc.execute(sql);

        assertThat(store.navRow("kr_claude", KR_START_DAY)).contains(
                new PaperStore.NavRow("kr_claude", KR_START_DAY, 100_093_277, 48_308_267, 51_785_010, 51.7368, true));
        assertThat(store.navRow("kr_claude", next).orElseThrow().nav()).as("다른 날 줄").isEqualTo(100_183_887);
        assertThat(store.navRow("kr_rules", KR_START_DAY)).as("체결이 다른 DB").contains(allCash("kr_rules", KR_START_DAY));
        assertThat(store.navRow("kr_bench_k200", KR_START_DAY).orElseThrow()).as("이미 다른 값인 줄").satisfies(row -> {
            assertThat(row.nav()).isEqualTo(99_935_078);
            assertThat(row.pricesFinal()).isFalse();
        });
        assertThat(store.navRow("kr_bench_mix", KR_START_DAY)).as("체결 없음").contains(allCash("kr_bench_mix", KR_START_DAY));
    }
}
