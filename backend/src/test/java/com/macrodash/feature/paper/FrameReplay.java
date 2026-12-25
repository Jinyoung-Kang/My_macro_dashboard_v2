package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.ClaudeBookService.ClaudeSettings;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.Attempt;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.MarketContext;
import com.macrodash.feature.paper.PacketBuilder.Packet;
import com.macrodash.store.FrameGraphStore;
import com.macrodash.store.PaperStore.SettingsRow;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 프레임 펼치기의 재실행 대조(ADR 0057 단계 3) — 이미 보낸 결정 패킷을 같은 프레임 판·같은 설정으로 다시 보내, 전체 로드 두 번(잡음 바닥)과 지도
 * 모드 한 번의 응답을 견줍니다. 켤지 정하는 자료일 뿐이고 장부·결정 표·호출 상한에는 아무것도 쓰지 않습니다.
 *
 * <p>요청은 따로 조립하지 않습니다 — 운영과 같은 {@link ClaudeDecisionPipeline}의 보내기 경로({@code attemptWithPacket}·{@code attemptCheckpoint})를
 * 그대로 부릅니다. 그래서 프로필·시스템 프롬프트·캐시 블록 자리·응답 스키마·effort는 그 코드가 고른 것이고, 여기서 정하는 것은 셋뿐입니다:
 * 계좌의 자유 시점 판 문맥({@link ClaudeBookService#freeContexts}에서 계좌 코드로), 결정 종류가 결정 호출인지 장중 판단인지, 팔마다 펼치기 스위치
 * (전체 로드 = OFF, 지도 모드 = ON + 그 계좌). 저장소와 호출 상한은 주지 않습니다(저장소는 null, 상한은 늘 잡히는 대역).
 *
 * <p>시험 범위(test scope)의 코드라 운영 이미지에 들어가지 않고, 유료 호출은 {@link FrameReplayRunner}가 시스템 속성 둘을 모두 받았을 때만 합니다.
 */
final class FrameReplay {

    private FrameReplay() {
    }

    /** 다시 보낼 결정 한 건 — 보낸 패킷 글자 그대로와 그 해시. */
    record Case(long id, String book, String kind, String packetText, String packetHash) {

        /** 결정 호출(정기·수동)인가 — 아니면 장중 판단. 다루지 않는 종류는 {@link #supported}가 거릅니다. */
        boolean decisionCall() {
            return RuleBookService.SCHEDULED.equals(kind) || RuleBookService.MANUAL.equals(kind);
        }

        boolean intradayCall() {
            return kind != null && kind.startsWith("INTRADAY_");
        }

        boolean supported() {
            return decisionCall() || intradayCall();
        }

        String call() {
            return decisionCall() ? FrameActivation.CALL_DECISION : FrameActivation.CALL_INTRADAY;
        }

        /** 파일의 글자가 결정 행의 해시와 같은가 — 다르면 다시 보내지 않습니다(다른 패킷으로 견주지 않음). */
        boolean hashMatches() {
            return packetHash != null && packetHash.equals(PacketBuilder.sha256(packetText));
        }
    }

    /** 견줄 팔 — {@code graph}가 null이면 전체 로드, 있으면 그 그래프로 지도 모드. */
    record Arm(String name, JsonNode graph) {

        static final Arm FULL = new Arm("FULL", null);

        boolean map() {
            return graph != null;
        }
    }

    /** 그 계좌의 자유 시점 판 문맥 — 운영이 쓰는 목록에서 계좌 코드로 찾습니다(패킷 빌더는 부르지 않으므로 대역). */
    static MarketContext context(String book) {
        for (MarketContext context : ClaudeBookService.freeContexts(mock(PacketBuilder.class), mock(KrPacketBuilder.class))) {
            if (context.profile().code().equals(book)) {
                return context;
            }
        }
        throw new IllegalArgumentException("자유 시점 판 문맥이 없는 계좌입니다: " + book);
    }

    static boolean korea(String book) {
        return PaperBooks.KR_CLAUDE.equals(book) || PaperBooks.KR_CLAUDE2.equals(book);
    }

    /** 그 팔의 설정 본문 — 받은 설정에서 그 시장의 펼치기 스위치만 바꾼 사본(전체 로드 = OFF·NONE, 지도 모드 = ON·그 계좌). */
    static JsonNode settingsFor(JsonNode settingsBody, String book, Arm arm) {
        ObjectNode copy = (ObjectNode) settingsBody.deepCopy();
        boolean korea = korea(book);
        ObjectNode target = copy;
        if (korea) {
            JsonNode kr = copy.get("kr");
            target = kr != null && kr.isObject() ? (ObjectNode) kr : copy.putObject("kr");
        }
        target.put("frameActivation", arm.map() ? FrameActivation.Mode.ON.name() : FrameActivation.Mode.OFF.name());
        target.put("frameActivationBook", arm.map() ? book : FrameActivation.NONE);
        return copy;
    }

    /**
     * 그 건을 그 팔로 한 번 보냅니다.
     *
     * @throws IllegalArgumentException 다루지 않는 결정 종류, 자유 시점 판을 켜지 않은 계좌(그 판의 문맥만 다룸), 해시가 다른 패킷
     * @throws IllegalStateException    지도 모드 팔인데 지도 모드로 보내지 못함(계산 실패로 전체 로드가 된 요청을 지도 모드로 세지 않음)
     */
    static Attempt send(AiService ai, ObjectMapper mapper, Clock clock, int timeoutSeconds, FrameworkService.Frame frame,
                        JsonNode settingsBody, int settingsVersion, Case one, Arm arm) {
        if (!one.supported()) {
            throw new IllegalArgumentException("다루지 않는 결정 종류입니다(정기·수동 결정과 장중 판단만): " + one.kind());
        }
        if (!FreeTimingSettings.from(settingsBody).on(one.book())) {
            throw new IllegalArgumentException("자유 시점 판을 켠 계좌만 다룹니다: " + one.book());
        }
        if (!one.hashMatches()) {
            throw new IllegalArgumentException("패킷 글자가 결정 행의 해시와 다릅니다: 결정 " + one.id());
        }
        JsonNode body = settingsFor(settingsBody, one.book(), arm);
        FrameworkService framework = mock(FrameworkService.class);
        when(framework.current()).thenReturn(frame);
        FakeFrameGraphStore graphs = new FakeFrameGraphStore();
        if (arm.map()) {
            graphs.insertIfAbsent(new FrameGraphStore.Rev(1, frame.version(), arm.graph(), "", "", 0, arm.name(), null, null));
        }
        when(framework.graphStore()).thenReturn(graphs);
        PaperApiCalls calls = mock(PaperApiCalls.class);
        when(calls.reserve(any(), anyInt())).thenReturn(Optional.of(1L));
        ClaudeDecisionPipeline pipeline = new ClaudeDecisionPipeline(context(one.book()), null, framework, calls, ai, mapper, clock,
                timeoutSeconds);
        Packet packet = new Packet(PacketBuilder.readSent(one.packetText(), mapper), one.packetText(),
                PacketBuilder.sha256(one.packetText()), List.of(), null);
        SettingsRow row = new SettingsRow(settingsVersion, body, Instant.EPOCH);
        LocalDate today = Kst.today(clock);
        Attempt attempt = one.decisionCall()
                ? pipeline.attemptWithPacket(packet, row, ClaudeSettings.from(body), today, true)
                : pipeline.attemptCheckpoint(version -> packet, row, ClaudeSettings.intraday(body), today, true);
        if (arm.map()) {
            FrameActivation.Use use = attempt == null ? null : attempt.frameUse();
            if (use == null || !FrameActivation.MODE_MAP.equals(use.mode()) || use.rendered() == null) {
                throw new IllegalStateException("지도 모드로 보내지 못했습니다(결정 " + one.id() + " · 팔 " + arm.name() + "): "
                        + (use == null ? "기록 없음" : use.failed()));
            }
        }
        return attempt;
    }

    // ------------------------------------------------------------------ 응답 견주기(순수 함수)

    /** 응답 하나에서 견줄 값 — 없는 칸은 null(지어내지 않음). 주문은 {@code 종목 방향}의 집합. */
    record Reading(boolean ok, String stance, String action, Double targetExposurePct, Set<String> orders, Integer conditions,
                   Integer checkpoints) {

        static Reading failed() {
            return new Reading(false, null, null, null, Set.of(), null, null);
        }
    }

    static Reading read(JsonNode response) {
        if (response == null || !response.isObject()) {
            return Reading.failed();
        }
        Set<String> orders = new TreeSet<>();
        JsonNode list = response.get("orders");
        if (list != null && list.isArray()) {
            for (JsonNode order : list) {
                orders.add(text(order, "ticker") + " " + text(order, "side"));
            }
        }
        JsonNode exposure = response.get("targetEquityExposurePct");
        return new Reading(true, text(response, "stance"), text(response, "action"),
                exposure != null && exposure.isNumber() ? exposure.asDouble() : null, orders, size(response, "conditions"),
                size(response, "checkpoints"));
    }

    private static String text(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        return value != null && value.isString() ? value.asString() : null;
    }

    private static Integer size(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value != null && value.isArray() ? value.size() : null;
    }

    /**
     * 두 응답의 차이 — 태도(결정의 {@code stance}·장중 판단의 {@code action})가 같은가, 목표 노출 차이(둘 다 있을 때만), 주문 집합의 겹침
     * (자카드 — 둘 다 비면 1), 주문 유무가 같은가. 어느 한쪽이 실패한 응답이면 {@code comparable}이 거짓이고 나머지는 null입니다.
     */
    record Diff(boolean comparable, Boolean sameStance, Double exposureGap, Double orderOverlap, Boolean sameTradeOrNot) {
    }

    static Diff diff(Reading a, Reading b) {
        if (a == null || b == null || !a.ok() || !b.ok()) {
            return new Diff(false, null, null, null, null);
        }
        String left = a.stance() != null ? a.stance() : a.action();
        String right = b.stance() != null ? b.stance() : b.action();
        Boolean same = left == null || right == null ? null : left.equals(right);
        Double gap = a.targetExposurePct() == null || b.targetExposurePct() == null ? null
                : Math.abs(a.targetExposurePct() - b.targetExposurePct());
        Set<String> union = new TreeSet<>(a.orders());
        union.addAll(b.orders());
        Set<String> both = new TreeSet<>(a.orders());
        both.retainAll(b.orders());
        double overlap = union.isEmpty() ? 1.0 : (double) both.size() / union.size();
        return new Diff(true, same, gap, overlap, a.orders().isEmpty() == b.orders().isEmpty());
    }

    /** 차이 여럿의 집계 — 견준 쌍 수와, 값이 있는 쌍만으로 낸 비율·평균(값이 하나도 없으면 null). */
    record Summary(int pairs, int comparable, Double sameStanceShare, Double meanExposureGap, Double maxExposureGap,
                   Double meanOrderOverlap, Double sameTradeOrNotShare) {
    }

    static Summary summarize(List<Diff> diffs) {
        int comparable = 0;
        int stanceSeen = 0;
        int stanceSame = 0;
        int tradeSame = 0;
        List<Double> gaps = new ArrayList<>();
        double overlap = 0;
        for (Diff diff : diffs) {
            if (!diff.comparable()) {
                continue;
            }
            comparable++;
            if (diff.sameStance() != null) {
                stanceSeen++;
                stanceSame += diff.sameStance() ? 1 : 0;
            }
            if (diff.exposureGap() != null) {
                gaps.add(diff.exposureGap());
            }
            overlap += diff.orderOverlap();
            tradeSame += Boolean.TRUE.equals(diff.sameTradeOrNot()) ? 1 : 0;
        }
        return new Summary(diffs.size(), comparable, stanceSeen == 0 ? null : (double) stanceSame / stanceSeen,
                gaps.isEmpty() ? null : gaps.stream().mapToDouble(Double::doubleValue).average().orElseThrow(),
                gaps.isEmpty() ? null : gaps.stream().mapToDouble(Double::doubleValue).max().orElseThrow(),
                comparable == 0 ? null : overlap / comparable, comparable == 0 ? null : (double) tradeSame / comparable);
    }

    // ------------------------------------------------------------------ 보내기 전 어림

    /** 그 건·그 팔의 시스템 프롬프트 크기 — 보내지 않고 운영과 같은 렌더링으로 잽니다(전체 로드와 지도 모드의 글자 수, 규칙 수). */
    record Size(String arm, int fullChars, int armChars, int core, int linked, int stubs, int cut, int outOfScope) {
    }

    static Size size(FrameworkService.Frame frame, JsonNode settingsBody, Case one, Arm arm) {
        ClaudeBookProfile profile = context(one.book()).profile();
        JsonNode body = settingsFor(settingsBody, one.book(), arm);
        boolean returnPath = one.decisionCall() && ReturnPath.inPacket(PacketBuilder.readSent(one.packetText(), new ObjectMapper()));
        String full = FrameworkService.render(profile, frame.body(), frame.version(), body, one.decisionCall(), returnPath);
        if (!arm.map()) {
            return new Size(arm.name(), full.length(), full.length(), 0, 0, 0, 0, 0);
        }
        FrameworkService.Tail tail = FrameworkService.tail(profile, body, one.decisionCall(), returnPath);
        FrameActivation.Rendered rendered = FrameActivation.render(new FrameActivation.Input(frame.body(), frame.version(), arm.graph(),
                profile.market().code(), one.call(), tail.hardRules(), tail.fixedRules(), null, Set.of(), FrameActivation.budget(body)));
        return new Size(arm.name(), full.length(), rendered.text().length(), rendered.core().size(),
                rendered.triggered().size() + rendered.linked().size(), rendered.stubs().size(), rendered.cut().size(),
                rendered.outOfScope());
    }

    /**
     * 호출 한 번의 어림 비용(USD) — 운영 결정의 실제 사용량에서. 시스템 프롬프트 몫(운영 호출의 캐시 읽기 + 캐시 쓰기 토큰)에 글자 수 비율을 곱하고,
     * {@code cached}면 그 몫을 캐시 읽기로, 아니면 캐시 쓰기로 셉니다. 사용자 메시지·출력 토큰은 운영 호출 그대로. 단가는 그 설정의
     * {@code pricing}({@link PaperApiCalls.Pricing}). 사용량 칸이 하나라도 없거나 모르는 모델이면 null.
     */
    static Double estimateUsd(JsonNode usage, String model, JsonNode settingsBody, double systemRatio, boolean cached) {
        Long input = number(usage, "inputTokens");
        Long output = number(usage, "outputTokens");
        Long read = number(usage, "cacheReadTokens");
        Long write = number(usage, "cacheWriteTokens");
        if (input == null || output == null || read == null || write == null) {
            return null;
        }
        long system = Math.round((read + write) * systemRatio);
        return PaperApiCalls.estimateCostUsd(model, input, output, cached ? system : 0L, cached ? 0L : system,
                PaperApiCalls.Pricing.from(settingsBody));
    }

    private static Long number(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        return value != null && value.isIntegralNumber() ? value.asLong() : null;
    }

    /** 집계 한 줄을 사람이 읽는 글로 — 값이 없는 칸은 '—'. */
    static String line(String label, Summary s) {
        return label + ": 쌍 " + s.pairs() + " · 견줄 수 있는 쌍 " + s.comparable() + " · 태도 같음 " + percent(s.sameStanceShare())
                + " · 목표 노출 차이 평균 " + points(s.meanExposureGap()) + "(최대 " + points(s.maxExposureGap()) + ") · 주문 겹침 평균 "
                + percent(s.meanOrderOverlap()) + " · 주문 유무 같음 " + percent(s.sameTradeOrNotShare());
    }

    private static String percent(Double share) {
        return share == null ? "—" : Math.round(share * 100) + "%";
    }

    private static String points(Double value) {
        return value == null ? "—" : String.format(java.util.Locale.ROOT, "%.1f%%p", value);
    }

    /** 집계를 파일에 적을 모양으로. */
    static Map<String, Object> view(Summary s) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pairs", s.pairs());
        out.put("comparable", s.comparable());
        out.put("sameStanceShare", s.sameStanceShare());
        out.put("meanExposureGap", s.meanExposureGap());
        out.put("maxExposureGap", s.maxExposureGap());
        out.put("meanOrderOverlap", s.meanOrderOverlap());
        out.put("sameTradeOrNotShare", s.sameTradeOrNotShare());
        return out;
    }
}
