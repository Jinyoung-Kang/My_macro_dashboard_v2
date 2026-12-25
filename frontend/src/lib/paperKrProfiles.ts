/**
 * 모의매매(한국) 화면의 고정 표 — 네 계좌의 정의(계좌 상세 패널)와 한국 탭 이름. React를 모르는 순수 모듈(ADR 0004).
 *
 * 문장은 백엔드 한국 규칙(KrRuleBookService·KrStartPipeline·KrPaperMarket·KrFills·KrConfirmations — 2단계 명세 §4-1·§4-6~§4-9)을 옮긴
 * 것이고, **설정에서 오는 숫자는 문장에 적지 않습니다**(미국 ACCOUNT_PROFILES와 같은 규칙) — 숫자는 `settings`의 `kr.*` 키로 설정 응답에서
 * 읽어 따로 적습니다(lib/paper accountSettingRows). 문장에 남은 숫자는 코드에 고정된 값입니다(20거래일 창 — KrRules, 코스피 시총 상위 100 —
 * 유니버스 규칙 판, 벤치마크 구성 069500 100%·069500 60%·153130 40% — PaperBooks.KR).
 *
 * 이 파일은 lib/paper의 타입만 가져옵니다(lib/paper가 이 표를 가져오므로 값 import를 두지 않음 — 순환 방지).
 */
import type { AccountProfile, PaperTabKey } from "./paper";

/**
 * 시가 체결 문장 — 자유 시점 판을 끈 한국 Claude 계좌1·규칙 계좌 기본(시가 NEXT_OPEN)의 체결(KRX 시가 단일가). 켠 판·지정 시각은 KR_CLAUDE_FILL·
 * KR_RULES_FILL이 이 문장에 덧붙여 적습니다.
 */
const KR_FILL =
  "주문은 다음 KR 거래일 시가(KRX 시가 단일가 — 잠정가는 토스증권 1분봉 개장 봉, 확정가는 금융위원회)에 체결하고, 금융위 값이 들어오면 "
  + "체결 행은 그대로 둔 채 '확정 조정' 행으로 현금·평단을 맞춥니다.";

/**
 * 한국 규칙 계좌의 체결 문장 — 시점은 설정 kr.rules.timing(ADR 0027·0031, 백엔드 RuleTiming)을 따릅니다. 기본(시가)은 계좌1과 같고, 지정 시각·종가는
 * 계좌2의 매시·종가와 같은 체결입니다(KrTimedLadder). 두 경우를 함께 적고 지금 값은 settings의 kr.rules.timing·kr.rules.timingAtKst 행이 적습니다(QA-313 —
 * 예전에는 KR_FILL만 적어 지정 시각을 저장한 뒤 틀렸음). 출발 결정의 주문은 설정과 상관없이 시가입니다(KrRuleBookService 출발 경로 — NEXT_OPEN 고정).
 */
const KR_RULES_FILL =
  "체결 시점은 설정 kr.rules.timing을 따릅니다 — 출발 결정의 주문만 이 설정과 상관없이 다음 KR 거래일 시가 주문입니다. 기본(시가 NEXT_OPEN)이면 "
  + KR_FILL + " 지정 시각(AT_MINUTE)이면 그 결정의 주문 전부를 "
  + "다음 KR 거래일 kr.rules.timingAtKst 분(그날 개장 10분 뒤가 더 늦으면 그 첫 분)에 시작한 토스 1분봉 시가로 체결하고 확정 조정하지 "
  + "않으며(금융위에 그 시각 값이 없음), 종가(NEXT_CLOSE)면 KRX 종가 단일가 1분봉으로 체결해 금융위 종가로 확정 조정합니다. 그날 체결되지 "
  + "못한 지정 시각·종가 주문은 다시 냅니다(지정 시각이면 다음 거래일 첫 분, 종가면 다음 거래일 시가).";

/**
 * 한국 트레일링 스탑의 감지·체결 문장(규칙 계좌·Claude 계좌1 — 계좌2는 '계좌1과 같음') — 장중 스탑 감시 스위치 kr.stopWatch.mode(ADR 0032)의 두 경우를
 * 함께 적습니다(QA-313 — 예전에는 밤 감지만 적어 켠 뒤 틀렸음). 감시 판정·시점은 백엔드 StopWatch·PaperStopWatchJob, 덮지 못한 종목의 밤 대체는
 * PaperLedgerService(NIGHT_FALLBACK).
 */
const KR_STOP =
  "트레일링 스탑의 감지·체결은 설정 kr.stopWatch.mode를 따릅니다. 끔(OFF)·기록만(SHADOW)이면 밤 잠정 평가가로 감지해 다음 거래일 시가에 "
  + "팔고, 그때 감지한 날의 금융위 확정 종가로 다시 판정합니다(스탑가 위면 취소). 켬(ON)이면 정규장 5분 감시(토스 1분봉)에서 두 번 이어 "
  + "스탑가 이하일 때 그 세션 안에 팝니다 — 감지 뒤 처음 시작하는 분(1분 안)의 1분봉 시가(개장 10분 뒤 전이면 그 첫 분, 마감 10분 전부터는 그날 종가 "
  + "단일가)로 체결하고 확정가로 다시 판정하지 않습니다. 감시가 덮지 못한 종목(수집 실패·기업행위 갭 가드)만 밤 잠정 평가가로 감지해 다음 "
  + "거래일 첫 분(개장 10분 뒤)의 지정 시각에 팔고 금융위 확정 종가로 다시 판정합니다. 감시가 판 체결이 장부에 반영되는 때는 설정 "
  + "kr.stopWatch.fill(ADR 0045)을 따릅니다 — 끔(OFF)·대조만(SHADOW)이면 그날 밤 장부가 적고, 켬(ON)이면 그 분 봉에 거래가 있을 때 기준 분 몇 분 "
  + "뒤 장중에 적어 보유·현금이 바로 바뀝니다(종가 매도·자료 부족·앞 시각이나 같은 종목의 대기 주문·장부 밀림·기업행위 의심 등이면 그날 밤). 실제 계좌·ISA는 그 세션 밤 장부 "
  + "처리 전까지 그 스탑을 대기로 봅니다.";

/**
 * 한국 장중 판단 문장(자유 시점 판을 켠 Claude 계좌 — ADR 0027 결정 3·ADR 0031 결정 4, 백엔드 IntradayPlanner·IntradayScheduler). 횟수·보장·사건은 설정 키로만
 * 적고 값은 settings 행이 적습니다.
 */
const KR_INTRADAY =
  "장중 판단(세션당 최대 kr.intradayMaxPerSession회, 개장 10분 뒤 ~ 종가 단일가 30분 전 — kr.intradayMinPerSession이 1이면 세션 중간까지 "
  + "예약이 없을 때 한 번 보장, kr.intradayEvents를 켜면 보유·지수 급변 때 가장 이른 예약을 당김)은 기준 시각이 남은 대기 주문을 그대로 두거나 "
  + "장중 시장가·그날 남은 지정 시각 주문으로 바꿉니다(그날 종가는 받지 않음 — ADR 0050). kr.intradayFixed(고정 일정 판, ADR 0039)를 켜면 예약을 받지 않고 코드가 개장 "
  + "1시간 뒤·마감 40분 전에 한 번씩 부르며(kr.intradayFixedTimes가 CLOSE_ONLY면 마감 40분 전 한 번만), 사건은 보유·지수 하락과 스탑 근접만 판단을 하나 더합니다.";

/**
 * 한국 Claude 계좌1의 체결 문장 — 자유 시점 판 스위치 kr.claude.freeTiming(ADR 0027 결정 2·ADR 0031 결정 2, 백엔드 FreeTiming·ClaudeBookProfile)의 두
 * 경우를 함께 적습니다(QA-323 — 예전에는 KR_FILL만 적어 2026-11-06에 켠 뒤 '다음 거래일 시가'로 틀렸음). 지금 값은 settings의 kr.claude.freeTiming 행이
 * 적습니다.
 */
const KR_CLAUDE_FILL =
  "체결 시점은 설정 kr.claude.freeTiming(자유 시점 판)을 따릅니다. 끔이면 " + KR_FILL + " 켬이면 결정의 주문마다 다음 KR 거래일의 지정 시각"
  + "(AT_MINUTE — 개장 10분 뒤부터 종가 단일가 시작 5분 전 앞까지의 분, 그 시각에 시작한 토스 1분봉 시가로 체결하고 확정 조정하지 않음)을 정하고 "
  + "시가·종가는 없습니다(ADR 0050) — 켜기 전에 만든 대기 시가·종가 주문만 그 시점으로 체결합니다. "
  + KR_INTRADAY;

/** 장중 스탑 감시 스위치(kr.stopWatch.mode)의 지금 값 이름표. */
const KR_STOP_WATCH_LABELS = { OFF: "끔(OFF — 밤 스탑만)", SHADOW: "기록만(SHADOW — 밤 스탑만)", ON: "켬(ON — 장중 감시 주문)" };

/** 장중 감시 스탑 체결의 장중 기록 스위치(kr.stopWatch.fill — ADR 0045)의 지금 값 이름표. */
const KR_STOP_FILL_LABELS = { OFF: "끔(OFF — 밤 장부)", SHADOW: "대조만(SHADOW — 밤 장부)", ON: "켬(ON — 장중 기록)" };

/** 프레임 조건부 펼치기 스위치(kr.frameActivation — ADR 0057 단계 3)의 지금 값 이름표. */
const KR_FRAME_ACTIVATION_LABELS = { OFF: "끔(OFF — 지금 그대로)", SHADOW: "기록만(SHADOW — 지금 그대로 보냄)", ON: "켬(ON — 지정한 계좌만 지도 모드)" };

/** 펼치기를 켰을 때 지도 모드로 보내는 한국 계좌(kr.frameActivationBook)의 이름표. */
const KR_FRAME_ACTIVATION_BOOK_LABELS = { NONE: "없음(NONE)", kr_claude: "Claude 계좌1", kr_claude2: "Claude 계좌2" };

/** 한국 프레임 펼치기 설정 행 — 두 Claude 계좌가 같은 키를 씁니다(예산은 두 시장 공유). */
const KR_FRAME_ACTIVATION_SETTINGS: AccountProfile["settings"] = [
  { key: "kr.frameActivation", label: "프레임 조건부 펼치기(한국 Claude 계좌의 모든 호출)", labels: KR_FRAME_ACTIVATION_LABELS },
  { key: "kr.frameActivationBook", label: "펼치기를 켰을 때 지도 모드로 보내는 계좌(하나만)", labels: KR_FRAME_ACTIVATION_BOOK_LABELS },
  { key: "frameActivationTokenBudget", label: "펼치기 예산(두 시장 공유 — 조건·연결로 더 싣는 규칙)", unit: "토큰" },
];

/** 손절 뒤 다시 들어오는 길 스위치(kr.claude2.returnPath)의 지금 값 이름표 — ON은 값만 있고 이 판에서는 OFF와 같습니다. */
const KR_RETURN_PATH_LABELS = { OFF: "끔(OFF — 지금 그대로)", SHADOW: "기록만(SHADOW — 지금 그대로 보냄)", ON: "켬(ON — 아직 동작이 없어 끔과 같음)" };

/** 장중 판단 고정 일정의 시각(kr.intradayFixedTimes — ADR 0039 덧붙임 2026-12-21)의 지금 값 이름표. */
const KR_FIXED_TIMES_LABELS = { OPEN_AND_CLOSE: "개장 1시간 뒤·마감 40분 전(두 번)", CLOSE_ONLY: "마감 40분 전만(한 번)" };

/** 한국 장중 판단 설정 행(자유 시점 판을 켠 Claude 계좌만 읽음) — 두 Claude 계좌가 같은 키를 씁니다. intradayEffort는 두 시장 공용이고 없으면 effort입니다. */
const KR_INTRADAY_SETTINGS: AccountProfile["settings"] = [
  { key: "kr.intradayMaxPerSession", label: "장중 판단 최대(세션당, 켠 판)", unit: "회" },
  { key: "kr.intradayMinPerSession", label: "장중 판단 보장(세션당, 켠 판)", unit: "회" },
  { key: "kr.intradayFixed", label: "장중 판단 고정 일정(개장 1시간 뒤·마감 40분 전 — 예약 받지 않음, 켠 판)" },
  { key: "kr.intradayFixedTimes", label: "고정 일정의 시각(켠 판)", labels: KR_FIXED_TIMES_LABELS },
  { key: "kr.intradayEvents", label: "장중 판단 사건 당김(켠 판)" },
  { key: "intradayEffort", label: "장중 판단 effort(두 시장 공용 — 없으면 effort)" },
];

/**
 * 한국 Claude 계좌2의 체결 문장 — 자유 시점 판 스위치 kr.claude2.freeTiming의 두 경우(QA-323). 끈 판은 단계 2a 체결 시점 메뉴(시가는 계좌1의 끈 판과 같고,
 * 매시·종가는 목표 세션의 토스 1분봉), 켠 판은 계좌1의 켠 판과 같은 메뉴와 장중 판단입니다.
 */
const KR_CLAUDE2_FILL =
  "체결 시점은 설정 kr.claude2.freeTiming(자유 시점 판)을 따릅니다. 끔이면 주문은 고른 시점에 체결합니다 — 시가는 계좌1의 끈 판과 같고(금융위 "
  + "값으로 확정 조정), 매시는 그 시각에 시작한 토스 1분봉 시가(거래가 없으면 4분 안 "
  + "첫 거래 봉, 그것도 없으면 그날 그 시각 뒤 첫 거래 봉 — 대체)로 체결해 확정 조정하지 않으며(금융위에 그 시각 값이 없음), 종가는 KRX 종가 "
  + "단일가 1분봉으로 체결해 금융위 종가로 확정 조정합니다. 매시·종가 주문은 다음 KR 거래일 하루뿐이고, 체결 순서는 시가 → 매시 → 종가라 매도는 "
  + "같은 시점이거나 더 늦은 시점 매수의 현금만 만듭니다. 켬이면 계좌1의 켠 판과 같은 메뉴입니다 — 지정 시각(AT_MINUTE) 하나이고 "
  + "시가·매시·종가는 없으며(켜기 전에 만든 대기 주문만 그 시점으로 체결), 장중 확인 대신 장중 판단을 씁니다. " + KR_INTRADAY;

/**
 * 네 계좌가 함께 출발한 문장 — 출발일 토스 종가 사후 체결(백엔드 StartCloseRestart의 토스 출처, 사용자 결정 2026-11-02 — K28의 'S+1 시가 출발,
 * 사후 체결 없음'을 이 출발에 한해 바꿈).
 */
const KR_START =
  "한국 네 계좌는 출발일 S 밤의 출발 결정 주문을 그날 토스증권 종가(거래가 있는 일봉의 종가 — NXT 종목은 20:00까지의 통합가)로 사후 "
  + "체결해 함께 출발했습니다(사용자 결정 2026-11-02 — 원래 규칙 'S 밤 결정 → S+1 시가, 사후 체결 없음'을 이 출발에 한해 바꿈). 출발 "
  + "체결은 금융위 확정 조정을 하지 않아 토스 종가 그대로입니다.";

/** 한국 계좌의 정의(계좌 코드 → 소개 — 네 계좌와 한국 Claude 계좌2). 미국 표(lib/paper ACCOUNT_PROFILES)와 같은 모양입니다. */
export const KR_ACCOUNT_PROFILES: Readonly<Record<string, AccountProfile>> = {
  kr_rules: {
    summary: "외국인·기관이 함께 사는 코스피 대형주를 규칙대로 따르는 대조군 — 재량 없음",
    definitions: [
      {
        key: "method",
        label: "운용 방식",
        text: "코스피 시총 상위 100 보통주(유니버스 U — 금융위 기준일) 가운데 외국인·기관의 20거래일 누적 순매수(주)가 둘 다 0보다 큰 "
          + "종목을 후보로, 점수(두 순매수 합 ÷ 상장주식수) 순으로 고릅니다. KR 거래일마다 결정 시각(밤)에 한 번 결정하고, 자료 게이트를 "
          + "모두 통과해야 결정합니다(기한이 지나면 그 세션은 주문 없음).",
      },
      {
        key: "buy",
        label: "매수",
        text: "재선정일(설정 주기 — 기본 그 달 첫 KR 거래일)과 출발 때만 삽니다 — 재무(ROE > 0, 금융업 코드 표 밖 회사는 부채비율 상한)·"
          + "거래정지·재진입 금지를 거른 후보 상위 종목을 설정 배분(동일 비중 또는 점수 비례)으로 삽니다. 재선정일 결정이 게이트·기한으로 "
          + "빠지면 다음 KR 결정일에 그날 자료로 다시 선정합니다(따라잡기). " + KR_RULES_FILL,
      },
      {
        key: "sell",
        label: "매도·리스크",
        text: "매일 20일 누적이 둘 다 0보다 작으면 팔고, 재선정일에는 후보 밖 보유를 팝니다. 트레일링 스탑(최고가 대비 설정 비율)과 재진입 "
          + "금지는 장부가 적용합니다 — 현금성 제외. " + KR_STOP,
      },
      {
        key: "cash",
        label: "현금",
        text: "후보가 모자란 만큼과 남는 현금은 153130(KODEX 단기채권, 현금성)에 둡니다 — 그래서 결과는 종목 신호와 주식 노출이 섞인 "
          + "값이고, 개요의 순자산 곡선에 노출 맞춘 참고선을 함께 그립니다.",
      },
      { key: "start", label: "시작·출발일", text: `${KR_START} 출발 배분은 출발일의 재선정과 같은 계산입니다.` },
      {
        key: "purpose",
        label: "비교 목적",
        text: "대조군 — 같은 수급 자료를 재량 없이 따랐을 때의 성과입니다. KODEX 200 계좌와 비교합니다. 한국 규칙 계좌 설정(kr.*)을 "
          + "바꾸면 실험 조건이 바뀝니다.",
      },
    ],
    settings: [
      { key: "kr.rulesMaxNames", label: "매수 종목 수 상한", unit: "종목" },
      {
        key: "kr.rules.weighting",
        label: "배분 방식",
        labels: { EQUAL: "동일 비중(EQUAL)", SCORE: "점수 비례(SCORE)" },
      },
      { key: "kr.maxWeightStockPct", label: "종목 비중 상한", unit: "%" },
      { key: "kr.rules.minStreakDays", label: "연속 순매수 최소", unit: "일" },
      { key: "kr.rules.debtRatioMaxPct", label: "비금융 부채비율 상한", unit: "%" },
      {
        key: "kr.rules.reselection",
        label: "재선정 주기",
        labels: { MONTHLY_FIRST: "그 달 첫 KR 거래일(MONTHLY_FIRST)", TWICE_MONTHLY: "월 2회(TWICE_MONTHLY)" },
      },
      {
        key: "kr.rules.timing",
        label: "체결 시점",
        labels: {
          NEXT_OPEN: "다음 거래일 시가(NEXT_OPEN)",
          AT_MINUTE: "다음 거래일 지정 시각(AT_MINUTE)",
          NEXT_CLOSE: "다음 거래일 종가(NEXT_CLOSE)",
        },
      },
      { key: "kr.rules.timingAtKst", label: "지정 시각(KST — AT_MINUTE일 때)" },
      { key: "kr.trailingStopPct", label: "트레일링 스탑", unit: "%" },
      { key: "kr.stopWatch.mode", label: "장중 스탑 감시", labels: KR_STOP_WATCH_LABELS },
      { key: "kr.stopWatch.fill", label: "장중 스탑 체결 기록(감시 켬일 때)", labels: KR_STOP_FILL_LABELS },
      { key: "kr.lockoutTradingDays", label: "스탑 뒤 재진입 금지", unit: " KR 거래일" },
      { key: "kr.rules.parkCashThresholdPct", label: "153130 매수 기준(순자산 대비)", unit: "%" },
      { key: "kr.minOrderNotional", label: "최소 주문 금액", unit: "원" },
      { key: "kr.cashLikeTickers", label: "현금성 종목" },
    ],
  },
  kr_claude: {
    summary: "Claude가 한국 패킷을 읽고 주문을 제안하고, 검증기가 하드 규칙으로 거르는 실험군",
    definitions: [
      {
        key: "method",
        label: "운용 방식",
        text: "KR 거래일마다 결정 시각(밤)에 한 번, 자료 게이트를 모두 통과하면 한국 패킷 — 매크로·국면(전날 밤 판정)·수급·재무(DART)·"
          + "시세·사건 뉴스·보유·최근 결정·메모·하드 규칙 — 을 Claude에 보내 주문 목록과 목표 주식 노출을 받습니다. 판단 원칙은 두 시장이 "
          + "함께 쓰는 프레임 판에 한국 하드 규칙 줄·고정 문단이 덮인 시스템 프롬프트입니다. 자유 시점 판(설정 kr.claude.freeTiming)을 켜면 켠 판 "
          + "고정 문단·응답 스키마로 부르고, 결정이 다음 거래일의 장중 판단을 예약할 수 있습니다(매수 칸).",
      },
      {
        key: "buy",
        label: "매수",
        text: "Claude가 제안한 매수 가운데 검증기(하드 규칙)를 통과한 것만 대기 주문이 됩니다 — 종목·ETF 비중 상한, 최대 종목 수(현금성 "
          + "제외), 최소 주문 금액, 월 재량 주문 상한, 재진입 금지, 유니버스, 체결할 수 없는 종목(거래정지·봉 없음·기업행위 보류 — "
          + "UNFILLABLE), 1주에 못 미침(BUY_BELOW_ONE_SHARE), 정수 주. " + KR_CLAUDE_FILL,
      },
      {
        key: "sell",
        label: "매도·리스크",
        text: "재량 매도는 최소 보유 거래일(KRX)이 지난 종목만 통과합니다(현금성 예외). 트레일링 스탑·재진입 금지는 장부가 따로 적용합니다. "
          + KR_STOP + " 호출 실패·형식 오류인 날은 재량 주문이 없고, 기한이 지나면 그 세션은 부르지 않습니다.",
      },
      {
        key: "cash",
        label: "현금",
        text: "현금 비중·주식 노출은 Claude가 정합니다. 남는 현금은 153130(현금성)에 둘 수 있습니다. 목표 노출은 기록·표시용이고 집행은 "
          + "주문 기준입니다.",
      },
      { key: "start", label: "시작·출발일", text: `${KR_START} 미국처럼 계좌별 시작·미리보기는 없습니다.` },
      {
        key: "purpose",
        label: "비교 목적",
        text: "실험군 — 매크로·수급·재무·사건을 함께 읽는 재량 판단이 기계적 규칙(한국 규칙 계좌)과 시장(KODEX 200 계좌)을 이기는지 "
          + "봅니다.",
      },
    ],
    settings: [
      { key: "model", label: "모델(두 시장 공용)" },
      { key: "kr.decisionTimeKst", label: "결정 시각(KST)" },
      { key: "kr.decisionDeadlineKst", label: "결정 기한(KST)" },
      { key: "kr.decisionBeforeOpenMinutes", label: "결정을 다음 개장 몇 분 전에(0 = 끔 — 결정 시각·기한 그대로, 켜면 기한은 개장 30분 전)", unit: "분" },
      { key: "kr.briefing.enabled", label: "마감 브리핑(텔레그램 — 시장 전체, 모의 매매 입력 아님)" },
      { key: "kr.briefing.afterCloseMinutes", label: "마감 브리핑 시각(정규장 마감 뒤)", unit: "분" },
      { key: "kr.claude.freeTiming", label: "자유 시점 판(지정 시각·장중 판단)" },
      { key: "kr.continuity", label: "판단 이어받기(진입 논거·남긴 조건을 다음 판단에 — 자유 시점 판만)" },
      { key: "kr.reviewErrors", label: "복기 반복 오류를 결정 패킷에(지난 주간 복기가 적은 것 — 자유 시점 판만)" },
      { key: "kr.intradayValues", label: "장중 판단 값 채우기(남긴 조건의 값과 출처 — 이어받기를 켠 계좌만)" },
      { key: "kr.intradaySkipUnchanged", label: "달라진 것이 없으면 고정·보장 장중 판단 건너뛰기(값 채우기를 켠 계좌만)" },
      { key: "kr.frameRefs", label: "결정 응답에 근거로 쓴 원칙·규칙 번호 적기(기록만 — 이어받기를 켠 계좌만)" },
      { key: "kr.info.latest", label: "결정 패킷에 WAEDGE 시장 글 최신 두 편(분류와 상관없이 — 해외 소식도 실릴 수 있음)" },
      ...KR_FRAME_ACTIVATION_SETTINGS,
      ...KR_INTRADAY_SETTINGS,
      { key: "apiDailyCallCap", label: "하루 호출 상한(두 시장 공유)", unit: "회" },
      { key: "kr.maxWeightStockPct", label: "종목 비중 상한", unit: "%" },
      { key: "kr.maxWeightEtfPct", label: "ETF 비중 상한", unit: "%" },
      { key: "kr.maxPositions", label: "최대 종목 수(현금성 제외)", unit: "종목" },
      { key: "kr.minOrderNotional", label: "최소 주문 금액", unit: "원" },
      { key: "kr.maxDiscretionaryOrdersPerMonth", label: "월 재량 주문 상한", unit: "건" },
      { key: "kr.minHoldTradingDaysForSell", label: "재량 매도 전 최소 보유", unit: " KR 거래일" },
      { key: "kr.trailingStopPct", label: "트레일링 스탑", unit: "%" },
      { key: "kr.stopWatch.mode", label: "장중 스탑 감시", labels: KR_STOP_WATCH_LABELS },
      { key: "kr.stopWatch.fill", label: "장중 스탑 체결 기록(감시 켬일 때)", labels: KR_STOP_FILL_LABELS },
      { key: "kr.lockoutTradingDays", label: "스탑 뒤 재진입 금지", unit: " KR 거래일" },
      { key: "kr.cashLikeTickers", label: "현금성 종목" },
    ],
  },
  kr_claude2: {
    summary: "한국 Claude 계좌1과 같은 자료·프레임·한도에 사용자가 고른 투자 성향(기본 공격투자형)을 더해 따로 판단하는 계좌",
    definitions: [
      {
        key: "method",
        label: "운용 방식",
        text: "KR 거래일마다 계좌1과 같은 결정 실행에서 계좌1 바로 뒤에 Claude를 부릅니다 — 같은 관측치·자료 게이트·한국 패킷 재료이고, 패킷의 "
          + "장부(보유·대기 주문·최근 결정·이달 재량 주문 수)만 이 계좌의 것입니다(계좌1의 결정·주문은 넣지 않음 — 독립 판단). 같은 프레임 판에 "
          + "사용자가 고른 투자 성향(설정 kr.claude2.riskProfile — 공격투자형·적극투자형·위험중립형·안정추구형, 기본 공격투자형)이 시스템 "
          + "프롬프트의 '투자 성향' 절로 더해져 위험자산 비중(현금성 153130 제외)·종목 집중도·현금 여력·감내할 낙폭의 기준이 됩니다 — 코드가 "
          + "집행하지 않으므로 한도·검증기는 계좌1과 같습니다. 자유 시점 판(설정 kr.claude2.freeTiming)을 끈 동안 계좌1과 다른 것은 체결 시점 "
          + "메뉴입니다(단계 2a) — 주문마다 다음 KR 거래일의 시가"
          + "(NEXT_OPEN)·매시 10:00~15:00 KST(AT_1000~AT_1500 — 그 시각에 시작한 토스 1분봉 시가)·종가(NEXT_CLOSE — KRX 종가 단일가) 가운데 하나와 "
          + "고른 이유(executionNote)를 냅니다. 밤 결정은 다음 거래일 장중 확인 한 번(10:00~15:00 KST 30분 단위·감시 종목 1~10개 — 단계 2b)을 "
          + "요청할 수 있고, 그 시각 뒤에 받은 토스 1분봉으로 한 번 더 판단해 대기 주문을 그대로 두거나 기준 시각이 아직 오지 않은 주문만 장중 "
          + "시장가(MARKET)·남은 매시·종가 주문으로 바꿉니다(재시도 없음, 설정 kr.claude2.checkpoints로 끔). 켜면 두 계좌가 같은 켠 판 메뉴"
          + "(지정 시각 하나 — ADR 0050)와 장중 판단을 씁니다(매수 칸).",
      },
      {
        key: "buy",
        label: "매수",
        text: "통과 조건은 계좌1과 같은 검증기·같은 한도입니다(UNFILLABLE·BUY_BELOW_ONE_SHARE·정수 주 포함). " + KR_CLAUDE2_FILL,
      },
      {
        key: "sell",
        label: "매도·리스크",
        text: "재량 매도·트레일링 스탑·재진입 금지는 계좌1과 같습니다. 호출 실패·형식 오류인 날은 재량 주문이 없고, 기한이 지나면 그 세션은 "
          + "부르지 않습니다.",
      },
      {
        key: "cash",
        label: "현금",
        text: "현금 비중·주식 노출은 Claude가 성향을 기준으로 정하고 검증기는 보지 않습니다. 남는 현금은 153130(현금성)에 둘 수 있습니다.",
      },
      {
        key: "start",
        label: "시작·출발일",
        text: "한국 계좌1의 출발 결정이 보낸 패킷(계좌 몫과 출발 문장만 바꿈 — 그날 밤 읽은 자료 그대로)으로 한 번 불러, 통과 주문을 계좌1과 "
          + "같은 출발일의 토스증권 종가(거래가 있는 일봉의 종가 — NXT 종목은 20:00까지의 통합가)로 사후 체결해 시작했습니다(사용자 결정 "
          + "2026-11-02 — 미국 계좌2와 한국 계좌1·벤치마크·규칙 계좌도 같은 날 종가로 다시 출발). 출발 체결은 금융위 확정 조정을 하지 않아 토스 "
          + "종가 그대로입니다.",
      },
      {
        key: "purpose",
        label: "비교 목적",
        text: "투자 성향 실험 — 같은 자료·한도에서 성향을 더한 판단이 계좌1·규칙 계좌·KODEX 200 계좌와 어떻게 다른지 봅니다. 계좌1과는 "
          + "성향 절과 장부만 달라, 순자산 차이에는 성향과 그동안의 결정 차이가 함께 섞입니다.",
      },
    ],
    settings: [
      { key: "kr.claude2.riskProfile", label: "투자 성향" },
      { key: "kr.claude2.returnPath", label: "손절 뒤 다시 들어오는 길(되돌릴 몫 세기 — 이어받기를 켠 자유 시점 판만)", labels: KR_RETURN_PATH_LABELS },
      { key: "kr.claude2.checkpoints", label: "장중 확인(세션당 최대 한 번 — 끈 판)" },
      { key: "kr.claude2.freeTiming", label: "자유 시점 판(지정 시각·장중 판단)" },
      { key: "kr.continuity", label: "판단 이어받기(진입 논거·남긴 조건을 다음 판단에 — 자유 시점 판만)" },
      { key: "kr.reviewErrors", label: "복기 반복 오류를 결정 패킷에(지난 주간 복기가 적은 것 — 자유 시점 판만)" },
      { key: "kr.intradayValues", label: "장중 판단 값 채우기(남긴 조건의 값과 출처 — 이어받기를 켠 계좌만)" },
      { key: "kr.intradaySkipUnchanged", label: "달라진 것이 없으면 고정·보장 장중 판단 건너뛰기(값 채우기를 켠 계좌만)" },
      { key: "kr.frameRefs", label: "결정 응답에 근거로 쓴 원칙·규칙 번호 적기(기록만 — 이어받기를 켠 계좌만)" },
      { key: "kr.info.latest", label: "결정 패킷에 WAEDGE 시장 글 최신 두 편(분류와 상관없이 — 해외 소식도 실릴 수 있음)" },
      ...KR_FRAME_ACTIVATION_SETTINGS,
      ...KR_INTRADAY_SETTINGS,
      { key: "model", label: "모델(두 시장 공용)" },
      { key: "kr.decisionTimeKst", label: "결정 시각(KST, 계좌1과 같음)" },
      { key: "kr.decisionDeadlineKst", label: "결정 기한(KST)" },
      { key: "kr.decisionBeforeOpenMinutes", label: "결정을 다음 개장 몇 분 전에(0 = 끔 — 결정 시각·기한 그대로, 켜면 기한은 개장 30분 전)", unit: "분" },
      { key: "apiDailyCallCap", label: "하루 호출 상한(두 시장 공유)", unit: "회" },
      { key: "kr.maxWeightStockPct", label: "종목 비중 상한", unit: "%" },
      { key: "kr.maxWeightEtfPct", label: "ETF 비중 상한", unit: "%" },
      { key: "kr.maxPositions", label: "최대 종목 수(현금성 제외)", unit: "종목" },
      { key: "kr.minOrderNotional", label: "최소 주문 금액", unit: "원" },
      { key: "kr.maxDiscretionaryOrdersPerMonth", label: "월 재량 주문 상한", unit: "건" },
      { key: "kr.minHoldTradingDaysForSell", label: "재량 매도 전 최소 보유", unit: " KR 거래일" },
      { key: "kr.trailingStopPct", label: "트레일링 스탑", unit: "%" },
      { key: "kr.stopWatch.mode", label: "장중 스탑 감시", labels: KR_STOP_WATCH_LABELS },
      { key: "kr.stopWatch.fill", label: "장중 스탑 체결 기록(감시 켬일 때)", labels: KR_STOP_FILL_LABELS },
      { key: "kr.lockoutTradingDays", label: "스탑 뒤 재진입 금지", unit: " KR 거래일" },
      { key: "kr.cashLikeTickers", label: "현금성 종목" },
    ],
  },
  kr_bench_k200: {
    summary: "출발 때 KODEX 200(069500) 100%를 사서 그대로 드는 시장 기준선",
    definitions: [
      { key: "method", label: "운용 방식", text: "결정을 내지 않습니다. 출발 때 069500을 한 번 사고 그대로 듭니다." },
      {
        key: "buy",
        label: "매수",
        text: "출발 결정 때 한 번 — 069500 100%를 S+1 시가에 정수 주로 삽니다(1주에 못 미치는 잔돈은 현금). 그 뒤로는 사지 않습니다.",
      },
      { key: "sell", label: "매도·리스크", text: "팔지 않습니다 — 트레일링 스탑을 걸지 않고 리밸런싱도 하지 않습니다." },
      { key: "cash", label: "현금", text: "1주를 채우지 못한 잔돈뿐입니다." },
      { key: "start", label: "시작·출발일", text: KR_START },
      {
        key: "purpose",
        label: "비교 목적",
        text: "시장 기준선 — 한국 다른 세 계좌 통계의 초과 수익률·베타는 이 계좌 대비입니다.",
      },
    ],
    settings: [
      { key: "kr.slippageBp", label: "슬리피지(네 계좌 공통 — 비용 칸)", unit: "bp" },
      { key: "kr.commissionBp", label: "수수료(가정)", unit: "bp" },
    ],
  },
  kr_bench_mix: {
    summary: "출발 때 069500 60%·153130 40%를 사서 그대로 드는 단순 배분 기준 — 리밸런싱 없음",
    definitions: [
      { key: "method", label: "운용 방식", text: "결정을 내지 않습니다. 출발 때 069500 60%·153130 40%를 한 번 사고 그대로 듭니다." },
      {
        key: "buy",
        label: "매수",
        text: "출발 결정 때 한 번 — 두 종목을 S+1 시가에 정수 주로 삽니다(잔돈은 현금). 그 뒤로는 사지 않습니다.",
      },
      {
        key: "sell",
        label: "매도·리스크",
        text: "팔지 않습니다 — 트레일링 스탑·리밸런싱이 없어 비중은 가격에 따라 60/40에서 벌어집니다.",
      },
      {
        key: "cash",
        label: "현금",
        text: "153130 40%가 현금성 몫입니다 — 현금성 종목(설정 kr.cashLikeTickers, 기본 153130)이라 구성 차트에서 현금과 한 묶음입니다. "
          + "그 밖의 현금은 잔돈뿐입니다.",
      },
      { key: "start", label: "시작·출발일", text: KR_START },
      {
        key: "purpose",
        label: "비교 목적",
        text: "주식을 덜 든 단순 배분과의 비교 — 통계는 KODEX 200 계좌 대비입니다.",
      },
    ],
    settings: [
      { key: "kr.slippageBp", label: "슬리피지(네 계좌 공통 — 비용 칸)", unit: "bp" },
      { key: "kr.commissionBp", label: "수수료(가정)", unit: "bp" },
      { key: "kr.cashLikeTickers", label: "현금성 종목" },
    ],
  },
};

/**
 * 한국 화면의 탭 이름 중 미국과 다른 것 — 키(주소 조각)는 같고 이름만 바꿉니다. 미국 '기관 선정'(13F 기관)이 한국에서는 규칙 계좌의 종목
 * 재선정(코스피 시총 상위 100 · 외국인·기관 수급)이라 '종목 선정'입니다.
 */
export const KR_TAB_LABELS: Readonly<Partial<Record<PaperTabKey, string>>> = {
  selection: "종목 선정",
};
