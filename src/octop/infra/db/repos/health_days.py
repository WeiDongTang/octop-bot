"""Data-access layer for ``user_health_days``: daily health totals shared from a phone."""

from __future__ import annotations

import json
import time
from collections.abc import Sequence
from dataclasses import dataclass

from octop.infra.db.pool import DatabasePool


@dataclass(frozen=True)
class HealthDay:
    """One calendar day of health totals for a user."""

    day: str  # YYYY-MM-DD, the phone's local date
    metrics: dict[str, float]
    source: str
    timezone: str
    updated_at: int


class HealthDayRepo:
    """Data-access object for the ``user_health_days`` table."""

    def __init__(self, db: DatabasePool) -> None:
        self._db = db

    def replace_days(
        self,
        user_id: int,
        days: Sequence[tuple[str, dict[str, float]]],
        *,
        source: str,
        timezone: str,
        keep_from: str,
    ) -> None:
        """Upsert *days* and drop the user's days dated before *keep_from*."""
        now = int(time.time())
        rows = [
            (user_id, day, json.dumps(metrics, sort_keys=True), source, timezone, now)
            for day, metrics in days
        ]
        with self._db.transaction() as conn:
            if rows:
                conn.executemany(
                    "INSERT INTO user_health_days "
                    "(user_id, day, metrics, source, timezone, updated_at) "
                    "VALUES (?, ?, ?, ?, ?, ?) "
                    "ON CONFLICT(user_id, day) DO UPDATE SET "
                    "metrics = excluded.metrics, source = excluded.source, "
                    "timezone = excluded.timezone, updated_at = excluded.updated_at",
                    rows,
                )
            conn.execute(
                "DELETE FROM user_health_days WHERE user_id = ? AND day < ?",
                (user_id, keep_from),
            )

    def list_days(self, user_id: int) -> list[HealthDay]:
        """All stored days of *user_id*, oldest first."""
        with self._db.connect() as conn:
            rows = conn.execute(
                "SELECT day, metrics, source, timezone, updated_at FROM user_health_days "
                "WHERE user_id = ? ORDER BY day",
                (user_id,),
            ).fetchall()
        return [
            HealthDay(
                day=str(row[0]),
                metrics={str(k): float(v) for k, v in json.loads(row[1]).items()},
                source=str(row[2]),
                timezone=str(row[3]),
                updated_at=int(row[4]),
            )
            for row in rows
        ]

    def delete_all(self, user_id: int) -> None:
        """Remove every stored day of *user_id*."""
        with self._db.transaction() as conn:
            conn.execute("DELETE FROM user_health_days WHERE user_id = ?", (user_id,))
