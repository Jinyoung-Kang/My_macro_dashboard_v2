package com.macrodash.analytics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 숫자 대조 — AI가 쓴 답의 숫자가 모델에 보낸 자료 안에 있는지 봅니다(ADR 0058).
 *
 * <p><b>있는지만</b> 봅니다. 맞는 항목에 붙었는지는 모르고, 못 찾은 숫자도 모델이 계산했거나 스스로 정한 기준일 때가 많습니다 — '틀림'의 판정이 아닙니다.
 *
 * <ul>
 *   <li><b>대상</b>은 유효숫자 3자리 이상, 원·달러·조·억·만이 붙으면 2자리도입니다. 짧은 숫자는 자료가 길면 저절로 맞아 견주는 뜻이 없습니다.
 *       날짜·번호·이름 속 숫자·만기·순위·개수는 견주지 않고 세기만 합니다.</li>
 *   <li><b>맞음</b>은 답에 적은 끝자리의 반 단위 안입니다. 끝자리 버림(3자리 이상)과 '1,330원대'도 맞습니다. 상대 허용오차(0.5% 등)는 쓰지 않습니다 —
 *       잘못 옮긴 숫자의 절반이 통과합니다.</li>
 *   <li><b>배율은 추측하지 않습니다.</b> 자료가 억 원 단위로 담은 값은 자료를 만드는 코드가 {@link Num}에 배율을 적용해 넘깁니다.</li>
 *   <li><b>계산값</b>은 같은 문장과 바로 앞 문장에서 이미 맞은 두 수의 차·합·증감률·비중·배수, 100에서 뺀 값입니다. 범위를 넓히면 아무 숫자나
 *       설명됩니다.</li>
 * </ul>
 *
 * <p>자료에는 밖에서 받은 글이 섞이므로 정규식 묶음 대신 왼쪽에서 한 번 훑는 {@link Reader}로 읽고 길이를 묶습니다 — 되짚는 정규식은 같은 글자가
 * 이어진 글에서 몇 초씩 멈춥니다.
 */
public final class FigureCheck {

    /** 단위. {@code RATE}는 %·%p·bp를 모두 % 값으로, {@code UNKNOWN}은 어떤 단위와도 맞습니다. */
    public enum Unit { RATE, KRW, USD, OTHER_CURRENCY, QTY, MULT, NONE, UNKNOWN }

    /** 못 찾은 까닭 — 자료에 없음 · 같은 크기가 반대 부호로만 있음. */
    public enum Reason { NOT_FOUND, SIGN }

    /**
     * 자료의 숫자 하나.
     *
     * @param value 배율까지 적용한 절댓값(32,888억 원이면 3.2888e12)
     * @param sign  {@code '+'}·{@code '-'}, 빈칸은 모름(부호 판정에 쓰지 않음). 구조화된 양수는 {@code '+'}로 넘깁니다
     */
    public record Num(double value, Unit unit, char sign) { }

    /**
     * 자료 하나 — 글과 구조화된 숫자를 함께 또는 하나만.
     *
     * @param aiWritten 앞선 AI 글인지. 여기에만 있던 숫자는 {@link Result#aiWrittenOnly}로도 셉니다(앞 글의 오류가 '찾음'으로 굳으므로)
     */
    public record Source(String id, boolean aiWritten, String text, List<Num> numbers) { }

    /** 답의 한 줄과 그 줄의 근거 — 줄마다 근거가 다를 때. */
    public record Line(String text, List<Source> sources) { }

    /** @param line 몇 번째 줄인지(0부터). 줄이 없는 답이면 null */
    public record Missing(String text, Reason reason, Integer line) { }

    /** {@code total = checked + notChecked}, {@code checked = matched + computed + missingTotal}. */
    public record Result(int total, int checked, int matched, int computed, int notChecked, int missingTotal, List<Missing> missing,
            int aiWrittenOnly, boolean truncated) { }

    /** 읽는 글의 상한(글자) — 답은 줄을 모두 더해, 자료는 글을 모두 더해. */
    static final int MAX_ANSWER_CHARS = 20_000;
    static final int MAX_SOURCE_CHARS = 200_000;

    /** 못 찾은 표기를 담는 수. 화면 {@code lib/figureCheck.ts}의 {@code MISSING_CAP}과 같습니다. */
    private static final int MAX_MISSING = 10;

    /** 계산값의 재료로 보는 맞은 숫자 수(가까운 것부터) — 문장이 끊기지 않는 긴 글에서 짝의 수가 터지지 않게 합니다. */
    private static final int MAX_OPERANDS = 24;

    private FigureCheck() {
    }

    /** 답 하나를 자료 전부와 견줍니다. 자료가 비었으면(글도 숫자도 없음) null — 글은 있는데 숫자만 없으면 답의 숫자는 못 찾은 것입니다. */
    public static Result check(String answer, List<Source> sources) {
        return run(List.of(new Line(answer, sources)), false);
    }

    /** 줄마다 그 줄의 근거로만 견주고 합칩니다. 모든 줄의 근거가 비었으면 null. */
    public static Result checkLines(List<Line> lines) {
        return lines == null ? null : run(lines, true);
    }

    private static Result run(List<Line> lines, boolean numbered) {
        Pool pool = new Pool();
        List<List<Index>> indexes = new ArrayList<>();
        for (Line line : lines) {
            indexes.add(line == null ? List.of() : pool.indexes(line.sources()));
        }
        if (pool.empty) {
            return null;
        }
        Tally tally = new Tally();
        int left = MAX_ANSWER_CHARS;
        boolean cut = false;
        for (int i = 0; i < lines.size(); i++) {
            String text = lines.get(i) == null || lines.get(i).text() == null ? "" : lines.get(i).text();
            int limit = Math.min(left, text.length());
            cut |= limit < text.length();
            left -= limit;
            judge(text, limit, indexes.get(i), numbered ? i : null, tally);
        }
        return tally.result(cut || pool.cut);
    }

    // ── 판정 ────────────────────────────────────────────────

    /** 답의 숫자를 다 견준 뒤에 못 찾은 것을 계산값으로 다시 봅니다 — 재료가 뒤에 나올 수도 있어서입니다. */
    private static void judge(String text, int limit, List<Index> sources, Integer line, Tally tally) {
        List<Token> figures = new ArrayList<>();
        for (Token token : new Reader(text, limit).tokens()) {
            if (token.skipped()) {
                tally.notChecked++;
            } else {
                figures.add(token);
            }
        }
        Found[] found = new Found[figures.size()];
        List<Integer> hits = new ArrayList<>();
        for (int i = 0; i < found.length; i++) {
            found[i] = find(figures.get(i), sources);
            if (found[i].matched()) {
                hits.add(i);
            }
        }
        int before = 0;
        for (int i = 0; i < found.length; i++) {
            while (before < hits.size() && hits.get(before) < i) {
                before++;
            }
            Token token = figures.get(i);
            if (!token.target()) {
                tally.notChecked++;
            } else if (found[i].matched()) {
                tally.matched++;
                tally.aiWrittenOnly += found[i].human() ? 0 : 1;
            } else if (computed(token, operands(token, figures, found, hits, before))) {
                tally.computed++;
            } else {
                tally.missing(token.text(text), found[i].flipped() ? Reason.SIGN : Reason.NOT_FOUND, line);
            }
        }
    }

    /**
     * 자료에서 찾은 결과.
     *
     * @param token   맞은 읽기('6500만 충족'이 배율 없이 맞았으면 6,500으로 읽은 것)
     * @param source  맞은 자료의 값(답의 값과 가장 가까운 것). 못 찾았으면 NaN
     * @param human   AI 글이 아닌 자료에도 있는지
     * @param flipped 크기는 맞는데 부호가 반대인 것만 있는지
     */
    private record Found(Token token, double source, boolean human, boolean flipped) {
        boolean matched() {
            return !Double.isNaN(source);
        }
    }

    private static Found find(Token token, List<Index> sources) {
        Found found = search(token, sources);
        if (!found.matched() && token.bare() != null) {
            Found bare = search(token.bare(), sources);
            return bare.matched() ? bare : found;
        }
        return found;
    }

    private static Found search(Token token, List<Index> sources) {
        double low = token.low();
        double high = Math.max(token.high(), token.value() + token.band() - token.slack());
        double best = Double.NaN;
        boolean human = false;
        boolean flipped = false;
        for (Index index : sources) {
            for (Measure measure : Measure.ALL) {
                if (!fits(token.measure(), measure)) {
                    continue;
                }
                for (Sign sign : Sign.ALL) {
                    double value = index.nearest(measure, sign, low, high, token.value());
                    if (Double.isNaN(value)) {
                        continue;
                    }
                    if (token.sign().opposes(sign)) {
                        flipped = true;
                        continue;
                    }
                    human |= !index.aiWritten;
                    if (Double.isNaN(best) || Math.abs(value - token.value()) < Math.abs(best - token.value())) {
                        best = value;
                    }
                }
            }
        }
        return new Found(token, best, human, flipped && Double.isNaN(best));
    }

    /** 단위가 둘 다 있으면 같아야 하고, 한쪽이 없으면 허용합니다. 조·억·만만 붙은 수는 돈이거나 수량입니다. */
    private static boolean fits(Measure a, Measure b) {
        if (a == b || a.open() || b.open()) {
            return true;
        }
        return a == Measure.AMOUNT && b.countable() || b == Measure.AMOUNT && a.countable();
    }

    // ── 계산값 ──────────────────────────────────────────────

    /** 재료가 될 숫자 — 같은 문장과 바로 앞 문장에서 이미 맞은 것, 가까운 것부터. */
    private static List<Found> operands(Token token, List<Token> figures, Found[] found, List<Integer> hits, int before) {
        List<Found> out = new ArrayList<>();
        int down = before - 1;
        int up = before;
        while (out.size() < MAX_OPERANDS) {
            Token prev = down >= 0 ? figures.get(hits.get(down)) : null;
            Token next = up < hits.size() ? figures.get(hits.get(up)) : null;
            boolean usePrev = prev != null && prev.sentence() >= token.sentence() - 1;
            boolean useNext = next != null && next.sentence() == token.sentence();
            if (!usePrev && !useNext) {
                break;
            }
            if (usePrev && (!useNext || token.start() - prev.end() <= next.start() - token.end())) {
                out.add(found[hits.get(down--)]);
            } else {
                out.add(found[hits.get(up++)]);
            }
        }
        return out;
    }

    private static boolean computed(Token token, List<Found> operands) {
        for (int i = 0; i < operands.size(); i++) {
            Found x = operands.get(i);
            if (token.measure() == Measure.RATE && x.token().measure() == Measure.RATE
                    && (complement(token, x.source()) || complement(token, x.token().value()))) {
                return true;
            }
            for (int k = 0; k < i; k++) {
                Found y = operands.get(k);
                if (fits(x.token().measure(), y.token().measure()) && reaches(token, x, y)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean complement(Token token, double rate) {
        return rate > 0 && rate < 100 && token.covers(100 - rate);
    }

    /** 자료의 값과 답에 적은 값(반올림한 것) 어느 쪽으로 셈했어도 받습니다. */
    private static boolean reaches(Token token, Found x, Found y) {
        double x2 = x.token().value();
        double y2 = y.token().value();
        boolean mixed = (x.token().measure() == Measure.RATE) != (y.token().measure() == Measure.RATE);
        boolean amount = token.measure() == Measure.NONE ? !mixed                    // 지수에 %를 더한 값은 뜻이 없습니다
                : sameKind(token.measure(), x.token().measure()) || sameKind(token.measure(), y.token().measure());
        return reaches(token, amount, x.source(), y.source())
                || y2 != y.source() && reaches(token, amount, x.source(), y2)
                || x2 != x.source() && (reaches(token, amount, x2, y.source()) || y2 != y.source() && reaches(token, amount, x2, y2));
    }

    private static boolean sameKind(Measure token, Measure operand) {
        return !operand.open() && fits(token, operand);
    }

    private static boolean reaches(Token token, boolean amount, double x, double y) {
        double gap = Math.abs(x - y);
        if (amount && (gap != 0 && token.covers(gap) || token.covers(x + y))) {
            return true;
        }
        if (x == 0 || y == 0) {
            return false;
        }
        if (token.measure() == Measure.RATE) {
            return gap != 0 && (token.covers(gap / x * 100) || token.covers(gap / y * 100))
                    || token.covers(x / y * 100) || token.covers(y / x * 100);
        }
        return token.measure() == Measure.MULT && (token.covers(x / y) || token.covers(y / x));
    }

    // ── 세기 ────────────────────────────────────────────────

    private static final class Tally {
        private int matched;
        private int computed;
        private int notChecked;
        private int missingTotal;
        private int aiWrittenOnly;
        private final Map<String, Missing> missing = new LinkedHashMap<>();

        void missing(String text, Reason reason, Integer line) {
            missingTotal++;
            if (missing.size() < MAX_MISSING) {
                missing.putIfAbsent(text, new Missing(text, reason, line));
            }
        }

        Result result(boolean truncated) {
            int checked = matched + computed + missingTotal;
            return new Result(checked + notChecked, checked, matched, computed, notChecked, missingTotal, List.copyOf(missing.values()),
                    aiWrittenOnly, truncated);
        }
    }

    // ── 자료 ────────────────────────────────────────────────

    /** 자료를 한 번씩만 읽습니다 — 같은 자료가 여러 줄에 나와도 글자 수와 숫자를 다시 세지 않습니다(같은 객체인지로 가림). */
    private static final class Pool {
        private final Map<Source, Index> indexes = new IdentityHashMap<>();
        private final Map<List<Source>, List<Index>> lists = new IdentityHashMap<>();
        private int left = MAX_SOURCE_CHARS;
        private boolean cut;
        private boolean empty = true;

        List<Index> indexes(List<Source> sources) {
            if (sources == null) {
                return List.of();
            }
            List<Index> known = lists.get(sources);
            if (known != null) {
                return known;
            }
            List<Index> out = new ArrayList<>();
            for (Source source : sources) {
                if (source != null) {
                    Index index = indexes.get(source);
                    if (index == null) {
                        index = read(source);
                        indexes.put(source, index);
                    }
                    if (!out.contains(index)) {
                        out.add(index);
                    }
                }
            }
            lists.put(sources, out);
            return out;
        }

        private Index read(Source source) {
            Index index = new Index(source.aiWritten());
            String text = source.text() == null ? "" : source.text();
            int limit = Math.min(left, text.length());
            cut |= limit < text.length();
            left -= limit;
            for (Token token : new Reader(text, limit).tokens()) {
                Token number = token.skipped() ? token.bare() : token;
                if (number != null) {
                    index.add(number.measure(), number.sign(), number.value());
                }
            }
            for (Num num : source.numbers() == null ? List.<Num>of() : source.numbers()) {
                if (num != null && Double.isFinite(num.value())) {
                    index.add(Measure.of(num.unit()), Sign.of(num.sign()), Math.abs(num.value()));
                }
            }
            empty &= !index.sort() && text.isBlank();
            return index;
        }
    }

    /** 자료 하나의 숫자 — 단위와 부호로 나눠 크기순으로 둡니다. 맞는 범위가 이어진 한 구간이라 이분 찾기로 끝납니다. */
    private static final class Index {
        private final boolean aiWritten;
        private final double[][] values = new double[Measure.ALL.length * Sign.ALL.length][];
        private final int[] sizes = new int[values.length];

        Index(boolean aiWritten) {
            this.aiWritten = aiWritten;
        }

        private static int slot(Measure measure, Sign sign) {
            return measure.ordinal() * Sign.ALL.length + sign.ordinal();
        }

        void add(Measure measure, Sign sign, double value) {
            int slot = slot(measure, value == 0 ? Sign.UNKNOWN : sign);
            if (values[slot] == null) {
                values[slot] = new double[16];
            } else if (sizes[slot] == values[slot].length) {
                values[slot] = Arrays.copyOf(values[slot], sizes[slot] * 2);
            }
            values[slot][sizes[slot]++] = value;
        }

        /** @return 숫자가 하나라도 있는지 */
        boolean sort() {
            boolean any = false;
            for (int slot = 0; slot < values.length; slot++) {
                if (values[slot] != null) {
                    Arrays.sort(values[slot], 0, sizes[slot]);
                    any = true;
                }
            }
            return any;
        }

        /** {@code [low, high]} 안에서 {@code at}에 가장 가까운 값. 없으면 NaN. */
        double nearest(Measure measure, Sign sign, double low, double high, double at) {
            int slot = slot(measure, sign);
            double[] sorted = values[slot];
            if (sorted == null) {
                return Double.NaN;
            }
            int found = Arrays.binarySearch(sorted, 0, sizes[slot], at);
            if (found >= 0) {
                return at;
            }
            int above = -found - 1;
            double up = above < sizes[slot] && sorted[above] <= high ? sorted[above] : Double.NaN;
            double down = above > 0 && sorted[above - 1] >= low ? sorted[above - 1] : Double.NaN;
            if (Double.isNaN(up) || Double.isNaN(down)) {
                return Double.isNaN(up) ? down : up;
            }
            return at - down <= up - at ? down : up;
        }
    }

    /** 안에서 쓰는 단위 — {@link Unit}에 통화 없이 조·억·만만 붙은 수({@code AMOUNT})를 더한 것. */
    enum Measure {
        RATE, KRW, USD, OTHER_CURRENCY, QTY, MULT, NONE, UNKNOWN, AMOUNT;

        private static final Measure[] ALL = values();

        static Measure of(Unit unit) {
            return unit == null ? UNKNOWN : valueOf(unit.name());
        }

        boolean open() {
            return this == NONE || this == UNKNOWN;
        }

        boolean countable() {
            return this == KRW || this == USD || this == OTHER_CURRENCY || this == QTY;
        }
    }

    enum Sign {
        UNKNOWN, PLUS, MINUS;

        private static final Sign[] ALL = values();

        static Sign of(char c) {
            return c == '+' ? PLUS : Reader.isMinus(c) ? MINUS : UNKNOWN;
        }

        boolean opposes(Sign other) {
            return this != UNKNOWN && other != UNKNOWN && this != other;
        }
    }

    // ── 읽기 ────────────────────────────────────────────────

    /**
     * 글에서 읽은 숫자 하나.
     *
     * @param start    답에 적힌 자리(부호·통화 기호부터)
     * @param skipped  날짜·번호·이름처럼 견주지 않는 것 — 값은 뜻이 없습니다
     * @param value    배율까지 적용한 크기
     * @param step     적은 끝자리의 크기(12.3억이면 1천만)
     * @param digits   유효숫자. 소수점이 없으면 끝의 0은 세지 않습니다(1,200은 2자리)
     * @param band     '1,330원대'의 폭(10). 아니면 0
     * @param sentence 몇 번째 문장인지
     * @param bare     다른 읽기 — 숫자면 배율 없이 읽은 것('6500만 충족'의 '만'은 조사일 수 있음), 견주지 않는 것이면 자료에서 숫자로도 볼 읽기
     *                 (쉼표 없는 2050·123456은 연도·종목 코드일 수도 값일 수도 있어, 자료에서는 숫자로도 둡니다). 없으면 null
     */
    record Token(int start, int end, boolean skipped, double value, double step, int digits, Measure measure, Sign sign, double band,
            int sentence, Token bare) {

        String text(String whole) {
            return whole.substring(start, end).strip();
        }

        /** 견줄 만큼 긴 숫자인지. */
        boolean target() {
            return digits >= 3 || digits == 2 && (measure == Measure.KRW || measure == Measure.USD || measure == Measure.AMOUNT
                    || measure == Measure.OTHER_CURRENCY && step >= 1_000);       // 엔·유로는 조·억·만이 붙었을 때
        }

        /** 소수 계산의 끝자리 어긋남을 같은 값으로 봅니다. */
        double slack() {
            return 1e-9 * Math.max(1, value);
        }

        double low() {
            return value - step / 2 - slack();
        }

        /** 반 단위 위까지. 3자리 이상이면 끝자리를 버린 것(5,284.58 → 5,284)도 맞아 한 단위 바로 아래까지입니다. */
        double high() {
            return digits >= 3 ? value + step - slack() : value + step / 2 + slack();
        }

        boolean covers(double other) {
            return other >= low() && other <= high();
        }
    }

    /**
     * 왼쪽에서 한 번 훑으며 숫자를 읽습니다. 숫자가 시작하는 자리마다 앞뒤의 정해진 길이만 보고, 읽은 곳은 다시 보지 않습니다.
     *
     * <p>상한({@code limit}) 앞에서 시작한 숫자는 글의 나머지까지 보고 끝을 정합니다. 상한을 넘어가는 숫자는 버립니다 — '1조 2,000억'이 '1조'로
     * 읽히지 않게.
     */
    static final class Reader {

        /** 이보다 긴 숫자는 식별 번호입니다. {@code long}에 담기는 자릿수이기도 합니다. */
        private static final int MAX_DIGITS = 18;
        /** 하이픈으로 이어진 이름을 앞으로 내다보는 길이. */
        private static final int MAX_NAME = 64;
        private static final double[] POW10 = new double[MAX_DIGITS + 1];

        static {
            for (int i = 0; i <= MAX_DIGITS; i++) {
                POW10[i] = Double.parseDouble("1e" + i);
            }
        }

        /** 이름 뒤에 붙는 숫자가 이름의 일부인 지수·상품. */
        private static final List<String> INDEX_NAMES = List.of("S&P", "S&amp;P", "SPX", "에스앤피", "나스닥", "NASDAQ", "Nasdaq", "닛케이",
                "니케이", "Nikkei", "러셀", "Russell", "다우", "KODEX", "TIGER", "KBSTAR", "ACE", "RISE", "SOL", "코스피", "KOSPI", "코스닥",
                "KOSDAQ", "FTSE", "KRX", "CSI", "항셍", "Stoxx", "STOXX");
        private static final Set<Integer> INDEX_NUMBERS = Set.of(30, 40, 50, 100, 150, 200, 225, 300, 500, 600, 1000, 2000, 3000);

        /** 만기·기간·순위 — 두 글자 이상이라 다음 낱말의 첫 글자와 헷갈리지 않는 것. */
        private static final List<String> TERMS = List.of("년물", "개월물", "년만기", "일선", "일 이동평균", "일 평균", "주선", "영업일", "거래일",
                "개월", "주간", "주째", "시간", "분기", "월물", "단계", "차례", "번째", "순위", "회차", "등급");
        /** 한 글자 기간·순위. 값은 그 뜻이 아니게 하는 뒷글자('초과'·'분할'·'차이'·'호가'). */
        private static final Map<Character, String> SHORT_TERMS = Map.of('년', "", '일', "부반정변별", '분', "위할류산석배포", '초', "과반기순입저",
                '차', "이익감단량", '번', "", '호', "가", '판', "", '절', "", '항', "");
        /** 100 미만이면 개수로 보는 말. 개·건·명·주·계약은 단위({@code QTY})로 읽은 뒤에 가립니다. */
        private static final List<String> COUNTERS = List.of("곳", "종목", "가지", "회", "줄", "편", "통", "사건", "조건", "묶음", "분할", "책",
                "좌", "계좌", "연속", "장");
        /** 단위 뒤에 이어지는 말. 받침에 따라 갈리는 조사는 {@link #wordEnds}가 봅니다. */
        private static final List<String> TAILS = List.of("의", "에", "도", "만", "까지", "부터", "보다", "대", "선", "씩", "이상", "이하",
                "이내", "미만", "초과", "정도", "가량", "안팎", "내외", "수준", "어치", "짜리", "규모", "입니다");
        /** '1,330원대라'·'1,330원대이고' — 폭의 '대'에 붙는 서술격 조사. */
        private static final List<String> COPULAS = List.of("라", "이고", "이며", "이라", "이지", "이다", "이었", "지만", "여서");
        private static final List<String> MONEY_WORDS = List.of("원", "달러", "엔", "유로", "위안");
        private static final List<String> COUNT_WORDS = List.of("주", "명", "건", "개", "계약", "대", "톤", "배럴");
        private static final List<String> BASIS_POINTS = List.of("bp", "bps", "basis point", "basis points");
        private static final Map<String, Double> LATIN_SCALES = Map.of("thousand", 1e3, "million", 1e6, "mn", 1e6, "mln", 1e6, "billion", 1e9,
                "bn", 1e9, "bln", 1e9, "trillion", 1e12, "tn", 1e12);

        private final String text;
        private final int limit;
        /** 앞 숫자가 끝난 자리. 부호를 볼 때 이보다 앞으로 가지 않습니다. */
        private int floor;
        private int sentence;

        Reader(String text, int limit) {
            this.text = text;
            this.limit = limit;
        }

        List<Token> tokens() {
            List<Token> out = new ArrayList<>();
            boolean filled = false;                      // 빈 줄은 문장으로 세지 않습니다
            int pos = 0;
            while (pos < limit) {
                char c = text.charAt(pos);
                if (isDigit(c)) {
                    Token token = read(pos);
                    if (token.end() <= limit) {
                        out.add(token);
                    }
                    floor = token.end();
                    pos = token.end();
                    filled = true;
                } else {
                    if (filled && sentenceEnds(pos)) {
                        sentence++;
                        filled = false;
                    } else if (!isBlank(c)) {
                        filled = true;
                    }
                    pos++;
                }
            }
            return out;
        }

        /** 줄바꿈, 또는 뒤가 빈 마침표·물음표·느낌표. 숫자 뒤(목록 번호 '1. ')와 영문자 뒤(약자)의 마침표는 끊지 않되, '13.15%p. '처럼 단위로 끝나면 끊습니다. */
        private boolean sentenceEnds(int pos) {
            char c = at(pos);
            if (c == '\n') {
                return true;
            }
            char before = at(pos - 1);
            return isBlank(at(pos + 1)) && (c == '!' || c == '?' || c == '.' && !isDigit(before) && (!isLatin(before) || pos == floor));
        }

        // ── 숫자 하나 ──

        private Token read(int i) {
            int end = skipEnd(i);
            if (end > 0) {
                return skip(i, end, null);
            }
            if (currencyBefore(i) == null) {
                end = ambiguousEnd(i);
                if (end > 0) {
                    Token value = number(i);
                    return skip(i, end, value.end() >= end ? value : null);     // '10c'처럼 글자가 남으면 이름일 뿐입니다
                }
            }
            Token number = number(i);
            if (number.measure() == Measure.QTY && number.value() < 100 && number.step() == 1) {
                return skip(i, number.end(), number);
            }
            return number;
        }

        /** @param number 자료에서 숫자로도 볼 읽기. 자기도 견주지 않는 것(버전 번호 등)이면 버립니다 */
        private Token skip(int i, int end, Token number) {
            return new Token(i, end, true, 0, 0, 0, Measure.NONE, Sign.UNKNOWN, 0, sentence,
                    number == null || number.skipped() ? null : number);
        }

        private Token number(int i) {
            Plain first = plain(i);
            if (first == null || isDotted(first.end())) {
                return skip(i, dottedEnd(i), null);
            }
            Measure currency = currencyBefore(i);
            Amount amount = amount(first, currency != null);
            Suffix unit = unitAt(amount.end());
            Measure measure = measureOf(currency, unit, amount);
            int end = unit != null ? unit.end() : amount.end();
            double value = amount.value();
            double step = amount.step();
            double factor = amount.factor();
            double divisor = measure == Measure.RATE ? unit.divisor() : 1;
            if (measure == Measure.NONE || currency != null && factor == 1) {
                Heir heir = rangeAfter(end, currency);
                if (heir != null && (currency == null || heir.measure() == currency)) {
                    measure = heir.measure();
                    divisor = heir.divisor();
                    if (factor == 1 && value * heir.factor() < 10 * heir.value()) {      // '9,500~1.2만 원'의 9,500은 그대로
                        factor = heir.factor();
                        value *= factor;
                        step *= factor;
                    }
                }
            }
            double band = 0;
            int bandEnd = bandEnd(end, unit != null);
            if (bandEnd > 0) {
                band = step < factor ? step : lastPlace(value / factor) * factor;
                end = bandEnd;
            }
            int from = signStart(i);
            Sign sign = value == 0 ? Sign.UNKNOWN : Sign.of(at(currency != null && isSign(at(i - 1)) ? i - 1 : from));
            Token bare = amount.bareMan() && measure == Measure.AMOUNT && unit == null && particle(amount.end(), first.step() >= 1)
                    ? new Token(from, end, false, first.value(), first.step(), first.digits(), Measure.NONE, sign, 0, sentence, null) : null;
            return new Token(from, end, false, value / divisor, step / divisor, amount.digits(), measure, sign, band / divisor, sentence, bare);
        }

        /** 숫자에 붙은 '만'이 조사일 수 있는지 — '950만 배럴'·'25만여 명'은 배율입니다. 소수는 '3.51만 충족'(조건의 기준값)만 조사로 봅니다('9.4만이다'는 배율). */
        private boolean particle(int end, boolean integer) {
            return integer ? at(end) != '여' && !startsWithAny(isSpace(at(end)) ? end + 1 : end, COUNT_WORDS) : text.startsWith(" 충족", end);
        }

        /** 0이 아닌 끝자리의 크기 — 1,330은 10, 1,300은 100. */
        private static double lastPlace(double value) {
            double place = 1;
            while (value >= place * 10 && value % (place * 10) == 0) {
                place *= 10;
            }
            return place;
        }

        /** 천 단위 쉼표와 소수, 큰 수를 JSON으로 적은 {@code 1.0125E8}. */
        private record Plain(int end, double value, double step, int digits) { }

        /** @return 식별 번호만큼 길면 null */
        private Plain plain(int i) {
            int end = digitsEnd(i);
            if (end - i <= 3) {
                while (at(end) == ',' && isDigit(at(end + 1)) && isDigit(at(end + 2)) && isDigit(at(end + 3)) && !isDigit(at(end + 4))) {
                    end += 4;
                }
            }
            int whole = end;
            double exponent = 1;
            if (at(end) == '.' && isDigit(at(end + 1))) {
                end = digitsEnd(end + 1);
            }
            int last = end;
            long mantissa = 0;
            int read = 0;
            int decimals = 0;
            int digits = 0;                              // 앞의 0을 뺀 자릿수
            int zeros = 0;                               // 끝에 이어진 0
            for (int k = i; k < last; k++) {
                char c = at(k);
                if (!isDigit(c)) {
                    continue;
                }
                if (read == MAX_DIGITS) {
                    if (k < whole) {
                        return null;
                    }
                    break;                               // 소수 아래는 여기까지로 충분합니다
                }
                read++;
                mantissa = mantissa * 10 + (c - '0');
                decimals += k > whole ? 1 : 0;
                digits += digits > 0 || c != '0' ? 1 : 0;
                zeros = c == '0' ? zeros + 1 : 0;
            }
            if (last > whole && (at(end) == 'E' || at(end) == 'e')) {
                int power = at(end + 1) == '-' || at(end + 1) == '+' ? end + 2 : end + 1;
                int powerEnd = digitsEnd(power);
                if (powerEnd > power && powerEnd - power <= 2 && !isWordChar(at(powerEnd))) {
                    exponent = Double.parseDouble("1" + text.substring(end, powerEnd));
                    end = powerEnd;
                }
            }
            return new Plain(end, mantissa / POW10[decimals] * exponent, exponent / POW10[decimals],
                    Math.max(1, decimals > 0 ? digits : digits - zeros));
        }

        /** {@code 1.2.3}처럼 점이 둘 이상인 번호(판·주소·yy.mm.dd). */
        private boolean isDotted(int end) {
            return at(end) == '.' && isDigit(at(end + 1)) && isDigit(at(end - 1));
        }

        private int dottedEnd(int i) {
            int end = digitsEnd(i);
            while (goesOn(end)) {
                end = digitsEnd(end + 1);
            }
            return end;
        }

        // ── 배율 ──

        /**
         * 배율까지 읽은 크기.
         *
         * @param factor  마지막 자리에 붙은 배율('1조 2,000억'이면 억)
         * @param bareMan 숫자에 '만' 하나만 붙여 쓴 것 — 조사일 수 있습니다
         */
        private record Amount(int end, double value, double step, int digits, double factor, boolean korean, boolean bareMan) { }

        private Amount amount(Plain first, boolean money) {
            Scale latin = latinScale(first.end(), money);
            if (latin != null) {
                return new Amount(latin.end(), first.value() * latin.big(), first.step() * latin.big(), first.digits(), latin.big(), false, false);
            }
            Scale scale = koreanScale(first.end());
            if (scale == null) {
                return new Amount(first.end(), first.value(), first.step(), first.digits(), 1, false, false);
            }
            boolean bareMan = scale.small() == 1 && scale.big() == 1e4 && scale.end() == first.end() + 1;
            double base = 0;                             // 조·억·만까지 끝난 부분
            double group = 0;                            // 아직 조·억·만이 붙지 않은 부분('1천200억'의 1천)
            double lastSmall = Double.MAX_VALUE;
            double lastBig = Double.MAX_VALUE;
            double step = 0;
            double factor = 1;
            int digits = 0;
            int end = first.end();
            Plain part = first;
            while (part != null) {
                double small = scale == null ? 1 : scale.small();
                double big = scale == null ? 1 : scale.big();
                double sum = group + part.value() * small;
                if (part.value() * small >= lastSmall || sum * big >= lastBig) {
                    break;
                }
                boolean spaced = part != first && isSpace(at(end));
                if (part != first && small * big == 1 && !(group > 0 || lastBig == 1e4 && (!spaced || amountUnitAt(part.end())))) {
                    break;                               // '1조 2000' — 뒤는 딴 숫자
                }
                bareMan &= part == first;
                base += big > 1 ? sum * big : 0;
                group = big > 1 ? 0 : sum;
                lastSmall = big > 1 || small == 1 ? Double.MAX_VALUE : small;
                lastBig = big > 1 ? big : lastBig;
                step = part.step() * small * big;
                factor = small * big;
                digits += part.digits();
                end = scale == null ? part.end() : scale.end();
                if (part.step() < 1 || factor == 1) {
                    break;
                }
                int next = big > 1 && isSpace(at(end)) ? end + 1 : end;
                part = isDigit(at(next)) ? plain(next) : null;
                scale = part == null ? null : koreanScale(part.end());
            }
            return new Amount(end, base + group, step, digits, factor, true, bareMan);
        }

        /** 돈이나 수량의 단위가 붙는지 — '12만 3,500원'·'16만 8,557계약'은 한 숫자, '1만 2,350 돌파'는 둘입니다. */
        private boolean amountUnitAt(int j) {
            Suffix unit = unitAt(j);
            return unit != null && unit.measure().countable();
        }

        /** 십·백·천({@code small})과 만·억·조({@code big}) — '3천억'은 1천 × 1억. */
        private record Scale(int end, double small, double big) { }

        private Scale koreanScale(int j) {
            boolean spaced = isSpace(at(j));
            int k = spaced ? j + 1 : j;
            double small = switch (at(k)) {
                case '십' -> 10;
                case '백' -> 100;
                case '천' -> 1_000;
                default -> 1;
            };
            k += small > 1 ? 1 : 0;
            double big = switch (at(k)) {
                case '만' -> 1e4;
                case '억' -> 1e8;
                case '조' -> 1e12;
                default -> 1;
            };
            k += big > 1 ? 1 : 0;
            if (small * big == 1 || small == 10 && big == 1) {
                return null;
            }
            char last = at(k - 1);
            if (opensWord(last, k)) {
                return null;
            }
            boolean own = !spaced && small * big != 100
                    || wordEnds(k) || isDigit(at(k)) || startsWithAny(k, MONEY_WORDS) || last != '조' && startsWithAny(k, COUNT_WORDS);
            return own ? new Scale(k, small, big) : null;
        }

        /** 배율이 아니라 낱말의 첫 글자인 것 — '3조건'·'5만큼'·'2천장', 이름 뒤의 '200 조선'. */
        private boolean opensWord(char scale, int next) {
            return switch (scale) {
                case '조' -> "건기정치사항금합절직선".indexOf(at(next)) >= 0 || at(next) == '달' && at(next + 1) != '러' || text.startsWith("만간", next);
                case '만' -> "큼약기족".indexOf(at(next)) >= 0 || text.startsWith("에 하나", next) || text.startsWith("에하나", next);
                case '천' -> "장연정".indexOf(at(next)) >= 0;
                default -> false;
            };
        }

        /** @param money 통화 기호 뒤인지 — '$1.2b'·'$350m'처럼 작은 글자도 배율로 읽습니다 */
        private Scale latinScale(int j, boolean money) {
            int k = isSpace(at(j)) ? j + 1 : j;
            if (!isLatin(at(k))) {
                return null;
            }
            if (k == j && !isWordChar(at(j + 1))) {
                double factor = switch (money ? Character.toUpperCase(at(j)) : at(j)) {
                    case 'K' -> 1e3;
                    case 'M' -> 1e6;
                    case 'B' -> 1e9;
                    case 'T' -> 1e12;
                    default -> 0;
                };
                return factor == 0 ? null : new Scale(j + 1, 1, factor);
            }
            for (Map.Entry<String, Double> scale : LATIN_SCALES.entrySet()) {
                int end = k + scale.getKey().length();
                if (text.regionMatches(true, k, scale.getKey(), 0, scale.getKey().length()) && !isWordChar(at(end))) {
                    return new Scale(end, 1, scale.getValue());
                }
            }
            return null;
        }

        // ── 단위 ──

        /** @param divisor 값을 나눌 수 — bp만 100(% 값으로) */
        private record Suffix(int end, Measure measure, double divisor) { }

        private Suffix unitAt(int j) {
            boolean spaced = isSpace(at(j));
            int k = spaced ? j + 1 : j;
            switch (at(k)) {
                case '%', '％' -> {
                    int p = isSpace(at(k + 1)) ? k + 2 : k + 1;
                    int end = (at(p) == 'p' || at(p) == 'P') && !isWordChar(at(p + 1)) ? p + 1 : text.startsWith("포인트", p) ? p + 3 : k + 1;
                    return new Suffix(end, Measure.RATE, 1);
                }
                case 'b', 'B' -> {
                    for (String word : BASIS_POINTS) {
                        if (text.regionMatches(true, k, word, 0, word.length()) && !isWordChar(at(k + word.length()))) {
                            return new Suffix(k + word.length(), Measure.RATE, 100);
                        }
                    }
                    return null;
                }
                case 'p' -> {
                    int end = at(k + 1) == 'p' || at(k + 1) == 't' ? k + 2 : k + 1;
                    return isWordChar(at(end)) ? null : new Suffix(end, at(k + 1) == 'p' ? Measure.RATE : Measure.NONE, 1);
                }
                case 'x' -> {
                    return spaced || isWordChar(at(k + 1)) ? null : new Suffix(k + 1, Measure.MULT, 1);
                }
                case 'U', 'K' -> {
                    Measure measure = text.startsWith("USD", k) ? Measure.USD : text.startsWith("KRW", k) ? Measure.KRW : null;
                    return measure == null || isWordChar(at(k + 3)) ? null : new Suffix(k + 3, measure, 1);
                }
                default -> {
                    return isHangul(at(k)) ? koreanUnit(k, spaced) : null;
                }
            }
        }

        private Suffix koreanUnit(int k, boolean spaced) {
            if (text.startsWith("퍼센트", k)) {
                int p = isSpace(at(k + 3)) ? k + 4 : k + 3;
                return new Suffix(text.startsWith("포인트", p) ? p + 3 : k + 3, Measure.RATE, 1);
            }
            if (text.startsWith("베이시스", k)) {
                int p = isSpace(at(k + 4)) ? k + 5 : k + 4;
                return text.startsWith("포인트", p) ? new Suffix(p + 3, Measure.RATE, 100) : null;
            }
            int length = 0;
            Measure measure = switch (at(k)) {
                case '원' -> Measure.KRW;
                case '엔' -> Measure.OTHER_CURRENCY;
                case '배' -> Measure.MULT;
                case '주', '개', '건', '명' -> Measure.QTY;
                default -> null;
            };
            if (measure != null) {
                length = 1;
            } else if (text.startsWith("달러", k)) {
                measure = Measure.USD;
                length = 2;
            } else if (text.startsWith("유로", k) || text.startsWith("위안", k)) {
                measure = Measure.OTHER_CURRENCY;
                length = 2;
            } else if (text.startsWith("계약", k)) {
                measure = Measure.QTY;
                length = 2;
            } else if (text.startsWith("포인트", k) || text.startsWith("분위", k)) {
                measure = Measure.NONE;
                length = at(k) == '포' ? 3 : 2;
            } else {
                return null;
            }
            int end = k + length;
            char next = at(end);
            boolean own = switch (at(k)) {
                case '주' -> wordEnds(end) && !(spaced && "가도의로선".indexOf(next) >= 0);        // '100주식'·'100 주가'는 수량이 아님
                case '배' -> (spaced ? wordEnds(end) : next != '당') && next != '럴';
                case '개' -> spaced ? wordEnds(end) && next != '선' : next != '월';
                default -> !spaced || wordEnds(end);
            };
            return own ? new Suffix(end, measure, 1) : null;
        }

        /** 띄어 쓴 단위 뒤에 낱말이 이어지면('1,200 원유'·'123 조건') 단위가 아니라 다음 낱말의 첫 글자입니다. 조사와 '이상'·'대' 같은 말은 이어져도 됩니다. */
        private boolean wordEnds(int end) {
            char c = at(end);
            if (!isHangul(c)) {
                return true;
            }
            boolean closed = (at(end - 1) - '가') % 28 != 0;
            if ((closed ? "을은이과" : "를는가와로다였").indexOf(c) >= 0 || closed && c == '으' && at(end + 1) == '로') {
                return true;
            }
            return startsWithAny(end, TAILS);
        }

        /** '1,330원대'의 '대'가 끝나는 자리. 단위 없이 띄어 쓴 '120만 대'(수량)와 '1,470원 대 1,480원'(견줌)의 '대'는 폭이 아닙니다. 아니면 -1. */
        private int bandEnd(int end, boolean unit) {
            boolean spaced = isSpace(at(end));
            int k = spaced ? end + 1 : end;
            if (at(k) != '대' || spaced && (!unit || isSpace(at(k + 1)) && isDigit(at(k + 2)))) {
                return -1;
            }
            boolean copula = !spaced && (startsWithAny(k + 1, COPULAS) || at(k + 1) == '인' && !isHangul(at(k + 2)));
            return copula || wordEnds(k + 1) ? k + 1 : -1;
        }

        /** 범위의 뒷 숫자가 물려주는 단위와 배율 — '3.5~3.75%'의 3.5도 %, '1~2조 원'의 1도 조 원. */
        private record Heir(Measure measure, double divisor, double factor, double value) { }

        /** @param inherited 앞 숫자의 통화 기호 — '$235-245 million'의 뒤 숫자도 달러입니다. 없으면 null */
        private Heir rangeAfter(int end, Measure inherited) {
            int k = dashEnd(end);
            if (k < 0) {
                return null;
            }
            k += isSign(at(k)) ? 1 : 0;
            Measure currency = currencyOf(at(k));
            k += currency != null ? 1 : 0;
            Plain next = isDigit(at(k)) ? plain(k) : null;
            if (next == null) {
                return null;
            }
            Amount amount = amount(next, currency != null || inherited != null);
            Suffix unit = unitAt(amount.end());
            boolean bare = currency == null && (unit == null || unit.measure() == Measure.NONE);
            Measure measure = measureOf(bare ? inherited : currency, unit, amount);
            return measure == Measure.NONE ? null : new Heir(measure, measure == Measure.RATE ? unit.divisor() : 1, amount.factor(),
                    amount.value());
        }

        /** 통화 기호 → 뒤에 적은 단위 → 조·억·만만 있으면 {@code AMOUNT}. */
        private static Measure measureOf(Measure currency, Suffix unit, Amount amount) {
            if (currency != null) {
                return currency;
            }
            Measure measure = unit != null ? unit.measure() : Measure.NONE;
            return measure == Measure.NONE && amount.korean() && amount.factor() >= 1e4 ? Measure.AMOUNT : measure;
        }

        /** 범위 표시(~, 또는 양쪽을 붙이거나 양쪽을 띄운 -) 다음 자리. 한쪽만 띄운 '3.5 -1.2%'의 -는 부호입니다. 아니면 -1. */
        private int dashEnd(int end) {
            boolean spaced = isSpace(at(end));
            int k = spaced ? end + 1 : end;
            char c = at(k);
            boolean after = isSpace(at(k + 1));
            if (c == '~' || c == '∼' || c == '～' || (c == '-' || c == '–') && spaced == after) {
                return after ? k + 2 : k + 1;
            }
            return -1;
        }

        // ── 부호와 통화 기호 ──

        private static Measure currencyOf(char c) {
            return switch (c) {
                case '$' -> Measure.USD;
                case '₩' -> Measure.KRW;
                case '€', '¥', '£' -> Measure.OTHER_CURRENCY;
                default -> null;
            };
        }

        /** 숫자 바로 앞의 통화 기호('$-5'처럼 부호가 끼어도). */
        private Measure currencyBefore(int i) {
            Measure currency = currencyOf(at(i - 1));
            return currency == null && isSign(at(i - 1)) ? currencyOf(at(i - 2)) : currency;
        }

        /** 표기가 시작하는 자리 — 통화 기호와, 앞말에 붙은 하이픈이 아닌 부호까지. */
        private int signStart(int i) {
            int from = i;
            if (currencyBefore(i) != null) {
                from = currencyOf(at(i - 1)) != null ? i - 1 : i - 2;
                if (at(from) == '$' && from - 2 >= floor && text.startsWith("US", from - 2)) {
                    from -= 2;
                }
            }
            int sign = from - 1;
            if (sign < floor || !isSign(at(sign)) && at(sign) != '±') {
                return from;
            }
            char before = at(sign - 1);
            boolean joined = sign == floor && floor > 0 || isWordChar(before) || "%)조억만원".indexOf(before) >= 0;
            return joined ? from : sign;
        }

        // ── 견주지 않는 숫자 ──

        /** 날짜·번호·이름 속 숫자가 끝나는 자리. 아니면 -1. */
        private int skipEnd(int i) {
            int run = digitsEnd(i);
            char before = at(i - 1);
            if (before == '[') {
                int end = referenceEnd(i);
                if (end > 0) {
                    return end;
                }
            }
            if (isLatin(before) || before == '_') {
                return nameEnd(run);
            }
            if (before == '-' && (isLatin(at(i - 2)) || at(i - 2) == '_')) {
                int end = hyphenated(run, i + MAX_NAME);
                if (!goesOn(end)) {
                    return end;
                }
            }
            if (currencyBefore(i) != null) {
                return -1;
            }
            int end = dateEnd(i, run);
            if (end < 0) {
                end = labelEnd(i, run);
            }
            return end < 0 && !goesOn(run) ? termEnd(i, run) : end;
        }

        /** 자료에서는 숫자로도 봐야 하는 것 — 쉼표 없는 연도·여섯 자리 코드, '2050.12', '350M'·'25x'·'850p'. 아니면 -1. */
        private int ambiguousEnd(int i) {
            int run = digitsEnd(i);
            int length = run - i;
            char next = at(run);
            if (isYear(i, run) && next == '.' && inRange(run + 1, 1, 12) && !levelFollows(digitsEnd(run + 1))) {
                return digitsEnd(run + 1);
            }
            if ((next == 'M' && length <= 3 || next >= 'a' && next <= 'z') && !isWordChar(at(run + 1))) {
                return run + 1;
            }
            if (goesOn(run)) {
                return -1;
            }
            if (length == 6 && at(i) != '0' && !amountFollows(run)) {
                return run;
            }
            return isYear(i, run) && !isSign(at(i - 1)) && !levelFollows(run) ? run : -1;
        }

        /** 근거 표시 {@code [3]}·{@code [1, 4]}. */
        private int referenceEnd(int i) {
            int k = i;
            while (isDigit(at(k)) && digitsEnd(k) - k <= 2) {
                k = digitsEnd(k);
                if (at(k) == ']') {
                    return k + 1;
                }
                if (at(k) != ',') {
                    return -1;
                }
                k += isSpace(at(k + 1)) ? 2 : 1;
            }
            return -1;
        }

        /** 영문자에 붙은 숫자({@code T10Y3M}·{@code E6-R33}·{@code KOSPI200}) — 이름이 끝나는 자리까지. */
        private int nameEnd(int run) {
            int end = hyphenated(run, text.length());
            while (at(end) == '.' && isDigit(at(end + 1))
                    || at(end) == ',' && isDigit(at(end + 1)) && isDigit(at(end + 2)) && isDigit(at(end + 3)) && !isDigit(at(end + 4))) {
                end = digitsEnd(end + 1);
            }
            return end;
        }

        private int hyphenated(int from, int stop) {
            int end = from;
            while (end < stop && (isWordChar(at(end)) || at(end) == '_' || at(end) == '-' && isWordChar(at(end + 1)))) {
                end++;
            }
            return end;
        }

        private int dateEnd(int i, int run) {
            int length = run - i;
            char next = at(run);
            if (isYear(i, run)) {
                if (next == '-' || next == '/' || next == '.') {
                    int day = inRange(run + 1, 1, 12) ? digitsEnd(run + 1) : -1;
                    if (day > 0 && (at(day) == '-' || at(day) == '/' || at(day) == '.') && inRange(day + 1, 1, 31)) {
                        int end = digitsEnd(day + 1);
                        int clock = at(end) == ' ' || at(end) == 'T' ? clockEnd(end + 1) : -1;
                        return clock > 0 ? clock : end;
                    }
                    if (day > 0 && next != '.' && at(day) != '%') {
                        return day;
                    }
                }
                int second = dashEnd(run);
                int secondEnd = second < 0 ? -1 : digitsEnd(second);
                if (second > 0 && (isYear(second, secondEnd) && !levelFollows(secondEnd) || secondEnd - second == 2 && at(secondEnd) == '년')) {
                    return at(secondEnd) == '년' ? secondEnd + 1 : secondEnd;
                }
            }
            if (next == '년' && (length == 2 || isYear(i, run))) {
                int month = monthEnd(isSpace(at(run + 1)) ? run + 2 : run + 1);
                if (month > 0) {
                    return month;
                }
                if (length == 4 && at(run + 1) != '물') {
                    return run + 1;
                }
            }
            if (length > 2) {
                return -1;
            }
            int end = Math.max(monthEnd(i), clockEnd(i));
            if (end > 0) {
                return end;
            }
            if (next == '시') {
                int minute = isSpace(at(run + 1)) ? run + 2 : run + 1;
                int minuteEnd = digitsEnd(minute);
                return minuteEnd > minute && minuteEnd - minute <= 2 && at(minuteEnd) == '분' ? minuteEnd + 1 : run + 1;
            }
            return monthDayEnd(i, run);
        }

        /** '12월 22일'·'12월'. */
        private int monthEnd(int i) {
            if (!inRange(i, 1, 12) || at(digitsEnd(i)) != '월') {
                return -1;
            }
            int end = digitsEnd(i) + 1;
            int day = isSpace(at(end)) ? end + 1 : end;
            return inRange(day, 1, 31) && at(digitsEnd(day)) == '일' ? digitsEnd(day) + 1 : end;
        }

        /** {@code 07:50}·{@code 07:50:12.5Z}·{@code 07:50+09:00}. */
        private int clockEnd(int i) {
            int k = digitsEnd(i);
            if (k == i || k - i > 2 || at(k) != ':' || digitsEnd(k + 1) != k + 3) {
                return -1;
            }
            int end = k + 3;
            if (at(end) == ':' && digitsEnd(end + 1) == end + 3) {
                end += 3;
                end = at(end) == '.' && isDigit(at(end + 1)) ? digitsEnd(end + 1) : end;
            }
            if (at(end) == 'Z') {
                return end + 1;
            }
            return (at(end) == '+' || at(end) == '-') && at(end + 3) == ':' && digitsEnd(end + 1) == end + 3 && digitsEnd(end + 4) == end + 6
                    ? end + 6 : end;
        }

        /** '12/22'·'12-22'·'12.22(화)'와 분수 '1/3'. 뒤에 단위가 오면('3-5%') 범위이지 날짜가 아닙니다. */
        private int monthDayEnd(int i, int run) {
            char mark = at(run);
            int end = digitsEnd(run + 1);
            if (mark != '/' && mark != '-' && mark != '.' || end == run + 1 || end - run > 3) {
                return -1;
            }
            if (at(end) == mark && isDigit(at(end + 1))) {
                return mark == '.' ? -1 : digitsEnd(end + 1);        // 12/22/2026
            }
            if (mark == '.') {
                int k = isSpace(at(end)) ? end + 1 : end;
                return inRange(i, 1, 12) && inRange(run + 1, 1, 31) && at(k) == '(' && "월화수목금토일".indexOf(at(k + 1)) >= 0 && at(k + 2) == ')'
                        ? end : -1;
            }
            if (goesOn(end)) {
                return -1;
            }
            if (mark == '/' && run == i + 1 && inRange(run + 1, 2, 10) && at(i) != '0') {
                return end;
            }
            char before = at(i - 1);
            return inRange(i, 1, 12) && inRange(run + 1, 1, 31) && before != '/' && !isSign(before) && !amountFollows(end) ? end : -1;
        }

        /** 이름의 일부이거나 번호인 것. */
        private int labelEnd(int i, int run) {
            int length = run - i;
            char next = at(run);
            char before = at(i - 1);
            boolean whole = !goesOn(run);
            if (whole && length <= 4 && INDEX_NUMBERS.contains(Integer.parseInt(text, i, run, 10)) && indexNameBefore(i) && !unitFollows(run)) {
                return run;
            }
            if (length <= 2 && next == '-' && (at(run + 1) == 'K' || at(run + 1) == 'Q') && !isWordChar(at(run + 2))) {
                return run + 2;                          // 10-K
            }
            if (length <= 3 && "YDWMQFXHyx".indexOf(next) >= 0) {
                int second = digitsEnd(run + 2);         // 10Y-2Y
                if (at(run + 1) == '-' && second > run + 2 && second - run <= 5 && "YMyx".indexOf(at(second)) >= 0 && !isWordChar(at(second + 1))) {
                    return second + 1;
                }
                if (next != 'M' && next != 'x' && !isWordChar(at(run + 1))) {
                    return run + 1;                      // 13F
                }
            }
            if (next >= 'a' && next <= 'z' && at(run + 1) == '_' && isLatin(at(run + 2))) {
                return hyphenated(run, text.length());   // 11c_reading
            }
            if (length == 4 && next >= 'A' && next <= 'Z' && isDigit(at(run + 1)) && !isWordChar(at(run + 2))) {
                return run + 2;                          // 영문자가 든 종목 코드
            }
            if (whole && length == 6 && (at(i) == '0' && !amountFollows(run) || before == '(' && next == ')')) {
                return run;
            }
            if (whole && (before == '#' || rankBefore(i))) {
                return run;
            }
            return length <= 2 && (next == '.' || next == ')') && isBlank(at(run + 1)) && run + 1 < text.length() && lineStarts(i) ? run : -1;
        }

        private boolean indexNameBefore(int i) {
            int end = isSpace(at(i - 1)) ? i - 1 : i;
            for (String name : INDEX_NAMES) {
                if (text.startsWith(name, end - name.length())) {
                    return true;
                }
            }
            return false;
        }

        /** '제3' — '경제 3'·'문제 3'처럼 낱말의 끝 글자인 것은 아닙니다. */
        private boolean rankBefore(int i) {
            int k = isSpace(at(i - 1)) ? i - 2 : i - 1;
            return at(k) == '제' && !isHangul(at(k - 1));
        }

        private boolean lineStarts(int i) {
            int k = i - 1;
            while (isSpace(at(k))) {
                k--;
            }
            return k < 0 || at(k) == '\n';
        }

        /** 만기·기간·순위·개수 — '10년물'·'3~5일'·'2단계'·'5종목'. */
        private int termEnd(int i, int run) {
            int second = dashEnd(run);
            int secondEnd = second < 0 ? -1 : digitsEnd(second);
            if (secondEnd > second && !goesOn(secondEnd)) {
                int end = termAt(secondEnd, secondEnd - second <= 2 && run - i <= 2);
                if (end > 0) {
                    return end;
                }
            }
            return termAt(run, run - i <= 2);
        }

        private int termAt(int j, boolean small) {
            boolean spaced = isSpace(at(j));
            int k = spaced ? j + 1 : j;
            if (!isHangul(at(k))) {
                return -1;
            }
            for (String term : TERMS) {
                if (text.startsWith(term, k)) {
                    return k + term.length();
                }
            }
            String others = SHORT_TERMS.get(at(k));
            char next = at(k + 1);
            boolean when = at(k) == '일' && isSpace(next) && (at(k + 2) == '때' || text.startsWith("경우", k + 2));      // '731일 때'
            if (others != null && !when && others.indexOf(next) < 0 && (!spaced || wordEnds(k + 1) || "간째전뒤후말".indexOf(next) >= 0)) {
                return k + 1;
            }
            if (!spaced && at(k) == '위' && "안험".indexOf(next) < 0 && !text.startsWith("로 ", k + 1) && !text.startsWith("에서", k + 1)) {
                return k + 1;                            // '3위' — 띄어 쓴 '789 위'는 방향입니다
            }
            if (small) {
                for (String counter : COUNTERS) {
                    if (text.startsWith(counter, k)) {
                        return k + counter.length();
                    }
                }
            }
            return -1;
        }

        /** 뒤에 단위나 배율이 붙는지 — 붙으면 날짜·연도·코드가 아니라 값입니다. */
        private boolean amountFollows(int j) {
            int k = isSpace(at(j)) ? j + 1 : j;
            return unitFollows(j) || startsWithAny(k, TERMS) || k == j && (at(k) == '일' || at(k) == '월' || at(k) == '년');
        }

        private boolean unitFollows(int j) {
            return koreanScale(j) != null || unitAt(j) != null;
        }

        private boolean levelFollows(int j) {
            int k = isSpace(at(j)) ? j + 1 : j;
            char c = at(k);
            return amountFollows(j) || (c == '선' || c == '대' || c == '위') && wordEnds(k + 1) || text.startsWith("아래", k)
                    || text.startsWith("이상", k) || text.startsWith("이하", k) || text.startsWith("초과", k) || text.startsWith("미만", k)
                    || c == '~';
        }

        // ── 글자 ──

        private char at(int i) {
            return i >= 0 && i < text.length() ? text.charAt(i) : '\0';
        }

        private int digitsEnd(int i) {
            int end = i;
            while (isDigit(at(end))) {
                end++;
            }
            return end;
        }

        /** 소수점이나 쉼표로 숫자가 이어지는지. */
        private boolean goesOn(int end) {
            return (at(end) == '.' || at(end) == ',') && isDigit(at(end + 1));
        }

        /** {@code i}에서 시작하는 숫자가 한두 자리이고 그 범위 안인지(달·날짜). */
        private boolean inRange(int i, int low, int high) {
            int end = digitsEnd(i);
            if (end == i || end - i > 2) {
                return false;
            }
            int value = end - i == 1 ? at(i) - '0' : (at(i) - '0') * 10 + at(i + 1) - '0';
            return value >= low && value <= high;
        }

        private boolean isYear(int i, int end) {
            return end - i == 4 && (at(i) == '1' && at(i + 1) == '9' || at(i) == '2' && at(i + 1) == '0');
        }

        private boolean startsWithAny(int i, List<String> words) {
            for (String word : words) {
                if (text.startsWith(word, i)) {
                    return true;
                }
            }
            return false;
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private static boolean isLatin(char c) {
            return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z';
        }

        private static boolean isWordChar(char c) {
            return isDigit(c) || isLatin(c);
        }

        private static boolean isHangul(char c) {
            return c >= '가' && c <= '힣';
        }

        /** 숫자와 단위 사이에 올 수 있는 빈칸 — 줄바꿈은 아닙니다. */
        private static boolean isSpace(char c) {
            return c == ' ' || c == '\t' || c == '\u00a0' || c == '\u202f' || c == '\u2009' || c == '\u3000';
        }

        /** 빈칸·줄바꿈, 또는 글의 끝. */
        private static boolean isBlank(char c) {
            return isSpace(c) || c == '\n' || c == '\r' || c == '\0';
        }

        /** 빼기로 쓰는 글자 — 하이픈, U+2212, 반각·전각 줄표. */
        static boolean isMinus(char c) {
            return c == '-' || c == '\u2212' || c == '\u2013' || c == '\u2010' || c == '\u2011' || c == '\uff0d';
        }

        private static boolean isSign(char c) {
            return c == '+' || isMinus(c);
        }
    }
}
