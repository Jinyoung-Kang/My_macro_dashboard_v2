"""
tests/test_ci_config.py
QA-108: CI의 pip-audit가 이미지에 들어가는 판이 아니라 그날 새로 해석한 판을 검사하던 결함.

`pip-audit -r requirements.txt`는 임시 가상환경에서 requirements.txt를 constraints 없이 다시 해석해, 그날 PyPI의
최신 간접 의존성(starlette·pydantic 등)을 검사합니다. 그런데 수집기 이미지(Dockerfile)와 CI 테스트는
constraints.txt의 고정판을 설치합니다. 고정판에 취약점이 공개되고 상위 판에서 고쳐지면, CI 감사는 늘 수정판을
보고 '취약점 없음'으로 통과합니다. 감사 대상은 이미지와 같은 constraints.txt여야 합니다.
"""
from __future__ import annotations

from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[2]


def _pip_audit_step() -> dict:
    workflow = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
    steps = workflow["jobs"]["collector"]["steps"]
    matches = [s for s in steps if "pip-audit" in (s.get("run") or "")]
    assert len(matches) == 1, "수집기 job에 pip-audit 단계가 하나 있어야 합니다"
    return matches[0]


def test_취약점_점검은_빌드를_막지_않는다():
    # 정책(경고만): 새 공시마다 모든 PR이 빨개지면 아무도 보지 않게 됩니다.
    assert _pip_audit_step().get("continue-on-error") is True


def test_QA108_pip_audit는_이미지와_같은_constraints_고정판을_감사한다():
    run = _pip_audit_step()["run"]
    audit = run[run.rindex("pip-audit "):]          # 'pip install pip-audit==…' 뒤의 실제 감사 명령
    assert "-r constraints.txt" in audit
    # 다시 해석하지 않고(--no-deps) 설치도 하지 않고(--disable-pip) 고정판 그대로 봅니다.
    assert "--no-deps" in audit and "--disable-pip" in audit
    assert "requirements.txt" not in audit


def test_ADR0053_이미지_잡은_caddy_이미지를_빌드해_서버와_같은_설정으로_Caddyfile을_검사한다():
    """
    앞단 caddy는 공식 이미지 위에 OS 패키지 층을 얹어 서버에서 빌드합니다(ADR 0053 기록 2026-12-16). 그 Dockerfile이 깨지거나 층을 얹다 실행 파일의
    파일 권한이 어긋나면 배포 때 앞문이 뜨지 않으므로, CI가 그 이미지를 빌드해 compose 서비스의 설정 그대로(권한 제한·Caddyfile 붙이기) 한 번 실행합니다.
    """
    workflow = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
    runs = [s.get("run") or "" for s in workflow["jobs"]["images"]["steps"]]
    script = next(run for run in runs if "build caddy" in run)
    after = script[script.index("build caddy"):]
    lines = [line.strip() for line in after.splitlines()[1:] if line.strip() and not line.strip().startswith("#")]
    command = " ".join(line.rstrip("\\").strip() for line in lines)
    check = command[:command.index("--adapter caddyfile")]
    assert check.startswith("docker compose ") and " run --rm --no-deps " in check and " caddy caddy validate " in check, check
    assert "caddy:2-alpine" not in script, "공식 이미지가 아니라 빌드한 이미지로 검사"
    assert not any(loose in check for loose in (" -p ", "--publish", "--service-ports", "--privileged", "--cap-add"))


def test_QA414_이미지_잡은_브라우저_이미지를_빌드한_바로_뒤에_나가는_길_확인을_돌린다():
    """
    브라우저 컨테이너의 나가는 길(ADR 0026 덧붙임)은 실제 Chrome으로만 확인되는 부분이 있습니다(Chrome이 정말 프록시로만 나가는가 — Chrome은
    판을 고정하지 않아 스위치 이름이 바뀔 수 있음). 이미지 안 확인(sidecar.selfcheck)을 CI에서 빼거나, 망·권한을 풀어 돌리지 않게 고정합니다.
    """
    workflow = yaml.safe_load((ROOT / ".github/workflows/ci.yml").read_text(encoding="utf-8"))
    runs = [s.get("run") or "" for s in workflow["jobs"]["images"]["steps"]]
    script = next(run for run in runs if "build browser" in run)
    after = script[script.index("build browser"):]
    lines = [line.strip() for line in after.splitlines()[1:] if line.strip() and not line.strip().startswith("#")]
    command = " ".join(line.rstrip("\\").strip() for line in lines)

    assert command.startswith('browser_image="$(docker compose '), "빌드 바로 뒤 — compose가 만든 이미지 이름을 물어 그 이미지로"
    assert "config --images browser" in command
    run = command[command.index("docker run"):]
    assert run.endswith("python -m sidecar.selfcheck") and '"$browser_image"' in run and "xvfb-run" in run
    for hardening in ("--rm", "--network none", "--cap-drop ALL", "--security-opt no-new-privileges:true",
                      '--security-opt "seccomp=$PWD/collector/sidecar/seccomp.json"'):
        assert hardening in run, f"서버의 browser 서비스와 같은 굳히기로 돌려야 합니다: {hardening}"
    assert not any(loose in run for loose in (" -p ", "--publish", "--privileged", "--cap-add", "BROWSER_SANDBOX", "seccomp=unconfined"))


# ADR 0053 단계 2 — 앱 의존성: Dependabot은 보안 PR만, 주간 의존성 점검은 일정과 손으로만 돌고 공시가 있으면 빨강.
def test_ADR0053_Dependabot은_네_생태계의_보안_PR만_열고_docker는_없다():
    config = yaml.safe_load((ROOT / ".github/dependabot.yml").read_text(encoding="utf-8"))
    assert config["version"] == 2
    updates = {(u["package-ecosystem"], u["directory"]): u for u in config["updates"]}
    assert set(updates) == {("npm", "/frontend"), ("maven", "/backend"), ("pip", "/collector"), ("github-actions", "/")}
    for key, update in updates.items():
        assert update["open-pull-requests-limit"] == 0, f"{key}: 버전 업데이트 PR을 열지 않음"
        groups = update.get("groups") or {}
        assert groups and all(g.get("applies-to") == "security-updates" and g.get("patterns") == ["*"] for g in groups.values()), \
            f"{key}: 보안 PR은 생태계마다 하나로 묶음"
        assert update["schedule"]["interval"] in {"daily", "weekly", "monthly"}


def test_ADR0053_주간_의존성_점검은_일정과_손으로만_돌고_실패를_숨기지_않는다():
    workflow = yaml.safe_load((ROOT / ".github/workflows/deps-audit.yml").read_text(encoding="utf-8"))
    on = workflow.get(True) or workflow.get("on")          # yaml 1.1에서 'on'은 참으로 읽힘
    assert set(on) == {"schedule", "workflow_dispatch"}, "push·PR에는 돌지 않음(CI 6개 job은 ci.yml 그대로)"
    assert on["schedule"] == [{"cron": "0 23 * * 0"}], "일 23:00 UTC = 월 08:00 KST"
    assert workflow["permissions"] == {"contents": "read"}
    jobs = workflow["jobs"]
    assert set(jobs) == {"pip", "npm", "maven"}
    runs = {}
    for name, job in jobs.items():
        for step in job["steps"]:
            assert step.get("continue-on-error") is not True, f"{name}: 공시가 있으면 빨강이어야 알림이 감"
            runs[name] = runs.get(name, "") + (step.get("run") or "")
    assert "-r constraints.txt -r sidecar/pinned.txt" in runs["pip"] and "dep-audit-ack.txt" in runs["pip"]
    assert "npm audit --omit=dev --audit-level=high" in runs["npm"]
    assert "bash scripts/qa/dep-advisories.sh" in runs["maven"]
    for name in jobs:
        assert "exit $rc" in runs[name], f"{name}: 점검의 끝 코드를 그대로 돌려줌"
