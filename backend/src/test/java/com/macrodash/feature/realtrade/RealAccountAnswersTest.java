package com.macrodash.feature.realtrade;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.macrodash.collector.CollectorTradeClient;
import com.macrodash.collector.CollectorTradeClient.Reply;
import com.macrodash.feature.auth.AuthService;
import com.macrodash.feature.paper.PaperMirrorService;
import com.macrodash.feature.realtrade.RealTradeFixtures.MutableClock;
import com.macrodash.feature.realtrade.RealTradePlanner.Position;
import com.macrodash.feature.realtrade.RealTradePlanner.Window;
import com.macrodash.store.ManualAccountStore;
import com.macrodash.store.RealTradeStore;
import com.macrodash.store.RealTradeStore.OrderRow;
import com.macrodash.support.AccountAnswerSource.Card;
import com.macrodash.support.AccountAnswerSource.Row;
import com.macrodash.support.AccountAnswerSource.State;
import com.macrodash.support.AccountAnswerSource.Table;
import com.macrodash.support.AccountAnswerSource.Topic;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.macrodash.feature.realtrade.RealTradeFixtures.MAPPER;
import static com.macrodash.feature.realtrade.RealTradeFixtures.d;
import static com.macrodash.feature.realtrade.RealTradeFixtures.kst;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * 계좌 카드(ADR 0060) — 진짜 {@link RealTradeService}·{@link ManualAccountService}에 가짜 저장소를 붙여, 두 응답의 칸 이름이 바뀌어도 드러나게 봅니다. 카드마다 나오는 글
 * 전부를 견주고, 넣지 않는 칸(주문 번호·요청 원문·운용 평가액·한도 …)에 심은 표시 값이 어느 카드에도 없는지 봅니다. 종목·금액은 모두 지어낸 값입니다.
 */
class RealAccountAnswersTest {

    private static final String A = "000001";
    private static final String B = "000002";
    private static final LocalDate SESSION = LocalDate.of(2026, 12, 22);
    private static final Instant NOW = kst("2026-12-22T15:40");
    /** 넣지 않는 칸에 심은 숫자 — 카드 글에서 쉼표를 뺀 뒤 찾습니다. */
    private static final List<String> SECRET_NUMBERS = List.of("71717171", "72727272", "73737373", "7474747", "75757575", "76767676", "77777777",
            "78787878", "79797979", "70707070", "43.21", "56.78", "9900991", "9900992", "9900993", "8880888", "6660666");

    private RealTradeStore realStore;
    private CollectorTradeClient client;
    private PaperMirrorService paper;
    private RealTradeJob realJob;
    private RealTradeExecutor executor;
    private ManualAccountStore isaStore;
    private ManualAccountJob isaJob;
    private RealAccountAnswers answers;

    @BeforeEach
    void setUp() {
        realStore = mock(RealTradeStore.class);
        client = mock(CollectorTradeClient.class);
        paper = mock(PaperMirrorService.class);
        realJob = mock(RealTradeJob.class);
        executor = mock(RealTradeExecutor.class);
        isaStore = mock(ManualAccountStore.class);
        isaJob = mock(ManualAccountJob.class);
        MutableClock clock = new MutableClock(NOW);
        answers = new RealAccountAnswers(new RealTradeService(realStore, client, paper, mock(AuthService.class), realJob, executor, clock, true),
                new ManualAccountService(isaStore, paper, isaJob, clock), true);

        when(paper.book(anyString())).thenReturn(Optional.empty());
        when(paper.sessionHours(any())).thenReturn(Optional.empty());
        when(client.status()).thenReturn(RealTradeFixtures.enabledStatus(RealTradeFixtures.limits(73737373L, 7474747, 75757575L, 76767676L)));
        when(realStore.ready()).thenReturn(true);
        config(RealTradeStore.STATE_LIVE, null);
        JsonNode event = MAPPER.valueToTree(Map.of("note", "SECRET-EVENT"));
        when(realStore.recentEvents(anyString(), anyInt()))
                .thenReturn(List.of(new RealTradeStore.Event(9900991, "KR", NOW, RealTradeStore.EVENT_PASSWORD_FAILED, 1L, event, true, null)));
        when(executor.openBrokerOrders()).thenReturn(1);
        when(executor.cancelGaveUpOrders()).thenReturn(2);
        when(executor.stuckUnknown()).thenReturn(3);
        when(realJob.lastCycleAt()).thenReturn(kst("2026-12-22T15:39"));
        when(realJob.todayView()).thenReturn(new RealTradeJob.TodayView(SESSION, null,
                List.of(new Window("SYNC_AT", kst("2026-12-22T09:10"), kst("2026-12-22T09:13")), new Window("MIRROR", kst("2026-12-22T09:13"), kst("2026-12-22T15:20")))));
        preflight(d("3500000"), List.of(new Position(A, "가짜종목A", d("10"), d("10000")), new Position(B, null, d("5"), d("20000.5"))));
        when(realStore.recentOrders(anyString(), anyInt())).thenReturn(List.of(
                order(3, SESSION, A, "BUY", "ACCEPTED", "FILLED", null, "10", "10010.55", "100106"),
                order(2, SESSION, B, "SELL", "REJECTED", null, "some-code", null, null, null),
                order(1, SESSION.minusDays(1), A, "BUY", "ACCEPTED", "FILLED", null, "1", "9000", "9000")));

        when(isaStore.ready()).thenReturn(true);
        when(isaStore.account(anyString())).thenReturn(Optional.of(new ManualAccountStore.Account("isa", "ISA 계좌", "KR", "kr_rules", "ACTIVE", NOW,
                d("70707070"), 6660666, NOW, NOW)));
        when(isaStore.balance(anyString())).thenReturn(Optional.of(new ManualAccountStore.Balance("isa", NOW, d("1000000"), d("1.5"), NOW)));
        when(isaStore.positions(anyString())).thenReturn(List.of(new ManualAccountStore.Position("isa", A, "가짜종목A", d("10"), d("90000"), NOW),
                new ManualAccountStore.Position("isa", B, "가짜종목B", d("5"), d("60000"), NOW)));
        when(isaStore.tradeTotals(anyString())).thenReturn(new ManualAccountStore.TradeTotals(d("71717171"), d("72727272")));
        when(isaStore.latestSession(anyString())).thenReturn(Optional.of(session("PLANNED", null, NOW)));
        when(isaStore.instructions(anyString(), any())).thenReturn(List.of(
                new ManualAccountStore.Instruction(9900992, "isa", SESSION, A, "SELL", 4, d("78787878"), d("56.78"), null, "PLANNED", null, null, null, null, null, NOW, NOW),
                new ManualAccountStore.Instruction(9900993, "isa", SESSION, B, "BUY", 1234, d("79797979"), d("56.78"), null, "RECORDED", null, null, null, null, null, NOW, NOW)));
        when(isaStore.recentStopInstructions(anyString(), anyInt())).thenReturn(List.of(stop(9900991, "PLANNED"), stop(9900992, "SKIPPED")));
        when(paper.lastPrices(any())).thenReturn(Map.of(A, d("10000"), B, d("10000")));
        when(isaJob.enabled()).thenReturn(true);
    }

    private void config(String state, String halt) {
        when(realStore.configOrOff("KR")).thenReturn(new RealTradeStore.Config("KR", state, "kr_rules", "SECRET-GENERATION", d("43.21"), d("71717171"),
                d("72727272"), true, false, halt, MAPPER.valueToTree(Map.of("note", "SECRET-HALT")), 8880888, NOW, 1L));
    }

    private void preflight(BigDecimal total, List<Position> holdings) {
        when(realJob.lastPreflight()).thenReturn(new RealTradeJob.PreflightView(kst("2026-12-22T15:31"), d("77777777"), total, d("3000000"), holdings));
    }

    private static OrderRow order(long id, LocalDate session, String symbol, String side, String sent, String broker, String code, String filled,
                                  String average, String amount) {
        Instant at = session.atTime(9, 10).atZone(RealTradeFixtures.SEOUL).toInstant();
        return new OrderRow(id, "KR", session, "SYNC_FOLLOWUP", 9900991L, "kr_rules", "SECRET-GENERATION", 9900992L, 9900993L, symbol, side, 10, "DAY",
                d("78787878"), 1, "SECRET-CLIENT-KEY", "SECRET-BODY", sent, code, "SECRET-TOSS-ORDER", broker, true, filled == null ? null : d(filled),
                average == null ? null : d(average), amount == null ? null : d(amount), d("79797979"), d("70707070"), at, at, at, 1, null, null, 0, null, null,
                at, at);
    }

    private static ManualAccountStore.SessionRow session(String state, String reason, Instant ledgerChangedAt) {
        return new ManualAccountStore.SessionRow("isa", SESSION, state, 9900991L, reason == null ? null : MAPPER.valueToTree(Map.of("reason", reason)),
                ledgerChangedAt, NOW);
    }

    private static ManualAccountStore.StopInstruction stop(long id, String status) {
        return new ManualAccountStore.StopInstruction(id, "isa", SESSION.minusDays(1), 9900993L, A, "SELL", 6, "MARKET", NOW, null, status, null, null, null,
                NOW, NOW);
    }

    private static String value(Card card, String label) {
        return card.rows().stream().filter(r -> r.label().equals(label)).findFirst().orElseThrow().value();
    }

    /** 값이 없는 카드 — 제목·까닭 한 줄·화면 경로만. */
    private static void assertEmpty(Card card, Topic topic, State state) {
        assertThat(card.topic()).isEqualTo(topic);
        assertThat(card.state()).as(topic.name()).isEqualTo(state);
        assertThat(card.title()).isNotBlank();
        assertThat(card.asOf()).isNull();
        assertThat(card.basis()).isNull();
        assertThat(card.rows()).isEmpty();
        assertThat(card.tables()).isEmpty();
        assertThat(card.notes()).singleElement().asString().isNotBlank();
        assertThat(card.path()).isEqualTo(topic.name().startsWith("ISA_") ? "/paper/kr/isa" : "/paper/kr/real");
    }

    // ------------------------------------------------------------------ 읽는 길
    @Test
    @DisplayName("스위치가 꺼지면 다섯 주제 모두 OFF이고 두 서비스를 부르지 않는다")
    void offReadsNothing() {
        RealTradeService real = mock(RealTradeService.class);
        ManualAccountService isa = mock(ManualAccountService.class);
        RealAccountAnswers off = new RealAccountAnswers(real, isa, false);
        for (Topic topic : Topic.values()) {
            assertEmpty(off.card(topic), topic, State.OFF);
        }
        verifyNoInteractions(real, isa);
    }

    @Test
    @DisplayName("켜져도 읽는 것은 실제 매매 상태와 ISA 보기 하나씩뿐 — 수집기에는 스위치 상태만 묻는다(토스 조회 없음)")
    void readsOnlyWhatIsAlreadyKept() {
        for (Topic topic : Topic.values()) {
            assertThat(answers.card(topic).state()).as(topic.name()).isEqualTo(State.OK);
        }
        verify(client, atLeastOnce()).status();
        verifyNoMoreInteractions(client);

        for (Topic topic : Topic.values()) {
            RealTradeService real = mock(RealTradeService.class);
            ManualAccountService isa = mock(ManualAccountService.class);
            new RealAccountAnswers(real, isa, true).card(topic);
            if (topic.name().startsWith("ISA_")) {
                verify(isa).view();
            } else {
                verify(real).status("KR");
            }
            verifyNoMoreInteractions(real, isa);
        }
    }

    @Test
    @DisplayName("읽다가 예외가 나면 다섯 주제 모두 UNAVAILABLE(값 없음)이고 로그에는 클래스 이름만 — 예외 문구·스택 없음")
    void failureIsQuiet() {
        when(realStore.ready()).thenThrow(new IllegalStateException("SECRET-MESSAGE 1234567원"));
        when(isaStore.ready()).thenThrow(new IllegalStateException("SECRET-MESSAGE 1234567원"));
        Logger logger = (Logger) LoggerFactory.getLogger(RealAccountAnswers.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            for (Topic topic : Topic.values()) {
                assertEmpty(answers.card(topic), topic, State.UNAVAILABLE);
            }
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).hasSize(Topic.values().length).allSatisfy(line -> {
            assertThat(line.getFormattedMessage()).contains("IllegalStateException").doesNotContain("SECRET-MESSAGE", "1234567");
            assertThat(line.getThrowableProxy()).isNull();
        });
    }

    @Test
    @DisplayName("값이 있는 카드는 로그를 남기지 않는다")
    void successIsNotLogged() {
        Logger logger = (Logger) LoggerFactory.getLogger("com.macrodash.feature.realtrade");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            for (Topic topic : Topic.values()) {
                answers.card(topic);
            }
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(appender.list).isEmpty();
    }

    @Test
    @DisplayName("넣지 않는 칸(주문 번호·클라이언트 키·요청 원문·사건 원문·운용 평가액·기준 평가액·한도·행 번호·기준가·비중)의 값은 어느 카드에도 없다")
    void carriesNoSecrets() {
        config(RealTradeStore.STATE_HALTED, "turnover");
        for (Topic topic : Topic.values()) {
            Card card = answers.card(topic);
            assertThat(card.state()).isEqualTo(State.OK);
            String text = MAPPER.writeValueAsString(card).replace(",", "");
            assertThat(text).as(topic.name()).doesNotContain("SECRET").doesNotContain(SECRET_NUMBERS);
        }
    }

    // ------------------------------------------------------------------ 실제 매매 카드
    @Test
    @DisplayName("REAL_STATUS — 칸 목록과 값")
    void realStatus() {
        Card card = answers.card(Topic.REAL_STATUS);
        assertThat(card).isEqualTo(new Card(Topic.REAL_STATUS, State.OK, "실제 매매 상태", NOW, "서버가 지금 가진 상태 — 토스를 새로 부르지 않음",
                List.of(new Row("상태", "켜짐"), new Row("수집기 스위치", "켜짐"), new Row("백엔드 스위치", "켜짐"), new Row("매수 멈춤", "예"),
                        new Row("멈춤 사유", "없음"), new Row("오늘 쉬는 사유", null),
                        new Row("오늘 창", "개장 10분 뒤 맞추기 09:10~09:13 · 장중 따라 하기 09:13~15:20"), new Row("미정리 주문", "1건"),
                        new Row("취소 포기 주문", "2건"), new Row("결과 모름 주문", "3건"), new Row("마지막 실행", "2026-12-22 15:39 KST")),
                List.of(), List.of(), "/paper/kr/real"));
    }

    @Test
    @DisplayName("REAL_STATUS — 수집기를 못 읽으면 '꺼짐'이 아니라 '확인하지 못함', 꺼져 있으면 사유 코드, 사유는 코드 그대로")
    void realStatusUnknowns() {
        when(client.status()).thenReturn(Reply.failed("timeout"));
        assertThat(value(answers.card(Topic.REAL_STATUS), "수집기 스위치")).isEqualTo("확인하지 못함");
        when(client.status()).thenReturn(Reply.of(new CollectorTradeClient.Status(false, "disabled", null, false, NOW)));
        assertThat(value(answers.card(Topic.REAL_STATUS), "수집기 스위치")).isEqualTo("꺼짐(disabled)");

        config(RealTradeStore.STATE_HALTED, "turnover");
        when(realJob.todayView()).thenReturn(new RealTradeJob.TodayView(SESSION, "market-closed", List.of()));
        Card halted = answers.card(Topic.REAL_STATUS);
        assertThat(value(halted, "상태")).isEqualTo("멈춤");
        assertThat(value(halted, "멈춤 사유")).isEqualTo("turnover");
        assertThat(value(halted, "오늘 쉬는 사유")).isEqualTo("market-closed");
        assertThat(value(halted, "오늘 창")).isEqualTo("없음");

        config(RealTradeStore.STATE_HALTED, null);
        when(realJob.todayView()).thenReturn(null);
        when(realJob.lastCycleAt()).thenReturn(null);
        Card unknown = answers.card(Topic.REAL_STATUS);
        for (String label : List.of("멈춤 사유", "오늘 쉬는 사유", "오늘 창", "마지막 실행")) {
            assertThat(value(unknown, label)).as(label + " — 모르면 '없음'이 아니라 null").isNull();
        }
    }

    @Test
    @DisplayName("REAL_ORDERS — 가장 최근 세션만, 칸 목록과 값(이름은 마지막 조회의 보유에 있을 때만)")
    void realOrders() {
        assertThat(answers.card(Topic.REAL_ORDERS)).isEqualTo(new Card(Topic.REAL_ORDERS, State.OK, "실제 주문", NOW,
                "가장 최근 세션 — 체결은 정기 작업이 마지막으로 확인한 값", List.of(new Row("세션", "2026-12-22")),
                List.of(new Table("주문", List.of("시각", "방향", "종목", "수량", "결과", "체결 수량", "평균 체결가", "체결 금액"), List.of(
                        List.of("2026-12-22 09:10 KST", "매수", "가짜종목A(000001)", "10주", "체결 완료", "10주", "10,010.55원", "100,106원"),
                        Arrays.asList("2026-12-22 09:10 KST", "매도", "000002", "10주", "거절(some-code)", null, null, null)))),
                List.of(), "/paper/kr/real"));
    }

    @Test
    @DisplayName("REAL_ORDERS — 20줄까지만 보이고 넘으면 그렇게 적는다. 주문이 없으면 EMPTY")
    void realOrdersLimit() {
        List<OrderRow> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            many.add(order(100 - i, SESSION, A, "BUY", "ACCEPTED", "FILLED", null, "1", "10000", "10000"));
        }
        when(realStore.recentOrders(anyString(), anyInt())).thenReturn(many);
        Card card = answers.card(Topic.REAL_ORDERS);
        assertThat(card.tables().getFirst().rows()).hasSize(20);
        assertThat(card.notes()).singleElement().asString().contains("20건");
        when(realStore.recentOrders(anyString(), anyInt())).thenReturn(many.subList(0, 20));
        assertThat(answers.card(Topic.REAL_ORDERS).notes()).isEmpty();
        when(realStore.recentOrders(anyString(), anyInt())).thenReturn(List.of());
        assertEmpty(answers.card(Topic.REAL_ORDERS), Topic.REAL_ORDERS, State.EMPTY);
    }

    @Test
    @DisplayName("REAL_VALUATION — 총액·매수 가능 금액·보유 평가액(수량 × 마지막 가격)·읽은 시각·보유. 운용 평가액은 없음")
    void realValuation() {
        assertThat(answers.card(Topic.REAL_VALUATION)).isEqualTo(new Card(Topic.REAL_VALUATION, State.OK, "실제 계좌 평가", kst("2026-12-22T15:31"),
                "실제 매매 기능이 마지막으로 읽은 값 — 토스를 새로 부르지 않음",
                List.of(new Row("총액", "3,500,000원"), new Row("매수 가능 금액", "3,000,000원"), new Row("보유 평가액", "200,003원"),
                        new Row("읽은 시각", "2026-12-22 15:31 KST")),
                List.of(new Table("보유", List.of("종목", "수량", "마지막 가격", "평가액"), List.of(List.of("가짜종목A(000001)", "10주", "10,000원", "100,000원"),
                        List.of("000002", "5주", "20,000.5원", "100,003원")))),
                List.of(), "/paper/kr/real"));
    }

    @Test
    @DisplayName("REAL_VALUATION — 가격을 하나라도 모르면 보유 평가액은 null(부분합 없음), 보유가 비면 '모름', 읽은 값이 없으면 EMPTY")
    void realValuationUnknowns() {
        for (List<Position> order : List.of(List.of(new Position(A, "가짜종목A", d("10"), d("10000")), new Position(B, "가짜종목B", d("5"), null)),
                List.of(new Position(B, "가짜종목B", d("5"), null), new Position(A, "가짜종목A", d("10"), d("10000"))))) {
            preflight(null, order);
            Card partial = answers.card(Topic.REAL_VALUATION);
            assertThat(value(partial, "보유 평가액")).isNull();
            assertThat(value(partial, "총액")).isNull();
            assertThat(partial.tables().getFirst().rows()).contains(Arrays.asList("가짜종목B(000002)", "5주", null, null));
        }

        preflight(d("3500000"), List.of());
        Card restarted = answers.card(Topic.REAL_VALUATION);
        assertThat(restarted.state()).isEqualTo(State.OK);
        assertThat(value(restarted, "보유 평가액")).as("0원이 아님").isNull();
        assertThat(restarted.tables()).isEmpty();
        assertThat(restarted.notes()).containsExactly("보유 목록을 모름(재기동 뒤에는 다음 조회까지 비어 있음)");

        when(realJob.lastPreflight()).thenReturn(null);
        assertEmpty(answers.card(Topic.REAL_VALUATION), Topic.REAL_VALUATION, State.EMPTY);
    }

    // ------------------------------------------------------------------ ISA 카드
    @Test
    @DisplayName("ISA_PENDING — 세션·상태·사유·지시와 대기 중 스탑 지시만(닫힌 스탑 지시는 빠짐), 지시 뒤 잔고가 바뀌었으면 메모")
    void isaPending() {
        when(isaJob.waiting()).thenReturn(new ManualAccountJob.Waiting(SESSION.plusDays(1), ManualAccountJob.WAIT_STOPS, NOW));
        when(paper.names(any())).thenReturn(Map.of(B, "가짜종목B"));
        assertThat(answers.card(Topic.ISA_PENDING)).isEqualTo(new Card(Topic.ISA_PENDING, State.OK, "ISA 지시", NOW,
                "가장 최근에 만든 지시 — 확인·건너뜀은 ISA 탭에서",
                List.of(new Row("세션", "2026-12-22"), new Row("상태", "지시 있음"), new Row("사유", "없음"),
                        new Row("다음 지시 대기", "2026-12-23 — " + ManualAccountJob.reasonLabel("stops-pending"))),
                List.of(new Table("매매 지시", List.of("방향", "종목", "수량", "상태"), List.of(List.of("매도", "가짜종목A(000001)", "4주", "미확인"),
                                List.of("매수", "가짜종목B(000002)", "1,234주", "확인함(잔고 반영)"))),
                        new Table("대기 중 스탑 지시", List.of("세션", "방향", "종목", "수량"), List.of(List.of("2026-12-21", "매도", "가짜종목A(000001)", "6주")))),
                List.of("지시를 만든 뒤 잔고가 바뀌었습니다 — 수량을 다시 확인하세요."), "/paper/kr/isa"));
    }

    @Test
    @DisplayName("ISA_PENDING — 못 만든 세션은 사유를 이름표로, 지시도 대기도 없으면 EMPTY")
    void isaPendingUnavailable() {
        when(isaStore.latestSession(anyString())).thenReturn(Optional.of(session("UNAVAILABLE", ManualAccountJob.WAIT_PRICE, null)));
        when(isaStore.instructions(anyString(), any())).thenReturn(List.of());
        when(isaStore.recentStopInstructions(anyString(), anyInt())).thenReturn(List.of(stop(9900992, "SKIPPED")));
        Card card = answers.card(Topic.ISA_PENDING);
        assertThat(value(card, "상태")).isEqualTo("못 만듦");
        assertThat(value(card, "사유")).isEqualTo(ManualAccountJob.reasonLabel(ManualAccountJob.WAIT_PRICE));
        assertThat(card.tables()).isEmpty();
        assertThat(card.notes()).isEmpty();

        when(isaStore.latestSession(anyString())).thenReturn(Optional.empty());
        assertEmpty(answers.card(Topic.ISA_PENDING), Topic.ISA_PENDING, State.EMPTY);
    }

    @Test
    @DisplayName("ISA_BALANCE — 현금·평가액·총자산·매입액·손익과 보유, 직전 종가 기준")
    void isaBalance() {
        assertThat(answers.card(Topic.ISA_BALANCE)).isEqualTo(new Card(Topic.ISA_BALANCE, State.OK, "ISA 잔고", NOW,
                "직전 종가 기준 — 화면의 ISA 탭은 실시간 가격이라 다를 수 있습니다",
                List.of(new Row("현금", "1,000,000원"), new Row("평가액", "150,000원"), new Row("총자산", "1,150,000원"), new Row("매입액", "150,000원"),
                        new Row("손익", "0원 (0.00%)")),
                List.of(new Table("보유", List.of("종목", "수량", "직전 종가", "평가액"), List.of(List.of("가짜종목A(000001)", "10주", "10,000원", "100,000원"),
                        List.of("가짜종목B(000002)", "5주", "10,000원", "50,000원")))),
                List.of(), "/paper/kr/isa"));
        when(paper.lastPrices(any())).thenReturn(Map.of(A, d("12000"), B, d("10000")));
        assertThat(value(answers.card(Topic.ISA_BALANCE), "손익")).isEqualTo("+20,000원 (+13.33%)");
        when(paper.lastPrices(any())).thenReturn(Map.of(A, d("8000"), B, d("10000")));
        assertThat(value(answers.card(Topic.ISA_BALANCE), "손익")).isEqualTo("-20,000원 (-13.33%)");
    }

    @Test
    @DisplayName("ISA_BALANCE — 가격을 모르는 종목이 있으면 평가액·총자산·손익이 모두 null(부분합 없음)이고 그 종목을 적는다")
    void isaBalanceUnpriced() {
        when(paper.lastPrices(any())).thenReturn(Map.of(A, d("10000")));
        Card card = answers.card(Topic.ISA_BALANCE);
        assertThat(card.rows()).containsExactly(new Row("현금", "1,000,000원"), new Row("평가액", null), new Row("총자산", null), new Row("매입액", "150,000원"),
                new Row("손익", null));
        assertThat(card.tables().getFirst().rows()).contains(Arrays.asList("가짜종목B(000002)", "5주", null, null));
        assertThat(card.notes()).containsExactly("가격을 모르는 종목 1개: 가짜종목B(000002)");
    }

    // ------------------------------------------------------------------ 자료가 없을 때
    @Test
    @DisplayName("표가 없거나 ISA를 시작하지 않았으면 EMPTY — 값 없이 까닭만")
    void notReady() {
        when(isaStore.balance(anyString())).thenReturn(Optional.empty());
        for (Topic topic : List.of(Topic.ISA_PENDING, Topic.ISA_BALANCE)) {
            assertEmpty(answers.card(topic), topic, State.EMPTY);
        }
        when(realStore.ready()).thenReturn(false);
        when(isaStore.ready()).thenReturn(false);
        for (Topic topic : Topic.values()) {
            assertEmpty(answers.card(topic), topic, State.EMPTY);
        }
    }

    // ------------------------------------------------------------------ 화면과 같은 이름표
    @Test
    @DisplayName("이름표가 화면(lib/realtrade.ts·lib/isa.ts)의 표와 같다")
    void labelsMatchTheScreens() throws IOException {
        Path real = Path.of("../frontend/src/lib/realtrade.ts");
        Path isa = Path.of("../frontend/src/lib/isa.ts");
        assumeTrue(Files.exists(real) && Files.exists(isa), "frontend/src/lib를 찾을 수 없습니다");
        assertThat(RealAccountAnswers.SIDE).isEqualTo(screenLabels(real, "SIDE"));
        assertThat(RealAccountAnswers.PURPOSE).isEqualTo(screenLabels(real, "PURPOSE"));
        assertThat(RealAccountAnswers.BROKER_STATUS).isEqualTo(screenLabels(real, "BROKER_STATUS"));
        assertThat(RealAccountAnswers.SEND_OUTCOME).isEqualTo(screenLabels(real, "SEND_OUTCOME"));
        assertThat(RealAccountAnswers.INSTRUCTION_STATUS).isEqualTo(screenLabels(isa, "INSTRUCTION_STATUS"));
        assertThat(RealAccountAnswers.SESSION_STATUS).isEqualTo(screenLabels(isa, "SESSION_STATUS"));
    }

    private static Map<String, String> screenLabels(Path file, String name) throws IOException {
        Matcher block = Pattern.compile("const " + name + ": Readonly<Record<string, string>> = \\{(.*?)\\};", Pattern.DOTALL).matcher(Files.readString(file));
        assertThat(block.find()).as(file + "에 " + name + " 표가 없습니다").isTrue();
        Map<String, String> out = new HashMap<>();
        Matcher entry = Pattern.compile("(\\w+): \"([^\"]*)\"").matcher(block.group(1));
        while (entry.find()) {
            out.put(entry.group(1), entry.group(2));
        }
        return out;
    }
}
