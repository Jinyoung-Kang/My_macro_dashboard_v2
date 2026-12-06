"""
tests/test_remind_script.py
할 일 알림(scripts/vultr/remind.sh — 2026-12-07) 시험.

서버 역할의 임시 저장소에 진짜 remind.sh·notify-common.sh·db-common.sh와 알림 글 하나를 두고, 바깥 명령(curl·logger·date)은 가짜로 바꿉니다
(tests/fake_server_tools.py). 보는 것: 그날(KST, 해 포함)에만 보냄, 같은 이름은 한 번만, 보내지 못하면 기록을 남기지 않아 다음 실행이 다시 보냄,
cron 길은 아무것도 찍지 않고 늘 0, 토큰은 명령 인자에 없음, 설정·장부를 건드릴 명령(docker·psql·백엔드 주소)을 부르지 않음.
저장소의 알림 글(scripts/vultr/reminders/*.txt)은 이름 꼴·길이·'언제까지'·'하는 법'과 비밀값·이모지가 없는지를 봅니다.
"""
from __future__ import annotations

import re
import shutil
import subprocess
from pathlib import Path

import pytest

from tests import fake_server_tools as tools

ROOT = Path(__file__).resolve().parents[2]
REMINDERS = ROOT / "scripts/vultr/reminders"
SECRET = tools.SECRET
TG_TOKEN = "123456789:telegram-token-must-not-be-in-argv"
TG_CHAT = "-100777000111"
NAME = "2026-12-07-sample"
TEXT = "[할 일 알림] 시험 글\n\n언제까지: 오늘 21:00 KST 전\n\n하는 법:\n1. 화면에서 누릅니다.\n"
_REAL_DATE = shutil.which("date") or "/usr/bin/date"
# 서버 시간대는 UTC입니다 — 날짜는 TZ=Asia/Seoul로 물어야 합니다(아니면 가짜 date가 실패). 그 밖의 date 호출은 진짜 date로.
_FAKE_DATE = ('#!/usr/bin/env bash\n'
              'if [ "$1" = "+%F" ]; then [ "${TZ:-}" = Asia/Seoul ] || { echo "TZ=${TZ:-}" >&2; exit 1; }; echo "$FAKE_KST_DAY"; '
              f'else exec {_REAL_DATE} "$@"; fi\n')


@pytest.fixture()
def fakes(tmp_path):
    bin_dir, log = tmp_path / "bin", tmp_path / "calls.log"
    for name, text in {"curl": tools._FAKE_CURL, "logger": tools._FAKE_LOGGER, "date": _FAKE_DATE,
                       "docker": tools._FAKE_DOCKER}.items():
        tools._write_exec(bin_dir / name, text)
    log.touch()
    return bin_dir, log


@pytest.fixture()
def root(tmp_path):
    """서버 역할의 저장소 최상위 — remind.sh·notify-common.sh·db-common.sh, 알림 글 하나, 서버 .env(운영 텔레그램 봇)."""
    root = tmp_path / "My_macro_dashboard_v2"
    (root / "scripts/vultr/reminders").mkdir(parents=True)
    for name in ("remind.sh", "notify-common.sh"):
        shutil.copy(ROOT / "scripts/vultr" / name, root / "scripts/vultr" / name)
    shutil.copy(ROOT / "scripts/db-common.sh", root / "scripts/db-common.sh")
    (root / "scripts/vultr/reminders" / f"{NAME}.txt").write_text(TEXT, encoding="utf-8")
    (root / ".env").write_text(f"COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nTELEGRAM_BOT_TOKEN={TG_TOKEN}\n"
                               f"TELEGRAM_CHAT_ID={TG_CHAT}\nDATABASE_PASSWORD={SECRET}\n", encoding="utf-8")
    return root


def _remind(root: Path, fakes, *args: str, day: str = "2026-12-07", cwd: Path | None = None, **extra: str):
    return subprocess.run(["bash", str(root / "scripts/vultr/remind.sh"), *args], cwd=cwd or root,
                          env=tools._env(fakes, FAKE_KST_DAY=day, **extra),
                          capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60)


def _log(fakes) -> str:
    return fakes[1].read_text(encoding="utf-8")


def _sends(fakes) -> int:
    return len(re.findall(r"^curl ", _log(fakes), flags=re.M))


def _logs(fakes) -> list[str]:
    return [line for line in _log(fakes).splitlines() if line.startswith("logger -t my-macro-remind")]


def _sent(root: Path) -> Path:
    return root / "backups/.remind-sent"


# --------------------------------------------------------------------------- 보내는 길(cron)
def test_remind는_그날이면_글을_그대로_한_통_보내고_보낸_기록을_남긴다(root, fakes):
    result = _remind(root, fakes, NAME)
    assert result.returncode == 0, result.stderr
    assert result.stdout == "" and result.stderr == "", "cron 길은 아무것도 찍지 않습니다"
    assert _sends(fakes) == 1
    assert "text=" + TEXT.rstrip("\n") in _log(fakes), "글은 고치지 않고 그대로(끝 줄바꿈만 빠짐)"
    assert "시험 전송" not in _log(fakes)
    assert _sent(root).read_text(encoding="utf-8") == f"{NAME}\n"
    assert any(f"{NAME}: 보냄" in line and "user.warning" not in line for line in _logs(fakes))


def test_remind는_토큰을_명령_인자가_아니라_curl_설정으로만_넘긴다(root, fakes):
    assert _remind(root, fakes, NAME).returncode == 0
    assert TG_TOKEN not in _log(fakes) and SECRET not in _log(fakes)
    config = Path(str(fakes[1])[: -len(".log")] + ".curl-config").read_text(encoding="utf-8")
    assert f"bot{TG_TOKEN}/sendMessage" in config and f"chat_id={TG_CHAT}" in config


def test_remind는_글을_보낼_뿐_설정이나_장부에_닿는_명령을_부르지_않는다(root, fakes):
    assert _remind(root, fakes, NAME).returncode == 0
    calls = [line for line in _log(fakes).splitlines() if re.match(r"^(curl|logger|docker|compose|exec) ", line) or " | COMPOSE_FILE=" in line]
    assert [c.split(" ")[0] for c in calls] == ["curl", "logger"], calls
    text = (ROOT / "scripts/vultr/remind.sh").read_text(encoding="utf-8")
    code = "\n".join(line for line in text.splitlines() if not line.lstrip().startswith("#"))
    for banned in ("docker", "psql", "/api/", "localhost", "127.0.0.1", "wget"):
        assert banned not in code, f"알림 스크립트는 {banned}를 쓰지 않습니다(글만 보냄)"


@pytest.mark.parametrize("day", ["2026-12-06", "2026-12-08", "2027-12-07"])
def test_remind는_그날이_아니면_조용히_끝난다_다른_해의_같은_날도(root, fakes, day):
    result = _remind(root, fakes, NAME, day=day)
    assert result.returncode == 0 and result.stdout == "" and result.stderr == ""
    assert _sends(fakes) == 0 and _logs(fakes) == [] and not _sent(root).exists()


def test_remind는_같은_이름을_한_번만_보낸다(root, fakes):
    assert _remind(root, fakes, NAME).returncode == 0
    again = _remind(root, fakes, NAME)       # cron의 둘째 시각
    assert again.returncode == 0 and again.stdout == "" and again.stderr == ""
    assert _sends(fakes) == 1
    assert any("이미 보냄" in line for line in _logs(fakes))


def test_remind는_보내지_못하면_기록을_남기지_않아_다음_실행이_다시_보낸다(root, fakes):
    failed = _remind(root, fakes, NAME, FAKE_CURL_RC="7")
    assert failed.returncode == 0 and failed.stdout == "" and failed.stderr == "", "늘 0 — 실패는 syslog에"
    assert not _sent(root).exists()
    assert any("텔레그램 알림을 보내지 못함" in line and "user.warning" in line for line in _logs(fakes))
    assert _remind(root, fakes, NAME).returncode == 0
    assert _sends(fakes) == 2 and _sent(root).read_text(encoding="utf-8") == f"{NAME}\n"


def test_remind의_보낸_기록은_이름마다_따로다(root, fakes):
    other = "2026-12-07-other"
    (root / "scripts/vultr/reminders" / f"{other}.txt").write_text("다른 글\n", encoding="utf-8")
    assert _remind(root, fakes, NAME).returncode == 0
    assert _remind(root, fakes, other).returncode == 0
    assert _sends(fakes) == 2
    assert _sent(root).read_text(encoding="utf-8") == f"{NAME}\n{other}\n"


@pytest.mark.parametrize("env_lines", ["", "TELEGRAM_BOT_TOKEN=\nTELEGRAM_CHAT_ID=1\n", f"TELEGRAM_BOT_TOKEN={TG_TOKEN}\n"])
def test_remind는_텔레그램_값이_하나라도_없으면_보내지_않고_syslog에_남긴다(root, fakes, env_lines):
    (root / ".env").write_text("COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\n" + env_lines, encoding="utf-8")
    result = _remind(root, fakes, NAME)
    assert result.returncode == 0 and result.stdout == "" and result.stderr == ""
    assert _sends(fakes) == 0 and not _sent(root).exists()
    assert any("텔레그램 값이 없어" in line for line in _logs(fakes))


def test_remind는_글_파일이_없거나_비었거나_너무_길면_보내지_않는다(root, fakes):
    folder = root / "scripts/vultr/reminders"
    (folder / "2026-12-07-empty.txt").write_text("\n\n", encoding="utf-8")
    (folder / "2026-12-07-long.txt").write_text("가" * 3901 + "\n", encoding="utf-8")
    for name, reason in (("2026-12-07-missing", "글 파일이 없음"), ("2026-12-07-empty", "글이 비어 있음"), ("2026-12-07-long", "글이 너무 김")):
        result = _remind(root, fakes, name)
        assert result.returncode == 0 and result.stdout == "" and result.stderr == "", name
        assert any(reason in line and "user.warning" in line for line in _logs(fakes)), name
    assert _sends(fakes) == 0 and not _sent(root).exists()


@pytest.mark.parametrize("locale", ["C", "C.UTF-8"])
def test_remind의_길이_상한은_로캘과_상관없이_글자_수로_센다(root, fakes, locale):
    """cron의 로캘은 C입니다 — 바이트로 세면 한글 1,300자에서 막힙니다."""
    folder = root / "scripts/vultr/reminders"
    (folder / "2026-12-07-fits.txt").write_text("가" * 3900 + "\n", encoding="utf-8")       # 11,700바이트
    (folder / "2026-12-07-long.txt").write_text("가" * 3900 + "a\n", encoding="utf-8")
    assert _remind(root, fakes, "2026-12-07-fits", LANG=locale, LC_ALL=locale).returncode == 0
    assert _sends(fakes) == 1
    assert _remind(root, fakes, "2026-12-07-long", LANG=locale, LC_ALL=locale).returncode == 0
    assert _sends(fakes) == 1
    assert any("글이 너무 김(3901자" in line for line in _logs(fakes))


def test_remind는_다른_폴더에서_불러도_저장소의_글과_env를_쓴다(root, fakes, tmp_path):
    """cron은 홈 폴더에서 절대 경로로 부릅니다."""
    result = _remind(root, fakes, NAME, cwd=tmp_path)
    assert result.returncode == 0, result.stderr
    assert _sends(fakes) == 1 and _sent(root).is_file()


# --------------------------------------------------------------------------- 시험 전송·미리 보기·잘못된 인자
def test_remind의_시험_전송은_날짜와_상관없이_머리를_붙여_보내고_기록을_남기지_않는다(root, fakes):
    result = _remind(root, fakes, "--test", NAME, day="2026-11-30")
    assert result.returncode == 0, result.stderr
    assert result.stdout == f"✓ 시험 전송: {NAME}\n"
    assert _sends(fakes) == 1
    assert "text=[시험 전송 — 실제 알림은 2026-12-07 에 옵니다]\n\n" + TEXT.rstrip("\n") in _log(fakes)
    assert not _sent(root).exists(), "시험 전송은 그날의 실제 알림을 막지 않습니다"
    assert _remind(root, fakes, NAME).returncode == 0
    assert _sends(fakes) == 2


def test_remind의_시험_전송은_실패를_숨기지_않는다(root, fakes):
    result = _remind(root, fakes, "--test", NAME, FAKE_CURL_RC="7")
    assert result.returncode == 1 and "보내지 못함" in result.stderr
    assert TG_TOKEN not in result.stdout + result.stderr


def test_remind의_미리_보기는_보내지_않고_글만_찍는다(root, fakes):
    result = _remind(root, fakes, "--print", NAME, day="2026-01-01")
    assert result.returncode == 0 and result.stdout == TEXT
    assert _sends(fakes) == 0 and not _sent(root).exists()


@pytest.mark.parametrize("args", [[], ["../../.env"], ["2026-12-07"], ["sample"], ["2026-12-07-Sample"], [NAME, "extra"],
                                  ["--test"], ["2026-12-07-a b"], ["2026-12-07-a/../../x"]])
def test_remind는_이름_꼴이_아니면_아무것도_하지_않고_사용법으로_끝난다(root, fakes, args):
    result = _remind(root, fakes, *args)
    assert result.returncode == 2 and "사용: bash scripts/vultr/remind.sh" in result.stderr
    assert _sends(fakes) == 0


# --------------------------------------------------------------------------- 저장소의 알림 글
_NAME_RE = re.compile(r"\d{4}-\d{2}-\d{2}-[a-z0-9-]+\.txt")
# 그림 문자(이모지) 범위 — 화살표(→)·줄표(—)·가운뎃점(·)은 여기 들지 않습니다.
_EMOJI_RE = re.compile("[\U0001F000-\U0001FAFF☀-➿️‍⬀-⯿]")
# 글에 실으면 안 되는 것 — 주소·tailnet 이름·IP·비밀값 이름(화면 길은 /paper/… 처럼 경로만 적습니다).
_BANNED_RE = re.compile(r"https?://|\.ts\.net|\b\d{1,3}(?:\.\d{1,3}){3}\b|TOKEN|PASSWORD|SECRET|API_KEY", re.I)


def _texts() -> list[Path]:
    return sorted(REMINDERS.glob("*")) if REMINDERS.is_dir() else []


def test_알림_글_폴더에는_이름_꼴이_맞는_글만_있다():
    for path in _texts():
        assert _NAME_RE.fullmatch(path.name), f"{path.name}: yyyy-MM-dd-<영문 소문자·숫자·->.txt"
        year, month, day = (int(part) for part in path.name[:10].split("-"))
        assert 2026 <= year <= 2100 and 1 <= month <= 12 and 1 <= day <= 31, path.name


@pytest.mark.parametrize("path", _texts(), ids=lambda p: p.name)
def test_알림_글은_기한과_하는_법을_적고_비밀값과_이모지가_없다(path):
    text = path.read_text(encoding="utf-8")
    assert text.startswith("[할 일 알림] "), "첫 줄은 알림 머리"
    assert 0 < len(text.strip()) <= 3900, "텔레그램 한 통(4096자)에 들어가야 합니다 — 스크립트 상한 3900자"
    assert "\n언제까지: " in text, "언제까지 해야 하는지"
    assert "\n하는 법" in text and "\n1. " in text, "어떻게 하는지(차례)"
    assert not _EMOJI_RE.search(text), "이모지를 쓰지 않습니다"
    assert not _BANNED_RE.search(text), "주소·tailnet 이름·IP·비밀값 이름을 넣지 않습니다"
    assert "\t" not in text and "\r" not in text
    assert "Claude Code 세션" in text, "끝난 뒤 기록을 부탁하는 길"
