package com.macrodash.feature.ask;

import com.macrodash.analytics.FigureCheck;
import com.macrodash.support.AccountAnswerSource;
import com.macrodash.support.AccountAnswerSource.Card;
import com.macrodash.support.AccountAnswerSource.Row;
import com.macrodash.support.AccountAnswerSource.State;
import com.macrodash.support.AccountAnswerSource.Table;
import com.macrodash.support.AccountAnswerSource.Topic;
import com.macrodash.support.FigureChecks;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 문답의 세 응답이 시험 자료({@code src/test/resources/ask/*.json})와 같은 모양인지 봅니다(계약 §5-1) — 화면·텔레그램 갈래가 이 자료를 보고 만드므로, record를
 * 고치면 자료도 함께 고쳐야 합니다. 값은 모두 지어낸 것이고 실제 계좌의 값이 아닙니다. 칸의 순서까지 봅니다.
 */
class AskResponseShapeTest {

    private static final Path DIR = Path.of("src/test/resources/ask");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 자료를 읽어 빈칸·줄바꿈 없이 다시 쓴 글(칸 순서는 그대로). */
    private static String fixture(String name) throws IOException {
        return MAPPER.writeValueAsString(MAPPER.readTree(Files.readString(DIR.resolve(name), StandardCharsets.UTF_8)));
    }

    @Test
    @DisplayName("POST /api/ask의 답 — 줄과 근거 키, 근거 목록, 숫자 대조 칸, 쓴 횟수까지 칸 이름·순서가 자료와 같다")
    void answer() throws Exception {
        String decision = "decision:US:claude";
        String holdings = "holdings:US:claude";
        Map<String, Object> figures = FigureChecks.view("shape-test", () -> new FigureCheck.Result(7, 5, 3, 1, 2, 1,
                List.of(new FigureCheck.Missing("3.85%", FigureCheck.Reason.NOT_FOUND, 1)), 1, false));
        AskAnswer answer = new AskAnswer(true, null, null,
                List.of(new AskAnswer.Line("Claude 계좌는 12-21 세션 결정에서 새로 사지 않았습니다. 목표 노출은 45%이고 지금 노출은 44.2%라 더 살 폭이 작다고 적었습니다.",
                                List.of(decision, holdings)),
                        new AskAnswer.Line("보유 AAA의 스탑은 $118.40이고 지금 가격 $125.95에서 -5.99% 거리입니다. 결정문은 신용 스프레드 3.85%를 관망의 이유로 들었습니다.",
                                List.of(holdings, decision))),
                "다음 결정에서 살지는 자료에 없습니다.",
                List.of(new AskAnswer.SourceView(decision, "Claude 계좌(미국) 정기 결정 · 2026-12-21 세션", "2026-12-21 22:46 KST", "/paper/us/decisions", true),
                        new AskAnswer.SourceView(holdings, "Claude 계좌(미국) 보유와 스탑", "2026-12-22 06:10 KST", "/paper/us/holdings", true),
                        new AskAnswer.SourceView("regime", "국면 판정", null, null, false)),
                List.of("DECISION", "HOLDINGS", "REGIME"), "US", figures, "claude-sonnet-5-6", "2026-12-22 06:15 KST", new AskAnswer.Quota(3, 40));

        assertThat(MAPPER.writeValueAsString(answer)).isEqualTo(fixture("answer-full.json"));
    }

    @Test
    @DisplayName("GET /api/ask/status의 응답이 자료와 같다")
    void status() throws Exception {
        assertThat(MAPPER.writeValueAsString(new AskStatus(true, null, new AskAnswer.Quota(3, 40), true))).isEqualTo(fixture("status.json"));
    }

    @Test
    @DisplayName("GET /api/ask/account의 카드가 자료와 같다 — 시각은 ISO 글, 모르는 값은 null, 표의 칸 수는 머리글과 같음")
    void accountCard() throws Exception {
        Card card = new Card(Topic.ISA_BALANCE, State.OK, "ISA 잔고", Instant.parse("2026-12-22T06:30:00Z"),
                "직전 종가 기준 — 화면의 ISA 탭은 실시간 가격이라 다를 수 있습니다",
                List.of(new Row("현금", "1,000,000원"), new Row("평가액", null)),
                List.of(new Table("보유", List.of("종목", "수량", "직전 종가", "평가액"),
                        List.of(List.of("가짜종목A(000001)", "10주", "10,000원", "100,000원"), Arrays.asList("가짜종목B(000002)", "5주", null, null)))),
                List.of("가격을 모르는 종목 1개: 가짜종목B(000002)"), "/paper/kr/isa");

        assertThat(MAPPER.writeValueAsString(card)).isEqualTo(fixture("account-card.json"));
        card.tables().forEach(table -> assertThat(table.rows()).allSatisfy(row -> assertThat(row).hasSameSizeAs(table.columns())));
    }

    @Test
    @DisplayName("요청은 질문·시장·앞 답의 주제만 읽는다 — previous가 없어도 된다")
    void question() throws Exception {
        assertThat(MAPPER.readValue("{\"question\":\"왜 안 샀어?\",\"market\":\"US\",\"previous\":{\"topics\":[\"DECISION\"],\"market\":\"US\"}}", AskQuestion.class))
                .isEqualTo(new AskQuestion("왜 안 샀어?", "US", new AskQuestion.Previous(List.of("DECISION"), "US")));
        assertThat(MAPPER.readValue("{\"question\":\"왜 안 샀어?\"}", AskQuestion.class)).isEqualTo(new AskQuestion("왜 안 샀어?", null, null));
    }

    @Test
    @DisplayName("계좌 카드의 주제와 상태 이름은 화면과 맞춘 값 그대로")
    void names() {
        assertThat(AccountAnswerSource.Topic.values()).extracting(Enum::name)
                .containsExactly("REAL_STATUS", "REAL_ORDERS", "REAL_VALUATION", "ISA_PENDING", "ISA_BALANCE");
        assertThat(AccountAnswerSource.State.values()).extracting(Enum::name).containsExactly("OK", "OFF", "EMPTY", "UNAVAILABLE");
    }
}
