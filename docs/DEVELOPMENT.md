# 개발 안내

코드를 고치려는 사람을 위한 문서입니다. **처음 띄우는 방법은
[README](../README.md)** 를 먼저 보세요.

---

## 1. 개발 환경

### Docker 없이 (권장 — 고치면서 바로 확인)

```bash
make setup            # .env가 없을 때 한 번 — 수집기 토큰을 만듭니다(비면 수집기가 기동하지 않음)
make infra            # PostgreSQL만 컨테이너로 띄웁니다

make dev-collector    # 터미널 1 — 자동 리로드 (collector/.venv 필요)
make dev-backend      # 터미널 2
make dev-frontend     # 터미널 3 — 핫 리로드
```

수집기 가상환경이 없으면 만듭니다.

```bash
cd collector
python3.11 -m venv .venv
.venv/bin/pip install -r requirements-dev.txt -c constraints.txt   # 운영 의존성 + 테스트·린트 도구
```

`make`가 `collector/.venv`를 먼저 찾으므로, conda base 같은 다른 파이썬이 PATH
앞에 있어도 올바른 인터프리터를 씁니다.

### 전부 Docker로

```bash
make up          # 코드를 고치면 다시 빌드해야 반영됩니다
make logs S=backend
```

---

## 2. 테스트

```bash
make test              # 세 가지 전부
make test-collector    # ruff(린트) + pytest
make test-backend      # JUnit (실제 PostgreSQL 사용)
make test-frontend     # 자가검증 + 훅 테스트(vitest) + 린트 + 빌드(타입 검사)
```

### 여러 벌을 함께 돌릴 때는 `make test-isolated`

`make test`는 떠 있는 로컬 스택의 postgres(메모리 상한 512m)에 붙습니다. 한 벌은 괜찮지만, 여러 작업 폴더(worktree)에서
전체 시험을 함께 붙이면 그 postgres가 메모리 부족으로 죽습니다(실제로 겪음). **여러 벌은 이 명령으로, 동시에 둘까지** 돌립니다.

```bash
make test-isolated                      # make test 전체를 일회용 postgres에서
make test-isolated T=test-collector     # 대상을 골라서(T="test-collector test-backend"처럼 여러 개도)
bash scripts/test-isolated.sh db-test   # 스크립트를 직접 불러도 같음
```

- 벌마다 postgres를 따로 띄웁니다(`scripts/test/docker-compose.testdb.yml` — compose 프로젝트 `my_macrodash_v2_test_<칸>`,
  포트 127.0.0.1:25441·25442, 메모리 상한 없음). 끝나거나 Ctrl-C·TERM으로 중단되면 컨테이너와 볼륨을 지웁니다. 이 폴더의 `.env`를
  읽지 않고 프로젝트 이름과 compose 파일을 늘 적어 부르므로 떠 있는 로컬·QA 스택을 건드리지 않습니다.
- 동시에 두 칸까지입니다(잠금 파일 `/tmp/my_macrodash_v2_test_locks`). 세 번째는 칸이 빌 때까지 기다립니다 — 세 벌 이상이면 화면의
  5초 제한 시험이 흔들렸습니다. 같은 작업 폴더에서 두 벌은 바로 거절합니다(`frontend/.next`·`backend/target`이 겹침).
- 셸의 `TEST_DATABASE_URL`은 지우고(있으면 포트 설정을 조용히 이깁니다) 계정은 `macro`/`macro`(공개 기본값)로 맞춥니다. yfinance 캐시
  (`XDG_CACHE_HOME`·`YFINANCE_CACHE_DIR`)는 벌마다 임시 폴더로, 화면 시험 일꾼 수(`VITEST_MAX_WORKERS`)는 CPU 수를 칸 수로 나눈 값으로 둡니다.
- 백그라운드로 띄운 실행(비대화형 셸의 `&`·`nohup` 꼴 — INT가 무시된 채 시작함)은 INT로 멈추지 않습니다. **TERM으로 끝냅니다**(정리는 똑같이 돕니다).
  시험 프로세스(make 아래)는 어느 경우든 INT·QUIT 처리를 기본값으로 되돌려 띄웁니다.
- 종료 코드는 `make`의 것을 그대로 돌려줍니다. 강제 종료(`kill -9`)로 남은 컨테이너는 같은 칸의 다음 실행이 시작할 때 지웁니다.

### 테스트는 전용 DB에서 돕니다

백엔드 통합 테스트는 시작할 때마다 `snapshots` 테이블을 **비웁니다**. 그래서
`macrodash_test`를 씁니다. `make test-*`가 알아서 맞춰 주지만, 직접 실행할 때는
`TEST_DATABASE_URL`을 확인하세요.

```bash
# 직접 실행할 때
cd backend  && TEST_DATABASE_URL=jdbc:postgresql://localhost:5434/macrodash_test mvn test      # 5434 = 이 저장소 .env의 DATABASE_PORT
cd collector && TEST_DATABASE_URL=postgresql://macro:macro@localhost:5434/macrodash_test pytest
```

백엔드에는 `guardAgainstRealDatabase()`가 있어 DB 이름이 `_test`로 끝나지 않으면
테스트가 스스로 멈춥니다.

화면 테스트는 두 가지입니다. 순수 함수는 `src/lib/__checks__/*.check.mts`(`npm run check`,
추가 도구 없음)와 `src/lib/__tests__`, React로 렌더링해야 확인되는 훅·화면 동작은
`src/**/__tests__/*.test.ts(x)`(`npm test`, vitest + Testing Library + jsdom — 개발 의존성이라
운영 이미지에는 없습니다).

### 브라우저 연기 시험 (`make smoke`)

`make test`의 화면 시험은 모두 jsdom입니다. 실제 크롬으로 화면을 여는 확인은 **QA 스택**에서 따로 돌립니다
(품질 개선 계획 2026-11-27 P1 — `make test`·CI에는 넣지 않음, 새 의존성 없음: `scripts/qa/ui-audit.js`의 크롬 구동 코드를 씀).

```bash
bash scripts/qa/qa-stack.sh up        # 로그인 모드(기본) — 흐름 다섯 모두. QA_NO_LOGIN=1이면 로그아웃 흐름만 '해당 없음'
make smoke                            # 씨앗 둘(scripts/qa/smoke-seed.sql·security-seed.sql)을 넣고 화면 59개 + 흐름, 어긋나면 끝 코드 1
make smoke ARGS="--only /paper --no-flows"          # 일부 화면만, 쓰기 없이
make smoke ARGS="--no-flows --only /liquidity --block '*/api/liquidity*'"   # 음성 대조 — 실패로 끝나야 함
```

- 화면마다 보는 것: 문서 200 · 다른 주소(특히 `/login`)로 밀려나지 않음 · 콘솔 오류와 예외 0 · 예상 밖 HTTP 400 이상 0 · 네트워크 실패 0 ·
  오류 경계와 '찾을 수 없는 화면' 문구 없음 · `main h1` 있음 · 본문이 비지 않음. 값이 맞는지는 보지 않습니다. 경로 목록은
  `scripts/qa/ui-audit-routes.txt`, 경로별 예외는 `ui-smoke.js`의 `ROUTE_RULES` 한 곳(이유와 함께).
- 흐름: 13F 즐겨찾기 상한의 409 문구, QA-1031 (가)(다), QA-1008 '쓰기 뒤 다시 읽기' 순서, QA-1028 끝난 세션의 로그아웃(로그인 모드에서만).
  쓰기는 주소의 포트가 `.env.qa`의 화면 포트와 같고 화면의 빌드 정보가 `qa@`로 시작할 때만, 그때그때 여는 경로(로그인·로그아웃·가짜 CIK 즐겨찾기)만
  통과합니다. 씨앗 즐겨찾기 한 곳의 이름을 고치고 한 곳을 지우며, 씨앗을 다시 넣으면(매번 넣음) 처음 상태로 돌아옵니다.
- 대상은 QA 스택뿐입니다 — 다른 포트(로컬 3002)·다른 호스트는 스크립트가 끝 코드 2로 거절합니다. 스택이 옛 빌드면 그 뒤에 고친 결함의 흐름은
  실패하는 것이 맞습니다(다시 `up`으로 빌드한 뒤 봅니다). 결과 `smoke.json`은 임시 폴더(`--out`)에 두고 커밋하지 않습니다.
- 로그인 모드의 흐름(QA-1028 로그아웃)은 계정 표에 `.env.qa`의 계정이 있는 DB에서만 됩니다. 운영 백업을 복원한 QA DB는 계정이 운영 것이라 `.env.qa`로 로그인하지 못하고
  (운영자 계정은 계정이 하나도 없을 때만 만들어짐) 연기 시험이 '로그인하지 못했습니다'로 끝납니다. 그럴 때는 본 스택을 지우지 말고 잠시 멈춘 뒤 새 DB의 임시 스택에서 흐름만 봅니다 —
  `bash scripts/qa/qa-stack.sh compose stop` → `QA_PROJECT=my_macrodash_v2_qa_login bash scripts/qa/qa-stack.sh up` → `QA_PROJECT=my_macrodash_v2_qa_login make smoke ARGS="--flows-only"` →
  `QA_PROJECT=my_macrodash_v2_qa_login bash scripts/qa/qa-stack.sh down`(그 프로젝트의 볼륨만 지움) → 본 스택 `compose start`. 화면 전체(59개)는 본 스택에서 봅니다 — 새 DB(빈 저장본)의 임시 스택에서 화면 전체를 돌려 본 적은 없습니다.
- 보안 공지 상세(`/security/900001`)는 씨앗의 가짜 공지라 `make smoke`가 `security-seed.sql`도 넣습니다(QA-1044 — 전에는 새로 복원한 QA DB에서 이 화면이 404로 늘 실패). 씨앗은 자기 가짜 행만 지우고 다시 넣습니다.
- 순수 함수(인자·판정·가드) 시험은 `node --test scripts/qa/ui-smoke.test.js`이고 `make test-frontend`와 CI가 돌립니다.

### 성능·화면 측정 도구 (QA 스택)

모두 QA 스택(`bash scripts/qa/qa-stack.sh up` — 로그인 없는 모드 `QA_NO_LOGIN=1`도 됨)을 대상으로 합니다. 부하·장애·브라우저 시험은 로컬 스택(3002/8082/8002/5434)이나 운영 서버에 하지 않습니다(CLAUDE.md 절대 규칙).
결과 파일·캡처에는 화면 글이 들어 있어 커밋하지 않습니다(작업 폴더·임시 폴더에만).
한 서비스만 다시 빌드할 때는 띄울 때와 같은 모드 접두어로 `[QA_NO_LOGIN=1] bash scripts/qa/qa-stack.sh up frontend`(서비스 이름을 받음)를 씁니다 —
`qa-stack.sh compose build`로 따로 빌드하면 `up`이 넣는 빌드 정보(`qa@커밋`)가 빠져 연기 시험의 흐름이 쓰기 가드로 건너뛰고, 접두어가 다르면 다른 compose 파일 묶음으로 다시 만들어집니다.

| 알고 싶은 것 | 도구 | 쓰는 법 |
|---|---|---|
| 단발 API 응답 시간 | `ENV_FILE=.env.qa bash scripts/bench-api.sh` | 경로마다 7회 중앙값 |
| 여러 명이 함께 부를 때 | `bash scripts/qa/k6/core-get.sh` | 11경로 혼합 1·5·20·50명 + 컨테이너 자원 |
| 화면 점수(Lighthouse) | `bash scripts/qa/lighthouse.sh <출력 폴더> [N=3]` | 일곱 화면 N회 중앙값, 임시 폴더에서 실행, `BLOCK='*/api/info/sources*'`로 요청 막기 |
| 화면마다 API 요청·CLS·LCP·긴 작업·DOM 수 | `node scripts/qa/page-apis.js --base http://127.0.0.1:13002 --out <JSON>` | 데스크톱·모바일. `--routes <파일>`(기본 `ui-audit-routes.txt`), `--block`, `--rate 4`면 CPU 4배 감속, `--fulfill <JSON> --local live.priceRefreshSeconds=0`이면 외부가 막힌 QA에서 응답을 바꿔 끼워 '출처가 정상일 때'의 화면을 잼 — 합성 응답은 `python3 scripts/qa/perf-seed.py detail` |
| 경로마다 실행 문장 수·DB 시간 | `bash scripts/qa/sql-replay.sh <GET 목록> <폴더>` | |
| 외부가 응답하지 않을 때 붙잡히는 경로 | `[FRESH=each] bash scripts/qa/hang-test.sh <GET 목록>` | 외부 대기 상한을 볼 때는 `FRESH=each`로 경로마다 수집기·백엔드를 다시 띄워 기억·호스트 잠금을 비움, `TARGET=collector`면 수집기 `/live/…`를 바로 |
| 운영 규모 합성 자료 | `scripts/qa/perf-seed.py` | 보안 공지·버전 목록·13F 즐겨찾기, `feed`는 검색 피드 약 2,750줄, `detail`은 DB에 넣지 않는 합성 정상 응답 — 쓰는 법은 파일 머리 |
| 화면 안 이동 시간 | `node scripts/qa/nav-timing.js --base http://127.0.0.1:13002` | 감속 없음·CPU 4배 다섯 번 중앙값 |
| 처음 열 때 React가 그리는 컴포넌트·횟수 | `node scripts/qa/render-profile.js --base …` | 시간은 `next build --profile --no-mangling` 빌드에서만 |
| 화면 감사(12px·누름 자리·넘침·대비·알약) | `node scripts/qa/ui-audit.js --base http://127.0.0.1:13002 --widths 390,1024,1440 --out <작업 폴더>` | 의존성 없는 머리 없는 크롬, 로그인 없는 모드 스택에. `--only <경로 일부>`. 작업대 개편 전후 비교 — [화면 감사 기록](qa/2026-11-16-workbench-ui-audit.md) |
| 화면이 깨지지 않았는지(59개 + 흐름 다섯) | `make smoke` | 위 [브라우저 연기 시험](#브라우저-연기-시험-make-smoke) |

### 프레임 펼치기 재실행 대조 ([ADR 0057](adr/0057-frame-graph.md) 결정 9)

저장된 결정의 패킷을 운영 밖에서 전체 로드와 지도 모드로 다시 보내 견주는 도구입니다. 시험 범위의 코드(`FrameReplay`·`FrameReplayRunner`)라 운영 이미지에 들지 않고, `make test`에서는 돌지 않습니다
(시스템 속성 `frameReplay.dir`이 있을 때만).

1. **입력 받기(읽기만)**: `python3 scripts/qa/frame-replay-fetch.py --out backups/frame-replay` — 지금 프레임 판·설정 판과 그 판으로 보낸 Claude 결정의 패킷·사용량·응답을 폴더에 적습니다.
   폴더는 git이 보지 않는 곳이어야 하고(추적되는 자리면 멈춤), 화면에는 건수만 적습니다. 패킷은 결정 행의 해시와 글자가 맞는 것만 씁니다.
2. **팔 두기**: 그 폴더에 `arms.json`(`[{"name", "file": "arms/<파일>.json", "calls": ["DECISION", "INTRADAY"]}]` — `calls`는 그 팔을 보낼 호출 종류)과 후보 그래프 파일을 손으로 둡니다. 그래프 초안은 저장소에 넣지 않습니다.
3. **계획 보기(호출 없음 — 기본)**: `cd backend && mvn -o test -Dtest='FrameReplayRunner' -DframeReplay.dir=<폴더> [-DframeReplay.perGroup=N]` —
   계좌·호출 종류 묶음마다 최근 N건, 팔마다 보낼 건수, 시스템 프롬프트 크기, 어림 비용의 아래·위를 적습니다.
4. **부르기(비용 발생 — 사용자 승인 뒤에만)**: 위 명령에 `-DframeReplay.paid=call-the-api`를 붙이고 환경변수 `ANTHROPIC_API_KEY`를 준 셸에서 돌립니다. 셋 가운데 하나라도 없으면 부르지 않습니다.
   **부르기 전에 패킷 수·어림 비용·쓸 키를 보고하고 승인받습니다.** 결과는 그 폴더의 `out/<시각>/`에 남고(저장소 밖), 진행 기록에는 집계 숫자만 옮깁니다.
   운영과 같은 계정의 키라면 한도를 함께 쓰므로 정기 결정·장중 판단 시각을 피합니다. 연달아 세 번 실패하면 멈춥니다.

### CI와 같은 판(JDK 21)으로 재기

이 PC의 JDK는 25이고 CI는 Temurin 21입니다(CLAUDE.md '이 환경의 함정'). JDK 판에 따라 다른 컴파일 오류는 한쪽에서만 보입니다(`80db4ae` — 그때 맥 Homebrew JDK 27에서
익명 `LinkedHashMap` 안의 `Entry`가 `Map.Entry`로 풀린 이름 충돌). CI와 같은 판으로 재려면 저장소 전체를 풀고(백엔드 폴더만 풀면 `../db/migrations`·수집기 대조 파일이 없어 실패)
컨테이너에서 돌립니다. 테스트 DB는 로컬 postgres(5434)의 `macrodash_test`라 `make test-backend`와 겹쳐 돌리지 않습니다.

```bash
git archive HEAD | tar -x -C <임시>
docker run --rm --network host -u 1000:1000 -e HOME=/tmp -e TEST_DATABASE_URL=jdbc:postgresql://localhost:5434/macrodash_test \
  -v <임시>:/w -v $HOME/.m2:/m2 -w /w/backend maven:3.9-eclipse-temurin-21 mvn -B -Dmaven.repo.local=/m2/repository verify
```

### 시험 없는 자리 목록 (`make coverage`)

```bash
make coverage                                   # 세 묶음을 커버리지를 재며 돌리고 목록을 냄
make coverage PARTS="frontend"                  # 묶음 고르기 — collector · backend · frontend
make coverage PARTS="report"                    # 시험 없이, 남아 있는 보고서로 목록만 다시
make coverage PARTS="collector" PYTEST_ARGS="tests/test_store.py"   # 일부만(백엔드는 MVN_ARGS="-Dtest=…", 화면은 VITEST_ARGS="src/lib")
```

문턱값으로 막는 용도가 아니라 다음 시험을 어디에 쓸지 고르는 자료입니다 — `make test`와 CI는 부르지 않습니다.
'파일 · 안 지난 줄 범위'를 안 지난 줄이 많은 순서로 화면에 위 40개(`TOP=`)를 보이고, 전체는 `coverage-out/uncovered.md`에
적습니다(커밋하지 않음). 줄 커버리지가 못 보는 자리 — 모듈을 통째로 목으로 바꾼 화면 시험, 자기 시험 파일이 없는 훅 — 은
정적 목록으로 함께 냅니다.

- 수집기는 `coverage`(개발 의존성 — `requirements-dev.txt`), 화면은 `@vitest/coverage-v8`(vitest와 **같은 판**이어야 함 — vitest를 올릴 때 함께 올림),
  백엔드는 pom을 고치지 않고 JaCoCo를 명령줄 좌표로 부릅니다(판은 `scripts/coverage.sh`의 `JACOCO_VERSION`).
- 재지 못하는 것: 시험이 띄운 다른 프로세스 안의 코드(수집기), `npm run check`의 순수 함수 검사(vitest 밖).
- 커버리지를 재면 시험이 느려져 시간에 기대는 시험이 평소보다 흔들릴 수 있습니다. 시험이 실패한 묶음이 있으면 목록은 내되
  그 사실을 알리고 0이 아닌 코드로 끝납니다. 보고서가 없는 묶음은 '재지 않음'으로 적습니다.
- 시험 DB(`macrodash_test`)만 씁니다 — 주소의 DB 이름이 `_test`로 끝나지 않으면 시작하지 않습니다.

### 시험의 시간 한도 (QA-1037)

화면 시험의 한도는 전역 두 값뿐입니다 — 시험 하나 20초(`frontend/vitest.config.mts`의 `testTimeout`, 기본 5초)와 조건 대기
(`findBy…`·`waitFor`) 5초(`frontend/vitest.setup.ts`의 `asyncUtilTimeout`, 기본 1초).

- 한도는 고장 감시일 뿐입니다. 조건이 맞으면 바로 지나가므로 값을 올려도 통과 시간과 단언의 뜻은 그대로이고, 전체 시험을 여러 벌
  함께 돌릴 때(부하로 그리기가 늦어질 때) 기본 한도에 걸려 흔들리던 것만 막습니다.
- 시험·묶음·대기마다 한도를 따로 적지 않습니다(`{ timeout: 500 }` 같은 줄). '나타나지 않음'은 대기 한도를 줄여서가 아니라
  `queryBy…`로 확인합니다.
- 시간이 단언에 들어가는 시험은 걸린 시간 대신 일어난 일을 봅니다(예: `test_sidecar_request_cap.py`는 '드라이버를 끝내지 않았다'를
  2단계 정리 함수가 불렸는지로 판정). 한도를 올려도 실패하는 시험은 흔들림이 아니라 경합이므로 결함으로 적습니다.

### 테스트가 고정하는 것

단순 커버리지가 아니라 **한 번씩 틀렸던 규칙**을 고정합니다.

| 테스트 | 무엇을 막는가 |
|---|---|
| `DatasetsParityTest` | 데이터셋 이름이 Python과 Java에서 갈라지는 것 ("수집은 되는데 화면에 안 보임") |
| `AnalyticsMathTest` | 상관·국면·백테스트 계산이 표본 부족에도 숫자를 만들어내는 것 |
| `GuruAndRiskTest` | 위험 기여의 합이 포트폴리오 변동성과 어긋나는 것 |
| `SectorSeriesAlignmentTest` | 날짜와 종가 배열이 한 칸씩 밀리는 것 |
| `KstTest` | 서버 시간대(UTC) 때문에 날짜가 하루 어긋나는 것 |
| `StoreReaderNonBlockingTest` | 화면이 수집을 기다리게 되는 것 |
| `RouteInventoryTest` | 컨트롤러를 옮기다 경로가 빠지는 것, API.md와 실제 경로가 어긋나는 것 |
| `test_equities.py` | 모르는 종목 이름에 엉뚱한 티커가 붙는 것 |
| `marketCalendar.check.mts` | 공휴일과 거래소 휴장일을 혼동하는 것 |
| `useVisibleWake.test.ts`·`useShownOnce.test.ts`·`paperLive.test.tsx` | 아무도 보지 않는 탭(숨긴 탭·백그라운드로 연 탭)이 장중 시세를 읽어 수집을 깨우는 것(QA-154·156), 장중 카드 시험이 돌린 시각에 따라 갈리는 것(QA-155), 탭 복귀 읽기가 요청한 새 수집을 카드가 다음 간격까지 읽지 않는 것(QA-157·159 — 간격이 있을 때와 끄기), 실패한 한 번 더 읽기가 다음 응답의 새 수집 요청을 소모하는 것(QA-162·163 — 같은 문구로 연달아 실패해도) |
| `paperOverview.test.ts` | 마감 값이 아닌 잠정 줄(마감 + 15분 전 관측을 옮긴 줄·지난 값 보유가 든 줄)이 이전 값 표시 없이 보이는 것(QA-158·160), 한국 관측치 늦음(수집을 놓침)이 순자산 줄 단계에서 사라지는 것(QA-161) |
| `useApi.test.ts` | 자동 갱신 한 번 실패로 화면이 비는 것, 수동 새로고침이 세션 확인까지 다시 돌려 화면 상태가 초기화되는 것, 늦게 온 이전 응답이 화면을 되돌리는 것, 같은 문구로 연달아 실패하면 실패를 한 번씩 받지 못하는 것(`failedAt`, QA-163) |
| `ArchitectureRulesTest` | 계산 패키지가 스프링·JSON을 알게 되는 것, 컨트롤러가 저장소·수집기를 직접 부르는 것, 패키지 사이 순환(기반 패키지 포함, [ADR 0001](adr/0001-feature-modules-and-dependency-rules.md)) |
| `test_db_scripts.py` | 백업·복원이 실패를 성공으로 알리는 것, 복원이 반만 되는 것([ADR 0003](adr/0003-backup-and-restore.md)) |
| `test_restore_check.py` | 주 1회 복원 확인이 운영 컨테이너·볼륨에 닿거나 일회용 컨테이너를 남기는 것, 끊긴 덤프·빈 표·옛 자료를 정상으로 알리는 것, 실제 계좌 표의 건수·psql 오류 글이 알림·syslog에 실리는 것([ADR 0023](adr/0023-vultr-deployment.md) 덧붙임 2026-11-27) |
| `test_vultr_scripts.py` | 서버 배포가 한꺼번에 빌드하거나 실패를 성공으로 알리는 것, 서버 `.env`에 로컬 포트·PC 전용 값이 섞이는 것, 지난 백업을 다시 올리는 것, 방화벽 IP를 바꾸다 비상용 22 규칙이 사라지거나 API 키가 프로세스 인자에 남는 것([ADR 0023](adr/0023-vultr-deployment.md)) |
| `endpoints.test.ts` | 화면이 만든 API 주소가 깨지거나(인코딩) 문서에 없는 경로를 부르는 것 |
| `chartData.test.ts`·`SpreadSection.test.tsx` | 모르는 값을 0으로 채워 막대·변화량을 만드는 것 |

---

## 3. 기능을 하나 붙이기

데이터가 필요한 기능은 **네 계층을 순서대로** 지납니다.

### ① 무엇을 받을지 정의 — `collector/app/indicators.py`

티커·FRED 시리즈·COT 자산·기관 목록이 전부 여기 있습니다. 화면에만 추가하면
"왜 항상 비어 있지?"가 됩니다.

### ② 받아서 저장 — `collector/app/tasks/`(주제에 맞는 모듈) + `registry.py` + `catalog.py`

```python
# catalog.py — 저장본 이름 (백엔드와 같은 문자열이어야 합니다)
SNAP_MY_THING = "domain.my_thing"

# tasks/series.py 등 주제에 맞는 모듈
def task_my_thing() -> str:
    payload = my_service.collect(...)
    if not payload:
        raise EmptyResult("0건 — 기존 저장본 유지")   # 빈 결과로 덮지 않습니다
    store.put_snapshot(catalog.SNAP_MY_THING, payload)
    return "N건 수집"

# tasks/registry.py
ALL_TASKS = (..., Task("my_thing", "slow", task_my_thing, "설명"),)
```

`store.py`의 기대 목록(`expected`)에도 추가하면 `make status`에 나타납니다.

받아 보려 했는데 쓸 것이 없으면 `EmptyResult`(실패로 집계 — 상태 화면 경고)이고, **할 일이 없어 외부를 부르지 않은 실행**(받을 것이 없음·아직 때가
아님)은 `Idle`(`EmptyResult`의 하위 종류)로 끝냅니다 — 실행 기록은 정상(ok)이고 까닭은 상세 글로 남습니다(QA-996 — 할 일 없는 실행이 경고로 늘 떴음).
출처가 정해진 발표 시각 전에 '아직 없음'을 정상으로 답한 확인도 `Idle`입니다(금융위 시세 — 기준일 다음 거래일 13시 전, QA-997). 시각이 지나서도 없거나
오류가 섞이면 `EmptyResult`로 두어 늦은 출처를 경고로 알립니다.

Yahoo(yfinance)를 늘 부르는 태스크는 `Task(..., yahoo=True)`로 표시합니다 — 따로 둔 작업 스레드에서 돌아, Yahoo가 응답하지 않을 때
다른 태스크의 작업 스레드를 차지하지 않습니다(QA-255). `yf.download`에는 `session=yahoo.session()`을 넘깁니다(넘기지 않으면 yfinance가
태스크 예산을 보는 세션을 새 기본 세션으로 바꿈). 두 규약은 `collector/tests/test_yahoo_budget.py`가 확인합니다.

### ③ 계산 — `backend/.../analytics/`

**순수 함수로 작성하고 테스트를 여기에 붙입니다.** 저장소나 스프링에 의존하지
않게 두면 테스트가 빠르고 규칙이 분명해집니다.

```java
public final class MyMath {
    /** 설명. 표본이 부족하면 null (0으로 채우지 않습니다). */
    public static Double compute(List<Double> values) { ... }
}
```

### ④ 응답 조립 — `backend/.../feature/<기능>/` 서비스 + 컨트롤러

`Datasets.java`에 ②에서 정한 이름을 **똑같이** 적습니다.

```java
// Datasets.java
public static final String SNAP_MY_THING = "domain.my_thing";
```

`DatasetsParityTest`가 실제로 `catalog.py`를 읽어 대조하므로, 한쪽만 고치면
빌드가 깨집니다.

응답에는 신선도를 반드시 넣습니다.

```java
snapshot.get().putFreshness(out);   // collectedAtKst · ageSeconds · stale
```

엔드포인트는 메뉴에 맞는 기능 패키지의 컨트롤러에 붙입니다(`feature/macro/MacroController`·
`feature/institution/InstitutionController`·`feature/positioning/PositioningController`·
`feature/insight/AnalyticsController`·`feature/status/StatusController`, 출처가 따로인 것은
`FlowsController`·`PublicDataController`·`feature/toss/TossController`). 경로를 추가하면
`RouteInventoryTest`의 목록과 [API.md](API.md) 표에도 적어야 빌드가 통과합니다.
컨트롤러 하나가 서비스를 5개보다 많이 받으면 같은 테스트가 실패하니, 그때는 나눕니다.

### ⑤ 화면 — `frontend/src/…`

주소는 `lib/endpoints.ts`에 함수로 추가하고(테스트 CASES에도 한 줄), `useApi` 훅으로 읽습니다(브라우저에서 —
서버 컴포넌트 fetch는 쓰지 않음, [ARCHITECTURE §4-3](ARCHITECTURE.md)).
버튼으로 서버를 부르면 `useAsyncAction`, 데이터 가공은 `lib/`의 순수 함수로 두고 테스트합니다
([ADR 0004](adr/0004-frontend-layering.md)). 값이 없으면 `EMPTY`(`—`)로 그립니다 — 0으로 채우지
않습니다. 빈값·추정·이전 값 배지·출처 줄은 `components/patterns`가 그리므로 새 화면은 패턴을 씁니다.

**메뉴 추가**는 `lib/nav.ts`의 `TABS`에 한 줄입니다 — 왼쪽 나무 메뉴·빵부스러기·하단 탭·하위 메뉴 줄·브라우저 탭 제목·통합 검색이 이 표 하나를
씁니다. 운영자 전용·유료 화면이면 `lib/access.ts`의 `OWNER_ONLY_MENUS`·`PRO_MENUS`에도 넣습니다(경로 앞부분 일치라 그 아래
주소까지 함께 걸림). `nav.test.ts`·`access.test.ts`가 탭 표와 보이는 범위를 고정합니다. 새 API 경로는 백엔드 `AccessPolicy` 표에도(ADR 0010).

```
frontend/src/
├── app/(dashboard)/<경로>/page.tsx  라우트 — 새 화면은 screens 컴포넌트를 그리기만. 옛 화면(4단계에 옮김)은 섹션 파일까지 여기
├── components/ui/                 기본 조각(index.tsx) + Radix 감싼 Dialog·ConfirmDialog·Drawer·Toast·DropdownMenu·Tooltip과 머리 동작 영역 ActionBar(하위 경로로 가져옴, 배럴에 넣지 않음)
├── components/patterns/           화면 패턴(AssetRow·Hero·StatTile·DataTable·배지·Empty·KpiStrip·PropertyList·EntityHeader·SplitPane·MasterDetail·SectionIndex·InspectorFrame·Timeline·FilterList·HeatmapTable·ReadingGuide…) — `@/components/patterns` 배럴로만
├── components/charts/             Recharts 래퍼·비중 히트맵(WeightHeatmap — 표 히트맵 패턴의 감싸개) — 화면은 `@/components/charts`(index.tsx)에서만 가져옴
├── components/shell/              셸(나무 메뉴·상단바·빵부스러기·명령 팔레트·단축키 도움말·계정 메뉴·하위 메뉴 줄·하단 탭·빌드 정보)
├── components/screens/<탭>/       새 화면 조립(home·paper·detail·search·info …)
├── hooks/                         useApi·useAsyncAction·새로고침 신호 …
└── lib/                           순수 함수 — 서식·거래소 달력, 메뉴 표(nav)·검색 색인(search), 화면 모델(home·macroScreen·cotScreen·sectorScreen·institutionsScreen·consensusScreen·styleScreen·scorecardScreen·paperOverview·patterns…)·화면 절 주소(marketSections)·순차 팔레트 단계(heatmap)
```

화면 테스트 규칙:
- 테스트 파일은 `src/**/__tests__/**/*.test.{ts,tsx}`에만 둡니다(밖에 두면 vitest가 조용히 건너뜀). 파일마다 `afterEach(() => cleanup())`.
- `vitest.setup.ts`(모든 테스트 앞)는 jsdom에 없는 `matchMedia`·`ResizeObserver`·`scrollIntoView`·포인터 캡처의 "아무 일도 안 함" 스텁만
  둡니다(Radix·움직임 줄이기 확인용, 이미 있으면 덮지 않음). 동작을 봐야 하는 테스트는 그 안에서 `vi.stubGlobal`·prototype 대입으로 덮어씁니다.
- **네 상태**: 새 패턴은 값 있음·값 없음·추정·오래됨 렌더링 테스트를, 새 화면은 데이터 없음·일부 실패·추정·오래됨을 고정 응답으로
  보는 테스트를 갖습니다(예: `HomeScreen.test.tsx`·`paperOverviewStates.test.tsx`). 패턴 파일을 더하면 배럴과
  `patterns/__tests__/index.test.ts`의 목록에 함께 넣습니다(빠지면 그 테스트가 막음).
- **프레임 대역과 실제 차트**: `requestAnimationFrame`을 대역(시험이 직접 돌리는 큐)으로 바꾼 시험이 실제 Recharts 차트를 그리면, 뒷정리에서
  언마운트 뒤 대역에 남은 프레임을 한 번 돌려 비웁니다(`shell/__tests__/NavChartHoldQa601.test.tsx`의 `tidy`). 차트 저장소(redux-toolkit 자동 묶음)는
  알림마다 프레임과 100ms 대체 타이머(Node `setTimeout`)를 함께 걸어, 프레임이 돌지 않으면 그 타이머가 vitest의 환경 해제 뒤에
  `cancelAnimationFrame is not defined`로 터집니다 — 작업자 종료가 늦는 CI에서만 '처리되지 않은 오류'로 드러납니다(QA-974).
- **차트 mock**: 화면 테스트의 `vi.mock("@/components/charts")`는 내보내는 이름의 부분집합입니다. 화면이 charts의 새 이름(예:
  `LineChart`)을 쓰기 시작하면 그 화면을 그리는 테스트들의 mock에 이름을 더합니다. 하위 경로(`@/components/charts/LineChart`)로
  가져오면 mock이 걸리지 않으므로 화면은 늘 `@/components/charts`에서 가져옵니다. `@/lib/api`·`next/navigation` mock도 부분집합이라 같습니다.

---

## 4. 코드 규약

### 주석

```java
/**
 * 무엇을 하는가 (한 줄).
 *
 * <p>왜 이렇게 했는가 — 코드만 봐서는 알 수 없는 배경. 특히 "직관적인 방법을
 * 쓰지 않은 이유"를 적습니다.
 *
 * @param x 의미와 단위
 * @return  값의 의미. 언제 null인지
 */
```

- 코드를 그대로 옮긴 주석(`// i를 1 증가`)은 쓰지 않습니다.
- **값이 없을 때의 동작**은 반드시 적습니다 (이 프로젝트에서 가장 자주 틀리는 곳).
- 단위(%, %p, 조 달러, 억 원)를 적습니다.

### 숫자를 다룰 때

- 표본이 부족하면 `null`을 돌려주고 화면은 `—`로 그립니다. **0으로 채우지
  않습니다.**
- 추정치·대용값은 `isEstimated` / `isProxy` 플래그를 함께 내려보냅니다.
- 금액은 조·억 단위로 통일합니다 (`lib/format.ts`, `SnapshotTextService`).

### 파일이 커질 때

- 한꺼번에 나누지 않고, **고치러 들어간 파일**에서 그 부분만 떼어 냅니다. 옮길 때는
  동작을 바꾸지 않습니다(옮기는 커밋과 고치는 커밋을 나눕니다).
- 화면: 메뉴 페이지의 섹션은 같은 폴더의 파일로 둡니다 — 예: `macro/SpreadSection.tsx`,
  `radar/FlowPanels.tsx`. `page.tsx`에는 데이터 조회와 배치만 남깁니다(옛 화면 기준 — 새 화면의 섹션은 `components/screens/<탭>/`).
- 수집기: 태스크가 부르는 가공 단계는 별도 모듈로 둡니다 — 예: `macro_cards.py`
  (매크로 카드 보정). `tasks/`에는 "받아서 저장"만 남깁니다. 태스크는 주제별 모듈(`markets`·`series`·`filings`·
  `korea_public`·`toss`·`maintenance`)에, 목록은 `registry.py`, 실행·합치기·시간 상한은 `runner.py`에 둡니다.
  테스트가 모듈 전역(`store`·상수)을 바꿔 끼울 때는 그 이름을 실제로 쓰는 모듈(`tasks.toss` 등)을 대상으로 합니다.
- 아직 큰 파일(600줄 이상): `lib/types.ts`, `services/radar.py`, `store.py`,
  `components/charts/index.tsx`, `radar/page.tsx`. 다음에 손댈 때 같은 방식으로 나눕니다.

자세한 규칙은 [PRINCIPLES.md](PRINCIPLES.md)에 있습니다.

---

## 4-1. 수집기 의존성 바꾸기

`requirements.txt`는 직접 의존성만 고정하고, 간접 의존성(starlette·pydantic·urllib3 …)은 `constraints.txt`가
고정합니다. 이미지·CI는 둘을 함께 써서(`-c constraints.txt`) 같은 커밋이면 언제 빌드해도 같은 판을 받습니다.
`requirements.txt`를 바꾸면 `make constraints`로 다시 만들고 함께 커밋합니다 — 그대로 두면 판이 어긋나 설치가 실패합니다.
다시 만들면 다른 간접 의존성도 그날 판으로 움직입니다. 이미 `constraints.txt`에 고정된 패키지를 같은 판으로 직접 의존성에 올리기만 할 때는 다시 만들지 않고,
`constraints.txt` 머리말에 그 사실을 한 줄 적습니다(2026-11-05 `curl_cffi` 선례).

## 4-2. 의존성 보안 (Dependabot · 주간 의존성 점검 — [ADR 0053](adr/0053-weekly-server-maintenance.md) 단계 2)

- **Dependabot은 보안 PR만 엽니다**(`.github/dependabot.yml` — npm·maven·pip·github-actions, `open-pull-requests-limit: 0`, 생태계마다 한 PR로 묶음). 공시가 나오면 main을 향한 PR이 옵니다.
  사용자가 "의존성 PR 처리해 줘"라고 하면 세션이 그 가지를 받아 `make test`로 시험하고(pip이면 위 §4-1대로 `make constraints`), 한국어 커밋 메시지로 다시 커밋해 main에 반영한 뒤 PR을 닫습니다.
- **주간 의존성 점검**(`.github/workflows/deps-audit.yml`, 월 08:00 KST — Actions 화면에서 'Run workflow'로 손으로도): pip-audit(`constraints.txt`·`sidecar/pinned.txt` — Dependabot이 읽지 않는
  고정판), npm audit(운영 의존성 high 이상), Maven(`bash scripts/qa/dep-advisories.sh` — 끝 코드 0 공시 없음 · 1 공시 · 2 조회 실패). 확인하지 않은 공시가 있거나 점검이 오류로 끝나면 빨강이고
  GitHub이 메일로 알립니다(cron 줄을 마지막으로 고친 사람에게). push 때 도는 CI의 점검은 그대로 경고만 합니다.
- **확인하고 보류한 공시**는 `scripts/qa/dep-audit-ack.txt`에 한 줄씩(생태계 · 공시 번호 · 결함 번호 · 결정 날짜 · 까닭) — 빨강으로 만들지 않고 실행 요약에 매주 남깁니다.
  줄은 사용자가 보류를 정한 뒤에만 더하고, 판을 올리면 지웁니다(npm audit은 거르는 길이 없어 해당 없음).
- 주간 점검이 빨강이면 공시를 보고 고치거나(판 올림 — 위 Dependabot 처리와 같은 길), 사용자가 보류를 정하면 위 보류 목록에 한 줄. Dependabot 커밋을 그대로 main에 올리지 않습니다(CLAUDE.md '전달 방식').

## 5. Git

### 최신 코드 받기

```bash
make update && make up
```

`git pull`을 쓰지 마세요. 새 작업이 다른 브랜치에 있으면 아무것도 받지 않고
조용히 끝납니다. `make update`는 그 경우를 알려 줍니다.

### 브랜치 정리

```bash
git checkout main
git merge --ff-only origin/claude/<브랜치>
git push origin main
git push origin --delete claude/<브랜치>
git remote prune origin
```

### Git 문제 해결

| 증상 | 원인 / 해결 |
|---|---|
| `git push`가 `Permission to … denied` (403) | 저장소 권한이 아니라 **이 PC의 gh CLI에 저장된 GitHub 토큰**(git은 `gh auth git-credential`로 받음)이 만료됐거나 쓰기 권한이 없습니다. 이 저장소는 공개라 받기(`make update`)는 토큰 없이도 되고 push만 이 토큰을 씁니다 — 토큰 만료이거나 쓰기 권한(Contents: Read and write) 문제입니다. 아래 순서로 해결 |
| `refusing to allow a Personal Access Token to … workflow` | `.github/workflows/`를 고친 경우입니다. `gh auth refresh -h github.com -s workflow`로 토큰에 `workflow` 권한만 더하면 됩니다 |
| `Permission denied (publickey)` | 원격이 SSH인데 키가 없습니다. `git remote -v` 확인 후 HTTPS로 변경 |
| `make update`가 `수정 중인 파일이 있어 당기지 않았습니다` | `git status` 확인 후 `git restore <파일>`(버리기) 또는 `git stash`(보관) |
| `make update`가 `받지 못했습니다` + `untracked working tree files would be overwritten` | 받는 코드가 새로 만드는 파일과 같은 이름의, git이 추적하지 않는 파일이 이 폴더에 있습니다. 출력에 나온 파일을 다른 곳으로 옮기거나 지운 뒤 다시 `make update` |
| push는 안 되는데 코드는 최신 | 정상입니다. 받기와 올리기는 별개입니다. 화면 왼쪽 아래 버전이 최신이면 돌고 있는 코드는 최신이 맞습니다 |

**403 해결 순서**

```bash
# 1. 로그인 상태와 토큰 권한(repo·workflow) 확인
gh auth status

# 2. 만료됐거나 권한이 모자라면 다시 로그인(브라우저 또는 코드 입력)
gh auth login -h github.com -p https -s repo,workflow

# 3. git이 gh의 토큰을 쓰게(처음 한 번 — ~/.gitconfig에 credential.https://github.com.helper가 생김)
gh auth setup-git

# 4. 다시 push
git push origin main
```

### 이력 다시 쓰기 (2026-12-16)

2026-12-16에 모든 가지의 이력을 다시 썼습니다(커밋 작성자 정보 정리 — 커밋 내용은 그대로, 번호만 바뀜).

- 그 전에 문서·기록에 적힌 커밋 번호(`main@…`, QA 기록의 커밋 번호)는 다시 쓰기 전 번호라 지금 이력에는 없습니다. 날짜와 커밋 제목으로 찾습니다.
- 그 전에 만든 로컬 가지·작업 폴더(worktree)는 push하지 않습니다 — 옛 이력이 원격에 다시 올라갑니다. 필요한 커밋만 새 `main` 위로 옮깁니다(`git cherry-pick`).
- 커밋 이메일은 GitHub noreply 주소를 씁니다(`git config user.email`로 확인 — 새로 복제한 폴더에서는 다시 정함).
- 한 것(2026-12-16 17:11 KST 강제 푸시, 사용자 승인): 가지 64개·커밋 4,572개를 `git filter-repo`로 다시 쓰고 `--force-with-lease`로 보냈습니다(main 밖 63개는 한 묶음). 새 `main`은 `6bc8ba1f`
  (다시 쓰기 전의 끝 `6844a98f`는 지금 `a4062618`) — 그 위의 커밋 하나가 `.gitleaksignore`의 지문 45줄을 새 번호로 바꾸고 이 절을 더했습니다.
  보내기 전 확인: 가지마다 커밋 수·끝 판 내용이 같음, 작성자 이름·날짜·메시지 그대로(메시지 안의 커밋 번호는 새 번호로 — 나중 커밋을 가리킨 7곳은 옛 번호 그대로), 내용이 달라진 파일은 옛 시험 파일 하나,
  gitleaks 0건(옛 허용 목록이면 45건이 잡혀 검사가 살아 있음). 보낸 뒤: CI 6개 job 통과(백엔드 job은 Maven Central 429로 한 번 실패해 그 job만 다시 돌림), 서버는 `git reset --hard origin/main` 뒤 다시 배포.
- 겪은 것: CI 워크플로를 `gh workflow disable`로 끄고 가지 63개를 보낸 뒤 곧바로 다시 켰더니 그 가지들의 CI 실행 63건이 걸렸습니다(push가 뒤늦게 처리됨 — 모두 취소). 다음에 같은 일을 하면 끈 채로 몇 분 둡니다.
- 남은 것: 강제 푸시 뒤에도 GitHub은 옛 커밋을 번호로 보여 줍니다(12-16 17:12 KST에 옛 끝 커밋이 API로 열림) — 완전히 사라지려면 GitHub 지원의 정리가 필요합니다.
  옛 이력의 로컬 사본(되돌림용 묶음, 옛 번호 → 새 번호 지도)은 작업 PC의 추적하지 않는 폴더(`backups/`)에만 둡니다.

---

## 6. 자주 하는 실수

| 실수 | 증상 | 막는 장치 |
|---|---|---|
| `catalog.py`만 고치고 `Datasets.java`를 안 고침 | 수집은 되는데 화면에 안 보임 | `DatasetsParityTest` |
| 표본이 부족한데 0을 돌려줌 | 화면에 "0.00%"가 보합으로 읽힘 | 계산 테스트 |
| 운영 DB로 테스트 실행 | 수집한 데이터가 전부 사라짐 | `guardAgainstRealDatabase()` |
| `LocalDate.now()` 사용 | KST 00~09시에 날짜가 하루 어긋남 | `Kst.today()`를 쓰세요 |
| 화면에서 직접 외부 API 호출 | 오프라인에서 깨지고 출처 추적 불가 | 백엔드를 거치세요 |
| 값 배열과 날짜 배열을 따로 필터링 | 인덱스가 밀려 조용히 틀린 수익률 | `SectorSeriesAlignmentTest` |

---

## 7. Vultr 서버

운영본입니다(2026-11-03 02:30 KST에 AWS EC2([ADR 0019](adr/0019-aws-personal-deployment.md))에서 옮김, AWS 자원은 같은 날 삭제) — Vultr 서울 `my-macro-app`(vhf-2c-4gb, 24시간). 구성과 이유는 [ADR 0023](adr/0023-vultr-deployment.md), 작업 목록과 사용자 결정은
[Vultr 이전 명세](specs/2026-11-02-vultr-migration.md)에 있습니다. 모의 매매 정기 작업은 이 서버 한 곳에서만 돕니다(로컬 `.env`는 `PAPER_ENABLED=false`).
아래의 `<tailnet>`·`<서버 IP>`·`<버킷>`은 계정 고유 값입니다 — PC `.env`의 `TAILNET_DOMAIN`·`VULTR_SERVER_IP`, 서버 `.env`의 `AWS_BACKUP_BUCKET`.

### 접속 (Tailscale)

- 서버·PC·휴대폰이 같은 tailnet에 있습니다. 화면은 `https://my-macro-app.<tailnet>.ts.net` — 서버 `.env`의 `TAILNET_OWNER_LOGIN`과 같은 Tailscale 사용자면 로그인 없이
  운영자로 열리고(ADR 0023 결정 10), 비었거나 다른 사용자·비상용 포워딩이면 운영자 계정 `OWNER_EMAIL`로 로그인합니다. 서버의 `tailscale serve`가
  HTTPS(Tailscale이 받는 인증서)를 끝내고 `127.0.0.1:8201`의 caddy로 넘깁니다. 공개 인터넷에 열린 TCP 포트는 없습니다(잠금화면도 없음).
  Tailscale 신원은 요청의 호스트가 허용 출처(`FRONTEND_ORIGIN`)의 호스트 — `localhost`·`127.0.0.1`·Tailscale 주소, 포트는 가리지 않음 — 일 때만 인정합니다(QA-383).
  다른 이름으로 온 요청은 신원 헤더가 있어도 로그인 화면이고(이메일·비밀번호 로그인은 그대로), 백엔드 로그에 '신원 헤더가 왔지만 …' 경고가 10분에 한 번 남습니다.
  배포 뒤 확인과 되돌리는 법은 ADR 0023 결정 10의 개정 문단.
- 셸: `ssh ubuntu@my-macro-app`(Tailscale SSH). WSL처럼 MagicDNS 이름에 저장된 호스트 키가 없으면 tailnet 주소(`getent hosts my-macro-app`)로 붙습니다.
- 비상용(Tailscale이 막혔을 때): `ssh -i ~/.ssh/id_ed25519_vultr ubuntu@<서버 IP>` — 방화벽 22는 PC 공인 IP/32만. 화면은 같은 명령에
  `-L 8201:127.0.0.1:8201`을 붙여 <http://localhost:8201>. 둘 다 막히면 Vultr 콘솔의 웹 콘솔.
- PC 공인 IP가 바뀌면: Vultr 콘솔(Account → API → Access Control)에서 API 키의 허용 IP를 먼저 고친 뒤 `bash scripts/vultr/firewall-pc-ip.sh`
  (22 규칙을 지금 IP/32로 — 새 규칙을 넣은 뒤 옛 규칙을 지움). 상태·주소는 `bash scripts/vultr/instance.sh status`.

### 서버 만들기 (처음 한 번 — 2026-11-02·03에 끝남)

명세 §0에 적은 순서입니다. 인스턴스(cloud-init = `scripts/vultr/bootstrap.sh`) → 방화벽 그룹(22/tcp PC IP/32, 41641/udp v4·v6) → Tailscale
(`scp scripts/vultr/tailscale-up.sh root@<서버 IP>:/root/` 뒤 `printf '%s\n' "$TAILSCALE_AUTH_KEY" | ssh root@<서버 IP> bash /root/tailscale-up.sh` — 키는 stdin) →
GitHub 읽기 전용 배포 키(서버 ubuntu `~/.ssh/id_ed25519_github`, `~/.ssh/config` Host `github-v2`) → 백업용 IAM 사용자 키(서버 ubuntu `~/.aws/credentials`, 600).
토스 허용 IP에 서버 IP를 등록합니다.

### 서버 .env 전달

서버 `.env` = 로컬 `.env`에서 옮기는 줄 + 서버에만 있는 줄([.env.vultr.example](../.env.vultr.example)). 다시 전달할 때 서버에만 있는 줄은 PC를 거치지 않고
서버의 지금 `.env`에서 그대로 이어 붙입니다(OPS-1) — 토스 키(`TOSS_CLIENT_ID`·`TOSS_CLIENT_SECRET`)는 서버 밖에 두지 않고(아래 '실제 매매 켜기' 점검표),
텔레그램·Tailscale 신원·토스 스위치·실제 매매 여섯 줄·브라우저 비밀도 서버에서만 정한 값이기 때문입니다. 값은 화면·로그에 찍지 않습니다.

```bash
# PC(저장소 최상위) — 로컬에서 옮길 줄만 걸러(서버에 적지 않는 이름과 서버 전용 이름을 모두 뺌) Tailscale SSH의 stdin으로 보내고 지웁니다.
# 서버는 지금 .env를 .env.bak-<UTC 시각>(600)으로 떠 둔 뒤, 받은 줄 뒤에 지금 .env의 서버 전용 줄을 그대로 붙여 한 번에 바꿉니다(mv).
tmp="$(mktemp)" && grep -Ev '^[[:space:]]*(export[[:space:]]+)?(DATABASE_PORT|BACKEND_PORT|COLLECTOR_PORT|FRONTEND_PORT|LOCAL_NO_LOGIN|FRONTEND_ORIGIN|PUBLIC_URL|AWS_INSTANCE_ID|ORIGIN_SECRET|GATE_[A-Z0-9_]*|VULTR_[A-Z0-9_]*|TAILSCALE_[A-Z0-9_]*|TAILNET_DOMAIN|COMPOSE_FILE|AWS_BACKUP_BUCKET|PUBLIC_ORIGIN|PAPER_KR_START_DATE|PAPER_ENABLED|COOKIE_SECURE|TAILNET_OWNER_LOGIN|TELEGRAM_[A-Z0-9_]*|TOSS_CLIENT_ID|TOSS_CLIENT_SECRET|TOSS_ACCOUNT_ENABLED|TOSS_TRADING_[A-Z0-9_]*|REAL_TRADE_ENABLED|ASK_[A-Z0-9_]*|BROWSER_[A-Z0-9_]*|POLITE_FETCH_ENABLED|BUILD_CACHE_MAX|DISK_WARN_PCT|DISK_CRIT_PCT)=' .env > "$tmp" \
  && ssh ubuntu@my-macro-app 'set -eu; cd ~/My_macro_dashboard_v2; [ -f .env ] || { echo "✗ 서버 .env가 없습니다 — 처음 한 번은 아래 뼈대부터 만듭니다" >&2; exit 1; }
umask 077; b=".env.bak-$(date -u +%Y%m%d-%H%M%S)"; cp -p .env "$b"; cat > .env.new; printf "\n" >> .env.new
grep -E "^[[:space:]]*(export[[:space:]]+)?(COMPOSE_FILE|AWS_BACKUP_BUCKET|PUBLIC_ORIGIN|PAPER_KR_START_DATE|PAPER_ENABLED|COOKIE_SECURE|TAILNET_OWNER_LOGIN|TELEGRAM_[A-Z0-9_]*|TOSS_CLIENT_ID|TOSS_CLIENT_SECRET|TOSS_ACCOUNT_ENABLED|TOSS_TRADING_[A-Z0-9_]*|REAL_TRADE_ENABLED|ASK_[A-Z0-9_]*|BROWSER_[A-Z0-9_]*|POLITE_FETCH_ENABLED|BUILD_CACHE_MAX|DISK_WARN_PCT|DISK_CRIT_PCT)=" .env >> .env.new || true
gone=; for n in $(sed -nE "s/^[[:space:]]*(export[[:space:]]+)?([A-Za-z_][A-Za-z0-9_]*)=.*/\2/p" .env | sort -u); do grep -Eq "^[[:space:]]*(export[[:space:]]+)?$n=" .env.new || gone="$gone $n"; done
chmod 600 .env.new && mv .env.new .env && echo "✓ 서버 .env를 바꿨습니다(이전 판 $b — 배포를 확인한 뒤 지움)"
[ -z "$gone" ] || echo "경고: 새 .env에 없는 이름:$gone — 서버에만 둔 줄이면 $b에서 그 줄을 다시 붙입니다"' < "$tmp"; rm -f "$tmp"
```

```bash
# 처음 한 번(서버에 .env가 없을 때)만 — 서버 전용 줄의 뼈대를 만든 뒤 위 명령을 돌립니다. <버킷>은 백업 버킷 이름
printf 'COMPOSE_FILE=docker-compose.yml:compose.vultr.yml\nAWS_BACKUP_BUCKET=%s\nPUBLIC_ORIGIN=https://my-macro-app.%s\nPAPER_KR_START_DATE=2026-10-30\n' "<버킷>" "$(grep '^TAILNET_DOMAIN=' .env | cut -d= -f2-)" \
  | ssh ubuntu@my-macro-app 'set -eu; cd ~/My_macro_dashboard_v2; [ ! -e .env ]; umask 077; cat > .env'
```

- PC가 거르는 이름은 두 갈래입니다. **서버에 적지 않는 이름**(포트 네 줄·`LOCAL_NO_LOGIN`·`FRONTEND_ORIGIN`·`PUBLIC_URL`·옛 AWS 공개 주소용 값·PC 전용 `AWS_INSTANCE_ID`·`VULTR_*`·
  `TAILSCALE_*`·`TAILNET_DOMAIN` — `deploy.sh`가 막는 이름)과 **서버 전용 이름** — `COMPOSE_FILE`·`AWS_BACKUP_BUCKET`·`PUBLIC_ORIGIN`·`PAPER_KR_START_DATE`(한국 출발일),
  `PAPER_ENABLED`·`COOKIE_SECURE`(로컬의 `false`는 옮기지 않음 — 서버는 비우면 켜짐·Secure, 정비 때 서버에서 일부러 적은 값은 그대로 남음),
  `TAILNET_OWNER_LOGIN`·`TELEGRAM_*`, 토스 키 `TOSS_CLIENT_ID`·`TOSS_CLIENT_SECRET`, `TOSS_ACCOUNT_ENABLED`, 실제 매매 여섯 줄 `TOSS_TRADING_*`·`REAL_TRADE_ENABLED`, 문답 `ASK_*`(텔레그램 문답 두 줄은 `TELEGRAM_*`에 듦), `BROWSER_*`, `POLITE_FETCH_ENABLED`(차단 통과 수집 멈춤 — ADR 0035),
  `BUILD_CACHE_MAX`·`DISK_WARN_PCT`·`DISK_CRIT_PCT`(빌드 캐시 상한·디스크 알림 임계 — 아래 '디스크').
  서버 전용 이름은 서버의 지금 값을 그대로 이어 붙이므로, 실제 매매를 켠 채 다시 전달해도 서버 스위치·한도·토스 키가 그대로입니다
  (예전 절차는 서버 `.env`를 통째로 덮어써, 로컬의 빈 줄 때문에 토스 키가 빈 값이 되면 수집기가 알림 없이 키 없음(`not-configured`)으로 주문 전에 막힐 수 있었음).
- 텔레그램 봇은 다섯 개입니다(알림 넷 2026-11-08, 문답 하나 2026-12-22) — 운영 `TELEGRAM_BOT_TOKEN`, 미국 모의 `TELEGRAM_US_BOT_TOKEN`, 한국 모의 `TELEGRAM_KR_BOT_TOKEN`, 실제 계좌·ISA `TELEGRAM_ACCOUNT_BOT_TOKEN`, 문답 `TELEGRAM_ASK_BOT_TOKEN`. 대화방은 `TELEGRAM_CHAT_ID` 하나를 함께 쓰고, 토큰이 빈 알림은 운영 봇으로 갑니다. 문답 봇만 글을 받으며(`TELEGRAM_ASK_ENABLED=true`일 때), 토큰이 비면 운영 봇으로 넘어가지 않고 받지 않습니다. 새 봇은 텔레그램에서 시작(Start)을 눌러 둬야 메시지를 받습니다.
- 문답 켜기([ADR 0059](adr/0059-ask.md)·[ADR 0060](adr/0060-ask-account-cards.md) · 순서와 볼 것은 [켜기 절차](specs/2026-12-24-ask-enable.md) — 스위치마다 따로, 그때 사용자 확인): 서버 `.env`에 적고 `deploy.sh`.
  - 웹 문답 `ASK_ENABLED=true`.
  - 텔레그램 문답: BotFather에서 새 봇을 만들고(그룹 초대 끔) 그 봇에서 Start를 누른 뒤 `TELEGRAM_ASK_BOT_TOKEN`과 `TELEGRAM_ASK_ENABLED=true`. 로그의 '텔레그램 문답 켜짐'을 확인하고 도움말(`/help`)부터 보냅니다.
    켜기 10분 전보다 먼저 보낸 글(Start 포함)에는 답하지 않고, 자유 질문은 `ASK_ENABLED`도 켜져 있어야 답합니다. 같은 토큰을 다른 곳에서 받으면 409로 서로 끊기고, 2분을 넘기면 운영 봇이 한 번 알립니다.
    토큰이 거절되면(401·404) 받기를 멈추고 운영 봇이 한 번 알리며, 토큰을 고쳐 다시 배포해야 이어집니다. 끄기는 `false` 뒤 재배포, 급하면 BotFather에서 이 봇의 토큰만 해지합니다.
  - 계좌 카드 `ASK_ACCOUNT_CARDS_ENABLED=true`(사용자가 적음). 켠 뒤 에이전트는 다섯 주제의 `topic`과 `state`만 확인하고 `rows`·`tables`는 출력하지 않습니다. 금액이 맞는지는 사용자가 화면에서 봅니다.
- 서버 전용 이름을 새로 만들면 위 두 목록(PC의 `grep -Ev`, 서버의 `grep -E`)에 같이 더합니다. 지금 `.env`에 있던 이름이 새 `.env`에서 빠지면 이름만 '경고'로 찍습니다 —
  서버에만 둔 줄이면 백업에서 그 줄을 다시 붙입니다. 로컬 `.env` 끝 줄에 줄바꿈이 없어도 서버가 줄바꿈을 하나 넣고 이어 붙입니다.
- 바꾼 값은 다시 배포해야 컨테이너에 들어갑니다(`bash scripts/vultr/deploy.sh` — 실제 매매가 꺼져 있지 않으면 한국 거래 창 밖에서). 백업 `.env.bak-*`에는 비밀값이 있어
  배포를 확인한 뒤 지웁니다(`rm ~/My_macro_dashboard_v2/.env.bak-*`).
- `TAILNET_OWNER_LOGIN`은 운영자의 Tailscale 로그인 이름입니다(계정 고유 값 — 서버 `.env`에만). 값을 화면에 찍지 않고 서버에서 덧붙입니다:
  `v="$(tailscale status --json | python3 -c 'import json,sys; d=json.load(sys.stdin); print(d["User"][str(d["Self"]["UserID"])]["LoginName"])')" && printf '\nTAILNET_OWNER_LOGIN=%s\n' "$v" >> ~/My_macro_dashboard_v2/.env`
  (서버를 운영자 계정으로 tailnet에 넣었을 때 — 태그 기기면 PC에서 같은 명령으로 읽음) 뒤 `bash scripts/vultr/deploy.sh`. 로그에는 켜졌다는 경고 한 줄만 남습니다(값은 남기지 않음).

### 브라우저 컨테이너 켜기 (차단 통과 수집 계층의 계층 2 — ADR 0026)

브라우저 컨테이너(`browser`)는 배포하면 늘 뜨지만, 서버 `.env`에 주소와 공유 비밀이 둘 다 있을 때만 수집기가 부릅니다. 비밀은 서버에서만 만듭니다(값을 화면에 찍지 않음).

```bash
# 서버(ubuntu) — 처음 한 번. 그 뒤 다시 배포
printf '\nBROWSER_FETCH_URL=http://browser:8191\nBROWSER_FETCH_TOKEN=%s\n' "$(openssl rand -hex 24)" >> ~/My_macro_dashboard_v2/.env
bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh
```

- 확인: `docker compose exec -T browser python -c "import urllib.request; print(urllib.request.urlopen('http://localhost:8191/health').read().decode())"` —
  `tokenConfigured`가 `true`. 계층 2를 쓴 실행은 상태 화면의 그 태스크 기록에 `계층 browser`로 보입니다.
- 끄려면 서버 `.env`의 `BROWSER_FETCH_URL` 줄을 지우고 다시 배포합니다(컨테이너는 떠 있되 불리지 않음).
- Chrome이 뜨지 않으면(`docker compose logs browser`에 샌드박스 오류) 서버 `.env`에 `BROWSER_SANDBOX=false`를 적고 다시 배포한 뒤 ADR 0026에 기록합니다 —
  호스트가 컨테이너의 사용자 네임스페이스를 막는 경우입니다.
- 메모리: `docker stats --no-stream`으로 `browser`(상한 1g)와 `collector`를 함께 봅니다. 수집기·백엔드가 밀리면 끕니다.
- 나가는 길 확인(ADR 0026 덧붙임 '브라우저의 나가는 길', QA-414): Chrome은 컨테이너 루프백의 필터 프록시로만 나갑니다. 배포가 주에 한 번(ISO 주가 바뀐 뒤 첫 배포 —
  배포 끝 요약의 'Chrome 새로 받기 주기 값'이 바뀐 배포) Chrome 안정판을 새로 받고(QA-1004), 그 앞의 층이 바뀐 배포에서도 주기 값과 상관없이 새로 받습니다 — 베이스 이미지,
  드라이버의 Node(`node:24-slim`의 새 판 — ADR 0026 덧붙임 '브라우저 드라이버의 Node.js를 공식 이미지에서 가져옴'), `sidecar/pinned.txt`. 배포 로그의 browser 빌드에서
  `patchright install` 줄이 `CACHED`가 아니면 새로 받은 것입니다. CI의 확인은 push 때 받은 판만 보고 `/health`는 브라우저를 띄우지 않으므로, 배포가 끝에 새 이미지로 실제 Chrome을 띄워
  봅니다(`scripts/vultr/browser-check.sh` — 주간 유지보수의 빌드도 같은 길). 망이 없는 새 컨테이너에서 그 안의 루프백 서버만 쓰고(외부 요청 없음, 돌고 있는 `browser`를 건드리지 않음), 20~30초 걸리며
  메모리를 1g까지 씁니다. 내용이 같은 이미지가 이미 통과했으면 건너뛰고, 여유 메모리가 1GB 미만이면 돌리지 않습니다. 배포 출력에서 볼 줄:
  - `✓ 브라우저 이미지의 실제 Chrome 확인 …개 통과` — 할 일 없음.
  - `경고: 브라우저 이미지의 실제 Chrome 확인 실패` — 배포는 끝났고 화면·모의 매매는 그대로지만 계층 2를 쓰는 출처의 수집이 실패할 수 있습니다. 실패한 줄이 함께 나오고 전체 출력은 `backups/.browser-check.log`(소유자만).
    한 번 더 돌려 봅니다: `cd ~/My_macro_dashboard_v2 && bash scripts/vultr/browser-check.sh`(지금 이미지의 마지막 결과만 보려면 `--summary`, 통과한 이미지를 다시 보려면 `--force`).
  - `경고: 브라우저 이미지를 확인하지 못했습니다` — 적힌 까닭(메모리·다른 확인이 돌고 있음 등)이 풀린 뒤 같은 명령으로.
  되풀이해 실패할 때 그 줄이 `5.`·`7.`·`8.`이면 Chrome이 WebRTC·이름 풀이 스위치를 바꾼 것입니다(`collector/sidecar/driver.py`의 `EGRESS_ARGS`).
  `9.`가 실패하면 요청의 강제 상한(아래)이 그 Chrome 판에서 듣지 않는 것입니다 — 그 요청의 Chrome을 명령줄의 프록시 인자로 찾지 못했거나(`collector/sidecar/reap.py`),
  끝내도 드라이버의 호출이 돌아오지 않는 경우입니다. 그 판에서는 붙잡는 페이지 하나가 계층 2를 멈출 수 있습니다(고치기 전과 같은 상태) — 끄려면 위의 `BROWSER_FETCH_URL` 줄.
  실패 줄이 없이 '끝까지 돌지 못함'이면 드라이버나 Chrome이 뜨지 않았거나 도중에 죽은 것이고(새 Node·Chrome 판부터 의심), 종료 코드 124·137이면 시간 상한이나 메모리로 끊긴 것입니다.
  서버 `.env`에 `BROWSER_SANDBOX=false`를 둔 경우에는 확인도 같은 설정으로 돕니다(줄은 이 꼴 그대로 — 앞에 `export`나 빈칸을 붙이면 컨테이너는 읽고 이 확인은 읽지 못합니다). 운영 중 막은 목적지는 `docker compose logs browser`의 `막은 목적지: 호스트` 줄입니다.
- Chrome을 급히 올릴 때(보안 공지가 Chrome을 '해당'으로 알렸는데 주가 바뀌기 전): 서버에서
  `cd ~/My_macro_dashboard_v2 && docker compose build --pull --build-arg CHROME_REFRESH=manual-$(date -u +%Y%m%d%H%M) browser && docker compose up -d --no-deps browser`
  (값은 지난 빌드와 다르기만 하면 됩니다 — Chrome 설치 층만 다시 만듦). 그 뒤 `bash scripts/vultr/browser-check.sh`로 새 이미지를 확인하고(이 길은 배포를 거치지 않아 저절로 돌지 않음), 올라간 판은 `bash scripts/vultr/inventory.sh` 뒤 화면 `/security`의
  버전 목록에서 봅니다. 다음 정기 배포는 그 주의 값으로 한 번 더 새로 받습니다.
- 요청의 강제 상한(ADR 0026 덧붙임 '요청 하나의 강제 상한', QA-416): 페이지가 브라우저를 붙잡아도 요청 하나는 100초에 끝나고(그 요청의 Chrome을 끝냄), 그 실행만
  실패합니다. `docker compose logs browser`에 `받지 못함: 요청 상한(100초)을 넘겨 브라우저를 끝냄: 호스트`가 남습니다 — 같은 호스트가 되풀이되면 그 출처의 페이지가
  원인입니다. `정리가 끝나지 않음`(오류)이 보이면 끝내지 못한 것이 남은 것이니 `docker compose restart browser`로 다시 띄웁니다.
- 서버 자신의 공인 주소로 듣는 것 확인(ADR 0026 덧붙임의 남은 위험 — 그 주소는 '전역'이라 브라우저 컨테이너에서 닿고, 그 트래픽은 클라우드 방화벽을 지나지 않음):
  `ss -ltnH | awk '$4 !~ /^(127\.|\[::1\])/'` — 듣는 주소가 tailnet 주소(100.64.0.0/10·`fd7a:`)뿐이면 됩니다. `0.0.0.0`·`*`·`[::]`·공인 주소로 듣는 줄(보통 sshd의 22)이
  컨테이너에서 닿는 것입니다. 닫으려면 그 서비스를 tailnet·루프백 주소에만 듣게 하거나 망 수준 방화벽(계획서 D-11의 (가))을 둡니다 — 서버 설정이라 결정 뒤에.

### 배포

배포 창 — 아래를 피해 고릅니다(시각은 정해 둔 곳에서 읽음 — 모의 매매 설정의 시각은 숫자를 외우지 말고 지금 설정을 봅니다):

| 피할 것 | 언제 | 정해 둔 곳 |
|---|---|---|
| 한국 거래 창(실제 매매가 꺼져 있지 않으면 `deploy.sh`가 멈춤) | 평일 08:45~15:35 KST, 장 시간 변경일은 `kr.calendar.openTimeOverrides` | 아래 '배포' 둘째 항목 |
| 미국 정규장(장중 감시·고정 장중 판단) | 09:30~16:00 ET — KST로 23:30~06:00(서머타임 22:30~05:00). 조기 폐장일(독립기념일 전날·추수감사절 다음 날·12-24)은 13:00 ET 마감 | `backend/…/analytics/UsMarketCalendar.java`(휴장일·`closeTime`) |
| 정기 결정·장중 판단 고정 시각·마감 브리핑 | 설정 `decisionTimeKst`·`decisionBeforeOpenMinutes`·`intradayFixed`·`intradayFixedTimes`·`briefing.afterCloseMinutes`(한국은 `kr.`) | [ADR 0039](adr/0039-fixed-intraday-preopen-briefing.md), 화면의 모의 매매 설정 |
| 주간 복기 | 일요일 21:00(미국)·22:00(한국) KST | `backend/…/feature/paper/PaperReviewJob.java` |
| 서버 cron | 백업 매일 08:00·일 23:00 · 재부팅 점검(디스크 점검 포함) 16:10 · 버전 목록 16:20·07:20 · 백업 복원 확인 토 09:30 · 주간 유지보수 토 17:30(KST) · 할 일 알림(예약한 날만 — 글만 보냄, 이미 한 일은 건너뜀) | 아래 '백업'·'재부팅 뒤 확인'·'디스크'·'버전 목록'·'백업 복원 확인'·'주간 유지보수'·'할 일 알림' |

```bash
git clone git@github-v2:Jinyoung-Kang/My_macro_dashboard_v2.git ~/My_macro_dashboard_v2   # 서버(ubuntu), 처음 한 번 — 폴더 이름 고정
bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh
```

- 순서: main fast-forward → 버전 → backend → frontend → collector → browser → caddy 하나씩 빌드(4 GB — caddy는 공식 이미지 위에 OS 패키지 층 하나, `deploy/vultr/caddy.Dockerfile`) → postgres 이미지 받기 → 배포 전 DB 덤프 → 기동 → 스키마 → caddy 다시 만들기 → 정리 → 새 browser 이미지의 실제 Chrome 확인(위 '나가는 길 확인' — 실패해도 경고만).
- PC에서 돌릴 때: 빌드가 수 분 걸리므로 넉넉한 시간 제한으로 뒤에서 돌리고 로그를 읽습니다 —
  `timeout 2400 ssh -o BatchMode=yes -o ServerAliveInterval=30 ubuntu@<tailnet 주소> 'bash ~/My_macro_dashboard_v2/scripts/vultr/deploy.sh' > <로그> 2>&1`.
  ssh가 도중에 끊기면 배포도 멈춰, 아래 가드로 멈춘 때처럼 서버 폴더는 새 `main`인데 컨테이너는 옛 이미지입니다 — 다시 배포하면 됩니다.
  `bash scripts/vultr/deploy.sh --no-fetch`는 코드를 받지 않고 서버 폴더의 판 그대로 다시 빌드·기동합니다(서버에서 고친 파일이 없고 `main`일 때만 — 주간 유지보수가 이 길만 씀, ADR 0053).
  겹쳐 돌지 않게 `backups/.deploy.lock`을 쥐고(다른 배포나 주간 유지보수가 돌면 멈춤), 성공한 끝에 그 커밋을 `backups/.last-deploy-ok`에 남깁니다.
  이미지 안 OS 패키지 층(backend·frontend·caddy `apk upgrade`, collector·browser `apt-get upgrade`)은 `--build-arg OS_PKG_REFRESH`(기본 ISO 주 — 환경변수로 바꿈)가 바뀐 뒤 첫 빌드에서 새로 만들어집니다
  (층 캐시가 있으면 `--pull`도 그 층을 다시 쓰기 때문 — QA-263의 남은 한계, ADR 0053). 끝 요약에 그 값이 한 줄 나옵니다.
  기동 확인이 실패해도(5분 안에 건강해지지 않은 서비스가 있음) 스키마 적용과 caddy 다시 만들기는 마친 뒤 0이 아닌 값으로 끝나고, 건강하지 않은 서비스를 표로 알립니다(QA-369).
  서버 `.env`에 적지 않는 이름(옛 AWS 공개 주소용 값·PC 전용 `VULTR_*`·`TAILSCALE_*` 포함)이 있으면 멈추고,
  `PAPER_ENABLED=false`가 있으면 운영본의 정기 작업(리스크 점검·결정·체결)이 꺼진 채 뜬다고 '주의'를 찍고(끝 요약에도 다시) 계속합니다 —
  정비 때 일부러 끈 것이 아니면 그 줄을 지우고 다시 배포합니다. 없으면 '참고: 모의 매매 정기 작업 켜짐' 한 줄입니다(QA-194).
- 실제 매매([ADR 0028](adr/0028-real-trade-mirror.md))가 꺼져(OFF) 있지 않고 — 켜짐(LIVE)뿐 아니라 끄는 중(STOPPING)·이상 멈춤(HALTED)도 이 기능의 미체결 취소를
  보내므로 셈(OPS-5) — 지금이 한국 거래 창(평일 08:45~15:35 KST — 정규장 전체: 시가 맞추기·개장 10분 뒤 맞추기·장중 스탑 매도·종가, ADR 0033)이면 코드를 받기 전에 멈추고(서버 폴더와 돌던 컨테이너 그대로 — QA-1015, 받는 사이 창에 들어왔으면 빌드 전에 멈춤. 장 시간 변경일 — 모의 설정 `kr.calendar.openTimeOverrides`에 오늘이 있으면 개장 −15분 ~ 마감 +5분, 예 수능 10:00~16:30은
  09:45~16:35. 그 설정을 읽지 못했거나 모양이 틀리면 보수 창 평일 08:45~16:35), 빌드하는 동안 창에 들어왔으면
  기동 직전에 멈춥니다(돌던 컨테이너 그대로). **빌드 실패나 빌드 전·기동 직전 가드로 멈췄으면 서버 폴더는 이미 새 `main`인데 컨테이너는 옛 이미지입니다** —
  스키마 파일은 수집기 이미지 안에 있어(QA-1036, [ADR 0008](adr/0008-backend-owned-tables-and-scheduled-jobs.md) 덧붙임) 그 사이 수집기가 다시 떠도(재부팅·메모리 상한 뒤 자동 재시작·`docker compose restart collector`)
  옛 이미지가 아는 번호만 적용합니다 — 서버 폴더를 되돌리거나 수집기 재기동을 피할 필요가 없고, 창이 지난 뒤 다시 배포하면 됩니다.
  (예전에는 수집기가 호스트의 `db/migrations`를 마운트해 보고 있어, 다시 배포하기 전에 수집기가 다시 뜨면 새 스키마를 옛 코드 아래에서 적용했습니다 — QA-1015의 절차.)
  **이 변경(QA-1036)을 서버에 처음 배포하는 한 번은 옛 위험이 그대로입니다** — 돌던 수집기 컨테이너는 만들 때의 마운트를 유지합니다. 그래서 그 배포는 새 마이그레이션 없이 하고,
  배포 전에 서버에서 `docker compose version`으로 compose가 `build.additional_contexts`를 받는지 확인합니다(로컬에서 확인한 판은 v5.7.1 — 서버 판이 그 옵션을 받는지는 compose 릴리스 노트와 대조) — 받지 못하면 수집기 빌드가 `migrations` 컨텍스트를 찾지 못해 멈춥니다(돌던 컨테이너 그대로).
  배포 끝 요약의 '스키마: 이미지 V… · DB V…' 줄이 새 이미지가 아는 번호와 DB의 번호입니다 — 되돌림 배포로 DB가 앞서면 `경고:`로 시작하고 수집기는 경고 로그만 남기고 뜹니다(`make doctor`의 '스키마' 줄도 같은 값).
  창이 지난 뒤 다시 돌리고, 알고 진행할 때만 `REALTRADE_DEPLOY_OK=1 bash scripts/vultr/deploy.sh`. 상태는 postgres의 `real_trade_config`를 읽기만 하고(표가 없으면 통과, 읽지 못하면 경고만), 꺼져 있지 않으면
  창 밖에서도 '참고' 한 줄을 찍습니다 — 장중 따라 하기 주문은 정규장 어느 시각에도 있을 수 있어 정규장 밖 배포가 낫습니다.
  다시 만들 때 백엔드는 150초·수집기는 30초까지 정상 종료를 기다립니다(`compose.vultr.yml`의 `stop_grace_period` — 웹 서버 종료 단계 30초, 백엔드 종료 훅이 진행 중인 주기를 60초까지,
  그 안의 주문 읽기 상한 26초, ISA 정기 작업 종료 대기 30초, 수집기 주문 한 건 예산 20초. 기본 10초면 보내던 주문이 SIGKILL로 잘려 결과 모름이 됨 — OPS-2·QA-257).
  열린 실시간 시세 연결(SSE)은 종료가 시작되면 바로 닫으므로 평소에는 종료 단계 30초를 다 쓰지 않습니다.
- 정리(성공한 배포의 끝에서만): 매달린 이미지를 지우고, 빌드 캐시는 크기 상한까지만 줄입니다 — `docker builder prune -f --max-used-space <상한>`,
  상한은 `BUILD_CACHE_MAX`(환경변수 → 서버 `.env` → 기본 15GB, 예 `BUILD_CACHE_MAX=25GB bash scripts/vultr/deploy.sh`). 그 정리가 실패하면
  예전의 나이 기준(`--filter until=168h` — 일주일 넘은 것만)으로 물러납니다. 정리가 실패해도 배포 결과(종료 코드·성공 문구·끝 요약)는 그대로이고
  '경고:' 한 줄만 찍습니다(QA-1034). 상한이 한 번의 빌드가 쓰는 캐시보다 작으면 다음 배포가 캐시 없는 속도가 됩니다 — 아래 '디스크'.
- 배포 전 DB 덤프(QA-200): 빌드가 끝나고 기동하기 전에 `backups/pre-deploy-YYYYmmdd-HHMMSS.sql`(서버에만, S3에 올리지 않음, 최근 `BACKUP_KEEP`개 — 기본 10, 하나 약 460 MB)을 뜹니다.
  뜨지 못하면 돌던 컨테이너 그대로 멈춥니다.
- 되돌리기: 코드는 `main`에 `git revert` 커밋을 push한 뒤 `deploy.sh`(다시 빌드). 배포가 데이터를 망가뜨린 것(잘못된 데이터 변경 마이그레이션 등)을 곧바로 알아챘으면
  코드를 먼저 되돌린 뒤(남은 코드가 복원한 DB에 그 마이그레이션을 다시 적용하지 않게) 문제 배포가 뜬 덤프로 `make restore F=backups/pre-deploy-<그 배포 시각>.sql`
  (이름 시각은 서버 UTC). 되돌리는 배포도 덤프를 하나 더 뜨므로 가장 최근 파일이 아닙니다(그 사이 다른 배포가 없으면 `ls -t backups/pre-deploy-*.sql`의 둘째).
  그 배포 뒤에 쌓인 장부(체결·결정·작업 기록)와 수집 저장본도 함께 그 시점으로 돌아가므로, 늦게 알아챘으면 통째 복원보다 SQL로 고쳐 앞으로 가는 쪽을 먼저 봅니다.
- 데이터 복원: `aws s3 ls s3://<버킷>/db/vultr/` → `aws s3 cp s3://<버킷>/db/vultr/<파일>.sql backups/` → `make restore F=backups/<파일>.sql`.
  복원은 같은 트랜잭션 안에서 **백업에 담긴** 실제 매매 설정(`real_trade_config`) 가운데 꺼져 있지 않은 것(LIVE·STOPPING·HALTED)을 이상 멈춤(`restored`)으로 바꿉니다
  (꺼진 행은 그대로) — 백업 뒤에 나간 실제 주문의 기록이 빠졌을 수 있어, 운영자가 토스 앱의 주문 내역과 화면을 맞춰 본 뒤 '멈춤 해제'(확인 글자 + 비밀번호) 또는 끄기를 합니다.
  **켜기 전(또는 V24 전) 백업을 복원하면** 실제 매매 기록(`real_trade_*`)이 없어져(또는 꺼진 행만 남아) 꺼짐(OFF)이 되고, 지금 DB가 추적하던 토스 미체결은 이 기능이
  더 취소하지 않습니다(백업이 켜진 뒤의 것이어도 백업 뒤에 나간 주문은 같음). 복원은 복원 전 DB의 상태와 견주어 그때 '경고: 복원 전 DB에서 실제 매매가 꺼져 있지
  않았는데(KR:LIVE) … 꺼짐(OFF)입니다' 또는 '경고: … 끝나지 않았던 실제 주문 가운데 복원한 DB에 없는 것이 있습니다'를 찍습니다(OPS-4 — 시장·상태만, 건수·종목 없음).
  그러면 **토스증권 앱에서 미체결 주문을 직접 확인·취소**하고, 꺼짐이 됐으면 다시 켤 때 화면의 켜기(확인 글자 + 비밀번호, 예상 목록)부터 합니다.
  복원은 백엔드·수집기를 멈췄다 켜므로, 실제 매매가 꺼져 있지 않으면 배포처럼 한국 거래 창 밖에서 합니다. QA 스택 복원은 `real_trade_*` 기록을 비우고 꺼짐으로 두며, ISA 계좌 표(`manual_*`)도 비웁니다.
  운영 복원 뒤에는 백업 뒤에 고친 ISA 장부가 빠지므로 운영자가 화면 `/paper/kr/isa`에서 그 증권사 체결 내역과 맞춥니다.
  운영 복원(`halt`)은 오늘(KST)까지의 대기 중(PLANNED) ISA 장중 스탑 지시를 건너뜀(`restored`)으로 닫고 **닫은 건수를 끝에 한 줄로 알립니다**
  (건수만 — 종목·수량은 찍지 않음). 닫힌 지시는 화면에서 '확인'을 누를 수 없으므로, 그 가운데 **이미 판 것**이 있으면 `/paper/kr/isa` 매매 내역의
  '지시 없는 매매 적기'로 그 매도를 적어 잔고를 맞춥니다. 닫는 범위에는 '팔았지만 아직 확인하지 않은 지시'도 들어 있어, 복원 뒤에는
  "앞 세션 스탑이 대기 중이면 다음 지시를 기다림"(QA-990)이 풀린 채 다음 지시가 나갑니다 — 잔고를 맞춘 뒤에 다음 지시를 따르세요(D-7, 2026-11-26 결정: 동작은 그대로).
  AWS 운영본의 마지막 덤프(2026-11-03 02:28 KST)는 만료 없는 `archive/aws-final/`에 있습니다 — 서버의 IAM 사용자는 `db/`만 읽으므로 PC에서 받습니다.

### 토스 실제 계좌 조회 켜기 ([ADR 0025](adr/0025-toss-real-account-readonly.md))

모의매매(한국)·(미국) 화면의 '실제 계좌' 탭(토스증권 실제 계좌 읽기 전용 조회 — [명세](specs/2026-11-05-toss-account-readonly.md))은 서버 `.env`의 `TOSS_ACCOUNT_ENABLED=true`로만
켭니다. 로컬 compose는 `"false"` 고정이고(토큰은 키 하나에 1개, 토스 허용 IP는 서버 IP), 서비스 토큰(`COLLECTOR_API_TOKEN`) 없이 뜬 수집기에서도 꺼져 있습니다.

1. 플래그 없이 `bash scripts/vultr/deploy.sh`로 배포하고 정상인지 봅니다(두 탭 모두 꺼짐 안내, 수집기 로그에 계좌 호출 없음).
2. 서버에서 `printf '\nTOSS_ACCOUNT_ENABLED=true\n' >> ~/My_macro_dashboard_v2/.env` 뒤 다시 `bash scripts/vultr/deploy.sh`(환경이 바뀐 수집기가 새 값으로 다시 만들어짐).
3. 아래 한 줄로 확인하고, 같은 시간대 수집기 로그에서 한국 책 1분봉 태스크(`kr_paper_timed`·`paper_watch_kr`)의 401·토큰 재발급이 늘지 않았는지 개수만 봅니다.
   끌 때는 그 줄을 지우고 다시 배포합니다.

**검증 출력 규칙**(명세 §8): 에이전트(사람이 아닌 자동 작업)는 운영 응답의 금액·수량·개수·종목을 출력하거나 문서·커밋·QA 기록에 적지 않습니다. 서버 확인은
`~/My_macro_dashboard_v2`에서 아래 한 줄만 씁니다 — 수집기 이미지에는 curl이 없어 파이썬 표준 라이브러리로 부르고, 출력은 상태와 각 쪽의 **키 이름**뿐입니다.
화면 `/paper/kr/real`·`/paper/us/real`의 숫자 확인은 운영자가 직접 합니다.

```bash
docker compose exec -T collector python -c 'import json,os,urllib.request as u; d=json.load(u.urlopen(u.Request("http://localhost:8000/toss/account",headers={"X-Service-Token":os.environ["COLLECTOR_API_TOKEN"]}))); print({k:d.get(k) for k in ("ok","enabled","reason","isStale")}, {s:sorted(v) for s,v in (d.get("sides") or {}).items()})'
```

### 실제 매매 켜기 ([ADR 0028](adr/0028-real-trade-mirror.md))

토스 실제 계좌의 원화 자산 전부가 고른 한국 모의 책(켜기 창 기본은 규칙 계좌)을 따라 실제로 매매합니다 — 계약은 [명세](specs/2026-11-06-real-trade-mirror.md).
**세 스위치가 모두 켜져야** 주문이 나갑니다: 수집기 `TOSS_TRADING_ENABLED`(+ 한도 네 값, `TOSS_ACCOUNT_ENABLED=true`와 서비스 토큰이 있을 때만) · 백엔드
`REAL_TRADE_ENABLED` — 둘 다 로컬·QA compose는 `"false"` 고정, 서버 `.env`에서만 — 그리고 화면 스위치(`/paper/kr/real` 맨 위 '실제 매매' 칸의 켜기).
**에이전트(사람이 아닌 자동 작업)는 끄기 외의 켜기류 API(`enable`·`update`·`resume`)를 부르지 않습니다** — 화면 켜기는 운영자가 직접(확인 글자 + 운영자 비밀번호) 합니다.

켜기 전 점검(운영자가 토스 앱·이 PC에서 — 켜기 창의 점검표와 같음):

- 토스 앱의 투자자 지시 거래소가 **'통합'**(SOR)인지 — Open API 주문은 통합 모드를 요구합니다.
- **미수·신용 거래가 꺼져** 있는지 — 매수는 상한가 기준으로 매수 가능 금액 안에서만 보내지만, 켜져 있으면 미수가 생길 여지가 남습니다.
- 토스 앱의 Open API 주문 관련 **위험 고지·사전 요건**을 마쳤는지.
- **서버 밖에 같은 토스 키가 없는지** — 로컬 v1·v2·v3·QA의 `.env`에 `TOSS_CLIENT_ID`·`TOSS_CLIENT_SECRET`를 두지 않습니다(토큰이 키 하나에 1개라 다른 곳이 재발급하면
  주문 시각에 401, 거듭되면 이상 멈춤 `token-contention`).
- 켠 동안 **앱에서 국내 주식을 직접 사고팔지 않기** — 앱에서 산 국내 주식은 다음 시가 맞추기에서 팔리고, 반대 방향 미체결이 있는 종목은 그날 건너뜁니다.

켜는 순서:

1. 스위치 없이 `bash scripts/vultr/deploy.sh`로 배포하고 정상인지 봅니다(실제 계좌 탭이 읽히고, '실제 매매' 칸은 '서버에서 꺼짐').
2. 한도 네 값(`TOSS_TRADING_MAX_ORDER_KRW`·`TOSS_TRADING_MAX_ORDERS_PER_DAY`·`TOSS_TRADING_MAX_BUY_KRW_PER_DAY`·`TOSS_TRADING_MAX_EQUITY_KRW` — 뜻과 범위는
   [.env.vultr.example](../.env.vultr.example))을 **사용자에게 확인받아** 서버에서 두 스위치와 함께 덧붙입니다. 값은 저장소·문서·커밋에 적지 않습니다(운용 규모가 드러남).
   장중 스탑 매도([ADR 0033](adr/0033-real-isa-open-offset-and-stops.md))는 1건 상한까지만 팔고 뿌리당 2회까지라, 1건 상한은 가장 큰 단일 보유 평가액 이상, 하루 건수는 재선정일 주문 수에 스탑 여유를 더한 값 이상이 맞습니다
   (모자라면 남은 수량은 다음 날 맞추기가 '책에 없는 보유'로 팖). 설정 `kr.stopWatch.mode`·`kr.rules.timing`을 바꾸기 전에도 서버에서 읽기 전용으로 이 둘이 맞는지만 봅니다(값은 출력하지 않음).
   `printf '\nTOSS_TRADING_ENABLED=true\nREAL_TRADE_ENABLED=true\nTOSS_TRADING_MAX_ORDER_KRW=%s\nTOSS_TRADING_MAX_ORDERS_PER_DAY=%s\nTOSS_TRADING_MAX_BUY_KRW_PER_DAY=%s\nTOSS_TRADING_MAX_EQUITY_KRW=%s\n' <값 넷> >> ~/My_macro_dashboard_v2/.env`
3. 한국 거래 창 밖에서 다시 `bash scripts/vultr/deploy.sh`.
4. 아래 한 줄로 수집기 스위치를 봅니다 — 출력은 상태·사유와 한도가 있는지뿐입니다(위 '검증 출력 규칙' — 한도 값·금액·종목을 찍지 않음). `enabled`가 `false`면 `reason`
   (`disabled`·`account-disabled`·`no-service-token`·`limits-invalid`)을 보고 2로 돌아갑니다.

   ```bash
   docker compose exec -T collector python -c 'import json,os,urllib.request as u; d=json.load(u.urlopen(u.Request("http://localhost:8000/toss/trading/status",headers={"X-Service-Token":os.environ["COLLECTOR_API_TOKEN"]}))); print({k:d.get(k) for k in ("ok","enabled","reason","tokenContention")}, "limits" if d.get("limits") else "no-limits")'
   ```
5. 운영자가 화면에서 켭니다(방식·손실 한도·예상 목록 확인 → 확인 글자 `실제 매매 켜기` + 운영자 비밀번호). 다음 맞추기부터 주문이 나갑니다 — 시가 단일가 창의 시가 맞추기,
   따라 하는 책이 개장 10분 뒤 지정 시각인 날은 그 시각부터 3분의 시장가 맞추기(ADR 0033). 따라 하는 책의 장중 STOP은 그 기준 시각부터 3분 안에 따로 팝니다.

- **첫 실제 날**(권장, 필수 아님): 샌드박스가 없어 OPG 접수·거절 방식·잔량 처리, 시장가 매수 증거금 기준, 종가 단일가 구간 체결은 첫 주문에서 처음 드러납니다(명세 §10).
  운영자가 08:50~09:05 KST(시각 맞추기 날은 09:07~09:20)에 토스 앱의 주문·체결을 화면 '실제 매매' 칸과 함께 보고, 첫 종가 주문(15:20 전후)도 한 번 봅니다. 모르는 결과는 이상 멈춤이 되고, 해제는 사람이 합니다.
- 켠 뒤 서버 `.env`를 다시 전달해도 여섯 줄과 토스 키는 서버의 값 그대로 남습니다(위 '서버 .env 전달' — 서버 전용 줄은 서버에서 이어 붙임). 끝에 '경고: 새 .env에 없는 이름'이
  찍히면 백업 `.env.bak-*`에서 그 줄을 다시 붙입니다.

**비상 끄기** — **화면 끄기가 먼저**입니다. 위에서부터, 앞 단계가 안 될 때만 다음으로:

1. 화면 '실제 매매' 칸(또는 계좌 요약 '다시 읽기' 옆)의 **끄기** — 확인 글자·비밀번호 없이 바로 새 주문을 멈추고 이 기능의 미체결을 취소합니다(보유는 팔지 않음. 취소는 정기 작업의 다음 주기에 나가, 토스가 느리면 1분 무렵 걸릴 수 있음 — 급하면 토스 앱에서 직접 취소). 상태는 끄는 중(STOPPING — 미체결 취소) → 꺼짐(OFF).
2. 화면이 안 열리면 서버 셸에서 같은 끄기를 한 줄로 — Tailscale 신원 자동 로그인(`TAILNET_OWNER_LOGIN`, ADR 0023)과 허용 출처로 루프백의 caddy를 부릅니다.
   로그인 이름은 백엔드 컨테이너의 환경에서 읽어 stdin으로만 넘기고(인자·화면에 남기지 않음), 출력은 HTTP 상태 코드뿐입니다(200이면 끔 — 401이면 `TAILNET_OWNER_LOGIN`이 빈 것이라 3으로).
   주소는 `http://127.0.0.1:8201` 그대로 씁니다 — 신원은 허용 출처의 호스트(`localhost`·`127.0.0.1`·Tailscale 주소)로 온 요청에만 인정됩니다(QA-383, 서버 IP나 다른 이름이면 401).

   ```bash
   cd ~/My_macro_dashboard_v2 && printf 'Tailscale-User-Login: %s\n' "$(docker compose exec -T backend printenv TAILNET_OWNER_LOGIN)" | curl -sS -o /dev/null -w '%{http_code}\n' -X POST http://127.0.0.1:8201/api/realtrade/disable -H @- -H 'Origin: http://localhost:8201' -H 'Content-Type: application/json' --data '{"market":"KR"}'
   ```
3. 그래도 안 되면 수집기 스위치를 끕니다 — 서버 `.env`의 `TOSS_TRADING_ENABLED`를 `false`로 바꾸고 수집기만 다시 만듭니다(빌드·코드 받기 없이 몇 초. `deploy.sh`는
   코드를 받고 다시 빌드해 느리고, 꺼지지 않은 채 거래 창이면 멈춤). 이때부터 수집기는 주문도 취소도 보내지 않습니다. 켜져(LIVE) 있던 백엔드는 다음 주기에 수집기
   스위치가 꺼진 것(`enabled: false`·`reason: disabled`)을 보고 **이상 멈춤(HALTED, 사유 `collector-disabled`)**으로 둡니다 — 상태는 꺼짐이 아니라 이상 멈춤입니다.
   아래 둘째 줄(위 '켜는 순서' 4와 같은 한 줄)로 `enabled`가 `False`이고 `reason`이 `'disabled'`인지 봅니다.

   ```bash
   cd ~/My_macro_dashboard_v2 && sed -i 's/^TOSS_TRADING_ENABLED=.*/TOSS_TRADING_ENABLED=false/' .env && docker compose up -d --no-deps --no-build collector
   docker compose exec -T collector python -c 'import json,os,urllib.request as u; d=json.load(u.urlopen(u.Request("http://localhost:8000/toss/trading/status",headers={"X-Service-Token":os.environ["COLLECTOR_API_TOKEN"]}))); print({k:d.get(k) for k in ("ok","enabled","reason","tokenContention")}, "limits" if d.get("limits") else "no-limits")'
   ```
4. **토스 앱에서 미체결 주문을 직접 취소**합니다(3 뒤에는 이 기능이 취소하지 못함).

**비상 끄기 뒤 다시 켜기** — 원인을 찾은 뒤, 한국 거래 창 밖에서:

- **1·2로 껐으면**(상태 꺼짐 OFF — 끄는 중이면 꺼짐이 될 때까지 기다림) 서버 스위치는 그대로입니다. 위 '켜는 순서' 4로 수집기 스위치를 보고 5(화면 켜기 —
  확인 글자 `실제 매매 켜기` + 운영자 비밀번호, 예상 목록 확인)로 켭니다.
- **3까지 갔으면** 상태는 이상 멈춤(`collector-disabled`)입니다. 스위치를 되돌리는 것만으로는 주문이 다시 나가지 않습니다 — 서버 `.env`의 `TOSS_TRADING_ENABLED`를
  `true`로 되돌리고 수집기만 다시 만든 뒤(`sed -i 's/^TOSS_TRADING_ENABLED=.*/TOSS_TRADING_ENABLED=true/' .env && docker compose up -d --no-deps --no-build collector`),
  '켜는 순서' 4로 `enabled`가 `True`인지 보고, 화면에서 **멈춤 해제**(확인 글자 + 운영자 비밀번호 — 다음 시가 맞추기부터, 회전율 예외)를 합니다.
  4에서 토스 앱으로 보유를 손댔거나 예상 목록을 다시 보고 싶으면 멈춤 해제 대신 **끄기** → 꺼짐이 된 뒤 화면 켜기(5)로 켭니다(시가 맞추기가 앱에서 산 국내 주식을
  책 비중으로 다시 맞춤). 계속 꺼 둘 때는 이상 멈춤 그대로 두어도 주문은 나가지 않습니다(수집기 스위치도 꺼져 있음).
- 1·2로 이미 꺼짐(OFF)이 된 뒤에 3을 했으면 이상 멈춤이 걸리지 않습니다 — 스위치를 되돌린 뒤 화면 켜기(5).

### ISA 계좌 시작 ([ADR 0029](adr/0029-isa-manual-account.md))

연결되지 않은 다른 증권사 계좌의 장부를 배포 뒤 **한 번** 시작합니다(계약은 [명세](specs/2026-11-06-isa-manual-account.md) — 본문 모양은 §5). 새 환경변수는 없고, 서버의 모의 매매 정기 작업과
텔레그램(`TELEGRAM_*`)을 그대로 씁니다. 시작 현금·시작 매수 목록은 실제 계좌 값이라 저장소·문서·커밋·QA 기록·로그에 적지 않습니다(위 '검증 출력 규칙'과 같음).
운영자는 화면 `/paper/kr/isa`의 '시작' 창으로 하고, 화면 없이 할 때는 서버(ubuntu)에서 아래 순서로 합니다(위 비상 끄기와 같은 Tailscale 신원 + 허용 출처).

1. `(umask 077 && cat > ~/isa-start.json)`을 따로 친 뒤 본문을 붙여 넣고 Ctrl-D(값이 셸 이력에 남지 않음 — 아래 줄과 함께 붙여 넣으면 그 줄이 파일로 들어감).
2. 아래 한 줄로 보냅니다. 파일은 결과와 상관없이 지우고, 출력은 `ok`·`error`뿐입니다(`already-started`면 이미 시작 — 다시 시작하지 않고 화면의 장부 고치기로 맞춤).

   ```bash
   cd ~/My_macro_dashboard_v2 && printf 'Tailscale-User-Login: %s\n' "$(docker compose exec -T backend printenv TAILNET_OWNER_LOGIN)" | curl -sS -X POST http://127.0.0.1:8201/api/manual/isa/start -H @- -H 'Origin: http://localhost:8201' -H 'Content-Type: application/json' --data-binary @"$HOME/isa-start.json" | python3 -c 'import json,sys; d=json.load(sys.stdin); print({k:d.get(k) for k in ("ok","error")})'; rm -f ~/isa-start.json
   ```
3. 확인은 `available`·`started`만 찍습니다. 금액·종목·수량과 지시 내용은 운영자가 화면과 텔레그램에서 직접 봅니다.

   ```bash
   cd ~/My_macro_dashboard_v2 && printf 'Tailscale-User-Login: %s\n' "$(docker compose exec -T backend printenv TAILNET_OWNER_LOGIN)" | curl -sS http://127.0.0.1:8201/api/manual/isa -H @- | python3 -c 'import json,sys; d=json.load(sys.stdin); print({k:d.get(k) for k in ("available","started")})'
   ```

### 백업 (cron)

```bash
# 서버(ubuntu) — 매일 23:00 UTC(08:00 KST — 미국 결정 뒤)와 일요일 14:00 UTC(23:00 KST). 서버 시간대는 UTC라 서머타임과 무관
# (2026-11-07 배포 전까지는 매일 21:45 UTC = 06:45 KST — 겨울(EST)에는 미국 결정이 07시대까지 밀릴 수 있어 옮김). 기존 줄을 지우고 다시 넣어 여러 번 돌려도 같음
(crontab -l 2>/dev/null | grep -v 'scripts/vultr/backup-s3.sh'; echo '0 23 * * * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/backup-s3.sh'; echo '0 14 * * 0 /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/backup-s3.sh') | crontab -
journalctl -t my-macro-backup --since yesterday       # 결과(실패는 err)
```

올라가는 곳은 백업 버킷의 `db/vultr/`(60일 만료는 `db/` 접두어의 수명주기 — 2026-11-03에 버킷 전체에서 좁힘, `archive/`는 만료 없음)입니다. 만료된 덤프는 옛 판으로 30일 더 남았다가 지워집니다(2026-12-25). 서버의 IAM 사용자는 `db/vultr/`에만 쓰고 `db/`는 읽기만 합니다.

- 실패하면(QA-199) syslog err와 함께 서버 `.env`의 텔레그램 봇(`TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID`, 운영 봇)으로 '[운영 서버] 백업 실패' 글 한 통(사유와 '할 일' — 원인 보기·다시 올리기 명령)을 보냅니다.
  둘 중 하나라도 비면 보내지 않습니다. 토큰은 curl 인자가 아니라 stdin 설정으로 넘깁니다.
- 성공하면 `backups/.last-s3-ok`(유닉스 초 · UTC 시각 · 올린 키)를 남기고, 서버의 `make status`와 `deploy.sh` 끝 요약이 그 나이를 찍습니다 — 36시간이 넘으면 '경고'
  (cron이 빠진 경우는 텔레그램 알림도 없어 여기서만 보임). 기록이 없으면 `deploy.sh`만 '경고'하고 `make status`는 아무것도 찍지 않습니다(PC에는 S3 cron이 없음).
  판정은 둘이 같이 쓰는 `scripts/vultr/backup-age.sh` 한 곳입니다. 이 기록이 생기기 전 판에서 처음 배포했으면 `bash scripts/vultr/backup-s3.sh`를 한 번 돌립니다.
- `db/` 수명주기에는 '최근 N개 보존'이 없어, 실패를 60일 넘게 놓치면 `db/vultr/`의 서버 밖 사본이 모두 만료됩니다. 만료 없는 주간 사본은 `db/` 밖 접두어
  (예: `archive/vultr-weekly/`)여야 하고 IAM 사용자 권한을 넓혀야 해(저장소 밖 자원) 이번에는 두지 않았습니다.

### 백업 복원 확인 (cron, 주 1회 — [ADR 0023](adr/0023-vultr-deployment.md) 덧붙임 2026-11-27)

올린 덤프가 실제로 복원되는지는 `scripts/vultr/restore-check.sh`가 봅니다. `backups/.last-s3-ok`가 가리키는 S3 객체를 받아 **운영과 떨어진 일회용
postgres 컨테이너**(이름 `my-macro-restore-check` — 망 없음·포트 게시 없음·메모리 768MB·CPU 1, 운영 postgres와 같은 이미지, 끝·중단 때 익명 볼륨까지 지움)에
적재하고 판정합니다. 운영 DB·운영 컨테이너·운영 볼륨에는 쓰지 않습니다.

```bash
# 서버(ubuntu) — 토요일 00:30 UTC = 09:30 KST(08:00 정기 백업 뒤, 두 시장 모두 닫힘). 기존 줄을 지우고 다시 넣어 여러 번 돌려도 같음
(crontab -l 2>/dev/null | grep -v 'scripts/vultr/restore-check.sh'; echo '30 0 * * 6 /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/restore-check.sh >/dev/null 2>&1') | crontab -
journalctl -t my-macro-restore-check --since '8 days ago'   # 결과(실패는 err, 건너뜀은 warning)
```

- 판정: 받은 파일의 끝 표시·크기 → 적재(`ON_ERROR_STOP`)와 덧붙인 끝 표시 → 꼭 있어야 하는 표·스키마 번호 → 주요 표 여덟의 행 수(0보다 크고 직전 성공보다
  10% 넘게 줄지 않음) → 최근 자료 시각(`snapshots.collected_at`의 최댓값이 덤프 시각 앞 24시간 안) → 실제 계좌 표 13개(`real_trade_*`·`manual_*`)는 `count(*)`만.
- 정상이면 알리지 않고 syslog 한 줄과 `backups/.last-restore-ok`(권한 600 — 첫 줄 유닉스 초·UTC 시각·키, 다음 줄부터 다음 실행이 견줄 크기·행 수)만 남깁니다.
  실제 계좌 표의 건수는 이 파일에만 있고 알림·syslog에는 '읽힘'만 실립니다. psql·aws의 오류 글은 어디에도 싣지 않습니다(행 값·버킷 이름이 섞일 수 있음).
- 실패하면 운영 봇으로 '[운영 서버] 백업 복원 확인 실패' 글 한 통(사유 코드·덤프의 키·'할 일')을 보내고 1로 끝납니다. 사유 코드:

  | 코드 | 뜻 |
  |---|---|
  | `no_backup_record`·`no_bucket` | `backups/.last-s3-ok`가 없거나 키가 `db/vultr/<이름>.sql` 모양이 아님 · `.env`에 `AWS_BACKUP_BUCKET` 없음 |
  | `download_failed`·`timeout_download` | S3에서 받지 못함(객체 없음·권한·네트워크) · 시간 상한 |
  | `dump_empty`·`dump_incomplete`·`size_dropped` | 받은 파일이 비었음 · pg_dump 끝 표시 없음 · 직전 성공보다 10% 넘게 작음 |
  | `image_unknown`·`container_start_failed`·`container_not_ready` | 운영 postgres 컨테이너에서 이미지를 읽지 못함 · 일회용 컨테이너가 뜨지 않음 · 2분 안에 준비되지 않음 |
  | `load_failed`·`timeout_load`·`load_incomplete` | 적재 중 한 문장이 실패 · 시간 상한(전체 30분) · psql이 입력을 끝까지 읽지 않음 |
  | `out_of_memory` | 일회용 컨테이너가 메모리 상한(768MB)에 걸림 |
  | `query_failed`·`tables_missing:<표>`·`schema_unreadable` | 판정 질의 실패 · 꼭 있어야 하는 표가 없음 · `schema_migrations`에서 번호를 읽지 못함 |
  | `rows_zero:<표>`·`rows_dropped:<표>` | 주요 표가 비었음 · 직전 성공보다 10% 넘게 줄었음 |
  | `data_stale`·`data_after_dump`·`fresh_unreadable` | 가장 최근 스냅숏이 덤프 시각보다 24시간 넘게 앞 · 한 시간 넘게 뒤(받은 파일이 그 덤프가 아님) · 읽지 못함 |
  | `real_tables_unreadable:<개수>` | 실제 계좌 표 가운데 세어지지 않은 것의 수(표 이름·건수는 싣지 않음) |

  `rows_dropped`·`size_dropped`가 실제로 줄어든 것이 맞으면(보존 기간 정리 등) `bash scripts/vultr/restore-check.sh --rebase` — 직전 기록과 견주지 않고 확인해
  정상이면 기록을 새로 씁니다(다른 사유는 넘어가지 않음).
- 건너뜀(3으로 끝남): 평일 08:45~16:35 KST(실제 매매 창과 그 뒤 한 시간 — 알고 진행할 때만 `RESTORE_CHECK_ANYTIME=1`), 다른 실행이 잠금을 쥠,
  여유 디스크 6 GB 미만(`low_disk`)·여유 메모리 1 GB 미만(`low_memory`) — 뒤의 둘만 운영 봇으로 알립니다.
- 서버의 `make status`와 `deploy.sh` 끝 요약이 '마지막 백업 복원 확인: N일 전'을 찍습니다 — 9일을 넘거나 기록이 없으면 '경고:'(cron이 빠진 것을 잡는 유일한 신호).
- 손으로 보기: `bash scripts/vultr/restore-check.sh --file backups/<파일>.sql` — 받지 않고 그 파일을 확인합니다(알리지 않고 기록을 읽지도 쓰지도 않음, 덤프 시각은
  파일 시각). PC에서는 `RESTORE_CHECK_IMAGE=postgres:16-alpine`으로 이미지를 주고, 옛 덤프면 `RESTORE_CHECK_FRESH_HOURS`로 허용 폭을 넓힙니다.
- 남는 한계: 보는 것은 '읽히고 최근 자료가 있음'까지입니다 — 값이 옳은지, `make restore`의 뒤처리(실제 매매 멈춤 등), 앱 기동은 보지 않습니다.
  장 시간 변경일의 옮긴 거래 창은 보지 않습니다(cron은 토요일). 버킷은 버전 관리와 버킷 삭제 거부 정책이 켜져 있습니다(2026-12-24 — [ADR 0023](adr/0023-vultr-deployment.md) 끝, 되살리는 법도 거기).

### 날마다 볼 것

백엔드 ERROR(`make logs S=backend`), 수집 누락(`make status`), 메모리(`free -h`)·디스크(`make status`·`deploy.sh` 끝의 한 줄 — 80% 이상이면 '경고:', 텔레그램으로도 옴 — 아래 '디스크'), 백업(`journalctl -t my-macro-backup` — 실패는 텔레그램으로도 옴, 마지막 성공과 마지막 복원 확인은 `make status`·`deploy.sh` 끝),
`tailscale status`에서 PC·휴대폰과 직접 연결인지(relay가 아님). AWS 예산 `my-macro-monthly-45usd`(계정 전체 — my-macro 자원으로 남은 것은 백업 버킷뿐).

### 디스크 (빌드 캐시 상한과 알림 — [ADR 0023](adr/0023-vultr-deployment.md) 덧붙임 2026-11-27)

서버 디스크(120 GB)는 Docker 빌드 캐시와 `backups/`의 덤프로 찹니다. 두 가지가 지킵니다.

- **빌드 캐시 상한**: `deploy.sh`가 성공한 배포의 끝에서 캐시를 `BUILD_CACHE_MAX`(기본 15GB)까지 줄입니다(위 '배포'의 정리).
- **알림**: `scripts/vultr/disk-check.sh`가 `df -P /`·`df -Pi /`의 디스크·inode 사용률을 보고 80% 이상이면 '경고', 90% 이상이면 '위험'으로
  운영 텔레그램 봇(`TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID`)에 알립니다 — 사용률·여유·`docker system df`의 종류별 크기·`backups/` 크기와 '할 일'.
  같은 KST 날짜에는 한 번만 보내고(경고로 보낸 날 위험으로 오르면 한 번 더, 보낸 기록 `backups/.disk-check-sent`), 임계 아래면 syslog에만 남깁니다
  (`journalctl -t my-macro-disk-check`). cron 줄은 따로 없습니다 — 매일 16:10 KST의 `reboot-check.sh` cron이 먼저 이것을 부릅니다(그 cron이 빠지면 함께 빠짐).
  임계는 `DISK_WARN_PCT`·`DISK_CRIT_PCT`(환경변수 → 서버 `.env` → 기본 80·90)로 바꿉니다. 이 스크립트는 아무것도 지우지 않습니다.
- 지금 값 보기: `bash scripts/vultr/disk-check.sh --summary`(한 줄 — `make status`와 `deploy.sh` 끝 요약이 같은 줄을 씀, 알리지 않음), 무엇이 쓰는지는 `docker system df`.
- 알림이 오면: 빌드 캐시(Build Cache)가 크면 배포가 돌지 않을 때(평일 16:00~21:00 KST나 주말 낮) `docker builder prune -f --max-used-space 15GB`.
  볼륨·쓰는 이미지·`backups/`는 지우지 않습니다(`docker system prune`류를 쓰지 않음 — DB 볼륨이 걸림). `backups/`는 접두어별 최근 `BACKUP_KEEP`개(기본 10)만 남지만
  덤프가 커지는 만큼 늘어납니다.
- 남는 한계: 알림은 하루 한 번이라 그 사이에 빠르게 차는 것은 잡지 못합니다. 상한이 한 번의 빌드가 쓰는 캐시보다 작으면 의존성 층이 밀려
  다음 배포가 캐시 없는 속도가 됩니다(그러면 `BUILD_CACHE_MAX`를 올림). 서버 Docker가 `--max-used-space`를 받는지는 로컬 29.9.3의 도움말로만 확인했습니다 —
  받지 않으면 배포는 나이 기준으로 물러나고 '경고:'를 찍습니다.

### 재부팅 뒤 확인 (QA-415)

자동 보안 업데이트는 커널을 설치만 하고 재부팅하지 않습니다(`/var/run/reboot-required`가 생김). 재부팅은 매매 시각(한국 정규장 09:00~15:30, 미국 정규장
23:30~06:00, 두 시장의 정기 결정 — 시각은 위 '배포'의 배포 창 표에서 봄)을 피해 사람이 합니다. 재부팅 뒤 서버(ubuntu)에서:

```bash
getent hosts api.telegram.org && cd ~/My_macro_dashboard_v2 && docker compose ps
```

이름 조회가 비고 `/etc/resolv.conf`가 Tailscale 리졸버(`100.100.100.100`)를 가리키면 `sudo bash scripts/vultr/tailscale-up.sh`를 다시 돌린 뒤(이미 tailnet에 있으면
키를 읽지 않음 — Tailscale DNS를 끄고 원래 설정으로 되돌림, ADR 0023 개정 2026-11-12) 앱 컨테이너를 재시작합니다(`docker compose restart backend collector frontend
browser caddy` — 컨테이너는 시작할 때의 DNS 설정을 씀). Docker·Tailscale·Git은 Ubuntu 보안 저장소 밖이라 자동 업데이트로는 오르지 않고, 토요일의 주간 유지보수(아래)가 올립니다.
그 사이에 급히 손으로 올릴 때: Docker는
`sudo apt-get install --only-upgrade docker-ce docker-ce-cli docker-ce-rootless-extras docker-compose-plugin`(컨테이너 모두 재시작), Tailscale은 올리는 동안
Tailscale SSH가 끊기므로 비상용 22로 들어가 `sudo apt-get install --only-upgrade tailscale`, Git은 `sudo apt-get install --only-upgrade git git-man`
(2026-11-21부터 Git 관리자 PPA `ppa:git-core/ppa` — ADR 0023 개정 2026-11-21). 여럿을 한 번에 올릴 때는 SSH가 끊겨도 끝까지 돌도록 `sudo systemd-run`으로
`apt-get -y --with-new-pkgs upgrade`를 띄우고(출력은 파일로) `systemctl is-active <단위>`로 끝났는지 봅니다 — Tailscale이 다시 뜨면 Tailscale SSH로 그대로 이어집니다.

Livepatch(Ubuntu Pro 무료 개인 구독, 2026-11-12 연결 — ADR 0023 개정 2026-11-12)는 `sudo canonical-livepatch status`에서 `supported`·`checkState: checked`와
`upgradeRequiredDate`(그 날짜 전에 새 커널로 재부팅)를 봅니다. 연결 상태는 `pro status`. 서버를 새로 만들면 `sudo pro attach`를 토큰 없이 돌려 나온 코드를
`https://ubuntu.com/pro/attach`에 입력합니다(토큰을 명령 인자·파일에 적지 않음).

재부팅이 필요해지면(`/var/run/reboot-required`) 또는 Livepatch가 지금 커널을 지원하지 않거나 점검·적용이 실패하거나 지원 기한이 30일 안이거나 마지막 점검이
48시간보다 오래되면 `scripts/vultr/reboot-check.sh`가 매일 16:10 KST에(알리기만 — 재부팅은 사람이 권장 창 16:00~21:00 KST에, [ADR 0023](adr/0023-vultr-deployment.md)) 운영 텔레그램 봇(`TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID`)으로 사유·패키지·권장 재부팅
시각과 '할 일'(재부팅이면 아래 재부팅·확인·DNS 복구 명령, Livepatch만이면 확인 명령, 2026-11-13)을 한 통 보냅니다(같은 날 같은 글은 한 번, 이상이 없으면
보내지 않음 — syslog `journalctl -t my-macro-reboot-check`). Livepatch 상태는 root가 아니면 `sudo -n`으로 읽고(cron에는 사용자 세션 버스가 없어 root가 아닌 사용자의 snap 실행이 실패함 — QA-417 후속), 세 번까지 다시 묻고, 끝내 못 읽으면 마지막 오류의 첫 줄을 사유에 적습니다(QA-417). 그래서 서버의 ubuntu에는 비밀번호 없는 sudo가 있어야 합니다(`bootstrap.sh`). 같은 판정을 `deploy.sh` 끝 요약과 서버의
`make status`가 한 줄로 찍습니다. cron 등록(서버 ubuntu — 서버 시간대는 UTC, 여러 번 돌려도 한 줄):

```bash
(crontab -l 2>/dev/null | grep -v 'scripts/vultr/reboot-check.sh'; echo '10 7 * * * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/reboot-check.sh') | crontab -
```

재부팅은 Vultr 화면(Server → Restart)이나 서버 셸의 `sudo reboot`로 합니다. 앱 컨테이너는 `restart: unless-stopped`라 저절로 다시 뜨고, 1~2분 뒤 위의 확인 명령과
`sudo canonical-livepatch status`·`bash scripts/vultr/reboot-check.sh --summary`로 봅니다.

### 주간 유지보수 (cron, 토 17:30 KST — [ADR 0053](adr/0053-weekly-server-maintenance.md))

`scripts/vultr/maintenance.sh`가 토요일에 한 번, 손으로 하던 순서를 돌립니다. 실패하면 그 단계에서 멈추고 운영 텔레그램 봇으로 멈춘 단계와 '할 일'을 보내며, 자동으로 되돌리지 않습니다.

0. 점검 — 걸리면 아무것도 바꾸지 않고 '건너뜀'으로 알림: 잠금(`backups/.deploy.lock` — 배포와 같은 잠금), 도는 복원 확인·S3 백업, 서버 폴더의 판이 마지막으로 끝까지 배포한 판
   (`backups/.last-deploy-ok`)인지(빌드 실패·기동 직전 가드로 멈춘 배포를 토요일에 띄우지 않음 — `deploy.sh`를 끝까지 돌리면 풀림), `sudo -n`, 실제 매매 가드(`deploy.sh`와 같은 함수
   `scripts/vultr/realtrade-guard.sh` — `REALTRADE_DEPLOY_OK`는 무시).
1. S3 백업(`backup-s3.sh`).
2. `apt-get update` 뒤 Docker(`docker-ce`·`docker-ce-cli`·`docker-ce-rootless-extras`·`docker-compose-plugin`·`containerd.io`·`docker-buildx-plugin`)와 Git PPA(`git`·`git-man`)의 보류만
   `--only-upgrade`(needrestart는 목록만). 이어서 커널 메타 꾸러미(`linux-generic`·`linux-image-generic`·`linux-headers-generic`)를 따로 올립니다 — 자동 업데이트도 올리지만 보안 저장소에 올라온
   뒤라 몇 시간 ~ 며칠 늦을 수 있습니다. 배포판이 단계적으로 내보내는 중이라 미룬 판은 올리지 않습니다. 커널 올림이 실패하거나 지난 설치가 덜 끝나 있으면 이미지도 재부팅도 하지 않고 멈춥니다.
   그 밖의 보류는 올리지 않고 보고에 이름만 적습니다.
3. `deploy.sh --no-fetch` — 코드를 받지 않고(날짜를 정해 배포하기로 한 main의 변경이 저절로 나가지 않게) 다시 빌드·기동, 이미지 안 OS 패키지 층은 `OS_PKG_REFRESH=<그날 날짜>`로 새로.
   끝에 새 browser 이미지로 실제 Chrome을 띄워 봅니다(`browser-check.sh` — 위 '나가는 길 확인'). 그 결과 한 줄이 보고에 실리고, 실패해도 다음 단계로 갑니다.
4. Tailscale — 보류가 있으면 따로 올리고, 올릴 것이 없어도 넷을 봅니다: `tailscaled` 동작 · tailnet `Running` · `tailscale serve`의 `127.0.0.1:8201` 줄 · 이름 조회(`/etc/resolv.conf`가
   `100.100.100.100`이 아님). 어긋나면 위 '재부팅 뒤 확인'의 복구(`sudo bash scripts/vultr/tailscale-up.sh` + 앱 컨테이너 재시작)를 **한 번만** 하고 다시 보며, 그래도 어긋나면
   **재부팅하지 않고** 멈춥니다. 올림이 실패했으면 넷이 맞아도 재부팅하지 않고 멈춥니다. 로그아웃·재가입·키·방화벽으로는 고치지 않습니다.
5. 재부팅 — `/var/run/reboot-required`가 있거나 needrestart가 새 커널·재시작이 필요한 서비스를 말할 때만. 표시 파일(`backups/.maintenance-reboot`)을 남기고 재부팅하면 `@reboot` cron이
   `--after-reboot`로 6·7을 마저 합니다(표시가 2시간보다 오래됐으면 지우고 아무것도 하지 않음).
6. 확인 — Tailscale 넷(재부팅 뒤 이름 조회가 깨졌으면 같은 복구 한 번 — 2026-11-12 장애 꼴)·컨테이너 모두 동작·건강·백엔드 `/api/health`·스키마 번호·`reboot-check.sh --summary`.
   기동(재부팅) 뒤 5분의 `ERROR` 줄 수는 참고로 적고, 3의 실제 Chrome 확인이 통과가 아니면 보고 제목이 `✓ 끝 — 경고: 브라우저 이미지`가 되고 '할 일'이 붙습니다.
7. `inventory.sh`(버전 목록) → 운영 봇 한 통. 보고와 syslog에는 패키지 이름·건수·단계 결과만 — 버전 문자열은 없습니다(ADR 0046). 보내지 못하면(이름 조회가 깨짐 등)
   `backups/.maintenance-unsent`에 남겨 다음 실행과 매일 16:10 KST의 `reboot-check.sh`가 다시 보냅니다.

자세한 출력(apt·docker 빌드 — 판이 찍힘)은 서버의 `backups/maintenance/<UTC 시각>.log`(소유자만, 최근 12개)에만 있고, 단계 결과는 `journalctl -t my-macro-maintenance`.
**토요일 18:30 KST까지 보고가 오지 않으면** Tailscale이 끝내 올라오지 않았을 수 있습니다 — 비상용 22(`ssh -i ~/.ssh/id_ed25519_vultr ubuntu@<서버 IP>`, PC IP가 바뀌었으면
PC에서 `bash scripts/vultr/firewall-pc-ip.sh`)로 들어가 위 두 곳을 봅니다.

미리 보기(아무것도 쓰지 않음 — 파일·syslog·알림·`apt-get update` 모두 없음, apt 목록은 마지막으로 받은 것):

```bash
cd ~/My_macro_dashboard_v2 && bash scripts/vultr/maintenance.sh --dry-run
```

손으로 실제 실행할 때는 Tailscale을 올리는 동안 Tailscale SSH가 끊겨도 끝까지 돌도록 systemd 단위로 띄우고(ubuntu 사용자로 — root로 부르면 멈춤), `systemctl is-active my-macro-maintenance-manual`과
출력 파일로 끝났는지 봅니다. 재부팅이 일어나면 `@reboot` 줄이 이어 하고, 그 줄을 아직 등록하지 않았으면 재부팅 뒤 `bash scripts/vultr/maintenance.sh --after-reboot`를 손으로 돌립니다.

```bash
sudo systemd-run --uid=ubuntu --gid=ubuntu --setenv=HOME=/home/ubuntu --unit=my-macro-maintenance-manual bash /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/maintenance.sh
```

cron 등록(서버 ubuntu — 서버 시간대는 UTC, 08:30 UTC = 토 17:30 KST, 여러 번 돌려도 두 줄):

```bash
(crontab -l 2>/dev/null | grep -v 'scripts/vultr/maintenance.sh'; echo '30 8 * * 6 /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/maintenance.sh'; echo '@reboot /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/maintenance.sh --after-reboot') | crontab -
```

실패 알림을 받았을 때: 알림의 '할 일'을 따르고(멈춘 단계마다 다름), 고친 뒤 위 systemd 단위로 다시 돌리거나 다음 토요일을 기다립니다. 같은 실행 안에서 재시도하지 않으므로
단계 1(백업)·2(apt)에서 멈췄으면 컨테이너는 그대로입니다(다만 그 실행에서 Docker를 이미 올린 뒤 커널에서 멈췄으면 `docker compose ps`로 한 번 봄).
'덜 끝난 꾸러미'로 멈췄으면 `sudo dpkg --configure -a`, 이어서 `sudo apt-get -f install` — 앞의 것만으로는 지우다 만 옛 커널과 다 풀지 못한 꾸러미가 남습니다. 매일 16:10의 `reboot-check.sh`도 같은 판정
(`scripts/vultr/pkg-state.sh`)을 보고, 커널이 덜 끝났으면 재부팅하라고 하지 않습니다.
3(이미지)에서 멈췄으면 `docker compose ps`로 내려간 서비스를 보고 `bash scripts/vultr/deploy.sh --no-fetch`로 다시 띄웁니다.

### 할 일 알림 (cron, 예약한 날만 — 2026-12-07)

사람이 화면에서 해야 하는 일(켜는 설정 저장·보류 풀기)을 그날 운영 텔레그램 봇으로 한 통 알립니다. **서버가 그 일을 대신 하지 않습니다** — `scripts/vultr/remind.sh`는
글을 보낼 뿐 백엔드를 부르지 않고 DB에 쓰지 않습니다(설정 저장을 서버가 예약해 두면 '저장 직전에 다시 확인'이 사라져서 알림으로 정함 — 2026-12-07 사용자 결정).
**이미 한 일은 알리지 않습니다**(2026-12-08 사용자 지시 — 12-07에 푼 보류의 알림이 12-08에 또 갔음): 보내기 직전에 모의 설정 값 하나를 읽기만 해서 견줍니다(아래 '이미 했는지').

- **글**: `scripts/vultr/reminders/<yyyy-MM-dd>-<이름>.txt` — 머리 날짜가 보내는 KST 날짜입니다. 글마다 무엇을·**언제까지**·**하는 법**(화면 길과 차례)을 적고,
  주소·tailnet 이름·비밀값·실제 계좌 자료는 넣지 않습니다(`tests/test_remind_script.py`가 꼴을 봄). 한 통은 3,900자까지.
- **보내기**: `remind.sh <이름>`은 오늘(KST)이 그 이름의 날짜일 때만 보내고(해까지 대조 — cron 줄이 이듬해에 돌아도 보내지 않음), 같은 이름은 한 번만 보냅니다
  (보낸 기록 `backups/.remind-sent`). cron 줄을 두 시각에 걸어 두면 첫 번째가 못 보냈을 때만 두 번째가 보냅니다. 결과는 `journalctl -t my-macro-remind`.
- **이미 했는지**: 글 옆에 같은 이름의 `<이름>.done`을 두면 보내기 직전에 그 조건을 봅니다. 조건은 한 줄, 한 가지 꼴뿐입니다 —
  `setting <설정 키(점 경로)> <끝난 값>[|<끝난 값>…]`(예 `setting kr.intradayValues true` · `setting frameActivation SHADOW|ON`).
  모의 설정 한 행(`paper_settings.body`)의 그 키를 postgres 컨테이너의 psql로 한 번 읽습니다(읽기 전용 세션의 SELECT 한 줄 — 배포 가드 `realtrade-guard.sh`와 같은 길, 키가 없으면 '아직').
  값이 끝난 값 가운데 하나면 보내지 않고 syslog에 `이미 되어 있음 — 보내지 않음`만 남깁니다(보낸 기록은 남기지 않아 다음 시각에 다시 봄).
  **읽지 못했거나(postgres가 꺼짐 등) 조건의 꼴이 틀리면 그대로 보냅니다** — 알림이 빠지는 쪽보다 한 통 더 가는 쪽입니다(syslog에 경고).
  `.done`이 없는 글은 확인 없이 보냅니다(설정 값으로 가릴 수 없는 일 — 보류 풀기 같은 것). 조건 파일의 꼴·키 이름은 `tests/test_remind_script.py`가 봅니다.
- **미리 보기·시험**: `bash scripts/vultr/remind.sh --print <이름>`(보내지 않음) · `--test <이름>`('[시험 전송]' 머리를 붙여 지금 한 통, 보낸 기록 없음 — 조건을 보지 않음) ·
  `--check <이름>`(보내지 않고 '이미 했는지' 결과만 한 줄 — 끝남·아직·확인하지 못함·조건 없음).
- **예약 넣기**(서버 시간대는 UTC — KST에서 9시간을 뺌. 글 파일이 서버에 있어야 하므로 배포한 뒤에):

```bash
crontab -l > ~/My_macro_dashboard_v2/backups/crontab-before-remind-$(date +%Y%m%d).bak   # 지금 줄 간직
(crontab -l 2>/dev/null; echo '40 6,8 7 12 * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/remind.sh 2026-12-07-hold-release') | crontab -   # 12-07 15:40(·17:40) KST
```

- **지금 예약**: 여섯 가지입니다. 시각은 KST이고, 같은 날 둘째 시각은 첫 번째가 못 보냈을 때만 보냅니다. 끝나면 줄과 글을 지웁니다.

  | 이름 | 보내는 때 | 무엇 |
  |---|---|---|
  | `2027-01-04-new-year-check` | 2027-01-04(월) 09:10 · 09:40 | 10시 개장 전에 증권거래세율, 금리 경로의 새해 첫 달, 그날 08:50 한국 결정, COT 12-23 기준분 등 |
  | `2027-01-05-kr-reading-latest` | 2027-01-05(화) 15:40 · 17:40 | `kr.info.latest`를 켤지 |
  | `2027-01-07-return-path-compare` | 2027-01-07(목) 16:00 · 18:00 | 손절 뒤 복귀 기록([ADR 0063](adr/0063-stop-return-path.md)의 SHADOW) 다섯 세션을 장부 손계산과 견줄 때(ON은 그 뒤 시장별로 다시 확인받음) |
  | `2027-01-11-kr-stop-fill-on` | 2027-01-11(월) 15:40 · 17:40 | 한국 장중 스탑 체결 기록([ADR 0045](adr/0045-kr-intraday-stop-fill.md))을 ON으로 켤지 |
  | `2027-01-21-cot-regime-check` | 2027-01-21(목) 23:40 · 23:55 | COT 휴일 주 자료의 실제 기준일, 그날 밤 국면 기록이 NFCI가 묵어 '판정 불가'로 남았는지([2026-12-28 기록](qa/2026-12-28-defects.md)) |
  | `2027-04-20-tailscale-key` | 2027-04-20(화) 16:00 · 18:00 | 운영 서버의 Tailscale 접속 키가 끝나기 전에 만료를 끄거나 다시 인증하기 |

  - 01-05의 글과 조건 파일은 저장소에 있습니다(2026-12-24 21:24 등록). 나머지 다섯의 글은 **서버에만 있는 추적하지 않는 파일**이라 같은 이름을 커밋하지 않습니다. 조건 파일은 01-05와 01-11에만 있어, 이미 켰으면 보내지 않습니다.
  - 01-04·01-11은 2026-12-26 19:07에(사용자 "모두 권장안대로"), 01-07은 2026-12-29 18:03에(사용자 "등록해") 등록했습니다. 01-04의 글에는 2026-12-28 21:04에 월요일 확인에서 넘긴 것과 COT 확인을 더했습니다.
  - 01-11은 처음에 01-08(금)로 권했던 것입니다. 01-05와 같은 주라 '시장마다 한 주에 하나'에 어긋나 다음 주로 옮겼습니다. 규칙 계좌 재선정일(01-05·01-19)도 피합니다.
  - 01-21과 04-20은 2026-12-30 19:14에(사용자 "등록해") 등록했습니다. 등록하기 전 crontab은 서버 `backups/crontab-before-remind-20261230-evening.bak`에 있습니다.
    01-21만 밤에 보내는 까닭은 국면 기록이 23시에서 23시 30분 사이에 남기 때문입니다. 낮에 보내면 그날 기록을 아직 볼 수 없습니다.
  - 서버의 Tailscale 접속 키는 2027-05-02(일) 00:19 KST에 끝납니다(2026-12-30에 읽음). 끝나면 그 기기로 드나드는 Tailscale 연결이 멈추므로([공식 문서](https://tailscale.com/docs/features/access-control/key-expiry)) 화면과 평소 쓰는 ssh가 함께 끊깁니다. 비상용 ssh는 다른 길입니다.
    - 만료일은 서버에서 `tailscale status --json`의 `Self.KeyExpiry`로 봅니다.
    - 권하는 길은 사용자가 관리 화면 Machines의 서버 줄 메뉴에서 Disable Key Expiry를 누르는 것입니다. 공식 문서도 믿는 서버를 그 예로 듭니다.
    - 다시 인증(`tailscale up --force-reauth`)은 접속이 끊길 수 있어, 공식 문서와 도움말이 다른 접속 길 없이 ssh로 하지 말라고 합니다. 하려면 비상용 ssh가 되는지 먼저 보고 사용자에게 확인받습니다.
    - 기한을 넘겼으면 같은 메뉴의 Temporarily extend key가 30분을 늘려 줍니다. 그 안에 만료를 끄거나 다시 인증합니다.
  - 끝난 것: `2026-12-30-first-results-check`(12-30 16:10에 보냄)는 알림이 가리킨 확인을 마치고 그날 17시대에 지웠습니다(결과는 [ADR 0018](adr/0018-paper-trading-guardrails.md) 끝 절과 [2026-12-28 기록](qa/2026-12-28-defects.md)의 '배포'). 지우기 전 crontab은 서버 `backups/crontab-before-remind-20261230.bak`, 글은 `backups/reminders-20261230/`에 있습니다.
  - 끝난 것: `2026-12-29-return-path-shadow`(복귀 기록을 켤지)와 `2026-12-29-deploy-four-fixes`(QA-1163 ~ 1166의 배포)는 둘 다 2026-12-29에 끝나 그날 17시대에 지웠습니다. 지우기 전 crontab은 서버 `backups/crontab-before-remind-20261229.bak`·`backups/crontab-before-remind-20261229-shadow.bak`, 글은 `backups/reminders-20261229/`에 있습니다.
  - 끝난 것: `2026-12-28-monday-check`(12-28 16:20에 보냄)는 알림이 가리킨 확인을 마치고 2026-12-28 21:04 KST에 지웠습니다([결과](qa/2026-12-28-defects.md)). 지우기 전 crontab은 서버 `backups/crontab-before-remind-20261228.bak`, 글은 `backups/reminders-20261228/`에 있습니다(12-26에 줄이기 전의 글과 crontab은 `backups/2026-12-28-monday-check.before-20261226.txt`·`backups/crontab-before-remind-20261226.bak`).
  - 끝난 것: `2026-12-23-guru-check`·`2026-12-23-deploy-night-check`·`2026-12-24-deploy-next-check`는 알림이 가리킨 확인을 마치고 2026-12-24 21:24 KST에 지웠습니다(그 확인에서 빠뜨린 둘은 같은 날 21:48에 다시 봄 — [결함 기록](qa/2026-12-24-defects.md) QA-1154·1155). 지우기 전 crontab은 서버 `backups/crontab-before-remind-20261224.bak`, 서버에만 있던 글 셋은 `backups/reminders-20261224/`로 옮겼습니다.
  - 끝난 것: `2026-12-23-frame-replay`(12-23 수 16:30·18:30 KST, 프레임 펼치기 재실행 대조를 볼 때 — 2026-12-19 03:45 KST 등록, 사용자 "등록해 줘"). 글은 **서버에만 있는 추적하지 않는 파일**입니다(배포 없이 등록하려고 — 같은 이름을 저장소에 커밋하면 다음 배포의 병합이 막히므로 커밋하지 않음, 꼴은 저장소에 잠깐 넣어 `tests/test_remind_script.py`로 확인). 조건 파일은 없고(설정 키로 가릴 수 없는 일), 등록 전 crontab 사본은 서버 `backups/crontab-before-remind-20261219.bak`, cron과 같은 환경(`env -i`)의 `--print`·`--check`만 확인했습니다(시험 전송은 하지 않음). 2026-12-23 17:54 KST에 대조를 끝내고 지웠습니다.
  `2026-12-21-close-only-deploy`(장중 판단 마감 전 한 번의 배포와 설정 v38 저장 — 2026-12-21 08:00 KST 등록)는 그 일이 끝나 2026-12-21 19:25 KST 저장 뒤에 cron 줄과 서버의 글 파일을 지웠습니다(지우기 전 사본은 서버 `backups/crontab-before-remind-cleanup-20261221.bak`, 남은 crontab 여덟 줄).
- **그 전 정리**: 2026-12-18 19:30 KST에 정리했습니다(사용자 요청 "알림 예약 정리해 줘"). 서버 crontab의 `remind.sh` 아홉 줄을 지웠고(남은 일곱 줄은 그대로 — 지우기 전 사본은 서버 `backups/crontab-before-clean-20261218.bak`),
  지난 글과 조건 파일 열넷을 저장소에서 지웠습니다(서버 폴더의 것은 다음 배포 때 사라짐 — 그때까지 남아 있어도 보내는 cron 줄이 없음). 스크립트와 시험은 다음 예약을 위해 그대로 둡니다.
- **지난 예약**(2026-12-07 02:47 KST 배포 `main@6b45d513` 뒤 등록 — cron 여덟 줄, 등록 전 crontab 사본은 서버 `backups/crontab-before-remind-20261207.bak`, cron과 같은 환경(`env -i`)의 시험 전송 한 통 성공. '이미 했는지' 확인은 2026-12-08 17:42 KST 배포 `main@20ae6f69`부터 — 같은 환경의 `--check`로 남은 다섯 이름이 모두 '아직'으로 읽힘. 날짜는 [ADR 0018](adr/0018-paper-trading-guardrails.md) 끝 절의 켜는 순서(안)입니다. 순서가 밀리면 글 파일 이름과 cron 줄을 함께 고쳐 다시 배포합니다. 12-10 프레임 v20 알림은 2026-12-09에 더한 아홉째 줄입니다 — 2026-12-09 17:22 KST 배포 `main@490e8f89` 뒤 등록, 사본 `backups/crontab-before-remind-20261209.bak`):

| 보내는 때(KST) | 이름 | 할 일 | 이미 했는지(`.done`) |
|---|---|---|---|
| 12-07(월) 15:40 | `2026-12-07-hold-release` | 153130 기업행위 보류 풀기(오늘 풀지 정함 — 21:00 전) | 없음(지남) |
| 12-08(화) 15:40 | `2026-12-08-hold-release` | 같은 일의 마지막 날(이미 풀었으면 무시) | 없음(지남 — 12-07에 풀었는데도 감) |
| 12-08(화) 16:00 | `2026-12-08-us-review-errors` | 미국 `reviewErrors`(22:45 결정 전) | 없음(지남 — 12-08 17:02 저장) |
| 12-09(수) 16:00 | `2026-12-09-kr-intraday-values` | 한국 `kr.intradayValues`(12-10 07:00 결정 전) | `kr.intradayValues` = true(12-09 17:25 저장 — 16:00 알림은 그 전에 감) |
| 12-10(목) 15:40 | `2026-12-10-frame-v20` | 프레임 v20 저장(Claude Code 세션에 "프레임 v20 저장해" — 22:45 미국 결정 전, 2026-12-09 사용자 지시로 더함 — 12-10 새벽에 둘째 묶음을 합치며 글을 고침: 규칙 열여섯 개·메모 일곱 개) | 없음(조건은 설정 키만 봄 — 프레임 판은 가리지 못함) |
| 12-14(월) 16:00 | `2026-12-14-us-intraday-values` | 미국 `intradayValues`(22:45 결정 전) | `intradayValues` = true |
| 12-16(수) 16:00 | `2026-12-16-kr-frame-refs` | 한국 `kr.frameRefs`(사용자가 화면에서 — 12-17 07:00 결정 전) | `kr.frameRefs` = true |
| 12-17(목) 16:00 | `2026-12-17-us-shadow` | 미국 펼치기 SHADOW(사용자가 화면에서 — 22:45 결정 전) | `frameActivation` = SHADOW 또는 ON |
| 12-18(금) 16:00 | `2026-12-18-kr-shadow` | 한국 펼치기 SHADOW(사용자가 화면에서 — 12-21 07:00 결정 전) | `kr.frameActivation` = SHADOW 또는 ON |

- **정리**: 마지막 알림이 지나면 cron 줄을 지우고(`crontab -l | grep -v 'scripts/vultr/remind.sh' | crontab -`) 지난 글 파일(과 `.done`)도 저장소에서 지웁니다.
  남겨 둬도 다시 보내지는 않습니다(해 대조).

### 버전 목록 (보안 공지 — [ADR 0046](adr/0046-security-notices.md))

`/security` 화면이 보호나라 공지와 대조하는 버전 목록은 `scripts/vultr/inventory.sh`가 모읍니다 — 호스트(서버에서만: dpkg 패키지·커널·Docker·Compose·
Tailscale·apt 보류 목록, `apt-get update`는 하지 않고 목록을 마지막으로 받은 시각을 함께 넘김, 패키지 변경 기록 `changelog.Debian.gz`의 CVE 번호 —
원본 패키지·버전마다, 실행 중인 커널은 `kernel`로 합침, 서버에서 약 3초)와 컨테이너 여섯(postgres·backend·frontend·collector·browser·
caddy — 런타임·의존성·컨테이너 OS 패키지)을 구역마다 따로 읽고, 구역마다 `/etc/os-release`의 ID·VERSION_ID·VERSION_CODENAME도 함께 읽어(배포판 보안 추적기 조회의
배포판·스위트 — 2026-11-21 덧붙임), `docker compose exec -T collector python -m app.inventory`의 표준입력으로 넘깁니다(틀리면
수집기가 아무것도 쓰지 않음). 읽지 못한 구역은 `failed`로 넘겨 화면이 그 구역 제품을 '확인 필요'로 둡니다. 버전은 운영 DB에만 남고 출력·syslog에는 건수만
찍힙니다(`journalctl -t my-macro-inventory`). `deploy.sh`가 끝에서 한 번 부르고(실패해도 배포는 성공), 손으로는 `bash scripts/vultr/inventory.sh`.
cron 등록 제안(서버 ubuntu — 서버 시간대는 UTC, 매일 07:20·22:20 UTC = 16:20·07:20 KST, 여러 번 돌려도 한 줄):

```bash
(crontab -l 2>/dev/null | grep -v 'scripts/vultr/inventory.sh'; echo '20 7,22 * * * /home/ubuntu/My_macro_dashboard_v2/scripts/vultr/inventory.sh') | crontab -
```
