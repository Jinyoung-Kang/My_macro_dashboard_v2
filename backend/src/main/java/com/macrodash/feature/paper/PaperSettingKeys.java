package com.macrodash.feature.paper;

import com.macrodash.analytics.NewsEvents;
import com.macrodash.analytics.SessionWindows;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 화면에서 바꿀 수 있는 설정 키(설계 §4-4, 명세 S1~S3) — 키(설정 본문 안의 점 경로)마다 형·범위·고를 수 있는 값·규칙 책 영향.
 *
 * <p>범위는 읽는 쪽({@link PaperSettings}·{@code RuleSettings}·{@code TrackRecordSettings}·{@code PacketBuilder.Limits}·
 * {@link ClaudeBookService.ClaudeSettings})이 받는 범위 <b>안</b>으로 잡았습니다 — 쓰기 API를 지난 값이 읽을 때 기본값으로 바뀌는 일이
 * 없게. 읽는 쪽보다 좁은 곳(슬리피지 100bp, 스탑 50% 등)은 실험이 뜻을 잃는 값을 막으려는 것입니다.
 *
 * <p><b>규칙 책 영향</b>({@code affectsRules}, S3): 규칙 책(대조군)의 코드가 읽는 키 전부입니다 — 트랙레코드·섞기·배분·스탑·재진입
 * 금지·비중 상한·최소 금액·유니버스 ETF·현금성 종목·슬리피지. 계약이 적은 목록(trackRecord.*·minHolders·rulesMaxNames·trailingStopPct·
 * maxWeight*)과 설계 §4-4의 blend.*에 더해, 규칙 책 계획·장부가 실제로 읽는 나머지 키도 넣었습니다(바꾸면 대조군의 조건이 바뀌는 것은
 * 같아서).
 *
 * <p><b>시장 범위</b>({@link Scope}, 2단계 명세 §4-13 — 설정은 한 행이고 한국 키는 {@code kr.*} 묶음): 키마다 어느 책이 읽는지 —
 * 두 책 공통({@code model}·{@code effort}·{@code apiDailyCallCap}·{@code pricing.*}·{@code frameworkTokenBudget}과 그 뒤 공통 키),
 * 미국 책, 한국 책({@code kr.} 접두어와 같음 — 접두어와 범위가 어긋나면 클래스가 올라오지 않음). {@code affectsRules}는 <b>그 시장</b> 규칙
 * 계좌가 읽는 키이고, 저장 경고({@link #rulesWarning})도 그 시장 규칙 계좌 이름으로 냅니다 — 미국 키만 바꾸면 지금 문장 그대로입니다.
 * 미국 Claude 계좌2만 읽는 키는 {@code claude2.} 묶음이고 시장은 미국입니다({@link Scope#CLAUDE2} — 계좌2 명세 §13-2, 모두 규칙 계좌 영향 없음).
 */
final class PaperSettingKeys {

    private PaperSettingKeys() {
    }

    /** 미국 규칙 책 영향 키를 바꿨을 때의 경고(명세 S3) — 화면의 확인 문구와 같은 문장입니다. */
    static final String RULES_FROZEN_WARNING = "규칙 계좌는 동결된 대조군입니다 — 이 변경은 실험 조건을 바꿉니다";

    /** 한국 규칙 계좌({@code kr_rules}, 2단계 명세 K1) 영향 키를 바꿨을 때의 경고 — 화면 확인 문구와 같은 문장입니다. */
    static final String KR_RULES_FROZEN_WARNING =
            "한국 규칙 계좌(kr_rules)는 동결된 대조군입니다 — 이 변경은 한국 계좌의 실험 조건을 바꿉니다";

    /**
     * 키를 읽는 책(시장 범위). {@link #market}은 화면에 보내는 값({@code paper_books.market}과 같은 US·KR, 두 책 공통이면 null)이고
     * {@link #prefix}는 그 범위 키의 접두어입니다(한국 {@code kr.}, 미국 Claude 계좌2 {@code claude2.} — 미국·공통은 접두어 없음).
     */
    enum Scope {
        SHARED(null, ""), US("US", ""), KR("KR", "kr."), CLAUDE2("US", "claude2.");

        final String market;
        final String prefix;

        Scope(String market, String prefix) {
            this.market = market;
            this.prefix = prefix;
        }

        /**
         * 키 이름으로 정한 기본 범위 — {@code kr.}로 시작하면 한국, {@code claude2.}로 시작하면 미국 Claude 계좌2, 아니면 미국(공통 키는
         * {@link #shared}로 따로 표시).
         */
        static Scope ofKey(String key) {
            return key.startsWith(KR.prefix) ? KR : key.startsWith(CLAUDE2.prefix) ? CLAUDE2 : US;
        }
    }

    /**
     * 값의 형. {@link #wire}는 화면에 보내는 이름(frontend lib/paper.ts settingKind가 읽는 이름). {@code PHRASES}는 낱말·구절 목록
     * (사건 뉴스 키워드 — "rate decision"처럼 공백이 든 항목)이라 화면이 공백으로 나누지 않게 {@code list}와 다른 이름입니다. {@code FEEDS}는
     * 정해진 피드 키({@link Spec#options})만 받는 목록입니다 — 화면에는 {@code list}로 보냅니다(선택지가 있으면 화면이 한 값 고르기로 그림).
     *
     * <p>2단계(C1b, 명세 K38)에 더한 넷 — 모두 저장할 때 정해진 모양으로 맞춰(순서·표기) 같은 값이 다른 글자로 저장되지 않게 합니다:
     * {@code DATE} 날짜 하나({@code "yyyy-MM-dd"}, {@value #DATE_MIN_TEXT}~{@value #DATE_MAX_TEXT}) ·
     * {@code DATE_LIST} 날짜 목록(중복 제거·오름차순) ·
     * {@code DATE_TIME_MAP} 날짜 → 개장·마감 쌍({@code {"2026-11-19": {"open": "10:00", "close": "16:30"}}} — 둘 다 HH:mm, 개장 &lt; 마감,
     * 날짜 오름차순; 명세 §9 묶음 B 리뷰 메모 '수능일 마감 16:30' — 개장만이 아니라 마감도 바뀌는 날이 있어 쌍으로 둠) ·
     * {@code ALIAS_MAP} 한국 종목 코드 → 별칭 목록({@code {"000660": ["하이닉스"]}} — 코드 6자리 영문 대문자·숫자, 별칭은 {@code PHRASES}와 같은
     * 규칙, 코드 오름차순).
     */
    enum Type {
        NUMBER("number"), INTEGER("integer"), BOOLEAN("boolean"), CHOICE("string"), TIME("time"), TICKERS("list"),
        CIKS("list"), PHRASES("phrases"), FEEDS("list"), DATE("date"), DATE_LIST("dates"), DATE_TIME_MAP("dateTimeMap"),
        ALIAS_MAP("aliasMap");

        final String wire;

        Type(String wire) {
            this.wire = wire;
        }
    }

    /**
     * 키 하나.
     *
     * @param key     설정 본문 안의 점 경로(예: {@code trackRecord.windowYears}) — 바뀐 키 목록·이력에도 이 이름
     * @param min     숫자 키의 최솟값(포함). 아니면 null
     * @param max     숫자 키의 최댓값(포함). 아니면 null
     * @param options 고를 수 있는 값(CHOICE — 하나, FEEDS — 여럿). 아니면 빈 목록
     * @param affectsRules 그 시장({@code scope}) 규칙 계좌가 읽는 키 — 바꾸면 그 시장 경고({@link #rulesWarning})
     * @param scope   키를 읽는 책 — 두 책 공통·미국·한국·미국 Claude 계좌2. 한국 범위 ⇔ {@code kr.} 접두어, 계좌2 범위 ⇔ {@code claude2.}
     *                접두어(어긋나면 예외)
     * @throws IllegalStateException 접두어와 범위가 어긋남(한국 키가 아닌데 {@code kr.}로 시작하거나 그 반대 — 계좌2도 같음)
     */
    record Spec(String key, Type type, Double min, Double max, List<String> options, boolean affectsRules,
                String description, Scope scope) {

        Spec {
            options = List.copyOf(options);
            if ((scope == Scope.KR) != key.startsWith(Scope.KR.prefix)
                    || (scope == Scope.CLAUDE2) != key.startsWith(Scope.CLAUDE2.prefix)) {
                throw new IllegalStateException("설정 키의 시장 범위와 접두어가 어긋납니다: " + key + " · " + scope);
            }
        }

        /** 시장 범위를 바꾼 사본(공통 키 표시 — {@link #shared}). */
        Spec withScope(Scope other) {
            return new Spec(key, type, min, max, options, affectsRules, description, other);
        }

        /** 화면에 보내는 모양 {@code {key, type, min, max, affectsRules, market, description, options}}. */
        Map<String, Object> view() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("key", key);
            out.put("type", type.wire);
            out.put("min", min);
            out.put("max", max);
            out.put("affectsRules", affectsRules);
            // 키를 읽는 책 — US·KR, 두 책 공통이면 null. 화면은 affectsRules 경고를 이 시장의 규칙 계좌로 적습니다.
            out.put("market", scope.market);
            out.put("description", description);
            // 선택지는 한 값 고르기(CHOICE)에만 보냅니다 — 화면은 선택지가 있으면 선택 상자 하나로 그려, 여럿을 고르는 피드 목록이
            // 한 값으로 저장됩니다. 피드 키는 설명(description)에 적습니다.
            out.put("options", type != Type.CHOICE || options.isEmpty() ? null : options);
            return out;
        }
    }

    // 만드는 함수의 시장 범위는 키 이름으로(kr. → 한국, 아니면 미국) — 두 책 공통 키는 shared(…)로 감쌉니다.
    private static Spec number(String key, double min, double max, boolean rules, String description) {
        return new Spec(key, Type.NUMBER, min, max, List.of(), rules, description, Scope.ofKey(key));
    }

    private static Spec integer(String key, int min, int max, boolean rules, String description) {
        return new Spec(key, Type.INTEGER, (double) min, (double) max, List.of(), rules, description, Scope.ofKey(key));
    }

    private static Spec choice(String key, List<String> options, boolean rules, String description) {
        return new Spec(key, Type.CHOICE, null, null, options, rules, description, Scope.ofKey(key));
    }

    private static Spec of(String key, Type type, boolean rules, String description) {
        return new Spec(key, type, null, null, List.of(), rules, description, Scope.ofKey(key));
    }

    /** 두 책 공통 키(명세 §4-13 공유 키) — 규칙 계좌 영향이 없는 키만 받습니다(어느 시장의 대조군인지 정할 수 없어서). */
    private static Spec shared(Spec spec) {
        if (spec.affectsRules()) {
            throw new IllegalStateException("두 책 공통 키는 규칙 계좌 영향이 없어야 합니다: " + spec.key());
        }
        return spec.withScope(Scope.SHARED);
    }

    // ------------------------------------------------------------------ 한국 키의 저장 규칙(C1b — 형·범위 검사 뒤 policy)
    /** 수집기가 늘 받는 한국 ETF(수집기 {@code kr_paper.KR_SCOPE_ETFS}와 같은 목록·순서 — {@code KrSettingsParityTest}). */
    static final List<String> KR_SCOPE_ETFS = List.of("069500", "153130");
    /**
     * 장 시간 변경일에 받는 개장 시각 — 수집기가 싣는 1분봉 개장 봉 라벨({@code kr_paper.KR_OPEN_PROBE_LABELS} 09:01·10:01 = 개장 + 1분,
     * 계약 1 — {@code KrSettingsParityTest})뿐이라 다른 개장 시각은 받을 봉이 없습니다(수집기 계약을 함께 바꿔야 함).
     */
    static final List<String> KR_OVERRIDE_OPENS = List.of("09:00", "10:00");
    /**
     * 장 시간 변경일에 받는 마감 시각 — 수집기 {@code kr_paper_timed}가 마감 단일가 봉(마감·마감 + 1분 라벨 {@code KR_TIMED_CLOSE_LABELS})을 싣는
     * 두 마감뿐입니다. 가장 늦은 16:30은 받는 끝 16:36·다시 받는 시각 16:40(= 마감 + 10분)이 덮습니다({@code KrSettingsParityTest}). 예전에는 20:00(통합
     * 세션 마감)까지, QA-174 수정 뒤에는 16:30 이하 범위로 받아 그 사이 마감(16:00 등)은 받을 마감 봉이 없었습니다(사용자 결정 2026-11-04 — 개장처럼
     * 정확한 목록).
     */
    static final List<String> KR_OVERRIDE_CLOSES = List.of("15:30", "16:30");

    /** 화면에 보이는 순서이기도 합니다(점 경로의 첫 마디로 묶음). */
    static final List<Spec> ALL = List.of(
            shared(choice("model", ClaudeBookService.MODELS, false,
                    "Claude 계좌 모델(D5) — 거절·오류 때 다른 모델로 자동 전환하지 않음")),
            shared(choice("effort", ClaudeBookService.EFFORTS, false, "Claude 계좌 effort(C2 기본 high)")),
            // 장중 판단만의 effort(ADR 0031 — 사용자 결정 2026-11-06 '결정·복기는 high, 장중 판단만 medium'). 기본 본문에 넣지 않음 — 없으면 effort를 따름.
            shared(choice(IntradayPolicy.EFFORT, ClaudeBookService.EFFORTS, false,
                    "장중 판단 호출만의 effort(두 시장 공통) — 결정·재시도·주간 복기·프레임 제안은 effort. 설정 행에 없으면 effort를 따름")),
            shared(integer("apiDailyCallCap", 0, ClaudeBookService.MAX_DAILY_CALL_CAP, false,
                    "하루(KST) Claude 호출 상한(D18) — 정기·수동 결정·재시도·미리보기·시작을 모두 셈. 0이면 부르지 않음")),
            shared(integer("apiScheduledReserve", 0, ClaudeBookService.MAX_DAILY_CALL_CAP, false,
                    "정기 작업 몫 예약(2단계 K18, 두 시장 공통) — 수동 호출(미리보기·프레임 제안·수동 실행)은 그날 호출이 상한 − 예약 "
                            + "미만일 때만, 정기 작업(정기 결정·재시도·한국 출발·정기 복기)은 상한까지. 기본 7, claude.figureCheck를 켜면 "
                            + "9 권장. 예약이 상한 이상이면 수동 호출은 늘 막힘")),
            of("decisionTimeKst", Type.TIME, false, "결정 시각(KST, HH:mm) — 미국 세션 다음 날 이 시각부터 그 거래일 결정(C1)"),
            of("decisionDeadlineKst", Type.TIME, false,
                    "확정 종가를 기다리는 기한(KST, HH:mm) — 지나면 있는 값으로 진행하고 pricesFinal=false"),
            number("slippageBp", 0, 100, true, "체결 슬리피지(bp) — 미국 계좌 공통(D9, Claude 계좌2 포함 — 시점과 무관)"),
            // 미국 체결 비용(ADR 0030) — 다섯 계좌 공통(벤치마크 포함). 체결 때 유효한 설정 판의 값이고, 바꾸면 그 뒤 체결부터.
            number("commissionBp", 0, 100, true,
                    "미국 매매 수수료(bp, 매수·매도 각각, 체결 금액 × 이 값을 센트 반올림해 현금에서 뺌 — 토스 미국 0.1% = 10, ADR 0030)"),
            number("regFees.secPerMillion", 0, 1_000, true,
                    "미국 매도 SEC fee(매도 금액 $1,000,000당 달러, 센트 올림 — 2026-04-04부터 20.60)"),
            number("regFees.tafPerShare", 0, 0.01, true,
                    "미국 매도 FINRA TAF(1주당 달러, 센트 올림 — 2026년 0.000195, 체결가가 이 값보다 작으면 없음)"),
            number("regFees.tafMaxPerTrade", 0, 100, true, "미국 매도 FINRA TAF 1건 상한(달러 — 2026년 9.79)"),
            number("maxWeightStockPct", 1, 100, true, "종목당 비중 상한(%) — Claude 검증기·규칙 계좌(D8)"),
            number("maxWeightEtfPct", 1, 100, true, "ETF 비중 상한(%) — Claude 검증기·규칙 계좌(D8)"),
            integer("maxPositions", 1, 100, false, "매수 뒤 최대 종목 수(현금성 제외) — Claude 검증기"),
            number("trailingStopPct", 1, 50, true, "트레일링 스탑(%) — 최고가 대비 이만큼 떨어지면 전량 매도(D10)"),
            integer("lockoutTradingDays", 0, 250, true, "스탑 뒤 재진입 금지 거래일(D10)"),
            choice(StopWatchMode.US_KEY, StopWatchMode.OPTIONS, true,
                    "미국 장중 스탑 감시(ADR 0032, 기본 OFF) — 규칙·Claude 계좌1·계좌2(벤치마크 제외)의 보유를 정규장 5분마다 보고 트레일링 "
                            + "스탑선 아래가 두 번 이어지면 감지 뒤 처음 시작하는 분(1분 안)에 시장가로 매도(개장 10분 전에는 팔지 않음). "
                            + "OFF는 감시·수집 없음(시간별 관측치 스탑만), SHADOW는 '걸렸을 것'만 작업 기록에, ON은 주문"),
            integer("maxDiscretionaryOrdersPerMonth", 0, 200, false, "Claude 재량 주문 월 상한(C9)"),
            integer("minHoldTradingDaysForSell", 0, 60, false, "Claude 재량 매도 전 최소 보유 거래일(C9, 스탑 제외)"),
            number("minOrderNotional", 0, 100_000, true, "주문 최소 금액(달러) — Claude 검증기·규칙 계좌 매수(C9)"),
            integer("minHolders", 1, 12, true, "규칙 계좌 매수 후보·매도 신호가 되는 최소 기관 수(R2)"),
            integer("rulesMaxNames", 1, 50, true, "규칙 계좌 매수 종목 수 상한(R4)"),
            of("parkCashInShy", Type.BOOLEAN, true, "규칙 계좌가 남는 현금을 SHY에 둠(R3)"),
            of("universeExtraTickers", Type.TICKERS, true, "유니버스에 늘 넣는 ETF(D8) — ETF 비중 상한을 받는 종목"),
            of("cashLikeTickers", Type.TICKERS, true, "현금성 종목(스탑·비중 상한·종목 수 제외, 기본 SHY)"),
            // 메모 두 키는 두 책 공통(2단계 사용자 결정 v6 — kr.notes* 키를 따로 두지 않음, 명세 §4-13 'E1a 구현에서 정한 것').
            shared(integer("notesDefaultExpiryTradingDays", 1, 60, false,
                    "시황 메모 기본 만료(거래일, F6) — 두 시장 공통, 그 메모 시장의 거래일로 셈")),
            shared(integer("notesMaxCharsInPacket", 0, 200_000, false,
                    "패킷에 싣는 유효 메모 합계 글자 수(F6) — 두 시장 공통, 패킷마다 그 시장 메모만 셈")),
            shared(integer("frameworkTokenBudget", 1_000, 500_000, false,
                    "프레임 렌더링 크기 예산(토큰 어림, F4 — 넘으면 경고)")),
            shared(integer(FrameActivation.BUDGET_KEY, 0, FrameActivation.MAX_BUDGET, false,
                    "프레임 펼치기 예산(어림 토큰, 두 시장 공통 — ADR 0057 단계 3) — 조건·연결로 더 싣는 규칙의 합. 넘는 규칙은 전문 대신 제목만 싣고 "
                            + "기록(cut)에 남김. 늘 싣는 규칙과 제목 줄은 세지 않음")),
            shared(number("pricing.sonnet.inputUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Sonnet 입력 단가(달러/100만 토큰, 추정 비용 C8). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.sonnet.outputUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Sonnet 출력 단가(달러/100만 토큰, 사고 포함). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.sonnet.cacheReadUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Sonnet 캐시 읽기 단가(달러/100만 토큰). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.sonnet.cacheWriteUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Sonnet 캐시 쓰기 단가(달러/100만 토큰). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.haiku.inputUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Haiku 입력 단가(달러/100만 토큰, 프롬프트 100K 토큰 이하 단가). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.haiku.outputUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Haiku 출력 단가(달러/100만 토큰, 프롬프트 100K 토큰 이하 단가). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.haiku.cacheReadUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Haiku 캐시 읽기 단가(달러/100만 토큰, 프롬프트 100K 토큰 이하 단가). " + PaperApiCalls.PRICE_NOTE)),
            shared(number("pricing.haiku.cacheWriteUsdPerMTok", 0, PaperApiCalls.MAX_PRICE, false,
                    "Haiku 캐시 쓰기 단가(달러/100만 토큰, 프롬프트 100K 토큰 이하 단가). " + PaperApiCalls.PRICE_NOTE)),
            integer("trackRecord.windowYears", 1, 7, true, "그룹 A 트랙레코드 창(년, D6)"),
            integer("trackRecord.topN", 1, 50, true, "그룹 A 선정 수(R1)"),
            choice("trackRecord.metric", List.of("CAGR", "EXCESS_VS_SPY", "SHARPE"), true, "순위 기준(R10, D20)"),
            integer("trackRecord.minPeriods", 0, 30, true, "자격: 창 안 최소 구간 수(R9)"),
            number("trackRecord.minCoverage", 0, 1, true, "자격: 모든 구간의 최소 커버리지(0~1, R9)"),
            number("trackRecord.avgCoverage", 0, 1, true, "자격: 평균 커버리지(0~1, R9)"),
            of("trackRecord.candidateCiks", Type.CIKS, true, "후보 기관 CIK 목록(D21) — 바꾸면 그룹 A 순위가 달라짐"),
            number("rules.parkCashThresholdPct", 0, 20, true, "재선정일이 아닌 날 남는 현금을 SHY에 두는 기준(순자산 %)"),
            choice(RuleTiming.US_TIMING, RuleTiming.US_OPTIONS, true,
                    "미국 규칙 계좌의 체결 시각(ADR 0027) — 다음 시간별 관측치(NEXT_OBSERVATION, 기본)·다음 세션 시가(NEXT_OPEN)·다음 세션의 지정한 분"
                            + "(AT_MINUTE — rules.timingAtEt)·다음 세션 확정 종가(NEXT_CLOSE). 기본이 아니면 그 결정의 주문 전부를 그 시각에 내고, 그날 "
                            + "체결되지 못한 시가·지정 시각 주문은 다음 관측치 주문으로 다시 냄. 스탑 주문은 그대로"),
            of(RuleTiming.US_AT, Type.TIME, true,
                    "미국 규칙 계좌의 지정 시각(뉴욕 시각 HH:mm, " + SessionWindows.regularRange(false) + " — 개장 10분 뒤부터) — rules.timing이 "
                            + "AT_MINUTE일 때만 읽음. 개장이 늦은 날은 그날 첫 분(개장 10분 뒤)으로 옮기고, 조기 폐장일처럼 그날 받는 범위 "
                            + "밖이면 그 결정의 주문은 기본 시점으로 냄"),
            integer("blend.groupB.topN", 1, 12, true, "그룹 B 선정 수(D27)"),
            integer("blend.groupB.windowYears", 1, 2, true, "그룹 B 트랙레코드 창(년, D27)"),
            integer("blend.groupB.minPeriods", 1, 8, true, "그룹 B 자격: 최소 구간 수(D27)"),
            number("blend.groupWeightA", 0, 1, true, "기관 가중에서 그룹 A 몫(0~1, D27)"),
            number("blend.convictionCapPct", 1, 50, true, "확신도 상한(그 종목의 기관 내 비중 %, D27)"),
            choice("blend.allocation", List.of("CONVICTION", "EQUAL"), true, "규칙 계좌 배분 방식(확신도 비례·동일 비중, D27)"),
            number("blend.minTargetPct", 0, 10, true, "확신도 비례 배분의 최소 목표 비중(%, D27)"),
            number("gate.us10yStage1", 0, 20, false, "OS 게이트 참고 — 10년물 1단계(%) · 구속하지 않음(D7)"),
            number("gate.us10yFull", 0, 20, false, "OS 게이트 참고 — 10년물 전면(%) · 구속하지 않음(D7)"),
            number("gate.brentMax", 0, 500, false, "OS 게이트 참고 — 브렌트 상한(달러) · 구속하지 않음"),
            number("gate.wtiMax", 0, 500, false, "OS 게이트 참고 — WTI 상한(달러) · 구속하지 않음"),
            number("gate.usdjpyMin", 50, 400, false, "OS 게이트 참고 — 달러/엔 하한 · 구속하지 않음"),
            integer("gate.confirmDays", 1, 60, false, "OS 게이트 참고 — 연속 확인 거래일"),
            of("news.enabled", Type.BOOLEAN, false,
                    "Claude 계좌 패킷에 사건 뉴스 섹션 11b_events를 넣음(2단계 B) — 꺼도 수집은 계속, 패킷에서만 뺌"),
            integer("news.maxPerDay", 0, NewsEvents.MAX_PER_DAY_LIMIT, false,
                    "패킷에 싣는 사건 헤드라인 상한(직전 결정 이후 — 평일 24시간, 주말·휴장 뒤는 그 사이 전부, 최신순 — B4)"),
            of("news.keywords", Type.PHRASES, false,
                    "매크로 키워드(영어 낱말·구절, 대소문자 무시, 쉼표·줄바꿈으로 나눔 — B3). 보유·후보·watchlist 티커는 따로 잡음"),
            new Spec("news.feeds", Type.FEEDS, null, null, NewsEvents.DEFAULT_FEEDS, false,
                    "패킷에 넣을 피드 키(수집은 여덟 피드 모두) — " + String.join(" · ", NewsEvents.DEFAULT_FEEDS), Scope.US),
            of(Continuity.US_KEY, Type.BOOLEAN, false,
                    "미국 Claude 계좌의 판단 이어받기(ADR 0038, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 다음 미국 결정부터 보유 종목의 진입 "
                            + "논거·무효화 조건(positions의 entry)과 직전 결정이 남긴 조건·바라는 노출(10b_carried — 조건은 코드가 지금 값으로 "
                            + "충족 여부를 매김)을 패킷에 돌려주고, 응답이 바라는 노출·계획·조건 칸을 더 받음. 장중 판단 패킷에는 그 세션 결정의 "
                            + "논거와 조건이 실림. 끄면 다음 결정부터 지금 판(프롬프트·스키마·패킷이 바이트까지 같음)"),
            of(ReviewLessons.US_KEY, Type.BOOLEAN, false,
                    "미국 Claude 계좌 결정 패킷에 지난 주간 복기의 반복 오류를 넣음(ADR 0051, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 다음 "
                            + "미국 정기·수동 결정부터 섹션 10c_review(가장 최근 정상 복기의 기준일·프레임 판·반복 오류 최대 "
                            + ReviewLessons.MAX_ITEMS + "건 — 복기가 " + ReviewLessons.MAX_AGE_DAYS + "일 넘게 묵었으면 빈 목록)와 그 칸을 "
                            + "설명하는 고정 문단 한 절이 붙음. 자료일 뿐 코드가 주문을 내거나 막지 않고, 응답 스키마·장중 판단 패킷은 그대로. "
                            + "끄면 다음 결정부터 지금 판(프롬프트·패킷이 바이트까지 같음)"),
            of(IntradayValues.US_KEY, Type.BOOLEAN, false,
                    "미국 Claude 계좌 장중 판단 패킷의 값 채우기(ADR 0056, 기본 꺼짐 — 판단 이어받기(continuity)를 켠 계좌만) — 켜면 다음 미국 장중 판단부터 "
                            + "그 세션 결정이 남긴 조건을 매길 때 장중에 바뀌지 않는 하루 한 번 값(hyOas)을 그 결정 패킷의 값으로 채우고, 조건 줄마다 값의 출처"
                            + "(valueFrom — INTRADAY·DECISION)를 붙임. 새로 수집하지 않고 응답 스키마는 그대로. 끄면 다음 판단부터 지금 판(패킷이 바이트까지 같음)"),
            of(IntradaySkip.US_KEY, Type.BOOLEAN, false,
                    "미국 장중 판단 — 달라진 것이 없으면 고정 시각·보장 호출을 부르지 않음(ADR 0056 결정 B, 기본 꺼짐 — 장중 값 채우기를 켠 계좌만). '세션당 최소 "
                            + "1회'·'고정 두 시각' 결정을 고침: 조건 상태가 결정 때와 같고 평가 불가·기준 시각 전 대기 주문·결정 뒤 사건 뉴스가 없으면 그 행을 건너뜀"
                            + "(하루 전부 건너뛸 수 있음, 사건·운영자 당김은 늘 부름). 끄면 다음 세션부터 지금 그대로"),
            choice(FrameActivation.US_KEY, FrameActivation.Mode.OPTIONS, false,
                    "미국 Claude 계좌의 프레임 조건부 펼치기(ADR 0057 단계 3, 기본 OFF) — OFF는 지금 그대로(그래프를 읽지 않음), SHADOW는 지금 그대로 보내고 "
                            + "'켰다면 무엇을 전문으로 실었을지'만 결정 행에 기록(프롬프트·스키마·패킷 그대로), ON은 frameActivationBook으로 지정한 계좌 하나만 "
                            + "지도 모드(원칙 전부 + 지도 + 범위가 맞는 규칙 + 연결된 규칙, 나머지는 제목만)로 보냄 — 그 계좌의 시스템 프롬프트가 바뀜. 지정한 "
                            + "계좌가 NONE이면 SHADOW와 같음. ON인 동안의 그래프 저장도 그 계좌의 입력을 바꿈"),
            choice(FrameActivation.US_BOOK_KEY, FrameActivation.US_BOOKS, false,
                    "frameActivation이 ON일 때 지도 모드로 보내는 미국 Claude 계좌(기본 NONE — 없음). 다른 계좌는 지금 그대로 보내고 기록만 남김"),
            of("info.packet", Type.BOOLEAN, false,
                    "Claude 계좌 패킷에 수집 글 섹션 11c_reading을 넣음(ADR 0036 — 기본 켬, 해외 블로그·waedge 시황·거장 글의 제목과 앞부분, "
                            + "결정 창의 것만 최대 " + ReadingSection.MAX_ITEMS + "편) — 꺼도 수집은 계속, 패킷에서만 뺌"),
            // 3단계 스위치(2단계 명세 K22·K37) — 한국 책 출발일 S에 설정 저장 한 번으로 함께 켜 두 책이 같은 날 같은 판이 됩니다.
            // calendar.consensus는 미국 패킷이 읽습니다(E1b — 켜면 packetVersion 6, 꺼짐 = 판 5 바이트 그대로 — PacketBuilderTest).
            // claude.* 둘은 아직 읽는 코드가 없습니다(꺼짐 = 스키마·프롬프트 바이트 그대로 — FrameworkServiceTest).
            shared(of("calendar.consensus", Type.BOOLEAN, false,
                    "Claude 패킷 1b_calendar에 미국 컨센서스(Nasdaq — forecast·previous·unit, 결정 전에 받은 발표치) 열을 실음"
                            + "(2단계 K22, 두 시장 공통) — 켜면 미국 packetVersion 6(한국 패킷은 처음부터 6, 한국 컨센서스 출처 없음). "
                            + "한국 계좌 출발일에 claude.* 스위치와 같은 저장으로 켬")),
            shared(of("claude.schemaV3", Type.BOOLEAN, false,
                    "Claude 결정 스키마 v3(bearCase, 3단계 — 2단계 K37, 두 시장 공통). 한국 계좌 출발일에 함께 켬. 지금은 읽는 코드가 없음")),
            shared(of(PaperNotifyJob.SETTING, Type.BOOLEAN, false,
                    "텔레그램 알림(사용자 요청 2026-11-02, 두 시장 공통, 기본 켬) — 결정마다 요약(새 주문 포함), 체결·결정 없는 주문(스탑 등)은 계좌·장부 처리마다 한 통으로 "
                            + "서버 .env의 TELEGRAM_* 값으로 시장별 봇에 보냄. 끄면 보내지 않고 읽은 자리만 옮김(다시 켜도 지난 일은 안 옴)")),
            shared(of("claude.figureCheck", Type.BOOLEAN, false,
                    "Claude 응답의 숫자 근거 검사 + 교정 재호출(3단계 — 2단계 K37, 두 시장 공통, 결정마다 호출 +1 — "
                            + "apiScheduledReserve 9 권장). 한국 계좌 출발일에 함께 켬. 지금은 읽는 코드가 없음")),
            // ---- 미국 Claude 계좌1 장중 확인(사용자 결정 2026-11-02) — 규칙 계좌 영향 없음, 기본 꺼짐.
            of(Claude1Checkpoint.ENABLED, Type.BOOLEAN, false,
                    "Claude 계좌1 장중 확인(세션당 한 번) — 켜면 정한 시각(claude.checkpointAtEt) 뒤 첫 시간별 관측치로 계좌1 결정을 한 번 더 냄"
                            + "(종류 CHECKPOINT, 같은 패킷·검증기·한도). 통과 주문은 다음 시간별 관측치·종가에 체결되고 남은 대기 주문을 대신함. "
                            + "하루 호출 +1(정기 작업 몫)"),
            of(Claude1Checkpoint.AT_ET, Type.TIME, false,
                    "Claude 계좌1 장중 확인 시각(뉴욕 시각 HH:mm, 10:00~15:00, 기본 12:00) — 그 시각 뒤 수집된 그날 시간별 관측치가 오면 부름, "
                            + "마감 30분 전까지 못 부르면 그 세션은 건너뜀"),
            integer(FreeTimingSettings.US_INTRADAY_MAX, 0, FreeTimingSettings.INTRADAY_MAX_SETTING, false,
                    "미국 세션마다 계좌별 장중 판단 횟수(ADR 0027·0031 — 자유 시점 판을 켠 계좌만, 0~3, 기본 2). 그 계좌의 결정이 다음 세션 "
                            + "장중에 다시 판단할 시각을 이 수까지 예약함(분 단위). 0이면 예약을 받지 않음(분 단위 지정 시각 주문만)"),
            integer(IntradayPolicy.US_MIN, 0, IntradayPolicy.MAX_MIN, false,
                    "미국 세션마다 계좌별 최소 장중 판단 수(ADR 0031, 기본 0) — 1이면 세션 중간(개장 기준, 보통 날 12:30 ET)까지 예약이 없을 때 "
                            + "코드가 한 번 부름(정기 몫, 최대 횟수 안). 0이면 보장 없음"),
            of(IntradayPolicy.US_FIXED, Type.BOOLEAN, false,
                    "미국 장중 판단 고정 일정(ADR 0039, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 코드가 개장 1시간 뒤·마감 40분 전에 한 번씩 "
                            + "부르고(조기 폐장일은 그날 마감 기준), 결정·판단의 예약은 받지 않음. 사건(intradayEvents)은 보유·지수 하락과 스탑 "
                            + "근접만 판단을 하나 더함(고정 몫의 순번은 남김). 끄면 지금 그대로(예약·보장·사건)"),
            choice(IntradayFixedTimes.US_KEY, IntradayFixedTimes.OPTIONS, false,
                    "미국 장중 판단 고정 일정의 시각(ADR 0039 덧붙임 2026-12-21, 기본 OPEN_AND_CLOSE — intradayFixed를 켠 계좌만) — "
                            + "OPEN_AND_CLOSE는 개장 1시간 뒤·마감 40분 전 두 번(지금 그대로), CLOSE_ONLY는 마감 40분 전 한 번만(조기 폐장일은 그날 "
                            + "마감 기준). 결정 패킷의 고정 일정 칸(intraday.fixed)이 그 시각과 규칙으로 바뀜. 사건(intradayEvents)은 따로"),
            integer(DecisionTiming.US_KEY, 0, DecisionTiming.MAX_MINUTES, false,
                    "미국 정기 결정을 다음 개장 몇 분 전에 낼지(ADR 0039, 기본 0 = 꺼짐 — decisionTimeKst의 KST 시각 그대로). 1 이상이면 세션 D의 "
                            + "결정을 D 다음 거래일 개장 그 분 전에 냄(주말·휴장·서머타임에 그대로 맞음, " + DecisionTiming.US_MIN_MINUTES
                            + "분 이상). 규칙 계좌 결정도 같은 때로 옮겨짐(주문은 다음 세션 체결이라 결과는 같음)"),
            of(Briefing.US_ENABLED, Type.BOOLEAN, false,
                    "미국 마감 브리핑(ADR 0039, 기본 꺼짐) — 켜면 정규장 마감 briefing.afterCloseMinutes분 뒤에 그날 시장·계좌 사실(코드)과 Claude의 "
                            + "해석·의견을 텔레그램 한 통으로 보냄. 모의 매매의 입력으로 쓰지 않음. Claude 호출 한 번(하루 상한에 셈)"),
            integer(Briefing.US_AFTER_CLOSE, 0, Briefing.MAX_AFTER_CLOSE, false,
                    "미국 마감 브리핑을 정규장 마감 몇 분 뒤에 보낼지(기본 30 — 조기 폐장일은 그날 마감 기준)"),
            of(IntradayPolicy.US_EVENTS, Type.BOOLEAN, false,
                    "미국 장중 사건이 장중 판단을 당김(ADR 0031, 기본 꺼짐) — 보유 종목 전일 대비 ±4%·SPY ±1.5%·트레일링 스탑 2% 안이면 가장 "
                            + "이른 예약을 당기거나 최대 횟수 안에서 더함(사건 하나에 한 번, 자료는 장중 스탑 감시 저장본)"),
            of(FreeTimingSettings.US_CLAUDE, Type.BOOLEAN, false,
                    "Claude 계좌1 자유 시점 판(ADR 0027·0031, 기본 꺼짐) — 켜면 다음 미국 결정부터 분 단위 지정 시각(AT_MINUTE, "
                            + FreeTiming.regularRange(false) + " ET — 개장 10분 뒤부터) 하나만 "
                            + "받는 판으로 부름(다음 관측치 NEXT_OBSERVATION·종가는 받지 않음, 주문은 다음 세션 하루짜리). claude.checkpoint와 함께 켤 수 "
                            + "없음. 끄면 다음 결정부터 지금 판(프롬프트·스키마·패킷이 바이트까지 같음)"),
            // ---- 미국 Claude 계좌2(체결 시점 실험 — 계좌2 명세 §13-2, ADR 0022). 모두 규칙 계좌 영향 없음, 기본은 꺼짐·단계 1 값.
            of(Claude2Settings.ENABLED, Type.BOOLEAN, false,
                    "Claude 계좌2(체결 시점 실험) — 켜면 다음 미국 결정 창에 앞으로 체결로 출발하고(INITIAL — 사후 체결 없음) 그 뒤 "
                            + "정기 결정을 냄. 끄면 결정·출발을 하지 않음(장부·스탑은 계속). 켜는 저장에서 apiScheduledReserve 9 권장"
                            + "(장중 확인 claude2.checkpoints를 함께 켜면 10)"),
            integer(Claude2Settings.MAX_CALLS_PER_CYCLE, 0, Claude2Settings.MAX_CALLS_PER_CYCLE_LIMIT, false,
                    "계좌2 소상한 — 같은 기준 거래일(결정 주기)의 계좌2 정기 결정·출발·재시도·장중 확인·장중 판단 호출 수(결정 행마다 1 + 재시도 수). "
                            + "단계 1은 2, 장중 확인(단계 2)을 켜면 3, 자유 시점 판 장중 판단 최대 3회면 5(결정 1 + 재시도 1 + 장중 판단 3). "
                            + "0이면 계좌2 정기 호출 없음"),
            integer(Claude2Settings.BARS_WAIT_MINUTES, 0, Claude2Settings.MAX_BARS_WAIT_MINUTES, true,
                    "1분봉 기다림 상한(분) — 기준 시각이 지난 시각 지정 주문이 있으면 그 관측치 뒤의 1분봉 저장본을 이만큼 기다린 뒤 "
                            + "처리(시각 지정 주문이 있는 모든 미국 계좌 — 계좌2, 자유 시점 판 계좌1, 체결 시각을 정한 규칙 계좌. 그동안 그 계좌의 스탑 "
                            + "판정이 늦음). 0이면 기다리지 않음"),
            of(Claude2Settings.EXECUTION_RECORD, Type.BOOLEAN, false,
                    "계좌2 패킷 13_execution.record — 최근 체결 20건(고른 시점·체결 원가격·사다리 칸·계좌1식 대비 bp, 사실만)"),
            of(FreeTimingSettings.US_CLAUDE2, Type.BOOLEAN, false,
                    "Claude 계좌2 자유 시점 판(ADR 0027·0031, 기본 꺼짐) — 켜면 다음 미국 결정부터 매시 정각 메뉴 대신 분 단위 지정 시각"
                            + "(AT_MINUTE, " + FreeTiming.regularRange(false) + " ET — 개장 10분 뒤부터) 하나만 받는 판으로 부름(종가는 받지 않음). 켠 판은 claude2.checkpoints의 장중 확인(30분 격자 한 번)을 쓰지 않음. "
                            + "끄면 다음 결정부터 지금 판"),
            of(Claude2Settings.CHECKPOINTS, Type.BOOLEAN, false,
                    "계좌2 장중 확인(단계 2 — 세션당 최대 1회, 켜면 아침 결정이 확인 시각·자료를 고를 수 있음). "
                            + "켜는 저장에서 apiScheduledReserve 10·claude2.maxCallsPerCycle 3 권장"),
            choice(Claude2Settings.RISK_PROFILE, Claude2Settings.RISK_PROFILES, false,
                    "계좌2 투자 성향(사용자 선택, 기본 " + Claude2Settings.DEFAULT_RISK_PROFILE + ") — 계좌2 시스템 프롬프트의 '투자 성향' 절이 "
                            + "이 성향으로 위험자산 비중·종목 집중도·현금 여력·손실 감내를 정하게 함. 하드 규칙·검증기·체결 메뉴는 그대로"
                            + "(코드가 집행하지 않는 판단 기준), 계좌1·한국 계좌는 영향 없음. 바꾸면 다음 계좌2 호출부터"),
            choice(ReturnPath.US_KEY, ReturnPath.Mode.OPTIONS, false,
                    "계좌2 손절 뒤 다시 들어오는 길(기본 OFF — 자유 시점 판과 판단 이어받기(continuity)를 켠 계좌2만, 앞 스위치가 꺼져 있으면 무시). "
                            + "SHADOW는 다음 미국 정기·수동 결정부터 위험 비중(현금성 제외)·기준 비중(투자 성향 범위의 아래 끝)·차이·스탑마다 뺀 비중·"
                            + "기다리는 몫(재진입 금지 기간 안인 스탑)·지금 되돌릴 몫을 장부에서 세어 결정 기록에만 남김(프롬프트·스키마·패킷은 OFF와 바이트까지 "
                            + "같음). ON은 그 값을 섹션 10d_return으로 싣고 고정 문단 한 절이 붙음 — 기본은 되돌릴 몫을 줄이는 쪽이고 프레임의 확대 조건보다 "
                            + "먼저, 응답은 5%p 넘게 남긴 까닭(returnReason)을 더 받음(null이면 결정·주문은 그대로이고 기록에 표시, 칸이 없거나 400자를 넘으면 "
                            + "다른 글 칸처럼 형식 오류로 그 결정을 버림). 장중 판단·출발 결정에는 없음. 코드가 주문을 내거나 막지 않고 규칙 계좌는 영향 "
                            + "없음. 계좌1의 글도 그대로지만, ON 결정이 같은 시장의 주간 복기에 실리므로 복기의 반복 오류(reviewErrors)를 켜 두었으면 "
                            + "그 글을 거쳐 계좌1의 다음 결정에 닿을 수 있음"),
            // ---- 한국 책(2단계 명세 §4-13 — 같은 한 행의 kr.* 묶음, C1b). 규칙 계좌 영향 = 한국 규칙 계좌(kr_rules)가 읽는 키.
            // 미국 키와 이름이 같은 키는 미국 범위·영향 표시를 그대로 따르고 값은 따로 둡니다(미국 키로 대신하지 않음 — 동결 대조군).
            number("kr.slippageBp", 0, 100, true,
                    "한국 슬리피지(bp) — 체결가는 관측가 그대로, 체결 금액 × 이 값을 비용 칸(slippage_cost)으로 현금에서 뺌(K31, 네 계좌 공통)"),
            number("kr.commissionBp", 0, 100, true, "한국 수수료(bp, 매수·매도 각각, 최소 수수료 없음 — 가정 1.5bp, K5)"),
            number("kr.tax.kospi.sttBp", 0, 100, true,
                    "코스피 매도 증권거래세(bp) — 증권거래세법 시행령 제5조 제1호(2026-01-01 시행 5bp)"),
            number("kr.tax.kospi.ruralBp", 0, 100, true, "코스피 매도 농어촌특별세(bp) — 농특세법 제5조①5(15bp)"),
            number("kr.tax.kosdaq.sttBp", 0, 100, true, "코스닥 매도 증권거래세(bp, 농특세 없음) — 시행령 제5조 제3호 가목(20bp)"),
            number("kr.tax.etfBp", 0, 100, true, "ETF 매도 세금(bp) — 0(과세 대상이 주권·지분이라 ETF 수익증권은 아님)"),
            of("kr.tax.effectiveFrom", Type.DATE, true,
                    "세율 시행일(yyyy-MM-dd) — 이보다 이른 날의 매도는 세율을 몰라 체결하지 않음. 오늘(KST)보다 늦은 날은 저장하지 "
                            + "않음 — 새 세율은 시행일 당일에 저장(G13)"),
            number("kr.minOrderNotional", 0, 100_000_000, true, "주문 최소 금액(원) — Claude 검증기·한국 규칙 계좌 매수(1억의 0.5%)"),
            number("kr.maxWeightStockPct", 1, 100, true, "한국 종목당 비중 상한(%) — Claude 검증기·한국 규칙 계좌(미국과 같은 값)"),
            number("kr.maxWeightEtfPct", 1, 100, false, "한국 ETF 비중 상한(%) — Claude 검증기(미국과 같은 값). 한국 규칙 계좌에는 쓰일 자리가 "
                    + "없음(U는 보통주뿐, 153130은 현금성 — 명세 §4-6 'D1a')"),
            integer("kr.maxPositions", 1, 100, false, "한국 매수 뒤 최대 종목 수(현금성 제외) — Claude 검증기"),
            integer("kr.maxDiscretionaryOrdersPerMonth", 0, 200, false, "한국 Claude 재량 주문 월 상한"),
            integer("kr.minHoldTradingDaysForSell", 0, 60, false, "한국 Claude 재량 매도 전 최소 보유 거래일(KRX 거래일, 스탑 제외)"),
            number("kr.trailingStopPct", 1, 50, true, "한국 트레일링 스탑(%) — kr.stopWatch.mode가 OFF·SHADOW면 밤 잠정 평가가로 감지해 다음 거래일 "
                    + "시가 매도(K30), ON이면 장중 감시가 그 세션 안에 팔고 감시가 덮지 못한 종목만 밤 감지 뒤 다음 거래일 첫 분(개장 10분 뒤) 지정 시각 매도"),
            integer("kr.lockoutTradingDays", 0, 250, true, "한국 스탑 뒤 재진입 금지(KRX 거래일)"),
            choice(StopWatchMode.KR_KEY, StopWatchMode.OPTIONS, true,
                    "한국 장중 스탑 감시(ADR 0032, 기본 OFF) — 규칙·Claude 계좌1·계좌2(벤치마크 제외)의 보유를 정규장 5분마다 토스 1분봉으로 "
                            + "보고 트레일링 스탑선 아래가 두 번 이어지면 감지 뒤 처음 시작하는 분(1분 안)에 시장가로 매도(개장 10분 전에는 팔지 않음, "
                            + "실제 계좌·ISA도 따름 — ADR 0033). OFF는 감시·수집 없음(밤 스탑만), SHADOW는 '걸렸을 것'만 작업 기록에, ON은 주문"),
            choice(KrStopFill.KEY, KrStopFill.OPTIONS, true,
                    "한국 장중 감시 스탑 체결의 장중 기록(ADR 0045, 기본 OFF) — kr.stopWatch.mode가 ON일 때만 뜻이 있음. OFF는 지금처럼 그날 밤 "
                            + "장부가 체결, SHADOW는 장부를 그대로 두고 '장중에 적었을 것'(토스 1분봉 기준 분 다음 봉 시가·관문 판정)을 주문 근거에 남겨 밤 "
                            + "체결과 견줌(대조만), ON은 관문을 지난 그 체결을 장중에 장부에 적음(보유·현금이 바로 바뀜 — 실제 계좌·ISA는 그 세션 밤 처리 "
                            + "전까지 대기로 봄). 저장은 장 마감 뒤 ~ 다음 정기 결정 전"),
            integer("kr.rulesMaxNames", 1, 50, true, "한국 규칙 계좌 매수 종목 수 상한(K7 — 후보가 모자란 만큼은 153130)"),
            choice("kr.rules.weighting", List.of("EQUAL", "SCORE"), true,
                    "한국 규칙 계좌 배분 — 동일비중(EQUAL)·점수 비례(SCORE, 점수 = 20일 외국인·기관 순매수 주 ÷ 상장주식수)"),
            integer("kr.rules.minStreakDays", 0, 20, true, "후보가 될 외국인·기관 연속 순매수 최소 일수(0 = 끔, K7)"),
            number("kr.rules.debtRatioMaxPct", 0, 1_000, true,
                    "비금융 부채비율 상한(%, 가정 200 — 금융업 코드 표(DART 업종 K, 지주는 금융지주만) 밖 회사만, 표의 회사는 보지 않음)"),
            choice("kr.rules.reselection", List.of("MONTHLY_FIRST", "TWICE_MONTHLY"), true,
                    "재선정 주기(K10) — 그 달 첫 KR 거래일(MONTHLY_FIRST)·월 2회(TWICE_MONTHLY: 첫째·셋째 월요일 다음 거래일)"),
            number("kr.rules.parkCashThresholdPct", 0, 20, true, "재선정일이 아닌 날 남는 현금을 153130에 두는 기준(순자산 %)"),
            choice(RuleTiming.KR_TIMING, RuleTiming.KR_OPTIONS, true,
                    "한국 규칙 계좌의 체결 시각(ADR 0027·0031) — 다음 거래일 시가(NEXT_OPEN, 기본)·다음 거래일의 지정한 분(AT_MINUTE — "
                            + "kr.rules.timingAtKst)·다음 거래일 종가(NEXT_CLOSE). 기본이 아니면 그 결정의 주문 전부를 그 시각에 내고, 그날 체결되지 "
                            + "못한 지정 시각·종가 주문은 다시 냄 — AT_MINUTE이면 다음 거래일 첫 분(개장 10분 뒤 — 보통 날 09:10) 지정 시각 주문으로, "
                            + "그 밖이면 다음 거래일 시가 주문으로. 스탑 주문은 그대로"),
            of(RuleTiming.KR_AT, Type.TIME, true,
                    "한국 규칙 계좌의 지정 시각(한국 시간 HH:mm, " + SessionWindows.regularRange(true) + " — 개장 10분 뒤부터) — kr.rules.timing이 "
                            + "AT_MINUTE일 때만 읽음. 개장이 늦은 날(수능일 등)은 그날 첫 분(개장 10분 뒤 — 수능일 10:10)으로 옮기고, 그 밖에 그날 받는 "
                            + "범위 밖이면 그 결정의 주문은 그날 첫 분 지정 시각으로 냄(시가로 돌아가지 않음)"),
            of("kr.cashLikeTickers", Type.TICKERS, true,
                    "한국 현금성 종목(스탑·비중 상한·종목 수 제외, 기본 153130) — 수집기가 늘 받는 ETF("
                            + String.join("·", KR_SCOPE_ETFS) + ")만"),
            of("kr.universeExtraTickers", Type.TICKERS, false,
                    "Claude 계좌 유니버스에 늘 넣는 종목(§4-7) — 빈 목록만 받음: 수집기는 백엔드 설정을 읽지 않아(ADR 0008) 여기 "
                            + "넣은 종목에는 토스 시세·수급이 없음"),
            of("kr.decisionTimeKst", Type.TIME, false,
                    "한국 결정 시각(KST, HH:mm, K6) — KR 거래일 D의 20:30~23:59(그날 밤) 또는 00:00~08:59(다음 날 아침)"),
            of("kr.decisionDeadlineKst", Type.TIME, false,
                    "한국 결정 기한(KST, HH:mm) — 결정 시각보다 이르거나 같으면 다음 날로 읽고 다음 개장 30분 전(08:30)까지. 지나면 "
                            + "규칙 NO_TRADE·Claude 미호출(§4-9)"),
            of("kr.calendar.extraClosures", Type.DATE_LIST, false,
                    "임시휴장일(yyyy-MM-dd 목록, K16) — 천문연 공휴일·연말휴장에 없는 KRX 휴장. 실제 휴장을 알리는 값이라 "
                            + "규칙 계좌 실험 조건이 아님"),
            of("kr.calendar.openTimeOverrides", Type.DATE_TIME_MAP, false,
                    "장 시간 변경일(날짜 → 개장·마감, 예 수능일 2026-11-19 10:00~16:30) — 1분봉 시가 봉(개장 + 1분)을 고름. 개장은 "
                            + "수집기가 싣는 " + String.join("·", KR_OVERRIDE_OPENS) + "만, 마감은 " + String.join("·", KR_OVERRIDE_CLOSES)
                            + "만"),
            of("kr.news.enabled", Type.BOOLEAN, false, "한국 Claude 패킷에 사건 뉴스 11b_events를 넣음 — 꺼도 수집은 계속"),
            of(Continuity.KR_KEY, Type.BOOLEAN, false,
                    "한국 Claude 계좌의 판단 이어받기(ADR 0038, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 다음 한국 결정부터 보유 종목의 진입 "
                            + "논거·무효화 조건과 직전 결정이 남긴 조건·바라는 노출(10b_carried)을 패킷에 돌려주고 응답이 그 칸을 더 받음. 끄면 "
                            + "다음 결정부터 지금 판"),
            of(ReviewLessons.KR_KEY, Type.BOOLEAN, false,
                    "한국 Claude 계좌 결정 패킷에 지난 한국 주간 복기의 반복 오류를 넣음(ADR 0051, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 "
                            + "다음 한국 정기·수동 결정부터 섹션 10c_review와 그 칸을 설명하는 고정 문단 한 절이 붙음. 자료일 뿐 코드가 주문을 "
                            + "내거나 막지 않음. 끄면 다음 결정부터 지금 판"),
            of(IntradayValues.KR_KEY, Type.BOOLEAN, false,
                    "한국 Claude 계좌 장중 판단 패킷의 값 채우기(ADR 0056, 기본 꺼짐 — 판단 이어받기를 켠 계좌만) — 켜면 다음 한국 장중 판단부터 밤 결정이 "
                            + "남긴 조건을 매길 때 매크로 카드 저장본의 원/달러(장중 값)와 밤 결정 패킷의 시장별 외국인 순매수(결정 때 값)를 채우고, 조건 줄마다 "
                            + "값의 출처(valueFrom)를 붙임. 새로 수집하지 않고 응답 스키마는 그대로. 끄면 다음 판단부터 지금 판"),
            of(IntradaySkip.KR_KEY, Type.BOOLEAN, false,
                    "한국 장중 판단 — 달라진 것이 없으면 고정 시각·보장 호출을 부르지 않음(ADR 0056 결정 B, 기본 꺼짐 — 장중 값 채우기를 켠 계좌만). 미국과 같은 "
                            + "규칙. 끄면 다음 세션부터 지금 그대로"),
            of(FrameRefs.KR_KEY, Type.BOOLEAN, false,
                    "한국 Claude 계좌 결정 응답에 근거로 쓴 프레임 원칙·규칙 번호를 적는 칸(ADR 0057, 기본 꺼짐 — 판단 이어받기를 켠 계좌만) — 켜면 다음 "
                            + "한국 정기·수동 결정부터 응답 스키마가 인용 칸(frameRefs·orders[].ruleRefs)이 있는 판으로 바뀌고 그 칸을 설명하는 고정 문단 한 "
                            + "절이 붙음. 장중 판단·패킷은 그대로이고, 번호는 기록만 함(주문을 내거나 막지 않음). 끄면 다음 결정부터 지금 판"),
            choice(FrameActivation.KR_KEY, FrameActivation.Mode.OPTIONS, false,
                    "한국 Claude 계좌의 프레임 조건부 펼치기(ADR 0057 단계 3, 기본 OFF) — 미국 키(frameActivation)와 같은 규칙. SHADOW는 기록만, ON은 "
                            + "kr.frameActivationBook으로 지정한 계좌 하나만 지도 모드로 보냄(NONE이면 SHADOW와 같음)"),
            choice(FrameActivation.KR_BOOK_KEY, FrameActivation.KR_BOOKS, false,
                    "kr.frameActivation이 ON일 때 지도 모드로 보내는 한국 Claude 계좌(기본 NONE — 없음). 다른 계좌는 지금 그대로 보내고 기록만 남김"),
            of("kr.info.packet", Type.BOOLEAN, false,
                    "한국 Claude 패킷에 수집 글 섹션 11c_reading을 넣음(ADR 0036 — 기본 켬, waedge 시장 글의 제목과 앞부분) — 꺼도 수집은 계속. "
                            + "kr.info.latest가 꺼져 있으면 국내 분류의 글만 고르는데, 저장된 분류에 국내 표시가 없어 실리는 글이 없음(QA-1113)"),
            of(ReadingSection.KR_LATEST_KEY, Type.BOOLEAN, false,
                    "한국 Claude 두 계좌의 결정 패킷에 waedge 시장 글을 분류와 상관없이 " + ReadingSection.MAX_PER_SOURCE + "편 넣음(ADR 0036 결정 7의 2026-12-23 "
                            + "개정, 기본 꺼짐 — kr.info.packet도 켜져 있어야 함) — 결정 창에 받은 글 가운데 본문을 다 받은 글 먼저, 그 안에서 최신순. 해외 소식·"
                            + "미국 시황도 실릴 수 있음. 켜면 다음 한국 결정부터, 끄면 다음 결정부터 지금 판. 미국 계좌·규칙 계좌는 그대로"),
            integer("kr.news.maxPerDay", 0, NewsEvents.MAX_PER_DAY_LIMIT, false, "한국 패킷에 싣는 사건 헤드라인 상한"),
            of("kr.news.keywords", Type.PHRASES, false,
                    "한국 매크로 키워드(쉼표·줄바꿈으로 나눔) — 한글 맞춤 규칙은 E1. 보유·후보 종목 이름은 따로 잡음"),
            new Spec("kr.news.feeds", Type.FEEDS, null, null, PaperSettingsService.KR_NEWS_FEEDS, false,
                    "한국 패킷에 넣을 피드 키(수집은 넷 모두) — " + String.join(" · ", PaperSettingsService.KR_NEWS_FEEDS)
                            + ". yna_market(연합뉴스 마켓+)은 채널의 '무단 전재-재배포, AI 학습 및 활용 금지' 문구에도 사용자 결정으로 "
                            + "기본에 둠(G12) — 빼려면 목록에서 지움", Scope.KR),
            of("kr.news.aliases", Type.ALIAS_MAP, false,
                    "종목 별칭 표(6자리 코드 → 별칭, 예 000660: 하이닉스) — 금융위·DART 이름 밖의 약칭·우선주 이름"),
            choice(Claude2Settings.KR_RISK_PROFILE, Claude2Settings.RISK_PROFILES, false,
                    "한국 Claude 계좌2 투자 성향(사용자 선택, 기본 " + Claude2Settings.DEFAULT_KR_RISK_PROFILE + ") — 한국 계좌2 시스템 프롬프트의 "
                            + "'투자 성향' 절이 이 성향으로 위험자산 비중·종목 집중도·현금 여력·손실 감내를 정하게 함. 하드 규칙·검증기·체결 시점은 "
                            + "한국 계좌1과 같음(코드가 집행하지 않는 판단 기준), 다른 계좌는 영향 없음. 바꾸면 다음 한국 계좌2 호출부터"),
            choice(ReturnPath.KR_KEY, ReturnPath.Mode.OPTIONS, false,
                    "한국 Claude 계좌2 손절 뒤 다시 들어오는 길(기본 OFF) — 미국 키(claude2.returnPath)와 같은 규칙이고 앞 스위치는 한국 것"
                            + "(kr.claude2.freeTiming·kr.continuity). SHADOW는 센 값을 결정 기록에만 남기고, ON은 패킷·고정 문단·응답 칸까지 붙음(이유 칸의 형식 "
                            + "오류와 복기를 거쳐 계좌1에 닿는 길도 미국과 같음 — 뒤의 것은 kr.reviewErrors를 켰을 때). 실제 매매에는 "
                            + "따르는 책이 한국 계좌2일 때만 번짐 — ON으로 켜기 전에 실제 매매 화면에서 따르는 책이 한국 계좌2가 아닌지 확인하고, 켠 동안 "
                            + "책을 한국 계좌2로 바꾸는 것은 별도 결정"),
            of(Claude2Settings.KR_CHECKPOINTS, Type.BOOLEAN, false,
                    "한국 Claude 계좌2 장중 확인(단계 2b — 세션당 최대 1회, 밤 결정이 고른 시각 뒤 토스 1분봉으로 한 번 더 판단). 끄면 확인을 "
                            + "부르지 않고 그 세션 계획은 SKIPPED(밤 결정의 요청은 계속 받음 — 호출만 멈추는 스위치)"),
            integer(FreeTimingSettings.KR_INTRADAY_MAX, 0, FreeTimingSettings.INTRADAY_MAX_SETTING, false,
                    "한국 세션마다 계좌별 장중 판단 횟수(ADR 0027·0031 — 자유 시점 판을 켠 계좌만, 0~3, 기본 2). 0이면 예약을 받지 않음"),
            integer(IntradayPolicy.KR_MIN, 0, IntradayPolicy.MAX_MIN, false,
                    "한국 세션마다 계좌별 최소 장중 판단 수(ADR 0031, 기본 0) — 1이면 세션 중간(개장 기준, 보통 날 11:30 KST)까지 예약이 없을 때 "
                            + "코드가 한 번 부름(정기 몫, 최대 횟수 안). 0이면 보장 없음"),
            of(IntradayPolicy.KR_FIXED, Type.BOOLEAN, false,
                    "한국 장중 판단 고정 일정(ADR 0039, 기본 꺼짐 — 자유 시점 판을 켠 계좌만) — 켜면 코드가 개장 1시간 뒤·마감 40분 전에 한 번씩 "
                            + "부르고 예약은 받지 않음. 사건(kr.intradayEvents)은 보유·지수 하락과 스탑 근접만 판단을 하나 더함. 끄면 지금 그대로"),
            choice(IntradayFixedTimes.KR_KEY, IntradayFixedTimes.OPTIONS, false,
                    "한국 장중 판단 고정 일정의 시각(ADR 0039 덧붙임 2026-12-21, 기본 OPEN_AND_CLOSE — kr.intradayFixed를 켠 계좌만) — "
                            + "OPEN_AND_CLOSE는 개장 1시간 뒤·마감 40분 전 두 번(지금 그대로), CLOSE_ONLY는 마감 40분 전 한 번만(장 시간 변경일은 "
                            + "그날 마감 기준). 결정 패킷의 고정 일정 칸이 그 시각과 규칙으로 바뀜. 사건(kr.intradayEvents)은 따로"),
            integer(DecisionTiming.KR_KEY, 0, DecisionTiming.MAX_MINUTES, false,
                    "한국 정기 결정을 다음 개장 몇 분 전에 낼지(ADR 0039, 기본 0 = 꺼짐 — kr.decisionTimeKst의 KST 시각 그대로). 1 이상이면 세션 D의 "
                            + "결정을 D 다음 거래일 개장 그 분 전에 내고 기한은 개장 30분 전(" + DecisionTiming.KR_MIN_MINUTES
                            + "분 이상). 금요일·휴장 전날 세션의 결정이 다음 거래일 아침으로 옮겨짐"),
            of(Briefing.KR_ENABLED, Type.BOOLEAN, false,
                    "한국 마감 브리핑(ADR 0039, 기본 꺼짐) — 켜면 정규장 마감 kr.briefing.afterCloseMinutes분 뒤에 텔레그램 한 통. 한국 장부는 밤에 "
                            + "체결·평가하므로 마감 직후 브리핑의 체결·순자산·수급은 '밤 장부 처리 뒤 확정'으로 적음(그날 장중에 기록한 감시 스탑 "
                            + "매도가 있으면 그 반영을 함께 적음 — ADR 0045). 종목 가격에 건 조건은 그날 장중 감시의 마지막 가격으로 매기고, 없으면 "
                            + "직전 종가로 매김 — 어느 쪽이든 언제 가격인지 적음"),
            integer(Briefing.KR_AFTER_CLOSE, 0, Briefing.MAX_AFTER_CLOSE, false,
                    "한국 마감 브리핑을 정규장 마감 몇 분 뒤에 보낼지(기본 30 — 장 시간 변경일은 그날 마감 기준, 밤 장부 뒤 값이 필요하면 370(21:40) "
                            + "등 — 그날 종가는 21:15 수집 뒤 장부에 들어옴)"),
            of(IntradayPolicy.KR_EVENTS, Type.BOOLEAN, false,
                    "한국 장중 사건이 장중 판단을 당김(ADR 0031, 기본 꺼짐) — 보유 종목 전일 대비 ±4%·069500 ±1.5%·트레일링 스탑 2% 안이면 "
                            + "가장 이른 예약을 당기거나 최대 횟수 안에서 더함(사건 하나에 한 번, 자료는 장중 스탑 감시 저장본)"),
            of(FreeTimingSettings.KR_CLAUDE, Type.BOOLEAN, false,
                    "한국 Claude 계좌1 자유 시점 판(ADR 0027·0031, 기본 꺼짐) — 켜면 다음 한국 결정부터 분 단위 지정 시각(AT_MINUTE, "
                            + FreeTiming.regularRange(true) + " KST — 개장 10분 뒤부터 종가 단일가 5분 전 앞까지) 하나만 받는 판으로 부름(종가는 받지 않음). "
                            + "장중 체결에는 금융위 확정 조정이 없음. 끄면 다음 결정부터 "
                            + "지금 판"),
            of(FreeTimingSettings.KR_CLAUDE2, Type.BOOLEAN, false,
                    "한국 Claude 계좌2 자유 시점 판(ADR 0027·0031, 기본 꺼짐) — 켜면 다음 한국 결정부터 매시 정각 메뉴 대신 분 단위 지정 시각"
                            + "(AT_MINUTE, " + FreeTiming.regularRange(true) + " KST — 개장 10분 뒤부터 종가 단일가 5분 전 앞까지) 하나만 받는 판으로 부름(종가는 받지 않음). 끄면 다음 결정부터 지금 판"));


    private static final Map<String, Spec> BY_KEY;

    static {
        Map<String, Spec> byKey = new LinkedHashMap<>();
        for (Spec spec : ALL) {
            if (byKey.put(spec.key(), spec) != null) {
                throw new IllegalStateException("설정 키가 두 번 있습니다: " + spec.key());
            }
        }
        BY_KEY = Collections.unmodifiableMap(byKey);
    }

    private static final Pattern TIME = Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");
    /** 날짜 형(DATE·DATE_LIST·DATE_TIME_MAP)이 받는 범위 — 자리 수 오타(0202-…·2206-…)를 막는 값이고 뜻 있는 한계는 아닙니다. */
    static final String DATE_MIN_TEXT = "2000-01-01";
    static final String DATE_MAX_TEXT = "2099-12-31";
    private static final LocalDate DATE_MIN = LocalDate.parse(DATE_MIN_TEXT);
    private static final LocalDate DATE_MAX = LocalDate.parse(DATE_MAX_TEXT);
    private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    /** 날짜 목록·날짜별 시각 표의 항목 수 상한 — 임시휴장·장 시간 변경일은 한 해 몇 날이라 넉넉합니다. */
    static final int MAX_DATES = 100;
    /** 한국 종목 코드(토스·금융위와 같은 대문자 규칙 — 명세 §4-5, B2 {@code ^A?([0-9A-Z]{6})$}의 6자리). */
    static final Pattern KR_CODE = Pattern.compile("[0-9A-Z]{6}");
    /** 별칭 표의 종목 수·종목당 별칭 수 상한 — 약칭·우선주 별칭(명세 §4-11)은 종목마다 몇 개라 넉넉합니다. */
    static final int MAX_ALIAS_CODES = 200;
    static final int MAX_ALIASES_PER_CODE = 10;
    private static final Pattern TICKER = Pattern.compile("[A-Z0-9][A-Z0-9.\\-]{0,9}");
    private static final int MAX_TICKERS = 50;
    private static final int MAX_CIKS = 100;
    /** 키워드 수·한 항목 글자 수 상한 — 기본 사전이 24개라 넉넉하고, 패킷의 걸린 이유(matched)에 그대로 실리는 글이라 짧게. */
    private static final int MAX_PHRASES = 100;
    private static final int MAX_PHRASE_CHARS = 60;
    /** 키워드 안 공백·보이지 않는 글자 묶음 — 한 칸으로 접습니다(NewsEvents가 낱말 사이를 공백 하나로 읽음). */
    private static final Pattern PHRASE_SPACES = Pattern.compile("[\\s\\p{Z}\\p{Cf}]+");
    /** 키워드에 받지 않는 글자 — 꺾쇠(패킷 구분자 모양)·제어 문자. */
    private static final Pattern PHRASE_FORBIDDEN = Pattern.compile("[<>\\uFF1C\\uFF1E\\uFE64\\uFE65\\p{Cc}]");

    static Optional<Spec> find(String key) {
        return Optional.ofNullable(BY_KEY.get(key));
    }

    /**
     * 바뀐 키에 규칙 계좌 영향 키가 있으면 그 시장 규칙 계좌의 경고 — 미국 키는 {@link #RULES_FROZEN_WARNING}(지금 문장 그대로),
     * 한국 키는 {@link #KR_RULES_FROZEN_WARNING}, 둘 다면 미국 · 한국 순으로 잇습니다. 없으면 null.
     */
    static String rulesWarning(List<Spec> changed) {
        boolean us = changed.stream().anyMatch(spec -> spec.affectsRules() && spec.scope() == Scope.US);
        boolean kr = changed.stream().anyMatch(spec -> spec.affectsRules() && spec.scope() == Scope.KR);
        if (us && kr) {
            return RULES_FROZEN_WARNING + " · " + KR_RULES_FROZEN_WARNING;
        }
        return us ? RULES_FROZEN_WARNING : kr ? KR_RULES_FROZEN_WARNING : null;
    }

    /**
     * 형·범위 검사를 지난 값({@link #check}이 맞춘 모양)에 그 키의 저장 규칙을 봅니다 — 틀리면 사유, 아니면 null(2단계 명세 §4-13, C1b).
     * <ul>
     *   <li>{@code kr.universeExtraTickers}: 빈 목록만(결정 d6) — 수집기는 백엔드 설정·보유를 읽지 않아(ADR 0008) 여기 넣은 종목에는
     *       {@code paper.kr.quotes}·수급이 없습니다(수집 범위 = ETF 2 + U + 유니버스 이력 400일)</li>
     *   <li>{@code kr.cashLikeTickers}: 수집기가 늘 받는 ETF({@link #KR_SCOPE_ETFS})만 — 같은 까닭(다른 종목은 시세가 없어 남는 현금 주문이
     *       체결되지 않음)</li>
     *   <li>{@code kr.tax.effectiveFrom}: 오늘(KST) 이하만(결정 d7) — 새 세율을 시행일 전에 저장하면 그 사이 매도가 '세율 모름'으로
     *       섭니다({@code KrxCosts.fill}). 새 세율은 시행일 당일에 저장합니다</li>
     *   <li>{@code kr.calendar.openTimeOverrides}: 개장은 {@link #KR_OVERRIDE_OPENS}만(수집기가 싣는 1분봉 라벨 − 1분), 마감은
     *       {@link #KR_OVERRIDE_CLOSES}만(수집기가 마감 봉을 싣는 마감)</li>
     *   <li>{@code claude.checkpointAtEt}: 읽는 쪽({@link Claude1Checkpoint#from})의 범위 {@link Claude1Checkpoint#EARLIEST}~{@link
     *       Claude1Checkpoint#LATEST}(뉴욕) 안만 — 밖이면 장중 확인 작업이 조용히 {@link Claude1Checkpoint#DEFAULT_AT}으로 읽습니다(QA-182)</li>
     * </ul>
     */
    static String policy(Spec spec, JsonNode value, LocalDate today) {
        String key = spec.key();
        switch (key) {
            case "kr.universeExtraTickers" -> {
                return value.isEmpty() ? null : key + ": 빈 목록만 받습니다 — 수집기는 백엔드 설정을 읽지 않아(ADR 0008) 여기 넣은 "
                        + "종목에는 토스 시세·수급이 없습니다(수집 범위 = ETF " + String.join("·", KR_SCOPE_ETFS)
                        + " + 유니버스 + 유니버스 이력 400일). 늘 넣을 종목은 수집기 상수와 함께 바꿉니다";
            }
            case "kr.cashLikeTickers" -> {
                for (JsonNode item : value) {
                    if (!KR_SCOPE_ETFS.contains(item.asString(""))) {
                        return key + ": 수집기가 늘 받는 ETF(" + String.join("·", KR_SCOPE_ETFS) + ")만 받습니다 — "
                                + item.asString("") + "는 시세가 없을 수 있어 남는 현금 주문이 체결되지 않습니다";
                    }
                }
                return null;
            }
            case "kr.tax.effectiveFrom" -> {
                LocalDate from = LocalDate.parse(value.asString(""));
                return from.isAfter(today) ? key + ": 오늘(KST " + today + ")보다 늦은 시행일(" + from + ")은 저장하지 않습니다 — "
                        + "그 사이 매도가 '세율 모름'으로 섭니다. 새 세율은 시행일 당일에 저장하세요" : null;
            }
            case "kr.calendar.openTimeOverrides" -> {
                for (Map.Entry<String, JsonNode> entry : value.properties()) {
                    String open = entry.getValue().path("open").asString("");
                    String close = entry.getValue().path("close").asString("");
                    if (!KR_OVERRIDE_OPENS.contains(open)) {
                        return key + ": " + entry.getKey() + " — 개장은 " + String.join("·", KR_OVERRIDE_OPENS) + "만 받습니다(수집기가 "
                                + "싣는 1분봉 개장 봉이 그 + 1분뿐) — " + open;
                    }
                    if (!KR_OVERRIDE_CLOSES.contains(close)) {
                        return key + ": " + entry.getKey() + " — 마감은 " + String.join("·", KR_OVERRIDE_CLOSES) + "만 받습니다(수집기가 "
                                + "마감 봉을 싣는 마감 — 그 밖의 마감은 종가 주문이 체결되지 않음) — " + close;
                    }
                }
                return null;
            }
            case Claude1Checkpoint.AT_ET -> {
                LocalTime at = LocalTime.parse(value.asString(""));
                return at.isBefore(Claude1Checkpoint.EARLIEST) || at.isAfter(Claude1Checkpoint.LATEST)
                        ? key + ": 뉴욕 시각 " + Claude1Checkpoint.EARLIEST + "~" + Claude1Checkpoint.LATEST + " 범위여야 합니다 — "
                                + "장중 확인 작업은 그 밖의 값을 " + Claude1Checkpoint.DEFAULT_AT + "로 읽습니다 — " + at
                        : null;
            }
            default -> {
                return null;
            }
        }
    }

    /** 이 경로 아래에 키가 있는 묶음인가({@code blend} → {@code blend.groupB.topN}이 있으니 참). */
    static boolean isGroup(String path) {
        String prefix = path + ".";
        return BY_KEY.keySet().stream().anyMatch(key -> key.startsWith(prefix));
    }

    /** 검사 결과 — 정규화한 값 또는 사유. */
    record Checked(JsonNode value, String error) {
    }

    /**
     * 값 하나를 그 키의 형·범위로 검사하고 저장할 모양으로 맞춥니다(정수 키는 정수, 선택 값은 정해진 표기, 티커는 대문자·중복 제거,
     * CIK는 10자리). 틀리면 무엇을 고칠지 적은 사유.
     */
    static Checked check(Spec spec, JsonNode value) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        String key = spec.key();
        if (value == null || value.isNull()) {
            return error(key + ": 값이 없습니다");
        }
        switch (spec.type()) {
            case NUMBER, INTEGER -> {
                if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                    return error(key + ": 숫자여야 합니다");
                }
                double v = value.asDouble();
                if (spec.type() == Type.INTEGER && v != Math.rint(v)) {
                    return error(key + ": 정수여야 합니다 — " + value);
                }
                if (v < spec.min() || v > spec.max()) {
                    return error(key + ": " + plain(spec.min()) + "~" + plain(spec.max()) + " 범위여야 합니다 — " + value);
                }
                return new Checked(spec.type() == Type.INTEGER ? f.numberNode((int) v) : f.numberNode(v), null);
            }
            case BOOLEAN -> {
                return value.isBoolean() ? new Checked(f.booleanNode(value.asBoolean()), null)
                        : error(key + ": 예·아니오(true·false)여야 합니다");
            }
            case CHOICE -> {
                if (!value.isString()) {
                    return error(key + ": " + String.join(" · ", spec.options()) + " 가운데 하나여야 합니다");
                }
                String text = value.asString("").strip();
                for (String option : spec.options()) {
                    if (option.equalsIgnoreCase(text)) {
                        return new Checked(f.stringNode(option), null);
                    }
                }
                return error(key + ": " + String.join(" · ", spec.options()) + " 가운데 하나여야 합니다 — " + shown(text));
            }
            case TIME -> {
                String text = value.isString() ? value.asString("").strip() : "";
                return TIME.matcher(text).matches() ? new Checked(f.stringNode(text), null)
                        : error(key + ": HH:mm 형식(00:00~23:59)이어야 합니다 — " + shown(value.toString()));
            }
            case TICKERS -> {
                if (!value.isArray()) {
                    return error(key + ": 티커 목록이어야 합니다");
                }
                Set<String> tickers = new LinkedHashSet<>();
                // 한국 키는 6자리 종목 코드(영문 대문자·숫자 — 명세 §4-5), 미국·공통 키는 지금 티커 규칙.
                boolean kr = spec.scope() == Scope.KR;
                for (JsonNode item : value) {
                    String text = item.isString() ? item.asString("").strip().toUpperCase(Locale.ROOT) : "";
                    if (!(kr ? KR_CODE : TICKER).matcher(text).matches()) {
                        return error(key + (kr ? ": 6자리 종목 코드(영문 대문자·숫자)가 아닙니다 — " : ": 티커 형식이 아닙니다 — ")
                                + shown(item.toString()));
                    }
                    tickers.add(text);
                }
                if (tickers.size() > MAX_TICKERS) {
                    return error(key + ": 티커는 " + MAX_TICKERS + "개까지입니다");
                }
                ArrayNode out = f.arrayNode();
                tickers.forEach(out::add);
                return new Checked(out, null);
            }
            case CIKS -> {
                if (!value.isArray()) {
                    return error(key + ": CIK 목록이어야 합니다");
                }
                Set<String> ciks = new LinkedHashSet<>();
                for (JsonNode item : value) {
                    String text = item.isString() ? item.asString("") : item.isIntegralNumber() ? item.asString("") : null;
                    String cik = PaperSelectionService.normalizeCik(text);
                    if (cik == null) {
                        return error(key + ": CIK는 10자리 이하 숫자여야 합니다 — " + shown(item.toString()));
                    }
                    ciks.add(cik);
                }
                if (ciks.isEmpty()) {
                    return error(key + ": 후보 기관이 비면 선정할 수 없습니다");
                }
                if (ciks.size() > MAX_CIKS) {
                    return error(key + ": 후보 기관은 " + MAX_CIKS + "곳까지입니다");
                }
                ArrayNode out = f.arrayNode();
                ciks.forEach(out::add);
                return new Checked(out, null);
            }
            case PHRASES -> {
                return phrases(key, value, MAX_PHRASES);
            }
            case FEEDS -> {
                if (!value.isArray()) {
                    return error(key + ": 피드 키 목록이어야 합니다 — " + String.join(" · ", spec.options()));
                }
                Set<String> feeds = new LinkedHashSet<>();
                for (JsonNode item : value) {
                    String text = item.isString() ? item.asString("").strip().toLowerCase(Locale.ROOT) : "";
                    if (!spec.options().contains(text)) {
                        return error(key + ": 모르는 피드 키 — " + shown(item.toString()) + " (" + String.join(" · ",
                                spec.options()) + ")");
                    }
                    feeds.add(text);
                }
                // 빈 목록도 받습니다 — 패킷 섹션이 '꺼짐(설정) — 고른 피드 없음'으로 적습니다(수집은 계속).
                // 저장은 피드 순서(선택지 순)로 맞춥니다 — 고른 피드는 묶음이라 순서에 뜻이 없는데, 받은 순서대로 두면 같은 묶음이 다른
                // 값으로 비교돼 설정 버전·이력이 늘고 화면이 '기본값과 다름'으로 봅니다.
                ArrayNode out = f.arrayNode();
                spec.options().stream().filter(feeds::contains).forEach(out::add);
                return new Checked(out, null);
            }
            case DATE -> {
                LocalDate date = date(value);
                return date != null ? new Checked(f.stringNode(date.toString()), null)
                        : error(key + ": " + DATE_FORMAT + "이어야 합니다 — " + shown(value.toString()));
            }
            case DATE_LIST -> {
                if (!value.isArray()) {
                    return error(key + ": 날짜 목록이어야 합니다(" + DATE_FORMAT + ")");
                }
                // 날짜 묶음이라 순서에 뜻이 없습니다 — 오름차순으로 맞춰 저장해 순서만 다른 같은 묶음이 설정 판을 올리지 않게.
                java.util.TreeSet<LocalDate> dates = new java.util.TreeSet<>();
                for (JsonNode item : value) {
                    LocalDate date = date(item);
                    if (date == null) {
                        return error(key + ": " + DATE_FORMAT + "이 아닙니다 — " + shown(item.toString()));
                    }
                    dates.add(date);
                }
                if (dates.size() > MAX_DATES) {
                    return error(key + ": 날짜는 " + MAX_DATES + "개까지입니다");
                }
                ArrayNode out = f.arrayNode();
                dates.forEach(date -> out.add(date.toString()));
                return new Checked(out, null);
            }
            case DATE_TIME_MAP -> {
                String shape = key + ": {\"yyyy-MM-dd\": {\"open\": \"HH:mm\", \"close\": \"HH:mm\"}} 모양이어야 합니다";
                if (!value.isObject()) {
                    return error(shape);
                }
                java.util.TreeMap<LocalDate, String[]> entries = new java.util.TreeMap<>();
                for (Map.Entry<String, JsonNode> entry : value.properties()) {
                    LocalDate date = date(entry.getKey());
                    if (date == null) {
                        return error(key + ": 날짜 키가 " + DATE_FORMAT + "이 아닙니다 — " + shown(entry.getKey()));
                    }
                    JsonNode pair = entry.getValue();
                    Set<String> names = new LinkedHashSet<>();
                    if (pair != null && pair.isObject()) {
                        pair.propertyNames().forEach(names::add);
                    }
                    if (!names.equals(Set.of("open", "close"))) {
                        return error(key + ": " + date + " — 개장·마감 둘({\"open\": \"HH:mm\", \"close\": \"HH:mm\"})만 받습니다");
                    }
                    String open = time(pair.get("open"));
                    String close = time(pair.get("close"));
                    if (open == null || close == null) {
                        return error(key + ": " + date + " — 개장·마감은 HH:mm 형식(00:00~23:59)이어야 합니다 — "
                                + shown(pair.toString()));
                    }
                    if (open.compareTo(close) >= 0) {
                        return error(key + ": " + date + " — 마감(" + close + ")이 개장(" + open + ")보다 늦어야 합니다");
                    }
                    entries.put(date, new String[]{open, close});
                }
                if (entries.size() > MAX_DATES) {
                    return error(key + ": 날짜는 " + MAX_DATES + "개까지입니다");
                }
                ObjectNode out = f.objectNode();
                entries.forEach((date, pair) -> out.putObject(date.toString()).put("open", pair[0]).put("close", pair[1]));
                return new Checked(out, null);
            }
            case ALIAS_MAP -> {
                if (!value.isObject()) {
                    return error(key + ": {\"종목 코드\": [\"별칭\", …]} 모양이어야 합니다");
                }
                java.util.TreeMap<String, JsonNode> codes = new java.util.TreeMap<>();
                for (Map.Entry<String, JsonNode> entry : value.properties()) {
                    String code = entry.getKey().strip().toUpperCase(Locale.ROOT);
                    if (!KR_CODE.matcher(code).matches()) {
                        return error(key + ": 종목 코드는 6자리 영문 대문자·숫자여야 합니다 — " + shown(entry.getKey()));
                    }
                    if (codes.containsKey(code)) {
                        return error(key + ": 같은 종목 코드가 두 번 있습니다 — " + code);
                    }
                    Checked aliases = phrases(key + " " + code, entry.getValue(), MAX_ALIASES_PER_CODE);
                    if (aliases.error() != null) {
                        return aliases;
                    }
                    if (aliases.value().isEmpty()) {
                        return error(key + " " + code + ": 별칭이 비었습니다 — 그 종목 줄을 지우세요");
                    }
                    codes.put(code, aliases.value());
                }
                if (codes.size() > MAX_ALIAS_CODES) {
                    return error(key + ": 종목은 " + MAX_ALIAS_CODES + "개까지입니다");
                }
                ObjectNode out = f.objectNode();
                codes.forEach(out::set);
                return new Checked(out, null);
            }
            default -> {
                return error(key + ": 바꿀 수 없는 키입니다");
            }
        }
    }

    /** 날짜 형의 안내 문구. */
    private static final String DATE_FORMAT = "날짜 yyyy-MM-dd(" + DATE_MIN_TEXT + "~" + DATE_MAX_TEXT + ")";

    /** 글자 하나(또는 글자 노드)를 날짜로 — 형식(yyyy-MM-dd)·달력에 있는 날·범위가 아니면 null. */
    private static LocalDate date(JsonNode value) {
        return value != null && value.isString() ? date(value.asString("")) : null;
    }

    private static LocalDate date(String text) {
        String trimmed = text == null ? "" : text.strip();
        if (!DATE.matcher(trimmed).matches()) {
            return null;
        }
        try {
            LocalDate date = LocalDate.parse(trimmed);
            return date.isBefore(DATE_MIN) || date.isAfter(DATE_MAX) ? null : date;
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /** HH:mm 글자 노드 — 아니면 null. */
    private static String time(JsonNode value) {
        String text = value != null && value.isString() ? value.asString("").strip() : "";
        return TIME.matcher(text).matches() ? text : null;
    }

    /**
     * 낱말·구절 목록(PHRASES — 사건 뉴스 키워드, 별칭 표의 별칭): 공백은 한 칸으로 접고, 꺾쇠·제어 문자는 거절, 빈 항목은 빼고, 한 항목
     * {@value #MAX_PHRASE_CHARS}자·{@code maxItems}개까지, 대소문자만 다른 중복은 앞의 것만.
     */
    private static Checked phrases(String key, JsonNode value, int maxItems) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        if (value == null || !value.isArray()) {
            return error(key + ": 글자 목록이어야 합니다");
        }
        List<String> phrases = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode item : value) {
            if (!item.isString()) {
                return error(key + ": 글자 목록이어야 합니다 — " + shown(item.toString()));
            }
            // 공백(줄바꿈·탭 포함)을 먼저 한 칸으로 접고 남은 글자를 봅니다.
            String text = PHRASE_SPACES.matcher(item.asString("")).replaceAll(" ").strip();
            if (PHRASE_FORBIDDEN.matcher(text).find()) {
                return error(key + ": 꺾쇠(<>)·제어 문자는 쓸 수 없습니다 — " + shown(text));
            }
            if (text.isEmpty()) {
                continue;
            }
            if (text.length() > MAX_PHRASE_CHARS) {
                return error(key + ": 한 항목은 " + MAX_PHRASE_CHARS + "자까지입니다 — " + shown(text));
            }
            // 대소문자만 다른 항목은 앞의 것만 — 맞추기가 대소문자를 무시해 같은 키워드입니다.
            if (seen.add(text.toLowerCase(Locale.ROOT))) {
                phrases.add(text);
            }
        }
        if (phrases.size() > maxItems) {
            return error(key + ": 항목은 " + maxItems + "개까지입니다");
        }
        ArrayNode out = f.arrayNode();
        phrases.forEach(out::add);
        return new Checked(out, null);
    }

    /** 같은 값인가 — 숫자는 값으로(5와 5.0은 같음), 나머지는 JSON 그대로. 둘 다 없으면 같음. */
    static boolean same(JsonNode a, JsonNode b) {
        boolean aMissing = a == null || a.isNull() || a.isMissingNode();
        boolean bMissing = b == null || b.isNull() || b.isMissingNode();
        if (aMissing || bMissing) {
            return aMissing && bMissing;
        }
        if (a.isNumber() && b.isNumber()) {
            return Double.compare(a.asDouble(), b.asDouble()) == 0;
        }
        return a.equals(b);
    }

    /** 키 설명 전부(화면용). */
    static List<Map<String, Object>> views() {
        List<Map<String, Object>> out = new ArrayList<>();
        ALL.forEach(spec -> out.add(spec.view()));
        return out;
    }

    private static Checked error(String message) {
        return new Checked(null, message);
    }

    private static String plain(double value) {
        return value == Math.rint(value) ? String.valueOf((long) value) : String.valueOf(value);
    }

    private static String shown(String text) {
        return text.length() <= 40 ? text : text.substring(0, 40) + "…";
    }
}
