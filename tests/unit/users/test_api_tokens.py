"""Personal API token issuing, checking and rate limiting."""

from __future__ import annotations

from dataclasses import replace
from typing import Any

import pytest

from octop.infra.db.repos.api_tokens import ApiTokenRow
from octop.infra.errors import OctopError
from octop.infra.users.api_tokens import (
    TokenRateLimiter,
    authenticate_token,
    issue_token,
    token_allows_agent,
    token_to_dict,
)


class FakeRepo:
    def __init__(self) -> None:
        self.rows: dict[str, ApiTokenRow] = {}

    def create(self, **kw: Any) -> ApiTokenRow:
        row = ApiTokenRow(
            pk=len(self.rows) + 1,
            token_id=kw["token_id"],
            user_id=kw["user_id"],
            name=kw["name"],
            secret_hash=kw["secret_hash"],
            scopes=tuple(kw["scopes"]),
            agent_ids=None if kw["agent_ids"] is None else tuple(kw["agent_ids"]),
            expires_at=kw["expires_at"],
            last_used_at=None,
            paused=False,
            revoked_at=None,
            created_at=0,
        )
        self.rows[row.token_id] = row
        return row

    def get(self, token_id: str) -> ApiTokenRow | None:
        return self.rows.get(token_id)

    def count_live(self, user_id: int) -> int:
        return sum(1 for r in self.rows.values() if r.user_id == user_id)


def _issue(repo: FakeRepo, **kw: Any):  # type: ignore[no-untyped-def]
    args: dict[str, Any] = {
        "user_id": 1,
        "name": "ci",
        "scopes": ["read"],
        "agent_ids": None,
        "owned_agent_ids": {"a", "b"},
        "expires_in_days": None,
        **kw,
    }
    return issue_token(repo, **args)  # type: ignore[arg-type]


def test_a_token_authenticates_only_with_its_own_secret() -> None:
    repo = FakeRepo()
    issued = _issue(repo)
    assert authenticate_token(repo, issued.plaintext).token_id == issued.row.token_id  # type: ignore[arg-type]
    for raw in (None, "", "bearer", "octb_", "octb_nope", issued.plaintext + "x"):
        with pytest.raises(OctopError):
            authenticate_token(repo, raw)  # type: ignore[arg-type]
    assert "secret" not in str(token_to_dict(issued.row))
    assert issued.plaintext.split("_", 2)[2] not in str(token_to_dict(issued.row))


def test_paused_revoked_and_expired_tokens_fail() -> None:
    repo = FakeRepo()
    issued = _issue(repo)
    tid = issued.row.token_id
    for change, code in (
        ({"paused": True}, "AUTH_FAILED"),
        ({"revoked_at": 5}, "AUTH_FAILED"),
        ({"expires_at": 1}, "TOKEN_EXPIRED"),
    ):
        repo.rows[tid] = replace(issued.row, **change)
        with pytest.raises(OctopError) as err:
            authenticate_token(repo, issued.plaintext)  # type: ignore[arg-type]
        assert err.value.code.value == code


def test_issuing_checks_scopes_bots_and_expiry() -> None:
    repo = FakeRepo()
    for bad in (
        {"scopes": []},
        {"scopes": ["read", "admin"]},
        {"agent_ids": ["someone-else"]},
        {"agent_ids": []},
        {"expires_in_days": 2},
        {"name": " "},
    ):
        with pytest.raises(OctopError):
            _issue(repo, **bad)
    scoped = _issue(repo, agent_ids=["a"], expires_in_days=30)
    assert token_allows_agent(scoped.row, "a")
    assert not token_allows_agent(scoped.row, "b")
    assert scoped.row.expires_at is not None


def test_rate_limit_is_a_sliding_minute_per_token() -> None:
    limiter = TokenRateLimiter(per_minute=2)
    limiter.check("t", now=0)
    limiter.check("t", now=10)
    with pytest.raises(OctopError):
        limiter.check("t", now=20)
    limiter.check("other", now=20)
    limiter.check("t", now=61)
