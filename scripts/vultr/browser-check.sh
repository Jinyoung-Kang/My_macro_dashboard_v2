#!/usr/bin/env bash
# =============================================================================
# scripts/vultr/browser-check.sh — 브라우저 컨테이너 이미지로 실제 Chrome을 띄워 보는 확인(collector/sidecar/selfcheck.py — ADR 0026)을 돌립니다.
#
# 왜 있나: 배포와 주간 유지보수(ADR 0053)는 browser 이미지를 만들 때 Chrome 안정판과 드라이버의 Node(node:24-slim)를 새로 받습니다. CI는 push 때
# 받은 판만 보고 컨테이너의 /health는 브라우저를 띄우지 않아, 새 판이 실제로 도는지 아무도 보지 않았습니다. deploy.sh가 끝에 이 스크립트를 부릅니다.
#
# 하는 일
#   · 지금 browser 이미지로 새 컨테이너(이름 my-macro-browser-check)를 띄웁니다 — 망 없음(--network none), 권한 제거·seccomp·메모리 1g는
#     compose.vultr.yml의 browser 서비스와 같음(시험이 대조). 그 안의 루프백 서버만 쓰므로 바깥 요청이 없고, 돌고 있는 browser 컨테이너·프로필·
#     운영 DB를 건드리지 않습니다. 20~30초, 길어도 5분.
#   · 결과를 backups/.last-browser-check에 한 줄(시각 · 이미지 내용 값 · 샌드박스 · 결과 · 까닭)로, 전체 출력은 backups/.browser-check.log(소유자만)로 남깁니다.
#     화면에는 결과 한 줄과 실패한 줄만 — Chrome·Node의 판은 찍지 않습니다(ADR 0046 — 판은 화면 /security의 버전 목록).
#   · 내용이 같은 이미지가 이미 통과했으면 다시 돌리지 않습니다. 이미지 ID가 아니라 층과 설정으로 견줍니다 — 서버의 도커는 바뀐 것이 없어도 빌드할
#     때마다 새 ID를 줍니다(빌드 증명이 함께 묶임). 띄우는 인자(메모리·권한 등)를 바꿨거나, 실패했거나 확인하지 못한 이미지는 다시 봅니다.
#   · 여유 메모리가 1 GB 미만이면 돌리지 않습니다(서버는 4 GB — 운영 컨테이너를 밀어내지 않게). 이때도 '확인하지 못함'으로 남깁니다.
#
# 사용(서버의 ubuntu 사용자 — 저장소 최상위로 옮겨 .env·backups/를 봄):
#   bash scripts/vultr/browser-check.sh             확인. 0 통과(이미 통과한 이미지 포함) · 1 실패 · 3 확인하지 못함
#   bash scripts/vultr/browser-check.sh --force     이미 통과한 이미지라도 다시 확인
#   bash scripts/vultr/browser-check.sh --summary   지금 이미지의 마지막 결과 한 줄(주간 유지보수의 보고) — 통과가 아니면 '경고:'. 늘 0
# 실패해도 배포를 실패로 만들지 않습니다 — 컨테이너는 이미 새 이미지로 떠 있고, 브라우저(계층 2)를 쓰는 출처의 수집만 걸립니다.
# 할 일은 docs/DEVELOPMENT.md §7 '브라우저 컨테이너 켜기'의 '나가는 길 확인'.
#
# 환경변수(시험용): BROWSER_CHECK_MEMINFO(/proc/meminfo 자리) · BROWSER_CHECK_SECONDS(아래 run_seconds)
# =============================================================================
set -euo pipefail

# shellcheck source=scripts/db-common.sh
source "$(dirname "${BASH_SOURCE[0]}")/../db-common.sh"   # BACKUP_DIR · env_file_value, 저장소 최상위로 이동

ctr=my-macro-browser-check
record="$BACKUP_DIR/.last-browser-check"
output="$BACKUP_DIR/.browser-check.log"
run_seconds="${BROWSER_CHECK_SECONDS:-300}"   # 확인 자신의 감시(WATCHDOG_SECONDS 240초)보다 길게 — 그것도 듣지 않을 때의 끝

version_like='[0-9]+\.[0-9]+\.[0-9]'

mode=check
case "${1:-}" in
    '') ;;
    --force) mode=force ;;
    --summary) mode=summary ;;
    *)
        echo "사용: bash scripts/vultr/browser-check.sh [--force | --summary]" >&2
        exit 2 ;;
esac

# 지금 browser 이미지의 ID(없거나 읽지 못하면 빈 값). 이름은 compose가 정한 것을 묻습니다.
image_id() {
    local name
    name="$(docker compose config --images browser 2>/dev/null | head -n 1)" || name=""
    [ -n "$name" ] || return 0
    docker image inspect --format '{{.Id}}' "$name" 2>/dev/null | head -n 1 || true
}

# 확인용 컨테이너를 띄우는 인자 — compose.vultr.yml의 browser 서비스와 같음(시험이 대조). 망만 일부러 없습니다.
run_args=(--network none --cap-drop ALL --security-opt no-new-privileges:true
    --security-opt "seccomp=$PWD/collector/sidecar/seccomp.json" --init --memory 1g --shm-size 256m)

# 확인한 것의 값 — 이미지의 층(파일)·설정(환경변수·사용자 등)과 위 인자의 sha256. 캐시로 다시 만든 이미지는 ID가 달라도 이 값이 같습니다.
image_content() {
    local json
    json="$(docker image inspect --format '{{json .RootFS.Layers}}{{json .Config}}' "$image" 2>/dev/null)" || json=""
    [ -z "$json" ] || printf '%s\n' "$json" "${run_args[@]}" | sha256sum | cut -c1-64
}

# 이 이미지를 어떤 샌드박스 설정으로 띄우는가 — 브라우저 컨테이너와 같은 뜻(false만 끔, sidecar/driver.py).
sandbox="${BROWSER_SANDBOX:-$(env_file_value BROWSER_SANDBOX)}"
if [ "$(printf '%s' "$sandbox" | tr '[:upper:]' '[:lower:]' | tr -d '[:space:]')" = false ]; then sandbox=false; else sandbox=true; fi

image="$(image_id)"
content=""
if [ -n "$image" ]; then content="$(image_content)"; fi
# 기록 한 줄: <UTC 시각> <이미지 내용 값> <샌드박스> <pass|fail|skip> <까닭 — 빈칸 있는 글, 없으면 빈 값>
r_when="" r_content="" r_sandbox="" r_result="" r_why=""
if [ -f "$record" ]; then
    read -r r_when r_content r_sandbox r_result r_why < "$record" || true
fi
same=""                         # 기록이 지금 이미지·지금 설정의 것인가
if [ -n "$content" ] && [ "$r_content" = "$content" ] && [ "$r_sandbox" = "$sandbox" ]; then same=1; fi

# ---------------------------------------------------------------- 요약(주간 유지보수의 보고) — 컨테이너를 띄우지 않고 0으로 끝남
if [ "$mode" = summary ]; then
    if [ -z "$image" ]; then
        echo "경고: 브라우저 이미지를 찾지 못해 확인 결과를 모릅니다"
    elif [ -z "$same" ]; then
        echo "경고: 지금 브라우저 이미지를 확인한 기록이 없습니다"
    else
        case "$r_result" in
            pass) echo "브라우저 이미지의 실제 Chrome 확인 통과($r_when)" ;;
            fail) echo "경고: 브라우저 이미지의 실제 Chrome 확인 실패 — ${r_why:-까닭 모름} · $r_when" ;;
            *) echo "경고: 브라우저 이미지의 실제 Chrome 확인을 돌리지 못함 — ${r_why:-까닭 모름} · ${r_when:-시각 모름}" ;;
        esac
    fi
    exit 0
fi

# ---------------------------------------------------------------- 확인
owns_run=""                     # 이 실행이 잠금을 쥐었는가 — 쥔 쪽만 컨테이너를 지우고 기록을 씁니다
cleanup() {
    [ -z "$owns_run" ] || docker rm -f "$ctr" >/dev/null 2>&1 || true
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

save() {   # $1 = pass|fail|skip, $2 = 까닭
    { printf '%s %s %s %s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "${content:-none}" "$sandbox" "$1" "${2:-}" > "$record.tmp" &&
        mv -f "$record.tmp" "$record"; } 2>/dev/null ||
        echo "경고: 브라우저 이미지 확인의 기록(backups/.last-browser-check)을 남기지 못했습니다."
}
skip() {   # $1 = 까닭
    [ -z "$owns_run" ] || save skip "$1"
    echo "경고: 브라우저 이미지를 확인하지 못했습니다 — $1. 나중에 다시: bash scripts/vultr/browser-check.sh"
    exit 3
}

mkdir -p "$BACKUP_DIR"
if command -v flock >/dev/null 2>&1; then
    exec 8> "$BACKUP_DIR/.browser-check.lock"
    flock -n 8 || skip "다른 확인이 돌고 있음"
fi
owns_run=1

[ -n "$image" ] || skip "browser 이미지를 찾지 못함"
if [ "$mode" = check ] && [ -n "$same" ] && [ "$r_result" = pass ]; then
    echo "✓ 브라우저 이미지의 실제 Chrome 확인: 이미 통과한 이미지입니다($r_when) — 다시 돌리지 않음"
    exit 0
fi
mem_kb="$(awk '$1 == "MemAvailable:" { print $2 }' "${BROWSER_CHECK_MEMINFO:-/proc/meminfo}" 2>/dev/null)" || mem_kb=""
case "$mem_kb" in
    '' | *[!0-9]*) ;;           # 읽지 못하면 그대로 갑니다(컨테이너의 메모리 상한이 지킴)
    *) [ "$mem_kb" -ge 1048576 ] || skip "여유 메모리가 1GB 미만(지금 $((mem_kb / 1024))MB)" ;;
esac

env_args=()
[ "$sandbox" = true ] || env_args=(-e BROWSER_SANDBOX=false)
docker rm -f "$ctr" >/dev/null 2>&1 || true          # 앞 실행이 강제로 죽어 남은 것
echo "   브라우저 이미지를 실제 Chrome으로 확인하는 중(망 없는 컨테이너, 30초 안팎)"
started="$(date +%s)"
rc=0
{ (umask 077 && : > "$output") && chmod 600 "$output"; } 2>/dev/null || skip "출력 파일(backups/.browser-check.log)을 만들지 못함"
# --foreground: 없으면 timeout이 따로 만든 프로세스 묶음 때문에 터미널의 Ctrl-C가 확인이 다 끝난 뒤에야 듣습니다. 이미지 안 확인은 신호를 받고도 바로 끝나지 않아
# 3초 뒤 강제로 끊습니다(남길 것이 없는 컨테이너 — cleanup이 지움).
timeout --foreground -k 3 "$run_seconds" docker run --rm --name "$ctr" --pull never "${run_args[@]}" ${env_args[@]+"${env_args[@]}"} "$image" \
    xvfb-run -a --server-args="-screen 0 1366x768x24" python -m sidecar.selfcheck > "$output" 2>&1 < /dev/null || rc=$?
took=$(($(date +%s) - started))

passed="$(grep -c '^✓ ' "$output" || true)"
failed="$(grep -c '^✗ ' "$output" || true)"
if [ "$rc" = 0 ] && [ "$failed" = 0 ] && [ "$passed" -gt 0 ] && grep -qx '결과: 통과' "$output"; then
    save pass "${passed}개"
    echo "✓ 브라우저 이미지의 실제 Chrome 확인 ${passed}개 통과(${took}초)"
    exit 0
fi

# 통과가 아닌 모든 경우 — docker가 컨테이너를 만들지 못한 것(125)만 '확인하지 못함'이고, 나머지는 이미지의 실패로 봅니다.
[ "$rc" != 125 ] || skip "확인용 컨테이너를 띄우지 못함(backups/.browser-check.log)"
case "$rc" in
    124 | 137) why="${run_seconds}초 안에 끝나지 않았거나 강제로 끝남(종료 코드 $rc)" ;;
    *) if [ "$failed" -gt 0 ]; then why="${failed}건"; else why="끝까지 돌지 못함(종료 코드 $rc)"; fi ;;
esac
save fail "$why"
echo "경고: 브라우저 이미지의 실제 Chrome 확인 실패 — $why. 컨테이너는 새 이미지로 떠 있고 배포는 끝났지만, 브라우저(계층 2)를 쓰는 출처의 수집이 실패할 수 있습니다."
# 실패한 줄. 없으면(Chrome이 뜨지 못함 등) 까닭이 적힌 줄 — 드라이버의 예외는 뒤에 정리 기록이 길게 붙어 끝 줄만으로는 알 수 없습니다. 그것도 없으면 통과 줄을
# 뺀 끝 세 줄. 확인 0번(드라이버의 Node)과 판 모양(점으로 이은 숫자 셋)이 든 줄은 ' — ' 뒤의 상세를 빼고, 그래도 남으면 줄째 뺍니다.
causes() { awk '!/^✓ / && /Error|Exception|FATAL|Failed|exited/ { print; if (++n == 4) exit } END { exit n == 0 }' "$output"; }
{ if [ "$failed" -gt 0 ]; then grep '^✗ ' "$output" | head -n 8; else causes || grep -v -e '^✓ ' -e '^[[:space:]]*$' "$output" | tail -n 3; fi; } |
    while IFS= read -r line; do
        if [[ "$line" == '✗ 0.'* || "$line" =~ $version_like ]]; then line="${line%% — *}"; fi
        [[ "$line" =~ $version_like ]] || printf '     %s\n' "${line:0:300}"
    done || true
echo "     전체 출력: backups/.browser-check.log · 다시 확인: bash scripts/vultr/browser-check.sh · 할 일: docs/DEVELOPMENT.md §7 '나가는 길 확인'"
exit 1
