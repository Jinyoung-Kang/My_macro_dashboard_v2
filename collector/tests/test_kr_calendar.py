"""
tests/test_kr_calendar.py
한국 거시 일정(태스크 kr_calendar, v2 2단계 명세 §4-11·K20·B9) — 한국 책 Claude 계좌 패킷 1b_calendar의 원자료.

고정하는 규칙
  1. 금통위 2026·2027년 16회 상수(2027년은 한국은행 2026-10-29 보도자료), 끝 2027-11-25. 수집 창(KST 오늘부터 45일) 끝이 넘으면 '갱신 필요' + 메모.
  2. 주요 발표 — 소비자물가·고용·GDP 속보·경상수지는 2027년 말까지 옮긴 날짜, 수출입은 공식 연간 일정이 없어 '일정 미확인'(날짜를 지어내지 않는다, G8).
     창 안의 날짜가 events에 들고, 옮긴 범위 끝을 넘으면 '갱신 필요'.
  3. 한국 실적·컨센서스는 null + 사유(빈 목록이 아님). 외부 호출이 없고 실행마다 저장본을 다시 쓴다.
  4. 날짜는 KST — 서버 TZ(UTC) 날짜와 다를 때도 KST 오늘부터.

태스크 테스트는 PostgreSQL이 필요합니다(store 픽스처, macrodash_test).
"""
from __future__ import annotations

from datetime import date, datetime, timezone

import pytest
import requests

from app import catalog, tasks
from app.services import kr_calendar as svc
from app.tasks import kr_calendar as task_module

NOW = datetime(2026, 10, 27, 13, 0, tzinfo=timezone.utc)   # 10-27 22:00 KST


@pytest.fixture()
def clock(monkeypatch):
    moment = {"now": NOW}
    monkeypatch.setattr(task_module, "_now", lambda: moment["now"])

    def no_network(*args, **kwargs):
        raise AssertionError("kr_calendar가 외부로 나가려 했습니다")

    monkeypatch.setattr(requests.Session, "send", no_network)
    return moment


def _payload(store) -> dict:
    return store.read_snapshot(catalog.SNAP_KR_CALENDAR).payload


def test_weekly에서_공휴일_바로_뒤에_돌고_태스크는_35개():
    task = tasks.TASKS_BY_NAME["kr_calendar"]
    assert task.speed == "weekly" and task.run is task_module.task_kr_calendar
    names = [t.name for t in tasks.ALL_TASKS]
    assert names.index("kr_calendar") == names.index("kr_holidays") + 1
    assert len(tasks.ALL_TASKS) == len(tasks.TASKS_BY_NAME)  # 태스크 수는 test_task_registry.py 한 곳에서 셉니다


def test_데이터셋_이름():
    assert catalog.SNAP_KR_CALENDAR == "calendar.kr_events"


def test_금통위_2026_2027_상수():
    assert svc.BOK_MPB_MEETINGS == ("2026-01-15", "2026-02-26", "2026-04-10", "2026-05-28", "2026-07-16", "2026-08-27",
                                    "2026-10-22", "2026-11-26",
                                    "2027-01-14", "2027-02-25", "2027-04-09", "2027-05-27", "2027-07-15", "2027-08-26",
                                    "2027-10-15", "2027-11-25")
    assert svc.BOK_MPB_THROUGH == "2027-11-25" and svc.BOK_MPB_CHECKED_AT == "2026-12-24"
    weekdays = [date.fromisoformat(day).isoweekday() for day in svc.BOK_MPB_MEETINGS]
    assert weekdays == [4, 4, 5, 4, 4, 4, 4, 4] + [4, 4, 5, 4, 4, 4, 5, 4]   # 보도자료의 요일과 같음(04-10·04-09·10-15만 금요일)
    # 금융안정회의(3·6·9·12월 — 같은 보도자료에 함께 실림)는 금리를 정하지 않아 넣지 않습니다.
    assert {date.fromisoformat(day).month for day in svc.BOK_MPB_MEETINGS} == {1, 2, 4, 5, 7, 8, 10, 11}
    assert svc.BOK_MPB_SOURCE.startswith("https://www.bok.or.kr/portal/bbs/B0000502/view.do")


def test_주요_발표는_공식_일정표의_날짜이고_없는_것은_지어내지_않는다():
    assert [(r.key, r.name, r.agency) for r in svc.KR_RELEASES] == [
        ("CPI", "소비자물가동향", "국가데이터처"),
        ("EMPLOYMENT", "고용동향", "국가데이터처"),
        ("GDP", "실질 국내총생산(속보)", "한국은행"),
        ("CURRENT_ACCOUNT", "국제수지(잠정) — 경상수지", "한국은행"),
        ("TRADE", "수출입동향", "산업통상부"),
    ]
    by_key = {r.key: r for r in svc.KR_RELEASES}
    # 보도자료·보도계획 PDF의 날짜(2026-12-24 대조) — 월간 통계는 그 해 달마다 한 번, 소비자물가는 2027년 12월분이 12-31이라 한 번 더.
    assert by_key["CPI"].dates == (
        "2026-12-31", "2027-02-02", "2027-03-05", "2027-04-02", "2027-05-04", "2027-06-02", "2027-07-02", "2027-08-03", "2027-09-02",
        "2027-10-05", "2027-11-02", "2027-12-02", "2027-12-31")
    assert by_key["EMPLOYMENT"].dates == (
        "2027-01-13", "2027-02-17", "2027-03-17", "2027-04-14", "2027-05-12", "2027-06-09", "2027-07-14", "2027-08-11", "2027-09-22",
        "2027-10-13", "2027-11-10", "2027-12-15")
    assert by_key["GDP"].dates == ("2027-01-21", "2027-04-22", "2027-07-22", "2027-10-26")
    assert by_key["CURRENT_ACCOUNT"].dates == (
        "2027-01-08", "2027-02-04", "2027-03-05", "2027-04-07", "2027-05-11", "2027-06-04", "2027-07-08", "2027-08-05", "2027-09-03",
        "2027-10-08", "2027-11-04", "2027-12-07")
    dated = [r for r in svc.KR_RELEASES if r.dates]
    assert all(r.checked_at == "2026-12-24" and r.through == "2027-12-31" for r in dated)
    assert all(list(r.dates) == sorted(set(r.dates)) and date.fromisoformat(day).isoweekday() <= 5 for r in dated for day in r.dates)
    # 수출입동향은 공식 연간 일정표가 없어 비워 둡니다 — '매월 1일' 관행으로 채우지 않습니다.
    trade = by_key["TRADE"]
    assert (trade.dates, trade.checked_at, trade.through) == ((), None, None)
    assert svc.release_status(trade, date(2027, 1, 31)) == "일정 미확인"


def test_창_안의_금통위와_발표를_싣고_출처가_없는_발표만_미확인(store, clock):
    clock["now"] = datetime(2026, 12, 24, 13, 0, tzinfo=timezone.utc)   # 12-24 22:00 KST
    detail = task_module.task_kr_calendar()

    payload = _payload(store)
    macro = payload["macro"]
    assert macro["horizon"] == {"from": "2026-12-24", "to": "2027-02-07"}
    assert [(event["date"], event.get("key", event["kind"])) for event in macro["events"]] == [
        ("2026-12-31", "CPI"), ("2027-01-08", "CURRENT_ACCOUNT"), ("2027-01-13", "EMPLOYMENT"), ("2027-01-14", "MPB"),
        ("2027-01-21", "GDP"), ("2027-02-02", "CPI"), ("2027-02-04", "CURRENT_ACCOUNT")]
    assert macro["events"][3] == {
        "name": "금통위 통화정책방향 결정", "date": "2027-01-14", "kind": "MPB", "source": svc.BOK_MPB_SOURCE}
    assert macro["bok"] == {
        "source": svc.BOK_MPB_SOURCE,
        "checkedAt": "2026-12-24",
        "through": "2027-11-25",
        "status": "ok",
        "note": svc.BOK_MPB_NOTE,
    }
    assert macro["unconfirmed"] == ["TRADE"]
    assert macro["releases"]["GDP"] == {
        "name": "실질 국내총생산(속보)", "agency": "한국은행", "source": svc.BOK_STATS_SCHEDULE, "checkedAt": "2026-12-24",
        "through": "2027-12-31", "status": "ok"}
    assert macro["releases"]["TRADE"] == {
        "name": "수출입동향", "agency": "산업통상부", "source": "산업통상부 수출입동향 발표 일정(주소 미확인)", "checkedAt": None,
        "through": None, "status": "일정 미확인", "note": svc.UNCONFIRMED_NOTE}
    # 실적·컨센서스는 빈 목록이 아니라 null + 사유입니다(빈 목록은 0건으로 읽힘).
    assert (payload["earnings"], payload["earningsNote"]) == (None, "한국 실적 발표 일정 출처 없음")
    assert (payload["consensus"], payload["consensusNote"]) == (None, "한국 컨센서스 출처 없음")
    assert payload["generatedAt"] == "2026-12-24T13:00:00+00:00"
    assert detail == ("금통위 1회 · 주요 발표 6건(확인 4/5종) · 창 2026-12-24~2027-02-07 · 외부 호출 없음 · 일정 미확인: 수출입동향")


def test_창_끝이_상수_끝을_넘으면_갱신_필요(store, clock):
    clock["now"] = datetime(2027, 10, 20, 13, 0, tzinfo=timezone.utc)
    detail = task_module.task_kr_calendar()

    macro = _payload(store)["macro"]
    assert macro["horizon"]["to"] == "2027-12-04"
    assert macro["bok"]["status"] == "갱신 필요" and macro["bok"]["through"] == "2027-11-25"
    assert macro["bok"]["note"] == "2028 일정을 아직 옮기지 않음 — 한국은행 보도자료의 2027년 일정까지(2026-12-24 확인)"
    assert macro["releases"]["CPI"]["status"] == "ok"
    assert "갱신 필요: 금통위(상수 끝 2027-11-25 뒤 미게시)" in detail
    # 발표 일정은 2027년 말까지 — 창 끝이 해를 넘으면 함께 '갱신 필요'.
    clock["now"] = datetime(2027, 11, 20, 13, 0, tzinfo=timezone.utc)
    task_module.task_kr_calendar()
    releases = _payload(store)["macro"]["releases"]
    assert {key: entry["status"] for key, entry in releases.items()} == {
        "CPI": "갱신 필요", "EMPLOYMENT": "갱신 필요", "GDP": "갱신 필요", "CURRENT_ACCOUNT": "갱신 필요", "TRADE": "일정 미확인"}


def test_창_끝이_상수_안이면_ok(store, clock):
    clock["now"] = datetime(2026, 9, 10, 0, 0, tzinfo=timezone.utc)
    task_module.task_kr_calendar()

    macro = _payload(store)["macro"]
    assert macro["horizon"] == {"from": "2026-09-10", "to": "2026-10-25"}
    assert [event["date"] for event in macro["events"]] == ["2026-10-22"]
    assert macro["bok"]["status"] == "ok"


def test_창은_KST_오늘부터(store, clock):
    # 11-26 15:30 UTC = 11-27 00:30 KST — UTC 날짜(11-26)로 보면 11-26 금통위가 들지만 KST로는 이미 지남.
    clock["now"] = datetime(2026, 11, 26, 15, 30, tzinfo=timezone.utc)
    task_module.task_kr_calendar()

    macro = _payload(store)["macro"]
    assert macro["horizon"]["from"] == "2026-11-27"
    assert [event for event in macro["events"] if event["kind"] == "MPB"] == []


def test_발표일을_옮기면_창_안의_날짜가_들고_범위_끝을_넘으면_갱신_필요(store, clock, monkeypatch):
    cpi = svc.KrRelease("CPI", "소비자물가동향", "국가데이터처", "공표일정", dates=("2026-11-03", "2026-12-02"),
                        checked_at="2026-10-28", through="2026-12-02")
    trade = svc.KrRelease("TRADE", "수출입동향", "산업통상부", "일정", dates=("2026-11-01", "2027-01-01"),
                          checked_at="2026-10-28", through="2027-01-01")
    monkeypatch.setattr(svc, "KR_RELEASES", (cpi, trade))

    detail = task_module.task_kr_calendar()

    macro = _payload(store)["macro"]
    assert [(event["date"], event["kind"], event.get("key")) for event in macro["events"]] == [
        ("2026-11-01", "RELEASE", "TRADE"), ("2026-11-03", "RELEASE", "CPI"), ("2026-11-26", "MPB", None),
        ("2026-12-02", "RELEASE", "CPI")]
    assert macro["events"][0] == {"name": "수출입동향", "key": "TRADE", "date": "2026-11-01", "kind": "RELEASE",
                                  "agency": "산업통상부", "source": "일정"}
    assert macro["releases"]["CPI"]["status"] == "갱신 필요"     # 창 끝 12-11 > 12-02
    assert macro["releases"]["TRADE"]["status"] == "ok"          # 2027-01-01까지 옮김
    assert "note" not in macro["releases"]["CPI"] and macro["unconfirmed"] == []
    assert "주요 발표 3건(확인 2/2종)" in detail and "갱신 필요: 소비자물가동향" in detail


def test_실행마다_다시_쓴다(store, clock):
    store.put_snapshot(catalog.SNAP_KR_CALENDAR, {"marker": "이전"})
    task_module.task_kr_calendar()
    assert "marker" not in _payload(store)
