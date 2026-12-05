package com.macrodash.feature.paper;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import java.util.Map;

/**
 * 투자 OS 프레임·메모(운영자 전용, 명세 F1~F7·D14·D15) — 프레임 판 보기·수동 편집·제안→승인, 시황·방법론 메모. 장부는
 * {@link PaperController}, 결정은 {@link PaperDecisionController}, 설정은 {@link PaperSettingsController}입니다.
 *
 * <pre>
 *  GET    /api/paper/framework                          지금 판(렌더링·토큰 어림·예산 초과)과 판 목록
 *  GET    /api/paper/framework/versions/{version}       판 하나(지금 판과 같은 모양)
 *  POST   /api/paper/framework                          {"body", "changelog", "baseVersion"} 수동 편집 → 새 판
 *  GET    /api/paper/framework/proposals                제안 목록(최근 순)
 *  POST   /api/paper/framework/proposals                {"noteId"?, "text"?} Claude에 갱신안 요청(자동 반영 없음)
 *  POST   /api/paper/framework/proposals/{id}/approve   제안 승인 → 새 판
 *  POST   /api/paper/framework/proposals/{id}/reject    제안 거절
 *  GET    /api/paper/notes?includeExpired=false&market=US   메모 목록(시장 US·KR, 없으면 US)
 *  POST   /api/paper/notes                              {"kind", "asOfDate"?, "expiresOn"?, "title", "body", "market"?} 메모 쓰기(시장 US·KR, 없으면 US)
 *  DELETE /api/paper/notes/{id}                         메모 보관(지우지 않음)
 * </pre>
 *
 * <p>제안 요청은 Claude를 한 번 부릅니다(설정 {@code model}·{@code effort}, 하루 호출 상한 {@code apiDailyCallCap}을 Claude 책 결정과
 * 함께 셈). 테이블이 없으면 500이 아니라 {@code available:false}(+ POST·DELETE는 {@code ok:false})입니다. 형식이 틀린 요청은 400이고
 * 아무것도 바꾸지 않습니다.
 */
@RestController
@RequestMapping("/api/paper")
public class PaperFrameworkController {

    private final FrameworkService framework;
    private final NoteService notes;
    private final PaperMarkets markets;
    private final PaperConfig config;
    private final FrameGraphService graph;

    public PaperFrameworkController(FrameworkService framework, NoteService notes, PaperMarkets markets,
                                    PaperConfig config, FrameGraphService graph) {
        this.graph = graph;
        this.framework = framework;
        this.notes = notes;
        this.markets = markets;
        this.config = config;
    }

    /**
     * 본문은 프레임 JSON 그대로({@code body}) — 키·형·길이는 서비스가 검사합니다. {@code baseVersion}은 편집을 시작한 판(지금 판과 다르면
     * 400 — 그사이 생긴 판의 변경을 지우지 않게).
     */
    public record SaveRequest(JsonNode body, String changelog, Integer baseVersion) {
    }

    public record ProposalRequest(Long noteId, String text) {
    }

    /** {@code market}(2단계 명세 §4-16, F1)이 없거나 US면 미국 메모, KR이면 한국 메모({@link #createNote}). */
    public record NoteRequest(String kind, String asOfDate, String expiresOn, String title, String body, String market) {
    }

    @GetMapping("/framework")
    public Map<String, Object> framework() {
        return framework.view();
    }

    @GetMapping("/framework/versions/{version}")
    public Map<String, Object> version(@PathVariable int version) {
        return framework.versionView(version);
    }

    @PostMapping("/framework")
    public Map<String, Object> save(@RequestBody(required = false) SaveRequest request) {
        if (request == null) {
            return framework.saveBody(null, null, null);
        }
        return framework.saveBody(request.body(), request.changelog(), request.baseVersion());
    }

    /**
     * 그래프 문서 그대로({@code body}) — 형식·교차 규칙은 서비스가 검사합니다. {@code baseRev}는 편집을 시작한 그래프 판, {@code boundaryAck}는
     * 펼치기를 ON으로 켠 계좌가 있을 때만 필요한 확인 값입니다(ADR 0057).
     */
    public record GraphSaveRequest(JsonNode body, String changelog, Integer baseRev, Boolean boundaryAck) {
    }

    @GetMapping("/framework/graph")
    public Map<String, Object> graph() {
        return graph.view();
    }

    @PostMapping("/framework/graph")
    public Map<String, Object> saveGraph(@RequestBody(required = false) GraphSaveRequest request) {
        if (request == null) {
            return graph.save(null, null, null, null);
        }
        return graph.save(request.body(), request.changelog(), request.baseRev(), request.boundaryAck());
    }

    @GetMapping("/framework/proposals")
    public Map<String, Object> proposals() {
        return framework.proposalsView();
    }

    @PostMapping("/framework/proposals")
    public Map<String, Object> propose(@RequestBody(required = false) ProposalRequest request) {
        return framework.propose(request == null ? null : request.noteId(), request == null ? null : request.text());
    }

    @PostMapping("/framework/proposals/{id}/approve")
    public Map<String, Object> approve(@PathVariable long id) {
        return framework.approve(id);
    }

    @PostMapping("/framework/proposals/{id}/reject")
    public Map<String, Object> reject(@PathVariable long id) {
        return framework.reject(id);
    }

    /**
     * {@code market}(2단계 명세 §4-16, F1)이 없거나 US면 미국 목록 그대로, KR이면 그 조회의 시장 문맥({@link PaperMarkets#scope} — 쉬는 사유·그
     * 실행의 한국 달력)으로 그 시장 메모를, 그 밖 값은 400입니다.
     */
    @GetMapping("/notes")
    public Map<String, Object> notes(@RequestParam(defaultValue = "false") boolean includeExpired,
                                     @RequestParam(required = false) String market) {
        PaperMarket requested = markets.requested(market);
        return requested == UsPaperMarket.INSTANCE ? notes.list(includeExpired)
                : notes.list(markets.scope(requested, config), includeExpired);
    }

    /**
     * 본문 {@code market}(2단계 명세 §4-16, F1)이 없거나 US면 미국 메모 그대로, KR이면 그 조회의 시장 문맥({@link PaperMarkets#scope} — 그 실행의 한국
     * 달력으로 기준일·만료일, 응답 머리에 {@code market}·{@code dormantReason})으로 한국 메모를, 그 밖 값은 쓰기 전에 400입니다.
     */
    @PostMapping("/notes")
    public Map<String, Object> createNote(@RequestBody(required = false) NoteRequest request) {
        if (request == null) {
            return notes.create(null, null, null, null, null);
        }
        PaperMarket requested = markets.requested(request.market());
        if (requested != UsPaperMarket.INSTANCE) {
            return notes.create(markets.scope(requested, config), request.kind(), request.asOfDate(), request.expiresOn(),
                    request.title(), request.body());
        }
        return notes.create(request.kind(), request.asOfDate(), request.expiresOn(), request.title(), request.body());
    }

    @DeleteMapping("/notes/{id}")
    public Map<String, Object> archiveNote(@PathVariable long id) {
        return notes.archive(id);
    }
}
