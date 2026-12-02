"""PUT/GET/DELETE /api/me/health/days and GET /api/me/care-messages."""

from __future__ import annotations

from datetime import UTC, datetime, timedelta

import httpx

from octop.infra.server import OctopServer


async def test_health_days_round_trip_and_isolation(
    env_admin_alice: tuple[httpx.AsyncClient, OctopServer, dict[str, str], dict[str, str]],
) -> None:
    client, _srv, admin, alice = env_admin_alice
    today = datetime.now(UTC).date()
    yesterday = (today - timedelta(days=1)).isoformat()
    body = {
        "timezone": "Asia/Shanghai",
        "source": "ios",
        "days": [
            {"date": yesterday, "steps": 6100, "sleep_hours": 7.25, "heart_rate": 999},
            {"date": "2000-01-01", "steps": 1},
        ],
    }
    r = await client.put("/api/me/health/days", headers=alice, json=body)
    assert r.status_code == 200, r.text
    assert r.json() == {"stored": 1}

    r = await client.get("/api/me/health/days", headers=alice)
    assert r.json()["days"] == [{"date": yesterday, "steps": 6100.0, "sleep_hours": 7.2}]
    assert isinstance(r.json()["updated_at"], int)

    # Another user sees nothing of alice's days.
    r = await client.get("/api/me/health/days", headers=admin)
    assert r.json() == {"days": [], "updated_at": None}

    assert (await client.delete("/api/me/health/days", headers=alice)).status_code == 204
    assert (await client.get("/api/me/health/days", headers=alice)).json()["days"] == []


async def test_health_upload_validation_and_auth(
    env_admin_alice: tuple[httpx.AsyncClient, OctopServer, dict[str, str], dict[str, str]],
) -> None:
    client, _srv, _admin, alice = env_admin_alice
    too_many = {"source": "ios", "days": [{"date": "2026-12-01"}] * 32}
    assert (
        await client.put("/api/me/health/days", headers=alice, json=too_many)
    ).status_code == 422
    bad_source = {"source": "web", "days": []}
    assert (
        await client.put("/api/me/health/days", headers=alice, json=bad_source)
    ).status_code == 422
    assert (await client.get("/api/me/health/days")).status_code == 401
    assert (await client.get("/api/me/care-messages")).status_code == 401


async def test_care_messages_only_own_bots(
    env_admin_alice: tuple[httpx.AsyncClient, OctopServer, dict[str, str], dict[str, str]],
) -> None:
    client, srv, admin, alice = env_admin_alice
    r = await client.post(
        "/api/agents",
        headers=alice,
        json={
            "name": "alice-bot",
            "config": {"providers": ["openai"], "default_model": "openai:gpt-4o-mini"},
        },
    )
    r.raise_for_status()
    agent_id = r.json()["agent_id"]
    assert srv.services is not None
    srv.services.care_push_repo.insert(
        agent_id=agent_id,
        session_key="s",
        episode_ids=["e1"],
        pushed_at=1_000,
        thread_id="t1",
        message_id="m1",
        care_text="多喝水",
    )
    r = await client.get("/api/me/care-messages", headers=alice, params={"after": 999})
    assert r.json()["messages"] == [
        {
            "agent_id": agent_id,
            "thread_id": "t1",
            "message_id": "m1",
            "text": "多喝水",
            "pushed_at": 1000,
        }
    ]
    assert (
        await client.get("/api/me/care-messages", headers=alice, params={"after": 1000})
    ).json() == {"messages": []}
    assert (await client.get("/api/me/care-messages", headers=admin)).json() == {"messages": []}
