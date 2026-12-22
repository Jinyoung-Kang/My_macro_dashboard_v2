package com.macrodash;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 패키지 의존 규칙 — 바깥(HTTP·설정)에서 안쪽(비즈니스 규칙)으로만 향하게.
 *
 * <pre>
 *   web ─► feature/&lt;기능&gt; ─► read ─► store
 *                │            └──► collector
 *                ├──► analytics (java.*만)
 *                └──► support
 * </pre>
 *
 * <p>설정 값({@code config.AppProperties})은 기능·read·collector·web이 읽고, config는 우리 패키지를 쓰지 않습니다.
 *
 * <p>소스의 {@code import}와 본문에 적힌 전체 이름({@code com.macrodash.x.Y})을 읽어 검사합니다
 * (새 라이브러리 없이). 규칙을 어기면 어느 파일이 무엇을 가져다 쓰는지 목록으로 알려 줍니다.
 * 규칙과 이유는 docs/adr/0001-feature-modules-and-dependency-rules.md에 있습니다.
 */
class ArchitectureRulesTest {

    private static final Path MAIN = Path.of("src/main/java/com/macrodash");
    private static final Pattern IMPORT = Pattern.compile("^import\\s+(?:static\\s+)?([\\w.]+(?:\\.\\*)?);", Pattern.MULTILINE);
    private static final Pattern INLINE = Pattern.compile("\\bcom\\.macrodash(?:\\.[a-z]\\w*)+\\.[A-Z]\\w*");
    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+);", Pattern.MULTILINE);

    /** 파일 → (패키지, 참조한 이름들) */
    private static final Map<Path, Source> SOURCES = new TreeMap<>();
    /** 파일 → 주석을 뺀 본문 */
    private static final Map<Path, String> CODE = new TreeMap<>();

    record Source(String pkg, String simpleName, Set<String> refs) {
        boolean isController() {
            return simpleName.endsWith("Controller");
        }
    }

    @BeforeAll
    static void readSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                Matcher pkg = PACKAGE.matcher(text);
                assertThat(pkg.find()).as("package 선언 없음: " + file).isTrue();
                Set<String> refs = new TreeSet<>();
                Matcher imports = IMPORT.matcher(text);
                while (imports.find()) {
                    refs.add(imports.group(1));
                }
                // 주석을 뺀 본문에 적힌 전체 이름도 참조로 봅니다(import 없이 쓰는 경우).
                String code = text.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
                Matcher inline = INLINE.matcher(code);
                while (inline.find()) {
                    refs.add(inline.group());
                }
                String name = file.getFileName().toString().replace(".java", "");
                SOURCES.put(file, new Source(pkg.group(1), name, refs));
                CODE.put(file, code);
            }
        }
        assertThat(SOURCES).as("소스를 찾지 못했습니다(작업 디렉터리가 backend여야 합니다)").isNotEmpty();
    }

    @Test
    @DisplayName("analytics는 java.*만 쓴다 — 스프링·DB·JSON 라이브러리를 모르는 순수 계산")
    void analyticsIsPure() {
        assertThat(violations("com.macrodash.analytics", ref ->
                !ref.startsWith("java.") && !ref.startsWith("com.macrodash.analytics.")))
                .isEmpty();
    }

    /**
     * 기반 패키지가 쓸 수 있는 우리 패키지(ADR 0001의 표). 자기 패키지와 최상위(Kst 등)는 늘 허용합니다.
     */
    private static final Map<String, List<String>> INFRASTRUCTURE_ALLOWED = Map.of(
            "com.macrodash.config", List.of(),
            "com.macrodash.store", List.of(),
            "com.macrodash.collector", List.of("com.macrodash.config."),
            "com.macrodash.support", List.of("com.macrodash.analytics."),
            "com.macrodash.read", List.of("com.macrodash.store.", "com.macrodash.collector.", "com.macrodash.config."));

    @Test
    @DisplayName("store(저장소 접근)는 DB만 다룬다 — 수집기·설정·읽기 정책·기능을 모른다")
    void storeOnlyTalksToDatabase() {
        assertThat(violations("com.macrodash.store", ref -> isOurs(ref)
                && !ref.startsWith("com.macrodash.store.") && !isRootClass(ref)))
                .isEmpty();
    }

    @Test
    @DisplayName("기반 패키지(config·store·collector·support·read)는 ADR 0001 표에 적힌 패키지만 쓴다")
    void infrastructureUsesOnlyWhatTheTableAllows() {
        INFRASTRUCTURE_ALLOWED.forEach((pkg, allowed) -> assertThat(violations(pkg, ref -> isOurs(ref)
                && !ref.startsWith(pkg + ".") && !isRootClass(ref)
                && allowed.stream().noneMatch(ref::startsWith)))
                .as(pkg).isEmpty());
    }

    @Test
    @DisplayName("support·collector·read는 기능(feature)과 HTTP 계층(web)을 모른다")
    void infrastructureDoesNotReachUp() {
        for (String pkg : List.of("com.macrodash.support", "com.macrodash.collector", "com.macrodash.read")) {
            assertThat(violations(pkg, ref -> startsWithAny(ref, "com.macrodash.feature.", "com.macrodash.web.")))
                    .as(pkg).isEmpty();
        }
    }

    /**
     * 컨트롤러가 예외적으로 쓸 수 있는 기반 클래스. 응답 캐시(ComputedCache)는 "같은 저장본이면 같은 응답"이라는
     * HTTP 계층의 관심사라 컨트롤러에 둡니다 — 서비스는 캐시를 모르고 계산만 하므로 테스트가 단순합니다.
     * 데이터 접근(StoreReader·StoreRepository)은 여전히 금지입니다.
     */
    private static final List<String> CONTROLLER_INFRASTRUCTURE = List.of("com.macrodash.read.ComputedCache");

    @Test
    @DisplayName("컨트롤러는 자기 기능의 서비스와 support·config(+응답 캐시)만 쓴다(저장소·수집기·다른 기능 직접 호출 금지)")
    void controllersGoThroughTheirOwnServices() {
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (!source.pkg().startsWith("com.macrodash.feature.") || !source.isController()) {
                return;
            }
            for (String ref : source.refs()) {
                if (ref.startsWith("com.macrodash.")
                        && !ref.startsWith(source.pkg() + ".")
                        && !startsWithAny(ref, "com.macrodash.support.", "com.macrodash.config.")
                        && !CONTROLLER_INFRASTRUCTURE.contains(ref)) {
                    found.add(source.simpleName() + " → " + ref);
                }
            }
        });
        assertThat(found).isEmpty();
    }

    @Test
    @DisplayName("기능끼리는 서비스만 가져다 쓰고, 다른 기능의 컨트롤러는 쓰지 않는다")
    void featuresShareServicesNotControllers() {
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (!source.pkg().startsWith("com.macrodash.feature.")) {
                return;
            }
            for (String ref : source.refs()) {
                if (ref.startsWith("com.macrodash.feature.") && !ref.startsWith(source.pkg() + ".")
                        && ref.endsWith("Controller")) {
                    found.add(source.simpleName() + " → " + ref);
                }
            }
        });
        assertThat(found).isEmpty();
    }

    @Test
    @DisplayName("스냅샷은 read.StoreReader로만 읽는다 — 신선도·수집 요청 정책을 우회하지 않는다")
    void snapshotsAreReadOnlyThroughStoreReader() {
        // observations·timeseries는 신선도 정책이 없어 StoreRepository를 바로 써도 됩니다.
        // 스냅샷을 repository.readSnapshot으로 읽으면 "오래됐으면 수집 요청"이 빠집니다(RadarService.options가 그랬음).
        Pattern direct = Pattern.compile("\\.readSnapshots?\\(");
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (source.pkg().equals("com.macrodash.read") || source.pkg().equals("com.macrodash.store")) {
                return;
            }
            if (direct.matcher(CODE.get(file)).find()) {
                found.add(source.simpleName());
            }
        });
        assertThat(found).isEmpty();
    }

    @Test
    @DisplayName("DB 접근(스프링 JDBC)은 store에서만 한다 — 백엔드가 쓰는 테이블도 마찬가지(ADR 0001·0008)")
    void jdbcOnlyInStore() {
        List<String> found = new ArrayList<>();
        SOURCES.values().forEach(source -> {
            if (source.pkg().equals("com.macrodash.store")) {
                return;
            }
            source.refs().stream().filter(ref -> ref.startsWith("org.springframework.jdbc."))
                    .forEach(ref -> found.add(source.simpleName() + " → " + ref));
        });
        assertThat(found).isEmpty();
    }

    /** 수집기가 쓰는 테이블(ADR 0008). 백엔드는 읽기만 합니다. */
    private static final Pattern WRITES_COLLECTOR_TABLE = Pattern.compile(
            "(?i)(INSERT\\s+INTO|UPDATE|DELETE\\s+FROM|TRUNCATE)\\s+(snapshots|timeseries|observations|"
                    + "collector_runs|collector_task_runs|refresh_requests|schema_migrations|fetch_hosts|fetch_schedule|"
                    + "info_items|fetch_source_state|search_watch_items|fetch_budgets|"
                    + "security_notices|security_notice_rows|env_inventory|env_components|env_pending_updates|env_changelog_cves|distro_cve_status)\\b");

    @Test
    @DisplayName("백엔드는 수집기 테이블에 쓰지 않는다 — 테이블마다 쓰는 프로세스는 하나(ADR 0008)")
    void backendDoesNotWriteCollectorTables() {
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            Matcher matcher = WRITES_COLLECTOR_TABLE.matcher(CODE.get(file));
            while (matcher.find()) {
                found.add(source.simpleName() + ": " + matcher.group());
            }
        });
        assertThat(found).isEmpty();
    }

    /**
     * 정보 검색의 자료(새 피드 묶음 관측치·상태 저장본, 관심 대상·모은 글·매체 제외 표)를 가리키는 글자(ADR 0041 결정 8·9). 모의 매매 패킷은 이 자료를 읽지
     * 않습니다 — 패킷 입력(실험 조건)이 바뀌지 않게. 주석을 뺀 본문에서 찾습니다.
     */
    private static final Pattern SEARCH_DATA = Pattern.compile(
            "OBS_SEARCH_FEED_HEADLINE|SNAP_SEARCH_FEEDS_STATUS|search_feed_headline|search\\.feeds\\.status"
                    + "|\\bsearch_watch(?:es|_items)?\\b|\\bsearch_media_excludes\\b|\\bfetch_budgets\\b"
                    + "|SearchWatchStore|SearchExcludeStore|com\\.macrodash\\.feature\\.search\\.");

    @Test
    @DisplayName("모의 매매(feature.paper)는 정보 검색 자료를 읽지 않는다 — 새 피드 묶음 데이터셋·상태 저장본·search_* 표·정보 검색 기능을 참조하지 않음")
    void paperDoesNotReadSearchData() {
        assertThat(SOURCES.values()).as("feature.paper 패키지가 있음")
                .anyMatch(source -> source.pkg().equals("com.macrodash.feature.paper"));
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (!source.pkg().equals("com.macrodash.feature.paper") && !source.pkg().startsWith("com.macrodash.feature.paper.")) {
                return;
            }
            Matcher matcher = SEARCH_DATA.matcher(CODE.get(file));
            while (matcher.find()) {
                found.add(source.simpleName() + ": " + matcher.group());
            }
            source.refs().stream().filter(ref -> ref.startsWith("com.macrodash.feature.search.")
                            || ref.equals("com.macrodash.store.SearchWatchStore") || ref.equals("com.macrodash.store.SearchExcludeStore"))
                    .forEach(ref -> found.add(source.simpleName() + " → " + ref));
        });
        assertThat(found).isEmpty();
        assertThat(SEARCH_DATA.matcher("readObservationsBetween(Datasets.OBS_SEARCH_FEED_HEADLINE, from, null)").find())
                .as("규칙이 실제로 잡는지").isTrue();
        assertThat(SEARCH_DATA.matcher("SELECT 1 FROM search_watch_items").find()).isTrue();
        assertThat(SEARCH_DATA.matcher("researchNotes searchable").find()).as("다른 낱말은 잡지 않음").isFalse();
    }

    /** 한국 규칙 계좌 되돌아보기(ADR 0055)를 참조할 수 있는 파일 — 순수 계산·서비스·컨트롤러뿐. */
    private static final Set<String> LOOKBACK_ALLOWED = Set.of("RulesLookback", "RulesLookbackService", "PaperLookbackController");
    private static final Pattern LOOKBACK = Pattern.compile("\\bRulesLookback\\w*");

    @Test
    @DisplayName("한국 규칙 계좌 되돌아보기는 모의 매매의 입력이 아니다 — 계산·서비스·컨트롤러 밖(결정·장중 패킷·복기 입력·규칙 계산·장부·실제 매매 포함)에서 "
            + "RulesLookback*을 참조하지 않음(ADR 0055 결정 2)")
    void rulesLookbackIsNotAnInput() {
        assertThat(SOURCES.values()).extracting(Source::simpleName).as("허용 목록이 실제 파일").containsAll(LOOKBACK_ALLOWED);
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (LOOKBACK_ALLOWED.contains(source.simpleName())) {
                return;
            }
            Matcher matcher = LOOKBACK.matcher(CODE.get(file));
            while (matcher.find()) {
                found.add(source.simpleName() + ": " + matcher.group());
            }
        });
        assertThat(found).isEmpty();
        assertThat(LOOKBACK.matcher("var view = lookback.lookback(\"KR\"); new RulesLookbackService(store, data, markets)").find())
                .as("규칙이 실제로 잡는지").isTrue();
        assertThat(LOOKBACK.matcher("KrRuleBookService rulesLookup").find()).as("다른 낱말은 잡지 않음").isFalse();
    }

    /** 상관계수의 구간과 국면 전환 뒤의 움직임(ADR 0062)을 계산하거나 부를 수 있는 파일 — 순수 계산과 두 화면의 서비스뿐. */
    private static final Set<String> STAT_NOTES_ALLOWED = Set.of("CorrelationInterval", "AnalyticsService", "ForwardReturns", "RegimeLogService");
    private static final Pattern STAT_NOTES = Pattern.compile("\\bCorrelationInterval\\b|\\bsessionEntry\\b|\\bsessionReturn\\b");

    @Test
    @DisplayName("상관계수의 구간과 국면 전환 뒤의 움직임은 모의 매매·AI의 입력이 아니다 — 계산과 두 화면의 서비스 밖에서 참조하지 않음(ADR 0062)")
    void statNotesAreNotAnInput() {
        assertThat(SOURCES.values()).extracting(Source::simpleName).as("허용 목록이 실제 파일").containsAll(STAT_NOTES_ALLOWED);
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            if (STAT_NOTES_ALLOWED.contains(source.simpleName())) {
                return;
            }
            Matcher matcher = STAT_NOTES.matcher(CODE.get(file));
            while (matcher.find()) {
                found.add(source.simpleName() + ": " + matcher.group());
            }
        });
        assertThat(found).isEmpty();
        assertThat(STAT_NOTES.matcher("ForwardReturns.sessionReturn(closes, entry, 5)").find()).as("규칙이 실제로 잡는지").isTrue();
        assertThat(STAT_NOTES.matcher("int lastSession = sessions.size();").find()).as("다른 낱말은 잡지 않음").isFalse();
    }

    /** 13F 즐겨찾기 자료(ADR 0048) — 표·저장소·카탈로그·서비스. */
    private static final Pattern FAVORITE_DATA = Pattern.compile(
            "\\bsec13f_favorites\\b|Sec13FFavoriteStore|Sec13FFavoriteService|InstitutionCatalog");

    @Test
    @DisplayName("모의 매매·AI 리포트 원문·AI(feature.paper·snapshot·ai)는 13F 즐겨찾기를 읽지 않는다 — 기본 12곳 상수(Institutions)만(ADR 0048 불변식 1)")
    void paperSnapshotAiDoNotReadFavorites() {
        List<String> found = new ArrayList<>();
        SOURCES.forEach((file, source) -> {
            String pkg = source.pkg();
            boolean guarded = Stream.of("com.macrodash.feature.paper", "com.macrodash.feature.snapshot", "com.macrodash.feature.ai")
                    .anyMatch(root -> pkg.equals(root) || pkg.startsWith(root + "."));
            if (!guarded) {
                return;
            }
            Matcher matcher = FAVORITE_DATA.matcher(CODE.get(file));
            while (matcher.find()) {
                found.add(source.simpleName() + ": " + matcher.group());
            }
            source.refs().stream().filter(ref -> ref.equals("com.macrodash.feature.institution.InstitutionCatalog")
                            || ref.equals("com.macrodash.feature.institution.Sec13FFavoriteService")
                            || ref.equals("com.macrodash.store.Sec13FFavoriteStore"))
                    .forEach(ref -> found.add(source.simpleName() + " → " + ref));
        });
        assertThat(found).isEmpty();
        assertThat(FAVORITE_DATA.matcher("SELECT cik FROM sec13f_favorites").find()).as("규칙이 실제로 잡는지").isTrue();
    }

    private static final String BROKERAGE = "com.macrodash.feature.brokerage";

    /**
     * 실제 계좌(토스증권, ADR 0025)는 다른 기능과 주고받지 않습니다 — 모의 장부·패킷·프롬프트·복기·알림·AI 리포트로 가는 길이 없게. 저장하지
     * 않으므로 store·read도 쓰지 않습니다. 문자열·저장본을 거친 흐름은 이 시험이 못 보므로 저장하지 않는 것이 함께 지키는 조건입니다.
     */
    @Test
    @DisplayName("실제 계좌(feature.brokerage)는 고립 — 다른 패키지가 참조하지 않고, 자기는 자기 패키지·CollectorClient·config·support·Kst만 쓴다")
    void brokerageIsIsolated() {
        assertThat(SOURCES.values()).as("feature.brokerage 패키지가 있음")
                .anyMatch(source -> source.pkg().equals(BROKERAGE));
        List<String> inbound = new ArrayList<>();
        SOURCES.values().forEach(source -> {
            if (source.pkg().equals(BROKERAGE) || source.pkg().startsWith(BROKERAGE + ".")) {
                return;
            }
            source.refs().stream().filter(ref -> ref.startsWith(BROKERAGE + "."))
                    .forEach(ref -> inbound.add(source.simpleName() + " → " + ref));
        });
        assertThat(inbound).as("feature.brokerage를 참조하는 다른 패키지").isEmpty();
        assertThat(violations(BROKERAGE, ref -> isOurs(ref)
                && !ref.startsWith(BROKERAGE + ".")
                && !ref.equals("com.macrodash.collector.CollectorClient")
                && !startsWithAny(ref, "com.macrodash.config.", "com.macrodash.support.")
                && !ref.equals("com.macrodash.Kst") && !ref.startsWith("com.macrodash.Kst.")))
                .as("feature.brokerage가 쓰는 우리 패키지").isEmpty();
    }

    private static final String REALTRADE = "com.macrodash.feature.realtrade";
    /** 실제 매매만 쓰는 기반 클래스(ADR 0028 명세 §7.1) — 다른 패키지가 참조하면 실제 주문 경로가 밖으로 새는 것입니다. */
    private static final List<String> REALTRADE_ONLY = List.of("com.macrodash.store.RealTradeStore",
            "com.macrodash.collector.CollectorTradeClient", "com.macrodash.store.ManualAccountStore");
    /** feature.realtrade가 쓸 수 있는 우리 클래스(그 중첩 레코드 포함)와 패키지(명세 §7.1 허용 목록). */
    private static final List<String> REALTRADE_ALLOWED_CLASSES = List.of("com.macrodash.store.RealTradeStore",
            "com.macrodash.store.ManualAccountStore",
            "com.macrodash.collector.CollectorTradeClient", "com.macrodash.feature.paper.PaperMirrorService",
            "com.macrodash.feature.paper.PaperTelegram", "com.macrodash.feature.auth.AuthService", "com.macrodash.Kst");
    private static final List<String> REALTRADE_ALLOWED_PACKAGES = List.of("com.macrodash.config.", "com.macrodash.support.",
            "com.macrodash.analytics.");

    /**
     * 실제 매매(토스증권 실제 계좌가 모의 한국 책을 따라 주문, ADR 0028)는 고립 — 다른 패키지는 realtrade·그 저장소·그 수집기 클라이언트를 참조하지 못하고(모의
     * 장부·패킷·프롬프트·복기로 실제 계좌 자료가 가는 길이 없게, 주문 경로가 늘지 않게), realtrade는 모의를 공개 창({@code PaperMirrorService})으로만 봅니다
     * (PaperStore·StoreReader·다른 paper 클래스 금지). brokerage 고립 규칙은 그대로입니다.
     */
    @Test
    @DisplayName("실제 매매(feature.realtrade)는 고립 — 아무도 realtrade·RealTradeStore·CollectorTradeClient를 참조하지 않고, realtrade는 명세 §7.1 허용 목록만 쓴다")
    void realtradeIsIsolated() {
        assertThat(SOURCES.values()).as("feature.realtrade 패키지가 있음")
                .anyMatch(source -> source.pkg().equals(REALTRADE));
        List<String> inbound = new ArrayList<>();
        SOURCES.values().forEach(source -> {
            if (source.pkg().equals(REALTRADE) || source.pkg().startsWith(REALTRADE + ".")
                    || REALTRADE_ONLY.contains(source.pkg() + "." + source.simpleName())) {
                return;
            }
            source.refs().stream().filter(ref -> ref.startsWith(REALTRADE + ".") || REALTRADE_ONLY.stream()
                            .anyMatch(only -> ref.equals(only) || ref.startsWith(only + ".")))
                    .forEach(ref -> inbound.add(source.simpleName() + " → " + ref));
        });
        assertThat(inbound).as("feature.realtrade·RealTradeStore·CollectorTradeClient를 참조하는 다른 패키지").isEmpty();
        assertThat(violations(REALTRADE, ref -> isOurs(ref)
                && !ref.startsWith(REALTRADE + ".")
                && REALTRADE_ALLOWED_CLASSES.stream().noneMatch(allowed -> ref.equals(allowed) || ref.startsWith(allowed + "."))
                && !startsWithAny(ref, REALTRADE_ALLOWED_PACKAGES.toArray(new String[0]))))
                .as("feature.realtrade가 쓰는 우리 패키지").isEmpty();
    }

    // ------------------------------------------------------------------ 문답·계좌 카드·새 시장 자료(ADR 0059·0060·0061)

    private static final String ASK = "com.macrodash.feature.ask";
    /** 텔레그램 문답. */
    private static final String ASK_BOT = "com.macrodash.feature.askbot";
    /** 모의 매매·실제 매매·AI(리포트 원문 포함) — 문답과 새 시장 자료를 모르는 쪽. */
    private static final List<String> TRADING_AND_AI = List.of("com.macrodash.feature.paper", REALTRADE, "com.macrodash.feature.ai",
            "com.macrodash.feature.snapshot");
    /** 시장 폭·금리 경로의 저장본 — 카탈로그 상수와 이름 문자열. */
    private static final Pattern BREADTH_RATE_PATH_DATA = Pattern.compile("\\bSNAP_US_BREADTH\\b|\\bTS_US_BREADTH\\b|\\bSNAP_FED_FUNDS_FUTURES\\b"
            + "|\"market\\.breadth\\.spx\"|\"spx_breadth\"|\"market\\.fed_funds_futures\"");

    /** 이 이름을 본문(주석 제외)에 적어도 되는 파일 — 실제 계좌의 값이 지나가는 길 전부입니다. */
    private static final Map<String, Set<String>> ACCOUNT_CARD_FILES = Map.of(
            "AccountAnswerSource", Set.of("com.macrodash.support.AccountAnswerSource", REALTRADE + ".RealAccountAnswers",
                    ASK + ".AskAccountCards", ASK + ".AskAccountController"),
            "AskAccountCards", Set.of(ASK + ".AskAccountCards", ASK + ".AskAccountController"));
    private static final Pattern ACCOUNT_CARDS = Pattern.compile("\\b(?:AccountAnswerSource|RealAccountAnswers|AskAccountCards|AskAccountController)\\b");
    private static final Pattern AI_SERVICE = Pattern.compile("\\bAiService\\b");

    @Test
    @DisplayName("모의 매매·실제 매매·AI(feature.paper·realtrade·ai·snapshot)는 문답(feature.ask·askbot)과 새 두 저장본(시장 폭·금리 경로)을 모른다 — 모의 매매의 입력·AI 리포트가 바뀌지 않게(ADR 0059·0061)")
    void tradingAndAiDoNotKnowAskOrNewMarketData() {
        assertThat(ourCode().flatMap(file -> askOrNewMarketData(file).stream()).toList()).isEmpty();

        assertThat(askOrNewMarketData(new CodeFile("com.macrodash.feature.paper", "PacketBuilder", "read(Datasets.SNAP_US_BREADTH)"))).as("규칙이 실제로 잡는지").hasSize(1);
        assertThat(askOrNewMarketData(new CodeFile("com.macrodash.feature.snapshot", "X", "read(\"market.fed_funds_futures\")"))).hasSize(1);
        assertThat(askOrNewMarketData(new CodeFile("com.macrodash.feature.ai", "X", "import com.macrodash.feature.ask.AskService;"))).hasSize(1);
        assertThat(askOrNewMarketData(new CodeFile(REALTRADE, "X", "com.macrodash.feature.askbot.AskBot bot"))).hasSize(1);
        assertThat(askOrNewMarketData(new CodeFile("com.macrodash.feature.macro", "BreadthService", "read(Datasets.SNAP_US_BREADTH)"))).as("화면 쪽은 읽음").isEmpty();
        assertThat(askOrNewMarketData(new CodeFile("com.macrodash.feature.paper", "X", "PaperAskReader task(asks) SNAP_ECON_CALENDAR_TV"))).as("다른 이름은 잡지 않음").isEmpty();
    }

    private static List<String> askOrNewMarketData(CodeFile file) {
        if (TRADING_AND_AI.stream().noneMatch(file::in)) {
            return List.of();
        }
        List<String> found = new ArrayList<>(file.matches(BREADTH_RATE_PATH_DATA));
        found.addAll(file.matches(Pattern.compile("com\\.macrodash\\.feature\\.ask(?:bot)?\\.\\w+")));
        return found;
    }

    @Test
    @DisplayName("문답(feature.ask)은 모의 매매를 PaperAskReader로만 읽고, 텔레그램 문답(feature.askbot)은 거기에 PaperTelegram까지만 쓴다(ADR 0059)")
    void askReadsPaperOnlyThroughItsReader() {
        assertThat(ourCode().flatMap(file -> paperBeyondTheReader(file).stream()).toList()).isEmpty();

        assertThat(paperBeyondTheReader(new CodeFile(ASK, "AskService", "import com.macrodash.feature.paper.PaperAskReader;"))).isEmpty();
        assertThat(paperBeyondTheReader(new CodeFile(ASK, "AskService", "import com.macrodash.feature.paper.PaperTelegram;"))).as("규칙이 실제로 잡는지").hasSize(1);
        assertThat(paperBeyondTheReader(new CodeFile(ASK, "AskService", "import com.macrodash.feature.paper.*;"))).as("통째로 가져오기").hasSize(1);
        assertThat(paperBeyondTheReader(new CodeFile(ASK, "AskService", "import com.macrodash.store.PaperStore;"))).as("저장소를 바로 읽기").hasSize(1);
        assertThat(paperBeyondTheReader(new CodeFile(ASK_BOT, "AskBot", "import com.macrodash.feature.paper.PaperTelegram;\n"
                + "import com.macrodash.feature.paper.PaperAskReader;"))).isEmpty();
        assertThat(paperBeyondTheReader(new CodeFile(ASK_BOT, "AskBot", "import com.macrodash.feature.paper.PaperBooks;"))).hasSize(1);
    }

    private static List<String> paperBeyondTheReader(CodeFile file) {
        if (!file.in(ASK) && !file.in(ASK_BOT)) {
            return List.of();
        }
        List<String> allowed = file.in(ASK_BOT) ? List.of("PaperAskReader", "PaperTelegram") : List.of("PaperAskReader");
        List<String> found = new ArrayList<>(file.matches(Pattern.compile("com\\.macrodash\\.feature\\.paper\\.(?!(?:" + String.join("|", allowed) + ")\\b)[\\w*]+")));
        found.addAll(file.matches(Pattern.compile("com\\.macrodash\\.store\\.(?:Paper\\w*|BriefingStore)")));
        return found;
    }

    /**
     * 실제 계좌의 값이 지나가는 길을 파일 넷으로 묶습니다(ADR 0060) — 인터페이스·구현·카드 서비스·컨트롤러. 문답의 모델 입력·텔레그램·모의 매매는 이 이름을 모릅니다.
     * 카드 서비스({@code AskAccountCards})를 쓰는 파일도 자신과 컨트롤러뿐입니다(인터페이스를 우회해 카드를 얻는 길을 막음).
     */
    @Test
    @DisplayName("계좌 카드(AccountAnswerSource)를 아는 파일은 인터페이스·구현·카드 서비스·컨트롤러 넷뿐이고, 카드 서비스를 쓰는 파일은 컨트롤러뿐이다(ADR 0060)")
    void accountAnswersReachOnlyTheAskCards() {
        assertThat(ourCode().flatMap(file -> accountCardLeaks(file).stream()).toList()).isEmpty();
        // 넷이 다 있어야 합니다 — 이름을 바꾸면 규칙이 조용히 비지 않게.
        assertThat(ourCode().filter(file -> !file.matches(Pattern.compile("\\bAccountAnswerSource\\b")).isEmpty()).map(CodeFile::fullName).toList())
                .containsExactlyInAnyOrderElementsOf(ACCOUNT_CARD_FILES.get("AccountAnswerSource"));

        assertThat(accountCardLeaks(new CodeFile(ASK, "AskService", "private final AccountAnswerSource source;"))).as("규칙이 실제로 잡는지").hasSize(1);
        assertThat(accountCardLeaks(new CodeFile(ASK, "AskService", "private final AskAccountCards cards;"))).as("카드 서비스로 돌아가기").hasSize(1);
        assertThat(accountCardLeaks(new CodeFile(ASK_BOT, "AskBot", "import com.macrodash.support.AccountAnswerSource.Card;"))).hasSize(1);
        assertThat(accountCardLeaks(new CodeFile("com.macrodash.feature.paper", "AskAccountCards", "AccountAnswerSource source;"))).as("이름만 같은 다른 패키지의 파일").hasSize(1);
        assertThat(accountCardLeaks(new CodeFile(ASK, "AskService", "config.accountCards()"))).as("스위치 값은 읽어도 됨").isEmpty();
    }

    private static List<String> accountCardLeaks(CodeFile file) {
        List<String> found = new ArrayList<>();
        ACCOUNT_CARD_FILES.forEach((name, allowed) -> {
            if (!allowed.contains(file.fullName())) {
                found.addAll(file.matches(Pattern.compile("\\b" + name + "\\b")));
            }
        });
        return found;
    }

    @Test
    @DisplayName("문답에서 모델을 부르는 파일(AiService를 쓰는 파일)은 계좌 카드를 모른다 — 실제 계좌·ISA의 값이 모델 입력으로 가는 길이 없음(ADR 0060)")
    void askModelInputDoesNotKnowAccounts() {
        assertThat(ourCode().flatMap(file -> accountsNextToTheModel(file).stream()).toList()).isEmpty();

        assertThat(accountsNextToTheModel(new CodeFile(ASK, "AskAccountCards", "AccountAnswerSource source; AiService ai;"))).as("규칙이 실제로 잡는지").hasSize(1);
        assertThat(accountsNextToTheModel(new CodeFile(ASK_BOT, "AskBot", "AiService ai; AskAccountController c;"))).hasSize(1);
        assertThat(accountsNextToTheModel(new CodeFile(ASK, "AskAccountCards", "AccountAnswerSource source;"))).as("모델을 부르지 않으면 상관없음").isEmpty();
        assertThat(accountsNextToTheModel(new CodeFile(ASK, "AskService", "AiService ai; config.accountCards()"))).isEmpty();
    }

    private static List<String> accountsNextToTheModel(CodeFile file) {
        if ((!file.in(ASK) && !file.in(ASK_BOT)) || file.matches(AI_SERVICE).isEmpty()) {
            return List.of();
        }
        return file.matches(ACCOUNT_CARDS);
    }

    /** 파일 하나의 본문(주석 제외) — 위 네 규칙이 실제 소스와 지어낸 소스를 같은 함수로 판정하게. */
    private record CodeFile(String pkg, String simpleName, String code) {
        String fullName() {
            return pkg + "." + simpleName;
        }

        /** 이 패키지(하위 포함)의 파일인가. */
        boolean in(String root) {
            return pkg.equals(root) || pkg.startsWith(root + ".");
        }

        /** 본문에서 걸린 낱말(겹치면 하나) — '파일: 낱말'. */
        List<String> matches(Pattern pattern) {
            Set<String> found = new TreeSet<>();
            Matcher matcher = pattern.matcher(code);
            while (matcher.find()) {
                found.add(simpleName + ": " + matcher.group());
            }
            return List.copyOf(found);
        }
    }

    private static Stream<CodeFile> ourCode() {
        return SOURCES.entrySet().stream().map(e -> new CodeFile(e.getValue().pkg(), e.getValue().simpleName(), CODE.get(e.getKey())));
    }

    @Test
    @DisplayName("기능 사이 의존에 순환이 없다")
    void noCyclesBetweenFeatures() {
        Map<String, Set<String>> graph = new HashMap<>();
        SOURCES.values().forEach(source -> {
            if (!source.pkg().startsWith("com.macrodash.feature.")) {
                return;
            }
            Set<String> edges = graph.computeIfAbsent(source.pkg(), key -> new TreeSet<>());
            for (String ref : source.refs()) {
                if (ref.startsWith("com.macrodash.feature.")) {
                    String target = packageOf(ref);
                    if (!target.equals(source.pkg())) {
                        edges.add(target);
                    }
                }
            }
        });
        assertThat(graph).as("기능 패키지를 찾지 못했습니다").isNotEmpty();
        for (String start : graph.keySet()) {
            assertThat(cycleFrom(start, graph, new ArrayList<>(), new HashSet<>())).as("순환").isNull();
        }
    }

    /**
     * 기능만 보면 기반 패키지를 거쳐 도는 순환을 놓칩니다 — 설정 값(AppProperties)과 인증 필터 배선(WebConfig)이
     * 한 패키지(config)에 있어 config ↔ feature.auth, config → web → read → collector → config가 돌았습니다
     * (2026-10, jdeps 패키지 그래프로 발견).
     */
    @Test
    @DisplayName("패키지 사이 의존에 순환이 없다 — 기반 패키지(config·web·read·collector 등) 포함")
    void noCyclesBetweenPackages() {
        Map<String, Set<String>> graph = new TreeMap<>();
        SOURCES.values().forEach(source -> {
            Set<String> edges = graph.computeIfAbsent(source.pkg(), key -> new TreeSet<>());
            for (String ref : source.refs()) {
                if (isOurs(ref)) {
                    String target = packageOf(ref);
                    if (!target.equals(source.pkg())) {
                        edges.add(target);
                    }
                }
            }
        });
        List<List<String>> cycles = new ArrayList<>();
        for (String start : graph.keySet()) {
            List<String> cycle = cycleFrom(start, graph, new ArrayList<>(), new HashSet<>());
            if (cycle != null) {
                cycles.add(cycle);
            }
        }
        assertThat(cycles).as("패키지 순환").isEmpty();
    }

    // ------------------------------------------------------------------ 보조

    /** 패키지(하위 포함) 안의 파일 중 {@code bad}에 걸리는 참조 목록. */
    private static List<String> violations(String pkg, java.util.function.Predicate<String> bad) {
        List<String> found = new ArrayList<>();
        SOURCES.values().forEach(source -> {
            if (source.pkg().equals(pkg) || source.pkg().startsWith(pkg + ".")) {
                source.refs().stream().filter(bad).forEach(ref -> found.add(source.simpleName() + " → " + ref));
            }
        });
        return found;
    }

    private static boolean isOurs(String ref) {
        return ref.startsWith("com.macrodash.");
    }

    /** 최상위 패키지의 클래스(com.macrodash.Kst 등). */
    private static boolean isRootClass(String ref) {
        return ref.matches("com\\.macrodash\\.[A-Z]\\w*(\\..*)?");
    }

    /** 참조가 가리키는 패키지: 대문자로 시작하는 조각(클래스) 앞까지, 와일드카드면 .* 앞까지. */
    static String packageOf(String ref) {
        StringBuilder out = new StringBuilder();
        for (String part : ref.split("\\.")) {
            if (part.equals("*") || Character.isUpperCase(part.charAt(0))) {
                break;
            }
            out.append(out.isEmpty() ? "" : ".").append(part);
        }
        return out.toString();
    }

    private static boolean startsWithAny(String ref, String... prefixes) {
        for (String prefix : prefixes) {
            if (ref.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /** start에서 출발해 다시 start로 돌아오는 경로가 있으면 그 경로, 없으면 null. */
    private static List<String> cycleFrom(String node, Map<String, Set<String>> graph,
                                          List<String> path, Set<String> seen) {
        path.add(node);
        for (String next : graph.getOrDefault(node, Set.of())) {
            if (next.equals(path.get(0))) {
                List<String> cycle = new ArrayList<>(path);
                cycle.add(next);
                return cycle;
            }
            if (seen.add(next)) {
                List<String> found = cycleFrom(next, graph, path, seen);
                if (found != null) {
                    return found;
                }
            }
        }
        path.remove(path.size() - 1);
        return null;
    }
}
