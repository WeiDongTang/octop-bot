"""Personal API tokens (``api_tokens``). Only the secret's hash is stored."""

from __future__ import annotations

import json
from dataclasses import dataclass

from octop.infra.db.pool import DatabasePool
from octop.infra.db.repos._base import DbRow, now_ts


@dataclass(frozen=True)
class ApiTokenRow:
    pk: int
    token_id: str
    user_id: int
    name: str
    secret_hash: str
    scopes: tuple[str, ...]
    #: None means every Bot the owner has; otherwise only these agent ids.
    agent_ids: tuple[str, ...] | None
    expires_at: int | None
    last_used_at: int | None
    paused: bool
    revoked_at: int | None
    created_at: int

    @classmethod
    def from_row(cls, r: DbRow) -> ApiTokenRow:
        agents = r["agent_ids"]
        return cls(
            pk=int(r["id"]),
            token_id=str(r["token_id"]),
            user_id=int(r["user_id"]),
            name=str(r["name"]),
            secret_hash=str(r["secret_hash"]),
            scopes=tuple(json.loads(r["scopes"] or "[]")),
            agent_ids=None if agents is None else tuple(json.loads(agents)),
            expires_at=r["expires_at"],
            last_used_at=r["last_used_at"],
            paused=bool(r["paused"]),
            revoked_at=r["revoked_at"],
            created_at=int(r["created_at"]),
        )


class ApiTokenRepo:
    def __init__(self, db: DatabasePool):
        self._db = db

    def create(
        self,
        *,
        token_id: str,
        user_id: int,
        name: str,
        secret_hash: str,
        scopes: list[str],
        agent_ids: list[str] | None,
        expires_at: int | None,
    ) -> ApiTokenRow:
        with self._db.transaction() as conn:
            conn.execute(
                """
                INSERT INTO api_tokens
                    (token_id, user_id, name, secret_hash, scopes, agent_ids,
                     expires_at, paused, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?)
                """,
                (
                    token_id,
                    user_id,
                    name,
                    secret_hash,
                    json.dumps(sorted(set(scopes))),
                    None if agent_ids is None else json.dumps(sorted(set(agent_ids))),
                    expires_at,
                    now_ts(),
                ),
            )
        row = self.get(token_id)
        assert row is not None
        return row

    def get(self, token_id: str) -> ApiTokenRow | None:
        with self._db.connect() as conn:
            r = conn.execute("SELECT * FROM api_tokens WHERE token_id = ?", (token_id,)).fetchone()
        return ApiTokenRow.from_row(r) if r else None

    def list_by_user(self, user_id: int) -> list[ApiTokenRow]:
        with self._db.connect() as conn:
            rows = conn.execute(
                "SELECT * FROM api_tokens WHERE user_id = ? AND revoked_at IS NULL "
                "ORDER BY created_at DESC, id DESC",
                (user_id,),
            ).fetchall()
        return [ApiTokenRow.from_row(r) for r in rows]

    def count_live(self, user_id: int) -> int:
        with self._db.connect() as conn:
            r = conn.execute(
                "SELECT COUNT(*) AS n FROM api_tokens WHERE user_id = ? AND revoked_at IS NULL",
                (user_id,),
            ).fetchone()
        return int(r["n"] if r else 0)

    def update(self, token_id: str, *, name: str | None = None, paused: bool | None = None) -> None:
        sets: list[str] = []
        params: list[object] = []
        if name is not None:
            sets.append("name = ?")
            params.append(name)
        if paused is not None:
            sets.append("paused = ?")
            params.append(1 if paused else 0)
        if not sets:
            return
        with self._db.transaction() as conn:
            conn.execute(
                f"UPDATE api_tokens SET {', '.join(sets)} WHERE token_id = ? AND revoked_at IS NULL",
                (*params, token_id),
            )

    def revoke(self, token_id: str) -> None:
        with self._db.transaction() as conn:
            conn.execute(
                "UPDATE api_tokens SET revoked_at = ? WHERE token_id = ? AND revoked_at IS NULL",
                (now_ts(), token_id),
            )

    def revoke_all_for_user(self, user_id: int) -> int:
        """Revoke every live token of ``user_id``; returns how many were revoked."""
        with self._db.transaction() as conn:
            cur = conn.execute(
                "UPDATE api_tokens SET revoked_at = ? WHERE user_id = ? AND revoked_at IS NULL",
                (now_ts(), user_id),
            )
            return int(cur.rowcount or 0)

    def touch(self, token_id: str) -> None:
        with self._db.transaction() as conn:
            conn.execute(
                "UPDATE api_tokens SET last_used_at = ? WHERE token_id = ?",
                (now_ts(), token_id),
            )
