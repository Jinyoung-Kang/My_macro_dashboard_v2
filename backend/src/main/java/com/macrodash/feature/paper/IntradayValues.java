package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CarriedConditions;
import com.macrodash.store.Snapshot;
import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 장중 판단 패킷의 값 채우기(ADR 0056 결정 A — 스위치 {@value #US_KEY}·{@value #KR_KEY}, 기본 꺼짐). 판단 이어받기(ADR 0038)를 켠 계좌의 장중 판단
 * 패킷에서, 그 세션 결정의 조건을 매길 값 표에 빠진 값을 <b>새로 수집하지 않고</b> 두 곳에서만 채웁니다.
 *
 * <ul>
 *   <li><b>장중 값</b>({@value #INTRADAY}) — 그 패킷을 조립하는 순간까지 저장된 값: 미국은 지금 그대로(매크로 카드 + 시세), 한국은 시세 + 매크로 카드 저장본의
 *       {@link #KR_CARDS}(원/달러 — 결정 패킷의 환율 일봉과 같은 Yahoo {@code KRW=X}, 0단계 2026-11-30). 한국 카드는 상태 ok·이어받은 값 아님·카드 시각이
 *       그 세션 날짜이고 저장본이 조립 시각 전 {@link #KR_CARD_MAX_AGE} 안일 때만 씁니다.</li>
 *   <li><b>결정 때 값</b>({@value #DECISION}) — 장중에 바뀌지 않는 하루 한 번 값만, 정해 둔 이름({@link #US_DECISION_NAMES}·{@link #KR_DECISION_NAMES})을 그 세션
 *       결정 패킷에서. 종목 가격·환율 수준은 결정 때 값으로 채우지 않습니다 — 지난 종가로 매긴 '미충족'은 지금 확인한 것처럼 보이기 때문(장중 값이 없으면 지금처럼
 *       평가 불가).</li>
 * </ul>
 *
 * <p>조건 줄({@code 3c_carried.conditions[]}·보유 행 {@code checks})마다 {@code valueFrom}을 붙이고, 머리 {@code 1_basis.intradayValues} = 1, 섹션 설명 한
 * 줄({@link #NOTE})과 출처({@code 3c_carried.values})를 더합니다. 끄면 패킷이 이 키가 생기기 전과 바이트까지 같습니다. 응답 스키마는 그대로입니다.
 */
final class IntradayValues {

    static final String US_KEY = "intradayValues";
    static final String KR_KEY = "kr.intradayValues";
    static final boolean DEFAULT = false;

    static final String INTRADAY = "INTRADAY";
    static final String DECISION = "DECISION";

    /** 미국 — 결정 때 값으로 채우는 이름(FRED 일별 하이일드 스프레드 — 장중에 바뀌지 않음). */
    static final List<String> US_DECISION_NAMES = List.of("hyOas");
    /** 한국 — 결정 때 값으로 채우는 이름(시장별 외국인 순매수 확정 기록 — 장중 부분 기록은 조건의 뜻을 바꾸므로 쓰지 않음, 계획 D-5). */
    static final List<String> KR_DECISION_NAMES = List.of("kospiForeignNet", "kospiForeignNet5", "kospiForeignNet20",
            "kosdaqForeignNet", "kosdaqForeignNet5", "kosdaqForeignNet20");
    /** 한국 — 매크로 카드 저장본에서 장중 값으로 쓰는 카드. */
    static final List<String> KR_CARDS = List.of("usdkrw");
    /** 한국 카드 저장본이 조립 시각보다 이보다 오래되면 쓰지 않습니다(카드는 5분마다 — 세 회차). */
    static final Duration KR_CARD_MAX_AGE = Duration.ofMinutes(15);

    /** {@code 3c_carried}의 설명(켠 판). 판단 기준은 적지 않습니다(ADR 0038 결정 7 — 기준은 프레임에). */
    static final String NOTE = "그 세션 결정이 남긴 조건·관심 목록을 코드가 이 장중 패킷의 값으로 다시 매긴 자료다(지시가 아님). valueFrom = 그 조건을 매긴 값의 "
            + "출처 — INTRADAY는 이 패킷을 조립하기 전에 저장된 장중 값, DECISION은 그 세션 결정 패킷의 값(장중에 바뀌지 않는 하루 한 번 자료). DECISION인 "
            + "조건은 이 판단에서 새로 확인된 것이 아니다(결정 때와 같은 상태). 평가 불가 = 두 곳 모두 그 이름의 값이 없음";

    private IntradayValues() {
    }

    /** 그 시장의 스위치 — 판단 이어받기가 켜져 있을 때만 듭니다(키가 없거나 불리언이 아니면 꺼짐 — 배포만으로는 바뀌지 않음). */
    static boolean on(JsonNode settingsBody, boolean korea) {
        if (!Continuity.on(settingsBody, korea)) {
            return false;
        }
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, korea ? KR_KEY : US_KEY);
        return value != null && value.isBoolean() ? value.booleanValue() : DEFAULT;
    }

    /**
     * 한국 매크로 카드 저장본에서 읽은 장중 값({@link #KR_CARDS}) — 쓸 수 없는 카드는 빠집니다.
     *
     * @param values      이름 → 값
     * @param collectedAt 저장본 수집 시각(없으면 null)
     * @param lastTs      이름 → 카드 시각 글자 그대로
     */
    record KrCards(Map<String, Double> values, Instant collectedAt, Map<String, String> lastTs) {

        static final KrCards NONE = new KrCards(Map.of(), null, Map.of());

        KrCards {
            values = Map.copyOf(values);
            lastTs = Map.copyOf(lastTs);
        }

        /**
         * 저장본 → 쓸 수 있는 카드. 저장본이 조립 시각 뒤에 수집됐거나 {@link #KR_CARD_MAX_AGE}보다 오래됐으면 아무것도 쓰지 않습니다. 카드마다 상태 ok·이어받은 값
         * 아님({@code isStale})·카드 시각의 날짜가 {@code session}일 때만.
         */
        static KrCards of(Snapshot snapshot, Instant assembledAt, LocalDate session) {
            if (snapshot == null || snapshot.collectedAt() == null || snapshot.collectedAt().isAfter(assembledAt)
                    || snapshot.collectedAt().isBefore(assembledAt.minus(KR_CARD_MAX_AGE))) {
                return NONE;
            }
            Map<String, Double> values = new LinkedHashMap<>();
            Map<String, String> times = new LinkedHashMap<>();
            for (JsonNode category : Json.array(snapshot.payload(), "categories")) {
                for (JsonNode item : Json.array(category, "items")) {
                    String key = Json.asText(item, "key");
                    if (key == null || !KR_CARDS.contains(key) || values.containsKey(key)) {
                        continue;
                    }
                    Double price = Json.asDouble(item, "price");
                    String lastTs = Json.asText(item, "lastTs");
                    if (price == null || !Double.isFinite(price) || !"ok".equals(Json.asText(item, "status"))
                            || Json.asBoolean(item, "isStale") || !session.equals(KrPacketBuilder.kstDate(lastTs))) {
                        continue;
                    }
                    values.put(key, price);
                    times.put(key, lastTs);
                }
            }
            return new KrCards(values, snapshot.collectedAt(), times);
        }
    }

    /**
     * 조건을 매길 값 표 — 장중 값이 먼저이고, 결정 때 값은 장중 값에 없는 정해 둔 이름만. 이름은 대소문자 무시({@link CarriedConditions#key}).
     *
     * @param source {@code 3c_carried.values}에 싣는 출처 설명
     */
    record Table(Map<String, Double> intraday, Map<String, Double> decision, Map<String, Object> source) {

        Table {
            intraday = new LinkedHashMap<>(intraday);
            decision = new LinkedHashMap<>(decision);
        }

        /** 장중 값 + 장중 값에 없는 결정 때 값. */
        Map<String, Double> merged() {
            Map<String, Double> out = new LinkedHashMap<>(intraday);
            decision.forEach(out::putIfAbsent);
            return out;
        }

        /** 그 이름을 매긴 값의 출처 — 없으면 null(평가 불가). */
        String from(String metric) {
            String key = CarriedConditions.key(metric);
            if (key == null) {
                return null;
            }
            if (CarriedConditions.index(intraday).containsKey(key)) {
                return INTRADAY;
            }
            return CarriedConditions.index(decision).containsKey(key) ? DECISION : null;
        }
    }

    /**
     * 미국 값 표 — 장중 값 = 지금의 값 표(매크로 카드 + 시세), 결정 때 값 = 그 세션 결정 패킷의 {@link #US_DECISION_NAMES}.
     *
     * @param intraday      이 패킷의 값 표(지금 그대로)
     * @param morningPacket 그 세션 결정 패킷(없으면 null)
     * @param macroCards    이 패킷의 {@code 2_macroCards}(수집 시각을 옮겨 적음)
     */
    static Table us(Map<String, Double> intraday, JsonNode morningPacket, Long decisionId, JsonNode macroCards) {
        Map<String, Double> decided = Continuity.usMacro(Json.child(morningPacket, "2_macroCards"), Json.child(morningPacket, "4_regime"));
        Map<String, Object> source = new LinkedHashMap<>();
        Map<String, Object> live = new LinkedHashMap<>();
        live.put("from", "2_macroCards·5_feed");
        live.put("cardsCollectedAtKst", Json.asText(Json.child(macroCards, "cards"), "collectedAtKst"));
        source.put("intraday", live);
        source.put("decision", decisionSource(decisionId, US_DECISION_NAMES));
        return new Table(intraday, only(decided, US_DECISION_NAMES), source);
    }

    /**
     * 한국 값 표 — 장중 값 = 시세 + 쓸 수 있는 카드({@link KrCards}), 결정 때 값 = 밤 결정 패킷 {@code 3_kr_macro}의 {@link #KR_DECISION_NAMES}.
     *
     * @param prices      이 패킷의 시세 마지막 값
     * @param nightPacket 그 세션 밤 결정 패킷(없으면 null)
     */
    static Table kr(Map<String, Double> prices, KrCards cards, JsonNode nightPacket, Long decisionId) {
        Map<String, Double> live = new LinkedHashMap<>(prices);
        cards.values().forEach(live::putIfAbsent);
        Map<String, Double> decided = Continuity.krMacro(Json.child(nightPacket, "3_kr_macro"));
        Map<String, Object> source = new LinkedHashMap<>();
        Map<String, Object> intraday = new LinkedHashMap<>();
        intraday.put("from", "5_feed·매크로 카드 저장본(" + String.join("·", KR_CARDS) + ")");
        intraday.put("cardsCollectedAtKst", cards.collectedAt() == null ? null : Kst.stamp(cards.collectedAt()));
        List<Map<String, Object>> items = new ArrayList<>();
        for (String key : KR_CARDS) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", key);
            item.put("used", cards.values().containsKey(key));
            item.put("lastTs", cards.lastTs().get(key));
            items.add(item);
        }
        intraday.put("cards", items);
        source.put("intraday", intraday);
        source.put("decision", decisionSource(decisionId, KR_DECISION_NAMES));
        return new Table(live, only(decided, KR_DECISION_NAMES), source);
    }

    /**
     * 그 세션 결정 패킷에서 읽은 '결정 때 값'만 — {@link #us}·{@link #kr}가 쓰는 것과 같은 이름·같은 자리. 마감 브리핑이 장중 값 없이 씁니다(QA-1159 — 스위치와
     * 상관없음: 브리핑은 모의 매매의 입력이 아님). 패킷이 없으면 빈 표.
     */
    static Map<String, Double> decided(JsonNode packet, boolean korea) {
        return korea ? kr(Map.of(), KrCards.NONE, packet, null).decision() : us(Map.of(), packet, null, null).decision();
    }

    private static Map<String, Object> decisionSource(Long decisionId, List<String> names) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("decisionId", decisionId);
        out.put("names", names);
        return out;
    }

    private static Map<String, Double> only(Map<String, Double> values, List<String> names) {
        List<String> keys = names.stream().map(name -> name.toLowerCase(Locale.ROOT)).toList();
        Map<String, Double> out = new LinkedHashMap<>();
        values.forEach((name, value) -> {
            if (keys.contains(CarriedConditions.key(name))) {
                out.put(name, value);
            }
        });
        return out;
    }
}
