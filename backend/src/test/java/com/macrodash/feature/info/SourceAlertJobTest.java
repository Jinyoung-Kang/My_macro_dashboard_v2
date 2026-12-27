package com.macrodash.feature.info;

import com.macrodash.analytics.ContentAge.State;
import com.macrodash.feature.paper.MarkdownV2Check;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.store.InfoStore;
import com.macrodash.store.InfoStore.SourceState;
import com.macrodash.store.SourceAlertStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 수집 출처 끊김 알림(ADR 0035 결정 7) — 사건 하나에 한 통, 풀리면 한 통, 보내지 못한 것은 다음 주기에 다시, 배포로 다시 떠도(기록은 표) 되풀이하지
 * 않는다. 기록 표는 메모리 대역으로 흉내 냅니다.
 */
class SourceAlertJobTest {

    private static final Instant NOW = Instant.parse("2026-11-11T09:00:00Z");

    private InfoStore info;
    private SourceAlertStore alerts;
    private PaperTelegram telegram;
    private ContentAgeService contentAge;
    private final List<SourceState> states = new ArrayList<>();
    private final Map<String, SourceAlertStore.Open> table = new LinkedHashMap<>();
    private final List<String> sent = new ArrayList<>();
    private String failure;

    @BeforeEach
    void setUp() {
        info = mock(InfoStore.class);
        alerts = mock(SourceAlertStore.class);
        telegram = mock(PaperTelegram.class);
        when(info.ready()).thenReturn(true);
        when(alerts.ready()).thenReturn(true);
        when(info.states()).thenAnswer(call -> List.copyOf(states));
        when(alerts.open()).thenAnswer(call -> List.copyOf(table.values()));
        doAnswer(call -> {
            String key = call.getArgument(0);
            table.putIfAbsent(key, new SourceAlertStore.Open(key, call.getArgument(1), call.getArgument(2), call.getArgument(3),
                    call.getArgument(4), null));
            return null;
        }).when(alerts).open(anyString(), anyString(), anyString(), any(), any());
        doAnswer(call -> {
            SourceAlertStore.Open old = table.get((String) call.getArgument(0));
            table.put(old.key(), new SourceAlertStore.Open(old.key(), old.task(), old.kind(), call.getArgument(1), old.openedAt(),
                    call.getArgument(2)));
            return null;
        }).when(alerts).notified(anyString(), any(), any());
        doAnswer(call -> table.remove((String) call.getArgument(0))).when(alerts).recovered(anyString(), any());
        when(telegram.configured()).thenReturn(true);
        contentAge = mock(ContentAgeService.class);
        when(contentAge.check(any())).thenReturn(ContentAgeService.Check.NONE);
        failure = null;
        when(telegram.send(anyString())).thenAnswer(call -> {
            if (failure == null) {
                sent.add(call.getArgument(0));
            }
            return failure;
        });
    }

    private SourceAlertJob job() {
        return new SourceAlertJob(info, alerts, telegram, contentAge, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private void state(String task, String status, int streak, String reason) {
        states.removeIf(s -> s.task().equals(task));
        states.add(new SourceState(task, status, streak, reason, NOW.minus(Duration.ofHours(1)), NOW.minus(Duration.ofMinutes(5)),
                1440, NOW.minus(Duration.ofDays(2))));
    }

    /** 마지막 성공이 '오래 못 받음' 기한(하루)보다 오래된 차단. */
    private void longBlocked(int streak, String reason) {
        states.removeIf(s -> s.task().equals(BLOG));
        states.add(new SourceState(BLOG, "blocked", streak, reason, NOW.minus(Duration.ofDays(4)), NOW.minus(Duration.ofMinutes(5)), 1440,
                NOW.minus(Duration.ofDays(9))));
    }

    @Test
    @DisplayName("끊기면 한 통, 같은 사건은 다시 보내지 않고, 다시 떠도(새 작업) 표의 기록으로 되풀이하지 않는다")
    void onceAcrossRestarts() {
        state("info_blog_wolfstreet", "blocked", 1, "wolfstreet.com HTTP 403(계층 impersonate) · 2026-11-11 19:40:00 KST까지 이 출처 호출을 멈춤");

        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0)).contains("수집 끊김", "Wolf Street", "잠시 멈춤", "개인 IP로 돌리지 않음").doesNotContain("https://");
        // 2026-11-13 사용자 요청: 운영 알림에 할 일 — 잠시 멈춤은 스스로 풀리므로 '할 일 없음'과 언제 맡길지.
        assertThat(sent.get(0)).contains("*할 일*", "할 일 없음", "Wolf Street 수집 차단 확인해 줘");
    }

    @Test
    @DisplayName("풀리면 회복 한 통, 다시 끊기면 새 사건으로 한 통")
    void recoveryAndReopen() {
        state("info_naver_flows", "format", 2, "trend.KOSPI: 네이버 매매동향 응답 모양이 다름(content 없음)");
        job().run();
        state("info_naver_flows", "ok", 1, null);

        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 회복", "네이버", "형식 바뀜", "*할 일*", "할 일 없음");
        assertThat(MarkdownV2Check.problems(sent.get(1))).as(sent.get(1)).isEmpty();

        state("info_naver_flows", "format", 2, "다시 다름");
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent).hasSize(3);
    }

    @Test
    @DisplayName("보내지 못하면 다음 주기에 다시 보내고, 알리지 못한 채 풀린 사건은 회복도 알리지 않는다")
    void retryAndQuietRecovery() {
        state("info_waedge_brief", "failed", 3, "news.waedge.ai HTTP 503");
        failure = "HTTP 502";
        assertThat(job().run()).isZero();
        failure = null;
        assertThat(job().run()).isEqualTo(1);

        state("info_blog_klement", "blocked", 1, "사람 확인 요구(계층 browser)");
        failure = "HTTP 502";
        job().run();
        state("info_blog_klement", "ok", 1, null);
        failure = null;
        job().run();
        assertThat(sent).hasSize(1).allSatisfy(text -> assertThat(text).doesNotContain("Klement"));
    }

    @Test
    @DisplayName("포기로 닫힌 출처는 다시 시도하지 않는다고 적는다")
    void givenUpText() {
        state("econ_calendar_tradingview", "blocked", 1,
                "economic-calendar.tradingview.com HTTP 403(계층 browser) · 연속 5회 거부로 포기(운영자가 풀 때까지 다시 시도하지 않음)");

        job().run();

        assertThat(sent.get(0)).contains("TradingView 경제 캘린더", "이 출처를 포기했습니다", "*할 일*", "TradingView 경제 캘린더 수집 포기 풀어 줘")
                .doesNotContain("할 일 없음", "잠시 멈춤", "Finviz");
    }

    // ------------------------------------------------------------------ QA-404
    // 열린 기록의 키는 '태스크|종류'입니다. 종류만 바뀌어도 옛 키가 사라졌다고 '수집 회복'이 갔고(마지막 글이 회복), 사건 문턱 아래의
    // 실패(1~2회)로 내려가도 회복이 갔으며, 회복 글은 기록한 뒤에 보내 한 번 실패하면 다시 보내지 않았습니다.

    @Test
    @DisplayName("QA-404: 끊김의 종류만 바뀌면(받지 못함 → 차단됨) 새 끊김만 알리고 '수집 회복'은 보내지 않는다")
    void kindChangeIsNotRecovery() {
        state("info_waedge_brief", "failed", 3, "news.waedge.ai HTTP 503");
        assertThat(job().run()).isEqualTo(1);

        state("info_waedge_brief", "blocked", 1, "news.waedge.ai HTTP 403(계층 impersonate)");
        assertThat(job().run()).isEqualTo(1);

        assertThat(sent).hasSize(2).noneSatisfy(text -> assertThat(text).contains("수집 회복"));
        assertThat(sent.get(1)).contains("수집 끊김", "차단됨");
        assertThat(table.keySet()).containsExactly("info_waedge_brief|blocked");
    }

    @Test
    @DisplayName("QA-404: 차단이 풀렸어도 아직 실패 중이면(사건 문턱 아래) 회복을 알리지 않고, 정상이 되면 그때 한 통")
    void noRecoveryWhileStillFailing() {
        state("info_blog_wolfstreet", "blocked", 1, "wolfstreet.com HTTP 403");
        assertThat(job().run()).isEqualTo(1);

        state("info_blog_wolfstreet", "failed", 1, "wolfstreet.com HTTP 502");
        assertThat(job().run()).isZero();
        assertThat(sent).hasSize(1);

        state("info_blog_wolfstreet", "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 회복", "Wolf Street", "차단됨");
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("QA-404: 회복 알림을 보내지 못하면 다음 주기에 다시 보낸다(보낸 뒤에 기록)")
    void recoveryIsRetriedAfterSendFailure() {
        state("info_naver_flows", "format", 2, "응답 모양이 다름");
        job().run();
        state("info_naver_flows", "ok", 1, null);

        failure = "HTTP 502";
        assertThat(job().run()).isZero();
        failure = null;
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();

        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).contains("수집 회복", "네이버");
    }

    @Test
    @DisplayName("운영 알림의 실행 줄은 끊김 종류마다 할 일을 적는다(2026-11-13 사용자 요청)")
    void actionPerKind() {
        assertThat(SourceAlertJob.action(incident("format", "응답 모양이 다름")))
                .contains("Claude Code에", "네이버 수집 형식 바뀜 고쳐 줘").doesNotContain("할 일 없음");
        assertThat(SourceAlertJob.action(incident("failed", "HTTP 503")))
                .startsWith("할 일 없음").contains("네이버 수집 실패 확인해 줘");
        assertThat(SourceAlertJob.action(incident("blocked", "HTTP 403 · 연속 5회 거부로 포기")))
                .contains("네이버 수집 포기 풀어 줘", "닫힘·포기를 푸는 방법").doesNotContain("할 일 없음");
        assertThat(SourceAlertJob.action(incident("blocked", "HTTP 403")))
                .startsWith("할 일 없음").contains("네이버 수집 차단 확인해 줘");
        assertThat(SourceAlertJob.action(incident("stale", "마지막 성공 뒤 30시간")))
                .contains("출처 상태", "네이버 수집 확인해 줘");
    }

    private static SourceIncidents.Incident incident(String kind, String reason) {
        return new SourceIncidents.Incident("info_naver_flows|" + kind, "info_naver_flows", "네이버", kind,
                SourceIncidents.kindLabel(kind), reason, Instant.parse("2026-11-13T07:00:00Z"), "e");
    }

    @Test
    @DisplayName("QA-404: 끊김 글은 지금 메뉴 자리(정보 수집 > 출처 상태)를 알린다")
    void downTextPointsToTheCurrentMenu() {
        state("info_blog_wolfstreet", "blocked", 1, "wolfstreet.com HTTP 403");
        job().run();

        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();
        // 텔레그램 MarkdownV2 서식이라 '>'는 앞에 역슬래시가 붙어 나갑니다.
        assertThat(sent.get(0)).contains("*화면* 정보 수집 \\> 출처 상태").doesNotContain("모의매매");
    }

    @Test
    @DisplayName("텔레그램 값이 없으면(로컬) 표를 읽지도 않는다")
    void notConfigured() {
        when(telegram.configured()).thenReturn(false);
        state("info_blog_wolfstreet", "blocked", 1, "x");

        job().scheduledRun();

        assertThat(sent).isEmpty();
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("포기 표지는 수집기 글과 같다")
    void giveUpMarkMatchesCollector() throws IOException {
        Path state = Path.of("../collector/app/fetch/state.py");
        assumeTrue(Files.exists(state), "collector/app/fetch/state.py를 찾을 수 없습니다");
        assertThat(Files.readString(state)).contains("회 거부로 " + SourceIncidents.GIVE_UP_MARK);
    }

    @Test
    @DisplayName("차단 알림에는 최근 30일의 거부 횟수를 싣고, 되풀이되면 할 일을 원인 확인으로 바꾼다")
    void blockedCarriesRejectionHistory() {
        state("info_blog_wolfstreet", "blocked", 1, "wolfstreet.com HTTP 403(계층 browser) · 2026-11-11 19:40:00 KST까지 이 출처 호출을 멈춤");
        when(info.rejections("info_blog_wolfstreet", NOW.minus(Duration.ofDays(30)))).thenReturn(6);

        assertThat(job().run()).isEqualTo(1);

        assertThat(sent.get(0)).contains("*이력*", "최근 30일 동안 거부 6회", "이번 포함", "되풀이되는 차단", "Wolf Street 수집 차단 확인해 줘")
                .doesNotContain("할 일 없음");
    }

    @Test
    @DisplayName("거부가 문턱 아래면 이력만 싣고 할 일은 그대로, 이력을 읽지 못하면 줄 없이 알린다")
    void fewRejectionsKeepTheUsualAction() {
        state("info_blog_wolfstreet", "blocked", 1, "wolfstreet.com HTTP 403(계층 browser) · 2026-11-11 19:40:00 KST까지 이 출처 호출을 멈춤");
        when(info.rejections(anyString(), any())).thenReturn(SourceIncidents.REPEAT_REJECTIONS - 1);
        job().run();
        assertThat(sent.get(0)).contains("최근 30일 동안 거부 2회", "할 일 없음").doesNotContain("되풀이되는");

        state("info_blog_klement", "blocked", 1, "klementoninvesting.substack.com HTTP 403(계층 browser) · 2026-11-11 19:40:00 KST까지 이 출처 호출을 멈춤");
        when(info.rejections(anyString(), any())).thenThrow(new IllegalStateException("표를 읽지 못함"));
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 끊김", "할 일 없음").doesNotContain("*이력*", "거부 0회");
    }

    @Test
    @DisplayName("차단이 아닌 사건은 거부 이력을 읽지 않는다")
    void otherKindsDoNotReadHistory() {
        state("info_naver_flows", "format", 2, "trend.KOSPI: 네이버 매매동향 응답 모양이 다름(content 없음)");
        when(info.rejections(anyString(), any())).thenReturn(9);

        job().run();

        assertThat(sent.get(0)).doesNotContain("*이력*");
        org.mockito.Mockito.verify(info, org.mockito.Mockito.never()).rejections(anyString(), any());
    }

    // ------------------------------------------------------------------ 첫 거부는 화면에만(ADR 0035 덧붙임 2026-12-27)

    private static final String BLOG = "info_blog_conversableeconomist";
    private static final String FIRST = "conversableeconomist.com HTTP 403(계층 browser, 응답 서버 nginx) · 첫 거부 · 2026-11-11 19:40 KST까지 이 출처 호출을 멈춤";
    private static final String SECOND = "conversableeconomist.com HTTP 403(계층 browser, 응답 서버 nginx) · 연속 2회 거부 · 2026-11-12 01:40 KST까지 이 출처 호출을 멈춤";

    @Test
    @DisplayName("첫 거부는 텔레그램도 기록도 없고(화면에는 사건으로 보임), 다음 수집에서 풀리면 회복 글도 없다")
    void firstRejectionIsQuiet() {
        state(BLOG, "blocked", 1, FIRST);
        assertThat(job().run()).isZero();
        assertThat(table).isEmpty();
        assertThat(SourceIncidents.build(states, NOW)).extracting(SourceIncidents.Incident::kind).containsExactly("blocked");

        state(BLOG, "ok", 1, null);
        assertThat(job().run()).isZero();
        assertThat(sent).isEmpty();
    }

    @Test
    @DisplayName("두 번 잇달아 거부되면 한 통, 풀리면 회복 한 통 — 닫힌 동안의 실행이 여러 번 적혀도 첫 거부면 보내지 않는다")
    void secondRejectionIsTold() {
        state(BLOG, "blocked", 4, FIRST);          // 같은 호스트가 닫혀 있어 보내지 않은 실행도 streak에는 셉니다
        assertThat(job().run()).isZero();

        state(BLOG, "blocked", 5, SECOND);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent.get(0)).contains("수집 끊김", "연속 2회 거부", "응답 서버 nginx");
        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();

        state(BLOG, "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 회복", "차단됨");
    }

    @Test
    @DisplayName("사람 확인·KRX 로그인 거절·포기·표지를 모르는 사유는 첫 번째에 바로 알린다")
    void needsAPersonIsToldAtOnce() {
        state("info_blog_klement", "blocked", 1, "klementoninvesting.substack.com 사람 확인 요구(계층 browser, 응답 서버 cloudflare) · 2026-11-12 09:00 KST까지 이 출처 호출을 멈춤");
        state("info_krx_daily", "blocked", 1, "data.krx.co.kr KRX 로그인 거절(CD010) · 2026-11-12 09:00 KST까지 이 출처 호출을 멈춤");
        state("econ_calendar_tradingview", "blocked", 1,
                "economic-calendar.tradingview.com HTTP 403(계층 browser) · 연속 5회 거부로 포기(운영자가 풀 때까지 다시 시도하지 않음)");
        state("info_blog_wolfstreet", "blocked", 1, null);

        assertThat(job().run()).isEqualTo(4);
    }

    @Test
    @DisplayName("이미 알린 차단이 사람 확인·포기로 바뀌면 단계마다 한 통 더 — 같은 단계나 낮은 단계로는 다시 보내지 않고, 회복은 한 통")
    void escalationIsToldOnce() {
        String human = "conversableeconomist.com 사람 확인 요구(계층 browser) · 2026-11-12 09:00 KST까지 이 출처 호출을 멈춤";
        String gaveUp = "conversableeconomist.com HTTP 403(계층 browser) · 연속 5회 거부로 포기(운영자가 풀 때까지 다시 시도하지 않음)";
        state(BLOG, "blocked", 2, SECOND);
        assertThat(job().run()).isEqualTo(1);

        state(BLOG, "blocked", 3, human);
        failure = "HTTP 500";
        assertThat(job().run()).as("보내지 못하면 단계도 올리지 않음").isZero();
        failure = null;
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        state(BLOG, "blocked", 4, SECOND.replace("연속 2회", "연속 4회"));
        assertThat(job().run()).as("사람 확인 뒤의 보통 거부").isZero();
        state(BLOG, "blocked", 5, human);
        assertThat(job().run()).isZero();

        state(BLOG, "blocked", 6, gaveUp);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent).hasSize(3);
        assertThat(sent.get(1)).contains("사람 확인 요구", "수집 차단 확인해 줘").doesNotContain("할 일 없음", "서버 IP가 막혀");
        assertThat(MarkdownV2Check.problems(sent.get(1))).as(sent.get(1)).isEmpty();
        assertThat(sent.get(2)).contains("포기", "수집 포기 풀어 줘").doesNotContain("할 일 없음");

        state(BLOG, "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(3)).contains("수집 회복", "할 일 없음").doesNotContain("Finviz", "잠시 멈춤");
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("사람 손이 필요한 사유의 글은 수집기가 적는 글과 같다")
    void personMarksMatchCollector() throws IOException {
        Path collector = Path.of("../collector/app");
        assumeTrue(Files.exists(collector), "collector/app을 찾을 수 없습니다");
        assertThat(Files.readString(collector.resolve("fetch/ladder.py"))).contains("return _HUMAN, \"" + SourceAlertJob.PERSON_MARKS.get(0) + "\"");
        assertThat(Files.readString(collector.resolve("tasks/info.py"))).contains("KRX " + SourceAlertJob.PERSON_MARKS.get(1) + "({exc.code})");
    }

    @Test
    @DisplayName("로그인 거절은 IP가 막힌 것이 아니라 고칠 것이 있다고 알린다")
    void loginRefusalTellsWhatToFix() {
        state("info_krx_daily", "blocked", 1, "data.krx.co.kr KRX 로그인 거절(CD010) — 비밀번호 변경 필요(krx.co.kr에서 바꾼 뒤 서버 .env를 고침) · "
                + "2026-11-12 09:00 KST까지 이 출처 호출을 멈춤");

        assertThat(job().run()).isEqualTo(1);

        assertThat(sent.get(0)).contains("로그인을 받아 주지 않아", "비밀번호 변경").doesNotContain("할 일 없음", "서버 IP가 막혀");
        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();
    }

    @Test
    @DisplayName("포기를 푼 뒤 다시 막히면 새로 센다 — 첫 거부는 조용히, 두 번째와 다시 포기할 때 한 통씩")
    void refusedAgainAfterRelease() {
        String gaveUp = "conversableeconomist.com HTTP 403(계층 browser) · 연속 5회 거부로 포기(운영자가 풀 때까지 다시 시도하지 않음)";
        longBlocked(5, gaveUp);
        assertThat(job().run()).isEqualTo(1);

        longBlocked(6, FIRST);
        assertThat(job().run()).as("포기했던 출처는 '오래 못 받음' 기한을 넘겨 있지만 첫 거부는 조용히").isZero();
        longBlocked(7, SECOND);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        longBlocked(8, SECOND.replace("연속 2회", "연속 3회"));
        assertThat(job().run()).isZero();
        longBlocked(10, gaveUp);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent).hasSize(3);
        assertThat(sent.get(2)).contains("수집 포기 풀어 줘");
    }

    /** 관심 대상 수집이 Finviz를 포기한 동안 깨기마다 남기는 사유(collector tests/test_search_watch.py가 같은 모양을 고정). */
    private static final String FINVIZ_GAVE_UP = "finviz.com HTTP 403(계층 browser, 응답 서버 cloudflare) · 연속 5회 거부로 포기"
            + "(운영자가 풀 때까지 다시 시도하지 않음) · 뉴스·공시는 계속 수집";

    @Test
    @DisplayName("QA-1162: 관심 대상 수집의 Finviz 포기는 한 통 — 글은 Finviz만 멈췄다고 하고, 풀리면 통과를 확인하는 방법을 적는다")
    void watchGiveUpNamesFinviz() {
        state("search_watch", "blocked", 1, FINVIZ_GAVE_UP);
        assertThat(job().run()).isEqualTo(1);
        state("search_watch", "blocked", 2, FINVIZ_GAVE_UP + " · 함께 받지 못함: google_en news.google.com HTTP 503");
        assertThat(job().run()).as("다음 깨기의 같은 판정").isZero();
        assertThat(sent.get(0)).contains("관심 대상 수집", "Finviz를 포기했습니다", "뉴스·공시는 계속 받습니다", "\"Finviz 수집 포기 풀어 줘\"")
                .doesNotContain("이 출처를 포기", "할 일 없음", "잠시 멈춤");
        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();

        state("search_watch", "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 회복", "실제로 받는지는 정보 검색에서").doesNotContain("할 일 없음");
        assertThat(MarkdownV2Check.problems(sent.get(1))).as(sent.get(1)).isEmpty();
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("QA-1162: 즉석 검색이 당한 거부를 알린 뒤 포기하면 한 통 더 — 포기가 아닌 거부의 회복 글은 전과 같다")
    void watchRejectionThenGiveUp() {
        String rejected = "finviz.com HTTP 403(계층 browser) · 2026-11-11 19:40 KST까지 이 출처 호출을 멈춤";
        state("search_watch", "blocked", 1, rejected);
        assertThat(job().run()).isEqualTo(1);
        state("search_watch", "blocked", 2, FINVIZ_GAVE_UP);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent.get(1)).contains("Finviz를 포기했습니다");

        table.clear();
        state("search_watch", "blocked", 1, rejected);
        job().run();
        state("search_watch", "ok", 1, null);
        job().run();
        assertThat(sent.get(3)).contains("수집 회복", "할 일 없음").doesNotContain("포기");

        state("search_watch", "blocked", 1, "finviz.com 사람 확인 요구(계층 browser) · 2026-11-12 09:00 KST까지 이 출처 호출을 멈춤");
        job().run();
        state("search_watch", "ok", 1, null);
        job().run();
        assertThat(sent.get(5)).as("사람 확인은 스스로 풀림").contains("수집 회복", "할 일 없음").doesNotContain("포기");
    }

    @Test
    @DisplayName("다른 태스크가 닫아 보내지 않은 실행도 닫힘의 단계대로 — 첫 거부면 미루고 포기면 바로")
    void unsentRunFollowsTheClosing() {
        state(BLOG, "blocked", 1, FIRST + " · 이미 닫혀 있어 보내지 않음");
        assertThat(job().run()).isZero();
        state(BLOG, "blocked", 2, "conversableeconomist.com HTTP 403 · 연속 5회 거부로 포기(운영자가 풀 때까지 다시 시도하지 않음) · 이미 닫혀 있어 보내지 않음");
        assertThat(job().run()).isEqualTo(1);
    }

    @Test
    @DisplayName("이미 알린 끊김 뒤의 첫 거부는 새로 알리지 않고 그 사건도 닫지 않는다 — 정상이 되면 회복 한 통")
    void firstRejectionKeepsAnOpenIncident() {
        state(BLOG, "failed", 3, "conversableeconomist.com HTTP 503");
        assertThat(job().run()).isEqualTo(1);

        state(BLOG, "blocked", 1, FIRST);
        assertThat(job().run()).isZero();
        assertThat(table.keySet()).containsExactly(BLOG + "|failed");

        state(BLOG, "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).contains("수집 회복", "받지 못함");
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("이미 알린 끊김이 첫 거부를 거쳐 두 번째 거부가 되면 새 종류로 한 통, 옛 기록은 조용히 닫는다")
    void openIncidentTurnsIntoBlockedOnTheSecond() {
        state(BLOG, "failed", 3, "conversableeconomist.com HTTP 503");
        job().run();
        state(BLOG, "blocked", 1, FIRST);
        job().run();
        state(BLOG, "blocked", 2, SECOND);

        assertThat(job().run()).isEqualTo(1);
        assertThat(sent).hasSize(2).noneSatisfy(text -> assertThat(text).contains("수집 회복"));
        assertThat(table.keySet()).containsExactly(BLOG + "|blocked");
    }

    @Test
    @DisplayName("첫 거부라도 '오래 못 받음' 기한을 넘겼으면 미루지 않는다 — 다음 수집이 돌지 않아도 이 기한에는 알린다")
    void firstRejectionIsNotHeldPastTheStaleLimit() {
        states.add(new SourceState(BLOG, "blocked", 1, FIRST, NOW.minus(Duration.ofMinutes(1440)), NOW, 1440, NOW.minus(Duration.ofDays(9))));
        assertThat(job().run()).as("기한과 같으면 아직").isZero();

        states.clear();
        states.add(new SourceState(BLOG, "blocked", 1, FIRST, NOW.minus(Duration.ofMinutes(1441)), NOW, 1440, NOW.minus(Duration.ofDays(9))));
        assertThat(job().run()).isEqualTo(1);

        states.clear();
        table.clear();
        states.add(new SourceState(BLOG, "blocked", 1, FIRST, null, NOW, 1440, NOW.minus(Duration.ofMinutes(1441))));
        assertThat(job().run()).as("한 번도 받지 못한 출처는 처음 기록부터").isEqualTo(1);
    }

    @Test
    @DisplayName("첫 거부 표지는 수집기 글과 같고, 두 번째 거부·포기의 글에는 없다")
    void firstRejectionMarkMatchesCollector() throws IOException {
        Path state = Path.of("../collector/app/fetch/state.py");
        assumeTrue(Files.exists(state), "collector/app/fetch/state.py를 찾을 수 없습니다");
        assertThat(Files.readString(state)).contains("FIRST_REJECTION = \"" + SourceIncidents.FIRST_REJECTION_MARK + "\"",
                "{FIRST_REJECTION if level == 1 else");
        assertThat(SECOND).doesNotContain(SourceIncidents.FIRST_REJECTION_MARK);
    }

    // ------------------------------------------------------------------ 자료 날짜가 멈춤(ADR 0061)

    /** 자료 날짜의 판정을 정합니다 — 멈춤이면 그 태스크의 사건도 함께. */
    private void content(String task, State state, Duration collectedAgo) {
        List<SourceIncidents.Incident> incidents = state != State.AGED ? List.of() : List.of(SourceIncidents.aged(task, List.of(
                new ContentAgeService.Age("paper.quotes", task, NOW.minus(collectedAgo), LocalDate.of(2026, 11, 9), LocalDate.of(2026, 11, 10), state)), NOW));
        when(contentAge.check(any())).thenReturn(new ContentAgeService.Check(incidents, Map.of(task, state)));
    }

    @Test
    @DisplayName("자료 날짜가 멈추면 한 통, 이어지는 동안 다시 보내지 않고, 날짜가 따라잡으면 회복 한 통")
    void agedOnceAndRecovers() {
        content("paper_quotes", State.AGED, Duration.ofMinutes(5));
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent.get(0)).contains("수집 끊김", InfoSources.label("paper_quotes"), "자료 날짜가 멈춤", "수집은 성공했지만", "*할 일*", "데이터 저장소 상태")
                .doesNotContain("직전 저장본은 그대로");
        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();

        content("paper_quotes", State.OK, Duration.ZERO);
        assertThat(job().run()).isEqualTo(1);
        assertThat(job().run()).isZero();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1)).contains("수집 회복", "자료 날짜가 멈춤");
        assertThat(table).isEmpty();
    }

    @Test
    @DisplayName("판정하지 못하면(UNKNOWN) 회복을 알리지도 닫지도 않고, 다시 멈춤이어도 같은 사건이다 — 회복 글을 못 보내면 다음 주기에 다시")
    void agedUnknownKeepsOpen() {
        content("paper_quotes", State.AGED, Duration.ofMinutes(5));
        job().run();

        content("paper_quotes", State.UNKNOWN, Duration.ZERO);
        assertThat(job().run()).isZero();
        assertThat(table).containsOnlyKeys("paper_quotes|aged");

        content("paper_quotes", State.AGED, Duration.ofMinutes(5));
        assertThat(job().run()).isZero();

        content("paper_quotes", State.OK, Duration.ZERO);
        failure = "HTTP 502";
        assertThat(job().run()).isZero();
        assertThat(table).containsOnlyKeys("paper_quotes|aged");
        failure = null;
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent).hasSize(2);
    }

    @Test
    @DisplayName("저장본이 여섯 시간 넘게 새로 저장되지 않은 멈춤에는 '수집은 성공했지만'이라고 쓰지 않는다")
    void agedWithoutNewSnapshot() {
        content("paper_quotes", State.AGED, Duration.ofHours(30));
        job().run();
        assertThat(sent.get(0)).contains("새로 저장되지 않").doesNotContain("수집은 성공했지만");
        assertThat(MarkdownV2Check.problems(sent.get(0))).as(sent.get(0)).isEmpty();
    }

    @Test
    @DisplayName("같은 태스크가 이미 끊겼으면 그 사건만 알리고, 열린 자료 날짜 사건은 회복 글 없이 닫는다")
    void brokenSourceWinsOverAged() {
        content("info_naver_flows", State.AGED, Duration.ofMinutes(5));
        assertThat(job().run()).isEqualTo(1);

        state("info_naver_flows", "blocked", 1, "HTTP 403");
        assertThat(job().run()).isEqualTo(1);

        assertThat(sent.get(1)).contains("차단됨").doesNotContain("수집 회복");
        assertThat(table).containsOnlyKeys("info_naver_flows|blocked");
    }

    @Test
    @DisplayName("V50 전(표가 aged를 받지 않음)이나 판정 실패에도 기존 네 종류의 끊김·회복은 그대로 알린다")
    void agedFailureDoesNotStopOthers() {
        state("info_blog_wolfstreet", "blocked", 1, "HTTP 403");
        content("paper_quotes", State.AGED, Duration.ofMinutes(5));
        doThrow(new DataIntegrityViolationException("source_alerts_kind_check"))
                .when(alerts).open(anyString(), anyString(), eq("aged"), any(), any());

        assertThat(job().run()).isEqualTo(1);
        assertThat(sent).singleElement().satisfies(text -> assertThat(text).contains("Wolf Street"));

        when(contentAge.check(any())).thenThrow(new IllegalStateException("판정 실패"));
        state("info_blog_wolfstreet", "ok", 1, null);
        assertThat(job().run()).isEqualTo(1);
        assertThat(sent.get(1)).contains("수집 회복", "Wolf Street");
    }

    @Test
    @DisplayName("거부 실행을 세는 앞머리는 수집기가 실행 기록에 적는 글과 같다")
    void rejectedPrefixMatchesCollector() throws IOException {
        Path http = Path.of("../collector/app/http.py");
        Path runner = Path.of("../collector/app/tasks/runner.py");
        assumeTrue(Files.exists(http) && Files.exists(runner), "collector/app의 http.py·tasks/runner.py를 찾을 수 없습니다");
        assertThat(Files.readString(http)).contains("REJECTED_MARK = \"거부됨\"");
        assertThat(Files.readString(runner)).contains("REJECTED_PREFIX = f\"{http.REJECTED_MARK}: \"");
        assertThat(InfoStore.REJECTED_PREFIX).isEqualTo("거부됨: ");
    }
}
