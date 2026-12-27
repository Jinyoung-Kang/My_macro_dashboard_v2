# 정보 검색 계약 — 대상 키 · 경로 · 응답 모양 · 규칙 (2026-11-14, 단계 2 기준)

[ADR 0041](../adr/0041-info-search-watch.md)의 결정을 수집기·백엔드·화면이 같은 모양으로 구현하도록 고정한 계약입니다. 단계 3~5에서 칸을 **더하기만** 합니다
(지울 때는 이 문서와 ADR에 적음). 시각은 모두 UTC ISO(`YYYY-MM-DDTHH:MM:SS+00:00`, `datetime.astimezone(timezone.utc).isoformat(timespec="seconds")` —
문자열 정렬이 시간 순서와 같아야 함), 화면은 KST로 보입니다. 모르는 값은 `null`(0이나 빈 글로 채우지 않음).

## 1. 누가 무엇을 하나

| 층 | 하는 일 | 하지 않는 일 |
|---|---|---|
| 수집기 `services/search*.py` + `/live/search/*` | 대상 풀기(로컬 색인·Wikidata·SEC·DART 표), 출처 호출(공용 세션), 자기 표 읽기(사건 뉴스 관측치·`info_items`·거장 견해·13F 기관 목록), 합치기·같은 글 가리기·**2년 자르기**·**중국어 제목 거름**·**`.cn`·매체 제외 목록**·출처별 상태, 메모리 캐시 | DB에 쓰지 않음(단계 2). 검색어·경로를 로그에 남기지 않음(호스트만) |
| 백엔드 `feature/search` | 입력 검사(400), 등급(회원), 운영자 전용 줄 거르기(`CurrentUser.isOwner()`), 데모·`STORE_ONLY`면 `external=false`로 부름, 중계(`CollectorClient`) | 자르기·거르기 규칙을 다시 구현하지 않음(수집기가 원본) — 다만 운영자 전용 줄은 백엔드가 한 번 더 거름(이중 방어) |
| 화면 `/search` | 주소 상태, 기간 단추(받은 2년 묶음에서 화면이 자름 — 다시 부르지 않음), 날짜 묶음·정렬, 세 칸(xl 1280 이상 — lg 1024~1279는 두 칸이고 속성은 가운데 아래, 고른 줄의 미리 보기는 아래 시트, QA-420)·어두운 범위 토큰, 키보드 | 출처를 직접 부르지 않음 |

## 2. 대상 키(`e`)

| 모양 | 종류 | 예 | 풀기 |
|---|---|---|---|
| `us:<티커>` | company | `us:NVDA` | SEC 티커 표 → CIK·이름, Wikidata(CIK `P5531` 또는 이름) |
| `kr:<6자리>` | company | `kr:005930` | DART 고유번호 저장본(`kr.dart_corp_codes`) → 고유번호·이름, Wikidata(한국어 이름) |
| `cik:<10자리>` | institution | `cik:0001067983` | 13F 기관 목록(이름·운용자), Wikidata(이름) |
| `wd:<QID>` | person · company · institution · topic(사람·조직이 아닌 항목 — 개념·글 등, 대상으로 엶) | `wd:Q3195170` | Wikidata(라벨·별칭·설명·관계), 관계에 CIK·티커가 있으면 그 식별자도 |
| `topic:<글>` | topic | `topic:AI 반도체` | 풀지 않음 — 입력 그대로 구문 검색 |

- 키 글자: 티커는 영문 대문자·숫자·`.`·`-` 1~15자, 국내 코드는 숫자 6자리(영문이 섞인 새 코드는 아직 받지 않음 — DART 저장본도 숫자 6자리만), CIK는 10자리,
  QID는 `Q` + 0으로 시작하지 않는 숫자 1~12자리, `topic:`은 1~60자이고 제어 글자 없음. 그 밖은 400(세 층이 같은 문법).
- 같은 대상이 여러 키로 올 수 있습니다(예: `wd:Q182477`과 `us:NVDA`). 풀린 대상의 `ids`에 서로의 식별자가 실리고, 관심 대상 등록(단계 3)은 **대표 키**로 합니다 —
  상장사는 `us:`/`kr:`, 13F 기관은 `cik:`, 그 밖은 `wd:`, 주제는 `topic:`(응답의 `entity.key`가 대표 키).

## 3. 경로(백엔드 — 모두 회원, `GET`)

- 백엔드는 수집기 응답에 `"available": true`를 더해 그대로 돌려줍니다. 수집기에 닿지 못하면 `{"available": false, "message": "수집기에서 응답을 받지 못했습니다."}`
  (상세 화면 `DetailService.relay`와 같은 말). 입력이 틀리면 400(`support.InvalidRequestException`).
- 수집기 경로는 같은 이름의 `/live/search/<이름>`이고 백엔드가 `external`(데모·`STORE_ONLY`면 `false`)·`owner`(운영자면 `true`)를 붙입니다.

### 3-1. `GET /api/search/suggest?q=` — 치는 동안의 후보(외부 호출 없음)
- `q` 1~60자(앞뒤 공백 제거). 수집기 `GET /live/search/suggest?q=`가 **이미 가진 색인만**(DART 고유번호 저장본·SEC 티커 표의 저장본/메모리·13F 기관 목록·거장 목록·
  모의 유니버스 등 — 외부로 받지 않음) 찾아 최대 12개.
- 응답 `{ "items": [Candidate], "fetchedAt": iso }`

```
Candidate = {
  "key": "us:NVDA" | null,     // 2절의 키. 식별자가 없는 이름(거장·운용자 이름 등)은 null — 고르면 화면이 그 이름으로 3-2(resolve)를 부름
  "kind": "company" | "institution" | "person" | "topic",
  "name": "엔비디아",           // 보이는 이름(한국어가 있으면 한국어)
  "sub": "NVDA · 미국",          // 식별자 한 줄(티커·시장·CIK·'13F 기관'·'거장' 등) — 없으면 null
  "source": "sec" | "dart" | "13f" | "guru" | "universe" | "wikidata" | "topic"
}
```

### 3-2. `GET /api/search/resolve?q=` — Enter를 눌렀을 때의 후보(외부 호출 있음 — Wikidata 검색, 1시간 캐시)
- 3-1의 로컬 후보 + Wikidata `wbsearchentities`(한글이 있으면 `language=ko`, 아니면 `en` — 다른 언어 없음) 후보를 합쳐 최대 15개, 맨 끝에 언제나 `topic:<q>` 하나.
- Wikidata 후보 중 설명·라벨이 중국어뿐인 것은 뺍니다. 같은 대상(로컬 후보와 이름이 같고 Wikidata 설명이 회사·사람과 맞음)을 둘로 보이지 않게 합니다(완벽하지 않아도 됨 — 동명이인은 남김).
- 응답 `{ "items": [Candidate], "errors": {source: reason}, "fetchedAt": iso }`. 화면은 `topic`을 뺀 후보가 정확히 하나이고 이름이 입력과 같으면 바로 열고, 아니면 목록을 보입니다(자동으로 고르지 않음).

### 3-3. `GET /api/search/entity?e=` — 대상 풀기(외부 호출 있음 — Wikidata `wbgetentities`·SEC·DART 표, 하루 캐시)

```
{ "entity": Entity | null, "errors": {source: reason}, "fetchedAt": iso }

Entity = {
  "key": "us:NVDA",                  // 대표 키
  "kind": "company" | "institution" | "person" | "topic",
  "name": "엔비디아", "nameKo": "엔비디아" | null, "nameEn": "NVIDIA Corp" | null,
  "aliases": ["NVIDIA", "Nvidia", "엔비디아"],   // 검색식에 쓰는 별칭(ko·en만, 중국어 없음, 중복 없음)
  "description": "미국의 반도체 기업" | null,      // Wikidata 설명(ko 우선, 없으면 en)
  "ids": { "ticker": "NVDA"|null, "market": "us"|"kr"|null, "stockCode": "005930"|null,
           "cik": "0001045810"|null, "dartCorpCode": "00126380"|null, "wikidata": "Q182477"|null },
  "links": [Link],                    // 연결 탭(가진 것만 — 단계 2는 Wikidata 관계 + 13F 운용자↔기관)
  "sources": ["sec", "wikidata"]      // 이 대상을 푸는 데 쓴 출처
}
Link = { "relation": "owner_of" | "owned_by" | "founded_by" | "founder_of" | "employer" | "employee" | "ceo" | "ceo_of"
                     | "parent" | "subsidiary" | "manager" | "managed_by",
         "key": "wd:Q…" | "cik:…" | "us:…" | null,  // 누르면 넘어갈 대상(없으면 null — 누르면 그 이름으로 3-2를 부름)
         "name": "…", "kind": "company"|"institution"|"person"|null, "source": "wikidata" | "13f" }
```

- 관계 이름: `owner_of`(P1830 소유) · `owned_by`(P127) · `founded_by`(P112) · `founder_of`(P112 역) · `employer`(P108 — 사람의 소속) · `ceo`(P169 — 회사의 대표) ·
  `parent`(P749) · `subsidiary`(P355) · `manager`(13F 기관의 운용자) · `managed_by`(운용자의 기관). 관계 대상의 이름은 ko·en 라벨만.
- `topic:` 키는 외부를 부르지 않고 `{kind:"topic", name:<글>, aliases:[<글>], ids 모두 null, links: []}`.
- DART 고유번호를 찾지 못한 국내 종목의 `errors`: 저장본을 읽었는데 그 종목이 없으면 `dart`("DART 고유번호 저장본에 이 종목이 없음" — ETF·우선주 등, 다시 물어도 같음), 저장본이 없거나 읽지 못했으면 `dart_store`("DART 고유번호 저장본을 읽지 못함" — 다시 물으면 달라짐, 관심 대상 등록은 `partial`). 한국 거래소 코드가 있는 `wd:` 항목도 저장본을 읽지 못하면 `dart_store`를 남기고(국내 상장사인지 확인하지 못함 — 60초 캐시), 공시 탭 DART 줄은 빼지 않고 `error`(2026-11-15 QA-429).

### 3-4. `GET /api/search/feed?e=&tab=` — 결과(2년 묶음 한 번에)
- `tab`: `timeline` · `news` · `posts`(운영자) · `filings`(단계 4 — 7절) · `research`(단계 4 — 7절, 단계 2·3에서는 빈 목록 + 상태 `later`). 보유·연결 탭은 이 경로를 쓰지 않음
  (보유는 기존 13F 경로, 연결은 3-3의 `links`).
- 기간 인자 없음 — 응답은 **오늘(KST)부터 2년 안의 줄 전부**이고 화면이 7일·30일·1년·2년으로 자릅니다.

```
{
  "entityKey": "us:NVDA",
  "tab": "news",
  "items": [FeedItem],                     // 작성 시각(없으면 받은 시각) 최근부터, 2년 안만
  "sources": [SourceStatus],               // 출처마다 한 줄 — 실패를 빈 목록으로 숨기지 않음
  "window": { "from": "2024-11-14", "to": "2026-11-14" },   // KST 날짜
  "rangeCounts": { "7d": n, "30d": n, "1y": n, "2y": n },   // 받은 자료 기준
  "olderOnlyLatest": "2023-05-02" | null,  // 2년 안에 하나도 없고 출처가 2년보다 오래된 줄만 줬을 때 그중 가장 최근 날짜(KST)
  "pending": false,                        // 받는 중인 출처가 있으면 true(단계 5 Finviz) — 화면은 몇 초 뒤 다시 부름
  "watchAsOf": iso | null,                 // 관심 대상이 모은 글(6절)을 읽기 직전 시각 — 그 출처가 돌지 않았거나 읽지 못했으면 null(QA-1011, '봤음'의 asOf)
  "fetchedAt": iso
}

FeedItem = {
  "id": "…",                 // 같은 글 가리기 키(정규화 원문 주소 해시, 없으면 제목 키)
  "kind": "news" | "headline" | "post" | "opinion" | "wire" | "filing" | "research",
  "title": "…",
  "url": "https://…" | null, // 원문(구글은 경유 주소 그대로, Bing은 인자에서 꺼낸 원문)
  "publisher": "Reuters" | null,
  "publisherDomain": "reuters.com" | null,
  "publishedAt": iso | null,
  "timeBasis": "published" | "fetched",   // fetched = 처음 받은 시각(시각 칸 없는 피드)
  "source": "google_ko" | "google_en" | "bing" | "yahoo" | "naver" | "infomax" | "event_news" | "info" | "guru" | "wire",
  "lang": "ko" | "en" | null,
  "summary": "…" | null,      // 출처가 준 요약(짧은 상한 300자) — 본문 아님
  "readerId": "…" | null      // 수집 글(info_items)의 id — 운영자 화면의 원문 팝업용, 그 밖에는 null
}

SourceStatus = {
  "source": "google_ko",
  "label": "구글 뉴스(한국어)",
  "status": "ok" | "empty" | "error" | "cached" | "skipped" | "owner_only" | "offline" | "later" | "pending" | "server_only",
  "count": n,                       // 이 출처 줄로 결과에 남은 수(거르고 같은 글을 합친 뒤 — 상태 줄 건수의 합 = 줄 수)
  "dropped": { "old": n, "noTime": n, "chinese": n, "excluded": n, "duplicate": n },   // 거른 건수와 같은 글로 합친 수(받은 자료 기준)
  "message": "…" | null            // 실패 사유·안내(경로·검색어 없이)
}
```

- `dropped.duplicate`(QA-437 — 2026-11-15): 거른 뒤 남았지만 같은 글(4절 규칙 4)이 우선순위가 앞선 줄(다른 출처, 또는 같은 출처의 앞 줄)에 있어 그 줄로
  합친 수. 받은 줄 = `count` + `dropped`의 합. 상태는 거른 뒤 남은 줄이 있으면 모두 합쳤어도 `ok`(캐시면 `cached`), 하나도 없을 때만 `empty` — 관심 대상
  수집이 같은 기사를 모아 두었을 때 줄을 준 Finviz·Bing이 '결과 없음 · 0건'으로 보이지 않게. 합치는 우선순위는 그대로. 결과 경로만(연결 경로 7-5의 상태 줄에는
  없음). 화면은 '같은 글이라 다른 줄과 합침 n건'을 '뺀 줄' 목록 앞에 따로 적습니다. 합친 수는 그 탭의 응답 안에서 세므로 같은 출처라도 탭마다 다릅니다 — 관심 대상 수집은
  탭에 맞는 종류만 섞어(7-6) 타임라인에서는 뉴스 줄에 더해 실시간 공시 출처(`sec`·`sec_fts`·`dart`)와 같은 접수라 합친 공시 줄도 세어 뉴스 탭보다 큽니다(설계대로 — 운영 확인 2026-11-15).

- 출처와 탭: `news` = 구글(ko·en)·Bing·사건 뉴스 저장본(`news_headline`·`kr_news_headline` — 보관 7일), 종목이면 Yahoo(`relatedTickers`에 그 티커가 있는 줄만)·네이버 종목 뉴스·
  연합인포맥스. `posts`(운영자) = 수집 글(`info_items`의 블로그·waedge — 제목·한국어 제목·요약·본문에서 별칭 찾기, 건수 상한 200·문 시간 상한)·거장 견해. 속보(`wire`)는
  운영자에게만 `timeline`·`news`에 섞습니다. `timeline` = 그 대상에 허락된 모든 탭의 합.
- 운영자 전용 줄(`source` = `info`·`guru`·`wire`)은 백엔드가 회원에게서 지웁니다(상태 줄은 `owner_only`, 건수 0). `posts` 탭을 회원이 부르면 403.
- `external=false`(데모·`STORE_ONLY`): 외부 출처는 부르지 않고 상태 `offline`, 저장본·캐시만.
- 캐시: 출처마다 성공 15분·실패 60초(결과 전체 캐시는 없음 — 운영자 전용 출처는 운영자 요청에서만 부름). `external=false`는 캐시를 읽기만 하고 쓰지 않습니다.
  대상 풀기는 하루(캐시 키에 `external` 포함), resolve는 1시간.

## 4. 규칙(수집기가 원본 — 시험으로 고정)

1. **2년 자르기**: 창 시작 = 오늘(KST) − 2년의 날짜 00:00 KST. 작성 시각이 창 시작보다 이르면 `dropped.old`(가장 최근 날짜를 기억 — `olderOnlyLatest`),
   시각을 모르면(정기 피드의 처음 받은 시각도 없으면) `dropped.noTime`. 미래 시각(지금 + 1일 넘음)은 시각 모름으로 봅니다.
2. **중국어 제목**: 제목에 한글(가-힣)이나 가나(ぁ-ヿ)가 하나라도 있으면 남김. 가나가 없어도 일본 법인·단체 형태(`株式会社`·`有限会社`·`合同会社`·`合資会社`·`合名会社`·
   `相互会社`·`特定目的会社`, 그리고 중국어 글에 같은 꼴로 나오지 않는 `独立行政法人`·`信用金庫`·`中央金庫`·`信用組合`·`協同組合`·`連合会` — 이름 앞·뒤이거나 앞이나 뒤 글자가 한자가 아닐 때만. 앞뒤가 모두 한자면 `…劳动合同会社保…`처럼 중국어 낱말 경계에 걸친 것)나
   일본 전용 한자(JIS 1수준 한자 가운데 중국 간체 GB 2312·번체 Big5·홍콩 HKSCS 어느 표에도 없는 글자 전부 213자 — 신자체·국자, `search_rules.JA_ONLY_KANJI`, 시험이 JIS 1수준을 풀어 대조)·`々`가 있으면 일본어로 보고 남김(QA-441 — 한자로만 쓴 GLEIF 일본 법인명).
   다만 간체 전용 글자(GB 2312에만 있고 cp932·Big5에 없는 글자 — `search_rules.is_simplified_only`)가 하나라도 있으면 이 표지를 보지 않음(일본 회사 이름 `…株式会社`나
   신자체를 그대로 옮겨 쓴 간체 중국어 글). 그렇지 않고 한자(一-鿿) 2자 이상이고 한자 / (한자 + 라틴 글자) ≥ 0.3이면 뺌(`dropped.chinese`).
   한국어 제목의 한자(예: `이재용 회장, 日 R&D`)와 일본어 제목은 남아야 함(시험). 연결 탭 이름(GLEIF·Wikidata)에도 같은 규칙.
   받아들인 한계(2차 검토 지적, 시험으로 고정): 나열하지 않은 형태(`学校法人`·`医療法人`·`投資法人` 등 — `投資法人`은 대만 글의 '法人'과 겹쳐 넣지 않음)만 쓰고
   일본 전용 한자도 없는 일본 이름은 중국어로 봄. 반대로 일본 전용 한자(상표 `楽天` 등)나 이름 뒤의 법인 형태를 그대로 옮겨 쓴 번체 중국어 글은 간체 전용 글자 같은
   가르는 글자가 거의 없어(번체 꼴은 대부분 JIS 2수준에 있음) 남음.
3. **매체 제외**: 매체 도메인이 `.cn`으로 끝나거나, 제외 목록의 도메인과 점 경계로 같으면(`host == d` 또는 `host.endswith("." + d)`), 또는 매체 이름이 목록의 이름과
   대소문자 무시 완전 일치면 뺌(`dropped.excluded`). 처음 목록은 진행 기록 '매체 제외 목록의 처음 값'(코드 상수), 사용자가 더하는 표는 단계 3.
   도메인은 구글 `<source url>`의 호스트, Bing은 링크 인자 `url`의 호스트, 그 밖은 링크 호스트. 국제화 도메인은 대조할 때 punycode(`xn--`)로 맞춥니다(단계 3 —
   화면·백엔드가 사용자 제외 도메인을 그 모양으로 저장).
4. **같은 글**: 원문 주소가 있으면 `info_text.item_id(url)`, 경유 주소(구글)뿐이면 `re.sub(r"\W+", "", title.lower())[:24]`. 먼저 온 것(출처 우선순위: 저장본 > Yahoo·네이버 >
   Bing > 구글)을 남깁니다.
5. **검색식**: 따옴표 구문을 ` OR `로 묶음. 한국어 판(구글 `hl=ko&gl=KR&ceid=KR:ko`)은 한글 이름·한글 별칭, 영어 판(`hl=en-US&gl=US&ceid=US:en`)은 영문 이름·영문 별칭.
   네 글자 미만의 별칭과 티커는 자유 검색어에 넣지 않음(티커는 종목 뉴스 출처에만). 대상의 이름 자체는 길이와 상관없이 넣음(예: '카카오' — 이름까지 빼면 묻지 못함). 별칭은 판마다 최대 4개(긴 이름 우선). 구글에는 `after:<창 시작 날짜>`를 붙입니다(믿지 않고 1번으로 다시 자름).
   **Bing은 예외**(단계 3, 서버 실측 2026-11-14 — `"A" OR "B"` 모양과 아주 흔한 한 단어 `NVIDIA`에 0건, 여러 단어 구문·한글 이름에는 줌): 판마다 따옴표 구문 하나를
   묻고(여러 단어 구문 먼저, 같으면 위 순서), 0건이면 다음 구문으로 한 번 더(판마다 최대 2번, 실패하면 다시 묻지 않음 — `search_sources.bing_queries`).
   미국 종목의 영어 판은 한 단어 구문에 티커를 따옴표 밖에 붙임(`"NVIDIA" NVDA` — 서버 실측 `"NVIDIA"` 0건·`"NVIDIA" NVDA` 9건·`"Apple" AAPL` 12건; 티커는 검색을 넓히지 않고 좁힘).
6. **로그**: 검색어·경로·인자를 남기지 않음. 오류 글은 호스트와 상태 코드만(`http.host_of`).

## 5. 화면

- 주소: `/search?q=<글>`(후보 보기) · `/search?e=<키>&tab=<탭>&range=<7d|30d|1y|2y>`(기본 탭 `timeline`, 기본 기간 `30d`). 대상을 바꾸면 기록에 쌓고(뒤로 가기),
  탭·기간은 바꿔 씀.
- 고른 기간에 없으면 '이 기간에는 자료가 없습니다' + 더 넓은 기간 단추(그 기간의 건수와 함께), 2년 안에 없으면 '최근 2년 안의 자료가 없습니다'(+ `olderOnlyLatest`가 있으면
  '가장 최근 자료: YYYY-MM-DD'). 답한 출처(ok·cached·empty)가 하나도 없으면 '받은 출처가 없어 최근 2년 안의 자료가 있는지 모릅니다', 받지 못한 출처(error·offline·
  pending·server_only)가 있으면 안내에 그 출처를 적은 한 줄을 덧붙입니다(실패를 '없음'으로 보이지 않게 — 지시문 §8).
- `timeBasis`가 `fetched`인 줄은 시각 옆에 '받은 시각'.
- 보유 탭: 회사는 `GET /api/guru/holders?q=<티커 또는 이름>`, 기관은 `GET /api/sec13f/portfolio?cik=` — 가장 최근 보고가 2년보다 오래면 같은 안내.
- 출처 상태 줄: `sources`를 그대로(이름 · 상태 글 · 건수 · 거른 건수), 색만으로 구분하지 않음.

## 6. 단계 3 — 새 피드 묶음 · 관심 대상 · 매체 제외 표 (2026-11-14 추가)

### 6-1. 새 피드 묶음(수집기 flex 태스크 `search_feeds`)

- 피드 12개(ADR 0041 결정 8 — FXStreet 뺌). 모듈은 `services/news.py`의 `FEEDS`·`KR_FEEDS`와 **다른 모듈·다른 이름**(예: `services/search_feeds.py`의 `SEARCH_FEEDS`) —
  사건 뉴스 시험(`CADENCES` 키 = `FEEDS ∪ KR_FEEDS`, `NewsFeedsParityTest`)과 패킷에 섞이지 않게. `news.Feed`·조건부 요청(`fetch_feed_conditional`)은 재사용하고,
  피드 읽기는 자체 파서(`search_feeds.parse` — feedparser 직접)를 씁니다: `news.parse_feed`는 시각 없는 글을 버려 Nikkei가 통째로 빠지고, 요약에 본문 칸
  (`content:encoded`)을 2,000자까지 고릅니다. 간격 규칙(다음 시각·하한·물러남)은 `tasks/search_feeds`에 따로 둡니다(`news_feeds.CADENCES`는 사건 뉴스만).
- 받기: ADR 0040과 같은 flex 방식(피드마다 `fetch_schedule`의 `search_feeds/<피드>` 줄, 무작위 간격, 처음엔 2~25분 흩기, 하한 10분, 거부되면 그 피드 간격 두 배(최대 8배),
  같은 호스트는 차례로 2~5초 + 세션 간격 — CNBC 두 피드). 간격(분): 연준·ECB·영란은행 120~240, BBC 90~180, Economist 180~360, Bloomberg·CNBC 금융 60~120,
  CNBC 세계 90~180, Nikkei Asia 60~120, MarketWatch·Benzinga 45~90, Seeking Alpha 30~60. 로컬에서도 돕니다(공용 세션 — 사건 뉴스와 같음).
- 저장: 새 관측치 데이터셋 `search_feed_headline`(엔티티 = 같은 글 키 — 원문 주소 `info_text.item_id`, 없으면 제목 키), payload
  `{title, summary(description·summary만, 300자 — 본문 칸 안 씀), url, publisher(매체 이름 — 피드 설정의 이름), publisherDomain, feed(피드 키), publishedAt|null,
  fetchedAt(처음 받은 시각), timeBasis(published|fetched), lang:"en"}`. 2년 밖·중국어 제목은 넣지 않음. 보관 90일(정리 태스크). 상태 저장본 `search.feeds.status`
  (사건 뉴스 상태와 같은 피드별 줄). 데이터셋 이름은 `catalog.py`·`Datasets.java` 둘 다.
- 쓰는 곳: 정보 검색 `feed`의 저장본 출처(`source:"feeds"`, 라벨 '보도자료·경제지 피드' — 회원에게도), 첫 화면 최근 글(6-4), 관심 대상 대조(6-3).
  **모의 매매 패킷은 읽지 않음**(백엔드 `feature.paper`가 이 상수를 참조하지 않는다는 구조 시험 + 고정본 불변).
- 정보 수집 화면: 출처 표(`InfoSources`)에 한 줄(분류 뉴스·글, 종류 rss, 접근 공식 RSS), 뉴스·글 화면의 사건 뉴스 보기 옆에 세 번째 보기 '보도자료·경제지'
  (백엔드 `InfoService.headlines`의 `set` = `us`·`kr`·`world`).

### 6-2. 표(V37 — `db/migrations/V37__search_watch.sql`, 여러 번 실행해도 안전)

| 표 | 쓰는 쪽 | 칸 |
|---|---|---|
| `search_watches` | 백엔드 | `id bigserial PK`, `user_id bigint FK users ON DELETE CASCADE`, `entity_key text`, `kind text`, `name text`, `aliases jsonb`(문자열 배열), `ids jsonb`, `created_at timestamptz`, `last_seen_at timestamptz`, `UNIQUE(user_id, entity_key)` |
| `search_media_excludes` | 백엔드 | `id bigserial PK`, `kind text`(`domain`·`name`), `value text`(도메인은 소문자 호스트, 이름은 그대로), `note text`, `created_at timestamptz`, `UNIQUE(kind, lower(value))` |
| `search_watch_items` | 수집기 | `entity_key text`, `item_id text`, `kind text`, `title text`, `url text`, `publisher text`, `publisher_domain text`, `source text`, `lang text`, `summary text`, `published_at timestamptz NULL`, `first_seen_at timestamptz NOT NULL`, `added_at timestamptz NOT NULL DEFAULT clock_timestamp()`(V45 — 표에 넣은 시각, 새 글·알림의 기준), `PRIMARY KEY(entity_key, item_id)`, 색인 `(entity_key, coalesce(published_at, first_seen_at) DESC)`·`(coalesce(published_at, first_seen_at))`(2년 정리용) |
| `fetch_budgets` | 수집기 | `host text`, `purpose text`(`watch`·`search`), `budget_day date`, `budget_used int`, `updated_at`, `PRIMARY KEY(host, purpose)` — 즉석 검색·관심 대상의 호스트별 하루 예산(정기 polite 예산 `fetch_hosts`와 따로, 날이 바뀌면 그 줄을 0부터). `search` 용도는 단계 5(Finviz)부터 씀 — 단계 3의 즉석 검색은 사용자당 새로 받기 10분 1번과 같은 키 호출 묶기로만 막음 |

구현에서 더한 제약: `search_watches.kind`는 `company·institution·person·topic` CHECK, `aliases`는 배열 CHECK, `last_seen_at NOT NULL DEFAULT now()`,
`search_media_excludes.value`는 빈 글 CHECK, `fetch_budgets.budget_used >= 0`.

수집기는 `search_watches`·`search_media_excludes`를 읽기만 합니다(ADR 0008 — `paper_settings` 선례). 소유 시험 둘(`test_table_ownership.py`·`ArchitectureRulesTest`)을 함께 고칩니다.

### 6-3. 관심 대상 정기 수집(수집기 polite 태스크 `search_watch` — 서버에서만)

- 태스크 깨는 간격 `Cadence(20, 40)`분(본문이 끝난 뒤부터 재고 polite 틱 지연이 더해짐), 한 번에 때가 된 대상 최대 6개(하루 약 250곳 — 대상마다 3~8시간을 운영자
  상한 50곳까지 지킴, 서버 상한 100곳을 다 채우면 차례가 밀려 대상마다 9~10시간쯤). 처리량 상한이 먼저 걸려 구글은 하루 많아야 약 500건이고, Bing은 0건이라 두 번째
  구문을 묻는 일이 잦으면 예산이 바닥날 수 있음. 보낼 질의가 없는 대상(따옴표·공백뿐인 주제)은 예산·간격을 쓰지 않음. 대상마다 다음 시각은 `fetch_schedule`의 `search_watch/<대표 키의 md5 앞 16자>` 줄에 3~8시간(180~480분) 무작위 —
  줄 이름에 대표 키를 그대로 두지 않음(회원의 `topic:` 글이 운영자 메커니즘 화면에 드러나지 않게, ADR 0041 결정 12). 처음 등록된 대상(줄 없음)은 다음 깨기에서
  바로, 그다음 오래 기다린 대상. 여러 사용자가 같은 대상을 등록해도 한 번(대표 키 기준). 등록 표에는 이름 하나와 별칭만 있어, 등록 때의 이름 둘(한·영)은 별칭 앞쪽에서
  되살립니다(`watch_entity` — 즉석 검색과 같은 검색어).
- 한 대상의 처리: ① 저장본 대조(외부 0건 — 새 피드 묶음 90일·사건 뉴스 7일·속보·수집 글에서 별칭이 든 글: 영문은 단어 경계, 한글은 포함, 4글자 미만 별칭 안 씀)
  ② 외부 질의 — 구글 뉴스(한국어·영어 판)·Bing 뉴스(판마다 구문 하나, 0건이면 다음 구문으로 한 번 더 — 4절 규칙 5), 요청 사이 2~5초. 요청마다(Bing의 두 번째
  구문 포함) 호스트 하루 예산(`fetch_budgets`, purpose `watch`, KST 날짜): `news.google.com` 600·`www.bing.com` 600. 예산이 없으면 그 질의는 보내지 않고 그 대상은
  저장본 대조만 한 뒤 다음 시각을 잡음. 단계 4부터 SEC·DART, 단계 5부터 Finviz.
- 넣을 때 4절의 2년·중국어·`.cn`·매체 제외(코드 상수 + `search_media_excludes`)를 적용. 저장 id는 원문 주소면 `info_text.item_id(url)`, 경유 주소(구글)면 그
  기사 경로(`/rss/articles/<id>`, 인자 없음)의 같은 해시, 주소가 없으면 전체 제목의 해시 — 4절 규칙 4의 제목 앞 24자(한 요청 안의 임시 키)는 2년 보관 키로 쓰지
  않음(앞 24자가 같은 다른 기사를 막지 않게). 경유 주소·주소 없는 줄은 같은 실행이나 그 대상의 저장본에 전체 제목이 같은 글이 있으면 넣지 않음. 이미 있는 글은 처음
  받은 시각 그대로. 작성 시각이 없는 저장본 글(Nikkei 등)의 처음 받은 시각은 그 글을 처음 받은 시각.
- 넣은 시각(`added_at`, V45 — 2026-11-25 QA-1012): 수집기는 이 칸을 주지 않고 DB 기본값(넣는 순간)이 듭니다. 새 글 수·알림(6-4·9-5)의 '본 뒤·알린 뒤에 들어온 글'은
  이 칸으로 가립니다 — 처음 받은 시각(`first_seen_at`)은 화면의 '받은 시각'과 화제(9-2)에만 씁니다(작성 시각 없는 저장본 글은 넣는 순간 이미 몇 시간 전의 값이고,
  한 번 깰 때의 줄은 모두 깨기 시작 시각이라 '들어온 시각'이 아님). V45 전에 있던 줄은 `added_at = first_seen_at`.
  예외 하나(2026-11-25 QA-1013): 경유 주소(구글) 줄이 먼저 들어온 기사를 다음 회차에 원문 주소로 받으면 id가 달라 행이 하나 더 들어가는데, 그 원문 행의
  `added_at`은 전체 제목이 같은 경유 행(여럿이면 가장 먼저 들어온 것)의 값을 이어받고 `first_seen_at`도 그보다 늦지 않게 둡니다 — 같은 기사가 새 글 수·알림에
  한 번 더 들지 않게(경유 행은 지우지 않음. 둘 다 아직 보지 않았으면 새 글 수에는 두 행이 함께 셈).
- 정리: KST 하루 한 번 — 더는 아무도 등록하지 않은 대상의 글(그 대상의 일정 줄이 마지막으로 고쳐진 뒤 7일 유예, 일정 줄도 함께)·2년 지난 글. 제외 목록이 바뀌었을
  때(과정이 처음 깰 때 포함) 그 목록에 걸리는 매체의 글. 정리 문장은 10초 상한, 실패하면 실행 기록에 '정리 못 함'만 적고 수집은 이어 감.
- 판정: 저장본·외부 질의가 일부 실패하면 받은 것은 넣고 `Partial(failed)`. 하루 예산으로 보내지 않은 질의는 출처의 끊김이 아님 — 보낸 요청이 모두 성공했으면 '정상',
  하나도 못 보낸 깨기는 직전 판정이 정상(또는 없음)일 때만 '정상'(아니면 `Partial(unsent)` — 직전 판정 그대로). 태스크 시간 상한(600초)으로 남긴 대상이 있으면 `Partial(unsent)`.
- `POLITE_FETCH_ENABLED`가 꺼진 곳(로컬·QA)에서는 태스크가 돌지 않음(외부·표 읽기 0건 — 시험).
- 출처 표 `InfoSources`에 한 줄(접근 '공식 RSS·검색' — 화면 `/search`), 태스크 수 +2(`search_feeds`·`search_watch`).

### 6-4. 경로(백엔드)

| 경로 | 등급 | 내용 |
|---|---|---|
| `GET /api/search/watch` | 회원 | 내 관심 대상 `{available, items:[{id, key, kind, name, createdAt, lastSeenAt, newCount}], limits:{mine, max, serverUsed, serverMax}, collecting:boolean}` — `newCount` = 마지막으로 본 뒤 표에 들어왔고(`added_at > last_seen_at` — V45, QA-1012. 그 전에는 `first_seen_at`이라 늦게 들어온 저장본 글이 빠졌음) 작성 시각(모르면 처음 받은 시각)이 `last_seen_at`의 24시간 전과 등록 시각 가운데 늦은 것보다 늦은 글 수(등록 직후 첫 수집의 2년치·등록 전 글이 '새 글'이 되지 않게, 늦게 잡힌 어제 기사는 셈). 회원에게는 운영자 전용 출처(`info`·`guru`·`wire`)에서 온 글을 세지 않음. `collecting` = 서버 정기 수집이 켜진 곳인지(수집기 `/live/search/excludes`의 `politeEnabled` — 10분 캐시, 모르면 null) |
| `POST /api/search/watch` | 회원(데모·`store_only` 403) | `{key}` → 백엔드가 수집기 `entity`로 이름·별칭·식별자를 풀어 저장(별칭은 대상의 것만, 최대 12개). 상한: 회원 10·운영자 50, 서버 전체 서로 다른 대표 키 100 — 넘으면 409(reason `user_limit`·`server_limit`). 이미 있으면(다른 키로 같은 대상을 보내도 대표 키로 찾아) 200(`created:false`). 찾지 못하면 409(`unresolved` — 아래 오류 없이 풀지 못함, `wikidata` 오류가 'Wikidata에 이 항목이 없음'(수집기 `WD_MISSING` — 다시 물어도 같음, 백엔드 시험이 대조)이면 그것도), 수집기에 닿지 못하면 503(reason 없음 — `topic:` 키는 풀기 없이 키의 글로 등록), 풀기가 일부 실패(`entity`·`wikidata`·`sec`·`dart_store` 오류)하면 — 그 실패로 대상을 풀지 못했어도(`wd:` 키의 Wikidata 거부·풀기 시간 상한 등 `entity:null`) — 503(`partial` — 저장하지 않음, 본문에 `failed:[{source, message}]` — 그 오류 키와 수집기 사유를 받은 순서대로, 사유가 문자열이 아니거나 비었거나 주소가 섞이면 `null`, 등록을 막지 않는 오류(`dart` 등)는 넣지 않음. `message`는 받지 못한 출처와 상관없이 같은 앞머리('대상 정보를 다 받지 못했습니다(일부 출처가 늦거나 실패함)')에 다시 해 볼 때를 붙임 — 시점을 약속하지 않고 '사유가 풀린 뒤'(시간 초과 같은 일시 실패는 1분쯤 뒤, 수집기가 거부(429·403)로 호출을 멈춘 출처는 멈춘 시간이 지난 뒤, 설정 문제는 고친 뒤), `dart_store`가 섞이면 저장본을 다시 읽을 수 있을 때까지 같다고 함(화면도 같은 글 — 화면 시험 `infoSearchWatchPartialParity`가 백엔드 상수와 대조). 화면은 `failed`를 속성 칸과 같은 출처 이름으로 '받지 못한 출처: Wikidata(거부됨 — … · 5분 동안 이 출처 호출을 멈춤), DART(DART 고유번호 저장본을 읽지 못함)'처럼 사유를 괄호에 묶고 출처를 쉼표로 이어 적고(사유 안의 '·'·'—'가 출처 사이 구분과 섞이지 않게), `failed`가 없으면 `message` 그대로) |
| `DELETE /api/search/watch/{id}` | 회원(자기 것만) | 지움 |
| `POST /api/search/watch/{id}/seen` | 회원(자기 것만) | 선택 본문 `{asOf: iso}` — `last_seen_at = min(now(), asOf)`, 본문이 없으면 `now()`. 이미 적힌 값보다 앞이면 그대로(뒤로 돌리지 않음), 읽히지 않는 `asOf`는 400. 화면이 그 대상의 타임라인 결과를 받아 그렸을 때(받지 못했으면 보내지 않음) 그 결과의 `watchAsOf`를 `asOf`로 보냄(2026-11-25 QA-1011 — 그 전에는 늘 `now()`라, 결과를 읽은 뒤 정기 수집이 넣은 글이 화면에 보이지 않은 채 새 글 수·알림에서 사라졌음) |
| `GET /api/search/recent` | 회원 | 첫 화면 — 새 피드 묶음 최근 30건(운영자는 속보 최근 20건을 더함) `{available, items:[FeedItem], errors:{출처: 사유}(없으면 빈 객체), fetchedAt}` — 화면은 `errors`가 있으면 '읽지 못한 출처'를 보이고, 비었어도 '없음'이라 하지 않음 |
| `GET /api/search/excludes` | 회원 | 매체 제외 목록 `{available, seed:[{kind, value, group}]|null, added:[{id, kind, value, note, createdAt}]|null}` (수집기 `/live/search/excludes`는 `fixedRules`·`politeEnabled`를 더 주지만 백엔드는 넘기지 않음) |
| `POST /api/search/excludes` · `DELETE /api/search/excludes/{id}` | 운영자 | 사용자가 더하는 제외 매체(도메인 — 소문자 ASCII 호스트, 국제화 도메인은 punycode · 이름 — 앞뒤 공백만 떼고 그대로, 80자). 같은 값을 다시 넣으면 200(`created:false`) |

- `feed`의 저장본 출처에 `watch`(그 대상의 `search_watch_items`, 라벨 '관심 대상 수집')와 `feeds`(6-1)를 더합니다. 모은 글 가운데 속보·수집 글에서 온 줄은 운영자에게만
  `source` = `wire`·`info` 그대로 보이고(회원에게는 지움), 뉴스 탭에는 수집 글·거장 견해에서 온 줄을 넣지 않음(글 탭의 것). 모은 글의 건수는 출처 상태 줄 `watch`에 셈
  (상태 줄 건수의 합 = 줄 수). 경유 주소(구글) 줄은 합칠 때 맨 뒤로 보내 같은 기사의 원문 주소 줄이 남게 함.
- `feed?refresh=1`은 캐시를 건너뛰는 '지금 새로 받기'(사용자당 10분에 1번 — 넘으면 캐시 그대로 + 응답 최상위 `refreshNote`에 안내 한 줄, 새로 받았으면 null,
  refresh를 묻지 않으면 칸 없음). 수집기에 닿지 못한 새로 받기는 한 번으로 세지 않음. 데모·`store_only`는 새로 받지 않고 한도도 쓰지 않음.
- 주제 키는 앞뒤 공백을 떼고 가운데 이어진 공백을 하나로(수집기 `clean_query`와 같은 키 — 등록·정기 수집·결과가 같은 키).

## 7. 단계 4 — 공시 · 리서치 · 연결 보강 (2026-11-14 추가)

지시문 4.2·4.5와 단계 0 실측(진행 기록 '서버 실측')이 근거입니다. 모두 **공식 API·라이브러리 길**(공용 세션 — 로컬에서도 나감)이고 스크래핑은 없습니다. 출처마다 성공 15분·실패
60초 캐시(3-4와 같음), `external=false`면 캐시만(`offline`). 검색어·경로·인자는 로그에 남기지 않습니다(호스트만). **모의 매매 입력이 아닙니다.**

### 7-1. 시각 칸 — `timeBasis: "date"`(더함)

날짜만 아는 출처(DART 접수일, EDGAR 전문 검색 `file_date`, 네이버 리포트 날짜, 거장 견해 기준일 — QA-439)는 `publishedAt` = 그 날짜의 그 출처 달력 00:00(DART·네이버·거장 견해 = KST `+09:00`,
SEC = 미국 동부 — `zoneinfo('America/New_York')`)을 UTC ISO로 바꾼 값, `timeBasis: "date"`. 2년 자르기·정렬은 그 값으로 하고, 화면은 날짜만(`YYYY-MM-DD`) 보입니다.

### 7-2. 공시 탭(`filings`) — 대상 종류: 기업·기관·사람(주제는 탭 없음, `timeline`에도 공시 출처 없음)

| source | label | 언제 부름 | 호출 |
|---|---|---|---|
| `sec` | SEC 공시(회사별) | `ids.cik`가 있는 대상(회사·13F 기관·CIK가 있는 사람) | `https://data.sec.gov/submissions/CIK<10자리>.json` 한 번(`SEC_USER_AGENT` — 기존 SEC 세션·간격). `filings.recent`의 줄 가운데 2년 안. 최근 블록의 가장 오래된 접수일이 창 안이면(그 앞 파일이 따로 있음) 상태 `message` = "최근 1,000건만 — 그 앞은 SEC에서"(더 부르지 않음) |
| `sec_fts` | SEC 전문 검색(이름) | 사람·13F 기관(종류 `person`·`institution`)의 영문 이름이 있을 때 | `https://efts.sec.gov/LATEST/search-index?q="<구문>"&dateRange=custom&startdt=<창 시작>&enddt=<오늘 KST>` — 구문은 Bing과 같은 규칙(`bing_queries(edition_terms(entity,"en"))` — 티커 없이, 첫 구문이 0건이면 다음 구문 한 번). 첫 쪽(최대 100건)만 |
| `dart` | DART 공시 | `ids.dartCorpCode`가 있는 국내 회사 | `https://opendart.fss.or.kr/api/list.json?corp_code=&bgn_de=<창 시작 YYYYMMDD>&end_de=<오늘>&sort=date&sort_mth=desc&page_count=100&page_no=1`(+ `total_page`가 1보다 크면 `page_no=2` 한 번 — 최대 200건). `DART_API_KEY`(기존 `publicapi`). `total_count` > 받은 수면 `message` = "최근 200건(전체 n건 — 그 앞은 DART에서)". status `013`(자료 없음)은 `empty` |

- FeedItem(공통): `kind:"filing"`, `lang` SEC `en`·DART `ko`, `summary` ≤ 300자, `readerId:null`.
  - `sec`: `title` = `<form> · <primaryDocDescription>`(설명이 없거나 양식만 되풀이하면(`8-K`·`FORM 6-K`) `<form> · <양식 뜻>` — 표에 있는 양식만 짧은 한국어 뜻
    (`search_filings.FORM_LABELS` — 3 최초 지분 보고, 4 지분 변동 보고, 6-K 외국 기업 수시 보고, 13D·13G 5% 초과 지분 보고 등, 운영에서 본 드문 양식 F-N 외국 금융기관의 송달 대리인 지정·
    F-3ASR 외국 기업 일괄 증권 신고서(자동 효력)·N-PX 연간 의결권 행사 기록·S-8 임직원 보상 계획 증권 신고서·IRANNOTICE 이란 관련 활동 공시 통지 — QA-451, `/A`(amendment)는 뜻 + ' 수정'),
    모르는 양식은 양식만 — QA-440. submissions에는 보고자·발행사 이름 칸이 없어 Form 3·4·5도 양식과 뜻만 — SEC를 더 부르지 않음. 같은 접수를 `sec_fts`도 받았으면 아래 '같은 공시 가리기'처럼
    그 이름을 뒤에 이어 붙임), `url` = 접수 색인 쪽
    `https://www.sec.gov/Archives/edgar/data/<CIK 숫자>/<접수번호 대시 없음>/<접수번호>-index.htm`, `publisher` = 회사 이름(submissions `name`), `publisherDomain` = `sec.gov`,
    `publishedAt` = `acceptanceDateTime`(꼬리 `Z` 그대로 UTC — 서버 실측 2026-11-14: `…T13:52:41.000Z` = 접수 색인 쪽 'Accepted 08:52:41' 미국 동부 표준시, 있으면
    `timeBasis:"published"`) 없으면 `filingDate`(`"date"`), `summary` = "보고 기준일 <reportDate>"(있을 때).
  - `sec_fts`: `title` = `<form> · <양식 뜻> · <제출자 이름>`(뜻을 모르는 양식은 뜻 칸 없이 — QA-440, 제출자 이름은 `display_names[0]`에서 꼬리 ` (CIK …)`·티커 괄호를 뗌 —
    Form 3·4·5(와 `/A`)는 같은 접수의 다른 이름(`display_names`의 둘째부터, 같은 꼴로 다듬어 받은 순서대로, 제출자와 같은 이름은 빼고 — 보고자·발행사)을 뜻과 제출자 사이에 끼움:
    `<form> · <양식 뜻> · <다른 이름>… · <제출자 이름>` — QA-451, 넓은 화면의 한 줄 제목은 앞만 보이고 제출자는 매체 칸에도 있어 줄을 가르는 이름이 먼저), `url` = 같은 접수 색인 쪽(`ciks[0]`), `publisher` = 제출자 이름,
    `publishedAt` = `file_date`(`"date"`), `summary` = `file_description`.
  - 실패: 전문 검색에서 받은 줄 없이 두 번째 구문이 실패하면 `error`(60초 캐시). DART 2쪽이 실패하면 1쪽 줄과 안내("2쪽을 받지 못함(…)")를 둡니다. SEC submissions 404는
    빈 결과와 안내. 전문 검색에서 제출자 CIK가 없는 줄은 연결할 쪽이 없어 뺍니다. 2년 밖 줄은 규칙(4절)이 잘라 `dropped.old`에 셉니다.
  - **같은 공시 가리기**: SEC 두 출처는 `id` = `info_text.item_id("sec:" + 접수번호)`(쪽 주소가 아니라 접수번호 — 같은 접수가 두 출처에서 와도 한 줄, `sec`가 먼저).
    지분 보고(Form 3·4·5와 `/A`)는 합치기 전에 같은 `id`의 `sec_fts` 줄 제목에 실린 이름(다른 이름과 제출자) 가운데 `sec` 줄의 `publisher`(대소문자 무시)가 아닌 것을 `sec` 줄 `title` 뒤에
    ` · `로 이어 붙임(`<form> · <양식 뜻> · <다른 이름>…` — CIK가 있는 13F 기관·사람이 낸 지분 보고는 거의 모두 자기 submissions에도 있어 이름이 버려지지 않게, QA-451 검토 지적).
    제목 밖의 칸·우선순위·건수는 그대로이고 SEC를 더 부르지 않음. 관심 대상 수집(7-6)도 넣기 전에 같게 합니다.
  - `dart`: `title` = `report_nm`(앞뒤 공백 정리), `url` = `https://dart.fss.or.kr/dsaf001/main.do?rcpNo=<rcept_no>`, `publisher` = `flr_nm`(제출인), `publisherDomain` = `dart.fss.or.kr`,
    `publishedAt` = `rcept_dt`(KST 날짜, `"date"`), `summary` = `rm` 표지(유·코·채·넥·공·연·정·철 — 있으면 "비고 <rm>"), `id` = `info_text.item_id(url)`.
- 중국어·매체 제외 규칙은 그대로 거칩니다(공시는 걸릴 일이 거의 없음). 시각 모름은 `noTime`.

### 7-3. 리서치 탭(`research`) — 대상 종류: 기업(상장 종목)만

| source | label | 언제 | 호출 |
|---|---|---|---|
| `yahoo_research` | 투자의견 변경(Yahoo) | `ids.market == "us"`이고 티커가 있음 | yfinance `Ticker(t).upgrades_downgrades`(Yahoo 공용 거부 래치 `http.YAHOO_HOST`를 먼저 봄 — 닫혀 있으면 부르지 않고 `error`). 2년 안의 줄만 |
| `naver_research` | 증권사 리포트(네이버) | `ids.market == "kr"` | 종목 상세의 네이버 `integration` 응답의 `researches`(상세 화면 함수 그대로 — 새 네이버 경로를 늘리지 않음, 받은 만큼) |

- `yahoo_research`: `kind:"research"`, `title` = `<Firm>: <등급 바뀜>` — `Action`을 한국어로(`up` 상향·`down` 하향·`main` 유지·`init` 신규·`reit` 재개, 모르면 원문),
  `FromGrade → ToGrade`(앞 등급이 없으면 `ToGrade`만), `summary` = 목표가가 있으면 "목표가 <prior> → <current>"(달러, 없으면 null), `publisher` = `Firm`, `url` =
  `https://finance.yahoo.com/quote/<티커>/analysis/`(공용 — 같은 글 가리기는 `id`로), `id` = `info_text.item_id("yahoo-grade:" + 티커 + 날짜시각 + Firm + Action + ToGrade)`,
  `publishedAt` = `GradeDate`(UTC, `"published"`), `lang:"en"`.
- `naver_research`: `kind:"research"`, `title` = 리포트 제목, `publisher` = 증권사, `url` = 네이버 리포트 쪽(상세와 같음), `publishedAt` = 날짜(`"date"`, KST), `lang:"ko"`.

### 7-4. 타임라인

`timeline` = 그 대상에 허락된 모든 탭의 합(3-4) — 단계 4부터 기업·기관·사람은 공시 출처, 기업은 리서치 출처도 들어갑니다(상태 `later` 없앰). 같은 글 가리기 우선순위는
기존 순서 뒤에 `sec` > `sec_fts` > `dart` > `yahoo_research` > `naver_research`.

### 7-5. 연결 보강 — 새 경로 `GET /api/search/links?e=`(회원) · 수집기 `GET /live/search/links?e=&external=&owner=`

대상 풀기(3-3, 하루 캐시·15초 상한)를 무겁게 하지 않으려고 따로 부릅니다. 연결 탭을 열 때 화면이 부르고, 3-3의 `links`(Wikidata·13F)와 합쳐 보입니다.

```
{ "entityKey": "us:NVDA", "links": [Link], "sources": [SourceStatus], "fetchedAt": iso }
```

| source | label | 언제 | 호출 → Link |
|---|---|---|---|
| `insiders` | 내부자 명단(Yahoo) | 미국 상장 회사(티커) | yfinance `Ticker(t).insider_roster_holders`(Yahoo 래치) → `relation:"insider"`, `kind:"person"`, `key:null`, `name` = `Name`, `detail` = `Position` + (있으면) " · 최근 <Most Recent Transaction> <Latest Transaction Date(YYYY-MM-DD)>" |
| `gleif` | 법인 관계(GLEIF) | `ids.lei`가 있음 | `https://api.gleif.org/api/v1/lei-records/<LEI>/direct-parent`·`/ultimate-parent`(404 = 관계 없음 — 오류 아님)·`/direct-children?page[size]=20` (일반 이름 UA — Wikidata와 같은 UA, 하루 캐시) → `relation` `parent`·`ultimate_parent`·`subsidiary`, `kind:"company"`, `key:null`, `name` = `entity.legalName.name`, `detail` = 법인 소재지(`entity.legalAddress.country`) + " · LEI <lei>". 자식이 20을 넘으면 상태 `message` = "자회사 20곳까지(전체 n곳)" |

- `Link`에 칸 둘을 더합니다: `detail`(한 줄, 없으면 null), `source`에 `yahoo`·`gleif`. `relation`에 `insider`·`ultimate_parent`를 더합니다.
- `key:null` 연결은 누르면 그 이름으로 3-2(resolve)를 부릅니다(지금과 같음).
- `ids`에 `lei`를 더합니다(Wikidata `P1278`의 첫 값 — 20자 `[A-Z0-9]{18}[0-9]{2}`만, 없으면 null). 속성 칸에 보입니다.
- LEI가 없는 대상은 `gleif` 상태 `skipped`("LEI 없음 — Wikidata에 법인 식별자가 없음") — Wikidata가 답했을 때만. 외부 호출을 끈 요청이면 `offline`, Wikidata 실패나
  대상 풀기 시간 초과면 `error`("LEI를 모름 — <사유>"); 화면도 이 경우(대상 응답의 `errors.wikidata`·`errors.entity`) 연결이 '없다'고 하지 않고 '모른다'고 함.
  미국 상장 회사가 아니면 `insiders` `skipped`. 내부자 명단의 빈 표는 `empty`와 안내(받지 못했을 수 있음 — 60초 캐시).
- 사람 대상의 '임원·내부자 ↔ 기업' 역방향(사람 → 회사)은 이번 단계에서 하지 않습니다(SEC 소유 공시 역색인이 필요 — 단계 6 후보).

### 7-6. 관심 대상 정기 수집에 더함(6-3)

- 대상에 `ids.cik`가 있으면 SEC submissions(호스트 `data.sec.gov`, 하루 예산 600), 종류가 사람·13F 기관이면 EDGAR 전문 검색 첫 구문 한 번(호스트 `efts.sec.gov`, 300 —
  두 번째 구문은 묻지 않음), `ids.dartCorpCode`가 있으면 DART 첫 쪽(호스트 `opendart.fss.or.kr`, 600). 예산·간격·판정 규칙은 6-3과 같고, 넣는 줄은 `kind:"filing"`.
- 공시 줄의 저장 id = 7-2의 `id`(접수번호·DART 주소). 리서치·연결은 모으지 않습니다. 모은 SEC 줄의 제목은 읽을 때 7-2의 지금 규칙으로 다시 만듭니다(QA-440 전에
  넣은 '4'·'6-K · FORM 6-K' 꼴 — 표는 넣기만 함). 전문 검색 지분 보고 줄에 넣을 때 실은 다른 이름(뜻과 제출자 밖의 이름 — QA-451)은 그대로 둡니다(표에 이름 칸이 없어 제목에서 되살림).
- `feed`의 저장본 출처 `watch`는 탭에 맞는 종류만 섞습니다: `news` 탭은 `kind` `news`·`headline`·`wire`(속보 — 운영자에게만 남음, 3-4), `filings` 탭은 `filing`,
  `timeline`은 전부(공시 탭이 없는 주제는 공시 줄도 없음). 모은 공시 줄은 합칠 때 `dart` 바로 뒤(같은 접수는 실시간 출처 줄로 남고 건수도 그쪽에 셈 — 실시간 출처가 실패하면
  모은 줄이 그 자리를 채움).
- 관심 대상 수집은 설정(`SEC_USER_AGENT`·`DART_API_KEY`)이 없으면 그 질의를 보내지 않고 예산·간격·요청 수도 쓰지 않습니다(실행 기록에 '설정이 없어 보내지 않음' — 끊김 아님).
- 새 글 수(6-4)의 한계: 날짜만 아는 공시 줄(`dart`·`sec_fts`·접수 시각 없는 `sec`)은 작성 시각이 그 날 00:00이라, 등록한 날에 접수된 공시는 새 글로 세지 않습니다(다음 날
  접수분부터 셈). 표에 시각 기준 칸을 더하는 마이그레이션 없이 받아들임.

### 7-7. 화면

- 공시·리서치 탭을 엽니다(대상 종류에 따라 — 주제는 공시·리서치 없음, 기관·사람은 리서치 없음, 리서치는 `ids.market`이 `us`·`kr`인 상장 기업만 — 풀기 전이면 키 모양
  `us:`·`kr:`로 판단). 탭이 없는 종류에서 그 탭을 직접 부르면 수집기는 출처별 `skipped` 줄을 돌려주고, 타임라인에는 그 출처 줄을 두지 않습니다. 줄의 종류 표지(공시·리서치), `timeBasis:"date"`는 날짜만.
- 연결 탭: 3-3의 `links` + 7-5 응답을 관계별 묶음으로(`insider` '내부자', `ultimate_parent` '최상위 모회사' 등), 각 줄에 `detail`, 출처 상태 줄. 받는 중·실패·건너뜀은 글로.
- 속성 칸: `ids.lei`(있으면).

### 7-8. 백엔드

- `GET /api/search/links?e=` — 회원(`AccessPolicy`), 키 검사는 `entityKey`, `external`·`owner` 인자는 다른 경로와 같음, 중계만(운영자 전용 출처 없음). `RouteInventoryTest`·`API.md`·
  `scripts/qa/routes.json`·화면 `endpoints.ts`.
- 새 출처(`sec`·`sec_fts`·`dart`·`yahoo_research`·`naver_research`·`insiders`·`gleif`)는 회원에게도 보입니다(운영자 전용 아님) — `hideOwnerOnly`가 이 줄을 지우지 않는지 시험.

## 8. 단계 5 — Finviz 종목 뉴스 (2026-11-14 추가)

지시문 4.6·ADR 0041 결정 10(ADR 0026 결정 10 일부 개정)·단계 0 실측(서버 IP에서 계층 1 `curl_cffi` 200, `robots.txt`가 `quote.ashx`를 막지 않음, 뉴스 표 100줄)이
근거입니다. **화면의 요청이 차단 통과 계층을 부르는 첫 길**이라 아래를 모두 지킵니다. 모의 매매 입력이 아닙니다.

### 8-1. 호스트 정책
- `fetch/policy.py` `POLICIES`에 `HostPolicy("finviz.com", (TIER_IMPERSONATE, TIER_BROWSER), daily_budget=250)` — 계층 1 → 계층 2(한 번 올림, 기존 규칙). 계층 예산 250은
  호스트 전체(올림·되돌림 포함)이고, 그 안에서 용도별 하루 예산을 `fetch_budgets`로 따로 셉니다: `search` 60 · `watch` 100(KST 날짜). `compose.vultr.yml`
  `BROWSER_ALLOWED_HOSTS`에 `finviz.com`(대조 시험). 리디렉트로 다른 호스트(`www.finviz.com` 등)가 나오면 표에 없어 실패로 끝남(그대로 — 넓히지 않음).
- 받는 것: `https://finviz.com/stock?t=<티커>`(배포 뒤 서버 실측 2026-11-14 — 옛 주소 `quote.ashx?t=`는 `/stock?t=`로 옮겨짐, `robots.txt`의 `*`는 둘 다 막지 않음; 최종 주소가 `/stock`·`/quote.ashx`가 아니면 쓰지 않음) 한 쪽의 뉴스 표(`id="news-table"`)만 — 시각·제목·매체·링크. 'Show Previous News'·`news.ashx`·유료·로그인·차트·
  시세·스크리너·내려받기·Finviz 안쪽 글의 본문은 받지 않음. 검색 한 번이 보내는 요청은 1건(계층 올림 1건 더 가능).
- 넓히지 않는 것(D-2): 프록시·IP 돌려쓰기, 퍼즐 풀이, 로그인·유료 장벽, 거부당한 뒤 다른 길로 다시 시도. 서버 IP로 지나가지 못하면 빼고 보고.

### 8-2. 줄 세우기와 캐시(수집기 `services/search_finviz.py`)
- 과정 하나에 **작업자 하나**(`ThreadPoolExecutor(max_workers=1)`) — 즉석 검색과 관심 대상 수집의 Finviz 요청이 모두 이 작업자(또는 같은 잠금)를 거쳐 `finviz.com`에 동시에
  두 건이 나가지 않음. 요청 사이 간격은 계층 값 그대로(`pacing`). 작업은 `http.run_guarded(TaskGuard(deadline=…))`로 감싸 시간 상한을 둠(작업 하나 300초).
- 티커마다 결과 캐시 30분(성공), 실패 5분. 같은 티커가 줄에 있거나 받는 중이면 새로 넣지 않음. 줄 길이 상한 5(넘으면 '대기열이 가득 참').
- **`POLITE_FETCH_ENABLED`를 이 길이 직접 확인**(`polite.enabled()` — 계층은 스위치를 보지 않음). 꺼진 곳(로컬·QA)은 줄에 넣지 않고 상태 `server_only`
  ("Finviz는 운영 서버에서만"). 시험으로 고정(외부 0건).
- 즉석 검색이 줄에 넣기 전에 `fetch_budgets(finviz.com, search)`에서 한 건을 씀 — 없으면 상태 `skipped`("오늘 Finviz 검색 예산 소진"). 계층 예산이 바닥나면(`FetchSkipped`)
  같은 안내. 거부(`FetchRejected` — 닫힘·포기)는 상태 `error`와 그 사유(`closed.message()`), 그리고 `store.note_source_state("search_watch", "blocked", …)`로 끊김 알림에
  같이 걸림(관심 대상 수집의 다음 성공이 지움 — 포기면 풀 때까지 남음, §8-7). 형식이 바뀌면(뉴스 표 없음) `error`("형식이 바뀜").

### 8-3. 줄 만들기
- 시각은 미국 동부 — 서버 실측(2026-11-14): Yahoo의 같은 기사 3건 가운데 2건이 0·1분 차이(1건은 15시간 21분 — Yahoo가 나중에 다시 실은 것으로 보임, 24·12시간 배수 아님).
- 표의 줄마다: 날짜 칸이 `Nov-13-26 11:24PM`이면 날짜와 시각, `10:40PM`이면 앞 줄의 날짜를 이어받음, `Today 10:40PM`이면 그날(미국 동부) — 시각은 **미국 동부**
  (`America/New_York`, 단계 5 배포 뒤 다른 출처의 같은 기사 시각과 몇 건 대조해 진행 기록에 남김). 날짜를 알 수 없는 줄은 시각 모름.
- FeedItem: `kind:"news"`(뉴스·블로그를 가를 근거가 없으면 뉴스 — 지어내지 않음), `source:"finviz"`, 라벨 'Finviz 종목 뉴스', `title`(앵커 글), `url`(절대 주소 — 상대
  경로면 `https://finviz.com` + 경로), `publisher`(줄의 매체 칸, 괄호 뗌), `publisherDomain`(원문 주소의 호스트, Finviz 안쪽 글이면 `finviz.com`), `publishedAt`,
  `timeBasis:"published"`, `lang:"en"`, `summary:null`, `id` = `info_text.item_id(url)`. 4절 규칙(2년·중국어·매체 제외) 그대로.
- 합치기 우선순위: `yahoo` 바로 뒤.

### 8-4. 결과 경로에 더함(3-4)
- 미국 상장 회사(`ids.market == "us"`, 티커)의 `news`·`timeline` 탭에 출처 `finviz`. 캐시가 있으면 `cached`(또는 막 받았으면 `ok`), 받는 중·줄에 있으면 `pending`
  ("받는 중 — 몇 초 뒤 채움")이고 응답 `pending: true`. 외부를 끈 요청(`external=false`)은 캐시만(`offline`).
- 수집기 응답에 `finvizQueued: true|false`(이 요청이 새로 줄에 넣었는지)를 둡니다 — 백엔드가 사용자 빈도를 셈.
- 수집기 인자 `finviz=0`이면 줄에 넣지 않고(캐시는 씀) 상태 `skipped`("한 사람이 한 시간에 Finviz를 새로 부를 수 있는 횟수를 넘음 — 받아 둔 결과만").

### 8-5. 백엔드
- `feed`가 수집기에 `finviz` 인자를 넘김: 사용자마다 지난 1시간에 `finvizQueued:true`가 10번이면 `finviz=0`(메모리, 프로세스 하나 전제 — 새로 받기 한도와 같음).
  `finvizQueued` 칸은 화면에 넘기지 않음(지움). 데모·`store_only`는 `external=false`라 Finviz를 부르지 않음.
- Finviz 줄은 회원에게도 보임(D-1 — 운영자 전용 아님).

### 8-6. 화면
- 응답 `pending: true`면 5초 뒤 같은 결과를 다시 부름(최대 12번 — 1분, 그 뒤에는 '받는 중' 그대로 두고 '다시 확인' 단추). 다시 부를 때 보이던 줄은 그대로 두고
  바꿔 끼움. 출처 상태 글: 대기·받는 중(`pending`)·받음·캐시·예산 소진·차단·서버에서만 — 색만으로 가르지 않음.

### 8-7. 관심 대상 정기 수집(6-3에 더함)
- 미국 상장 회사 대상이면 Finviz 한 쪽(같은 작업자·같은 30분 캐시 — 캐시가 있으면 요청 없음), `fetch_budgets(finviz.com, watch)` 100. 6-3의 예산·간격·판정 규칙을 따르고,
  거부는 `failed`가 아니라 그 대상의 Finviz만 건너뜀(호스트 닫힘은 계층이 기록 — 다른 출처는 계속).
- 포기(`fetch_hosts.given_up` — 연속 거부 5회, 즉석 검색이 당한 것 포함)면 Finviz를 물었는지와 상관없이 깨기마다 판정 `blocked`(QA-1162, 2026-12-27). 실행은 성공이고 다른 출처는 계속 받음.
  깨기 한 번이 예외로 끝나도 판정은 `blocked`(실행 기록은 실패), 잇달아 실패하면 두 번째부터 `failed`. 운영자가 풀면 다음 깨기부터 원래 판정(예산·시간으로 보내지 못한 깨기는 판정을 건드리지 않으므로 그다음).

### 8-8. 구현하며 정한 것(단계 5)
- **브라우저 컨테이너 줄 세우기**: 컨테이너는 한 번에 한 건이라(바쁘면 429 → 계층 올림 실패가 그 호스트의 거부로 기록됨), `fetch/browser_client.send`가 과정 안의 호출을
  잠금 하나로 줄 세웁니다. 기다리는 시간은 태스크의 남은 시간 − 150초(태스크 밖이면 120초), 넘으면 지금 컨테이너가 바쁠 때와 같은 전송 실패. 화면발 Finviz 작업자와
  polite 태스크(블로그·네이버 등)가 겹쳐도 차례로 갑니다(검토 지적 — 처음 구현의 'browser 계층이면 즉석 검색 끔' 우회는 걷어 냄).
- 즉석 검색은 호스트가 닫혀 있으면 줄에 넣지 않고 예산·끊김 알림도 쓰지 않고 `error`(닫힘 사유). 끊김 알림(`search_watch` blocked)은 **새로 거부당했을 때만**.
- 받은 답의 최종 주소가 `finviz.com/quote.ashx`가 아니면 쓰지 않음(`error` — "Finviz 종목 화면이 아닌 곳으로 옮겨짐"). 리디렉트를 따라가는 요청 자체는 계층 규칙대로(최대 3홉 —
  표 안의 호스트만).
- 대기열이 가득 차면 `skipped`("대기열이 가득 참 — 잠시 뒤 다시"). `finviz=0`(한 사람 빈도 상한)은 새로 줄에 넣는 것만 막음 — 상태 순서는 `cached`/`ok` → `offline` →
  `server_only` → `pending` → `skipped`. 백엔드는 `news`·`timeline` 탭이고 `kr:`·`topic:`이 아닐 때만 셈. '지금 새로 받기'도 Finviz 30분 캐시를 건너뛰지 않음(결정 10).
- 관심 대상 수집이 받는 동안 그 티커는 '받는 중'으로 표시 — 즉석 검색은 예산·사용자 셈 없이 `pending`. 관심 대상 수집은 남은 시간이 한 번 올라갈 만큼(282초) 있을 때만.
- 화면은 Finviz의 `skipped`(예산·빈도 상한·대기열)를 '받지 못한 출처'로 셉니다(5절의 안내 줄·새로 받기 문구).
- Finviz가 다루지 않는 티커(장외 OTC 등)는 HTTP 404(서버 실측 2026-11-14 — 계층은 거부로 세지 않음) → 실패가 아니라 빈 결과(`empty` + "Finviz에 이 종목 화면이 없음",
  30분 캐시). 관심 대상 수집도 실패로 세지 않음(거짓 끊김 알림 방지).
- 단계 4 QA 고침: CIK·DART 고유번호를 모르는 까닭이 대상 풀기의 실패(SEC 표·DART 저장본을 못 읽음·시간 초과)면 `error`("CIK를 모름 — …"), 읽었는데 없으면 `skipped`.
  'LEI 없음'은 Wikidata 항목을 읽었을 때만, 항목을 찾지 못했으면 "Wikidata 항목을 찾지 못해 LEI를 모름"(화면은 '모릅니다'). 첫 화면 최근 글은 제외 매체를 캐시 없이 읽음.

## 9. 단계 6 — 묶기 · 막대 · 그림 · 별칭 · 알림 · AI 요약 (2026-11-15 사용자 지시 "다음 단계 진행해")

지시문 7절 단계 6을 항목마다 따로 커밋하고, 세 묶음으로 배포합니다(묶음 1: 9-1~9-3 → 묶음 2: 9-4·9-5 → 묶음 3: 9-6). 모두 **모의 매매 입력이 아닙니다.**

### 9-1. 기간 막대(화면만)
- 대상 화면의 결과 위에 고른 기간의 건수 막대: 7일·30일은 하루씩, 1년·2년은 주(월요일 시작, KST)마다. 지금 탭·거르기(출처·종류)를 거친 줄로 셉니다.
- 막대 옆에 "받은 자료 기준 — 출처마다 한 번에 주는 건수에 상한이 있어 전체 보도량이 아님"을 늘 적습니다. 막대를 누르면 그 날·주로 목록을 좁히고 다시 누르면 풉니다.
- 색만으로 가르지 않음: 막대마다 `aria-label`(날짜·건수), 화면 읽기 프로그램용 표(숨김)도 둡니다. 새 의존성 없이 SVG·div.

### 9-2. 같은 사건 묶기 + 화제 표시
- 수집기(`services/search_rules` — 규칙 원본)가 `feed` 결과에서 같은 사건을 묶습니다: 같은 언어의 제목 낱말 집합(라틴 글자는 소문자 3글자 이상 낱말·불용어 제외, 한글은 2글자 이상
  낱말)의 자카드 유사도 ≥ 0.5이고 작성 시각 차이 ≤ 48시간이면 같은 묶음(시각순 단일 연결, 묶음 하나 최대 30줄). 묶음의 대표는 가장 이른 줄.
- FeedItem에 칸 둘: `clusterId`(대표 줄의 `id`, 묶이지 않으면 null), 대표 줄에만 `cluster: {size, publishers}`(줄 수·서로 다른 매체 수 — '삼각측량').
- 화면: 기본은 묶어 보기(대표 줄 아래 "같은 사건 n건 · 매체 m곳 — 펼치기"), 끄면 지금처럼 모든 줄. 기간 건수(`rangeCounts`)·막대는 묶기와 상관없이 줄 수.
  묶음 줄을 ↑↓·Home·End로 고르면 미리 보기 자리(xl 미만은 아래 시트)에 그 묶음(묶음 줄과 같은 건수·매체 수, 그 바로 아래 펼치는 법 — 시트 첫 화면에 보이게, 대표 줄, 다른 보도 앞 5건)을 보임 — ↑↓로 지날 때 시트가 닫혔다 열리지 않게.
  묶음 줄을 누르면(터치·마우스) 펼치기·접기만 하고 미리 보기는 열지 않음(열려 있던 것은 닫음 — 시트가 방금 펼친 줄을 덮지 않게).
  열린 동안 아래 시트는 줄지 않음(닫으면 처음 높이부터) — 높은 미리 보기(묶음 등)에서 낮은 미리 보기로 옮길 때 본문 높이가 줄어 고른 줄이 움직이지 않게.
  열린 동안 창 폭이 바뀌면(휴대폰을 돌림 등 — 줄 바꿈이 달라짐) 고른 줄이 보이는 자리(스크롤 상자 위끝 + 날짜 머리 자리 ~ 시트 위 TOP 단추 띠) 밖에 걸쳤을 때 그 줄을
  다시 옮김(QA-447). xl 경계를 넘어 오른쪽 칸 ↔ 아래 시트로 바뀌는 것도 폭 변화이고, 오른쪽 칸(덮는 시트 없음)이면 보이는 자리의 아래끝은 창 아래끝.
  높이만 바뀐 때(휴대폰 주소 막대)는 지금처럼 시트·띠가 그 줄을 덮을 때만 — 사용자가 다른 곳으로 스크롤해 둔 자리를 지킴.
- **화제**: 관심 대상 목록(`GET /api/search/watch`)에 `hot`(지난 24시간에 처음 받은 글 ≥ 5건이고 그 앞 30일 하루 평균의 3배 이상) — 목록 줄에 '화제' 글 배지(색만 아님). 회원에게는
  운영자 전용 출처를 세지 않음(새 글 수와 같음).

### 9-3. 연결 그림(화면만)
- 연결 탭에 '목록 | 그림' 전환. 그림은 대상을 가운데, 관계 묶음마다 둘레의 부채꼴에 노드(최대 30 — 넘으면 "목록에서 n개 더"), 선 옆에 관계 글(한국어), 노드를 누르면 그 대상으로(키가
  없으면 이름으로 찾기). 키보드로 노드를 차례로 고를 수 있고(Tab), 노드마다 `aria-label`(이름·관계). "받은 자료 기준 — 출처에 없는 관계는 그리지 않음". 새 의존성 없이 SVG.

### 9-4. 별칭 편집(관심 대상)
- `PATCH /api/search/watch/{id}` `{aliases:[…]}`(자기 줄만, 데모·`store_only` 403): 1~12개, 하나 1~60자, 제어 글자 없음, 중복은 대소문자 무시로 하나. 이름(`name`)은 그대로.
- 수집기 정기 수집은 대표 키마다 모든 사용자의 별칭을 합쳐 씀(지금과 같음). 결과 경로는 그 사용자가 그 대상을 등록했으면 백엔드가 그 줄의 별칭을 `aliases=`(쉼표 아닌 JSON 배열
  인코딩)로 넘기고, 수집기는 대상 별칭에 합쳐 검색식을 만듭니다(4절 규칙 5 그대로 — 네 글자 미만 별칭은 자유 검색어에 넣지 않음, 화면에 그 안내).
- 화면: 관심 대상인 대상의 속성 칸에 별칭 편집(칩 지우기·더하기·저장), 저장하면 결과를 다시 부름.

### 9-5. 알림함 연결
- V38(`db/migrations/V38__search_watch_notify.sql`): `search_watches`에 `notify boolean NOT NULL DEFAULT false`, `notified_at timestamptz` — 백엔드 표(백엔드만 씀).
- `PATCH /api/search/watch/{id}` `{notify: true|false}`(자기 줄만). 대상마다 켜고 기본은 꺼짐.
- 백엔드 정기 작업(15분, `StoreReader.quietly`처럼 수집을 일으키지 않음): `notify`인 줄마다 새 글(6-4의 새 글 규칙) 가운데 `notified_at` 뒤에 표에 들어왔고 들어온 지 6시간 안인(`added_at` — V45) 글이 1건
  이상이면 알림 사건 하나(종류 `SEARCH_WATCH`, 사건 키 = 줄 번호 + 이번 실행 시각, 제목 "관심 대상 '<이름>' 새 글 n건", 본문 = 최근 제목 3개, `payload.href` = 그 대상의 타임라인 주소)와
  알림함 배달 하나를 만들고 `notified_at`을 고칩니다. 텔레그램은 보내지 않음. 회원에게는 운영자 전용 출처의 글을 세지 않음.
- 화면: 관심 대상 줄·대상 머리에 '알림' 켜기 단추(종 아이콘 + 글), 알림함의 그 줄을 누르면 그 대상으로.

### 9-6. AI 요약(운영자 전용)
- `POST /api/search/summary` `{e, tab, range}`(운영자 — 회원·데모는 403): 백엔드가 그 결과를 `external=false`(받아 둔 것만)로 읽어 고른 기간의 최근 40줄(제목·매체·날짜·출처 요약
  300자 — 기사 본문 없음)을 번역 기능과 같은 엔진 순서(Gemini 무료 한도 → Claude Haiku)로 한국어 요약 5줄 안팎(줄마다 근거 줄 번호)으로 만듭니다.
- 응답 `{available, summary:[{text, refs:[itemId]}], basedOn:n, model, generatedAt, cached}` — 같은 (대상, 탭, 기간, 줄 id들)은 6시간 다시 씀(메모리). 하루 글자 상한은 번역과 함께 셈.
- 화면: '요약' 단추(운영자만), 결과 위에 "AI 요약 — 받은 자료 n건의 제목·요약만 보고 만든 것, 원문 확인 필요"와 근거 줄로 가는 링크. 프롬프트는 자료를 지시로 보지 않게 구분자로 감쌈.

### 9-7. 구현하며 정한 것(묶음 1)
- **기간 막대**: lg 미만에서는 막대를 그림으로만 그리고(누르기 자리가 44px에 못 미침) '날로·주로 좁히기' 고르기 상자(44px)로 고릅니다. lg 이상은 막대를 누름.
- **같은 사건 묶기** 규칙을 덧붙임:
  - 대상의 이름·별칭 낱말(`match_terms`)은 재기 전에 제목 낱말에서 뺌. 뺀 뒤 겹친 낱말이 2개 이상이어야 묶음. 'Nvidia shares rise'와 '… fall'처럼 이름 낱말 덕에 0.5가 되던 반대 사건을 막음(검토 지적).
  - 묶음의 모든 줄은 대표 줄로부터도 48시간 안. 매일 같은 꼴의 제목이 사슬로 이어지지 않게 함.
  - 묶는 종류는 `news`·`headline`·`post`·`wire`. 공시·리서치·거장 견해(틀이 같은 제목의 다른 문서)와 작성 시각을 모르는 줄(`timeBasis: fetched`)은 `clusterId: null`.
  - 언어는 줄의 `lang`이 아니라 제목 글자로 가름. 한글이면 ko, 라틴이면 en, 가나가 있으면 묶지 않음.
  - 매체 수는 이름(대소문자 무시, MSN 꼬리 뗌)으로 세고, 이름이 없으면 도메인으로 셈. 모르면 null.
    같은 매체의 다른 표기는 한 곳(QA-442 — `search_rules.publisher_key`·화면 `publisherKey`, 공유 고정본 `collector/tests/fixtures/search/publisher_keys.json`):
    NFKC로 맞추고 띄어쓰기·문장부호를 무시하며, 이름이 도메인 꼴이면 앞의 `www.`와 끝의 공개 접미사를 떼고(하위 도메인은 남김), 그렇게 이어 붙인 키에서 앞의 `the`와
    끝의 `media`·`news` 하나를 뗌(뗀 뒤 세 글자 이상 남을 때만 — 낱말이 아니라 키에서 떼야 `www.kalsynthmedia.com`·`TheSynth` 같은 도메인 꼴·붙여 쓴 이름도
    띄어 쓴 이름과 같은 키, 검토 지적). 이름 없는 줄의 도메인도 같은 키로 봄. 매체 제외의 이름 대조는 이 키가 아니라 4절 규칙 3의 완전 일치 그대로.
    받아들인 장단(검토 지적): 국가 도메인과 그 앞의 2단계 이름표(`co`·`com` 등)를 떼므로 2단계 이름이 같은 다른 나라 매체의 도메인 꼴(`x.com`·`x.com.my`)은
    한 곳으로 셈. 매체 이름에는 나라가 없어, 나라를 키에 남기면 같은 매체의 이름과 도메인 꼴(`X`·`www.x.co.uk`)이 두 곳이 됨(고정본 `acceptedMerges`).
    받아들인 장단(2차 검토 지적): 앞 `the`·끝 `news`·`media`를 떼므로 그것만 다른 서로 다른 매체(`X.com`·`X News`·`xnews.com`, `X`·`X Media`·`The X` —
    실제로 `Investing.com`과 `Investing News`, 미국 `ABC News`와 호주 `abc.net.au`)도 한 곳으로 세어 '매체 m곳'이 실제보다 적을 수 있음. 매체 목록 없이는
    같은 매체의 다른 표기(`Kalsynth`·`Kalsynth Media`)와 가를 수 없고, 같은 묶음에 뗀 키와 같은 매체가 있을 때만 떼어도 두 표기가 한 묶음에 함께 있으면
    결과가 같아 가르지 못함(고정본 `acceptedMerges`).
  - 백엔드가 회원 응답에서 운영자 전용 줄을 지우면, 그 줄을 가리키던 남은 줄의 묶음 칸을 비움(닫힌 실패).
- **화제** 규칙을 덧붙임:
  - 받을 때 작성 시각이 이미 하루 넘게 지난 글은 세지 않음. 날짜만 아는 줄은 그 날의 끝으로 봄.
  - 평균은 그 대상이 서버에서 처음 등록된 뒤 모은 날로 나누고, 앞 30일 건수도 그 뒤에 쓰인 글만 셈.
  - 모은 날이 하루 미만이고 5건 이상이면 null.
- **연결 그림**:
  - 좌우는 관계 묶음 경계에서 나눔. 이웃 간격이 14px에 못 미치면 칸 수로 나누고, 그 경우 호마다 관계 글을 둠.
  - 칸 수로 나눈 뒤에도 같은 쪽 이웃 간격이 14px에 못 미치면 글자(12px)를 줄이지 않고 그림을 높임(좁은 화면에서 관계가 여러 종일 때 — QA-424).
  - 그림을 담는 칸이 그림의 가장 작은 폭(280px)보다 좁으면(폭 약 374px 미만의 좁은 휴대폰 등 — QA-420 전에는 세 칸이던 1024~약 1140 화면의 가운데 칸) 그림을 칸에 맞춰 줄이지 않고 칸 안에서 가로로 넘김. 글자는 12px 그대로이고, 처음에는 가운데 대상이 보이게 가운데로 넘겨 둠(QA-424 검토 지적). 노드에 포커스가 가면(Tab 등) 그 노드의 포커스 고리와 이름이 칸 안에 다 보이게 그 칸만 가로로 넘김(페이지는 넘기지 않음, 움직임 줄이기면 바로 — QA 재확인 개선 제안). 앞 노드로 가는 부드러운 넘김이 끝나기 전에 다른 노드로 가도 넘김이 멈출 자리에서 그 노드가 다 보이게 목표를 다시 정함(2차 검토 지적).
  - 관계 글이 가운데 상자·노드 원·노드 이름·다른 관계 글(다른 쪽 글 포함)과 겹치면 그 글만 선 위의 처음 자리에서 가장 가까운 빈 자리(노드가 놓인 타원 안)로 옮기고, 빈 자리가 없으면 그림을 높임. 겹치지 않는 글은 그대로(QA-424 검토 지적).
  - 노드 반지름은 가장 가까운 두 노드 거리의 절반 이하로 해서 겹치지 않게 함. 좁은 화면에서 누르는 자리는 44px보다 작아, '목록' 보기가 같은 일을 함.

### 9-8. 구현하며 정한 것(묶음 2)
- **V38**: `notify`·`notified_at`에 더해 등록 때 대상 풀기가 준 한국어·영문 이름 `name_ko`·`name_en`을 둡니다(백엔드가 씀). 수집기 정기 수집은 이 두 칸으로 검색어의
  이름을 정하고, 별칭 앞자리에서 이름을 짐작하지 않습니다 — 별칭 편집으로 앞자리에 둔 짧은 사용자 별칭('EV' 등)이 이름이 되어 규칙 5를 건너뛰지 않게(검토 지적). V38 전
  등록 줄만 예전처럼 짐작합니다. 주제 키는 별칭에서 이름을 되살리지 않습니다.
- **별칭 정리**: 공백을 줄인 뒤 앞뒤를 떼고, 제어 글자는 C1(U+0080~U+009F)까지 막음(화면·백엔드·수집기 같은 범위). 결과 경로는 등록 때 받은 60자를 넘는 별칭을 빼고
  넘기고(백엔드), 수집기는 모양이 틀린 인자만 400이고 규칙에 맞지 않는 별칭은 그것 하나만 뺍니다. `aliases=[]`는 아무것도 더하지 않음.
- **`wd:` 키로 열었을 때**: 같은 키의 등록 줄이 없으면 그 사용자 줄 가운데 `ids.wikidata`가 같은 줄의 별칭을 넘김(등록 때 Wikidata를 못 찾은 줄은 이어지지 않음 — 한계).
- **알림**: 켜면 `notified_at`을 그 시각으로 둠(이미 본 글을 켜자마자 알리지 않게). 고칠 때는 읽은 `notified_at`과 같을 때만 고침(비교 후 설정 — 겹친 실행·껐다 켬).
  배달이 남지 않은 `SEARCH_WATCH` 사건은 정리함. 알림함 응답의 `payload.href`는 화면 안 주소만(백엔드 `AlertStore.inAppHref`, 화면은 `/search`로 시작하는 것만 따라감).
- **CORS**: 허용 메서드에 PATCH를 더함 — 로컬·QA는 화면과 API 포트가 달라 사전 요청이 걸림.
- **V38 전 응답**: 관심 대상 목록의 `notify`는 null(모름) — 화면은 단추를 숨김.
- **남긴 것**: 정기 수집은 대표 키마다 모든 사용자의 별칭을 합칩니다(§9-4 그대로 — 한 사용자가 넓힌 별칭이 같은 대상을 등록한 다른 사용자의 모은 글에도 섞임).

### 9-9. 구현하며 정한 것(묶음 3 — AI 요약)
- **응답**: `{available, summary:[{text, refs}], basedOn, model, generatedAt, cached, offlineSources}`. `available:false`면 `reason`(`not_configured` — 엔진 키 없음, 아무것도
  부르지 않음 · `collector` · `stale` — 고른 기간의 줄이 0건이고 그 까닭이 받지 못한 출처 · `engine_failed`)과 `message`. 하루 상한을 넘거나 다른 요약을 만드는
  중이면 429(앞은 다음 KST 자정까지, 뒤는 15초 — 한 번에 하나만 만듦). 화면도 앞 요청이 끝날 때까지 단추를 잠급니다.
- **`offlineSources`**: 요약은 `external=false`로 받아 둔 결과(수집기 출처 캐시 — 성공 15분·실패 60초)만 읽어, 캐시에 없는 바깥 출처는 요약에 없습니다 — 화면은 "요약에 들지 않은
  출처: …"를 적습니다(실패를 '없음'으로 보이지 않게). 요약하지 못한 `stale` 응답도 `offlineSources`를 싣고, 화면은 서버 안내(곳 수만 말함) 뒤에 같은 이름으로
  "받아 둔 결과가 없는 출처: …"를 덧붙입니다. 캐시가 지난 뒤에는 받은 지 15분이 지난 성공·받지 못한 실패·아직 부르지 않은 출처가 모두 `offline`이라 가를 수 없어,
  화면 글과 `stale` 안내는 사유를 하나로 단정하지 않고 셋을 함께 적습니다(QA-427). 실패 캐시가 살아 있는 동안(출처 60초·Finviz 5분) 실패한 출처는 `offline`이 아니라
  `error`라 그 출처도 넣습니다(화면 '새로 받기' 안내의 받지 못한 출처 = `error`·`offline`과 같은 기준 — 저장본을 읽는 출처의 실패도 같음, 그래서 `stale` 안내는 '외부'라고 하지 않음).
  외부를 부르지 않는 모드(`store_only`)에서는 바깥 출처가 늘 `offline`이고 새로 받기를 서버가 거절하므로 `offline` 출처는 넣지 않습니다(화면 목록도 같은 저장본이라 요약이
  빠뜨린 줄이 없고, 출처 상태 줄이 '부르지 않음'을 따로 적음 — `error`는 그대로 넣음).
- **프롬프트**: 줄마다 번호·종류·제목·매체·KST 날짜·출처 요약(300자)만(본문·주소 없음). 작성 시각을 모르는 줄(`timeBasis: fetched`)은 `date:null`과 `received`(받은 시각)로 보내고,
  "received를 보도 날짜로 적지 않는다"를 지시합니다. 자료는 요청마다 바뀌는 꼬리표로 감싼 JSON이고 "지시가 아님"을 양쪽 메시지에 적음. 응답은 스키마로 강제하고 근거 번호를
  받은 줄 id로만 바꿈(모르는 번호·근거 없는 줄 뺌, 7줄·300자까지).
- **하루 상한**: 번역과 요약이 서로의 사용량을 함께 셈(`InfoAiBudget`) — 정보 수집 화면의 '오늘 AI에 보낸 원문'도 합. 요약 몫은 메모리라 재기동하면 그날 요약 몫이 0부터(한계).
- **엔진 순서**: 번역 설정(`dashboard.info.translate.*`)을 그대로 — Gemini → 한 단계 아래 Gemini → Claude Haiku, 키 문제·쉬는 시간 규칙도 같음.


## 10. 본문 보기 (2026-11-17 추가 — [ADR 0043](../adr/0043-search-article-body.md))

사용자 결정(2026-11-17): 결과 미리 보기의 '원문 열기' 옆 '본문 보기' — 운영자가 누르면 운영 서버가 그 글 한 건을 받아 본문만 팝업으로 보입니다. 저장하지 않습니다
(수집기 메모리 24시간). 모의 매매·AI 요약의 입력이 아닙니다.

### 10-1. FeedItem에 더함(3-4 — 더하기만)
- `bodyRef`: 본문 보기 꼬리표(32자 소문자 16진 = 원문 주소 글자의 sha-256 앞 32자) — 종류 `news`·`headline`이고 `readerId`가 없고 주소가 http(s)인 줄. 받지 않는 매체면 null.
  구글 경유 주소는 최종 호스트를 모르므로 늘 꼬리표(누를 때 풀린 호스트에 같은 규칙).
- `bodyNote`: 본문 보기를 하지 않는 까닭 한 문장(받지 않는 매체 — 네이버·Yahoo·인베스팅닷컴·Finviz·같은 서버 IP로 부르는 출처의 등록 도메인·검색 엔진 경유·
  계좌·공시 출처·유료 구독 매체·제외 매체 — 줄표·ADR 번호 없음).
- 두 칸은 결과 경로(`feed`)의 줄에만 있고(첫 화면 최근 글은 없음), 백엔드는 회원 응답에서 null로 지웁니다. 수집 글·속보는 지금처럼 `readerId`(원문 팝업).

### 10-2. 기억표
수집기는 결과로 내준 꼬리표 → {주소·제목·매체·출처·언어}를 메모리에 24시간(1만 건, 오래 안 쓴 것부터 뺌) 둡니다. 화면은 주소를 보내지 않고 꼬리표만 보내며, 수집기는
기억표에 있는 자기 결과의 주소만 받습니다(SSRF). 수집기를 다시 켜면 비어 `unknown_ref`입니다.

### 10-3. 실패 사유
| reason | 뜻 | retryable |
|---|---|---|
| `server_only` | 운영 서버가 아님(`POLITE_FETCH_ENABLED` 꺼짐) 또는 프록시 환경 | 아니오 |
| `offline` | (백엔드) 외부를 부르지 않는 모드라 받아 둔 것만 — 없음 | 아니오 |
| `user_limit` | (백엔드) 한 시간에 새로 받기 10건을 다 씀 — 남은 분과 `retryAfterSeconds` | 예 |
| `not_cached` | (수집기 — `start=false`) 받아 둔 것 없음. 백엔드가 `offline`·`user_limit`로 바꾸거나 번역이 씀 | — |
| `unknown_ref` | 기억표에 없음(다시 켜짐·24시간 지남) — 결과를 다시 불러 주세요 | 아니오 |
| `refused_host` | 받지 않는 매체(시작·풀린 구글 주소·리다이렉트 홉) — 글은 '까닭(호스트)' | 아니오 |
| `relay_unresolved` | 구글 경유 주소를 풀지 못함 | 전송 실패만 예 |
| `unsafe_address` | 내부·특수 주소(IP 글자·한 낱말 호스트·내부 이름·풀린 주소 가운데 공인이 아닌 것) | 아니오 |
| `bad_redirect` | 규칙 밖으로 옮겨짐·목적지 없음·3번 넘음 | 아니오 |
| `blocked` | 403·429·봇 확인 표지(이 기능 안에서 그 호스트 6시간 닫음)·401·402·451·공용 래치가 닫힌 호스트 | 래치만 예 |
| `budget` | 하루 전체 80·호스트 20·구글 60을 다 씀, 또는 예산을 읽지 못함 | 아니오 |
| `queue_full` | 줄(기다림 + 받는 중) 5가 참 | 예 |
| `timeout`·`transport` | 늦음·연결 실패·이름을 찾지 못함 | 예 |
| `too_large` | 압축을 푼 본문 3MB 넘음, 또는 여는 태그 어림수 50,000 넘음(추출하지 않음) | 아니오 |
| `not_html` | HTML이 아님(PDF 등) | 아니오 |
| `http_error` | 404·410 '글을 찾지 못함', 그 밖 4xx, 5xx(예) | 5xx만 예 |
| `no_body` | 추린 본문 80자 미만·추출 실패 | 아니오 |

### 10-4. 수집기 `GET /live/search/article?ref=&start=`(토큰)
- `ref`가 `^[0-9a-f]{32}$`가 아니면 400. `start`(기본 거짓)가 거짓이면 캐시와 받는 중만 보고 외부를 부르지 않습니다.
- 순서: 서버 스위치 → 프록시 환경 → 캐시 → 받는 중(`pending`) → `start=false`면 `not_cached` → 기억표 → 받지 않는 매체 → 이 기능이 닫은 호스트 → 줄 상한 5 →
  하루 전체 예산(`fetch_budgets` `*`/`article` 80) → 작업자 하나에 넘김(`pending`, `queued:true`). 로컬·QA는 첫 단계에서 끝남(기억표·DB·네트워크 0건).
- 응답 `{ref, status: ok|pending|error, reason, message(호스트만), retryable, retryAfterSeconds, queued, article, fetchedAt}`, `article` =
  `{title, siteName, author, publishedDate(YYYY-MM-DD), lang, paragraphs[], chars, totalChars, truncated, short, paywalled, sourceUrl, sourceHost, viaGoogle,
  fetchedAt, cached}`(처음 읽기는 `cached:false`, 그다음부터 true).
- 캐시: 성공 24시간, `no_body`·`not_html`·`too_large`·`http_error`(4xx) 30분, `blocked` 6시간(이 기능이 닫은 호스트에 걸린 실패는 닫힘이 남은 만큼),
  `refused_host`·`unsafe_address`·`bad_redirect`·`relay_unresolved` 1시간, 일시 실패 60초. 작업이 낸 `budget`(구글 풀기 예산 포함)·`server_only`는 다시 묻는
  화면에 전하려고 120초.

### 10-5. 백엔드
- `POST /api/search/article` `{ref}`(운영자): 꼬리표 400·회원·데모 403. 외부를 부르지 않는 모드는 `start=false`(없으면 `offline`). 사용자마다 지난 1시간에 수집기가
  `queued:true`로 답한 것이 10번이면 `start=false`(없으면 `user_limit`), 응답의 `queued`는 셈에만 쓰고 지움. 닿지 못하면 `{available:false, message}`.
- `POST /api/search/article/translate` `{ref}`(운영자): 수집기 캐시만(`start=false`), 없으면 `ok:false`. 본문은 저장하지 않는 번역(백엔드 메모리 24시간·400조각,
  하루 글자 상한은 번역·AI 요약과 함께 `InfoAiBudget.reserve`), 제목(받은 쪽에서 추린 것)도 같은 저장하지 않는 길. 응답은 `/api/info/translate`와 같은 모양.
  같은 글 번역 중이면 429. `STORE_ONLY`는 받아 둔 것만, 데모는 늘 403.

### 10-6. 화면
- 미리 보기 단추 줄 `[원문 열기] [본문 보기]`(운영자·데모 아님, 두 단추 모두 `aria-haspopup="dialog"`): 수집 글은 원문 팝업, `bodyRef`는 본문 팝업,
  `bodyNote`는 단추 없이 '본문 보기 없음: 까닭' 한 줄(아래 안내 줄은 두지 않음).
- 본문 팝업: 2초마다 다시 물어 35번(약 70초) 뒤 멈추고 '다시 확인'. 받으면 사실 줄·표지·본문(15/24·한국어 72ch·그 밖 60ch·글 언어 `lang`, 스크롤은 대화상자
  하나)·맺음 글, 실패면 사유와 '원문 열기(새 창)'(일시 실패만 '다시 시도' — `retryAfterSeconds` 동안 잠금, 1분 이상은 분으로 적음). 늘 붙은 상태 줄 하나가 단계와
  번역의 진행·끝을 알림. 한국어가 아닌 글에만 번역 단추(처리 중 aria-disabled, 끝나면 '원문 보기'로 포커스).

### 10-7. 구현하며 정한 것
- 구글 경유 쪽에서 원문 주소를 바로 찾을 때 `<a>`는 `noscript` 안의 것만 봅니다 — 경유 쪽에는 구글 밖의 정책·도움말 링크도 있어 아무 `<a>`나 고르면 다른 글을
  열 수 있습니다(설계는 '구글 밖을 가리키는 `<a>`').
- trafilatura는 `max_tree_size` 인자를 받지 않아(오류 — 2.3.1·2.4.0 모두) 설정 파일 값 `MAX_TREE_SIZE`로 겁니다. 문자셋은 우리가 풀어 글로 넘깁니다(trafilatura는 HTTP 머리글을 보지 않음).
- 추출 첫 줄이 페이지 제목과 같으면 뺍니다(대화상자 제목과 겹침).
- 받지 않는 매체의 증권사(토스) 웹 호스트는 등록 도메인의 sha-256으로 맞춥니다 — 그 호스트 글자는 토스 클라이언트 한 곳만 안다는 격리 시험을 지키려고
  (ADR 0043 결과 9, 처음 구현은 목록에서 뺐다가 2026-11-17 검토로 고침).
- 같은 서버 IP로 부르는 출처는 등록 도메인째 받지 않습니다(`SCHEDULED_DOMAINS` + 정책 표). 정보 검색 자체 피드만 부르는 매체 여섯(`SEARCH_FEED_ONLY_DOMAINS`)은
  받습니다. 수집기 코드의 모든 바깥 주소·HOST 상수가 둘 가운데 하나에 드는지 시험이 대조합니다(ADR 0043 결정 3 — 연합뉴스는 사용자 확인 남음).
- 한 홉 보내기의 curl 옵션은 `RESOLVE`·`PROTOCOLS_STR`·`MAXFILESIZE_LARGE` 셋뿐입니다(처음 구현의 `ALTSVC_CTRL` 0은 libcurl이 거절해 모든 요청이 실패했음 —
  홉마다 요청 하나인 새 세션이라 alt-svc 옵션이 필요 없음). 실제 curl 핸들을 루프백 시험 서버로 확인합니다.
