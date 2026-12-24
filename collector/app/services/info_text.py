"""
app/services/info_text.py
정보 수집(ADR 0035)의 글자 다루기 — HTML을 글로, 글 페이지에서 본문 고르기, 원문 주소 정규화와 글 id. 네트워크를 모릅니다.

  - 본문은 글자만 남깁니다(문단 사이는 빈 줄 하나). 스크립트·스타일·그림·양식·내비게이션·머리말·꼬리말·옆 칸은 버리고, 같은 역할(ARIA)의
    요소와 화면에 보이지 않는 요소도 버립니다.
  - 워드프레스 피드가 끝에 붙이는 "The post … appeared first on …" 줄은 본문이 아니라 지웁니다.
  - 글 id는 정규화한 주소(https·소문자 호스트·앞의 www. 없음·추적 인자와 조각 없음·끝의 / 없음)의 해시 앞 24자입니다 — waedge 해외 블로그 목록과
    원문 피드가 같은 글을 같은 행으로 모읍니다.
"""
from __future__ import annotations

import hashlib
import html
import re
from dataclasses import dataclass
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit

from bs4 import BeautifulSoup

class ShapeError(ValueError):
    """출처의 응답 모양이 달라 읽지 못함(목록·피드에서 항목을 하나도 못 읽음, 필수 칸 없음). 태스크가 '형식 바뀜'으로 남깁니다."""


# 본문으로 볼 최소 글자 수 — 이보다 짧으면 요약이거나 본문을 못 고른 것입니다.
MIN_BODY_CHARS = 400
# 목록에 보일 요약의 길이(글자).
SUMMARY_CHARS = 300

_DROP_TAGS = ("script", "style", "noscript", "svg", "form", "nav", "header", "footer", "aside", "iframe", "button",
              "figure", "template", "select", "input", "textarea", "picture", "video", "audio", "canvas", "object")
# 태그로 버리는 것(_DROP_TAGS)과 같은 자리를 역할(ARIA)로 표시한 요소와 화면에 보이지 않는 요소도 버립니다(QA-391 후속 — Marginal Revolution
# 글 페이지의 구독 완료 안내 상자 <section role="banner">가 짧은 글 앞에 붙어 본문 기준을 넘김, 2026-11).
_DROP_ROLES = frozenset({"banner", "navigation", "complementary", "contentinfo", "dialog", "alertdialog"})
_HIDDEN_STYLE = re.compile(r"(?:^|;)\s*(?:display\s*:\s*none|visibility\s*:\s*hidden)\b", re.IGNORECASE)
_BLOCK_TAGS = ("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "pre", "tr", "dd", "dt", "figcaption", "div")
# 글 페이지에서 본문을 담는 자리로 흔한 것(앞의 것부터). 글자가 MIN_BODY_CHARS 넘는 첫 자리를 씁니다.
_BODY_SELECTORS = ("[itemprop=articleBody]", ".entry-content", ".post-content", ".article-content", ".post-body",
                   ".single-post-content", ".available-content", ".body.markup", "article", "main")
_TRACKING = re.compile(r"^(utm_[a-z]+|fbclid|gclid|mc_cid|mc_eid|ref_src)$", re.IGNORECASE)
_APPEARED_FIRST = re.compile(r"^The post .{1,300} appeared first on .{1,200}\.?$", re.IGNORECASE)
_SPACES = re.compile(r"[ \t ​]+")


def normalize_url(url: str) -> str:
    """같은 글의 주소를 하나로 — 스킴 https, 소문자 호스트(앞의 www. 없음), 추적 인자·조각 없음, 끝의 / 없음."""
    parts = urlsplit((url or "").strip())
    host = (parts.hostname or "").lower()
    if host.startswith("www."):
        host = host[4:]
    query = urlencode([(k, v) for k, v in parse_qsl(parts.query, keep_blank_values=True) if not _TRACKING.match(k)])
    path = parts.path or "/"
    if len(path) > 1:
        path = path.rstrip("/")
    return urlunsplit(("https", host, path, query, ""))


def item_id(url: str) -> str:
    """글 id — 정규화한 주소의 sha1 앞 24자."""
    return hashlib.sha1(normalize_url(url).encode("utf-8")).hexdigest()[:24]


def _clean_lines(text: str) -> str:
    lines = [_SPACES.sub(" ", line).strip() for line in text.splitlines()]
    lines = [line for line in lines if not _APPEARED_FIRST.match(line)]
    return re.sub(r"\n{3,}", "\n\n", "\n".join(lines)).strip()


def _is_noise(tag) -> bool:
    """역할이 머리말·내비게이션·옆 칸·꼬리말·대화상자이거나, 화면에 보이지 않는(hidden·aria-hidden·display:none) 요소."""
    if tag.has_attr("hidden") or str(tag.get("aria-hidden") or "").strip().lower() == "true":
        return True
    if _DROP_ROLES.intersection(str(tag.get("role") or "").lower().split()):
        return True
    return bool(_HIDDEN_STYLE.search(str(tag.get("style") or "")))


def _drop_noise(node) -> None:
    for tag in node.find_all(_DROP_TAGS):
        tag.decompose()
    for tag in node.find_all(_is_noise):
        tag.decompose()


def _node_text(node) -> str:
    _drop_noise(node)
    for br in node.find_all("br"):
        br.replace_with("\n")
    for block in node.find_all(_BLOCK_TAGS):
        block.insert_before("\n\n")
        block.insert_after("\n\n")
    return _clean_lines(node.get_text())


def html_to_text(markup: str | None) -> str:
    """HTML 조각(피드 본문·요약)을 글로. 비었으면 빈 문자열."""
    if not markup or not markup.strip():
        return ""
    if "<" not in markup:
        return _clean_lines(markup)
    return _node_text(BeautifulSoup(markup, "lxml"))


def _unescape(text: str) -> str:
    """엔티티를 한 번 풉니다. 풀 수 없는 글(수천 자리 숫자 참조)은 받은 그대로 — 요약 하나 때문에 피드 전체를 버리지 않게."""
    try:
        return html.unescape(text)
    except ValueError:
        return text


def summary_to_text(markup: str | None, content_type: str | None = None, *, escaped_again: bool = False) -> str:
    """
    피드의 요약을 글로 — :func:`html_to_text`와 같고, 태그가 없는 HTML 요약의 엔티티(``&amp;``·``&#8217;`` 등)도 한 번 풉니다(QA-1112).

    feedparser는 RSS의 설명 글을 태그가 없어도 HTML로 돌려줍니다('S&P' → 'S&amp;P'). 이미 푼 글로 준 칸(``content_type``이 text/plain —
    종류를 적지 않은 Atom)은 다시 풀지 않습니다. :func:`html_to_text`는 태그가 없으면 받은 글자를 그대로 두는데, 그쪽을 고치지 않는 까닭은
    블로그 제목·요약이 그 함수를 거쳐 미국 결정 패킷(11c_reading)에 실리기 때문입니다(실험 조건 — 바꾸려면 따로 정할 일).

    ``escaped_again``은 출처가 요약의 HTML을 한 번 더 이스케이프해 보내는 피드입니다(QA-1155 — 피드 표 ``news.Feed.summary_escaped_again``).
    그 한 겹만 벗기고 나머지는 보통의 요약처럼 읽습니다 — 벗겨서 태그가 나오면(``&lt;p&gt;`` → ``<p>``) 지우고, 벗겨도 엔티티면(``&amp;lt;`` → ``&lt;``)
    글자(``<``)로 풉니다. 다 푼 뒤에 태그를 지우면 꺾쇠로 감싼 회사 이름 같은 글자까지 사라집니다. 출처가 글 속의 꺾쇠를 한 겹만 감쌌으면 벗긴 글에서는
    태그와 가를 수 없습니다 — 한글·숫자로 시작하면 남고, 영문으로 시작하면(``<Box 1>``) 브라우저처럼 태그로 읽혀 빠집니다(2026-12-24에 받은 220건에서는 0건).
    """
    if escaped_again and markup and "<" not in markup:
        markup = _unescape(markup)
    if markup and "<" not in markup and content_type != "text/plain":
        return _clean_lines(_unescape(markup))
    return html_to_text(markup)


def repeats_title(summary: str, title: str) -> bool:
    """요약이 제목을 되풀이한 글인가(공백·대소문자 무시). 제목에는 엔티티가 남아 있을 수 있어 푼 꼴과도 견줍니다 — 제목 자체는 고치지 않습니다."""
    def flat(text: str) -> str:
        return " ".join(text.split()).casefold()

    return flat(summary) in (flat(title), flat(_unescape(title)))


@dataclass(frozen=True)
class Article:
    """
    글 페이지에서 고른 결과 — ``text``는 본문(MIN_BODY_CHARS 이상, 못 고르면 빈 문자열). ``region_chars``는 본문 자리에서 얻은 글자 수로,
    짧아도 셉니다(앞의 본문 자리 가운데 글이 있는 첫 것, 없으면 문단이 가장 많이 모인 상자 — 그것도 없으면 0). 짧은 글(자리는 있고 글이
    짧음)과 본문 자리를 못 찾은 페이지를 가르는 데 씁니다(QA-391 후속).
    """

    text: str
    region_chars: int


def read_article(markup: str | None) -> Article:
    """
    글 페이지 HTML에서 본문 글을 고릅니다. 흔한 본문 자리(_BODY_SELECTORS)에서 MIN_BODY_CHARS를 넘는 첫 것을 쓰고, 없으면 문단(<p>)이
    가장 많이 모인 상자를 씁니다. 못 고르면 본문은 빈 문자열입니다(0으로 채우듯 엉뚱한 글을 본문으로 내지 않음).
    """
    if not markup:
        return Article("", 0)
    soup = BeautifulSoup(markup, "lxml")
    _drop_noise(soup)
    region_chars = None
    for selector in _BODY_SELECTORS:
        for node in soup.select(selector):
            text = _node_text(node)
            if len(text) >= MIN_BODY_CHARS:
                return Article(text, len(text))
            if text and region_chars is None:
                region_chars = len(text)
    scores: dict[int, tuple[object, int]] = {}
    for paragraph in soup.find_all("p"):
        parent = paragraph.parent
        if parent is None:
            continue
        node, score = scores.get(id(parent), (parent, 0))
        scores[id(parent)] = (node, score + len(paragraph.get_text(strip=True)))
    if not scores:
        return Article("", region_chars or 0)
    node, score = max(scores.values(), key=lambda pair: pair[1])
    text = _node_text(node)
    if score < MIN_BODY_CHARS:
        return Article("", region_chars if region_chars is not None else len(text))
    return Article(text, len(text))


def extract_article(markup: str | None) -> str:
    """글 페이지 HTML의 본문 글(:func:`read_article`의 ``text``) — 못 고르면 빈 문자열."""
    return read_article(markup).text


def summarize(text: str, limit: int = SUMMARY_CHARS) -> str | None:
    """목록에 보일 앞부분 — 첫 문단부터 ``limit``자까지(넘으면 말줄임). 비었으면 None."""
    flat = _SPACES.sub(" ", (text or "").replace("\n", " ")).strip()
    if not flat:
        return None
    return flat if len(flat) <= limit else flat[: limit - 1].rstrip() + "…"
