"""
tests/test_fed_funds_futures.py
연방기금선물 13개월(태스크 fed_funds_futures — ADR 0061). 종목 이름과 연도 넘김, 묻는 때(뉴욕 날짜·시각·세션), 저장 조건, FOMC 날짜, FRED 칸.
오래 가는 사실(등록·자리·Yahoo 표시·저장본 이름·쓰는 모듈)은 test_task_registry.py·test_yahoo_budget.py·test_table_ownership.py에 있습니다.

외부 네트워크·DB에 나가지 않습니다(종가·FRED·저장본은 스텁이고, 가격과 금리는 모두 지어낸 값).
"""
from __future__ import annotations

from datetime import date, datetime, timedelta
from types import SimpleNamespace
from zoneinfo import ZoneInfo

import pytest

from app import catalog, tasks
from app.services import fed_funds_futures as service, us_calendar
from app.tasks import fed_funds_futures as task_module

NEW_YORK = ZoneInfo("America/New_York")
MONDAY = date(2026, 12, 21)
TUESDAY = date(2026, 12, 22)          # 월요일 세션을 묻는 날


def _ny(day: date, hour: int, minute: int = 15) -> datetime:
    return datetime(day.year, day.month, day.day, hour, minute, tzinfo=NEW_YORK)


def _frames(session: date, bars: dict[str, float], count: int = 13) -> dict:
    """앞에서부터 ``count``개 종목이 모두 같은 봉을 가진 응답(종가는 지어낸 값)."""
    return {symbol: {"dates": list(bars), "close": list(bars.values())} for _, symbol in service.contracts(session)[:count]}


class World:
    """태스크 바깥(시계·저장본·Yahoo·FRED)의 스텁."""

    def __init__(self, monkeypatch, now: datetime, frames=None, stored=None, fred=None, error=None):
        self.asked: list[tuple] = []
        self.fred_asked: list[tuple[str, int]] = []
        self.saved: dict[str, dict] = {}
        self.fred = fred if fred is not None else {
            "DFEDTARL": [{"date": "2026-12-20", "value": 1.0}, {"date": "2026-12-21", "value": 1.0}],
            "DFEDTARU": [{"date": "2026-12-20", "value": 1.25}, {"date": "2026-12-21", "value": 1.25}],
            "EFFR": [{"date": "2026-12-17", "value": 1.13}, {"date": "2026-12-18", "value": 1.14}],
        }

        def closes(symbols, period):
            self.asked.append((symbols, period))
            return {"tickers": frames or {}, "error": error}

        def series(series_id, period_years=10):
            self.fred_asked.append((series_id, period_years))
            return self.fred.get(series_id, [])

        monkeypatch.setattr(task_module, "_now", lambda: now)
        monkeypatch.setattr(task_module.sector_service, "collect_daily_closes", closes)
        monkeypatch.setattr(task_module.fred_service, "collect_series", series)
        monkeypatch.setattr(tasks.store, "read_snapshot",
                            lambda name: SimpleNamespace(payload=stored) if stored and name == catalog.SNAP_FED_FUNDS_FUTURES else None)
        monkeypatch.setattr(tasks.store, "put_snapshot", lambda name, payload, **kw: self.saved.__setitem__(name, payload))


# ------------------------------------------------------------------ 종목 이름
def test_종목은_세션의_달부터_13개월이고_월_글자와_연도가_넘어간다():
    got = service.contracts(date(2026, 12, 31))
    assert got == [
        ("2026-12", "ZQZ26.CBT"), ("2027-01", "ZQF27.CBT"), ("2027-02", "ZQG27.CBT"), ("2027-03", "ZQH27.CBT"),
        ("2027-04", "ZQJ27.CBT"), ("2027-05", "ZQK27.CBT"), ("2027-06", "ZQM27.CBT"), ("2027-07", "ZQN27.CBT"),
        ("2027-08", "ZQQ27.CBT"), ("2027-09", "ZQU27.CBT"), ("2027-10", "ZQV27.CBT"), ("2027-11", "ZQX27.CBT"),
        ("2027-12", "ZQZ27.CBT"),
    ]


def test_12월_31일_세션의_첫_달은_해가_넘어간_날에_물어도_12월(monkeypatch):
    # 묻는 때는 뉴욕 01-01 05:15(휴장일) — 첫 달을 오늘 날짜(뉴욕이든 KST든)로 정하면 1월물부터 받게 됩니다.
    session = date(2026, 12, 31)
    now = _ny(date(2027, 1, 1), 5).astimezone(ZoneInfo("Asia/Seoul"))
    world = World(monkeypatch, now, _frames(session, {"2026-12-31": 98.9}))

    tasks.task_fed_funds_futures()

    assert world.asked[0][0][0] == "ZQZ26.CBT" and len(world.asked[0][0]) == 13
    saved = world.saved[catalog.SNAP_FED_FUNDS_FUTURES]
    assert saved["session"] == "2026-12-31" and saved["months"][0]["month"] == "2026-12"


# ------------------------------------------------------------------ 때
@pytest.mark.parametrize("now, session", [
    (_ny(TUESDAY, 5, 0), MONDAY), (_ny(TUESDAY, 5), MONDAY),
    (_ny(TUESDAY, 6), MONDAY), (_ny(TUESDAY, 6, 59), MONDAY),        # 5시에 받지 못했거나 그 회차가 6시까지 밀림
    (_ny(date(2026, 12, 19), 5), date(2026, 12, 18)),                # 금요일 세션의 다음 달력일 = 토요일
    (_ny(date(2026, 12, 25), 5), date(2026, 12, 24)),                # 조기 폐장일 세션 — 다음 날이 휴장일이어도 물음
    (_ny(date(2026, 7, 2), 5), date(2026, 7, 1)),                    # 서머타임
])
def test_세션_다음_달력일_5시와_6시에_묻는다(monkeypatch, now, session):
    world = World(monkeypatch, now, _frames(session, {session.isoformat(): 98.9}))
    tasks.task_fed_funds_futures()
    assert len(world.asked) == 1 and list(world.saved) == [catalog.SNAP_FED_FUNDS_FUTURES]
    assert world.saved[catalog.SNAP_FED_FUNDS_FUTURES]["session"] == session.isoformat()


@pytest.mark.parametrize("now", [
    _ny(MONDAY, 17), _ny(MONDAY, 18), _ny(MONDAY, 19), _ny(MONDAY, 21),     # 세션 날 저녁 — 종가가 아직 바뀜(QA-1154)
    _ny(MONDAY, 20, 2),                                                     # Yahoo의 끝 봉이 하루 뒤로 가는 때(QA-1054)
    _ny(TUESDAY, 4, 59), _ny(TUESDAY, 7, 0),                                # 묻는 두 시각의 앞뒤
    _ny(date(2026, 12, 19), 18), _ny(date(2026, 12, 20), 5), _ny(date(2026, 12, 20), 18), _ny(MONDAY, 5),   # 주말과 월요일 새벽
    _ny(date(2026, 12, 25), 18), _ny(date(2026, 12, 26), 5), _ny(date(2026, 12, 28), 5),                    # 성탄절과 연휴 뒤
])
def test_그_밖의_시각과_주말_휴장일은_한_번도_묻지_않고_정상으로_끝난다(monkeypatch, now):
    session = task_module.uscalendar.last_finished_session(now).isoformat()
    world = World(monkeypatch, now, stored={"session": "2026-12-01"})
    with pytest.raises(tasks.Idle, match=f"저장본 세션 2026-12-01 / 기다리는 세션 {session}"):
        tasks.task_fed_funds_futures()
    assert (world.asked, world.fred_asked, world.saved) == ([], [], {})


def test_열하루의_매시_가운데_묻는_때는_세션_다음_달력일_5시와_6시뿐이다():
    """주말 둘과 성탄절(12-25 휴장)이 든 열하루 — 위의 두 목록에 없는 시각에 회차가 더해져도 걸립니다."""
    start = datetime(2026, 12, 18, 0, 30, tzinfo=NEW_YORK)
    hours = [start + timedelta(hours=n) for n in range(24 * 11)]
    asked = [(f"{now:%m-%d}", now.hour) for now in hours if task_module.due(now, task_module.uscalendar.last_finished_session(now))]
    assert asked == [(day, hour) for day in ("12-18", "12-19", "12-22", "12-23", "12-24", "12-25") for hour in (5, 6)]


def test_QA_1154_저녁과_다음_날_새벽의_종가가_다르면_새벽_값이_남는다(monkeypatch):
    """
    Yahoo가 세션 날 저녁에 주는 종가는 그 뒤에도 바뀝니다(운영 12-23 세션: 18시 회차의 값이 다음 날 아침에 13개 달 가운데 9개 달에서 달랐음).
    한 세션은 한 번만 저장하므로, 저녁에 받으면 바뀌기 전의 값이 다음 세션까지 화면에 남습니다.
    """
    saved = {"session": "2026-12-18"}
    for now, price in ((_ny(MONDAY, 18), 98.905), (_ny(MONDAY, 19), 98.905), (_ny(TUESDAY, 5), 98.9)):
        world = World(monkeypatch, now, _frames(MONDAY, {"2026-12-21": price}), stored=saved)
        try:
            tasks.task_fed_funds_futures()
        except tasks.Idle:
            pass
        saved = world.saved.get(catalog.SNAP_FED_FUNDS_FUTURES, saved)
    assert saved["session"] == "2026-12-21"
    assert [row["price"] for row in saved["months"]] == [98.9] * 13


@pytest.mark.parametrize("stored", ["2026-12-21", "2026-12-22"])
def test_이미_받은_세션이나_더_새로운_저장본이면_묻지도_덮지도_않는다(monkeypatch, stored):
    world = World(monkeypatch, _ny(TUESDAY, 6), _frames(MONDAY, {"2026-12-21": 98.9}), stored={"session": stored})
    with pytest.raises(tasks.Idle, match="이미 받음"):
        tasks.task_fed_funds_futures()
    assert (world.asked, world.saved) == ([], {})


def test_5시에_받지_못한_세션은_6시에_한_번_더_묻는다(monkeypatch):
    world = World(monkeypatch, _ny(TUESDAY, 5), {}, stored={"session": "2026-12-18"}, error="시험 사유")
    with pytest.raises(tasks.EmptyResult):
        tasks.task_fed_funds_futures()
    assert len(world.asked) == 1 and world.saved == {}

    world = World(monkeypatch, _ny(TUESDAY, 6), _frames(MONDAY, {"2026-12-21": 98.9}), stored={"session": "2026-12-18"})
    tasks.task_fed_funds_futures()
    assert world.saved[catalog.SNAP_FED_FUNDS_FUTURES]["session"] == "2026-12-21"


def test_할_일_없는_회차는_실행_기록에_정상으로_남는다(monkeypatch):
    World(monkeypatch, _ny(MONDAY, 12))
    recorded = []
    monkeypatch.setattr(tasks.store, "record_task_run", lambda run_id, name, **row: recorded.append((name, row["status"], row["detail"])))
    ok, detail = tasks.run_task(tasks.TASKS_BY_NAME["fed_funds_futures"])
    assert ok and "저장본 세션 없음 / 기다리는 세션 2026-12-18" in detail
    assert recorded == [("fed_funds_futures", "ok", detail)], "실패(empty)가 아니라 정상(QA-996)"


# ------------------------------------------------------------------ 저장
def test_저장본의_모양과_계산(monkeypatch):
    bars = {"2026-12-14": 98.8125, "2026-12-18": 98.85, "2026-12-21": 98.86000061035156, "2026-12-22": 50.0}
    world = World(monkeypatch, _ny(TUESDAY, 5), _frames(MONDAY, bars), stored={"session": "2026-12-18"})

    detail = tasks.task_fed_funds_futures()

    symbols = tuple(symbol for _, symbol in service.contracts(MONDAY))
    assert world.asked == [(symbols, "3mo")]
    assert world.fred_asked == [("DFEDTARL", 1), ("DFEDTARU", 1), ("EFFR", 1)]
    saved = world.saved[catalog.SNAP_FED_FUNDS_FUTURES]
    assert {key: value for key, value in saved.items() if key != "months"} == {
        "contract": 1, "source": "Yahoo Finance", "session": "2026-12-21",
        "policy": {"targetLow": 1.0, "targetHigh": 1.25, "targetAsOf": "2026-12-21", "effr": 1.14, "effrAsOf": "2026-12-18"},
    }
    # 12-22 봉(전날 18시에 열린 다음 세션 — 끝나지 않은 날)은 쓰지 않고, 일주일 전은 5거래일 앞(12-14) 종가입니다.
    assert saved["months"][0] == {"month": "2026-12", "symbol": "ZQZ26.CBT", "price": 98.86, "impliedRate": 1.14,
                                  "impliedRateWeekAgo": 1.188, "meetings": ["2026-12-09"]}
    assert len(saved["months"]) == 13
    assert "2026-12-21 세션 13/13종목" in detail and "FRED" not in detail


def test_일주일_전은_휴장일을_건너뛴_5거래일_앞이고_그날_봉이_없으면_모름():
    # 12-28(월)의 5거래일 앞은 성탄절을 건너뛴 12-18(금)입니다.
    session = date(2026, 12, 28)
    got = service.month_rows(_frames(session, {"2026-12-18": 98.7, "2026-12-21": 98.8, "2026-12-28": 98.9}), session)
    assert got[0]["impliedRateWeekAgo"] == 1.3
    got = service.month_rows(_frames(session, {"2026-12-17": 98.7, "2026-12-21": 98.8, "2026-12-28": 98.9}), session)
    assert got[0]["impliedRateWeekAgo"] is None and got[0]["impliedRate"] == 1.1


def test_세션의_봉이_있는_종목이_10개면_저장하고_없는_달은_모름으로_둔다(monkeypatch):
    frames = _frames(MONDAY, {"2026-12-18": 98.8})
    frames.update(_frames(MONDAY, {"2026-12-18": 98.8, "2026-12-21": 98.9}, count=10))
    world = World(monkeypatch, _ny(TUESDAY, 5), frames)
    tasks.task_fed_funds_futures()
    rows = world.saved[catalog.SNAP_FED_FUNDS_FUTURES]["months"]
    assert [row["price"] for row in rows] == [98.9] * 10 + [None] * 3, "앞 세션의 종가로 채우지 않음"
    assert [row["impliedRate"] for row in rows[-3:]] == [None] * 3


def test_세션의_봉이_있는_종목이_9개면_저장하지_않는다(monkeypatch):
    # 끝 봉이 하루 뒤로 간 응답(QA-1054)이 이 모양입니다 — 앞 세션의 봉은 13개 모두 있습니다.
    frames = _frames(MONDAY, {"2026-12-18": 98.8})
    frames.update(_frames(MONDAY, {"2026-12-18": 98.8, "2026-12-21": 98.9}, count=9))
    world = World(monkeypatch, _ny(TUESDAY, 6), frames, stored={"session": "2026-12-18"}, error="시험 사유")
    with pytest.raises(tasks.EmptyResult, match=r"9/13개.*저장본 세션 2026-12-18 / 기다리는 세션 2026-12-21.*시험 사유") as raised:
        tasks.task_fed_funds_futures()
    assert not isinstance(raised.value, tasks.Idle), "물었는데 받지 못한 회차는 실패로 적음"
    assert world.saved == {} and world.fred_asked == [], "저장하지 않을 회차는 FRED도 묻지 않음"


def test_가격으로_볼_수_없는_종가는_모름():
    for bad in (0.0, -1.0, float("inf"), float("nan")):
        assert service.close_on({"dates": ["2026-12-21"], "close": [bad]}, MONDAY) is None
    assert service.close_on(None, MONDAY) is None


# ------------------------------------------------------------------ FOMC
def test_회의가_없는_달은_빈_목록이고_상수가_덮지_않는_달은_모름():
    assert service.meetings("2027-01") == ["2027-01-27"]
    assert service.meetings("2027-02") == []
    last = us_calendar.FOMC_THROUGH[:7]
    assert service.meetings(last) == [us_calendar.FOMC_THROUGH]
    after = f"{int(last[:4]) + 1}-01"
    assert service.meetings(after) is None, "모르는 달을 '회의 없음'으로 적지 않음"


# ------------------------------------------------------------------ FRED
def test_FRED를_받지_못한_칸만_모름이고_선물은_저장한다(monkeypatch):
    fred = {"DFEDTARL": [{"date": "2026-12-20", "value": 1.0}, {"date": "2026-12-21", "value": 1.0}]}
    world = World(monkeypatch, _ny(TUESDAY, 5), _frames(MONDAY, {"2026-12-21": 98.9}), fred=fred)
    detail = tasks.task_fed_funds_futures()
    saved = world.saved[catalog.SNAP_FED_FUNDS_FUTURES]
    assert saved["policy"] == {"targetLow": 1.0, "targetHigh": None, "targetAsOf": "2026-12-21", "effr": None, "effrAsOf": None}
    assert saved["months"][0]["impliedRate"] == 1.1
    assert "FRED에서 받지 못함: 목표 상단, EFFR" in detail


def test_FRED가_모두_비어도_정책_칸은_모두_남는다():
    assert service.policy([], [], []) == {"targetLow": None, "targetHigh": None, "targetAsOf": None, "effr": None, "effrAsOf": None}


def test_목표_범위는_같은_날짜의_하단과_상단을_짝지운다():
    # 상단만 새 날짜가 먼저 온 응답 — 그대로 이으면 1.00~1.00처럼 없던 범위가 됩니다.
    lower = [{"date": "2026-12-09", "value": 1.0}]
    upper = [{"date": "2026-12-09", "value": 1.25}, {"date": "2026-12-10", "value": 1.0}]
    got = service.policy(lower, upper, [])
    assert (got["targetLow"], got["targetHigh"], got["targetAsOf"]) == (1.0, 1.25, "2026-12-09")
