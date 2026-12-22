/**
 * 문답 화면 모듈의 경계를 소스로 지킵니다(ADR 0059·0060).
 *
 *  - 실제 계좌 조회(brokerage)·실제 매매(realtrade)·ISA 모듈을 가져오지 않고 그 API 경로도 쓰지 않는다 — 계좌의 값은 `/api/ask/account`의 카드로만
 *  - 서버를 부르는 길은 endpoints.ask.* 셋뿐이다
 *  - 질문·답·카드의 값을 브라우저 저장소에 쓰지 않는다
 *  - 답의 메모리(hooks/useAsk)는 계좌 카드를 모른다
 */
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { dirname, join, relative, resolve } from "node:path";
import { describe, expect, it } from "vitest";

const root = resolve(__dirname, "../../../..");

function tsFiles(dir: string): string[] {
  return readdirSync(dir).flatMap((name) => {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) return name === "__tests__" ? [] : tsFiles(path);
    return /\.tsx?$/.test(name) ? [path] : [];
  });
}

const files = [
  ...tsFiles(join(root, "components", "screens", "ask")),
  ...tsFiles(join(root, "app", "(dashboard)", "ask")),
  join(root, "hooks", "useAsk.ts"),
  join(root, "lib", "ask.ts"),
  join(root, "lib", "types", "ask.ts"),
];

/** 주석을 뗀 코드 — 규칙을 설명하는 주석이 걸리지 않게. */
const codeOf = (path: string) =>
  readFileSync(path, "utf8").replace(/\/\*[\s\S]*?\*\//g, "").replace(/(^|[^:])\/\/.*$/gm, "$1");

/** 가져오는 모듈의 경로(src 기준, 확장자 없음) — 별칭(@/)·상대 경로만. */
const importsOf = (path: string): string[] =>
  [...readFileSync(path, "utf8").matchAll(/(?:from|import)\s*\(?\s*["']([^"']+)["']/g)]
    .map((match) => match[1])
    .flatMap((spec) => (spec.startsWith("@/") ? [spec.slice(2)] : spec.startsWith(".") ? [relative(root, resolve(dirname(path), spec))] : []));

const REAL_MODULE = /^(?:components\/screens|lib|lib\/types)\/(?:brokerage|realtrade|isa)(?:\/|\.ts|$)/;
const REAL_PATH = /\/api\/(?:brokerage|realtrade|manual|toss|isa)\b|endpoints\s*\.\s*(?:brokerage|realtrade|isa|toss)\b/;

/** 파일마다 정규식에 걸린 글. */
const hits = (pattern: RegExp, code = codeOf) =>
  files.flatMap((path) => [...code(path).matchAll(new RegExp(pattern, "g"))].map((match) => `${relative(root, path)}: ${match[0]}`));

describe("문답 화면 경계", () => {
  it("보는 파일이 모두 있고, 검사기가 막을 것을 실제로 잡는다", () => {
    for (const path of files) expect(existsSync(path), path).toBe(true);
    expect(files.map((path) => relative(root, path))).toEqual(expect.arrayContaining([
      "components/screens/ask/AccountCards.tsx", "components/screens/ask/AskScreen.tsx", "app/(dashboard)/ask/page.tsx",
    ]));
    for (const target of ["components/screens/isa/IsaSection", "lib/isa", "lib/types/realtrade", "lib/brokerage"]) expect(target).toMatch(REAL_MODULE);
    for (const path of ["endpoints.isa.view", "/api/manual/isa", "/api/brokerage/account"]) expect(path).toMatch(REAL_PATH);
  });

  it("실제 계좌·실제 매매·ISA 모듈과 경로를 쓰지 않는다", () => {
    const crossings = files.flatMap((path) => importsOf(path).filter((target) => REAL_MODULE.test(target)).map((target) => `${relative(root, path)} → ${target}`));
    expect(crossings).toEqual([]);
    expect(hits(REAL_PATH)).toEqual([]);
  });

  it("서버는 endpoints.ask의 셋으로만 부른다 — fetch·지우기·고치기 없음, 쓰기는 질문 하나", () => {
    const used = files.flatMap((path) => [...codeOf(path).matchAll(/endpoints((?:\.\w+)+)/g)].map((match) => match[1]));
    expect([...new Set(used)].sort()).toEqual([".ask.account", ".ask.question", ".ask.status"]);
    expect(hits(/\bfetch\s*\(|\bapi(?:Delete|Patch)\b|["'`]\/api\//)).toEqual([]);
    const posts = files.flatMap((path) => [...codeOf(path).matchAll(/\bapiPost\s*(?:<[^>()]*>)?\s*\(\s*([^,)]+)/g)].map((match) => match[1].trim()));
    expect(posts).toEqual(["endpoints.ask.question"]);
  });

  it("브라우저 저장소를 쓰지 않는다 — 저장소를 쓰는 훅도", () => {
    expect(hits(/localStorage|sessionStorage|indexedDB|document\.cookie|\buseRemembered\b|\buseRecentEntities\b|\buseDismissed\b/)).toEqual([]);
  });

  it("답의 메모리는 계좌 카드를 모른다", () => {
    const code = codeOf(join(root, "hooks", "useAsk.ts"));
    expect(code).not.toMatch(/AskAccount|askAccount|AccountCard|ask\.account/);
  });
});
