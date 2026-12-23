"""
tests/test_krx_futures.py
KRX 선물 파생 계산 회귀 테스트.

2026-09-11에 실제로 났던 사고를 고정합니다: KRX 응답에 FLUC_RT가 없으면
파서가 0.0으로 메웠고, 화면이 매일 "+0.00%"를 보여줬으며, 국면 판정이
`등락률 >= 0`을 쓰기 때문에 **하락한 날에도 '신규 롱'(강세)** 으로 뒤집혔습니다.
"""
from __future__ import annotations

import pytest

from app import krcalendar
from app.services import krx


def _rows(*closes, open_interest=None):
    rows = []
    for index, close in enumerate(closes):
        rows.append({
            "date": f"2026-09-{index + 1:02d}",
            "futuresClose": close,
            "changePct": None,
            "changePctReported": None,
            "volume": 100.0,
            "openInterest": (open_interest[index] if open_interest else 300000.0),
            "oiChange": None,
            "theoryPrice": None,
            "marketBasis": None,
            "contractName": "KOSPI 200 F 202609",
            "marketPhase": krx.PHASE_UNKNOWN,
            "cotOiIndex": None,
        })
    return rows


def _dated(*days):
    """(날짜, 종가, 미결제약정)마다 한 행 — 날짜 사이가 비는 시계열."""
    rows = _rows(*[close for _, close, _ in days], open_interest=[oi for _, _, oi in days])
    for row, (day, _, _) in zip(rows, days):
        row["date"] = day
    return rows


def test_change_pct_is_computed_from_closes():
    rows = _rows(1112.00, 1088.30)
    krx._derive_series(rows)

    # 1112.00 → 1088.30 = -2.13%
    assert rows[1]["changePct"] == pytest.approx(-2.1312, abs=1e-3)


def test_falling_day_is_never_labelled_long_accumulation():
    rows = _rows(1112.00, 1088.30, open_interest=[300000.0, 310000.0])
    krx._derive_series(rows)

    assert rows[1]["marketPhase"] == "신규 숏 (Short Accumulation)"


def test_missing_change_pct_yields_unknown_phase():
    assert krx.diagnose_phase(None, 1000.0) == krx.PHASE_UNKNOWN
    assert krx.diagnose_phase(1.2, None) == krx.PHASE_UNKNOWN


def test_phase_matrix():
    assert krx.diagnose_phase(1.0, 100.0) == "신규 롱 (Long Accumulation)"
    assert krx.diagnose_phase(1.0, -100.0) == "숏 커버링 (Short Covering)"
    assert krx.diagnose_phase(-1.0, 100.0) == "신규 숏 (Short Accumulation)"
    assert krx.diagnose_phase(-1.0, -100.0) == "롱 청산 (Long Liquidation)"


def test_first_row_uses_reported_value_when_available():
    rows = _rows(1100.0)
    rows[0]["changePctReported"] = 0.55
    krx._derive_series(rows)

    assert rows[0]["changePct"] == pytest.approx(0.55)


def test_reported_value_is_kept_for_cross_checking():
    rows = _rows(1000.0, 1010.0)
    rows[1]["changePctReported"] = 1.0
    krx._derive_series(rows)

    assert rows[1]["changePct"] == pytest.approx(1.0)
    assert rows[1]["changePctReported"] == pytest.approx(1.0)


def test_cot_oi_index_is_percentile_within_window():
    rising = _rows(*[1000.0] * 10, open_interest=[100.0 * (day + 1) for day in range(10)])
    falling = _rows(*[1000.0] * 10, open_interest=[100.0 * (10 - day) for day in range(10)])
    short = _rows(1000.0, 1005.0, 1010.0, open_interest=[100.0, 200.0, 300.0])
    for rows in (rising, falling, short):
        krx._derive_series(rows)

    assert rising[-1]["cotOiIndex"] == pytest.approx(100.0)
    assert falling[-1]["cotOiIndex"] == pytest.approx(0.0)
    assert [row["cotOiIndex"] for row in short] == [None] * 3      # 표본이 모자라면 값을 내지 않음(QA-1119)


def test_QA_1119_COT_OI_Index는_같은_월물의_값만으로_매기고_10거래일이_쌓이기_전에는_비운다():
    """만기로 근월물이 바뀌면 OI의 크기가 통째로 달라집니다 — 앞 월물의 범위로 새 월물의 자리를 매기지 않습니다."""
    before = [150_000.0 + 1_000 * day for day in range(15)]
    after = [120_000.0, 121_000.0, 122_500.0, 123_000.0, 124_500.0, 124_000.0, 125_500.0, 126_000.0, 127_000.0, 126_500.0, 128_000.0, 127_500.0]
    rows = _rows(*[1000.0] * 27, open_interest=before + after)
    for row in rows[15:]:
        row["contractName"] = "KOSPI 200 F 202612"

    krx._derive_series(rows)

    assert [row["cotOiIndex"] for row in rows[15:24]] == [None] * 9
    assert rows[24]["cotOiIndex"] == pytest.approx(92.9)
    assert rows[26]["cotOiIndex"] == pytest.approx(93.8)
    assert rows[14]["cotOiIndex"] == pytest.approx(100.0)      # 만기 전날까지는 앞 월물의 범위


def test_QA_1119_COT_OI_Index는_같은_월물이라도_최근_20거래일의_범위로만_매긴다():
    rows = _rows(*[1000.0] * 25, open_interest=[500_000.0] * 4 + [100_000.0 + 1_000 * day for day in range(21)])

    krx._derive_series(rows)

    assert rows[22]["cotOiIndex"] == pytest.approx(4.5)        # 창에 500,000이 하나 남음(18,000 ÷ 400,000)
    assert rows[23]["cotOiIndex"] == pytest.approx(100.0)      # 500,000이 창에서 빠짐 — 오르는 값의 맨 위


def test_QA_1118_거래일_하루를_못_받은_다음_행은_이틀_치를_하루_변화로_내지_않는다():
    """
    날짜별 요청 하나가 실패하면 휴장일과 똑같이 빈 응답이라 그 날이 소리 없이 빠집니다. 그다음 행을 두 거래일 앞과 견주면 이틀 치
    변화가 하루 변화로 나가고 국면도 뒤집힙니다(11-25를 못 받으면 11-26이 +0.28%·신규 롱이 아니라 -6.60%·신규 숏).
    """
    rows = _dated(("2026-11-23", 1000.0, 300_000.0), ("2026-11-24", 1010.0, 301_000.0), ("2026-11-26", 943.35, 306_690.0))
    rows[2]["changePctReported"] = 0.28

    krx._derive_series(rows)

    assert rows[1]["changePct"] == pytest.approx(1.0) and rows[1]["oiChange"] == 1_000.0
    assert rows[2]["changePct"] == pytest.approx(0.28)         # KRX가 그날 하루 변화로 보고한 값
    assert rows[2]["oiChange"] is None
    assert rows[2]["marketPhase"] == krx.PHASE_UNKNOWN

    rows = _dated(("2026-11-24", 1010.0, 301_000.0), ("2026-11-26", 943.35, 306_690.0))
    krx._derive_series(rows)
    assert rows[1]["changePct"] is None                        # 보고값도 없으면 모름


def test_QA_1118_주말과_휴장일을_건넌_행은_지금처럼_계산한다():
    """금요일 → 월요일, 공휴일(2026-12-25), 연말 휴장일(2026-12-31)과 새해 첫날은 빠진 거래일이 아닙니다."""
    before = krcalendar.holidays()
    krcalendar.set_holidays({"2026-12-25", "2027-01-01"})
    try:
        rows = _dated(("2026-12-18", 1000.0, 300_000.0), ("2026-12-21", 1010.0, 301_000.0),      # 금 → 월
                      ("2026-12-22", 1010.0, 301_000.0), ("2026-12-23", 1010.0, 301_000.0),
                      ("2026-12-24", 1010.0, 301_000.0), ("2026-12-28", 1020.1, 299_000.0),      # 성탄절 + 주말
                      ("2026-12-29", 1020.1, 299_000.0), ("2026-12-30", 1020.1, 299_000.0),
                      ("2027-01-04", 1009.899, 300_000.0))                                       # 연말 휴장 + 새해 + 주말
        krx._derive_series(rows)
    finally:
        krcalendar.set_holidays(before)

    assert [rows[i]["changePct"] for i in (1, 5, 8)] == [pytest.approx(1.0), pytest.approx(1.0), pytest.approx(-1.0)]
    assert [rows[i]["oiChange"] for i in (1, 5, 8)] == [1_000.0, -2_000.0, 1_000.0]
    assert all(row["marketPhase"] != krx.PHASE_UNKNOWN for row in rows[1:])


def test_parse_day_returns_none_when_change_field_absent():
    """FLUC_RT가 없으면 None으로 둡니다. 0.0으로 메우지 않습니다."""
    parsed = krx._parse_futures_day("20260911", [
        {"ISU_NM": "코스피200 F 202609", "TDD_CLSPRC": "1,088.30",
         "ACC_TRDVOL": "120,000", "ACC_OPNINT_QTY": "310,000"},
    ])

    assert parsed["reportedPct"] is None
    assert parsed["close"] == pytest.approx(1088.30)


def test_parse_day_picks_most_traded_contract_and_skips_other_products():
    rows = [
        {"ISU_NM": "미니 코스피200 F 202609", "TDD_CLSPRC": "1,088.00",
         "ACC_TRDVOL": "900,000"},
        {"ISU_NM": "코스피200 F 202612", "TDD_CLSPRC": "1,090.00",
         "ACC_TRDVOL": "1,000"},
        {"ISU_NM": "코스피200 F 202609", "TDD_CLSPRC": "1,088.30",
         "ACC_TRDVOL": "500,000"},
    ]
    parsed = krx._parse_futures_day("20260911", rows)

    assert parsed["close"] == pytest.approx(1088.30)   # 미니는 제외
    assert "미니" not in parsed["contractName"]


def test_fallback_marks_estimate_and_refuses_to_invent_open_interest(monkeypatch):
    """
    KODEX 200 기반 폴백은 **가격 추정치**입니다. 미결제약정·베이시스는
    만들어내지 않습니다(구버전은 sin/linspace로 합성했습니다).
    """
    import pandas as pd

    class FakeTicker:
        def __init__(self, symbol):
            self.symbol = symbol

        def history(self, period):
            index = pd.date_range("2026-09-01", periods=10, freq="B")
            return pd.DataFrame({"Close": [36000.0 + i * 10 for i in range(10)]}, index=index)

    monkeypatch.setattr(krx.yf, "Ticker", FakeTicker)

    payload = krx._fallback_from_kodex(5)

    assert payload["isEstimated"] is True
    assert payload["rows"], "추정치 행이 있어야 합니다"
    for row in payload["rows"]:
        assert row["openInterest"] is None
        assert row["marketBasis"] is None
        assert row["marketPhase"] == krx.PHASE_UNKNOWN
        assert "추정" in row["contractName"]


@pytest.mark.xfail(strict=True, reason="QA-1131 재현 — 값이 1,000을 넘으면 받은 종목과 상관없이 100으로 나눔")
def test_QA_1131_추정치의_배율은_값의_크기가_아니라_받은_종목으로_정한다(monkeypatch):
    """
    KODEX 200(지수의 약 100배 가격)이 비면 코스피200 지수로 넘어갑니다. 지수는 배율이 필요 없는데, 1,000을 넘은 지수를 KODEX로 보면
    선물 종가가 10.48로 나갑니다.
    """
    import pandas as pd

    index_closes = [1091.5, 1080.0, 1071.25, 1060.5, 1052.0, 1048.25]
    closes = {"069500.KS": [], "^KS200": index_closes}

    class FakeTicker:
        def __init__(self, symbol):
            self.symbol = symbol

        def history(self, period):
            values = closes[self.symbol]
            return pd.DataFrame({"Close": values}, index=pd.date_range("2026-10-05", periods=len(values), freq="B"))

    monkeypatch.setattr(krx.yf, "Ticker", FakeTicker)

    assert [row["futuresClose"] for row in krx._fallback_from_kodex(40)["rows"]] == index_closes

    closes["069500.KS"] = [price * 100 for price in index_closes]
    assert [row["futuresClose"] for row in krx._fallback_from_kodex(40)["rows"]] == index_closes     # KODEX 200이면 100으로 나눔

    closes["069500.KS"] = [900.0] * 6
    assert krx._fallback_from_kodex(40)["rows"][-1]["futuresClose"] == pytest.approx(9.0)            # 값이 작아도 KODEX의 배율


def test_daum_trend_is_contract_based_only():
    """
    Daum은 금액(억원)을 제공하지 않습니다. 계약수 기준만 다루며 단위를
    명시합니다(예전 '금액' 모드는 값을 1억으로 나눠 전부 0이 됐습니다).
    """
    payload = krx._empty_trend()
    assert payload["measure"] == "CONTRACT"
    assert payload["unit"] == "계약"


def test_missing_volume_or_open_interest_is_unknown_not_zero():
    """
    KRX가 필드 이름을 바꾸거나 빈 값을 주면 0.0으로 메워졌고, 그 0.0이 40일 이력 위에
    upsert돼 미결제약정 이력이 0으로 덮였습니다. 0.0 - 직전 OI = 음수 → "롱 청산"처럼
    국면까지 지어냈습니다. 모르면 None이고 국면은 '판정 불가'입니다.
    """
    parsed = krx._parse_futures_day("20260911", [
        {"ISU_NM": "코스피200 F 202609", "TDD_CLSPRC": "1,088.30", "ACC_TRDVOL": ""},
    ])
    assert parsed["volume"] is None
    assert parsed["openInterest"] is None

    rows = _rows(1100.0, 1088.3, open_interest=[300000.0, None])
    krx._derive_series(rows)
    assert rows[1]["oiChange"] is None
    assert rows[1]["marketPhase"] == krx.PHASE_UNKNOWN
    assert rows[1]["cotOiIndex"] is None


def test_QA035_근월물이_바뀐_날은_미결제약정_변화를_모른다():
    """
    근월물은 그날 거래량 1위로 고릅니다. 만기 무렵 거래가 다음 월물로 옮겨 가면 9월물 OI와 12월물 OI의 차를 '변화'로
    계산해 수십만 계약이 청산된 것처럼 보이고, 국면이 거짓으로 판정됐습니다. 등락률은 KRX가 그 계약 기준으로 보고한 값을 씁니다.
    """
    rows = _rows(1112.00, 1120.00, open_interest=[300000.0, 150000.0])
    rows[1]["contractName"] = "KOSPI 200 F 202612"
    rows[1]["changePctReported"] = 0.35

    krx._derive_series(rows)

    assert rows[1]["oiChange"] is None
    assert rows[1]["changePct"] == pytest.approx(0.35)
    assert rows[1]["marketPhase"] == krx.PHASE_UNKNOWN


def test_QA035_KRX가_잠깐_실패해도_하루_안의_확정치를_추정치로_덮지_않는다(store, monkeypatch):
    from app import catalog, tasks

    confirmed = {"isEstimated": False, "rows": _rows(1112.0, 1120.0)}
    store.put_snapshot(catalog.SNAP_KRX_FUTURES, confirmed, status="ok")
    monkeypatch.setattr(tasks.krx_service, "collect_futures_history",
                        lambda days: {"isEstimated": True, "rows": _rows(1100.0)})

    with pytest.raises(tasks.EmptyResult):
        tasks.task_krx_futures()

    assert store.read_snapshot(catalog.SNAP_KRX_FUTURES).payload["isEstimated"] is False
