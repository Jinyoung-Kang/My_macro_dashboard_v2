package com.macrodash.feature.paper;

import com.macrodash.analytics.DailySeries;
import com.macrodash.analytics.KrRules;
import com.macrodash.analytics.RulesLookback;
import com.macrodash.analytics.RulesLookback.Cycle;
import com.macrodash.analytics.RulesLookback.Exit;
import com.macrodash.analytics.RulesLookback.Locked;
import com.macrodash.analytics.RulesLookback.ReversalDay;
import com.macrodash.analytics.RulesLookback.Selection;
import com.macrodash.analytics.RulesLookback.Stat;
import com.macrodash.analytics.RulesLookback.Trade;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.DecisionFacts;
import com.macrodash.store.PaperStore.OrderFill;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Json;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 한국 규칙 계좌 되돌아보기(ADR 0055 — {@code GET /api/paper/rules-lookback?market=KR}, 운영자). 이미 있는 기록(결정 행의 필요한 칸·체결과 그
 * 주문·수정 종가 {@code kr_close_adj})을 읽어 {@link RulesLookback}으로 재선정 주기마다 셉니다. 요청 때 계산하고 저장하지 않습니다(결정 D-2).
 *
 * <p><b>모의 매매의 입력이 아닙니다</b> — 결정·장중 패킷·복기 입력·규칙 계산·장부·실제 매매는 이 서비스를 쓰지 않습니다({@code ArchitectureRulesTest}).
 * 이 서비스도 그것들을 읽기만 하고, 수집을 깨우지 않습니다(결정 행·체결은 {@link PaperStore}, 종가는 {@link PaperMarketData#history} — 누적 시계열,
 * 달력은 {@link PaperMarkets#open} — 공휴일 저장본을 조용히 읽음).
 *
 * <p>응답에는 코드·이름·날짜·%·건수만 싣습니다. 수량·금액은 넣지 않습니다(이 계좌는 실제 계좌가 따라가는 계좌 — ADR 0028).
 */
@Service
public class RulesLookbackService {

    /** 지수 — KODEX 200. */
    static final String INDEX = PaperBooks.KODEX_200;

    private final PaperStore store;
    private final PaperMarketData marketData;
    private final PaperMarkets markets;

    public RulesLookbackService(PaperStore store, PaperMarketData marketData, PaperMarkets markets) {
        this.store = store;
        this.marketData = marketData;
        this.markets = markets;
    }

    /**
     * @param market 시장 코드 — {@code KR}만(결정 D-1)
     * @throws InvalidRequestException 시장 값이 없거나 KR이 아님
     */
    public Map<String, Object> lookback(String market) {
        PaperMarket requested = markets.requested(market == null ? "" : market);
        if (!KrPaperMarket.INSTANCE.code().equals(requested.code())) {
            throw new InvalidRequestException("되돌아보기는 한국 규칙 계좌만 봅니다 — market=KR");
        }
        if (!store.ready()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("available", false);
            out.put("message", PaperQueryService.NOT_READY_MESSAGE);
            return out;
        }
        String book = requested.rulesBook();

        Set<String> nonStock = new LinkedHashSet<>(List.of(PaperBooks.KR_SHORT_BOND));
        Map<String, String> names = new HashMap<>();
        List<Selection> selections = new ArrayList<>();
        List<ReversalDay> reversals = new ArrayList<>();
        for (DecisionFacts row : store.decisionFacts(book)) {
            JsonNode facts = row.facts();
            for (JsonNode code : Json.array(facts, "cashLikeTickers")) {
                if (code.isString()) {
                    nonStock.add(code.asString());
                }
            }
            for (JsonNode holding : Json.array(facts, "holdings")) {
                String code = Json.asText(holding, "code");
                if (code != null && texts(Json.child(holding, "reasons")).contains(KrRules.SellReason.FLOWS_BOTH_NEGATIVE.label())) {
                    reversals.add(new ReversalDay(row.asOfTradingDate(), code));
                }
            }
            if (KrRuleBookService.BUY_KINDS.contains(row.kind()) && RuleBookService.STATUS_OK.equals(row.status())) {
                selections.add(selection(row, names));
            }
        }

        List<Trade> trades = new ArrayList<>();
        for (OrderFill orderFill : store.fillsWithOrders(book)) {
            PaperStore.Fill fill = orderFill.fill();
            PaperStore.Order order = orderFill.order();
            if (fill.ticker() == null || nonStock.contains(fill.ticker()) || fill.observationDate() == null) {
                continue;
            }
            boolean buy = PaperBooks.BUY.equals(fill.side());
            Exit exit = buy ? null : RulesLookback.exitOf(order.source(), texts(Json.child(order.reason(), "reasons")));
            LocalDate signal = buy || exit == Exit.STOP ? fill.observationDate() : order.asOfTradingDate();
            trades.add(new Trade(order.id(), fill.ticker(), buy, exit, signal, fill.observationDate(), fill.qty(), fill.price()));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("market", requested.code());
        out.put("book", book);
        out.put("indexCode", INDEX);
        out.put("afterDays", List.of(RulesLookback.AFTER_SHORT, RulesLookback.AFTER_LONG));
        out.put("maxCycles", RulesLookback.MAX_CYCLES);
        if (selections.isEmpty()) {
            out.put("cycles", List.of());
            return out;
        }

        MarketRun run = markets.open(requested);
        Map<String, Map<LocalDate, Double>> closes = closes(run, selections, trades);
        List<Cycle> cycles = RulesLookback.cycles(selections, trades, reversals, closes, run.calendar(), INDEX);
        out.put("cycles", cycles.stream().map(cycle -> view(cycle, names)).toList());
        return out;
    }

    // ------------------------------------------------------------------ 읽기

    private static Selection selection(DecisionFacts row, Map<String, String> names) {
        JsonNode facts = row.facts();
        JsonNode selection = Json.child(facts, "selection");
        JsonNode candidates = Json.child(selection, "candidates");
        JsonNode targets = Json.child(selection, "targets");
        JsonNode counts = Json.child(selection, "exclusionCounts");
        Map<String, Integer> exclusionCounts = null;
        if (counts != null && counts.isObject()) {
            exclusionCounts = new TreeMap<>();
            for (Map.Entry<String, JsonNode> entry : counts.properties()) {
                if (entry.getValue().isNumber()) {
                    exclusionCounts.put(entry.getKey(), entry.getValue().asInt());
                }
            }
        }
        JsonNode locked = Json.child(facts, "lockedOut");
        List<Locked> lockedOut = null;
        if (locked != null && locked.isArray()) {
            lockedOut = new ArrayList<>();
            for (JsonNode item : locked) {
                String code = Json.asText(item, "code");
                if (code != null) {
                    lockedOut.add(new Locked(code, Json.parseDate(Json.asText(item, "until"))));
                }
            }
        }
        JsonNode members = Json.child(facts, "members");
        List<String> lockOnly = null;
        if (members != null && members.isArray()) {
            lockOnly = new ArrayList<>();
            for (JsonNode member : members) {
                String code = Json.asText(member, "code");
                if (code == null) {
                    continue;
                }
                String name = Json.asText(member, "name");
                if (name != null) {
                    names.put(code, name);
                }
                if (texts(Json.child(member, "reasons")).equals(List.of(KrRules.Reason.LOCKED_OUT.label()))) {
                    lockOnly.add(code);
                }
            }
        }
        Double maxNames = Json.asDouble(selection, "maxNames");
        return new Selection(row.asOfTradingDate(), row.kind(), maxNames == null ? null : maxNames.intValue(),
                candidates != null && candidates.isArray() ? candidates.size() : null,
                targets != null && targets.isArray() ? codes(targets) : null, Json.asDouble(selection, "stockWeightPct"),
                exclusionCounts, lockedOut, lockOnly);
    }

    /** 최근 {@value RulesLookback#MAX_CYCLES}주기의 목표·금지뿐 종목, 매도한 종목, 지수의 수정 종가 — 그 첫 선정일부터. */
    private Map<String, Map<LocalDate, Double>> closes(MarketRun run, List<Selection> selections, List<Trade> trades) {
        List<Selection> sorted = selections.stream().sorted((a, b) -> a.date().compareTo(b.date())).toList();
        List<Selection> recent = sorted.subList(Math.max(0, sorted.size() - RulesLookback.MAX_CYCLES), sorted.size());
        LocalDate from = recent.get(0).date();
        Set<String> codes = new LinkedHashSet<>();
        codes.add(INDEX);
        for (Selection selection : recent) {
            if (selection.targets() != null) {
                codes.addAll(selection.targets());
            }
            if (selection.lockOnly() != null) {
                codes.addAll(selection.lockOnly());
            }
        }
        trades.stream().filter(t -> !t.buy() && t.signalDate().isAfter(from)).forEach(t -> codes.add(t.code()));
        Map<String, Map<LocalDate, Double>> out = new HashMap<>();
        marketData.history(run, codes, from, null).forEach((code, series) -> out.put(code, points(series)));
        return out;
    }

    private static Map<LocalDate, Double> points(DailySeries series) {
        Map<LocalDate, Double> out = new HashMap<>();
        for (int i = 0; i < series.size(); i++) {
            out.put(series.dateAt(i), series.valueAt(i));
        }
        return out;
    }

    private static List<String> codes(JsonNode rows) {
        List<String> out = new ArrayList<>();
        for (JsonNode row : rows) {
            String code = Json.asText(row, "code");
            if (code != null) {
                out.add(code);
            }
        }
        return out;
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                if (item.isString()) {
                    out.add(item.asString());
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 응답

    private static Map<String, Object> view(Cycle cycle, Map<String, String> names) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("start", cycle.start().toString());
        out.put("kind", cycle.kind());
        out.put("end", text(cycle.end()));
        out.put("ongoing", cycle.ongoing());

        Map<String, Object> selection = new LinkedHashMap<>();
        selection.put("maxNames", cycle.selection().maxNames());
        selection.put("candidates", cycle.selection().candidates());
        selection.put("targets", cycle.selection().targets());
        selection.put("stockWeightPct", cycle.selection().stockWeightPct());
        selection.put("exclusionCounts", cycle.selection().exclusionCounts());
        out.put("selection", selection);

        Map<String, Object> lockout = new LinkedHashMap<>();
        lockout.put("locked", cycle.lockout().locked());
        lockout.put("lockOnly", cycle.lockout().lockOnly());
        lockout.put("firstRelease", text(cycle.lockout().firstRelease()));
        lockout.put("lastRelease", text(cycle.lockout().lastRelease()));
        lockout.put("openSlots", cycle.lockout().openSlots());
        out.put("lockout", lockout);

        Map<String, Object> exits = new LinkedHashMap<>();
        exits.put("total", cycle.exits().total());
        exits.put("stop", cycle.exits().stop());
        exits.put("outOfCandidates", cycle.exits().outOfCandidates());
        exits.put("flowsReversal", cycle.exits().flowsReversal());
        exits.put("other", cycle.exits().other());
        exits.put("stopDays", cycle.exits().stopDays().entrySet().stream().map(e -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", e.getKey().toString());
            row.put("count", e.getValue());
            return row;
        }).toList());
        out.put("exits", exits);

        List<Map<String, Object>> realized = new ArrayList<>();
        for (Exit exit : Exit.values()) {
            Stat stat = cycle.realized().get(exit);
            if (stat != null) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("exit", exit.name());
                row.putAll(stat(stat));
                realized.add(row);
            }
        }
        out.put("realized", realized);

        Map<String, Object> reversal = new LinkedHashMap<>();
        reversal.put("days", cycle.reversal().days());
        reversal.put("sold", cycle.reversal().sold());
        out.put("reversal", reversal);

        Map<String, Object> after = new LinkedHashMap<>();
        after.put("stoppedShort", stat(cycle.after().stoppedShort()));
        after.put("stoppedLong", stat(cycle.after().stoppedLong()));
        after.put("from", text(cycle.after().from()));
        after.put("to", text(cycle.after().to()));
        after.put("targets", cycle.after().targets() == null ? null : stat(cycle.after().targets()));
        after.put("lockOnly", cycle.after().lockOnly() == null ? null : stat(cycle.after().lockOnly()));
        after.put("indexPct", pct(cycle.after().index()));
        out.put("after", after);

        out.put("stoppedRows", cycle.stopped().stream().map(row -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", row.code());
            item.put("name", names.get(row.code()));
            item.put("stopDay", row.stopDay().toString());
            item.put("realizedPct", pct(row.realizedPct()));
            item.put("afterShortPct", pct(row.afterShortPct()));
            item.put("afterLongPct", pct(row.afterLongPct()));
            return item;
        }).toList());
        out.put("lockOnlyRows", cycle.lockOnly().stream().map(row -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", row.code());
            item.put("name", names.get(row.code()));
            item.put("until", text(row.until()));
            item.put("changePct", pct(row.changePct()));
            return item;
        }).toList());
        return out;
    }

    private static Map<String, Object> stat(Stat stat) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("n", stat.n());
        out.put("of", stat.of());
        out.put("meanPct", pct(stat.mean()));
        out.put("medianPct", pct(stat.median()));
        return out;
    }

    /** %는 소수 둘째 자리. */
    private static Double pct(Double value) {
        return value == null ? null : Math.round(value * 100.0) / 100.0;
    }

    private static String text(LocalDate date) {
        return date == null ? null : date.toString();
    }
}
