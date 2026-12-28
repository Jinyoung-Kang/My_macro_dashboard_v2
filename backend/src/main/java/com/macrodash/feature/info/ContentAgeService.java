package com.macrodash.feature.info;

import com.macrodash.analytics.ContentAge;
import com.macrodash.analytics.ContentAge.State;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.feature.paper.MarketCalendars;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 자료 날짜 점검(ADR 0061) — 수집은 성공했는데 받은 자료의 날짜가 멈춘 저장본을 찾습니다. 저장본마다의 날짜 자리와 기한이 이 클래스의 표 하나에 있고, 판정은
 * {@link ContentAge}가 합니다. 쓰는 곳은 상태 화면의 저장본 표({@link #ages})와 출처 끊김 목록·운영 알림({@link #check})입니다.
 *
 * <p>저장본만 읽고 수집을 요청하지 않습니다. 끝 날짜는 DB에서 꺼내고(본문을 가져오지 않음) <b>수집 시각이 바뀐 저장본만</b> 다시 읽습니다 — 종가 저장본은 수 MB라
 * 5분마다 풀 수 없습니다.
 */
@Service
public class ContentAgeService {

    private static final Logger log = LoggerFactory.getLogger(ContentAgeService.class);

    private enum Market { US, KR }

    /**
     * 저장본 하나의 날짜 자리와 기한.
     *
     * @param task     그 저장본을 쓰는 수집기 태스크(사건을 묶는 단위)
     * @param deadline 기한. null이면 정하지 않음 — 날짜만 보이고 판정하지 않습니다
     * @param read     끝 날짜 읽기(못 읽으면 null)
     */
    private record Entry(String dataset, String task, Market market, ContentAge.Rule deadline, Function<StoreReader, LocalDate> read) {
    }

    /** 미국 세션 S의 일별 종가는 다음 날 뉴욕 01:00까지. 야후가 평소에도 뉴욕 20시 뒤 한두 시간 끝 봉을 빼므로(QA-1054) 그 시간은 지나고 봅니다. */
    private static final ContentAge.Rule US_CLOSE = ContentAge.Rule.dueAfterDays(1, LocalTime.of(1, 0));
    /** 세션마다 한 번 받는 두 저장본 — 마지막 회차(다음 날 뉴욕 5시, 금리 경로는 6시)를 지난 07:00. */
    private static final ContentAge.Rule US_ONCE = ContentAge.Rule.dueAfterDays(1, LocalTime.of(7, 0));
    private static final ContentAge.Rule FRED_DAILY = ContentAge.Rule.sessionsBehind(4);

    private static final List<Entry> TABLE = table();

    private static List<Entry> table() {
        List<Entry> out = new ArrayList<>();
        out.add(new Entry(Datasets.SNAP_PAPER_QUOTES, "paper_quotes", Market.US, US_CLOSE, entries(Datasets.SNAP_PAPER_QUOTES, "tickers", "{dates,-1}")));
        out.add(new Entry(Datasets.SNAP_SECTOR_HISTORY, "sector_history", Market.US, US_CLOSE,
                entries(Datasets.SNAP_SECTOR_HISTORY, "tickers", "{dates,-1}")));
        out.add(new Entry(Datasets.SNAP_EQUITY_HISTORY, "equity_history", Market.US, US_CLOSE,
                entries(Datasets.SNAP_EQUITY_HISTORY, "tickers", "{dates,-1}")));
        out.add(new Entry(Datasets.SNAP_FX_HISTORY, "fx_history", Market.US, US_CLOSE, entries(Datasets.SNAP_FX_HISTORY, "series", "{dates,-1}")));
        for (String symbol : List.of("^VIX", "^MOVE")) {
            String name = Datasets.tickerHistory(symbol, Datasets.VOLATILITY_STORE_PERIOD);
            out.add(new Entry(name, "volatility_history", Market.US, US_CLOSE, text(name, "{points,-1,date}")));
        }
        for (String id : List.of("DGS2", "DGS10", "DGS30", "DGS3MO", "DFII10", "T10Y3M", "T10YIE", "BAMLH0A0HYM2", "BAMLC0A0CM")) {
            out.add(fred(id, FRED_DAILY));
        }
        // 주 단위 지수는 다음 발표 직전에 12~13일, 월 단위는 60일 남짓까지 묵는 것이 정상입니다.
        out.add(fred("NFCI", ContentAge.Rule.olderThanDays(16)));
        out.add(fred("STLFSI4", ContentAge.Rule.olderThanDays(16)));
        out.add(fred("CPF3M", ContentAge.Rule.olderThanDays(75)));
        // rows는 발표 주기가 다른 세 시계열을 앞 값으로 채워 끝 날짜가 늘 새것입니다. 채우기 전 날짜로 보고, 주간 두 시계열 가운데 더 묵은 쪽이 이 저장본의 날짜입니다.
        // 수요일 값은 평소 8~9일 뒤에 다음 값으로 바뀌지만, 연휴로 목요일 발표가 다음 월요일로 밀린 해(2020·2025·2026년 12월)에는 12일이 걸렸습니다(QA-1163). 하루 늦게
        // 받는 것까지 두고도 거른 발표를 그다음 발표(15일째) 전에 알립니다.
        out.add(new Entry(Datasets.SNAP_FED_LIQUIDITY, "fed_liquidity", Market.US, ContentAge.Rule.olderThanDays(13), reader -> {
            LocalDate assets = text(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WALCL}").apply(reader);
            LocalDate treasury = text(Datasets.SNAP_FED_LIQUIDITY, "{componentDates,WTREGEN}").apply(reader);
            return assets == null || treasury == null ? null : assets.isBefore(treasury) ? assets : treasury;
        }));
        // 여섯 계약은 코드마다 따로 받는 시계열입니다 — 하나만 멈춰도 보이게 가장 묵은 날짜로 봅니다(이어 쓴 계약은 뺌).
        out.add(new Entry(Datasets.SNAP_COT_HISTORY, "cot_history", Market.US, ContentAge.Rule.olderThanDays(15),
                reader -> reader.readStoredEntryDates(Datasets.SNAP_COT_HISTORY, "assets", "{rows,-1,date}").keySet().stream()
                        .min(Comparator.naturalOrder()).map(ContentAge::date).orElse(null)));
        // 이 저장본의 session은 받으려던 세션이라 출처가 앞날 봉만 줘도 새것으로 보입니다. 받은 봉의 끝 날짜로 봅니다.
        out.add(new Entry(Datasets.SNAP_KR_PAPER_QUOTES, "kr_paper_quotes", Market.KR, ContentAge.Rule.dueAfterDays(0, LocalTime.of(23, 30)),
                entries(Datasets.SNAP_KR_PAPER_QUOTES, "codes", "{bars,-1,date}")));
        out.add(new Entry(Datasets.SNAP_FSC_PRICES_META, "fsc_prices", Market.KR, ContentAge.Rule.dueNextSession(LocalTime.of(19, 0)),
                text(Datasets.SNAP_FSC_PRICES_META, "{latestBasDt}")));
        out.add(new Entry(Datasets.SNAP_US_BREADTH, "us_breadth", Market.US, US_ONCE, text(Datasets.SNAP_US_BREADTH, "{session}")));
        out.add(new Entry(Datasets.SNAP_FED_FUNDS_FUTURES, "fed_funds_futures", Market.US, US_ONCE,
                text(Datasets.SNAP_FED_FUNDS_FUTURES, "{session}")));

        // 기한을 정하지 않은 한국 일별 자료 — 날짜만 보이고, 한 주 지켜본 뒤 정합니다(ADR 0061). 토스·네이버 목록은 최근 날짜부터입니다.
        out.add(new Entry(Datasets.SNAP_KRX_FUTURES, "krx_futures", Market.KR, null, text(Datasets.SNAP_KRX_FUTURES, "{rows,-1,date}")));
        String daum = Datasets.daumFuturesTrend(Datasets.DAUM_TREND_LOOKBACK);
        out.add(new Entry(daum, "daum_futures_trend", Market.KR, null, text(daum, "{dataDate}")));
        out.add(new Entry(Datasets.SNAP_TOSS_MARKET_FLOWS, "toss_market_flows", Market.KR, null,
                entries(Datasets.SNAP_TOSS_MARKET_FLOWS, "markets", "{records,0,date}")));
        out.add(new Entry(Datasets.SNAP_KR_PAPER_FLOWS_STATUS, "kr_paper_flows", Market.KR, null,
                entries(Datasets.SNAP_KR_PAPER_FLOWS_STATUS, "codes", "{latestDate}")));
        out.add(new Entry(Datasets.SNAP_INFO_NAVER_FLOWS, "info_naver_flows", Market.KR, null,
                entries(Datasets.SNAP_INFO_NAVER_FLOWS, "trend", "{rows,0,date}")));
        out.add(new Entry(Datasets.SNAP_INFO_KRX_DAILY, "info_krx_daily", Market.KR, null, text(Datasets.SNAP_INFO_KRX_DAILY, "{asOf}")));
        return List.copyOf(out);
    }

    private static Entry fred(String id, ContentAge.Rule deadline) {
        String name = Datasets.fredSeries(id);
        return new Entry(name, "fred_series", Market.US, deadline, text(name, "{points,-1,date}"));
    }

    private static Function<StoreReader, LocalDate> text(String name, String path) {
        return reader -> ContentAge.date(reader.readStoredText(name, path));
    }

    private static Function<StoreReader, LocalDate> entries(String name, String group, String path) {
        return reader -> ContentAge.modal(reader.readStoredEntryDates(name, group, path));
    }

    /**
     * 저장본 하나의 지금 판정.
     *
     * @param collectedAt 수집 시각. 저장본이 아직 없으면 null
     * @param contentDate 자료의 끝 날짜. 저장본이 없거나 읽을 수 없으면 null
     * @param expected    기다리는 날짜. 기한을 정하지 않았거나 달력을 모르면 null
     * @param state       판정. 기한을 정하지 않은 저장본은 null
     */
    public record Age(String dataset, String task, Instant collectedAt, LocalDate contentDate, LocalDate expected, State state) {
    }

    /** 끊김 목록이 쓰는 결과 — 태스크마다의 사건과 판정. */
    public record Check(List<SourceIncidents.Incident> incidents, Map<String, State> tasks) {
        static final Check NONE = new Check(List.of(), Map.of());
    }

    private record Read(Instant collectedAt, LocalDate contentDate) {
    }

    private final StoreReader reader;
    private final MarketCalendars calendars;
    private final PaperTelegram telegram;
    /** 저장본 이름 → 그 수집 시각의 끝 날짜. */
    private final Map<String, Read> reads = new ConcurrentHashMap<>();

    public ContentAgeService(StoreReader reader, MarketCalendars calendars, PaperTelegram telegram) {
        this.reader = reader;
        this.calendars = calendars;
        this.telegram = telegram;
    }

    /** 표에 있는 저장본의 판정(표의 순서) — 저장본이 아직 없으면 수집 시각이 null인 {@code UNKNOWN}이고, 기한이 없는 저장본은 있을 때만 넣습니다. */
    public Map<String, Age> ages(Instant now) {
        Map<String, Instant> collected = reader.readStoredCollectedAt(TABLE.stream().map(Entry::dataset).toList());
        TradingCalendar us = calendar(calendars::us);
        TradingCalendar kr = calendar(calendars::kr);
        Map<String, Age> out = new LinkedHashMap<>();
        for (Entry entry : TABLE) {
            Instant collectedAt = collected.get(entry.dataset());
            if (entry.deadline() == null) {
                if (collectedAt != null) {
                    out.put(entry.dataset(), new Age(entry.dataset(), entry.task(), collectedAt, contentDate(entry, collectedAt), null, null));
                }
                continue;
            }
            LocalDate latest = collectedAt == null ? null : contentDate(entry, collectedAt);
            LocalDate expected = ContentAge.expected(entry.deadline(), now, entry.market() == Market.US ? us : kr);
            out.put(entry.dataset(), new Age(entry.dataset(), entry.task(), collectedAt, latest, expected, ContentAge.judge(latest, expected)));
        }
        return out;
    }

    /**
     * 지금의 '자료 날짜가 멈춤' 사건과 태스크별 판정. <b>운영 봇 값이 있을 때만</b> 봅니다 — 로컬·QA는 저장본이 오래돼 모든 화면의 띠가 늘 켜지므로
     * 상태 화면의 칸만 채웁니다.
     *
     * <p>태스크의 판정은 가진 저장본 가운데 하나라도 멈췄으면 {@code AGED}, 하나라도 모르면 {@code UNKNOWN}, 모두 닿았으면 {@code OK}입니다. 한 번도 저장되지
     * 않은 저장본은 멈춘 적이 없어 셈에서 빼고, 저장본이 하나도 없는 태스크는 {@code UNKNOWN}입니다.
     */
    public Check check(Instant now) {
        if (!telegram.configured()) {
            return Check.NONE;
        }
        Map<String, List<Age>> byTask = new LinkedHashMap<>();
        for (Age age : ages(now).values()) {
            if (age.state() != null) {
                byTask.computeIfAbsent(age.task(), task -> new ArrayList<>()).add(age);
            }
        }
        List<SourceIncidents.Incident> incidents = new ArrayList<>();
        Map<String, State> tasks = new LinkedHashMap<>();
        byTask.forEach((task, ages) -> {
            List<Age> stored = ages.stream().filter(age -> age.collectedAt() != null).toList();
            List<Age> aged = stored.stream().filter(age -> age.state() == State.AGED).toList();
            if (!aged.isEmpty()) {
                incidents.add(SourceIncidents.aged(task, aged, now));
                tasks.put(task, State.AGED);
            } else {
                boolean known = !stored.isEmpty() && stored.stream().allMatch(age -> age.state() == State.OK);
                tasks.put(task, known ? State.OK : State.UNKNOWN);
            }
        });
        return new Check(List.copyOf(incidents), tasks);
    }

    private LocalDate contentDate(Entry entry, Instant collectedAt) {
        Read known = reads.get(entry.dataset());
        if (known != null && known.collectedAt().equals(collectedAt)) {
            return known.contentDate();
        }
        LocalDate date;
        try {
            date = entry.read().apply(reader);
        } catch (RuntimeException e) {
            // 저장본 하나를 읽지 못해도 나머지는 판정합니다. 기억하지 않아 다음에 다시 읽습니다.
            log.warn("자료 날짜를 읽지 못함({}) — 판정하지 않고 다음에 다시 읽습니다: {}", entry.dataset(), e.toString());
            return null;
        }
        if (date == null) {
            log.warn("자료 날짜를 알 수 없음({}) — 저장본의 그 자리에 읽을 수 있는 날짜가 없습니다", entry.dataset());
        }
        reads.put(entry.dataset(), new Read(collectedAt, date));
        return date;
    }

    /** 그 시장의 달력. 열지 못하면 null — 그 시장의 판정만 '모름'이 됩니다. */
    private static TradingCalendar calendar(Supplier<TradingCalendar> open) {
        try {
            return open.get();
        } catch (RuntimeException e) {
            log.warn("자료 날짜 점검의 거래일 달력을 열지 못함 — 그 시장은 판정하지 않습니다: {}", e.toString());
            return null;
        }
    }
}
