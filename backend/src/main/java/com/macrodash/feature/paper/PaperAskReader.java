package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.analytics.CarriedConditions;
import com.macrodash.read.StoreReader;
import com.macrodash.store.BriefingStore;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.DecisionSummary;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.IntradayPlan;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Review;
import com.macrodash.store.PaperStore.ReviewSummary;
import com.macrodash.support.AskSource;
import com.macrodash.support.Json;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 문답(ADR 0059)이 모의 매매 기록을 읽는 유일한 통로 — 화면 문답과 텔레그램 문답이 함께 씁니다. 장부·결정·설정을 바꾸지 않습니다.
 *
 * <p>스스로 {@code StoreReader.quietly}로 감싸 수집을 깨우지 않고, 표가 없으면 빈 값을 줍니다. 목록은 계좌마다 하나입니다({@link #briefing}만 다름) —
 * 시작 전 계좌와 비교 기준 계좌(BENCHMARK)는 뺍니다. {@code market}은 {@code US}·{@code KR}입니다.
 *
 * <p>본문({@link AskSource#body})의 값은 단위를 붙인 글, 그 글의 목록, 또는 {칸 이름: 글}인 줄의 목록 셋 가운데 하나입니다. 모르는 값은 {@value #EMPTY}로 적습니다.
 */
@Service
public class PaperAskReader {

    /** 그날 산 계좌가 그날의 결정을 남기는 종류 — 규칙 계좌의 재선정 날은 정기 결정 대신 REBALANCE라, SCHEDULED만 보면 실제로 산 날을 건너뜁니다. */
    private static final Set<String> REGULAR = Set.of(RuleBookService.SCHEDULED, RuleBookService.REBALANCE, RuleBookService.INITIAL);
    /** 최근 정기 결정을 찾는 범위(결정 수) — 하루에 정기 하나, 장중 판단 셋, 수동 몇 건이라 한 달이 넘습니다. */
    private static final int DECISIONS_BACK = 200;
    private static final int REVIEWS_BACK = 26;
    private static final int ORDERS_BACK = 50;
    private static final int FILLS = 10;
    private static final String EMPTY = "—";
    private static final String NONE = "없음";
    /** 보유 자료에서 장부에 체결로 적히지 않은 스탑의 칸 — 체결된 스탑은 {@link #LOCKOUTS}에 있어, '없음'이 '스탑이 나지 않았다'로 읽히지 않게 이름에 범위를 적습니다. */
    private static final String STOPS = "대기 중이거나 체결 없이 끝난 스탑 매도(체결된 것은 '재진입 금지'에)";
    private static final String LOCKOUTS = "재진입 금지";
    private static final String KR_LEDGER_TIME = FreeTiming.label(KrPaperMarket.COLLECT_AFTER) + " KST";
    /**
     * 밤 처리를 기다리는 한국 주문이 있을 때의 한 줄 — 장중 체결 기록(ADR 0045)을 켜도 관문에 걸린 스탑은 밤에 적히므로 스위치와 상관없이 맞는 글입니다.
     * 밤 처리가 끝났는데도 대기인 주문은 상태에 그 사실을 적으므로({@link #afterNight}) 이 글은 '대기'뿐인 주문만 말합니다.
     */
    private static final String KR_PENDING = "한국 장부는 체결을 거래일 " + KR_LEDGER_TIME + " 뒤에 한꺼번에 적음(장중 시장가로 낸 감시 스탑은 장중 기록 설정을 켰으면 먼저 적힐 수 있음)"
            + " — 상태가 '대기'뿐이면 그 처리 전이라, 시각이 지났어도 체결되지 않았다는 뜻이 아님";

    private final PaperStore store;
    private final BriefingStore briefings;
    private final PaperQueryService query;
    private final PaperMarkets markets;
    private final StoreReader reader;
    private final Clock clock;

    @Autowired
    PaperAskReader(PaperStore store, BriefingStore briefings, PaperQueryService query, PaperMarkets markets, StoreReader reader) {
        this(store, briefings, query, markets, reader, Clock.systemUTC());
    }

    /** 테스트용 — 시계를 바꿉니다. */
    PaperAskReader(PaperStore store, BriefingStore briefings, PaperQueryService query, PaperMarkets markets, StoreReader reader, Clock clock) {
        this.store = store;
        this.briefings = briefings;
        this.query = query;
        this.markets = markets;
        this.reader = reader;
        this.clock = clock;
    }

    /** 계좌마다 최근 정기 결정 — 그보다 나중의 수동 결정이 있으면 '수동 결정'이라고 적어 함께. */
    public List<AskSource> decisions(String market) {
        return each(market, this::decision);
    }

    /** 계좌마다 그 세션의 장중 판단 — 최근 정기 결정과 기준일이 같은 것과, 하지 않은 판단의 까닭. */
    public List<AskSource> intraday(String market) {
        return each(market, this::intradayOf);
    }

    /** 계좌마다 보유와 스탑 — 장부의 마지막 가격이라 실시간이 아닙니다. */
    public List<AskSource> holdings(String market) {
        return each(market, this::holdingsOf);
    }

    /** 계좌마다 보유 논거·무효화 조건과 이어받은 조건. */
    public List<AskSource> conditions(String market) {
        return each(market, this::conditionsOf);
    }

    /** 최근 주간 복기(정상으로 끝난 것). */
    public Optional<AskSource> review(String market) {
        return read(market, view -> store.reviews(market, REVIEWS_BACK).stream().filter(r -> Review.OK.equals(r.status())).findFirst()
                .flatMap(summary -> store.review(market, summary.weekEnding()).map(r -> review(view, summary, r.response()))));
    }

    /** 최근 마감 브리핑 — 많아야 둘: 코드가 만든 사실(aiWritten=false)과 AI의 해석(aiWritten=true, 없으면 뺌). */
    public List<AskSource> briefing(String market) {
        return latestBriefing(market).map(row -> read(market, view -> Optional.of(briefing(view, row))).orElse(List.of())).orElse(List.of());
    }

    /** 계좌마다 대기 주문 — 텔레그램 명령 전용. */
    public List<AskSource> orders(String market) {
        return each(market, (view, book) -> {
            List<Order> pending = store.ordersByStatus(book.code(), PaperBooks.ORDER_PENDING);
            Map<String, Object> body = orderHead(view, book);
            body.put("대기 주문", pending.isEmpty() ? NONE : pending.stream().map(o -> {
                Map<String, Object> row = order(view, book, o);
                row.put("만료일", text(o.expiresOn()));
                return row;
            }).toList());
            return Optional.of(source("orders", view, book, "대기 주문", clock.instant(), "holdings", false, body));
        });
    }

    /** 계좌마다 최근 체결 — 텔레그램 명령 전용. */
    public List<AskSource> fills(String market) {
        return each(market, (view, book) -> {
            List<Fill> recent = store.recentFills(book.code(), FILLS);
            Map<String, Object> body = head(view, book);
            body.put("최근 체결", recent.isEmpty() ? NONE : recent.stream().map(f -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("종목", view.name(f.ticker()));
                row.put("구분", side(f.side()));
                row.put("수량", number(f.qty(), 0) + "주");
                row.put("체결가", money(book, f.price()));
                row.put("체결 시각", stamp(f.observedAt()));
                return row;
            }).toList());
            return Optional.of(source("fills", view, book, "최근 체결", recent.isEmpty() ? null : recent.get(0).observedAt(), "holdings", false, body));
        });
    }

    /** 정기 작업의 상태 — 텔레그램 명령 전용. */
    public Optional<AskSource> status(String market) {
        return read(market, view -> {
            Map<String, Object> status = query.status(market);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("시장", view.label());
            body.put("정기 작업", Boolean.TRUE.equals(status.get("enabled")) ? "켜짐" : "꺼짐");
            if (status.get("dormantReason") != null) {
                body.put("쉬는 까닭", text(status.get("dormantReason")));
            }
            Map<?, ?> quotes = map(status.get("quotes"));
            body.put("가격 수집 시각", text(quotes.get("collectedAtKst")));
            body.put("가격 기준일", text(quotes.get("barDate")) + (Boolean.TRUE.equals(quotes.get("stale")) ? " (오래된 값)" : ""));
            Map<?, ?> today = map(map(status.get("apiUsage")).get("today"));
            body.put("오늘 AI 호출", today.isEmpty() ? EMPTY : text(today.get("calls")) + "건 / 상한 " + text(today.get("cap")) + "건");
            body.put("설정 판", text(status.get("settingsVersion")));
            List<Map<String, Object>> jobs = new ArrayList<>();
            for (Object item : status.get("jobs") instanceof List<?> list ? list : List.of()) {
                Map<?, ?> job = map(item);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("작업", text(job.get("job")));
                row.put("끝난 시각", text(job.get("finishedAtKst")));
                row.put("결과", text(job.get("outcome")));
                jobs.add(row);
            }
            body.put("최근 작업", jobs.isEmpty() ? NONE : jobs);
            return Optional.of(new AskSource("status:" + market, "모의매매(" + view.label() + ") 상태", clock.instant(), view.href(""), false, body));
        });
    }

    /** 최근 마감 브리핑의 보낸 글 그대로(텔레그램 서식 포함) — 텔레그램 {@code /briefing} 전용. */
    public Optional<String> briefingMessage(String market) {
        return latestBriefing(market).map(BriefingStore.Row::message).filter(message -> !message.isBlank());
    }

    /**
     * 질문에 나온 종목이 어느 시장 것인지 고르는 표 — 지금 보유한 종목의 코드 → 이름(미국은 이름도 티커). 모델 입력으로 쓰지 않습니다.
     */
    public Map<String, String> heldNames(String market) {
        return read(market, view -> {
            Map<String, String> out = new LinkedHashMap<>();
            view.books().forEach(book -> store.positions(book.code())
                    .forEach(p -> out.put(p.ticker(), view.names().getOrDefault(p.ticker(), p.ticker()))));
            return Optional.of(out);
        }).orElse(Map.of());
    }

    // ------------------------------------------------------------------ 읽기
    /** 읽기 한 번의 시장 문맥 — 달력은 목표 세션을 적는 데만 씁니다. */
    private record View(String market, boolean korea, List<Book> books, Map<String, String> names, MarketRun run) {

        String label() {
            return korea ? "한국" : "미국";
        }

        String href(String tab) {
            return "/paper/" + market.toLowerCase(Locale.ROOT) + (tab.isEmpty() ? "" : "/" + tab);
        }

        String name(String ticker) {
            String name = names.get(ticker);
            return name == null || name.isBlank() ? ticker : name + "(" + ticker + ")";
        }

        /** 그 결정이 겨눈 세션 — 달력이 모르는 해면 null. */
        LocalDate target(LocalDate asOf) {
            try {
                return run.calendar().nextTradingDay(asOf);
            } catch (CalendarUnavailableException e) {
                return null;
            }
        }

        /** 한국 장부가 처리한 저장본이 덮는 세션 — 달력이 모르는 해면 null. */
        LocalDate krSession(Instant collectedAt) {
            try {
                return KrPaperMarket.targetSession(collectedAt, run.calendar());
            } catch (CalendarUnavailableException e) {
                return null;
            }
        }
    }

    private <T> Optional<T> read(String market, Function<View, Optional<T>> work) {
        if (!store.ready()) {
            return Optional.empty();
        }
        return reader.quietly(() -> {
            PaperMarket definition = markets.requested(market);
            List<Book> books = store.books(market).stream()
                    .filter(b -> !PaperBooks.KIND_BENCHMARK.equals(b.kind()) && !PaperBooks.NOT_STARTED.equals(b.status()))
                    .sorted(Comparator.comparing(Book::code, definition.bookOrder())).toList();
            Map<String, String> names = new LinkedHashMap<>();
            map(query.names(market).get("names")).forEach((code, name) -> names.put(String.valueOf(code), String.valueOf(name)));
            return work.apply(new View(market, Book.MARKET_KR.equals(market), books, names, markets.open(definition)));
        });
    }

    private List<AskSource> each(String market, BiFunction<View, Book, Optional<AskSource>> work) {
        return read(market, view -> Optional.of(view.books().stream().flatMap(book -> work.apply(view, book).stream()).toList())).orElse(List.of());
    }

    private Optional<BriefingStore.Row> latestBriefing(String market) {
        return briefings.ready() ? briefings.latest(market) : Optional.empty();
    }

    /** 최근 정기 결정과, 그보다 나중에 낸 수동 결정(없으면 null). */
    private record Latest(DecisionSummary regular, DecisionSummary manual) {
    }

    private Optional<Latest> latest(Book book) {
        DecisionSummary manual = null;
        for (DecisionSummary d : store.decisions(book.code(), DECISIONS_BACK)) {
            if (REGULAR.contains(d.kind())) {
                return Optional.of(new Latest(d, manual));
            }
            if (manual == null && RuleBookService.MANUAL.equals(d.kind())) {
                manual = d;
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------------ 결정
    private Optional<AskSource> decision(View view, Book book) {
        Latest latest = latest(book).orElse(null);
        Decision d = latest == null ? null : store.decision(latest.regular().id()).orElse(null);
        if (d == null) {
            return Optional.empty();
        }
        Map<String, Object> body = orderHead(view, book);
        List<Map<String, Object>> reasons = new ArrayList<>();
        describe(view, book, d, "", body, reasons);
        if (latest.manual() != null) {
            store.decision(latest.manual().id()).ifPresent(m -> describe(view, book, m, "수동 결정 ", body, reasons));
        }
        // 스탑 매도는 결정이 낸 주문이 아닙니다 — 빼면 '왜 팔았어?'에 판 적이 없다고 답하게 됩니다.
        Map<Long, Fill> filled = new LinkedHashMap<>();
        store.recentFills(book.code(), ORDERS_BACK).forEach(f -> filled.put(f.orderId(), f));
        putRows(body, "결정 없이 코드가 낸 주문(스탑 등)", current(view, book, d.asOfTradingDate(), filled).stream()
                .filter(o -> o.decisionId() == null).map(o -> {
                    Map<String, Object> row = order(view, book, o);
                    row.put("출처", PaperBooks.SOURCE_STOP.equals(o.source()) ? "스탑(최고가에서 정한 비율만큼 내리면 매도)" : text(o.source()));
                    stop(book, o, row);
                    Fill fill = filled.get(o.id());
                    if (fill != null) {
                        row.put("체결가", money(book, fill.price()));
                        row.put("체결한 날", fill.observationDate().toString());
                    }
                    put(row, "근거", first(o.reason(), "text", "note", "detection"));
                    return row;
                }).toList());
        // 주문마다의 근거는 길어 맨 뒤에 둡니다 — 자료가 길이를 넘으면 뒤의 줄부터 빠집니다.
        if (!reasons.isEmpty()) {
            body.put("주문의 근거", reasons);
        }
        LocalDate session = session(view, d);
        return Optional.of(source("decision", view, book, PaperNotifications.kindName(d.kind()) + " · "
                + (session == null ? "기준일 " + d.asOfTradingDate() : session + " 세션"), d.decidedAt(), "decisions", claude(book), body));
    }

    /**
     * 대기 주문 모두(앞)와, 최근 주문 가운데 체결한 날이나 겨눈 세션이 {@code since}(최근 정기 결정의 기준일 — 없으면 대기만)부터인 끝난 것. 결정과 보유 자료가
     * 함께 써 같은 스탑을 봅니다. 대기를 최근 주문 수로 자르면 거절된 주문이 쌓인 날 걸려 있는 스탑이 빠집니다.
     */
    private List<Order> current(View view, Book book, LocalDate since, Map<Long, Fill> filled) {
        List<Order> out = new ArrayList<>(store.ordersByStatus(book.code(), PaperBooks.ORDER_PENDING));
        if (since != null) {
            store.recentOrders(book.code(), ORDERS_BACK).stream().filter(o -> !PaperBooks.ORDER_PENDING.equals(o.status())).filter(o -> {
                Fill fill = filled.get(o.id());
                return !(fill == null ? targetSession(view, o) : fill.observationDate()).isBefore(since);
            }).forEach(out::add);
        }
        return out;
    }

    /**
     * 체결이 없는 주문이 겨눈 세션(체결했으면 체결한 날을 씁니다 — 거래정지로 며칠 밀릴 수 있음), 달력이 모르는 해면 기준일. 기준일로만 거르면 다음 정기
     * 결정이 난 뒤 앞 세션의 주문이 사라집니다.
     */
    private static LocalDate targetSession(View view, Order o) {
        return Objects.requireNonNullElse(knownTarget(view, o), o.asOfTradingDate());
    }

    /**
     * 주문이 겨눈 세션, 달력이 모르는 해면 null. 적힌 날짜의 뜻이 길마다 다릅니다: 장중 감시는 만료일이 그 세션이고, 관측가로 바로 판 것({@code IMMEDIATE})은
     * 기준일이 그 세션이며, 한국의 밤 감지는 기준일이 감지한 날이라 그다음 거래일에 팝니다.
     */
    private static LocalDate knownTarget(View view, Order o) {
        if (StopWatch.intradayStop(o) && o.expiresOn() != null) {
            return o.expiresOn();
        }
        return PaperBooks.IMMEDIATE.equals(o.timing()) ? o.asOfTradingDate() : view.target(o.asOfTradingDate());
    }

    /**
     * 한국 대기 주문의 상태에 덧붙일 말 — 겨눈 세션의 밤 처리 전이면(미국은 매시 적으므로 늘) 빈 글입니다. 장부가 그 세션을 이미 처리했는데도 대기면 아직
     * 적지 않은 것이 아니라 그 처리에서 체결되지 않은 것입니다(그날 1분봉 없음·기업행위 보류 등 — 만료 정리도 다음 밤 처리 때라 그때까지 대기로 남음).
     */
    private String afterNight(View view, Book book, Order o) {
        if (!view.korea()) {
            return "";
        }
        LocalDate target = knownTarget(view, o);
        Instant last = store.state(book.code()).map(BookState::lastProcessedCollectedAt).orElse(null);
        LocalDate processed = last == null ? null : view.krSession(last);
        if (target == null || (last != null && processed == null)) {
            return "(겨눈 세션의 밤 처리가 끝났는지 모름)";
        }
        return processed == null || processed.isBefore(target) ? ""
                : "(장부가 " + processed + " 세션까지 처리했지만 체결되지 않음 — 뒤의 처리에서 체결되거나 만료)";
    }

    /** 스탑이 걸린 날과 값 셋 — 관측가로 바로 판 스탑은 근거 문장이 없어 이 값이 '왜 팔았어?'의 답입니다. 밤에 감지한 스탑은 걸린 날과 체결한 날이 다릅니다. */
    private static void stop(Book book, Order o, Map<String, Object> row) {
        put(row, "스탑이 걸린 날", Json.asText(o.reason(), "barDate"));
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("산 뒤 최고가", "highWatermark");
        fields.put("스탑 가격", "stopPrice");
        // 미국의 시간별 스탑은 그 관측가에서 슬리피지를 뺀 값으로 바로 체결합니다. 나머지는 뒤의 시각에 팔아 체결가가 따로 있습니다.
        fields.put(PaperBooks.IMMEDIATE.equals(o.timing()) ? "스탑이 걸린 관측가(체결가는 여기서 슬리피지를 뺀 값)" : "스탑이 걸린 가격(체결가 아님)", "observedPrice");
        fields.forEach((name, field) -> {
            Double value = Json.asDouble(o.reason(), field);
            if (value != null) {
                row.put(name, money(book, value));
            }
        });
    }

    /** 출발 결정은 기준일 종가로 체결해 다음 세션을 겨누지 않습니다. */
    private static LocalDate session(View view, Decision d) {
        return RuleBookService.INITIAL.equals(d.kind()) ? null : view.target(d.asOfTradingDate());
    }

    private void describe(View view, Book book, Decision d, String prefix, Map<String, Object> body, List<Map<String, Object>> reasons) {
        JsonNode response = d.response();
        body.put(prefix + "종류", PaperNotifications.kindName(d.kind()));
        body.put(prefix + "시각", stamp(d.decidedAt()));
        body.put(prefix + "기준 거래일", text(d.asOfTradingDate()));
        LocalDate session = session(view, d);
        if (session != null) {
            body.put(prefix + "겨눈 세션", session.toString());
        }
        body.put(prefix + "상태", PaperNotifications.statusName(d.status()));
        if (d.targetExposurePct() != null) {
            body.put(prefix + "목표 주식 노출", percent(d.targetExposurePct()));
        }
        put(body, prefix + "요약", Json.asText(response, "summary"));
        put(body, prefix + "주문을 내지 않은 까닭", Json.asText(response, "noTradeReason"));
        put(body, prefix + "노출의 근거", Json.asText(response, "exposureRationale"));
        List<Order> orders = store.ordersByDecision(d.id());
        body.put(prefix + "주문", orders.isEmpty() ? NONE : orders.stream().map(o -> order(view, book, o)).toList());
        List<String> notes = strings(response, "notes");     // 규칙 계좌가 코드로 남긴 설명(사지 못한 종목과 까닭 등)
        if (!notes.isEmpty()) {
            body.put(prefix + "메모", notes);
        }
        for (Order o : orders) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("종목", view.name(o.ticker()));
            row.put("구분", side(o.side()));
            put(row, "근거", first(o.reason(), "thesis", "text", "note"));
            put(row, "무효화 조건", Json.asText(o.reason(), "invalidation"));
            if (row.size() > 2) {
                reasons.add(row);
            }
        }
    }

    private Map<String, Object> order(View view, Book book, Order o) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("종목", view.name(o.ticker()));
        row.put("구분", side(o.side()));
        row.put("크기", size(o));
        row.put("시점", text(PaperNotifications.timingName(o, view.korea())));
        row.put("상태", "REJECTED".equals(o.status()) ? "검증에서 거절" : PaperNotifications.orderStatusName(o.status())
                + (PaperBooks.ORDER_PENDING.equals(o.status()) ? afterNight(view, book, o) : ""));
        put(row, switch (o.status()) {
            case "REJECTED" -> "거절 사유";
            case PaperBooks.ORDER_CANCELLED -> "취소 사유";
            case PaperBooks.ORDER_EXPIRED -> "만료 사유";
            default -> "사유";
        }, o.rejectReason());
        return row;
    }

    private static String size(Order o) {
        if (o.qty() != null) {
            return number(o.qty(), 0) + "주";
        }
        if (PaperBooks.BUY.equals(o.side())) {
            return o.targetWeightPct() == null ? EMPTY : "목표 비중 " + percent(o.targetWeightPct());
        }
        return o.sellFraction() == null || o.sellFraction() >= 1.0 ? "보유 전량" : "보유의 " + percent(o.sellFraction() * 100);
    }

    // ------------------------------------------------------------------ 장중 판단
    private Optional<AskSource> intradayOf(View view, Book book) {
        DecisionSummary regular = latest(book).map(Latest::regular).orElse(null);
        if (regular == null) {
            return Optional.empty();
        }
        // 장중 판단의 기준일은 그 세션의 정기 결정과 같은 앞 거래일입니다.
        List<DecisionSummary> made = store.decisions(book.code(), DECISIONS_BACK).stream()
                .filter(d -> d.asOfTradingDate().equals(regular.asOfTradingDate())
                        && (RuleBookService.intraday(d.kind()) || RuleBookService.CHECKPOINT.equals(d.kind())))
                .sorted(Comparator.comparing(DecisionSummary::decidedAt)).toList();
        LocalDate session = view.target(regular.asOfTradingDate());
        List<IntradayPlan> undone = session == null ? List.of() : store.intradayPlans(book.code(), session).stream()
                .filter(p -> !PaperBooks.CHECKPOINT_DONE.equals(p.status())).toList();
        if (made.isEmpty() && undone.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> body = orderHead(view, book);
        body.put("세션", text(session));
        body.put("장중 판단", made.isEmpty() ? NONE : made.stream().map(d -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("종류", PaperNotifications.kindName(d.kind()));
            row.put("시각", stamp(d.decidedAt()));
            row.put("상태", PaperNotifications.statusName(d.status()));
            put(row, "요약", d.summary());
            put(row, "주문을 내지 않은 까닭", store.decision(d.id()).map(full -> Json.asText(full.response(), "noTradeReason")).orElse(null));
            List<Order> orders = store.ordersByDecision(d.id());
            row.put("주문", orders.isEmpty() ? NONE : String.join(" / ", orders.stream()
                    .map(o -> String.join(" · ", order(view, book, o).values().stream().map(String::valueOf).toList())).toList()));
            return row;
        }).toList());
        if (!undone.isEmpty()) {
            body.put("하지 않은 판단", undone.stream().map(p -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("확인 시각", FreeTiming.label(p.atLocal()) + (view.korea() ? " KST" : " ET"));
                row.put("상태", plan(p.status()));
                put(row, "까닭", p.reason());
                return row;
            }).toList());
        }
        return Optional.of(source("intraday", view, book, "장중 판단 · " + (session == null ? "기준일 " + regular.asOfTradingDate() : session + " 세션"),
                made.isEmpty() ? null : made.get(made.size() - 1).decidedAt(), "decisions", claude(book), body));
    }

    private static String plan(String status) {
        return switch (status) {
            case PaperBooks.CHECKPOINT_PLANNED -> "예정";
            case PaperBooks.CHECKPOINT_EXPIRED -> "시각이 지나 놓침";
            case PaperBooks.CHECKPOINT_SKIPPED -> "건너뜀";
            case PaperBooks.INTRADAY_SUPERSEDED -> "뒤 결정이 대신함";
            default -> status;
        };
    }

    // ------------------------------------------------------------------ 보유
    private Optional<AskSource> holdingsOf(View view, Book book) {
        BookState state = store.state(book.code()).orElse(null);
        if (state == null) {
            return Optional.empty();
        }
        Map<String, Object> positions = query.positions(book.code());
        Map<String, Object> body = head(view, book);
        body.put("참고", "장부의 마지막 관측 가격으로 매긴 값 — 실시간 시세가 아님");
        body.put("순자산", money(book, state.nav()));
        body.put("현금", money(book, state.cash()));
        body.put("주식 노출(현금성 종목 포함)", percent(state.exposurePct()));
        body.put("시작 뒤 수익률", signed(map(positions.get("book")).get("returnPct")));
        stops(view, book, body);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object item : positions.get("positions") instanceof List<?> list ? list : List.of()) {
            Map<?, ?> p = map(item);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("종목", view.name(text(p.get("ticker"))) + (Boolean.TRUE.equals(p.get("cashLike")) ? " [현금성]" : ""));
            row.put("수량", number(value(p.get("qty")), 0) + "주");
            row.put("비중", percent(value(p.get("weightPct"))));
            row.put("평가손익률", signed(p.get("unrealizedPct")));
            row.put("평균 매수가", money(book, value(p.get("avgCost"))));
            row.put("마지막 가격", money(book, value(p.get("lastPrice"))) + (p.get("lastPrice") != null && Boolean.TRUE.equals(p.get("priceStale")) ? " (이전 값)" : ""));
            row.put("가격 시각", text(p.get("lastPriceAtKst")));
            if (p.get("stopPrice") != null) {
                row.put("스탑 가격", money(book, value(p.get("stopPrice"))));
                row.put("스탑 가격 대비 마지막 가격", signed(p.get("stopDistancePct")));
            }
            row.put("산 날", text(p.get("openedOn")));
            if (p.get("holdingTradingDays") != null) {
                row.put("보유한 거래일", text(p.get("holdingTradingDays")) + "거래일");
            }
            put(row, "기업행위 보류", p.get("corpActionHold") == null ? null : text(p.get("corpActionHold")));
            rows.add(row);
        }
        body.put("보유 종목", rows.isEmpty() ? NONE : rows);
        List<Map<String, Object>> lockouts = new ArrayList<>();
        for (Object item : positions.get("lockouts") instanceof List<?> list ? list : List.of()) {
            Map<?, ?> lockout = map(item);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("종목", view.name(text(lockout.get("ticker"))));
            row.put("다시 사지 않는 마지막 거래일", text(lockout.get("untilTradingDate")));
            row.put("까닭", text(lockout.get("reason")));
            lockouts.add(row);
        }
        // 기한 안의 금지가 여럿일 수 있습니다(기한이 지난 것은 장부가 지움, 읽는 차례는 종목 순) — 길이를 넘으면 뒤의 줄부터 빠지므로 최근에 체결된 스탑을 앞에 둡니다.
        lockouts.sort(Comparator.comparing(row -> row.get("다시 사지 않는 마지막 거래일").toString(), Comparator.reverseOrder()));
        body.put(LOCKOUTS, lockouts.isEmpty() ? NONE : lockouts);
        return Optional.of(source("holdings", view, book, "보유와 스탑", state.lastObservedAt(), "holdings", false, body));
    }

    /**
     * 장부에 체결로 적히지 않은 스탑 매도({@link #STOPS}) — '손절 났어?'는 보유 자료만 읽는데, 체결을 적기 전의 스탑은 보유 줄에 스탑까지 여유가 있는 것처럼만
     * 보입니다(QA-1152). 범위는 결정 자료와 같습니다({@link #current}). 자료가 길이를 넘으면 뒤의 줄부터 빠지므로 보유 종목보다 앞에 둡니다.
     */
    private void stops(View view, Book book, Map<String, Object> body) {
        LocalDate since = latest(book).map(l -> l.regular().asOfTradingDate()).orElse(null);
        List<Order> found = current(view, book, since, Map.of()).stream()
                .filter(o -> stopSell(o) && !PaperBooks.ORDER_FILLED.equals(o.status())).toList();
        List<Map<String, Object>> rows = found.stream().map(o -> {
            Map<String, Object> row = order(view, book, o);
            stop(book, o, row);
            row.put("감지한 시각", stamp(o.createdAt()));
            if (PaperBooks.ORDER_PENDING.equals(o.status())) {
                row.put("체결 여부를 적는 때", recordedWhen(view, book, o));
            }
            return row;
        }).toList();
        body.put(STOPS, !rows.isEmpty() ? rows
                : NONE + (since == null ? "(정기 결정이 없어 대기만 봄)" : "(끝난 것은 " + since + " 세션부터 봄)"));
        if (found.stream().anyMatch(o -> PaperBooks.ORDER_PENDING.equals(o.status()))) {
            body.put("참고(대기 스탑)", "그 종목은 체결을 적을 때까지 '보유 종목'에 남음 — 거기의 스탑까지 여유는 지난 장부 처리 때 값");
        }
    }

    private static boolean stopSell(Order o) {
        return PaperBooks.SOURCE_STOP.equals(o.source()) && PaperBooks.SELL.equals(o.side());
    }

    /**
     * 대기 스탑의 체결 여부를 장부가 적는 때 — 미국은 시세를 받는 매시, 한국은 겨눈 세션의 밤(그 밤이 지났으면 날짜를 짓지 않고 다음 처리). 장중에 먼저 적힐 수
     * 있는 것은 장중 시장가로 낸 감시 스탑뿐입니다({@link KrIntradayFill#candidate}, ADR 0045).
     */
    private String recordedWhen(View view, Book book, Order o) {
        if (!view.korea()) {
            return "다음 장부 처리 때(시세를 한 시간마다 받은 뒤)";
        }
        if (!afterNight(view, book, o).isEmpty()) {
            return "다음 장부 처리 때";
        }
        return targetSession(view, o) + " " + KR_LEDGER_TIME + " 뒤 장부 처리 때"
                + (StopWatch.intradayStop(o) && PaperBooks.MARKET.equals(o.timing()) ? "(장중 기록 설정을 켰으면 그보다 먼저 적힐 수 있음)" : "");
    }

    // ------------------------------------------------------------------ 조건
    private Optional<AskSource> conditionsOf(View view, Book book) {
        Decision d = claude(book) ? latest(book).flatMap(l -> store.decision(l.regular().id())).orElse(null) : null;
        if (d == null) {
            return Optional.empty();
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        List<Map<String, Object>> checks = new ArrayList<>();
        for (JsonNode p : Json.array(Json.child(d.packet(), PacketBuilder.PORTFOLIO), "positions")) {
            JsonNode entry = p.get("entry");
            if (entry != null && entry.isObject()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("종목", view.name(text(Json.asText(p, "ticker"))));
                row.put("산 결정의 기준일", text(Json.asText(entry, "asOf")));
                put(row, "논거", Json.asText(entry, "thesis"));
                put(row, "무효화 조건", Json.asText(entry, "invalidation"));
                entries.add(row);
            }
            Json.array(Json.child(p, "checks"), "conditions").forEach(c -> checks.add(condition(view, c, true)));
        }
        JsonNode section = Json.child(d.packet(), Continuity.SECTION);
        // 종목을 붙인 조건은 보유 줄에 이미 있습니다.
        List<Map<String, Object>> carried = Json.array(section, "conditions").stream().filter(c -> Json.asText(c, "ticker") == null)
                .map(c -> condition(view, c, true)).toList();
        List<Map<String, Object>> left = Json.array(d.response(), "conditions").stream().map(c -> condition(view, c, false)).toList();
        if (entries.isEmpty() && checks.isEmpty() && carried.isEmpty() && left.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> body = head(view, book);
        body.put("참고", "값과 충족 여부는 " + stamp(d.decidedAt()) + " 결정 때 코드가 매긴 것 — 지금 값이 아님. 조건이 충족돼도 코드가 주문을 내지는 않음");
        putRows(body, "보유 종목의 논거", entries);
        putRows(body, "보유 종목의 조건", checks);
        putRows(body, "앞 결정에서 이어받은 조건", carried);
        putRows(body, "이번 결정이 새로 남긴 조건", left);
        put(body, "노출을 바꿀 계획", Json.asText(d.response(), "exposurePlan"));
        return Optional.of(source("conditions", view, book, "보유 논거와 조건 · 기준일 " + d.asOfTradingDate(), d.decidedAt(), "decisions", true, body));
    }

    private static Map<String, Object> condition(View view, JsonNode c, boolean evaluated) {
        String metric = Json.asText(c, "metric");
        String ticker = Json.asText(c, "ticker");
        Map<String, Object> row = new LinkedHashMap<>();
        // 결정의 응답은 시장 조건의 ticker를 빈 글자로 적습니다(이어받은 조건은 null).
        if (ticker != null && !ticker.isBlank()) {
            row.put("종목", view.name(ticker));
        }
        row.put("조건", (metric == null ? EMPTY : view.name(metric)) + " " + level(metric, Json.asDouble(c, "level"))
                + (CarriedConditions.ABOVE.equals(Json.asText(c, "op")) ? " 위" : " 아래"));
        put(row, "그때 할 일", Json.asText(c, "then"));
        if (evaluated) {
            row.put("결정 때 값", level(metric, Json.asDouble(c, "current")));
            row.put("충족 여부", text(Json.asText(c, "status")));
        }
        return row;
    }

    /** 조건의 값 — 외국인 순매수만 단위(억 원)를 알고, 나머지는 이름에 없으면 단위를 짐작하지 않습니다. */
    private static String level(String metric, Double value) {
        return value == null ? EMPTY : Briefing.wonCondition(metric) ? number(value, 2) + "억 원" : number(value, 4);
    }

    // ------------------------------------------------------------------ 복기·브리핑
    private AskSource review(View view, ReviewSummary summary, JsonNode response) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("시장", view.label() + " 모의 매매");
        body.put("복기한 주의 마지막 거래일", text(summary.weekEnding()));
        body.put("논거 판정", "유지 " + text(summary.held()) + "건 · 반증 " + text(summary.refuted()) + "건 · 판단불가 " + text(summary.undetermined()) + "건");
        body.put("반복된 오류", orNone(strings(response, "recurringErrors")));
        body.put("지킬 것", orNone(strings(response, "keep")));
        body.put("지켜볼 것", orNone(strings(response, "watchItems")));
        return new AskSource("review:" + view.market(), "주간 복기(" + view.label() + ") · " + summary.weekEnding() + " 주", summary.createdAt(),
                view.href("decisions"), true, body);
    }

    private static List<AskSource> briefing(View view, BriefingStore.Row row) {
        String title = "마감 브리핑(" + view.label() + ") · " + row.sessionDate() + " 세션";
        List<AskSource> out = new ArrayList<>();
        if (row.facts() != null) {
            out.add(new AskSource("briefing:" + view.market() + ":facts", title + "의 사실", row.createdAt(), null, false, facts(view, row.facts())));
        }
        if (row.response() != null) {
            Map<String, Object> body = new LinkedHashMap<>();
            put(body, "한 줄", Json.asText(row.response(), "headline"));
            put(body, "해석", Json.asText(row.response(), "reading"));
            put(body, "계좌", Json.asText(row.response(), "accounts"));
            List<String> tomorrow = strings(row.response(), "tomorrow");
            if (!tomorrow.isEmpty()) {
                body.put("다음 거래일에 볼 것", tomorrow);
            }
            put(body, "전략 의견", Json.asText(row.response(), "strategy"));
            put(body, "한계", Json.asText(row.response(), "caveats"));
            if (!body.isEmpty()) {
                out.add(new AskSource("briefing:" + view.market() + ":response", title + "의 AI 해석", row.createdAt(), null, true, body));
            }
        }
        return out;
    }

    /** 브리핑의 사실 — 안에 옮겨진 결정 요약과 조건은 모델이 쓴 글이라 뺍니다(각각 결정·조건 자료에 있음). */
    private static Map<String, Object> facts(View view, JsonNode facts) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("세션", text(Json.asText(facts, "session")));
        body.put("마감 시각", text(Json.asText(facts, "closeKst")));
        List<String> macro = Json.array(facts, "macro").stream().map(card -> text(Json.asText(card, "name")) + " " + number(Json.asDouble(card, "price"), 4)
                + (Json.asBoolean(card, Briefing.STALE) ? Briefing.carriedOver(card)
                        : Json.asDouble(card, "pct") == null ? "" : " (전일 대비 " + signed(Json.asDouble(card, "pct")) + ")")).toList();
        body.put("시장 값", orNone(macro));
        List<Map<String, Object>> books = new ArrayList<>();
        for (JsonNode b : Json.array(facts, "books")) {
            Book book = view.books().stream().filter(x -> x.code().equals(Json.asText(b, "code"))).findFirst().orElse(null);
            if (book == null) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("계좌", text(Json.asText(b, "label")));
            row.put("순자산", money(book, Json.asDouble(b, "nav")) + " (" + text(Json.asText(b, "navDate")) + " 기준)");
            row.put("하루 수익률", signed(Json.asDouble(b, "dayPct")));
            row.put("주식 노출(현금성 종목 포함)", percent(Json.asDouble(b, "exposurePct")));
            row.put("보유", joined(Json.array(b, "positions"), p -> view.name(text(Json.asText(p, "ticker"))) + " 비중 " + percent(Json.asDouble(p, "weightPct"))
                    + " 평가손익률 " + signed(Json.asDouble(p, "unrealizedPct"))));
            row.put("체결", joined(Json.array(b, "fills"), f -> view.name(text(Json.asText(f, "ticker"))) + " " + side(Json.asText(f, "side")) + " "
                    + number(Json.asDouble(f, "qty"), 0) + "주 " + money(book, Json.asDouble(f, "price")) + (Json.asBoolean(f, "stop") ? " [스탑]" : "")));
            row.put("대기 주문", joined(Json.array(b, "pending"), o -> view.name(text(Json.asText(o, "ticker"))) + " " + side(Json.asText(o, "side"))));
            books.add(row);
        }
        body.put("계좌", books.isEmpty() ? NONE : books);
        List<String> notes = strings(facts, "notes");
        if (!notes.isEmpty()) {
            body.put("참고", notes);
        }
        return body;
    }

    // ------------------------------------------------------------------ 조각
    private static Map<String, Object> head(View view, Book book) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("계좌", book.label() + " — " + view.label() + " 모의 매매");
        return body;
    }

    /** 주문을 싣는 자료의 머리 — 한국 계좌에 밤 처리를 기다리는 주문이 있으면 {@link #KR_PENDING}을 함께. */
    private Map<String, Object> orderHead(View view, Book book) {
        Map<String, Object> body = head(view, book);
        if (view.korea() && store.ordersByStatus(book.code(), PaperBooks.ORDER_PENDING).stream().anyMatch(o -> afterNight(view, book, o).isEmpty())) {
            body.put("참고", KR_PENDING);
        }
        return body;
    }

    private static AskSource source(String kind, View view, Book book, String title, Instant asOf, String tab, boolean aiWritten, Map<String, Object> body) {
        String label = book.label().startsWith(view.label()) ? book.label() : book.label() + "(" + view.label() + ")";     // 한국 계좌는 이름에 시장이 있음
        return new AskSource(kind + ":" + view.market() + ":" + book.code(), label + " " + title, asOf, view.href(tab), aiWritten, body);
    }

    private static boolean claude(Book book) {
        return PaperBooks.KIND_CLAUDE.equals(book.kind());
    }

    private static void put(Map<String, Object> out, String name, String value) {
        if (value != null && !value.isBlank()) {
            out.put(name, value.strip());
        }
    }

    private static void putRows(Map<String, Object> out, String name, List<Map<String, Object>> rows) {
        if (!rows.isEmpty()) {
            out.put(name, rows);
        }
    }

    private static Object orNone(List<String> rows) {
        return rows.isEmpty() ? NONE : rows;
    }

    private static String first(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = Json.asText(node, field);
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static List<String> strings(JsonNode node, String field) {
        return Json.array(node, field).stream().filter(JsonNode::isString).map(JsonNode::asString).filter(s -> !s.isBlank()).toList();
    }

    private static String joined(List<JsonNode> rows, Function<JsonNode, String> line) {
        return rows.isEmpty() ? NONE : String.join(" / ", rows.stream().map(line).toList());
    }

    private static Map<?, ?> map(Object value) {
        return value instanceof Map<?, ?> found ? found : Map.of();
    }

    private static Double value(Object number) {
        return number instanceof Number n ? n.doubleValue() : null;
    }

    private static String text(Object value) {
        return value == null ? EMPTY : String.valueOf(value);
    }

    private static String stamp(Instant at) {
        return at == null ? EMPTY : Kst.stamp(at);
    }

    private static String side(String side) {
        return PaperBooks.BUY.equals(side) ? "매수" : PaperBooks.SELL.equals(side) ? "매도" : text(side);
    }

    private static String percent(Double value) {
        return value == null ? EMPTY : number(value, 2) + "%";
    }

    private static String signed(Object value) {
        Double v = value(value);
        return v == null ? EMPTY : (v > 0 ? "+" : "") + number(v, 2) + "%";
    }

    /** 달러는 {@code $1,234.5}, 원은 {@code 71,200원}. */
    private static String money(Book book, Double value) {
        if (value == null) {
            return EMPTY;
        }
        return Book.CURRENCY_KRW.equals(book.currency()) ? number(value, 2) + "원" : (value < 0 ? "-$" : "$") + number(Math.abs(value), 2);
    }

    /** 쉼표를 넣고 소수 {@code scale}자리까지 — 뒤의 0은 적지 않습니다. */
    private static String number(Number value, int scale) {
        if (value == null || !Double.isFinite(value.doubleValue())) {
            return EMPTY;
        }
        BigDecimal rounded = BigDecimal.valueOf(value.doubleValue()).setScale(scale, RoundingMode.HALF_UP).stripTrailingZeros();
        return String.format(Locale.ROOT, "%,." + Math.max(0, rounded.scale()) + "f", rounded);
    }
}
