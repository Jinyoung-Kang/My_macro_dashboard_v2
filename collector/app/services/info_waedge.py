"""
app/services/info_waedge.py
정보 수집(ADR 0035) — waedge 뉴스(news.waedge.ai)의 세 화면. 서버가 완성한 HTML이라 화면을 그대로 읽습니다.

[시장 /s/brief.html]  가운데 글 목록(``ul li a[href="a/<번호>.html"]`` — 제목·요약·분류·작성·시각. 옆의 '최신 기사' 상자는 뺌) → 새 글은 상세 페이지 ``/a/<번호>.html``에서 본문
                      (실행당 최대 BRIEF_BODIES_PER_RUN건). info_items source ``waedge.brief``, kind ``brief``.
[거장 /s/people.html] 투자자별 시장 견해(강세·중립·약세 점수·요약) → 스냅샷 ``info.waedge.gurus``. 같은 화면의 글 목록은 시장과 같은 방식
                      (실행당 최대 PEOPLE_BODIES_PER_RUN건, source ``waedge.people``, kind ``guru``).
  스냅샷 모양(contract 1)
    generatedAt · collectedAt(KST) · source · sourceUrl · fetchTier · asOf(화면이 밝힌 기준일) · counts{total, bull, neutral, bear}
    gurus : [{name, stance('강세'·'중립'·'약세'), score(-100~+100), bull, neutral, bear, basisArticles, asOf, summary}] — 점수 내림차순.
            화면에 없는 값은 null입니다(0으로 채우지 않음).
[해외 블로그 /s/blogs.html] 원문 블로그 글의 한국어 제목 목록 → 원문 주소로 info_items의 그 글 행에 title_ko만 채웁니다(본문은 원문 피드가 채움).
                      원문 호스트가 info_blogs의 블로그면 그 출처 키, 아니면 ``waedge.blogs``.

화면은 밝은·어두운 판을 함께 그려 같은 항목이 두 번 이상 나옵니다 — 주소·이름으로 하나로 줄입니다.
"""
from __future__ import annotations

import logging
import re
from datetime import datetime, timezone
from typing import Callable, NamedTuple
from urllib.parse import urljoin

from bs4 import BeautifulSoup

from .. import http, kst, store
from ..fetch import ladder
from . import info_blogs, info_text
from .info_text import ShapeError

logger = logging.getLogger(__name__)

BASE = "https://news.waedge.ai/"
BRIEF_URL = BASE + "s/brief.html"
PEOPLE_URL = BASE + "s/people.html"
BLOGS_URL = BASE + "s/blogs.html"
SOURCE_LABEL = "WAEDGE NEWS"

BRIEF_BODIES_PER_RUN = 8
PEOPLE_BODIES_PER_RUN = 5

_ARTICLE_HREF = re.compile(r"^(?:\.\./|/)?a/(\d+)\.html$")
_STANCE = re.compile(r"(강세|중립|약세)\s*([+-]?\d+)")
_BREAKDOWN = re.compile(r"강세\s*(\d+)\s*·\s*중립\s*(\d+)\s*·\s*약세\s*(\d+)")
_BASIS = re.compile(r"최근 기사\s*(\d+)\s*건")
_DAY = re.compile(r"(\d{4}-\d{2}-\d{2})")
_COUNT = re.compile(r"(강세|중립|약세)\s*(\d+)")
_TOTAL = re.compile(r"거장\s*(\d+)\s*명")

Fetch = Callable[..., ladder.Fetched]


def _soup(markup: str) -> BeautifulSoup:
    return BeautifulSoup(markup, "lxml")


def _iso_time(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        moment = datetime.fromisoformat(value.strip().replace("Z", "+00:00"))
    except ValueError:
        return None
    return moment if moment.tzinfo else moment.replace(tzinfo=timezone.utc)


def _text(node) -> str:
    return " ".join(node.get_text(" ", strip=True).split()) if node is not None else ""


# ------------------------------------------------------------------ 글 목록(시장·거장 화면 공통)
# 목록의 글 가운데 이만큼(그리고 두 건 이상)을 온전히 읽지 못하면 '형식 바뀜'으로 봅니다(QA-1114 — 조용히 비워 두면 화면이 바뀐 것을 모름).
UNREAD_SHARE = 0.25
UNREAD_MIN = 2
# 글 목록이 아닌 자리 — 옆의 '최신 기사' 상자(다른 분류의 글이 섞임)와 아래 사이트 안내. 여기의 링크는 읽지도 세지도 않습니다.
_ELSEWHERE = ("aside", "nav", "footer")
_SIDE_BOX = {"data-testid": "waisod-news-side-rank"}      # 옆 상자의 표지 — aside가 아닌 칸으로 바뀌어도 알아봅니다
_THUMB = {"data-testid": "waisod-news-thumb"}             # 글 앞의 그림 칸 — 그 안의 글은 제목·요약·시각이 아닙니다


def _classes(node) -> list[str]:
    return node.get("class") or []


def _clamped(node) -> bool:
    return any("line-clamp" in name for name in _classes(node))


def _inside(node, container) -> bool:
    """``container``가 ``node``를 품는가 — 같은 모양의 밝은·어두운 판이 서로 같다고 나오지 않게 '바로 그 칸'인지만 봅니다."""
    return any(parent is container for parent in node.parents)


def _has_letter(text: str) -> bool:
    """글자가 하나라도 있는가 — '▲'·'5,261.84'·'·'는 제목·분류·글쓴이가 아닙니다."""
    return any(ch.isalpha() for ch in text)


def _byline(stamp, title_node) -> tuple[str | None, str | None]:
    """'분류 · 글쓴이 · 시각' 줄 → (분류, 글쓴이). 어느 칸이 무엇인지 확실하지 않으면 둘 다 None(짐작하지 않음)."""
    if stamp is None:
        return None, None
    before = {id(node) for node in stamp.previous_elements}      # 시각 뒤의 칸(새 글 배지 'N')은 분류도 글쓴이도 아닙니다
    row: list = []
    for node in stamp.parents:
        if _inside(title_node, node):
            break
        spans = node.find_all("span", recursive=False)
        if len(spans) >= 2:
            row = spans                  # 시각 칸 안에 다시 칸이 있을 수 있어, 제목을 품지 않는 가장 바깥 줄을 씁니다
    texts = [_text(span) for span in row if id(span) in before and not _inside(stamp, span)]
    texts = [text for text in texts if _has_letter(text)]
    return (texts[0], texts[1]) if len(texts) >= 2 else (None, None)


def _entry(anchor, url: str) -> dict | None:
    """
    글로 가는 링크 하나 → 칸들. 제목 칸(굵은 글이면서 줄 자르기가 있는 칸)이 없으면 None.

    목록에는 제목 앞에 작은 그림 칸(지수 값·등락 표시·심리 점수와 그 이름표)이 붙은 글이 있고, 그 칸도 굵은 글이나 줄 자르기를 따로 씁니다.
    앞에서부터 처음 맞는 칸을 고르면 그 값을 제목·요약·분류로 읽습니다(QA-1114). 그래서 제목 칸을 먼저 정하고, 요약과 시각은 그 뒤에서만 찾습니다.
    """
    nodes = [node for node in anchor.find_all(True) if node.find_parent(attrs=_THUMB) is None]     # 화면 순서
    at = next((i for i, node in enumerate(nodes)
               if _clamped(node) and "font-bold" in _classes(node) and _has_letter(_text(node))), None)
    if at is None:
        return None
    title_node = nodes[at]
    after = [node for node in nodes[at + 1:] if not _inside(node, title_node)]
    clamped = [node for node in after if _clamped(node) and "font-bold" not in _classes(node)]
    beside = [node for node in clamped if node.parent is title_node.parent]
    summary_node = (beside or clamped or [None])[0]
    stamps = [node for node in after if node.name == "time"]
    if summary_node is not None:             # 제목과 요약 사이의 그림에 시각이 있으면 그 뒤의 것(없으면 처음 것)
        passed = next(i for i, node in enumerate(after) if node is summary_node)
        stamps = [node for node in after[passed:] if node.name == "time"] or stamps
    stamp = stamps[0] if stamps else None
    category, author = _byline(stamp, title_node)
    return {
        "url": url,
        "title": _text(title_node)[:500],
        "summary": _text(summary_node) or None,
        "category": category,
        "author": author,
        "published_at": _iso_time(stamp.get("datetime") or stamp.get("dateTime")) if stamp is not None else None,
    }


def read_list(markup: str) -> tuple[list[dict], int]:
    """
    글 목록 → ([{url, title, summary, category, author, published_at}] 주소로 하나씩·화면 순서, 제목을 읽지 못해 뺀 글 수).

    제목을 읽지 못한 글은 넣지 않습니다 — 저장한 제목은 다시 고쳐지지 않으므로(store.upsert_info_items) 틀린 제목을 남기지 않고, 목록에 남아 있는
    동안 다음 회차에 다시 봅니다. 목록 줄(li) 밖에서 제목 없이 글로 가는 링크는 세지 않습니다.

    :raises ShapeError: 글을 하나도 읽지 못함
    """
    soup = _soup(markup)
    found: dict[str, dict | None] = {}
    for anchor in soup.find_all("a", href=True):
        match = _ARTICLE_HREF.match(anchor["href"].strip())
        if not match or anchor.find_parent(_ELSEWHERE) is not None or anchor.find_parent(attrs=_SIDE_BOX) is not None:
            continue
        url = urljoin(BASE, f"a/{match.group(1)}.html")
        entry = _entry(anchor, url)
        if entry is None:
            if anchor.find_parent("li") is not None:
                found.setdefault(url, None)
        elif _filled(entry) > _filled(found.get(url)):       # 같은 글로 가는 링크가 여럿이면 가장 많이 읽힌 것(같으면 먼저 나온 것)
            found[url] = entry
    entries = [entry for entry in found.values() if entry is not None]
    if not entries:
        raise ShapeError("waedge 글 목록에서 글을 읽지 못함(a/<번호>.html 링크·제목 칸 없음 — 화면 형식이 바뀐 경우)")
    return entries, len(found) - len(entries)


def _filled(entry: dict | None) -> int:
    return sum(value is not None for value in entry.values()) if entry else 0


def parse_list(markup: str) -> list[dict]:
    """글 목록의 글들(:func:`read_list` 참고)."""
    return read_list(markup)[0]


def parse_article(markup: str) -> dict:
    """상세 페이지 → {title, lead, body, published_at}. 본문을 못 고르면 body는 빈 문자열입니다."""
    soup = _soup(markup)
    article = soup.find("article") or soup
    title = _text(article.find(attrs={"data-testid": "news-article-title"}) or article.find("h1"))
    lead_node = article.find(attrs={"data-testid": "news-article-lead"})
    lead = info_text.html_to_text(str(lead_node)) if lead_node is not None else ""
    time_node = article.find("time")
    published = _iso_time(time_node.get("datetime") or time_node.get("dateTime")) if time_node else None
    for header in article.find_all("header"):
        header.decompose()
    for node in article.find_all(["figure", "pre", "aside"]):
        node.decompose()
    for node in article.find_all(class_=re.compile(r"\bsticky\b")):
        node.decompose()
    paragraphs = [info_text.html_to_text(str(p)) for p in article.find_all(["p", "h2", "h3", "li", "blockquote"])]
    body = "\n\n".join(text for text in paragraphs if text)
    if lead and not body.startswith(lead[:40]):
        body = f"{lead}\n\n{body}".strip()
    if len(body) < 80:
        body = info_text.extract_article(markup)
    return {"title": title, "lead": lead, "body": body, "published_at": published}


class ListRun(NamedTuple):
    """목록 화면 한 번의 결과."""

    listed: int                             # 읽은 글 수
    bodies: int                             # 본문을 새로 받은 글 수
    blocked: ladder.FetchRejected | None    # 도중의 거부
    dropped: int = 0                        # 제목을 읽지 못해 뺀 글 수
    unlabeled: int = 0                      # 분류를 읽지 못한 글 수

    @property
    def note(self) -> str:
        """실행 기록에 덧붙일 글 — 제목이나 분류를 읽지 못한 글이 하나라도 있으면 적습니다(도중에 거부된 실행은 거부 사유만 남음)."""
        parts = [f" · 제목을 못 읽어 뺀 글 {self.dropped}" if self.dropped else "",
                 f" · 분류를 못 읽은 글 {self.unlabeled}" if self.unlabeled else ""]
        return "".join(parts)

    @property
    def issue(self) -> str | None:
        """온전히 읽지 못한 글이 많으면 '형식 바뀜' 사유 한 줄."""
        total, unread = self.listed + self.dropped, self.dropped + self.unlabeled
        if unread < max(UNREAD_MIN, total * UNREAD_SHARE):
            return None
        return f"waedge 글 목록 {total}건 가운데 {unread}건의 제목·분류를 읽지 못함(화면 형식이 바뀐 경우)"


def collect_list(page_url: str, *, source: str, kind: str, bodies_per_run: int, fetch: Fetch = ladder.fetch,
                 listed: ladder.Fetched | None = None) -> ListRun:
    """
    글 목록 화면 하나를 받아 새 글을 넣고 본문을 채웁니다.

    :param listed: 이미 받은 목록 화면(거장 화면처럼 같은 응답에서 다른 것도 읽을 때)
    :raises ShapeError: 목록에서 글을 읽지 못함
    """
    page = listed or fetch(page_url)
    entries, dropped = read_list(page.text())
    ids = {info_text.item_id(e["url"]): e for e in entries}
    known = store.info_known(list(ids))
    items: list[dict] = []
    room = bodies_per_run
    bodies = 0
    blocked: ladder.FetchRejected | None = None
    for item_id, entry in ids.items():
        seen = known.get(item_id)
        if seen and seen["body_status"] == "full":
            continue
        body, status, tier = None, ("partial" if entry["summary"] else "none"), page.tier
        tries = int((seen or {}).get("page_tries") or 0)
        meta = {"category": entry["category"]} if entry["category"] else {}
        if blocked is None and room > 0 and tries < info_blogs.PAGE_TRIES_PER_ITEM:
            room -= 1
            detail, sent = None, True
            try:
                detail = fetch(entry["url"])
            except ladder.FetchRejected as exc:
                blocked, sent = exc, exc.sent     # 이미 닫힌 호스트면 요청이 나가지 않았습니다(QA-393)
            except ladder.FetchSkipped:
                room, sent = 0, False             # 보내지 않았음(예산·시간) — 그 글의 시도로 세지 않습니다(QA-393, 블로그 글 페이지와 같음)
            except ladder.FetchFailed:
                pass
            if sent:
                meta["pageTries"] = tries + 1
            if detail is not None:
                try:
                    parsed = parse_article(detail.text())
                    if len(parsed["body"]) >= 80:
                        body, status, tier = parsed["body"], "full", detail.tier
                        bodies += 1
                        entry["published_at"] = entry["published_at"] or parsed["published_at"]
                except Exception as exc:  # noqa: BLE001 — 글 하나의 본문 고르기가 실패해도 그 글만 요약으로 둡니다(다른 글은 저장)
                    logger.warning("waedge 상세 페이지에서 본문을 고르다 실패: %s", http.brief_error(exc))
        if body is None and entry["summary"]:
            body = entry["summary"]
        items.append({
            "id": item_id, "source": source, "kind": kind, "url": entry["url"], "title": entry["title"],
            "author": entry["author"], "published_at": entry["published_at"],
            "summary": info_text.summarize(entry["summary"] or body or ""), "body": body, "body_status": status,
            "fetch_tier": tier, "meta": meta,
        })
    store.upsert_info_items(items)
    return ListRun(len(entries), bodies, blocked, dropped, sum(entry["category"] is None for entry in entries))


# ------------------------------------------------------------------ 거장
def parse_gurus(markup: str) -> dict:
    """
    거장 화면 → {asOf, counts, gurus}. 이름으로 하나씩, 점수 내림차순.

    :raises ShapeError: 견해를 하나도 읽지 못함, 또는 견해·점수를 읽은 거장이 절반에 못 미침
    """
    soup = _soup(markup)
    gurus: dict[str, dict] = {}
    for detail in soup.find_all(class_="guru-spectrum-detail"):
        name_node = detail.find(class_=re.compile(r"font-semibold"))
        name = re.sub(r"^거장\s*", "", _text(name_node)).strip()
        if not name or name in gurus:
            continue
        line = _text(detail)
        breakdown = _BREAKDOWN.search(line)
        # 견해 칸은 분포('강세 N · 중립 N · 약세 N') 앞에 있습니다. 분포 글 안의 '강세 N'을 견해로 읽지 않게 그 앞에서만 찾습니다 —
        # 견해 표기가 바뀌면 모두 '강세'·점수는 강세 비중으로 읽혔습니다(QA-392).
        stance = _STANCE.search(line[:breakdown.start()] if breakdown else line)
        basis = _BASIS.search(line)
        day = _DAY.search(line)
        summary_node = detail.find("p")
        gurus[name] = {
            "name": name[:120],
            "stance": stance.group(1) if stance else None,
            "score": int(stance.group(2)) if stance else None,
            "bull": int(breakdown.group(1)) if breakdown else None,
            "neutral": int(breakdown.group(2)) if breakdown else None,
            "bear": int(breakdown.group(3)) if breakdown else None,
            "basisArticles": int(basis.group(1)) if basis else None,
            "asOf": day.group(1) if day else None,
            "summary": _text(summary_node) or None,
        }
    if not gurus:
        raise ShapeError("waedge 거장 화면에서 견해를 읽지 못함(guru-spectrum-detail 없음 — 화면 형식이 바뀐 경우)")
    # 필수 칸(견해·점수)을 읽은 거장이 절반에 못 미치면 형식이 바뀐 것입니다 — 이름만 읽힌 빈 견해로 직전 저장본을 덮지 않습니다(QA-392).
    read = sum(1 for guru in gurus.values() if guru["stance"] is not None and guru["score"] is not None)
    if read * 2 < len(gurus):
        raise ShapeError(f"waedge 거장 화면에서 견해·점수를 읽지 못함({len(gurus)}명 가운데 {read}명만 — 견해 표기가 바뀐 경우)")
    header = soup.find(attrs={"data-testid": "guru-sentiment-spectrum"})
    head_text = _text(header)[:400] if header is not None else ""
    counts = {"total": None, "bull": None, "neutral": None, "bear": None}
    total = _TOTAL.search(head_text)
    if total:
        counts["total"] = int(total.group(1))
    names = {"강세": "bull", "중립": "neutral", "약세": "bear"}
    for label, number in _COUNT.findall(head_text.split("얼굴을")[0]):
        counts.setdefault(names[label], None)
        if counts[names[label]] is None:
            counts[names[label]] = int(number)
    # 기준일은 가장 최근 견해의 날짜입니다. 머리글의 날짜는 출처가 거장 하나의 날짜를 적어 두 달 전으로 되돌아가기도 합니다(QA-1150) —
    # 거장마다의 날짜를 하나도 읽지 못했을 때만 씁니다.
    head_day = _DAY.search(head_text)
    as_of = max((guru["asOf"] for guru in gurus.values() if guru["asOf"]), default=head_day.group(1) if head_day else None)
    ordered = sorted(gurus.values(), key=lambda g: (g["score"] is None, -(g["score"] or 0), g["name"]))
    return {"asOf": as_of, "counts": counts, "gurus": ordered}


def guru_snapshot(parsed: dict, *, fetch_tier: str, now: datetime) -> dict:
    return {
        "contract": 1,
        "generatedAt": now.isoformat(timespec="seconds"),
        "collectedAt": kst.stamp(now),
        "source": f"{SOURCE_LABEL} 거장",
        "sourceUrl": PEOPLE_URL,
        "fetchTier": fetch_tier,
        **parsed,
    }


# ------------------------------------------------------------------ 해외 블로그(한국어 제목)
def parse_blog_rows(markup: str) -> list[dict]:
    """
    해외 블로그 화면 → [{url, titleKo, titleEn, blog, timeLabel}] (원문 주소로 하나씩).

    :raises ShapeError: 글을 하나도 읽지 못함
    """
    soup = _soup(markup)
    rows: dict[str, dict] = {}
    for row in soup.find_all(attrs={"data-testid": "waisod-news-blog-row"}):
        anchor = row.find("a", href=True)
        if anchor is None or not anchor["href"].startswith(("http://", "https://")):
            continue
        url = anchor["href"].strip()
        key = info_text.normalize_url(url)
        if key in rows:
            continue
        blog = row.find("b")
        english = row.find(attrs={"lang": "en"})
        stamp = row.find(class_=re.compile(r"tabular-nums"))
        title_ko = _text(anchor)
        if not title_ko:
            continue
        rows[key] = {
            "url": url,
            "titleKo": title_ko[:500],
            "titleEn": _text(english) or None,
            "blog": _text(blog) or None,
            "timeLabel": _text(stamp) or None,
        }
    if not rows:
        raise ShapeError("waedge 해외 블로그 화면에서 글을 읽지 못함(waisod-news-blog-row 없음 — 화면 형식이 바뀐 경우)")
    return list(rows.values())


def store_blog_titles(rows: list[dict], *, fetch_tier: str) -> int:
    """한국어 제목을 원문 글 행에 채웁니다(없으면 본문 없는 행으로 만들어 두고, 원문 피드가 본문을 채움) → 보낸 행 수."""
    items = []
    for row in rows:
        blog = info_blogs.blog_for_url(row["url"])
        items.append({
            "id": info_text.item_id(row["url"]),
            "source": blog.key if blog else "waedge.blogs",
            "kind": "article",
            "url": row["url"],
            "title": row["titleEn"] or row["titleKo"],
            "title_ko": row["titleKo"],
            "body": None,
            "body_status": "none",
            "fetch_tier": None,
            "meta": {"waedgeBlog": row["blog"], "waedgeTime": row["timeLabel"], "titleKoSource": SOURCE_LABEL,
                     "titleKoTier": fetch_tier},
        })
    return store.upsert_info_items(items)
