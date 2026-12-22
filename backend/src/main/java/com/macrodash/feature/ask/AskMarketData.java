package com.macrodash.feature.ask;

import com.macrodash.Kst;
import com.macrodash.analytics.Regime;
import com.macrodash.feature.insight.AnalyticsService;
import com.macrodash.feature.insight.RegimeLogService;
import com.macrodash.feature.snapshot.SnapshotTextService;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.support.AskSource;
import com.macrodash.support.Json;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 문답이 읽는 시장 자료 — 국면 판정과, 원본 데이터 글({@link SnapshotTextService#fullText})에서 질문에 맞는 절. 수집기를 깨우지 않습니다.
 *
 * <p>국면은 판정 기록의 다섯 칸만 옮깁니다. 전환 뒤의 움직임 같은 사후 통계는 답이 매매 신호처럼 읽히게 해 넣지 않습니다(ADR 0062).
 */
@Component
class AskMarketData {

    /**
     * 원본 데이터 글의 절 하나.
     *
     * @param title 실제 제목의 앞부분
     * @param korea 한국 시장의 자료인가 — 미국만 묻는 질문에는 싣지 않음
     * @param words 이 절을 고르는 낱말(소문자)
     */
    private record Section(String key, String title, String href, boolean korea, String words) {
    }

    private static final List<Section> SECTIONS = List.of(
            new Section("macro", "거시경제 매크로 지표", "/macro", false, "금리|환율|달러|지수|증시|주가|(?<![가-힣])유가|국제유가|원유|금값|비트코인|국채"),
            new Section("advanced", "심화 매크로 지표", "/macro", false, "금리|물가|인플레|고용|실업|cpi|연준"),
            new Section("risk", "금융 리스크", "/macro", false, "리스크|위험|변동성|스프레드|vix"),
            new Section("liquidity", "연준 순유동성", "/liquidity", false, "유동성|연준|역레포"),
            new Section("sector", "섹터 & 자산군", "/sector", false, "섹터|업종|자산군|로테이션"),
            new Section("cot", "글로벌 투기세력", "/cot", false, "투기|선물|cot"),
            new Section("krx", "국내 파생", "/krx", true, "수급|외국인|파생|선물|옵션"),
            new Section("radar", "국내 수급 레이더", "/radar", true, "수급|외국인|순매수|순매도"),
            new Section("13f", "기관 13F", "/institutions", false, "13f|버핏"));
    /** 앞 질문에서 주제만 이어받아 고를 낱말이 없을 때. */
    private static final List<String> DEFAULT_SECTIONS = List.of("macro", "risk");

    /**
     * 원본 데이터 글의 수급 레이더 절이 읽는 저장본. 하나라도 없으면 {@code RadarService.ranking}이 {@code quietly} 안에서도 수집기를 직접 불러(최대 90초) 글을 만들지
     * 않습니다. 글이 다른 조합을 읽기 시작하면 {@code AskMarketDataTest}가 실제 서비스로 잡습니다.
     */
    static final List<String> RADAR = List.of(
            Datasets.radarScanner("KOSPI", "외국인", "순매수", "TODAY"),
            Datasets.radarScanner("KOSPI", "기관", "순매수", "TODAY"),
            Datasets.radarScanner("KOSPI", "외국인", "순매도", "TODAY"));

    private static final int REGIME_ENTRIES = 5;
    private static final Pattern RULE = Pattern.compile("(?m)^={20,}$");
    private static final Pattern COLLECTED = Pattern.compile("수집 시각:? (\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}) KST");
    private static final Map<String, String> INPUTS = inputs();

    private final StoreReader store;
    private final SnapshotTextService texts;
    private final AnalyticsService analytics;
    private final RegimeLogService regimeLog;

    AskMarketData(StoreReader store, SnapshotTextService texts, AnalyticsService analytics, RegimeLogService regimeLog) {
        this.store = store;
        this.texts = texts;
        this.analytics = analytics;
        this.regimeLog = regimeLog;
    }

    /** 절을 고르는 낱말 전부 — 하나라도 맞으면 {@link AskTopic#MARKET}. */
    static String words() {
        return SECTIONS.stream().map(Section::words).collect(Collectors.joining("|"));
    }

    /** 지금 국면 판정과 최근 판정 기록. */
    AskSource regime() {
        return store.quietly(() -> {
            AnalyticsService.RegimeReading now = analytics.regimeNow();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("지금 판정", now.verdict().label());
            body.put("설명", now.verdict().summary());
            List<Map<String, Object>> inputs = new ArrayList<>();
            now.inputs().forEach((key, input) -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("입력", INPUTS.getOrDefault(key, key));
                row.put("값", input.get("value") instanceof Number n ? reading(key, n.doubleValue()) : "—");
                row.put("자료의 날짜", input.get("asOf") == null ? "—" : String.valueOf(input.get("asOf")));
                inputs.add(row);
            });
            body.put("판정의 입력", inputs);
            if (!now.verdict().missing().isEmpty()) {
                body.put("빠진 입력", String.join(", ", now.verdict().missing()));
            }
            List<Map<String, Object>> entries = new ArrayList<>();
            for (Object item : regimeLog.recent(REGIME_ENTRIES, true).get("entries") instanceof List<?> list ? list : List.of()) {
                Map<?, ?> entry = (Map<?, ?>) item;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("날짜", String.valueOf(entry.get("date")));
                row.put("판정", entry.get("label") + "(" + entry.get("code") + ")");
                if (entry.get("inputs") instanceof JsonNode values) {
                    values.properties().forEach(e -> {
                        Double value = Json.asDouble(e.getValue(), "value");
                        row.put(INPUTS.getOrDefault(e.getKey(), e.getKey()), value == null ? "—" : reading(e.getKey(), value));
                    });
                }
                if (entry.get("missing") instanceof List<?> missing && !missing.isEmpty()) {
                    row.put("빠진 입력", missing.stream().map(String::valueOf).collect(Collectors.joining(", ")));
                }
                entries.add(row);
            }
            if (!entries.isEmpty()) {
                body.put("최근 판정 기록", entries);
            }
            return new AskSource("regime", "국면 판정", null, "/regime", false, body);
        });
    }

    /** 질문에 맞는 절 — 수급 레이더의 저장본이 하나라도 없으면 빈 목록. */
    List<AskSource> sections(String question, boolean korea) {
        return store.quietly(() -> {
            if (RADAR.stream().anyMatch(name -> store.readStored(name).filter(found -> found.payload() != null).isEmpty())) {
                return List.of();
            }
            List<Section> wanted = wanted(question, korea);
            // 앞머리(첫 절 앞)에서는 값을 읽는 법을 적은 줄만 씁니다.
            String[] parts = texts.fullText().split("(?m)^## ");
            List<String> legend = parts[0].lines().filter(line -> line.startsWith("표기:") || line.startsWith("성격 표기:")).toList();
            List<AskSource> out = new ArrayList<>();
            for (Section section : wanted) {
                for (int i = 1; i < parts.length; i++) {
                    if (parts[i].startsWith(section.title())) {
                        out.add(source(section, RULE.split(parts[i], 2)[0], legend));
                        break;
                    }
                }
            }
            return out;
        });
    }

    private static List<Section> wanted(String question, boolean korea) {
        String text = question.toLowerCase(Locale.ROOT);
        List<Section> open = SECTIONS.stream().filter(s -> korea || !s.korea()).toList();
        List<Section> found = open.stream().filter(s -> Pattern.compile(s.words()).matcher(text).find()).toList();
        return found.isEmpty() ? open.stream().filter(s -> DEFAULT_SECTIONS.contains(s.key())).toList() : found;
    }

    private static AskSource source(Section section, String text, List<String> legend) {
        List<String> lines = text.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        Matcher collected = COLLECTED.matcher(text);
        Instant asOf = collected.find() ? LocalDateTime.parse(collected.group(1), Kst.DISPLAY.withZone(null)).atZone(Kst.ZONE).toInstant() : null;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("읽는 법", legend);
        body.put("내용", lines.subList(1, lines.size()));
        return new AskSource("market:" + section.key(), "시장 자료 · " + lines.get(0), asOf, section.href(), false, body);
    }

    private static Map<String, String> inputs() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("curve10y3m", "10Y-3M 금리차");
        out.put("nfci", "금융상황지수(NFCI)");
        out.put("hyOas", "하이일드 스프레드");
        out.put("liquidity4w", "순유동성 4주 변화");
        return out;
    }

    /** 판정 입력의 단위는 {@link Regime#classify}의 것 — NFCI는 단위가 없습니다. */
    private static String reading(String key, double value) {
        return switch (key) {
            case "curve10y3m", "hyOas" -> String.format(Locale.ROOT, "%.2f%%p", value);
            case "liquidity4w" -> String.format(Locale.ROOT, "%+.3f조 달러", value);
            default -> String.format(Locale.ROOT, "%.3f", value);
        };
    }
}
