#!/usr/bin/env bash
# =============================================================================
# scripts/vultr/remind.sh — 정해 둔 날에 '사람이 할 일'을 운영 텔레그램 봇으로 한 통 알립니다(2026-12-07 사용자 결정 — 설정 저장·보류 풀기를
# 서버가 대신 하지 않고 알림만 보냄).
#
# 글은 scripts/vultr/reminders/<이름>.txt(이름 = yyyy-MM-dd-<영문 소문자·숫자·->, 머리 날짜 = 보내는 KST 날짜)에 둡니다. 이 스크립트는 글을 보낼 뿐
# 설정·장부·주문을 건드리지 않습니다 — 백엔드·DB를 부르지 않습니다.
#
# 사용(저장소 최상위로 옮겨 .env·backups/를 봄):
#   bash scripts/vultr/remind.sh <이름>             오늘(KST)이 그 이름의 날짜일 때만 보냄. 같은 이름은 한 번만(보낸 기록 backups/.remind-sent).
#                                                   날짜가 다르면 조용히 끝남 — cron 줄(월·일만 적음)이 다른 해에 돌아도 보내지 않습니다. 늘 0으로 끝남
#   bash scripts/vultr/remind.sh --test <이름>      날짜·보낸 기록과 상관없이 '[시험 전송]' 머리를 붙여 지금 한 통(보낸 기록을 남기지 않음)
#   bash scripts/vultr/remind.sh --print <이름>     보내지 않고 글만 찍음
#
# cron(서버 시간대 UTC — KST 15:40 = 06:40, 16:00 = 07:00). 같은 줄을 두 시각에 걸면 첫 번째가 못 보냈을 때(재부팅·텔레그램 실패)만 두 번째가 보냅니다:
#   40 6,8 7 12 * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/remind.sh 2026-12-07-hold-release
# 지난 알림의 cron 줄과 글 파일은 지웁니다(DEVELOPMENT §7 '할 일 알림').
# 결과는 syslog(태그 my-macro-remind):  journalctl -t my-macro-remind
# 텔레그램은 scripts/vultr/notify-common.sh(운영 봇 — 토큰·채팅 ID는 curl 설정(stdin)으로). 글에 비밀값·tailnet 이름·실제 계좌 자료를 넣지 않습니다.
# =============================================================================
set -euo pipefail

# cron의 PATH는 /usr/bin:/bin뿐입니다(뒤에 덧붙여 앞선 PATH가 먼저).
export PATH="${PATH:+$PATH:}/usr/local/bin:/usr/bin:/bin"
# shellcheck source=scripts/db-common.sh
source "$(dirname "${BASH_SOURCE[0]}")/../db-common.sh"   # env_file_value · BACKUP_DIR, 저장소 최상위로 이동
# shellcheck source=scripts/vultr/notify-common.sh
source "$DB_SCRIPTS_DIR/vultr/notify-common.sh"           # notify_telegram

tag=my-macro-remind
usage() { echo "사용: bash scripts/vultr/remind.sh [--test | --print] <이름>  (글: scripts/vultr/reminders/<이름>.txt)" >&2; exit 2; }

mode=send
case "${1:-}" in
    --test) mode=test; shift ;;
    --print) mode=print; shift ;;
esac
[ "$#" -eq 1 ] || usage
name="$1"
# 이름은 날짜로 시작하는 파일 이름 조각만 받습니다(경로·빈칸 없음).
if [[ ! "$name" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}-[a-z0-9-]+$ ]]; then usage; fi
day="${name:0:10}"
file="$DB_SCRIPTS_DIR/vultr/reminders/$name.txt"

# cron 길(mode=send)은 아무것도 찍지 않고 늘 0으로 끝납니다 — 사유는 syslog에.
quiet_fail() {
    if [ "$mode" = send ]; then
        logger -t "$tag" -p user.warning "$1" || true
        exit 0
    fi
    echo "✗ $1" >&2
    exit 1
}

today="$(TZ=Asia/Seoul date +%F)"
if [ "$mode" = send ] && [ "$today" != "$day" ]; then
    exit 0   # 그날이 아님(다른 해의 같은 월·일 포함)
fi

[ -f "$file" ] || quiet_fail "$name: 글 파일이 없음(scripts/vultr/reminders/$name.txt)"
text="$(cat "$file")"
[ -n "$text" ] || quiet_fail "$name: 글이 비어 있음"
# 텔레그램 한 통의 상한은 4096자입니다 — 넘는 글은 보내지 않습니다(잘린 안내를 보내지 않게). cron의 로캘은 C라 ${#text}가 바이트 수가 되므로,
# UTF-8의 이어지는 바이트(0x80~0xBF)를 뺀 바이트 수로 글자를 셉니다(로캘과 상관없이 같은 값).
char_count() {
    local LC_ALL=C s="$1"
    s="${s//[$'\x80'-$'\xBF']/}"
    printf '%s' "${#s}"
}
chars="$(char_count "$text")"
if [ "$chars" -gt 3900 ]; then quiet_fail "$name: 글이 너무 김(${chars}자 — 3900자까지)"; fi

if [ "$mode" = print ]; then
    printf '%s\n' "$text"
    exit 0
fi

sent="$BACKUP_DIR/.remind-sent"
if [ "$mode" = send ] && grep -qxF "$name" "$sent" 2>/dev/null; then
    logger -t "$tag" "$name: 이미 보냄 — 건너뜀" || true
    exit 0
fi

if [ "$mode" = test ]; then
    text="[시험 전송 — 실제 알림은 $day 에 옵니다]"$'\n\n'"$text"
fi

rc=0
notify_telegram "$text" || rc=$?
case "$rc" in
    0)
        if [ "$mode" = test ]; then
            echo "✓ 시험 전송: $name"
        else
            { mkdir -p "$BACKUP_DIR" && printf '%s\n' "$name" >> "$sent"; } ||
                logger -t "$tag" -p user.warning "$name: 보낸 기록을 남기지 못함" || true
            logger -t "$tag" "$name: 보냄" || true
        fi ;;
    2) quiet_fail "$name: 텔레그램 값이 없어 알리지 않음" ;;
    *) quiet_fail "$name: 텔레그램 알림을 보내지 못함 — 다음 실행에 다시" ;;
esac
exit 0
