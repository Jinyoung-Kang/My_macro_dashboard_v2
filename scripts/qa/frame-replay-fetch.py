#!/usr/bin/env python3
"""프레임 펼치기 재실행 대조(ADR 0057 단계 3)의 입력을 받아 둡니다 — 읽기(GET)만 합니다.

운영(또는 QA) 스택에서 지금 프레임 판·설정 판과, 그 판으로 보낸 Claude 결정(정기·수동 결정과 장중 판단)의 패킷 글자·사용량·모델 응답을
폴더 하나에 적습니다. 그 폴더가 backend 시험 범위의 도구(FrameReplayRunner)의 입력입니다.

  python3 scripts/qa/frame-replay-fetch.py --out backups/frame-replay
  python3 scripts/qa/frame-replay-fetch.py --out backups/frame-replay --base http://127.0.0.1:18082 --limit 40

지키는 것:
- 폴더는 저장소 밖(git이 보지 않는 곳)이어야 합니다 — 운영 결정의 패킷·응답 원문이 들어갑니다. 저장소 안의 추적되는 자리면 멈춥니다.
- 패킷은 결정 행의 해시(packetHash)와 글자가 맞는 것만 적습니다. 응답의 그 칸 바이트를 그대로 먼저 대조하고, 안 맞으면 다시 적은 글자로
  대조하고, 그래도 안 맞으면 그 건은 건너뜁니다(다른 글자로 다시 보내 견주지 않게).
- 화면에는 건수만 적습니다(패킷·응답의 내용은 적지 않음).
- 주소는 --base, 없으면 저장소 최상위 .env의 TAILNET_DOMAIN으로 만든 운영 앞문입니다(값을 화면에 적지 않음).
- 지도 모드 팔(arms.json과 후보 그래프 파일)은 이 스크립트가 만들지 않습니다 — 받은 뒤 그 폴더에 손으로 둡니다.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import subprocess
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BOOKS = ["claude", "claude2", "kr_claude", "kr_claude2"]
KINDS = ("SCHEDULED", "MANUAL")
INTRADAY_PREFIX = "INTRADAY_"


def raw_value(body: bytes, key: str) -> bytes | None:
    """JSON 글자 `body`에서 `"key":{…}` 객체 값의 바이트를 그대로 — 따옴표 안의 중괄호는 세지 않습니다. 없거나 객체가 아니면 None."""
    marker = b'"' + key.encode("utf-8") + b'":{'
    start = body.find(marker)
    if start < 0:
        return None
    begin = start + len(marker) - 1
    depth = 0
    in_string = False
    escaped = False
    for index in range(begin, len(body)):
        char = body[index]
        if in_string:
            if escaped:
                escaped = False
            elif char == 0x5C:
                escaped = True
            elif char == 0x22:
                in_string = False
        elif char == 0x22:
            in_string = True
        elif char == 0x7B:
            depth += 1
        elif char == 0x7D:
            depth -= 1
            if depth == 0:
                return body[begin:index + 1]
    return None


def packet_text(body: bytes, packet, packet_hash: str | None) -> tuple[str | None, str]:
    """결정 상세 응답에서 보낸 패킷 글자를 되찾습니다 → (글자, 어느 길로 맞았는지). 해시와 맞는 글자가 없으면 (None, 사유)."""
    if not packet_hash:
        return None, "해시 없음"
    raw = raw_value(body, "packet")
    if raw is not None and hashlib.sha256(raw).hexdigest() == packet_hash:
        return raw.decode("utf-8"), "원문 바이트"
    if packet is not None:
        again = json.dumps(packet, ensure_ascii=False, separators=(",", ":"))
        if hashlib.sha256(again.encode("utf-8")).hexdigest() == packet_hash:
            return again, "다시 적은 글자"
    return None, "해시 불일치"


def wanted(kind: str | None) -> bool:
    return kind in KINDS or (kind or "").startswith(INTRADAY_PREFIX)


def model_response(raw) -> dict | None:
    """모델이 보낸 원문(responseRaw)이 JSON 객체면 그 객체, 아니면 None(없는 응답을 만들지 않음)."""
    if not isinstance(raw, str):
        return None
    try:
        parsed = json.loads(raw)
    except ValueError:
        return None
    return parsed if isinstance(parsed, dict) else None


def default_base() -> str | None:
    env = ROOT / ".env"
    if not env.exists():
        return None
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("TAILNET_DOMAIN="):
            domain = line.split("=", 1)[1].strip().strip('"').strip("'")
            return f"https://my-macro-app.{domain}" if domain else None
    return None


def tracked_by_git(path: Path) -> bool:
    """그 폴더가 이 저장소 안이고 git이 보는 자리인가 — 무시되는 자리(backups/ 등)나 저장소 밖이면 False."""
    try:
        path.resolve().relative_to(ROOT)
    except ValueError:
        return False
    ignored = subprocess.run(["git", "-C", str(ROOT), "check-ignore", "-q", str(path.resolve())], check=False)
    return ignored.returncode != 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="프레임 펼치기 재실행 대조의 입력을 받아 둡니다(GET만).")
    parser.add_argument("--out", required=True, help="적을 폴더(저장소 밖이나 git이 보지 않는 곳)")
    parser.add_argument("--base", help="스택 주소(없으면 .env의 TAILNET_DOMAIN으로 만든 운영 앞문)")
    parser.add_argument("--books", default=",".join(BOOKS), help="계좌 코드(쉼표로)")
    parser.add_argument("--limit", type=int, default=60, help="계좌마다 훑을 최근 결정 수(1~500)")
    args = parser.parse_args(argv)

    out = Path(args.out)
    if tracked_by_git(out):
        print(f"✗ {out}는 git이 보는 자리입니다 — 운영 결정의 원문을 저장소에 두지 않습니다(backups/ 아래나 저장소 밖으로).", file=sys.stderr)
        return 2
    base = (args.base or default_base() or "").rstrip("/")
    if not base:
        print("✗ 주소가 없습니다 — --base를 주거나 .env에 TAILNET_DOMAIN을 두세요.", file=sys.stderr)
        return 2
    calls = 0

    def get(path: str) -> bytes:
        nonlocal calls
        calls += 1
        with urllib.request.urlopen(base + path, timeout=60) as response:  # noqa: S310 — 주소는 운영자가 준 스택
            return response.read()

    frame = json.loads(get("/api/paper/framework"))["current"]
    settings = json.loads(get("/api/paper/settings"))
    (out / "cases").mkdir(parents=True, exist_ok=True)
    (out / "frame.json").write_text(json.dumps({"version": frame["version"], "body": frame["body"]}, ensure_ascii=False), encoding="utf-8")
    (out / "settings.json").write_text(json.dumps({"version": settings["version"], "body": settings["body"]}, ensure_ascii=False),
                                       encoding="utf-8")

    kept: dict[str, int] = {}
    skipped: dict[str, int] = {}
    matched: dict[str, int] = {}
    for book in [code.strip() for code in args.books.split(",") if code.strip()]:
        rows = json.loads(get(f"/api/paper/decisions?book={book}&limit={max(1, min(500, args.limit))}")).get("decisions", [])
        for row in rows:
            if not wanted(row.get("kind")):
                continue
            if row.get("frameworkVersion") != frame["version"] or row.get("settingsVersion") != settings["version"]:
                skipped["다른 프레임·설정 판"] = skipped.get("다른 프레임·설정 판", 0) + 1
                continue
            if row.get("error"):
                skipped["실패한 결정"] = skipped.get("실패한 결정", 0) + 1
                continue
            body = get(f"/api/paper/decisions/{row['id']}")
            decision = json.loads(body)["decision"]
            text, how = packet_text(body, decision.get("packet"), decision.get("packetHash"))
            if text is None:
                skipped[how] = skipped.get(how, 0) + 1
                continue
            matched[how] = matched.get(how, 0) + 1
            meta = {"id": decision["id"], "book": decision["book"], "kind": decision["kind"], "packetHash": decision["packetHash"],
                    "frameworkVersion": decision.get("frameworkVersion"), "settingsVersion": decision.get("settingsVersion"),
                    "asOfTradingDate": decision.get("asOfTradingDate"), "usage": decision.get("usage"),
                    "response": model_response(decision.get("responseRaw"))}
            (out / "cases" / f"{decision['id']}.json").write_text(json.dumps(meta, ensure_ascii=False), encoding="utf-8")
            (out / "cases" / f"{decision['id']}.packet.txt").write_bytes(text.encode("utf-8"))
            call = "결정" if decision["kind"] in KINDS else "장중 판단"
            kept[f"{book} {call}"] = kept.get(f"{book} {call}", 0) + 1

    print(f"✓ 프레임 v{frame['version']} · 설정 v{settings['version']} · GET {calls}번 → {out}")
    for label in sorted(kept):
        print(f"  {label}: {kept[label]}건")
    print(f"  패킷 대조: {matched or '없음'}")
    if skipped:
        print(f"  참고: 건너뜀 {skipped}")
    print("  다음: 지도 모드 팔을 arms.json과 후보 그래프 파일로 그 폴더에 두고, backend에서 FrameReplayRunner를 점검 모드로 돌립니다(DEVELOPMENT §2).")
    return 0


if __name__ == "__main__":
    sys.exit(main())
