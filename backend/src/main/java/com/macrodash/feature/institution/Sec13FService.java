package com.macrodash.feature.institution;

import com.macrodash.analytics.Holding;
import com.macrodash.analytics.HoldingsDiff;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import com.macrodash.support.HoldingsJson;
import com.macrodash.support.Json;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 기관 13F 포트폴리오 · 13F Money 교집합.
 *
 * <p>SEC 13F는 분기 공시이고 <b>45일 지연</b>입니다. 지금 시장 포지션이 아니라
 * 지난 분기말 스냅샷이라는 점을 화면이 계속 상기시켜야 합니다.
 *
 * <p>분기 대비 액션(신규 매수 / 전량 매도 / 비중 확대·축소 / 유지) 분류와 여러
 * 기관의 교집합 집계를 여기서 계산합니다. 구버전은 화면 코드가 계산해서,
 * 같은 값을 AI 리포트가 다르게 말할 여지가 있었습니다.
 */
@Service
public class Sec13FService {

    private final StoreReader store;
    private final InstitutionCatalog catalog;
    /** 교집합·공통 신규 매수가 기관 이력을 읽는 길(기본 12곳은 그대로, 즐겨찾기는 수집 없이 — ADR 0048 단계 3). */
    private final InstitutionHistory history;

    /** 즐겨찾기를 보지 않는 서비스(기본 12곳만) — 시험·즐겨찾기를 모르는 호출용. */
    public Sec13FService(StoreReader store) {
        this(store, InstitutionCatalog.defaultsOnly());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public Sec13FService(StoreReader store, InstitutionCatalog catalog) {
        this.store = store;
        this.catalog = catalog;
        this.history = new InstitutionHistory(store, catalog);
    }

    /**
     * 교집합·공통 신규 매수가 읽는 입력의 판({@link InstitutionHistory#inputVersion}) — 컨트롤러가 응답 캐시의 입력 규칙에 넘깁니다(QA-1040).
     * 고른 기관이 일부여도 13F 계열 전체의 판을 씁니다(넉넉한 쪽). 포트폴리오({@link #portfolio})는 응답에 {@code ageSeconds}가 있고 13F 메뉴 밖
     * 기관의 저장본도 읽어 이 판을 쓰지 않습니다.
     */
    public String inputVersion() {
        return history.inputVersion();
    }

    /** 13F 메뉴 밖 기관의 CIK 모양(SEC CIK 10자리). */
    private static final java.util.regex.Pattern CIK_FORMAT = java.util.regex.Pattern.compile("\\d{10}");

    /**
     * 기관 1곳의 분기 이력 + 최신 분기 QoQ 분석.
     *
     * <p>13F 메뉴 기관은 그 저장본(q8)을 읽습니다(없거나 오래면 수집을 부름 — 지금까지와 같음). 13F 메뉴 밖 기관은 모의 매매 트랙레코드 후보 기관의
     * 저장본(q30 — 신호 기관 팝업, 2026-11-22 사용자 결정)이 있을 때만 그것을 <b>수집을 부르지 않고</b> 읽습니다(StoreReader.quietly). 13F 즐겨찾기(ADR 0048)는
     * q30이 있으면 그것, 없으면 q8을 역시 수집 없이 읽습니다(더하기 때 단건 수집을 기다리고 정기 sec_13f가 이어 모음 — 여기서 태스크 전체를 기다리지 않게).
     * 즐겨찾기인데 저장본이 없으면 '아직 모으지 못함'(available=false). 그 밖의 CIK에 저장본이 없거나 CIK 모양이 아니면 지금처럼 400입니다 — 모르는 CIK로
     * 13F 수집을 기다리지 않게(Institutions.requireKnownCik).
     */
    public Map<String, Object> portfolio(String cik, int quarters, int topN) {
        boolean tracked = Institutions.isKnownCik(cik);
        if (!tracked && (cik == null || !CIK_FORMAT.matcher(cik).matches())) {
            Institutions.requireKnownCik(cik);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cik", cik);
        out.put("quartersRequested", quarters);

        // quarters는 URL 파라미터입니다. 0·음수·9999 같은 값이 그대로 들어오면
        //   - 0 이하: subList(0, 0)이 빈 목록이 되어 뒤의 get(0)에서 500
        //   - 저장 한도 초과: 존재하지 않는 데이터셋 이름(q999)을 찾아 "없음" 응답
        // 이 됩니다. 우리가 보관하는 범위로 먼저 접어 둡니다.
        int wanted = Math.min(Math.max(1, quarters), Datasets.MAX_TRACKED_QUARTERS);
        out.put("quartersUsed", wanted);

        Optional<com.macrodash.store.Sec13FFavoriteStore.Favorite> favorite = tracked ? Optional.empty() : catalog.favorite(cik);
        Optional<Snapshot> snapshot = tracked
                ? readHistory(cik, wanted)
                : store.quietly(() -> store.read(Datasets.sec13f(cik, Datasets.TRACK_RECORD_QUARTERS), Datasets.MAX_AGE_SLOW, "sec_13f"));
        if (!tracked && favorite.isPresent() && (snapshot.isEmpty() || snapshot.get().payload() == null)) {
            snapshot = store.quietly(() -> store.read(Datasets.sec13f(cik, Datasets.MAX_TRACKED_QUARTERS), Datasets.MAX_AGE_SLOW, "sec_13f"));
        }
        if (!tracked && favorite.isEmpty() && (snapshot.isEmpty() || snapshot.get().payload() == null)) {
            Institutions.requireKnownCik(cik);
        }
        if (snapshot.isEmpty() || snapshot.get().payload() == null) {
            out.put("available", false);
            out.put("quarters", List.of());
            out.put("message", favorite.isPresent()
                    ? "즐겨찾기에 더한 기관의 13F를 아직 모으지 못했습니다. 수집이 끝나면 보입니다."
                    : "13F 저장본이 없습니다. 수집기의 weekly 작업을 실행하세요.");
            favorite.ifPresent(row -> out.put("institution", favoriteInstitution(row, null)));
            return out;
        }

        JsonNode payload = snapshot.get().payload();
        List<JsonNode> allQuarters = dedupeByReportDate(Json.array(payload, "quarters"));
        if (allQuarters.isEmpty()) {
            out.put("available", false);
            out.put("quarters", List.of());
            out.put("error", Json.asText(payload, "error"));
            return out;
        }

        List<JsonNode> selected = allQuarters.size() > wanted
                ? allQuarters.subList(0, wanted)
                : allQuarters;

        out.put("available", true);
        snapshot.get().putFreshness(out);
        out.put("error", Json.asText(payload, "error"));
        out.put("institution", tracked ? Institutions.byCik(cik)
                : favorite.isPresent() ? favoriteInstitution(favorite.get(), payload) : candidateInstitution(cik, payload));

        List<Map<String, Object>> quarterSummaries = new ArrayList<>();
        for (JsonNode quarter : selected) {
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("filingDate", Json.asText(quarter, "filingDate"));
            summary.put("reportDate", Json.asText(quarter, "reportDate"));
            summary.put("totalValue", Json.asDouble(quarter, "totalValue"));
            summary.put("holdingCount", Json.array(quarter, "holdings").size());
            quarterSummaries.add(summary);
        }
        out.put("quarters", quarterSummaries);

        JsonNode latest = selected.get(0);
        // 직전 분기는 바로 앞 분기 말일의 공시입니다. 그 분기가 저장돼 있지 않으면 비교하지 않습니다(QA-085).
        // 고른 분기 수(selected)가 아니라 저장된 전체에서 찾습니다 — 분기 수는 목록·히트맵 범위일 뿐이라,
        // '최근 1개 분기'를 골랐다고 저장된 직전 분기를 버리면 모든 액션이 '비교 데이터 없음'이 됐습니다(QA-086).
        JsonNode previous = HoldingsJson.previousQuarter(allQuarters, latest);

        Map<String, Object> latestBlock = new LinkedHashMap<>();   // Map.of는 null(모르는 평가액)을 거부합니다
        latestBlock.put("reportDate", String.valueOf(Json.asText(latest, "reportDate")));
        latestBlock.put("filingDate", String.valueOf(Json.asText(latest, "filingDate")));
        latestBlock.put("totalValue", Json.asDouble(latest, "totalValue"));
        out.put("latest", latestBlock);
        out.put("holdings", compareQuarters(latest, previous, topN));
        out.put("weightHistory", weightHistory(selected, topN));
        return out;
    }

    /**
     * 13F 메뉴 밖 기관(트랙레코드 후보 저장본 q30)의 기관 칸 — 저장본의 이름·스타일(수집기가 후보 목록 indicators.TRACK_RECORD_FILERS에서 적음)을
     * 씁니다. 이름이 없으면 지금처럼 CIK(Institutions.byCik의 대체값)라, 기관 상세의 제목·뉴스·AI 요약 검색어가 CIK 숫자가 되던 것을 막습니다
     * (2026-11-23 요청). 설명(desc)은 후보 목록에 없어 빈 글, 스타일은 있을 때만 {@code style}로.
     */
    /**
     * 13F 즐겨찾기 기관의 기관 칸(ADR 0048) — 표시 이름(없으면 SEC 등록 이름)·설명·{@code favorite: true}, 트랙레코드 저장본(q30)이면 그 스타일도.
     */
    static Map<String, Object> favoriteInstitution(com.macrodash.store.Sec13FFavoriteStore.Favorite favorite, JsonNode payload) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", "fav-" + favorite.cik());
        out.put("cik", favorite.cik());
        out.put("name", favorite.name());
        out.put("desc", favorite.description() == null ? "" : favorite.description());
        out.put("favorite", true);
        String style = payload == null ? null : Json.asText(payload, "style");
        if (style != null && !style.isBlank()) {
            out.put("style", style.strip());
        }
        return out;
    }

    static Map<String, Object> candidateInstitution(String cik, JsonNode payload) {
        Map<String, Object> out = new LinkedHashMap<>(Institutions.byCik(cik));
        String name = Json.asText(payload, "name");
        if (name != null && !name.isBlank()) {
            out.put("name", name.strip());
        }
        String style = Json.asText(payload, "style");
        if (style != null && !style.isBlank()) {
            out.put("style", style.strip());
        }
        return out;
    }

    /**
     * 같은 분기(reportDate)가 두 번 들어온 경우 하나만 남깁니다.
     *
     * <p>SEC에는 정정 공시(13F-HR/A)가 있습니다. 원본과 정정본이 같은 분기를
     * 가리키므로 목록에 같은 reportDate가 두 번 나타나고, 화면에서는 히트맵에
     * 빈 열이 하나 더 생기고 "수집된 분기"에도 같은 날짜가 두 번 찍힙니다.
     * 목록은 최신순이므로 <b>먼저 나온 것(더 최근 제출)</b>을 남깁니다.
     */
    static List<JsonNode> dedupeByReportDate(List<JsonNode> quarters) {
        Map<String, JsonNode> byDate = new LinkedHashMap<>();
        for (JsonNode quarter : quarters) {
            String reportDate = Json.asText(quarter, "reportDate");
            if (reportDate == null) {
                continue;
            }
            byDate.putIfAbsent(reportDate, quarter);
        }
        return new ArrayList<>(byDate.values());
    }

    /**
     * 최신 분기와 직전 분기를 대조해 종목별 액션을 분류합니다(계산은 {@link HoldingsDiff}).
     *
     * <p>줄마다 수집기가 붙인 {@code ticker}(이름 매핑표로 찾은 Yahoo 심볼, 모르면 null)와 {@code tickerNote}(일부러 붙이지 않은 까닭 —
     * 채권 {@code debt}·보통주 아닌 증권 {@code non_common}, 없으면 null)를 그 줄을 만든 저장본 보유 노드에서 그대로 옮깁니다({@link SourceNodes}).
     * 13F 화면이 종목 이름을 눌러 시세 팝업을 열 때 씁니다 — 백엔드는 이름으로 다시 찾지 않습니다. 이름 매핑표의 티커는 <b>회사 단위</b>라
     * (클래스를 합침), 그 티커가 특정 클래스의 증권인데 줄의 클래스 표기로 같은 클래스임이 확인되지 않으면 {@code tickerIsProxy}를 참으로 둡니다
     * ({@link #tickerIsProxy}) — 화면은 그 줄의 시세를 바로 열지 않습니다.
     *
     * @return 평가액 내림차순, topN까지. 전량 매도 행은 평가액·주식 수·비중이 0입니다
     */
    List<Map<String, Object>> compareQuarters(JsonNode current, JsonNode previous, int topN) {
        List<Holding> currentHoldings = HoldingsJson.holdings(current);
        List<Holding> previousHoldings = previous == null ? null : HoldingsJson.holdings(previous);
        SourceNodes sources = new SourceNodes(current, currentHoldings, previous, previousHoldings);
        List<HoldingsDiff.Change> changes = HoldingsDiff.compare(currentHoldings, previousHoldings);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (HoldingsDiff.Change change : changes) {
            Holding holding = change.holding();
            JsonNode source = sources.of(holding);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", holding.name());
            // CUSIP은 숫자로만 이루어질 수 있어 반드시 문자열로 다룹니다.
            row.put("cusip", holding.cusip());
            row.put("class", holding.cls());
            row.put("value", holding.value());
            row.put("shares", holding.shares());
            row.put("weight", holding.weight());
            row.put("weightDiff", change.weightDiff());
            row.put("sharesDiff", change.sharesDiff());
            row.put("action", change.action());
            String ticker = Json.asText(source, "ticker");
            row.put("ticker", ticker);
            row.put("tickerNote", Json.asText(source, "tickerNote"));
            row.put("tickerIsProxy", tickerIsProxy(ticker, holding.cls()));
            rows.add(row);
        }

        rows.sort(Comparator.comparingDouble(
                (Map<String, Object> row) -> row.get("value") instanceof Double d ? d : 0.0
        ).reversed());

        return topN > 0 && rows.size() > topN ? rows.subList(0, topN) : rows;
    }

    /** 줄의 클래스 표기에서 보통주 클래스 글자 — 'CL A'·'CAP STK CL C'·'CL B NEW'·'COM CL A'·'CLASS B'. */
    private static final Pattern ROW_SHARE_CLASS = Pattern.compile("\\bCL(?:ASS)?[\\s.\\-]+([A-Z])\\b");

    /** Yahoo 미국 주식의 클래스 접미사 — BRK-B·BF-B·HEI-A의 마지막 글자. */
    private static final Pattern TICKER_CLASS_SUFFIX = Pattern.compile("^[A-Z0-9]+-([A-Z])$");

    /**
     * 접미사 없이 클래스마다 다른 티커를 쓰는 발행사 가운데 수집기 이름 매핑표가 클래스를 하나의 티커로 합친 것 — 티커 → 그 티커의 클래스.
     * 매핑표(collector/app/equities.py EQUITY_MAP)는 'ALPHABET INC'의 CL A·CL C를 모두 GOOGL로 모읍니다(위험 분석용 — 그 파일의 주석).
     * 매핑표에 이런 발행사(FOXA·NWSA 등)를 더하면 여기에도 더해야 그 클래스를 확인합니다 — 빠지면 예전처럼 그 티커로 바로 엽니다.
     */
    private static final Map<String, String> UNSUFFIXED_CLASS_TICKERS = Map.of("GOOGL", "A", "GOOG", "C");

    /**
     * 수집기 티커가 이 줄의 증권이 아니라 같은 회사의 다른 클래스일 수 있는지(대용 티커).
     *
     * <p>이름 매핑표의 티커는 회사 단위라, 클래스가 둘 이상 상장된 회사는 줄의 클래스와 상관없이 같은 티커가 붙습니다 — 노르웨이의
     * 'BERKSHIRE HATHAWAY INC DEL | CL A'(주당 수십만 달러)에 BRK-B(주당 수백 달러), 'ALPHABET INC | CAP STK CL C'에 GOOGL이 붙었고, 화면이
     * 그 티커의 시세를 그 줄의 시세처럼 보였습니다. 티커가 특정 클래스를 가리키면(Yahoo 접미사 BRK-B, 또는 {@link #UNSUFFIXED_CLASS_TICKERS})
     * 줄의 클래스 표기가 <b>같은 클래스라고 적었을 때만</b> 대용이 아닙니다 — 'COM'·'Common Stock'·회사 이름처럼 클래스가 없는 표기는 같은 회사의
     * 어느 클래스인지 모르므로(기관들이 BRK A주 CUSIP 084670108도 'COM'으로 적음) 대용으로 봅니다. 클래스를 가리키지 않는 티커(META·V — 상장
     * 클래스가 하나)는 회사 티커가 곧 그 증권이라 대용이 아닙니다. 티커가 없으면 거짓입니다.
     */
    static boolean tickerIsProxy(String ticker, String cls) {
        if (ticker == null || ticker.isBlank()) {
            return false;
        }
        String symbol = ticker.trim().toUpperCase(Locale.ROOT);
        Matcher suffix = TICKER_CLASS_SUFFIX.matcher(symbol);
        String tickerClass = suffix.matches() ? suffix.group(1) : UNSUFFIXED_CLASS_TICKERS.get(symbol);
        if (tickerClass == null) {
            return false;
        }
        Matcher rowClass = ROW_SHARE_CLASS.matcher(cls == null ? "" : cls.toUpperCase(Locale.ROOT));
        return !(rowClass.find() && rowClass.group(1).equals(tickerClass));
    }

    /**
     * 분기 대비 줄 하나를 만든 저장본 보유 노드 — 지금 분기에 있는 줄은 지금 분기 노드, 전량 매도 줄은 직전 분기 노드.
     *
     * <p>{@link HoldingsDiff#compare}는 지금 분기 항목마다 <b>받은 항목 그대로</b>를 줄로 내고, 전량 매도 줄만 직전 분기 항목의 이름·CUSIP·클래스를
     * 옮긴 새 항목(평가액 0)으로 냅니다. 그래서 지금 분기 줄은 같은 객체(동일성)로 찾습니다 — 이름·CUSIP·클래스가 겹치는 항목이 있어도 줄마다
     * 제 노드입니다. 전량 매도 줄은 직전 분기에서 이름·CUSIP·클래스가 같은 <b>마지막</b> 항목입니다 — 계산이 직전 분기를 키(CUSIP, 없으면 이름+클래스)로
     * 모을 때 뒤의 항목이 앞을 덮어 그 키의 전량 매도 줄은 마지막 항목의 것이고, 같은 이름·CUSIP·클래스는 같은 키라 그 마지막 항목이 곧 이 줄의 항목입니다.
     * 수집기는 한 공시 안에서 (이름, CUSIP, 클래스)가 같은 행을 한 항목으로 합치고(services/sec13f — 자회사 합산은 (CUSIP, 클래스)로) 저장하므로
     * 저장본에서는 그런 겹침이 생기지 않습니다. 보유가 수천 줄인 기관(교집합이 전부 대조)이 있어 둘 다 표로 찾습니다.
     */
    private static final class SourceNodes {
        private final Map<Holding, JsonNode> current = new IdentityHashMap<>();
        private final Map<List<String>, JsonNode> closed = new HashMap<>();

        SourceNodes(JsonNode currentQuarter, List<Holding> currentHoldings, JsonNode previousQuarter, List<Holding> previousHoldings) {
            List<JsonNode> nodes = Json.array(currentQuarter, "holdings");
            for (int i = 0; i < currentHoldings.size(); i++) {
                current.put(currentHoldings.get(i), nodes.get(i));
            }
            if (previousHoldings != null) {
                List<JsonNode> before = Json.array(previousQuarter, "holdings");
                for (int i = 0; i < previousHoldings.size(); i++) {
                    closed.put(identity(previousHoldings.get(i)), before.get(i));   // 뒤의 항목이 덮습니다 — 계산과 같게
                }
            }
        }

        /** 줄의 항목 → 그 노드. 못 찾으면 null(티커·표시도 null로 나감). */
        JsonNode of(Holding holding) {
            JsonNode node = current.get(holding);
            return node != null ? node : closed.get(identity(holding));
        }

        /** 이름·CUSIP·클래스(모르면 null — Arrays.asList는 null을 받고 값으로 비교합니다). */
        private static List<String> identity(Holding holding) {
            return Arrays.asList(holding.name(), holding.cusip(), holding.cls());
        }
    }

    /**
     * 교집합에 넣을 한 기관의 행 — <b>지금 들고 있는</b> 항목은 평가액 상위 {@code limit}개, 전량 매도 행은 전부.
     *
     * <p>전량 매도 행은 평가액이 0이라 평가액 순으로 함께 자르면 늘 맨 뒤로 밀립니다. 그러면 보유 종목이
     * {@code limit}개보다 적은 기관의 전량 매도만 '동시 매도'로 세어져, 같은 매도가 기관 규모에 따라 세어지기도
     * 하고 빠지기도 했습니다(QA-082). 자르기는 보유 항목에만 하고, 전량 매도는 따로 붙입니다.
     */
    private List<Map<String, Object>> consensusRows(JsonNode current, JsonNode previous, int limit) {
        List<Map<String, Object>> held = new ArrayList<>();
        List<Map<String, Object>> closed = new ArrayList<>();
        for (Map<String, Object> row : compareQuarters(current, previous, 0)) {
            if (HoldingsDiff.CLOSED.equals(row.get("action"))) {
                closed.add(row);
            } else {
                held.add(row);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>(held.size() > limit ? held.subList(0, limit) : held);
        out.addAll(closed);
        return out;
    }

    /**
     * 상위 종목의 분기별 비중 추이 (차트용).
     *
     * <p>줄 하나는 <b>증권 하나</b>이고, 한 회사의 보통주 클래스(A·C주)만 한 줄로 합칩니다 — 교집합과 같은 집계
     * ({@link Tally})·같은 규칙({@link #securityKey}, {@link #mergeShareClasses})을 기관 대신 <b>분기</b>를 단위로 씁니다
     * (QA-084, QA-112). 값은 그 분기에 그 줄로 든 항목들의 비중 합입니다. 예전에는 공시 이름으로 묶어, 'ISHARES TR' 한
     * 이름 아래 서로 다른 ETF(브리지워터: IVV 9.22% + MBS ETF 0.54% + …)가 한 줄 10.23%로 더해져 같은 화면 보유 표의
     * 어느 행과도 맞지 않았고, 같은 이름의 보통주·우선주도 한 줄이 됐습니다. 상위는 최신 분기의 비중 순으로 고릅니다.
     */
    private Map<String, Object> weightHistory(List<JsonNode> quarters, int topN) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (quarters.isEmpty()) {
            return out;
        }

        List<String> dates = new ArrayList<>();
        // 최신이 앞이므로 차트용으로 과거 → 최신 순서로 뒤집습니다.
        List<JsonNode> ordered = new ArrayList<>(quarters);
        java.util.Collections.reverse(ordered);
        ordered.forEach(q -> dates.add(Json.asText(q, "reportDate")));
        String latestDate = dates.get(dates.size() - 1);

        // 최신 분기부터 읽어, 같은 비중이면 최신 분기 저장본 순서(평가액 순)를 지킵니다(정렬은 안정적).
        Map<String, Tally> bySecurity = new LinkedHashMap<>();
        for (JsonNode quarter : quarters) {
            String date = Json.asText(quarter, "reportDate");
            for (Holding holding : HoldingsJson.holdings(quarter)) {
                if (holding.name() == null && (holding.cusip() == null || holding.cusip().isBlank())) {
                    continue;   // 어떤 증권인지 알 수 없습니다
                }
                Map<String, Object> row = new LinkedHashMap<>();   // Map.of는 null(모르는 비중)을 거부합니다
                row.put("name", holding.name());
                row.put("cusip", holding.cusip());
                row.put("class", holding.cls());
                row.put("weight", holding.weight());
                // '기관' 자리에 분기를 넣습니다 — 한 분기에 같은 줄로 든 항목(A·C주)의 비중은 합입니다.
                bySecurity.computeIfAbsent(securityKey(row), key -> new Tally(key, row.get("cusip"), null))
                        .add(date, row);
            }
        }

        // 비중을 모르는 줄은 맨 뒤로.
        List<Tally> top = mergeShareClasses(bySecurity.values()).stream()
                .filter(line -> line.holders.contains(latestDate))
                .sorted(Comparator.comparingDouble((Tally line) -> {
                    Double weight = line.weightByHolder.get(latestDate);
                    return weight == null ? Double.NEGATIVE_INFINITY : weight;
                }).reversed())
                .limit(Math.max(1, Math.min(topN, 15)))
                .toList();

        List<String> labels = lineLabels(top, latestDate);
        Map<String, List<Double>> series = new LinkedHashMap<>();
        for (int i = 0; i < top.size(); i++) {
            Tally line = top.get(i);
            List<Double> values = new ArrayList<>();
            for (String date : dates) {
                // 들고 있지 않은 분기는 0%가 맞습니다(데이터 없음이 아니라 미보유). 들고 있는데 비중을 모르면 null입니다.
                values.add(line.holders.contains(date) ? line.weightByHolder.get(date) : Double.valueOf(0.0));
            }
            series.put(labels.get(i), values);
        }

        out.put("dates", dates);
        out.put("series", series);
        return out;
    }

    /**
     * 비중 추이의 줄 이름(series 키 — 화면의 이름표이자 차트 키).
     *
     * <p>최신 분기에 쓴 공시 이름입니다(아래 보유 표와 같은 이름). 고른 줄끼리 이름이 겹칠 때만 구분자를 덧붙입니다 —
     * 먼저 클래스 표기('ISHARES TR · CORE S&P500 ETF'), 그것으로도 갈리지 않으면 CUSIP(합친 행은 발행사 6자리)입니다.
     * 키가 겹치면 뒤의 줄이 앞의 줄을 덮어 화면에서 사라집니다.
     */
    private static List<String> lineLabels(List<Tally> lines, String latestDate) {
        List<String> names = lines.stream()
                .map(line -> line.nameUsers.entrySet().stream()
                        .filter(entry -> entry.getValue().contains(latestDate))
                        .map(Map.Entry::getKey)
                        .findFirst()
                        .orElseGet(line::displayName))
                .toList();
        List<String> labels = new ArrayList<>(names);
        for (String name : new LinkedHashSet<>(names)) {
            List<Integer> same = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                if (names.get(i).equals(name)) {
                    same.add(i);
                }
            }
            if (same.size() < 2) {
                continue;
            }
            List<String> byClass = same.stream()
                    .map(i -> name + " · " + String.join("/", lines.get(i).classes))
                    .toList();
            boolean classesTell = same.stream().noneMatch(i -> lines.get(i).classes.contains(""))
                    && new LinkedHashSet<>(byClass).size() == same.size();
            for (int k = 0; k < same.size(); k++) {
                int i = same.get(k);
                labels.set(i, classesTell ? byClass.get(k) : name + " · " + lines.get(i).identifier());
            }
        }
        // 그래도 겹치면(CUSIP이 없는 같은 이름 두 줄 등) 고유 키를 붙입니다 — 줄이 사라지는 것보다 낫습니다.
        Set<String> used = new LinkedHashSet<>();
        for (int i = 0; i < labels.size(); i++) {
            if (!used.add(labels.get(i))) {
                labels.set(i, labels.get(i) + " · " + lines.get(i).key);
                used.add(labels.get(i));
            }
        }
        return labels;
    }

    /**
     * 여러 기관의 교집합.
     *
     * @param ciks       비교할 기관 CIK
     * @param reportDate 기준 분기(없으면 각 기관의 최신 분기)
     * @param minHolders 최소 공통 보유 기관 수
     */
    public Map<String, Object> consensus(List<String> ciks, String reportDate,
                                         int minHolders, int topN) {
        ciks.forEach(this::requireAggregateCik);   // 저장본을 찾기 전에 전부 확인합니다
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Tally> aggregate = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();   // CIK → 보일 이름
        List<String> participants = new ArrayList<>();
        Set<String> availableDates = new LinkedHashSet<>();

        for (String cik : ciks) {
            Optional<Snapshot> snapshot = history.read(cik);
            if (snapshot.isEmpty() || snapshot.get().payload() == null) {
                continue;
            }

            List<JsonNode> quarters = dedupeByReportDate(
                    Json.array(snapshot.get().payload(), "quarters"));
            if (quarters.isEmpty()) {
                continue;
            }
            quarters.forEach(q -> availableDates.add(Json.asText(q, "reportDate")));

            int index = 0;
            if (reportDate != null && !reportDate.isBlank()) {
                index = -1;
                for (int i = 0; i < quarters.size(); i++) {
                    if (reportDate.equals(Json.asText(quarters.get(i), "reportDate"))) {
                        index = i;
                        break;
                    }
                }
                if (index < 0) {
                    continue;    // 그 기관은 해당 분기를 공시하지 않았습니다
                }
            }

            JsonNode current = quarters.get(index);
            // 바로 앞 분기가 빠진 기관은 6개월 변화를 이번 분기 매매로 세지 않습니다 — 액션은 '비교 데이터 없음'(QA-085).
            JsonNode previous = HoldingsJson.previousQuarter(quarters, current);
            names.put(cik, history.name(cik));
            participants.add(names.get(cik));

            for (Map<String, Object> holding : consensusRows(current, previous, 100)) {
                aggregate.computeIfAbsent(securityKey(holding), key -> new Tally(key, holding.get("cusip"), null))
                        .add(cik, holding);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Tally tally : mergeShareClasses(aggregate.values())) {
            // 전량 매도만 모인 집계는 보유 기관이 0곳입니다. minHolders가 0 이하로 와도 '보유'로 올리지 않습니다.
            if (tally.holders.size() < Math.max(1, minHolders)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", tally.key);
            row.put("name", tally.displayName());
            row.put("cusip", tally.cusip);
            row.put("holders", tally.holders.stream().map(names::get).toList());
            row.put("actions", tally.actions);
            row.put("totalValue", tally.totalValue);
            row.put("maxWeight", tally.maxWeight());
            row.put("holderCount", tally.holders.size());
            row.put("avgWeight", tally.avgWeight());
            row.put("buyCount", (long) tally.buyers.size());
            row.put("sellCount", (long) tally.sellers.size());
            rows.add(row);
        }

        rows.sort(Comparator
                .comparingInt((Map<String, Object> row) -> (int) row.get("holderCount"))
                .thenComparingDouble(Sec13FService::knownTotalValue)
                .reversed());

        out.put("participants", participants);
        out.put("participantCount", participants.size());
        out.put("availableDates", availableDates.stream().sorted(Comparator.reverseOrder()).toList());
        out.put("reportDate", reportDate);
        out.put("minHolders", minHolders);
        out.put("rows", topN > 0 && rows.size() > topN ? rows.subList(0, topN) : rows);
        out.put("available", !rows.isEmpty());
        return out;
    }

    /**
     * 이번 분기에 <b>여러 기관이 함께 새로 담은</b> 종목.
     *
     * <p>교집합 화면은 "지금 누가 무엇을 들고 있는가"를 보여 줍니다. 그런데 더
     * 신호에 가까운 것은 <b>이번 분기에 새로 들어온</b> 종목입니다 — 한 곳이
     * 새로 사면 취향이지만, 여러 곳이 같은 분기에 새로 사면 테마입니다.
     *
     * <p>"신규 매수"는 {@link #compareQuarters}가 붙인 액션을 그대로 씁니다.
     * 직전 분기와 비교할 수 없는 경우(주식 수 누락 등)는 <b>세지 않습니다</b> —
     * 모르는 것을 신규 매수로 올리면 없던 테마가 생깁니다.
     *
     * <p>모든 기관을 <b>한 분기</b>로 셉니다(QA-1120) — 기관마다 자기 최신 분기를 쓰면 1년 전에 담은 곳이나 공시 기간에 먼저 낸 곳이
     * '이번 분기'에 섞입니다. 분기를 고르지 않으면 {@link #commonLatestQuarter}가 정한 분기이고, 쓴 분기는 {@code baseReportDate}로
     * 내려보냅니다({@code reportDate}는 요청 그대로).
     *
     * @param reportDate 볼 분기(비어 있으면 가장 많은 기관이 낸 최신 분기)
     * @param minHolders 최소 몇 곳이 새로 담았을 때 목록에 올릴지
     */
    public Map<String, Object> newBuys(List<String> ciks, String reportDate, int minHolders) {
        ciks.forEach(this::requireAggregateCik);   // 저장본을 찾기 전에 전부 확인합니다
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Tally> aggregate = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();   // CIK → 보일 이름
        List<String> participants = new ArrayList<>();
        Set<String> availableDates = new LinkedHashSet<>();

        String requested = reportDate == null || reportDate.isBlank() ? null : reportDate;
        Map<String, QuarterBuys> buysByCik = new LinkedHashMap<>();
        for (String cik : ciks) {
            List<JsonNode> quarters = storedQuarters(cik);
            if (quarters.size() < 2) {
                // 비교할 직전 분기가 없으면 신규 매수를 판정할 수 없습니다.
                continue;
            }
            quarters.forEach(q -> availableDates.add(Json.asText(q, "reportDate")));
            buysByCik.put(cik, quarterBuys(quarters,
                    requested != null ? requested : Json.asText(quarters.getFirst(), "reportDate")));
        }
        String baseReportDate = requested != null ? requested : commonLatestQuarter(buysByCik.values());

        for (Map.Entry<String, QuarterBuys> entry : buysByCik.entrySet()) {
            String cik = entry.getKey();
            QuarterBuys buys = entry.getValue();
            if (baseReportDate != null && !baseReportDate.equals(buys.reportDate())) {
                // 최신 분기가 기준과 다른 기관만 다시 읽습니다 — 분기 이력(기관 하나에 수 MB)을 한꺼번에 들고 있지 않으려는 것입니다.
                buys = quarterBuys(storedQuarters(cik), baseReportDate);
            }
            if (buys.holdings() == null) {
                continue;
            }
            names.put(cik, history.name(cik));
            participants.add(names.get(cik));
            for (Map<String, Object> holding : buys.holdings()) {
                aggregate.computeIfAbsent(securityKey(holding),
                                key -> new Tally(key, holding.get("cusip"), baseReportDate))
                        .add(cik, holding);
            }
        }

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Tally tally : mergeShareClasses(aggregate.values())) {
            if (tally.holders.size() < Math.max(1, minHolders)) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", tally.key);
            row.put("name", tally.displayName());
            row.put("cusip", tally.cusip);
            row.put("buyers", tally.holders.stream().map(names::get).toList());
            row.put("totalValue", tally.totalValue);
            row.put("reportDate", tally.reportDate);
            row.put("buyerCount", tally.holders.size());
            row.put("avgWeight", tally.avgWeight());
            rows.add(row);
        }

        rows.sort(Comparator
                .comparingInt((Map<String, Object> row) -> (int) row.get("buyerCount"))
                .thenComparingDouble(Sec13FService::knownTotalValue)
                .reversed());

        out.put("participants", participants);
        out.put("participantCount", participants.size());
        out.put("availableDates", availableDates.stream().sorted(Comparator.reverseOrder()).toList());
        out.put("reportDate", reportDate);
        out.put("baseReportDate", baseReportDate);
        out.put("minHolders", minHolders);
        out.put("rows", rows);
        out.put("available", !rows.isEmpty());
        out.put("note", "직전 분기와 비교할 수 없는 항목(주식 수 누락 등)은 세지 않습니다. "
                + "13F는 분기 공시이며 45일 지연입니다.");
        return out;
    }

    /** 그 기관의 저장된 분기들(같은 보고일은 하나, 최신이 앞). 저장본이 없으면 빈 목록. */
    private List<JsonNode> storedQuarters(String cik) {
        return history.read(cik)
                .map(Snapshot::payload)
                .map(payload -> dedupeByReportDate(Json.array(payload, "quarters")))
                .orElse(List.of());
    }

    /**
     * 한 기관이 한 분기에 새로 담은 종목. {@code holdings}가 {@code null}이면 판정할 수 없음 — 그 분기나 바로 앞 분기가 저장돼 있지
     * 않습니다(분기가 빠진 기관 — QA-085).
     */
    private record QuarterBuys(String reportDate, List<Map<String, Object>> holdings) {
    }

    private QuarterBuys quarterBuys(List<JsonNode> quarters, String reportDate) {
        JsonNode current = quarters.stream()
                .filter(quarter -> Objects.equals(reportDate, Json.asText(quarter, "reportDate")))
                .findFirst().orElse(null);
        JsonNode previous = current == null ? null : HoldingsJson.previousQuarter(quarters, current);
        if (previous == null) {
            return new QuarterBuys(reportDate, null);
        }
        return new QuarterBuys(reportDate, compareQuarters(current, previous, 200).stream()
                .filter(holding -> String.valueOf(holding.get("action")).contains("신규 매수"))
                .toList());
    }

    /**
     * 공통 신규 매수의 기준 분기 — 최신 분기의 신규 매수를 판정할 수 있는(바로 앞 분기도 저장된) 기관들의 최신 분기 가운데 가장 많은 것,
     * 수가 같으면 더 새 것(QA-1120). 가장 새 분기를 쓰지 않는 까닭: 공시 기간 초에는 먼저 낸 한두 곳뿐이라 목록이 몇 주 비어 버립니다.
     * 판정할 수 있는 기관이 없으면 {@code null}.
     */
    private static String commonLatestQuarter(Collection<QuarterBuys> latest) {
        Map<String, Integer> filers = new TreeMap<>();
        for (QuarterBuys buys : latest) {
            if (buys.holdings() != null) {
                filers.merge(buys.reportDate(), 1, Integer::sum);
            }
        }
        // 날짜 차례로 훑으며 같거나 많으면 바꿉니다 — 수가 같으면 뒤(더 새 분기)가 남습니다.
        String base = null;
        for (String date : filers.keySet()) {
            if (base == null || filers.get(date) >= filers.get(base)) {
                base = date;
            }
        }
        return base;
    }

    /**
     * 교집합·공통 신규 매수가 받는 CIK — 기본 12곳 또는 13F 즐겨찾기(ADR 0048 단계 3). 그 밖은 지금처럼 400(저장본을 찾기 전에).
     * AI 리포트 원문(SnapshotTextService)은 기본 12곳을 명시해 부르므로 즐겨찾기와 무관합니다.
     */
    private void requireAggregateCik(String cik) {
        if (!Institutions.isKnownCik(cik) && !catalog.isFavorite(cik)) {
            Institutions.requireKnownCik(cik);
        }
    }

    /**
     * 저장본 읽기.
     *
     * <p>q1은 q8의 앞부분이므로, 짧은 요청도 긴 저장본에서 잘라 씁니다
     * (수집기가 q8만 받아 둡니다).
     */
    private Optional<Snapshot> readHistory(String cik, int quarters) {
        int stored = Math.max(quarters, Datasets.MAX_TRACKED_QUARTERS);
        Optional<Snapshot> snapshot = store.read(
                Datasets.sec13f(cik, stored), Datasets.MAX_AGE_SLOW, "sec_13f");
        if (snapshot.isPresent()) {
            return snapshot;
        }
        return store.read(Datasets.sec13f(cik, quarters), Datasets.MAX_AGE_SLOW, "sec_13f");
    }

    /**
     * 교집합·공통 신규 매수의 집계 단위 — 공시 이름이 아니라 <b>증권(CUSIP)</b>입니다(QA-083).
     *
     * <p>13F의 종목 이름(nameOfIssuer)은 제출 기관이 자유롭게 적습니다. 같은 NVIDIA를 한 곳은 'NVIDIA CORPORATION',
     * 다른 곳은 'NVIDIA CORP COM'으로 적어, 이름으로 묶으면 보유 기관 수가 갈라졌습니다. 반대로 'ISHARES TR' 한 이름
     * 아래 서로 다른 ETF가 한 행으로 합쳐지기도 했습니다. CUSIP이 없으면 이름+종류입니다(분기 대비 키와 같은 규칙).
     */
    static String securityKey(Map<String, Object> holding) {
        Object cusip = holding.get("cusip");
        String text = cusip == null ? "" : String.valueOf(cusip).trim();
        if (!text.isEmpty()) {
            return "cusip:" + text;
        }
        Object cls = holding.get("class");
        return "name:" + holding.get("name") + "|" + (cls == null ? "" : String.valueOf(cls).trim());
    }

    /** 보통주 계열 클래스 표기(COM, CL A, CAP STK CL C, ORD SHS …). */
    private static final Pattern COMMON_CLASS =
            Pattern.compile("\\b(COM|COMMON|CL|CLASS|ORD|ORDINARY|SHS|SHARES|STK|STOCK)\\b");

    /** 보통주가 아닌 표기 — 우선주·예탁증서·채권·워런트·유닛·펀드 등. 하나라도 있으면 합치지 않습니다. */
    private static final Pattern NOT_COMMON_CLASS = Pattern.compile("(^|\\s)\\*?W\\b|\\b(PFD|PREF|PREFERRED|PRF|PERP"
            + "|DEP|DEPOSITARY|NOTE|NOTES|DEB|DEBT|BOND|BD|BDS|CONV|CV|UNIT|UNITS|WT|WTS|WARRANT|WARRANTS|RIGHT|RIGHTS|RT"
            + "|ETF|ETN|FUND|FD|FDS|TR|TRUST|INDEX|IDX|BEN|ADR|ADS|SPDR|ISHARES|PORTFOLIO|PORTFOLIOS|SERIES|TRADED)\\b");

    /** 펀드·ETF 발행사 이름(ISHARES TR, VANGUARD INDEX FDS, SPDR SERIES TRUST …). */
    private static final Pattern FUND_NAME = Pattern.compile(
            "\\b(ETF|ETN|FUND|FD|FDS|TR|TRUST|INDEX|IDX|ISHARES|SPDR|PORTFOLIO|PORTFOLIOS|SERIES|TRADED)\\b");

    /**
     * 한 회사의 여러 보통주 클래스(ALPHABET A·C주, BERKSHIRE A·B주)를 한 행으로 합칩니다 — 리뷰 B-2의 결정을
     * 증권 키 위에서 지킵니다. 한 기관이 두 클래스를 들어도 보유 기관 1곳이고, 그 기관의 비중은 두 항목의 합입니다.
     *
     * <p>합치는 조건은 셋 다입니다. ① CUSIP 앞 6자리(발행사)가 같고 ② CUSIP 7~8번째 글자(발행 번호)가 숫자인 지분 증권이며
     * ③ 그 증권에 붙은 클래스 표기 중 보통주가 아닌 표기(우선주·예탁증서·채권·워런트·펀드 — {@link #NOT_COMMON_CLASS})가
     * <b>하나도 없고</b>, 보통주 계열 표기({@link #COMMON_CLASS})가 <b>하나 이상</b> 있으며, 이름이 펀드·ETF가 아닐 것.
     * 앞 6자리만 보면 iShares Trust(464287)처럼 한 발행사 아래 서로 다른 ETF 수백 개가 한 행이 되고, 같은 회사의 보통주와
     * 우선주·전환사채도 합쳐집니다. 클래스 표기만 믿으면 안 되는 이유는 ②입니다 — 피셔는 전환사채를 'COM'으로 공시해
     * (90353TAJ9 UBER — 발행 번호 'AJ'는 채권), 사채를 정리한 행이 보통주 행에 합쳐져 보통주를 그대로 든 기관이 '동시 매도'로
     * 세어졌습니다(QA-113). 조건을 못 맞추면 합치지 않습니다 — 한 회사가 두 행으로 보이는 쪽이 다른 증권을 섞는 쪽보다 덜 틀립니다.
     *
     * <p>③에서 '모든 표기가 보통주 계열'을 요구하지 않는 이유: 표기는 기관·분기마다 자유 문구라 회사 이름('ALPHABET INC')이나
     * 공백 없는 줄임('CAPSTKCLA')도 옵니다. 비중 추이는 8분기 표기를 한 집계에 쌓으므로, '모두'를 요구하면 그런 분기가 하나만
     * 있어도 그 회사의 A·C주가 조회한 모든 분기에서 두 줄로 갈리고(국민연금 ALPHABET), 조회 분기 수에 따라 줄 구성이
     * 달라졌습니다(QA-121). 같은 CUSIP을 다른 기관·분기가 보통주 계열로 적었고 반대 표기가 없으면 그 증권은 보통주로 봅니다.
     * 교집합과 비중 추이가 같은 규칙({@link Tally#commonStockIssuer})을 씁니다.
     *
     * <p>행 키는 <b>실제로 다른 클래스를 합친 행만</b> {@code issuer:…}로 바꿉니다. 같은 발행사의 다른 클래스가 없는 보통주(AAPL)는
     * {@code cusip:…} 그대로입니다 — 화면은 issuer: 키에 '발행사 … · 보통주 합산'을 적고 CUSIP을 감추므로, 클래스 하나뿐인 행에
     * 붙이면 합친 숫자로 잘못 읽힙니다(QA-122).
     *
     * <p>알려진 한계: 한 발행사 아래 서로 다른 사업을 따르는 트래킹 주식(Liberty Media 531229 아래 Formula One·Liberty Live·
     * SiriusXM 계열 'COM LBTY … C' 등)도 보통주 클래스로 보여 한 행으로 합쳐집니다. 이름 키를 쓰던 예전에도 같았고, 클래스
     * 표기만으로는 '같은 회사의 A·C주'와 가를 규칙이 없어 그대로 둡니다.
     */
    private static List<Tally> mergeShareClasses(Collection<Tally> tallies) {
        Map<String, Tally> byKey = new LinkedHashMap<>();
        for (Tally tally : tallies) {
            String issuer = tally.commonStockIssuer();
            if (issuer == null) {
                byKey.put(tally.key, tally);
                continue;
            }
            String key = "issuer:" + issuer;
            Tally first = byKey.get(key);
            if (first == null) {
                byKey.put(key, tally);   // 행 키는 아직 cusip:… — 합칠 다른 클래스가 없으면 그 증권 하나입니다
            } else {
                first.absorb(tally);
                first.key = key;
            }
        }
        return new ArrayList<>(byKey.values());
    }

    /**
     * 증권 하나(또는 한 회사의 보통주 클래스들)의 집계. <b>기관 단위</b>로 셉니다 — 한 기관이 같은 회사를 두 클래스로
     * 들어도 보유 기관 1곳이고, 그 기관의 비중은 두 항목의 합입니다. 항목 단위로 세면 그 기관이 두 번 들어가
     * holderCount·minHolders·정렬이 틀어졌습니다.
     *
     * <p>모르는 평가액·비중은 더하지 않고 평균의 분모에도 넣지 않습니다. 0으로 더하면 합계와
     * 평균이 실제보다 작아지고 정렬 순서까지 바뀝니다.
     *
     * <p><b>전량 매도 행은 보유가 아닙니다</b>(QA-082). 그 기관은 '동시 매도'(sellers)와 액션 목록에만 들어가고,
     * 보유 기관·평가액·비중에는 들어가지 않습니다. 예전에는 평가액·비중 0인 전량 매도 행을 그대로 더해, 지금 들고
     * 있지 않은 기관이 '보유 기관'으로 세어지고 평균 비중이 그만큼 낮아졌습니다. 한 기관이 A주는 들고 C주만 전량
     * 매도했다면 A주 행으로 보유 기관에 남습니다 — 보유 기관은 '전량 매도가 아닌 행이 하나라도 있는 기관'입니다.
     *
     * <p>기관은 <b>CIK</b>로 가릅니다(QA-1124) — 즐겨찾기의 표시 이름은 사용자가 정해 겹칠 수 있고, 이름으로 묶으면 두 곳이 한 곳이 되고
     * 비중이 더해집니다. 이름은 응답을 만들 때 붙입니다.
     *
     * <p>기관 1곳의 비중 추이({@link #weightHistory})도 이 집계를 씁니다. 그때는 기관 자리에 <b>분기(reportDate)</b>가
     * 들어가, holders는 그 줄을 든 분기, weightByHolder는 분기마다의 비중 합입니다 — 묶는 규칙이 교집합과 하나입니다(QA-112).
     */
    private static final class Tally {
        /**
         * 행의 고유 키 — {@code cusip:…}, 보통주 클래스를 둘 이상 실제로 합친 행은 {@code issuer:…}(CUSIP 앞 6자리), CUSIP이 없으면
         * {@code name:…}. 표시 이름은 겹칠 수 있어(서로 다른 ETF의 'ISHARES TR') 화면은 이 키로 행을 구분합니다.
         */
        String key;
        /** 대표 CUSIP(처음 들어온 증권의 것). 모르면 null. */
        final Object cusip;
        final String reportDate;
        /** 공시 이름 → 그 이름을 쓴 기관(CIK). 표시 이름은 가장 많은 기관이 쓴 이름입니다. */
        final Map<String, Set<String>> nameUsers = new LinkedHashMap<>();
        /** 기관들이 이 증권에 붙인 클래스 표기(대문자, 공백 정리). 합칠지 판단할 때만 씁니다. */
        final Set<String> classes = new LinkedHashSet<>();
        final Set<String> holders = new LinkedHashSet<>();
        final List<String> actions = new ArrayList<>();
        final Set<String> buyers = new LinkedHashSet<>();
        final Set<String> sellers = new LinkedHashSet<>();
        /** 기관(CIK) → 그 회사 비중의 합(아는 것만). */
        final Map<String, Double> weightByHolder = new LinkedHashMap<>();
        Double totalValue;

        Tally(String key, Object cusip, String reportDate) {
            this.key = key;
            this.cusip = cusip;
            this.reportDate = reportDate;
        }

        /** @param institution 기관의 CIK({@link #weightHistory}에서는 분기) */
        void add(String institution, Map<String, Object> holding) {
            if (holding.get("name") != null) {
                nameUsers.computeIfAbsent(String.valueOf(holding.get("name")), name -> new LinkedHashSet<>())
                        .add(institution);
            }
            Object cls = holding.get("class");
            classes.add(cls == null ? "" : String.join(" ",
                    String.valueOf(cls).toUpperCase(Locale.ROOT).trim().split("\\s+")));

            String action = String.valueOf(holding.get("action"));
            actions.add(action);
            if (action.contains("신규 매수") || action.contains("비중 확대")) {
                buyers.add(institution);
            }
            if (action.contains("전량 매도") || action.contains("비중 축소")) {
                sellers.add(institution);
            }
            if (HoldingsDiff.CLOSED.equals(action)) {
                return;   // 지금 들고 있지 않습니다 — 보유 기관·평가액·비중에 넣지 않습니다
            }
            holders.add(institution);
            if (holding.get("value") instanceof Double value) {
                totalValue = totalValue == null ? value : totalValue + value;
            }
            if (holding.get("weight") instanceof Double weight) {
                weightByHolder.merge(institution, weight, Double::sum);
            }
        }

        /** 같은 회사의 다른 보통주 클래스를 이 행에 더합니다. 기관이 겹치면 그 기관의 비중은 합입니다. */
        void absorb(Tally other) {
            other.nameUsers.forEach((name, users) ->
                    nameUsers.computeIfAbsent(name, key -> new LinkedHashSet<>()).addAll(users));
            classes.addAll(other.classes);
            holders.addAll(other.holders);
            actions.addAll(other.actions);
            buyers.addAll(other.buyers);
            sellers.addAll(other.sellers);
            other.weightByHolder.forEach((institution, weight) -> weightByHolder.merge(institution, weight, Double::sum));
            if (other.totalValue != null) {
                totalValue = totalValue == null ? other.totalValue : totalValue + other.totalValue;
            }
        }

        /**
         * 지분 증권이고 보통주이며 펀드가 아니면 발행사(CUSIP 앞 6자리), 아니면 null(합치지 않음).
         * 기관·분기마다 표기가 달라도 보통주가 아닌 표기가 <b>하나도 없고</b> 보통주 계열 표기가 <b>하나 이상</b> 있어야 합니다 —
         * 회사 이름·공백 없는 줄임 같은 자유 문구 표기는 어느 쪽으로도 세지 않습니다(QA-121).
         */
        String commonStockIssuer() {
            String text = cusip == null ? "" : String.valueOf(cusip).trim();
            if (!key.startsWith("cusip:") || text.length() < 8 || classes.isEmpty()) {
                return null;
            }
            // CUSIP 7~8번째 글자(발행 번호)가 영문자면 채권 등 지분 증권이 아닙니다 — 클래스를 'COM'으로 적었어도 합치지 않습니다(QA-113).
            if (!Character.isDigit(text.charAt(6)) || !Character.isDigit(text.charAt(7))) {
                return null;
            }
            boolean common = false;
            for (String cls : classes) {
                if (NOT_COMMON_CLASS.matcher(cls).find()) {
                    return null;   // 우선주·채권·펀드 표기가 한 번이라도 있으면 합치지 않습니다
                }
                common |= COMMON_CLASS.matcher(cls).find();
            }
            if (!common) {
                return null;
            }
            for (String name : nameUsers.keySet()) {
                if (FUND_NAME.matcher(name.toUpperCase(Locale.ROOT)).find()) {
                    return null;
                }
            }
            return text.substring(0, 6).toUpperCase(Locale.ROOT);
        }

        /** 가장 많은 기관이 쓴 이름. 같으면 짧은 이름, 그래도 같으면 사전순 — 같은 데이터에서 늘 같은 이름이 나옵니다. */
        String displayName() {
            return nameUsers.entrySet().stream()
                    .min(Comparator.<Map.Entry<String, Set<String>>>comparingInt(entry -> -entry.getValue().size())
                            .thenComparingInt(entry -> entry.getKey().length())
                            .thenComparing(Map.Entry::getKey))
                    .map(Map.Entry::getKey)
                    .orElseGet(() -> cusip == null ? "(이름 없음)" : String.valueOf(cusip));
        }

        /** 이름이 겹치는 행을 가르는 식별자 — 보통주 클래스를 합친 행은 발행사(CUSIP 앞 6자리), 아니면 CUSIP. */
        String identifier() {
            if (key.startsWith("issuer:")) {
                return "발행사 " + key.substring("issuer:".length());
            }
            return cusip == null ? "CUSIP 없음" : "CUSIP " + cusip;
        }

        /** 비중을 아는 기관들의 평균. 하나도 모르면 null. */
        Double avgWeight() {
            return weightByHolder.isEmpty() ? null
                    : weightByHolder.values().stream().mapToDouble(Double::doubleValue).sum() / weightByHolder.size();
        }

        Double maxWeight() {
            return weightByHolder.isEmpty() ? null
                    : weightByHolder.values().stream().mapToDouble(Double::doubleValue).max().orElse(Double.NaN);
        }
    }

    /** 정렬용 — 모르는 합계는 가장 뒤로. */
    private static double knownTotalValue(Map<String, Object> row) {
        return row.get("totalValue") instanceof Double d ? d : Double.NEGATIVE_INFINITY;
    }



}
