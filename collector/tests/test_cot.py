"""
tests/test_cot.py
CFTC COT 수집 — 주 2회 발표에서도 저장본이 정한 주 수를 덮습니다(QA-1164).

네트워크를 쓰지 않습니다(CFTC의 응답을 흉내 냅니다).
"""
from __future__ import annotations

from datetime import date, timedelta

from app import indicators
from app.services import cot


class _Response:
    def __init__(self, payload):
        self._payload = payload

    def json(self):
        return self._payload


def _report_dates(last: date) -> list[date]:
    """그날까지의 기준일(최신 먼저) — 2026-12-08까지 화요일마다 주 1회, 12-14부터 월·수요일 주 2회."""
    out = []
    day = date(2020, 1, 7)
    while day <= date(2026, 12, 8):
        out.append(day)
        day += timedelta(weeks=1)
    monday = date(2026, 12, 14)
    while monday <= last:
        out += [day for day in (monday, monday + timedelta(days=2)) if day <= last]
        monday += timedelta(weeks=1)
    return out[::-1]


def _cftc(monkeypatch, last: date) -> list[int]:
    """요청한 행 수만큼만 최신부터 돌려주는 CFTC. 요청한 행 수의 목록을 돌려줍니다."""
    asked: list[int] = []

    def answer(params):
        asked.append(params["$limit"])
        return _Response([{"report_date_as_yyyy_mm_dd": f"{day.isoformat()}T00:00:00.000"}
                          for day in _report_dates(last)[:params["$limit"]]]), None

    monkeypatch.setattr(cot, "_get_with_retry", answer)
    return asked


def test_QA1164_주_2회_발표에서도_정한_주_수를_덮는다(monkeypatch):
    _cftc(monkeypatch, date(2028, 6, 28))

    dates = [row["date"] for row in cot.collect_contract("13874A", indicators.COT_WEEKS)]

    assert dates[-3:] == ["2028-06-21", "2028-06-26", "2028-06-28"], "받은 행은 솎지 않음"
    assert dates[0] == "2025-04-29", "최신 기준일에서 166주 앞(2025-04-23) 뒤의 첫 행"


def test_QA1164_주_1회였던_기간이_많아도_정한_주_수까지만_남긴다(monkeypatch):
    asked = _cftc(monkeypatch, date(2026, 12, 21))

    dates = [row["date"] for row in cot.collect_contract("13874A", indicators.COT_WEEKS)]

    assert asked == [332]
    assert dates[0] == "2023-10-17", "최신 기준일에서 166주 앞은 2023-10-16(월)"
    assert dates[-4:] == ["2026-12-08", "2026-12-14", "2026-12-16", "2026-12-21"]
