package com.macrodash.feature.institution;

import com.macrodash.read.ComputedCache;
import com.macrodash.support.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 기관 13F 포트폴리오 · 13F 교집합 · 기관 13F 스타일·위험.
 *
 * <pre>
 *  GET /api/sec13f/*   기관 목록(기본 12곳 + 즐겨찾기)·포트폴리오·교집합·공통 신규 매수
 *  GET·POST·PATCH·DELETE /api/sec13f/favorites*   (운영자) 13F 즐겨찾기 이름 검색·더하기·표시 이름·설명 고치기·지우기(ADR 0048)
 *  GET /api/guru/*     기관 성격·유사도·보유 기관 검색·위험 (경로는 호환을 위해 guru 유지)
 * </pre>
 */
@RestController
@RequestMapping("/api")
public class InstitutionController {

    private final Sec13FService sec13f;
    private final GuruService guru;
    private final Sec13FFavoriteService favorites;

    private final ComputedCache cache;

    public InstitutionController(Sec13FService sec13f, GuruService guru, Sec13FFavoriteService favorites, ComputedCache cache) {
        this.sec13f = sec13f;
        this.guru = guru;
        this.favorites = favorites;
        this.cache = cache;
    }

    /** 즐겨찾기 더하기 본문 — CIK(숫자 1~10자리), 표시 이름·설명(선택). */
    public record FavoriteRequest(String cik, String displayName, String description) {
    }

    // ------------------------------------------------------- 13F
    /** 기관 목록 — {@code institutions}(기본 12곳, 지금 모양 그대로)와 {@code favorites}(13F 즐겨찾기 — ADR 0048). */
    @GetMapping("/sec13f/institutions")
    public Map<String, Object> institutions(HttpServletRequest request) {
        Map<String, Object> out = new LinkedHashMap<>(Institutions.list());
        CurrentUser user = CurrentUser.of(request);
        // 운영자에게만 즐겨찾기마다 그 기관의 13F 신규 편입 알림 규칙 수(지울 때 함께 지워지는 수 — 확인 창)
        out.put("favorites", favorites.listEntries(user != null && user.isOwner()));
        out.put("favoriteLimit", InstitutionCatalog.FAVORITE_LIMIT);
        return out;
    }

    /** (운영자) 이름 → 13F-HR 제출 기관 후보(SEC — 누를 때만). */
    @GetMapping("/sec13f/favorites/search")
    public ResponseEntity<Map<String, Object>> searchFavorites(@RequestParam(required = false) String q, HttpServletRequest request) {
        return respond(favorites.search(CurrentUser.of(request), q));
    }

    /** (운영자) 즐겨찾기 더하기 — SEC 확인과 그 기관의 13F 수집을 기다림(상한 넘으면 '수집 중'). */
    @PostMapping("/sec13f/favorites")
    public ResponseEntity<Map<String, Object>> addFavorite(@RequestBody(required = false) FavoriteRequest body, HttpServletRequest request) {
        FavoriteRequest given = body == null ? new FavoriteRequest(null, null, null) : body;
        return respond(favorites.add(CurrentUser.of(request), given.cik(), given.displayName(), given.description()));
    }

    /** 즐겨찾기 표시 이름·설명 고치기 본문 — 두 칸을 받은 값으로 바꿈(비우면 SEC 이름·설명 없음). */
    public record FavoriteLabelsRequest(String displayName, String description) {
    }

    /** (운영자) 즐겨찾기 표시 이름·설명 고치기 — SEC를 부르지 않음. */
    @PatchMapping("/sec13f/favorites/{cik}")
    public ResponseEntity<Map<String, Object>> editFavorite(@PathVariable String cik,
                                                            @RequestBody(required = false) FavoriteLabelsRequest body,
                                                            HttpServletRequest request) {
        FavoriteLabelsRequest given = body == null ? new FavoriteLabelsRequest(null, null) : body;
        return respond(favorites.editLabels(CurrentUser.of(request), cik, given.displayName(), given.description()));
    }

    /** (운영자) 즐겨찾기 지우기 — 13F 저장본은 남김. */
    @DeleteMapping("/sec13f/favorites/{cik}")
    public ResponseEntity<Map<String, Object>> removeFavorite(@PathVariable String cik, HttpServletRequest request) {
        return respond(favorites.remove(CurrentUser.of(request), cik));
    }

    private static ResponseEntity<Map<String, Object>> respond(Sec13FFavoriteService.Result result) {
        return ResponseEntity.status(result.status()).body(result.body());
    }

    @GetMapping("/sec13f/portfolio")
    public Map<String, Object> portfolio(@RequestParam String cik,
                                         @RequestParam(defaultValue = "8") int quarters,
                                         @RequestParam(defaultValue = "30") int topN) {
        // 비중 추이가 8분기 전체 보유를 증권 단위로 묶어(QA-112·121) 요청마다 계산이 커서, 같은 저장본이면 다시 계산하지 않습니다.
        // 추적하지 않는 CIK는 예외(400)라 캐시에 남지 않습니다. 응답에 수집 뒤 지난 시간(ageSeconds)이 있어 입력 규칙(QA-1040)이 아니라
        // 저장본 버전·60초 규칙 그대로입니다.
        return cache.get("sec13f.portfolio:" + cik + ":" + quarters + ":" + topN,
                () -> sec13f.portfolio(cik, quarters, topN));
    }

    @GetMapping("/sec13f/consensus")
    public Map<String, Object> consensus(
            @RequestParam(required = false) String ciks,
            @RequestParam(required = false) String reportDate,
            @RequestParam(defaultValue = "2") int minHolders,
            @RequestParam(defaultValue = "30") int topN) {
        List<String> selected = selectedCiks(ciks);
        // 13F 저장본과 즐겨찾기 목록만 읽고 '지금 기준' 값이 없어, 그 입력이 그대로인 동안 다시 계산하지 않습니다(입력 규칙 — QA-1040).
        return cache.get("sec13f.consensus:" + selected + ":" + reportDate + ":" + minHolders + ":" + topN, sec13f.inputVersion(),
                () -> sec13f.consensus(selected, reportDate, minHolders, topN));
    }

    /** 이번 분기에 여러 기관이 함께 새로 담은 종목. */
    @GetMapping("/sec13f/new-buys")
    public Map<String, Object> newBuys(
            @RequestParam(required = false) String ciks,
            @RequestParam(required = false) String reportDate,
            @RequestParam(defaultValue = "3") int minHolders) {
        List<String> selected = selectedCiks(ciks);
        return cache.get("sec13f.newBuys:" + selected + ":" + reportDate + ":" + minHolders, sec13f.inputVersion(),
                () -> sec13f.newBuys(selected, reportDate, minHolders));
    }

    // ------------------------------------------------- 기관 스타일·위험
    /**
     * 기관별 성격 요약 (집중도·유효 종목 수·회전율).
     *
     * <p>스타일 요약·유사도·보유 색인은 13F 저장본과 즐겨찾기 목록만 읽고 응답에 '지금 기준' 값이 없습니다. 그 입력의 판이 같은 동안은 다른 저장본이
     * 새로 수집돼도, 60초가 지나도 다시 계산하지 않습니다(입력 규칙 — QA-1040, ADR 0052. 예전에는 화면을 열 때 거의 매번 13F 저장본을 DB에서 다시 읽음).
     */
    @GetMapping("/guru/profiles")
    public Map<String, Object> guruProfiles() {
        return cache.get("guru.profiles", guru.inputVersion(), guru::profiles);
    }

    /** 기관 간 유사도 행렬 (겹침 비중 + 코사인). */
    @GetMapping("/guru/similarity")
    public Map<String, Object> guruSimilarity() {
        return cache.get("guru.similarity", guru.inputVersion(), guru::similarity);
    }

    /** 이 종목을 누가 들고 있나 (13F 공시 이름 일부로 검색). */
    @GetMapping("/guru/holders")
    public Map<String, Object> guruHolders(@RequestParam(required = false) String q) {
        // 응답은 검색어마다 달라 캐시하지 않고, 검색어와 상관없는 보유 목록만 캐시합니다. 예전에는 요청마다 12개 기관
        // 저장본을 다시 읽어 걸렀고, 파싱 캐시가 빈 재기동 직후에는 서로 다른 검색어가 몰리면 각자 13F 저장본(약 17.7MB)을
        // 다시 풀었습니다(QA-133). 빈 검색어는 안내 문구만 내므로 목록을 만들지 않습니다.
        List<GuruService.HoldingRow> index = q == null || q.isBlank()
                ? List.of()
                : cache.get("guru.holders.index", guru.inputVersion(), guru::holdersIndex);
        return guru.holders(index, q);
    }

    /**
     * 구루 포트폴리오의 위험 지표.
     *
     * <p>13F에는 티커가 없어 이름으로 가격을 찾습니다. 매핑표에 없는 종목은
     * 빠지며, 덮은 비중이 응답의 coverage에 항상 들어 있습니다.
     */
    @GetMapping("/guru/risk")
    public Map<String, Object> guruRisk(
            @RequestParam String cik,
            @RequestParam(defaultValue = "SPY") String benchmark,
            @RequestParam(defaultValue = "1") int years) {
        // 가격 저장본·오늘 날짜에 기대고 응답에 수집 뒤 지난 시간(ageSeconds)이 있어 저장본 버전·60초 규칙 그대로입니다.
        return cache.get("guru.risk:" + cik + ":" + benchmark + ":" + years, () -> guru.risk(cik, benchmark, years));
    }

    /** 쉼표로 구분한 CIK 목록(같은 CIK는 한 번만). 비어 있으면 기본 12곳입니다(즐겨찾기는 고른 것만 — ADR 0048 단계 3). */
    private static List<String> selectedCiks(String ciks) {
        return (ciks == null || ciks.isBlank())
                ? Institutions.ciks()
                : Arrays.stream(ciks.split(",")).map(String::trim).filter(s -> !s.isBlank()).distinct().toList();
    }
}
