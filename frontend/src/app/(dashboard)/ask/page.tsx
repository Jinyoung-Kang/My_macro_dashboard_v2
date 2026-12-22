import { EmptyState, PageHeader } from "@/components/ui";

/**
 * 문답(/ask, 운영자 전용 — ADR 0059). 지금은 자리만 있고 서버에 묻지 않습니다 — 화면 작업이 components/screens/ask로 채웁니다.
 *
 * 다른 운영자 화면처럼 메뉴에서만 감추고(lib/access OWNER_ONLY_MENUS) 실제 차단은 백엔드가 합니다(`/api/ask*` 전부 운영자 전용).
 */
export default function AskPage() {
  return (
    <div className="flex flex-col gap-4 lg:gap-6">
      <PageHeader title="문답" description="저장된 모의 매매 기록과 시장 자료로 질문에 답하는 화면입니다. 질문과 답은 저장하지 않습니다." />
      <EmptyState message="문답이 아직 준비되지 않았습니다." />
    </div>
  );
}
