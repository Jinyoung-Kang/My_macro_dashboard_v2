"""
tests/test_sidecar_selfcheck_cap.py
이미지 안 확인(collector/sidecar/selfcheck.py)의 9번이 강제 상한을 어느 요청에 얼마로 주는가 (QA-1046).

9번은 운영 경로(``ChromeDriver.fetch``)를 두 번 부릅니다 — 메인 스레드를 붙잡는 페이지(짧은 상한 ``CAP_SECONDS``에 끝나야 함)와, 바로 이어
여는 평소 페이지(같은 프로필로 떠야 함). 짧은 상한은 **붙잡는 페이지에만** 뜻이 있습니다. 평소 페이지는 운영 경로가 설계상 0.9~3.3초를
머물고(``_load``의 '읽기 전에 잠깐 머뭅니다' — 무작위) 거기에 Chrome 띄우기·이동·닫기가 더해지므로, 4초 상한을 그대로 두면 머묾이 길게
뽑힌 실행에서 상한에 걸려 '끝냄' 오류가 됩니다(2026-12-06 CI run 47564930544의 첫 시도 — 재실행은 통과).

실제 Chrome으로 재지 않습니다(드라이버 패키지는 이 시험 환경에 없음). 운영 경로의 자리에 '불릴 때의 강제 상한'을 적는 가짜를 끼웁니다.
"""
from __future__ import annotations

import time
import types

import pytest

from sidecar import driver, selfcheck
from sidecar.app import DriverError

CAP = 0.2


class _FakeLab:
    port_a, port_b = 1, 2

    def __init__(self) -> None:
        self.hits_a: list[str] = []

    def url(self, path: str) -> str:
        return f"http://{selfcheck.ALLOWED_ADDRESS}:{self.port_a}{path}"


@pytest.fixture()
def caps(monkeypatch):
    """9번을 가짜 운영 경로로 한 번 돌립니다 → 요청 경로별로 '그 요청이 불릴 때의 강제 상한', 그리고 보고."""
    lab = _FakeLab()
    seen: dict[str, float] = {}

    class _FakeChrome:
        def fetch(self, url: str, *, wait_seconds: float, allowed: frozenset[str]) -> dict:
            path = "/" + url.split("/", 3)[3]
            seen[path] = driver.HARD_SECONDS
            lab.hits_a.append(path)
            if path == "/spin":
                time.sleep(driver.HARD_SECONDS)
                raise DriverError(f"요청 상한({driver.HARD_SECONDS:g}초)을 넘겨 브라우저를 끝냄: {selfcheck.ALLOWED_ADDRESS}")
            return {"status": 200, "body": selfcheck.MARK}

    monkeypatch.setattr(selfcheck, "CAP_SECONDS", CAP)
    monkeypatch.setattr(selfcheck, "_chrome_processes", lambda: [])     # 호스트의 프로세스 표를 읽지 않게
    monkeypatch.setattr(driver, "ChromeDriver", _FakeChrome)
    before = (driver.PROFILE_DIR, driver.HARD_SECONDS)
    report = selfcheck._Report()
    selfcheck._check_request_cap(lab, report, {})
    return types.SimpleNamespace(seen=seen, report=report, before=before)


def test_QA1046_짧은_상한은_붙잡는_페이지에만_준다(caps, capsys):
    capsys.readouterr()
    assert caps.report.failed == 0
    assert caps.seen["/spin"] == CAP


@pytest.mark.xfail(strict=True, reason="QA-1046: 이어 여는 평소 페이지도 4초 상한으로 불려, 머묾(0.9~3.3초)이 길게 뽑히면 상한에 걸린다")
def test_QA1046_이어_여는_평소_페이지는_운영_상한으로_연다(caps):
    # 평소 요청의 머묾은 최대 3.3초 — 짧은 상한(4초)과의 틈이 0.7초라 띄우기·이동·닫기가 그보다 길면 걸립니다.
    assert caps.seen["/"] == driver.REQUEST_SECONDS + 10.0


def test_QA1046_끝나면_바꿔_끼운_값이_돌아온다(caps):
    assert (driver.PROFILE_DIR, driver.HARD_SECONDS) == caps.before
    assert driver.HARD_SECONDS == driver.REQUEST_SECONDS + 10.0
