"""Personal API tokens: issue, authenticate, and rate-limit calls to ``/api/v1``.

A token reads ``octb_<token_id>_<secret>``. The token id finds the row; only a
SHA-256 hash of the secret is stored and compared in constant time, so a
database leak does not leak usable tokens.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import secrets
import threading
import time
from collections import deque
from dataclasses import dataclass
from typing import Any

from octop.infra.db.repos.api_tokens import ApiTokenRepo, ApiTokenRow
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.utils.ulid import new_ulid

TOKEN_PREFIX = "octb_"
#: read: list Bots, read conversations and usage. message: send messages as the owner.
API_SCOPES = ("read", "message")
MAX_TOKENS_PER_USER = 20
EXPIRY_DAYS = (7, 30, 90, 365)
MAX_NAME_LENGTH = 60
CALLS_PER_MINUTE = 60
_DAY_S = 86_400


def _hash(secret: str) -> str:
    return hashlib.sha256(secret.encode("utf-8")).hexdigest()


def _bad_request(message: str) -> OctopError:
    return OctopError(ErrorCode.SLASH_BAD_ARGS, message)


@dataclass(frozen=True)
class IssuedToken:
    row: ApiTokenRow
    #: Shown once, at creation; never stored.
    plaintext: str


def issue_token(
    repo: ApiTokenRepo,
    *,
    user_id: int,
    name: str,
    scopes: list[str],
    agent_ids: list[str] | None,
    owned_agent_ids: set[str],
    expires_in_days: int | None,
) -> IssuedToken:
    """Create a token for ``user_id``; ``agent_ids`` must be the user's own Bots."""
    name = name.strip()
    if not name or len(name) > MAX_NAME_LENGTH:
        raise _bad_request(f"name must be 1-{MAX_NAME_LENGTH} characters")
    if not scopes or not set(scopes) <= set(API_SCOPES):
        raise _bad_request(f"scopes must be a non-empty subset of {list(API_SCOPES)}")
    if agent_ids is not None:
        if not agent_ids:
            raise _bad_request("agent_ids must name at least one Bot, or be omitted for all")
        if not set(agent_ids) <= owned_agent_ids:
            raise OctopError(ErrorCode.FORBIDDEN, "agent_ids may only name your own Bots")
    if expires_in_days is not None and expires_in_days not in EXPIRY_DAYS:
        raise _bad_request(f"expires_in_days must be one of {list(EXPIRY_DAYS)}")
    if repo.count_live(user_id) >= MAX_TOKENS_PER_USER:
        raise _bad_request(f"at most {MAX_TOKENS_PER_USER} tokens per account")
    token_id = new_ulid()
    secret = secrets.token_urlsafe(32)
    row = repo.create(
        token_id=token_id,
        user_id=user_id,
        name=name,
        secret_hash=_hash(secret),
        scopes=scopes,
        agent_ids=agent_ids,
        expires_at=None if expires_in_days is None else int(time.time()) + expires_in_days * _DAY_S,
    )
    return IssuedToken(row=row, plaintext=f"{TOKEN_PREFIX}{token_id}_{secret}")


def revoke_user_tokens(services: Any, user_id: int, *, reason: str) -> int:
    """Revoke all of a user's API tokens when their sign-in credentials change.

    Called on password change or reset, any two-step verification change, and
    "sign out everywhere", so a token minted from a stolen session does not
    outlive the user's recovery. Returns how many tokens were revoked.
    """
    revoked = int(services.api_token_repo.revoke_all_for_user(user_id))
    if revoked:
        services.audit_repo.write(
            actor=f"user:{user_id}",
            action="api_token.revoke_all",
            target=str(user_id),
            payload=json.dumps({"reason": reason, "count": revoked}),
        )
    return revoked


def looks_like_api_token(raw: str | None) -> bool:
    return bool(raw) and str(raw).startswith(TOKEN_PREFIX)


def authenticate_token(repo: ApiTokenRepo, raw: str | None) -> ApiTokenRow:
    """Return the live token row for ``raw`` or raise ``AUTH_FAILED``/``TOKEN_EXPIRED``.

    Every failure reads the same to the caller except expiry, so a probe cannot
    tell a paused token from a wrong secret.
    """
    failure = OctopError(ErrorCode.AUTH_FAILED, "invalid API token")
    if not raw or not raw.startswith(TOKEN_PREFIX):
        raise failure
    token_id, sep, secret = raw[len(TOKEN_PREFIX) :].partition("_")
    if not sep or not token_id or not secret:
        raise failure
    row = repo.get(token_id)
    if row is None:
        # Spend the same work as a real comparison.
        hmac.compare_digest(_hash(secret), _hash(token_id))
        raise failure
    if not hmac.compare_digest(row.secret_hash, _hash(secret)):
        raise failure
    if row.revoked_at is not None or row.paused:
        raise failure
    if row.expires_at is not None and row.expires_at <= int(time.time()):
        raise OctopError(ErrorCode.TOKEN_EXPIRED, "API token expired")
    return row


def require_scope(row: ApiTokenRow, scope: str) -> None:
    if scope not in row.scopes:
        raise OctopError(ErrorCode.FORBIDDEN, f"this token lacks the {scope!r} scope")


def token_allows_agent(row: ApiTokenRow, agent_id: str) -> bool:
    return row.agent_ids is None or agent_id in row.agent_ids


class TokenRateLimiter:
    """Sliding one-minute window per token (process-local)."""

    def __init__(self, per_minute: int = CALLS_PER_MINUTE) -> None:
        self._per_minute = per_minute
        self._calls: dict[str, deque[float]] = {}
        self._lock = threading.Lock()

    def check(self, token_id: str, *, now: float | None = None) -> None:
        moment = time.monotonic() if now is None else now
        with self._lock:
            window = self._calls.setdefault(token_id, deque())
            while window and moment - window[0] >= 60:
                window.popleft()
            if len(window) >= self._per_minute:
                raise OctopError(ErrorCode.RATE_LIMITED, "too many API calls; slow down")
            window.append(moment)


def token_to_dict(row: ApiTokenRow) -> dict[str, Any]:
    """Public view of a token; never includes the hash."""
    return {
        "token_id": row.token_id,
        "name": row.name,
        "prefix": f"{TOKEN_PREFIX}{row.token_id[:6]}…",
        "scopes": list(row.scopes),
        "agent_ids": None if row.agent_ids is None else list(row.agent_ids),
        "expires_at": row.expires_at,
        "last_used_at": row.last_used_at,
        "paused": row.paused,
        "created_at": row.created_at,
    }
