"""Daily health totals: validation, storage window, Chief's check-in context."""

from __future__ import annotations

from datetime import UTC, date, datetime
from pathlib import Path

import pytest

from octop.infra.agents.bot_workspace import chief_key
from octop.infra.db.migrate import run_migrations
from octop.infra.db.pool import SqlitePool
from octop.infra.db.repos.agents import AgentRepo
from octop.infra.db.repos.care_push import CarePushRepo
from octop.infra.db.repos.health_days import HealthDay, HealthDayRepo
from octop.infra.db.repos.settings import SettingsRepo
from octop.infra.db.repos.users import UserRepo
from octop.infra.db.services import RepoBundle
from octop.infra.errors import OctopError
from octop.infra.health import daily
from octop.infra.health.daily import build_check_in, check_in_source, normalize_days

TODAY = date(2026, 12, 2)


@pytest.fixture
def db(tmp_path: Path) -> SqlitePool:
    pool = SqlitePool(tmp_path / "test.db")
    run_migrations(pool)
    return pool


def test_normalize_keeps_window_and_sane_values() -> None:
    days = normalize_days(
        [
            {"date": "2026-12-01", "steps": 8123.4, "sleep_hours": 6.84, "heart_rate": 999},
            {"date": "2026-12-03", "steps": 10},  # tomorrow is fine (time zones ahead)
            {"date": "2026-12-04", "steps": 10},  # too far ahead
            {"date": "2026-10-01", "steps": 10},  # older than 31 days
            {"date": "2026-11-30", "weight": True},  # bools are not numbers
            {"date": "nope", "steps": 1},
        ],
        TODAY,
    )
    assert days == [
        ("2026-12-01", {"steps": 8123.0, "sleep_hours": 6.8}),
        ("2026-12-03", {"steps": 10.0}),
    ]


def test_repo_replaces_days_and_drops_old_ones(db: SqlitePool) -> None:
    uid = UserRepo(db).create(username="alice", password_hash="h", role="user")
    repo = HealthDayRepo(db)
    repo.replace_days(
        uid,
        [("2026-10-01", {"steps": 1.0}), ("2026-12-01", {"steps": 2.0})],
        source="ios",
        timezone="Asia/Shanghai",
        keep_from="2026-11-01",
    )
    repo.replace_days(
        uid,
        [("2026-12-01", {"steps": 3.0})],
        source="android",
        timezone="UTC",
        keep_from="2026-11-01",
    )
    [only] = repo.list_days(uid)
    assert (only.day, only.metrics, only.source, only.timezone) == (
        "2026-12-01",
        {"steps": 3.0},
        "android",
        "UTC",
    )
    repo.delete_all(uid)
    assert repo.list_days(uid) == []


def _day(day: str, tz: str = "Asia/Shanghai", **metrics: float) -> HealthDay:
    return HealthDay(day=day, metrics=metrics, source="ios", timezone=tz, updated_at=0)


def test_check_in_compares_yesterday_with_usual() -> None:
    days = [
        _day(f"2026-11-{d:02d}", steps=8000, sleep_hours=7.5, resting_heart_rate=58, weight=60)
        for d in range(17, 31)
    ]
    days.append(_day("2026-12-01", steps=2000, sleep_hours=5.2, resting_heart_rate=65, weight=61.5))
    days.append(_day("2026-12-02", steps=900))
    # 01:00 UTC is 09:00 in Shanghai on Dec 2, so "yesterday" is Dec 1.
    check_in = build_check_in(days, datetime(2026, 12, 2, 1, 0, tzinfo=UTC))
    assert check_in is not None
    assert check_in.key == "health:2026-12-01"
    assert "steps 2,000 (usual 8,000)" in check_in.context
    assert "Today so far (2026-12-02): steps 900" in check_in.context
    assert "steps 75% below usual" in check_in.context
    assert "sleep 2.3 h shorter than usual" in check_in.context
    assert "resting heart rate 7 bpm above usual" in check_in.context
    assert "weight up 1.5 kg in a week" in check_in.context


def test_check_in_needs_yesterday_in_phone_time_zone() -> None:
    days = [_day("2026-12-01", tz="America/Los_Angeles", steps=5000)]
    # 01:00 UTC on Dec 2 is still Dec 1 in Los Angeles: yesterday there is Nov 30.
    assert build_check_in(days, datetime(2026, 12, 2, 1, 0, tzinfo=UTC)) is None
    assert build_check_in([], datetime(2026, 12, 2, tzinfo=UTC)) is None


def test_check_in_source_is_chief_only(db: SqlitePool) -> None:
    uid = UserRepo(db).create(username="alice", password_hash="h", role="user")
    AgentRepo(db).create(agent_id="chief", user_id=uid, name="Chief")
    AgentRepo(db).create(agent_id="other", user_id=uid, name="Other")
    SettingsRepo(db).set(chief_key(uid), "chief")
    HealthDayRepo(db).replace_days(
        uid,
        [("2026-12-01", {"steps": 4000.0})],
        source="ios",
        timezone="UTC",
        keep_from="2026-11-01",
    )
    services = RepoBundle.from_pool(db)
    lookup = check_in_source(lambda: services)  # type: ignore[arg-type,return-value]
    now = datetime(2026, 12, 2, 9, 0, tzinfo=UTC)
    check_in = lookup("chief", now)
    assert check_in is not None and check_in.key == "health:2026-12-01"
    assert lookup("other", now) is None
    assert lookup("missing", now) is None
    assert check_in_source(lambda: None)("chief", now) is None


def test_upload_rate_limit(monkeypatch: pytest.MonkeyPatch) -> None:
    limiter = daily._UploadLimiter()
    for _ in range(daily.MAX_UPLOADS_PER_HOUR):
        limiter.check(7)
    with pytest.raises(OctopError):
        limiter.check(7)
    limiter.check(8)  # other users are not affected


def test_care_messages_for_user_only(db: SqlitePool) -> None:
    users = UserRepo(db)
    alice = users.create(username="alice", password_hash="h", role="user")
    bob = users.create(username="bob", password_hash="h", role="user")
    AgentRepo(db).create(agent_id="a1", user_id=alice, name="A")
    AgentRepo(db).create(agent_id="b1", user_id=bob, name="B")
    repo = CarePushRepo(db)
    repo.insert(
        agent_id="a1",
        session_key="s",
        episode_ids=["e1", "health:2026-12-01"],
        pushed_at=100,
        thread_id="t1",
        message_id="m1",
        care_text="hi alice",
    )
    repo.insert(
        agent_id="a1",
        session_key="s",
        episode_ids=["e0"],
        pushed_at=50,
        thread_id="t1",
        message_id="m0",
        care_text="old",
    )
    repo.insert(
        agent_id="b1",
        session_key="s",
        episode_ids=["e2"],
        pushed_at=100,
        thread_id="t2",
        message_id="m2",
        care_text="hi bob",
    )
    rows = repo.list_messages_for_user(alice, after=60)
    assert [(r.message_id, r.text, r.pushed_at) for r in rows] == [("m1", "hi alice", 100)]
    assert [r.message_id for r in repo.list_messages_for_user(alice, after=0)] == ["m0", "m1"]
