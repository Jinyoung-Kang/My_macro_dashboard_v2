"""
tests/test_search_watch.py
정보 검색의 관심 대상 정기 수집(ADR 0041 결정 9, 계약 §6-2·§6-3 — tasks/search_watch, store의 V37 함수, search_store.watch_items).

고정하는 규칙
  1. 표(V37): 관심 대상은 사용자·대표 키마다 하나, 사용자를 지우면 함께 지워짐. 제외 매체는 (종류, 값 소문자)마다 하나. 예산 표의 용도는 watch·search.
  2. 서버에서만: POLITE_FETCH_ENABLED가 꺼지면 외부 호출 0건(표도 읽지 않음).
  3. 깰 때 때가 된 대상 6곳까지(처음 등록된 대상 먼저), 대상마다 다음 시각 3~8시간, 여러 사용자가 같은 대상을 등록해도 한 번.
     일정 줄 이름은 대표 키의 해시(회원이 쓴 주제 글이 운영자 메커니즘 화면에 드러나지 않게).
  4. 저장본 대조(외부 0건) + 구글(한·영)·Bing(한·영, 0건이면 다음 구문으로 한 번 더) — 호스트 하루 예산(news.google.com 600·www.bing.com 600,
     용도 watch)을 넘으면 보내지 않음(Bing의 두 번째 구문도 한 건).
     예산만 모자란 깨기는 끊김이 아님(보낸 요청이 다 성공했거나, 하나도 못 보냈어도 직전 판정이 정상이면 '정상'). 요청 사이 2~5초.
     검색어에 티커·짧은 별칭 없음, 등록 때의 이름 둘(한·영)은 짧아도 씀(즉석 검색과 같은 검색어). 사용자가 고친 별칭(계약 §9-4)의 짧은 글은
     이름 자리에 와도 이름으로 보지 않음(주제 키는 이름 하나, 그 밖은 대상 풀기의 모양일 때만 둘째 이름).
  5. 넣기 전 규칙: 2년·중국어 제목·'.cn'·처음 값·사용자가 더한 제외 매체, 같은 글은 한 번(이미 있는 글은 처음 받은 시각 그대로), 경유 주소 줄은 같은
     제목(전체)의 글이 이미 있으면 넣지 않음. 경유 주소 줄의 글 id는 경유 주소의 기사 경로 — 제목 앞 24자가 같은 다른 기사도 남음.
  6. 정리: 등록이 풀린 대상의 글은 7일 유예 뒤, 2년 지난 글(둘 다 KST 하루 한 번), 제외 매체의 글(제외 목록이 바뀌었을 때).
  7. 정보 검색이 읽는 모은 글: 운영자 전용 출처(속보·수집 글)에서 온 줄은 운영자에게만. 뉴스 탭에는 수집 글에서 온 줄을 넣지 않고(글 탭의 것),
     모은 글의 건수는 '관심 대상 수집' 상태 줄에 셈(상태 줄 건수의 합 = 줄 수).
  8. 단계 4(계약 §7-6): CIK가 있으면 SEC 회사별 목록(data.sec.gov 600), 사람·13F 기관이면 EDGAR 이름 전문 검색 첫 구문 한 번(efts.sec.gov 300),
     DART 고유번호가 있으면 첫 쪽(opendart.fss.or.kr 600) — 넣는 줄은 kind 'filing', id는 접수번호·DART 주소. 탭마다 맞는 종류만 읽고(뉴스 탭은
     뉴스·헤드라인·속보, 공시 탭은 공시), 날짜만 아는 공시 줄은 timeBasis 'date'로 되살림.
  9. 단계 5(계약 §8-7): 미국 상장 회사면 Finviz 종목 화면 한 쪽(즉석 검색과 같은 잠금·같은 30분 캐시 — 캐시가 있으면 요청 없음), 예산
     finviz.com 100(용도 watch). 거부는 그 대상의 Finviz만 건너뛰고(판정은 다른 출처로), 받지 못함·형식 바뀜은 '받지 못함'. 거부가 쌓여 finviz.com을
     포기하면 풀릴 때까지 깨기마다 '차단됨'(QA-1162) — 다른 출처는 계속.

외부 네트워크를 쓰지 않습니다 — 구글·Bing 함수와 Finviz의 계층(ladder.fetch)을 합성 결과로 바꿔 끼웁니다. PostgreSQL이 필요합니다.
"""
from __future__ import annotations

from datetime import datetime, timedelta, timezone

import psycopg
import pytest
import requests

from app import catalog, tasks
from app.fetch import ladder, pacing, policy, state
from app.fetch.reply import Reply
from app.services import search, search_entities, search_filings, search_finviz
from app.services import search_rules as rules
from app.services import search_sources as sources
from app.services import search_store
from app.tasks import flex, polite
from app.tasks import search_watch as task
from app.tasks.base import EmptyResult

NOW = datetime.now(timezone.utc).replace(microsecond=0)
_real_bing, _real_google, _real_fetch = sources.bing, sources.google, ladder.fetch
# 보이는 이름은 한국어(짧아도 이름이면 검색어에 씀), 별칭에 영문 이름·티커·짧은 별칭(검색어에 넣지 않음).
ENTITY = {"key": "us:SCHP", "kind": "company", "name": "합성칩",
          "aliases": ["SynthChip", "SynthChip Corporation", "합성칩", "SCHP", "SC"], "ids": {"ticker": "SCHP", "market": "us"}}


def _iso(delta: timedelta) -> str:
    return rules.utc_iso(NOW - delta)


def _news(title, url, *, source, publisher="Example Wire", domain=None, ago=timedelta(days=1), lang="en"):
    return sources.feed_item(title=title, url=url, publisher=publisher, domain=domain or rules.domain_of(url),
                             published=_iso(ago) if ago is not None else None, source=source, lang=lang)


_MONTHS = ("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")


def _finviz_page(*rows) -> str:
    """합성 Finviz 뉴스 표 — rows = (몇 시간 전, 제목, 주소, 매체). 시각은 미국 동부의 날짜·시각 칸."""
    cells = []
    for ago, title, href, publisher in rows:
        moment = (NOW - ago).astimezone(search_finviz.NEW_YORK)
        stamp = (f"{_MONTHS[moment.month - 1]}-{moment.day:02d}-{moment.year % 100:02d} {moment.hour % 12 or 12:02d}:"
                 f"{moment.minute:02d}{'PM' if moment.hour >= 12 else 'AM'}")
        cells.append(f'<tr><td>{stamp}</td><td><a class="tab-link-news" href="{href}">{title}</a>'
                     f'<div class="news-link-right"><span>({publisher})</span></div></td></tr>')
    return f'<html><body><table id="news-table">{"".join(cells)}</table></body></html>'


class External:
    """구글·Bing 자리 — 부른 (출처, 판, 검색어)를 적고 판마다 정한 결과를 줍니다."""

    def __init__(self, monkeypatch):
        self.calls: list[tuple] = []
        self.google_results = {
            "ko": sources.Fetched(items=[_news("합성칩, 새 공장 착공", "https://news.google.com/rss/articles/K1", source="google_ko",
                                               lang="ko", ago=timedelta(hours=5))]),
            "en": sources.Fetched(items=[
                _news("SynthChip opens new fab", "https://news.google.com/rss/articles/E1", source="google_en"),
                _news("合成芯片发布新一代加速器", "https://news.google.com/rss/articles/E2", source="google_en"),
                _news("SynthChip story from a .cn site", "https://news.google.com/rss/articles/E3", source="google_en",
                      domain="finance.example.cn"),
                _news("SynthChip ten years ago", "https://news.google.com/rss/articles/E4", source="google_en",
                      ago=timedelta(days=900)),
            ]),
        }
        self.bing_results = {
            "ko": sources.Fetched(items=[]),
            "en": sources.Fetched(items=[
                _news("SynthChip opens new fab", "https://www.example.org/fab", source="bing"),
                _news("SynthChip outlook from excluded outlet", "https://www.excluded-wire.com/a", source="bing",
                      publisher="Excluded Wire"),
            ]),
        }
        monkeypatch.setattr(sources, "google", self.google)
        monkeypatch.setattr(sources, "bing", self.bing)
        # Finviz(단계 5) — 계층 자리. 기본은 줄 없는 뉴스 표(형식은 그대로).
        self.finviz_urls: list[str] = []
        self.finviz_page: object = _finviz_page()
        monkeypatch.setattr(ladder, "fetch", self.finviz)

    def finviz(self, url, *, expect=policy.EXPECT_HTML, **kwargs):
        self.finviz_urls.append(url)
        if isinstance(self.finviz_page, BaseException):
            raise self.finviz_page
        return ladder.Fetched(url=url, status=200, content_type="text/html; charset=utf-8",
                              body=str(self.finviz_page).encode("utf-8"), tier=policy.TIER_IMPERSONATE, final_url=url)

    def google(self, terms, lang, *, after=None, session=None):
        self.calls.append(("google", lang, tuple(terms), after))
        return self.google_results[lang]

    def bing(self, terms_by_lang, *, session=None, before_retry=None, ticker=None):
        (lang, terms), = terms_by_lang.items()
        self.calls.append(("bing", lang, tuple(terms), None))
        return self.bing_results[lang]


@pytest.fixture()
def world(store, monkeypatch):
    """서버(POLITE 켜짐)·지금 시각·외부 자리·요청 사이 쉼 기록. 태스크 일정은 지금 실행할 때로."""
    sleeps: list[float] = []
    monkeypatch.setattr(task, "_now", lambda: NOW)
    monkeypatch.setattr(task, "_sleep", lambda seconds: sleeps.append(seconds))
    monkeypatch.setattr(flex, "_utcnow", lambda: NOW)

    def no_network(*args, **kwargs):
        raise AssertionError("테스트가 실제 네트워크로 나가려 했습니다")

    monkeypatch.setattr(requests.Session, "send", no_network)
    search_store.reset_excludes()
    task.reset_maintenance()
    search_finviz.reset()
    external = External(monkeypatch)
    external.sleeps = sleeps
    _due_now(store)
    yield external
    search_store.reset_excludes()
    task.reset_maintenance()
    search_finviz.wait_idle(5)
    search_finviz.reset()


def _due_now(store) -> None:
    store.set_fetch_due_at(task.TASK_NAME, datetime.now(timezone.utc) - timedelta(minutes=1))


def _user(store, email: str) -> int:
    with store.connection() as conn:
        return conn.execute("INSERT INTO users (email, password_hash, role) VALUES (%s, 'x', 'MEMBER') RETURNING id",
                            (email,)).fetchone()["id"]


def _watch(store, user_id: int, target: dict, *, created: datetime | None = None) -> None:
    from psycopg.types.json import Jsonb

    with store.connection() as conn:
        conn.execute("INSERT INTO search_watches (user_id, entity_key, kind, name, name_ko, name_en, aliases, ids, created_at) "
                     "VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s)",
                     (user_id, target["key"], target["kind"], target["name"], target.get("nameKo"), target.get("nameEn"),
                      Jsonb(target["aliases"]), Jsonb(target["ids"]), created or NOW))


def _exclude(store, kind: str, value: str) -> None:
    with store.connection() as conn:
        conn.execute("INSERT INTO search_media_excludes (kind, value) VALUES (%s, %s)", (kind, value))


def _items(store, key: str | None = None) -> dict:
    with store.connection() as conn:
        rows = conn.execute("SELECT * FROM search_watch_items" + (" WHERE entity_key = %s" if key else ""),
                            (key,) if key else ()).fetchall()
    return {row["title"]: row for row in rows}


def _bundle(store, entity: str, title: str, *, published: str | None, fetched: str) -> None:
    url = f"https://www.example.edu/{entity}"
    store.insert_new_observations(catalog.OBS_SEARCH_FEED_HEADLINE, [
        (fetched[:10], entity, {"title": title, "summary": None, "url": url, "publisher": "Synthetic Press",
                                "publisherDomain": "example.edu", "feed": "fed_press_all", "publishedAt": published,
                                "fetchedAt": fetched, "timeBasis": "published" if published else "fetched", "lang": "en"}),
    ])


# ==============================================================================
# 1. 표(V37)
# ==============================================================================
def test_V37_표의_유일성과_사용자_삭제(store):
    user = _user(store, "a@example.org")
    _watch(store, user, ENTITY)
    with pytest.raises(psycopg.errors.UniqueViolation):
        _watch(store, user, ENTITY)
    _exclude(store, "domain", "example-wire.com")
    with pytest.raises(psycopg.errors.UniqueViolation):
        _exclude(store, "domain", "Example-Wire.COM")
    with pytest.raises(psycopg.errors.CheckViolation):
        _exclude(store, "outlet", "x")
    with store.connection() as conn:
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day) VALUES ('h', 'other', CURRENT_DATE)")
    with store.connection() as conn:
        row = conn.execute("SELECT last_seen_at, created_at FROM search_watches").fetchone()
        assert row["last_seen_at"] is not None
        conn.execute("DELETE FROM users WHERE id = %s", (user,))
        assert conn.execute("SELECT count(*) AS n FROM search_watches").fetchone()["n"] == 0
        indexes = {row["indexname"] for row in conn.execute(
            "SELECT indexname FROM pg_indexes WHERE tablename = 'search_watch_items' AND schemaname = current_schema()").fetchall()}
        assert "search_watch_items_time" in indexes, "2년 정리(작성 시각 범위)가 쓰는 색인"


def test_대상은_대표_키마다_하나이고_별칭은_합친다(store):
    first, second = _user(store, "a@example.org"), _user(store, "b@example.org")
    _watch(store, first, ENTITY, created=NOW - timedelta(days=2))
    _watch(store, second, dict(ENTITY, name="SynthChip Inc", aliases=["SynthChip Inc", "synthchip"]), created=NOW)
    _watch(store, second, {"key": "topic:합성 반도체", "kind": "topic", "name": "합성 반도체", "aliases": ["합성 반도체"], "ids": {}})
    targets = store.search_watch_targets()
    assert [target["key"] for target in targets] == ["topic:합성 반도체", "us:SCHP"]
    merged = targets[1]
    assert merged["name"] == "SynthChip Inc" and merged["watchers"] == 2, "이름은 가장 최근 등록의 것"
    assert merged["aliases"] == ["SynthChip Inc", "synthchip", "SynthChip Corporation", "합성칩", "SCHP", "SC"]


def test_검색_예산은_용도마다_KST_날짜로_세고_정기_예산과_따로(store):
    day = NOW.date()
    assert [store.take_search_budget("news.google.com", "watch", day, 2) for _ in range(3)] == [True, True, False]
    assert store.take_search_budget("news.google.com", "search", day, 2) is True, "용도가 다르면 따로"
    assert store.take_search_budget("news.google.com", "watch", day + timedelta(days=1), 2) is True, "날짜가 바뀌면 1부터"
    assert store.take_search_budget("news.google.com", "watch", day, 0) is False
    assert store.fetch_host("news.google.com") is None, "정기 polite 예산(fetch_hosts)에 쓰지 않음"


# ==============================================================================
# 2. 서버에서만
# ==============================================================================
def test_차단_통과_수집이_꺼지면_외부_호출도_표_읽기도_없다(store, monkeypatch):
    monkeypatch.delenv(polite.ENV_ENABLED, raising=False)
    calls = []
    monkeypatch.setattr(sources, "google", lambda *a, **k: calls.append("google"))
    monkeypatch.setattr(sources, "bing", lambda *a, **k: calls.append("bing"))
    monkeypatch.setattr(requests.Session, "send", lambda *a, **k: calls.append("send"))
    monkeypatch.setattr(ladder, "fetch", lambda *a, **k: calls.append("finviz"))
    monkeypatch.setattr(store, "search_watch_targets", lambda: calls.append("targets") or [])
    monkeypatch.setattr(store, "search_media_excludes", lambda: calls.append("excludes") or [])
    with pytest.raises(EmptyResult, match="운영 서버에서만"):
        tasks.TASKS_BY_NAME["search_watch"].run()
    assert calls == []
    assert store.fetch_due_at(task.TASK_NAME) is None and store.source_state(task.TASK_NAME) is None


def test_태스크는_polite로_등록되고_간격은_20_40분():
    registered = tasks.TASKS_BY_NAME["search_watch"]
    assert registered.speed == polite.SPEED and registered.run is task.task_search_watch and registered.due is None
    assert (task.CADENCE.low_minutes, task.CADENCE.high_minutes) == (20.0, 40.0)
    assert (task.ENTITIES_PER_WAKE, task.ENTITY_MINUTES, task.UNWATCHED_GRACE_DAYS) == (6, (180.0, 480.0), 7)
    assert task.DAILY_BUDGETS == {"news.google.com": 600, "www.bing.com": 600, "data.sec.gov": 600, "efts.sec.gov": 300,
                                  "opendart.fss.or.kr": 600, "finviz.com": 100} and task.PURPOSE == "watch"


# ==============================================================================
# 3·4·5. 한 번 깨기
# ==============================================================================
def test_대상의_글을_저장본과_구글·Bing에서_모아_규칙을_거쳐_넣는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    _exclude(store, "name", "excluded wire")
    _bundle(store, "f1", "Central bank cites SynthChip supply", published=_iso(timedelta(days=2)), fetched=_iso(timedelta(days=2)))
    _bundle(store, "f2", "SynthChip Corporation expands", published=None, fetched=_iso(timedelta(days=3)))
    _bundle(store, "f3", "Unrelated macro wrap", published=_iso(timedelta(days=1)), fetched=_iso(timedelta(days=1)))

    detail = task.task_search_watch()

    assert detail.startswith("관심 대상 1/1곳 처리 · 새 글 4건 · 바깥 요청 5건")
    assert sorted((call[0], call[1]) for call in world.calls) == [("bing", "en"), ("bing", "ko"), ("google", "en"), ("google", "ko")]
    assert world.finviz_urls == ["https://finviz.com/stock?t=SCHP"], "미국 종목은 Finviz 한 쪽"
    for _, lang, terms, _after in world.calls:
        assert "SCHP" not in terms and "SC" not in terms, "티커·짧은 별칭은 자유 검색어에 넣지 않음"
        assert all(rules.has_hangul(term) == (lang == "ko") for term in terms)
    assert world.sleeps and all(2.0 <= value <= 5.0 for value in world.sleeps) and len(world.sleeps) == 4
    items = _items(store, "us:SCHP")
    assert set(items) == {"Central bank cites SynthChip supply", "SynthChip Corporation expands", "합성칩, 새 공장 착공",
                          "SynthChip opens new fab"}
    assert items["SynthChip opens new fab"]["source"] == "bing", "같은 글은 Bing(원문 주소)이 구글(경유 주소)보다 먼저 — 하나만"
    assert items["SynthChip opens new fab"]["item_id"] == rules.item_key("https://www.example.org/fab", "x")
    undated = items["SynthChip Corporation expands"]
    assert undated["published_at"] is None and undated["source"] == "feeds"
    assert abs(undated["first_seen_at"] - (NOW - timedelta(days=3))) < timedelta(seconds=2), "시각 없는 저장본 글은 그 글을 처음 받은 시각"
    dated = items["Central bank cites SynthChip supply"]
    assert dated["published_at"] is not None and abs(dated["first_seen_at"] - NOW) < timedelta(seconds=2)
    assert items["합성칩, 새 공장 착공"]["source"] == "google_ko" and items["합성칩, 새 공장 착공"]["lang"] == "ko"
    titles = set(_items(store))
    assert not {"合成芯片发布新一代加速器", "SynthChip story from a .cn site", "SynthChip ten years ago",
                "SynthChip outlook from excluded outlet", "Unrelated macro wrap"} & titles
    schedule = flex.due_map(task.TASK_NAME)
    assert timedelta(minutes=180) <= schedule[task.schedule_item("us:SCHP")] - NOW <= timedelta(minutes=480)
    assert store.source_state(task.TASK_NAME)["status"] == "ok"
    with store.connection() as conn:
        used = {row["host"]: row["budget_used"] for row in conn.execute("SELECT host, budget_used FROM fetch_budgets").fetchall()}
    assert used == {"news.google.com": 2, "www.bing.com": 2, "finviz.com": 1}

    # 다시 깨도 때가 아닌 대상은 묻지 않고, 이미 있는 글은 그대로입니다.
    world.calls.clear()
    _due_now(store)
    detail = task.task_search_watch()
    assert world.calls == [] and detail.startswith("때가 된 관심 대상 없음(등록 1곳")


def test_이미_있는_글은_처음_받은_시각_그대로이고_경유_주소_줄은_같은_제목이면_넣지_않는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    task.task_search_watch()
    first = {title: row["first_seen_at"] for title, row in _items(store).items()}

    world.google_results["en"] = sources.Fetched(items=[
        _news("SynthChip opens new fab", "https://news.google.com/rss/articles/E9", source="google_en")])
    flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW - timedelta(seconds=1))
    _due_now(store)
    task.task_search_watch()
    again = _items(store)
    assert {title: row["first_seen_at"] for title, row in again.items()} == first
    assert [row["source"] for row in again.values() if row["title"] == "SynthChip opens new fab"] == ["bing"]


def test_QA1012_넣은_시각은_표에_넣는_순간이고_처음_받은_시각은_그대로(store, world, monkeypatch):
    """
    새 글 수·알림(백엔드)의 기준은 표에 넣은 시각(V45 added_at — DB 기본값)입니다. 깨기 시작 시각(30분 전)이나 저장본이 원래 받은 시각(3일 전)이
    아니라 넣는 순간이어야, 그 사이에 사용자가 대상을 봤거나 알림이 나갔어도 뒤이어 들어온 줄이 새 글에서 빠지지 않습니다. 처음 받은 시각(화면의 '받은
    시각')과 작성 시각은 계약 §6-3 그대로입니다.
    """
    woke = NOW - timedelta(minutes=30)
    monkeypatch.setattr(task, "_now", lambda: woke)
    _watch(store, _user(store, "a@example.org"), ENTITY)
    _bundle(store, "f2", "SynthChip Corporation expands", published=None, fetched=_iso(timedelta(days=3)))
    before = datetime.now(timezone.utc)

    task.task_search_watch()

    after = datetime.now(timezone.utc)
    items = _items(store, "us:SCHP")
    undated, dated = items["SynthChip Corporation expands"], items["SynthChip opens new fab"]
    assert undated["published_at"] is None and abs(undated["first_seen_at"] - (NOW - timedelta(days=3))) < timedelta(seconds=2)
    assert dated["first_seen_at"] == woke, "처음 받은 시각은 깨기 시작 시각 그대로"
    skew = timedelta(seconds=5)                           # 시험 과정과 DB의 시계 차이
    for row in items.values():
        assert before - skew <= row["added_at"] <= after + skew, "넣은 시각은 넣는 순간(깨기 시작 시각·원래 받은 시각이 아님)"
        assert row["added_at"] - woke > timedelta(minutes=29)


def test_QA1013_구글_경유_줄이_먼저_들어온_기사의_원문_줄은_다시_새_글이_되지_않는다(store, world):
    """
    회차 N에 구글(경유 주소)만 준 기사를 회차 N+1에 Bing이 원문 주소로 주면 id가 달라 행이 하나 더 들어갑니다(화면은 합칠 때 경유 줄을 밂). 그 원문
    행의 넣은 시각·처음 받은 시각은 먼저 들어온 경유 행의 값을 이어받아야 새 글 수·알림에 같은 기사가 한 번 더 들지 않습니다.
    """
    _watch(store, _user(store, "a@example.org"), ENTITY)
    title = "SynthChip opens new fab"
    world.bing_results["en"] = sources.Fetched(items=[])           # 회차 N: 구글(경유 주소)만
    task.task_search_watch()
    relay = _items(store, "us:SCHP")[title]
    assert relay["source"] == "google_en" and rules.is_relay(relay["url"])
    earlier = NOW - timedelta(hours=6)                             # 준비 — 경유 줄이 들어온 지 6시간(둘째 회차의 '지금'과 가르려고)
    with store.connection() as conn:
        conn.execute("UPDATE search_watch_items SET added_at = %s, first_seen_at = %s WHERE entity_key = 'us:SCHP' AND item_id = %s",
                     (earlier, earlier, relay["item_id"]))

    world.bing_results["en"] = sources.Fetched(items=[_news(title, "https://www.example.org/fab", source="bing"),
                                                      _news("SynthChip unrelated update", "https://www.example.org/other", source="bing")])
    flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW - timedelta(seconds=1))
    _due_now(store)
    task.task_search_watch()

    with store.connection() as conn:
        rows = {row["source"]: row for row in conn.execute(
            "SELECT source, added_at, first_seen_at FROM search_watch_items WHERE entity_key = 'us:SCHP' AND title = %s", (title,)).fetchall()}
    assert set(rows) == {"google_en", "bing"}, "행은 둘 다 남음(지우지 않음)"
    assert rows["bing"]["added_at"] == rows["google_en"]["added_at"] == earlier, "원문 행은 먼저 들어온 경유 행의 넣은 시각을 이어받음"
    assert rows["bing"]["first_seen_at"] == earlier
    other = _items(store, "us:SCHP")["SynthChip unrelated update"]
    assert other["added_at"] > NOW - timedelta(minutes=5) and other["first_seen_at"] == NOW, "경유 행이 없던 글은 지금 그대로"


def test_구글_경유_글은_제목_앞_24자가_같아도_다른_기사면_둘_다_남는다(store, world):
    """경유 주소 줄의 저장 id는 경유 주소의 기사 경로 — 같은 실행 안에서도, 다음 실행에서도 앞 24자가 같은 다른 기사를 막지 않습니다."""
    _watch(store, _user(store, "a@example.org"), ENTITY)
    rise, fall = "SynthChip Corporation shares rise on AI demand", "SynthChip Corporation shares fall after earnings miss"
    assert rules.title_key(rise) == rules.title_key(fall), "시험의 전제: 앞 24자가 같음"
    world.google_results["en"] = sources.Fetched(items=[
        _news(rise, "https://news.google.com/rss/articles/R1?oc=5", source="google_en"),
        _news(fall, "https://news.google.com/rss/articles/R2?oc=5", source="google_en")])
    world.bing_results["en"] = sources.Fetched(items=[])
    task.task_search_watch()
    stored = _items(store, "us:SCHP")
    assert {rise, fall} <= set(stored), "같은 실행 안에서 둘 다"
    assert stored[rise]["item_id"] != stored[fall]["item_id"]

    later = "SynthChip Corporation shares slip as rivals gain"
    assert rules.title_key(later) == rules.title_key(rise)
    world.google_results["en"] = sources.Fetched(items=[
        _news(rise, "https://news.google.com/rss/articles/R1?oc=7", source="google_en"),
        _news(later, "https://news.google.com/rss/articles/R3", source="google_en")])
    flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW - timedelta(seconds=1))
    _due_now(store)
    task.task_search_watch()
    again = _items(store, "us:SCHP")
    assert later in again, "다음 실행에서 앞 24자가 같은 새 기사도 들어감"
    assert sum(1 for row in again.values() if row["title"] == rise) == 1, "같은 기사(경로가 같음)는 인자가 달라도 한 번"


def test_일정_줄_이름에_대상_키가_드러나지_않는다(store, world):
    topic = {"key": "topic:합성 비밀 주제", "kind": "topic", "name": "합성 비밀 주제", "aliases": ["합성 비밀 주제"], "ids": {}}
    _watch(store, _user(store, "a@example.org"), topic)
    task.task_search_watch()
    names = list(store.fetch_due_rows(task.SCHEDULE_PREFIX))
    assert names == [task.SCHEDULE_PREFIX + task.schedule_item(topic["key"])]
    assert all("합성" not in name and "topic" not in name for name in names)
    assert len(task.schedule_item(topic["key"])) == 16 and task.schedule_item("us:SCHP") != task.schedule_item("us:SCHQ")


def test_등록_때_저장한_이름_둘이_있으면_별칭에서_짐작하지_않는다(store, world):
    """V38의 name_ko·name_en(등록 때 대상 풀기의 이름) — 사용자가 별칭 앞자리에 짧은 별칭('EV')을 두거나 이름 칩을 지워도 정기 수집의 이름은 그대로(통합 지적)."""
    target = {"key": "us:SCHP", "kind": "company", "name": "합성칩", "nameKo": "합성칩", "nameEn": "SynthChip",
              "aliases": ["합성칩", "EV", "SynthChip Corporation"], "ids": {"ticker": "SCHP", "market": "us"}}
    _watch(store, _user(store, "a@example.org"), target)
    read = next(row for row in store.search_watch_targets() if row["key"] == "us:SCHP")
    assert (read["nameKo"], read["nameEn"]) == ("합성칩", "SynthChip")
    entity = task.watch_entity(read)
    assert (entity["nameKo"], entity["nameEn"]) == ("합성칩", "SynthChip")
    assert "EV" not in rules.edition_terms(entity, "en") and "EV" not in rules.match_terms(entity), "짧은 사용자 별칭은 이름이 되지 않음"
    assert "SynthChip" in rules.edition_terms(entity, "en"), "지운 이름 칩도 등록 때의 이름으로 남음"


def test_등록_때의_이름_둘을_되살려_즉석_검색과_같은_검색어를_쓴다(store, world):
    """대상 풀기는 별칭 맨 앞에 이름(한·영)을 두고 그 뒤 별칭은 네 글자 이상만 — 정기 수집도 짧은 영문 이름 'Kia'로 묻습니다(계약 규칙 5)."""
    usable = ["Kia Motors Corporation", "Kia Corporation", "Kia Motors", "KIA Corp.", "기아자동차", "기아 주식회사"]
    instant = {"key": "kr:000270", "kind": "company", "name": "기아", "nameKo": "기아", "nameEn": "Kia",
               "aliases": rules.dedupe_texts(["기아", "Kia"] + usable), "ids": {"stockCode": "000270", "market": "kr"}}
    target = {"key": "kr:000270", "kind": "company", "name": "기아", "aliases": instant["aliases"], "ids": instant["ids"]}
    entity = task.watch_entity(target)
    for lang in ("ko", "en"):
        assert rules.edition_terms(entity, lang) == rules.edition_terms(instant, lang)
    assert rules.match_terms(entity) == rules.match_terms(instant)

    _watch(store, _user(store, "a@example.org"), target)
    task.task_search_watch()
    english = [terms for kind, lang, terms, _ in world.calls if lang == "en"]
    assert english and all("Kia" in terms for terms in english)


def test_사용자가_고친_짧은_별칭은_정기_수집에서도_이름이_되지_않는다(store, world):
    """
    별칭 편집(계약 §9-4) 뒤에도 네 글자 미만 별칭은 자유 검색어·저장본 대조에 넣지 않습니다(규칙 5). 정기 수집은 별칭 앞자리로 이름을 되살리므로
    (watch_entity) 주제 키는 이름 하나만, 그 밖은 대상 풀기의 모양(이름이 맨 앞이고 바로 뒤가 둘째 이름)일 때만 짧은 글을 이름으로 봅니다.
    """
    topic = {"key": "topic:합성 반도체", "kind": "topic", "name": "합성 반도체", "aliases": ["합성 반도체", "AI"], "ids": {}}
    instant = search.with_aliases(search_entities.topic_entity("합성 반도체"), ("합성 반도체", "AI"))
    entity = task.watch_entity(topic)
    for lang in ("ko", "en"):
        assert rules.edition_terms(entity, lang) == rules.edition_terms(instant, lang)
    assert rules.edition_terms(entity, "en") == []
    assert rules.match_terms(entity) == rules.match_terms(instant) == ["합성 반도체"]

    ids = {"ticker": "SCHP", "market": "us"}
    moved = {"key": "us:SCHP", "kind": "company", "name": "합성칩", "aliases": ["EV", "SynthChip Corporation", "SynthChip"], "ids": ids}
    cleared = {"key": "kr:000270", "kind": "company", "name": "기아", "aliases": ["Kia Motors Corporation", "EV"],
               "ids": {"stockCode": "000270", "market": "kr"}}
    for target in (moved, cleared):
        entity = task.watch_entity(target)
        terms = [*rules.edition_terms(entity, "ko"), *rules.edition_terms(entity, "en"), *rules.match_terms(entity)]
        assert "EV" not in terms, target["key"]
    assert set(rules.edition_terms(task.watch_entity(moved), "en")) == {"SynthChip Corporation", "SynthChip"}

    _watch(store, _user(store, "a@example.org"), topic)
    task.task_search_watch()
    assert world.calls, "한국어 판은 물음"
    assert all("AI" not in terms for _, _, terms, _ in world.calls)
    assert all(lang == "ko" for _, lang, _, _ in world.calls), "영문 이름이 없는 주제는 영어 판을 묻지 않음(즉석 검색과 같음)"


def test_한_번에_6곳까지이고_처음_등록된_대상이_먼저(store, world):
    user = _user(store, "a@example.org")
    keys = [f"topic:합성 주제 {n}" for n in range(8)]
    for key in keys:
        _watch(store, user, {"key": key, "kind": "topic", "name": key[6:], "aliases": [key[6:]], "ids": {}})
    flex.set_due(task.TASK_NAME, task.schedule_item(keys[0]), NOW - timedelta(hours=1))
    flex.set_due(task.TASK_NAME, task.schedule_item(keys[1]), NOW + timedelta(hours=1))
    detail = task.task_search_watch()
    assert detail.startswith("관심 대상 6/8곳 처리") and "때가 된 대상 1곳은 다음 깨기" in detail
    schedule = {key: flex.due_map(task.TASK_NAME).get(task.schedule_item(key)) for key in keys}
    processed = {key for key in keys if schedule.get(key) and schedule[key] - NOW >= timedelta(minutes=180)}
    assert processed == set(keys[2:]), "일정 없는(처음 등록된) 대상 먼저"


def test_하루_예산이_없으면_그_호스트는_보내지_않고_저장본_대조만(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    _bundle(store, "f1", "Central bank cites SynthChip supply", published=_iso(timedelta(days=2)), fetched=_iso(timedelta(days=2)))
    with store.connection() as conn:
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES ('news.google.com', 'watch', %s, 600)",
                     (rules.kst_today(NOW),))
    detail = task.task_search_watch()
    assert [call[0] for call in world.calls] == ["bing", "bing"]
    assert "하루 예산으로 보내지 않음(news.google.com 하루 예산 600건 소진)" in detail
    assert "Central bank cites SynthChip supply" in _items(store)
    assert store.source_state(task.TASK_NAME)["status"] == "ok", "보낸 요청은 모두 성공 — 예산 소진은 출처의 끊김이 아님"
    assert flex.due_map(task.TASK_NAME)[task.schedule_item("us:SCHP")] > NOW + timedelta(hours=2), "다음 시각은 잡음"


def test_Bing의_두_번째_구문도_예산에서_한_건을_쓰고_간격을_둔다(store, world, monkeypatch):
    """Bing은 판마다 구문 하나 — 0건이면 다음 구문으로 한 번 더(services/search_sources.bing). 그 한 번도 호스트 하루 예산과 요청 간격을 거칩니다."""
    _watch(store, _user(store, "a@example.org"), ENTITY)
    allowed = []

    def bing(terms_by_lang, *, session=None, before_retry=None, ticker=None):
        (lang, terms), = terms_by_lang.items()
        world.calls.append(("bing", lang, tuple(terms), None))
        allowed.append(before_retry())
        return sources.Fetched(items=[])

    monkeypatch.setattr(sources, "bing", bing)
    detail = task.task_search_watch()
    assert allowed == [True, True]
    assert "바깥 요청 7건" in detail and len(world.sleeps) == 6
    with store.connection() as conn:
        used = {row["host"]: row["budget_used"] for row in conn.execute("SELECT host, budget_used FROM fetch_budgets").fetchall()}
    assert used == {"news.google.com": 2, "www.bing.com": 4, "finviz.com": 1}


def test_Bing의_두_번째_구문은_예산이_없으면_보내지_않는다(store, world, monkeypatch):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    with store.connection() as conn:
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES ('www.bing.com', 'watch', %s, %s)",
                     (rules.kst_today(NOW), task.DAILY_BUDGETS["www.bing.com"] - 1))
    allowed = []

    def bing(terms_by_lang, *, session=None, before_retry=None, ticker=None):
        allowed.append(before_retry())
        return sources.Fetched(items=[])

    monkeypatch.setattr(sources, "bing", bing)
    detail = task.task_search_watch()
    assert allowed == [False], "첫 판이 마지막 한 건을 쓰고, 두 번째 구문·영어 판은 보내지 않음"
    assert "www.bing.com 하루 예산 600건 소진" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "ok"


def test_보낼_질의가_없는_주제는_예산도_간격도_쓰지_않는다(store, world, monkeypatch):
    """따옴표·공백뿐인 주제는 판 검색어가 있어도 Bing 구문·구글 검색식을 만들 수 없음 — 예산·요청 수·간격을 매기지 않음(판정을 '정상'으로 덮지 않게)."""
    _watch(store, _user(store, "a@example.org"), {"key": 'topic:"', "kind": "topic", "name": '"', "aliases": ['"'], "ids": {}})
    sent = []
    monkeypatch.setattr(sources, "_bing_once", lambda *a, **k: sent.append("bing") or ([], None))
    monkeypatch.setattr(sources, "_google_raw", lambda *a, **k: sent.append("google") or (None, None, "x"))
    monkeypatch.setattr(sources, "bing", _real_bing)       # 구글·Bing 자리(External)를 실제 함수로 되돌리고 보내는 곳만 셈
    monkeypatch.setattr(sources, "google", _real_google)
    detail = task.task_search_watch()
    assert sent == [] and "바깥 요청 0건" in detail and world.sleeps == []
    with store.connection() as conn:
        assert conn.execute("SELECT count(*) AS n FROM fetch_budgets").fetchone()["n"] == 0


def _spend_all_budgets(store) -> None:
    with store.connection() as conn:
        for host, limit in task.DAILY_BUDGETS.items():
            conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES (%s, 'watch', %s, %s)",
                         (host, rules.kst_today(NOW), limit))


def test_예산이_모두_바닥나_하나도_못_보낸_깨기도_직전이_정상이면_끊김으로_보이지_않는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    _spend_all_budgets(store)
    store.note_source_state(task.TASK_NAME, "ok", None, stale_after_minutes=120, when=NOW - timedelta(hours=5))
    detail = task.task_search_watch()
    assert world.calls == [] and world.finviz_urls == [] and "하루 예산으로 보내지 않음" in detail
    state = store.source_state(task.TASK_NAME)
    assert state["status"] == "ok" and state["last_ok_at"] > NOW - timedelta(minutes=5), \
        "예산 소진이 2시간 넘게 이어져도 마지막 성공 시각이 고쳐져 '오래 못 받음'이 되지 않음"


def test_예산이_모두_바닥나_하나도_못_보낸_깨기는_직전_실패_판정을_지우지_않는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    _spend_all_budgets(store)
    store.note_source_state(task.TASK_NAME, "failed", "google_en news.google.com HTTP 503", stale_after_minutes=120)
    store.note_source_state(task.TASK_NAME, "failed", "google_en news.google.com HTTP 503", stale_after_minutes=120)
    task.task_search_watch()
    state = store.source_state(task.TASK_NAME)
    assert (state["status"], state["streak"], state["last_ok_at"]) == ("failed", 2, None), "닿지 않은 출처를 '정상'으로 적지 않음"


def test_바깥_질의가_실패하면_받은_것은_넣고_받지_못함으로_남긴다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    world.google_results["en"] = sources.Fetched(error="news.google.com HTTP 503")
    detail = task.task_search_watch()
    assert "일부 받지 못함(google_en news.google.com HTTP 503)" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "failed"
    assert "SynthChip opens new fab" in _items(store)


# ==============================================================================
# 6. 정리
# ==============================================================================
def _seed_item(store, key: str, title: str, *, published: datetime | None, publisher="Example Wire", domain="example.org"):
    store.insert_search_watch_items(key, [{"item_id": rules.title_key(title) or title, "kind": "news", "title": title,
                                           "url": None, "publisher": publisher, "publisher_domain": domain, "source": "bing",
                                           "lang": "en", "summary": None, "published_at": published, "first_seen_at": NOW}])


def test_등록이_풀린_대상의_글은_7일_유예_뒤에_지운다(store, world):
    _seed_item(store, "topic:풀린 대상", "Recently unwatched story", published=NOW - timedelta(days=1))
    _seed_item(store, "topic:오래 풀린 대상", "Long unwatched story", published=NOW - timedelta(days=1))
    flex.set_due(task.TASK_NAME, task.schedule_item("topic:풀린 대상"), NOW + timedelta(hours=3))
    flex.set_due(task.TASK_NAME, task.schedule_item("topic:오래 풀린 대상"), NOW + timedelta(hours=3))
    with store.connection() as conn:
        conn.execute("UPDATE fetch_schedule SET updated_at = now() - interval '8 days' WHERE task = %s",
                     (task.SCHEDULE_PREFIX + task.schedule_item("topic:오래 풀린 대상"),))
    detail = task.task_search_watch()
    assert set(_items(store)) == {"Recently unwatched story"}, "SQL의 md5와 파이썬의 해시가 같은 줄을 가리킴(한글 키)"
    assert "등록이 풀린 대상의 글 1건(일정 1줄)" in detail
    assert task.schedule_item("topic:오래 풀린 대상") not in flex.due_map(task.TASK_NAME)
    assert task.schedule_item("topic:풀린 대상") in flex.due_map(task.TASK_NAME)


def test_2년_지난_글과_제외_매체의_글은_깨날_때마다_지운다(store, world):
    _watch(store, _user(store, "a@example.org"), {"key": "topic:합성", "kind": "topic", "name": "합성", "aliases": ["합성"], "ids": {}})
    flex.set_due(task.TASK_NAME, task.schedule_item("topic:합성"), NOW + timedelta(hours=3))
    _seed_item(store, "topic:합성", "Fresh story", published=NOW - timedelta(days=1))
    _seed_item(store, "topic:합성", "Ancient story", published=NOW - timedelta(days=800))
    _seed_item(store, "topic:합성", "Story from a newly excluded outlet", published=NOW - timedelta(days=1),
               publisher="Synthetic Daily", domain="synthetic-daily.com")
    _exclude(store, "domain", "synthetic-daily.com")
    detail = task.task_search_watch()
    assert set(_items(store)) == {"Fresh story"}
    assert "2년 지난 글 1건" in detail and "제외 매체 글 1건" in detail and world.calls == []


def test_QA1023_지난_날의_예산_줄은_7일이_지나면_하루_한_번_정리에서_지운다(store, world):
    """날마다 다시 세는 계수기라 지난 날 줄은 쓰이지 않습니다. KST 오늘에서 7일 넘게 지난 줄만 지우고(용도 무관), 7일 안·오늘 줄은 그대로."""
    today = rules.kst_today(NOW)
    rows = [("old.example.com", "article", today - timedelta(days=8), 3), ("old.example.com", "search", today - timedelta(days=30), 1),
            ("edge.example.com", "article", today - timedelta(days=7), 2), ("news.google.com", "watch", today, 5),
            ("today.example.com", "article", today, 1)]
    with store.connection() as conn:
        for host, purpose, day, used in rows:
            conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES (%s, %s, %s, %s)",
                         (host, purpose, day, used))

    task.task_search_watch()

    with store.connection() as conn:
        left = {(row["host"], row["purpose"]): row["budget_used"] for row in conn.execute(
            "SELECT host, purpose, budget_used FROM fetch_budgets").fetchall()}
    assert left == {("edge.example.com", "article"): 2, ("news.google.com", "watch"): 5, ("today.example.com", "article"): 1}
    assert store.take_search_budget("old.example.com", "article", today, 20) is True, "지운 호스트는 다음 요청에 1부터"


def test_정리는_KST_하루_한_번이고_제외_매체_정리는_목록이_바뀔_때만(store, world, monkeypatch):
    calls: list[str] = []
    for name in ("purge_unwatched_search_items", "delete_search_watch_items_before", "search_watch_item_publishers"):
        original = getattr(store, name)
        monkeypatch.setattr(store, name, lambda *a, _name=name, _original=original, **k: calls.append(_name) or _original(*a, **k))
    task.task_search_watch()
    assert calls == ["purge_unwatched_search_items", "delete_search_watch_items_before", "search_watch_item_publishers"]

    calls.clear()
    _due_now(store)
    task.task_search_watch()
    assert calls == [], "같은 KST 날, 같은 제외 목록이면 표 전체를 훑지 않음"

    _exclude(store, "domain", "synthetic-daily.com")
    search_store.reset_excludes()
    _due_now(store)
    task.task_search_watch()
    assert calls == ["search_watch_item_publishers"], "제외 목록이 바뀌면 그 정리만"

    calls.clear()
    monkeypatch.setattr(task, "_now", lambda: NOW + timedelta(days=1))
    monkeypatch.setattr(flex, "_utcnow", lambda: NOW + timedelta(days=1))
    _due_now(store)
    task.task_search_watch()
    assert calls == ["purge_unwatched_search_items", "delete_search_watch_items_before"], "KST 날이 바뀌면 다시"


def test_정리가_실패해도_수집은_이어가고_다음_깨기에_다시_정리한다(store, world, monkeypatch):
    _watch(store, _user(store, "a@example.org"), ENTITY)

    original = store.delete_search_watch_items_before
    calls: list[str] = []

    def slow(*args, **kwargs):
        calls.append("slow")
        raise psycopg.errors.QueryCanceled("canceling statement due to statement timeout")

    monkeypatch.setattr(store, "delete_search_watch_items_before", slow)
    detail = task.task_search_watch()
    assert "정리 못 함(QueryCanceled)" in detail and "새 글" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "ok", "정리는 출처의 판정과 따로"

    monkeypatch.setattr(store, "delete_search_watch_items_before", lambda *a, **k: calls.append("again") or original(*a, **k))
    _due_now(store)
    task.task_search_watch()
    assert calls == ["slow", "again"], "실패한 정리는 같은 날 다음 깨기에 다시"


# ==============================================================================
# 7. 정보 검색이 읽는 모은 글
# ==============================================================================
def test_모은_글은_운영자_전용_출처를_운영자에게만_보이고_경유_주소는_뒤로(store):
    rows = [
        {"item_id": "w1", "kind": "wire", "title": "SYNTHCHIP HALTED", "url": "https://www.example.com/w1", "source": "wire"},
        {"item_id": "i1", "kind": "post", "title": "On SynthChip margins", "url": "https://blog.example.org/i1", "source": "info"},
        {"item_id": "g1", "kind": "news", "title": "SynthChip relay", "url": "https://news.google.com/rss/articles/G1",
         "source": "google_en"},
        {"item_id": "b1", "kind": "news", "title": "SynthChip original", "url": "https://www.example.org/b1", "source": "bing"},
    ]
    for offset, row in enumerate(rows):
        store.insert_search_watch_items("us:SCHP", [dict(row, publisher="Example", publisher_domain="example.org", lang="en",
                                                         summary=None, published_at=NOW - timedelta(hours=offset),
                                                         first_seen_at=NOW)])
    store.insert_search_watch_items("us:OTHER", [dict(rows[3], item_id="x1", publisher=None, publisher_domain=None, lang="en",
                                                      summary=None, published_at=None, first_seen_at=NOW)])
    member = search_store.watch_items("us:SCHP", owner=False)
    assert [item["title"] for item in member.items] == ["SynthChip original", "SynthChip relay"]
    assert {item["source"] for item in member.items} == {"watch"} and member.items[0]["readerId"] is None
    owner = search_store.watch_items("us:SCHP", owner=True)
    by_title = {item["title"]: item for item in owner.items}
    assert by_title["SYNTHCHIP HALTED"]["source"] == "wire" and by_title["SYNTHCHIP HALTED"]["readerId"] == "w1"
    assert by_title["On SynthChip margins"]["source"] == "info" and by_title["SynthChip relay"]["source"] == "watch"
    assert owner.items[-1]["title"] == "SynthChip relay", "경유 주소 줄은 뒤로"
    assert by_title["SynthChip original"]["id"] == "b1" and by_title["SynthChip original"]["timeBasis"] == "published"


def test_사용자_제외_매체는_60초_캐시이고_읽지_못하면_직전_값(store, monkeypatch):
    search_store.reset_excludes()
    _exclude(store, "domain", "WWW.Example-Wire.com")
    first = search_store.user_excludes()
    assert first.domains == frozenset({"example-wire.com"})
    _exclude(store, "name", "Synthetic Daily")
    assert search_store.user_excludes() is first, "60초 안에는 다시 읽지 않음"
    search_store.reset_excludes()
    assert search_store.user_excludes().names == frozenset({"synthetic daily"})

    def broken():
        raise psycopg.OperationalError("down")

    search_store.reset_excludes()
    monkeypatch.setattr(store, "search_media_excludes", broken)
    assert search_store.user_excludes() == rules.Excludes(), "처음부터 읽지 못하면 빈 목록(처음 값 규칙은 코드에 그대로)"
    search_store.reset_excludes()


def test_뉴스_탭에는_모은_글_가운데_수집_글을_섞지_않고_건수는_관심_대상_줄에(store, monkeypatch):
    """계약 §3-4: 수집 글은 글 탭(그리고 타임라인)의 것. 모은 글은 '관심 대상 수집' 상태 줄에서 세어, 상태 줄 건수의 합이 줄 수와 같습니다."""
    from app.services import search

    monkeypatch.setattr(requests.Session, "send", lambda *a, **k: (_ for _ in ()).throw(AssertionError("네트워크")))
    search.reset_cache()
    key = "topic:Synthetic Topic"
    base = {"publisher": "Example", "publisher_domain": "example.org", "lang": "en", "summary": None, "first_seen_at": NOW}
    store.insert_search_watch_items(key, [
        dict(base, item_id="i1", kind="post", title="Synthetic Topic margins", url="https://blog.example.org/i1", source="info",
             published_at=NOW - timedelta(hours=1)),
        dict(base, item_id="w1", kind="wire", title="SYNTHETIC TOPIC HALTED", url="https://www.example.com/w1", source="wire",
             published_at=NOW - timedelta(hours=2)),
        dict(base, item_id="b1", kind="news", title="Synthetic Topic original", url="https://www.example.org/b1", source="bing",
             published_at=NOW - timedelta(hours=3)),
    ])
    try:
        news = search.feed(key, "news", owner=True, external=False)
        assert [(item["source"], item["kind"]) for item in news["items"]] == [("wire", "wire"), ("watch", "news")]
        rows = {row["source"]: row for row in news["sources"]}
        assert (rows["watch"]["status"], rows["watch"]["count"]) == ("ok", 2)
        assert sum(row["count"] for row in news["sources"]) == len(news["items"])

        timeline = search.feed(key, "timeline", owner=True, external=False)
        assert {item["title"] for item in timeline["items"]} == {"Synthetic Topic margins", "SYNTHETIC TOPIC HALTED",
                                                                 "Synthetic Topic original"}
        assert sum(row["count"] for row in timeline["sources"]) == len(timeline["items"])

        member = search.feed(key, "news", owner=False, external=False)
        assert [(item["source"], item["kind"]) for item in member["items"]] == [("watch", "news")]
        assert {row["source"]: row["count"] for row in member["sources"]}["watch"] == 1
    finally:
        search.reset_cache()


def test_QA1011_모은_글은_요청마다_지금의_표를_읽고_읽기_직전_시각을_싣는다(store, monkeypatch):
    """
    화면은 타임라인 결과를 그린 뒤 '봤음'을 보냅니다. 결과가 15분 전 캐시면 그 사이 정기 수집이 넣은 줄은 화면에 없는데도 본 것이 됩니다. 모은 글은
    자기 DB 읽기라 캐시하지 않고, 결과에 표를 읽기 직전 시각(``watchAsOf``)을 실어 화면이 그 시각까지만 봤다고 적게 합니다. 모은 글 출처가 돌지
    않았거나 읽지 못했으면 null.
    """
    from app.services import search

    monkeypatch.setattr(requests.Session, "send", lambda *a, **k: (_ for _ in ()).throw(AssertionError("네트워크")))
    search.reset_cache()
    key = "topic:Synthetic Topic"
    base = {"publisher": "Example", "publisher_domain": "example.org", "lang": "en", "summary": None, "first_seen_at": NOW,
            "kind": "news", "source": "bing"}
    store.insert_search_watch_items(key, [dict(base, item_id="b1", title="Synthetic Topic original", url="https://www.example.org/b1",
                                               published_at=NOW - timedelta(hours=3))])
    try:
        before = datetime.now(timezone.utc).replace(microsecond=0)
        first = search.feed(key, "timeline", owner=False, external=False)
        assert [item["title"] for item in first["items"]] == ["Synthetic Topic original"]

        store.insert_search_watch_items(key, [dict(base, item_id="b2", title="Synthetic Topic follow-up",
                                                   url="https://www.example.org/b2", published_at=NOW - timedelta(hours=1))])
        second = search.feed(key, "timeline", owner=False, external=False)
        assert [item["title"] for item in second["items"]] == ["Synthetic Topic follow-up", "Synthetic Topic original"], \
            "정기 수집이 방금 넣은 줄이 다음 요청에 보임(15분 캐시가 아님)"
        assert {row["source"]: row["status"] for row in second["sources"]}["watch"] == "ok"
        read_first, read_second = rules.parse_time(first["watchAsOf"]), rules.parse_time(second["watchAsOf"])
        assert before <= read_first <= read_second <= datetime.now(timezone.utc), "표를 읽기 직전 시각(UTC ISO, 초 단위로 내림)"

        assert search.feed(key, "posts", owner=True, external=False)["watchAsOf"] is None, "모은 글 출처가 돌지 않는 탭"
        monkeypatch.setattr(search_store, "watch_items", lambda *a, **k: sources.Fetched(error="합성 실패"))
        assert search.feed(key, "timeline", owner=False, external=False)["watchAsOf"] is None, "읽지 못했으면 본 것이 없음"
    finally:
        search.reset_cache()


def test_타임라인에서_모은_글의_경유_주소_줄은_같은_기사의_원문_주소_줄에_밀린다(store, monkeypatch):
    from app.services import search

    search.reset_cache()
    key = "topic:Synthetic Relay"
    title = "Synthetic Relay deal closes"
    store.insert_search_watch_items(key, [{
        "item_id": "g1", "kind": "news", "title": title, "url": "https://news.google.com/rss/articles/G1",
        "publisher": "Example", "publisher_domain": "example.org", "source": "google_en", "lang": "en", "summary": None,
        "published_at": NOW - timedelta(hours=1), "first_seen_at": NOW}])
    original = sources.Fetched(items=[_news(title, "https://www.example.org/deal", source="bing", ago=timedelta(hours=1))])
    monkeypatch.setattr(sources, "bing", lambda *a, **k: original)
    monkeypatch.setattr(sources, "google", lambda *a, **k: sources.Fetched())
    try:
        out = search.feed(key, "news", owner=False, external=True)
        assert [(item["source"], item["url"]) for item in out["items"]] == [("bing", "https://www.example.org/deal")]
    finally:
        search.reset_cache()


# ==============================================================================
# 8. 단계 4 — 공시
# ==============================================================================
class Filings:
    """SEC·DART 함수 자리 — 부른 (출처, 인자)를 적고 정한 결과를 줍니다."""

    def __init__(self, monkeypatch):
        self.calls: list[tuple] = []
        self.results = {
            "sec": sources.Fetched(items=[_filing("10-Q · Quarterly report", "0009000001-26-000101", source="sec",
                                                  published=NOW - timedelta(days=2), basis="published")]),
            "sec_fts": sources.Fetched(items=[
                _filing("13F-HR · Synthetic Family Office LLC", "0009000001-26-000101", source="sec_fts",
                        published=search_filings.date_moment("2026-11-01", search_filings.NEW_YORK), basis="date"),
                _filing("S-1 · Synthetic Family Office LLC", "0009000077-26-000009", source="sec_fts",
                        published=search_filings.date_moment("2026-10-01", search_filings.NEW_YORK), basis="date")]),
            "dart": sources.Fetched(items=[sources.feed_item(
                title="분기보고서", url="https://dart.fss.or.kr/dsaf001/main.do?rcpNo=20261113000123", publisher="합성전자",
                domain="dart.fss.or.kr", published=search_filings.date_moment("20261113", search_filings.KST), basis="date",
                source="dart", lang="ko", kind="filing")]),
        }
        monkeypatch.setattr(search_filings, "sec_submissions",
                            lambda cik, *, start_day, session=None: self._hit("sec", cik, start_day))
        monkeypatch.setattr(search_filings, "sec_fts", self.fts)
        monkeypatch.setattr(search_filings, "dart_list", self.dart)
        # 설정(SEC_USER_AGENT·DART_API_KEY)은 갖춘 것으로 — 없는 경우는 따로 시험합니다.
        monkeypatch.setattr(search_filings, "sec_unready", lambda: None)
        monkeypatch.setattr(search_filings, "dart_unready", lambda: None)

    def _hit(self, source, *args):
        self.calls.append((source, *args))
        return self.results[source]

    def fts(self, phrases, *, start_day, end_day, max_phrases=2, before_retry=None, session=None):
        return self._hit("sec_fts", tuple(phrases), max_phrases, before_retry)

    def dart(self, corp, *, start_day, end_day, max_pages=2):
        return self._hit("dart", corp, max_pages)


def _filing(title, accession, *, source, published, basis):
    return sources.feed_item(title=title, url=search_filings.sec_index_url("0009000001", accession), publisher="Synthetic Filer",
                             domain="sec.gov", published=published, basis=basis, source=source, lang="en", kind="filing",
                             item_id=search_filings.sec_item_id(accession))


COMPANY = dict(ENTITY, ids={"ticker": "SCHP", "market": "us", "cik": "0009000001"})
KR_COMPANY = {"key": "kr:900001", "kind": "company", "name": "합성전자", "aliases": ["합성전자"],
              "ids": {"ticker": "900001", "market": "kr", "stockCode": "900001", "dartCorpCode": "00900001"}}
OFFICE = {"key": "cik:0009000077", "kind": "institution", "name": "합성 패밀리 오피스",
          "aliases": ["합성 패밀리 오피스", "Synthetic Family Office", "Synthetic Family Office LLC"],
          "ids": {"cik": "0009000077"}}


def _budgets(store) -> dict:
    with store.connection() as conn:
        return {row["host"]: row["budget_used"] for row in conn.execute("SELECT host, budget_used FROM fetch_budgets").fetchall()}


def test_CIK가_있는_회사는_SEC_회사별_목록을_모아_공시로_넣는다(store, world, monkeypatch):
    filings = Filings(monkeypatch)
    _watch(store, _user(store, "a@example.org"), COMPANY)
    detail = task.task_search_watch()
    assert [call[:2] for call in filings.calls] == [("sec", "0009000001")], "회사는 이름 전문 검색·DART 없음"
    assert filings.calls[0][2] == rules.window(rules.kst_today(NOW))[0]
    assert "바깥 요청 6건" in detail and len(world.sleeps) == 5
    row = _items(store, "us:SCHP")["10-Q · Quarterly report"]
    assert (row["kind"], row["source"]) == ("filing", "sec")
    assert row["item_id"] == search_filings.sec_item_id("0009000001-26-000101"), "id는 접수번호(SEC 두 출처가 같은 id)"
    assert _budgets(store)["data.sec.gov"] == 1 and "efts.sec.gov" not in _budgets(store)


def test_13F_기관은_SEC_목록과_이름_전문_검색_첫_구문만(store, world, monkeypatch):
    filings = Filings(monkeypatch)
    _watch(store, _user(store, "a@example.org"), OFFICE)
    task.task_search_watch()
    fts = next(call for call in filings.calls if call[0] == "sec_fts")
    assert fts[1] == ('"Synthetic Family Office"',) and fts[2] == 1 and fts[3] is None, \
        "첫 구문 한 번(두 번째 구문은 묻지 않음), 티커·짧은 별칭 없이"
    stored = _items(store, "cik:0009000077")
    filed = {title: row for title, row in stored.items() if row["kind"] == "filing"}
    assert set(filed) == {"10-Q · Quarterly report", "S-1 · Synthetic Family Office LLC"}, \
        "같은 접수(전문 검색과 회사별 목록)는 한 줄 — 회사별 목록이 먼저"
    assert _budgets(store)["efts.sec.gov"] == 1 and _budgets(store)["data.sec.gov"] == 1


def test_국내_회사는_DART_첫_쪽만(store, world, monkeypatch):
    filings = Filings(monkeypatch)
    _watch(store, _user(store, "a@example.org"), KR_COMPANY)
    task.task_search_watch()
    assert [call for call in filings.calls] == [("dart", "00900001", 1)]
    row = _items(store, "kr:900001")["분기보고서"]
    assert row["kind"] == "filing" and row["item_id"] == search_filings.info_text.item_id(row["url"])
    assert _budgets(store)["opendart.fss.or.kr"] == 1


def test_공시_예산이_없으면_보내지_않고_실패는_받지_못함(store, world, monkeypatch):
    filings = Filings(monkeypatch)
    _watch(store, _user(store, "a@example.org"), OFFICE)
    with store.connection() as conn:
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES ('efts.sec.gov', 'watch', %s, 300)",
                     (rules.kst_today(NOW),))
    filings.results["sec"] = sources.Fetched(error="data.sec.gov HTTP 503")
    detail = task.task_search_watch()
    assert [call[0] for call in filings.calls] == ["sec"]
    assert "efts.sec.gov 하루 예산 300건 소진" in detail and "sec data.sec.gov HTTP 503" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "failed"


def test_공시_설정이_없으면_예산·간격·요청_수를_쓰지_않고_끊김으로_보지_않는다(store, world, monkeypatch):
    filings = Filings(monkeypatch)
    monkeypatch.setattr(search_filings, "sec_unready", lambda: "SEC_USER_AGENT가 비어 있거나 올바르지 않음")
    monkeypatch.setattr(search_filings, "dart_unready", lambda: "DART_API_KEY가 설정되지 않음")
    user = _user(store, "a@example.org")
    _watch(store, user, OFFICE)
    _watch(store, user, KR_COMPANY)
    detail = task.task_search_watch()
    assert filings.calls == [], "설정이 없으면 부르지 않음"
    assert not {"data.sec.gov", "efts.sec.gov", "opendart.fss.or.kr"} & set(_budgets(store)), "예산을 쓰지 않음"
    news_requests = sum(_budgets(store).values())
    assert f"바깥 요청 {news_requests}건" in detail and len(world.sleeps) == news_requests - 1, "보내지 않은 요청은 세지도 쉬지도 않음"
    assert detail.count("SEC_USER_AGENT") == 1 and detail.count("DART_API_KEY") == 1, "운영자가 볼 안내는 한 번씩"
    assert store.source_state(task.TASK_NAME)["status"] == "ok", "설정 빠짐은 출처의 끊김이 아님(보낸 요청은 모두 성공)"


def test_모은_글은_탭에_맞는_종류만_읽고_날짜만_아는_공시는_date(store):
    base = {"publisher": "Example", "publisher_domain": "example.org", "lang": "en", "summary": None, "first_seen_at": NOW}
    midnight_ny = search_filings.date_moment("2026-11-10", search_filings.NEW_YORK)
    store.insert_search_watch_items("us:SCHP", [
        dict(base, item_id="n1", kind="news", title="SynthChip news", url="https://www.example.org/n1", source="bing",
             published_at=NOW - timedelta(hours=1)),
        dict(base, item_id="w1", kind="wire", title="SYNTHCHIP HALTED", url="https://www.example.com/w1", source="wire",
             published_at=NOW - timedelta(hours=2)),
        dict(base, item_id="f1", kind="filing", title="8-K", url="https://www.sec.gov/Archives/edgar/data/1/2/3-index.htm",
             source="sec", published_at=midnight_ny),
        dict(base, item_id="f2", kind="filing", title="10-Q", url="https://www.sec.gov/Archives/edgar/data/1/2/4-index.htm",
             source="sec", published_at=NOW - timedelta(hours=3)),
        dict(base, item_id="f3", kind="filing", title="분기보고서", url="https://dart.fss.or.kr/dsaf001/main.do?rcpNo=1",
             source="dart", published_at=search_filings.date_moment("20261110", search_filings.KST)),
    ])
    filings = search_store.watch_items("us:SCHP", owner=True, kinds=("filing",))
    assert {item["title"]: item["timeBasis"] for item in filings.items} == {"8-K · 수시 보고(주요 사건)": "date", "10-Q · 분기 보고서": "published",
                                                                          "분기보고서": "date"}, "SEC 줄 제목은 읽을 때 지금 규칙으로(QA-440)"
    assert all(item["kind"] == "filing" and item["source"] == "watch" for item in filings.items)
    news = search_store.watch_items("us:SCHP", owner=False, kinds=("news", "headline", "wire"))
    assert [item["title"] for item in news.items] == ["SynthChip news"], "회원에게 속보 줄은 없음"
    everything = search_store.watch_items("us:SCHP", owner=True)
    assert len(everything.items) == 5


# ==============================================================================
# 9. 단계 5 — Finviz(계약 §8-7)
# ==============================================================================
def test_미국_종목은_Finviz_한_쪽을_watch_예산으로_받아_넣는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    world.finviz_page = _finviz_page(
        (timedelta(hours=3), "SynthChip wins synthetic contract", "https://www.example.com/fz1", "Synthetic Wire"),
        (timedelta(days=1), "SynthChip opens new fab (Finviz)", "https://www.example.org/fab", "Example Markets"),
        (timedelta(hours=5), "Synthetic note on Finviz", "/news/900001/synthetic-note", "Synthetic Blog"),
    )
    detail = task.task_search_watch()
    assert "바깥 요청 5건" in detail and world.finviz_urls == ["https://finviz.com/stock?t=SCHP"]
    items = _items(store, "us:SCHP")
    row = items["SynthChip wins synthetic contract"]
    assert (row["source"], row["kind"], row["publisher"], row["lang"]) == ("finviz", "news", "Synthetic Wire", "en")
    assert row["item_id"] == search_finviz.info_text.item_id("https://www.example.com/fz1") and row["published_at"] is not None
    assert items["Synthetic note on Finviz"]["url"] == "https://finviz.com/news/900001/synthetic-note"
    fab = [r for r in items.values() if r["url"] == "https://www.example.org/fab"]
    assert [r["source"] for r in fab] == ["finviz"], "같은 글은 Finviz가 Bing보다 먼저(Yahoo 바로 뒤 — 계약 §8-3)"
    assert _budgets(store)["finviz.com"] == 1
    with store.connection() as conn:
        purposes = {row["purpose"] for row in conn.execute("SELECT purpose FROM fetch_budgets WHERE host = 'finviz.com'").fetchall()}
    assert purposes == {"watch"}, "검색 예산(search)과 따로"
    assert search_finviz.request("SCHP", external=True, allow_queue=True).status == "cached", "즉석 검색이 같은 캐시를 씀"


def test_Finviz_캐시가_있으면_요청도_예산도_쓰지_않는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    task.task_search_watch()
    assert len(world.finviz_urls) == 1
    flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW - timedelta(seconds=1))
    _due_now(store)
    detail = task.task_search_watch()
    assert len(world.finviz_urls) == 1 and _budgets(store)["finviz.com"] == 1, "30분 캐시 안에서는 다시 받지 않음"
    assert "바깥 요청 4건" in detail


def test_Finviz_거부는_그_대상의_Finviz만_건너뛰고_다른_출처는_계속(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    closed = state.Closed("finviz.com", "HTTP 403(계층 browser)", None, False)
    world.finviz_page = ladder.FetchRejected(closed, sent=False)
    detail = task.task_search_watch()
    assert "Finviz 건너뜀(" in detail and "finviz.com" in detail
    assert "바깥 요청 4건" in detail, "닫혀 있어 나가지 않은 Finviz 요청은 세지 않음"
    assert store.source_state(task.TASK_NAME)["status"] == "ok", "거부는 '받지 못함'이 아님(호스트 닫힘은 계층이 기록)"
    assert "SynthChip opens new fab" in _items(store), "다른 출처는 그대로"


def test_Finviz를_받지_못하면_받지_못함(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    world.finviz_page = ladder.FetchFailed("finviz.com HTTP 502")
    detail = task.task_search_watch()
    assert "finviz finviz.com HTTP 502" in detail and "SCHP" not in detail, "실행 기록에 티커·경로 없음"
    assert store.source_state(task.TASK_NAME)["status"] == "failed"
    search_finviz.reset()
    world.finviz_page = "<html><body>Synthetic maintenance</body></html>"
    flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW - timedelta(seconds=1))
    _due_now(store)
    detail = task.task_search_watch()
    assert "finviz 형식이 바뀜" in detail


def test_Finviz_watch_예산이_없으면_보내지_않는다(store, world):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    with store.connection() as conn:
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES ('finviz.com', 'watch', %s, 100)",
                     (rules.kst_today(NOW),))
    detail = task.task_search_watch()
    assert world.finviz_urls == [] and "finviz.com 하루 예산 100건 소진" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "ok"


def test_Finviz가_닫혀_있으면_watch_예산도_요청도_쓰지_않고_건너뛴다(store, world):
    """호스트가 닫힌 동안(계층의 표 fetch_hosts)은 예산을 쓰기 전에 건너뜀 — 대상마다 예산 한 건씩 버리지 않음(단계 5 검토)."""
    _watch(store, _user(store, "a@example.org"), ENTITY)
    store.save_fetch_host("finviz.com", fail_level=1, blocked_until=datetime.now(timezone.utc) + timedelta(minutes=40),
                          blocked_reason="HTTP 403(계층 impersonate)")
    detail = task.task_search_watch()
    assert world.finviz_urls == [] and "finviz.com" not in _budgets(store)
    assert "Finviz 건너뜀(finviz.com HTTP 403(계층 impersonate)" in detail and "바깥 요청 4건" in detail
    assert store.source_state(task.TASK_NAME)["status"] == "ok"


# ------------------------------------------------------------------ Finviz를 포기했을 때(QA-1162)
class Refusing:
    """
    두 계층 모두 403을 주는 Finviz — 계층(ladder)은 진짜이고 보내는 자리만 바꿉니다. 물러남·포기의 시계(state)는 손으로 돌립니다.

    호스트 행을 손으로 넣지 않습니다 — 판정이 읽는 것은 계층이 실제로 남기는 행이어야 합니다.
    """

    def __init__(self, store, monkeypatch):
        self.store = store
        self.now = datetime.now(timezone.utc)
        self.sent = 0
        monkeypatch.setattr(ladder, "fetch", _real_fetch)
        monkeypatch.setattr(state, "_utcnow", lambda: self.now)
        monkeypatch.setattr(pacing, "_sleep", lambda seconds: None)
        for tier in (policy.TIER_IMPERSONATE, policy.TIER_BROWSER):
            monkeypatch.setitem(ladder._SENDERS, tier, (self.send, lambda: True))

    def send(self, method, url, **kwargs):
        self.sent += 1
        return Reply(status=403, headers={"content-type": "text/html"}, body=b"<html>denied</html>", final_url=url)

    def wake(self, *, later: timedelta = timedelta(days=2), due: bool = True) -> str:
        """물러남이 끝난 뒤의 깨기 한 번 — ``due``가 거짓이면 때가 된 대상이 없습니다."""
        self.now += later
        search_finviz.reset()
        flex.set_due(task.TASK_NAME, task.schedule_item("us:SCHP"), NOW + timedelta(hours=-1 if due else 3))
        self.store.set_fetch_due_at(task.TASK_NAME, self.now - timedelta(minutes=1))
        return task.task_search_watch()

    def give_up(self) -> str:
        for _ in range(policy.GIVE_UP_LEVEL - 1):
            self.wake()
            assert self.store.source_state(task.TASK_NAME)["status"] == "ok", "포기 전의 거부는 그 대상의 Finviz만 건너뜀"
        detail = self.wake()
        assert self.store.fetch_host("finviz.com")["given_up"] is True
        return detail

    def verdict(self) -> tuple[str, str]:
        row = self.store.source_state(task.TASK_NAME)
        return row["status"], row["reason"] or ""


@pytest.fixture()
def refusing(store, world, monkeypatch):
    _watch(store, _user(store, "a@example.org"), ENTITY)
    return Refusing(store, monkeypatch)


def test_Finviz를_포기하면_차단됨으로_남기고_다른_출처는_계속_받는다(store, refusing):
    detail = refusing.give_up()
    status, reason = refusing.verdict()
    assert status == "blocked" and reason.startswith("finviz.com HTTP 403(") and state.GAVE_UP in reason
    assert reason.endswith(" · 뉴스·공시는 계속 수집"), "태스크 전체가 멈춘 것으로 읽히지 않게"
    assert state.FIRST_REJECTION not in reason, "백엔드가 텔레그램을 미루지 않음"
    assert detail.startswith("관심 대상 1/1곳 처리"), "성공한 실행 — '거부됨'이 아님(30일 거부 이력에 세지 않음)"
    assert "일부 포기(finviz.com HTTP 403(" in detail, "수집 차단 점검표가 실행 기록에서 찾으라고 하는 글"
    assert "SynthChip opens new fab" in _items(store), "다른 출처는 그대로"
    assert state.due_at(task.TASK_NAME) - refusing.now <= timedelta(minutes=task.CADENCE.high_minutes), \
        "태스크 전체를 한 주 뒤로 미루지 않음(뉴스·공시도 이 태스크가 받음)"


def test_포기한_동안에는_Finviz를_묻지_않은_깨기도_차단됨을_지우지_않는다(store, refusing):
    """묻지 않은 깨기가 '정상'으로 지우면 끊김과 회복이 번갈아 갑니다 — 깨기 대부분은 때가 된 미국 종목이 없습니다."""
    refusing.give_up()
    sent = refusing.sent
    assert "때가 된 관심 대상 없음" in refusing.wake(later=timedelta(minutes=30), due=False)
    assert refusing.verdict()[0] == "blocked"
    refusing.wake(later=timedelta(hours=5))
    assert refusing.verdict()[0] == "blocked" and refusing.sent == sent, "포기한 동안에는 보내지 않음"
    with store.connection() as conn:
        conn.execute("DELETE FROM search_watches")
    assert "관심 대상 없음" in refusing.wake(later=timedelta(minutes=30))
    assert refusing.verdict()[0] == "blocked"


def test_운영자가_포기를_풀면_다음_깨기가_정상으로_돌린다(store, refusing):
    refusing.give_up()
    assert refusing.verdict()[0] == "blocked"
    with store.connection() as conn:
        conn.execute("DELETE FROM fetch_hosts WHERE host = 'finviz.com'")
    refusing.wake(later=timedelta(minutes=30), due=False)
    assert refusing.verdict() == ("ok", "")


def test_즉석_검색이_포기까지_간_것도_다음_깨기가_지우지_않는다(store, refusing):
    for _ in range(policy.GIVE_UP_LEVEL):
        refusing.now += timedelta(days=2)
        search_finviz.reset()
        assert search_finviz.request("SCHP").status == "pending" and search_finviz.wait_idle(5)
    assert store.fetch_host("finviz.com")["given_up"] is True
    assert refusing.verdict()[0] == "blocked", "즉석 검색이 당한 거부는 전부터 적음"
    refusing.wake(later=timedelta(minutes=30), due=False)
    status, reason = refusing.verdict()
    assert status == "blocked" and state.GAVE_UP in reason, "'정상'으로 지우면 포기한 채로 회복 글이 감"


def test_포기한_동안_다른_출처의_실패는_사유에_함께_적는다(store, world, refusing):
    refusing.give_up()
    world.google_results["en"] = sources.Fetched(error="news.google.com HTTP 503")
    detail = refusing.wake()
    status, reason = refusing.verdict()
    assert status == "blocked", "'받지 못함'이 이기면 화면의 사건이 깜빡임(차단 > 받지 못함)"
    assert reason.index(state.GAVE_UP) < reason.index("google_en news.google.com HTTP 503"), "사유는 300자에서 잘려 포기가 앞"
    assert "일부 받지 못함(google_en news.google.com HTTP 503)" in detail


@pytest.mark.parametrize("broken, due", [("take_search_budget", True), ("fetch_host", False)])       # 본문에서, 끝에서 포기를 읽다가
def test_포기한_동안_깨기가_예외로_끝나도_차단됨이_남는다(store, monkeypatch, refusing, broken, due):
    """포기한 동안에는 마지막 성공이 멈춰 있어, '받지 못함' 한 번이 '오래 못 받음' 한 통과 두 번째 포기 알림을 부릅니다."""
    refusing.give_up()
    real, failures = getattr(store, broken), []

    def once(*args, **kwargs):
        if not failures:
            failures.append(1)
            raise TimeoutError("couldn't get a connection after 5.00 sec")
        return real(*args, **kwargs)

    monkeypatch.setattr(store, broken, once)
    with pytest.raises(TimeoutError):       # 실행 기록에는 실패로 남아야 합니다
        refusing.wake(later=timedelta(hours=5), due=due)
    status, reason = refusing.verdict()
    assert status == "blocked" and state.GAVE_UP in reason and "이번 실행은 실패: " in reason


def test_포기한_동안에도_깨기가_잇달아_예외로_끝나면_두_번째부터_받지_못함(store, monkeypatch, refusing):
    """횟수를 묶지 않으면 뉴스·공시까지 멈췄는데도 'Finviz만 포기, 뉴스·공시는 계속'으로 남아 아무도 모릅니다."""
    refusing.give_up()
    real, broken = store.search_watch_targets, []

    def targets(*args, **kwargs):
        if broken:
            raise TimeoutError("couldn't get a connection after 5.00 sec")
        return real(*args, **kwargs)

    monkeypatch.setattr(store, "search_watch_targets", targets)

    def wake(*, fails: bool) -> tuple[str, int]:
        broken[:] = [1] if fails else []
        if fails:
            with pytest.raises(TimeoutError):
                refusing.wake(later=timedelta(minutes=30))
        else:
            refusing.wake(later=timedelta(minutes=30))
        row = store.source_state(task.TASK_NAME)
        return row["status"], row["streak"]

    assert wake(fails=True)[0] == "blocked"
    assert wake(fails=False)[0] == "blocked"
    assert wake(fails=True)[0] == "blocked", "사이에 끝까지 돈 깨기가 있으면 다시 한 번은 넘김"
    assert [wake(fails=True) for _ in range(3)] == [("failed", 1), ("failed", 2), ("failed", 3)], "백엔드가 '오래 못 받음'·'받지 못함'으로 알림"
    assert wake(fails=False)[0] == "blocked"


def test_포기가_아니면_예외로_끝난_깨기는_받지_못함(store, monkeypatch, refusing):
    """운영자가 풀었는데도 포기로 남으면, 뉴스·공시까지 멈춘 것을 아무도 모릅니다."""
    refusing.give_up()
    with store.connection() as conn:
        conn.execute("DELETE FROM fetch_hosts WHERE host = 'finviz.com'")

    def broken(*args, **kwargs):
        raise TimeoutError("couldn't get a connection after 5.00 sec")

    monkeypatch.setattr(store, "search_watch_targets", broken)
    with pytest.raises(TimeoutError):
        refusing.wake(later=timedelta(minutes=30))
    status, reason = refusing.verdict()
    assert status == "failed" and "포기" not in reason
