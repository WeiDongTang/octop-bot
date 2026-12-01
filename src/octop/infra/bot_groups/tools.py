"""Tools a member gets in group turns. They act only on the turn the scheduler registered."""

from __future__ import annotations

from typing import TYPE_CHECKING

from langchain_core.tools import StructuredTool
from langgraph.config import get_config

from octop.infra.bot_groups.calls import MAX_DEPTH, MAX_OPEN_CALLS, current_turn, waits_on

if TYPE_CHECKING:
    from octop.infra.db.repos.bot_groups import BotGroupRepo

DELEGATE_DESCRIPTION = """Hand work to another member of this group chat. They work on it \
in this group and you are woken with their result; several calls in one reply run in \
parallel. Writing @Name in your reply does not notify anyone: use this tool.

member: the member's name or id. task: what to do, complete on its own (the member sees \
this and the group context, not your reasoning). expect: what to hand back, e.g. "a table \
of 5 competitors with prices". After calling it, end your reply briefly; do not wait."""

TASK_MAX = 4000
EXPECT_MAX = 500


def _thread_id() -> str:
    try:
        return str((get_config().get("configurable") or {}).get("thread_id") or "")
    except RuntimeError:  # outside a graph run
        return ""


def resolve_member(names: dict[str, str], member: str) -> str | None:
    wanted = member.strip().removeprefix("@").strip().casefold()
    if not wanted:
        return None
    if member.strip().removeprefix("@").strip() in names:
        return member.strip().removeprefix("@").strip()
    matches = [key for key, name in names.items() if name.casefold() == wanted]
    return matches[0] if len(matches) == 1 else None


def group_tools(repo: BotGroupRepo) -> list[StructuredTool]:
    def group_delegate(member: str, task: str, expect: str = "") -> str:
        context = current_turn(_thread_id())
        if context is None:
            return "Refused: group_delegate works only in a group chat turn."
        if not context.may_delegate:
            return (
                "Refused: during a Goal stage the system assigns the work. "
                "Finish your part yourself and reply with the result."
            )
        target = resolve_member(context.names, member)
        if target is None:
            roster = ", ".join(f"{name} ({key})" for key, name in context.names.items())
            return f"Refused: '{member}' is not a member of this group. Members: {roster}."
        if target == context.agent_id:
            return "Refused: you cannot hand work to yourself."
        task = task.strip()
        if not task:
            return "Refused: describe the task."
        if len(task) > TASK_MAX or len(expect) > EXPECT_MAX:
            return f"Refused: keep task under {TASK_MAX} and expect under {EXPECT_MAX} characters."
        depth = context.depth + 1
        if depth > MAX_DEPTH:
            return (
                "Refused: this work was already handed down twice. "
                "Do it yourself and reply with the result."
            )
        open_calls = repo.open_calls(context.group_id)
        if waits_on(open_calls, target, context.agent_id):
            return (
                f"Refused: {context.names[target]} is waiting for your result. "
                f"Give the result in your reply instead of handing it back to them."
            )
        if len(open_calls) >= MAX_OPEN_CALLS:
            return (
                f"Refused: {MAX_OPEN_CALLS} hand-offs are already open in this group. "
                "Wait for results or do the work yourself."
            )
        call_id = repo.add_call(
            context.group_id,
            context.request_id,
            context.token,
            batch_id=context.batch_id,
            kind="delegate",
            from_agent=context.agent_id,
            to_agent=target,
            parent_call_id=context.serving_call_id,
            depth=depth,
            task=task,
            expect=expect.strip(),
        )
        if call_id is None:
            return "Refused: this group turn has ended."
        return (
            f"Handed to {context.names[target]} (call {call_id}). End your reply now; "
            "you will be woken with the results."
        )

    return [
        StructuredTool.from_function(
            func=group_delegate, name="group_delegate", description=DELEGATE_DESCRIPTION
        )
    ]
