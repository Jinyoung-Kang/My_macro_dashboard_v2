"""
tests/test_smoke_target.py
QA-1044: `make smoke`가 보안 공지 씨앗(scripts/qa/security-seed.sql)을 넣지 않아, 새로 복원한 QA DB에서는 연기 시험 경로
`/security/900001`(씨앗의 가짜 공지 상세)이 404로 늘 '예상 밖 HTTP 400 이상'이 되어 끝 코드 1로 끝나던 결함.

씨앗은 자기 가짜 행(글 번호 900001~900005 — 표 행은 CASCADE, 추적기 CVE-2099-*)만 지우고 다시 넣는 한 트랜잭션이라 여러 번 넣어도 됩니다.
404를 경로별 예외로 허용하면 진짜 404까지 가려지므로, 씨앗을 넣는 쪽으로 고칩니다.
"""
from __future__ import annotations

from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]


def _recipe(target: str) -> str:
    lines = (ROOT / "Makefile").read_text(encoding="utf-8").splitlines()
    start = next(i for i, line in enumerate(lines) if line.startswith(f"{target}:"))
    body = []
    for line in lines[start + 1:]:
        if not line.startswith("\t"):
            break
        body.append(line)
    return "\n".join(body)


def test_QA1044_연기_시험_경로에_보안_공지_상세가_있다():
    routes = (ROOT / "scripts/qa/ui-audit-routes.txt").read_text(encoding="utf-8")
    assert any(line.split("#")[0].strip() == "/security/900001" for line in routes.splitlines())


@pytest.mark.xfail(strict=True, reason="QA-1044 — make smoke가 보안 공지 씨앗을 넣지 않음")
def test_QA1044_make_smoke는_두_씨앗을_넣은_뒤_연기_시험을_돌린다():
    recipe = _recipe("smoke")
    assert "scripts/qa/smoke-seed.sql" in recipe
    assert "scripts/qa/security-seed.sql" in recipe
    assert recipe.index("scripts/qa/security-seed.sql") < recipe.index("scripts/qa/ui-smoke.js")
