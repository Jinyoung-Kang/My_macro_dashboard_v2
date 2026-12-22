-- =============================================================================
-- V50__source_alerts_aged.sql
-- 자료 날짜 점검(ADR 0061, 계약 docs/specs/2026-12-22-ask-checks-contract.md §4-3) — source_alerts의 종류에 aged를 더함. 새 표 없음.
--
-- - aged: 수집은 성공했지만 받은 자료의 날짜가 멈춘 사건. 네 종류(blocked·format·failed·stale)는 그대로이고, alert_key도 '태스크|종류' 그대로입니다.
-- - 쓰는 쪽은 그대로 백엔드 store.SourceAlertStore 하나입니다(ADR 0008).
-- - 여러 번 실행해도 안전합니다(make db-test는 파일마다 매번 다시 실행): 제약을 지우고 같은 이름으로 다시 만듦. 이름은 V34의 이름 없는 CHECK에
--   PostgreSQL이 붙인 source_alerts_kind_check입니다.
-- =============================================================================

ALTER TABLE source_alerts DROP CONSTRAINT IF EXISTS source_alerts_kind_check;
ALTER TABLE source_alerts ADD CONSTRAINT source_alerts_kind_check CHECK (kind IN ('blocked', 'format', 'failed', 'stale', 'aged'));
