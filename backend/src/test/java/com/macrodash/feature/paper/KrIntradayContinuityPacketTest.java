package com.macrodash.feature.paper;

import com.macrodash.Golden;
import com.macrodash.analytics.CarriedConditions;
import com.macrodash.analytics.KrxCalendar;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Checkpoint;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Position;
import com.macrodash.store.Snapshot;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 한국 장중 판단 패킷의 판단 이어받기(ADR 0038) — 밤 결정의 조건을 이 패킷의 값(감시 1분봉 마지막 값)으로 다시 매긴 {@code 3c_carried}, 보유 행의
 * {@code entry}·{@code checks}, 사건 뉴스. 합성 자료만(종목 코드는 실제 코스피 종목 꼴이지만 가격·조건·글은 지어낸 값).
 *
 * <p>이 고정본({@code packet-kr-ft-intraday-continuity.json})은 장중 값 채우기(ADR 0056) 전의 모양을 얼립니다 — 그 스위치를 끈 판이 이 바이트 그대로여야 합니다.
 */
class KrIntradayContinuityPacketTest {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final LocalDate D = LocalDate.of(2026, 12, 1);       // 밤 결정의 기준 거래일(화)
    static final LocalDate E = LocalDate.of(2026, 12, 2);       // 장중 판단 세션(수)
    static final Instant NIGHT_AT = Instant.parse("2026-12-01T13:31:00Z");     // 22:31 KST
    static final Instant ASSEMBLED = Instant.parse("2026-12-02T01:01:30Z");    // 10:01:30 KST
    static final Instant FETCHED = Instant.parse("2026-12-02T01:01:10Z");
    /** 2026년을 아는 달력(공휴일 한 날만 — 이 시험의 세션은 평일). */
    static final KrxCalendar CALENDAR = new KrxCalendar(Map.of(2026, List.of(LocalDate.of(2026, 12, 25))), List.of());

    static Decision night() {
        JsonNode response = MAPPER.readTree("""
                {"schemaVersion":2,"stance":"NEUTRAL","summary":"밤 요약 — 환율이 오르면 노출을 줄인다","targetEquityExposurePct":30,
                 "desiredEquityExposurePct":50,"exposurePlan":"외국인 수급이 돌아서면 나눠 늘린다","noTradeReason":null,
                 "orders":[{"ticker":"000660","side":"BUY","timing":"AT_MINUTE","targetWeightPct":5,"sellFraction":null,
                            "executionNote":"개장 변동 뒤","thesis":"메모리 가격 반등","invalidation":"-8% 하락"}],
                 "conditions":[{"metric":"usdkrw","op":"ABOVE","level":1400.0,"then":"노출 축소 검토"},
                               {"metric":"kospiForeignNet5","op":"BELOW","level":0.0,"then":"매수 보류"},
                               {"metric":"005930","op":"BELOW","level":50000.0,"then":"매도 검토"},
                               {"metric":"035420","op":"ABOVE","level":200000.0,"then":"매수 검토"}],
                 "watchlist":[{"ticker":"035420","condition":"20만 원 위 안착"}]}""");
        String packet = "{\"1_basis\":{\"book\":\"kr_claude\"},"
                + "\"3_kr_macro\":{\"fx\":{\"items\":[{\"key\":\"usdkrw\",\"close\":1385.5,\"date\":\"2026-12-01\"}]},"
                + "\"investorFlows\":{\"rows\":[{\"market\":\"KOSPI\",\"foreigner\":{\"sessionNet\":-1200.0,\"net5\":-3500.0,\"net20\":800.0}}]}},"
                + "\"8_prices\":{\"columns\":[\"code\",\"role\",\"date\",\"close\"],\"rows\":[[\"005930\",\"HOLDING\",\"2026-12-01\",61000],"
                + "[\"035420\",\"CANDIDATE\",\"2026-12-01\",198000],[\"069500\",\"ETF\",\"2026-12-01\",40000]]},"
                + "\"12_hardRules\":{\"lines\":[\"…\"],\"universe\":\"005930,000660,035420\"}}";
        return new Decision(51, PaperBooks.KR_CLAUDE, D, RuleBookService.SCHEDULED, NIGHT_AT, "OK", "claude-sonnet-5-5", 5, 30,
                null, 30.0, null, null, null, response, null, null, List.of(), true, 900L, 0, packet);
    }

    static Snapshot watch() {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("fetchedAt", FETCHED.toString());
        payload.put("lagSeconds", 40);
        payload.put("reference", PaperBooks.KODEX_200);
        ObjectNode tickers = payload.putObject("tickers");
        tickers.set("005930", ticker(60500, 120_000));
        tickers.set("069500", ticker(40100, 300_000));
        tickers.set("000660", ticker(181000, 50_000));
        tickers.set("207940", ticker(990000, 1_000));   // 다른 계획의 종목 — 이 패킷에는 싣지 않음
        return new Snapshot("paper.watch.kr", payload, "json", "ok", null, FETCHED);
    }

    static ObjectNode ticker(double close, long volume) {
        ObjectNode t = MAPPER.createObjectNode();
        ObjectNode last = t.putObject("lastBar");
        last.put("label", "10:01").put("o", close).put("h", close).put("l", close).put("c", close).put("v", volume);
        t.putArray("bars").add(last.deepCopy());
        return t;
    }

    static KrCheckpointPacket.Inputs inputs() {
        Checkpoint plan = new Checkpoint(PaperBooks.KR_CLAUDE, E, LocalTime.of(10, 0), "MINUTE", List.of("000660"),
                IntradayScheduler.FIXED_QUESTION_OPEN, 51L, null, PaperBooks.CHECKPOINT_PLANNED, null, null, null, null, null);
        List<Order> pending = List.of(new Order(301, PaperBooks.KR_CLAUDE, 51L, "000660", "BUY", null, 5.0, null, PaperBooks.AT_MINUTE,
                "CLAUDE", PaperBooks.ORDER_PENDING, null, null, D, NIGHT_AT, E, null, LocalTime.of(13, 30)));
        List<Position> positions = List.of(new Position(PaperBooks.KR_CLAUDE, "005930", 100, 58000, D, NIGHT_AT, 62000, NIGHT_AT,
                61000.0, NIGHT_AT, false, null, 0, null));
        KrCheckpointPacket.Free free = new KrCheckpointPacket.Free(PaperBooks.KR_CLAUDE, 1, 2, false,
                com.macrodash.store.PaperStore.IntradayPlan.ORIGIN_GUARANTEE, null, null, false);
        return new KrCheckpointPacket.Inputs(plan, D, night(),
                new BookState(PaperBooks.KR_CLAUDE, 40_000_000, 100_000_000, 60_000_000, 60, null, null, D, null), positions, pending,
                Optional.of(watch()), Optional.empty(), 5, 30, CALENDAR, ASSEMBLED, free, false);
    }

    static Continuity.Intraday extra() {
        Map<String, Object> events = new LinkedHashMap<>();
        events.put("source", "news_headline");
        events.put("items", List.of(Map.of("title", "반도체 수출 증가")));
        return new Continuity.Intraday(Map.of("005930", new Continuity.Entry(41L, "2026-11-24", "실적 개선", "52주 저점 이탈")), events,
                Map.of("005930", new Continuity.HoldingChecks(41L, "2026-11-24", List.of(
                        new CarriedConditions.Condition("005930", "BELOW", 55000.0, "매도", "005930"),
                        new CarriedConditions.Condition("usdkrw", "ABOVE", 1450.0, "005930 비중 축소", "005930")))));
    }

    @Test
    @DisplayName("고정본(한국 장중 판단 — 이어받기 켬): 밤 결정의 조건을 이 패킷의 감시 1분봉 마지막 값으로 다시 매김 — 시세에 없는 이름(usdkrw·수급·"
            + "감시 밖 종목)은 평가 불가, 보유 행 entry·checks, 사건 뉴스, 다른 계획의 종목은 빠짐. 더한 칸을 빼면 끈 판과 같음")
    void goldenKrIntradayContinuity() {
        KrCheckpointPacket.Inputs in = inputs();
        PacketBuilder.Packet off = KrCheckpointPacket.build(in, MAPPER);
        PacketBuilder.Packet on = KrCheckpointPacket.build(in, MAPPER, extra());

        JsonNode carried = on.body().get(Continuity.INTRADAY_CARRIED);
        List<String> conditions = new ArrayList<>();
        carried.get("conditions").forEach(c -> conditions.add(c.get("metric").asString() + " → " + c.get("status").asString()));
        assertThat(conditions).containsExactly("usdkrw → 평가 불가", "kospiForeignNet5 → 평가 불가", "005930 → 미충족", "035420 → 평가 불가");
        JsonNode position = on.body().get("4_portfolio").get("ledger").get("positions").get(0);
        assertThat(position.get("entry").get("thesis").asString()).isEqualTo("실적 개선");
        assertThat(position.get("checks").get("conditions").get(1).get("status").asString()).isEqualTo(CarriedConditions.UNEVALUABLE);
        assertThat(on.body().get("5_feed").get("tickers").has("207940")).isFalse();

        ObjectNode stripped = (ObjectNode) on.body().deepCopy();
        stripped.remove(List.of(Continuity.INTRADAY_CARRIED, Continuity.INTRADAY_EVENTS));
        stripped.get("4_portfolio").get("ledger").get("positions").forEach(row -> ((ObjectNode) row).remove(List.of("entry", "checks")));
        assertThat(stripped).as("더한 칸을 빼면 끈 판과 같다").isEqualTo(off.body());
        Golden.assertMatches("packet-kr-ft-intraday-continuity.json", on.text());
    }

    @Test
    @DisplayName("장중 값 채우기(ADR 0056 — 켠 판): 카드 저장본의 원/달러는 장중 값(INTRADAY), 밤 결정 패킷의 5일 외국인 순매수는 결정 때 값(DECISION), "
            + "감시 밖 종목 가격은 결정 때 값으로 채우지 않아 평가 불가 그대로, 보유 행 checks에도 valueFrom, 1_basis.intradayValues = 1, 카드 시각을 옮겨 적음")
    void goldenKrIntradayValues() {
        KrCheckpointPacket.Inputs in = inputs();
        IntradayValues.KrCards cards = new IntradayValues.KrCards(Map.of("usdkrw", 1412.5), Instant.parse("2026-12-02T01:00:05Z"),
                Map.of("usdkrw", "2026-12-02 09:59 KST"));
        PacketBuilder.Packet on = KrCheckpointPacket.build(in, MAPPER, extra().withValues(cards));

        JsonNode body = on.body();
        assertThat(body.get("1_basis").get("intradayValues").asInt()).isEqualTo(1);
        JsonNode carried = body.get(Continuity.INTRADAY_CARRIED);
        List<String> rows = new ArrayList<>();
        carried.get("conditions").forEach(c -> rows.add(c.get("metric").asString() + " " + c.get("status").asString() + " "
                + c.get("valueFrom")));
        assertThat(rows).containsExactly("usdkrw 충족 \"INTRADAY\"", "kospiForeignNet5 충족 \"DECISION\"", "005930 미충족 \"INTRADAY\"",
                "035420 평가 불가 null");
        JsonNode cardsSource = carried.get("values").get("intraday");
        assertThat(cardsSource.get("cardsCollectedAtKst").asString()).isEqualTo("2026-12-02 10:00 KST");
        assertThat(cardsSource.get("cards").get(0).get("lastTs").asString()).isEqualTo("2026-12-02 09:59 KST");
        JsonNode checks = body.get("4_portfolio").get("ledger").get("positions").get(0).get("checks").get("conditions");
        assertThat(checks.get(1).get("metric").asString()).isEqualTo("usdkrw");
        assertThat(checks.get(1).get("status").asString()).isEqualTo(CarriedConditions.NOT_MET);
        assertThat(checks.get(1).get("valueFrom").asString()).isEqualTo(IntradayValues.INTRADAY);

        // 카드를 쓸 수 없으면(저장본 없음·낡음) 원/달러는 평가 불가 — 결정 때 값으로 채우지 않음.
        PacketBuilder.Packet noCards = KrCheckpointPacket.build(in, MAPPER, extra().withValues(IntradayValues.KrCards.NONE));
        JsonNode first = noCards.body().get(Continuity.INTRADAY_CARRIED).get("conditions").get(0);
        assertThat(first.get("status").asString()).isEqualTo(CarriedConditions.UNEVALUABLE);
        assertThat(first.get("valueFrom").isNull()).isTrue();
        Golden.assertMatches("packet-kr-ft-intraday-values.json", on.text());
    }
}
