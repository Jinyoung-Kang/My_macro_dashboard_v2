"""
tests/test_browser_check_script.py
브라우저 컨테이너 이미지의 실제 Chrome 확인(scripts/vultr/browser-check.sh — ADR 0026 덧붙임 2026-12-27) 시험.

docker·timeout 뒤의 확인(sidecar.selfcheck)은 가짜로 바꿉니다(tests/fake_server_tools.py). 보는 것: 서버의 browser 서비스와 같은 굳히기로
망 없이 돌리는가, 통과·실패·확인하지 못함을 가려 기록하고 종료 코드로 알리는가, 같은 이미지를 되풀이해 돌리지 않는가, 판(Chrome·Node)을
찍지 않는가, 운영 컨테이너를 건드리지 않는가. 이미지 안 확인 자체는 CI의 이미지 잡이 실제 Chrome으로 돌립니다(test_ci_config.py).
"""
from __future__ import annotations

import fcntl
import os
import re
import shlex
import shutil
import signal
import stat
import subprocess
import time
from pathlib import Path

import pytest
import yaml

from tests import fake_server_tools as tools

ROOT = Path(__file__).resolve().parents[2]
RUN = "run --rm --name my-macro-browser-check "
FAILED = "✓ 1. 페이지가 뜸\\n✗ 5. UDP가 나가지 않음 — UDP가 받음\\n✗ 7. 이름을 바깥에 묻지 않음 — 물음 1번\\n결과: 실패 2건"


@pytest.fixture()
def check(tmp_path):
    """저장소 모양의 폴더(스크립트 둘과 .env)와 가짜 실행 파일, 실행 도우미."""
    here = tmp_path / "home" / "My_macro_dashboard_v2"
    for rel in ("scripts/db-common.sh", "scripts/vultr/browser-check.sh"):
        (here / rel).parent.mkdir(parents=True, exist_ok=True)
        shutil.copy(ROOT / rel, here / rel)
    (here / ".env").write_text(f"APP_PASSWORD={tools.SECRET}\n", encoding="utf-8")
    bin_dir, log = tmp_path / "bin", tmp_path / "calls.log"
    tools._write_exec(bin_dir / "docker", tools._FAKE_DOCKER)
    log.touch()
    meminfo = tmp_path / "meminfo"
    meminfo.write_text("MemTotal: 4000000 kB\nMemAvailable: 2000000 kB\n", encoding="utf-8")

    class Check:
        def __init__(self):
            self.here, self.meminfo = here, meminfo
            self.record, self.output = here / "backups/.last-browser-check", here / "backups/.browser-check.log"

        def env(self, **extra: str) -> dict[str, str]:
            return {**tools._env((bin_dir, log), BROWSER_CHECK_MEMINFO=str(meminfo)), **extra}

        def run(self, *args: str, **extra: str):
            return tools._run_args(here / "scripts/vultr/browser-check.sh", list(args), here, self.env(**extra))

        def calls(self) -> list[str]:
            return [line.split(" | ")[0] for line in tools._calls((bin_dir, log))]

        def runs(self) -> list[str]:
            return [c for c in self.calls() if c.startswith(RUN)]

        def saved(self) -> list[str]:
            return self.record.read_text(encoding="utf-8").split(maxsplit=4)

    return Check()


def test_통과하면_한_줄로_알리고_이미지와_결과를_적는다(check):
    result = check.run()

    assert result.returncode == 0, result.stdout + result.stderr
    assert "✓ 브라우저 이미지의 실제 Chrome 확인 2개 통과(" in result.stdout and "경고" not in result.stdout
    assert re.fullmatch(r"[0-9a-f]{64}", check.saved()[1]) and check.saved()[2:4] == ["true", "pass"]
    assert stat.S_IMODE(check.output.stat().st_mode) == 0o600
    assert "24.0.0-fake" in check.output.read_text(encoding="utf-8"), "전체 출력은 파일에만"
    assert "24.0.0-fake" not in result.stdout + result.stderr, "판은 배포·유지보수 출력에 찍지 않습니다(ADR 0046)"
    assert tools.SECRET not in result.stdout + result.stderr


def test_서버의_browser_서비스와_같은_굳히기로_망_없이_돌린다(check):
    """풀어 놓은 채 통과하면 확인의 뜻이 없습니다 — 서버 덧붙임(compose.vultr.yml)의 browser 서비스와 값을 하나씩 대조합니다."""
    assert check.run().returncode == 0
    args = shlex.split(check.runs()[0])
    service = yaml.safe_load((ROOT / "compose.vultr.yml").read_text(encoding="utf-8"))["services"]["browser"]

    def values(flag: str) -> list[str]:
        return [args[i + 1] for i, a in enumerate(args) if a == flag]

    assert values("--network") == ["none"]
    assert values("--cap-drop") == service["cap_drop"] == ["ALL"]
    assert values("--memory") == [str(service["mem_limit"])] and values("--shm-size") == [str(service["shm_size"])]
    assert "--init" in args and service["init"] is True
    # compose는 'seccomp:./경로', docker run은 'seccomp=절대 경로'로 씁니다(같은 파일).
    wanted = {opt.replace("seccomp:./", f"seccomp={check.here}/") for opt in service["security_opt"]}
    assert set(values("--security-opt")) == wanted and len(wanted) == 2
    assert not {"-v", "--volume", "--mount", "-p", "--publish", "--privileged", "--cap-add", "--env-file"} & set(args), "프로필·비밀값·포트를 넘기지 않음"
    assert "-e" not in args, "샌드박스를 켠 채로"
    assert check.runs()[0].endswith(" sha256:fake1 xvfb-run -a --server-args=-screen 0 1366x768x24 python -m sidecar.selfcheck"), "이미지는 이름이 아니라 ID로"


def test_떠_있는_컨테이너는_건드리지_않는다(check):
    assert check.run().returncode == 0
    for call in check.calls():
        assert call.startswith((RUN, "rm -f my-macro-browser-check", "compose config --images browser", "image inspect --format")), call


@pytest.mark.parametrize("where", ["env_파일", "환경변수"])
def test_서버가_샌드박스를_끈_설정이면_같은_설정으로_확인하고_설정이_바뀌면_다시_확인한다(check, where):
    assert check.run().returncode == 0
    extra = {}
    if where == "env_파일":
        (check.here / ".env").write_text("BROWSER_SANDBOX=False   # 호스트가 막음\n", encoding="utf-8")
    else:
        extra = {"BROWSER_SANDBOX": "false"}

    assert check.run(**extra).returncode == 0

    assert len(check.runs()) == 2 and " -e BROWSER_SANDBOX=false " in check.runs()[1], "앞의 통과는 샌드박스를 켠 이미지의 것"
    assert check.saved()[2] == "false"


def test_이미_통과한_이미지는_다시_돌리지_않고_force나_새_이미지면_돌린다(check):
    assert check.run().returncode == 0
    again = check.run()
    assert again.returncode == 0 and "이미 통과한 이미지입니다" in again.stdout and len(check.runs()) == 1
    assert check.run("--force").returncode == 0 and len(check.runs()) == 2
    assert check.run(FAKE_BROWSER_IMAGE_ID="sha256:fake2").returncode == 0 and len(check.runs()) == 3


def test_내용이_같은_이미지는_다시_만들어_ID가_바뀌어도_통과한_이미지로_본다(check):
    """서버의 도커(containerd 이미지 저장소)는 캐시로만 다시 만들어도 새 ID를 줍니다 — ID로 견주면 배포마다 다시 돕니다."""
    assert check.run(FAKE_BROWSER_IMAGE_CONTENT="layers").returncode == 0
    rebuilt = {"FAKE_BROWSER_IMAGE_ID": "sha256:fake2", "FAKE_BROWSER_IMAGE_CONTENT": "layers"}
    again = check.run(**rebuilt)
    assert "이미 통과한 이미지입니다" in again.stdout and len(check.runs()) == 1
    assert check.run("--summary", **rebuilt).stdout.startswith("브라우저 이미지의 실제 Chrome 확인 통과(")

    assert check.run("--force", **rebuilt).returncode == 0
    assert " sha256:fake2 " in check.runs()[1], "띄우는 것은 지금 이미지"


def test_띄우는_인자를_바꾸면_통과한_이미지라도_다시_확인한다(check):
    """메모리 상한 등은 이미지 밖(이 스크립트와 compose.vultr.yml)에 있어, 이미지만 견주면 확인하지 않은 설정을 '이미 통과'라고 말합니다."""
    assert check.run().returncode == 0
    script = check.here / "scripts/vultr/browser-check.sh"
    text = script.read_text(encoding="utf-8")
    assert text.count("--memory 1g") == 1
    script.write_text(text.replace("--memory 1g", "--memory 1200m"), encoding="utf-8")

    assert check.run("--summary").stdout.startswith("경고: 지금 브라우저 이미지를 확인한 기록이 없습니다")
    assert check.run().returncode == 0 and len(check.runs()) == 2


def test_도는_중의_Ctrl_C는_바로_듣고_컨테이너를_지운다(check):
    """터미널의 Ctrl-C는 앞에 있는 프로세스 묶음에 갑니다 — timeout이 확인을 다른 묶음으로 떼어 놓으면 상한(5분)까지 듣지 않습니다."""
    env = check.env(FAKE_SELFCHECK_SLEEP="60")
    # 뒤에서 도는 셸은 SIGINT를 무시한 채 물려줄 수 있어 기본 동작으로 되돌리고 띄웁니다.
    running = subprocess.Popen(["bash", str(check.here / "scripts/vultr/browser-check.sh")], cwd=check.here, env=env, start_new_session=True,
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, preexec_fn=lambda: signal.signal(signal.SIGINT, signal.SIG_DFL))
    try:
        deadline = time.monotonic() + 20
        while not check.runs() and time.monotonic() < deadline:
            time.sleep(0.05)
        assert check.runs(), "확인용 컨테이너가 뜨지 않음"
        os.killpg(running.pid, signal.SIGINT)
        assert running.wait(timeout=20) == 130
    finally:
        if running.poll() is None:
            os.killpg(running.pid, signal.SIGKILL)
        running.communicate()
    assert check.calls()[-1] == "rm -f my-macro-browser-check" and not check.record.exists(), "끝까지 돌지 않은 확인은 결과로 적지 않음"


def test_멈춘_확인은_상한에서_끝내고_컨테이너를_지운다(check):
    result = check.run(BROWSER_CHECK_SECONDS="1", FAKE_SELFCHECK_SLEEP="30", FAKE_SELFCHECK_OUT="✓ 1. 페이지가 뜸")

    assert result.returncode == 1 and "1초 안에 끝나지 않았거나 강제로 끝남(종료 코드 124)" in result.stdout, result.stdout
    calls = check.calls()
    assert [c.startswith(RUN) for c in calls].index(True) < len(calls) - 1 and calls[-1] == "rm -f my-macro-browser-check", "끝난 뒤에도 지움"


def test_실패하면_1로_끝나고_실패한_줄을_보여_주며_다음에_다시_확인한다(check):
    result = check.run(FAKE_SELFCHECK_RC="1", FAKE_SELFCHECK_OUT=FAILED)

    assert result.returncode == 1
    assert "경고: 브라우저 이미지의 실제 Chrome 확인 실패 — 2건" in result.stdout
    assert "✗ 5. UDP가 나가지 않음 — UDP가 받음" in result.stdout and "✗ 7. 이름을 바깥에 묻지 않음" in result.stdout
    assert "✓ 1." not in result.stdout
    assert check.saved()[3:] == ["fail", "2건\n"]
    assert check.run().returncode == 0 and len(check.runs()) == 2, "실패한 이미지는 같은 이미지라도 다시"


@pytest.mark.parametrize("extra, why", [
    ({"FAKE_SELFCHECK_RC": "1", "FAKE_SELFCHECK_OUT": "Traceback\\nException: Connection closed"}, "끝까지 돌지 못함(종료 코드 1)"),
    ({"FAKE_SELFCHECK_RC": "137", "FAKE_SELFCHECK_OUT": "✓ 1. 페이지가 뜸"}, "300초 안에 끝나지 않았거나 강제로 끝남(종료 코드 137)"),
    ({"FAKE_SELFCHECK_RC": "0", "FAKE_SELFCHECK_OUT": "✓ 1. 페이지가 뜸"}, "끝까지 돌지 못함(종료 코드 0)"),
], ids=["드라이버가_죽음", "끊김", "마지막_줄이_없음"])
def test_실패_줄이_없어도_통과를_확인하지_못하면_실패로_본다(check, extra, why):
    result = check.run(**extra)

    assert result.returncode == 1 and why in result.stdout, result.stdout
    assert check.saved()[3] == "fail"


def test_Chrome이_뜨지_못하면_뒤에_붙는_정리_기록이_아니라_까닭을_보여_준다(check):
    out = ("✓ 0. 드라이버의 Node\\n샌드박스 켬\\n_errors.TargetClosedError: 브라우저가 닫힘\\n  - [pid=42][err] Failed to move to new namespace\\n"
           "  - [pid=42] finished temporary directories cleanup\\n  - [pid=42] <gracefully close end>\\n")
    result = check.run(FAKE_SELFCHECK_RC="1", FAKE_SELFCHECK_OUT=out)

    assert result.returncode == 1 and "끝까지 돌지 못함(종료 코드 1)" in result.stdout
    assert "TargetClosedError" in result.stdout and "Failed to move to new namespace" in result.stdout
    assert "gracefully" not in result.stdout


@pytest.mark.parametrize("locale", ["C", "C.UTF-8"])
@pytest.mark.parametrize("out, shown", [
    ("✗ 0. 드라이버가 공식 이미지의 Node로 돎 — /usr/bin/node 9.9.9-fake\\n결과: 실패 1건", "✗ 0. 드라이버가 공식 이미지의 Node로 돎"),
    ("patchright 9.9.9 · 샌드박스 켬\\n✓ 0. 드라이버의 Node — Node 9.9.9-fake\\n  Mozilla/5.0 Chrome/9.9.9.9\\nException: Connection closed\\nNode.js v9.9.9", "Exception: Connection closed"),
], ids=["판이_적힌_줄이_실패", "판을_찍은_뒤_끊김"])
def test_실패해도_판은_찍지_않는다(check, locale, out, shown):
    result = check.run(FAKE_SELFCHECK_RC="1", FAKE_SELFCHECK_OUT=out, LC_ALL=locale, LANG=locale)
    assert result.returncode == 1 and f"     {shown}\n" in result.stdout, result.stdout
    assert "9.9.9" not in result.stdout + result.stderr
    assert "9.9.9" in check.output.read_text(encoding="utf-8")


def _low_memory(check):
    check.meminfo.write_text("MemAvailable: 900000 kB\n", encoding="utf-8")
    return {}


@pytest.mark.parametrize("prepare, why, ran", [
    (_low_memory, "여유 메모리가 1GB 미만(지금 878MB)", 0),
    (lambda check: {"FAKE_BROWSER_IMAGE_ID": ""}, "browser 이미지를 찾지 못함", 0),
    (lambda check: {"FAKE_SELFCHECK_RC": "125", "FAKE_SELFCHECK_OUT": "docker: Error response from daemon"}, "확인용 컨테이너를 띄우지 못함", 1),
], ids=["메모리_부족", "이미지_없음", "docker가_못_띄움"])
def test_확인하지_못하면_통과로도_실패로도_적지_않고_3으로_끝난다(check, prepare, why, ran):
    result = check.run(**prepare(check))

    assert result.returncode == 3 and f"경고: 브라우저 이미지를 확인하지 못했습니다 — {why}" in result.stdout, result.stdout
    assert check.saved()[3] == "skip" and len(check.runs()) == ran


def test_다른_확인이_돌고_있으면_그_컨테이너와_기록을_건드리지_않는다(check):
    if shutil.which("flock") is None:
        pytest.skip("flock이 없는 기계")
    (check.here / "backups").mkdir()
    with (check.here / "backups/.browser-check.lock").open("w") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        result = check.run()

    assert result.returncode == 3 and "다른 확인이 돌고 있음" in result.stdout
    assert not check.record.exists() and not [c for c in check.calls() if c.startswith(("rm ", "run "))]


# --------------------------------------------------------------------------- 요약(주간 유지보수의 보고)
def test_요약은_컨테이너를_띄우지_않고_지금_이미지의_결과만_말한다(check):
    none = check.run("--summary")
    assert none.returncode == 0 and none.stdout.startswith("경고: 지금 브라우저 이미지를 확인한 기록이 없습니다")

    check.run()
    passed = check.run("--summary")
    assert passed.stdout.startswith("브라우저 이미지의 실제 Chrome 확인 통과(") and len(check.runs()) == 1

    other = check.run("--summary", FAKE_BROWSER_IMAGE_ID="sha256:fake2")
    assert other.stdout.startswith("경고: 지금 브라우저 이미지를 확인한 기록이 없습니다"), "앞 이미지의 통과를 새 이미지의 것으로 말하지 않음"
    missing = check.run("--summary", FAKE_BROWSER_IMAGE_ID="")
    assert missing.returncode == 0 and missing.stdout.startswith("경고: 브라우저 이미지를 찾지 못해")

    check.run("--force", FAKE_SELFCHECK_RC="1", FAKE_SELFCHECK_OUT=FAILED)
    assert check.run("--summary").stdout.startswith("경고: 브라우저 이미지의 실제 Chrome 확인 실패 — 2건 · ")
    check.run(**_low_memory(check))
    assert check.run("--summary").stdout.startswith("경고: 브라우저 이미지의 실제 Chrome 확인을 돌리지 못함 — 여유 메모리가")


def test_모르는_인자는_아무것도_하지_않고_2로_끝난다(check):
    result = check.run("--help")
    assert result.returncode == 2 and "사용:" in result.stderr and check.calls() == []
