# 실제 매매 스탑 매도의 남은 틈 넷 — 원인과 고치는 방법 (승인 전)

- 작성: 2026-12-24 · 상태: **승인 전(저장소 코드·주문·설정은 바꾸지 않음)** · 줄 번호는 커밋 `5d36bee7a` 기준
- 서버 기록: 같은 날 저녁에 §5·§6의 SQL을 한 번 돌렸다(건수와 초만). 결과는 §5·§6에 있다. 스탑이 낸 매도의 덜 체결(§2의 끝)은 QA-1153으로 적었다.
- 대상: QA-1145의 주문 쪽, QA-1147, QA-1148, QA-1149([결함 목록](../qa/2026-12-23-defects.md)), QA-1153([결함 목록](../qa/2026-12-24-defects.md)). U-2(미체결 매수와 토스의 주문 가능 금액)도 함께 본다.
- 관련 결정: [ADR 0028](../adr/0028-real-trade-mirror.md)(실제 매매) · [ADR 0032](../adr/0032-paper-intraday-stop-watch.md)(장중 스탑 감시) · [ADR 0033](../adr/0033-real-isa-open-offset-and-stops.md)(스탑 매도) · [명세 §13.2](2026-11-06-real-trade-mirror.md)
- 확인 방법: **[장면]** = 임시 사본에서 합성 값으로 `RealTradeJobDbTest`에 장면을 넣어 돌림. **[코드]** = 읽기만 함. **[가정]** = 토스의 동작이라 확인하지 못함.
  장면은 결과를 보인 것이고, 왜 그렇게 되는지는 코드를 읽어 적었다. 시험은 JDK 25에서만 돌렸다.

## 1. 한눈에

| 번호 | 지금 일어나는 일 | 지금 알림 | 권장 |
|---|---|---|---|
| QA-1145 | 매수가 3분 창 안에 안 끝나면 그날 못 팖 | 있음(놓침) | 주문은 보류 |
| QA-1147 | 매수가 토스 목록이나 보유에 아직 안 보이면 스탑을 그날 닫음 | ①②③⑤ 있음, ④ 없음 | ④는 알림 추가, 주문은 승인 뒤 |
| QA-1148 | 걸려 있는 매도가 있으면 스탑을 그날 닫음. 그 매도가 취소돼도 다시 안 팖 | **없음** | 알림 추가, 주문은 승인 뒤 |
| QA-1149 | 체결 뒤 보유가 늦게 바뀌면 같은 수량을 또 팖 | '보냄'이 두 번 | 기록 확인 → 안전장치(승인 뒤) |
| QA-1153 | 스탑이 **스스로 낸** 매도가 체결되지 않거나 취소돼도 '보냄 1'만 알림 | 사실상 없음 | 알림 추가 |

권장 순서는 **알림만 고치기 → 쌓인 기록 읽기 → 두 번 팔지 않는 안전장치 → 창 안에서 다시 보기**다. 뒤의 둘은 실제 주문이 바뀌므로 따로 승인받는다.
순서를 바꾸면 안 되는 까닭: 스탑을 창 안에서 다시 볼수록, 늦은 보유를 보고 두 번 팔 기회(QA-1149)도 늘어난다.

## 2. 지금 일어나는 순서

공통: 정기 작업은 10초마다 돌고, 한 주기 안에서 주문 추적 → 묶음(맞추기) → 스탑 매도 순서로 한다(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java:394`). 스탑 창은 기준 시각(개장 10분 뒤보다 이르면 그때)부터 3분이다(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradePlanner.java:1071`).
스탑은 매번 보유·미체결 목록을 새로 읽고 `차이 = 0 − 보유 − 미체결 매수 + 미체결 매도`를 센다. **차이가 1주 미만이면 '이 기능의 주문이 진행 중인가'를 보기 전에 끝난다**(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradePlanner.java:541` `decide`).
건너뜀 사유가 없는 빈 계획이 되고, `backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java:1744` `mirrorOrders`는 그 스탑을 `handledRoots`에 넣어 그날 다시 보지 않는다.
명세 §13.2의 "이 기능의 주문이 진행 중이면 다음 주기로 미룬다"는 차이가 1주 이상일 때만 지켜진다.

### QA-1145 — 매수가 걸린 종목 [장면: 기존 시험 `qa1145StopWindowEndsWhileTheBuyIsUnfilled`]
1. 이 기능의 매수가 미체결이고 토스 목록에 보인다. 차이가 음수라 '매도'가 되지만, 진행 중 주문이 있어 `own-pending`으로 미룬다.
2. 10초마다 다시 본다. 3분 안에 매수가 끝나면 그 보유를 판다.
3. 끝나지 않으면 창이 닫히고 놓침 1을 알린다. 그 뒤 체결된 몫은 그날 팔지 않는다.
4. 일부만 체결된 때도 같다 — 7주를 들고 13주가 미체결이면 7주도 팔지 않는다 **[장면]**.

### QA-1147 — 매수가 안 보이는 종목 [장면: 기존 시험 `qa1145StopClosedInsideTheWindow…`]
보유 0, 미체결 0으로 보여 차이가 0이 되고 첫 주기에 닫힌다. 안 보이는 까닭은 다섯이다: ① 전송 결과를 모름 ② 접수 직후라 목록에 없음 ③ 보유를 읽고 목록을 읽는 사이에 체결됨
④ 체결로 적혔는데 보유가 늦음 **[가정]** ⑤ 시세를 못 읽음(`price-missing`은 다시 보는 사유가 아님). ①②③⑤는 놓침을 알리고, **④는 매수 행이 이미 끝나 알림도 없다** [장면].

### QA-1148 — 걸려 있는 매도가 있는 종목 [장면]
1. 보유 100, 걸린 매도 100 → 차이 0 → 첫 주기에 닫힌다. 걸린 매도는 앱의 지정가일 수도, **이 기능의 묶음 매도**일 수도 있다.
2. 그 매도가 창 안에서 취소돼도 다시 보지 않는다. 묶음 마무리도 스탑 종목을 빼므로(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java:1621` `mirrorTouched`) 그날 파는 길이 없다 **[코드]**.
3. 장면 결과: 주문은 묶음 매도 하나뿐이고 `STOP_SELL` 이벤트가 없다. 장중 요약도 놓침 0이라 다른 일이 없던 날에는 오지 않는다.
4. 같은 처지에서 백엔드를 다시 띄우면 '놓침 1'이 온다 — 닫았다는 표시가 메모리에만 있어서다. 토스 목록에 묶음 매도가 **안 보이면** 오히려 닫지 않고 계속 본다.

### QA-1149 — 보유가 늦게 바뀌는 때 [장면. 늦는다는 전제는 가정]
1. 스탑이 100주를 팔고, 다음 주기의 추적이 전량 체결로 적는다.
2. 같은 주기에 보유를 다시 읽는다. 옛 값(100주)이면 '상한에 잘린 나머지'로 보고 시도 2로 100주를 또 낸다(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java:1996` `stopAttempt`). 스탑의 시도 2에는 남은 수량 제한이 없다.
3. 수집기의 전송 전 검사(`collector/app/services/toss_trade.py:1017`)도 보유나 매도 가능 수량을 보지 않는다.

같은 전제에서 생기는 다른 길도 장면으로 확인했다.
- 묶음이 판 종목을 스탑이 시도 1로 또 판다. 날의 종류와 상관없다.
- **시가 맞추기 날에만**: 08:50 주문이 체결된 뒤 09:00:30 마무리가 같은 수량을 또 팔거나 또 산다. 시각 맞추기 날(09:10)은 묶음 주문이 곧 마무리의 시도 1이라, 전량 체결되면 그 종목이 닫혀 이 길이 없다 **[코드]**.
- 매도 가능 수량만 0으로 바뀌었으면 팔지 않지만 '막힘 1'을 잘못 알린다.
- 토스가 두 번째 매도를 거절하고 스탑이 셋이면 같은 오류 3번이 되어 **실제 매매 전체가 멈춘다**(`repeated-error`). 거절 코드는 가정한 값이다.

### QA-1153 — 스탑이 낸 매도가 체결되지 않은 때 [장면]
- 창이 끝날 때 이미 낸 주문이 있으면 아무 판정도 하지 않는다. 미체결, 창 뒤 취소, 100주 가운데 40주만 체결 모두 알림은 '보냄 1'뿐이다.
- 15:19:30 뒤 장중 요약이 '접수 1 · 체결 0'을 보이고, 일부만 체결된 날은 '체결 1'로 보인다. 몇 시간 뒤라 손으로 팔 때를 놓친다.
- 창 안에서 취소됐고 체결 수량이 적혀 있으면 시도 2가 나간다(정상).

## 3. 알림만 고치는 안 (권장)

### 무엇을 넣나
| | 조건 | 알림 |
|---|---|---|
| N1 | 스탑을 **주문 없이 닫았고 아직 알리지 않았음** → 창이 끝나면 보유를 한 번 다시 읽어 1주 이상 남았을 때 | 놓침 1(지금 글 그대로) |
| N2 | 창이 끝났고, 스탑의 마지막 주문을 토스가 받았는데(또는 결과 모름) 전량 체결이 아니고, 보유가 1주 이상 남았을 때 | `덜 체결 1`(0이면 글에 안 나옴) |

N1은 '걸린 매도가 있었나'를 따지지 않고 결과(보유가 남았나)만 본다. 그래서 QA-1148과 QA-1147 ④를 함께 잡는다. 다시 띄운 뒤에 이미 하던 판정을 띄우지 않은 날에도 하는 셈이다.

### 어디에 넣나
1. `DayState`에 뿌리 집합 둘: 다시 볼 것(`stopRecheck`), N2 판정을 마친 것(`stopEndChecked`).
2. `mirrorOrders`의 '주문 없는 계획' 갈래: 막힘·놓침으로 세지 않은 스탑이고 낸 주문이 없으면 `stopRecheck`에 넣는다. **`handledRoots`에 넣는 것은 지금 그대로다.**
3. `mirrorOrders`의 '창이 끝남' 갈래 맨 앞: N1·N2 대상이면 보유를 본다. 한 주기에 한 번 읽는 값(`EndedStops`)을 함께 쓴다.
4. `runMirror`의 근거에 `unfilled`(0이면 칸 없음), `RealTradeNotices`의 글에 ` · 덜 체결 n`. '결과 모름'을 있을 때만 붙이는 선례와 같다.

### 지킬 것
- **보유를 못 읽으면 판정하지 않고 다시 본다.** 지금의 대체 판정(오늘 매도 행이 있나)은 앱에서 판 것을 몰라 거짓 놓침을 만든다. 다시 읽는 간격은 30초로 둔다(시제품은 10초마다라 고쳐야 함).
- 한 번 판정하면 집합에서 뺀다. 빼지 않으면 장 끝까지 10초마다 토스를 읽는다.
- 센 뿌리를 `stopMissCounted`와 이벤트의 `roots`에 넣는다. 다시 띄워도 두 번 알리지 않는다.
- 종목·수량·금액은 알림과 근거에 넣지 않는다.

### 기존 알림과 겹치나
- 막힘과 QA-1145의 놓침으로 센 뿌리는 `stopMissCounted`에 있어 다시 세지 않는다.
- N1은 창 요약의 놓침에도 든다. 다른 일이 없던 날에는 즉시 알림과 요약 두 통이 간다(QA-1145와 같은 방식).
- N2는 앞서 간 '보냄 1' 뒤의 새 소식이다. 요약의 '접수·체결' 칸은 바꾸지 않는다.

### 필요 없던 알림이 되는 장면
- 앱의 지정가 매도가 창이 끝난 뒤에 체결된 날, 사용자가 일부러 그 매도를 취소한 날.
- 창 안에서 앱으로 다 판 뒤 다시 산 날.
- 스탑이 낸 주문이 3분을 넘겨 체결된 날(N2). 알린 때에는 사실이다.
- 토스의 보유 반영이 창 끝까지 늦은 날 **[가정]**. N2는 전량 체결된 주문을 빼서 이 경우를 줄인다.

### 못 잡는 것
- 창이 끝난 뒤에 생긴 보유(뒤늦게 체결된 매수). 매수 행이 끝나지 않은 채였다면 QA-1145가 이미 알린다.
- 1건 상한에 두 번 잘린 나머지. ADR 0033이 받아들인 한계다.
- 멈춤·끄기로 스탑 매도 자체가 돌지 않는 동안. 그때는 멈춤 알림이 간다.

### 시제품 결과
임시 사본에 넣어 본 결과, 장면 20여 개에서 **보낸 주문은 앞뒤가 모두 같았고** 알림만 늘었다: 앱 매도 취소, 묶음 매도 취소, 보유가 늦은 매수는 놓침 1, 스스로 낸 매도의 미체결·취소·일부 체결은 덜 체결 1.
앱 매도가 창 안에서 정상 체결된 날과 보유를 못 읽은 주기에는 알림이 없었다. 기존 시험(`RealTradeJobDbTest`·`RealTradePlannerTest`·`RealTradeNoticesTest`)은 고치지 않고 통과했다(보류 중인 QA-1136 시험 둘은 건너뜀).
시제품은 근거를 얻으려고 만든 것이라 그대로 올리지 않는다 — 다시 읽는 간격, 주석, 재현 시험이 빠져 있다.
비용은 주문 없이 닫은 스탑이 있는 날마다 토스 사전 조회 한 번이다(장면에서 1회 → 2회).

## 4. 주문을 바꾸는 안 (모두 승인 필요)

| 안 | 고치는 것 | 하는 일 | 두 번 팔 위험 |
|---|---|---|---|
| O1 | QA-1149 | 보유가 줄어든 것을 확인하기 전에는 또 팔지 않음 | **줄어듦** |
| O2 | QA-1147 | 이 기능의 매수가 안 끝났거나 시세를 못 읽었으면 닫지 않고 창 안에서 다시 봄 | O1 없이는 조금 늘어남 |
| O3 | QA-1148 | 걸린 매도에 기대어 닫지 않고 창 안에서 다시 봄 | O1 없이는 **늘어남** |
| O4 | QA-1145 | 스탑이 오면 이 기능의 미체결 매수를 취소하고, 끝난 것을 확인한 뒤 체결된 몫을 팖 | 취소와 체결이 엇갈림 |

### O1 — 먼저 할 안전장치
- 매도를 낼 때 읽은 보유를 종목별로 메모리에 둔다. 그 종목에서 오늘 이 기능의 매도가 체결됐으면 `있어야 할 보유 = 낼 때 보유 − 체결 수량`을 센다.
- 지금 보유가 그보다 많으면 `holding-lag`로 미루고 다음 주기에 다시 본다. 창이 끝나면 알린다. 그보다 많지 않을 때만 판다.
- 다시 띄워 '낼 때 보유'를 모르면 시도 2를 내지 않고 알린다. 덜 파는 쪽으로 틀린다.
- 범위는 **스탑 매도까지만** 한다(시도 2, 묶음이 판 종목의 스탑 시도 1). ADR 0033 덧붙임으로 끝난다.
- 시가 맞추기 뒤 마무리는 따로 정한다. 그 길에 건너뜀 사유를 더하면 회전율 예외의 '빠진 종목' 세기(`backend/src/test/java/com/macrodash/feature/realtrade/RealTradeRebalanceTest.java:465`가 사유를 고정)에 닿을 수 있고, 그것은 다른 결정이다.
- 앱에서 판 몫은 '낼 때 보유'가 없다. O3까지 하려면 이미 읽고 있는 오늘 주문 목록에서 그 종목의 앱 매도 체결을 함께 본다.
- 잃는 것: 그사이 앱에서 같은 종목을 샀으면 그 몫만큼 덜 팔고 알린다.

### O2·O3 — 창 안에서 다시 보기
- `handledRoots`에 넣는 조건만 바꾼다. 창(3분)·시도 2회·수량 계산은 그대로다. 앱 주문은 취소하지 않는다.
- 바뀌는 기존 시험: 창 안에서 바로 놓침을 세는 `qa1145StopClosedInsideTheWindowWhileTheBuyIsUnfinished`·`qa1145StopClosedForAMissingPriceWhileTheBuyIsUnfilled`·`qa1145MissInsideTheWindowDoesNotStopOtherOrders`가 '창이 끝날 때 놓침'으로 바뀔 것으로 본다(읽고 짐작한 것 — 돌려 보지 않음).
  지켜야 할 시험: `batchAndStopDoNotOversell`·`stopSecondAttemptAfterCappedFill`·`qa303FlatStopIsNotBlocked`.

### O4 — 지금은 권하지 않음
- 취소를 보낸 사이에 체결될 수 있어, 종료가 확인되기 전에는 팔 수 없다. 결과를 모르는 매수는 주문 번호가 없어 취소할 수도 없고, 같은 키로 다시 보내는 길이 살아 있다.
- 3분 창 안에 취소·확인·매도가 다 들어가지 않을 수 있어 창을 늘리는 결정까지 딸려 온다.
- 남은 보유는 다음 거래일 맞추기가 판다. 먼저 실제로 며칠이나 있었는지를 세는 편이 낫다(§6의 '30초 넘게 미체결' 건수).

### 승인과 결정 기록
| 무엇 | 기록 | 사용자 승인 |
|---|---|---|
| N1·N2(알림만) | ADR 0033 덧붙임(QA-1145가 선례) | 필요 — 주문은 그대로 |
| O1·O2·O3 | ADR 0033 덧붙임(O1을 마무리까지 넓히면 ADR 0028의 새 결정) | **필요 — 실제 주문이 바뀜** |
| O4, 창 3분·시도 2회를 늘리기 | **새 ADR**(취소를 매매 규칙으로 처음 씀, DB의 시도 제한도 바뀜) | **필요** |

"권장안대로 진행"이라는 말만으로 O1~O4를 시작하지 않는다. QA-1145 때도 주문은 두고 알림만 승인받았다.

## 5. QA-1149를 쌓인 기록으로 확인하기

**2026-12-24 저녁의 결과**: 전량 체결된 스탑 매도(시도 1)가 모두 '바로 반영'이고 '늦음 의심'은 없다. 토스의 체결 시각에서 우리가 적은 시각까지는 한 주기(10초) 남짓이다.
시가 맞추기와 묶음 뒤 스탑은 견줄 행이 없었다. 그래서 O1~O3은 급하지 않다고 본다. 다만 표본이 적어 '늦지 않는다'고 말할 수는 없다(건수는 실제 매매 자료라 공개 저장소에 적지 않는다).

**직접은 안 되고, 간접으로는 된다.** 읽은 보유 수량은 어느 표에도 남지 않는다. `real_trade_valuation`은 시장마다 한 행을 덮어쓴다(`db/migrations/V29__real_trade_valuation.sql`).
대신 보유가 늦었다면 코드가 **주문을 하나 더 냈을 것**이고, 그 행은 남는다.

- 스탑 시도 1이 전량 체결로 창 안에 적혔으면 같은 주기에 보유를 다시 읽는다. 시도 2도 막힘도 없으면 '그때 이미 반영됨'이다.
- 시도 2가 거절되거나 0주로 끝났거나, 막힘으로 셌으면 '늦음 의심'이다. 나가지 않은 시도는 '모름'이다. 시도 2가 체결됐으면 팔 것이 정말 남았던 것이다.
- 시가 맞추기가 전량 체결됐는데 마무리가 같은 방향·같은 수량을 또 냈으면 '늦음 의심'이다.

읽기 전용이고 종목·금액·수량·본문을 출력하지 않는다. 시각 차이는 초로만 낸다. 합성 행으로 판정 아홉 가지를 확인한 뒤 운영 DB에서 한 번 돌렸다.

```sql
BEGIN READ ONLY;
WITH kr AS (
    SELECT id, session, purpose, batch_id, paper_order_id, paper_root_order_id AS root, symbol, side, quantity, attempt,
           created_at, updated_at, filled_at, COALESCE(filled_quantity, 0) AS filled,
           (terminal AND toss_order_id IS NOT NULL AND filled_quantity >= quantity) AS full_fill,
           (terminal AND COALESCE(filled_quantity, 0) = 0 AND (toss_order_id IS NOT NULL OR send_outcome = 'REJECTED')) AS refused,
           (session + time '09:00') AT TIME ZONE 'Asia/Seoul' AS nine
    FROM real_trade_orders WHERE market = 'KR'
), stop1 AS (          -- 가) 스탑 매도의 시도 1이 전량 체결로 끝난 것과 그 창의 끝
    SELECT k.*, LEAST(GREATEST(COALESCE((p.reason->>'targetAt')::timestamptz, (k.session + p.target_local) AT TIME ZONE 'Asia/Seoul'),
                               k.nine + interval '10 minutes') + interval '3 minutes',
                      k.nine + interval '6 hours 19 minutes 30 seconds') AS window_end,
           (p.reason->>'targetAt' IS NULL AND p.target_local IS NULL) AS no_target
    FROM kr k JOIN paper_orders p ON p.id = k.paper_order_id AND p.source = 'STOP'
    WHERE k.purpose = 'MIRROR' AND k.side = 'SELL' AND k.attempt = 1 AND k.full_fill
), stop_judged AS (
    SELECT s.updated_at - s.filled_at AS recorded_after, n.created_at - s.updated_at AS next_after,
           CASE WHEN n.refused THEN '늦음 의심(시도 2가 거절되거나 0주로 끝남)'
                WHEN n.filled > 0 THEN '이어 팜(상한에 잘린 나머지 등)'
                WHEN n.id IS NOT NULL THEN '모름(시도 2가 나가지 않았거나 안 끝남)'
                WHEN EXISTS (SELECT 1 FROM real_trade_events e WHERE e.market = 'KR' AND e.kind = 'STOP_SELL'
                             AND e.detail->>'date' = s.session::text AND e.detail->'roots' @> to_jsonb(s.root)) THEN '늦음 의심(막힘·놓침으로 셈)'
                WHEN s.no_target OR s.updated_at > s.window_end - interval '20 seconds' THEN '모름(창이 끝난 뒤 기록)'
                WHEN EXISTS (SELECT 1 FROM real_trade_events e WHERE e.market = 'KR' AND e.kind IN ('HALT', 'DISABLE')
                             AND (e.at AT TIME ZONE 'Asia/Seoul')::date = s.session AND e.at <= s.window_end) THEN '모름(그날 멈춤·끄기)'
                ELSE '바로 반영' END AS verdict
    FROM stop1 s LEFT JOIN kr n ON n.root = s.root AND n.purpose = 'MIRROR' AND n.attempt = 2
), open_judged AS (    -- 나) 시가 맞추기(08:50)가 전량 체결된 뒤 같은 묶음의 마무리가 같은 방향·같은 수량을 또 냈는가
    SELECT s.updated_at - s.filled_at AS recorded_after, n.created_at - s.updated_at AS next_after,
           CASE WHEN n.id IS NOT NULL AND n.quantity = s.quantity THEN '늦음 의심(같은 수량을 또 냄)'
                WHEN n.id IS NOT NULL THEN '다른 수량(평가액·가격 변화일 수 있음)'
                WHEN s.updated_at > s.nine + interval '30 seconds' THEN '모름(마무리 시작 뒤 기록)'
                ELSE '되풀이 없음' END AS verdict
    FROM kr s LEFT JOIN LATERAL (SELECT f.* FROM kr f WHERE f.batch_id = s.batch_id AND f.symbol = s.symbol AND f.side = s.side
                                 AND f.purpose = 'SYNC_FOLLOWUP' AND f.created_at >= s.updated_at ORDER BY f.id LIMIT 1) n ON true
    WHERE s.purpose = 'SYNC' AND s.full_fill
), batch_judged AS (   -- 다) 묶음이 판 종목을 스탑이 그 뒤에 또 팔았는가(다시 판 것만 셀 수 있음)
    SELECT s.updated_at - s.filled_at AS recorded_after, n.created_at - s.updated_at AS next_after,
           CASE WHEN n.refused THEN '늦음 의심(스탑이 거절되거나 0주로 끝남)' WHEN n.filled > 0 THEN '스탑이 남은 보유를 팖'
                ELSE '모름(스탑이 나가지 않았거나 안 끝남)' END AS verdict
    FROM kr s JOIN kr n ON n.session = s.session AND n.symbol = s.symbol AND n.purpose = 'MIRROR' AND n.side = 'SELL' AND n.attempt = 1
                       AND n.created_at >= s.updated_at
              JOIN paper_orders p ON p.id = n.paper_order_id AND p.source = 'STOP'
    WHERE s.purpose IN ('SYNC', 'SYNC_FOLLOWUP') AND s.side = 'SELL' AND s.full_fill
), judged AS (
    SELECT '가 스탑 시도 1' AS part, * FROM stop_judged
    UNION ALL SELECT '나 시가 맞추기', * FROM open_judged
    UNION ALL SELECT '다 묶음 뒤 스탑', * FROM batch_judged)
SELECT part, verdict, count(*) AS n,
       round(extract(epoch FROM min(recorded_after))) AS fill_to_record_min_s,
       round(extract(epoch FROM percentile_cont(0.5) WITHIN GROUP (ORDER BY recorded_after))) AS fill_to_record_med_s,
       round(extract(epoch FROM max(recorded_after))) AS fill_to_record_max_s,
       round(extract(epoch FROM min(next_after))) AS record_to_next_min_s
FROM judged GROUP BY part, verdict ORDER BY part, verdict;
ROLLBACK;
```

읽는 법: `fill_to_record_*`는 토스의 체결 시각에서 우리가 적은 시각까지다. '바로 반영'이 뜻하는 것은 **그 초 안에 반영됐다**까지다. 표본이 몇 건뿐이면 늦지 않는다고 말할 수 없고, 행이 없으면 모르는 것이다.
'늦음 의심'은 **후보**다. 다른 까닭의 거절일 수 있으니 그 행의 `send_outcome`과 사유 코드를 따로 봐야 한다. 그렇게 확인된 것이 1건이라도 있으면 O1을 서두른다. '다'는 다시 판 경우만 세므로 0건이어도 괜찮다는 뜻이 아니다.

## 6. U-2를 쌓인 기록으로 확인하기

**2026-12-24 저녁의 결과**: 매수가 30초 넘게 미체결이던 묶음은 하나도 없다. QA-1136과 QA-1145가 걸릴 만한 날이 아직 없었다(끝난 시장가 매수만 센 값).

**안 된다.** 미체결 매수가 있는 동안의 주문 가능 금액이 남지 않는다. 마지막 값 한 행은 덮어써지고, 묶음의 평가액은 주문을 내기 전 값 하나뿐이다. 이벤트 근거에도 금액은 없고 회전율·한도 같은 %만 있다(`backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java`의 이벤트 칸을 훑음).
[DATA_SOURCES](../DATA_SOURCES.md)의 토스 설명("현금 기반 매수 가능 금액, 미수 미발생 기준")에도 미체결 반영 여부는 없다.

한쪽 신호만 볼 수 있다. 금액이 줄어든다면 QA-1136대로 계속 들고 갈 종목의 매도가 매수 미체결 중에 생긴다. 있으면 '줄어듦 의심'(가격 움직임 때문일 수도 있음), 없으면 '모름'이다.
**'안 줄어듦'은 기록으로 판정할 수 없어 아래 SQL은 그 답을 내지 않는다.** 표본 줄은 이 문제가 걸릴 수 있던 날이 며칠인지도 보여 준다.

```sql
BEGIN READ ONLY;
WITH kr AS (
    SELECT o.*, b.targets FROM real_trade_orders o JOIN real_trade_batches b ON b.id = o.batch_id WHERE o.market = 'KR'
), slow AS (           -- 마무리(30초 간격)가 한 번 이상 볼 수 있었던 미체결 시장가 매수
    SELECT * FROM kr WHERE side = 'BUY' AND time_in_force = 'DAY' AND toss_order_id IS NOT NULL AND terminal
                       AND updated_at - created_at > interval '30 seconds'
), judged AS (
    SELECT s.batch_id, bool_or(EXISTS (
        SELECT 1 FROM kr f WHERE f.batch_id = s.batch_id AND f.side = 'SELL' AND f.purpose = 'SYNC_FOLLOWUP'
           AND f.created_at > s.created_at AND f.created_at < s.updated_at
           AND COALESCE((f.targets->>f.symbol)::numeric, 0) > 0          -- 계속 들고 갈 종목인데 팖
           AND NOT EXISTS (SELECT 1 FROM kr e WHERE e.batch_id = f.batch_id AND e.symbol = f.symbol AND e.id < f.id))) AS sold
    FROM slow s GROUP BY s.batch_id
)
SELECT CASE WHEN sold THEN '줄어듦 의심' ELSE '모름' END AS verdict, count(*) AS batches FROM judged GROUP BY 1
UNION ALL SELECT '(표본) 30초 넘게 미체결이던 매수가 있는 묶음', count(*) FROM judged
UNION ALL SELECT '(전체) 묶음', count(*) FROM real_trade_batches WHERE market = 'KR'
ORDER BY 1;
ROLLBACK;
```

확실한 답은 둘 가운데 하나다: 사용자가 토스 앱에서 한 번 보기(지금의 U-2), 또는 미체결 매수가 있는 주기에 '줄어듦·안 줄어듦'만 금액 없이 이벤트로 남기는 작은 변경(승인 필요).

## 7. 확인하지 못한 것
- 토스가 체결을 보유에 늦게 반영하는지, 보유가 없는 두 번째 매도를 거절하는지와 그 코드.
- O1~O4는 설계뿐이고 돌려 보지 않았다.
