"""Owner-scoped Octop Bot rooms and durable, evidence-based Goals."""

from __future__ import annotations

import json
from typing import Annotated, Any, Literal, Self

from pydantic import BaseModel, Field, StringConstraints

from octop.infra.agents.bot_workspace import can_join_bot_group
from octop.infra.bot_groups.goal import Goal as Goal
from octop.infra.db.repos.agents import AgentRow
from octop.infra.db.repos.bot_groups import ImportedTimeline
from octop.infra.db.services import SharedServices
from octop.infra.errors import ErrorCode, OctopError

Name = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=200)]
ReplyMode = Literal["admin_first", "all_members", "mention_only"]
MAX_GROUP_MEMBERS = 64
DEFAULT_MAX_HOPS = 8


class Group(BaseModel):
    group_id: str
    name: str
    admin_id: str = Field(
        description="Administrator Bot; empty when Bots answer only when @-mentioned."
    )
    member_ids: list[str] = Field(description="Bots in the group, brought by any member.")
    reply_mode: ReplyMode = Field(
        description="admin_first: the administrator takes each message; all_members: every Bot "
        "may answer (one-person groups only); mention_only: only @-mentioned Bots answer."
    )
    max_hops: int = Field(
        default=DEFAULT_MAX_HOPS,
        ge=1,
        le=10,
        description="Member turns that hand-offs may start per owner message before pausing.",
    )
    is_owner: bool = Field(default=True, description="I own this group.")
    collaborative: bool = Field(
        default=False, description="People besides the owner are in (or invited to) the group."
    )
    allow_member_invite: bool = Field(
        default=True, description="Members other than the owner may add their friends."
    )

    @classmethod
    def from_record(cls, row: dict[str, Any]) -> Self:
        return cls.model_validate(
            {
                **row,
                "member_ids": json.loads(row["member_ids"]),
                "allow_member_invite": bool(row.get("allow_member_invite", 1)),
            }
        )

    @classmethod
    def view(cls, services: SharedServices, user_id: int, row: dict[str, Any]) -> Self:
        from octop.infra.bot_groups.people import is_collaborative

        group = cls.from_record(row)
        group.is_owner = int(row["user_id"]) == user_id
        group.collaborative = is_collaborative(services, row)
        return group


class CallSummary(BaseModel):
    from_agent: str | None = Field(description="Member who handed this work over (None: Goal).")
    task: str = Field(description="The hand-off's task, shortened for display.")
    stage_number: int | None = Field(
        default=None, description="One-based Goal stage, for Goal work.", exclude=True
    )


class Message(BaseModel):
    message_id: str
    role: Literal["user", "assistant", "error", "event"]
    agent_id: str | None
    sender_id: str | None = Field(
        default=None, description="For role=user: Lynxce id of the person who wrote it, if known."
    )
    from_me: bool = Field(default=False, description="For role=user: I wrote this message.")
    text: str
    created_at: int
    request_id: str
    thread_id: str | None = None
    attachment_paths: list[str] = Field(default_factory=list)
    is_wrap_up: bool = Field(
        default=False, description="Administrator's synthesis or stage review."
    )
    stage_number: int | None = Field(
        default=None, description="One-based Goal stage, when assigned."
    )
    event: str | None = Field(
        default=None,
        description="For role=event: limit, no_progress, stopped or continued.",
    )
    reply_to: CallSummary | None = Field(
        default=None, description="The hand-off this reply answers, when a member delegated it."
    )

    @classmethod
    def from_record(cls, row: dict[str, Any], calls: dict[str, CallSummary] | None = None) -> Self:
        # The scheduler persists the slot before delivering a reply, including on retries.
        slot = str(row["slot"])
        event = slot.split(":")[1] if slot.startswith("event:") else None
        reply_to = (
            (calls or {}).get(slot.removeprefix("call:")) if slot.startswith("call:") else None
        )
        stage = None
        if slot.startswith("stage-"):
            prefix, _, slot = slot.partition(":")
            index = prefix.removeprefix("stage-")
            if index.isdecimal():
                stage = int(index) + 1
        if reply_to is not None and reply_to.stage_number is not None:
            stage = reply_to.stage_number
        return cls.model_validate(
            {
                **row,
                "is_wrap_up": slot.startswith("wrap:"),
                "stage_number": stage,
                "event": event,
                "reply_to": reply_to,
            }
        )


def list_groups(services: SharedServices, user_id: int) -> list[Group]:
    from octop.infra.bot_groups.people import claim_invites

    claim_invites(services, user_id)
    return [
        Group.view(services, user_id, row)
        for row in services.repos.bot_group_repo.list_visible(user_id)
    ]


def group_row(services: SharedServices, user_id: int, group_id: str) -> dict[str, Any]:
    """A group the user owns or is an active member of; 404 otherwise."""
    row = services.repos.bot_group_repo.get(group_id, user_id)
    if not row:
        raise OctopError.localized(ErrorCode.TEAM_NOT_FOUND)
    return row


def owned_row(services: SharedServices, user_id: int, group_id: str) -> dict[str, Any]:
    """A group the user owns: members get 403, everyone else 404."""
    row = group_row(services, user_id, group_id)
    if int(row["user_id"]) != user_id:
        raise OctopError.localized(ErrorCode.BOT_GROUP_OWNER_ONLY)
    return row


def eligible_members(services: SharedServices, user_id: int, ids: list[str]) -> dict[str, AgentRow]:
    rows = {}
    for agent_id in ids:
        row = services.agent_repo.get(agent_id)
        if row is None or row.user_id != user_id or not can_join_bot_group(row):
            raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
        rows[agent_id] = row
    return rows


def _roster(
    services: SharedServices,
    user_id: int,
    admin_id: str,
    member_ids: list[str],
    reply_mode: str,
    *,
    kept: frozenset[str] = frozenset(),
) -> list[str]:
    """Validate Bots set from the group's settings; returns them, administrator first.

    ``kept`` are Bots already in the group (other members may have brought them); every
    other Bot, and the administrator, must be the owner's own.
    """
    members = list(dict.fromkeys([admin_id, *member_ids] if admin_id else member_ids))
    if len(members) > MAX_GROUP_MEMBERS or (not admin_id and reply_mode != "mention_only"):
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    eligible_members(services, user_id, [m for m in members if m not in kept or m == admin_id])
    return members


def create_group(
    services: SharedServices,
    user_id: int,
    *,
    name: str,
    admin_id: str,
    member_ids: list[str],
    reply_mode: ReplyMode = "admin_first",
    imported: ImportedTimeline | None = None,
    with_people: bool = False,
) -> Group:
    from octop.infra.agents.bot_limits import assert_group_capacity

    assert_group_capacity(services.repos.user_repo, services.repos.bot_group_repo, user_id)
    if with_people and reply_mode == "all_members":
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    members = _roster(services, user_id, admin_id, member_ids, reply_mode)
    if not members and not with_people:
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    group_id = services.repos.bot_group_repo.create(
        user_id, name, admin_id, members, reply_mode, imported=imported
    )
    return Group.view(services, user_id, group_row(services, user_id, group_id))


def update_group(
    services: SharedServices, user_id: int, group_id: str, changes: dict[str, Any]
) -> Group:
    from octop.infra.bot_groups.people import is_collaborative

    row = owned_row(services, user_id, group_id)
    group = Group.model_validate({**Group.from_record(row).model_dump(), **changes})
    collaborative = is_collaborative(services, row)
    if collaborative and group.reply_mode == "all_members":
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    group.member_ids = _roster(
        services,
        user_id,
        group.admin_id,
        group.member_ids,
        group.reply_mode,
        kept=frozenset(json.loads(row["member_ids"])),
    )
    if not group.member_ids and not collaborative:
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    services.repos.bot_group_repo.set_allow_member_invite(group_id, group.allow_member_invite)
    services.repos.bot_group_repo.update(
        group_id,
        user_id,
        group.name,
        group.admin_id,
        group.member_ids,
        group.reply_mode,
        group.max_hops,
    )
    return Group.view(services, user_id, group_row(services, user_id, group_id))


def get_goal(services: SharedServices, user_id: int, group_id: str) -> Goal | None:
    raw = group_row(services, user_id, group_id)["goal"]
    return Goal.model_validate_json(raw) if raw else None


def set_goal(services: SharedServices, user_id: int, group_id: str, goal: Goal) -> Goal:
    from octop.infra.bot_groups.people import is_collaborative

    row = owned_row(services, user_id, group_id)
    if is_collaborative(services, row):
        # Goals run on the owner's account and plan; groups with friends get them later.
        raise OctopError.localized(ErrorCode.FORBIDDEN)
    members = Group.from_record(row).member_ids
    people = [
        person
        for stage in goal.stages
        for task in stage.tasks
        for person in (task.assignee_id, task.reviewer())
        if person is not None
    ]
    if any(person not in members for person in people):
        raise OctopError.localized(ErrorCode.TEAM_MEMBER_INVALID)
    if not services.repos.bot_group_repo.set_goal(
        group_id, user_id, goal.model_dump_json(), row["goal"]
    ):
        raise OctopError.localized(ErrorCode.THREAD_TURN_ACTIVE)
    return goal


def resolve_revision(
    services: SharedServices, user_id: int, group_id: str, *, accept: bool
) -> Goal:
    """Apply or drop the administrator's proposed change; an accepted change resumes."""
    row = owned_row(services, user_id, group_id)
    goal = Goal.model_validate_json(row["goal"]) if row["goal"] else None
    if goal is None or goal.revision is None:
        raise OctopError.localized(ErrorCode.NOT_FOUND)
    if accept:
        kept = [stage for stage in goal.stages if stage.status == "passed"]
        goal.stages = [*kept, *goal.revision.stages]
        goal.status = "active"
    goal.revision = None
    return set_goal(services, user_id, group_id, Goal.model_validate(goal.model_dump()))


class GroupActivity(BaseModel):
    group_id: str
    unread_count: int = Field(
        description="Bot replies and other people's messages since I last read the room."
    )
    mention_count: int = Field(default=0, description="Unread messages that @-mention me.")
    last_message: Message | None = Field(
        default=None, description="Latest visible room message, for previews and notifications."
    )


def group_activity(services: SharedServices, user_id: int) -> list[GroupActivity]:
    from octop.infra.bot_groups.people import claim_invites

    claim_invites(services, user_id)
    result = []
    for row in services.repos.bot_group_repo.activity(user_id):
        last = row["last_message"]
        message = None
        if last:
            message = Message.from_record(last)
            _speaker(message, last, user_id, row["owner_id"], _senders(services, row["group_id"]))
        result.append(
            GroupActivity(
                group_id=row["group_id"],
                unread_count=row["unread_count"],
                mention_count=row["mention_count"],
                last_message=message,
            )
        )
    return result


def _senders(services: SharedServices, group_id: str) -> dict[int, str]:
    return {
        int(p["user_id"]): str(p["lynxce_id"])
        for p in services.repos.bot_group_repo.people(group_id)
        if p["user_id"] is not None
    }


def _speaker(
    message: Message, row: dict[str, Any], user_id: int, owner: int, senders: dict[int, str]
) -> None:
    """Who wrote a person's message (messages from before people joined were the owner's)."""
    if message.role != "user":
        return
    raw = row.get("sender_user_id")
    sender = owner if raw is None else int(raw)
    message.from_me = sender == user_id
    message.sender_id = senders.get(sender)


def mark_group_read(services: SharedServices, user_id: int, group_id: str) -> None:
    group_row(services, user_id, group_id)
    services.repos.bot_group_repo.mark_read(group_id, user_id)


def list_messages(
    services: SharedServices,
    user_id: int,
    group_id: str,
    *,
    after_id: str | None = None,
    request_id: str | None = None,
    hidden_senders: frozenset[str] = frozenset(),
) -> list[Message]:
    """The timeline as ``user_id`` sees it; messages from people they blocked are left out."""
    room = group_row(services, user_id, group_id)
    raw_goal = room["goal"]
    repo = services.repos.bot_group_repo
    stages = (
        {
            task.id: (index + 1, task.task)
            for index, stage in enumerate(Goal.model_validate_json(raw_goal).stages)
            for task in stage.tasks
        }
        if raw_goal
        else {}
    )
    calls = {}
    for c in repo.calls(group_id, request_id):
        stage_number, goal_task = stages.get(c["goal_task_id"] or "", (None, None))
        calls[c["call_id"]] = CallSummary(
            from_agent=c["from_agent"],
            task=(goal_task or c["task"])[:160],
            stage_number=stage_number,
        )
    senders = _senders(services, group_id)
    owner = int(room["user_id"])
    result = []
    for row in repo.messages(group_id, after_id=after_id, request_id=request_id):
        message = Message.from_record(row, calls)
        _speaker(message, row, user_id, owner, senders)
        if message.role == "user" and message.sender_id in hidden_senders:
            continue
        result.append(message)
    return result
