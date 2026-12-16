# 문제가 생기면

증상별 원인과 해결을 모아 둔 문서입니다(2026-12-16에 README에서 옮김).

---

**먼저 `make doctor`.** 컨테이너 → 수집기 → DB → 백엔드 → 화면 순으로 검사하고
*가장 먼저 고칠 것 한 가지*를 알려 줍니다.

### 가장 흔한 네 가지

| 증상 | 원인 / 해결 |
|---|---|
| 화면이 전부 "데이터 없음" | 수집기가 아직 안 돌았습니다. `make collect-all` |
| **고쳤다는 기능이 화면에 없음** | 그 코드로 빌드되지 않았습니다. 화면 왼쪽 아래 버전과 `make version`을 보세요. `git pull` 말고 `make update` |
| 로그인 후 401 반복 | `FRONTEND_ORIGIN`과 실제 접속 주소가 다릅니다 (`localhost`와 `127.0.0.1`은 다른 오리진) |
| **화면이 "백엔드 API에 연결하지 못했습니다"** | 백엔드 컨테이너가 뜨지 못했습니다. 흔한 원인은 `port is already allocated` — 8080을 다른 컨테이너·프로그램이 잡고 있습니다. `make up`이 기동 전에 누가 잡았는지 알려 줍니다(`bash scripts/ports.sh check`). 끄거나 `.env`의 `BACKEND_PORT`를 바꾸세요 |

### 수집이 비어 있을 때

| 사유 문구 | 해결 |
|---|---|
| `yfinance(…)가 빈 응답을 받았습니다` | yfinance가 낡았습니다. `make update && make up` |
| `CSV HTTP 403` | FRED 웹 CSV 차단. `.env`에 무료 `FRED_API_KEY` |
| `SEC_USER_AGENT가 설정되지 않았습니다` | `.env`에 본인 이메일 (키 아님) |
| `429 Too Many Requests` | Yahoo 호출 한도. 잠시 후 재시도 |
| 투자주체가 `(지원 안 함)` | Naver 페이지 폐지(HTTP 410). 외국인·기관은 정상 |

### 그 외

| 증상 | 해결 |
|---|---|
| AI 리포트가 `N초 안에 응답하지 않았습니다` | `자동 탐색`을 고르거나 `AI_TIMEOUT_SECONDS`를 늘리세요 |
| 복사 버튼이 안 먹음 | 브라우저는 `https`나 `localhost`가 아닌 주소에서 클립보드를 막습니다. 이 저장소의 화면은 이 PC의 `localhost`(다른 기기에서는 열리지 않음 — 포트가 모두 127.0.0.1)와 서버의 Tailscale `https` 주소로만 열립니다. 막히면 화면이 사유를 표시합니다 |
| KRX 선물이 "추정치" | `KRX_API_KEY` 미설정. KODEX 200 기반 폴백입니다 |
| 수급 레이더에 "누적 이력" 경고 | 외부 소스가 모두 실패해 저장된 이력을 보는 중입니다. **날짜**를 확인하세요 |
| 교차 검증이 "확인 못 함"만 나옴 | 시간 조건입니다. 시세 대조는 장 마감 후, 수급 대조는 정규장 중에만 가능합니다. 토스 3항목은 토스 키가 있어야 하고, 원/달러는 매크로 화면 저장본이 1시간 이내여야 합니다 |
| `git push`가 403 | 이 PC에 저장된 GitHub 토큰(gh CLI) 문제입니다 → [docs/DEVELOPMENT.md](DEVELOPMENT.md) |

> 전체 증상 표와 맥 환경 문제는 [docs/LOCAL_SETUP.md](LOCAL_SETUP.md),
> Git 관련은 [docs/DEVELOPMENT.md](DEVELOPMENT.md)에 있습니다.
