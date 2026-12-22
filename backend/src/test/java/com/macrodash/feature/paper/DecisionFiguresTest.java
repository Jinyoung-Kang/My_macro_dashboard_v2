package com.macrodash.feature.paper;

import com.macrodash.analytics.FigureCheck;
import com.macrodash.analytics.FigureCheck.Num;
import com.macrodash.analytics.FigureCheck.Source;
import com.macrodash.store.PaperStore;
import com.macrodash.store.PaperStore.Decision;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static com.macrodash.feature.paper.PaperFixtures.MAPPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/**
 * 결정 상세의 숫자 대조({@link DecisionFigures}, ADR 0058) — 근거를 만드는 부분(배율 선언·관리용 숫자·앞선 AI 글·그 응답의 숫자·프레임 글)과 견줄 수 없는 결정.
 * 대조 자체는 {@code FigureCheckTest}가 봅니다. 숫자는 모두 지어낸 값입니다.
 */
class DecisionFiguresTest {

    private static final int FRAME = 3;
    private static final int SETTINGS = 5;

    private FakePaperStore store;

    @BeforeEach
    void setUp() {
        store = new FakePaperStore();
        store.frameworks.put(FRAME, new PaperStore.FrameworkVersion(FRAME, FrameGraphTest.frame(), "", 0, "", null, Instant.EPOCH));
        store.settingsHistory.put(SETTINGS, new PaperStore.SettingsRow(SETTINGS, settings(true), Instant.EPOCH));
    }

    /** 한국 Claude 계좌의 자유 시점·이어받기·인용을 {@code on}으로 둔 설정(다른 계좌는 키 없음). */
    private static ObjectNode settings(boolean on) {
        ObjectNode body = MAPPER.createObjectNode();
        ObjectNode kr = body.putObject("kr").put("continuity", on).put("frameRefs", on);
        kr.putObject("claude").put("freeTiming", on);
        return body;
    }

    private static JsonNode json(String text) {
        return MAPPER.readTree(text.replace('\'', '"'));
    }

    private static Decision decision(String book, String kind, JsonNode packet, JsonNode response) {
        return decision(book, kind, packet, response, FRAME, SETTINGS);
    }

    private static Decision decision(String book, String kind, JsonNode packet, JsonNode response, Integer frame, int settings) {
        return new Decision(7, book, LocalDate.of(2026, 12, 1), kind, null, "OK", null, frame, settings, null, null, packet, null, null, response, null,
                null, List.of(), true, null, 0);
    }

    private static Source source(JsonNode packet, String id) {
        return DecisionFigures.sources(packet, json("{}"), "프레임 글").stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    /** 패킷 자료의 숫자를 '부호 값 단위' 글로. */
    private static List<String> numbers(String packet) {
        return numbers(source(json(packet), "packet"));
    }

    private static List<String> numbers(Source source) {
        return source.numbers().stream().map(DecisionFiguresTest::text).toList();
    }

    private static String text(Num n) {
        return (n.sign() + java.math.BigDecimal.valueOf(n.value()).stripTrailingZeros().toPlainString() + " " + n.unit()).strip();
    }

    // ------------------------------------------------------------------ 배율 선언

    @Test
    @DisplayName("배율: 투자자별 순매수(sessionNet·net5·net20)는 억 원 — 원으로 바꾸고 부호를 지킨다. 0은 부호가 없다")
    void investorFlowsAreHundredMillionWon() {
        assertThat(numbers("{'3_kr_macro':{'investorFlows':{'rows':[{'market':'KOSPI','foreigner':{'sessionNet':-321,'net5':12345,'net20':0}}]}}}"))
                .containsExactly("-32100000000 KRW", "+1234500000000 KRW", "0 KRW");
    }

    @Test
    @DisplayName("배율: 외국인 순매수 조건의 기준값·지금 값도 억 원 — 기준값은 앞선 AI가 쓴 숫자, 지금 값은 코드가 매긴 자료다. 다른 조건의 숫자는 단위를 모른다")
    void foreignNetConditionsAreHundredMillionWon() {
        JsonNode packet = json("{'10b_carried':{'conditions':[{'metric':'kospiForeignNet5','level':-4321,'then':'기준 1.75배','current':-987},"
                + "{'metric':'usdkrw','level':1456.7,'current':1449.8}]}}");
        assertThat(numbers(source(packet, "earlier"))).containsExactly("-432100000000 KRW", "+1456.7 UNKNOWN");
        assertThat(numbers(source(packet, "packet"))).containsExactly("-98700000000 KRW", "+1449.8 UNKNOWN");
        assertThat(source(packet, "earlier").text()).as("조건의 글도 앞선 AI 글").isEqualTo("기준 1.75배");
    }

    @Test
    @DisplayName("배율: …UsdM은 백만 달러, …TrilKrw는 조 원, 순유동성 4주 변화는 조 달러(적힌 값도 남김)")
    void currencyScales() {
        assertThat(numbers("{'8b_fundamentals':{'columns':['ticker','revenueTtmUsdM'],'rows':[['AAA',1234]]}}")).containsExactly("+1234000000 USD");
        assertThat(numbers("{'8_prices':{'columns':['code','marketCapTrilKrw'],'rows':[['000001',12.5]]}}")).containsExactly("+12500000000000 KRW");
        assertThat(numbers("{'4_regime':{'inputs':{'liquidity4w':{'value':-0.045},'nfci':{'value':-0.321}}}}"))
                .containsExactly("-45000000000 USD", "-0.045 UNKNOWN", "-0.321 UNKNOWN");
        assertThat(numbers("{'4_regime':{'inputs':{'liquidity4w':{'value':null,'asOf':null}}}}")).as("값이 없는 날 — 0을 만들지 않음").isEmpty();
    }

    @Test
    @DisplayName("배율: Pct·백분위는 %, bp는 100으로 나눈 %, 0~1로 적힌 비중·비율은 %로 바꾼 값과 적힌 값")
    void rates() {
        assertThat(numbers("{'9_portfolio':{'weightPct':12.34,'unrealizedPct':-5.6,'percentile1y':87.6}}"))
                .containsExactly("+12.34 RATE", "-5.6 RATE", "+87.6 RATE");
        assertThat(numbers("{'12_hardRules':{'slippageBp':15}}")).containsExactly("+0.15 RATE");
        assertThat(numbers("{'6_trackRecord':{'pool':[{'weight':0.125}],'groupWeightA':0.5}}"))
                .containsExactly("+12.5 RATE", "+0.125 UNKNOWN", "+50 RATE", "+0.5 UNKNOWN");
    }

    @Test
    @DisplayName("배율: 단위 칸(K·M·B·T)이 있는 줄은 그 배율을 적용한 값도 알린다 — 단위 칸이 아닌 칸의 'T'(종목 코드)와 모르는 단위는 배율이 아니다")
    void unitColumn() {
        assertThat(numbers("{'1b_calendar':{'macro':{'columns':['name','forecast','unit'],'rows':[['고용',123,'K'],['물가',3.4,'%'],['빈 줄',null,null]]}}}"))
                .containsExactly("+123 UNKNOWN", "+123000 NONE", "+3.4 UNKNOWN");
        assertThat(numbers("{'8_prices':{'columns':['ticker','close'],'rows':[['T',27.89]]}}")).containsExactly("+27.89 UNKNOWN");
    }

    @Test
    @DisplayName("한국 종목별 순매수(foreign5 등)는 주 — 원 금액과 우연히 맞지 않게. 이름이 단위를 말하지 않는 칸은 짐작하지 않는다")
    void sharesAndUnknown() {
        assertThat(numbers("{'8_prices':{'columns':['code','foreign20','institution5','close'],'rows':[['000001',-23456,7890,45600]]}}"))
                .containsExactly("-23456 QTY", "+7890 QTY", "+45600 UNKNOWN");
    }

    // ------------------------------------------------------------------ 걷기

    @Test
    @DisplayName("관리용 숫자(판·순위·줄과 메모 번호·상한·기관 번호)는 근거에서 빼고, 글이 가리키는 결정 번호·주문 번호는 남긴다 — 종목 코드 K·CAP의 값은 관리용이 아니다")
    void administrativeNumbersAreDropped() {
        assertThat(numbers("{'1_basis':{'frameworkVersion':901,'packetVersion':902,'stopWatch':{'intervalMinutes':903,'consecutiveChecks':910}},"
                + "'2_macroCards':{'items':[{'delayMinutes':911}]},'3_fred':{'series':[{'sample1y':912}]},"
                + "'11_notes':{'maxChars':904,'notes':[{'id':905,'title':'글'}]},'11b_events':{'items':[{'k':906}]},"
                + "'6_trackRecord':{'rows':[{'cik':913,'entity':914,'rank':907,'rankA':908}]},'9_portfolio':{'monthly':{'cap':909,'used':12}}}")).containsExactly("+12 UNKNOWN");
        assertThat(numbers("{'1_basis':{'sourceDecisionId':777},'10b_carried':{'fromDecision':{'id':778}},'4_portfolio':{'pending':[{'orderId':779}]},"
                + "'3c_carried':{'prevCloses':{'values':{'K':81.23,'CAP':82.34}}},'8b_fundamentals':{'fcfConversionPct':94.1}}"))
                .containsExactly("+777 UNKNOWN", "+778 UNKNOWN", "+779 UNKNOWN", "+81.23 UNKNOWN", "+82.34 UNKNOWN", "+94.1 RATE");
    }

    @Test
    @DisplayName("앞선 AI 글(지난 결정·이월·복기·이 세션 결정, 보유의 진입 논거와 이어받은 조건)은 aiWritten 근거로 따로 — 뉴스·메모와 보유의 값은 자료다")
    void earlierAiWritingIsSeparated() {
        JsonNode packet = json("{'10_recentDecisions':{'decisions':[{'targetExposurePct':41.5,'summary':'노출 41.5%'}]},"
                + "'10c_review':{'recurringErrors':['오류 1.11']},'3_night':{'summary':'밤 2.22'},'3b_decision':{'summary':'아침 3.33'},"
                + "'3c_carried':{'exposurePlan':'계획 4.44'},"
                + "'9_portfolio':{'positions':[{'price':123.4,'entry':{'thesis':'논거 5.55'},'checks':[{'metric':'AAA','level':99.9,'current':101.2}]}]},"
                + "'11_notes':{'text':'메모 6.66'},'11b_events':{'text':'뉴스 7.77'}}");
        Source earlier = source(packet, "earlier");
        assertThat(earlier.aiWritten()).isTrue();
        assertThat(earlier.text()).isEqualTo("노출 41.5%\n\n오류 1.11\n\n밤 2.22\n\n아침 3.33\n\n계획 4.44\n\n논거 5.55");
        assertThat(numbers(earlier)).containsExactly("+41.5 RATE", "+99.9 UNKNOWN");
        Source data = source(packet, "packet");
        assertThat(data.aiWritten()).isFalse();
        assertThat(data.text()).isEqualTo("메모 6.66\n\n뉴스 7.77");
        assertThat(numbers(data)).containsExactly("+123.4 UNKNOWN", "+101.2 UNKNOWN");
    }

    @Test
    @DisplayName("그 응답이 스스로 정한 숫자(목표 노출·목표 비중·매도 비율·조건 기준값)는 aiWritten 근거 — 판 번호·확신은 뺀다. 근거의 순서는 패킷·응답·앞선 글·프레임(넘치면 뒤부터 "
            + "잘림)")
    void ownNumbersAndSourceOrder() {
        JsonNode response = json("{'schemaVersion':2,'confidence':3,'targetEquityExposurePct':45.6,'desiredEquityExposurePct':50.5,"
                + "'orders':[{'targetWeightPct':7.25,'sellFraction':null},{'targetWeightPct':null,'sellFraction':0.375}],"
                + "'conditions':[{'metric':'kosdaqForeignNet','level':-1500},{'metric':'us10y','level':5.123}]}");
        List<Source> sources = DecisionFigures.sources(json("{'9_portfolio':{'nav':1000}}"), response, "프레임 글");
        assertThat(sources).extracting(Source::id).containsExactly("packet", "answer", "earlier", "frame");
        assertThat(sources).extracting(Source::aiWritten).containsExactly(false, true, true, false);
        assertThat(numbers(sources.get(1))).containsExactly("+45.6 RATE", "+50.5 RATE", "+7.25 RATE", "+37.5 RATE", "+0.375 UNKNOWN", "-150000000000 KRW",
                "+5.123 UNKNOWN");
        assertThat(sources.get(3).text()).isEqualTo("프레임 글");
    }

    @Test
    @DisplayName("견주는 글은 판단을 설명하는 칸만 — 무효화 조건·조건·감시 목록·실행 메모(모델이 새 기준을 정하는 칸)는 넣지 않는다")
    void answerFields() {
        assertThat(DecisionFigures.answer(json("{'summary':'요약','exposureRationale':'노출 근거','noTradeReason':null,'exposurePlan':'계획',"
                + "'orders':[{'thesis':'논거 하나','invalidation':'무효화','executionNote':'메모'},{'thesis':'논거 둘'}],"
                + "'conditions':[{'then':'할 일'}],'watchlist':[{'condition':'감시'}]}")))
                .isEqualTo("요약\n\n노출 근거\n\n계획\n\n논거 하나\n\n논거 둘");
        assertThat(DecisionFigures.answer(json("{'summary':' ','noTradeReason':'쉬는 까닭'}"))).isEqualTo("쉬는 까닭");
    }

    // ------------------------------------------------------------------ 어느 결정인가

    private static final JsonNode PACKET = json("{'3_kr_macro':{'investorFlows':{'rows':[{'foreigner':{'sessionNet':12345}}]}},"
            + "'10_recentDecisions':{'decisions':[{'summary':'앞 결정은 77.7%라고 적었다'}]}}");
    private static final JsonNode RESPONSE = json("{'schemaVersion':2,'summary':'외국인이 1.23조 원을 샀다. 앞 결정의 77.7%를 다시 본다. 근거 없는 66.6%도 적었다.','orders':[]}");

    @Test
    @DisplayName("프레임 글은 그 결정의 프레임 판·설정 판으로 다시 만든 것 — 자유 시점 계좌는 그 프로필로, 장중 판단·장중 확인은 결정 호출에만 붙는 절 없이")
    void rebuildsTheFrameThatWasSent() {
        assertThat(frameOf(PaperBooks.KR_CLAUDE, RuleBookService.SCHEDULED)).isEqualTo(FrameworkService.render(ClaudeBookProfile.KR_CLAUDE_FT,
                FrameGraphTest.frame(), FRAME, settings(true), true));
        String intraday = FrameworkService.render(ClaudeBookProfile.KR_CLAUDE_FT, FrameGraphTest.frame(), FRAME, settings(true), false);
        assertThat(intraday).as("인용 절이 없는 글").isNotEqualTo(frameOf(PaperBooks.KR_CLAUDE, RuleBookService.SCHEDULED));
        assertThat(frameOf(PaperBooks.KR_CLAUDE, RuleBookService.intradayKind(1))).isEqualTo(intraday);
        assertThat(frameOf(PaperBooks.KR_CLAUDE, RuleBookService.CHECKPOINT)).isEqualTo(intraday);
        assertThat(frameOf(PaperBooks.CLAUDE2, RuleBookService.MANUAL)).as("자유 시점을 켜지 않은 계좌").isEqualTo(FrameworkService.render(
                ClaudeBookProfile.US_CLAUDE2, FrameGraphTest.frame(), FRAME, settings(true), true));
    }

    private String frameOf(String book, String kind) {
        return DecisionFigures.inputs(store, decision(book, kind, PACKET, RESPONSE)).sources().get(3).text();
    }

    @Test
    @DisplayName("견줄 수 없으면 null: 규칙 계좌, 패킷이나 응답이 없는 행, 형식 검사를 지난 응답이 아닌 행(건너뜀·실패), 그때의 프레임 판·설정 판을 읽지 못한 행")
    void nothingToCompare() {
        String kind = RuleBookService.SCHEDULED;
        assertThat(DecisionFigures.inputs(store, decision(PaperBooks.KR_CLAUDE, kind, PACKET, RESPONSE))).as("견줄 수 있는 결정").isNotNull();
        for (Decision d : List.of(decision(PaperBooks.RULES, kind, PACKET, RESPONSE), decision(PaperBooks.KR_RULES, kind, PACKET, RESPONSE),
                decision(PaperBooks.KR_CLAUDE, kind, null, RESPONSE), decision(PaperBooks.KR_CLAUDE, kind, PACKET, null),
                decision(PaperBooks.KR_CLAUDE, kind, PACKET, json("{'skipped':'호출 상한','summary':'호출 상한 30'}")),
                decision(PaperBooks.KR_CLAUDE, kind, PACKET, RESPONSE, null, SETTINGS), decision(PaperBooks.KR_CLAUDE, kind, PACKET, RESPONSE, 99, SETTINGS),
                decision(PaperBooks.KR_CLAUDE, kind, PACKET, RESPONSE, FRAME, 99))) {
            assertThat(DecisionFigures.inputs(store, d)).as(d.toString()).isNull();
            assertThat(DecisionFigures.view(store, d)).isNull();
        }
    }

    @Test
    @DisplayName("끝까지: 억 원으로 적힌 순매수가 '1.23조 원'과 맞고, 앞선 AI 글에만 있는 숫자는 aiWrittenOnly로 세고, 어디에도 없는 숫자만 못 찾은 숫자다")
    void comparesTheWholeDecision() {
        assumeThat(FigureCheck.check("5.25%", List.of(new Source("s", false, "5.25%", List.of())))).as("대조 클래스가 채워진 뒤에만").isNotNull();
        Map<String, Object> view = DecisionFigures.view(store, decision(PaperBooks.KR_CLAUDE, RuleBookService.SCHEDULED, PACKET, RESPONSE));
        assertThat(view).containsEntry("checked", 3).containsEntry("matched", 2).containsEntry("missingTotal", 1).containsEntry("aiWrittenOnly", 1);
        assertThat(MAPPER.valueToTree(view.get("missing")).toString()).isEqualTo("[{\"text\":\"66.6%\",\"reason\":\"NOT_FOUND\",\"line\":null}]");
    }
}
