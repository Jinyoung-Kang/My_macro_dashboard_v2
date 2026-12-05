package com.macrodash.feature.paper;

import com.macrodash.feature.ai.AiService;
import com.macrodash.feature.paper.ClaudeBookService.ClaudeSettings;
import com.macrodash.feature.paper.ClaudeDecisionPipeline.Attempt;
import com.macrodash.feature.paper.FrameReplay.Arm;
import com.macrodash.feature.paper.FrameReplay.Case;
import com.macrodash.feature.paper.FrameReplay.Diff;
import com.macrodash.feature.paper.FrameReplay.Reading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * 재실행 대조의 실행부({@link FrameReplay}) — 손으로 돌리는 도구입니다. 시스템 속성 {@value #DIR}(입력 폴더)이 없으면 돌지 않고(CI·{@code make test}에는
 * 그 속성이 없음), 있어도 기본은 <b>보내지 않는 점검</b>(dry-run — 건수·글자 수·어림 비용)입니다. Claude API는 {@value #PAID}={@value #PAID_VALUE}와
 * 환경변수 {@value #KEY_ENV}가 모두 있을 때만 부릅니다. 이름이 surefire의 기본 패턴({@code *Test})에 맞지 않아 {@code -Dtest=FrameReplayRunner}로만 돕니다.
 *
 * <p>입력 폴더(저장소 밖 — 운영 결정의 패킷·응답 원문이 들어 있으므로 저장소에 두지 않습니다. {@code scripts/qa/frame-replay-fetch.py}가 만듦):
 * <pre>
 * frame.json      {"version": N, "body": {…}}          다시 보낼 때의 프레임 판(그 결정들이 읽은 판)
 * settings.json   {"version": N, "body": {…}}          그 결정들이 읽은 설정 판
 * arms.json       [{"name", "file", "calls": ["DECISION", "INTRADAY"]}]   지도 모드 팔(후보 그래프 문서 — 없으면 전체 로드만)
 * cases/ID.json   {"id", "book", "kind", "packetHash", "frameworkVersion", "settingsVersion", "usage", "response"}
 * cases/ID.packet.txt   보낸 패킷 글자 그대로
 * out/…           유료 실행의 응답과 집계(도구가 씀)
 * </pre>
 */
@EnabledIfSystemProperty(named = FrameReplayRunner.DIR, matches = ".+")
class FrameReplayRunner {

    static final String DIR = "frameReplay.dir";
    static final String PAID = "frameReplay.paid";
    static final String PAID_VALUE = "call-the-api";
    /** 다시 보낼 건수의 위 끝(선택) — 계좌 × 호출 종류마다 최근 것부터. */
    static final String LIMIT = "frameReplay.perGroup";
    static final String KEY_ENV = "ANTHROPIC_API_KEY";
    /** 연달아 이만큼 실패하면 멈춥니다(키·한도 문제로 돈만 쓰지 않게). */
    static final int MAX_STRAIGHT_FAILURES = 3;

    @Test
    void run() throws IOException {
        Path dir = Path.of(System.getProperty(DIR));
        boolean paid = PAID_VALUE.equals(System.getProperty(PAID));
        String key = System.getenv(KEY_ENV);
        AiService ai = null;
        if (paid) {
            if (key == null || key.isBlank()) {
                throw new IllegalStateException(KEY_ENV + " 환경변수가 없습니다 — 유료 실행을 시작하지 않았습니다.");
            }
            ai = new AiService(240, 60, 180);
            ReflectionTestUtils.setField(ai, "anthropicKey", key);
        }
        String limit = System.getProperty(LIMIT);
        run(dir, ai, new ObjectMapper(), Clock.systemUTC(), limit == null || limit.isBlank() ? Integer.MAX_VALUE : Integer.parseInt(limit),
                System.out);
    }

    /** 읽은 입력 한 벌. */
    record Inputs(FrameworkService.Frame frame, int settingsVersion, JsonNode settingsBody, List<ArmSpec> arms, List<Loaded> cases,
                  Map<String, Integer> skipped) {
    }

    record ArmSpec(Arm arm, Set<String> calls) {
    }

    /** 다시 보낼 건과 그 운영 결정의 사용량·응답(견주는 참고). */
    record Loaded(Case one, JsonNode usage, JsonNode response) {
    }

    static Inputs load(Path dir, ObjectMapper mapper, int perGroup) throws IOException {
        JsonNode frameFile = mapper.readTree(Files.readString(dir.resolve("frame.json")));
        JsonNode settingsFile = mapper.readTree(Files.readString(dir.resolve("settings.json")));
        FrameworkService.Frame frame = new FrameworkService.Frame(frameFile.get("version").asInt(), "ACTIVE", "", frameFile.get("body"),
                "", 0, "", null, null);
        int settingsVersion = settingsFile.get("version").asInt();
        JsonNode settingsBody = settingsFile.get("body");
        List<ArmSpec> arms = new ArrayList<>();
        Path armsFile = dir.resolve("arms.json");
        if (Files.exists(armsFile)) {
            for (JsonNode arm : mapper.readTree(Files.readString(armsFile))) {
                Set<String> calls = new LinkedHashSet<>();
                arm.get("calls").forEach(call -> calls.add(call.asString()));
                arms.add(new ArmSpec(new Arm(arm.get("name").asString(), mapper.readTree(Files.readString(dir.resolve(arm.get("file").asString())))),
                        calls));
            }
        }
        Map<String, Integer> skipped = new TreeMap<>();
        Map<String, List<Loaded>> groups = new TreeMap<>();
        List<Path> metas;
        try (Stream<Path> files = Files.list(dir.resolve("cases"))) {
            metas = files.filter(path -> path.getFileName().toString().endsWith(".json")).sorted().toList();
        }
        FreeTimingSettings free = FreeTimingSettings.from(settingsBody);
        for (Path meta : metas) {
            JsonNode node = mapper.readTree(Files.readString(meta));
            long id = node.get("id").asLong();
            Path packet = dir.resolve("cases").resolve(id + ".packet.txt");
            String text = Files.exists(packet) ? Files.readString(packet, StandardCharsets.UTF_8) : null;
            Case one = new Case(id, node.get("book").asString(), node.get("kind").asString(), text,
                    node.get("packetHash") == null || node.get("packetHash").isNull() ? null : node.get("packetHash").asString());
            String reason = text == null ? "패킷 파일 없음"
                    : !one.supported() ? "다루지 않는 종류"
                    : node.path("frameworkVersion").asInt(-1) != frame.version() ? "다른 프레임 판"
                    : node.path("settingsVersion").asInt(-1) != settingsVersion ? "다른 설정 판"
                    : !free.on(one.book()) ? "자유 시점 판 아님"
                    : !one.hashMatches() ? "해시 불일치" : null;
            if (reason != null) {
                skipped.merge(reason, 1, Integer::sum);
                continue;
            }
            groups.computeIfAbsent(one.book() + " " + one.call(), k -> new ArrayList<>()).add(new Loaded(one, node.get("usage"), node.get("response")));
        }
        List<Loaded> cases = new ArrayList<>();
        for (List<Loaded> group : groups.values()) {
            group.sort(Comparator.comparingLong((Loaded loaded) -> loaded.one().id()).reversed());
            if (group.size() > perGroup) {
                skipped.merge("건수 상한", group.size() - perGroup, Integer::sum);
            }
            cases.addAll(group.subList(0, Math.min(perGroup, group.size())));
        }
        return new Inputs(frame, settingsVersion, settingsBody, arms, cases, skipped);
    }

    /** 그 건에 쓰는 팔 — 전체 로드 두 번 뒤에, 그 호출 종류를 받는 지도 모드 팔. */
    static List<Arm> armsFor(Inputs in, Case one) {
        List<Arm> out = new ArrayList<>(List.of(Arm.FULL, Arm.FULL));
        for (ArmSpec spec : in.arms()) {
            if (spec.calls().contains(one.call())) {
                out.add(spec.arm());
            }
        }
        return out;
    }

    /**
     * 점검(늘)과, {@code ai}가 있으면 유료 실행. 돌려주는 값은 집계(화면에도 같은 글을 적음) — 유료 실행이면 {@code out/} 아래에 응답과 함께 남깁니다.
     */
    static Map<String, Object> run(Path dir, AiService ai, ObjectMapper mapper, Clock clock, int perGroup, PrintStream out) throws IOException {
        Inputs in = load(dir, mapper, perGroup);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("frameVersion", in.frame().version());
        report.put("settingsVersion", in.settingsVersion());
        report.put("cases", in.cases().size());
        report.put("skipped", in.skipped());
        out.println("프레임 v" + in.frame().version() + " · 설정 v" + in.settingsVersion() + " · 다시 보낼 결정 " + in.cases().size() + "건 · 건너뜀 "
                + in.skipped());

        // 보내기 전 어림 — 계좌 × 호출 종류 × 팔마다 건수와 글자 수, 전체의 호출 수와 비용 범위.
        String model = ClaudeSettings.from(in.settingsBody()).model();
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, FrameReplay.Size> sizes = new LinkedHashMap<>();
        Set<String> warm = new LinkedHashSet<>();
        int calls = 0;
        double upper = 0;
        double lower = 0;
        int unpriced = 0;
        for (Loaded loaded : in.cases()) {
            Case one = loaded.one();
            int index = 0;
            for (Arm arm : armsFor(in, one)) {
                String label = one.book() + " " + one.call() + " " + arm.name();
                FrameReplay.Size size = sizes.computeIfAbsent(label, k -> FrameReplay.size(in.frame(), in.settingsBody(), one, arm));
                counts.computeIfAbsent(label, k -> new int[1])[0]++;
                calls++;
                double ratio = (double) size.armChars() / size.fullChars();
                Double cold = FrameReplay.estimateUsd(loaded.usage(), model, in.settingsBody(), ratio, false);
                Double cached = FrameReplay.estimateUsd(loaded.usage(), model, in.settingsBody(), ratio, true);
                if (cold == null || cached == null) {
                    unpriced++;
                } else {
                    upper += cold;
                    lower += warm.add(label) ? cold : cached;
                }
                index++;
            }
        }
        List<Map<String, Object>> plan = new ArrayList<>();
        sizes.forEach((label, size) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", label);
            row.put("calls", counts.get(label)[0]);
            row.put("fullChars", size.fullChars());
            row.put("armChars", size.armChars());
            row.put("core", size.core());
            row.put("linked", size.linked());
            row.put("stubs", size.stubs());
            row.put("cut", size.cut());
            row.put("outOfScope", size.outOfScope());
            plan.add(row);
            out.println("  " + label + ": 호출 " + counts.get(label)[0] + " · 시스템 프롬프트 " + size.armChars() + "자(전체 로드 " + size.fullChars()
                    + "자) · 늘 싣는 규칙 " + size.core() + " · 연결 " + size.linked() + " · 제목만 " + size.stubs() + " · 예산 초과 " + size.cut()
                    + " · 범위 밖 " + size.outOfScope());
        });
        report.put("plan", plan);
        report.put("calls", calls);
        report.put("model", model);
        report.put("estUsdLower", round(lower));
        report.put("estUsdUpper", round(upper));
        report.put("unpricedCalls", unpriced);
        out.println("호출 " + calls + "번 · 모델 " + model + " · 어림 비용 $" + round(lower) + "(캐시를 다 읽을 때) ~ $" + round(upper)
                + "(캐시를 하나도 못 읽을 때)" + (unpriced > 0 ? " · 사용량이 없어 세지 못한 호출 " + unpriced : ""));
        if (ai == null) {
            out.println("보내지 않았습니다(점검만) — 유료 실행은 -D" + PAID + "=" + PAID_VALUE + " 와 " + KEY_ENV + " 환경변수가 모두 있을 때만.");
            report.put("paid", false);
            return report;
        }

        // 유료 실행 — 건마다 전체 로드 두 번을 이어 보내고(둘째가 캐시를 읽게) 그 뒤 지도 모드 팔.
        Path outDir = dir.resolve("out").resolve(java.time.Instant.now(clock).toString().replace(":", ""));
        Files.createDirectories(outDir);
        Map<String, List<Diff>> diffs = new LinkedHashMap<>();
        Map<String, long[]> tokens = new LinkedHashMap<>();
        int straight = 0;
        int sent = 0;
        outer:
        for (Loaded loaded : in.cases()) {
            Case one = loaded.one();
            List<Arm> arms = armsFor(in, one);
            List<Reading> readings = new ArrayList<>();
            for (int i = 0; i < arms.size(); i++) {
                Arm arm = arms.get(i);
                Attempt attempt = FrameReplay.send(ai, mapper, clock, 240, in.frame(), in.settingsBody(), in.settingsVersion(), one, arm);
                sent++;
                Map<String, Object> saved = new LinkedHashMap<>();
                saved.put("id", one.id());
                saved.put("arm", arm.name());
                saved.put("run", i);
                saved.put("status", attempt.succeeded() ? "OK" : attempt.status());
                saved.put("error", attempt.error());
                saved.put("inputTokens", attempt.result().inputTokens());
                saved.put("outputTokens", attempt.result().outputTokens());
                saved.put("cacheReadTokens", attempt.result().cacheReadTokens());
                saved.put("cacheWriteTokens", attempt.result().cacheWriteTokens());
                saved.put("response", attempt.parsed());
                Files.writeString(outDir.resolve(one.id() + "." + arm.name() + "." + i + ".json"), mapper.writeValueAsString(saved));
                long[] sum = tokens.computeIfAbsent(arm.name(), k -> new long[5]);
                sum[0]++;
                sum[1] += value(attempt.result().inputTokens());
                sum[2] += value(attempt.result().outputTokens());
                sum[3] += value(attempt.result().cacheReadTokens());
                sum[4] += value(attempt.result().cacheWriteTokens());
                readings.add(attempt.succeeded() ? FrameReplay.read(attempt.parsed()) : Reading.failed());
                straight = attempt.succeeded() ? 0 : straight + 1;
                if (straight >= MAX_STRAIGHT_FAILURES) {
                    out.println("연달아 " + straight + "번 실패해 멈춥니다 — 마지막 오류: " + attempt.error());
                    report.put("aborted", attempt.error());
                    break outer;
                }
            }
            String call = one.call();
            diffs.computeIfAbsent(call + " 잡음 바닥(전체 로드 둘)", k -> new ArrayList<>()).add(FrameReplay.diff(readings.get(0), readings.get(1)));
            if (loaded.response() != null && loaded.response().isObject()) {
                diffs.computeIfAbsent(call + " 참고(운영 응답 대 전체 로드)", k -> new ArrayList<>())
                        .add(FrameReplay.diff(FrameReplay.read(loaded.response()), readings.get(0)));
            }
            for (int i = 2; i < arms.size(); i++) {
                List<Diff> list = diffs.computeIfAbsent(call + " " + arms.get(i).name() + " 대 전체 로드", k -> new ArrayList<>());
                list.add(FrameReplay.diff(readings.get(i), readings.get(0)));
                list.add(FrameReplay.diff(readings.get(i), readings.get(1)));
            }
        }
        Map<String, Object> summaries = new LinkedHashMap<>();
        diffs.forEach((label, list) -> {
            FrameReplay.Summary summary = FrameReplay.summarize(list);
            summaries.put(label, FrameReplay.view(summary));
            out.println(FrameReplay.line(label, summary));
        });
        Map<String, Object> usage = new LinkedHashMap<>();
        double spent = 0;
        boolean priced = true;
        for (Map.Entry<String, long[]> entry : tokens.entrySet()) {
            long[] sum = entry.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("calls", sum[0]);
            row.put("inputTokens", sum[1]);
            row.put("outputTokens", sum[2]);
            row.put("cacheReadTokens", sum[3]);
            row.put("cacheWriteTokens", sum[4]);
            Double usd = PaperApiCalls.estimateCostUsd(model, sum[1], sum[2], sum[3], sum[4], PaperApiCalls.Pricing.from(in.settingsBody()));
            row.put("estUsd", usd == null ? null : round(usd));
            usage.put(entry.getKey(), row);
            if (usd == null) {
                priced = false;
            } else {
                spent += usd;
            }
            out.println("  팔 " + entry.getKey() + ": 호출 " + sum[0] + " · 입력 " + sum[1] + " · 출력 " + sum[2] + " · 캐시 읽기 " + sum[3] + " · 캐시 쓰기 "
                    + sum[4]);
        }
        report.put("paid", true);
        report.put("sent", sent);
        report.put("summaries", summaries);
        report.put("usage", usage);
        report.put("estUsdSpent", priced ? round(spent) : null);
        Files.writeString(outDir.resolve("summary.json"), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
        out.println("보낸 호출 " + sent + "번 · 어림 비용 " + (priced ? "$" + round(spent) : "—") + " · 기록 " + outDir);
        return report;
    }

    private static long value(Long tokens) {
        return tokens == null ? 0 : tokens;
    }

    private static double round(double usd) {
        return Math.round(usd * 100.0) / 100.0;
    }
}
