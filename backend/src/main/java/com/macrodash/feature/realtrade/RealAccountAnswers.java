package com.macrodash.feature.realtrade;

import com.macrodash.Kst;
import com.macrodash.store.ManualAccountStore;
import com.macrodash.store.RealTradeStore;
import com.macrodash.support.AccountAnswerSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 문답 화면의 계좌 카드({@link AccountAnswerSource}, ADR 0060)의 구현 — {@link RealTradeService#status}와 {@link ManualAccountService#view}가 이미 가진 값에서
 * <b>카드에 적을 칸만 하나씩 골라</b> 글로 만듭니다. 지도를 통째로 넘기지 않으므로 두 응답에 칸이 늘어도 카드에는 나오지 않습니다.
 *
 * <ul>
 *   <li>토스를 부르지 않습니다 — 실제 계좌의 금액·보유는 정기 작업이 마지막으로 읽은 값입니다. {@code REAL_*}은 상태만, {@code ISA_*}는 보기만 읽습니다(실제 매매
 *       상태는 수집기 스위치를 묻느라 몇 초 걸릴 수 있음).</li>
 *   <li>넣지 않는 것: 운용 평가액({@code equity} — 서버 상한이 걸린 값이라 상한이 드러남)·기준 평가액·한도·사건 원문·행 번호·주문 번호.</li>
 *   <li>스위치({@code ASK_ACCOUNT_CARDS_ENABLED}, 기본 꺼짐)가 꺼져 있으면 아무것도 읽지 않고 {@link AccountAnswerSource.State#OFF}입니다.</li>
 * </ul>
 */
@Component
class RealAccountAnswers implements AccountAnswerSource {

    private static final Logger log = LoggerFactory.getLogger(RealAccountAnswers.class);

    private static final String REAL_PATH = "/paper/kr/real";
    private static final String ISA_PATH = "/paper/kr/isa";
    static final int ORDERS_SHOWN = 20;
    private static final String NONE = "없음";
    private static final String UNKNOWN_SWITCH = "확인하지 못함";

    /** 코드 → 화면과 같은 이름표(frontend의 lib/realtrade.ts·lib/isa.ts — {@code RealAccountAnswersTest}가 대조). 모르는 코드는 코드 그대로 보입니다. */
    static final Map<String, String> SIDE = Map.of("BUY", "매수", "SELL", "매도");
    static final Map<String, String> PURPOSE = Map.of("SYNC", "시가 맞추기", "SYNC_AT", "개장 10분 뒤 맞추기", "SYNC_FOLLOWUP", "맞추기(시장가)",
            "MIRROR", "장중 따라 하기", "NEXT_CLOSE", "종가 따라 하기");
    static final Map<String, String> BROKER_STATUS = Map.of("PENDING", "체결 대기", "PENDING_CANCEL", "취소 대기", "PARTIAL_FILLED", "부분 체결",
            "FILLED", "체결 완료", "CANCELED", "취소 완료", "REJECTED", "거부됨", "CANCEL_REJECTED", "취소 거부", "REPLACED", "정정됨");
    static final Map<String, String> SEND_OUTCOME = Map.of("SENDING", "보내는 중", "ACCEPTED", "접수", "REJECTED", "거절", "UNKNOWN", "결과 모름",
            "NOT_SENT", "안 보냄");
    static final Map<String, String> INSTRUCTION_STATUS = Map.of("PLANNED", "미확인", "RECORDED", "확인함(잔고 반영)", "SKIPPED", "건너뜀",
            "SUPERSEDED", "새 지시로 바뀜");
    static final Map<String, String> SESSION_STATUS = Map.of("PLANNED", "지시 있음", "NONE", "지시 없음", "UNAVAILABLE", "못 만듦");
    private static final Map<String, String> STATE = Map.of(RealTradeStore.STATE_OFF, "꺼짐", RealTradeStore.STATE_LIVE, "켜짐",
            RealTradeStore.STATE_HALTED, "멈춤", RealTradeStore.STATE_STOPPING, "끄는 중");

    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(Kst.ZONE);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm").withZone(Kst.ZONE);

    private final RealTradeService realTrade;
    private final ManualAccountService isa;
    private final boolean enabled;

    RealAccountAnswers(RealTradeService realTrade, ManualAccountService isa,
                       @Value("${dashboard.ask.account-cards-enabled:false}") boolean enabled) {
        this.realTrade = realTrade;
        this.isa = isa;
        this.enabled = enabled;
    }

    @Override
    public Card card(Topic topic) {
        if (!enabled) {
            return empty(topic, State.OFF, "계좌 카드가 꺼져 있습니다(ASK_ACCOUNT_CARDS_ENABLED).");
        }
        try {
            return switch (topic) {
                case REAL_STATUS -> realStatus(topic);
                case REAL_ORDERS -> realOrders(topic);
                case REAL_VALUATION -> realValuation(topic);
                case ISA_PENDING -> isaPending(topic);
                case ISA_BALANCE -> isaBalance(topic);
            };
        } catch (RuntimeException e) {   // 예외 문구에는 계좌 값이 섞일 수 있어 클래스 이름만 적습니다
            log.warn("계좌 카드를 만들지 못했습니다: {} ({})", topic, e.getClass().getSimpleName());
            return empty(topic, State.UNAVAILABLE, "값을 읽지 못했습니다 — 화면에서 확인하세요.");
        }
    }

    // ------------------------------------------------------------------ 실제 매매
    private Card realStatus(Topic topic) {
        Map<String, Object> status = realTrade.status(RealTradeStore.MARKET_KR);
        if (!available(status)) {
            return empty(topic, State.EMPTY, text(status, "message"));
        }
        Map<String, Object> server = map(status, "serverEnabled");
        Boolean collector = (Boolean) server.get("collector");
        String serverReason = collector == null ? null : text(server, "reason");
        Map<String, Object> today = map(status, "today");
        String skip = text(today, "skipReason");
        List<Map<String, Object>> windows = list(today, "windows");
        String state = text(status, "state");
        String halt = text(status, "haltReason");
        List<Row> rows = List.of(
                new Row("상태", label(STATE, state)),
                new Row("수집기 스위치", collector == null ? UNKNOWN_SWITCH : onOff(collector) + (serverReason == null ? "" : "(" + serverReason + ")")),
                new Row("백엔드 스위치", onOff((Boolean) server.get("backend"))),
                new Row("매수 멈춤", (Boolean) status.get("buysPaused") ? "예" : "아니요"),
                new Row("멈춤 사유", halt == null && !RealTradeStore.STATE_HALTED.equals(state) ? NONE : halt),
                // 사유가 비면 '쉬지 않음'인지 정기 작업이 아직 판정하지 않은 것인지(창은 07:30부터 있고 판정은 첫 주문 시각 3분 전) 가를 수 없어 '없음'이라고 적지 않습니다.
                new Row("오늘 쉬는 사유", skip),
                new Row("오늘 창", windows.isEmpty() ? (skip == null ? null : NONE)
                        : windows.stream().map(RealAccountAnswers::window).collect(Collectors.joining(" · "))),
                new Row("미정리 주문", count(status, "unfinishedOrders")),
                new Row("취소 포기 주문", count(status, "cancelGaveUpOrders")),
                new Row("결과 모름 주문", count(status, "unresolvedOrders")),
                new Row("마지막 실행", at(status, "jobLastCycleAt")));
        return card(topic, instant(status, "serverTime"), "서버가 지금 가진 상태 — 토스를 새로 부르지 않음", rows, List.of(), List.of());
    }

    private Card realOrders(Topic topic) {
        Map<String, Object> status = realTrade.status(RealTradeStore.MARKET_KR);
        if (!available(status)) {
            return empty(topic, State.EMPTY, text(status, "message"));
        }
        List<Map<String, Object>> orders = list(status, "orders");
        if (orders.isEmpty()) {
            return empty(topic, State.EMPTY, "실제 주문 기록이 없습니다.");
        }
        String session = orders.stream().map(o -> text(o, "session")).max(String::compareTo).orElseThrow();   // yyyy-MM-dd라 글자순이 날짜순
        List<Map<String, Object>> latest = orders.stream().filter(o -> session.equals(text(o, "session"))).toList();
        List<List<String>> rows = latest.stream().limit(ORDERS_SHOWN).map(o -> cells(
                at(o, o.get("firstSentAt") != null ? "firstSentAt" : "createdAt"), label(SIDE, text(o, "side")), symbol(o), shares(number(o, "quantity")),
                orderResult(o), shares(number(o, "filledQuantity")), price(number(o, "averageFilledPrice")), won(number(o, "filledAmount")))).toList();
        List<String> notes = latest.size() > ORDERS_SHOWN ? List.of("최근 " + ORDERS_SHOWN + "건만 보입니다 — 나머지는 화면에서 확인하세요.") : List.of();
        return card(topic, instant(status, "serverTime"), "가장 최근 세션 — 체결은 정기 작업이 마지막으로 확인한 값",
                List.of(new Row("세션", session)),
                List.of(new Table("주문", List.of("시각", "방향", "종목", "수량", "결과", "체결 수량", "평균 체결가", "체결 금액"), rows)), notes);
    }

    private Card realValuation(Topic topic) {
        Map<String, Object> status = realTrade.status(RealTradeStore.MARKET_KR);
        if (!available(status)) {
            return empty(topic, State.EMPTY, text(status, "message"));
        }
        Map<String, Object> read = map(status, "lastPreflight");
        if (read.isEmpty()) {
            return empty(topic, State.EMPTY, "실제 매매 기능이 아직 읽은 값이 없습니다.");
        }
        List<Map<String, Object>> holdings = list(read, "holdings");
        List<List<String>> rows = new ArrayList<>();
        BigDecimal value = holdings.isEmpty() ? null : BigDecimal.ZERO;
        for (Map<String, Object> h : holdings) {
            BigDecimal quantity = number(h, "quantity");
            BigDecimal last = number(h, "lastPrice");
            BigDecimal worth = quantity == null || last == null ? null : quantity.multiply(last);
            value = value == null || worth == null ? null : value.add(worth);   // 하나라도 모르면 부분합을 내지 않음
            rows.add(cells(symbol(h), shares(quantity), price(last), won(worth)));
        }
        return card(topic, instant(read, "fetchedAt"), "실제 매매 기능이 마지막으로 읽은 값 — 토스를 새로 부르지 않음",
                List.of(new Row("총액", won(number(read, "total"))), new Row("매수 가능 금액", won(number(read, "cashBuyingPower"))),
                        new Row("보유 평가액", won(value)), new Row("읽은 시각", at(read, "fetchedAt"))),
                rows.isEmpty() ? List.of() : List.of(new Table("보유", List.of("종목", "수량", "마지막 가격", "평가액"), rows)),
                // 정말 보유가 없을 때와 재기동 뒤를 응답으로는 가를 수 없습니다(보유는 저장하지 않음).
                rows.isEmpty() ? List.of("보유 목록을 모름(재기동 뒤에는 다음 조회까지 비어 있음)") : List.of());
    }

    private static String window(Map<String, Object> window) {
        return label(PURPOSE, text(window, "kind")) + " " + CLOCK.format(instant(window, "start")) + "~" + CLOCK.format(instant(window, "end"));
    }

    /** 토스 상태가 있으면 그것, 없으면 보낸 결과 — 사유 코드가 있으면 괄호로. */
    private static String orderResult(Map<String, Object> order) {
        String broker = text(order, "brokerStatus");
        String result = broker != null ? label(BROKER_STATUS, broker) : label(SEND_OUTCOME, text(order, "sendOutcome"));
        String code = text(order, "outcomeCode");
        return result == null || code == null ? result : result + "(" + code + ")";
    }

    // ------------------------------------------------------------------ ISA
    private Card isaPending(Topic topic) {
        Map<String, Object> view = isa.view();
        if (!started(view)) {
            return notStarted(topic, view);
        }
        Map<String, Object> plan = map(view, "instructions");
        Map<String, Object> waiting = map(view, "waiting");
        List<Map<String, Object>> stops = list(view, "stopInstructions").stream()
                .filter(s -> ManualAccountStore.STATUS_PLANNED.equals(text(s, "status"))).toList();
        if (plan.isEmpty() && waiting.isEmpty() && stops.isEmpty()) {
            return empty(topic, State.EMPTY, "아직 만든 매매 지시가 없습니다.");
        }
        List<Row> rows = new ArrayList<>();
        List<Table> tables = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (!plan.isEmpty()) {
            String reason = text(plan, "reason");
            rows.add(new Row("세션", text(plan, "session")));
            rows.add(new Row("상태", label(SESSION_STATUS, text(plan, "status"))));
            rows.add(new Row("사유", reason == null ? NONE : ManualAccountJob.reasonLabel(reason)));
            List<List<String>> items = list(plan, "items").stream().map(i -> cells(label(SIDE, text(i, "side")), symbol(i), shares(number(i, "quantity")),
                    label(INSTRUCTION_STATUS, text(i, "status")))).toList();
            if (!items.isEmpty()) {
                tables.add(new Table("매매 지시", List.of("방향", "종목", "수량", "상태"), items));
            }
            if ((Boolean) plan.get("ledgerChanged")) {
                notes.add("지시를 만든 뒤 잔고가 바뀌었습니다 — 수량을 다시 확인하세요.");
            }
        }
        if (!waiting.isEmpty()) {
            rows.add(new Row("다음 지시 대기", text(waiting, "session") + " — " + ManualAccountJob.reasonLabel(text(waiting, "reason"))));
        }
        if (!stops.isEmpty()) {
            tables.add(new Table("대기 중 스탑 지시", List.of("세션", "방향", "종목", "수량"), stops.stream()
                    .map(s -> cells(text(s, "session"), label(SIDE, text(s, "side")), symbol(s), shares(number(s, "quantity")))).toList()));
        }
        return card(topic, instant(view, "serverTime"), "가장 최근에 만든 지시 — 확인·건너뜀은 ISA 탭에서", rows, tables, notes);
    }

    private Card isaBalance(Topic topic) {
        Map<String, Object> view = isa.view();
        if (!started(view)) {
            return notStarted(topic, view);
        }
        Map<String, Object> sum = map(view, "summary");
        List<Map<String, Object>> positions = list(view, "positions");
        @SuppressWarnings("unchecked")
        List<String> unpriced = (List<String>) sum.get("unpriced");
        boolean whole = unpriced.isEmpty();   // 가격을 모르는 종목이 있으면 아래 셋은 그 종목을 뺀 부분합이라 적지 않습니다
        String pct = percent(number(sum, "profitLossPct"));
        String profitLoss = signedWon(number(sum, "profitLoss"));
        List<Row> rows = List.of(new Row("현금", won(number(sum, "cash"))),
                new Row("평가액", whole ? won(number(sum, "marketValue")) : null),
                new Row("총자산", whole ? won(number(sum, "totalAsset")) : null),
                new Row("매입액", won(number(sum, "purchaseTotal"))),
                new Row("손익", !whole || profitLoss == null ? null : profitLoss + (pct == null ? "" : " (" + pct + ")")));
        List<List<String>> holdings = positions.stream()
                .map(p -> cells(symbol(p), shares(number(p, "quantity")), price(number(p, "lastPrice")), won(number(p, "marketValue")))).toList();
        List<String> notes = whole ? List.of() : List.of("가격을 모르는 종목 " + unpriced.size() + "개: " + positions.stream()
                .filter(p -> unpriced.contains(text(p, "symbol"))).map(RealAccountAnswers::symbol).collect(Collectors.joining(", ")));
        return card(topic, instant(view, "serverTime"), "직전 종가 기준 — 화면의 ISA 탭은 실시간 가격이라 다를 수 있습니다", rows,
                holdings.isEmpty() ? List.of() : List.of(new Table("보유", List.of("종목", "수량", "직전 종가", "평가액"), holdings)), notes);
    }

    private static boolean started(Map<String, Object> view) {
        return available(view) && (Boolean) view.get("started");
    }

    private static Card notStarted(Topic topic, Map<String, Object> view) {
        return empty(topic, State.EMPTY, available(view) ? "ISA 계좌를 아직 시작하지 않았습니다." : text(view, "message"));
    }

    // ------------------------------------------------------------------ 카드
    private static Card card(Topic topic, Instant asOf, String basis, List<Row> rows, List<Table> tables, List<String> notes) {
        return new Card(topic, State.OK, title(topic), asOf, basis, rows, tables, notes, path(topic));
    }

    /** 값이 없는 카드 — 제목과 같은 자료를 보는 화면 경로만. */
    private static Card empty(Topic topic, State state, String note) {
        return new Card(topic, state, title(topic), null, null, List.of(), List.of(), List.of(note), path(topic));
    }

    private static String title(Topic topic) {
        return switch (topic) {
            case REAL_STATUS -> "실제 매매 상태";
            case REAL_ORDERS -> "실제 주문";
            case REAL_VALUATION -> "실제 계좌 평가";
            case ISA_PENDING -> "ISA 지시";
            case ISA_BALANCE -> "ISA 잔고";
        };
    }

    private static String path(Topic topic) {
        return switch (topic) {
            case REAL_STATUS, REAL_ORDERS, REAL_VALUATION -> REAL_PATH;
            case ISA_PENDING, ISA_BALANCE -> ISA_PATH;
        };
    }

    // ------------------------------------------------------------------ 응답에서 칸 하나 읽기(모르면 null)
    private static boolean available(Map<String, Object> view) {
        return (Boolean) view.get("available");
    }

    private static String text(Map<String, Object> from, String key) {
        return (String) from.get(key);
    }

    private static BigDecimal number(Map<String, Object> from, String key) {
        Object value = from.get(key);
        return value == null ? null : new BigDecimal(value.toString());
    }

    private static Instant instant(Map<String, Object> from, String key) {
        String value = text(from, key);
        return value == null ? null : Instant.parse(value);
    }

    /** 안쪽 칸 묶음 — null이면 빈 묶음. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> from, String key) {
        return Objects.requireNonNullElse((Map<String, Object>) from.get(key), Map.of());
    }

    /** 안쪽 줄 목록 — null이면 빈 목록. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> from, String key) {
        return Objects.requireNonNullElse((List<Map<String, Object>>) from.get(key), List.of());
    }

    // ------------------------------------------------------------------ 글로 적기(모르면 null)
    /** 표 한 줄 — null 칸을 담을 수 있는 목록. */
    private static List<String> cells(String... values) {
        return Arrays.asList(values);
    }

    private static String label(Map<String, String> labels, String code) {
        return code == null ? null : labels.getOrDefault(code, code);
    }

    private static String onOff(boolean on) {
        return on ? "켜짐" : "꺼짐";
    }

    private static String count(Map<String, Object> from, String key) {
        BigDecimal value = number(from, key);
        return value == null ? null : format("#,##0", value) + "건";
    }

    /** '이름(코드)' — 이름을 모르면 코드만. */
    private static String symbol(Map<String, Object> from) {
        String name = text(from, "name");
        String symbol = text(from, "symbol");
        return name == null || name.isBlank() ? symbol : name.strip() + "(" + symbol + ")";
    }

    private static String shares(BigDecimal value) {
        return value == null ? null : format("#,##0.######", value) + "주";
    }

    private static String won(BigDecimal value) {
        return value == null ? null : format("#,##0", value) + "원";
    }

    private static String signedWon(BigDecimal value) {
        return value == null ? null : (value.signum() > 0 ? "+" : "") + won(value);
    }

    /** 한 주 가격 — 평균 체결가는 원 아래가 있을 수 있어 둘째 자리까지. */
    private static String price(BigDecimal value) {
        return value == null ? null : format("#,##0.##", value) + "원";
    }

    private static String percent(BigDecimal value) {
        return value == null ? null : (value.signum() > 0 ? "+" : "") + format("#,##0.00", value) + "%";
    }

    private static String format(String pattern, BigDecimal value) {
        DecimalFormat format = new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.ROOT));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(value);
    }

    private static String at(Map<String, Object> from, String key) {
        Instant value = instant(from, key);
        return value == null ? null : AT.format(value) + " KST";
    }
}
