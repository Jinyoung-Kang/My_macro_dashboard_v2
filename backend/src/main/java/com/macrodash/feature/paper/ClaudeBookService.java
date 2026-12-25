package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.OrderValidator;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.Attempt;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.LedgerView;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.MarketContext;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.Plan;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.Planned;
import com.macrodash.feature.paper.PaperMarketData.Quotes;
import com.macrodash.read.StoreReader;
import com.macrodash.store.InfoStore;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Book;
import com.macrodash.store.PaperStore.BookState;
import com.macrodash.store.PaperStore.Decision;
import com.macrodash.store.PaperStore.Fill;
import com.macrodash.store.PaperStore.Selection;
import com.macrodash.store.PaperStore.SettingsRow;
import com.macrodash.store.PaperStore.StartPrice;
import com.macrodash.store.RegimeLogStore;
import com.macrodash.store.StoreRepository;
import com.macrodash.support.InvalidRequestException;
import com.macrodash.support.Json;
import com.macrodash.support.Params;
import com.macrodash.support.TooManyRequestsException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

import static com.macrodash.feature.paper.ClaudeDecisionPipeline.cashOnly;
import static com.macrodash.feature.paper.ClaudeDecisionPipeline.fillsView;
import static com.macrodash.feature.paper.ClaudeDecisionPipeline.observedUniverse;
import static com.macrodash.feature.paper.ClaudeDecisionPipeline.statusLabel;
import static com.macrodash.feature.paper.ClaudeDecisionPipeline.usageView;

/**
 * Claude 재량 책(실험군) — 하루 한 번 Claude가 입력 패킷을 보고 주문과 목표 주식 노출을 <b>제안</b>하고, 검증기가 하드 규칙으로
 * 통과·거절합니다(명세 C1~C11·D5·D7·D18·D26, 설계 §5-1~§5-6).
 *
 * <p><b>결정 한 번</b>({@link #decide}): ① 일일 호출 상한(설정 {@code apiDailyCallCap}, 기본 30(2026-10-29 사용자 결정 — v2 처음 20, v1 처음 6) — KST 하루, 결정·미리보기·시작·재시도와
 * 프레임 제안을 모두 셈 — {@link PaperApiCalls}. 두 책이 한 줄을 함께 쓰고, 수동 호출(미리보기·시작·수동 결정·프레임 제안·수동 복기)은 정기 작업 몫
 * {@code apiScheduledReserve}(기본 7)를 남긴 문턱까지, 정기 작업은 상한까지 — 2단계 명세 §4-10, {@link ClaudeSettings#callLimit}) → ② 시스템 프롬프트(지금 프레임 판을 결정 시점 설정으로 렌더링한 것 —
 * {@link FrameworkService#render}, 판이 없으면 임시 v0을 시드) → ③ 패킷({@link PacketBuilder}, 섹션 1에 그 판 번호) →
 * ④ 구조화 출력 호출 한 번({@link AiService#structuredStreaming}, 설정 {@code model}·{@code effort}, 자동 전환 없음 — D5) → ⑤ 사용량 기록
 * (성공·실패 모두 호출 +1, 토큰·추정 비용 합산) → ⑥ 스키마 전체 검사({@link StructuredSchema#validate} — API에는 보낼 수 없는 범위·길이·개수
 * 제약까지, D26) → ⑦ 검증기({@link OrderValidator}) → 통과 주문은 대기(PENDING, 출처 CLAUDE, 시점은 응답대로), 거절 주문은 사유와
 * 함께 REJECTED → ⑧ 결정 기록(패킷·해시·원문·검증한 응답·사용량·모델·프레임 판·설정 판·목표 노출·exposureMismatch·메모 번호·지연·
 * 확정 종가·측정 태그 {@code response.measure}). 프레임 판은 Claude를 부른 결정이면 늘 남깁니다(임시 v0 포함 — 응답의 {@code framework = {version, status, title}}).
 *
 * <p><b>실패</b>(C3·C7): 401·403·404·429·5xx·연결·시간 초과와 스키마를 끝내 맞추지 못한 채 끝난 응답({@code SCHEMA} — 다시 보내면 성공할 수
 * 있음)은 {@code API_ERROR}, 안전 분류기 거절은 {@code REFUSED}, JSON이 아니거나
 * 스키마 밖이면 {@code FORMAT_ERROR}. 출력 한도로 잘린 응답({@code MAX_TOKENS})과 200인데 텍스트가 없는 응답({@code EMPTY})도 모델이
 * 이미 답한(과금된) 스키마 밖 응답이라 {@code FORMAT_ERROR}입니다. 어느 실패든 그날 재량 주문은 없고 기록만 남습니다 — 리스크 규칙
 * (스탑)은 장부가 따로 계속합니다. <b>재시도는 API_ERROR만, 같은 거래일·같은 종류에 한 번</b>: 다음 결정 작업(또는 같은 버튼)이 그 행을
 * 다시 내고({@code retry_count = 1}) 행을 새로 만들지 않습니다. 거절·형식 오류는 같은 입력이면 같은 답일 가능성이 커 다시 부르지
 * 않습니다(비용만 듦). <b>응답을 받은 뒤</b>(과금됨) 검증·저장이 예외로 끝나도 원문·사용량·오류를 따로 한 트랜잭션으로 남기고 다시 부르지
 * 않는 행({@code API_ERROR}·{@code retry_count = 1})으로 둡니다 — 행이 없으면 결정 작업이 다음 주기마다 Claude를 또 부릅니다.
 *
 * <p><b>매수 비중의 두 뜻</b>: Claude 응답의 BUY {@code targetWeightPct}는 "체결 뒤 그 종목의 목표 비중"(검증기·패킷 하드 규칙)이고,
 * 장부의 매수 주문 {@code targetWeightPct}는 "체결 시점 순자산 대비 살 금액"(규칙 책과 같음)입니다. 그래서 통과한 매수는
 * {@link OrderValidator#buyIncrementPct}(목표 − 현재)를 주문에 넣고 목표는 근거({@code reason.proposed}, 규칙 책과 같은 키
 * {@code reason.targetWeightPct}에도)에 남깁니다 — 그대로 넣으면 이미 든 종목을 목표보다 더 삽니다. 거절한 매수(REJECTED) 행은 집행되지
 * 않으므로 받은 값 그대로(목표 비중) 남깁니다 — "무엇을 왜 거절했나"가 기록에 보이게(V8 주문 표 설명). 화면은 거절 행을 "목표 …%
 * (제안)"으로 적습니다.
 *
 * <p><b>새 결정은 앞선 대기 주문을 대신합니다</b>: 검증까지 끝난 결정(OK·NO_TRADE)은 이 책에 남은 앞선 결정의 대기 주문을 취소합니다
 * ("다음 결정이 대신함"). 패킷에 대기 주문이 없어 Claude는 그 주문을 모른 채 정하므로, 남기면 같은 매수가 두 번 체결됩니다. 실패한
 * 결정은 판단이 없으니 앞선 주문을 건드리지 않습니다(그 주문은 3거래일 뒤 만료).
 *
 * <p><b>노출</b>: {@code targetEquityExposurePct}는 기록·표시용입니다(C11). 주문을 반영한 예상 노출(보유 비중 × (1 − 통과한 매도 비율) +
 * 통과한 매수 증가분, 현금성 포함 — 장부·패킷의 {@code exposurePct}와 같은 정의)과 15%p 넘게 다르면 {@code exposureMismatch = true}로
 * 남기고 숫자를 맞추지 않습니다(설계 §5-3). 노출 0%·100%는 거절 사유가 아닙니다(D7).
 *
 * <p><b>Claude 호출은 장부 잠금 밖에서</b> 합니다(몇 분 걸릴 수 있음 — 그동안 리스크 점검이 멈추지 않게). 응답을 받은 뒤 잠금 안에서
 * 그때의 장부로 검증하고 결정·주문을 한 트랜잭션으로 남깁니다. 그사이 책이 바뀌었으면 잠금 안에서 다시 봅니다: <b>일시정지</b>면 결정은
 * 응답·검증과 함께 {@code SKIPPED}로 남기되 통과 주문은 대기가 아니라 취소({@value #PAUSED_DURING_CALL})로 남기고 앞선 대기 주문도
 * 건드리지 않습니다(일시정지가 대기 주문을 취소하는 것과 같은 이유 — 재개했을 때 묵은 주문이 그날 가격으로 체결되지 않게, 규칙 책과
 * 같음). <b>초기화</b>(리셋 — 시작 전)됐거나 <b>초기화 뒤 다시 시작</b>했으면(출발일은 같아도 초기 결정이 새 행) 결정을 남기지 않고
 * 400입니다 — 리셋 전 장부로 만든 결정이고, 새 책에 남기면 새 책의 그날 결정을 막습니다.
 *
 * <p>초기 결정({@link #start})·미리보기({@link #preview})는 {@code dashboard.paper.start-date} 기준 초기 패킷(그날 이하 값만, C6)으로
 * 부르고, 시작은 통과 주문을 얼려 둔 출발일 종가로 사후 체결합니다(규칙 책과 같은 함수 — {@link PaperLedgerService#backfill}).
 *
 * <p><b>시장 문맥</b>(2단계 명세 §9 A6): 하루 결정은 시장 묶음({@link PaperMarket})을 받아 그 시장의 Claude 책·관측치·달력과 그 시장의
 * 결정 파이프라인(패킷·응답 스키마·시스템 프롬프트의 시장별 부분 — {@link ClaudeDecisionPipeline.MarketContext})으로 냅니다. 다른 시장
 * 책은 건드리지 않습니다. 시장을 받지 않는 옛 시그니처는 미국입니다. 운영 문맥은 미국·한국 둘이고({@link #marketContexts}), 시작·미리보기는
 * 미국 것입니다(13F 출발일 선정·출발일 종가 사후 체결 — 한국은 출발일 사후 체결이 없음, 명세 K28). 한국 결정은 결정 작업이 그 실행의 관측치·읽은
 * 순간을 넘기고({@link ClaudeDecisionPipeline.Observed}), 한국 출발은 네 계좌 출발 파이프라인의 Claude 몫입니다(E2b). 파이프라인의 열쇠는
 * 시장이 아니라 Claude 계좌 코드이고(계좌 프로필 {@link ClaudeBookProfile} — 계좌2 명세 §9-1), 시장을 받는 결정은 그 시장 기본 Claude 계좌
 * ({@link PaperMarket#claudeBook})의 파이프라인으로 냅니다.
 *
 * <p>하루 결정은 결정 작업이 연 실행 문맥({@link MarketRun})을 받아 그 실행이 읽은 설정 행으로 결정 행({@code settings_version})·패킷·
 * 시스템 프롬프트·검증을 하고, 그 실행의 달력으로 주문 만료·재진입 금지를 셉니다(C1a). 시장 묶음을 받으면(옛 시그니처·시험) 고정
 * 달력과 지금 설정 행으로 실행을 그 자리에서 엽니다({@link MarketRun#of}).
 */
@Service
public class ClaudeBookService {

    private static final Logger log = LoggerFactory.getLogger(ClaudeBookService.class);

    /** 프레임 서비스 — 그래프 저장소(ADR 0057)는 여기 한 곳에서 받습니다(파이프라인의 펼치기 계산과 결정 행의 기록이 같은 저장소를 봄). */
    private final FrameworkService framework;

    /** 시험이 그래프 저장소를 잇는 자리 — 운영에서는 스프링이 {@link FrameworkService#setGraphStore}로 잇습니다. */
    void setFrameGraphStore(com.macrodash.store.FrameGraphStore frameGraphs) {
        framework.setGraphStore(frameGraphs);
    }

    /** 시작·미리보기·옛 시그니처의 시장(클래스 설명). */
    private static final PaperMarket US = UsPaperMarket.INSTANCE;

    /** 결정 상태(paper_decisions.status CHECK). */
    public static final String STATUS_OK = "OK";
    public static final String STATUS_NO_TRADE = "NO_TRADE";
    public static final String STATUS_REFUSED = "REFUSED";
    public static final String STATUS_FORMAT_ERROR = "FORMAT_ERROR";
    public static final String STATUS_API_ERROR = "API_ERROR";
    public static final String STATUS_SKIPPED = "SKIPPED";

    /**
     * 고를 수 있는 모델(D5)·effort(C2). 설정 검사({@link PaperSettingKeys})와 같은 목록입니다. 앞 판 Sonnet 5.5도 받습니다(2026-12-22) — 목록에서
     * 빼면 그 모델을 적어 둔 설정 판이 저장 없이 기본 모델로 읽혀({@link ClaudeSettings#from}) 모델이 바뀐 때가 설정 판에 남지 않고, 옛 표본의
     * 재실행 대조({@link FrameReplay})도 다른 모델로 나갑니다.
     */
    public static final List<String> MODELS = List.of("claude-sonnet-5-6", "claude-sonnet-5-5", "claude-haiku-5-5");
    public static final List<String> EFFORTS = List.of("low", "medium", "high", "xhigh", "max");
    static final String DEFAULT_MODEL = "claude-sonnet-5-6";
    static final String DEFAULT_EFFORT = "high";
    static final int DEFAULT_DAILY_CALL_CAP = 30;
    /**
     * 일일 호출 상한의 최댓값 — 설정 실수(600)로 하루 비용이 백 배가 되지 않게. 50에서 100으로 넓혔습니다(ADR 0027 결정 9 — 자유 시점 판을 켜는 저장에서
     * 상한 60·예약 20). ADR 0031(장중 판단 최대 3)은 상한 70·예약 30을 저장합니다 — 네 계좌의 정기 호출(결정 1 + 재시도 1 + 장중 판단 3, KST 하루에
     * 미국 두 세션이 걸침) 하루 최악 EST 22·EDT 26회가 예약 안에 듭니다. 기본값({@value #DEFAULT_DAILY_CALL_CAP})은 그대로입니다.
     */
    static final int MAX_DAILY_CALL_CAP = 100;

    /** 응답 스키마(설계 §5-3) — API용(제약을 걷어 낸 것)과 검사용(전체)이 같은 파일입니다(D26). */
    static final String SCHEMA_RESOURCE = "paper/decision.schema.json";
    /**
     * 한국 Claude 계좌의 응답 스키마(2단계 명세 §4-7·K34, E2a) — 미국 파일과 같은 {@code schemaVersion}이고 다른 점은 주문의 {@code timing}
     * enum({@link KrPaperMarket#timings} — {@code ALLOW_NEXT_CLOSE}가 거짓이면 {@code NEXT_OPEN}뿐)과 주문 티커 패턴({@code ^[0-9A-Z]{6}$} — 6자리
     * 종목 코드)뿐입니다. 미국 파일은 바이트 그대로입니다({@code StructuredSchemaTest}).
     */
    static final String KR_SCHEMA_RESOURCE = "paper/kr-decision.schema.json";
    /**
     * 한국 Claude 계좌2의 응답 스키마(단계 2a — 명세 2026-11-02-kr-claude2-stage2 §2·§4) — 한국 파일({@value #KR_SCHEMA_RESOURCE})과 다른 점은
     * 주문의 {@code timing} enum({@link PaperBooks#KR_CLAUDE2_TIMINGS} 여덟)과 주문마다 필수인 {@code executionNote}(200자 이내)뿐입니다(미국 계좌2
     * 파일과 같은 두 곳). 한국 파일은 바이트 그대로입니다.
     */
    static final String KR_CLAUDE2_SCHEMA_RESOURCE = "paper/kr-claude2-decision.schema.json";
    /**
     * 미국 Claude 계좌2의 응답 스키마(계좌2 명세 §9-2 — 단계 1) — 미국 파일과 같은 {@code schemaVersion} 2이고 다른 점은 주문의 {@code timing} enum
     * ({@link PaperBooks#CLAUDE2_TIMINGS} 여덟)과 주문마다 필수인 {@code executionNote}(200자 이내)뿐입니다. 장중 확인({@code checkpoint})은 단계 2.
     */
    static final String CLAUDE2_SCHEMA_RESOURCE = "paper/claude2-decision.schema.json";
    /**
     * 장중 확인을 켠 계좌2 아침 결정의 응답 스키마(계좌2 명세 §9-5, 단계 2 — {@link ClaudeBookProfile#US_CLAUDE2_C2}) — 단계 1 파일
     * ({@value #CLAUDE2_SCHEMA_RESOURCE})에 선택 칸 {@code checkpoint} 하나만 더한 파일입니다. 단계 1 파일은 바이트 그대로 두어
     * {@code claude2.checkpoints}를 끄면 보내는 스키마가 단계 1과 같습니다(§16-3).
     */
    static final String CLAUDE2_C2_SCHEMA_RESOURCE = "paper/claude2-decision-c2.schema.json";
    /**
     * 미국 자유 시점 판의 응답 스키마(ADR 0027 결정 2 — {@link ClaudeBookProfile#US_CLAUDE_FT}·{@link ClaudeBookProfile#US_CLAUDE2_FT}) — 계좌2 단계 1
     * 파일({@value #CLAUDE2_SCHEMA_RESOURCE})에서 두 곳만 다릅니다: 주문의 {@code timing} enum({@link FreeTiming#DECISION_TIMINGS} 셋)과 선택 칸
     * {@code atLocal}(뉴욕 시각 'HH:MM' — {@code AT_MINUTE} 주문의 시각, 그 밖의 시점은 null). 'AT_MINUTE면 atLocal 필수'는 스키마가 아니라 검증
     * (형식 오류 거절 행)이 막습니다 — 스키마 검사기는 조건부 필수를 받지 않습니다. 끈 판의 파일들은 바이트 그대로입니다.
     */
    static final String US_FT_SCHEMA_RESOURCE = "paper/us-decision-ft.schema.json";
    /**
     * 한국 자유 시점 판의 응답 스키마({@link ClaudeBookProfile#KR_CLAUDE_FT}·{@link ClaudeBookProfile#KR_CLAUDE2_FT}) — 한국 계좌2 파일
     * ({@value #KR_CLAUDE2_SCHEMA_RESOURCE})에서 주문의 {@code timing} enum({@link FreeTiming#DECISION_TIMINGS} 셋)·선택 칸 {@code atLocal}(한국 시간
     * 'HH:MM')이 다르고 기존 장중 확인 요청 칸({@code checkpoint})이 없습니다. 끈 판의 파일들은 바이트 그대로입니다.
     */
    static final String KR_FT_SCHEMA_RESOURCE = "paper/kr-decision-ft.schema.json";
    /** 목표 노출과 주문 반영 뒤 예상 노출의 차이가 이보다 크면 exposureMismatch(설계 §5-3). */
    static final double MISMATCH_PCT = 15;
    /** 종목 저장본이 이보다 오래되면 그날 재량 주문 전부 STALE_INPUT(설계 §5-4). */
    static final Duration STALE_INPUT_AFTER = Duration.ofHours(24);
    /**
     * 결정·프레임 제안 응답의 출력 한도(토큰, 사고 포함 — QA-1057, 명세 C2의 실험 조건). Sonnet 5.6은 effort high의 첫 두 결정에서 10,491·12,789토큰을
     * 써(Sonnet 5.5는 가장 긴 결정이 5,213토큰) 그전 한도 16,000에 가까웠고, 한도에서 잘린 응답은 다시 부르지 않는 {@code FORMAT_ERROR}라 그날
     * 판단이 통째로 빠집니다. 이 크기는 스트리밍으로만 보냅니다({@link AiService#structuredStreaming}). 아래 대기 한도와 한 벌입니다 — 이 값을 더
     * 올리면 대기 한도도 함께 올려야 합니다.
     */
    static final long DECISION_MAX_TOKENS = 32_000L;
    /** 호출 하나의 대기 한도 기본값(초). 출력 {@link #DECISION_MAX_TOKENS}토큰이 다 차도 초당 약 107토큰이면 끝남(운영 결정은 초당 117~154토큰). */
    static final int DEFAULT_TIMEOUT_SECONDS = 300;
    /** 결정 기록의 오류 문구에 싣는 스키마 위반 수(전부는 응답의 failure.violations에). */
    static final int VIOLATIONS_IN_ERROR = 5;
    static final int ERROR_CHARS = 1_000;
    /** 미리보기 응답의 안내 — 무엇을 남겼고 무엇을 바꾸지 않았나({@link #preview}). */
    static final String PREVIEW_NOTE = "미리보기 — 장부·결정·주문 기록은 바꾸지 않았습니다. 남긴 것: 사용량, 출발일 기관 선정·제안 종목의 "
            + "출발일 종가(없을 때만 — 시작이 같은 값을 씀). 시작하면 Claude를 다시 부릅니다.";
    /** 미리보기·시작이 겹쳤을 때 다시 누를 때까지의 안내 시간. */
    static final Duration BUSY_RETRY = Duration.ofSeconds(30);
    /** Claude를 부르는 사이에 일시정지된 결정의 통과 주문 사유(클래스 설명) — 대기로 두지 않고 이 사유로 취소해 남깁니다. */
    static final String PAUSED_DURING_CALL = "결정 중 일시정지 — 집행 안 함";

    /**
     * Claude 책이 읽는 설정(설계 §4-4). 키가 없거나 목록·범위 밖이면 그 키만 기본값으로 읽고 {@link #fallbacks}에 남깁니다
     * ({@link PaperSettings}와 같은 방식 — 손으로 고친 행이 있어도 결정이 멈추지 않게. 쓰기 API는 {@link PaperSettingsService#update}가
     * 같은 목록으로 막습니다).
     *
     * @param model            모델 ID({@link #MODELS})
     * @param effort           low · medium · high · xhigh · max
     * @param dailyCallCap     하루(KST) 호출 상한(0~{@value #MAX_DAILY_CALL_CAP}, 0이면 부르지 않음)
     * @param scheduledReserve 정기 작업 몫 예약(설정 {@code apiScheduledReserve}, 0~{@value #MAX_DAILY_CALL_CAP}, 기본
     *                         {@value PaperSettingsService#DEFAULT_API_SCHEDULED_RESERVE} — 2단계 명세 §4-10·K18): 수동 호출은 그날 호출이
     *                         상한 − 예약 미만일 때만, 정기 작업은 상한까지({@link #callLimit}). 없거나 범위 밖이면 기본값으로 읽되
     *                         {@link #fallbacks}에는 넣지 않습니다 — 결정 응답의 {@code settings.fallbacks}가 이 키가 생기기 전의 행(서버의 지금
     *                         행)에서도 예전 그대로이게(설정 화면은 행에 없는 키를 따로 보임)
     */
    record ClaudeSettings(String model, String effort, int dailyCallCap, int scheduledReserve, List<String> fallbacks) {

        ClaudeSettings {
            fallbacks = List.copyOf(fallbacks);
        }

        /**
         * 이 호출이 잡을 수 있는 그날 호출 수의 문턱(그날 호출이 이 값 미만일 때만 잡음) — 정기 작업(정기 결정·재시도·한국 출발·정기 복기)은
         * 상한까지, 수동 호출(미리보기·시작·수동 결정·프레임 제안·수동 복기)은 상한 − 예약(0 아래면 0 — 늘 막힘). 같은 SQL의 문턱만 다릅니다
         * (2단계 명세 §4-10 — 밤에 미리보기를 많이 눌러도 실험군 정기 결정·복기가 상한에 막히지 않게).
         */
        int callLimit(boolean scheduled) {
            return scheduled ? dailyCallCap : Math.max(0, dailyCallCap - scheduledReserve);
        }

        static ClaudeSettings from(JsonNode body) {
            List<String> fallbacks = new ArrayList<>();
            String model = Json.asText(body, "model");
            if (model == null || !MODELS.contains(model.strip())) {
                fallbacks.add("model");
                model = DEFAULT_MODEL;
            }
            String effort = Json.asText(body, "effort");
            String normalized = effort == null ? null : effort.strip().toLowerCase(Locale.ROOT);
            if (normalized == null || !EFFORTS.contains(normalized)) {
                fallbacks.add("effort");
                normalized = DEFAULT_EFFORT;
            }
            Double cap = Json.asDouble(body, "apiDailyCallCap");
            int dailyCap = DEFAULT_DAILY_CALL_CAP;
            if (cap != null && Double.isFinite(cap) && cap >= 0 && cap <= MAX_DAILY_CALL_CAP && cap == Math.rint(cap)) {
                dailyCap = cap.intValue();
            } else {
                fallbacks.add("apiDailyCallCap");
            }
            Double reserve = Json.asDouble(body, "apiScheduledReserve");
            int scheduledReserve = reserve != null && Double.isFinite(reserve) && reserve >= 0
                    && reserve <= MAX_DAILY_CALL_CAP && reserve == Math.rint(reserve) ? reserve.intValue()
                    : PaperSettingsService.DEFAULT_API_SCHEDULED_RESERVE;
            return new ClaudeSettings(model.strip(), normalized, dailyCap, scheduledReserve, fallbacks);
        }

        /** effort만 바꾼 설정 — 모델·상한·예약·{@link #fallbacks}는 그대로. */
        ClaudeSettings withEffort(String other) {
            return new ClaudeSettings(model, other, dailyCallCap, scheduledReserve, fallbacks);
        }

        /**
         * 장중 판단 호출의 설정(ADR 0031 결정 6 — 사용자 결정 2026-11-06 '결정·복기는 high, 장중 판단만 medium') — {@link #from}에 effort만
         * {@value IntradayPolicy#EFFORT}(받는 값일 때)로 바꿉니다. 키가 없거나 목록 밖이면 결정과 같은 {@code effort}입니다. {@link #fallbacks}는
         * {@link #from} 그대로라(새 키는 넣지 않음) 결정 응답의 {@code settings.fallbacks}가 이 키가 생기기 전과 같습니다. 결정·재시도·주간 복기·프레임
         * 제안은 이 함수를 쓰지 않습니다.
         */
        static ClaudeSettings intraday(JsonNode body) {
            ClaudeSettings base = from(body);
            return base.withEffort(IntradayPolicy.effort(body, base.effort()));
        }
    }

    /** "시작" 결과 — 초기 결정과 그 사후 체결. */
    public record StartResult(Decision decision, List<Fill> fills) {
        public StartResult {
            fills = List.copyOf(fills);
        }
    }

    private final PaperStore store;
    private final StoreReader reader;
    private final PaperMarketData marketData;
    private final PaperSelectionService selection;
    private final PaperLedgerService ledger;
    private final PaperAdminService admin;
    private final PaperSettingsService settings;
    private final PaperConfig config;
    private final ObjectMapper mapper;
    private final Clock clock;
    /** 미국 시장 입력을 한 번 읽는 패킷 빌더(입력 동결 — 계좌2 명세 §9-1, {@link #usMarketInputs}). 시험의 가짜 빌더도 그대로. */
    private final PacketBuilder packets;
    /**
     * Claude 계좌 코드 → 그 계좌의 결정 한 번의 호출·검증·기록(2단계 명세 §9 A6에서 떼어 냄 — {@link ClaudeDecisionPipeline}). 열쇠는 시장이
     * 아니라 계좌 프로필의 코드입니다({@link ClaudeBookProfile}, 계좌2 명세 §9-1 — 한 시장에 Claude 계좌가 둘이어도 되게). 운영은 미국 계좌1·
     * 한국 Claude 계좌 둘입니다({@link #marketContexts}).
     */
    private final Map<String, ClaudeDecisionPipeline> pipelines;
    /**
     * 장중 확인을 켠 계좌2 아침 결정의 파이프라인({@link ClaudeBookProfile#US_CLAUDE2_C2} — 계좌2 명세 §5-2, 단계 2). 계좌 코드가 계좌2와 같아
     * {@link #pipelines} 맵 밖에 따로 둡니다(같은 코드 둘이면 기동 실패하는 맵 규칙·운영 문맥 목록 {@link #marketContexts}는 그대로).
     * {@link #decideClaude2}가 그 실행 설정의 {@code claude2.checkpoints}로 이것과 맵의 계좌2 파이프라인 가운데 하나를 고릅니다.
     */
    private final ClaudeDecisionPipeline claude2Checkpoints;
    /**
     * 자유 시점 판의 파이프라인(ADR 0027 결정 2) — 계좌 코드 → 그 계좌의 켠 판({@link #freeContexts}). 계좌 코드가 끈 판과 같아 {@link #pipelines}
     * 맵 밖에 따로 둡니다({@link #claude2Checkpoints}와 같은 까닭). 결정마다 그 실행 설정의 스위치({@link FreeTimingSettings})로 이것과 끈 판 가운데
     * 하나를 고릅니다({@link #variant}) — 스위치가 꺼진 계좌는 이 맵을 쓰지 않아 끈 판과 바이트까지 같습니다.
     */
    private final Map<String, ClaudeDecisionPipeline> freeTiming;
    /** 미리보기·시작이 겹치지 않게(두 번 눌러 두 번 과금되지 않게). 정기 결정은 결정 작업의 잠금이 줄을 세웁니다. */
    private final ReentrantLock initialCall = new ReentrantLock();
    /** 자유 시점 판 결정의 장중 판단 예약을 계획 행으로 옮기는 곳({@link IntradayPlanner} — ADR 0027 결정 3). */
    private final IntradayPlanner intraday;
    /** 한국 패킷 빌더(한국 장중 판단의 사건 뉴스 — 운영 문맥만, 시험용 문맥은 null). */
    private final KrPacketBuilder krPackets;

    /** 생성자가 받는 결정 문맥 목록(시험 생성자와 시그니처가 겹치지 않게 감쌈) — 운영 문맥과 자유 시점 판 문맥({@link #freeContexts}). */
    private record Contexts(List<MarketContext> all, List<MarketContext> free, KrPacketBuilder krPackets) {
    }

    @Autowired
    public ClaudeBookService(PaperStore store, StoreReader reader, PaperMarketData marketData,
                             PaperSelectionService selection, PaperLedgerService ledger, PaperAdminService admin,
                             PacketBuilder packets, FrameworkService framework, PaperApiCalls calls, AiService ai,
                             PaperSettingsService settings, PaperConfig config, ObjectMapper mapper,
                             StoreRepository repository, RegimeLogStore regimeLog, NoteService notes, InfoStore info,
                             @Value("${dashboard.paper.claude-timeout-seconds:300}") int timeoutSeconds) {
        this(store, reader, marketData, selection, ledger, admin, packets, framework, calls, ai, settings, config,
                mapper, timeoutSeconds, Clock.systemUTC(), krPackets(store, reader, repository, regimeLog, marketData,
                        notes, ledger, config, mapper, Clock.systemUTC()).withInfo(info));
    }

    /** 테스트용 — 시계를 움직입니다(사용량의 KST 날짜·출발일 마감 검사·저장본 신선도). 결정 문맥은 미국 둘(계좌1·계좌2)입니다. */
    ClaudeBookService(PaperStore store, StoreReader reader, PaperMarketData marketData, PaperSelectionService selection,
                      PaperLedgerService ledger, PaperAdminService admin, PacketBuilder packets,
                      FrameworkService framework, PaperApiCalls calls, AiService ai, PaperSettingsService settings,
                      PaperConfig config, ObjectMapper mapper, int timeoutSeconds, Clock clock) {
        this(store, reader, marketData, selection, ledger, admin, packets, framework, calls, ai, settings, config,
                mapper, timeoutSeconds, clock, List.of());
    }

    /**
     * 테스트용 — 시계를 움직이고 운영 결정 문맥(미국 둘 + 한국 — 그 한국 패킷 빌더, {@link #marketContexts})으로 만듭니다. 한국 결정·출발 시험이
     * 실제 한국 경로(패킷·스키마·시스템 프롬프트·검증기)를 씁니다.
     */
    ClaudeBookService(PaperStore store, StoreReader reader, PaperMarketData marketData, PaperSelectionService selection,
                      PaperLedgerService ledger, PaperAdminService admin, PacketBuilder packets,
                      FrameworkService framework, PaperApiCalls calls, AiService ai, PaperSettingsService settings,
                      PaperConfig config, ObjectMapper mapper, int timeoutSeconds, Clock clock,
                      KrPacketBuilder krPackets) {
        this(store, reader, marketData, selection, ledger, admin, packets, framework, calls, ai, settings, config, mapper,
                timeoutSeconds, clock, new Contexts(marketContexts(packets, Objects.requireNonNull(krPackets, "krPackets")),
                        freeContexts(packets, krPackets), krPackets));
    }

    /**
     * 테스트용 — 시계와 함께 미국 밖 시장의 결정 문맥을 더합니다(시장 격리 시험이 시험용 한국 시장을 넣음). 미국 문맥 둘(계좌1·계좌2)은 늘
     * 있고({@link #marketContexts}), 한국 운영 문맥은 없으며, 같은 계좌 코드를 두 번 넣으면 거절합니다.
     */
    ClaudeBookService(PaperStore store, StoreReader reader, PaperMarketData marketData, PaperSelectionService selection,
                      PaperLedgerService ledger, PaperAdminService admin, PacketBuilder packets,
                      FrameworkService framework, PaperApiCalls calls, AiService ai, PaperSettingsService settings,
                      PaperConfig config, ObjectMapper mapper, int timeoutSeconds, Clock clock,
                      List<MarketContext> otherMarkets) {
        this(store, reader, marketData, selection, ledger, admin, packets, framework, calls, ai, settings, config, mapper,
                timeoutSeconds, clock, new Contexts(concat(marketContexts(packets, null), otherMarkets),
                        freeContexts(packets, null), null));
    }

    private ClaudeBookService(PaperStore store, StoreReader reader, PaperMarketData marketData,
                              PaperSelectionService selection, PaperLedgerService ledger, PaperAdminService admin,
                              PacketBuilder packets, FrameworkService framework, PaperApiCalls calls, AiService ai,
                              PaperSettingsService settings, PaperConfig config, ObjectMapper mapper, int timeoutSeconds,
                              Clock clock, Contexts contexts) {
        this.store = store;
        this.framework = framework;
        this.packets = packets;
        this.reader = reader;
        this.marketData = marketData;
        this.selection = selection;
        this.ledger = ledger;
        this.admin = admin;
        this.settings = settings;
        this.config = config;
        this.mapper = mapper;
        this.clock = clock;
        this.intraday = new IntradayPlanner(store);
        this.krPackets = contexts.krPackets();
        Map<String, ClaudeDecisionPipeline> byBook = new LinkedHashMap<>();
        for (MarketContext context : contexts.all()) {
            // 스키마 파일이 깨졌으면 기동하지 않습니다(파이프라인이 만들 때 읽음) — 첫 결정 날 아침에야 알게 되지 않게.
            ClaudeDecisionPipeline pipeline = new ClaudeDecisionPipeline(context, store, framework, calls, ai, mapper,
                    clock, Math.max(1, timeoutSeconds));
            if (byBook.putIfAbsent(context.profile().code(), pipeline) != null) {
                throw new IllegalArgumentException("같은 계좌의 결정 문맥이 둘입니다: " + context.profile().code());
            }
        }
        this.pipelines = Map.copyOf(byBook);
        this.claude2Checkpoints = new ClaudeDecisionPipeline(checkpointContext(packets), store, framework, calls, ai, mapper,
                clock, Math.max(1, timeoutSeconds));
        Map<String, ClaudeDecisionPipeline> free = new LinkedHashMap<>();
        for (MarketContext context : contexts.free()) {
            // 켠 판 스키마 파일도 기동 때 읽습니다 — 스위치를 켠 날 아침에야 깨진 파일을 알게 되지 않게.
            free.put(context.profile().code(), new ClaudeDecisionPipeline(context, store, framework, calls, ai, mapper, clock,
                    Math.max(1, timeoutSeconds)));
        }
        this.freeTiming = Map.copyOf(free);
    }

    /**
     * 그 실행 설정에서 그 계좌가 자유 시점 판이면 켠 판의 파이프라인, 아니면 {@code base} 그대로(ADR 0027 결정 2 — 판은 결정 때 정해지고, 그 세션의
     * 장중 판단은 결정이 쓴 판을 따름). 켠 판이 없는 계좌(시험용 시장)는 늘 {@code base}입니다.
     */
    private ClaudeDecisionPipeline variant(ClaudeDecisionPipeline base, SettingsRow row) {
        ClaudeDecisionPipeline free = freeTiming.get(base.book());
        return free != null && row != null && FreeTimingSettings.from(row.body()).on(base.book()) ? free : base;
    }

    /**
     * 한국 장중 판단 패킷의 사건 뉴스(판단 이어받기 — ADR 0038, {@link KrPacketBuilder#intradayEvents}). 한국 패킷 빌더가 없는 문맥(시험용 시장)이면
     * null.
     */
    Map<String, Object> krIntradayEvents(JsonNode body, Instant from, Instant to, Map<String, List<String>> names) {
        return krPackets == null ? null : krPackets.intradayEvents(body, from, to, names);
    }

    /** 그 계좌의 자유 시점 판 파이프라인(없으면 null) — 시험과 장중 판단 작업이 씁니다. */
    ClaudeDecisionPipeline freeTimingPipeline(String book) {
        return freeTiming.get(book);
    }

    /**
     * 그 계좌의 자유 시점 판 파이프라인을 그 실행에 묶은 것(없으면 null) — 한국 장중 판단 작업({@link PaperKrIntradayJob})이 확인 호출·응답 검증·결정
     * 행에 씁니다(달력·설정이 그 실행의 한 벌).
     */
    ClaudeDecisionPipeline freeTimingPipeline(String book, MarketRun run) {
        ClaudeDecisionPipeline pipeline = freeTiming.get(book);
        return pipeline == null ? null : pipeline.bind(run);
    }

    /** 장중 확인을 켠 계좌2 파이프라인({@link #claude2Checkpoints}) — 장중 확인 작업({@link PaperCheckpointJob})이 확인 호출에 씁니다. */
    ClaudeDecisionPipeline claude2CheckpointPipeline() {
        return claude2Checkpoints;
    }

    /**
     * 한국 Claude 계좌2의 결정 파이프라인을 그 실행에 묶은 것 — 장중 확인 작업({@link PaperKrCheckpointJob}, 단계 2b)이 확인 호출({@code attemptCheckpoint})·
     * 응답 검증({@code checkpointReplies})·결정 행에 씁니다. 한국 계좌2 문맥이 없으면(시험 서비스) 오류.
     */
    ClaudeDecisionPipeline krClaude2Pipeline(MarketRun run) {
        return pipeline(KrPaperMarket.INSTANCE, PaperBooks.KR_CLAUDE2).bind(run);
    }

    private static List<MarketContext> concat(List<MarketContext> first, List<MarketContext> second) {
        List<MarketContext> out = new ArrayList<>(first);
        out.addAll(second);
        return out;
    }

    /**
     * 운영 결정 문맥 — Claude 계좌마다 하나: 미국 계좌1({@link ClaudeBookProfile#US_CLAUDE} — 미국 묶음·{@link PacketBuilder#build}·
     * {@value #SCHEMA_RESOURCE}), 미국 계좌2({@link ClaudeBookProfile#US_CLAUDE2} — 같은 미국 묶음·{@link PacketBuilder#assemble}·
     * {@value #CLAUDE2_SCHEMA_RESOURCE}, 계좌2 명세 §9)와 한국 Claude 계좌({@link ClaudeBookProfile#KR_CLAUDE} — 한국 묶음·{@link KrPacketBuilder#build} —
     * 그 실행의 관측치·읽은 순간을 받음·{@value #KR_SCHEMA_RESOURCE}, 2단계 명세 §4-7·E2b). 미국 둘은 그 실행에서 한 번 읽은 시장 입력으로도 조립합니다
     * (입력 동결 — {@link MarketContext#shared}). 한국 패킷 빌더가 null이면 미국 둘(시험). 서비스가 이 목록으로 파이프라인을 만들고, 시험이 문맥마다
     * 응답 스키마의 체결 시점 enum·계좌 프로필의 체결 시점·검증기 순위·고정 문단이 맞물리는지 봅니다(명세 K38·계좌2 명세 §9-6 —
     * {@code DecisionTimingsLockTest}).
     */
    static List<MarketContext> marketContexts(PacketBuilder packets, KrPacketBuilder krPackets) {
        List<MarketContext> out = new ArrayList<>();
        out.add(new MarketContext(ClaudeBookProfile.US_CLAUDE, packets::build, null,
                (inputs, kind, version) -> packets.assemble(inputs, ClaudeBookProfile.US_CLAUDE, kind, version)));
        // 미국 Claude 계좌2(계좌2 명세 §9 — 같은 미국 시장 입력으로 그 계좌의 패킷을 조립, 따로 부르면 그때 읽은 시장 입력으로).
        out.add(new MarketContext(ClaudeBookProfile.US_CLAUDE2,
                (asOf, kind, initial, version, row) -> packets.assemble(packets.read(asOf, initial, row),
                        ClaudeBookProfile.US_CLAUDE2, kind, version),
                null, (inputs, kind, version) -> packets.assemble(inputs, ClaudeBookProfile.US_CLAUDE2, kind, version)));
        if (krPackets != null) {
            out.add(new MarketContext(ClaudeBookProfile.KR_CLAUDE, null, krPackets::build));
            // 한국 Claude 계좌2(사용자 결정 2026-11-02) — 같은 한국 자료, 패킷의 계좌 몫만 계좌2의 것.
            out.add(new MarketContext(ClaudeBookProfile.KR_CLAUDE2, null,
                    (run, asOf, kind, initial, version, quotes, readAt) -> krPackets.forBook(PaperBooks.KR_CLAUDE2)
                            .build(run, asOf, kind, initial, version, quotes, readAt)));
        }
        return List.copyOf(out);
    }

    /**
     * 자유 시점 판의 결정 문맥(ADR 0027 결정 2) — 미국 계좌1({@link ClaudeBookProfile#US_CLAUDE_FT})·계좌2({@link ClaudeBookProfile#US_CLAUDE2_FT})와
     * 한국 계좌1({@link ClaudeBookProfile#KR_CLAUDE_FT})·계좌2({@link ClaudeBookProfile#KR_CLAUDE2_FT}). 끈 판 문맥({@link #marketContexts})과 같은
     * 패킷 조립(미국은 같은 시장 입력 — 입력 동결 그대로)에 프로필만 켠 판입니다. 한국 패킷 빌더가 null이면 미국 둘(시험). 운영 문맥 목록에는 넣지
     * 않습니다(계좌 코드가 끈 판과 같음 — {@link #freeTiming}).
     */
    static List<MarketContext> freeContexts(PacketBuilder packets, KrPacketBuilder krPackets) {
        List<MarketContext> out = new ArrayList<>();
        for (ClaudeBookProfile profile : List.of(ClaudeBookProfile.US_CLAUDE_FT, ClaudeBookProfile.US_CLAUDE2_FT)) {
            out.add(new MarketContext(profile,
                    (asOf, kind, initial, version, row) -> packets.assemble(packets.read(asOf, initial, row), profile, kind, version),
                    null, (inputs, kind, version) -> packets.assemble(inputs, profile, kind, version)));
        }
        if (krPackets != null) {
            // 한국 계좌1·계좌2의 켠 판 — 같은 한국 자료, 패킷의 시점 문장만 켠 판(KrPacketBuilder.forFree).
            for (ClaudeBookProfile profile : List.of(ClaudeBookProfile.KR_CLAUDE_FT, ClaudeBookProfile.KR_CLAUDE2_FT)) {
                out.add(new MarketContext(profile, null,
                        (run, asOf, kind, initial, version, quotes, readAt) -> krPackets.forFree(profile.code())
                                .build(run, asOf, kind, initial, version, quotes, readAt)));
            }
        }
        return List.copyOf(out);
    }

    /**
     * 장중 확인을 켠 계좌2 아침 결정의 문맥({@link ClaudeBookProfile#US_CLAUDE2_C2} — 계좌2 명세 §5-2·§9-5) — 계좌2 문맥({@link #marketContexts})과
     * 같은 패킷 조립에 프로필만 c2 판입니다(응답 스키마 {@value #CLAUDE2_C2_SCHEMA_RESOURCE}·고정 문단 c2-2·패킷 {@code executionMenuVersion} 2).
     * 운영 문맥 목록에는 넣지 않습니다(계좌 코드가 계좌2와 같음 — {@link #claude2Checkpoints}).
     */
    static MarketContext checkpointContext(PacketBuilder packets) {
        return new MarketContext(ClaudeBookProfile.US_CLAUDE2_C2,
                (asOf, kind, initial, version, row) -> packets.assemble(packets.read(asOf, initial, row),
                        ClaudeBookProfile.US_CLAUDE2_C2, kind, version),
                null, (inputs, kind, version) -> packets.assemble(inputs, ClaudeBookProfile.US_CLAUDE2_C2, kind, version));
    }

    /**
     * 운영 한국 패킷 빌더(2단계 명세 §4-7 'E1a 구현에서 정한 것') — 수급·U·DART는 규칙 계좌와 같은 읽기({@link KrRuleBookService#read} — 읽기만,
     * 그 서비스는 상태가 없음)이고 저장본은 {@link StoreReader#quietly}로만 읽습니다.
     */
    static KrPacketBuilder krPackets(PaperStore store, StoreReader reader, StoreRepository repository,
                                     RegimeLogStore regimeLog, PaperMarketData marketData, NoteService notes,
                                     PaperLedgerService ledger, PaperConfig config, ObjectMapper mapper, Clock clock) {
        return new KrPacketBuilder(store, reader, repository, regimeLog, marketData, notes,
                new KrRuleBookService(store, reader, marketData, ledger, mapper, clock), config, mapper);
    }

    /** 같은 거래일·같은 종류에 한 번 더 낼 결정인가 — API 오류이고 아직 재시도하지 않음(명세 C7). */
    static boolean retryable(Decision d) {
        return d != null && STATUS_API_ERROR.equals(d.status()) && d.retryCount() == 0;
    }

    // ------------------------------------------------------------------ 하루 결정
    /** {@link #decide(LocalDate, String, boolean)} — 확정 종가 표시 true. */
    public Decision decide(LocalDate asOf, String kind) {
        return decide(asOf, kind, true);
    }

    /** 미국 Claude 책의 그 거래일 결정 — {@link #decide(PaperMarket, LocalDate, String, boolean)}의 미국 판. */
    public Decision decide(LocalDate asOf, String kind, boolean pricesFinal) {
        return decide(US, asOf, kind, pricesFinal);
    }

    /**
     * 그 시장 Claude 책의 그 거래일 결정(클래스 설명). 이미 있으면 그대로 돌려주고, 그 결정이 아직 재시도하지 않은 API 오류면 한 번 더 냅니다.
     * 일시정지 책은 Claude를 부르지 않고 정기 결정이면 {@code SKIPPED}, 수동 결정이면 행 없이 400(재개한 뒤 같은 거래일에 다시 누를 수
     * 있게)입니다. 일일 호출 상한에 닿았으면 {@code SKIPPED}(재시도 차례였으면 그 재시도를 쓴 것으로 남김 — 같은 날 10분마다 다시
     * 오지 않게)입니다. 호출하는 사이에 일시정지되면 응답을 {@code SKIPPED}로 남기고 주문을 집행하지 않습니다(클래스 설명).
     *
     * @param kind        SCHEDULED(정기) · MANUAL(수동). 초기 결정은 {@link #start}
     * @param pricesFinal 결정에 쓴 관측치가 그 거래일 확정 종가였나({@code prices_final})
     * @throws InvalidRequestException Claude 책이 없음(초기화 전)·시작 전·일시정지 중 수동 결정·호출하는 사이 초기화(뒤 재시작)
     * @throws IllegalArgumentException 결정 문맥이 없는 시장, 그 실행의 재료가 있어야 하는 시장(한국 — {@link #decide(PaperMarket, LocalDate,
     *                                  String, boolean, ClaudeDecisionPipeline.Observed)})
     */
    Decision decide(PaperMarket market, LocalDate asOf, String kind, boolean pricesFinal) {
        return decide(market, asOf, kind, pricesFinal, null);
    }

    /**
     * {@link #decide(PaperMarket, LocalDate, String, boolean)}에 그 실행의 재료를 더한 것 — 한국(2단계 명세 §4-7·§4-9, E2b): 결정 작업이 연 실행
     * ({@code market} — 그 실행의 달력·설정 판), 결정 게이트가 본 관측치와 읽은 순간({@code observed})으로 한국 패킷({@link KrPacketBuilder})을 만들어
     * 보내고, 같은 관측치로 검증합니다({@link KrClaudeValidation} — 정수 주 기준 가격이 패킷 {@code 8_prices}와 같은 값). 결정 행 응답에 그 실행의
     * 자료 게이트 판정({@code gates})을 남깁니다. 미국은 {@code observed} 없이(null — 패킷·검증이 저장본을 그때 읽음).
     *
     * @throws IllegalArgumentException 결정 문맥이 없는 시장, 재료가 있어야 하는 시장인데 없음
     */
    Decision decide(PaperMarket market, LocalDate asOf, String kind, boolean pricesFinal,
                    ClaudeDecisionPipeline.Observed observed) {
        return decide(market, asOf, kind, pricesFinal, observed, null);
    }

    /**
     * 미국 계좌1의 결정을 그 실행에서 한 번 읽은 미국 시장 입력으로(입력 동결 — 계좌2 명세 §5-1·§9-1: 결정 작업이 같은 실행에서 계좌2도 낼 때 두 계좌가
     * 같은 입력으로 조립). 규칙은 {@link #decide(PaperMarket, LocalDate, String, boolean)}와 같고 패킷만 {@code inputs}로 조립합니다 — 같은 저장
     * 상태면 그 패킷은 {@link PacketBuilder#build}와 같은 글자입니다(고정본 시험).
     *
     * @param inputs 그 실행의 미국 시장 입력({@link #usMarketInputs})
     */
    Decision decideWith(PaperMarket market, LocalDate asOf, String kind, boolean pricesFinal,
                        PacketBuilder.MarketInputs inputs) {
        return decide(market, asOf, kind, pricesFinal, null, Objects.requireNonNull(inputs, "inputs"));
    }

    /**
     * 그 시장의 다른 Claude 계좌(계좌 코드 {@code book} — 한국 Claude 계좌2, 사용자 결정 2026-11-02)의 결정. 규칙은
     * {@link #decide(PaperMarket, LocalDate, String, boolean, ClaudeDecisionPipeline.Observed)}와 같고 파이프라인(패킷의 계좌 몫·시스템 프롬프트의
     * 성향 절·검증의 계좌 몫)만 그 계좌의 것입니다.
     *
     * @throws IllegalArgumentException 그 시장에 그 계좌의 결정 문맥이 없음
     */
    Decision decideBook(PaperMarket market, String book, LocalDate asOf, String kind, boolean pricesFinal,
                        ClaudeDecisionPipeline.Observed observed) {
        return decide(pipeline(market, book), market, asOf, kind, pricesFinal, observed, null);
    }

    /**
     * 미국 Claude 계좌1의 장중 확인 결정(사용자 결정 2026-11-02 — {@link PaperClaude1CheckpointJob}): 기준 거래일 {@code asOf}(그 아침 결정과 같은 d)의
     * 종류 {@code CHECKPOINT} 결정 — 정기 결정과 같은 패킷(장중 확인 지시 한 줄 — 종목의 장중 가격은 장부에 반영된 보유 가격뿐, 2_macroCards는 지금
     * 수집본이라 장중 값일 수 있음, 8_prices·1b·8b·11b는 기준일 d 아침 결정과 같은 시점까지, QA-197·QA-203)·검증·기록이고, 호출 문턱은 정기
     * 작업(하루 상한까지). (계좌, d, CHECKPOINT)마다 한 건이라 세션당 한 번입니다.
     */
    Decision decideCheckpoint(PaperMarket market, LocalDate asOf) {
        boolean[] called = {false};
        try {
            return decide(pipeline(market), market, asOf, RuleBookService.CHECKPOINT, false, null, null,
                    () -> called[0] = true);
        } catch (RuntimeException e) {
            if (called[0]) {
                throw new CalledNotRecorded(e);   // 부른 뒤 — 작업이 그 세션에 다시 부르지 않게(QA-191)
            }
            throw e;
        }
    }

    /**
     * Claude를 부른 뒤(응답·오류를 받음) 결정 행을 남기지 못하고 끝난 장중 확인({@link #decideCheckpoint}) — 과금됐을 수 있는 호출이라 부르는
     * 작업({@link PaperClaude1CheckpointJob})이 그 세션에 다시 부르지 않게 구분합니다(QA-191, 계좌2 작업의 '부름' 기억과 같은 뜻). 원래 예외가 원인입니다.
     */
    static final class CalledNotRecorded extends RuntimeException {

        CalledNotRecorded(RuntimeException cause) {
            super("Claude를 부른 뒤 결정을 기록하지 못함(과금된 응답 — 다시 부르지 않음): " + cause, cause);
        }
    }

    private Decision decide(PaperMarket market, LocalDate asOf, String kind, boolean pricesFinal,
                            ClaudeDecisionPipeline.Observed observed, PacketBuilder.MarketInputs inputs) {
        return decide(pipeline(market), market, asOf, kind, pricesFinal, observed, inputs);
    }

    private Decision decide(ClaudeDecisionPipeline base, PaperMarket market, LocalDate asOf, String kind,
                            boolean pricesFinal, ClaudeDecisionPipeline.Observed observed,
                            PacketBuilder.MarketInputs inputs) {
        return decide(base, market, asOf, kind, pricesFinal, observed, inputs, null);
    }

    /**
     * @param called Claude를 부른 뒤(호출 한 번을 잡고 응답·오류를 받음) 한 번 부름 — 장중 확인 작업이 '부른 뒤 기록 실패'를 가리는 데 씀. null이면 없음
     */
    private Decision decide(ClaudeDecisionPipeline base, PaperMarket market, LocalDate asOf, String kind,
                            boolean pricesFinal, ClaudeDecisionPipeline.Observed observed,
                            PacketBuilder.MarketInputs inputs, Runnable called) {
        if (base.needsObservation() && observed == null) {
            throw new IllegalArgumentException(market.code() + " Claude 결정은 그 실행의 관측치·읽은 순간이 필요합니다(결정 작업이 넘김)");
        }
        if (asOf == null) {
            throw new IllegalArgumentException("기준 거래일이 없습니다");
        }
        if (!List.of(RuleBookService.SCHEDULED, RuleBookService.MANUAL, RuleBookService.CHECKPOINT).contains(kind)) {
            throw new IllegalArgumentException("Claude 계좌 결정 종류는 SCHEDULED · MANUAL · CHECKPOINT입니다(초기 결정은 start): " + kind);
        }
        requireReady();
        // 그 실행의 시장 문맥(결정 작업이 연 실행 — 시장 묶음을 받으면 고정 달력과 지금 설정 행으로 엶): 파이프라인의 달력·설정 판이
        // 이 실행 하나입니다(클래스 설명).
        MarketRun run = MarketRun.of(market, store);
        // 자유 시점 판(ADR 0027 결정 2) — 그 실행 설정의 스위치가 켜진 계좌는 켠 판 파이프라인으로. 계좌1의 기존 장중 확인(종류 CHECKPOINT — 끈 판의
        // 전체 결정)은 늘 끈 판입니다(두 스위치를 함께 켜는 저장은 거절되지만, 손으로 고친 행에서도 켠 판 주문을 끈 판 결정이 대신하지 않게).
        ClaudeDecisionPipeline chosen = RuleBookService.CHECKPOINT.equals(kind) ? base
                : run.settingsRow().map(found -> variant(base, found)).orElse(base);
        ClaudeDecisionPipeline pipeline = chosen.bind(run);
        Decision retrying = null;
        Optional<Decision> existing = store.decisionFor(pipeline.book(), asOf, kind);
        if (existing.isPresent()) {
            if (!retryable(existing.get())) {
                return existing.get();
            }
            retrying = existing.get();
        }
        Book book = claudeBook(pipeline.book());
        if (PaperBooks.NOT_STARTED.equals(book.status())) {
            throw new InvalidRequestException("Claude 계좌는 아직 시작 전입니다 — 개요의 'Claude 계좌 시작'으로 초기 결정을 먼저 "
                    + "내리세요.");
        }
        // 결정 기록의 settings_version = 그 실행이 읽은 판(행이 없을 때만 지금 만듦 — 초기화 전에는 책이 없어 여기까지 오지 않음).
        SettingsRow row = run.settingsRow().orElseGet(this::settingsRow);
        ClaudeSettings claude = ClaudeSettings.from(row.body());
        if (PaperBooks.PAUSED.equals(book.status())) {
            if (RuleBookService.MANUAL.equals(kind)) {
                // 수동 결정은 행을 남기지 않습니다 — SKIPPED를 남기면 같은 거래일에 재개한 뒤 다시 눌러도 그 행이 돌아와 Claude를
                // 부르지 않습니다(MANUAL도 거래일마다 한 건).
                throw new InvalidRequestException("Claude 계좌가 일시정지 중이라 수동 결정을 내지 않았습니다(Claude를 부르지 않음) — "
                        + "보유·체결 탭에서 재개한 뒤 누르세요.");
            }
            if (retrying != null) {
                return retrying;   // 일시정지 중에는 재시도하지 않습니다(재개한 뒤의 결정부터 다시 부름)
            }
            return pipeline.recordSkipped(asOf, kind, row, claude, pricesFinal,
                    "일시정지 중 — Claude를 부르지 않고 주문을 내지 않습니다(재개한 뒤의 결정부터 다시 부릅니다)");
        }
        LocalDate today = Kst.today(clock);
        // 정기 결정(재시도 포함)은 상한까지, 수동 결정은 정기 작업 몫을 남긴 문턱까지(2단계 명세 §4-10 — ClaudeSettings.callLimit).
        boolean scheduled = RuleBookService.SCHEDULED.equals(kind) || RuleBookService.CHECKPOINT.equals(kind);
        if (pipeline.callsLeft(today, claude, scheduled) <= 0) {
            return pipeline.capSkipped(asOf, kind, row, claude, pricesFinal, retrying, today, scheduled);
        }
        Generation before = generation(book);
        Attempt attempt = inputs != null ? pipeline.attempt(inputs, kind, row, claude, today, scheduled)
                : pipeline.attempt(asOf, kind, false, row, claude, today, scheduled, observed);
        if (attempt == null) {
            return pipeline.capSkipped(asOf, kind, row, claude, pricesFinal, retrying, today, scheduled);
        }
        if (called != null) {
            called.run();
        }
        if (!attempt.succeeded()) {
            return pipeline.recordFailure(asOf, kind, row, claude, pricesFinal, attempt, retrying);
        }
        // 여기부터는 과금된 응답이 있습니다 — 검증·저장이 예외로 끝나도 그 응답을 다시 부르지 않는 행으로 남깁니다(클래스 설명).
        try {
            return persist(pipeline, asOf, kind, pricesFinal, row, claude, attempt, retrying, before, observed);
        } catch (InvalidRequestException e) {
            throw e;   // 호출하는 사이 초기화(뒤 재시작) — 이 책의 결정이 아니라 남기지 않습니다(persist)
        } catch (RuntimeException e) {
            pipeline.recordAfterResponse(asOf, kind, row, claude, pricesFinal, attempt, retrying, e);
            throw e;
        }
    }

    /**
     * 결정 기한이 지나 그 시장 규칙상 그 세션을 결정하지 않을 때({@link PaperMarket.AfterDeadline#NO_TRADE} — 한국)의 Claude 계좌 정기 결정 행(사용자
     * 결정 v4, 2단계 명세 §4-9 'E2b 구현에서 정한 것'): Claude를 부르지 않고 장부를 건드리지 않으며, 미국 호출 상한의 {@code SKIPPED} 행처럼 사유를
     * 남깁니다 — 저장된 사실이라 재기동해도 다시 쓰지 않고 그 세션 Claude 일이 끝납니다. 재시도 차례인 API 오류 행이 있으면 그 재시도를 쓴 것으로
     * 남깁니다. 결정 작업이 그 세션 Claude 계좌가 정기 결정을 낼 차례일 때만 부릅니다.
     *
     * @param judged 그 세션 Claude 계좌 몫의 기한 전 마지막 자료 게이트 판정(결정 작업의 작업 기록 — 없으면 기한 뒤 판정), 판정하지 못했으면 null
     * @return 그 세션 정기 결정 행(이미 있으면 — 재시도 차례가 아니면 — 그 행)
     * @throws IllegalArgumentException 결정 문맥이 없는 시장, 기한 뒤에도 결정하는 시장
     * @throws InvalidRequestException  Claude 계좌가 없음·시작 전
     */
    Decision pastDeadline(PaperMarket market, LocalDate asOf, Instant deadline, KrDecisionGates.Judged judged) {
        return pastDeadline(market, market.claudeBook(), asOf, deadline, judged);
    }

    /** {@link #pastDeadline(PaperMarket, LocalDate, Instant, KrDecisionGates.Judged)}를 그 시장의 다른 Claude 계좌(한국 계좌2)로. */
    Decision pastDeadline(PaperMarket market, String code, LocalDate asOf, Instant deadline, KrDecisionGates.Judged judged) {
        ClaudeDecisionPipeline base = pipeline(market, code);
        if (market.afterDeadline() != PaperMarket.AfterDeadline.NO_TRADE) {
            throw new IllegalArgumentException(market.code() + "은 기한 뒤에도 결정하는 시장입니다 — 기한 지남 행을 쓰지 않습니다");
        }
        Objects.requireNonNull(asOf, "asOf");
        Objects.requireNonNull(deadline, "deadline");
        requireReady();
        MarketRun run = MarketRun.of(market, store);
        ClaudeDecisionPipeline pipeline = base.bind(run);
        Decision retrying = null;
        Optional<Decision> existing = store.decisionFor(pipeline.book(), asOf, RuleBookService.SCHEDULED);
        if (existing.isPresent()) {
            if (!retryable(existing.get())) {
                return existing.get();
            }
            retrying = existing.get();
        }
        Book book = claudeBook(pipeline.book());
        if (PaperBooks.NOT_STARTED.equals(book.status())) {
            throw new InvalidRequestException("Claude 계좌는 아직 시작 전입니다 — 기한 지남 행을 쓰지 않습니다");
        }
        SettingsRow row = run.settingsRow().orElseGet(this::settingsRow);
        return pipeline.deadlineSkipped(asOf, RuleBookService.SCHEDULED, row, ClaudeSettings.from(row.body()), retrying,
                deadline, judged);
    }

    /**
     * 받은 응답을 잠금 안에서 그때의 장부로 검증하고 결정·주문을 한 트랜잭션으로 남깁니다. 호출하는 사이의 초기화·재시작은 400,
     * 일시정지는 주문을 집행하지 않는 {@code SKIPPED}(클래스 설명). 검증의 관측치는 그 실행의 재료가 있으면 그것(패킷을 만든 관측치 — 그사이 수집이
     * 돌아도 갈리지 않게), 없으면(미국) 지금 저장본입니다.
     */
    private Decision persist(ClaudeDecisionPipeline pipeline, LocalDate asOf, String kind, boolean pricesFinal,
                             SettingsRow row, ClaudeSettings claude, Attempt attempt, Decision retried,
                             Generation before, ClaudeDecisionPipeline.Observed observed) {
        PaperMarket market = pipeline.market();
        Optional<Quotes> quotes = observed != null ? observed.quotes() : reader.quietly(() -> marketData.quotes(market));
        return ledger.exclusively(() -> {
            Book current = claudeBook(pipeline.book());
            if (PaperBooks.NOT_STARTED.equals(current.status())) {
                // Claude를 부르는 사이에 초기화(리셋)됐습니다 — 현금만 든 시작 전 책에 주문을 남기지 않습니다.
                throw new InvalidRequestException("Claude 계좌가 결정을 준비하는 사이에 초기화돼 시작 전 상태입니다 — 결정을 내지 "
                        + "않았습니다.");
            }
            if (!before.equals(generation(current))) {
                // 초기화한 뒤 다시 시작했습니다(출발일은 설정값이라 같아도 초기 결정이 새 행) — 리셋 전 장부로 만든 결정입니다.
                throw new InvalidRequestException("Claude 계좌가 결정을 준비하는 사이에 초기화된 뒤 다시 시작했습니다 — 초기화 전 "
                        + "장부로 만든 결정이라 내지 않았습니다.");
            }
            Optional<Decision> raced = store.decisionFor(pipeline.book(), asOf, kind);
            if (raced.isPresent() && (retried == null || !retryable(raced.get()))) {
                return raced.get();
            }
            // 호출하는 사이에 일시정지됐으면(일시정지는 장부 잠금만 잡아 호출 중에도 됨) 주문을 집행하지 않습니다 — 응답은 과금됐으니
            // 검증과 함께 남기고, 통과 주문은 취소로 남겨 무엇을 냈을지 보이게 합니다. 앞선 대기 주문은 일시정지가 이미 취소했습니다.
            boolean paused = PaperBooks.PAUSED.equals(current.status());
            LedgerView view = pipeline.ledgerView(false);
            Plan plan = pipeline.plan(asOf, kind, false, attempt, view, row, claude, quotes, observedUniverse(quotes),
                    Map.of());
            String status = paused ? STATUS_SKIPPED : plan.status();
            if (observed != null && observed.gates() != null) {
                plan.response().set("gates", mapper.valueToTree(observed.gates()));
            }
            if (paused) {
                plan.response().put("skipped", "Claude를 부르는 사이에 계좌가 일시정지돼 통과 주문 " + plan.accepted()
                        + "건을 집행하지 않음(취소로 남김) — 재개한 뒤의 결정부터 다시 냅니다");
                plan.response().put("pausedDuringCall", true);
            }
            // 한국 Claude 계좌2의 장중 확인 계획(단계 2b — 명세 2026-11-02 §10): 밤 결정(정기·수동)의 checkpoint → 목표 세션 E의 PLANNED, 없으면 E의
            // PLANNED를 SKIPPED. 미국 계좌2 계획(persistClaude2)과 같은 규칙이고, 일시정지면 쓰지 않습니다.
            CheckpointPlan checkpointPlan = PaperBooks.KR_CLAUDE2.equals(pipeline.book()) && !paused
                    && !RuleBookService.CHECKPOINT.equals(kind)
                    ? checkpointPlan(PaperBooks.KR_CLAUDE2, attempt.parsed(), pipeline.market().calendar().nextTradingDay(asOf),
                            pipeline.market().calendar(), checkpointUniverse(quotes, view))
                    : null;
            if (checkpointPlan != null) {
                plan.response().set("checkpointPlan", checkpointPlan.view(mapper));
                if (checkpointPlan.verdict() != null) {
                    ObjectNode verdict = plan.response().putObject("checkpointVerdict");
                    verdict.put("accepted", checkpointPlan.verdict().accepted());
                    verdict.set("reasons", mapper.valueToTree(checkpointPlan.verdict().reasons()));
                }
            }
            IntradayPlanner.Plan intradayPlan = intradayPlan(pipeline, kind, paused, attempt,
                    pipeline.market().calendar().nextTradingDay(asOf), row, quotes, view, plan.response());
            return store.atomically(() -> {
                if (!paused) {
                    List<Long> superseded = pipeline.supersedePending();
                    if (!superseded.isEmpty()) {
                        plan.response().set("supersededOrders", mapper.valueToTree(superseded));
                    }
                }
                Decision base = pipeline.decisionRow(retried == null ? 0 : retried.id(), asOf, kind, status, row,
                        claude, attempt, plan.target(), plan.response(), null, pricesFinal);
                long id;
                if (retried != null) {
                    if (!store.updateDecisionRetry(base)) {
                        throw new IllegalStateException("재시도하려던 결정이 그사이 바뀌었습니다: " + retried.id());
                    }
                    id = retried.id();
                } else {
                    Optional<Long> inserted = store.insertDecisionIfAbsent(base);
                    if (inserted.isEmpty()) {
                        throw new IllegalStateException("같은 거래일 결정이 그사이 생겼습니다: " + asOf + " " + kind);
                    }
                    id = inserted.get();
                }
                pipeline.insertOrders(id, asOf, plan, paused ? PaperBooks.ORDER_CANCELLED : PaperBooks.ORDER_PENDING);
                pipeline.recordFrame(id, attempt);
                if (checkpointPlan != null) {
                    writeCheckpointPlan(checkpointPlan, id);
                }
                if (intradayPlan != null) {
                    intraday.write(intradayPlan, id);
                }
                Decision saved = store.decision(id).orElseThrow();
                log.info("Claude 책 결정 {} {}{}: {} — 통과 {} · 거절 {}{}{}", asOf, kind, retried == null ? "" : "(재시도)",
                        status, plan.accepted(), plan.verdicts().size() - plan.accepted(),
                        plan.mismatch() ? " · 목표 노출과 주문이 어긋남" : "",
                        paused ? " · 호출 중 일시정지 — 통과 주문을 집행하지 않음" : "");
                return saved;
            });
        });
    }

    // ------------------------------------------------------------------ 미국 Claude 계좌2(계좌2 명세 §4-1·§5-1·§5-4)
    /**
     * 그 실행의 미국 시장 입력을 한 번 읽습니다(입력 동결 — 계좌2 명세 §9-1·§5-1). 결정 작업이 같은 실행에서 계좌1·계좌2를 낼 때 두 계좌가 이 입력으로
     * 패킷을 조립합니다({@link #decideWith}·{@link #decideClaude2}). 설정 행은 그 실행이 읽은 행(없으면 지금 행 — 결정 기록의 {@code settings_version}과
     * 같은 행)입니다.
     */
    PacketBuilder.MarketInputs usMarketInputs(MarketRun run, LocalDate asOf) {
        requireReady();
        SettingsRow row = run.settingsRow().orElseGet(this::settingsRow);
        return packets.read(asOf, false, row);
    }

    /**
     * 계좌2 결정 한 번의 결과({@link #decideClaude2}).
     *
     * @param decision   결정 행 — 쓰지 않았으면 null(출발이 실패·컷오프·소상한으로 끝남 — 출발은 실패하면 아무것도 쓰지 않음, §4-1의 4)
     * @param started    이번에 출발했나(INITIAL 결정이 통과 — 계좌 ACTIVE·{@code started_on} = S·S 순자산 줄)
     * @param failure    쓰지 않고 끝난 출발의 사유(다음 미국 결정 창에 다시), 아니면 null
     * @param calls      이번에 부른 Claude 호출 수(출발의 API 오류 재시도 포함)
     * @param superseded 새 결정이 "다음 결정이 대신함"으로 취소한 앞선 대기 주문 수
     */
    record Claude2Outcome(Decision decision, boolean started, String failure, int calls, int superseded) {

        static Claude2Outcome of(Decision decision) {
            return new Claude2Outcome(decision, false, null, 0, 0);
        }

        static Claude2Outcome failed(String failure, int calls) {
            return new Claude2Outcome(null, false, failure, calls, 0);
        }
    }

    /**
     * 그 결정 주기(기준 거래일 d)의 계좌2 Claude 호출 수 — d의 계좌2 정기(SCHEDULED)·출발(INITIAL)·장중 확인(CHECKPOINT — 단계 2, 재시도 없음)
     * 결정 행마다 1 + 재시도 수(Claude를 부르지 않은 행 — 모델 없음 — 은 0). 결정 주기로 세므로 서머타임에 한 KST 날 확인이 둘이어도 서로 다른
     * 주기입니다(계좌2 명세 §5-3). 계좌2 소상한({@code claude2.maxCallsPerCycle})이 이 수로 막습니다(계좌2 명세 §5-3 — 새 표 없이 결정 행으로 셈, 한국의 시장별
     * 횟수와 같은 방식). 재시도를 상한 문구로 건너뛴 행도 재시도 수가 올라 1을 더 셉니다(막는 쪽으로 기울어짐). 수동 결정(MANUAL)은 수동 문턱을 따로 씁니다.
     */
    static int claude2CallsInCycle(PaperStore store, LocalDate asOf) {
        int calls = 0;
        // 자유 시점 판의 장중 판단(순번마다 한 종류 — RuleBookService.INTRADAY_KINDS, ADR 0027 결정 3·ADR 0031 최대 3, 재시도 없음)도 같은 결정
        // 주기의 호출입니다. 끈 판에는 그 행이 없습니다. 종류를 하나씩 적지 않습니다(순번이 늘면 소상한이 적게 세지 않게).
        List<String> kinds = new ArrayList<>(List.of(RuleBookService.SCHEDULED, RuleBookService.INITIAL, RuleBookService.CHECKPOINT));
        kinds.addAll(RuleBookService.INTRADAY_KINDS);
        for (String kind : kinds) {
            Optional<Decision> row = store.decisionFor(PaperBooks.CLAUDE2, asOf, kind);
            if (row.isPresent() && row.get().model() != null) {
                calls += 1 + row.get().retryCount();
            }
        }
        return calls;
    }

    /** 계좌2 개장 전 컷오프(§5-1 ⑤) — 목표 세션 E(기준 거래일 다음 거래일) 09:15 ET. 호출(≤300초)·검증이 개장 09:30 ET 전에 끝나게. */
    static Instant claude2Cutoff(com.macrodash.analytics.TradingCalendar calendar, LocalDate asOf) {
        LocalDate session = calendar.nextTradingDay(asOf);
        return java.time.ZonedDateTime.of(session, CLAUDE2_CUTOFF_ET, calendar.zone()).toInstant();
    }

    /**
     * 계좌2 개장 전 컷오프의 뉴욕 시각(§5-1 ⑤). 개장 45분 전 결정(ADR 0039)에서는 확정 종가를 기다리는 기한이 09:00 ET라, 컷오프가 09:00이면 종가 없이 진행하는
     * 밤에 계좌2만 늘 건너뛰었습니다(2026-12-16). 그래서 그 뒤의 한 주기(10분)가 들어가게 09:15로 둡니다(2026-12-25, ADR 0022 덧붙임).
     */
    static final java.time.LocalTime CLAUDE2_CUTOFF_ET = java.time.LocalTime.of(9, 15);

    /**
     * 미국 Claude 계좌2의 그 거래일 결정(계좌2 명세 §5-1·§4-1) — 정기({@code SCHEDULED}), 수동({@code MANUAL}), 앞으로 체결 출발({@code INITIAL}).
     * 결정 작업이 계좌1 바로 뒤 같은 실행에서(정기·출발), 수동 경로가 그 창 안에서 부릅니다 — 언제 부를지(설정 {@code claude2.enabled}·확정 종가와
     * 1분봉 기다림 풀림·출발을 이 창에서 이미 해 봤나·수동 창)는 부르는 쪽이 정하고, 여기는 이 계좌만의 조건과 호출·검증·기록을 합니다.
     *
     * <ul>
     *   <li><b>이미 있는 행</b>: 그대로(재시도할 API 오류면 한 번 더 — 같은 행, 계좌1과 같음).</li>
     *   <li><b>상태</b>: 출발은 시작 전 계좌만, 정기·수동은 출발한 계좌만(시작 전이면 400). 일시정지면 계좌1처럼 정기는 {@code SKIPPED}, 수동은 400.</li>
     *   <li><b>⑤ 개장 전 컷오프</b>: 지금이 E 09:15 ET 뒤면 부르지 않음 — 정기는 {@code SKIPPED}(사유 '개장 전 컷오프', 계좌1은 그대로 진행 — T17), 출발은
     *       쓰지 않고 실패.</li>
     *   <li><b>④ 소상한</b>(정기만): 그 결정 주기 호출 수({@link #claude2CallsInCycle})가 {@code claude2.maxCallsPerCycle} 이상이면 부르지 않음(정기는
     *       {@code SKIPPED}, 출발은 실패). 하루 상한·정기 작업 몫 문턱은 계좌1과 같음({@link ClaudeSettings#callLimit}).</li>
     *   <li><b>입력</b>: {@code shared}(그 실행의 시장 입력 — 계좌1과 같은 입력)가 있으면 그것, 없으면 지금 읽은 입력에 같은 d의 계좌1 정기 결정 행이 보낸
     *       계좌 비의존 섹션을 넣은 것({@link PacketBuilder#withSectionsOf}, 그 행이 없으면 지금 읽은 그대로). 결정 행 응답에 {@code sharedWith}(계좌 비의존
     *       섹션이 바이트까지 같은 계좌1 결정 번호 — 해시로 확인, 아니면 null. 그 계좌1 행이 재시도할 API 오류면 다음 재시도가 패킷을 새로 쓰므로 null)와
     *       {@code marketSectionsSha256}를 남깁니다.</li>
     *   <li><b>재시도</b>: 정기·수동은 계좌1과 같이 API 오류 행을 남기고 다음 주기에 한 번. 출발은 행을 쓰지 않으므로 같은 계획 안에서 같은 패킷으로 한
     *       번 더 부릅니다(소상한·하루 상한이 남을 때만 — 한국 출발 선례). 그래도 실패하면 아무것도 쓰지 않고 실패(다음 창에 다시).</li>
     *   <li><b>쓰기</b>(장부 잠금 안, Claude 호출은 밖): 계좌2의 앞선 대기 주문을 모두 "다음 결정이 대신함"으로 취소하고 결정·주문(E 하루짜리)을 한
     *       트랜잭션으로. 출발이면 같은 트랜잭션에서 계좌 {@code ACTIVE}·{@code started_on} = S·S 순자산 줄 = 현금(확정, 보유 없음)입니다
     *       ({@code paper_start_prices}·사후 체결 없음 — 한국 K28 방식).</li>
     * </ul>
     *
     * @param shared    그 실행의 미국 시장 입력(계좌1과 같은 실행이면) — 없으면 null
     * @param book1     같은 실행에서 계좌1이 낸 결정(없으면 null — 같은 d의 저장된 계좌1 정기 결정 행을 찾음)
     * @param scheduled 정기 작업(하루 상한까지·소상한)이면 참, 수동(상한 − 정기 작업 몫 예약까지)이면 거짓
     * @throws InvalidRequestException 계좌2가 없음(초기화 전)·상태가 그 종류와 맞지 않음·수동 결정인데 일시정지·컷오프 뒤·호출하는 사이 초기화
     * @throws IllegalArgumentException 미국 실행이 아님·모르는 종류
     */
    Claude2Outcome decideClaude2(MarketRun run, LocalDate asOf, String kind, boolean pricesFinal,
                                 PacketBuilder.MarketInputs shared, Decision book1, boolean scheduled) {
        if (run.definition() != US) {
            throw new IllegalArgumentException("계좌2는 미국 계좌입니다: " + run.code());
        }
        if (!List.of(RuleBookService.SCHEDULED, RuleBookService.MANUAL, RuleBookService.INITIAL).contains(kind)) {
            throw new IllegalArgumentException("계좌2 결정 종류는 SCHEDULED · MANUAL · INITIAL입니다: " + kind);
        }
        Objects.requireNonNull(asOf, "asOf");
        requireReady();
        Book book = claudeBook(PaperBooks.CLAUDE2);
        SettingsRow row = run.settingsRow().orElseGet(this::settingsRow);
        ClaudeSettings claude = ClaudeSettings.from(row.body());
        Claude2Settings book2 = Claude2Settings.from(row.body());
        // 장중 확인(단계 2)을 켠 실행 설정이면 c2 판(스키마 checkpoint 칸·고정 문단 c2-2·패킷 판 2), 끄면 단계 1 판 그대로(바이트까지 — §16-3).
        // 자유 시점 판(ADR 0027 — claude2.freeTiming)을 켠 실행 설정이면 그 둘 대신 켠 판(정기 결정의 시점은 분 단위 지정 시각 하나).
        ClaudeDecisionPipeline off = book2.checkpoints() ? claude2Checkpoints : pipelines.get(PaperBooks.CLAUDE2);
        if (off == null) {
            throw new IllegalArgumentException("계좌2 결정 문맥이 없습니다");
        }
        ClaudeDecisionPipeline base = variant(off, row);
        ClaudeDecisionPipeline pipeline = base.bind(run);
        boolean initial = RuleBookService.INITIAL.equals(kind);
        Decision retrying = null;
        Optional<Decision> existing = store.decisionFor(PaperBooks.CLAUDE2, asOf, kind);
        if (existing.isPresent()) {
            if (!retryable(existing.get())) {
                return Claude2Outcome.of(existing.get());
            }
            retrying = existing.get();
        }
        if (initial && !PaperBooks.NOT_STARTED.equals(book.status())) {
            throw new InvalidRequestException("계좌2는 이미 출발했습니다(상태 " + book.status() + ", 출발 " + book.startedOn()
                    + ") — 다시 출발하려면 계좌2를 초기화(리셋)한 뒤 앞으로 체결 출발을 기다리세요.");
        }
        if (!initial && PaperBooks.NOT_STARTED.equals(book.status())) {
            throw new InvalidRequestException("계좌2는 아직 출발 전입니다 — 설정 claude2.enabled를 켜면 다음 미국 결정 창에 앞으로 체결로 "
                    + "출발합니다(수동은 POST /api/paper/run/initial-decision {\"book\":\"claude2\"}).");
        }
        if (PaperBooks.PAUSED.equals(book.status())) {
            if (RuleBookService.MANUAL.equals(kind)) {
                throw new InvalidRequestException("계좌2가 일시정지 중이라 수동 결정을 내지 않았습니다(Claude를 부르지 않음) — "
                        + "보유·체결 탭에서 재개한 뒤 누르세요.");
            }
            if (retrying != null) {
                return Claude2Outcome.of(retrying);
            }
            return Claude2Outcome.of(pipeline.recordSkipped(asOf, kind, row, claude, pricesFinal,
                    "일시정지 중 — Claude를 부르지 않고 주문을 내지 않습니다(재개한 뒤의 결정부터 다시 부릅니다)"));
        }
        Instant cutoff = claude2Cutoff(run.calendar(), asOf);
        if (!clock.instant().isBefore(cutoff)) {
            String reason = "개장 전 컷오프 — 목표 세션 " + run.calendar().nextTradingDay(asOf) + " " + CLAUDE2_CUTOFF_ET + " ET(" + Kst.stamp(cutoff)
                    + ") 뒤라 Claude를 부르지 않았습니다(첫 메뉴 시각 09:30 ET 전에 호출·검증이 끝나게)";
            if (initial) {
                return Claude2Outcome.failed(reason, 0);
            }
            if (!scheduled) {
                throw new InvalidRequestException(reason);
            }
            return skipped(pipeline, asOf, kind, row, claude, pricesFinal, retrying, reason);
        }
        int cycle = claude2CallsInCycle(store, asOf);
        if (scheduled && cycle >= book2.maxCallsPerCycle()) {
            String reason = "계좌2 소상한(" + book2.maxCallsPerCycle() + "회, 결정 주기 " + asOf + " — 지금 " + cycle
                    + "회)에 닿아 Claude를 부르지 않았습니다 — 설정 " + Claude2Settings.MAX_CALLS_PER_CYCLE;
            if (initial) {
                return Claude2Outcome.failed(reason, 0);
            }
            return skipped(pipeline, asOf, kind, row, claude, pricesFinal, retrying, reason);
        }
        LocalDate today = Kst.today(clock);
        if (pipeline.callsLeft(today, claude, scheduled) <= 0) {
            return initial ? Claude2Outcome.failed(capMessage(claude, today, scheduled), 0)
                    : Claude2Outcome.of(pipeline.capSkipped(asOf, kind, row, claude, pricesFinal, retrying, today, scheduled));
        }
        PacketBuilder.MarketInputs inputs = shared != null ? shared : claude2Inputs(asOf, row);
        Generation before = generation(book);
        Attempt attempt = pipeline.attempt(inputs, kind, row, claude, today, scheduled);
        if (attempt == null) {
            return initial ? Claude2Outcome.failed(capMessage(claude, today, scheduled), 0)
                    : Claude2Outcome.of(pipeline.capSkipped(asOf, kind, row, claude, pricesFinal, retrying, today, scheduled));
        }
        int calls = 1;
        if (initial && STATUS_API_ERROR.equals(attempt.status()) && (!scheduled || cycle + calls < book2.maxCallsPerCycle())
                && pipeline.callsLeft(today, claude, scheduled) > 0) {
            // 출발은 행을 쓰지 않으므로 같은 계획 안에서 같은 패킷으로 한 번 더(한국 출발 선례 — 첫 호출이 보낸 글자 그대로).
            log.warn("Claude 계좌2 출발 호출 {} — 한 번 더 부릅니다({}): {}", attempt.status(), asOf, attempt.error());
            Attempt again = pipeline.again(attempt, row, claude, today, scheduled, null);
            if (again != null) {
                attempt = again;
                calls++;
            }
        }
        if (!attempt.succeeded()) {
            if (initial) {
                log.warn("Claude 계좌2 출발 호출 실패({}, {}회): {} — 쓰지 않고 다음 결정 창에 다시", asOf, calls, attempt.error());
                return Claude2Outcome.failed("Claude 출발 호출 실패(" + statusLabel(attempt.status())
                        + (calls > 1 ? ", 재시도 1회 뒤" : "") + "): " + clip(attempt.error(), 400), calls);
            }
            return new Claude2Outcome(pipeline.recordFailure(asOf, kind, row, claude, pricesFinal, attempt, retrying), false,
                    null, calls, 0);
        }
        Decision book1Row = book1 != null ? book1
                : store.decisionFor(PaperBooks.CLAUDE, asOf, RuleBookService.SCHEDULED).orElse(null);
        try {
            return persistClaude2(pipeline, asOf, run.calendar().nextTradingDay(asOf), kind, pricesFinal, row, claude, attempt,
                    retrying, before, book1Row, calls);
        } catch (InvalidRequestException e) {
            throw e;
        } catch (RuntimeException e) {
            if (initial) {
                // 과금된 출발 응답의 검증·저장 오류 — 쓰지 않고 실패(결정 작업이 그 창의 출발을 해 본 것으로 기억해 다시 부르지 않음).
                log.warn("Claude 계좌2 출발: 응답을 받은 뒤 검증·저장 오류 — 쓰지 않음({}): {}", asOf, e.toString());
                return Claude2Outcome.failed("응답을 받은 뒤 검증·저장 오류(과금된 응답 — 다시 부르지 않음): "
                        + clip(e.toString(), 400), calls);
            }
            pipeline.recordAfterResponse(asOf, kind, row, claude, pricesFinal, attempt, retrying, e);
            throw e;
        }
    }

    /** Claude를 부르지 않은 계좌2 정기 결정(개장 전 컷오프·소상한) — 새 행이면 {@code SKIPPED}, 재시도 차례였으면 그 재시도를 쓴 것으로. */
    private static Claude2Outcome skipped(ClaudeDecisionPipeline pipeline, LocalDate asOf, String kind, SettingsRow row,
                                          ClaudeSettings claude, boolean pricesFinal, Decision retrying, String reason) {
        log.info("Claude 계좌2 결정 {} {}: {}", asOf, kind, reason);
        if (retrying != null) {
            return Claude2Outcome.of(pipeline.retryNotMade(retrying, reason));
        }
        return Claude2Outcome.of(pipeline.recordSkipped(asOf, kind, row, claude, pricesFinal, reason + " — 그날 재량 주문 없음"));
    }

    /** 계좌2가 따로 도는 실행의 시장 입력(클래스 설명이 아니라 {@link #decideClaude2}의 '입력'). */
    private PacketBuilder.MarketInputs claude2Inputs(LocalDate asOf, SettingsRow row) {
        PacketBuilder.MarketInputs fresh = packets.read(asOf, false, row);
        Optional<Decision> book1 = store.decisionFor(PaperBooks.CLAUDE, asOf, RuleBookService.SCHEDULED)
                .filter(d -> d.packetText() != null);
        return book1.map(d -> packets.withSectionsOf(fresh, d)).orElse(fresh);
    }

    /** 받은 계좌2 응답을 잠금 안에서 그때의 장부로 검증하고 결정·주문(출발이면 운용 전환·S 순자산 줄까지)을 한 트랜잭션으로({@link #decideClaude2}). */
    private Claude2Outcome persistClaude2(ClaudeDecisionPipeline pipeline, LocalDate asOf, LocalDate session, String kind,
                                          boolean pricesFinal, SettingsRow row, ClaudeSettings claude, Attempt attempt,
                                          Decision retried, Generation before, Decision book1, int calls) {
        boolean initial = RuleBookService.INITIAL.equals(kind);
        Optional<Quotes> quotes = reader.quietly(() -> marketData.quotes(US));
        String sectionsHash = PacketBuilder.marketSectionsSha256(attempt.packet().body(), mapper);
        // 재시도할 API 오류 행은 다음 주기 재시도가 같은 행의 패킷을 새로 써(updateDecisionRetry) 지금 같아도 뒤에 달라지므로 가리키지 않습니다.
        Long sharedWith = book1 != null && !retryable(book1) && sectionsHash != null && sectionsHash.equals(
                PacketBuilder.marketSectionsSha256(PacketBuilder.readSent(book1.packetText(), mapper), mapper)) ? book1.id()
                : null;
        return ledger.exclusively(() -> {
            Book current = claudeBook(PaperBooks.CLAUDE2);
            if (initial) {
                if (!PaperBooks.NOT_STARTED.equals(current.status())) {
                    throw new InvalidRequestException("계좌2가 출발을 준비하는 사이에 이미 출발했습니다(출발 " + current.startedOn()
                            + ") — 이 응답으로는 출발하지 않았습니다.");
                }
            } else {
                if (PaperBooks.NOT_STARTED.equals(current.status())) {
                    throw new InvalidRequestException("계좌2가 결정을 준비하는 사이에 초기화돼 시작 전 상태입니다 — 결정을 내지 "
                            + "않았습니다.");
                }
                if (!before.equals(generation(current))) {
                    throw new InvalidRequestException("계좌2가 결정을 준비하는 사이에 초기화된 뒤 다시 출발했습니다 — 초기화 전 "
                            + "장부로 만든 결정이라 내지 않았습니다.");
                }
            }
            Optional<Decision> raced = store.decisionFor(PaperBooks.CLAUDE2, asOf, kind);
            if (raced.isPresent() && (retried == null || !retryable(raced.get()))) {
                return Claude2Outcome.of(raced.get());
            }
            boolean paused = PaperBooks.PAUSED.equals(current.status());
            LedgerView view = pipeline.ledgerView(false);
            Plan plan = pipeline.plan(asOf, kind, false, attempt, view, row, claude, quotes, observedUniverse(quotes),
                    Map.of());
            String status = paused ? STATUS_SKIPPED : plan.status();
            ObjectNode response = plan.response();
            if (sharedWith == null) {
                response.putNull("sharedWith");
            } else {
                response.put("sharedWith", sharedWith);
            }
            response.put("marketSectionsSha256", sectionsHash);
            response.put("calls", calls);
            if (initial) {
                response.put("forwardStart", "앞으로 체결 출발 — 기준 거래일 " + asOf + " = 출발일(S), 통과 주문은 다음 세션에 고른 시점으로 "
                        + "체결(사후 체결 없음)");
            }
            if (paused) {
                response.put("skipped", "Claude를 부르는 사이에 계좌가 일시정지돼 통과 주문 " + plan.accepted()
                        + "건을 집행하지 않음(취소로 남김) — 재개한 뒤의 결정부터 다시 냅니다");
                response.put("pausedDuringCall", true);
            }
            // 장중 확인 계획(단계 2 — 켠 판의 결정만, 일시정지면 쓰지 않음): 응답의 checkpoint → E 세션 PLANNED, 없으면 E의 PLANNED를 SKIPPED.
            // 요청은 의미 검사(CheckpointRequest — 시각·감시 목록·피드)를 거치고, 실패하면 행만 SKIPPED CHECKPOINT_INVALID(아침 주문 판정은 그대로).
            // 켠 판(자유 시점)의 결정도 끈 판이 남긴 그 세션의 PLANNED 장중 확인 행을 닫습니다(응답에 checkpoint 칸이 없어 '요청 없음' — 이 결정이
            // 그 세션의 대기 주문을 대신했으므로 옛 요청이 새 주문 위에서 불리지 않게).
            CheckpointPlan checkpointPlan = (pipeline.profile().checkpoints() || pipeline.profile().freeTiming()) && !paused
                    ? checkpointPlan(attempt.parsed(), session, pipeline.market().calendar(), checkpointUniverse(quotes, view))
                    : null;
            if (checkpointPlan != null) {
                response.set("checkpointPlan", checkpointPlan.view(mapper));
                if (checkpointPlan.verdict() != null) {
                    ObjectNode verdict = response.putObject("checkpointVerdict");
                    verdict.put("accepted", checkpointPlan.verdict().accepted());
                    verdict.set("reasons", mapper.valueToTree(checkpointPlan.verdict().reasons()));
                }
            }
            IntradayPlanner.Plan intradayPlan = intradayPlan(pipeline, kind, paused, attempt, session, row, quotes, view, response);
            return store.atomically(() -> {
                int superseded = 0;
                if (!paused) {
                    // 출발이면 시작 전 계좌에 남은 대기 주문(리셋과 겹친 결정의 찌꺼기)도 같은 규칙으로 — 계좌2 출처 CLAUDE 대기 주문 전부.
                    List<Long> cancelled = pipeline.supersedePending();
                    superseded = cancelled.size();
                    if (!cancelled.isEmpty()) {
                        response.set("supersededOrders", mapper.valueToTree(cancelled));
                    }
                }
                // 새 행의 재시도 수 = 이 계획에서 더 부른 횟수(출발의 같은 계획 안 재시도 — 한국 출발 선례), 재시도 행은 저장 쪽이 1 올림.
                Decision base = pipeline.decisionRow(retried == null ? 0 : retried.id(), asOf, kind, status, row,
                        claude, attempt, plan.target(), response, null, pricesFinal, retried == null ? calls - 1 : 0);
                long id;
                if (retried != null) {
                    if (!store.updateDecisionRetry(base)) {
                        throw new IllegalStateException("재시도하려던 결정이 그사이 바뀌었습니다: " + retried.id());
                    }
                    id = retried.id();
                } else {
                    id = store.insertDecisionIfAbsent(base).orElseThrow(() -> new IllegalStateException(
                            "같은 거래일 계좌2 결정이 그사이 생겼습니다: " + asOf + " " + kind));
                }
                pipeline.insertOrders(id, asOf, plan, paused ? PaperBooks.ORDER_CANCELLED : PaperBooks.ORDER_PENDING);
                pipeline.recordFrame(id, attempt);
                if (checkpointPlan != null) {
                    writeCheckpointPlan(checkpointPlan, id);
                }
                if (intradayPlan != null) {
                    intraday.write(intradayPlan, id);
                }
                if (initial) {
                    // 앞으로 체결 출발(§4-1의 3) — 운용 전환·출발일 S·S 순자산 줄(전액 현금이라 가격이 들지 않아 확정).
                    BookState state = store.state(PaperBooks.CLAUDE2).orElseThrow(() -> new IllegalStateException(
                            "계좌2 상태(paper_book_state)가 없습니다 — 초기화를 다시 실행하세요"));
                    store.updateBookStatus(PaperBooks.CLAUDE2, PaperBooks.ACTIVE);
                    store.updateBookStartedOn(PaperBooks.CLAUDE2, asOf);
                    store.upsertState(new BookState(PaperBooks.CLAUDE2, state.cash(), state.cash(), 0, 0,
                            state.lastObservedAt(), state.lastProcessedCollectedAt(), asOf, null));
                    store.upsertNav(new PaperStore.NavRow(PaperBooks.CLAUDE2, asOf, state.cash(), state.cash(), 0, 0,
                            true));
                }
                Decision saved = store.decision(id).orElseThrow();
                log.info("Claude 계좌2 결정 {} {}{}: {} — 통과 {} · 거절 {}{}{}", asOf, kind, retried == null ? "" : "(재시도)",
                        status, plan.accepted(), plan.verdicts().size() - plan.accepted(),
                        sharedWith == null ? "" : " · 계좌1 결정 " + sharedWith + "와 같은 시장 입력",
                        initial ? " · 앞으로 체결 출발" : "");
                return new Claude2Outcome(saved, initial && !paused, null, calls, superseded);
            });
        });
    }

    // ------------------------------------------------------------------ 장중 확인 계획(계좌2 단계 2 — 명세 §5-2·§9-5)
    /** 다음 결정이 같은 세션을 대신했는데 장중 확인을 요청하지 않아 건너뛴 계획 행의 사유. */
    static final String CHECKPOINT_SUPERSEDED = "SUPERSEDED — 다음 결정이 대신함(장중 확인 요청 없음)";

    /**
     * 결정 하나가 E 세션 장중 확인 행에 할 일 — 요청({@code request} — 응답의 checkpoint, 없으면 null)과 쓰기 전 그 세션 행(없으면 null). 요청이
     * 있으면 PLANNED로 넣거나 바꾸고(끝난 행은 그대로), 없으면 남은 PLANNED 행을 {@link #CHECKPOINT_SUPERSEDED}로 SKIPPED.
     */
    private record CheckpointPlan(String book, String atField, LocalDate session, JsonNode request, PaperStore.Checkpoint existing,
                                  CheckpointRequest.Verdict verdict) {

        /** 행의 피드 — 미국은 요청의 feed 그대로(없으면 null — 칸 규칙에 맞지 않아 쓰지 않음), 한국은 늘 감시 1분봉({@link KrCheckpointRequest#FEED}). */
        String feed() {
            return KrCheckpointRequest.AT_FIELD.equals(atField) ? KrCheckpointRequest.FEED : Json.asText(request, "feed");
        }

        /** 요청이 의미 검사를 통과하지 못함(행은 SKIPPED CHECKPOINT_INVALID). */
        boolean invalid() {
            return request != null && verdict != null && !verdict.accepted();
        }

        /** 아침(한국은 밤) 결정 응답의 {@code checkpointPlan} — 요청이면 {session, atEt|atKst, feed, watch, status}, 아니면 계획 행에 한 일. */
        ObjectNode view(ObjectMapper mapper) {
            ObjectNode out = mapper.createObjectNode();
            out.put("session", session.toString());
            boolean finished = existing != null && !PaperBooks.CHECKPOINT_PLANNED.equals(existing.status());
            if (request != null) {
                out.put(atField, Json.asText(request, atField));
                out.put("feed", feed());
                out.set("watch", request.path("watch").isArray() ? request.get("watch").deepCopy()
                        : mapper.createArrayNode());
                // 이미 끝난(DONE·EXPIRED·SKIPPED) 세션 행은 되살리지 않음 — 그 상태 그대로.
                out.put("status", finished ? existing.status() : invalid() ? PaperBooks.CHECKPOINT_SKIPPED
                        : PaperBooks.CHECKPOINT_PLANNED);
                if (finished) {
                    out.put("note", "그 세션의 장중 확인이 이미 끝나(" + existing.status() + ") 이 요청은 쓰지 않음");
                } else if (invalid()) {
                    out.put("reason", verdict.reason());
                }
            } else if (existing != null && !finished) {
                out.put("status", PaperBooks.CHECKPOINT_SKIPPED);
                out.put("reason", CHECKPOINT_SUPERSEDED);
            } else {
                out.putNull("status");
            }
            return out;
        }
    }

    /**
     * 응답의 checkpoint(없거나 null이면 요청 없음)와 그 세션의 지금 행, 요청의 의미 검사({@link CheckpointRequest}) — 장부 잠금 안에서 부릅니다. 요청도
     * 행도 없으면 null(할 일 없음).
     */
    private CheckpointPlan checkpointPlan(JsonNode parsed, LocalDate session, TradingCalendar calendar, Set<String> universe) {
        return checkpointPlan(PaperBooks.CLAUDE2, parsed, session, calendar, universe);
    }

    /**
     * {@link #checkpointPlan(JsonNode, LocalDate, TradingCalendar, Set)}를 그 계좌로 — 한국 Claude 계좌2(단계 2b)면 시각 칸 {@code atKst}와 한국 의미 검사
     * ({@link KrCheckpointRequest}), 그 밖은 미국({@code atEt}·{@link CheckpointRequest}).
     */
    private CheckpointPlan checkpointPlan(String book, JsonNode parsed, LocalDate session, TradingCalendar calendar,
                                          Set<String> universe) {
        boolean korea = PaperBooks.KR_CLAUDE2.equals(book);
        JsonNode requested = parsed == null ? null : parsed.get("checkpoint");
        JsonNode request = requested != null && requested.isObject() ? requested : null;
        PaperStore.Checkpoint existing = store.checkpoint(book, session).orElse(null);
        if (request == null && existing == null) {
            return null;
        }
        CheckpointRequest.Verdict verdict = request == null ? null : korea
                ? KrCheckpointRequest.validate(request, session, calendar, universe, clock.instant())
                : CheckpointRequest.validate(request, session, calendar, universe, clock.instant());
        return new CheckpointPlan(book, korea ? KrCheckpointRequest.AT_FIELD : "atEt", session, request, existing, verdict);
    }

    /**
     * 결정 하나가 목표 세션 {@code session}의 장중 판단 계획 행({@code paper_intraday_plans})에 할 일(ADR 0027 결정 3 — 장부 잠금 안에서 부름).
     * 켠 판 결정이면 응답의 {@code checkpoints}를 의미 검사해({@link IntradayRequest}) 받은 예약을 순번대로 넣고 남은 PLANNED 순번을 닫습니다.
     * 끈 판 결정은 예약을 읽지 않고, 그 세션에 켠 판이 남긴 PLANNED 행이 있을 때만 닫습니다(스위치를 끈 뒤의 결정이 그 세션을 대신함 — 그런 행이
     * 없으면 null이라 응답이 이 칸이 생기기 전과 같음). 일시정지 중이거나 장중 확인 결정(CHECKPOINT)이면 하지 않습니다. 할 일이 있으면 응답에
     * {@code intradayPlan}(받은 예약·버린 예약과 사유·닫은 행 수)을 남깁니다.
     */
    private IntradayPlanner.Plan intradayPlan(ClaudeDecisionPipeline pipeline, String kind, boolean paused, Attempt attempt,
                                              LocalDate session, SettingsRow row, Optional<Quotes> quotes, LedgerView view,
                                              ObjectNode response) {
        if (paused || RuleBookService.CHECKPOINT.equals(kind)) {
            return null;
        }
        ClaudeBookProfile profile = pipeline.profile();
        IntradayPlanner.Plan plan = intraday.plan(profile, profile.freeTiming() ? attempt.parsed() : null, session,
                pipeline.market().calendar(), checkpointUniverse(quotes, view),
                // 고정 일정 판(ADR 0039)이면 예약을 받지 않습니다(0 — 적은 예약은 '꺼짐'으로 버려지고 주문 판정은 그대로).
                IntradayPolicy.reservable(row.body(), profile.code(), FreeTimingSettings.from(row.body()).intradayMax(profile.code())),
                clock.instant());
        if (plan != null) {
            response.set("intradayPlan", plan.view(mapper, profile.market() == KrPaperMarket.INSTANCE ? "atKst" : "atEt"));
        }
        return plan;
    }

    /** 감시할 수 있는 티커 — 관측치 종목 + 지금 보유(검증기의 유니버스와 같은 근거). */
    private static Set<String> checkpointUniverse(Optional<Quotes> quotes, LedgerView view) {
        Set<String> out = new TreeSet<>(observedUniverse(quotes));
        view.positions().forEach(p -> out.add(p.ticker()));
        return out;
    }

    /** 계획을 쓰기({@link #persistClaude2}의 트랜잭션 안) — 요청이면 PLANNED(요청 결정 = 이 결정), 아니면 남은 PLANNED를 SKIPPED. */
    private void writeCheckpointPlan(CheckpointPlan plan, long decisionId) {
        if (plan.invalid()) {
            // 의미 검사 실패 — 남은 PLANNED가 있든 없든 그 세션 행은 이 결정의 요청으로 SKIPPED CHECKPOINT_INVALID(끝난 행은 그대로).
            // 시각·피드가 칸 규칙(V18 CHECK·TIME)에 맞을 때만 요청 값을 남기고, 아니면 남은 PLANNED만 SKIPPED로.
            if (writableRequest(plan)) {
                writePlanned(plan, decisionId);
            }
            if (store.markCheckpoint(plan.book(), plan.session(), PaperBooks.CHECKPOINT_PLANNED,
                    PaperBooks.CHECKPOINT_SKIPPED, plan.verdict().reason(), null, null, null) > 0) {
                log.info("Claude {} 장중 확인 계획 {} — 요청이 규칙에 맞지 않아 건너뜀: {}", plan.book(), plan.session(),
                        plan.verdict().reason());
            }
        } else if (plan.request() != null) {
            boolean written = writePlanned(plan, decisionId);
            log.info("Claude {} 장중 확인 계획 {} {} {}{}", plan.book(), plan.session(), Json.asText(plan.request(), plan.atField()),
                    plan.feed(), written ? "" : " — 이미 끝난 세션이라 쓰지 않음");
        } else if (store.markCheckpoint(plan.book(), plan.session(), PaperBooks.CHECKPOINT_PLANNED,
                PaperBooks.CHECKPOINT_SKIPPED, CHECKPOINT_SUPERSEDED, null, null, null) > 0) {
            log.info("Claude {} 장중 확인 계획 {} — 다음 결정({})이 대신해 건너뜀", plan.book(), plan.session(), decisionId);
        }
    }

    /** 요청 값을 PLANNED로 넣거나 바꿈(끝난 행은 그대로 — 바꿨으면 참). */
    private boolean writePlanned(CheckpointPlan plan, long decisionId) {
        List<String> watch = new ArrayList<>();
        plan.request().path("watch").forEach(ticker -> watch.add(ticker.asString()));
        return store.upsertPlannedCheckpoint(new PaperStore.Checkpoint(plan.book(), plan.session(),
                java.time.LocalTime.parse(Json.asText(plan.request(), plan.atField())), plan.feed(),
                watch, Json.asText(plan.request(), "question"), decisionId, null, PaperBooks.CHECKPOINT_PLANNED, null,
                null, null, null, null));
    }

    /** 요청의 시각이 시각 글자이고 피드가 MINUTE·HOURLY인가(행 칸 규칙 — 스키마가 막지만 다시 봄). */
    private static boolean writableRequest(CheckpointPlan plan) {
        try {
            java.time.LocalTime.parse(Json.asText(plan.request(), plan.atField()));
        } catch (RuntimeException e) {
            return false;
        }
        return ExecutionSection.FEEDS.contains(plan.feed());
    }

    // ------------------------------------------------------------------ 초기 결정·미리보기
    /**
     * Claude 책 "시작"(명세 L2·C6) — 출발일 기준 초기 패킷으로 Claude를 부르고, 검증기가 통과시킨 주문을 얼려 둔 출발일 종가로
     * <b>사후 체결</b>한 뒤 책을 운용으로 바꿉니다(결정 종류 INITIAL). 통과한 주문이 없으면(노출 0% 포함) 현금만 든 채 시작합니다.
     *
     * <p><b>호출이 실패하면 시작하지 않습니다</b>(API 오류·거절·형식 오류 — 책은 시작 전 그대로, 400). 시작은 한 번뿐이라 실패로
     * 현금만 든 책을 굳히면 초기 결정을 다시 낼 길이 없습니다. 다시 누르면 Claude를 한 번 더 부릅니다(일일 호출 상한에 셈).
     *
     * @throws InvalidRequestException 초기화 전·이미 시작함·출발일 마감 15분 전·일일 호출 상한·출발일 선정을 만들 수 없음·호출 실패
     * @throws TooManyRequestsException 다른 미리보기·시작이 진행 중
     */
    public StartResult start() {
        if (!initialCall.tryLock()) {
            throw new TooManyRequestsException("다른 Claude 호출(미리보기·시작)이 진행 중입니다 — 끝난 뒤 다시 누르세요.",
                    BUSY_RETRY);
        }
        try {
            Prepared prepared = prepareInitial();
            ClaudeDecisionPipeline pipeline = pipeline(US);
            // 미국 시작·미리보기는 수동 호출입니다(정기 작업 몫을 남긴 문턱 — 2단계 명세 §4-10).
            Attempt attempt = pipeline.attempt(prepared.start(), RuleBookService.INITIAL, true, prepared.row(),
                    prepared.claude(), prepared.today(), false);
            if (attempt == null) {
                throw new InvalidRequestException(capMessage(prepared.claude(), prepared.today(), false));
            }
            if (!attempt.succeeded()) {
                log.warn("Claude 책 시작: 호출 실패({}) — 시작하지 않았습니다: {}", attempt.status(), attempt.error());
                throw new InvalidRequestException("Claude 호출이 실패해 시작하지 않았습니다(" + statusLabel(attempt.status())
                        + "): " + clip(attempt.error(), 400) + " — 계좌는 시작 전 그대로입니다. 다시 누르면 Claude를 한 번 더 "
                        + "부릅니다(하루 호출 상한에 셈).");
            }
            // 유니버스를 출발일 종가를 얼리기 전에 정합니다(initialUniverse) — 얼린 뒤에 세면 패킷 밖 종목이 들어옵니다.
            Set<String> universe = initialUniverse(attempt);
            Map<String, PaperMarketData.SourcedClose> closes = startCloses(attempt, universe);
            return ledger.exclusively(() -> {
                Book book = claudeBook(US);
                requireNotStarted(book);
                Optional<Decision> existing = store.decisionFor(US.claudeBook(), prepared.start(),
                        RuleBookService.INITIAL);
                if (existing.isPresent()) {
                    // 시작 전 책에 초기 결정이 남아 있을 수는 없지만(리셋이 지움), 있으면 새로 사지 않고 그 기록을 돌려줍니다.
                    return new StartResult(existing.get(), List.of());
                }
                BookState state = store.state(US.claudeBook()).orElseThrow(() -> new IllegalStateException(
                        "Claude 계좌 상태(paper_book_state)가 없습니다 — 초기화를 다시 실행하세요"));
                LedgerView view = cashOnly(state.cash());
                Plan plan = pipeline.plan(prepared.start(), RuleBookService.INITIAL, true, attempt, view,
                        prepared.row(), prepared.claude(), Optional.empty(), universe, closes);
                return store.atomically(() -> {
                    // 시작 전 책에 남은 대기 주문(리셋과 겹친 결정의 찌꺼기)이 초기 배분 위에 더 체결되지 않게 먼저 취소합니다.
                    int stale = store.cancelPendingOrders(US.claudeBook());
                    if (stale > 0) {
                        log.warn("Claude 책 시작: 시작 전 책에 남아 있던 대기 주문 {}건을 취소했습니다", stale);
                    }
                    Optional<Long> id = store.insertDecisionIfAbsent(pipeline.decisionRow(0, prepared.start(),
                            RuleBookService.INITIAL, plan.status(), prepared.row(), prepared.claude(), attempt,
                            plan.target(), plan.response(), null, true));
                    if (id.isEmpty()) {
                        return new StartResult(store.decisionFor(US.claudeBook(), prepared.start(),
                                RuleBookService.INITIAL).orElseThrow(), List.of());
                    }
                    pipeline.insertOrders(id.get(), prepared.start(), plan, null);
                    pipeline.recordFrame(id.get(), attempt);
                    List<PaperLedgerService.BackfillLeg> legs = new ArrayList<>();
                    for (Planned p : plan.planned()) {
                        if (p.verdict().accepted()) {
                            legs.add(new PaperLedgerService.BackfillLeg(p.verdict().order().ticker(),
                                    p.verdict().order().side(), p.orderWeightPct(), p.sellFraction(), p.reason()));
                        }
                    }
                    PaperLedgerService.BackfillResult result = ledger.backfill(new PaperLedgerService.BackfillRequest(
                            book, prepared.start(), PacketBuilder.SOURCE_CLAUDE, id.get(), state.cash(), view.nav(),
                            legs, closes, settings.current().settings()));
                    ObjectNode updated = plan.response().deepCopy();
                    updated.set("fills", mapper.valueToTree(fillsView(result.fills())));
                    List<Map<String, Object>> skipped = new ArrayList<>();
                    result.skipped().forEach(e -> skipped.add(RuleBookService.skip(e.getKey(), e.getValue())));
                    updated.set("backfillSkipped", mapper.valueToTree(skipped));
                    store.updateDecision(id.get(), result.fills().isEmpty() ? STATUS_NO_TRADE : STATUS_OK, updated, null);
                    log.info("Claude 책 시작: 출발일 {}, 통과 {} · 거절 {}, 체결 {}건", prepared.start(), plan.accepted(),
                            plan.verdicts().size() - plan.accepted(), result.fills().size());
                    return new StartResult(store.decision(id.get()).orElseThrow(), result.fills());
                });
            });
        } finally {
            initialCall.unlock();
        }
    }

    // ------------------------------------------------------------------ 한국 출발(K28)
    /** 한국 출발의 Claude 몫이 한 계획 안에서 부르는 최대 횟수 — 첫 호출 + API 오류의 재시도 한 번(명세 C7과 같은 '한 번'). */
    static final int KR_START_CALLS = 2;
    /**
     * 한국 출발 호출의 최소 대기 한도(초) — 출발 기한까지 이보다 적게 남았으면 그 호출(첫 호출·재시도 모두)을 부르지 않고 계획 실패(그 세션 미룸)입니다
     * (사용자 결정 2026-10-28 w12 — 기한 직전 몇 초로 부르는 호출은 거의 늘 시간 초과인데 하루 상한 하나를 잡고 과금될 수 있음).
     */
    static final long KR_START_MIN_CALL_SECONDS = 60;
    /**
     * 429(속도 제한 — {@link AiService.StructuredResult#errorKind} {@value #RATE_LIMIT_KIND}) 뒤 한국 출발 재시도 전에 기다리는 시간(사용자 결정 w12 —
     * 바로 다시 부르면 같은 답일 가능성이 높음). 다른 API 오류(5xx·529·연결·시간 초과)는 기다리지 않고 바로 다시 부릅니다.
     */
    static final Duration KR_START_RATE_LIMIT_WAIT = Duration.ofSeconds(30);
    /** 속도 제한 오류의 종류 이름({@link AiService}의 분류 — 429). */
    static final String RATE_LIMIT_KIND = "RATE_LIMIT";

    /** 출발 재시도 전 기다림(429 뒤 {@link #KR_START_RATE_LIMIT_WAIT}) — 시험이 실제로 기다리지 않게 바꿔 끼웁니다({@link #sleeper(Sleeper)}). */
    interface Sleeper {

        /** 실제로 기다림(운영). */
        Sleeper REAL = duration -> Thread.sleep(duration.toMillis());

        void sleep(Duration duration) throws InterruptedException;
    }

    private volatile Sleeper sleeper = Sleeper.REAL;

    /** 시험용 — 출발 재시도 전 기다림을 바꿔 끼움(시계를 옮기는 가짜 등 — 시험은 실제로 기다리지 않음). */
    void sleeper(Sleeper sleeper) {
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    /**
     * 한국 네 계좌 출발({@link KrStartPipeline})의 Claude 계좌 몫(2단계 명세 §4-8·K28·§9 'E2 — 출발 갈고리의 기한', E2b) — 한국 결정 문맥이 없으면
     * (미국만 둔 시험 생성자) null이고, 출발 파이프라인은 그 계좌를 '아직 없음'으로 둡니다.
     *
     * <p>계획: 정기 결정과 같은 조립의 출발 패킷(INITIAL — 그 실행의 관측치와 읽은 순간 = 게이트 ③이 본 규칙 계좌 입력의 읽은 순간, 그래서 S 밤 판이고
     * {@code asOfMismatch}가 없음)으로 Claude를 부르고(정기 작업 — 하루 상한까지), 통과 주문은 S+1 시가({@code NEXT_OPEN}) 대기 주문, 거절 주문은
     * 사유와 함께 계획합니다(쓰기는 파이프라인이 네 계좌 함께 한 트랜잭션으로 — 결정 행 INITIAL·{@code prices_final=false}·응답에 설정 출발일·
     * {@code postponed}·자료 게이트). 통과 주문이 없으면 현금만 든 채 출발합니다(미국 시작과 같음).
     *
     * <p><b>실패</b>({@link KrStartPipeline.Plan#failed} — 어느 계좌에도 쓰지 않고 그 세션 출발을 다음 KR 거래일로 미룸, 그 세션은 다시 계획하지 않음):
     * 하루 상한(정기 작업 몫까지 다 씀) · API 오류는 같은 계획 안에서 한 번 더(첫 호출의 패킷 그대로 — {@link ClaudeDecisionPipeline#again}) 부른 뒤에도
     * — 429({@value #RATE_LIMIT_KIND})면 {@link #KR_START_RATE_LIMIT_WAIT} 기다린 뒤에, 그 기다림 뒤에도 최소 대기 한도와 (기다린 뒤 KST 날짜의) 하루
     * 상한이 남을 때만(아니면 기다리지 않고 바로 실패), 그 밖의 API 오류는 바로(사용자 결정 w12). 기다리는 동안 결정 작업 잠금을 쥐고, 기다림이 끊기면(종료) 다시 부르지 않고 실패 ·
     * 거절·형식 오류(같은 입력이면 같은 답이라 다시 부르지 않음) ·
     * <b>기한</b> — 호출마다 대기 한도를 min(설정 대기 한도, 출발 기한 − 지금)으로 묶고(초 단위 내림), 기한까지 최소 대기 한도
     * {@value #KR_START_MIN_CALL_SECONDS}초가 남지 않았으면 부르지 않습니다 — 둘 다 요청을 보내기 직전(패킷 조립·호출 한 번 잡기 뒤)에 잼
     * ({@link ClaudeDecisionPipeline.CallWindow})(사용자 결정 w12 — 예전에는 1초. 기한을 넘겨 끝난 계획은 쓰기 트랜잭션이
     * 다시 막음 — 마지막 방어선) · 응답을 받은 뒤 검증 예외. 실패의 사유는 작업 기록(출발 미룸)에 남고, 과금된 호출은 그날
     * 사용량에 셉니다.
     *
     * <p><b>수동 출발 단추</b>({@code run/initial-decision?market=KR} — F1, 계획의 {@code scheduled=false}): 같은 계획이되 호출 문턱이 수동 호출의
     * 상한 − 정기 작업 몫 예약입니다(2단계 명세 §4-10·§9 'E2b 메모' — 그 단추는 수동 문턱을 씀). 문턱에 막힌 문구도 수동 호출의 것입니다.
     */
    KrStartPipeline.Leg krStartLeg() {
        ClaudeDecisionPipeline base = pipelines.get(KrPaperMarket.INSTANCE.claudeBook());
        if (base == null || base.market() != KrPaperMarket.INSTANCE) {
            return null;
        }
        return new KrStartPipeline.Leg() {
            @Override
            public String book() {
                return KrPaperMarket.INSTANCE.claudeBook();
            }

            @Override
            public boolean charges() {
                return true;
            }

            @Override
            public KrStartPipeline.Plan plan(MarketRun run, LocalDate session, Instant deadline,
                                             KrDecisionGates.Checked gates) {
                return plan(run, session, deadline, gates, true);
            }

            @Override
            public KrStartPipeline.Plan plan(MarketRun run, LocalDate session, Instant deadline,
                                             KrDecisionGates.Checked gates, boolean scheduled) {
                try {
                    return krStartPlan(base, run, session, deadline, gates, scheduled);
                } catch (RuntimeException e) {
                    log.warn("한국 Claude 계좌 출발 계획 실패({}): {}", session, e.toString());
                    return KrStartPipeline.Plan.failed(book(), startFailure(e));
                }
            }
        };
    }

    /**
     * 한국 Claude 계좌2 출발 결과.
     *
     * @param decision 계좌2 출발 결정 행
     * @param restart  출발일 종가 사후 체결({@link StartCloseRestart}) — 통과 주문이 없으면 null
     */
    public record KrClaude2Started(Decision decision, StartCloseRestart.Result restart) {
    }

    /**
     * 한국 Claude 계좌2 출발(사용자 결정 2026-11-02 — 미국 계좌2처럼 한국에도 계좌2, 계좌1과 같은 출발일 S 종가로 시작). 순서:
     *
     * <ol>
     *   <li>계좌2 행이 없으면 만듦(시작 전·출발 현금 = 계좌1과 같은 금액).</li>
     *   <li>계좌1의 출발 결정(INITIAL, 기준 거래일 S = 계좌1 출발일)이 보낸 패킷에서 계좌 몫만 바꾼 패킷({@link KrClaude2Start})으로 Claude를 한 번
     *       부름 — 시스템 프롬프트는 계좌2의 것(지금 프레임 판 + 투자 성향 절), 수동 호출 문턱(하루 상한 − 정기 작업 몫).</li>
     *   <li>검증은 출발 결정 규칙(출발 현금, 그 패킷의 12_hardRules, 관측치 = 지금 한국 관측치 — S 밤 판이어야 함).</li>
     *   <li>한 트랜잭션: 결정 행·통과 주문(대기) → 계좌2 운용(출발일 S) → 출발일 종가 사후 체결({@link PaperAdminService#restartAtStartClose}).
     *       사후 체결이 거절되면(종가 없음 등) 전부 되돌립니다(과금된 호출은 사용량에만 남음).</li>
     * </ol>
     *
     * <p>가격 출처({@code priceSource} — {@link StartCloseRestart#KR_SOURCES}, null이면 금융위): 금융위면 출발일 금융위 확정 시세가 들어온 뒤에만
     * 부르고, 토스면(사용자 결정 2026-11-02) 그 검사 없이 지금 한국 관측치(S 밤 판)의 출발일 종가로 체결합니다 — 출발 패킷의 체결 문장도 그 출처로.
     *
     * @throws InvalidRequestException 확인 문구 다름·모르는 출처·계좌1이 출발 전·계좌2가 이미 시작함·(금융위) 출발일 확정 시세가 아직 없음·관측치가 S
     *                                 판이 아님·호출 상한·호출 실패
     */
    public KrClaude2Started startKrClaude2(String confirm) {
        return startKrClaude2(confirm, null);
    }

    /** {@link #startKrClaude2(String)}의 가격 출처를 정해서. */
    public KrClaude2Started startKrClaude2(String confirm, String priceSource) {
        requireReady();
        if (!PaperBooks.KR_CLAUDE2.equals(confirm)) {
            throw new InvalidRequestException("한국 Claude 계좌2를 출발시키려면 확인 문구로 " + PaperBooks.KR_CLAUDE2 + "를 그대로 입력하세요.");
        }
        String priceFrom = priceSource == null ? StartCloseRestart.SOURCE_FSC : priceSource;
        if (!StartCloseRestart.KR_SOURCES.contains(priceFrom)) {
            throw new InvalidRequestException("가격 출처는 " + StartCloseRestart.KR_SOURCES + " 가운데 하나입니다: " + Params.echo(priceSource));
        }
        boolean toss = StartCloseRestart.SOURCE_TOSS.equals(priceFrom);
        ClaudeDecisionPipeline base = pipelines.get(PaperBooks.KR_CLAUDE2);
        if (base == null || base.market() != KrPaperMarket.INSTANCE) {
            throw new IllegalStateException("한국 Claude 계좌2 결정 문맥이 없습니다");
        }
        if (!initialCall.tryLock()) {
            throw new TooManyRequestsException("다른 Claude 호출(미리보기·시작)이 진행 중입니다 — 끝난 뒤 다시 누르세요.",
                    BUSY_RETRY);
        }
        try {
            MarketRun run = new PaperMarkets(store, reader).open(KrPaperMarket.INSTANCE);
            Book first = claudeBook(PaperBooks.KR_CLAUDE);
            if (!PaperBooks.ACTIVE.equals(first.status()) || first.startedOn() == null) {
                throw new InvalidRequestException("한국 Claude 계좌1이 운용 중(출발함)이어야 합니다 — 상태 " + first.status());
            }
            LocalDate start = first.startedOn();
            Decision source = store.decisionFor(PaperBooks.KR_CLAUDE, start, RuleBookService.INITIAL)
                    .filter(d -> "OK".equals(d.status()) || "NO_TRADE".equals(d.status()))
                    .orElseThrow(() -> new InvalidRequestException("한국 Claude 계좌1의 출발 결정(" + start + ")을 찾지 못했습니다"));
            PaperMarketData.FscLatest fsc = reader.quietly(marketData::fscLatest);
            if (!toss && (fsc == null || fsc.stocks() == null || fsc.stocks().isBefore(start) || fsc.etfs() == null
                    || fsc.etfs().isBefore(start))) {
                throw new InvalidRequestException(start + " 금융위 확정 시세가 아직 없습니다(주식 " + (fsc == null ? null : fsc.stocks())
                        + " · ETF " + (fsc == null ? null : fsc.etfs()) + " — 다음 영업일 13시 뒤 공개) — Claude를 부르지 않았습니다");
            }
            Optional<Quotes> quotes = reader.quietly(() -> marketData.quotes(run));
            LocalDate barDate = quotes == null ? null : quotes.map(Quotes::modalBarDate).orElse(null);
            if (!start.equals(barDate)) {
                throw new InvalidRequestException("지금 한국 관측치가 출발일(" + start + ") 판이 아닙니다(봉 " + barDate + ") — 검증 기준 가격이 달라 "
                        + "Claude를 부르지 않았습니다");
            }
            double cash = first.initialCash();
            ledger.exclusively(() -> store.atomically(() -> {
                store.insertBookIfAbsent(new Book(PaperBooks.KR_CLAUDE2, PaperBooks.KIND_CLAUDE, PaperBooks.KR_CLAUDE2_LABEL, cash,
                        null, PaperBooks.NOT_STARTED, null, Book.MARKET_KR, Book.CURRENCY_KRW));
                if (store.state(PaperBooks.KR_CLAUDE2).isEmpty()) {
                    store.upsertState(new BookState(PaperBooks.KR_CLAUDE2, cash, cash, 0, 0, null, null, null, null));
                }
                return null;
            }));
            Book book = claudeBook(PaperBooks.KR_CLAUDE2);
            requireNotStarted(book);
            if (store.decisionFor(PaperBooks.KR_CLAUDE2, start, RuleBookService.INITIAL).isPresent()) {
                throw new InvalidRequestException("한국 Claude 계좌2의 출발 결정이 이미 있습니다");
            }
            BookState state = store.state(PaperBooks.KR_CLAUDE2).orElseThrow();
            SettingsRow row = run.settingsRow().orElseGet(this::settingsRow);
            ClaudeSettings claude = ClaudeSettings.from(row.body());
            LocalDate today = Kst.today(clock);
            ClaudeDecisionPipeline pipeline = base.bind(run);
            PacketBuilder.Packet packet = KrClaude2Start.packet(source, start, toss, mapper);
            Attempt attempt = pipeline.callsLeft(today, claude, false) <= 0 ? null
                    : pipeline.attemptWithPacket(packet, row, claude, today, false);
            if (attempt == null) {
                throw new InvalidRequestException(capMessage(claude, today, false));
            }
            if (!attempt.succeeded()) {
                throw new InvalidRequestException("한국 Claude 계좌2 출발 호출 실패(" + statusLabel(attempt.status()) + "): "
                        + clip(attempt.error(), 400));
            }
            // 신선도는 계좌1 출발 결정 순간으로(입력 동결 — QA-165): 그 결정이 본 S 밤 관측치를 지금 시각으로 세면 주말을 넘긴 출발이 모두 거절됨.
            Plan plan = pipeline.plan(start, RuleBookService.INITIAL, true, attempt, cashOnly(state.cash()), row, claude,
                    quotes, Set.of(), Map.of(), 0, source.decidedAt());
            ObjectNode response = plan.response();
            response.put("packetFromDecision", source.id());
            response.put("startNote", "한국 Claude 계좌1 출발 결정 " + source.id() + "의 패킷(계좌 몫만 바꿈)으로 출발 — 통과 주문은 출발일 "
                    + start + (toss ? " 토스 종가" : " 금융위 확정 종가") + "로 사후 체결(사용자 결정 2026-11-02)");
            Decision row2 = pipeline.decisionRow(0, start, RuleBookService.INITIAL, plan.status(), row, claude, attempt,
                    plan.target(), response, null, true);
            KrClaude2Started started = ledger.exclusively(() -> store.atomically(() -> {
                long id = store.insertDecisionIfAbsent(row2).orElseThrow(() -> new InvalidRequestException(
                        "한국 Claude 계좌2의 출발 결정이 그사이 생겼습니다"));
                pipeline.insertOrders(id, start, plan, PaperBooks.ORDER_PENDING);
                pipeline.recordFrame(id, attempt);
                store.updateBookStatus(PaperBooks.KR_CLAUDE2, PaperBooks.ACTIVE);
                store.updateBookStartedOn(PaperBooks.KR_CLAUDE2, start);
                StartCloseRestart.Result restart = plan.accepted() > 0
                        ? admin.restartAtStartClose(PaperBooks.KR_CLAUDE2, PaperBooks.KR_CLAUDE2, priceFrom) : null;
                return new KrClaude2Started(store.decision(id).orElseThrow(), restart);
            }));
            log.info("한국 Claude 계좌2 출발: 결정 {} {} — 통과 {} · 거절 {}", started.decision().id(), plan.status(), plan.accepted(),
                    plan.verdicts().size() - plan.accepted());
            return started;
        } finally {
            initialCall.unlock();
        }
    }

    /** 출발 계획 실패의 사유(예외). */
    private static String startFailure(RuntimeException e) {
        return "Claude 계좌 출발 계획 실패 — " + e.getClass().getSimpleName() + " " + clip(e.getMessage(), 400);
    }

    /** 출발 계획의 과금 호출 기록({@link KrStartPipeline.Plan#calls}) — 호출이 없으면 null. */
    private static Map<String, Object> callsView(List<Map<String, Object>> trace) {
        if (trace.isEmpty()) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls", trace.size());
        out.put("attempts", List.copyOf(trace));
        out.put("isEstimated", true);
        return out;
    }

    /**
     * 최소 대기 한도(w12)가 남지 않아 부르지 않은 출발 계획 실패 — 기한 직전 몇 초로 부르는 호출은 거의 늘 시간 초과라 부르지 않고 그 세션을 미룸
     * (재시도도 같음 — {@code previous}가 있으면 '다시 부르지 않음'과 첫 호출의 상태).
     */
    private static KrStartPipeline.Plan tooLateToCall(String book, Instant deadline, long left, Attempt previous,
                                                      List<Map<String, Object>> trace) {
        return KrStartPipeline.Plan.failed(book, "출발 기한(" + Kst.stamp(deadline) + ")까지 " + Math.max(0, left)
                + "초 — 최소 대기 한도 " + KR_START_MIN_CALL_SECONDS + "초보다 짧아 Claude를 "
                + (previous == null ? "부르지 않음" : "다시 부르지 않음(첫 호출 " + statusLabel(previous.status()) + ")"))
                .withCalls(callsView(trace));
    }

    /**
     * @param scheduled 정기 출발(하루 상한까지)이면 참, 수동 출발 단추(상한 − 정기 작업 몫 예약까지)면 거짓
     */
    private KrStartPipeline.Plan krStartPlan(ClaudeDecisionPipeline base, MarketRun run, LocalDate session,
                                             Instant deadline, KrDecisionGates.Checked gates, boolean scheduled) {
        requireReady();
        ClaudeDecisionPipeline pipeline = base.bind(run);
        String book = run.claudeBook();
        Book current = claudeBook(run);
        if (!PaperBooks.NOT_STARTED.equals(current.status())) {
            throw new IllegalStateException("한국 Claude 계좌가 시작 전이 아닙니다(상태 " + current.status() + ")");
        }
        BookState state = store.state(book).orElseThrow(() -> new IllegalStateException(
                "한국 Claude 계좌 상태(paper_book_state)가 없습니다 — 한국 초기화를 다시 누르세요"));
        SettingsRow row = run.settingsRow().orElseThrow(() -> new IllegalStateException(
                "설정 행이 없습니다 — 한국 초기화를 다시 누르세요"));
        ClaudeSettings claude = ClaudeSettings.from(row.body());
        KrDecisionGates.Inputs inputs = gates.inputs();
        // 읽은 순간 = 게이트 ③과 규칙 계좌 출발이 쓴 그 읽기의 순간(같은 실행의 지금) — 출발 패킷도 그 순간 뒤에 수집된 값을 쓰지 않음(K28 'S 밤 판').
        Instant readAt = inputs.rules() != null ? inputs.rules().readAt() : clock.instant();
        ClaudeDecisionPipeline.Observed observed = new ClaudeDecisionPipeline.Observed(inputs.quotes(), readAt,
                gates.views());
        Attempt attempt = null;
        int calls = 0;
        boolean waited = false;   // 429 뒤 기다린 재시도(w12) — 실패 사유 문구에만
        // 호출마다의 사용(작업 기록용 — 결정 행 없이 끝나도 과금된 호출을 셀 수 있게, §4-10).
        List<Map<String, Object>> trace = new ArrayList<>();
        // 최소 대기 한도(w12)·대기 한도는 요청을 보내기 직전에 잼(파이프라인 — 패킷 조립 뒤, 묶음 E 3차 리뷰).
        ClaudeDecisionPipeline.CallWindow window = new ClaudeDecisionPipeline.CallWindow(deadline, KR_START_MIN_CALL_SECONDS);
        while (true) {
            long left = window.secondsLeft(clock);
            if (left < KR_START_MIN_CALL_SECONDS) {
                // 이미 짧으면 패킷도 만들지 않음(아래 호출 창이 요청 직전에 다시 봄).
                return tooLateToCall(book, deadline, left, attempt, trace);
            }
            LocalDate today = Kst.today(clock);
            // 재시도는 첫 호출의 패킷 그대로(읽은 순간의 판 — 첫 호출 동안 다시 쓰인 저장본이 빠지지 않게, 묶음 E 리뷰).
            Attempt next;
            try {
                next = pipeline.callsLeft(today, claude, scheduled) <= 0 ? null
                        : attempt == null
                        ? pipeline.attempt(session, RuleBookService.INITIAL, true, row, claude, today, scheduled, observed, window)
                        : pipeline.again(attempt, row, claude, today, scheduled, window);
            } catch (ClaudeDecisionPipeline.WindowClosed closed) {
                return tooLateToCall(book, deadline, closed.secondsLeft(), attempt, trace);
            }
            if (next == null) {
                return KrStartPipeline.Plan.failed(book, capMessage(claude, today, scheduled)
                        + (calls == 0 ? "" : "(첫 호출 " + statusLabel(attempt.status()) + " 뒤 재시도)"))
                        .withCalls(callsView(trace));
            }
            attempt = next;
            calls++;
            trace.add(pipeline.callView(attempt));
            if (attempt.succeeded() || !STATUS_API_ERROR.equals(attempt.status()) || calls >= KR_START_CALLS) {
                break;
            }
            if (RATE_LIMIT_KIND.equals(attempt.result().errorKind())) {
                // 429(w12): 기다린 뒤 한 번만 — 기다린 뒤에도 최소 대기 한도가 남을 때만(아니면 잠금을 쥔 채 기다리지 않고 바로 실패).
                long leftNow = window.secondsLeft(clock);
                long waitSeconds = KR_START_RATE_LIMIT_WAIT.getSeconds();
                if (leftNow < waitSeconds + KR_START_MIN_CALL_SECONDS) {
                    log.warn("한국 Claude 계좌 출발 호출 429 — 기한까지 {}초라 {}초 기다린 재시도를 하지 않습니다({}): {}", Math.max(0, leftNow),
                            waitSeconds, session, attempt.error());
                    return KrStartPipeline.Plan.failed(book, "Claude 출발 호출 실패(" + statusLabel(attempt.status())
                            + " — 429 속도 제한, 출발 기한(" + Kst.stamp(deadline) + ")까지 " + Math.max(0, leftNow) + "초라 " + waitSeconds
                            + "초 기다린 뒤 최소 대기 한도 " + KR_START_MIN_CALL_SECONDS + "초가 남지 않아 다시 부르지 않음): "
                            + clip(attempt.error(), 400)).withCalls(callsView(trace));
                }
                // 하루 상한(정기 작업 몫)도 기다리기 전에 — 그 429가 마지막 자리를 썼으면 기다려 봐야 상한 문구로 끝남. 창이 KST 자정을 넘으므로
                // 기다린 뒤의 날짜로 봄(23:59:3x의 429는 기다린 뒤 새 날 상한으로 부를 수 있음). 기다린 뒤에는 루프 맨 앞이 다시 봄.
                LocalDate afterWait = LocalDate.ofInstant(clock.instant().plus(KR_START_RATE_LIMIT_WAIT), Kst.ZONE);
                if (pipeline.callsLeft(afterWait, claude, scheduled) <= 0) {
                    log.warn("한국 Claude 계좌 출발 호출 429 — 하루 상한이 남지 않아 {}초 기다린 재시도를 하지 않습니다({}): {}", waitSeconds,
                            session, attempt.error());
                    return KrStartPipeline.Plan.failed(book, capMessage(claude, afterWait, scheduled)
                            + "(첫 호출 " + statusLabel(attempt.status()) + " 뒤 재시도)").withCalls(callsView(trace));
                }
                log.warn("한국 Claude 계좌 출발 호출 429 — {}초 기다린 뒤 한 번 더 부릅니다({}): {}", waitSeconds, session, attempt.error());
                try {
                    sleeper.sleep(KR_START_RATE_LIMIT_WAIT);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return KrStartPipeline.Plan.failed(book, "Claude 출발 호출 실패(" + statusLabel(attempt.status())
                            + " — 429 뒤 재시도를 기다리다 끊겨 다시 부르지 않음): " + clip(attempt.error(), 400))
                            .withCalls(callsView(trace));
                }
                waited = true;
                continue;   // 기다린 뒤 지금 시각으로 최소 대기 한도·대기 한도를 다시 셈(위)
            }
            log.warn("한국 Claude 계좌 출발 호출 {} — 한 번 더 부릅니다({}): {}", attempt.status(), session, attempt.error());
        }
        if (!attempt.succeeded()) {
            log.warn("한국 Claude 계좌 출발 호출 실패({}, {}회): {} — 네 계좌 모두 출발을 미룹니다", session, calls, attempt.error());
            String retried = calls <= 1 ? ""
                    : waited ? ", 429 뒤 " + KR_START_RATE_LIMIT_WAIT.getSeconds() + "초 기다린 재시도 1회 뒤" : ", 재시도 1회 뒤";
            return KrStartPipeline.Plan.failed(book, "Claude 출발 호출 실패(" + statusLabel(attempt.status()) + retried + "): "
                    + clip(attempt.error(), 400)).withCalls(callsView(trace));
        }
        try {
            return krStartPlanned(pipeline, session, book, state, row, claude, inputs, gates, attempt, calls)
                    .withCalls(callsView(trace));
        } catch (RuntimeException e) {
            // 응답을 받은 뒤의 검증 예외도 실패(과금된 응답은 행으로 남기지 않음) — 호출 기록은 실어 보냄.
            log.warn("한국 Claude 계좌 출발 계획 실패({}): {}", session, e.toString());
            return KrStartPipeline.Plan.failed(book, startFailure(e)).withCalls(callsView(trace));
        }
    }

    /** 받은 응답으로 출발 결정·주문을 계획(검증 — 그 실행의 관측치·출발 현금). */
    private KrStartPipeline.Plan krStartPlanned(ClaudeDecisionPipeline pipeline, LocalDate session, String book,
                                                BookState state, SettingsRow row, ClaudeSettings claude,
                                                KrDecisionGates.Inputs inputs, KrDecisionGates.Checked gates,
                                                Attempt attempt, int calls) {
        Plan plan = pipeline.plan(session, RuleBookService.INITIAL, true, attempt, cashOnly(state.cash()), row, claude,
                inputs.quotes(), Set.of(), Map.of());
        ObjectNode response = plan.response();
        response.put("configuredStartDate", String.valueOf(config.krStartDate()));
        response.put("postponed", !session.equals(config.krStartDate()));
        response.put("startCalls", calls);
        response.set("gates", mapper.valueToTree(gates.views()));
        Decision decision = pipeline.decisionRow(0, session, RuleBookService.INITIAL, plan.status(), row, claude,
                attempt, plan.target(), response, null, false, calls - 1);
        List<PaperStore.Order> orders = pipeline.orderRows(0, session, plan, PaperBooks.ORDER_PENDING);
        log.info("한국 Claude 계좌 출발 계획 {}: {} — 통과 {} · 거절 {}(호출 {}회)", session, plan.status(), plan.accepted(),
                plan.verdicts().size() - plan.accepted(), calls);
        // 출발 결정도 그 호출이 쓴 프레임을 남깁니다(ADR 0057 단계 3 — 스위치가 꺼진 호출이면 아무것도 하지 않음).
        return KrStartPipeline.Plan.of(book, decision, orders).withAfterInsert(id -> pipeline.recordFrame(id, attempt));
    }

    /**
     * 초기 결정 미리보기 — 시작과 같은 초기 패킷으로 Claude를 부르고 검증까지 하지만 <b>장부·결정·주문 표에 쓰지 않습니다</b>.
     * 남기는 것은 셋입니다: 사용량(호출 수·토큰), 출발일 기관 선정(없을 때만 — 시작과 같은 조건(수집 완료)으로. 선정은 기준일마다
     * 한 번이라 시작이 만들 것과 같은 행이고, 선정 없이 부르면 트랙레코드·13F 섹션이 빈 패킷에 비용을 쓰게 됩니다), 제안 종목의 출발일
     * 종가(없을 때만 얼림 — {@link PaperAdminService#startClose}. 얼린 값은 거래일마다 처음 값이 남아 시작의 사후 체결도 같은 값을
     * 씁니다).
     *
     * @return {@code {ok, preview:true, book, asOfTradingDate, model, effort, status, error, packet, packetHash,
     *         responseRaw, response, validation, exposureMismatch, usage, note}} — 실패면 {@code response}·
     *         {@code validation}이 null
     * @throws InvalidRequestException 시작과 같은 조건(호출 실패는 예외가 아니라 status·error로)
     * @throws TooManyRequestsException 다른 미리보기·시작이 진행 중
     */
    public Map<String, Object> preview() {
        if (!initialCall.tryLock()) {
            throw new TooManyRequestsException("다른 Claude 호출(미리보기·시작)이 진행 중입니다 — 끝난 뒤 다시 누르세요.",
                    BUSY_RETRY);
        }
        try {
            Prepared prepared = prepareInitial();
            ClaudeDecisionPipeline pipeline = pipeline(US);
            // 미국 시작·미리보기는 수동 호출입니다(정기 작업 몫을 남긴 문턱 — 2단계 명세 §4-10).
            Attempt attempt = pipeline.attempt(prepared.start(), RuleBookService.INITIAL, true, prepared.row(),
                    prepared.claude(), prepared.today(), false);
            if (attempt == null) {
                throw new InvalidRequestException(capMessage(prepared.claude(), prepared.today(), false));
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("preview", true);
            out.put("book", US.claudeBook());
            out.put("asOfTradingDate", prepared.start().toString());
            out.put("model", attempt.model());
            out.put("effort", attempt.effort());
            out.put("packet", attempt.packet().body());
            out.put("packetHash", attempt.packet().sha256());
            out.put("responseRaw", attempt.result().text());
            out.put("usage", usageView(attempt));
            if (!attempt.succeeded()) {
                out.put("status", attempt.status());
                out.put("error", attempt.error());
                out.put("response", null);
                out.put("validation", null);
                out.put("exposureMismatch", null);
            } else {
                BookState state = store.state(US.claudeBook()).orElse(null);
                LedgerView view = cashOnly(state == null ? prepared.book().initialCash() : state.cash());
                Set<String> universe = initialUniverse(attempt);   // 얼리기 전에(시작과 같음)
                Plan plan = pipeline.plan(prepared.start(), RuleBookService.INITIAL, true, attempt, view,
                        prepared.row(), prepared.claude(), Optional.empty(), universe, startCloses(attempt, universe));
                out.put("status", plan.status());
                out.put("error", null);
                out.put("response", plan.response());
                out.put("validation", plan.response().get("validation"));
                out.put("exposureMismatch", plan.mismatch());
            }
            out.put("note", PREVIEW_NOTE);
            return out;
        } finally {
            initialCall.unlock();
        }
    }

    /** 시작·미리보기에 필요한 것(검사·설정·선정). */
    private record Prepared(LocalDate start, Book book, SettingsRow row, ClaudeSettings claude, LocalDate today) {
    }

    private Prepared prepareInitial() {
        requireReady();
        Instant now = clock.instant();
        Book book = claudeBook(US);
        requireNotStarted(book);
        LocalDate start = config.startDate();
        if (now.isBefore(US.calendar().closeInstant(start).plus(PaperMarketData.FINAL_DELAY))) {
            throw new InvalidRequestException(start + " 장 마감 15분 뒤부터 시작할 수 있습니다(그날 종가로 사후 체결).");
        }
        SettingsRow row = settingsRow();
        ClaudeSettings claude = ClaudeSettings.from(row.body());
        LocalDate today = Kst.today(clock);
        if (pipeline(US).callsLeft(today, claude, false) <= 0) {
            throw new InvalidRequestException(capMessage(claude, today, false));
        }
        ensureStartSelection(start, row);
        return new Prepared(start, book, row, claude, today);
    }

    /**
     * 출발일 선정 — 이미 있으면 그대로, 없으면 규칙 책 시작과 같은 조건(13F 30분기 수집 완료)으로 만들어 남깁니다. 선정은 두 책이
     * 함께 쓰는 한 행이라, 덜 모인 자료로 먼저 굳히면 규칙 책도 그 선정으로 시작하게 됩니다(같은 이유로 규칙 책 시작도 수집이 끝나야
     * 함 — {@code RuleBookService.requireCollectionComplete}와 같은 검사).
     */
    private void ensureStartSelection(LocalDate start, SettingsRow row) {
        if (selection.selectionOn(start).filter(s -> s.asOfDate().equals(start)).isPresent()) {
            return;
        }
        Optional<PaperSelectionService.CollectionIndex> index = selection.index();
        if (index.isEmpty()) {
            throw new InvalidRequestException("후보 목록(sec.13f.track_record_index)이 아직 없습니다 — 수집기의 13F 트랙레코드 "
                    + "태스크(sec_13f_track_record)가 돈 뒤에 시작하세요.");
        }
        PaperSelectionService.TrackRecordSettings track = PaperSelectionService.TrackRecordSettings.from(row.body());
        List<PaperSelectionService.Filer> candidates = index.get().filers().stream()
                .filter(f -> track.candidateCiks() == null || track.candidateCiks().contains(f.cik())).toList();
        List<PaperSelectionService.Filer> collecting = candidates.stream().filter(f -> !f.complete()).toList();
        if (!collecting.isEmpty()) {
            throw new InvalidRequestException("수집 중 " + collecting.size() + "곳(후보 " + candidates.size()
                    + "곳) — 13F 30분기 수집이 끝난 뒤 시작하세요. 출발일 선정이 덜 모인 자료로 굳지 않게 합니다.");
        }
        PaperSelectionService.SelectionOutcome outcome = selection.select(start);
        if (outcome.selection() == null) {
            throw new InvalidRequestException("출발일(" + start + ") 기관 선정을 만들지 못했습니다: " + outcome.skippedReason());
        }
    }

    /**
     * 초기 결정의 사후 체결 종가 — 제안된 종목 중 <b>유니버스 안</b>의 종목마다 얼려 둔 출발일 종가({@link PaperAdminService#startClose},
     * 없으면 지금 찾아 얼림). 찾지 못한 종목은 맵에 없고 검증기가 {@code NO_PRICE}로 거절합니다. 유니버스 밖 종목은 얼리지 않습니다 —
     * 얼리면 그 종목이 다음 초기 패킷(미리보기 뒤의 시작)의 유니버스에 들어가고, 검증기는 {@code OUT_OF_UNIVERSE}로 거절합니다.
     */
    private Map<String, PaperMarketData.SourcedClose> startCloses(Attempt attempt, Set<String> universe) {
        Map<String, PaperMarketData.SourcedClose> out = new TreeMap<>();
        for (JsonNode order : Json.array(attempt.parsed(), "orders")) {
            String ticker = Json.asText(order, "ticker");
            if (ticker == null || out.containsKey(ticker) || !universe.contains(ticker)) {
                continue;
            }
            admin.startClose(ticker).ifPresent(close -> out.put(ticker, close));
        }
        return out;
    }


    /**
     * 초기 결정의 검증 유니버스 — 패킷이 Claude에 보인 유니버스({@code 12_hardRules.universe}, 쉼표로 이은 문자열 또는 배열) 그대로.
     * 패킷에 없으면 같은 규칙(관측치 종목 ∪ 이미 얼린 출발일 종가 종목)으로 지금 셉니다. <b>제안 종목의 출발일 종가를 얼리기
     * ({@link #startCloses}) 전에</b> 정해야 합니다 — 얼린 뒤에 세면 방금 얼린 패킷 밖 종목(수집 목록에서 빠졌지만 종가 이력이 남은
     * 종목 등)이 유니버스에 들어가 {@code OUT_OF_UNIVERSE}를 피하고, 관측치가 없어 스탑·매도 체결이 안 되는 보유로 남습니다.
     */
    private Set<String> initialUniverse(Attempt attempt) {
        JsonNode shown = Json.child(Json.child(attempt.packet().body(), PacketBuilder.HARD_RULES), "universe");
        Set<String> out = new TreeSet<>();
        if (shown != null && (shown.isArray() || shown.isString())) {
            List<String> tickers = new ArrayList<>();
            if (shown.isArray()) {
                shown.forEach(t -> tickers.add(t.asString("")));
            } else {
                tickers.addAll(List.of(shown.asString().split(",")));
            }
            for (String t : tickers) {
                if (!t.isBlank()) {
                    out.add(t.strip());
                }
            }
            return out;
        }
        reader.quietly(() -> marketData.quotes(US)).ifPresent(q -> out.addAll(q.bars().keySet()));
        for (StartPrice p : store.startPrices()) {
            if (config.startDate().equals(p.tradingDate())) {
                out.add(p.ticker());
            }
        }
        return out;
    }

    /**
     * 정기 결정에서 가격 없음({@code NO_PRICE})으로 거절할 종목 — 이어 쓴(isStale, 직전 저장본에서 이은) 봉의 종목과 봉이 없는 보유
     * 종목. 패킷({@link PacketBuilder})이 같은 목록을 보일 수 있게 패키지 안에 엽니다(검증기와 다른 계산을 두지 않게).
     *
     * @param quotes      관측치 저장본(없으면 보유 전부가 가격 없음)
     * @param heldTickers 보유 종목. null이면 없음
     */
    static Set<String> noPriceTickers(Optional<Quotes> quotes, Collection<String> heldTickers) {
        Map<String, PaperMarketData.Bar> bars = quotes == null ? Map.of() : quotes.map(Quotes::bars).orElse(Map.of());
        Set<String> out = new TreeSet<>();
        bars.values().stream().filter(PaperMarketData.Bar::stale).forEach(bar -> out.add(bar.ticker()));
        if (heldTickers != null) {
            for (String ticker : heldTickers) {
                if (ticker != null && !bars.containsKey(ticker)) {
                    out.add(ticker);
                }
            }
        }
        return out;
    }

    /**
     * 그날 재량 주문 전부 {@code STALE_INPUT}인가 — 관측치 저장본이 없거나 {@link #STALE_INPUT_AFTER}(24시간)보다 오래됨(설계 §5-4).
     * 패킷도 같은 판정을 보일 수 있게 패키지 안에 엽니다.
     */
    static boolean inputsStale(Optional<Quotes> quotes, Instant now) {
        return quotes == null || quotes.isEmpty() || quotes.get().collectedAt() == null
                || quotes.get().collectedAt().plus(STALE_INPUT_AFTER).isBefore(now);
    }


    static String capMessage(ClaudeSettings claude, LocalDate today) {
        return "일일 호출 상한(" + claude.dailyCallCap() + "회, KST " + today + ")에 닿아 Claude를 부르지 않았습니다"
                + " — 설정 apiDailyCallCap";
    }

    /**
     * 호출 상한 문구 — 정기 작업이면 {@link #capMessage(ClaudeSettings, LocalDate)} 그대로, 수동 호출이면 정기 작업 몫을 남긴 문턱
     * ({@link ClaudeSettings#callLimit}, 2단계 명세 §4-10).
     */
    static String capMessage(ClaudeSettings claude, LocalDate today, boolean scheduled) {
        if (scheduled) {
            return capMessage(claude, today);
        }
        return "일일 호출 상한(" + claude.dailyCallCap() + "회, KST " + today + ") 중 정기 작업 몫 " + claude.scheduledReserve()
                + "회를 남겨 수동 호출은 " + claude.callLimit(false) + "회까지라 Claude를 부르지 않았습니다"
                + " — 설정 apiDailyCallCap·apiScheduledReserve";
    }


    // ------------------------------------------------------------------ 조각
    /**
     * 책의 판 — 리셋하면 결정이 지워지고, 다시 시작하면 출발일(설정의 출발일이라 같음)은 그대로여도 초기 결정이 새 번호로 생깁니다.
     * Claude를 부르기 전과 뒤의 판이 다르면 그사이 초기화·재시작이 있었습니다({@link #persist}).
     */
    private record Generation(LocalDate startedOn, Long initialDecisionId) {
    }

    private Generation generation(Book book) {
        Long initial = book.startedOn() == null ? null : store.decisionFor(book.code(), book.startedOn(),
                RuleBookService.INITIAL).map(Decision::id).orElse(null);
        return new Generation(book.startedOn(), initial);
    }

    /** 그 시장의 Claude 책. 없으면(초기화 전) 400. */
    private Book claudeBook(PaperMarket market) {
        return claudeBook(market.claudeBook());
    }

    /** 그 코드의 Claude 책. 없으면(초기화 전) 400. */
    private Book claudeBook(String code) {
        return store.book(code).orElseThrow(() -> new InvalidRequestException(
                "Claude 계좌가 없습니다 — 먼저 초기화(POST /api/paper/init)를 누르세요."));
    }

    /**
     * 그 시장 기본 Claude 계좌({@link PaperMarket#claudeBook})의 결정 파이프라인(클래스 설명의 시장 문맥 — 열쇠는 계좌 코드). 그 코드의 문맥이
     * 다른 시장 묶음의 것이면 없는 것으로 봅니다.
     */
    private ClaudeDecisionPipeline pipeline(PaperMarket market) {
        return pipeline(market, market.claudeBook());
    }

    /** 그 시장의 Claude 계좌 {@code book}의 결정 파이프라인 — 없거나 다른 시장의 문맥이면 오류. */
    private ClaudeDecisionPipeline pipeline(PaperMarket market, String book) {
        ClaudeDecisionPipeline pipeline = pipelines.get(book);
        if (pipeline == null || pipeline.market() != market.definition()) {
            throw new IllegalArgumentException("Claude 결정 문맥이 없는 시장·계좌입니다: " + market.code() + " " + book);
        }
        return pipeline;
    }

    private static void requireNotStarted(Book book) {
        if (!PaperBooks.NOT_STARTED.equals(book.status())) {
            throw new InvalidRequestException("Claude 계좌는 이미 시작했습니다(상태 " + book.status() + ", 출발 "
                    + book.startedOn() + ") — 다시 시작하려면 그 계좌를 초기화(리셋)한 뒤 누르세요.");
        }
    }

    /** 설정 행(없으면 기본값으로 만듦 — 결정 기록에 설정 버전이 필요). */
    private SettingsRow settingsRow() {
        Optional<SettingsRow> row = store.settings();
        if (row.isPresent()) {
            return row.get();
        }
        settings.ensureInitialized();
        return store.settings().orElseThrow(() -> new IllegalStateException("모의 매매 설정 행을 만들지 못했습니다"));
    }

    private void requireReady() {
        if (!store.ready()) {
            throw new IllegalStateException(PaperQueryService.NOT_READY_MESSAGE);
        }
    }

    static String clip(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "…";
    }
}
