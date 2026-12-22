"""
순유동성 저장본의 componentDates(ADR 0061) — rows는 앞 값으로 채워 끝 날짜가 늘 새것이라, 원 시계열마다의 끝 날짜를 채우기 전에 남깁니다.
값은 지어낸 것입니다.
"""
from app.services import liquidity


def _collect(monkeypatch, series: dict):
    monkeypatch.setattr(
        liquidity.fred, "collect_series_with_reason",
        lambda sid, _years: (series[sid], None if series[sid] else "HTTP 500"),
    )
    return liquidity.collect_fed_liquidity(1)


def test_component_dates_are_taken_before_forward_fill(monkeypatch):
    payload = _collect(monkeypatch, {
        "WALCL": [{"date": "2026-12-02", "value": 100.0}, {"date": "2026-12-09", "value": 110.0}],
        # 끝 값이 비어 있는 날은 자료가 아닙니다.
        "WTREGEN": [{"date": "2026-12-02", "value": 10.0}, {"date": "2026-12-09", "value": None}],
        "RRPONTSYD": [{"date": "2026-12-02", "value": 1.0}, {"date": "2026-12-18", "value": 2.0}],
    })

    assert payload["rows"][-1]["date"] == "2026-12-18"
    assert payload["componentDates"] == {"WALCL": "2026-12-09", "WTREGEN": "2026-12-02", "RRPONTSYD": "2026-12-18"}


def test_failed_collection_has_no_component_dates(monkeypatch):
    payload = _collect(monkeypatch, {
        "WALCL": [], "WTREGEN": [{"date": "2026-12-02", "value": 10.0}], "RRPONTSYD": [{"date": "2026-12-02", "value": 1.0}],
    })

    assert payload["rows"] == []
    assert "componentDates" not in payload
