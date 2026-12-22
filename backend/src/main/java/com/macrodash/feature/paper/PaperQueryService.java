package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.analytics.CalendarWindow;
import com.macrodash.analytics.KrExposureReference;
import com.macrodash.analytics.KrFinancialSector;
import com.macrodash.analytics.PaperStats;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.analytics.TrailingStop;
import com.macrodash.feature.paper.PaperMarketData.Quotes;
import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.JobRun;
import com.macrodash.store.PaperStore.Lockout;
import com.macrodash.store.PaperStore.NavRow;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Position;
import com.macrodash.store.Snapshot;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Json;
import com.macrodash.support.Params;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 모의 매매 화면 응답(API.md "모의 매매") — 장부 테이블을 읽어 화면이 그대로 그릴 숫자로 만듭니다(ADR 0004: 화면은 계산하지 않음).
 *
 * <p>준비 여부는 {@code SchemaCheck}가 아니라 {@link PaperStore#ready()}로 봅니다(V8의 마지막 테이블·V9의 마지막 열). 테이블이 없으면 모든 응답이
 * {@code {available:false, message}}입니다. 초기화 전이면 {@code available:true, initialized:false}.
 *
 * <p>숫자 규칙: 총액(현금·순자산·평가액·체결 금액)은 소수 2자리, 주당 가격(평단·체결가·최고가·스탑가)은 4자리 — 5bp 슬리피지가
 * 싼 종목에서도 보이게, 비율(%)은 2자리로 반올림해 보냅니다. 모르는 값은 null(화면 —)이고 0으로 채우지 않습니다. 시각은 KST 문자열,
 * 거래일은 미국 동부 세션 날짜(yyyy-MM-dd)입니다.
 *
 * <p>관측치 저장본은 {@link StoreReader#quietly}로 읽습니다 — 화면을 열어도 수집을 깨우거나 기다리지 않습니다(명세 §2).
 * 장부는 백엔드 테이블이라 응답 캐시(ComputedCache)도 쓰지 않습니다.
 *
 * <p><b>시장 문맥</b>(2단계 명세 §9 A6): 개요·상태는 시장 묶음({@link PaperMarket})을 받아 그 시장 책·그 책들의 순자산 줄·그 시장
 * 관측치(확정 판정 포함)·그 시장 Claude 책의 노출 추이와 프레임 경계·초기화 판정(그 시장 책 정의)만 씁니다. 13F 선정·게이트 지표는
 * 미국 전용이라 미국 밖 시장에는 싣지 않습니다(null), 한계 문구는 시장마다 다릅니다(한국 §6 — {@link #krLimits}, F2). 화면 경로는 {@code ?market}(F1, 명세 §4-16 —
 * 없으면 미국, {@link PaperMarkets#requested})으로 시장을 고르고, 미국 밖 시장 응답에는 시장·통화·정기 작업이 쉬는 사유와 그 시장의 출발일·
 * 초기 현금·작업 기록·설정 키가 실립니다({@link #overview(PaperMarket)}·{@link #status(PaperMarket)}). 호출 사용량은 시장과 상관없이 하나(상한
 * 공유)입니다. 계좌 코드 경로(보유·주문·체결·순자산)는 그 책의 시장({@code paper_books.market}) 달력·비교 기준을 씁니다. 시장을 받지 않는
 * 옛 시그니처는 미국입니다. 조회 한 번은 그 시장의 실행 문맥({@link MarketRun} — 달력 한 벌·설정 행 하나)을 한 번 열어 씁니다(C1a).
 */
@Service
public class PaperQueryService {

    static final String NOT_READY_MESSAGE = "모의 매매 테이블이 아직 없습니다. 수집기가 스키마(V8·V9·V10·V11·V12)를 적용하면 생깁니다 — "
            + "make up 후 다시 보세요.";
    /**
     * 개요에 싣는 최근 작업 기록 수. 미국 개요는 실행 감사 작업({@link PaperExecutionAuditJob#JOB})의 기록을 빼고 셉니다 — 값을 채울 때마다 한
     * 줄이라(계좌1 주문이 있는 미국 세션마다 약 8~10줄) 다른 작업의 기록을 밀어냅니다. 상태 응답({@link #STATUS_JOBS})에는 그대로 실립니다.
     */
    static final int OVERVIEW_JOBS = 10;
    /** 상태 응답에 싣는 최근 작업 기록 수. */
    static final int STATUS_JOBS = 30;
    /** 주문·체결 목록 상한. */
    static final int MAX_LIMIT = 500;
    /**
     * 미국 관측치가 이보다 오래되면 늦었다고 표시합니다 — 수집 주기 1시간의 세 배(두 번 연속 못 받음). 미국 시장 묶음의
     * {@link PaperMarket#quotesLateAt}(늦음이 되는 순간)이 이 값으로 셈하고, 관측치 요약은 그 시장 묶음의 규칙을 씁니다.
     */
    static final Duration QUOTES_LATE = Duration.ofHours(3);

    private final PaperStore store;
    private final PaperMarketData marketData;
    private final StoreReader reader;
    private final PaperSettingsService settings;
    private final PaperConfig config;
    private final Clock clock;
    /** 이 서비스가 아는 시장 — 계좌 코드 경로가 책의 시장 묶음을 찾는 목록이고, 결정 목록이 받는 책 코드의 출처. */
    private final PaperMarkets markets;
    /** 장중 스탑 감시 작업의 지금 상태(프로세스 메모리 — 상태 응답 {@code stopWatch}). */
    private final StopWatchStatus stopWatch;

    @Autowired
    PaperQueryService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperConfig config, PaperMarkets markets, StopWatchStatus stopWatch) {
        this(store, marketData, reader, settings, config, Clock.systemUTC(), markets, stopWatch);
    }

    /** 테스트용 — 시계를 움직입니다(시장 목록은 운영 목록). */
    PaperQueryService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperConfig config, Clock clock) {
        this(store, marketData, reader, settings, config, clock, new PaperMarkets(store, reader), new StopWatchStatus());
    }

    /** 테스트용 — 시계와 장중 스탑 감시의 지금 상태를 바꿉니다(시장 목록은 운영 목록). */
    PaperQueryService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperConfig config, Clock clock, StopWatchStatus stopWatch) {
        this(store, marketData, reader, settings, config, clock, new PaperMarkets(store, reader), stopWatch);
    }

    /** 테스트용 — 시계와 시장 목록을 바꿉니다(시장 격리 시험이 시험용 한국 시장을 넣음). */
    PaperQueryService(PaperStore store, PaperMarketData marketData, StoreReader reader, PaperSettingsService settings,
                      PaperConfig config, Clock clock, List<PaperMarket> markets) {
        this(store, marketData, reader, settings, config, clock, new PaperMarkets(store, reader, markets), new StopWatchStatus());
    }

    private PaperQueryService(PaperStore store, PaperMarketData marketData, StoreReader reader,
                              PaperSettingsService settings, PaperConfig config, Clock clock, PaperMarkets markets,
                              StopWatchStatus stopWatch) {
        this.stopWatch = stopWatch;
        this.store = store;
        this.marketData = marketData;
        this.reader = reader;
        this.settings = settings;
        this.config = config;
        this.clock = clock;
        this.markets = markets;
    }

    public boolean ready() {
        return store.ready();
    }

    /** 테이블이 없을 때의 응답. */
    public Map<String, Object> notReady() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", false);
        out.put("message", NOT_READY_MESSAGE);
        return out;
    }

    /** 명세 §6 "화면에 반드시 적을 한계" — 순서대로. */
    List<String> limits() {
        return List.of(
                "모의 매매입니다. 어떤 주문도 밖으로 나가지 않습니다.",
                "체결가는 최대 1시간 묵은 지연 시세입니다.",
                "장부는 배당을 반영하지 않습니다(가격 수익률, 네 계좌 같은 조건). 트랙레코드는 수정주가라 배당이 들어갑니다 — "
                        + "두 숫자를 섞어 비교하지 마세요.",
                config.startDate() + " 체결은 사후 체결입니다.",
                "13F 신호는 공시 시차 45일을 안고 있습니다. 트랙레코드는 공시일 다음 영업일부터 복제한 값이라 실제 기관 수익률이 "
                        + "아닙니다.",
                "후보 기관 목록은 오늘 알려진 운용사라 생존 편향이 있습니다. 커버리지(티커 붙은 비중)가 100% 미만이면 "
                        + "'커버 보유분 기준'입니다.",
                "몇 달치 결과로는 통계적 결론을 낼 수 없습니다.",
                "Claude 계좌는 같은 입력에도 답이 달라질 수 있습니다. 재현은 기록으로만 합니다.");
    }

    /**
     * 한국 개요의 한계 문구(2단계 명세 §6 "화면에 반드시 적을 한계", F2) — 순서대로. 설정에서 오는 숫자(수수료·슬리피지 bp·세율 시행일)는 그
     * 조회 실행의 설정 판에서 넣습니다({@link MarketRun#settings} — 미국 {@link #limits()}가 출발일을 배포 설정에서 넣는 것과 같은 방식, 설정을
     * 바꾸면 문장도 바뀜). 금융업 코드 표의 회사 수는 그 표({@link KrFinancialSector#table})에서 셉니다. 쉬는 한국(출발 전)에도 같은 문구입니다.
     */
    static List<String> krLimits(MarketRun market) {
        PaperSettings settings = market.settings();
        PaperSettings.CostRates costs = settings.costRates() != null ? settings.costRates()
                : PaperSettings.CostRates.defaults();
        return List.of(
                "모의 매매입니다. 어떤 주문도 밖으로 나가지 않습니다.",
                "장중 관측치가 없습니다(서버는 밤에만 켜짐). 주문은 다음 KR 거래일 시가(KRX 시가 단일가)에 체결합니다.",
                "잠정 체결가·평가는 토스증권, 확정가는 금융위원회(공공데이터포털)입니다 — 금융위 값은 하루 늦게 들어오고, 체결 행은 "
                        + "고치지 않은 채 체결마다 '확정 조정' 행으로 현금·평단을 맞춥니다(차이를 표시).",
                "순자산 줄은 그날까지의 체결이 모두 금융위로 확정되고 모든 보유가 금융위 그날 종가로 평가되며 그날 이하 봉으로 체결될 수 "
                        + "있는 대기 주문(1분봉 실패로 기다리는 시가 주문·거래정지 종목의 대기 매도 등)이 없는 날만 확정입니다. 금융위 값이 다음 "
                        + "세션 관측치 처리보다 늦게 들어오면 그날 줄은 잠정으로 남고(현금은 고쳐짐) 다음 줄부터 확정되며, 금융위 행이 끝내 "
                        + "없는 체결이 남으면 그 뒤 줄은 잠정으로 남습니다. 확정 조정의 평단 이동은 병합·일부 매도가 끼면 근사입니다(현금은 정확).",
                "종가·시가는 KRX 정규장 단일가 기준이고 NXT·애프터마켓(16~20시) 체결은 반영하지 않습니다 — 예외: 1분봉을 못 받은 날의 "
                        + "시가 체결과 G2 미통과 때의 잠정 평가는 토스 통합가('KRX+NXT 통합가')이고 금융위 확정 때 고칩니다.",
                "G2 미통과 기간의 잠정 순자산은 주식(KRX+NXT 통합가)과 ETF(KRX 종가)의 시각이 섞입니다 — 확정 때 금융위 값으로 다시 씁니다.",
                "한국 스탑은 다음 거래일 시가에 체결합니다(갭 손실 가능, 체결 때 확정 종가로 다시 판정) — 미국은 걸린 관측치에서 바로 "
                        + "체결합니다. 한국 최고가는 금융위 확정 종가로만 올라 하루 늦게 따라가고, 금융위 값이 아직 없을 때의 스탑은 잠정 "
                        + "판정대로 집행합니다.",
                "미국·한국 계좌는 출발일·비용 모형·체결 시점·스탑 집행·통화가 달라 수익률을 서로 비교하지 않습니다.",
                "ETF는 금융위 증권상품시세로 확정하고, 그 값이 없는 체결은 '금융위 확정 미보정'으로 남습니다. 배당·분배금·ETF 소득세는 "
                        + "반영하지 않습니다.",
                "분할·병합 밖의 기업행위(인적분할·유무상증자 권리·합병·상장폐지)는 자동 반영하지 않습니다 — '기업행위 확인 필요' 배지를 "
                        + "달고, 그동안 평가는 마지막 확정가입니다.",
                "수수료 " + bp(costs.commissionBp()) + "bp는 가정이고, 세율은 " + costs.tax().effectiveFrom() + " 시행 기준(설정값), 슬리피지 "
                        + bp(settings.slippageBp()) + "bp는 체결가가 아니라 비용 칸입니다(실제 체결가는 단일가 그대로) — 실제 증권사와 다를 수 "
                        + "있습니다.",
                "규칙 계좌 결과는 종목 신호와 주식 노출(후보가 모자란 만큼 153130)이 섞인 값입니다 — 노출 맞춘 참고선과 함께 보세요.",
                "규칙 유니버스는 코스피 시총 상위 100 보통주(코스닥 없음)입니다. 수급은 토스증권 자료(NXT 체결 포함 여부 미확인)이고 수급 "
                        + "이력은 수집을 시작한 뒤부터입니다. Claude 패킷의 국면은 전날 밤 판정입니다.",
                "규칙 계좌의 금융업(부채비율 상한을 보지 않음)은 DART 업종으로 만든 코드 표 " + KrFinancialSector.table().size() + "곳입니다(판 "
                        + KrFinancialSector.VERSION + ") — 표 밖의 금융사(그 뒤 상장·업종이 바뀐 회사 포함)는 표를 고칠 때까지 비금융으로 "
                        + "보고(상한 적용), '유동자산' 계정이 없으면 빠진 사유에 '금융업 코드 표 확인 필요'를 보입니다.",
                "가격 이력은 토스 수정주가 1년 백필(통합가)·금융위 400일이라 장기 통계는 표본 부족입니다. 규칙 계좌 백테스트는 수급 이력이 "
                        + "쌓인 뒤입니다.",
                "U를 벗어난 지 400일이 지난 보유는 한국 수집 범위에서 빠져 시가 체결(매도 포함)·스탑 감지를 받지 못하고, 평가는 마지막 "
                        + "가격에 '가격 없음' 배지로 묶입니다(그 종목 매도 주문은 기준일 + 3거래일에 만료).");
    }

    /** bp 숫자 — 소수 끝 0을 뗀 글자(1.5 → "1.5", 5.0 → "5"). */
    private static String bp(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    // ------------------------------------------------------------------ 개요·상태
    /** GET /api/paper/overview — {@link #overview(PaperMarket)}의 미국 판. */
    public Map<String, Object> overview() {
        return overview(UsPaperMarket.INSTANCE);
    }

    /**
     * GET /api/paper/overview?market= (2단계 명세 §4-16, F1) — 시장 값이 없으면(null) 미국 판({@link #overview()}와 같은 응답), US·KR이면 그 시장
     * ({@link #overview(PaperMarket)}), 그 밖은 400({@link PaperMarkets#requested}).
     */
    public Map<String, Object> overview(String market) {
        return overview(markets.requested(market));
    }

    /**
     * 그 시장의 개요(클래스 설명의 시장 문맥). 미국 밖 시장은 {@code available} 뒤에 {@code market}·{@code currency}·{@code dormantReason}(그 시장
     * 정기 작업이 쉬는 사유 — 한국 출발일·한국 계좌가 갖춰지지 않음, 돌면 null)을 싣고, 출발일은 그 시장 배포 설정(한국
     * {@code dashboard.paper.kr.start-date}, 없으면 null), 작업 기록은 그 시장 것만({@link PaperMarket#jobPrefix})입니다. 미국 응답은 이 칸들이
     * 없는 그대로입니다.
     */
    Map<String, Object> overview(PaperMarket requested) {
        if (!ready()) {
            return notReady();
        }
        // 이 조회의 시장 문맥 — 통계 표본·관측치 확정 판정이 같은 달력 한 벌(PaperMarkets#open), 쉬는 시장도 엶(PaperMarkets#scope).
        PaperMarkets.Scope scope = markets.scope(requested, config);
        MarketRun market = scope.run();
        boolean us = usOnly(market);
        List<Book> books = sortedBooks(market);
        Set<String> codes = new HashSet<>();
        books.forEach(book -> codes.add(book.code()));
        List<NavRow> allNav = store.navSeriesAll();
        Map<String, List<NavRow>> navByBook = new HashMap<>();
        allNav.stream().filter(row -> codes.contains(row.bookCode()))
                .forEach(row -> navByBook.computeIfAbsent(row.bookCode(), key -> new ArrayList<>()).add(row));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        if (!us) {
            putMarket(out, market, scope.dormantReason());
        }
        out.put("initialized", initialized(market, books));
        out.put("pendingBackfill", pendingBackfill(books));
        out.put("startDate", startDate(market));
        List<Map<String, Object>> summaries = new ArrayList<>();
        for (Book book : books) {
            summaries.add(summary(market, book, navByBook));
        }
        out.put("books", summaries);
        out.put("navSeries", navSeries(books, navByBook));
        out.put("quotes", quotesSummary(market));
        out.put("selection", us ? latestSelection() : null);
        // OS 게이트 지표(참고 — 구속하지 않음, D7·D19): 결정 작업이 거래일마다 남긴 가장 최근 줄. 없으면 null.
        out.put("gate", us ? store.recentGate(1).stream().findFirst().map(PaperGate::view).orElse(null) : null);
        out.put("claudeExposureSeries", claudeExposureSeries(market,
                navByBook.getOrDefault(market.claudeBook(), List.of())));
        out.put("frameworkBoundaries", frameworkBoundaries(market));
        if (korea(market)) {
            // 노출 맞춘 참고선(K40) — 한국 응답에만(미국 응답에는 칸이 없음), 규칙 계좌 출발 전이면 null.
            out.put("exposureReference", exposureReference(market, books, navByBook));
        }
        out.put("limits", us ? limits() : korea(market) ? krLimits(market) : List.of());
        out.put("jobs", jobs(market, OVERVIEW_JOBS, PaperExecutionAuditJob.JOB));
        return out;
    }

    /** 미국 전용 칸(13F 선정·게이트 지표·한계 문구·출발일·초기 현금)을 싣는 시장인가 — 미국 묶음 그 자체일 때만(클래스 설명). */
    private static boolean usOnly(PaperMarket market) {
        return market.definition() == UsPaperMarket.INSTANCE;
    }

    /** 미국 밖 시장 응답의 머리 칸 — 시장·장부 통화·정기 작업이 쉬는 사유(돌면 null). 미국 응답에는 싣지 않습니다(옛 응답 그대로). */
    private static void putMarket(Map<String, Object> out, PaperMarket market, String dormantReason) {
        out.put("market", market.code());
        out.put("currency", market.currency());
        out.put("dormantReason", dormantReason);
    }

    /** 한국 책 묶음 그 자체인가 — 한국 배포 설정(출발일·초기 현금)·{@code kr.*} 설정 키를 싣는 시장(시험용 한국 묶음은 아님). */
    private static boolean korea(PaperMarket market) {
        return market.definition() == KrPaperMarket.INSTANCE;
    }

    /** 그 시장의 출발일(배포 설정) — 미국 {@code dashboard.paper.start-date}, 한국 {@code dashboard.paper.kr.start-date}(비었으면 null). */
    private String startDate(PaperMarket market) {
        if (usOnly(market)) {
            return config.startDate().toString();
        }
        return korea(market) && config.krStartDate() != null ? config.krStartDate().toString() : null;
    }

    /** 그 시장 계좌마다 시작 현금(배포 설정) — 미국 달러(소수 2자리), 한국 원(정수). 그 밖 시장은 null. */
    private Object initialCash(PaperMarket market) {
        if (usOnly(market)) {
            return round2(config.initialCash());
        }
        return korea(market) ? config.krInitialCash().longValueExact() : null;
    }

    // ------------------------------------------------------------------ 결정
    /**
     * GET /api/paper/decisions?book=&limit= (1–500, 최근 순). 결정을 내는 책은 시장마다 규칙·Claude 책뿐입니다(미국 rules·claude·claude2 —
     * 아는 시장 순서대로, 시장 안에서는 규칙 → 기본 Claude 계좌 → 그 밖의 Claude 계좌 정의 순).
     */
    public Map<String, Object> decisions(String book, int limit) {
        if (!ready()) {
            return notReady();
        }
        Set<String> deciding = new LinkedHashSet<>();
        markets.all().forEach(market -> {
            deciding.add(market.rulesBook());
            deciding.add(market.claudeBook());
            // 그 시장의 다른 Claude 계좌(미국 계좌2 — ADR 0022)도 결정을 냅니다.
            market.books().stream().filter(d -> PaperBooks.KIND_CLAUDE.equals(d.kind()))
                    .forEach(d -> deciding.add(d.code()));
        });
        String code = Params.oneOf("book", book, List.copyOf(deciding));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PaperStore.DecisionSummary d : store.decisions(code, Params.clamp(limit, 1, MAX_LIMIT))) {
            rows.add(decisionRow(d.id(), d.bookCode(), d.asOfTradingDate(), d.kind(), d.status(), d.decidedAt(),
                    d.model(), d.frameworkVersion(), d.settingsVersion(), d.selectionAsOf(), d.targetExposurePct(),
                    d.summary(), d.orderCount(), d.rejectedCount(), d.pricesFinal(), d.error()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("decisions", rows);
        return out;
    }

    /**
     * GET /api/paper/decisions/{id} — 결정 한 건의 전체 기록(패킷·응답·사용량)과 그 결정이 낸 주문, 판단 글의 숫자 대조({@link DecisionFigures} — 읽을 때
     * 계산하고 저장하지 않음, 견줄 수 없으면 null).
     *
     * @throws InvalidRequestException 없는 결정 번호(404가 아니라 400 — 책 코드와 같은 규칙)
     */
    public Map<String, Object> decision(long id) {
        if (!ready()) {
            return notReady();
        }
        PaperStore.Decision d = store.decision(id).orElseThrow(() -> new InvalidRequestException(
                "없는 결정입니다: " + id));
        List<Order> orders = store.ordersByDecision(id);
        Map<String, Object> detail = decisionSummary(d, orders);
        detail.put("packet", d.packet());
        detail.put("packetHash", d.packetHash());
        detail.put("response", d.response());
        detail.put("usage", d.usage());
        detail.put("noteIds", d.noteIds());
        detail.put("latencyMs", d.latencyMs());
        detail.put("retryCount", d.retryCount());
        // Claude 책: 모델이 보낸 원문(형식 오류일 때 무엇이 왔는지)과 목표 노출·주문의 어긋남(결정 표에 열이 없어 응답에서).
        detail.put("responseRaw", d.responseRaw());
        JsonNode mismatch = Json.child(d.response(), "exposureMismatch");
        detail.put("exposureMismatch", mismatch != null && mismatch.isBoolean() ? mismatch.asBoolean() : null);
        if (PaperBooks.CLAUDE2.equals(d.bookCode())) {
            // 계좌2(계좌2 명세 §9-1·§13-1) — 계좌 비의존 섹션이 같았던 계좌1 결정 번호와 그 섹션 해시(응답에서, 없으면 null). 계좌1 결정 한 건은 칸 없음.
            JsonNode sharedWith = Json.child(d.response(), "sharedWith");
            detail.put("sharedWith", sharedWith != null && sharedWith.isNumber() ? sharedWith.asLong() : null);
            detail.put("marketSectionsSha256", Json.asText(d.response(), "marketSectionsSha256"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("decision", detail);
        out.put("orders", orders.stream().map(PaperQueryService::orderRow).toList());
        out.put("figureCheck", DecisionFigures.view(store, d));
        return out;
    }

    /** 결정 요약 한 줄(목록과 같은 모양) — 버튼 응답(수동 결정·시작)이 방금 낸 결정을 그릴 때. */
    public Map<String, Object> decisionSummary(PaperStore.Decision d) {
        return decisionSummary(d, store.ordersByDecision(d.id()));
    }

    private static Map<String, Object> decisionSummary(PaperStore.Decision d, List<Order> orders) {
        int rejected = (int) orders.stream().filter(o -> "REJECTED".equals(o.status())).count();
        return decisionRow(d.id(), d.bookCode(), d.asOfTradingDate(), d.kind(), d.status(), d.decidedAt(), d.model(),
                d.frameworkVersion(), d.settingsVersion(), d.selectionAsOf(), d.targetExposurePct(),
                Json.asText(d.response(), "summary"), orders.size(), rejected, d.pricesFinal(), d.error());
    }

    private static Map<String, Object> decisionRow(long id, String book, LocalDate asOf, String kind, String status,
                                                   Instant decidedAt, String model, Integer frameworkVersion,
                                                   int settingsVersion, LocalDate selectionAsOf,
                                                   Double targetExposurePct, String summary, int orderCount,
                                                   int rejectedCount, boolean pricesFinal, String error) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("book", book);
        row.put("asOfTradingDate", text(asOf));
        row.put("kind", kind);
        row.put("status", status);
        row.put("decidedAtKst", stamp(decidedAt));
        row.put("model", model);
        row.put("frameworkVersion", frameworkVersion);
        row.put("settingsVersion", settingsVersion);
        row.put("selectionAsOf", text(selectionAsOf));
        row.put("targetExposurePct", round2(targetExposurePct));
        row.put("summary", summary);
        row.put("orderCount", orderCount);
        row.put("rejectedCount", rejectedCount);
        row.put("pricesFinal", pricesFinal);
        row.put("error", error);
        return row;
    }

    /** 체결 행(체결 목록과 같은 모양) — 시작(사후 체결) 응답이 방금 낸 체결을 그릴 때. */
    public List<Map<String, Object>> fillRows(List<Fill> fills) {
        return fills.stream().map(PaperQueryService::fillRow).toList();
    }

    /** GET /api/paper/status — {@link #status(PaperMarket)}의 미국 판. */
    public Map<String, Object> status() {
        return status(UsPaperMarket.INSTANCE);
    }

    /**
     * GET /api/paper/status?market= (2단계 명세 §4-16, F1) — 시장 값이 없으면(null) 미국 판({@link #status()}와 같은 응답), US·KR이면 그 시장,
     * 그 밖은 400({@link PaperMarkets#requested}).
     */
    public Map<String, Object> status(String market) {
        return status(markets.requested(market));
    }

    /**
     * GET /api/paper/names?market= — 종목 이름 표(사용자 결정 2026-11-02 — 한국 화면에 종목 코드 대신 기업명, {@link PaperMarketData#krNames}) →
     * {@code {available, market, names:{코드: 이름}, count, source}}. 미국은 티커가 곧 표시 이름이라 빈 표입니다. 저장본은 조용히 읽습니다.
     */
    public Map<String, Object> names(String market) {
        PaperMarket requested = markets.requested(market);
        Map<String, String> names = requested == KrPaperMarket.INSTANCE ? reader.quietly(marketData::krNames) : Map.of();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("market", requested.code());
        out.put("names", names == null ? Map.of() : names);
        out.put("count", names == null ? 0 : names.size());
        out.put("source", requested == KrPaperMarket.INSTANCE ? "토스 종목 상태(paper.kr.quotes) · 금융위 유니버스(kr_paper_universe)" : null);
        return out;
    }

    /**
     * 그 시장의 상태 — 초기화 판정·관측치·출발일·초기 현금·작업 기록은 그 시장 것, 호출 사용량(상한 공유)은 시장과 상관없이 하나. 미국 밖 시장은
     * {@link #overview(PaperMarket)}처럼 머리 칸({@code market}·{@code currency}·{@code dormantReason})을 싣고, 설정 판·기본값으로 읽은 키는 그 조회
     * 실행이 읽은 설정 행의 그 시장 키(한국 {@code kr.*} — 설정 화면의 한국 읽기와 같은 목록, {@link PaperSettingsService#krFallbacks}), 미국 수집
     * 상태 넷({@code fundamentals}·{@code calendar}·{@code news}·{@code earnings} — 미국 패킷의 자료)은 null입니다. 한국은 그 뒤에 한국 수집 상태
     * 요약 {@code collection}({@link KrCollectionStatus}, 2단계 명세 §9 x4)을 싣습니다.
     */
    Map<String, Object> status(PaperMarket requested) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!ready()) {
            out.putAll(notReady());
            out.put("schemaReady", false);
            out.put("enabled", config.enabled());
            return out;
        }
        PaperMarkets.Scope scope = markets.scope(requested, config);
        MarketRun market = scope.run();
        boolean us = usOnly(market);
        out.put("available", true);
        if (!us) {
            putMarket(out, market, scope.dormantReason());
        }
        out.put("schemaReady", true);
        out.put("initialized", initialized(market, sortedBooks(market)));
        out.put("enabled", config.enabled());
        out.put("startDate", startDate(market));
        out.put("initialCash", initialCash(market));
        out.put("quotes", quotesSummary(market));
        out.put("jobs", jobs(market, STATUS_JOBS, null));
        if (us) {
            PaperSettingsService.Current current = settings.current();
            out.put("settingsVersion", current.version());
            // 장부 키와 섞기 키(blend.*)·규칙 책 묶음(rules.*) — 둘 다 단계 2 전 설정 행에는 없음 — 를 함께, 어느 키를 기본값으로
            // 읽고 있는지 화면이 한 곳에서 보게.
            List<String> fallbacks = new ArrayList<>(current.settings().fallbacks());
            fallbacks.addAll(current.settings().blend().fallbacks());
            fallbacks.addAll(current.settings().rules().fallbacks());
            // 미국 체결 비용(commissionBp·regFees.* — ADR 0030) — 이 키가 생기기 전 행은 기본 비율로 읽음.
            fallbacks.addAll(current.settings().usCosts().fallbacks());
            // 계좌1 장중 확인(claude.checkpoint·claude.checkpointAtEt) — 손으로 고친 행의 범위 밖 시각을 작업이 12:00 ET로 읽는 것도(QA-182).
            market.settingsRow().ifPresent(row -> fallbacks.addAll(Claude1Checkpoint.from(row.body()).fallbacks()));
            out.put("settingsFallbacks", fallbacks);
        } else {
            out.put("settingsVersion", market.settingsVersion());
            out.put("settingsFallbacks", korea(market)
                    ? market.settingsRow().map(row -> PaperSettingsService.krFallbacks(row.body())).orElse(List.of())
                    : List.of());
        }
        out.put("apiUsage", apiUsage());
        out.put("fundamentals", us ? fundamentalsStatus() : null);
        out.put("calendar", us ? calendarStatus() : null);
        out.put("news", us ? newsStatus() : null);
        out.put("earnings", us ? earningsStatus() : null);
        if (korea(market)) {
            // 한국 수집 상태 요약(x4 — 사용자 결정 2026-10-29): 저장본·최신 기준일만 읽음(수집 유발 없음), 미국 응답에는 이 칸이 없음.
            out.put("collection", KrCollectionStatus.view(reader, marketData, market, clock.instant()));
            // 한국 Claude 계좌2 장중 확인(단계 2b — 명세 2026-11-02 §10) — 한국 응답에만(미국 응답 글자 그대로).
            out.put(PaperBooks.KR_CLAUDE2, krClaude2Status(market));
        }
        if (us) {
            // 미국 Claude 계좌2(계좌2 명세 §13-1) — 미국 응답에만(한국 응답 글자 그대로).
            out.put(PaperBooks.CLAUDE2, claude2Status(market));
        }
        if (us || korea(market)) {
            // 자유 시점 판의 장중 판단(ADR 0027 결정 3) — 그 시장의 스위치가 하나라도 켜져 있거나 계획 행이 있을 때만(없으면 응답이 그대로).
            Map<String, Object> intraday = intradayStatus(market);
            if (intraday != null) {
                out.put("intraday", intraday);
            }
            // 장중 스탑 감시(ADR 0032) — 스위치가 SHADOW·ON이거나 이 프로세스의 감시 작업이 그 시장을 본 상태가 있을 때만(꺼진 응답은 그대로).
            Map<String, Object> watch = stopWatchStatus(market);
            if (watch != null) {
                out.put("stopWatch", watch);
            }
        }
        return out;
    }

    /**
     * 장중 스탑 감시 묶음(ADR 0032 — 감시 작업 살아 있음 신호, {@link StopWatchStatus}) — {@code {mode(설정의 지금 값), session, sinceKst(이 프로세스가 그
     * 세션 상태를 연 시각), lastCycleAtKst, lastSkipped, lastJudgedGrid(그 시장 현지 'HH:MM'), lastJudgedAtKst, snapshot:{collectedAtKst, ageSeconds}|null,
     * counts:{cyclesJudged, gridsJudged, tickersJudged, stops, wouldStops, guarded}|null}}. 작업이 이 프로세스에서 그 시장을 본 적이 없으면(로컬·재기동 직후)
     * 작업 칸은 null입니다(0으로 채우지 않음). 스위치가 꺼졌고 그런 상태도 없으면 null(칸을 넣지 않음).
     */
    private Map<String, Object> stopWatchStatus(MarketRun market) {
        StopWatchMode mode = StopWatchMode.of(market.settingsBody(), korea(market));
        StopWatchStatus.View view = stopWatch.view(market.code()).orElse(null);
        if (!mode.watching() && view == null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode.name());
        out.put("session", view == null || view.session() == null ? null : view.session().toString());
        out.put("sinceKst", view == null || view.sessionOpenedAt() == null ? null : stamp(view.sessionOpenedAt()));
        out.put("lastCycleAtKst", view == null || view.lastCycleAt() == null ? null : stamp(view.lastCycleAt()));
        out.put("lastSkipped", view == null ? null : view.lastSkipped());
        out.put("lastJudgedGrid", view == null || view.lastJudgedGrid() == null ? null
                : FreeTiming.label(view.lastJudgedGrid().atZone(market.calendar().zone()).toLocalTime()));
        out.put("lastJudgedAtKst", view == null || view.lastJudgedAt() == null ? null : stamp(view.lastJudgedAt()));
        if (view == null || view.snapshotCollectedAt() == null) {
            out.put("snapshot", null);
        } else {
            Map<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("collectedAtKst", stamp(view.snapshotCollectedAt()));
            snapshot.put("ageSeconds", Math.max(0, Duration.between(view.snapshotCollectedAt(), clock.instant()).getSeconds()));
            out.put("snapshot", snapshot);
        }
        if (view == null) {
            out.put("counts", null);
        } else {
            Map<String, Object> counts = new LinkedHashMap<>();
            counts.put("cyclesJudged", view.cyclesJudged());
            counts.put("gridsJudged", view.gridsJudged());
            counts.put("tickersJudged", view.tickersJudged());
            counts.put("stops", view.stops());
            counts.put("wouldStops", view.wouldStops());
            counts.put("guarded", view.guarded());
            out.put("counts", counts);
        }
        return out;
    }

    /**
     * 자유 시점 판의 장중 판단 묶음(ADR 0027 결정 3·ADR 0031) — {@code {session, maxPerSession, minPerSession(보장 — 0이면 꺼짐), events(사건 당김
     * 스위치), books:[{book, freeTiming, plans:[{slot, at(그 시장 현지 시각 'HH:MM'), feed, watch, question, manual, status, reason, decisionId,
     * lagSeconds, calledAtKst, origin(RESERVED·NEXT·MANUAL·GUARANTEE·EVENT), trigger(사건 — 없으면 null)}]}]}}. {@code session}은 지금 진행 중이거나 다음인
     * 세션, 계좌는 그 시장의 Claude 계좌 가운데 스위치가 켜져 있거나 그 세션의 계획 행이 있는 것만입니다. 그런 계좌가 없으면 null(칸을 넣지 않음 —
     * 스위치가 꺼진 응답은 이 묶음이 생기기 전과 같음). 달력이 그 해를 모르면 세션은 null이고 계획은 빈 목록입니다.
     */
    private Map<String, Object> intradayStatus(MarketRun market) {
        boolean kr = korea(market);
        FreeTimingSettings free = FreeTimingSettings.from(market.settingsBody());
        IntradayPolicy policy = IntradayPolicy.from(market.settingsBody());
        LocalDate session;
        try {
            session = market.calendar().nextTradingDay(market.calendar().lastCompletedSession(clock.instant()));
        } catch (com.macrodash.analytics.CalendarUnavailableException e) {
            session = null;
        }
        List<Map<String, Object>> books = new ArrayList<>();
        int max = 0;
        for (String code : kr ? PaperKrIntradayJob.BOOKS : PaperIntradayJob.BOOKS) {
            max = free.intradayMax(code);
            List<PaperStore.IntradayPlan> plans = session == null ? List.of() : store.intradayPlans(code, session);
            if (!free.on(code) && plans.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (PaperStore.IntradayPlan p : plans) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("slot", p.slot());
                row.put("at", FreeTiming.label(p.atLocal()));
                row.put("feed", p.feed());
                row.put("watch", p.watch());
                row.put("question", p.question());
                row.put("manual", p.manual());
                row.put("status", p.status());
                row.put("reason", p.reason());
                row.put("decisionId", p.intradayDecisionId());
                row.put("lagSeconds", p.lagSeconds());
                row.put("calledAtKst", p.calledAt() == null ? null : stamp(p.calledAt()));
                row.put("origin", p.origin());
                row.put("trigger", p.trigger());
                rows.add(row);
            }
            Map<String, Object> book = new LinkedHashMap<>();
            book.put("book", code);
            book.put("freeTiming", free.on(code));
            book.put("plans", rows);
            books.add(book);
        }
        if (books.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", session == null ? null : session.toString());
        out.put("maxPerSession", max);
        List<String> codes = kr ? PaperKrIntradayJob.BOOKS : PaperIntradayJob.BOOKS;
        out.put("minPerSession", policy.minPerSession(codes.get(0)));
        out.put("events", policy.events(codes.get(0)));
        out.put("books", books);
        return out;
    }

    /**
     * 미국 Claude 계좌2 묶음(계좌2 명세 §13-1, ADR 0022) — {@code {book, status, startedOn, enabled, nextDecision:{tradingDate, atKst, atEt, cutoffKst,
     * cutoffEt}, cycle:{tradingDate, calls, cap}, bars, chainReady, checkpoint}}(장중 확인 {@code checkpoint} — 단계 2, {@link #checkpointStatus}). 다음 결정은 마감이 끝난 최근 세션 d의 계좌2 정기·출발 행이 아직 없으면 d, 있으면 d 다음 거래일의
     * 결정 시각(설정 {@code decisionTimeKst} — 계좌1과 같은 시각)이고, 컷오프는 그 결정의 목표 세션 09:00 ET(§5-1 ⑤)입니다 — 계좌2가 꺼졌거나 시작
     * 전이어도 그 창의 시각입니다(켜면 그때 냄). 이번 결정 주기 호출 수는 d의 계좌2 정기·출발·장중 확인 행(1 + 재시도 수 — {@link ClaudeBookService#claude2CallsInCycle})
     * 이고 상한은 {@code claude2.maxCallsPerCycle}. {@code bars}는 지금이 미국 정규장일 때만 1분봉 저장본의 받은 시각·나이·지연({@link ExecutionAudit#lagSeconds}
     * — SPY 기준, 모르면 null), 정규장 밖은 null(그때 값은 지연이 아니라 장이 닫힌 시간). 계좌2가 없으면(초기화 전) {@code status}·{@code startedOn}은 null.
     * {@code chainReady}는 지금 관측치 저장본의 사슬 고리가 실행 감사 작업 기록에 있나 — 계좌2 출발(정기·수동)은 그때만 나가므로(리뷰 F2 ⓑ, 결정 작업과 같은
     * 판정 {@link PaperExecutionAuditJob#chainNotReady}) 화면이 '계좌2 시작'을 미리 닫고 까닭을 적게 합니다(저장본이 없으면 false).
     * 저장본은 수집 요청 없이 읽기만 합니다.
     */
    private Map<String, Object> claude2Status(MarketRun market) {
        Instant now = clock.instant();
        TradingCalendar calendar = market.calendar();
        Optional<Book> book = store.book(PaperBooks.CLAUDE2);
        Claude2Settings book2 = Claude2Settings.from(market.settingsBody());
        LocalDate d = calendar.lastCompletedSession(now);
        boolean decided = store.decisionFor(PaperBooks.CLAUDE2, d, RuleBookService.SCHEDULED).isPresent()
                || store.decisionFor(PaperBooks.CLAUDE2, d, RuleBookService.INITIAL).isPresent();
        LocalDate next = decided ? calendar.nextTradingDay(d) : d;
        Instant at = market.decisionInstant(next, PaperDecisionJob.times(market, market.settingsBody()).decision());
        Instant cutoff = ClaudeBookService.claude2Cutoff(calendar, next);
        Map<String, Object> nextDecision = new LinkedHashMap<>();
        nextDecision.put("tradingDate", next.toString());
        nextDecision.put("atKst", stamp(at));
        nextDecision.put("atEt", etStamp(at, calendar));
        nextDecision.put("cutoffKst", stamp(cutoff));
        nextDecision.put("cutoffEt", etStamp(cutoff, calendar));
        Map<String, Object> cycle = new LinkedHashMap<>();
        cycle.put("tradingDate", d.toString());
        cycle.put("calls", ClaudeBookService.claude2CallsInCycle(store, d));
        cycle.put("cap", book2.maxCallsPerCycle());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("book", PaperBooks.CLAUDE2);
        out.put("status", book.map(Book::status).orElse(null));
        out.put("startedOn", book.map(b -> text(b.startedOn())).orElse(null));
        out.put("enabled", book2.enabled());
        out.put("nextDecision", nextDecision);
        out.put("cycle", cycle);
        out.put("bars", inRegularSession(now, calendar) ? barsView(now, calendar) : null);
        Optional<Quotes> quotes = reader.quietly(() -> marketData.quotes(market));
        out.put("chainReady", PaperExecutionAuditJob.chainNotReady(store, quotes.map(Quotes::collectedAt).orElse(null), now) == null);
        out.put("checkpoint", checkpointStatus(now, calendar, book2));
        return out;
    }

    /**
     * 계좌2 장중 확인 묶음(단계 2 — 계좌2 명세 §5-2·§13-1) — 늘 같은 모양 {@code {enabled, session, today, watch}}. {@code enabled}는 설정
     * {@code claude2.enabled}와 {@code claude2.checkpoints}가 모두 켜졌는가(작업이 부르는 조건 — 하나라도 꺼지면 PLANNED 행은 창 뒤
     * CHECKPOINTS_OFF, 리뷰 N2), {@code session}은 지금 진행 중이거나 다음인 미국 세션(마감이 끝난 최근 세션의 다음 거래일 — 아침 결정이 계획하는
     * 그 E), {@code today}는 그 세션의 장중 확인 행({@code paper_checkpoints} — 계획 행이 없으면 null, 꺼져 있어도 남은 PLANNED 행은 그대로 보임 —
     * 작업이 창 뒤 CHECKPOINTS_OFF로 둠), {@code watch}는 지금이 미국 정규장이고 그 행이 MINUTE이며 감시 저장본이 그 확인(계좌·세션·시각)의 것일
     * 때만 받은 시각·나이·지연(저장본의 {@code lagSeconds} — 모르면 null), 그 밖은 null(다른 확인의 저장본·지연을 오늘 줄에 붙이지 않음 — 리뷰 N1).
     * 저장본은 수집 요청 없이 읽기만 합니다.
     */
    private Map<String, Object> checkpointStatus(Instant now, TradingCalendar calendar, Claude2Settings book2) {
        LocalDate session = calendar.nextTradingDay(calendar.lastCompletedSession(now));
        Optional<PaperStore.Checkpoint> today = store.checkpoint(PaperBooks.CLAUDE2, session);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", book2.enabled() && book2.checkpoints());
        out.put("session", session.toString());
        out.put("today", today.map(c -> checkpointToday(c, calendar)).orElse(null));
        out.put("watch", inRegularSession(now, calendar)
                ? today.filter(c -> ExecutionSection.FEED_MINUTE.equals(c.feed())).map(c -> watchView(now, c)).orElse(null)
                : null);
        return out;
    }

    /**
     * 한국 Claude 계좌2 묶음(단계 2b) — {@code {book, status, startedOn, checkpoint:{enabled, session, today, watch}}}. 장중 확인 묶음은 미국
     * {@link #checkpointStatus}와 같은 모양이고, {@code enabled}는 설정 {@code kr.claude2.checkpoints}, {@code session}은 지금 진행 중이거나 다음인 KR 세션,
     * {@code today.atEt}는 늘 null(서울 시각만 — {@code atKst}), {@code watch}는 지금이 KR 정규장이고 감시 저장본이 그 확인의 것일 때만입니다. 달력이
     * 그 해 공휴일을 모르면 세션·오늘 행·감시는 null입니다(짐작하지 않음). 저장본은 수집 요청 없이 읽기만 합니다.
     */
    private Map<String, Object> krClaude2Status(MarketRun market) {
        Instant now = clock.instant();
        TradingCalendar calendar = market.calendar();
        Optional<Book> book = store.book(PaperBooks.KR_CLAUDE2);
        LocalDate session;
        boolean regular;
        try {
            session = calendar.nextTradingDay(calendar.lastCompletedSession(now));
            regular = inRegularSession(now, calendar);
        } catch (com.macrodash.analytics.CalendarUnavailableException e) {
            // 공휴일 목록이 없는 해 — 세션을 짐작하지 않고 모름(null)으로(한국 수집 상태와 같은 규칙).
            session = null;
            regular = false;
        }
        Optional<PaperStore.Checkpoint> today = session == null ? Optional.empty() : store.checkpoint(PaperBooks.KR_CLAUDE2, session);
        Map<String, Object> checkpoint = new LinkedHashMap<>();
        checkpoint.put("enabled", Claude2Settings.krCheckpoints(market.settingsBody()));
        checkpoint.put("session", session == null ? null : session.toString());
        checkpoint.put("today", today.map(c -> {
            Map<String, Object> row = checkpointToday(c, calendar);
            row.put("atEt", null);
            return row;
        }).orElse(null));
        checkpoint.put("watch", regular ? today.map(c -> krWatchView(now, c)).orElse(null) : null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("book", PaperBooks.KR_CLAUDE2);
        out.put("status", book.map(Book::status).orElse(null));
        out.put("startedOn", book.map(b -> text(b.startedOn())).orElse(null));
        out.put("checkpoint", checkpoint);
        return out;
    }

    /** 한국 감시 저장본의 받은 시각·나이·지연 — 그 확인(계좌·세션·시각 {@code atKst})의 것이 아니면 null. */
    private Map<String, Object> krWatchView(Instant now, PaperStore.Checkpoint c) {
        Optional<Snapshot> found = reader.quietly(() -> marketData.watchKr());
        if (found.isEmpty() || found.get().collectedAt() == null || found.get().payload() == null) {
            return null;
        }
        Snapshot watch = found.get();
        if (!WatchIdentity.carries(watch.payload(), WatchIdentity.KR_AT, c.bookCode(), c.sessionDate(),
                KrTimedLadder.label(c.atLocal()), null)) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("collectedAtKst", stamp(watch.collectedAt()));
        out.put("ageSeconds", Math.max(0, Duration.between(watch.collectedAt(), now).getSeconds()));
        out.put("lagSeconds", integer(watch.payload(), "lagSeconds"));
        return out;
    }

    /** 장중 확인 행 하나 → 상태 응답의 {@code today}(확인 시각은 ET·KST 둘 다, 모르는 값은 null). */
    private static Map<String, Object> checkpointToday(PaperStore.Checkpoint c, TradingCalendar calendar) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", c.sessionDate().toString());
        out.put("atEt", CheckpointPacket.clock(c.atLocal()));
        out.put("atKst", stamp(c.sessionDate().atTime(c.atLocal()).atZone(calendar.zone()).toInstant()));
        out.put("feed", c.feed());
        out.put("watch", c.watch());
        out.put("status", c.status());
        out.put("reason", c.reason());
        out.put("decisionId", c.checkpointDecisionId());
        out.put("calledAtKst", c.calledAt() == null ? null : stamp(c.calledAt()));
        return out;
    }

    /**
     * 감시 저장본의 받은 시각·나이(초)·지연(초) — 저장본이 없거나 그 확인(계좌·세션·시각 — {@code PaperCheckpointJob.freshWatch}와 같은 대조)의
     * 것이 아니면 null(0으로 채우지 않음).
     */
    private Map<String, Object> watchView(Instant now, PaperStore.Checkpoint c) {
        Optional<Snapshot> found = marketData.watchUs();
        if (found.isEmpty() || found.get().collectedAt() == null || found.get().payload() == null) {
            return null;
        }
        Snapshot watch = found.get();
        if (!WatchIdentity.carries(watch.payload(), WatchIdentity.US_AT, c.bookCode(), c.sessionDate(),
                CheckpointPacket.clock(c.atLocal()), null)) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("collectedAtKst", stamp(watch.collectedAt()));
        out.put("ageSeconds", Math.max(0, Duration.between(watch.collectedAt(), now).getSeconds()));
        out.put("lagSeconds", integer(watch.payload(), "lagSeconds"));
        return out;
    }

    /**
     * 지금이 그 달력의 정규장(그 시장 날짜가 거래일이고 개장 ≤ 지금 &lt; 마감 — 미국 조기 폐장일은 13:00까지)인가. 승인 첫 효과 안내
     * ({@link FrameApprovalHint})도 같은 판정을 씁니다.
     */
    static boolean inRegularSession(Instant now, TradingCalendar calendar) {
        LocalDate today = now.atZone(calendar.zone()).toLocalDate();
        return calendar.isTradingDay(today) && !now.isBefore(calendar.openInstant(today))
                && now.isBefore(calendar.closeInstant(today));
    }

    /** 1분봉 저장본의 받은 시각·나이(초)·지연(초) — 저장본이 없거나 모양 판이 다르면 셋 다 null(0으로 채우지 않음). */
    private Map<String, Object> barsView(Instant now, TradingCalendar calendar) {
        UsTimedFills.Bars bars = UsTimedFills.Bars.of(marketData.barsUs());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("collectedAtKst", bars.present() ? stamp(bars.collectedAt()) : null);
        out.put("ageSeconds", bars.present() ? Math.max(0, Duration.between(bars.collectedAt(), now).getSeconds()) : null);
        out.put("lagSeconds", bars.present() ? ExecutionAudit.lagSeconds(bars.payload(), calendar) : null);
        return out;
    }

    /** 뉴욕 시각 표기 'yyyy-MM-dd HH:mm ET'. */
    private static String etStamp(Instant at, TradingCalendar calendar) {
        return java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", java.util.Locale.ROOT)
                .format(at.atZone(calendar.zone())) + " ET";
    }

    /**
     * 어닝 서프라이즈 수집 범위(2단계 C) — 수집기 상태 저장본 {@code us.earnings_surprise.status}의 요약
     * {@code {available, covered, universe, withEstimate4, generatedAtKst}}. covered = 저장된 분기 행이 하나라도 있는 종목 수,
     * universe = 대상(유니버스 주식 — ETF 제외, 실적 일정과 같은 범위) 수, withEstimate4 = 추정치가 있는 분기가 4개 이상 저장된 종목 수
     * (셋 다 수집기가 이번 응답이 아니라 저장된 행으로 셈), generatedAtKst = 저장본을 마지막으로 쓴 수집 시각(저장본의
     * {@code generatedAt}, 없으면 저장 시각). 한 종목도 받지 못한 실행·yfinance 내부 API가 바뀐 실행은 저장본을 쓰지 않으므로(수집기
     * 규칙 — 직전 저장본 유지) 그때는 시각이 멈춰 보입니다. 저장본이 없으면 숫자·시각은 null(0으로 채우지 않음). 수집 요청 없이
     * 저장본만 읽습니다(화면이 수집기를 깨우지 않게).
     */
    private Map<String, Object> earningsStatus() {
        Optional<Snapshot> found = reader.readStored(Datasets.SNAP_EARNINGS_SURPRISE_STATUS);
        JsonNode payload = found.map(Snapshot::payload).filter(JsonNode::isObject).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", payload != null);
        out.put("covered", payload == null ? null : integer(payload, "covered"));
        out.put("universe", payload == null ? null : integer(payload, "universe"));
        out.put("withEstimate4", payload == null ? null : integer(payload, "withEstimate4"));
        Instant generated = payload == null ? null : parseInstant(Json.asText(payload, "generatedAt"));
        if (generated == null && payload != null) {
            generated = found.get().collectedAt();
        }
        out.put("generatedAtKst", generated == null ? null : Kst.stamp(generated));
        return out;
    }

    /**
     * 사건 뉴스 수집 상태(2단계 B) — 수집기 상태 저장본 {@code news.headlines.status}의 요약
     * {@code {available, stored7d, lastFetchKst, feedsOk, feedsTotal, failedFeeds:[{feed, source, reason}]}}. stored7d = 보존 7일 안의
     * 헤드라인 수(거르기 전 — 패킷에 싣는 것은 그중 대상 종목·키워드에 걸린 것), lastFetchKst = 피드를 하나라도 받은 마지막 수집 시각
     * (저장본의 {@code generatedAt}, 없으면 저장 시각), feedsOk/feedsTotal = 지금 정상인 피드 수/전체, failedFeeds = 지금 실패 중인
     * 피드와 사유(둘 다 피드마다의 마지막 요청 기준 — 수집기가 때가 된 피드만 받음, ADR 0040). 받은 피드가 없는 수집은 generatedAt을
     * 바꾸지 않으므로(수집기 규칙 — 실패한 피드의 줄만 고침) 그때는 시각이 멈춰 보입니다.
     * 저장본이 없으면 숫자·시각은 null, 목록은 빈 목록이 아니라 null(0으로 채우지 않음). 수집 요청 없이 저장본만 읽습니다.
     */
    private Map<String, Object> newsStatus() {
        Optional<Snapshot> found = reader.readStored(Datasets.SNAP_NEWS_STATUS);
        JsonNode payload = found.map(Snapshot::payload).filter(JsonNode::isObject).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", payload != null);
        out.put("stored7d", payload == null ? null : integer(payload, "stored7d"));
        Instant fetched = payload == null ? null : parseInstant(Json.asText(payload, "generatedAt"));
        if (fetched == null && payload != null) {
            fetched = found.get().collectedAt();
        }
        out.put("lastFetchKst", fetched == null ? null : Kst.stamp(fetched));
        out.put("feedsOk", payload == null ? null : integer(payload, "feedsOk"));
        out.put("feedsTotal", payload == null ? null : integer(payload, "feedsTotal"));
        List<Map<String, Object>> failed = null;
        if (payload != null) {
            failed = new ArrayList<>();
            for (JsonNode f : Json.array(payload, "failedFeeds")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("feed", Json.asText(f, "feed"));
                row.put("source", Json.asText(f, "source"));
                row.put("reason", Json.asText(f, "reason"));
                failed.add(row);
            }
        }
        out.put("failedFeeds", failed);
        return out;
    }

    /** 정수 칸 — 없거나 정수가 아니면 null(0으로 채우지 않음). */
    private static Integer integer(JsonNode node, String field) {
        JsonNode v = Json.child(node, field);
        return v != null && v.isIntegralNumber() && v.canConvertToInt() ? v.intValue() : null;
    }

    /** ISO 시각(오프셋 포함, 수집기의 {@code datetime.isoformat()}). 없거나 읽을 수 없으면 null. */
    private static Instant parseInstant(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return java.time.OffsetDateTime.parse(text.strip()).toInstant();
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /**
     * 발표·실적 일정 수집 범위(2단계 A) — 수집기 저장본 {@code calendar.us_events}의 요약
     * {@code {available, macroCount, earningsCovered, universe, generatedAtKst, fredStatus}}. macroCount = 수집 창(앞으로 45일)의
     * 거시 일정 수(FOMC + FRED 발표일 — 패킷 창 10거래일보다 넓음), earningsCovered = 실적 일정을 받아 둔 종목 수, universe = 실적
     * 일정 대상(유니버스 주식 — ETF 제외) 수, fredStatus = FRED 부분 상태(ok·키 미설정·실패 — 키가 없어도 FOMC 상수는 macroCount에
     * 셈). 저장본이 없으면 숫자·시각·상태가 모두 null(0으로 채우지 않음). 수집 요청 없이 저장본만 읽습니다(화면이 수집기를 깨우지
     * 않게). 저장본 모양 읽기는 패킷과 같은 함수({@link CalendarSection#stored})라 두 곳이 같은 칸을 다르게 읽지 않습니다.
     */
    private Map<String, Object> calendarStatus() {
        Optional<Snapshot> found = reader.readStored(Datasets.SNAP_US_CALENDAR);
        CalendarWindow.Stored stored = CalendarSection.stored(found.map(Snapshot::payload).orElse(null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", stored != null);
        out.put("macroCount", stored == null ? null : stored.macroEvents().size());
        out.put("earningsCovered", stored == null ? null : stored.covered());
        out.put("universe", stored == null ? null : stored.universe());
        out.put("generatedAtKst", stored == null || found.get().collectedAt() == null ? null
                : Kst.stamp(found.get().collectedAt()));
        out.put("fredStatus", stored == null ? null : stored.fredStatus());
        return out;
    }

    /**
     * 재무 수집 범위(D28) — 수집기 상태 저장본 {@code us.fundamentals.status}의 요약
     * {@code {available, universe, mapped, covered, latestFetchKst, staleCompanies, note}}. universe = 유니버스(ETF 제외) 종목 수,
     * mapped = SEC CIK가 잡힌 수, covered = 상태 줄에 최신 공시일이 있는 회사 수(받았지만 companyfacts가 없는 회사·아직 못 받은 회사는
     * 빠짐 — 상태 줄 기준이라, 실패가 3일 넘게 이어져 오류만 남은 회사는 저장된 관측 행이 있어도 빠짐), latestFetchKst = 저장본을
     * 마지막으로 쓴 수집 시각, staleCompanies = 지금 이어받은 상태(isStale)인 회사 수(실패해 이전 값을 이어받은 뒤 아직 다시 받지
     * 못한 회사 — 그 뒤 실행에서 예산·시간 상한으로 시도하지 않은 회사도 들어가므로 '이번 실행의 실패 수'가 아님). 저장본이
     * 없으면 숫자는 모두 null(0으로 채우지 않음). 수집 요청 없이 저장본만 읽습니다(화면이 수집기를 깨우지 않게).
     */
    private Map<String, Object> fundamentalsStatus() {
        Optional<Snapshot> found = reader.readStored(Datasets.SNAP_US_FUNDAMENTALS_STATUS);
        JsonNode payload = found.map(Snapshot::payload).filter(JsonNode::isObject).orElse(null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", payload != null);
        if (payload == null) {
            out.put("universe", null);
            out.put("mapped", null);
            out.put("covered", null);
            out.put("latestFetchKst", null);
            out.put("staleCompanies", null);
            out.put("note", "재무 상태 저장본(" + Datasets.SNAP_US_FUNDAMENTALS_STATUS + ")이 아직 없습니다 — 수집기의 "
                    + "sec_fundamentals 태스크가 한 번 돌면 생깁니다.");
            return out;
        }
        Integer covered = null;
        Integer stale = null;
        JsonNode companies = Json.child(payload, "companies");
        if (companies != null && companies.isObject()) {
            int withFacts = 0;
            int carried = 0;
            for (Map.Entry<String, JsonNode> entry : companies.properties()) {
                JsonNode company = entry.getValue();
                if (Json.asText(company, "latestFiled") != null) {
                    withFacts++;
                }
                if (Json.asBoolean(company, "isStale")) {
                    carried++;
                }
            }
            covered = withFacts;
            stale = carried;
        }
        out.put("universe", count(payload, "universe"));
        out.put("mapped", count(payload, "mapped"));
        out.put("covered", covered);
        out.put("latestFetchKst", found.get().collectedAt() == null ? null : Kst.stamp(found.get().collectedAt()));
        out.put("staleCompanies", stale);
        // 예산은 설정(FUNDAMENTALS_FETCH_BUDGET)이라 저장본에 남은 값으로 적습니다 — 모르면 문장에서 뺍니다.
        Integer budget = count(payload, "budget");
        out.put("note", "SEC XBRL Company Facts — Claude 계좌 패킷(8b_fundamentals)에만 씁니다(규칙 계좌·검증기는 읽지 않음). "
                + (budget == null ? "" : "12시간마다 CIK " + budget + "건까지 받아 유니버스를 여러 번에 나눠 돕니다. ")
                + "실적 보도자료(8-K)는 들어오지 않습니다.");
        return out;
    }

    /** 저장본의 개수 칸 — 정수가 아니면 null. */
    private static Integer count(JsonNode payload, String field) {
        JsonNode value = Json.child(payload, field);
        return value != null && value.isIntegralNumber() ? value.asInt() : null;
    }

    /**
     * Claude 호출 사용량(명세 C8) — 오늘(KST)의 호출 수·상한·정기 작업 몫 예약·수동 호출 문턱(상한 − 예약)·토큰·추정 비용과 이달(KST) 누적. 추정 비용({@code estCostUsd})은 호출
     * 때의 설정 단가({@code pricing.*})로 낸 값의 합이고 {@code estimatedCalls}회만 셉니다(단가를 모르는 모델·토큰을 모르는 호출·단가
     * 도입(V11) 전 호출은 빠짐 — {@link PaperApiCalls}). 추정한 호출이 없으면 null(0달러로 채우지 않음), 늘 {@code isEstimated:true}.
     */
    private Map<String, Object> apiUsage() {
        LocalDate today = Kst.today(clock);
        JsonNode body = store.settings().map(PaperStore.SettingsRow::body).orElse(null);
        ClaudeBookService.ClaudeSettings claude = ClaudeBookService.ClaudeSettings.from(
                body == null ? settings.defaultsJson() : body);
        Optional<PaperStore.ApiUsage> day = store.apiUsage(today);
        Map<String, Object> todayView = new LinkedHashMap<>();
        todayView.put("day", today.toString());
        todayView.put("calls", day.map(PaperStore.ApiUsage::calls).orElse(0));
        todayView.put("cap", claude.dailyCallCap());
        // 수동 호출(미리보기·시작·수동 결정·프레임 제안·수동 복기)은 정기 작업 몫을 남긴 문턱까지(2단계 명세 §4-10) — 상한만 보이면 남은 몫을
        // 잘못 읽습니다(묶음 E 리뷰).
        todayView.put("scheduledReserve", claude.scheduledReserve());
        todayView.put("manualLimit", claude.callLimit(false));
        todayView.put("inputTokens", day.map(PaperStore.ApiUsage::inputTokens).orElse(0L));
        todayView.put("outputTokens", day.map(PaperStore.ApiUsage::outputTokens).orElse(0L));
        todayView.put("cacheReadTokens", day.map(PaperStore.ApiUsage::cacheReadTokens).orElse(0L));
        todayView.put("cacheWriteTokens", day.map(PaperStore.ApiUsage::cacheWriteTokens).orElse(0L));
        todayView.put("estCostUsd", round4(day.map(PaperStore.ApiUsage::estCostUsd).orElse(null)));
        todayView.put("estimatedCalls", day.map(PaperStore.ApiUsage::estCostCalls).orElse(0));
        todayView.put("isEstimated", true);
        YearMonth month = YearMonth.from(today);
        PaperStore.ApiUsageTotal total = store.apiUsageBetween(month.atDay(1), month.atEndOfMonth());
        Map<String, Object> monthView = new LinkedHashMap<>();
        monthView.put("month", month.toString());
        monthView.put("days", total.days());
        monthView.put("calls", total.calls());
        monthView.put("inputTokens", total.inputTokens());
        monthView.put("outputTokens", total.outputTokens());
        monthView.put("cacheReadTokens", total.cacheReadTokens());
        monthView.put("cacheWriteTokens", total.cacheWriteTokens());
        monthView.put("estCostUsd", round4(total.estCostUsd()));
        monthView.put("estimatedCalls", total.estCostCalls());
        monthView.put("isEstimated", true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("today", todayView);
        out.put("month", monthView);
        out.put("note", "호출 수는 성공·실패를 모두 셉니다. 토큰은 응답이 알려 준 값의 합입니다. 추정 비용은 설정의 단가(pricing.*)로 낸 "
                + "어림이고 estimatedCalls회만 셉니다 — 단가를 모르는 모델·토큰을 모르는 호출·단가 도입 전 호출은 추정에서 빠졌습니다.");
        return out;
    }

    /**
     * 성과 화면의 프레임 경계(F5, 계약 보충 §4) — Claude 책 결정에 판마다 처음 쓰인 거래일 {@code [{tradingDate, version, status}]},
     * 거래일 순. 판 번호가 남은 결정이 없으면 빈 목록입니다(단계 3b 전 결정은 판 번호가 null이라 세지 않음).
     */
    private List<Map<String, Object>> frameworkBoundaries(PaperMarket market) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (PaperStore.FrameworkBoundary b : store.frameworkBoundaries(market.claudeBook())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradingDate", text(b.tradingDate()));
            row.put("version", b.version());
            row.put("status", b.status());
            out.add(row);
        }
        return out;
    }

    /**
     * 노출 맞춘 참고선(2단계 명세 §3·K40 — 계산만 하고 계좌가 아님, {@link KrExposureReference}) {@code {label, basis, note, dates, values, stockWeightPct,
     * asOfDate, stoppedReason}}. 날짜는 순자산 곡선({@code navSeries.dates})과 같은 줄, 값은 원 단위 정수(모르면 null), 주식 비중은 그날 값에 쓴
     * 앞 날의 규칙 계좌 주식 비중(그날 결정 {@code holdings[].weightPct} 합 − 현금성, {@link PaperStore#ruleStockWeights} — DB에서 합만 읽음).
     * 종가는 금융위 증권상품시세 확정 종가(069500·153130 — 출발일부터 한 번 읽음, 수집 유발 없음)이고 비용은 넣지 않습니다. 규칙 계좌가 출발
     * 전(시작 전·출발일 없음)이면 null입니다.
     */
    private Map<String, Object> exposureReference(MarketRun market, List<Book> books, Map<String, List<NavRow>> navByBook) {
        Book rules = books.stream().filter(book -> book.code().equals(market.rulesBook())).findFirst().orElse(null);
        if (rules == null || rules.startedOn() == null || PaperBooks.NOT_STARTED.equals(rules.status())) {
            return null;
        }
        LocalDate start = rules.startedOn();
        TreeSet<LocalDate> union = new TreeSet<>();
        navByBook.values().forEach(rows -> rows.forEach(row -> union.add(row.tradingDate())));
        List<LocalDate> dates = List.copyOf(union);
        BigDecimal startNav = navByBook.getOrDefault(rules.code(), List.of()).stream()
                .filter(row -> start.equals(row.tradingDate())).findFirst()
                .map(row -> BigDecimal.valueOf(row.nav())).orElse(null);
        Map<LocalDate, BigDecimal> weights = store.ruleStockWeights(rules.code(), market.settings().cashLikeTickers());
        KrConfirmed confirmed = marketData.krConfirmed(List.of(),
                List.of(KrExposureReference.STOCK_ETF, KrExposureReference.BOND_ETF), start);
        KrConfirmed.Series stock = confirmed.of(KrExposureReference.STOCK_ETF);
        KrConfirmed.Series bond = confirmed.of(KrExposureReference.BOND_ETF);
        KrExposureReference.Result result = KrExposureReference.compute(dates, start, startNav, weights, closes(stock),
                closes(bond), stock.datasetLatest());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("label", "노출 맞춘 참고선 — 계좌 아님");
        out.put("basis", "전날 규칙 계좌 주식 비중 x%를 " + KrExposureReference.STOCK_ETF + " x% + " + KrExposureReference.BOND_ETF
                + " (100−x)%로 맞춰 거래일마다 이은 선 — 금융위 증권상품시세 확정 종가의 날 대 날 수익률, 비용 없음, 출발일은 규칙 계좌 출발 순자산");
        out.put("note", "계산만 하고 계좌가 아닙니다. 주식 비중은 그날 규칙 계좌 결정의 보유 비중 합(현금성 제외)이고 출발일은 0%입니다. "
                + "금융위 값은 보통 하루 늦게(다음 영업일 13시 뒤) 들어와 마지막 날은 비어 있을 수 있습니다.");
        out.put("dates", dates.stream().map(LocalDate::toString).toList());
        out.put("values", result.values());
        out.put("stockWeightPct", result.stockWeightPct().stream()
                .map(weight -> weight == null ? null : weight.doubleValue()).toList());
        out.put("asOfDate", text(result.asOfDate()));
        out.put("stoppedReason", result.stoppedReason());
        return out;
    }

    /** 금융위 확정 종가(거래량 &gt; 0 행만 — {@link KrConfirmed.Day#observed}) 기준일 → 종가. */
    private static Map<LocalDate, BigDecimal> closes(KrConfirmed.Series series) {
        Map<LocalDate, BigDecimal> out = new HashMap<>();
        series.days().values().stream().filter(KrConfirmed.Day::observed).forEach(day -> out.put(day.date(), day.close()));
        return out;
    }

    /**
     * Claude 노출 추이(설계 §8) — 거래일 오름차순 {@code [{tradingDate, targetExposurePct, actualExposurePct}]}. 목표는 그 거래일
     * 결정이 적은 {@code targetEquityExposurePct}(같은 날 결정이 여럿이면 가장 나중의 값 있는 것 — 실패한 결정은 값이 없음), 실제는
     * 그 거래일 순자산 줄의 노출({@code exposure_pct}, 현금성 포함). 둘 중 하나라도 있는 거래일만 싣고, 없는 쪽은 null입니다.
     * 그 거래일 결정의 목표는 다음 세션에 체결돼 반영되므로, 같은 줄의 실제 노출은 "결정할 때의 노출"입니다.
     */
    private List<Map<String, Object>> claudeExposureSeries(PaperMarket market, List<NavRow> nav) {
        java.util.TreeMap<LocalDate, Double> target = new java.util.TreeMap<>();
        // 최근 순(같은 날은 나중 결정 먼저)이라 그날 처음 만난 값 있는 결정이 가장 나중 것입니다.
        for (PaperStore.DecisionSummary d : store.decisions(market.claudeBook(), MAX_LIMIT)) {
            if (d.targetExposurePct() != null) {
                target.putIfAbsent(d.asOfTradingDate(), d.targetExposurePct());
            }
        }
        java.util.TreeMap<LocalDate, Double> actual = new java.util.TreeMap<>();
        nav.forEach(row -> actual.put(row.tradingDate(), row.exposurePct()));
        TreeSet<LocalDate> dates = new TreeSet<>(target.keySet());
        dates.addAll(actual.keySet());
        List<Map<String, Object>> out = new ArrayList<>();
        for (LocalDate date : dates) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradingDate", date.toString());
            row.put("targetExposurePct", round2(target.get(date)));
            row.put("actualExposurePct", round2(actual.get(date)));
            out.add(row);
        }
        return out;
    }

    /** 책 하나의 요약(BookSummary) — 버튼 응답이 바뀐 책을 다시 그릴 때. */
    public Map<String, Object> bookSummary(String code) {
        Book book = existing(code);
        return bookSummary(book, markets.open(marketOf(book)));
    }

    /** {@link #bookSummary(String)} — 이미 연 조회의 시장 문맥으로(한 조회가 달력을 두 번 만들지 않게). */
    private Map<String, Object> bookSummary(Book book, MarketRun market) {
        Map<String, List<NavRow>> navByBook = new HashMap<>();
        navByBook.put(book.code(), store.navSeries(book.code()));
        String benchmark = market.benchmarkOf(book.code());
        if (benchmark != null) {
            navByBook.put(benchmark, store.navSeries(benchmark));
        }
        return summary(market, book, navByBook);
    }

    // ------------------------------------------------------------------ 책별
    /** GET /api/paper/books/{code}/positions */
    public Map<String, Object> positions(String code) {
        if (!ready()) {
            return notReady();
        }
        Book book = existing(code);
        // 이 조회의 시장 문맥(그 책의 시장) — 보유 거래일의 달력 한 벌.
        MarketRun run = markets.open(marketOf(book));
        Optional<BookState> state = store.state(code);
        // 그 책 시장의 설정(현금성·스탑 비율 — 그 실행이 읽은 판, C1a).
        PaperSettings current = run.settings();
        boolean benchmark = PaperBooks.KIND_BENCHMARK.equals(book.kind());
        Double nav = state.map(BookState::nav).orElse(null);
        TradingCalendar calendar = run.calendar();
        // 달력이 모르는 해(공휴일 목록 없음)에 닿으면 보유 거래일만 null + 사유 — 응답 전체를 실패시키지 않습니다(명세 K35).
        LocalDate session = null;
        String calendarGap = null;
        try {
            session = calendar.currentOrLastSession(clock.instant());
        } catch (CalendarUnavailableException e) {
            calendarGap = e.getMessage();
        }

        // 사후 체결로 연 보유: 그 종목의 사후 매수 체결 관측 시각 = 보유를 연 시각.
        Map<String, Instant> backfillOpened = new HashMap<>();
        for (Fill fill : store.recentFills(code, MAX_LIMIT)) {
            if (fill.backfill() && PaperBooks.BUY.equals(fill.side())) {
                backfillOpened.put(fill.ticker(), fill.observedAt());
            }
        }

        // 한국 계좌의 미처리 기업행위 보류(종목 → 사유) — 미국 계좌는 null(칸을 싣지 않음, 미국 응답 그대로).
        Map<String, String> holds = korea(run) ? new HashMap<>() : null;
        if (holds != null) {
            store.corpActionHolds(code).forEach(hold -> holds.put(hold.ticker(), hold.reason()));
        }
        List<Position> positions = store.positions(code);
        // 보류로 묶인 평가의 출처를 가르려고 그 종목들의 금융위 확정 종가를 읽습니다(저장본만 — 수집 유발 없음). 보류가 없으면 읽지 않습니다.
        KrConfirmed heldFsc = holds == null || holds.isEmpty() ? null : heldConfirmed(run, positions, holds.keySet());

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Position p : positions) {
            boolean cashLike = current.cashLike(p.ticker());
            double valuationPrice = p.lastPrice() != null ? p.lastPrice() : p.avgCost();
            double marketValue = p.qty() * valuationPrice;
            Double stopPrice = benchmark || cashLike ? null : TrailingStop.stopPrice(p.highWatermark(),
                    current.trailingStopPct());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ticker", p.ticker());
            row.put("qty", p.qty());
            row.put("avgCost", round4(p.avgCost()));
            row.put("lastPrice", round4(p.lastPrice()));
            row.put("lastPriceAtKst", stamp(p.lastPriceAt()));
            // 가격을 한 번도 받지 못했으면 평단으로 평가한 값입니다(장부 평가와 같음) — priceStale로 함께 표시.
            row.put("marketValue", round2(marketValue));
            row.put("weightPct", nav != null && nav > 0 ? round2(marketValue / nav * 100.0) : null);
            row.put("unrealizedPct", p.lastPrice() != null && p.avgCost() > 0
                    ? round2((p.lastPrice() / p.avgCost() - 1.0) * 100.0) : null);
            row.put("highWatermark", round4(p.highWatermark()));
            row.put("stopPrice", round4(stopPrice));
            row.put("stopDistancePct", stopPrice != null && p.lastPrice() != null && stopPrice > 0
                    ? round2((p.lastPrice() / stopPrice - 1.0) * 100.0) : null);
            row.put("openedOn", text(p.openedOn()));
            Integer holdingDays = null;
            String holdingDaysReason = p.openedOn() == null ? null : calendarGap;
            if (p.openedOn() != null && session != null) {
                try {
                    holdingDays = calendar.tradingDaysBetween(p.openedOn(), session);
                } catch (CalendarUnavailableException e) {
                    holdingDaysReason = e.getMessage();
                }
            }
            row.put("holdingTradingDays", holdingDays);
            row.put("holdingTradingDaysReason", holdingDaysReason);
            row.put("priceStale", p.priceStale() || p.lastPrice() == null);
            row.put("splitNote", p.splitNote());
            row.put("cashLike", cashLike);
            row.put("backfilled", p.openedAt() != null && p.openedAt().equals(backfillOpened.get(p.ticker())));
            if (holds != null) {
                // 한국 계좌만 — 미처리 기업행위 보류 사유(화면 배지 '기업행위 확인 필요', 명세 §4-2 'C2c'). 미국 행에는 칸이 없습니다.
                row.put("corpActionHold", holds.get(p.ticker()));
                row.put("heldValuation", holds.containsKey(p.ticker()) ? heldValuation(p, heldFsc.of(p.ticker())) : null);
            }
            rows.add(row);
        }
        List<Map<String, Object>> lockouts = new ArrayList<>();
        for (Lockout lockout : store.lockouts(code)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("ticker", lockout.ticker());
            row.put("untilTradingDate", text(lockout.untilTradingDate()));
            row.put("reason", lockout.reason());
            lockouts.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("book", bookSummary(book, run));
        out.put("positions", rows);
        out.put("lockouts", lockouts);
        out.put("cash", state.map(s -> round2(s.cash())).orElse(null));
        return out;
    }

    /** 보류 종목들의 금융위 확정 종가 — 그 보유들이 반영한 마지막 봉 날짜({@code fill_ref_date}) 중 이른 날부터(종목·ETF 구분은 장부와 같음). */
    private KrConfirmed heldConfirmed(MarketRun run, List<Position> positions, Set<String> held) {
        LocalDate from = positions.stream().filter(p -> held.contains(p.ticker())).map(Position::fillRefDate)
                .filter(Objects::nonNull).min(LocalDate::compareTo).orElse(null);
        return run.confirmedPrices(marketData, held, run.settings(), from);
    }

    /**
     * 기업행위 보류로 묶인 평가의 출처(사용자 결정 2026-10-29 — 2단계 명세 §9 F3). 장부({@code PaperLedgerService.holdUnprocessed})는 그 보유가
     * 반영한 마지막 봉 날짜({@code fill_ref_date})의 금융위 확정 종가가 있으면 그 값으로, 없으면 마지막 평가 가격 그대로 묶고 출처는 저장하지
     * 않습니다. 그래서 저장된 평가 가격이 그날 금융위 확정 종가와 같으면 {@code FSC_CONFIRMED}(토스 마지막 가격이 우연히 같아도 그 값은 확정
     * 종가와 같은 숫자), 다르거나 그날 행이 없으면 {@code LAST_VALUATION}, 가격을 받은 적이 없으면 {@code AVG_COST}(평단 평가)입니다.
     * {@code date}는 그 금융위 기준일(= {@code fill_ref_date}).
     */
    private static Map<String, Object> heldValuation(Position p, KrConfirmed.Series fsc) {
        Optional<BigDecimal> close = p.fillRefDate() == null ? Optional.empty() : fsc.closeOn(p.fillRefDate());
        String source;
        if (p.lastPrice() == null) {
            source = "AVG_COST";
        } else if (close.isPresent() && close.get().compareTo(BigDecimal.valueOf(p.lastPrice())) == 0) {
            source = "FSC_CONFIRMED";
        } else {
            source = "LAST_VALUATION";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("source", source);
        out.put("date", text(p.fillRefDate()));
        return out;
    }

    /** GET /api/paper/books/{code}/orders?limit= (1–500, 최근 순) */
    public Map<String, Object> orders(String code, int limit) {
        if (!ready()) {
            return notReady();
        }
        existing(code);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Order o : store.recentOrders(code, Params.clamp(limit, 1, MAX_LIMIT))) {
            rows.add(orderRow(o));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("orders", rows);
        return out;
    }

    /** 주문 한 줄(주문 목록·결정 상세가 같은 모양). */
    private static Map<String, Object> orderRow(Order o) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", o.id());
        row.put("ticker", o.ticker());
        row.put("side", o.side());
        row.put("qty", o.qty());
        row.put("targetWeightPct", o.targetWeightPct());
        row.put("sellFraction", o.sellFraction());
        row.put("timing", o.timing());
        if (o.targetLocal() != null) {
            // 분 단위 지정 시각(AT_MINUTE — ADR 0027)의 그 시장 현지 시각 'HH:MM'. 다른 시점의 주문에는 이 칸이 없습니다(응답이 그대로).
            row.put("targetLocal", FreeTiming.label(o.targetLocal()));
        }
        row.put("source", o.source());
        row.put("status", o.status());
        row.put("rejectReason", o.rejectReason());
        row.put("reason", o.reason());
        row.put("asOfTradingDate", text(o.asOfTradingDate()));
        row.put("createdAtKst", stamp(o.createdAt()));
        row.put("expiresOn", text(o.expiresOn()));
        row.put("filledAtKst", stamp(o.filledAt()));
        return row;
    }

    /**
     * GET /api/paper/books/{code}/fills?limit= (1–500, 최근 순). 한국 계좌({@link #krFills})는 {@code confirmationTotal}과 행마다 비용 칸·실효 비용 bp·
     * 확정 조정·확정 상태가 더 붙습니다. 미국 계좌는 맨 위 {@code costAdjustmentTotal}(그 계좌 전체의 소급 비용 조정 — ADR 0030)과 행마다 비용 칸
     * {@code fee}·{@code tax}(한국과 같은 이름 — 수수료·매도 제비용, 달러)·{@code costAdjustment}(소급 조정 행 — 없으면 null)가 붙습니다.
     */
    public Map<String, Object> fills(String code, int limit) {
        if (!ready()) {
            return notReady();
        }
        Book book = existing(code);
        List<Fill> recent = store.recentFills(code, Params.clamp(limit, 1, MAX_LIMIT));
        PaperMarket market = marketOf(book);
        if (korea(market)) {
            return krFills(book, markets.open(market), recent);
        }
        // 시각 지정 체결 계좌(미국 계좌2 — 계좌2 명세 §13-1)는 체결 봉·사다리 칸·대체 체결을 더함(계좌1·벤치마크 체결은 칸 없음 — 미국 응답 그대로).
        boolean timed = PaperBooks.find(code).map(PaperBooks.Definition::timed).orElse(false);
        Map<Long, PaperStore.ExecFill> bars = new HashMap<>();
        if (timed && !recent.isEmpty()) {
            for (PaperStore.ExecFill f : store.fillsForOrders(recent.stream().map(Fill::orderId).toList())) {
                bars.put(f.fill().id(), f);
            }
        }
        Map<Long, PaperStore.CostAdjustment> adjustments = new HashMap<>();
        BigDecimal adjustedFee = BigDecimal.ZERO;
        BigDecimal adjustedTax = BigDecimal.ZERO;
        BigDecimal adjustedCash = BigDecimal.ZERO;
        for (PaperStore.CostAdjustment a : store.costAdjustments(code)) {
            adjustments.put(a.fillId(), a);
            adjustedFee = adjustedFee.add(a.fee());
            adjustedTax = adjustedTax.add(a.tax());
            adjustedCash = adjustedCash.add(a.cashDelta());
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Fill f : recent) {
            Map<String, Object> row = fillRow(f);
            row.put("fee", money(f.fee()));
            row.put("tax", money(f.tax()));
            PaperStore.CostAdjustment adjustment = adjustments.get(f.id());
            row.put("costAdjustment", adjustment == null ? null : costAdjustmentRow(adjustment));
            if (timed) {
                PaperStore.ExecFill bar = bars.get(f.id());
                String rung = bar == null ? null : bar.fillRung();
                row.put("barAtKst", bar == null ? null : stamp(bar.barAt()));
                row.put("fillRung", rung);
                row.put("fallback", rung != null && UsTimedFills.FALLBACK_RUNGS.contains(rung));
            }
            rows.add(row);
        }
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("rows", adjustments.size());
        total.put("fee", adjustments.isEmpty() ? null : money(adjustedFee));
        total.put("tax", adjustments.isEmpty() ? null : money(adjustedTax));
        total.put("cashDelta", adjustments.isEmpty() ? null : money(adjustedCash));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("costAdjustmentTotal", total);
        out.put("fills", rows);
        return out;
    }

    /** 소급 비용 조정 행의 화면 표시(ADR 0030 — 당시 수량·체결가는 그대로, 비용만 더함). */
    static final String COST_ADJUSTMENT_NOTE = "비용 소급 — 수량은 당시 그대로";

    /** 소급 비용 조정 한 행(미국 체결 목록) — 수수료·매도 제비용·현금 차이(달러, 소수 2자리)·반영 거래일·쓴 설정 판과 비율·쓴 시각·표시. */
    private static Map<String, Object> costAdjustmentRow(PaperStore.CostAdjustment a) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("fee", money(a.fee()));
        row.put("tax", money(a.tax()));
        row.put("cashDelta", money(a.cashDelta()));
        row.put("fillDate", text(a.fillDate()));
        row.put("settingsVersion", a.settingsVersion());
        row.put("rates", a.rates());
        row.put("reason", a.reason());
        row.put("createdAtKst", stamp(a.createdAt()));
        row.put("note", COST_ADJUSTMENT_NOTE);
        return row;
    }

    /** 한국 체결의 확정 상태 — 확정 조정 행 있음 · 금융위가 그날을 아직 내지 않음 · 그날을 냈는데 행 없음(명세 §4-1 'C3'). */
    static final String CONFIRMED = "CONFIRMED";
    static final String WAITING = "WAITING";
    static final String UNCORRECTED = "UNCORRECTED";

    /**
     * 한국 계좌 체결 목록(2단계 명세 §4-16 F2 — 화면의 잠정·확정·확정 조정·실효 비용 bp). 행은 미국 칸 뒤에 비용 칸({@code fee}·{@code tax}·
     * {@code slippageCost}, 원)·{@code costBp}(비용 합 ÷ (체결가 × 수량) × 10⁴, 소수 2자리)·{@code confirmation}(확정 조정 행 — 없으면 null)·
     * {@code confirmationState}·{@code confirmationNote}를 싣고, 맨 위 {@code confirmationTotal}은 그 계좌 전체(목록 상한과 무관)의 확정 조정 행 수·
     * 현금 차이 합(행이 없으면 null — 0과 구분)·확정 조정을 기다리는 체결 수(토스 1분봉 체결가가 확정가인 매시·장중 시장가 체결은 빼고 — QA-178)입니다.
     *
     * <p>확정 상태는 장부의 확정 조정({@link KrConfirmations})과 같은 판정을 저장된 사실만으로 합니다 — 확정 조정 행이 있으면 {@value #CONFIRMED}, 없고
     * 그 종목 데이터셋(ETF — 그 실행 설정의 {@link KrPaperMarket#etf} — 는 증권상품시세, 나머지는 주식시세)의 최신 기준일 &lt; 체결일이면
     * {@value #WAITING}(조용히 기다림), 그날을 냈는데 행이 없으면 {@value #UNCORRECTED}(라벨은 장부 기록과 같은 '금융위 확정 미보정(ETF)'·
     * '금융위 확정 못 함' — 그 까닭(행 없음·시가 칸 없음·설정 판 없음 등)은 그 계좌 리스크 점검의 작업 기록 {@code kr.risk}에 있음). 금융위 값이
     * 들어온 뒤 장부가 다음 주기(리스크 점검 5분)에 확정하기 전의 짧은 동안도 {@value #UNCORRECTED}로 보입니다. 금융위 시세는 데이터셋의 최신
     * 기준일만 읽습니다({@link PaperMarketData#fscLatest} — 수집 유발 없음).
     */
    private Map<String, Object> krFills(Book book, MarketRun run, List<Fill> recent) {
        Map<Long, PaperStore.FillConfirmation> confirmations = new HashMap<>();
        BigDecimal cashDelta = BigDecimal.ZERO;
        for (PaperStore.FillConfirmation c : store.fillConfirmations(book.code())) {
            confirmations.put(c.fillId(), c);
            cashDelta = cashDelta.add(c.cashDelta());
        }
        Map<Long, String> unconfirmedTiming = new HashMap<>();
        store.unconfirmedFills(book.code()).forEach(u -> unconfirmedTiming.put(u.fill().id(), u.timing()));
        PaperMarketData.FscLatest latest = marketData.fscLatest();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Fill f : recent) {
            Map<String, Object> row = fillRow(f);
            row.put("fee", money(f.fee()));
            row.put("tax", money(f.tax()));
            row.put("slippageCost", money(f.slippageCost()));
            row.put("costBp", costBp(f.fee().add(f.tax()).add(f.slippageCost()), BigDecimal.valueOf(f.price()), f.qty()));
            PaperStore.FillConfirmation c = confirmations.get(f.id());
            row.put("confirmation", c == null ? null : confirmationRow(c, f));
            boolean etf = KrPaperMarket.etf(f.ticker(), run.settings());
            String uncorrected = etf ? "금융위 확정 미보정(ETF)" : "금융위 확정 못 함";
            LocalDate published = latest == null ? null : etf ? latest.etfs() : latest.stocks();
            String timing = unconfirmedTiming.get(f.id());
            String state;
            String note;
            if (c != null) {
                state = CONFIRMED;
                note = null;
            } else if (f.observationDate() == null || (timing != null && !PaperBooks.NEXT_OPEN.equals(timing)
                    && !PaperBooks.NEXT_CLOSE.equals(timing))) {
                state = UNCORRECTED;   // 체결일·체결 시점으로는 금융위 확정가(시가·종가)가 정해지지 않음 — 장부도 확정하지 않음
                note = uncorrected;
            } else if (published == null || published.isBefore(f.observationDate())) {
                state = WAITING;
                note = published == null ? "금융위 값을 아직 받지 못함 — 그날 값 기다림"
                        : "금융위 " + published + "까지 냄 — 그날 값 기다림";
            } else {
                state = UNCORRECTED;
                note = uncorrected;
            }
            row.put("confirmationState", state);
            row.put("confirmationNote", note);
            rows.add(row);
        }
        Map<String, Object> total = new LinkedHashMap<>();
        total.put("rows", confirmations.size());
        total.put("cashDelta", confirmations.isEmpty() ? null : money(cashDelta));
        // 남은 수는 확정 조정을 기다리는 체결만 — 매시·장중 시장가 체결은 토스 1분봉 체결가가 확정가(KrConfirmations.finalAsFilled — QA-178).
        total.put("unconfirmed", (int) unconfirmedTiming.values().stream().filter(t -> !KrConfirmations.finalAsFilled(t)).count());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("confirmationTotal", total);
        out.put("fills", rows);
        return out;
    }

    /** 확정 조정 한 행(한국 체결 목록) — 확정가·잠정 대비 가격 차이·확정가로 다시 센 비용 칸과 실효 비용 bp·현금 차이·출처·쓴 시각. */
    private static Map<String, Object> confirmationRow(PaperStore.FillConfirmation c, Fill f) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("confirmedPrice", round4(c.confirmedPrice().doubleValue()));
        row.put("priceDiff", round4(c.confirmedPrice().subtract(BigDecimal.valueOf(f.price())).doubleValue()));
        row.put("fee", money(c.fee()));
        row.put("tax", money(c.tax()));
        row.put("slippageCost", money(c.slippageCost()));
        row.put("costBp", costBp(c.fee().add(c.tax()).add(c.slippageCost()), c.confirmedPrice(), f.qty()));
        row.put("cashDelta", money(c.cashDelta()));
        row.put("source", c.source());
        row.put("reconciledAtKst", stamp(c.reconciledAt()));
        return row;
    }

    /** 금액(비용 칸·현금 차이 — 저장은 소수 4자리, 한국 원·미국 달러) → 소수 2자리. */
    private static Double money(BigDecimal value) {
        return value == null ? null : round2(value.doubleValue());
    }

    /** 실효 비용 bp = 비용 합 ÷ (가격 × 수량) × 10⁴, 소수 2자리(반올림). 체결 금액이 0 이하면 null. */
    static Double costBp(BigDecimal costs, BigDecimal price, int qty) {
        BigDecimal notional = price.multiply(BigDecimal.valueOf(qty));
        if (notional.signum() <= 0) {
            return null;
        }
        return costs.multiply(BigDecimal.valueOf(10_000)).divide(notional, 2, RoundingMode.HALF_UP).doubleValue();
    }

    /** 체결 한 줄(체결 목록·시작 응답이 같은 모양). */
    private static Map<String, Object> fillRow(Fill f) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", f.id());
        row.put("orderId", f.orderId());
        row.put("ticker", f.ticker());
        row.put("side", f.side());
        row.put("qty", f.qty());
        row.put("price", round4(f.price()));
        row.put("rawPrice", round4(f.rawPrice()));
        row.put("slippageBp", f.slippageBp());
        row.put("gross", round2(f.gross()));
        row.put("observedAtKst", stamp(f.observedAt()));
        row.put("observationDate", text(f.observationDate()));
        row.put("priceSource", f.priceSource());
        row.put("backfill", f.backfill());
        return row;
    }

    /**
     * GET /api/paper/books/{code}/execution?limit= (1–500, 주문 최근 순) — 실행 감사(미국·한국 Claude 계좌만 — 그 밖의 코드는 400, 모양은
     * {@link ExecutionView}). 감사 표·주문·체결을 읽기만 합니다. 달력은 그 계좌 시장의 실행 달력이고(한국은 공휴일 저장본으로 만듦), 그 달력이 주문의 해를
     * 모르면 응답 전체를 실패시키지 않고 {@code available:false}와 사유를 냅니다.
     */
    public Map<String, Object> execution(String code, int limit) {
        if (!ready()) {
            return notReady();
        }
        ExecutionView.requireAudited(code);
        Book book = existing(code);
        try {
            return ExecutionView.render(store, book, Params.clamp(limit, 1, MAX_LIMIT), markets.open(marketOf(book)).calendar());
        } catch (CalendarUnavailableException e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("available", false);
            out.put("message", "실행 감사를 셀 달력이 없습니다 — " + e.getMessage());
            return out;
        }
    }

    /** GET /api/paper/books/{code}/nav — 거래일 오름차순. */
    public Map<String, Object> nav(String code) {
        if (!ready()) {
            return notReady();
        }
        existing(code);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (NavRow r : store.navSeries(code)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("tradingDate", text(r.tradingDate()));
            row.put("nav", round2(r.nav()));
            row.put("cash", round2(r.cash()));
            row.put("equityValue", round2(r.equityValue()));
            row.put("exposurePct", round2(r.exposurePct()));
            row.put("pricesFinal", r.pricesFinal());
            rows.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("book", bookSummary(code));
        out.put("series", rows);
        return out;
    }

    // ------------------------------------------------------------------ 조각
    /**
     * BookSummary. 시작 전 책은 수익률·통계를 내지 않습니다(null) — 현금만 든 책의 "0%"는 성과가 아니라 아직 시작하지 않은
     * 것이기 때문입니다. 통계는 그 책의 거래일 순자산과 같은 날의 SPY 100% 책 순자산(없는 날은 null)으로 계산합니다(L10).
     */
    private Map<String, Object> summary(PaperMarket market, Book book, Map<String, List<NavRow>> navByBook) {
        Optional<BookState> state = store.state(book.code());
        List<Position> positions = store.positions(book.code());
        boolean started = !PaperBooks.NOT_STARTED.equals(book.status());
        String benchmark = market.benchmarkOf(book.code());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", book.code());
        out.put("kind", book.kind());
        out.put("label", book.label());
        out.put("status", book.status());
        out.put("startedOn", text(book.startedOn()));
        out.put("initialCash", round2(book.initialCash()));
        out.put("cash", state.map(s -> round2(s.cash())).orElse(null));
        out.put("nav", state.map(s -> round2(s.nav())).orElse(null));
        out.put("equityValue", state.map(s -> round2(s.equityValue())).orElse(null));
        out.put("exposurePct", state.map(s -> round2(s.exposurePct())).orElse(null));
        out.put("returnPct", started && book.initialCash() > 0
                ? state.map(s -> round2((s.nav() / book.initialCash() - 1.0) * 100.0)).orElse(null) : null);
        out.put("lastObservedAtKst", state.map(s -> stamp(s.lastObservedAt())).orElse(null));
        out.put("positions", positions.size());
        out.put("staleCount", (int) positions.stream().filter(p -> p.priceStale() || p.lastPrice() == null).count());
        Map<String, Object> stats = null;
        String statsReason = null;
        if (started) {
            try {
                stats = stats(market.calendar(), navByBook.getOrDefault(book.code(), List.of()),
                        benchmark == null ? null : navByBook.getOrDefault(benchmark, List.of()));
            } catch (CalendarUnavailableException e) {
                // 순자산 줄이 걸친 해의 공휴일 목록이 없음 — 표본 거래일을 셀 수 없어 통계만 null + 사유(명세 K35).
                statsReason = e.getMessage();
            }
        }
        out.put("stats", stats);
        out.put("statsReason", statsReason);
        out.put("benchmark", benchmark);
        return out;
    }

    /**
     * 통계 — 표본·하루 간격 쌍의 거래일은 그 책 시장의 달력으로 셉니다. 순자산이 0 이하인 날(있을 수 없지만)은 빼고, 계산이
     * 거절되면(날짜 순서 등) null. 달력이 그 줄들이 걸친 해를 모르면 {@link CalendarUnavailableException}이 나갑니다(부르는 쪽이
     * null + 사유로 — {@code statsReason}).
     */
    private static Map<String, Object> stats(TradingCalendar calendar, List<NavRow> rows, List<NavRow> benchmarkRows) {
        Map<LocalDate, Double> benchmarkByDate = new HashMap<>();
        if (benchmarkRows != null) {
            benchmarkRows.forEach(row -> benchmarkByDate.put(row.tradingDate(), row.nav()));
        }
        List<LocalDate> dates = new ArrayList<>();
        List<Double> nav = new ArrayList<>();
        List<Double> bench = new ArrayList<>();
        for (NavRow row : rows) {
            if (row.nav() > 0) {
                dates.add(row.tradingDate());
                nav.add(row.nav());
                Double b = benchmarkByDate.get(row.tradingDate());
                bench.add(b != null && b > 0 ? b : null);
            }
        }
        PaperStats.Stats s;
        try {
            s = PaperStats.compute(calendar, dates, nav, benchmarkRows == null ? null : bench);
        } catch (IllegalArgumentException e) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cumReturnPct", round2(s.cumReturnPct()));
        out.put("cagrPct", round2(s.cagrPct()));
        out.put("volPct", round2(s.volPct()));
        out.put("mddPct", round2(s.mddPct()));
        out.put("sharpe", round2(s.sharpe()));
        out.put("excessPct", round2(s.excessPct()));
        out.put("beta", round2(s.beta()));
        out.put("sampleDays", s.sampleDays());
        return out;
    }

    /** 순자산 곡선 — 거래일 합집합, 책마다 같은 길이(그날 기록이 없으면 null, 화면이 끊어 그림). */
    private static Map<String, Object> navSeries(List<Book> books, Map<String, List<NavRow>> navByBook) {
        TreeSet<LocalDate> dates = new TreeSet<>();
        navByBook.values().forEach(rows -> rows.forEach(row -> dates.add(row.tradingDate())));
        List<String> dateTexts = dates.stream().map(LocalDate::toString).toList();
        Map<String, Object> series = new LinkedHashMap<>();
        for (Book book : books) {
            Map<LocalDate, Double> byDate = new HashMap<>();
            navByBook.getOrDefault(book.code(), List.of()).forEach(row -> byDate.put(row.tradingDate(), row.nav()));
            List<Double> values = new ArrayList<>();
            for (LocalDate date : dates) {
                values.add(round2(byDate.get(date)));
            }
            series.put(book.code(), values);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dates", dateTexts);
        out.put("books", series);
        return out;
    }

    /** 그 시장 관측치 요약. 저장본이 없으면 null. */
    private Map<String, Object> quotesSummary(PaperMarket market) {
        Optional<Quotes> found = reader.quietly(() -> marketData.quotes(market));
        if (found.isEmpty()) {
            return null;
        }
        Quotes quotes = found.get();
        Instant now = clock.instant();
        long age = Math.max(0, Duration.between(quotes.collectedAt(), now).getSeconds());
        LocalDate barDate = quotes.modalBarDate();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("collectedAtKst", Kst.stamp(quotes.collectedAt()));
        out.put("ageSeconds", age);
        out.put("barDate", text(barDate));
        try {
            // 그 봉의 종가가 나왔나(장중 값이 아님 — 시장의 closeAvailable, 결정 d9). 금융위 확정 여부가 아닙니다(순자산 줄의 prices_final).
            out.put("finalClose", barDate != null && market.closeAvailable(barDate, quotes.collectedAt()));
        } catch (CalendarUnavailableException e) {
            // 봉 날짜의 해를 달력이 모름(명세 K35 — 그 계산만) — 확정 여부를 지어내지 않고 null + 사유. 미국은 생기지 않습니다.
            out.put("finalClose", null);
            out.put("finalCloseReason", e.getMessage());
        }
        out.put("tickers", quotes.bars().size());
        out.put("staleTickers", quotes.staleTickers());
        try {
            // 늦음이 되는 순간은 시장 규칙(그 실행의 달력) — 저장본 머리가 밝힌 세션(한국 계약 1의 session, C2b)으로, 없으면(미국) 수집 시각으로.
            out.put("stale", !now.isBefore(market.quotesLateAt(quotes.collectedAt(), quotes.session(), market.calendar())));
        } catch (CalendarUnavailableException e) {
            // 그 계산만 모름(명세 K35) — 늦음을 지어내지 않고 null + 사유. 미국 달력은 늘 알아 이 칸이 생기지 않습니다.
            out.put("stale", null);
            out.put("staleReason", e.getMessage());
        }
        return out;
    }

    /**
     * 가장 최근 기관 선정의 요지 {@code {asOfDate, groupA:[{cik, name, rank}], groupB:[{cik, name, rank}],
     * pool:[{cik, name, groups, weight}]}}(D27 — 자세한 것은 GET /track-record). groupA·groupB는 그 그룹의 선정(순위 순), pool은
     * 신호 풀(풀 순서, weight = 기관 가중 0~1). 이름·순위는 선정 때 남긴 순위표의 값이고 모르면 null. 섞기(D27) 전에 남긴
     * 선정은 groupA만 있고 groupB는 빈 목록입니다({@link PaperSelectionService#signalPool}). 선정이 없으면 null — 선정은 1년에
     * 몇 줄뿐이라 싸게 읽습니다.
     */
    private Map<String, Object> latestSelection() {
        return store.selections().stream().findFirst().map(selection -> {
            PaperSelectionService.SignalPool pool = PaperSelectionService.signalPool(selection);
            List<Map<String, Object>> pooled = new ArrayList<>();
            for (PaperSelectionService.PoolMember m : pool.members()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("cik", m.cik());
                row.put("name", m.name());
                row.put("groups", m.groups());
                row.put("weight", m.weight());
                pooled.add(row);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("asOfDate", selection.asOfDate().toString());
            out.put("groupA", selectedView(pool.selectedA()));
            out.put("groupB", selectedView(pool.selectedB()));
            out.put("pool", pooled);
            return out;
        }).orElse(null);
    }

    private static List<Map<String, Object>> selectedView(List<PaperSelectionService.RankedFiler> filers) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (PaperSelectionService.RankedFiler f : filers) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cik", f.cik());
            row.put("name", f.name());
            row.put("rank", f.rank());
            out.add(row);
        }
        return out;
    }

    /**
     * 최근 작업 기록 — 미국 응답은 모든 작업(시장을 나누기 전 그대로 — {@code excludedJob}이 있으면 그 작업만 빼고), 미국 밖 시장은 그 시장
     * 작업 기록 이름의 접두어로 시작하는 것만({@link PaperMarket#jobPrefix} — 한국 {@code kr.}, 미국 작업인 {@code excludedJob}은 원래 없음).
     */
    private List<Map<String, Object>> jobs(PaperMarket market, int limit, String excludedJob) {
        List<Map<String, Object>> out = new ArrayList<>();
        List<JobRun> runs = !usOnly(market) ? store.recentJobRuns(market.jobPrefix(), limit)
                : excludedJob == null ? store.recentJobRuns(limit) : store.recentJobRunsExcept(excludedJob, limit);
        for (JobRun run : runs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("job", run.job());
            row.put("startedAtKst", stamp(run.startedAt()));
            row.put("finishedAtKst", stamp(run.finishedAt()));
            row.put("outcome", run.outcome());
            row.put("detail", run.detail());
            out.add(row);
        }
        return out;
    }

    /** 그 시장 책, 정의 순. */
    private List<Book> sortedBooks(PaperMarket market) {
        List<Book> books = new ArrayList<>(store.books(market.code()));
        books.sort(Comparator.comparing(Book::code, market.bookOrder()));
        return books;
    }

    /** 그 시장 책 정의가 모두 있나. */
    private static boolean initialized(PaperMarket market, List<Book> books) {
        return market.books().stream().filter(d -> !PaperBooks.createdSeparately(d.code()))
                .allMatch(d -> books.stream().anyMatch(b -> b.code().equals(d.code())));
    }

    /** 그 책의 시장 묶음({@code paper_books.market}). 이 서비스가 모르는 시장이면 IllegalStateException(코드·자료 오류). */
    private PaperMarket marketOf(Book book) {
        return markets.of(book.market()).orElseThrow(() -> new IllegalStateException(
                "모르는 시장의 계좌입니다: " + book.code() + " (" + book.market() + ")"));
    }

    /**
     * 아직 사후 체결하지 못한(시작 전) 벤치마크 책 코드, 정의 순. 초기화는 책 넷을 만들고 끝나므로 {@code initialized}는
     * true가 되지만, 출발일 종가를 받기 전에 눌렀으면 벤치마크가 시작 전으로 남습니다 — 화면은 이 목록이 비지 않으면
     * 초기화 버튼을 계속 보여 줍니다(다시 누르면 그때 체결, 초기화는 멱등).
     */
    private static List<String> pendingBackfill(List<Book> books) {
        return books.stream().filter(b -> PaperBooks.KIND_BENCHMARK.equals(b.kind())
                && PaperBooks.NOT_STARTED.equals(b.status())).map(Book::code).toList();
    }

    /** 없는 책 코드는 404가 아니라 400 — 고칠 것(코드)을 알려 줍니다. */
    private Book existing(String code) {
        return store.book(code).orElseThrow(() -> new InvalidRequestException(
                "없는 계좌입니다: " + Params.echo(code) + " (rules · claude · bench_spy · bench_mix)"));
    }

    // ------------------------------------------------------------------ 숫자·글자
    static Double round2(Double value) {
        return round(value, 2);
    }

    static Double round4(Double value) {
        return round(value, 4);
    }

    private static Double round(Double value, int scale) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        return BigDecimal.valueOf(value).setScale(scale, RoundingMode.HALF_UP).doubleValue();
    }

    private static String stamp(TemporalAccessor moment) {
        return moment == null ? null : Kst.stamp(moment);
    }

    private static String text(LocalDate date) {
        return date == null ? null : date.toString();
    }
}
