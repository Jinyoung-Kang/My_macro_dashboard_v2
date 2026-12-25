#!/usr/bin/env bash
# =============================================================================
# scripts/vultr/pkg-state.sh — 설치가 덜 끝난 꾸러미를 가려내는 공용 함수(ADR 0053). 혼자 실행하지 않습니다(source).
# 지금 쓰는 곳: maintenance.sh(덜 끝났으면 올리지도 재부팅하지도 않고 멈춤), reboot-check.sh(재부팅하라고 하기 전에 마저 끝내라고 알림) —
# 두 곳의 판정이 다르면 한쪽은 "재부팅하지 않기", 다른 쪽은 "재부팅 필요"라고 말하게 됩니다. 읽기만 합니다.
# =============================================================================
# shellcheck disable=SC2034  # maintenance.sh가 씁니다
KERNEL_PKGS=(linux-generic linux-image-generic linux-headers-generic)

unfinished_pkgs() {   # 설치가 덜 끝난 꾸러미 이름만(없으면 빈 값). 올림이 설정 단계에서 실패하면 새 판은 이미 풀려 있어 보류 목록에 나오지 않습니다(QA-1144)
    local name state out=""
    for name in "$@"; do
        state="$(dpkg-query -W '-f=${Status}' "$name" 2>/dev/null)" || continue      # 설치하지 않은 꾸러미
        case "${state##* }" in half-installed | unpacked | half-configured | triggers-awaited | triggers-pending) out+="$name " ;; esac
    done
    printf '%s' "${out% }"
}

unfinished_kernel() {   # 설치가 덜 끝난 커널 꾸러미(없으면 빈 값). 부팅 파일(initramfs·grub)은 linux-image-<판>의 뒤따르는 단계(trigger)가
    # 만들어, 거기서 실패하면 메타 꾸러미는 멀쩡하고 그 꾸러미만 덜 끝난 채 남습니다 — 그대로 재부팅하면 부팅하지 못할 수 있습니다.
    # 그 꾸러미는 이름에 판이 들어 있어 linux-image로만 내고, 온전한 이름은 표준오류로(유지보수에서는 서버의 출력 파일에 남음).
    local images out
    images="$(dpkg-query -W '-f=${Package}\n' 'linux-image-*' 2>/dev/null | grep -E '^linux-image-(unsigned-)?[0-9]' || true)"
    # shellcheck disable=SC2086  # 이름 목록은 나뉘어야 합니다
    images="$(unfinished_pkgs $images)"
    [ -z "$images" ] || echo "설치가 덜 끝난 커널 꾸러미: $images" >&2
    out="$(unfinished_pkgs "${KERNEL_PKGS[@]}")${images:+ linux-image}"
    printf '%s' "${out# }"
}
