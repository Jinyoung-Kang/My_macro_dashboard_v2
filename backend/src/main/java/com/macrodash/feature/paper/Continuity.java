package com.macrodash.feature.paper;

import com.macrodash.analytics.CarriedConditions;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.DecisionSummary;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.support.Json;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 판단 이어받기(ADR 0038) — Claude 결정이 스스로 적은 것(보유 종목의 진입 논거·무효화 조건, 다음에 확인할 조건, 관심 목록의 조건, 바라는 노출과
 * 그 계획)을 다음 결정과 그 세션의 장중 판단 패킷에 <b>코드가 그대로 돌려주는</b> 판입니다. 그 전에는 결정마다 처음부터 다시 판단했습니다 — 최근
 * 결정 요약은 300자에서 잘려 반증 조건이 사라졌고, 보유 행에는 가격만 있었고, 미국 장중 판단은 그 세션 결정의 논거를 보지 못했습니다.
 *
 * <p><b>스위치</b>: 미국 {@value #US_KEY}, 한국 {@value #KR_KEY} — 기본 꺼짐. 자유 시점 판({@link ClaudeBookProfile#freeTiming})을 켠 계좌에만
 * 듭니다({@link #on(ClaudeBookProfile, JsonNode)}). 꺼져 있거나 자유 시점 판이 아니면 시스템 프롬프트·응답 스키마·패킷이 이 키가 생기기 전과
 * 바이트까지 같습니다(고정본 시험). 켜면 그 계좌의 다음 결정부터:
 * <ul>
 *   <li>고정 문단에 이어받기 절({@link ClaudePrompts#CONTINUITY_SECTION})이 붙고, 응답 스키마가 세 칸
 *       ({@code desiredEquityExposurePct}·{@code exposurePlan}·{@code conditions})을 더 받습니다.</li>
 *   <li>결정 패킷: 보유 행마다 {@code entry}(그 종목을 산 결정의 논거·무효화 조건 — {@link #entries}), 섹션 {@value #SECTION}(직전 결정의
 *       바라는 노출·계획·조건과 지금 값으로 매긴 상태·관심 목록 — {@link #carried}), {@code 1_basis.continuity}. 판 2부터 보유 행마다
 *       {@code checks}(그 종목에 적어 둔 조건을 코드가 매긴 것 — {@link #holdingChecks})와 그 요약 {@value #HOLDING_CHECKS}.</li>
 *   <li>장중 판단 패킷: 그 세션 결정의 요약·주문 논거(미국 {@value #INTRADAY_DECISION} — 한국은 {@code 3_night}가 이미 실음), 그 결정의 조건을
 *       장중 값으로 다시 매긴 {@value #INTRADAY_CARRIED}, 보유 행의 {@code entry}.</li>
 * </ul>
 *
 * <p>조건은 판단할 계기일 뿐입니다 — 코드는 상태를 매겨 보여 줄 뿐 주문을 내지 않고, 장부·검증기·하드 규칙은 그대로입니다. 조건의 이름은
 * 패킷이 실은 값 표에서만 찾습니다(없으면 '평가 불가' — {@link CarriedConditions}).
 */
final class Continuity {

    private Continuity() {
    }

    static final String US_KEY = "continuity";
    static final String KR_KEY = "kr.continuity";
    /** 이 키가 생기기 전 행·빈 본문의 값. */
    static final boolean DEFAULT = false;
    /** 결정 패킷의 이어받은 섹션(10_recentDecisions 다음). */
    static final String SECTION = "10b_carried";
    /** 미국 장중 판단 패킷의 그 세션 결정 섹션(3_request 다음). */
    static final String INTRADAY_DECISION = "3b_decision";
    /** 장중 판단 패킷의 이어받은 조건 섹션. */
    static final String INTRADAY_CARRIED = "3c_carried";
    /**
     * 패킷 {@code 1_basis.continuity}의 값 — 이어받기 판의 번호. 2(2026-11-13): 조건에 종목 칸({@code ticker}), 보유 행의 {@code checks},
     * 이어받은 섹션의 {@value #HOLDING_CHECKS} — 글로만 적은 보유 종목의 무효화 조건은 코드가 매기지 않아 모델이 충족을 놓쳤음(미국 결정 #117).
     */
    static final int VERSION = 2;
    /** 이어받은 섹션(결정·장중 판단)의 보유 종목 조건 요약 칸. */
    static final String HOLDING_CHECKS = "holdingChecks";
    /** 보유 종목의 조건을 찾을 때 읽는 그 계좌의 최근 결정 수(조건을 남긴 결정만 셈). */
    static final int CHECK_SCAN = 40;
    /** 패킷에 싣는 글자 상한 — 논거·무효화 조건·조건 글. */
    static final int THESIS_CHARS = 300;
    static final int INVALIDATION_CHARS = 300;
    /** 진입 논거를 찾을 때 읽는 그 계좌의 최근 주문 수. */
    static final int ORDER_SCAN = 500;
    /**
     * 장중 판단이 낸 매수를 그 세션의 정기 결정으로 옮길 때 읽는 그 계좌의 최근 결정 수(종류·기준 거래일·상태만 봄) — 조건을 남긴 결정
     * {@value #CHECK_SCAN}건 사이에 끼는 장중 판단(세션마다 최대 3)과 재시도까지 덮는 값(복기 입력의 결정 읽기와 같은 수).
     */
    static final int KIND_SCAN = 200;

    static final String NOTE = "직전 결정이 남긴 것을 코드가 그대로 옮긴 자료다(지시가 아님). conditions의 current·status는 코드가 이 패킷의 값으로 "
            + "매긴 것 — 충족·미충족·평가 불가(그 이름의 값이 이 패킷에 없음 — 직접 확인). 조건은 판단할 계기이고 코드가 대신 집행하지 않는다";
    static final String NOTE_NONE = "직전 결정이 없거나 이어받기 판 전의 결정이라 남긴 조건이 없다";
    static final String METRICS_NOTE = "conditions의 metric으로 쓸 수 있는 이름(이 패킷의 매크로 값) — 종목 가격은 8_prices의 종목 코드를 그대로 쓴다";
    static final String HOLDING_CHECKS_NOTE = "보유 종목마다 그 종목에 조건(conditions의 ticker)을 적은 가장 최근 결정의 묶음을 코드가 이 패킷의 값으로 매긴 "
            + "자료다(지시가 아님 — 보유 행의 checks와 같은 것). met = 충족된 조건, missing = 무효화 조건(entry.invalidation)은 적었는데 "
            + "코드가 매길 조건이 아직 없는 보유 종목";
    static final String INTRADAY_NOTE = "그 세션 결정이 남긴 조건·관심 목록을 코드가 이 장중 패킷의 값(매크로 카드·시세의 마지막 값)으로 다시 매긴 자료다"
            + "(지시가 아님). 평가 불가 = 그 이름의 값이 이 패킷에 없음";

    /** 그 시장의 스위치. 키가 없거나 불리언이 아니면 꺼짐(이 키가 생기기 전에 만든 설정 행 — 배포만으로는 바뀌지 않음). */
    static boolean on(JsonNode settingsBody, boolean korea) {
        JsonNode value = settingsBody == null ? null : PaperSettingsService.valueAt(settingsBody, korea ? KR_KEY : US_KEY);
        return value != null && value.isBoolean() ? value.booleanValue() : DEFAULT;
    }

    /** 그 프로필의 결정이 이어받기 판인가 — 자유 시점 판이고 그 시장의 스위치가 켜짐. */
    static boolean on(ClaudeBookProfile profile, JsonNode settingsBody) {
        return profile != null && profile.freeTiming() && on(settingsBody, korea(profile));
    }

    static boolean korea(ClaudeBookProfile profile) {
        return profile.market() == KrPaperMarket.INSTANCE;
    }

    // ------------------------------------------------------------------ 보유 종목의 진입 논거
    /** 그 종목을 산 결정의 논거·무효화 조건. */
    record Entry(Long decisionId, String asOf, String thesis, String invalidation) {
        Map<String, Object> toMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("decisionId", decisionId);
            out.put("asOf", asOf);
            out.put("thesis", thesis);
            out.put("invalidation", invalidation);
            return out;
        }
    }

    /**
     * 보유 종목마다 그 종목을 가장 최근에 산 Claude 주문(체결된 매수, 출처 CLAUDE)의 논거·무효화 조건. 논거가 없는 주문(스탑·규칙)은 건너뛰고,
     * 찾지 못한 종목은 표에 없습니다(패킷에서는 {@code entry: null}).
     */
    static Map<String, Entry> entries(PaperStore store, String book, Collection<String> tickers) {
        Map<String, Entry> out = new LinkedHashMap<>();
        if (tickers == null || tickers.isEmpty()) {
            return out;
        }
        for (Order o : store.recentOrders(book, ORDER_SCAN)) {   // 최근 순
            if (!tickers.contains(o.ticker()) || out.containsKey(o.ticker()) || !PaperBooks.BUY.equals(o.side())
                    || !PaperBooks.ORDER_FILLED.equals(o.status()) || !PacketBuilder.SOURCE_CLAUDE.equals(o.source())) {
                continue;
            }
            String thesis = Json.asText(o.reason(), "thesis");
            String invalidation = Json.asText(o.reason(), "invalidation");
            if (thesis == null && invalidation == null) {
                continue;
            }
            out.put(o.ticker(), new Entry(o.decisionId(), o.asOfTradingDate() == null ? null : o.asOfTradingDate().toString(),
                    clip(thesis, THESIS_CHARS), clip(invalidation, INVALIDATION_CHARS)));
        }
        return out;
    }

    /** 보유 행마다 {@code entry}를 붙입니다(찾지 못한 종목은 null). {@code positions}는 {@code ticker} 칸이 있는 행 목록입니다. */
    @SuppressWarnings("unchecked")
    static void attachEntries(Object positions, Map<String, Entry> entries) {
        if (!(positions instanceof List<?> rows)) {
            return;
        }
        for (Object row : rows) {
            if (row instanceof Map<?, ?> map) {
                Entry entry = entries.get(String.valueOf(map.get("ticker")));
                ((Map<String, Object>) map).put("entry", entry == null ? null : entry.toMap());
            }
        }
    }

    /**
     * 장중 판단 패킷에 더할 것 — 보유 종목의 진입 논거({@link #entries})와 그 세션 결정 뒤의 사건 뉴스 섹션(뉴스 설정이 꺼졌거나 읽지 못했으면
     * null). 이 값이 있으면(null이 아니면) 그 장중 판단은 이어받기 판입니다.
     */
    record Intraday(Map<String, Entry> entries, Map<String, Object> events, Map<String, HoldingChecks> checks, boolean values,
                    IntradayValues.KrCards cards) {
        /**
         * @param values 장중 값 채우기(ADR 0056 — {@link IntradayValues})를 켠 판인가. 끄면 이 기능 전의 패킷 그대로
         * @param cards  한국 매크로 카드 저장본에서 읽은 장중 값(미국·끈 판은 {@link IntradayValues.KrCards#NONE})
         */
        Intraday {
            cards = cards == null ? IntradayValues.KrCards.NONE : cards;
        }

        Intraday(Map<String, Entry> entries, Map<String, Object> events, Map<String, HoldingChecks> checks) {
            this(entries, events, checks, false, IntradayValues.KrCards.NONE);
        }

        /** 보유 종목의 조건 없이(시험·조건을 남긴 결정이 없는 계좌). */
        Intraday(Map<String, Entry> entries, Map<String, Object> events) {
            this(entries, events, Map.of());
        }

        /** 장중 값 채우기를 켠 판으로(한국은 카드 값과 함께). */
        Intraday withValues(IntradayValues.KrCards krCards) {
            return new Intraday(entries, events, checks, true, krCards);
        }
    }

    // ------------------------------------------------------------------ 보유 종목의 조건(판 2)
    /** 그 종목에 조건을 적은 가장 최근 결정과 그 조건 묶음. */
    record HoldingChecks(long decisionId, String asOf, List<CarriedConditions.Condition> conditions) {
    }

    /**
     * 보유 종목마다 코드가 매길 조건 — 그 종목 코드를 {@code ticker}로 적은 조건이 있는 <b>가장 최근 결정</b>의 묶음입니다(그 결정이 그 종목에 적은
     * 것 전부 — 조건을 바꾸려면 모델이 그 종목의 조건을 다시 적음). 직전 결정만 보면 모델이 한 번 빠뜨린 조건이 사라지므로, 보유하는 동안은 코드가
     * 계속 매깁니다. <b>지금 포지션을 연 결정</b>({@link #openingDecisions} — 그 포지션의 첫 매수의 결정)보다 앞선 결정은 보지 않습니다(팔았다가
     * 다시 산 종목에 옛 조건이 붙지 않게). 경계가 '가장 최근 매수의 결정'({@link Entry#decisionId})이던 때에는 조건을 다시 적지 않은 추가 매수나
     * 장중 판단이 교체한 매수 하나로 포지션을 연 결정의 조건이 버려졌습니다(QA-1017). 조건이 없는 종목은 표에 없습니다.
     *
     * @param entries  보유 종목의 진입 논거({@link #entries}) — 주문 기록에서 포지션을 연 결정을 찾지 못한 종목의 경계로만 씀
     * @param eligible 볼 결정(결정 패킷은 '기준일 앞의 결정', 장중 판단은 전부 — 직전 결정과 같은 거름)
     */
    static Map<String, HoldingChecks> holdingChecks(PaperStore store, String book, Collection<String> tickers,
                                                    Map<String, Entry> entries,
                                                    java.util.function.Predicate<PaperStore.DecisionConditions> eligible) {
        Map<String, HoldingChecks> out = new LinkedHashMap<>();
        if (tickers == null || tickers.isEmpty()) {
            return out;
        }
        Map<String, Long> opening = openingDecisions(store, book, tickers);
        java.util.Set<String> open = new java.util.LinkedHashSet<>(tickers);
        for (PaperStore.DecisionConditions d : store.decisionConditions(book, CHECK_SCAN)) {   // 최근 순
            if (open.isEmpty()) {
                break;
            }
            if (!eligible.test(d)) {
                continue;
            }
            List<CarriedConditions.Condition> all = conditionList(d.conditions());
            for (java.util.Iterator<String> it = open.iterator(); it.hasNext(); ) {
                String ticker = it.next();
                Long boundary = opening.get(ticker);
                if (boundary == null) {
                    Entry entry = entries == null ? null : entries.get(ticker);
                    boundary = entry == null ? null : entry.decisionId();
                }
                if (boundary != null && d.id() < boundary) {
                    it.remove();   // 지금 포지션을 연 결정보다 앞 — 더 보지 않음
                    continue;
                }
                List<CarriedConditions.Condition> mine = all.stream()
                        .filter(c -> c.ticker() != null && c.ticker().strip().equalsIgnoreCase(ticker)).toList();
                if (!mine.isEmpty()) {
                    out.put(ticker, new HoldingChecks(d.id(), d.asOfTradingDate() == null ? null : d.asOfTradingDate().toString(), mine));
                    it.remove();
                }
            }
        }
        return out;
    }

    /**
     * 보유 종목마다 <b>지금 포지션을 연 결정</b>의 번호(QA-1017) — {@link #holdingChecks}가 조건을 찾을 때의 경계입니다. 그 계좌의 최근 주문을 최근
     * 순으로 훑으며 그 종목의 체결된 Claude 매수의 결정 번호를 따라 내려가다, 그 종목의 체결된 매도 가운데 보유를 남겼다고 주문 기록만으로 말할 수
     * 없는 것({@link #keepsPosition} — 전량 매도와, 전량인지 알 수 없는 수량 매도)을 만나면 멈추고, 그때까지 본 가장 이른 번호를 돌려줍니다.
     * 장중 판단(자유 시점 판의 INTRADAY_*·계좌2의 장중 확인 — 조건을 적지 않는 응답)이 낸 매수는 그 판단이 속한 세션의 정기 결정 번호로 옮깁니다
     * ({@link #sessionDecision}). 진입 논거({@link #entries})는 이 경계와 상관없이 가장 최근 매수의 것 그대로입니다.
     *
     * <p>체결된 Claude 매수를 찾지 못한 종목(읽는 주문 {@value #ORDER_SCAN}건 밖, 매수보다 뒤에 그런 매도가 있는 종목)은 표에 없습니다 — 부르는
     * 쪽이 예전 경계(진입 논거의 결정)를 씁니다.
     */
    static Map<String, Long> openingDecisions(PaperStore store, String book, Collection<String> tickers) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (tickers == null || tickers.isEmpty()) {
            return out;
        }
        java.util.Set<String> open = new java.util.LinkedHashSet<>(tickers);
        List<DecisionSummary> recent = null;   // 체결된 Claude 매수를 만났을 때만 읽음
        for (Order o : store.recentOrders(book, ORDER_SCAN)) {   // 최근 순
            if (open.isEmpty()) {
                break;
            }
            if (!open.contains(o.ticker()) || !PaperBooks.ORDER_FILLED.equals(o.status())) {
                continue;
            }
            if (PaperBooks.SELL.equals(o.side())) {
                if (!keepsPosition(o)) {
                    open.remove(o.ticker());   // 그 앞의 매수는 옛 포지션의 것(또는 그런지 알 수 없음) — 더 거슬러 가지 않음
                }
                continue;
            }
            if (!PaperBooks.BUY.equals(o.side()) || !PacketBuilder.SOURCE_CLAUDE.equals(o.source()) || o.decisionId() == null) {
                continue;
            }
            if (recent == null) {
                recent = store.decisions(book, KIND_SCAN);
            }
            out.merge(o.ticker(), sessionDecision(recent, book, o.decisionId()), Math::min);
        }
        return out;
    }

    /**
     * 체결된 매도가 보유를 남겼다고 주문 기록만으로 말할 수 있는가 — 수량 없이 1 미만의 비율로 낸 매도뿐입니다. 비율이 없거나 1 이상이면 전량이고
     * (장부 규칙 {@code PaperLedger.sellQty}), 수량으로 낸 매도(즉시 스탑 등)는 그때 보유를 몰라 전량인지 알 수 없습니다 — 모르면 옛 포지션의 조건을
     * 붙이지 않는 쪽으로 봅니다(복기 입력의 전량 매도 판정과 같은 구분).
     */
    private static boolean keepsPosition(Order sell) {
        return sell.qty() == null && sell.sellFraction() != null && sell.sellFraction() > 0 && sell.sellFraction() < 1.0;
    }

    /**
     * 그 결정이 장중 판단이면 그 판단이 속한 세션의 정기 결정 번호, 아니면 그 번호 그대로. 세션의 정기 결정은 복기 입력이 장중 판단을 붙이는 결정과
     * 같은 규칙으로 찾습니다({@code ReviewService} — 같은 기준 거래일에 판단을 낸(OK·NO_TRADE) 결정 가운데 가장 늦은 것). 그 판단보다 뒤에 난 결정은
     * 보지 않고, 찾지 못하면(읽은 결정 밖·그런 결정 없음) 그 번호 그대로입니다.
     *
     * @param recent 그 계좌의 최근 결정({@link PaperStore#decisions})
     */
    private static long sessionDecision(List<DecisionSummary> recent, String book, long decisionId) {
        DecisionSummary own = null;
        for (DecisionSummary s : recent) {
            if (s.id() == decisionId) {
                own = s;
                break;
            }
        }
        if (own == null || PacketBuilder.priorDecisionKind(book, own.kind())) {
            return decisionId;
        }
        long session = decisionId;
        boolean found = false;
        for (DecisionSummary s : recent) {
            boolean judged = ClaudeBookService.STATUS_OK.equals(s.status()) || ClaudeBookService.STATUS_NO_TRADE.equals(s.status());
            if (judged && s.id() < decisionId && PacketBuilder.priorDecisionKind(book, s.kind())
                    && java.util.Objects.equals(s.asOfTradingDate(), own.asOfTradingDate()) && (!found || s.id() > session)) {
                session = s.id();
                found = true;
            }
        }
        return session;
    }

    /**
     * 보유 행마다 {@code checks}(그 종목의 조건을 이 패킷의 값으로 매긴 것 — 없으면 null)를 붙이고, 이어받은 섹션에 실을 요약
     * ({@value #HOLDING_CHECKS} — 충족된 조건 {@code met}과 조건이 없는 보유 종목 {@code missing})을 돌려줍니다. {@code missing}에는 진입 때 무효화
     * 조건을 적은 종목만 넣습니다(행의 {@code entry.invalidation} — 옮겨 적을 것이 없는 현금성 보유 등을 매번 재촉하지 않게). 그래서
     * {@link #attachEntries} 뒤에 부릅니다.
     *
     * @param positions {@code ticker} 칸이 있는 보유 행 목록
     * @param metrics   이 패킷의 값 표(이름 → 값)
     */
    static Map<String, Object> attachChecks(Object positions, Map<String, HoldingChecks> checks, Map<String, Double> metrics) {
        return attachChecks(positions, checks, metrics, null);
    }

    /**
     * {@link #attachChecks(Object, Map, Map)}에 값 출처(ADR 0056 — 켠 판)를 더한 것 — {@code table}이 있으면 조건 줄과 {@code met} 줄마다
     * {@code valueFrom}이 붙고, 값은 그 표({@link IntradayValues.Table#merged})로 매깁니다. null이면 예전 그대로.
     */
    @SuppressWarnings("unchecked")
    static Map<String, Object> attachChecks(Object positions, Map<String, HoldingChecks> checks, Map<String, Double> metrics,
                                            IntradayValues.Table table) {
        List<Map<String, Object>> met = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        if (positions instanceof List<?> rows) {
            for (Object row : rows) {
                if (!(row instanceof Map<?, ?> map) || map.get("ticker") == null) {
                    continue;
                }
                String ticker = String.valueOf(map.get("ticker"));
                HoldingChecks mine = checks == null ? null : checks.get(ticker);
                if (mine == null) {
                    ((Map<String, Object>) map).put("checks", null);
                    if (map.get("entry") instanceof Map<?, ?> entry && entry.get("invalidation") != null) {
                        missing.add(ticker);
                    }
                    continue;
                }
                List<Map<String, Object>> evaluated = evaluated(mine.conditions(), metrics, table);
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("fromDecision", mine.decisionId());
                view.put("asOf", mine.asOf());
                view.put("conditions", evaluated);
                ((Map<String, Object>) map).put("checks", view);
                for (Map<String, Object> e : evaluated) {
                    if (CarriedConditions.MET.equals(e.get("status"))) {
                        Map<String, Object> hit = new LinkedHashMap<>();
                        hit.put("ticker", ticker);
                        hit.put("metric", e.get("metric"));
                        hit.put("op", e.get("op"));
                        hit.put("level", e.get("level"));
                        hit.put("current", e.get("current"));
                        if (table != null) {
                            hit.put("valueFrom", e.get("valueFrom"));
                        }
                        hit.put("then", e.get("then"));
                        hit.put("fromDecision", mine.decisionId());
                        met.add(hit);
                    }
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("note", HOLDING_CHECKS_NOTE);
        out.put("met", met);
        out.put("missing", missing);
        return out;
    }

    /** 장중 판단 패킷의 사건 뉴스 섹션(그 세션 결정 뒤부터 조립 시각까지 — 결정 패킷의 11b_events와 같은 모양). */
    static final String INTRADAY_EVENTS = "3d_events";
    static final String PREV_CLOSE_NOTE = "그 세션 결정 패킷의 8_prices 종가(전 거래일 종가) — 장중 값의 전일 대비를 셀 때 쓴다. 그 패킷에 없던 종목은 없음";

    /**
     * 장중 패킷의 그 종목들의 전 거래일 종가 — 그 세션 결정이 본 패킷의 {@code 8_prices}에서(없는 종목은 뺌).
     *
     * @param tickerColumn 그 시장 가격 섹션의 종목 열(미국 {@code ticker}·한국 {@code code})
     */
    static Map<String, Object> prevCloses(JsonNode decisionPacket, String tickerColumn, Collection<String> tickers) {
        Map<String, Double> closes = table(Json.child(decisionPacket, PacketBuilder.PRICES), tickerColumn, "close");
        Map<String, Object> values = new LinkedHashMap<>();
        for (String ticker : tickers) {
            if (closes.containsKey(ticker)) {
                values.putIfAbsent(ticker, closes.get(ticker));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("note", PREV_CLOSE_NOTE);
        out.put("values", values);
        return out;
    }

    /**
     * 한국 종목 코드 → 이름(뉴스 제목 대조용) — 밤 결정 패킷의 {@code 8_prices}에서(이름이 없는 줄 — ETF 등 — 은 뺌).
     */
    static Map<String, List<String>> krNames(JsonNode nightPacket, Collection<String> codes) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        JsonNode section = Json.child(nightPacket, PacketBuilder.PRICES);
        List<JsonNode> columns = Json.array(section, "columns");
        int codeAt = -1;
        int nameAt = -1;
        for (int i = 0; i < columns.size(); i++) {
            String name = columns.get(i).isString() ? columns.get(i).asString() : null;
            if ("code".equals(name)) {
                codeAt = i;
            } else if ("name".equals(name)) {
                nameAt = i;
            }
        }
        if (codeAt < 0 || nameAt < 0) {
            return out;
        }
        for (JsonNode row : Json.array(section, "rows")) {
            JsonNode code = row.isArray() ? row.get(codeAt) : null;
            JsonNode name = row.isArray() ? row.get(nameAt) : null;
            if (code != null && code.isString() && name != null && name.isString() && !name.asString().isBlank()
                    && codes.contains(code.asString())) {
                out.putIfAbsent(code.asString(), List.of(name.asString()));
            }
        }
        return out;
    }

    /** 보유 행 목록의 종목 코드({@code ticker} 칸). */
    static List<String> tickers(Object positions) {
        List<String> out = new ArrayList<>();
        if (positions instanceof List<?> rows) {
            for (Object row : rows) {
                if (row instanceof Map<?, ?> map && map.get("ticker") != null) {
                    out.add(String.valueOf(map.get("ticker")));
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 직전 결정이 남긴 것
    /**
     * 모델 판단이 남은 가장 최근 결정 — 검증된 응답에만 있는 {@code schemaVersion}으로 가립니다({@link PacketBuilder}의 직전 watchlist와 같은 규칙:
     * 형식 오류·호출 실패·건너뜀은 건너뜀).
     *
     * @param prior 앞선 결정(최근 순)
     */
    static Decision latestJudged(PaperStore store, List<DecisionSummary> prior) {
        for (DecisionSummary summary : prior) {
            Decision d = store.decision(summary.id()).orElse(null);
            JsonNode response = d == null ? null : d.response();
            if (response != null && response.isObject() && response.has("schemaVersion")) {
                return d;
            }
        }
        return null;
    }

    /** 결정 응답의 조건 목록(적힌 순서). 모양이 다른 항목은 평가에서 '평가 불가'가 됩니다. */
    static List<CarriedConditions.Condition> conditions(JsonNode response) {
        return conditionList(response == null ? null : response.get("conditions"));
    }

    /** 조건 배열({@code response.conditions} 그대로)을 조건 목록으로 — 배열이 아니면 빈 목록. {@code ticker}가 없는 옛 판의 조건은 종목 없음. */
    static List<CarriedConditions.Condition> conditionList(JsonNode array) {
        List<CarriedConditions.Condition> out = new ArrayList<>();
        if (array != null && array.isArray()) {
            for (JsonNode item : array) {
                String ticker = Json.asText(item, "ticker");
                out.add(new CarriedConditions.Condition(Json.asText(item, "metric"), Json.asText(item, "op"),
                        Json.asDouble(item, "level"), Json.asText(item, "then"), ticker == null || ticker.isBlank() ? null : ticker.strip()));
            }
        }
        return out;
    }

    /**
     * 결정 패킷의 {@value #SECTION} — 직전 결정의 바라는 노출·계획·조건(지금 값으로 매긴 상태)·관심 목록과, 조건에 쓸 수 있는 이름.
     *
     * @param prior   모델 판단이 남은 가장 최근 결정({@link #latestJudged}) — 없으면 null
     * @param metrics 이 패킷의 값 표(이름 → 값 — 매크로 값과 종목 가격)
     * @param names   그 가운데 조건의 이름으로 보일 매크로 이름(종목 코드는 빼고)
     */
    static Map<String, Object> carried(Decision prior, Map<String, Double> metrics, List<String> names) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode response = prior == null ? null : prior.response();
        boolean left = response != null && (response.has("conditions") || response.has("desiredEquityExposurePct"));
        out.put("note", left ? NOTE : NOTE_NONE);
        if (prior == null) {
            out.put("fromDecision", null);
        } else {
            Map<String, Object> from = new LinkedHashMap<>();
            from.put("id", prior.id());
            from.put("tradingDate", prior.asOfTradingDate() == null ? null : prior.asOfTradingDate().toString());
            from.put("kind", prior.kind());
            out.put("fromDecision", from);
        }
        out.put("desiredEquityExposurePct", Json.asDouble(response, "desiredEquityExposurePct"));
        out.put("targetEquityExposurePct", Json.asDouble(response, "targetEquityExposurePct"));
        out.put("exposurePlan", Json.asText(response, "exposurePlan"));
        out.put("conditions", evaluated(conditions(response), metrics));
        out.put("watchlist", watchlist(response));
        Map<String, Object> vocabulary = new LinkedHashMap<>();
        vocabulary.put("names", names);
        vocabulary.put("note", METRICS_NOTE);
        out.put("metrics", vocabulary);
        return out;
    }

    /** 장중 판단 패킷의 {@value #INTRADAY_CARRIED} — 그 세션 결정의 조건을 장중 값으로 다시 매긴 것과 관심 목록. */
    static Map<String, Object> intradayCarried(Decision source, Map<String, Double> metrics) {
        return intradayCarried(source, metrics, null);
    }

    /**
     * {@link #intradayCarried(Decision, Map)}에 장중 값 채우기(ADR 0056 — 켠 판)를 더한 것 — {@code table}이 있으면 설명이 {@link IntradayValues#NOTE}로
     * 바뀌고, 조건 줄마다 {@code valueFrom}, 관심 목록 뒤에 값의 출처({@code values})가 붙습니다. null이면 예전 그대로.
     */
    static Map<String, Object> intradayCarried(Decision source, Map<String, Double> metrics, IntradayValues.Table table) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode response = source == null ? null : source.response();
        out.put("note", table == null ? INTRADAY_NOTE : IntradayValues.NOTE);
        out.put("desiredEquityExposurePct", Json.asDouble(response, "desiredEquityExposurePct"));
        out.put("exposurePlan", Json.asText(response, "exposurePlan"));
        out.put("conditions", evaluated(conditions(response), metrics, table));
        out.put("watchlist", watchlist(response));
        if (table != null) {
            out.put("values", table.source());
        }
        return out;
    }

    /** 미국 장중 판단 패킷의 {@value #INTRADAY_DECISION} — 그 세션 결정의 요약·자세·노출·주문 논거(한국 {@code 3_night}와 같은 모양). */
    static Map<String, Object> intradayDecision(Decision source) {
        Map<String, Object> out = new LinkedHashMap<>();
        JsonNode response = source == null ? null : source.response();
        out.put("decisionId", source == null ? null : source.id());
        out.put("summary", Json.asText(response, "summary"));
        out.put("stance", Json.asText(response, "stance"));
        out.put("targetEquityExposurePct", Json.asDouble(response, "targetEquityExposurePct"));
        out.put("noTradeReason", Json.asText(response, "noTradeReason"));
        List<Map<String, Object>> orders = new ArrayList<>();
        for (JsonNode o : Json.array(response, "orders")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ticker", Json.asText(o, "ticker"));
            row.put("side", Json.asText(o, "side"));
            row.put("timing", Json.asText(o, "timing"));
            row.put("targetWeightPct", Json.asDouble(o, "targetWeightPct"));
            row.put("sellFraction", Json.asDouble(o, "sellFraction"));
            row.put("executionNote", Json.asText(o, "executionNote"));
            row.put("thesis", Json.asText(o, "thesis"));
            row.put("invalidation", Json.asText(o, "invalidation"));
            orders.add(row);
        }
        out.put("orders", orders);
        return out;
    }

    private static List<Map<String, Object>> evaluated(List<CarriedConditions.Condition> conditions, Map<String, Double> metrics) {
        return evaluated(conditions, metrics, null);
    }

    /** 조건 줄 — {@code table}이 있으면(장중 값 채우기 켠 판) 그 표로 매기고 {@code current} 뒤에 {@code valueFrom}을 붙입니다(평가 불가면 null). */
    private static List<Map<String, Object>> evaluated(List<CarriedConditions.Condition> conditions, Map<String, Double> metrics,
                                                       IntradayValues.Table table) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Double> values = table == null ? metrics : table.merged();
        for (CarriedConditions.Evaluated e : CarriedConditions.evaluate(conditions, CarriedConditions.index(values))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("metric", e.condition().metric());
            row.put("op", e.condition().op());
            row.put("level", e.condition().level());
            row.put("then", e.condition().then());
            row.put("ticker", e.condition().ticker());
            row.put("current", e.current());
            if (table != null) {
                row.put("valueFrom", e.current() == null ? null : table.from(e.condition().metric()));
            }
            row.put("status", e.status());
            if (e.reason() != null) {
                row.put("reason", e.reason());
            }
            out.add(row);
        }
        return out;
    }

    private static List<Map<String, Object>> watchlist(JsonNode response) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonNode item : Json.array(response, "watchlist")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ticker", Json.asText(item, "ticker"));
            row.put("condition", Json.asText(item, "condition"));
            out.add(row);
        }
        return out;
    }

    // ------------------------------------------------------------------ 값 표(조건의 이름 → 지금 값)
    /**
     * 미국 패킷의 매크로 값 — 매크로 카드({@code 2_macroCards.cards.items}의 {@code key} → {@code price})와 국면의 하이일드 스프레드
     * ({@code 4_regime.inputs.hyOas.value} → {@code hyOas}, 장중 패킷에는 없음). 넣은 순서가 {@code metrics.names}의 순서입니다.
     */
    static Map<String, Double> usMacro(JsonNode macroCards, JsonNode regime) {
        Map<String, Double> out = new LinkedHashMap<>();
        JsonNode cards = Json.child(macroCards, "cards");
        // 결정·장중 패킷의 카드는 {items:[{key, price}]} 꼴입니다. 목록 꼴({key, value})도 읽습니다(옛 장중 확인 고정본의 모양).
        List<JsonNode> items = cards != null && cards.isArray() ? Json.array(macroCards, "cards") : Json.array(cards, "items");
        for (JsonNode card : items) {
            String key = Json.asText(card, "key");
            Double value = Json.asDouble(card, "price");
            if (value == null) {
                value = Json.asDouble(card, "value");
            }
            if (key != null && value != null) {
                out.putIfAbsent(key, value);
            }
        }
        Double hyOas = Json.asDouble(Json.child(Json.child(regime, "inputs"), "hyOas"), "value");
        if (hyOas != null) {
            out.putIfAbsent("hyOas", hyOas);
        }
        return out;
    }

    /**
     * 한국 패킷의 매크로 값 — 환율({@code 3_kr_macro.fx.items}의 {@code key} → {@code close})과 시장별 외국인 순매수
     * ({@code investorFlows.rows} — {@code kospiForeignNet}·{@code kospiForeignNet5}·{@code kospiForeignNet20}, 코스닥도 같은 꼴, 억 원).
     */
    static Map<String, Double> krMacro(JsonNode krMacro) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (JsonNode fx : Json.array(Json.child(krMacro, "fx"), "items")) {
            String key = Json.asText(fx, "key");
            Double close = Json.asDouble(fx, "close");
            if (key != null && close != null) {
                out.putIfAbsent(key, close);
            }
        }
        for (JsonNode row : Json.array(Json.child(krMacro, "investorFlows"), "rows")) {
            String market = Json.asText(row, "market");
            if (market == null) {
                continue;
            }
            String prefix = market.toLowerCase(java.util.Locale.ROOT) + "ForeignNet";
            JsonNode foreigner = Json.child(row, "foreigner");
            put(out, prefix, Json.asDouble(foreigner, "sessionNet"));
            put(out, prefix + "5", Json.asDouble(foreigner, "net5"));
            put(out, prefix + "20", Json.asDouble(foreigner, "net20"));
        }
        return out;
    }

    /**
     * 가격 섹션(열 이름 + 행 목록 — {@code 8_prices}·미국 장중 시간별 피드)의 종목 → 값.
     *
     * @param tickerColumn 종목 열 이름(미국 {@code ticker}·한국 {@code code})
     * @param valueColumn  값 열 이름({@code close})
     */
    static Map<String, Double> table(JsonNode section, String tickerColumn, String valueColumn) {
        Map<String, Double> out = new LinkedHashMap<>();
        List<JsonNode> columns = Json.array(section, "columns");
        int tickerAt = -1;
        int valueAt = -1;
        for (int i = 0; i < columns.size(); i++) {
            String name = columns.get(i).isString() ? columns.get(i).asString() : null;
            if (tickerColumn.equals(name)) {
                tickerAt = i;
            } else if (valueColumn.equals(name)) {
                valueAt = i;
            }
        }
        if (tickerAt < 0 || valueAt < 0) {
            return out;
        }
        for (JsonNode row : Json.array(section, "rows")) {
            JsonNode ticker = row.isArray() ? row.get(tickerAt) : null;
            JsonNode value = row.isArray() ? row.get(valueAt) : null;
            if (ticker != null && ticker.isString() && value != null && value.isNumber()) {
                out.putIfAbsent(ticker.asString(), value.asDouble());
            }
        }
        return out;
    }

    /**
     * 장중 감시 피드({@code 5_feed.tickers})의 종목 → 마지막 값 — 미국 1분봉 피드는 {@code last}, 한국은 {@code lastBar.c}.
     */
    static Map<String, Double> feedLast(JsonNode feed) {
        Map<String, Double> out = new LinkedHashMap<>();
        JsonNode tickers = Json.child(feed, "tickers");
        if (tickers == null || !tickers.isObject()) {
            return out;
        }
        for (Map.Entry<String, JsonNode> entry : tickers.properties()) {
            Double last = Json.asDouble(entry.getValue(), "last");
            if (last == null) {
                last = Json.asDouble(Json.child(entry.getValue(), "lastBar"), "c");
            }
            put(out, entry.getKey(), last);
        }
        return out;
    }

    private static void put(Map<String, Double> out, String name, Double value) {
        if (value != null) {
            out.putIfAbsent(name, value);
        }
    }

    /** 글자 상한으로 자름(끝 '…' 포함, 서로게이트 쌍을 가르지 않음 — 복기 입력과 같은 규칙). */
    static String clip(String text, int max) {
        return com.macrodash.analytics.ReviewFacts.clip(text, max);
    }
}
