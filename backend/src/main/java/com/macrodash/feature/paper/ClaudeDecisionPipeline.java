package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.analytics.OrderValidator;
import com.macrodash.analytics.OrderValidator.Proposed;
import com.macrodash.analytics.OrderValidator.Verdict;
import com.macrodash.analytics.PaperLedger;
import com.macrodash.analytics.TrailingStop;
import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.ClaudeBookService.ClaudeSettings;
import com.macrodash.feature.paper.PacketBuilder.Packet;
import com.macrodash.feature.paper.PaperMarketData.Quotes;
import com.macrodash.feature.paper.RuleBookService.RuleSettings;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.Lockout;
import com.macrodash.store.PaperStore.Order;
import com.macrodash.store.PaperStore.Position;
import com.macrodash.store.PaperStore.SettingsRow;
import com.macrodash.support.Json;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static com.macrodash.feature.paper.ClaudeBookService.ERROR_CHARS;
import static com.macrodash.feature.paper.ClaudeBookService.MISMATCH_PCT;
import static com.macrodash.feature.paper.ClaudeBookService.PAUSED_DURING_CALL;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_API_ERROR;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_FORMAT_ERROR;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_NO_TRADE;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_OK;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_REFUSED;
import static com.macrodash.feature.paper.ClaudeBookService.STATUS_SKIPPED;
import static com.macrodash.feature.paper.ClaudeBookService.VIOLATIONS_IN_ERROR;
import static com.macrodash.feature.paper.ClaudeBookService.capMessage;
import static com.macrodash.feature.paper.ClaudeBookService.clip;
import static com.macrodash.feature.paper.ClaudeBookService.inputsStale;
import static com.macrodash.feature.paper.ClaudeBookService.noPriceTickers;

/**
 * Claude 책 결정 한 번의 파이프라인 — <b>호출</b>(프레임 판 렌더링 → 패킷 → 일일 호출 상한 → 구조화 출력 → 사용량 → 스키마 검사),
 * <b>검증</b>(검증기 문맥·판정·노출 비교·결정 응답), <b>기록</b>(주문 행·결정 행·호출 실패·응답 뒤 오류·건너뜀·호출 상한). 규칙은
 * {@link ClaudeBookService} 클래스 설명 그대로입니다.
 *
 * <p>2단계 명세 §9 A6에서 {@link ClaudeBookService}의 이 부분만 그대로 옮겨 왔습니다(떼어 내기 — 동작·문구·기록·로그 이름 그대로).
 * 언제 부르고 무엇을 지키는지(재시도 한 번·일시정지·호출 사이 초기화·시작·미리보기·잠금)는 서비스가 정하고, 이 클래스는 그 결정
 * 한 번의 일만 합니다. 서비스가 만들어 쥐는 객체라 빈이 아닙니다.
 *
 * <p><b>Claude 계좌마다 하나</b>입니다({@link MarketContext} — 계좌 프로필 {@link ClaudeBookProfile}, 계좌2 명세 §9-1). 책 코드
 * ({@link ClaudeBookProfile#code} — 시장 기본 계좌는 {@link PaperMarket#claudeBook})·거래일 달력(보유 거래일·주문 만료·재진입 금지를 보는
 * 다음 세션)·시스템 프롬프트의 시장별 부분(하드 규칙 줄은 시장 묶음, 끝의 고정 문단은 계좌 프로필 —
 * {@link FrameworkService#render(ClaudeBookProfile, JsonNode, int, JsonNode)})·패킷·응답 스키마를 그 문맥에서 가져오고, 다른 계좌 책은
 * 읽지도 쓰지도 않습니다. 프레임 판(두 시장이 함께 씀, 명세 K9)과 하루 호출
 * 상한({@link PaperApiCalls} — 두 책 합 20, K18)은 시장과 상관없이 하나입니다. 검증기의 받는 체결 시점·시점 순위·근거 문구의 시점
 * 이름은 계좌 프로필의 것이고({@link ClaudeBookProfile#orderValidation} — 시장 기본 계좌는 시장 묶음의 {@link PaperMarket#orderValidation}
 * 그대로, A7·계좌2 명세 §10-5), 금액 표기는 시장 묶음의 것, 검증기 한도·현금성은 그 시장의 설정 키입니다
 * (C1a — {@link PaperSettings#from(JsonNode, PaperMarket)}·{@link PacketBuilder.Limits#from(JsonNode, PaperMarket)}). 미국 문맥은 이 묶음 전의 값 그대로입니다({@link UsPaperMarket}·{@link PacketBuilder#build}·
 * {@value ClaudeBookService#SCHEMA_RESOURCE}).
 *
 * <p>서비스가 만들어 쥐는 파이프라인은 시장 묶음에 묶이고, 하루 결정은 그 실행({@link MarketRun})에 묶은 사본({@link #bind})으로 돕니다
 * — 보유 거래일·주문 만료·재진입 금지를 보는 다음 세션이 결정 작업이 연 달력 한 벌로 셉니다(C1a).
 */
final class ClaudeDecisionPipeline {

    /** 로그 이름은 옮기기 전 그대로(ClaudeBookService) — 운영 로그를 찾는 이름이 바뀌지 않게. */
    private static final Logger log = LoggerFactory.getLogger(ClaudeBookService.class);

    /** 그 시장의 결정 패킷을 만드는 함수 — 미국은 {@link PacketBuilder#build}. 인자는 결정이 읽은 판 번호와 설정 행. */
    @FunctionalInterface
    interface PacketSource {
        Packet build(LocalDate asOf, String kind, boolean initial, Integer frameworkVersion, SettingsRow row);
    }

    /**
     * 그 실행의 관측치·읽은 순간까지 받는 패킷 — 한국({@link KrPacketBuilder#build}, 2단계 명세 §4-7 'E1a 구현에서 정한 것'). 결정 게이트가 본
     * 관측치로 만들고 읽은 순간 뒤에 수집된 값은 쓰지 않습니다(그래서 결정 행의 동결본 = 보낸 패킷이 그 순간의 판입니다).
     */
    @FunctionalInterface
    interface RunPacketSource {
        Packet build(MarketRun run, LocalDate asOf, String kind, boolean initial, Integer frameworkVersion,
                     Optional<Quotes> quotes, Instant readAt);
    }

    /**
     * 그 결정이 본 그 실행의 재료(한국 — E2b): 결정 게이트가 본 관측치(장부·체결 가능 판정이 쓴 것 — 패킷 {@code 8_prices}·정수 주 기준 가격이
     * 같은 값), 읽은 순간(그 실행의 지금 — 규칙 계좌 입력 동결과 같은 순간), 결정 행 응답에 남길 자료 게이트 판정(① 그 계좌 · ②~⑥, 없으면 null).
     * 미국 결정은 이것 없이(null) 패킷·검증이 저장본을 그때 읽습니다.
     */
    record Observed(Optional<Quotes> quotes, Instant readAt, List<Map<String, Object>> gates) {

        Observed {
            quotes = quotes == null ? Optional.empty() : quotes;
            java.util.Objects.requireNonNull(readAt, "readAt");
            gates = gates == null ? null : List.copyOf(gates);
        }
    }

    /**
     * 그 실행에서 한 번 읽은 미국 시장 입력({@link PacketBuilder.MarketInputs})으로 이 계좌의 패킷을 조립하는 함수(입력 동결 — 계좌2 명세 §9-1·§5-1:
     * 같은 실행의 계좌1·계좌2가 같은 시장 입력으로). 미국 문맥만 있습니다({@link PacketBuilder#assemble}).
     */
    @FunctionalInterface
    interface SharedPacketSource {
        Packet build(PacketBuilder.MarketInputs inputs, String kind, Integer frameworkVersion);
    }

    /**
     * Claude 결정 한 번이 계좌마다 다르게 쓰는 것(2단계 명세 §9 A6, 계좌2 명세 §9-1) — 계좌 프로필({@link ClaudeBookProfile} — 계좌 코드·시장 묶음
     * (달력·관측치·하드 규칙 줄)·응답 스키마 파일(API용과 검사용이 같은 파일 — D26)·고정 문단·받는 체결 시점)과 패킷. 패킷은 둘 중 하나입니다: 설정
     * 행만 받는 {@code packets}(미국), 그 실행의 관측치·읽은 순간까지 받는 {@code runPackets}(한국 — 결정이 {@link Observed}를 넘겨야 함). 미국
     * 문맥은 그 실행에서 읽은 시장 입력으로 조립하는 {@code shared}도 둡니다(없으면 null — 시험용 시장 묶음·한국).
     */
    record MarketContext(ClaudeBookProfile profile, PacketSource packets, RunPacketSource runPackets,
                         SharedPacketSource shared) {

        MarketContext {
            Objects.requireNonNull(profile, "profile");
            if ((packets == null) == (runPackets == null)) {
                throw new IllegalArgumentException("결정 문맥의 패킷은 packets·runPackets 중 하나입니다: " + profile.code());
            }
        }

        /** 시장 입력을 함께 쓰지 않는 문맥({@code shared} 없음). */
        MarketContext(ClaudeBookProfile profile, PacketSource packets, RunPacketSource runPackets) {
            this(profile, packets, runPackets, null);
        }

        /** 그 시장 기본 Claude 계좌({@link ClaudeBookProfile#marketDefault})의 문맥 — 설정 행만 받는 패킷(시험용 시장 묶음). */
        MarketContext(PaperMarket market, PacketSource packets, String schemaResource) {
            this(ClaudeBookProfile.marketDefault(market, schemaResource), packets, null, null);
        }

        /** 계좌의 시장 묶음({@link ClaudeBookProfile#market}). */
        PaperMarket market() {
            return profile.market();
        }

        /** 계좌의 응답 스키마 파일({@link ClaudeBookProfile#schemaResource}). */
        String schemaResource() {
            return profile.schemaResource();
        }
    }

    private final PaperMarket market;
    /** 이 파이프라인의 Claude 계좌 — 책 코드·고정 문단은 여기서, 달력·하드 규칙 줄·검증기의 시장 몫은 {@link #market}에서. */
    private final ClaudeBookProfile profile;
    private final PaperStore store;
    private final PacketSource packets;
    private final RunPacketSource runPackets;
    private final SharedPacketSource shared;
    private final FrameworkService framework;
    private final PaperApiCalls calls;
    private final AiService ai;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final int timeoutSeconds;
    private final StructuredSchema schema;
    /**
     * 장중 확인 응답 스키마({@value CheckpointPacket#SCHEMA_RESOURCE}) — 장중 확인을 켠 계좌2 판({@link ClaudeBookProfile#checkpoints})과 자유 시점 판
     * ({@link ClaudeBookProfile#freeTiming} — 장중 판단 응답 스키마 {@value CheckpointPacket#FREE_SCHEMA_RESOURCE}·
     * {@value KrCheckpointPacket#FREE_SCHEMA_RESOURCE})의 파이프라인만 기동 때 읽습니다(깨졌으면 기동 실패). 그 밖은 null.
     */
    private final StructuredSchema checkpointSchema;
    /**
     * 판단 이어받기 판의 결정 응답 스키마(ADR 0038 — {@value #US_CONTINUITY_SCHEMA_RESOURCE}·{@value #KR_CONTINUITY_SCHEMA_RESOURCE}: 자유 시점 판
     * 스키마에 바라는 노출·계획·조건 칸을 더한 것) — 자유 시점 판의 파이프라인만 기동 때 읽습니다(깨졌으면 기동 실패). 그 시장의 스위치를 켠 결정만
     * 이 스키마로 부르고({@link Continuity#on(ClaudeBookProfile, JsonNode)}), 끈 결정은 {@link #schema} 그대로입니다. 그 밖은 null.
     */
    private final StructuredSchema continuitySchema;
    /** 이어받기 판에 규칙 인용 칸을 더한 결정 응답 스키마(ADR 0057) — 한국 자유 시점 판의 파이프라인만 기동 때 읽습니다. 그 밖은 null. */
    private final StructuredSchema frameRefsSchema;
    /**
     * 손절 뒤 다시 들어오는 길을 켠 판의 결정 응답 스키마(ADR 0063 — 이어받기 판에 이유 칸 하나) — 자유 시점 판의 계좌2 파이프라인만 기동 때 읽습니다.
     * 보낸 패킷이 켠 판일 때만 씁니다({@link ReturnPath#inPacket}). 그 밖은 null.
     */
    private final StructuredSchema returnSchema;
    /** {@link #returnSchema}의 규칙 인용 판(인용 스위치도 켠 한국 결정) — 한국 계좌2만. 그 밖은 null. */
    private final StructuredSchema frameRefsReturnSchema;

    /** 판단 이어받기 판의 미국 결정 응답 스키마. */
    static final String US_CONTINUITY_SCHEMA_RESOURCE = "paper/us-decision-ft3.schema.json";
    /** 판단 이어받기 판의 한국 결정 응답 스키마. */
    static final String KR_CONTINUITY_SCHEMA_RESOURCE = "paper/kr-decision-ft3.schema.json";

    ClaudeDecisionPipeline(MarketContext context, PaperStore store, FrameworkService framework, PaperApiCalls calls,
                           AiService ai, ObjectMapper mapper, Clock clock, int timeoutSeconds) {
        this.market = context.market();
        this.profile = context.profile();
        this.store = store;
        this.packets = context.packets();
        this.runPackets = context.runPackets();
        this.shared = context.shared();
        this.framework = framework;
        this.calls = calls;
        this.ai = ai;
        this.mapper = mapper;
        this.clock = clock;
        this.timeoutSeconds = timeoutSeconds;
        // 스키마 파일이 깨졌으면 기동하지 않습니다 — 첫 결정 날 아침에야 알게 되지 않게.
        this.schema = StructuredSchema.load(context.schemaResource());
        this.checkpointSchema = profile.checkpoints() || profile.freeTiming()
                ? StructuredSchema.load(checkpointSchemaResource(profile)) : null;
        this.continuitySchema = profile.freeTiming() ? StructuredSchema.load(continuitySchemaResource(profile)) : null;
        this.frameRefsSchema = profile.freeTiming() && profile.market() == KrPaperMarket.INSTANCE
                ? StructuredSchema.load(FrameRefs.KR_SCHEMA_RESOURCE) : null;
        this.returnSchema = !profile.freeTiming() ? null
                : PaperBooks.CLAUDE2.equals(profile.code()) ? StructuredSchema.load(ReturnPath.US_SCHEMA_RESOURCE)
                : PaperBooks.KR_CLAUDE2.equals(profile.code()) ? StructuredSchema.load(ReturnPath.KR_SCHEMA_RESOURCE) : null;
        this.frameRefsReturnSchema = profile.freeTiming() && PaperBooks.KR_CLAUDE2.equals(profile.code())
                ? StructuredSchema.load(ReturnPath.KR_FRAME_REFS_SCHEMA_RESOURCE) : null;
    }

    /** 그 자유 시점 판 프로필의 이어받기 판 결정 응답 스키마. */
    static String continuitySchemaResource(ClaudeBookProfile profile) {
        return profile.market() == KrPaperMarket.INSTANCE ? KR_CONTINUITY_SCHEMA_RESOURCE : US_CONTINUITY_SCHEMA_RESOURCE;
    }

    /**
     * 장중 확인 응답 스키마 — 한국 Claude 계좌2는 {@value KrCheckpointPacket#SCHEMA_RESOURCE}(단계 2b), 그 밖(미국 계좌2)은
     * {@value CheckpointPacket#SCHEMA_RESOURCE}. 자유 시점 판(ADR 0027 결정 3)은 그 시장의 장중 판단 응답 스키마
     * ({@value CheckpointPacket#FREE_SCHEMA_RESOURCE}·{@value KrCheckpointPacket#FREE_SCHEMA_RESOURCE} — 시점 둘·{@code atLocal}·{@code nextCheckpoint}).
     */
    static String checkpointSchemaResource(ClaudeBookProfile profile) {
        if (profile.freeTiming()) {
            return profile.market() == KrPaperMarket.INSTANCE ? KrCheckpointPacket.FREE_SCHEMA_RESOURCE
                    : CheckpointPacket.FREE_SCHEMA_RESOURCE;
        }
        return PaperBooks.KR_CLAUDE2.equals(profile.code()) ? KrCheckpointPacket.SCHEMA_RESOURCE : CheckpointPacket.SCHEMA_RESOURCE;
    }

    /** {@link #bind} — 같은 문맥·협력 객체·읽어 둔 스키마에 시장 문맥만 그 실행으로. */
    private ClaudeDecisionPipeline(ClaudeDecisionPipeline base, MarketRun run) {
        this(base, run, base.profile);
    }

    /** {@link #bind}·{@link #checkpointReplies} — 협력 객체·읽어 둔 스키마는 그대로, 시장 문맥과 프로필만. */
    private ClaudeDecisionPipeline(ClaudeDecisionPipeline base, PaperMarket market, ClaudeBookProfile profile) {
        this.market = market;
        this.profile = profile;
        this.store = base.store;
        this.packets = base.packets;
        this.runPackets = base.runPackets;
        this.shared = base.shared;
        this.framework = base.framework;
        this.calls = base.calls;
        this.ai = base.ai;
        this.mapper = base.mapper;
        this.clock = base.clock;
        this.timeoutSeconds = base.timeoutSeconds;
        this.schema = base.schema;
        this.checkpointSchema = base.checkpointSchema;
        this.continuitySchema = base.continuitySchema;
        this.frameRefsSchema = base.frameRefsSchema;
        this.returnSchema = base.returnSchema;
        this.frameRefsReturnSchema = base.frameRefsReturnSchema;
    }

    /**
     * 이 파이프라인을 실행 하나({@link MarketRun})에 묶은 사본 — 보유 거래일·주문 만료·재진입 금지를 보는 다음 세션이 그 실행의 달력
     * 한 벌로 셉니다(C1a). 실행의 시장 묶음이 이 파이프라인의 시장 묶음이어야 합니다.
     *
     * @throws IllegalArgumentException 다른 시장의 실행
     */
    ClaudeDecisionPipeline bind(MarketRun run) {
        if (run.definition() != market.definition()) {
            throw new IllegalArgumentException("다른 시장의 실행입니다: " + run + " — 이 파이프라인은 " + market.code());
        }
        return new ClaudeDecisionPipeline(this, run);
    }

    /**
     * 장중 확인 응답을 검증·기록하는 사본(계좌2 명세 §10-5·§10-6, 단계 2) — 같은 계좌·시장 문맥·협력 객체에 프로필만
     * {@link ClaudeBookProfile#US_CLAUDE2_CHECKPOINT}(한국 Claude 계좌2는 {@link ClaudeBookProfile#KR_CLAUDE2_CHECKPOINT} — 단계 2b)(받는 시점 MARKET·AT_*·
     * NEXT_CLOSE, 순위 MARKET 0 &lt; … &lt; NEXT_CLOSE 7). 확인 호출은 이 사본이
     * 아니라 원래 파이프라인({@link #attemptCheckpoint})이 합니다 — 이 사본은 {@link #plan}·{@link #insertOrders}·{@link #supersedePendingAfter}만.
     * 자유 시점 판의 파이프라인이면 그 계좌의 장중 판단 응답 프로필({@link ClaudeBookProfile#intradayReplies} — 장중 시장가·그날 남은 지정 시각,
     * 그날 종가 없음 — ADR 0050)입니다.
     *
     * @throws IllegalStateException 장중 확인 판이 아닌 파이프라인
     */
    ClaudeDecisionPipeline checkpointReplies() {
        if (checkpointSchema == null) {
            throw new IllegalStateException(book() + " 파이프라인은 장중 확인 판이 아닙니다");
        }
        if (profile.freeTiming()) {
            return new ClaudeDecisionPipeline(this, market, ClaudeBookProfile.intradayReplies(profile));
        }
        return new ClaudeDecisionPipeline(this, market, PaperBooks.KR_CLAUDE2.equals(book())
                ? ClaudeBookProfile.KR_CLAUDE2_CHECKPOINT : ClaudeBookProfile.US_CLAUDE2_CHECKPOINT);
    }

    /** 이 파이프라인의 시장 문맥 — 서비스가 만든 것은 시장 묶음, {@link #bind}한 사본은 그 실행. */
    PaperMarket market() {
        return market;
    }

    /** 이 파이프라인의 Claude 계좌 프로필({@link #bind}한 사본도 같음). */
    ClaudeBookProfile profile() {
        return profile;
    }

    /** 이 파이프라인이 읽고 쓰는 Claude 계좌의 코드({@link ClaudeBookProfile#code}). */
    String book() {
        return profile.code();
    }

    /** 결정마다 그 실행의 재료({@link Observed})가 있어야 하는 문맥인가 — 패킷이 그 실행의 관측치·읽은 순간을 받는 시장(한국). */
    boolean needsObservation() {
        return runPackets != null;
    }

    // ------------------------------------------------------------------ 호출
    /**
     * Claude 호출 한 번의 결과. {@code status}가 null이면 성공(스키마를 지킨 응답 {@code parsed}), 아니면 실패 상태와 문구.
     * {@code frame}은 시스템 프롬프트로 쓴 프레임 판(결정 기록의 framework_version·응답의 framework).
     */
    record Attempt(Packet packet, FrameworkService.Frame frame, AiService.StructuredResult result, String status,
                   String error, JsonNode parsed, List<String> violations, String model, String effort,
                   FrameActivation.Use frameUse) {

        /** 펼치기·인용 스위치가 모두 꺼진 호출({@code frameUse} 없음). */
        Attempt(Packet packet, FrameworkService.Frame frame, AiService.StructuredResult result, String status,
                String error, JsonNode parsed, List<String> violations, String model, String effort) {
            this(packet, frame, result, status, error, parsed, violations, model, effort, null);
        }

        /** 그 호출이 쓴 프레임(보낼 때 잡은 그래프 판과 고른 결과 — ADR 0057)을 실은 사본. */
        Attempt withFrameUse(FrameActivation.Use use) {
            return new Attempt(packet, frame, result, status, error, parsed, violations, model, effort, use);
        }

        boolean succeeded() {
            return status == null;
        }

        LocalDate selectionAsOf() {
            return Json.parseDate(Json.asText(Json.child(packet.body(), "1_basis"), "selectionAsOf"));
        }
    }

    /**
     * 지금 프레임 판을 읽고(없으면 임시 v0 시드), 패킷을 만들고, 호출 한 번을 잡고(일일 상한 — 잡지 못하면 null), 부르고, 사용량을
     * 남기고, 형식을 검사합니다. 패킷을 먼저 만드는 것은 패킷이 실패하면(자료 오류) 호출 한 번을 쓰지 않으려는 것입니다. 상한의 문턱은
     * {@code scheduled}(정기 작업 — 상한까지, 아니면 수동 호출 — 상한 − 정기 작업 몫 예약, {@link ClaudeSettings#callLimit})가 정합니다.
     *
     * <p>시스템 프롬프트는 그 판의 본문을 <b>이 결정이 읽은 설정 행</b>({@code row} — 결정 기록의 settings_version)으로 다시
     * 렌더링합니다. 판 행의 {@code rendered}(판을 만들 때의 설정)를 쓰면 그 뒤 바뀐 하드 규칙 수치가 프롬프트에 남아 검증기와
     * 어긋나고, 기록의 framework_version·settings_version으로 같은 문자열을 다시 만들 수 없습니다(계약 보충 §2). 패킷도 같은 행으로
     * 만듭니다 — 패킷이 설정을 따로 읽으면 그사이 설정 탭에서 저장한 판이 끼어, 한 호출 안에서 프롬프트의 하드 규칙과 패킷 12_hardRules·
     * 1_basis.settingsVersion이 서로 다른 판을 말합니다(FW-5).
     */
    Attempt attempt(LocalDate asOf, String kind, boolean initial, SettingsRow row, ClaudeSettings claude,
                    LocalDate today, boolean scheduled) {
        return attempt(asOf, kind, initial, row, claude, today, scheduled, null);
    }

    /**
     * {@link #attempt(LocalDate, String, boolean, SettingsRow, ClaudeSettings, LocalDate, boolean)}에 그 실행의 재료를 더한 것 — 패킷이 그 실행의
     * 관측치·읽은 순간을 받는 문맥(한국 — {@link #needsObservation})이면 {@code observed}가 있어야 합니다(실행에 묶은 사본 — {@link #bind}).
     *
     * @throws IllegalStateException 그런 문맥인데 재료가 없거나 실행에 묶지 않은 파이프라인
     */
    Attempt attempt(LocalDate asOf, String kind, boolean initial, SettingsRow row, ClaudeSettings claude,
                    LocalDate today, boolean scheduled, Observed observed) {
        return attempt(asOf, kind, initial, row, claude, today, scheduled, observed, null);
    }

    /**
     * 호출 창 — 기한({@code deadline})과 최소 대기 한도({@code minSeconds}, 초). 한국 출발의 Claude 몫이 그 세션 출발 기한 안에 호출을 끝내려고
     * 씁니다(2단계 명세 §4-8 'E2b'·사용자 결정 w12). 남은 시간은 <b>요청을 보내기 직전</b>(프레임 판 읽기·패킷 조립·호출 한 번 잡기 뒤)에 재고 —
     * 그 앞에서 재면 패킷을 만드는 동안 흐른 시간만큼 기한에 더 가까이 보내게 됩니다(묶음 E 3차 리뷰) — 대기 한도 = min(설정 대기 한도, 남은 초)
     * (초 단위 내림), 남은 초가 최소 대기 한도보다 짧으면 잡은 호출을 돌려놓고 부르지 않습니다({@link WindowClosed}).
     */
    record CallWindow(Instant deadline, long minSeconds) {

        CallWindow {
            Objects.requireNonNull(deadline, "deadline");
        }

        /** 기한까지 남은 초(초 단위 내림 — 지났으면 음수). */
        long secondsLeft(Clock clock) {
            return Duration.between(clock.instant(), deadline).getSeconds();
        }
    }

    /** 호출 창({@link CallWindow})이 요청 직전에 닫혀 부르지 않음 — 잡은 호출은 돌려놓았고, {@code secondsLeft}는 그때 잰 남은 초. */
    static final class WindowClosed extends RuntimeException {

        private final long secondsLeft;

        WindowClosed(long secondsLeft, long minSeconds) {
            super("기한까지 " + secondsLeft + "초 — 최소 대기 한도 " + minSeconds + "초보다 짧아 부르지 않음");
            this.secondsLeft = secondsLeft;
        }

        long secondsLeft() {
            return secondsLeft;
        }
    }

    /**
     * {@link #attempt(LocalDate, String, boolean, SettingsRow, ClaudeSettings, LocalDate, boolean, Observed)}에 호출 창({@link CallWindow})을 더한
     * 것 — null이면 설정 대기 한도.
     *
     * @throws WindowClosed 요청 직전에 기한까지 최소 대기 한도가 남지 않음(부르지 않았고 잡은 호출은 돌려놓음)
     */
    Attempt attempt(LocalDate asOf, String kind, boolean initial, SettingsRow row, ClaudeSettings claude,
                    LocalDate today, boolean scheduled, Observed observed, CallWindow window) {
        FrameworkService.Frame frame = framework.current();
        Packet packet = packet(asOf, kind, initial, frame.version(), row, observed);
        return send(frame, packet, row, claude, today, scheduled, window);
    }

    /**
     * 이미 만든 패킷으로 호출 한 번 — 지금 프레임 판·이 파이프라인의 시스템 프롬프트(이 결정이 읽은 설정 행으로 렌더링)·응답 스키마. 한국 Claude 계좌2
     * 출발(사용자 결정 2026-11-02 — 계좌1 출발 패킷의 계좌 몫만 바꾼 패킷, {@link KrClaude2Start})이 씁니다. 호출 상한·사용량·분류는
     * {@link #attempt(LocalDate, String, boolean, SettingsRow, ClaudeSettings, LocalDate, boolean)}와 같고, 한 번을 잡지 못하면 null.
     */
    Attempt attemptWithPacket(Packet packet, SettingsRow row, ClaudeSettings claude, LocalDate today, boolean scheduled) {
        Objects.requireNonNull(packet, "packet");
        return send(framework.current(), packet, row, claude, today, scheduled, null);
    }

    /**
     * 그 실행에서 한 번 읽은 미국 시장 입력으로 조립한 패킷으로 호출 한 번(입력 동결 — 계좌2 명세 §9-1·§5-1). 호출 상한·사용량·분류는
     * {@link #attempt(LocalDate, String, boolean, SettingsRow, ClaudeSettings, LocalDate, boolean)}와 같습니다. 패킷의 설정 판·한도는 시장 입력이 읽은
     * 행입니다(결정은 같은 실행의 행 {@code row}로 시스템 프롬프트를 렌더링 — 둘이 같은 행이어야 함, 부르는 쪽이 지킴).
     *
     * @throws IllegalStateException 시장 입력을 함께 쓰지 않는 문맥(시험용 시장 묶음·한국)
     */
    Attempt attempt(PacketBuilder.MarketInputs inputs, String kind, SettingsRow row, ClaudeSettings claude,
                    LocalDate today, boolean scheduled) {
        if (shared == null) {
            throw new IllegalStateException(market.code() + " " + book() + " 결정 문맥은 시장 입력을 함께 쓰지 않습니다");
        }
        FrameworkService.Frame frame = framework.current();
        Packet packet = shared.build(inputs, kind, frame.version());
        return send(frame, packet, row, claude, today, scheduled, null);
    }

    /**
     * 장중 확인 호출 한 번(계좌2 명세 §5-2, 단계 2) — 지금 프레임 판을 읽고, 그 판 번호로 확인 패킷을 만들고({@code packetFor} — 판 번호를 받아
     * {@link CheckpointPacket}을 조립), 시스템 프롬프트는 이 파이프라인의 c2-2 렌더링, 응답 스키마는 {@value CheckpointPacket#SCHEMA_RESOURCE}로
     * 부릅니다. 정기 작업 문턱(상한까지)이고 재시도는 없습니다(부르는 쪽). 호출 한 번을 잡지 못하면 null.
     *
     * @throws IllegalStateException 장중 확인 판이 아닌 파이프라인
     */
    Attempt attemptCheckpoint(java.util.function.IntFunction<Packet> packetFor, SettingsRow row, ClaudeSettings claude,
                              LocalDate today) {
        return attemptCheckpoint(packetFor, row, claude, today, true);
    }

    /**
     * {@link #attemptCheckpoint(java.util.function.IntFunction, SettingsRow, ClaudeSettings, LocalDate)}를 그 문턱으로 — 자유 시점 판의 장중 판단
     * (ADR 0027 결정 3)에서 운영자가 당긴 판단은 수동 문턱(상한 − 정기 작업 몫 예약, {@code scheduled} 거짓), 예약한 판단은 정기 문턱입니다.
     */
    Attempt attemptCheckpoint(java.util.function.IntFunction<Packet> packetFor, SettingsRow row, ClaudeSettings claude,
                              LocalDate today, boolean scheduled) {
        if (checkpointSchema == null) {
            throw new IllegalStateException(book() + " 파이프라인은 장중 확인 판이 아닙니다");
        }
        FrameworkService.Frame frame = framework.current();
        Packet packet = packetFor.apply(frame.version());
        return send(frame, packet, row, claude, today, scheduled, null, checkpointSchema, false);
    }

    /** 시장 입력을 함께 쓰는 문맥인가({@link #attempt(PacketBuilder.MarketInputs, String, SettingsRow, ClaudeSettings, LocalDate, boolean)}). */
    boolean sharesInputs() {
        return shared != null;
    }

    /**
     * 앞 호출과 <b>같은 패킷·같은 프레임 판</b>으로 한 번 더 — 한국 출발의 API 오류 재시도(같은 계획 안, 2단계 명세 §4-8 'E2b')가 첫 호출이 보낸
     * 글자를 그대로 다시 보냅니다. 패킷을 다시 만들면 첫 호출(최대 대기 한도) 동안 다시 쓰인 단일 판 저장본(매크로 카드는 5분마다)이 '읽은 순간 뒤
     * 수집본'이 되어 빠져, 읽은 순간에 있던 자료가 재시도 패킷에서 사라집니다(묶음 E 리뷰). 호출 상한·호출 창·사용량·분류는
     * {@link #attempt(LocalDate, String, boolean, SettingsRow, ClaudeSettings, LocalDate, boolean, Observed, CallWindow)}와 같습니다.
     *
     * @throws WindowClosed 요청 직전에 기한까지 최소 대기 한도가 남지 않음
     */
    Attempt again(Attempt previous, SettingsRow row, ClaudeSettings claude, LocalDate today, boolean scheduled,
                  CallWindow window) {
        return send(previous.frame(), previous.packet(), row, claude, today, scheduled, window, previous.frameUse());
    }

    /** 만든 패킷으로 호출 한 번 — 시스템 프롬프트(그 판·그 설정 행), 호출 한 번 잡기, (호출 창이면 남은 시간 재기), 부르기, 사용량, 형식 검사. */
    private Attempt send(FrameworkService.Frame frame, Packet packet, SettingsRow row, ClaudeSettings claude,
                         LocalDate today, boolean scheduled, CallWindow window) {
        return send(frame, packet, row, claude, today, scheduled, window, (FrameActivation.Use) null);
    }

    /**
     * {@link #send(FrameworkService.Frame, Packet, SettingsRow, ClaudeSettings, LocalDate, boolean, CallWindow)}와 같되, 같은 패킷·같은 판으로 다시 보내는
     * 재시도({@link #again})는 앞 호출이 잡은 그래프 판과 고른 결과({@code reuse})를 그대로 씁니다 — 그사이 그래프가 저장돼도 첫 호출과 같은 글.
     */
    private Attempt send(FrameworkService.Frame frame, Packet packet, SettingsRow row, ClaudeSettings claude,
                         LocalDate today, boolean scheduled, CallWindow window, FrameActivation.Use reuse) {
        // 판단 이어받기(ADR 0038) — 그 설정 행에서 켠 결정만 칸이 더 있는 스키마로(시스템 프롬프트의 이어받기 절·패킷의 이어받은 섹션과 같은 행).
        boolean continuity = continuitySchema != null && row != null && Continuity.on(profile, row.body());
        // 규칙 인용 칸(ADR 0057) — 이어받기를 켠 한국 결정 가운데 그 스위치를 켠 것만 두 칸이 더 있는 스키마와 그 절이 붙은 시스템 프롬프트로.
        boolean frameRefs = frameRefsSchema != null && row != null && FrameRefs.on(profile, row.body());
        // 손절 뒤 다시 들어오는 길(ADR 0063) — 패킷에 10d_return이 실린 결정만 이유 칸이 더 있는 스키마로(이어받기를 켠 판에만 실림).
        boolean returnPath = returnPath(packet, true);
        return send(frame, packet, row, claude, today, scheduled, window,
                returnPath ? frameRefs ? frameRefsReturnSchema : returnSchema
                        : frameRefs ? frameRefsSchema : continuity ? continuitySchema : schema, true, frameRefs, reuse);
    }

    /** 이 호출이 손절 뒤 다시 들어오는 길을 켠 판인가(ADR 0063) — 보낸 패킷의 머리로 정합니다. 장중 판단(결정 호출이 아님)과 다른 계좌는 늘 거짓. */
    private boolean returnPath(Packet packet, boolean decisionCall) {
        return decisionCall && returnSchema != null && ReturnPath.inPacket(packet.body());
    }

    /** {@link #send(FrameworkService.Frame, Packet, SettingsRow, ClaudeSettings, LocalDate, boolean, CallWindow)}를 그 응답 스키마로(장중 확인·장중 판단). */
    private Attempt send(FrameworkService.Frame frame, Packet packet, SettingsRow row, ClaudeSettings claude,
                         LocalDate today, boolean scheduled, CallWindow window, StructuredSchema responseSchema,
                         boolean decisionCall) {
        return send(frame, packet, row, claude, today, scheduled, window, responseSchema, decisionCall, false, null);
    }

    /**
     * 호출 한 번의 본체. {@code citing}은 규칙 인용 칸을 켠 결정 호출인가, {@code reuse}는 같은 글로 다시 보내는 재시도가 물려받은 프레임 기록입니다.
     *
     * <p>펼치기(ADR 0057 단계 3): OFF면 지금 그대로이고 그래프 저장소를 부르지 않습니다. SHADOW면 전체 로드 그대로 보내고 '켰다면 무엇을 실었을지'만
     * 계산해 {@link Attempt#frameUse}에 싣습니다. ON이고 이 계좌가 지정한 계좌면 지도 모드의 글로 보냅니다. 그 계산이 실패하면 로그만 남기고 전체 로드로
     * 보냅니다 — 펼치기 때문에 결정을 버리지 않습니다.
     */
    private Attempt send(FrameworkService.Frame frame, Packet packet, SettingsRow row, ClaudeSettings claude,
                         LocalDate today, boolean scheduled, CallWindow window, StructuredSchema responseSchema,
                         boolean decisionCall, boolean citing, FrameActivation.Use reuse) {
        String system = FrameworkService.render(profile, frame.body(), frame.version(), row.body(), decisionCall,
                returnPath(packet, decisionCall));
        int sharedPrefix = FrameworkService.sharedPrefixLength(system);
        FrameActivation.Use use = frameUse(frame, packet, row, decisionCall, citing, reuse);
        if (use != null && FrameActivation.MODE_MAP.equals(use.mode()) && use.rendered() != null) {
            system = use.rendered().text();
            sharedPrefix = use.rendered().sharedPrefix();
        }
        // 정기 작업은 상한까지, 수동 호출은 정기 작업 몫을 남긴 문턱까지(2단계 명세 §4-10 — 같은 SQL의 문턱만 다름).
        if (calls.reserve(today, claude.callLimit(scheduled)).isEmpty()) {
            return null;
        }
        int timeout = timeoutSeconds;
        if (window != null) {
            // 요청 직전(호출 한 번을 잡은 뒤)에 잼 — 그 앞의 조립 시간만큼 기한에 다가간 것을 빼지 않으려고(CallWindow).
            long left = window.secondsLeft(clock);
            if (left < window.minSeconds()) {
                calls.release(today);
                throw new WindowClosed(left, window.minSeconds());
            }
            timeout = (int) Math.max(1, Math.min(timeoutSeconds, left));
        }
        AiService.StructuredResult result;
        try {
            // 캐시 블록을 '모든 계좌가 함께 쓰는 앞부분 / 계좌별 꼬리'로 나눠 보냅니다 — 글자는 그대로(FrameworkService.sharedPrefixLength).
            result = ai.structuredStreaming(claude.model(), system, sharedPrefix, packet.text(),
                    responseSchema.forApi(), claude.effort(), timeout, ClaudeBookService.DECISION_MAX_TOKENS);
        } catch (RuntimeException e) {
            // 요청을 보내기 전에 멈춘 경우(인자 검사 — 코드 오류)라 잡은 호출을 돌려놓고 그대로 던집니다.
            calls.release(today);
            throw e;
        }
        // 키가 없어 보내지 않았으면 잡은 호출을 돌려놓고, 아니면 토큰·추정 비용을 더합니다(기록 실패는 로그만 — 받은 응답을 버리지 않음).
        calls.record(today, claude.model(), result);
        return classify(packet, frame, result, claude, responseSchema).withFrameUse(use);
    }

    /**
     * 이 호출이 쓰는 프레임 — 보낼 때의 그래프 판과(스위치가 SHADOW·ON이면) 고른 결과. 펼치기와 인용이 모두 꺼진 호출은 null이고 그래프 저장소를 부르지
     * 않습니다(지금 경로 그대로). 읽기나 계산이 실패하면 로그만 남기고, 펼치기를 켠 호출은 실패 사유를 실은 전체 로드 기록을, 인용만 켠 호출은 null을
     * 돌려줍니다(기록할 때 그 시점의 판을 읽음 — 단계 1의 동작).
     */
    private FrameActivation.Use frameUse(FrameworkService.Frame frame, Packet packet, SettingsRow row, boolean decisionCall,
                                         boolean citing, FrameActivation.Use reuse) {
        FrameActivation.Mode mode = row == null ? FrameActivation.Mode.OFF : FrameActivation.modeFor(profile, row.body());
        if (mode == FrameActivation.Mode.OFF && !citing) {
            return null;
        }
        String wanted = mode == FrameActivation.Mode.ON ? FrameActivation.MODE_MAP
                : mode == FrameActivation.Mode.SHADOW ? FrameActivation.MODE_SHADOW : FrameRefs.MODE_FULL;
        if (reuse != null && wanted.equals(reuse.mode()) && reuse.failed() == null) {
            return reuse;
        }
        Integer rev = null;
        try {
            com.macrodash.store.FrameGraphStore graphs = framework == null ? null : framework.graphStore();
            if (graphs == null || !graphs.ready()) {
                return mode == FrameActivation.Mode.OFF ? null
                        : new FrameActivation.Use(FrameRefs.MODE_FULL, null, null, "그래프 표 없음");
            }
            Optional<com.macrodash.store.FrameGraphStore.Rev> current = graphs.current();
            rev = current.map(com.macrodash.store.FrameGraphStore.Rev::rev).orElse(null);
            if (mode == FrameActivation.Mode.OFF) {
                return new FrameActivation.Use(FrameRefs.MODE_FULL, rev, null, null);
            }
            FrameworkService.Tail tail = FrameworkService.tail(profile, row.body(), decisionCall, returnPath(packet, decisionCall));
            java.util.Set<String> sections = new java.util.LinkedHashSet<>();
            if (packet != null && packet.body() != null) {
                sections.addAll(packet.body().propertyNames());
            }
            FrameActivation.Rendered rendered = FrameActivation.render(new FrameActivation.Input(frame.body(), frame.version(),
                    current.map(com.macrodash.store.FrameGraphStore.Rev::body).orElse(null), profile.market().code(),
                    decisionCall ? FrameActivation.CALL_DECISION : FrameActivation.CALL_INTRADAY, tail.hardRules(), tail.fixedRules(),
                    sections, java.util.Set.of(), FrameActivation.budget(row.body())));
            return new FrameActivation.Use(wanted, rev, rendered, null);
        } catch (RuntimeException e) {
            log.warn("Claude {} 프레임 펼치기 계산 실패 — 전체 로드로 보냅니다(결정은 그대로): {}", book(), e.toString());
            return mode == FrameActivation.Mode.OFF ? null
                    : new FrameActivation.Use(FrameRefs.MODE_FULL, rev, null, e.getClass().getSimpleName());
        }
    }

    /**
     * 결정 행에 그 호출이 쓴 프레임을 남깁니다(ADR 0057) — 응답의 규칙 인용(CITED), 펼치기의 TRIGGERED·LINKED 노드, 그래프 판과 펼치기 기록
     * ({@code frame_activation}). 결정 저장과 같은 트랜잭션에서 부르지만 저장점 안에서 적어, 이 기록이 실패해도 결정과 주문은 그대로 저장됩니다.
     * 재시도로 같은 행을 다시 쓰면 앞 시도의 줄을 지우고 다시 적습니다. 두 스위치가 모두 꺼진 호출(인용 칸도 프레임 기록도 없음)과 표가 없는 DB에서는
     * 아무것도 하지 않습니다.
     */
    void recordFrame(long decisionId, Attempt attempt) {
        recordFrame(framework == null ? null : framework.graphStore(), mapper, decisionId, attempt);
    }

    /** {@link #recordFrame(long, Attempt)}의 본체. */
    private static void recordFrame(com.macrodash.store.FrameGraphStore graphs, ObjectMapper mapper, long decisionId, Attempt attempt) {
        if (graphs == null || attempt == null) {
            return;
        }
        FrameActivation.Use use = attempt.frameUse();
        FrameRefs.Cited cited = attempt.parsed() == null || attempt.frame() == null ? null
                : FrameRefs.read(attempt.parsed(), attempt.frame().body());
        boolean activated = use != null && (use.rendered() != null || use.failed() != null);
        if (cited == null && !activated) {
            return;
        }
        if (!graphs.ready()) {
            return;
        }
        if (use == null) {
            // 인용만 켠 결정인데 보낼 때 그래프 판을 읽지 못함 — 지금 판으로 적습니다(단계 1의 동작).
            graphs.recordCitations(decisionId, FrameRefs.ROLE_CITED, cited.refs(), FrameRefs.activation(mapper, cited));
            return;
        }
        Map<String, List<com.macrodash.store.FrameGraphStore.Ref>> byRole = new LinkedHashMap<>();
        if (cited != null) {
            byRole.put(FrameRefs.ROLE_CITED, cited.refs());
        }
        if (use.rendered() != null) {
            byRole.put(FrameActivation.ROLE_TRIGGERED, use.rendered().triggered().stream()
                    .map(id -> new com.macrodash.store.FrameGraphStore.Ref(id, FrameActivation.ROLE_TRIGGERED, "")).toList());
            byRole.put(FrameActivation.ROLE_LINKED, use.rendered().linked().stream()
                    .map(id -> new com.macrodash.store.FrameGraphStore.Ref(id, FrameActivation.ROLE_LINKED, "")).toList());
        }
        graphs.recordFrame(decisionId, use.graphRev(), byRole,
                activated ? FrameActivation.activation(mapper, use, cited) : FrameRefs.activation(mapper, cited));
    }

    /** 그 문맥의 패킷 — 미국은 설정 행으로, 한국은 그 실행·관측치·읽은 순간으로({@link MarketContext}). */
    private Packet packet(LocalDate asOf, String kind, boolean initial, Integer frameworkVersion, SettingsRow row,
                          Observed observed) {
        if (runPackets == null) {
            return packets.build(asOf, kind, initial, frameworkVersion, row);
        }
        if (observed == null) {
            throw new IllegalStateException(market.code() + " Claude 결정은 그 실행의 관측치·읽은 순간이 필요합니다(결정 작업이 넘김)");
        }
        if (!(market instanceof MarketRun run)) {
            throw new IllegalStateException(market.code() + " Claude 결정 파이프라인이 실행에 묶이지 않았습니다");
        }
        return runPackets.build(run, asOf, kind, initial, frameworkVersion, observed.quotes(), observed.readAt());
    }

    /** 결과 → 상태(클래스 설명의 실패 분류). 성공이면 JSON으로 읽고 스키마 전체로 검사합니다. */
    private Attempt classify(Packet packet, FrameworkService.Frame frame, AiService.StructuredResult result,
                             ClaudeSettings claude, StructuredSchema responseSchema) {
        if (!result.ok()) {
            String kind = result.errorKind() == null ? "UNKNOWN" : result.errorKind();
            String status = switch (kind) {
                case "REFUSAL" -> STATUS_REFUSED;
                case "MAX_TOKENS", "EMPTY" -> STATUS_FORMAT_ERROR;
                default -> STATUS_API_ERROR;
            };
            return new Attempt(packet, frame, result, status, clip("[" + kind + "] " + result.error(), ERROR_CHARS),
                    null, List.of(), claude.model(), claude.effort());
        }
        JsonNode parsed;
        try {
            parsed = mapper.readTree(result.text());
        } catch (RuntimeException e) {
            return new Attempt(packet, frame, result, STATUS_FORMAT_ERROR, "응답 형식 오류 — JSON으로 읽지 못했습니다",
                    null, List.of("$: JSON으로 읽지 못했습니다"), claude.model(), claude.effort());
        }
        List<String> violations = responseSchema.validate(parsed);
        if (!violations.isEmpty()) {
            String shown = String.join("; ", violations.subList(0, Math.min(VIOLATIONS_IN_ERROR, violations.size())));
            String error = clip("응답 형식 오류 — 스키마 위반 " + violations.size() + "건: " + shown
                    + (violations.size() > VIOLATIONS_IN_ERROR ? " …" : ""), ERROR_CHARS);
            return new Attempt(packet, frame, result, STATUS_FORMAT_ERROR, error, parsed,
                    violations, claude.model(), claude.effort());
        }
        return new Attempt(packet, frame, result, null, null, parsed, List.of(), claude.model(), claude.effort());
    }

    // ------------------------------------------------------------------ 검증
    /** 주문 한 줄의 판정과 장부에 낼 값. */
    record Planned(Verdict verdict, JsonNode raw, Double orderWeightPct, Double sellFraction, ObjectNode reason) {
    }

    record Plan(List<Verdict> verdicts, List<Planned> planned, Double target, double expected,
                        boolean mismatch, int accepted, String status, ObjectNode response) {
    }

    /** 검증이 보는 장부 — 마지막 관측 가격의 평가(가격을 못 받은 보유는 평단, 장부 평가와 같음). */
    record LedgerView(double cash, double nav, double exposurePct, List<Position> positions,
                              Map<String, Double> price) {
    }

    LedgerView ledgerView(boolean initial) {
        BookState state = store.state(book()).orElseThrow(() -> new IllegalStateException(
                "Claude 계좌 상태(paper_book_state)가 없습니다 — 초기화를 다시 실행하세요"));
        if (initial) {
            return cashOnly(state.cash());
        }
        Map<String, Integer> qty = new HashMap<>();
        Map<String, Double> price = new HashMap<>();
        List<Position> positions = store.positions(book());
        for (Position p : positions) {
            qty.put(p.ticker(), p.qty());
            price.put(p.ticker(), p.lastPrice() != null ? p.lastPrice() : p.avgCost());
        }
        PaperLedger.Valuation valuation = PaperLedger.value(state.cash(), qty, price);
        return new LedgerView(state.cash(), valuation.nav(), valuation.exposurePct(), positions, price);
    }

    static LedgerView cashOnly(double cash) {
        return new LedgerView(cash, cash, 0, List.of(), Map.of());
    }

    /**
     * 검증기 문맥·판정·노출 비교·결정 응답. 초기 결정이면 보유 없이(출발 현금), 유니버스는 패킷이 보인 것({@link ClaudeBookService#initialUniverse}),
     * 가격은 출발일 종가({@code closes})로 봅니다. 정기 결정은 관측치 저장본으로 유니버스·가격 없음·신선도를 봅니다.
     *
     * <p>한국 실행(시장 묶음이 {@link KrPaperMarket#INSTANCE})이면 시장별 칸을 {@link KrClaudeValidation#checks}로 만듭니다 — 유니버스·ETF·재진입
     * 금지·지금 체결할 수 없는 종목은 그 결정이 보낸 패킷의 {@code 12_hardRules}(+ 지금 장부), 정수 주는 {@code quotes}(그 결정의 관측치)의 기준
     * 거래일 종가, 이달 재량 주문 수는 출발 결정 주문을 빼고 셉니다. 그때 {@code universe}·{@code closes}는 쓰지 않습니다(미국 칸의 인자).
     */
    Plan plan(LocalDate asOf, String kind, boolean initial, Attempt attempt, LedgerView view, SettingsRow row,
                      ClaudeSettings claude, Optional<Quotes> quotes, Set<String> universe,
                      Map<String, PaperMarketData.SourcedClose> closes) {
        return plan(asOf, kind, initial, attempt, view, row, claude, quotes, universe, closes, 0);
    }

    /**
     * {@link #plan(LocalDate, String, boolean, Attempt, LedgerView, SettingsRow, ClaudeSettings, Optional, Set, Map)}에 이달 재량 주문 수로 더 셀
     * 주문 수({@code dueOrders})를 더한 것 — 장중 확인({@link PaperCheckpointJob})이 예상 상태(§10-6)가 체결로 보는 기준 시각 지난 대기 재량
     * 주문을 넘깁니다(체결 전이라 장부의 월 수에는 아직 없지만 곧 체결됨 — 리뷰 F2). 응답 {@code monthlyDiscretionaryOrders}도 더한 수입니다.
     */
    Plan plan(LocalDate asOf, String kind, boolean initial, Attempt attempt, LedgerView view, SettingsRow row,
                      ClaudeSettings claude, Optional<Quotes> quotes, Set<String> universe,
                      Map<String, PaperMarketData.SourcedClose> closes, int dueOrders) {
        return plan(asOf, kind, initial, attempt, view, row, claude, quotes, universe, closes, dueOrders, null);
    }

    /**
     * {@link #plan(LocalDate, String, boolean, Attempt, LedgerView, SettingsRow, ClaudeSettings, Optional, Set, Map, int)}을 검증 순간
     * {@code checkedAt}(신선도 STALE_INPUT을 세는 지금 — null이면 이 파이프라인 시계의 지금)으로. 한국 Claude 계좌2 출발은 계좌1 출발 결정의 패킷을
     * 그대로 써 그 결정 순간으로 셉니다(입력 동결 — QA-165: 금요일 밤 관측치를 월요일에 지금 시각으로 세면 주문이 모두 거절됨).
     */
    Plan plan(LocalDate asOf, String kind, boolean initial, Attempt attempt, LedgerView view, SettingsRow row,
                      ClaudeSettings claude, Optional<Quotes> quotes, Set<String> universe,
                      Map<String, PaperMarketData.SourcedClose> closes, int dueOrders, Instant checkedAt) {
        Instant moment = checkedAt == null ? clock.instant() : checkedAt;
        JsonNode body = row.body();
        // 그 시장의 설정 읽기(접두어·현금성 기본값 — C1a): 현금성(비중 상한·종목 수에서 빠짐)과 검증기 한도가 그 시장 키.
        PaperSettings paper = PaperSettings.from(body, market);
        PacketBuilder.Limits packetLimits = PacketBuilder.Limits.from(body, market);
        OrderValidator.Limits limits = new OrderValidator.Limits(packetLimits.maxWeightStockPct(),
                packetLimits.maxWeightEtfPct(), packetLimits.maxPositions(), packetLimits.minOrderNotional(),
                packetLimits.maxDiscretionaryOrdersPerMonth(), packetLimits.minHoldTradingDaysForSell());

        List<JsonNode> rawOrders = Json.array(attempt.parsed(), "orders");
        List<Proposed> proposed = new ArrayList<>();
        // 자유 시점 판(ADR 0027 결정 8): 분 단위 지정 시각 주문은 시점 글자를 그 주문의 시각 열쇠(AT_MINUTE@HH:MM)로 바꿔 검증기에 넘깁니다 —
        // 그 결정만의 검증 표(아래 timingRules)가 열쇠마다 순위·닫힘을 갖고, 주문 행에서는 AT_MINUTE + target_local로 되돌립니다(orderRows).
        List<java.time.LocalTime> minutes = new ArrayList<>();
        for (JsonNode o : rawOrders) {
            String timing = Json.asText(o, "timing");
            if (profile.freeTiming()) {
                timing = FreeTiming.proposedTiming(timing, Json.asText(o, "atLocal"));
                java.time.LocalTime minute = FreeTiming.timeOf(timing);
                if (minute != null) {
                    minutes.add(minute);
                }
            }
            proposed.add(new Proposed(Json.asText(o, "ticker"), Json.asText(o, "side"), Json.asDouble(o, "targetWeightPct"),
                    Json.asDouble(o, "sellFraction"), timing));
        }

        if (!(view.nav() > 0)) {
            throw new IllegalStateException("Claude 계좌 순자산이 0 이하라 주문을 검증할 수 없습니다: " + view.nav());
        }
        Map<String, Double> weights = new TreeMap<>();
        Map<String, Integer> heldDays = new TreeMap<>();
        Map<String, Integer> heldQty = new TreeMap<>();
        for (Position p : view.positions()) {
            double price = view.price().getOrDefault(p.ticker(), p.avgCost());
            weights.put(p.ticker(), p.qty() * price / view.nav() * 100.0);
            heldQty.put(p.ticker(), p.qty());
            if (p.openedOn() != null) {
                try {
                    heldDays.put(p.ticker(), market.calendar().tradingDaysBetween(p.openedOn(), asOf));
                } catch (CalendarUnavailableException e) {
                    // 보유를 연 해의 공휴일 목록이 없음 — 보유 거래일만 모름으로 둡니다(명세 K35). 검증기가 그 종목 재량 매도를
                    // '보유 거래일을 알 수 없음'(MIN_HOLD)으로 거절하고 결정은 이어 갑니다.
                }
            }
        }
        // 시장별 칸 — 한국 실행이면 패킷 12_hardRules·관측치·장부로(KrClaudeValidation, E2a), 그 밖은 미국 칸(이 묶음 전 그대로).
        MarketChecks checks = market.definition() == KrPaperMarket.INSTANCE
                ? KrClaudeValidation.checks(market, book(), store, asOf, initial, attempt.packet().body(), paper, quotes,
                        lockedOut(asOf), moment)
                : usChecks(asOf, initial, body, quotes, universe, closes, proposed, heldQty.keySet(), moment);
        boolean stale = checks.stale();
        int monthly = checks.monthly() + dueOrders;
        OrderValidator.Context ctx = new OrderValidator.Context(view.nav(), view.cash(), weights, heldDays,
                checks.universe(), checks.etfs(), Set.copyOf(paper.cashLikeTickers()), checks.lockedOut(),
                checks.noPrice(), monthly, stale, heldQty, checks.unfillable(), checks.wholeShares());
        // 검증기의 시장 몫 — 계좌의 받는 시점·시점 순위·이름(계좌2 명세 §10-5), 시장의 금액 표기. 기본 계좌는 시장 묶음 값 그대로.
        // 시각 지정 체결 계좌(계좌2)는 그 결정에서 닫힌 시점(조기 폐장 마감 뒤·지금 + 60초 안의 메뉴 시점·마감 5분 전 뒤의 장중 시장가 — §6-2)을 더합니다.
        OrderValidator.Market timingRules = profile.orderValidation();
        if (profile.timed()) {
            timingRules = timingRules.withClosed(UsTimedFills.closedTimings(profile.timings(), asOf, clock.instant(),
                    market.calendar()));
        } else if (market.definition() == KrPaperMarket.INSTANCE) {
            // 한국 매시 시점(한국 Claude 계좌2 — 단계 2a): 장 시간 변경일의 정규장 밖·종가 단일가 시간, 지금 + 60초 안. 매시 시점이 없는 계좌는 빈 표.
            Map<String, OrderValidator.Closed> closed = KrTimedLadder.closedTimings(profile.timings(), asOf, clock.instant(),
                    market.calendar());
            if (!closed.isEmpty()) {
                timingRules = timingRules.withClosed(closed);
            }
        }
        if (profile.freeTiming()) {
            // 받는 시점 이름(장중 판단의 장중 시장가)의 닫힘은 위에서 정해졌고, 여기서 응답에 나온 지정 시각마다 열쇠를 더합니다 — 순위는 기준 시각 순,
            // 범위 밖·지난 시각·시각 없는 AT_MINUTE는 닫힘.
            timingRules = FreeTiming.validation(timingRules, minutes, market.calendar().nextTradingDay(asOf), clock.instant(),
                    market.calendar(), market.definition() == KrPaperMarket.INSTANCE, profile.timings().contains(PaperBooks.MARKET));
        }
        List<Verdict> verdicts = OrderValidator.validate(proposed, ctx, limits, timingRules);

        // 주문을 반영한 예상 노출(클래스 설명) — 통과한 매도·매수만.
        Map<String, Double> sold = new HashMap<>();
        double bought = 0;
        double riskBought = 0;                                   // 그 가운데 현금성이 아닌 몫(위험 비중 — ADR 0063)
        List<Planned> planned = new ArrayList<>();
        int accepted = 0;
        for (int i = 0; i < verdicts.size(); i++) {
            Verdict v = verdicts.get(i);
            JsonNode raw = rawOrders.get(i);
            Double orderWeight = null;
            Double fraction = null;
            if (v.accepted()) {
                accepted++;
                if (OrderValidator.BUY.equals(v.order().side())) {
                    orderWeight = OrderValidator.buyIncrementPct(v.order(), ctx);
                    bought += orderWeight;
                    riskBought += paper.cashLike(v.order().ticker()) ? 0 : orderWeight;
                } else {
                    // 비율이 없으면 전량(장부 규칙) — 목표 0%("0%까지")도 같은 뜻이라 검증기가 통과시킨 것입니다.
                    fraction = v.order().sellFraction() == null ? null : Math.min(1.0, v.order().sellFraction());
                    sold.put(v.order().ticker(), fraction == null ? 1.0 : fraction);
                }
            }
            planned.add(new Planned(v, raw, orderWeight, fraction, reason(raw, v, weights, orderWeight)));
        }
        double expected = bought;
        double riskAfter = riskBought;
        for (Map.Entry<String, Double> held : weights.entrySet()) {
            double left = held.getValue() * (1.0 - sold.getOrDefault(held.getKey(), 0.0));
            expected += left;
            riskAfter += paper.cashLike(held.getKey()) ? 0 : left;
        }
        Double target = Json.asDouble(attempt.parsed(), "targetEquityExposurePct");
        boolean mismatch = target != null && Math.abs(target - expected) > MISMATCH_PCT;
        String status = accepted > 0 ? STATUS_OK : STATUS_NO_TRADE;

        // 스키마 검사를 지난 응답이라 뿌리는 객체입니다(decision.schema.json의 type: object).
        ObjectNode response = (ObjectNode) attempt.parsed().deepCopy();
        List<Map<String, Object>> validation = new ArrayList<>();
        for (Planned p : planned) {
            validation.add(verdictView(p, weights));
        }
        response.set("validation", mapper.valueToTree(validation));
        response.put("exposureMismatch", mismatch);
        response.put("expectedExposurePct", PaperQueryService.round2(expected));
        response.put("currentExposurePct", PaperQueryService.round2(view.exposurePct()));
        response.put("inputsStale", stale);
        response.put("monthlyDiscretionaryOrders", monthly);
        response.put("book", book());
        response.put("kind", kind);
        response.put("asOfTradingDate", asOf.toString());
        response.set("framework", mapper.valueToTree(FrameworkService.decisionView(attempt.frame())));
        response.set("settings", mapper.valueToTree(settingsView(claude, limits, paper)));
        putMeasure(response, attempt);
        ReturnPath.putAfter(response, riskAfter);
        return new Plan(verdicts, planned, target, expected, mismatch, accepted, status, response);
    }

    /**
     * 검증기 문맥의 시장별 칸 — 살 수 있는 종목·ETF·재진입 금지·가격 없음·이달 재량 주문 수·신선도와 한국만의 칸(지금 체결할 수 없는 종목·
     * 정수 주 재료 — 미국은 null). 장부 쪽 칸(순자산·현금·비중·보유 거래일·수량)·현금성·한도는 시장과 상관없이 {@link #plan}이 채웁니다.
     */
    record MarketChecks(Set<String> universe, Set<String> etfs, Set<String> lockedOut, Set<String> noPrice,
                        int monthly, boolean stale, Map<String, String> unfillable,
                        OrderValidator.WholeShares wholeShares) {
    }

    /**
     * 미국 칸 — 초기 결정은 패킷이 보인 유니버스·얼린 출발일 종가({@code closes} — 없으면 가격 없음)·신선도 판정 없음(얼린 확정 종가로
     * 체결), 정기 결정은 관측치 저장본의 종목·이어 쓴 봉과 봉 없는 보유(가격 없음)·24시간 신선도. ETF는 규칙 책 설정의 목록, 이달 재량 주문
     * 수는 {@link PacketBuilder#monthlyDiscretionaryOrders}.
     */
    private MarketChecks usChecks(LocalDate asOf, boolean initial, JsonNode body, Optional<Quotes> quotes,
                                  Set<String> universe, Map<String, PaperMarketData.SourcedClose> closes,
                                  List<Proposed> proposed, Set<String> heldTickers, Instant moment) {
        Set<String> noPrice = new TreeSet<>();
        boolean stale;
        if (initial) {
            for (Proposed p : proposed) {
                if (p.ticker() != null && !closes.containsKey(p.ticker())) {
                    noPrice.add(p.ticker());
                }
            }
            stale = false;   // 초기 결정은 얼린 출발일 확정 종가로 체결합니다
        } else {
            noPrice.addAll(noPriceTickers(quotes, heldTickers));
            stale = inputsStale(quotes, moment);
        }
        // 앞으로 체결로 출발하는 계좌(계좌2)는 출발 결정(INITIAL) 주문을 뺀 계산 — 패킷 9_portfolio와 같은 함수(PacketBuilder.ledger).
        int monthly = initial ? 0 : profile.timed() ? KrPacketBuilder.monthlyDiscretionaryOrders(store, book(), asOf)
                : PacketBuilder.monthlyDiscretionaryOrders(store.filledClaudeOrdersOfMonth(book(), asOf), asOf);
        return new MarketChecks(universe, RuleSettings.from(body).etfs(), lockedOut(asOf), noPrice, monthly, stale,
                null, null);
    }

    /**
     * 결정 기록의 측정 태그(2단계 명세 §6, {@link DecisionMeasure}) — 그 결정의 패킷에 일정(1b)·사건·서프라이즈가 있었는지. 패킷을
     * 보낸 결정이면 정기·수동·초기·미리보기·실패 모두 같은 자리({@code response.measure})에 남깁니다. 패킷을 만들지 않은 결정(일시정지·
     * 호출 상한 — {@link #recordSkipped})에는 없습니다 — "패킷이 없었다"와 "섹션이 비었다"가 섞이지 않게. 되돌릴 몫({@link ReturnPath} — 스위치가
     * SHADOW·ON인 계좌2의 정기·수동 결정)도 같은 자리({@code response.returnPath})에 남기고, 세지 않은 결정에는 그 칸이 없습니다.
     */
    private void putMeasure(ObjectNode response, Attempt attempt) {
        DecisionMeasure measure = attempt.packet().measure();
        if (measure != null) {
            response.set(DecisionMeasure.KEY, mapper.valueToTree(measure.toMap()));
        }
        if (attempt.packet().returnPath() != null) {
            response.set(ReturnPath.KEY, mapper.valueToTree(attempt.packet().returnPath()));
        }
    }

    private void putMeasure(Map<String, Object> response, Attempt attempt) {
        DecisionMeasure measure = attempt.packet().measure();
        if (measure != null) {
            response.put(DecisionMeasure.KEY, measure.toMap());
        }
        if (attempt.packet().returnPath() != null) {
            response.put(ReturnPath.KEY, attempt.packet().returnPath());
        }
    }

    /**
     * 주문 근거 — 모델이 쓴 {@code thesis·labels·invalidation} 그대로와 제안 값({@code proposed}), 검증할 때의 현재 비중, 장부에 낸
     * 비중(매수 증가분), 검증 문구.
     */
    private ObjectNode reason(JsonNode raw, Verdict v, Map<String, Double> weights, Double orderWeight) {
        ObjectNode reason = mapper.createObjectNode();
        reason.put("thesis", Json.asText(raw, "thesis"));
        JsonNode labels = Json.child(raw, "labels");
        reason.set("labels", labels == null ? mapper.createArrayNode() : labels.deepCopy());
        reason.put("invalidation", Json.asText(raw, "invalidation"));
        String executionNote = Json.asText(raw, "executionNote");
        if (executionNote != null) {
            // 계좌2만(응답 스키마에 executionNote가 있는 계좌) — 그 체결 시점을 고른 이유. 계좌1 주문의 근거는 이 칸이 없는 그대로.
            reason.put("executionNote", executionNote);
        }
        ObjectNode proposedNode = mapper.createObjectNode();
        for (String field : List.of("targetWeightPct", "sellFraction")) {
            JsonNode value = Json.child(raw, field);
            if (value == null) {
                proposedNode.putNull(field);
            } else {
                proposedNode.set(field, value.deepCopy());
            }
        }
        proposedNode.put("timing", Json.asText(raw, "timing"));
        if (raw.has("atLocal")) {
            // 자유 시점 판 응답만(스키마에 atLocal이 있는 판) — 받은 글자 그대로(시각 없음·틀린 모양도 그대로 남겨 거절 사유와 함께 보이게).
            proposedNode.set("atLocal", raw.get("atLocal").deepCopy());
        }
        reason.set("proposed", proposedNode);
        // 매수의 목표 비중(체결 뒤 그 종목 비중)을 규칙 책과 같은 키에도 — 주문 행의 targetWeightPct는 통과하면 살 금액(목표 − 현재)이라
        // 화면이 둘이 다를 때 "(목표 …%)"를 함께 적습니다(orderSizeText).
        if (v.order() != null && OrderValidator.BUY.equals(v.order().side()) && v.order().targetWeightPct() != null
                && Double.isFinite(v.order().targetWeightPct())) {
            reason.put("targetWeightPct", PaperQueryService.round4(v.order().targetWeightPct()));
        }
        String ticker = v.order() == null ? null : v.order().ticker();
        Double current = ticker == null ? null : weights.get(ticker);
        reason.put("currentWeightPct", PaperQueryService.round4(current));
        reason.put("orderWeightPct", PaperQueryService.round4(orderWeight));
        reason.put("validation", v.detail());
        reason.put("source", "claude");
        return reason;
    }

    private static Map<String, Object> verdictView(Planned p, Map<String, Double> weights) {
        Verdict v = p.verdict();
        Map<String, Object> row = new LinkedHashMap<>();
        Proposed o = v.order();
        row.put("ticker", o == null ? null : o.ticker());
        row.put("side", o == null ? null : o.side());
        row.put("targetWeightPct", o == null ? null : o.targetWeightPct());
        row.put("sellFraction", o == null ? null : o.sellFraction());
        row.put("timing", o == null ? null : FreeTiming.orderTiming(o.timing()));
        if (o != null && FreeTiming.keyed(o.timing())) {
            // 분 단위 지정 시각 주문 — 검증 표의 열쇠 대신 시점 이름과 시각(그 시장 현지 시각)으로.
            row.put("atLocal", FreeTiming.label(FreeTiming.timeOf(o.timing())));
        }
        row.put("accepted", v.accepted());
        row.put("rejectReason", v.rejectReason());
        row.put("detail", v.detail());
        row.put("currentWeightPct", o == null ? null : PaperQueryService.round4(weights.get(o.ticker())));
        row.put("orderWeightPct", PaperQueryService.round4(p.orderWeightPct()));
        return row;
    }

    /**
     * 판정을 주문 행으로 남깁니다({@link #orderRows}). 통과한 주문은 {@code accepted}가 PENDING이면 대기(기준 거래일 + 3거래일까지), CANCELLED면 취소
     * ({@value #PAUSED_DURING_CALL} — 호출 중 일시정지, 집행하지 않음), null이면(초기 결정 — 사후 체결 함수가 FILLED 행을 따로 만듦)
     * 남기지 않습니다. 거절한 주문은 늘 REJECTED와 사유로 남깁니다(무엇을 왜 거절했나).
     */
    void insertOrders(long decisionId, LocalDate asOf, Plan plan, String accepted) {
        for (Order order : orderRows(decisionId, asOf, plan, accepted)) {
            store.insertOrder(order);
        }
    }

    /**
     * {@link #insertOrders}가 남길 주문 행(번호 없음) — 같은 규칙으로 만들기만 하고 쓰지 않습니다. 대기 주문의 만료는 기준일 + 3거래일, 시각 지정 체결
     * 계좌(계좌2)는 목표 세션 E 하루(기준일 다음 거래일 — 계좌2 명세 §6-2, 시각 지정 주문은 장부 3a가 E 1분봉으로 다 푼 뒤 만료).
     */
    List<Order> orderRows(long decisionId, LocalDate asOf, Plan plan, String accepted) {
        boolean pending = PaperBooks.ORDER_PENDING.equals(accepted);
        LocalDate expires = profile.timed() ? market.calendar().nextTradingDay(asOf)
                : market.calendar().addTradingDays(asOf, RuleBookService.ORDER_EXPIRY_TRADING_DAYS);
        List<Order> out = new ArrayList<>();
        for (Planned p : plan.planned()) {
            Verdict v = p.verdict();
            Proposed o = v.order();
            boolean buy = OrderValidator.BUY.equals(o.side());
            if (v.accepted()) {
                if (accepted == null) {
                    continue;
                }
                out.add(new Order(0, book(), decisionId, o.ticker(), o.side(), null,
                        buy ? p.orderWeightPct() : null, buy ? null : p.sellFraction(), FreeTiming.orderTiming(o.timing()),
                        PacketBuilder.SOURCE_CLAUDE, accepted, pending ? null : PAUSED_DURING_CALL, p.reason(), asOf,
                        null, pending ? expires : null, null, FreeTiming.timeOf(o.timing())));
            } else {
                // 거절 행은 받은 값 그대로 — 시각을 읽지 못한 AT_MINUTE는 시각 없이(V22 CHECK가 거절 행에는 시각을 요구하지 않음).
                out.add(new Order(0, book(), decisionId, o.ticker(), o.side(), null,
                        buy ? o.targetWeightPct() : null, buy ? null : o.sellFraction(), FreeTiming.orderTiming(o.timing()),
                        PacketBuilder.SOURCE_CLAUDE, "REJECTED", v.rejectReason(), p.reason(), asOf, null, null, null,
                        FreeTiming.timeOf(o.timing())));
            }
        }
        return out;
    }

    /** 앞선 결정이 남긴 대기 주문을 "다음 결정이 대신함"으로 취소합니다(클래스 설명). 취소한 주문 번호. */
    List<Long> supersedePending() {
        List<Long> out = new ArrayList<>();
        for (Order order : store.ordersByStatus(book(), PaperBooks.ORDER_PENDING)) {
            if (PacketBuilder.SOURCE_CLAUDE.equals(order.source())) {
                store.markOrderStatus(order.id(), PaperBooks.ORDER_CANCELLED, "다음 결정이 대신함");
                out.add(order.id());
            }
        }
        return out;
    }

    /** 장중 확인 REPLACE가 대기 주문을 취소할 때의 사유. */
    static final String SUPERSEDED_BY_CHECKPOINT = "장중 확인이 대신함";

    /**
     * 장중 확인 REPLACE(계좌2 명세 §8 ⑩) — 이 계좌의 출처 CLAUDE 대기 주문 가운데 기준 시각 T({@link ExecutionAudit#targetAt(Order, LocalDate,
     * com.macrodash.analytics.TradingCalendar)} — 목표 세션 E의 그 시각, NEXT_CLOSE는 E 마감)가 {@code now}보다 뒤인 것만 {@value #SUPERSEDED_BY_CHECKPOINT}로
     * 취소합니다. T가 이미 지난 주문은 현실에서는 이미 체결됐을 주문이라 남겨 장부가 자료로 풉니다. T를 모르는 주문(기준 거래일 없음)은 건드리지
     * 않습니다. 아침 결정의 {@link #supersedePending}(전부)과 다른 범위입니다. 취소한 주문 번호.
     */
    List<Long> supersedePendingAfter(Instant now) {
        List<Long> out = new ArrayList<>();
        for (Order order : store.ordersByStatus(book(), PaperBooks.ORDER_PENDING)) {
            if (!PacketBuilder.SOURCE_CLAUDE.equals(order.source())) {
                continue;
            }
            // 한국 주문의 기준 시각은 한국 표로(시가 = 그날 개장 — 예상 상태·패킷과 같은 함수). 미국 표로 세면 한국 시가(09:00)를 09:30으로 보아
            // 09:30 전의 교체가 이미 체결된 것으로 본 시가 주문을 취소합니다(ADR 0027 명세 §5 — 한국 장중 판단은 09:10부터, ADR 0031).
            java.time.LocalDate session = ExecutionAudit.targetSession(order, market.calendar());
            Instant target = session == null ? null : market.definition() == KrPaperMarket.INSTANCE
                    ? KrExpectedState.targetAt(order, session, market.calendar())
                    : ExecutionAudit.targetAt(order, session, market.calendar());
            if (target != null && target.isAfter(now)) {
                store.markOrderStatus(order.id(), PaperBooks.ORDER_CANCELLED, SUPERSEDED_BY_CHECKPOINT);
                out.add(order.id());
            }
        }
        return out;
    }

    /** 정기 결정에서 살 수 있는 종목 — 관측치 저장본의 종목(패킷의 유니버스와 같은 규칙). */
    static Set<String> observedUniverse(Optional<Quotes> quotes) {
        Set<String> out = new TreeSet<>();
        quotes.ifPresent(q -> out.addAll(q.bars().keySet()));
        return out;
    }

    /**
     * 다음 세션(주문이 체결될 날)에도 재진입 금지인 종목 — 장부가 체결 때 보는 날과 같습니다. 장중 감시가 낸 대기 STOP 종목도 넣습니다(ADR 0032 결정 8 —
     * 반영되면 재진입 금지가 걸릴 종목이라 새 매수는 헛주문, {@link StopWatch#pendingWatchStops}).
     */
    private Set<String> lockedOut(LocalDate asOf) {
        LocalDate fillDay = market.calendar().nextTradingDay(asOf);
        Set<String> out = new TreeSet<>();
        for (Lockout lockout : store.lockouts(book())) {
            if (TrailingStop.lockedOut(lockout.untilTradingDate(), fillDay)) {
                out.add(lockout.ticker());
            }
        }
        out.addAll(StopWatch.pendingWatchStops(store.ordersByStatus(book(), PaperBooks.ORDER_PENDING)));
        return out;
    }

    // ------------------------------------------------------------------ 기록
    Decision decisionRow(long id, LocalDate asOf, String kind, String status, SettingsRow row,
                                 ClaudeSettings claude, Attempt attempt, Double target, JsonNode response, String error,
                                 boolean pricesFinal) {
        return decisionRow(id, asOf, kind, status, row, claude, attempt, target, response, error, pricesFinal, 0);
    }

    Decision decisionRow(long id, LocalDate asOf, String kind, String status, SettingsRow row,
                                 ClaudeSettings claude, Attempt attempt, Double target, JsonNode response, String error,
                                 boolean pricesFinal, int retryCount) {
        return new Decision(id, book(), asOf, kind, null, status, claude.model(),
                attempt.frame().version(), row.version(), attempt.selectionAsOf(), target, attempt.packet().body(),
                attempt.packet().sha256(), attempt.result().text(), response, mapper.valueToTree(usageView(attempt)), error,
                attempt.packet().noteIds(), pricesFinal, attempt.result().latencyMs(), retryCount,
                attempt.packet().text());
    }

    /**
     * 호출이 실패한 결정 — 패킷·원문·사용량·사유는 남기고 주문은 없습니다(C3·C7). 재시도였으면 같은 행을 바꿉니다. 계좌1 장중 확인(CHECKPOINT)은
     * 다시 부르지 않고 아침 주문이 그대로라 계좌2 장중 확인과 같은 문구입니다(QA-191).
     */
    Decision recordFailure(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude,
                                   boolean pricesFinal, Attempt attempt, Decision retrying) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("summary", RuleBookService.CHECKPOINT.equals(kind)
                ? statusLabel(attempt.status()) + " — 장중 확인 재시도 없음(아침 주문 그대로)"
                : statusLabel(attempt.status()) + " — 그날 재량 주문 없음(리스크 규칙은 계속)"
                + (STATUS_API_ERROR.equals(attempt.status()) && retrying == null ? ". 같은 거래일에 한 번 다시 부릅니다" : ""));
        response.put("book", book());
        response.put("kind", kind);
        response.put("asOfTradingDate", asOf.toString());
        Map<String, Object> failure = new LinkedHashMap<>();
        failure.put("status", attempt.status());
        failure.put("errorKind", attempt.result().errorKind());
        failure.put("message", attempt.error());
        failure.put("stopReason", attempt.result().stopReason());
        failure.put("charged", attempt.result().charged());
        failure.put("violations", attempt.violations());
        failure.put("retry", retrying != null);
        response.put("failure", failure);
        response.put("framework", FrameworkService.decisionView(attempt.frame()));
        response.put("settings", claudeView(claude));
        putMeasure(response, attempt);
        Decision d = decisionRow(retrying == null ? 0 : retrying.id(), asOf, kind, attempt.status(), row, claude, attempt,
                null, mapper.valueToTree(response), attempt.error(), pricesFinal);
        Decision saved = store.atomically(() -> {
            if (retrying != null) {
                if (store.updateDecisionRetry(d)) {
                    recordFrame(retrying.id(), attempt);
                }
                return store.decision(retrying.id()).orElseThrow();
            }
            Optional<Long> id = store.insertDecisionIfAbsent(d);
            id.ifPresent(inserted -> recordFrame(inserted, attempt));   // 실패한 호출도 어느 글로 보냈는지 남김(ADR 0057 단계 3)
            return id.flatMap(store::decision)
                    .orElseGet(() -> store.decisionFor(book(), asOf, kind).orElseThrow());
        });
        log.warn("Claude 책 결정 {} {}{}: {} — {}", asOf, kind, retrying == null ? "" : "(재시도)", attempt.status(),
                attempt.error());
        return saved;
    }

    /**
     * 받은(과금된) 응답을 검증·저장하다 예외가 난 결정 — 원문·사용량·오류를 <b>따로 한 트랜잭션</b>으로 남기고 다시 부르지 않는 행
     * ({@code API_ERROR}·{@code retry_count = 1}, {@link ClaudeBookService#retryable} 거짓)으로 둡니다. 행이 없으면 결정 작업이 다음 주기에 Claude를
     * 또 불러(유료) 같은 날 호출이 명세 C7의 "재시도 한 번"을 넘고, 예외가 되풀이되면 하루 호출 상한까지 갑니다. 상태는 V8 CHECK 안의
     * 가장 가까운 것(호출 쪽 오류)이고 {@code response.failure.stage = AFTER_RESPONSE}로 구분합니다. 이 기록까지 실패하면(DB 장애)
     * 로그만 남기고, 호출한 쪽은 원래 예외를 받습니다.
     *
     * <p>장중 확인(kind {@code CHECKPOINT} — {@link PaperCheckpointJob})과 장중 판단(kind {@code INTRADAY_n} — {@link PaperIntradayJob}·
     * {@link PaperKrIntradayJob})도 같은 함수로 남깁니다(리뷰 F1·OPS-1). 그 행은 결정 작업이 재시도하지 않는 종류라 {@code retry_count}가 0입니다 —
     * 결정 주기 호출 수({@link ClaudeBookService#claude2CallsInCycle})가 한 번으로 세게(QA-363 — 장중 판단을 1로 남겨 두 번으로 셌음).
     */
    void recordAfterResponse(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude,
                                     boolean pricesFinal, Attempt attempt, Decision retrying, RuntimeException cause) {
        recordAfterResponse(asOf, kind, row, claude, pricesFinal, attempt, retrying, cause, null);
    }

    /**
     * {@link #recordAfterResponse(LocalDate, String, SettingsRow, ClaudeSettings, boolean, Attempt, Decision, RuntimeException)}에 응답의
     * {@code checkpoint} 칸(장중 확인 요청 — {@link PaperCheckpointJob}의 일반 응답과 같은 모양, 기준 거래일 뒤)을 더한 것. null이면 칸을 넣지 않습니다
     * (아침 결정 — 응답이 그대로).
     */
    void recordAfterResponse(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude,
                                     boolean pricesFinal, Attempt attempt, Decision retrying, RuntimeException cause,
                                     JsonNode checkpointRequest) {
        String message = clip("응답을 받은 뒤 검증·저장 중 오류(과금된 응답 — 다시 부르지 않음): " + cause, ERROR_CHARS);
        boolean checkpoint = RuleBookService.CHECKPOINT.equals(kind);
        boolean intraday = RuleBookService.intraday(kind);
        try {
            Map<String, Object> response = new LinkedHashMap<>();
            response.put("summary", intraday
                    ? "응답을 받은 뒤 검증·저장 중 오류 — 장중 판단 재시도 없음(대기 주문 그대로). 과금된 응답이라 다시 부르지 않습니다"
                    : checkpoint
                    ? "응답을 받은 뒤 검증·저장 중 오류 — 장중 확인 재시도 없음(아침 주문 그대로). 과금된 응답이라 다시 부르지 않습니다"
                    : "응답을 받은 뒤 검증·저장 중 오류 — 그날 재량 주문 없음(리스크 규칙은 계속). 과금된 응답이라 같은 "
                    + "거래일에 다시 부르지 않습니다");
            response.put("book", book());
            response.put("kind", kind);
            response.put("asOfTradingDate", asOf.toString());
            if (checkpointRequest != null) {
                response.put("checkpoint", checkpointRequest);
            }
            Map<String, Object> failure = new LinkedHashMap<>();
            failure.put("status", STATUS_API_ERROR);
            failure.put("stage", "AFTER_RESPONSE");
            failure.put("errorKind", null);
            failure.put("message", message);
            failure.put("stopReason", attempt.result().stopReason());
            failure.put("charged", attempt.result().charged());
            failure.put("violations", List.of());
            failure.put("retry", retrying != null);
            response.put("failure", failure);
            response.put("framework", FrameworkService.decisionView(attempt.frame()));
            response.put("settings", claudeView(claude));
            putMeasure(response, attempt);
            Decision d = decisionRow(retrying == null ? 0 : retrying.id(), asOf, kind, STATUS_API_ERROR, row, claude,
                    attempt, null, mapper.valueToTree(response), message, pricesFinal, checkpoint || intraday ? 0 : 1);
            store.atomically(() -> {
                if (retrying != null) {
                    store.updateDecisionRetry(d);   // 재시도 수가 1이 됩니다(그사이 바뀐 행이면 아무것도 안 함)
                } else {
                    store.insertDecisionIfAbsent(d);   // 그사이 생긴 행이 있으면 그 행이 그날 결정입니다
                }
                return null;
            });
            log.warn("Claude 책 결정 {} {}{}: 응답을 받은 뒤 오류 — 다시 부르지 않는 API_ERROR로 남김: {}", asOf, kind,
                    retrying == null ? "" : "(재시도)", cause.toString());
        } catch (RuntimeException e) {
            cause.addSuppressed(e);
            log.error("Claude 책 결정 {} {}: 응답을 받은 뒤의 오류({})를 기록하지도 못했습니다 — 다음 결정 작업이 Claude를 다시 부를 "
                    + "수 있습니다: {}", asOf, kind, cause.toString(), e.toString());
        }
    }

    /** Claude를 부르지 않은 결정(일시정지·호출 상한) — 패킷·모델 없이 사유만. */
    Decision recordSkipped(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude,
                                   boolean pricesFinal, String reason) {
        return recordSkipped(asOf, kind, row, claude, pricesFinal, reason, Map.of());
    }

    /** {@link #recordSkipped(LocalDate, String, SettingsRow, ClaudeSettings, boolean, String)}에 응답 칸({@code extra}, 사유 뒤·설정 앞)을 더한 것. */
    private Decision recordSkipped(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude,
                                   boolean pricesFinal, String reason, Map<String, Object> extra) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("summary", reason);
        response.put("book", book());
        response.put("kind", kind);
        response.put("asOfTradingDate", asOf.toString());
        response.put("skipped", reason);
        response.putAll(extra);
        response.put("settings", claudeView(claude));
        return store.atomically(() -> {
            Optional<Long> id = store.insertDecisionIfAbsent(new Decision(0, book(), asOf, kind, null,
                    STATUS_SKIPPED, null, null, row.version(), null, null, null, null, null, mapper.valueToTree(response),
                    null, null, null, pricesFinal, null, 0));
            return id.flatMap(store::decision)
                    .orElseGet(() -> store.decisionFor(book(), asOf, kind).orElseThrow());
        });
    }

    /**
     * 호출 상한으로 부르지 못함. 새 결정이면 SKIPPED로 남기고, 재시도 차례였으면 그 행의 재시도를 쓴 것으로 남깁니다(상태는 API
     * 오류 그대로, 사유를 덧붙임) — 남겨 두면 결정 작업이 10분마다 다시 와서 같은 이유로 건너뜁니다.
     */
    Decision capSkipped(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude, boolean pricesFinal,
                                Decision retrying, LocalDate today, boolean scheduled) {
        String message = capMessage(claude, today, scheduled);
        if (retrying == null) {
            log.info("Claude 책 결정 {} {}: {}", asOf, kind, message);
            return recordSkipped(asOf, kind, row, claude, pricesFinal, message + " — 그날 재량 주문 없음");
        }
        return retryNotMade(retrying, message);
    }

    /**
     * 재시도 차례였던 API 오류 행에 '재시도 안 함: 사유'를 덧붙이고 재시도를 쓴 것으로 남깁니다(상태는 API 오류 그대로) — 남겨 두면 결정 작업이
     * 10분마다 다시 와서 같은 이유로 건너뜁니다. 호출 상한({@link #capSkipped})과 계좌2의 개장 전 컷오프·소상한이 씁니다.
     */
    Decision retryNotMade(Decision retrying, String message) {
        String error = clip((retrying.error() == null ? "" : retrying.error() + " · ") + "재시도 안 함: " + message,
                ERROR_CHARS);
        store.updateDecisionRetry(new Decision(retrying.id(), retrying.bookCode(), retrying.asOfTradingDate(),
                retrying.kind(), retrying.decidedAt(), retrying.status(), retrying.model(), retrying.frameworkVersion(),
                retrying.settingsVersion(), retrying.selectionAsOf(), retrying.targetExposurePct(), retrying.packet(),
                retrying.packetHash(), retrying.responseRaw(), retrying.response(), retrying.usage(), error,
                retrying.noteIds(), retrying.pricesFinal(), retrying.latencyMs(), retrying.retryCount(),
                retrying.packetText()));
        log.info("Claude 책 결정 {} {}: 재시도하지 않음 — {}", retrying.asOfTradingDate(), retrying.kind(), message);
        return store.decision(retrying.id()).orElseThrow();
    }

    /**
     * 결정 기한이 지나 Claude를 부르지 않은 그 세션의 행(사용자 결정 v4, E2b — 기한 뒤 그 세션을 결정하지 않는 시장, 한국). 새 결정이면 호출 상한의
     * {@code SKIPPED} 행과 같은 모양(패킷·모델 없음)에 기한({@code pastDeadline}·{@code deadlineKst})·사유 구분({@code skippedReason} — 규칙 계좌 기한
     * 지남 행의 {@code noTradeReason}과 같은 판정: ⑤ 미달이면 '069500 D 봉 없음(휴장 또는 지연)', 아니면 '기한 지남')·그 판정
     * ({@code gates}·{@code waitedFor}·{@code gatesJudgedAtKst}·{@code gatesBasis})을 더해 남기고, 재시도 차례였으면 그 행의 재시도를 쓴 것으로 남깁니다
     * (호출 상한과 같음 — 상태는 API 오류 그대로, 사유를 덧붙임). 가격을 보지 않아 {@code prices_final}은 거짓입니다.
     *
     * @param judged 그 세션 Claude 계좌 몫의 기한 전 마지막 판정(없으면 기한 뒤 판정), 판정하지 못했으면 null
     */
    Decision deadlineSkipped(LocalDate asOf, String kind, SettingsRow row, ClaudeSettings claude, Decision retrying,
                             Instant deadline, KrDecisionGates.Judged judged) {
        List<KrDecisionGates.Gate> gates = judged == null ? null : judged.gates();
        boolean anchorMissing = KrDecisionGates.anchorMissing(gates);
        String reason = anchorMissing ? KrRuleBookService.ANCHOR_MISSING_REASON : KrRuleBookService.PAST_DEADLINE_REASON;
        String message = "결정 기한(" + Kst.stamp(deadline) + ")이 지나 Claude를 부르지 않았습니다"
                + (anchorMissing ? " — " + reason : "");
        if (retrying != null) {
            String error = clip((retrying.error() == null ? "" : retrying.error() + " · ") + "재시도 안 함: " + message,
                    ERROR_CHARS);
            store.updateDecisionRetry(new Decision(retrying.id(), retrying.bookCode(), retrying.asOfTradingDate(),
                    retrying.kind(), retrying.decidedAt(), retrying.status(), retrying.model(),
                    retrying.frameworkVersion(), retrying.settingsVersion(), retrying.selectionAsOf(),
                    retrying.targetExposurePct(), retrying.packet(), retrying.packetHash(), retrying.responseRaw(),
                    retrying.response(), retrying.usage(), error, retrying.noteIds(), retrying.pricesFinal(),
                    retrying.latencyMs(), retrying.retryCount(), retrying.packetText()));
            log.info("Claude 책 결정 {} {}: 재시도하지 않음 — {}", asOf, kind, message);
            return store.decision(retrying.id()).orElseThrow();
        }
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("skippedReason", reason);
        extra.put("pastDeadline", true);
        extra.put("deadlineKst", Kst.stamp(deadline));
        extra.put("gates", gates == null ? null : gates.stream().map(KrDecisionGates.Gate::view).toList());
        extra.put("waitedFor", gates == null ? null : KrDecisionGates.blocking(gates));
        extra.put("gatesJudgedAtKst", judged == null ? null : Kst.stamp(judged.at()));
        extra.put("gatesBasis", judged == null ? null : judged.basis());
        log.info("Claude 책 결정 {} {}: {}", asOf, kind, message);
        return recordSkipped(asOf, kind, row, claude, false, message + " — 그날 재량 주문 없음", extra);
    }

    /** 그날 이 호출에 남은 횟수 — 정기 작업은 상한까지, 수동 호출은 정기 작업 몫을 남긴 문턱까지({@link ClaudeSettings#callLimit}). */
    int callsLeft(LocalDate today, ClaudeSettings claude, boolean scheduled) {
        int used = store.apiUsage(today).map(PaperStore.ApiUsage::calls).orElse(0);
        return claude.callLimit(scheduled) - used;
    }

    static String statusLabel(String status) {
        return switch (status) {
            case STATUS_REFUSED -> "Claude가 거절함(refusal)";
            case STATUS_FORMAT_ERROR -> "응답 형식 오류";
            case STATUS_API_ERROR -> "API 오류";
            default -> status;
        };
    }

    /**
     * 호출 한 번의 작업 기록용 사용 — {@code status}(응답을 받았으면 {@code RESPONDED}, 아니면 실패 상태)·{@link #usageView}·{@code estCostUsd}(지금
     * 설정 단가 — {@link PaperApiCalls#estimateCostUsd}, 모르면 null). 결정 행 없이 끝난 한국 출발의 호출을 작업 기록에서 셀 수 있게 합니다(2단계 명세
     * §4-10, 묶음 E 리뷰).
     */
    Map<String, Object> callView(Attempt attempt) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", attempt.succeeded() ? "RESPONDED" : attempt.status());
        out.putAll(usageView(attempt));
        Double cost = null;
        try {
            cost = calls.estimateCostUsd(attempt.model(), attempt.result());
        } catch (RuntimeException e) {
            log.warn("출발 호출의 추정 비용을 셀 수 없습니다 — 비워 둡니다: {}", e.toString());
        }
        out.put("estCostUsd", cost);
        return out;
    }

    static Map<String, Object> usageView(Attempt attempt) {
        AiService.StructuredResult r = attempt.result();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", attempt.model());
        out.put("effort", attempt.effort());
        out.put("inputTokens", r.inputTokens());
        out.put("outputTokens", r.outputTokens());
        out.put("cacheReadTokens", r.cacheReadTokens());
        out.put("cacheWriteTokens", r.cacheWriteTokens());
        out.put("latencyMs", r.latencyMs());
        out.put("stopReason", r.stopReason());
        out.put("charged", r.charged());
        out.put("errorKind", r.errorKind());
        return out;
    }

    private static Map<String, Object> claudeView(ClaudeSettings claude) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", claude.model());
        out.put("effort", claude.effort());
        out.put("dailyCallCap", claude.dailyCallCap());
        out.put("fallbacks", claude.fallbacks());
        return out;
    }

    private static Map<String, Object> settingsView(ClaudeSettings claude, OrderValidator.Limits limits,
                                                    PaperSettings paper) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("model", claude.model());
        out.put("effort", claude.effort());
        out.put("dailyCallCap", claude.dailyCallCap());
        out.put("maxWeightStockPct", limits.maxWeightStockPct());
        out.put("maxWeightEtfPct", limits.maxWeightEtfPct());
        out.put("maxPositions", limits.maxPositions());
        out.put("minOrderNotional", limits.minOrderNotional());
        out.put("maxDiscretionaryOrdersPerMonth", limits.maxDiscretionaryOrdersPerMonth());
        out.put("minHoldTradingDaysForSell", limits.minHoldTradingDaysForSell());
        out.put("cashLikeTickers", paper.cashLikeTickers());
        out.put("mismatchPct", MISMATCH_PCT);
        out.put("fallbacks", claude.fallbacks());
        return out;
    }

    static List<Map<String, Object>> fillsView(List<Fill> fills) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Fill f : fills) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("orderId", f.orderId());
            row.put("ticker", f.ticker());
            row.put("side", f.side());
            row.put("qty", f.qty());
            row.put("price", PaperQueryService.round4(f.price()));
            row.put("rawPrice", PaperQueryService.round4(f.rawPrice()));
            row.put("gross", PaperQueryService.round2(f.gross()));
            row.put("priceSource", f.priceSource());
            out.add(row);
        }
        return out;
    }
}
