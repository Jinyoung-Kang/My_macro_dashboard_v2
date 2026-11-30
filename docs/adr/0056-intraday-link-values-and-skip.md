# 0056. 정기 결정 → 장중 판단 고리: 장중 패킷의 값 채우기(`intradayValues`)와 달라진 것이 없으면 부르지 않기(`intradaySkipUnchanged`) — 두 스위치 모두 기본 꺼짐

- 상태: 채택 (2026-11-30, 사용자 승인 — 계획의 결정 D-1~D-5 모두 기본값). 계획과 단계별 진행: [장중 판단 고리 계획](../specs/2026-11-30-intraday-link.md)
- 바꾸는 결정(B를 켤 때만): [ADR 0031](0031-open-offset-window-intraday-budget.md)의 '세션당 최소 1회'(2026-11-06)와 [ADR 0039](0039-fixed-intraday-preopen-briefing.md)의
  '고정 두 시각'(2026-11-13) — 켜면 두 약속이 '달라진 것이 있을 때만'으로 바뀝니다. A는 어느 결정도 바꾸지 않습니다([ADR 0038](0038-decision-continuity.md) 결정 6의 고리를 채움).
- 함께 보는 결정: [ADR 0018](0018-paper-trading-guardrails.md)(실험 조건 — 켠 날을 끝 절에), [ADR 0027](0027-free-fill-timing.md)(장중 판단), [ADR 0051](0051-review-attribution-and-errors.md)(스위치 모양을 따름).

## 배경

판단 이어받기(ADR 0038)는 정기 결정이 적어 둔 조건을 그 세션의 장중 판단이 코드가 매긴 충족 여부와 함께 다시 보게 합니다. 그런데 장중 패킷의 값 표가 모자라
조건이 '평가 불가'로 남고, 장중 판단은 "[확인 필요]"만 적고 KEEP으로 끝났습니다(계획 §2).

## 단계 0 — 운영 읽기(2026-11-30, 읽기 전용 질의, 건수와 모양만 적음)

| 본 것(2026-11-02 이후 4주) | 결과 |
|---|---|
| 장중 판단 호출 | 151건 — 형식 오류 1건 말고 모두 KEEP, 주문 0. 계획 행 출처: 고정·보장(GUARANTEE) 82 · 사건(EVENT) 61 · 판단 예약(NEXT) 6 · 결정 예약(RESERVED) 2. 고정·보장 행 가운데 사건이 붙은 것 2 |
| 장중 패킷의 조건 상태 | 미국 평가 불가는 `hyOas`뿐(계좌1 27·계좌2 40). 한국은 `kospiForeignNet5`·`kospiForeignNet20`·`kospiForeignNet`·`usdkrw`가 평가 불가(계좌1 107·계좌2 70)이고, 감시 밖 종목의 가격 조건도 평가 불가(계좌1 12·계좌2 6) |
| 결정이 쓴 조건 이름 | 미국 `us10y`·`brent`·`sp500`·`hyOas` + 종목 조건, 한국 `kospiForeignNet5`·`069500`·`usdkrw` + 종목 조건 |
| 사건 뉴스 섹션(`3d_events`) | 고정·보장 82건 가운데 **빈 목록 7건**, 섹션 없음 2건 — 나머지는 제목이 걸려 있었음 |
| 호출 한 번의 크기 | 캐시를 거치지 않은 입력 약 1만~1.8만 토큰, **캐시 쓰기 약 5만·캐시 읽기 0**, 출력 약 560~600 — 캐시 쓰기는 보고만 하고 이 ADR에서 고치지 않음 |
| 수집 | `macro_collected` 5분마다(하루 종일), `toss_market_flows`·`fx_history` 한 시간마다 |
| 원/달러 카드(`macro.collected`의 `usdkrw`) | Yahoo `KRW=X` — 결정 패킷의 환율 일봉(`fx_history`)과 같은 종목(수집기가 카드의 티커를 그대로 씀). 카드에 시세 시각(`lastTs`)·상태·`isStale`이 있음. **한국 장중에 새 값**: 2026-11-30 09:20·09:32 KST 두 번 읽음 — 상태 ok, 값과 카드 시각이 함께 바뀜(09:18 → 09:28 KST, 5분마다 수집) |
| 시장 수급 저장본 | 날짜별 기록(날짜·`updatedAt`) — 장중에는 그날 날짜의 부분 기록이 쌓임(11-30 09:16 갱신 확인). 장중 부분 기록은 쓰지 않기로 함(결정 2) |

## 결정

1. **스위치 넷, 모두 기본 꺼짐, 시장별로 따로.** A = `intradayValues`·`kr.intradayValues`, B = `intradaySkipUnchanged`·`kr.intradaySkipUnchanged`.
   - A는 판단 이어받기(`continuity`·`kr.continuity`)를 켠 계좌에만, B는 A가 드는 계좌에만 듭니다. 앞 스위치 없이 켠 값은 **무시**합니다(거절하지 않음 —
     ADR 0051 `reviewErrors`와 같은 모양. 설정 화면의 설명에 적음).
   - 끄면 프롬프트·스키마·패킷이 이 키가 생기기 전과 바이트까지 같습니다. **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받습니다**(B는 앞선 결정 둘을 고치므로 A를 켠 뒤 기록을 보고 따로 승인 — 결정 D-1).
2. **A — 값 채우기**(`IntradayValues`). 새로 수집하지 않고 두 곳에서만 채웁니다.
   - **장중 값**(`INTRADAY`): 미국은 지금 그대로(매크로 카드 + 시세), 한국은 시세 + 매크로 카드 저장본의 `usdkrw`(수집 요청 없는 읽기 — 상태 ok·이어받은 값 아님·카드 시각의 날짜가
     그 세션·저장본이 조립 전 15분 안일 때만). `jpykrw`는 카드(TradingView)와 일봉(Yahoo)의 출처가 달라 쓰지 않습니다.
   - **결정 때 값**(`DECISION`): 장중에 바뀌지 않는 하루 한 번 값만, **정해 둔 이름**을 그 세션 결정 패킷에서 — 미국 `hyOas`, 한국 시장별 외국인 순매수
     `kospiForeignNet`·`5`·`20`(코스닥도 같은 꼴). 장중 부분 수급은 조건의 뜻(전날까지의 확정 합)을 바꾸므로 쓰지 않습니다(결정 D-5).
   - **종목 가격·환율 수준은 결정 때 값으로 채우지 않습니다.** 지난 종가로 매긴 '미충족'은 지금 확인한 것처럼 보이기 때문입니다 — 장중 값이 없으면 지금처럼 평가 불가
     (한국 감시 밖 종목 조건 12·6건은 그대로 남음).
   - 패킷: 조건 줄(`3c_carried.conditions[]`)·보유 행 `checks`·`met`마다 `valueFrom`(평가 불가면 null), `1_basis.intradayValues` = 1, `3c_carried`의 설명 한 줄
     (`valueFrom`의 뜻과 "DECISION인 조건은 이 판단에서 새로 확인된 것이 아니다" — 판단 기준은 적지 않음), 출처 `3c_carried.values`(카드 저장본 수집 시각·카드 시각 글자 그대로·
     결정 번호·결정 때 값 이름). 한국 장중 패킷에 매크로 섹션을 통째로 더하지 않습니다. 응답 스키마는 그대로입니다.
3. **B — 달라진 것이 없으면 부르지 않기**(`IntradaySkip`).
   - **들 자리**: 고정 시각·보장 행(출처 `GUARANTEE`, 수동 아님, **사건이 붙지 않음**). 사건 행·사건이 붙은 행·운영자 당김·판단 예약은 늘 부릅니다.
   - **판정은 보낼 패킷 그것으로**(따로 계산하지 않음), 하나라도 어긋나면 부름: ① 장중 값으로 매긴 조건의 상태가 그 세션 결정 패킷의 값(매크로 + `8_prices` 종가)으로 매긴 상태와 같음
     (결정 패킷에서 그 값을 찾지 못하면 부름 — 결정 때 값으로 매긴 줄은 정의상 같음) ② 평가 불가 없음 ③ 기준 시각 전 대기 주문 없음(패킷의 대기 주문 상태 그대로)
     ④ 사건 뉴스 `items`가 빈 목록(섹션이 없거나 `items`가 없으면 — 꺼짐·읽기 실패·수집 공백 — 모름으로 보고 부름) ⑤ 하루 상한 없음(결정 D-3 — 하루 전부 건너뛸 수 있음).
     판정이 예외로 끝나면 부릅니다.
   - **기록**: 건너뛴 행은 SKIPPED·사유 `NO_CHANGE — 조건 n개가 결정 때와 같음(…)`. 모델을 부르지 않아 결정 행이 없고 호출 번호도 쓰지 않습니다. 보장 규칙은 이 행을
     부른 판단으로 세고(같은 세션에 보장 행을 다시 넣지 않음), 고정 판은 그 시각을 채운 것으로 셉니다. 그 뒤 사건이 오면 사건 행은 그대로 들어갑니다.
     화면은 사유 이름을 보이고, 알림은 결정 행 기준이라 나가지 않습니다.
   - **켜기 전 기록**: A만 켠 판(B 꺼짐)은 부르되 판정을 작업 기록에 남깁니다(`건너뛰기 판정 건너뛸 수 있음(n개 그대로)`·`부름(까닭)`) — 계획 단계 5의 2주 집계 재료. 패킷에는 넣지 않습니다.
   - **주간 복기**: 결정 줄에 `intradaySkipped`(그 결정의 건너뛴 수)를 1 이상일 때만 싣습니다 — 입력 판은 그대로(B를 끈 판의 복기 입력은 바이트까지 같음). 복기는 주문을 바꾸지 않습니다.
4. **두 스위치 모두 꺼진 채 배포**(결정 D-4 — B도 같은 배포). 켜는 날은 계획 §9의 안을 따르되 '실험 조건을 한 날 한 번'을 지킵니다.

## 하지 않는 것

장중 새 수집(수급의 장중 집계 등), 장중 판단의 판단 기준(조건 충족 시 매수 등 — 프레임 제안으로), 규칙 계좌·검증기·장부·스탑·실제 매매, 응답 스키마·호출 상한·effort, 캐시 쓰기 비용.

## 결과

- 지키는 시험: `IntradayValuesTest`(스위치 — 이어받기 없이 켠 값은 무시, 한국 카드 문지기, 결정 때 값 허용 목록) · `CheckpointPacketTest.intradayValuesPacket`·`KrIntradayContinuityPacketTest.goldenKrIntradayValues`
  (켠 판 고정본 `packet-us-ft-intraday-minute-values.json`·`packet-kr-ft-intraday-values.json` — 더한 것을 빼면 이어받기만 켠 패킷과 같음) · `KrIntradayContinuityPacketTest.goldenKrIntradayContinuity`
  (이 기능 전의 한국 이어받기 고정본 `packet-kr-ft-intraday-continuity.json` — 끈 판이 바이트 그대로) · `PaperIntradayJobTest.intradayValuesFollowTheSettingsRow`·`KrStartTest.krIntradayValuesFollowTheSettingsRow`
  (작업 연결, 한국 카드는 수집 요청 없는 읽기) · `IntradaySkipTest`(판정 경계·실제 한국 패킷·들 자리) · `CheckpointPacketTest.skipVerdictOnTheRealPacket` ·
  `PaperIntradayJobTest.skipsAQuietGuaranteeRow`·`recordsTheVerdictWhenTheSwitchIsOff`·`callsWhenSomethingHappened` · `KrStartTest.krSkipsAQuietFixedRow` ·
  `IntradaySchedulerTest.noChangeSkipFillsTheSlot` · `IntradayEventsTest.eventsStillComeAfterANoChangeSkip` · `ReviewServiceTest.skippedIntradayJudgmentsAreCounted` ·
  `PaperStoreDbTest.skippedIntradayPlansCountsByDecision`. 끈 판의 기존 고정본(결정·장중·복기·프롬프트)은 고치지 않고 통과합니다.
