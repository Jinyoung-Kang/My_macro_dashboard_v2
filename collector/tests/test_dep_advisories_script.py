"""
tests/test_dep_advisories_script.py
QA-1043: 백엔드 Maven 런타임 의존성의 공시 조회(scripts/qa/dep-advisories.sh)가 결과와 상관없이 늘 0으로 끝나던 결함.

판정 변수(found)를 파이프 안의 while(하위 셸)에서만 바꿔 공시가 있어도 끝 코드에 닿지 않았고, Advisory API 호출이 실패해도
결과가 비어 '✓'(공시 없음)로 찍혔습니다. 주간 의존성 점검(ADR 0053 단계 2 — .github/workflows/deps-audit.yml)이 이 끝 코드로
빨강·초록을 정하므로, 공시가 있으면 1, 조회하지 못했으면 2(깨끗하다고 보지 않음), 모두 깨끗할 때만 0이어야 합니다.

가짜 mvn(dependency:list의 출력 파일을 씀)과 가짜 gh(Advisory API — FAKE_VULN에 든 group:artifact@version이면 공시 한 줄,
FAKE_GH_FAIL에 든 것이면 실패)로 돌립니다. 네트워크·JDK 없이 돕니다.
"""
from __future__ import annotations

import os
import shutil
import subprocess
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parents[2]

_MVN = r"""#!/usr/bin/env bash
out=""
for a in "$@"; do case "$a" in -DoutputFile=*) out="${a#-DoutputFile=}" ;; esac; done
[ -z "${FAKE_MVN_FAIL:-}" ] || exit 1
cat > "$out" <<'EOF'

The following files have been resolved:
   org.example:alpha:jar:1.0.0:compile -- module alpha
   org.example:beta:jar:2.1.0:runtime -- module beta
   org.example:gamma:jar:3.2.1:compile
EOF
"""
_GH = r"""#!/usr/bin/env bash
aff=""
for a in "$@"; do case "$a" in affects=*) aff="${a#affects=}" ;; esac; done
echo "$aff" >> "$FAKE_LOG"
case " ${FAKE_GH_FAIL:-} " in *" $aff "*) echo "gh: HTTP 502 (fake)" >&2; exit 1 ;; esac
case " ${FAKE_VULN:-} " in *" $aff "*) echo "high GHSA-xxxx-yyyy-zzzz CVE-2099-0001 fake advisory" ;; esac
exit 0
"""


@pytest.fixture()
def repo(tmp_path):
    (tmp_path / "scripts/qa").mkdir(parents=True)
    (tmp_path / "backend").mkdir()
    shutil.copy(ROOT / "scripts/qa/dep-advisories.sh", tmp_path / "scripts/qa/dep-advisories.sh")
    bin_dir = tmp_path / "bin"
    bin_dir.mkdir()
    for name, text in {"mvn": _MVN, "gh": _GH}.items():
        path = bin_dir / name
        path.write_text(text, encoding="utf-8")
        path.chmod(0o755)
    return tmp_path


def _run(repo: Path, **extra: str) -> subprocess.CompletedProcess:
    env = {"PATH": f"{repo / 'bin'}{os.pathsep}{os.environ['PATH']}", "HOME": str(repo), "LANG": "C.UTF-8",
           "JAVA_HOME": str(repo), "TMPDIR": str(repo), "FAKE_LOG": str(repo / "gh.log"), **extra}
    return subprocess.run(["bash", str(repo / "scripts/qa/dep-advisories.sh")], cwd=repo, env=env,
                          capture_output=True, text=True, timeout=60)


def test_QA1043_공시가_없으면_모두_통과로_찍고_0으로_끝난다(repo):
    result = _run(repo)
    assert result.returncode == 0, result.stdout + result.stderr
    assert result.stdout.count("✓ ") == 3
    assert (repo / "gh.log").read_text(encoding="utf-8").split() == [
        "org.example:alpha@1.0.0", "org.example:beta@2.1.0", "org.example:gamma@3.2.1"]


def test_QA1043_공시가_있는_의존성이_있으면_1로_끝난다(repo):
    result = _run(repo, FAKE_VULN="org.example:beta@2.1.0")
    assert "✗ org.example:beta:2.1.0" in result.stdout and "GHSA-xxxx-yyyy-zzzz" in result.stdout
    assert result.returncode == 1


def test_QA1043_Advisory_API를_부르지_못하면_통과로_찍지_않고_2로_끝난다(repo):
    result = _run(repo, FAKE_GH_FAIL="org.example:gamma@3.2.1")
    assert "✓ org.example:gamma:3.2.1" not in result.stdout
    assert "조회 실패" in result.stdout
    assert result.returncode == 2


def test_QA1043_의존성_목록을_만들지_못하면_2로_끝난다(repo):
    result = _run(repo, FAKE_MVN_FAIL="1")
    assert result.returncode == 2


# ADR 0053 단계 2: 확인하고 보류한 공시(scripts/qa/dep-audit-ack.txt)는 '~'로 찍고 끝 코드에 넣지 않습니다 — 매주 빨강이면 알림을 보지 않게 됨.
def _ack(repo: Path, text: str) -> str:
    path = repo / "ack.txt"
    path.write_text(text, encoding="utf-8")
    return str(path)


def test_ADR0053_보류한_공시만_있으면_물결로_찍고_0으로_끝난다(repo):
    ack = _ack(repo, "# 주석\n\nmaven GHSA-xxxx-yyyy-zzzz QA-9999 2026-11-28 시험\n")
    result = _run(repo, FAKE_VULN="org.example:beta@2.1.0", DEP_AUDIT_ACK=ack)
    assert result.returncode == 0, result.stdout
    assert "~ org.example:beta:2.1.0" in result.stdout and "(확인하고 보류: QA-9999)" in result.stdout
    assert "공시 0개 · 확인하고 보류 1개 · 조회 실패 0개" in result.stdout


def test_ADR0053_보류_목록의_pip_줄과_다른_공시는_Maven을_통과시키지_않는다(repo):
    ack = _ack(repo, "pip GHSA-xxxx-yyyy-zzzz QA-9999 2026-11-28 다른 생태계\nmaven GHSA-other-0000-0000 QA-9998 2026-11-28 다른 공시\n")
    result = _run(repo, FAKE_VULN="org.example:beta@2.1.0", DEP_AUDIT_ACK=ack)
    assert result.returncode == 1
    assert "✗ org.example:beta:2.1.0" in result.stdout


def test_ADR0053_저장소의_보류_목록은_결함_번호와_결정_날짜가_있는_maven_pip_줄뿐이다():
    import re

    lines = [line for line in (ROOT / "scripts/qa/dep-audit-ack.txt").read_text(encoding="utf-8").splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    for line in lines:
        eco, ident, qa, date, *reason = line.split()
        assert eco in {"maven", "pip"}, line
        assert re.fullmatch(r"(GHSA(-[0-9a-z]{4}){3}|PYSEC-\d{4}-\d+|CVE-\d{4}-\d+)", ident), line
        assert re.fullmatch(r"QA-\d+", qa) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", date) and reason, line
