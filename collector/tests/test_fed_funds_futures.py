"""
tests/test_fed_funds_futures.py
연방기금선물 13개월(태스크 fed_funds_futures — ADR 0061). **지금은 자리만** 있어, 수집을 붙이는 작업이 이 파일을 통째로 바꿉니다.
오래 가는 사실(등록·자리·Yahoo 표시·저장본 이름·쓰는 모듈)은 test_task_registry.py·test_yahoo_budget.py·test_table_ownership.py에 있습니다.

외부 네트워크·DB에 나가지 않습니다(실행 기록은 스텁).
"""
from __future__ import annotations

import pytest

from app import http, tasks
from app.services import fred, sector


def test_자리만_있는_동안은_외부를_부르지_않고_정상으로_끝나며_저장하지_않는다(monkeypatch):
    def forbidden(*args, **kwargs):
        raise AssertionError("자리만 있는 태스크가 외부나 저장본에 손댔습니다")

    recorded = []
    monkeypatch.setattr(http, "get_session", forbidden)
    monkeypatch.setattr(sector, "collect_daily_closes", forbidden)
    monkeypatch.setattr(fred, "collect_series", forbidden)
    for name in ("read_snapshot", "put_snapshot", "put_timeseries"):
        monkeypatch.setattr(tasks.store, name, forbidden)
    monkeypatch.setattr(tasks.store, "record_task_run", lambda run_id, name, **row: recorded.append((name, row["status"], row["detail"])))

    with pytest.raises(tasks.Idle):
        tasks.task_fed_funds_futures()
    ok, detail = tasks.run_task(tasks.TASKS_BY_NAME["fed_funds_futures"])

    assert ok and "아직 붙이지 않음" in detail and "외부 호출 0회" in detail
    assert recorded == [("fed_funds_futures", "ok", detail)], "할 일 없는 실행은 실패(empty)가 아니라 정상으로 적음(QA-996)"
