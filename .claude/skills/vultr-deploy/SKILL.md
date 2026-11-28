---
name: vultr-deploy
description: 운영 서버(Vultr)에 배포하거나 배포 뒤 확인할 때의 점검표 — 배포 창 고르기(한국 거래 창, 미국 정규장과 조기 폐장일, 정기 결정·주간 복기·서버 cron), 배포 전 읽기, 실행, 배포 뒤 확인, 기록. "배포해", "서버에 올려", "운영에 반영해", "배포 뒤 확인 해줘", "언제 배포할까" 같은 말에 쓴다.
---

# Vultr 배포 점검표

순서와 가리킴만 둔다. 설명의 원본은 `docs/DEVELOPMENT.md` §7('배포'의 배포 창 표·'날마다 볼 것'·'재부팅 뒤 확인'), 규칙의 원본은 `CLAUDE.md`다.

## 하지 않는 것 (CLAUDE.md 규칙 그대로 — 여기서 새로 만들지 않음)

- 서버에서 `make up`을 쓰지 않는다 — `bash scripts/vultr/deploy.sh`.
- 실제 매매는 끄기(`POST /api/realtrade/disable`) 말고 켜기류 API(enable·update·resume)를 부르지 않는다.
- 운영 DB로 테스트하지 않는다. 실제 계좌 자료를 로그·커밋·QA 기록·텔레그램에 넣지 않는다.
- Vultr ID·IP·tailnet 이름·버킷 이름은 `.env`·메모리에만 둔다 — 보고·문서·커밋에 적지 않는다.
- AWS 계정의 포트폴리오 데모(portfolio-*)를 건드리지 않는다.

## 1. 배포 창

- `docs/DEVELOPMENT.md` §7 '배포'의 배포 창 표를 읽고, 표가 가리키는 곳에서 오늘의 시각을 확인한다 — 모의 매매 설정의 시각은 외운 숫자가 아니라 지금 설정을,
  미국 휴장·조기 폐장일은 `backend/…/analytics/UsMarketCalendar.java`(`isEarlyClose`·`closeTime`)를, 주간 복기는 `PaperReviewJob`을.
- 사용자에게 권하는 창과 피한 일정(장·정기 작업·cron)을 함께 말한다.

## 2. 배포 전

- main이 push되고 CI 6개 job이 초록인지.
- 서버에 끝까지 배포한 판(`backups/.last-deploy-ok`)을 읽고 `git log --stat <그 판>..main`으로 함께 나갈 것을 본다.
  compose·Dockerfile·`scripts/vultr`·`db/migrations`가 바뀌었으면 §7 '배포'의 해당 문단을 다시 읽는다.

## 3. 실행

- 접속은 §7 '접속'(tailnet 주소는 `.env`·메모리).
- `deploy.sh`는 수 분 걸린다. 짧은 시간 제한의 ssh 안에서 돌리지 말고 넉넉한 제한으로 뒤에서 돌려 로그를 읽는다 —
  `timeout 2400 ssh -o BatchMode=yes -o ServerAliveInterval=30 ubuntu@<tailnet 주소> 'bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh'`.
  중간에 끊기면 서버 폴더는 새 main인데 컨테이너는 옛 이미지다(§7 '배포').
- 거래 창 가드로 멈추면 창이 지난 뒤 다시 돌린다.

## 4. 배포 뒤 확인 (읽기만)

- 끝 요약: 컨테이너 여섯 healthy, '스키마: 이미지 V… · DB V…', 디스크, 마지막 백업·복원 확인, 재부팅 필요 여부.
- 백엔드 ERROR 수(`docker compose logs --since <재시작 뒤> backend`)와 서버 `make status` — §7 '날마다 볼 것'.
- 바뀐 기능의 경로를 한 번씩 부르고 경로마다 부른 횟수를 적는다. 앞문(Tailscale 주소)은 운영자 신원으로 열린다(§7 '접속').
- 실제 계좌·실제 매매 응답을 확인할 때는 §7 '토스 실제 계좌 조회 켜기'의 검증 출력 규칙대로(금액·수량·개수·종목을 출력·기록하지 않음 — 상태와 키 이름만).

## 5. 기록

- 그 작업의 계획·ADR 진행 절에 배포 시각(KST)·`main@커밋`·확인한 것·부른 횟수를 적고, 보고에 같은 내용을 넣는다.
