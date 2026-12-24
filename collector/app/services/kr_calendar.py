"""
app/services/kr_calendar.py
모의 매매 한국 책 Claude 계좌 패킷 ``1b_calendar``의 한국 거시 일정 상수(v2 2단계 명세 §4-11·K20).

외부 호출이 없습니다. 금통위 일정과 주요 발표일은 받을 API가 없어 공식 페이지에서 손으로 옮긴 상수입니다 — 미국 FOMC 상수
(services/us_calendar.FOMC_MEETINGS)와 같은 방식이고 연 1회 갱신합니다(금통위는 10월 말, 통계 공표일정은 12월 중순의 보도자료).
  - 상수 끝(``through``)이 수집 창 안에 들어오면 '갱신 필요'입니다(그 뒤 일정이 저장본에서 조용히 빠지지 않게).
  - 날짜를 아직 옮기지 않은 발표는 '일정 미확인'이고 날짜를 지어내지 않습니다(명세 §7 G8 — 출발 전에 옮김, 못 옮기면 그 줄은 미확인).
  - 한국 실적 일정·컨센서스는 출처가 없습니다(명세 K20 — TradingView 403, Nasdaq 한국 0행). 저장본에 null + 사유로 둡니다.
"""
from __future__ import annotations

from dataclasses import dataclass
from datetime import date

# ==============================================================================
# 금통위(통화정책방향 결정회의) — 한국은행 공개 연간 일정 (상수)
# ==============================================================================
# 2027년을 옮긴 곳 — 한국은행 보도자료 '2027년 금융통화위원회 정기회의 개최 및 의사록 공개 예정일정'(2026-10-29, 첨부 PDF). 영문 보도자료의 여덟 날짜와
# 한글 자료의 의사록 공개 표를 함께 대조했습니다(한글 자료의 3·6·9·12월 넷은 금융안정회의라 넣지 않음). '통화정책방향 결정회의 일정 및 자료' 페이지
# (crncyPolicyDrcMtg — 2026년을 옮긴 곳)의 2027 표는 2026-12-24에도 비어 있어, 그 표만 보면 공표된 일정을 놓칩니다.
BOK_MPB_SOURCE = "https://www.bok.or.kr/portal/bbs/B0000502/view.do?menuNo=201265&nttId=11066075"
# 이 상수를 위 보도자료와 대조한 날.
BOK_MPB_CHECKED_AT = "2026-12-24"
# 결정 당일 날짜, 해마다 8회. 2026-04-10·2027-04-09·2027-10-15만 금요일이고 나머지는 목요일입니다(달력 계산과 일치). 임시 회의는 들어오지 않습니다.
BOK_MPB_MEETINGS: tuple[str, ...] = (
    "2026-01-15",
    "2026-02-26",
    "2026-04-10",
    "2026-05-28",
    "2026-07-16",
    "2026-08-27",
    "2026-10-22",
    "2026-11-26",
    "2027-01-14",
    "2027-02-25",
    "2027-04-09",
    "2027-05-27",
    "2027-07-15",
    "2027-08-26",
    "2027-10-15",
    "2027-11-25",
)
BOK_MPB_THROUGH = BOK_MPB_MEETINGS[-1]
# 상수 끝 뒤를 적는 말 — 다음 해 일정은 10월 말에 보도자료로 나옵니다(2026년 일정 2025-10-30, 2027년 일정 2026-10-29).
BOK_MPB_NOTE = "2028 일정을 아직 옮기지 않음 — 한국은행 보도자료의 2027년 일정까지(2026-12-24 확인)"
BOK_MPB_NAME = "금통위 통화정책방향 결정"

# 상태 — 미국 calendar.us_events의 fomc.status와 같은 말.
STATUS_OK = "ok"
STATUS_RENEW = "갱신 필요"
STATUS_UNCONFIRMED = "일정 미확인"


def mpb_events(start: date, end: date) -> list[dict]:
    """결정일이 ``start``~``end``(양끝 포함)인 금통위."""
    return [{"name": BOK_MPB_NAME, "date": day, "kind": "MPB", "source": BOK_MPB_SOURCE}
            for day in BOK_MPB_MEETINGS if start <= date.fromisoformat(day) <= end]


def mpb_status(end: date) -> str:
    """수집 창 끝이 상수 끝을 넘으면 '갱신 필요'."""
    return STATUS_OK if end <= date.fromisoformat(BOK_MPB_THROUGH) else STATUS_RENEW


# ==============================================================================
# 주요 발표 — 연 1회 손으로 옮기는 상수 (명세 §4-11·G8)
# ==============================================================================
@dataclass(frozen=True)
class KrRelease:
    key: str                     # 저장본 macro.releases의 키
    name: str                    # 패킷에 나가는 이름
    agency: str                  # 발표 기관
    source: str                  # 날짜를 옮길(옮긴) 공표일정 — 주소를 확인한 곳만 URL, 아니면 페이지 이름
    dates: tuple[str, ...] = ()  # 옮긴 발표일(YYYY-MM-DD). 비면 '일정 미확인'
    checked_at: str | None = None
    through: str | None = None   # 옮긴 범위의 끝(그 뒤는 '갱신 필요')


# 한국은행 2027년 통계 공표일정 — 보도자료 'Statistics Release Schedule for 2027'(2026-12-11, 첨부 PDF). 통계공표일정 페이지(listCldr·listKnd)의
# 2027 표는 2026-12-24에 비어 있었습니다.
BOK_STATS_SCHEDULE = "https://www.bok.or.kr/eng/bbs/E0000634/view.do?menuNo=400423&nttId=11067673"
# 국가데이터처 '물가, 고용, 산업활동동향 보도계획' — 같은 주소의 schedule_2026.pdf·schedule_2027.pdf에서 옮겼습니다.
MODS_SCHEDULE = "https://mods.go.kr/newsPln.es?mid=a10305000000"
RELEASES_CHECKED_AT = "2026-12-24"
RELEASES_THROUGH = "2027-12-31"      # 네 일정표가 모두 2027년 한 해치

# 날짜는 2026-12-24부터입니다 — 그날 뒤에 남은 2026년 공표(소비자물가 12-31)와 2027년 전부. 고용(12-16)·국제수지(12-08)의 2026년 마지막 공표는 이미
# 지났고, GDP 속보의 다음 공표는 2027-01-21입니다. 수출입동향은 산업통상부의 연간 일정표를 찾지 못해 옮기지 않았습니다('매월 1일'은 관행이라 쓰지 않음).
KR_RELEASES: tuple[KrRelease, ...] = (
    KrRelease("CPI", "소비자물가동향", "국가데이터처", MODS_SCHEDULE,
              ("2026-12-31", "2027-02-02", "2027-03-05", "2027-04-02", "2027-05-04", "2027-06-02", "2027-07-02", "2027-08-03",
               "2027-09-02", "2027-10-05", "2027-11-02", "2027-12-02", "2027-12-31"), RELEASES_CHECKED_AT, RELEASES_THROUGH),
    KrRelease("EMPLOYMENT", "고용동향", "국가데이터처", MODS_SCHEDULE,
              ("2027-01-13", "2027-02-17", "2027-03-17", "2027-04-14", "2027-05-12", "2027-06-09", "2027-07-14", "2027-08-11",
               "2027-09-22", "2027-10-13", "2027-11-10", "2027-12-15"), RELEASES_CHECKED_AT, RELEASES_THROUGH),
    KrRelease("GDP", "실질 국내총생산(속보)", "한국은행", BOK_STATS_SCHEDULE,
              ("2027-01-21", "2027-04-22", "2027-07-22", "2027-10-26"), RELEASES_CHECKED_AT, RELEASES_THROUGH),
    KrRelease("CURRENT_ACCOUNT", "국제수지(잠정) — 경상수지", "한국은행", BOK_STATS_SCHEDULE,
              ("2027-01-08", "2027-02-04", "2027-03-05", "2027-04-07", "2027-05-11", "2027-06-04", "2027-07-08", "2027-08-05",
               "2027-09-03", "2027-10-08", "2027-11-04", "2027-12-07"), RELEASES_CHECKED_AT, RELEASES_THROUGH),
    KrRelease("TRADE", "수출입동향", "산업통상부", "산업통상부 수출입동향 발표 일정(주소 미확인)"),
)

UNCONFIRMED_NOTE = "공식 공표일정에서 날짜를 옮기기 전 — 지어내지 않음(명세 §7 G8)"


def release_events(release: KrRelease, start: date, end: date) -> list[dict]:
    """옮긴 발표일 중 ``start``~``end``(양끝 포함)."""
    return [{"name": release.name, "key": release.key, "date": day, "kind": "RELEASE", "agency": release.agency,
             "source": release.source}
            for day in release.dates if start <= date.fromisoformat(day) <= end]


def release_status(release: KrRelease, end: date) -> str:
    """날짜가 없으면 '일정 미확인', 옮긴 범위 끝을 수집 창 끝이 넘으면 '갱신 필요'."""
    if not release.dates:
        return STATUS_UNCONFIRMED
    through = release.through or max(release.dates)
    return STATUS_OK if end <= date.fromisoformat(through) else STATUS_RENEW


# 한국 실적 일정·컨센서스 — 출처 없음(명세 K20). 빈 목록은 '0건'으로 읽히므로 null + 사유로 둡니다.
EARNINGS_NOTE = "한국 실적 발표 일정 출처 없음"
CONSENSUS_NOTE = "한국 컨센서스 출처 없음"
