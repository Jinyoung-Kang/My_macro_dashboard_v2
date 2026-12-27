/**
 * 정보 수집(ADR 0035)의 순수 규칙 — 안내 띠에 보일 사건, 출처 상태 글·색, 글 제목·시각, 네이버 금액(없으면 '—'), 거장 점수,
 * 원문 팝업에 여는 글과 번역 단추를 낼 조건(ADR 0037).
 */
import { describe, expect, it } from "vitest";
import {
  type InfoIncident,
  bannerText,
  bodyLabel,
  canTranslate,
  catalogStatusText,
  eokText,
  hasHangul,
  headlineLink,
  headlineSet,
  headlineSource,
  headlineTime,
  headlineViewText,
  incidentDismissKey,
  itemTime,
  itemTitles,
  kstMinute,
  offersTranslate,
  parseInfoTab,
  rankingBasis,
  readerOfHeadline,
  readerOfItem,
  rejectionHistory,
  rewindPage,
  scoreText,
  searchLabel,
  sharesText,
  sourceChoices,
  speedLabel,
  splitText,
  statusLabel,
  statusTone,
  tabTone,
  titleNeedsTranslation,
  translatedBy,
  unseenIncidents,
} from "../info";

const incident = (task: string, label: string, kind: InfoIncident["kind"] = "blocked"): InfoIncident => ({
  key: `${task}|${kind}`, task, label, kind, kindLabel: kind === "blocked" ? "차단됨 — 그 출처만 잠시 멈춤" : "형식 바뀜",
  reason: "사유", since: "2026-11-11 18:00:00 KST",
});

describe("안내 띠", () => {
  it("닫은 사건은 빼고, 닫은 뒤 새로 생긴 사건은 보인다", () => {
    const all = [incident("a", "Wolf Street"), incident("b", "waedge 시장", "format")];
    expect(unseenIncidents(all, ["a|blocked"]).map((i) => i.key)).toEqual(["b|format"]);
    expect(unseenIncidents(all, [])).toHaveLength(2);
  });

  it("QA-408: 닫은 기록은 키@회차 — 회복했다가 같은 종류로 다시 끊긴 사건(회차가 바뀜)은 다시 보인다", () => {
    const first = { ...incident("a", "Wolf Street"), episode: "2026-11-10T01:00:00Z" };
    const again = { ...first, episode: "2026-11-11T09:00:00Z" };
    expect(incidentDismissKey(first)).toBe("a|blocked@2026-11-10T01:00:00Z");
    const closed = [incidentDismissKey(first)];
    expect(unseenIncidents([first], closed)).toEqual([]);                 // 같은 사건이 이어지는 동안은 닫힌 채
    expect(unseenIncidents([again], closed)).toEqual([again]);            // 회복 뒤 다시 끊김
    // 회차가 생기기 전에 닫아 둔 기록(키만)은 회차가 붙은 사건과 맞지 않아 한 번 다시 보입니다(배포 직후의 예상된 동작).
    expect(unseenIncidents([first], ["a|blocked"])).toEqual([first]);
    // 회차가 없는 응답(옛 서버)은 키 그대로 닫고 거릅니다.
    expect(incidentDismissKey(incident("a", "Wolf Street"))).toBe("a|blocked");
    expect(incidentDismissKey({ key: "a|blocked", episode: null })).toBe("a|blocked");
  });

  it("차단 사건의 거부 이력 — 횟수를 알 때만 한 줄, 모르면 쓰지 않는다(0회라고 채우지 않음)", () => {
    expect(rejectionHistory({ recentRejections: 6 })).toBe("최근 30일 거부 6회");
    expect(rejectionHistory({ recentRejections: null })).toBeNull();
    expect(rejectionHistory({ recentRejections: 0 })).toBeNull();
    expect(rejectionHistory(incident("a", "Wolf Street"))).toBeNull();     // 이 칸이 없는 옛 응답
    expect(rejectionHistory(null)).toBeNull();
  });

  it("한 줄에 셋까지 이름을 적고 나머지는 '외 N곳'", () => {
    const four = ["A", "B", "C", "D"].map((label) => incident(label, label));
    expect(bannerText(four)).toBe(
      "수집 출처 4곳이 끊겼습니다: A(차단됨 — 그 출처만 잠시 멈춤) · B(차단됨 — 그 출처만 잠시 멈춤) · C(차단됨 — 그 출처만 잠시 멈춤) 외 1곳",
    );
  });

  it("자료 날짜가 멈춘 사건은 '끊겼습니다'라고 쓰지 않고, 섞이면 '문제가 있습니다'", () => {
    const aged: InfoIncident = { ...incident("us_breadth|aged", "시장 폭"), kind: "aged", kindLabel: "자료 날짜가 멈춤" };
    expect(bannerText([aged])).toBe("수집 출처 1곳의 자료 날짜가 멈췄습니다: 시장 폭(자료 날짜가 멈춤)");
    expect(bannerText([incident("a", "A"), aged])).toBe(
      "수집 출처 2곳에 문제가 있습니다: A(차단됨 — 그 출처만 잠시 멈춤) · 시장 폭(자료 날짜가 멈춤)",
    );
    expect(statusTone({ status: null, incident: aged })).toBe("warn");
  });
});

describe("출처 상태", () => {
  it("사건이 있으면 사건의 종류, 판정만 있으면 판정, 기록이 없으면 '기록 없음'", () => {
    expect(statusLabel({ status: "ok", incident: null })).toBe("정상");
    expect(statusLabel({ status: "format", incident: null })).toBe("형식 바뀜");
    expect(statusLabel({ status: "ok", incident: { ...incident("a", "A"), kind: "stale", kindLabel: "오래 못 받음" } })).toBe("오래 못 받음");
    expect(statusLabel({ status: null, incident: null })).toBe("기록 없음");
  });

  it("차단·형식 바뀜 사건은 위험, 그 밖의 사건과 한 번의 형식 바뀜은 주의, 정상은 ok", () => {
    expect(statusTone({ status: "blocked", incident: incident("a", "A") })).toBe("danger");
    expect(statusTone({ status: "failed", incident: { ...incident("a", "A"), kind: "failed" } })).toBe("warn");
    expect(statusTone({ status: "format", incident: null })).toBe("warn");
    expect(statusTone({ status: "ok", incident: null })).toBe("ok");
    expect(statusTone({ status: null, incident: null })).toBe("neutral");
  });
});

describe("출처 표의 상태 글", () => {
  const row = { access: "bypass" as const, incident: null, politeStatus: "failed", lastStatus: "fail", streak: 3 };
  it("정상이 아닌 판정을 두 번 넘게 이어 받았으면 '(연속 n회)', 한 번이거나 정상·모름이면 꼬리 없음", () => {
    expect(catalogStatusText(row)).toBe("받지 못함 (연속 3회)");
    expect(catalogStatusText({ ...row, streak: 1 })).toBe("받지 못함");
    expect(catalogStatusText({ ...row, politeStatus: "ok", streak: 5 })).toBe("정상");
    expect(catalogStatusText({ ...row, politeStatus: null, lastStatus: null, streak: null })).toBe("기록 없음");
    // 포기한 채로도 실행마다 판정을 다시 적어 횟수가 커집니다 — 거부 횟수로 읽히지 않게 꼬리를 붙이지 않습니다(QA-1162).
    const gaveUp = { ...row, politeStatus: "blocked", streak: 144, incident: { ...incident("a", "A"), kindLabel: "포기 — 운영자가 풀 때까지 멈춤" } };
    expect(catalogStatusText(gaveUp)).toBe("포기 — 운영자가 풀 때까지 멈춤");
    expect(catalogStatusText({ ...gaveUp, incident: incident("a", "A") })).toBe("차단됨 — 그 출처만 잠시 멈춤 (연속 144회)");
  });
});

describe("수집 주기 글", () => {
  it("속도군마다 글이 있고, 탄력 주기(ADR 0040 — 사건 뉴스·BLS 발표 시각)도 이름 대신 글로, 없으면 '—'", () => {
    expect(speedLabel("slow")).toBe("1시간마다");
    expect(speedLabel("polite")).toBe("불규칙(출처마다 무작위)");
    expect(speedLabel("flex")).toBe("탄력(때가 된 것만 — 피드·발표 시각마다)");
    expect(speedLabel(null)).toBe("—");
  });
});

describe("글", () => {
  it("제목은 원문 그대로 위에, 출처가 붙인 한국어 제목은 아래에 — 번역 단추는 한글이 없고 한국어 제목도 없는 제목에만", () => {
    expect(itemTitles({ title: "Rates Spike", titleKo: "금리 급등" })).toEqual({ primary: "Rates Spike", secondary: "금리 급등" });
    expect(titleNeedsTranslation("Rates Spike")).toBe(true);
    expect(titleNeedsTranslation("Rates Spike", "금리 급등")).toBe(false);
    expect(titleNeedsTranslation("금리 급등")).toBe(false);
    expect(titleNeedsTranslation("2026-11-11 +3.5%")).toBe(false);
    expect(titleNeedsTranslation(null)).toBe(false);
    expect(titleNeedsTranslation("—")).toBe(false);
    expect(itemTitles({ title: "Rates Spike", titleKo: null })).toEqual({ primary: "Rates Spike", secondary: null });
  });

  it("작성 시각을 모르면 받은 시각에 '받음'을 붙인다(작성 시각으로 꾸미지 않음)", () => {
    expect(itemTime({ publishedAt: "2026-11-11 14:30 KST", firstSeenAt: "2026-11-11 15:00 KST" })).toBe("2026-11-11 14:30 KST");
    expect(itemTime({ publishedAt: null, firstSeenAt: "2026-11-11 15:00 KST" })).toBe("2026-11-11 15:00 KST 받음");
    // 초가 붙어 온 값이면 초만 뗍니다(서버는 지금 초를 내리지 않습니다).
    expect(itemTime({ publishedAt: "2026-11-11 14:30:59 KST", firstSeenAt: "2026-11-11 15:00:00 KST" })).toBe("2026-11-11 14:30 KST");
    expect(kstMinute("2026-11-11 04:00:00 KST")).toBe("2026-11-11 04:00 KST");
    expect(kstMinute(null)).toBe("—");
  });

  // 서버(백엔드 Kst.DISPLAY·수집기 kst.stamp)는 초가 없는 "yyyy-MM-dd HH:mm KST"를 내립니다. 초가 있다고 보고 끝의 ":dd KST"를 떼면 분이 잘립니다(QA-407).
  it("QA-407: 서버가 내리는 분까지의 시각은 그대로 둔다(분을 자르지 않음)", () => {
    expect(kstMinute("2026-11-11 04:00 KST")).toBe("2026-11-11 04:00 KST");
    expect(itemTime({ publishedAt: "2026-11-10 19:21 KST", firstSeenAt: "2026-11-11 01:00 KST" })).toBe("2026-11-10 19:21 KST");
    expect(itemTime({ publishedAt: null, firstSeenAt: "2026-11-11 15:07 KST" })).toBe("2026-11-11 15:07 KST 받음");
  });

  it("본문 판정 글", () => {
    expect([bodyLabel("full"), bodyLabel("partial"), bodyLabel("none")]).toEqual(["본문", "요약만", "제목만"]);
  });

  it("정보 수집 탭 주소 — 아는 조각만, 모르면 null(주소는 404)", () => {
    expect(parseInfoTab("mechanism")).toBe("mechanism");
    expect(parseInfoTab("status")).toBe("status");
    expect(parseInfoTab("sources")).toBeNull();
    expect(parseInfoTab(null)).toBeNull();
  });
});

describe("네이버 수급", () => {
  it("금액이 없으면 '—'(0원이 아님), 있으면 부호와 억", () => {
    expect(eokText(null)).toBe("—");
    expect(eokText(1661.6)).toBe("+1,661.6억");
    // 음수는 −(U+2212 — 작업대 P7, 부호 있는 비등락 값), 0은 부호 없이
    expect(eokText(-500)).toBe("\u2212500.0억");
    expect(eokText(0)).toBe("0.0억");
    expect(sharesText(-873324)).toBe("\u2212873,324주");
    expect(sharesText(null)).toBe("—");
  });

  it("순위 기준 — 장중 추정은 금액이 없다고, 확정은 기간을, 받지 못했으면 이전 값이라고", () => {
    const base = { buy: [], sell: [], period: { from: "2026-11-11", to: "2026-11-11" }, rankedAt: null };
    expect(rankingBasis({ ...base, estimated: true, rankedAt: "2026-11-11T16:44:10+09:00" }))
      .toBe("장중 추정 — 금액 없음(주식 수) · 2026-11-11 16:44 KST");
    expect(rankingBasis({ ...base, estimated: false, period: { from: "2026-11-04", to: "2026-11-10" } })).toBe("확정 · 2026-11-04~2026-11-10");
    expect(rankingBasis({ ...base, estimated: false, isStale: true })).toBe("확정 · 2026-11-11 · 이번에 받지 못해 이전 값");
    expect(rankingBasis(undefined)).toBe("받은 순위 없음");
  });
});

describe("거장", () => {
  // 작업대 P7: 견해는 색 글이 아니라 중립 태그(강세·약세는 등락이 아니라 색으로 나르지 않음) — 견해 색 함수(stanceTone)는 부르는 곳이 없어 지움.
  it("점수·나눔 글", () => {
    expect(scoreText(95)).toBe("+95");
    expect(scoreText(-60)).toBe("\u221260");
    expect(scoreText(null)).toBe("—");
    expect(splitText({ bull: 95, neutral: 5, bear: 0 })).toBe("강세 95 · 중립 5 · 약세 0");
    expect(splitText({ bull: 95, neutral: null, bear: 0 })).toBe("—");
  });
});

describe("원문 팝업(ADR 0037)", () => {
  const item = {
    id: "0123456789abcdef01234567", source: "blog.wolfstreet", sourceLabel: "Wolf Street", kind: "article" as const,
    url: "https://wolfstreet.com/x", title: "Rates Spike", titleKo: null, author: null, publishedAt: "2026-11-10 19:21 KST",
    firstSeenAt: "2026-11-11 01:00 KST", summary: "Short", bodyStatus: "full" as const, fetchTier: "impersonate", category: null,
  };

  it("수집 글은 id로 본문을 읽게 하고, 받아 둔 범위를 한 줄로 알린다", () => {
    const full = readerOfItem(item);
    expect(full).toMatchObject({ key: "item:0123456789abcdef01234567", itemId: item.id, hasBody: true, text: null, titleKo: null, time: "2026-11-10 19:21 KST" });
    expect(full.note).toContain("본문 전체");
    const wire = readerOfItem({ ...item, kind: "headline", bodyStatus: "none", summary: null, titleKo: "금리 급등" });
    expect(wire).toMatchObject({ hasBody: false, titleKo: "금리 급등" });
    expect(wire.note).toContain("한 줄 속보");
    expect(readerOfItem({ ...item, bodyStatus: "partial" }).note).toContain("요약만");
    expect(readerOfItem({ ...item, titleKo: "Rates Spike" }).titleKo).toBeNull();
  });

  it("사건 뉴스는 피드가 준 요약이 전부다 — 없으면 제목뿐이라고 알린다(없는 본문을 만들지 않음)", () => {
    const row = { set: "us" as const, title: "Fed holds", summary: "The Committee decided.", link: "https://example.org/a",
      source: "Federal Reserve", feed: "fed_monetary", publishedAt: "2026-11-11 04:00 KST", fetchedAt: null };
    expect(readerOfHeadline(row, 0)).toMatchObject({ itemId: null, hasBody: true, text: "The Committee decided.", titleKo: null, url: "https://example.org/a", time: "2026-11-11 04:00 KST" });
    const bare = readerOfHeadline({ ...row, summary: null, title: null, link: null, source: null, feed: null, publishedAt: null }, 3);
    expect(bare).toMatchObject({ hasBody: false, text: null, title: "—", sourceLabel: "—", time: "—", url: null });
    expect(bare.note).toContain("제목만");
  });

  it("번역 단추는 번역할 글이 있을 때만 — 한국어 글, 이미 번역한 제목뿐인 속보에는 내지 않는다", () => {
    expect(hasHangul("금리")).toBe(true);
    expect(hasHangul("Rates 5%")).toBe(false);
    expect(hasHangul(null)).toBe(false);
    const entry = readerOfItem(item);
    expect(canTranslate(entry, "English body")).toBe(true);
    expect(canTranslate({ ...entry, titleKo: "금리 급등" }, "한국어 본문")).toBe(false);
    expect(canTranslate({ ...entry, titleKo: "금리 급등" }, null)).toBe(false);
    expect(canTranslate(entry, null)).toBe(true);
    expect(canTranslate({ ...entry, title: "금리 급등" }, null)).toBe(false);
    const headline = readerOfHeadline({ set: "kr", title: "한국은행 보도자료", summary: "기준금리를 동결했다", link: null, source: "한국은행", feed: "bok_press",
      publishedAt: null, fetchedAt: null }, 0);
    expect(canTranslate(headline, null)).toBe(false);
  });

  it("QA-410: 글자가 없는 글(숫자·기호뿐, 제목 없음)에는 번역 단추를 내지 않는다 — 제목 단추의 조건과 같게", () => {
    const entry = readerOfItem(item);
    expect(canTranslate({ ...entry, title: "+3.5% (2026-11-11)", titleKo: null }, null)).toBe(false);
    expect(canTranslate({ ...entry, title: "—", titleKo: null }, null)).toBe(false);
    expect(canTranslate({ ...entry, titleKo: "금리 급등" }, "12,345 / 67.8%")).toBe(false);
    // 글자가 있는 비한국어 글은 그대로 냅니다.
    expect(canTranslate({ ...entry, titleKo: "금리 급등" }, "Rates rose 3.5%")).toBe(true);
    expect(canTranslate({ ...entry, title: "Rates +3.5%", titleKo: null }, null)).toBe(true);
  });

  it("QA-410: 범위를 넘은 쪽의 빈 목록이면 마지막 쪽을 다시 묻는다 — 정말 글이 없거나 이미 마지막 쪽이면 묻지 않는다", () => {
    expect(rewindPage({ items: [], total: 15, page: 3, pages: 2 })).toBe(2);
    expect(rewindPage({ items: [], total: 3, page: 2, pages: 1 })).toBe(1);
    expect(rewindPage({ items: [], total: 0, page: 1, pages: 0 })).toBeNull();
    expect(rewindPage({ items: [], total: null, page: 4, pages: 2 })).toBeNull();
    expect(rewindPage({ items: [], total: 15, page: 2, pages: 2 })).toBeNull();      // 같은 쪽을 되풀이해 묻지 않음
    expect(rewindPage({ items: [1], total: 15, page: 3, pages: 2 })).toBeNull();
  });

  it("QA-410: 분류 카드의 색 — 정상이 하나라도 있을 때만 정상, 기록이 없으면 중립", () => {
    expect(tabTone({ ok: 3, danger: 1 })).toBe("danger");
    expect(tabTone({ ok: 3, warn: 1 })).toBe("warn");
    expect(tabTone({ ok: 1, neutral: 4 })).toBe("ok");
    expect(tabTone({ neutral: 4 })).toBe("neutral");
    expect(tabTone({})).toBe("neutral");
  });

  it("QA-410: 출처 고르기와 검색 이름표는 보기마다 — 블로그 보기에 waedge 해외 블로그, 사건 뉴스는 제목만 찾는다", () => {
    const sources = [{ kind: "blog", key: "blog.wolfstreet" }, { kind: "waedge", key: "waedge.blogs" }, { kind: "waedge", key: "waedge.brief" },
      { kind: "data", key: "krx" }];
    expect(sourceChoices(sources, "blog").map((row) => row.key)).toEqual(["blog.wolfstreet", "waedge.blogs"]);
    expect(sourceChoices(sources, "waedge").map((row) => row.key)).toEqual(["waedge.brief"]);
    expect(sourceChoices(sources, "wire")).toEqual([]);
    expect(searchLabel("blog")).toBe("검색(제목·요약)");
    expect(searchLabel("wire")).toBe("검색(제목·요약)");
    expect(searchLabel("rss-us")).toBe("검색(제목)");
    expect(searchLabel("rss-kr")).toBe("검색(제목)");
    expect(searchLabel("rss-world")).toBe("검색(제목)");
  });

  it("QA-403: 번역을 옮긴 모델은 저장본 포함 전부 — 목록이 없으면 이번에 부른 모델, 그것도 없으면 '번역 모델'", () => {
    expect(translatedBy({ model: null, models: ["gemini-3.5-flash-lite"] })).toBe("gemini-3.5-flash-lite");
    expect(translatedBy({ model: "claude-haiku-5-5", models: ["gemini-3.5-flash", "claude-haiku-5-5", "gemini-3.5-flash"] }))
      .toBe("gemini-3.5-flash · claude-haiku-5-5");
    expect(translatedBy({ model: "claude-haiku-5-5", models: [] })).toBe("claude-haiku-5-5");
    expect(translatedBy({ model: "claude-haiku-5-5" })).toBe("claude-haiku-5-5");
    expect(translatedBy({ model: null })).toBe("번역 모델");
  });

  // 서버는 제목 번역이 실패하면 오류를 남긴 채 본문을 이어 옮긴다. 수정 전에는 본문 번역이 있으면 무조건 단추를 내려, 제목만 실패한
  // 응답 뒤에는 팝업을 닫았다 다시 열어야 했다(QA-409의 거울상 — 독립 검토).
  it("QA-409: 제목 번역만 실패한 응답(본문은 옮겨짐) 뒤에도 단추를 남긴다 — 제목까지 옮겨졌거나 실패가 없으면 내린다", () => {
    const entry = readerOfItem(item);
    const titleFailed = { ok: false, titleKo: null, textKo: "한국어 본문", alreadyKorean: false };
    expect(offersTranslate(entry, "English body", titleFailed)).toBe(true);
    expect(offersTranslate(entry, "English body", { ...titleFailed, titleKo: "금리 급등" })).toBe(false);
    // 실패 없이 제목 번역이 비어 온 응답(서버가 옮길 제목이 없다고 봄)에는 다시 누를 것이 없다.
    expect(offersTranslate(entry, "English body", { ...titleFailed, ok: true })).toBe(false);
    // 이미 한국어 제목이 있는 글은 본문만 본다.
    expect(offersTranslate({ ...entry, titleKo: "금리 급등" }, "English body", titleFailed)).toBe(false);
  });

  it("QA-409: 번역 응답 뒤에도 옮길 본문이 남았으면 단추를 계속 낸다 — 본문이 옮겨졌거나 이미 한국어면 내린다", () => {
    const entry = readerOfItem(item);
    const partial = { textKo: null, alreadyKorean: false };       // 제목만 옮기고 본문은 실패한 응답
    expect(offersTranslate(entry, "English body", null)).toBe(true);
    expect(offersTranslate(entry, "English body", partial)).toBe(true);
    expect(offersTranslate(entry, "English body", { textKo: "한국어 본문", alreadyKorean: false })).toBe(false);
    expect(offersTranslate(entry, "English body", { textKo: null, alreadyKorean: true })).toBe(false);
    // 본문이 없거나 이미 한국어인 글은 제목 번역 응답 뒤 더 옮길 것이 없습니다.
    expect(offersTranslate(entry, null, partial)).toBe(false);
    expect(offersTranslate(entry, "한국어 본문", partial)).toBe(false);
    // 사건 뉴스(id 없음)는 목록이 준 요약이 본문입니다.
    const headline = readerOfHeadline({ set: "us", title: "Fed holds", summary: "The Committee decided.", link: null, source: "Fed", feed: "fed",
      publishedAt: null, fetchedAt: null }, 0);
    expect(offersTranslate(headline, null, partial)).toBe(true);
    expect(offersTranslate({ ...headline, text: null }, null, partial)).toBe(false);
  });
});

describe("보도자료·경제지(새 피드 묶음 — 정보 검색 계약 §6-1)", () => {
  it("헤드라인 보기마다 묶음 — 미국·한국 사건 뉴스와 세 번째 묶음 world", () => {
    expect(headlineSet("rss-us")).toBe("us");
    expect(headlineSet("rss-kr")).toBe("kr");
    expect(headlineSet("rss-world")).toBe("world");
    expect(headlineSet("blog")).toBeNull();
  });

  it("안내 글 — 사건 뉴스는 패킷의 재료(보관 7일), 새 묶음은 패킷에 들어가지 않음(보관 90일)", () => {
    expect(headlineViewText("us").note).toContain("11b_events");
    expect(headlineViewText("us").empty).toContain("7일");
    const world = headlineViewText("world");
    expect(world.note).toContain("모의 매매 패킷에는 들어가지 않습니다");
    expect(world.note).not.toContain("11b_events");
    expect(world.empty).toContain("90일");
    // 목록이 있을 때도 늘 보이는 안내 글에 보관 기간
    expect(world.note).toContain("보관 90일");
    expect(world.pager).toBe("보도자료·경제지");
  });

  it("시각 — 작성 시각(KST)이 있으면 그것, 없으면(시각 칸 없는 피드) 처음 받은 시각에 '받은 시각' 표시, 둘 다 없으면 '—'", () => {
    const base = { set: "world" as const, title: "t", summary: null, link: null, source: null, feed: "nikkei_asia" };
    expect(headlineTime({ ...base, publishedAt: "2026-11-14 09:30:00 KST", fetchedAt: "2026-11-14T01:00:00+00:00" })).toBe("2026-11-14 09:30 KST");
    expect(headlineTime({ ...base, publishedAt: null, fetchedAt: "2026-11-14T01:00:00+00:00" })).toBe("2026-11-14 10:00 KST (받은 시각)");
    expect(headlineTime({ ...base, publishedAt: null, fetchedAt: "2026-11-14T01:00:00+00:00", timeBasis: "fetched" })).toBe("2026-11-14 10:00 KST (받은 시각)");
    expect(headlineTime({ ...base, publishedAt: null, fetchedAt: null })).toBe("—");
  });

  it("링크·매체 — 사건 뉴스 칸(link·source)이 없으면 새 묶음 칸(url·publisher), 그것도 없으면 피드 키", () => {
    const row = { set: "world" as const, title: "t", summary: null, link: null, source: null, feed: "cnbc_finance", publishedAt: null, fetchedAt: null,
      url: "https://www.cnbc.com/a", publisher: "CNBC" };
    expect(headlineLink(row)).toBe("https://www.cnbc.com/a");
    expect(headlineSource(row)).toBe("CNBC");
    expect(headlineLink({ ...row, link: "https://example.org/b" })).toBe("https://example.org/b");
    expect(headlineSource({ ...row, publisher: null })).toBe("cnbc_finance");
    expect(headlineLink({ ...row, url: "javascript:alert(1)" })).toBeNull();
    const entry = readerOfHeadline({ ...row, summary: "요약" }, 0);
    expect(entry).toMatchObject({ url: "https://www.cnbc.com/a", sourceLabel: "CNBC", time: "—" });
  });
});
