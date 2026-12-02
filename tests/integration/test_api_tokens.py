"""Personal API tokens and the /api/v1 surface they unlock.

The surface acts as the token's owner, so most of these tests are about what a
token must NOT reach: other people's Bots and tokens, Bots outside its scope,
actions outside its scopes, and tokens that are paused, revoked or expired.
"""

from __future__ import annotations

import time
from typing import Any
from unittest.mock import MagicMock

import pytest

from octop.api.routers import public_api
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.users.api_tokens import TokenRateLimiter
from tests.support.auth import TEST_PASSWORD, auth_header, create_agent, create_user


@pytest.fixture
async def env(env_with_agent):
    yield env_with_agent


async def _token(c: Any, auth: dict[str, str], **body: Any) -> dict[str, Any]:
    payload = {"name": "script", "scopes": ["read", "message"], **body}
    r = await c.post("/api/api-tokens", headers=auth, json=payload)
    assert r.status_code == 201, r.text
    return r.json()


def _bearer(token: str) -> dict[str, str]:
    return {"Authorization": f"Bearer {token}"}


async def test_token_is_shown_once_and_never_stored_in_clear(env) -> None:
    c, srv, auth, _agent = env
    created = await _token(c, auth)
    assert created["token"].startswith("octb_")
    listed = (await c.get("/api/api-tokens", headers=auth)).json()
    assert [t["token_id"] for t in listed] == [created["token_id"]]
    assert "token" not in listed[0]
    row = srv.services.api_token_repo.get(created["token_id"])
    secret = created["token"].split("_", 2)[2]
    assert secret not in row.secret_hash


async def test_v1_needs_a_live_api_token(env) -> None:
    c, srv, auth, agent_id = env
    created = await _token(c, auth)
    good = _bearer(created["token"])

    r = await c.get("/api/v1/bots", headers=good)
    assert r.status_code == 200
    assert agent_id in {b["agent_id"] for b in r.json()}

    # A dashboard session (JWT), no header, or a wrong secret: all refused.
    assert (await c.get("/api/v1/bots", headers=auth)).status_code == 401
    assert (await c.get("/api/v1/bots")).status_code == 401
    wrong = created["token"][:-4] + "abcd"
    assert (await c.get("/api/v1/bots", headers=_bearer(wrong))).status_code == 401

    url = f"/api/api-tokens/{created['token_id']}"
    assert (await c.patch(url, headers=auth, json={"paused": True})).status_code == 200
    assert (await c.get("/api/v1/bots", headers=good)).status_code == 401
    assert (await c.patch(url, headers=auth, json={"paused": False})).status_code == 200
    assert (await c.get("/api/v1/bots", headers=good)).status_code == 200

    with srv.services.db.transaction() as conn:
        conn.execute(
            "UPDATE api_tokens SET expires_at = ? WHERE token_id = ?",
            (int(time.time()) - 1, created["token_id"]),
        )
    r = await c.get("/api/v1/bots", headers=good)
    assert r.status_code == 401
    assert r.json()["error"]["code"] == "TOKEN_EXPIRED"

    assert (await c.delete(url, headers=auth)).status_code == 204
    assert (await c.get("/api/v1/bots", headers=good)).status_code == 401
    assert (await c.get("/api/api-tokens", headers=auth)).json() == []


async def test_scopes_and_bot_scope_limit_what_a_token_reaches(env) -> None:
    c, srv, auth, agent_id = env
    other_bot = await create_agent(c, auth, name="other")
    read_only = await _token(c, auth, scopes=["read"], agent_ids=[agent_id])
    headers = _bearer(read_only["token"])

    bots = (await c.get("/api/v1/bots", headers=headers)).json()
    assert [b["agent_id"] for b in bots] == [agent_id]

    r = await c.post(f"/api/v1/bots/{agent_id}/messages", headers=headers, json={"text": "hi"})
    assert r.status_code == 403
    r = await c.get(f"/api/v1/bots/{other_bot}/threads/anything", headers=headers)
    assert r.status_code == 404


async def test_tokens_never_cross_accounts(env) -> None:
    c, srv, admin_auth, admin_bot = env
    alice = await create_user(c, admin_auth, username="alice")
    alice_bot = await create_agent(c, alice, name="alice-bot")

    # Naming someone else's Bot is refused at creation.
    r = await c.post(
        "/api/api-tokens",
        headers=alice,
        json={"name": "x", "scopes": ["read"], "agent_ids": [admin_bot]},
    )
    assert r.status_code == 403

    alice_token = await _token(c, alice)
    headers = _bearer(alice_token["token"])
    bots = {b["agent_id"] for b in (await c.get("/api/v1/bots", headers=headers)).json()}
    assert alice_bot in bots and admin_bot not in bots
    r = await c.post(f"/api/v1/bots/{admin_bot}/messages", headers=headers, json={"text": "hi"})
    assert r.status_code == 404

    # Someone else's token reads as missing in the management API.
    admin_token = await _token(c, admin_auth)
    url = f"/api/api-tokens/{admin_token['token_id']}"
    assert (await c.patch(url, headers=alice, json={"paused": True})).status_code == 404
    assert (await c.delete(url, headers=alice)).status_code == 404
    assert admin_token["token_id"] not in {
        t["token_id"] for t in (await c.get("/api/api-tokens", headers=alice)).json()
    }


async def test_message_is_queued_as_the_owner_in_its_own_conversation(env, monkeypatch) -> None:
    c, srv, auth, agent_id = env
    created = await _token(c, auth)
    queued = MagicMock()
    monkeypatch.setattr(srv.app_runtime.gateway.channel_manager, "enqueue", queued)

    r = await c.post(
        f"/api/v1/bots/{agent_id}/messages",
        headers=_bearer(created["token"]),
        json={"text": "Summarise today"},
    )
    assert r.status_code == 202, r.text
    thread_id = r.json()["thread_id"]
    queued.assert_called_once()
    inbound = queued.call_args.args[1]
    assert inbound.metadata["thread_id"] == thread_id
    assert inbound.channel_session_id.endswith(f"api-{created['token_id']}")


async def test_management_rejects_bad_input(env) -> None:
    c, _srv, auth, _agent = env
    for body in (
        {"name": "x", "scopes": []},
        {"name": "x", "scopes": ["admin"]},
        {"name": "x", "scopes": ["read"], "expires_in_days": 3},
        {"name": "", "scopes": ["read"]},
        {"name": "x", "scopes": ["read"], "agent_ids": []},
    ):
        r = await c.post("/api/api-tokens", headers=auth, json=body)
        assert r.status_code in (400, 422), body


async def test_calls_are_rate_limited_per_token(env, monkeypatch) -> None:
    c, _srv, auth, _agent = env
    monkeypatch.setattr(public_api, "_limiter", TokenRateLimiter(per_minute=2))
    headers = _bearer((await _token(c, auth))["token"])
    assert (await c.get("/api/v1/bots", headers=headers)).status_code == 200
    assert (await c.get("/api/v1/bots", headers=headers)).status_code == 200
    assert (await c.get("/api/v1/bots", headers=headers)).status_code == 429


async def test_credential_changes_revoke_tokens_but_plain_logout_does_not(env) -> None:
    c, _srv, admin_auth, _agent = env
    bob = await create_user(c, admin_auth, username="bob")
    token = (await _token(c, bob))["token"]

    # Signing out of one browser keeps scripts working.
    assert (await c.post("/api/auth/logout", headers=bob)).status_code == 204
    assert (await c.get("/api/v1/bots", headers=_bearer(token))).status_code == 200

    bob = await auth_header(c, username="bob", password=TEST_PASSWORD)
    r = await c.post(
        "/api/auth/change-password",
        headers=bob,
        json={"old_password": TEST_PASSWORD, "new_password": "NewPass34x"},
    )
    assert r.status_code == 204, r.text
    assert (await c.get("/api/v1/bots", headers=_bearer(token))).status_code == 401

    bob = await auth_header(c, username="bob", password="NewPass34x")
    token = (await _token(c, bob))["token"]
    assert (await c.post("/api/auth/logout-all", headers=bob)).status_code == 204
    assert (await c.get("/api/v1/bots", headers=_bearer(token))).status_code == 401


async def test_another_members_thread_reads_as_missing(env, monkeypatch) -> None:
    c, _srv, auth, agent_id = env
    headers = _bearer((await _token(c, auth))["token"])

    async def forbidden(*_a: Any, **_k: Any) -> Any:
        raise OctopError(ErrorCode.FORBIDDEN, "thread not owned by user")

    monkeypatch.setattr("octop.api.routers.chat.history.get_thread_history", forbidden)
    monkeypatch.setattr("octop.api.routers.chat.turn.prepare_dashboard_turn", forbidden)
    r = await c.get(f"/api/v1/bots/{agent_id}/threads/someone-else", headers=headers)
    assert r.status_code == 404
    r = await c.post(
        f"/api/v1/bots/{agent_id}/messages",
        headers=headers,
        json={"text": "hi", "thread_id": "someone-else"},
    )
    assert r.status_code == 404
