import { AskScreen } from "@/components/screens/ask/AskScreen";

/**
 * 문답(/ask, 운영자 전용 — ADR 0059). 라우트는 얇게, 그리기는 components/screens/ask의 AskScreen.
 *
 * 다른 운영자 화면처럼 메뉴에서만 감추고(lib/access OWNER_ONLY_MENUS) 실제 차단은 백엔드가 합니다(`/api/ask*` 전부 운영자 전용).
 */
export default function AskPage() {
  return <AskScreen />;
}
