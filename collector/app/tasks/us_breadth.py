"""
app/tasks/us_breadth.py
slow 그룹(세션마다 한 번) — S&P 500 시장 폭: 20·50·200일선 위에 있는 종목의 비율(ADR 0061). 운영자 화면(섹터)만 읽습니다 — 모의 매매 패킷·AI 입력은
읽지 않습니다. 받아서 세는 일과 저장 조건은 services/tv_breadth.

[언제 묻나] slow는 매시 돌지만 물을 때는 세션 S마다 셋뿐입니다: S일 뉴욕 18시·21시 회차와 다음 **달력일** 5시 회차(ASK_AT) — 저장본의 세션이 S보다 뒤질 때만.
  - S는 마지막으로 끝난 미국 세션(uscalendar.last_finished_session)이라 주말·휴장일에는 S의 세 회차가 이미 지나 묻지 않습니다. 금요일 세션을 토요일 5시까지
    받지 못하면 그 세션은 비웁니다(월요일까지 되풀이해 묻지 않음).
  - slow 회차는 앞 태스크들을 차례로 돌고 와서 늦을 수 있습니다. 회차마다 그 시각부터 다음 회차가 시작하기 전까지(ASK_SPAN)를 그 회차로 봅니다.
  - 같은 회차에는 한 번만 묻습니다 — 묻기 **전에** 그 회차의 끝을 일정 표(ASKED_KEY)에 적어, 재기동·수동 실행으로 한 회차 안에서 다시 돌아도, 거부당했어도
    더 묻지 않습니다. 그래서 세션마다 요청은 많아야 세 번입니다(연결 오류의 자동 재시도는 따로 — http.py).

[저장] 스냅샷 ``catalog.SNAP_US_BREADTH``(모양은 docs/specs/2026-12-22-ask-checks-contract.md §4-1) · 누적 timeseries ``catalog.TS_US_BREADTH``
(pct20·pct50·pct200·valid20·valid50·valid200 — 유효 종목이 모자란 창은 쓰지 않음). 쓰는 모듈은 여기 하나(tests/test_table_ownership.py).
[실패 규칙] 때가 아니거나 이미 받은 회차는 Idle(정상으로 기록), 물었는데 받지 못했거나 저장 조건에 어긋나면 EmptyResult(저장본 그대로). 어느 쪽이든 상세 글에
저장본의 세션과 기다리는 세션을 적습니다 — 자료가 멈춘 것이 상태 화면에서 읽히게.
"""
from __future__ import annotations

from datetime import date, datetime, time, timedelta, timezone

from .. import catalog, settings, store, uscalendar
from ..services import tv_breadth

from .base import EmptyResult, Idle, previous_payload

# (세션에서 며칠 뒤, 뉴욕 시)
ASK_AT = ((0, 18), (0, 21), (1, 5))
# 한 회차로 보는 길이 — 정시부터 다음 slow 회차(매시 SLOW_AT_MINUTE분)가 시작하기 전까지.
ASK_SPAN = timedelta(hours=1, minutes=settings.SLOW_AT_MINUTE)
# 이 시각 전에는 다시 묻지 않음(표 fetch_schedule).
ASKED_KEY = "us_breadth/next"


def task_us_breadth() -> str:
    """S&P 500 시장 폭(TradingView) → 스냅샷 ``market.breadth.spx``·누적 ``spx_breadth``."""
    now = _now()
    session = uscalendar.last_finished_session(now)
    stored = _stored_session()
    waiting = f"저장본 세션 {stored or '없음'} / 기다리는 세션 {session}"
    if stored is not None and stored >= session:
        raise Idle(f"이미 받음 — {waiting}")
    round_end = ask_round_end(now, session)
    if round_end is None:
        raise Idle(f"물을 때가 아님(세션 날 뉴욕 18시·21시, 다음 날 5시 회차) — {waiting}")
    asked_until = store.fetch_due_at(ASKED_KEY)
    if asked_until is not None and now < asked_until:
        raise Idle(f"이 회차에는 이미 물었음 — {waiting}")

    store.set_fetch_due_at(ASKED_KEY, round_end)
    try:
        payload = tv_breadth.fetch(session)
    except tv_breadth.BreadthError as exc:
        raise EmptyResult(f"{exc} — 기존 저장본 유지 · {waiting}") from exc

    # 누적을 먼저 씁니다 — 저장본의 세션이 '이미 받음'의 기준이라, 거꾸로면 누적만 실패한 세션이 빈 채로 남습니다(출처가 지난 세션을 다시 주지 않음).
    parts = []
    for window, row in payload["windows"].items():
        if row["pct"] is None:
            parts.append(f"{window}일선 유효 {row['valid']}개(모자라 비움)")
            continue
        store.put_timeseries(catalog.TS_US_BREADTH, f"pct{window}", [(session, row["pct"])])
        store.put_timeseries(catalog.TS_US_BREADTH, f"valid{window}", [(session, row["valid"])])
        parts.append(f"{window}일선 위 {row['pct']}%({row['above']}/{row['valid']})")
    store.put_snapshot(catalog.SNAP_US_BREADTH, payload)
    return f"세션 {session} · 종목 {payload['total']}개 · " + " · ".join(parts)


def ask_round_end(now: datetime, session: date) -> datetime | None:
    """``now``가 ``session``을 묻는 세 회차 가운데 하나의 안이면 그 회차의 끝, 아니면 None."""
    for days, hour in ASK_AT:
        start = datetime.combine(session + timedelta(days=days), time(hour), tzinfo=uscalendar.NEW_YORK)
        if start <= now < start + ASK_SPAN:
            return start + ASK_SPAN
    return None


def _stored_session() -> date | None:
    """저장본의 세션 — 저장본이 없거나 날짜로 읽을 수 없으면 None."""
    try:
        return date.fromisoformat(previous_payload(catalog.SNAP_US_BREADTH).get("session"))
    except (TypeError, ValueError):
        return None


def _now() -> datetime:
    """지금 시각(UTC) — 시험이 바꿔 끼우는 자리."""
    return datetime.now(timezone.utc)
