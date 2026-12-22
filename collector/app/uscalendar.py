"""
app/uscalendar.py
미국 증시(NYSE·NASDAQ) 정규장 휴장일 — 백엔드 ``analytics.UsMarketCalendar``·화면 ``lib/marketCalendar.ts``의 ``usMarketHolidays``와 같은 규칙.

수집기는 지금까지 미국 휴장일을 몰랐습니다(장중 스탑 감시는 응답에서 그날 휴장을 배움 — tasks/paper_stopwatch). 사건 뉴스 피드의 '활발한
시간'(ADR 0040 — tasks/news_feeds)이 미국 세션 날짜가 거래일인지 알아야 해서 같은 규칙을 옮겼습니다. 규칙(고정 날짜는 토→금·일→월):
신정(토요일이면 전년 12-31에 쉬지 않음 — NYSE Rule 7.2) · 마틴 루터 킹 데이(1월 셋째 월) · 대통령의 날(2월 셋째 월) · 성금요일 ·
메모리얼 데이(5월 마지막 월) · 준틴스(6-19) · 독립기념일(7-4) · 노동절(9월 첫째 월) · 추수감사절(11월 넷째 목) · 크리스마스(12-25).

'마지막으로 끝난 세션'(:func:`last_finished_session`)은 세션마다 한 번 받는 태스크(시장 폭·연방기금선물 — ADR 0061)가 '무엇을 받아야 하나'를
정할 때 함께 씁니다. 태스크마다 따로 만들지 않습니다.

한계는 백엔드와 같습니다 — 임시 휴장(애도일·허리케인)은 담지 못합니다. 조기 폐장일은 가리지 않고 그날도 보통 날의 마감을 기다립니다.
시험(tests/test_uscalendar.py)은 백엔드 UsMarketCalendarTest와 같은 해(2024~2027)의 같은 날짜를 대조합니다.
"""
from __future__ import annotations

import calendar
from datetime import date, datetime, time, timedelta
from functools import lru_cache
from zoneinfo import ZoneInfo

NEW_YORK = ZoneInfo("America/New_York")
# 그날 세션을 '끝났다'고 보는 뉴욕 시각 — 정규장 마감 16:00 + 여유 15분. 장부 이력의 확정 종가 기준(tasks/paper.latest_final_date)과 같습니다.
SESSION_FINISHED_AT = time(16, 15)

_MONDAY, _THURSDAY, _SATURDAY, _SUNDAY = 0, 3, 5, 6


def _observed(day: date) -> date:
    """토요일이면 전날(금), 일요일이면 다음 날(월)."""
    if day.weekday() == _SATURDAY:
        return day - timedelta(days=1)
    if day.weekday() == _SUNDAY:
        return day + timedelta(days=1)
    return day


def _nth_weekday(year: int, month: int, weekday: int, n: int) -> date:
    first = date(year, month, 1)
    return first + timedelta(days=(weekday - first.weekday()) % 7 + 7 * (n - 1))


def _last_weekday(year: int, month: int, weekday: int) -> date:
    last = date(year, month, calendar.monthrange(year, month)[1])
    return last - timedelta(days=(last.weekday() - weekday) % 7)


def _easter_sunday(year: int) -> date:
    """부활절 일요일(Anonymous Gregorian algorithm) — 백엔드·화면과 같은 식."""
    a = year % 19
    b, c = divmod(year, 100)
    d, e = divmod(b, 4)
    f = (b + 8) // 25
    g = (b - f + 1) // 3
    h = (19 * a + b - d - g + 15) % 30
    i, k = divmod(c, 4)
    l = (32 + 2 * e + 2 * i - h - k) % 7  # noqa: E741 — 알고리즘의 원래 이름
    m = (a + 11 * h + 22 * l) // 451
    month = (h + l - 7 * m + 114) // 31
    day = ((h + l - 7 * m + 114) % 31) + 1
    return date(year, month, day)


@lru_cache(maxsize=32)
def holidays(year: int) -> frozenset[date]:
    """그해 NYSE 정규장 휴장일(평일만 — 주말은 담지 않음)."""
    days: set[date] = set()
    new_year = date(year, 1, 1)
    if new_year.weekday() != _SATURDAY:
        days.add(_observed(new_year))
    days.add(_nth_weekday(year, 1, _MONDAY, 3))          # 마틴 루터 킹 데이
    days.add(_nth_weekday(year, 2, _MONDAY, 3))          # 대통령의 날
    days.add(_easter_sunday(year) - timedelta(days=2))   # 성금요일
    days.add(_last_weekday(year, 5, _MONDAY))            # 메모리얼 데이
    days.add(_observed(date(year, 6, 19)))               # 준틴스
    days.add(_observed(date(year, 7, 4)))                # 독립기념일
    days.add(_nth_weekday(year, 9, _MONDAY, 1))          # 노동절
    days.add(_nth_weekday(year, 11, _THURSDAY, 4))       # 추수감사절
    days.add(_observed(date(year, 12, 25)))              # 크리스마스
    return frozenset(days)


def is_holiday(day: date) -> bool:
    """NYSE 정규장 휴장일인지(주말은 휴장일이 아님 — 거래일 판정은 :func:`is_trading_day`)."""
    return day in holidays(day.year)


def is_trading_day(day: date) -> bool:
    """평일이고 휴장일이 아니면 거래일."""
    return day.weekday() < _SATURDAY and not is_holiday(day)


def previous_trading_day(day: date) -> date:
    """``day``보다 앞선 가장 가까운 거래일."""
    cursor = day - timedelta(days=1)
    while not is_trading_day(cursor):
        cursor -= timedelta(days=1)
    return cursor


def last_finished_session(now: datetime) -> date:
    """
    ``now`` 시점에 끝난 가장 늦은 미국 세션 날짜(뉴욕 날짜). 거래일이고 뉴욕 16:15이 됐으면(그 순간 포함) 그날, 그 밖(마감 전·주말·휴장일)은 앞 거래일.

    조기 폐장일(13:00 마감)도 16:15까지 기다립니다 — 몇 시간 늦을 뿐, 끝나지 않은 세션을 끝났다고 하지는 않습니다. 휴장일은 해마다 규칙으로 세므로
    '달력이 없는 해'가 없고, 임시 휴장일은 거래일로 셉니다(모듈 설명의 한계 — 그날은 받을 자료가 없어 부르는 쪽의 날짜 대조에서 걸러집니다).

    :param now: 시간대가 있는 시각(UTC·KST·뉴욕 무엇이든 같은 답)
    :raises ValueError: 시간대가 없음 — 짐작하면 기계의 시간대(이 PC는 KST, 서버는 UTC)에 따라 세션이 하루 어긋나므로 받지 않습니다
    """
    if now.utcoffset() is None:
        raise ValueError("시간대가 있는 시각이어야 합니다 — 시간대 없는 시각은 어느 세션인지 정할 수 없습니다")
    local = now.astimezone(NEW_YORK)
    today = local.date()
    if is_trading_day(today) and local.time() >= SESSION_FINISHED_AT:
        return today
    return previous_trading_day(today)
