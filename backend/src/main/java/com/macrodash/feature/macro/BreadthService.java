package com.macrodash.feature.macro;

import com.macrodash.read.StoreReader;
import com.macrodash.store.Datasets;
import com.macrodash.store.Snapshot;
import com.macrodash.store.StoreRepository;
import com.macrodash.support.Json;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * 시장 폭 — S&amp;P 500 종목 가운데 20·50·200일선 위에 있는 비율(운영자 화면 전용, ADR 0061). 모의 매매 패킷·AI 입력은 읽지 않습니다.
 *
 * <p>저장본({@link Datasets#SNAP_US_BREADTH})과 세션별 기록({@link Datasets#TS_US_BREADTH})을 <b>읽기만</b> 합니다. 수집을 요청하지 않는 읽기
 * ({@link StoreReader#readStored})만 쓰는 까닭은 {@link EconCalendarService}와 같습니다 — 세션마다 많아야 세 번이라는 요청 수를 화면이 늘리지 않게.
 */
@Service
public class BreadthService {

    /** 응답 {@code history}의 칸 — 누적의 시리즈 이름과 같습니다. */
    private static final List<String> HISTORY_SERIES = List.of("pct20", "pct50", "pct200");

    private final StoreReader store;
    private final StoreRepository repository;

    public BreadthService(StoreReader store, StoreRepository repository) {
        this.store = store;
        this.repository = repository;
    }

    /** @return docs/API.md의 {@code GET /api/sector/breadth} 줄 — 저장본의 값은 수집기가 저장한 그대로(종목이 모자란 창은 null) */
    public Map<String, Object> breadth() {
        Optional<Snapshot> snapshot = store.readStored(Datasets.SNAP_US_BREADTH);
        JsonNode payload = snapshot.map(Snapshot::payload).orElse(null);
        JsonNode windows = Json.child(payload, "windows");
        Map<String, Object> out = new LinkedHashMap<>();
        if (windows == null || !windows.isObject()) {
            out.put("available", false);
            out.put("reason", "아직 자료가 없습니다.");
            return out;
        }
        out.put("available", true);
        out.put("reason", null);
        out.put("collectedAtKst", snapshot.get().collectedAtKst());
        out.put("source", Json.asText(payload, "source"));
        out.put("session", Json.asText(payload, "session"));
        out.put("total", payload.get("total"));
        out.put("minValid", payload.get("minValid"));
        out.put("windows", windows);
        out.put("history", history());
        return out;
    }

    /** 날짜(오름차순)마다 세 창의 비율 — 종목이 모자라 쓰지 않은 창은 null. */
    private List<Map<String, Object>> history() {
        Map<LocalDate, Map<String, Object>> days = new TreeMap<>();
        for (String series : HISTORY_SERIES) {
            for (StoreRepository.TimeseriesPoint point : repository.readTimeseries(Datasets.TS_US_BREADTH, series, null)) {
                days.computeIfAbsent(point.date(), BreadthService::emptyDay).put(series, point.value());
            }
        }
        return new ArrayList<>(days.values());
    }

    private static Map<String, Object> emptyDay(LocalDate date) {
        Map<String, Object> day = new LinkedHashMap<>();
        day.put("date", date.toString());
        HISTORY_SERIES.forEach(series -> day.put(series, null));
        return day;
    }
}
