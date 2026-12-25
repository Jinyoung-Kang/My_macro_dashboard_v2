package com.macrodash.feature.paper;

import com.macrodash.store.FrameGraphStore;
import com.macrodash.store.PaperStore;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.Kst;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 프레임 그래프의 판(ADR 0057) — 프레임 본문 옆의 분류·조건·링크·주제 요약 문서를 읽고, 검사하고, 판({@code rev})으로 쌓습니다.
 *
 * <p><b>그래프만 고치면 프레임 판 번호가 오르지 않고, 어떤 호출의 시스템 프롬프트도 바뀌지 않습니다</b> — 펼치기 스위치가 생기기 전까지 그래프를
 * 읽는 렌더링이 없습니다(명세 §5의 FULL). 그래서 이 저장은 실험 조건의 경계가 아닙니다. 다만 펼치기를 ON으로 켠 계좌가 있는 동안에는 그래프도
 * 그 계좌의 입력이 되므로, 그때의 저장은 '경계임을 안다'는 확인 값({@code boundaryAck})을 받아야 합니다(명세 §9-1).
 *
 * <p>V48 전의 DB에서는 그래프 기능만 꺼진 것으로 답합니다({@code graphReady:false} — 500이 아님). 모의 매매 표 자체가 없으면
 * {@code available:false}입니다.
 */
@Service
public class FrameGraphService {

    private static final Logger log = LoggerFactory.getLogger(FrameGraphService.class);
    static final int CHANGELOG_MAX = 10_000;
    /** 코드가 아는 조건 코드 — 펼치기(단계 3)에서 더합니다. 지금은 없어 {@code appliesWhen}은 비어 있어야 합니다. */
    static final Set<String> CONDITION_CODES = Set.of();

    private final PaperStore store;
    private final FrameGraphStore graphs;
    private final FrameworkService framework;
    private final ObjectMapper mapper;
    /** 새 판 저장이 같은 번호를 두고 겹치지 않게(백엔드는 한 프로세스 — 기본키가 마지막 방어선). */
    private final ReentrantLock writing = new ReentrantLock();

    public FrameGraphService(PaperStore store, FrameGraphStore graphs, FrameworkService framework, ObjectMapper mapper) {
        this.store = store;
        this.graphs = graphs;
        this.framework = framework;
        this.mapper = mapper;
    }

    /**
     * 지금 그래프 판 — 표가 비었으면 빈 문서를 rev 0으로 시드합니다(여러 번·동시에 불려도 한 행).
     *
     * @return 그래프 표가 없으면(V48 전) empty
     */
    public Optional<FrameGraphStore.Rev> current() {
        if (!graphs.ready()) {
            return Optional.empty();
        }
        Optional<FrameGraphStore.Rev> found = graphs.current();
        if (found.isPresent()) {
            return found;
        }
        FrameworkService.Frame frame = framework.current();
        ObjectNode empty = FrameGraph.empty(mapper, frame.version());
        graphs.insertIfAbsent(new FrameGraphStore.Rev(0, frame.version(), empty, FrameGraph.hash(empty), "", 0,
                "빈 그래프(모든 노드가 기본값 — 지금과 같은 동작)", null, null));
        return graphs.current();
    }

    /**
     * GET /api/paper/framework/graph — 지금 그래프 판, 지도, 판 이력, 노드별 사용 집계, 본문에서 뽑은 문장 안 참조.
     *
     * <p>{@code unmappedNodes}는 지금 프레임 판의 본문에는 있는데 지금 그래프 판에 노드가 없는 번호입니다({@link FrameGraph#unmapped} — 본문 순서).
     * 그래프는 프레임 판이 올라도 따라가지 않아, 화면이 '프레임 v N · 그래프 기준 판 M — 노드 없는 규칙 K개'를 알리는 데 씁니다(읽기만 — 어떤 호출도
     * 바꾸지 않음). 그래프 판이 없으면(V48 전) 빈 목록입니다.
     *
     * <p>{@code unreachableNodes}는 지도 모드의 어느 호출(두 시장 × 결정·장중 판단)에도 전문으로 실리지 않는 규칙입니다 — 조건이 모두 켜지고 예산이
     * 넉넉해도({@link FrameActivation#unreachable} — 본문 순서, 원칙 제외). 저장 검사는 들어오는 링크·참조가 있는지만 보고 그 출발이 실리는지는
     * 보지 않아 이런 그래프가 저장될 수 있고, 프레임 글이 바뀌면 저장 없이도 생기므로 읽을 때마다 셉니다. 그래프 판이 없거나 빈 그래프면 빈 목록입니다.
     *
     * @return {@code {available, graphReady, frameVersion, current:{rev, baseVersion, body, bodyHash, mapRendered, mapTokensEst, changelog,
     *         createdAtKst}, unmappedNodes:[번호], unreachableNodes:[번호], revs:[…], usage:{노드: {loadedDecisions, citedDecisions, lastCitedOn}}, textRefs:[{from, to}]}}
     */
    public Map<String, Object> view() {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!store.ready()) {
            out.put("available", false);
            return out;
        }
        FrameworkService.Frame frame = framework.current();
        out.put("available", true);
        out.put("graphReady", graphs.ready());
        out.put("frameVersion", frame.version());
        Optional<FrameGraphStore.Rev> rev = current();
        out.put("current", rev.map(FrameGraphService::revView).orElse(null));
        out.put("unmappedNodes", rev.map(r -> FrameGraph.unmapped(r.body(), frame.body())).orElse(List.of()));
        out.put("unreachableNodes", rev.map(r -> FrameActivation.unreachable(frame.body(), r.body())).orElse(List.of()));
        List<Map<String, Object>> revs = new ArrayList<>();
        for (Map<String, Object> row : graphs.revSummaries(50)) {
            Map<String, Object> copy = new LinkedHashMap<>(row);
            copy.put("createdAtKst", Kst.stamp((Instant) copy.remove("createdAt")));
            revs.add(copy);
        }
        out.put("revs", revs);
        Map<String, Object> usage = new LinkedHashMap<>();
        graphs.usage().forEach((node, u) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("loadedDecisions", u.loadedDecisions());
            row.put("citedDecisions", u.citedDecisions());
            row.put("lastCitedOn", u.lastCitedOn() == null ? null : u.lastCitedOn().toString());
            usage.put(node, row);
        });
        out.put("usage", usage);
        List<Map<String, Object>> refs = new ArrayList<>();
        for (FrameGraph.TextRef ref : FrameGraph.textRefs(frame.body())) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("from", ref.from());
            row.put("to", ref.to());
            refs.add(row);
        }
        out.put("textRefs", refs);
        JsonNode settingsBody = store.settings().map(PaperStore.SettingsRow::body).orElse(null);
        out.put("boundaryAckRequired", FrameActivation.anyMapBook(settingsBody));
        out.put("activation", activationView(frame, rev.orElse(null), settingsBody));
        return out;
    }

    /** 그림자 기록을 읽는 결정 수(최근 것부터). */
    static final int SHADOW_RECORDS = 500;
    /** 미리보기·집계의 계좌 순서 — 미국 둘, 한국 둘. */
    private static final List<String> CLAUDE_BOOKS = List.of(PaperBooks.CLAUDE, PaperBooks.CLAUDE2, PaperBooks.KR_CLAUDE, PaperBooks.KR_CLAUDE2);
    static final Map<String, ClaudeBookProfile> BASE_PROFILES = Map.of(PaperBooks.CLAUDE, ClaudeBookProfile.US_CLAUDE,
            PaperBooks.CLAUDE2, ClaudeBookProfile.US_CLAUDE2, PaperBooks.KR_CLAUDE, ClaudeBookProfile.KR_CLAUDE,
            PaperBooks.KR_CLAUDE2, ClaudeBookProfile.KR_CLAUDE2);
    static final Map<String, ClaudeBookProfile> FREE_PROFILES = Map.of(PaperBooks.CLAUDE, ClaudeBookProfile.US_CLAUDE_FT,
            PaperBooks.CLAUDE2, ClaudeBookProfile.US_CLAUDE2_FT, PaperBooks.KR_CLAUDE, ClaudeBookProfile.KR_CLAUDE_FT,
            PaperBooks.KR_CLAUDE2, ClaudeBookProfile.KR_CLAUDE2_FT);

    /**
     * 펼치기(ADR 0057 단계 3)의 보고 — 켤지 정하는 자료. 읽기만 하고 어떤 호출도 바꾸지 않습니다.
     *
     * <ul>
     *   <li>{@code markets}: 시장별 스위치 값과 지도 모드로 가는 계좌, {@code budget}: 펼치기 예산</li>
     *   <li>{@code preview}: 지금 프레임·지금 그래프로 계좌 × 호출 종류마다 전체 로드와 지도 모드의 어림 토큰, 전문·연결·제목만·예산 초과 규칙 수.
     *       자유 시점 판을 켠 계좌는 그 판의 꼬리로(정기 결정·장중 판단), 끈 계좌는 지금 판의 결정 호출만 봅니다. 조건 코드가 없어 조건으로 실리는
     *       규칙은 0입니다. 어림 토큰은 글자 수로 센 값이라 실제 사용량보다 낮습니다(명세 §2)</li>
     *   <li>{@code shadow}: 펼치기를 계산한 최근 결정({@value #SHADOW_RECORDS}건까지)의 집계 — 계좌 × 호출 종류마다 결정 수, 근거 번호를 적은 결정 수,
     *       적힌 번호 수와 그 가운데 지도 모드였어도 전문으로 실렸을 수(그 결정이 본 그래프 판으로 판정), 전문이 아니었을 번호별 횟수</li>
     * </ul>
     */
    private Map<String, Object> activationView(FrameworkService.Frame frame, FrameGraphStore.Rev rev, JsonNode settingsBody) {
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> markets = new ArrayList<>();
        for (boolean korea : new boolean[] {false, true}) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("market", korea ? "KR" : "US");
            row.put("mode", FrameActivation.marketMode(settingsBody, korea).name());
            row.put("book", FrameActivation.mapBook(settingsBody, korea));
            markets.add(row);
        }
        out.put("markets", markets);
        int budget = FrameActivation.budget(settingsBody);
        out.put("budget", budget);

        FreeTimingSettings free = FreeTimingSettings.from(settingsBody);
        List<Map<String, Object>> preview = new ArrayList<>();
        for (String book : CLAUDE_BOOKS) {
            boolean on = free.on(book);
            ClaudeBookProfile profile = (on ? FREE_PROFILES : BASE_PROFILES).get(book);
            for (boolean decisionCall : on ? new boolean[] {true, false} : new boolean[] {true}) {
                String call = decisionCall ? FrameActivation.CALL_DECISION : FrameActivation.CALL_INTRADAY;
                // 손절 뒤 다시 들어오는 길(ADR 0063)을 켠 계좌2의 정기 결정에는 그 절도 붙습니다.
                boolean returnPath = decisionCall && ReturnPath.modeFor(book, on, settingsBody) == ReturnPath.Mode.ON;
                FrameworkService.Tail tail = FrameworkService.tail(profile, settingsBody, decisionCall, returnPath);
                FrameActivation.Rendered r = FrameActivation.render(new FrameActivation.Input(frame.body(), frame.version(),
                        rev == null ? null : rev.body(), profile.market().code(), call, tail.hardRules(), tail.fixedRules(), null, Set.of(),
                        budget));
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("book", book);
                row.put("call", call);
                row.put("freeTiming", on);
                row.put("fullTokensEst", FrameworkService.tokensEst(
                        FrameworkService.render(profile, frame.body(), frame.version(), settingsBody, decisionCall, returnPath)));
                row.put("mapTokensEst", r.tokensEst());
                row.put("core", r.core().size());
                row.put("triggered", r.triggered().size());
                row.put("linked", r.linked().size());
                row.put("stubs", r.stubs().size());
                row.put("cut", r.cut().size());
                row.put("outOfScope", r.outOfScope());
                preview.add(row);
            }
        }
        out.put("preview", preview);

        Map<String, FrameActivation.RecallCount> counts = new LinkedHashMap<>();
        Map<Integer, JsonNode> bodies = new java.util.HashMap<>();
        List<FrameGraphStore.FrameRecord> records = graphs.frameRecords(SHADOW_RECORDS);
        for (FrameGraphStore.FrameRecord record : records) {
            String call = record.activation() == null || record.activation().get("call") == null ? null
                    : record.activation().get("call").asString();
            if (call == null || !CLAUDE_BOOKS.contains(record.bookCode())) {
                continue;                                    // 계산에 실패해 전체 로드로 보낸 기록 등 — 집계에 넣지 않음
            }
            boolean korea = PaperBooks.KR_CLAUDE.equals(record.bookCode()) || PaperBooks.KR_CLAUDE2.equals(record.bookCode());
            JsonNode graph = record.graphRev() == null ? null
                    : bodies.computeIfAbsent(record.graphRev(), n -> graphs.rev(n).map(FrameGraphStore.Rev::body).orElse(null));
            Set<String> cited = new java.util.LinkedHashSet<>();
            Set<String> expanded = new java.util.HashSet<>();
            for (FrameGraphStore.Ref ref : record.refs()) {
                if (FrameRefs.ROLE_CITED.equals(ref.role())) {
                    cited.add(ref.nodeId());
                } else {
                    expanded.add(ref.nodeId());
                }
            }
            counts.computeIfAbsent(record.bookCode() + " " + call, k -> new FrameActivation.RecallCount(record.bookCode(), call))
                    .add(cited, graph, korea ? "KR" : "US", expanded);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String book : CLAUDE_BOOKS) {
            for (String call : List.of(FrameActivation.CALL_DECISION, FrameActivation.CALL_INTRADAY)) {
                FrameActivation.RecallCount count = counts.get(book + " " + call);
                if (count == null) {
                    continue;
                }
                FrameActivation.Recall recall = count.result();
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("book", recall.book());
                row.put("call", recall.call());
                row.put("decisions", recall.decisions());
                row.put("citingDecisions", recall.citingDecisions());
                row.put("cited", recall.cited());
                row.put("covered", recall.covered());
                List<Map<String, Object>> uncovered = new ArrayList<>();
                recall.uncovered().forEach((node, n) -> {
                    Map<String, Object> one = new LinkedHashMap<>();
                    one.put("node", node);
                    one.put("count", n);
                    uncovered.add(one);
                });
                row.put("uncovered", uncovered);
                rows.add(row);
            }
        }
        Map<String, Object> shadow = new LinkedHashMap<>();
        shadow.put("records", records.size());
        shadow.put("limit", SHADOW_RECORDS);
        shadow.put("rows", rows);
        out.put("shadow", shadow);
        return out;
    }

    /**
     * POST /api/paper/framework/graph — 수동 편집. 문서를 지금 프레임 판에 대조해 검사하고 새 판으로 남깁니다(프레임 판은 그대로).
     *
     * @param baseRev     편집을 시작한 rev — 지금 rev와 다르면 400(그사이 생긴 판의 변경을 지우지 않게)
     * @param boundaryAck 펼치기를 ON으로 켠 계좌가 있을 때만 필요 — 그 계좌의 입력이 바뀌는 저장임을 안다는 확인
     * @return {@code {ok, rev, mapTokensEst}} — 표가 없으면 {@code ok:false}와 {@code available}·{@code graphReady}
     * @throws InvalidRequestException 변경 기록 없음·기준 판 다름·형식이나 교차 규칙 위반·확인 값 없음
     */
    public Map<String, Object> save(JsonNode body, String changelog, Integer baseRev, Boolean boundaryAck) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (!store.ready() || !graphs.ready()) {
            out.put("ok", false);
            out.put("available", store.ready());
            out.put("graphReady", false);
            return out;
        }
        String changes = changelog == null ? "" : changelog.strip();
        if (changes.isEmpty()) {
            throw new InvalidRequestException("변경 기록(changelog)을 적으세요 — 이 판에서 무엇을 바꿨는지(판 이력에 남음).");
        }
        if (changes.codePointCount(0, changes.length()) > CHANGELOG_MAX) {
            throw new InvalidRequestException("변경 기록(changelog)은 " + CHANGELOG_MAX + "자 이내여야 합니다.");
        }
        if (baseRev == null) {
            throw new InvalidRequestException("baseRev(편집을 시작한 그래프 판 번호)를 보내세요 — 그사이 생긴 판의 변경을 지우지 않게 확인합니다.");
        }
        writing.lock();
        try {
            FrameGraphStore.Rev now = current().orElseThrow();
            if (now.rev() != baseRev) {
                throw new InvalidRequestException("다른 그래프 판이 먼저 생겼습니다 — 편집을 다시 시작하세요(편집 기준 rev " + baseRev
                        + ", 지금 rev " + now.rev() + ").");
            }
            if (activationOn() && !Boolean.TRUE.equals(boundaryAck)) {
                throw new InvalidRequestException("펼치기를 ON으로 켠 계좌가 있어 이 저장은 그 계좌의 입력을 바꿉니다(실험 조건의 경계) — "
                        + "boundaryAck:true와 함께 보내고 ADR 0018에 적으세요.");
            }
            FrameworkService.Frame frame = framework.current();
            FrameGraph.Checked checked = FrameGraph.check(mapper, body, frame.body(), frame.version(), CONDITION_CODES);
            if (!checked.errors().isEmpty()) {
                throw new InvalidRequestException("그래프를 저장하지 않았습니다 — " + String.join(" · ", checked.errors()));
            }
            int next = now.rev() + 1;
            String map = FrameGraph.renderMap(checked.body(), frame.body());
            int est = FrameworkService.tokensEst(map);
            if (!graphs.insertIfAbsent(new FrameGraphStore.Rev(next, frame.version(), checked.body(), FrameGraph.hash(checked.body()),
                    map, est, changes, null, null))) {
                throw new IllegalStateException("그래프 rev " + next + "이 그사이 생겼습니다 — 다시 시도하세요");
            }
            log.info("프레임 그래프 rev {} → {}(프레임 v{}, 노드 {}·링크 {})", now.rev(), next, frame.version(),
                    checked.body().get("nodes").size(), checked.body().get("links").size());
            out.put("ok", true);
            out.put("rev", next);
            out.put("mapTokensEst", est);
            return out;
        } finally {
            writing.unlock();
        }
    }

    /**
     * 지도 모드로 가는 계좌가 있는가 — 스위치가 ON이고 그 시장의 계좌를 지정한 시장이 하나라도 있음({@link FrameActivation#anyMapBook}). ON이어도 지정한
     * 계좌가 없으면 어느 호출의 입력도 그래프를 읽지 않으므로 해당하지 않습니다.
     */
    boolean activationOn() {
        return FrameActivation.anyMapBook(store.settings().map(PaperStore.SettingsRow::body).orElse(null));
    }

    private static Map<String, Object> revView(FrameGraphStore.Rev rev) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rev", rev.rev());
        out.put("baseVersion", rev.baseVersion());
        out.put("body", rev.body());
        out.put("bodyHash", rev.bodyHash());
        out.put("mapRendered", rev.mapRendered());
        out.put("mapTokensEst", rev.mapTokensEst());
        out.put("changelog", rev.changelog());
        out.put("createdAtKst", rev.createdAt() == null ? null : Kst.stamp(rev.createdAt()));
        return out;
    }
}
