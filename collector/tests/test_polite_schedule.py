"""
tests/test_polite_schedule.py
polite 속도군의 비주기 일정(app/tasks/polite·runner.run_polite_due·main의 틱 — ADR 0026 결정 7, 명세 docs/specs/2026-11-05-polite-fetch.md §4).

고정하는 규칙
  1. 기동 직후에는 받지 않습니다 — 일정이 없는 태스크는 첫 실행 시각(5~45분 뒤)만 정하고 외부를 부르지 않습니다. 스케줄러의 틱도
     next_run_time 없이 등록돼 한 주기 뒤에 처음 돕니다.
  2. 때가 아니면 태스크 본문을 부르지 않습니다(수동 단일 실행·전체 수집도 같은 확인을 지남).
  3. 실행이 끝나면 성공이든 실패든 다음 시각을 그 태스크 구간 안에서 무작위로 정합니다 — 같은 간격이 되풀이되지 않습니다.
  4. 출처가 닫혀 있으면 닫힘이 풀린 뒤로, 포기한 출처면 한 주 뒤로 미룹니다.
  5. 틱은 polite 태스크 가운데 때가 된 것만 이름으로 실행합니다. polite는 주기 설정·/collect 그룹·/status 주기 표에 없습니다.

외부 네트워크에 나가지 않습니다. 표는 시험마다 새 스키마이고 시계는 손으로 돌립니다.
"""
from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone

import pytest

from app import main, settings, tasks
from app import store as app_store
from app.fetch import ladder, state
from app.tasks import polite, runner

NAME = "polite_probe"
CADENCE = polite.Cadence(low_minutes=180, high_minutes=360)


@pytest.fixture()
def clock(monkeypatch):
    now = {"t": datetime(2026, 11, 5, 3, 0, tzinfo=timezone.utc)}
    monkeypatch.setattr(state, "_utcnow", lambda: now["t"])
    return now


def _due_in(clock, name: str = NAME) -> timedelta:
    return state.due_at(name) - clock["t"]


def _make_due(clock, name: str = NAME) -> None:
    state.set_due_at(name, clock["t"] - timedelta(seconds=1))


# ==============================================================================
# 1·2. 기동 직후와 때가 아닐 때
# ==============================================================================
def test_일정이_없으면_첫_실행_시각만_정하고_본문을_부르지_않는다(store, clock):
    called = []

    with pytest.raises(tasks.EmptyResult, match="첫 실행을 .* 기동 직후에는 받지 않음"):
        polite.scheduled(NAME, CADENCE, lambda: called.append(1) or "받음")

    assert called == []
    assert timedelta(minutes=5) <= _due_in(clock) <= timedelta(minutes=45)


def test_때가_아니면_본문을_부르지_않고_일정도_그대로(store, clock):
    state.set_due_at(NAME, clock["t"] + timedelta(hours=2))
    called = []

    with pytest.raises(tasks.EmptyResult, match="아직 때가 아님"):
        polite.scheduled(NAME, CADENCE, lambda: called.append(1) or "받음")

    assert called == [] and _due_in(clock) == timedelta(hours=2)


# ==============================================================================
# 3. 다음 시각
# ==============================================================================
def test_때가_되면_실행하고_다음_시각을_구간_안에서_정한다(store, clock):
    _make_due(clock)

    detail = polite.scheduled(NAME, CADENCE, lambda: "12건 받음")

    assert detail.startswith("12건 받음 · 다음 ") and detail.endswith(" KST")
    assert timedelta(hours=3) <= _due_in(clock) <= timedelta(hours=6)


def test_다음_간격은_되풀이되지_않는다(store, clock):
    gaps = set()
    for _ in range(12):
        _make_due(clock)
        polite.scheduled(NAME, CADENCE, lambda: "받음")
        gaps.add(_due_in(clock))

    assert len(gaps) == 12
    assert all(timedelta(hours=3) <= gap <= timedelta(hours=6) for gap in gaps)


def test_본문이_실패해도_다음_시각을_정한다(store, clock):
    _make_due(clock)

    def boom():
        raise RuntimeError("파싱 실패")

    with pytest.raises(RuntimeError, match="파싱 실패"):
        polite.scheduled(NAME, CADENCE, boom)

    assert timedelta(hours=3) <= _due_in(clock) <= timedelta(hours=6), "실패한 실행을 다음 틱마다 되풀이하지 않습니다"


@pytest.mark.parametrize("error", [ladder.FetchSkipped("오늘 요청 예산(12건)을 다 써서 보내지 않음"), ladder.FetchFailed("host HTTP 503")])
def test_보내지_못했거나_받지_못하면_저장본을_유지하고_수집_결과_없음(store, clock, error):
    _make_due(clock)

    def work():
        raise error

    with pytest.raises(tasks.EmptyResult, match="기존 저장본 유지 · 다음 "):
        polite.scheduled(NAME, CADENCE, work)

    assert timedelta(hours=3) <= _due_in(clock) <= timedelta(hours=6)


# ==============================================================================
# 4. 닫힌 출처
# ==============================================================================
def test_닫힌_출처면_닫힘이_풀린_뒤로_미룬다(store, clock):
    _make_due(clock)
    until = clock["t"] + timedelta(hours=20)

    def work():
        raise ladder.FetchRejected(state.Closed("calendar.example", "HTTP 403(계층 impersonate)", until, False))

    with pytest.raises(ladder.FetchRejected):
        polite.scheduled(NAME, CADENCE, work)

    assert state.due_at(NAME) > until, "닫힌 동안에는 다시 돌지 않습니다"
    assert state.due_at(NAME) - until <= timedelta(hours=1, minutes=30), "풀린 뒤 오래 미루지도 않습니다"


def test_닫힘이_다음_실행보다_먼저_풀리면_보통_간격대로(store, clock):
    _make_due(clock)
    until = clock["t"] + timedelta(minutes=40)

    def work():
        raise ladder.FetchRejected(state.Closed("calendar.example", "HTTP 403(계층 impersonate)", until, False))

    with pytest.raises(ladder.FetchRejected):
        polite.scheduled(NAME, CADENCE, work)

    assert timedelta(hours=3) <= _due_in(clock) <= timedelta(hours=6)


def test_포기한_출처는_한_주_뒤에_다시_본다(store, clock):
    _make_due(clock)

    def work():
        raise ladder.FetchRejected(state.Closed("calendar.example", "HTTP 403(계층 impersonate)", None, True))

    with pytest.raises(ladder.FetchRejected, match="포기"):
        polite.scheduled(NAME, CADENCE, work)

    assert _due_in(clock) == timedelta(days=polite.GIVE_UP_RECHECK_DAYS)


# ==============================================================================
# 5. 틱
# ==============================================================================
def test_틱은_polite_태스크_가운데_때가_된_것만_이름으로_실행한다(store, clock, monkeypatch):
    probes = (
        tasks.Task("polite_due", polite.SPEED, lambda: "x", ""),
        tasks.Task("polite_later", polite.SPEED, lambda: "x", ""),
        tasks.Task("polite_new", polite.SPEED, lambda: "x", ""),
        tasks.Task("slow_one", "slow", lambda: "x", ""),
    )
    monkeypatch.setattr(runner, "ALL_TASKS", probes)
    state.set_due_at("polite_due", clock["t"] - timedelta(minutes=1))
    state.set_due_at("polite_later", clock["t"] + timedelta(hours=1))
    ran: list[str] = []
    monkeypatch.setattr(runner, "run_group", lambda group=None, task_name=None: ran.append(task_name))

    assert runner.run_polite_due() == ["polite_due", "polite_new"]
    assert ran == ["polite_due", "polite_new"], "일정이 없는 태스크는 한 번 불러 첫 실행 시각을 정하게 합니다"


def test_일정_표를_읽지_못하면_그_틱만_건너뛴다(monkeypatch):
    monkeypatch.setattr(runner, "ALL_TASKS", (tasks.Task("polite_due", polite.SPEED, lambda: "x", ""),))

    def broken(name):
        raise RuntimeError("DB에 닿지 못함")

    monkeypatch.setattr(polite, "should_run", broken)
    monkeypatch.setattr(runner, "run_group", lambda **kwargs: pytest.fail("실행하면 안 됩니다"))

    assert runner.run_polite_due() == []


def test_등록된_polite_태스크는_실행기에_긴_상한이_있고_주기_설정에는_없다():
    names = [task.name for task in tasks.ALL_TASKS if task.speed == polite.SPEED]

    assert "econ_calendar_tradingview" in names
    assert all(tasks.deadline_for(tasks.TASKS_BY_NAME[name]) == 900.0 for name in names)
    with pytest.raises(KeyError):
        settings.interval_seconds(polite.SPEED)


def test_스케줄러의_polite_틱은_기동_직후에_돌지_않는다(monkeypatch):
    jobs: list[dict] = []

    class FakeScheduler:
        def __init__(self, **kwargs):
            pass

        def add_job(self, func, trigger, **kwargs):
            jobs.append({"func": func, "trigger": trigger, **kwargs})

        def start(self):
            pass

        def shutdown(self, wait=False):
            pass

    for name in ("get_pool", "close_pool", "init_schema"):
        monkeypatch.setattr(app_store, name, lambda *a, **k: None)
    monkeypatch.setattr(app_store, "purge_retired_datasets", lambda: 0)
    monkeypatch.setattr(app_store, "mark_stale_runs_interrupted", lambda: 0)
    monkeypatch.setattr(main.krcalendar, "load_from_store", lambda: 0)
    monkeypatch.setattr(main, "API_TOKEN", "test-token")
    monkeypatch.setattr(settings, "scheduler_enabled", lambda: True)
    monkeypatch.setattr(main, "BackgroundScheduler", FakeScheduler)
    monkeypatch.setattr(main, "_last_quotes_at", lambda: None)
    monkeypatch.setattr(main, "slow_first_run", lambda now, last, minute: now)

    async def enter_and_exit() -> None:
        async with main.lifespan(main.app):
            pass

    asyncio.run(enter_and_exit())

    by_id = {job["id"]: job for job in jobs}
    # flex(탄력 주기 — ADR 0040)의 틱도 같은 방식으로 등록됩니다(test_group_schedule.py의 test_flex_틱은_…).
    # flex 느린 줄(QA-1016)은 틱 작업이 하나 더 있습니다(test_group_schedule.py의 test_QA_1016_…).
    assert set(by_id) == {"collect-fast", "collect-slow", "collect-weekly", "collect-session", "collect-polite", "collect-flex",
                          "collect-flex-slow"}
    tick = by_id["collect-polite"]
    assert "next_run_time" not in tick, "다른 군은 기동 직후 한 번 돌지만 polite 틱은 한 주기 뒤에 처음 돕니다"
    assert (tick["trigger"], tick["seconds"], tick["jitter"]) == ("interval", 300, 120)
    assert tick["max_instances"] == 1 and tick["func"] is main._run_polite_job
    # slow의 기동 직후 한 번은 slow_first_run이 정함(여기서는 돌게 스텁 — 규칙은 test_group_schedule)
    assert all("next_run_time" in by_id[f"collect-{group}"] for group in ("fast", "slow", "weekly", "session"))


def test_수집_그룹_API와_주기_표에는_polite가_없다(monkeypatch):
    from fastapi.testclient import TestClient

    monkeypatch.setattr(main, "API_TOKEN", "")
    monkeypatch.setattr(main.store, "store_stats", lambda task_names: {})
    client = TestClient(main.app)

    assert client.post("/collect?group=polite").status_code == 422
    assert "polite" not in client.get("/status").json()["intervals"]


# ==============================================================================
# 이어진 거부 (ADR 0035 덧붙임 2026-12-27 — 백엔드는 사유의 '첫 거부'를 보고 텔레그램을 미룸)
# ==============================================================================
HOST = "feed.example.com"


def _passes_then_rejected():
    """한 실행 안에서 피드·로그인은 통과하고 그다음 요청이 거부됨 — 호스트의 연속 거부는 실행마다 다시 1이 됩니다."""
    state.note_success(HOST, "impersonate")
    raise ladder.FetchRejected(state.note_rejected(HOST, "HTTP 403(계층 impersonate)"))


def _run(clock, work, *, hours: float = 12) -> str:
    clock["t"] += timedelta(hours=hours)
    _make_due(clock)
    try:
        polite.scheduled(NAME, CADENCE, work)
    except ladder.FetchRejected:
        pass
    return app_store.source_state(NAME)["reason"] or ""


def test_한_실행_안에서_통과한_뒤_거부되는_일이_이어지면_첫_거부로_남지_않는다(store, clock):
    first = _run(clock, _passes_then_rejected)
    assert state.FIRST_REJECTION in first

    second = _run(clock, _passes_then_rejected)
    assert state.FIRST_REJECTION not in second and " · 이어진 거부 · " in second
    assert "첫 거부" in state.closed(HOST).reason, "호스트의 셈은 그대로 — 그 태스크의 판정에만"

    assert _run(clock, lambda: "받음") == ""
    assert state.FIRST_REJECTION in _run(clock, _passes_then_rejected), "정상이 된 뒤에는 다시 첫 거부부터"


def test_닫혀_있어_보내지_않은_실행은_이어진_거부로_세지_않는다(store, clock):
    _run(clock, _passes_then_rejected)

    def shut():
        raise ladder.FetchRejected(state.closed(HOST), sent=False)

    assert state.FIRST_REJECTION in _run(clock, shut, hours=0.1)
    assert "이어진 거부" in _run(clock, _passes_then_rejected), "그 사이 보내지 않은 실행이 있어도 앞의 거부와 이어짐"


def test_연속_거부와_포기의_사유는_그대로다(store, clock):
    def rejected():
        raise ladder.FetchRejected(state.note_rejected(HOST, "HTTP 403(계층 impersonate)"))

    reasons = [_run(clock, rejected, hours=48) for _ in range(5)]
    assert "첫 거부" in reasons[0] and "연속 2회 거부" in reasons[1] and "연속 5회 거부로 포기" in reasons[4]
    assert not any("이어진" in reason for reason in reasons)


def test_포기를_풀어_준_뒤에는_첫_거부부터_다시_센다(store, clock):
    """푸는 절차(DATA_SOURCES)는 호스트와 일정의 행만 지웁니다 — 남은 '포기' 판정을 앞의 거부로 이으면 푼 뒤 한 번의 거부에 텔레그램이 갑니다."""
    def rejected():
        raise ladder.FetchRejected(state.note_rejected(HOST, "HTTP 403(계층 impersonate)"))

    reasons = [_run(clock, rejected, hours=48) for _ in range(5)]
    assert state.GAVE_UP in reasons[-1]
    still = _run(clock, lambda: (_ for _ in ()).throw(ladder.FetchRejected(state.closed(HOST), sent=False)), hours=24 * 8)
    assert still == reasons[-1], "풀기 전의 확인은 사유를 바꾸지 않음"

    with app_store.connection() as conn:
        conn.execute("DELETE FROM fetch_hosts WHERE host = %s", (HOST,))
    first = _run(clock, _passes_then_rejected)
    assert state.FIRST_REJECTION in first and "이어진" not in first
    assert "이어진 거부" in _run(clock, _passes_then_rejected)


def test_앞_판정을_읽지_못하면_사유를_그대로_남긴다(store, clock, monkeypatch):
    def broken(name):
        raise RuntimeError("DB 없음")

    monkeypatch.setattr(app_store, "source_state", broken)
    shut = state.Closed(HOST, "HTTP 403 · 첫 거부", clock["t"] + timedelta(hours=1), False)
    assert polite.blocked_reason(NAME, shut, sent=True) == polite.blocked_reason(NAME, shut, sent=False) == shut.message()


@pytest.mark.parametrize("unsent_runs", [1, 2])
def test_다른_태스크가_닫아_보내지_않은_실행은_앞의_거부로_세지_않는다(store, clock, unsent_runs):
    """
    같은 호스트를 쓰는 태스크가 셋인 출처(waedge)에서, 남이 닫은 동안 깬 실행을 자기 거부로 세면 한참 뒤의 첫 거부에 바로 텔레그램이 갑니다.
    """
    _run(clock, lambda: "받음")
    state.note_rejected(HOST, "HTTP 403(계층 impersonate)")          # 다른 태스크가 거부당해 닫음

    def shut():
        raise ladder.FetchRejected(state.closed(HOST), sent=False)

    for _ in range(unsent_runs):
        reason = _run(clock, shut, hours=0.1)
        assert reason.count(state.NOT_SENT) == 1 and state.FIRST_REJECTION in reason

    first = _run(clock, _passes_then_rejected)                        # 그 사이 호스트는 통과했고, 이 태스크는 처음 거부당함
    assert state.FIRST_REJECTION in first and state.NOT_SENT not in first
    assert "이어진 거부" in _run(clock, _passes_then_rejected)
