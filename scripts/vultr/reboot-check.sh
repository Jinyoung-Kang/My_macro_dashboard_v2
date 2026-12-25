#!/usr/bin/env bash
# =============================================================================
# scripts/vultr/reboot-check.sh — Vultr 서버에 재부팅이 필요한지, Livepatch가 제대로 도는지 봅니다(ADR 0023 개정 2026-11-12).
#
# 자동 보안 업데이트는 커널을 설치만 하고 재부팅하지 않습니다(매매 시각을 피해 사람이 재부팅). Livepatch(Ubuntu Pro)가 긴급 커널 패치를
# 재부팅 없이 막지만 모든 커널 수정을 덮지는 않고, 지금 커널의 Livepatch 지원 기한(UpgradeRequiredDate)이 지나면 새 커널로 재부팅해야
# 이어집니다. 이 스크립트가 그 신호를 모읍니다:
#   · /var/run/reboot-required(패키지 목록은 .pkgs)가 있음
#   · Livepatch가 지금 커널을 지원하지 않음, 점검·적용이 실패함, 지원 기한이 30일 안이거나 지남, 마지막 점검이 48시간보다 오래됨,
#     상태를 읽지 못함(canonical-livepatch 없음 등)
#   · 커널 설치가 덜 끝남(scripts/vultr/pkg-state.sh — 주간 유지보수와 같은 판정). 이때는 재부팅하라고 하지 않고 먼저 마저 끝내라고 합니다 —
#     덜 끝난 커널로 재부팅하면 부팅하지 못할 수 있습니다(ADR 0053 덧붙임 2026-12-25)
# Livepatch 상태는 root가 아니면 sudo -n으로 읽습니다(QA-417 후속 — cron에는 사용자 세션 버스가 없어 root가 아닌 사용자의 snap 실행이
# 'is not a snap cgroup'으로 실패함, 2026-11-20 서버 재현). sudo -n이 안 되는 곳(PC 등)에서는 그냥 부릅니다.
#
# 사용(저장소 최상위로 옮겨 .env·backups/를 봄):
#   bash scripts/vultr/reboot-check.sh                       cron — 걸린 것이 있으면 운영 텔레그램 봇으로 한 통(사유 + '할 일',
#                                                            같은 KST 날짜에 같은 글은 다시 보내지 않음), 없으면 syslog에만. 늘 0으로 끝남.
#                                                            이 길은 먼저 디스크·inode 점검(scripts/vultr/disk-check.sh — 따로 알림, 따로 syslog 태그)도 부름
#   bash scripts/vultr/reboot-check.sh --summary             한 줄만 찍음(deploy.sh 끝 요약 — 서버에서만 돎)
#   bash scripts/vultr/reboot-check.sh --summary-if-server   서버(.env의 COMPOSE_FILE에 compose.vultr.yml)일 때만 한 줄(make status —
#                                                            PC에는 Livepatch가 없어 늘 경고가 되므로 찍지 않음)
#
# cron(서버의 ubuntu 사용자, 서버 시간대는 UTC): 매일 07:10 UTC = 16:10 KST(한국 장이 끝난 뒤 — 권장 재부팅 시각 16:00~21:00의 앞):
#   10 7 * * * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/reboot-check.sh
# 결과는 syslog(태그 my-macro-reboot-check):  journalctl -t my-macro-reboot-check
# 텔레그램은 backup-s3.sh와 같은 운영 봇(TELEGRAM_BOT_TOKEN·TELEGRAM_CHAT_ID)이고, 토큰·채팅 ID는 curl 설정(stdin)으로 넘겨 인자에 남기지 않습니다.
# 시험은 재부팅 표시 경로를 REBOOT_REQUIRED_FILE로 바꿉니다.
# =============================================================================
set -euo pipefail

# cron의 PATH는 /usr/bin:/bin뿐입니다 — canonical-livepatch는 snap(/snap/bin)입니다(뒤에 덧붙여 앞선 PATH가 먼저).
export PATH="${PATH:+$PATH:}/snap/bin:/usr/local/bin:/usr/bin:/bin"
# shellcheck source=scripts/db-common.sh
source "$(dirname "${BASH_SOURCE[0]}")/../db-common.sh"   # env_file_value · BACKUP_DIR, 저장소 최상위로 이동

tag=my-macro-reboot-check
mode="${1:-}"
case "$mode" in
    '' | --summary) ;;
    --summary-if-server)
        case ":$(env_file_value COMPOSE_FILE):" in *:compose.vultr.yml:*) ;; *) exit 0 ;; esac ;;
    *) echo "사용: bash scripts/vultr/reboot-check.sh [--summary | --summary-if-server]" >&2; exit 2 ;;
esac

# 디스크·inode 점검(disk-check.sh — 80%·90%를 넘으면 운영 봇으로 따로 한 통). cron 줄을 따로 두지 않고 이 cron 길(요약이 아닌 실행)에 얹습니다
# (2026-11-27 — 새 crontab 줄 없이 다음 배포부터 돎). 아래의 이른 exit 0들과 Livepatch 읽기(못 읽으면 다시 물으며 기다림)보다 앞에서 부르고,
# 그 스크립트가 없거나 실패해도 이 스크립트의 판정·알림·종료 코드는 그대로입니다(출력은 버리고 실패만 그쪽 태그로 syslog에).
if [ "$mode" = "" ] && [ -f scripts/vultr/disk-check.sh ]; then
    bash scripts/vultr/disk-check.sh >/dev/null 2>&1 ||
        logger -t my-macro-disk-check -p user.warning "disk-check.sh가 실패함(reboot-check.sh의 cron 길이 부름)" || true
fi

# 주간 유지보수(maintenance.sh, ADR 0053)가 보내지 못한 보고(backups/.maintenance-unsent — 이름 조회가 깨져 실패 알림조차 못 나갔을 때 등)를
# 다시 보냅니다. 보내면 지웁니다. 이 스크립트의 판정·알림·종료 코드와는 따로입니다.
if [ "$mode" = "" ] && [ -s "$BACKUP_DIR/.maintenance-unsent" ] && [ -f scripts/vultr/notify-common.sh ]; then
    # shellcheck source=scripts/vultr/notify-common.sh
    source scripts/vultr/notify-common.sh
    if notify_telegram "지난 주간 유지보수 보고를 보내지 못해 다시 보냅니다(reboot-check.sh):"$'\n\n'"$(cat "$BACKUP_DIR/.maintenance-unsent")"; then
        rm -f "$BACKUP_DIR/.maintenance-unsent"
        logger -t my-macro-maintenance "보내지 못했던 보고를 reboot-check.sh가 다시 보냄" || true
    fi
fi

reasons=()
needs_reboot=""

# 1. 재부팅 표시 — 패키지 이름은 앞의 여덟 개까지.
flag="${REBOOT_REQUIRED_FILE:-/var/run/reboot-required}"
if [ -e "$flag" ]; then
    needs_reboot=1
    pkgs="$( (sort -u "$flag.pkgs" 2>/dev/null || true) | sed '/^$/d' | head -n 8 | paste -sd, - | sed 's/,/, /g')"
    reasons+=("재부팅 필요${pkgs:+(패키지: $pkgs)}")
fi

# 1-2. 커널 설치가 덜 끝났는지. 자동 업데이트가 설치하는 중에도 잠깐 이 모양이라, 알림을 보내는 cron 길만 1분 간격으로 열 번까지 다시 봅니다.
kernel_left=""
if [ -f scripts/vultr/pkg-state.sh ]; then
    # shellcheck source=scripts/vultr/pkg-state.sh
    source scripts/vultr/pkg-state.sh
    for attempt in 1 2 3 4 5 6 7 8 9 10; do
        kernel_left="$(unfinished_kernel 2>/dev/null)"
        if [ -z "$kernel_left" ] || [ "$mode" != "" ] || [ "$attempt" = 10 ]; then break; fi
        sleep 60
    done
    [ -z "$kernel_left" ] || reasons+=("커널 설치가 덜 끝남($kernel_left) — 끝내기 전에는 재부팅하지 않기")
fi

# 2. Livepatch — 지금 돌고 있는 커널의 항목(없으면 첫 항목)을 봅니다. 판정은 아래 python 한 곳.
livepatch_ok=""
livepatch_issue=""
# QA-417: cron(16:10 KST)에서는 root가 아닌 사용자로 부르면 늘 실패했습니다 — snap은 실행될 때 자기 프로세스를 systemd의 추적용 scope로
# 옮기는데, root가 아니면 사용자 세션 버스로 하고 cron에는 그 버스가 없습니다(ssh 세션이 떠 있는 동안만 있음 — 그래서 손으로는 늘 읽혔음).
# root가 아니면 sudo -n(절대 경로·고정 인자)으로 읽고, 세 번까지(사이 REBOOT_CHECK_RETRY_SECONDS초, 기본 10) 다시 묻고,
# 끝내 못 읽으면 마지막 오류의 첫 줄을 사유에 남깁니다.
lp_json=""
lp_err=""
if lp_bin="$(command -v canonical-livepatch 2>/dev/null)"; then
    lp_cmd=("$lp_bin")
    if [ "$(id -u)" != 0 ] && command -v sudo >/dev/null 2>&1 &&
            sudo -n -l "$lp_bin" status --format json >/dev/null 2>&1; then
        lp_cmd=(sudo -n "$lp_bin")
    fi
    err_file="$(mktemp)"
    trap 'rm -f "$err_file"' EXIT
    for attempt in 1 2 3; do
        if lp_json="$("${lp_cmd[@]}" status --format json 2>"$err_file")"; then
            lp_err=""
            break
        fi
        lp_json=""
        lp_err="$(head -n 1 "$err_file" | tr -d '\r' | cut -c1-120)"
        [ "$attempt" = 3 ] || sleep "${REBOOT_CHECK_RETRY_SECONDS:-10}"
    done
fi
if ! command -v canonical-livepatch >/dev/null 2>&1; then
    reasons+=("Livepatch 상태를 읽지 못함(canonical-livepatch 없음 — pro status를 보세요)")
    livepatch_issue=1
elif [ -z "$lp_json" ]; then
    reasons+=("Livepatch 상태를 읽지 못함(canonical-livepatch status 3번 실패${lp_err:+: $lp_err} — pro status를 보세요)")
    livepatch_issue=1
else
    lp_out="$(LP_JSON="$lp_json" python3 - <<'PY' 2>/dev/null
import json, os
from datetime import date, datetime, timezone

try:
    data = json.loads(os.environ["LP_JSON"])
    entries = data.get("Status") or []
    entry = next((e for e in entries if e.get("Running")), entries[0])
except Exception:
    print("WARN\tLivepatch 상태를 읽지 못함(응답 모양이 다름)")
    raise SystemExit(0)

kernel = entry.get("Kernel") or "?"
supported = entry.get("Supported") or ""
patch = entry.get("Livepatch") or {}
check_state, state = patch.get("CheckState") or "", patch.get("State") or ""
warn = []
if supported != "supported":
    warn.append(f"Livepatch가 지금 커널({kernel})을 지원하지 않음({supported or '모름'})")
if "fail" in check_state or "fail" in state:
    warn.append(f"Livepatch 실패(점검 {check_state or '?'} · 적용 {state or '?'})")
due = entry.get("UpgradeRequiredDate") or ""
if due:
    try:
        left = (date.fromisoformat(due) - datetime.now(timezone.utc).date()).days
        if left < 0:
            warn.append(f"Livepatch 지원 기한이 지남({due} — 새 커널로 재부팅 필요)")
        elif left <= 30:
            warn.append(f"Livepatch 지원 기한 임박({due}, {left}일 남음 — 새 커널로 재부팅 필요)")
    except ValueError:
        pass
last = data.get("Last-Check") or ""
if last:
    try:
        hours = (datetime.now(timezone.utc) - datetime.fromisoformat(last.replace("Z", "+00:00"))).total_seconds() / 3600
        if hours > 48:
            warn.append(f"Livepatch 마지막 점검이 {int(hours)}시간 전")
    except ValueError:
        pass
for line in warn:
    print("WARN\t" + line)
if not warn:
    print(f"OK\tLivepatch 정상(커널 {kernel}{', 기한 ' + due if due else ''})")
PY
)" || true
    [ -n "$lp_out" ] || lp_out=$'WARN\tLivepatch 상태를 읽지 못함(판정 실패)'
    while IFS=$'\t' read -r kind text; do
        case "$kind" in
            OK) livepatch_ok="$text" ;;
            WARN)
                reasons+=("$text")
                case "$text" in *"새 커널로 재부팅"*) needs_reboot=1 ;; *) livepatch_issue=1 ;; esac ;;
        esac
    done <<< "$lp_out"
fi

if [ "${#reasons[@]}" -eq 0 ]; then
    summary="재부팅 필요 없음 · $livepatch_ok"
else
    summary="경고: $(printf '%s; ' "${reasons[@]}")"
    summary="${summary%; }"
    if [ -n "$kernel_left" ]; then
        summary+=" — 먼저 sudo dpkg --configure -a, 그다음 sudo apt-get -f install"
    elif [ -n "$needs_reboot" ]; then
        summary+=" — 재부팅은 16:00~21:00 KST에(한국 장·미국 장을 피함 — 정기 결정은 DEVELOPMENT §7 '배포 창' 표에서 시각을 보고 피함, 순서는 '재부팅 뒤 확인')"
    else
        summary+=" — DEVELOPMENT §7 '재부팅 뒤 확인'"
    fi
fi

if [ "$mode" != "" ]; then
    echo "$summary"
    exit 0
fi

# cron — 걸린 것이 없으면 syslog에만 남깁니다.
if [ "${#reasons[@]}" -eq 0 ]; then
    logger -t "$tag" "점검: $summary" || true
    exit 0
fi
logger -t "$tag" -p user.warning "점검: $summary" || true

# 같은 KST 날짜에 같은 글은 한 번만(손으로 다시 돌려도 겹쳐 보내지 않음). 보낸 뒤에만 남깁니다.
sent="$BACKUP_DIR/.reboot-check-sent"
stamp="$(TZ=Asia/Seoul date +%F) $(printf '%s' "$summary" | md5sum | cut -c1-16)"
if [ "$(cat "$sent" 2>/dev/null || true)" = "$stamp" ]; then
    logger -t "$tag" "오늘 같은 알림을 이미 보냄 — 건너뜀" || true
    exit 0
fi

# 운영 알림에는 할 일을 함께 적습니다(2026-11-13 사용자 요청 — 받은 사람이 그대로 따라 할 수 있게). 한 줄 요약(--summary)은 그대로입니다.
if [ -n "$kernel_left" ]; then
    text="[운영 서버] 커널 설치가 덜 끝남"
elif [ -n "$needs_reboot" ]; then text="[운영 서버] 재부팅 필요"; else text="[운영 서버] Livepatch 확인 필요"; fi
text+=$'\n\n사유\n'"$(printf '• %s\n' "${reasons[@]}")"
if [ -n "$kernel_left" ]; then
    # 재부팅 할 일은 적지 않습니다 — 마저 끝낸 다음 날의 점검이 재부팅이 필요하면 그때 알립니다.
    text+=$'\n\n할 일 — 커널 설치 마저 끝내기(끝나기 전에는 재부팅하지 않기)'
    text+=$'\n1. 셸에서 차례로\n   ssh ubuntu@my-macro-app\n   sudo dpkg --configure -a\n   sudo apt-get -f install'
    text+=$'\n2. 확인(\'커널 설치가 덜 끝남\'이 없으면 됨)\n   cd ~/My_macro_dashboard_v2 && bash scripts/vultr/reboot-check.sh --summary'
    text+=$'\n3. 2에 \'재부팅 필요\'가 남으면 그때 재부팅(16:00~21:00 KST, DEVELOPMENT §7 \'재부팅 뒤 확인\')'
elif [ -n "$needs_reboot" ]; then
    text+=$'\n\n할 일 — 재부팅(16:00~21:00 KST)'
    text+=$'\n1. Vultr 화면 > my-macro-app > Server > Restart'
    text+=$'\n   또는 셸에서'
    text+=$'\n   ssh ubuntu@my-macro-app\n   sudo reboot'
    text+=$'\n2. 1~2분 뒤 셸에서 확인'
    text+=$'\n   cd ~/My_macro_dashboard_v2 && getent hosts api.telegram.org && docker compose ps && bash scripts/vultr/reboot-check.sh --summary'
    text+=$'\n3. 2의 첫 줄(주소)이 비면 DNS 복구(QA-415)'
    text+=$'\n   sudo bash scripts/vultr/tailscale-up.sh && docker compose restart backend collector frontend browser caddy'
fi
if [ -n "$livepatch_issue" ]; then
    text+=$'\n\n할 일 — Livepatch 확인'
    text+=$'\n1. 셸에서 상태 보기\n   ssh ubuntu@my-macro-app\n   sudo canonical-livepatch status; pro status'
    text+=$'\n2. 다음 날 점검에서 사라지면 할 일 없음'
fi
text+=$'\n\n참고\n'
if [ -n "$kernel_left" ]; then
    text+=$'주간 유지보수(토 17:30 KST)도 이 상태에서는 아무것도 올리지 않고 멈춥니다.'
    text+=$'\n\n직접 하기 어려우면 Claude Code에 "커널 설치 마저 끝내 줘"라고 하면 됩니다.'
elif [ -n "$needs_reboot" ]; then
    text+=$'한국 장·미국 장을 피한 시각입니다. 정기 결정은 DEVELOPMENT §7 \'배포 창\' 표에서 시각을 보고 피합니다. 순서는 같은 절의 \'재부팅 뒤 확인\'.'
    text+=$'\n\n직접 하기 어려우면 Claude Code에 "재부팅해 줘"라고 하면 됩니다.'
else
    text+=$'자세한 것은 DEVELOPMENT §7 \'재부팅 뒤 확인\'.'
    text+=$'\n\n직접 하기 어려우면 Claude Code에 "Livepatch 확인해 줘"라고 하면 됩니다.'
fi

token="$(env_file_value TELEGRAM_BOT_TOKEN)"
chat="$(env_file_value TELEGRAM_CHAT_ID)"
if [ -z "$token" ] || [ -z "$chat" ] || [[ "$token$chat" =~ [[:space:]\"\\] ]] || ! command -v curl >/dev/null 2>&1; then
    logger -t "$tag" -p user.warning "텔레그램 값이 없어 알리지 않음" || true
    exit 0
fi
if printf 'url = "https://api.telegram.org/bot%s/sendMessage"\ndata-urlencode = "chat_id=%s"\n' "$token" "$chat" |
        curl -sS --fail -o /dev/null --max-time 10 -K - --data-urlencode "text=$text" >/dev/null 2>&1; then
    { mkdir -p "$BACKUP_DIR" && printf '%s\n' "$stamp" > "$sent"; } || logger -t "$tag" -p user.warning "보낸 기록을 남기지 못함" || true
else
    logger -t "$tag" -p user.warning "텔레그램 알림을 보내지 못함 — 다음 실행에 다시" || true
fi
exit 0
