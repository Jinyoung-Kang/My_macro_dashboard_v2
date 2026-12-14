package com.macrodash.feature.paper;

import com.macrodash.Kst;
import com.macrodash.analytics.CalendarUnavailableException;
import com.macrodash.analytics.TradingCalendar;
import com.macrodash.store.PaperStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 프레임 제안 승인의 '첫 효과' 안내(2026-12-14) — 승인 확인 화면이 보이는 읽기 전용 자료입니다.
 *
 * <p>승인하면 바로 새 프레임 판이 되고, 그 뒤의 모든 Claude 호출(정기·수동 결정, 장중 판단, 주간 복기, 마감 브리핑)이 호출 시점에 지금 판을 읽습니다
 * ({@link FrameworkService#current}). 그래서 승인의 첫 효과가 다른 조건 변경(설정 저장 등)의 첫 효과와 같은 결정에 겹칠 수 있습니다 — 12-14에 제안
 * #18 승인(v22)의 미국 첫 효과가 같은 날 켠 설정의 첫 효과와 한 세션에 겹쳤는데, 승인 화면은 '언제부터 결정에 들어가는지'와 최근 조건 변경을 보여 주지
 * 않았습니다('실험 조건을 한 날 한 번' — ADR 0018).
 *
 * <p><b>안내일 뿐입니다</b> — 승인·저장을 막지 않고, 어떤 호출의 프롬프트·패킷·응답 스키마도 읽거나 바꾸지 않습니다. 시각은 결정 작업이 쓰는 것과 같은
 * 계산입니다(그 시장 실행의 {@link MarketRun#decisionInstant}·{@link MarketRun#deadlineInstant} — 개장 전 결정 판(ADR 0039) 포함, 달력은 그 조회에서
 * 조용히 읽음). 달력이 닿지 않거나(공휴일 목록 없는 해) 쉬는 시장은 시각을 짐작하지 않고 null로 둡니다.
 *
 * <p>한계: 이 승인보다 뒤에 올 변경은 보이지 않습니다(그날 켜기로 한 설정은 아직 이력에 없음) — 그 겹침은 '다음 정기 결정' 시각을 보고 사람이 판단합니다.
 * 계좌가 꺼졌거나 멈춰 그 결정에서 Claude를 부르지 않는 경우도 가리지 않습니다(정기 결정의 시각만 적음). 정기 기한 뒤에도 나갈 수 있는 호출(수동 결정,
 * 개장 전 결정 판을 끈 때 개장 전 컷오프까지 열려 있는 미국 계좌2의 결정 창)은 시각으로 적지 않고 '그 뒤의 모든 호출'이라는 문장으로만 알립니다.
 */
@Service
class FrameApprovalHint {

    /** 최근 설정 변경을 보이는 기간(일). */
    static final int SETTINGS_DAYS = 7;
    /** 설정 이력에서 훑는 판 수(최근 순) — 이 안에서 기간에 든 것만 보입니다. 기간 안의 변경이 이보다 많으면 {@code truncated}. */
    static final int SETTINGS_SCAN = 30;

    private final PaperStore store;
    private final PaperMarkets markets;
    private final PaperConfig config;
    private final Clock clock;

    @Autowired
    FrameApprovalHint(PaperStore store, PaperMarkets markets, PaperConfig config) {
        this(store, markets, config, Clock.systemUTC());
    }

    /** 테스트용 — 시계를 움직입니다. */
    FrameApprovalHint(PaperStore store, PaperMarkets markets, PaperConfig config, Clock clock) {
        this.store = store;
        this.markets = markets;
        this.config = config;
        this.clock = clock;
    }

    /**
     * 지금 승인하면 언제부터 결정에 들어가는가.
     *
     * <ul>
     *   <li>{@code markets}: 정기 작업이 도는 시장마다(미국 → 한국) {@link #marketView}</li>
     *   <li>{@code settingsChanges}: 최근 {@value #SETTINGS_DAYS}일 안의 설정 변경(최근 순 — 판·바뀐 키·시각, 본문은 싣지 않음). 처음 값(바뀐 키가 없는
     *       버전 1)은 변경이 아니라 뺍니다</li>
     * </ul>
     *
     * @return {@code {asOfKst, markets:[…], settingsChanges:{days, rows:[{version, changedKeys, createdAtKst}], truncated}}}
     */
    Map<String, Object> view() {
        Instant now = clock.instant();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("asOfKst", Kst.stamp(now));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PaperMarket market : markets.all()) {
            rows.add(marketView(market, now));
        }
        out.put("markets", rows);
        out.put("settingsChanges", settingsChanges(now));
        return out;
    }

    /**
     * 시장 하나 — {@code {market, dormantReason, sessionOpen, openWindow, nextDecision}}.
     *
     * <ul>
     *   <li>{@code nextDecision:{tradingDate, atKst}}: 지금보다 뒤의 첫 정기 결정 순간과 그 기준 거래일. 마감이 끝난 최근 세션 d의 결정 순간이 아직
     *       오지 않았으면 d, 지났으면 d 다음 거래일의 것입니다</li>
     *   <li>{@code openWindow:{tradingDate, sinceKst, deadlineKst}}: 지금이 d의 결정 창 안(결정 순간 ≤ 지금 &lt; 기한)일 때만 — 그 결정이 아직 나가지
     *       않았다면 그 결정이 새 판을 읽습니다(나갔는지는 가리지 않음). 창 밖이면 null</li>
     *   <li>{@code sessionOpen}: 지금이 그 시장 정규장 중인가 — 참이면 남은 장중 판단이 정기 결정보다 먼저 새 판을 읽을 수 있습니다</li>
     *   <li>쉬는 시장({@code dormantReason})·달력 없음은 셋 다 null(시각을 짐작하지 않음)</li>
     * </ul>
     */
    private Map<String, Object> marketView(PaperMarket market, Instant now) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("market", market.code());
        row.put("dormantReason", null);
        row.put("sessionOpen", null);
        row.put("openWindow", null);
        row.put("nextDecision", null);
        try {
            PaperMarkets.Scope scope = markets.scope(market, config);
            row.put("dormantReason", scope.dormantReason());
            if (scope.dormantReason() != null) {
                return row;
            }
            MarketRun run = scope.run();
            run.requireCalendarWindow(now);     // 결정 작업과 같은 앞 창 — 달력이 닿지 않으면 그 작업도 결정하지 않습니다
            TradingCalendar calendar = run.calendar();
            LocalDate session = calendar.lastCompletedSession(now);
            PaperDecisionJob.Times times = PaperDecisionJob.times(run, run.settingsBody());
            Instant at = run.decisionInstant(session, times.decision());
            Map<String, Object> window = null;
            if (!now.isBefore(at)) {
                Instant deadline = run.deadlineInstant(session, times.decision(), times.deadline());
                if (now.isBefore(deadline)) {
                    window = new LinkedHashMap<>();
                    window.put("tradingDate", session.toString());
                    window.put("sinceKst", Kst.stamp(at));
                    window.put("deadlineKst", Kst.stamp(deadline));
                }
                session = calendar.nextTradingDay(session);
                at = run.decisionInstant(session, times.decision());
            }
            Map<String, Object> next = new LinkedHashMap<>();
            next.put("tradingDate", session.toString());
            next.put("atKst", Kst.stamp(at));
            boolean regular = PaperQueryService.inRegularSession(now, calendar);
            row.put("sessionOpen", regular);
            row.put("openWindow", window);
            row.put("nextDecision", next);
        } catch (CalendarUnavailableException e) {
            // 공휴일 목록이 닿지 않는 해 — 값은 위의 null 그대로(쉬는 사유는 읽었으면 남음).
        }
        return row;
    }

    private Map<String, Object> settingsChanges(Instant now) {
        Instant since = now.minus(Duration.ofDays(SETTINGS_DAYS));
        List<PaperStore.SettingsHistoryRow> scanned = store.settingsHistory(SETTINGS_SCAN);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (PaperStore.SettingsHistoryRow h : scanned) {
            if (h.createdAt() == null || h.createdAt().isBefore(since) || h.changedKeys().isEmpty()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("version", h.version());
            row.put("changedKeys", h.changedKeys());
            row.put("createdAtKst", Kst.stamp(h.createdAt()));
            rows.add(row);
        }
        // 훑은 가장 오래된 판까지 기간 안이면 그보다 앞의 변경이 더 있을 수 있습니다.
        PaperStore.SettingsHistoryRow oldest = scanned.isEmpty() ? null : scanned.get(scanned.size() - 1);
        boolean truncated = scanned.size() >= SETTINGS_SCAN && oldest.createdAt() != null && !oldest.createdAt().isBefore(since);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", SETTINGS_DAYS);
        out.put("rows", rows);
        out.put("truncated", truncated);
        return out;
    }
}
