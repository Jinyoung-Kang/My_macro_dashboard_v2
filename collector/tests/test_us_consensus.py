"""
tests/test_us_consensus.py
미국 경제 지표 컨센서스(태스크 us_calendar_consensus, v2 2단계 명세 §4-12·K22·B9) — 수집기는 **저장만**, 패킷은 calendar.consensus를 켠 뒤(E1b).

고정하는 규칙
  1. 출처는 Nasdaq(TradingView는 이 PC에서 403 — G11). date=D는 동부 D−1의 행이라 동부 날짜 E는 date=E+1로 묻는다.
  2. 미국 행만, 값은 숫자 + 단위로 나누고 못 나누면 null(글자는 …Text에 그대로), 단위가 서로 다르면 숫자를 모두 null. 중요도는 null.
  3. 동부 오늘부터 18일 안의 평일을 하루 한 번(같은 동부 날짜에 받은 날은 다시 묻지 않음). 날짜 하나의 실패는 직전 값을 isStale로 잇고,
     하나도 못 받으면 EmptyResult. 출처 거부면 그 실행을 멈춘다. 실업수당 청구가 목요일에 없으면 날짜 어긋남이 바뀐 것으로 보고 저장하지 않는다.
     받는 길은 차단 통과 계층 1이고 운영 서버에서만 묻는다(QA-1109). 연달아 두 번 받지 못하면 멈추고, 발표 직후 태스크의 몫을 예산에 남긴다.
  4. 이 저장본을 읽는 백엔드 코드는 미국 패킷(PacketBuilder — calendar.consensus를 켰을 때만, E1b)뿐이고 화면은 읽지 않는다.

외부 네트워크를 쓰지 않습니다 — 고정본은 tests/fixtures/calendar/nasdaq_*.json(README). 태스크 테스트는 PostgreSQL이 필요합니다.
"""
from __future__ import annotations

import json
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

import pytest
import requests

from app import catalog, http, tasks
from app.fetch import impersonate, ladder, pacing, policy
from app.fetch import state as polite_state
from app.fetch.reply import Reply, TransportError
from app.services import us_consensus as svc
from app.tasks import us_consensus as task_module
from app.tasks import polite, us_release
from app.tasks.base import EmptyResult, Idle

FIXTURES = Path(__file__).parent / "fixtures" / "calendar"
ROOT = Path(__file__).resolve().parents[2]
THURSDAY = json.loads((FIXTURES / "nasdaq_economicevents_date_2026-10-23.json").read_text(encoding="utf-8"))   # 목 10-22의 행
WEDNESDAY = json.loads((FIXTURES / "nasdaq_economicevents_date_2026-10-29.json").read_text(encoding="utf-8"))  # 수 10-28의 행
EMPTY = {"data": {"asOf": "Mon, Oct 26, 2026", "headers": {}, "rows": []}, "message": None, "status": {"rCode": 200}}
NOW = datetime(2026, 10, 27, 13, 0, tzinfo=timezone.utc)   # 동부 10-27(화) 09:00, KST 22:00


# ==============================================================================
# 1. 등록·이름·저장만
# ==============================================================================
def test_slow에서_미국_일정_바로_뒤에_돌고_태스크는_35개():
    task = tasks.TASKS_BY_NAME["us_calendar_consensus"]
    assert task.speed == "slow" and task.run is task_module.task_us_calendar_consensus
    names = [t.name for t in tasks.ALL_TASKS]
    assert names.index("us_calendar_consensus") == names.index("us_calendar") + 1
    assert task_module.TIME_LIMIT_SECONDS < tasks.TASK_DEADLINE_SECONDS["slow"]
    assert len(tasks.ALL_TASKS) == len(tasks.TASKS_BY_NAME)  # 태스크 수는 test_task_registry.py 한 곳에서 셉니다


def test_데이터셋_이름():
    assert catalog.SNAP_US_CONSENSUS == "calendar.us_consensus"


def test_백엔드와_화면은_컨센서스_저장본을_읽지_않는다():
    """읽는 곳은 미국 패킷 하나(명세 K22 — calendar.consensus를 켰을 때만, E1b). 이름 상수와 그 패킷 말고 읽는 코드가 생기면 그 커밋이 이 시험을 고친다."""
    readers = []
    for folder in (ROOT / "backend/src/main/java", ROOT / "frontend/src"):
        if not folder.exists():
            continue
        for path in folder.rglob("*"):
            if path.suffix in (".java", ".ts", ".tsx") and path.is_file():
                text = path.read_text(encoding="utf-8")
                if "SNAP_US_CONSENSUS" in text or "calendar.us_consensus" in text:
                    readers.append(path.relative_to(ROOT).as_posix())
    assert sorted(readers) == ["backend/src/main/java/com/macrodash/feature/paper/PacketBuilder.java",
                               "backend/src/main/java/com/macrodash/store/Datasets.java"]


# ==============================================================================
# 2. 값 나누기·행 읽기 (DB·네트워크 없음)
# ==============================================================================
@pytest.mark.parametrize("text, expected", [
    ("1,728K", (1728.0, "K")),
    ("197.75K", (197.75, "K")),
    ("-130.80B", (-130.8, "B")),
    ("6,754B", (6754.0, "B")),
    ("2.969T", (2.969, "T")),
    ("-0.300M", (-0.3, "M")),
    ("4.00%", (4.0, "%")),
    ("-0.1%", (-0.1, "%")),
    ("+0.2%", (0.2, "%")),
    ("80.5", (80.5, None)),
    ("11", (11.0, None)),
    ("$-1.2B", (None, None)),
    ("-$77.9B", (-77.9, "$B")),
    (" ", (None, None)),
    ("&nbsp;", (None, None)),
    ("\xa0", (None, None)),
    (None, (None, None)),
    ("1,72K", (None, None)),
    ("N/A", (None, None)),
    ("0.4%  ", (0.4, "%")),
])
def test_값을_숫자와_단위로_나누고_못_나누면_null(text, expected):
    assert svc.parse_value(text) == expected


def test_동부_날짜_E는_date_E_더하기_1로_묻는다():
    assert svc.QUERY_OFFSET_DAYS == 1
    assert svc.query_date(date(2026, 10, 22)) == date(2026, 10, 23)
    assert svc.query_date(date(2026, 10, 30)) == date(2026, 10, 31)   # 금요일 행은 토요일 date로


def test_목요일_고정본의_미국_행():
    rows = svc.parse_rows(THURSDAY)

    assert len(rows) == 11   # 영국 두 행은 버림
    assert rows[0] == {
        "name": "Continuing Jobless Claims", "timeEt": "08:30", "timeText": "08:30",
        "forecast": 1720.0, "previous": 1703.0, "actual": 1728.0, "unit": "K",
        "forecastText": "1,720K", "previousText": "1,703K", "actualText": "1,728K", "importance": None,
    }
    by_name = {row["name"]: row for row in rows}
    assert by_name["Initial Jobless Claims"]["forecast"] == 200.0
    # 컨센서스가 ' '이면 null(0이 아님) — 다른 값은 그대로.
    kc = by_name["KC Fed Manufacturing Index"]
    assert (kc["forecast"], kc["forecastText"], kc["previous"], kc["actual"], kc["unit"]) == (None, None, 20.0, 16.0, None)
    assert by_name["Fed's Balance Sheet"]["actual"] == 6754.0 and by_name["Fed's Balance Sheet"]["unit"] == "B"
    assert "description" not in rows[0]


def test_수요일_고정본의_FOMC와_빈_값():
    by_name = {row["name"]: row for row in svc.parse_rows(WEDNESDAY)}

    assert by_name["Fed Interest Rate Decision"] == {
        "name": "Fed Interest Rate Decision", "timeEt": "14:00", "timeText": "14:00",
        "forecast": 4.0, "previous": 4.0, "actual": None, "unit": "%",
        "forecastText": "4.00%", "previousText": "4.00%", "actualText": None, "importance": None,
    }
    statement = by_name["FOMC Statement"]
    assert (statement["forecast"], statement["previous"], statement["actual"], statement["unit"]) == (None, None, None, None)
    assert by_name["Goods Trade Balance"]["forecast"] == -130.8
    assert "EIA Refinery Crude Runs" in by_name   # 이름 끝 공백 정리
    assert "MBA Mortgage Applications" in by_name and len(by_name) == 10


def test_단위가_서로_다르면_숫자를_모두_null():
    row = svc.us_row({"gmt": "Tentative", "country": "United States", "eventName": "Odd", "actual": "&nbsp;",
                      "consensus": "0.4%", "previous": "650K"})
    assert (row["forecast"], row["previous"], row["unit"], row["unitMismatch"]) == (None, None, None, True)
    assert (row["forecastText"], row["previousText"], row["timeEt"], row["timeText"]) == ("0.4%", "650K", None, "Tentative")


@pytest.mark.parametrize("body, reason", [
    ([], "응답이 객체가 아님"),
    ({"data": None, "status": {"rCode": 200}}, "data.rows가 없음"),
    ({"data": {"rows": {}}, "status": {"rCode": 200}}, "data.rows가 없음"),
    ({"data": {"rows": []}, "status": {"rCode": 400}}, "rCode 400"),
    ({"data": {"rows": ["x"]}, "status": {"rCode": 200}}, "객체가 아닌 행"),
])
def test_모양이_다르면_ConsensusShapeError(body, reason):
    with pytest.raises(svc.ConsensusShapeError, match=reason):
        svc.parse_rows(body)


# ==============================================================================
# 3. 받기 (가짜 세션)
# ==============================================================================
def _reply(status: int, body=None, *, text: bytes | None = None, content_type: str = "application/json; charset=utf-8") -> Reply:
    raw = text if text is not None else json.dumps(body).encode("utf-8")
    return Reply(status=status, headers={"content-type": content_type}, body=raw, final_url=svc.NASDAQ_URL)


class FakeNasdaq:
    """계층 1이 보내는 자리. date 값 → 답. 기본은 동부 요일로 고름(목 → 목요일 고정본, 수 → 수요일 고정본, 그 밖 → 빈 행)."""

    def __init__(self):
        self.calls: list[str] = []
        self.headers: list[dict] = []
        self.outcomes: dict[str, object] = {}
        self.clock = {"now": NOW, "mono": 0.0}
        self.sleeps: list[float] = []
        self.seconds_per_call = 0.0

    def default(self, query: str) -> Reply:
        event_day = date.fromisoformat(query) - timedelta(days=1)
        return _reply(200, {3: THURSDAY, 2: WEDNESDAY}.get(event_day.weekday(), EMPTY))

    def send(self, method, url, *, host, headers, params, data) -> Reply:
        assert (method, url, host, data) == ("GET", svc.NASDAQ_URL, "api.nasdaq.com", None)
        query = params["date"]
        self.calls.append(query)
        self.headers.append(headers)
        self.clock["mono"] += self.seconds_per_call
        outcome = self.outcomes.get(query)
        if outcome is None:
            return self.default(query)
        if isinstance(outcome, Exception):
            raise outcome
        return outcome


@pytest.fixture()
def nasdaq(store, monkeypatch):
    fake = FakeNasdaq()
    monkeypatch.setitem(ladder._SENDERS, policy.TIER_IMPERSONATE, (fake.send, lambda: True))
    monkeypatch.setattr(pacing, "_sleep", lambda seconds: fake.sleeps.append(seconds))
    monkeypatch.setattr(polite_state, "_utcnow", lambda: fake.clock["now"])
    monkeypatch.setattr(task_module, "_now", lambda: fake.clock["now"])
    monkeypatch.setattr(task_module, "_clock", lambda: fake.clock["mono"])

    def no_network(*args, **kwargs):
        raise AssertionError("테스트가 실제 네트워크로 나가려 했습니다")

    monkeypatch.setattr(requests.Session, "send", no_network)
    ladder.reset()
    yield fake
    ladder.reset()


def test_받기_오류는_그_날짜의_실패(nasdaq):
    nasdaq.outcomes["2026-10-23"] = _reply(500, {})
    with pytest.raises(svc.ConsensusFetchError, match="^api.nasdaq.com HTTP 500$") as caught:
        svc.fetch_day(date(2026, 10, 22))
    assert isinstance(caught.value.__cause__, ladder.FetchFailed)
    nasdaq.outcomes["2026-10-23"] = TransportError("ReadTimeout")
    with pytest.raises(svc.ConsensusFetchError, match="^api.nasdaq.com ReadTimeout$") as caught:
        svc.fetch_day(date(2026, 10, 22))
    assert isinstance(caught.value.__cause__, ladder.FetchFailed)
    nasdaq.outcomes["2026-10-23"] = _reply(200, text=b"oops")
    with pytest.raises(svc.ConsensusShapeError, match="JSON"):
        svc.fetch_day(date(2026, 10, 22))
    nasdaq.outcomes["2026-10-23"] = _reply(403, {})
    with pytest.raises(svc.ConsensusFetchError, match=r"^거부됨 — api.nasdaq.com HTTP 403\(계층 impersonate\)") as caught:
        svc.fetch_day(date(2026, 10, 22))
    assert isinstance(caught.value.__cause__, http.SourceRejected)
    assert nasdaq.calls == ["2026-10-23"] * 4


def test_확인한_요청_문맥만_싣고_User_Agent는_덮어쓰지_않는다(nasdaq):
    svc.fetch_day(date(2026, 10, 22))
    assert nasdaq.headers == [{"Accept": "application/json, text/plain, */*", "Origin": "https://www.nasdaq.com",
                               "Referer": "https://www.nasdaq.com/"}]


def test_QA_1109_브라우저가_아닌_연결에_답하지_않아도_브라우저와_같은_연결로_받는다(store, monkeypatch):
    """2026-12-18부터 Nasdaq은 보통 연결에는 답을 한 바이트도 주지 않고, 브라우저와 같은 연결(계층 1)에만 답합니다(서버·PC 같음)."""
    asked = []

    def silent(self, request, **kwargs):
        raise requests.exceptions.ReadTimeout("read timed out")

    def browser_like(method, url, *, host, headers, params, data):
        asked.append((method, url, host, params))
        return Reply(status=200, headers={"content-type": "application/json; charset=utf-8"},
                     body=json.dumps(THURSDAY).encode("utf-8"), final_url=url)

    monkeypatch.setattr(requests.Session, "send", silent)
    monkeypatch.setattr(http.time, "sleep", lambda seconds: None)
    monkeypatch.setitem(ladder._SENDERS, policy.TIER_IMPERSONATE, (browser_like, lambda: True))

    rows = svc.fetch_day(date(2026, 10, 22))

    assert len(rows) == 11
    assert asked == [("GET", svc.NASDAQ_URL, "api.nasdaq.com", {"date": "2026-10-23"})]


def test_창은_동부_오늘부터_18일_안의_평일():
    days = task_module.horizon_days(date(2026, 10, 27))
    assert days[0] == date(2026, 10, 27) and days[-1] == date(2026, 11, 13)
    assert len(days) == 14 and all(day.weekday() < 5 for day in days)


def test_창은_패킷_창_끝을_공휴일_둘까지_덮는다():
    """
    패킷 창(백엔드 CalendarWindow)은 기준일 다음 세션 ~ 기준일 + 10거래일입니다. 미국 07:30 KST 결정 전 마지막 수집의 동부 오늘이
    기준일일 수 있어, 16일이면 금요일 기준일에 공휴일 하나(추수감사절)·목·금 기준일에 공휴일 둘(성탄·신년)일 때 창 끝이 밖이었습니다.
    끝 날짜는 NYSE 휴장(2026-11-26·12-25, 2027-01-01)으로 손으로 센 값입니다.
    """
    for basis, window_end in ((date(2026, 11, 13), date(2026, 11, 30)),    # 금 + 추수감사절 → 월(+17일)
                              (date(2026, 12, 17), date(2027, 1, 4)),      # 목 + 성탄·신년 → 월(+18일)
                              (date(2026, 12, 18), date(2027, 1, 5))):     # 금 + 성탄·신년 → 화(+18일)
        assert window_end in task_module.horizon_days(basis), basis


# ==============================================================================
# 4. 태스크 (PostgreSQL)
# ==============================================================================
def _payload(store) -> dict:
    return store.read_snapshot(catalog.SNAP_US_CONSENSUS).payload


def test_창의_평일마다_하루_뒤_date로_묻고_저장만_한다(store, nasdaq):
    detail = task_module.task_us_calendar_consensus()

    expected_days = [day.isoformat() for day in task_module.horizon_days(date(2026, 10, 27))]
    assert nasdaq.calls == [svc.query_date(date.fromisoformat(day)).isoformat() for day in expected_days]
    assert len(nasdaq.sleeps) == 13 and min(nasdaq.sleeps) > 3.5, "날짜 사이마다 계층의 틈(4초부터)"
    payload = _payload(store)
    assert list(payload["days"]) == expected_days
    assert (payload["forDate"], payload["horizon"]) == ("2026-10-27", {"from": "2026-10-27", "to": "2026-11-14"})
    assert (payload["source"], payload["queryOffsetDays"], payload["importance"]) == (svc.SOURCE, 1, None)
    assert payload["tradingView"]["status"] == "HTTP 403" and payload["failed"] == {}
    thursday = payload["days"]["2026-10-29"]
    assert {key: thursday[key] for key in ("date", "queryDate", "status", "fetchedAt", "count", "withForecast")} == {
        "date": "2026-10-29", "queryDate": "2026-10-30", "status": "ok", "fetchedAt": "2026-10-27T13:00:00+00:00",
        "count": 11, "withForecast": 6}
    assert thursday["rows"][0]["name"] == "Continuing Jobless Claims"
    assert payload["days"]["2026-10-28"]["rows"][8]["name"] == "Fed Interest Rate Decision"
    assert payload["days"]["2026-10-27"]["rows"] == []
    # 목 3일 × 11행 + 수 3일 × 10행, 컨센서스는 목 6행·수 4행.
    assert detail == ("미국 컨센서스 14/14일 받음(호출 14회) · 미국 행 63개 · 컨센서스 있는 행 30개 · "
                      "창 2026-10-27~2026-11-14(동부)")


def test_같은_동부_날짜에는_다시_묻지_않는다(store, nasdaq):
    task_module.task_us_calendar_consensus()
    saved = _payload(store)
    nasdaq.calls.clear()

    nasdaq.clock["now"] = datetime(2026, 10, 27, 23, 0, tzinfo=timezone.utc)   # 동부 19:00(KST 다음 날 08:00 — 같은 서버 창)
    detail = task_module.task_us_calendar_consensus()

    assert nasdaq.calls == [] and detail == "오늘(미국 동부 2026-10-27) 이미 받음 — 호출 0회 · 14일"
    assert _payload(store) == saved

    # 다음 동부 날짜(다음 서버 창)에는 창 전체를 다시 받습니다.
    nasdaq.clock["now"] = datetime(2026, 10, 28, 13, 0, tzinfo=timezone.utc)
    task_module.task_us_calendar_consensus()
    assert len(nasdaq.calls) == 13 and nasdaq.calls[0] == "2026-10-29"
    assert list(_payload(store)["days"])[0] == "2026-10-28"


def test_날짜_하나가_실패하면_직전_값을_잇고_다음_실행은_그날만_다시(store, nasdaq):
    task_module.task_us_calendar_consensus()
    before = _payload(store)["days"]["2026-10-29"]

    nasdaq.clock["now"] = datetime(2026, 10, 28, 13, 0, tzinfo=timezone.utc)
    nasdaq.outcomes["2026-10-30"] = _reply(503, {})
    ok, detail = tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])

    assert ok is True and "실패 1일 (사유: api.nasdaq.com HTTP 503)" in detail and "이전 값 1개(2026-10-29)" in detail
    payload = _payload(store)
    carried = payload["days"]["2026-10-29"]
    assert carried["isStale"] is True and carried["staleReason"] == "api.nasdaq.com HTTP 503"
    assert carried["rows"] == before["rows"] and carried["fetchedAt"] == before["fetchedAt"]
    assert payload["failed"] == {"2026-10-29": "api.nasdaq.com HTTP 503"}

    # 같은 동부 날짜의 다음 실행은 실패한(이어받은) 날만 다시 묻습니다.
    nasdaq.calls.clear()
    nasdaq.outcomes.clear()
    detail = task_module.task_us_calendar_consensus()
    assert nasdaq.calls == ["2026-10-30"]
    assert "오늘 이미 받은 12일은 그대로" in detail
    assert "isStale" not in _payload(store)["days"]["2026-10-29"] and _payload(store)["failed"] == {}


def test_하나도_못_받으면_EmptyResult이고_저장본을_덮지_않는다(store, nasdaq):
    store.put_snapshot(catalog.SNAP_US_CONSENSUS, {"marker": "이전"})
    for day in task_module.horizon_days(date(2026, 10, 27)):
        nasdaq.outcomes[svc.query_date(day).isoformat()] = TransportError("ReadTimeout")

    with pytest.raises(EmptyResult, match=r"새로 받은 날 없음\(0/14\) — 기존 저장본 유지 \(사유: api.nasdaq.com ReadTimeout / 연달아 2번"):
        task_module.task_us_calendar_consensus()
    assert _payload(store) == {"marker": "이전"}
    assert nasdaq.calls == ["2026-10-28", "2026-11-14"], "답하지 않는 출처에 창 전체를 묻지 않음(첫 날과 가장 먼 날만)"


def test_띄엄띄엄_실패하면_멈추지_않고_남은_날을_묻는다(store, nasdaq):
    for query in ("2026-10-28", "2026-10-30", "2026-11-03"):
        nasdaq.outcomes[query] = TransportError("ReadTimeout")

    detail = task_module.task_us_calendar_consensus()

    assert len(nasdaq.calls) == 14 and "미국 컨센서스 11/14일 받음(호출 14회)" in detail


def test_이웃한_두_날짜가_계속_실패해도_나머지_날은_받는다(store, nasdaq):
    """늘 오래된 날부터 물으면 회차마다 그 둘에서 멈춰 뒤의 날을 한 번도 묻지 못합니다."""
    for query in ("2026-10-28", "2026-10-29"):
        nasdaq.outcomes[query] = _reply(500, {})

    assert "미국 컨센서스 12/14일 받음(호출 14회)" in task_module.task_us_calendar_consensus()
    payload = _payload(store)
    assert list(payload["failed"]) == ["2026-10-27", "2026-10-28"] and list(payload["days"]) == sorted(payload["days"])

    nasdaq.calls.clear()
    with pytest.raises(EmptyResult, match=r"0/2"):
        task_module.task_us_calendar_consensus()
    assert nasdaq.calls == ["2026-10-28", "2026-10-29"], "다음 회차는 그 둘만"


def test_운영_서버가_아니면_두_태스크_모두_묻지_않는다(store, nasdaq, monkeypatch):
    monkeypatch.setenv(polite.ENV_ENABLED, "false")
    with pytest.raises(Idle, match="운영 서버에서만"):
        task_module.task_us_calendar_consensus()

    now = nasdaq.clock["now"]
    monkeypatch.setattr(us_release, "_now", lambda: now)
    monkeypatch.setattr(us_release.flex, "_utcnow", lambda: now)
    store.put_snapshot(catalog.SNAP_US_CONSENSUS, {"days": {"2026-10-27": {"rows": [{"name": "GDP", "timeEt": "08:30"}]}}})
    us_release.flex.set_due(us_release.TASK_NAME, us_release.SCHEDULE_ITEM, now - timedelta(seconds=1))
    with pytest.raises(Idle, match="운영 서버에서만"):
        us_release.task_us_consensus_release()

    assert nasdaq.calls == [] and store.fetch_host(svc.HOST) is None
    due = us_release.flex.due_map(us_release.TASK_NAME)[us_release.SCHEDULE_ITEM]
    assert due > now + timedelta(hours=12), "매분 되묻지 않고 다음 평일로"


def test_하루_예산에서_발표_직후_태스크의_몫은_남긴다(store, nasdaq):
    limit = policy.policy_for(svc.HOST).daily_budget
    today_kst = nasdaq.clock["now"].astimezone(polite_state.kst.KST).date()
    for _ in range(limit - svc.RELEASE_DAILY_CAP - 3):
        assert store.take_fetch_budget(svc.HOST, today_kst, limit)

    detail = task_module.task_us_calendar_consensus()

    assert len(nasdaq.calls) == 3 and "3/14일 받음(호출 3회)" in detail
    assert polite_state.budget_left(svc.HOST, limit) == svc.RELEASE_DAILY_CAP == us_release.NASDAQ_DAILY_CAP
    assert set(_payload(store)["failed"].values()) == {"오늘 요청 예산에서 발표 직후 몫(8건)만 남음 — 다음 실행"}


def test_예산을_다_쓴_다음_날에는_다시_창_전체를_묻는다(store, nasdaq):
    limit = policy.policy_for(svc.HOST).daily_budget
    today_kst = nasdaq.clock["now"].astimezone(polite_state.kst.KST).date()
    while store.take_fetch_budget(svc.HOST, today_kst, limit):
        pass
    with pytest.raises(EmptyResult, match="발표 직후 몫"):
        task_module.task_us_calendar_consensus()
    assert nasdaq.calls == []

    nasdaq.clock["now"] = datetime(2026, 10, 27, 15, 5, tzinfo=timezone.utc)   # KST 10-28 00:05 — 동부로는 같은 날
    task_module.task_us_calendar_consensus()
    assert len(nasdaq.calls) == 14


def test_하루_종일_받지_못해도_창_전체와_발표_직후_몫이_예산에_남는다():
    window = max(len(task_module.horizon_days(date(2026, 10, 1) + timedelta(days=offset))) for offset in range(7))
    limit = policy.policy_for(svc.HOST).daily_budget
    assert limit >= 24 * task_module.MAX_FAILED_IN_A_ROW + window + svc.RELEASE_DAILY_CAP


def test_잠금을_쥔_채_가장_오래_걸려도_발표_직후_줄이_개장_45분_전_결정보다_먼저_실린다():
    """08:30 발표 + 최대 4분에 온 발표 직후 태스크가 하루 1회 태스크의 잠금을 끝까지 기다려도 08:45(ADR 0039의 미국 결정) 전입니다."""
    gap = policy.policy_for(svc.HOST).gap
    longest = task_module.TIME_LIMIT_SECONDS + gap.long_high + 1 + sum(impersonate.DEFAULT_TIMEOUT)
    assert us_release.AFTER_MINUTES[1] * 60 + longest < 15 * 60


def test_출처가_거부하면_그_실행을_멈춘다(store, nasdaq):
    nasdaq.outcomes["2026-10-29"] = _reply(429, {})   # 둘째 날(10-28)

    ok, detail = tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])

    # 받은 날은 저장하지만 실행 기록은 거부 — 백엔드 InfoStore.rejections가 error이고 '거부됨: '으로 시작하는 실행만 셉니다.
    assert ok is False and detail.startswith("거부됨: ") and _state(store) == ("blocked", 1)
    assert nasdaq.calls == ["2026-10-28", "2026-10-29"]
    payload = _payload(store)
    assert list(payload["days"]) == ["2026-10-27"]
    assert len(payload["failed"]) == 13 and len(set(payload["failed"].values())) == 1
    assert payload["failed"]["2026-10-28"].startswith("거부됨 — api.nasdaq.com HTTP 429(계층 impersonate) · ")
    assert "미국 컨센서스 1/14일 받음(호출 2회)" in detail

    # 닫힌 동안의 회차는 묻지 않습니다. 거부 이력(최근 30일 거부 횟수)에도 들지 않습니다 — 새로 거부당한 것이 아니므로.
    nasdaq.calls.clear()
    ok, detail = tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])
    assert (ok, nasdaq.calls) == (False, []) and "묻지 않음(외부 호출 0회)" in detail and not detail.startswith("거부됨")
    assert _payload(store) == payload


def test_실업수당_청구가_목요일에_없으면_날짜가_밀린_것으로_보고_저장하지_않는다(store, nasdaq):
    store.put_snapshot(catalog.SNAP_US_CONSENSUS, {"marker": "이전"})
    # Nasdaq이 어긋남을 고쳐 date=D가 D의 행을 준다면, date=E+1로 물은 수요일 칸에 목요일 행이 옵니다.
    for day in task_module.horizon_days(date(2026, 10, 27)):
        query = svc.query_date(day).isoformat()
        nasdaq.outcomes[query] = _reply(200, THURSDAY if day.weekday() == 2 else EMPTY)

    with pytest.raises(EmptyResult, match=r"Nasdaq 날짜 어긋남이 바뀐 것 같음 — 실업수당 청구\(목요일 발표\)가 2026-10-28\(수\), "
                                          r"2026-11-04\(수\), 2026-11-11\(수\)에 옴"):
        task_module.task_us_calendar_consensus()
    assert _payload(store) == {"marker": "이전"}


def test_공휴일_주처럼_수요일에_한_번만_오면_그대로_저장(store, nasdaq):
    for day in task_module.horizon_days(date(2026, 10, 27)):
        query = svc.query_date(day).isoformat()
        nasdaq.outcomes[query] = _reply(200, THURSDAY if day == date(2026, 11, 4) else EMPTY)
    task_module.task_us_calendar_consensus()
    assert _payload(store)["days"]["2026-11-04"]["count"] == 11


def test_시간_상한이_지나면_남은_날은_다음_실행(store, nasdaq):
    nasdaq.seconds_per_call = task_module.TIME_LIMIT_SECONDS / 2
    detail = task_module.task_us_calendar_consensus()

    assert len(nasdaq.calls) == 3   # 0·120·240초에 시작, 360초부터는 새 요청 없음
    payload = _payload(store)
    assert len(payload["days"]) == 3 and len(payload["failed"]) == 11
    assert set(payload["failed"].values()) == {"시간 상한(240초) — 다음 실행"}
    assert "미국 컨센서스 3/14일 받음(호출 3회)" in detail


# ==============================================================================
# 5. 출처 상태 — 백엔드가 이 표를 읽어 끊김을 알립니다(QA-1110)
# ==============================================================================
def test_QA_1110_받지_못하면_출처_상태에_남겨_끊김_알림이_걸린다(store, nasdaq):
    """백엔드 SourceIncidents의 문턱은 '받지 못함' 연속 3회입니다."""
    task_module.task_us_calendar_consensus()
    for query in [svc.query_date(day).isoformat() for day in task_module.horizon_days(date(2026, 10, 28))]:
        nasdaq.outcomes[query] = TransportError("ReadTimeout")
    for hour in (13, 14, 15):
        nasdaq.clock["now"] = datetime(2026, 10, 28, hour, 0, tzinfo=timezone.utc)
        tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])

    state = store.source_state("us_calendar_consensus")
    assert (state["status"], state["streak"], state["last_ok_at"]) == ("failed", 3, NOW)
    assert "api.nasdaq.com ReadTimeout" in state["reason"]


def _state(store) -> tuple | None:
    row = store.source_state("us_calendar_consensus")
    return None if row is None else (row["status"], row["streak"])


def test_출처_상태는_물은_실행만_남긴다(store, nasdaq):
    task_module.task_us_calendar_consensus()
    assert _state(store) == ("ok", 1)
    task_module.task_us_calendar_consensus()                        # 이미 받은 날 — 묻지 않음
    assert _state(store) == ("ok", 1)
    assert store.source_state("us_calendar_consensus")["stale_after_minutes"] == 3 * 24 * 60

    nasdaq.clock["now"] = datetime(2026, 10, 28, 13, 0, tzinfo=timezone.utc)
    nasdaq.seconds_per_call = task_module.TIME_LIMIT_SECONDS / 2    # 시간이 모자라 일부를 보내지 않음 — 출처의 문제가 아님
    task_module.task_us_calendar_consensus()
    assert len(_payload(store)["failed"]) == 10 and _state(store) == ("ok", 1)


def test_거부는_차단으로_남고_닫힌_동안에도_그대로다(store, nasdaq):
    nasdaq.outcomes["2026-10-28"] = _reply(403, {})
    tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])
    row = store.source_state("us_calendar_consensus")
    assert row["status"] == "blocked" and row["reason"].startswith("api.nasdaq.com HTTP 403(계층 impersonate) · ")

    nasdaq.clock["now"] = NOW + timedelta(minutes=20)
    tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])
    assert nasdaq.calls == ["2026-10-28"] and _state(store) == ("blocked", 1)
    assert store.source_state("us_calendar_consensus")["last_run_at"] == NOW, "묻지 않은 회차가 '끊김 시작'을 밀지 않음"

    nasdaq.outcomes.clear()
    nasdaq.clock["now"] = NOW + timedelta(hours=2)                  # 첫 물러남은 30~60분
    task_module.task_us_calendar_consensus()
    assert _state(store) == ("ok", 1)


def test_발표_직후_태스크가_닫은_호스트도_차단으로_한_번_남긴다(store, nasdaq):
    task_module.task_us_calendar_consensus()
    polite_state.note_rejected(svc.HOST, "HTTP 403(계층 impersonate)")
    nasdaq.clock["now"] = datetime(2026, 10, 28, 4, 0, tzinfo=timezone.utc)      # 다음 동부 날짜, 아래에서 물러남을 그 뒤까지 늘림
    store.save_fetch_host(svc.HOST, blocked_until=datetime(2026, 10, 28, 9, 0, tzinfo=timezone.utc))
    nasdaq.calls.clear()
    for _ in range(2):
        with pytest.raises(EmptyResult, match="묻지 않음"):
            task_module.task_us_calendar_consensus()
    assert nasdaq.calls == [] and _state(store) == ("blocked", 1)


def test_닫힌_동안_발표_직후_태스크가_또_거부당하면_새_사유로_한_번_고쳐_적는다(store, nasdaq):
    """그대로 두면 두 번째 거부 뒤에도 '첫 거부'가 남아 끊김 알림이 다음 날까지 미뤄집니다(ADR 0035 덧붙임 2026-12-27)."""
    nasdaq.outcomes["2026-10-28"] = _reply(403, {})
    tasks.run_task(tasks.TASKS_BY_NAME["us_calendar_consensus"])
    assert "첫 거부" in store.source_state("us_calendar_consensus")["reason"]

    polite_state.note_rejected(svc.HOST, "HTTP 403(계층 impersonate)")          # 물러남이 풀린 뒤 발표 직후 태스크가 당한 두 번째 거부
    for minutes in (20, 40):
        nasdaq.clock["now"] = NOW + timedelta(minutes=minutes)
        with pytest.raises(EmptyResult, match="묻지 않음"):
            task_module.task_us_calendar_consensus()
    row = store.source_state("us_calendar_consensus")
    assert "연속 2회 거부" in row["reason"] and (row["status"], row["streak"]) == ("blocked", 2)
    assert row["last_run_at"] == NOW + timedelta(minutes=20), "같은 닫힘은 다시 적지 않음"


def test_발표_직후_태스크가_닫은_것은_이_태스크의_앞_거부로_세지_않는다(store, nasdaq):
    polite_state.note_rejected(svc.HOST, "HTTP 403(계층 impersonate)")          # 이 태스크는 아직 거부당한 적이 없음
    for minutes in (5, 10):                                                     # 첫 물러남의 가장 짧은 값(30분) 안에서
        nasdaq.clock["now"] = NOW + timedelta(minutes=minutes)
        with pytest.raises(EmptyResult, match="묻지 않음"):
            task_module.task_us_calendar_consensus()
    row = store.source_state("us_calendar_consensus")
    assert row["reason"].endswith(f" · {polite_state.NOT_SENT}") and "첫 거부" in row["reason"]
    assert row["last_run_at"] == NOW + timedelta(minutes=5), "표지가 붙었어도 같은 닫힘은 다시 적지 않음"

    polite_state.note_success(svc.HOST, "impersonate")                          # 발표 직후 태스크가 통과(그 태스크는 판정을 적지 않음)
    store.save_fetch_host(svc.HOST, blocked_until=None, blocked_reason=None)
    nasdaq.outcomes["2026-10-28"] = _reply(403, {})
    with pytest.raises(EmptyResult):
        task_module.task_us_calendar_consensus()
    assert "첫 거부" in store.source_state("us_calendar_consensus")["reason"]


def test_몇_날만_잠깐_빈_답이면_형식_바뀜으로_적지_않는다(store, nasdaq):
    """형식 바뀜은 연속 2회에 알립니다. 2026-11-25에는 한두 날짜의 빈 답이 네 회차 이어졌다가 스스로 풀렸습니다."""
    nasdaq.outcomes["2026-11-03"] = _reply(200, {"data": None})
    task_module.task_us_calendar_consensus()
    assert _state(store) is None and list(_payload(store)["failed"]) == ["2026-11-02"]
    for _ in range(3):
        with pytest.raises(EmptyResult, match="data.rows"):
            task_module.task_us_calendar_consensus()
    assert _state(store) is None

    nasdaq.outcomes.clear()
    task_module.task_us_calendar_consensus()
    assert _state(store) == ("ok", 1)


def test_모양이_다르거나_날짜가_밀리면_형식_바뀜으로_남긴다(store, nasdaq):
    days = task_module.horizon_days(date(2026, 10, 27))
    for day in days:
        nasdaq.outcomes[svc.query_date(day).isoformat()] = _reply(200, {"data": {}})
    with pytest.raises(EmptyResult, match="data.rows"):
        task_module.task_us_calendar_consensus()
    assert _state(store) == ("format", 1)

    for day in days:
        nasdaq.outcomes[svc.query_date(day).isoformat()] = _reply(200, THURSDAY if day.weekday() == 2 else EMPTY)
    with pytest.raises(EmptyResult, match="날짜 어긋남"):
        task_module.task_us_calendar_consensus()
    assert _state(store) == ("format", 2)


def test_출처_상태를_쓰지_못해도_저장은_된다(store, nasdaq, monkeypatch):
    def broken(*args, **kwargs):
        raise RuntimeError("DB")

    monkeypatch.setattr(store, "note_source_state", broken)
    task_module.task_us_calendar_consensus()
    assert len(_payload(store)["days"]) == 14
