"""Store a phone's daily health totals and turn them into Chief's check-in context.

Wire contract: ``mobile/PROTOCOL.md`` → "D. Health check-ins". Metric keys and units match the
``device_health_summary`` device tool. Only the user's Chief reads these days.
"""

from __future__ import annotations

import threading
import time
from collections import deque
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from octop.infra.agents.bot_workspace import chief_key
from octop.infra.db.repos.health_days import HealthDay
from octop.infra.db.services import SharedServices
from octop.infra.errors import ErrorCode, OctopError

KEEP_DAYS = 31
MAX_UPLOADS_PER_HOUR = 30

# key -> (label for the model, unit, lowest sane value, highest sane value)
METRICS: dict[str, tuple[str, str, float, float]] = {
    "steps": ("steps", "", 0, 200_000),
    "active_energy": ("active energy", " kcal", 0, 20_000),
    "exercise_minutes": ("exercise", " min", 0, 1_440),
    "sleep_hours": ("sleep", " h", 0, 24),
    "heart_rate": ("average heart rate", " bpm", 20, 250),
    "resting_heart_rate": ("resting heart rate", " bpm", 20, 200),
    "weight": ("weight", " kg", 2, 500),
}
_ACTIVITY = ("steps", "active_energy", "exercise_minutes")
_BASELINE_DAYS = 14
_MIN_BASELINE_VALUES = 3


class _UploadLimiter:
    """At most ``MAX_UPLOADS_PER_HOUR`` uploads per user in any hour (per process)."""

    def __init__(self) -> None:
        self._uploads: dict[int, deque[float]] = {}
        self._lock = threading.Lock()

    def check(self, user_id: int) -> None:
        now = time.monotonic()
        with self._lock:
            bucket = self._uploads.setdefault(user_id, deque())
            while bucket and bucket[0] <= now - 3600:
                bucket.popleft()
            if len(bucket) >= MAX_UPLOADS_PER_HOUR:
                raise OctopError(ErrorCode.RATE_LIMITED, "too many health uploads")
            bucket.append(now)


_UPLOADS = _UploadLimiter()


def normalize_days(
    raw_days: Sequence[Mapping[str, object]], today: date
) -> list[tuple[str, dict[str, float]]]:
    """Keep valid dates in the stored window and sane metric values; drop empty days."""
    earliest = today - timedelta(days=KEEP_DAYS)
    latest = today + timedelta(days=1)
    by_day: dict[str, dict[str, float]] = {}
    for raw in raw_days:
        try:
            day = date.fromisoformat(str(raw.get("date", "")))
        except ValueError:
            continue
        if not earliest <= day <= latest:
            continue
        metrics: dict[str, float] = {}
        for key, (_, _, low, high) in METRICS.items():
            value = raw.get(key)
            if isinstance(value, bool) or not isinstance(value, int | float):
                continue
            if low <= value <= high:
                metrics[key] = float(round(value)) if key == "steps" else round(float(value), 1)
        if metrics:
            by_day[day.isoformat()] = metrics
    return sorted(by_day.items())


def store_days(
    services: SharedServices,
    user_id: int,
    raw_days: Sequence[Mapping[str, object]],
    *,
    source: str,
    timezone: str,
    today: date,
) -> int:
    """Rate-limit, validate and store one upload. Returns the number of days stored."""
    _UPLOADS.check(user_id)
    days = normalize_days(raw_days, today)
    services.health_day_repo.replace_days(
        user_id,
        days,
        source=source,
        timezone=_zone(timezone).key,
        keep_from=(today - timedelta(days=KEEP_DAYS)).isoformat(),
    )
    return len(days)


def _zone(name: str) -> ZoneInfo:
    try:
        return ZoneInfo(name)
    except (ZoneInfoNotFoundError, ValueError):
        return ZoneInfo("UTC")


@dataclass(frozen=True)
class HealthCheckIn:
    """What Chief gets for a health check-in. ``key`` dedups one check-in per data day."""

    key: str
    context: str


def _value(key: str, value: float) -> str:
    _, unit, _, _ = METRICS[key]
    if key == "steps":
        return f"{value:,.0f}"
    return f"{value:g}{unit}"


def _day_line(
    title: str, day: str, metrics: Mapping[str, float], usual: Mapping[str, float]
) -> str:
    parts = []
    for key in METRICS:
        if key not in metrics:
            continue
        part = f"{METRICS[key][0]} {_value(key, metrics[key])}"
        if key in usual:
            part += f" (usual {_value(key, round(usual[key], 1))})"
        parts.append(part)
    return f"{title} ({day}): " + "; ".join(parts)


def _notable(
    metrics: Mapping[str, float], usual: Mapping[str, float], week_ago: float | None
) -> list[str]:
    notes: list[str] = []
    for key in _ACTIVITY:
        if key in metrics and usual.get(key):
            change = (metrics[key] - usual[key]) / usual[key]
            if abs(change) >= 0.3:
                direction = "above" if change > 0 else "below"
                notes.append(f"{METRICS[key][0]} {abs(change):.0%} {direction} usual")
    if "sleep_hours" in metrics and "sleep_hours" in usual:
        diff = metrics["sleep_hours"] - usual["sleep_hours"]
        if abs(diff) >= 1:
            notes.append(
                f"sleep {abs(diff):.1f} h {'longer' if diff > 0 else 'shorter'} than usual"
            )
    if "resting_heart_rate" in metrics and "resting_heart_rate" in usual:
        diff = metrics["resting_heart_rate"] - usual["resting_heart_rate"]
        if diff >= 5:
            notes.append(f"resting heart rate {diff:.0f} bpm above usual")
    if "weight" in metrics and week_ago is not None:
        diff = metrics["weight"] - week_ago
        if abs(diff) >= 1:
            notes.append(f"weight {'up' if diff > 0 else 'down'} {abs(diff):.1f} kg in a week")
    return notes


def build_check_in(days: Sequence[HealthDay], now: datetime) -> HealthCheckIn | None:
    """Yesterday's totals against the two weeks before, in the phone's time zone.

    ``None`` when the phone has not shared yesterday: stale data makes a poor check-in.
    """
    if not days:
        return None
    zone = _zone(days[-1].timezone)
    today = now.astimezone(zone).date()
    target = today - timedelta(days=1)
    by_day = {d.day: d.metrics for d in days}
    metrics = by_day.get(target.isoformat())
    if not metrics:
        return None
    usual: dict[str, float] = {}
    for key in METRICS:
        values = [
            by_day[day][key]
            for offset in range(1, _BASELINE_DAYS + 1)
            if (day := (target - timedelta(days=offset)).isoformat()) in by_day
            and key in by_day[day]
        ]
        if len(values) >= _MIN_BASELINE_VALUES:
            usual[key] = sum(values) / len(values)
    week_ago = by_day.get((target - timedelta(days=7)).isoformat(), {}).get("weight")
    lines = [
        "Health data from the user's phone (daily totals, the user's local dates):",
        _day_line("Yesterday", target.isoformat(), metrics, usual),
    ]
    if today_metrics := by_day.get(today.isoformat()):
        lines.append(_day_line("Today so far", today.isoformat(), today_metrics, {}))
    if notes := _notable(metrics, usual, week_ago):
        lines.append("Notable: " + "; ".join(notes))
    return HealthCheckIn(key=f"health:{target.isoformat()}", context="\n".join(lines))


def check_in_source(
    services: Callable[[], SharedServices | None],
) -> Callable[[str, datetime], HealthCheckIn | None]:
    """A lookup for proactive care: the check-in of *agent_id* if it is its owner's Chief."""

    def lookup(agent_id: str, now: datetime) -> HealthCheckIn | None:
        current = services()
        if current is None:
            return None
        row = current.agent_repo.get(agent_id)
        if row is None or row.user_id is None:
            return None
        if current.settings_repo.get(chief_key(row.user_id)) != agent_id:
            return None
        return build_check_in(current.health_day_repo.list_days(row.user_id), now)

    return lookup
