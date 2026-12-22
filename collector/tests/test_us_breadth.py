"""
tests/test_us_breadth.py
S&P 500 시장 폭(태스크 us_breadth — ADR 0061, 계약서 §4-1). 등록·자리·저장본 이름·쓰는 모듈은 test_task_registry.py·test_table_ownership.py에 있습니다.

고정하는 규칙
  1. 창마다 유효 종목이 450개보다 적으면 above·pct만 null(누적에도 쓰지 않음), 450개면 값.
  2. 행 수·세션·장중 응답이 어긋나면 저장하지 않고 실패로 남긴다(직전 저장본 그대로).
  3. 세션마다 뉴욕 18시·21시와 다음 달력일 5시 회차에서만, 회차마다 한 번 — 회차가 늦어지거나 다시 돌아도 요청은 많아야 세 번이다.
  4. 때가 아니거나 이미 받은 회차는 정상(Idle)이고, 상세 글에 저장본의 세션과 기다리는 세션이 있다.

외부 네트워크에 나가지 않습니다(전송 자리를 바꿔 끼움). 종목 이름과 값은 지어낸 것입니다. 마지막 시험만 PostgreSQL이 필요합니다.
"""
from __future__ import annotations

import io
import json
from datetime import date, datetime, timedelta, timezone
from types import SimpleNamespace
from zoneinfo import ZoneInfo

import pytest
import requests
from requests.adapters import HTTPAdapter

from app import catalog, tasks
from app import store as app_store
from app.services import tv_breadth
from app.tasks import us_breadth

NEW_YORK = ZoneInfo("America/New_York")
MONDAY = date(2026, 12, 21)
TUESDAY = date(2026, 12, 22)
FRIDAY = date(2026, 12, 18)


def et(day: date, hour: int, minute: int = 15) -> datetime:
    return datetime(day.year, day.month, day.day, hour, minute, tzinfo=NEW_YORK).astimezone(timezone.utc)


def rows(session: date, *, total: int = 503, above: int = 200, without_sma200: int = 3, stale: int = 0, phase: str = "post_market") -> list[dict]:
    """지어낸 응답 행 — 앞 ``above``개만 세 이동평균 위, 끝 ``without_sma200``개는 200일선이 없음, 앞 ``stale``개는 하루 앞 세션의 봉."""
    opened = int(datetime(session.year, session.month, session.day, 9, 30, tzinfo=NEW_YORK).timestamp())
    return [{"name": f"FAKE{index:03d}", "close": 110.0 if index < above else 90.0, "SMA20": 100.0, "SMA50": 100.0,
             "SMA200": None if index >= total - without_sma200 else 100.0,
             "time": opened - (86_400 if index < stale else 0), "update_mode": "delayed_streaming_900", "current_session": phase}
            for index in range(total)]


def body(items: list[dict]) -> bytes:
    return json.dumps({"totalCount": len(items), "data": [{"s": f"TEST:{row['name']}", "d": [row[name] for name in tv_breadth.COLUMNS]}
                                                         for row in items]}).encode()


# ==============================================================================
# 1. 세기와 저장 조건
# ==============================================================================
def test_창마다_위에_있는_종목을_세고_이동평균이_없는_종목은_빼고_이름을_남긴다():
    out = tv_breadth.summarize(rows(MONDAY), MONDAY)

    assert out == {
        "contract": 1, "source": "TradingView", "session": "2026-12-21", "total": 503, "minValid": 450,
        "windows": {"20": {"valid": 503, "above": 200, "pct": 39.76, "missing": []},
                    "50": {"valid": 503, "above": 200, "pct": 39.76, "missing": []},
                    "200": {"valid": 500, "above": 200, "pct": 40.0, "missing": ["FAKE500", "FAKE501", "FAKE502"]}},
    }


def test_종가가_이동평균과_같으면_위가_아니고_읽을_수_없는_값은_유효에서_뺀다():
    items = rows(MONDAY, without_sma200=0)
    items[0]["close"] = 100.0            # 이동평균과 같음
    items[1]["SMA20"] = float("nan")
    items[2]["close"] = None

    windows = tv_breadth.summarize(items, MONDAY)["windows"]

    assert (windows["20"]["valid"], windows["20"]["above"], windows["20"]["missing"]) == (501, 197, ["FAKE001", "FAKE002"])
    assert (windows["50"]["valid"], windows["50"]["above"], windows["50"]["missing"]) == (502, 198, ["FAKE002"])


@pytest.mark.parametrize("valid, above, pct", [(450, 200, 44.44), (449, None, None)])
def test_유효_종목이_450개면_값이고_449개면_그_창만_null(valid, above, pct):
    out = tv_breadth.summarize(rows(MONDAY, without_sma200=503 - valid), MONDAY)["windows"]

    assert (out["200"]["valid"], out["200"]["above"], out["200"]["pct"]) == (valid, above, pct)
    assert len(out["200"]["missing"]) == 503 - valid
    assert out["20"]["pct"] == out["50"]["pct"] == 39.76


@pytest.mark.parametrize("total, accepted", [(479, False), (480, True), (520, True), (521, False)])
def test_행은_480개부터_520개까지(total, accepted):
    if accepted:
        assert tv_breadth.summarize(rows(MONDAY, total=total), MONDAY)["total"] == total
        return
    with pytest.raises(tv_breadth.BreadthError, match=f"종목 {total}개"):
        tv_breadth.summarize(rows(MONDAY, total=total), MONDAY)


def test_95퍼센트가_기다린_세션이면_받고_모자라면_받지_않는다():
    assert tv_breadth.summarize(rows(TUESDAY, total=500, stale=25), TUESDAY)["session"] == "2026-12-22"
    with pytest.raises(tv_breadth.BreadthError, match="2026-12-22의 봉이 474/500개"):
        tv_breadth.summarize(rows(TUESDAY, total=500, stale=26), TUESDAY)
    with pytest.raises(tv_breadth.BreadthError, match=r"가장 많은 세션은 2026-12-21\(503개\)"):
        tv_breadth.summarize(rows(MONDAY), TUESDAY)
    unknown = [{**row, "time": None} for row in rows(TUESDAY)]
    with pytest.raises(tv_breadth.BreadthError, match=r"가장 많은 세션은 모름\(503개\)"):
        tv_breadth.summarize(unknown, TUESDAY)


def test_장중_응답은_받지_않는다():
    with pytest.raises(tv_breadth.BreadthError, match="장중"):
        tv_breadth.summarize(rows(MONDAY, phase="market"), MONDAY)


# ==============================================================================
# 2. 태스크 — 때·저장·실패
# ==============================================================================
@pytest.fixture()
def world(monkeypatch):
    """
    태스크를 실행기로 돌리는 자리 — 저장은 메모리에, 전송(HTTPAdapter.send)은 정한 답으로 바꿉니다. 공용 세션의 거부 래치·실행기의 판정은 진짜입니다.
    ``answer``는 (상태, 본문)이나 예외, ``sent``는 실제로 나간 요청의 뉴욕 시각.
    """
    state = SimpleNamespace(now=None, answer=(200, b"{}"), sent=[], bodies=[], snapshot=None, writes=[], series={}, due={}, runs=[])

    def send(adapter, request, **kwargs):
        assert request.url == "https://scanner.tradingview.com/america/scan" and request.method == "POST"
        state.sent.append(state.now.astimezone(NEW_YORK).strftime("%m-%d %H:%M"))
        state.bodies.append(json.loads(request.body))
        if isinstance(state.answer, Exception):
            raise state.answer
        response = requests.Response()
        response.status_code, response._content = state.answer
        response.raw = io.BytesIO()
        response.headers["Content-Type"] = "application/json"
        response.url, response.request = request.url, request
        return response

    def put_snapshot(name, payload):
        state.writes.append(name)
        state.snapshot = payload

    def put_timeseries(dataset, series, points):
        state.writes.append(dataset)
        state.series.setdefault((dataset, series), {}).update(dict(points))

    monkeypatch.setattr(HTTPAdapter, "send", send)
    monkeypatch.setattr(us_breadth, "_now", lambda: state.now)
    monkeypatch.setattr(app_store, "read_snapshot", lambda name: SimpleNamespace(payload=state.snapshot)
                        if name == catalog.SNAP_US_BREADTH and state.snapshot else None)
    monkeypatch.setattr(app_store, "put_snapshot", put_snapshot)
    monkeypatch.setattr(app_store, "put_timeseries", put_timeseries)
    monkeypatch.setattr(app_store, "fetch_due_at", state.due.get)
    monkeypatch.setattr(app_store, "set_fetch_due_at", state.due.__setitem__)
    monkeypatch.setattr(app_store, "record_task_run", lambda run_id, name, **row: state.runs.append((row["status"], row["detail"])))

    def run(when: datetime) -> tuple[str, str]:
        from app import http

        http.reset_guards()       # 래치(5분)는 다음 회차 전에 풀립니다 — 시험의 시계와 따로 돌아 손으로 풉니다
        state.now = when
        tasks.run_task(tasks.TASKS_BY_NAME["us_breadth"])
        return state.runs[-1]

    state.run = run
    return state


def hourly(first: datetime, last: datetime):
    while first <= last:
        yield first
        first += timedelta(hours=1)


def test_세션_날_18시_회차에_한_번_받아_저장하고_누적한다(world):
    world.answer = (200, body(rows(MONDAY)))

    status, detail = world.run(et(MONDAY, 18))

    assert status == "ok" and detail.startswith("세션 2026-12-21 · 종목 503개") and "20일선 위 39.76%(200/503)" in detail
    assert world.bodies == [{"symbols": {"symbolset": ["SYML:SP;SPX"]}, "range": [0, 600],
                             "columns": ["name", "close", "SMA20", "SMA50", "SMA200", "time", "update_mode", "current_session"]}]
    assert world.snapshot == tv_breadth.summarize(rows(MONDAY), MONDAY)
    assert world.series == {("spx_breadth", series): {MONDAY: value} for series, value in {
        "pct20": 39.76, "pct50": 39.76, "pct200": 40.0, "valid20": 503, "valid50": 503, "valid200": 500}.items()}
    # 누적이 먼저 — 저장본의 세션이 '이미 받음'의 기준이라 누적만 실패한 세션이 빈 채로 남지 않게.
    assert world.writes[-1] == catalog.SNAP_US_BREADTH

    for when in (et(MONDAY, 21), et(TUESDAY, 5)):
        status, detail = world.run(when)
        assert status == "ok" and "이미 받음 — 저장본 세션 2026-12-21 / 기다리는 세션 2026-12-21" in detail
    assert world.sent == ["12-21 18:15"]


def test_유효_종목이_모자란_창은_누적에_쓰지_않는다(world):
    world.answer = (200, body(rows(MONDAY, without_sma200=54)))

    status, detail = world.run(et(MONDAY, 18))

    assert status == "ok" and "200일선 유효 449개(모자라 비움)" in detail
    assert world.snapshot["windows"]["200"]["pct"] is None
    assert sorted(series for _, series in world.series) == ["pct20", "pct50", "valid20", "valid50"]


def test_내내_실패하면_세션마다_세_회차에서만_묻고_주말과_휴장일에는_묻지_않는다(world):
    """12-24(목)은 조기 폐장, 12-25(금)은 휴장 — 목요일 세션의 세 번째 회차는 금요일(휴장일) 5시다."""
    world.answer = (500, b"{}")

    for when in hourly(et(date(2026, 12, 23), 0), et(date(2026, 12, 28), 17)):
        world.run(when)

    # 500은 공용 세션이 일시 오류로 다시 보낼 수 있으나 그 재시도는 전송 자리(HTTPAdapter.send) 안쪽이라 여기서는 회차 수만 셉니다.
    assert world.sent == ["12-23 05:15",                                    # 12-22 세션의 마지막 회차
                          "12-23 18:15", "12-23 21:15", "12-24 05:15",
                          "12-24 18:15", "12-24 21:15", "12-25 05:15"]
    assert world.writes == []


def test_금요일_세션을_못_받은_주말에는_토요일_5시_뒤로_요청이_없고_기다리는_세션이_보인다(world):
    world.snapshot = {"session": "2026-12-17"}
    world.answer = (500, b"{}")

    for when in hourly(et(date(2026, 12, 19), 6), et(MONDAY, 17)):
        assert world.run(when) == ("ok", "물을 때가 아님(세션 날 뉴욕 18시·21시, 다음 날 5시 회차) — 저장본 세션 2026-12-17 / 기다리는 세션 "
                                   + ("2026-12-21" if when >= et(MONDAY, 16, 15) else "2026-12-18"))
    assert world.sent == []


def test_늦어진_회차도_그_회차로_보고_한_회차에는_한_번만_묻는다(world):
    world.answer = (500, b"{}")

    # 17:15 회차가 밀려 18시를 넘김 → 18:15 회차·18:40 재기동 → 밀린 18:15 회차(19:14) → 19:15 회차
    asked = [world.run(et(MONDAY, hour, minute))[0] for hour, minute in ((18, 2), (18, 15), (18, 40), (19, 14), (19, 15), (20, 15))]
    assert asked == ["empty", "ok", "ok", "ok", "ok", "ok"] and "이 회차에는 이미 물었음" in world.runs[1][1]
    assert world.sent == ["12-21 18:02"]

    # 한 시간 가까이 밀린 21시 회차는 놓치지 않고, 밀린 5시 회차도 한 번뿐
    for when in (et(MONDAY, 22, 14), et(TUESDAY, 6, 10), et(TUESDAY, 6, 14), et(TUESDAY, 7)):
        world.run(when)
    assert world.sent == ["12-21 18:02", "12-21 22:14", "12-22 06:10"]


@pytest.mark.parametrize("status_code", [403, 429])
def test_거부당하면_저장본을_지키고_그_회차에는_다시_묻지_않는다(world, status_code):
    before = {"session": FRIDAY.isoformat(), "windows": {}}
    world.snapshot = before
    world.answer = (status_code, b"{}")

    status, detail = world.run(et(MONDAY, 18))
    assert status == "error" and "거부됨" in detail and "저장본 세션 2026-12-18 / 기다리는 세션 2026-12-21" in detail
    status, detail = world.run(et(MONDAY, 18, 30))

    assert status == "ok" and "이 회차에는 이미 물었음" in detail
    assert world.sent == ["12-21 18:15"] and world.snapshot is before and world.writes == []


@pytest.mark.parametrize("answer, reason", [
    ((200, body(rows(FRIDAY))), "기다린 세션 2026-12-21의 봉이 0/503개"),
    ((200, body(rows(MONDAY, phase="market"))), "장중 응답"),
    ((200, body(rows(MONDAY, total=100))), "종목 100개"),
    ((200, b"not json"), "data가 없음"),
    ((200, b'{"totalCount": 0, "data": null}'), "응답 모양이 다름"),
    ((200, b'{"data": [{"s": "TEST:FAKE", "d": ["FAKE", 1.0]}]}'), "열이 8개인 목록이 아님"),
    ((400, b"{}"), "HTTP 400"),
    (requests.ConnectionError("Connection refused"), "ConnectionError"),
])
def test_어긋난_응답은_실패로_남기고_직전_저장본을_지킨다(world, answer, reason):
    before = {"session": FRIDAY.isoformat(), "windows": {}}
    world.snapshot, world.answer = before, answer

    status, detail = world.run(et(MONDAY, 21))

    assert status == "empty" and reason in detail and "기존 저장본 유지" in detail
    assert len(world.sent) == 1 and world.snapshot is before and world.writes == []


def test_저장본의_세션을_읽을_수_없으면_받지_않은_것으로_본다(world):
    world.snapshot = {"session": None}
    world.answer = (200, body(rows(MONDAY)))

    assert world.run(et(MONDAY, 12)) == ("ok", "물을 때가 아님(세션 날 뉴욕 18시·21시, 다음 날 5시 회차) — 저장본 세션 없음 / 기다리는 세션 2026-12-18")
    assert world.run(et(TUESDAY, 5))[0] == "ok" and world.snapshot["session"] == "2026-12-21"


def test_실제_저장_계층에서_저장본과_누적과_물은_표시가_남는다(store, monkeypatch):
    fetched = []

    def fetch(session):
        fetched.append(session)
        return tv_breadth.summarize(rows(session), session)

    monkeypatch.setattr(tv_breadth, "fetch", fetch)
    monkeypatch.setattr(us_breadth, "_now", lambda: et(MONDAY, 18))

    tasks.task_us_breadth()

    assert store.read_snapshot(catalog.SNAP_US_BREADTH).payload["session"] == "2026-12-21"
    assert store.read_timeseries(catalog.TS_US_BREADTH, "pct200") == [{"date": "2026-12-21", "value": 40.0}]
    assert store.fetch_due_at(us_breadth.ASKED_KEY) == et(MONDAY, 19, 15)
    with pytest.raises(tasks.Idle, match="이미 받음"):
        tasks.task_us_breadth()
    assert fetched == [MONDAY]
