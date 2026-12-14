package com.macrodash.feature.paper;

import com.macrodash.store.PaperStore;
import com.macrodash.store.SchemaCheck;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;

import static org.mockito.Mockito.mock;

/**
 * 메모리 안의 {@link PaperStore} — 장부 서비스 단위 테스트용. DB 없이 PaperStore의 계약(정렬·유일 제약·확정 순자산 보호·
 * 트랜잭션 되돌림)만 흉내 냅니다. 실제 SQL은 {@code PaperStoreDbTest}가 테스트 DB로 확인합니다.
 *
 * <p>{@link #atomically}는 바깥 호출에서 모든 표를 복사해 두고, 예외가 나면 되돌립니다(안쪽 호출은 합류). {@link #readConsistently}는 그대로
 * 돌립니다(메모리 안이라 시점이 하나).
 */
class FakePaperStore extends PaperStore {

    /** DB가 now()로 채우는 시각. 테스트가 정합니다. */
    Instant dbNow = Instant.parse("2026-10-26T12:00:00Z");
    boolean ready = true;

    Map<String, Book> books = new TreeMap<>();
    Map<String, BookState> states = new TreeMap<>();
    Map<String, TreeMap<String, Position>> positions = new HashMap<>();
    Map<String, TreeMap<String, Lockout>> lockouts = new HashMap<>();
    /** 책 → (종목 → '미처리 기업행위' 사유) — {@code paper_positions.corp_action_hold}(보유 레코드에 없는 칸). */
    Map<String, TreeMap<String, String>> corpHolds = new HashMap<>();
    /** 책 → (종목 → since 봉 거래량) — {@code paper_positions.fill_ref_volume}(V15, 보유 레코드에 없는 칸). */
    Map<String, TreeMap<String, Long>> refVolumes = new HashMap<>();
    TreeMap<Long, Order> orders = new TreeMap<>();
    /** 주문 번호 → 장부의 그날 보류 표시({@code paper_orders.ledger_hold_*}, V16 — 주문 레코드에 없는 칸). */
    TreeMap<Long, LedgerHold> ledgerHoldMarks = new TreeMap<>();
    TreeMap<Long, Fill> fills = new TreeMap<>();
    /** 체결 번호 → 확정 조정 행({@code paper_fill_confirmations}, V14 — 체결마다 한 행, 체결을 지우면 함께). */
    TreeMap<Long, FillConfirmation> confirmations = new TreeMap<>();
    /** 체결 번호 → 소급 비용 조정 행({@code paper_cost_adjustments}, V26 — 체결마다 한 행, 체결을 지우면 함께). */
    TreeMap<Long, CostAdjustment> costAdjustments = new TreeMap<>();
    /** 주문 번호 → 실행 감사 행({@code paper_order_exec}, V17 — 주문마다 한 행, 주문을 지우면 함께). */
    TreeMap<Long, OrderExec> execs = new TreeMap<>();
    /** 체결 번호 → 체결 봉({@code paper_fills.bar_at}·{@code fill_rung}, V17 — 체결 레코드에 없는 칸, 시험이 넣음). */
    TreeMap<Long, ExecFill> fillBars = new TreeMap<>();
    /** "책|세션" → 장중 확인 행({@code paper_checkpoints}, V18 — 계좌·세션마다 한 행, 요청 결정을 지우면 함께). */
    TreeMap<String, Checkpoint> checkpoints = new TreeMap<>();
    /** "책|세션|순번" → 장중 판단 계획 행({@code paper_intraday_plans}, V23 — 계좌·세션·순번마다 한 행, 아침 결정을 지우면 함께). */
    TreeMap<String, IntradayPlan> intradayPlans = new TreeMap<>();
    Map<String, TreeMap<LocalDate, NavRow>> nav = new HashMap<>();
    List<JobRun> jobRuns = new ArrayList<>();
    Map<String, StartPrice> startPrices = new TreeMap<>();
    /** 트랙레코드: 기준일 → ("그룹:CIK" → 행). 두 그룹에 모두 있는 기관은 행이 둘(V9). */
    TreeMap<LocalDate, TreeMap<String, TrackRecordRow>> trackRecords = new TreeMap<>();
    TreeMap<LocalDate, Selection> selections = new TreeMap<>();
    TreeMap<Long, Decision> decisions = new TreeMap<>();
    TreeMap<LocalDate, GateRow> gates = new TreeMap<>();
    SettingsRow settings;
    Map<Integer, SettingsRow> settingsHistory = new TreeMap<>();
    long sequence;
    private int depth;

    FakePaperStore() {
        super(new JdbcTemplate(mock(DataSource.class)), new ObjectMapper(), mock(SchemaCheck.class));
    }

    @Override
    public boolean ready() {
        return ready;
    }

    @Override
    public <T> T atomically(Supplier<T> work) {
        if (depth > 0) {
            return work.get();
        }
        Snapshot before = new Snapshot(this);
        depth++;
        try {
            return work.get();
        } catch (RuntimeException e) {
            before.restore(this);
            throw e;
        } finally {
            depth--;
        }
    }

    @Override
    public <T> T readConsistently(Supplier<T> work) {
        return work.get();
    }

    // ------------------------------------------------------------------ 책·상태
    @Override
    public List<Book> books() {
        return new ArrayList<>(books.values());
    }

    @Override
    public List<Book> books(String market) {
        return new ArrayList<>(books.values().stream().filter(b -> b.market().equals(market)).toList());
    }

    @Override
    public Optional<Book> book(String code) {
        return Optional.ofNullable(books.get(code));
    }

    @Override
    public boolean insertBookIfAbsent(Book book) {
        if (books.containsKey(book.code())) {
            return false;
        }
        books.put(book.code(), new Book(book.code(), book.kind(), book.label(), book.initialCash(), book.startedOn(),
                book.status() == null ? "NOT_STARTED" : book.status(), book.createdAt() == null ? dbNow : book.createdAt(),
                book.market(), book.currency()));
        return true;
    }

    @Override
    public void updateBookStatus(String code, String status) {
        Book b = books.get(code);
        books.put(code, new Book(b.code(), b.kind(), b.label(), b.initialCash(), b.startedOn(), status, b.createdAt(),
                b.market(), b.currency()));
    }

    @Override
    public void updateBookStartedOn(String code, LocalDate startedOn) {
        Book b = books.get(code);
        books.put(code, new Book(b.code(), b.kind(), b.label(), b.initialCash(), startedOn, b.status(), b.createdAt(),
                b.market(), b.currency()));
    }

    @Override
    public boolean relabelBook(String code, String from, String to) {
        Book b = books.get(code);
        if (b == null || !from.equals(b.label())) {
            return false;
        }
        books.put(code, new Book(b.code(), b.kind(), to, b.initialCash(), b.startedOn(), b.status(), b.createdAt(),
                b.market(), b.currency()));
        return true;
    }

    @Override
    public Optional<BookState> state(String code) {
        return Optional.ofNullable(states.get(code));
    }

    @Override
    public void upsertState(BookState s) {
        states.put(s.bookCode(), new BookState(s.bookCode(), s.cash(), s.nav(), s.equityValue(), s.exposurePct(),
                s.lastObservedAt(), s.lastProcessedCollectedAt(), s.lastNavTradingDate(), dbNow));
    }

    @Override
    public boolean updateStateValuation(String code, double cash, double nav, double equityValue, double exposurePct) {
        BookState s = states.get(code);
        if (s == null) {
            return false;
        }
        states.put(code, new BookState(code, cash, nav, equityValue, exposurePct, s.lastObservedAt(), s.lastProcessedCollectedAt(),
                s.lastNavTradingDate(), dbNow));
        return true;
    }

    // ------------------------------------------------------------------ 보유·재진입 금지
    @Override
    public List<Position> positions(String code) {
        return new ArrayList<>(positions.getOrDefault(code, new TreeMap<>()).values());
    }

    @Override
    public void upsertPosition(Position p) {
        if (p.qty() <= 0) {
            throw new IllegalArgumentException("qty > 0 CHECK 위반: " + p);
        }
        positions.computeIfAbsent(p.bookCode(), k -> new TreeMap<>()).put(p.ticker(), p);
    }

    @Override
    public void deletePosition(String code, String ticker) {
        positions.getOrDefault(code, new TreeMap<>()).remove(ticker);
        corpHolds.getOrDefault(code, new TreeMap<>()).remove(ticker);
        refVolumes.getOrDefault(code, new TreeMap<>()).remove(ticker);
    }

    @Override
    public List<CorpActionHold> corpActionHolds(String code) {
        List<CorpActionHold> out = new ArrayList<>();
        corpHolds.getOrDefault(code, new TreeMap<>()).forEach((ticker, reason) ->
                out.add(new CorpActionHold(code, ticker, reason)));
        return out;
    }

    @Override
    public boolean holdForCorpAction(String code, String ticker, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("미처리 기업행위 사유가 비었습니다: " + code + " " + ticker);
        }
        if (!positions.getOrDefault(code, new TreeMap<>()).containsKey(ticker)
                || corpHolds.getOrDefault(code, new TreeMap<>()).containsKey(ticker)) {
            return false;
        }
        corpHolds.computeIfAbsent(code, k -> new TreeMap<>()).put(ticker, reason);
        return true;
    }

    @Override
    public boolean releaseCorpActionHold(String code, String ticker) {
        return corpHolds.getOrDefault(code, new TreeMap<>()).remove(ticker) != null;
    }

    @Override
    public Map<String, Long> fillRefVolumes(String code) {
        return new TreeMap<>(refVolumes.getOrDefault(code, new TreeMap<>()));
    }

    @Override
    public void updateFillRefVolume(String code, String ticker, Long volume) {
        if (volume != null && volume <= 0) {
            throw new IllegalArgumentException("since 봉 거래량은 0보다 커야 합니다: " + volume);
        }
        if (!positions.getOrDefault(code, new TreeMap<>()).containsKey(ticker)) {
            return;
        }
        if (volume == null) {
            refVolumes.getOrDefault(code, new TreeMap<>()).remove(ticker);
        } else {
            refVolumes.computeIfAbsent(code, k -> new TreeMap<>()).put(ticker, volume);
        }
    }

    @Override
    public List<Lockout> lockouts(String code) {
        return new ArrayList<>(lockouts.getOrDefault(code, new TreeMap<>()).values());
    }

    @Override
    public void upsertLockout(Lockout l) {
        lockouts.computeIfAbsent(l.bookCode(), k -> new TreeMap<>()).put(l.ticker(), l);
    }

    @Override
    public int deleteLockoutsBefore(String code, LocalDate today) {
        TreeMap<String, Lockout> map = lockouts.getOrDefault(code, new TreeMap<>());
        int before = map.size();
        map.values().removeIf(l -> l.untilTradingDate().isBefore(today));
        return before - map.size();
    }

    // ------------------------------------------------------------------ 주문·체결
    @Override
    public long insertOrder(Order o) {
        long id = ++sequence;
        orders.put(id, new Order(id, o.bookCode(), o.decisionId(), o.ticker(), o.side(), o.qty(), o.targetWeightPct(),
                o.sellFraction(), o.timing(), o.source(), o.status(), o.rejectReason(), o.reason(),
                o.asOfTradingDate(), o.createdAt() == null ? dbNow : o.createdAt(), o.expiresOn(), o.filledAt(),
                o.targetLocal()));
        return id;
    }

    @Override
    public List<Order> ordersByStatus(String code, String status) {
        return orders.values().stream().filter(o -> o.bookCode().equals(code) && o.status().equals(status))
                .sorted(Comparator.comparing(Order::createdAt).thenComparing(Order::id)).toList();
    }

    @Override
    public List<Order> recentOrders(String code, int limit) {
        return orders.values().stream().filter(o -> o.bookCode().equals(code))
                .sorted(Comparator.comparing(Order::createdAt).thenComparing(Order::id).reversed()).limit(limit).toList();
    }

    @Override
    public List<Order> filledClaudeOrdersOfMonth(String code, LocalDate asOf) {
        LocalDate first = asOf.withDayOfMonth(1);
        return orders.values().stream().filter(o -> o.bookCode().equals(code) && "CLAUDE".equals(o.source())
                        && "FILLED".equals(o.status()) && !"BACKFILL".equals(o.timing()) && o.asOfTradingDate() != null
                        && !o.asOfTradingDate().isBefore(first) && !o.asOfTradingDate().isAfter(asOf))
                .sorted(Comparator.comparing(Order::createdAt).thenComparing(Order::id).reversed()).toList();
    }

    @Override
    public void markOrderFilled(long id, Instant filledAt) {
        Order o = orders.get(id);
        orders.put(id, with(o, "FILLED", o.rejectReason(), filledAt));
    }

    @Override
    public boolean markOrderFilledIfPending(long id, Instant filledAt) {
        Order o = orders.get(id);
        if (o == null || !"PENDING".equals(o.status())) {
            return false;
        }
        orders.put(id, with(o, "FILLED", o.rejectReason(), filledAt));
        return true;
    }

    @Override
    public void markOrderStatus(long id, String status, String rejectReason) {
        Order o = orders.get(id);
        orders.put(id, with(o, status, rejectReason, o.filledAt()));
    }

    @Override
    public boolean cancelPendingOrder(long id, String rejectReason) {
        Order o = orders.get(id);
        if (o == null || !"PENDING".equals(o.status())) {
            return false;
        }
        orders.put(id, with(o, "CANCELLED", rejectReason, o.filledAt()));
        return true;
    }

    @Override
    public void updateOrderReason(long id, JsonNode reason) {
        Order o = orders.get(id);
        orders.put(id, new Order(o.id(), o.bookCode(), o.decisionId(), o.ticker(), o.side(), o.qty(),
                o.targetWeightPct(), o.sellFraction(), o.timing(), o.source(), o.status(), o.rejectReason(),
                reason == null ? new ObjectMapper().createObjectNode() : reason, o.asOfTradingDate(), o.createdAt(),
                o.expiresOn(), o.filledAt(), o.targetLocal()));
    }

    @Override
    public List<Order> ordersByDecision(long decisionId) {
        return orders.values().stream().filter(o -> o.decisionId() != null && o.decisionId() == decisionId).toList();
    }

    @Override
    public int expireOrders(String code, LocalDate today) {
        return expireOrders(code, today, List.of());
    }

    /** PaperStore와 같은 거르기 — {@code keepTimings} 시점의 주문은 남김(미국 시각 지정 주문은 장부 2b 뒤에 만료). */
    @Override
    public int expireOrders(String code, LocalDate today, java.util.Collection<String> keepTimings) {
        int n = 0;
        for (Order o : new ArrayList<>(orders.values())) {
            if (o.bookCode().equals(code) && "PENDING".equals(o.status()) && o.expiresOn() != null
                    && o.expiresOn().isBefore(today) && !keepTimings.contains(o.timing())) {
                orders.put(o.id(), with(o, "EXPIRED", o.rejectReason(), o.filledAt()));
                n++;
            }
        }
        return n;
    }

    @Override
    public List<LedgerHold> ledgerHolds(String code) {
        return ledgerHoldMarks.values().stream().filter(h -> h.bookCode().equals(code))
                .filter(h -> orders.containsKey(h.orderId()) && "PENDING".equals(orders.get(h.orderId()).status())).toList();
    }

    @Override
    public void markLedgerHolds(String code, Instant collectedAt, Map<String, String> byTicker, Map<Long, String> byOrder) {
        if ((!byTicker.isEmpty() || !byOrder.isEmpty()) && collectedAt == null) {
            throw new IllegalArgumentException("장부 보류 표시에 관측치 수집 시각이 없습니다: " + code);
        }
        byTicker.forEach((ticker, reason) -> {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("장부 보류 사유가 비었습니다: " + code + " " + ticker);
            }
        });
        byOrder.forEach((id, reason) -> {
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("장부 보류 사유가 비었습니다: " + code + " 주문 " + id);
            }
        });
        ledgerHoldMarks.values().removeIf(h -> h.bookCode().equals(code));
        for (Order o : orders.values()) {
            String reason = byTicker.get(o.ticker());
            if (o.bookCode().equals(code) && "PENDING".equals(o.status()) && reason != null) {
                ledgerHoldMarks.put(o.id(), new LedgerHold(o.id(), code, o.ticker(), reason, collectedAt));
            }
        }
        byOrder.forEach((id, reason) -> {
            Order o = orders.get(id);
            if (o != null && o.bookCode().equals(code) && "PENDING".equals(o.status())) {
                ledgerHoldMarks.put(o.id(), new LedgerHold(o.id(), code, o.ticker(), reason, collectedAt));
            }
        });
    }

    @Override
    public int cancelPendingOrders(String code) {
        int n = 0;
        for (Order o : new ArrayList<>(orders.values())) {
            if (o.bookCode().equals(code) && ("PENDING".equals(o.status()) || "PROPOSED".equals(o.status()))) {
                orders.put(o.id(), with(o, "CANCELLED", o.rejectReason(), o.filledAt()));
                n++;
            }
        }
        return n;
    }

    private static Order with(Order o, String status, String rejectReason, Instant filledAt) {
        return new Order(o.id(), o.bookCode(), o.decisionId(), o.ticker(), o.side(), o.qty(), o.targetWeightPct(),
                o.sellFraction(), o.timing(), o.source(), status, rejectReason, o.reason(), o.asOfTradingDate(),
                o.createdAt(), o.expiresOn(), filledAt, o.targetLocal());
    }

    @Override
    public long insertFill(Fill f) {
        if (fills.values().stream().anyMatch(existing -> existing.orderId() == f.orderId())) {
            throw new DuplicateKeyException("paper_fills_order_id_key: " + f.orderId());
        }
        if (f.qty() <= 0) {
            throw new IllegalArgumentException("qty > 0 CHECK 위반: " + f);
        }
        long id = ++sequence;
        fills.put(id, new Fill(id, f.orderId(), f.bookCode(), f.ticker(), f.side(), f.qty(), f.price(), f.rawPrice(),
                f.slippageBp(), f.gross(), f.observedAt(), f.observationDate(), f.priceSource(), f.backfill(),
                f.createdAt() == null ? dbNow : f.createdAt(), f.fee(), f.tax(), f.slippageCost()));
        return id;
    }

    /** 체결 + 체결 봉(V17 bar_at·fill_rung — 체결 레코드에 없는 칸을 {@link #fillBars}에). */
    @Override
    public long insertTimedFill(Fill f, Instant barAt, String fillRung) {
        if (fillRung == null || fillRung.isBlank()) {
            throw new IllegalArgumentException("시각 지정 체결의 사다리 칸이 없습니다: 주문 " + f.orderId());
        }
        if (!List.of("Y1M_AT", "Y1M_NEXT", "Y1M_LATE", "QUOTES_FALLBACK", "QUOTES_CLOSE").contains(fillRung)) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_fills_fill_rung_check: " + fillRung);
        }
        long id = insertFill(f);
        fillBars.put(id, new ExecFill(fills.get(id), barAt, fillRung));
        return id;
    }

    @Override
    public List<Fill> recentFills(String code, int limit) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code))
                .sorted(Comparator.comparing(Fill::createdAt).thenComparing(Fill::id).reversed()).limit(limit).toList();
    }

    @Override
    public List<Fill> fillsAfter(String market, long afterId, int limit) {
        return fills.tailMap(afterId, false).values().stream().filter(f -> inMarket(f.bookCode(), market)).limit(limit).toList();
    }

    @Override
    public List<Order> ordersWithoutDecisionAfter(String market, long afterId, int limit) {
        return orders.tailMap(afterId, false).values().stream().filter(o -> o.decisionId() == null && inMarket(o.bookCode(), market))
                .limit(limit).toList();
    }

    @Override
    public List<Decision> decisionsAfter(String market, Instant after, long afterId, Instant before, int limit) {
        return decisions.values().stream()
                .filter(d -> inMarket(d.bookCode(), market) && d.decidedAt() != null && d.decidedAt().isBefore(before)
                        && (d.decidedAt().isAfter(after) || (d.decidedAt().equals(after) && d.id() > afterId)))
                .sorted(Comparator.comparing(Decision::decidedAt).thenComparingLong(Decision::id)).limit(limit).toList();
    }

    private boolean inMarket(String bookCode, String market) {
        Book book = books.get(bookCode);
        return market.equals(book == null ? Book.MARKET_US : book.market());
    }

    @Override
    public Optional<Order> order(long id) {
        return Optional.ofNullable(orders.get(id));
    }

    @Override
    public long maxFillId() {
        return fills.isEmpty() ? 0 : fills.lastKey();
    }

    @Override
    public long maxOrderId() {
        return orders.isEmpty() ? 0 : orders.lastKey();
    }

    @Override
    public Optional<LocalDate> latestFillDate(String code) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code)).map(Fill::observationDate)
                .filter(java.util.Objects::nonNull).max(Comparator.naturalOrder());
    }

    @Override
    public List<OrderFill> intradayRecordedStops(String code, LocalDate after) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code)
                        && (after == null || (f.observationDate() != null && f.observationDate().isAfter(after))))
                .map(f -> new OrderFill(orders.get(f.orderId()), f))
                .filter(of -> of.order() != null && "STOP".equals(of.order().source()) && "FILLED".equals(of.order().status())
                        && of.order().reason() != null && "ON".equals(of.order().reason().path("intradayFill").path("mode").asString(null)))
                .sorted(Comparator.comparing((OrderFill of) -> of.fill().observationDate()).thenComparingLong(of -> of.fill().id()))
                .toList();
    }

    @Override
    public List<OrderFill> fillsObservedAfter(String code, LocalDate day) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code) && f.observationDate() != null
                        && f.observationDate().isAfter(day))
                .map(f -> new OrderFill(orders.get(f.orderId()), f)).filter(of -> of.order() != null).toList();
    }

    @Override
    public List<Order> intradayFillsToCheck(String code, int days) {
        Instant since = dbNow.minus(java.time.Duration.ofDays(days));
        return orders.values().stream().filter(o -> o.bookCode().equals(code) && !"PENDING".equals(o.status())
                        && o.reason() != null && o.reason().has("intradayFill") && !o.reason().path("intradayFill").has("check")
                        && (o.createdAt() == null || !o.createdAt().isBefore(since)))
                .toList();
    }

    @Override
    public List<UnconfirmedFill> unconfirmedFills(String code) {
        return fills.values().stream()
                .filter(f -> f.bookCode().equals(code) && !f.backfill() && !confirmations.containsKey(f.id()))
                .map(f -> new UnconfirmedFill(f, orders.get(f.orderId()).timing())).toList();
    }

    /** 체결이 없으면 외래키 위반, 이미 있으면 false(기본키 fill_id — ON CONFLICT DO NOTHING). */
    @Override
    public boolean insertFillConfirmationIfAbsent(FillConfirmation c) {
        if (!fills.containsKey(c.fillId())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_fill_confirmations_fill_id_fkey: "
                    + c.fillId());
        }
        if (confirmations.containsKey(c.fillId())) {
            return false;
        }
        confirmations.put(c.fillId(), new FillConfirmation(c.fillId(), c.bookCode(), c.confirmedPrice(), c.fee(),
                c.tax(), c.slippageCost(), c.cashDelta(), c.source(), c.reconciledAt() == null ? dbNow : c.reconciledAt()));
        return true;
    }

    @Override
    public List<FillConfirmation> fillConfirmations(String code) {
        return confirmations.values().stream().filter(c -> c.bookCode().equals(code)).toList();
    }

    // ------------------------------------------------------------------ 소급 비용 조정(V26)
    @Override
    public List<CostBackfillFill> costBackfillTargets(String code) {
        return fills.values().stream()
                .filter(f -> f.bookCode().equals(code) && f.fee().signum() == 0 && f.tax().signum() == 0
                        && !costAdjustments.containsKey(f.id()))
                .map(f -> new CostBackfillFill(f.id(), f.bookCode(), f.ticker(), f.side(), f.qty(),
                        java.math.BigDecimal.valueOf(f.price()).setScale(6, java.math.RoundingMode.HALF_UP),
                        java.math.BigDecimal.valueOf(f.gross()).setScale(4, java.math.RoundingMode.HALF_UP),
                        f.observationDate(), f.createdAt()))
                .toList();
    }

    /** 체결이 없으면 외래키 위반, 이미 있으면 false(기본키 fill_id — ON CONFLICT DO NOTHING). */
    @Override
    public boolean insertCostAdjustmentIfAbsent(CostAdjustment a) {
        if (!fills.containsKey(a.fillId())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_cost_adjustments_fill_id_fkey: "
                    + a.fillId());
        }
        if (costAdjustments.containsKey(a.fillId())) {
            return false;
        }
        costAdjustments.put(a.fillId(), new CostAdjustment(a.fillId(), a.bookCode(), a.market(), a.fee(), a.tax(),
                a.cashDelta(), a.fillDate(), a.settingsVersion(), a.rates(), a.reason(),
                a.createdAt() == null ? dbNow : a.createdAt()));
        return true;
    }

    @Override
    public List<CostAdjustment> costAdjustments(String code) {
        return costAdjustments.values().stream().filter(a -> a.bookCode().equals(code)).toList();
    }

    @Override
    public int shiftNavFrom(String code, LocalDate from, java.math.BigDecimal delta) {
        TreeMap<LocalDate, NavRow> rows = nav.getOrDefault(code, new TreeMap<>());
        int changed = 0;
        for (Map.Entry<LocalDate, NavRow> e : new ArrayList<>(rows.tailMap(from, true).entrySet())) {
            NavRow r = e.getValue();
            java.math.BigDecimal navAfter = java.math.BigDecimal.valueOf(r.nav()).add(delta);
            double exposure = navAfter.signum() > 0 ? java.math.BigDecimal.valueOf(r.equityValue()).multiply(
                    java.math.BigDecimal.valueOf(100)).divide(navAfter, 4, java.math.RoundingMode.HALF_UP).doubleValue() : 0;
            rows.put(e.getKey(), new NavRow(r.bookCode(), r.tradingDate(), navAfter.doubleValue(),
                    java.math.BigDecimal.valueOf(r.cash()).add(delta).doubleValue(), r.equityValue(), exposure,
                    r.pricesFinal()));
            changed++;
        }
        return changed;
    }

    @Override
    public boolean shiftStateCash(String code, java.math.BigDecimal delta) {
        BookState s = states.get(code);
        if (s == null) {
            return false;
        }
        java.math.BigDecimal navAfter = java.math.BigDecimal.valueOf(s.nav()).add(delta);
        double exposure = navAfter.signum() > 0 ? java.math.BigDecimal.valueOf(s.equityValue()).multiply(
                java.math.BigDecimal.valueOf(100)).divide(navAfter, 4, java.math.RoundingMode.HALF_UP).doubleValue() : 0;
        states.put(code, new BookState(code, java.math.BigDecimal.valueOf(s.cash()).add(delta).doubleValue(),
                navAfter.doubleValue(), s.equityValue(), exposure, s.lastObservedAt(), s.lastProcessedCollectedAt(),
                s.lastNavTradingDate(), dbNow));
        return true;
    }

    // ------------------------------------------------------------------ 실행 감사(V17)
    /** 결정 주문(출처 CLAUDE)·시장에 나간 상태·즉시·사후 체결이 아닌 시점 — PaperStore와 같은 거르기, 만든 순. */
    @Override
    public List<Order> executionOrders(String code, LocalDate asOfFrom) {
        return orders.values().stream()
                .filter(o -> o.bookCode().equals(code) && "CLAUDE".equals(o.source())
                        && List.of("PENDING", "FILLED", "EXPIRED", "CANCELLED").contains(o.status())
                        && !List.of("IMMEDIATE", "BACKFILL").contains(o.timing())
                        && (asOfFrom == null || (o.asOfTradingDate() != null && !o.asOfTradingDate().isBefore(asOfFrom))))
                .sorted(Comparator.comparing(Order::createdAt).thenComparing(Order::id)).toList();
    }

    @Override
    public List<ExecFill> fillsForOrders(java.util.Collection<Long> orderIds) {
        return fills.values().stream().filter(f -> orderIds.contains(f.orderId()))
                .sorted(Comparator.comparingLong(Fill::orderId))
                .map(f -> {
                    ExecFill bar = fillBars.get(f.id());
                    return new ExecFill(f, bar == null ? null : bar.barAt(), bar == null ? null : bar.fillRung());
                }).toList();
    }

    /** 주문 최근 순(주문의 만든 시각, 번호 — 내림차순). */
    @Override
    public List<OrderExec> orderExecs(String code) {
        Comparator<OrderExec> byOrder = Comparator.comparing((OrderExec e) -> orders.get(e.orderId()).createdAt())
                .thenComparingLong(OrderExec::orderId);
        return execs.values().stream().filter(e -> e.bookCode().equals(code)).sorted(byOrder.reversed()).toList();
    }

    /** PaperStore와 같은 합치기 — 값이 든 시점·칸은 그대로, 없거나 null인 것만 채움. 바뀐 것이 없으면 false(시각 그대로). */
    @Override
    public boolean mergeOrderExec(OrderExec row) {
        if (!orders.containsKey(row.orderId())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_order_exec_order_id_fkey: "
                    + row.orderId());
        }
        OrderExec before = execs.get(row.orderId());
        if (before == null) {
            execs.put(row.orderId(), new OrderExec(row.orderId(), row.bookCode(), row.timing(), row.targetAt(),
                    row.cf().deepCopy(), row.lagSeconds(), row.lateResolved(), dbNow));
            return true;
        }
        tools.jackson.databind.node.ObjectNode cf = (tools.jackson.databind.node.ObjectNode) before.cf().deepCopy();
        for (Map.Entry<String, JsonNode> entry : row.cf().properties()) {
            JsonNode old = cf.get(entry.getKey());
            if (old == null || old.isNull()) {
                cf.set(entry.getKey(), entry.getValue().deepCopy());
            }
        }
        OrderExec merged = new OrderExec(before.orderId(), before.bookCode(), before.timing(),
                before.targetAt() != null ? before.targetAt() : row.targetAt(), cf,
                before.lagSeconds() != null ? before.lagSeconds() : row.lagSeconds(),
                before.lateResolved() != null ? before.lateResolved() : row.lateResolved(), before.updatedAt());
        if (merged.equals(before)) {
            return false;
        }
        execs.put(row.orderId(), new OrderExec(merged.orderId(), merged.bookCode(), merged.timing(), merged.targetAt(),
                merged.cf(), merged.lagSeconds(), merged.lateResolved(), dbNow));
        return true;
    }

    List<Fill> fillsOf(String code) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code)).toList();
    }

    List<Order> ordersOf(String code) {
        return orders.values().stream().filter(o -> o.bookCode().equals(code)).toList();
    }

    // ------------------------------------------------------------------ 순자산·기록·설정
    @Override
    public void upsertNav(NavRow r) {
        TreeMap<LocalDate, NavRow> map = nav.computeIfAbsent(r.bookCode(), k -> new TreeMap<>());
        NavRow existing = map.get(r.tradingDate());
        if (existing != null && existing.pricesFinal() && !r.pricesFinal()) {
            return;
        }
        map.put(r.tradingDate(), r);
    }

    @Override
    public void replaceNav(NavRow r) {
        nav.computeIfAbsent(r.bookCode(), k -> new TreeMap<>()).put(r.tradingDate(), r);
    }

    @Override
    public List<NavRow> navSeries(String code) {
        return new ArrayList<>(nav.getOrDefault(code, new TreeMap<>()).values());
    }

    @Override
    public Optional<NavRow> navRow(String code, LocalDate tradingDate) {
        return Optional.ofNullable(nav.getOrDefault(code, new TreeMap<>()).get(tradingDate));
    }

    @Override
    public List<NavRow> navSeriesAll() {
        List<NavRow> out = new ArrayList<>();
        new TreeMap<>(nav).forEach((code, rows) -> out.addAll(rows.values()));
        return out;
    }

    @Override
    public void recordJobRun(String job, Instant startedAt, Instant finishedAt, String outcome, JsonNode detail) {
        jobRuns.add(new JobRun(++sequence, job, startedAt, finishedAt, outcome, detail));
    }

    @Override
    public List<JobRun> recentJobRuns(int limit) {
        List<JobRun> out = new ArrayList<>(jobRuns);
        java.util.Collections.reverse(out);
        return out.stream().limit(limit).toList();
    }

    @Override
    public List<JobRun> recentJobRunsExcept(String excludedJob, int limit) {
        List<JobRun> out = new ArrayList<>(jobRuns);
        java.util.Collections.reverse(out);
        return out.stream().filter(r -> !r.job().equals(excludedJob)).limit(limit).toList();
    }

    @Override
    public List<JobRun> recentJobRuns(String jobPrefix, int limit) {
        List<JobRun> out = new ArrayList<>(jobRuns);
        java.util.Collections.reverse(out);
        return out.stream().filter(r -> r.job().startsWith(jobPrefix)).limit(limit).toList();
    }

    @Override
    public List<JobRun> jobRunsFor(String job, LocalDate tradingDate) {
        return jobRuns.stream().filter(r -> r.job().equals(job))
                .filter(r -> tradingDate.toString().equals(com.macrodash.support.Json.asText(r.detail(), "tradingDate")))
                .sorted(Comparator.comparing(JobRun::startedAt).thenComparing(JobRun::id).reversed()).toList();
    }

    @Override
    public boolean updateJobRun(long id, Instant finishedAt, JsonNode detail) {
        for (int i = 0; i < jobRuns.size(); i++) {
            JobRun r = jobRuns.get(i);
            if (r.id() == id) {
                jobRuns.set(i, new JobRun(r.id(), r.job(), r.startedAt(), finishedAt, r.outcome(),
                        detail == null ? new ObjectMapper().createObjectNode() : detail));
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ 출발일 종가
    @Override
    public Optional<StartPrice> startPrice(String ticker) {
        return Optional.ofNullable(startPrices.get(ticker));
    }

    @Override
    public List<StartPrice> startPrices() {
        return new ArrayList<>(startPrices.values());
    }

    /** 같은 거래일 값은 덮지 않고, 다른 거래일 행만 바꿉니다. 종가는 저장 열처럼 소수 6자리로 반올림합니다(NUMERIC(18,6)). */
    @Override
    public boolean insertStartPriceIfAbsent(StartPrice p) {
        StartPrice existing = startPrices.get(p.ticker());
        if (existing != null && existing.tradingDate().equals(p.tradingDate())) {
            return false;
        }
        double close = java.math.BigDecimal.valueOf(p.close()).setScale(6, java.math.RoundingMode.HALF_UP).doubleValue();
        startPrices.put(p.ticker(), new StartPrice(p.ticker(), p.tradingDate(), close, p.source(),
                p.capturedAt() == null ? dbNow : p.capturedAt()));
        return true;
    }

    @Override
    public Optional<SettingsRow> settings() {
        return Optional.ofNullable(settings);
    }

    @Override
    public boolean initSettingsIfAbsent(JsonNode body) {
        if (settings != null) {
            return false;
        }
        settings = new SettingsRow(1, body, dbNow);
        settingsHistory.put(1, settings);
        return true;
    }

    @Override
    public Optional<SettingsRow> settingsAt(int version) {
        return Optional.ofNullable(settingsHistory.get(version));
    }

    /** 그 시각 이전(같은 시각 포함)에 남긴 가장 늦은 판 — 이력 행의 시각은 남긴 때의 {@link #dbNow}. */
    @Override
    public Optional<SettingsRow> settingsInForceAt(Instant at) {
        return new TreeMap<>(settingsHistory).descendingMap().values().stream()
                .filter(row -> !row.updatedAt().isAfter(at)).findFirst();
    }

    /** 버전 → 그 버전에서 바뀐 키(처음 값은 빈 목록). */
    Map<Integer, List<String>> settingsChangedKeys = new TreeMap<>();

    /** 버전 +1(행이 없으면 1)과 이력. */
    @Override
    public int saveSettings(JsonNode body, List<String> changedKeys) {
        int version = settings == null ? 1 : settings.version() + 1;
        settings = new SettingsRow(version, body, dbNow);
        settingsHistory.put(version, settings);
        settingsChangedKeys.put(version, changedKeys == null ? List.of() : List.copyOf(changedKeys));
        return version;
    }

    @Override
    public List<SettingsHistoryRow> settingsHistory(int limit) {
        List<SettingsHistoryRow> out = new ArrayList<>();
        new TreeMap<>(settingsHistory).descendingMap().forEach((version, row) -> out.add(new SettingsHistoryRow(version,
                row.body(), settingsChangedKeys.getOrDefault(version, List.of()), row.updatedAt())));
        return out.stream().limit(limit).toList();
    }

    // ------------------------------------------------------------------ Claude 호출 사용량
    TreeMap<LocalDate, ApiUsage> apiUsage = new TreeMap<>();

    @Override
    public Optional<ApiUsage> apiUsage(LocalDate day) {
        return Optional.ofNullable(apiUsage.get(day));
    }

    @Override
    public ApiUsageTotal apiUsageBetween(LocalDate from, LocalDate to) {
        var rows = apiUsage.subMap(from, true, to, true).values();
        boolean anyCost = rows.stream().anyMatch(u -> u.estCostUsd() != null);
        return new ApiUsageTotal(from, to, rows.size(), rows.stream().mapToLong(ApiUsage::calls).sum(),
                rows.stream().mapToLong(ApiUsage::inputTokens).sum(), rows.stream().mapToLong(ApiUsage::outputTokens).sum(),
                rows.stream().mapToLong(ApiUsage::cacheReadTokens).sum(),
                rows.stream().mapToLong(ApiUsage::cacheWriteTokens).sum(),
                anyCost ? rows.stream().filter(u -> u.estCostUsd() != null).mapToDouble(ApiUsage::estCostUsd).sum() : null,
                rows.stream().mapToLong(ApiUsage::estCostCalls).sum());
    }

    /** 상한 안에서만 +1하고 그 호출 번호(실제 저장소의 RETURNING calls와 같음). */
    @Override
    public Optional<Integer> reserveApiCallNumber(LocalDate day, int cap) {
        ApiUsage u = apiUsage.getOrDefault(day, new ApiUsage(day, 0, 0, 0, 0, 0));
        if (cap <= 0 || u.calls() >= cap) {
            return Optional.empty();
        }
        apiUsage.put(day, new ApiUsage(day, u.calls() + 1, u.inputTokens(), u.outputTokens(), u.cacheReadTokens(),
                u.cacheWriteTokens(), u.estCostUsd(), u.estCostCalls()));
        return Optional.of(u.calls() + 1);
    }

    @Override
    public void releaseApiCall(LocalDate day) {
        ApiUsage u = apiUsage.get(day);
        if (u != null) {
            apiUsage.put(day, new ApiUsage(day, Math.max(0, u.calls() - 1), u.inputTokens(), u.outputTokens(),
                    u.cacheReadTokens(), u.cacheWriteTokens(), u.estCostUsd(), u.estCostCalls()));
        }
    }

    @Override
    public void addApiTokens(LocalDate day, Long inputTokens, Long outputTokens, Long cacheReadTokens,
                             Long cacheWriteTokens, Double estCostUsd) {
        ApiUsage u = apiUsage.getOrDefault(day, new ApiUsage(day, 0, 0, 0, 0, 0));
        // 삼항 연산자로 쓰면 Double·double이 섞여 null을 언박싱합니다 — 나눠 씁니다.
        Double cost = u.estCostUsd();
        if (estCostUsd != null) {
            cost = (cost == null ? 0.0 : cost) + estCostUsd;
        }
        apiUsage.put(day, new ApiUsage(day, u.calls(), u.inputTokens() + orZero(inputTokens),
                u.outputTokens() + orZero(outputTokens), u.cacheReadTokens() + orZero(cacheReadTokens),
                u.cacheWriteTokens() + orZero(cacheWriteTokens), cost, u.estCostCalls() + (estCostUsd == null ? 0 : 1)));
    }

    private static long orZero(Long value) {
        return value == null ? 0 : value;
    }

    // ------------------------------------------------------------------ 트랙레코드·선정
    /** (기준일, 그룹, CIK) 충돌 시 통째로 바꿉니다. 비유한 수치는 실제 저장소처럼 거절합니다. */
    @Override
    public void upsertTrackRecord(TrackRecordRow r) {
        for (Double value : java.util.Arrays.asList(r.cumReturnPct(), r.cagrPct(), r.volPct(), r.mddPct(), r.sharpe(),
                r.excessVsSpyPct(), r.coverageMin(), r.coverageAvg())) {
            if (value != null && !Double.isFinite(value)) {
                throw new IllegalArgumentException("유한하지 않은 수치: " + r);
            }
        }
        trackRecords.computeIfAbsent(r.asOfDate(), k -> new TreeMap<>()).put(r.groupCode() + ":" + r.cik(),
                new TrackRecordRow(r.asOfDate(), r.cik(), r.windowYears(), r.metric(), r.periodsUsed(),
                        r.periodsTotal(), r.firstFilingDate(), r.lastFilingDate(), r.cumReturnPct(), r.cagrPct(),
                        r.volPct(), r.mddPct(), r.sharpe(), r.excessVsSpyPct(), r.coverageMin(), r.coverageAvg(),
                        r.eligible(), r.ineligibleReason(), r.rank(), r.periods(), r.settingsVersion(),
                        r.computedAt() == null ? dbNow : r.computedAt(), r.groupCode(), r.dataSource()));
    }

    @Override
    public int deleteTrackRecords(LocalDate asOf, String groupCode) {
        TrackRecordRow.requireGroup(groupCode);
        TreeMap<String, TrackRecordRow> rows = trackRecords.get(asOf);
        if (rows == null) {
            return 0;
        }
        int before = rows.size();
        rows.values().removeIf(r -> r.groupCode().equals(groupCode));
        if (rows.isEmpty()) {
            trackRecords.remove(asOf);
        }
        return before - rows.size();
    }

    /** 그 그룹만, 순위 순(없는 것은 뒤), CIK 순. */
    @Override
    public List<TrackRecordRow> trackRecords(LocalDate asOf, String groupCode) {
        TrackRecordRow.requireGroup(groupCode);
        return trackRecords.getOrDefault(asOf, new TreeMap<>()).values().stream()
                .filter(r -> r.groupCode().equals(groupCode))
                .sorted(Comparator.comparing(TrackRecordRow::rank, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(TrackRecordRow::cik))
                .toList();
    }

    @Override
    public Optional<LocalDate> latestTrackRecordAsOf(String groupCode) {
        TrackRecordRow.requireGroup(groupCode);
        return trackRecords.descendingMap().entrySet().stream()
                .filter(e -> e.getValue().values().stream().anyMatch(r -> r.groupCode().equals(groupCode)))
                .map(Map.Entry::getKey).findFirst();
    }

    @Override
    public boolean insertSelectionIfAbsent(Selection s) {
        if (selections.containsKey(s.asOfDate())) {
            return false;
        }
        selections.put(s.asOfDate(), new Selection(s.asOfDate(), s.selectedCiks(),
                s.ranking() == null ? new ObjectMapper().createArrayNode() : s.ranking(), s.settingsVersion(), dbNow));
        return true;
    }

    /** 최근 기준일 순. */
    @Override
    public List<Selection> selections() {
        return new ArrayList<>(selections.descendingMap().values());
    }

    @Override
    public Optional<Selection> selectionOnOrBefore(LocalDate date) {
        return Optional.ofNullable(selections.floorEntry(date)).map(Map.Entry::getValue);
    }

    // ------------------------------------------------------------------ 결정·게이트
    /** (책, 거래일, 종류) 유일 — 이미 있으면 empty. */
    @Override
    public Optional<Long> insertDecisionIfAbsent(Decision d) {
        if (decisionFor(d.bookCode(), d.asOfTradingDate(), d.kind()).isPresent()) {
            return Optional.empty();
        }
        long id = ++sequence;
        decisions.put(id, new Decision(id, d.bookCode(), d.asOfTradingDate(), d.kind(),
                d.decidedAt() == null ? dbNow : d.decidedAt(), d.status(), d.model(), d.frameworkVersion(),
                d.settingsVersion(), d.selectionAsOf(), d.targetExposurePct(), d.packet(), d.packetHash(),
                d.responseRaw(), d.response(), d.usage(), d.error(), d.noteIds(), d.pricesFinal(), d.latencyMs(),
                d.retryCount(), d.packetText()));
        return Optional.of(id);
    }

    /** {@link #decision(long)}(결정 한 건 전체 — 패킷 포함)를 부른 횟수. 목록 화면이 행마다 통째로 읽지 않는지 봅니다(QA-253). */
    int decisionReads;

    @Override
    public Optional<Decision> decision(long id) {
        decisionReads++;
        return Optional.ofNullable(decisions.get(id));
    }

    @Override
    public Map<Long, CheckpointAnswer> checkpointAnswers(java.util.Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();   // 실제 저장소와 같게 — 불변 빈 Map(null 키 조회는 NullPointerException)
        }
        Map<Long, CheckpointAnswer> out = new java.util.HashMap<>();
        for (Long id : ids) {
            Decision d = decisions.get(id);
            if (d != null) {
                JsonNode response = d.response();
                JsonNode action = response == null ? null : response.get("action");
                JsonNode superseded = response == null ? null : response.get("supersededOrders");
                out.put(id, new CheckpointAnswer(id, d.status(), action == null || action.isNull() ? null : action.asString(),
                        superseded != null && superseded.isArray() ? superseded.size() : null));
            }
        }
        return out;
    }

    @Override
    public java.util.Set<Long> decisionIds(String code, String kind) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code) && d.kind().equals(kind))
                .map(Decision::id).collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
    }

    @Override
    public Optional<Decision> decisionFor(String code, LocalDate tradingDate, String kind) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code)
                && d.asOfTradingDate().equals(tradingDate) && d.kind().equals(kind)).findFirst();
    }

    @Override
    public boolean hasDecisionWithSelection(String code, java.util.Collection<String> kinds, LocalDate selectionAsOf) {
        return selectionAsOf != null && decisions.values().stream().anyMatch(d -> d.bookCode().equals(code)
                && kinds.contains(d.kind()) && selectionAsOf.equals(d.selectionAsOf()) && !"SKIPPED".equals(d.status()));
    }

    @Override
    public List<LocalDate> decisionDates(String code, java.util.Collection<String> kinds, String status, LocalDate from) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code) && kinds.contains(d.kind())
                        && d.status().equals(status) && (from == null || !d.asOfTradingDate().isBefore(from)))
                .map(Decision::asOfTradingDate).distinct().sorted().toList();
    }

    @Override
    public List<DecisionConditions> decisionConditions(String code, int limit) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code))
                .filter(d -> d.response() != null && d.response().has("schemaVersion")
                        && d.response().get("conditions") != null && d.response().get("conditions").isArray())
                .sorted(Comparator.comparing(Decision::asOfTradingDate).thenComparing(Decision::decidedAt)
                        .thenComparing(Decision::id).reversed())
                .limit(limit)
                .map(d -> new DecisionConditions(d.id(), d.asOfTradingDate(), d.kind(), d.response().get("conditions")))
                .toList();
    }

    @Override
    public List<DecisionFacts> decisionFacts(String code) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code))
                .sorted(Comparator.comparing(Decision::asOfTradingDate).thenComparing(Decision::id))
                .map(d -> new DecisionFacts(d.id(), d.asOfTradingDate(), d.kind(), d.status(), facts(d)))
                .toList();
    }

    /** {@link PaperStore#decisionFacts}의 SQL 뽑기와 같은 모양(응답에 없는 칸은 JSON null). */
    private static JsonNode facts(Decision d) {
        tools.jackson.databind.node.JsonNodeFactory nodes = tools.jackson.databind.node.JsonNodeFactory.instance;
        JsonNode response = d.response();
        boolean selecting = "INITIAL".equals(d.kind()) || "REBALANCE".equals(d.kind());
        JsonNode input = response == null ? null : response.get("input");
        JsonNode settings = response == null ? null : response.get("settings");
        tools.jackson.databind.node.ObjectNode out = nodes.objectNode();
        out.set("holdings", orNull(response == null ? null : response.get("holdings")));
        out.set("cashLikeTickers", orNull(settings == null ? null : settings.get("cashLikeTickers")));
        out.set("selection", orNull(selecting && response != null ? response.get("selection") : null));
        out.set("lockedOut", orNull(selecting && input != null ? input.get("lockedOut") : null));
        JsonNode raw = selecting && input != null ? input.get("members") : null;
        if (raw != null && raw.isArray()) {
            tools.jackson.databind.node.ArrayNode members = nodes.arrayNode();
            for (JsonNode member : raw) {
                tools.jackson.databind.node.ObjectNode row = nodes.objectNode();
                row.set("code", orNull(member.get("code")));
                row.set("name", orNull(member.get("name")));
                JsonNode reasons = member.get("reasons");
                if (reasons != null && reasons.isArray()) {
                    tools.jackson.databind.node.ArrayNode labels = nodes.arrayNode();
                    reasons.forEach(reason -> labels.add(orNull(reason.get("reason"))));
                    row.set("reasons", labels);
                } else {
                    row.set("reasons", nodes.nullNode());
                }
                members.add(row);
            }
            out.set("members", members);
        } else {
            out.set("members", nodes.nullNode());
        }
        return out;
    }

    private static JsonNode orNull(JsonNode node) {
        return node == null ? tools.jackson.databind.node.JsonNodeFactory.instance.nullNode() : node;
    }

    @Override
    public List<OrderFill> fillsWithOrders(String code) {
        return fills.values().stream().filter(f -> f.bookCode().equals(code))
                .sorted(Comparator.comparing(Fill::observationDate).thenComparing(Fill::id))
                .map(f -> new OrderFill(orders.get(f.orderId()), f)).filter(of -> of.order() != null).toList();
    }

    @Override
    public Map<Long, Integer> skippedIntradayPlans(String code, java.util.Collection<Long> sourceDecisionIds, String reasonPrefix) {
        Map<Long, Integer> out = new HashMap<>();
        intradayPlans.values().stream().filter(p -> p.bookCode().equals(code) && "SKIPPED".equals(p.status()) && p.reason() != null
                        && p.reason().startsWith(reasonPrefix) && sourceDecisionIds.contains(p.sourceDecisionId()))
                .forEach(p -> out.merge(p.sourceDecisionId(), 1, Integer::sum));
        return out;
    }

    @Override
    public List<DecisionSummary> decisions(String code, int limit) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code))
                .sorted(Comparator.comparing(Decision::asOfTradingDate).thenComparing(Decision::decidedAt)
                        .thenComparing(Decision::id).reversed())
                .limit(limit)
                .map(d -> {
                    List<Order> made = ordersByDecision(d.id());
                    JsonNode summary = d.response() == null ? null : d.response().get("summary");
                    return new DecisionSummary(d.id(), d.bookCode(), d.asOfTradingDate(), d.kind(), d.decidedAt(),
                            d.status(), d.model(), d.frameworkVersion(), d.settingsVersion(), d.selectionAsOf(),
                            d.targetExposurePct(), summary == null || summary.isNull() ? null : summary.asString(""),
                            d.error(), d.pricesFinal(), made.size(),
                            (int) made.stream().filter(o -> "REJECTED".equals(o.status())).count());
                }).toList();
    }

    @Override
    public void updateDecision(long id, String status, JsonNode response, String error) {
        Decision d = decisions.get(id);
        decisions.put(id, new Decision(d.id(), d.bookCode(), d.asOfTradingDate(), d.kind(), d.decidedAt(), status,
                d.model(), d.frameworkVersion(), d.settingsVersion(), d.selectionAsOf(), d.targetExposurePct(),
                d.packet(), d.packetHash(), d.responseRaw(), response == null ? d.response() : response, d.usage(),
                error, d.noteIds(), d.pricesFinal(), d.latencyMs(), d.retryCount(), d.packetText()));
    }

    /** API 오류이고 아직 재시도하지 않은 행만 통째로 바꾸고 재시도 수 +1(실제 저장소의 조건과 같음). */
    @Override
    public boolean updateDecisionRetry(Decision d) {
        Decision old = decisions.get(d.id());
        if (old == null || !"API_ERROR".equals(old.status()) || old.retryCount() != 0) {
            return false;
        }
        decisions.put(d.id(), new Decision(old.id(), old.bookCode(), old.asOfTradingDate(), old.kind(),
                d.decidedAt() == null ? dbNow : d.decidedAt(), d.status(), d.model(), d.frameworkVersion(),
                d.settingsVersion(), d.selectionAsOf(), d.targetExposurePct(), d.packet(), d.packetHash(),
                d.responseRaw(), d.response(), d.usage(), d.error(), d.noteIds(), d.pricesFinal(), d.latencyMs(),
                old.retryCount() + 1, d.packetText()));
        return true;
    }

    List<Decision> decisionsOf(String code) {
        return decisions.values().stream().filter(d -> d.bookCode().equals(code)).toList();
    }

    @Override
    public boolean insertGateIfAbsent(GateRow g) {
        if (gates.containsKey(g.tradingDate())) {
            return false;
        }
        gates.put(g.tradingDate(), new GateRow(g.tradingDate(), g.inputs(), g.level(),
                g.streaks() == null ? new ObjectMapper().createObjectNode() : g.streaks(), dbNow));
        return true;
    }

    @Override
    public Optional<GateRow> gate(LocalDate tradingDate) {
        return Optional.ofNullable(gates.get(tradingDate));
    }

    @Override
    public Optional<GateRow> latestGateBefore(LocalDate tradingDate) {
        return Optional.ofNullable(gates.lowerEntry(tradingDate)).map(Map.Entry::getValue);
    }

    @Override
    public List<GateRow> recentGate(int limit) {
        return gates.descendingMap().values().stream().limit(limit).toList();
    }

    // ------------------------------------------------------------------ 프레임·제안·메모(단계 3b)
    TreeMap<Integer, FrameworkVersion> frameworks = new TreeMap<>();
    TreeMap<Long, FrameworkProposal> proposals = new TreeMap<>();
    TreeMap<Long, Note> notes = new TreeMap<>();

    /** 번호가 이미 있으면 false(ON CONFLICT DO NOTHING). */
    @Override
    public boolean insertFrameworkVersionIfAbsent(FrameworkVersion v) {
        if (frameworks.containsKey(v.version())) {
            return false;
        }
        frameworks.put(v.version(), new FrameworkVersion(v.version(), v.body(), v.rendered(), v.renderedTokensEst(),
                v.changelog(), v.sourceProposalId(), dbNow));
        return true;
    }

    @Override
    public Optional<FrameworkVersion> currentFramework() {
        return Optional.ofNullable(frameworks.lastEntry()).map(Map.Entry::getValue);
    }

    @Override
    public Optional<FrameworkVersion> frameworkVersion(int version) {
        return Optional.ofNullable(frameworks.get(version));
    }

    @Override
    public List<JsonNode> frameworkBodies() {
        return frameworks.values().stream().map(FrameworkVersion::body).toList();
    }

    @Override
    public List<FrameworkVersionSummary> frameworkVersions() {
        List<FrameworkVersionSummary> out = new ArrayList<>();
        frameworks.descendingMap().values().forEach(v -> out.add(new FrameworkVersionSummary(v.version(),
                text(v.body(), "title"), text(v.body(), "status"), v.changelog(), v.sourceProposalId(),
                v.renderedTokensEst(), v.createdAt())));
        return out;
    }

    /**
     * 거래일별 주식 비중 — 실제 저장소의 SQL과 같은 규칙: 응답에 holdings 배열이 있는 결정만, 같은 날은 나중 결정(결정 시각 → 번호), 현금성 제외 합,
     * 현금성 밖 줄의 비중이 숫자가 아니면 그날은 뺌, 보유가 없으면 0.
     */
    @Override
    public java.util.NavigableMap<LocalDate, java.math.BigDecimal> ruleStockWeights(String bookCode,
                                                                                 java.util.Collection<String> cashLike) {
        TreeMap<LocalDate, Decision> latest = new TreeMap<>();
        decisions.values().stream()
                .filter(d -> d.bookCode().equals(bookCode) && d.response() != null && d.response().path("holdings").isArray())
                .sorted(Comparator.comparing(Decision::decidedAt, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(Decision::id))
                .forEach(d -> latest.put(d.asOfTradingDate(), d));
        TreeMap<LocalDate, java.math.BigDecimal> out = new TreeMap<>();
        latest.forEach((date, d) -> {
            java.math.BigDecimal sum = java.math.BigDecimal.ZERO;
            for (JsonNode holding : d.response().get("holdings")) {
                if (cashLike.contains(holding.path("code").asString(""))) {
                    continue;
                }
                JsonNode weight = holding.get("weightPct");
                if (weight == null || !weight.isNumber()) {
                    return;
                }
                sum = sum.add(weight.decimalValue());
            }
            out.put(date, sum);
        });
        return out;
    }

    /** 판마다 그 책 결정에 처음 쓰인 거래일(같으면 번호 순). */
    @Override
    public List<FrameworkBoundary> frameworkBoundaries(String bookCode) {
        TreeMap<Integer, LocalDate> first = new TreeMap<>();
        for (Decision d : decisions.values()) {
            if (d.bookCode().equals(bookCode) && d.frameworkVersion() != null) {
                first.merge(d.frameworkVersion(), d.asOfTradingDate(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        return first.entrySet().stream()
                .map(e -> new FrameworkBoundary(e.getValue(), e.getKey(), frameworks.containsKey(e.getKey())
                        ? text(frameworks.get(e.getKey()).body(), "status") : null))
                .sorted(Comparator.comparing(FrameworkBoundary::tradingDate)
                        .thenComparing(FrameworkBoundary::version))
                .toList();
    }

    @Override
    public long insertProposal(FrameworkProposal p) {
        if (!"PENDING".equals(p.status()) && !"FAILED".equals(p.status())) {
            throw new IllegalArgumentException("새 제안의 상태는 PENDING·FAILED입니다: " + p.status());
        }
        long id = ++sequence;
        proposals.put(id, new FrameworkProposal(id, p.noteId(), p.baseVersion(), p.requestText(), p.model(),
                p.response(), p.responseRaw(), p.status(), p.error(), null, dbNow, null));
        return id;
    }

    @Override
    public Optional<FrameworkProposal> proposal(long id) {
        return Optional.ofNullable(proposals.get(id));
    }

    @Override
    public List<FrameworkProposal> recentProposals(int limit) {
        return proposals.descendingMap().values().stream().limit(limit).toList();
    }

    @Override
    public boolean decideProposal(long id, String status, Integer resultVersion) {
        FrameworkProposal p = proposals.get(id);
        if (p == null || !"PENDING".equals(p.status())) {
            return false;
        }
        proposals.put(id, new FrameworkProposal(p.id(), p.noteId(), p.baseVersion(), p.requestText(), p.model(),
                p.response(), p.responseRaw(), status, p.error(), resultVersion, p.createdAt(), dbNow));
        return true;
    }

    @Override
    public long insertNote(Note n) {
        long id = ++sequence;
        notes.put(id, new Note(id, n.kind(), n.asOfDate(), n.expiresOn(), n.title(), n.body(), false, dbNow,
                n.market()));
        return id;
    }

    @Override
    public Optional<Note> note(long id) {
        return Optional.ofNullable(notes.get(id));
    }

    private static final Comparator<Note> NEWEST_NOTE_FIRST = Comparator.comparing(Note::asOfDate)
            .thenComparing(Note::id).reversed();

    /** 그 시장 메모만(실제 저장소의 WHERE market과 같음 — 시장을 받지 않는 옛 시그니처는 PaperStore가 미국으로 넘김). */
    @Override
    public List<Note> notes(String market, boolean includeExpired, LocalDate today) {
        return notes.values().stream().filter(n -> n.market().equals(market))
                .filter(n -> includeExpired || (!n.archived() && (n.expiresOn() == null || !n.expiresOn().isBefore(today))))
                .sorted(NEWEST_NOTE_FIRST).toList();
    }

    @Override
    public List<Note> activeMarketNotes(String market, LocalDate asOf) {
        return notes.values().stream()
                .filter(n -> n.market().equals(market) && "MARKET".equals(n.kind()) && !n.archived()
                        && !n.asOfDate().isAfter(asOf) && (n.expiresOn() == null || !n.expiresOn().isBefore(asOf)))
                .sorted(NEWEST_NOTE_FIRST).toList();
    }

    @Override
    public boolean archiveNote(long id) {
        Note n = notes.get(id);
        if (n == null) {
            return false;
        }
        notes.put(id, new Note(n.id(), n.kind(), n.asOfDate(), n.expiresOn(), n.title(), n.body(), true, n.createdAt(),
                n.market()));
        return true;
    }

    // ------------------------------------------------------------------ 주간 복기(V12 — V14부터 시장마다)
    /** 미국 복기(주 → 행) — 시험들이 그대로 읽고 씁니다. */
    TreeMap<LocalDate, Review> reviews = new TreeMap<>();
    /** 미국 밖 시장의 복기(시장 → 주 → 행) — 실제 저장소의 기본키 (market, week_ending)과 같은 칸 나누기. */
    Map<String, TreeMap<LocalDate, Review>> otherReviews = new HashMap<>();

    /** 그 시장의 복기 표(미국은 {@link #reviews}). */
    TreeMap<LocalDate, Review> reviewsOf(String market) {
        return Book.MARKET_US.equals(market) ? reviews : otherReviews.computeIfAbsent(market, m -> new TreeMap<>());
    }

    /**
     * 그 시장·그 주가 이미 있으면 false(ON CONFLICT (market, week_ending) DO NOTHING). 입력 문자열이 JSON이 아니면 실제 저장소처럼
     * 거절합니다.
     */
    @Override
    public boolean insertReviewIfAbsent(Review r) {
        requireJson(r.inputText());
        requireProposal(r.proposalId());
        TreeMap<LocalDate, Review> table = reviewsOf(r.market());
        if (table.containsKey(r.weekEnding())) {
            return false;
        }
        table.put(r.weekEnding(), withCreatedAt(r, r.retryCount(), r.createdAt() == null ? dbNow : r.createdAt()));
        return true;
    }

    @Override
    public Optional<Review> review(String market, LocalDate weekEnding) {
        return Optional.ofNullable(reviewsOf(market).get(weekEnding));
    }

    /** 그 시장, 주 최근 순. 판정 수는 OK 행의 verdicts 배열만 세고 그 밖은 null(실제 저장소의 SQL과 같음). */
    @Override
    public List<ReviewSummary> reviews(String market, int limit) {
        return reviewsOf(market).descendingMap().values().stream().limit(limit).map(r -> {
            FrameworkProposal p = r.proposalId() == null ? null : proposals.get(r.proposalId());
            JsonNode verdicts = r.response() == null ? null : r.response().get("verdicts");
            boolean counted = Review.OK.equals(r.status()) && verdicts != null && verdicts.isArray();
            return new ReviewSummary(r.weekEnding(), r.windowWeeks(), r.status(), r.model(), r.error(), r.proposalId(),
                    p == null ? null : p.status(), r.frameworkVersion(), r.retryCount(),
                    counted ? count(verdicts, ReviewSummary.HELD) : null,
                    counted ? count(verdicts, ReviewSummary.REFUTED) : null,
                    counted ? count(verdicts, ReviewSummary.UNDETERMINED) : null, r.createdAt());
        }).toList();
    }

    /**
     * API 오류·형식 오류(QA-475 — 수동 실행만 부름)이고 아직 재시도하지 않은 행만 통째로 바꾸고 재시도 수 +1(실제 저장소의 조건과
     * 같음).
     */
    @Override
    public boolean updateReviewRetry(Review r) {
        requireJson(r.inputText());
        requireProposal(r.proposalId());
        TreeMap<LocalDate, Review> table = reviewsOf(r.market());
        Review old = table.get(r.weekEnding());
        if (old == null || !(Review.API_ERROR.equals(old.status()) || Review.FORMAT_ERROR.equals(old.status()))
                || old.retryCount() != 0) {
            return false;
        }
        table.put(r.weekEnding(), withCreatedAt(r, old.retryCount() + 1, r.createdAt() == null ? dbNow : r.createdAt()));
        return true;
    }

    /** 그 시장·그 주에 이은 제안이 아직 없을 때만. 없는 제안 번호는 외래키처럼 거절합니다. */
    @Override
    public boolean linkReviewProposal(String market, LocalDate weekEnding, long proposalId) {
        TreeMap<LocalDate, Review> table = reviewsOf(market);
        Review r = table.get(weekEnding);
        if (r == null || r.proposalId() != null) {
            return false;
        }
        requireProposal(proposalId);
        table.put(weekEnding, new Review(r.weekEnding(), r.windowWeeks(), r.input(), r.inputText(), r.response(),
                r.responseRaw(), r.model(), r.usage(), r.status(), r.error(), proposalId, r.frameworkVersion(),
                r.retryCount(), r.createdAt(), r.market()));
        return true;
    }

    private static Review withCreatedAt(Review r, int retryCount, Instant createdAt) {
        return new Review(r.weekEnding(), r.windowWeeks(), r.input(), r.inputText(), r.response(), r.responseRaw(),
                r.model(), r.usage(), r.status(), r.error(), r.proposalId(), r.frameworkVersion(), retryCount, createdAt,
                r.market());
    }

    /** 없는 제안 번호는 외래키(paper_reviews_proposal_id_fkey)처럼 거절합니다. */
    private void requireProposal(Long proposalId) {
        if (proposalId != null && !proposals.containsKey(proposalId)) {
            throw new org.springframework.dao.DataIntegrityViolationException(
                    "paper_reviews_proposal_id_fkey: " + proposalId);
        }
    }

    private static Integer count(JsonNode verdicts, String value) {
        int n = 0;
        for (JsonNode v : verdicts) {
            if (value.equals(text(v, "thesisHeld"))) {
                n++;
            }
        }
        return n;
    }

    private static void requireJson(String text) {
        if (text == null) {
            return;
        }
        try {
            new ObjectMapper().readTree(text);
        } catch (tools.jackson.core.JacksonException e) {
            throw new IllegalArgumentException("input_text는 입력 JSON 문자열이어야 합니다: " + e.getOriginalMessage());
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString("");
    }

    // ------------------------------------------------------------------ 장중 확인(V18)
    private static String checkpointKey(String code, LocalDate session) {
        return code + "|" + session;
    }

    /** PaperStore와 같은 규칙 — 없으면 PLANNED로 넣고, PLANNED 행만 이번 값으로 바꾸며, 끝난 행은 그대로(false). */
    @Override
    public boolean upsertPlannedCheckpoint(Checkpoint row) {
        if (!decisions.containsKey(row.sourceDecisionId())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_checkpoints_source_decision_id_fkey: "
                    + row.sourceDecisionId());
        }
        String key = checkpointKey(row.bookCode(), row.sessionDate());
        Checkpoint existing = checkpoints.get(key);
        if (existing != null && !"PLANNED".equals(existing.status())) {
            return false;
        }
        checkpoints.put(key, new Checkpoint(row.bookCode(), row.sessionDate(), row.atLocal(), row.feed(), row.watch(),
                row.question(), row.sourceDecisionId(), existing == null ? null : existing.checkpointDecisionId(), "PLANNED",
                null, existing == null ? null : existing.lagSeconds(), existing == null ? null : existing.calledAt(),
                existing == null ? dbNow : existing.createdAt(), dbNow));
        return true;
    }

    @Override
    public Optional<Checkpoint> checkpoint(String code, LocalDate session) {
        return Optional.ofNullable(checkpoints.get(checkpointKey(code, session)));
    }

    @Override
    public List<Checkpoint> plannedCheckpoints(String code) {
        return checkpoints.values().stream().filter(c -> c.bookCode().equals(code) && "PLANNED".equals(c.status()))
                .sorted(Comparator.comparing(Checkpoint::sessionDate)).toList();
    }

    @Override
    public int markCheckpoint(String code, LocalDate session, String fromStatus, String status, String reason,
                              Long checkpointDecisionId, Integer lagSeconds, Instant calledAt) {
        String key = checkpointKey(code, session);
        Checkpoint c = checkpoints.get(key);
        if (c == null || !c.status().equals(fromStatus)) {
            return 0;
        }
        checkpoints.put(key, new Checkpoint(c.bookCode(), c.sessionDate(), c.atLocal(), c.feed(), c.watch(), c.question(),
                c.sourceDecisionId(), checkpointDecisionId, status, reason, lagSeconds, calledAt, c.createdAt(), dbNow));
        return 1;
    }

    @Override
    public List<Checkpoint> recentCheckpoints(String code, int limit) {
        return checkpoints.values().stream().filter(c -> c.bookCode().equals(code))
                .sorted(Comparator.comparing(Checkpoint::sessionDate).reversed()).limit(limit).toList();
    }

    @Override
    public List<Integer> recentCheckpointLags(String code, String feed, int limit) {
        return checkpoints.values().stream().filter(c -> c.bookCode().equals(code) && c.feed().equals(feed)
                        && "DONE".equals(c.status()) && c.lagSeconds() != null)
                .sorted(Comparator.comparing(Checkpoint::sessionDate).reversed()).limit(limit).map(Checkpoint::lagSeconds)
                .toList();
    }

    private static String intradayKey(String code, LocalDate session, int slot) {
        return code + "|" + session + "|" + slot;
    }

    /** PaperStore와 같은 규칙 — 없으면 PLANNED로 넣고, PLANNED·SUPERSEDED 행만 이번 값(출처·사건 포함)으로 바꾸며, 끝난 행은 그대로(false). 순번은 1~3(V27 CHECK). */
    @Override
    public boolean upsertPlannedIntradayPlan(IntradayPlan row) {
        if (!decisions.containsKey(row.sourceDecisionId())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_intraday_plans_source_decision_id_fkey: "
                    + row.sourceDecisionId());
        }
        if (row.slot() < 1 || row.slot() > 3 || row.atLocal().getSecond() != 0
                || !PaperStore.IntradayPlan.ORIGINS.contains(row.origin())) {
            throw new org.springframework.dao.DataIntegrityViolationException("paper_intraday_plans CHECK: 순번 " + row.slot()
                    + " · 시각 " + row.atLocal() + " · 출처 " + row.origin());
        }
        String key = intradayKey(row.bookCode(), row.sessionDate(), row.slot());
        IntradayPlan existing = intradayPlans.get(key);
        if (existing != null && !"PLANNED".equals(existing.status()) && !"SUPERSEDED".equals(existing.status())) {
            return false;
        }
        intradayPlans.put(key, new IntradayPlan(row.bookCode(), row.sessionDate(), row.slot(), row.atLocal(), row.feed(),
                row.watch(), row.question(), row.variant(), row.manual(), row.sourceDecisionId(), row.requestedByDecisionId(),
                existing == null ? null : existing.intradayDecisionId(), "PLANNED", null,
                existing == null ? null : existing.lagSeconds(), existing == null ? null : existing.calledAt(),
                existing == null ? dbNow : existing.createdAt(), dbNow, row.origin(),
                row.trigger() == null || row.trigger().isNull() ? null : row.trigger()));
        return true;
    }

    /** PaperStore와 같은 규칙 — PLANNED 행에만 사건을 붙임(출처 그대로). */
    @Override
    public boolean attachIntradayTrigger(String code, LocalDate session, int slot, JsonNode trigger) {
        String key = intradayKey(code, session, slot);
        IntradayPlan p = intradayPlans.get(key);
        if (p == null || !"PLANNED".equals(p.status())) {
            return false;
        }
        intradayPlans.put(key, new IntradayPlan(p.bookCode(), p.sessionDate(), p.slot(), p.atLocal(), p.feed(), p.watch(),
                p.question(), p.variant(), p.manual(), p.sourceDecisionId(), p.requestedByDecisionId(), p.intradayDecisionId(),
                p.status(), p.reason(), p.lagSeconds(), p.calledAt(), p.createdAt(), dbNow, p.origin(),
                trigger == null || trigger.isNull() ? null : trigger));
        return true;
    }

    @Override
    public List<IntradayPlan> intradayPlans(String code, LocalDate session) {
        return intradayPlans.values().stream().filter(p -> p.bookCode().equals(code) && p.sessionDate().equals(session))
                .sorted(Comparator.comparingInt(IntradayPlan::slot)).toList();
    }

    @Override
    public List<IntradayPlan> plannedIntradayPlans(java.util.Collection<String> codes) {
        return intradayPlans.values().stream().filter(p -> codes.contains(p.bookCode()) && "PLANNED".equals(p.status()))
                .sorted(Comparator.comparing(IntradayPlan::sessionDate).thenComparing(IntradayPlan::atLocal)
                        .thenComparing(IntradayPlan::bookCode).thenComparingInt(IntradayPlan::slot)).toList();
    }

    @Override
    public int markIntradayPlan(String code, LocalDate session, int slot, String fromStatus, String status, String reason,
                                Long intradayDecisionId, Integer lagSeconds, Instant calledAt) {
        String key = intradayKey(code, session, slot);
        IntradayPlan p = intradayPlans.get(key);
        if (p == null || !p.status().equals(fromStatus)) {
            return 0;
        }
        intradayPlans.put(key, new IntradayPlan(p.bookCode(), p.sessionDate(), p.slot(), p.atLocal(), p.feed(), p.watch(),
                p.question(), p.variant(), p.manual(), p.sourceDecisionId(), p.requestedByDecisionId(), intradayDecisionId, status,
                reason, lagSeconds, calledAt, p.createdAt(), dbNow, p.origin(), p.trigger()));
        return 1;
    }

    @Override
    public int supersedeIntradayPlans(String code, LocalDate session, int fromSlot, String reason) {
        int closed = 0;
        for (IntradayPlan p : intradayPlans(code, session)) {
            if (p.slot() >= fromSlot && "PLANNED".equals(p.status())) {
                closed += markIntradayPlan(code, session, p.slot(), "PLANNED", "SUPERSEDED", reason, p.intradayDecisionId(),
                        p.lagSeconds(), p.calledAt());
            }
        }
        return closed;
    }

    @Override
    public List<IntradayPlan> recentIntradayPlans(String code, int limit) {
        return intradayPlans.values().stream().filter(p -> p.bookCode().equals(code))
                .sorted(Comparator.comparing(IntradayPlan::sessionDate).reversed().thenComparingInt(IntradayPlan::slot))
                .limit(limit).toList();
    }

    @Override
    public List<Integer> recentIntradayLags(String code, String feed, int limit) {
        return intradayPlans.values().stream().filter(p -> p.bookCode().equals(code) && p.feed().equals(feed)
                        && "DONE".equals(p.status()) && p.lagSeconds() != null)
                .sorted(Comparator.comparing(IntradayPlan::sessionDate).reversed()
                        .thenComparing(Comparator.comparingInt(IntradayPlan::slot).reversed()))
                .limit(limit).map(IntradayPlan::lagSeconds).toList();
    }

    @Override
    public void resetBook(String code) {
        checkpoints.values().removeIf(c -> c.bookCode().equals(code));
        intradayPlans.values().removeIf(p -> p.bookCode().equals(code));
        decisions.values().removeIf(d -> d.bookCode().equals(code));
        orders.values().removeIf(o -> o.bookCode().equals(code));
        ledgerHoldMarks.keySet().removeIf(id -> !orders.containsKey(id));
        fills.values().removeIf(f -> f.bookCode().equals(code));
        confirmations.keySet().removeIf(id -> !fills.containsKey(id));
        costAdjustments.keySet().removeIf(id -> !fills.containsKey(id));
        execs.keySet().removeIf(id -> !orders.containsKey(id));
        positions.remove(code);
        corpHolds.remove(code);
        refVolumes.remove(code);
        lockouts.remove(code);
        nav.remove(code);
        states.remove(code);
    }

    /** 표 전체의 얕은 복사(레코드는 바뀌지 않으니 표만 복사하면 됨). */
    private record Snapshot(Map<String, Book> books, Map<String, BookState> states,
                            Map<String, TreeMap<String, Position>> positions,
                            Map<String, TreeMap<String, String>> corpHolds, Map<String, TreeMap<String, Long>> refVolumes,
                            Map<String, TreeMap<String, Lockout>> lockouts, TreeMap<Long, Order> orders,
                            TreeMap<Long, LedgerHold> ledgerHoldMarks, TreeMap<Long, Fill> fills, TreeMap<Long, FillConfirmation> confirmations,
                            TreeMap<Long, CostAdjustment> costAdjustments,
                            TreeMap<Long, OrderExec> execs, TreeMap<String, Checkpoint> checkpoints,
                            TreeMap<String, IntradayPlan> intradayPlans, Map<String, TreeMap<LocalDate, NavRow>> nav,
                            List<JobRun> jobRuns, Map<String, StartPrice> startPrices, SettingsRow settings,
                            TreeMap<LocalDate, TreeMap<String, TrackRecordRow>> trackRecords,
                            TreeMap<LocalDate, Selection> selections, TreeMap<Long, Decision> decisions,
                            TreeMap<LocalDate, GateRow> gates, TreeMap<Integer, FrameworkVersion> frameworks,
                            TreeMap<Long, FrameworkProposal> proposals, TreeMap<Long, Note> notes,
                            TreeMap<LocalDate, ApiUsage> apiUsage, TreeMap<LocalDate, Review> reviews,
                            Map<String, TreeMap<LocalDate, Review>> otherReviews) {
        Snapshot(FakePaperStore s) {
            this(new TreeMap<>(s.books), new TreeMap<>(s.states), deep(s.positions), deep(s.corpHolds),
                    deep(s.refVolumes), deep(s.lockouts),
                    new TreeMap<>(s.orders), new TreeMap<>(s.ledgerHoldMarks), new TreeMap<>(s.fills), new TreeMap<>(s.confirmations),
                    new TreeMap<>(s.costAdjustments),
                    new TreeMap<>(s.execs), new TreeMap<>(s.checkpoints), new TreeMap<>(s.intradayPlans), deep(s.nav),
                    new ArrayList<>(s.jobRuns),
                    new TreeMap<>(s.startPrices), s.settings, deepDates(s.trackRecords), new TreeMap<>(s.selections),
                    new TreeMap<>(s.decisions), new TreeMap<>(s.gates), new TreeMap<>(s.frameworks),
                    new TreeMap<>(s.proposals), new TreeMap<>(s.notes), new TreeMap<>(s.apiUsage),
                    new TreeMap<>(s.reviews), deep(s.otherReviews));
        }

        void restore(FakePaperStore s) {
            s.books = books;
            s.states = states;
            s.positions = positions;
            s.corpHolds = corpHolds;
            s.refVolumes = refVolumes;
            s.lockouts = lockouts;
            s.orders = orders;
            s.ledgerHoldMarks = ledgerHoldMarks;
            s.fills = fills;
            s.confirmations = confirmations;
            s.costAdjustments = costAdjustments;
            s.execs = execs;
            s.checkpoints = checkpoints;
            s.intradayPlans = intradayPlans;
            s.nav = nav;
            s.jobRuns = jobRuns;
            s.startPrices = startPrices;
            s.settings = settings;
            s.trackRecords = trackRecords;
            s.selections = selections;
            s.decisions = decisions;
            s.gates = gates;
            s.frameworks = frameworks;
            s.proposals = proposals;
            s.notes = notes;
            s.apiUsage = apiUsage;
            s.reviews = reviews;
            s.otherReviews = otherReviews;
        }

        private static TreeMap<LocalDate, TreeMap<String, TrackRecordRow>> deepDates(
                TreeMap<LocalDate, TreeMap<String, TrackRecordRow>> in) {
            TreeMap<LocalDate, TreeMap<String, TrackRecordRow>> out = new TreeMap<>();
            in.forEach((k, v) -> out.put(k, new TreeMap<>(v)));
            return out;
        }

        private static <K, X> Map<String, TreeMap<K, X>> deep(Map<String, TreeMap<K, X>> in) {
            Map<String, TreeMap<K, X>> out = new HashMap<>();
            in.forEach((k, v) -> out.put(k, new TreeMap<>(v)));
            return out;
        }
    }
}
