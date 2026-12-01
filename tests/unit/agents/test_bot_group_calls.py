"""Hand-offs between group members: the group_delegate tool, its records and the scheduler."""

from __future__ import annotations

from collections.abc import Callable
from types import SimpleNamespace
from typing import Any

import pytest

from octop.config import OctopConfig
from octop.infra.bot_groups import tools as room_tools
from octop.infra.bot_groups.calls import MAX_OPEN_CALLS, RoomTurnContext, active_turn, waits_on
from octop.infra.bot_groups.service import create_group, list_messages
from octop.infra.bot_groups.tools import group_tools
from octop.infra.bot_groups.turns import send_message
from octop.infra.db.migrate import run_migrations
from octop.infra.db.pool import SqlitePool
from octop.infra.db.services import build_shared_services
from octop.infra.gateway.threads import ThreadRegistry
from octop.infra.users.identity import User
from octop.infra.utils.paths import PathLayout


@pytest.fixture
def room(tmp_path):
    pool = SqlitePool(tmp_path / "octop.db")
    run_migrations(pool)
    services = build_shared_services(db=pool, paths=PathLayout(tmp_path), config=OctopConfig())
    uid = services.user_repo.create(username="owner", role="user")
    user = User(uid, "owner", "user", "Owner")
    for agent, name in [("a", "Editor"), ("b", "Coder"), ("c", "Chief")]:
        services.agent_repo.create(agent_id=agent, user_id=uid, name=name, kind="expert")
    group = create_group(services, uid, name="Room", admin_id="c", member_ids=["a", "b"])
    yield services, user, group
    pool.close()


def runtime(services, processor):
    registry = ThreadRegistry(session_repo=services.session_repo, thread_repo=services.thread_repo)
    return SimpleNamespace(
        gateway=SimpleNamespace(
            thread_registry=registry, processor=SimpleNamespace(iter_turn_chunks=processor)
        )
    )


def scripted(services, monkeypatch, script: dict[str, list[Callable[[Any], str]]]):
    """Each member's turns in order; a step may call ``delegate`` before returning its text."""
    tool = group_tools(services.repos.bot_group_repo)[0]
    seen: list[tuple[str, str]] = []

    async def run(msg):
        monkeypatch.setattr(room_tools, "_thread_id", lambda: msg.metadata["thread_id"])
        seen.append((msg.tenant_id, msg.text))
        step = script[msg.tenant_id].pop(0)
        yield {"type": "token", "content": step(tool.func)}

    return run, seen


def say(text: str) -> Callable[[Any], str]:
    return lambda _delegate: text


def hand(member: str, task: str, text: str) -> Callable[[Any], str]:
    def step(delegate):
        result = delegate(member=member, task=task)
        assert result.startswith("Handed to"), result
        return text

    return step


async def test_nested_hand_off_returns_up_the_chain(room, monkeypatch):
    services, user, group = room
    run, seen = scripted(
        services,
        monkeypatch,
        {
            "c": [hand("Editor", "Write the post", "Asked Editor"), say("Team summary")],
            "a": [hand("Coder", "Fetch the numbers", "Asked Coder"), say("Post with numbers")],
            "b": [say("Numbers: 42")],
        },
    )

    await send_message(
        services,
        runtime(services, run),
        user,
        group.group_id,
        text="Write a post",
        mention_ids=[],
        request_id="r",
    )

    assert [agent for agent, _ in seen] == ["c", "a", "b", "a", "c"]
    history = list_messages(services, user.id, group.group_id)
    assert [(m.agent_id, m.text, m.is_wrap_up) for m in history if m.role == "assistant"] == [
        ("c", "Asked Editor", False),
        ("a", "Asked Coder", False),
        ("b", "Numbers: 42", False),
        ("a", "Post with numbers", False),
        ("c", "Team summary", True),
    ]
    calls = {c["to_agent"]: c for c in services.repos.bot_group_repo.calls(group.group_id)}
    editor_result = next(m for m in history if m.text == "Post with numbers")
    assert calls["a"]["status"] == "done"
    assert calls["a"]["result_message_id"] == editor_result.message_id
    assert (calls["b"]["depth"], calls["b"]["parent_call_id"]) == (2, calls["a"]["call_id"])
    # The editor was woken with the coder's result; the chief with the editor's.
    assert "Numbers: 42" in seen[3][1]
    assert "Post with numbers" in seen[4][1]


def _context(group, **overrides) -> RoomTurnContext:
    values: dict[str, Any] = {
        "group_id": group.group_id,
        "request_id": "r",
        "token": "t",
        "owner_id": 1,
        "agent_id": "c",
        "admin_id": "c",
        "turn_key": "reply:c",
        "depth": 0,
        "serving_call_id": None,
        "names": {"a": "Editor", "b": "Coder", "c": "Chief"},
    }
    return RoomTurnContext(**{**values, **overrides})


def test_delegate_refuses_outside_its_limits(room, monkeypatch):
    services, _user, group = room
    repo = services.repos.bot_group_repo
    repo.claim(group.group_id, "r", "[]", "hi", "t")
    delegate = group_tools(repo)[0].func
    monkeypatch.setattr(room_tools, "_thread_id", lambda: "thread")

    assert "only in a group chat turn" in delegate(member="Editor", task="x")
    with active_turn("thread", _context(group)):
        assert "not a member" in delegate(member="Stranger", task="x")
        assert "yourself" in delegate(member="@Chief", task="x")
        assert "describe the task" in delegate(member="Editor", task="  ")
        assert delegate(member="a", task="by id").startswith("Handed to Editor")
    with active_turn("thread", _context(group, depth=2)):
        assert "handed down twice" in delegate(member="Editor", task="x")
    with active_turn("thread", _context(group, may_delegate=False)):
        assert "Goal stage" in delegate(member="Editor", task="x")
    with active_turn("thread", _context(group)):
        for n in range(MAX_OPEN_CALLS - 1):
            assert delegate(member="Coder", task=f"job {n}").startswith("Handed to")
        assert "already open" in delegate(member="Coder", task="one more")
    repo.lease(group.group_id, "r", "t", close=True, finished=True)
    with active_turn("thread", _context(group)):
        assert "has ended" in delegate(member="Editor", task="late")


def test_call_settles_once_and_hops_are_capped(room):
    services, _user, group = room
    repo = services.repos.bot_group_repo
    repo.claim(group.group_id, "r", "[]", "hi", "t")
    call = repo.add_call(
        group.group_id,
        "r",
        "t",
        batch_id="b",
        kind="delegate",
        from_agent="c",
        to_agent="a",
        parent_call_id=None,
        depth=1,
        task="x",
    )
    assert call is not None
    assert repo.move_call(call, "done", result_message_id="m1")
    assert not repo.move_call(call, "failed", result_message_id="m2")
    assert repo.calls(group.group_id)[0]["result_message_id"] == "m1"
    assert repo.take_hops(group.group_id, "r", "t", 5, 3) == 3
    assert repo.take_hops(group.group_id, "r", "t", 1, 3) == 0
    assert repo.take_hops(group.group_id, "r", "wrong-token", 1, 9) == 0


async def test_stop_settles_open_calls_and_pauses_the_turn(room):
    services, user, group = room
    repo = services.repos.bot_group_repo
    repo.claim(group.group_id, "r", "[]", "hi", "t")
    for agent in ("a", "b"):
        repo.add_call(
            group.group_id,
            "r",
            "t",
            batch_id="b",
            kind="delegate",
            from_agent="c",
            to_agent=agent,
            parent_call_id=None,
            depth=1,
            task="x",
        )
    assert repo.stop(group.group_id, user.id + 1) == []
    assert repo.stop(group.group_id, user.id) == ["r"]
    assert {c["status"] for c in repo.calls(group.group_id)} == {"stopped"}
    assert repo.turn_state(group.group_id, "r")["paused"] == "stopped"
    # A stopped turn is not one the owner can continue.
    assert repo.paused_turn(group.group_id, user.id) is None
    assert not repo.reopen(group.group_id, "r")


def test_waits_on_follows_open_hand_offs_only():
    calls = [
        {"from_agent": "c", "to_agent": "a", "status": "waiting"},
        {"from_agent": "a", "to_agent": "b", "status": "running"},
        {"from_agent": "b", "to_agent": "c", "status": "done"},
    ]
    assert waits_on(calls, "c", "b")
    assert not waits_on(calls, "b", "c")
    assert not waits_on(calls, "a", "c")


def test_delegate_refuses_to_hand_back_to_a_waiting_member(room, monkeypatch):
    services, _user, group = room
    repo = services.repos.bot_group_repo
    repo.claim(group.group_id, "r", "[]", "hi", "t")
    parent = repo.add_call(
        group.group_id,
        "r",
        "t",
        batch_id="b",
        kind="delegate",
        from_agent="c",
        to_agent="a",
        parent_call_id=None,
        depth=1,
        task="x",
    )
    delegate = group_tools(repo)[0].func
    monkeypatch.setattr(room_tools, "_thread_id", lambda: "thread")
    editor = _context(group, agent_id="a", turn_key=f"call:{parent}", depth=1)
    with active_turn("thread", editor):
        assert "waiting for your result" in delegate(member="Chief", task="you do it")
        assert delegate(member="Coder", task="help").startswith("Handed to")


async def test_rounds_without_progress_pause_the_turn(room, monkeypatch):
    services, user, group = room
    run, seen = scripted(
        services,
        monkeypatch,
        {
            "c": [
                hand("Editor", "Check it", "Asking"),
                hand("Editor", "Check it", "Asking again"),
                hand("Editor", "Check it", "Asking again"),
            ],
            "a": [say("Same answer"), say("Same answer!"), say("same   answer")],
        },
    )

    await send_message(
        services,
        runtime(services, run),
        user,
        group.group_id,
        text="Check the draft",
        mention_ids=[],
        request_id="r",
    )

    # Editor, Chief (new words), then Editor, Chief, Editor repeating themselves.
    assert [agent for agent, _ in seen] == ["c", "a", "c", "a", "c", "a"]
    history = list_messages(services, user.id, group.group_id)
    assert [m.event for m in history if m.role == "event"] == ["no_progress"]
    repo = services.repos.bot_group_repo
    assert repo.turn_state(group.group_id, "r")["paused"] == "no_progress"
    assert repo.paused_turn(group.group_id, user.id)["request_id"] == "r"
