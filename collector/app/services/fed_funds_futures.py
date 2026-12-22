"""
app/services/fed_funds_futures.py
연방기금선물(30일, CBOT ZQ) 13개월의 순수 계산 — 종목 이름, 봉 고르기, 달마다의 줄, 지금 정책금리(ADR 0061). 외부 호출과 저장은 태스크가 합니다.

``impliedRate = 100 − 종가``는 **그 달 하루하루 실효금리(EFFR)의 평균**에 대한 선물 가격입니다. 회의가 달 중간에 있으면 회의 앞뒤 금리가 한 값에
섞입니다. 확률은 만들지 않습니다(가격에서 확률을 내려면 가정이 더 필요함). 거래량은 Yahoo 값이 날마다 같아 믿을 수 없어 싣지 않습니다.
"""
from __future__ import annotations

import math
from datetime import date

from .. import uscalendar
from .us_calendar import FOMC_MEETINGS, FOMC_THROUGH

SOURCE = "Yahoo Finance"

# 받는 달 수 — 세션의 달부터.
MONTHS = 13
# 거래소의 월 글자(1월부터 12월).
MONTH_CODES = "FGHJKMNQUVXZ"
# '일주일 전' 값 — 이만큼 앞 거래일의 종가.
WEEK_SESSIONS = 5


def contracts(session: date) -> list[tuple[str, str]]:
    """``session``(뉴욕)의 달부터 13개월의 (달 'YYYY-MM', Yahoo 종목). 예: 2026-12 → ``ZQZ26.CBT``."""
    out = []
    for offset in range(MONTHS):
        years, month_index = divmod(session.month - 1 + offset, 12)
        year = session.year + years
        out.append((f"{year}-{month_index + 1:02d}", f"ZQ{MONTH_CODES[month_index]}{year % 100:02d}.CBT"))
    return out


def close_on(frame: dict | None, day: date) -> float | None:
    """그 날짜 봉의 종가 — 없거나 가격으로 볼 수 없으면(0 이하·숫자 아님) None. 다른 날의 종가로 대신하지 않습니다."""
    if not frame:
        return None
    price = dict(zip(frame.get("dates") or [], frame.get("close") or [])).get(day.isoformat())
    if price is None or not math.isfinite(price) or price <= 0:
        return None
    return round(price, 4)        # Yahoo 실수의 끝자리 찌꺼기만 없앰(호가 단위 0.0025)


def implied_rate(price: float | None) -> float | None:
    """``100 − 종가``(%, 소수 셋째 자리)."""
    return None if price is None else round(100 - price, 3)


def month_rows(frames: dict, session: date) -> list[dict]:
    """
    달마다의 줄. ``session``과 그 5거래일 앞 날짜의 봉만 집어 쓰므로, 뉴욕 18시에 열린 다음 세션의 봉처럼 끝나지 않은 날의 값은 들어오지 않습니다.
    ``session``의 봉이 없는 종목은 ``price``가 None입니다(옛 종가로 채우지 않음).
    """
    week_ago = session
    for _ in range(WEEK_SESSIONS):
        week_ago = uscalendar.previous_trading_day(week_ago)
    rows = []
    for month, symbol in contracts(session):
        price = close_on(frames.get(symbol), session)
        rows.append({
            "month": month,
            "symbol": symbol,
            "price": price,
            "impliedRate": implied_rate(price),
            "impliedRateWeekAgo": implied_rate(close_on(frames.get(symbol), week_ago)),
            "meetings": meetings(month),
        })
    return rows


def meetings(month: str) -> list[str] | None:
    """그 달의 FOMC 성명일. 회의가 없는 달은 빈 목록, 상수(us_calendar.FOMC_MEETINGS)가 덮는 마지막 달보다 뒤면 None(모름)."""
    if month > FOMC_THROUGH[:7]:
        return None
    return [statement for _, statement, _ in FOMC_MEETINGS if statement.startswith(month)]


def policy(lower: list[dict], upper: list[dict], effr: list[dict]) -> dict:
    """
    지금 정책금리 — FRED 점 목록(``fred.collect_series``) 셋의 마지막 값과 날짜. 받지 못한 목록([])의 칸만 None입니다.
    목표 하단·상단은 **같은 날짜**의 값을 짝지웁니다 — 하나만 하루 앞서 오면 없던 범위(예: 옛 하단 + 새 상단)가 만들어지기 때문입니다.
    """
    lows, highs = ({point["date"]: point["value"] for point in points} for points in (lower, upper))
    target_as_of = max(lows.keys() & highs.keys() if lows and highs else lows.keys() | highs.keys(), default=None)
    last_effr = effr[-1] if effr else {}
    return {
        "targetLow": lows.get(target_as_of),
        "targetHigh": highs.get(target_as_of),
        "targetAsOf": target_as_of,
        "effr": last_effr.get("value"),
        "effrAsOf": last_effr.get("date"),
    }
