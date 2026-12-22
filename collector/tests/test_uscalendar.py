"""
tests/test_uscalendar.py
미국 증시 휴장일(app/uscalendar — ADR 0040). 백엔드 UsMarketCalendarTest와 같은 해의 같은 날짜를 대조합니다.

고정하는 규칙
  1. 2024~2027 휴장일이 정확히 NYSE 공지와 같은 목록(백엔드·화면 규칙과 같음 — 임시 휴장은 담지 않음).
  2. 신정이 토요일이면 전년 12-31(금)은 쉬지 않는다(NYSE Rule 7.2).
  3. 거래일 = 평일이고 휴장일이 아님. 주말은 휴장일 목록에 없다.
  4. 마지막으로 끝난 세션 = 거래일의 뉴욕 16:15부터 그날, 그 밖은 앞 거래일. 조기 폐장일도 16:15까지 기다린다. 시간대 없는 시각은 받지 않는다.
"""
from __future__ import annotations

from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

import pytest

from app import uscalendar
from app.tasks import paper


def _holidays_of(year: int) -> list[str]:
    day = date(year, 1, 1)
    out = []
    while day.year == year:
        if uscalendar.is_holiday(day):
            out.append(day.isoformat())
        day += timedelta(days=1)
    return out


@pytest.mark.parametrize("year, expected", [
    (2024, ["2024-01-01", "2024-01-15", "2024-02-19", "2024-03-29", "2024-05-27",
            "2024-06-19", "2024-07-04", "2024-09-02", "2024-11-28", "2024-12-25"]),
    # 2025-01-09(카터 애도일 임시 휴장)은 규칙 밖이라 없습니다(모듈 설명의 한계).
    (2025, ["2025-01-01", "2025-01-20", "2025-02-17", "2025-04-18", "2025-05-26",
            "2025-06-19", "2025-07-04", "2025-09-01", "2025-11-27", "2025-12-25"]),
    (2026, ["2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25",
            "2026-06-19", "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25"]),
    (2027, ["2027-01-01", "2027-01-18", "2027-02-15", "2027-03-26", "2027-05-31",
            "2027-06-18", "2027-07-05", "2027-09-06", "2027-11-25", "2027-12-24"]),
])
def test_그해_휴장일이_백엔드와_같은_목록(year, expected):
    assert _holidays_of(year) == expected


def test_신정이_토요일이면_전년_12월_31일은_개장():
    # 2022-01-01·2028-01-01이 토요일.
    assert date(2022, 1, 1).weekday() == 5 and date(2028, 1, 1).weekday() == 5
    assert not uscalendar.is_holiday(date(2021, 12, 31)) and uscalendar.is_trading_day(date(2021, 12, 31))
    assert not uscalendar.is_holiday(date(2027, 12, 31)) and uscalendar.is_trading_day(date(2027, 12, 31))


def test_거래일은_평일이고_휴장일이_아닌_날():
    assert uscalendar.is_trading_day(date(2026, 11, 13))          # 금
    assert not uscalendar.is_trading_day(date(2026, 11, 14))      # 토
    assert not uscalendar.is_trading_day(date(2026, 11, 15))      # 일
    assert not uscalendar.is_trading_day(date(2026, 11, 26))      # 추수감사절
    assert uscalendar.is_trading_day(date(2026, 11, 27))          # 추수감사절 다음 날(조기 폐장이지만 거래일)
    assert not uscalendar.is_holiday(date(2026, 11, 14))          # 주말은 휴장일 목록에 없음


def test_앞_거래일은_주말과_휴장일을_건너뛴다():
    assert uscalendar.previous_trading_day(date(2026, 12, 22)) == date(2026, 12, 21)
    assert uscalendar.previous_trading_day(date(2026, 12, 21)) == date(2026, 12, 18)      # 월 → 금
    assert uscalendar.previous_trading_day(date(2026, 12, 28)) == date(2026, 12, 24)      # 월 → 성탄절(금)·주말을 건너 목
    assert uscalendar.previous_trading_day(date(2027, 1, 4)) == date(2026, 12, 31)        # 월 → 신정(금)·주말을 건너 전년 목


# ==============================================================================
# 마지막으로 끝난 세션 (계약서 2026-12-22 §1-4 — 시장 폭·연방기금선물이 함께 씀)
# ==============================================================================
_NY = ZoneInfo("America/New_York")


def _ny(text: str) -> datetime:
    return datetime.fromisoformat(text).replace(tzinfo=_NY)


@pytest.mark.parametrize("now, expected", [
    # 16:15 앞뒤 — 그 순간부터 그날(장부 이력의 확정 종가 기준과 같은 경계)
    ("2026-12-22T16:14:59", "2026-12-21"),
    ("2026-12-22T16:15:00", "2026-12-22"),
    ("2026-12-22T23:59:59", "2026-12-22"),
    ("2026-12-23T00:00:00", "2026-12-22"),       # 자정을 넘기면 날짜는 바뀌어도 세션은 그대로
    ("2026-12-23T05:15:00", "2026-12-22"),       # 다음 날 5시 회차가 보는 세션
    # 주말 — 금요일 밤부터 월요일 마감 전까지 금요일 세션
    ("2026-12-18T18:15:00", "2026-12-18"),
    ("2026-12-19T18:15:00", "2026-12-18"),       # 토 18시 — 16:15이 지났어도 토요일은 세션이 아님
    ("2026-12-20T21:15:00", "2026-12-18"),
    ("2026-12-21T16:14:59", "2026-12-18"),
    # 휴장일(평일) — 추수감사절 목요일
    ("2026-11-26T18:15:00", "2026-11-25"),
    # 조기 폐장일(13:00) — 폐장 뒤에도 16:15까지는 앞 세션
    ("2026-11-27T13:30:00", "2026-11-25"),
    ("2026-11-27T16:14:59", "2026-11-25"),
    ("2026-11-27T16:15:00", "2026-11-27"),
    ("2026-12-24T13:30:00", "2026-12-23"),
    ("2026-12-24T16:15:00", "2026-12-24"),
    ("2026-12-25T18:15:00", "2026-12-24"),       # 성탄절(금)
    ("2026-12-28T16:14:59", "2026-12-24"),       # 휴장일과 주말을 함께 건넘
    ("2026-12-28T16:15:00", "2026-12-28"),
    # 해를 넘김 — 신정(금)·주말 뒤 월요일 마감 전
    ("2026-12-31T18:15:00", "2026-12-31"),
    ("2027-01-04T10:00:00", "2026-12-31"),
    # 신정이 토요일인 해의 전년 12-31(금)은 개장
    ("2027-12-31T16:15:00", "2027-12-31"),
])
def test_마지막으로_끝난_세션(now, expected):
    assert uscalendar.last_finished_session(_ny(now)) == date.fromisoformat(expected)


def test_마지막으로_끝난_세션은_시각의_시간대와_상관없이_같다():
    seoul = ZoneInfo("Asia/Seoul")
    # 표준시(뉴욕 = UTC−5) — 16:15 ET = 21:15Z = 다음 날 06:15 KST
    assert uscalendar.last_finished_session(datetime(2026, 12, 22, 21, 14, 59, tzinfo=timezone.utc)) == date(2026, 12, 21)
    assert uscalendar.last_finished_session(datetime(2026, 12, 22, 21, 15, tzinfo=timezone.utc)) == date(2026, 12, 22)
    assert uscalendar.last_finished_session(datetime(2026, 12, 23, 6, 14, 59, tzinfo=seoul)) == date(2026, 12, 21)
    assert uscalendar.last_finished_session(datetime(2026, 12, 23, 6, 15, tzinfo=seoul)) == date(2026, 12, 22)
    # 서머타임(뉴욕 = UTC−4) — 16:15 ET = 20:15Z = 다음 날 05:15 KST
    assert uscalendar.last_finished_session(datetime(2026, 7, 14, 20, 14, 59, tzinfo=timezone.utc)) == date(2026, 7, 13)
    assert uscalendar.last_finished_session(datetime(2026, 7, 14, 20, 15, tzinfo=timezone.utc)) == date(2026, 7, 14)
    assert uscalendar.last_finished_session(datetime(2026, 7, 15, 5, 15, tzinfo=seoul)) == date(2026, 7, 14)


def test_시간대_없는_시각은_받지_않는다():
    """짐작하면 KST인 이 PC와 UTC인 서버가 서로 다른 세션을 답합니다 — 조용히 하루 어긋나는 대신 바로 실패합니다."""
    with pytest.raises(ValueError, match="시간대"):
        uscalendar.last_finished_session(datetime(2026, 12, 22, 21, 15))


@pytest.mark.parametrize("year", [2019, 2028, 2035, 2060])
def test_대조한_해_밖에서도_거래일_규칙_그대로_센다(year):
    """휴장일은 해마다 규칙으로 세므로 '달력이 없는 해'가 없습니다 — is_trading_day와 같은 답(그 해 날마다 16:15 앞뒤)."""
    day = date(year, 1, 1)
    while day.year == year:
        before = uscalendar.last_finished_session(_ny(f"{day.isoformat()}T16:14:59"))
        after = uscalendar.last_finished_session(_ny(f"{day.isoformat()}T16:15:00"))
        assert before == uscalendar.previous_trading_day(day) and uscalendar.is_trading_day(before) and before < day
        assert after == (day if uscalendar.is_trading_day(day) else before)
        day += timedelta(days=1)


def test_끝났다고_보는_시각은_장부_이력의_확정_종가_기준과_같다():
    """tasks/paper.latest_final_date(마감 + 15분)와 어긋나면 같은 저녁에 '확정 종가'와 '끝난 세션'이 서로 다른 날을 가리킵니다."""
    close = datetime.combine(date(2026, 12, 22), paper.US_CLOSE) + paper.FINAL_DELAY
    assert uscalendar.SESSION_FINISHED_AT == close.time()
    for now in (_ny("2026-12-22T16:14:59"), _ny("2026-12-22T16:15:00")):       # 화요일 — 앞날도 거래일이라 두 함수의 답이 같음
        assert uscalendar.last_finished_session(now).isoformat() == paper.latest_final_date(now)
