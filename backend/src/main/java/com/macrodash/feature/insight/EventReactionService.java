package com.macrodash.feature.insight;

import com.macrodash.Kst;
import com.macrodash.analytics.EventReaction;
import com.macrodash.analytics.ForwardReturns;
import com.macrodash.analytics.RegimeBacktest;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.StoreRepository;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Json;
import com.macrodash.support.Params;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * 사건 뒤 반응 — "X가 크게 움직인 날, 그 뒤 Y는 어땠나"(ADR 0054, 계산은 {@link EventReaction}).
 *
 * <p><b>계열은 자기 목록</b>을 갖습니다. 상관 분석 목록({@link AnalyticsService#catalog()})의 ETF·VIX는 2년·5년 스냅숏을 읽어, 같은 이름의
 * 계열이 한 화면에서 서로 다른 기간을 읽게 됩니다. 여기서는 누적 시계열을 읽습니다.
 * <ul>
 *   <li>ETF 종가 — 모의 매매 유니버스의 고정 목록(명세 D8, 수집기 {@code PAPER_ETFS})만 씁니다. {@code equity_close}(10년 수정 종가)는
 *       모의 매매가 쓰는 시계열이고 여기서는 읽기만 합니다(ADR 0008). 수집기는 실행마다 '지금부터 10년'만 다시 쓰므로 그보다 앞선 행은 배당·분할
 *       반영이 멈춘 값입니다 — 끝 날 − {@value #PRICE_YEARS}년 + {@value #PRICE_MARGIN_DAYS}일 이후만 씁니다.</li>
 *   <li>금리·스프레드 — FRED 누적 시계열({@code fred}), 다음 영업일에 안다고 봅니다.</li>
 *   <li>VIX — 5년 스냅숏({@code ticker.VIX.5y}).</li>
 * </ul>
 * 화면 요청이 수집기를 깨우지 않습니다 — 누적 시계열은 {@link StoreRepository#readTimeseries}, 스냅숏은 {@link StoreReader#readStored}.
 *
 * <p><b>임계값은 정해 둔 목록에서만</b> 고릅니다(ADR 0054 결정 D-1). 목록은 2026-11-29 단계 0에서 13주 기준 상승·하락 각각 표본 20건·겹치지 않는
 * 표본 3건 이상인 값으로 정했습니다(계획 '진행' 절). 주소만으로 임의의 계산을 시키지 못하게 하고(QA-133의 교훈), 임계값을 조금씩 바꿔 가며
 * 좋은 숫자를 찾는 일을 줄입니다.
 */
@Service
public class EventReactionService {

    /** 수익률 기간(주). */
    static final int[] HORIZONS = {1, 4, 13};
    /** 계열의 끝 날이 이만큼 넘게 묵었으면 수집이 멈춘 것으로 보고 계산하지 않습니다. */
    static final int STALE_DAYS = 10;
    /** 수집기가 다시 쓰는 가격 이력의 길이. */
    static final int PRICE_YEARS = 10;
    /** 10년 창의 앞 경계에서 둘 여유(수집 시각과 마지막 종가 날짜의 차이). */
    static final int PRICE_MARGIN_DAYS = 14;
    /** 최근 사건 목록의 길이. */
    static final int RECENT = 20;
    /** 움직임 기간(관측 수) — 하루·한 주. */
    static final List<Integer> MOVES = List.of(1, 5);

    enum Source { ETF, FRED, VIX }

    /**
     * 사건 계열.
     *
     * @param key        ETF 티커 또는 FRED 시계열 이름
     * @param thresholds 움직임 기간(1·5) → 고를 수 있는 임계값(% 또는 bp)
     */
    record EventSeries(String id, String label, String group, Source source, String key,
                       Map<Integer, List<BigDecimal>> thresholds) {

        EventReaction.Measure measure() {
            return source == Source.FRED ? EventReaction.Measure.BASIS_POINTS : EventReaction.Measure.PERCENT;
        }

        EventReaction.Known known() {
            return source == Source.FRED ? EventReaction.Known.NEXT_BUSINESS_DAY : EventReaction.Known.SAME_DAY;
        }

        String unit() {
            return source == Source.FRED ? "bp" : "%";
        }
    }

    /** 반응 계열 — 미국 ETF 종가만. */
    record ResponseSeries(String id, String label, String ticker) {
    }

    private static Map<Integer, List<BigDecimal>> levels(String day, String week) {
        Map<Integer, List<BigDecimal>> out = new LinkedHashMap<>();
        out.put(1, decimals(day));
        out.put(5, decimals(week));
        return out;
    }

    private static List<BigDecimal> decimals(String text) {
        return java.util.Arrays.stream(text.split(" ")).map(BigDecimal::new).toList();
    }

    /** 사건 계열과 임계값(2026-11-29 단계 0 — ADR 0054). */
    static final List<EventSeries> EVENTS = List.of(
            new EventSeries("etf:SPY", "S&P 500 (SPY)", "주식", Source.ETF, "SPY", levels("1 2 3", "3 5")),
            new EventSeries("etf:QQQ", "나스닥 100 (QQQ)", "주식", Source.ETF, "QQQ", levels("1 2 3", "3 5 7")),
            new EventSeries("etf:TLT", "미국 장기국채 (TLT)", "채권", Source.ETF, "TLT", levels("1 2", "3 4")),
            new EventSeries("etf:GLD", "금 (GLD)", "원자재", Source.ETF, "GLD", levels("1 2 3", "3 5")),
            new EventSeries("etf:UUP", "달러 인덱스 (UUP)", "통화", Source.ETF, "UUP", levels("0.7 1", "2 2.5")),
            new EventSeries("etf:DBC", "원자재 바스켓 (DBC)", "원자재", Source.ETF, "DBC", levels("1 2", "3 5")),
            new EventSeries("fred:DGS10", "미국채 10년물", "금리", Source.FRED, "DGS10", levels("5 10", "15 25")),
            new EventSeries("fred:DGS2", "미국채 2년물", "금리", Source.FRED, "DGS2", levels("5 10 15", "15 25")),
            new EventSeries("fred:T10Y3M", "장단기 금리차 10Y-3M", "금리", Source.FRED, "T10Y3M", levels("5 10", "15 25")),
            new EventSeries("fred:DFII10", "10년 실질금리 (TIPS)", "금리", Source.FRED, "DFII10", levels("5 10", "15 25")),
            new EventSeries("fred:T10YIE", "10년 기대인플레 (BEI)", "금리", Source.FRED, "T10YIE", levels("5 7", "10 15")),
            new EventSeries("fred:BAMLH0A0HYM2", "하이일드 스프레드", "신용", Source.FRED, "BAMLH0A0HYM2",
                    levels("5 10", "15 30")),
            new EventSeries("fred:BAMLC0A0CM", "투자등급(IG) 스프레드", "신용", Source.FRED, "BAMLC0A0CM",
                    levels("2 3", "5 7")),
            new EventSeries("ticker:VIX", "CBOE VIX", "변동성", Source.VIX, "VIX", levels("7 10", "15 20")));

    /** 반응 계열 — 고정 목록(명세 D8)의 미국 ETF. SHY는 단기 현금성이라 반응을 볼 뜻이 적어 뺍니다. */
    static final List<ResponseSeries> RESPONSES = List.of(
            new ResponseSeries("etf:SPY", "S&P 500 (SPY)", "SPY"),
            new ResponseSeries("etf:QQQ", "나스닥 100 (QQQ)", "QQQ"),
            new ResponseSeries("etf:IEF", "미국채 7-10년 (IEF)", "IEF"),
            new ResponseSeries("etf:TLT", "미국 장기국채 (TLT)", "TLT"),
            new ResponseSeries("etf:GLD", "금 (GLD)", "GLD"),
            new ResponseSeries("etf:UUP", "달러 인덱스 (UUP)", "UUP"),
            new ResponseSeries("etf:DBC", "원자재 바스켓 (DBC)", "DBC"),
            new ResponseSeries("etf:XLK", "정보기술 (XLK)", "XLK"),
            new ResponseSeries("etf:XLC", "통신서비스 (XLC)", "XLC"),
            new ResponseSeries("etf:XLY", "임의소비재 (XLY)", "XLY"),
            new ResponseSeries("etf:XLI", "산업재 (XLI)", "XLI"),
            new ResponseSeries("etf:XLF", "금융 (XLF)", "XLF"),
            new ResponseSeries("etf:XLV", "헬스케어 (XLV)", "XLV"),
            new ResponseSeries("etf:XLP", "필수소비재 (XLP)", "XLP"),
            new ResponseSeries("etf:XLE", "에너지 (XLE)", "XLE"),
            new ResponseSeries("etf:XLB", "소재 (XLB)", "XLB"),
            new ResponseSeries("etf:XLU", "유틸리티 (XLU)", "XLU"),
            new ResponseSeries("etf:XLRE", "부동산 (XLRE)", "XLRE"));

    /** 고정 한계. 재현 기간 줄은 실제 기간에서 만들어 맨 앞에 붙입니다. */
    static final List<String> LIMITS = List.of(
            TrackRecordService.ADJUSTED_PRICE_LIMIT,
            "임계값은 정해 둔 목록에서만 고릅니다. 계열·크기를 바꿔 가며 좋아 보이는 숫자를 찾으면 우연을 신호로 착각합니다 — 표본 수와 "
                    + "아무 때나(비교 기준)·초과를 함께 보세요.",
            "이어진 날의 사건은 따로 세므로 수익률 기간이 겹칩니다. 그래서 표본 수와 겹치지 않는 표본 수를 따로 적습니다.",
            "FRED 일별 값은 다음 영업일에 안다고 봅니다. 미국 공휴일은 반영하지 않아, 공휴일 다음 날 나온 값을 하루 일찍 안 것으로 볼 수 있습니다.",
            "과거 성과는 미래 수익을 보장하지 않습니다. 이 표는 사건 뒤의 움직임을 보여 줄 뿐 매매 권유가 아닙니다.");

    /** 검사를 마친 요청. {@code threshold}는 목록에 있는 값 그대로입니다. */
    record Request(EventSeries x, ResponseSeries y, int move, EventReaction.Direction direction, BigDecimal threshold) {

        String cacheKey() {
            return x.id() + ":" + y.id() + ":" + move + ":" + direction.name() + ":" + threshold.toPlainString();
        }
    }

    private final StoreRepository repository;
    private final StoreReader store;
    private final Clock clock;

    @Autowired
    public EventReactionService(StoreRepository repository, StoreReader store) {
        this(repository, store, Clock.systemUTC());
    }

    EventReactionService(StoreRepository repository, StoreReader store, Clock clock) {
        this.repository = repository;
        this.store = store;
        this.clock = clock;
    }

    // =========================================================== 요청 검사
    /**
     * 목록 밖의 값은 400입니다. 응답 캐시에 넣기 전에 부릅니다 — 임의의 값으로 캐시 항목을 늘리지 못하게.
     * 임계값은 실수로 바꿔 견주지 않고 목록의 값과 정확히(소수 그대로) 맞춥니다.
     */
    public Request parse(String x, String y, String move, String direction, String threshold) {
        EventSeries event = EVENTS.stream().filter(series -> series.id().equals(x)).findFirst()
                .orElseThrow(() -> new InvalidRequestException("알 수 없는 사건 계열입니다: " + Params.echo(x)));
        ResponseSeries response = RESPONSES.stream().filter(series -> series.id().equals(y)).findFirst()
                .orElseThrow(() -> new InvalidRequestException("알 수 없는 반응 계열입니다: " + Params.echo(y)));
        int lag = MOVES.stream().filter(value -> String.valueOf(value).equals(move)).findFirst()
                .orElseThrow(() -> new InvalidRequestException("움직임 기간은 1(하루) 또는 5(한 주)입니다: " + Params.echo(move)));
        EventReaction.Direction dir = switch (direction == null ? "" : direction) {
            case "up" -> EventReaction.Direction.UP;
            case "down" -> EventReaction.Direction.DOWN;
            case "abs" -> EventReaction.Direction.ABS;
            default -> throw new InvalidRequestException("방향은 up·down·abs 가운데 하나입니다: " + Params.echo(direction));
        };
        List<BigDecimal> allowed = event.thresholds().get(lag);
        BigDecimal value = decimal(threshold);
        BigDecimal chosen = value == null ? null
                : allowed.stream().filter(level -> level.compareTo(value) == 0).findFirst().orElse(null);
        if (chosen == null) {
            throw new InvalidRequestException("고를 수 있는 크기가 아닙니다: " + Params.echo(threshold) + " (가능: "
                    + String.join("·", allowed.stream().map(BigDecimal::toPlainString).toList()) + event.unit() + ")");
        }
        return new Request(event, response, lag, dir, chosen);
    }

    private static BigDecimal decimal(String text) {
        if (text == null || text.isBlank() || text.length() > 12) {
            return null;
        }
        try {
            return new BigDecimal(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // =========================================================== 목록
    /** 고를 수 있는 계열·임계값과 계열마다 쓸 수 있는 기간. */
    public Map<String, Object> options() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> events = new ArrayList<>();
        for (EventSeries series : EVENTS) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", series.id());
            entry.put("label", series.label());
            entry.put("group", series.group());
            entry.put("unit", series.unit());
            entry.put("moveKind", series.measure() == EventReaction.Measure.PERCENT ? "return" : "change");
            Map<String, Object> thresholds = new LinkedHashMap<>();
            series.thresholds().forEach((lag, levels) -> thresholds.put(String.valueOf(lag), levels));
            entry.put("thresholds", thresholds);
            putPeriod(entry, eventSeries(series));
            events.add(entry);
        }
        List<Map<String, Object>> responses = new ArrayList<>();
        for (ResponseSeries series : RESPONSES) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", series.id());
            entry.put("label", series.label());
            putPeriod(entry, prices(series.ticker()));
            responses.add(entry);
        }
        out.put("events", events);
        out.put("responses", responses);
        out.put("horizonsWeeks", HORIZONS);
        out.put("minSamples", RegimeBacktest.MIN_SAMPLES);
        out.put("minIndependent", RegimeBacktest.MIN_INDEPENDENT);
        return out;
    }

    private static void putPeriod(Map<String, Object> entry, NavigableMap<LocalDate, Double> series) {
        entry.put("from", series.isEmpty() ? null : series.firstKey().toString());
        entry.put("to", series.isEmpty() ? null : series.lastKey().toString());
    }

    // =========================================================== 계산
    public Map<String, Object> reaction(Request request) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("x", Map.of("id", request.x().id(), "label", request.x().label(), "unit", request.x().unit()));
        out.put("y", Map.of("id", request.y().id(), "label", request.y().label()));
        out.put("move", request.move());
        out.put("direction", request.direction().name().toLowerCase(java.util.Locale.ROOT));
        out.put("threshold", request.threshold());
        out.put("horizonsWeeks", HORIZONS);
        out.put("minSamples", RegimeBacktest.MIN_SAMPLES);
        out.put("minIndependent", RegimeBacktest.MIN_INDEPENDENT);
        out.put("limits", LIMITS);

        NavigableMap<LocalDate, Double> x = eventSeries(request.x());
        NavigableMap<LocalDate, Double> y = prices(request.y().ticker());
        if (x.isEmpty() || y.isEmpty()) {
            out.put("available", false);
            out.put("message", "%s 저장본이 없습니다. 데이터 저장소 상태에서 수집을 확인하세요."
                    .formatted(x.isEmpty() ? request.x().label() : request.y().label()));
            return out;
        }
        LocalDate today = Kst.today(clock);
        for (Map.Entry<String, LocalDate> last : List.of(Map.entry(request.x().label(), x.lastKey()),
                Map.entry(request.y().label(), y.lastKey()))) {
            if (ChronoUnit.DAYS.between(last.getValue(), today) > STALE_DAYS) {
                out.put("available", false);
                out.put("stale", true);
                out.put("message", "%s 이력이 %s에서 멈췄습니다(%d일 넘게 새 값 없음). 멈춘 이력으로 낸 표를 지금의 것처럼 보이지 않게 계산하지 않습니다."
                        .formatted(last.getKey(), last.getValue(), STALE_DAYS));
                return out;
            }
        }

        EventReaction.Spec spec = new EventReaction.Spec(request.move(), request.x().measure(), request.x().known(),
                request.direction(), request.threshold().doubleValue());
        EventReaction.Result result = EventReaction.study(x, y, spec, HORIZONS);
        if (result.evaluatedFrom() == null) {
            out.put("available", false);
            out.put("message", "두 계열이 겹치는 기간이 없습니다.");
            return out;
        }

        List<String> limits = new ArrayList<>();
        limits.add(periodLimit(request, x.firstKey(), y.firstKey(), result.evaluatedFrom(), result.evaluatedTo()));
        limits.addAll(LIMITS);
        out.put("available", true);
        out.put("limits", limits);
        out.put("evaluatedFrom", result.evaluatedFrom().toString());
        out.put("evaluatedTo", result.evaluatedTo().toString());
        out.put("eventCount", result.events().size());
        out.put("pendingCount", result.pending());
        out.put("cells", result.cells().stream().map(cell -> cellMap(cell, false)).toList());
        out.put("baseline", result.baseline().stream().map(cell -> cellMap(cell, true)).toList());
        out.put("recent", recent(result));
        out.put("rule", rule(request));
        return out;
    }

    /** 표본이 부족하면 수익률 숫자를 내지 않습니다(표본 수는 냄). 비교 기준은 늘 냅니다. */
    private static Map<String, Object> cellMap(EventReaction.Cell cell, boolean baseline) {
        ForwardReturns.Summary summary = cell.summary();
        boolean show = baseline ? summary.count() > 0 : cell.sufficient();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("horizonWeeks", cell.horizonWeeks());
        out.put("count", summary.count());
        out.put("independent", cell.independent());
        out.put("sufficient", show);
        out.put("mean", show ? summary.mean() : null);
        out.put("median", show ? summary.median() : null);
        out.put("winRate", show ? summary.winRate() : null);
        out.put("best", show ? summary.best() : null);
        out.put("worst", show ? summary.worst() : null);
        if (!baseline) {
            out.put("excessMean", show ? cell.excessMean() : null);
            out.put("excessMedian", show ? cell.excessMedian() : null);
        }
        return out;
    }

    private static List<Map<String, Object>> recent(EventReaction.Result result) {
        List<EventReaction.Occurrence> events = result.events();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = events.size() - 1; i >= 0 && out.size() < RECENT; i--) {
            EventReaction.Occurrence event = events.get(i);
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("date", event.date().toString());
            entry.put("knownOn", event.knownOn().toString());
            entry.put("move", event.move());
            Map<String, Double> returns = new LinkedHashMap<>();
            for (int h = 0; h < HORIZONS.length; h++) {
                returns.put(String.valueOf(HORIZONS[h]), event.returns().get(h));
            }
            entry.put("returns", returns);
            out.add(entry);
        }
        return out;
    }

    static String rule(Request request) {
        String size = request.threshold().toPlainString() + request.x().unit();
        String way = switch (request.direction()) {
            case UP -> size + " 이상 오른";
            case DOWN -> size + " 이상 내린";
            case ABS -> "위아래로 " + size + " 이상 움직인";
        };
        String period = request.move() == 1 ? "하루(전 관측 대비)" : "한 주(5관측 전 대비)";
        String known = request.x().source() == Source.FRED ? "다음 영업일(FRED 발표)" : "그날 종가";
        return "%s의 %s 움직임이 %s 날을 사건으로 보고, 그 사실을 안 날(%s) 다음 거래일 종가에서 출발해 %s의 1·4·13주 뒤 종가까지 잽니다. "
                .formatted(request.x().label(), period, way, known, request.y().label())
                + "진입일이 같은 사건은 한 번만 셉니다. 아무 때나는 같은 기간의 모든 날을 같은 규칙으로 잰 값입니다.";
    }

    /** 재현 기간 한 줄 — 가장 늦게 시작하는 계열과 실제 기간. */
    static String periodLimit(Request request, LocalDate xFrom, LocalDate yFrom, LocalDate from, LocalDate to) {
        String latest = yFrom.isAfter(xFrom) ? request.y().label() : request.x().label();
        double years = ChronoUnit.DAYS.between(from, to) / 365.25;
        String note = switch (request.x().source()) {
            case FRED -> request.x().group().equals("신용") ? " 신용 스프레드는 FRED가 최근 3년만 주어 기간이 짧습니다." : "";
            case VIX -> " VIX는 5년 저장본입니다.";
            case ETF -> "";
        };
        return "%s 이력이 %s부터라 재현 기간은 약 %.1f년(%s~%s)입니다.%s".formatted(latest, from, years, from, to, note);
    }

    // =========================================================== 읽기 (수집을 깨우지 않음)
    private NavigableMap<LocalDate, Double> eventSeries(EventSeries series) {
        return switch (series.source()) {
            case ETF -> prices(series.key());
            case FRED -> timeseries(Datasets.TS_FRED, series.key());
            case VIX -> vix();
        };
    }

    /** ETF 수정 종가 — 수집기가 다시 쓰는 최근 10년만. */
    NavigableMap<LocalDate, Double> prices(String ticker) {
        return recentWindow(timeseries(Datasets.TS_EQUITY_CLOSE, ticker));
    }

    static NavigableMap<LocalDate, Double> recentWindow(NavigableMap<LocalDate, Double> prices) {
        if (prices.isEmpty()) {
            return prices;
        }
        LocalDate cut = prices.lastKey().minusYears(PRICE_YEARS).plusDays(PRICE_MARGIN_DAYS);
        return new TreeMap<>(prices.tailMap(cut, true));
    }

    private NavigableMap<LocalDate, Double> timeseries(String dataset, String seriesId) {
        NavigableMap<LocalDate, Double> out = new TreeMap<>();
        for (StoreRepository.TimeseriesPoint point : repository.readTimeseries(dataset, seriesId, null)) {
            if (point.value() != null && Double.isFinite(point.value())) {
                out.put(point.date(), point.value());
            }
        }
        return out;
    }

    private NavigableMap<LocalDate, Double> vix() {
        return store.readStored(Datasets.tickerHistory("^VIX", Datasets.VOLATILITY_STORE_PERIOD))
                .filter(snapshot -> snapshot.payload() != null)
                .map(snapshot -> Json.pointSeries(snapshot.payload()))
                .orElseGet(TreeMap::new);
    }
}
