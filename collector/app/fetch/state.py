"""
app/fetch/state.py
닫힘·물러남·포기·하루 예산·고정 프로필·다음 실행 시각의 규칙 (명세 §3·§4). 값은 표 fetch_hosts·fetch_schedule에 있어 재기동해도
이어집니다(읽고 쓰기는 app/store.py).
"""
from __future__ import annotations

import random
import re
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import get_args

import curl_cffi
from curl_cffi.requests.impersonate import BrowserTypeLiteral

from .. import kst, store
from . import policy

# 시험이 난수·시계를 바꿔 끼우는 자리입니다.
_rng = random.Random()


def _utcnow() -> datetime:
    return datetime.now(timezone.utc)


# 고정 프로필의 후보 수 — 지금 설치된 curl_cffi가 아는 데스크톱 Chrome 가운데 최신 몇 개(실제 사용자의 판 분포처럼).
PROFILE_CANDIDATES = 3
_DESKTOP_CHROME = re.compile(r"^chrome(\d+)$")
FALLBACK_PROFILE = "chrome"

# 거부가 이어진 정도를 사유에 적는 글. 백엔드의 끊김 알림이 이 글을 읽습니다(SourceIncidents — 시험이 이 파일과 대조).
FIRST_REJECTION = "첫 거부"          # 텔레그램을 미룸
REPEATED_REJECTION = "이어진 거부"   # 미루지 않음 — 앞 실행도 거부로 끝난 태스크(:func:`repeated`)
# 앞에 자기 거부가 없는데 닫힌 호스트를 만남(대개 같은 호스트를 쓰는 다른 태스크가 닫음) — 다음에 거부당하면 그것이 첫 거부(tasks/polite.blocked_reason)
NOT_SENT = "이미 닫혀 있어 보내지 않음"
GAVE_UP = f"연속 {policy.GIVE_UP_LEVEL}회 거부로 포기"


@dataclass(frozen=True)
class Closed:
    """그 호스트가 닫혀 있음 — 기한(``until``)이 있거나 포기(``given_up``, 운영자가 풀 때까지)."""

    host: str
    reason: str
    until: datetime | None
    given_up: bool

    def message(self) -> str:
        """실행 기록·화면에 뜨는 한 줄. 주소는 싣지 않고 호스트만 적습니다."""
        if self.given_up:
            return f"{self.host} {self.reason} · {GAVE_UP}(운영자가 풀 때까지 다시 시도하지 않음)"
        return f"{self.host} {self.reason} · {kst.stamp(self.until)}까지 이 출처 호출을 멈춤"


def closed(host: str) -> Closed | None:
    """``host``가 닫혀 있으면 그 사정, 열려 있으면 None(기한이 지난 닫힘은 열린 것)."""
    row = store.fetch_host(host)
    if row is None:
        return None
    reason = row["blocked_reason"] or "거부"
    if row["given_up"]:
        return Closed(host, reason, None, True)
    until = row["blocked_until"]
    if until is not None and until > _utcnow():
        return Closed(host, reason, until, False)
    return None


def _at_least(minutes: float, retry_after: float | None) -> float:
    """뽑은 물러남(분)과 출처가 바란 대기(초) 가운데 긴 쪽 — 바란 대기는 ``policy.RETRY_AFTER_MAX_MINUTES``까지만, 줄이지는 않습니다."""
    if retry_after is None or retry_after <= 0:
        return minutes
    return max(minutes, min(retry_after / 60.0, policy.RETRY_AFTER_MAX_MINUTES))


def note_success(host: str, tier: str) -> None:
    """통과 — 연속 거부를 0으로 되돌리고 통과한 계층을 기억합니다(다음에는 그 계층부터)."""
    store.save_fetch_host(host, last_good_tier=tier, fail_level=0, blocked_until=None, blocked_reason=None)


def repeated(reason: str) -> str:
    """
    첫 거부 표지를 '이어진 거부'로 바꾼 사유 — 앞 실행도 거부로 끝난 태스크가 이번에 또 거부당했을 때 부르는 쪽(tasks/polite.blocked_reason)이 씁니다.

    호스트의 연속 거부는 그 호스트가 한 번이라도 통과하면 0으로 돌아갑니다. 피드·로그인은 통과하고 글 페이지·자료만 막히는 출처는 실행마다
    '첫 거부'가 되어, 호스트의 셈만 보면 알림이 영영 가지 않습니다.
    """
    return reason.replace(FIRST_REJECTION, REPEATED_REJECTION, 1)


def unmarked(reason: str) -> str:
    """첫 거부 표지를 뗀 사유 — 다음 실행이 이 거부를 이어서 세지 못하는 자리(search_finviz)가 바로 알리려고 씁니다."""
    return reason.replace(f" · {FIRST_REJECTION}", "", 1)


def note_rejected(host: str, why: str, *, retry_after: float | None = None) -> Closed:
    """
    모든 계층에서 거부 — 연속 거부를 하나 올리고 그만큼 물러납니다. ``policy.GIVE_UP_LEVEL``에 닿으면 포기로 닫습니다.

    기억한 계층(last_good_tier)도 잊습니다(ADR 0026 덧붙임 2026-12-10) — 물러남이 끝난 다음 시도는 아래 계층부터 보통 순서로 다시 갑니다.
    위 계층으로 한 번 올라간 출처가 그 계층에서 막혔을 때, 그 뒤로 아래 계층을 영영 써 보지 않는 것을 막습니다. 거부 직후에 다른 계층으로
    곧바로 다시 보내지는 않습니다(닫힌 동안은 어느 계층으로도 나가지 않음).

    남기는 사유에는 몇 번째 거부인지를 붙입니다("… · 첫 거부", "… · 연속 2회 거부"). 백엔드의 끊김 알림(SourceIncidents.FIRST_REJECTION_MARK — 시험이
    이 파일과 대조)이 이 글로 첫 거부를 가려 텔레그램을 보내지 않습니다(ADR 0035 덧붙임 2026-12-27). 저장하는 글에 붙여야, 같은 호스트가 닫혀
    있어 보내지 않은 다른 태스크도 같은 글을 남깁니다. 실행마다의 연속 수(fetch_source_state.streak)만으로 세지 않습니다 — 그쪽은 닫혀서 보내지
    않은 실행도 하나로 셉니다. 한 실행 안에서 앞 요청이 통과해 이 셈이 0으로 돌아간 경우는 태스크 쪽이 채웁니다(:func:`repeated`).

    :param why: 거부 근거 한 줄("HTTP 403", "Cloudflare 챌린지") — 주소·응답 본문은 싣지 않습니다
    :param retry_after: 출처가 ``Retry-After``로 알려 준 대기(초). 뽑은 물러남보다 길면 그만큼 기다립니다(``policy.RETRY_AFTER_MAX_MINUTES``까지).
        물러남을 줄이지는 않습니다
    """
    row = store.fetch_host(host)
    level = int(row["fail_level"] if row else 0) + 1
    if level >= policy.GIVE_UP_LEVEL:
        store.save_fetch_host(host, fail_level=level, given_up=True, blocked_until=None, blocked_reason=why, last_good_tier=None)
        return Closed(host, why, None, True)
    low, high = policy.BACKOFF_MINUTES[min(level, len(policy.BACKOFF_MINUTES)) - 1]
    until = _utcnow() + timedelta(minutes=_at_least(_rng.uniform(low, high), retry_after))
    reason = f"{why} · {FIRST_REJECTION if level == 1 else f'연속 {level}회 거부'}"
    store.save_fetch_host(host, fail_level=level, blocked_until=until, blocked_reason=reason, last_good_tier=None)
    return Closed(host, reason, until, False)


def note_human_check(host: str, why: str, *, retry_after: float | None = None) -> Closed:
    """
    사람 확인을 만남 — 풀지 않고 길게 닫습니다. 연속 거부는 올리지 않습니다(포기로 가는 셈이 아님).

    사람이 고쳐야 풀리는 다른 닫힘도 이 규칙을 씁니다 — KRX가 로그인을 거절했을 때(tasks/info._krx_login, QA-390).
    사유에 거부 횟수를 붙이지 않습니다 — 첫 번째에도 바로 알려야 하는 닫힘입니다. ``retry_after``는 :func:`note_rejected`와 같습니다.
    """
    low, high = policy.HUMAN_CHECK_MINUTES
    until = _utcnow() + timedelta(minutes=_at_least(_rng.uniform(low, high), retry_after))
    store.save_fetch_host(host, blocked_until=until, blocked_reason=why)
    return Closed(host, why, until, False)


def take_budget(host: str, limit: int) -> bool:
    """오늘(KST) 그 호스트의 요청 예산에서 한 건을 씁니다. 다 썼으면 False."""
    return store.take_fetch_budget(host, _utcnow().astimezone(kst.KST).date(), limit)


def budget_left(host: str, limit: int) -> int:
    """오늘(KST) 그 호스트에 남은 요청 예산(건) — 읽기만 합니다."""
    row = store.fetch_host(host)
    today = _utcnow().astimezone(kst.KST).date()
    used = int(row["budget_used"] or 0) if row and row["budget_day"] == today else 0
    return max(0, limit - used)


def last_good_tier(host: str) -> str | None:
    row = store.fetch_host(host)
    return row["last_good_tier"] if row else None


def profile_candidates() -> list[str]:
    """지금 설치된 curl_cffi가 아는 데스크톱 Chrome 프로필 가운데 최신 ``PROFILE_CANDIDATES``개(없으면 별칭 하나)."""
    found = []
    for name in get_args(BrowserTypeLiteral):
        match = _DESKTOP_CHROME.match(name)
        if match:
            found.append((int(match.group(1)), name))
    newest = [name for _, name in sorted(found, reverse=True)[:PROFILE_CANDIDATES]]
    return newest or [FALLBACK_PROFILE]


def profile_for(host: str) -> str:
    """
    그 호스트에 고정한 브라우저 프로필. 처음이면 후보 가운데 하나를 뽑아 적어 두고, 그 뒤에는 늘 같은 것을 씁니다 — 요청마다
    정체를 바꾸지 않습니다(ADR 0026 결정 3). curl_cffi 판이 바뀌었으면(그 이름의 지문이 달라졌을 수 있음) 다시 뽑습니다.
    """
    row = store.fetch_host(host)
    lib = curl_cffi.__version__
    if row and row["profile"] and row["profile_lib"] == lib:
        return row["profile"]
    chosen = _rng.choice(profile_candidates())
    store.save_fetch_host(host, profile=chosen, profile_lib=lib)
    return chosen


# ------------------------------------------------------------------ 일정
def due_at(task: str) -> datetime | None:
    """그 태스크의 다음 실행 시각(정한 적이 없으면 None)."""
    return store.fetch_due_at(task)


def set_due_at(task: str, when: datetime) -> None:
    store.set_fetch_due_at(task, when)


def minutes_from_now(low: float, high: float) -> datetime:
    """지금부터 [``low``, ``high``]분 사이의 무작위 시각."""
    return _utcnow() + timedelta(minutes=_rng.uniform(low, high))
