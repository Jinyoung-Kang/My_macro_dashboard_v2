"""scripts/qa/frame-replay-fetch.py(ADR 0057 단계 3 — 재실행 대조의 입력 받기)의 순수 함수 시험. 합성 자료만 씁니다."""
from __future__ import annotations

import hashlib
import importlib.util
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_spec = importlib.util.spec_from_file_location("frame_replay_fetch", ROOT / "scripts/qa/frame-replay-fetch.py")
fetch = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(fetch)


def _sha(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()


def test_패킷_칸의_바이트를_그대로_떼어_낸다_따옴표_안의_중괄호는_세지_않는다():
    packet = '{"0_meta":{"글":"중괄호 } 와 \\"따옴표\\" { 가 든 글","값":1.50},"1_basis":{"빈":{}}}'
    body = ('{"available":true,"decision":{"id":7,"packet":' + packet + ',"packetHash":"h","response":{"packet":{"가짜":1}}}}').encode()

    assert fetch.raw_value(body, "packet") == packet.encode()
    assert fetch.raw_value(body, "없는 칸") is None
    assert fetch.raw_value(b'{"packet":null}', "packet") is None
    assert fetch.raw_value(b'{"packet":{"a":1', "packet") is None, "닫히지 않은 객체"


def test_패킷_글자는_해시와_맞을_때만_돌려준다_원문_바이트가_먼저다():
    # 1.50은 다시 적으면 1.5가 되어 글자가 달라진다 — 원문 바이트로만 맞는다.
    packet = '{"0_meta":{"값":1.50}}'
    body = ('{"decision":{"packet":' + packet + '}}').encode()
    parsed = json.loads(packet)

    assert fetch.packet_text(body, parsed, _sha(packet)) == (packet, "원문 바이트")
    # 응답이 그 칸을 다른 글자로 적었어도(공백) 다시 적은 글자가 해시와 맞으면 그것을 쓴다.
    spaced = b'{"decision":{"packet":{"0_meta": {"k":"v"}}}}'
    compact = '{"0_meta":{"k":"v"}}'
    assert fetch.packet_text(spaced, json.loads(compact), _sha(compact)) == (compact, "다시 적은 글자")
    assert fetch.packet_text(body, parsed, _sha("다른 글자")) == (None, "해시 불일치")
    assert fetch.packet_text(body, parsed, None) == (None, "해시 없음")


def test_다루는_결정_종류와_모델_응답_읽기():
    assert [fetch.wanted(kind) for kind in ("SCHEDULED", "MANUAL", "INTRADAY_1", "INTRADAY_3", "INITIAL", "CHECKPOINT", None)] == [
        True, True, True, True, False, False, False]
    assert fetch.model_response('{"action":"KEEP","orders":[]}') == {"action": "KEEP", "orders": []}
    assert fetch.model_response("JSON이 아님") is None
    assert fetch.model_response("[1]") is None
    assert fetch.model_response(None) is None


def test_저장소가_보는_자리에는_적지_않는다(tmp_path):
    assert fetch.tracked_by_git(ROOT / "docs/qa/frame-replay") is True
    assert fetch.tracked_by_git(ROOT / "backups/frame-replay") is False, "backups/는 git이 보지 않는 자리"
    assert fetch.tracked_by_git(tmp_path / "밖") is False

    assert fetch.main(["--out", str(ROOT / "docs/qa/frame-replay"), "--base", "http://127.0.0.1:1"]) == 2
    assert not (ROOT / "docs/qa/frame-replay").exists(), "멈출 때는 아무것도 만들지 않음"
