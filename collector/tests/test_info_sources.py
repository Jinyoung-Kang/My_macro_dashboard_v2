"""
tests/test_info_sources.py
정보 수집(ADR 0035) — 블로그 피드와 공통 규칙.

고정하는 규칙
  1. 피드에 본문이 있으면 그 본문을 쓰고 글 페이지를 열지 않습니다(출처 부하가 가장 적음).
  2. 본문이 없거나 짧은 글만 글 페이지를 열고, 최근 7일 글만, 실행 한 번에 최대 6건(ADR 0037에서 4 → 6), 한 글에 두 번까지입니다.
  3. 이미 본문까지 받은 글은 다시 받지 않고, 30일보다 오래된 글은 넣지 않습니다.
  4. 피드에서 글을 하나도 읽지 못하면 '형식 바뀜'이고, 304면 '바뀐 것 없음'으로 끝납니다.
  5. 글 페이지가 거부되면 그때까지 받은 글은 넣고 거부를 올립니다.
  6. 모든 출처 호스트가 차단 통과 계층의 정책 표에 있고(하루 예산), 브라우저 계층 허용 목록과 같습니다.

표본은 구조만 흉내 낸 합성 피드·페이지입니다(실제 응답 원문 아님). 네트워크를 쓰지 않습니다.
"""
from __future__ import annotations

from datetime import datetime, timedelta, timezone
from email.utils import format_datetime

import pytest

from app import http
from app.fetch import ladder, pacing, policy, state
from app.fetch.reply import Reply
from app.services import info_blogs, info_text
from app.services.info_text import ShapeError
from app.tasks import info as info_tasks, registry

NOW = datetime(2026, 11, 11, 3, 0, tzinfo=timezone.utc)
BLOG = info_blogs.Blog("blog.example", "info_blog_example", "Example Blog", "https://blog.example.com/",
                       "https://blog.example.com/feed/")
LONG = " ".join(["The quick analysis of rates and spreads continues here."] * 20)


def _item(n: int, *, days_ago: float = 0.0, content: str | None = LONG, summary: str = "Short teaser.") -> str:
    when = format_datetime(NOW - timedelta(days=days_ago))
    body = f"<content:encoded><![CDATA[<p>{content}</p><p>The post X appeared first on Example.</p>]]></content:encoded>" \
        if content is not None else ""
    return (f"<item><title>Post {n}</title><link>https://blog.example.com/2026/11/post-{n}/?utm_source=rss</link>"
            f"<pubDate>{when}</pubDate><dc:creator>Writer</dc:creator><description><![CDATA[{summary}]]></description>{body}</item>")


def _feed(*items: str) -> bytes:
    return ('<?xml version="1.0"?><rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/" '
            'xmlns:dc="http://purl.org/dc/elements/1.1/"><channel><title>Example</title>'
            + "".join(items) + "</channel></rss>").encode("utf-8")


def _page(n: int) -> bytes:
    return (f"<html><head><title>Post {n}</title></head><body><nav>menu</nav><article><h1>Post {n}</h1>"
            f"<p>{LONG}</p><p>Second paragraph of post {n}.</p></article><footer>foot</footer></body></html>").encode("utf-8")


class FakeFetch:
    """ladder.fetch 대역 — 주소별 답(바이트·예외·304)을 돌려주고 부른 주소를 적습니다."""

    def __init__(self, routes: dict[str, object]):
        self.routes = routes
        self.calls: list[tuple[str, dict | None]] = []

    def __call__(self, url, *, headers=None, **_):
        self.calls.append((url, headers))
        answer = self.routes.get(url)
        if answer is None:
            raise ladder.FetchFailed(f"{http.host_of(url)} HTTP 404")
        if isinstance(answer, Exception):
            raise answer
        if answer == 304:
            return ladder.Fetched(url=url, status=304, content_type="", body=b"", tier="impersonate", final_url=url)
        return ladder.Fetched(url=url, status=200, content_type="application/rss+xml; charset=utf-8", body=answer,
                              tier="impersonate", final_url=url, headers={"etag": '"v1"'})

    def pages(self) -> list[str]:
        return [url for url, _ in self.calls if url != BLOG.feed]


@pytest.fixture()
def example_host(monkeypatch):
    """합성 블로그 호스트를 정책 표에 넣습니다(글 페이지를 열 수 있는 호스트)."""
    monkeypatch.setitem(policy.POLICIES, "blog.example.com",
                        policy.HostPolicy("blog.example.com", (policy.TIER_IMPERSONATE,), daily_budget=20))


# ==============================================================================
# 1·2. 피드 본문 우선, 글 페이지는 본문이 없을 때만
# ==============================================================================
def test_피드에_본문이_있으면_글_페이지를_열지_않는다(store, example_host):
    fetch = FakeFetch({BLOG.feed: _feed(_item(1), _item(2, days_ago=1))})

    detail = info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert fetch.pages() == []
    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert row["body_status"] == "full" and row["source"] == "blog.example" and row["author"] == "Writer"
    assert "appeared first on" not in row["body"], "워드프레스 꼬리 줄은 본문이 아닙니다"
    assert row["published_at"] == NOW
    assert "피드 본문 2" in detail


def test_본문이_없는_최근_글만_글_페이지를_열고_실행당_상한까지(store, example_host):
    items = [_item(n, days_ago=n * 0.1, content=None) for n in range(1, 9)] + [_item(9, days_ago=10, content=None)]
    routes = {BLOG.feed: _feed(*items)}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _page(n) for n in range(1, 10)})
    fetch = FakeFetch(routes)

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert len(fetch.pages()) == info_blogs.PAGE_FETCHES_PER_RUN
    assert all("post-9" not in url for url in fetch.pages()), "7일보다 오래된 글은 페이지를 열지 않습니다"
    newest = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert newest["body_status"] == "full" and "Second paragraph of post 1" in newest["body"]
    assert info_blogs.PAGE_FETCHES_PER_RUN == 6
    left = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-8/"))
    assert left["body_status"] == "partial" and left["body"] == "Short teaser.", "못 연 글은 피드 요약으로 둡니다"


FULL_FEED_BLOG = info_blogs.Blog(BLOG.key, BLOG.task, BLOG.label, BLOG.site, BLOG.feed, short_posts_in_feed=True)


def test_피드가_짧은_글도_전문을_싣는_블로그는_짧은_글의_글_페이지를_열지_않는다(store, example_host):
    # Marginal Revolution 꼴 — 짧은 글 8편이 글 페이지를 두 번씩 열고 얻은 것이 없었음(2026-11-20 저장된 글로 확인).
    routes = {BLOG.feed: _feed(_item(1, content="A two-sentence post. It is complete in the feed."))}
    routes["https://blog.example.com/2026/11/post-1/?utm_source=rss"] = _page(1)
    fetch = FakeFetch(routes)

    detail = info_blogs.collect(FULL_FEED_BLOG, fetch=fetch, now=NOW)

    assert fetch.pages() == []
    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert row["body_status"] == "partial" and row["body"].startswith("A two-sentence post"), "짧은 글은 지금처럼 피드 글을 partial로"
    assert row["meta"].get("pageTries") is None
    assert "밀린 글" not in detail, "열 글이 아니라 밀린 글로 세지 않습니다"


def test_피드가_짧은_글도_전문을_싣는_블로그도_피드_글이_비면_글_페이지를_연다(store, example_host):
    routes = {BLOG.feed: _feed(_item(1, content=None, summary=""))}
    routes["https://blog.example.com/2026/11/post-1/?utm_source=rss"] = _page(1)
    fetch = FakeFetch(routes)

    info_blogs.collect(FULL_FEED_BLOG, fetch=fetch, now=NOW)

    assert fetch.pages() == ["https://blog.example.com/2026/11/post-1/?utm_source=rss"]
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))["body_status"] == "full"


def test_기본_블로그는_짧은_글이면_지금처럼_글_페이지를_연다(store, example_host):
    routes = {BLOG.feed: _feed(_item(1, content="A two-sentence post. It is complete in the feed."))}
    routes["https://blog.example.com/2026/11/post-1/?utm_source=rss"] = _page(1)
    fetch = FakeFetch(routes)

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert fetch.pages() == ["https://blog.example.com/2026/11/post-1/?utm_source=rss"]


def test_짧은_글도_전문을_싣는_블로그는_세_곳이다():
    assert {b.key for b in info_blogs.BLOGS if b.short_posts_in_feed} == {
        "blog.marginalrevolution", "blog.econbrowser", "blog.humbledollar"}, "글 페이지에 본문을 기대는 Wolf Street 등은 켜지 않습니다"


def test_QA388_피드_항목의_링크가_그_블로그의_호스트가_아니면_글_페이지를_열지_않는다(store, example_host):
    """
    피드 항목의 링크가 정책 표의 **다른** 호스트(KRX 등)를 가리켜도 글 페이지로 열면, 그 호스트의 세션 쿠키가 붙은 요청이 나가고
    응답이 이 블로그의 글로 저장됩니다. 글 페이지는 그 블로그 자신의 호스트(피드·사이트 주소의 호스트)일 때만 엽니다.
    """
    other = "https://data.krx.co.kr/contents/MDC/MAIN/main/index.cmd"
    assert "data.krx.co.kr" in policy.POLICIES
    when = format_datetime(NOW)
    foreign = (f"<item><title>Elsewhere</title><link>{other}</link><pubDate>{when}</pubDate>"
               f"<description><![CDATA[Short teaser.]]></description></item>")
    fetch = FakeFetch({BLOG.feed: _feed(foreign, _item(2, content=None)),
                       "https://blog.example.com/2026/11/post-2/?utm_source=rss": _page(2)})

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert fetch.pages() == ["https://blog.example.com/2026/11/post-2/?utm_source=rss"]
    row = store.info_item(info_text.item_id(other))
    assert row["body_status"] == "partial" and row["meta"] == {}, "열지 않은 글은 피드 요약으로 두고 시도 횟수도 세지 않습니다"


def test_본문을_받은_글은_다시_받지_않고_못_받은_글은_두_번까지만_연다(store, example_host):
    routes = {BLOG.feed: _feed(_item(1, content=None), _item(2, content=None))}
    routes["https://blog.example.com/2026/11/post-1/?utm_source=rss"] = _page(1)
    fetch = FakeFetch(routes)          # post-2의 페이지는 404

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    opened = fetch.pages()
    assert opened.count("https://blog.example.com/2026/11/post-1/?utm_source=rss") == 1
    assert opened.count("https://blog.example.com/2026/11/post-2/?utm_source=rss") == info_blogs.PAGE_TRIES_PER_ITEM


def test_30일보다_오래된_글은_넣지_않는다(store, example_host):
    fetch = FakeFetch({BLOG.feed: _feed(_item(1), _item(2, days_ago=45))})

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-2/")) is None


# ==============================================================================
# 4. 304·형식 바뀜
# ==============================================================================
def test_QA394_하루_넘게_미래인_작성_시각은_저장하지_않는다(store, example_host):
    fetch = FakeFetch({BLOG.feed: _feed(_item(1, days_ago=-30), _item(2, days_ago=-0.5), _item(3, days_ago=1))})

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    far = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert far is not None and far["published_at"] is None, "받은 시각으로 정렬되게 비워 둡니다(없는 시각을 지어내지 않음)"
    near = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-2/"))
    assert near["published_at"] == NOW + timedelta(hours=12), "하루 안의 차이(시간대·시계 차이)는 그대로 둡니다"
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-3/"))["published_at"] == NOW - timedelta(days=1)


def test_바뀐_것이_없으면_304로_끝나고_다음_요청에_검증값을_보낸다(store, example_host):
    fetch = FakeFetch({BLOG.feed: _feed(_item(1))})
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    fetch.routes[BLOG.feed] = 304

    detail = info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert "304" in detail
    assert fetch.calls[-1][1] == {"If-None-Match": '"v1"'}


def test_QA393_밀린_글이_있으면_검증값을_기억하지_않아_다음_실행이_이어_받는다(store, example_host):
    items = [_item(n, days_ago=n * 0.1, content=None) for n in range(1, 9)]          # 본문이 피드에 없는 글 8편 — 실행당 6편까지만 엶
    routes = {BLOG.feed: _feed(*items)}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _page(n) for n in range(1, 9)})
    fetch = FakeFetch(routes)

    first = info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    assert "밀린 글 2" in first
    fetch.calls.clear()
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert fetch.calls[0] == (BLOG.feed, None), "밀린 글이 있는 동안은 조건 없는 요청(If-None-Match 없음)"
    assert len(fetch.pages()) == 2, "못 연 두 편을 이어서 엽니다"
    left = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-8/"))
    assert left["body_status"] == "full"

    fetch.calls.clear()
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    assert fetch.calls == [(BLOG.feed, {"If-None-Match": '"v1"'})], "밀린 글이 없어지면 다시 조건부 요청"


def test_QA393_저장이_실패하면_검증값을_기억하지_않는다(store, example_host, monkeypatch):
    fetch = FakeFetch({BLOG.feed: _feed(_item(1))})
    real = store.upsert_info_items
    monkeypatch.setattr(store, "upsert_info_items", lambda items, **_: (_ for _ in ()).throw(RuntimeError("DB 끊김")))
    with pytest.raises(RuntimeError):
        info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    monkeypatch.setattr(store, "upsert_info_items", real)

    routes_304 = FakeFetch({BLOG.feed: _feed(_item(1))})
    info_blogs.collect(BLOG, fetch=routes_304, now=NOW)

    assert routes_304.calls == [(BLOG.feed, None)], "저장하지 못한 피드의 검증값으로 다음 실행을 304로 끝내지 않습니다"
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))["body_status"] == "full"


def test_QA393_글_페이지를_보내지_못하면_시도_횟수를_세지_않는다(store, example_host):
    routes = {BLOG.feed: _feed(_item(1, content=None)),
              "https://blog.example.com/2026/11/post-1/?utm_source=rss": ladder.FetchSkipped("blog.example.com 오늘 요청 예산을 다 씀")}
    fetch = FakeFetch(routes)

    for _ in range(3):
        info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert row["meta"].get("pageTries") is None, "보내지 않은 요청은 그 글의 시도가 아닙니다"
    assert len(fetch.pages()) == 3, "예산이 돌아오면 다시 열 수 있게 남겨 둡니다(실제 요청은 나가지 않음)"

    routes["https://blog.example.com/2026/11/post-1/?utm_source=rss"] = _page(1)
    info_blogs.collect(BLOG, fetch=fetch, now=NOW)
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))["body_status"] == "full"


def test_QA393_실행의_마지막_자리에서_받지_못한_글도_시도로_센다(store, example_host, monkeypatch):
    monkeypatch.setattr(info_blogs, "PAGE_FETCHES_PER_RUN", 1)
    fetch = FakeFetch({BLOG.feed: _feed(_item(1, content=None))})          # 글 페이지는 404

    info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert row["meta"]["pageTries"] == 1, "404는 보낸 요청입니다"


def test_QA393_글_하나의_페이지_처리_예외는_그_글만_일부로_둔다(store, example_host, monkeypatch):
    routes = {BLOG.feed: _feed(_item(1, content=None), _item(2, days_ago=0.5, content=None))}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _page(n) for n in (1, 2)})
    real = info_text.read_article

    def breaks_on_first(markup):
        if "Post 1" in markup:
            raise ValueError("본문 고르기 실패")
        return real(markup)

    monkeypatch.setattr(info_text, "read_article", breaks_on_first)

    info_blogs.collect(BLOG, fetch=FakeFetch(routes), now=NOW)

    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))["body_status"] == "partial"
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-2/"))["body_status"] == "full"


def test_피드가_HTML이면_형식_바뀜(store, example_host):
    fetch = FakeFetch({BLOG.feed: b"<html><body><h1>Our new site</h1></body></html>"})

    with pytest.raises(ShapeError, match="피드에서 글을 읽지 못함"):
        info_blogs.collect(BLOG, fetch=fetch, now=NOW)


# ==============================================================================
# 4-2. 글 페이지에 본문을 기대는 블로그의 페이지 구조가 바뀜 (QA-391)
# ==============================================================================
def _page_tried(n: int, *, days_ago: float, status: str, got: bool = True, old_meta: bool = False) -> dict:
    """
    전에 글 페이지를 열어 본 글 한 행(저장본) — status full이면 그 페이지에서 본문을 받은 글. got이 거짓이면 글 페이지를 받지 못한 글(404·5xx).
    받았지만 본문을 얻지 못한 글은 글 페이지의 본문 자리에서 얻은 글자가 0(pageChars — 자리를 못 찾음)이고 피드 글은 요약(feedChars)입니다.
    old_meta면 그 두 칸이 없던 때(QA-391 후속 전)의 행입니다.
    """
    url = f"https://blog.example.com/2026/11/old-{n}/"
    meta = {"pageTries": 1 if status == "full" else 2}
    if got:
        meta["pageGot"] = True
        if not old_meta:
            meta.update(pageChars=len(LONG) if status == "full" else 0, feedChars=len("Short teaser."))
    return {"id": info_text.item_id(url), "source": BLOG.key, "kind": "article", "url": url, "title": f"Old {n}",
            "published_at": NOW - timedelta(days=days_ago), "body": LONG if status == "full" else "Short teaser.",
            "body_status": status, "fetch_tier": "impersonate", "meta": meta}


def _run_blog_task(monkeypatch, routes: dict[str, "bytes | int"], blog: info_blogs.Blog = BLOG) -> str:
    """블로그 태스크를 실제 받기 계층 + 가짜 계층 1 전송으로 한 번 돌립니다(글의 나이는 NOW 기준으로 고정) → detail."""
    class Frozen(datetime):
        @classmethod
        def now(cls, tz=None):
            return NOW

    def send(method, url, *, host, headers, params, data):
        body = routes.get(url, 404)
        if isinstance(body, int):
            return Reply(status=body, headers={"content-type": "text/html"}, body=b"", final_url=url)
        kind = "application/rss+xml; charset=utf-8" if url == BLOG.feed else "text/html; charset=utf-8"
        return Reply(status=200, headers={"content-type": kind}, body=body, final_url=url)

    monkeypatch.setattr(info_blogs, "datetime", Frozen)
    monkeypatch.setattr(pacing, "_sleep", lambda seconds: None)
    monkeypatch.setitem(ladder._SENDERS, policy.TIER_IMPERSONATE, (send, lambda: True))
    state.set_due_at(blog.task, state._utcnow() - timedelta(minutes=1))
    return info_tasks.blog_task(blog)()


EMPTY_PAGE = b"<html><body><div id='app'></div><p>short</p></body></html>"      # 본문을 고를 수 없는 페이지(구조가 바뀐 모양)


def test_QA391_글_페이지에서_본문을_받던_블로그의_최근_추출이_모두_비면_형식_바뀜(store, example_host, monkeypatch):
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full"),          # 전에는 글 페이지에서 본문을 받았음
                             _page_tried(2, days_ago=2, status="partial"), _page_tried(3, days_ago=1, status="partial")])
    routes = {BLOG.feed: _feed(_item(4, content=None)),
              "https://blog.example.com/2026/11/post-4/?utm_source=rss": EMPTY_PAGE}

    detail = _run_blog_task(monkeypatch, routes)

    row = store.source_state(BLOG.task)
    assert row["status"] == "format" and "글 페이지" in row["reason"], "실행은 성공이지만 출처 상태는 '형식 바뀜'"
    assert "일부 형식 다름" in detail
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-4/"))["body_status"] == "partial", "받은 것은 저장"


def test_QA391_글_페이지를_받지_못한_글은_형식_바뀜_판정에서_뺀다(store, example_host, monkeypatch):
    # 글 페이지가 한동안 404·5xx였던 블로그 — 본문 자리가 바뀐 것이 아니라 받지 못한 것입니다(추출해 볼 페이지가 없었음).
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full"),
                             _page_tried(2, days_ago=3, status="partial", got=False), _page_tried(3, days_ago=2, status="partial", got=False),
                             _page_tried(5, days_ago=1, status="partial", got=False)])
    routes = {BLOG.feed: _feed(_item(4, content=None))}                       # 새 글의 글 페이지도 404

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] != "format", "받지 못한 글 페이지는 구조 변경의 근거가 아닙니다"


def test_QA391_글_페이지에_기대는_블로그의_새_글_세_편이_모두_본문_자리를_못_찾으면_형식_바뀜(store, example_host, monkeypatch):
    # 피드가 요약만 주고 글 페이지에서 본문을 받던 블로그(wolfstreet 꼴)의 본문 자리가 사라짐 — 판정을 고친 뒤에도 그대로 잡아야 합니다.
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full")])
    routes = {BLOG.feed: _feed(*[_item(n, days_ago=n * 0.1, content=None) for n in (4, 5, 6)])}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": EMPTY_PAGE for n in (4, 5, 6)})

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "format"


SHORT_POST = "A two-sentence post that is short on purpose. It links to a paper and adds one line of comment, nothing more."


def _short_page(n: int, *, banner: bool = False, text: str = SHORT_POST) -> bytes:
    """짧은 글의 글 페이지 — 본문 자리(.entry-content)는 있고 글이 짧음. banner면 그 앞에 구독 완료 안내 상자(role=banner)가 있습니다."""
    pop = ("<section class='pop-up_banner' role='banner'><p>Thank-you! You've been successfully added to the Example "
           "email subscription list.</p></section>") if banner else ""
    return (f"<html><body><div class='page-content'><main class='site-main' role='main'>{pop}<article><header class='entry-header'>"
            f"<h1>Post {n}</h1></header><div class='entry-content'><p>{text}</p></div><footer class='entry-footer'>"
            "<article><p>A comment.</p></article></footer></article></main></div></body></html>").encode("utf-8")


def test_QA391_피드에_본문을_싣는_블로그의_짧은_글이_이어져도_형식_바뀜이_아니다(store, example_host, monkeypatch):
    # Marginal Revolution(2026-11-17~): 피드에 본문을 싣는 블로그의 짧은 글(한두 문장)은 글 페이지에서도 400자에 못 미칩니다.
    # 글 페이지에서 본문을 받은 적이 한 번이라도 있으면 짧은 글 세 편으로 '형식 바뀜'이 되던 거짓 경고.
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full")])
    routes = {BLOG.feed: _feed(*[_item(n, days_ago=n * 0.1, content=SHORT_POST) for n in (4, 5, 6)])}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _short_page(n) for n in (4, 5, 6)})

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "ok"
    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-4/"))
    assert row["body_status"] == "partial" and row["body"].startswith("A two-sentence post"), "못 고른 글을 본문으로 저장하지 않습니다"


def test_QA391_본문_자리_칸이_없던_옛_행은_형식_바뀜_판정에서_뺀다(store, example_host, monkeypatch):
    # 배포 때의 Marginal Revolution — 글 페이지 full 뒤에 옛 행(짧은 글인지 자리를 못 찾은 것인지 모름) 세 편. 배포 뒤 다음 실행에서 풀려야 합니다.
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full", old_meta=True)]
                            + [_page_tried(n, days_ago=3 - n * 0.1, status="partial", old_meta=True) for n in (2, 3, 5)])
    routes = {BLOG.feed: _feed(_item(4))}                                     # 새 글은 피드 본문

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "ok"


def test_QA391_글_페이지의_구독_안내_상자는_본문에_섞이지_않는다():
    # 본문 자리의 글은 400자에 못 미치고, 안내 상자를 더하면 넘는 길이(실제 페이지의 비율 — 본문 약 280자 + 안내 약 90자).
    page = _short_page(1, banner=True, text=" ".join([SHORT_POST] * 3)).decode()

    text = info_text.extract_article(page)

    assert "successfully added" not in text
    assert text == "", "짧은 글은 본문 기준(400자)에 못 미칩니다 — 안내 상자로 400자를 넘겨 본문이 되면 안 됩니다"


@pytest.mark.parametrize("hidden", ["<div hidden>", "<div aria-hidden='true'>", "<div style='display: none'>"],
                         ids=["hidden", "aria_hidden", "display_none"])
def test_QA391_화면에_보이지_않는_요소는_본문에서_뺀다(hidden):
    page = (f"<html><body><article><div class='entry-content'>{hidden}<p>Subscribed! Hidden notice text.</p></div>"
            f"<p>{LONG}</p></div></article></body></html>")

    text = info_text.extract_article(page)

    assert text.startswith("The quick analysis") and "Hidden notice" not in text


def test_QA393_닫힌_호스트라_보내지_않은_글_페이지는_시도로_세지_않는다(store, example_host):
    shut = state.Closed(host="blog.example.com", reason="HTTP 403", until=NOW + timedelta(hours=1), given_up=False)
    routes = {BLOG.feed: _feed(_item(1, content=None)),
              "https://blog.example.com/2026/11/post-1/?utm_source=rss": ladder.FetchRejected(shut, sent=False)}

    with pytest.raises(ladder.FetchRejected):
        info_blogs.collect(BLOG, fetch=FakeFetch(routes), now=NOW)

    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))
    assert row["meta"].get("pageTries") is None, "이미 닫힌 호스트로는 요청이 나가지 않았습니다"


def test_QA391_글_페이지에서_본문을_받은_적이_없는_블로그는_짧은_글로_본다(store, example_host, monkeypatch):
    # 피드에 본문을 싣는 블로그의 짧은 글은 글 페이지에서도 본문 기준(400자)에 못 미칩니다 — 구조가 바뀐 것이 아닙니다.
    store.upsert_info_items([_page_tried(2, days_ago=3, status="partial"), _page_tried(3, days_ago=2, status="partial"),
                             _page_tried(5, days_ago=1, status="partial")])
    routes = {BLOG.feed: _feed(_item(4, content=None)),
              "https://blog.example.com/2026/11/post-4/?utm_source=rss": EMPTY_PAGE}

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "ok"


def test_QA391_최근_글_가운데_하나라도_글_페이지에서_본문을_받으면_정상(store, example_host, monkeypatch):
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full"),
                             _page_tried(2, days_ago=2, status="partial"), _page_tried(3, days_ago=1, status="partial")])
    routes = {BLOG.feed: _feed(_item(4, content=None)),
              "https://blog.example.com/2026/11/post-4/?utm_source=rss": _page(4)}

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "ok"


def _wordless_item(n: int, *, days_ago: float) -> str:
    """영상만 올린 글의 피드 항목 — 피드에는 영상이 실리지 않아 빈 문단과 워드프레스 꼬리 줄만 남습니다(글자 0)."""
    return _item(n, days_ago=days_ago, content="", summary="<p>The post X appeared first on Example.</p>")


def _video_page(n: int) -> bytes:
    """영상만 올린 글의 글 페이지 — 본문 자리(.entry-content)는 그대로 있고 그 안에 영상 하나뿐입니다(글자 0)."""
    return (f"<html><body><main class='site-main' role='main'><article><header class='entry-header'><h1>Post {n}</h1></header>"
            "<div class='entry-content'><p><iframe src='https://video.example.com/embed/1'></iframe></p></div>"
            "</article></main></body></html>").encode("utf-8")


@pytest.mark.parametrize("blog", [FULL_FEED_BLOG, BLOG], ids=["full_feed", "page_reliant"])
def test_QA1160_영상만_올린_글이_이어져도_형식_바뀜이_아니다(store, example_host, monkeypatch, blog):
    # Marginal Revolution(2026-12-25): 글 페이지의 본문 자리는 그대로인데, 글자가 없는 글 세 편이 모여 '형식 바뀜'이 됐습니다.
    # 앞의 저장본은 그때와 같은 모양입니다 — 글 페이지에서 본문을 받은 옛 행 하나와 짧은 글의 옛 행 둘(본문 자리 칸이 없던 때).
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full", old_meta=True),
                             _page_tried(2, days_ago=5, status="partial", old_meta=True),
                             _page_tried(3, days_ago=4, status="partial", old_meta=True)])
    routes = {BLOG.feed: _feed(*[_wordless_item(n, days_ago=n * 0.1) for n in (4, 5, 6)])}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _video_page(n) for n in (4, 5, 6)})

    # 한 글을 두 번까지 여니, 세 번째 실행은 저장된 글로만 판정합니다(이미 저장된 글이 풀리는지 — 배포 뒤 첫 실행과 같은 모양).
    for _ in range(3):
        _run_blog_task(monkeypatch, routes, blog)
        assert store.source_state(BLOG.task)["status"] == "ok"

    row = store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-4/"))
    assert row["body_status"] == "none" and row["body"] is None, "없는 본문을 지어내지 않습니다"
    assert {k: row["meta"][k] for k in ("feedChars", "pageChars", "pageTries")} == {"feedChars": 0, "pageChars": 0, "pageTries": 2}


def test_QA1160_영상만_올린_글이_사이에_끼어도_본문_자리가_바뀐_것은_잡는다(store, example_host, monkeypatch):
    # 글자가 없는 글은 '자리가 그대로'라는 근거도 아닙니다 — 건너뛰고, 피드에 글이 있는 최근 세 편으로 판정합니다.
    store.upsert_info_items([_page_tried(1, days_ago=6, status="full")])
    routes = {BLOG.feed: _feed(_wordless_item(4, days_ago=0.1), _item(5, days_ago=0.2, content=None),
                               _wordless_item(6, days_ago=0.3), _item(7, days_ago=0.4, content=None),
                               _item(8, days_ago=0.5, content=None))}
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": _video_page(n) for n in (4, 6)})
    routes.update({f"https://blog.example.com/2026/11/post-{n}/?utm_source=rss": EMPTY_PAGE for n in (5, 7, 8)})

    _run_blog_task(monkeypatch, routes)

    assert store.source_state(BLOG.task)["status"] == "format"


@pytest.mark.parametrize("status,feed,page,outcome", [
    ("none", 0, 0, None),             # 영상·그림만 올린 글
    ("partial", 0, 40, None),         # 피드가 비어 견줄 것이 없음 — 글 페이지의 40자가 본문 자리의 글인지 알 수 없습니다
    ("partial", 13, 0, "missed"),
    ("partial", 100, 49, "missed"),
    ("partial", 100, 50, "short"),
    ("partial", None, None, None),    # 두 칸이 없던 옛 행
    ("full", 0, 2000, "full"),        # 피드가 비어도 글 페이지에서 본문을 받았으면 자리를 찾은 것이 분명합니다
    ("full", None, None, "full"),     # 두 칸이 없던 옛 행도 같습니다
])
def test_QA1160_본문_자리는_피드_글과_견줄_수_있을_때만_판정한다(status, feed, page, outcome):
    assert info_blogs._page_outcome({"body_status": status, "feed_chars": feed, "page_chars": page}) == outcome


# ==============================================================================
# 5. 거부
# ==============================================================================
def test_QA387_받은_본문이_파일_경로_모양이어도_그_파일을_열지_않는다(tmp_path):
    """
    feedparser는 ``read``가 없는 입력을 먼저 파일 이름으로 열어 보고 실패할 때만 데이터로 봅니다. 출처가 본문으로 경로를 주면
    (``/dev/zero`` 같은 끝없는 파일이면 수집기가 메모리 부족으로 죽음) 그 파일을 읽으면 안 됩니다 — 받은 바이트는 데이터로만 읽습니다.
    """
    path = tmp_path / "feed.xml"
    path.write_bytes(_feed(_item(1)))

    with pytest.raises(ShapeError):
        info_blogs.parse_feed(str(path).encode("utf-8"))


def test_QA_1112_블로그의_제목과_요약은_받은_글자_그대로다():
    """
    블로그의 제목·요약은 미국 결정 패킷의 수집 글 섹션(11c_reading)에 실립니다. 뉴스 요약의 엔티티를 풀면서(info_text.summary_to_text)
    이쪽 글자까지 바뀌면 실험 조건이 바뀝니다 — 태그가 없는 요약의 '&amp;'는 지금처럼 남습니다(고치려면 따로 정할 일).
    """
    item = _item(1, content=None, summary="S&P 500 rose").replace("<title>Post 1</title>", "<title><![CDATA[S&amp;P up]]></title>")
    entry = info_blogs.parse_feed(_feed(item))[0]
    assert entry["title"] == "S&amp;P up" and entry["text"] == "S&amp;P 500 rose"
    assert info_text.html_to_text("S&amp;P 500 rose") == "S&amp;P 500 rose"


def test_글_페이지가_거부되면_받은_글은_넣고_거부를_올린다(store, example_host):
    closed = state.Closed("blog.example.com", "HTTP 403(계층 impersonate)", NOW + timedelta(hours=1), False)
    routes = {BLOG.feed: _feed(_item(1), _item(2, content=None), _item(3, content=None))}
    routes["https://blog.example.com/2026/11/post-2/?utm_source=rss"] = ladder.FetchRejected(closed)
    fetch = FakeFetch(routes)

    with pytest.raises(ladder.FetchRejected):
        info_blogs.collect(BLOG, fetch=fetch, now=NOW)

    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-1/"))["body_status"] == "full"
    assert store.info_item(info_text.item_id("https://blog.example.com/2026/11/post-3/"))["body_status"] == "partial"
    assert len(fetch.pages()) == 1, "거부된 뒤에는 그 실행에서 페이지를 더 열지 않습니다"


def test_피드는_통과하고_글_페이지만_막히는_블로그는_두_번째_실행부터_첫_거부가_아니다(store, example_host, monkeypatch):
    """피드가 통과할 때마다 호스트의 연속 거부가 0이 되어, 그것만 보면 실행마다 '첫 거부'라 끊김 알림이 영영 가지 않습니다(ADR 0035 덧붙임 2026-12-27)."""
    routes = {BLOG.feed: _feed(_item(1, content=None)), "https://blog.example.com/2026/11/post-1/?utm_source=rss": 403}
    reasons = []
    for _ in range(2):
        with pytest.raises(ladder.FetchRejected):
            _run_blog_task(monkeypatch, routes)
        reasons.append(store.source_state(BLOG.task)["reason"])
        assert store.fetch_host("blog.example.com")["fail_level"] == 1
        store.save_fetch_host("blog.example.com", blocked_until=state._utcnow() - timedelta(minutes=1))

    assert state.FIRST_REJECTION in reasons[0]
    assert state.FIRST_REJECTION not in reasons[1] and state.REPEATED_REJECTION in reasons[1]


# ==============================================================================
# 글자 다루기
# ==============================================================================
@pytest.mark.parametrize("left,right", [
    ("https://www.example.com/a/b/?utm_source=x&id=3#c", "http://example.com/a/b?id=3"),
    ("https://example.com/p?fbclid=1", "https://EXAMPLE.com/p"),
])
def test_같은_글의_주소는_같은_id(left, right):
    assert info_text.item_id(left) == info_text.item_id(right)


def test_다른_인자는_다른_글():
    assert info_text.item_id("https://example.com/p?id=1") != info_text.item_id("https://example.com/p?id=2")


def test_본문_고르기는_내비게이션과_꼬리말을_버린다():
    text = info_text.extract_article(_page(3).decode())

    assert "Second paragraph of post 3" in text and "menu" not in text and "foot" not in text


def test_본문을_못_고르면_빈_글이다():
    assert info_text.extract_article("<html><body><p>short</p></body></html>") == ""


# ==============================================================================
# 6. 정책 표·등록
# ==============================================================================
def test_모든_출처_호스트는_정책_표에_있고_브라우저_계층으로_올라갈_수_있다():
    from app.services import info_naver, info_waedge

    hosts = {http.host_of(blog.feed) for blog in info_blogs.BLOGS} | {http.host_of(blog.site) for blog in info_blogs.BLOGS}
    hosts |= {http.host_of(info_waedge.BRIEF_URL), http.host_of(info_naver.API)}
    hosts -= {"theirrelevantinvestor.com"}
    for host in hosts:
        rules = policy.policy_for(host)
        assert rules.daily_budget > 0
        assert policy.TIER_BROWSER in rules.tiers, host


def test_정보_수집_태스크는_모두_polite이고_이름이_겹치지_않는다():
    names = [task.name for task in registry.ALL_TASKS if task.name.startswith("info_")]

    assert len(names) == len(set(names)) == len(info_blogs.BLOGS) + 6
    assert all(registry.TASKS_BY_NAME[name].speed == "polite" for name in names)
