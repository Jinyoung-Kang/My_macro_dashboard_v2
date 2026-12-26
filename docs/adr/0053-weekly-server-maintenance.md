# 0053. 서버 주간 자동 유지보수: 토요일 17:30 KST에 백업 → Docker·Git → 이미지(코드는 받지 않음) → Tailscale(따로, 복구 한 번) → 필요할 때만 재부팅 → 확인 → 운영 봇 한 통

- 상태: 채택 (2026-11-28, 사용자 결정 — "권장안대로 계획을 세우라", 결정 2 'Tailscale도 자동으로 올림'은 같은 날 사용자 지시로 '제외'에서 바꿈, 구현 전 결정 1~7과
  코드를 보고 보탠 넷(이미지 패키지 층 넷 모두·ubuntu crontab + `sudo -n`·`@reboot` 이어 하기·가드 파일 분리)을 사용자가 승인). 단계 2(앱 의존성 — 결정 6)는 따로 승인받아 진행한다.
- 함께 보는 결정: [ADR 0023](0023-vultr-deployment.md)(Vultr 서버·Tailscale·개정 2026-11-12 재부팅 뒤 DNS 장애 QA-415·`reboot-check.sh`), [ADR 0028](0028-real-trade-mirror.md)·
  [ADR 0033](0033-real-isa-open-offset-and-stops.md)(실제 매매 가드 — 거래 창), [ADR 0046](0046-security-notices.md)(버전 목록 — 보고·로그에 버전을 넣지 않는 규칙),
  [ADR 0026](0026-polite-fetch-layers.md)(브라우저 이미지의 Chrome 주기 값 `CHROME_REFRESH` — QA-1004, 같은 방식).
- 지키는 방법(시험): `collector/tests/test_maintenance_script.py`(가드·잠금·판 대조에 걸리면 아무것도 바꾸지 않음 — 우회 값 무시, 단계가 실패하면 뒤 단계를 건너뛰고 멈춘 곳·할 일을 알림,
  `--dry-run`은 파일·`.git`·syslog·알림 쓰기 0, Tailscale은 Docker·Git·이미지 뒤·재부팅 앞에 따로, 어긋나면 진짜 `tailscale-up.sh`로 복구 한 번 — 그래도 어긋나면 재부팅하지 않음,
  재부팅 뒤 이어 하기와 표시가 없거나 오래된 재부팅, 보고·syslog에 버전 문자열·비밀값 없음, 보내지 못한 보고를 다음 실행·`reboot-check.sh`가 다시 보냄, root·서버 아님·모르는 인자),
  `collector/tests/test_vultr_scripts.py`(`deploy.sh --no-fetch`가 받지도 병합하지도 않음, 고친 파일·main 아님에 멈춤, 잠금, 끝까지 배포한 기록은 성공한 배포만, `OS_PKG_REFRESH`를 네 빌드에,
  가드 파일만 바뀌어도 새 판으로 다시 돎), `collector/tests/test_container_images.py`(네 Dockerfile의 OS 패키지 층이 `OS_PKG_REFRESH`를 참조하고 USER 앞, 수집기·브라우저는 pip·Chrome 층 뒤).

## 배경

2026-11-28에 서버 설정을 읽어 층마다 보안 업데이트가 어떻게 들어오는지 봤다.

| 층 | 그때 | 근거 |
|---|---|---|
| Ubuntu 패키지(보안·ESM) | 이미 자동(매일) | `50unattended-upgrades`의 허용 출처가 배포판·`-security`·ESM 둘 |
| 커널 적용(재부팅) | 사람이 함. 16:10 KST 알림만 | `Automatic-Reboot` 없음, `reboot-check.sh` |
| Docker·Compose·Tailscale·Git | 사람이 함 | 출처 `o=Docker`·`o=Tailscale`·`o=LP-PPA-git-core`가 허용 출처에 없음 |
| 컨테이너 이미지 | 배포할 때만 `--pull` | 배포가 없으면 이미지 안 패치가 쌓이지 않음. `apk upgrade` 층은 베이스 digest가 같으면 캐시된 채(QA-263의 남은 한계) |
| 앱 의존성 | 사람이 함. CI 점검은 push 때만 | `ci.yml`에 일정 없음, `dependabot.yml` 없음, Maven 점검 없음 |

같은 날 Docker의 보안 수정 두 건이 나흘 동안 적용되지 않은 채 있었다(보호나라 공지에도 `/security` 화면에도 잡히지 않음). 손으로 한 순서(백업 → Docker 올림 → 재부팅 → 확인)는
컨테이너 여섯이 24초 안에 건강해지고 재부팅이 36초 만에 돌아오는 짧은 일이었다. 보호나라 공지는 이 스택의 일부만 다루고 늦게 올라와 업데이트의 계기로 쓰지 않는다 — 업데이트는 출처별로
주기적으로 돌리고, `/security` 화면은 빠진 것이 없는지 대조하는 데 둔다.

## 결정

1. **시각은 토요일 17:30 KST(08:30 UTC) 한 번.** 한국·미국 장이 모두 닫혀 있고 실제 매매 창 밖이다. 다른 cron(백업 08:00·일 23:00, 재부팅 점검 16:10, 버전 목록 16:20·07:20,
   복원 확인 토 09:30)과 겹치지 않고, 월요일 08:45 전에 일요일 하루가 남는다. cron 줄은 ubuntu 사용자의 crontab에 둘 —
   `30 8 * * 6 …/maintenance.sh`와 재부팅 뒤 이어 하기 `@reboot …/maintenance.sh --after-reboot`.
2. **Tailscale도 자동으로 올린다**(사용자 지시 — 처음 계획은 '제외, 보고만'). 접속 통로 자체이고 2026-11-12에 재부팅 뒤 DNS 장애가 있었으므로:
   - 다른 패키지·이미지를 다 올린 **뒤**, 재부팅 **앞**에 따로 올린다(어긋나도 나머지는 끝나 있고, 어긋난 채로 재부팅하지 않는다).
   - 올린 뒤(올릴 것이 없어도) 넷을 본다: `tailscaled` 동작, tailnet 연결 `Running`, `tailscale serve`의 `https:443 → 127.0.0.1:8201` 줄, 이름 조회(`getent hosts api.telegram.org`와
     `/etc/resolv.conf`가 Tailscale 리졸버 `100.100.100.100`이 아님).
   - 어긋나면 문서의 복구(`sudo bash scripts/vultr/tailscale-up.sh` — 이미 tailnet에 있으면 키를 읽지 않음, stdin은 `/dev/null` — + 앱 컨테이너 다섯 재시작)를 **한 번만** 하고
     다시 본다. 그래도 어긋나면 멈추고 알린다(재부팅하지 않음). 재부팅 뒤 이름 조회·Tailscale이 어긋났을 때도 같은 복구를 한 번만 한다. 한 번을 허용하는 까닭: 이름 조회가 깨지면
     실패 알림조차 나가지 못한다.
   - 덧붙임(2026-12-23, QA-1139): 올림 자체가 실패하면 확인 넷이 맞아도(옛 프로그램이 계속 돎) 확인과 복구 한 번까지만 하고 멈춘다 — 재부팅하지 않는다.
   - 덧붙임(2026-12-24, QA-1144): 지난 올림이 설정 단계에서 멈춘 채면(꾸러미 상태가 `half-configured` 등 — 새 판은 이미 풀려 있어 보류 목록에 나오지 않음) 올릴 것이 없어도 멈춘다. Docker·Git은 2단계에서, Tailscale은 4단계의 확인과 복구 뒤에.
   - 그 밖의 방법(로그아웃·재가입·키 사용·방화벽 변경)으로 스스로 고치지 않는다.
3. **코드는 새로 받지 않는다.** `deploy.sh`는 `origin/main`을 받아, 그대로 부르면 main에는 있지만 날짜를 정해 배포하기로 한 변경(모의 매매 조건의 첫 효과일)이 토요일에 저절로 나간다.
   `deploy.sh --no-fetch`(받기·병합·새 판으로 다시 돌기를 건너뜀 — 가드·빌드·배포 전 덤프·기동·스키마·정리는 그대로)만 쓴다. 나아가 서버 폴더의 판이 **마지막으로 끝까지 배포한 판**
   (`deploy.sh`가 성공한 끝에 남기는 `backups/.last-deploy-ok`)과 다르면 아무것도 하지 않고 알린다 — 빌드 실패나 기동 직전 가드로 멈춘 배포는 서버 폴더만 새 main이라, 다시 빌드하면 그 판이
   토요일에 뜨기 때문이다(사람이 `deploy.sh`를 끝까지 돌리면 풀림).
4. **재부팅은 필요 표시가 있을 때만**: `/var/run/reboot-required`가 있거나 `needrestart -b`가 새 커널 대기(`NEEDRESTART-KSTA` 2·3) 또는 재시작이 필요한 서비스(`NEEDRESTART-SVC`)를
   말할 때. 매주 무조건 재부팅하지 않는다. 재부팅 전에 표시 파일(`backups/.maintenance-reboot` — 시각·출력 파일·그때까지의 보고 줄)을 남기고, 부팅 뒤 `@reboot` cron이 6·7단계를
   마저 한다(표시가 2시간보다 오래됐으면 지우고 아무것도 하지 않음 — 손으로 한 재부팅에서 잘못 돌지 않게). Docker·Git·Tailscale을 올릴 때 needrestart는 목록만(`NEEDRESTART_MODE=l`) —
   재시작을 정하는 것은 이 스크립트다.
5. **실패하면 그 단계에서 멈추고 알린다.** 자동으로 되돌리거나 재시도하며 밀어붙이지 않는다(예외는 결정 2의 복구 한 번). 알림에 멈춘 단계와 사람이 할 일('실행:')을 적는다.
   알림을 보내지 못했으면 `backups/.maintenance-unsent`(소유자만)에 남겨 다음 실행의 보고에 붙여 보내고, 매일 16:10 KST의 `reboot-check.sh`(cron 길)도 다시 보낸다.
   단계 0 점검(잠금·도는 복원 확인·S3 백업·판 대조·`sudo -n`·실제 매매 가드) 가운데 하나라도 걸리면 아무것도 바꾸지 않고 '건너뜀'으로 알린다. 실제 매매 가드는 `deploy.sh`와 같은 함수
   (`scripts/vultr/realtrade-guard.sh`로 옮김 — 같은 판정, 같은 문구)이고, `REALTRADE_DEPLOY_OK` 같은 우회 값은 지우고 시작한다. 디스크를 바꾸는 단계(Docker·Git, Tailscale 복구, 재부팅)
   앞에서 다시 본다(이미지 단계는 `deploy.sh`가 빌드 전·기동 직전에 봄). 잠금은 `deploy.sh`와 같은 `backups/.deploy.lock` — 유지보수가 쥔 채 `deploy.sh`를 부르고(`DEPLOY_LOCK_HELD`),
   손으로 한 배포와 겹치지 않는다.
6. **앱 의존성은 Dependabot 보안 업데이트 + 주간 CI 점검**(버전 업데이트 PR은 켜지 않음 — PR이 쌓이지 않게). 단계 2로 따로 승인받아 넣는다(이 문서는 그때 덧붙인다).
7. **보고·syslog에 실제 버전 문자열을 넣지 않는다**(ADR 0046과 같은 규칙 — 패키지 이름·건수·단계 결과만, 판은 `/security` 버전 목록). `reboot-check.sh --summary`의 한 줄에는 커널 판이
   들어 있어 보고에는 결과(통과·경고)만 넣는다. 자세한 출력(apt·docker 빌드 — 판이 찍힘)은 서버의 `backups/maintenance/<UTC 시각>.log`(소유자만, 최근 12개)에만 둔다.
   텔레그램 값은 서버 `.env`에서 읽고 curl 설정(stdin)으로만 넘긴다(`notify-common.sh`).

덧붙여 정한 것(구현):

- **이미지 안 OS 패키지 층을 주마다 새로**: 네 Dockerfile이 `ARG OS_PKG_REFRESH`를 참조하는 올림 층을 둔다(2026-12-16부터 caddy까지 다섯 — 아래 그날 기록. backend·frontend `apk upgrade`, collector·browser `apt-get upgrade` —
  pip·Chrome 층 뒤라 의존성과 Chrome은 다시 받지 않음). `deploy.sh`가 기본 ISO 주를 넘기고(`CHROME_REFRESH`와 같은 방식), 유지보수는 그날 날짜를 넘겨 토요일마다 새로 만든다.
  값이 비면(로컬·CI) 캐시 그대로다. 2026-11-28 이 PC에서 backend·frontend·collector를 빌드했고, 값만 바꾸면 collector의 pip 층은 캐시를 쓰는 것을 봤다(browser는 CI가 빌드).
- **실행 계정**: ubuntu 사용자(docker 그룹 — `.env`·`backups/`의 소유자)로 돌고 apt·`tailscale-up.sh`·재부팅만 `sudo -n`(bootstrap이 만든 비밀번호 없는 sudo). root로 부르면 멈춘다
  (파일 소유자가 바뀜). 손으로 실제 실행할 때는 Tailscale을 올리는 동안 SSH가 끊겨도 끝까지 돌도록
  `sudo systemd-run --uid=ubuntu --gid=ubuntu --setenv=HOME=/home/ubuntu --unit=my-macro-maintenance-manual bash …/maintenance.sh`.
- **`--dry-run`**: 쓰기·syslog·알림 없이 점검 결과(걸린 까닭 모두)·올릴 Docker·Git·Tailscale 보류·재부팅 필요 여부·남은 보류 이름만 찍는다(apt 목록은 마지막으로 받은 것 —
  `apt-get update`도 하지 않음, `git status`는 색인을 고쳐 쓰지 않게).
- 기동(재부팅이면 부팅) 뒤 5분의 `ERROR` 줄 수는 실패 조건이 아니라 참고로 보고한다 — 정상 운영에도 수집 실패 줄이 있고, 재부팅 중 정상 종료 과정의 줄(`cannot schedule new futures
  after shutdown`)은 부팅 시각 앞이라 빠진다.

## 버린 대안

- **unattended-upgrades의 허용 출처에 Docker를 넣기**: 자동 업데이트가 15:58 KST에 돈 기록이 있다 — 한국 장 끝 무렵 컨테이너가 모두 재시작된다.
- **매주 무조건 재부팅**: 필요 없는 재부팅이 실제 매매 서버의 위험만 늘린다.
- **`deploy.sh`를 그대로 부르기**: 날짜를 정해 배포하기로 한 main의 변경이 토요일에 나간다(결정 3).
- **Tailscale을 자동에서 빼고 보고만**: 처음 계획이었으나 사용자 지시로 포함(결정 2의 안전장치를 둠).
- **가드를 유지보수에 다시 짜기**: 판정이 두 곳에 생겨 어긋날 수 있다 — `deploy.sh`에서 함수 파일로 옮겨 같이 쓴다.

## 결과와 남는 위험

- 실제 매매가 이 서버에서 돈다. 무인 업데이트가 잘못되면 월요일 08:45 전에 알아채고 고쳐야 한다 — 토요일 17:30이면 일요일 하루가 남는다.
- Docker 올림이 실패하면 컨테이너가 내려간 채 남을 수 있다. 멈춘 단계와 할 일을 알리지만 고치는 것은 사람이다.
- Tailscale을 무인으로 올리므로 끝내 올라오지 않으면 화면·Tailscale SSH·알림이 함께 닫힐 수 있다. **토요일 18:30까지 보고가 오지 않으면 그것이 신호**이고, 비상용 22(PC IP만)로 들어가
  `journalctl -t my-macro-maintenance`와 `backups/maintenance/`를 본다.
- needrestart가 매주 같은 서비스를 '재시작 필요'로 남기면 매주 재부팅하게 된다 — 첫 실행들의 보고(재부팅 까닭에 서비스 이름이 나옴)로 보고, 그러면 결정 4를 다시 정한다.
- 확인하지 못한 것(2026-11-28): Tailscale 패키지를 올릴 때 `tailscale serve` 설정과 `accept-dns=false`가 유지되는지(첫 실제 실행에서 봄 — 어긋나면 복구 한 번이 고침),
  브라우저 이미지의 `apt-get upgrade`가 Chrome 설치가 남긴 Google 저장소까지 올리는지(그러면 Chrome도 그날 오름 — 판을 고정하지 않으므로 같은 뜻), 서버의 needrestart 판이 `-b -r l`을
  받는지(미리 보기에서 봄).

## 기록 — 2026-11-28 첫 실제 실행(사용자가 지켜봄, cron 등록 전)

- 배포 21:19 KST `main@c64ad970`(CI 6/6) 뒤 서버 `--dry-run`: 파일(`backups/`·`.git/index`)·syslog 변화 없음, 점검 넷 통과, 보류는 배포판 패키지 하나.
- 21:44 KST `sudo systemd-run --uid=ubuntu … maintenance.sh`로 손으로 한 번: 7분 27초, 단계 0~7 모두 ✓ — 올릴 Docker·Git·Tailscale 없음, 이미지는 OS 패키지 층을 그날 값으로 새로
  만들어 다시 기동(컨테이너 여섯 건강), Tailscale 확인 넷 통과(복구 안 씀), 재부팅 필요 없음, 기동 뒤 5분의 ERROR 1줄(수집기의 평소 출처 응답 줄), 운영 봇 보고 한 통(미발송 기록 없음),
  잠금 풀림, 출력 파일 소유자만(600).
- 이번 실행이 지나지 않은 길: Docker·Git·Tailscale을 실제로 올리는 길, Tailscale 복구, 재부팅과 `@reboot` 이어 하기 — 올릴 것과 재부팅 필요가 없었음. 시험(`test_maintenance_script.py`)으로만
  봤고, 처음 그 길을 지나는 토요일의 보고로 확인한다(위 '확인하지 못한 것').
- 22:14 KST(사용자 승인) 서버 ubuntu crontab에 두 줄 등록 — `30 8 * * 6 …/maintenance.sh`·`@reboot …/maintenance.sh --after-reboot`(기존 다섯 줄 그대로, 등록 전 사본
  `backups/crontab-before-maintenance-20261128.bak`). cron과 같은 최소 환경(`PATH=/usr/bin:/bin`)에서 `--dry-run`과 표시 파일 없는 `--after-reboot`(아무것도 하지 않고 0)를 확인.
  첫 자동 실행은 2026-12-05 17:30 KST — 18:30까지 보고가 없으면 비상용 22로.

## 덧붙임 — 2026-11-28 단계 2: 앱 의존성(결정 6 — 사용자 승인 "승인, 진행")

구현 전에 저장소 설정과 GitHub 공식 문서(github/docs — Dependabot 옵션·의존성 그래프 지원 생태계·일정 워크플로 알림)를 대조해 계획과 두 곳을 다르게 정했다.

- **확인한 사실**: Dependabot 알림과 보안 업데이트는 이미 켜져 있었다(공개 저장소 기본값 — 열린 알림 0, 지난 알림 2건은 npm·고침, Dependabot PR은 없었음).
  의존성 그래프가 읽는 파일은 `frontend/package-lock.json`·`backend/pom.xml`(Maven은 정적 간접 의존성까지)·`collector/requirements.txt`(pip은 직접만)·`ci.yml`이고,
  `collector/constraints.txt`·`collector/sidecar/pinned.txt`·Dockerfile은 읽지 않는다. `ci.yml`의 pip-audit·npm audit은 `continue-on-error`라 공시가 있어도 초록이었고,
  Maven 점검 `scripts/qa/dep-advisories.sh`는 늘 0으로 끝났다(QA-1043 — 아래).
- **A. `.github/dependabot.yml` — 보안 PR만**: npm(`/frontend`)·maven(`/backend`)·pip(`/collector`)·github-actions(`/`), 모두 `open-pull-requests-limit: 0`(문서: 버전 업데이트만 막고
  보안 PR은 따로 정해진 한도 10), 보안 PR은 생태계마다 하나로 묶음(`groups` — `applies-to: security-updates`), 커밋 접두어 `fix(deps)`. 보안 PR은 공시가 계기이고 기본 가지(main)로만 온다.
  docker는 넣지 않았다 — 의존성 그래프·보안 업데이트 대상이 아니라 태그 올림 PR만 생기고, 베이스 이미지는 이 문서의 주간 유지보수가 맡는다.
- **B. 주간 점검은 새 워크플로 `.github/workflows/deps-audit.yml`**(계획의 'ci.yml에 일정'과 다름): 일정(일 23:00 UTC = 월 08:00 KST)과 손으로만 돌고, push에는 돌지 않아
  'CI 6개 job'은 그대로다. `ci.yml`의 점검은 일정으로 돌려도 초록이라 알림이 가지 않고 6개 job 전체를 매주 돌리게 된다. 새 워크플로는 job 셋(pip-audit — `constraints.txt`·`sidecar/pinned.txt`,
  npm audit — 운영 의존성 high 이상, Maven — `dep-advisories.sh`)이 확인하지 않은 공시가 있거나 점검이 오류로 끝나면 빨강이고, GitHub이 cron 줄을 마지막으로 고친 사용자에게 알린다
  (공개 저장소는 60일 동안 활동이 없으면 일정이 꺼짐).
- **확인하고 보류한 공시 목록 `scripts/qa/dep-audit-ack.txt`**(구현 중 더함): 고친 Maven 점검을 실제로 돌리니 QA-264(`opentelemetry-api` 1.62.0, medium — 2026-11-05 사용자 보류)가
  나와, 그대로면 매주 빨강이 되어 알림이 뜻을 잃는다. 목록의 공시는 빨강으로 만들지 않고 실행 요약에 매주 남긴다(Maven은 '~' 줄, pip은 `--ignore-vuln`). 줄을 더하는 것은 사용자가 보류를
  정한 뒤에만, 판을 올리면 지운다. npm audit에는 거르는 길이 없어 넣지 않는다.
- **C. QA-1043**: `dep-advisories.sh`가 판정 변수를 파이프 안의 while(하위 셸)에서 바꿔 공시가 있어도 0으로 끝났고, Advisory API 실패를 '✓'로 찍었다. 고침: 공시 1 · 조회 실패 2 · 깨끗함 0
  (재현 `24b8e689` → 수정 `3486e9f3`).
- **D. Dependabot PR 처리**: 사용자가 "의존성 PR 처리해 줘"라고 하면 세션이 그 가지를 받아 시험하고(pip이면 `make constraints`로 고정 파일도 맞춤), 한국어 커밋 메시지로 다시 커밋해
  main에 fast-forward로 반영한 뒤 PR은 닫는다(Dependabot의 커밋을 그대로 올리지 않음 — 커밋 메시지 규칙). CLAUDE.md '전달 방식'.
- 지키는 시험: `collector/tests/test_ci_config.py`(Dependabot 네 생태계·한도 0·보안 묶음·docker 없음, 주간 점검의 일정·권한·job 셋·`continue-on-error` 없음),
  `collector/tests/test_dep_advisories_script.py`(끝 코드 0·1·2, 보류 목록, 목록 파일 모양).
- 확인하지 못한 것: pip 보안 PR이 `requirements.txt`만 고칠 때 `constraints.txt`와 어긋나는지(D에서 맞춤), pip-audit의 `--ignore-vuln`이 별칭(같은 공시의 다른 번호)까지 맞추는지(지금 pip 보류 줄은 없음).
- 반영 `main@63b6bf2b`(CI 6/6). 같은 날 주간 의존성 점검을 손으로 한 번(실행 46152957680): 세 job 모두 초록 — npm 0건, pip 0건, Maven 런타임 85개 가운데 공시 0 · 확인하고 보류 1(QA-264) · 조회 실패 0.
- 남는 위험(같은 날 확인): Dependabot이 고친 판으로 가는 갱신 경로를 찾지 못하면 PR 없이 실패로 끝나고 알림만 남는다 — 2026-11-01~06의 `minimatch`(eslint 경유 개발 의존성) 보안 업데이트
  여섯 번이 모두 `security_update_not_possible`이었다(그 알림은 뒤에 손으로 고쳐 닫힘). 주간 점검의 npm audit은 운영 의존성만 보므로(`--omit=dev`) 개발 의존성의 공시는 Dependabot 알림 쪽에서 본다.

## 기록 — 2026-12-02 이미지 OS 패키지 층만 손으로 다시 만듦(사용자 요청 "먼저 빌드")

- 계기: 보호나라 보안공지 72340(OpenSSL, 12-02 게시 — 3.5 계열은 3.5.10에서 고침). 백엔드 이미지의 Alpine OpenSSL이 그 주(2026-W49)의 캐시된 `apk upgrade` 층에 묶여
  한 단계 낮은 판이었고(같은 날 빌드한 화면 이미지는 고친 판), 토요일 주간 유지보수를 기다리지 않고 올리기로 했다.
- 한 것: 서버에서 `OS_PKG_REFRESH="$(date -u +%F)" bash scripts/vultr/deploy.sh --no-fetch` — 코드를 받지 않고 서버 폴더의 판(`main@77865e73`) 그대로, 2026-12-02 21:25~21:26 KST.
  창은 지금 설정으로 골랐다(미국 정기 결정 22:45·정규장 23:30 앞, 한국 정기 결정 07:00, 한국 거래 창·서버 cron 없음).
- 결과: 여섯 컨테이너 건강, 스키마 이미지 V47 · DB V47, 재시작 뒤 backend·collector·frontend·browser ERROR 0, 버전 목록 갱신(구역 7 ok). 백엔드 이미지의 OpenSSL 패키지가 고친 판으로 올랐다.
  확인으로 부른 경로: `/api/health` 1회, `/api/security/notices/72340` 1회.
- 이 길로 풀리지 않는 것(같은 공지): 화면의 Node가 내장한 OpenSSL(Node 새 판을 기다림), 수집기·브라우저 이미지의 Debian 패키지와 서버 호스트의 Ubuntu 패키지(배포판 수정을 기다림),
  caddy·postgres 공식 이미지(새 이미지를 기다림 — 다시 받았지만 그대로). JRE·caddy·Chrome은 이 라이브러리에 연결되어 있지 않고 postgres는 SSL이 꺼져 있다(12-02 `ldd`·`SHOW ssl`로 확인).
- 같은 날 보인 빈틈: Ubuntu 일반 업데이트 저장소(`-updates`)의 보류는 자동 보안 업데이트도 주간 유지보수도 올리지 않는다(12-02에 `openssl`·`libssl3t64`·`libsqlite3-0` 세 건 — 보안 수정 아님). 고칠지는 정하지 않았다.
- 바로잡음(같은 날 21:40 KST): 위 '세 건' 가운데 `openssl`·`libssl3t64`는 빈틈이 아니었다 — Ubuntu가 단계적 배포(phased, 그때 10%)로 잡아 둔 것이라 손으로 `apt-get upgrade`를 해도 오르지 않고,
  차례가 오면 오른다(강제로 넘기지 않음). 지금 올릴 수 있던 것은 `libsqlite3-0` 하나였고, 사용자 요청으로 그것만 올렸다(`--only-upgrade`, 주간 유지보수 2단계와 같은 꼴 — 서비스 무인 재시작 없음,
  컨테이너 여섯 그대로). 남은 재시작 필요 서비스는 `dbus`·`unattended-upgrades`(다음 재부팅 때 풀림). `-updates`의 보안 아닌 보류를 정기로 올릴지는 여전히 정하지 않았다(결정 2단계의 "그 밖의 보류는 이름만 보고" 그대로).
- 같은 날 Dependabot 알림 #6(개발 의존성 `minimatch`, 11.0.0~11.0.6)을 손으로 풀었다 — PR이 열리지 않아(위 단계 2의 '남는 위험'과 같은 꼴) override를 11.0.9로 올림.
- 알림 #6이 닫힌 시각(22:05 KST)에 알림 #7(개발 의존성 `cross-spawn` 7.0.x — Windows 전용 명령 주입)이 열려, 사용자 요청으로 같은 길로 7.1.2로 올렸다(override 한 줄).
  여기서도 PR은 열리지 않았다. 개발 의존성의 공시는 주간 의존성 점검(`npm audit --omit=dev`)에 보이지 않으므로, 알림 화면이나 push 때 GitHub의 경고 줄로만 알게 된다.
- 2026-12-13: 알림 #8(개발 의존성 `minimatch` 11.0.6~11.0.9, 낮음 — 12-07에 열림)을 같은 길로 풀었다(사용자 지시) — 12-02에 고정한 11.0.9가 새 공시의 범위에 들어 있어 override 둘을 11.0.10으로 올림.
  이번에도 PR은 열리지 않았고(12-10 push 때 Dependabot 업데이트 작업이 실패 — override 고정 때문으로 추정), 12-07 주간 의존성 점검은 초록이었다(개발 의존성은 그 점검에 보이지 않음 — 위와 같은 꼴).
  12-12 "확인해" 때 알림 화면을 읽다가 알았다. 잠금 파일은 `npm install --package-lock-only`만으로는 `typescript-estree` 아래의 11.0.9가 남아, 그 항목을 지우고 다시 풀게 했다.
  주간 유지보수의 둘째 자동 실행(12-12 17:30 KST)도 성공이다 — Docker 꾸러미 넷·Tailscale 1.106.4 → 1.106.5 올림, 재부팅 필요 없음(12-09 17:23의 손 재부팅이 사이에 있어 '매주 같은 서비스가 남는지'는 아직 가르지 못함),
  기동 뒤 5분의 ERROR 한 줄은 수집기의 yfinance 404(FOX 재무 자료 없음)였다. 12-05 실행의 한 줄은 내용을 확인하지 못했다.

## 기록 — 2026-12-16 보안 공지 대조(사용자 요청 "해당하는 업데이트가 있는지 확인하고, 해당되면 작업을 수행해")

운영 `/security`(읽기 요청만 — 목록·버전 목록·공지 상세 넷)와 서버(읽기만)에서 10:10~10:15 KST에 본 것입니다. 공지 179건 가운데 해당 1 · 확인 필요 8(열린 것 3).

- 해당 — 공지 72340(OpenSSL, 12-02): 걸린 것은 caddy 컨테이너 하나(`libssl3`·`libcrypto3` 3.5.9-r0, 고친 판 3.5.10-r0). 12-02 기록의 '새 이미지를 기다림'이 두 주째 그대로다 —
  레지스트리의 `caddy:2-alpine`이 지금도 11-05에 만든 판이다(12-16 10:35 KST 작업 PC에서 새로 받아 확인 — Alpine 3.24.4·caddy 2.11.9·`libssl3` 3.5.9-r0, 서버의 것과 같은 날짜). 컨테이너 안에서 `apk list --upgradable`은 3.5.10-r0을 보인다(색인만 받아 견줌, 설치하지 않음).
  backend·frontend·postgres는 3.5.10-r0으로 올라 있고 판정이 '확인 필요'로 남은 까닭은 4.x 전용 CVE 둘을 Alpine 추적기가 모르기 때문이다(3.5 계열에는 그 행이 없음).
  닿는 범위: `caddy` 실행 파일은 이 라이브러리에 연결되어 있지 않고(`ldd` 0줄 — 쓰는 것은 `apk`뿐), caddy는 루프백 8201의 평문 HTTP만 받는다(`auto_https off`, TLS는 Tailscale Serve).
  풀려면 caddy에도 다른 이미지처럼 OS 패키지 층(얇은 Dockerfile의 `apk upgrade` + `OS_PKG_REFRESH`)을 둬야 하고, 이는 12-02의 '기다림'을 바꾸는 새 결정이라 사용자에게 물었다(그대로 기다리는 것도 선택지) — 답은 아래 '덧붙임'.
- 확인 필요 — 공지 73298·72341(Spring, 12-03 — 같은 글 둘): Spring Boot 행 둘(CVE-2026-59414·59411)의 4.1 계열 해결 판이 4.1.3이고 운영 jar가 4.1.3이다 — 이미 고친 판. 셋째 CVE는 Spring LDAP(이 스택에 없음).
  판정이 '확인 필요'인 까닭은 해결 버전 칸("4.1.3, 4.1.2.1(Enterprise)")을 읽지 못해서다(파서를 고칠지는 정하지 않음).
- 확인 필요 — 공지 73314(Linux 커널, 12-10): Ubuntu 추적기가 아직 열려 있어 올릴 꾸러미가 없다. 도는 커널 6.8.0-155, Livepatch 적용할 것 없음, 재부팅 필요 표시 없음 — 배포판 수정을 기다린다.
- 호스트 보안 저장소 대기 9개(`sudo` 1.9.15p5-3ubuntu5.24.04.4 → .5, binutils 묶음 8개 2.42-4ubuntu2.11 → .12): 자동 보안 업데이트가 날마다 06시대 UTC에 돌아 올린다(apt 기록 — 12-12·12-13·12-15 모두 `unattended-upgrade`가 설치).
  어제 실행 뒤에 색인에 들어온 것이라 다음 실행(12-16 15:17 KST 무렵)에 맡기고, 같은 날 저녁 배포 때 0인지 본다. 보안 표시가 없는 대기(gnupg 묶음·nftables·tmux·landscape-common·tailscale 1.106.6)는 결정 2단계대로 건드리지 않았다.

### 덧붙임 — caddy 이미지에 OS 패키지 층(사용자 결정 2026-12-16 "층을 두고 올려")

- 결정: caddy도 공식 이미지를 받기만 하지 않고, 그 위에 OS 패키지를 올리는 층 하나를 얹어 서버에서 빌드한다. 12-02 기록의 'caddy 공식 이미지는 새 이미지를 기다림'을 고친다(postgres는 그대로 받기만 한다 — 서버가 지금 받은 판에 3.5.10-r0이 들어 있음).
- 한 것: `deploy/vultr/caddy.Dockerfile`(`FROM caddy:2-alpine` + `ARG OS_PKG_REFRESH` + `apk upgrade` — 셋뿐, 실행 파일·실행 사용자·명령은 공식 이미지 그대로), `compose.vultr.yml`의 caddy를 `image`에서 `build`로
  (`image`를 함께 두면 빌드한 이미지가 공식 이미지의 이름을 덮어써서 뺌), `deploy.sh`의 빌드 목록 끝에 caddy(다른 이미지와 같은 `--pull`·`OS_PKG_REFRESH`)·받기는 postgres만. 주간 유지보수는 `deploy.sh --no-fetch`를 그대로 불러 토요일마다 이 층도 새로 만든다.
- 이 PC에서 확인한 것(12-16, 서버 배포 전): 빌드한 이미지의 `libssl3`·`libcrypto3` 3.5.10-r0(올릴 수 있는 것 0), caddy 2.11.9 실행 파일은 공식 이미지와 같은 해시·같은 파일 권한(`cap_net_bind_service`),
  서버와 같은 제한(권한 전부 제거 + 그 하나·권한 상승 금지·128 MB)과 운영 Caddyfile로 떠서 요청을 받음(뒤 서비스가 없어 502), `caddy validate` 통과.
- 시험·CI: 배포·유지보수 스크립트 시험의 빌드 수를 다섯으로, caddy Dockerfile이 그 세 줄뿐인지와 compose에 `image`가 없는지 보는 시험 하나, CI의 Vultr 단계가 caddy 이미지를 빌드해 compose 설정 그대로(`compose run --no-deps`) Caddyfile을 검사(그 단계를 지키는 시험도 하나).
- 남는 것: 배포가 caddy 빌드 한 번(층 하나)만큼 길어진다. 빌드 때 alpine 저장소에 닿지 못하면 다른 이미지와 같이 배포가 빌드에서 멈춘다(옛 컨테이너는 그대로 돎).
  caddy 실행 파일 자체의 새 판은 여전히 공식 이미지(`2-alpine` 태그)가 다시 만들어질 때 들어온다.

- **서버 배포 2026-12-16 17:01 ~ 17:06 KST `main@a4062618`**(배포 때의 번호는 `6844a98f` — 같은 날 저녁 이력 다시 쓰기 전. 배포 방식이 바뀌는 전환 배포 — 로그에 '받은 새 판으로 다시 돕니다'와 '빌드: caddy'):
  컨테이너 여섯 정상(caddy 건강 확인 통과), 스키마 이미지 V49 · DB V49, 재시작 뒤 백엔드 ERROR 0줄, caddy 로그 오류 0줄, 앞문(PC 브라우저) 200.
  caddy 컨테이너의 `libssl3`·`libcrypto3` 3.5.10-r0(Alpine 3.24.4 · caddy 2.11.9 그대로). `/security` 목록 179건 — 해당 1 → 0, 확인 필요 8 → 9(열린 것 3 → 4), 패치됨 20, 무관 150.
  공지 72340은 '해당'에서 '확인 필요'(사유 `DISTRO_NO_PENDING` — 올릴 꾸러미가 없음, 다른 Alpine 이미지와 같은 모양)로 내려왔습니다. 버전 목록 구역 7 ok(caddy 33건).
  호스트 보안 저장소 대기 9 → 0(낮의 자동 보안 업데이트가 올림), 재부팅 필요 표시 없음.
  확인으로 부른 경로: `/api/health` 1회, `/api/security/notices` 1회, `/api/security/notices/72340` 2회, `/api/security/inventory` 1회.
  같은 날 17:37 ~ 17:39 KST에 이력 다시 쓰기 뒤의 `main@6bc8ba1f`로 한 번 더 배포했습니다(파일 차이는 `.gitleaksignore`·`CLAUDE.md`·`docs/DEVELOPMENT.md`뿐 — 화면·caddy만 다시 뜸, 끝난 배포 표시가 새 번호).
- 남은 확인: 12-19(토) 17:30 주간 유지보수가 caddy 층을 처음 자동으로 다시 만드는지(끝 요약의 '빌드'와 `OS_PKG_REFRESH` 값).
- **확인 끝(2026-12-21 05:36 ~ 05:40 KST 읽기 — 사용자 "확인해", 서버는 읽기만)**: 12-19(토) 17:30 주간 유지보수(셋째 자동 실행)가 caddy 층을 처음 자동으로 다시 만들었습니다.
  단계 기록이 여덟 단계(0 ~ 7) 모두 ✓이고 '끝: 성공'입니다(17:30:01 ~ 17:41:00 KST, `main@1a67c340` 그대로). 자세한 출력에 '빌드: caddy'와 '이미지 OS 패키지: 새로 받기 주기 값 2026-12-19'가 있고,
  caddy 이미지는 그날 17:33에 새로 만들어졌습니다. 컨테이너의 `libssl3`·`libcrypto3`는 3.5.10-r0(Alpine 3.24.4 · caddy 2.11.9 그대로)이고, 베이스 `caddy:2-alpine`은 여전히 11-05에 만든 판입니다.
  - 그 실행의 나머지: Docker·Git 올릴 것 없음, Tailscale 1.106.5 → 1.106.6, 재시작이 필요한 서비스가 `unattended-upgrades` 하나라 17:35에 재부팅했고(`@reboot` 줄이 이어 함) 재부팅 뒤 확인을 통과했습니다.
    재부팅이 있은 것은 12-05와 12-19이고 두 번 모두 그 서비스가 목록에 있었습니다(12-12는 필요 없음 — 12-09의 손 재부팅 뒤). 기동 뒤 5분의 ERROR 한 줄은 12-12와 같은 수집기의 yfinance 404(FOX 재무 자료 없음)이고,
    그 뒤에도 12시간마다 한 줄씩 납니다(재부팅 뒤 수집기 ERROR는 그 줄 넷뿐).
  - 12-21 05:40까지: 컨테이너 여섯 정상, 백엔드 ERROR 0줄 · caddy 오류 0줄, 재부팅 뒤 수집 태스크 ok 4,604 · empty 39 · 실패 0, 재부팅 필요 표시 없음, 디스크 45%. 12-23 알림 글과 cron 한 줄도 그대로입니다.
  - postgres는 그날 이미지를 새로 받았지만 컨테이너(12-16에 만든 것)는 다시 만들어지지 않았습니다. 받은 이미지와 도는 이미지는 층 열 개와 만든 시각이 같고 이미지 번호만 다릅니다(16.16 · `libssl3` 3.5.10-r0) — 올릴 것이 빠진 것은 아닙니다.
  - postgres 로그의 ERROR 세 줄은 이 읽기에서 표·칸 이름을 틀리게 적은 읽기 전용 질의 셋입니다(운영 동작과 무관).

## 기록 — 2026-12-18 보안 공지 대조와 Spring Boot 4.1.4(사용자 요청 "나의 환경에 해당하는 보안 업데이트가 있는지 자세히 확인해" → "모두 너의 권장안대로 진행해")

운영 `/security`(읽기 요청만 — 목록·버전 목록·공지 상세)와 서버(읽기만), 보호나라 목록을 16:02~16:10 KST에 대조한 것입니다. 공지 183건 가운데 해당 1 · 확인 필요 9(열린 것 4).

- 해당 — 공지 73330(Apache Tomcat, 12-17): 백엔드 내장 Tomcat(`tomcat-embed-core`·`-el`·`-websocket`)이 11 계열 해결 판 11.0.30보다 낮았다(Spring Boot 4.1.3의 BOM이 11.0.27).
  닿는 범위: 백엔드 포트는 루프백에만 열려 있고 앞문은 Tailscale Serve → caddy다(ADR 0023).
  고치는 길은 둘이었다 — parent를 4.1.4로 올리거나(BOM이 11.0.30), `tomcat.version`만 덮어쓰거나. 덮어쓰기는 BOM 밖의 조합을 우리가 떠안는 것이라 parent를 올리는 쪽을 권했고 사용자가 그대로 정했다.
- 확인 필요(그대로 둠): 73314·72330(Linux 커널 — Ubuntu 추적기가 아직 열려 있어 올릴 꾸러미가 없음, 배포판 수정을 기다림), 73298·72341(Spring — 이미 고친 판, 해결 버전 칸
  "4.1.3, 4.1.2.1(Enterprise)"을 해석기가 읽지 못해 남는 판정 — 12-16 기록과 같음, 해석기를 고칠지는 정하지 않음 → 같은 날 저녁 사용자 결정으로 QA-1055로 고침, [결함 기록](../qa/2026-12-18-defects.md) — 운영 반영은 다음 배포), 72340(OpenSSL — 이미지 넷과 호스트 모두 고친 판, 추적기가 모르는 4.x 전용 CVE 때문에 남는 판정).
- 그날 보호나라에 새로 오른 글 넷(73332~73335)은 이 서버에 없는 제품이다. 호스트 보안 저장소 대기 0, 재부팅 필요 표시 없음.
- 화면이 보지 못하는 곳: `/security`는 서버만 견준다. 작업 PC의 개발 도구(Node.js 등)는 이번에 손으로 견줘 사용자에게 따로 알렸다(올리기는 사용자 몫 — 여기에는 적지 않음).

한 것과 결과:

- `backend/pom.xml`의 parent 4.1.3 → 4.1.4(`main@55e12db7`). Maven Central에서 4.1.x의 최신 정식 판과 그 BOM의 Tomcat 판을 확인했고(4.2.x는 새 마이너라 올리지 않음), pom에 BOM과 겹치는 덮어쓰기는 없다.
  함께 오른 것: Spring Framework 7.0.12, Security crypto 7.1.4, Jackson 3.1.9·2.21.9, PostgreSQL 드라이버 42.7.15.
  검증: `make test`(JDK 25) 수집기 4,041·백엔드 4,327·화면 5,275 통과, JDK 21 컨테이너 `mvn verify` 4,327 통과, CI 6개 job 통과.
- **서버 배포 2026-12-18 18:41 ~ 18:44 KST `main@55e12db7`**(사용자 "지금 배포해" — 한국 거래 창과 16시대 cron 뒤, 미국 정기 결정 22:45 전. 함께 나간 것은 pom과 문서뿐):
  컨테이너 여섯 정상(다시 뜬 것은 backend·frontend·caddy), 스키마 이미지 V49 · DB V49, 재시작 뒤 백엔드 ERROR 0줄·caddy 로그 오류 0줄, 백엔드 기동 로그의 서블릿 엔진 `Apache Tomcat/11.0.30`.
  `/security` 목록 187건(그날 새 글 넷이 들어옴) — 해당 1 → 0, 확인 필요 9 그대로(열린 것 4), 패치됨 20 → 21, 무관 153 → 157. 공지 73330은 '해당'에서 '패치됨'으로(Tomcat 세 구성 요소의 11 계열 행 모두 패치됨).
  버전 목록 구역 7 ok, 보류 16(보안 0), 재부팅 필요 없음.
  확인으로 부른 경로: `/api/health` 1회, `/api/security/notices` 1회, `/api/security/notices/73330` 1회.
- **서버 배포 2026-12-19 11:58 ~ 12:01 KST `main@1a67c340`**(사용자 지시 — QA-1055 해석기 수정과 문서, 토요일 낮: 두 시장 닫힘·복원 확인 09:30 뒤·16시대 cron과 주간 유지보수 17:30 전):
  컨테이너 여섯 정상(다시 뜬 것은 backend·frontend·caddy), 스키마 이미지 V49 · DB V49, 재시작 뒤 12:06까지 백엔드 ERROR 0줄(WARN 한 줄은 기동 때의 Tailscale 신원 안내)·caddy 오류 0줄·수집 태스크 13건 모두 ok, 재부팅 필요 없음, 이미지 OS 패키지 주기 값 2026-W51 그대로.
  `/security` 목록 189건(12-18 18:44 배포 때의 187건 뒤 새 글 둘) — 해당 0, 확인 필요 10 → 8(열린 것 5 → 3), 패치됨 21 → 23, 무관 158. 공지 73298·72341은 '확인 필요'에서 '패치됨'으로(QA-1055).
  서버에만 둔 알림 글(`2026-12-23-frame-replay`)과 cron 한 줄은 배포 뒤에도 그대로이고, 지난 알림 글 열넷은 서버 폴더에서 사라졌습니다.
  확인으로 부른 경로: `/api/security/notices` 3회(한 번은 값의 대소문자가 틀려 400), `/api/security/notices/{번호}` 5회, `/api/security/inventory` 2회(한 번은 재시작 중 502).
- **새 공지 73337(Node.js, 12-18 게시 — CVE-2026-143945 `JSON.parse` 메모리 손상)**: 보호나라 표는 26.0.0 이상 26.15.1 미만 한 줄뿐이고 서버 화면 컨테이너는 24.24.0(`node:24-alpine`)이라 판정이 '확인 필요(표 밖)'입니다. Node.js 공지 원문은 24·22 계열이 영향 없다고 적습니다(오래된 V8에는 그 코드가 없음 — 12-19 원문 확인). 올릴 것은 없고, 화면의 '확인함' 표시는 사용자 몫입니다.

## 덧붙임 — 2026-12-25 커널도 토요일에 올린다(사용자 승인 — 결정 2단계의 범위를 넓힘)

- **계기**: 12-24에 Ubuntu 커널 보안 공지(USN-9900-1)가 나왔고, 12-25에도 서버의 자동 업데이트가 고친 커널을 설치하지 않았습니다. 그 판이 일반 저장소(`noble-updates`)에만 있고
  자동 업데이트가 보는 보안 저장소(`noble-security`)에는 아직 없었기 때문입니다.
- **확인한 사실**(Launchpad의 게시 시각, 서버의 apt 기록): 커널은 일반 저장소에 먼저 나오고 보안 저장소에는 나중에 복사됩니다. 6.8.0-134부터 -155까지 열한 판의 차이는 3시간 ~ 8일이었습니다
  (앞의 -147·-149·-155는 서버의 자동 업데이트가 스스로 설치했습니다). 즉 **설치되지 않는 것이 아니라 늦어질 수 있는 것**입니다.
- **정한 것**: 2단계에서 Docker·Git 뒤에 커널 메타 꾸러미(`linux-generic`·`linux-image-generic`·`linux-headers-generic`)를 따로 올립니다. 재부팅은 지금의 5단계 판정(재부팅 표시·needrestart)이 그대로 정합니다.
  나머지 일반 저장소 보류(보안과 무관한 것이 대부분)는 여전히 이름만 보고합니다.
- **단계적 배포는 넘기지 않습니다**(2026-12-02에 정한 것). 이름을 적은 `apt-get install`은 배포판이 일부 서버에만 먼저 내보내는 중인 판도 설치합니다 — Ubuntu 24.04 컨테이너(apt 2.8.4)에 0%로 표시한 꾸러미를
  넣어 확인했습니다(`upgrade`는 미루고 `install --only-upgrade`는 설치함). 그래서 `apt-get -s --with-new-pkgs upgrade`가 올리겠다고 한 것만 고릅니다.
- **덜 끝난 커널로 재부팅하지 않습니다**: 부팅 파일(initramfs·grub)은 `linux-image-<판>`의 뒤따르는 단계(trigger)가 만들어, 거기서 실패하면 메타 꾸러미는 멀쩡하게 남습니다. 실제 커널 꾸러미까지 상태를 보고,
  덜 끝났으면(자동 업데이트가 남긴 것 포함) 아무것도 올리지 않고 멈춥니다. 전에는 이 상태를 보지 않아 재부팅까지 갔습니다. 그 꾸러미는 이름에 판이 들어 있어 보고에는 `linux-image`로만 적습니다.
  매일 16:10의 `reboot-check.sh`도 같은 판정(`scripts/vultr/pkg-state.sh`)을 봅니다 — 한쪽은 "재부팅하지 않음", 다른 쪽은 "재부팅 필요"라고 말하지 않게. 자동 업데이트가 설치하는 중에도 잠깐 이 모양이라
  알림을 보내기 전에 1분 간격으로 열 번까지 다시 봅니다. 푸는 명령은 `dpkg --configure -a` 다음 `apt-get -f install` 둘입니다(Ubuntu 24.04 컨테이너에서 모양마다 확인 — 앞의 것만으로 남는 모양이 둘 있음).
- **얻는 것과 남는 위험**: 토요일에 이미 나와 있는 고친 커널을 자동 업데이트보다 일찍(몇 시간 ~ 며칠) 씁니다. 급한 수정은 Livepatch가 재부팅 없이 먼저 막습니다. 새 커널로 부팅하지 못하면 화면·알림이 모두 닫히므로 신호는 지금과 같이
  '토요일 18:30까지 보고가 없음'이고, Vultr 콘솔의 grub 메뉴에서 앞 커널로 부팅합니다(옛 커널 둘이 남아 있음).
  같은 시각에 자동 업데이트가 apt를 쓰고 있으면 올림이 기다리지 않고 실패해 그 주를 멈춥니다(Docker·Tailscale도 전부터 같음 — 거짓 성공은 아니고 알림의 '할 일'대로 다시 실행하면 됨).

기록(2026-12-25, 사용자 승인 "설치하고 재부팅" — 두 시장 휴장): 16:31 KST에 `apt-get install --only-upgrade`로 커널 메타 셋을 올리고(6.8.0-155 → 6.8.0-163) 재부팅, 41초 뒤 접속됐습니다. 이름 조회·Tailscale·Livepatch·cron·
컨테이너 여섯 정상, `/security`의 '해당' 2 → 0.

기록(2026-12-26, 토요일 자동 실행 — 커널을 올리게 고친 뒤 첫 실행): 17:30에 시작해 17:38 KST에 성공으로 끝났습니다. S3 백업, 이미지 다시 빌드와 기동, 자동 재부팅(서비스 둘의 재시작이 필요해서), 재부팅 뒤 확인까지 모두 통과했습니다.
**올릴 커널이 없어서 새 커널을 스스로 올리는 길은 아직 돌지 않았습니다.** 재부팅으로 끊긴 수집 묶음(하루 두 번 도는 weekly)은 재부팅 뒤 열 태스크 모두 다시 돌아 성공했습니다.
같은 날 Node.js 공지 73337을 '확인함'으로 표시했습니다(사용자 위임). 서버에서 도는 Node.js 둘이 모두 24 계열이라 공지 표의 26 계열 밖입니다.

기록(2026-12-26 저녁, 라이브러리가 품고 온 사본 — 사용자 승인): 공지 72340(OpenSSL, 3.5 계열은 3.5.10에서 고침)을 닫을지 보다가, OS 패키지가 아닌 옛 OpenSSL 사본 둘을 찾았습니다.
수집기의 DB 드라이버(`psycopg-binary` 3.3.7)와 브라우저 드라이버가 품은 Node.js입니다. 12-18의 '이미지 넷과 호스트 모두 고친 판'은 OS 패키지만 본 말이었습니다.
`apk`·`apt` 패키지 층을 새로 받는 것으로는 이런 사본이 바뀌지 않습니다. `psycopg`는 3.3.11로 올렸고, 브라우저의 Node.js는 공식 이미지에서 가져오게 바꿨습니다([ADR 0026](0026-polite-fetch-layers.md) 마지막 덧붙임).
21:12 KST 배포 main@eea08904a — 그 뒤 컨테이너 여섯을 훑어 OpenSSL이 모두 3.5.10인 것을 확인했습니다(수집기·브라우저는 200KB 넘는 라이브러리와 실행 파일, 백엔드·화면·caddy는 시스템·앱 폴더의 200KB 넘는 파일, postgres는 libcrypto 파일과 설치된 패키지).
공지 72340의 '확인함' 표시는 사용자 몫입니다.

기록(2026-12-27, 사용자 승인 — 3단계가 받은 새 브라우저 판을 확인): 3단계의 배포가 끝에 새 browser 이미지로 실제 Chrome을 띄워 보고, 그 결과를 3단계 바로 뒤의 줄로 보고에 싣습니다(4·5단계에서 멈춰도 남게). 통과가 아니면 유지보수는 끝내되 제목에 '경고: 브라우저 이미지'와
'할 일'을 적습니다([ADR 0026](0026-polite-fetch-layers.md) 덧붙임 2026-12-27). 첫 토요일 실행은 2027-01-02 17:30 KST입니다.
