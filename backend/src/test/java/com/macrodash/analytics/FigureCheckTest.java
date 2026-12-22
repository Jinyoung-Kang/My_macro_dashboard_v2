package com.macrodash.analytics;

import com.macrodash.analytics.FigureCheck.Line;
import com.macrodash.analytics.FigureCheck.Missing;
import com.macrodash.analytics.FigureCheck.Num;
import com.macrodash.analytics.FigureCheck.Reason;
import com.macrodash.analytics.FigureCheck.Result;
import com.macrodash.analytics.FigureCheck.Source;
import com.macrodash.analytics.FigureCheck.Unit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;

/**
 * 숫자 대조(ADR 0058) — 표기 읽기, 대조 대상 고르기, 허용오차·단위·부호, 계산값의 범위, 세는 법, 긴 글.
 * 숫자와 문장은 시험용으로 지은 것입니다(공개 저장소에 운영 결정의 글을 싣지 않음).
 */
class FigureCheckTest {

    // ── 도우미 ──────────────────────────────────────────────

    /** 읽은 숫자를 {@code 표기=값 단위 부호 ~폭}으로. 견주지 않는 것은 {@code 표기=-}. 단위가 없으면 비우고, 조·억·만만 있으면 AMOUNT. */
    private static List<String> read(String text) {
        List<String> out = new ArrayList<>();
        for (FigureCheck.Token token : new FigureCheck.Reader(text, text.length()).tokens()) {
            StringBuilder row = new StringBuilder(token.text(text)).append('=');
            if (token.skipped()) {
                out.add(row.append('-').toString());
                continue;
            }
            row.append(plain(token.value()));
            if (token.measure() != FigureCheck.Measure.NONE) {
                row.append(' ').append(token.measure());
            }
            if (token.sign() != FigureCheck.Sign.UNKNOWN) {
                row.append(token.sign() == FigureCheck.Sign.PLUS ? " +" : " -");
            }
            if (token.band() > 0) {
                row.append(" ~").append(plain(token.band()));
            }
            out.add(row.toString());
        }
        return out;
    }

    private static String plain(double value) {
        return new BigDecimal(value).round(new MathContext(12)).stripTrailingZeros().toPlainString();
    }

    private static Source text(String text) {
        return new Source("자료", false, text, null);
    }

    private static Source nums(Num... nums) {
        return new Source("자료", false, null, List.of(nums));
    }

    private static Num num(double value, Unit unit) {
        return new Num(value, unit, ' ');
    }

    private static Result check(String answer, Source... sources) {
        return FigureCheck.check(answer, List.of(sources));
    }

    private static List<String> missing(Result result) {
        return result.missing().stream().map(Missing::text).toList();
    }

    /** 답의 숫자 하나가 자료의 값 하나와 맞는지. 견줄 대상이 아니면 시험이 잘못 쓰인 것입니다. */
    private static boolean found(String answer, double value, Unit unit) {
        Result result = check(answer, nums(num(value, unit)));
        assertThat(result.checked()).as(answer).isEqualTo(1);
        return result.matched() == 1;
    }

    // ── 표기 ────────────────────────────────────────────────

    @Test
    @DisplayName("배율과 통화 — 조·억·만과 이어 쓴 '1조 2,000억', 신문 표기 '1천200억'·'8만5천', 통화 기호와 K·M·B")
    void readsScalesAndCurrencies() {
        assertThat(read("매출 3.4조 원, 이익 7,350억원, 자사주 1조 2,400억원")).containsExactly(
                "3.4조 원=3400000000000 KRW", "7,350억원=735000000000 KRW", "1조 2,400억원=1240000000000 KRW");
        assertThat(read("2조3천억원, 1천250억달러, 8만5천원, 1만2350원, 1억 2,345만 6,789원")).containsExactly(
                "2조3천억원=2300000000000 KRW", "1천250억달러=125000000000 USD", "8만5천원=85000 KRW", "1만2350원=12350 KRW",
                "1억 2,345만 6,789원=123456789 KRW");
        assertThat(read("시총 6조달러, 5백만 달러, 9.3만, 47K")).containsExactly(
                "6조달러=6000000000000 USD", "5백만 달러=5000000 USD", "9.3만=93000 AMOUNT", "47K=47000");
        assertThat(read("3.25 조 원, 3.25 억원, 3.25 만주, 5십억 원, 3천500억원, 5백 명, 1만 2,350달러, 1만 2,350엔")).containsExactly(
                "3.25 조 원=3250000000000 KRW", "3.25 억원=325000000 KRW", "3.25 만주=32500 QTY", "5십억 원=5000000000 KRW",
                "3천500억원=350000000000 KRW", "5백 명=500 QTY", "1만 2,350달러=12350 USD", "1만 2,350엔=12350 OTHER_CURRENCY");
        assertThat(read("$1.7B, $350M, US$12.5bn, -$3.4B, $-3.4B, €2.1b, 12.5 million")).containsExactly(
                "$1.7B=1700000000 USD", "$350M=350000000 USD", "US$12.5bn=12500000000 USD", "-$3.4B=3400000000 USD -",
                "$-3.4B=3400000000 USD -", "€2.1b=2100000000 OTHER_CURRENCY", "12.5 million=12500000");
        assertThat(read("{\"equity\":1.0125E8,\"net\":-3.25E+12,\"drift\":1.25E-3}, 1.5e9x")).as("큰 수를 적은 JSON").containsExactly(
                "1.0125E8=101250000", "-3.25E+12=3250000000000 -", "1.25E-3=0.00125", "1.5=1.5", "9x=-");
        assertThat(read("12.5 thousand, 12.5 mn, 12.5 billion, 12.5bn, 12.5 trillion, 12.5tn, 12.5 bnp")).containsExactly("12.5 thousand=12500",
                "12.5 mn=12500000", "12.5 billion=12500000000", "12.5bn=12500000000", "12.5 trillion=12500000000000", "12.5tn=12500000000000",
                "12.5=12.5");
    }

    @Test
    @DisplayName("딴 숫자는 잇지 않는다 — 앞에 소수가 있거나 통화가 끝난 '1.5조 2,000억'·'1조원 2,000억원', 작아지지 않는 '3조 5조', 단위 없는 '1조 2000'")
    void keepsSeparateFiguresApart() {
        assertThat(read("1.5조 2,000억")).containsExactly("1.5조=1500000000000 AMOUNT", "2,000억=200000000000 AMOUNT");
        assertThat(read("1조원 2,000억원")).containsExactly("1조원=1000000000000 KRW", "2,000억원=200000000000 KRW");
        assertThat(read("3조 5조")).containsExactly("3조=3000000000000 AMOUNT", "5조=5000000000000 AMOUNT");
        assertThat(read("1조 2345")).containsExactly("1조=1000000000000 AMOUNT", "2345=2345");
        assertThat(read("1만 2,350 돌파")).containsExactly("1만=10000 AMOUNT", "2,350=2350");
    }

    @Test
    @DisplayName("비율·배수·수량 — %·%p·bp는 % 값으로, 조사가 붙어도 단위로")
    void readsRatesAndCounts() {
        assertThat(read("0.35%p, 0.35 %포인트, 35bp, 12.5bp로, 4.25퍼센트, 3.1 퍼센트포인트")).containsExactly("0.35%p=0.35 RATE",
                "0.35 %포인트=0.35 RATE", "35bp=0.35 RATE", "12.5bp=0.125 RATE", "4.25퍼센트=4.25 RATE", "3.1 퍼센트포인트=3.1 RATE");
        assertThat(read("25bps, 25 베이시스포인트, 0.35pp, 315pt, 1,210 USD, 1,210KRW, 315위안, 315 유로, 3.1% peak")).containsExactly(
                "25bps=0.25 RATE", "25 베이시스포인트=0.25 RATE", "0.35pp=0.35 RATE", "315pt=315", "1,210 USD=1210 USD",
                "1,210KRW=1210 KRW", "315위안=315 OTHER_CURRENCY", "315 유로=315 OTHER_CURRENCY", "3.1%=3.1 RATE");
        assertThat(read("0.35% 포인트, 1,250개, 3.5개월, 315 bonds, 315 Korea, 1,210 USDT, 25 베이시스 확대, 2.75 x 3.25")).containsExactly(
                "0.35% 포인트=0.35 RATE", "1,250개=1250 QTY", "3.5=3.5", "315=315", "315=315", "1,210=1210", "25=25", "2.75=2.75", "3.25=3.25");
        assertThat(read("1,210 원을 1,210 원은 1,210 원으로 1,210 원부터 1,210 달러를 1,210 원으뜸")).as("띄어 쓴 단위 뒤의 조사").containsExactly(
                "1,210 원=1210 KRW", "1,210 원=1210 KRW", "1,210 원=1210 KRW", "1,210 원=1210 KRW", "1,210 달러=1210 USD", "1,210=1210");
        assertThat(read("PER 17.5배, 2.75x, 4,820계약, 1,250주를, 69만주, 24만 주를")).containsExactly("17.5배=17.5 MULT", "2.75x=2.75 MULT",
                "4,820계약=4820 QTY", "1,250주=1250 QTY", "69만주=690000 QTY", "24만 주=240000 QTY");
    }

    @Test
    @DisplayName("부호 — +·−(U+2212)·줄표는 읽고, 앞말에 붙은 하이픈·범위의 줄·±는 부호가 아니다")
    void readsSigns() {
        assertThat(read("+4.51% −0.94% –2.1% (-1.37%) ±0.75% 0.00%")).containsExactly("+4.51%=4.51 RATE +", "−0.94%=0.94 RATE -",
                "–2.1%=2.1 RATE -", "-1.37%=1.37 RATE -", "±0.75%=0.75 RATE", "0.00%=0 RATE");
        assertThat(read("KOSPI-2.55%, 1,310달러-1,450달러, (5,120)-0.41%, 코스닥 -0.41%")).containsExactly("2.55%=2.55 RATE",
                "1,310달러=1310 USD", "1,450달러=1450 USD", "5,120=5120", "0.41%=0.41 RATE", "-0.41%=0.41 RATE -");
        assertThat(read("- 3.12% 상승")).as("목록 표시").containsExactly("3.12%=3.12 RATE");
        for (char minus : "-\u2212\u2013\u2010\u2011\uff0d".toCharArray()) {
            assertThat(read(minus + "3.12%")).as("U+%04X", (int) minus).containsExactly(minus + "3.12%=3.12 RATE -");
        }
    }

    @Test
    @DisplayName("범위 — 앞 숫자가 뒤의 단위와 배율을 물려받는다. 한쪽만 띄운 -는 부호")
    void rangeInheritsUnit() {
        assertThat(read("3.25~3.5%")).containsExactly("3.25=3.25 RATE", "3.5%=3.5 RATE");
        assertThat(read("3.25-3.5%")).containsExactly("3.25=3.25 RATE", "3.5%=3.5 RATE");
        assertThat(read("3.25 - 3.5%")).containsExactly("3.25=3.25 RATE", "3.5%=3.5 RATE");
        assertThat(read("12~25bp")).containsExactly("12=0.12 RATE", "25bp=0.25 RATE");
        assertThat(read("3.25∼3.5%, 3.25～3.5%")).containsExactly("3.25=3.25 RATE", "3.5%=3.5 RATE", "3.25=3.25 RATE", "3.5%=3.5 RATE");
        assertThat(read("1~2.5조 원")).containsExactly("1=1000000000000 KRW", "2.5조 원=2500000000000 KRW");
        assertThat(read("-3.5~-2.5조 원")).containsExactly("-3.5=3500000000000 KRW -", "-2.5조 원=2500000000000 KRW -");
        assertThat(read("9,500~1.2만 원")).as("앞이 뒤보다 커지면 배율은 물려받지 않는다").containsExactly("9,500=9500 KRW", "1.2만 원=12000 KRW");
        assertThat(read("-3.5~-2.1%")).containsExactly("-3.5=3.5 RATE -", "-2.1%=2.1 RATE -");
        assertThat(read("3.5 -1.25%")).containsExactly("3.5=3.5", "-1.25%=1.25 RATE -");
        assertThat(read("6,810~6,940 사이")).containsExactly("6,810=6810", "6,940=6940");
    }

    @Test
    @DisplayName("'~원대' — 0이 아닌 끝자리의 폭. '대비'·'대형'은 폭이 아니다")
    void readsBands() {
        assertThat(read("1,470원대, 1,400원대로, 4.8%대다, 3.2조원대, 1,470원 대의")).containsExactly("1,470원대=1470 KRW ~10",
                "1,400원대=1400 KRW ~100", "4.8%대=4.8 RATE ~0.1", "3.2조원대=3200000000000 KRW ~100000000000", "1,470원 대=1470 KRW ~10");
        assertThat(read("1,470원 대비 1,480 대형주")).containsExactly("1,470원=1470 KRW", "1,480=1480");
    }

    @Test
    @DisplayName("함정 — 다음 낱말의 첫 글자를 단위로 읽지 않는다")
    void nextWordIsNotAUnit() {
        assertThat(read("123 조건")).containsExactly("123=123");
        assertThat(read("10/31 조기 폐장")).containsExactly("10/31=-");
        assertThat(read("456 초과")).containsExactly("456=456");
        assertThat(read("789 위(거리 3.1%)")).containsExactly("789=789", "3.1%=3.1 RATE");
        assertThat(read("11/27 개장, 12/22 만기")).containsExactly("11/27=-", "12/22=-");
        assertThat(read("1,210 원유, 850 엔비디아, 315 개선, 315 억제, 850 주가, 1,210 유로존, 315 일본, 850 호가, 300 조만간")).containsExactly(
                "1,210=1210", "850=850", "315=315", "315=315", "850=850", "1,210=1210", "315=315", "850=850", "300=300");
        assertThat(read("경제 3.85% 성장, 문제 125건")).as("'제3'이 아닌 '경제 3'").containsExactly("3.85%=3.85 RATE", "125건=125 QTY");
        assertThat(read("4,210\n원자재")).as("줄이 바뀌면 단위가 아니다").containsExactly("4,210=4210");
        for (char space : " \t\u00a0\u202f\u2009\u3000".toCharArray()) {
            assertThat(read("4,210" + space + "원")).as("U+%04X", (int) space).containsExactly("4,210" + space + "원=4210 KRW");
        }
    }

    @Test
    @DisplayName("함정 — 배율·기간·순위와 첫 글자가 같은 낱말은 붙여 써도 숫자만 읽는다")
    void gluedWordsAreNotUnits() {
        for (String word : List.of("조건", "조기", "조정", "조치", "조사", "조항", "조금", "조합", "조절", "조직", "조선", "만큼", "만약", "만기", "만족",
                "만에 하나", "백신", "천장", "천연", "천정", "일부", "일반", "일정", "일변", "일별", "분할", "분류", "분산", "분석", "분배", "분포", "초과", "초반",
                "초기", "초순", "초입", "초저", "차이", "차익", "차감", "차단", "차량", "호가", "위험", "위로 ", "위에서", "배럴", "배당", " 주가",
                " 주도", " 주의", " 주로", " 배경", " 배럴당", " 개선", " 천천히", " 만일", " 위험", " 원칙", " 이상 주문")) {
            assertThat(read("315" + word)).as(word).containsExactly("315=315");
        }
        assertThat(read("1,210 주선")).containsExactly("1,210=1210");
    }

    @Test
    @DisplayName("함정 — '6500만 충족'의 '만'은 조사일 수 있어 배율 없이 한 번 더 찾는다. 조·억에는 하지 않는다")
    void particleManIsReadTwice() {
        Result result = check("6500만 충족한다", nums(num(6500, Unit.NONE)));
        assertThat(result.matched()).isEqualTo(1);
        assertThat(check("6500만 충족한다", nums(num(65_000_000, Unit.KRW))).matched()).isEqualTo(1);
        assertThat(missing(check("+3.21조", nums(num(3.21, Unit.NONE))))).containsExactly("+3.21조");
        assertThat(missing(check("6500만 원", nums(num(6500, Unit.NONE))))).as("통화가 붙으면 배율").containsExactly("6500만 원");
    }

    @Test
    @DisplayName("견주지 않는다 — 날짜·시각은 한 덩이로 하나")
    void skipsDates() {
        for (String text : List.of("2026-12-22 07:50", "2026-12-22T07:50:12.5Z", "2026-12-22 07:50+09:00", "2026/12/22", "2026.12.22", "26.12.22",
                "2026-12", "2026년 12월 22일", "2026년12월22일", "26년 12월", "12월 22일", "12월", "2026년", "2026~2027년", "2026~27년",
                "2026-2027", "2026~2027", "12-22", "12/22", "12/31", "1/1", "12/22/2026", "07:50", "07:50:12", "9시 30분",
                "9시30분", "14시", "2026", "1999")) {
            assertThat(read(text)).as(text).containsExactly(text + "=-");
        }
        for (char day : "월화수목금토일".toCharArray()) {
            assertThat(read("12.22(" + day + "), 12.23 (" + day + ")")).containsExactly("12.22=-", "12.23=-");
        }
        assertThat(read("13/22, 12/32")).as("달·날짜의 범위 밖").containsExactly("13=13", "22=22", "12=12", "32=32");
        assertThat(read("12.22(전일), 12.22 (3.1%)")).containsExactly("12.22=12.22", "12.22=12.22", "3.1%=3.1 RATE");
        assertThat(read("9시 315분, 9시 45")).containsExactly("9시=-", "315분=-", "9시=-", "45=45");
        assertThat(read("12월 22억, 3:1")).containsExactly("12월=-", "22억=2200000000 AMOUNT", "3=3", "1=1");
    }

    @Test
    @DisplayName("견주지 않는다 — 이름 속 숫자·코드·규칙 번호·만기·순위·개수·분수·근거 번호는 한 덩이로 하나")
    void skipsNamesAndLabels() {
        for (String text : List.of("S&P 500", "S&P 500.", "닛케이 225,", "KOSPI200", "코스피 200", "KODEX 200", "13F", "10Y-2Y", "T10Y3M", "10-K",
                "kr-ft-3", "us10y", "11c_reading", "v1.2.3", "1.2.3", "E6-R33", "P12", "012340", "(345670)", "345670", "0001A0", "10년물",
                "2년물", "200일선", "20일 이동평균", "52주 신고가", "20거래일", "3~5일", "3-5 영업일", "6개월", "3위", "2단계", "제3자", "#12",
                "35종목", "12건", "20주", "3가지", "1/3", "[3]", "[1, 4]", "1. 첫째", "2) 둘째", "123456789012345678901",
                "10-Q", "2Y", "30Y", "3M-10Y", "5 일간", "5 일째", "5 일전", "5 일뒤", "5 일후", "10 년말", "3 차례", "3~5 종목", "앞줄\n  1. 첫째",
                "S&amp;P 500", "MSCI-25A", "T10Y2Y,", "1-2-3 단계", "제 3 자", "2026년물", "[7,12]")) {
            assertThat(read(text)).as(text).hasSize(1).allMatch(row -> row.endsWith("=-"));
        }
        Result result = check("S&P 500은 2026-12-22 07:50에 6,120.4였다", text("6,120.4"));
        assertThat(result.total()).isEqualTo(3);
        assertThat(result.notChecked()).isEqualTo(2);
    }

    @Test
    @DisplayName("이름·날짜처럼 보여도 값인 것은 읽는다")
    void valuesThatLookLikeLabels() {
        assertThat(read("S&P 500 6,120.4, KOSPI200 812.35")).containsExactly("500=-", "6,120.4=6120.4", "200=-", "812.35=812.35");
        assertThat(read("코스피 2,130.5 코스피 500원")).containsExactly("2,130.5=2130.5", "500원=500 KRW");
        assertThat(read("345670주, 2050원, 2050.3포인트, $2050, 3-5%, 2,026")).containsExactly("345670주=345670 QTY", "2050원=2050 KRW",
                "2050.3포인트=2050.3", "$2050=2050 USD", "3=3 RATE", "5%=5 RATE", "2,026=2026");
        for (String tail : List.of("선", "대", " 위", " 아래", " 이상", " 이하", " 초과", " 미만", "~2125")) {
            assertThat(read("2050" + tail).getFirst()).as(tail).isNotEqualTo("2050=-").startsWith("2050").contains("=2050");
        }
        assertThat(read("+2050")).containsExactly("+2050=2050 +");
        assertThat(read("(345670주), [315], [1, 315]")).containsExactly("345670주=345670 QTY", "315=315", "1=1", "315=315");
        assertThat(read("315종목, 315회")).as("개수로 보는 것은 100 미만").containsExactly("315=315", "315=315");
        assertThat(read("문장 끝 45. 다음")).containsExactly("45=45");
    }

    // ── 대상 ────────────────────────────────────────────────

    @Test
    @DisplayName("대상은 유효숫자 3자리, 돈이나 조·억·만이 붙으면 2자리 — 소수점이 없으면 끝의 0은 세지 않고, 수량 2자리는 뺀다")
    void picksTargets() {
        Source other = nums(num(7, Unit.NONE));
        for (String text : List.of("3.85%", "123", "70,900", "1.05배", "12.0%", "45달러", "$1.7B", "24억", "9.3만", "15조 엔", "125만주")) {
            assertThat(check(text, other).checked()).as(text).isEqualTo(1);
        }
        for (String text : List.of("3.8%", "0.05%", "1,200", "12,000", "47K", "15배", "45유로", "3조 원", "69만주", "1,200주")) {
            Result result = check(text, other);
            assertThat(result.checked()).as(text).isZero();
            assertThat(result.notChecked()).as(text).isEqualTo(1);
        }
    }

    // ── 맞음 ────────────────────────────────────────────────

    @Test
    @DisplayName("적은 끝자리의 반 단위 안이면 맞다 — 경계 안팎")
    void halfUnitTolerance() {
        assertThat(found("5.13%", 5.125, Unit.RATE)).isTrue();
        assertThat(found("5.13%", 5.1249, Unit.RATE)).isFalse();
        assertThat(found("5.12%", 5.125, Unit.RATE)).isTrue();
        assertThat(found("24억 원", 2.35e9, Unit.KRW)).isTrue();
        assertThat(found("24억 원", 2.349e9, Unit.KRW)).isFalse();
        assertThat(found("24억 원", 2.45e9, Unit.KRW)).isTrue();
        assertThat(found("24억 원", 2.451e9, Unit.KRW)).as("2자리는 버림을 받지 않는다").isFalse();
    }

    @Test
    @DisplayName("상대 허용오차는 없다 — 0.5%만 다른 네 자리 숫자도 못 찾음")
    void noRelativeTolerance() {
        assertThat(found("6,412", 6412, Unit.NONE)).isTrue();
        assertThat(found("6,412", 6440, Unit.NONE)).isFalse();
        assertThat(found("6,412", 6411, Unit.NONE)).isFalse();
    }

    @Test
    @DisplayName("끝자리를 버린 값과 '~원대'도 맞다")
    void truncationAndBand() {
        assertThat(found("6,412", 6412.93, Unit.NONE)).isTrue();
        assertThat(found("6,412", 6413, Unit.NONE)).isFalse();
        assertThat(found("6,413", 6412.4, Unit.NONE)).as("올림은 아니다").isFalse();
        assertThat(found("1,470원대", 1478.6, Unit.KRW)).isTrue();
        assertThat(found("1,470원대", 1480, Unit.KRW)).isFalse();
        assertThat(found("1,470원", 1478.6, Unit.KRW)).isFalse();
    }

    @Test
    @DisplayName("단위가 둘 다 있으면 같아야 하고, 한쪽이 없으면 맞다. 조·억·만만 붙은 수는 돈이나 수량")
    void units() {
        assertThat(found("3.85%", 3.85, Unit.RATE)).isTrue();
        assertThat(found("3.85%", 3.85, Unit.MULT)).isFalse();
        assertThat(found("1,470원", 1470, Unit.USD)).isFalse();
        assertThat(found("3.85%", 3.85, Unit.NONE)).isTrue();
        assertThat(found("3.85%", 3.85, Unit.UNKNOWN)).isTrue();
        assertThat(found("3.85", 3.85, Unit.MULT)).isTrue();
        assertThat(found("32.5만", 325_000, Unit.QTY)).isTrue();
        assertThat(found("32.5만", 325_000, Unit.USD)).isTrue();
        assertThat(found("32.5만", 325_000, Unit.RATE)).isFalse();
        assertThat(check("32.5만", text("325,000%")).matched()).isZero();
        assertThat(check("325,000%", text("32.5만")).matched()).isZero();
        assertThat(check("325,150원", text("32.515만")).matched()).as("자료 쪽이 만만 붙은 수").isEqualTo(1);
        assertThat(found("3.85%", 3.85, null)).as("단위를 비우면 모름으로").isTrue();
    }

    @Test
    @DisplayName("배율은 추측하지 않는다 — 억 원 단위로 담은 값은 배율을 적용해 넘겨야 맞다")
    void scaleIsDeclaredNotGuessed() {
        assertThat(found("+1.24조 원", 12_400, Unit.NONE)).isFalse();
        assertThat(found("+1.24조 원", 1.24e12, Unit.KRW)).isTrue();
        assertThat(check("+1.24조 원", text("외국인 12,400억 원 순매수")).matched()).isEqualTo(1);
    }

    @Test
    @DisplayName("부호 다름은 답에 부호를 적었고 자료의 부호가 모두 반대로 알려졌을 때만 — 하나라도 같거나 모르면 맞다")
    void signs() {
        Num minus = new Num(1.37, Unit.RATE, '-');
        Num plus = new Num(1.37, Unit.RATE, '+');
        assertThat(check("+1.37%", nums(minus)).missing()).containsExactly(new Missing("+1.37%", Reason.SIGN, null));
        assertThat(check("-1.37%", nums(plus)).missing()).containsExactly(new Missing("-1.37%", Reason.SIGN, null));
        assertThat(check("−1.37%", nums(plus, minus)).matched()).isEqualTo(1);
        assertThat(check("+1.37%", nums(minus, num(1.37, Unit.RATE))).matched()).as("하나는 모름").isEqualTo(1);
        assertThat(check("1.37%", nums(minus)).matched()).as("부호를 안 적음").isEqualTo(1);
        assertThat(check("+1.37%", text("1.37% 하락")).matched()).as("낱말로는 판정하지 않음").isEqualTo(1);
        assertThat(check("+1.37%", text("등락률 -1.37%")).missing()).containsExactly(new Missing("+1.37%", Reason.SIGN, null));
        assertThat(check("+1.52%", nums(minus)).missing()).containsExactly(new Missing("+1.52%", Reason.NOT_FOUND, null));
        assertThat(check("+0.004달러와 -1.37%", nums(new Num(-1.37, Unit.RATE, ' '))).matched()).as("음수로 넘겨도 크기만").isEqualTo(1);
    }

    @Test
    @DisplayName("자료의 글에서는 연도·종목 코드처럼 보이는 값도 숫자로 읽는다 — 답에서는 견주지 않는다")
    void ambiguousFiguresCountInSources() {
        assertThat(check("2,053원", text("종가 2053")).matched()).isEqualTo(1);
        assertThat(check("2,051.12", text("price: 2051.12")).matched()).isEqualTo(1);
        assertThat(check("125,310주", text("volume: 125310")).matched()).isEqualTo(1);
        assertThat(check("3.5억", text("AUM 350M")).matched()).isEqualTo(1);
        assertThat(check("12,340원", text("종목 012340, 비중 4.5%")).matched()).as("0으로 시작하면 코드").isZero();
        assertThat(check("125,310원", text("종목(125310), 비중 4.5%")).matched()).as("괄호 안의 여섯 자리도 코드").isZero();
        assertThat(check("25.0배", text("PER 25x, 비중 4.5%")).matched()).isEqualTo(1);
        assertThat(check("2053과 125310, 2051.12과 350M", text("2053, 125310, 2051.12, 350M")).checked()).isZero();
    }

    // ── 계산값 ──────────────────────────────────────────────

    @Test
    @DisplayName("계산값 — 이미 맞은 두 수의 차·합·증감률·비중·배수, 100에서 뺀 값")
    void computedValues() {
        Source rates = nums(num(31.4, Unit.RATE), num(18.25, Unit.RATE));
        Source won = nums(num(5120, Unit.KRW), num(6410, Unit.KRW));
        for (String answer : List.of("31.4%와 18.25%의 차이는 13.15%p", "31.4%와 18.25%를 더하면 49.65%", "31.4%를 빼면 68.6%")) {
            assertThat(check(answer, rates).computed()).as(answer).isEqualTo(1);
        }
        for (String answer : List.of("5,120원에서 6,410원으로 25.2%", "6,410원에서 5,120원으로 20.1%", "5,120원은 6,410원의 79.9%",
                "5,120원에서 6,410원으로 1.25배", "차액 1,290원(5,120원 → 6,410원)")) {
            Result result = check(answer, won);
            assertThat(result.computed()).as(answer).isEqualTo(1);
            assertThat(result.missingTotal()).as(answer).isZero();
        }
        assertThat(check("1,290원 줄었다(6,410원 → 5,120원)", won).computed()).as("짝의 차례는 상관없다").isEqualTo(1);
        assertThat(check("5,120에서 6,410원으로 1,290원", won).computed()).as("한쪽 단위만 적음").isEqualTo(1);
        assertThat(check("5,120원에서 6,410으로 1,290원", won).computed()).as("한쪽 단위만 적음").isEqualTo(1);
        assertThat(check("5,120원에서 6,410원으로 1.35배", won).computed()).isZero();
        assertThat(check("5,120원에서 6,410원으로 1,290달러", won).computed()).as("차의 단위가 다름").isZero();
        assertThat(check("5,120원에서 31.4%로 5,151", won, rates).computed()).as("단위가 다른 둘은 재료가 아님").isZero();
    }

    @Test
    @DisplayName("계산값은 자료의 값으로 셈해도, 답에 반올림해 적은 값으로 셈해도 맞다")
    void computedFromRoundedOperands() {
        Source source = nums(num(31.44, Unit.RATE), num(18.16, Unit.RATE), num(0, Unit.RATE));
        assertThat(check("31.4%와 18.2%, 차이 13.28%p", source).computed()).as("31.44 − 18.16").isEqualTo(1);
        assertThat(check("31.4%와 18.2%, 차이 13.20%p", source).computed()).as("31.4 − 18.2").isEqualTo(1);
        assertThat(check("31.4%와 18.2%, 차이 13.24%p", source).computed()).as("31.44 − 18.2").isEqualTo(1);
        assertThat(check("31.4%와 18.2%, 차이 13.36%p", source).computed()).isZero();
        assertThat(check("31.4%를 빼면 68.60%", source).computed()).isEqualTo(1);
        assertThat(check("31.4%를 빼면 68.56%", source).computed()).isEqualTo(1);
        assertThat(check("0%에서 31.4%로 3.27배", source).computed()).as("0으로는 나누지 않는다").isZero();
    }

    @Test
    @DisplayName("계산값의 재료는 같은 문장과 바로 앞 문장까지 — 두 문장 앞·뒤 문장·못 찾은 숫자·근거에만 있는 수는 재료가 아니다")
    void computedScope() {
        Source source = nums(num(31.4, Unit.RATE), num(18.25, Unit.RATE), num(77.7, Unit.RATE));
        assertThat(check("31.4%다. 18.25%이고 차이는 13.15%p다.", source).computed()).as("바로 앞 문장").isEqualTo(1);
        assertThat(check("31.4%와 18.25%다.\n\n차이는 13.15%p다.", source).computed()).as("빈 줄은 문장이 아니다").isEqualTo(1);
        assertThat(check("31.4%\n18.25%\n차이 13.15%p", source).computed()).as("줄바꿈도 문장을 나눈다").isZero();
        assertThat(check("31.4%와 18.25%다. 나머지는 77.7%p. 차이는 13.15%p다.", source).computed()).as("영문 단위로 끝난 문장").isZero();
        assertThat(check("31.4%다. U.S. 쪽은 18.25%이고 차이는 13.15%p다.", source).computed()).as("약자의 마침표는 문장 끝이 아니다").isEqualTo(1);
        assertThat(check("31.4%와 18.25%다. 그대로 둔다. 차이는 13.15%p다.", source).computed()).as("두 문장 앞").isZero();
        assertThat(check("차이는 13.15%p다. 31.4%와 18.25%다.", source).computed()).as("뒤 문장").isZero();
        assertThat(check("31.4%와 44.55%의 차이는 13.15%p다.", source).computed()).as("44.55는 못 찾은 숫자").isZero();
        assertThat(check("차이는 13.15%p다.", source).computed()).as("근거에만 있는 짝").isZero();
    }

    @Test
    @DisplayName("줄이 있는 답의 계산값은 그 줄 안에서만")
    void computedStaysInLine() {
        List<Source> source = List.of(nums(num(31.4, Unit.RATE), num(18.25, Unit.RATE)));
        assertThat(FigureCheck.checkLines(List.of(new Line("31.4%와 18.25%", source), new Line("차이는 13.15%p", source))).computed()).isZero();
        assertThat(FigureCheck.checkLines(List.of(new Line("31.4%와 18.25%, 차이는 13.15%p", source))).computed()).isEqualTo(1);
    }

    // ── 세기 ────────────────────────────────────────────────

    @Test
    @DisplayName("합이 맞는다 — total = checked + notChecked, checked = matched + computed + missingTotal")
    void countsAddUp() {
        Result result = check("2026-12-22 기준 31.4%와 18.25%, 차이 13.15%p, 근거 없는 9,876과 3개", text("31.4% 18.25%"));
        assertThat(result).isEqualTo(new Result(6, 4, 2, 1, 2, 1, List.of(new Missing("9,876", Reason.NOT_FOUND, null)), 0, false));
    }

    @Test
    @DisplayName("앞선 AI 글에만 있던 숫자는 따로도 센다 — 사실 자료에도 있으면 세지 않는다")
    void aiWrittenOnly() {
        Source ai = new Source("앞 결정", true, "노출 31.4%, 금리 4.125%", null);
        Result result = check("노출 31.4%, 금리 4.125%", ai, text("금리 4.125%"));
        assertThat(result.matched()).isEqualTo(2);
        assertThat(result.aiWrittenOnly()).isEqualTo(1);
    }

    @Test
    @DisplayName("못 찾은 표기는 한 번만, 나온 순서로 10개 — 전체 수는 나온 횟수")
    void missingIsDistinctAndCapped() {
        StringBuilder answer = new StringBuilder("9,876 9,876 ");
        for (int i = 0; i < 15; i++) {
            answer.append(1234 + i * 7).append(' ');
        }
        Result result = check(answer.toString(), nums(num(7, Unit.NONE)));
        assertThat(result.missingTotal()).isEqualTo(17);
        assertThat(missing(result)).hasSize(10).startsWith("9,876", "1234", "1241").doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("못 찾은 표기는 답에 적힌 그대로")
    void missingKeepsNotation() {
        assertThat(missing(check("약 +7.13조 원, −$3.45B, 1,470원대, 3.25~3.5%", nums(num(7, Unit.NONE)))))
                .containsExactly("+7.13조 원", "−$3.45B", "1,470원대", "3.25");
    }

    @Test
    @DisplayName("줄마다 그 줄의 근거로만 견준다 — 같은 표기는 줄이 달라도 한 번, 줄 번호는 처음 나온 줄")
    void linesUseTheirOwnSources() {
        Source rate = text("금리 4.125%");
        Source index = text("지수 6,412.93");
        Result result = FigureCheck.checkLines(List.of(new Line("금리 4.125%", List.of(rate)), new Line("금리 4.125%", List.of(index)),
                new Line("금리 4.125%와 6,412", List.of(index)), new Line("6,412.93", List.of()), new Line("4.125%", null)));
        assertThat(result.matched()).isEqualTo(2);
        assertThat(result.missingTotal()).isEqualTo(4);
        assertThat(result.missing()).containsExactly(new Missing("4.125%", Reason.NOT_FOUND, 1), new Missing("6,412.93", Reason.NOT_FOUND, 3));
    }

    @Test
    @DisplayName("자료가 비었으면 null — 글은 있는데 숫자만 없으면 답의 숫자를 못 찾은 것으로 센다")
    void nullWithoutSources() {
        assertThat(FigureCheck.check("금리 4.125%", null)).isNull();
        assertThat(FigureCheck.check("금리 4.125%", List.of())).isNull();
        assertThat(check("금리 4.125%", text(" \n"))).isNull();
        assertThat(FigureCheck.checkLines(List.of())).isNull();
        assertThat(FigureCheck.checkLines(null)).isNull();
        assertThat(FigureCheck.checkLines(List.of(new Line("4.125%", List.of()), new Line("4.125%", null)))).isNull();

        assertThat(missing(check("금리 4.125%", text("2026-12-22 S&P 500 전망")))).containsExactly("4.125%");
        assertThat(check("신제품 출시 보도가 이어짐", text("새 제품 발표")).checked()).isZero();
        Result lines = FigureCheck.checkLines(List.of(new Line("4.125%", List.of(text("없음"))), new Line("숫자 없는 줄", List.of(text("없음")))));
        assertThat(lines.missing()).containsExactly(new Missing("4.125%", Reason.NOT_FOUND, 0));
    }

    @Test
    @DisplayName("숫자에 붙은 '만'을 조사로 다시 읽는 것은 정수에 세는 말이 이어지지 않거나 '만 충족'일 때만이다")
    void particleManIsLimited() {
        assertThat(check("지지선 6500만 충족했다", text("지지선 6,500")).matched()).isEqualTo(1);
        assertThat(check("조건은 4.37만 충족했다", text("기준 4.37")).matched()).isEqualTo(1);
        assertThat(missing(check("신규 고용은 9.4만이다", text("신규 고용 12.6만, 임금 상승률 9.4%")))).containsExactly("9.4만");
        assertThat(missing(check("하루 950만 배럴", text("1,250만 배럴, 지수 950")))).containsExactly("950만");
        assertThat(missing(check("25만여 명이 늘었다", text("31만 명, 25%")))).containsExactly("25만");
    }

    @Test
    @DisplayName("단위 없이 띄어 쓴 '대'(수량)와 두 수를 견주는 '대'는 폭이 아니고, 폭의 '대'에는 서술격 조사가 붙는다")
    void bandIsNotACountOrAVersus() {
        assertThat(missing(check("현대차는 120만 대를 팔았다", text("판매 1,285,000대")))).containsExactly("120만");
        assertThat(check("현대차는 120만 대를 팔았다", text("판매 1,203,000대")).matched()).isEqualTo(1);
        assertThat(missing(check("32,100 대 28,000", text("32,150 그리고 28,000")))).containsExactly("32,100");
        assertThat(missing(check("1,470원 대 1,480원", text("1,476.2원, 1,480원")))).containsExactly("1,470원");
        for (String tail : List.of("", "로", "까지", "라", "이고", "이며", "인", "인 점", "지만", "이다")) {
            assertThat(check("환율이 1,470원대" + tail, text("1,478.6원")).matched()).as(tail).isEqualTo(1);
        }
        assertThat(check("영업이익 12조대", text("12.79조")).matched()).isEqualTo(1);
    }

    @Test
    @DisplayName("만 뒤를 띄어 써도 돈이나 수량의 단위가 붙으면 한 숫자다")
    void joinsSpacedCounts() {
        assertThat(check("16만 8,557계약", text("168,557.00 계약"))).isEqualTo(new Result(1, 1, 1, 0, 0, 0, List.of(), 0, false));
        assertThat(check("4,512만 3,456주", text("거래량: 45,123,456")).matched()).isEqualTo(1);
        assertThat(check("22만 7,000명", text("22만7천명")).matched()).isEqualTo(1);
        assertThat(check("12,345,678주", text("1,234만 5,678주")).matched()).isEqualTo(1);
        assertThat(missing(check("12만 7,456주", text("127,956주")))).containsExactly("12만 7,456주");
        assertThat(read("1만 2,350 돌파")).hasSize(2);
    }

    @Test
    @DisplayName("영문 자료의 mln·bln·basis points·대문자 BP와, 통화 기호가 앞에만 붙은 범위를 읽는다")
    void readsEnglishHeadlineForms() {
        assertThat(check("12억 5,000만 유로", text("in €1.25 bln deal")).matched()).isEqualTo(1);
        assertThat(check("5억 1,200만", text("SEK 512 mln")).matched()).isEqualTo(1);
        assertThat(check("125bp, 1.25%p", text("cut by 125 basis points")).matched()).isEqualTo(2);
        assertThat(check("125bp", text("125BP")).matched()).isEqualTo(1);
        assertThat(check("2억 3,500만~2억 4,500만 달러", text("$235-245 million")).matched()).isEqualTo(2);
        assertThat(check("$2.35~2.45B", text("$2.35-$2.45 billion")).matched()).isEqualTo(2);
        assertThat(read("$1,234 - 3.5%")).containsExactly("$1,234=1234 USD", "3.5%=3.5 RATE");
        assertThat(read("$2 ~ 3만 원")).containsExactly("$2=2 USD", "3만 원=30000 KRW");
    }

    @Test
    @DisplayName("'731일 때'의 '일'은 날짜 수가 아니고, 지수에 %를 더한 값은 계산값이 아니다")
    void conditionalIlAndMixedSums() {
        assertThat(missing(check("지수가 731일 때", text("지수 728")))).containsExactly("731");
        assertThat(check("PER이 812일 경우", text("812")).matched()).isEqualTo(1);
        assertThat(check("731일 동안", text("731")).checked()).isZero();
        assertThat(missing(check("종가 4,713은 4,711.21에서 1.55% 오른 값", text("4,711.21, 1.55%")))).containsExactly("4,713");
        assertThat(check("31.4%와 18.25%의 차이는 13.15%p", text("31.4%, 18.25%")).computed()).isEqualTo(1);
    }

    @Test
    @DisplayName("빈 글·null 글·null 항목·셀 수 없는 값에 터지지 않는다")
    void toleratesNulls() {
        Source source = new Source(null, false, null, Arrays.asList(null, num(Double.NaN, Unit.RATE), num(4.125, Unit.RATE)));
        assertThat(FigureCheck.check(null, Arrays.asList(null, source))).isEqualTo(new Result(0, 0, 0, 0, 0, 0, List.of(), 0, false));
        assertThat(FigureCheck.check("4.125%", Arrays.asList(null, source)).matched()).isEqualTo(1);
        Result lines = FigureCheck.checkLines(Arrays.asList(null, new Line(null, List.of(source)), new Line("3.75%", List.of(source))));
        assertThat(lines.missing()).containsExactly(new Missing("3.75%", Reason.NOT_FOUND, 2));
        assertThat(check("4.125%", nums(num(Double.POSITIVE_INFINITY, Unit.RATE)))).isNull();
    }

    // ── 긴 글 ───────────────────────────────────────────────

    @Test
    @DisplayName("답은 20,000자까지 — 넘으면 truncated이고, 끝에 걸린 숫자는 버린다")
    void cutsLongAnswers() {
        Source source = nums(num(7, Unit.NONE));
        String full = "가".repeat(FigureCheck.MAX_ANSWER_CHARS - 5) + "3.85%";
        assertThat(check(full, source).checked()).isEqualTo(1);
        assertThat(check(full, source).truncated()).isFalse();
        Result cut = check("가".repeat(FigureCheck.MAX_ANSWER_CHARS - 4) + "3.85% 9,876", source);
        assertThat(cut.total()).isZero();
        assertThat(cut.truncated()).isTrue();
        Result amount = check("가".repeat(FigureCheck.MAX_ANSWER_CHARS - 3) + "12조 3,400억", source);
        assertThat(amount.total()).as("'12조'로 잘라 읽지 않는다").isZero();
    }

    @Test
    @DisplayName("줄이 있으면 답은 줄을 모두 더해, 자료는 글을 모두 더해 센다 — 같은 자료가 여러 줄에 나오면 한 번만")
    void sharesLimits() {
        String half = "가".repeat(FigureCheck.MAX_ANSWER_CHARS / 2);
        List<Source> small = List.of(text("4.125%"));
        Result answer = FigureCheck.checkLines(List.of(new Line(half, small), new Line(half, small), new Line("4.125%", small)));
        assertThat(answer.total()).isZero();
        assertThat(answer.truncated()).isTrue();

        Source big = text("나".repeat(FigureCheck.MAX_SOURCE_CHARS - 6) + "4.125%");
        Result shared = FigureCheck.checkLines(List.of(new Line("4.125%", List.of(big)), new Line("4.125%", List.of(big, big))));
        assertThat(shared.matched()).isEqualTo(2);
        assertThat(shared.truncated()).isFalse();
        Result over = check("4.125%와 3.75%", big, text("3.75%"));
        assertThat(missing(over)).containsExactly("3.75%");
        assertThat(over.truncated()).isTrue();
        assertThat(check("3.75%", big, nums(num(3.75, Unit.RATE))).matched()).as("구조화된 숫자는 글자 수에 세지 않는다").isEqualTo(1);
    }

    @Test
    @DisplayName("적대적 입력 — 같은 글자가 이어진 답 20,000자와 자료 200,000자가 곧 끝난다")
    void adversarialRepeats() {
        for (String unit : List.of("-", "&", ",", ".", "1", "0", "\n", " ", "a", "가", "a-", "a-1", "a-1b", "a_", "1,", "1.", "1-", "1~", "1 ", "1\n",
                "$1", "$-", "+", "제1", "[1,", "[1, 2", "1) ", "1/2/", "1:23:", "2026-12-", "2026~", "1만", "1천2", "9조8억7만", "1억 ", "999,999,",
                "S&P 500 ", "S&P", "1.23%-", "12월")) {
            String answer = repeat("7.89%" + unit, unit, FigureCheck.MAX_ANSWER_CHARS);
            String source = repeat("7.89%" + unit, unit, FigureCheck.MAX_SOURCE_CHARS);
            Result result = assertTimeout(Duration.ofSeconds(3), () -> check(answer, text(source)), () -> "느림: " + unit);
            assertThat(result.matched()).as(unit).isPositive();
            assertThat(result.truncated()).as(unit).isFalse();
        }
    }

    @Test
    @DisplayName("적대적 입력 — 숫자가 빽빽하고 문장이 끊기지 않는 글, 줄이 아주 많은 답")
    void adversarialDense() {
        Random random = new Random(7);
        String source = dense(random, FigureCheck.MAX_SOURCE_CHARS, 100);
        String half = dense(random, FigureCheck.MAX_ANSWER_CHARS, 200);
        Result dense = assertTimeout(Duration.ofSeconds(3), () -> check(half, text(source)));
        assertThat(dense.matched()).isGreaterThan(500);
        assertThat(dense.missingTotal()).isGreaterThan(500);

        List<Source> shared = List.of(text(source));
        List<Line> lines = Collections.nCopies(FigureCheck.MAX_ANSWER_CHARS / 5, new Line("7.89%", shared));
        assertThat(assertTimeout(Duration.ofSeconds(3), () -> FigureCheck.checkLines(lines)).checked()).isEqualTo(lines.size());
    }

    private static String repeat(String head, String unit, int length) {
        return (head + unit.repeat(length / unit.length() + 1)).substring(0, length);
    }

    /** {@code 0.00~limit%} 사이의 소수 둘째 자리 숫자를 빈칸으로 이은 글. */
    private static String dense(Random random, int length, int limit) {
        StringBuilder out = new StringBuilder();
        while (out.length() < length) {
            int cents = random.nextInt(limit * 100);
            out.append(cents / 100).append('.').append(cents / 10 % 10).append(cents % 10).append("% ");
        }
        return out.substring(0, length);
    }
}
