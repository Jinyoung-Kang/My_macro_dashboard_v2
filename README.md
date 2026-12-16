# Local Macro Dashboard

글로벌 매크로 지표 · 연준 순유동성 · 섹터 로테이션 · CFTC COT · KRX 파생 ·
SEC 13F · 국내 수급을 **한 화면에서** 보는 개인용 대시보드입니다.
운영자 전용 모의 알고리즘 매매(미국·한국)도 들어 있습니다 — 얼개는 [docs/SCREENS.md](docs/SCREENS.md).

> 이 저장소(`My_macro_dashboard_v2`)는 2026-10-26에 `My_macro_dashboard_v1`에서 전체 이력으로 갈라져 나왔습니다 — 화면 전면 개편과
> 한국 증시 모의 매매를 여기서 합니다([v2 프로그램 계획서](docs/specs/2026-10-26-v2-program-plan.md)). 운영본은 2026-10-29부터 v2(지금은 Vultr 서버)이고,
> 로컬 v2는 모의 매매 정기 작업을 끈 채(`PAPER_ENABLED=false`) 돕니다. v1은 2026-10-25에 `Local_macro_dashboard_v3`에서 갈라져 나왔습니다.
> **공개 저장소입니다**(2026-10-26 사용자 확인 — 모의 매매 프롬프트·투자 OS 원문도 공개). 비밀값은 `.env`에만 둡니다.
> 같은 맥에서 v3(3000/8080/8000/5432)·v1(3001/8081/8001/5433)과 함께 띄울 수 있게 이 저장소는 **3002/8082/8002/5434**를 씁니다(`.env`의 포트 값).

만든 사람: **강진영** · <kangjy5235@gmail.com>

```
Next.js ──REST──► Spring Boot ──JDBC──► PostgreSQL ◄──적재── Collector (Python)
 화면              계산·판정              저장본                  외부 데이터 수집
```

> **이 대시보드의 원칙 하나** — 값이 없으면 없다고 말합니다. 수집에 실패해도
> 0으로 채우거나 그럴듯한 숫자를 만들지 않습니다. 그 이유와 나머지 규칙은
> [docs/PRINCIPLES.md](docs/PRINCIPLES.md)에 있습니다.

---

## 목차

1. [5분 만에 띄우기](#1-5분-만에-띄우기)
2. [무엇을 보는 화면인가](#2-무엇을-보는-화면인가)
3. [어떻게 굴러가는가](#3-어떻게-굴러가는가)
4. [개발](#4-개발)
5. [설정 (.env)](#5-설정-env)
6. [문제가 생기면](#6-문제가-생기면)
7. [데이터 출처와 신뢰도](#7-데이터-출처와-신뢰도)
8. [더 읽을 문서](#8-더-읽을-문서)

---

## 1. 5분 만에 띄우기

**필요한 것: Docker Desktop 하나.** Java·Node·Python·PostgreSQL을 맥에 설치할
필요가 없습니다 — 전부 컨테이너 안에 있습니다.

```bash
git clone https://github.com/Jinyoung-Kang/My_macro_dashboard_v2.git \
  ~/Projects/My_macro_dashboard_v2
cd ~/Projects/My_macro_dashboard_v2

make setup     # .env 생성 + 수집기 내부 토큰·운영자 비밀번호 자동 생성
make up        # 전체 기동 (최초 빌드 5~10분)
make collect   # 첫 수집 — 이걸 해야 화면에 숫자가 찹니다

open http://localhost:3002
```

로컬 실행은 **로그인 없이 이 맥에서만** 열립니다 — 화면·API는 `127.0.0.1`에만 열리고, 이 맥의 브라우저는 운영자 계정으로
바로 들어갑니다(휴대폰 등 다른 기기에서는 열리지 않음, [ADR 0016](docs/adr/0016-local-no-login.md)). 로그인 화면은
서버([아래](#vultr-서버-운영본) — 운영자의 Tailscale 신원이면 로그인 없이 운영자)와 QA 스택에만 있습니다. 운영자 계정은 처음 기동할 때 계정이 없으면 `.env`의 `OWNER_EMAIL`과 `APP_PASSWORD`로
만듭니다. `APP_PASSWORD`가 비어 있으면 `make setup`이 무작위 값을 만들어 넣고 한 번 보여 주고, `OWNER_EMAIL`은 직접 넣어야
합니다(기본값 없음). 이 비밀번호는 로그인 모드(`LOCAL_NO_LOGIN=false`)·QA 스택·이 DB를 복원한 곳에서 씁니다.

| 주소 | 용도 |
|---|---|
| <http://localhost:3002> | 화면 |
| <http://localhost:8082/api/health> | 백엔드 상태 확인 |
| <http://localhost:8002/docs> | 수집기 API 문서 (이 맥에서만 열립니다) |

### 처음 켠 뒤 해야 할 일

`make collect`는 **5분 주기 그룹(fast)만** 받습니다. 차트가 비어 있다면 나머지를
한 번 받으세요.

```bash
make collect-all    # 전체 수집 (fast + slow + weekly, 13F 포함 — 10분 이상)
make status         # 무엇이 들어왔는지 확인
```

### 자주 쓰는 명령

```bash
make help            # 전체 명령 목록
make update && make up   # 최신 코드 받기 → 재빌드   (git pull 대신 이것을 쓰세요)
make version         # 지금 돌고 있는 코드의 브랜치·커밋
make doctor          # 데이터가 안 보일 때 — 어디가 막혔는지 한 번에 진단
make logs S=collector # 특정 서비스 로그
make test            # 세 언어 테스트 전부
make backup          # DB 백업 → backups/
make down            # 정지
```

> **왜 `git pull`이 아니라 `make update`인가** — `git pull`은 *지금 체크아웃된
> 브랜치*만 당깁니다. 새 작업이 다른 브랜치에 있으면 아무것도 받지 않고 조용히
> 끝나고, 이어서 `make up`을 해도 새 작업이 빠진 코드가 그대로 다시 뜹니다.
> "고쳤다는 기능이 화면에 없는" 상황이 여기서 나옵니다. `make update`는 다른
> 브랜치에 새 작업이 있는지까지 확인해 알려 줍니다.
>
> 지금 화면이 어느 코드인지는 **넓은 화면은 상단바 맨 오른쪽 계정 메뉴 안**, 좁은 화면은 더보기 화면(`main@1e4d3be`, 그 아래 줄은 그 커밋의
> 날짜인 '최종 수정 2026-10-20')과 `make version`에서 확인합니다.

맥을 재부팅해도 Docker Desktop이 뜨면 컨테이너가 자동 복구됩니다
(`restart: unless-stopped`).

> Docker 설치부터의 상세 절차, 포트 변경, launchd 상주, Homebrew 네이티브
> 실행은 **[docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md)** 에 있습니다.

---

## 2. 무엇을 보는 화면인가

메뉴별 화면 설명은 [docs/SCREENS.md](docs/SCREENS.md)로 옮겼습니다.


---

## 3. 어떻게 굴러가는가

네 계층이 각자 한 가지만 합니다.

```
┌──────────────┐  ①화면은 계산하지 않습니다. 받아서 그립니다.
│  Frontend    │    Next.js 16 · React 19 · TypeScript · Tailwind · Recharts · Radix UI
└──────┬───────┘
       │ REST (쿠키 세션)
┌──────▼───────┐  ②모든 계산·판정이 여기 있습니다. 수익률 매트릭스, 국면 판정,
│  Backend     │    위험 지표, 교차 검증. 타입으로 고정되고 테스트가 지킵니다.
└──────┬───────┘    Java 21 · Spring Boot 4.1
       │ JDBC
┌──────▼───────┐  ③저장본(JSONB) + 누적 이력. 수집기와 백엔드가 공유하는 유일한 지점.
│  PostgreSQL  │
└──────▲───────┘
       │ 적재
┌──────┴───────┐  ④받아서 적재만 합니다. 계산하지 않습니다.
│  Collector   │    Python 3.11 · FastAPI · pandas · yfinance · feedparser
└──────────────┘
```

**왜 수집과 계산을 나눴나** — 같은 원본에서 두 결과가 갈라지는 것을 막기
위해서입니다. 수집기가 "받아서 적재", 백엔드가 "계산"으로 역할이 갈리면 화면에
보이는 숫자의 출처가 언제나 하나입니다.

### 데이터가 화면에 닿기까지

```
① 수집기 스케줄러(또는 make collect)가 외부 소스를 호출
② 결과를 snapshots 테이블에 JSONB로 저장 (실패하면 기존 저장본을 덮지 않음)
③ 화면이 백엔드에 요청
④ 백엔드가 저장본을 읽어 계산 → 신선도(수집 시각·경과)와 함께 응답
⑤ 저장본이 오래됐으면 수집기에 "다시 받아라"고 요청하되 기다리지 않음
```

⑤가 중요합니다. **화면은 수집을 기다리지 않습니다.** 오래된 값이라도 먼저 보여
주고 언제 받은 값인지 함께 적습니다. 외부 수집에 걸리는 수십 초가 화면을 여는
시간이 되지 않게 하기 위해서입니다.

**밖으로 나가는 쓰기는 하나뿐입니다** — 실제 매매([ADR 0028](docs/adr/0028-real-trade-mirror.md), 운영 서버에서만).
백엔드 정기 작업이 모의 책(읽기)과 토스에서 새로 읽은 실제 보유로 보낼 수량을 정하고, 주문 행을 먼저 DB(`real_trade_*`)에 쓴 뒤
수집기의 전용 쓰기 세션으로 토스에 보냅니다. 수집기는 백엔드 값을 믿지 않고 창·한도를 한 번 더 확인합니다. 그 밖의 토스 호출은 모두 읽기입니다.

> 저장 스키마와 계층별 책임은 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)에
> 자세히 있습니다.

---

## 4. 개발

### 폴더 구조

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
    └── vultr/           Vultr 서버: bootstrap(첫 기동) · tailscale-up · deploy(배포 — realtrade-guard 가드 함수) · backup-s3(cron) · restore-check(cron — 주 1회 복원 확인) · reboot-check(cron — disk-check도 부름) · maintenance(cron — 주간 자동 유지보수) · remind(cron — 예약한 날의 할 일 알림, 글은 reminders/) · instance·firewall-pc-ip(PC)
```

### Docker 없이 개발하기

```bash
make infra            # PostgreSQL만 컨테이너로

make dev-collector    # 터미널 1 — 자동 리로드
make dev-backend      # 터미널 2
make dev-frontend     # 터미널 3 — 핫 리로드
```

### 테스트

```bash
make test              # 세 가지 전부
make test-collector    # pytest
make test-backend      # JUnit (실제 DB 사용)
make test-frontend     # 자가검증 + 훅 테스트(vitest) + 린트 + 빌드(타입 검사)
make smoke             # 브라우저 연기 시험 — QA 스택이 떠 있을 때만(make test에는 없음, docs/DEVELOPMENT.md §2)
```

의존성 보안: Dependabot은 보안 PR만 열고(`.github/dependabot.yml`), 매주 월 08:00 KST에 주간 의존성 점검(`.github/workflows/deps-audit.yml` — pip-audit·npm audit·Maven 공시 조회
`scripts/qa/dep-advisories.sh`)이 돌아 확인하지 않은 공시가 있으면 빨강으로 알립니다. 확인하고 보류한 공시는 `scripts/qa/dep-audit-ack.txt`([ADR 0053](docs/adr/0053-weekly-server-maintenance.md) 단계 2, docs/DEVELOPMENT.md §4-2).

> 주의: **테스트는 전용 DB(`macrodash_test`)에서 돕니다.** 백엔드 통합 테스트는
> 시작할 때마다 `snapshots`를 비우기 때문에, 평소 쓰는 `macrodash`를 가리키면
> 수집해 둔 데이터가 사라집니다. `make test-*`가 알아서 전용 DB를 쓰지만,
> 직접 실행할 때는 `TEST_DATABASE_URL`을 확인하세요.

### 기능을 하나 붙이려면

데이터가 필요한 기능은 **네 곳을 순서대로** 건드립니다.

1. `collector/app/indicators.py` — 무엇을 받을지 정의
2. `collector/app/tasks/` — 받아서 저장하는 태스크를 주제 모듈에 추가하고 `registry.py`에 한 줄 (+ `catalog.py`에 이름)
3. `backend/.../analytics/` — 순수 계산 작성 (테스트를 여기에)
4. `backend/.../feature/<기능>/` 서비스 + 컨트롤러 — 응답 조립 + 엔드포인트
5. `frontend/src/` — 화면(라우트 `app/(dashboard)/…`, 조립 `components/screens/<탭>/`, 메뉴는 `lib/nav.ts`의 `TABS`)

**데이터셋 이름은 `catalog.py`(Python)와 `Datasets.java`(Java) 양쪽에 있고,
`DatasetsParityTest`가 두 파일을 실제로 읽어 대조합니다.** 한쪽만 고치면 빌드가
깨집니다 — "수집은 되는데 화면에 안 보이는" 버그를 막기 위한 장치입니다.

---

## 5. 설정 (.env)

키마다 없을 때의 동작은 [docs/CONFIGURATION.md](docs/CONFIGURATION.md)로 옮겼습니다.

### Vultr 서버 (운영본)

운영 서버 설명은 [docs/CONFIGURATION.md](docs/CONFIGURATION.md#2-vultr-서버-운영본)로 옮겼습니다.

```bash
bash scripts/vultr/instance.sh status      # PC: 서버 상태·주소(Vultr API, .env의 VULTR_API_KEY·VULTR_INSTANCE_ID)
bash scripts/vultr/firewall-pc-ip.sh       # PC 공인 IP가 바뀌었을 때 비상용 SSH(22) 규칙을 지금 IP로
ssh ubuntu@my-macro-app                    # 서버 셸(Tailscale SSH) — 그 안에서 bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh
```


---

## 6. 문제가 생기면

증상별 해결은 [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)로 옮겼습니다.


---

## 7. 데이터 출처와 신뢰도

출처별 신뢰도 표는 [docs/DATA_SOURCES.md §9](docs/DATA_SOURCES.md)로 옮겼습니다.


---

## 8. 더 읽을 문서

| 문서 | 내용 |
|---|---|
| [docs/PRINCIPLES.md](docs/PRINCIPLES.md) | **이 프로젝트가 지키는 규칙과 그 이유** — 새 기능을 붙이기 전에 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 계층 구조, 데이터 흐름, 저장 스키마 |
| [docs/API.md](docs/API.md) | REST 엔드포인트 전체 목록 |
| [docs/adr/](docs/adr/README.md) | 설계 결정 기록 — 기능 단위 패키지·의존 규칙, Spring Boot 4 전환, 백업·복원, 프런트엔드 층 나누기 |
| [docs/DATA_SOURCES.md](docs/DATA_SOURCES.md) | 수집 태스크 69종, 소스별 폴백 체인, 한계 |
| [docs/specs/2026-11-06-real-trade-mirror.md](docs/specs/2026-11-06-real-trade-mirror.md) | **실제 매매 계약(2026-11-06, [ADR 0028](docs/adr/0028-real-trade-mirror.md))** — 토스 실제 계좌가 모의 한국 책을 따라 하는 방식·창·멱등·멈춤·API·화면 |
| [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) | 기여 절차, 브랜치·Git 문제 해결, 테스트 상세 |
| [docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md) | 맥 설치·실행 상세, 포트 변경, launchd 상주 |
| [CLAUDE.md](CLAUDE.md) | Claude Code가 매 대화 시작 때 읽는 작업 규칙 요약 — 위 문서들의 핵심과 절대 규칙 |
| [docs/specs/2026-10-26-v2-program-plan.md](docs/specs/2026-10-26-v2-program-plan.md) | **v2 프로그램 계획(2026-10-26)** — 이 저장소를 `My_macro_dashboard_v2`로 갈라내 화면 전면 개편·한국 증시 모의매매를 더하고 AWS의 v1을 교체하는 순서·결정·전환 절차. 교체 전까지 v1은 그대로 운영 |

---

## 기술 스택

| 영역 | 채택 | 왜 |
|---|---|---|
| Frontend | TypeScript · React 19 · Next.js 16 · Tailwind · Recharts · Radix UI(dialog·toast·visually-hidden·dropdown-menu·tooltip) | 여러 화면이 같은 패턴(자산 행·배지·표·차트)을 다시 쓰므로 공용 컴포넌트가 크게 이득. 대화상자·토스트·메뉴·툴팁의 포커스·키보드·ARIA는 Radix에 맡김. 색은 CSS 변수 토큰의 어두운 한 벌(테마 전환 없음 — ADR 0042) |
| Backend | Java 21 · Spring Boot 4.1 | 모든 계산을 한 계층에 모아 타입과 테스트로 고정 |
| AI | Claude API (Haiku 5.5, 공식 Java SDK) · NVIDIA · Cerebras · Cloudflare | 수집 원본으로 리포트 생성. 엔진이 실패하면 다음 엔진으로 자동 전환. 모의 매매 Claude 계좌는 같은 SDK의 구조화 출력으로 Sonnet 5.5(설정에서 Haiku 5.5) 한 모델만 부름(전환 없음) |
| Store | PostgreSQL 16 | 수집기와 API가 다른 프로세스라 파일 공유 불가. JSONB로 저장해 SQL로 질의 |
| Collector | Python 3.11 · FastAPI · pandas · yfinance · feedparser(RSS 읽기만) · curl_cffi · trafilatura(기사 HTML에서 본문만 — 정보 검색 본문 보기, 받기는 하지 않음) | 금융 데이터 수집·파싱 라이브러리 생태계 |
| DevOps | Docker Compose · GitHub Actions · Vultr(서울 vhf-2c-4gb) · Tailscale · AWS S3(백업) · Caddy | 네 프로세스를 한 명령으로, 세 언어 테스트를 매 푸시마다. 운영본은 공개 TCP 포트 없이 Tailscale로만 여는 서버 한 대, 24시간([ADR 0023](docs/adr/0023-vultr-deployment.md)) |

**의도적으로 쓰지 않은 것** — Kafka/CDC(하루 수천 건 규모라 브로커가 처리할
트래픽이 없음), BigQuery/ClickHouse(전체 수백 MB — 2026-11 덤프 약 480MB), 네이티브 앱(같은 기능을 두 벌
유지해야 함), 쿠버네티스(1인용 로컬 대시보드). 필요해지면 붙일 수 있도록 경계는
열어 두었습니다.

---

## 만든 사람

**강진영** · <kangjy5235@gmail.com>

기획 · 아키텍처 설계 · 데이터 수집 · 백엔드 · 프런트엔드 · 운영까지 1인 개발했습니다.
