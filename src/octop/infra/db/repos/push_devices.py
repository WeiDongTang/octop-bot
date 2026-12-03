"""Data-access layer for ``push_devices``: phone push tokens per user."""

from __future__ import annotations

from dataclasses import dataclass

from octop.infra.db.pool import DatabasePool
from octop.infra.db.repos._base import DbRow, now_ts


@dataclass(frozen=True)
class PushDevice:
    """One registered phone."""

    user_id: int
    platform: str  # "ios" | "android"
    token: str
    bundle_id: str
    environment: str  # "production" | "sandbox" (APNs host)
    app_version: str | None
    device_name: str | None
    updated_at: int

    @classmethod
    def from_row(cls, r: DbRow) -> PushDevice:
        return cls(
            user_id=int(r["user_id"]),
            platform=str(r["platform"]),
            token=str(r["token"]),
            bundle_id=str(r["bundle_id"]),
            environment=str(r["environment"]),
            app_version=r["app_version"],
            device_name=r["device_name"],
            updated_at=int(r["updated_at"]),
        )


class PushDeviceRepo:
    """Data-access object for the ``push_devices`` table."""

    def __init__(self, db: DatabasePool) -> None:
        self._db = db

    def upsert(
        self,
        *,
        user_id: int,
        platform: str,
        token: str,
        bundle_id: str,
        environment: str,
        app_version: str | None,
        device_name: str | None,
    ) -> None:
        """Save *token* for *user_id*; a token another user had moves to this one."""
        now = now_ts()
        with self._db.transaction() as conn:
            conn.execute(
                "INSERT INTO push_devices (user_id, platform, token, bundle_id, environment, "
                "app_version, device_name, created_at, updated_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(token) DO UPDATE SET user_id = excluded.user_id, "
                "platform = excluded.platform, bundle_id = excluded.bundle_id, "
                "environment = excluded.environment, app_version = excluded.app_version, "
                "device_name = excluded.device_name, updated_at = excluded.updated_at",
                (
                    user_id,
                    platform,
                    token,
                    bundle_id,
                    environment,
                    app_version,
                    device_name,
                    now,
                    now,
                ),
            )

    def list_for_user(self, user_id: int) -> list[PushDevice]:
        with self._db.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM push_devices WHERE user_id = ? ORDER BY id", (user_id,)
            ).fetchall()
        return [PushDevice.from_row(r) for r in rows]

    def delete(self, token: str, *, user_id: int | None = None) -> bool:
        """Forget *token* (only when it belongs to *user_id*, if given)."""
        sql = "DELETE FROM push_devices WHERE token = ?"
        params: tuple[object, ...] = (token,)
        if user_id is not None:
            sql += " AND user_id = ?"
            params = (token, user_id)
        with self._db.transaction() as conn:
            cur = conn.execute(sql, params)
            return bool(cur.rowcount)
