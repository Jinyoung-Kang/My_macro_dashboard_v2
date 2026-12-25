# CLAUDE.md — 작업 규칙 요약

로컬 매크로·13F 대시보드와 모의 알고리즘 매매(운영자 전용, ADR 0018). 화면(Next.js, `frontend/`) → API(Spring Boot, `backend/`) →
PostgreSQL ← 수집기(FastAPI, `collector/`). Docker Compose 네 컨테이너로 돌며(운영 서버는 앞단 caddy와 차단 통과 수집용 브라우저 컨테이너 `browser`가 더 있음 — ADR 0026), 폴더 이름
`My_macro_dashboard_v2`가 compose 프로젝트·DB 볼륨 이름을 정한다(바꾸지 말 것).
**v2다**: 2026-10-26에 `My_macro_dashboard_v1`을 전체 이력으로 갈라낸 저장소다(갈라낸 절차는 [docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md) §0,
결정은 [ADR 0020](docs/adr/0020-v2-program.md)). 화면 전면 개편과 한국 증시 모의 매매를 여기서 한다.
**2026-11-03 02:30 KST부터 운영본은 Vultr 서버의 이 저장소(v2)다**(ADR 0023 컷오버 — 서버 `~/My_macro_dashboard_v2`, 남은 작업은 끝날 때마다 서버에
`bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh`). 그 전(2026-10-29 23:17~)의 운영본은 AWS EC2였고(ADR 0019), AWS의 서버·공개 주소 자원은 2026-11-03에 지웠다(단계 D — 남은 것은 S3 백업 버킷·예산·Vultr 백업용 IAM 사용자, AWS 마지막 덤프는 버킷 `archive/aws-final/`). 서버의 v1 폴더·볼륨은 2026-10-31에 지웠다(마지막 덤프 S3 `db/v1-final-20261031.sql` — ADR 0020 결과), v1은 로컬 3001 스택으로 계속 돈다. v1·v3 폴더·볼륨·스택·원격 저장소를 건드리지 않는다
(v1의 긴급 수정은 v1 세션이 하고, 필요하면 여기로 손으로 옮긴다).

## 먼저 읽을 문서
- 전체 구조·데이터 흐름: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 개발·테스트·규약: [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)
- 숫자·화면 원칙: [docs/PRINCIPLES.md](docs/PRINCIPLES.md)
- 설계 결정과 지키는 방법: [docs/adr/README.md](docs/adr/README.md)
- API 경로(`RouteInventoryTest`·`endpoints.test.ts`가 이 문서와 대조): [docs/API.md](docs/API.md)
- 메뉴별 화면 안내 · `.env` 키 표와 서버 설정 · 증상별 해결(2026-12-16에 README에서 옮김 — 메뉴·환경변수가 바뀌면 README가 아니라 여기를 고침):
  [docs/SCREENS.md](docs/SCREENS.md) · [docs/CONFIGURATION.md](docs/CONFIGURATION.md) · [docs/TROUBLESHOOTING.md](docs/TROUBLESHOOTING.md)
- 수집 태스크 71개와 소스별 한계: [docs/DATA_SOURCES.md](docs/DATA_SOURCES.md)
- 지난 리뷰·QA의 결함 목록과 남은 위험: [docs/reviews/](docs/reviews/) · [docs/qa/](docs/qa/) (결함 번호 `QA-###`)
- **v2 프로그램**(순서·사용자 결정 V1~V8·AWS 교체 절차): [docs/specs/2026-10-26-v2-program-plan.md](docs/specs/2026-10-26-v2-program-plan.md) ·
  [0단계 체크리스트](docs/specs/2026-10-26-v2-step0-fork.md) · [UI/UX 설계](docs/specs/2026-10-26-v2-ui-design.md)(1단계 — 토큰·셸 시안 승인 뒤 홈 → 모의매매(미국)) ·
  [한국 증시 책 명세 초안](docs/specs/2026-10-26-v2-kr-paper-spec.md)(2단계) · [외부 OSS 채택 목록](docs/specs/2026-10-26-v2-oss-adoption.md) · [ADR 0020](docs/adr/0020-v2-program.md)
- **화면 개편(작업대 화면 언어, 2026-11-15~ — UI 설계·Coinbase 명세보다 우선)**: [ADR 0042](docs/adr/0042-workbench-ui.md) · [실행 명세](docs/specs/2026-11-15-v2-workbench-ui.md)(결정 W1~W14·단계 P0~P8) ·
  [진행 기록](docs/specs/2026-11-15-v2-workbench-ui-progress.md)

## 명령 (전부 `make`, 저장소 최상위에서)
- 기동·진단: `make up` · `make doctor` · `make status` · `make logs S=backend`
- 테스트: `make test` (= `test-collector` + `test-backend` + `test-frontend`). CI와 같은 명령. 시험 없는 자리 목록은 `make coverage`(문턱값 없음·CI 밖, `PARTS="frontend"`로 묶음 고르기 — DEVELOPMENT §2).
  여러 작업 폴더에서 함께 돌릴 때는 `make test-isolated [T=<대상>]`(벌마다 일회용 postgres, 동시에 둘까지 — [docs/DEVELOPMENT.md §2](docs/DEVELOPMENT.md)).
- 백업·복원: `make backup` · `make restore F=backups/….sql` (ADR 0003)
- 코드 받기는 `make update`. `git pull`은 쓰지 않는다(다른 브랜치의 작업을 조용히 놓침).
- Vultr 서버(ADR 0023, [docs/DEVELOPMENT.md §7](docs/DEVELOPMENT.md), 작업 목록 [Vultr 이전 명세](docs/specs/2026-11-02-vultr-migration.md)) — **운영본(2026-11-03 02:30 KST 컷오버,
  모의 매매 정기 작업은 여기 한 곳)**. 24시간, 접속은 Tailscale 하나(공개 TCP 포트 0, 잠금화면 없음):
  화면 `https://my-macro-app.<tailnet>.ts.net`, 셸 `ssh ubuntu@my-macro-app`(Tailscale SSH), 비상용 `ssh -i ~/.ssh/id_ed25519_vultr ubuntu@<서버 IP>`(22는 PC IP만).
  **서버에서는 `make up` 대신 `bash scripts/vultr/deploy.sh`**(4 GB — 이미지를 하나씩 빌드), PC에서 `bash scripts/vultr/instance.sh status`·PC IP가 바뀌면
  `firewall-pc-ip.sh`. Vultr ID·IP·tailnet 이름·버킷 이름은 `.env`·메모리에만. 재부팅 점검은 알리기만 하고 손으로 하는 재부팅은 사람이 16:00~21:00 KST에(주간 유지보수의 재부팅은 따로). 백업·재부팅 점검·디스크·백업 복원 확인·주간 유지보수의 cron 일정과 배포 창은 [docs/DEVELOPMENT.md §7](docs/DEVELOPMENT.md)('배포'의 배포 창 표 — 스킬 `vultr-deploy`).
  AWS 계정에는 포트폴리오 데모(portfolio-*)가 그대로 있다 — 건드리지 않는다.
  ssh가 Tailscale 추가 확인(재인증)에서 멈추면 비상 키 등으로 우회하지 않고 사용자에게 재인증을 부탁한다.
- QA·실험용 별도 스택: `bash scripts/qa/qa-stack.sh up|restore F=…|down` (compose 프로젝트 `my_macrodash_v2_qa`,
  포트 13002/18082/18002/15434·프록시 18890 — v3 QA(`macrodash_qa`, 13000…)·v1 QA(`my_macrodash_qa`, 13001…)와 겹치지 않음, 새 비밀값 `.env.qa`, 외부 호출은 차단 프록시). 성능 측정·화면 감사·브라우저 연기 시험(`make smoke`) 도구는 [docs/DEVELOPMENT.md §2](docs/DEVELOPMENT.md) '성능·화면 측정 도구'(스킬 `qa-measure`) — 화면 감사 캡처는 커밋하지 않는다.
  다른 작업 폴더에서 띄운 QA 스택은 묻고 나서 다시 빌드하거나 내린다.

## 절대 규칙
- **운영 DB(`macrodash`)로 테스트하지 않는다.** 테스트는 `macrodash_test`만 쓴다
  (`make test-*`가 맞춰 줌). 백엔드 통합 테스트는 시작할 때 `snapshots`를 비운다.
  부하·장애·브라우저 시험도 로컬 스택(3002/8082/8002/5434)이 아니라 QA 스택에서 한다.
- **비밀값은 `.env`에만.** 이 저장소는 GitHub 공개 저장소다(2026-10-26 사용자 확인 — 모의매매 프롬프트·투자 OS 원문도 공개). 비밀값은 `.env`에만 —
  키·토큰·비밀번호를 코드·문서·로그·커밋에 넣지 않는다. 예시 이메일 같은 자리표시 값도 코드 기본값으로 두지 않는다.
- **없는 숫자를 만들지 않는다.** 표본 부족·수집 실패는 `null`→화면 `—`. 0으로 채우지 않는다.
  추정치는 `isEstimated`/`isProxy`를 함께 내려보낸다.
- **새 API 경로는 `AccessPolicy` 표에 넣는다**(공개·회원·유료·운영자, ADR 0010) — 빠지면 `AccessPolicyTest`가 막는다. 사용자 정보는 `support.CurrentUser`.
  로그인은 이메일+비밀번호(DB 세션). 운영자 계정은 처음 기동 때 `.env`의 `OWNER_EMAIL`·`APP_PASSWORD`로 만든다.
  로컬 compose는 로그인 없이 이 맥에서 첫 운영자로 연다(`LOCAL_NO_LOGIN`, ADR 0016). QA·Vultr 덧붙임은 `"false"` 고정 —
  Vultr는 Tailscale 신원이 서버 `.env`의 `TAILNET_OWNER_LOGIN`과 같을 때만 로그인 없이 운영자(ADR 0023 결정 10, 앱 포트는 루프백만).
- **모의 매매 상태는 Vultr 서버 한 곳에만**(ADR 0019·0020·0023) — 2026-11-03 02:30 KST부터(그 전은 AWS EC2 `my-macro-app` — 같은 날 지움). **이 폴더의 `.env`는 `PAPER_ENABLED=false` 고정**.
  두 곳에서 정기 작업(리스크 점검·결정·체결)이 동시에 돌면 안 된다(서버 v1도 다시 올리지 않는다).
  로컬 `.env`를 서버로 보낼 때는 DEVELOPMENT §7 '서버 `.env` 전달' 절차대로 — 그 줄과 포트 네 줄 등은 빼고, 서버 전용 줄(토스 키·텔레그램·`PAPER_KR_START_DATE`·실제 매매 여섯 줄 등, `.env.vultr.example`)은 서버의 지금 값을 그대로 이어 붙인다.
- **체결 시점 자유화(ADR 0027·0031)의 스위치는 모두 기본 꺼짐** — 네 Claude 계좌의 `*.freeTiming`(분 단위 지정 시각 `AT_MINUTE` — 개장 10분 뒤부터, 미국 09:40~15:54 ET·한국 09:10~15:14 + 장중 판단)과 규칙 계좌의 `rules.timing`·`kr.rules.timing`,
  장중 판단 최소·사건·effort(`intradayMinPerSession`·`intradayEvents`·`intradayEffort`, 한국 `kr.` 키), 장중 스탑 감시(`stopWatch.mode`·`kr.stopWatch.mode` = OFF·SHADOW·ON, ADR 0032),
  한국 장중 스탑 체결 기록(`kr.stopWatch.fill` = OFF·SHADOW·ON, ADR 0045 — 감시 ON일 때만 뜻, SHADOW는 대조만·ON은 장중에 장부에 적음, 실제 계좌·ISA는 그 세션 밤 처리 전까지 대기로 봄 —
  SHADOW·ON 저장은 각각 사용자 재확인, 평소 저장은 장 마감 뒤 ~ 다음 정기 결정 전, 잘못된 기록이 보이면 장중에도 OFF로 바꾸고 섞인 패킷을 ADR 0018에 적음).
  끈 판의 프롬프트·스키마·패킷 고정본은 바이트까지 그대로여야 한다(고정본 시험). **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받는다**(상한 70·예약 30·`claude2.maxCallsPerCycle` 5 이상·`claude.checkpoint` 끔을 함께 — ADR 0031).
- **판단 이어받기(ADR 0038)의 스위치 `continuity`·`kr.continuity`도 기본 꺼짐**(자유 시점 판을 켠 계좌에만 듦) — 켜면 결정 패킷에 보유 종목의 진입 논거·무효화 조건(`entry`)과
  직전 결정이 남긴 조건(`10b_carried` — 코드가 지금 값으로 충족 여부를 매김), 응답에 바라는 노출·계획·조건 칸, 장중 판단 패킷에 그 세션 결정의 논거·조건이 실린다.
  판 2(2026-11-13)부터 조건에 종목 칸(`ticker`)이 있고, 종목을 붙인 조건은 그 종목을 보유하는 동안 코드가 계속 매겨 보유 행 `checks`와 `holdingChecks`로 돌려준다.
  끈 판은 바이트까지 그대로여야 하고, **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받는다.** 조건은 판단할 계기일 뿐 코드가 주문을 내지 않는다.
  주간 복기는 입력 판 3(그 시장 Claude 계좌 전부·관망 결정의 그 뒤 사실·장중 판단·앞 복기, 판 3부터 계좌마다 수익 귀속 `attribution` — ADR 0051, 스위치 없음).
- **복기의 반복 오류(ADR 0051)의 스위치 `reviewErrors`·`kr.reviewErrors`도 기본 꺼짐**(자유 시점 판을 켠 계좌에만 듦) — 켜면 정기·수동 결정 패킷에 가장 최근 정상 복기의
  반복 오류(`10c_review` — 복기가 14일 넘게 묵었으면 빈 목록)와 그 칸을 설명하는 고정 문단 한 절이 붙는다. '지킬 것'·'지켜볼 것'은 넣지 않고, 응답 스키마·장중 판단 패킷은 그대로다.
  끈 판은 바이트까지 그대로여야 하고, **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받는다.** 자료일 뿐 코드가 주문을 내거나 막지 않는다.
- **장중 판단 고리(ADR 0056)의 스위치 `intradayValues`·`kr.intradayValues`(값 채우기)와 `intradaySkipUnchanged`·`kr.intradaySkipUnchanged`(달라진 것이 없으면 고정·보장 호출을 건너뜀 —
  ADR 0031 '최소 1회'·ADR 0039 '고정 두 시각'을 고침)도 기본 꺼짐**(이어받기를 켠 계좌에만, 건너뛰기는 값 채우기를 켠 계좌에만 듦). 끈 판은 바이트까지 그대로여야 하고,
  **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받는다**(건너뛰기는 값 채우기를 켠 뒤 기록을 보고 따로 승인).
- **규칙 인용 칸(ADR 0057)의 스위치 `kr.frameRefs`도 기본 꺼짐**(한국 자유 시점 판에 이어받기를 켠 계좌에만 듦) — 켜면 한국 정기·수동 결정의 응답 스키마가 `kr-decision-ft4`
  (`frameRefs`·`orders[].ruleRefs`)가 되고 고정 문단 한 절이 붙는다. 장중 판단·복기·미국 계좌는 그대로다. 끈 판은 바이트까지 그대로여야 하고, **켜는 설정 저장은 그때 사용자에게 다시 확인받는다.**
  인용은 기록일 뿐 코드가 주문을 내거나 막지 않는다. 프레임 그래프(`paper_frame_graph_revs`)의 편집은 펼치기를 켜기 전까지 어떤 결정에도 닿지 않는다 — 켠 계좌가 생기면 그래프 저장도 실험 조건의 경계다.
- **손절 뒤 다시 들어오는 길(ADR 0063)의 스위치 `claude2.returnPath`·`kr.claude2.returnPath`(OFF·SHADOW·ON)도 기본 OFF**(두 시장 계좌2만, 자유 시점 판에 이어받기를 켠 계좌에만 듦) — SHADOW는 보내는 글은 그대로 두고
  코드가 센 값(위험 비중·기준 비중·되돌릴 몫)만 결정 행에 기록하고, ON은 정기·수동 결정에 섹션 `10d_return`·고정 문단 한 절(기본은 되돌릴 몫을 줄이는 쪽 — 프레임의 확대 조건보다 먼저)·응답 칸 `returnReason`이 붙는다.
  끈 판은 바이트까지 그대로여야 하고, **SHADOW·ON 저장은 시장별로 따로, 각각 그때 사용자에게 다시 확인받는다**(미국 먼저, 앞 변경의 첫 효과 뒤 5세션. 한국 ON 전에는 실제 매매가 따르는 책이 한국 계좌2가 아닌지 사용자가 확인).
  미국 ON부터 8주 고정이 끝날 때까지 프레임 새 판을 올리지 않는다(ADR 0063 '앞날을 묶는 약속'). 자료와 기본값일 뿐 코드가 주문을 내거나 막지 않는다.
- **한국 수집 글 최신 두 편(ADR 0036 결정 7의 2026-12-23 개정, QA-1113)의 스위치 `kr.info.latest`도 기본 꺼짐** — 켜면 한국 Claude 두 계좌의 정기·수동 결정 패킷 `11c_reading`에 waedge 시장 글이
  분류와 상관없이 두 편 실린다(`kr.info.packet`도 켜져 있어야 함, 미국은 그대로). 끈 판은 바이트까지 그대로여야 하고, **켜는 설정 저장은 그때 사용자에게 다시 확인받는다.**
- **프레임 조건부 펼치기(ADR 0057 단계 3)의 스위치 `frameActivation`·`kr.frameActivation`(OFF·SHADOW·ON)도 기본 OFF** — SHADOW는 보내는 글은 그대로 두고 '켰다면 무엇을 실었을지'만 결정 행에 기록하고,
  ON은 그 시장에서 `frameActivationBook`·`kr.frameActivationBook`(기본 NONE)으로 지정한 Claude 계좌 하나만 그래프의 지도와 범위에 맞는 규칙으로 보낸다(다른 계좌는 SHADOW, 복기·브리핑은 그대로).
  끈 판은 바이트까지 그대로여야 하고, **SHADOW·ON 저장은 시장별로 따로, 각각 그때 사용자에게 다시 확인받는다**(에이전트는 켜는 저장·프레임 판 올림을 하지 않는다 — 사용자가 화면에서).
  지도 모드로 가는 계좌가 있는 동안의 그래프 저장은 확인 값(`boundaryAck`)이 필요한 경계다. 재실행 대조 도구(`FrameReplayRunner`)로 Claude API를 부르기 전에는 패킷 수·어림 비용·쓸 키를 보고하고 승인받는다.
- **고정 일정·개장 전 결정·마감 브리핑(ADR 0039)의 스위치도 모두 기본 꺼짐** — `intradayFixed`·`kr.intradayFixed`(장중 판단을 개장 1시간 뒤·마감 40분 전에 코드가 부름 — `intradayFixedTimes`·`kr.intradayFixedTimes`가 `CLOSE_ONLY`면 마감 40분 전만, 예약 없음, 사건은 하락·스탑 근접만),
  `decisionBeforeOpenMinutes`·`kr.decisionBeforeOpenMinutes`(정기 결정 = 다음 거래일 개장 N분 전 — 0이면 `decisionTimeKst` 그대로, 모든 계좌의 결정이 함께 옮겨지고 실제 계좌·ISA가 따르는 한국 규칙 계좌의 금요일 세션 결정이 월요일 아침으로 감),
  `briefing.enabled`·`kr.briefing.enabled`(정규장 마감 `afterCloseMinutes`분 뒤 텔레그램 한 통 — 표 `paper_briefings`, **모의 매매의 입력으로 쓰지 않는다**, 실제 계좌 자료를 넣지 않는다).
  끈 판은 바이트까지 그대로여야 하고, **켜는 설정 저장은 시장별로 따로, 그때 사용자에게 다시 확인받는다.**
- **실제 계좌(토스, ADR 0025·0028·0033) 자료는 모의 장부·패킷·프롬프트·로그·시험 자료·커밋·QA 기록·텔레그램에 넣지 않는다.** 문답(`/ask`, ADR 0059·0060)의 모델 입력과 텔레그램 답에도 넣지 않는다. 예외는 웹 문답의 계좌 카드(`GET /api/ask/account`) 하나다 —
  코드가 만든 읽기 전용 카드이고 토스를 부르지 않으며 저장하지 않는다(`ASK_ACCOUNT_CARDS_ENABLED`, 로컬·QA는 `"false"` 고정). 조회는 서버(Vultr)에서만 켜고
  (`TOSS_ACCOUNT_ENABLED` — 로컬 compose는 `"false"` 고정), 주문은 ADR 0028의 길(수집기 `toss_trade.py` 전용 세션 — ADR 0033의 개장 10분 뒤 시각 맞추기·장중 스탑 매도도 이 길과 같은 한도, 세 스위치 `TOSS_TRADING_ENABLED`·`REAL_TRADE_ENABLED`(로컬·QA compose는 `"false"` 고정)·화면)로만 —
  그 밖의 쓰기 경로는 새 ADR과 사용자 승인 없이 만들지 않는다(공유 토스 세션 가드와 쓰기 금지 시험을 풀면 그것이 결정). 실제 매매 기록은 `real_trade_*` 표에만, 텔레그램은 상태·건수·사유 코드만. 예외: 연결되지 않은 ISA 계좌(ADR 0029·0033·0034 — 잔고·지시만, 주문 없음)의 매매 지시·장중 스탑 지시 알림은 종목 코드·이름·수량만 넣는다(금액·평가액 없음).
  **에이전트는 실제 매매 끄기(`POST /api/realtrade/disable`) 외의 켜기류 API(enable·update·resume)를 부르지 않는다** — 켜기는 사용자가 화면에서 확인 글자와 비밀번호로.
  회전율 멈춤(60%)의 예외는 켜기·책 바꾸기·멈춤 해제 뒤 첫 묶음, 남은 몫 이어 주기, 규칙 계좌 재선정 다음 묶음(빠진 종목·하루 한도·계좌 어긋남·가격·종목 증감·주식 종목·노출 감소·
  목표 합·150% 확인 — ADR 0028 덧붙임)뿐이다 — 넓히거나 임계값을 바꾸는 것은 새 결정이다.
- 날짜는 `Kst.today()`(Java)·KST 기준. `LocalDate.now()`를 쓰지 않는다(서버 TZ는 UTC).
- **이모지를 쓰지 않는다**(2026-10-31 사용자 지시) — 화면·코드·주석·문서·스크립트 출력·커밋 메시지 모두. 화면은 `components/ui/icons`의 SVG와 글, 스크립트는 ✓·✗와
  `경고:`·`참고:`. 예외는 Claude 프롬프트·패킷·AI 입력 원문과 그 고정본(실험 조건), 스냅숏으로 AI 입력이 되는 수집 데이터의 기존 글(기관 이름·카드 제목·'이전 값' 꼬리 등),
  지난 기록(docs/qa·reviews·improve). `frontend/src/lib/__tests__/noEmoji.test.ts`가 화면 글과 스크립트·compose·env 예시·주요 문서를 막는다.
- **테이블마다 쓰는 프로세스는 하나**(ADR 0008). 수집기 테이블은 백엔드가 읽기만, 백엔드 테이블(`regime_log` 등)은 백엔드만 쓴다.
  스키마 파일은 `db/migrations/` 한 곳(수집기가 기동 시 적용). 백엔드 DB 접근은 `store`에서만. 정기 작업은 `StoreReader.quietly`로 읽는다(수집 유발 금지).
- 데이터셋 이름은 `collector/app/catalog.py`와 `backend/.../store/Datasets.java` 둘 다 고친다
  (`DatasetsParityTest`가 대조).
- 백엔드 패키지 의존 규칙(ADR 0001)과 화면 계층(ADR 0004)을 지킨다 — `ArchitectureRulesTest`가 막는다.
  컨트롤러는 자기 기능의 서비스 + `support`·`config` + 응답 캐시 `read.ComputedCache`만 쓴다.
- 수집 실패는 직전 저장본의 값을 버리지 않는다(전부 실패 → `EmptyResult`로 유지, 일부 실패 → 항목별 '이전 값'
  이어받기 + `isStale`). 태스크에는 속도군별 시간 상한이 있다(`TASK_DEADLINE_SECONDS`).
- 옮기는 커밋과 고치는 커밋을 나눈다. 큰 파일은 고치러 들어간 부분만 떼어 낸다. 결함은 재현 테스트
  (`test(QA-###)`, 수정 전엔 xfail/@Disabled) → 근본 원인 수정(`fix(QA-###)`) 두 커밋으로. 모든 커밋이 `make test`를 통과한다.

## 전달 방식
- 작업은 `claude/<주제>-YYYY-MM` 브랜치에서 하고, 끝나면 **본체 폴더의 `main`에 fast-forward 병합해 이 저장소(GitHub
  `Jinyoung-Kang/My_macro_dashboard_v2`, 공개)의 `main`에 push**한 뒤 CI(6개 job)까지 확인하고 커밋 번호와 함께 보고한다. 사용자는 git 명령을 직접 치지 않는다. 큰 변경은 설명하고 동의를 받은 뒤 반영한다.
  `Local_macro_dashboard_v3`·`My_macro_dashboard_v1` 저장소에는 이 세션에서 아무것도 올리지 않는다(v3는 모의 매매를 넣지 않기로 한 별도 공개 저장소 — ADR 0018, v1은 교체 전 운영본 — 로컬 3001 스택).
- 커밋 메시지는 `type(scope): 요약`, **요약은 한국어**(예: `fix(backend): …`, `docs: …`), 끝에 `Co-Authored-By` 줄.
  CI 가 GitHub 쪽 사정으로 취소되면("job was not acquired by Runner") 취소된 job 만 다시 돌린다 — 코드 실패와 구분해 보고한다.
- Dependabot은 보안 PR만 연다(ADR 0053 단계 2). Dependabot 커밋을 그대로 올리지 않고, 보류 목록(`scripts/qa/dep-audit-ack.txt`)에는 사용자가 정한 것만 더한다 —
  "의존성 PR 처리해 줘"의 순서와 주간 의존성 점검(`deps-audit.yml`, 월 08:00 KST)이 빨강일 때는 [docs/DEVELOPMENT.md §4-2](docs/DEVELOPMENT.md)(스킬 `deliver-main`).
- 돌고 있는 코드를 바꾸는 변경이면 보고에 "`make up` 하세요"를 넣는다(이미 `make up`까지
  했으면 그 사실을 적는다).
- GitHub 인증은 HTTPS + gh CLI 토큰(`gh auth setup-git` — git 자격 증명 도우미가 `gh auth git-credential`). 403이면 docs/DEVELOPMENT.md §5의 해결 순서.

## 이 환경의 함정
- 같은 PC(WSL2 Linux)에서 `Local_macro_dashboard_v3`(모의 매매 개발 전 main, 3000/8080/8000/5432, compose 프로젝트 `local_macro_dashboard_v3`)와
  `My_macro_dashboard_v1`(3001/8081/8001/5433, `my_macro_dashboard_v1`)이 따로 돈다. 이 저장소는 `.env`의 포트 3002/8082/8002/5434를 쓰고,
  명령은 이 폴더에서만 친다. v1·v3 폴더·볼륨·스택은 건드리지 않는다(데이터 이어받기는 v1 `make backup` → 여기 `make restore`, 볼륨 복사 금지).
  브라우저 쿠키는 포트를 가리지 않으므로 세션 쿠키 이름도 다르다(이 저장소 `my_macro_v2_session`, v1 `my_macro_session`, v3 `macro_session` —
  `AuthService.COOKIE_NAME`).
- Claude Code 셸의 `grep`·`find`는 ugrep·bfs로 바뀌어 있어 `.gitignore` 대상(`.venv`, `.next`,
  `node_modules`, `.git`)을 건너뛴다. 파일 시스템 전체를 훑을 때는 `/usr/bin/grep`을 쓴다.
- 테스트 DB·백업 스크립트는 `docker compose exec -T postgres`로 컨테이너 안의 psql을 쓴다.
  이 PC에는 `psql`·`pg_dump`가 없다 — 없어도 되고, 그러면 `psql`이 필요한 시험(`test_db_scripts.py` 전부와 `test_vultr_scripts.py`의 일부)이 건너뛰어진다(CI에서는 돈다).
- `.claude/worktrees/…` 안에서는 `git checkout main`이 실패한다. 작업은 본체 폴더에서 한다.
- 테스트 DB를 쓰는 테스트는 postgres 컨테이너가 떠 있어야 한다(`make infra` 또는 `make up`).
- 떠 있는 로컬 스택의 postgres는 메모리 상한이 512m라, 전체 시험 여러 벌을 붙이면 죽는다 — 여러 벌은 `make test-isolated`로(포트 25441·25442,
  프로젝트 `my_macrodash_v2_test_<칸>`, 동시에 둘까지 — 셋부터는 화면 5초 제한 시험이 흔들림). 셸에 `TEST_DATABASE_URL`이 있으면 `make test-*`의 포트 설정을 조용히 이긴다.
- 수집기 `/health`는 DB까지 확인한다(없으면 503). `/health`를 공개 경로 예시로 쓰는 테스트는 `store.ping`을
  스텁한다 — CI에는 운영 DB가 없어 로컬에서만 통과하는 테스트가 된다.
- 스키마 파일(`db/migrations`)은 수집기 이미지 안에 있고(QA-1036 — 호스트 폴더를 마운트하지 않음) 수집기가 기동할 때만 적용된다. 파일을 고치면
  수집기 이미지를 다시 빌드해야 적용된다 — `make up`(빌드 → 기동 → `make migrate`로 확인)·`deploy.sh`·`qa-stack.sh up`은 늘 그렇게 하지만,
  `docker compose up`을 빌드 없이 직접 쓰면 새 테이블이 안 생기고 `make migrate`만으로도 안 된다(도는 이미지의 파일만 봄). 수집기 `/status`의
  `schema`(이미지·DB 최대 번호)와 `make doctor`의 '스키마' 줄로 확인한다 — DB가 이미지보다 앞서면(되돌림 배포) 경고만 하고 기동은 계속한다.
- `docker kill`로 멈춘 컨테이너는 `restart: unless-stopped`가 다시 띄우지 않는다(수동 정지로 간주). 크래시 시험에
  쓰면 안 된다.
- 외부 패키지를 올릴 때는 Maven Central·npm에서 **실제 GA 버전을 확인**한다(마일스톤은 운영에 올리지 않음).
- 이 PC의 JDK는 25 하나다(`/usr/lib/jvm/java-25-openjdk-amd64` — `mvn`·`make test-backend`도 25로 돈다). CI는 Temurin 21이라 JDK 판에 따라 다른
  컴파일 오류는 한쪽에서만 보인다(`80db4ae`). 코드는 두 판 모두에서 컴파일되게 쓴다 — CI와 같은 판으로 재는 명령은
  [docs/DEVELOPMENT.md §2](docs/DEVELOPMENT.md) 'CI와 같은 판(JDK 21)으로 재기'(스킬 `deliver-main`).
- 모든 포트(화면·API·postgres·collector·새 서비스)는 127.0.0.1에만 연다(Vultr 서버도 예외 없이
  루프백 + `tailscale serve` — ADR 0023) — 로컬 화면은 로그인 없이 운영자로 열린다(ADR 0016,
  휴대폰 접속 없음). 로그인 경로를 시험하려면 QA 스택(기본 로그인), 로그인 없는 모드는 `QA_NO_LOGIN=1 bash scripts/qa/qa-stack.sh up`.
- **2026-12-16에 모든 가지의 이력을 다시 썼다**(커밋 작성자 정보 정리). 그 전 문서의 커밋 번호는 옛 번호이고, 그 전에 만든 로컬 가지·작업 폴더는 push하지 않는다(필요한 커밋만 새 main 위로 cherry-pick). 커밋 전에 `git config user.email`이 GitHub noreply 주소인지 본다 — [docs/DEVELOPMENT.md §5](docs/DEVELOPMENT.md) '이력 다시 쓰기'.
