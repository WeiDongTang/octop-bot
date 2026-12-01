"""Bot group turns against the real harness, with scripted model replies (tests/support/fake_llm)."""

from __future__ import annotations

import json
import re
from collections.abc import AsyncIterator
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import httpx
import pytest

from octop.infra.server import OctopServer
from tests.support.app import octop_client
from tests.support.auth import auth_header, bootstrap_admin
from tests.support.fake_llm import (
    FakeLLM,
    FakeRequest,
    Reply,
    ToolCall,
    create_fake_bot,
    seed_fake_provider,
)

MODELS = {"Lead": "fake-lead", "Writer": "fake-writer", "Checker": "fake-checker"}


@dataclass
class Room:
    client: httpx.AsyncClient
    server: OctopServer
    auth: dict[str, str]
    llm: FakeLLM
    bots: dict[str, str]
    group_id: str

    async def send(
        self, text: str, *, mention: list[str] = (), request_id: str = "r1"
    ) -> list[dict[str, Any]]:
        response = await self.client.post(
            f"/api/octop-bot/groups/{self.group_id}/messages",
            headers=self.auth,
            json={
                "text": text,
                "mention_ids": [self.bots[name] for name in mention],
                "request_id": request_id,
            },
        )
        response.raise_for_status()
        return list(response.json())

    def speaker(self, message: dict[str, Any]) -> str:
        names = {agent_id: name for name, agent_id in self.bots.items()}
        return names.get(message["agent_id"], "user")


@pytest.fixture
async def room(tmp_octop_home: Path) -> AsyncIterator[Room]:
    """A group (admin Lead, members Writer and Checker) whose Bots answer from ``llm``."""
    async with (
        FakeLLM() as llm,
        octop_client(tmp_octop_home, patch_llm=False) as (client, server),
    ):
        await bootstrap_admin(client, tmp_octop_home)
        auth = await auth_header(client)
        await seed_fake_provider(client, auth, llm, list(MODELS.values()))
        bots = {name: await create_fake_bot(client, auth, name, m) for name, m in MODELS.items()}
        response = await client.post(
            "/api/octop-bot/groups",
            headers=auth,
            json={
                "name": "Studio",
                "admin_id": bots["Lead"],
                "member_ids": [bots["Writer"], bots["Checker"]],
            },
        )
        response.raise_for_status()
        yield Room(client, server, auth, llm, bots, response.json()["group_id"])


async def test_mentioned_members_answer_from_their_own_scripts(room: Room) -> None:
    room.llm.script("fake-writer", Reply("Writer: outline ready."))
    room.llm.script("fake-checker", Reply("Checker: no issues."))

    messages = await room.send("Please both take a look.", mention=["Writer", "Checker"])

    replies = {room.speaker(m): m["text"] for m in messages if m["role"] == "assistant"}
    assert replies == {"Writer": "Writer: outline ready.", "Checker": "Checker: no issues."}
    room.llm.assert_drained()
    assert not room.llm.unscripted
    # The admin was not mentioned, so its model was never called.
    assert not room.llm.requests_for("fake-lead")
    # Each member got the owner's words in its room context.
    for model in ("fake-writer", "fake-checker"):
        prompt = room.llm.requests_for(model)[0].last_input
        context = json.loads(prompt.rsplit("\n\n", 1)[-1])
        assert context["user_request"] == "Please both take a look."


async def test_admin_hands_off_by_mention_then_wraps_up(room: Room) -> None:
    """Pins today's protocol: a mention in a Bot's reply dispatches that member.

    G1 of docs/octop-bot-group-collaboration.md replaces this with ``group_delegate``;
    update this test then.
    """
    room.llm.script(
        "fake-lead", Reply("I'll have @Writer draft the intro."), Reply("Done: intro drafted.")
    )
    room.llm.script("fake-writer", Reply("Intro: hello world."))

    messages = await room.send("We need an intro paragraph.")

    timeline = [
        (room.speaker(m), m["text"], m["is_wrap_up"]) for m in messages if m["role"] == "assistant"
    ]
    assert timeline == [
        ("Lead", "I'll have @Writer draft the intro.", False),
        ("Writer", "Intro: hello world.", False),
        ("Lead", "Done: intro drafted.", True),
    ]
    room.llm.assert_drained()
    assert not room.llm.unscripted
    assert not room.llm.requests_for("fake-checker")
    # The writer saw the lead's hand-off among the quoted room messages.
    writer_context = json.loads(
        room.llm.requests_for("fake-writer")[0].last_input.rsplit("\n\n", 1)[-1]
    )
    assert "I'll have @Writer draft the intro." in [
        m["text"] for m in writer_context["recent_messages"]
    ]


async def test_member_tool_call_writes_to_the_shared_group_folder(room: Room) -> None:
    room.llm.script(
        "fake-writer",
        Reply(
            tool_calls=[ToolCall("write_file", {"file_path": "/notes.md", "content": "# Notes\n"})]
        ),
        Reply("Saved notes.md.", match="notes.md"),
    )

    messages = await room.send("Write the notes file.", mention=["Writer"])

    assert [m["text"] for m in messages if m["role"] == "assistant"] == ["Saved notes.md."]
    room.llm.assert_drained()
    assert not room.llm.unscripted
    # The second request carried the tool result back to the model.
    follow_up = room.llm.requests_for("fake-writer")[1]
    assert follow_up.messages[-1]["role"] == "tool"
    files = await room.client.get(f"/api/octop-bot/groups/{room.group_id}/files", headers=room.auth)
    files.raise_for_status()
    assert "notes.md" in {item["name"] for item in files.json()}


async def test_goal_runs_stage_and_records_accepted_evidence(room: Room) -> None:
    """Pins today's Goal: fenced JSON draft, owner activation, ``[ACCEPT id]`` review.

    G3 of docs/octop-bot-group-collaboration.md replaces the fence and the accept line
    with the ``group_goal`` tool; update this test then.
    """
    draft = {
        "title": "Intro",
        "criteria": "An intro paragraph is posted.",
        "stages": [{"title": "Draft intro", "assignee_id": room.bots["Writer"]}],
        "status": "draft",
    }
    room.llm.script("fake-lead", Reply(f"Plan below.\n```octop-goal\n{json.dumps(draft)}\n```"))
    await room.send("Plan an intro.")
    goal_url = f"/api/octop-bot/groups/{room.group_id}/goal"
    saved = (await room.client.get(goal_url, headers=room.auth)).json()
    assert saved["status"] == "draft"
    assert saved["stages"][0]["assignee_id"] == room.bots["Writer"]

    def accept(request: FakeRequest) -> Reply:
        delivery = re.search(r"\[ACCEPT (\S+?)\]", request.last_input)
        assert delivery, request.last_input
        return Reply(f"The intro meets the criteria.\n[ACCEPT {delivery[1]}]")

    room.llm.script("fake-writer", Reply("Intro: hello world."))
    room.llm.script("fake-lead", accept)
    response = await room.client.put(
        goal_url, headers=room.auth, json={**saved, "status": "active"}
    )
    response.raise_for_status()

    goal = (await room.client.get(goal_url, headers=room.auth)).json()
    assert goal["status"] == "done"
    timeline = (
        await room.client.get(f"/api/octop-bot/groups/{room.group_id}/messages", headers=room.auth)
    ).json()
    writer_reply = next(m for m in timeline if m["agent_id"] == room.bots["Writer"])
    assert writer_reply["stage_number"] == 1
    assert goal["stages"][0] == {
        **saved["stages"][0],
        "status": "done",
        "evidence": writer_reply["message_id"],
    }
    review = timeline[-1]
    assert (room.speaker(review), review["is_wrap_up"], review["text"]) == (
        "Lead",
        True,
        "The intro meets the criteria.",
    )
    room.llm.assert_drained()
    assert not room.llm.unscripted
