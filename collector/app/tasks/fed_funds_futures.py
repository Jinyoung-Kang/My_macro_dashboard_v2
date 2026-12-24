"""
app/tasks/fed_funds_futures.py
slow 그룹(세션마다 한 번) — 연방기금선물 13개월의 종가와 그 달 평균 실효금리(100 − 종가), 지금 목표 범위·EFFR(ADR 0061). 운영자 화면(매크로)만 읽습니다 —
모의 매매 패킷·AI 입력은 읽지 않습니다.

[때] slow는 매시 도므로 태스크가 스스로 가립니다. 마지막으로 끝난 세션 S마다 S 다음 **달력일** 뉴욕 5시에 묻고, 받지 못했을 때만 6시에 한 번 더 묻습니다
(재기동·수동 실행은 따로). S일 저녁에는 묻지 않습니다 — 그때 Yahoo가 주는 종가는 그 뒤에 바뀔 수 있는데(12-23 세션은 13개 달 가운데 9개 달 — QA-1154) 한 세션은
한 번만 저장해, 바뀌기 전의 값이 남습니다.
회차 번호가 아니라 **지금 시각**으로 가립니다 — 앞 태스크에 밀려 늦게 도는 회차도 같은 기준으로 봅니다. 주말·휴장일과 이미 받은 세션은 묻지 않습니다.
[저장] 스냅샷 ``catalog.SNAP_FED_FUNDS_FUTURES`` — 쓰는 모듈은 여기 하나(tests/test_table_ownership.py)
[실패 규칙] 때가 아니거나 이미 받은 회차는 Idle(정상으로 기록), S의 종가가 있는 종목이 MIN_FRESH개보다 적으면 EmptyResult(저장본 그대로).
FRED(목표 범위·EFFR)를 받지 못하면 그 칸만 null이고 선물은 저장합니다.
"""
from __future__ import annotations

from datetime import date, datetime, timedelta

from .. import catalog, store, uscalendar
from ..services import fed_funds_futures as futures_service, fred as fred_service, sector as sector_service

from .base import EmptyResult, Idle, _reason_suffix, previous_payload

PERIOD = "3mo"
# 13개 가운데 세션의 종가가 이만큼은 있어야 저장합니다 — 끝 봉이 하루 뒤로 간 응답을 거릅니다.
MIN_FRESH = 10
# 세션 다음 달력일의 뉴욕 시 — 6시는 5시에 받지 못했을 때만 묻게 됩니다(이미 받은 세션은 묻지 않음). 둘 다 자료 날짜 점검의 기한(뉴욕 07시) 안입니다.
MORNING_HOURS = (5, 6)


def _now() -> datetime:
    """지금 시각. 테스트가 시계를 바꿔 끼우는 자리입니다."""
    return datetime.now(uscalendar.NEW_YORK)


def due(now: datetime, session: date) -> bool:
    """``session``을 물을 때인가 — 다음 달력일 뉴욕 5시·6시."""
    local = now.astimezone(uscalendar.NEW_YORK)
    return local.date() == session + timedelta(days=1) and local.hour in MORNING_HOURS


def task_fed_funds_futures() -> str:
    """연방기금선물 13개월 → 스냅샷 ``market.fed_funds_futures``."""
    now = _now()
    session = uscalendar.last_finished_session(now)
    wanted = session.isoformat()
    stored = previous_payload(catalog.SNAP_FED_FUNDS_FUTURES).get("session")
    state = f"저장본 세션 {stored or '없음'} / 기다리는 세션 {wanted}"
    if stored and stored >= wanted:
        raise Idle(f"이미 받음 — {state}")
    if not due(now, session):
        raise Idle(f"받을 때가 아님 — {state}")

    symbols = tuple(symbol for _, symbol in futures_service.contracts(session))
    raw = sector_service.collect_daily_closes(symbols, period=PERIOD)
    months = futures_service.month_rows(raw.get("tickers") or {}, session)
    fresh = sum(row["price"] is not None for row in months)
    if fresh < MIN_FRESH:
        raise EmptyResult(f"{wanted} 종가가 있는 종목 {fresh}/{len(symbols)}개(기준 {MIN_FRESH}개) — 기존 저장본 유지 · {state}"
                          + _reason_suffix([raw.get("error")]))

    policy = futures_service.policy(*(fred_service.collect_series(series_id, period_years=1)
                                      for series_id in ("DFEDTARL", "DFEDTARU", "EFFR")))
    store.put_snapshot(catalog.SNAP_FED_FUNDS_FUTURES, {
        "contract": 1,
        "source": futures_service.SOURCE,
        "session": wanted,
        "policy": policy,
        "months": months,
    })
    missing = [name for name, value in (("목표 하단", policy["targetLow"]), ("목표 상단", policy["targetHigh"]), ("EFFR", policy["effr"]))
               if value is None]
    return f"{wanted} 세션 {fresh}/{len(symbols)}종목" + (f" · FRED에서 받지 못함: {', '.join(missing)}" if missing else "")
