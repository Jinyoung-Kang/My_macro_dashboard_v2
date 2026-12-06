package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.read.StoreReader;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.StartPrice;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Params;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 모의 매매 관리 — 초기화(네 책 + 벤치마크 사후 체결)·일시정지/재개·초기화(리셋). 명세 L1·L2·L11.
 *
 * <p><b>초기화는 멱등입니다.</b> 이미 있는 책·설정은 그대로 두고 없는 것만 만듭니다. 벤치마크 두 책은 출발일
 * ({@code dashboard.paper.start-date}, 2026-10-23) 종가로 <b>사후 체결</b>합니다 — 그날 종가가 아직 없으면(수집 전) 그 책은
 * 시작하지 않고 결과에 사유를 남깁니다. 다시 누르면 그때 체결합니다. 규칙·Claude 책은 현금만 든 '시작 전' 책으로 만듭니다
 * (시작은 단계 2·3의 초기 결정, 명세 L2).
 *
 * <p><b>출발일 종가는 한 번 얼립니다</b>({@code paper_start_prices}). 처음 초기화할 때 관측치 유니버스 전체의 출발일 종가를
 * 넣어 두고, 사후 체결(지금은 벤치마크, 뒤 단계에서는 규칙·Claude 책)과 리셋 뒤 다시 사후 체결은 모두 그 값({@link #startClose})을
 * 씁니다. 수집기는 이력·관측치를 수정주가({@code auto_adjust=True})로 받아서, 출발일 뒤 배당락이 지나면 출발일 '종가'가 낮게
 * 다시 쓰입니다 — 그 값으로 늦게 사면 주식 수가 늘어 배당이 장부 수익률에 섞이고(장부는 가격 수익률, 한계 문구 3), 리셋할 때마다
 * 출발점이 달라져 다른 책과의 비교 기준(bench_spy)이 틀어집니다.
 *
 * <p>사후 체결의 시각 규칙(룩어헤드 기록이 거꾸로 보이지 않게): 주문 생성 = 출발일 마감 1초 전, 기준 거래일 = 그 전 거래일,
 * 체결 관측 시각 = 출발일 마감(16:00 ET), {@code is_backfill = true}. 상태의 멱등 키도 그 마감 시각으로 두어, 출발일 전에 수집한
 * 저장본이 나중에 처리되며 장부를 과거 가격으로 되돌리지 않게 합니다.
 *
 * <p>장부를 바꾸는 일은 관측치 처리와 겹치지 않게 {@link PaperLedgerService#exclusively} 안에서 합니다.
 *
 * <p><b>시장 문맥</b>(2단계 명세 §9 A6): 초기화는 시장 묶음({@link PaperMarket})을 받아 그 시장 책 정의로 책을 만들고 책 행에 그
 * 시장·통화를 적으며, 실패로 기억해 둔 관측치도 그 시장 것만 지웁니다. 출발일 종가 얼리기와 벤치마크 사후 체결은 미국 묶음의
 * 달력·확정 지연·관측치로 하는 미국 전용 일입니다(한국은 출발일 사후 체결·{@code paper_start_prices}가 없음, 명세 K28). 초기 현금·
 * 출발일은 시장마다 따로라 {@link #init(PaperMarket)}는 미국만 받고, 한국은 {@link #initKr}입니다. 계좌 하나의 리셋은 그 책의 시장 기억만
 * 지우고, 벤치마크 다시 사후 체결은 미국 책만 합니다. 시장을 받지 않는 옛 시그니처는 미국입니다.
 *
 * <p><b>한국 초기화</b>({@link #initKr}, 2단계 명세 §4-13·K38 — C1c): 출발일 {@code dashboard.paper.kr.start-date}가 있어야 하고, 그 날을
 * 조용히 읽은 공휴일 저장본 + 그 실행의 설정 판으로 만든 {@code KrxCalendar}로 검사합니다(거래일 · 달력이 그해를 앎 · 처음 만들 때는 그날
 * 출발 기한 S+1 01:00 전). 통과하면 한 트랜잭션으로 설정 행에 없는 {@code kr.*} 키를 기본값으로 채워 판을 한 번 올리고
 * ({@link PaperSettingsService#ensureKrDefaults}) 한국 네 계좌를 현금 1억 원({@code dashboard.paper.kr.initial-cash})의 '시작 전'으로
 * 만듭니다. 몇 번 불러도 같고(있는 책·키는 그대로), 사후 체결·출발일 종가 얼리기는 없습니다(K28 — 출발은 S 22:30 결정 작업이 S+1 시가
 * 주문으로). 그 HTTP 경로({@code POST /api/paper/init?market=KR})는 F1입니다.
 */
@Service
public class PaperAdminService {

    private static final Logger log = LoggerFactory.getLogger(PaperAdminService.class);

    /**
     * 초기화 결과.
     *
     * @param startPricesCaptured 이번에 새로 얼린 출발일 종가 수(이미 얼린 종목은 세지 않음)
     */
    public record InitResult(boolean settingsCreated, List<String> created, List<String> backfilled,
                             List<Map<String, String>> skipped, int startPricesCaptured) {
    }

    /**
     * 한국 초기화 결과({@link #initKr}).
     *
     * @param startDate           한국 출발일 S(배포 설정)
     * @param settingsCreated     설정 행을 이번에 만들었나(만들었으면 한국 묶음이 처음부터 들어 있어 키를 따로 채우지 않음)
     * @param settingsVersion     초기화 뒤 설정 판
     * @param settingsKeysWritten 이번에 기본값으로 채운 한국 키 — 비었으면 판을 올리지 않음
     * @param created             이번에 새로 만든 한국 계좌(정의 순)
     */
    public record KrInitResult(LocalDate startDate, boolean settingsCreated, int settingsVersion,
                               List<String> settingsKeysWritten, List<String> created) {

        public KrInitResult {
            settingsKeysWritten = List.copyOf(settingsKeysWritten);
            created = List.copyOf(created);
        }
    }

    /** 일시정지/재개 결과. */
    public record StatusChange(String code, String status, int cancelledOrders) {
    }

    /** 리셋 결과. 벤치마크를 다시 사후 체결하지 못했으면 그 사유. */
    public record ResetResult(String code, boolean backfilled, String skippedReason) {
    }

    /** 미처리 기업행위 보류를 푼 결과 — 시장, 종목, 풀린 계좌와 그 계좌에 걸려 있던 사유(계좌 코드 순). */
    public record CorpHoldRelease(String market, String ticker, List<ReleasedHold> released) {
        public CorpHoldRelease {
            released = List.copyOf(released);
        }
    }

    /** 보류가 풀린 계좌 하나 — 계좌 코드와 걸려 있던 사유(머리 = 걸린 날). */
    public record ReleasedHold(String book, String reason) {
    }

    private final PaperStore store;
    private final PaperMarketData marketData;
    private final StoreReader reader;
    private final PaperSettingsService settings;
    private final PaperLedgerService ledger;
    private final PaperConfig config;
    private final ObjectMapper mapper;
    private final Clock clock;
    /** 계좌 행의 시장 코드로 시장 묶음을 찾는 목록(리셋 — 그 책 시장의 기억만 지움). */
    private final PaperMarkets markets;
    /** 출발일 종가로 다시 출발(사용자 결정 2026-11-02 — {@link StartCloseRestart}). */
    private final StartCloseRestart restart;
    /** 미국 체결 비용의 과거 소급(ADR 0030 — {@link UsCostBackfill}). */
    private final UsCostBackfill costBackfill;
    /** 출발일 종가·벤치마크 사후 체결·옛 시그니처의 시장(클래스 설명). */
    private static final PaperMarket US = UsPaperMarket.INSTANCE;

    @Autowired
    PaperAdminService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperLedgerService ledger, PaperConfig config, ObjectMapper mapper, PaperMarkets markets) {
        this(store, marketData, reader, settings, ledger, config, mapper, Clock.systemUTC(), markets);
    }

    /** 테스트용 — 시계를 움직입니다(시장 목록은 운영 목록). */
    PaperAdminService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperLedgerService ledger, PaperConfig config, ObjectMapper mapper, Clock clock) {
        this(store, marketData, reader, settings, ledger, config, mapper, clock, new PaperMarkets(store, reader));
    }

    private PaperAdminService(PaperStore store, PaperMarketData marketData, StoreReader reader,
                              PaperSettingsService settings, PaperLedgerService ledger, PaperConfig config,
                              ObjectMapper mapper, Clock clock, PaperMarkets markets) {
        this.markets = markets;
        this.restart = new StartCloseRestart(store, marketData, reader, ledger, mapper, markets);
        this.store = store;
        this.marketData = marketData;
        this.reader = reader;
        this.settings = settings;
        this.ledger = ledger;
        this.config = config;
        this.mapper = mapper;
        this.clock = clock;
        this.costBackfill = new UsCostBackfill(store, ledger, mapper, clock);
    }

    /**
     * 네 책·상태·설정 행을 만들고, 출발일 종가를 얼리고, 벤치마크를 사후 체결합니다(클래스 설명). 이미 시작한 벤치마크는
     * 다시 사지 않습니다. 몇 번을 불러도 됩니다 — 종가가 없어 건너뛴 벤치마크는 다시 부를 때 체결합니다.
     *
     * @throws IllegalStateException 테이블이 없을 때(부르는 쪽이 {@link PaperStore#ready()}를 먼저 봄)
     */
    public InitResult init() {
        return init(US);
    }

    /**
     * 그 시장의 초기화(클래스 설명의 시장 문맥) — 그 시장 책 정의로 책을 만들고 책 행에 그 시장·통화를 적습니다.
     *
     * @throws IllegalArgumentException 미국 밖 시장(출발일·초기 현금·출발 방식이 달라 한국은 {@link #initKr})
     */
    InitResult init(PaperMarket market) {
        if (market.definition() != US) {
            throw new IllegalArgumentException(market.code() + " 시장 초기화는 이 경로가 아닙니다 — 한국은 initKr(출발일 "
                    + "dashboard.paper.kr.start-date, 사후 체결 없음 — 2단계 명세 K28)");
        }
        requireReady();
        // 이미 있는 책은 아래에서 다시 넣지 않으므로(이름도 그대로), 옛 이름이면 여기서 맞춥니다.
        reconcileLabels();
        // 초기화로 원인이 풀렸을 수 있으니, 실패로 기억해 둔 그 시장 관측치도 다음 처리에서 다시 시도합니다.
        ledger.forgetFailures(market);
        return ledger.exclusively(() -> {
            boolean settingsCreated = settings.ensureInitialized();
            int captured = captureStartPrices();
            PaperSettings current = settings.current(market).settings();
            List<String> created = new ArrayList<>();
            List<String> backfilled = new ArrayList<>();
            List<Map<String, String>> skipped = new ArrayList<>();
            for (PaperBooks.Definition definition : market.books()) {
                boolean inserted = store.atomically(() -> {
                    boolean fresh = store.insertBookIfAbsent(new Book(definition.code(), definition.kind(),
                            definition.label(), config.initialCash(), null, PaperBooks.NOT_STARTED, null,
                            market.code(), market.currency()));
                    if (store.state(definition.code()).isEmpty()) {
                        store.upsertState(cashOnly(definition.code(), config.initialCash()));
                    }
                    return fresh;
                });
                if (inserted) {
                    created.add(definition.code());
                }
                if (!definition.benchmark()) {
                    continue;
                }
                Book book = store.book(definition.code()).orElseThrow();
                if (!PaperBooks.NOT_STARTED.equals(book.status())) {
                    continue;   // 이미 사후 체결함(또는 운용·일시정지 중) — 다시 사지 않습니다
                }
                Optional<String> reason = backfill(book, definition, current);
                if (reason.isEmpty()) {
                    backfilled.add(definition.code());
                } else {
                    Map<String, String> skip = new LinkedHashMap<>();
                    skip.put("code", definition.code());
                    skip.put("reason", reason.get());
                    skipped.add(skip);
                }
            }
            return new InitResult(settingsCreated, created, backfilled, skipped, captured);
        });
    }

    // ------------------------------------------------------------------ 한국 초기화
    /**
     * 한국 초기화(클래스 설명 '한국 초기화'). 출발일을 검사한 뒤 설정 행의 {@code kr.*} 기본값과 한국 네 계좌를 한 트랜잭션으로 만듭니다.
     *
     * @throws InvalidRequestException 출발일이 비었음({@link PaperConfig#KR_START_MISSING}) · 출발일의 해를 달력이 모름('달력 없음') ·
     *                                 출발일이 KRX 거래일이 아님 · (한국 계좌를 처음 만들 때) 출발일의 출발 기한이 이미 지남
     */
    public KrInitResult initKr() {
        requireReady();
        if (!config.krStartConfigured()) {
            throw new InvalidRequestException(PaperConfig.KR_START_MISSING);
        }
        LocalDate start = config.krStartDate();
        // 출발일 검사는 이 실행의 달력 한 벌로 — 조용히 읽은 공휴일 저장본 + 지금 설정 판의 임시휴장(PaperMarkets#open).
        MarketRun run = markets.open(KrPaperMarket.INSTANCE);
        boolean fresh = store.books(run.code()).isEmpty();
        requireKrStart(run, start, fresh);
        ledger.forgetFailures(run);
        return ledger.exclusively(() -> store.atomically(() -> {
            boolean settingsCreated = settings.ensureInitialized();
            PaperSettingsService.KrDefaults defaults = settings.ensureKrDefaults();
            double cash = config.krInitialCash().doubleValue();
            List<String> created = new ArrayList<>();
            for (PaperBooks.Definition definition : run.books()) {
                if (PaperBooks.createdSeparately(definition.code())) {
                    continue;   // 한국 Claude 계좌2는 자기 출발 작업이 만듭니다(사용자 결정 2026-11-02 — 네 계좌 출발과 따로)
                }
                if (store.insertBookIfAbsent(new Book(definition.code(), definition.kind(), definition.label(), cash,
                        null, PaperBooks.NOT_STARTED, null, run.code(), run.currency()))) {
                    created.add(definition.code());
                }
                if (store.state(definition.code()).isEmpty()) {
                    store.upsertState(cashOnly(definition.code(), cash));
                }
            }
            if (!created.isEmpty() || !defaults.written().isEmpty()) {
                log.info("모의 매매 한국 초기화: 출발일 {} · 새 계좌 {} · 설정 v{}(한국 키 {}개 채움)", start, created,
                        defaults.version(), defaults.written().size());
            }
            return new KrInitResult(start, settingsCreated, defaults.version(), defaults.written(), created);
        }));
    }

    /**
     * 한국 출발일 S 검사(클래스 설명) — 그 실행의 달력이 S의 해를 알고, S가 KRX 거래일이고, 계좌를 처음 만들 때는 S의 출발 기한
     * ({@link KrPaperMarket#decisionWindow} — 기본 S+1 01:00)이 아직 지나지 않았어야 합니다. 이미 계좌가 있으면(다시 누름) 기한은 보지
     * 않습니다 — 기한이 지난 출발은 결정 작업이 다음 KR 거래일로 미룹니다(§4-8).
     */
    private void requireKrStart(MarketRun run, LocalDate start, boolean fresh) {
        boolean trading;
        try {
            trading = run.calendar().isTradingDay(start);
        } catch (CalendarUnavailableException e) {
            throw new InvalidRequestException("한국 출발일 " + start + "을 확인할 수 없습니다 — " + e.getMessage());
        }
        if (!trading) {
            throw new InvalidRequestException("한국 출발일 " + start + "은 KRX 거래일이 아닙니다(주말·공휴일·연말휴장·임시휴장) — "
                    + ".env PAPER_KR_START_DATE를 거래일로 바꾸고 백엔드를 다시 띄우세요");
        }
        if (fresh) {
            Instant deadline = KrPaperMarket.decisionWindow(run, run.settingsBody(), start).deadline();
            if (!clock.instant().isBefore(deadline)) {
                throw new InvalidRequestException("한국 출발일 " + start + "의 출발 기한(" + Kst.stamp(deadline) + ")이 이미 "
                        + "지났습니다 — .env PAPER_KR_START_DATE를 앞으로의 KRX 거래일로 바꾸고 백엔드를 다시 띄우세요");
            }
        }
    }

    // ------------------------------------------------------------------ 화면 이름
    /**
     * 책 이름을 지금 정의({@link PaperBooks#ALL})로 맞춥니다 — 행 이름이 옛 이름({@link PaperBooks#LEGACY_LABELS}의 그 코드 목록 가운데 하나) 그대로일 때만.
     * 이름은 처음 초기화 때 행에 들어가고 그 뒤로는 다시 쓰지 않아서, 화면 이름을 바꿔도 이미 만든 장부는 옛 이름을 계속 보였습니다.
     * 조건부 UPDATE라 몇 번 불러도 같고, 손으로 고친 이름은 건드리지 않습니다. 장부 숫자가 아니라 이름 한 칸이라 관측치 처리와
     * 겹쳐도 됩니다(exclusively 밖). 스키마 파일로 고치지 않는 까닭: paper_books는 백엔드가 쓰는 표이고(ADR 0008) 이름은 이 정의가 정합니다.
     *
     * @return 이번에 이름을 바꾼 책 코드(정의 순)
     */
    public List<String> reconcileLabels() {
        requireReady();
        List<String> renamed = new ArrayList<>();
        List<PaperBooks.Definition> definitions = new ArrayList<>(PaperBooks.ALL);
        definitions.addAll(PaperBooks.KR);
        for (PaperBooks.Definition definition : definitions) {
            for (String legacy : PaperBooks.LEGACY_LABELS.getOrDefault(definition.code(), List.of())) {
                // 행 이름은 하나라 많아야 한 번 바뀝니다 — 바꾼 뒤의 옛 이름은 더 보지 않습니다.
                if (!legacy.equals(definition.label()) && store.relabelBook(definition.code(), legacy, definition.label())) {
                    renamed.add(definition.code());
                    break;
                }
            }
        }
        return renamed;
    }

    /**
     * 기동 때 한 번 이름을 맞춥니다. 운영 장부는 이미 초기화돼 있어 초기화를 다시 누를 일이 없으므로, 기동이 옛 이름을 고치는 자리입니다.
     * 테이블이 아직 없으면(스키마 적용 전) 건너뜁니다 — 그때는 옛 이름의 행도 없고, 다음 기동·초기화가 맞춥니다. 실패해도 기동은 막지 않습니다.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void reconcileLabelsOnStartup() {
        try {
            if (!store.ready()) {
                return;
            }
            List<String> renamed = reconcileLabels();
            if (!renamed.isEmpty()) {
                log.info("모의 매매 책 이름을 지금 정의로 맞췄습니다: {}", renamed);
            }
        } catch (RuntimeException e) {
            log.warn("모의 매매 책 이름 맞추기 실패 — 다음 기동·초기화 때 다시 합니다: {}", e.toString());
        }
    }

    // ------------------------------------------------------------------ 출발일 종가
    /**
     * 출발일 종가를 초기화와 상관없이 미리 얼려 둡니다(정기 실행, 30분마다 — 이미 얼린 종목은 묻지 않으므로 싼 작업).
     *
     * <p>얼리는 시점이 '처음 초기화를 누를 때'뿐이면, 그 전에 배당락이 지난 종목(SHY는 매달 초)은 수정주가로 낮아진 값이
     * 얼려집니다(단계 1 재검증). 출발일 마감 15분 뒤 확정 종가가 들어오는 대로 얼려 두면 그 창이 거의 없어집니다.
     * 꺼져 있거나 테이블이 없으면 아무것도 하지 않고, 실패해도 다음 주기에 다시 합니다.
     */
    @Scheduled(initialDelayString = "${dashboard.paper.start-price-initial-delay-ms:120000}",
            fixedDelayString = "${dashboard.paper.start-price-interval-ms:1800000}")
    public void scheduledCaptureStartPrices() {
        if (!config.enabled() || !store.ready()) {
            return;
        }
        try {
            int captured = ledger.exclusively(this::captureStartPrices);
            if (captured > 0) {
                log.info("모의 매매 출발일({}) 종가 {}종목을 얼렸습니다", config.startDate(), captured);
            }
        } catch (RuntimeException e) {
            log.warn("출발일 종가 얼리기 실패 — 다음 주기에 다시 시도합니다: {}", e.toString());
        }
    }

    /**
     * 관측치 유니버스 전체(관측치 저장본의 종목 + 벤치마크 종목)의 출발일 종가를 아직 없는 종목만 얼립니다(클래스 설명).
     * 출발일 마감 15분 전이면 아무것도 하지 않습니다(그날 값은 아직 장중 값). 종가를 찾지 못한 종목은 건너뛰고, 다음
     * 초기화나 {@link #startClose}가 다시 찾습니다.
     *
     * @return 이번에 새로 얼린 종목 수
     */
    int captureStartPrices() {
        LocalDate start = config.startDate();
        if (clock.instant().isBefore(US.calendar().closeInstant(start).plus(PaperMarketData.FINAL_DELAY))) {
            return 0;
        }
        Set<String> universe = new TreeSet<>();
        reader.quietly(() -> marketData.quotes(US)).ifPresent(quotes -> universe.addAll(quotes.bars().keySet()));
        US.books().forEach(definition -> universe.addAll(definition.weights().keySet()));
        for (StartPrice frozen : store.startPrices()) {
            if (start.equals(frozen.tradingDate())) {
                universe.remove(frozen.ticker());
            }
        }
        if (universe.isEmpty()) {
            return 0;
        }
        Map<String, PaperMarketData.SourcedClose> found =
                reader.quietly(() -> marketData.sourcedClosesOn(universe, start));
        if (found == null || found.isEmpty()) {
            return 0;
        }
        return store.atomically(() -> {
            int inserted = 0;
            for (Map.Entry<String, PaperMarketData.SourcedClose> entry : found.entrySet()) {
                if (store.insertStartPriceIfAbsent(new StartPrice(entry.getKey(), start, entry.getValue().close(),
                        entry.getValue().source(), null))) {
                    inserted++;
                }
            }
            return inserted;
        });
    }

    /**
     * 출발일 종가 — 얼려 둔 값이 있으면 그것, 없으면 지금 찾아 얼린 뒤 그 값(클래스 설명). 사후 체결은 모두 이 값을 씁니다
     * (벤치마크, 뒤 단계의 규칙·Claude 책). 얼린 값을 저장 열(NUMERIC(18,6))에서 다시 읽어 돌려주므로 처음 체결과 리셋 뒤
     * 체결이 같은 숫자입니다. 화면 요청에서 불려도 수집을 깨우거나 기다리지 않습니다.
     *
     * @return 찾지 못했으면(수집 전) empty
     */
    public Optional<PaperMarketData.SourcedClose> startClose(String ticker) {
        LocalDate start = config.startDate();
        Optional<PaperMarketData.SourcedClose> frozen = frozenStartClose(ticker, start);
        if (frozen.isPresent()) {
            return frozen;
        }
        Optional<PaperMarketData.SourcedClose> found = reader.quietly(() -> marketData.sourcedCloseOn(ticker, start));
        if (found == null || found.isEmpty()) {
            return Optional.empty();
        }
        store.insertStartPriceIfAbsent(new StartPrice(ticker, start, found.get().close(), found.get().source(), null));
        return frozenStartClose(ticker, start).or(() -> found);
    }

    private Optional<PaperMarketData.SourcedClose> frozenStartClose(String ticker, LocalDate start) {
        return store.startPrice(ticker).filter(p -> start.equals(p.tradingDate()))
                .map(p -> new PaperMarketData.SourcedClose(p.close(), p.source()));
    }

    /**
     * 책을 운용(ACTIVE)·일시정지(PAUSED)로 바꿉니다. 일시정지하면 체결 전 주문(PENDING·PROPOSED)을 모두 취소합니다 —
     * 재개했을 때 며칠 묵은 주문이 그날 가격으로 체결되지 않게.
     *
     * @throws InvalidRequestException 없는 책, ACTIVE·PAUSED 밖의 값, 시작 전 책(시작은 단계 2·3의 초기 결정이 함)
     */
    public StatusChange setStatus(String code, String status) {
        requireReady();
        String target = Params.oneOf("status", status, List.of(PaperBooks.ACTIVE, PaperBooks.PAUSED));
        return ledger.exclusively(() -> store.atomically(() -> {
            Book book = existing(code);
            if (PaperBooks.NOT_STARTED.equals(book.status())) {
                throw new InvalidRequestException("시작 전 계좌(" + code + ")는 운용·일시정지를 바꿀 수 없습니다. "
                        + "규칙·Claude 계좌는 개요의 '규칙 계좌 시작'·'Claude 계좌 시작'(초기 결정)으로 시작합니다.");
            }
            int cancelled = 0;
            if (PaperBooks.PAUSED.equals(target)) {
                markPausedIntradayStops(book);
                cancelled = store.cancelPendingOrders(code);
            }
            store.updateBookStatus(code, target);
            return new StatusChange(code, target, cancelled);
        }));
    }

    /**
     * 일시정지 때 그 책의 되감는 중인 장중 기록 STOP(ADR 0045 — 근거 {@code intradayFill.mode = ON}이고 체결일이 마지막 처리 세션보다 뒤)에 {@code pausedAt}을
     * 남깁니다. 밤 일괄에서는 이 일시정지가 그 STOP을 취소했을 것이므로, 실제 계좌·ISA 공개 창({@link PaperMirrorService})이 그 STOP을 대기로 되감지 않고 보유·
     * 현금만 되감습니다(다시 운용으로 바꿔도 밤 일괄의 STOP은 취소된 그대로). 한국 책이 아니면 아무것도 하지 않습니다. 달력이 마지막 처리 세션을 모르면
     * 그 책의 장중 기록 STOP 모두에 남깁니다(되감는 중이 아닌 행의 표시는 읽는 쪽이 보지 않음).
     */
    private void markPausedIntradayStops(Book book) {
        if (!Book.MARKET_KR.equals(book.market())) {
            return;
        }
        LocalDate processed = null;
        BookState state = store.state(book.code()).orElse(null);
        if (state != null && state.lastProcessedCollectedAt() != null) {
            try {
                processed = KrPaperMarket.targetSession(state.lastProcessedCollectedAt(), markets.open(KrPaperMarket.INSTANCE).calendar());
            } catch (com.macrodash.analytics.CalendarUnavailableException e) {
                processed = null;
            }
        }
        for (PaperStore.OrderFill rec : store.intradayRecordedStops(book.code(), processed)) {
            JsonNode fill = rec.order().reason().get(KrIntradayFill.FIELD);
            if (fill == null || !fill.isObject() || fill.hasNonNull(KrIntradayFill.PAUSED_AT)) {
                continue;
            }
            tools.jackson.databind.node.ObjectNode reason = (tools.jackson.databind.node.ObjectNode) rec.order().reason().deepCopy();
            ((tools.jackson.databind.node.ObjectNode) reason.get(KrIntradayFill.FIELD)).put(KrIntradayFill.PAUSED_AT, clock.instant().toString());
            store.updateOrderReason(rec.order().id(), reason);
        }
    }

    /**
     * 책 하나의 장부를 비우고 처음 상태로 되돌립니다(L11). 확인 문구로 책 코드를 그대로 받아야 합니다(실수 방지).
     * 벤치마크는 얼려 둔 출발일 종가({@link #startClose})로 다시 사후 체결하므로 처음과 같은 가격·수량이 됩니다. 규칙·Claude
     * 책은 현금만 든 '시작 전' 책이 됩니다. 작업 기록·설정·얼린 종가는 남깁니다.
     *
     * @throws InvalidRequestException 없는 책이거나 확인 문구가 책 코드와 다름
     */
    public ResetResult reset(String code, String confirm) {
        requireReady();
        Book book = existing(code);
        if (confirm == null || !confirm.equals(code)) {
            throw new InvalidRequestException("초기화하려면 확인 문구로 계좌 코드(" + code + ")를 그대로 입력하세요.");
        }
        PaperMarket market = markets.of(book.market()).orElse(null);
        // 그 책 시장의 설정 읽기(C1a) — 모르는 시장의 책이면 다시 사후 체결하지 않으므로(아래) 미국 판으로 둡니다.
        PaperSettings current = market == null ? settings.current().settings() : settings.current(market).settings();
        // 비운 책은 같은 관측치로 다시 처리해도 됩니다 — 그 책 시장의 기억만(모르는 시장이면 전부) 지웁니다.
        if (market == null) {
            ledger.forgetFailures();
        } else {
            ledger.forgetFailures(market);
        }
        return ledger.exclusively(() -> store.atomically(() -> {
            store.resetBook(code);
            store.updateBookStatus(code, PaperBooks.NOT_STARTED);
            store.updateBookStartedOn(code, null);
            store.upsertState(cashOnly(code, book.initialCash()));
            // 벤치마크를 다시 사후 체결하는 것은 미국 책뿐입니다(클래스 설명 — 한국은 출발일 사후 체결이 없음, K28).
            Optional<PaperBooks.Definition> definition = market != null && market.definition() == US
                    ? PaperBooks.find(code) : Optional.empty();
            if (definition.isEmpty() || !definition.get().benchmark()) {
                return new ResetResult(code, false, null);
            }
            Book cleared = store.book(code).orElseThrow();
            Optional<String> reason = backfill(cleared, definition.get(), current);
            return new ResetResult(code, reason.isEmpty(), reason.orElse(null));
        }));
    }

    /** 보류 풀기의 작업 기록 이름(시장 접두어 뒤 — 한국 {@code kr.corp-hold.release}). */
    static final String JOB_CORP_HOLD_RELEASE = "corp-hold.release";

    /**
     * 사람이 확인한 '미처리 기업행위' 보류를 풉니다(2단계 명세 §4-2 K32가 '사례가 생기면 따로 정한다'로 남긴 정리 기능 — QA-1047, 2026-12-07 사용자
     * 결정). 그 시장에서 그 종목에 보류가 걸린 계좌 전부를 한 번에 풀고(같은 사건이 그 종목을 든 계좌마다 걸리므로), 풀린 계좌와 걸려 있던 사유를
     * 작업 기록({@link #JOB_CORP_HOLD_RELEASE})에 남깁니다. 확인 문구로 종목 코드를 그대로 받아야 합니다.
     *
     * <p>푸는 것은 표시뿐입니다 — 수량·평단·현금·주문은 건드리지 않습니다. 다음 장부 처리(리스크 점검)가 그 보유를 다시 판정해(같은 신호가 아직
     * 있으면 다시 걸림) 이번 관측치의 종가로 평가하고, 그 종목 주문이 다시 나갑니다. 보류 동안의 순자산 줄은 묶인 평가 그대로 남습니다.
     * 장부 처리와 겹치지 않게 {@link PaperLedgerService#exclusively}로 줄을 섭니다.
     *
     * @param market  시장 코드 — 보류는 한국 장부에만 있으므로 {@code KR}만
     * @param ticker  종목 코드
     * @param confirm 확인 문구 = 종목 코드
     * @throws InvalidRequestException 시장이 KR이 아님, 종목이 비었음, 확인 문구가 종목 코드와 다름, 그 종목에 걸린 보류가 없음
     */
    public CorpHoldRelease releaseCorpHold(String market, String ticker, String confirm) {
        requireReady();
        String marketCode = Params.oneOf("market", market, List.of(Book.MARKET_KR));
        PaperMarket requested = markets.of(marketCode).orElseThrow(() -> new InvalidRequestException(
                "이 서버는 한국 모의 매매를 돌리지 않습니다(market " + marketCode + ")."));
        if (ticker == null || ticker.isBlank()) {
            throw new InvalidRequestException("보류를 풀 종목 코드(ticker)가 없습니다.");
        }
        String code = ticker.strip();
        if (confirm == null || !confirm.equals(code)) {
            throw new InvalidRequestException("보류를 풀려면 확인 문구로 종목 코드(" + Params.echo(code) + ")를 그대로 입력하세요.");
        }
        Instant started = clock.instant();
        List<ReleasedHold> released = ledger.exclusively(() -> store.atomically(() -> {
            List<ReleasedHold> out = new ArrayList<>();
            for (Book book : store.books(marketCode)) {
                for (PaperStore.CorpActionHold hold : store.corpActionHolds(book.code())) {
                    if (hold.ticker().equals(code) && store.releaseCorpActionHold(book.code(), code)) {
                        out.add(new ReleasedHold(book.code(), hold.reason()));
                    }
                }
            }
            return out;
        }));
        if (released.isEmpty()) {
            throw new InvalidRequestException("그 종목(" + Params.echo(code) + ")에 걸린 미처리 기업행위 보류가 없습니다.");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("manual", true);
        detail.put("market", marketCode);
        detail.put("ticker", code);
        List<Map<String, Object>> rows = new ArrayList<>();
        released.forEach(r -> rows.add(Map.of("book", r.book(), "reason", r.reason())));
        detail.put("released", rows);
        store.recordJobRun(requested.jobName(JOB_CORP_HOLD_RELEASE), started, clock.instant(), "OK", mapper.valueToTree(detail));
        log.info("미처리 기업행위 보류 풂 — {} {}: 계좌 {}개", marketCode, code, released.size());
        return new CorpHoldRelease(marketCode, code, released);
    }

    /**
     * 출발 주문이 아직 체결되지 않은 계좌를 출발일 종가로 다시 출발시킵니다({@link StartCloseRestart} — 사용자 결정 2026-11-02). 확인 문구로 계좌
     * 코드를 그대로 받아야 합니다.
     */
    public StartCloseRestart.Result restartAtStartClose(String code, String confirm) {
        return restart.restart(code, confirm);
    }

    /** {@link #restartAtStartClose(String, String)}의 한국 가격 출처를 정해서(금융위 {@code FSC}·토스 {@code TOSS}, null이면 금융위). */
    public StartCloseRestart.Result restartAtStartClose(String code, String confirm, String krPriceSource) {
        return restart.restart(code, confirm, krPriceSource);
    }

    /**
     * 미국 체결 비용의 과거 소급({@link UsCostBackfill} — ADR 0030 결정 2). 시장은 {@code US}만, 확인 문구는 {@value UsCostBackfill#CONFIRM}.
     *
     * @throws com.macrodash.support.InvalidRequestException 시장·확인 문구가 다름
     */
    UsCostBackfill.Result costBackfill(String market, String confirm) {
        requireReady();
        return costBackfill.run(market, confirm);
    }

    // ------------------------------------------------------------------ 사후 체결
    /**
     * 벤치마크 책을 얼려 둔 출발일 종가로 삽니다(한 트랜잭션). 종가가 하나라도 없으면 체결은 쓰지 않고 그 사유를 돌려줍니다.
     *
     * @return 체결했으면 empty, 못 했으면 사유
     */
    private Optional<String> backfill(Book book, PaperBooks.Definition definition, PaperSettings current) {
        LocalDate start = config.startDate();
        Instant close = US.calendar().closeInstant(start);
        if (clock.instant().isBefore(close.plus(PaperMarketData.FINAL_DELAY))) {
            return Optional.of(start + " 장 마감 15분 뒤부터 종가로 사후 체결할 수 있습니다.");
        }
        Map<String, PaperMarketData.SourcedClose> closes = new LinkedHashMap<>();
        for (String ticker : definition.weights().keySet()) {
            // 얼린 값이 없으면 지금 찾아 얼립니다. 그것도 없으면 사유를 돌려주고 다음 초기화에서 다시 봅니다.
            Optional<PaperMarketData.SourcedClose> found = startClose(ticker);
            if (found.isEmpty()) {
                return Optional.of(start + " " + ticker + " 종가가 아직 없습니다(10년 이력 equity_close·관측치 paper.quotes)"
                        + " — 수집기가 받은 뒤 초기화를 다시 누르세요.");
            }
            closes.put(ticker, found.get());
        }
        List<PaperLedgerService.BackfillLeg> legs = new ArrayList<>();
        for (Map.Entry<String, Double> leg : definition.weights().entrySet()) {
            Map<String, Object> reason = new LinkedHashMap<>();
            reason.put("backfill", true);
            reason.put("startDate", start.toString());
            reason.put("weightPct", leg.getValue());
            reason.put("note", "벤치마크 " + definition.label() + " — 출발일 종가로 사후 체결");
            legs.add(new PaperLedgerService.BackfillLeg(leg.getKey(), PaperBooks.BUY, leg.getValue(), null,
                    mapper.valueToTree(reason)));
        }
        // 체결·평가·순자산·상태·운용 전환은 규칙 책 "시작"과 같은 사후 체결 함수가 합니다(장부 서비스). 벤치마크는 정한 비중을
        // 다 사야 하므로 한 다리라도 못 사면 트랜잭션째 되돌립니다(바깥 트랜잭션에 사후 체결이 합류).
        double initialCash = book.initialCash();
        return store.atomically(() -> {
            PaperLedgerService.BackfillResult result = ledger.backfill(new PaperLedgerService.BackfillRequest(book,
                    start, PaperBooks.SOURCE_BENCHMARK, null, initialCash, initialCash, legs, closes, current));
            if (!result.skipped().isEmpty()) {
                throw new IllegalStateException(result.skipped().get(0).getValue());
            }
            return Optional.<String>empty();
        });
    }

    // ------------------------------------------------------------------ 보조
    private static BookState cashOnly(String code, double cash) {
        return new BookState(code, cash, cash, 0, 0, null, null, null, null);
    }

    private Book existing(String code) {
        return store.book(code).orElseThrow(() -> new InvalidRequestException(
                "없는 계좌입니다: " + Params.echo(code) + " (rules · claude · bench_spy · bench_mix)"));
    }

    private void requireReady() {
        if (!store.ready()) {
            throw new IllegalStateException("모의 매매 테이블이 아직 없습니다(V8·V9 적용 전)");
        }
    }
}
