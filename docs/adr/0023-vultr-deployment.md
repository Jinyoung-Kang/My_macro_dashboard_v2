# 0023. Vultr 서버로 이전 — Vultr 서울 vhf-2c-4gb 한 대를 24시간, 접속은 Tailscale 하나(공개 TCP 포트 0, 잠금화면 없음), AWS와 병행한 뒤 컷오버하고 AWS my-macro 자원은 한 주 뒤 정리

- 상태: 채택 (2026-11-03). **2026-11-03 02:30 KST 컷오버 — 운영본(모의 매매 정기 작업)은 Vultr**. 그 전의 AWS([ADR 0019](0019-aws-personal-deployment.md))는 정지 상태로 한 주 두기로 했다가 같은 날 사용자 결정으로 앞당겨 지웠습니다(단계 D — 결과 절).
  작업 목록은 [Vultr 이전 명세](../specs/2026-11-02-vultr-migration.md)(§8 사용자 결정 D1~D6). 포트폴리오 데모(portfolio-app·RDS·CloudFront 3개)는 AWS에 그대로 둡니다.
- 지키는 방법:
  - CI `images` 잡의 'Vultr 덧붙임 해석' 단계: 서버 `.env`에 로컬·옛 AWS 값이 섞인 경우를 흉내 낸 가짜 값으로 `compose.vultr.yml`을 합쳐 해석 —
    caddy를 포함해 모든 포트가 `127.0.0.1`이고 caddy는 `8201` 하나, gate 서비스·`ORIGIN_SECRET`·대역 파일 없음, `PUBLIC_ORIGIN`이 비면 해석 실패,
    허용 출처는 Tailscale 주소와 비상용 `localhost:8201`, 로그인 유지·`Secure` 쿠키 기본·메일 끔·같은 출처(`NEXT_PUBLIC_API_BASE=/`)·postgres 30초·국면 기록 23시,
    Caddyfile 문법(`caddy validate`).
  - `collector/tests/test_vultr_scripts.py`: 일곱 스크립트의 문법·`set -euo pipefail`, `tailscale-up.sh`(auth key는 stdin만, serve는 tailnet 안 — funnel 없음,
    Tailscale DNS 끔과 Tailscale이 바꿔 둔 `resolv.conf` 되돌리기·끝의 이름 조회 확인 — QA-415, 아래 '개정 — 2026-11-12'),
    `deploy.sh`(빌드 backend → frontend → collector → browser(ADR 0026의 브라우저 컨테이너) — gate 없음, CloudFront 대역 단계 없음, 서버 `.env`에 적지 않는 이름에 `ORIGIN_SECRET`·`GATE_*`·`VULTR_*`·
    `TAILSCALE_*`·`TAILNET_DOMAIN`, `PAPER_ENABLED=false`면 막지 않고 '주의'(끝 요약에도)·없으면 '참고: 정기 작업 켜짐'만 — QA-194, 빌드 뒤·기동 전 배포 전 덤프 `pre-deploy-…`(실패하면 기동하지 않음, postgres가 꺼져 있으면 그것만 먼저 띄움 — QA-200), QA-145 다시 돌기, 스키마 10번 실패면 0이 아닌 값, 끝 요약의 마지막 S3 백업 나이 — 36시간 넘거나 없으면 경고, 판정은 `make status`와 같이 쓰는 `backup-age.sh`, QA-199), `backup-s3.sh`(`db/vultr/`, 실패하면 텔레그램 한 줄 — 토큰은 curl 인자에 없음·값이 없으면 건너뜀·알림 실패가 종료 코드를 바꾸지 않음, 성공하면 `backups/.last-s3-ok` — QA-199),
    `make status`(마지막 S3 백업 나이 — 기록이 있을 때만 찍고 36시간 넘으면 경고, 수집기가 꺼져 있어도, `deploy.sh`와 같은 줄 — QA-199),
    `instance.sh`·`firewall-pc-ip.sh`(가짜 Vultr API — 새 22 규칙을 먼저 넣고 옛 규칙만 지움, 다른 규칙 그대로, API 키가 curl 인자에 없음, 401·403이면 콘솔 안내).
  - `collector/tests/test_deploy_migrations.py`(QA-107·118 머리말 손 배포·README 배포 명령을 Vultr 덧붙임에), `CorsOriginsTest`(QA-136 — Vultr 허용 출처),
    `RegimeLogServiceTest`(국면 기록 23시가 24시간 하루에 한 번), 비밀 파일·이모지 시험 목록. 공용 가짜 실행 파일은 `collector/tests/fake_server_tools.py`.
  - 한국 관측치 늦음 = 다음 거래일 D′ 20:30 KST + 2시간 5분(D′ 22:35): `KrPaperMarketTest`·`KrCollectionStatusTest`의 늦음 경계.
  - Tailscale 신원 자동 로그인(결정 10): `TailnetLoginTest`(비면 꺼짐·대소문자·공백), `SessionFilterTest` 'Tailscale 신원 자동 로그인'(맞는 신원만 운영자, 다른 신원·
    꺼짐은 로그인, 쿠키 없는 쓰기의 다른 사이트 출처 403, 화면 포트의 다른 호스트 `http://attacker.example:8201`도 403 — QA-171), `CorsOriginsTest`(켜지면 와일드카드 없음),
    `AuthControllerTest`(세션 응답 `noLogin`·`user.tailnet`), CI 'Vultr 덧붙임 해석'(기본 빈 값·서버 `.env` 값 전달).
    호스트 검사(결정 10 개정 2026-11-12, QA-383): `TailnetLoginTest`(허용 호스트 = `FRONTEND_ORIGIN`의 호스트, 포트·대소문자·끝의 점, Host 헤더와 서버 이름 둘 다, 경고는 10분에 한 번·호스트 이름만),
    `SessionFilterTest`(목록 밖 호스트는 신원이 맞아도 401·세션 쿠키는 그대로, 비상 끄기 curl 모양은 통과), `TailnetLoginIntegrationTest`(실제 Tomcat·`native` 전략에서 Host·`X-Forwarded-Host` 조합),
    `CorsOriginsTest`(`compose.vultr.yml`의 허용 출처와 인정 호스트가 같은 셋).
  - Vultr 방화벽·Tailscale 설정·IAM 사용자는 저장소 밖 자원이라 시험이 없습니다 — 명세 §0·§5에 확인한 것을 적고, 바뀌면 이 문서의 결과에 적습니다.

## 배경

ADR 0019의 AWS 서버는 가동 창(평일 밤·평일 낮·일요일 밤)만 켜 월 약 $17이지만, 창 밖에는 화면을 볼 수 없고 창을 바꿀 때마다 일정·문서·스크립트를
함께 고쳐야 했습니다. AWS 계정은 포트폴리오 제출용으로 두고 개인 프로젝트는 따로 두려는 사용자 뜻도 있었습니다(2026-10-28 호스팅 탐색).
2026-11-02 사용자 결정: AWS·Vultr 둘 다 배포해 병행 → Vultr가 AWS처럼 정상 동작하면 컷오버 → AWS의 my-macro 자원 정리.

## 결정

1. **서버**: Vultr 서울(icn) vhf-2c-4gb(2 vCPU · 4 GB · 128 GB NVMe, 월 $24) 한 대, Ubuntu 24.04, 24시간. 자동 백업·DDoS 보호는 끔(DB 백업은 S3 — 결정 6).
   Postgres는 로컬·AWS와 같은 컨테이너, 폴더는 `~/My_macro_dashboard_v2`(compose 프로젝트·볼륨 이름). 첫 준비는 cloud-init `scripts/vultr/bootstrap.sh`
   (Docker 공식 저장소·AWS CLI·ubuntu 사용자·비밀번호 로그인 금지 — sshd 드롭인은 cloud-init의 `50-cloud-init.conf`보다 먼저 읽히게 `00-`).
   인스턴스 ID·IP·방화벽 그룹 ID는 계정 고유 값이라 저장소에 적지 않고 PC `.env`의 `VULTR_*`에만 둡니다.
2. **접속은 Tailscale 하나**(D1): 서버·PC·휴대폰이 같은 tailnet에 있고, 화면은 `https://my-macro-app.<tailnet>.ts.net`(MagicDNS + Tailscale이 받는 Let's Encrypt 인증서).
   서버의 `tailscale serve --bg --https=443 http://127.0.0.1:8201`이 HTTPS를 끝내고 루프백의 caddy로 넘깁니다(`scripts/vultr/tailscale-up.sh` — auth key는 stdin).
   `funnel`(공개)은 쓰지 않습니다. 셸은 Tailscale SSH(`ssh ubuntu@my-macro-app`). tailnet 이름은 계정 고유 값이라 PC `.env`의 `TAILNET_DOMAIN`과 서버 `.env`의
   `PUBLIC_ORIGIN`에만 둡니다.
3. **공개 인터넷에 여는 TCP 포트는 없습니다.** Vultr 방화벽 그룹 인바운드는 22/tcp(PC 공인 IP/32 — Tailscale이 막혔을 때의 비상용 SSH)와 41641/udp
   (Tailscale 직접 연결 — 없으면 DERP 중계를 거쳐 느려짐, v4·v6) 둘뿐입니다. PC 공인 IP가 바뀌면 `scripts/vultr/firewall-pc-ip.sh`가 22 규칙을 바꿉니다
   (Vultr API 키 자체의 허용 IP는 콘솔에서만).
4. **앞단 caddy는 루프백 8201 하나**(`compose.vultr.yml`, `deploy/vultr/Caddyfile` — AWS Caddyfile의 `:8201` 블록): `/api/*`는 백엔드, 나머지는 화면(같은 출처).
   AWS의 공개 리스너 `:8301`·비밀 헤더 확인·잠금화면(gate)·`trusted_proxies`·HSTS는 두지 않습니다 — 공개 주소가 없어 그 전제가 사라졌습니다.
   텔레그램은 모의 매매 알림만 남습니다(잠금 해제 알림은 gate와 함께 없음).
5. **백엔드 설정**: 로그인 유지(`DASHBOARD_LOCAL_NO_LOGIN="false"`, ADR 0016), `COOKIE_SECURE` 기본 true(HTTPS), 허용 출처는 Tailscale 주소(`PUBLIC_ORIGIN`, 필수 —
   비면 compose 해석 실패)와 비상용 SSH 포워딩 `http://localhost:8201`·`http://127.0.0.1:8201`, `PUBLIC_URL`·알림 링크도 Tailscale 주소, 메일 끔.
   그 밖(국면 기록 23시, postgres 종료 대기 30초)은 AWS 덧붙임과 같게 둡니다 — 24시간이라 23시의 제약은 없지만 기록 시점을 바꾸지 않습니다.
6. **백업**(D2): AWS와 같은 S3 버킷의 `db/vultr/`(병행 중 AWS의 `db/`와 섞이지 않게), cron 매일 08:00 KST(2026-11-07 배포 전까지는 AWS와 같은 06:45 — 아래 결과 절)·일 23:00 KST, 서버 시간대 UTC. 인스턴스 역할이 없어
   서버 ubuntu의 `~/.aws/credentials`(600)에 IAM 사용자 `my-macro-vultr-backup`의 키를 둡니다 — 권한은 `db/*` 목록·읽기와 `db/vultr/*` 쓰기뿐(지우기 없음).
   60일 만료는 버킷 전체에 걸린 수명주기가 그대로 맡습니다.
7. **코드 받기**(D6): 읽기 전용 GitHub 배포 키(서버 ubuntu `~/.ssh/id_ed25519_github`, `~/.ssh/config` Host `github-v2`). 배포는 `scripts/vultr/deploy.sh`
   (AWS `deploy.sh`에서 gate·CloudFront 대역 단계를 뺀 것).
8. **병행과 컷오버**: 병행 중 Vultr `.env`는 `PAPER_ENABLED=false`(모의 매매 정기 작업은 한 곳 — ADR 0019·0020). 토스 허용 IP에는 지금 Vultr IP를 등록했습니다(D3 —
   병행 중 같은 앱 키의 토큰 충돌은 감수). 컷오버(D4)는 Vultr 확인 뒤 첫 주말 낮(미·한 장이 모두 닫혀 정기 작업이 없을 때): AWS `PAPER_ENABLED=false` 배포 →
   `make backup` → Vultr `make restore` → 행 수·계좌별 순자산 대조 → Vultr `.env`의 `PAPER_ENABLED=false` 삭제 → `deploy.sh` → 첫 리스크 행·다음 결정·텔레그램 확인 →
   AWS 일정 6개 DISABLE·인스턴스 정지. AWS my-macro 자원은 한 주 정지 상태로 두었다가 지웁니다(D5).
9. **AWS 파일은 컷오버 전까지 그대로** 둡니다(`scripts/aws`·`compose.aws.yml`·`deploy/aws`·`.env.aws.example`) — AWS 운영본이 쓰는 중입니다. Vultr 파일은 같은 이름·구조로
   갈라내 두어, 정리(명세 §7) 때 AWS 파일을 지우기만 하면 됩니다.

10. **Tailscale 신원 자동 로그인**(2026-11-03 사용자 결정 — "Tailscale 계정이면 자동 로그인", 이메일·비밀번호 화면을 없애 달라는 요청): Tailscale Serve는 넘기는
    요청에 사용자 신원 헤더 `Tailscale-User-Login`을 붙이고 클라이언트가 보낸 같은 이름의 헤더는 지웁니다(Tailscale 공식 문서 'Serve — identity headers', v1.92+ —
    서버는 1.104.4). 이 값이 서버 `.env`의 `TAILNET_OWNER_LOGIN`과 같으면(대소문자 무시) 쿠키 없는 요청을 첫 운영자로 엽니다 — 로컬 무로그인(ADR 0016)과 같은
    운영자·같은 출처 검사(쿠키 없는 쓰기는 허용 출처의 `Origin`, 다른 사이트면 403). 켜지면 허용 출처는 `FRONTEND_ORIGIN` 명시 목록뿐이고 로그인 모드의
    화면 포트 와일드카드(`http://*:8201`)는 빠집니다(QA-171, 2026-11-04 — ADR 0016 결정 4와 같은 이유: 쿠키가 아닌 자격이라 SameSite가 막아 주지 않음). 비면 꺼짐(로컬·QA·AWS 기본). 비상용 SSH 포워딩으로 온 요청에는 헤더가 없어
    로그인 화면이 그대로입니다. 세션 응답은 `noLogin: true`·`user.tailnet: true`이고 계정 메뉴는 'Tailscale · 로그인 없음'.

    **개정(2026-11-12, QA-383 — 사용자 승인 D-6): 신원은 요청의 호스트가 허용 출처 목록의 호스트일 때만 인정합니다.** 비상용 SSH 포워딩으로 온 요청은 Serve를
    거치지 않아 클라이언트가 실은 `Tailscale-User-Login`이 지워지지 않습니다. 포워딩이 열린 PC의 브라우저가 공격자 페이지를 열면, 그 페이지는 자기 이름의 주소를
    `127.0.0.1`로 바꿔(DNS 리바인딩) `http://<공격자 이름>:8201/api/…`를 **같은 출처**로 부르며 헤더를 직접 실을 수 있고, 같은 출처 읽기라 출처 검사도 지나갑니다
    (전제: 포워딩이 열려 있음 + 공격자가 운영자의 Tailscale 로그인 이름을 앎. 쓰기는 `Origin`이 공격자 이름이라 전부터 403). 그런 요청은 호스트가 공격자 이름이므로
    거기서 끊습니다.
    - 인정하는 호스트: `FRONTEND_ORIGIN`(서버는 `compose.vultr.yml`의 `http://localhost:8201`·`http://127.0.0.1:8201`·`PUBLIC_ORIGIN`)의 호스트 이름 전부 —
      `localhost`·`127.0.0.1`·`my-macro-app.<tailnet>.ts.net`. 소문자로 견주고 포트와 끝의 점 하나는 가리지 않습니다. 포트를 보지 않는 이유: 이름을 꾸밀 수 없으면
      리바인딩이 성립하지 않고, 앞단이 포트를 붙이거나 떼어도(예: `:443`) 잠기지 않습니다. 그래서 다른 포트의 `localhost`(다른 포워딩 포트로 연 화면)도 신원은 인정하고,
      그 화면의 쓰기는 전처럼 출처 검사(`http://localhost:8201`만)가 가릅니다. `[::1]`·서버 IP·다른 tailnet 이름·와일드카드는 인정하지 않습니다.
    - 보는 값은 둘이고 둘 다 목록에 있어야 합니다: `Host` 헤더(브라우저가 연 주소 그대로 — 스크립트가 바꿀 수 없고, Tailscale Serve와 caddy가 그대로 넘김)와
      서블릿의 서버 이름(caddy가 들어온 값을 버리고 자기가 받은 Host로 채운 `X-Forwarded-Host`를 Tomcat이 반영 — `SERVER_FORWARDHEADERSSTRATEGY: native`,
      Spring Boot 4.1.2의 `server.tomcat.remoteip.host-header` 기본값). 확인한 근거: Tailscale `ipn/ipnlocal/serve.go`(TCP 백엔드는 `r.Out.Host = r.In.Host`,
      `X-Forwarded-Host`도 같은 값), Caddy `reverse_proxy` 문서(Host는 그대로, 들어온 `X-Forwarded-*`는 믿는 프록시가 아니면 버림), 설치된 Spring Boot의 설정 메타데이터,
      실제 Tomcat으로 본 `TailnetLoginIntegrationTest`. 서버에서 실제로 흐르는 값은 재지 않았습니다(추정) — 어느 조합이든 세 이름 안이라 통과합니다.
    - 목록 밖이면 '신원 없음'으로만 처리합니다(401 → 로그인 화면). 요청을 막지 않으므로 이메일·비밀번호 로그인과 세션 쿠키는 어느 호스트에서든 그대로입니다.
      신원은 맞는데 호스트가 목록 밖인 요청은 백엔드 로그에 경고 한 줄을 남깁니다(10분에 한 번, Host와 서버 이름만 — 신원 값은 싣지 않음).
    - 그대로인 것: 로컬 무로그인(ADR 0016 — 자기 Host 검사), QA 스택과 신원 설정이 빈 환경(헤더를 보지 않음), 서버 셸의 비상 끄기·ISA 시작 curl
      (`http://127.0.0.1:8201` + `Origin: http://localhost:8201` — DEVELOPMENT §7).
    - **배포 뒤 확인**(값을 화면에 찍지 않고 상태 코드만): ① PC(tailnet 안)에서 `curl -s -o /dev/null -w '%{http_code}\n' https://my-macro-app.<tailnet>.ts.net/api/admin/users` → `200`
      (Serve가 신원을 붙인 실제 길), 화면도 로그인 없이 열리고 계정 메뉴가 'Tailscale · 로그인 없음'. ② 서버 셸에서 비상 끄기와 같은 모양의 읽기 —
      `cd ~/My_macro_dashboard_v2 && printf 'Tailscale-User-Login: %s\n' "$(docker compose exec -T backend printenv TAILNET_OWNER_LOGIN)" | curl -sS -o /dev/null -w '%{http_code}\n' http://127.0.0.1:8201/api/admin/users -H @-` → `200`.
      ③ 같은 명령 끝에 `-H 'Host: attacker.example:8201'`을 붙이면 `401`(거절), 그 뒤 `docker compose logs backend --since 5m | grep -c '신원 헤더가 왔지만'` → `1` 이상.
    - **①이 401이거나 화면이 로그인 화면으로 가면**: 잠긴 것이 아닙니다 — 운영자 계정(`OWNER_EMAIL`)으로 로그인하면 전부 그대로 쓸 수 있습니다. 원인은
      `docker compose logs backend --since 15m | grep '신원 헤더가 왔지만'`의 Host·서버 이름이 알려 줍니다: 그 이름이 서버 `.env`의 `PUBLIC_ORIGIN` 호스트와 다르면
      `PUBLIC_ORIGIN`을 고쳐 `deploy.sh`, 앞단이 세 이름 밖의 값을 넘기는 것이면 이 수정 커밋(`fix(QA-383)`)을 `git revert`해 배포합니다(스위치는 두지 않았습니다 —
      되돌리면 2026-11-12 전 동작).

## 이유

- **비용**: Vultr 24시간 월 $24. AWS t4g.medium을 24시간으로 돌리면 1년 예약으로도 월 약 $27.5(명세 작성 때 추정)이고, 지금의 가동 창(월 약 $17)은 창 밖에
  화면이 없습니다. 같은 돈이면 늘 켜진 쪽이 낫다는 사용자 판단입니다.
- **포트폴리오 데모와 합치지 않는 이유**: AWS 계정은 포트폴리오 제출용으로 남기고(누가 볼 수 있는 자원), 개인 모의 매매의 상태·비밀값을 그 계정에 섞지 않습니다.
  한 서버에 합치면 데모 쪽 변경이 운영본을 멈출 수 있습니다.
- **Tailscale을 고른 이유**(D1, 대안과 비교): 공개 TCP 포트가 0이고(Cloudflare Tunnel도 같음), 도메인·DNS가 필요 없으며(Cloudflare Tunnel+Access는 도메인 필요),
  PC·휴대폰 모두 같은 주소·같은 인증서로 열립니다. IP를 직접 노출하는 안(공개 443 + AWS식 잠금화면)은 공개 포트와 잠금화면 코드를 계속 지켜야 합니다.
- **ADR 0019(결정 3·16, '대안과 버린 이유')의 'Tailscale은 두지 않는다'를 Vultr에서는 뒤집는 근거**: 0019가 Tailscale을 뺀 것은 2026-10-25 'Tailworm' 보고(당시 패치 없는 Tailscale SSH
  결함)와 Tailscale SSH 보안 공지 때문이었고, AWS에는 SSM이라는 상주 데몬 없는 대안이 있었습니다. Vultr에는 클라우드가 주는 접속 길이 없어, 세 안 모두
  서버에 무엇인가를 상주시키거나(tailscaled · cloudflared) 공개 포트를 엽니다. 그중 공개 포트가 없고 계정·도메인 의존이 가장 적은 것이 Tailscale입니다.
  서버의 tailscale은 1.104.4(2026-11-03 공식 apt 저장소)입니다 — 보도에 따르면 10-28의 1.104.4가 Tailscale SSH 공지 TS-2026-014~017을 고쳤습니다
  (Tailscale 공지 원문은 이 문서를 쓸 때 확인하지 못했습니다 — 결과에 남은 위험으로 적음).
- **잠금화면을 뺀 이유**: gate는 공개 주소(누구나 닿는 URL) 앞의 한 겹이었습니다. tailnet에 들어온 기기만 닿는 지금은 그 전제가 없고, 로그인(ADR 0010·0016)은 그대로입니다.

## 대안과 버린 이유

- **AWS 그대로(가동 창)**: 월 약 $17로 싸지만 창 밖에 화면이 없고, 창을 바꿀 때마다 일정·스크립트·문서를 함께 고칩니다.
- **AWS 24시간(1년 예약)**: 월 약 $27.5로 Vultr보다 비싸고, 포트폴리오 계정과 섞입니다.
- **Cloudflare Tunnel + Access**: 공개 포트 0은 같지만 도메인·DNS가 필요하고 Cloudflare 계정·정책에 기댑니다. 바꾸고 싶어지면 cloudflared가 같은 `127.0.0.1:8201`에 붙으면
  되어 caddy·앱은 그대로입니다.
- **IP 직접 노출(공개 443 + Caddy 자동 HTTPS + 잠금화면)**: 공개 포트·인증서·잠금화면을 계속 지켜야 하고, 도메인이 없으면 IP 인증서가 번거롭습니다.
- **NCP**(같은 사양 월 약 66,240원 + 공인 IP, VAT 별도): Vultr보다 비쌉니다(2026-10-28 탐색).

## 결과와 남은 위험

- (2026-11-03 01:4x) 저장소 작업(명세 §3, main 0741f7b6) → 서버 올리기(명세 §5의 4번부터): clone·`.env`·배포 6분·AWS 백업(11-02 06:45) 복원·PC와 휴대폰에서
  Tailscale 주소로 로그인·직접 연결·백업 `db/vultr/`·cron. 수집 첫 바퀴 55번 ok·누락 0. 토스는 AWS → Vultr → AWS로 번갈아 불러 모두 ok(401 재발급 경로).
- (2026-11-03 02:28~02:33 KST) **컷오버 — 사용자 결정으로 D4(첫 주말 낮)보다 앞당겨 미국 장중에 함**: AWS `.env` `PAPER_ENABLED=false` → 백엔드 다시 띄움 →
  `backup-s3.sh`(460M) → Vultr 복원 → 계좌 10개의 주문·체결·보유·최근 순자산·현금과 전체 수치(결정 24·주문 112·체결 66·작업 기록 246·실행 감사 18·저장본 104)가
  AWS와 같음 → Vultr `.env`의 `PAPER_ENABLED=false` 삭제·`deploy.sh` → AWS EventBridge 일정 6개 DISABLE·인스턴스 정지. 미국 장중 리스크 점검은 약 10분 비었습니다
  (AWS 마지막 02:27:49 → Vultr 첫 02:37:21 — 기동 뒤 첫 실행 지연 포함, 그 사이 체결·스탑 0).
  대조 중 AWS `.env`에만 있던 `PAPER_KR_START_DATE`(로컬 `.env`에는 없음)를 찾아 Vultr에 더했습니다 — `.env.vultr.example`에 적음.
- (2026-11-03 19~20시 KST) **AWS 정리(단계 D) — 사용자 결정으로 한 주 대기를 앞당김**: 지운 것 — EventBridge 일정 6개와 실행 역할, CloudFront 배포판
  'my-macro v2 public'·OAC·안내 버킷, EC2 `my-macro-app`(루트 EBS 함께)·탄력적 IP·보안 그룹, IAM 역할·인스턴스 프로필 `my-macro-ec2`, v2 저장소의
  AWS 서버용 GitHub 배포 키. 남긴 것 — S3 백업 버킷(Vultr가 `db/vultr/`에 씀), 예산 `my-macro-monthly-45usd`, IAM 사용자 `my-macro-vultr-backup`,
  SSM 세션 설정 문서(계정 전체), 포트폴리오 데모 전부. AWS 운영본의 마지막 덤프(컷오버 직전 02:28 KST)는 버킷의 `archive/aws-final/`에 복사했고,
  버킷 수명주기의 60일 만료를 버킷 전체에서 `db/` 접두어로 좁혀 `archive/`는 만료되지 않습니다(불완전 업로드 7일 정리는 버킷 전체 그대로).
  저장소에서는 `scripts/aws`·`deploy/aws`·`compose.aws.yml`·`.env.aws.example`과 그 CI 단계·시험을 지웠습니다.
- (2026-11-03, 단계 D) **한국 관측치 늦음 기준을 24시간 서버에 맞춤**: 다음 수집 예정 E = max(D′ 20:30, D′ 서버 기동 뉴욕 09:20)는 AWS 밤 창(한국 명세 §9 F4)의
  전제라, 24시간 서버에서는 늦음이 실제보다 약 3시간 늦게 떴습니다(겨울 D′+1 01:25). E = D′ 20:30 KST 하나로 되돌려 늦음 = **D′ 22:35 KST**
  (서머타임 분기 없음, 여유 2시간 5분 그대로 — slow 1시간 주기에서 20:30 뒤 첫 slow와 그 다음 slow가 연달아 못 받은 뒤). 화면·API 응답 모양은 그대로이고 값만 당겨집니다.
  결함이 아니라 설계 변경이라 QA 번호·재현 커밋은 없습니다.
- (2026-11-04, 4차 리뷰) **배포 점검을 운영본 기준으로**: `deploy.sh`의 `PAPER_ENABLED` 점검이 병행 기간 방향 그대로라 정상 배포마다
  '주의 — AWS 서버의 정기 작업이 꺼져 있는지 확인'을 찍고, 정기 작업이 멈춘 채 뜨는 `false`는 '참고'뿐이었습니다(QA-194). 이제 `false`면 '주의'(끝 요약에도),
  없으면 '참고: 정기 작업 켜짐'입니다. 백엔드 기동 경고의 '장부는 AWS 서버 한 곳에만'도 Vultr로 고쳤습니다.
  배포에 직전 덤프가 없어 배포가 장부를 망가뜨리면 되돌릴 시점이 그날 06:45 백업뿐이었습니다(QA-200 — 사용자 결정 2026-11-04). 이제 빌드가 끝나고
  기동하기 전에 서버 `backups/pre-deploy-…`를 뜨고, 뜨지 못하면 배포하지 않습니다(서버에만 — S3에는 올리지 않음, 덤프 하나 약 460 MB·10개 보존).
  이 덤프가 줄이는 것은 06:45부터 배포까지의 구간이고, 배포 뒤 늦게 알아채면 통째 복원은 그 뒤 쌓인 장부까지 되돌립니다(DEVELOPMENT §7 '되돌리기').
  S3 백업 실패가 syslog에만 남아 운영자가 `journalctl`을 보기 전까지 몰랐습니다(QA-199 — 사용자 결정 2026-11-04). 이제 실패하면 서버 `.env`의 텔레그램 봇으로
  한 줄 알리고, 성공 시각을 `backups/.last-s3-ok`에 남겨 `make status`(날마다 볼 것)와 `deploy.sh` 끝 요약이 36시간 넘으면 경고합니다(cron이 빠진 경우까지 —
  판정은 `scripts/vultr/backup-age.sh` 한 곳, 기록이 없으면 `deploy.sh`만 경고).
  남은 위험: 결정 6의 60일 만료에는 '최근 N개 보존'이 없어 실패를 60일 넘게 놓치면 `db/vultr/`가 모두 만료됩니다. 만료 없는 주간 사본은 `db/` 밖 접두어와
  IAM 사용자 권한 변경(저장소 밖 자원)이 필요해 두지 않았습니다. 일시 실패 뒤 재시도도 없습니다(다음 cron까지 최대 약 24시간).
- (2026-11-07 배포 때부터) **매일 백업을 06:45 → 08:00 KST로**(사용자 결정 2026-11-06 — 체결 창·장중 감시 작업의 항목 4): 겨울(EST)에는 미국 정규장 마감이
  06:00 KST라 확정 종가 관측치(수집기 slow 매시 :15)와 미국 결정이 06:30~07시대로 밀려, 06:45 백업이 그날 결정 앞에 떨어질 수 있습니다. 08:00은 결정 뒤이고
  한국 첫 주문(09:10) 앞입니다. 서버 crontab은 배포하는 세션이 `0 23 * * *`(23:00 UTC)로 바꾸고 일요일 줄은 그대로 둡니다(DEVELOPMENT §7 '백업 (cron)').
  36시간 경고 문턱(QA-199)은 매일 한 번 그대로라 바꾸지 않습니다. 08:00~08:10의 ISA 아침 알림과 겹치지만 덤프는 일관된 스냅숏(실측 9~22초)입니다.
- **Tailscale SSH**: 0019가 문제 삼은 부위를 켜 둡니다(`--ssh`). tailnet 사용자는 1명이고 기본 정책(모든 기기 서로 허용)입니다. 공지가 새로 나오면
  `sudo apt-get install --only-upgrade tailscale`로 올리고, 필요하면 `tailscale set --ssh=false`로 끄고 비상용 22(PC IP만)로 대신합니다.
  1.104.4가 공지 TS-2026-014~017을 고쳤는지는 Tailscale 공지 원문으로 확인하지 않았습니다.
- **접속 주소가 하나로 보임**: tailscale serve가 루프백으로 넘긴 요청은 caddy에 모두 같은 주소로 보여, 로그인 지연은 사실상 이메일별입니다(AWS 터널과 같음, 사용자 1명).
- **병행 중 외부 호출이 두 배**: Vultr 수집기도 외부 출처를 부릅니다(정기 작업은 꺼져 있어 Claude 결정 호출은 없음). 토스는 같은 앱 키로 두 곳이 토큰을 받습니다(D3에서 감수).
- **백업 객체 덮어쓰기**: 백업 IAM 사용자는 지우기 권한이 없지만 같은 키로 덮어쓰는 것은 막지 못합니다(0019와 같은 남은 위험). 파일 이름에 시각이 있어 평소에는 겹치지 않습니다.
- **신원 헤더를 믿는 전제**(결정 10): 앱이 루프백(caddy `127.0.0.1:8201`·백엔드 `127.0.0.1`)에만 열려 Serve를 거치지 않고는 닿지 않아야 합니다 — 포트를 공개로
  (2026-11-06 [ADR 0026](0026-polite-fetch-layers.md): 제3자 스크립트를 실행하는 브라우저 컨테이너가 더해졌습니다. 그 컨테이너는 기본 망에 붙지 않아 caddy·백엔드에
  이름으로 닿지 못하고, 브라우저가 보내는 요청은 전역 주소가 아닌 목적지면 막습니다 — CI가 망 구성을 봅니다.)
  바꾸면 누구나 헤더를 붙여 운영자가 됩니다(CI가 포트를 봄). 서버 안의 다른 프로세스는 헤더를 붙여 루프백으로 부를 수 있습니다(같은 서버 권한이면 `.env`를 읽을 수
  있다고 보고 받아들임 — ADR 0016과 같은 판단). 이 자격은 운영자 기기의 네트워크가 붙이므로 운영자 브라우저에서 연 다른 사이트의 요청에도 붙습니다 — 허용 출처가
  명시 목록이어야 하는 이유입니다(2026-11-03 07:30~11-04 배포 전에는 `http://*:8201`이 남아 있었음, QA-171). tailnet에 다른 사용자를 들이면 그 사용자는 로그인 화면이고, 기기를 잃으면 Tailscale 관리 화면에서 기기를 지웁니다.
- **비상용 22**: PC 공인 IP가 바뀌면 막힙니다 — Tailscale이 살아 있으면 상관없고, 둘 다 막히면 Vultr 콘솔(웹 콘솔)로 들어갑니다. WSL에서 Tailscale SSH가
  계속 되면 22를 닫을지 정합니다(명세 §2).

## 개정 — 2026-11-12 (서버는 Tailscale DNS를 쓰지 않음, QA-415)

- **무엇이 있었나**: 자동 보안 업데이트가 커널 6.8.0-149를 설치한 뒤 운영자가 서버를 두 번 재부팅했습니다(19:53·20:34 KST). 재부팅 뒤 tailscaled가 이 이미지의
  DNS 관리 방식을 `openresolv`로 잘못 보고(실제 `resolvconf`는 systemd-resolved의 `resolvectl` 심) 상위 DNS를 잃어, `/etc/resolv.conf`의 `100.100.100.100`이 모든
  조회에 SERVFAIL을 돌려줬습니다. 서버와 컨테이너의 외부 조회(텔레그램·S3·Claude·수집 출처)가 약 1시간 모두 실패했습니다(수집 75회 '결과 없음' — 직전 저장본은 유지,
  S3 백업 한 번 실패). 11-02 부팅 때는 같은 설정이 동작했으므로 부팅 순서에 따라 나타나는 문제로 봅니다(원인은 tailscaled 로그의 모드 판정까지만 확인).
- **결정**: 서버는 Tailscale DNS를 쓰지 않습니다(`--accept-dns=false`). 서버는 tailnet 이름을 조회할 일이 없고, 화면 주소의 MagicDNS·HTTPS 인증서는 관리 콘솔 설정이라
  서버의 이 값과 무관합니다. `/etc/resolv.conf`는 Tailscale 이전 설정(Vultr DNS — Tailscale이 남긴 `/etc/resolv.pre-tailscale-backup.conf`)으로 둡니다.
  `scripts/vultr/tailscale-up.sh`가 등록·재설정 때 이 값을 넣고, 이미 Tailscale 리졸버로 바뀌어 있으면 백업으로 되돌리며(링크는 건드리지 않음, 바꾼 파일은 남김),
  끝에 이름 조회를 확인해 실패하면 0이 아닌 값으로 끝납니다.
- **운영 서버에 한 것**(2026-11-12 20:4x KST, 사용자 승인): `tailscale set --accept-dns=false`, `/etc/resolv.conf`를 백업으로 되돌림(고장 난 파일은
  `/etc/resolv.conf.tailscale-broken-20261112`), 앱 컨테이너 다섯 재시작(postgres 제외). 같은 날 Docker 29.9.3·compose 5.7.1·tailscale 1.104.6으로 올렸습니다
  (Ubuntu 보안 저장소 밖이라 자동 업데이트 대상이 아님 — Tailscale은 비상용 22로 들어가 올림). 위 '이유'의 1.104.4는 그때의 판입니다.
- **남은 위험**: 자동 업데이트는 커널을 설치만 하고 재부팅하지 않습니다(`Automatic-Reboot` 꺼짐 — 매매 시각을 피해 사람이 재부팅). 재부팅 뒤에는
  `getent hosts api.telegram.org`로 이름 조회를 확인합니다(DEVELOPMENT §7 '재부팅 뒤 확인').
- **Livepatch**(같은 날 22:0x KST, 사용자 결정 — 긴급 커널 패치는 재부팅 없이, 나머지는 매매 시각을 피해 사람이 재부팅): 서버를 Ubuntu Pro 무료 개인 구독에
  연결했습니다. 토큰을 쓰지 않는 웹 코드 연결(`sudo pro attach` → 나온 코드를 `https://ubuntu.com/pro/attach`에 입력)이라 토큰은 서버·저장소·`.env` 어디에도 없습니다.
  기본 서비스 Livepatch·ESM Infra·ESM Apps가 켜졌고, 자동 보안 업데이트는 이미 ESM 저장소를 허용 목록에 두고 있어 그대로 설치합니다(11-12 손으로 한 번 돌려 ESM 두 건 설치 확인).
  Livepatch는 지금 커널을 `supported`로 보고 `upgradeRequiredDate` 2027-11-23을 줍니다 — 그 전에 새 커널로 재부팅해야 Livepatch가 이어지고, 모든 커널 수정이 Livepatch로
  오지는 않으므로 `/var/run/reboot-required`가 생기면 여전히 시각을 골라 재부팅합니다. 무료 개인 구독은 Ubuntu Pro 소개 페이지에 '물리 머신 5대', 요금 페이지에 '머신 5대'로 적혀 있어
  VM(이 서버)이 범위에 드는지 문구가 엇갈립니다 — 개인·비상업 용도로 판단해 연결했습니다(남은 위험).
- **재부팅 필요 알림**(같은 날, 사용자 결정 — 재부팅은 사람이, 시스템은 알리기만): `scripts/vultr/reboot-check.sh`를 매일 16:10 KST cron으로 돌려
  `/var/run/reboot-required`(패키지 목록)와 Livepatch 상태(지원 안 됨·점검/적용 실패·지원 기한 30일 안 또는 지남·마지막 점검 48시간 넘음·읽지 못함)를 보고,
  걸리면 운영 텔레그램 봇으로 한 통 보냅니다(같은 KST 날짜에 같은 글은 한 번, 보내기에 실패하면 다음 실행에 다시). 권장 재부팅 시각 16:00~22:00 KST는 한국 장·한국 결정
  (22:30)·미국 장(23:30)을 피한 창입니다. 같은 판정을 `deploy.sh` 끝 요약과 서버의 `make status`가 한 줄로 찍습니다(PC에서는 찍지 않음 — Livepatch가 없음).
  자동 재부팅(`Automatic-Reboot`)은 매매 시각과 겹칠 수 있어 두지 않습니다.
- **운영 알림의 '실행' 줄**(2026-11-13, 사용자 요청 — 알림만 보고 무엇을 할지 알 수 있게): 운영 봇으로 가는 세 알림(재부팅·Livepatch 점검, S3 백업 실패,
  정보 수집 끊김·회복 — ADR 0035 결정 7)이 사유 뒤에 할 일을 적습니다. 사용자는 명령을 직접 치지 않는 날이 많아, 서버에서 칠 명령과 함께 Claude Code에 맡길 말을 끝에 둡니다.
  같은 날 16:10 첫 알림에 섞인 'Livepatch 상태를 읽지 못함'은 그 한 번만 실패했고(원인 미확인 — 오류를 버렸음) 바로 뒤에는 늘 읽혀, 세 번까지 다시 묻고 마지막 오류의
  첫 줄을 남기게 했습니다(QA-417).
- **Livepatch 상태는 sudo로 읽음**(2026-11-20, QA-417 후속): 그 뒤에도 cron에서는 11-13~18 매일 '읽지 못함'(`… is not a snap cgroup for tag
  snap.canonical-livepatch.canonical-livepatch`)이었고, '바로 뒤에는 읽혔다'는 것은 ssh 세션에서 본 것이었습니다. snap은 실행될 때 자기 프로세스를
  systemd의 추적용 scope로 옮기는데, root가 아니면 사용자 세션 버스로 하고 cron에는 그 버스가 없습니다(linger 꺼짐 — ssh 세션이 떠 있는 동안만 있음).
  서버에서 systemd 단위(ubuntu)로 버스를 없는 경로로 가리키면 같은 오류가 나고, 같은 자리의 root·`sudo -n`으로는 읽혀, 점검 스크립트가 root가 아니면
  `sudo -n`으로 읽게 했습니다. linger를 켜 사용자 관리자를 늘 띄우는 길은 서버 설정이 늘어 고르지 않았습니다. 판정 규칙은 그대로입니다.

## 개정 — 2026-11-21 (호스트 패키지 올림·재부팅, Git은 관리자 PPA)

- **무엇을 했나**(2026-11-21 토요일 18:26~18:45 KST, 사용자 요청 — 보호나라 공지 2026-10-29~11-20 대조 뒤): 서버에 올릴 수 있는 패키지 33개가 쌓여 있었습니다
  (모두 Ubuntu 보안 저장소 밖 — `noble-updates`의 커널·systemd·snapd와 Docker·Tailscale 저장소 — 이라 자동 보안 업데이트가 설치하지 않은 것).
  `apt-get -y --with-new-pkgs upgrade`를 `systemd-run` 단위로 돌려 33개를 올리고(새로 설치 7, 남은 것 0) 18:37쯤 재부팅했습니다:
  커널 6.8.0-149 → 6.8.0-151, Docker 29.9.3 → 29.10.0, containerd.io 2.4.2-4, Tailscale 1.104.6 → 1.104.7, systemd 255.4-1ubuntu8.19.
  토요일 저녁이라 한국·미국 장과 결정 시각 밖이고 권장 재부팅 창(16:00~22:00 KST) 안입니다. 실제 매매는 켜져(KR LIVE) 있었고 재부팅 전후로 그대로입니다.
- **확인**(DEVELOPMENT §7 '재부팅 뒤 확인'): `getent hosts api.telegram.org` 조회됨·`/etc/resolv.conf`는 Tailscale 리졸버가 아님(11-12 개정의 설정이 재부팅을 넘겨 유지됨 —
  `tailscale-up.sh`를 다시 돌리지 않음), 컨테이너 여섯 모두 건강, 재부팅 뒤 백엔드 ERROR 0건, `reboot-check.sh --summary` '재부팅 필요 없음 · Livepatch 정상'
  (`upgradeRequiredDate` 2027-11-23 → 2027-12-11), `inventory.sh`로 `/security` 화면의 버전 목록을 다시 올림. 컨테이너는 두 번 다시 떴습니다(Docker 패키지가 오를 때와 재부팅 때).
  Tailscale은 `systemd-run` 단위 안에서 올라 SSH가 끊겨도 작업이 이어졌고, 비상용 22는 쓰지 않았습니다(시작 전에 접속되는지만 확인).
  배포는 하지 않았습니다 — 같은 날 15:51 배포본(main@4778b482)이 그대로 돌고, 그 배포가 `--pull`로 받은 백엔드 기반 이미지가 이미 OpenJDK 2026-11 공지의 고친 판입니다.
- **Git은 관리자 PPA로**(같은 날 18:4x KST, 사용자 결정): 보호나라 2026-11 Git 공지(참고 링크 GHSA-vp2w-7xxj-jvxr · CVE-2026-105437, 고친 판 2.56.1 등)에 대해 Ubuntu는 아직 패키지를 내지 않았습니다
  (Ubuntu 보안 추적에서 CVE-2026-105437의 noble 상태 'needs-triage', 11-21 확인). 서버는 이 저장소만 GitHub에서 받으므로 공지의 조건(공격자가 만든 저장소를 받음)에 걸릴 일은 거의 없지만,
  기다리지 않고 Git 관리자 PPA(`ppa:git-core/ppa`)를 더해 2.43.0 → 2.56.1로 올렸습니다. 올린 뒤 `git fetch origin`·`git status`가 그대로 됩니다.
- **남은 위험**: PPA는 자동 보안 업데이트의 허용 목록(Ubuntu·ESM 저장소)에 없어 Git은 이제 Docker·Tailscale처럼 손으로 올립니다(DEVELOPMENT §7 '재부팅 뒤 확인'의 명령).
  Ubuntu가 나중에 2.43 줄의 고친 패키지를 내도 PPA 판이 더 높아 그쪽으로 돌아가지 않습니다 — 되돌리려면 PPA 목록 파일(`/etc/apt/sources.list.d/git-core-ubuntu-ppa-noble.sources`)을 지우고
  `apt-get install git=<Ubuntu 판> git-man=<Ubuntu 판>`. `noble-updates`의 패키지도 보안 저장소로 오지 않는 한 자동으로 오르지 않으므로(커널은 보안 저장소에 3시간 ~ 8일 늦게 옴 — 2026-12-25에 확인, [ADR 0053](0053-weekly-server-maintenance.md) 끝), `/security` 화면이나
  `apt list --upgradable`에 쌓이면 이번처럼 창 안에서 손으로 올립니다. 이번에 쓰이지 않게 된 옛 커널 묶음은 지우지 않았습니다(`apt autoremove`는 돌리지 않음).

## 덧붙임 — 2026-11-27 (빌드 캐시 상한과 디스크 알림)

- **문제**: 디스크 120 GB 가운데 77%를 쓰고 있었고 그 가운데 Docker 빌드 캐시가 61 GB였습니다(2026-11-27). 배포 끝 정리가 일주일 넘은 캐시만 지워,
  하루에도 여러 번 배포하면 일주일 안의 캐시가 쌓였습니다. 사용률을 보는 자리는 배포 끝 요약 한 줄뿐이고 문턱도 알림도 없었습니다. 정리 두 줄은
  `set -e` 아래에 `||` 없이 있어, 정리가 실패하면 컨테이너는 새로 떴는데 배포가 실패로 끝났습니다(QA-1034).
- **결정**(사용자 승인 2026-11-27, [품질 개선 계획](../improve/2026-11-27-quality-plan.md) §4·D-7·D-8): 배포 끝 정리를 크기 상한으로 바꿉니다
  (`docker builder prune -f --max-used-space`, `BUILD_CACHE_MAX` 기본 15GB — 실패하면 나이 기준으로 물러남, 정리 실패는 '경고:'만).
  `scripts/vultr/disk-check.sh`가 디스크·inode 사용률 80%(경고)·90%(위험)에서 운영 봇으로 하루 한 번 알리고, 새 cron 줄 없이 매일 16:10 KST의
  `reboot-check.sh` cron 길에서 부릅니다. 같은 한 줄을 `make status`와 배포 끝 요약이 씁니다. 절차는 DEVELOPMENT §7 '디스크'.
- **버린 것**: dockerd 설정의 캐시 상한(재시작이 컨테이너를 모두 다시 띄움), `docker system prune`류(볼륨이 걸림), 새 cron 줄(crontab을 손으로 고쳐야 함).
- **남은 위험**: 알림은 reboot-check cron에 얹혀 그 cron이 빠지면 함께 빠집니다(`make status`·배포 끝 요약의 한 줄은 남음). 서버 Docker가
  `--max-used-space`를 받는지는 서버에서 확인하지 않았습니다(로컬 29.9.3의 도움말로만). 이미 쌓인 캐시를 한 번 치우는 것은 이 변경에 들어 있지 않습니다 —
  이 판의 첫 배포가 끝에서 한꺼번에 지우게 되므로, 그 전에 배포가 돌지 않는 때에 손으로 먼저 치웁니다(계획 §4 (다), 사용자 승인 뒤).

## 덧붙임 — 2026-11-27 (백업 복원 자동 확인)

- **문제**: 덤프는 날마다 S3에 올라가지만 그 덤프가 실제로 복원되는지 보는 절차가 없었습니다. 있던 것은 컷오버 날 손으로 한 번 견준 기록과 합성 DB로 도는
  시험뿐이고, 2026-11-10에는 버킷이 지워져 옛 덤프를 잃었습니다.
- **결정**(사용자 승인 2026-11-27, [품질 개선 계획](../improve/2026-11-27-quality-plan.md) §3·D-4·D-5): `scripts/vultr/restore-check.sh`가 주 1회(토 09:30 KST)
  `backups/.last-s3-ok`의 S3 객체를 받아 운영과 떨어진 일회용 postgres 컨테이너(망 없음·포트 게시 없음·768MB·CPU 1, 운영과 같은 이미지)에 적재하고,
  끝 표시·꼭 있어야 하는 표·스키마 번호·주요 표 행 수·최근 자료 시각·실제 계좌 표 13개의 읽힘을 봅니다. 정상이면 알리지 않고 `backups/.last-restore-ok`만,
  실패하면 사유 코드만 운영 봇으로 보냅니다. `make status`와 배포 끝 요약이 마지막 확인의 나이를 찍습니다(9일 넘거나 없으면 경고). 절차와 사유 코드는
  DEVELOPMENT §7 '백업 복원 확인'.
- **버린 것**: 운영 postgres 컨테이너 안의 다른 DB(운영 볼륨에 쓰고 512MB 상한·공유 버퍼·WAL을 운영과 나눠 써, 적재 중 메모리가 모자라면 운영 postgres가
  죽을 수 있음 — 추정), `db-restore.sh` 변경, 복원본에 앱을 붙여 보는 연습, 덤프 형식 변경.
- **남은 위험**: 보는 것은 '읽히고 최근 자료가 있음'까지입니다. 서버(4 GB)에서의 적재 시간과 여유 메모리 1 GB 조건이 평소에 채워지는지는 서버에서 확인하지
  않았습니다(PC에서 548 MB 덤프 적재 31초). cron 줄은 손으로 등록합니다 — 빠지면 `make status`·배포 끝 요약의 경고로만 보입니다. 버킷 자체의 삭제는
  막지 못합니다(D-6 — 버킷 버전 관리와 삭제 거부 정책은 AWS 설정, 따로).

## 덧붙임 — 2026-11-28 (주간 자동 유지보수 — [ADR 0053](0053-weekly-server-maintenance.md))

- Docker·Git(PPA)·Tailscale은 이제 손으로가 아니라 토요일 17:30 KST의 `scripts/vultr/maintenance.sh`(cron)가 올립니다 — 백업 → Docker·Git 보류만 올림 → 이미지를 다시 빌드(코드는 받지 않음,
  이미지 안 OS 패키지 층도 그날 새로) → Tailscale을 따로 올리고 확인 넷(어긋나면 이 문서 개정 2026-11-12의 복구를 한 번) → 필요할 때만 재부팅 → 확인 → 운영 봇 한 통.
  위 '남은 위험'의 손으로 올리는 일은 그 사이에 급히 올릴 때만 합니다. `noble-updates`처럼 자동 업데이트 밖의 그 밖의 보류는 여전히 올리지 않고 보고에 이름만 적습니다.
  (2026-12-25부터 커널은 토요일에 함께 올립니다 — ADR 0053 덧붙임)

## 덧붙임 — 2026-12-24 (손으로 하는 재부팅의 권장 창 끝: 22:00 → 21:00 KST)

- 미국 정기 결정이 개장 45분 전으로 옮겨져(ADR 0039) 겨울 22:45, 서머타임에는 21:45 KST에 돕니다. 창의 끝이 22:00이면 서머타임에 결정과 겹칩니다. 끝을 한 해 내내 21:00으로 둡니다.
  위 본문의 16:00~22:00은 그때의 기록입니다. 알림 글(`reboot-check.sh`·`disk-check.sh`)과 DEVELOPMENT·CONFIGURATION을 함께 고쳤습니다.

## 덧붙임 — 2026-12-24 (백업 버킷 보호 — 버전 관리와 버킷 삭제 거부)

- 2026-11-10에 버킷이 통째로 지워져 그 전 덤프를 잃었습니다. 사용자 승인으로 버킷에 두 가지를 켰습니다: 버전 관리(`Enabled`)와, 누구든(관리자도) `s3:DeleteBucket`을 거부하는 버킷 정책 한 줄.
  수명주기 두 규칙·공개 차단·백업 스크립트·IAM 사용자는 그대로입니다. 정말 버킷을 지우려면 정책을 먼저 떼야 합니다.
- 되살리기: 지운 파일은 삭제 표시만 붙습니다. `aws s3api list-object-versions --prefix db/vultr/`로 찾아 삭제 표시를 지우면 돌아옵니다.
- **남은 것**: `db/`의 60일 만료도 이제 삭제 표시만 붙이고 옛 판을 남깁니다. 옛 판을 지우는 규칙(`NoncurrentVersionExpiration`)은 아직 없어, 첫 만료(2027-01-09 무렵)부터 용량이 계속 늡니다. 며칠 뒤에 지울지는 사용자 결정입니다. (2026-12-25에 30일로 정함 — 아래)
- 버전 관리는 켠 뒤로는 끌 수 없고 멈추기(`Suspended`)만 됩니다.

## 덧붙임 — 2026-12-25 (백업의 옛 판은 30일 뒤 지움)

- 사용자가 결정을 맡겨 30일로 정했습니다. 수명주기에 규칙 하나를 더했습니다: `expire-db-noncurrent-30d` — `db/`만, 옛 판이 된 지 30일이 지나면 지움(`NoncurrentVersionExpiration`).
  있던 두 규칙(`expire-db-60d`·`abort-incomplete-7d`)과 버전 관리, 버킷 삭제 거부는 그대로인 것을 다시 읽어 확인했습니다. `archive/`에는 걸리지 않습니다.
- 덤프 하나의 일생: 올린 지 60일에 삭제 표시가 붙어 옛 판이 되고, 30일 더 있다가 완전히 지워집니다. 실수로 지운 파일도 30일 안이면 위의 되살리기로 돌아옵니다.
  넣은 때에 옛 판과 삭제 표시는 하나도 없었습니다. 처음 완전히 지워지는 것은 2027-02-08 무렵이고, 그 전에는 규칙을 바꾸거나 지워도 잃는 것이 없습니다.
- 혼자 남은 삭제 표시를 지우는 규칙(`ExpiredObjectDeleteMarker`)은 따로 두지 않습니다. S3 문서에 따르면 `Days` 만료 규칙이 그것도 치우며, 한 규칙에 둘을 함께 적을 수 없습니다.
- 용량: 지금은 덤프 66개, 40.6 GB입니다. 옛 판 30일치가 더해지면 60일치만 둘 때의 약 1.5배에서 멈춥니다. 규칙이 없으면 계속 늘었습니다.
- 되돌리기: 이 규칙만 빼고 나머지 둘을 그대로 다시 넣습니다. 수명주기 저장(`PutBucketLifecycleConfiguration`)은 전체를 덮어쓰므로 지금 규칙을 먼저 읽어 함께 보내야 합니다.
