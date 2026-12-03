"""Data-access layer for ``user_notifications``: recent notifications phones can poll."""

from __future__ import annotations

import json
from dataclasses import dataclass
from typing import Any

from octop.infra.db.pool import DatabasePool
from octop.infra.db.repos._base import DbRow, insert_returning_id, now_ts

#: Notifications older than this are dropped; a phone that was off longer missed them.
KEEP_SECONDS = 3 * 24 * 60 * 60


@dataclass(frozen=True)
class UserNotification:
    """One notification sent to a user."""

    id: int
    kind: str
    title: str
    body: str
    data: dict[str, str]
    created_at: int

    @classmethod
    def from_row(cls, r: DbRow) -> UserNotification:
        raw: Any = json.loads(r["data"] or "{}")
        return cls(
            id=int(r["id"]),
            kind=str(r["kind"]),
            title=str(r["title"]),
            body=str(r["body"]),
            data={str(k): str(v) for k, v in raw.items()} if isinstance(raw, dict) else {},
            created_at=int(r["created_at"]),
        )


class UserNotificationRepo:
    """Data-access object for the ``user_notifications`` table."""

    def __init__(self, db: DatabasePool) -> None:
        self._db = db

    def add(self, user_id: int, *, kind: str, title: str, body: str, data: dict[str, str]) -> int:
        """Store one notification and drop the user's expired ones; returns its id."""
        now = now_ts()
        with self._db.transaction() as conn:
            conn.execute(
                "DELETE FROM user_notifications WHERE user_id = ? AND created_at < ?",
                (user_id, now - KEEP_SECONDS),
            )
            return insert_returning_id(
                conn,
                "INSERT INTO user_notifications (user_id, kind, title, body, data, created_at) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (user_id, kind, title, body, json.dumps(data, sort_keys=True), now),
            )

    def list_after(self, user_id: int, after: int, *, limit: int = 20) -> list[UserNotification]:
        """The user's notifications with an id above *after*, oldest first."""
        with self._db.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM user_notifications WHERE user_id = ? AND id > ? "
                "AND created_at >= ? ORDER BY id LIMIT ?",
                (user_id, after, now_ts() - KEEP_SECONDS, limit),
            ).fetchall()
        return [UserNotification.from_row(r) for r in rows]

    def latest_id(self, user_id: int) -> int:
        """The newest id for *user_id* (0 when none); a fresh phone starts polling after it."""
        with self._db.connect() as conn:
            row = conn.execute(
                "SELECT MAX(id) AS id FROM user_notifications WHERE user_id = ?", (user_id,)
            ).fetchone()
        return int(row["id"] or 0) if row is not None else 0
