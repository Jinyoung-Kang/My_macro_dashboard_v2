"""
app/services/tv_breadth.py
S&P 500 시장 폭 — 20·50·200일 이동평균 위에 있는 종목의 비율(ADR 0061). 출처는 TradingView 공개 Scanner(``america/scan``, 문서가 없는 비공식 주소)이고
요청은 지수 구성 종목 전부에 한 번입니다. 언제 물을지와 저장은 태스크(tasks/us_breadth)가 정하고, 이 모듈은 받아서 세기만 합니다.

[받아들이는 조건] 모두 맞아야 결과를 돌려줍니다 — 하나라도 어긋나면 BreadthError(부르는 쪽이 직전 저장본을 지킴).
  - 행이 MIN_ROWS~MAX_ROWS개(지수 구성 종목은 500개 남짓 — 목록이 잘리거나 다른 묶음이 오면 어긋남)
  - 행의 95% 이상이 기다린 세션의 일봉(``time`` = 그 봉이 열린 시각)
  - 장중 응답이 아님(``current_session``이 market인 행이 없음 — 장중이면 종가가 아니라 지금 가격)

창마다 종가와 이동평균이 모두 숫자인 종목이 MIN_VALID개보다 적으면 그 창의 ``above``·``pct``만 None입니다(0으로 채우지 않음).
이동평균은 TradingView가 계산한 값입니다. 과거 세션은 채우지 않습니다 — 지금 구성 종목만 알 수 있어 생존 편향이 생깁니다.
"""
from __future__ import annotations

from collections import Counter
from datetime import date

import requests

from ..http import brief_error, get_session
from ..numbers import to_float
from .live_prices import TRADINGVIEW_HEADERS
from .scraper import trade_date

SOURCE = "TradingView"
CONTRACT = 1
SCAN_URL = "https://scanner.tradingview.com/america/scan"
SYMBOLSET = "SYML:SP;SPX"
WINDOWS = (20, 50, 200)
COLUMNS = ["name", "close", "SMA20", "SMA50", "SMA200", "time", "update_mode", "current_session"]
TIMEOUT = 20

MIN_ROWS, MAX_ROWS = 480, 520
MIN_VALID = 450
SAME_SESSION_PCT = 95


class BreadthError(RuntimeError):
    """받지 못했거나 저장 조건에 어긋남(메시지는 실행 기록에 남는 한 줄). 출처 거부면 메시지에 '거부됨'이 있습니다."""


def fetch(session: date) -> dict:
    """
    ``session``(뉴욕 날짜)의 시장 폭 — 저장본 모양 그대로(계약서 §4-1).

    :raises BreadthError: 연결·HTTP 오류, 출처 거부, 응답 모양이 다름, 저장 조건에 어긋남
    """
    return summarize(fetch_rows(), session)


def fetch_rows() -> list[dict]:
    """요청 한 번 → 종목마다 {열: 값}. 거부(403·429)는 공용 세션의 래치가 닫습니다(http.py)."""
    body = {"symbols": {"symbolset": [SYMBOLSET]}, "columns": COLUMNS, "range": [0, 600]}
    try:
        res = get_session().post(SCAN_URL, json=body, headers=TRADINGVIEW_HEADERS, timeout=TIMEOUT)
    except requests.RequestException as exc:      # SourceRejected 포함
        raise BreadthError(brief_error(exc)) from exc
    if res.status_code != 200:
        raise BreadthError(f"HTTP {res.status_code}")
    try:
        data = res.json()["data"]
    except (ValueError, KeyError, TypeError):
        raise BreadthError("응답 모양이 다름 — data가 없음") from None
    rows = []
    for item in data if isinstance(data, list) else [None]:
        values = item.get("d") if isinstance(item, dict) else None
        if not isinstance(values, list) or len(values) != len(COLUMNS):
            raise BreadthError(f"응답 모양이 다름 — 열이 {len(COLUMNS)}개인 목록이 아님")
        rows.append(dict(zip(COLUMNS, values)))
    return rows


def summarize(rows: list[dict], session: date) -> dict:
    """저장 조건(모듈 설명)을 보고 창마다 셉니다. '위'는 종가가 이동평균보다 클 때만입니다(같으면 위가 아님)."""
    if not MIN_ROWS <= len(rows) <= MAX_ROWS:
        raise BreadthError(f"종목 {len(rows)}개 — {MIN_ROWS}~{MAX_ROWS}개가 아님")
    if any(row["current_session"] == "market" for row in rows):
        raise BreadthError("장중 응답(current_session=market) — 종가가 아님")
    sessions = Counter(_session_of(row["time"]) for row in rows)
    if sessions[session.isoformat()] * 100 < len(rows) * SAME_SESSION_PCT:
        found, count = sessions.most_common(1)[0]
        raise BreadthError(f"기다린 세션 {session.isoformat()}의 봉이 {sessions[session.isoformat()]}/{len(rows)}개 — "
                           f"가장 많은 세션은 {found or '모름'}({count}개)")
    return {
        "contract": CONTRACT,
        "source": SOURCE,
        "session": session.isoformat(),
        "total": len(rows),
        "minValid": MIN_VALID,
        "windows": {str(window): _window(rows, f"SMA{window}") for window in WINDOWS},
    }


def _session_of(bar_time) -> str | None:
    number = to_float(bar_time)
    return trade_date(None if number is None else int(number), "America/New_York")


def _window(rows: list[dict], column: str) -> dict:
    pairs = [(row["name"], to_float(row["close"]), to_float(row[column])) for row in rows]
    known = [(close, average) for _, close, average in pairs if close is not None and average is not None]
    enough = len(known) >= MIN_VALID
    above = sum(1 for close, average in known if close > average) if enough else None
    return {
        "valid": len(known),
        "above": above,
        "pct": round(above / len(known) * 100, 2) if enough else None,
        "missing": sorted(str(name) for name, close, average in pairs if close is None or average is None),
    }
