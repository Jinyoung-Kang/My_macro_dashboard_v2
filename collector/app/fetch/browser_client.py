"""
app/fetch/browser_client.py
계층 2 — 브라우저 컨테이너(collector/sidecar)에 페이지 하나를 열어 달라고 부탁합니다 (ADR 0026 결정 8).

  - 주소(``BROWSER_FETCH_URL``)와 공유 비밀(``BROWSER_FETCH_TOKEN``)이 둘 다 있어야 켜집니다. 운영 서버의 compose 덧붙임과 서버 .env에만
    있는 값이라, 로컬·QA에서는 계층 2가 없습니다(그때는 계층 1의 거부가 최종).
  - 보내는 것은 주소와 기다릴 시간뿐입니다. 요청 문맥 머리글은 넘기지 않습니다 — 브라우저가 사람이 주소를 연 것처럼 스스로 보냅니다.
  - 컨테이너에 닿지 못했거나(연결 실패·비밀 불일치·허용 호스트 아님·바쁨) 브라우저가 페이지를 받지 못한 것은 출처의 거부가 아니라
    :class:`TransportError`입니다. 출처의 답(상태 코드·본문·검사 상태)은 그대로 :class:`Reply`로 돌려주고 판정은 ladder가 합니다.
  - 출처의 응답 머리글은 :data:`PAGE_HEADERS`의 둘만 옮깁니다(거부의 단서와 출처가 바라는 대기 — ADR 0026 덧붙임 2026-12-27). 컨테이너가 그 칸을
    보내지 않거나(배포 중의 옛 이미지) 모양이 다르면 없는 것으로 봅니다.
  - 안쪽 망의 호출이라 환경변수 프록시를 따르지 않습니다(``trust_env = False``).
  - 컨테이너는 한 번에 한 건만 받습니다(바쁘면 429 — 계층 올림 실패라 ladder가 아래 계층의 거부로 기록). polite 태스크는 차례로 돌지만 정보 검색의
    Finviz 작업자(ADR 0041 단계 5)는 그 차례 밖의 스레드라, 이 과정 안의 호출을 :data:`_flight` 잠금으로 줄 세웁니다. 기다리는 시간은 태스크의 남은
    시간에서 :data:`MIN_TIME_LEFT`를 뺀 만큼(태스크 밖이면 :data:`BUSY_WAIT_SECONDS`)이고, 넘으면 지금 컨테이너가 바쁠 때와 같은 전송 실패입니다.
"""
from __future__ import annotations

import json
import os
import threading
from typing import Any
from urllib.parse import urlencode

import requests

from .. import http
from . import impersonate, pacing
from .reply import Reply, TransportError

ENV_URL = "BROWSER_FETCH_URL"
ENV_TOKEN = "BROWSER_FETCH_TOKEN"
TOKEN_HEADER = "X-Browser-Token"

# 컨테이너의 답에서 옮기는 출처의 응답 머리글(소문자 이름)과 값의 길이 상한 — sidecar/driver.py의 REPLY_HEADERS와 같습니다(시험이 대조). 차단 서비스의
# 챌린지 머리글을 더하지 않습니다: ladder.judge가 읽어, 지금 통과하는 페이지를 거부로 바꿀 수 있습니다.
PAGE_HEADERS = ("server", "retry-after")
PAGE_HEADER_CHARS = 200

# 입력 없는 검사가 지나가기를 기다리는 시간(초)과, 그 요청 전체를 기다리는 (연결, 읽기) 초.
WAIT_SECONDS = 25.0
TIMEOUT: tuple[float, float] = (5.0, 110.0)
# 이만큼은 남아 있어야 브라우저를 부릅니다(브라우저 기동 + 이동 + 검사 대기 + 저장).
MIN_TIME_LEFT = 150.0
# 컨테이너의 답(JSON 봉투)을 읽는 상한 — 본문 상한(impersonate.MAX_BODY_BYTES, 계층 1과 같은 값)의 이 배수 + 봉투의 나머지 칸 몫.
# JSON 문자열은 따옴표·줄바꿈·제어 문자를 이스케이프해 본문보다 길어질 수 있어 봉투는 넉넉히 읽고, 풀어 낸 본문을 본문 상한으로 다시 봅니다.
ENVELOPE_FACTOR = 2
ENVELOPE_EXTRA_BYTES = 64 * 1024
_READ_CHUNK = 64 * 1024

# 태스크 밖에서(남은 시간을 모름) 다른 브라우저 요청을 기다리는 상한(초) — 한 요청의 읽기 상한(TIMEOUT)보다 조금 길게.
BUSY_WAIT_SECONDS = 120.0

_lock = threading.Lock()
_flight = threading.Lock()          # 컨테이너 호출 한 번에 한 건(과정 안)
_session: requests.Session | None = None


def _base_url() -> str:
    return os.environ.get(ENV_URL, "").strip().rstrip("/")


def _token() -> str:
    return os.environ.get(ENV_TOKEN, "").strip()


def available() -> bool:
    """계층 2를 쓸 수 있는가 — 브라우저 컨테이너의 주소와 공유 비밀이 둘 다 설정됨."""
    return bool(_base_url()) and bool(_token())


def _http() -> requests.Session:
    global _session
    with _lock:
        if _session is None:
            _session = requests.Session()
            _session.trust_env = False
        return _session


def send(method: str, url: str, *, host: str, headers: Any = None, params: dict[str, Any] | None = None, data: Any = None) -> Reply:
    """
    ``url``을 브라우저로 열어 받습니다(한 번, 다시 보내지 않음).

    :raises TransportError: 켜져 있지 않음, GET이 아님, 시간 예산 부족, 컨테이너에 닿지 못함·거절·오류
    """
    if not available():
        raise TransportError("브라우저 컨테이너가 설정돼 있지 않음")
    if method.upper() != "GET" or data is not None:
        raise TransportError("브라우저 계층은 GET으로 여는 페이지만 받습니다")
    left = http.time_left()
    if left is not None and left < MIN_TIME_LEFT:
        raise TransportError(f"태스크 시간 예산이 {max(left, 0.0):.0f}초 남아 브라우저를 부르지 않음")
    wait = BUSY_WAIT_SECONDS if left is None else max(0.0, left - MIN_TIME_LEFT)
    if not _flight.acquire(timeout=wait):
        raise TransportError(f"브라우저 컨테이너가 다른 요청을 받는 중 — {wait:.0f}초 기다려도 비지 않음")
    try:
        left = http.time_left()
        if left is not None and left < MIN_TIME_LEFT:
            raise TransportError(f"태스크 시간 예산이 {max(left, 0.0):.0f}초 남아 브라우저를 부르지 않음")
        pacing.mark(host)               # 기다린 만큼 같은 호스트 간격이 줄지 않게 — 실제로 보내는 순간을 다시 적음
        return _send_one(url, params)
    finally:
        _flight.release()


def _send_one(url: str, params: dict[str, Any] | None) -> Reply:
    """컨테이너에 한 번 — :func:`send`가 :data:`_flight`를 쥔 채 부릅니다."""
    target = f"{url}{'&' if '?' in url else '?'}{urlencode(params)}" if params else url
    limit = impersonate.MAX_BODY_BYTES
    try:
        response = _http().post(
            f"{_base_url()}/fetch",
            json={"url": target, "waitSeconds": WAIT_SECONDS},
            headers={TOKEN_HEADER: _token()},
            timeout=TIMEOUT,
            stream=True,            # 답을 통째로 메모리에 올리지 않고 상한까지만 읽습니다(QA-389)
        )
    except requests.RequestException as exc:
        raise TransportError(f"브라우저 컨테이너에 닿지 못함 — {http.brief_error(exc)}") from exc
    try:
        if response.status_code != 200:
            raise TransportError(f"브라우저 컨테이너가 요청을 받지 않음(HTTP {response.status_code})")
        try:
            raw = _read_capped(response, limit * ENVELOPE_FACTOR + ENVELOPE_EXTRA_BYTES)
        except requests.RequestException as exc:
            raise TransportError(f"브라우저 컨테이너의 답을 받다가 끊김 — {http.brief_error(exc)}") from exc
    finally:
        response.close()
    if raw is None:
        raise TransportError(f"본문이 상한({impersonate._size(limit)})보다 큼 — 브라우저 컨테이너의 답을 읽지 않음(기대한 페이지가 아님)")
    try:
        body = json.loads(raw)
        page = str(body.get("body") or "").encode("utf-8")
        reply = Reply(
            status=int(body["status"]),
            headers={**_page_headers(body.get("headers")), "content-type": str(body.get("contentType") or "")},
            body=page,
            final_url=str(body.get("finalUrl") or target),
            challenge=body.get("challenge") if body.get("challenge") in ("human", "js") else None,
            pressed=body.get("pressed") is True,
        )
    except (ValueError, KeyError, TypeError, AttributeError) as exc:
        raise TransportError("브라우저 컨테이너의 답을 읽지 못함") from exc
    if len(page) > limit:
        raise TransportError(f"본문이 상한({impersonate._size(limit)})보다 큼 — 기대한 페이지가 아님")
    return reply


def _page_headers(sent: Any) -> dict[str, str]:
    """컨테이너가 보낸 출처의 응답 머리글 가운데 :data:`PAGE_HEADERS`만 — 칸이 없거나 글자가 아니면 뺍니다."""
    if not isinstance(sent, dict):
        return {}
    return {name: sent[name][:PAGE_HEADER_CHARS] for name in PAGE_HEADERS if isinstance(sent.get(name), str) and sent[name]}


def _read_capped(response, limit: int) -> bytes | None:
    """
    답의 본문을 ``limit`` 바이트까지만 읽습니다 → 본문, 넘으면 None(더 읽지 않음).

    ``Content-Length``가 상한을 넘으면 한 바이트도 읽지 않습니다. 길이를 알리지 않는 답은 조각을 세다가 넘는 순간 멈춥니다.
    """
    declared = response.headers.get("content-length")
    if declared is not None and str(declared).strip().isdigit() and int(declared) > limit:
        return None
    chunks: list[bytes] = []
    received = 0
    for chunk in response.iter_content(chunk_size=_READ_CHUNK):
        received += len(chunk)
        if received > limit:
            return None
        chunks.append(chunk)
    return b"".join(chunks)


def health() -> dict | None:
    """
    브라우저 컨테이너의 상태(공유 비밀 설정 여부·허용 호스트 수·체크박스 누르기 스위치) — 정보 수집의 '메커니즘' 화면용. 켜져 있지 않거나
    닿지 못하면 None. 출처로 나가는 요청이 아니라 안쪽 망 호출입니다.
    """
    if not available():
        return None
    try:
        response = _http().get(f"{_base_url()}/health", timeout=(3.0, 5.0))
        return response.json() if response.status_code == 200 else None
    except (requests.RequestException, ValueError):
        return None


def reset() -> None:
    """세션을 닫습니다(시험 사이의 격리용)."""
    global _session
    with _lock:
        if _session is not None:
            _session.close()
        _session = None
