"""
tests/test_vultr_scripts.py
Vultr 서버(ADR 0023)의 스크립트 시험 — scripts/vultr/{bootstrap,tailscale-up,deploy,backup-s3,backup-age,reboot-check,disk-check,restore-check(문법만 — 동작은 tests/test_restore_check.py),inventory,instance,firewall-pc-ip}.sh
와 make status의 마지막 S3 백업 나이(QA-199)·재부팅 필요 여부(ADR 0023 개정 2026-11-12).

deploy.sh·backup-s3.sh는 scripts/aws의 같은 이름에서 갈라냈으므로, 같은 가짜 실행 파일(tests/fake_server_tools.py — docker·aws·make·
logger·sleep)과 임시 git 원격으로 Vultr에서 달라진 점을 봅니다: 덧붙임 파일(compose.vultr.yml), gate·CloudFront 대역 단계가 없음,
서버 .env에 적지 않는 이름(AWS 공개 주소용 값·PC 전용 값 더함), 운영본의 PAPER_ENABLED 알림(QA-194), 백업 접두어 db/vultr/.
PC용 instance.sh·firewall-pc-ip.sh(api-common.sh)는 Vultr API를 흉내 내는 가짜 curl(상태 JSON 파일에 규칙을 들고 있음)로
규칙 교체 순서·건드리지 않는 규칙·API 키가 curl 인자에 남지 않는지·거절(401·403) 안내를 봅니다.
서버·Vultr·AWS·DB 없이 돕니다.
"""
from __future__ import annotations

import gzip
import json
import os
import re
import shutil
import subprocess
import time
import uuid
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlparse

import pytest
import yaml

from tests import fake_server_tools as tools

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ["bootstrap.sh", "tailscale-up.sh", "deploy.sh", "backup-s3.sh", "backup-age.sh", "reboot-check.sh", "disk-check.sh",
           "restore-check.sh", "inventory.sh", "instance.sh", "firewall-pc-ip.sh",
           "browser-check.sh",  # 브라우저 이미지의 실제 Chrome 확인(동작은 tests/test_browser_check_script.py)
           "maintenance.sh",   # 주간 유지보수(동작은 tests/test_maintenance_script.py — ADR 0053)
           "remind.sh"]        # 할 일 알림(동작은 tests/test_remind_script.py)
SECRET = tools.SECRET


@pytest.fixture()
def fakes(tmp_path):
    """가짜 실행 파일 폴더와 기록 파일(tests/fake_server_tools.py). 진짜 git·bash·coreutils는 그 뒤의 PATH에서 찾습니다."""
    bin_dir, log = tmp_path / "bin", tmp_path / "calls.log"
    for name, text in {"docker": tools._FAKE_DOCKER, "aws": tools._FAKE_AWS, "make": tools._FAKE_MAKE,
                       "logger": tools._FAKE_LOGGER, "sleep": tools._FAKE_SLEEP, "curl": tools._FAKE_CURL, "df": tools._FAKE_DF,
                       "canonical-livepatch": tools._FAKE_LIVEPATCH, "sudo": tools._FAKE_SUDO,
                       "dpkg-query": tools._FAKE_DPKG_QUERY, "apt": tools._FAKE_APT, "tailscale": tools._FAKE_TAILSCALE}.items():
        tools._write_exec(bin_dir / name, text)
    log.touch()
    return bin_dir, log


def _docker_calls(fakes) -> list[str]:
    return [line.split(" | ")[0] for line in tools._calls(fakes)]


# --------------------------------------------------------------------------- 공통
@pytest.mark.parametrize("name", SCRIPTS)
def test_스크립트는_bash_문법이_맞고_실패하면_멈춘다(name):
    path = ROOT / "scripts/vultr" / name
    text = path.read_text(encoding="utf-8")
    assert text.startswith("#!/usr/bin/env bash\n")
    assert "\nset -euo pipefail\n" in text, f"{name}: bash -eu(+pipefail)로 돌아야 실패가 성공으로 보이지 않습니다"
    assert subprocess.run(["bash", "-n", str(path)], capture_output=True).returncode == 0
    assert os.access(path, os.X_OK), f"{name}: 실행 권한(cron·user-data가 직접 부름)"


def test_ADR0053_덜_끝난_꾸러미의_판정은_한_파일에만_있다():
    text = (ROOT / "scripts/vultr/pkg-state.sh").read_text(encoding="utf-8")
    assert "unfinished_pkgs() {" in text and "unfinished_kernel() {" in text
    for name in ("maintenance.sh", "reboot-check.sh"):
        other = (ROOT / "scripts/vultr" / name).read_text(encoding="utf-8")
        assert "source scripts/vultr/pkg-state.sh" in other and "half-configured" not in other, name


def test_tailscale_up은_auth_key를_stdin으로만_받고_tailnet_안에서만_연다():
    text = (ROOT / "scripts/vultr/tailscale-up.sh").read_text(encoding="utf-8")
    code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))
    assert 'key="$(cat)"' in code, "키는 stdin — 인자로 받으면 프로세스 목록·셸 기록에 남습니다"
    assert "$1" not in code and "${1" not in code
    assert "tailscale up --ssh --hostname" in code
    assert "tailscale serve --bg --https=443 http://127.0.0.1:8201" in code
    assert "funnel" not in code, "공개 노출(funnel)은 쓰지 않습니다(ADR 0023)"


# QA-415: 2026-11-12 재부팅 뒤 tailscaled가 이 이미지의 DNS 관리 방식을 openresolv로 잘못 보고 상위 DNS를 잃어, /etc/resolv.conf의
# 100.100.100.100이 모든 조회에 SERVFAIL을 돌려줌(서버·컨테이너의 외부 조회 전부 실패). 서버는 Tailscale DNS를 쓰지 않습니다.
_TS_RESOLV = "nameserver 100.100.100.100\nnameserver fd7a:115c:a1e0::53\nsearch example.ts.net\n"
_VULTR_RESOLV = "nameserver 192.0.2.10\nnameserver 192.0.2.11\n"

_FAKE_TAILSCALE = """#!/usr/bin/env bash
echo "tailscale $*" >> "$FAKE_LOG"
case "$1" in
  status)
    if [ "${FAKE_TS_STATE:-Running}" = Running ]; then
      echo '{"BackendState": "Running", "Self": {"DNSName": "my-macro-app.example.ts.net."}}'
    else
      echo '{"BackendState": "NeedsLogin", "Self": {"DNSName": ""}}'
    fi ;;
  version) echo "1.104.6" ;;
  ip) echo "100.64.0.1" ;;
esac
exit 0
"""


def _run_tailscale_up(tmp_path, *, state="Running", resolv=_TS_RESOLV, backup: str | None = _VULTR_RESOLV,
                      getent_ok=True, stdin="", link=False):
    """
    가짜 tailscale·id·systemctl·getent로 tailscale-up.sh를 돌립니다. resolv.conf·백업 경로는 임시 폴더(RESOLV_CONF·RESOLV_BACKUP).
    link=True면 resolv.conf를 같은 내용의 stub-resolv.conf를 가리키는 링크로 둡니다(systemd-resolved 스텁 모양).
    """
    bin_dir, log = tmp_path / "bin", tmp_path / "calls.log"
    tools._write_exec(bin_dir / "tailscale", _FAKE_TAILSCALE)
    tools._write_exec(bin_dir / "id", "#!/usr/bin/env bash\necho 0\n")
    tools._write_exec(bin_dir / "systemctl", '#!/usr/bin/env bash\necho "systemctl $*" >> "$FAKE_LOG"\n')
    tools._write_exec(bin_dir / "getent", f"#!/usr/bin/env bash\nexit {0 if getent_ok else 2}\n")
    log.touch()
    etc = tmp_path / "etc"
    etc.mkdir()
    if link:
        (etc / "stub-resolv.conf").write_text(resolv, encoding="utf-8")
        (etc / "resolv.conf").symlink_to(etc / "stub-resolv.conf")
    else:
        (etc / "resolv.conf").write_text(resolv, encoding="utf-8")
    if backup is not None:
        (etc / "resolv.pre-tailscale-backup.conf").write_text(backup, encoding="utf-8")
    env = {**os.environ, "PATH": f"{bin_dir}{os.pathsep}{os.environ['PATH']}", "FAKE_LOG": str(log),
           "FAKE_TS_STATE": state, "RESOLV_CONF": str(etc / "resolv.conf"),
           "RESOLV_BACKUP": str(etc / "resolv.pre-tailscale-backup.conf")}
    run = subprocess.run(["bash", str(ROOT / "scripts/vultr/tailscale-up.sh")], input=stdin, env=env,
                         capture_output=True, text=True, timeout=30)
    return run, log.read_text(encoding="utf-8").splitlines(), etc


def test_QA415_tailscale_up은_이미_tailnet에_있으면_Tailscale_DNS를_끈다(tmp_path):
    run, calls, _ = _run_tailscale_up(tmp_path, state="Running")
    assert run.returncode == 0, run.stderr
    sets = [c for c in calls if c.startswith("tailscale set ")]
    assert sets and all("--accept-dns=false" in c for c in sets), calls


def test_QA415_tailscale_up은_처음_등록할_때도_Tailscale_DNS를_끈다(tmp_path):
    run, calls, _ = _run_tailscale_up(tmp_path, state="NeedsLogin", stdin="tskey-test\n")
    assert run.returncode == 0, run.stderr
    ups = [c for c in calls if c.startswith("tailscale up ")]
    assert len(ups) == 1 and "--accept-dns=false" in ups[0], calls


def test_QA415_tailscale_up은_Tailscale이_바꿔_둔_resolv_conf를_원래_설정으로_되돌린다(tmp_path):
    run, _, etc = _run_tailscale_up(tmp_path)
    assert run.returncode == 0, run.stderr
    assert (etc / "resolv.conf").read_text(encoding="utf-8") == _VULTR_RESOLV
    kept = [p for p in etc.iterdir() if p.name.startswith("resolv.conf.tailscale-")]
    assert len(kept) == 1 and kept[0].read_text(encoding="utf-8") == _TS_RESOLV, "고장 난 파일은 지우지 않고 남깁니다"


def test_QA415_tailscale_up은_resolv_conf가_Tailscale_리졸버가_아니면_건드리지_않는다(tmp_path):
    run, _, etc = _run_tailscale_up(tmp_path, resolv=_VULTR_RESOLV, backup="nameserver 198.51.100.1\n")
    assert run.returncode == 0, run.stderr
    assert (etc / "resolv.conf").read_text(encoding="utf-8") == _VULTR_RESOLV
    assert not [p for p in etc.iterdir() if p.name.startswith("resolv.conf.tailscale-")]


@pytest.mark.parametrize("backup", [None, "", _TS_RESOLV], ids=["백업_없음", "빈_백업", "백업도_Tailscale"])
def test_QA415_tailscale_up은_되돌릴_원래_설정이_없으면_건드리지_않고_알린_뒤_조회_실패로_끝난다(tmp_path, backup):
    run, _, etc = _run_tailscale_up(tmp_path, backup=backup, getent_ok=False)
    assert run.returncode != 0
    assert "되돌릴 원래 설정이 없습니다" in run.stderr and "이름 조회가 실패합니다" in run.stderr
    assert (etc / "resolv.conf").read_text(encoding="utf-8") == _TS_RESOLV


def test_QA415_tailscale_up은_resolv_conf가_링크면_따라가_고치지_않는다(tmp_path):
    run, _, etc = _run_tailscale_up(tmp_path, link=True)
    assert run.returncode == 0, run.stderr
    assert "되돌릴 원래 설정이 없습니다" in run.stderr
    assert (etc / "resolv.conf").is_symlink()
    assert (etc / "stub-resolv.conf").read_text(encoding="utf-8") == _TS_RESOLV, "링크 대상(systemd-resolved 스텁)을 덮지 않습니다"


def test_QA415_tailscale_up은_이름_조회가_실패하면_0이_아닌_값으로_끝난다(tmp_path):
    run, calls, _ = _run_tailscale_up(tmp_path, getent_ok=False)
    assert run.returncode != 0 and "이름 조회가 실패합니다" in run.stderr
    assert "tailscale serve --bg --https=443 http://127.0.0.1:8201" in calls, "조회 확인은 serve까지 마친 뒤에 합니다"


def test_bootstrap은_비밀번호_로그인을_막는_sshd_드롭인이_cloud_init보다_먼저_읽힌다():
    text = (ROOT / "scripts/vultr/bootstrap.sh").read_text(encoding="utf-8")
    assert "/etc/ssh/sshd_config.d/00-my-macro.conf" in text, "50-cloud-init.conf의 PasswordAuthentication yes보다 먼저"
    assert "PasswordAuthentication no" in text
    assert "https://download.docker.com/linux/ubuntu" in text and "docker.io" not in text
    assert "usermod -aG docker ubuntu" in text


# --------------------------------------------------------------------------- deploy.sh
@pytest.fixture()
def server(tmp_path):
    """원격 origin(bare)과 서버 역할의 클론 ~/My_macro_dashboard_v2(폴더 이름 규칙), 서버 .env(운영본 — PAPER_ENABLED 줄 없음 = 켜짐)."""
    if shutil.which("git") is None:
        pytest.skip("git이 없어 건너뜁니다.")
    origin, here = tmp_path / "origin.git", tmp_path / "home" / "My_macro_dashboard_v2"
    seed = tmp_path / "seed"
    tools._git(tmp_path, "init", "-q", "--bare", "-b", "main", str(origin))
    tools._git(tmp_path, "clone", "-q", str(origin), str(seed))
    tools._git(seed, "symbolic-ref", "HEAD", "refs/heads/main")
    (seed / "scripts/vultr").mkdir(parents=True)
    shutil.copy(ROOT / "scripts/vultr/deploy.sh", seed / "scripts/vultr/deploy.sh")
    shutil.copy(ROOT / "scripts/vultr/realtrade-guard.sh", seed / "scripts/vultr/realtrade-guard.sh")   # 실제 매매 가드(source)
    shutil.copy(ROOT / "scripts/vultr/backup-age.sh", seed / "scripts/vultr/backup-age.sh")   # 끝 요약의 S3 백업 나이(QA-199)
    shutil.copy(ROOT / "scripts/vultr/reboot-check.sh", seed / "scripts/vultr/reboot-check.sh")   # 끝 요약의 재부팅 필요 여부
    for name in ("disk-check.sh", "notify-common.sh", "pkg-state.sh"):                            # 끝 요약의 디스크·inode 사용률
        shutil.copy(ROOT / "scripts/vultr" / name, seed / "scripts/vultr" / name)
    shutil.copy(ROOT / "scripts/vultr/inventory.sh", seed / "scripts/vultr/inventory.sh")         # 끝의 버전 목록(ADR 0046)
    shutil.copy(ROOT / "scripts/vultr/browser-check.sh", seed / "scripts/vultr/browser-check.sh")  # 끝의 실제 Chrome 확인(ADR 0026)
    for name in ("db-backup.sh", "db-common.sh"):   # 배포 전 덤프(QA-200)가 부르는 것
        shutil.copy(ROOT / "scripts" / name, seed / "scripts" / name)
    (seed / "deploy/vultr").mkdir(parents=True)
    shutil.copy(ROOT / "deploy/vultr/Caddyfile", seed / "deploy/vultr/Caddyfile")
    (seed / "README.md").write_text("readme\n", encoding="utf-8")
    tools._git(seed, "add", ".")
    tools._git(seed, "commit", "-q", "-m", "seed")
    tools._git(seed, "push", "-q", "origin", "main")
    here.parent.mkdir(parents=True)
    tools._git(tmp_path, "clone", "-q", "-b", "main", str(origin), str(here))
    (here / ".env").write_text(f"OWNER_EMAIL=owner@example.invalid\nAPP_PASSWORD={SECRET}\n"
                               "COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nAWS_BACKUP_BUCKET=b\n"
                               "PUBLIC_ORIGIN=https://my-macro-app.example.ts.net\n", encoding="utf-8")
    return here, seed


def _deploy(server, fakes, **extra: str) -> subprocess.CompletedProcess:
    here, _ = server
    return tools._run(here / "scripts/vultr/deploy.sh", here, tools._env(fakes, **extra))


def test_deploy는_gate_없이_하나씩_빌드하고_Vultr_덧붙임으로_기동한_뒤_스키마를_적용한다(server, fakes):
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    builds = [c for c in calls if c.startswith("compose build")]
    assert [_OS_BUILD.fullmatch(b).group(1) for b in builds[:3]] == ["backend", "frontend", "collector"] \
        and len(builds) == 5 and _CHROME_BUILD.fullmatch(builds[3]) and _OS_BUILD.fullmatch(builds[4]).group(1) == "caddy", \
        ("4 GB — 서비스를 하나씩, gate는 Vultr에 없음(ADR 0023), browser는 차단 통과 수집 계층의 브라우저 컨테이너(ADR 0026 — "
         "Chrome을 주에 한 번 새로 받게 ISO 주를 빌드 인자로, QA-1004), 이미지 안 OS 패키지 층도 주에 한 번(ADR 0053), "
         "caddy는 공식 이미지 위에 그 층 하나(ADR 0053 기록 2026-12-16)")
    assert "compose pull --quiet postgres" in calls and not [c for c in calls if c.startswith("compose pull") and "caddy" in c], \
        "받기만 하는 이미지는 postgres 하나 — caddy는 빌드(--pull이 기반 이미지를 다시 봄)"
    assert not any(c.startswith("curl ") for c in tools._calls(fakes)), "CloudFront 대역을 받지 않습니다(공개 주소 없음)"
    assert not (server[0] / "deploy/vultr/trusted_proxies.caddy").exists()
    up = calls.index("compose up -d --no-build --wait --wait-timeout 300")
    assert up > calls.index(builds[-1])
    schema = [i for i, c in enumerate(calls) if " exec -T collector " in f" {c} " and "init_schema" in c]
    assert len(schema) == 1 and schema[0] > up, "up -d 뒤 스키마 적용(QA-016)"
    assert calls.index("compose up -d --no-deps --force-recreate --wait --wait-timeout 60 caddy") > schema[0]
    head = tools._git(server[0], "rev-parse", "--short", "HEAD")
    for line in tools._calls(fakes):
        if line.startswith("logger -t my-macro-inventory "):
            continue                                         # 끝의 버전 목록(ADR 0046)이 syslog에 남기는 건수 한 줄
        assert f"COMPOSE_FILE=docker-compose.yml:compose.vultr.yml APP_VERSION=main@{head}" in line, line
    assert "정기 작업 켜짐" in result.stdout and "주의" not in result.stdout
    inventory = [i for i, c in enumerate(calls) if "python -m app.inventory" in c]
    assert len(inventory) == 1 and inventory[0] > calls.index("compose up -d --no-deps --force-recreate --wait --wait-timeout 60 caddy")
    assert "  버전 목록: " in result.stdout, "배포 출력에 버전 목록 건수 한 줄(ADR 0046)"
    assert SECRET not in result.stdout + result.stderr, "서버 .env의 값을 찍지 않습니다"


_CHROME_BUILD = re.compile(r"compose build --pull --build-arg CHROME_REFRESH=(\d{4}-W\d{2}) --build-arg OS_PKG_REFRESH=(\S+) browser")
_OS_BUILD = re.compile(r"compose build --pull --build-arg OS_PKG_REFRESH=(?:\S+) (backend|frontend|collector|caddy)")


def test_QA_1004_브라우저_이미지의_Chrome_층은_빌드_인자가_바뀌면_다시_받는다():
    """Chrome 설치 층 앞의 ARG를 그 RUN이 참조해야 값이 바뀔 때 층 캐시가 깨진다(--pull은 FROM 이미지만 다시 봄)."""
    lines = (ROOT / "collector/sidecar/Dockerfile").read_text(encoding="utf-8").splitlines()
    arg = next((i for i, line in enumerate(lines) if re.fullmatch(r"ARG CHROME_REFRESH=?", line.strip())), None)
    install = next(i for i, line in enumerate(lines) if "patchright install" in line and not line.lstrip().startswith("#"))
    assert arg is not None, "Dockerfile에 ARG CHROME_REFRESH가 없음"
    start = max(i for i in range(install + 1) if lines[i].startswith("RUN "))
    run = " ".join(lines[start:install + 1])
    assert arg < start, "ARG는 Chrome 설치 RUN보다 앞"
    assert not [line for line in lines[arg + 1:start] if line.startswith(("RUN ", "COPY ", "FROM "))], "ARG 바로 다음 층이 Chrome 설치"
    assert "${CHROME_REFRESH}" in run, "RUN이 값을 참조해야 캐시 열쇠에 들어감"
    pip = next(i for i, line in enumerate(lines) if line.startswith("RUN pip install"))
    assert pip < arg, "pip 층은 그 앞 — Chrome만 다시 받음"


def test_QA_1004_deploy는_browser_빌드에_ISO_주를_넘겨_주에_한_번_Chrome을_새로_받고_주기_값을_알린다(server, fakes):
    week = {datetime.now(timezone.utc).strftime("%G-W%V")}
    result = _deploy(server, fakes)
    week.add(datetime.now(timezone.utc).strftime("%G-W%V"))             # 주가 바뀌는 순간에 돌아도 둘 중 하나
    assert result.returncode == 0, result.stderr
    builds = [c for c in _docker_calls(fakes) if c.startswith("compose build")]
    assert not any("CHROME_REFRESH" in b for b in builds[:3] + builds[4:]), "다른 이미지에는 Chrome 인자를 넘기지 않음"
    assert len(builds) == 5 and _CHROME_BUILD.fullmatch(builds[3]), builds
    assert _CHROME_BUILD.fullmatch(builds[3]).group(1) in week
    assert any(f"Chrome 새로 받기 주기 값 {w}" in result.stdout for w in week), "끝 요약에 주기 값 한 줄(Chrome 판은 찍지 않음 — ADR 0046)"


# --------------------------------------------------------------------------- deploy.sh — 주간 유지보수가 쓰는 길(ADR 0053)
def test_ADR0053_deploy는_다섯_이미지의_OS_패키지_층에_ISO_주를_넘기고_주기_값을_알린다(server, fakes):
    week = {datetime.now(timezone.utc).strftime("%G-W%V")}
    result = _deploy(server, fakes)
    week.add(datetime.now(timezone.utc).strftime("%G-W%V"))
    assert result.returncode == 0, result.stderr
    builds = [c for c in _docker_calls(fakes) if c.startswith("compose build")]
    values = [b.split("OS_PKG_REFRESH=")[1].split()[0] for b in builds]
    assert len(builds) == 5 and len(set(values)) == 1 and values[0] in week, builds
    assert f"이미지 OS 패키지: 새로 받기 주기 값 {values[0]}" in result.stdout


def test_ADR0053_deploy는_OS_PKG_REFRESH가_있으면_그_값을_넘기고_모양이_틀리면_빌드하지_않는다(server, fakes):
    result = _deploy(server, fakes, OS_PKG_REFRESH="2026-12-05")
    assert result.returncode == 0, result.stderr
    builds = [c for c in _docker_calls(fakes) if c.startswith("compose build")]
    assert len(builds) == 5 and all("--build-arg OS_PKG_REFRESH=2026-12-05 " in b for b in builds), builds
    fakes[1].write_text("", encoding="utf-8")
    bad = _deploy(server, fakes, OS_PKG_REFRESH="x y;rm")
    assert bad.returncode != 0 and "OS_PKG_REFRESH" in bad.stderr
    assert not [c for c in _docker_calls(fakes) if c.startswith(("compose build", "compose up"))]


def test_ADR0053_deploy_no_fetch는_코드를_받지_않고_서버_폴더의_판_그대로_빌드한다(server, fakes):
    here, seed = server
    head, remote = tools._git(here, "rev-parse", "HEAD"), tools._git(here, "rev-parse", "origin/main")
    (seed / "README.md").write_text("new main — 날짜를 정해 배포하기로 한 변경\n", encoding="utf-8")
    tools._git(seed, "commit", "-qam", "dated change")
    tools._git(seed, "push", "-q", "origin", "main")

    result = tools._run_args(here / "scripts/vultr/deploy.sh", ["--no-fetch"], here, tools._env(fakes))

    assert result.returncode == 0, result.stderr
    assert tools._git(here, "rev-parse", "HEAD") == head, "병합하지 않음"
    assert tools._git(here, "rev-parse", "origin/main") == remote, "fetch도 하지 않음"
    assert "코드를 받습니다" not in result.stdout and "코드를 받지 않습니다(--no-fetch" in result.stdout
    assert len([c for c in _docker_calls(fakes) if c.startswith("compose build")]) == 5
    short = tools._git(here, "rev-parse", "--short", "HEAD")
    assert all(f"APP_VERSION=main@{short}" in line for line in tools._calls(fakes) if not line.startswith("logger ")), \
        "버전은 서버 폴더의 판"
    assert (here / "backups/.last-deploy-ok").read_text(encoding="utf-8").split()[2] == head, "끝까지 배포한 커밋을 남김"


def test_ADR0053_deploy_no_fetch는_서버에서_고친_파일이_있거나_main이_아니면_빌드하지_않는다(server, fakes):
    here, _ = server
    (here / "README.md").write_text("서버에서 고침\n", encoding="utf-8")
    result = tools._run_args(here / "scripts/vultr/deploy.sh", ["--no-fetch"], here, tools._env(fakes))
    assert result.returncode != 0 and "서버에서 고친 파일" in result.stderr
    tools._git(here, "checkout", "-q", "--", "README.md")
    tools._git(here, "checkout", "-q", "--detach")
    result = tools._run_args(here / "scripts/vultr/deploy.sh", ["--no-fetch"], here, tools._env(fakes))
    assert result.returncode != 0 and "main이 아닙니다" in result.stderr
    assert not [c for c in _docker_calls(fakes) if c.startswith(("compose build", "compose up"))]


def test_ADR0053_deploy는_모르는_인자면_아무것도_하지_않는다(server, fakes):
    here, _ = server
    result = tools._run_args(here / "scripts/vultr/deploy.sh", ["--nofetch"], here, tools._env(fakes))
    assert result.returncode != 0 and "--no-fetch" in result.stderr
    assert _docker_calls(fakes) == []


def test_ADR0053_deploy는_다른_배포나_주간_유지보수가_잠금을_쥐고_있으면_멈춘다(server, fakes):
    import fcntl

    here, _ = server
    (here / "backups").mkdir()
    with (here / "backups/.deploy.lock").open("a") as held:
        fcntl.flock(held, fcntl.LOCK_EX | fcntl.LOCK_NB)
        result = _deploy(server, fakes)
        assert result.returncode != 0 and "돌고 있습니다" in result.stderr
        assert _docker_calls(fakes) == [], "가드 질의·빌드·기동 모두 없음"
        held_by_parent = _deploy(server, fakes, DEPLOY_LOCK_HELD="1")
        assert held_by_parent.returncode == 0, "잠금을 쥔 부모(maintenance.sh·새 판으로 다시 도는 판)가 부를 때는 다시 잡지 않음"


def test_ADR0053_deploy는_끝나지_않은_배포를_끝까지_배포한_기록으로_남기지_않는다(server, fakes):
    here, _ = server
    result = _deploy(server, fakes, FAKE_DOCKER_FAIL="--wait-timeout 300")
    assert result.returncode != 0
    assert not (here / "backups/.last-deploy-ok").exists()


@pytest.mark.parametrize("line", ["FRONTEND_PORT=3002", "LOCAL_NO_LOGIN=true", "PUBLIC_URL=http://x",
                                  "AWS_INSTANCE_ID=i-0123456789abcdef0", "ORIGIN_SECRET=origin-secret-value",
                                  "GATE_CODES=me:scrypt-hash-value", "GATE_SECRET=gate-secret-value",
                                  "VULTR_API_KEY=vultr-api-key-value", "VULTR_SERVER_IP=192.0.2.10",
                                  "TAILSCALE_AUTH_KEY=tskey-auth-value", "TAILNET_DOMAIN=tailnet-value.ts.net",
                                  "export VULTR_INSTANCE_ID=instance-id-value"])
def test_deploy는_서버_env에_적지_않는_이름이_있으면_이름만_알리고_멈춘다(server, fakes, line):
    here, _ = server
    with (here / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write(line + "\n")
    result = _deploy(server, fakes)
    name, value = line.removeprefix("export ").split("=", 1)
    assert result.returncode != 0
    assert name in result.stderr
    assert value not in result.stdout + result.stderr and SECRET not in result.stdout + result.stderr
    assert _docker_calls(fakes) == []


def test_deploy는_적지_않는_이름이_여럿이면_모두_한_번에_알린다(server, fakes):
    here, _ = server
    with (here / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write("VULTR_API_KEY=a\nVULTR_SERVER_IP=b\nTAILSCALE_AUTH_KEY=c\nDATABASE_PORT=5434\n")
    result = _deploy(server, fakes)
    assert result.returncode != 0
    for name in ("VULTR_API_KEY", "VULTR_SERVER_IP", "TAILSCALE_AUTH_KEY", "DATABASE_PORT"):
        assert name in result.stderr


@pytest.mark.parametrize("line", ["PAPER_ENABLED=true", "PAPER_ENABLED=", None])
def test_deploy는_PAPER_ENABLED_false가_없으면_막지_않고_정기_작업_켜짐만_알린다(server, fakes, line):
    here, _ = server
    if line is not None:
        with (here / ".env").open("a", encoding="utf-8") as env_file:
            env_file.write(line + "\n")
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert "정기 작업 켜짐" in result.stdout and "주의" not in result.stdout, "운영본(ADR 0023)에서는 켜짐이 정상(QA-194)"


def test_QA194_deploy는_PAPER_ENABLED_false면_운영본의_정기_작업이_꺼진_채_뜬다고_주의를_알린다(server, fakes):
    here, _ = server
    env = (here / ".env").read_text(encoding="utf-8").replace("PAPER_ENABLED=false\n", "") + "PAPER_ENABLED=false\n"
    (here / ".env").write_text(env, encoding="utf-8")
    result = _deploy(server, fakes)
    assert result.returncode == 0, "막지는 않음 — 정비 때 일부러 끌 수 있음"
    lines = result.stdout.splitlines()
    warned = [i for i, line in enumerate(lines) if line.startswith("주의") and "꺼진 채" in line]
    assert warned, "운영본(ADR 0023)에서는 정기 작업(리스크 점검·결정·체결)이 멈춘 상태 — '참고'가 아니라 '주의'"
    done = next(i for i, line in enumerate(lines) if "배포했습니다" in line)
    assert warned[-1] > done, "빌드 출력에 묻히지 않게 끝 요약에도 다시"


def test_QA194_deploy는_PAPER_ENABLED_false가_없으면_주의_없이_켜짐만_알리고_AWS를_말하지_않는다(server, fakes):
    here, _ = server
    env = (here / ".env").read_text(encoding="utf-8").replace("PAPER_ENABLED=false\n", "")
    (here / ".env").write_text(env, encoding="utf-8")
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert "주의" not in result.stdout, "컷오버(2026-11-03) 뒤에는 이것이 정상 — 배포마다 주의가 나오면 무시하는 습관이 듦"
    assert "AWS" not in result.stdout and "컷오버" not in result.stdout, "AWS 서버는 2026-11-03에 지웠음"
    assert any(line.startswith("참고") and "정기 작업 켜짐" in line for line in result.stdout.splitlines())


def test_deploy는_폴더_이름이_다르면_멈춘다(server, fakes):
    here, _ = server
    moved = here.with_name("My_macro_dashboard_v2-copy")
    here.rename(moved)
    result = tools._run(moved / "scripts/vultr/deploy.sh", moved, tools._env(fakes))
    assert result.returncode != 0
    assert "My_macro_dashboard_v2" in result.stderr
    assert _docker_calls(fakes) == []


def test_deploy는_받은_main에_Caddyfile이_없으면_기동하지_않는다(server, fakes):
    _, seed = server
    tools._git(seed, "mv", "deploy/vultr/Caddyfile", "deploy/vultr/Caddyfile.new")
    tools._git(seed, "commit", "-q", "-m", "rename caddyfile")
    tools._git(seed, "push", "-q", "origin", "main")
    result = _deploy(server, fakes)
    assert result.returncode != 0
    assert "deploy/vultr/Caddyfile" in result.stderr
    calls = _docker_calls(fakes)
    assert len(calls) == 1 and calls[0].startswith("compose exec -T postgres sh -c psql "), \
        "받기 전 실제 매매 가드의 상태 질의(읽기 — QA-1015)뿐, 빌드·덤프·기동은 없음"


def test_QA145_deploy는_받은_main의_deploy_sh가_바뀌었으면_새_판으로_다시_돈다(server, fakes):
    _, seed = server
    script = seed / "scripts/vultr/deploy.sh"
    script.write_text(script.read_text(encoding="utf-8").replace(
        'echo "코드를 받습니다(main)…"', 'echo "새 판 deploy.sh"\necho "코드를 받습니다(main)…"', 1), encoding="utf-8")
    tools._git(seed, "commit", "-qam", "new deploy.sh")
    tools._git(seed, "push", "-q", "origin", "main")
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert "새 판 deploy.sh" in result.stdout
    assert result.stdout.count("코드를 받습니다") == 2, "옛 판이 받은 뒤 새 판으로 한 번만 다시 돈다(되풀이 없음)"
    assert len([c for c in _docker_calls(fakes) if c.startswith("compose build")]) == 5, "빌드는 새 판에서 한 번만"


def test_QA145_deploy는_받은_main의_가드_파일만_바뀌어도_새_판으로_다시_돈다(server, fakes):
    """가드는 deploy.sh가 받기 전에 source한 파일이라(2026-11-28에 옮김) 받은 판에서 바뀌면 옛 함수로 빌드·기동하지 않게 다시 돈다."""
    _, seed = server
    guard = seed / "scripts/vultr/realtrade-guard.sh"
    guard.write_text(guard.read_text(encoding="utf-8") + '\necho "새 판 가드"\n', encoding="utf-8")
    tools._git(seed, "commit", "-qam", "new guard")
    tools._git(seed, "push", "-q", "origin", "main")
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert "새 판 가드" in result.stdout
    assert result.stdout.count("코드를 받습니다") == 2, "옛 판이 받은 뒤 새 판으로 한 번만 다시 돈다"
    assert len([c for c in _docker_calls(fakes) if c.startswith("compose build")]) == 5


def test_QA118_deploy의_스키마_적용이_10번_모두_실패하면_알리고_0이_아닌_값으로_끝난다(server, fakes):
    result = _deploy(server, fakes, FAKE_EXEC_RC="1")
    assert result.returncode != 0
    assert len([c for c in _docker_calls(fakes) if "init_schema" in c]) == 10
    assert "스키마" in result.stderr
    assert not any("prune" in c for c in _docker_calls(fakes)), "실패한 배포는 거기서 멈춤"


def test_QA373_deploy는_스키마_적용이_실패하면_마지막_시도의_원인을_보여_준다(server, fakes):
    result = _deploy(server, fakes, FAKE_EXEC_RC="1", FAKE_EXEC_ERROR="psycopg.errors.Fake: V99 적용 실패(시험)")
    assert result.returncode != 0
    assert result.stderr.count("psycopg.errors.Fake: V99 적용 실패(시험)") == 1, f"원인은 마지막 시도의 것 한 번만: {result.stderr}"
    assert "스키마를 적용하지 못했습니다" in result.stderr


UP = "compose up -d --no-build --wait --wait-timeout 300"
CADDY = "compose up -d --no-deps --force-recreate --wait --wait-timeout 60 caddy"


def test_QA369_deploy는_기동_확인이_실패해도_스키마_적용과_앞단_재생성을_마친_뒤_실패로_끝난다(server, fakes):
    """
    여섯 서비스 중 하나라도 5분 안에 건강해지지 못하면 `up --wait`가 0이 아닌 값으로 끝납니다. 백엔드와 스키마만 바뀐 배포였다면 새 백엔드는
    떠 있는데 새 표가 없어 모의 매매 정기 작업이 '준비 중'으로 쉬고, 다시 돌려도 같은 줄에서 멈췄습니다.
    """
    result = _deploy(server, fakes, FAKE_DOCKER_FAIL="--wait-timeout 300")      # 그 줄만 실패(postgres 120·caddy 60은 그대로)

    calls = _docker_calls(fakes)
    schema = [i for i, c in enumerate(calls) if " exec -T collector " in f" {c} " and "init_schema" in c]
    assert schema and schema[0] > calls.index(UP), "기동 확인이 실패해도 스키마는 적용합니다"
    assert CADDY in calls and calls.index(CADDY) > schema[0], "앞단 재생성도 마칩니다"
    assert result.returncode != 0, "기동 확인의 실패는 끝까지 실패로 남습니다"
    assert "기동 확인" in result.stderr and "스키마" in result.stderr, result.stderr
    assert any(c.startswith("compose ps") for c in calls), "어느 서비스가 건강하지 않은지 보입니다"
    assert not any("prune" in c for c in calls), "실패한 배포는 이미지 정리를 하지 않습니다(QA-118)"
    assert "배포했습니다" not in result.stdout, "성공 문구는 성공 때만(QA-194)"


def test_QA369_deploy는_앞단_재생성이_실패하면_알리고_실패로_끝난다(server, fakes):
    result = _deploy(server, fakes, FAKE_DOCKER_FAIL="--wait-timeout 60 caddy")

    calls = _docker_calls(fakes)
    assert result.returncode != 0
    assert "앞단" in result.stderr, result.stderr
    assert not any("prune" in c for c in calls) and "배포했습니다" not in result.stdout


# --------------------------------------------------------------------------- 배포 끝 정리(QA-1034)
@pytest.mark.parametrize("fail", ["image prune", "builder prune"], ids=["매달린_이미지", "빌드_캐시"])
def test_QA_1034_deploy는_끝_정리가_실패해도_배포를_실패로_끝내지_않고_경고만_찍는다(server, fakes, fail):
    """
    정리는 컨테이너가 새로 뜨고 스키마·앞단까지 끝난 뒤의 뒷일입니다. 그 명령이 실패했다고(디스크 IO 오류·dockerd가 받지 않는 옵션 등)
    0이 아닌 값으로 끝나면 배포는 됐는데 실패로 보이고, 끝 요약(S3 백업 나이·재부팅 필요·버전 목록)도 빠집니다.
    """
    result = _deploy(server, fakes, FAKE_DOCKER_FAIL=fail)      # 그 정리 명령만 실패

    assert result.returncode == 0, result.stderr
    assert "✓ 배포했습니다" in result.stdout, "컨테이너는 이미 새로 떴습니다 — 성공 문구와 끝 요약이 그대로 나와야 합니다"
    assert "마지막 S3 백업" in result.stdout and "  버전 목록: " in result.stdout
    warned = [line for line in result.stderr.splitlines() if line.startswith("경고:") and "정리" in line]
    assert len(warned) == 1, result.stderr


# --------------------------------------------------------------------------- 새 browser 이미지의 실제 Chrome 확인(ADR 0026 덧붙임 2026-12-27)
_BROWSER_CHECK = "run --rm --name my-macro-browser-check "


def test_deploy는_새_browser_이미지로_실제_Chrome_확인을_기동_뒤에_돌린다(server, fakes):
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    checks = [i for i, c in enumerate(calls) if c.startswith(_BROWSER_CHECK)]
    assert len(checks) == 1 and checks[0] > calls.index(CADDY), "컨테이너가 다 뜬 뒤 한 번 — 확인하느라 화면이 늦게 뜨지 않게"
    assert result.stdout.index("✓ 배포했습니다") < result.stdout.index("✓ 브라우저 이미지의 실제 Chrome 확인 2개 통과")
    assert "경고: 브라우저" not in result.stdout + result.stderr

    again = _deploy(server, fakes)                       # 이미지가 그대로인 다음 배포
    assert again.returncode == 0 and "이미 통과한 이미지입니다" in again.stdout
    assert len([c for c in _docker_calls(fakes) if c.startswith(_BROWSER_CHECK)]) == 1

    _deploy(server, fakes, FAKE_BROWSER_IMAGE_ID="sha256:fake2")      # 새로 만들어진 이미지
    assert len([c for c in _docker_calls(fakes) if c.startswith(_BROWSER_CHECK)]) == 2


@pytest.mark.parametrize("extra, said", [
    ({"FAKE_SELFCHECK_RC": "1", "FAKE_SELFCHECK_OUT": "✓ 0. 드라이버\\n✗ 5. UDP가 나가지 않음 — UDP가 받음\\n결과: 실패 1건"},
     "경고: 브라우저 이미지의 실제 Chrome 확인 실패 — 1건"),
    ({"FAKE_BROWSER_IMAGE_ID": ""}, "경고: 브라우저 이미지를 확인하지 못했습니다 — browser 이미지를 찾지 못함"),
], ids=["실패", "확인하지_못함"])
def test_deploy는_실제_Chrome_확인이_실패해도_배포를_성공으로_끝내고_경고한다(server, fakes, extra, said):
    result = _deploy(server, fakes, **extra)

    assert result.returncode == 0, result.stderr
    assert "✓ 배포했습니다" in result.stdout and said in result.stdout
    assert "  버전 목록: " in result.stdout, "끝 요약은 그대로 나옵니다"
    assert (server[0] / "backups/.last-deploy-ok").exists(), "끝까지 배포한 기록도 그대로 — 주간 유지보수가 건너뛰지 않게"


SIZE_PRUNE = "builder prune -f --max-used-space"
AGE_PRUNE = "builder prune -f --filter until=168h"


def test_deploy는_성공하면_매달린_이미지를_지우고_빌드_캐시를_크기_상한까지_줄인다(server, fakes):
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    prunes = [c for c in calls if "prune" in c]
    assert prunes == ["image prune -f", f"{SIZE_PRUNE} 15GB"], "기본 상한 15GB — 나이 기준은 크기 상한 정리가 실패했을 때만"
    assert calls.index(prunes[0]) > calls.index(CADDY), "정리는 기동·스키마·앞단이 끝난 뒤"
    assert "경고" not in result.stderr


@pytest.mark.parametrize("where", ["환경변수", "env_파일", "env_파일_따옴표"])
def test_deploy의_빌드_캐시_상한은_BUILD_CACHE_MAX를_따른다(server, fakes, where):
    extra = {}
    if where == "환경변수":
        extra["BUILD_CACHE_MAX"] = "25GB"
    else:
        with (server[0] / ".env").open("a", encoding="utf-8") as env_file:
            env_file.write('BUILD_CACHE_MAX="25GB"   # 캐시 상한\n' if where.endswith("따옴표") else "BUILD_CACHE_MAX=25GB\n")
    result = _deploy(server, fakes, **extra)
    assert result.returncode == 0, result.stderr
    assert [c for c in _docker_calls(fakes) if "builder prune" in c] == [f"{SIZE_PRUNE} 25GB"]


def test_deploy의_빌드_캐시_상한은_환경변수가_env_파일보다_먼저다(server, fakes):
    with (server[0] / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write("BUILD_CACHE_MAX=25GB\n")
    assert _deploy(server, fakes, BUILD_CACHE_MAX="10GB").returncode == 0
    assert [c for c in _docker_calls(fakes) if "builder prune" in c] == [f"{SIZE_PRUNE} 10GB"]


@pytest.mark.parametrize("value", ["많이", "15 GB", "-f", "15GB --all", "$(id)"])
def test_deploy는_BUILD_CACHE_MAX의_모양이_틀리면_알리고_기본_상한을_쓴다(server, fakes, value):
    result = _deploy(server, fakes, BUILD_CACHE_MAX=value)
    assert result.returncode == 0, result.stderr
    assert [c for c in _docker_calls(fakes) if "builder prune" in c] == [f"{SIZE_PRUNE} 15GB"]
    assert any(line.startswith("경고: BUILD_CACHE_MAX") for line in result.stderr.splitlines())


def test_deploy는_크기_상한_정리가_실패하면_나이_기준으로_물러나고_배포는_성공으로_끝난다(server, fakes):
    """서버 dockerd가 --max-used-space를 받지 않는 판이어도(로컬 29.9.3의 도움말로만 확인) 정리가 통째로 빠지지 않습니다."""
    result = _deploy(server, fakes, FAKE_DOCKER_FAIL="--max-used-space")

    assert result.returncode == 0, result.stderr
    assert "✓ 배포했습니다" in result.stdout
    prunes = [c for c in _docker_calls(fakes) if "builder prune" in c]
    assert prunes == [f"{SIZE_PRUNE} 15GB", AGE_PRUNE]
    warned = [line for line in result.stderr.splitlines() if line.startswith("경고:")]
    assert len(warned) == 1 and "나이 기준" in warned[0] and "--max-used-space 15GB" in warned[0], result.stderr


def _dump_calls(calls: list[str]) -> list[int]:
    return [i for i, c in enumerate(calls) if c.startswith("compose exec -T postgres pg_dump")]


def test_QA200_deploy는_빌드_뒤_기동_전에_배포_전_덤프를_따로_이름_붙여_남긴다(server, fakes):
    here, _ = server
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    dumps = _dump_calls(calls)
    assert len(dumps) == 1, "배포마다 한 번"
    collector_build = next(i for i, c in enumerate(calls) if c.startswith("compose build") and c.endswith(" collector"))
    assert collector_build < dumps[0] < calls.index(UP), \
        "빌드가 성공한 뒤, 수집기가 기동하며 마이그레이션을 적용하기(up) 전"
    saved = sorted(p.name for p in (here / "backups").glob("*.sql"))
    assert len(saved) == 1 and saved[0].startswith("pre-deploy-"), \
        f"정기 백업(macrodash-…)·복원 전 백업과 섞이지 않는 접두어 — {saved}"


def test_QA200_deploy는_배포_전_덤프가_실패하면_기동하지_않고_0이_아닌_값으로_끝난다(server, fakes):
    here, _ = server
    result = _deploy(server, fakes, FAKE_PG_DUMP_RC="1")
    assert result.returncode != 0
    assert "배포 전" in result.stderr
    assert not any(c.startswith("compose up") for c in _docker_calls(fakes)), "되돌릴 시점 없이 기동하지 않음"
    left = sorted(p.name for p in (here / "backups").glob("*")) if (here / "backups").exists() else []
    left = [name for name in left if name != ".deploy.lock"]          # 겹쳐 돌지 않게 하는 잠금 파일(ADR 0053)은 덤프가 아님
    assert left == [], f"반쯤 쓴 덤프(.partial)를 남기지 않음 — {left}"


def test_QA200_deploy는_postgres가_떠_있지_않으면_postgres만_먼저_띄워_덤프한다(server, fakes):
    result = _deploy(server, fakes, FAKE_PG_DOWN="1")
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    start = calls.index("compose up -d --no-build --wait --wait-timeout 120 postgres")
    dumps = _dump_calls(calls)
    assert len(dumps) == 1 and start < dumps[0] < calls.index(UP), "새 서버의 첫 배포·손으로 down한 뒤에도 막히지 않음"


def test_QA200_deploy는_postgres가_떠_있으면_덤프_전에_컨테이너를_건드리지_않는다(server, fakes):
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    calls = _docker_calls(fakes)
    before = calls[:_dump_calls(calls)[0]]
    assert not any(c.startswith(("compose up", "compose stop", "compose down", "compose restart")) for c in before), \
        "평소에는 돌던 DB를 그대로 뜸 — 컨테이너를 바꾸기 전 상태"


# 실제 매매 가드(ADR 0028) — 가짜 docker는 postgres 안의 psql 질의(켜진 시장 수)에 FAKE_RT_OUT을 찍고(FAKE_RT_RC가 0이 아니면 실패),
# 가짜 date는 '+%u %H%M'(요일·KST 시각)에 FAKE_KST_NOW를 찍습니다(FAKE_KST_LATER가 있으면 FAKE_KST_LATER_FROM번째(기본 3 — 받기 전·빌드 전
# 가드 다음, QA-1015) 물음부터 그 값 — 빌드 중에 창에 들어옴. 2면 코드를 받는 사이에 들어옴).
# 그 밖의 date 호출(백업 파일 이름 등)은 진짜 date로 넘깁니다.
_RT_DOCKER = tools._FAKE_DOCKER.replace(
    '    *" exec -T postgres true "*)',
    '    *" exec -T postgres sh -c psql "*) [ "${FAKE_RT_RC:-0}" = 0 ] || exit 1; printf "%s\\n" "${FAKE_RT_OUT:-}"; exit 0 ;;\n'
    '    *" exec -T postgres true "*)', 1)
_REAL_DATE = shutil.which("date") or "/usr/bin/date"
_FAKE_DATE = ('#!/usr/bin/env bash\n'
              'if [ "$1" = "+%u %H%M" ]; then\n'
              '  echo x >> "$FAKE_LOG.date"\n'
              '  if [ -n "${FAKE_KST_LATER:-}" ] && [ "$(wc -l < "$FAKE_LOG.date")" -ge "${FAKE_KST_LATER_FROM:-3}" ]; then\n'
              '    echo "$FAKE_KST_LATER"; else echo "$FAKE_KST_NOW"; fi\n'
              f'else exec {_REAL_DATE} "$@"; fi\n')


@pytest.fixture()
def rt_fakes(fakes):
    """실제 매매 상태와 KST 시각을 흉내 내는 가짜 docker·date를 같은 가짜 폴더에 둡니다."""
    assert _RT_DOCKER != tools._FAKE_DOCKER, "가짜 docker의 postgres 갈래 모양이 바뀜 — 이 시험의 덧붙임을 고치세요"
    bin_dir, _ = fakes
    tools._write_exec(bin_dir / "docker", _RT_DOCKER)
    tools._write_exec(bin_dir / "date", _FAKE_DATE)
    return fakes


def _builds(calls: list[str]) -> list[str]:
    return [c for c in calls if c.startswith("compose build")]


# 창은 정규장 전체(08:45~15:35 — 개장 10분 뒤 맞추기·장중 스탑 매도, ADR 0033).
@pytest.mark.parametrize("now", ["3 0850", "1 0845", "1 0935", "5 1520", "2 1515", "4 1535", "2 0936", "3 1200", "4 1400", "3 1514"])
def test_deploy는_실제_매매가_켜져_있고_한국_거래_창이면_빌드_전에_멈춘다(server, rt_fakes, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT="1")
    assert result.returncode != 0
    assert "거래 창" in result.stderr and "REALTRADE_DEPLOY_OK=1" in result.stderr
    calls = _docker_calls(rt_fakes)
    assert _builds(calls) == [] and not any(c.startswith("compose up") for c in calls), "돌던 컨테이너 그대로"
    assert _dump_calls(calls) == []


def test_QA_1015_deploy는_거래_창이면_코드를_받기_전에_멈춰_서버_폴더가_옛_main_그대로다(server, rt_fakes):
    """가드보다 먼저 받으면 컨테이너는 옛 이미지인데 서버 폴더(수집기가 bind mount로 보는 db/migrations)만 새 main이 된다."""
    here, seed = server
    (seed / "db/migrations").mkdir(parents=True)
    (seed / "db/migrations/V999__fake.sql").write_text("-- fake\n", encoding="utf-8")
    tools._git(seed, "add", ".")
    tools._git(seed, "commit", "-q", "-m", "new migration")
    tools._git(seed, "push", "-q", "origin", "main")
    before = tools._git(here, "rev-parse", "HEAD")
    remote_before = tools._git(here, "rev-parse", "origin/main")

    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 1000", FAKE_RT_OUT="1")

    assert result.returncode != 0
    assert tools._git(here, "rev-parse", "HEAD") == before, "병합하지 않음 — 서버 폴더는 돌고 있는 판 그대로"
    assert tools._git(here, "rev-parse", "origin/main") == remote_before, "fetch도 하지 않음"
    assert not (here / "db/migrations/V999__fake.sql").exists(), "옛 수집기가 다시 뜨며 적용할 새 마이그레이션이 폴더에 없음"
    assert "코드를 받기 전에 멈췄습니다" in result.stderr and "REALTRADE_DEPLOY_OK=1" in result.stderr
    assert "코드를 받습니다" not in result.stdout
    assert _builds(_docker_calls(rt_fakes)) == []


def test_QA_1015_deploy는_코드를_받는_사이_거래_창에_들어오면_빌드_전에_멈춘다(server, rt_fakes):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0844", FAKE_KST_LATER="3 0845", FAKE_KST_LATER_FROM="2", FAKE_RT_OUT="1")
    assert result.returncode != 0
    assert "배포하지 않았습니다" in result.stderr and "코드를 받기 전에" not in result.stderr
    assert "코드를 받습니다" in result.stdout
    assert _builds(_docker_calls(rt_fakes)) == []


def test_QA_1015_deploy는_새_판으로_다시_돌_때_받기_전_가드를_되풀이하지_않는다(server, rt_fakes):
    _, seed = server
    script = seed / "scripts/vultr/deploy.sh"
    script.write_text(script.read_text(encoding="utf-8") + "\n# new\n", encoding="utf-8")
    tools._git(seed, "commit", "-qam", "new deploy.sh")
    tools._git(seed, "push", "-q", "origin", "main")
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0700", FAKE_RT_OUT="1")
    assert result.returncode == 0, result.stderr
    psql = [c for c in _docker_calls(rt_fakes) if c.startswith("compose exec -T postgres sh -c psql")]
    assert len(psql) == 3, "옛 판의 받기 전 가드 한 번 + 새 판의 빌드 전·기동 직전(새 판은 이미 받은 뒤라 받기 전 가드를 건너뜀)"


@pytest.mark.parametrize("now", ["1 0844", "2 1536", "3 0700", "5 1536", "6 0850", "7 1520", "3 2330"])
def test_deploy는_실제_매매가_켜져_있어도_한국_거래_창_밖이면_알리고_진행한다(server, rt_fakes, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT="1")
    assert result.returncode == 0, result.stderr
    assert UP in _docker_calls(rt_fakes)
    assert "참고: 실제 매매 켜짐(LIVE)" in result.stdout


@pytest.mark.parametrize("value,ok", [("1", True), ("yes", False), ("true", False), ("", False)])
def test_deploy는_거래_창_안이라도_REALTRADE_DEPLOY_OK가_정확히_1이면_경고하고_진행한다(server, rt_fakes, value, ok):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0850", FAKE_RT_OUT="1", REALTRADE_DEPLOY_OK=value)
    calls = _docker_calls(rt_fakes)
    if ok:
        assert result.returncode == 0, result.stderr
        assert "REALTRADE_DEPLOY_OK=1이라 계속합니다" in result.stdout
        assert UP in calls
    else:
        assert result.returncode != 0
        assert _builds(calls) == [] and UP not in calls


@pytest.mark.parametrize("out", ["0", "none"])
def test_deploy는_실제_매매가_꺼졌거나_표가_없으면_거래_창이어도_말없이_진행한다(server, rt_fakes, out):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0850", FAKE_RT_OUT=out)
    assert result.returncode == 0, result.stderr
    assert UP in _docker_calls(rt_fakes)
    assert "실제 매매" not in result.stdout + result.stderr


@pytest.mark.parametrize("extra", [{"FAKE_RT_RC": "1"}, {"FAKE_RT_OUT": ""}, {"FAKE_RT_OUT": "ERROR: x"}])
def test_deploy는_실제_매매_상태를_읽지_못하면_경고만_하고_진행한다(server, rt_fakes, extra):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0850", **{"FAKE_RT_OUT": "1", **extra})
    assert result.returncode == 0, result.stderr
    assert "경고: 실제 매매 상태(real_trade_config)를 읽지 못했습니다" in result.stdout
    assert UP in _docker_calls(rt_fakes)


def test_deploy는_빌드하는_동안_거래_창에_들어오면_기동_직전에_멈춘다(server, rt_fakes):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="3 0840", FAKE_KST_LATER="3 0850", FAKE_RT_OUT="1")
    assert result.returncode != 0
    assert "빌드하는 동안" in result.stderr
    calls = _docker_calls(rt_fakes)
    assert len(_builds(calls)) == 5 and len(_dump_calls(calls)) == 1, "빌드·배포 전 덤프까지는 함"
    assert not any(c.startswith("compose up") for c in calls), "돌던 컨테이너 그대로"


# RT2-COL-1: 장 시간이 바뀐 날(2026-11-19 수능 10:00~16:30 등)에는 같은 psql 호출이 켜진 시장 수 뒤에 모의 설정
# kr.calendar.openTimeOverrides의 오늘 값을 붙여 냅니다("1 10:00 16:30"). 창은 개장 −15분 ~ 마감 +5분(09:45~16:35 — 정규장 전체, ADR 0033),
# 그 설정을 읽지 못했거나 모양이 틀리면("1 bad" 등) 보수 합집합 창(평일 08:45~16:35)입니다.
@pytest.mark.parametrize("now", ["4 0955", "4 1005", "4 1625", "4 0945", "4 1035", "4 1615", "4 1635", "4 1300", "4 1530"])
def test_RT2_COL_1_deploy는_장_시간_변경일이면_옮긴_한국_거래_창에서_빌드_전에_멈춘다(server, rt_fakes, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT="1 10:00 16:30")
    assert result.returncode != 0, result.stdout
    assert "거래 창" in result.stderr and "REALTRADE_DEPLOY_OK=1" in result.stderr
    assert "09:45~16:35" in result.stderr, "옮긴 창을 알림"
    calls = _docker_calls(rt_fakes)
    assert _builds(calls) == [] and not any(c.startswith("compose up") for c in calls), "돌던 컨테이너 그대로"
    assert _dump_calls(calls) == []


@pytest.mark.parametrize("now", ["4 0850", "4 0920", "4 0944", "4 1636", "4 1700", "6 1005"])
def test_RT2_COL_1_deploy는_장_시간_변경일이면_고정_창_시각이어도_옮긴_창_밖이면_진행한다(server, rt_fakes, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT="1 10:00 16:30")
    assert result.returncode == 0, result.stderr
    assert UP in _docker_calls(rt_fakes)
    assert "참고: 실제 매매 켜짐(LIVE)" in result.stdout
    assert "읽지 못했습니다" not in result.stdout + result.stderr


@pytest.mark.parametrize("out", ["1 bad", "1 10:00", "1 25:00 16:30", "1 16:30 10:00", "1 10:00 16:30 x", "1 10:0 16:30", "1 ?"])
@pytest.mark.parametrize("now", ["4 0850", "4 1005", "4 1035", "4 1520", "4 1625"])
def test_RT2_COL_1_deploy는_장_시간_변경을_읽지_못했거나_모양이_틀리면_보수_창으로_멈춘다(server, rt_fakes, out, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT=out)
    assert result.returncode != 0, result.stdout
    assert "거래 창" in result.stderr and "보수 창" in result.stderr and "08:45~16:35" in result.stderr
    assert _builds(_docker_calls(rt_fakes)) == []


@pytest.mark.parametrize("now", ["4 0844", "4 0700", "4 1636", "7 1005"])
def test_RT2_COL_1_deploy는_보수_창_밖이면_보수_창임을_알리고_진행한다(server, rt_fakes, now):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW=now, FAKE_RT_OUT="1 bad")
    assert result.returncode == 0, result.stderr
    assert UP in _docker_calls(rt_fakes)
    assert "참고: 실제 매매 켜짐(LIVE)" in result.stdout and "보수 창" in result.stdout


@pytest.mark.parametrize("out", ["0 10:00 16:30", "0 bad"])
def test_RT2_COL_1_deploy는_실제_매매가_꺼졌으면_장_시간_변경과_관계없이_말없이_진행한다(server, rt_fakes, out):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="4 1005", FAKE_RT_OUT=out)
    assert result.returncode == 0, result.stderr
    assert UP in _docker_calls(rt_fakes)
    assert "실제 매매" not in result.stdout + result.stderr


def test_RT2_COL_1_deploy는_장_시간_변경일에_빌드하는_동안_옮긴_창에_들어오면_기동_직전에_멈춘다(server, rt_fakes):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="4 0930", FAKE_KST_LATER="4 0950", FAKE_RT_OUT="1 10:00 16:30")
    assert result.returncode != 0
    assert "빌드하는 동안" in result.stderr and "09:45~16:35" in result.stderr
    calls = _docker_calls(rt_fakes)
    assert len(_builds(calls)) == 5 and len(_dump_calls(calls)) == 1, "빌드·배포 전 덤프까지는 함"
    assert not any(c.startswith("compose up") for c in calls), "돌던 컨테이너 그대로"


def test_RT2_COL_1_deploy는_켜진_시장_수와_오늘의_장_시간_변경을_같은_psql_호출로_읽는다(server, rt_fakes):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="4 0850", FAKE_RT_OUT="1 10:00 16:30")
    assert result.returncode == 0, result.stderr
    psql = [c for c in _docker_calls(rt_fakes) if c.startswith("compose exec -T postgres sh -c psql")]
    assert len(psql) == 3, "받기 전(QA-1015)·빌드 전·기동 직전 가드마다 psql 한 번(수집기 토큰·.env 없이)"
    text = (ROOT / "scripts/vultr/realtrade-guard.sh").read_text(encoding="utf-8")
    sql = text[text.index("<<'SQL'"):text.index("\nSQL\n")]
    # 백엔드가 쓰는 설정 행(paper_settings id = 1)의 중첩 경로 — valueAt이 점 경로 kr.calendar.openTimeOverrides를 중첩 객체로 풂.
    assert "FROM public.paper_settings WHERE id = 1" in sql
    assert "body -> 'kr' -> 'calendar' -> 'openTimeOverrides'" in sql
    assert "to_char(now() AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD')" in sql, "오늘은 KST 날짜(서버 TZ는 UTC)"
    # 장 시간 변경 질의가 실패해도 켜진 시장 수는 내고(그때 bad — 보수 창), 실패를 '꺼짐'으로 읽지 않음.
    assert "\\set rt_hours bad" in sql and "\\set ON_ERROR_STOP 0" in sql and "\\set ON_ERROR_STOP 1" in sql
    assert sql.index("\\set rt_hours bad") < sql.index("\\set ON_ERROR_STOP 0") < sql.index("public.paper_settings") \
        < sql.index("\\set ON_ERROR_STOP 1") < sql.index("FROM public.real_trade_config WHERE state <> 'OFF'")   # OPS-5 — 끄는 중·이상 멈춤도 셈


# --------------------------------------------------------------------------- backup-s3.sh
@pytest.fixture()
def backup_root(tmp_path):
    root = tmp_path / "My_macro_dashboard_v2"
    (root / "scripts/vultr").mkdir(parents=True)
    shutil.copy(ROOT / "scripts/vultr/backup-s3.sh", root / "scripts/vultr/backup-s3.sh")
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / "backups").mkdir()
    (root / "backups/macrodash-20200101-000000.sql").write_text("old\n", encoding="utf-8")   # 지난 백업 — 다시 올리지 않음
    (root / ".env").write_text(f"AWS_BACKUP_BUCKET=test-bucket\nDATABASE_PASSWORD={SECRET}\n", encoding="utf-8")
    return root


def _backup(root: Path, fakes, **extra: str) -> subprocess.CompletedProcess:
    return tools._run(root / "scripts/vultr/backup-s3.sh", root, tools._env(fakes, **extra))


def test_backup_s3는_이번에_만든_백업_하나만_db_vultr_아래에_올리고_syslog에_남긴다(backup_root, fakes):
    result = _backup(backup_root, fakes)
    assert result.returncode == 0, result.stderr
    calls = tools._calls(fakes)
    assert calls[0] == "make --no-print-directory backup"
    new = sorted(p.name for p in (backup_root / "backups").glob("macrodash-*.sql"))[-1]
    assert new != "macrodash-20200101-000000.sql"
    uploads = [c for c in calls if c.startswith("aws s3 cp")]
    assert uploads == [f"aws s3 cp --only-show-errors {backup_root}/backups/{new} s3://test-bucket/db/vultr/{new}"], \
        "AWS 서버의 db/와 섞이지 않게 접두어 db/vultr/(그 IAM 사용자는 db/vultr/에만 쓸 수 있음)"
    assert any(c.startswith("logger -t my-macro-backup") and "user.err" not in c for c in calls)
    assert SECRET not in result.stdout + result.stderr


def test_backup_s3는_Vultr_덧붙임으로_백업한다():
    text = (ROOT / "scripts/vultr/backup-s3.sh").read_text(encoding="utf-8")
    assert "\nexport COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n" in text
    assert "compose.aws.yml" not in text


def test_backup_s3는_S3_올리기가_실패하면_0이_아닌_값과_syslog_err(backup_root, fakes):
    result = _backup(backup_root, fakes, FAKE_AWS_RC="1")
    assert result.returncode != 0
    assert any(c.startswith("logger -t my-macro-backup -p user.err") for c in tools._calls(fakes))


TG_TOKEN = "123456789:telegram-token-must-not-be-in-argv"
TG_CHAT = "-100777000111"


def _with_telegram(root: Path) -> None:
    with (root / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write(f"TELEGRAM_BOT_TOKEN={TG_TOKEN}\nTELEGRAM_CHAT_ID={TG_CHAT}\n")


def _texts(fakes) -> list[str]:
    """보낸 글 — 여러 줄이라 기록 파일에서 'text=' 뒤를 통째로 자릅니다(뒤따르는 다른 가짜 명령의 줄이 붙을 수 있음)."""
    return fakes[1].read_text(encoding="utf-8").split("text=")[1:]


def _curl_config(fakes) -> str:
    path = fakes[1].with_suffix(".curl-config")
    return path.read_text(encoding="utf-8") if path.exists() else ""


def test_QA199_backup_s3는_실패하면_서버_env의_텔레그램_봇으로_한_줄_알리고_비밀값은_인자에_남기지_않는다(backup_root, fakes):
    _with_telegram(backup_root)
    result = _backup(backup_root, fakes, FAKE_AWS_RC="1")
    assert result.returncode == 1, "알림을 보내도 백업 실패의 종료 코드는 그대로"
    curls = [c for c in tools._calls(fakes) if c.startswith("curl ")]
    assert len(curls) == 1, "실패 한 번에 한 줄"
    assert "--max-time" in curls[0] and "-K -" in curls[0]
    assert "text=[운영 서버] 백업 실패" in curls[0]
    log = fakes[1].read_text(encoding="utf-8")
    assert "text=[운영 서버] 백업 실패\n\n사유\nS3 올리기" in log, "제목 다음에 무엇이 실패했는지"
    assert TG_TOKEN not in log and TG_CHAT not in log, "토큰·채팅 ID가 curl 인자(서버 ps)에 남았습니다"
    assert TG_TOKEN not in result.stdout + result.stderr and SECRET not in result.stdout + result.stderr
    config = _curl_config(fakes)
    assert f'url = "https://api.telegram.org/bot{TG_TOKEN}/sendMessage"' in config and f"chat_id={TG_CHAT}" in config


def test_backup_s3_실패_알림은_따라_할_실행_단계를_함께_보낸다(backup_root, fakes):
    _with_telegram(backup_root)
    assert _backup(backup_root, fakes, FAKE_AWS_RC="1").returncode == 1
    sent = fakes[1].read_text(encoding="utf-8")
    for step in ("\n\n할 일\n1. ", "journalctl -t my-macro-backup --since today", "cd ~/My_macro_dashboard_v2 && bash scripts/vultr/backup-s3.sh",
                 "백업 실패 확인해 줘"):
        assert step in sent, step
    assert TG_TOKEN not in sent


def test_QA199_backup_s3는_올리기에_성공하면_마지막_성공_시각을_남긴다(backup_root, fakes):
    started = int(time.time())
    result = _backup(backup_root, fakes)
    assert result.returncode == 0, result.stderr
    new = sorted(p.name for p in (backup_root / "backups").glob("macrodash-*.sql"))[-1]
    fields = (backup_root / "backups/.last-s3-ok").read_text(encoding="utf-8").split()
    assert started <= int(fields[0]) <= int(time.time()), "유닉스 초(deploy.sh가 나이를 셈)"
    assert fields[-1] == f"db/vultr/{new}", "올린 키(버킷 이름은 적지 않음)"


@pytest.mark.parametrize("age_hours", [None, 37])
def test_QA199_deploy는_마지막_S3_백업이_없거나_36시간을_넘었으면_경고한다(server, fakes, age_hours):
    here, _ = server
    if age_hours is not None:
        (here / "backups").mkdir(exist_ok=True)
        (here / "backups/.last-s3-ok").write_text(f"{int(time.time()) - age_hours * 3600} x db/vultr/x.sql\n", encoding="utf-8")
    result = _deploy(server, fakes)
    assert result.returncode == 0, "경고만 — 배포는 막지 않음"
    assert any(line.startswith("경고") and "S3 백업" in line for line in result.stdout.splitlines()), \
        "매일 08:00 KST 한 번이라 36시간이면 한 번 이상 놓친 것(cron이 빠지면 텔레그램 알림도 없음)"


def test_QA199_deploy는_마지막_S3_백업이_36시간_안이면_경고_없이_나이만_찍는다(server, fakes):
    here, _ = server
    (here / "backups").mkdir(exist_ok=True)
    (here / "backups/.last-s3-ok").write_text(f"{int(time.time()) - 3600} x db/vultr/x.sql\n", encoding="utf-8")
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert "마지막 S3 백업: 1시간 전" in result.stdout
    assert not any(line.startswith("경고") and "S3" in line for line in result.stdout.splitlines())


@pytest.mark.parametrize("env_lines", ["", "TELEGRAM_BOT_TOKEN=\nTELEGRAM_CHAT_ID=1\n", f"TELEGRAM_BOT_TOKEN={TG_TOKEN}\n"])
def test_QA199_backup_s3는_텔레그램_값이_하나라도_없으면_조용히_건너뛰고_실패_코드는_그대로(backup_root, fakes, env_lines):
    with (backup_root / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write(env_lines)
    result = _backup(backup_root, fakes, FAKE_AWS_RC="1")
    assert result.returncode == 1
    assert not any(c.startswith("curl ") for c in tools._calls(fakes))
    assert any(c.startswith("logger -t my-macro-backup -p user.err") for c in tools._calls(fakes)), "syslog err는 그대로"


def test_QA199_backup_s3는_텔레그램_알림이_실패해도_종료_코드를_바꾸지_않고_syslog에_남긴다(backup_root, fakes):
    _with_telegram(backup_root)
    result = _backup(backup_root, fakes, FAKE_AWS_RC="1", FAKE_CURL_RC="7")
    assert result.returncode == 1
    assert any(c.startswith("logger -t my-macro-backup -p user.warning") and "텔레그램" in c for c in tools._calls(fakes))
    assert TG_TOKEN not in result.stdout + result.stderr + fakes[1].read_text(encoding="utf-8")


def test_QA199_backup_s3는_make_backup이_실패해도_알리고_마지막_성공_시각은_그대로_둔다(backup_root, fakes):
    _with_telegram(backup_root)
    (backup_root / "backups/.last-s3-ok").write_text("1 x db/vultr/old.sql\n", encoding="utf-8")
    result = _backup(backup_root, fakes, FAKE_MAKE_RC="1")
    assert result.returncode == 1
    curls = [c for c in tools._calls(fakes) if c.startswith("curl ")]
    assert len(curls) == 1 and _texts(fakes)[0].startswith("[운영 서버] 백업 실패\n\n사유\nmake backup — ")
    assert (backup_root / "backups/.last-s3-ok").read_text(encoding="utf-8") == "1 x db/vultr/old.sql\n"


def test_backup_s3는_버킷_이름이_없으면_백업하지_않는다(backup_root, fakes):
    (backup_root / ".env").write_text("DATABASE_NAME=macrodash\n", encoding="utf-8")
    result = _backup(backup_root, fakes)
    assert result.returncode != 0
    assert "AWS_BACKUP_BUCKET" in result.stderr
    assert not any(c.startswith(("make", "aws")) for c in tools._calls(fakes))


# --------------------------------------------------------------------------- make status (QA-199 보완 — 서버의 마지막 S3 백업)
# 계획(사용자 결정 4)은 'make status가 36시간 넘으면 경고'였는데 deploy.sh 끝 요약에만 들어가, crontab이 빠지고(텔레그램 알림도 없음)
# 배포도 없으면 날마다 보는 make status에는 아무 신호가 없었습니다. 저장소의 Makefile을 임시 저장소 최상위에서 진짜 make로 돌리고,
# 수집기는 늘 연결되지 않는 가짜 curl(fakes, FAKE_CURL_RC=7)로 바꿉니다 — 수집기가 꺼져 있어도 나이는 찍어야 합니다.
REAL_MAKE = shutil.which("make")
needs_make = pytest.mark.skipif(REAL_MAKE is None, reason="make가 없어 건너뜁니다.")


@pytest.fixture()
def status_root(tmp_path):
    """make status를 돌릴 저장소 최상위 — 레시피가 최상위 기준 상대 경로로 부르는 scripts/만 복사합니다(.env 없음 — 기본 포트)."""
    root = tmp_path / "status-root"
    shutil.copytree(ROOT / "scripts", root / "scripts")
    return root


def _write_last_s3(root: Path, age_hours: int) -> None:
    (root / "backups").mkdir(exist_ok=True)
    # 시간의 한가운데(+30분)로 적어, 두 번 돌리는 사이에 시간 경계를 넘지 않게 합니다.
    then = int(time.time()) - age_hours * 3600 - 1800
    (root / "backups/.last-s3-ok").write_text(f"{then} x db/vultr/x.sql\n", encoding="utf-8")


def _make_status(root: Path, fakes) -> subprocess.CompletedProcess:
    # fakes의 가짜 make가 PATH 앞에 있어 진짜 make를 절대 경로로 부릅니다.
    assert REAL_MAKE is not None
    return subprocess.run([REAL_MAKE, "--no-print-directory", "-C", str(root), "-f", str(ROOT / "Makefile"), "status"],
                          env=tools._env(fakes, FAKE_CURL_RC="7"), capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=60)


def _s3_lines(stdout: str) -> list[str]:
    return [line.strip() for line in stdout.splitlines() if "S3 백업" in line]


@needs_make
def test_QA199_make_status는_서버의_마지막_S3_백업이_36시간을_넘었으면_수집기가_꺼져_있어도_경고한다(status_root, fakes):
    _write_last_s3(status_root, 37)
    result = _make_status(status_root, fakes)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "수집기에 연결하지 못했습니다." in result.stdout
    assert any(line.startswith("경고:") and "S3 백업이 37시간 전" in line for line in result.stdout.splitlines()), \
        "cron이 빠지면(crontab 유실·서버 재구성) 텔레그램 알림도 없어, 날마다 보는 make status가 잡아야 합니다"


@needs_make
def test_QA199_make_status는_마지막_S3_백업이_36시간_안이면_경고_없이_나이만_찍는다(status_root, fakes):
    _write_last_s3(status_root, 1)
    result = _make_status(status_root, fakes)
    assert result.returncode == 0, result.stdout + result.stderr
    assert _s3_lines(result.stdout) == ["마지막 S3 백업: 1시간 전"]
    assert not any(line.startswith("경고") for line in result.stdout.splitlines())


@needs_make
def test_QA199_make_status는_마지막_S3_백업_기록이_없으면_그_줄을_찍지_않는다(status_root, fakes):
    # PC에는 S3 cron이 없어 기록 파일이 늘 없습니다. '없음' 경고는 서버를 다시 만든 직후를 잡는 deploy.sh만 냅니다.
    result = _make_status(status_root, fakes)
    assert result.returncode == 0, result.stdout + result.stderr
    assert "S3" not in result.stdout + result.stderr
    assert not any(line.startswith("경고") for line in result.stdout.splitlines())


@needs_make
@pytest.mark.parametrize("age_hours", [1, 37])
def test_QA199_make_status와_deploy는_마지막_S3_백업을_같은_줄로_판정한다(server, fakes, age_hours):
    here, _ = server
    _write_last_s3(here, age_hours)
    deployed = _deploy(server, fakes)
    assert deployed.returncode == 0, deployed.stderr
    status = _make_status(here, fakes)
    assert status.returncode == 0, status.stdout + status.stderr
    assert len(_s3_lines(deployed.stdout)) == 1
    assert _s3_lines(status.stdout) == _s3_lines(deployed.stdout), "36시간 판정·문구가 두 곳에서 갈라지면 안 됩니다"


def test_api_common은_source로만_읽고_키를_curl_인자에_넣지_않는다():
    text = (ROOT / "scripts/vultr/api-common.sh").read_text(encoding="utf-8")
    assert text.startswith("# shellcheck shell=bash\n"), "db-common.sh처럼 source로 읽는 파일"
    assert subprocess.run(["bash", "-n", str(ROOT / "scripts/vultr/api-common.sh")], capture_output=True).returncode == 0
    assert "-H @<(printf 'Authorization: Bearer %s\\n' \"$VULTR_API_KEY\")" in text


# --------------------------------------------------------------------------- instance.sh · firewall-pc-ip.sh (PC, Vultr API)
INSTANCE_ID = "0d0a1b2c-3d4e-4f50-8a6b-7c8d9e0f1a2b"
GROUP_ID = "1e2d3c4b-5a69-4788-9a0b-1c2d3e4f5a6b"
API_KEY = "vultr-test-api-key-must-not-be-in-argv"
OLD_IP, NEW_IP = "198.51.100.7", "203.0.113.45"

# Vultr API 흉내 — 상태 파일(FAKE_STATE)의 instance·rules를 읽고 고칩니다. 부른 인자는 FAKE_LOG에 "curl …", API 요청은
# "api 메서드 경로 auth=ok|bad 본문"으로 남깁니다. FAKE_HTTP가 있으면 Vultr 요청은 모두 그 상태로 거절.
# checkip.amazonaws.com은 FAKE_PC_IP(FAKE_IP_FAIL이면 연결 실패 7).
_FAKE_VULTR_CURL = """#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
log = open(os.environ["FAKE_LOG"], "a", encoding="utf-8")
log.write("curl " + " ".join(args) + "\\n")
out = wfmt = data = None
method, headers, url, i = "GET", [], args[-1], 0
while i < len(args):
    a = args[i]
    if a in ("-o", "-w", "-X", "-H", "--data", "--max-time"):
        v = args[i + 1]
        if a == "-o": out = v
        elif a == "-w": wfmt = v
        elif a == "-X": method = v
        elif a == "-H": headers.append(v)
        elif a == "--data": data = v
        i += 2
        continue
    i += 1
if "checkip.amazonaws.com" in url:
    if os.environ.get("FAKE_IP_FAIL"):
        sys.exit(7)
    print(os.environ["FAKE_PC_IP"])
    sys.exit(0)
auth = "".join(open(h[1:], encoding="utf-8").read() if h.startswith("@") else h + "\\n" for h in headers if h.startswith("@") or h.lower().startswith("authorization"))
ok = auth.strip() == "Authorization: Bearer " + os.environ["FAKE_KEY"]
path = url.split("https://api.vultr.com", 1)[1].split("?", 1)[0]
log.write(f"api {method} {path} auth={'ok' if ok else 'bad'} {data or ''}\\n")
state = json.load(open(os.environ["FAKE_STATE"], encoding="utf-8"))
status, body = 404, {"error": "not found"}
if os.environ.get("FAKE_HTTP"):
    status, body = int(os.environ["FAKE_HTTP"]), {"error": "Unauthorized IP address"}
elif not ok:
    status, body = 401, {"error": "Invalid API token"}
elif method == "GET" and path == "/v2/instances/" + state["instance"]["id"]:
    status, body = 200, {"instance": state["instance"]}
elif path == "/v2/firewalls/" + state["group"] + "/rules" and method == "GET":
    status, body = 200, {"firewall_rules": state["rules"], "meta": {"total": len(state["rules"])}}
elif path == "/v2/firewalls/" + state["group"] + "/rules" and method == "POST":
    req = json.loads(data)
    rule = dict(req, id=max([r["id"] for r in state["rules"]] + [0]) + 1, action="accept", source="")
    state["rules"].append(rule)
    status, body = 201, {"firewall_rule": rule}
elif path.startswith("/v2/firewalls/" + state["group"] + "/rules/") and method == "DELETE":
    rid = int(path.rsplit("/", 1)[1])
    state["rules"] = [r for r in state["rules"] if r["id"] != rid]
    status, body = 204, None
json.dump(state, open(os.environ["FAKE_STATE"], "w", encoding="utf-8"))
if out:
    open(out, "w", encoding="utf-8").write("" if body is None else json.dumps(body))
if wfmt:
    sys.stdout.write(wfmt.replace("%{http_code}", str(status)))
"""


def _rule(rid: int, ip_type: str, protocol: str, port: str, subnet: str, size: int) -> dict:
    return {"id": rid, "ip_type": ip_type, "protocol": protocol, "port": port, "subnet": subnet, "subnet_size": size,
            "notes": "", "action": "accept", "source": ""}


@pytest.fixture()
def pc(tmp_path):
    """PC 역할의 저장소(스크립트·.env)와 가짜 curl·상태 파일. 규칙: 22/tcp 옛 IP, Tailscale 41641/udp v4·v6."""
    root, bin_dir, log, state = tmp_path / "My_macro_dashboard_v2", tmp_path / "bin", tmp_path / "calls.log", tmp_path / "state.json"
    (root / "scripts/vultr").mkdir(parents=True)
    for name in ("api-common.sh", "instance.sh", "firewall-pc-ip.sh"):
        shutil.copy(ROOT / "scripts/vultr" / name, root / "scripts/vultr" / name)
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / ".env").write_text(f"VULTR_API_KEY={API_KEY}\nVULTR_INSTANCE_ID={INSTANCE_ID}\nVULTR_FIREWALL_GROUP_ID={GROUP_ID}\n",
                               encoding="utf-8")
    tools._write_exec(bin_dir / "curl", _FAKE_VULTR_CURL)
    log.touch()
    state.write_text(json.dumps({
        "group": GROUP_ID,
        "instance": {"id": INSTANCE_ID, "label": "my-macro-app", "region": "icn", "plan": "vhf-2c-4gb", "status": "active",
                     "power_status": "running", "server_status": "ok", "main_ip": "192.0.2.20", "v6_main_ip": "2001:db8::20"},
        "rules": [_rule(1, "v4", "tcp", "22", OLD_IP, 32), _rule(2, "v4", "udp", "41641", "0.0.0.0", 0),
                  _rule(3, "v6", "udp", "41641", "::", 0)],
    }), encoding="utf-8")
    env = {"PATH": f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}", "HOME": str(tmp_path), "LANG": "C.UTF-8",
           "FAKE_LOG": str(log), "FAKE_STATE": str(state), "FAKE_KEY": API_KEY, "FAKE_PC_IP": NEW_IP}
    return root, env, log, state


def _pc_run(pc, script: str, *args: str, **extra: str) -> subprocess.CompletedProcess:
    root, env, _, _ = pc
    return subprocess.run(["bash", str(root / "scripts/vultr" / script), *args], cwd=root, env={**env, **extra},
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


def _api_calls(pc) -> list[str]:
    return [line for line in pc[2].read_text(encoding="utf-8").splitlines() if line.startswith("api ")]


def _rules(pc) -> list[dict]:
    return json.loads(pc[3].read_text(encoding="utf-8"))["rules"]


def test_instance_status는_상태와_주소를_한_번의_GET으로_보이고_키를_인자에_남기지_않는다(pc):
    result = _pc_run(pc, "instance.sh", "status")
    assert result.returncode == 0, result.stderr
    assert "my-macro-app" in result.stdout and "power running" in result.stdout and "192.0.2.20" in result.stdout
    assert _api_calls(pc) == [f"api GET /v2/instances/{INSTANCE_ID} auth=ok "]
    assert API_KEY not in pc[2].read_text(encoding="utf-8"), "API 키가 curl 인자(프로세스 목록)에 남았습니다"
    assert API_KEY not in result.stdout + result.stderr


@pytest.mark.parametrize(("args", "env_line"), [((), None), (("start",), None), (("status",), "VULTR_INSTANCE_ID=\n"),
                                                (("status",), "VULTR_INSTANCE_ID=my-macro-app\n")])
def test_instance는_status만_받고_ID가_없거나_모양이_다르면_API를_부르지_않는다(pc, args, env_line):
    if env_line is not None:
        env_file = pc[0] / ".env"
        env_file.write_text(env_file.read_text(encoding="utf-8").replace(f"VULTR_INSTANCE_ID={INSTANCE_ID}\n", env_line),
                            encoding="utf-8")
    result = _pc_run(pc, "instance.sh", *args)
    assert result.returncode != 0
    assert _api_calls(pc) == []


@pytest.mark.parametrize("http", ["401", "403"])
def test_API가_거절하면_허용_IP는_콘솔에서만_바꿀_수_있다고_알린다(pc, http):
    result = _pc_run(pc, "instance.sh", "status", FAKE_HTTP=http)
    assert result.returncode != 0
    assert f"HTTP {http}" in result.stderr and "Access Control" in result.stderr


def test_firewall은_새_22_규칙을_먼저_넣고_옛_22_규칙만_지운다(pc):
    result = _pc_run(pc, "firewall-pc-ip.sh")
    assert result.returncode == 0, result.stderr
    calls = _api_calls(pc)
    assert [c.split(" auth=")[0] for c in calls] == [
        f"api GET /v2/firewalls/{GROUP_ID}/rules", f"api POST /v2/firewalls/{GROUP_ID}/rules",
        f"api DELETE /v2/firewalls/{GROUP_ID}/rules/1"], "넣기 전에 지우면 그 사이 SSH가 막힘"
    assert all("auth=ok" in c for c in calls)
    posted = json.loads(calls[1].split(" auth=ok ", 1)[1])
    assert posted == {"ip_type": "v4", "protocol": "tcp", "subnet": NEW_IP, "subnet_size": 32, "port": "22", "notes": "ssh from pc"}
    rules = _rules(pc)
    assert [(r["protocol"], r["port"], r["subnet"], r["subnet_size"]) for r in rules] == [
        ("udp", "41641", "0.0.0.0", 0), ("udp", "41641", "::", 0), ("tcp", "22", NEW_IP, 32)], "Tailscale 규칙은 그대로"
    assert API_KEY not in pc[2].read_text(encoding="utf-8")


def test_firewall은_이미_지금_IP면_아무것도_바꾸지_않는다(pc):
    state = json.loads(pc[3].read_text(encoding="utf-8"))
    state["rules"][0]["subnet"] = NEW_IP
    pc[3].write_text(json.dumps(state), encoding="utf-8")
    result = _pc_run(pc, "firewall-pc-ip.sh")
    assert result.returncode == 0, result.stderr
    assert [c.split(" auth=")[0] for c in _api_calls(pc)] == [f"api GET /v2/firewalls/{GROUP_ID}/rules"]
    assert "바꿀 것이 없습니다" in result.stdout


def test_firewall은_옛_22_규칙이_여럿이면_새_규칙을_넣은_뒤_모두_지운다(pc):
    state = json.loads(pc[3].read_text(encoding="utf-8"))
    state["rules"].append(_rule(4, "v4", "tcp", "22", "192.0.2.99", 32))
    pc[3].write_text(json.dumps(state), encoding="utf-8")
    result = _pc_run(pc, "firewall-pc-ip.sh")
    assert result.returncode == 0, result.stderr
    methods = [c.split(" ")[1] for c in _api_calls(pc)]
    assert methods == ["GET", "POST", "DELETE", "DELETE"]
    assert [r["subnet"] for r in _rules(pc) if r["port"] == "22"] == [NEW_IP]


def test_firewall은_PC_IP를_모르면_API를_부르지_않는다(pc):
    result = _pc_run(pc, "firewall-pc-ip.sh", FAKE_IP_FAIL="1")
    assert result.returncode != 0
    assert _api_calls(pc) == []
    result = _pc_run(pc, "firewall-pc-ip.sh", FAKE_PC_IP="<html>")
    assert result.returncode != 0 and _api_calls(pc) == []


def test_firewall은_API가_거절하면_규칙을_바꾸지_않고_콘솔을_안내한다(pc):
    result = _pc_run(pc, "firewall-pc-ip.sh", FAKE_HTTP="401")
    assert result.returncode != 0
    assert "Access Control" in result.stderr
    assert [c.split(" ")[1] for c in _api_calls(pc)] == ["GET"]
    assert [r["subnet"] for r in _rules(pc) if r["port"] == "22"] == [OLD_IP]


# --------------------------------------------------------------------------- 실제 매매 운영(RT3 — OPS-1·2·3·5)
# OPS-5: 배포 가드는 꺼지지 않은(LIVE·STOPPING·HALTED) 시장을 셉니다 — 끄는 중·이상 멈춤도 이 기능의 미체결 취소를 보내, 거래 창 안에서
# 다시 만들면 보내던 취소가 끊깁니다. 가짜 docker 시험은 psql 응답을 흉내 내므로, 질의 자체는 진짜 PostgreSQL에서 돌려 봅니다.
def _deploy_state_sql() -> str:
    text = (ROOT / "scripts/vultr/realtrade-guard.sh").read_text(encoding="utf-8")   # deploy.sh가 source하는 가드(2026-11-28에 옮김)
    start = text.index("\n", text.index("<<'SQL'")) + 1   # 여기 문서 줄(<<'SQL' || true)의 다음 줄부터
    return text[start:text.index("\nSQL\n", start)] + "\n"


@pytest.fixture()
def rt_db(database_url):
    """deploy.sh의 상태 질의를 돌릴 이 시험 전용 DB(저장소 마이그레이션 적용). psql 클라이언트가 없으면 건너뜁니다(CI에는 있음)."""
    if shutil.which("psql") is None:
        pytest.skip("psql 클라이언트가 없어 deploy.sh 상태 질의 시험을 건너뜁니다.")
    import psycopg

    from app import migrations

    name = f"deploy_{uuid.uuid4().hex[:10]}"
    with psycopg.connect(database_url, autocommit=True) as admin:
        admin.execute(f'CREATE DATABASE "{name}"')
    db_url = urlparse(database_url)._replace(path=f"/{name}").geturl()
    with psycopg.connect(db_url, autocommit=True) as conn:
        migrations.apply_pending(conn, migrations.discover(ROOT / "db" / "migrations"))
        conn.execute("DELETE FROM paper_settings")
    try:
        yield name, db_url
    finally:
        with psycopg.connect(database_url, autocommit=True) as admin:
            admin.execute(f'DROP DATABASE IF EXISTS "{name}" WITH (FORCE)')


def _rt_set(db_url: str, sql: str, params: tuple = ()) -> None:
    import psycopg

    with psycopg.connect(db_url, autocommit=True) as conn:
        conn.execute(sql, params)


def _run_state_sql(database_url: str, db_name: str) -> subprocess.CompletedProcess:
    """deploy.sh가 postgres 컨테이너 안에서 부르는 것과 같은 psql 옵션으로 질의를 돌립니다(접속만 TCP)."""
    url = urlparse(database_url)
    env = {**os.environ, "PGPASSWORD": url.password or "", "PGHOST": url.hostname or "localhost", "PGPORT": str(url.port or 5432)}
    return subprocess.run(["psql", "-X", "-q", "-At", "-v", "ON_ERROR_STOP=1", "-U", url.username or "macro", "-d", db_name],
                          input=_deploy_state_sql(), env=env, capture_output=True, text=True, timeout=60)


@pytest.mark.parametrize("kr_state,expected", [(None, "0"), ("OFF", "0"), ("LIVE", "1"), ("STOPPING", "1"), ("HALTED", "1")])
def test_OPS5_deploy의_상태_질의는_끄는_중과_이상_멈춤도_꺼지지_않은_시장으로_센다(database_url, rt_db, kr_state, expected):
    name, db_url = rt_db
    _rt_set(db_url, "INSERT INTO real_trade_config(market, state) VALUES ('US', 'OFF')")
    if kr_state is not None:
        _rt_set(db_url, "INSERT INTO real_trade_config(market, state, source_book, book_generation, halt_reason)"
                        " VALUES ('KR', %s, 'kr_rules', '2026-10-30', %s)",
                (kr_state, "restored" if kr_state == "HALTED" else None))

    result = _run_state_sql(database_url, name)

    assert result.returncode == 0, result.stderr
    assert result.stdout.strip() == expected, "끄는 중·이상 멈춤도 미체결 취소를 보내 거래 창 배포를 막아야 합니다(OPS-5)"


def test_OPS5_deploy의_상태_질의는_끄는_중에도_오늘의_장_시간_변경을_함께_낸다(database_url, rt_db):
    name, db_url = rt_db
    _rt_set(db_url, "INSERT INTO real_trade_config(market, state, source_book, book_generation)"
                    " VALUES ('KR', 'STOPPING', 'kr_rules', '2026-10-30')")
    _rt_set(db_url, "INSERT INTO paper_settings(id, version, body) VALUES (1, 1, jsonb_build_object('kr', jsonb_build_object("
                    "'calendar', jsonb_build_object('openTimeOverrides', jsonb_build_object("
                    "to_char(now() AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD'), jsonb_build_object('open', '10:00', 'close', '16:30'))))))")

    result = _run_state_sql(database_url, name)

    assert result.returncode == 0, result.stderr
    assert result.stdout.strip() == "1 10:00 16:30"


def test_OPS5_deploy는_꺼지지_않은_시장이_있으면_끄는_중과_이상_멈춤까지_거래_창에서_멈춘다고_알린다(server, rt_fakes):
    result = _deploy(server, rt_fakes, FAKE_KST_NOW="1 0850", FAKE_RT_OUT="1")
    assert result.returncode != 0
    assert "끄는 중" in result.stderr and "이상 멈춤" in result.stderr and "미체결 취소" in result.stderr
    assert "먼저 화면의 끄기" in result.stderr, "비상 끄기는 화면 끄기가 먼저(OPS-3)"
    assert _builds(_docker_calls(rt_fakes)) == []


# OPS-2: 기본 정지 유예 10초면 배포·복원·재부팅이 백엔드의 종료 훅(진행 중인 주기를 기다림)과 수집기의 주문 POST를 SIGKILL로 자릅니다.
# 덧붙임의 값이 코드의 상수보다 긴지 대조합니다(상수를 바꾸면 이 시험이 함께 봄).
def _duration_seconds(value: str) -> float:
    match = re.fullmatch(r"(?:(\d+)m)?(?:(\d+)s)?", value.strip())
    assert match and value.strip(), f"모르는 시간 모양: {value!r}"
    return int(match.group(1) or 0) * 60 + int(match.group(2) or 0)


def _order_wait_seconds(client: str) -> int:
    """백엔드가 주문 POST 하나를 기다리는 가장 긴 시간 — 읽기 상한 + 답의 본문을 더 기다리는 여유(QA-1151)."""
    read = int(re.search(r"\bORDER_READ_SECONDS\s*=\s*(\d+)\s*;", client).group(1))
    return read + int(re.search(r"\bBODY_GRACE\s*=\s*Duration\.ofSeconds\((\d+)\)\s*;", client).group(1))


def test_OPS2_Vultr_덧붙임은_백엔드와_수집기가_보내던_실제_주문을_끝낼_때까지_정지를_기다린다():
    services = yaml.safe_load((ROOT / "compose.vultr.yml").read_text(encoding="utf-8"))["services"]
    job = (ROOT / "backend/src/main/java/com/macrodash/feature/realtrade/RealTradeJob.java").read_text(encoding="utf-8")
    client = (ROOT / "backend/src/main/java/com/macrodash/collector/CollectorTradeClient.java").read_text(encoding="utf-8")
    trade = (ROOT / "collector/app/services/toss_trade.py").read_text(encoding="utf-8")
    shutdown_wait = int(re.search(r"\bSHUTDOWN_WAIT_SECONDS\s*=\s*(\d+)\s*;", job).group(1))
    order_read = _order_wait_seconds(client)
    order_budget = float(re.search(r"^ORDER_BUDGET_SECONDS\s*=\s*([\d.]+)", trade, re.M).group(1))

    backend = _duration_seconds(str(services["backend"].get("stop_grace_period", "10s")))
    collector = _duration_seconds(str(services["collector"].get("stop_grace_period", "10s")))

    assert backend > shutdown_wait + order_read, "종료 훅 대기 + 주문 읽기 상한보다 길어야 보내던 주문의 결과를 기록합니다"
    assert collector > order_budget, "수집기 주문 한 건 예산보다 길어야 토스로 나간 주문의 응답을 돌려줍니다"


# QA-257: 백엔드가 멈출 때 쓰는 시간은 실제 매매 종료 훅만이 아닙니다 — 웹 서버의 정상 종료 단계(끝나지 않은 요청을 상한까지 기다림, 설정이
# 없으면 스프링 기본 30초)가 먼저 돌고, 빈 정리에서 실제 매매 종료 훅(진행 중인 주기 + 그 안의 주문 POST 읽기 상한)과 ISA 정기 작업의 종료
# 대기가 이어집니다. 유예가 그 합보다 짧으면 최악의 경우 보내던 주문의 결과를 기록하기 전에 SIGKILL을 맞습니다.
def test_QA257_Vultr_덧붙임의_백엔드_정지_유예는_종료_단계와_실제_매매_ISA_종료_대기를_모두_덮는다():
    services = yaml.safe_load((ROOT / "compose.vultr.yml").read_text(encoding="utf-8"))["services"]
    java = ROOT / "backend/src/main/java/com/macrodash"
    job = (java / "feature/realtrade/RealTradeJob.java").read_text(encoding="utf-8")
    isa = (java / "feature/realtrade/ManualAccountJob.java").read_text(encoding="utf-8")
    client = (java / "collector/CollectorTradeClient.java").read_text(encoding="utf-8")
    settings = yaml.safe_load((ROOT / "backend/src/main/resources/application.yml").read_text(encoding="utf-8")) or {}
    phase = ((settings.get("spring") or {}).get("lifecycle") or {}).get("timeout-per-shutdown-phase")
    shutdown_phase = _duration_seconds(str(phase)) if phase else 30      # 스프링 부트 기본값
    real_trade_wait = int(re.search(r"\bSHUTDOWN_WAIT_SECONDS\s*=\s*(\d+)\s*;", job).group(1))
    isa_wait = int(re.search(r"\bSHUTDOWN_WAIT_SECONDS\s*=\s*(\d+)\s*;", isa).group(1))
    order_read = _order_wait_seconds(client)

    backend = _duration_seconds(str(services["backend"].get("stop_grace_period", "10s")))

    assert backend > shutdown_phase + real_trade_wait + order_read + isa_wait, (
        "웹 서버 종료 단계 + 실제 매매 종료 대기 + 주문 읽기 상한 + ISA 종료 대기보다 길어야 보내던 주문의 결과를 기록합니다")


# OPS-1: 서버 .env 다시 전달(docs/DEVELOPMENT.md §7 '서버 .env 전달'의 첫 명령)을 가짜 ssh로 그대로 돌립니다. 서버에만 있는 줄 — 토스 키·텔레그램·
# Tailscale 신원·토스 스위치·실제 매매 여섯 줄·브라우저 비밀 등 — 은 서버의 값 그대로 남아야 하고(로컬의 빈 줄·다른 값으로 덮지 않음), 값은 PC를
# 거치지 않으며, 지금 .env는 먼저 백업됩니다.
_FAKE_SSH = ('#!/usr/bin/env bash\n'
             '# 가짜 ssh — 호스트 이름을 남기고, 원격 명령을 서버 역할 폴더를 HOME으로 둔 이 기계의 bash로 돌립니다(stdin은 그대로).\n'
             'printf "%s\\n" "$1" >> "$FAKE_SSH_LOG"; shift\n'
             'cd "$FAKE_SERVER_HOME" && HOME="$FAKE_SERVER_HOME" exec bash -c "$*"\n')


def _env_redelivery_block() -> str:
    text = (ROOT / "docs/DEVELOPMENT.md").read_text(encoding="utf-8")
    start = text.index("### 서버 .env 전달")
    section = text[start:text.index("\n### ", start + 1)]
    begin = section.index("```bash\n") + len("```bash\n")
    return section[begin:section.index("\n```", begin)] + "\n"


def _env_names(text: str) -> list[str]:
    return [m.group(1) for m in re.finditer(r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=", text, re.M)]


def _env_values(text: str) -> dict[str, str]:
    values = {}
    for line in text.splitlines():
        m = re.match(r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=(.*)$", line)
        if m:
            values[m.group(1)] = m.group(2)
    return values


def _server_only_names() -> list[str]:
    """.env.vultr.example의 '서버 전용' 칸 이름 + 서버 밖에 두지 않는 토스 키(실제 매매 켜기 점검표)."""
    text = (ROOT / ".env.vultr.example").read_text(encoding="utf-8")
    names = _env_names(text[text.index("# ── 서버 전용 ──"):])
    assert {"TAILNET_OWNER_LOGIN", "TOSS_TRADING_ENABLED", "REAL_TRADE_ENABLED", "TELEGRAM_BOT_TOKEN"} <= set(names)
    # 문답(ADR 0059·0060) — 이 칸에 있어야 아래 '다시 전달' 시험이 DEVELOPMENT의 두 grep에서 빠진 이름을 잡습니다
    assert {"ASK_ENABLED", "ASK_MODEL", "ASK_DAILY_LIMIT", "TELEGRAM_ASK_ENABLED", "TELEGRAM_ASK_BOT_TOKEN",
            "ASK_ACCOUNT_CARDS_ENABLED"} <= set(names)
    return names + ["TOSS_CLIENT_ID", "TOSS_CLIENT_SECRET"]


def _redeliver(tmp_path: Path, local_env: str, server_env: str | None) -> tuple[subprocess.CompletedProcess, Path, Path]:
    pc, home = tmp_path / "pc", tmp_path / "server-home"
    repo = home / "My_macro_dashboard_v2"
    pc.mkdir()
    repo.mkdir(parents=True)
    (tmp_path / "tmp").mkdir()
    (pc / ".env").write_text(local_env, encoding="utf-8")
    if server_env is not None:
        (repo / ".env").write_text(server_env, encoding="utf-8")
        (repo / ".env").chmod(0o600)
    bin_dir, log = tmp_path / "ssh-bin", tmp_path / "ssh.log"
    tools._write_exec(bin_dir / "ssh", _FAKE_SSH)
    env = {**os.environ, "PATH": f"{bin_dir}:{os.environ['PATH']}", "FAKE_SERVER_HOME": str(home), "FAKE_SSH_LOG": str(log),
           "TMPDIR": str(tmp_path / "tmp")}
    result = subprocess.run(["bash", "-c", _env_redelivery_block()], cwd=pc, env=env, capture_output=True, text=True, timeout=60)
    assert log.read_text(encoding="utf-8").split() == ["ubuntu@my-macro-app"], "Tailscale SSH 한 번"
    assert list((tmp_path / "tmp").iterdir()) == [], "PC의 걸러 낸 사본은 지웁니다"
    return result, repo, pc


def _deploy_unwanted_patterns() -> list[str]:
    text = (ROOT / "scripts/vultr/deploy.sh").read_text(encoding="utf-8")
    loop = text[text.index("for name in DATABASE_PORT"):text.index("; do", text.index("for name in DATABASE_PORT"))]
    return [w.strip("'") for w in loop.replace("\\\n", " ").split()[3:]]


def test_OPS1_서버_env를_다시_전달해도_서버_전용_줄은_서버의_값_그대로_남고_먼저_백업한다(tmp_path):
    server_only = _server_only_names()
    server_values = {n: f"server-{n.lower().replace('_', '-')}-value" for n in server_only}
    server_env = ("OWNER_EMAIL=owner@example.invalid\nAPP_PASSWORD=old-app-password-value\nFRED_API_KEY=fred-old-value\n"
                  + "".join(f"{n}={v}\n" for n, v in server_values.items()))
    # 로컬 .env — 서버 전용 이름은 빈 값(.env.example 모양 — 토스 키는 로컬에 두지 않음)이거나 다른 값, 적지 않는 이름·PC 전용 값이 섞여 있고 끝 줄바꿈이 없음
    local_env = (f"OWNER_EMAIL=owner@example.invalid\nAPP_PASSWORD={SECRET}\nFRED_API_KEY=fred-new-value\n"
                 "DATABASE_PORT=5434\nBACKEND_PORT=8082\nCOLLECTOR_PORT=8002\nFRONTEND_PORT=3002\nLOCAL_NO_LOGIN=true\nFRONTEND_ORIGIN=http://x\n"
                 "PUBLIC_URL=http://x\nAWS_INSTANCE_ID=i-0123456789abcdef0\nPAPER_ENABLED=false\nCOOKIE_SECURE=false\n"
                 "TAILNET_DOMAIN=example.ts.net\nVULTR_API_KEY=pc-vultr-key-value\nTAILSCALE_AUTH_KEY=pc-tailscale-key-value\n"
                 "TOSS_CLIENT_ID=\nTOSS_CLIENT_SECRET=\nTOSS_TRADING_ENABLED=local-should-not-win\nREAL_TRADE_ENABLED=\n"
                 "ASK_ENABLED=\nASK_MODEL=local-ask-model-should-not-win\nTELEGRAM_ASK_BOT_TOKEN=local-ask-bot-should-not-win\n"
                 "TELEGRAM_BOT_TOKEN=local-telegram-should-not-win\nexport BROWSER_FETCH_TOKEN=local-browser-should-not-win")

    result, repo, _ = _redeliver(tmp_path, local_env, server_env)

    assert result.returncode == 0, result.stderr
    new_text = (repo / ".env").read_text(encoding="utf-8")
    names = _env_names(new_text)
    assert len(names) == len(set(names)), f"같은 이름이 두 번: {sorted(n for n in names if names.count(n) > 1)}"
    values = _env_values(new_text)
    for name in server_only:
        assert values.get(name) == server_values[name], f"{name}: 서버 전용 줄은 서버의 값 그대로(OPS-1)"
    assert values["FRED_API_KEY"] == "fred-new-value" and values["APP_PASSWORD"] == SECRET, "로컬에서 옮기는 줄은 로컬 값"
    assert "PAPER_ENABLED" not in values and "COOKIE_SECURE" not in values, "로컬의 false는 옮기지 않음(서버는 비우면 켜짐·Secure)"
    for pattern in _deploy_unwanted_patterns():
        assert not any(re.fullmatch(pattern, n) for n in names), f"deploy.sh가 막는 이름이 들어감: {pattern}"
    assert (repo / ".env").stat().st_mode & 0o777 == 0o600
    backups = sorted(repo.glob(".env.bak-*"))
    assert len(backups) == 1 and backups[0].read_text(encoding="utf-8") == server_env, "바꾸기 전 서버 .env를 그대로 떠 둠"
    assert backups[0].stat().st_mode & 0o777 == 0o600
    assert not (repo / ".env.new").exists()
    output = result.stdout + result.stderr
    for value in [SECRET, *server_values.values(), "pc-vultr-key-value"]:
        assert value not in output, "값은 화면에 찍지 않습니다"
    assert "경고" not in output, "빠진 이름 없음"


def test_OPS1_서버에서_일부러_적은_PAPER_ENABLED와_COOKIE_SECURE는_남고_빠지는_이름은_이름만_알린다(tmp_path):
    server_env = ("APP_PASSWORD=old\nCOMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nPAPER_ENABLED=false\nCOOKIE_SECURE=false\n"
                  "KIS_APP_KEY=server-kis-key-value\nTOSS_CLIENT_SECRET=server-toss-secret-value\n")
    local_env = f"APP_PASSWORD={SECRET}\nPAPER_ENABLED=false\nCOOKIE_SECURE=false\n"

    result, repo, _ = _redeliver(tmp_path, local_env, server_env)

    values = _env_values((repo / ".env").read_text(encoding="utf-8"))
    assert values["PAPER_ENABLED"] == "false" and values["COOKIE_SECURE"] == "false", "정비 때 서버에서 적은 값은 서버 것 그대로"
    assert values["TOSS_CLIENT_SECRET"] == "server-toss-secret-value" and values["APP_PASSWORD"] == SECRET
    assert "KIS_APP_KEY" not in values
    output = result.stdout + result.stderr
    assert "경고" in output and "KIS_APP_KEY" in output, "새 .env에서 빠진 이름을 알림"
    assert "server-kis-key-value" not in output and "server-toss-secret-value" not in output
    assert len(list(repo.glob(".env.bak-*"))) == 1, "되살릴 수 있게 백업"


def test_OPS1_서버_env가_없으면_다시_전달하지_않고_아무것도_만들지_않는다(tmp_path):
    result, repo, _ = _redeliver(tmp_path, f"APP_PASSWORD={SECRET}\n", None)
    assert "서버 .env가 없습니다" in result.stderr
    assert sorted(p.name for p in repo.iterdir()) == []


# OPS-3: 수집기 스위치(비상 끄기 3단계)를 끈 뒤 켜진(LIVE) 상태가 남으면, 스위치를 되돌리고 배포하는 것만으로 확인 글자·비밀번호 없이 주문이
# 다시 나갔습니다. 백엔드는 이제 그때 이상 멈춤(collector-disabled)으로 두고, 문서는 다시 켤 때 스위치를 되돌린 뒤 화면의 멈춤 해제를 거치게 적습니다.
def test_OPS3_비상_끄기는_화면_끄기가_먼저이고_수집기_스위치를_끈_뒤에는_멈춤_해제로_다시_켠다고_적는다():
    text = (ROOT / "docs/DEVELOPMENT.md").read_text(encoding="utf-8")
    start = text.index("**비상 끄기**")
    section = text[start:text.index("\n### ", start)]
    assert section.index("1. 화면") < section.index("2. 화면이 안 열리면") < section.index("3. 그래도 안 되면")
    assert "collector-disabled" in section, "수집기 스위치를 끄면 백엔드가 이상 멈춤으로 둠"
    assert "멈춤 해제" in section and "확인 글자" in section, "다시 켤 때는 화면의 멈춤 해제(확인 글자 + 비밀번호)"
    assert "'켜는 순서' 2부터" not in section, "스위치를 되돌리고 배포만 하면 확인 없이 매매가 이어진다는 옛 안내"
    step3 = section[section.index("3. 그래도 안 되면"):section.index("4. ", section.index("3. 그래도 안 되면"))]
    assert "/toss/trading/status" in step3, "3단계 뒤 수집기 스위치가 꺼졌는지(enabled false·reason disabled) 확인"


# --------------------------------------------------------------------------- reboot-check.sh(ADR 0023 개정 2026-11-12)
@pytest.fixture()
def reboot_root(tmp_path):
    """서버 역할의 저장소 최상위 — reboot-check.sh(+ cron 길이 부르는 disk-check.sh)·db-common.sh와 서버 .env(Vultr 덧붙임 + 운영 텔레그램 봇)."""
    root = tmp_path / "My_macro_dashboard_v2"
    (root / "scripts/vultr").mkdir(parents=True)
    for name in ("reboot-check.sh", "disk-check.sh", "notify-common.sh", "pkg-state.sh"):
        shutil.copy(ROOT / "scripts/vultr" / name, root / "scripts/vultr" / name)
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / ".env").write_text(f"COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nTELEGRAM_BOT_TOKEN={TG_TOKEN}\n"
                               f"TELEGRAM_CHAT_ID={TG_CHAT}\nDATABASE_PASSWORD={SECRET}\n", encoding="utf-8")
    return root


def _reboot_flag(tmp_path, *pkgs: str) -> dict[str, str]:
    flag = tmp_path / "reboot-required"
    flag.write_text("*** System restart required ***\n", encoding="utf-8")
    if pkgs:
        (tmp_path / "reboot-required.pkgs").write_text("".join(f"{p}\n" for p in pkgs), encoding="utf-8")
    return {"REBOOT_REQUIRED_FILE": str(flag)}


def _reboot_check(root: Path, fakes, *args: str, **extra: str) -> subprocess.CompletedProcess:
    return subprocess.run(["bash", str(root / "scripts/vultr/reboot-check.sh"), *args], cwd=root, env=tools._env(fakes, **extra),
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


def _livepatch_json(*, supported="supported", check="checked", state="nothing-to-apply", due_days: int | None = 400,
                    checked_hours_ago: float = 1) -> str:
    from datetime import datetime, timedelta, timezone
    last = (datetime.now(timezone.utc) - timedelta(hours=checked_hours_ago)).strftime("%Y-%m-%dT%H:%M:%SZ")
    entry = {"Kernel": "6.8.0-149.149-generic", "Running": True, "Supported": supported,
             "Livepatch": {"CheckState": check, "State": state}}
    if due_days is not None:
        entry["UpgradeRequiredDate"] = (datetime.now(timezone.utc).date() + timedelta(days=due_days)).isoformat()
    return json.dumps({"Last-Check": last, "Status": [{"Kernel": "6.8.0-146-generic", "Running": False}, entry]})


def _curls(fakes) -> list[str]:
    return [c for c in tools._calls(fakes) if c.startswith("curl ")]


def test_reboot_check는_이상이_없으면_알리지_않고_syslog에만_남긴다(reboot_root, fakes):
    result = _reboot_check(reboot_root, fakes)
    assert result.returncode == 0, result.stderr
    assert _curls(fakes) == []
    logs = [c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-reboot-check")]
    assert len(logs) == 1 and "재부팅 필요 없음" in logs[0] and "Livepatch 정상(커널 6.8.0-149.149-generic, 기한 2099-01-01)" in logs[0]
    assert "user.warning" not in logs[0]


def test_reboot_check는_재부팅이_필요하면_패키지와_권장_시각을_운영_봇으로_한_통_알리고_비밀값은_인자에_남기지_않는다(reboot_root, fakes, tmp_path):
    result = _reboot_check(reboot_root, fakes, **_reboot_flag(tmp_path, "linux-image-6.8.0-150-generic", "linux-base",
                                                              "linux-base"))
    assert result.returncode == 0, result.stderr
    curls = _curls(fakes)
    assert len(curls) == 1 and "-K -" in curls[0] and "--max-time" in curls[0]
    log = fakes[1].read_text(encoding="utf-8")
    assert "text=[운영 서버] 재부팅 필요\n\n사유\n• 재부팅 필요(패키지: linux-base, linux-image-6.8.0-150-generic)\n\n" in log, "패키지는 겹치지 않게 한 번씩"
    assert "할 일 — 재부팅(16:00~21:00 KST)\n1. " in log
    assert TG_TOKEN not in log and TG_CHAT not in log, "토큰·채팅 ID가 curl 인자(서버 ps)에 남았습니다"
    assert f'url = "https://api.telegram.org/bot{TG_TOKEN}/sendMessage"' in _curl_config(fakes)
    assert TG_TOKEN not in result.stdout + result.stderr and SECRET not in result.stdout + result.stderr


def test_QA_1141_재부팅_안내는_정해_둔_결정_시각을_말하지_않는다(reboot_root, fakes, tmp_path):
    """결정 시각은 모의 매매 설정이 정합니다(한국은 개장 전 결정으로 옮김) — 안내에 숫자를 두면 옛 시각이 남습니다. 권장 창은 그대로입니다."""
    flag = _reboot_flag(tmp_path, "linux-base")
    summary = _reboot_check(reboot_root, fakes, "--summary", **flag).stdout
    assert _reboot_check(reboot_root, fakes, **flag).returncode == 0
    alert = fakes[1].read_text(encoding="utf-8")
    assert "16:00~21:00 KST" in summary and "배포 창" in summary
    assert "22:30" not in summary and "22:30" not in alert
    assert "정기 결정" in alert and "한국 결정" not in alert
    # 미국 결정은 서머타임이면 21:45 KST라 권장 창 안입니다 — 창이 결정까지 피한다고 말하지 않고 표를 보게 합니다.
    for text in (summary, alert):
        assert "한국 장·미국 장을 피" in text and "정기 결정은 DEVELOPMENT §7 '배포 창' 표에서 시각을 보고 피" in text


def test_ADR0053_커널_설치가_덜_끝났으면_재부팅하라고_하지_않고_마저_끝내라고_알린다(reboot_root, fakes, tmp_path):
    """주간 유지보수는 같은 상태에서 "재부팅하지 않음"이라고 멈춥니다 — 매일 점검이 "재부팅 필요"라고 하면 부팅하지 못할 커널로 재부팅하게 됩니다."""
    extra = {**_reboot_flag(tmp_path, "linux-image-6.8.0-fake2-generic"), "FAKE_DPKG_UNFINISHED": "linux-image-6.8.0-fake2-generic"}
    summary = _reboot_check(reboot_root, fakes, "--summary", **extra).stdout
    assert "커널 설치가 덜 끝남(linux-image) — 끝내기 전에는 재부팅하지 않기" in summary
    assert "먼저 sudo dpkg --configure -a, 그다음 sudo apt-get -f install" in summary and "재부팅은 16:00" not in summary
    assert _reboot_check(reboot_root, fakes, **extra).returncode == 0
    log = fakes[1].read_text(encoding="utf-8")
    assert "text=[운영 서버] 커널 설치가 덜 끝남\n" in log and "• 재부팅 필요(패키지: linux-image-6.8.0-fake2-generic)" in log
    assert "sudo dpkg --configure -a\n   sudo apt-get -f install" in log and "reboot-check.sh --summary" in log
    assert "sudo reboot" not in log and "Server > Restart" not in log


def test_ADR0053_자동_업데이트가_커널을_설치하는_중이면_끝나기를_기다렸다가_판정한다(reboot_root, fakes, tmp_path):
    busy = Path(f"{fakes[1]}.dpkg-busy")
    extra = {**_reboot_flag(tmp_path, "linux-base"), "FAKE_DPKG_BUSY": "linux-image-generic"}
    busy.write_text("3\n", encoding="utf-8")
    assert _reboot_check(reboot_root, fakes, **extra).returncode == 0
    log = fakes[1].read_text(encoding="utf-8")
    assert busy.read_text(encoding="utf-8").strip() == "0", "세 번 덜 끝난 모양을 보고 네 번째에 끝난 것을 봄"
    assert "text=[운영 서버] 재부팅 필요\n" in log and "덜 끝남" not in log
    busy.write_text("99\n", encoding="utf-8")
    assert "커널 설치가 덜 끝남" in _reboot_check(reboot_root, fakes, "--summary", **extra).stdout
    assert busy.read_text(encoding="utf-8").strip() == "98", "배포 끝의 한 줄 요약은 기다리지 않음"


def test_reboot_check는_같은_날_같은_알림을_다시_보내지_않는다(reboot_root, fakes, tmp_path):
    flag = _reboot_flag(tmp_path, "linux-base")
    assert _reboot_check(reboot_root, fakes, **flag).returncode == 0
    assert _reboot_check(reboot_root, fakes, **flag).returncode == 0
    assert len(_curls(fakes)) == 1, "cron을 손으로 다시 돌려도 하루 한 통"
    assert (reboot_root / "backups/.reboot-check-sent").is_file()
    # 사유가 바뀌면(새 패키지) 같은 날이라도 다시 알립니다.
    (tmp_path / "reboot-required.pkgs").write_text("linux-base\nlinux-image-6.8.0-151-generic\n", encoding="utf-8")
    assert _reboot_check(reboot_root, fakes, **flag).returncode == 0
    assert len(_curls(fakes)) == 2


def test_reboot_check는_알림이_실패하면_보낸_기록을_남기지_않아_다음_실행에_다시_보낸다(reboot_root, fakes, tmp_path):
    flag = _reboot_flag(tmp_path)
    failed = _reboot_check(reboot_root, fakes, FAKE_CURL_RC="7", **flag)
    assert failed.returncode == 0, "cron 스크립트는 늘 0 — 실패는 syslog에"
    assert not (reboot_root / "backups/.reboot-check-sent").exists()
    assert any("텔레그램 알림을 보내지 못함" in c for c in tools._calls(fakes))
    assert _reboot_check(reboot_root, fakes, **flag).returncode == 0
    assert len(_curls(fakes)) == 2


def test_reboot_check는_텔레그램_값이_없으면_보내지_않고_syslog에_남긴다(reboot_root, fakes, tmp_path):
    (reboot_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n", encoding="utf-8")
    result = _reboot_check(reboot_root, fakes, **_reboot_flag(tmp_path))
    assert result.returncode == 0
    assert _curls(fakes) == []
    assert any("텔레그램 값이 없어" in c for c in tools._calls(fakes))


@pytest.mark.parametrize(("lp", "expected", "reboot"), [
    (dict(supported="unsupported"), "Livepatch가 지금 커널(6.8.0-149.149-generic)을 지원하지 않음(unsupported)", False),
    (dict(state="apply-failed"), "Livepatch 실패(점검 checked · 적용 apply-failed)", False),
    (dict(check="check-failed"), "Livepatch 실패(점검 check-failed · 적용 nothing-to-apply)", False),
    (dict(due_days=10), "Livepatch 지원 기한 임박(", True),
    (dict(due_days=-1), "Livepatch 지원 기한이 지남(", True),
    (dict(checked_hours_ago=72), "Livepatch 마지막 점검이 72시간 전", False),
], ids=["지원_안_됨", "적용_실패", "점검_실패", "기한_임박", "기한_지남", "점검_멈춤"])
def test_reboot_check는_Livepatch가_이상하면_사유를_알린다(reboot_root, fakes, lp, expected, reboot):
    result = _reboot_check(reboot_root, fakes, "--summary", FAKE_LP_JSON=_livepatch_json(**lp))
    assert result.returncode == 0, result.stderr
    line = result.stdout.strip()
    assert line.startswith("경고: ") and expected in line, line
    assert ("16:00~21:00 KST" in line) is reboot, "재부팅으로 풀리는 사유일 때만 권장 재부팅 시각을 붙입니다"
    assert _curls(fakes) == [], "--summary는 알리지 않습니다"


def test_reboot_check는_지금_돌고_있는_커널의_항목을_본다(reboot_root, fakes):
    result = _reboot_check(reboot_root, fakes, "--summary", FAKE_LP_JSON=_livepatch_json())
    assert result.stdout.strip().startswith("재부팅 필요 없음 · Livepatch 정상(커널 6.8.0-149.149-generic, 기한 ")


@pytest.mark.parametrize("extra", [dict(FAKE_LP_RC="1"), dict(FAKE_LP_JSON="not json"), dict(FAKE_LP_JSON='{"Status": []}')],
                         ids=["명령_실패", "JSON_아님", "항목_없음"])
def test_reboot_check는_Livepatch_상태를_읽지_못하면_그렇게_알린다(reboot_root, fakes, extra):
    result = _reboot_check(reboot_root, fakes, "--summary", **extra)
    assert result.returncode == 0
    assert result.stdout.strip().startswith("경고: Livepatch 상태를 읽지 못함(")


def test_QA417_reboot_check는_Livepatch_상태를_한_번_못_읽어도_다시_물어_정상이면_알리지_않는다(reboot_root, fakes, tmp_path):
    # 2026-11-13 16:10 KST cron에서 한 번만 실패(원인 미확인)해 재부팅 알림에 '읽지 못함'이 섞였고, 바로 뒤에는 늘 읽혔음.
    result = _reboot_check(reboot_root, fakes, FAKE_LP_FAIL_TIMES="1")
    assert result.returncode == 0, result.stderr
    assert _curls(fakes) == [], "한 번 실패는 다시 물어 넘깁니다"
    assert any("Livepatch 정상" in c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-reboot-check"))


def test_QA417_reboot_check는_Livepatch를_끝내_못_읽으면_마지막_오류_첫_줄을_사유에_남긴다(reboot_root, fakes):
    result = _reboot_check(reboot_root, fakes, "--summary", FAKE_LP_FAIL_TIMES="9")
    assert result.returncode == 0
    assert "Livepatch 상태를 읽지 못함(canonical-livepatch status 3번 실패: error: daemon busy (call 3)" in result.stdout


@pytest.mark.parametrize("args", [(), ("--summary",), ("--summary-if-server",)], ids=["cron", "deploy_요약", "make_status"])
def test_QA417_reboot_check는_root가_아니면_Livepatch_상태를_sudo_n으로_읽는다(reboot_root, fakes, args):
    # 2026-11-13~18 cron(16:10 KST)에서 늘 'is not a snap cgroup'으로 실패 — 사용자 세션 버스가 없는 cron 자리에서는 root가 아닌 사용자의
    # snap 실행이 실패하고, root(sudo)로는 읽힘(2026-11-20 서버 재현). 세 경로가 같은 판정이어야 합니다.
    result = _reboot_check(reboot_root, fakes, *args, FAKE_LP_NEEDS_ROOT="1")
    assert result.returncode == 0, result.stderr
    out = result.stdout + "\n".join(c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-reboot-check"))
    assert "Livepatch 정상(커널 6.8.0-149.149-generic" in out and "읽지 못함" not in out
    assert _curls(fakes) == []


def test_QA417_reboot_check는_sudo_n이_안_되면_지금처럼_그냥_부른다(reboot_root, fakes):
    result = _reboot_check(reboot_root, fakes, "--summary", FAKE_SUDO="no")
    assert result.returncode == 0, result.stderr
    assert result.stdout.strip().startswith("재부팅 필요 없음 · Livepatch 정상(")


def test_QA417_reboot_check는_끝내_못_읽으면_지금과_같은_경고를_알린다(reboot_root, fakes):
    result = _reboot_check(reboot_root, fakes, FAKE_SUDO="no", FAKE_LP_NEEDS_ROOT="1")
    assert result.returncode == 0, result.stderr
    sent = _curls(fakes)
    assert len(sent) == 1
    assert "Livepatch 상태를 읽지 못함(canonical-livepatch status 3번 실패: /system.slice/cron.service is not a snap cgroup" in \
        "\n".join(tools._calls(fakes))
    summary = _reboot_check(reboot_root, fakes, "--summary", FAKE_LP_RC="1")
    assert summary.stdout.strip().startswith("경고: Livepatch 상태를 읽지 못함(canonical-livepatch status 3번 실패: error: fake livepatch rc=1")


def test_reboot_check_알림은_재부팅이면_따라_할_실행_단계를_함께_보낸다(reboot_root, fakes, tmp_path):
    assert _reboot_check(reboot_root, fakes, **_reboot_flag(tmp_path, "libc6")).returncode == 0
    sent = fakes[1].read_text(encoding="utf-8")   # 알림 글은 여러 줄 — 기록 파일 전체에서 봅니다
    for step in ("할 일 — 재부팅(16:00~21:00 KST)", "Server > Restart", "   ssh ubuntu@my-macro-app\n   sudo reboot",
                 "bash scripts/vultr/reboot-check.sh --summary", "sudo bash scripts/vultr/tailscale-up.sh", "재부팅해 줘"):
        assert step in sent, step
    assert "할 일 — Livepatch 확인" not in sent


def test_reboot_check_알림은_Livepatch만_이상하면_확인_단계만_보낸다(reboot_root, fakes):
    assert _reboot_check(reboot_root, fakes, FAKE_LP_JSON=_livepatch_json(supported="unsupported")).returncode == 0
    sent = fakes[1].read_text(encoding="utf-8")
    assert "text=[운영 서버] Livepatch 확인 필요\n\n사유\n• " in sent and "할 일 — Livepatch 확인\n1. " in sent and "canonical-livepatch status; pro status" in sent and "Livepatch 확인해 줘" in sent
    assert "sudo reboot" not in sent


def test_reboot_check_요약은_실행_단계_없이_한_줄이다(reboot_root, fakes, tmp_path):
    result = _reboot_check(reboot_root, fakes, "--summary", **_reboot_flag(tmp_path, "libc6"))
    assert result.stdout.count("\n") == 1 and "실행" not in result.stdout


def test_reboot_check는_summary_if_server면_서버가_아닐_때_아무것도_찍지_않는다(reboot_root, fakes, tmp_path):
    (reboot_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml\n", encoding="utf-8")
    result = _reboot_check(reboot_root, fakes, "--summary-if-server", **_reboot_flag(tmp_path))
    assert result.returncode == 0 and result.stdout == "" and result.stderr == ""
    (reboot_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n", encoding="utf-8")
    result = _reboot_check(reboot_root, fakes, "--summary-if-server", **_reboot_flag(tmp_path))
    assert result.stdout.strip().startswith("경고: 재부팅 필요")


def test_reboot_check는_모르는_인자면_2로_끝난다(reboot_root, fakes):
    assert _reboot_check(reboot_root, fakes, "--now").returncode == 2


@needs_make
def test_make_status와_deploy는_재부팅_필요_여부를_같은_줄로_판정한다(server, fakes, tmp_path):
    here, _ = server
    flag = _reboot_flag(tmp_path, "linux-base")
    deployed = _deploy(server, fakes, **flag)
    assert deployed.returncode == 0, deployed.stderr
    status = subprocess.run([REAL_MAKE, "--no-print-directory", "-C", str(here), "-f", str(ROOT / "Makefile"), "status"],
                            env=tools._env(fakes, FAKE_CURL_RC="7", **flag), capture_output=True, text=True,
                            encoding="utf-8", errors="replace", timeout=60)
    assert status.returncode == 0, status.stdout + status.stderr
    def pick(out: str) -> list[str]:
        return [line.strip() for line in out.splitlines() if "재부팅" in line and line.startswith("경고")]

    assert len(pick(deployed.stdout)) == 1 and "재부팅 필요(패키지: linux-base)" in pick(deployed.stdout)[0]
    assert pick(status.stdout) == pick(deployed.stdout), "판정·문구가 두 곳에서 갈라지면 안 됩니다"
    assert not [c for c in tools._calls(fakes) if c.startswith("curl ") and "api.telegram.org" in c], "요약은 알리지 않습니다"


def test_deploy는_재부팅_점검이_실패해도_배포를_실패로_만들지_않는다():
    text = (ROOT / "scripts/vultr/deploy.sh").read_text(encoding="utf-8")
    assert "\nbash scripts/vultr/reboot-check.sh --summary || true\n" in text


# --------------------------------------------------------------------------- disk-check.sh(디스크·inode 알림 — ADR 0023 덧붙임 2026-11-27)
# 사용률은 가짜 df(tests/fake_server_tools.py — FAKE_DF_PCT·FAKE_DF_IPCT)로, docker system df는 가짜 docker의 고정 네 줄로 봅니다.
@pytest.fixture()
def disk_root(tmp_path):
    """서버 역할의 저장소 최상위 — disk-check.sh·notify-common.sh·db-common.sh와 서버 .env(Vultr 덧붙임 + 운영 텔레그램 봇)."""
    root = tmp_path / "My_macro_dashboard_v2"
    (root / "scripts/vultr").mkdir(parents=True)
    for name in ("disk-check.sh", "notify-common.sh"):
        shutil.copy(ROOT / "scripts/vultr" / name, root / "scripts/vultr" / name)
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / ".env").write_text(f"COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nTELEGRAM_BOT_TOKEN={TG_TOKEN}\n"
                               f"TELEGRAM_CHAT_ID={TG_CHAT}\nDATABASE_PASSWORD={SECRET}\n", encoding="utf-8")
    return root


def _disk_check(root: Path, fakes, *args: str, **extra: str) -> subprocess.CompletedProcess:
    return subprocess.run(["bash", str(root / "scripts/vultr/disk-check.sh"), *args], cwd=root, env=tools._env(fakes, **extra),
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


def _disk_logs(fakes) -> list[str]:
    return [c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-disk-check")]


def test_notify_common은_source로만_읽고_토큰을_curl_설정의_stdin으로만_넘긴다():
    text = (ROOT / "scripts/vultr/notify-common.sh").read_text(encoding="utf-8")
    assert text.startswith("# shellcheck shell=bash\n"), "db-common.sh처럼 source로 읽는 파일"
    assert subprocess.run(["bash", "-n", str(ROOT / "scripts/vultr/notify-common.sh")], capture_output=True).returncode == 0
    assert "-K - --data-urlencode" in text and ">/dev/null 2>&1" in text, "설정은 stdin으로, curl의 출력(주소가 실릴 수 있음)은 버림"


def test_disk_check는_임계_아래면_알리지_않고_syslog에만_남긴다(disk_root, fakes):
    result = _disk_check(disk_root, fakes, FAKE_DF_PCT="79", FAKE_DF_IPCT="79")
    assert result.returncode == 0, result.stderr
    assert result.stdout == "" and result.stderr == "", "알림 길은 아무것도 찍지 않습니다(cron)"
    assert _curls(fakes) == []
    logs = _disk_logs(fakes)
    assert len(logs) == 1 and "점검: 디스크: 79% 사용(여유 25.2GB) · inode 79%" in logs[0] and "user.warning" not in logs[0]
    assert not any("system df" in c for c in tools._calls(fakes)), "알릴 때만 docker를 부릅니다"
    assert not (disk_root / "backups/.disk-check-sent").exists()


@pytest.mark.parametrize(("pct", "word", "why"), [("80", "경고", "디스크 80% 이상"), ("89", "경고", "디스크 80% 이상"),
                                                  ("90", "위험", "디스크 90% 이상"), ("100", "위험", "디스크 90% 이상")])
def test_disk_check는_임계를_넘으면_등급과_쓰는_자리를_운영_봇으로_한_통_알리고_비밀값은_인자에_남기지_않는다(disk_root, fakes, pct, word, why):
    (disk_root / "backups").mkdir()
    (disk_root / "backups/macrodash-20261127-080000.sql").write_text("x" * 4096, encoding="utf-8")
    result = _disk_check(disk_root, fakes, FAKE_DF_PCT=pct)
    assert result.returncode == 0, result.stderr
    curls = _curls(fakes)
    assert len(curls) == 1 and "-K -" in curls[0] and "--max-time" in curls[0]
    sent = fakes[1].read_text(encoding="utf-8")
    assert f"text=[운영 서버] 디스크 {word}\n\n지금 상태\n• 디스크 {pct}% 사용(여유 " in sent and "\n• inode 3%\n" in sent
    assert f"• 넘은 기준: {why} (경고 80% · 위험 90%)" in sent
    for part in ("Docker가 쓰는 자리\n", "• Images 9.9GB (회수 가능 1.1GB (11%))", "• Local Volumes 7.7GB (회수 가능 0B (0%))",
                 "• Build Cache 61.2GB (회수 가능 56.8GB)", "백업 폴더(backups/)\n• ", "\n\n할 일\n1. ",
                 "cd ~/My_macro_dashboard_v2 && bash scripts/vultr/disk-check.sh --summary && docker system df",
                 "docker builder prune -f --max-used-space 15GB", "볼륨·쓰는 이미지·backups/는 지우지 않습니다", "디스크 확인해 줘"):
        assert part in sent, part
    assert "읽지 못함" not in sent
    assert TG_TOKEN not in sent and TG_CHAT not in sent, "토큰·채팅 ID가 명령 인자(서버 ps)에 남았습니다"
    assert f'url = "https://api.telegram.org/bot{TG_TOKEN}/sendMessage"' in _curl_config(fakes) and f"chat_id={TG_CHAT}" in _curl_config(fakes)
    assert TG_TOKEN not in result.stdout + result.stderr and SECRET not in sent + result.stdout + result.stderr
    logs = _disk_logs(fakes)
    assert len(logs) == 1 and "user.warning" in logs[0] and f"{word}({why})" in logs[0]
    assert (disk_root / "backups/.disk-check-sent").read_text(encoding="utf-8").split()[1] == ("2" if word == "위험" else "1")


@pytest.mark.parametrize(("ipct", "word"), [("80", "경고"), ("95", "위험")])
def test_disk_check는_디스크가_남아도_inode만_높으면_알린다(disk_root, fakes, ipct, word):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="40", FAKE_DF_IPCT=ipct).returncode == 0
    curls = _curls(fakes)
    assert len(curls) == 1
    assert _texts(fakes)[0].startswith(f"[운영 서버] 디스크 {word}\n\n지금 상태\n• 디스크 40% 사용(여유 72.0GB)\n• inode {ipct}%\n"
                                       f"• 넘은 기준: inode {'90' if word == '위험' else '80'}% 이상 (")


def test_disk_check는_디스크와_inode가_함께_넘으면_둘_다_적고_높은_등급으로_알린다(disk_root, fakes):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="85", FAKE_DF_IPCT="91").returncode == 0
    curls = _curls(fakes)
    assert len(curls) == 1 and _texts(fakes)[0].startswith("[운영 서버] 디스크 위험\n") and "• 넘은 기준: 디스크 80% 이상 · inode 90% 이상 (" in _texts(fakes)[0]


def test_disk_check는_같은_KST_날짜에_두_번_보내지_않고_다음_날은_다시_보낸다(disk_root, fakes):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82").returncode == 0
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="84").returncode == 0, "사용률이 조금 움직여도 같은 날 같은 등급은 한 통"
    assert len(_curls(fakes)) == 1
    assert any("이미 보냄" in c for c in _disk_logs(fakes))
    marker = disk_root / "backups/.disk-check-sent"
    day, level = marker.read_text(encoding="utf-8").split()
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}", day) and level == "1"
    marker.write_text(f"2000-01-01 {level}\n", encoding="utf-8")      # 지난 날에 보낸 기록
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82").returncode == 0
    assert len(_curls(fakes)) == 2


def test_disk_check의_하루_한_번은_KST_날짜로_센다(disk_root, fakes):
    """서버 시간대는 UTC입니다 — 날짜는 TZ=Asia/Seoul로 물어야 합니다. 그 밖의 date 호출은 진짜 date로 넘깁니다."""
    bin_dir, _ = fakes
    tools._write_exec(bin_dir / "date", '#!/usr/bin/env bash\n'
                      'if [ "$1" = "+%F" ]; then [ "${TZ:-}" = Asia/Seoul ] || { echo "TZ=${TZ:-}" >&2; exit 1; }; echo "$FAKE_KST_DAY"; '
                      f'else exec {_REAL_DATE} "$@"; fi\n')
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82", FAKE_KST_DAY="2026-11-27").returncode == 0
    assert (disk_root / "backups/.disk-check-sent").read_text(encoding="utf-8") == "2026-11-27 1\n"
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82", FAKE_KST_DAY="2026-11-27").returncode == 0
    assert len(_curls(fakes)) == 1
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82", FAKE_KST_DAY="2026-11-28").returncode == 0
    assert len(_curls(fakes)) == 2


def test_disk_check는_경고로_보낸_날_위험으로_오르면_한_번_더_보내고_내려온_것은_다시_보내지_않는다(disk_root, fakes):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="82").returncode == 0
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="93").returncode == 0
    assert len(_curls(fakes)) == 2 and _texts(fakes)[1].startswith("[운영 서버] 디스크 위험\n")
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="85").returncode == 0
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="95").returncode == 0
    assert len(_curls(fakes)) == 2


def test_disk_check는_알림이_실패하면_보낸_기록을_남기지_않아_다음_실행에_다시_보낸다(disk_root, fakes):
    failed = _disk_check(disk_root, fakes, FAKE_DF_PCT="91", FAKE_CURL_RC="7")
    assert failed.returncode == 0, "늘 0 — 실패는 syslog에"
    assert not (disk_root / "backups/.disk-check-sent").exists()
    assert any("텔레그램 알림을 보내지 못함" in c for c in _disk_logs(fakes))
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="91").returncode == 0
    assert len(_curls(fakes)) == 2 and (disk_root / "backups/.disk-check-sent").is_file()


@pytest.mark.parametrize("env_lines", ["", "TELEGRAM_BOT_TOKEN=\nTELEGRAM_CHAT_ID=1\n", f"TELEGRAM_BOT_TOKEN={TG_TOKEN}\n"])
def test_disk_check는_텔레그램_값이_하나라도_없으면_보내지_않고_syslog에_남긴다(disk_root, fakes, env_lines):
    (disk_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n" + env_lines, encoding="utf-8")
    result = _disk_check(disk_root, fakes, FAKE_DF_PCT="91")
    assert result.returncode == 0
    assert _curls(fakes) == []
    assert any("텔레그램 값이 없어" in c for c in _disk_logs(fakes))
    assert not (disk_root / "backups/.disk-check-sent").exists()


def test_disk_check는_docker_크기를_읽지_못해도_그렇게_적어_알린다(disk_root, fakes):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="91", FAKE_DOCKER_FAIL="system df").returncode == 0
    assert len(_curls(fakes)) == 1
    assert "Docker가 쓰는 자리\n• 읽지 못함\n" in fakes[1].read_text(encoding="utf-8")


@pytest.mark.parametrize(("extra", "sent"), [
    (dict(DISK_WARN_PCT="70", DISK_CRIT_PCT="75"), "위험"),
    (dict(DISK_WARN_PCT="70"), "경고"),
    (dict(DISK_WARN_PCT="95", DISK_CRIT_PCT="99"), None),
    (dict(DISK_WARN_PCT="95", DISK_CRIT_PCT="60"), None),          # 경고 > 위험 — 기본값(80·90)
    (dict(DISK_WARN_PCT="0", DISK_CRIT_PCT="많이"), None),          # 모양이 틀림 — 기본값
], ids=["둘_다_낮춤", "경고만_낮춤", "둘_다_높임", "뒤집힘은_기본값", "틀린_값은_기본값"])
def test_disk_check의_임계는_DISK_WARN_PCT와_DISK_CRIT_PCT를_따른다(disk_root, fakes, extra, sent):
    assert _disk_check(disk_root, fakes, FAKE_DF_PCT="76", **extra).returncode == 0
    curls = _curls(fakes)
    assert (len(curls) == 1 and f"text=[운영 서버] 디스크 {sent}" in curls[0]) if sent else curls == []


def test_disk_check의_임계는_env_파일에서도_읽고_환경변수가_먼저다(disk_root, fakes):
    with (disk_root / ".env").open("a", encoding="utf-8") as env_file:
        env_file.write("DISK_WARN_PCT=70\nDISK_CRIT_PCT=75\n")        # cron에는 셸 환경변수가 없습니다
    assert "위험(디스크 75% 이상)" in _disk_check(disk_root, fakes, "--summary", FAKE_DF_PCT="76").stdout
    assert _disk_check(disk_root, fakes, "--summary", FAKE_DF_PCT="76", DISK_CRIT_PCT="90").stdout.count("경고(디스크 70% 이상)") == 1


@pytest.mark.parametrize(("extra", "line"), [
    (dict(), "디스크: 42% 사용(여유 69.6GB) · inode 3%"),
    (dict(FAKE_DF_PCT="80"), "경고: 디스크 80% 사용(여유 24.0GB) · inode 3% — 경고(디스크 80% 이상), DEVELOPMENT §7 '디스크'"),
    (dict(FAKE_DF_PCT="97", FAKE_DF_IPCT="88"),
     "경고: 디스크 97% 사용(여유 3.6GB) · inode 88% — 위험(디스크 90% 이상 · inode 80% 이상), DEVELOPMENT §7 '디스크'"),
    (dict(FAKE_DF_NO_INODE="1"), "디스크: 42% 사용(여유 69.6GB) · inode 모름"),
    (dict(FAKE_DF_RC="1"), "경고: 디스크 사용률을 읽지 못했습니다(df -P /)"),
], ids=["정상", "경고", "위험", "inode_모름", "df_실패"])
def test_disk_check_요약은_알리지_않고_한_줄만_찍는다(disk_root, fakes, extra, line):
    result = _disk_check(disk_root, fakes, "--summary", **extra)
    assert result.returncode == 0 and result.stderr == ""
    assert result.stdout == line + "\n"
    assert tools._calls(fakes) == [], "요약은 알림·syslog·docker 없이 df만"
    assert not (disk_root / "backups").exists()


def test_disk_check는_디스크를_읽지_못하면_알리지_않고_syslog에_경고로_남긴다(disk_root, fakes):
    result = _disk_check(disk_root, fakes, FAKE_DF_RC="1")
    assert result.returncode == 0 and result.stdout == ""
    assert _curls(fakes) == []
    logs = _disk_logs(fakes)
    assert len(logs) == 1 and "user.warning" in logs[0] and "읽지 못했습니다" in logs[0]


def test_disk_check는_summary_if_server면_서버가_아닐_때_아무것도_찍지_않는다(disk_root, fakes):
    (disk_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml\n", encoding="utf-8")
    result = _disk_check(disk_root, fakes, "--summary-if-server", FAKE_DF_PCT="95")
    assert result.returncode == 0 and result.stdout == "" and result.stderr == "", "PC의 디스크는 보지 않습니다"
    (disk_root / ".env").unlink()
    result = _disk_check(disk_root, fakes, "--summary-if-server", FAKE_DF_PCT="95")
    assert result.returncode == 0 and result.stdout == "" and result.stderr == "", ".env가 없어도 조용합니다"
    (disk_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n", encoding="utf-8")
    result = _disk_check(disk_root, fakes, "--summary-if-server", FAKE_DF_PCT="95")
    assert result.stdout.startswith("경고: 디스크 95% 사용") and result.stdout.count("\n") == 1
    assert tools._calls(fakes) == []


def test_disk_check는_모르는_인자면_2로_끝난다(disk_root, fakes):
    assert _disk_check(disk_root, fakes, "--now").returncode == 2
    assert tools._calls(fakes) == []


def _disk_lines(out: str) -> list[str]:
    return [line for line in out.splitlines() if "디스크" in line and "사용" in line]


def test_reboot_check의_cron_길은_디스크_점검도_불러_임계를_넘으면_따로_한_통_알린다(reboot_root, fakes, tmp_path):
    """새 cron 줄 없이 매일 16:10 KST의 reboot-check cron에 얹습니다 — 재부팅 쪽에 걸린 것이 없어 일찍 끝나는 날에도 디스크는 봅니다."""
    result = _reboot_check(reboot_root, fakes, FAKE_DF_PCT="91")
    assert result.returncode == 0 and result.stdout == "" and result.stderr == ""
    curls = _curls(fakes)
    assert len(curls) == 1 and _texts(fakes)[0].startswith("[운영 서버] 디스크 위험\n\n지금 상태\n• 디스크 91% 사용")
    assert len([c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-reboot-check")]) == 1, "재부팅 점검의 기록은 그대로"
    # 재부팅 알림과 디스크 알림은 따로 한 통씩, 보낸 기록도 따로입니다.
    assert _reboot_check(reboot_root, fakes, FAKE_DF_PCT="91", **_reboot_flag(tmp_path, "linux-base")).returncode == 0
    curls = _curls(fakes)
    assert len(curls) == 2 and "• 재부팅 필요(패키지: linux-base)" in _texts(fakes)[1] and "디스크" not in _texts(fakes)[1]
    assert (reboot_root / "backups/.disk-check-sent").is_file() and (reboot_root / "backups/.reboot-check-sent").is_file()


@pytest.mark.parametrize("args", [("--summary",), ("--summary-if-server",)])
def test_reboot_check의_요약은_디스크_점검을_부르지_않는다(reboot_root, fakes, args):
    result = _reboot_check(reboot_root, fakes, *args, FAKE_DF_PCT="95")
    assert result.returncode == 0 and result.stdout.count("\n") == 1 and "디스크" not in result.stdout
    assert tools._calls(fakes) == []


@pytest.mark.parametrize("broken", ["없음", "실패", "문법_오류"])
def test_reboot_check는_디스크_점검이_없거나_실패해도_동작과_종료_코드가_그대로다(reboot_root, fakes, tmp_path, broken):
    script = reboot_root / "scripts/vultr/disk-check.sh"
    if broken == "없음":
        script.unlink()
    else:
        script.write_text("#!/usr/bin/env bash\necho boom >&2\nexit 3\n" if broken == "실패" else "if then fi (\n", encoding="utf-8")
    quiet = _reboot_check(reboot_root, fakes, FAKE_DF_PCT="95")
    assert quiet.returncode == 0 and quiet.stdout == "" and quiet.stderr == ""
    logs = [c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-reboot-check")]
    assert len(logs) == 1 and "재부팅 필요 없음" in logs[0]
    assert _reboot_check(reboot_root, fakes, FAKE_DF_PCT="95", **_reboot_flag(tmp_path, "linux-base")).returncode == 0
    curls = _curls(fakes)
    assert len(curls) == 1 and "• 재부팅 필요(패키지: linux-base)" in _texts(fakes)[0]
    failed = [c for c in tools._calls(fakes) if c.startswith("logger -t my-macro-disk-check") and "실패" in c]
    assert len(failed) == (0 if broken == "없음" else 2), "실패는 디스크 점검의 태그로 syslog에만"


def test_deploy의_끝_요약은_디스크와_inode_사용률을_disk_check의_한_줄로_찍는다(server, fakes):
    result = _deploy(server, fakes)
    assert result.returncode == 0, result.stderr
    assert _disk_lines(result.stdout) == ["디스크: 42% 사용(여유 69.6GB) · inode 3%"]
    assert result.stdout.index("✓ 배포했습니다") < result.stdout.index("디스크: 42%") < result.stdout.index("마지막 S3 백업")


def test_deploy의_끝_요약은_디스크가_임계를_넘으면_경고를_찍지만_알리지_않고_배포는_성공이다(server, fakes):
    result = _deploy(server, fakes, FAKE_DF_PCT="91", FAKE_DF_IPCT="85")
    assert result.returncode == 0, result.stderr
    assert _disk_lines(result.stdout) == [
        "경고: 디스크 91% 사용(여유 10.8GB) · inode 85% — 위험(디스크 90% 이상 · inode 80% 이상), DEVELOPMENT §7 '디스크'"]
    assert "✓ 배포했습니다" in result.stdout
    assert not [c for c in tools._calls(fakes) if c.startswith("curl ")], "요약은 알리지 않습니다 — 알림은 cron 길에서만"
    assert not (server[0] / "backups/.disk-check-sent").exists()


def test_deploy의_끝_요약은_disk_check가_없으면_예전의_사용률_한_줄로_물러난다(server, fakes):
    here, seed = server
    tools._git(seed, "rm", "-q", "scripts/vultr/disk-check.sh")
    tools._git(seed, "commit", "-q", "-m", "disk-check 없음")
    tools._git(seed, "push", "-q", "origin", "main")
    result = _deploy(server, fakes, FAKE_DF_PCT="55")
    assert result.returncode == 0, result.stderr
    assert not (here / "scripts/vultr/disk-check.sh").exists()
    assert _disk_lines(result.stdout) == ["   디스크: 55% 사용"]
    assert "✓ 배포했습니다" in result.stdout and "마지막 S3 백업" in result.stdout


@needs_make
@pytest.mark.parametrize("pct", ["42", "83"])
def test_make_status와_deploy는_디스크_사용률을_같은_줄로_판정한다(server, fakes, pct):
    here, _ = server
    deployed = _deploy(server, fakes, FAKE_DF_PCT=pct)
    assert deployed.returncode == 0, deployed.stderr
    status = subprocess.run([REAL_MAKE, "--no-print-directory", "-C", str(here), "-f", str(ROOT / "Makefile"), "status"],
                            env=tools._env(fakes, FAKE_CURL_RC="7", FAKE_DF_PCT=pct), capture_output=True, text=True,
                            encoding="utf-8", errors="replace", timeout=60)
    assert status.returncode == 0, status.stdout + status.stderr
    assert len(_disk_lines(deployed.stdout)) == 1 and _disk_lines(deployed.stdout)[0].startswith("경고:") == (pct == "83")
    assert _disk_lines(status.stdout) == _disk_lines(deployed.stdout), "판정·문구가 두 곳에서 갈라지면 안 됩니다"
    assert not [c for c in tools._calls(fakes) if c.startswith("curl ") and "api.telegram.org" in c], "요약은 알리지 않습니다"


@needs_make
def test_make_status는_서버가_아니면_디스크_줄을_찍지_않는다(status_root, fakes):
    result = _make_status(status_root, fakes)                    # .env 없음 — PC
    assert result.returncode == 0, result.stdout + result.stderr
    assert "디스크" not in result.stdout + result.stderr
    (status_root / ".env").write_text("COMPOSE_FILE=docker-compose.yml\nFRONTEND_PORT=3002\n", encoding="utf-8")
    result = _make_status(status_root, fakes)                    # 로컬 .env — Vultr 덧붙임 없음
    assert result.returncode == 0, result.stdout + result.stderr
    assert "디스크" not in result.stdout + result.stderr


# --------------------------------------------------------------------------- inventory.sh(보안 공지 버전 목록, ADR 0046)
# 가짜 docker는 컨테이너 대신 이 기계의 sh(dash)로 컨테이너 스크립트를 돌립니다 — alpine 구역(postgres·backend·frontend·caddy)은 가짜 apk 목록을,
# debian 구역(collector·browser)은 가짜 dpkg-query를 봅니다. 수집기로 넘긴 표준입력은 FAKE_INV_DOC에 남겨 진짜 검증(app.inventory.parse)에
# 통과하는지 봅니다. 값은 모두 가짜입니다(공개 저장소).
_INV_DOCKER = """#!/usr/bin/env bash
echo "docker $*" >> "$FAKE_LOG"
case "$*" in
    "version --format {{.Server.Version}}") echo "90.1.2"; exit 0 ;;
    "compose version --short") echo "v9.1.0"; exit 0 ;;
esac
case " $* " in
    *" exec -T collector python -m app.inventory "*)
        cat > "$FAKE_INV_DOC"
        [ "${FAKE_INGEST_RC:-0}" = 0 ] || { echo "버전 목록을 받지 않음(아무것도 쓰지 않음) — 줄 3: 모르는 생태계" >&2; exit "$FAKE_INGEST_RC"; }
        echo "버전 목록 받음 — 구역 7(ok 7·failed 0·skipped 0) · 구성 요소 30 · 보류 3(보안 2)"; exit 0 ;;
    *" exec -T postgres psql "*)
        [ -z "${FAKE_PSQL_FAIL:-}" ] || exit 2
        echo "99.1"; exit 0 ;;
    *" exec -T "*" sh -s -- "*)
        svc="${*: -1}"
        case " ${FAKE_EXEC_FAIL:-} " in *" $svc "*) cat > /dev/null; echo "service $svc is not running" >&2; exit 1 ;; esac
        case "$svc" in
            collector|browser) unset INV_APK_DB; export INV_OS_RELEASE="${FAKE_OS_DEBIAN:-/nonexistent}" ;;
            *) export INV_OS_RELEASE="${FAKE_OS_ALPINE:-/nonexistent}" ;;
        esac
        exec sh -s -- "$svc" ;;
esac
exit 0
"""
_INV_UNZIP = """#!/usr/bin/env bash
[ "$1 $2" = "-l $INV_APP_JAR" ] || exit 9
cat <<'EOF'
Archive:  app.jar
  Length      Date    Time    Name
---------  ---------- -----   ----
        0  01-01-2026 00:00   BOOT-INF/
        0  01-01-2026 00:00   BOOT-INF/lib/
     1234  01-01-2026 00:00   BOOT-INF/lib/fake-core-1.2.3.jar
     1234  01-01-2026 00:00   BOOT-INF/lib/fake-datatype-jsr310-2.17.0.jar
     1234  01-01-2026 00:00   BOOT-INF/classes/fake/App.class
---------                     -------
     3702                     5 files
EOF
"""
_INV_TOOLS = {
    "docker": _INV_DOCKER,
    "unzip": _INV_UNZIP,
    "node": "#!/usr/bin/env bash\nprintf 'runtime\\tnode\\t90.0.1\\t-\\nnpm\\t@fake/ui\\t1.0.0\\t-\\nnpm\\tfake-next\\t15.0.0-fake\\t-\\n'\n",
    "python": "#!/usr/bin/env bash\nprintf 'pypi\\tfake-pkg\\t1.0\\t-\\nruntime\\tpython\\t3.99.0\\t-\\n'\n",
    "google-chrome": "#!/usr/bin/env bash\n[ -z \"${FAKE_CHROME_EMPTY:-}\" ] || exit 0\necho 'Google Chrome 999.0.1.2 '\n",
    "caddy": "#!/usr/bin/env bash\necho 'v9.8.7 h1:fakehash='\n",
    "uname": "#!/usr/bin/env bash\n[ \"$1\" = -r ] && echo 0.0.1-fake-generic\n",
}
_INV_APK = ("C:Q1fake=\nP:.fake-rundeps\nV:20260101.000000\nA:noarch\n\n"
            "C:Q1fake=\nP:fake-musl\nV:1.0.0-r0\nA:x86_64\no:fake-musl\nF:lib\n\n"
            "C:Q1fake=\nP:fake-ssl3\nV:9.9.9-r1\nA:x86_64\no:fake-ssl\n\n"
            "C:Q1fake=\nP:fake-noorigin\nV:0.1-r0\nA:x86_64\n")
_INV_CHANGELOGS = {
    "fake-ssl-lib": ("fake-ssl (9.9.9-0fake1) fakecode-security; urgency=medium\n"
                     "  * SECURITY UPDATE: fake issue\n    - CVE-2099-0001\n  * SECURITY UPDATE: another\n    - CVE-2099-0002, CVE-2099-0001\n"
                     "  * not a real id: CVE-2099-123 and CVE-2099-12345678\n"),
    "linux-modules-0.0.1-fake-generic": "linux (0.0.1-1.1) fakecode; urgency=medium\n  - CVE-2099-7777\n",
    "linux-image-0.0.1-fake-generic": "linux-signed (0.0.1-1.1) fakecode; urgency=medium\n  * signed (CVE-2099-8888)\n",
    "linux-modules-0.0.0-old-generic": "linux (0.0.0-1.1) fakecode; urgency=medium\n  - CVE-2099-9999\n",
}
_INV_VERSIONS = ("9.9.9", "90.1.2", "9.1.0", "0.90.1", "0.0.1-fake", "99.1", "99.0.1", "1.2.3", "90.0.1", "3.99.0", "999.0.1.2",
                 "9.8.7", "1.0.0-r0", "99.04", "fakecode", "9.99.9", "fakedeb")
# 구역의 /etc/os-release(ADR 0046 덧붙임 2026-11-21 '배포판 보안 추적기') — 호스트·alpine 컨테이너·debian 컨테이너 셋, 따옴표 꼴을 섞음. 값은 가짜.
_INV_OS = {
    "host": 'PRETTY_NAME="Fake Linux 99.04"\nNAME="Fake Linux"\nVERSION_ID="99.04"\nVERSION_CODENAME=fakecode\nID=ubuntu\nID_LIKE=debian\n',
    "alpine": "NAME='Fake Alpine'\nID='alpine'\nVERSION_ID=9.99.9\n",
    "debian": 'ID="debian"\nVERSION_ID="99"\nVERSION_CODENAME=fakedeb\n',
}


@pytest.fixture()
def inv(tmp_path, fakes):
    """서버 역할의 저장소 최상위(inventory.sh·db-common.sh·서버 .env)와 가짜 도구·파일 → (최상위, 환경)."""
    root = tmp_path / "My_macro_dashboard_v2"
    (root / "scripts/vultr").mkdir(parents=True)
    shutil.copy(ROOT / "scripts/vultr/inventory.sh", root / "scripts/vultr/inventory.sh")
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / ".env").write_text(f"COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nDATABASE_PASSWORD={SECRET}\n", encoding="utf-8")
    bin_dir, _ = fakes
    for name, text in _INV_TOOLS.items():
        tools._write_exec(bin_dir / name, text)
    files = tmp_path / "files"
    files.mkdir()
    (files / "installed").write_text(_INV_APK, encoding="utf-8")
    (files / "release").write_text('IMPLEMENTOR="Fake Vendor"\nJAVA_RUNTIME_VERSION="99.0.1+7-LTS"\nJAVA_VERSION="99.0.1"\n',
                                   encoding="utf-8")
    stamp = files / "update-success-stamp"
    stamp.touch()
    os.utime(stamp, (1_795_000_000, 1_795_000_000))
    # 호스트 배포판 패키지의 변경 기록(ADR 0046 덧붙임 2026-11-21) — 가짜 패키지 하나와 가짜 커널 판 둘(실행 중·옛 판). fake-shell은 변경 기록 없음.
    docs = files / "doc"
    for package, text in _INV_CHANGELOGS.items():
        (docs / package).mkdir(parents=True)
        (docs / package / "changelog.Debian.gz").write_bytes(gzip.compress(text.encode("utf-8")))
    for name, text in _INV_OS.items():
        (files / f"os-release-{name}").write_text(text, encoding="utf-8")
    env = tools._env(fakes, FAKE_INV_DOC=str(files / "doc.tsv"), INV_APK_DB=str(files / "installed"),
                     INV_JAVA_RELEASE=str(files / "release"), INV_APP_JAR="/fake/app.jar", INV_APT_STAMP=str(stamp),
                     INV_DOC_DIR=str(docs), INV_OS_RELEASE=str(files / "os-release-host"),
                     FAKE_OS_ALPINE=str(files / "os-release-alpine"), FAKE_OS_DEBIAN=str(files / "os-release-debian"))
    return root, env


def _inventory(inv, *args: str, **extra: str) -> subprocess.CompletedProcess:
    root, env = inv
    return subprocess.run(["bash", str(root / "scripts/vultr/inventory.sh"), *args], cwd=root, env={**env, **extra},
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


def _sent(inv):
    from app import inventory as ingest
    return ingest.parse(Path(inv[1]["FAKE_INV_DOC"]).read_text(encoding="utf-8"))


def _host_calls(fakes) -> list[str]:
    path = Path(f"{fakes[1]}.host")
    return path.read_text(encoding="utf-8").splitlines() if path.exists() else []


def test_inventory는_서버에서_일곱_구역을_모아_수집기_검증을_통과하는_목록을_넘긴다(inv, fakes):
    result = _inventory(inv)

    assert result.returncode == 0, result.stderr
    assert result.stdout == "  버전 목록: 버전 목록 받음 — 구역 7(ok 7·failed 0·skipped 0) · 구성 요소 30 · 보류 3(보안 2)\n"
    sent = _sent(inv)
    assert sent.host_included is True
    assert sent.apt_lists_at.isoformat() == "2026-11-18T11:06:40+00:00", "apt 목록을 마지막으로 받은 시각(파일 시각)"
    assert {name: entry["status"] for name, entry in sent.sections.items()} == dict.fromkeys(
        ["host", "postgres", "backend", "frontend", "collector", "browser", "caddy"], "ok")
    components = set(sent.components)
    assert {
        ("host", "dpkg", "fake-ssl-lib", "9.9.9-0fake1", "fake-ssl"), ("host", "dpkg", "fake-shell", "1:5.0-fake2", "fake-shell"),
        ("host", "dpkg", "fake-nosrc", "2.0-1", "fake-nosrc"), ("host", "runtime", "kernel", "0.0.1-fake-generic", None),
        ("host", "runtime", "docker", "90.1.2", None), ("host", "runtime", "compose", "9.1.0", None),
        ("host", "runtime", "tailscale", "0.90.1", None),
        ("postgres", "runtime", "postgres", "99.1", None), ("postgres", "apk", "fake-musl", "1.0.0-r0", "fake-musl"),
        ("postgres", "apk", "fake-ssl3", "9.9.9-r1", "fake-ssl"), ("postgres", "apk", "fake-noorigin", "0.1-r0", "fake-noorigin"),
        ("backend", "runtime", "jdk", "99.0.1+7-LTS", "Fake Vendor"), ("backend", "maven", "fake-core", "1.2.3", None),
        ("backend", "maven", "fake-datatype-jsr310", "2.17.0", None),
        ("frontend", "runtime", "node", "90.0.1", None), ("frontend", "npm", "@fake/ui", "1.0.0", None),
        ("collector", "runtime", "python", "3.99.0", None), ("collector", "pypi", "fake-pkg", "1.0", None),
        ("collector", "dpkg", "fake-ssl-lib", "9.9.9-0fake1", "fake-ssl"),
        ("browser", "runtime", "chrome", "999.0.1.2", None), ("browser", "dpkg", "fake-shell", "1:5.0-fake2", "fake-shell"),
        ("caddy", "runtime", "caddy", "9.8.7", None), ("caddy", "apk", "fake-musl", "1.0.0-r0", "fake-musl"),
    } <= components
    assert not [c for c in components if c[2] in ("fake-removed", ".fake-rundeps")], "설치 안 된 dpkg 줄·apk 가상 패키지는 빼고"
    assert not [c for c in components if c[1] == "os"], "os 줄은 구성 요소가 아님"
    alpine = {"id": "alpine", "versionId": "9.99.9", "codename": None}
    debian = {"id": "debian", "versionId": "99", "codename": "fakedeb"}
    assert {name: entry.get("os") for name, entry in sent.sections.items()} == {
        "host": {"id": "ubuntu", "versionId": "99.04", "codename": "fakecode"}, "postgres": alpine, "backend": alpine,
        "frontend": alpine, "collector": debian, "browser": debian, "caddy": alpine,
    }, "구역마다 os-release 한 줄(따옴표 꼴은 벗기고 없는 칸은 null)"
    assert not [c for c in components if c[0] in ("collector", "browser") and c[1] == "apk"], "debian 컨테이너는 dpkg"
    assert sorted(sent.pending) == [
        ("fake-engine-cli", "amd64", "5:90.1.2-1~fake", "5:90.1.3-1~fake", "fakecode", False),
        ("fake-esm-lib", "all", "1.0", "1.0+esm1", "fakecode-infra-security", True),
        ("fake-ssl-lib", "amd64", "9.9.9-0fake1", "9.9.9-0fake2", "fakecode-updates,fakecode-security", True),
    ]
    dpkg = "dpkg-query -W -f=${db:Status-Abbrev}\\t${Package}\\t${Version}\\t${source:Package}\\n"
    assert _host_calls(fakes) == [dpkg, "tailscale version", "apt list --upgradable", dpkg, dpkg], \
        "호스트 한 번 + debian 컨테이너 둘(collector·browser), apt-get update는 하지 않음"
    logs = [c for c in tools._calls(fakes) if c.startswith("logger ")]
    assert logs == ["logger -t my-macro-inventory 버전 목록 받음 — 구역 7(ok 7·failed 0·skipped 0) · 구성 요소 30 · 보류 3(보안 2)"]
    for version in _INV_VERSIONS:
        assert version not in result.stdout + result.stderr + "\n".join(logs), f"버전({version})은 출력·syslog에 남기지 않음"
    assert SECRET not in result.stdout + result.stderr


def test_QA_1003_inventory는_보류했거나_설정이_덜_끝난_설치_패키지도_넘기고_지운_패키지는_뺀다(inv, fakes):
    """dpkg 상태 약어의 첫 글자는 원하는 동작(i·h·r·p·u), 둘째 글자가 실제 설치 상태 — 파일이 디스크에 있는 상태(i·U·F·H·W·t)는 모두 넘긴다."""
    extra = "\n".join([
        "hi \tfake-held\t3.0.13-0fake3\tfake-held-src",          # apt-mark hold — 설치돼 있고 업데이트만 멈춤
        "iU \tfake-unpacked\t8.5.0-2fake1\tfake-unpacked",       # 풀림(설정 전)
        "iF \tfake-halfconf\t1.1-1\tfake-halfconf",              # 설정하다 멈춤
        "iHR\tfake-halfinst\t1.2-1\tfake-halfinst",              # 반쯤 설치(다시 설치 필요 표시)
        "iW \tfake-trigwait\t1.3-1\tfake-trigwait",              # 트리거 기다림
        "it \tfake-trigpend\t1.4-1\t",                           # 트리거 대기(원본 없음 → 이름)
        "ri \tfake-toremove\t1.5-1\tfake-toremove",              # 지우기로 표시했지만 아직 설치돼 있음
        "rc \tfake-confonly\t0.2-1\tfake-confonly",              # 설정 파일만 남음
        "pn \tfake-purged\t\tfake-purged",                        # 없음
        "un \tfake-never\t\t",
    ])

    result = _inventory(inv, FAKE_DPKG_EXTRA=extra)

    assert result.returncode == 0, result.stderr
    components = set(_sent(inv).components)
    present = {("fake-held", "3.0.13-0fake3", "fake-held-src"), ("fake-unpacked", "8.5.0-2fake1", "fake-unpacked"),
               ("fake-halfconf", "1.1-1", "fake-halfconf"), ("fake-halfinst", "1.2-1", "fake-halfinst"),
               ("fake-trigwait", "1.3-1", "fake-trigwait"), ("fake-trigpend", "1.4-1", "fake-trigpend"),
               ("fake-toremove", "1.5-1", "fake-toremove")}
    for section in ("host", "collector", "browser"):                # 호스트 줄과 컨테이너 줄(debian 구역 둘) 모두
        assert {(section, "dpkg", *row) for row in present} <= components, section
    assert not [c for c in components if c[2] in ("fake-confonly", "fake-purged", "fake-never", "fake-removed")], "디스크에 없는 패키지는 뺌"
    assert all(entry["status"] == "ok" for entry in _sent(inv).sections.values())


def test_inventory는_호스트_배포판_패키지_변경_기록의_CVE를_원본_버전마다_넘기고_실행_중인_커널은_kernel로_합친다(inv, fakes):
    result = _inventory(inv)

    assert result.returncode == 0, result.stderr
    assert sorted(_sent(inv).changelog) == [
        ("fake-ssl", "9.9.9-0fake1", "CVE-2099-0001"), ("fake-ssl", "9.9.9-0fake1", "CVE-2099-0002"),
        ("kernel", "0.0.1-fake-generic", "CVE-2099-7777"), ("kernel", "0.0.1-fake-generic", "CVE-2099-8888"),
    ], "원본·버전마다 겹침 없이, 끝 숫자가 4~7자리가 아닌 번호와 실행 중이 아닌 커널 판은 빼고"
    assert "CVE-2099" not in result.stdout + result.stderr, "번호는 출력에 남기지 않음"
    assert _host_calls(fakes).count("dpkg-query -W -f=${db:Status-Abbrev}\\t${Package}\\t${Version}\\t${source:Package}\\n") == 3, \
        "변경 기록은 호스트 구역 본문으로 — dpkg-query를 더 부르지 않음"


def test_inventory는_os_release가_없거나_모양이_다르면_그_칸만_비우고_목록은_받게_넘긴다(inv, fakes, tmp_path):
    odd = tmp_path / "odd"
    odd.mkdir()
    (odd / "bad-id").write_text('ID="Fake Linux"\nVERSION_ID=1\n', encoding="utf-8")
    (odd / "bad-fields").write_text("ID=debian\nVERSION_ID=\"99 (fake)\"\nVERSION_CODENAME=" + "x" * 33 + "\n", encoding="utf-8")
    (odd / "crlf").write_text("ID=alpine\r\nVERSION_ID='9.99.9'\r\n", encoding="utf-8")

    result = _inventory(inv, INV_OS_RELEASE="/nonexistent/os-release", FAKE_OS_DEBIAN=str(odd / "bad-fields"),
                        FAKE_OS_ALPINE=str(odd / "crlf"))
    assert result.returncode == 0, result.stderr
    sections = _sent(inv).sections
    assert "os" not in sections["host"] and sections["host"]["status"] == "ok", "os-release가 없어도 호스트 구역은 그대로"
    assert sections["collector"]["os"] == {"id": "debian", "versionId": None, "codename": None}, "모양이 다른 칸은 '-'"
    assert sections["postgres"]["os"] == {"id": "alpine", "versionId": "9.99.9", "codename": None}, "CR·홑따옴표도 벗김"

    assert _inventory(inv, FAKE_OS_DEBIAN=str(odd / "bad-id")).returncode == 0
    sections = _sent(inv).sections
    assert "os" not in sections["collector"] and sections["collector"]["status"] == "ok", "ID 모양이 다르면 그 구역은 os 줄 없이"


# QA-1045: 2026-12-06 CI(문서만 바꾼 커밋)에서 호스트 구역이 '읽지 못함(종료 코드 15)'로 넘어가 위 시험이 실패했다(같은 코드의 앞 실행은 통과).
# `tailscale version | head -n 1`에서 head가 첫 줄을 읽고 먼저 닫으면 tailscale이 다음 줄을 쓰다 SIGPIPE(141)로 끝나고, pipefail이 그것을 실패로 본다.
# 진짜 tailscale도 여러 줄을 나눠 쓰므로 서버의 버전 목록(보안 공지·주간 유지보수가 읽음)에서도 드물게 호스트 구역이 통째로 빠질 수 있다.
# 가짜 tailscale이 첫 줄 뒤에 파이프 용량(64KB)보다 많이 더 쓰게 해 그 경합을 늘 일어나게 한다.
_FAKE_TAILSCALE_LONG = """#!/usr/bin/env bash
echo "tailscale $*" >> "$FAKE_LOG.host"
printf '0.90.1\\n'
line="$(printf '%1024s' '')"
for _ in $(seq 1 512); do printf '  %s\\n' "$line"; done
"""


def test_inventory는_tailscale이_첫_줄_뒤에_더_써도_호스트_구역을_읽는다(inv, fakes):
    tools._write_exec(fakes[0] / "tailscale", _FAKE_TAILSCALE_LONG)

    result = _inventory(inv)

    assert result.returncode == 0, result.stderr
    sent = _sent(inv)
    assert sent.sections["host"]["status"] == "ok", sent.sections["host"]
    assert ("host", "runtime", "tailscale", "0.90.1", None) in set(sent.components), "첫 줄만 판 번호로"
    assert "tailscale version" in _host_calls(fakes)


def test_inventory는_서버가_아니면_변경_기록도_넘기지_않는다(inv, fakes):
    root, _ = inv
    (root / ".env").write_text("COMPOSE_FILE=docker-compose.yml\n", encoding="utf-8")

    assert _inventory(inv).returncode == 0
    assert _sent(inv).changelog == []


def test_inventory는_서버가_아니면_호스트_구역을_건너뛰고_호스트_명령을_부르지_않는다(inv, fakes):
    (inv[0] / ".env").write_text("COMPOSE_FILE=docker-compose.yml\n", encoding="utf-8")

    assert _inventory(inv).returncode == 0
    sent = _sent(inv)
    assert sent.host_included is False and sent.apt_lists_at is None and sent.pending == []
    assert sent.sections["host"] == {"status": "skipped", "reason": "서버가 아님"}
    assert sent.sections["postgres"]["status"] == "ok"
    assert [c for c in _host_calls(fakes) if not c.startswith("dpkg-query ")] == [], "apt·tailscale을 부르지 않음"
    assert len(_host_calls(fakes)) == 2, "dpkg-query는 debian 컨테이너 둘(collector·browser)만"
    assert not [c for c in tools._calls(fakes) if c.startswith("docker version") or c.startswith("docker compose version")]


@pytest.mark.parametrize("extra, failed", [
    ({"FAKE_EXEC_FAIL": "backend"}, {"backend": "읽지 못함(종료 코드 1)"}),
    ({"FAKE_EXEC_FAIL": "browser caddy"}, {"browser": "읽지 못함(종료 코드 1)", "caddy": "읽지 못함(종료 코드 1)"}),
    ({"FAKE_PSQL_FAIL": "1"}, {"postgres": "읽지 못함(종료 코드 2)"}),
    ({"FAKE_CHROME_EMPTY": "1"}, {"browser": "읽지 못함(종료 코드 4)"}),
    ({"INV_JAVA_RELEASE": "/nonexistent/release"}, {"backend": "읽지 못함(종료 코드 4)"}),
    ({"FAKE_HOST_FAIL": "tailscale"}, {"host": "읽지 못함(종료 코드 15)"}),
    ({"FAKE_HOST_FAIL": "apt"}, {"host": "읽지 못함(종료 코드 21)"}),
    ({"FAKE_HOST_FAIL": "dpkg-query"}, {"host": "읽지 못함(종료 코드 11)", "collector": "읽지 못함(종료 코드 3)",
                                        "browser": "읽지 못함(종료 코드 3)"}),
])
def test_inventory는_구역마다_실패를_따로_잡고_나머지는_보낸다(inv, extra, failed):
    result = _inventory(inv, **extra)

    assert result.returncode == 0, result.stderr
    sent = _sent(inv)
    assert {name: entry.get("reason") for name, entry in sent.sections.items() if entry["status"] == "failed"} == failed
    assert all(entry["status"] == "ok" for name, entry in sent.sections.items() if name not in failed)
    assert not [c for c in sent.components if c[0] in failed], "실패한 구역의 구성 요소는 넘기지 않음"
    if "host" in failed:
        assert sent.pending == [] and sent.apt_lists_at is None and sent.host_included is True


def test_inventory는_컨테이너_출력_모양이_다르면_그_구역만_실패로_넘긴다(inv, fakes):
    tools._write_exec(fakes[0] / "caddy", "#!/usr/bin/env bash\necho 'v9.8.7 extra'\n")
    tools._write_exec(fakes[0] / "node", "#!/usr/bin/env bash\nprintf 'runtime\\tnode\\n'\n")

    assert _inventory(inv).returncode == 0
    sections = _sent(inv).sections
    assert sections["frontend"] == {"status": "failed", "reason": "출력 모양이 다름"}
    assert sections["caddy"]["status"] == "ok", "caddy version은 첫 낱말만"


def test_inventory는_수집기가_받지_않으면_건수_대신_경고를_남기고_1로_끝난다(inv, fakes):
    result = _inventory(inv, FAKE_INGEST_RC="2")

    assert result.returncode == 1 and result.stdout == ""
    assert "경고: 버전 목록을 넘기지 못했습니다(종료 코드 2) — 버전 목록을 받지 않음(아무것도 쓰지 않음) — 줄 3: 모르는 생태계" in result.stderr
    logs = [c for c in tools._calls(fakes) if c.startswith("logger ")]
    assert logs == ["logger -t my-macro-inventory -p user.warning 버전 목록을 넘기지 못함(종료 코드 2) — "
                    "버전 목록을 받지 않음(아무것도 쓰지 않음) — 줄 3: 모르는 생태계"]


def test_inventory는_모르는_인자면_2로_끝나고_컨테이너_스크립트만_찍을_수_있다(inv, fakes):
    assert _inventory(inv, "--now").returncode == 2
    printed = _inventory(inv, "--container-script")
    assert printed.returncode == 0 and printed.stdout.startswith('svc="$1"') and tools._calls(fakes) == []
    assert subprocess.run(["sh", "-n"], input=printed.stdout, text=True, capture_output=True).returncode == 0, "POSIX sh(dash) 문법"


def test_inventory_컨테이너_스크립트의_node와_python_조각은_진짜로_돈다(inv, fakes, tmp_path):
    """가짜 node·python이 아니라 이 기계의 것으로 — npm은 범위 폴더(@…)를 한 단계 더, pypi 이름은 소문자·'-'로 맞춤."""
    script = _inventory(inv, "--container-script").stdout
    modules = tmp_path / "web" / "node_modules"
    for name, version in (("fake-next", "15.0.0-fake"), ("@fake/ui", "1.0.0"), (".bin", None), ("broken", None)):
        (modules / name).mkdir(parents=True)
        if version:
            (modules / name / "package.json").write_text(json.dumps({"name": name, "version": version}), encoding="utf-8")
    real = tmp_path / "realbin"
    real.mkdir()
    env = {**inv[1]}
    for tool in ("node", "python"):
        os.unlink(fakes[0] / tool)
    if shutil.which("node", path=env["PATH"]) is None:
        pytest.skip("node가 없어 건너뜁니다.")
    tools._write_exec(real / "python", f'#!/usr/bin/env bash\nexec "{sys_executable()}" "$@"\n')    # 이 가상환경의 python
    env["PATH"] = f"{real}{os.pathsep}{env['PATH']}"

    web = subprocess.run(["sh", "-s", "--", "frontend"], input=script, text=True, capture_output=True, timeout=60,
                         env={**env, "INV_APP_DIR": str(tmp_path / "web")})
    assert web.returncode == 0, web.stderr
    rows = [line.split("\t") for line in web.stdout.splitlines()]
    assert ["npm", "@fake/ui", "1.0.0", "-"] in rows and ["npm", "fake-next", "15.0.0-fake", "-"] in rows
    assert [r for r in rows if r[0] == "runtime"][0][:2] == ["runtime", "node"] and not re.match(r"v", rows[0][2])

    py = subprocess.run(["sh", "-s", "--", "collector"], input=script, text=True, capture_output=True, timeout=60,
                        env={k: v for k, v in env.items() if k != "INV_APK_DB"})
    assert py.returncode == 0, py.stderr
    pypi = [line.split("\t") for line in py.stdout.splitlines() if line.startswith("pypi\t")]
    assert pypi and all(re.fullmatch(r"[a-z0-9]+(-[a-z0-9]+)*", name) for _, name, _, _ in pypi), "정규화한 배포 이름"
    assert any(name == "pytest" for _, name, _, _ in pypi)


def sys_executable() -> str:
    import sys
    return sys.executable


def test_inventory_cron_제안과_사용법이_DEVELOPMENT_7에_있다():
    text = (ROOT / "docs/DEVELOPMENT.md").read_text(encoding="utf-8")
    section = text[text.index("## 7. Vultr 서버"):]
    assert "20 7,22 * * * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/inventory.sh" in section
    assert "journalctl -t my-macro-inventory" in section


def test_deploy는_버전_목록이_실패해도_배포를_실패로_만들지_않는다():
    text = (ROOT / "scripts/vultr/deploy.sh").read_text(encoding="utf-8")
    assert "\nbash scripts/vultr/inventory.sh || true\n" in text
    assert text.index("bash scripts/vultr/inventory.sh") > text.index("bash scripts/vultr/reboot-check.sh --summary")
