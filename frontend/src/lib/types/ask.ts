/**
 * 백엔드 응답 계약 — 문답(/ask, 운영자 전용 — ADR 0059·0060). 칸은 docs/API.md의 `/api/ask*` 줄과
 * docs/specs/2026-12-22-ask-checks-contract.md §3 그대로입니다. 값 하나가 이 모양의 본보기입니다: backend/src/test/resources/ask/*.json.
 * 모르는 값은 null입니다(0·빈 글로 채우지 않음). `asOfKst`·`generatedAtKst`는 KST 글자, 카드의 `asOf`는 ISO(UTC) 글자입니다.
 */
import type { FigureCheckResult } from "./figureCheck";

/** 답하지 못한 까닭 — 응답은 200이고 `available`이 false입니다(429·400은 오류 응답). */
export type AskReason = "not_configured" | "account_question" | "no_sources" | "engine_failed" | "no_grounded_answer";

export type AskMarket = "US" | "KR";

/** 읽을 자료의 주제 — 앞 답의 주제를 다음 질문의 `previous`로 넘깁니다. */
export type AskTopic = "DECISION" | "HOLDINGS" | "CONDITIONS" | "REVIEW" | "REGIME" | "MARKET" | "BRIEFING";

/** `POST /api/ask`의 본문. */
export interface AskRequest {
  /** 앞뒤 공백을 뺀 1~500자. */
  question: string;
  /** 고르지 않았으면 null. */
  market: AskMarket | null;
  /** 앞 답의 주제·시장만 — 앞 답의 글은 보내지 않습니다. 앞 질문이 없으면 null. */
  previous: AskPrevious | null;
}

export interface AskPrevious {
  topics: AskTopic[];
  market: AskMarket | null;
}

/** 오늘(KST) 쓴 횟수와 하루 상한 — 웹과 텔레그램을 함께 셉니다. */
export interface AskQuota {
  used: number;
  limit: number;
}

/** 답 한 줄 — `refs`는 근거로 쓴 자료의 `AskSourceView.key`. */
export interface AskLine {
  text: string;
  refs: string[];
}

/** 답을 만들 때 읽은 자료 하나 — 화면의 근거 번호는 이 목록의 차례(1부터)입니다. */
export interface AskSourceView {
  key: string;
  title: string;
  /** 자료의 기준 시각 — 모르면 null. */
  asOfKst: string | null;
  /** 이 대시보드 안의 경로 — 이어 줄 화면이 없으면 null. */
  href: string | null;
  /** 답의 줄이 하나라도 인용했는지. */
  cited: boolean;
}

/** `POST /api/ask`의 응답. */
export interface AskAnswer {
  available: boolean;
  reason: AskReason | null;
  /** 답하지 못했을 때 화면에 그대로 보일 글. */
  message: string | null;
  lines: AskLine[];
  /** 자료로 답할 수 없는 부분 — `lines`와 함께 올 수도, 이것만 올 수도 있습니다. */
  cannotAnswer: string | null;
  sources: AskSourceView[];
  topics: AskTopic[];
  /** 두 시장을 함께 다룬 답이면 null. */
  market: AskMarket | null;
  /** 숫자 대조(ADR 0058) — `missing[].line`은 `lines`의 차례(0부터). 대조하지 못했으면 null. */
  figureCheck: FigureCheckResult | null;
  model: string | null;
  generatedAtKst: string | null;
  /** 횟수를 셀 계정이 없으면 null. */
  quota: AskQuota | null;
}

/** `GET /api/ask/status`의 응답 — 늘 200. */
export interface AskStatus {
  available: boolean;
  reason: AskReason | null;
  quota: AskQuota | null;
  /** 계좌 카드를 쓸 수 있는지 — 문답이 꺼져 있어도 따로 켜져 있을 수 있습니다. */
  accountCards: boolean;
}

/** 계좌 카드의 주제 — `GET /api/ask/account?topic=`. 모르는 주제는 400입니다. */
export type AskAccountTopic = "REAL_STATUS" | "REAL_ORDERS" | "REAL_VALUATION" | "ISA_PENDING" | "ISA_BALANCE";

/** 있음 · 스위치 꺼짐 · 보일 것이 없음 · 읽지 못함. */
export type AskAccountState = "OK" | "OFF" | "EMPTY" | "UNAVAILABLE";

export interface AskAccountRow {
  label: string;
  /** 단위를 붙인 글 — 모르면 null. */
  value: string | null;
}

export interface AskAccountTable {
  title: string;
  columns: string[];
  /** 줄마다 `columns`와 같은 차례의 글 — 모르는 칸은 null. */
  rows: (string | null)[][];
}

/** 코드가 만든 계좌 카드 — 마지막으로 읽은 값이고, 모델·텔레그램으로 보내지 않습니다(ADR 0060). */
export interface AskAccountCard {
  topic: AskAccountTopic;
  state: AskAccountState;
  title: string;
  /** 값을 읽은 시각(ISO, UTC) — 모르면 null. */
  asOf: string | null;
  /** 무엇을 기준으로 한 값인지. */
  basis: string | null;
  rows: AskAccountRow[];
  tables: AskAccountTable[];
  notes: string[];
  /** 자세히 볼 화면의 경로. */
  path: string | null;
}
