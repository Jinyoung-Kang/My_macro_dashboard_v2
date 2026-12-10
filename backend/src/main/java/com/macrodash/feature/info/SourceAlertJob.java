package com.macrodash.feature.info;

import com.macrodash.Kst;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 수집 출처 끊김 알림(ADR 0035 결정 7, ADR 0026 결정 4·5의 닫힘 알림을 넓힘) — 차단 통과 수집 계층(polite)의 출처가 끊기면 운영 봇으로 텔레그램 한 통,
 * 풀리면 한 통을 보냅니다. 화면의 안내 띠는 같은 판정({@link SourceIncidents})을 {@code GET /api/info/sources}로 읽습니다.
 *
 * <ul>
 *   <li><b>한 사건에 한 통</b>: 사건(태스크 + 종류)마다 처음 볼 때 한 번. 보낸 것·못 보낸 것은 표 {@code source_alerts}에 있어 배포로 다시 떠도
 *       같은 사건을 다시 알리지 않고, 보내지 못한 것은 다음 주기에 다시 보냅니다.</li>
 *   <li><b>회복은 정상이 됐을 때만</b>(QA-404): 그 태스크에 지금 사건이 없고 마지막 판정이 정상일 때 한 통. 끊김의 종류만 바뀐 옛 기록은
 *       조용히 닫고, 아직 실패 중이면 열린 채 둡니다. 회복 글은 보낸 뒤에 기록해 보내지 못하면 다음 주기에 다시 보냅니다.</li>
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

    private static final Logger log = LoggerFactory.getLogger(SourceAlertJob.class);

    private final InfoStore info;
    private final SourceAlertStore alerts;
    private final PaperTelegram telegram;
    private final Clock clock;

    @Autowired
    public SourceAlertJob(InfoStore info, SourceAlertStore alerts, PaperTelegram telegram) {
        this(info, alerts, telegram, Clock.systemUTC());
    }

    SourceAlertJob(InfoStore info, SourceAlertStore alerts, PaperTelegram telegram, Clock clock) {
        this.info = info;
        this.alerts = alerts;
        this.telegram = telegram;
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
        List<SourceIncidents.Incident> incidents = SourceIncidents.build(states, now);
        Map<String, SourceAlertStore.Open> open = alerts.open().stream()
                .collect(Collectors.toMap(SourceAlertStore.Open::key, Function.identity()));
        int sent = 0;
        for (SourceIncidents.Incident incident : incidents) {
            SourceAlertStore.Open known = open.remove(incident.key());
            if (known == null) {
                alerts.open(incident.key(), incident.task(), incident.kind(), incident.reason(), now);
            } else if (known.notifiedAt() != null) {
                continue;
            }
            String error = telegram.send(downText(incident, rejections(incident, now)));
            if (error != null) {
                log.warn("수집 출처 끊김 알림을 보내지 못함 — 다음 주기에 다시: {}", error);
                return sent;
            }
            alerts.notified(incident.key(), now);
            sent++;
        }
        // 열린 기록인데 지금 그 키(태스크|종류)의 사건이 없는 것 — 회복인지 가립니다(QA-404).
        Set<String> broken = incidents.stream().map(SourceIncidents.Incident::task).collect(Collectors.toSet());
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
            if (gone.notifiedAt() == null) {
                alerts.recovered(gone.key(), now);          // 알리지 못한 채 풀린 사건은 회복도 알리지 않습니다
                continue;
            }
            String error = telegram.send(upText(gone, now));
            if (error != null) {
                // 보낸 뒤에 기록합니다 — 닫지 않고 두어 다음 주기에 다시 보냅니다.
                log.warn("수집 출처 회복 알림을 보내지 못함 — 다음 주기에 다시: {}", error);
                continue;
            }
            alerts.recovered(gone.key(), now);
            sent++;
        }
        return sent;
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
     * 끊김 알림 글(텔레그램 HTML 서식).
     *
     * @param rejections 최근 {@link SourceIncidents#REJECTION_WINDOW 30일}에 이 출처가 거부로 끝난 실행 수(지금 사건 포함) — 0이면 줄을 싣지 않습니다
     */
    static String downText(SourceIncidents.Incident incident, int rejections) {
        StringBuilder out = new StringBuilder();
        out.append(PaperTelegram.bold("수집 끊김")).append("\n\n");
        out.append(PaperTelegram.bold("출처")).append(' ').append(PaperTelegram.esc(incident.label())).append('\n');
        out.append(PaperTelegram.bold("종류")).append(' ').append(PaperTelegram.esc(incident.kindLabel())).append('\n');
        if (incident.reason() != null && !incident.reason().isBlank()) {
            out.append(PaperTelegram.bold("사유")).append(' ').append(PaperTelegram.esc(incident.reason())).append('\n');
        }
        if (rejections > 0) {
            out.append(PaperTelegram.bold("이력")).append(' ')
                    .append(PaperTelegram.esc("최근 " + SourceIncidents.REJECTION_WINDOW.toDays() + "일 동안 거부 " + rejections + "회(이번 포함)"))
                    .append('\n');
        }
        String next = switch (incident.kind()) {
            case "blocked" -> incident.reason() != null && incident.reason().contains(GIVE_UP_MARK)
                    ? "서버 IP가 계속 막혀 이 출처를 포기했습니다 — 운영자가 풀 때까지 다시 시도하지 않습니다."
                    : "서버 IP가 막혀 이 출처만 잠시 멈췄습니다. 정해진 시각 뒤 스스로 다시 시도합니다(개인 IP로 돌리지 않음).";
            case "format" -> "출처의 화면·피드 형식이 바뀐 것 같습니다. 수집기 파서를 고쳐야 할 수 있습니다.";
            case "failed" -> "출처가 연속으로 응답하지 않았습니다. 스스로 다시 시도합니다.";
            default -> "마지막 성공이 오래됐습니다. 상태 화면의 그 태스크 기록을 보세요.";
        };
        out.append('\n').append(PaperTelegram.esc(next + " 직전 저장본은 그대로이고, 화면: 정보 수집 > 출처 상태."));
        out.append("\n\n").append(PaperTelegram.bold("실행")).append(' ').append(PaperTelegram.esc(action(incident, rejections)));
        return out.toString();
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
            case "blocked" -> incident.reason() != null && incident.reason().contains(GIVE_UP_MARK)
                    ? "Claude Code에 \"" + label + " 수집 포기 풀어 줘\"라고 하면 됩니다(절차: docs/DATA_SOURCES.md '닫힘·포기를 푸는 방법'). 막힌 원인이 그대로면 다시 막힐 수 있습니다."
                    : rejections >= SourceIncidents.REPEAT_REJECTIONS
                    ? "스스로 다시 시도합니다. 다만 되풀이되는 차단이라 Claude Code에 \"" + label + " 수집 차단 확인해 줘\"라고 하면 원인을 봅니다."
                    : "할 일 없음 — 스스로 다시 시도합니다. 하루 넘게 이어지면 Claude Code에 \"" + label + " 수집 차단 확인해 줘\".";
            case "format" -> "Claude Code에 \"" + label + " 수집 형식 바뀜 고쳐 줘\"라고 하면 됩니다(수집기 파서를 고쳐 배포).";
            case "failed" -> "할 일 없음 — 스스로 다시 시도합니다. 하루 넘게 이어지면 Claude Code에 \"" + label + " 수집 실패 확인해 줘\".";
            default -> "화면 정보 수집 > 출처 상태에서 그 태스크 기록을 보고, 이어지면 Claude Code에 \"" + label + " 수집 확인해 줘\".";
        };
    }

    /** 회복 알림 글. */
    static String upText(SourceAlertStore.Open gone, Instant now) {
        return PaperTelegram.bold("수집 회복") + "\n\n"
                + PaperTelegram.bold("출처") + ' ' + PaperTelegram.esc(InfoSources.label(gone.task())) + '\n'
                + PaperTelegram.bold("끊겼던 종류") + ' ' + PaperTelegram.esc(SourceIncidents.kindLabel(gone.kind())) + '\n'
                + PaperTelegram.bold("기간") + ' ' + PaperTelegram.esc(Kst.stamp(gone.openedAt()) + " ~ " + Kst.stamp(now)) + "\n\n"
                + PaperTelegram.bold("실행") + ' ' + PaperTelegram.esc("할 일 없음.");
    }
}
