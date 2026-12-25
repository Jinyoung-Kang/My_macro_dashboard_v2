package com.macrodash.feature.paper;

import com.macrodash.analytics.FigureCheck;
import com.macrodash.analytics.FigureCheck.Num;
import com.macrodash.analytics.FigureCheck.Source;
import com.macrodash.analytics.FigureCheck.Unit;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.support.FigureChecks;
import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 결정 상세의 숫자 대조(ADR 0058) — 모델이 쓴 판단 글의 숫자를 그 결정이 받은 자료(패킷·프레임)와 견줍니다. 결정을 열 때마다 계산하고 아무것도 쓰지 않습니다.
 *
 * <p>패킷은 JSON 글자 그대로가 아니라 칸을 따라 걸으며 읽습니다: 숫자 칸은 이름이 말하는 배율을 적용해({@link Collector#number}) 알리고, 글 칸은 이어 붙입니다.
 * 억 원·백만 달러로 적힌 칸을 그대로 두면 '1.23조' 같은 바른 숫자가 못 찾은 숫자가 되기 때문입니다. 모르는 단위는 짐작하지 않고
 * {@link Unit#UNKNOWN}으로 둡니다 — 단위를 틀리게 적으면 맞는 숫자가 못 찾은 숫자가 됩니다.
 */
final class DecisionFigures {

    private DecisionFigures() {
    }

    /** 견줄 글과 근거. */
    record Inputs(String answer, List<Source> sources) {
    }

    /** 응답 칸 {@code figureCheck} — 견줄 수 없는 결정({@link #inputs})과 대조가 실패한 결정은 null. */
    static Map<String, Object> view(PaperStore store, Decision d) {
        return FigureChecks.view("paper-decision", () -> {
            Inputs inputs = inputs(store, d);
            return inputs == null ? null : FigureCheck.check(inputs.answer(), inputs.sources());
        });
    }

    /**
     * 그 결정에서 견줄 것 — 규칙 계좌, 패킷이 없는 행, 형식 검사를 지난 응답이 없는 행(호출 실패·건너뜀)은 null. 그때의 프레임 판이나 설정 판을 읽지 못해도
     * null입니다: 근거 하나가 빠진 채 대조하면 프레임에 있는 숫자가 못 찾은 숫자로 보입니다.
     *
     * <p>프레임 글은 결정 행에 없어 그 판의 본문과 설정으로 다시 만듭니다. 지도 모드로 보낸 결정(ADR 0057 단계 3)도 전체 프레임과 견줍니다.
     */
    static Inputs inputs(PaperStore store, Decision d) {
        if (!FrameGraphService.BASE_PROFILES.containsKey(d.bookCode()) || d.packet() == null || d.response() == null
                || !d.response().has("schemaVersion") || d.frameworkVersion() == null) {
            return null;
        }
        PaperStore.FrameworkVersion frame = store.frameworkVersion(d.frameworkVersion()).orElse(null);
        JsonNode settings = store.settingsAt(d.settingsVersion()).map(PaperStore.SettingsRow::body).orElse(null);
        if (frame == null || settings == null) {
            return null;
        }
        ClaudeBookProfile profile = (FreeTimingSettings.from(settings).on(d.bookCode()) ? FrameGraphService.FREE_PROFILES
                : FrameGraphService.BASE_PROFILES).get(d.bookCode());
        boolean decisionCall = !RuleBookService.CHECKPOINT.equals(d.kind()) && !RuleBookService.intraday(d.kind());
        return new Inputs(answer(d.response()), sources(d.packet(), d.response(),
                FrameworkService.render(profile, frame.body(), frame.version(), settings, decisionCall,
                        ReturnPath.inPacket(d.packet()))));
    }

    /**
     * 견주는 글 — 받은 자료를 근거로 판단을 설명하는 칸만. 모델이 새 기준을 정하는 칸(무효화 조건·조건·감시 목록·실행 메모)은 자료에 없는 숫자가 정상이라 뺍니다.
     * 되돌릴 몫이 남는 까닭({@link ReturnPath#REASON_KEY})도 다시 볼 날이나 수치를 정하는 칸이라 뺍니다.
     */
    static String answer(JsonNode response) {
        List<String> parts = new ArrayList<>();
        for (String field : List.of("summary", "exposureRationale", "noTradeReason", "exposurePlan")) {
            parts.add(Json.asText(response, field));
        }
        for (JsonNode order : Json.array(response, "orders")) {
            parts.add(Json.asText(order, "thesis"));
        }
        return String.join("\n\n", parts.stream().filter(part -> part != null && !part.isBlank()).toList());
    }

    /**
     * 근거 — 패킷의 자료, 그 응답이 스스로 정한 숫자, 패킷에 실린 앞선 AI 글, 프레임 글 순서입니다(대조가 읽는 글자 수에 상한이 있어, 넘치면 뒤의 것부터 잘립니다).
     * 가운데 둘은 모델이 쓴 숫자라 {@code aiWritten}으로 나눕니다 — 거기에만 있는 숫자는 자료에서 확인된 것이 아닙니다.
     */
    static List<Source> sources(JsonNode packet, JsonNode response, String frame) {
        Collector data = new Collector();
        Collector earlier = new Collector();
        packet.properties().forEach(section -> walk(section.getKey(), section.getValue(), EARLIER_SECTIONS.contains(section.getKey()), data, earlier));
        return List.of(data.source("packet", false), own(response).source("answer", true), earlier.source("earlier", true),
                new Source("frame", false, frame, List.of()));
    }

    /** 응답의 구조화 숫자 — 목표 노출·목표 비중·매도 비율·조건의 기준값. 글이 이 숫자를 다시 적는 것은 옮겨 적은 것이라 못 찾은 숫자가 아닙니다. */
    private static Collector own(JsonNode response) {
        Collector out = new Collector();
        for (String field : List.of("targetEquityExposurePct", "desiredEquityExposurePct")) {
            out.number(field, Json.asDouble(response, field));
        }
        for (JsonNode order : Json.array(response, "orders")) {
            out.number("targetWeightPct", Json.asDouble(order, "targetWeightPct"));
            out.number("sellFraction", Json.asDouble(order, "sellFraction"));
        }
        for (JsonNode condition : Json.array(response, "conditions")) {
            out.condition(condition, "level");
        }
        return out;
    }

    // ------------------------------------------------------------------ 패킷 걷기
    /** 통째로 앞선 결정·판단·복기를 옮긴 섹션. */
    private static final Set<String> EARLIER_SECTIONS = Set.of("10_recentDecisions", "10b_carried", "10c_review", "3_night", "3b_decision",
            "3c_carried");
    /** 자료 섹션 안에서 앞선 결정이 쓴 글을 옮긴 칸 — 보유 행의 진입 논거와 이어받은 조건(ADR 0038). */
    private static final Set<String> EARLIER_KEYS = Set.of("entry", "checks");
    /** 앞선 결정의 섹션 안에 코드가 채워 넣은 값 — 조건의 지금 값, 전일 종가 표, 결정 번호. */
    private static final Set<String> CODE_KEYS = Set.of("current", "prevCloses", "fromDecision", "decisionId");
    /**
     * 판단의 근거가 될 수 없는 관리용 숫자(판·순위·줄과 메모 번호·상한) — 우연히 맞는 숫자를 근거로 세지 않게 뺍니다. 결정 번호와 주문 번호는 글이 '직전
     * 결정(번호)'처럼 가리키므로 남깁니다. 종목 코드가 키인 표가 있어 대소문자를 가립니다.
     */
    private static final Pattern ADMIN = Pattern.compile("k|id|cap|cik|entity|maxChars|delayMinutes|intervalMinutes|consecutiveChecks|sample1y|rank[AB]?"
            + "|\\w*[vV]ersion");
    /** 경제지표 줄의 단위 칸({@link CalendarSection#CONSENSUS_COLUMNS})이 뜻하는 배율. */
    private static final Map<String, Double> UNIT_COLUMN = Map.of("K", 1e3, "M", 1e6, "B", 1e9, "T", 1e12);

    private static void walk(String key, JsonNode node, boolean written, Collector data, Collector earlier) {
        if (node == null || node.isNull() || ADMIN.matcher(key).matches()) {
            return;
        }
        boolean mine = (written || EARLIER_KEYS.contains(key)) && !CODE_KEYS.contains(key);
        Collector into = mine ? earlier : data;
        if (node.isNumber()) {
            into.number(key, node.asDouble());
        } else if (node.isString()) {
            into.text(node.asString());
        } else if (node.isArray()) {
            node.forEach(item -> walk(key, item, mine, data, earlier));
        } else if (node.isObject()) {
            if (Briefing.wonCondition(Json.asText(node, "metric"))) {
                earlier.condition(node, "level");
                data.condition(node, "current");
                into.text(Json.asText(node, "then"));
                return;
            }
            JsonNode columns = node.get("columns");
            node.properties().forEach(field -> {
                if ("rows".equals(field.getKey()) && columns != null && columns.isArray() && field.getValue().isArray()) {
                    field.getValue().forEach(row -> table(columns, row, mine, data, earlier));
                } else if ("liquidity4w".equals(key) && "value".equals(field.getKey()) && field.getValue().isNumber()) {
                    into.scaled(field.getValue().asDouble(), 1e12, Unit.USD);    // 순유동성 4주 변화 — 조 달러(analytics.Regime)
                    into.plain(field.getValue().asDouble());
                } else if ("fromDecision".equals(key) && "id".equals(field.getKey())) {
                    walk("decisionId", field.getValue(), mine, data, earlier);
                } else {
                    walk(field.getKey(), field.getValue(), mine, data, earlier);
                }
            });
        }
    }

    /** 열 이름과 값 줄로 나뉜 표의 한 줄 — 열 이름이 칸 이름입니다. 단위 칸이 있는 줄은 그 배율을 적용한 값도 알립니다. */
    private static void table(JsonNode columns, JsonNode row, boolean written, Collector data, Collector earlier) {
        if (!row.isArray() || row.size() != columns.size()) {
            walk("rows", row, written, data, earlier);
            return;
        }
        Double scale = null;
        for (int i = 0; i < columns.size(); i++) {
            if ("unit".equals(columns.get(i).asString("")) && row.get(i).isString()) {
                scale = UNIT_COLUMN.get(row.get(i).asString());
            }
        }
        for (int i = 0; i < columns.size(); i++) {
            walk(columns.get(i).asString(""), row.get(i), written, data, earlier);
            if (scale != null && row.get(i).isNumber()) {
                (written ? earlier : data).scaled(row.get(i).asDouble(), scale, Unit.NONE);
            }
        }
    }

    /** 근거 하나를 모으는 그릇 — 배율을 적용한 숫자와, 숫자가 든 글. */
    private static final class Collector {

        private static final Pattern RATE = Pattern.compile("(?i).*(?:pct|percent).*");
        /** 0~1로 적힌 비율. */
        private static final Pattern FRACTION = Pattern.compile("weight|filerWeight|groupWeight[AB]|sellFraction|coverage(?:Avg|Min)");
        private static final Set<String> HUNDRED_MILLION_WON = Set.of("sessionNet", "net5", "net20");
        /** 종목별 순매수 주식 수(한국 8_prices) — 자릿수가 원 금액과 겹쳐 주로 적어 둡니다. */
        private static final Pattern SHARES = Pattern.compile("(?:foreign|institution)(?:5|20)");
        private static final Pattern DIGIT = Pattern.compile("\\d");

        private final List<Num> numbers = new ArrayList<>();
        private final List<String> texts = new ArrayList<>();

        /** 숫자 칸 하나 — 칸 이름이 말하는 단위와 배율로. 이름이 말하지 않으면 {@link Unit#UNKNOWN}. */
        void number(String key, Double value) {
            if (value == null) {
                return;
            }
            if (HUNDRED_MILLION_WON.contains(key)) {
                numbers.add(Briefing.hundredMillionWon(value));     // 투자자별 순매수(3_kr_macro.investorFlows) — 억 원
            } else if (key.endsWith("UsdM")) {
                scaled(value, 1e6, Unit.USD);
            } else if (key.endsWith("TrilKrw")) {
                scaled(value, 1e12, Unit.KRW);
            } else if (key.endsWith("Bp")) {
                scaled(value, 0.01, Unit.RATE);
            } else if (RATE.matcher(key).matches()) {
                scaled(value, 1, Unit.RATE);
            } else if (FRACTION.matcher(key).matches()) {
                scaled(value, 100, Unit.RATE);
                plain(value);
            } else if (SHARES.matcher(key).matches()) {
                scaled(value, 1, Unit.QTY);
            } else {
                plain(value);
            }
        }

        /** 조건 줄의 숫자 칸 — 조건 이름이 외국인 순매수면 억 원, 아니면 단위를 모름. */
        void condition(JsonNode condition, String field) {
            Double value = Json.asDouble(condition, field);
            if (value != null && Briefing.wonCondition(Json.asText(condition, "metric"))) {
                numbers.add(Briefing.hundredMillionWon(value));
            } else {
                number(field, value);
            }
        }

        void plain(double value) {
            scaled(value, 1, Unit.UNKNOWN);
        }

        void scaled(double value, double scale, Unit unit) {
            numbers.add(new Num(Math.abs(value) * scale, unit, value < 0 ? '-' : value > 0 ? '+' : ' '));
        }

        void text(String text) {
            if (text != null && DIGIT.matcher(text).find()) {
                texts.add(text);
            }
        }

        /** 글은 빈 줄로 나눠 잇습니다 — 다른 칸의 숫자와 단위가 이어 읽히지 않게. */
        Source source(String id, boolean aiWritten) {
            return new Source(id, aiWritten, String.join("\n\n", texts), List.copyOf(numbers));
        }
    }
}
