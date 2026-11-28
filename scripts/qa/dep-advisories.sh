#!/usr/bin/env bash
# scripts/qa/dep-advisories.sh — Maven 런타임 의존성(백엔드)의 알려진 취약점을 GitHub Advisory DB에서 조회.
# 사용: bash scripts/qa/dep-advisories.sh  (gh CLI 로그인 필요 — CI에서는 GH_TOKEN, 네트워크 1회/의존성)
# pip-audit·npm audit은 CI(.github/workflows/ci.yml)와 주간 의존성 점검(.github/workflows/deps-audit.yml — ADR 0053)이 다루므로 여기서는 Maven만.
# 끝 코드(주간 의존성 점검이 이것으로 빨강·초록을 정함 — QA-1043):
#   0 모든 의존성에 알려진 공시 없음 · 1 공시가 있는 의존성이 있음 · 2 조회하지 못함(의존성 목록·Advisory API 실패 — 깨끗하다고 보지 않음)
#   공시와 조회 실패가 함께 있으면 1.
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
export JAVA_HOME="${JAVA_HOME:-$(/usr/libexec/java_home -v 21 2>/dev/null)}"
list="$(mktemp "${TMPDIR:-/tmp}/mvndeps.XXXXXX")"
err="$(mktemp "${TMPDIR:-/tmp}/mvndeps-err.XXXXXX")"
trap 'rm -f "$list" "$err"' EXIT
(cd "$ROOT/backend" && mvn -q -B dependency:list -DincludeScope=runtime -DoutputFile="$list" >/dev/null) || { echo "mvn dependency:list 실패"; exit 2; }

# QA-1043: 예전에는 판정 변수를 파이프 안의 while(하위 셸)에서만 바꿔 공시가 있어도 0으로 끝났고, API 호출의 실패도 빈 결과처럼 '✓'로 찍었습니다.
# 목록은 프로세스 치환으로 넘겨 while이 이 셸에서 돌고, gh가 실패하면 '?'로 찍고 셉니다.
found=0
failed=0
total=0
while IFS=: read -r group artifact version; do
  [ -n "$group" ] && [ -n "$artifact" ] && [ -n "$version" ] || continue
  total=$((total + 1))
  if ! result="$(gh api -X GET /advisories -f ecosystem=maven -f affects="$group:$artifact@$version" -f per_page=20 --jq '.[] | "\(.severity) \(.ghsa_id) \(.cve_id // "-") \(.summary)"' 2>"$err")"; then
    echo "? $group:$artifact:$version — 조회 실패: $(head -n 1 "$err" | cut -c1-160)"
    failed=$((failed + 1))
    continue
  fi
  if [ -n "$result" ]; then
    echo "✗ $group:$artifact:$version"; printf '%s\n' "$result" | sed 's/^/    /'; found=$((found + 1))
  else
    echo "✓ $group:$artifact:$version"
  fi
done < <(grep -E "^\s+[a-zA-Z]" "$list" | sed -E 's/^\s+//; s/:(jar|pom):/:/; s/:(compile|runtime).*//' | sort -u)

echo "점검: 런타임 의존성 ${total}개 — 공시 ${found}개 · 조회 실패 ${failed}개"
[ "$total" -gt 0 ] || { echo "의존성 목록이 비었습니다(mvn dependency:list 출력 모양 확인)"; exit 2; }
[ "$found" -eq 0 ] || exit 1
[ "$failed" -eq 0 ] || exit 2
exit 0
