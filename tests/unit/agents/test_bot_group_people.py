"""People in Bot groups (协作群): membership, guest calls, billing and isolation."""

import json
from types import SimpleNamespace

import pytest

from octop.config import OctopConfig
from octop.infra.bot_groups import people as people_mod
from octop.infra.bot_groups.people import (
    add_bots,
    add_people,
    claim_invites,
    members,
    remove_person,
    set_accepts_guests,
)
from octop.infra.bot_groups.service import (
    Goal,
    create_group,
    group_activity,
    group_row,
    list_groups,
    list_messages,
    set_goal,
    update_group,
)
from octop.infra.bot_groups.turns import send_message
from octop.infra.bot_groups.workspace import room_root
from octop.infra.db.migrate import run_migrations
from octop.infra.db.pool import SqlitePool
from octop.infra.db.services import build_shared_services
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.gateway.threads import ThreadRegistry
from octop.infra.users.identity import User
from octop.infra.utils.paths import PathLayout


@pytest.fixture
def team(tmp_path, monkeypatch):
    """Alice owns a mention-only group with her Bot "a"; Bob (Lynxce "lb") joins with Bot "b"."""
    pool = SqlitePool(tmp_path / "octop.db")
    run_migrations(pool)
    services = build_shared_services(db=pool, paths=PathLayout(tmp_path), config=OctopConfig())
    alice_id = services.user_repo.create(username="alice", role="user")
    bob_id = services.user_repo.create(username="bob", role="user")
    carol_id = services.user_repo.create(username="carol", role="user")
    alice = User(alice_id, "alice", "user", "Alice")
    bob = User(bob_id, "bob", "user", "Bob")
    carol = User(carol_id, "carol", "user", "Carol")
    services.agent_repo.create(agent_id="a", user_id=alice_id, name="Writer", kind="expert")
    services.agent_repo.create(agent_id="a2", user_id=alice_id, name="Lead", kind="expert")
    services.agent_repo.create(agent_id="b", user_id=bob_id, name="Planner", kind="expert")
    services.agent_repo.create(agent_id="c", user_id=carol_id, name="Spy", kind="expert")
    identities = {alice_id: ("la", "Alice L", ""), bob_id: ("lb", "Bob L", "")}
    monkeypatch.setattr(people_mod, "lynxce_identity", lambda _s, uid: identities.get(uid))
    group = create_group(
        services, alice_id, name="Trip", admin_id="", member_ids=["a"], reply_mode="mention_only"
    )
    row = group_row(services, alice_id, group.group_id)
    people_mod._ensure_owner_row(services, row)
    services.repos.bot_group_repo.add_person(
        group.group_id,
        lynxce_id="lb",
        user_id=bob_id,
        display_name="Bob L",
        avatar_url="",
        invited_by=alice_id,
    )
    yield SimpleNamespace(
        services=services,
        alice=alice,
        bob=bob,
        carol=carol,
        group_id=group.group_id,
        identities=identities,
    )
    pool.close()


def runtime(services, run):
    registry = ThreadRegistry(session_repo=services.session_repo, thread_repo=services.thread_repo)
    return SimpleNamespace(
        gateway=SimpleNamespace(
            thread_registry=registry, processor=SimpleNamespace(iter_turn_chunks=run)
        )
    )


def recorder():
    seen = []

    async def run(msg):
        seen.append(msg)
        yield {"type": "token", "content": f"{msg.tenant_id} answers"}

    return seen, run


def test_members_see_the_group_and_only_the_owner_manages_it(team):
    s, gid = team.services, team.group_id
    joined = list_groups(s, team.bob.id)
    assert [(g.group_id, g.is_owner, g.collaborative) for g in joined] == [(gid, False, True)]
    assert list_groups(s, team.carol.id) == []
    with pytest.raises(OctopError) as missing:
        group_row(s, team.carol.id, gid)
    assert missing.value.code == ErrorCode.TEAM_NOT_FOUND
    with pytest.raises(OctopError) as owner_only:
        update_group(s, team.bob.id, gid, {"name": "Mine now"})
    assert owner_only.value.code == ErrorCode.BOT_GROUP_OWNER_ONLY
    # All Bots answering everyone would spend every member's credits.
    with pytest.raises(OctopError):
        update_group(s, team.alice.id, gid, {"reply_mode": "all_members"})
    goal = Goal.model_validate({"title": "T", "criteria": "c", "stages": []})
    with pytest.raises(OctopError):
        set_goal(s, team.alice.id, gid, goal)
    # Group files live under the owner for everyone.
    assert room_root(s, team.bob.id, gid) == room_root(s, team.alice.id, gid)
    with pytest.raises(OctopError):
        room_root(s, team.carol.id, gid)
    view = members(s, team.bob.id, group_row(s, team.bob.id, gid))
    assert [(p.lynxce_id, p.role, p.is_me) for p in view.people] == [
        ("la", "owner", False),
        ("lb", "member", True),
    ]
    assert [(b.agent_id, b.mine, b.owner_id) for b in view.bots] == [("a", False, "la")]


def test_people_bring_only_their_own_bots_and_take_them_when_leaving(team):
    s, gid = team.services, team.group_id
    row = group_row(s, team.bob.id, gid)
    for foreign in ("a2", "c"):
        with pytest.raises(OctopError):
            add_bots(s, team.bob, row, [foreign])
    add_bots(s, team.bob, row, ["b"])
    assert json.loads(group_row(s, team.bob.id, gid)["member_ids"]) == ["a", "b"]
    # The owner may add their own Bots in settings, keeping Bob's.
    update_group(s, team.alice.id, gid, {"member_ids": ["a", "a2", "b"]})
    with pytest.raises(OctopError):
        update_group(s, team.alice.id, gid, {"member_ids": ["a", "b", "c"]})
    # Bob cannot remove Alice; he leaves, and his Bot leaves with him.
    with pytest.raises(OctopError):
        remove_person(s, team.bob, group_row(s, team.bob.id, gid), "la")
    remove_person(s, team.bob, group_row(s, team.bob.id, gid), "lb")
    assert json.loads(group_row(s, team.alice.id, gid)["member_ids"]) == ["a", "a2"]
    with pytest.raises(OctopError):
        group_row(s, team.bob.id, gid)
    events = [m for m in list_messages(s, team.alice.id, gid) if m.role == "event"]
    assert events[-1].event == "people"


def test_pending_friends_join_when_they_first_sign_in(team):
    s, gid = team.services, team.group_id
    repo = s.repos.bot_group_repo
    repo.add_person(
        gid, lynxce_id="lc", user_id=None, display_name="Carol L", avatar_url="", invited_by=1
    )
    assert list_groups(s, team.carol.id) == []
    team.identities[team.carol.id] = ("lc", "Carol New", "https://a/c.png")
    claim_invites(s, team.carol.id)
    assert [g.group_id for g in list_groups(s, team.carol.id)] == [gid]
    carol = next(p for p in members(s, team.carol.id, group_row(s, team.carol.id, gid)).people)
    assert carol.lynxce_id == "la"  # owner listed first
    me = [p for p in members(s, team.carol.id, group_row(s, team.carol.id, gid)).people if p.is_me]
    assert (me[0].display_name, me[0].state) == ("Carol New", "active")


@pytest.mark.asyncio
async def test_chat_without_mentions_runs_no_bot_and_counts_for_others(team):
    s, gid = team.services, team.group_id
    seen, run = recorder()
    sent = await send_message(
        s,
        runtime(s, run),
        team.bob,
        gid,
        text="@Alice L 周六去哪？",
        mention_ids=[],
        request_id="bob-1",
        mention_people=["la"],
    )
    assert [m.role for m in sent] == ["user"] and not seen
    bob_view = list_messages(s, team.bob.id, gid)
    alice_view = list_messages(s, team.alice.id, gid)
    assert (bob_view[-1].from_me, bob_view[-1].sender_id) == (True, "lb")
    assert (alice_view[-1].from_me, alice_view[-1].sender_id) == (False, "lb")
    activity = {a.group_id: a for a in group_activity(s, team.alice.id)}[gid]
    assert (activity.unread_count, activity.mention_count) == (1, 1)
    assert activity.last_message is not None and activity.last_message.sender_id == "lb"
    assert {a.group_id: a for a in group_activity(s, team.bob.id)}[gid].mention_count == 0
    # A blocked person's messages are left out of my timeline.
    hidden = list_messages(s, team.alice.id, gid, hidden_senders=frozenset({"lb"}))
    assert all(m.sender_id != "lb" for m in hidden)
    # Someone else's request id never replays their turn.
    with pytest.raises(OctopError):
        await send_message(
            s,
            runtime(s, run),
            team.alice,
            gid,
            text="@Alice L 周六去哪？",
            mention_ids=[],
            request_id="bob-1",
        )


@pytest.mark.asyncio
async def test_calling_someone_elses_bot_is_a_guest_turn_on_the_callers_thread(team):
    s, gid = team.services, team.group_id
    seen, run = recorder()
    s.settings_repo.set(f"octop_bot:memory:{team.alice.id}", "Alice's private notes")
    replies = await send_message(
        s, runtime(s, run), team.bob, gid, text="帮我排行程", mention_ids=["a"], request_id="g1"
    )
    assert [m.role for m in replies] == ["user", "assistant"]
    guest = seen[-1]
    assert guest.tenant_id == "a"
    assert guest.channel_subject.subject_id == str(team.bob.id)
    prompt = guest.content[0].text
    assert "Bob L" in prompt and "Alice's private notes" not in prompt
    thread = s.thread_repo.get(guest.metadata["thread_id"])
    assert thread.user_id == team.bob.id
    # The owner's own call runs on her own thread, without the guest note.
    await send_message(
        s, runtime(s, run), team.alice, gid, text="@Writer 你好", mention_ids=[], request_id="o1"
    )
    owner = seen[-1]
    assert owner.metadata["thread_id"] != guest.metadata["thread_id"]
    assert "Bob L is asking you" not in owner.content[0].text
    # Closed to guests: Bob's @ is refused, Alice's still works.
    set_accepts_guests(s, team.alice.id, "a", False)
    with pytest.raises(OctopError) as closed:
        await send_message(
            s, runtime(s, run), team.bob, gid, text="再来", mention_ids=["a"], request_id="g2"
        )
    assert closed.value.code == ErrorCode.BOT_GROUP_BOT_CLOSED
    with pytest.raises(OctopError):
        set_accepts_guests(s, team.bob.id, "a", True)


@pytest.mark.asyncio
async def test_messages_are_rate_limited_per_person(team, monkeypatch):
    s, gid = team.services, team.group_id
    monkeypatch.setattr(people_mod, "MESSAGES_PER_MINUTE", 2)
    _, run = recorder()
    for i in range(2):
        await send_message(
            s, runtime(s, run), team.bob, gid, text="hi", mention_ids=[], request_id=f"r{i}"
        )
    with pytest.raises(OctopError) as limited:
        await send_message(
            s, runtime(s, run), team.bob, gid, text="hi", mention_ids=[], request_id="r9"
        )
    assert limited.value.code == ErrorCode.BOT_GROUP_RATE_LIMITED


@pytest.mark.asyncio
async def test_adding_people_needs_my_friends_and_invites_the_ones_not_here(team, monkeypatch):
    from octop.infra import desktop
    from octop.infra.cloud.bot_cloud import accounts
    from octop.infra.social import friends as social

    s = team.services
    group = create_group(
        s, team.alice.id, name="Solo", admin_id="a", member_ids=[], reply_mode="all_members"
    )
    row = group_row(s, team.alice.id, group.group_id)
    sent = []

    class FakeFriends:
        def __init__(self, *_args):
            pass

        async def friends(self):
            return [
                SimpleNamespace(user_id=i, display_name=n, avatar_url="", blocked=False)
                for i, n in [("lb", "Bob L"), ("new", "Newbie")]
            ]

        async def open_chat(self, user_id):
            return SimpleNamespace(id="dm-" + user_id)

        async def send(self, chat_id, text, client_id, images):
            sent.append((chat_id, text))

    monkeypatch.setattr(social, "Friends", FakeFriends)
    monkeypatch.setattr(desktop, "bot_cloud_enabled", lambda: True)
    monkeypatch.setattr(
        accounts,
        "tenant_for_account",
        lambda _s, lid: SimpleNamespace(id=team.bob.id, disabled=False) if lid == "lb" else None,
    )
    with pytest.raises(OctopError) as stranger:
        await add_people(s, team.alice, row, ["lb", "stranger"])
    assert stranger.value.code == ErrorCode.FRIEND_NOT_FRIENDS
    pending = await add_people(s, team.alice, row, ["lb", "new"])
    assert pending == ["new"]
    assert [chat for chat, _ in sent] == ["dm-new"] and "Solo" in sent[0][1]
    after = group_row(s, team.alice.id, group.group_id)
    assert after["reply_mode"] == "mention_only"
    states = {p.lynxce_id: p.state for p in members(s, team.alice.id, after).people}
    assert states == {"la": "active", "lb": "active", "new": "pending"}
    # Someone the owner removed comes back only when the owner adds them.
    remove_person(s, team.alice, group_row(s, team.alice.id, group.group_id), "new")
    with pytest.raises(OctopError) as again:
        await add_people(s, team.bob, group_row(s, team.bob.id, group.group_id), ["new"])
    assert again.value.code == ErrorCode.BOT_GROUP_OWNER_ONLY
    assert await add_people(s, team.alice, group_row(s, team.alice.id, group.group_id), ["new"])
    # Bob may not invite unless the owner allows it.
    update_group(s, team.alice.id, group.group_id, {"allow_member_invite": False})
    with pytest.raises(OctopError) as closed:
        await add_people(s, team.bob, group_row(s, team.bob.id, group.group_id), ["x"])
    assert closed.value.code == ErrorCode.BOT_GROUP_OWNER_ONLY


def test_guest_turns_get_no_owner_tools_and_bill_the_caller(team, monkeypatch):
    import asyncio

    from deepagents.middleware.filesystem import FilesystemPermission

    from octop.infra import desktop
    from octop.infra.agents.manager import ROOM_SYSTEM_PATHS, AgentManager
    from octop.infra.agents.middleware.room_guest import RoomGuestGuard

    s, gid = team.services, team.group_id
    manager = AgentManager(repos=s.repos, paths=s.paths)
    root = room_root(s, team.alice.id, gid)
    row = s.agent_repo.get("a")
    cfg = manager._build_harness_config(row, room_workspace=root, guest=True)
    assert cfg.mcp_server_configs == {}
    assert any(isinstance(m, RoomGuestGuard) for m in cfg.middleware or [])
    assert cfg.permissions[0] == FilesystemPermission(
        operations=["read", "write"], paths=ROOM_SYSTEM_PATHS, mode="deny"
    )
    # Nothing anyone wrote at the shared root is loaded as this Bot's memory or rules.
    assert cfg.memory == ()
    from deepagents.middleware.filesystem import _check_fs_permission

    for path in ["/.octop/members/b/.env", "/.octop/x/.cache/s.db", "/.octop/sessions.db"]:
        for op in ("read", "write"):
            assert _check_fs_permission(cfg.permissions, op, path) == "deny", path
    assert _check_fs_permission(cfg.permissions, "read", "/notes.md") != "deny"
    owner_cfg = manager._build_harness_config(row, room_workspace=root)
    assert owner_cfg.memory == () and owner_cfg.permissions[0] == cfg.permissions[0]
    assert not any(isinstance(m, RoomGuestGuard) for m in owner_cfg.middleware or [])
    with pytest.raises(OctopError):
        manager._build_harness_config(row, guest=True)

    registry = ThreadRegistry(session_repo=s.session_repo, thread_repo=s.thread_repo)
    key = ThreadRegistry.make_key(
        agent_id="a",
        channel_type=ThreadRegistry.CHANNEL_BOT_GROUP,
        channel_subject_id=str(team.bob.id),
        channel_chat_type=gid,
    )
    thread = asyncio.run(
        registry.get_or_create_by_key(
            session_key=key,
            agent_id="a",
            user_id=team.bob.id,
            channel_type=ThreadRegistry.CHANNEL_BOT_GROUP,
            channel_channel_id="octop-bot",
        )
    )
    assert manager._is_room_guest("a", thread)
    # Off the cloud, a guest turn never runs.
    monkeypatch.setattr(desktop, "bot_cloud_enabled", lambda: False)
    with pytest.raises(OctopError):
        manager._bot_room_for_thread("a", thread, {"user": team.bob.id})
    monkeypatch.setattr(desktop, "bot_cloud_enabled", lambda: True)
    request = {"user": team.bob.id}
    assert manager._bot_room_for_thread("a", thread, request) == root
    assert request["configurable"]["team_peers"] == []
    with pytest.raises(OctopError):
        manager._bot_room_for_thread("a", thread, {"user": team.alice.id})
    # Bob has no Lynxce account here: the turn is refused rather than billed to Alice.
    with pytest.raises(OctopError) as unbilled:
        manager._account_for_bot_turn("a", thread, request)
    assert unbilled.value.code == ErrorCode.BOT_CLOUD_SESSION_REQUIRED
    set_accepts_guests(s, team.alice.id, "a", False)
    with pytest.raises(OctopError):
        manager._bot_room_for_thread("a", thread, {"user": team.bob.id})
    # Once Bob leaves, his old thread can no longer reach the room.
    set_accepts_guests(s, team.alice.id, "a", True)
    remove_person(s, team.bob, group_row(s, team.bob.id, gid), "lb")
    with pytest.raises(OctopError):
        manager._bot_room_for_thread("a", thread, {"user": team.bob.id})


@pytest.mark.asyncio
async def test_guest_guard_hides_and_refuses_other_tools():
    from langchain_core.messages import ToolMessage

    from octop.infra.agents.middleware.room_guest import RoomGuestGuard

    guard = RoomGuestGuard()
    called = []

    def handler(request):
        called.append(request.tool_call["name"])
        return ToolMessage(content="ok", tool_call_id="1")

    for name, allowed in [("read_file", True), ("browser_use", False), ("gmail_send", False)]:
        request = SimpleNamespace(tool_call={"name": name, "id": "1"})
        result = guard.wrap_tool_call(request, handler)
        assert (result.status != "error") is allowed
    assert called == ["read_file"]
