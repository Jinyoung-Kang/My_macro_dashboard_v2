"""
tests/test_sidecar_reply_headers.py
브라우저 드라이버가 돌려주는 응답 머리글 (collector/sidecar/driver.py ``_load`` — ADR 0026 덧붙임 2026-12-27).

  - 최상위 응답의 응답 서버 이름과 Retry-After만 싣습니다. 하위 요청(그림·스크립트)의 머리글은 섞이지 않습니다.
  - 최상위 이동이 여러 번이면(리다이렉트·검사 화면 뒤의 페이지) 마지막 답의 것입니다 — 상태 코드와 같은 답.

브라우저를 띄우지 않고 페이지·문맥의 대역으로 봅니다. 실제 Chrome에서의 확인은 이미지 안의 ``python -m sidecar.selfcheck``입니다.
"""
from __future__ import annotations

import time
import types

from sidecar import driver

URL = "https://blog.example.org/post"


class _Response:
    def __init__(self, page, status: int, headers: dict, *, top: bool = True) -> None:
        self.status, self.headers = status, headers
        self.request = types.SimpleNamespace(frame=page.main_frame if top else object(), is_navigation_request=lambda: top)


class _Page:
    """주소를 열면 정해 둔 답들을 차례로 알리는 페이지."""

    url = URL

    def __init__(self, answers) -> None:
        self.main_frame = object()
        self.frames: list = []
        self.mouse = types.SimpleNamespace(wheel=lambda dx, dy: None)
        self._answers, self._listeners = answers, []

    def on(self, event: str, listener) -> None:
        assert event == "response"
        self._listeners.append(listener)

    def goto(self, url: str, **kwargs) -> None:
        for status, headers, top in self._answers:
            for listener in self._listeners:
                listener(_Response(self, status, headers, top=top))

    def evaluate(self, script: str) -> bool:
        return False

    def wait_for_timeout(self, ms: int) -> None:
        pass

    def content(self) -> str:
        return "<html></html>"


def _load(*answers) -> dict:
    page = _Page(answers)
    context = types.SimpleNamespace(pages=[page], route=lambda pattern, handler: None)
    return driver.ChromeDriver()._load(context, URL, 1.0, frozenset({"blog.example.org"}), time.monotonic())


def test_최상위_응답의_두_머리글만_싣는다():
    got = _load((429, {"content-type": "text/html", "server": "nginx", "retry-after": "3600", "cf-mitigated": "challenge", "x-ac": "1"}, True),
                (200, {"content-type": "image/png", "server": "image-cdn", "retry-after": "9"}, False))

    assert got["status"] == 429 and got["contentType"] == "text/html"
    assert got["headers"] == {"server": "nginx", "retry-after": "3600"}, "하위 요청(그림)의 머리글은 섞이지 않습니다"


def test_최상위_이동이_여러_번이면_마지막_답의_머리글이다():
    got = _load((403, {"content-type": "text/html", "server": "challenge-edge", "retry-after": "60"}, True),
                (200, {"content-type": "text/html", "server": "origin"}, True))

    assert got["status"] == 200 and got["headers"] == {"server": "origin"}, "앞 답의 Retry-After가 남지 않습니다"


def test_머리글이_없으면_빈_사전이고_긴_값은_자른다():
    assert _load((200, {"content-type": "text/html"}, True))["headers"] == {}
    assert _load((200, {"server": "n" * 5000}, True))["headers"] == {"server": "n" * driver.REPLY_HEADER_CHARS}
