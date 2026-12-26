"""
app/services/info_blogs.py
정보 수집(ADR 0035) — 해외 투자·경제 블로그 14곳의 RSS·Atom.

[받는 순서]
  1. 피드 하나(조건부 요청 — 지난번 ETag·Last-Modified를 보내 304면 '새 글 없음'으로 끝). 검증값은 저장이 끝나고 밀린 글(본문을 얻지
     못했고 글 페이지를 다시 열어 볼 글)이 없을 때만 기억합니다 — 밀린 글이 있는 동안은 조건 없이 받습니다.
  2. 새 글(정규화한 주소의 id로 이미 받은 글은 건너뜀, 30일보다 오래된 글은 넣지 않음)마다
     - 피드에 본문이 있으면(글자 400자 이상) 그 본문을 씁니다 — 같은 글을 다시 열지 않는 것이 출처 부하가 가장 적습니다.
     - 피드에 본문이 없거나 짧으면, 최근 7일 글만 글 페이지를 열어 본문을 고릅니다(실행 한 번에 최대 PAGE_FETCHES_PER_RUN건, 한 글에 두 번까지).
       피드가 짧은 글도 전문을 싣는 블로그(Blog.short_posts_in_feed)는 피드 글이 비었을 때만 엽니다.
  3. info_items에 넣거나 채웁니다(본문은 더 나은 판정일 때만 덮음 — store.upsert_info_items).

[실패 규칙]
  - 피드에서 글을 하나도 읽지 못하면 '형식 바뀜'(:class:`info_text.ShapeError` — 태스크가 polite.ShapeChanged로 바꿈). 피드 주소가 HTML을 주게
    바뀐 경우 등. 저장된 글은 그대로입니다.
  - 글 페이지가 거부되면 그때까지 받은 것은 넣고 거부를 그대로 올립니다(그 호스트가 닫힘 — 출처 상태 '차단').
  - 글 페이지가 404·5xx면 그 글만 피드 요약('partial')으로 둡니다.
"""
from __future__ import annotations

import io
import logging
import threading
from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
from typing import Callable

import feedparser

from .. import http, store
from ..fetch import ladder, policy
from . import info_text
from .info_text import ShapeError

logger = logging.getLogger(__name__)

# 넣는 글의 나이 상한(일). 첫 실행에 Liberty Street처럼 100건짜리 피드를 통째로 넣지 않게.
MAX_AGE_DAYS = 30
# 글 페이지를 열어 볼 만큼 새로운 글(일).
PAGE_MAX_AGE_DAYS = 7
# 한 번 실행에서 여는 글 페이지 수의 상한과, 한 글에 페이지를 여는 횟수의 상한(404 등으로 계속 실패하는 글을 매번 다시 열지 않게).
PAGE_FETCHES_PER_RUN = 6
PAGE_TRIES_PER_ITEM = 2
# 피드의 글이 이만큼은 돼야 본문으로 봅니다(Blogger처럼 요약 칸에 본문 전체를 싣는 피드도 같은 기준).
FEED_BODY_MIN_CHARS = info_text.MIN_BODY_CHARS
# 글 페이지의 본문 자리가 바뀌었는지 볼 때(QA-391) — 글 페이지를 받은 최근 글 이만큼이 모두 본문 자리를 못 찾았고, 그보다 앞의 글(이 범위
# 안)에는 글 페이지에서 본문을 받은 것이 있으면 '형식 바뀜'으로 봅니다. '본문 자리를 못 찾음'은 글 페이지의 본문 자리에서 얻은 글이 피드 글의
# PAGE_MISSED_RATIO에도 못 미칠 때입니다(빈 글 포함). 자리에서 피드 글만큼은 얻었으면 400자에 못 미쳐도 짧은 글일 뿐 자리는 그대로입니다
# (QA-391 후속 — 피드에 본문을 싣는 Marginal Revolution의 한두 문장짜리 글이 이어져 '형식 바뀜'이 됐던 거짓 경고, 2026-11-17). 피드에 글자가
# 없으면 견줄 것이 없어 건너뜁니다(QA-1160 — 같은 블로그의 글자 없는 글 세 편이 모여 '형식 바뀜'이 됐던 거짓 경고, 2026-12-25).
PAGE_ISSUE_RECENT = 3
PAGE_ISSUE_LOOKBACK = 12
PAGE_MISSED_RATIO = 0.5


@dataclass(frozen=True)
class Blog:
    """
    블로그 하나 — 출처 키(info_items.source), 태스크 이름, 화면 이름, 사이트 주소(출처 링크), 피드 주소, 다음 실행까지의 간격(분, 하한·상한),
    피드가 짧은 글도 전문을 싣는가(short_posts_in_feed — 켜면 피드 글이 있는 한 400자에 못 미쳐도 글 페이지를 열지 않음).
    """

    key: str
    task: str
    label: str
    site: str
    feed: str
    minutes: tuple[int, int] = (180, 480)
    short_posts_in_feed: bool = False


BLOGS: tuple[Blog, ...] = (
    Blog("blog.wolfstreet", "info_blog_wolfstreet", "Wolf Street", "https://wolfstreet.com/", "https://wolfstreet.com/feed/"),
    Blog("blog.abnormalreturns", "info_blog_abnormalreturns", "Abnormal Returns", "https://abnormalreturns.com/",
         "https://abnormalreturns.com/feed/"),
    Blog("blog.awealthofcommonsense", "info_blog_awealthofcommonsense", "A Wealth of Common Sense",
         "https://awealthofcommonsense.com/", "https://awealthofcommonsense.com/feed/"),
    # 피드가 짧은 글도 전문을 싣는 곳(2026-11-20 저장된 글로 확인 — 짧은 글의 글 페이지에서 더 얻은 본문이 없었음): Marginal Revolution·
    # Econbrowser(글 페이지에서는 댓글을 본문으로 고름)·HumbleDollar. 글 페이지를 열지 않습니다(출처 부하와 4 GB 서버의 브라우저 기동을 줄임).
    Blog("blog.marginalrevolution", "info_blog_marginalrevolution", "Marginal Revolution", "https://marginalrevolution.com/",
         "https://marginalrevolution.com/feed", short_posts_in_feed=True),
    Blog("blog.ritholtz", "info_blog_ritholtz", "The Big Picture (Ritholtz)", "https://ritholtz.com/", "https://ritholtz.com/feed/"),
    Blog("blog.calculatedrisk", "info_blog_calculatedrisk", "Calculated Risk", "https://calculatedrisk.substack.com/",
         "https://calculatedrisk.substack.com/feed"),
    # 피드가 100건·약 3 MB라 간격을 길게 둡니다(글은 한 주에 몇 편).
    Blog("blog.libertystreet", "info_blog_libertystreet", "Liberty Street Economics (NY Fed)",
         "https://libertystreeteconomics.newyorkfed.org/", "https://libertystreeteconomics.newyorkfed.org/feed/",
         (360, 900)),
    Blog("blog.klement", "info_blog_klement", "Klement on Investing", "https://klementoninvesting.substack.com/",
         "https://klementoninvesting.substack.com/feed"),
    Blog("blog.econbrowser", "info_blog_econbrowser", "Econbrowser", "https://econbrowser.com/", "https://econbrowser.com/feed",
         short_posts_in_feed=True),
    Blog("blog.conversableeconomist", "info_blog_conversableeconomist", "Conversable Economist",
         "https://conversableeconomist.com/", "https://conversableeconomist.com/feed/"),
    Blog("blog.alphaarchitect", "info_blog_alphaarchitect", "Alpha Architect", "https://alphaarchitect.com/",
         "https://alphaarchitect.com/feed/"),
    Blog("blog.humbledollar", "info_blog_humbledollar", "HumbleDollar", "https://humbledollar.com/", "https://humbledollar.com/feed/",
         short_posts_in_feed=True),
    # Blogger 피드(약 1.3 MB) — 요약 칸에 본문 전체가 옵니다. 글이 드물어 간격을 길게 둡니다.
    Blog("blog.damodaran", "info_blog_damodaran", "Musings on Markets (Damodaran)", "https://aswathdamodaran.blogspot.com/",
         "https://aswathdamodaran.blogspot.com/feeds/posts/default?alt=rss", (360, 900)),
    # 사이트의 /feed/는 HTML이고 실제 피드는 Beehiiv에 있습니다(사이트 머리의 rel=alternate가 가리키는 곳).
    Blog("blog.irrelevantinvestor", "info_blog_irrelevantinvestor", "The Irrelevant Investor",
         "https://www.theirrelevantinvestor.com/", "https://rss.beehiiv.com/feeds/BJES4OT2HF.xml"),
)
BLOG_BY_TASK = {blog.task: blog for blog in BLOGS}


def _bare_host(url: str) -> str:
    host = http.host_of(url)
    return host[4:] if host.startswith("www.") else host


# 원문 주소의 호스트 → 블로그(waedge 해외 블로그 목록의 원문 주소를 출처에 묶을 때).
BLOG_BY_HOST = {_bare_host(blog.site): blog for blog in BLOGS}

_validators_lock = threading.Lock()
_validators: dict[str, dict[str, str]] = {}      # 피드 주소 → 조건부 요청 머리글(이 프로세스 안 — 재기동하면 한 번 통째로 받음)

Fetch = Callable[..., ladder.Fetched]


def blog_for_url(url: str) -> Blog | None:
    return BLOG_BY_HOST.get(_bare_host(url))


def _conditional(feed: str) -> dict[str, str]:
    with _validators_lock:
        return dict(_validators.get(feed, {}))


def _forget(feed: str) -> None:
    """그 피드의 조건부 요청 기록을 지웁니다 — 다음 요청은 조건 없이 통째로 받습니다."""
    with _validators_lock:
        _validators.pop(feed, None)


def _remember(feed: str, fetched: ladder.Fetched) -> None:
    headers = {}
    if fetched.headers.get("etag"):
        headers["If-None-Match"] = fetched.headers["etag"]
    if fetched.headers.get("last-modified"):
        headers["If-Modified-Since"] = fetched.headers["last-modified"]
    with _validators_lock:
        if headers:
            _validators[feed] = headers
        else:
            _validators.pop(feed, None)


def reset() -> None:
    """조건부 요청 기록을 비웁니다(시험 사이의 격리용)."""
    with _validators_lock:
        _validators.clear()


def _when(entry) -> datetime | None:
    parsed = entry.get("published_parsed") or entry.get("updated_parsed")
    if not parsed:
        return None
    try:
        return datetime(*parsed[:6], tzinfo=timezone.utc)
    except (TypeError, ValueError):
        return None


def _feed_text(entry) -> str:
    """피드가 실은 본문 — content(본문 칸)가 있으면 그것, 없으면 요약 칸(Blogger는 여기에 본문 전체)."""
    contents = entry.get("content") or []
    best = ""
    for content in contents:
        text = info_text.html_to_text(content.get("value") if isinstance(content, dict) else None)
        if len(text) > len(best):
            best = text
    summary = info_text.html_to_text(entry.get("summary"))
    return best if len(best) >= len(summary) else summary


def parse_feed(body: bytes) -> list[dict]:
    """
    피드 본문 → 글 [{url, title, author, published_at, text}]. 주소나 제목이 없는 항목은 뺍니다.

    :raises ShapeError: 글을 하나도 읽지 못함(피드가 아니거나 형식이 바뀜)
    """
    # BytesIO — bytes를 그대로 넘기면 feedparser가 먼저 파일 이름으로 열어 봅니다(본문이 경로 모양이면 그 파일을 읽음 — QA-387).
    # news.parse_feed·detail.news_from_google과 같은 가드입니다. 받은 바이트는 데이터로만 읽습니다.
    parsed = feedparser.parse(io.BytesIO(body))
    entries = []
    for entry in parsed.entries or []:
        link = (entry.get("link") or "").strip()
        title = info_text.html_to_text(entry.get("title")).strip()
        if not link.startswith(("http://", "https://")) or not title:
            continue
        entries.append({
            "url": link,
            "title": title[:500],
            "author": (entry.get("author") or "").strip()[:200] or None,
            "published_at": _when(entry),
            "text": _feed_text(entry),
        })
    if not entries:
        why = f"{type(parsed.bozo_exception).__name__}" if parsed.get("bozo") and parsed.get("bozo_exception") else "항목 0개"
        raise ShapeError(f"피드에서 글을 읽지 못함({why} — 피드 주소가 바뀌었거나 형식이 다름)")
    return entries


@dataclass(frozen=True)
class Collected:
    """블로그 하나를 받은 결과 — 실행 기록 한 줄과, 글 페이지의 본문 자리가 바뀐 것으로 보이면 그 사유(아니면 None)."""

    detail: str
    page_issue: str | None = None


def _page_outcome(row: dict) -> str | None:
    """
    글 페이지를 받은 글 하나의 결과 — 'full'(본문을 받음) · 'short'(본문 자리에서 피드 글만큼은 얻음 — 짧은 글) · 'missed'(본문 자리를
    못 찾음) · None(건너뜀). 본문을 받지 못한 글은 자리를 찾았는지를 피드 글과 견주어 정하므로, 견줄 수 없으면 건너뜁니다 — 본문 자리의 글자
    수를 남기지 않던 옛 행과, 피드에 글자가 없는 글(영상이나 그림만 올린 글 등 — QA-1160)입니다.
    """
    if row["body_status"] == "full":
        return "full"
    page, feed = row["page_chars"], row["feed_chars"]
    if page is None or not feed:
        return None
    return "missed" if page < PAGE_MISSED_RATIO * feed else "short"


def _page_issue(blog: Blog) -> str | None:
    """
    글 페이지에서 본문을 받던 블로그인데 최근에 글 페이지를 **받은** 글이 모두 본문 자리를 못 찾았으면 그 사유(QA-391) — 페이지 구조가 바뀌어
    추출이 빈 글이 되는 경우입니다. 글 페이지를 받지 못한 글(404·5xx)은 추출해 볼 페이지가 없었으므로 세지 않습니다('받지 못함'이지
    '형식 바뀜'이 아님). 짧은 글은 자리가 그대로라는 근거로 셉니다(QA-391 후속). 피드에 글자가 없고 글 페이지에서도 본문을 받지 못한 글은
    어느 쪽 근거도 아니라 건너뜁니다(QA-1160) — 그래서 피드 글이 비었을 때만 글 페이지를 여는 블로그(short_posts_in_feed)에서는 이 판정이
    나지 않습니다. 저장된 글만 봅니다(외부 호출 없음).
    """
    outcomes = [o for o in map(_page_outcome, store.info_page_outcomes(blog.key, PAGE_ISSUE_LOOKBACK)) if o is not None]
    recent, earlier = outcomes[:PAGE_ISSUE_RECENT], outcomes[PAGE_ISSUE_RECENT:]
    if len(recent) < PAGE_ISSUE_RECENT or any(outcome != "missed" for outcome in recent):
        return None
    if "full" not in earlier:
        return None
    return (f"{blog.label} 글 페이지에서 본문을 고르지 못함(최근에 글 페이지를 받은 글 {PAGE_ISSUE_RECENT}편 모두 — "
            "글 페이지의 본문 자리가 바뀐 경우)")


def collect(blog: Blog, *, fetch: Fetch = ladder.fetch, now: datetime | None = None) -> str:
    """
    블로그 하나를 받습니다 → 실행 기록 한 줄(:func:`collect_report`의 ``detail``).

    :raises ShapeError: 피드에서 글을 읽지 못함
    :raises ladder.FetchRejected: 피드나 글 페이지가 거부됨(받은 글은 넣은 뒤)
    :raises ladder.FetchSkipped: 피드를 보내지 못함(예산·시간)
    :raises ladder.FetchFailed: 피드를 받지 못함(404·5xx)
    """
    return collect_report(blog, fetch=fetch, now=now).detail


def collect_report(blog: Blog, *, fetch: Fetch = ladder.fetch, now: datetime | None = None) -> Collected:
    """블로그 하나를 받습니다 → 실행 기록 한 줄 + 글 페이지 추출의 이상 여부. 예외는 :func:`collect`와 같습니다."""
    now = now or datetime.now(timezone.utc)
    fetched = fetch(blog.feed, headers=_conditional(blog.feed) or None)
    if fetched.not_modified:
        return Collected(f"{blog.label} 피드 바뀐 것 없음(304) · 계층 {fetched.tier}", _page_issue(blog))
    entries = parse_feed(fetched.body)

    oldest = now - timedelta(days=MAX_AGE_DAYS)
    fresh = [e for e in entries if e["published_at"] is None or e["published_at"] >= oldest]
    ids = {info_text.item_id(e["url"]): e for e in fresh}
    known = store.info_known(list(ids))

    items: list[dict] = []
    opened = from_feed = partial = 0
    backlog = 0                                   # 본문을 얻지 못했고 다음 실행에 글 페이지를 다시 열어 볼 글(밀린 글)
    blocked: ladder.FetchRejected | None = None
    page_room = PAGE_FETCHES_PER_RUN
    for item_id, entry in sorted(ids.items(), key=lambda pair: pair[1]["published_at"] or now, reverse=True):
        seen = known.get(item_id)
        if seen and seen["body_status"] == "full":
            continue
        text = entry["text"]
        body, status, tier, meta = (text, "full", fetched.tier, {}) if len(text) >= FEED_BODY_MIN_CHARS else (None, None, None, {})
        tries = int((seen or {}).get("page_tries") or 0)
        if status == "full":
            from_feed += 1
        elif blocked is None and page_room > 0 and _page_worthy(blog, entry, seen, now):
            page_room -= 1
            page, sent = None, True
            try:
                page = fetch(entry["url"])
            except ladder.FetchRejected as exc:
                blocked, sent = exc, exc.sent     # 이미 닫힌 호스트면 요청이 나가지 않았습니다(QA-393)
            except ladder.FetchSkipped:
                page_room, sent = 0, False        # 보내지 않았음(예산·시간) — 그 글의 시도로 세지 않습니다(QA-393)
            except (ladder.FetchFailed, policy.UnknownHost) as exc:
                logger.info("%s 글 페이지를 받지 못함: %s", blog.label, exc)
            if sent:
                tries += 1                        # 받음·404·5xx·거부 — 보내지 못한 것만 빼고 셉니다
                meta = {"pageTries": tries}
            if page is not None:
                # 글 페이지를 받았음 — 본문 자리가 바뀌었는지는 받은 글로만, 그 자리에서 얻은 글을 피드 글과 견주어 봅니다(_page_issue).
                # 본문 고르기가 실패하면 자리를 못 찾은 것으로 남깁니다(pageChars 0).
                meta.update(pageGot=True, pageChars=0, feedChars=len(text))
                try:
                    article = info_text.read_article(page.text())
                    meta["pageChars"] = article.region_chars
                    if len(article.text) >= info_text.MIN_BODY_CHARS:
                        body, status, tier = article.text, "full", page.tier
                        opened += 1
                except Exception as exc:  # noqa: BLE001 — 글 하나의 본문 고르기가 실패해도 그 글만 요약으로 둡니다(다른 글은 저장)
                    logger.warning("%s 글 페이지에서 본문을 고르다 실패: %s", blog.label, http.brief_error(exc))
        if status is None:
            body, status = (text or None), ("partial" if text else "none")
            partial += 1
            if _page_worthy(blog, entry, {"page_tries": tries}, now):
                backlog += 1
        items.append({
            "id": item_id, "source": blog.key, "kind": "article", "url": entry["url"], "title": entry["title"],
            "author": entry["author"], "published_at": entry["published_at"],
            "summary": info_text.summarize(body or text or ""), "body": body, "body_status": status,
            "fetch_tier": tier, "meta": meta,
        })
    store.upsert_info_items(items, now=now)
    # 검증값(ETag·Last-Modified)은 저장이 끝나고 밀린 글이 없을 때만 기억합니다(QA-393). 저장 전에 기억하면 저장이 실패한 피드도 다음
    # 실행이 304로 끝나고, 실행당 상한·5xx·예산 부족으로 못 연 글 페이지는 피드가 바뀔 때까지 다시 시도되지 않습니다.
    if backlog or blocked is not None:
        _forget(blog.feed)
    else:
        _remember(blog.feed, fetched)
    if blocked is not None:
        raise blocked
    detail = (f"{blog.label} 피드 {len(entries)}건 · 새로 넣거나 채운 글 {len(items)}(피드 본문 {from_feed}·글 페이지 {opened}·"
              f"요약만 {partial}) · 계층 {fetched.tier}")
    if backlog:
        detail += f" · 밀린 글 {backlog}(다음 실행에 글 페이지를 이어 엶)"
    return Collected(detail, _page_issue(blog))


def _page_worthy(blog: Blog, entry: dict, seen: dict | None, now: datetime) -> bool:
    """
    글 페이지를 열 만한가 — 피드가 짧은 글도 전문을 싣는 블로그라면 피드 글이 비었고, 최근 7일 글이고, 그 글의 페이지를 아직 두 번 열지 않았고, 그 글의 주소가 **이 블로그 자신의 호스트**
    (사이트·피드 주소의 호스트)이며 그 호스트가 정책 표에 있음.

    피드 항목의 링크는 출처가 정하는 값입니다. 정책 표의 다른 호스트(KRX 등)를 가리키는 링크까지 열면 그 호스트의 세션 쿠키가 붙은 요청이
    나가고 응답이 이 블로그의 글로 저장됩니다(QA-388). 그런 글은 피드 요약으로만 둡니다.
    """
    if blog.short_posts_in_feed and entry["text"]:
        return False                              # 피드 글이 그 글의 전문 — 짧은 글일 뿐입니다
    published = entry["published_at"]
    if published is not None and published < now - timedelta(days=PAGE_MAX_AGE_DAYS):
        return False
    if int((seen or {}).get("page_tries") or 0) >= PAGE_TRIES_PER_ITEM:
        return False
    host = http.host_of(entry["url"])
    return host in {http.host_of(blog.site), http.host_of(blog.feed)} and host in policy.POLICIES
