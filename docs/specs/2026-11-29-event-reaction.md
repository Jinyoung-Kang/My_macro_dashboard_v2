# 사건 뒤 반응 — 계획과 설계 (승인 전)

- 작성: 2026-11-29 · 상태: **승인 전(구현 없음)** · 기준 커밋: main `3d42dc74`
- 배운 곳: [gs-quant](https://github.com/goldmansachs/gs-quant) `0e3cc8e`(2.3.4, Apache-2.0)의 사건 연구 — 검토 기록은
  [외부 오픈소스 채택 목록 §1-2](2026-10-26-v2-oss-adoption.md)
- 이 문서가 승인되면 ADR을 새로 쓴다(번호는 구현을 시작할 때 다시 확인 — 지금 비어 있는 다음 번호는 0054).

## 1. 무엇을 만드나

"**X가 크게 움직인 날, 그 뒤 Y는 어땠나**"에 답하는 표 하나다. 예: 10년물 금리가 하루에 15bp 넘게 오른 날 뒤 4주 동안 나스닥(QQQ)은 평균 얼마였고,
아무 때나 샀을 때와 견주면 어떤가.

- 지금 있는 것: COT 극단 뒤 수익률(`/cot`), 국면별 뒤 수익률(`/regime`). 둘 다 '사건 → N주 뒤 수익률 → 표본 수·비교 기준'의 같은 틀이다
  (`analytics.CotExtremes`·`RegimeBacktest`·`ForwardReturns`).
- 새로 얻는 것: 사건을 **고른 두 시계열**로 정하는 일반형. gs-quant에서 가져오는 것은 사건 판정의 정의(방향 셋·임계값)와 달력 맞춤 규칙뿐이고,
  표본·시점·비교 기준의 규칙은 우리 것을 그대로 쓴다(§4).
- 새 엔진을 들이지 않는다. 위 세 클래스의 확장이다.

## 2. 확인한 사실과 확인하지 못한 것

### 확인한 사실 (코드 · 2026-11-29 로컬 DB)

| 사실 | 근거 |
|---|---|
| 지표 상세·종목 상세의 차트는 화면이 열 때 Yahoo를 부른다(저장본은 `^VIX`·`^MOVE`뿐) — 이 계산의 자리가 아니다 | `docs/API.md` `/api/macro/ticker` 줄 |
| `/correlation`은 '이미 수집한 지표끼리 엮어 본다'는 화면이고 계열 20개의 목록이 있다 | `AnalyticsService.catalog()` |
| 다만 그 목록의 ETF는 2년 스냅숏(`sector.etf_history`), VIX는 5년 스냅숏을 읽는다 — 사건 표본에는 짧다 | `AnalyticsService.etfSeries`·`tickerSeries` |
| 10년 일별 수정 종가가 누적 시계열 `equity_close`에 있다(2016-10-24~, 계열마다 2,537점, XLC만 2018-06~) | 로컬 DB 조회 |
| 그 가운데 **늘 받는 ETF**는 모의 유니버스의 고정 목록(명세 D8)이다 — 섹터 11 + SHY·UUP·GLD·DBC·TLT·IEF·SPY·QQQ. 로컬 DB에는 IWM·EEM·LQD·SLV도 같은 기간으로 있지만 고정 목록 밖이라 쓰지 않는다 | `collector/app/indicators.py` `PAPER_ETFS` |
| `equity_close`는 12시간마다 **10년 전체를 다시 써서** 배당·분할 뒤에도 과거 값이 맞는다 | `collector/app/tasks/paper.py` `paper_price_history` 설명 |
| `equity_close`를 모의 매매 밖에서 읽지 못하게 한 규칙은 찾지 못했다. 읽기만이라 ADR 0008(테이블마다 쓰는 프로세스 하나)과 맞는다 | `docs/DATA_SOURCES.md` 읽는 쪽 표 |
| FRED 누적 시계열: `DGS10`·`DGS2`·`DGS30`·`DGS3MO`·`DFII10`·`T10Y3M`·`T10YIE`(일별, 2016-07-27~, 약 2,580점), 하이일드·IG 스프레드(2023-10-23~, 약 810점), `NFCI`·`STLFSI4`(주간) | 로컬 DB 조회 |
| 발표 지연을 반영한 '그날 알 수 있었던 값' 규칙이 이미 있다 — FRED 일별은 다음 영업일 | `analytics.PointInTime`, `TrackRecordService.known` |
| 표본 기준이 이미 있다 — 표본 20건·겹치지 않는 표본 3건 미만이면 수익률을 내지 않음 | `RegimeBacktest.MIN_SAMPLES`·`MIN_INDEPENDENT` |
| 수집을 깨우지 않는 읽기 길이 있다 — 누적 시계열은 `StoreRepository.readTimeseries`, 스냅숏은 `StoreReader.readStored`(본문이 저장본 읽기 한 줄 — '수집 요청 없이 저장본만') | 두 클래스 |
| `/api/analytics/*`의 등급은 회원 | `feature/auth/AccessPolicy.java:69` |

### 확인하지 못한 것 (0단계에서 본다)

- **운영 서버의 시계열 기간**: 위 숫자는 로컬 DB다. 운영 DB에서 같은 조회(데이터셋·계열마다 처음 날·끝 날·점 수 — 통계 조회만)를 한 번 한다.
- **임계값마다의 사건 수**: 후보 임계값(§4-3)이 계열마다 몇 건을 내는지 재 보지 않았다. QA 스택(복원 DB)에서 세어 목록을 확정한다.
- **매크로 발표일 이력**: `calendar.us_events`·`calendar.kr_events`는 앞으로 45일 스냅숏이라 과거 발표일이 없다. FRED `release/dates`가 과거 날짜를
  주는지는 호출해 보지 않았다 — 이번 범위 밖(§8).

## 3. 범위

| | 1단계 (이 계획) | 2단계 (따로 승인) | 하지 않음 |
|---|---|---|---|
| 사건 계열 X | 일별 계열만 — ETF 종가 6개, FRED 일별 7개, VIX | 주간 계열(NFCI·STLFSI4) | 발표일(CPI·고용·FOMC) — 이력 없음 |
| 반응 계열 Y | 미국 ETF 종가만 | 한국 계열(KODEX 200·KOSPI200 선물) — 날짜가 엇갈림 | — |
| 재는 값 | 진입 뒤 1·4·13주 수익률 | 사건 당일 반응, 사건 전후 평균 경로 차트 | — |
| 쓰는 곳 | `/correlation` 화면의 새 구역 | — | 모의 매매 패킷·프롬프트·규칙(실험 조건을 바꾸지 않는다) |

## 4. 계산 규칙

### 4-1. 계열과 읽는 길

상관 구역의 선택 상자를 같이 쓰지 않는다. 같은 이름의 계열이 한 화면에서 서로 다른 저장본(2년·10년)을 읽으면 결함이다 — 사건 구역은 **자기 목록**을 갖는다.

| 묶음 | 계열 | 읽는 길 | 움직임을 재는 방식 |
|---|---|---|---|
| ETF 종가 (X·Y 둘 다) | SPY·QQQ·TLT·GLD·UUP·DBC (+ Y에만 IEF·섹터 ETF 11개) — 모두 명세 D8의 고정 목록 | `readTimeseries("equity_close", 티커)` | 수익률(%) |
| 금리·기대인플레 (X만) | `DGS10`·`DGS2`·`T10Y3M`·`DFII10`·`T10YIE` | `readTimeseries("fred", id)` → `PointInTime`(다음 영업일) | 차이(bp) |
| 신용 스프레드 (X만) | `BAMLH0A0HYM2`·`BAMLC0A0CM` | 같음 — 이력 3년이라 '표본 부족'이 자주 나온다 | 차이(bp) |
| 변동성 (X만) | VIX | `StoreReader.readStored`(5년 스냅숏) — 수집을 깨우지 않음 | 수익률(%) |

- 화면 요청이 수집기를 깨우지 않는다(`store.read`를 쓰지 않는다). 저장본이 없으면 `available: false`와 사유.
- 계열의 끝 날이 10일 넘게 묵었으면(수집이 멈춘 계열) 계산하지 않고 `available: false`와 '이력이 멈춤'을 낸다 — 멈춘 이력으로 낸 표를 지금의 것처럼 보이지 않게.
- 가격은 배당을 반영한 수정 종가다. 지수 자체의 수익률이 아니라는 한계 문구를 붙인다(`TrackRecordService.LIMITS`와 같은 글).

### 4-2. 사건 판정 (gs-quant에서 배운 정의)

- 움직임 = X의 **1관측 전**(하루) 또는 **5관측 전**(한 주) 대비 변화. 가격 묶음은 수익률, 금리·스프레드 묶음은 차이.
- 방향 셋: 상승(움직임 ≥ 임계값) · 하락(움직임 ≤ −임계값) · 양쪽(|움직임| ≥ 임계값). 경계는 '이상'이다
  (`gs_quant/timeseries/_event_study/event_study_impact.py:213`).
- 서로 다른 사건이 **같은 진입일**로 모이면(Y의 휴장일이 끼거나 FRED의 발표 지연으로) 한 번만 센다 — 같은 수익률을 두 번 세지 않는다
  (같은 파일 `:231`이 맞춘 날짜의 중복을 지우는 것과 같은 뜻).

### 4-3. 임계값 — 정해 둔 목록에서만 고른다

자유 입력을 받지 않는다. 주소만으로 임의의 계산을 시키지 못하게 하고(QA-133의 교훈), 임계값을 조금씩 바꿔 가며 좋은 숫자를 찾는 일을 줄인다.

| 묶음 | 하루 | 한 주(5관측) |
|---|---|---|
| ETF 종가 | 1 · 2 · 3 · 5 % | 3 · 5 · 7 · 10 % |
| 금리·기대인플레 | 5 · 10 · 15 · 20 bp | 15 · 25 · 40 bp |
| 신용 스프레드 | 5 · 10 · 20 bp | 15 · 30 · 50 bp |
| VIX | 10 · 20 · 30 % | 20 · 40 · 60 % |

위 숫자는 **후보**다. 0단계에서 계열마다 사건 수를 세어 고친다 — 10년에 표본 20건을 넘는 값이 계열마다 둘 이상 남게. 어느 임계값으로도
20건을 못 넘는 계열(이력이 3년인 신용 스프레드가 그럴 수 있다)은 **1단계 목록에서 뺀다**. 고르면 늘 '표본 부족'만 나오는 선택지를 두지 않는다.

### 4-4. 진입일과 수익률 (우리 규칙 — gs-quant와 다르다)

- 사건을 **안 날** k: ETF·VIX는 사건일의 종가 시점(k = 사건일), FRED 일별은 다음 영업일(`PointInTime.Release.NEXT_BUSINESS_DAY`).
- 진입 = k **다음 날 이후** Y의 첫 거래일 종가. 청산 = 진입 기준일 + N주 이후 첫 거래일 종가. 계산은 지금의
  `ForwardReturns.forwardReturn(prices, k + 1일, weeks)` 그대로다(가장 가까운 거래일이 7일 넘게 떨어지면 null — QA-013).
- 기간은 1·4·13주. 아직 끝나지 않은 최근 사건은 표본에서 빠지고(null), 몇 건이 빠졌는지 따로 적는다.
- gs-quant의 기본값은 사건일**까지**의 수익률이다(원본 시험 `test_event_study.py:1605` — 사건일 값이 그날의 1일 수익률). 그 값은 '반응'이 아니라
  같은 날의 움직임이라 1단계에 넣지 않는다.

### 4-5. 표본과 비교 기준 (우리 규칙)

- 사건 수(`count`)와 **겹치지 않는 표본 수**(`independent` — 앞에서부터 기간이 겹치지 않게 골라 센 수, `RegimeBacktest.independent`와 같은 규칙)를 함께 낸다.
  gs-quant는 임계값을 넘은 날이 이어지면 매일을 따로 세고 겹치는 창도 그대로 둔다(원본 시험 `:1439`).
- `count < 20` 또는 `independent < 3`이면 평균·중앙값·상승 비율·최고·최저를 내지 않고(`null` → 화면 `—`) 표본 수만 낸다.
- 비교 기준 = 같은 기간에 **아무 날에나** 진입했을 때의 같은 통계(`CotExtremes.baseline`과 같은 방식). 초과 평균·초과 중앙값을 함께 낸다.
- 재현 기간(X·Y가 겹치는 구간의 처음·끝)과 가장 늦게 시작하는 계열을 한 줄로 적는다(`TrackRecordService.periodLimit`와 같은 글).

## 5. 구조

```
analytics.EventReaction (순수 계산, 저장소 없음)
   ↑ 쓰는 것: ForwardReturns(진입·수익률·요약) · PointInTime(안 날) · 겹치지 않는 표본 세기(공용으로 옮김)
feature.insight.EventReactionService (계열 목록·읽기·응답 조립)
   ↑ StoreRepository.readTimeseries · StoreReader.readStored
feature.insight.AnalyticsController (경로 둘) — 응답 캐시 read.ComputedCache
화면 /correlation — 새 구역 '크게 움직인 뒤'
```

- 수집기·스키마·데이터셋 이름은 바꾸지 않는다. 새 의존성 없음.
- `RegimeBacktest.independent`는 지금 국면 점(`Point`)에 묶여 있다. 공용 자리로 **옮기는 커밋**을 먼저 두고(동작 같음), 새 계산은 그 뒤 커밋에 둔다.

### 5-1. API (둘 다 회원 등급 — `AccessPolicy` 표에 넣는다)

| 경로 | 응답 |
|---|---|
| `GET /api/analytics/event-reaction/options` | `{events: [{id, label, group, unit, moveKind, thresholds: {1: […], 5: […]}, from, to}], responses: [{id, label, from, to}], horizonsWeeks: [1,4,13], minSamples, minIndependent}` |
| `GET /api/analytics/event-reaction?x=&y=&move=1\|5&direction=up\|down\|abs&threshold=` | `{available, message?, x, y, move, direction, threshold, evaluatedFrom, evaluatedTo, eventCount, pendingCount, cells: [{horizonWeeks, count, independent, sufficient, mean, median, winRate, best, worst, excessMean, excessMedian}], baseline: [같은 모양], recent: [{date, knownOn, move, returns: {1, 4, 13}}] (최근 20건), rule, limits}` |

- 목록에 없는 `x`·`y`·`move`·`direction`·`threshold`는 400(`InvalidRequestException`, 입력은 `Params.echo`로).
- `x`와 `y`가 같은 계열이어도 막지 않는다('SPY가 3% 빠진 뒤 SPY'는 뜻이 있는 질문이다).

### 5-2. 화면

- `/correlation`의 산점도 아래에 구역 하나. 머리에 "아래는 10년 누적 이력으로 계산합니다(위 상관 구역과 기간이 다릅니다)" 한 줄.
- 고르는 것 다섯: 사건 계열 · 반응 계열 · 움직임 기간(하루·한 주) · 방향(상승·하락·양쪽) · 크기(목록).
- 표 한 장: 행 = 1주·4주·13주, 열 = 표본('42건 · 독립 9') · 평균 · 중앙값 · 상승 비율 · 최고 · 최저 · 아무 때나 · 초과. 표본 부족인 줄은 `—`와 '표본 부족'.
  `/regime`의 `TrackRecordSection`과 같은 표·같은 읽는 법.
- 표 아래: 규칙 한 줄, 한계 문구(고정), 최근 사건 20건 목록(접힘).
- 응답 전 자리는 표의 높이를 미리 잡는다(QA-1042의 규칙 — 내용이 와도 아래가 밀리지 않게).
- 메뉴·경로는 늘리지 않는다(화면 수 58 그대로).

## 6. 시험

| 무엇 | 어디 |
|---|---|
| 사건 판정 — 방향 셋·경계 값. gs-quant 원본 시험 `test_event_study.py:1605`의 기대값을 옮겨 고정(100 → 120 → 119 → 121, 상승·임계값 10%면 사건은 둘째 날 하나) | `EventReactionTest` |
| 달력 맞춤은 원본과 **다르게** 고정한다 — 원본 시험 `:1515`의 '다음' 규칙은 반응 계열이 그날 거래하면 같은 날로 맞추지만, 우리는 안 날 **다음 날 이후** 첫 거래일이다. 같은 진입일은 한 번만 | `EventReactionTest` |
| 우리 규칙 — 진입은 안 날 다음 거래일, FRED는 하루 늦게, 끝나지 않은 사건은 빠짐, 겹치지 않는 표본, 표본 부족이면 null, 비교 기준·초과 | `EventReactionTest` |
| 옮긴 `independent`가 국면 성과와 같은 값을 냄 | `RegimeBacktestTest`(그대로 통과) |
| 서비스 — 목록 밖 입력 400, 저장본 없음, 이력이 멈춘 계열, 수집을 깨우지 않음(읽기 길 단언) | `EventReactionServiceTest` |
| 사건 구역의 ETF가 수집기의 고정 목록(`PAPER_ETFS`)에 들어 있음 — 수집기 파일을 읽어 대조(`DatasetsParityTest`와 같은 방식) | 새 대조 시험 |
| 경로·등급·문서 대조 | `AccessPolicyTest` · `RouteInventoryTest` · `endpoints.test.ts` · `docs/API.md` |
| 패키지 규칙 | `ArchitectureRulesTest` |
| 화면 — 고르기·표·표본 부족·실패·응답 전 자리 | 화면 시험, `make smoke`(구역 단언 추가), `ui-audit.js` 390·1024·1440 |

## 7. 단계

| 단계 | 내용 | 끝나는 기준 |
|---|---|---|
| 0 | 운영 DB 기간 확인(통계 조회만 — 계열마다 처음 날·끝 날·점 수) · QA 스택에서 임계값마다 사건 수 세기 → §4-1 계열 목록과 §4-3 임계값 목록 확정 | 남긴 계열마다 표본 20건을 넘는 임계값이 둘 이상, 못 채운 계열은 목록에서 뺌(뺀 것과 이유를 ADR에) |
| 1 | 옮기는 커밋(`independent` 공용화) → `EventReaction` + 시험 | `make test-backend` |
| 2 | 서비스·경로 둘·등급·`docs/API.md`·ADR | 경로·등급·문서 대조 시험 |
| 3 | 화면 구역 | 화면 시험 · `make smoke` · 화면 감사 · 밀림 0 |
| 4 | main 반영 · CI 6개 · Vultr 배포(권하는 창) · 운영 확인 — 경로 둘을 한 번씩, 백엔드 ERROR 0 | 보고 |

모든 커밋이 `make test`를 통과한다. 서버 코드(백엔드·화면)가 바뀌므로 4단계에 배포가 있다.

## 8. 하지 않는 것과 이유

| 항목 | 이유 |
|---|---|
| 발표일(CPI·고용·FOMC·실적) 사건 | 과거 발표일 이력이 저장돼 있지 않다. 수집부터 정해야 해서 따로 다룬다 |
| 사건 당일 반응 · 전후 평균 경로 | 미국·한국처럼 날짜가 엇갈리는 쌍에서 '같은 날'이 틀린 뜻이 된다. 2단계 |
| 자유 임계값 · 시점 백분위 임계값 | §4-3. 백분위 방식은 결정 D-1의 다른 안 |
| 모의 매매 패킷·규칙에 넣기 | 실험 조건 변경(ADR 0018) — 따로 결정 |
| gs-quant 코드 옮기기 | 계산 층이 Java라 그대로 쓸 수 없고, 채택 문서의 원칙(정의만 읽고 우리 층에 다시 쓴다)을 따른다. 결정 D-4 |

## 8-1. 위험

| 위험 | 대비 |
|---|---|
| `equity_close`는 모의 매매 유니버스를 위해 받는 시계열이다 — 명세 D8의 고정 목록이 바뀌면 사건 구역의 계열이 조용히 멈춘다 | 고정 목록의 ETF만 쓰고, 대조 시험(§6)과 '이력이 멈춤' 판정(§4-1)을 둔다. 읽는 쪽 표(`docs/DATA_SOURCES.md`)에 이 화면을 적는다 |
| 임계값·계열을 바꿔 가며 좋아 보이는 숫자를 고르게 됨 | 정해 둔 목록, 표본 기준, 비교 기준과 초과 값을 늘 함께 보임, 한계 문구 고정 |
| 로컬 DB와 운영 DB의 기간이 다름 | 0단계에서 운영을 먼저 확인 |
| 다른 세션이 ADR 번호·`AnalyticsController`를 먼저 씀 | 구현을 시작할 때 main을 다시 받아 번호와 충돌을 확인 |

## 9. 정해 주실 것 (괄호 안이 기본값)

| | 결정 | 기본값 | 다른 안 |
|---|---|---|---|
| D-1 | 임계값 방식 | 묶음마다 정해 둔 절댓값 목록(§4-3) — "2% 넘게 빠진 날"처럼 읽기 쉽다 | 시점 백분위(그 시점까지 최근 1년 움직임 크기의 상위 5%) — 단위를 타지 않지만 뜻이 덜 바로 읽힌다 |
| D-2 | 등급 | 회원(상관 분석과 같음) | 무료는 SPY 반응만(국면 성과와 같은 잠금) |
| D-3 | 자리 | `/correlation`의 새 구역 | 새 화면(메뉴·연기 시험 화면 수가 늘어남) |
| D-4 | 코드 | 새로 쓴다 — 출처는 ADR과 클래스 설명에 경로:줄로 | 줄 단위로 옮긴다 — Apache-2.0 사본·NOTICE 고지·파일 머리 출처가 필요하고 채택 문서의 원칙을 고친다 |
| D-5 | 배포 | 4단계 끝에 권하는 창에서 한 번 | — |
