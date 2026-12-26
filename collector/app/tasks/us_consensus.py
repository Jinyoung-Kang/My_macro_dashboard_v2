"""
app/tasks/us_consensus.py
slow 그룹(하루 1회) — 미국 경제 지표 컨센서스(v2 2단계 명세 §4-12·K22·B9). **저장만** — 백엔드 미국 패킷이 설정 calendar.consensus를
켰을 때만 읽고(E1b), 화면은 읽지 않습니다.

미국 동부 오늘부터 18일 안의 평일(패킷 창 '기준일 다음 세션 ~ 기준일 + 10거래일'을 공휴일 두 개까지 덮음 — 기준일이 동부 오늘인
가장 나쁜 경우가 +18일)마다 Nasdaq에 한 번 묻습니다(하루 약 14회).
같은 동부 날짜에 이미 받은 날은 다시 묻지 않습니다 — 동부 날짜가 바뀐 뒤(KST 14시, 서머타임이면 13시) 첫 slow 회차에 하루 한 번입니다.
출처·날짜 어긋남(date=D → D−1)·값 모양은 services/us_consensus.

[받는 방법 — ADR 0026 덧붙임 2026-12-23, QA-1109] 차단 통과 계층 1(브라우저와 같은 연결)로 받습니다. 속도군은 그대로 slow이지만 **운영 서버에서만**
묻습니다(``POLITE_FETCH_ENABLED`` — 꺼진 곳은 할 일 없음으로 끝남, 외부 호출 0회). 요청 사이의 틈(4~15초, 열에 한 번쯤 20~45초)은 그 계층이 두어
창 전체를 받는 데 약 2~3분이 걸립니다. 호스트의 하루 예산에서 발표 직후 태스크의 몫(``RELEASE_DAILY_CAP``)은 늘 남깁니다.

[저장] 스냅샷 ``calendar.us_consensus`` (한 건)
  generatedAt · forDate(그 실행의 동부 날짜 — 하루 1회의 기준) · source · sourceNote · queryOffsetDays · horizon{from, to}
  importance null + importanceNote · tradingView{status, checkedAt, note}
  days   : {동부 날짜: {date, queryDate, status "ok", fetchedAt, rows: [services.us_consensus.us_row], count, withForecast}}
           — 날짜 순. 이번에 받지 못한 날은 직전 값을 isStale·staleReason·staleSince로 잇고(3일 기한), 직전 값도 없으면 빠집니다.
  failed : 이번 실행에서 받지 못한 날과 사유
  releaseRefetch : 발표 직후 다시 받기(tasks/us_release — ADR 0040 단계 2)의 그날 상태 — 이 태스크는 직전 값을 그대로 잇습니다. 그 태스크는
           오늘(동부) 줄을 발표 시각 + 2~4분에 다시 받아 바꾸고(fetchedAt·refetchedAfterRelease), 두 태스크는 같은 잠금 안에서 읽고 씁니다.
[실패 규칙]
  - 날짜 하나의 실패는 나머지를 멈추지 않습니다. 출처가 거부했거나(남은 날도 같은 답) 연달아 ``MAX_FAILED_IN_A_ROW``번 받지 못했거나 보낼 예산·시간이
    모자라면 그 실행을 멈추고, 남은 날은 다음 회차에 묻습니다. 호스트가 닫혀 있는 동안은 묻지 않습니다.
  - 받지 못한 날 바로 다음에는 남은 날 가운데 가장 먼 날을 묻습니다 — 이웃한 두 날짜만 계속 실패할 때 회차마다 그 둘에서 멈춰 뒤의 날을 한 번도
    못 묻게 되는 것을 막습니다. 출처가 통째로 답하지 않으면 둘 다 실패해 똑같이 두 번에서 멈춥니다.
  - 도중에 거부당하면 받은 날은 저장하고 실행 기록은 '거부됨'으로 끝냅니다 — 백엔드가 세는 거부 횟수(차단 알림의 '이력' 줄)에서 빠지지 않게.
  - 물을 날이 있었는데 하나도 받지 못하면 EmptyResult — 저장본을 덮지 않습니다.
  - 실업수당 청구(Initial Jobless Claims — 목요일 발표, 공휴일 주는 수요일)가 받은 날 둘 이상에 있는데 목요일이 하나도 없으면 Nasdaq의
    날짜 어긋남이 바뀐 것으로 보고 EmptyResult — 날짜가 밀린 값을 저장하지 않습니다(성탄·신년이 모두 목요일인 해의 연말 두 주는 잘못
    걸릴 수 있음 — 그때는 다음 주까지 직전 저장본 유지).
[출처 상태 — QA-1110] 물은 실행의 판정(ok·blocked·format·failed)을 표 fetch_source_state에 남깁니다 — 백엔드가 읽어 끊김을 알립니다(텔레그램 +
화면 안내, 형식 바뀜은 연속 2회·받지 못함은 연속 3회부터). ok는 물을 날을 모두 받은 실행만입니다. 남기지 않는 회차:
  - 이미 받아 묻지 않음 · 예산·시간이 모자라 보내지 않은 날이 남음 · 운영 서버가 아님
  - 다른 날은 오늘 제대로 읽었는데 몇 날만 모양이 다름 — 그 날짜에 잠깐 빈 답이 온 것이지 형식이 바뀐 것이 아닙니다(2026-10-27·11-21·11-25에 두 회차
    이상 이어졌다가 스스로 풀림). 그대로 이어지면 사흘 뒤 '오래 못 받음'이 받쳐 줍니다
  - 호스트가 닫혀 묻지 않았고 그 닫힘을 이미 적었음 — 되풀이해 적으면 '연속 N회'와 '끊김 시작'이 묻지도 않은 회차로 밀립니다. 발표 직후 태스크가 그 사이
    다시 거부당해 새로 닫힌 것이면 한 번 고쳐 적습니다(그대로 두면 '첫 거부'가 남아 알림이 미뤄짐)
발표 직후 태스크는 남기지 않습니다 — 발표가 있는 날에만 물어, 행을 따로 두면 발표 사이에 '오래 못 받음'이 잘못 울립니다.
"""
from __future__ import annotations

import logging
import time
from collections import deque
from datetime import date, datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from .. import catalog, http, store
from ..fetch import ladder, policy
from ..fetch import state as polite_state
from ..services import us_consensus as consensus_service
from . import polite

from .base import EmptyResult, Idle, _parse_time, _reason_suffix, carried_suffix, carry_over_missing, previous_payload

logger = logging.getLogger(__name__)

NEW_YORK = ZoneInfo("America/New_York")

# 동부 오늘부터 며칠 안의 평일을 묻는가(양끝 포함). 패킷 창(CalendarWindow: 기준일 다음 세션 ~ 기준일 + 10거래일)의 끝은 기준일에서
# 공휴일이 없으면 +14일, 하나면 최대 +17일(금 기준일·월 공휴일 — 2026-11-13 → 11-30), 둘이면 최대 +18일(목·금 기준일·성탄·신년 —
# 2026-12-17 → 2027-01-04, 12-18 → 01-05)입니다. 미국 07:30 KST 결정 전 마지막 수집의 동부 오늘이 그 기준일일 수 있어 18일을 묻습니다.
HORIZON_DAYS = 18

# 새 요청을 더 시작하지 않는 경과 시간(초). slow 상한 600초 안에서 마지막 요청(틈 최대 46초 + 대기 40초)과 저장의 여유를 남깁니다.
# 정상이면 13~15회의 틈을 합쳐 중앙값 약 140초이고, 200번에 한 번쯤 이 상한에 닿으면 남은 날을 다음 회차에 받습니다.
TIME_LIMIT_SECONDS = 240.0

# 연달아 이만큼 받지 못하면(시간 초과·5xx) 그 실행을 멈춥니다 — 답하지 않는 출처에 창 전체를 묻느라 slow 군을 몇 분씩 붙잡지 않게(QA-1109).
MAX_FAILED_IN_A_ROW = 2

TASK_NAME = "us_calendar_consensus"
# '오래 못 받음' — 하루 한 번 받으므로 polite 속도군과 같은 셈(간격의 세 배)으로 사흘.
STALE_AFTER_MINUTES = polite.STALE_FACTOR * 24 * 60

# 날짜 어긋남 확인에 쓰는 목요일 발표(모듈 설명 '실패 규칙').
ALIGNMENT_ANCHOR = "Initial Jobless Claims"

IMPORTANCE_NOTE = "Nasdaq은 중요도를 주지 않음"


def horizon_days(today: date) -> list[date]:
    """동부 ``today``부터 HORIZON_DAYS일 안의 평일(월~금, 공휴일 포함 — 공휴일은 행이 비어 옴)."""
    days = (today + timedelta(days=offset) for offset in range(HORIZON_DAYS + 1))
    return [day for day in days if day.weekday() < 5]


def task_us_calendar_consensus() -> str:
    """미국 지표 컨센서스(Nasdaq) → 스냅샷 ``calendar.us_consensus``. 발표 직후 태스크(us_release)와 같은 잠금 안에서 읽고 씁니다."""
    if not polite.enabled():
        raise Idle(f"차단 통과 수집은 운영 서버에서만 돕니다({polite.ENV_ENABLED} 꺼짐 — 이 PC의 IP로는 받지 않음, 외부 호출 0회)")
    with consensus_service.SNAPSHOT_LOCK:
        return _run()


def _run() -> str:
    now = _now()
    stamp = now.isoformat(timespec="seconds")
    today = now.astimezone(NEW_YORK).date()
    days = horizon_days(today)
    previous = previous_payload(catalog.SNAP_US_CONSENSUS)
    prev_days = previous.get("days") if isinstance(previous.get("days"), dict) else {}

    keep = {day.isoformat(): prev_days[day.isoformat()] for day in days if _fetched_today(prev_days.get(day.isoformat()), today)}
    todo = [day for day in days if day.isoformat() not in keep]
    if not todo:
        return f"오늘(미국 동부 {today.isoformat()}) 이미 받음 — 호출 0회 · {len(keep)}일"
    shut = polite_state.closed(consensus_service.HOST)
    if shut is not None:
        # 발표 직후 태스크가 닫은 호스트일 수 있어 아직 적히지 않은 닫힘이면 여기서 적습니다. 이미 적은 닫힘이면 그대로 둡니다(모듈 설명 '출처 상태').
        if not _noted(shut.message()):
            _note("blocked", polite.blocked_reason(TASK_NAME, shut, sent=False), now)
        raise EmptyResult(f"{shut.message()} — 묻지 않음(외부 호출 0회) · 기존 저장본 유지")

    fetched, failed, calls, trouble = _fetch(todo, stamp)
    misaligned = _misaligned(fetched)
    if misaligned:
        _note("format", misaligned, now)
    elif trouble is not None and (trouble[0] != "format" or not (keep or fetched)):
        _note(*trouble, now)
    elif not failed:
        _note("ok", None, now)
    if not fetched:
        raise EmptyResult(f"새로 받은 날 없음(0/{len(todo)}) — 기존 저장본 유지" + _reason_suffix(list(failed.values())))
    if misaligned:
        raise EmptyResult(misaligned + " — 기존 저장본 유지")

    merged = {**keep, **fetched}
    carried: list[str] = []
    for key, reason in failed.items():
        carried += carry_over_missing(merged, prev_days, [key], reason, has_data=lambda entry: entry.get("status") == "ok")
    ordered = {day.isoformat(): merged[day.isoformat()] for day in days if day.isoformat() in merged}

    store.put_snapshot(catalog.SNAP_US_CONSENSUS, {
        "generatedAt": stamp,
        "forDate": today.isoformat(),
        "source": consensus_service.SOURCE,
        "sourceNote": consensus_service.SOURCE_NOTE,
        "queryOffsetDays": consensus_service.QUERY_OFFSET_DAYS,
        "horizon": {"from": today.isoformat(), "to": (today + timedelta(days=HORIZON_DAYS)).isoformat()},
        "importance": None,
        "importanceNote": IMPORTANCE_NOTE,
        "tradingView": consensus_service.TRADINGVIEW_NOTE,
        "days": ordered,
        "failed": failed,
        # 발표 직후 다시 받기(us_release)의 그날 상태 — 이 태스크는 건드리지 않고 잇습니다(ADR 0040 단계 2).
        **({"releaseRefetch": previous["releaseRefetch"]} if isinstance(previous.get("releaseRefetch"), dict) else {}),
    })

    rows = sum(entry["count"] for entry in fetched.values())
    with_forecast = sum(entry["withForecast"] for entry in fetched.values())
    detail = (f"미국 컨센서스 {len(fetched)}/{len(todo)}일 받음(호출 {calls}회) · 미국 행 {rows}개 · 컨센서스 있는 행 {with_forecast}개 · "
              f"창 {today.isoformat()}~{(today + timedelta(days=HORIZON_DAYS)).isoformat()}(동부)")
    if keep:
        detail += f" · 오늘 이미 받은 {len(keep)}일은 그대로"
    detail += carried_suffix(carried)
    if failed:
        detail += f" · 실패 {len(failed)}일" + _reason_suffix(list(failed.values()))
    if any(http.REJECTED_MARK in reason for reason in failed.values()):
        raise EmptyResult(detail)       # 받은 날은 위에서 저장함 — 실행 기록만 '거부됨'으로(모듈 설명 '실패 규칙')
    return detail


def rewrite_snapshot(change) -> None:
    """
    발표 직후 태스크(tasks/us_release — ADR 0040 단계 2)가 오늘 줄·상태 칸을 고칠 때 씁니다. 이 모듈이 이 저장본의 유일한 쓰는 곳이라(표 소유권
    시험 B9) 쓰기는 여기서, 하루 1회 실행과 같은 잠금 안에서 합니다.

    :param change: 잠금 안에서 다시 읽은 최신 저장본(없으면 빈 dict)을 받아 (새 저장본 | None, 오늘 줄을 바꿨나)를 돌려주는 함수. 줄을 바꿨으면
        저장 시각도 새로(put_snapshot), 상태 칸만 바뀌었으면 내용만(update_snapshot_payload — 저장 시각 그대로), None이면 쓰지 않음
    """
    with consensus_service.SNAPSHOT_LOCK:
        payload, rows_changed = change(previous_payload(catalog.SNAP_US_CONSENSUS))
        if payload is None:
            return
        if rows_changed:
            store.put_snapshot(catalog.SNAP_US_CONSENSUS, payload)
        else:
            store.update_snapshot_payload(catalog.SNAP_US_CONSENSUS, payload)


def _fetched_today(entry, today: date) -> bool:
    """오늘(동부) 제대로 받은 날 — 이어받은 값(isStale)은 아님."""
    if not isinstance(entry, dict) or entry.get("status") != "ok" or entry.get("isStale"):
        return False
    fetched_at = _parse_time(entry.get("fetchedAt"))
    return fetched_at is not None and fetched_at.astimezone(NEW_YORK).date() == today


def _noted(message: str) -> bool:
    """그 닫힘을 이미 적었는가 — 사유(풀리는 시각이 들어 있음)가 같은 blocked 행이 있음. 적을 때 바꾸거나 붙인 표지는 같은 것으로 봅니다."""
    try:
        row = store.source_state(TASK_NAME)
    except Exception as exc:  # noqa: BLE001
        logger.warning("출처 상태를 읽지 못함(%s): %s", TASK_NAME, exc)
        return False
    told = (row["reason"] or "").removesuffix(f" · {polite_state.NOT_SENT}") if row is not None and row["status"] == "blocked" else None
    return told in (message, polite_state.repeated(message))


def _note(status: str, reason: str | None, now: datetime) -> None:
    """출처 상태를 남깁니다(모듈 설명 '출처 상태'). 쓰지 못해도 태스크는 그대로 끝납니다 — 알림이 한 번 늦을 뿐."""
    try:
        store.note_source_state(TASK_NAME, status, reason, stale_after_minutes=STALE_AFTER_MINUTES, when=now)
    except Exception as exc:  # noqa: BLE001
        logger.warning("출처 상태를 남기지 못함(%s): %s", TASK_NAME, exc)


def _fetch(todo: list[date], stamp: str) -> tuple[dict[str, dict], dict[str, str], int, tuple[str, str] | None]:
    """
    날짜를 오래된 것부터 하나씩(받지 못한 날 바로 다음에는 가장 먼 날 — 모듈 설명 '실패 규칙', 요청 사이의 틈은 계층이 둠) → (날짜 → 저장 항목,
    날짜 → 실패 사유, 보낸 요청 수, 출처의 문제).

    출처의 문제는 (판정, 사유) — 거부(blocked)가 먼저, 그다음 받지 못함(failed), 모양이 다름(format). 보내지 않았을 뿐이면 None입니다.
    실패 사유에 '거부됨' 표지가 있는 것은 이번에 보낸 요청을 출처가 거부한 때뿐입니다.
    """
    started = _clock()
    fetched: dict[str, dict] = {}
    failed: dict[str, str] = {}
    calls = 0
    trouble: tuple[str, str] | None = None
    in_a_row = 0
    budget = policy.policy_for(consensus_service.HOST).daily_budget
    pending = deque(todo)

    def leave(reason: str) -> None:
        for rest in pending:
            failed[rest.isoformat()] = reason

    while pending:
        if _clock() - started > TIME_LIMIT_SECONDS:
            leave(f"시간 상한({TIME_LIMIT_SECONDS:.0f}초) — 다음 실행")
            break
        if polite_state.budget_left(consensus_service.HOST, budget) <= consensus_service.RELEASE_DAILY_CAP:
            leave(f"오늘 요청 예산에서 발표 직후 몫({consensus_service.RELEASE_DAILY_CAP}건)만 남음 — 다음 실행")
            break
        day = pending.pop() if in_a_row else pending.popleft()
        try:
            rows = consensus_service.fetch_day(day)
        except (consensus_service.ConsensusFetchError, consensus_service.ConsensusShapeError) as exc:
            reason, cause = str(exc), exc.__cause__
            logger.warning("미국 컨센서스 실패 (%s): %s", day.isoformat(), reason)
            if isinstance(cause, ladder.FetchSkipped):
                failed[day.isoformat()] = reason        # 보내지 않음(시간·예산) — 남은 날도 다음 실행
                leave(reason)
                break
            if isinstance(cause, ladder.FetchRejected):
                trouble = ("blocked", polite.blocked_reason(TASK_NAME, cause.closed, sent=cause.sent))
                calls += 1 if cause.sent else 0
                reason = reason if cause.sent else f"{cause.closed.message()} — 묻지 않음"
                failed[day.isoformat()] = reason
                leave(reason)                           # 호스트가 닫혀 남은 날도 같은 답 — 묻지 않고 같은 사유로 둡니다
                break
            calls += 1
            failed[day.isoformat()] = reason
            if isinstance(exc, consensus_service.ConsensusShapeError):
                trouble = trouble or ("format", reason)
                in_a_row = 0
                continue
            if trouble is None or trouble[0] == "format":
                trouble = ("failed", reason)
            in_a_row += 1
            if in_a_row >= MAX_FAILED_IN_A_ROW:
                leave(f"연달아 {MAX_FAILED_IN_A_ROW}번 받지 못해 묻지 않음 — 다음 실행")
                break
            continue
        calls += 1
        in_a_row = 0
        fetched[day.isoformat()] = {
            "date": day.isoformat(),
            "queryDate": consensus_service.query_date(day).isoformat(),
            "status": "ok",
            "fetchedAt": stamp,
            "rows": rows,
            "count": len(rows),
            "withForecast": sum(1 for row in rows if row["forecastText"] is not None),
        }
    return dict(sorted(fetched.items())), dict(sorted(failed.items())), calls, trouble


def _misaligned(fetched: dict[str, dict]) -> str | None:
    """받은 날의 실업수당 청구가 목요일에 하나도 없으면 날짜 어긋남이 바뀐 것(모듈 설명). 아니면 None."""
    anchored = [date.fromisoformat(key) for key, entry in fetched.items()
                if any(row.get("name") == ALIGNMENT_ANCHOR for row in entry["rows"])]
    if len(anchored) < 2 or any(day.weekday() == 3 for day in anchored):
        return None
    labels = ", ".join(f"{day.isoformat()}({'월화수목금토일'[day.weekday()]})" for day in anchored)
    return (f"Nasdaq 날짜 어긋남이 바뀐 것 같음 — 실업수당 청구(목요일 발표)가 {labels}에 옴"
            f"(date=D → 동부 D−{consensus_service.QUERY_OFFSET_DAYS} 가정, services/us_consensus 확인)")


# ==============================================================================
# 작은 도구 — 테스트가 바꿔 끼우는 자리
# ==============================================================================
def _now() -> datetime:
    """지금 시각(UTC). 하루 1회·창은 미국 동부 날짜입니다(서버 TZ와 무관)."""
    return datetime.now(timezone.utc)


def _clock() -> float:
    return time.monotonic()
