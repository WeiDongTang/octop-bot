"""Unit tests for usage window resolution (server timezone day/month)."""

from __future__ import annotations

from datetime import datetime
from zoneinfo import ZoneInfo

import pytest

from octop.infra.db.repos.usage import resolve_usage_window

TZ = "Asia/Shanghai"


def _ts(year: int, month: int, day: int, hour: int = 0, minute: int = 0) -> int:
    return int(datetime(year, month, day, hour, minute, tzinfo=ZoneInfo(TZ)).timestamp())


def test_resolve_day_window_shanghai() -> None:
    start, end = resolve_usage_window("day:2026-09-07", timezone=TZ)
    assert start == _ts(2026, 9, 7)
    assert end == _ts(2026, 9, 8)


def test_resolve_month_window_shanghai() -> None:
    start, end = resolve_usage_window("month:2026-09", timezone=TZ)
    assert start == _ts(2026, 9, 1)
    assert end == _ts(2026, 10, 1)


def test_resolve_month_december_rolls_year() -> None:
    start, end = resolve_usage_window("month:2025-12", timezone=TZ)
    assert start == _ts(2025, 12, 1)
    assert end == _ts(2026, 1, 1)


def test_resolve_today_uses_local_midnight() -> None:
    # 2026-09-07 15:30 CST
    now = _ts(2026, 9, 7, 15, 30)
    start, end = resolve_usage_window("today", timezone=TZ, now=now)
    assert start == _ts(2026, 9, 7)
    assert end == now + 1


def test_resolve_yesterday_local() -> None:
    now = _ts(2026, 9, 7, 10, 0)
    start, end = resolve_usage_window("yesterday", timezone=TZ, now=now)
    assert start == _ts(2026, 9, 6)
    assert end == _ts(2026, 9, 7)


def test_resolve_invalid_day_raises() -> None:
    with pytest.raises(ValueError, match="invalid usage window"):
        resolve_usage_window("day:2026-9-7", timezone=TZ)


def test_resolve_invalid_month_raises() -> None:
    with pytest.raises(ValueError, match="invalid usage window"):
        resolve_usage_window("month:2026-9", timezone=TZ)


def test_resolve_range_inclusive_days() -> None:
    start, end = resolve_usage_window("range:2026-09-01:2026-09-07", timezone=TZ)
    assert start == _ts(2026, 9, 1)
    assert end == _ts(2026, 9, 8)


def test_resolve_range_inverted_raises() -> None:
    with pytest.raises(ValueError, match="invalid usage window"):
        resolve_usage_window("range:2026-09-08:2026-09-07", timezone=TZ)


# --- series buckets ----------------------------------------------------------


def test_rolling_windows_cover_their_length() -> None:
    now = _ts(2026, 12, 2, 12)
    for window, days in (("last_24h", 1), ("last_12w", 84), ("last_53w", 371), ("last_12m", 365)):
        start, end = resolve_usage_window(window, timezone=TZ, now=now)
        assert end - 1 - start == days * 86_400


def test_day_buckets_follow_the_server_timezone_and_fill_gaps() -> None:
    from octop.infra.db.repos.usage import series_bucket_keys

    # 23:30 on Dec 1 Shanghai is still Dec 1 locally, though Dec 1 15:30 UTC.
    keys = series_bucket_keys(_ts(2026, 12, 1, 23, 30), _ts(2026, 12, 4, 1), "day", TZ)
    assert [k for k, _ in keys] == ["2026-12-01", "2026-12-02", "2026-12-03", "2026-12-04"]
    assert keys[1][1] == _ts(2026, 12, 2)


def test_week_buckets_start_on_monday_and_months_roll_the_year() -> None:
    from octop.infra.db.repos.usage import series_bucket_keys

    # 2026-12-02 is a Wednesday.
    weeks = series_bucket_keys(_ts(2026, 12, 2), _ts(2026, 12, 15), "week", TZ)
    assert [k for k, _ in weeks] == ["2026-11-30", "2026-12-07", "2026-12-14"]
    months = series_bucket_keys(_ts(2026, 11, 20), _ts(2027, 2, 1), "month", TZ)
    assert [k for k, _ in months] == ["2026-11", "2026-12", "2027-01"]


def test_hour_buckets_neither_skip_nor_repeat_across_dst() -> None:
    from octop.infra.db.repos.usage import series_bucket_keys

    ny = ZoneInfo("America/New_York")
    start = int(datetime(2026, 11, 1, 0, tzinfo=ny).timestamp())
    keys = series_bucket_keys(start, start + 4 * 3600, "hour", "America/New_York")
    # 01:00 happens twice that night; it is one bucket, and every hour is there.
    assert [k for k, _ in keys] == [
        "2026-11-01 00:00",
        "2026-11-01 01:00",
        "2026-11-01 02:00",
    ]


def test_series_rejects_unknown_buckets_and_too_many_points() -> None:
    from octop.infra.db.repos.usage import series_bucket_keys

    with pytest.raises(ValueError):
        series_bucket_keys(0, 3600, "minute", TZ)
    with pytest.raises(ValueError):
        series_bucket_keys(_ts(2026, 1, 1), _ts(2026, 3, 1), "hour", TZ)
