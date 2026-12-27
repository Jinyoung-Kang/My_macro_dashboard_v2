package com.macrodash.feature.info;

import com.macrodash.Kst;
import com.macrodash.analytics.ContentAge;
import com.macrodash.feature.paper.PaperTelegram;
import com.macrodash.store.InfoStore;
import com.macrodash.store.InfoStore.SourceState;
import com.macrodash.store.SourceAlertStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 수집 출처 끊김 알림(ADR 0035 결정 7, ADR 0026 결정 4·5의 닫힘 알림을 넓힘) — 차단 통과 수집 계층(polite)의 출처가 끊기면 운영 봇으로 텔레그램 한 통,
 * 풀리면 한 통을 보냅니다. 화면의 안내 띠는 같은 판정({@link SourceIncidents})을 {@code GET /api/info/sources}로 읽습니다 — 첫 거부만 화면에는
 * 바로 보이고 여기서는 미룹니다.
 *
 * <ul>
 *   <li><b>한 사건에 한 통</b>: 사건(태스크 + 종류)마다 처음 볼 때 한 번. 보낸 것·못 보낸 것은 표 {@code source_alerts}에 있어 배포로 다시 떠도
 *       같은 사건을 다시 알리지 않고, 보내지 못한 것은 다음 주기에 다시 보냅니다.</li>
 *   <li><b>첫 거부는 미룸</b>(ADR 0035 덧붙임 2026-12-27): 그 호스트가 두 번 잇달아 거부하면 알립니다({@link SourceIncidents#firstRejection}). 기록도
 *       남기지 않으므로 다음 수집에서 풀리면 회복 글도 없습니다. 사람 확인·로그인 거절·포기는 첫 번째에 바로 알립니다. 이미 알린 사건 뒤의 첫 거부는
 *       그 사건을 닫지 않습니다(아직 정상이 아님).</li>
 *   <li><b>더 무거운 차단이 되면 한 통 더</b>: 이미 알린 차단이 사람 확인·로그인 거절이나 포기로 바뀌면 다시 알립니다({@link #severity} — 같은
 *       단계는 되풀이하지 않습니다). 포기는 사람이 풀어야 다시 받는데 앞 글은 '할 일 없음'이었을 수 있습니다.</li>
 *   <li><b>포기를 푼 뒤는 새로 셈</b>: 포기로 알린 차단이 포기가 아닌 거부로 바뀌었으면 사람이 푼 것이므로 처음처럼 다시 알립니다 — 첫 거부는 '오래 못
 *       받음' 기한을 넘겼어도 미룹니다(포기했던 출처는 늘 그 기한을 넘겨 있음).</li>
 *   <li><b>회복은 정상이 됐을 때만</b>(QA-404): 그 태스크에 지금 사건이 없고 마지막 판정이 정상일 때 한 통. 끊김의 종류만 바뀐 옛 기록은
 *       조용히 닫고, 아직 실패 중이면 열린 채 둡니다. 회복 글은 보낸 뒤에 기록해 보내지 못하면 다음 주기에 다시 보냅니다.</li>
 *   <li><b>자료 날짜가 멈춤</b>(ADR 0061): 모든 태스크의 저장본 날짜({@link ContentAgeService})로 알리고, 회복도 그 판정으로 가립니다.</li>
 *   <li><b>읽기만</b>: 수집기 표({@code fetch_source_state})는 읽기만 하고 수집을 일으키지 않습니다(ADR 0008).</li>
 *   <li><b>켜짐</b>: 텔레그램 값이 둘 다 있을 때만(서버). 모의 매매 정기 작업({@code PAPER_ENABLED})과 무관합니다.</li>
 *   <li>글에는 출처 이름·종류·사유 한 줄만 싣습니다(주소·본문 없음). 차단 사건에는 최근 {@link SourceIncidents#REJECTION_WINDOW 30일}의
 *       거부 횟수를 한 줄 더 싣고(2026-12-10 — 수집기 실행 기록을 읽기만), {@link SourceIncidents#REPEAT_REJECTIONS}회 이상이면 할 일을
 *       '원인 확인'으로 바꿉니다. 횟수를 읽지 못하면 그 줄을 싣지 않습니다(0으로 채우지 않음).</li>
 * </ul>
 */
@Service
public class SourceAlertJob {

    /** 수집기가 포기로 닫을 때 사유 줄에 적는 글(collector/app/fetch/state.py Closed.message — 시험이 그 파일과 대조합니다). */
    static final String GIVE_UP_MARK = "포기";
    /** 사람이 보아야 하는 닫힘의 사유 글 — 사람 확인(collector/app/fetch/ladder.py judge), KRX 로그인 거절(tasks/info.py). 시험이 그 파일들과 대조합니다. */
    static final String HUMAN_CHECK_MARK = "사람 확인 요구";
    static final String LOGIN_MARK = "로그인 거절";
    static final List<String> PERSON_MARKS = List.of(HUMAN_CHECK_MARK, LOGIN_MARK);
    /** 여러 출처를 함께 받는 태스크 — '포기'는 그 가운데 Finviz 하나이고 뉴스·공시는 계속 받습니다(QA-1162, collector tasks/search_watch). */
    static final String WATCH_TASK = "search_watch";
    /** {@link #severity}의 가장 높은 단계. */
    private static final int GAVE_UP = 2;

    private static final Logger log = LoggerFactory.getLogger(SourceAlertJob.class);

    private final InfoStore info;
    private final SourceAlertStore alerts;
    private final PaperTelegram telegram;
    private final ContentAgeService contentAge;
    private final Clock clock;

    @Autowired
    public SourceAlertJob(InfoStore info, SourceAlertStore alerts, PaperTelegram telegram, ContentAgeService contentAge) {
        this(info, alerts, telegram, contentAge, Clock.systemUTC());
    }

    SourceAlertJob(InfoStore info, SourceAlertStore alerts, PaperTelegram telegram, ContentAgeService contentAge, Clock clock) {
        this.info = info;
        this.alerts = alerts;
        this.telegram = telegram;
        this.contentAge = contentAge;
        this.clock = clock;
    }

    /** 정기 실행 — 텔레그램 값이 있을 때만. 예외는 로그로만. */
    @Scheduled(initialDelayString = "${dashboard.info.alert-initial-delay-ms:210000}",
            fixedDelayString = "${dashboard.info.alert-interval-ms:300000}")
    public void scheduledRun() {
        if (!telegram.configured()) {
            return;
        }
        try {
            run();
        } catch (RuntimeException e) {
            log.warn("수집 출처 끊김 알림 작업 실패 — 다음 주기에 다시 봅니다: {}", e.toString());
        }
    }

    /** @return 이번에 보낸 통 수(끊김·회복) */
    synchronized int run() {
        if (!info.ready() || !alerts.ready()) {
            return 0;
        }
        Instant now = clock.instant();
        List<SourceState> states = info.states();
        Set<String> held = states.stream().filter(state -> SourceIncidents.firstRejection(state, now))
                .map(SourceState::task).collect(Collectors.toSet());
        List<SourceIncidents.Incident> incidents = SourceIncidents.build(states, now).stream()
                .filter(incident -> !held.contains(incident.task())).toList();
        Set<String> broken = incidents.stream().map(SourceIncidents.Incident::task).collect(Collectors.toSet());
        Map<Boolean, Map<String, SourceAlertStore.Open>> open = alerts.open().stream()
                .collect(Collectors.partitioningBy(row -> SourceIncidents.AGED.equals(row.kind()),
                        Collectors.toMap(SourceAlertStore.Open::key, Function.identity())));
        int sent = runSources(states, incidents, broken, open.get(false), now);
        try {
            sent += runAged(broken, open.get(true), now);
        } catch (RuntimeException e) {
            // 따로 잡습니다 — 자료 날짜 쪽의 잘못(판정 실패, V50이 아직 없어 종류를 받지 않는 표)이 위 네 종류의 알림을 멈추지 않게.
            log.warn("자료 날짜 알림을 처리하지 못함 — 다음 주기에 다시 봅니다: {}", e.toString());
        }
        return sent;
    }

    /** 차단·형식 바뀜·받지 못함·오래 못 받음(차단 통과 수집 출처의 판정). */
    private int runSources(List<SourceState> states, List<SourceIncidents.Incident> incidents, Set<String> broken,
                           Map<String, SourceAlertStore.Open> open, Instant now) {
        int sent = 0;
        for (SourceIncidents.Incident incident : incidents) {
            int told = announce(incident, open.remove(incident.key()), now);
            if (told < 0) {
                return sent;
            }
            sent += told;
        }
        // 열린 기록인데 지금 그 키(태스크|종류)의 사건이 없는 것 — 회복인지 가립니다(QA-404).
        Map<String, SourceState> byTask = states.stream().collect(Collectors.toMap(SourceState::task, Function.identity(), (a, b) -> a));
        for (SourceAlertStore.Open gone : open.values()) {
            if (broken.contains(gone.task())) {
                // 끊김의 종류만 바뀌었습니다(받지 못함 → 차단됨 등). 새 종류의 끊김은 위에서 알렸고, 옛 키는 조용히 닫습니다 —
                // 여기서 '수집 회복'을 보내면 아직 끊긴 출처의 마지막 글이 회복이 됩니다.
                alerts.recovered(gone.key(), now);
                continue;
            }
            SourceState state = byTask.get(gone.task());
            if (state == null) {
                alerts.recovered(gone.key(), now);          // 판정 기록이 없어진 태스크 — 회복이라 할 근거가 없어 알리지 않고 닫습니다
                continue;
            }
            if (!"ok".equals(state.status())) {
                // 사건 문턱 아래의 실패(차단이 풀린 뒤 첫 실행이 실패 1회 등) — 아직 정상이 아니므로 열린 채 둡니다.
                // 정상이 되면 그때 회복을 알리고, 다시 같은 종류로 끊기면 같은 사건으로 이어집니다.
                continue;
            }
            sent += recover(gone, now);
        }
        return sent;
    }

    /**
     * 자료 날짜가 멈춤(ADR 0061). 대상이 대부분 차단 통과 수집이 아니라 {@link SourceState}가 없으므로, 회복은 자료 날짜의 판정이 {@code OK}일 때입니다 —
     * 모르면({@code UNKNOWN} — 날짜를 읽지 못함·달력 없음) 열린 채 둡니다.
     *
     * @param broken 위 네 종류의 사건이 있는 태스크 — 그 사건만 알립니다
     */
    private int runAged(Set<String> broken, Map<String, SourceAlertStore.Open> open, Instant now) {
        ContentAgeService.Check check = contentAge.check(now);
        int sent = 0;
        for (SourceIncidents.Incident incident : check.incidents()) {
            if (broken.contains(incident.task())) {
                continue;
            }
            int told = announce(incident, open.remove(incident.key()), now);
            if (told < 0) {
                return sent;
            }
            sent += told;
        }
        for (SourceAlertStore.Open gone : open.values()) {
            ContentAge.State state = check.tasks().get(gone.task());
            if (broken.contains(gone.task()) || state == null) {
                alerts.recovered(gone.key(), now);          // 다른 종류의 끊김으로 바뀌었거나 점검 표에서 빠진 태스크 — 알리지 않고 닫습니다
            } else if (state == ContentAge.State.OK) {
                sent += recover(gone, now);
            }
        }
        return sent;
    }

    /** 사건 하나를 (처음이면 열고) 알립니다. @return 보냈으면 1, 이미 알린 사건이면 0, 보내지 못했으면 -1(다음 주기에 다시) */
    private int announce(SourceIncidents.Incident incident, SourceAlertStore.Open known, Instant now) {
        if (known == null) {
            alerts.open(incident.key(), incident.task(), incident.kind(), incident.reason(), now);
        } else if (known.notifiedAt() != null) {
            int stage = severity(incident.kind(), incident.reason());
            int told = severity(known.kind(), known.reason());
            boolean released = told == GAVE_UP && stage < GAVE_UP;       // 포기는 운영자가 풀어야 사라집니다
            if (stage <= told && !released || released && says(incident, SourceIncidents.FIRST_REJECTION_MARK)) {
                return 0;
            }
        }
        String error = telegram.send(downText(incident, rejections(incident, now)));
        if (error != null) {
            log.warn("수집 출처 끊김 알림을 보내지 못함 — 다음 주기에 다시: {}", error);
            return -1;
        }
        alerts.notified(incident.key(), incident.reason(), now);
        return 1;
    }

    /** 차단이 사람 손을 얼마나 바라는가 — 0 스스로 풀림(거부 물러남), 1 사람 확인·로그인 거절, {@link #GAVE_UP} 포기. 차단이 아니면 0입니다. */
    static int severity(String kind, String reason) {
        if (!"blocked".equals(kind) || reason == null) {
            return 0;
        }
        return reason.contains(GIVE_UP_MARK) ? GAVE_UP : PERSON_MARKS.stream().anyMatch(reason::contains) ? 1 : 0;
    }

    /** 풀린 사건을 알리고 닫습니다. @return 보냈으면 1 */
    private int recover(SourceAlertStore.Open gone, Instant now) {
        if (gone.notifiedAt() == null) {
            alerts.recovered(gone.key(), now);          // 알리지 못한 채 풀린 사건은 회복도 알리지 않습니다
            return 0;
        }
        String error = telegram.send(upText(gone, now));
        if (error != null) {
            // 보낸 뒤에 기록합니다 — 닫지 않고 두어 다음 주기에 다시 보냅니다.
            log.warn("수집 출처 회복 알림을 보내지 못함 — 다음 주기에 다시: {}", error);
            return 0;
        }
        alerts.recovered(gone.key(), now);
        return 1;
    }

    /** 차단 사건의 최근 거부 횟수(지금 사건 포함) — 차단이 아니거나 읽지 못하면 0(글에 싣지 않음). 알림을 막지 않습니다. */
    private int rejections(SourceIncidents.Incident incident, Instant now) {
        if (!"blocked".equals(incident.kind())) {
            return 0;
        }
        try {
            return info.rejections(incident.task(), now.minus(SourceIncidents.REJECTION_WINDOW));
        } catch (RuntimeException e) {
            log.warn("수집 출처의 거부 이력을 읽지 못함 — 이력 없이 알립니다: {}", e.toString());
            return 0;
        }
    }

    /** 끊김 알림 글 — 거부 이력 없이. */
    static String downText(SourceIncidents.Incident incident) {
        return downText(incident, 0);
    }

    /**
     * 끊김 알림 글(모양은 모든 알림과 같은 도우미 — {@link PaperTelegram#section}).
     *
     * @param rejections 최근 {@link SourceIncidents#REJECTION_WINDOW 30일}에 이 출처가 거부로 끝난 실행 수(지금 사건 포함) — 0이면 줄을 싣지 않습니다
     */
    static String downText(SourceIncidents.Incident incident, int rejections) {
        List<String> facts = new ArrayList<>();
        facts.add(PaperTelegram.field("종류", incident.kindLabel()));
        if (incident.reason() != null && !incident.reason().isBlank()) {
            facts.add(PaperTelegram.field("사유", incident.reason()));
        }
        if (rejections > 0) {
            facts.add(PaperTelegram.field("이력", "최근 " + SourceIncidents.REJECTION_WINDOW.toDays() + "일 동안 거부 " + rejections + "회(이번 포함)"));
        }
        boolean aged = SourceIncidents.AGED.equals(incident.kind());
        String next = switch (incident.kind()) {
            case "blocked" -> says(incident, GIVE_UP_MARK)
                    ? WATCH_TASK.equals(incident.task())
                    ? "서버 IP가 계속 막혀 Finviz를 포기했습니다 — 운영자가 풀 때까지 다시 시도하지 않습니다. 뉴스·공시는 계속 받습니다."
                    : "서버 IP가 계속 막혀 이 출처를 포기했습니다 — 운영자가 풀 때까지 다시 시도하지 않습니다."
                    : says(incident, LOGIN_MARK)
                    ? "출처가 로그인을 받아 주지 않아 이 출처만 사유의 시각까지 멈췄습니다. 까닭을 고치지 않으면 다시 거절됩니다."
                    : says(incident, HUMAN_CHECK_MARK)
                    ? "출처가 사람 확인을 요구해 이 출처만 사유의 시각까지 멈췄습니다. 사람 확인은 풀지 않고, 그 뒤 스스로 다시 시도합니다."
                    : "서버 IP가 막혀 이 출처만 잠시 멈췄습니다. 정해진 시각 뒤 스스로 다시 시도합니다(개인 IP로 돌리지 않음).";
            case "format" -> "출처의 화면·피드 형식이 바뀐 것 같습니다. 수집기 파서를 고쳐야 할 수 있습니다.";
            case "failed" -> "출처가 연속으로 응답하지 않았습니다. 스스로 다시 시도합니다.";
            case SourceIncidents.AGED -> notSaved(incident)
                    ? "저장본이 새로 저장되지 않은 채 자료의 날짜가 멈췄습니다. 수집이 실패했거나 출처가 새 자료를 주지 않았습니다."
                    : "수집은 성공했지만 받은 자료의 날짜가 멈췄습니다. 화면에는 그 날짜까지의 값이 보입니다.";
            default -> "마지막 성공이 오래됐습니다. 상태 화면의 그 태스크 기록을 보세요.";
        };
        return PaperTelegram.message(PaperTelegram.title("수집 끊김", incident.label()), String.join("\n", facts),
                PaperTelegram.section("상황", PaperTelegram.sentences(aged ? next : next + " 직전 저장본은 그대로입니다.")),
                PaperTelegram.section("할 일", PaperTelegram.sentences(action(incident, rejections))),
                PaperTelegram.field("화면", aged ? "데이터 저장소 상태 > 스냅샷" : "정보 수집 > 출처 상태"));
    }

    private static boolean says(SourceIncidents.Incident incident, String mark) {
        return incident.reason() != null && incident.reason().contains(mark);
    }

    private static boolean notSaved(SourceIncidents.Incident incident) {
        return says(incident, SourceIncidents.NOT_SAVED_MARK);
    }

    /**
     * 받은 사람이 할 일(2026-11-13 사용자 요청 — 운영 알림에 실행 내용을 함께). 사용자는 명령을 직접 치지 않으므로 손이 필요한 경우는 Claude Code에 맡길 말을,
     * 스스로 풀리는 경우는 '할 일 없음'과 언제 맡길지를 적습니다.
     */
    static String action(SourceIncidents.Incident incident) {
        return action(incident, 0);
    }

    /** @param rejections 최근 30일의 거부 횟수(지금 사건 포함, 모르면 0) — 되풀이되는 차단이면 기다리지 말고 원인을 보게 합니다 */
    static String action(SourceIncidents.Incident incident, int rejections) {
        String label = incident.label();
        return switch (incident.kind()) {
            case "blocked" -> says(incident, GIVE_UP_MARK)
                    ? "Claude Code에 \"" + (WATCH_TASK.equals(incident.task()) ? "Finviz" : label) + " 수집 포기 풀어 줘\"라고 하면 됩니다(절차: docs/DATA_SOURCES.md '닫힘·포기를 푸는 방법'). 막힌 원인이 그대로면 다시 막힐 수 있습니다."
                    : says(incident, LOGIN_MARK)
                    ? "사유에 적힌 것을 고칩니다(비밀번호 변경이면 출처에서 바꾼 뒤 서버 .env). 적힌 것이 없으면 Claude Code에 \"" + label + " 수집 차단 확인해 줘\"."
                    : says(incident, HUMAN_CHECK_MARK)
                    ? "Claude Code에 \"" + label + " 수집 차단 확인해 줘\"라고 하면 되풀이되는지 봅니다."
                    : rejections >= SourceIncidents.REPEAT_REJECTIONS
                    ? "스스로 다시 시도합니다. 다만 되풀이되는 차단이라 Claude Code에 \"" + label + " 수집 차단 확인해 줘\"라고 하면 원인을 봅니다."
                    : "할 일 없음 — 스스로 다시 시도합니다. 하루 넘게 이어지면 Claude Code에 \"" + label + " 수집 차단 확인해 줘\".";
            case "format" -> "Claude Code에 \"" + label + " 수집 형식 바뀜 고쳐 줘\"라고 하면 됩니다(수집기 파서를 고쳐 배포).";
            case "failed" -> "할 일 없음 — 스스로 다시 시도합니다. 하루 넘게 이어지면 Claude Code에 \"" + label + " 수집 실패 확인해 줘\".";
            case SourceIncidents.AGED -> "할 일 없음 — 날짜가 따라잡으면 회복을 알립니다. 하루 넘게 이어지면 Claude Code에 \"" + label + " 자료 날짜 확인해 줘\".";
            default -> "화면 정보 수집 > 출처 상태에서 그 태스크 기록을 보고, 이어지면 Claude Code에 \"" + label + " 수집 확인해 줘\".";
        };
    }

    /** 회복 알림 글. */
    static String upText(SourceAlertStore.Open gone, Instant now) {
        // 관심 대상 수집은 Finviz를 묻지 않은 깨기에도 정상으로 돌아옵니다 — 포기를 풀었다는 뜻이지 Finviz가 통과했다는 뜻이 아닙니다.
        boolean unproven = WATCH_TASK.equals(gone.task()) && severity(gone.kind(), gone.reason()) == GAVE_UP;
        return PaperTelegram.message(PaperTelegram.title("수집 회복", InfoSources.label(gone.task())),
                PaperTelegram.field("끊겼던 종류", SourceIncidents.kindLabel(gone.kind())) + "\n"
                        + PaperTelegram.field("기간", Kst.stamp(gone.openedAt()) + " ~ " + Kst.stamp(now)),
                PaperTelegram.section("할 일", PaperTelegram.sentences(unproven
                        ? "포기를 풀어 Finviz를 다시 묻습니다. 실제로 받는지는 정보 검색에서 미국 종목의 뉴스를 열면 보입니다."
                        : "할 일 없음.")));
    }
}
