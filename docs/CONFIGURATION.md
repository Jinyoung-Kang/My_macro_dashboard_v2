# 설정 (.env)

`.env`의 키마다 없을 때 어떻게 되는지와 운영 서버(Vultr)의 설정을 모아 둔 문서입니다(2026-12-16에 README에서 옮김).

> 키 이름의 원본은 [.env.example](../.env.example)·[.env.vultr.example](../.env.vultr.example)입니다. 값은 `.env`에만 둡니다.

---

## 1. 키와 없을 때의 동작

`make setup`이 `.env.example`을 복사해 만듭니다. **키가 없어도 대부분 동작합니다.**

| 키 | 없으면 |
|---|---|
| `OWNER_EMAIL` | 처음 운영자 계정의 이메일. 없으면 계정을 만들지 않아 로컬 화면이 '운영자 계정이 없음' 안내를 띄움(`make doctor`가 알림) |
| `APP_PASSWORD` | 처음 운영자 계정의 비밀번호. `make setup`이 무작위로 만듭니다. 비었거나 `admin1234@`면 계정을 만들지 않음 |
| `MAIL_HOST`·`MAIL_PORT`·`MAIL_USERNAME`·`MAIL_PASSWORD` | 계정 메일(가입 인증·비밀번호 재설정). 없으면 가입·재설정만 꺼짐(운영자 로그인·나머지는 정상) |
| `AI_DAILY_LIMIT` | 유료 회원의 하루 AI 리포트 한도(기본 20). 운영자는 한도 없음, 무료 회원은 쓸 수 없음 |
| `AI_ENGINES` | 쓸 AI 엔진 ID만 쉼표로(예: `anthropic_haiku`). 비우면 키가 있는 엔진을 모두 씀(기본). 모르는 ID면 백엔드가 기동하지 않음([ADR 0014](adr/0014-aws-demo-ai-report.md)). 모의 매매 Claude 계좌도 이 목록을 모델 단위로 따름 — 정하면 목록 안 Anthropic 엔진의 모델만(예: `anthropic_haiku`면 Haiku만, Sonnet 설정은 '허용 목록 밖'으로 그날 주문 없음) |
| `BLS_API_KEY` | 키 없는 BLS v1(하루 25회)으로 받습니다 — 미국 경제지표 BLS 공식 발표치(`us_bls_actuals`, 동부 평일 08:30·10:00 발표 직후, 하루 최대 4회라 v1 한도 안). 키는 [BLS 등록](https://www.bls.gov/developers/) 뒤 이메일로 받고 해마다 등록을 갱신합니다. 운영 서버 `.env`에도 같은 줄([ADR 0040](adr/0040-fresh-feeds.md)) |
| `FRED_API_KEY` | FRED 웹 CSV로 폴백 (대부분 정상). 모의 매매 발표·실적 일정(`us_calendar`)의 FRED 발표일(CPI·PCE·고용·GDP)은 대체 경로가 없어 비고 "키 미설정"으로 표시(FOMC 상수·실적일은 그대로) |
| `SEC_USER_AGENT` | **키가 아니라 본인 이메일입니다.** 없으면 13F 수집(모의 매매 트랙레코드 포함)과 모의 매매 미국 종목 재무(`sec_fundamentals`)가 멈추고, 사건 뉴스(`news_headlines`)의 SEC 보도자료 피드(`sec_press`)도 실패로 남습니다(나머지 7개 피드는 정상) |
| `KRX_API_KEY` | KRX 선물이 KODEX 200 기반 **추정치**로 폴백 (`isEstimated` 표시) |
| `KRX_ID` / `KRX_PW` | KRX 정보데이터시스템 계정. 운영 서버의 정보 수집 태스크 `info_krx_daily`만 씀(로컬은 차단 통과 수집이 꺼져 쓰지 않음 — 서버 `.env`에도 두 줄). 없으면 그 태스크가 실패로 남고 정보 수집 화면의 KRX 표와 수급 레이더의 KRX 단계가 비어 레이더는 토스·누적 이력으로 넘어감([ADR 0036](adr/0036-info-hub-krx-packet.md)) |
| `SAVETICKER_ID` / `SAVETICKER_PW` | 보류 — 지금은 아무 코드도 읽지 않음(saveticker가 서버 IP를 막음, ADR 0036 — 대신 원출처 Financial Juice 속보를 받음, ADR 0037) |
| `GEMINI_API_KEY` | 정보 수집 글의 번역 1순위 엔진(Gemini Flash, 무료 한도 안) — 한도 초과·오류면 2순위 Claude Haiku로 넘어감. 비우면 Claude Haiku만(ADR 0037) |
| `KIS_APP_KEY` / `KIS_APP_SECRET` | 장중 수급 가집계와 교차 검증 비활성화 |
| AI 키 (`NVIDIA` / `CEREBRAS` / `CLOUDFLARE`) | AI 메뉴만 비활성화. 하나만 있어도 동작 |
| `ANTHROPIC_API_KEY` | AI 리포트의 Claude 엔진을 건너뜀. 모의 매매 Claude 계좌(결정·프레임 제안·주간 복기)는 'API Key 누락'으로 실패하고 규칙 계좌·벤치마크는 그대로. Claude 계좌도 이 키를 씀(`AI_ENGINES`를 정했으면 그 목록의 모델만) |
| `PAPER_ENABLED` | 모의 매매 정기 작업(리스크 점검·하루 한 번 결정·출발일 종가 얼리기·주간 복기) 스위치. 로컬 compose(`make up`)는 이 값을 읽지 않고 늘 끔(기반 파일의 보간 없는 `"false"` — 정기 작업은 서버 한 곳에서만). 서버(`compose.vultr.yml`)와 QA 스택은 비우면 `true`, `false`면 쉼. 화면의 수동 실행은 그대로. 네이티브 `make dev-backend`는 `true`일 때만 켜고 비우거나 없으면 끔 |
| `PAPER_KR_START_DATE` | 한국 책 출발 거래일(`yyyy-MM-dd`). 기본값 없음 — 비우면 한국 초기화·출발이 막히고 미국 책은 그대로(이미 출발한 한국 계좌의 장부·확정 조정·결정·복기는 출발일 없이도 돎). 형식이 틀리면 백엔드가 기동하지 않음(거래일 검사는 한국 초기화·출발 때) |
| `TRACK_RECORD_FETCH_BUDGET` | 13F 트랙레코드 수집(`sec_13f_track_record`)이 한 번에 새로 받는 공시 수. 비우면 400(1~2000) |
| `FUNDAMENTALS_FETCH_BUDGET` | 미국 종목 재무 수집(`sec_fundamentals`, SEC XBRL companyfacts)이 한 번에 보내는 요청(CIK) 수. 비우면 200(1~600) — 유니버스 약 570곳을 약 36시간에 한 바퀴 |
| `US_CALENDAR_EARNINGS_BUDGET` | 발표·실적 일정 수집(`us_calendar`, 1시간마다)이 한 번에 yfinance에 묻는 실적 일정 종목 수. 비우면 120(1~600) — 종목마다 24시간 캐시라 처음 약 5시간에 유니버스(ETF 제외)를 채우고 그 뒤로는 하루에 한 바퀴 |
| `EARNINGS_SURPRISE_BUDGET` | 어닝 서프라이즈 수집(`earnings_surprise`, 12시간마다)이 한 번에 yfinance에 묻는 종목 수. 비우면 100(1~600) — 유니버스(ETF 제외) 약 576종목을 약 3일에 한 바퀴(실적 발표가 나왔을 법한 종목을 먼저) |
| `TOSS_*` | 토스 연결 테스트 + 레이더의 "시장 전체·수급 지속성", 국내 파생의 "현물·선물 수급 동조" 카드가 비활성화되고, 한국 모의 책의 토스 태스크(관측치·수급·이력·1분봉 — `kr_paper_quotes`·`kr_paper_flows`·`kr_paper_price_history`·`kr_paper_timed`·`paper_watch_kr`·`paper_live_kr`)도 돌지 않아 한국 책 장부가 새 관측치를 받지 못함. 서버의 실제 계좌 탭은 키 미설정(`NOT_CONFIGURED`) 안내만(나머지 메뉴는 그대로) |
| `TOSS_ACCOUNT_ENABLED` | 비우면 꺼짐. 운영 서버 `.env`에서 `true`일 때만 모의매매(한국·미국) 화면의 '실제 계좌' 탭이 토스증권 실제 계좌를 읽기 전용으로 보임([ADR 0025](adr/0025-toss-real-account-readonly.md) — 주문 기능 없음, 저장하지 않음). 로컬 compose는 `"false"`로 고정해 `.env`에 적어도 쓰이지 않음(토큰은 키 하나에 1개라 로컬이 부르면 서버의 토큰을 무효로 만들고, 토스 허용 IP는 서버). 서비스 토큰(`COLLECTOR_API_TOKEN`) 없이 뜬 수집기에서도 꺼짐. 실제 매매(아래 `TOSS_TRADING_ENABLED`)도 이것이 켜져 있어야 켜짐 |
| `POLITE_FETCH_ENABLED` | 비우면 서버에서 켜짐. 차단 통과 수집(polite 속도군 — TradingView 경제 캘린더·정보 수집 태스크(`info_*` — KRX 정보데이터시스템 포함), [ADR 0035](adr/0035-info-collection.md)·[0036](adr/0036-info-hub-krx-packet.md))과 정보 검색 관심 대상 정기 수집(`search_watch`)·화면이 부르는 Finviz 종목 뉴스([ADR 0041](adr/0041-info-search-watch.md))·본문 보기([ADR 0043](adr/0043-search-article-body.md))·Nasdaq 지표 예상치(`us_calendar_consensus`·`us_consensus_release` — [ADR 0026](adr/0026-polite-fetch-layers.md) 끝 덧붙임)를 운영 서버에서만 돌림 — 로컬·QA compose는 `"false"`로 고정해 이 PC의 IP로 받지 않음. 서버 `.env`에 `false`를 적으면 그 수집만 멈춤. 같은 서버 전용 줄 `BROWSER_PRESS_CHECKBOX`(비우면 켜짐)는 브라우저 계층이 사람 확인의 입력 없는 체크박스만 한 번 누르는 것을 끌 때 `false` |
| `TOSS_TRADING_ENABLED`·`REAL_TRADE_ENABLED` | 비우면 꺼짐. 실제 매매([ADR 0028](adr/0028-real-trade-mirror.md))의 서버 스위치 둘 — 수집기 주문 경로(`TOSS_ACCOUNT_ENABLED`도 켜져 있고 서비스 토큰이 있을 때만)와 백엔드 정기 작업. 운영 서버 `.env`에서 둘 다 `true`이고 화면에서 운영자가 켰을 때만 주문이 나감. 로컬·QA compose는 `"false"`로 고정해 `.env`에 적어도 쓰이지 않음 |
| `ASK_ENABLED` | 비우면 꺼짐. 문답(`/ask`, 운영자 전용 — [ADR 0059](adr/0059-ask.md)) — `true`이고 `ANTHROPIC_API_KEY`가 있을 때만 질문을 받음(질문 하나에 유료 모델 한 번). `AI_ENGINES`를 정했으면 `ASK_MODEL`의 엔진도 그 목록에 있어야 함. QA compose는 `"false"`로 고정 |
| `ASK_MODEL` | 문답이 쓰는 모델. 비우면 `claude-sonnet-5-6`이고 `claude-haiku-5-5`만 더 받음 — 다른 값이면 백엔드가 기동하지 않음 |
| `ASK_DAILY_LIMIT` | 문답의 하루(KST) 질문 상한. 비우면 40(1 이상의 정수가 아니면 백엔드가 기동하지 않음). 화면과 텔레그램이 함께 셈 |
| `TELEGRAM_ASK_ENABLED`·`TELEGRAM_ASK_BOT_TOKEN` | 비우면 꺼짐. 텔레그램 문답의 스위치와 문답 전용 봇 토큰 — 운영 서버 `.env`에만. `TELEGRAM_CHAT_ID`의 1:1 대화만 받고, 토큰이 비면 운영 봇으로 넘어가지 않고 받지 않음. 로컬·QA compose는 스위치를 `"false"`로 고정하고 토큰을 넘기지 않아 `.env`에 적어도 쓰이지 않음 |
| `ASK_ACCOUNT_CARDS_ENABLED` | 비우면 꺼짐. 웹 문답의 계좌 카드(실제 계좌·ISA의 읽기 전용 카드 — [ADR 0060](adr/0060-ask-account-cards.md)). `ASK_ENABLED`와 상관없이 이 값만 봄. 카드의 값은 모델과 텔레그램으로 보내지 않음. 로컬·QA compose는 `"false"`로 고정해 `.env`에 적어도 쓰이지 않음 |
| `TOSS_TRADING_MAX_ORDER_KRW`·`TOSS_TRADING_MAX_ORDERS_PER_DAY`·`TOSS_TRADING_MAX_BUY_KRW_PER_DAY`·`TOSS_TRADING_MAX_EQUITY_KRW` | 실제 매매의 한도(1건 금액·하루 건수·하루 매수 금액·운용 평가액 상한). 하나라도 없거나 정수가 아니거나 범위 밖이면 수집기가 매매를 끔. 운영 서버 `.env`에만 — 로컬·QA 수집기에는 넘기지 않음([.env.vultr.example](../.env.vultr.example)) |
| `BUILD_CACHE_MAX`·`DISK_WARN_PCT`·`DISK_CRIT_PCT` | 비우면 15GB · 80 · 90. 운영 서버 `.env`에만 — 배포 끝에서 Docker 빌드 캐시를 줄일 크기 상한(`scripts/vultr/deploy.sh`)과 디스크·inode 사용률 알림의 경고·위험 임계(`scripts/vultr/disk-check.sh` — 운영 텔레그램 봇으로 하루 한 번, [ADR 0023](adr/0023-vultr-deployment.md) 덧붙임 2026-11-27) |
| `BROWSER_FETCH_URL`·`BROWSER_FETCH_TOKEN` | 비우면 꺼짐. 운영 서버 `.env`에 둘 다 있을 때만 차단 통과 수집 계층이 브라우저 컨테이너(계층 2)를 부릅니다([ADR 0026](adr/0026-polite-fetch-layers.md)). 로컬 compose는 빈 값 고정 |
| `DATA_GO_KR_SERVICE_KEY` | 공공데이터포털 **일반 인증키 하나**로 특일정보·주식시세를 씁니다(서비스별 활용신청 필요). 없으면 시계는 내장 휴일 표(2025~2028)로, 공식 시세·PER·PBR은 비어 있음 |
| `DART_API_KEY` | 수급 레이더의 재무 체크만 비어 있음 |
| `LOCAL_NO_LOGIN` | 비우면 `true` — 로컬은 로그인 없이 이 맥에서 운영자로 열림. `false`면 로그인 화면(웹·QA 덧붙임은 늘 `false`로 고정, [ADR 0016](adr/0016-local-no-login.md)) |
| `COOKIE_SECURE` | HTTPS로만 접속할 때 `true` (http://에서 켜면 로그인이 안 됨). `LOCAL_NO_LOGIN=false`와 함께 — 로그인 없는 로컬과 함께 켜면 백엔드가 기동하지 않음. Vultr 서버는 덧붙임이 기본 `true`로 둠(ts.net 주소는 HTTPS, 비상용 `http://localhost`는 Chrome·Firefox가 받음) — 로컬 값을 서버 `.env`에 옮기지 않음 |
| `AI_TIMEOUT_SECONDS` | 엔진을 직접 고른 경우의 대기 한도 (기본 240초) |
| `AI_AUTO_ATTEMPT_SECONDS` / `AI_AUTO_BUDGET_SECONDS` | `자동 탐색`의 엔진별·전체 시간 예산 (기본 60초 / 180초) |
| `COMPUTE_MAX_CONCURRENT` | 캐시에 없는 비싼 계산(스코어카드·기관 위험·13F 조합 등)의 동시 실행 상한. 비우거나 0이면 자동(코어 수의 절반, 최소 1). 넘친 요청은 2초 기다린 뒤 429 |

> **`SEC_USER_AGENT`는 영문 이메일이어야 합니다.** HTTP 헤더는 latin-1만 담을 수
> 있어 한글이 섞이면 요청 자체가 불가능합니다. 예시 값을 그대로 두는 것도
> 막습니다 — SEC는 연락이 닿지 않는 요청을 차단합니다.
>
> ```ini
> SEC_USER_AGENT=gildong.hong@<본인 도메인>   # ✓ 본인이 실제로 받는 영문 주소
> SEC_USER_AGENT=이메일@이메일.com        # ✗ 한글 불가
> SEC_USER_AGENT=your-name@example.com   # ✗ 예시 값
> ```

> **`.env`에 따옴표를 쓰지 마세요.** docker compose는 `KEY=VALUE`를 그대로
> 읽습니다. `KEY="값"`이면 따옴표까지 값이 됩니다.

**모든 포트(화면·API·DB·수집기)는 이 맥(127.0.0.1)에서만 열립니다.** 로컬 화면은 로그인 없이 운영자로 열리기 때문입니다
(예전 `WEB_BIND_HOST`로 다른 기기에 여는 방법은 없앴습니다). 이 맥의 다른 웹사이트가 로컬 API를 부르지 못하게, 로그인 없는
요청은 이 맥의 화면 주소에서 온 것만 받습니다 — 쿠키 없이 curl로 쓰기 요청을 보낼 때는 `Origin: http://localhost:3002`이 필요합니다.

---

## 2. Vultr 서버 (운영본)


운영 서버는 Vultr 서울의 한 대(`my-macro-app`, vhf-2c-4gb · 2 vCPU · 4 GB, 24시간, 월 $24)입니다([ADR 0023](adr/0023-vultr-deployment.md)).
2026-11-03 02:30 KST에 AWS EC2([ADR 0019](adr/0019-aws-personal-deployment.md))에서 옮겼고(컷오버), 모의 매매 정기 작업은 여기서만 돕니다.
AWS의 서버·공개 주소 자원은 같은 날 지웠습니다(남은 것은 S3 백업 버킷).

- 접속은 **Tailscale 하나**입니다. 서버·PC·휴대폰이 같은 tailnet에 있고 화면은 `https://my-macro-app.<tailnet>.ts.net`(Tailscale이 받는 인증서) — 서버의
  `tailscale serve`가 루프백의 caddy(`127.0.0.1:8201`)로 넘깁니다. 공개 인터넷에 열린 TCP 포트·잠금화면은 없고, 로그인은 그대로입니다.
- 로컬과 다른 점은 덧붙임 [compose.vultr.yml](../compose.vultr.yml)과 [scripts/vultr/](../scripts/vultr/)에 있습니다(옛 AWS 덧붙임에서 갈라냄 — gate·공개 리스너 없음).

```bash
bash scripts/vultr/instance.sh status      # PC: 서버 상태·주소(Vultr API, .env의 VULTR_API_KEY·VULTR_INSTANCE_ID)
bash scripts/vultr/firewall-pc-ip.sh       # PC 공인 IP가 바뀌었을 때 비상용 SSH(22) 규칙을 지금 IP로
ssh ubuntu@my-macro-app                    # 서버 셸(Tailscale SSH) — 그 안에서 bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh
```

- 서버 `.env`는 로컬 `.env`에서 옮기는 줄에 서버에만 두는 줄을 더한 것입니다. 빼는 이름·서버 전용 이름의 목록과 전달 명령은
  [docs/DEVELOPMENT.md §7 '서버 .env 전달'](DEVELOPMENT.md#7-vultr-서버)과 [.env.vultr.example](../.env.vultr.example)에 있습니다(목록을 여기에 다시
  적지 않습니다 — 로컬의 포트 네 줄·`PAPER_ENABLED`·`LOCAL_NO_LOGIN` 등은 옮기지 않고, 토스 키·텔레그램·Tailscale 신원·실제 매매 스위치와 한도·
  브라우저 비밀·`POLITE_FETCH_ENABLED` 같은 서버 전용 줄은 PC를 거치지 않고 서버의 지금 `.env`에서 그대로 이어 붙입니다).
  PC의 `.env`에는 `VULTR_API_KEY`·`VULTR_INSTANCE_ID`·`VULTR_SERVER_IP`·`VULTR_FIREWALL_GROUP_ID`·`TAILSCALE_AUTH_KEY`·`TAILNET_DOMAIN`을 더합니다.
- DB는 매일 08:00 KST(미국 결정 뒤 — 2026-11-07 배포 전까지는 06:45)와 일요일 23:00 KST에 S3 백업 버킷의 `db/vultr/`로 백업합니다(`scripts/vultr/backup-s3.sh`, cron, 60일 보관).
- 보안 업데이트는 자동으로 설치되고 긴급 커널 패치는 Livepatch(Ubuntu Pro 무료 개인 구독)가 재부팅 없이 적용합니다. 재부팅이 필요해지거나 Livepatch에 이상이 있으면 매일 16:10 KST에 텔레그램 운영 봇으로 알리고(`scripts/vultr/reboot-check.sh`, cron), 재부팅은 사람이 16:00~21:00 KST에 합니다([ADR 0023](adr/0023-vultr-deployment.md) 개정 2026-11-12). Docker·Git·Tailscale·새 커널과 이미지 안 OS 패키지는 토요일 17:30 KST의 주간 유지보수(`scripts/vultr/maintenance.sh`, cron)가 올리고 필요할 때만 재부팅한 뒤 운영 봇으로 한 통 보고합니다 — 코드는 새로 받지 않고, 실패하면 그 단계에서 멈추고 알립니다([ADR 0053](adr/0053-weekly-server-maintenance.md)).
- 서버 만들기·`.env` 전달·배포·백업 절차는 [docs/DEVELOPMENT.md §7](DEVELOPMENT.md#7-vultr-서버)에 있습니다. 실제 매매를 켜는 절차·켜기 전 점검표·**비상 끄기 순서**도 같은 절('실제 매매 켜기')입니다.
  실제 매매가 꺼져 있지 않으면(켜짐·끄는 중·이상 멈춤 — 끄는 중·이상 멈춤도 미체결 취소를 보냄) `deploy.sh`는 한국 거래 창(평일 08:45~15:35 KST — 정규장 전체, 장 시간 변경일은 개장 −15분 ~ 마감 +5분, 설정을 읽지 못하면 08:45~16:35)에 멈추고, `make restore`는 복원한 백업에서 꺼지지 않은 실제 매매를 이상 멈춤(`restored`)과 ISA 계좌의 오늘까지 장중 스탑 지시를 건너뜀(`restored`)으로 두며(닫은 건수를 알림 — 그 가운데 이미 판 것은 `/paper/kr/isa`의 '지시 없는 매매 적기'로 잔고를 맞춤) 복원 전 DB에서 켜져 있었는데 백업에 그 상태·주문이 없으면 경고합니다(토스 앱에서 미체결 직접 확인).
  서버 `.env`를 다시 전달해도 서버 전용 줄(토스 키·텔레그램·실제 매매 스위치·한도 등)은 서버에서 그대로 이어 붙이고, 백엔드·수집기는 다시 만들 때 보내던 주문이 끝나도록 150초·30초까지 기다립니다.
- v3에서 옮겨 온 공개 데모 배포(RDS·CloudFront·데모 열람, [ADR 0012](adr/0012-aws-demo-deployment.md)~[0014](adr/0014-aws-demo-ai-report.md))는
  이 저장소에서 쓰지 않습니다.
