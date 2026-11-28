---
name: deliver-main
description: 작업 가지를 시험해 main에 반영하고 push·CI까지 확인하는 점검표 — 가지와 커밋 규칙, 결함 두 커밋, 시험(여러 벌·CI와 같은 JDK 21), 본체 폴더 main fast-forward, push, CI 6개 job, 보고 형식, Dependabot PR 처리. "main에 올려", "반영해", "push해", "CI 확인해", "의존성 PR 처리해 줘" 같은 말에 쓴다.
---

# main 반영 점검표

순서와 가리킴만 둔다. 설명의 원본은 `docs/DEVELOPMENT.md` §2(시험)·§4-2(의존성 보안)·§5(Git), 규칙의 원본은 `CLAUDE.md` '전달 방식'·'절대 규칙'과 전역 CLAUDE.md다.

## 하지 않는 것 (CLAUDE.md·전역 CLAUDE.md 규칙 그대로 — 여기서 새로 만들지 않음)

- `git pull`을 쓰지 않는다 — 코드 받기는 `make update`.
- force push와 히스토리 변경은 실행 전에 사용자 확인을 받는다.
- `Local_macro_dashboard_v3`·`My_macro_dashboard_v1` 저장소에는 올리지 않는다.
- Dependabot 커밋을 그대로 올리지 않는다.
- 비밀값·`.env`를 커밋하지 않는다(저장소는 공개).

## 1. 가지와 커밋

- 가지 `claude/<주제>-YYYY-MM`. 커밋 메시지 `type(scope): 요약` — 요약은 한국어, 끝에 `Co-Authored-By` 줄.
- 옮기는 커밋과 고치는 커밋을 나눈다. 결함은 재현 `test(QA-###)`(수정 전엔 xfail/@Disabled) → 근본 원인 `fix(QA-###)` 두 커밋.
- 결함·ADR·스키마 번호는 시작할 때 main에서 다시 본다(`docs/improve/PROGRESS.md`의 '다음 번호', `docs/adr/`).
- 파일은 경로를 적어 더한다. `.claude/` 아래(스킬)도 경로로 — 작업 폴더·개인 설정은 `.gitignore`가 막는다.

## 2. 시험

- 모든 커밋이 `make test`를 통과한다. 여러 벌을 함께 돌릴 때는 `make test-isolated`(§2).
- 백엔드는 CI(Temurin 21)와 이 PC(JDK 25)의 판이 다르다 — §2 'CI와 같은 판(JDK 21)으로 재기'(같은 테스트 DB라 `make test-backend`와 겹치지 않게).
- 화면을 바꿨으면 QA 측정은 스킬 `qa-measure`.

## 3. 반영

- 본체 폴더에서 한다(`.claude/worktrees/…` 안에서는 `git checkout main`이 실패).
- `git fetch` → `origin/main`이 움직였으면 번호·충돌을 다시 본다 → `git switch main` → `git merge --ff-only <가지>` → `git push origin main`.
- CI 6개 job을 확인한다(`gh run list --branch main` → `gh run watch <id> --exit-status`). GitHub 쪽 사정으로 취소된 job("job was not acquired by Runner")만 다시 돌리고 코드 실패와 구분해 보고한다.
- 403이면 §5의 해결 순서.

## 4. 보고

- 커밋 번호와 CI run, 돌고 있는 코드를 바꾸면 "`make up` 하세요"(했으면 그 사실). 서버에 올릴 변경이면 스킬 `vultr-deploy`.

## Dependabot PR (§4-2)

- 사용자가 "의존성 PR 처리해 줘"라고 하면: 그 가지를 받아 시험(pip이면 `make constraints`) → 한국어 커밋으로 다시 커밋 → main 반영 → PR 닫기.
- 주간 의존성 점검이 빨강이면 공시를 보고 고치거나, 사용자가 보류를 정하면 `scripts/qa/dep-audit-ack.txt`에 한 줄.
