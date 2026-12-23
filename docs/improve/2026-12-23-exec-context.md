# 프로젝트 사실 파일 — My_macro_dashboard_v2 7차 개선 (계획 2026-12-23)

실행 세션에게: 이 파일은 개선 작업 지시문의 일반적인 표현이 이 프로젝트에서 무엇인지 알려 줘. 지시문을 먼저 읽고 이 파일을 읽어.
무엇을 왜 어떻게 고치는지는 [계획서](2026-12-23-plan.md)에 있어. 여기서는 되풀이하지 않고 절과 항목 번호로 가리켜.
경로는 모두 저장소 최상위 기준이야. 이 PC의 절대 경로는 실행 프롬프트에만 있어(이 파일은 공개 저장소에 커밋돼).

## 1. 프로젝트

- 종류: 개인용 웹 서비스(운영자 1명, 공개 포트 없음). 매크로·13F 대시보드, 모의 알고리즘 매매(Claude가 결정 — 미국·한국), 토스 실제 계좌 조회와 실제 매매, ISA 수동 계좌, 정보 수집·검색, 보안 공지 대조, 문답.
- 스택: 화면 Next.js 16.4.6·React 19.3.1·TypeScript 6.0.3(`frontend/`) → API Spring Boot 4.1.4·Java 21 대상(`backend/`) → PostgreSQL 16 ← 수집기 FastAPI 0.143.5·Python 3.11(`collector/`). 운영 서버에만 브라우저 컨테이너(`collector/sidecar/`)와 caddy(`deploy/vultr/`)가 더 있어.
- 구조: `backend/src/main/java/com/macrodash/`(`feature/<기능>` 컨트롤러·서비스, `analytics` 순수 계산, `store` DB 접근, `collector` 수집기 호출, `read` 응답 캐시, `web` 필터·오류 처리), `collector/app/`(`tasks` 정기 태스크, `services` 출처별 수집, `fetch` 차단 통과 계층), `frontend/src/`(`app/(dashboard)` 경로, `components/screens` 화면, `hooks`, `lib` 순수 함수), `db/migrations/V*__*.sql`(스키마 — 수집기 이미지에 들어가 기동 때 적용), `scripts/`(배포·백업·QA 도구).
- 운영본은 Vultr 서버 한 대(Tailscale로만 접속). 모의 매매 정기 작업·실제 매매·차단 통과 수집은 서버에서만 돌아. 이 폴더는 개발용이야.
- 실행 환경: WSL2 리눅스(커널 6.18, 12코어·메모리 23GB), bash, Docker 29.10.2·Compose v5.8.1. `/tmp`는 메모리 파일 시스템 12GB라 작업 폴더 사본을 여러 벌 두면 가득 차.
- 계획 세션이 확인한 도구: OpenJDK 25.0.5.1(이 PC의 JDK는 25 하나, CI는 Temurin 21), Maven 3.9.12, Node v24.24.0·npm 11.21.3, `collector/.venv`의 Python 3.11.17, ruff 0.8.6, gh 2.103.0. `psql`·`pg_dump`는 없어.
- 셸의 `grep`·`find`는 ugrep·bfs로 바뀌어 있어 `.gitignore` 대상을 건너뛰어. 전부 훑을 때만 `/usr/bin/grep`을 써.

## 2. 버전 관리

- git. 원격 `origin`은 GitHub `Jinyoung-Kang/My_macro_dashboard_v2`. **공개(PUBLIC)** — 계획 세션이 `gh repo view --json visibility`로 확인했어. 너도 첫 push 전에 같은 명령으로 확인해.
- 대상 브랜치 `main`(기본 브랜치). 계획 기준 커밋 `ebb6ea7a1c2c31c439d4b9b63cd422e6bb90f796`(그때 `origin/main`과 같음, GitHub CI run 51314352831 성공).
- 상태 확인: `git status --short`, `git rev-parse HEAD`, `git fetch origin && git rev-parse origin/main`.
- 계획 세션이 끝났을 때 `git status --short`에 보여야 하는 것: 새 파일 `docs/improve/2026-12-23-plan.md`·`docs/improve/2026-12-23-exec-context.md`, 수정된 `docs/improve/PROGRESS.md`. 이 밖에 추적되는 파일의 변경이 있으면 멈추고 물어봐.
- 계획 문서는 첫 커밋으로 작업 브랜치에 넣어(`docs(improve): …`). `git add -A`·`git add .`을 쓰지 말고 이름으로 더해.
- `docs/improve/private/`(실행 프롬프트·보안 상세 파일)는 `.git/info/exclude`의 한 줄 `/docs/improve/private/`로 빠져 있어. 이름으로도 더하지 마. 다른 작업 폴더에는 이 파일들이 없으니 실행 프롬프트의 절대 경로에서 읽어.
- 코드 받기는 `git pull` 대신 `git fetch` 뒤 fast-forward(`make update`). `.claude/worktrees/` 안의 작업 폴더 여럿과 `main`에 병합되지 않은 로컬 브랜치 27개는 다른 세션의 것이야. 건드리지 마.
- 2026-12-16에 전체 이력을 다시 썼어. 그 전 문서에 적힌 커밋 번호는 지금 이력에 없어. 그 전에 만든 브랜치는 push하지 마(`docs/DEVELOPMENT.md` §5).
- `git config user.email`이 GitHub noreply 주소인지 첫 커밋 전에 봐.

## 3. 준비 절차

1. 다른 세션이 같은 폴더에서 일하고 있지 않은지 `git status --short`와 `git log -5`로 봐. 기준 커밋 뒤에 `main`이 나아갔으면 바뀐 파일이 계획서의 위치와 겹치는지 보고, 겹치면 그 항목을 다시 확인해.
2. 의존성은 이미 설치돼 있어(`collector/.venv`, `frontend/node_modules`, `~/.m2`). DEP 항목을 고친 뒤에만 `cd frontend && npm ci`로 다시 맞춰.
3. 시험 DB: 로컬 스택의 postgres(127.0.0.1:5434)가 떠 있으면 `make test-*`가 `macrodash_test`를 만들어 써. 되도록 일회용 postgres를 쓰는 `make test-isolated [T=<대상>]`을 써. 로컬 스택의 메모리 상한(512MB)에 부하를 주지 않아.
4. 앱을 띄울 일은 없어. 화면을 실제로 봐야 하면 새 이름의 QA 스택이 필요한데, 이미 떠 있는 QA 스택(`my_macrodash_v2_qa`)은 다른 세션의 것일 수 있으니 묻기 전에 다시 빌드하거나 내리지 마.

## 4. 검증

전체 검증은 `make test`(= `make test-collector` + `make test-backend` + `make test-frontend`). CI와 같은 명령이야. 기준선(`ebb6ea7a1`, 2026-12-23, 변경 전):

| 묶음 | 명령 | 결과 | 시간(셋을 동시에 돌린 값) |
|---|---|---|---|
| 화면 | `make test-frontend` | vitest 549파일 5,393 통과 · 자가검증·eslint·`next build` 통과 · node:test 24 통과 | 206초(vitest) · 62초(나머지) |
| 백엔드 | `make test-backend`(JDK 25) | 4,703 통과, 실패·오류·건너뜀 0 | 456초 |
| 수집기 | `make test-collector`(ruff + pytest) | ruff 통과 · 4,222 통과 · **2 실패** · 42 건너뜀 | 429초(세 조각으로 나눠 동시에) |

- **실패 2건은 가끔 실패하는 시험이고, 원인은 시험이 아니라 스크립트의 경합이야**(QA-1115). `collector/tests/test_restore_check.py`의 두 시험이 부하 속에서 `scripts/vultr/restore-check.sh`의 종료 코드 141로 실패했어. 같은 파일을 단독으로 두 벌 돌리면 78 통과·2 건너뜀이야. QA-1115를 고치기 전에 이 파일이 종료 코드 141로 실패하면 그 파일만 다시 돌려 확인하고 진행해.
- 건너뛰는 42건: 이 PC에 `psql`·`pg_dump`가 없어서 40건(`test_db_scripts.py` 32, `test_vultr_scripts.py` 6, `test_restore_check.py` 2 — CI에서는 돌아), 빈 매개변수 2건(`test_remind_script.py`).
- 늘 나오는 경고: 수집기의 `StarletteDeprecationWarning`과 urllib3 `DependencyWarning`.
- 그 밖에 흔들린다고 알려진 시험: `collector/tests/test_fetch_ladder.py::test_같은_호스트의_요청_사이에는_불규칙한_틈을_둔다`(무작위 두 값이 같은 자리로 반올림되면 실패, 대략 천 번에 한 번).
- 빨리 돌리는 법: 세 묶음은 쓰는 폴더가 겹치지 않아(`frontend/.next`, `backend/target`, 수집기는 없음) 한 폴더에서 동시에 돌려도 돼. 단 `make test-isolated`는 같은 작업 폴더의 두 벌을 거절하고, DB를 함께 쓰면 백엔드 시험이 시작할 때 표를 비워. 동시에 돌리지 않으면 `make test-isolated` 하나로 충분해. 동시에 돌리려면 묶음마다 일회용 postgres를 따로 띄워: `export DATABASE_USER=macro DATABASE_PASSWORD=macro TESTDB_PORT=<25441·25442가 아닌 빈 포트>`와 `C="docker compose --env-file /dev/null -p <새 이름> -f <저장소 최상위>/scripts/test/docker-compose.testdb.yml"`을 정하고(셸의 `TEST_DATABASE_URL`은 지움), `$C up -d --wait` → `make test-backend DATABASE_PORT=$TESTDB_PORT COMPOSE="$C"` → `$C down -v`. 수집기도 다른 이름과 포트로 같게 해. 계획 세션은 이 방식으로 약 8분에 끝냈는데, 수집기는 시험 파일을 셋으로 나눠 DB 셋에 붙인 값이라 나누지 않으면 더 걸려(얼마인지는 재지 않음). 동시에 두 벌(전체 시험 두 개)까지만 해. 셋부터는 화면 시험이 흔들려.
- CI와 같은 JDK 21로 재는 명령은 `docs/DEVELOPMENT.md` §2 'CI와 같은 판(JDK 21)으로 재기'. 계획 세션은 돌리지 않았어(기준 커밋의 CI가 Temurin 21로 통과). 백엔드 코드를 바꾼 묶음의 끝과 최종 보고 전에 돌려. 코드는 두 판 모두에서 컴파일되게 써.
- 돌리지 않은 검증 수단: `make smoke`(떠 있는 QA 스택에 시험 자료를 써서 다른 세션의 스택을 바꿀 수 있음), `make coverage`(결함 판정에 쓰지 않는 참고 자료). 필요하면 네가 새로 띄운 QA 스택에서만 연기 시험을 돌려.
- 실제 외부를 부르는 시험은 없어. 수집기 시험은 `collector/tests/conftest.py`가 네트워크와 운영 DB를 막고, 백엔드 DB 시험은 DB 이름이 `_test`로 끝나지 않으면 멈춰.
- CI: push 뒤 `gh run list --branch <브랜치>`. job 6개(수집기, 백엔드, 프런트엔드, 데이터셋 이름 대조, 도커 이미지 빌드, 비밀값 검사 gitleaks). "job was not acquired by Runner"로 취소되면 그 job만 다시 돌리고 코드 실패와 구분해 적어.
- **커밋마다 돌릴 검증은 D-1의 답을 따라.** 답이 비어 있으면 프로젝트 규칙대로 모든 커밋에서 `make test` 전체야.

## 5. 정해진 형식

- 작업 브랜치: `claude/improve-r7-2026-12`. `main`에서 만들어.
- 커밋: `type(scope): 요약`, 요약은 한국어, 끝에 네 세션 지침이 주는 `Co-Authored-By` 줄. 이모지 금지.
- 버그 수정은 **두 커밋**: 재현 시험 `test(QA-###): …`(수정 전 실패를 눈으로 확인한 뒤 `@Disabled`·strict `xfail`·`it.fails`로 표시해 그 커밋도 검증을 통과하게) → 근본 원인 수정 `fix(QA-###): …`(표시 해제). 수정 전 실패 출력은 결함 기록에 남겨. 옮기는 커밋과 고치는 커밋을 나눠. 문구·주석·문서만 고치는 항목은 한 커밋이면 돼.
- 번호: `QA-###`. 이 계획이 QA-1115~1142를 써. **새 번호는 QA-1143부터**, 다음 스키마 파일 V51, 다음 ADR 0063(이번 범위에는 새 스키마도 새 ADR도 필요 없어). 의존성은 DEP-n, 결정은 D-n, 사용자가 할 일은 U-n.
- 번호는 잠정이야. 첫 커밋 전에 `git log --oneline origin/main -200`과 `docs/qa/`, `docs/improve/PROGRESS.md`의 '다음 번호' 줄에서 다른 세션이 이 번호를 쓰지 않았는지 봐. 겹치면 이 계획의 번호를 겹치지 않는 자리로 한꺼번에 밀고, 계획서·진행 기록에 옛 번호와 새 번호의 대응을 적어.
- 문서 위치: 결함 기록 `docs/qa/<첫 커밋 날짜>-defects.md`(표의 칸: 번호 · 등급·영역 · 내용 · 재현 · 수정, 같은 날짜 파일이 있으면 그 파일에 절을 더함), 최종 보고서 `docs/improve/<날짜>-report.md`, 설계 결정 `docs/adr/`(기존 결정을 고치면 그 ADR 끝에 '덧붙임').
- push·병합(프로젝트 절차, `CLAUDE.md` '전달 방식'): 작업 브랜치 push → CI 확인 → 본체 폴더의 `main`에 **fast-forward** 병합 → `origin/main`에 push → CI 6개 job 확인 → 커밋 번호와 함께 보고. 강제 push·이력 재작성은 하지 마. 그사이 다른 세션이 `main`에 올렸으면 받아서 합친 뒤 전체 검증을 다시 돌려. 어디까지, 어떤 순서로 할지는 D-2의 답을 따라.

## 6. 따르는 프로젝트 규칙

원문은 `CLAUDE.md`(먼저 읽어), `docs/DEVELOPMENT.md`, `docs/PRINCIPLES.md`, `docs/adr/README.md`. 이번 범위에서 걸리는 것:

- 없는 숫자를 만들지 마(모르면 `null` → 화면 `—`, 이어 쓴 값은 표시). 날짜는 KST(`Kst.today()`), `LocalDate.now()` 금지.
- 새 API 경로는 `AccessPolicy` 표에, 응답 모양이 바뀌면 `docs/API.md`에. 화면 안내는 `docs/SCREENS.md`, 환경변수는 `docs/CONFIGURATION.md`, 증상별 해결은 `docs/TROUBLESHOOTING.md`.
- 테이블마다 쓰는 프로세스는 하나. 백엔드 DB 접근은 `store`에서만. 패키지 의존 규칙은 `ArchitectureRulesTest`가 막아.
- **끈 판의 프롬프트·스키마·패킷 고정본**(`backend/src/test/resources/paper/golden/`, 80파일)은 바이트까지 그대로여야 해. 고정본을 바꿔야 통과하는 수정이 나오면 멈추고 물어봐.
- **켠 판의 Claude 결정 입력·프롬프트·스키마도 실험 조건이야**(ADR 0018). 계획서가 허용한다고 적은 항목 밖에서 글자나 값이 바뀌면 멈춰.
- 실제 계좌(토스·ISA) 자료를 문서·로그·시험 자료·커밋·텔레그램·모델 입력에 넣지 마. 실제 매매 켜기류 API(enable·update·resume)를 부르지 마. 주문을 내는 새 경로를 만들지 마. 스위치를 켜는 설정을 저장하지 마.
- 차단 통과 수집은 서버에서만 돌아. 이 PC에서 `POLITE_FETCH_ENABLED`를 켜거나 실제 출처를 부르지 마. 부르지 않는 서비스: 토스, Yahoo, 텔레그램, KRX, 네이버, Nasdaq, 보호나라, SEC, Claude·Gemini API. 시험은 가짜와 루프백 서버로만 해. 패키지 저장소(npm·PyPI·Maven Central) 조회는 돼.
- 운영 DB 이름은 `macrodash`, 시험 DB는 `_test`로 끝나는 것만. `.env` 값을 출력하지 말고, `PAPER_ENABLED=false`를 바꾸지 마.
- 이 PC에는 같은 계열의 다른 저장소 둘(`Local_macro_dashboard_v3`, `My_macro_dashboard_v1`)과 그 스택이 있어. 손대지 마.
- 외부 패키지는 정식 판인지 공식 저장소에서 확인해. Dependabot 커밋은 그대로 올리지 않고 다시 커밋한 뒤 PR을 닫아(`docs/DEVELOPMENT.md` §4-2).

지시문과 부딪히는 곳:

| 지점 | 따르는 쪽 | 근거 |
|---|---|---|
| 작업 브랜치 이름, 항목 번호, 버그 수정의 두 커밋 | 프로젝트 규칙 | `CLAUDE.md` '전달 방식'·'절대 규칙' |
| 커밋마다 돌릴 검증 | D-1의 답. 비어 있으면 프로젝트 규칙(전체) | `CLAUDE.md` "모든 커밋이 `make test`를 통과한다" |
| `main` 병합과 push(첫 묶음을 먼저 올리는 것 포함) | 프로젝트 절차대로, D-2의 답까지 | `CLAUDE.md` '전달 방식' |
| **배포**(프로젝트 규칙: 작업이 끝날 때마다 서버에 배포) | **지시문** — 하지 않아. 사용자가 D-2에서 (다)를 골랐을 때만 `vultr-deploy` 스킬의 절차대로 | 지시문 '안전 규칙'이 실제 외부 리소스의 변경과 배포를 막아 |
| 의존성 PR 닫기 | D-2의 답까지. DEP-1을 `main`에 올렸을 때만 PR을 닫아 | `docs/DEVELOPMENT.md` §4-2 |

## 7. 이 환경의 함정

- `.claude/worktrees/` 안에서는 `git checkout main`이 실패해. 병합은 본체 폴더에서 해.
- `frontend/node_modules`를 심볼릭 링크로 두면 `next build`가 거부해. 다른 작업 폴더에서 화면을 빌드하려면 사본이 필요해(약 2.7GB).
- 오래 걸리는 작업은 그 작업 자체를 백그라운드로 띄워 끝날 때 알림을 받아. `pgrep -f`로 기다리면 기다리는 명령 자신이 맞아 끝나지 않아.
- 백그라운드로 띄운 `make test-isolated`는 INT가 아니라 TERM으로 끝내.
- `db/migrations`의 파일은 수집기 이미지 안에 있어 다시 빌드해야 적용돼. 이번 범위에는 새 파일이 없어.
- 수집기 `/health`는 DB까지 확인해. `/health`를 예시로 쓰는 시험은 `store.ping`을 가짜로 바꿔.
- gitleaks가 새 고정 자료의 긴 문자열이나 지어낸 UUID를 비밀값으로 잘못 볼 수 있어. 거짓이면 `.gitleaksignore`에 지문을 더하고 그렇게 했다고 적어.
- `docker kill`로 멈춘 컨테이너는 저절로 다시 뜨지 않아.
- `TEST_DATABASE_URL`이 셸에 있으면 `make test-*`의 포트를 조용히 이겨. 먼저 `unset`해.
- `docs/improve/PROGRESS.md`는 다른 세션이 '다음 번호' 줄을 고치는 파일이야. `main`이 나아가 이 파일이 겹치면 두 내용을 모두 살려 합쳐.

## 8. 건너뛰는 규칙과 받은 값

- 건너뛰는 규칙: 없음. 단, 지시문 사본은 두지 않았어. 사용자가 지시문을 파일 경로가 아니라 메시지에 붙여 넣어 줬기 때문이야. 실행 세션에는 사용자가 지시문을 함께 첨부해.
- 받은 값: 시작 값이 모두 비어 있어 기본값이야 — 대상 브랜치 `main`, 범위 전체, 동결 영역 없음, 예정된 변경 없음, 보안 상세는 비공개로 확인될 때만 커밋(공개라서 커밋하지 않음), 실행 세션은 같은 머신, 실행 모델은 계획 세션과 같은 수준(실행 재량 '표준').
