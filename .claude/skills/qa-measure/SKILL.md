---
name: qa-measure
description: QA 스택으로 성능·화면을 재거나 브라우저로 시험할 때의 점검표 — QA 스택 띄우기·복원·씨앗, 도구 고르기(API 응답·부하·Lighthouse·화면 API와 CLS·SQL·먹통·화면 안 이동·렌더 횟수·화면 감사·연기 시험), 결과 다루기. "성능 재 줘", "화면 감사", "연기 시험", "make smoke", "QA 스택", "밀림(CLS) 재 줘" 같은 말에 쓴다.
---

# QA 측정 점검표

순서와 가리킴만 둔다. 도구 표의 원본은 `docs/DEVELOPMENT.md` §2 '성능·화면 측정 도구'·'브라우저 연기 시험', 규칙의 원본은 `CLAUDE.md`다.

## 하지 않는 것 (CLAUDE.md 규칙 그대로 — 여기서 새로 만들지 않음)

- 운영 DB(`macrodash`)로 테스트하지 않는다.
- 부하·장애·브라우저 시험은 로컬 스택(3002/8082/8002/5434)이 아니라 QA 스택에서 한다.
- 화면 감사 캡처는 커밋하지 않는다.
- 실제 계좌 자료를 QA 기록·시험 자료에 넣지 않는다.
- v1·v3 폴더·볼륨·스택을 건드리지 않는다.
- 다른 작업 폴더에서 띄운 QA 스택은 묻고 나서 다시 빌드하거나 내린다.

## 1. QA 스택

- 이름·포트: compose 프로젝트 `my_macrodash_v2_qa`, 13002/18082/18002/15434·프록시 18890, 비밀값 `.env.qa`, 외부는 차단 프록시(CLAUDE.md '명령').
- 띄우기 전에 `docker ps --format '{{.Names}}\t{{.Label "com.docker.compose.project.working_dir"}}'`로 떠 있는 QA 스택과 그 작업 폴더를 본다.
- 띄우기: `bash scripts/qa/qa-stack.sh up`(로그인 모드), `QA_NO_LOGIN=1 bash scripts/qa/qa-stack.sh up`(로그인 없는 모드 — 화면 감사·`page-apis.js`는 이쪽).
  작업 폴더의 코드로 빌드한다. 화면만 다시 빌드할 때는 띄울 때와 **같은 모드 접두어**로 `[QA_NO_LOGIN=1] bash scripts/qa/qa-stack.sh compose build frontend` →
  `[QA_NO_LOGIN=1] bash scripts/qa/qa-stack.sh compose up -d frontend`(접두어가 다르면 다른 compose 파일 묶음으로 다시 만들어짐).
- 자료: 로컬 `make backup`으로 뜬 덤프를 `bash scripts/qa/qa-stack.sh restore F=<파일>`(실제 매매·ISA 표는 비움).
- 씨앗: `scripts/qa/smoke-seed.sql`·`scripts/qa/security-seed.sql`(13F 즐겨찾기·보안 공지 상세 `/security/900001` — 둘 다 `make smoke`가 넣음), `scripts/qa/perf-seed.py`(운영 규모 합성).

## 2. 도구 고르기

- `docs/DEVELOPMENT.md` §2 '성능·화면 측정 도구'의 표에서 알고 싶은 것으로 고른다. 한 경로만이면 `--only`·`--routes <파일>`.
- 화면 밀림(CLS)은 `page-apis.js`. 새 구역 때문인지 가를 때는 그 구역의 요청을 `--block`으로 막고 다시 재 견준다.
- 숫자를 견줄 때는 같은 스택·같은 자료로 전후를 잰다. 지난 값은 `docs/specs/*progress*.md`·`docs/qa/`에서 찾는다.

## 3. 결과

- 결과 파일·캡처는 작업 폴더(scratchpad)나 임시 폴더에 둔다. 기록에는 숫자와 경로만 적는다(화면 글 없이).
- 이번 변경과 무관한 실패는 원인을 확인해 따로 보고한다(예: 씨앗이 없는 화면).
