package com.macrodash.feature.info;

import com.macrodash.store.Datasets;
import com.macrodash.store.InfoStore.SourceState;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 수집 출처 끊김 판정(ADR 0035 결정 6) — 순수 계산입니다(저장소를 모름). 입력은 polite 태스크마다의 마지막 판정, 출력은 지금 끊긴 출처.
 *
 * <ul>
 *   <li>차단(blocked) — 출처가 거부해 그 출처만 잠시 멈춤(물러남·사람 확인·포기). 화면에는 바로 보입니다. 텔레그램은 첫 거부면 미룹니다
 *       ({@link #firstRejection}, ADR 0035 덧붙임 2026-12-27).</li>
 *   <li>형식 바뀜(format) — 연속 {@value #FORMAT_STREAK}회. 한 번은 출처의 일시적인 빈 응답일 수 있습니다.</li>
 *   <li>받지 못함(failed) — 404·5xx·전송 실패가 연속 {@value #FAILED_STREAK}회.</li>
 *   <li>오래 못 받음(stale) — 마지막 성공(없으면 처음 기록)이 그 출처 간격 상한의 세 배({@code stale_after_minutes})보다 오래됨.</li>
 *   <li>자료 날짜가 멈춤(aged, ADR 0061) — 받은 자료의 날짜가 기한을 넘게 뒤짐. 위 넷과 달리 polite 판정이 아니라 저장본의 날짜로 정하고
 *       ({@link ContentAgeService}), 모든 태스크가 대상입니다.</li>
 * </ul>
 * 한 출처에는 사건 하나만 둡니다(차단 &gt; 형식 바뀜 &gt; 받지 못함 &gt; 오래 못 받음 &gt; 자료 날짜가 멈춤).
 */
public final class SourceIncidents {

    static final int FORMAT_STREAK = 2;
    static final int FAILED_STREAK = 3;

    /** 처음 거부당했을 때 수집기가 사유에 붙이는 글(collector/app/fetch/state.py FIRST_REJECTION — 시험이 그 파일과 대조합니다). */
    static final String FIRST_REJECTION_MARK = "첫 거부";

    /** 연속 거부로 포기한 출처의 사유에 드는 글(collector/app/fetch/state.py GAVE_UP — 시험이 그 파일과 대조합니다). */
    static final String GIVE_UP_MARK = "포기";

    /** 뉴스·공시·Finviz를 함께 받는 태스크 — 막혀 포기하는 것은 그 가운데 Finviz뿐입니다(QA-1162). */
    static final String WATCH_TASK = "search_watch";

    private SourceIncidents() {
    }

    /** 차단 사건에 함께 보이는 거부 이력의 창 — 이 기간에 그 출처가 거부로 끝난 실행 수를 셉니다(지금 사건 포함). */
    public static final Duration REJECTION_WINDOW = Duration.ofDays(30);
    /** 그 창의 거부가 이만큼이면 '되풀이되는 차단'으로 보고 알림의 할 일을 원인 확인으로 바꿉니다. */
    public static final int REPEAT_REJECTIONS = 3;

    /** 자료 날짜가 멈춘 사건의 종류. */
    static final String AGED = "aged";
    /** 자료 날짜 사건의 사유에 이름을 적는 저장본 수. */
    static final int AGED_NAMES = 3;
    /** 자료 날짜 사건의 사유 끝 글 — 옛 날짜를 받은 것이 아니라 저장 자체가 없었음(알림의 상황 글이 이것으로 갈립니다). */
    static final String NOT_SAVED_MARK = "새로 저장되지 않음";

    /** 한 번도 받지 못한 출처의 회차 — 처음 성공하면 그 시각으로 바뀝니다. */
    static final String EPISODE_NEVER = "never";

    /**
     * 끊긴 출처 하나. {@code key}는 '태스크|종류'(알림 기록의 키).
     *
     * <p>{@code episode}는 사건의 회차입니다(QA-408) — 그 출처의 마지막 성공 시각(없으면 {@value #EPISODE_NEVER}). 끊긴 동안에는 그대로이고
     * 회복했다가 다시 끊기면 바뀝니다. 화면의 안내 띠가 '닫은 사건'을 {@code key@episode}로 기억해, 같은 출처·같은 종류라도 새로 끊긴 사건은
     * 다시 보이게 합니다. 사건 시작 시각({@code since})은 실행마다 바뀌는 종류가 있어 쓰지 않습니다. 텔레그램 기록의 키는 {@code key} 그대로입니다.
     */
    public record Incident(String key, String task, String label, String kind, String kindLabel, String reason, Instant since,
                           String episode) {
    }

    public static String kindLabel(String kind) {
        return switch (kind) {
            case "blocked" -> "차단됨 — 그 출처만 잠시 멈춤";
            case "format" -> "형식 바뀜";
            case "failed" -> "받지 못함";
            case "stale" -> "오래 못 받음";
            case AGED -> "자료 날짜가 멈춤";
            default -> kind;
        };
    }

    /** 운영자가 풀 때까지 멈춘 차단인가 — 물러남·사람 확인과 달리 기다려도 풀리지 않습니다. */
    static boolean gaveUp(String kind, String reason) {
        return "blocked".equals(kind) && reason != null && reason.contains(GIVE_UP_MARK);
    }

    /** 사건의 종류 글 — 포기는 '잠시 멈춤'이 아니고, 관심 대상 수집이면 멈춘 것은 Finviz뿐이라고 적습니다(화면의 안내에는 사유가 없음).
     *  출처 상태 표의 줄을 바꾸지 않는 칸에 들어가므로 '차단됨 — 그 출처만 잠시 멈춤'보다 길게 쓰지 않습니다. */
    static String kindLabel(String task, String kind, String reason) {
        if (!gaveUp(kind, reason)) {
            return kindLabel(kind);
        }
        return WATCH_TASK.equals(task) ? "Finviz만 포기 — 풀 때까지 멈춤" : "포기 — 운영자가 풀 때까지 멈춤";
    }

    public static List<Incident> build(List<SourceState> states, Instant now) {
        List<Incident> out = new ArrayList<>();
        for (SourceState state : states) {
            String kind = null;
            String reason = state.reason();
            Instant since = state.lastRunAt();
            if ("blocked".equals(state.status())) {
                kind = "blocked";
                if (gaveUp(kind, reason)) {
                    since = staleBase(state);       // 포기한 채로도 실행마다 다시 적혀, 마지막 실행은 끊긴 시각이 아닙니다
                }
            } else if ("format".equals(state.status()) && state.streak() >= FORMAT_STREAK) {
                kind = "format";
            } else if ("failed".equals(state.status()) && state.streak() >= FAILED_STREAK) {
                kind = "failed";
            } else if (overdue(state, now)) {
                kind = "stale";
                since = staleBase(state);
                reason = state.lastOkAt() == null
                        ? "아직 한 번도 받지 못함"
                        : "마지막 성공 뒤 " + Duration.between(since, now).toHours() + "시간 — 간격 상한의 세 배를 넘음";
            }
            if (kind != null) {
                out.add(new Incident(state.task() + "|" + kind, state.task(), InfoSources.label(state.task()), kind,
                        kindLabel(state.task(), kind, reason), reason, since,
                        state.lastOkAt() == null ? EPISODE_NEVER : state.lastOkAt().toString()));
            }
        }
        return out;
    }

    /**
     * 텔레그램을 미룰 첫 거부인가 — 물러난 뒤 다음 수집에서 스스로 풀리는 일이 대부분이라, 두 번 잇달아 거부될 때 알립니다(ADR 0035 덧붙임 2026-12-27).
     *
     * <p>사유에 {@value #FIRST_REJECTION_MARK} 표지가 있을 때만입니다. 사람 확인·KRX 로그인 거절·포기·두 번째 거부에는 표지가 없고(피드는 통과하고 글
     * 페이지만 막히는 출처도 두 번째 실행에는 '이어진 거부'로 바뀜), 표지를 모르는 사유도 미루지 않습니다. 첫 거부라도 이미 '오래 못 받음' 기준을 넘겼으면 미루지 않습니다 — 다음 수집이 돌지 않아도 이 기한에는 알립니다.
     */
    static boolean firstRejection(SourceState state, Instant now) {
        return "blocked".equals(state.status()) && state.reason() != null && state.reason().contains(FIRST_REJECTION_MARK)
                && !overdue(state, now);
    }

    /** 마지막 성공(없으면 처음 기록)이 그 출처의 기한보다 오래됐는가. 기준 시각을 모르면 아닙니다. */
    private static boolean overdue(SourceState state, Instant now) {
        Instant base = staleBase(state);
        return base != null && Duration.between(base, now).toMinutes() > state.staleAfterMinutes();
    }

    private static Instant staleBase(SourceState state) {
        return state.lastOkAt() != null ? state.lastOkAt() : state.createdAt();
    }

    /**
     * 자료 날짜가 멈춘 태스크의 사건 하나 — 사유에 저장본 이름을 {@value #AGED_NAMES}개까지 적고, 회차는 그 가운데 가장 이른 자료 날짜입니다.
     * 언제부터 멈췄는지는 저장본에 남지 않아 시작 시각은 null입니다.
     *
     * @param aged 멈춘 저장본(하나 이상)
     */
    static Incident aged(String task, List<ContentAgeService.Age> aged, Instant now) {
        String names = aged.stream().limit(AGED_NAMES)
                .map(age -> age.dataset() + " " + age.contentDate() + "(기다리는 날짜 " + age.expected() + ")")
                .collect(Collectors.joining(", "));
        String rest = aged.size() > AGED_NAMES ? " 외 " + (aged.size() - AGED_NAMES) : "";
        boolean notSaved = aged.stream().allMatch(age ->
                Duration.between(age.collectedAt(), now).toSeconds() > Datasets.MAX_AGE_DAILY);
        String reason = names + rest + (notSaved ? " — " + Datasets.MAX_AGE_DAILY / 3600 + "시간 넘게 " + NOT_SAVED_MARK : "");
        String episode = aged.stream().map(ContentAgeService.Age::contentDate).min(LocalDate::compareTo).orElseThrow().toString();
        return new Incident(task + "|" + AGED, task, InfoSources.label(task), AGED, kindLabel(AGED), reason, null, episode);
    }

    /** 끊긴 출처 목록 뒤에 자료 날짜 사건을 붙입니다 — 이미 다른 사건이 있는 태스크는 그 사건만 둡니다. */
    static List<Incident> withAged(List<Incident> incidents, List<Incident> aged) {
        Set<String> broken = incidents.stream().map(Incident::task).collect(Collectors.toSet());
        List<Incident> out = new ArrayList<>(incidents);
        aged.stream().filter(incident -> !broken.contains(incident.task())).forEach(out::add);
        return out;
    }
}
