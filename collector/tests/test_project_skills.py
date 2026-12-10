"""
tests/test_project_skills.py
프로젝트 스킬(.claude/skills — docs/specs/2026-11-29-project-skills.md)의 모양.

스킬 목록은 세션이 시작할 때 머리 칸(name·description)으로 실립니다. 머리 칸이 YAML로 읽히지 않거나 name이 폴더와 다르면 새 세션에서야
'스킬이 안 보임'으로 드러납니다. 계획 원칙 4·6: 머리 칸은 name·description만(allowed-tools·disable-model-invocation을 쓰지 않음),
SKILL.md는 짧게(60줄 안 — 넘으면 하위 문서로).
"""
from __future__ import annotations

from pathlib import Path

import pytest
import yaml

ROOT = Path(__file__).resolve().parents[2]
SKILLS = ROOT / ".claude" / "skills"
EXPECTED = {"vultr-deploy", "qa-measure", "deliver-main", "fetch-block-check"}


def _front_matter(path: Path) -> dict:
    text = path.read_text(encoding="utf-8")
    assert text.startswith("---\n"), f"{path}: 머리 칸(---)으로 시작하지 않음"
    head, _, _ = text[4:].partition("\n---\n")
    data = yaml.safe_load(head)
    assert isinstance(data, dict), f"{path}: 머리 칸이 YAML 사전이 아님"
    return data


def test_스킬_넷이_있다():
    assert {p.name for p in SKILLS.iterdir() if p.is_dir()} == EXPECTED


@pytest.mark.parametrize("name", sorted(EXPECTED))
def test_머리_칸은_name과_description뿐이고_name은_폴더_이름이다(name):
    data = _front_matter(SKILLS / name / "SKILL.md")
    assert set(data) == {"name", "description"}
    assert data["name"] == name
    assert isinstance(data["description"], str) and data["description"].strip()


@pytest.mark.parametrize("name", sorted(EXPECTED))
def test_SKILL_md는_60줄_안이다(name):
    assert len((SKILLS / name / "SKILL.md").read_text(encoding="utf-8").splitlines()) <= 60
