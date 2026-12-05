"""
tests/test_migrations.py
스키마 버전 관리 (ARC-01).

[왜 필요한가]
예전에는 V1__init.sql을 기동할 때마다 다시 실행해서, 이미 있는 DB를 바꾸는 변경(예: 쓰지 않는
인덱스 삭제)을 넣어도 다음 기동 때 V1이 되돌려 놓았습니다. 파일마다 한 번만 적용하고 기록을
남기는지, 번호 순서(문자열 순서가 아님)를 지키는지, 실패하면 전부 되돌리는지 확인합니다.
"""
from __future__ import annotations

import re
import uuid
from pathlib import Path

import psycopg
import pytest
from psycopg.rows import dict_row

from app import migrations

REPO_MIGRATIONS = Path(__file__).resolve().parents[2] / "db" / "migrations"


@pytest.fixture()
def conn(database_url):
    """테스트 전용 스키마 안에서만 동작하는 연결."""
    schema = f"test_mig_{uuid.uuid4().hex[:10]}"
    with psycopg.connect(database_url, autocommit=True) as admin:
        admin.execute(f'CREATE SCHEMA "{schema}"')
    connection = psycopg.connect(
        database_url, autocommit=True, row_factory=dict_row,
        options=f"-csearch_path={schema}",
    )
    try:
        yield connection
    finally:
        connection.close()
        with psycopg.connect(database_url, autocommit=True) as admin:
            admin.execute(f'DROP SCHEMA IF EXISTS "{schema}" CASCADE')


def _write(directory, name, sql):
    (directory / name).write_text(sql, encoding="utf-8")


def test_번호_순서대로_한_번씩_적용하고_기록한다(conn, tmp_path):
    _write(tmp_path, "V1__init.sql", "CREATE TABLE IF NOT EXISTS t (id INT);")
    _write(tmp_path, "V2__add_column.sql", "ALTER TABLE t ADD COLUMN IF NOT EXISTS name TEXT;")
    _write(tmp_path, "V10__index.sql", "CREATE INDEX IF NOT EXISTS t_name ON t (name);")
    _write(tmp_path, "README.md", "마이그레이션이 아닌 파일은 무시")

    found = migrations.discover(tmp_path)
    assert [m.version for m in found] == [1, 2, 10]      # V10은 V2 다음 (문자열 순서라면 V10이 먼저)

    assert migrations.apply_pending(conn, found) == [1, 2, 10]
    assert migrations.apply_pending(conn, found) == []    # 두 번째 기동: 할 일 없음

    versions = [r["version"] for r in conn.execute("SELECT version FROM schema_migrations ORDER BY version")]
    assert versions == [1, 2, 10]


def test_적용한_뒤_지운_인덱스를_다시_만들지_않는다(conn, tmp_path):
    """예전 방식(V1을 매번 다시 실행)에서는 V2가 지운 인덱스를 V1이 되살렸습니다."""
    _write(tmp_path, "V1__init.sql",
           "CREATE TABLE IF NOT EXISTS t (id INT); CREATE INDEX IF NOT EXISTS t_dup ON t (id);")
    _write(tmp_path, "V2__drop_dup.sql", "DROP INDEX IF EXISTS t_dup;")
    found = migrations.discover(tmp_path)

    migrations.apply_pending(conn, found)
    migrations.apply_pending(conn, found)                 # 재기동

    exists = conn.execute("SELECT to_regclass('t_dup') AS idx").fetchone()["idx"]
    assert exists is None


def test_새_파일만_추가로_적용한다(conn, tmp_path):
    _write(tmp_path, "V1__init.sql", "CREATE TABLE IF NOT EXISTS t (id INT);")
    migrations.apply_pending(conn, migrations.discover(tmp_path))

    _write(tmp_path, "V2__more.sql", "CREATE TABLE IF NOT EXISTS u (id INT);")
    assert migrations.apply_pending(conn, migrations.discover(tmp_path)) == [2]


def test_하나라도_실패하면_전부_되돌린다(conn, tmp_path):
    _write(tmp_path, "V1__init.sql", "CREATE TABLE IF NOT EXISTS t (id INT);")
    _write(tmp_path, "V2__broken.sql", "ALTER TABLE no_such_table ADD COLUMN x INT;")

    with pytest.raises(psycopg.Error):
        migrations.apply_pending(conn, migrations.discover(tmp_path))

    assert conn.execute("SELECT to_regclass('t') AS t").fetchone()["t"] is None
    assert conn.execute("SELECT to_regclass('schema_migrations') AS m").fetchone()["m"] is None


def test_적용한_파일이_바뀌면_경고한다(conn, tmp_path, caplog):
    _write(tmp_path, "V1__init.sql", "CREATE TABLE IF NOT EXISTS t (id INT);")
    migrations.apply_pending(conn, migrations.discover(tmp_path))

    _write(tmp_path, "V1__init.sql", "CREATE TABLE IF NOT EXISTS t (id INT, x INT);")
    with caplog.at_level("WARNING"):
        assert migrations.apply_pending(conn, migrations.discover(tmp_path)) == []
    assert "V1" in caplog.text


def test_같은_번호가_둘이면_거부한다(tmp_path):
    _write(tmp_path, "V1__a.sql", "SELECT 1;")
    _write(tmp_path, "V1__b.sql", "SELECT 1;")
    with pytest.raises(ValueError):
        migrations.discover(tmp_path)


def test_저장소의_마이그레이션은_여러_번_실행해도_안전하다(conn):
    """postgres 초기화·CI가 psql로 먼저 실행해도, 수집기가 다시 적용해도 깨지지 않아야 합니다."""
    found = migrations.discover(REPO_MIGRATIONS)
    assert found, "db/migrations에서 파일을 찾지 못했습니다"
    for migration in found:                               # psql로 먼저 한 번씩 실행한 상태
        conn.execute(migration.sql)
    assert [m.version for m in found] == migrations.apply_pending(conn, found)


def test_수집기_기동은_저장소의_모든_버전을_적용한다(store):
    with store.connection() as conn:
        versions = [r["version"] for r in conn.execute("SELECT version FROM schema_migrations ORDER BY 1")]
    assert versions == [m.version for m in migrations.discover(REPO_MIGRATIONS)]


def test_디렉터리는_인자_새_설정_예전_설정_순으로_찾는다(tmp_path, monkeypatch):
    from app import store

    new_dir, old_dir = tmp_path / "new", tmp_path / "old"
    for directory in (new_dir, old_dir):
        directory.mkdir()
        _write(directory, "V1__init.sql", "SELECT 1;")

    monkeypatch.delenv("MACRO_MIGRATIONS_DIR", raising=False)
    monkeypatch.setenv("MACRO_SCHEMA_SQL", str(old_dir / "V1__init.sql"))  # 예전 설정: V1 파일 경로
    assert store._resolve_migrations_dir(None) == old_dir

    monkeypatch.setenv("MACRO_MIGRATIONS_DIR", str(new_dir))
    assert store._resolve_migrations_dir(None) == new_dir
    assert store._resolve_migrations_dir(str(old_dir)) == old_dir


def test_V2는_기본키와_겹치는_인덱스를_지우고_GIN을_레이더_행으로_좁힌다(store):
    """PERF-05. 지운 인덱스가 되살아나거나 레이더 데이터셋 이름이 바뀌면 여기서 잡힙니다."""
    from app import catalog

    with store.connection() as conn:
        rows = conn.execute(
            "SELECT indexname, indexdef FROM pg_indexes "
            "WHERE schemaname = current_schema() AND tablename IN ('observations', 'timeseries')"
        ).fetchall()
    indexes = {r["indexname"]: r["indexdef"] for r in rows}

    assert not {"idx_timeseries_lookup", "idx_observations_lookup", "idx_observations_radar_filter"} & indexes.keys()
    # 부분 인덱스는 조건의 데이터셋 이름이 정확히 같아야 쓰입니다.
    assert f"WHERE (dataset = '{catalog.OBS_RADAR}'::text)" in indexes["idx_observations_radar_payload"]


def test_QA282_결정_번호로_주문과_장중_확인을_찾는_색인이_있다(store):
    """QA-282. 결정 요약(PaperStore DECISION_SUMMARY_COLUMNS)의 결정별 주문 COUNT가 결정마다 주문 표 전체를 훑어,
    개요·결정 목록이 주문 누적에 비례해 느려졌습니다(QA 스택 합성 주문 12.2k에서 개요 17ms → 124ms, 색인 31.5ms).
    장중 확인 표의 결정 번호 외래 키 둘도 색인이 없어 계좌 초기화(결정 행 삭제)의 외래 키 검사가 표 전체를 훑었습니다."""
    with store.connection() as conn:
        rows = conn.execute(
            "SELECT tablename, indexdef FROM pg_indexes "
            "WHERE schemaname = current_schema() AND tablename IN ('paper_orders', 'paper_checkpoints')"
        ).fetchall()
    # 색인의 첫 열만 봅니다 — 그 열로 시작하는 색인이면 그 열의 같음 조건을 색인으로 찾습니다.
    leading = set()
    for r in rows:
        m = re.search(r"USING \w+ \((\w+)", r["indexdef"])
        if m:
            leading.add((r["tablename"], m.group(1)))
    assert {("paper_orders", "decision_id"),
            ("paper_checkpoints", "source_decision_id"),
            ("paper_checkpoints", "checkpoint_decision_id")} <= leading


def test_번호_파일이_없으면_아무것도_적용하지_않고_기동을_이어_간다(store, tmp_path):
    """V*__*.sql 모양이어도 번호가 아니면 마이그레이션이 아닙니다. 그때도 기동이 멈추면 안 됩니다."""
    _write(tmp_path, "Vnext__draft.sql", "SELECT 1;")
    store.init_schema(str(tmp_path))


def test_V38_관심_대상_알림_칸은_있던_줄도_꺼짐이고_다시_실행해도_안전하다(conn):
    """정보 검색 알림함 연결(계약 §9-5) — search_watches에 notify(기본 꺼짐)·notified_at(처음엔 비어 있음). 백엔드 표라 백엔드만 씁니다."""
    found = migrations.discover(REPO_MIGRATIONS)
    v38 = next(m for m in found if m.version == 38)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 38])
    user = conn.execute("INSERT INTO users (email, password_hash, role) VALUES ('v38@example.org', 'x', 'MEMBER') "
                        "RETURNING id").fetchone()["id"]
    conn.execute("INSERT INTO search_watches (user_id, entity_key, kind, name) VALUES (%s, 'topic:합성 주제', 'topic', '합성 주제')",
                 (user,))

    assert migrations.apply_pending(conn, [m for m in found if m.version <= 38]) == [38]
    conn.execute(v38.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v38.sql)

    row = conn.execute("SELECT notify, notified_at FROM search_watches").fetchone()
    assert row == {"notify": False, "notified_at": None}, "있던 관심 대상의 알림은 꺼짐"
    columns = {r["column_name"]: r for r in conn.execute(
        "SELECT column_name, data_type, is_nullable, column_default FROM information_schema.columns "
        "WHERE table_schema = current_schema() AND table_name = 'search_watches' AND column_name IN ('notify', 'notified_at')")}
    assert columns["notify"]["data_type"] == "boolean" and columns["notify"]["is_nullable"] == "NO"
    assert columns["notify"]["column_default"] == "false"
    assert columns["notified_at"]["data_type"] == "timestamp with time zone" and columns["notified_at"]["is_nullable"] == "YES"

    conn.execute("INSERT INTO search_watches (user_id, entity_key, kind, name) VALUES (%s, 'topic:합성 둘', 'topic', '합성 둘')",
                 (user,))
    assert conn.execute("SELECT notify FROM search_watches WHERE entity_key = 'topic:합성 둘'").fetchone()["notify"] is False
    with pytest.raises(psycopg.errors.NotNullViolation):
        conn.execute("UPDATE search_watches SET notify = NULL")


def test_V39_두_번_적용해도_되고_용도_article을_받는다(conn):
    """정보 검색 본문 보기(ADR 0043) — fetch_budgets의 용도에 article(하루 전체 '*'·기사 호스트·구글 경유 풀기). 있던 줄은 그대로, 모르는 용도는 막음."""
    found = migrations.discover(REPO_MIGRATIONS)
    v39 = next(m for m in found if m.version == 39)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 39])
    conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES ('finviz.com', 'search', '2026-11-17', 3)")
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day) VALUES ('*', 'article', '2026-11-17')")

    assert migrations.apply_pending(conn, [m for m in found if m.version <= 39]) == [39]
    conn.execute(v39.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v39.sql)

    for host in ("*", "news.example.com", "news.google.com"):
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day, budget_used) VALUES (%s, 'article', '2026-11-17', 1)", (host,))
    assert conn.execute("SELECT budget_used FROM fetch_budgets WHERE host = 'finviz.com'").fetchone()["budget_used"] == 3
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("INSERT INTO fetch_budgets (host, purpose, budget_day) VALUES ('x.example', 'body', '2026-11-17')")
    names = [r["conname"] for r in conn.execute(
        "SELECT conname FROM pg_constraint WHERE conrelid = 'fetch_budgets'::regclass AND contype = 'c' ORDER BY 1")]
    assert names == ["fetch_budgets_budget_used_check", "fetch_budgets_purpose_check"], "같은 이름 하나만(다시 실행해도 늘지 않음)"


def test_본문_보기_예산은_store의_한_함수로_센다(store):
    from datetime import date

    day = date(2026, 11, 17)
    assert [store.take_search_budget("*", "article", day, 2) for _ in range(3)] == [True, True, False]
    assert store.take_search_budget("news.example.com", "article", day, 20) is True
    assert store.take_search_budget("*", "article", date(2026, 11, 18), 2) is True, "날짜가 바뀌면 1부터"


def test_V40_보안_공지_표_여섯은_두_번_적용해도_되고_틀을_지킨다(conn):
    """보안 공지(ADR 0046) — 수집기 표 다섯(공지 둘·버전 목록 셋)과 백엔드 알림 기록 하나. 값은 가짜(공개 저장소)."""
    found = migrations.discover(REPO_MIGRATIONS)
    v40 = next(m for m in found if m.version == 40)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 40])
    assert migrations.apply_pending(conn, [m for m in found if m.version <= 40]) == [40]
    conn.execute(v40.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v40.sql)

    tables = {r["table_name"] for r in conn.execute(
        "SELECT table_name FROM information_schema.tables WHERE table_schema = current_schema()")}
    assert {"security_notices", "security_notice_rows", "env_inventory", "env_components", "env_pending_updates",
            "security_alerts"} <= tables

    conn.execute("INSERT INTO security_notices (ntt_id, title, posted_on, url) VALUES (1, '합성 공지', '2026-11-01', 'https://example.org/1')")
    row = conn.execute("SELECT detail_status, detail_attempts, pinned, layout, products, notes FROM security_notices").fetchone()
    assert row == {"detail_status": "pending", "detail_attempts": 0, "pinned": False, "layout": None, "products": [], "notes": []}
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("UPDATE security_notices SET detail_status = 'done'")
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("UPDATE security_notices SET layout = 'table'")
    conn.execute("INSERT INTO security_notice_rows (ntt_id, row_no, cve, product, affected, fixed) "
                 "VALUES (1, 0, 'CVE-0000-0001', '합성 제품', '1.0 미만', '1.0 이상')")
    conn.execute("DELETE FROM security_notices WHERE ntt_id = 1")
    assert conn.execute("SELECT count(*) AS n FROM security_notice_rows").fetchone()["n"] == 0, "공지를 지우면 행도"

    conn.execute("INSERT INTO env_inventory (collected_at, host_included) VALUES ('2026-11-21T00:00:00Z', false)")
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("INSERT INTO env_inventory (id, collected_at, host_included) VALUES (2, now(), true)")
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute("INSERT INTO env_inventory (collected_at, host_included) VALUES (now(), true)")
    conn.execute("INSERT INTO env_components (source, ecosystem, name, version) VALUES ('host', 'deb', 'fake-pkg', '1.0-1')")
    conn.execute("INSERT INTO env_pending_updates (package, installed, candidate, repos, security) "
                 "VALUES ('fake-pkg', '1.0-1', '1.0-2', 'fake-security', true)")
    conn.execute("INSERT INTO security_alerts (ntt_id, alerted_at) VALUES (1, now())")


def test_V41_변경_기록_CVE_표는_두_번_적용해도_되고_번호_모양을_지킨다(conn):
    """보안 공지(ADR 0046 덧붙임 2026-11-21) — 서버 배포판 패키지 변경 기록의 CVE 번호. 값은 가짜(공개 저장소)."""
    found = migrations.discover(REPO_MIGRATIONS)
    v41 = next(m for m in found if m.version == 41)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 41])
    assert migrations.apply_pending(conn, [m for m in found if m.version <= 41]) == [41]
    conn.execute(v41.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v41.sql)

    conn.execute("INSERT INTO env_changelog_cves (package, version, cve) VALUES ('fake-ssl', '9.9.9-0fake1', 'CVE-2099-0001')")
    conn.execute("INSERT INTO env_changelog_cves (package, version, cve) VALUES ('kernel', '0.0.1-fake', 'CVE-2099-1234567')")
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute("INSERT INTO env_changelog_cves (package, version, cve) VALUES ('fake-ssl', '9.9.9-0fake1', 'CVE-2099-0001')")
    for bad in ("CVE-2099-123", "cve-2099-0001", "CVE-2099-12345678", "CVE-2099-0001 "):
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute("INSERT INTO env_changelog_cves (package, version, cve) VALUES ('fake-ssl', '1', %s)", (bad,))


def test_V42_추적기_표_둘은_두_번_적용해도_되고_모양과_고친_판_조건을_지킨다(conn):
    """보안 공지(ADR 0046 덧붙임 2026-11-21 '배포판 보안 추적기') — 물어볼 것(백엔드)·물어본 결과(수집기). 값은 가짜(공개 저장소)."""
    found = migrations.discover(REPO_MIGRATIONS)
    v42 = next(m for m in found if m.version == 42)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 42])
    assert migrations.apply_pending(conn, [m for m in found if m.version <= 42]) == [42]
    conn.execute(v42.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v42.sql)

    columns = {(r["table_name"], r["column_name"]): r["is_nullable"] for r in conn.execute(
        "SELECT table_name, column_name, is_nullable FROM information_schema.columns "
        "WHERE table_schema = current_schema() AND table_name IN ('security_tracker_wants', 'distro_cve_status')")}
    assert {c for t, c in columns if t == "security_tracker_wants"} == {"distro", "suite", "package", "cve", "wanted_at"}
    assert {c for t, c in columns if t == "distro_cve_status"} == {
        "distro", "suite", "package", "cve", "status", "fixed_version", "detail", "checked_at"}
    assert {c for (t, c), nullable in columns.items() if nullable == "YES"} == {"fixed_version", "detail"}

    conn.execute("INSERT INTO security_tracker_wants (distro, suite, package, cve) VALUES ('ubuntu', 'fakecode', 'fakessl', 'CVE-2099-0001')")
    assert conn.execute("SELECT wanted_at IS NOT NULL AS ok FROM security_tracker_wants").fetchone()["ok"], "처음 넣은 시각은 기본값"
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute("INSERT INTO security_tracker_wants (distro, suite, package, cve) VALUES ('ubuntu', 'fakecode', 'fakessl', 'CVE-2099-0001')")
    for distro, suite, package, cve in (("fedora", "fakecode", "fakessl", "CVE-2099-0001"), ("ubuntu", "Fakecode", "fakessl", "CVE-2099-0001"),
                                        ("alpine", "v9.99", "Fake_ssl", "CVE-2099-0001"), ("debian", "fakedeb", "fakessl", "CVE-2099-1"),
                                        ("debian", "", "fakessl", "CVE-2099-0001")):
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute("INSERT INTO security_tracker_wants (distro, suite, package, cve) VALUES (%s, %s, %s, %s)",
                         (distro, suite, package, cve))
    conn.execute("INSERT INTO security_tracker_wants (distro, suite, package, cve) VALUES ('alpine', 'v9.99', 'fakessl', 'CVE-2099-0001')")

    insert = ("INSERT INTO distro_cve_status (distro, suite, package, cve, status, fixed_version, detail, checked_at) "
              "VALUES (%s, 'fakecode', %s, 'CVE-2099-0001', %s, %s, %s, now())")
    conn.execute(insert, ("ubuntu", "fakessl", "fixed", "9.9.9-0fake1.1", "released"))
    conn.execute(insert, ("ubuntu", "fakessl-a", "not_affected", None, "DNE"))
    conn.execute(insert, ("ubuntu", "fakessl-b", "open", None, None))
    conn.execute(insert, ("ubuntu", "fakessl-c", "unknown", None, "no entry"))
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute(insert, ("ubuntu", "fakessl", "open", None, "needed"))
    for status, fixed, detail in (("fixed", None, "released"), ("open", "9.9.9-0fake1.1", "needed"),
                                  ("not_affected", "1", "DNE"), ("patched", None, None),
                                  ("fixed", "9" * 201, "released"), ("open", None, "x" * 101)):
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute(insert, ("debian", "fakessl", status, fixed, detail))
    with pytest.raises(psycopg.errors.NotNullViolation):
        conn.execute("INSERT INTO distro_cve_status (distro, suite, package, cve, status) "
                     "VALUES ('debian', 'fakedeb', 'fakessl', 'CVE-2099-0001', 'open')")


def test_V45_모은_글의_넣은_시각_칸은_있던_줄을_처음_받은_시각으로_채우고_다시_실행해도_안전하다(conn):
    """정보 검색 관심 대상의 새 글·알림 기준(QA-1012) — search_watch_items.added_at(표에 넣은 시각). 있던 칸의 값은 그대로, 있던 줄은 first_seen_at으로."""
    found = migrations.discover(REPO_MIGRATIONS)
    v45 = next(m for m in found if m.version == 45)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 45])
    insert = ("INSERT INTO search_watch_items (entity_key, item_id, kind, title, source, published_at, first_seen_at) "
              "VALUES ('topic:합성 주제', %s, 'news', '합성 제목', 'feeds', %s, %s)")
    conn.execute(insert, ("old-undated", None, "2026-11-20T22:00:00+00:00"))
    conn.execute(insert, ("old-dated", "2026-11-21T01:00:00+00:00", "2026-11-21T05:00:00+00:00"))
    before = conn.execute("SELECT item_id, published_at, first_seen_at FROM search_watch_items ORDER BY item_id").fetchall()

    assert migrations.apply_pending(conn, [m for m in found if m.version <= 45]) == [45]
    conn.execute(v45.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v45.sql)

    rows = conn.execute("SELECT item_id, published_at, first_seen_at, added_at FROM search_watch_items ORDER BY item_id").fetchall()
    assert [{k: row[k] for k in ("item_id", "published_at", "first_seen_at")} for row in rows] == before, "있던 칸의 값은 그대로"
    assert all(row["added_at"] == row["first_seen_at"] for row in rows), "있던 줄의 넣은 시각은 처음 받은 시각(판정이 그대로)"
    column = conn.execute(
        "SELECT data_type, is_nullable, column_default FROM information_schema.columns "
        "WHERE table_schema = current_schema() AND table_name = 'search_watch_items' AND column_name = 'added_at'").fetchone()
    assert column == {"data_type": "timestamp with time zone", "is_nullable": "NO", "column_default": "clock_timestamp()"}

    conn.execute(insert, ("new", None, "2026-11-20T22:00:00+00:00"))
    fresh = conn.execute("SELECT added_at, first_seen_at, now() AS moment FROM search_watch_items WHERE item_id = 'new'").fetchone()
    assert abs((fresh["moment"] - fresh["added_at"]).total_seconds()) < 60, "주지 않으면 넣는 순간"
    assert fresh["first_seen_at"].isoformat() == "2026-11-20T22:00:00+00:00"
    conn.execute(v45.sql)
    again = conn.execute("SELECT added_at FROM search_watch_items WHERE item_id = 'new'").fetchone()
    assert again["added_at"] == fresh["added_at"], "다시 실행해도 이미 채운 값을 덮지 않음"
    with pytest.raises(psycopg.errors.NotNullViolation):
        conn.execute("UPDATE search_watch_items SET added_at = NULL")


def test_V46_매매_내역의_요청_열쇠_칸은_있던_줄을_비워_두고_계좌마다_한_번만_받으며_다시_실행해도_안전하다(conn):
    """ISA 지시 없는 매매 적기의 중복 방지(QA-1035) — manual_trades.request_id와 (account, request_id) 부분 유일 색인. 값은 모두 합성입니다."""
    found = migrations.discover(REPO_MIGRATIONS)
    v46 = next(m for m in found if m.version == 46)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 46])
    conn.execute("INSERT INTO manual_accounts (code, label, market, source_book, state, started_at, start_cash) "
                 "VALUES ('fake_a', '합성 계좌', 'KR', 'kr_rules', 'ACTIVE', now(), 0), ('fake_b', '합성 계좌 2', 'KR', 'kr_rules', 'ACTIVE', now(), 0)")
    old = ("INSERT INTO manual_trades (account, at, side, symbol, quantity, price, cost_basis, price_source) "
           "VALUES (%s, now(), 'BUY', '000001', 1, 1000, 1000, 'user')")
    conn.execute(old, ("fake_a",))
    conn.execute(old, ("fake_a",))

    assert migrations.apply_pending(conn, [m for m in found if m.version <= 46]) == [46]
    conn.execute(v46.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v46.sql)

    rows = conn.execute("SELECT request_id FROM manual_trades").fetchall()
    assert [row["request_id"] for row in rows] == [None, None], "있던 줄은 비어 있음(열쇠 없는 줄은 여럿이어도 됨)"
    column = conn.execute(
        "SELECT data_type, is_nullable, column_default FROM information_schema.columns "
        "WHERE table_schema = current_schema() AND table_name = 'manual_trades' AND column_name = 'request_id'").fetchone()
    assert column == {"data_type": "text", "is_nullable": "YES", "column_default": None}
    checks = conn.execute("SELECT count(*) AS n FROM pg_constraint WHERE conrelid = 'manual_trades'::regclass "
                          "AND conname = 'manual_trades_request_id_length'").fetchone()
    assert checks["n"] == 1, "다시 실행해도 CHECK는 하나"

    keyed = ("INSERT INTO manual_trades (account, at, side, symbol, quantity, price, cost_basis, price_source, request_id) "
             "VALUES (%s, now(), 'BUY', '000001', 1, 1000, 1000, 'user', %s)")
    conn.execute(keyed, ("fake_a", "fake-key-0001"))
    conn.execute(keyed, ("fake_b", "fake-key-0001"))      # 다른 계좌의 같은 열쇠는 따로
    conn.execute(keyed, ("fake_a", "fake-key-0002"))
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute(keyed, ("fake_a", "fake-key-0001"))
    for bad in ("short", "k" * 65):
        with pytest.raises(psycopg.errors.CheckViolation):
            conn.execute(keyed, ("fake_a", bad))


def test_V47_확인함_표는_두_번_적용해도_되고_공지당_한_행과_메모_길이를_지킨다(conn):
    """보안 공지 '확인함' 표시(ADR 0046 덧붙임 2026-11-28) — 백엔드 표 하나. 값은 가짜(공개 저장소)."""
    found = migrations.discover(REPO_MIGRATIONS)
    v47 = next(m for m in found if m.version == 47)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 47])
    assert migrations.apply_pending(conn, [m for m in found if m.version <= 47]) == [47]
    conn.execute(v47.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v47.sql)

    columns = {r["column_name"] for r in conn.execute(
        "SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = 'security_acks'")}
    assert columns == {"ntt_id", "acked_at", "note", "verdict", "reasons"}

    conn.execute("INSERT INTO security_acks (ntt_id, acked_at, verdict) VALUES (900001, now(), 'check')")
    row = conn.execute("SELECT note, reasons FROM security_acks WHERE ntt_id = 900001").fetchone()
    assert row == {"note": None, "reasons": ""}, "메모는 선택, 사유는 빈 글이 기본"
    with pytest.raises(psycopg.errors.UniqueViolation):
        conn.execute("INSERT INTO security_acks (ntt_id, acked_at, verdict) VALUES (900001, now(), 'check')")
    conn.execute("INSERT INTO security_acks (ntt_id, acked_at, note, verdict, reasons) VALUES (900002, now(), %s, 'check', 'NAME_MATCH')",
                 ("가" * 500,))
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("INSERT INTO security_acks (ntt_id, acked_at, note, verdict) VALUES (900003, now(), %s, 'check')", ("가" * 501,))


def test_V48_프레임_그래프_표와_보기는_두_번_적용해도_되고_노드_번호_모양을_지킨다(conn):
    """프레임 그래프(ADR 0057) — 백엔드 표 둘·결정 표의 열 둘·보기 셋. 값은 합성(공개 저장소)."""
    found = migrations.discover(REPO_MIGRATIONS)
    v48 = next(m for m in found if m.version == 48)
    assert migrations.apply_pending(conn, [m for m in found if m.version < 48])
    assert migrations.apply_pending(conn, [m for m in found if m.version <= 48]) == [48]
    conn.execute(v48.sql)                                 # psql로 다시 실행해도(make db-test) 깨지지 않음
    conn.execute(v48.sql)

    def columns(table):
        return {r["column_name"] for r in conn.execute(
            "SELECT column_name FROM information_schema.columns WHERE table_schema = current_schema() AND table_name = %s", (table,))}

    assert columns("paper_frame_graph_revs") == {"rev", "base_version", "body", "body_hash", "map_rendered", "map_tokens_est",
                                                 "changelog", "source_proposal_id", "created_at"}
    assert columns("paper_frame_refs") == {"decision_id", "node_id", "role", "ticker"}
    assert {"frame_graph_rev", "frame_activation"} <= columns("paper_decisions")

    conn.execute("INSERT INTO paper_framework_versions (version, body, rendered, rendered_tokens_est, changelog) "
                 "VALUES (900, '{}'::jsonb, '', 0, 'x')")
    body = ('{"schemaVersion":1,"baseVersion":900,"engineSummaries":[],"topics":[],'
            '"nodes":[{"id":"E1-R1","title":"합성 제목","topic":"E1-T1","load":"ON_TRIGGER","scope":{"markets":["KR"],"calls":["DECISION"]},'
            '"appliesWhen":["SYNTH_CODE"],"requires":[],"sources":[]}],'
            '"links":[{"from":"E1-R1","to":"E6-R1","type":"TENSION","note":"합성 조정 문장"}]}')
    conn.execute("INSERT INTO paper_frame_graph_revs (rev, base_version, body, body_hash, map_rendered, map_tokens_est, changelog) "
                 "VALUES (0, 900, %s::jsonb, 'h', '', 0, 'c')", (body,))
    node = conn.execute("SELECT node_id, topic_id, load, applies_when FROM paper_frame_nodes_v").fetchone()
    assert node == {"node_id": "E1-R1", "topic_id": "E1-T1", "load": "ON_TRIGGER", "applies_when": ["SYNTH_CODE"]}
    link = conn.execute("SELECT from_id, to_id, type FROM paper_frame_links_v").fetchone()
    assert link == {"from_id": "E1-R1", "to_id": "E6-R1", "type": "TENSION"}
    assert conn.execute("SELECT count(*) AS n FROM paper_frame_usage_v").fetchone()["n"] == 0
    with pytest.raises(psycopg.errors.CheckViolation):
        conn.execute("INSERT INTO paper_frame_refs (decision_id, node_id, role) VALUES (1, 'E9-R1', 'CITED')")

