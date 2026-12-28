# 아키텍처

## 1. 왜 세 개의 프로세스인가

**사용자가 화면을 열 때 수집을 시작**하면, 캐시가 만료된 순간 접속한 사람이 전체
수집 시간(메뉴당 수십 초)을 그대로 기다립니다. 그래서 수집과 화면을 **서비스
경계**로 나눴습니다.

| 프로세스 | 언어 | 하는 일 | 하지 않는 일 |
|---|---|---|---|
| Collector | Python | 외부 소스 수집·파싱·적재, 키가 필요한 실시간 조회 | 분석, 화면용 가공 |
| Backend | Java | 저장본 읽기, 분석·판정, 인증, 캐시 | 외부 시장 데이터 직접 수집 |
| Frontend | TypeScript | 표시, 입력 | 계산 |

이 경계 덕분에:

- 수집기가 죽어도 **화면은 저장본으로 뜹니다.**
- 백엔드가 재시작돼도 수집은 계속됩니다.
- 키는 수집기 한 곳에만 있습니다(AI 키만 백엔드).

## 2. 데이터 흐름

```
외부 소스 ──► Collector ──► PostgreSQL ──► Backend ──► Frontend
                  ▲                           │
                  └───── 수집 요청 (auto 모드) ─┘
```

`auto` 모드에서 백엔드는 저장본이 오래됐다고 판단하면 수집기에 **해당 태스크만**
실행을 요청하고 다시 읽습니다. 수집이 실패하면 오래된 저장본이라도 돌려줍니다 —
외부 장애 때 화면이 비는 것보다 낫고, 화면에는 수집 시각이 함께 표시되므로
오해의 여지가 없습니다.

밖으로 나가는 **쓰기는 하나**입니다 — 실제 매매([ADR 0028](adr/0028-real-trade-mirror.md), 운영 서버에서만, 세 스위치가 모두 켜졌을 때).

```
PostgreSQL(paper_* 읽기) ──► Backend RealTradeJob ──① real_trade_orders에 SENDING 행──► PostgreSQL
                                   │ ② POST /toss/trading/orders(서비스 토큰)
                                   ▼
                              Collector toss_trade(전용 쓰기 세션, 자기 검사) ──► 토스 POST /api/v1/orders
```

백엔드가 모의 책(읽기 — `PaperMirrorService`)과 토스에서 새로 읽은 실제 보유로 보낼 수량을 정하고, 주문 행을 먼저 쓴 뒤 보냅니다(멱등 키·요청 본문 —
결과를 모르면 같은 바이트로만 다시 보내고 그래도 모르면 멈춤). 수집기는 백엔드 값을 믿지 않고 창·형식·한도를 토스에서 직접 센 값으로 한 번 더 봅니다.
방향은 모의 → 실제 한쪽뿐이라 실제 계좌 자료는 모의 장부·패킷·프롬프트로 들어가지 않습니다.
웹 문답의 계좌 카드([ADR 0060](adr/0060-ask-account-cards.md))는 실제 매매·ISA가 이미 가진 값을 `support.AccountAnswerSource`로 화면에만 넘기고, 모의 매매와 모델 입력으로는 가지 않습니다.
일일 맞추기(시가 단일가 `OPG`, 따라 하는 책이 개장 10분 뒤 지정 시각이면 그 시각부터 3분의 시장가)·장중 따라 하기·장중 스탑 매도([ADR 0033](adr/0033-real-isa-open-offset-and-stops.md) —
따라 하는 책의 STOP을 그 기준 시각부터 3분 안에)가 모두 이 한 길과 같은 한도로 나갑니다. 새 쓰기 경로는 없습니다.
모의가 한국 장중 감시 STOP을 장중에 장부에 적는 판(`kr.stopWatch.fill = ON` — [ADR 0045](adr/0045-kr-intraday-stop-fill.md))에서도 `PaperMirrorService`는 그 STOP을 그 세션 밤 장부 처리 전까지
대기로 되감아 보입니다(따라 하는 책이 규칙 계좌이고 그 밤이 그 STOP을 체결할 때 실제 동작 불변 — ADR 0033 결정 4 덧붙임).

ISA 계좌([ADR 0029](adr/0029-isa-manual-account.md)·[ADR 0034](adr/0034-isa-balance.md))는 이 쓰기에 들지 않습니다 — 증권사 연결이 없어, 백엔드 `ManualAccountJob`이 규칙 계좌 책(읽기 — `PaperMirrorService`)과
자기 잔고(`manual_balance`·`manual_positions`)로 다음 지시(시가, 규칙 계좌가 개장 10분 뒤 지정 시각이면 그 시각 이후 시장가)와 장중 스탑 지시(감지 즉시 — ADR 0033)를 만들어 화면·텔레그램으로 알릴 뿐입니다.
주문은 운영자가 그 증권사에서 직접 내고, 매매한 뒤 화면의 '확인'이 잔고에 반영합니다(방향은 모의 → ISA 한쪽).

보안 공지([ADR 0046](adr/0046-security-notices.md))는 수집 태스크가 아닌 길이 하나 더 있습니다 — 서버의 버전 목록입니다.

```
[Vultr 호스트] scripts/vultr/inventory.sh(cron·deploy.sh 끝) ── 호스트 dpkg·apt 보류·변경 기록 CVE·Docker·Tailscale·os-release + docker compose exec로 컨테이너 여섯
      │ 표준입력(탭 구분 줄)
      ▼
docker compose exec -T collector python -m app.inventory ──(검증 통과 때만, 한 트랜잭션)──► env_inventory · env_components · env_pending_updates · env_changelog_cves
보호나라 게시판 ──► Collector kisa_security_notices(flex 느린 줄 — 틱 작업이 따로라 다른 flex 태스크를 막지 않음, KST 6시간 구간마다 한 번) ──► security_notices · security_notice_rows
Ubuntu·Debian 추적기·Alpine secdb ──► (같은 실행 안에서, security_tracker_wants만) ──► distro_cve_status
                                                     Backend SecurityService(읽을 때 판정) ──► /api/security/* ──► 화면 /security · /security/<번호>
                                                              └─► security_acks('확인함' 표시 — 화면의 확인·취소만, 판정을 바꾸지 않음)
                                                     Backend SecurityAlertJob ──► 알림함 · 텔레그램 운영 봇(security_alerts에 기록)
                                                                             └─► security_tracker_wants(판정에서 모은 물어볼 것)
```

새 HTTP 쓰기 경로는 없고(서버 셸 권한이 곧 쓰기 권한), 버전 목록 표 셋도 수집기 `app/store.py`만 씁니다([ADR 0008](adr/0008-backend-owned-tables-and-scheduled-jobs.md)). 판정은 저장하지 않습니다.

저장본이 **아예 없을 때**는 수집이 끝나기를 기다립니다. 다만 기다린 뒤에도 없던
태스크는 10분 동안 다시 기다리지 않고, 같은 태스크를 동시에 기다리는 요청은 한 번의
수집에 합류합니다(`StoreReader`). 추적하지 않는 13F CIK·FRED 시계열은 기다리지 않고
바로 400입니다. 이 제한이 없으면 없는 CIK 3개를 넣은 요청 하나가 13F 수집을 6번
붙잡습니다(재현: 수집 지연 5초에서 30초).

## 3. 저장 스키마

| 테이블 | 용도 |
|---|---|
| `snapshots` | 데이터셋별 "최신 상태" 1건 (JSONB) |
| `timeseries` | (데이터셋, 시리즈, 날짜) → 값 |
| `observations` | (데이터셋, 날짜, 엔티티) → JSON 레코드 |
| `collector_runs` | 수집 실행 로그 (PID·heartbeat) |
| `collector_task_runs` | 태스크별 결과 (상태·소요·실패 이유) |
| `refresh_requests` | 수동 새로고침 기준 시각 |
| `schema_migrations` | 적용한 스키마 버전 (3-2 참고) |
| `fetch_hosts`·`fetch_schedule` | 차단 통과 수집 계층의 상태 — 호스트별 고정 프로필·거부 뒤 물러남·포기·하루 예산, 태스크별 다음 실행 시각. 수집기가 씁니다([ADR 0026](adr/0026-polite-fetch-layers.md)). `fetch_schedule`에는 flex 속도군의 피드별 다음 시각(`news_headlines/<피드>` — [ADR 0040](adr/0040-fresh-feeds.md))도 둡니다 |
| `info_items`·`fetch_source_state` (V33) | 정보 수집([ADR 0035](adr/0035-info-collection.md)) — 수집한 글(출처·원문 주소·제목·한국어 제목·작성 시각·본문 — 180일 보관), polite 태스크마다의 마지막 판정(ok·blocked·format·failed·연속 횟수·마지막 성공). 수집기가 씁니다. 백엔드는 읽기만(`store.InfoStore`) |
| `source_alerts` (V34, 종류 `aged`는 V50) | 수집 출처 끊김 알림의 기록(사건 하나에 한 행 — 연 시각·텔레그램을 보낸 시각·풀린 시각). **백엔드가 씁니다**(`store.SourceAlertStore`, ADR 0035). 수집기는 읽지도 쓰지도 않습니다 |
| `info_translations` (V35) | 정보 수집 글의 한국어 번역([ADR 0037](adr/0037-info-wire-translate.md)) — 번역 한 건에 한 행(id = `md5(종류:원문)`, 종류 title·body, 원문 글자 수, 한국어, 모델). 같은 글자는 한 번만 번역. **백엔드가 씁니다**(`store.TranslationStore`). V35는 `info_items.kind`에 `headline`(본문 없는 속보 한 줄)도 더함 |
| `paper_briefings` (V36) | 모의 매매 마감 브리핑의 기록([ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md)) — 시장·세션마다 한 행(코드가 만든 사실 JSON, Claude의 응답, 보낸 글, 상태 OK·FACTS_ONLY, 사용량, 보낸 시각). 결정·장중 판단 패킷은 이 표를 읽지 않습니다. **백엔드가 씁니다**(`store.BriefingStore`). 수집기는 읽지도 쓰지도 않습니다 |
| `search_watches`·`search_media_excludes`·`search_watch_items`·`fetch_budgets` (V37, V38은 `search_watches`에 알림 `notify`·`notified_at`과 등록 때의 이름 `name_ko`·`name_en`, V45는 `search_watch_items`에 표에 넣은 시각 `added_at` — 새 글 수·알림의 기준) | 정보 검색의 관심 대상·매체 제외([ADR 0041](adr/0041-info-search-watch.md) 단계 3·6) — 사용자마다 등록한 대상(대표 키·이름·별칭·식별자·마지막으로 본 시각)과 운영자가 더한 제외 매체는 **백엔드가 씁니다**(`store.SearchWatchStore`·`store.SearchExcludeStore` — 수집기는 읽기만). 대상마다 모은 글(2년)과 즉석 검색·관심 대상의 호스트별 하루 요청 예산(KST 날짜, `fetch_hosts`와 따로)은 **수집기가 씁니다**(백엔드는 새 글 수만 읽음). `fetch_schedule`에 피드·대상별 다음 시각 `search_feeds/<피드>`·`search_watch/<대표 키의 md5 앞 16자>`도 둡니다. 모의 매매 입력이 아닙니다 |
| `sec13f_favorites` (V43) | 13F 즐겨찾기 기관([ADR 0048](adr/0048-13f-favorites.md)) — CIK·SEC 등록 이름·표시 이름·설명(상한 20곳, 사용자별 아님). **백엔드가 씁니다**(`store.Sec13FFavoriteStore` — 운영자의 더하기·지우기). 수집기는 읽기만 합니다(`store.sec13f_favorites` — `sec_13f` 대상). 모의 매매·AI 리포트 원문의 입력이 아닙니다 |
| `regime_log` | 국면 판정 라이브 기록 — 하루 한 건, 추가만. **백엔드가 씁니다**(ADR 0008) |
| `users`·`user_sessions`·`audit_log`·`email_tokens`·`usage_counters` | 계정·DB 세션·감사 기록·메일 링크 토큰·하루 사용량 — **백엔드가 씁니다**(ADR 0010) |
| `alert_rules`·`alert_events`·`alert_deliveries` | 알림 규칙·사건·알림함 — **백엔드가 씁니다**(ADR 0011). 수집기는 종목 규칙의 코드만 읽습니다 |
| `real_trade_config`·`real_trade_events`·`real_trade_batches`·`real_trade_orders` (V24) | 실제 매매(운영자 전용, [ADR 0028](adr/0028-real-trade-mirror.md)) — 시장별 상태(꺼짐·켜짐·이상 멈춤·끄는 중)·따라 하는 책·손실 한도·버전, 켜기·끄기·멈춤 이벤트, 하루 한 번의 시가 맞추기 묶음, 실제 주문(멱등 키·요청 본문·토스 결과·체결). **백엔드가 씁니다**(JDBC는 `store.RealTradeStore`에만). 수집기는 읽지도 쓰지도 않습니다(오늘 건수·매수 금액은 토스 목록에서 셈). 계좌번호·계좌 식별 키는 저장하지 않고, 토스 주문 번호는 이 표에만 둡니다. 멱등·감사에 필요해 백업(S3)·배포 전 덤프에 들어가므로, 복원 직후에는 설정이 모두 이상 멈춤(`restored`)이 되고 QA 복원은 이 표들을 비웁니다(`scripts/db-restore.sh`) |
| `manual_accounts`·`manual_instructions`·`manual_sessions` (V25), `manual_stop_instructions` (V28), `manual_balance`·`manual_positions`·`manual_trades` (V31, V46은 `manual_trades`에 요청 열쇠 `request_id`와 `(account, request_id)` 부분 유일 색인 — 지시 없는 매매 적기가 같은 요청을 한 번만 적게, QA-1035) | ISA 계좌(운영자 전용, [ADR 0029](adr/0029-isa-manual-account.md)·[ADR 0034](adr/0034-isa-balance.md)) — 연결되지 않은 다른 증권사 계좌. 잔고(현금·수수료율)와 보유(수량·매입 금액)가 현재 상태의 정본이고, 매매 내역은 지시 '확인'과 지시 없이 적은 매매(두 지시 번호가 NULL)를 고치기·되돌리기와 비용 누적에 쓰려고 남깁니다. 한국 규칙 계좌를 따라 만든 다음 매매 지시와 알림 시각, 세션별 '지시 없음·못 만듦' 기록, 장중 스탑 매도 지시(V28 — 규칙 계좌 STOP 주문 하나에 하나·즉시 알림 시각 — [ADR 0033](adr/0033-real-isa-open-offset-and-stops.md)). 옛 `manual_ledger`(V25)는 남겨 두었고 쓰지 않습니다. **백엔드가 씁니다**(JDBC는 `store.ManualAccountStore`에만). 수집기는 읽지도 쓰지도 않습니다. 실제 계좌 값이라 저장소·문서·시험 자료에 값을 넣지 않고 시작 창으로만 넣습니다. |
| `paper_*` 27개 (V8, V9~V11·V13·V15·V16은 열 추가, V12 `paper_reviews`, V14 `paper_fill_confirmations`와 한국 책 열, V15 한국 보유의 since 봉 거래량, V16 한국 장부가 그날 보류한 대기 주문의 표시, V17 `paper_order_exec`와 시각 지정 체결 시점·체결 봉 열, V18 `paper_checkpoints`와 결정 종류 `CHECKPOINT`·시점 `MARKET`, V22 분 단위 지정 시각 `paper_orders.target_local`·시점 `AT_MINUTE`, V23 `paper_intraday_plans`와 결정 종류 `INTRADAY_1`·`INTRADAY_2` — ADR 0027, V26 `paper_cost_adjustments` — 미국 비용 소급 조정, ADR 0030, V27 결정 종류 `INTRADAY_3`·계획 순번 3·계획 행 출처 `origin`·사건 `trigger` — ADR 0031, V48 프레임 그래프의 판 `paper_frame_graph_revs`와 결정별 인용·펼치기 기록 `paper_frame_refs`, `paper_decisions`의 `frame_graph_rev`·`frame_activation` 열과 읽기용 보기 셋 — [ADR 0057](adr/0057-frame-graph.md)) | 모의 매매(운영자 전용) — 계좌·보유·재진입 금지·주문·체결·순자산, 결정 기록, 게이트 지표, 13F 트랙레코드·기관 선정, 프레임 판·제안, 메모, 설정, 작업 기록, 출발일 종가, Claude 사용량·추정 비용, 주간 복기, 체결 확정 조정(한국), 주문별 실행 감사·장중 확인 계획과 결과(미국 Claude 계좌2 실험 — ADR 0022). **백엔드가 씁니다**(ADR 0008, JDBC는 `store.PaperStore`에만). 수집기는 쓰지 않고(`collector/tests/test_table_ownership.py`가 검사), 수집 범위를 정하려고 보유·주문 종목만 읽습니다(장중 평가 `paper_positions` — ADR 0020, 계좌2 1분봉 `paper_orders`·`paper_positions`, 계좌2 장중 확인 감시 `paper_checkpoints` — ADR 0022) |

**데이터셋 이름은 두 언어에 같은 문자열로 존재합니다** — `collector/app/catalog.py`와
`backend/.../store/Datasets.java`. `DatasetsParityTest`가 실제로 `catalog.py`를
읽어 대조하므로 한쪽만 고치면 빌드가 깨집니다. "수집은 되는데 화면에 안 보이는"
버그를 막기 위한 장치입니다.

`refresh_requests`를 테이블로 두는 이유: 수동 새로고침 기준 시각은 화면·백엔드·수집기가
함께 봐야 하는 값이라, 한 프로세스의 메모리에 둘 수 없습니다.

### 왜 JSONB인가

pandas DataFrame을 JSON 문자열로 저장하면 **dtype을 따로 실어야** 합니다. 그러지
않으면 `"069500"` 같은 종목코드가 int로 추론돼 앞자리 0이 사라집니다. 그래서
데이터셋마다 **명시적 JSON 계약**을 두고 종목코드를 처음부터 문자열 필드로
정의합니다. 그 위험 자체가 생기지 않습니다.

### 3-1. 종목별 대량 데이터는 스냅샷이 아니라 `observations`에

금융위 공식 시세는 하루 약 3천 종목입니다. 한 스냅샷(JSONB 한 행)에 넣으면 화면이
종목 30개를 볼 때도 3천 행을 통째로 읽고 파싱해야 합니다. 그래서 종목코드를
`entity`로 `observations`에 쌓고, 백엔드는 기본키 `(dataset, obs_date, entity)`
인덱스로 **요청한 종목만** 읽습니다(`StoreRepository.readObservationsFor`).
날짜별로 쌓이므로 공식 종가 이력도 덤으로 남습니다(400일 보존).

모의 매매 미국 종목 재무(`us.fundamentals`, D28)도 같은 표에 쌓습니다 — entity = 티커, **obs_date = 공시일**, payload = 그날 처음
낸(또는 값이 바뀐) XBRL 사실 묶음이고 지우지 않습니다(티커의 CIK가 다른 회사로 바뀌면 옛 CIK만의 행은 수집기가 지움). 백엔드는 패킷의 종목만 `obs_date ≤ 기준일`로 읽어
(`StoreRepository.readObservationsUntil`) 그날 몰랐던 정정값이 섞이지 않게 합니다.

모의 매매 사건 뉴스(`news_headline`, 2단계 B)도 같은 표입니다 — entity = 정규화한 제목의 해시, obs_date = 발행 시각의 UTC 날짜, payload =
제목·링크·출처·피드·시각이고, 수집기가 7일이 지난 행을 지웁니다(같은 제목은 날짜가 달라도 다시 넣지 않고, 다른 피드가 실으면 그 행의
`feeds`에 피드 키만 더함 — 이 표를 쓰는 것은 수집기뿐). entity로 고를 수 없어 백엔드는
결정 창이 덮는 날짜부터 읽고(`StoreRepository.readObservationsBetween`) 거르기는 `analytics.NewsEvents`가 합니다.

모의 매매 어닝 서프라이즈(`us.earnings_surprise`, 2단계 C)도 같은 표입니다 — entity = 티커, **obs_date = 실제 발표 시각의 미국 동부
날짜**, payload = 분기 말·EPS 실제치·컨센서스·서프라이즈율·통화·작은 추정치 표시·발표 시각이고, 수집기가 (날짜, 티커)마다 덮어쓰며 지우지
않습니다(출처가 최근 4분기만 줘 쌓아야 8분기가 됨). 백엔드는 재무와 같이 패킷의 종목만 `obs_date ≤ 기준일`로 읽고
(`readObservationsUntil`), 결정 시각 전 발표만 고르는 것은 `analytics.EarningsHistory`가 합니다.

### 3-2. 스키마 변경은 번호 붙은 파일로

`db/migrations/V{번호}__{설명}.sql`을 **수집기가 기동할 때** 번호 순서로 한 번씩 적용하고
`schema_migrations`에 기록합니다(`collector/app/migrations.py`). 컨테이너의 수집기는 호스트 폴더가 아니라 **이미지를 빌드할 때 복사한 파일**
(`/app/db/migrations`)만 봅니다 — 옛 이미지가 새 파일을 적용하지 않게(QA-1036, [ADR 0008](adr/0008-backend-owned-tables-and-scheduled-jobs.md) 덧붙임).
백엔드가 쓰는 테이블(`regime_log` 등)도
같은 폴더·같은 번호 체계를 씁니다 — 백엔드에는 마이그레이션 도구를 두지 않고, 자기 테이블이 아직 없으면
그 기능만 "준비 중"으로 둡니다([ADR 0008](adr/0008-backend-owned-tables-and-scheduled-jobs.md)).
초기 스키마를 기동할 때마다 다시 실행하는 방식으로는 이미 있는 DB를 바꾸는 변경(예: 인덱스 삭제)을
넣을 수 없기 때문입니다.

- 스키마를 바꿀 때는 **새 번호 파일을 추가**합니다. 이미 적용한 파일을 고치면 경고가 남습니다.
- 모든 파일은 여러 번 실행해도 안전하게 씁니다(`IF EXISTS` / `IF NOT EXISTS`). 새 DB는
  postgres 컨테이너가 V1을 먼저 만들고, 테스트 DB(`make db-test`·CI)는 psql로 번호 순서대로
  적용합니다.
- 대기 중인 파일을 한 트랜잭션으로 적용합니다. 하나라도 실패하면 전부 되돌리고 수집기
  기동이 멈춥니다 — 절반만 바뀐 스키마로 도는 것보다 낫습니다.

## 4. 계산은 어디서 하는가

| 계산 | 위치 | 이유 |
|---|---|---|
| 파싱·정규화·단위 환산 | Collector | 원본 형식을 아는 곳에서 한 번만 |
| 등락률·국면·COT Index | Collector | 시계열 전체가 필요하고 적재 시점에 확정됩니다 |
| 수익률 매트릭스·모멘텀 순위 | Backend | 화면이 기간을 바꿔 가며 요청합니다 |
| 13F 분기 대비 액션·교집합 | Backend | 기관 조합이 요청마다 달라집니다 |
| 스프레드·백분위·해석 임계치 | Backend | 화면과 AI 리포트가 **같은 값**을 봐야 합니다 |
| 상관·국면·위험·백테스트·스코어 | Backend (`analytics/`) | 순수 함수로 두고 테스트로 규칙을 고정합니다 |
| 재무 비율·PER/PBR | Backend (`analytics/`) | 수집기는 DART 계정·금액을 그대로 저장하고, 비율은 백엔드가 계산합니다 |
| 표시 서식·거래소 달력 | Frontend | 로케일·색상·개장 여부는 표시의 문제입니다 |

화면 코드가 직접 계산하면 같은 수치를 AI 리포트가 다르게 말할 여지가 생깁니다.
계산을 백엔드로 모아 그 여지를 없앴습니다.

### 4-1. 패키지 — 기능 모듈과 저장소를 모르는 순수 계산

백엔드는 **기능(메뉴) 단위**로 나누고, 그 안쪽에 저장소를 모르는 계산 계층을 둡니다.

```
feature/<기능>/  기능 하나의 컨트롤러(HTTP 경계) + 서비스(저장본을 읽어 analytics에 넘기고
                 화면용 응답으로 조립). auth · macro · institution · insight · positioning ·
                 publicdata · status · snapshot(전체 원본 텍스트) · ai · toss · alert ·
                 detail(검색 상세 화면 — 수집기 실시간 조회 중계·AI 요약, 저장하지 않음) ·
                 paper(모의 매매, 운영자 전용) ·
                 brokerage(토스증권 실제 계좌 읽기 전용 조회 — 운영자 전용, 저장하지 않음, 다른 기능과 서로 모름, ADR 0025) ·
                 realtrade(실제 매매 — 운영자 전용, 아무 패키지도 realtrade를 모르고, realtrade는 모의 책을 paper의 공개 서비스
                 PaperMirrorService로만 봄, ADR 0028 — 증권사 호출 없는 ISA 계좌의 장부·지시도 여기, ADR 0029) ·
                 ask(문답 — 운영자 전용, 모의 매매는 PaperAskReader로만 읽고 시장 자료는 원본 데이터 글에서 절을 고름,
                 쓰는 표는 하루 횟수뿐, ADR 0059) · askbot(텔레그램 문답 — 받는 봇 하나, ADR 0059)
analytics/       스프링도 DB도 모릅니다. 입력은 숫자와 날짜, 출력도 숫자입니다.
read/            읽기 정책(StoreReader) — 저장본이 오래됐으면 읽기 모드에 따라 수집을 요청하고 다시 읽음
store/           저장소 접근 · 데이터셋 이름 · 신선도 (외부 호출 없음)
collector/       수집기 호출
support/         공통 도구(저장본 JSON 읽기, 파라미터 해석, 비밀값 가림, 공통 예외)
web/             인증 필터 · CORS(WebConfig) · 공통 오류 응답 — 가장 바깥, 기능까지 씀
config/          설정 값(AppProperties) · 정기 작업 켜기 — 여러 패키지가 읽고, 우리 패키지는 아무것도 쓰지 않음
```

한 기능을 고칠 때 볼 파일이 한 폴더에 모이고, 기능 사이 의존이 import로 드러납니다.
의존 규칙(바깥 → 안쪽)과 그 이유는 [ADR 0001](adr/0001-feature-modules-and-dependency-rules.md)에 있고,
`ArchitectureRulesTest`가 빌드마다 확인합니다(기반 패키지까지 포함한 패키지 순환 0). 화면 쪽 층 나누기는 [ADR 0004](adr/0004-frontend-layering.md)입니다.

| 클래스 | 계산 |
|---|---|
| `SeriesMath` | 기간 수익률·백분위·YTD·한 주에 한 값 뽑기 같은 공통 시계열 계산 |
| `Correlation` | 롤링 상관계수, 수준↔변화 변환 |
| `AdvancedIndicators` | 심화 매크로 지표 6종(실질금리·기대인플레·10Y−3M·30Y−3M·IG 스프레드·NFCI)의 정의와 해석 임계치(참고치) — 매크로 화면 |
| `Regime` | 성장·신용 축 × 유동성 축 4국면 판정 |
| `RegimeBacktest` | 국면 판정 성과 — 매주 목요일 그때 발표된 값으로 판정, 다음 거래일 종가 진입, 국면 시작 주·머문 주 vs 아무 때나, 표본 부족 판정 |
| `PointInTime` | 발표 지연을 반영한 '그날 알 수 있었던' 값(look-ahead 방지) — 국면 판정 성과, Claude 패킷 |
| `CotExtremes` | 극단 포지션 탐지 + 이후 수익률 (look-ahead 방지) |
| `ForwardReturns` | 신호 이후 N주 수익률(그날 이후 첫 거래일 종가 → N주 뒤 첫 거래일 종가)과 요약 — COT 백테스트·국면 판정 성과가 같은 규칙으로 잼 |
| `PortfolioRisk` | 변동성·VaR·ES·MDD·베타·추적오차·위험 기여 |
| `Benchmarks` | 베타·추적오차의 기준 ETF 목록(SPY·QQQ·ACWI, 모르는 요청은 SPY) — 구루 위험·스코어카드 |
| `GuruStyle` | 집중도(HHI)·유효 종목 수·회전율·포트폴리오 유사도 |
| `Holding` | 13F 보유 항목 하나(값을 모르면 null) — 13F 계산의 입력 타입 |
| `HoldingsDiff` | 13F 분기 대비 액션(신규 매수·전량 매도·비중 확대/축소·유지) — 직전 분기가 없으면 '비교 데이터 없음' |
| `Scorecard` | 모멘텀·추세·백분위 점수 |
| `FxIndex` | 기준일 100 재기준화, 날짜 합집합 |
| `SupplyConsensus` | 외국인·기관 상위 목록 교집합 |
| `KrFundamentals` | 부채비율·증가율(적자 구간은 전환 여부)·영업이익률·ROE, 공식 시가총액과 합친 PER·PBR |
| `Fundamentals` | [모의] 미국 종목 재무(SEC XBRL, D28) — 공시일 ≤ 기준일인 사실로 TTM(누계 차감)·성장률·마진·FCF·듀퐁 세 항·ROE, 필드마다 가장 최근 end의 개념(섞지 않음), USD가 아니면 금액 null |
| `InvestorFlows` | 투자자별 매매 누적(null은 건너뛰고 일수 보고)·연속 순매수 일수·기관 세부·외국인 보유율 변화·현물/선물 방향 동조 |
| `Verification` | 교차 검증 판정 |
| `FlowIntegrity` | 토스 투자자별 매매대금 정합성 (매수 합계 = 매도 합계, 기관 = 세부 7개 합) |
| `FlowRecord` | 투자자별 매매 기록 한 건(값을 모르면 null) — 수급 계산의 입력 타입 |
| `AlertRules` | 알림 사건 판정(ADR 0011) — 국면 전환 확정(3번 연속 기록)·연속 순매수 N일 도달·13F 신규 편입 |
| `UsMarketCalendar` | [모의] 미국 거래일·세션 날짜(휴장일 규칙은 화면 `lib/marketCalendar.ts`와 같음)·13F 공시 기한 다음 거래일. 직접 부르는 곳은 미국 전용 파일·옛 시그니처 위임뿐이고(허용 목록 `UsMarketCalendarAllowListTest`), 시장 문맥 코드는 시장 묶음의 `TradingCalendar`를 쓴다 |
| `TradingCalendar` | [모의] 거래일 달력의 시장 중립 모양(거래일 판정·개장/마감 순간 + 다음·직전·n거래일 뒤·구간 거래일 수·최근 세션 기본 메서드) — 미국 구현은 정적 함수를 그대로 부르는 `UsMarketCalendar.CALENDAR` |
| `CalendarWindow` | [모의] Claude 패킷 일정 섹션 `1b_calendar`의 창(기준일 다음 세션 … 10거래일)과 줄 고르기 — 창 밖·대상 밖 제외, '다음 일정 미정'·'자료 없음'·'일정 미공개' 구분(없는 일정을 만들지 않음) |
| `EarningsHistory` | [모의] Claude 패킷 재무 섹션 `8b_fundamentals` 줄마다의 어닝 서프라이즈 — 발표일(미국 동부) ≤ 기준일이고 결정 시각 전에 나온 최근 4분기(같은 분기는 가장 늦은 발표 하나), 추정치 없거나 0이면 서프라이즈율 null, 작은 추정치(\|추정치\| < 0.05) 표시, 자료 없음(null)과 0건([]) 구분 |
| `NewsEvents` | [모의] Claude 패킷 사건 섹션 `11b_events`의 창(직전 결정 이후 — 평일 24시간, 주말·휴장 뒤는 그 사이 전부)과 헤드라인 거르기 — 대상 티커(대문자 낱말)·매크로 키워드(낱말·구절), 최신순 상한, 줄마다 걸린 이유, '꺼짐'·'자료 없음'·'해당 사건 없음'·수집 전·창 끝 수집 공백(`STALE`) 구분 |
| `DailySeries` | [모의] 일별 값 계열(원시 배열 + 이진 탐색 — 10년 × 수백 종목을 힙에 들기 위해). 기준일 뒤 값은 `until`로 자름 |
| `PaperLedger` | [모의] 체결(수량 십진 내림·슬리피지)·평가·노출 |
| `TrailingStop` | [모의] 최고가 갱신·스탑 판정·재진입 금지 |
| `SplitDetector` | [모의] 수정주가로 다시 쓰인 체결일 종가로 분할·병합 비율 판정 |
| `PaperStats` | [모의] 누적·CAGR·변동성·MDD·샤프·초과·베타(20거래일 미만이면 누적만) |
| `GateIndicator` | [모의] OS 원문의 매크로 게이트 단계(L0/L1/L2) — 지표만, 어느 계좌도 구속하지 않음 |
| `TrackRecord13F` | [모의] 13F 공시일 다음 거래일 기준 복제 수익률·커버리지·자격·순위 |
| `Signal13F` | [모의] 신호 풀 기관의 분기 비교 → 매수 후보·매도 신호, 두 기관 그룹 섞기·배분 |
| `OrderValidator` | [모의] Claude가 제안한 주문의 하드 규칙 — 제안은 모델, 집행 여부는 이 검사. 받는 체결 시점·이른 시점·근거 문구의 시점 이름과 금액 표기는 시장 묶음이 넘김(`OrderValidator.Market`, 미국 값이 기본) |

[모의] = 모의 알고리즘 매매(운영자 전용, 이 저장소에만 — Local_macro_dashboard_v3에는 없음). 규칙의 근거는
[명세](specs/2026-10-24-paper-trading-spec.md)·[설계](specs/2026-10-24-paper-trading-design-plan.md)·[ADR 0018](adr/0018-paper-trading-guardrails.md)입니다. 한국 책은
[2단계 명세](specs/2026-10-26-v2-kr-paper-spec.md)입니다.

`analytics`는 `java.*`만 씁니다. 저장본 JSON을 읽는 일(`support.Json`)과 계산 입력 타입으로
바꾸는 일(`support.FlowJson`)은 서비스 쪽에서 끝냅니다 — JSON 라이브러리가 바뀌어도 계산 코드는
그대로입니다.

**왜 나눴나** — 이 계산들이 이 프로젝트에서 가장 조용히 틀리는 곳입니다.
표본이 부족한데 숫자를 만들어내거나, 배열이 한 칸 밀리거나, 미래 정보를 쓰거나.
저장소 의존성을 걷어내면 테스트가 이런 규칙을 직접 고정할 수 있습니다.

### 4-2. 정기 작업과 스케줄러 스레드

백엔드 정기 작업은 저장본을 `StoreReader.quietly`로만 읽고(수집을 깨우지 않음), DB 유일 제약으로 같은 일을 두 번 해도 한 번만
남깁니다([ADR 0008](adr/0008-backend-owned-tables-and-scheduled-jobs.md)). 모의 매매가 더한 작업은 일곱입니다.

| 작업 | 주기 | 하는 일 |
|---|---|---|
| `PaperRiskJob` | 5분 | 새 관측치(`paper.quotes`, 매시 :15 수집)가 있을 때만 장부에 적용 — 대기 주문 체결·스탑·분할·평가. 시장마다 차례로(시장 목록 빈 `PaperMarkets`, 운영 목록 미국 → 한국 — 한국은 출발일·한국 계좌 전에는 쉼) 그 시장 관측치를 그 시장 책에만 적용하고 기록 이름은 시장 접두어 + `risk`. 한국(`paper.kr.quotes`)은 시가 체결 장부 — 기업행위 3중 조건·미처리 보류, 밤 잠정 종가로 감지한 스탑은 다음 거래일 시가 주문(체결 때 금융위 종가로 다시 판정 — 장중 스탑 감시 `kr.stopWatch.mode`가 ON이면 감시가 덮은 종목은 내지 않고 다음 세션 감시에 맡기며, 덮지 못한 종목은 다음 거래일 첫 분(개장 10분 뒤) `AT_MINUTE` STOP(`NIGHT_FALLBACK`, 체결 때 같은 재판정) — ADR 0032 · 장중 기록 판 `kr.stopWatch.fill = ON`이면 장중에 적힌 감시 STOP은 대기가 아니라 밤이 다시 보지 않고, 금융위 D 순자산 줄 확정은 D 다음 거래일의 그 매도를 되감아 셈 — ADR 0045), 최고가는 금융위 종가로만, 보류 5거래일 넘음은 실행 기록 `detail.alerts`. 한국 Claude 계좌2의 매시·종가 주문(`AT_1000`~`AT_1500`·`NEXT_CLOSE` — 단계 2a, [명세](specs/2026-11-02-kr-claude2-stage2.md) §9)은 같은 체결 봉(E)에 붙인 목표 세션 1분봉(`paper.kr.timed`)으로 `KrTimedLadder`가 풀고(시가 → 매시 10~15 → 종가, 시점마다 매도 → 매수), 1분봉이 아직 없거나 실패면 기다림(다음 관측치에서 E 가격으로) — 매시 체결은 금융위 확정 조정을 하지 않고 종가 체결은 금융위 종가로 확정 조정. 한국은 새 관측치가 없는 주기에도 금융위 확정 조정만 돌림(금융위 값은 관측치와 따로 들어옴 — 확정 조정 행을 썼거나 순자산 줄이 확정이 됐거나 새 오류가 났을 때만 기록, `detail.confirmationOnly`). 미국 Claude 계좌2의 시각 지정 주문(`NEXT_OPEN`·`AT_1000`~`AT_1500` — [ADR 0022](adr/0022-us-claude-book2-timing.md))은 시간별 관측치로 체결하지 않고(`fillable` 제외) 분할·가격 갱신 뒤의 단계 2b(`UsTimedFills`)가 1분봉 저장본(`paper.bars.us`)의 고른 시각 창으로 T 순(같은 T는 시장 시각 순 — R2b로 늦게 푼 주문은 그 봉 시각·R3는 그 관측치 수집 시각, 같은 시각은 매도 → 매수; 매수 봉보다 뒤 시각에 R2b·R3로 판 매도 대금은 그 매수의 현금·순자산에 쓰지 않음)에 풀고, 만료는 2b 뒤(그 세션 1분봉으로 풀 수 있는 것을 다 푼 다음 — 세션이 끝난 관측치면 관측치 전에 받은 1분봉 저장본의 완성된 봉도 씀, 목표 세션 가격 밖으로는 체결하지 않음)에 함. 그런 주문이 남은 관측치는 1분봉 저장본이 그 관측치 수집 시각 뒤에 들어오거나 상한(`claude2.barsWaitMinutes`)이 지날 때까지 그 계좌만 처리를 미룸(멱등 키 그대로 — 다음 점검이 다시 봄, 처음 미룸만 `waiting`으로 기록하고 같은 관측치를 다시 미루기만 한 주기는 기록하지 않음, 실패 기억에 넣지 않음). 2b 뒤에도 기준 시각이 지났는데 풀리지 않은 시각 지정 주문의 종목은 그 관측치의 스탑에서 빼고 다음 관측치에서 그 주문을 먼저 푼 뒤 그 관측치 가격으로 다시 봄(notes '스탑 판정을 다음 관측치로 미룸' — 미룬 관측치의 트리거는 이어 가지 않음) |
| `PaperDecisionJob` | 10분 폴링 | 미국 세션 다음 날 아침(KST)에 그 거래일 결정을 한 번(`decisionBeforeOpenMinutes`·`kr.decisionBeforeOpenMinutes`를 켜면 다음 거래일 개장 그 분 전 — `DecisionTiming`, 실행 문맥 `MarketRun.decisionInstant`가 한 곳에서 바꿈, [ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md)) — 관측치 처리 → 게이트 지표 → (재선정일이면) 기관 선정 → 규칙 계좌 → Claude 계좌. 두 계좌의 오류는 따로 잡음. 시장마다 차례로(시장 목록 빈 `PaperMarkets`, 운영 목록 미국 → 한국 — 한국은 출발일·한국 계좌 전에는 쉼) 그 시장 달력·결정 시각·관측치·책으로 돌고, 게이트·13F 선정·13F 규칙 계좌는 미국 전용 단계, 한국 규칙 계좌는 수급 규칙(`KrRuleBookService` — 재선정일·따라잡기만 매수, 입력은 결정 행에 동결, 기한 D+1 01:00이 지나면 그 세션 `NO_TRADE` 행), 한국은 '그날 종가 관측치' 대신 자료 게이트 ①~⑥(`KrDecisionGates` — 미달이면 `DATA_NOT_READY`로 기다림, 게이트 ③과 결정이 같은 입력 읽기, 수동 결정도 결정 창·게이트 안에서만), 기록 이름은 시장 접두어 + `decision`. 한국 Claude 계좌는 그 실행의 관측치·읽은 순간(그 실행의 지금)으로 한국 패킷(`KrPacketBuilder`)·한국 스키마를 쓰고 같은 관측치로 검증하며, 기한이 지나면 부르지 않고 그 세션 `SKIPPED` 행(사유·기한 전 마지막 판정 — 작업 기록 `claudeGates`)을 남김. 한국 계좌가 모두 시작 전이면 정기 결정 대신 출발(`KrStartPipeline`) — 출발일 S 이후 세션의 결정 창(S 22:30 ~ S+1 01:00, 미루면 다음 KR 거래일 창)에서 자료 게이트를 통과하면 규칙 계좌(재선정과 같은 계산)·Claude 계좌(S 밤 판 출발 패킷 — 호출 대기 한도는 기한 안으로)·벤치마크 두 계좌의 다음 거래일 시가(`NEXT_OPEN`) 주문을 네 계좌 한 트랜잭션으로 씀(`STARTED`; 기한을 넘기거나 Claude가 상한·재시도 1회 뒤 오류·거절이면, Claude 응답 뒤 쓰기가 실패해도 어느 계좌에도 쓰지 않고 `START_POSTPONED` — 다음 KR 거래일). Claude 호출의 하루 상한은 두 책 공통이고 수동 호출은 정기 작업 몫(`apiScheduledReserve`)을 남긴 문턱까지. 한국의 미룸·출발 오류 횟수·기한 전 마지막 판정·기한 지남 기록 한 번은 그 세션 작업 기록에서 다시 읽어 재기동해도 같고(기다림은 그 세션 한 줄로 기록 — 이어지면 그 줄을 늘림), 장부의 그날 보류는 주문 행 표시(V16). 미국은 규칙 → Claude 계좌1 → **Claude 계좌2**(ADR 0022 — 설정 `claude2.enabled`일 때만, 같은 잠금·같은 설정 판, 오류 횟수는 (시장, 거래일, 계좌2)로 따로). 계좌2는 계좌1이 기다리는 확정 종가 관측치에 더해 계좌2 장부가 그 관측치를 처리했어야 하고(1분봉 기다림 풀림 — 기한 뒤에도, 단 개장 전 컷오프가 지났으면 기다리지 않고 그 세션 `SKIPPED`; 계좌2만 남아 같은 관측치로 기다리기만 한 주기는 기록하지 않음 — 결과 `BARS_WAITING`(출발의 관측치 사슬 기다림도 같고, 관측치 저장본이 없는 실행은 '없음'끼리 같은 관측치), 그 주기 장부에 처리한 책·오류·알림이 있으면 기록하고 계좌2 장부가 그 관측치에서 오류로 보류됐으면 1분봉 기다림이 아니라 그 보류로 적음), 두 계좌가 한 실행에서 결정하면 시장 입력을 한 번 읽어 함께 씀(입력 동결 — 계좌 비의존 일곱 섹션은 바이트까지 같음, 결정 행 `sharedWith`·`marketSectionsSha256`). 따로 도는 실행(재시도·수동·계좌1이 앞선 실행에서 결정함)은 같은 거래일 계좌1 정기 결정 행의 일곱 섹션을 가져옴. 목표 세션 09:15 ET(개장 전 컷오프, `America/New_York`)를 넘기면 그 세션 계좌2만 `SKIPPED`, 결정 주기 호출 상한 `claude2.maxCallsPerCycle`(같은 기준 거래일의 계좌2 정기·출발·장중 확인 행 — 1 + 재시도). 단계 2(설정 `claude2.checkpoints`)를 켠 아침 결정의 응답 `checkpoint`(다음 세션의 확인 시각·자료·감시 목록)는 같은 트랜잭션에서 `paper_checkpoints`에 `PLANNED`로 쓰고(요청이 규칙에 맞지 않으면 `SKIPPED CHECKPOINT_INVALID`, 같은 세션을 다음 결정이 요청 없이 대신하면 `SKIPPED SUPERSEDED`). 계좌2가 시작 전이면 정기 결정 대신 앞으로 체결 출발(`INITIAL` — 정기와 같은 패킷, 그 거래일 창에 한 번, 해 봤는지는 작업 기록 `claude2.startTried`; 그 실행의 관측치 사슬 고리(`exec-audit`의 `quotesChain`)가 아직 없으면 부르지 않고 다음 주기 — 시도로 세지 않음, 수동 출발은 400; 성공하면 같은 트랜잭션에서 운용·출발일 S·S 순자산 줄, 실패하면 아무것도 쓰지 않고 다음 창) |
| `PaperAdminService` 출발일 종가 | 30분 | 출발일 확정 종가를 `paper_start_prices`에 한 번 얼림 — 배당락 뒤 수정주가로 낮아진 값이 사후 체결에 쓰이지 않게 |
| `PaperReviewJob` | 30분 | 그 시장의 여는 시각(미국 일요일 21:00 · 한국 일요일 22:00 KST — 시장 코드 상수, 2026-11-02 서버 일요일 밤 창으로 — 처음 토 09:00·토 22:30) 뒤, 미국은 그 주 확정 종가를 장부가 반영하면, 한국(확정 조정 시장)은 금요일 잠정 종가 순자산 줄이 있으면 그 주 복기를 한 번(`paper_reviews`, Claude 1회 — 하루 상한을 결정·제안과 같이 셈, 수동 실행은 상한 − `apiScheduledReserve`까지, 제안은 PENDING만). 거절 주문의 가정 진입은 시장 규칙 — 미국 다음 세션 종가, 한국 다음 세션 시가(없으면 그 세션 종가로 근사 `isProxy`, 사용자 결정 v5). 수동 실행과 한 잠금(정기는 기다리지 않음). 시장마다 차례로 그 시장 달력의 주·여는 시각·Claude 책으로 돌고 기록 이름은 시장 접두어 + `review`(복기 행은 시장마다 한 주 한 행 — V14 기본키 (market, week_ending)) 입력은 판 2([ADR 0038](adr/0038-decision-continuity.md)) — 그 시장 Claude 계좌 전부의 결정과 그 뒤 사실(지수·계좌 수익률·관심 종목 가격·결정 패킷이 본 매크로 값), 그 세션 장중 판단, 바로 앞 복기의 요지. 판 3([ADR 0051](adr/0051-review-attribution-and-errors.md))부터 계좌마다 수익 귀속(`attribution` — 위험 노출의 몫과 나머지, 지수가 오른 구간·내린 구간의 수익률) |
| `PaperExecutionAuditJob` | 5분 | 미국 Claude 계좌2 실험의 측정([ADR 0022](adr/0022-us-claude-book2-timing.md) — 단계 0부터) — 미국 Claude 계좌(계좌1·계좌2) 결정 주문 가운데 목표 세션(기준 거래일 다음 거래일)이 최근 8일 안인 것마다, 시가(09:30 ET)·매시(10:00~15:00 ET)·종가·계좌1식(실제 체결)으로 체결했다면의 원가격(반사실)과 1분봉 저장본의 지연을 `paper_order_exec`에 적음(1분봉 `paper.bars.us`·관측치 `paper.quotes`를 조용히 읽기만, 시각은 그 세션 날짜의 뉴욕 시각). 시점마다 처음 구한 값을 고치지 않고, 못 구한 시점은 null로 두었다가 다음 저장본에서 다시 봄. 장부 잠금을 잡지 않고 장부 표는 읽기만, 쓰기는 자기 트랜잭션 하나. 새로 쓴 것이 있을 때·오류일 때만 기록(`exec-audit` — 미국 개요의 작업 기록 10건 셈에서는 빼고 상태 응답에는 실림). 계좌2 주문의 계좌1식 기준(`NEXT_OBSERVATION`)은 체결 조건 ①②④를 통과한 **첫** 관측치 저장본의 종가를 그것이 첫째임을 증명한 때만 적음 — 계좌2 행이 있고 `claude2.enabled`가 켜졌거나 계좌2가 출발했을 때(배포만으로는 기록이 늘지 않음) 새 저장본을 처음 볼 때마다 작업 기록에 고리(`quotesChain` — 앞 저장본·수집기 실행 기록 `collector_task_runs`의 사이 `paper_quotes` 실행 수)를 남기고, 주문 생성 이하 고리가 모두 '사이 실행 한 번'일 때만(아니면 끝까지 null). 사슬 계산이 실패하면 그 실행은 계좌2 기준만 보지 않고 감사는 그대로(기록 `chainError`). 늦게 풂(`late_resolved`)은 체결 행으로 셈(대체 칸이거나 장부 반영이 T + 71분 뒤 — T 창을 보지 못한 첫 관측치의 다음 관측치에서 푼 것은 늦음 아님). 시장을 돌지 않는 미국 전용 작업 |
| `PaperCheckpointJob` | 60초 | 미국 Claude 계좌2 장중 확인(단계 2 — [ADR 0022](adr/0022-us-claude-book2-timing.md), 설정 `claude2.checkpoints`) — `PLANNED` 행마다 확인 시각 T(그 세션 날짜의 뉴욕 시각) + 2분 ~ + 20분 창에서 Claude를 **한 번** 부름(재시도 없음 — 결정 행 kind `CHECKPOINT`, 기준 거래일 = 아침 결정의 d, `UNIQUE`가 세션당 한 번을 강제). `MINUTE`는 T 뒤에 받은 그 확인의 감시 저장본(`paper.watch.us`)이, `HOURLY`는 그 세션의 시간별 관측치가 있어야 부르고(창 끝까지 없으면 `EXPIRED`), 창을 놓치면 `EXPIRED WINDOW_MISSED`(나중에 대신 부르지 않음), 결정 주기·하루 상한이면 바로 `EXPIRED`, 계좌2가 운용 중이 아니거나 T가 마감 30분 전 뒤·임시 휴장이면 `SKIPPED`. 자기 잠금(결정 작업의 잠금을 쓰지 않음), 저장본은 `StoreReader.quietly`로만, 호출은 장부 잠금 밖·쓰기(확인 결정 행·REPLACE의 대기 주문 대신함과 새 주문·행 `DONE`)는 장부 잠금 안 한 트랜잭션. REPLACE는 기준 시각이 아직 오지 않은 대기 주문만 대신하고 새 주문은 T가 지난 대기 주문을 체결로 본 예상 상태로 검증(장중 시장가 `MARKET` 포함). 행 상태를 바꾼 주기·오류만 기록(`checkpoint`). 수동 실행 경로 없음 |
| `PaperNotifyJob` | 60초 | 모의 매매 텔레그램 알림(사용자 요청 2026-11-02, 설정 `notify.telegram` 기본 켬) — 서버(`dashboard.paper.enabled`)이고 `TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID`(서버 `.env` — 운영 봇, 시장별 봇은 `TELEGRAM_US_BOT_TOKEN`·`TELEGRAM_KR_BOT_TOKEN`이고 비면 운영 봇으로, 보낸 자리는 시장마다 따로)가 둘 다 있을 때만, 새 결정마다 요약 한 통(그 결정이 낸 새 주문 포함), 새 체결과 결정 없이 생긴 주문(스탑 매도 등)은 계좌·트랜잭션 묶음마다 한 통(2026-11-07 사용자 요청 — 같은 책·이어진 번호·만든 시각 2초 안, 체결 묶음은 매도 먼저 체결마다 한 줄과 합계 줄·체결일·기록 시각 한 번)을 일어난 순서로 보냄(글은 `PaperNotifications` — MarkdownV2 서식. 모든 텔레그램 글의 모양은 `PaperTelegram`의 도우미 한 벌 — `[분류] 제목`, 빈 줄로 나눈 구역(굵은 이름 + 줄들), 목록 `•`·딸린 줄 `└`·할 일은 번호, 모델 글은 문장마다 한 줄(2026-12-22), 서버 스크립트의 글은 같은 차례의 평문, 보내기는 `PaperTelegram` — 서식을 거절하면 평문으로 한 번 더, 일어난 지 60초 지난 것만, 체결·주문은 500행까지 읽어 다 찬 묶음만, 한 주기 최대 20통·통 사이 1.1초 — 긴 묶음은 보내는 쪽이 줄 경계에서 나눔). 어디까지 보냈는지는 작업 기록 `notify.telegram`의 상세 `cursor`(체결·결정 없는 주문 번호 — 묶음의 마지막 번호로만 옮김, 결정 시각·번호 — 재시도가 결정 시각을 새로 써 재시도 결과도 한 통 더)이고, 처음 켜면 지금 자리에서 시작, 한 통이 실패하면 거기서 멈추고 다음 주기에 그 묶음부터. 설정을 끄면 보내지 않고 자리만 옮김. 장부 잠금·트랜잭션 밖에서 보내 체결에 영향 없음, 읽기만(`PaperStore`). 한국 장중 기록 판(`kr.stopWatch.fill = ON` — ADR 0045)이면 장중 감시 STOP 체결도 장중에 한 통(그 밖의 한국 체결은 밤 장부 뒤) |
| `SourceAlertJob`(feature.info) | 5분 | 수집 출처 끊김 알림([ADR 0035](adr/0035-info-collection.md) — ADR 0026의 닫힘 알림을 넓힘) — 차단 통과 수집 계층(polite) 출처가 차단(거부 물러남·사람 확인·포기)·형식 바뀜(연속 2회)·받지 못함(연속 3회)·오래 못 받음(간격 상한의 3배)이면 텔레그램 한 통, 풀리면 한 통(운영 봇, `TELEGRAM_*`이 있을 때만 — `PAPER_ENABLED`와 무관). 수집기 표 `fetch_source_state`를 읽기만 하고, 알린 것·못 보낸 것은 백엔드 표 `source_alerts`(V34)에 둬 다시 떠도 되풀이하지 않음. 같은 판정을 화면의 안내 띠가 `GET /api/info/sources`로 읽음. 자료 날짜가 멈춘 태스크도 같은 길로 한 통, 날짜가 따라잡으면 한 통(종류 `aged`, 모든 태스크 대상 — [ADR 0061](adr/0061-content-age-and-market-data.md)) |
| `SearchWatchAlertJob`(feature.search) | 15분 | 정보 검색 관심 대상 알림([ADR 0041](adr/0041-info-search-watch.md) 단계 6 — 계약 §9-5) — 알림을 켠 관심 대상(`search_watches.notify`, V38 — 기본 꺼짐)마다 새 글(새 글 수와 같은 규칙) 가운데 마지막 알림 뒤·표에 들어온 지 6시간 안인(`added_at`, V45) 글이 있으면 알림함 사건(`SEARCH_WATCH`, 그 대상의 타임라인 주소) 하나를 만들고 `notified_at`을 고침. 텔레그램은 보내지 않음. 수집기 표 `search_watch_items`를 읽기만(수집을 일으키지 않음) |
| `SecurityAlertJob`(feature.security) | 15분 | 보안 공지 알림([ADR 0046](adr/0046-security-notices.md) 결정 7) — 읽을 때와 같은 판정을 계산해 기록에 없는 '해당' 공지마다 알림함 사건(`SECURITY_NOTICE`, `/security?ntt=<번호>`)과 텔레그램 운영 봇 한 통(한 주기에 여럿이면 한 통에 묶음). 알린 것·못 보낸 것은 백엔드 표 `security_alerts`(V40)에 둬 텔레그램이 실패하면 다음 주기에 다시 보냄. 글에는 제품 이름·CVE 건수·화면 자리만(설치 버전은 텔레그램·로그에 넣지 않음). 버전 목록이 없으면 '해당'이 없어 0건. 같은 주기에 판정에서 모은 '배포판 추적기에 물어볼 것'을 백엔드 표 `security_tracker_wants`(V42)에 맞춤(2026-11-21 덧붙임 — 수집기가 하루 최대 4번 실행 안에서 물어 `distro_cve_status`에 씀) |
| `PaperKrExecutionAuditJob` | 5분 | 한국 실행 감사(한국 Claude 계좌2 단계 2c — [명세](specs/2026-11-02-kr-claude2-stage2.md) §11) — 한국 Claude 계좌(계좌1·계좌2) 결정 주문 가운데 목표 세션(기준 거래일 다음 KR 거래일)이 최근 8일 안인 것마다, 시가(개장 창 — 계좌1식 기준)·매시(10:00~15:00 KST)·종가로 체결했다면의 원가격(반사실)을 `paper_order_exec`에 적음 — 토스 1분봉 `paper.kr.timed`(창 R1·R2·마감 단일가 봉만, 대체 없음)를 조용히 읽기만 하고 종가의 NXT 여부는 관측치 `paper.kr.quotes`. 시점마다 처음 구한 값을 고치지 않고, 지연은 늘 null, 늦게 풂은 계좌2 체결에서(대체 출처 `TOSS_1M_LATE`·일봉 시가이거나 E 밤 한국 결정 기한 뒤 관측치로 체결). 장부 잠금 없음·장부 표는 읽기만, 새로 쓴 것·오류일 때만 기록(`kr.exec-audit` — 한국 상태 응답의 작업 목록). 미국 작업과 따로(관측치 사슬·Yahoo 조건을 건드리지 않음), 수동 실행 경로 없음 |
| `PaperKrCheckpointJob` | 60초 | 한국 Claude 계좌2 장중 확인(단계 2b — [명세](specs/2026-11-02-kr-claude2-stage2.md) §10, 설정 `kr.claude2.checkpoints` 기본 켬) — 밤 결정이 요청한 `PLANNED` 행마다 확인 시각 T(그 세션 날짜의 서울 시각) + 2분 ~ + 20분 창에서, T 뒤에 받은 그 확인의 감시 저장본(`paper.watch.kr` — 수집기 `paper_watch_kr`가 T 뒤 한 번)이 있으면 Claude를 **한 번** 부름(재시도 없음 — 결정 행 kind `CHECKPOINT`, 기준 거래일 = 밤 결정의 d). 사유·쓰기 규칙은 `PaperCheckpointJob`과 같고(결정 주기 소상한·시간별 피드는 없음), 패킷은 `KrCheckpointPacket`(밤 결정·장부·대기 주문·예상 상태·감시 봉·밤 `12_hardRules`), REPLACE는 기준 시각이 아직 오지 않은 대기 주문만 대신하고 새 주문(`MARKET`·남은 `AT_*`·`NEXT_CLOSE`)은 `KrExpectedState` 위에서 검증. 한국 체결은 그 밤 장부가 `paper.kr.timed` 사다리로. 미국 작업과 따로(실험 중인 미국 작업을 건드리지 않음), 행 상태를 바꾼 주기·오류만 기록(`kr.checkpoint` — 한국 상태 응답의 작업 목록), 수동 실행 경로 없음 |
| `PaperIntradayJob` | 60초 | 미국 Claude 계좌1·계좌2의 **장중 판단**(자유 시점 판 — [ADR 0027](adr/0027-free-fill-timing.md) 결정 3·4, 스위치 `claude.freeTiming`·`claude2.freeTiming`을 켠 결정이 예약한 것) — 고정 일정 판([ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md), `intradayFixed`·`kr.intradayFixed`)을 켜면 예약 대신 코드가 개장 1시간 뒤·마감 40분 전에 한 행씩 넣고(`IntradayScheduler.fixedTime` — 30분 넘게 놓치면 넣지 않음, `intradayFixedTimes`·`kr.intradayFixedTimes`가 `CLOSE_ONLY`면 마감 40분 전 한 행만) 사건은 하락·스탑 근접만 판단을 하나 더함 — 계획 행(`paper_intraday_plans` — 계좌·세션·순번, 세션마다 계좌별 최대 3번(설정 `intradayMaxPerSession`, 키가 없으면 2 — [ADR 0031](adr/0031-open-offset-window-intraday-budget.md)), 시각은 개장 + 10분 ~ 마감 − 30분·간격 20분)의 `PLANNED` 행마다 확인 시각 T(그 세션 날짜의 뉴욕 시각) + 2분 ~ + 20분 창에서 Claude를 **한 번** 부름(재시도 없음 — 결정 행 kind `INTRADAY_<순번>`, 기준 거래일 = 그 세션 결정의 d). 그 결정이 쓴 판(자유 시점 판 시스템 프롬프트·장중 판단 응답 스키마)으로 부르고, 응답은 `KEEP`·`REPLACE`(장중 확인과 같은 규칙 — 예상 상태로 검증, 기준 시각이 남은 대기 주문만 대신함)에 주문 시점 둘(장중 시장가·그날 남은 분 단위 지정 시각 — 종가는 [ADR 0050](adr/0050-claude-menu-no-close.md)이 뺌)과 다음 판단 예약(`nextCheckpoint` — 다음 순번 행을 넣거나 바꿈). `MINUTE` 판단은 감시 저장본(`paper.watch.us`)의 신원 목록에 자기 행(계좌·세션·시각·순번)이 있어야 부름. 예약 행은 정기 문턱, 운영자가 당긴 행은 수동 문턱, 계좌2는 결정 주기 소상한(결정·재시도·장중 판단 합)도 봄. 멈추려면 `intradayMaxPerSession`을 0으로(계좌2는 `claude2.enabled` 끔) — 그 행은 창 뒤 `SKIPPED INTRADAY_OFF`. 끈 판의 `PaperCheckpointJob`과 서로의 표를 보지 않음. 주기마다 계획 행을 읽기 전에 `IntradayScheduler`가 보장 1회(`intradayMinPerSession` 1 — 세션 중간 개장 + 180분까지 예약이 없으면 행 하나, 출처 `GUARANTEE`, 정기 문턱)와 사건 당김(`intradayEvents` — 장중 스탑 감시 저장본의 보유 ±4%·SPY ±1.5%·스탑 2% 안, 가장 이른 예약을 당기거나 하나 덧붙임, 출처 `EVENT`)을 함(둘 다 기본 꺼짐). 장중 판단 호출만 effort `intradayEffort`(없으면 `effort`). 작업 기록 이름 `intraday` 판단 이어받기 스위치(`continuity` — [ADR 0038](adr/0038-decision-continuity.md))를 켠 설정 행이면 패킷에 그 세션 결정의 요약·주문 논거(`3b_decision`), 그 결정의 조건을 장중 값으로 매긴 `3c_carried`, 그 결정 뒤의 사건 뉴스(`3d_events`), 보유 행의 진입 논거가 실림(한국 작업은 `kr.continuity`). 장중 값 채우기(`intradayValues` — [ADR 0056](adr/0056-intraday-link-values-and-skip.md), 기본 꺼짐)를 켜면 그 조건을 매길 값에 그 세션 결정의 하루 한 번 값(`hyOas`)을 더하고 조건 줄에 값의 출처(`valueFrom`)를 붙이고, 건너뛰기(`intradaySkipUnchanged`, 기본 꺼짐)를 켜면 고정·보장 행 가운데 보낼 패킷으로 판정해 달라진 것이 없는 행을 부르지 않음(SKIPPED `NO_CHANGE`, 호출 번호를 쓰지 않음 — 값 채우기만 켠 판은 판정만 작업 기록에) |
| `PaperKrIntradayJob` | 60초 | 한국 Claude 계좌1·계좌2의 **장중 판단**(자유 시점 판 — [ADR 0027](adr/0027-free-fill-timing.md) 결정 3·4, 스위치 `kr.claude.freeTiming`·`kr.claude2.freeTiming`을 켠 밤 결정이 예약한 것) — 미국 `PaperIntradayJob`과 같은 규칙을 한국 달력·한국 패킷(`KrCheckpointPacket`의 자유 시점 판 칸)·한국 장중 판단 응답 스키마로: 확인 시각 T(그 세션 날짜의 서울 시각) + 2분 ~ + 20분 창에서, T 뒤에 받은 감시 저장본(`paper.watch.kr`)의 신원 목록에 자기 행이 있을 때 한 번 부름(재시도 없음 — 결정 행 kind `INTRADAY_<순번>`). REPLACE 검증의 신선도는 그 밤 결정의 순간으로 셈(입력 동결). '기준 시각이 남은 대기 주문'은 한국 표로 셈(시가 = 그날 개장 09:00 — 09:30 전의 교체가 이미 지난 시가 주문을 취소하지 않음). 결정 주기 소상한은 없고 하루 상한만. 창은 09:10~14:50 KST(개장 + 10분 ~ 종가 단일가 − 30분), 보장(개장 + 150분 — 보통 날 11:30)·사건(069500 ±1.5%)·effort는 미국과 같은 규칙(`kr.intradayMinPerSession`·`kr.intradayEvents`). 멈추려면 `kr.intradayMaxPerSession`을 0으로. 장중 값 채우기·건너뛰기([ADR 0056](adr/0056-intraday-link-values-and-skip.md) — `kr.intradayValues`·`kr.intradaySkipUnchanged`, 기본 꺼짐)는 미국과 같은 규칙에, 장중 값으로 매크로 카드 저장본의 원/달러를 수집 요청 없이 읽음. 작업 기록 이름 `kr.intraday` |
| `PaperStopWatchJob` | 20초 | **장중 스탑 감시**([ADR 0032](adr/0032-paper-intraday-stop-watch.md), 스위치 `stopWatch.mode`·`kr.stopWatch.mode` = OFF·SHADOW·ON, 기본 OFF) — 그 시장 판정 창(개장 10분 뒤 ~ 마감 5분 뒤)에 새 감시 저장본(`paper.stopwatch.us`·`paper.stopwatch.kr`, 수집기 session 군)이 들어오면 운용 중인 규칙·Claude 계좌1·2의 보유마다 5분 격자 두 번이 이어서 스탑가 이하인지 판정(`StopWatch` — 갭 가드: 첫 봉 ≤ 전일 원시 종가 × 0.85·원시와 수정 전일 종가가 다르면 그날 감시에서 뺌). SHADOW는 '걸렸을 것'만 작업 기록에, ON은 STOP 대기 주문(감지 뒤 처음 시작하는 분의 장중 시장가 — [ADR 0044](adr/0044-market-first-minute-after-creation.md), 장 끝 여유 안이면 종가 — 체결은 기존 1분봉 사다리). 장부 잠금 안, Claude 호출 없음. 작업 기록 `stopwatch`·`kr.stopwatch`(주문·걸렸을 것·가드·늦은 저장본일 때만). 한국은 판정 뒤 주기마다(판정 쪽 조기 반환·예외와 상관없이) **장중 체결 단계**(`KrStopFillStep`, 스위치 `kr.stopWatch.fill` = OFF·SHADOW·ON, 기본 OFF, 감시 ON일 때만 뜻 — [ADR 0045](adr/0045-kr-intraday-stop-fill.md)): 감시 저장본으로 장중 STOP의 R1 체결(라벨 T+1 시가 — 밤과 같은 사다리 함수)을 셈해 SHADOW는 주문 근거 `intradayFill`에 남기고 밤 체결과 대조, ON은 관문(장부 밀림·시간 순서·기업행위·실제 계좌 창 + 60초)을 지난 체결을 장부에 적고 그 세션 밤 처리 뒤 사후 점검(운영 알림, 되돌리지 않음). 판정·읽기는 장부 잠금 밖, 쓰기는 잠금 안 다시 확인 뒤. 작업 기록 `kr.stopwatch.fill`. 살아 있음 신호(2026-11-07): 시장별 지금 상태(`StopWatchStatus` — 프로세스 메모리, 상태 응답 `stopWatch`)와 판정 창이 끝난 뒤 첫 회차의 세션 요약 한 줄 `stopwatch.summary`·`kr.stopwatch.summary`(SHADOW·ON인 거래일, 세션마다 한 번 — 마감 뒤 기동이면 남기지 않음). 마지막 격자 판정 기록(2026-11-12, QA-384): 그 세션의 격자 끝을 판정한 회차가 같은 장부 잠금 안에서 `stopwatch.lastgrid`·`kr.stopwatch.lastgrid` 한 줄을 남기고, 장부의 격자 끝 뒤 대체 스탑 판정(미국 마감 뒤 관측치·한국 밤)은 이 기록(ON)이 있을 때만 감시에 맡김 |
| `PaperBriefingJob` | 60초 | **마감 브리핑**([ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md), 스위치 `briefing.enabled`·`kr.briefing.enabled` — 기본 꺼짐) — 시장마다 정규장 마감 + `afterCloseMinutes`분(기본 30, 조기 폐장·장 시간 변경일은 그날 마감) ~ + 3시간 창에서 그 세션의 브리핑을 **한 번** 만들어 그 시장 텔레그램 봇으로 보냄. 사실(`Briefing.facts` — 매크로 카드 저장본·계좌별 순자산과 일 변화·노출·보유·그날 체결·대기 주문·그 세션을 목표로 한 결정과 장중 판단·남긴 조건의 충족 여부)은 코드가 만들고(종목 가격에 건 조건은 장부 가격, 한국 장부가 그 세션 종가를 받기 전이면 장중 스탑 감시 저장본의 마지막 가격 — 지금 값이 아니면 언제 것인지 적음), Claude 한 번(브리핑 지시문 + 지금 프레임 판 렌더링, 응답 스키마 `briefing.schema.json`, 하루 상한에 세고 정기 결정 몫의 예약은 쓰지 않음, 재시도 없음)이 해석·의견을 씀 — 받지 못하면 사실만. 행(`paper_briefings`)이 있으면 다시 부르지 않고, 보내기만 실패했으면 다음 주기에 같은 글을 다시 보냄. 장부·주문·패킷을 읽기만 하고 실제 계좌 자료는 읽지 않음. 작업 기록 `briefing`·`kr.briefing`(만든 주기만), 수동 실행 경로 없음 |
| `PaperClaude1CheckpointJob` | 5분 | 미국 Claude 계좌1 장중 확인(사용자 결정 2026-11-02 — 설정 `claude.checkpoint`, 시각 `claude.checkpointAtEt` 뉴욕 10:00~15:00, 기본 12:00) — 그 시각 뒤 ~ 마감 30분 전 창에서 그날 세션의 시간별 관측치가 그 시각 뒤에 저장되면 계좌1 결정을 **한 번** 더 냄(결정 행 kind `CHECKPOINT`, 기준 거래일 = 아침 결정의 d — 아침 정기 결정이 있어야 부름, 재시도 없음). 패킷·검증기·기록은 정기 결정과 같고 지시 한 줄만 더함, 호출 문턱은 정기 작업(하루 상한까지), 검증을 통과하면 앞선 대기 주문을 "다음 결정이 대신함"으로 취소하고 새 주문은 다음 시간별 관측치·그날 종가 체결. 창을 넘기면 그 세션은 건너뜀(기록 없음). 계좌2의 시각 지정 장치(`paper_checkpoints`)는 쓰지 않고, 이 주문은 실행 감사의 시점 메뉴 줄에서 뺌. 부른 주기와 예외로 끝난 주기(`ERROR` — 부른 뒤 결정을 기록하지 못했으면 그 세션은 다시 부르지 않음, 부르기 전 오류는 세션당 3번까지)를 기록(`claude1-checkpoint`), 수동 실행 경로 없음 |
| `RealTradeJob` | 10초 | 실제 매매([ADR 0028](adr/0028-real-trade-mirror.md), 백엔드 스위치 `REAL_TRADE_ENABLED` — 꺼져 있으면 아무것도 안 함) — 진행 중 실제 주문 추적, 끄는 중·이상 멈춤이면 이 기능의 미체결 취소만, 켜짐이면 그날 토스 장 운영 정보의 창(시가 맞추기·시가 뒤 마무리·장중 따라 하기·종가 — 따라 하는 책이 개장 10분 뒤 지정 시각으로 체결하는 날은 시가 맞추기 대신 그 시각부터 3분의 시장가 맞추기, 따라 하는 책의 STOP 매도는 그 시각부터 3분 안에 정수 보유 전량을 매도 — ADR 0033, 장중 기록 STOP은 그 세션 밤 처리 전까지 대기로 봄 — ADR 0045)마다 실제 보유를 새로 읽어 계획·전송. 장중 따라 하기의 선점은 장부 잠금 안(`PaperMirrorService.claim` — 장중 교체와 줄을 섬), 토스 호출은 잠금 밖. **전용 단일 스레드 스케줄러**라 아래 공유 풀을 쓰지 않습니다(Claude 호출이 풀을 잡아도 창을 놓치지 않게). 마지막 운용 평가액은 `real_trade_valuation`(V29)에 남겨 재기동 뒤 되살리고, 마지막 거래일 마감 + 10분 뒤 값이 없으면 거래일 장중이 아닐 때 15분마다 읽기 전용 사전 조회를 한 번(상태와 무관, 끄는 중·이상 멈춤 제외 — 휴장일·토스 점검에도 화면에 마지막 값, 2026-11-08) |
| `ManualAccountJob` | 30초·10분 | ISA 계좌([ADR 0029](adr/0029-isa-manual-account.md)·[ADR 0034](adr/0034-isa-balance.md), `dashboard.paper.enabled`일 때만, 시작(잔고 행)한 ACTIVE 계좌만) — 30초마다(`dashboard.manual.stop-interval-ms`) 규칙 계좌의 오늘 STOP 매도마다 장중 스탑 지시를 만들어 바로 텔레그램(종목 코드·이름·수량만 — ADR 0033), 장 중반((개장+마감)/2)과 마감 30분 전에 미확인 지시·스탑 지시를 종류별로 한 번씩 다시 알림. 나머지는 10분마다: 세션 마감이 지난 미확인 지시를 닫고(SKIPPED `expired` — 앞 지시를 기다리지 않음. 스탑 지시는 닫지 않고 사용자가 확인·건너뜀할 때까지 대기 중이며, 앞 세션 스탑 지시가 대기 중이면 다음 세션 지시를 만들지 않고 08:30에 건수만 알림 — QA-990), 한국 규칙 계좌의 결정일 D 정기 결정이 끝나고 모의 장부가 다음 세션 E까지 따라잡았으면 지금 잔고로 E의 시가(규칙 계좌가 개장 10분 뒤 지정 시각이면 그 시각 이후 시장가) 매매 지시를 한 번 만들고(목표가 비거나 불완전하면 만들지 않고 다음 주기에 다시), E 08:30 KST 뒤 텔레그램 한 통(못 보내면 다음 주기에 다시). 잔고는 쓰지 않습니다(자동 기록 없음 — '확인'은 화면). 증권사 호출 없음. `RealTradeJob`처럼 **전용 단일 스레드 스케줄러** |

- 텔레그램 문답(`feature.askbot.TelegramAskLoop`, [ADR 0059](adr/0059-ask.md))은 `@Scheduled`가 아니라 자기 데몬 스레드(`telegram-ask`) 하나에서 돕니다 — `getUpdates`의 50초 대기가 스레드를 늘 잡기 때문입니다.
  `TELEGRAM_ASK_ENABLED`·토큰·대화방(양의 정수)·스케줄러가 모두 맞을 때만 뜨고, 종료 때 기다리지 않습니다.
- **스레드 8개**(`application.yml`의 `spring.task.scheduling.pool.size`, Spring Boot 기본 1개 — 4에서 5는 계좌2 단계 2의 장중 확인 작업, 5에서 6은 계좌1 장중 확인 작업, 6에서 8은 장중 스탑 감시 작업(20초)이 Claude 호출에 밀리지 않게 — ADR 0032). 결정 작업이 Claude를 부르는 몇 분
  (한도 `claude-timeout-seconds` 300초) 동안 리스크 점검·알림·국면 기록이 그 뒤에 줄을 섰기 때문입니다. 주간 복기도 Claude를 부르는
  동안 한 스레드를 붙잡습니다(출력 한도가 결정 32,000토큰, 복기 128,000토큰이라 복기만 대기 한도가 따로 `review-timeout-seconds` 1,800초 — QA-475·QA-1057). 이 풀을 쓰는 정기 작업은 모두 14개입니다(모의 매매 일곱 + 인증·계정 다섯 · 알림 · 국면 기록) —
  장중 확인 호출(최대 300초 — 계좌2·계좌1)은 서머타임에 한국 결정 창(22:30~01:00)과 겹칠 수 있어 풀 6 가운데 셋이 함께 Claude를 기다려도 리스크 점검이 줄 서지 않게 했고,
  실행 감사 작업은 DB 읽기·쓰기만이라 짧고[추정 — 단계 0에서 작업 기록의 시작·끝 시각으로 잼], 길면 리스크 점검 뒤에 붙이는 판으로 바꿉니다.
- 같은 작업은 fixedDelay라 스스로 겹치지 않고, 결정과 리스크 점검은 장부 잠금으로 줄을 섭니다. Claude 호출은 장부 잠금 밖에서
  하고, 응답을 받은 뒤 잠금 안에서 계좌가 일시정지·리셋됐는지 다시 봅니다. 정기 결정은 결정 잠금을 `tryLock`으로만 잡아, 수동
  결정이 쥐고 있으면 그 주기를 건너뜁니다. 계좌2 호출도 같은 실행의 미국 차례 안이라 길면 그 주기의 한국 차례가 늦습니다 — 겨울(EST)에는 계좌2 컷오프
  23:15 KST가 한국 결정 창(22:30~)과 겹칠 수 있어 그 시간에 계좌2를 켜거나 '계좌2 시작'을 누르지 않습니다(ADR 0022 '결과').
- `PAPER_ENABLED=false`(`dashboard.paper.enabled`)면 여섯 작업이 쉽니다. 화면의 수동 실행은 그대로 돕니다. Claude 계좌2(ADR 0022 단계 1)는 새 작업 없이
  결정 작업·리스크 점검 안에서 돌고, 단계 2의 장중 확인만 따로 작업(`PaperCheckpointJob` — 한국 계좌2는 `PaperKrCheckpointJob`)입니다.
  기동할 때 `PaperStartupLog`가 이 스택에서 정기 작업이 도는지 한 줄로 남기고(`make logs S=backend`), 로그인 없는 로컬에서 돌면 경고합니다 —
  장부는 한 곳에만 두기 때문입니다(ADR 0019·0020). 기동을 막지는 않습니다.

### 4-3. 화면 — 셸 · 화면 조립 · 패턴 (v2 1단계)

화면은 계산하지 않는다는 규칙은 그대로이고([ADR 0004](adr/0004-frontend-layering.md)), v2 1단계에서 그리기 층을 나눴습니다.

```
app/(dashboard)/layout.tsx  세션·읽지 않은 알림 수를 한 번 읽어 셸에 넘김(셸은 다시 읽지 않음)
components/shell/           1024px 이상: 왼쪽 나무 메뉴(경계를 끌어 폭 206~320px — 계정 메뉴에서 세 단계로도, 접으면 아이콘 레일 — lib/navWidth)·48px 상단바(빵부스러기·명령 팔레트 ⌘K·새로고침 아이콘(운영자)·알림 벨·계정 메뉴)
                            그 아래: 상단바(통합 검색·알림 벨)·하위 메뉴 줄·하단 탭 — 메뉴 표는 lib/nav.ts 하나(빵부스러기 lib/breadcrumbs, ADR 0042 결정 5)
components/screens/<탭>/    화면 조립(홈·모의매매 — 미국·한국은 같은 조립에 시장 인자, 검색 상세 — 종목·지표·기관) — 구역마다 따로 읽어 한 구역의 실패가 다른 구역을 비우지 않음
components/patterns/        자산 행·히어로·통계 타일·표·배지·KPI 띠·속성 목록·대상 머리·칸 틀·목록-검사·목차·검사 칸 틀·시각순 목록·거르기 목록·'읽는 법' 접기·로그 글 상자 — 빈값 "—"·추정·이전 값·출처 표시를 여기서 강제
components/charts/ · ui/    Recharts 래퍼(축 규칙)·표 히트맵(순차 팔레트) · 기본 조각(Radix 대화상자·서랍·토스트·메뉴·툴팁·머리 동작 영역)
lib/                        표시 규칙(서식·메뉴·검색·화면 모델) — React를 모르는 순수 함수
```

- **정보 구조**: 홈·시장·기관·모의매매·정보 검색·더보기(탭 표는 `lib/nav.ts`의 `TABS` 하나 — 2026-11-14에 한국 탭을 없애고 그 두 화면을
  더보기의 '한국 시장' 묶음(`NavItem.group`)으로, [ADR 0041](adr/0041-info-search-watch.md). 2026-11-18 사용자 요청으로 정보 수집 탭도 주소 그대로
  더보기의 '정보 수집' 묶음으로 — [ADR 0036](adr/0036-info-hub-krx-packet.md) 결정 1 덧붙임). 1단계는 옛 화면의 경로를 그대로 탭에 묶기만 하고(시장 → `/macro` 등), 옛 화면을 `/markets/…`로 옮기는 일은
  4단계입니다. 모의매매만 `/paper/us/*`로 옮겼고(옛 `/paper`는 리디렉션) 한국 책은 `/paper/kr/*`(같은 탭, 2단계 F2)입니다. 두 시장 모두 탭 '실제 계좌'는 모의 장부와 별개인 토스증권 실계좌 읽기 전용 조회입니다([ADR 0025](adr/0025-toss-real-account-readonly.md)). 한국 탭은 그 맨 위에 실제 매매 칸(켜기·끄기 — [ADR 0028](adr/0028-real-trade-mirror.md))이 있고, 계좌 읽기·모의 개요가 실패해도 그 칸과 끄기 단추는 보입니다. 한국 탭 줄에만 그 옆에 'ISA 계좌'(장부와 다음 시가 매매 지시, 주문 기능 없음 — [ADR 0029](adr/0029-isa-manual-account.md))가 있습니다. 검색 상세 화면
  (지표 `/markets/i/<키>`·종목 `/s/<시장>/<코드>`·기관 `/institutions/<CIK>`)은 2026-11-01에 열었습니다 — 시세·뉴스·종목 찾기는 백엔드
  `feature.detail`이 수집기 `/live/quote`·`/live/news`·`/live/symbols`(Yahoo·네이버·구글 뉴스, 짧은 캐시)를 중계하고 저장하지 않으며, 차트·13F는
  기존 경로를 씁니다([명세](specs/2026-11-01-search-detail.md)). 2026-11-16(작업대 P4, [ADR 0042](adr/0042-workbench-ui.md))부터 세 화면은 대상 머리 + 칸 틀(왼쪽 속성 · 가운데 탭 ·
  오른쪽 연결·출처)로 그리고, 탭은 화면 안 상태라 주소가 그대로입니다. 주소·차트 행·서식은 `lib/detail`(셸의 빵부스러기·명령 팔레트도 씀), 속성·연결 모델은 상세만 싣는
  `lib/detailEntity`입니다. 상세가 읽은 대상 이름은 넓은 화면 빵부스러기 마지막 칸(`hooks/useEntityCrumb`)과 명령 팔레트 '최근 연 대상'에 쓰입니다.
- **정보 검색(`/search`, [ADR 0041](adr/0041-info-search-watch.md))**: 화면이 백엔드 `feature.search`(`/api/search/{suggest,resolve,entity,feed,links}` — 회원)를 부르면
  백엔드는 입력을 검사하고 `external`(데모·`store_only`면 false)·`owner`를 붙여 수집기 `/live/search/*`를 중계합니다. 대상 풀기(Wikidata·SEC·DART·13F)와 출처 호출
  (구글·Bing·Yahoo·네이버·연합인포맥스, 단계 4부터 SEC 공시·EDGAR 전문 검색·DART 공시·Yahoo 투자의견·내부자 명단·GLEIF)·저장본 읽기·2년 자르기·중국어 제목·매체 제외·같은 글 가리기는 모두 수집기(`services/search*.py`)가 하고 결과는 메모리 캐시에만 둡니다.
  백엔드는 회원 응답에서 운영자 전용 출처(수집 글·거장 견해·속보)의 줄을 한 번 더 지웁니다. 화면은 2년 묶음을 한 번 받아 기간 단추로 자릅니다([계약](specs/2026-11-14-info-search-contract.md)).
  개편 전 이 화면만 늘 어둡게 그리던 범위 토큰(`[data-scope="search"]`)은 앱 전체가 같은 어두운 토큰이 된 뒤 작업대 P7(2026-11-19)에 걷어 냈습니다(겉모습 변화 0 — [ADR 0042](adr/0042-workbench-ui.md)). 단계 3부터 관심 대상(`/api/search/watch` — 등록·새 글 수,
  백엔드 표 `search_watches`)을 등록하면 운영 서버의 수집기 polite 태스크 `search_watch`가 대상마다 3~8시간에 한 번 새 글을 모아 `search_watch_items`에 넣고,
  flex 태스크 `search_feeds`가 보도자료·경제지 RSS 12개를 `search_feed_headline`에 받습니다(정보 검색의 저장본 출처·첫 화면 최근 글 — 모의 매매 입력 아님).
  본문 보기([ADR 0043](adr/0043-search-article-body.md) — 운영자): 결과 줄의 꼬리표(`bodyRef`)로 `POST /api/search/article`을 부르면 수집기가 자기 결과의 주소만
  골라(기억표) 운영 서버에서 그 글 한 건을 받습니다 — 정책 표 밖의 유일한 길(`fetch/article.py` — 홉마다 주소 검사·고정 주소, `fetch/addresses.py`)과 구글 경유
  풀기(`services/search_relay.py`), trafilatura 추출(`services/search_article.py`). 본문은 수집기 메모리(24시간)에만, 번역은 백엔드 메모리에만 둡니다.
- **실시간 시세(SSE, [ADR 0024](adr/0024-live-prices-sse.md))**: 모의 매매 장중 카드·보유 표·종목 상세의 종목 가격은 화면이 `GET /api/live/prices/stream`
  (EventSource)에 붙어 있으면 백엔드 `feature.live`가 고른 주기(5초~3시간, 기본 10초 — 2026-11-12, 그 전 1시간)마다 수집기 `/live/prices`(Yahoo·네이버·다음·토스, 3초 캐시)를 불러
  밀어 줍니다. 저장하지 않고 장부·계좌 숫자는 기존 저장본을 그대로 씁니다. 탭을 숨기면 연결을 닫습니다.
- **모의매매의 시장 인자**: 화면은 시장(`US`·`KR`) 하나를 받아 통화·주당 가격 자릿수·거래일 이름은 `lib/paperMarket.ts`, API 경로는
  `endpoints.paper.market(m)`(한국은 `?market=KR`)에서 고릅니다. 한국에만 있는 칸(잠정·확정과 확정 조정, 묶인 평가의 출처, 수집 상태, 노출 맞춘
  참고선)은 `lib/paperKr.ts`가 화면 모델로 바꿉니다. 미국 응답은 글자 그대로(고정본 `paper-overview-us.json`·`paper-status-us.json` — 장부 응답이고, 개요 경로가 덧붙이는 지금 값
  칸은 `PaperOverviewServiceTest`가 장부 부분 불변과 함께 지킴, [명세 2026-10-31](specs/2026-10-31-paper-live-overview.md))라 미국 화면은
  기본값(US)으로 예전과 같고, 프레임·설정은 두 시장이 한 판·한 행을 함께 쓰는 공용 화면입니다. 미국 Claude 계좌2(ADR 0022)는 kind가 계좌1과 같은
  `CLAUDE`라 화면은 kind가 아니라 계좌 소개(`ACCOUNT_PROFILES`의 `timed`·시작 전·결정 안내)로 가르고, Claude 계좌를 하나로 읽는 곳(시작 카드·
  사용량)은 기본 Claude 계좌(`primaryClaudeBook` — 계좌1)를 고릅니다(홈 계좌 손익 표는 계좌를 모두 적음 — 작업대 P4). 홈 계좌 표 아래 출발 줄은 계좌2가 다른 날(앞으로 체결로 늦게) 출발했으면
  그 출발을 덧붙입니다(계좌2 행의 수익률은 계좌2 자기 출발 대비). 상태 응답의 계좌2 묶음은 시작 전에는 출발 카드, 출발 뒤에는 개요 '장부 관측치'의
  1분봉 한 줄과 결정 로그(계좌2를 고름)의 결정 창 세 줄이 씁니다. 'S = 100 같은 구간'은 개요 순자산 곡선 값을 계좌2 출발일 값으로 나눈 서술용 보기입니다.
  화면 머리(2026-11-18 작업대 P6 — `PaperHeader`)의 계좌 고르기·동작은 탭 섹션이 머리 칸 계약(`components/screens/paper/PaperTabHeader.tsx` — 포털)으로 보내므로, 고르기·동작의
  상태와 확인 창·결과 알림은 그 탭 섹션에 그대로 있고 탭마다 동작 목록이 다릅니다(실제 계좌·ISA 탭은 빈 목록 — 실제 계좌 모듈은 머리 칸을 모름).
- **읽기는 브라우저에서**(`useApi`): 설계서의 "라우트는 서버 컴포넌트에서 fetch"는 하지 않았습니다. 세션이 브라우저 쿠키라 서버에서
  읽으려면 쿠키를 백엔드로 다시 넘겨야 하고, API 주소는 빌드가 아니라 실행 때 정하며([ADR 0006](adr/0006-frontend-api-base-at-runtime.md)),
  `useApi`가 테스트로 고정한 동작(같은 요청 묶기·자동 갱신·늦은 응답 무시·실패해도 앞 값 유지)을 서버 쪽에 다시 만들어야 하기 때문입니다.
- **테마**: 색은 `globals.css` `:root`의 CSS 변수 토큰 어두운 한 벌 하나이고(`color-scheme: dark`, 2026-11-15 [ADR 0042](adr/0042-workbench-ui.md) 결정 2),
  테마 전환은 없습니다. 루트 레이아웃의 인라인 스크립트는 없앤 전환이 남긴 `localStorage`의 `theme` 값을 읽지 않고 지우기만 합니다(`lib/legacyTheme.ts`).
  색은 토큰으로만 쓰고 `dark:` 변형·원색 클래스를 쓰지 않으므로, 밝은 한 벌은 토큰 블록 하나와 대비 시험(`lib/__tests__/themeTokens.test.ts`의 블록 목록)으로
  다시 더할 수 있습니다. 토큰 값과 대비 기록은 [작업대 실행 명세 §3-2](specs/2026-11-15-v2-workbench-ui.md)(밝은 값 후보는 §3-2-2).

## 5. 응답 캐시 (측정 기반)

처음에는 응답 캐시를 두지 않았습니다. 2026-09 로컬 측정(두 번째 호출 기준)에서 화면 API가 5~126ms였고,
지연의 대부분이 계산이 아니라 **전송량**이어서 응답 압축(`server.compression`, 2KB 이상 JSON)만 켰습니다.
그때 정한 재검토 조건이 "화면 API p95 300ms 초과"였습니다.

2026-10-03 동시 50명 부하 시험(k6, 16경로)에서 p95가 528ms, 전체 요약 텍스트는 992ms로 그 조건을 넘었습니다.
저장본은 수집 주기(5분~하루)로만 바뀌는데 요청마다 수 MB 저장본을 다시 훑어 계산하고 있었습니다. 그래서 두 가지를 넣었습니다.

- **계산 결과 캐시 `read.ComputedCache`** — 같은 저장본이면 다시 계산하지 않습니다. Redis 같은 별도 계층이 아니라 백엔드
  메모리 안에 둡니다(기동 의존성·열린 포트를 늘리지 않음).
  - 버릴 때: 저장본 전체의 최신 수집 시각(`StoreRepository.latestCollectedAt()`)이 바뀌면 모든 항목을 버립니다.
    어느 계산이 어느 저장본에 의존하는지 적지 않아도 "새 데이터를 옛 계산으로" 보여 주지 않습니다. 시간 기반 TTL만
    쓰면 수집 직후에도 지난 값을 보여 줄 수 있어 버전을 키로 씁니다.
  - 그래도 60초가 지나면 다시 계산합니다. 응답에 `ageSeconds`·`stale` 같은 '지금 기준' 값이 들어 있기 때문입니다.
  - 항목은 256개까지(가장 오래 안 쓴 것부터 버림), 계산이 예외를 던지면 저장하지 않습니다.
    Δ초마다 읽히는 항목이 밀려나려면 그 Δ초 안에 다른 키 256개가 새로 들어와야 합니다(Δ≤60이면 초당 4.3개 이상).
    서로 다른 키가 몰릴 때 자주 쓰는 항목이 밀려나는지는 QA 스택에서 `scripts/qa/k6/cache-churn.js`로 잽니다(절차는 파일 머리말).
  - 쓰는 곳은 컨트롤러뿐입니다(ADR 0001 예외). 서비스는 캐시를 모른 채 계산만 합니다. 대상은 무거운 계산 경로
    (전체 요약 텍스트, 기관 프로필·유사도·위험, 보유 기관 검색의 보유 목록, 13F 포트폴리오·교집합·신규 편입, 국면·판정 성과,
    스코어카드)입니다. 캐시 밖 경로(상관 분석, 수급 이력, AI 리포트)는 요청 하나의 크기를 파라미터 상한으로 묶습니다(QA-133).
  - **동시 실행 상한**(QA-131): 캐시를 놓쳐 다시 계산하는 요청은 동시에 N개까지만 돕니다(`.env`의
    `COMPUTE_MAX_CONCURRENT`, 비우거나 0이면 자동 = 코어 수의 절반·최소 1, 서버(Vultr) 2 vCPU면 1). 상한이 없을 때 QA 스택에서
    캐시에 없는 서로 다른 조합을 초당 50건 부르자 `/api/health`까지 20초 안에 답하지 못했습니다.
    - 자리가 없으면 먼저 온 순서로 2초 기다리고, 그래도 없거나 이미 32건이 기다리고 있으면 429 + `Retry-After: 2`로
      거절합니다(아무것도 저장하지 않음). 그래서 자리를 기다리거나 계산하는 요청 스레드는 N+32개 안팎으로 묶입니다.
    - **같은 키는 한 번만 계산**합니다. 같은 키·같은 저장본 버전을 놓친 요청이 겹치면 먼저 온 하나만 자리를 잡아
      계산하고, 나머지는 자리도 대기열 자리도 잡지 않고 그 계산을 최대 30초 기다려 같은 결과를 받습니다. 그 계산이 던진
      예외도 같이 받고, 아무것도 저장하지 않았으니 다음 요청은 다시 계산합니다. 30초 안에 끝나지 않으면 429입니다.
      이것이 없을 때 QA 스택에서 재기동 직후 5명이 무거운 화면을 한꺼번에 열자(요청 45건, 키 9개) 같은 키 요청이 각자
      대기열에 서서 14–37건이 429였고, 캐시에 없는 서로 다른 키를 초당 50건 섞어 보내는 동안 자주 읽는 키 5개를 읽는
      요청도 항목이 60초로 만료될 때마다 각자 줄을 서 3–6%(상한 1개면 12%)가 429였습니다. 버전이 다르면 따로
      계산합니다 — 새 저장본을 본 요청이 옛 버전 계산의 결과를 받지 않습니다.
    - 그 계산이 자리를 얻지 못해 429가 되면, 자기 자리 대기 한도(도착 뒤 2초)가 남은 따르는 요청은 그 429를 받지 않고
      다시 시도합니다 — 계산을 새로 맡아 남은 시간만 자리를 기다리거나(대기열 끝에 서므로 도착 순서보다 뒤로 밀림)
      그사이 다른 요청이 맡은 계산을 따릅니다. 한도가 끝났으면 같은 429입니다. 그래서 앞선 계산에 남은 대기 시간 때문에
      자기 한도보다 먼저 거절되지는 않지만, 한도는 요청마다 2초 그대로라 재기동 직후처럼 키가 그 안에 끝낼 수 있는 계산
      수(N × 2초 ÷ 계산 시간)보다 많으면 남는 키의 요청은 여전히 429입니다.
    - 같은 키 묶기를 넣고 다시 잰 결과: 재기동 직후 묶음의 429는 9회 중 1회 5건(상한 1개)으로 줄었지만, 초당 50건 공격
      중 자주 읽는 키의 429는 4–8%(상한 1개 6%, 2개 3%) 그대로입니다 — 만료된 항목의 다시 계산이 공격 요청 뒤에 줄을
      서기 때문입니다. 화면은 이전 값을 두고 '새로 읽지 못함'만 보입니다. 바쁠 때 만료된 직전 값을 돌려주는 방법은 보류했습니다
      ([decisions.md](decisions.md) 2026-10-19, [측정](qa/evidence/2026-10-18/compute-limit.md)).
    - 그 계산을 따르며 기다리는 요청은 N+32에 들지 않는 대신 모든 키를 합쳐 64건까지만 기다리고, 넘으면 바로 429입니다.
      그래서 계산 경로가 쥐는 요청 스레드는 N+32+64개 안팎이고, Tomcat 기본 200개의 절반가량이 캐시 적중·health·로그인
      몫으로 남습니다. 이 상한이 없을 때는 캐시에 없는 키마다 같은 요청을 몇 건씩 겹쳐 보내 요청 스레드를 모두 묶을 수
      있었습니다(자리 1·대기열 32에서 키 33개×6건을 보내자 198개가 멈추고 429는 0건). 재기동 직후 묶음(따르는 요청 36건)과
      항목이 만료되는 순간의 자주 읽는 키는 64건 안에 듭니다.
    - 캐시 적중은 자리를 잡지 않고 진행 중인 계산도 기다리지 않습니다. 버전이 없는 경로(DB 장애·저장본 0개)도 상한
      밖입니다 — DB 장애 때 계산이 자리를 쥔 채 연결을 기다리면, 다른 요청이 503 'DB 연결 불가' 대신 429 '몰려 있음'을
      받아 원인을 잘못 알게 됩니다.
    - 놓친 뒤 앞선 계산이 막 끝나 같은 키·같은 버전이 채워졌으면 자리를 잡지 않고 그 값을 씁니다. 저장 시각은 자리를
      얻은 때입니다.
    - 한계(고치지 않음): auto·live_only 모드에서 저장본이 일부만 있으면(버전은 있으므로 상한 안), 계산이 읽는 데이터셋 중
      저장본이 아예 없는 것은 계산 안에서 수집을 기다립니다(수집기 대기 한도, 기본 90초). 그동안 자리를 쥐어, 상한이
      1개면 그사이 다른 새 계산은 2초 뒤 429입니다. 그 계산을 기다리는 같은 키 요청은 상한과 상관없이 30초 뒤 429입니다
      — 같은 키를 한 번만 계산하기 전에는 상한이 2개 이상이면 각자 자리에서 같은 수집에 합류해 값을 받았으므로, 이
      경우는 그때보다 나빠졌습니다. 첫 기동처럼 저장본이 일부만 있을 때만 겪고(같은 태스크는 10분 동안 다시 기다리지
      않음). v3의 AWS 데모(`store_only`)는 수집을 기다리지 않아 해당 없었고, 이 저장소의 서버(Vultr)는 로컬과 같은 `auto`입니다.
    - 503이 아니라 429인 이유는 [결정 기록](decisions.md)에 있습니다. 거절은 60초에 한 번 WARN 로그로 묶어 남깁니다.
- **차트 구간 솎기 `SeriesMath.thinOlderThan`** — 1년보다 오래된 구간은 주 단위(그 주의 마지막 행)로 줄입니다
  (매크로 개요·유동성·환율). 최신값과 4주·12주 변화는 솎기 전 자료로 계산합니다.

| 측정(같은 맥·같은 저장본, 캐시를 데운 뒤) | 전 | 후 |
|---|---|---|
| 동시 50명 p95 · 처리량 | 528ms · 197.7건/초 | 38ms · 432.2건/초 |
| 동시 10명 p95 · 처리량 | 51ms · 81.5건/초 | 19ms · 92.8건/초 |
| `/api/macro/overview` 원본 크기 | 242KB | 76KB |

자세한 조건과 경로별 값은 [2026-10-03 업그레이드 결과](reviews/2026-10-03-upgrade-results.md)에 있습니다.
k6가 고정된 주소를 반복하므로 "후" 값은 대부분 캐시 적중입니다. 캐시가 빈 첫 요청은 따로 재지 않았습니다.

**다시 볼 조건** — 백엔드를 두 대 이상 띄우면 인스턴스마다 캐시가 따로 생깁니다. 그때는 공유 캐시를 검토하되,
키는 지금처럼 저장본의 수집 시각을 버전으로 써야 합니다.

## 6. 인증·보안

계정(이메일 + Argon2id 비밀번호 해시)과 **DB 세션**을 씁니다([ADR 0010](adr/0010-accounts-and-db-sessions.md)).
쿠키에는 무작위 토큰, DB에는 그 SHA-256만 둡니다. 경로마다 누가 부를 수 있는지는 표 하나(`AccessPolicy`)가
정하고, 컨트롤러가 여는 모든 경로가 그 표에 있어야 빌드가 통과합니다. 처음 기동할 때 계정이 없으면
`OWNER_EMAIL`·`APP_PASSWORD`로 운영자 계정을 만듭니다.

| 위협 | 대응 | 위치 |
|---|---|---|
| XSS로 토큰 탈취 | 쿠키 `HttpOnly` (스크립트가 읽지 못함) | `AuthController` |
| CSRF | 쿠키 `SameSite=Strict`. 화면(:3000)과 API(:8080)는 포트만 달라 같은 사이트. 쿠키가 없는 로컬 무로그인은 아래 'Origin·Sec-Fetch-Site' 검사(ADR 0016) | `AuthController`, `SessionFilter` |
| 비밀번호 대입 | (접속 주소, 이메일)마다 연속 5회 실패 뒤에는 시도를 **느리게**(전역 1초에 1건, 겹치면 즉시 429) 처리. 잠금이 아니라 지연이라 맞는 비밀번호가 **잠기지는 않지만**, 공격자가 느린 차선을 계속 차지하는 순간에는 주인도 429를 받을 수 있고 1초 뒤 다시 시도하면 통과(Docker에서는 모든 접속이 같은 주소라 잠금은 주인까지 영구히 막았음). 429 + `Retry-After`는 안내. 15분 조용하면 기록 삭제. 기억하는 기록은 1만 건까지(꽉 찬 동안 처음 보는 키는 기록하지 않고 바로 느린 차선 — 맵을 채워 지연을 끄지 못하게). 비밀번호 변경·탈퇴의 '지금 비밀번호' 재확인도 사용자마다 같은 지연(느린 차선은 로그인과 따로) | `LoginThrottle`, `AuthController` |
| 인증 없이 감사 기록 채우기 | 로그인 실패는 표본만 남김(QA-125). 메일 인증을 마친 계정은 사용자 번호마다(주소를 바꿔도 한 묶음, 하루 조용해야 끝 — 15분씩 끊어 시도해도 이어짐) 연속 실패의 1·5·2^k번째와 한 시간에 한 번을 누적 실패 수와 함께, 성공 기록에 직전 실패 수. 없는 계정과 메일 인증 전 계정(가입으로 누구나 만듦)은 합쳐 한 시간에 30건 + 넘친 개수 요약 한 줄(종료 때는 웹 서버가 멈춘 뒤 씀) — 쓰레기 요청이 인증을 마친 계정의 몫을 쓰지 못하고, 만든 계정 수만큼 행이 늘지 않음 | `LoginFailureAudit`, `AuthService.recordFailure` |
| 컨테이너 안 코드가 뚫림 | 앱 컨테이너 셋(수집기·백엔드·화면)과 운영 서버의 브라우저 컨테이너(ADR 0026 — 수집기와만 통하는 망, 포트 없음)는 root가 아닌 사용자로 돌고, 커널 권한을 모두 버리며(`cap_drop: ALL`) 권한 상승을 막음(`no-new-privileges`). postgres는 기동 때 사용자 전환이 필요해 제외 | `docker-compose.yml`의 `x-hardening` |
| 해시로 메모리 고갈 | Argon2 해시(한 번 16MB)는 동시에 코어 수(최소 2)까지만. 3초 안에 자리가 나지 않으면 429 — 이메일을 바꿔 가며 보내는 인증 없는 로그인도 막힘 | `PasswordHasher` |
| 서로 다른 조합으로 비싼 계산 폭주 | 캐시에 없는 계산은 동시에 코어 수의 절반(최소 1, 설정으로 조정)까지만. 2초 안에 자리가 나지 않거나 이미 32건이 기다리고 있으면 429 + `Retry-After`. 같은 키·같은 버전은 한 번만 계산하고 나머지는 자리 없이 그 결과를 기다림(최대 30초. 그 계산이 자리를 얻지 못하면 자기 2초 한도 안에서 다시 시도). 그렇게 기다리는 요청도 모든 키를 합쳐 64건까지(넘으면 바로 429) — 같은 키를 겹쳐 보내도 계산 경로가 쥐는 요청 스레드는 상한+32+64개 안팎이라, 요청 스레드(Tomcat 기본 200개)가 계산에 묶여 캐시 적중·health·로그인까지 답하지 못하는 일을 막음(QA-131). 캐시 적중과 DB 장애 경로는 상한 밖. 사용자·주소별 공정성은 다루지 않음(한 사람이 자리를 다 쓰는 동안 다른 사람의 새 계산도 429). 캐시 밖 경로는 요청 하나의 크기를 묶음 — 상관 창 250·10년, 수급 이력 전 기간 최신 5,000행, 보유 검색 200행(보유 목록은 캐시 안), AI 리포트는 못 쓰는 엔진이면 한도·원본 텍스트 전에 끝(QA-133, [측정](qa/evidence/2026-10-19/uncached-load.md)) | `ComputedCache`, `ApiExceptionHandler`, `AnalyticsService`, `RadarService`, `GuruService`, `AiReportService` |
| 큰 본문으로 메모리 고갈 | 로그인 없이 받는 POST는 4KB, 로그인한(데모 포함) 쓰기 요청은 4MB(2026-11-04까지 64KB — 프레임 v8 본문 67KB·INSIGHT 메모 50만 자를 받으려고 올림)에서 파싱 전에 413. 인증보다 먼저 모든 경로(`/api` 밖 포함)에서 PUT·PATCH·DELETE의 form 본문을 상한 없이 읽던 Spring 기본 필터(`FormContentFilter`)는 끔(QA-069) | `SessionFilter.capBody`, `application.yml`(`spring.mvc.formcontent.filter.enabled`) |
| 비밀번호 유출 | Argon2id 해시만 저장. 세션 토큰은 SHA-256만 저장(DB가 새어도 쿠키를 만들 수 없음) | `PasswordHasher`, `SessionStore` |
| 계정 존재 여부 탐색 | 없는 이메일도 가짜 해시와 비교해 같은 시간·같은 401. 다만 실패를 감사 표본으로 쓰는지(DB INSERT 한 번, ms 안팎으로 추정·측정 안 함)는 요청마다 달라(없는 계정 한 시간 몫이 찼는지, 계정 묶음의 표본 차례인지) Argon2 시간 옆에 그만큼의 차이는 남음 | `AuthService.verify`, `AuthService.recordFailure` |
| 타이밍 공격 | 수집기 토큰 `hmac.compare_digest` | `collector/app/main.py` |
| 로그아웃·비밀번호 변경 뒤 토큰 재사용 | DB 세션이라 다음 요청부터 거부, 재시작 후에도 유지(예전 JWT는 메모리 차단 목록이라 재시작 때 사라짐). 비밀번호 변경·재설정은 저장·다른 세션 해지·감사 기록이 한 트랜잭션이라, 중간에 실패해도 '바뀐 비밀번호 + 살아 있는 옛 세션'이 남지 않음(QA-128) | `SessionStore`, `UserStore.atomically` |
| 권한 밖 기능 호출 | 경로별 접근 정책(공개·회원·유료·운영자). 미분류 경로는 빌드 실패 | `AccessPolicy`, `AccessPolicyTest` |
| 다른 출처의 상태 변경 요청 | POST·PUT·DELETE의 `Origin`이 CORS 허용 목록에 없으면 403 | `SessionFilter.foreignOrigin` |
| 인증 우회 경로 | 공개 경로는 정규화된 경로와 **정확히 일치**할 때만 (`/api/healthx`, `/api/health/../x` 차단). 정규화가 필요한 경로(`.`·`..` 조각, 인코딩된 점·슬래시, `//`, `;`)는 정책 검사 전에 400 — 정책(정규화 경로)과 처리기 매칭(날것 경로)이 다른 경로를 보지 않게 | `WebConfig.SessionFilter` |
| 로그인 없는 로컬(ADR 0016) | 백엔드 기본 꺼짐, 로컬 compose만 켬(Vultr·QA 덧붙임은 `"false"` 고정 + CI 확인). 화면·API는 127.0.0.1에만. 켜졌는데 데모 토큰·`COOKIE_SECURE`·앞단 헤더 신뢰(클라우드 자동 포함)·외부 `FRONTEND_ORIGIN`이 있으면 기동 실패. 쿠키 없는 요청은 Host가 localhost·127.0.0.1·[::1]이고 프록시·데모 헤더가 없을 때만 첫 운영자(DNS 리바인딩·앞단 차단). SameSite가 없는 대신 허용 출처를 이 맥 화면으로 좁히고(와일드카드 제거), 목록 밖 Origin·Origin 없는 쓰기·다른 사이트 요청은 운영자 조회 전에 403. 이 맥의 다른 프로세스는 막지 못함(ADR 0016 남은 위험) | `LocalNoLogin`, `AuthService.resolve`, `SessionFilter`, `WebConfig.allowedOriginPatterns` |
| 헤더로 로그인 건너뛰기(데모 열람, v3 AWS 데모만 — 이 저장소의 어느 배포도 켜지 않음) | 기본 꺼짐. 켜려면 32자 이상 토큰(짧으면 기동 실패), 해시를 상수 시간 비교, 세션이 먼저, GET만(쓰기·HEAD 403 — AI 리포트 생성 POST 하나만 예외, ADR 0014), 운영 경로 403. 백엔드는 루프백에만 열고 앞단이 헤더를 붙이거나 지움(ADR 0013) | `DemoViewer`, `SessionFilter.demoForbidden` |
| 응답 가로채기·끼워 넣기 | `nosniff`, `no-store`, `X-Frame-Options: DENY`, `frame-ancestors 'none'` | `SessionFilter`, `next.config.mjs` |
| 유료 AI API 비용 폭주 | 사용자 입력 2,000자 상한(400). 하루 한도(유료 회원은 사용자별 DB, 데모 방문자는 공용 메모리). 배포별 엔진 허용 목록(v3 AWS 데모는 Haiku 하나, ADR 0014 — 이 저장소의 Vultr 서버는 `.env`대로). 못 쓰는 엔진(AI 꺼짐·모르는 ID·허용 목록 밖·키 없음)은 한도를 쓰기 전·원본 텍스트를 만들기 전에 끝(QA-133). 그 밖의 실패는 모델에 닿지 않았을 때만 한도를 되돌림(거절·빈 응답·대기 시간 초과는 과금됐을 수 있어 그대로) | `AiController`, `UsageService`, `AiService`, `AiReportService` |
| 로그로 API 키 유출 | 로깅 계층에서 키 파라미터 가림(`serviceKey`·`crtfc_key`·`key` 등 포함) | `collector/app/logredact.py` |
| 실제 계좌 자료 노출·실주문([ADR 0025](adr/0025-toss-real-account-readonly.md)) | 운영자 전용 GET 하나(`/api/brokerage/account`), 수집기 `/toss/account`는 서비스 토큰이 있고 `TOSS_ACCOUNT_ENABLED`가 `true`일 때만 — 로컬·QA compose는 `"false"` 고정, 운영 서버 덧붙임만 서버 `.env` 값(CI 'compose 해석'이 확인). 저장하지 않음(수집기 메모리 10초([ADR 0030](adr/0030-us-trading-costs-backfill.md) — 그 전 60초)·실패 때 직전 값을 다음 성공까지(2026-11-08 — 그 전 30분), DB·스냅숏·백업에 없음). 계좌번호·계좌 식별 키·주문 번호·모르는 필드는 수집기에서 버리고 백엔드도 칸마다 옮김, 토스 오류 문구·본문은 싣지 않음. 토스 키는 scope가 비어 주문도 낼 수 있어, 공유 `toss` 세션이 GET과 토큰 발급 POST·토스 호스트만 보내고 나머지는 네트워크 전에 막음. 모의 장부·Claude 패킷·복기·알림·AI 리포트와는 패키지 의존으로 분리(다른 패키지는 `feature.brokerage`를 모르고, brokerage는 `store`를 쓰지 않음) | `collector/app/services/toss_account.py`·`toss.py`, `BrokerageService`, `AccessPolicy`, `ArchitectureRulesTest.brokerageIsIsolated`, `BrokerageIsolationTest`, `collector/tests/test_toss_account.py` |
| 문답을 거쳐 실제 계좌·ISA 자료가 모델·텔레그램으로 감([ADR 0060](adr/0060-ask-account-cards.md)) | 자료가 지나가는 길을 파일 넷(`AccountAnswerSource`·`RealAccountAnswers`·`AskAccountCards`·`AskAccountController`)으로 묶고 모델을 부르는 파일은 이 이름을 모름. 카드는 허용 칸만 옮기고 저장·캐시·로그에 값이 없음. 계좌를 묻는 질문은 모델을 부르기 전에 멈춤(낱말 검사라 사용자가 직접 적은 금액은 가려내지 못함). 스위치 기본 꺼짐, 로컬·QA compose는 `"false"` 고정 | `ArchitectureRulesTest`, `RealAccountAnswersTest`, `AskQuestionGuardTest` |
| 자동 실주문이 잘못 나감([ADR 0028](adr/0028-real-trade-mirror.md) — 위 0025 관문을 이 기능에 한해 바꿈) | **세 스위치**: 수집기 `TOSS_TRADING_ENABLED`(+ 한도 네 값이 모두 맞고 `TOSS_ACCOUNT_ENABLED`·서비스 토큰이 있을 때만)·백엔드 `REAL_TRADE_ENABLED` — 둘 다 로컬·QA compose는 보간 없는 `"false"`, 운영 서버 덧붙임만 서버 `.env` 값(CI 'compose 해석'이 확인, 백엔드에 `TOSS_*`·수집기에 `REAL_TRADE_ENABLED` 없음) — 와 화면 스위치(`real_trade_config.state = LIVE`). 켜기·방식 바꾸기·멈춤 해제는 확인 글자 + 운영자 비밀번호(로그인 없는 모드·Tailscale 신원으로는 사람임을 증명하지 못함, 연속 5회 틀리면 30분 잠금), 끄기는 언제나 즉시. 쓰기는 수집기의 전용 세션 하나(주문·취소 두 경로만, 그 밖은 네트워크 전에 막힘 — 공유 `toss` 세션은 읽기 전용 그대로), 수집기가 창·1건 금액·오늘 건수·오늘 매수 금액을 토스에서 직접 센 값으로 다시 확인(조회 실패면 안 보냄). 행을 먼저 쓰고 보내는 멱등 키, 상태를 `SELECT … FOR UPDATE`로 잡고 SENDING을 쓰는 한 트랜잭션(끈 뒤 새 주문 없음), 모르면 멈춤(이상 멈춤은 매도도 멈추고 미체결 취소). 텔레그램·로그에 종목·수량·금액·계좌 식별자·토스 오류 문구 없음. 복원 직후 이상 멈춤, 거래 창(정규장 전체 — ADR 0033) 안 배포는 `deploy.sh`가 멈춤. 개장 10분 뒤 시각 맞추기·장중 스탑 매도([ADR 0033](adr/0033-real-isa-open-offset-and-stops.md))도 같은 길·같은 한도이고, 스탑은 묶음에 흡수하지 않으며 매수 직전 따라 하는 책의 대기 STOP 종목을 다시 읽어 뺌 | `collector/app/services/toss_trade.py`, `RealTradeService`·`RealTradeJob`·`RealTradeExecutor`, `AccessPolicy`, `ArchitectureRulesTest.realtradeIsIsolated`, `AccessPolicyTest.realtradeRoutesAreOwnerOnly`, `collector/tests/test_toss_trade.py`, CI `images` 잡, `scripts/db-restore.sh`, `scripts/vultr/deploy.sh` |

**주의** — 실패 횟수는 (접속 주소, 이메일) 기준입니다. X-Forwarded-For는 위조할 수
있어 믿지 않습니다(서버만 앞단 caddy가 덮어쓴 값을 믿음 — 9절). 도커 포트 포워딩·tailscale serve에서는 모든 접속이 같은 주소로 보여
사실상 이메일별 지연이 됩니다. 공격이 계속되는 동안 그 계정 주인이 429를 받을 수 있는 것은
남은 위험이며, 재시도로 풀립니다.

## 7. 장애 시 동작

| 장애 | 결과 |
|---|---|
| 수집기 다운 | 화면은 저장본으로 동작. 상태 화면에 "수집기에 연결하지 못했습니다". 연결만 받고 응답을 못 해도 제어용 호출(상태·백그라운드 실행 요청)은 3초 안에 포기하고, 저장본이 있는 화면은 수집기를 기다리지 않습니다 |
| PostgreSQL 다운 | API가 503과 안내 글로 답하고(로그인한 요청은 세션 필터가 — QA-1117) `/api/health`도 503 → 컨테이너가 unhealthy. 이 계층만 가용성이 필수입니다. 저장본 읽기 실패를 "저장본 없음"으로 바꿔 말하지 않습니다(그러면 수집기를 기다리고 틀린 안내가 나감) |
| 외부 소스 다운 | 수집 태스크가 `empty`/`error`로 기록되고 **기존 저장본은 유지** |
| 모든 수급 소스 다운 | 누적 이력으로 대체 + 화면에 날짜와 경고 표시 |
| 인터넷 전체 차단 | 화면·시계·거래소 개장 판정까지 정상 동작. 브라우저는 우리 백엔드 외에 아무 데도 호출하지 않습니다 |

## 8. 시간대

서버가 어느 시간대에서 돌든 **날짜 기준은 한국(KST)** 입니다. 컨테이너 기본은
UTC라서 `LocalDate.now()`를 그대로 쓰면 한국 시각 00:00~09:00 사이에 날짜가 하루
어긋납니다(실제로 연초 대비 수익률이 1월 1일 오전에 전년도 기준으로 계산됐습니다).

- 백엔드: `com.macrodash.Kst.today()` / `Kst.ZONE`
- 수집기: `ZoneInfo("Asia/Seoul")`
- 화면: 표시 시각은 백엔드가 KST 문자열로 내려보낸 것을 그대로 씁니다

거래소 개장 여부는 화면이 계산합니다(`lib/marketCalendar.ts`). 모의 매매 장부가 세는 미국 거래일만 백엔드
`analytics.UsMarketCalendar`가 같은 휴장일 규칙으로 셉니다. 공휴일 API를 쓰지
않는 이유는 [PRINCIPLES.md](PRINCIPLES.md)를 보세요 — **공휴일과 거래소 휴장일은
다릅니다.**

## 9. 배포 (Vultr 서버)

> 2026-11-03 02:30 KST에 AWS EC2([ADR 0019](adr/0019-aws-personal-deployment.md) — 밤·낮 가동 창, SSM 터널, CloudFront + 잠금화면)에서 옮겼고,
> AWS 자원은 같은 날 지웠습니다(단계 D — 백업 버킷만 남김). 그 구성은 ADR 0019에 기록으로 남습니다.


운영 서버는 Vultr 서울의 한 대(24시간)입니다([ADR 0023](adr/0023-vultr-deployment.md)). 모의 매매 정기 작업은 여기서만 돕니다(2026-11-03 02:30 KST 컷오버). 같은 compose 스택에 덧붙임 `compose.vultr.yml`(앞단 caddy, 로그인·쿠키·출처 고정 — gate·공개 리스너 없음)을 얹습니다.

```
[PC · 휴대폰 — 같은 tailnet]                      [PC — 비상용]
 브라우저 https://my-macro-app.<tailnet>.ts.net      ssh -i …vultr -L 8201:127.0.0.1:8201 (방화벽 22는 PC 공인 IP/32만)
    ║ WireGuard(Tailscale) — 직접 연결 41641/udp       ║ SSH
    ▼                                                  ▼
[Vultr my-macro-app · vhf-2c-4gb · 공개 TCP 포트 0 · 앱 포트는 모두 127.0.0.1]
 tailscaled(serve https:443, 인증서는 Tailscale) ──► 127.0.0.1:8201 caddy ─┬─ /api/* ──► backend:8080 ──JDBC──► postgres:5432 ◄──적재── collector:8000
                                                                           └─ 나머지 ──► frontend:3000
 나가는 통신: collector ──► 외부 시장 데이터·토스(실제 매매를 켰을 때만 주문 — ADR 0028) · backend ──► Anthropic API · git ──► GitHub(읽기 전용 배포 키)
 cron 08:00 KST(·일 23:00): make backup ──► S3 백업 버킷/db/vultr/ (db/ 60일 만료, IAM 사용자 키 — db/vultr/에만 쓰기)
```

- **들어오는 길은 Tailscale 하나**(비상용 SSH 22 제외). `tailscale serve`는 tailnet 안에서만 듣고(`funnel` 안 씀) HTTPS를 끝낸 뒤 루프백의 caddy로 넘깁니다.
  평문은 서버의 루프백·도커 네트워크에만 있습니다. 허용 출처는 Tailscale 주소(`PUBLIC_ORIGIN`)와 비상용 `http://localhost:8201`입니다.
- **접속 주소**: caddy가 `X-Forwarded-For`를 접속 주소로 채우고(들어온 값은 믿지 않음) Tomcat이 내부 대역에서 온 그 헤더만 믿습니다 — tailscale serve가 넘긴 요청은 모두 같은 주소로 보여 로그인 지연은 사실상 이메일별입니다.

---

## 10. 기술 스택과 고른 이유

2026-12-16에 README에서 옮긴 표입니다(README에는 줄인 표만 둡니다).

| 영역 | 채택 | 왜 |
|---|---|---|
| Frontend | TypeScript · React 19 · Next.js 16 · Tailwind · Recharts · Radix UI(dialog·toast·visually-hidden·dropdown-menu·tooltip) | 여러 화면이 같은 패턴(자산 행·배지·표·차트)을 다시 쓰므로 공용 컴포넌트가 크게 이득. 대화상자·토스트·메뉴·툴팁의 포커스·키보드·ARIA는 Radix에 맡김. 색은 CSS 변수 토큰의 어두운 한 벌(테마 전환 없음 — ADR 0042) |
| Backend | Java 21 · Spring Boot 4.1 | 모든 계산을 한 계층에 모아 타입과 테스트로 고정 |
| AI | Claude API (Haiku 5.5, 공식 Java SDK) · NVIDIA · Cerebras · Cloudflare | 수집 원본으로 리포트 생성. 엔진이 실패하면 다음 엔진으로 자동 전환. 모의 매매 Claude 계좌는 같은 SDK의 구조화 출력으로 Sonnet 5.6(설정에서 Sonnet 5.5·Haiku 5.5) 한 모델만 부름(전환 없음) |
| Store | PostgreSQL 16 | 수집기와 API가 다른 프로세스라 파일 공유 불가. JSONB로 저장해 SQL로 질의 |
| Collector | Python 3.11 · FastAPI · pandas · yfinance · feedparser(RSS 읽기만) · curl_cffi · trafilatura(기사 HTML에서 본문만 — 정보 검색 본문 보기, 받기는 하지 않음) | 금융 데이터 수집·파싱 라이브러리 생태계 |
| DevOps | Docker Compose · GitHub Actions · Vultr(서울 vhf-2c-4gb) · Tailscale · AWS S3(백업) · Caddy | 네 프로세스를 한 명령으로, 세 언어 테스트를 매 푸시마다. 운영본은 공개 TCP 포트 없이 Tailscale로만 여는 서버 한 대, 24시간([ADR 0023](adr/0023-vultr-deployment.md)) |

**의도적으로 쓰지 않은 것** — Kafka/CDC(하루 수천 건 규모라 브로커가 처리할
트래픽이 없음), BigQuery/ClickHouse(전체 수백 MB — 2026-11 덤프 약 480MB), 네이티브 앱(같은 기능을 두 벌
유지해야 함), 쿠버네티스(1인용 로컬 대시보드). 필요해지면 붙일 수 있도록 경계는
열어 두었습니다.

---

## 11. 폴더 구조 (자세히)

2026-12-16에 README에서 옮긴 것입니다(README에는 줄인 나무만 둡니다).

```
.
├── .claude/skills/     Claude Code 프로젝트 스킬 — 배포·QA 측정·main 반영 점검표(원본은 docs/DEVELOPMENT.md를 가리킴)
├── collector/          Python · FastAPI — 외부 데이터 수집
│   ├── app/
│   │   ├── tasks/           수집 태스크(주제별 모듈)·목록(registry)·실행기(runner: 합치기·시간 상한)
│   │   ├── numbers.py       외부 응답 숫자 해석(모르는 값은 None)
│   │   ├── catalog.py       데이터셋 이름·신선도 기준 (백엔드와 공유하는 문자열)
│   │   ├── indicators.py    수집 대상 정의 (티커·FRED 시리즈·COT 자산·기관)
│   │   ├── equities.py      13F 종목명 → 티커·섹터 매핑표
│   │   ├── equities_cusip.py 13F CUSIP → 티커 매핑표 (모의 매매 트랙레코드 q30에만)
│   │   ├── store.py         PostgreSQL 적재
│   │   └── services/        소스별 수집 로직 (fred·krx·cot·sec13f·radar·…)
│   └── tests/
├── backend/            Java · Spring Boot — 계산·판정·REST API
│   └── src/main/java/com/macrodash/
│       ├── feature/         기능별 모듈 (컨트롤러 + 서비스: macro·institution·positioning·…)
│       ├── analytics/       순수 계산 (상관·국면·위험·백테스트·스코어)
│       ├── store/           저장소 접근, 데이터셋 이름, 신선도
│       └── support/         공통 도구 (JSON 읽기·파라미터·비밀값 가림)
├── frontend/           TypeScript · Next.js — 화면
│   └── src/
│       ├── app/(dashboard)/ 메뉴별 라우트(새 화면은 그리기만 — 옛 화면은 섹션 파일까지 여기, 4단계에 옮김)
│       ├── components/      shell(나무 메뉴·상단바(빵부스러기·검색·계정 메뉴)·하위 메뉴 줄·하단 탭) · screens/<탭>(홈·모의매매·검색 상세) · patterns(자산 행·배지·표·KPI 띠·속성 목록·대상 머리·칸 틀·목록-검사) · charts · ui
│       ├── hooks/           useApi · useUsdKrw · 새로고침 신호
│       └── lib/             순수 함수 — 포맷·거래소 달력·메뉴 표(nav)·검색·화면 모델·타입
├── db/migrations/      스키마
├── deploy/vultr/      Vultr 서버의 앞단 설정(Caddyfile)과 앞단 이미지(caddy.Dockerfile)
├── docs/               문서
└── scripts/            setup · update · version · doctor
    └── vultr/           Vultr 서버: bootstrap(첫 기동) · tailscale-up · deploy(배포 — realtrade-guard 가드 함수, 끝에 browser-check로 실제 Chrome 확인) · backup-s3(cron) · restore-check(cron — 주 1회 복원 확인) · reboot-check(cron — disk-check도 부름) · maintenance(cron — 주간 자동 유지보수) · remind(cron — 예약한 날의 할 일 알림, 글은 reminders/) · instance·firewall-pc-ip(PC)
```
