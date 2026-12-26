"""
tests/test_container_images.py
QA-263: 운영 이미지에 수정판이 이미 나온 HIGH 취약점이 남던 결함(trivy 0.76.0, 2026-11-04).

- 백엔드 실행 이미지(eclipse-temurin:21-jre-alpine): 베이스 이미지가 만들어진 뒤 alpine 저장소에 나온 수정판(libexpat 2.9.0 → 2.10.0)을
  받지 않았습니다. 실행 단계에서 `apk upgrade`로 그 판까지 올립니다.
- 화면 실행 이미지(node:24-alpine): 실행에 쓰지 않는 npm CLI가 들어 있고, 그 안의 undici·brace-expansion에 HIGH가 있었습니다(앱은
  `node …/next start`로 직접 뜨고 헬스체크는 wget — npm을 부르는 곳이 없음). 실행 단계에서 npm·npx를 지웁니다.

이미지를 여기서 빌드하지는 않으므로, 실행 단계(마지막 FROM 뒤)의 비루트 USER 앞에 그 처리가 있는지 봅니다.
수정판이 실제로 들어갔는지는 수정 커밋 때 빌드한 이미지를 trivy로 다시 검사해 결함 기록에 남깁니다.
"""
from __future__ import annotations

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


def _runtime_runs(dockerfile: Path) -> str:
    """마지막 FROM(실행 단계)부터 첫 USER 앞까지의 RUN 명령(줄 이음 포함)을 한 덩어리로."""
    text = dockerfile.read_text(encoding="utf-8")
    starts = [m.start() for m in re.finditer(r"(?m)^FROM\s", text)]
    assert starts, f"{dockerfile}: FROM이 없습니다"
    stage = text[starts[-1]:]
    user = re.search(r"(?m)^USER\s", stage)
    assert user, f"{dockerfile}: 실행 단계에 USER가 없습니다(root로 돎)"
    before_user = stage[:user.start()]
    return "\n".join(m.group(0) for m in re.finditer(r"(?ms)^RUN\s.*?(?<!\\)$", before_user))


def test_QA263_백엔드_실행_이미지는_alpine_수정판까지_올린다():
    runs = _runtime_runs(ROOT / "backend" / "Dockerfile")
    assert re.search(r"\bapk\s+upgrade\b", runs), runs


def test_QA263_화면_실행_이미지에는_npm_CLI가_없다():
    runs = _runtime_runs(ROOT / "frontend" / "Dockerfile")
    for path in ("/usr/local/lib/node_modules/npm", "/usr/local/bin/npm", "/usr/local/bin/npx"):
        assert re.search(r"\brm\s+-rf\b[^\n]*" + re.escape(path) + r"(\s|$)", runs.replace("\\\n", " ")), path


def test_화면_실행_이미지는_npm을_부르지_않는다():
    # npm을 지워도 되는 근거 — 실행 명령과 헬스체크가 npm을 거치지 않습니다.
    dockerfile = (ROOT / "frontend" / "Dockerfile").read_text(encoding="utf-8")
    cmd = re.findall(r"(?m)^(?:CMD|ENTRYPOINT)\s.*$", dockerfile)
    assert cmd and not any("npm" in line or "npx" in line for line in cmd), cmd
    for compose in ("docker-compose.yml", "compose.vultr.yml"):
        text = (ROOT / compose).read_text(encoding="utf-8")
        for test in re.findall(r"(?m)^\s*test:\s*(\[.*\])\s*$", text):
            assert "npm" not in test and "npx" not in test, f"{compose}: {test}"


# ADR 0053: OS 패키지를 올리는 층은 층 캐시가 있으면 build --pull도 다시 씁니다. 서버 배포가 넘기는 OS_PKG_REFRESH를 그 층이 참조해야
# 값이 바뀔 때(주에 한 번·주간 유지보수 날) 새로 만들어집니다 — ARG 바로 다음 층이 그 RUN이고, 실행 단계의 USER 앞(root)에 있어야 합니다.
_OS_LAYERS = {
    "backend/Dockerfile": r"\bapk\s+upgrade\b",
    "frontend/Dockerfile": r"\bapk\s+upgrade\b",
    "collector/Dockerfile": r"\bapt-get\s+update\b.*\bapt-get\s+upgrade\s+-y\b",
    "collector/sidecar/Dockerfile": r"\bapt-get\s+update\b.*\bapt-get\s+upgrade\s+-y\b",
}


def test_ADR0053_네_이미지의_OS_패키지_층은_주기_값이_바뀌면_새로_만들어진다():
    for name, upgrade in _OS_LAYERS.items():
        text = (ROOT / name).read_text(encoding="utf-8")
        stage = text[[m.start() for m in re.finditer(r"(?m)^FROM\s", text)][-1]:]
        lines = stage.splitlines()
        arg = [i for i, line in enumerate(lines) if re.fullmatch(r"ARG OS_PKG_REFRESH=?", line.strip())]
        assert len(arg) == 1, f"{name}: 실행 단계에 ARG OS_PKG_REFRESH가 하나"
        nxt = next(i for i in range(arg[0] + 1, len(lines)) if re.match(r"(RUN|COPY|FROM|USER|ENV|WORKDIR)\s", lines[i]))
        assert lines[nxt].startswith("RUN "), f"{name}: ARG 바로 다음 층이 그 RUN"
        end = nxt
        while lines[end].rstrip().endswith("\\"):
            end += 1
        run = " ".join(lines[nxt:end + 1])
        assert "${OS_PKG_REFRESH}" in run, f"{name}: RUN이 값을 참조해야 캐시 열쇠에 들어감"
        assert re.search(upgrade, run), f"{name}: 그 RUN이 패키지를 올림 — {run}"
        user = next((i for i, line in enumerate(lines) if line.startswith("USER ")), None)
        assert user is not None and nxt < user, f"{name}: 비루트 USER 앞(root)에서 올림"


def test_ADR0053_caddy_이미지는_공식_이미지_위에_OS_패키지_층_하나만_얹는다():
    # 공식 이미지(caddy:2-alpine)는 새 caddy 판이 나올 때만 다시 만들어져 그 사이의 alpine 수정판이 들어오지 않습니다(2026-12-16 — 11-05 판에
    # OpenSSL 3.5.9가 남음). 위 네 이미지와 같은 층을 두되, 실행 파일·실행 사용자·명령은 공식 이미지 그대로여야 합니다(USER·COPY·CMD 없음).
    lines = [line for line in (ROOT / "deploy/vultr/caddy.Dockerfile").read_text(encoding="utf-8").splitlines()
             if line.strip() and not line.lstrip().startswith("#")]
    assert lines[0] == "FROM caddy:2-alpine" and lines[1] == "ARG OS_PKG_REFRESH=", lines[:2]
    run = " ".join(lines[2:])
    assert lines[2].startswith("RUN ") and "${OS_PKG_REFRESH}" in run and re.search(r"\bapk\s+upgrade\b", run), run
    assert len([line for line in lines if re.match(r"[A-Z]+\s", line)]) == 3, "FROM·ARG·RUN 셋뿐"
    compose = (ROOT / "compose.vultr.yml").read_text(encoding="utf-8")
    caddy = compose[compose.index("\n  caddy:\n"):compose.index("\n  # 브라우저 컨테이너")]
    assert "dockerfile: caddy.Dockerfile" in caddy and "context: ./deploy/vultr" in caddy
    assert not re.search(r"(?m)^\s+image:", caddy), "image를 함께 두면 빌드한 이미지가 공식 이미지의 이름을 덮어씀"


def test_ADR0053_수집기_OS_패키지_층은_pip_층_뒤에_있어_의존성을_다시_설치하지_않는다():
    for name in ("collector/Dockerfile", "collector/sidecar/Dockerfile"):
        lines = (ROOT / name).read_text(encoding="utf-8").splitlines()
        arg = next(i for i, line in enumerate(lines) if line.strip().startswith("ARG OS_PKG_REFRESH"))
        pip = max(i for i, line in enumerate(lines) if line.startswith("RUN pip install"))
        assert pip < arg, name
    sidecar = (ROOT / "collector/sidecar/Dockerfile").read_text(encoding="utf-8")
    assert sidecar.index("patchright install") < sidecar.index("ARG OS_PKG_REFRESH"), "이 값만 바뀔 때 Chrome을 다시 받지 않음"


def test_브라우저_이미지의_드라이버는_공식_이미지의_Node로_뜨고_꾸러미의_Node는_남지_않는다():
    """드라이버 꾸러미가 품고 온 Node는 그 꾸러미의 새 판이 나올 때만 바뀝니다. 공식 이미지의 움직이는 태그에서 가져와 배포의 --pull로 올립니다."""
    text = (ROOT / "collector/sidecar/Dockerfile").read_text(encoding="utf-8")
    lines = [line for line in text.splitlines() if line.strip() and not line.lstrip().startswith("#")]
    source = re.fullmatch(r"FROM node:(\d+)-slim AS node", lines[0])
    assert source, "계열만 적은 움직이는 태그 — 판이나 digest를 고정하면 --pull이 새 판을 받지 않음"
    frontend = set(re.findall(r"(?m)^FROM node:(\S+)-alpine\b", (ROOT / "frontend/Dockerfile").read_text(encoding="utf-8")))
    assert frontend == {source.group(1)}, "화면 이미지와 같은 계열"

    copy = lines.index("COPY --from=node /usr/local/bin/node /usr/local/bin/node")
    env = lines.index("ENV PLAYWRIGHT_NODEJS_PATH=/usr/local/bin/node")
    pip = next(i for i, line in enumerate(lines) if line.startswith("RUN pip install"))
    install = next(i for i, line in enumerate(lines) if "patchright install" in line)
    assert copy < env < pip < install, "Chrome을 설치하는 명령도 이 Node로 돎"
    assert lines[pip].endswith("\\"), "설치와 같은 층에서 지움"
    # 옵션(-f·-rf)도 뒤붙임(|| true)도 없이 — 꾸러미의 폴더 모양이 바뀌면 rm이 실패해 빌드에서 드러나야 함
    assert re.fullmatch(r"""&& rm "\$\(python -c '[^']*"driver" / "node"\)'\)\"""", lines[pip + 1].strip()), lines[pip + 1]
    assert text.count("PLAYWRIGHT_NODEJS_PATH=") == 1
    for compose in ("docker-compose.yml", "compose.vultr.yml"):
        assert "PLAYWRIGHT_NODEJS_PATH" not in (ROOT / compose).read_text(encoding="utf-8"), f"{compose}: 이미지의 값을 덮어쓰지 않음"
