# My Macro Dashboard v2

글로벌 매크로 지표 · 연준 순유동성 · 섹터 로테이션 · CFTC COT · KRX 파생 · SEC 13F · 국내 수급을
**한 화면에서** 보는 개인용 대시보드입니다. 운영자 전용 모의 알고리즘 매매(미국·한국)도 들어 있습니다.

> **원칙 하나** — 값이 없으면 없다고 말합니다. 수집에 실패해도 0으로 채우거나 그럴듯한 숫자를 만들지 않습니다
> ([docs/PRINCIPLES.md](docs/PRINCIPLES.md)).

## 주요 기능

| 영역 | 보는 것 |
|---|---|
| 홈 | 오늘의 시장 국면, 주요 지수·환율·금리, 알림, 모의매매 계좌 손익 |
| 시장 | 매크로 지표, 연준 순유동성, 섹터·자산군 로테이션, 지표 상관관계, CFTC COT, 시장 국면 판정과 그 성과 |
| 기관 | 13F 포트폴리오, 여러 기관의 공통 보유, 스타일·위험, 종목 스코어카드 |
| 한국 시장 | 외국인·기관 수급 레이더, KOSPI200 선물과 투자자별 포지션 |
| 모의매매 | 미국·한국 책 — 벤치마크·규칙·Claude 계좌가 같은 관측치로 모의 체결하고, 주간 복기로 결정을 되짚음 |
| 정보 검색 | 기업·기관·사람·주제별 뉴스·보유·공시·리서치·연결을 최신순 한 화면에, 관심 대상의 새 글 |
| 운영 | 정보 수집, 수집 상태, 보안 공지, AI 리포트, 사용자 관리 |

화면에서 `—`는 0이 아니라 "데이터 없음"이고, 모든 숫자에 수집 시각과 출처가 붙습니다.
메뉴별 설명과 모의 매매의 얼개는 [docs/SCREENS.md](docs/SCREENS.md)에 있습니다.

## 기술 스택

| 영역 | 사용 |
|---|---|
| Frontend | TypeScript · Next.js 16 · React 19 · Tailwind · Recharts · Radix UI |
| Backend | Java 21 · Spring Boot 4.1 |
| Collector | Python 3.11 · FastAPI · pandas · yfinance |
| Store | PostgreSQL 16 |
| AI | Claude API · Gemini · NVIDIA · Cerebras · Cloudflare |
| DevOps | Docker Compose · GitHub Actions · Vultr · Tailscale · Caddy · AWS S3(백업) |

고른 이유는 [docs/ARCHITECTURE.md §10](docs/ARCHITECTURE.md)에 있습니다.

## 아키텍처

```
Next.js ──REST──► Spring Boot ──JDBC──► PostgreSQL ◄──적재── Collector (Python)
 화면              계산·판정              저장본                  외부 데이터 수집
```

- **수집기는 받아서 적재만**, **백엔드는 계산만**, **화면은 그리기만** 합니다. 화면에 보이는 숫자의 출처가 언제나 하나입니다.
- **화면은 수집을 기다리지 않습니다.** 저장본을 먼저 보여 주고 언제 받은 값인지 함께 적습니다.
- 수집에 실패하면 직전 저장본을 덮지 않습니다.

계층별 책임과 저장 스키마는 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)에 있습니다.

## 실행 방법

### 로컬 (Docker)

Docker만 있으면 됩니다. Java·Node·Python·PostgreSQL은 모두 컨테이너 안에 있습니다.

```bash
git clone https://github.com/Jinyoung-Kang/My_macro_dashboard_v2.git
cd My_macro_dashboard_v2

make setup     # .env 생성 — 내부 토큰·운영자 비밀번호 자동 생성
               # 그다음 .env의 OWNER_EMAIL에 본인 이메일을 넣습니다 (기본값 없음)
make up        # 전체 기동 (첫 빌드 5~10분)
make collect   # 첫 수집 — 해야 화면에 숫자가 찹니다
```

| 주소 | 용도 |
|---|---|
| <http://localhost:3002> | 화면 |
| <http://localhost:8082/api/health> | 백엔드 상태 |
| <http://localhost:8002/docs> | 수집기 API 문서 |

- 운영자 계정은 처음 기동할 때 `.env`의 `OWNER_EMAIL`·`APP_PASSWORD`로 만듭니다. `OWNER_EMAIL`이 비면 화면이 '운영자 계정이 없음'을 안내합니다.
- 로컬 화면은 로그인 없이 이 PC에서만 열립니다 — 모든 포트가 `127.0.0.1`에만 열립니다([ADR 0016](docs/adr/0016-local-no-login.md)).
- 폴더 이름(`My_macro_dashboard_v2`)은 바꾸지 마세요. compose 프로젝트와 DB 볼륨 이름이 됩니다.
- 차트가 비어 있으면 `make collect-all`로 나머지 수집을 한 번 돌리세요(10분 이상).

자주 쓰는 명령:

```bash
make help                # 전체 명령 목록
make update && make up   # 최신 코드 받기 → 재빌드 (git pull 대신)
make doctor              # 데이터가 안 보일 때 — 어디가 막혔는지 진단
make status              # 무엇이 수집됐는지
make logs S=collector    # 서비스 로그
make test                # 세 언어 테스트 전부
make backup              # DB 백업 → backups/
make down                # 정지
```

설치부터의 상세 절차는 [docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md), 증상별 해결은 [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)에 있습니다.

### Vultr 서버 (운영본)

모의 매매가 도는 운영본은 서버 한 대에 있습니다. 공개 포트 없이 Tailscale로만 접속합니다([ADR 0023](docs/adr/0023-vultr-deployment.md)).

```bash
bash scripts/vultr/instance.sh status      # PC: 서버 상태
bash scripts/vultr/firewall-pc-ip.sh       # PC 공인 IP가 바뀌었을 때 비상용 SSH 규칙 갱신
ssh ubuntu@my-macro-app                    # 서버 셸 — 그 안에서 bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh
```

서버 설정은 [docs/CONFIGURATION.md §2](docs/CONFIGURATION.md), 배포·백업·유지보수 절차는 [docs/DEVELOPMENT.md §7](docs/DEVELOPMENT.md#7-vultr-서버)에 있습니다.

## 설정 (.env)

`make setup`이 `.env.example`을 복사해 만듭니다. **키가 없어도 대부분 동작합니다.**

| 키 | 쓰임 |
|---|---|
| `OWNER_EMAIL` | 처음 운영자 계정의 이메일 — 직접 넣어야 합니다 |
| `SEC_USER_AGENT` | 키가 아니라 본인 영문 이메일 — 없으면 13F 수집이 멈춥니다 |
| `FRED_API_KEY` | 없으면 FRED 웹 CSV로 받습니다 |
| `ANTHROPIC_API_KEY` | AI 리포트의 Claude 엔진과 모의 매매 Claude 계좌 |

- 비밀값은 `.env`에만 둡니다. 이 저장소는 공개 저장소이고 `.env`는 커밋하지 않습니다.
- `KEY=VALUE`에 따옴표를 쓰지 마세요. 따옴표까지 값이 됩니다.

나머지 키와 없을 때의 동작은 [docs/CONFIGURATION.md](docs/CONFIGURATION.md)에 있습니다.

## 폴더 구조

```
.
├── frontend/        Next.js — 화면
├── backend/         Spring Boot — 계산·판정·REST API
├── collector/       FastAPI — 외부 데이터 수집
├── db/migrations/   스키마
├── deploy/vultr/    운영 서버 앞단(caddy) 설정
├── scripts/         setup · update · doctor · qa · vultr(배포·백업·유지보수)
├── docs/            문서
└── .claude/skills/  Claude Code 프로젝트 스킬
```

자세한 나무는 [docs/ARCHITECTURE.md §11](docs/ARCHITECTURE.md), 개발·테스트 방법은 [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)에 있습니다.

## 문서

| 문서 | 내용 |
|---|---|
| [docs/PRINCIPLES.md](docs/PRINCIPLES.md) | 이 프로젝트가 지키는 규칙과 그 이유 |
| [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | 계층 구조, 데이터 흐름, 저장 스키마 |
| [docs/SCREENS.md](docs/SCREENS.md) | 메뉴별 화면 안내, 모의 매매 얼개 |
| [docs/API.md](docs/API.md) | REST 엔드포인트 목록 |
| [docs/DATA_SOURCES.md](docs/DATA_SOURCES.md) | 수집 태스크 69개, 소스별 한계와 신뢰도 |
| [docs/CONFIGURATION.md](docs/CONFIGURATION.md) | `.env` 키, 운영 서버 설정 |
| [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md) | 개발·테스트·Git·운영 서버 절차 |
| [docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md) | 로컬 설치·실행 상세 |
| [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md) | 증상별 원인과 해결 |
| [docs/adr/](docs/adr/README.md) | 설계 결정 기록 |
| [CLAUDE.md](CLAUDE.md) | Claude Code 작업 규칙 요약 |

## 유의 사항

- 공식 API와 비공식 웹 소스를 섞어 씁니다. 화면의 출처 배지를 확인하세요([docs/DATA_SOURCES.md §9](docs/DATA_SOURCES.md)).
- 이 대시보드는 **정보 제공용**입니다. 투자 판단과 그 결과의 책임은 이용자에게 있습니다.
- `My_macro_dashboard_v1`에서 갈라져 나온 v2입니다([ADR 0020](docs/adr/0020-v2-program.md)).

## 만든 사람

**강진영** · <kangjy5235@gmail.com>

기획 · 아키텍처 설계 · 데이터 수집 · 백엔드 · 프런트엔드 · 운영까지 1인 개발했습니다.
