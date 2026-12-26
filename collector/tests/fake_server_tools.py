"""
tests/fake_server_tools.py
서버 스크립트 시험(tests/test_*_scripts.py)이 같이 쓰는 가짜 실행 파일과 도우미 — test_aws_scripts.py에서 옮겼습니다.

docker·aws·make·logger·sleep·curl·df는 PATH 앞에 둔 가짜 실행 파일로 바꿉니다(부른 인자를 기록 파일에 남김). git은 진짜를
쓰되 사용자 git 설정은 읽지 않습니다.
"""
from __future__ import annotations

import os
import stat
import subprocess
from pathlib import Path

SECRET = "ci-secret-value-must-not-be-printed"

_GIT_ENV = {
    "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_NOSYSTEM": "1",
    "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.invalid",
    "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.invalid",
}

# 기록 파일에 한 줄씩: 인자(여러 줄 인자 — 배포 전 덤프의 psql 질의 등 — 는 한 줄로 폄) | 그때의 COMPOSE_FILE · APP_VERSION
# postgres 안의 pg_dump는 끝 표시가 있는 덤프를 내고(FAKE_PG_DUMP_RC가 0이 아니면 실패), `exec -T postgres true`(떠 있는지 보기)는
# FAKE_PG_DOWN이 있으면 실패합니다. 그 밖의 exec(스키마 적용 등)는 FAKE_EXEC_RC로 끝나고, 실패하는 스키마 적용(init_schema)은
# 원인 한 줄(FAKE_EXEC_ERROR)을 stderr에 씁니다(QA-373 — 스크립트가 그 원인을 버리지 않는지 봄).
# 읽기 전용 세션의 psql(할 일 알림 remind.sh가 모의 설정 값 하나를 읽는 길)은 받은 질의를 <기록>.psql-in에 남기고 FAKE_SETTING_OUT을 한 줄로
# 냅니다(없으면 아무것도 내지 않음 — 읽지 못한 것과 같음). FAKE_SETTING_RC가 0이 아니면 그 값으로 실패합니다.
_FAKE_DOCKER = """#!/usr/bin/env bash
args="$*"
echo "${args//$'\\n'/ } | COMPOSE_FILE=${COMPOSE_FILE:-} APP_VERSION=${APP_VERSION:-}" >> "$FAKE_LOG"
case " $* " in
    *" exec -T postgres pg_dump "*)
        [ "${FAKE_PG_DUMP_RC:-0}" = 0 ] || { echo "pg_dump: error: connection to server failed" >&2; exit 1; }
        printf '%s\\n' 'COPY public.t (a) FROM stdin;' '\\.' '-- PostgreSQL database dump complete'
        exit 0 ;;
    *" exec -T postgres true "*) [ -z "${FAKE_PG_DOWN:-}" ]; exit $? ;;
    *default_transaction_read_only=on*)
        cat >> "${FAKE_LOG%.log}.psql-in"
        [ "${FAKE_SETTING_RC:-0}" = 0 ] || exit "$FAKE_SETTING_RC"
        [ -z "${FAKE_SETTING_OUT+x}" ] || printf '%s\\n' "$FAKE_SETTING_OUT"
        exit 0 ;;
    *" exec "*)
        if [ "${FAKE_EXEC_RC:-0}" != 0 ]; then
            case "$*" in *init_schema*) echo "${FAKE_EXEC_ERROR:-psycopg.errors.DuplicateTable: relation \"fake_table\" already exists}" >&2 ;; esac
        fi
        exit "${FAKE_EXEC_RC:-0}" ;;
esac
if [ -n "${FAKE_DOCKER_FAIL:-}" ] && [[ "$*" == *"$FAKE_DOCKER_FAIL"* ]]; then exit 1; fi
# 브라우저 이미지 확인(scripts/vultr/browser-check.sh)이 묻는 것 — 이미지 이름·ID(FAKE_BROWSER_IMAGE_ID, 빈 값이면 없는 이미지)·내용(FAKE_BROWSER_IMAGE_CONTENT,
# 기본은 ID와 같이 바뀜)과 확인용 컨테이너의 출력(FAKE_SELFCHECK_OUT, 기본은 통과)·종료 코드(FAKE_SELFCHECK_RC)·걸리는 시간(FAKE_SELFCHECK_SLEEP).
# 디스크 알림(scripts/vultr/disk-check.sh)이 읽는 종류별 크기 — 종류<탭>크기<탭>회수 가능.
case " $* " in
    *" compose config --images browser "*) echo my_macro_dashboard_v2-browser ;;
    *" image inspect --format {{.Id}} my_macro_dashboard_v2-browser "*)
        [ -n "${FAKE_BROWSER_IMAGE_ID-sha256:fake1}" ] || exit 1
        echo "${FAKE_BROWSER_IMAGE_ID-sha256:fake1}" ;;
    *" image inspect --format {{json .RootFS.Layers}}{{json .Config}} sha256:"*)
        echo "[\"${FAKE_BROWSER_IMAGE_CONTENT-layers of ${FAKE_BROWSER_IMAGE_ID-sha256:fake1}}\"]{\"User\":\"browser\"}" ;;
    *" run --rm --name my-macro-browser-check "*)
        printf '%b\\n' "${FAKE_SELFCHECK_OUT:-✓ 0. 드라이버의 Node — Node 24.0.0-fake\\n✓ 1. 페이지가 뜸\\n결과: 통과}"
        [ -z "${FAKE_SELFCHECK_SLEEP:-}" ] || exec sleep "$FAKE_SELFCHECK_SLEEP"
        exit "${FAKE_SELFCHECK_RC:-0}" ;;
    *" system df "*)
        printf 'Images\\t9.9GB\\t1.1GB (11%%)\\nContainers\\t12.3MB\\t0B (0%%)\\nLocal Volumes\\t7.7GB\\t0B (0%%)\\nBuild Cache\\t61.2GB\\t56.8GB\\n' ;;
esac
exit 0
"""
# s3 cp는 FAKE_AWS_RC로 끝납니다(기본 0).
_FAKE_AWS = """#!/usr/bin/env bash
echo "aws $*" >> "$FAKE_LOG"
case "$1 $2" in
    "s3 cp") exit "${FAKE_AWS_RC:-0}" ;;
    *) exit 0 ;;
esac
"""
_FAKE_MAKE = """#!/usr/bin/env bash
echo "make $*" >> "$FAKE_LOG"
[ "${FAKE_MAKE_RC:-0}" = 0 ] || { echo "${FAKE_MAKE_MSG:-pg_dump: error: connection failed}" >&2; echo "✗ 백업 실패: pg_dump가 오류로 끝났습니다(위 메시지 참고)." >&2; echo "make: *** [Makefile:215: backup] Error 1" >&2; exit 2; }
[ -n "${FAKE_MAKE_NOFILE:-}" ] || : > "backups/macrodash-$(date +%Y%m%d-%H%M%S).sql"
[ -z "${FAKE_MAKE_TWO:-}" ] || : > "backups/macrodash-20991231-000000.sql"
"""
_FAKE_LOGGER = """#!/usr/bin/env bash
echo "logger $*" >> "$FAKE_LOG"
"""
# 바로 돌아옵니다.
_FAKE_SLEEP = "#!/usr/bin/env bash\nexit 0\n"
# 부른 인자를 남깁니다 — 서버 배포(deploy.sh)가 바깥 주소를 받지 않는지 기록으로 봅니다. 설정을 stdin으로 받으면(-K -) 그 내용은
# 기록 파일 옆 <기록>.curl-config에 따로 남깁니다(비밀값이 인자가 아니라 stdin으로만 가는지 봄). FAKE_CURL_RC로 끝납니다(기본 0).
_FAKE_CURL = """#!/usr/bin/env bash
echo "curl $*" >> "$FAKE_LOG"
case " $* " in *" -K - "*) cat >> "${FAKE_LOG%.log}.curl-config" ;; esac
exit "${FAKE_CURL_RC:-0}"
"""


# Livepatch 상태(scripts/vultr/reboot-check.sh) — 기본은 정상(지원됨·점검함·적용할 것 없음·먼 기한·방금 점검). FAKE_LP_JSON이면 그 글을,
# FAKE_LP_RC가 0이 아니면 그 값으로 끝납니다(stderr에 한 줄). 부른 기록은 남기지 않습니다(배포 시험의 호출 목록을 바꾸지 않게).
# FAKE_LP_NEEDS_ROOT가 있으면 서버의 cron 자리처럼 root가 아닌 사용자가 그냥 부를 때 실패합니다(QA-417 후속 — 사용자 세션 버스가 없으면
# snap이 자기 프로세스를 추적용 scope로 옮기지 못함). 가짜 sudo를 거쳐(FAKE_AS_ROOT=1) 부르거나 정말 root면 읽힙니다.
_FAKE_LIVEPATCH = """#!/usr/bin/env bash
if [ -n "${FAKE_LP_NEEDS_ROOT:-}" ] && [ "${FAKE_AS_ROOT:-}" != 1 ] && [ "$(id -u)" != 0 ]; then
    echo "/system.slice/cron.service is not a snap cgroup for tag snap.canonical-livepatch.canonical-livepatch" >&2; exit 1
fi
[ "${FAKE_LP_RC:-0}" = 0 ] || { echo "error: fake livepatch rc=$FAKE_LP_RC" >&2; exit "$FAKE_LP_RC"; }
# FAKE_LP_FAIL_TIMES=n이면 처음 n번은 실패합니다(QA-417 — 한 번 실패를 '읽지 못함'으로 알림). 부른 횟수는 <기록>.lpcount에.
if [ -n "${FAKE_LP_FAIL_TIMES:-}" ]; then
    n=$(( $(cat "$FAKE_LOG.lpcount" 2>/dev/null || echo 0) + 1 )); echo "$n" > "$FAKE_LOG.lpcount"
    [ "$n" -gt "$FAKE_LP_FAIL_TIMES" ] || { echo "error: daemon busy (call $n)" >&2; exit 1; }
fi
if [ -n "${FAKE_LP_JSON:-}" ]; then printf '%s\\n' "$FAKE_LP_JSON"; exit 0; fi
printf '{"Last-Check": "%s", "Status": [{"Kernel": "6.8.0-149.149-generic", "Running": true, "Livepatch": {"CheckState": "checked", "State": "nothing-to-apply"}, "Supported": "supported", "UpgradeRequiredDate": "2099-01-01"}]}\\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
"""

# 가짜 sudo — 시험이 진짜 sudo를 부르지 않게 합니다(CI 러너에는 비밀번호 없는 진짜 sudo가 있어, 그것이 PATH를 바꾸거나 러너에서 실제 명령을
# 돌림). -n만 받고, FAKE_SUDO=no면 비밀번호가 필요한 것처럼 실패합니다. -l(허용 확인)은 바로 끝나고, 그 밖에는 환경을 그대로 둔 채
# FAKE_AS_ROOT=1로 명령을 부릅니다. 부른 인자는 <기록>.sudo에 따로 남깁니다(배포 시험의 호출 목록을 바꾸지 않게).
_FAKE_SUDO = """#!/usr/bin/env bash
echo "sudo $*" >> "$FAKE_LOG.sudo"
[ "${1:-}" = -n ] || { echo "sudo: fake sudo takes -n only" >&2; exit 1; }
shift
[ "${FAKE_SUDO:-ok}" = ok ] || { echo "sudo: a password is required" >&2; exit 1; }
[ "${1:-}" != -l ] || exit 0
FAKE_AS_ROOT=1 exec "$@"
"""

# 디스크 점검(scripts/vultr/disk-check.sh) — `df -P /`와 `df -Pi /`의 둘째 줄만 흉내 냅니다(120 GB 디스크). 사용률은 FAKE_DF_PCT(기본 42)·
# FAKE_DF_IPCT(기본 3). FAKE_DF_RC가 0이 아니면 둘 다 실패하고, FAKE_DF_NO_INODE가 있으면 inode 사용률 칸이 '-'입니다(사용률을 내지 않는
# 파일 시스템). 부른 기록은 남기지 않습니다(배포 시험의 호출 목록을 바꾸지 않게) — 시험을 돌리는 기계의 디스크가 끼어들지 않게 하는 것이기도 합니다.
_FAKE_DF = """#!/usr/bin/env bash
[ "${FAKE_DF_RC:-0}" = 0 ] || { echo "df: fake failure" >&2; exit "$FAKE_DF_RC"; }
case " $* " in
    *" -Pi "*)
        echo "Filesystem Inodes IUsed IFree IUse% Mounted on"
        if [ -n "${FAKE_DF_NO_INODE:-}" ]; then echo "/dev/vda2 0 0 0 - /"; exit 0; fi
        p="${FAKE_DF_IPCT:-3}"
        echo "/dev/vda2 7800000 $((78000 * p)) $((78000 * (100 - p))) $p% /" ;;
    *)
        p="${FAKE_DF_PCT:-42}"
        echo "Filesystem 1024-blocks Used Available Capacity Mounted on"
        echo "/dev/vda2 125829120 $((1258291 * p)) $((1258291 * (100 - p))) $p% /" ;;
esac
"""

# 서버의 버전 목록(scripts/vultr/inventory.sh, ADR 0046)이 호스트에서 부르는 것 — 가짜 값만. 부른 인자는 <기록>.host에 따로 남깁니다(배포 시험의
# 호출 목록을 바꾸지 않게). dpkg-query는 '상태<탭>패키지<탭>버전<탭>원본' 줄(설치 안 된 'rc' 줄 하나 포함 — 거르는지 봄), apt는
# 'apt list --upgradable' 모양, tailscale은 첫 줄이 버전. FAKE_HOST_FAIL에 이름(dpkg-query·apt·tailscale)이 있으면 그 명령이 실패합니다.
_FAKE_DPKG_QUERY = """#!/usr/bin/env bash
echo "dpkg-query $*" >> "$FAKE_LOG.host"
case " ${FAKE_HOST_FAIL:-} " in *" dpkg-query "*) exit 2 ;; esac
# 꾸러미 하나의 상태 — FAKE_DPKG_UNFINISHED에 이름이 있으면 덜 끝난 모양(진짜 dpkg의 세 낱말 그대로 — FAKE_DPKG_STATE로 바꿈).
# <기록>.dpkg-busy에 수가 있으면 물을 때마다 하나씩 줄고 0이 되면 끝난 모양(자동 업데이트가 설치하는 중).
if [ "${1:-}" = -W ] && [ "${2:-}" = '-f=${Status}' ]; then
    unfinished="${FAKE_DPKG_UNFINISHED:-}"
    [ ! -e "$FAKE_LOG.kernel-done" ] || unfinished="$unfinished ${FAKE_KERNEL_LEAVES_UNFINISHED:-}"
    if [ -s "$FAKE_LOG.dpkg-busy" ] && [ "${3:-}" = "${FAKE_DPKG_BUSY:-}" ]; then
        left="$(cat "$FAKE_LOG.dpkg-busy")"
        if [ "$left" -gt 0 ]; then echo "$((left - 1))" > "$FAKE_LOG.dpkg-busy"; unfinished="$unfinished $3"; fi
    fi
    case " $unfinished " in *" ${3:-} "*) printf '%s' "${FAKE_DPKG_STATE:-install ok half-configured}" ;; *) printf 'install ok installed' ;; esac
    exit 0
fi
# 설치된 커널 꾸러미의 이름(FAKE_DPKG_KERNELS, 기본은 메타 하나와 판 둘).
if [ "${1:-}" = -W ] && [ "${3:-}" = 'linux-image-*' ]; then
    printf '%s\\n' ${FAKE_DPKG_KERNELS:-linux-image-generic linux-image-6.8.0-fake1-generic linux-image-6.8.0-fake2-generic}
    exit 0
fi
printf 'ii \\tfake-ssl-lib\\t9.9.9-0fake1\\tfake-ssl\\n'
printf 'ii \\tfake-shell\\t1:5.0-fake2\\tfake-shell\\n'
printf 'rc \\tfake-removed\\t0.1-1\\tfake-removed\\n'
printf 'ii \\tfake-nosrc\\t2.0-1\\t\\n'
[ -z "${FAKE_DPKG_EXTRA:-}" ] || printf '%s\\n' "$FAKE_DPKG_EXTRA"
"""
_FAKE_APT = """#!/usr/bin/env bash
echo "apt $*" >> "$FAKE_LOG.host"
case " ${FAKE_HOST_FAIL:-} " in *" apt "*) exit 100 ;; esac
[ "$*" = "list --upgradable" ] || exit 3
echo "WARNING: apt does not have a stable CLI interface. Use with caution in scripts." >&2
echo "Listing..."
echo "fake-ssl-lib/fakecode-updates,fakecode-security 9.9.9-0fake2 amd64 [upgradable from: 9.9.9-0fake1]"
echo "fake-engine-cli/fakecode 5:90.1.3-1~fake amd64 [upgradable from: 5:90.1.2-1~fake]"
echo "fake-esm-lib/fakecode-infra-security 1.0+esm1 all [upgradable from: 1.0]"
"""
_FAKE_TAILSCALE = """#!/usr/bin/env bash
echo "tailscale $*" >> "$FAKE_LOG.host"
case " ${FAKE_HOST_FAIL:-} " in *" tailscale "*) exit 1 ;; esac
printf '0.90.1\\n  tailscale commit: fake\\n  go version: fake\\n'
"""


def _write_exec(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text, encoding="utf-8")
    path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def _env(fakes, **extra: str) -> dict[str, str]:
    bin_dir, log = fakes
    # 개발자 셸의 AWS·DB·compose 값이 끼어들지 않게 최소한의 환경만 넘깁니다.
    env = {"PATH": f"{bin_dir}{os.pathsep}{os.environ.get('PATH', '')}", "HOME": str(bin_dir.parent),
           "LANG": "C.UTF-8", "FAKE_LOG": str(log),
           # 시험을 돌리는 기계의 /var/run/reboot-required가 끼어들지 않게 — 없는 경로(reboot-check.sh).
           "REBOOT_REQUIRED_FILE": str(bin_dir.parent / "no-reboot-required")}
    env.update(_GIT_ENV)
    env.update(extra)
    return env


def _calls(fakes) -> list[str]:
    return fakes[1].read_text(encoding="utf-8").splitlines()


def _run(script: Path, cwd: Path, env: dict[str, str]) -> subprocess.CompletedProcess:
    return subprocess.run(["bash", str(script)], cwd=cwd, env=env, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=60)


def _run_args(script: Path, args: list[str], cwd: Path, env: dict[str, str]) -> subprocess.CompletedProcess:
    """_run과 같고 스크립트 인자를 함께 넘깁니다."""
    return subprocess.run(["bash", str(script), *args], cwd=cwd, env=env, capture_output=True, text=True,
                          encoding="utf-8", errors="replace", timeout=60)


def _git(cwd: Path, *args: str) -> str:
    env = {k: v for k, v in os.environ.items() if not k.startswith("GIT_")}
    env.update(_GIT_ENV)
    return subprocess.run(["git", *args], cwd=cwd, env=env, check=True, capture_output=True, text=True).stdout.strip()
