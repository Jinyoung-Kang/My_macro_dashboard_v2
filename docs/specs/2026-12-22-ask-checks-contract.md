# 숫자 대조와 병렬 기능 여덟 갈래 — 구현 계약서

- 작성: 2026-12-22 · 상태: **승인(2026-12-22, 네 단계 전부와 배포)** · 기준 커밋: main `06ade943c`
- 무엇을 왜 하는지는 [계획서](2026-12-22-ask-checks-plan.md)에 있다. 이 문서는 갈래들이 서로 기다리지 않도록 이름·모양·파일 주인을 고정한다.
- 여기 적힌 것을 바꾸려면 통합 담당이 이 문서를 먼저 고치고 갈래에 알린다.
- 줄 번호는 기준 커밋의 것이다. 구현할 때 심볼로 다시 찾는다. JSON 예시의 값은 모양을 보이려는 것이지 자료가 아니다.

## 1. 고정한 이름

### 1-1. 번호

| 묶음 | 가지 | ADR(파일을 만드는 갈래) | 결함 번호 |
|---|---|---|---|
| 1단계 숫자 대조 | `claude/figure-check-2026-12` | 0058 | QA-1059~1063 |
| 계약·통합 | `claude/parallel-base-2026-12` | — | QA-1064~1068 |
| 문답 서비스 | `claude/ask-service-2026-12` | 0059 문답(화면·텔레그램 포함) | QA-1069~1073 |
| 문답 화면 | `claude/ask-web-2026-12` | 0059에 넣을 글만 | QA-1074~1078 |
| 텔레그램 문답 | `claude/ask-telegram-2026-12` | 0059에 넣을 글만 | QA-1079~1083 |
| 계좌 카드 | `claude/ask-account-cards-2026-12` | 0060 문답의 계좌 카드 | QA-1084~1088 |
| 자료 날짜 점검 | `claude/content-age-2026-12` | 0061 자료 날짜·새 시장 자료 | QA-1089~1093 |
| 시장 폭 | `claude/breadth-2026-12` | 0061에 넣을 글만 | QA-1094~1098 |
| 금리 경로 | `claude/rate-path-2026-12` | 0061에 넣을 글만 | QA-1099~1103 |
| 통계 표시 | `claude/stat-notes-2026-12` | 0062 | QA-1104~1108 |

- '넣을 글만'인 갈래는 커밋 설명에 글을 적고, 통합 담당이 마지막 문서 커밋에서 옮긴다.
- 스키마는 `V50__source_alerts_aged.sql` 하나다. 문답·알림 채점 표는 만들지 않는다.
- 안 쓴 번호는 비워 둔다. 다음 결함 번호는 QA-1109다. 시작할 때와 통합 직전에 `origin/main`의 [진행 기록](../improve/PROGRESS.md) '다음 번호'를 다시 보고, 다른 세션이 썼으면 통합 담당이 한꺼번에 민다.

### 1-2. 경로

| 경로 | 접근 | 컨트롤러 | 주인 |
|---|---|---|---|
| `GET /api/ask/status` | 운영자 | `feature.ask.AskController` | 문답 서비스 |
| `POST /api/ask` | 운영자 | `feature.ask.AskController` | 문답 서비스 |
| `GET /api/ask/account?topic=` | 운영자 | `feature.ask.AskAccountController` | 계좌 카드 |
| `GET /api/sector/breadth` | 운영자 | `feature.macro.BreadthController` | 시장 폭 |
| `GET /api/macro/rate-path` | 운영자 | `feature.macro.RatePathController` | 금리 경로 |

- `MacroController`에는 더하지 않는다. 생성자 인자가 이미 상한 다섯 개다(`RouteInventoryTest.controllersStaySmall`). 새 컨트롤러의 생성자는 `public`이어야 그 시험이 읽는다.
- 새 GET은 자료나 설정이 없어도 200과 `available:false`·`reason`으로 답한다. 4xx·5xx면 연기 시험이 화면 전체를 실패로 본다. `/api/ask/account`만 `available` 대신 `state`로 답한다(§3-4).
- `scripts/qa/routes.json`의 `POST /api/ask`는 `mutating: true`·`fuzz: false`다(유료 호출).
- 화면의 주소는 문자열 경로로만 더한다. `endpoints.test.ts`의 함수형 개수 86을 건드리지 않는다. 주제는 부르는 쪽이 쿼리로 붙인다.
- 회원 403·운영자 200의 통합 시험(DB)은 경로 주인이 쓰고 통합 담당이 돌린다.

### 1-3. 환경변수

| 이름 | 기본 | `docker-compose.yml` | `compose.vultr.yml` |
|---|---|---|---|
| `ASK_ENABLED` | false | `"${ASK_ENABLED:-false}"` | 기반을 물려받음 |
| `ASK_MODEL` | `claude-sonnet-5-6` | `"${ASK_MODEL:-claude-sonnet-5-6}"` | 기반을 물려받음 |
| `ASK_DAILY_LIMIT` | 40 | `"${ASK_DAILY_LIMIT:-40}"` | 기반을 물려받음 |
| `TELEGRAM_ASK_ENABLED` | false | `"false"` | `"${TELEGRAM_ASK_ENABLED:-false}"` |
| `TELEGRAM_ASK_BOT_TOKEN` | 빈 값 | 줄 없음 | `"${TELEGRAM_ASK_BOT_TOKEN:-}"` |
| `ASK_ACCOUNT_CARDS_ENABLED` | false | `"false"` | `"${ASK_ACCOUNT_CARDS_ENABLED:-false}"` |

- QA(`scripts/qa/docker-compose.qa.yml`)에는 `ASK_ENABLED: "false"` 한 줄만 더한다. 나머지는 기반을 물려받는다.
- 컨테이너는 compose 파일에 줄이 있는 이름만 받는다. 토큰 줄을 빠뜨리면 서버 `.env`에 적어도 봇이 뜨지 않는다.
- `ASK_MODEL`은 `claude-sonnet-5-6`·`claude-haiku-5-5`만 받고 다른 값이면 기동을 멈춘다. 빈 값은 기본값으로 본다.
- 보내는 사람 번호는 따로 두지 않는다. 1:1 대화에서는 대화방 번호와 같다(§3-3).
- 네이티브 실행도 막는다: `Makefile`의 `dev-backend`에 `TELEGRAM_ASK_ENABLED := false`·`ASK_ACCOUNT_CARDS_ENABLED := false`를 더하고 `test_native_dev_run.py`에서 확인한다(`REAL_TRADE_ENABLED`와 같은 방식).
- CI `images` 잡에 단언을 더한다: 셸 값이 `true`여도 로컬은 뒤의 두 스위치가, QA는 세 스위치가 `"false"`이고, Vultr는 기본 `"false"`에 `true`를 넘긴다. 수집기 환경에는 여섯 이름이 없다.
- 여섯 이름을 `.env.vultr.example`의 '서버 전용' 칸에 적고, [DEVELOPMENT §7](../DEVELOPMENT.md) '서버 `.env` 전달'의 두 `grep` 줄에 `ASK_[A-Z0-9_]*`를 더한다. 그 칸에 적어야 시험(`test_vultr_scripts.py`)이 누락을 잡는다. 같은 절의 '텔레그램 봇은 네 개'도 다섯으로 고친다.
- `TOSS_`로 시작하는 이름을 백엔드에 더하면 CI가 막는다.

### 1-4. 저장본·태스크

| 태스크 | 등록 | 저장본 | 누적 |
|---|---|---|---|
| `us_breadth` | `slow` | `market.breadth.spx` | `timeseries` 데이터셋 `spx_breadth`(`pct20`·`pct50`·`pct200`·`valid20`·`valid50`·`valid200`), 지우지 않음 |
| `fed_funds_futures` | `slow`, `yahoo=True` | `market.fed_funds_futures` | 없음(Yahoo에서 과거를 다시 받을 수 있음) |

- slow에 두고 태스크 안에서 때를 가린다. 하루 한 번 태스크 `us_calendar_consensus`와 같은 방식이고, flex에 두면 `test_news_feeds.py`의 시험을 더 고쳐야 한다.
- **때가 아니거나 이미 받은 회차는 `Idle`**(정상으로 기록), 물었는데 받지 못했거나 저장 조건에 어긋나면 `EmptyResult`(실패로 기록, 직전 저장본 유지). 둘을 바꿔 쓰면 하루 20번 넘게 실패로 적힌다.
- `ALL_TASKS`에서 두 줄은 `volatility_history` 바로 뒤에 넣는다. 다른 태스크 쌍의 바로 다음 자리를 고정한 시험이 있다.
- `yahoo=True`를 빠뜨리면 시험은 통과하지만 Yahoo 전용 스레드와 장중 감시의 쉼이 적용되지 않는다. `test_yahoo_budget.py`의 `YAHOO_TASKS`에도 더한다.
- 새 공용 함수 `uscalendar.last_finished_session(now)`(뉴욕 16:15 뒤면 그날, 주말·휴장일이면 앞 거래일)와 시험을 계약 커밋에 넣는다. 두 갈래가 함께 쓴다.
- 상수: `catalog.SNAP_US_BREADTH`·`TS_US_BREADTH`·`SNAP_FED_FUNDS_FUTURES`, `Datasets.java`에 같은 값. `DatasetsParityTest`에 **단언 줄을 직접 더한다**(안 더해도 깨지지 않아 빠지기 쉽다).
- `missing_datasets`에는 넣지 않는다(컨센서스 태스크와 같음). 정기 수집이 꺼진 QA에서 늘 '누락'으로 보이기 때문이다.
- 태스크 수는 69에서 71이 된다. 고칠 곳: `test_task_registry.py`, `InfoSourcesParityTest.java:59`, `CLAUDE.md`, `README.md`, `docs/DATA_SOURCES.md`(세 곳), `docs/SCREENS.md`.

## 2. 1단계 — 숫자 대조

### 2-1. 코드

```java
package com.macrodash.analytics;              // java.*만 쓴다(ArchitectureRulesTest.analyticsIsPure)

public final class FigureCheck {
    public enum Unit { RATE, KRW, USD, OTHER_CURRENCY, QTY, MULT, NONE, UNKNOWN }
    public enum Reason { NOT_FOUND, SIGN }
    /** value는 배율까지 적용한 절댓값. sign은 '+', '-', 빈칸(부호 없이 적힌 글 = 모름, SIGN 판정에 쓰지 않음). 구조화된 양수는 '+'. */
    public record Num(double value, Unit unit, char sign) { }
    public record Source(String id, boolean aiWritten, String text, List<Num> numbers) { }
    public record Line(String text, List<Source> sources) { }                // 줄마다 근거가 다를 때
    public record Missing(String text, Reason reason, Integer line) { }
    public record Result(int total, int checked, int matched, int computed, int notChecked,
                         int missingTotal, List<Missing> missing, int aiWrittenOnly, boolean truncated) { }

    /** 근거가 비었으면(글도 숫자도 없음) null. 글은 있는데 숫자만 없으면 답의 숫자는 NOT_FOUND다. */
    public static Result check(String answer, List<Source> sources);
    public static Result checkLines(List<Line> lines);
}

package com.macrodash.support;                // analytics를 쓸 수 있다(ADR 0001 표)
public final class FigureChecks {
    /** 예외이거나 결과가 null이면 null. 로그에는 자리 이름(site)·예외 클래스 이름·개수만. */
    public static Map<String, Object> view(String site, Supplier<FigureCheck.Result> check);
}
```

### 2-2. 응답 칸 — 어디서나 같은 모양

```json
"figureCheck": {
  "version": 1, "total": 40, "checked": 24, "matched": 21, "computed": 1, "notChecked": 16,
  "missingTotal": 2, "missing": [{"text": "3.85%", "reason": "NOT_FOUND", "line": 0}],
  "aiWrittenOnly": 0, "truncated": false
}
```

- 응답의 최상위 칸 하나다. 줄 단위 칸을 만들지 않는다(`SearchSummaryServiceTest.java:675`가 줄의 모양을 고정함). 줄이 있는 답은 `missing[].line`(0부터)에 적고, 줄이 없으면 `null`이다.
- `total = checked + notChecked`, `checked = matched + computed + missingTotal`. 날짜·번호·이름 속 숫자도 `notChecked`에 넣는다.
- `missing`은 같은 표기를 한 번만, 나온 순서로 최대 10개. 전체 수는 `missingTotal`.

| 값 | 화면 글 |
|---|---|
| 못 찾은 숫자 있음 | '입력 자료에서 찾지 못한 숫자 2개: 3.85%, 1,240. 모델이 계산했거나 스스로 정한 기준일 수도, 잘못 옮긴 값일 수도 있습니다.' 다섯 개까지, 나머지 '외 N개'. `SIGN`이면 숫자 뒤에 '(부호 다름)' |
| 못 찾은 숫자 있음, `missing[].line`이 있음(줄마다 근거가 다른 답) | '줄마다 근거로 든 자료에서 찾지 못한 숫자 1개: 1,240. 근거로 달지 않은 다른 자료의 숫자일 수도, 모델이 계산했거나 …'(뒤는 같음) |
| 모두 찾음 | 옅은 한 줄 '숫자 24개를 입력 자료와 대조 — 모두 찾음(짧은 숫자·날짜 16개는 대조 안 함)'. `aiWrittenOnly`가 0보다 크면 괄호 앞쪽에 'AI가 쓴 값에만 있는 4개 포함' |
| `checked`가 0 | '대조할 숫자가 없습니다' |
| `null` | '숫자 대조를 하지 못했습니다' |
| 칸 자체가 없음(옛 캐시) | 아무것도 보이지 않음 |

### 2-3. 규칙

1. **읽기**: 정규식 묶음이 아니라 왼쪽에서 한 번 훑는 스캐너. 답 20,000자, 근거 200,000자까지 읽고 넘으면 `truncated=true`.
2. **읽는 표기**: 천 단위 쉼표, 소수, `U+2212` 빼기, 범위(앞 숫자가 뒤 단위를 물려받음), `1조 2,000억`, `25bp`, `$1.2B`, `92K`, `9.2만`. `%`·`%p`·`bp`는 % 값으로 맞춘다. `만`을 배율로 읽어 못 찾으면 배율 없이 한 번 더 찾는다('6500만 충족'의 '만'은 조사). 정수에 세는 말이 이어지지 않을 때와 '3.51만 충족' 꼴만이다('9.4만이다'·'950만 배럴'은 배율).
3. **대조하지 않음**: 날짜·시각, 규칙·원칙 번호, 6자리 종목 코드, 이름 속 숫자(`S&P 500`·`KOSPI200`·`13F`), 만기·기간(`10년물`·`52주`), 순위·단계·목록 번호, 100 미만의 개수, 분수, `[n]`.
4. **대상**: 유효숫자 3자리 이상. 원·달러·조·억·만이 붙으면 2자리도. 단 `69만주`처럼 수량(주)이면 2자리는 대조하지 않는다. 소수점이 없으면 끝의 0은 유효숫자로 세지 않는다(1,200은 2자리, 80,400은 3자리). 나머지는 `notChecked`로 센다.
5. **맞음**: 적은 끝자리의 반 단위 안. 끝자리 버림(3자리 이상, 5284.58 → 5,284)과 `1,330원대`(1,330 이상 1,340 미만)도 맞음. 단위 없이 띄어 쓴 '120만 대'의 '대'는 수량이다. **상대 허용오차는 쓰지 않는다.**
6. **단위**: 둘 다 있으면 같아야 하고, 한쪽이 없으면 허용한다. 배율은 추측하지 않고 근거를 만드는 코드가 `Num`으로 선언한다.
7. **부호**: 답에 `+`·`−`를 적었고 맞는 값의 부호를 모두 알며 모두 반대일 때만 `SIGN`. '하락'·'순매도' 같은 낱말로는 판정하지 않는다.
8. **계산값**: 같은 문장과 바로 앞 문장에서 이미 맞은 두 수의 차·합·증감률·비중·배수·100에서 뺀 값만. 근거 전체의 숫자 쌍은 쓰지 않는다(바꿔 넣은 숫자의 61%를 받아 준다).
9. 판 번호·메모 번호·줄 번호 같은 관리용 숫자는 근거에서 뺀다. `aiWritten` 근거에만 맞으면 `aiWrittenOnly`로도 센다.

함정으로 시험에 넣을 것(숫자는 지어낸 것): '123 조건'·'10/31 조기'·'456 초과'·'789 위'(다음 낱말의 첫 글자를 단위로 읽음), '6500만 충족'(6,500이 근거에 있으면 맞음).

### 2-4. 커밋과 자리

| 순서 | 커밋 | 고치는 곳 |
|---|---|---|
| 1 | `feat(analytics)` 대조 클래스와 시험 | `FigureCheck`, `FigureChecks`, `FigureCheckTest` |
| 2 | `feat(ai)` AI 리포트와 화면 부품 | `AiReportService`, `components/patterns/FigureCheckNote.tsx`와 배럴·`index.test.ts`·`accentInData.test.ts`, `lib/figureCheck.ts`, `lib/types/figureCheck.ts`·`lib/types.ts`·`lib/types/ai.ts`, 리포트 화면과 복사 글 |
| 3 | `feat(search)` 검색 요약 | `SearchSummaryService`(결과를 `Made` 안에 담아 캐시와 함께 감), `lib/types/search.ts`, `SummaryPanel.tsx`(배럴이 아니라 파일에서 직접 가져옴) |
| 4 | `feat(detail)` 상세 요약 | `DetailSummaryService`(`cache.put` 전에 넣음), `lib/types/detail.ts`, `DetailParts.tsx` |
| 5 | `feat(paper)` 마감 브리핑 | `Briefing.message` 오버로드(인자 셋짜리는 바이트까지 그대로), `PaperBriefingJob` |
| 6 | `feat(paper)` 결정 상세 | 새 `feature/paper/DecisionFigures`, `PaperQueryService.decision(id)`에서 **읽을 때 계산**, `FrameGraphService`의 프로필 표 두 개를 패키지 전용으로 열기, `lib/types/paper.ts`, `lib/paper.ts`(`ClaudeDecisionSource`·`ClaudeDecisionView`), `DecisionsSection.tsx`, `ClaudeDecisionBody.tsx` |
| 7 | `docs` | ADR 0058, `docs/API.md`, `docs/SCREENS.md`, ADR 0004 부품 한 줄, 진행 기록 |

- **AI 리포트**: `status=true`인 응답에만 붙인다. 한도 초과(`AiReportFlowTest.java:126`)·엔진 없음·엔진 실패에는 붙이지 않는다. 한국어로 번역된 답(`originalResponse`가 있음)은 `null`이다.
- **결정 상세의 답**: `summary`·`exposureRationale`·`noTradeReason`·`exposurePlan`·`orders[].thesis`. 모델이 새 기준을 정하는 칸(무효화 조건·조건·감시 목록·실행 메모)은 뺀다.
- **결정 상세의 근거**: 그 결정의 패킷, 보낸 프레임 글, 그리고 **그 응답의 구조화 숫자**(목표 노출·목표 비중·매도 비율·조건 기준값 — `aiWritten=true`). 마지막 것이 없으면 경보가 6건이 아니라 8건이 된다.
- **프레임 글**: `store.frameworkVersion(판)`과 `store.settingsAt(설정 판)`을 읽어 `FrameworkService.render(프로필, 본문, 판, 설정, decisionCall)`로 다시 만든다. `CHECKPOINT`·장중 판단은 `decisionCall=false`. 지도 모드로 보낸 결정은 전체 프레임과 견준다고 ADR에 적는다.
- **배율 선언**(`DecisionFigures`): `investorFlows`의 `sessionNet`·`net5`·`net20`과 조건 `(kospi|kosdaq)ForeignNet*`의 `level`·`current`는 억 원(×1e8, `KRW`), 단위 칸이 있는 행은 그 배율, `*UsdM`은 ×1e6 `USD`, `*Pct`·백분위·비중은 `RATE`, bp는 ÷100. 선언이 없으면 경보가 6건에서 21건으로 는다.
- 규칙 계좌, 패킷이 없는 행, 응답이 없는 행은 `null`이고, 화면은 `view.hasResponse`일 때만 그린다.
- 결정 행에 아무것도 쓰지 않는다. `BriefingStore.Row`에도 칸을 더하지 않는다. 저장된 브리핑 글(`message`)에는 '찾지 못한 숫자' 줄이 들어가므로, 이 글을 다른 대조의 근거로 쓰지 않는다(§3-2).
- 설정 `claude.figureCheck`는 읽지도 저장하지도 지우지도 않는다. ADR 0058에 [10월 명세 3단계](2026-10-26-v2-program-plan.md)의 세 부분(0.5%, 교정 재호출, 복기 입력)을 대신한다고 적는다.

## 3. 문답의 계약

### 3-1. 서비스와 응답

```java
package com.macrodash.support;
/** body의 값은 사람이 읽는 단위를 붙인 글로 담는다("비중": "4.8%", "외국인 순매수": "-1,234억 원") — 모델이 옮기는 글과 숫자 대조가 읽는 글이 같아진다. */
public record AskSource(String key, String title, Instant asOf, String href, boolean aiWritten, Map<String, Object> body) { }

package com.macrodash.feature.ask;
public enum AskChannel { WEB, TELEGRAM }
public record AskQuestion(String question, String market, Previous previous) {
    public record Previous(List<String> topics, String market) { }
}
public record AskAnswer(boolean available, String reason, String message,
        List<Line> lines, String cannotAnswer, List<SourceView> sources, List<String> topics, String market,
        Map<String, Object> figureCheck, String model, String generatedAtKst, Quota quota) {
    public record Line(String text, List<String> refs) { }
    public record SourceView(String key, String title, String asOfKst, String href, boolean cited) { }
    public record Quota(int used, int limit) { }
}
public record AskStatus(boolean available, String reason, AskAnswer.Quota quota, boolean accountCards) { }
public class AskService {
    public AskStatus status();
    /**
     * @throws support.TooManyRequestsException 다른 질문 처리 중·하루 상한(글은 완성된 문장)
     * @throws support.InvalidRequestException  질문 길이·시장 값
     */
    public AskAnswer ask(AskQuestion question, AskChannel channel);
}
public final class AskQuestionGuard {
    public static boolean isAccountQuestion(String question);
}

package com.macrodash.feature.paper;
/** 모의 매매 기록의 유일한 읽기 통로. 스스로 StoreReader.quietly로 감싸고, 표가 없으면 빈 값을 준다. 목록은 계좌마다 하나(briefing만 다름). */
public class PaperAskReader {
    public List<AskSource> decisions(String market);     // 최근 정기 결정
    public List<AskSource> intraday(String market);      // 그 세션의 장중 판단
    public List<AskSource> holdings(String market);
    public List<AskSource> conditions(String market);
    public Optional<AskSource> review(String market);
    public List<AskSource> briefing(String market);      // 최대 둘 — facts(aiWritten=false), response(aiWritten=true, 없으면 뺌)
    public List<AskSource> orders(String market);        // 대기 주문 — 텔레그램 명령 전용
    public List<AskSource> fills(String market);         // 최근 체결 — 텔레그램 명령 전용
    public Optional<AskSource> status(String market);    // 텔레그램 명령 전용
    public Optional<String> briefingMessage(String market);   // 보낸 글 그대로(서식 포함) — 텔레그램 /briefing 전용
}
```

- 메서드는 모두 문답 서비스 갈래가 구현한다. 계약 커밋에는 빈 값을 주는 자리를 둔다.
- `AskAnswer.Line.refs`는 `sources[].key`다. 모델에는 1부터의 정수로 보이고, 서버가 key로 바꾼다. 화면의 번호는 `sources`의 순서다. 두 시장을 함께 다룬 답은 `market: null`이다.
- `AskStatus.accountCards`는 `AskService`가 설정 값에서 직접 읽는다. 카드 클래스를 참조하면 §3-4의 구조 규칙에 걸린다.

요청 `POST /api/ask`

```json
{"question": "오늘 왜 안 샀어?", "market": null, "previous": {"topics": ["HOLDINGS"], "market": "US"}}
```

| 칸 | 규칙 | 어기면 |
|---|---|---|
| `question` | 앞뒤 공백을 뺀 1~500자 | 400 |
| `market` | `null`·`US`·`KR` | 400 |
| `previous` | 앞 답이 준 `topics`·`market`만. 모르는 주제는 버림. **앞 답의 글은 받지 않는다** | — |

| 상황 | 응답 | 하루 상한 |
|---|---|---|
| 꺼짐 · 키 없음 · `AI_ENGINES`가 그 모델을 막음 · 운영자 계정 없음 | 200 `not_configured` | 세지 않음 |
| 계좌 낱말이 있음 | 200 `account_question`, 카드 안내 | 세지 않음 |
| 읽을 자료 없음 | 200 `no_sources` | 세지 않음 |
| 호출 실패·거절·시간 초과·출력 한도 | 200 `engine_failed` | `charged=false`면 되돌림 |
| 근거 있는 줄도 `cannotAnswer`도 없음 | 200 `no_grounded_answer` | 셈 |
| 자료로 답할 수 없음 | 200 `available:true`, `lines:[]`, `cannotAnswer` | 셈 |
| 다른 질문 처리 중 / 상한 도달 | 429 | 세지 않음 |

- 429의 `message`는 서버가 완성한 문장이다('앞 질문에 답하는 중입니다.' / '오늘 질문 40건을 모두 썼습니다. 자정(KST)에 다시 풀립니다.'). 화면의 `ApiError`에는 머리글이 없어 `Retry-After`를 읽지 못한다.
- `not_configured`는 부르기 전에 정한다. 계약 커밋에서 `AiService`에 공개 메서드 `Optional<String> structuredUnusable(String model)`(`NOT_ALLOWED`·`NO_KEY`, 요청 없음)을 더한다. 지금은 그 검사가 패키지 전용이라 밖에서 알 수 없다.
- 상한은 `UsageStore`의 `kind='ask'`로, 채널과 상관없이 `UserStore.firstOwner()`의 계정에 센다. 되돌릴 때는 셀 때의 KST 날짜를 쓴다. `UsageService`는 운영자에게 한도를 두지 않아 쓸 수 없다.
- 자동 재시도와 다른 모델로 넘어가기는 하지 않는다.

### 3-2. 자료와 프롬프트

| 주제 | 낱말 예 | 읽는 것 |
|---|---|---|
| `DECISION` | 왜, 샀, 팔, 매수, 매도, 주문, 결정, 관망 | 계좌마다 최근 정기 결정의 요약·미거래 사유·노출 근거·주문, 그 세션의 장중 판단, 거절된 주문의 사유 |
| `HOLDINGS` | 보유, 스탑, 손절, 비중, 수익률 | `PaperQueryService.positions`의 추린 칸과 현금 |
| `CONDITIONS` | 무효화, 조건, 논거, 충족 | 최근 정기 결정 패킷의 보유 논거·이월 조건과 응답의 조건 |
| `REVIEW` | 복기, 반복, 오류, 실수 | 최근 정상 복기의 반복 오류·지킬 것·지켜볼 것·판정 수 |
| `REGIME` | 국면, 판정, 장단기, 신용 | 지금 국면 판정과 최근 판정 기록 5건(`date`·`code`·`label`·`inputs`·`missing`만) |
| `MARKET` | 금리, 환율, 유동성, 섹터, 수급 | 원본 데이터 글에서 그 절만 |
| `BRIEFING` | 브리핑, 마감 | 최근 마감 브리핑의 `facts`와 `response` |

- **정기 결정**은 종류가 `SCHEDULED`·`REBALANCE`·`INITIAL`인 가장 최근 한 건이다. 규칙 계좌는 재선정 날의 결정이 `REBALANCE`로 남아, `SCHEDULED`만 보면 실제로 산 날을 건너뛴다. 더 나중의 `MANUAL`이 있으면 '수동'이라고 적어 함께 싣는다.
- `BRIEFING`은 저장된 `message`를 쓰지 않는다. 텔레그램 역슬래시(`3\.8`) 때문에 숫자가 갈라지고, '찾지 못한 숫자' 줄이 근거가 되어 버린다. `facts`와 `response`는 자료 둘로 나누고 `response`만 `aiWritten=true`다.
- `MARKET`은 `SnapshotTextService.fullText()`를 줄 맨 앞 `## `에서 나누고 실제 제목의 앞부분으로 고른다: `거시경제 매크로 지표`·`심화 매크로 지표`·`금융 리스크`·`연준 순유동성`·`섹터 & 자산군`·`글로벌 투기세력`·`국내 파생`·`국내 수급 레이더`·`기관 13F`. 첫 절 앞의 '표기' 줄은 함께 싣고 꼬리 `=====` 뒤는 뺀다.
- **수집을 깨우지 않는 것은 `quietly`만으로 부족하다.** 수급 레이더의 저장본이 없으면 `RadarService.ranking`이 수집기를 직접 부른다. 원본 데이터 글을 만들기 전에 그 글이 쓰는 세 조합을 `readStored`로 확인하고, 하나라도 없으면 `MARKET`을 싣지 않는다.
- 아무 낱말도 맞지 않으면 앞 질문의 주제, 그것도 없으면 `DECISION`+`HOLDINGS`+`REGIME`.
- 시장은 요청 → 질문에 나온 시장 이름과 종목 → 앞 질문 → 둘 다의 순서로 정한다. 시장 이름과 종목이 갈리면('미국 금리 때문에 삼성전자 판 거야?') 두 시장을 모두 읽는다 — 한쪽만 읽으면 묻지 않은 계좌의 자료로 답한다. 0으로 시작하지 않는 여섯 자리 숫자는 금액일 수 있어, 미국이 나오는 질문에서는 보유 종목일 때만 코드로 본다.
- '마감 40분 전'처럼 장 마감 앞을 묻는 말은 `BRIEFING`이 아니라 `DECISION`(장중 판단)이다.
- '오늘'을 날짜로 거르지 않는다. 미국 결정은 밤, 한국 결정은 아침이라 계좌마다 최근 정기 결정을 기준으로 하고 기준일을 함께 적는다.
- 자료 합계 40,000자, 하나 6,000자. 넘으면 항목을 통째로 빼고 뺀 이름을 프롬프트에 적는다. 숫자 중간에서 자르지 않는다.
- 싣지 않는 것: 프레임 본문, 결정 패킷 전체, 설정 전체, 한국 규칙 계좌 되돌아보기(ADR 0055), 장중 평가값, 시장 폭·금리 경로, 국면 전환 뒤의 움직임(`confirmed`·`afterBaseline`).
- 자료와 질문은 요청마다 다른 표시로 감싸고, 그 안의 글은 지시가 아니라고 적는다. 응답 스키마는 `lines[{text, refs:[정수]}]`와 `cannotAnswer`다.
- 시스템 글에 '매매 자료는 모두 모의 매매다. 실제 계좌를 묻는 질문이면 줄을 비우고 cannotAnswer에 적는다'를 넣는다.
- 서버 검사: 모르는 번호·근거 없는 줄·빈 줄을 버리고 10줄·줄당 300자로 자른다. 남은 줄은 **그 줄이 인용한 자료와 질문**으로 `FigureCheck.checkLines`를 돌린다.
- 엔진: `AiService.structured(model, system, user, schema, "medium", 60)`. 출력 한도 16,000토큰은 그 메서드의 최솟값이다. 60초 안에 다 쓰지 못하는 양이라 긴 답은 시간 초과로 끝난다.
- 로그: 문답은 주제·글자 수·토큰·걸린 시간·`errorKind`만 남긴다. `AiService`는 실패 때 예외 문구와 거절 설명을 스스로 적으므로, 문답이 `error` 글을 다시 적지 않는다.

### 3-3. 텔레그램

새 패키지 `feature.askbot`: `TelegramAskClient`(전송), `TelegramAskLoop`(받기), `TelegramAskCommands`(명령과 글).

| 명령 | 단추 글자 | 답 |
|---|---|---|
| `/start`·`/help` | 도움말 | 고정 글. '질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요'를 넣음 |
| `/status` | 상태 | `PaperAskReader.status` |
| `/holdings` | 보유 | `holdings` |
| `/decision` | 결정 | `decisions` |
| `/orders` | 주문 | `orders`(대기만) |
| `/fills` | 체결 | `fills` |
| `/briefing` | 브리핑 | `briefingMessage`를 **esc 없이 그대로** |

- 단추 글자만 온 글은 그 명령으로 본다. `/`로 시작하는 모르는 글은 도움말로 답하고 AI에 보내지 않는다. 명령 뒤에 시장을 적지 않으면 둘 다 보인다.
- **시작 조건**: 스위치 켜짐, 토큰 있음, `TELEGRAM_CHAT_ID`가 양의 정수, 스케줄러 켜짐. 하나라도 아니면 시작하지 않고 경고 한 줄(값은 적지 않음).
- **받는 글**: 대화 종류가 `private`이고, 대화방 번호와 보낸 사람 번호가 **둘 다** `TELEGRAM_CHAT_ID`와 같고, 봇이 아니고, 글이 있고, 전달된 글이 아님. 나머지는 답 없이 버리고 건수만 적는다. 답은 늘 환경변수의 대화방으로만 보낸다.
- **자기 스레드에서 돈다.** 정기 작업 스레드 8개를 24개 작업이 나눠 쓰므로 `@Scheduled`로 만들지 않는다. `ApplicationReadyEvent`에서 데몬 스레드를 띄운다.
- `getUpdates`는 대기 50초·`allowed_updates=["message"]`. 전체 시한 65초는 `sendAsync(…).get(65초)` 뒤 취소로 건다. 요청 시한만으로는 본문이 멎었을 때 끊기지 않는다.
- **확인**은 `getUpdates(offset=update_id+1, timeout=0)` 호출이다. 고정 명령은 답을 보낸 뒤, 자유 질문은 AI를 부르기 **전에** 확인한다. 확인이 실패하면 AI를 부르지 않는다. 배포로 끊겨도 같은 질문에 두 번 돈을 쓰지 않는다.
- **버린 글·묵은 글·이미 처리한 글도 같은 호출로 확인한다**(묵은 글은 묶음 알림을 보내기 전에). 답을 끝내 보내지 못한 고정 명령도 확인하고 넘어간다. 확인하지 않으면 다음 받기가 기다리지 않고 같은 글을 되풀이해 받아, 아무나 보낸 글 하나로 쉬지 않고 돌게 된다.
- 받은 묶음은 순서대로 처리한다. 확인 호출이 돌려준 뒤의 글은 처리하지 않고 다음 받기에서 다시 받는다. 확인한 뒤의 받기에는 `offset`을 싣지 않고, 중복은 번호의 크기가 아니라 같은 값인지로만 본다. 한 주 넘게 글이 없으면 번호가 무작위로 다시 정해진다(공식 문서).
- 10분 넘은 글은 답하지 않고 한 통으로 묶어 알린다.
- 자유 질문은 `AskQuestionGuard`를 거쳐 `AskService.ask(…, TELEGRAM)`로 간다. 두 예외의 글과 `available:false`의 `message`를 그대로 답한다. 바로 앞 자유 질문의 주제·시장만 메모리에 하나 두고 `previous`로 넘긴다.
- 계좌 질문에는 '화면에서만 볼 수 있습니다'와 화면 이름으로 답한다(ISA 알림과 같은 방식, 주소 없음). 그 밖의 근거 링크는 `dashboard.paper.telegram-link-base` + `href`이고, 앞부분이 비면 링크 줄을 뺀다.
- **실패**: 연결 실패·5xx는 1초에서 60초까지 물러남, 429는 알려 준 만큼 쉼, 409가 2분 넘으면 운영 봇으로 한 번 알림, 401·404는 멈추고 한 번 알림.
- **정지**: 뿌리 컨텍스트의 `ContextClosedEvent`에서 닫힘 표시를 하고 스레드를 깨운다. 그 뒤에는 새 글을 확인하거나 AI를 부르지 않고, 진행 중인 답도 기다리지 않는다. 백엔드 `stop_grace_period`(150초)의 여유가 5초뿐이라 그 값과 시험을 건드리지 않는다.
- `PaperTelegram`은 옮기거나 이름을 바꾸지 않고 `parts()`와 `MAX_CHARS`만 공개한다. `Channel`에 더하지 않는다(토큰이 비면 운영 봇으로 가는 규칙이 붙는다).
- 모델이 쓴 글은 `esc`를 거친다. 서식 오류(400)면 평문으로 한 번 다시 보낸다. 답은 최대 세 조각.

### 3-4. 계좌 카드

```java
package com.macrodash.support;
public interface AccountAnswerSource {
    enum Topic { REAL_STATUS, REAL_ORDERS, REAL_VALUATION, ISA_PENDING, ISA_BALANCE }
    enum State { OK, OFF, EMPTY, UNAVAILABLE }
    record Row(String label, String value) { }                    // 모르는 값은 null
    record Table(String title, List<String> columns, List<List<String>> rows) { }
    record Card(Topic topic, State state, String title, Instant asOf, String basis,
                List<Row> rows, List<Table> tables, List<String> notes, String path) { }
    /** 예외를 밖으로 던지지 않는다 — RuntimeException이면 UNAVAILABLE(값 없음)이고 로그에는 클래스 이름만. */
    Card card(Topic topic);
}
```

- 구현은 `feature.realtrade.RealAccountAnswers` 하나, 쓰는 곳은 `feature.ask.AskAccountCards` 하나다. `feature.brokerage`는 참여하지 않는다.
- 읽는 것은 `RealTradeService.status("KR")`와 `ManualAccountService.view()`뿐이다. `/api/brokerage/account`와 주문 미리보기를 부르지 않는다.
- 모르는 `topic`은 400이다. 카드는 `ASK_ENABLED`와 상관없이 `ASK_ACCOUNT_CARDS_ENABLED`만 본다.

| 카드 | 넣는 것 | 규칙 |
|---|---|---|
| `REAL_STATUS` | 상태, 스위치, 매수 멈춤, 멈춤·쉼 사유 코드, 오늘 창, 미정리·취소 포기·결과 모름 건수, 마지막 실행 시각 | 수집기 상태를 못 읽으면 '꺼짐'이 아니라 '확인하지 못함' |
| `REAL_ORDERS` | 세션, 매수·매도, 종목, 수량, 결과, 체결 수량·평균가·금액, 시각 | 가장 최근 세션, 최대 20줄. 이름은 마지막 조회의 보유에 있는 종목만 알 수 있어, 없으면 코드만 |
| `REAL_VALUATION` | 총액(`total`), 매수 가능 금액(`cashBuyingPower`), 보유 평가액(카드가 수량 × 마지막 가격으로 계산), 읽은 시각, 보유 | '실제 매매 기능이 마지막으로 읽은 값' 표시. 가격이 하나라도 없으면 보유 평가액은 `null`. 보유가 비면 '보유 목록을 모름(재기동 뒤에는 다음 조회까지 비어 있음)'. **`equity`는 넣지 않는다** — 운용 상한이 걸린 값이라 상한이 드러난다 |
| `ISA_PENDING` | 세션, 상태, 사유, 지시(방향·종목·수량·상태), 대기 중 스탑 지시 | 확인·건너뜀 단추 없음 |
| `ISA_BALANCE` | 현금, 평가액, 총자산, 매입액, 손익, 보유 | '직전 종가 기준' 표시. `summary.unpriced`가 있으면 평가액·총자산·손익을 모두 `null`로 두고 가격을 모르는 종목을 적음(부분합이라서) |

- **넣지 않음**: 계좌번호, `accountSeq`, 토스 주문번호, `clientOrderId`, `requestBody`, 사건 원문, 기준 평가액, 한도, 비밀번호 관련 사건.
- **질문 거르기**: `AskQuestionGuard`는 소문자로만 바꾼 글에 아래 정규식을 쓴다. 공백은 없애지 않는다(없애면 'KR ISA 잔고'를 놓치고 '재검토 스탑'을 잡는다). 스위치와 상관없이 늘 돌고 텔레그램도 같은 것을 쓴다.

```
(?<![오검])토스(?!\s*(?:증권\s*)?(?:잠정|종가|시가|1분봉|일봉|분봉|시세|가격|수급|체결가|투자자별))
|(?<![a-z])toss(?![a-z])|tossinvest|(?<![a-z0-9])isa(?![a-z])
|(?<![가-힣])실\s*(?:계좌|거래(?!량|일)|매매|잔고|보유|주문)
|실제(?:로)?\s*(?:계좌|매매|거래(?!량|일)|주문|잔고|보유(?!\s*비중)|체결(?!가)|수익|손익|평가)
|실전\s*(?:계좌|매매)|진짜\s*계좌
```

  줄바꿈 없이 한 줄로 이어 쓴다. 막는 예: 'KR ISA 잔고', 'Toss 잔고', '실제 보유 종목이 뭐야?', '실제로 보유한 종목', '실거래 계좌', '실제 체결 내역'. 지나가는 예: '내 보유 종목', '장중 재검토 스탑', '토스 1분봉으로 체결돼?', 'VISA 보유해?', '목표 비중이랑 실제 보유 비중 차이'. 이 예문을 시험으로 옮긴다.
  알고도 두는 것 하나: '왜 실제 주문은 안 냈어?'는 모의 매매를 물었더라도 막힌다. '실제 주문'은 이 저장소에서 토스 주문을 가리키는 말이고, 낱말로는 두 뜻을 가를 수 없다. 시험에 '막힘'으로 적어 둔다.
  낱말만으로는 다 가리지 못한다. 놓쳐도 계좌 자료가 모델로 가는 길은 없지만, 모의 자료로 만든 답을 실제 계좌의 답으로 읽을 수 있다. 그래서 §3-2의 지시와 화면의 '모의 매매 기록으로 답합니다' 표시를 함께 둔다.
- **구조 규칙 둘**은 계약 커밋에서 `ArchitectureRulesTest`에 넣는다. 기존 고립 시험은 인터페이스를 거치는 이 길을 보지 못한다.
  - `accountAnswersReachOnlyTheAskCards`: `AccountAnswerSource`를 아는 파일은 `AccountAnswerSource`·`RealAccountAnswers`·`AskAccountCards`·`AskAccountController` 넷뿐이고, `AskAccountCards`를 아는 파일은 자신과 `AskAccountController`뿐이다. 같은 패키지는 import가 없으므로 주석을 뺀 본문을 본다.
  - `askModelInputDoesNotKnowAccounts`: `feature.ask`에서 `AiService`를 쓰는 파일은 계좌 카드를 참조하지 않는다.
- CLAUDE.md의 실제 계좌 문장 뒤에 덧붙일 글: '문답(`/ask`, ADR 0059·0060)의 모델 입력과 텔레그램 답에도 넣지 않는다. 예외는 웹 문답의 계좌 카드(`GET /api/ask/account`) 하나다 — 코드가 만든 읽기 전용 카드이고 토스를 부르지 않으며 저장하지 않는다(`ASK_ACCOUNT_CARDS_ENABLED`, 로컬·QA는 `"false"` 고정).'

### 3-5. 화면의 상태

| 상태 | 언제 | 보이는 것 |
|---|---|---|
| 처음 | 질문 전 | 예시 질문 네 개(누르면 입력칸만 채움), '모의 매매 기록으로 답합니다', '앞 답을 기억하지 않습니다', '질문은 AI로 보냅니다. 실제 계좌의 금액·보유를 적지 마세요' |
| 꺼짐 | `status.available=false` 또는 답이 `not_configured` | 사유, 입력칸 잠금 |
| 읽는 중 | 보낸 뒤 | 지난 초. 다른 화면에 다녀와도 유지 |
| 답 | `available:true`이고 줄이 하나 이상 | 줄·근거 번호·근거 목록(제목·기준 시각·링크)·숫자 대조·모델·시각. `cannotAnswer`도 있으면 줄 아래에 |
| 답 없음 | 줄이 없고 `cannotAnswer`, 또는 `no_sources`·`no_grounded_answer` | '자료에서 답을 찾지 못했습니다' |
| 계좌 질문 | `account_question` | 카드 단추. 카드가 꺼져 있으면 화면 링크 |
| 바쁨·상한 | 429 | 서버가 준 글 그대로 |
| 오류 | `engine_failed`, 5xx·연결 오류, 90초 | 질문은 그대로 두고, 횟수가 쓰였을 수 있다고 적음. 자동 재시도 없음 |

- 답은 최신이 위, 화면 메모리에 최대 20건. 새로고침·로그아웃·세션 끝남에서 비운다. 비우는 자리는 `useLogout`의 성공·401 두 갈래와 `app/(dashboard)/layout.tsx`가 로그인으로 보내는 곳이다.
- **계좌 카드의 화면도 문답 화면 갈래가 만든다.** 단추 다섯은 `status.accountCards`가 참이면 늘 보인다(문답이 꺼져 있어도). 카드의 값은 답 20건의 메모리에 넣지 않고 그 부품의 상태에만 둔다 — 화면을 떠나면 사라지고 다시 누르면 새로 읽는다.
- 보내기는 단추 또는 Ctrl(⌘)+Enter. 한글 조합 중 Enter는 무시한다.
- 답은 글로 그리고 굵은 글과 코드만 `parseInline`으로 처리한다. `ReportView`는 절 번호가 겹쳐 쓰지 않는다. 링크는 서버가 준 화면 안 경로(`href`)만 쓴다.
- `localStorage`·`sessionStorage`를 쓰지 않는다. `askBoundary.test.ts`로 brokerage·isa·realtrade 모듈과 경로를 쓰지 않는 것까지 고정한다(카드는 `/api/ask/account`로만).

## 4. 시장 자료의 계약

### 4-1. 시장 폭

- 요청: `POST https://scanner.tradingview.com/america/scan`, `symbolset: ["SYML:SP;SPX"]`, 열 `name`·`close`·`SMA20`·`SMA50`·`SMA200`·`time`·`update_mode`·`current_session`, `range [0, 600]`. 공용 세션 `http.get_session()`.
- **때**: 세션 S마다 S일 뉴욕 18시·21시 회차와 다음 **달력일** 5시 회차에서만, 저장본의 세션이 S보다 뒤질 때. 그 밖의 날과 시각은 `Idle`이다. 회차로는 세션마다 많아야 세 번이고, 연결 오류의 자동 재시도(두 번)는 따로다. 거부(403·429)면 그 회차를 버린다.
- **저장 조건**: 행 480~520개, 95% 이상의 `time`이 같은 세션, 그 세션이 S, `current_session`이 `market`이 아님.
- 창은 늘 셋(20·50·200)이다. 종가와 이동평균이 모두 숫자인 종목이 450개보다 적은 창은 키를 남기고 `above`·`pct`를 `null`로 두며, 누적에도 쓰지 않는다.

```json
{"contract": 1, "source": "TradingView", "session": "2026-12-21", "total": 503, "minValid": 450,
 "windows": {"20":  {"valid": 503, "above": 200, "pct": 39.76, "missing": []},
             "50":  {"valid": 503, "above": 210, "pct": 41.75, "missing": []},
             "200": {"valid": 500, "above": 250, "pct": 50.0, "missing": ["AAA", "BBB", "CCC"]}}}
```

- `GET /api/sector/breadth` = 위 모양 + `available`·`reason`·수집 시각 + `history[{date, pct20, pct50, pct200}]`.
- 화면: `sector/page.tsx`에 지금 없는 운영자 검사(`useSessionUser`·`isOwner`)를 넣고, `{owner && <BreadthSection />}`을 `data &&` 블록 밖 맨 아래에 둔다. 타일 넷과 `MultiLineSeries`(`domain=[0,100]`), 기록이 이틀보다 적으면 선 대신 '기록 1일째'.

### 4-2. 금리 경로

- 종목: **세션 S(뉴욕)의 달부터** 13개월의 `ZQ<월 글자><연도 두 자리>.CBT`(1월부터 F G H J K M N Q U V X Z). 받기는 `sector_service.collect_daily_closes(symbols, period="3mo")` 그대로.
- 같은 태스크에서 `fred.collect_series(id, period_years=1)`로 `EFFR`·`DFEDTARU`·`DFEDTARL`의 마지막 값과 날짜를 읽는다. 키가 없으면 그 함수가 FRED 웹 CSV로 받고, 둘 다 실패해 `[]`이면 그 칸만 `null`이다(선물은 저장). `FRED_ALL_SERIES`에는 더하지 않는다 — 다른 화면·AI 입력과 섞이지 않게.
- **때**: S의 다음 달력일 뉴욕 5시 회차, 받지 못했으면 6시(2026-12-24 고침 — QA-1154, ADR 0061 결정 15. 처음에는 S일 18시·19시 회차도 물었다).
- 끝나지 않은 날의 봉은 버린다. 저장본보다 앞선 날짜로는 덮지 않는다. 13개 가운데 S의 봉이 있는 종목이 10개보다 적으면 `EmptyResult`.
- 이 선물은 뉴욕 18시에 다음 세션이 열린다. §8의 방법으로 견주니 18시 회차의 값이 다음 날 값과 달라 저녁 회차를 뺐다.
- `impliedRate = 100 − 종가`(소수 셋째 자리). 일주일 전 값은 5거래일 앞 종가로 같은 계산. **거래량과 확률은 싣지 않는다.**
- `meetings`는 `us_calendar.FOMC_MEETINGS`에서 그 달의 성명일. 상수가 덮는 마지막 달보다 뒤면 `null`('모름'), 회의가 없는 달이면 `[]`.

```json
{"contract": 1, "source": "Yahoo Finance", "session": "2026-12-21",
 "policy": {"targetLow": 4.0, "targetHigh": 4.25, "targetAsOf": "2026-12-21", "effr": 4.14, "effrAsOf": "2026-12-18"},
 "months": [{"month": "2026-12", "symbol": "ZQZ26.CBT", "price": 95.9, "impliedRate": 4.1, "impliedRateWeekAgo": null, "meetings": ["2026-12-09"]},
            {"month": "2027-01", "symbol": "ZQF27.CBT", "price": 95.83, "impliedRate": 4.17, "impliedRateWeekAgo": null, "meetings": ["2027-01-27"]}]}
```

- `GET /api/macro/rate-path` = 위 모양 + `available`·`reason`·수집 시각.
- 화면: 매크로 화면의 '장단기 금리차'(`spreads`) 다음 절 `RatePathSection`. `MACRO_SECTIONS`·`MACRO_SECTION_LABELS`에 `ratePath`를 더하고 `macroIndexItems`는 운영자일 때만 넣는다. 이 등록과 고칠 시험 5개(`marketSections` 1·`macroScreen.test.ts` 1·`macroScreen.test.tsx` 2·`macroRequests` 1)는 계약 커밋에서 끝낸다.

### 4-3. 자료 날짜 점검

- `analytics.ContentAge`(순수): `expected(rule, now, calendar)`와 `judge(latest, expected)` → `OK`·`AGED`·`UNKNOWN`. 달력은 `TradingCalendar` 인자로만 받는다. 읽을 수 없는 날짜나 달력이 없는 해는 `UNKNOWN`이고, 알리지도 회복시키지도 않는다.
- **달력을 얻는 길**: 미국 달력은 허용 목록 시험이, 한국 달력은 패키지 전용 클래스가 막고 있다. 계약 커밋에서 공개 빈 `feature.paper.MarketCalendars`를 만든다. `us()`와 `kr()`이 `TradingCalendar`를 주고, 안에서는 `PaperMarkets.open`만 쓴다. 한국의 임시휴장 설정도 그대로 따라온다.
- `feature.info.ContentAgeService`: 규칙 표와 저장본의 끝 날짜로 판정한다. 끝 날짜는 SQL로만 꺼내고, 수집 시각이 바뀐 저장본만 다시 읽는다(큰 저장본을 5분마다 풀지 않기 위해).

| 저장본 | 날짜 자리 | 기한 | 알림 |
|---|---|---|---|
| `paper.quotes` | 티커별 마지막 날짜의 최빈값 — `isStale` 항목과 `carriedTail`로 이은 날짜는 뺀 **출처 날짜** | 미국 세션 S는 다음 날 뉴욕 01:00까지 | 켬 |
| `sector.etf_history`·`equity.price_history` | `tickers[T].dates`의 끝 날짜, 최빈값 | 같음 | 켬 |
| `macro.fx_history` | `series[key].dates`의 끝 날짜(넷), 최빈값. 동률이면 더 새 날짜 | 같음 | 켬 |
| `ticker.VIX.5y`·`ticker.MOVE.5y` | `points[-1].date`의 **앞 10글자**(시각과 시간대가 붙어 있음) | 같음 | 켬 |
| FRED 일별 9개: `DGS2`·`DGS10`·`DGS30`·`DGS3MO`·`DFII10`·`T10Y3M`·`T10YIE`·`BAMLH0A0HYM2`·`BAMLC0A0CM` | `points[-1].date` | 마지막으로 끝난 미국 세션보다 4세션 이상 뒤 | 켬 |
| `NFCI`·`STLFSI4` / `CPF3M` | 같음 | 16일 / 75일 | 켬 |
| `liquidity.fed_net` | 새 칸 `componentDates: {"WALCL": "…", "WTREGEN": "…", "RRPONTSYD": "…"}`(채우기 전 원 시계열의 끝 날짜). `rows`는 앞 값으로 채워져 쓸 수 없음 | `WALCL`·`WTREGEN` 13일(처음 11일 — 2026-12-28 고침, QA-1163). `RRPONTSYD`는 날짜만 | 켬 |
| `cot.multi_asset` | `assets[n].rows[-1].date` 가운데 가장 이른 날짜(`isStale` 뺌) | 15일 | 켬 |
| `paper.kr.quotes` | `codes[code].bars[-1].date`의 최빈값(`isStale` 뺌 — `session`은 받으려던 세션이라 쓰지 않음) | 한국 거래일 23:30까지(서버 실행 기록 11-09~12-22의 거래일 밤은 모두 21:23까지 한 번에 받음) | 켬 |
| `kr.fsc_prices_meta` | `latestBasDt` | 다음 거래일 19:00까지 | 켬 |
| `market.breadth.spx`·`market.fed_funds_futures` | `session` | 다음 날 뉴욕 07:00까지 | 켬 |
| 한국 수급·선물·네이버·KRX 일별 | 각자의 날짜 칸 | 정하지 않음 | 화면만, 1주 관찰 |

- `V50`: `ALTER TABLE source_alerts DROP CONSTRAINT IF EXISTS source_alerts_kind_check;` 뒤 `ADD CONSTRAINT source_alerts_kind_check CHECK (kind IN ('blocked','format','failed','stale','aged'));`. 여러 번 실행돼도 안전해야 한다(V35·V39와 같은 꼴). 제약 이름은 시험 DB에서 확인한다.
- **알림**: `SourceIncidents`에 종류 `aged`('자료 날짜가 멈춤')를 더해 화면 띠·출처 목록·텔레그램이 같은 목록을 쓴다. 따로 잡을 만들지 않는다 — `SourceAlertJob`이 모르는 행을 5분마다 닫아 알림이 되풀이된다.
  - 키는 `<태스크>|aged`, 태스크마다 사건 하나(사유에 저장본 이름 셋 + '외 N'). `episode`는 그 `contentDate`. 순서는 blocked > format > failed > stale > aged.
  - 회복은 `SourceState`가 아니라 **판정이 `OK`일 때** 한 통 보내고 닫는다. `UNKNOWN`이면 열린 채 둔다. 이 분기를 `state == null`이면 조용히 닫는 줄보다 **앞에** 둔다. slow 태스크에는 `SourceState`가 없어, 그 줄을 먼저 지나면 회복 글이 나가지 않는다.
  - `aged` 처리의 예외는 따로 잡아, V50이 아직 없을 때도 기존 네 종류의 알림이 멈추지 않게 한다.
  - `SourceAlertJob.downText`·`action`에 `aged` 갈래를 둔다. 지금의 `default` 글은 '마지막 성공이 오래됐습니다'라 사실과 반대다. 상황 글은 '수집은 성공했지만 받은 자료의 날짜가 멈췄습니다'.
  - 사건은 운영 봇 값이 있을 때만 만든다(`PaperTelegram.configured()`). 로컬·QA는 저장본이 오래돼 띠가 늘 켜지므로 `/api/status`의 칸만 채운다.
- 응답: `GET /api/status`의 `snapshots[]`에 `contentDate`·`contentExpected`·`contentState`를 더한다. 수집기의 `/status?view=light`는 건드리지 않는다.
- 회귀 시험: QA-1054의 시각(수집 2026-12-16 15:17 KST, 끝 봉 12-14, 기다리는 세션 12-15)은 `AGED`, 평소의 뉴욕 20시 후퇴·주말·추수감사절·성탄절·조기 폐장 밤은 `OK`.

## 5. 통계 표시의 계약

갈래 하나지만 커밋은 둘로 나눈다(상관 구간, 국면 전환). 쌓는 자리가 다르다(§8).

### 5-1. 상관계수의 95% 구간 — `analytics.CorrelationInterval`

```
zx, zy = 모표준편차로 표준화 · r = mean(zx·zy) · L = max(5, floor(4·(n/100)^(2/9)))
acf_x(k) = (1/n)·Σ_{t=k..n−1} zx[t]·zx[t−k]                   (n−k로 나누지 않음, y도 같음)
A  = 1 + 2·Σ_{k=1..L} (1 − k/n)·acf_x(k)·acf_y(k)             nA = A ≤ 1 ? n : n/A
u  = zx·zy − (r/2)(zx² + zy²) · V = mean(u²)                  nV = V ≤ 0 ? n : min(n, n(1−r²)²/V)
nEff = min(n, nA·nV/n) · 구간 = tanh(atanh(r) ∓ 1.959963984540054 / √(nEff − 3))
```

모의 자료 4,000번씩의 실제 포함률(n = 30·60·250·750, 상관 0·0.5)

| 자료 | 흔한 공식 | HAC(Newey-West) | 고른 공식 |
|---|---|---|---|
| 독립 | 94.4~95.4% | 95.2~96.0% | 95.4~96.9% |
| 자기상관 0.5 | 86.8~88.5% | 90.5~93.7% | 95.0~95.5% |
| 변동성 몰림 | 86.8~92.9% | 93.3~94.7% | 93.9~95.8% |
| 둘 다 | 83.1~90.3% | 91.7~94.3% | 93.9~95.5% |

- 고른 공식은 두 보정을 곱한 것이라 교과서의 추정식이 아니다. ADR 0062에 이 표와 함께 그렇게 적는다.
- `null`과 이유(이 순서로 봄): 상관계수를 계산할 수 없음(한쪽 값이 변하지 않음), 수준 비교, 표본 30개 미만, 유효 표본 10개 미만, `|r| ≥ 1 − 1e-12`. 흔한 공식으로 대신하지 않는다.
- 응답에 `interval{level, low, high, effectiveSamples, includesZero}`와 `intervalReason`을 더한다. 일찍 돌아가는 세 갈래(모르는 계열·같은 계열·저장본 없음)에는 넣지 않는다. 기존 칸과 메모는 그대로다.
- 새 글에 '추정'을 쓰지 않는다. 지금의 `CorrelationEstimateTest`는 `notes`만 보므로, 새 시험이 `intervalReason`도 본다.
- 화면은 '비교' 목록에 한 줄. 소수 둘째 자리에서 **바깥쪽으로** 올림·내림해 0을 지나는지가 가려지지 않게 한다. `includesZero`면 상관계수 타일의 보조 글을 '95% 구간에 0이 들어 있어 방향을 말하기 어렵습니다.'로 바꾼다(지금 글은 방향을 단정함). 타일을 늘리지 않고 롤링 차트에 띠를 그리지 않는다.
- '참값이 95% 확률로 이 안에 있다'고 쓰지 않는다. 쌍이 190개라 둘러보다 보면 우연히 0을 벗어난 구간이 나온다는 것도 ADR에 적는다.

### 5-2. 국면 전환 뒤의 움직임

- `GET /api/analytics/regime/log`의 확정된 날에만 `confirmed{from, fromLabel, startedOn, after[{asset, label, entryDate, returns[{sessions, pct}]}]}`를, 응답 최상위에 `afterBaseline[{asset, sessions, meanPct, days}]`를 더한다.
- `afterBaseline`은 **첫 판정 기록일부터**의 모든 거래일을 시작일로 한 평균이다. 저장된 가격 이력 전체로 내면 다른 시기의 시장과 견주게 된다. 기간이 다 지난 시작일만 세어 `days`에 적고, 없으면 `meanPct`는 `null`.
- 전환은 저장된 알림이 아니라 `regime_log`를 `AlertRules.confirmedChanges`로 다시 읽어 구한다. 요청의 `limit`과 상관없이 `recent(800)`을 오름차순으로 뒤집어 계산하고, 응답에 든 날짜의 행에만 붙인다. 화면 행만으로 구하면 `limit`에 따라 전환이 사라진다.
- 자산은 `SPY`·`069500.KS`, 기간은 1·5·20거래일로 고정하고 나중에 조정하지 않는다. 가격은 `TrackRecordService`와 같은 저장본 `equity.price_history`다.
- **무료 회원에게는 `SPY`만 보인다**(`TrackRecordService.FREE_ASSET`과 같은 규칙). 유료·운영자는 둘 다.
- `ForwardReturns`에 거래일 단위 함수를 새로 둔다. 시작은 확정일보다 **뒤인** 첫 종가, 끝은 거기서 n번째 종가다. 기존 주 단위 함수는 바꾸지 않는다. 아직 지나지 않은 기간과 가격 없음은 `null`.
- `AlertEvaluator.inputStamp`는 `store.RegimeLogStore`의 공개 정적 메서드로 옮긴다(옮기는 커밋과 기능 커밋을 나눔). `store`는 `support.Json`을 쓸 수 없으므로 `JsonNode`로 같은 규칙을 적는다. `recent()`와 `Entry`는 두 패킷 조립기가 읽으므로 바꾸지 않는다.

## 6. 파일 소유

### 6-1. 통합 담당만 고치는 파일

계약 커밋에서 채우고, 그 뒤에는 통합 담당만 고친다.

- 백엔드: `AccessPolicy`, `application.yml`, `Datasets`, `InfoSources`, `AiService`(`structuredUnusable`), `BriefingStore`(`latest`), `feature/paper/MarketCalendars`, `feature/ask/AskQuestionGuard`, `support/AskSource`·`AccountAnswerSource`, `ArchitectureRulesTest`, `RouteInventoryTest`, `AccessPolicyTest`, `DatasetsParityTest`, `InfoSourcesParityTest`
- 수집기: `catalog.py`, `uscalendar.py`, `tasks/registry.py`, `tasks/__init__.py`, `test_task_registry.py`, `test_yahoo_budget.py`, `test_table_ownership.py`, `test_native_dev_run.py`
- 화면: `lib/nav.ts`, `lib/access.ts`, `components/shell/icons.tsx`, `lib/endpoints.ts`, `lib/sources.ts`, `lib/types.ts`와 새 `lib/types/ask.ts`·`breadth.ts`·`ratePath.ts`, `lib/marketSections.ts`, `lib/macroScreen.ts`, `app/(dashboard)/macro/page.tsx`, `components/patterns/index.ts`, `components/ui/index.tsx`, `globals.css`와 메뉴·절 시험
- 설정: `docker-compose.yml`, `compose.vultr.yml`, `scripts/qa/docker-compose.qa.yml`, `.env.example`, `.env.vultr.example`, `Makefile`, `.github/workflows/ci.yml`
- 스키마: `V50__source_alerts_aged.sql`
- 문서: `docs/API.md`, `docs/adr/README.md`, `docs/CONFIGURATION.md`, `docs/SCREENS.md`, `docs/DATA_SOURCES.md`, `docs/ARCHITECTURE.md`, `docs/DEVELOPMENT.md`, `docs/improve/PROGRESS.md`, `README.md`, `CLAUDE.md`, `scripts/qa/routes.json`, `scripts/qa/ui-audit-routes.txt`, `scripts/qa/ui-smoke.js`

갈래는 공유 문서에 넣을 글을 자기 커밋 설명에 적고, 통합 담당이 마지막 문서 커밋에서 한 번에 옮긴다.

### 6-2. 갈래가 혼자 고치는 파일

| 갈래 | 파일 |
|---|---|
| 문답 서비스 | `feature/ask/**`(계좌 카드 파일과 `AskQuestionGuard` 제외), `feature/paper/PaperAskReader`, `docs/adr/0059-*.md` |
| 문답 화면 | `app/(dashboard)/ask/**`, `app/(dashboard)/layout.tsx`, `components/screens/ask/**`(카드 화면 포함), `hooks/useAsk.ts`, `hooks/useLogout.ts`, `lib/ask.ts` |
| 텔레그램 문답 | `feature/askbot/**`, `PaperTelegram`(공개 범위만) |
| 계좌 카드 | `feature/realtrade/RealAccountAnswers`, `feature/ask/AskAccountCards`·`AskAccountController`, `docs/adr/0060-*.md`, ADR 0025·0028·0029·0034의 링크 한 줄 |
| 자료 날짜 점검 | `analytics/ContentAge`, `feature/info/`의 `ContentAgeService`·`SourceIncidents`·`SourceAlertJob`·`InfoService`, `DataStatusService`, `StoreRepository`·`StoreReader`(끝 날짜 읽기), `services/liquidity.py`, 상태 화면, `lib/info.ts`, `lib/types/status.ts`, `docs/adr/0061-*.md` |
| 시장 폭 | `services/tv_breadth.py`, `tasks/us_breadth.py`, `feature/macro/Breadth*`, `sector/BreadthSection.tsx`, `sector/page.tsx`, `lib/breadth.ts` |
| 금리 경로 | `services/fed_funds_futures.py`, `tasks/fed_funds_futures.py`, `feature/macro/RatePath*`, `macro/RatePathSection.tsx`, `lib/ratePath.ts` |
| 통계 표시 | `analytics/CorrelationInterval`·`ForwardReturns`, `feature/insight/AnalyticsService`·`RegimeLogService`, `RegimeLogStore`, `AlertEvaluator`, 상관·국면 화면, `lib/correlation.ts`, `lib/regime.ts`, `lib/types/insight.ts`, `docs/adr/0062-*.md` |

### 6-3. 계약 커밋에 들어가는 것

1. §1의 경로·환경변수·저장본·태스크·메뉴·번호를 모두 등록한다. 접근 표는 실제 경로와 정확히 같아야 하므로 컨트롤러 자리가 함께 있어야 한다.
2. §3의 record와 인터페이스, `not_configured`만 돌려주는 `AskService`, 빈 값을 주는 `PaperAskReader`, `OFF` 카드만 돌려주는 계좌 카드 경로.
3. **완성본으로** 넣는 것: `AskQuestionGuard`와 시험, `AiService.structuredUnusable`, `BriefingStore.latest(market)`, `MarketCalendars`, `uscalendar.last_finished_session`.
4. 두 태스크의 자리(`Idle`로 끝남)와 `available:false`만 답하는 두 GET.
5. 빈 `/ask` 화면, `BreadthSection`의 빈 자리, 매크로 절 등록과 그 시험 5개. `RatePathSection`은 비워 두지 않고 `useApi`로 `GET /api/macro/rate-path`를 한 번 읽어 '아직 자료가 없습니다'를 보인다 — `macroRequests`의 운영자 시험이 이 요청을 센다.
6. 응답 고정본(가짜 값): `backend/src/test/resources/ask/answer-full.json`·`status.json`·`account-card.json`과 화면 쪽 같은 자료.
7. 구조 규칙: `feature.paper`·`realtrade`·`ai`·`snapshot`은 `feature.ask`·`feature.askbot`과 새 두 저장본을 참조하지 않는다. `feature.ask`는 `feature.paper`에서 `PaperAskReader`만, `feature.askbot`은 `PaperAskReader`와 `PaperTelegram`만 쓴다. §3-4의 두 규칙도 여기 넣고, 규칙이 실제로 잡는지 단언한다.
8. `make test` 통과.

메뉴 `/ask`는 더보기의 '데이터 저장소 상태'와 '보안 공지' 사이(글자순)이고 화면 시험 13개를 함께 고친다: `nav.test.ts` 5·`navTree.test.ts` 1·`MoreMenu.test.tsx` 2·`SubNavScrollQa510.test.tsx` 4·`securityScreen.test.tsx` 1.
정보 검색 탭에 넣으면 4개로 줄지만 `/search`의 빵부스러기가 바뀌어 고르지 않았다. 화면 수 58은 59가 된다(`Makefile`, DEVELOPMENT 세 곳).

## 7. 시험

### 7-1. 갈래가 스스로 돌리는 것

- 화면: 전체 `vitest`(약 1분 42초), `tsc`, `lint`.
- 백엔드(DB 없음): 자기 시험과 `AccessPolicyTest,RouteInventoryTest,ArchitectureRulesTest,DatasetsParityTest,InfoSourcesParityTest,UsMarketCalendarAllowListTest,LiveIsolationTest,IntradayKindsLockTest,BrokerageIsolationTest`.
- 수집기: `env -u TEST_DATABASE_URL pytest <파일>`(DB 시험은 건너뜀).
- DB 시험은 써 두되 돌리지 않는다. 통합 담당이 `make test-isolated` 두 칸을 혼자 쓴다.

### 7-2. 고치지 않고 통과해야 하는 것

- 모의 매매의 패킷·프롬프트·스키마 고정본 전부.
- 소스 글을 보는 시험: `LiveIsolationTest`(새 파일의 **주석에도** `PaperLiveService`·`PaperOverviewService`·`LiveValuation`·`SNAP_PAPER_LIVE_`·`paper.live.`·`paper_live_`를 적지 않음), `BrokerageIsolationTest`(주석에도 `tossAccount`를 적지 않음), `UsMarketCalendarAllowListTest`, `IntradayKindsLockTest`.
- `brokerageIsIsolated`·`realtradeIsIsolated`·순환 금지, `RealTradeNoticesTest`·`ManualAccountNoticesTest`, 화면의 경계 시험 셋, `test_toss_account.py`·`test_toss_trade.py`, `test_status_view.py`.

### 7-3. 갈래마다 꼭 있어야 하는 새 시험

| 갈래 | 시험 |
|---|---|
| 문답 서비스 | 대표 질문 다섯과 표현 변형의 주제·시장, 근거 없는 줄 버림, `charged=false`면 상한 되돌림, **저장본이 없는 상태에서 수집기 호출 0건**, 로그에 질문·답·자료 글 없음, 계좌 낱말이면 모델 호출 0회, 재선정 날의 규칙 계좌 결정, 국면 전환 칸이 자료에 없음 |
| 문답 화면 | 상태 여덟, 한글 조합 중 Enter, 화면 이동 뒤 유지, 로그아웃·세션 끝남에서 비움, 카드 단추와 카드(네 `state`), 카드 값이 답 메모리에 없음, `askBoundary` |
| 텔레그램 | 허용 목록(다른 대화방·다른 사람·그룹·봇·전달·수정), `/start`·모르는 명령·단추 글자는 AI 호출 0회, 묵은 글, 버린 글만 있을 때도 확인하고 다음 받기가 기다림, 같은 질문을 두 번 사지 않음, 확인 실패면 AI 호출 0회, 번호가 작아진 글도 받음, 닫힘 뒤 호출 0회, 409·429·401, 본문이 멎은 서버, 오류 글에 토큰 없음, `MarkdownV2Check` |
| 계좌 카드 | 넣지 않는 칸의 가짜 값이 카드에 없음, 카드마다 칸 목록 일치, 꺼지면 서비스 호출 0회, 토스 호출 0회, 예외면 `UNAVAILABLE`, 가격 모르는 종목이 있으면 합계 `null` |
| 자료 날짜 | §4-3의 회귀 장면, 알림 한 통과 회복 한 통, `UNKNOWN`이면 회복 없음, V50 전에도 기존 알림 계속, 운영 봇 값이 없으면 사건 0건 |
| 시장 폭 | 유효 449·450개의 경계, 세션 어긋남, 장중 응답 거부, 403 뒤 다시 묻지 않음, 금요일 세션을 못 받은 주말에 요청 0회(토요일 5시 뒤), 회원이면 화면 요청 0건 |
| 금리 경로 | 월 글자와 연도 넘김(12-31 세션), 끝나지 않은 봉 버림, 뒤로 간 날짜로 덮지 않음, 10개 미만이면 저장 안 함, FOMC 상수 밖의 달은 `null`, FRED 실패면 그 칸만 `null` |
| 통계 | §5-1의 경계값과 교환 대칭, 한쪽이 상수인 계열, 옛 응답(칸 없음)이면 화면이 지금과 같음, `limit`과 상관없이 전환 목록이 알림 판정과 같음, 무료 회원은 `SPY`만 |

## 8. 통합과 배포

1. 작업 폴더는 통합 담당이 계약 커밋에서 `git worktree add`로 갈래마다 만든다. 2026-12-16 전의 작업 폴더 넷은 옛 이력이라 쓰지 않는다. 셸의 `TEST_DATABASE_URL`은 비운다.
2. 쌓는 차례: 계약 → 시장 폭 → 금리 경로 → 자료 날짜 → 상관 구간 → 문답 서비스 → 계좌 카드 → 문답 화면 → 텔레그램 → 국면 전환 → 문서. **먼저 내고 싶은 것이 아래, 먼저 뺄 수 있는 것이 위다.** 뒤의 것이 늦으면 거기서 끊고 앞까지만 반영한다. 끊으면 빠진 기능의 자리와 메뉴를 계약 커밋에서 함께 뺀다. 자료 날짜 점검 앞에서 끊으면 ADR 0061 파일은 통합 담당이 만든다.
3. 갈래당 커밋은 1~3개. 다 쌓은 뒤 두 칸으로 나눠 **커밋마다** 전체 시험을 돌린다. 중간 커밋을 고치면 그 뒤는 다시 돌린다.
4. main에 fast-forward로 한 번 push하고 CI 6개를 확인한다. 잇달아 push하면 앞 CI가 취소된다.
5. 배포는 `scripts/vultr/deploy.sh` 한 번. 스위치 셋(`ASK_ENABLED`·`TELEGRAM_ASK_ENABLED`·`ASK_ACCOUNT_CARDS_ENABLED`)은 꺼 둔다.

배포 뒤 확인

| 때 | 볼 것 |
|---|---|
| 바로 | 스키마 V50, 태스크 71개, 자료 날짜 칸, `/ask`의 꺼짐 안내, 기존 알림이 되풀이되지 않음 |
| 다음 뉴욕 18시 회차 뒤 | 시장 폭·금리 경로 첫 저장, 세션 날짜가 맞는지, TradingView 거부가 없는지 |
| 다음 날 뉴욕 5시 뒤 | 통합 담당이 두 출처에 같은 요청을 **저장 없이 한 번** 손으로 보내 18시 저장본과 견줌(이미 받은 세션이라 5시 회차는 `Idle`이고 새 값이 없음). 다르면 5시 회차만 쓰도록 고침 |
| 다음 정기 결정 | 패킷의 절과 설정 판이 그대로인지 |
| 1주 뒤 | 알림을 켜지 않은 저장본의 기한 정하기, 거짓 알림 수 |
