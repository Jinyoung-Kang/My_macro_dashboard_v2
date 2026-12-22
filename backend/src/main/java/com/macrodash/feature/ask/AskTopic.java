package com.macrodash.feature.ask;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 질문의 주제와 시장을 낱말로 고릅니다 — 고른 주제의 자료만 모델에 보냅니다. 모델에게 고르게 하지 않는 까닭은 호출이 두 번이 되고, 무엇을 읽었는지가
 * 부를 때마다 달라지기 때문입니다.
 */
enum AskTopic {

    /** 정기 결정과 그 세션의 장중 판단. */
    DECISION("왜|샀|(?<![가-힣])사지|안\\s*사|살까|팔(?!란티어)|(?<![가-힣])판\\s|매수|매도|주문|결정|관망|매매|거래(?!일|량)|장중|(?<!국면\\s?)판단"),
    HOLDINGS("보유|들고|가지고|스탑|손절|비중|수익|손익|노출|현금|순자산|포지션"),
    CONDITIONS("무효화|조건|논거|충족"),
    REVIEW("복기|반복|오류|실수|지킬|지켜볼|반증"),
    REGIME("국면|판정|장단기|신용|하이일드"),
    /** 원본 데이터 글의 절 — 낱말은 절마다 다릅니다({@link AskMarketData}). */
    MARKET(AskMarketData.words()),
    BRIEFING("브리핑|마감(?!\\s*(?:\\d+\\s*(?:분|시간)\\s*)?전)");

    /** 낱말도 앞 질문도 없을 때. */
    static final List<AskTopic> DEFAULT = List.of(DECISION, HOLDINGS, REGIME);

    static final String US = "US";
    static final String KR = "KR";

    private static final Pattern US_WORDS = Pattern.compile("미국|미장|뉴욕|나스닥|다우|월가|에스앤피|s&p|(?<![a-z])(?:us|usa|nyse|nasdaq)(?![a-z])");
    private static final Pattern KR_WORDS = Pattern.compile("한국|국내|(?<!미)국장|코스피|코스닥|(?<![a-z])(?:kr|kospi|kosdaq|krx)(?![a-z])");
    /** 한국 종목 코드 — 숫자 여섯(새 코드는 다섯째 자리가 영문). 쉼표 없이 적은 달러 금액은 뺍니다(원은 어차피 한국이고, '만'·'주'는 조사와 낱말에도 붙음). */
    private static final Pattern KR_CODE = Pattern.compile("(?<![0-9a-z,.$])\\d{4}[0-9a-z]\\d(?![0-9a-z,.]|\\s*달러)");

    private final Pattern words;

    AskTopic(String words) {
        this.words = Pattern.compile(words);
    }

    /** 질문의 낱말 → 앞 질문의 주제(모르는 이름은 버림) → {@link #DEFAULT}. 순서는 늘 이 목록의 순서입니다. */
    static List<AskTopic> choose(String question, List<String> previous) {
        String text = question.toLowerCase(Locale.ROOT);
        List<AskTopic> found = Arrays.stream(values()).filter(topic -> topic.words.matcher(text).find()).toList();
        if (found.isEmpty() && previous != null) {
            found = Arrays.stream(values()).filter(topic -> previous.contains(topic.name())).toList();
        }
        return found.isEmpty() ? DEFAULT : found;
    }

    /**
     * 시장 — 요청 → 글자(미국·한국) → 종목 → 앞 질문 → 둘 다.
     *
     * @param us 미국 계좌가 보유한 종목(티커)
     * @param kr 한국 계좌가 보유한 종목(코드와 이름)
     */
    static List<String> markets(String requested, String question, Collection<String> us, Collection<String> kr, String previous) {
        if (requested != null) {
            return List.of(requested);
        }
        String text = question.toLowerCase(Locale.ROOT);
        List<String> found = pair(US_WORDS.matcher(text).find(), KR_WORDS.matcher(text).find());
        if (found.isEmpty()) {
            found = pair(us.stream().anyMatch(ticker -> mentions(question, ticker)),
                    KR_CODE.matcher(text).find() || kr.stream().anyMatch(name -> mentions(question, name)));
        }
        if (found.isEmpty() && (US.equals(previous) || KR.equals(previous))) {
            found = List.of(previous);
        }
        return found.isEmpty() ? List.of(US, KR) : found;
    }

    private static List<String> pair(boolean us, boolean kr) {
        return us && kr ? List.of(US, KR) : us ? List.of(US) : kr ? List.of(KR) : List.of();
    }

    /** 이름이 낱말로 나왔는가. 두 글자 이하의 티커는 보통 낱말('it'·'on')과 섞여 대문자일 때만 봅니다. */
    private static boolean mentions(String question, String name) {
        int flags = name.length() > 2 ? Pattern.CASE_INSENSITIVE : 0;
        return Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(name) + "(?![A-Za-z0-9])", flags).matcher(question).find();
    }
}
