package com.macrodash.feature.paper;

import com.macrodash.store.FrameGraphStore;
import com.macrodash.store.SchemaCheck;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static org.mockito.Mockito.mock;

/** 메모리 안의 프레임 그래프 저장소 — 서비스 시험용. {@code ready}를 꺼서 V48 전의 DB를 흉내 낼 수 있습니다. */
class FakeFrameGraphStore extends FrameGraphStore {

    boolean ready = true;
    final TreeMap<Integer, Rev> revs = new TreeMap<>();
    final Map<Long, List<Ref>> refs = new LinkedHashMap<>();
    final Map<Long, Object[]> frames = new LinkedHashMap<>();

    FakeFrameGraphStore() {
        super(new JdbcTemplate(mock(DataSource.class)), mock(SchemaCheck.class), new ObjectMapper());
    }

    @Override
    public boolean ready() {
        return ready;
    }

    @Override
    public Optional<Rev> current() {
        currentReads++;
        if (failReads) {
            throw new IllegalStateException("그래프 판을 읽지 못함(시험)");
        }
        return ready && !revs.isEmpty() ? Optional.of(revs.lastEntry().getValue()) : Optional.empty();
    }

    @Override
    public List<Map<String, Object>> revSummaries(int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Rev rev : revs.descendingMap().values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("rev", rev.rev());
            row.put("baseVersion", rev.baseVersion());
            row.put("mapTokensEst", rev.mapTokensEst());
            row.put("changelog", rev.changelog());
            row.put("sourceProposalId", rev.sourceProposalId());
            row.put("createdAt", rev.createdAt());
            out.add(row);
        }
        return out.subList(0, Math.min(limit, out.size()));
    }

    @Override
    public boolean insertIfAbsent(Rev rev) {
        if (revs.containsKey(rev.rev())) {
            return false;
        }
        revs.put(rev.rev(), new Rev(rev.rev(), rev.baseVersion(), rev.body().deepCopy(), rev.bodyHash(), rev.mapRendered(),
                rev.mapTokensEst(), rev.changelog(), rev.sourceProposalId(), Instant.parse("2026-12-05T00:00:00Z")));
        return true;
    }

    /** 켜면 인용 기록이 실패한 것처럼(저장점까지 되돌리고 false) — 결정이 남는지 보는 시험용. */
    boolean failCitations;

    @Override
    public boolean recordCitations(long decisionId, String role, List<Ref> given, JsonNode activation) {
        if (!ready || failCitations) {
            return false;
        }
        replaceRefs(decisionId, role, given);
        setDecisionFrame(decisionId, current().map(Rev::rev).orElse(null), activation);
        return true;
    }

    @Override
    public boolean recordFrame(long decisionId, Integer graphRev, Map<String, List<Ref>> byRole, JsonNode activation) {
        if (!ready || failCitations) {
            return false;
        }
        byRole.forEach((role, given) -> replaceRefs(decisionId, role, given));
        setDecisionFrame(decisionId, graphRev, activation);
        return true;
    }

    @Override
    public Optional<Rev> rev(int rev) {
        return ready ? Optional.ofNullable(revs.get(rev)) : Optional.empty();
    }

    /** 켜면 판 읽기가 예외를 던집니다 — 펼치기 계산이 결정을 깨지 않는지, 꺼진 호출이 저장소를 부르지 않는지 보는 시험용. */
    boolean failReads;
    int currentReads;

    @Override
    public void replaceRefs(long decisionId, String role, List<Ref> given) {
        List<Ref> kept = new ArrayList<>(refs.getOrDefault(decisionId, List.of()));
        kept.removeIf(ref -> ref.role().equals(role));
        for (Ref ref : given) {
            Ref one = new Ref(ref.nodeId(), role, ref.ticker() == null ? "" : ref.ticker());
            if (!kept.contains(one)) {
                kept.add(one);
            }
        }
        refs.put(decisionId, kept);
    }

    @Override
    public void setDecisionFrame(long decisionId, Integer graphRev, JsonNode activation) {
        frames.put(decisionId, new Object[]{graphRev, activation});
    }

    @Override
    public List<Ref> refs(long decisionId) {
        return refs.getOrDefault(decisionId, List.of());
    }

    @Override
    public Optional<JsonNode> decisionActivation(long decisionId) {
        Object[] row = frames.get(decisionId);
        return row == null || row[1] == null ? Optional.empty() : Optional.of((JsonNode) row[1]);
    }

    /** 시험이 채우는 펼치기 기록 — 결정 표가 없는 가짜라 {@link #frames}·{@link #refs}에서 모으지 않고 그대로 돌려줍니다. */
    final List<FrameRecord> records = new ArrayList<>();

    @Override
    public List<FrameRecord> frameRecords(int limit) {
        return ready ? records.subList(0, Math.min(limit, records.size())) : List.of();
    }

    @Override
    public Map<String, Usage> usage() {
        Map<String, Usage> out = new TreeMap<>();
        Map<String, java.util.Set<Long>> cited = new TreeMap<>();
        refs.forEach((decision, list) -> list.stream().filter(ref -> "CITED".equals(ref.role()))
                .forEach(ref -> cited.computeIfAbsent(ref.nodeId(), k -> new java.util.HashSet<>()).add(decision)));
        cited.forEach((node, decisions) -> out.put(node, new Usage(node, 0, decisions.size(), null)));
        return out;
    }
}
