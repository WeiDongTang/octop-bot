"""Hold a guest turn in a Bot group to the group's own tools.

When a group member calls a Bot they do not own, the Bot works for them on the group's
shared files only. The harness config already leaves out the owner's connectors,
computers, schedules, knowledge, plugins and media; this middleware is the allowlist
behind that: any other tool is hidden from the model and refused if called anyway.
"""

from __future__ import annotations

from collections.abc import Awaitable, Callable
from typing import Any

from langchain.agents.middleware import AgentMiddleware, ModelRequest, ModelResponse
from langchain_core.messages import ToolMessage
from langgraph.prebuilt.tool_node import ToolCallRequest
from langgraph.types import Command

GUEST_TOOLS: frozenset[str] = frozenset(
    {
        # The group's shared files (the room workspace; no shell).
        "ls",
        "read_file",
        "write_file",
        "edit_file",
        "glob",
        "grep",
        "write_todos",
        "current_time",
        # Public web, no account behind it.
        "web_fetch",
        "tavily_search",
        "brave_search",
        "deepseek_search",
        "google_search",
        "kimi_search",
        "yuanbao_search",
        "searchfree_search",
        # Hand-offs between the group's Bots, each checked again for this caller.
        "group_delegate",
        "group_review",
    }
)

_REJECT = (
    "this tool is not available: you are working for a group member who is not your owner, "
    "so only the group's messages and shared files are available"
)


def _tool_name(tool: Any) -> str:
    if isinstance(tool, dict):
        fn = tool.get("function")
        if isinstance(fn, dict) and fn.get("name"):
            return str(fn["name"])
        return str(tool.get("name") or "")
    return str(getattr(tool, "name", "") or "")


def _reject(request: ToolCallRequest) -> ToolMessage:
    raw = request.tool_call.get("id") or request.tool_call.get("tool_call_id") or ""
    return ToolMessage(
        content=f"Error: {_REJECT}",
        name=_tool_name(request.tool_call) or "tool",
        tool_call_id=str(raw),
        status="error",
    )


class RoomGuestGuard(AgentMiddleware[Any, Any]):
    """Only :data:`GUEST_TOOLS` are offered to, and run for, a guest turn."""

    def _scope(self, request: ModelRequest[Any]) -> ModelRequest[Any]:
        tools = [tool for tool in list(request.tools or []) if _tool_name(tool) in GUEST_TOOLS]
        return request.override(tools=tools) if len(tools) != len(request.tools or []) else request

    def wrap_model_call(
        self,
        request: ModelRequest[Any],
        handler: Callable[[ModelRequest[Any]], ModelResponse[Any]],
    ) -> ModelResponse[Any]:
        return handler(self._scope(request))

    async def awrap_model_call(
        self,
        request: ModelRequest[Any],
        handler: Callable[[ModelRequest[Any]], Awaitable[ModelResponse[Any]]],
    ) -> ModelResponse[Any]:
        return await handler(self._scope(request))

    def wrap_tool_call(
        self,
        request: ToolCallRequest,
        handler: Callable[[ToolCallRequest], ToolMessage | Command[Any]],
    ) -> ToolMessage | Command[Any]:
        if _tool_name(request.tool_call) in GUEST_TOOLS:
            return handler(request)
        return _reject(request)

    async def awrap_tool_call(
        self,
        request: ToolCallRequest,
        handler: Callable[[ToolCallRequest], Awaitable[ToolMessage | Command[Any]]],
    ) -> ToolMessage | Command[Any]:
        if _tool_name(request.tool_call) in GUEST_TOOLS:
            return await handler(request)
        return _reject(request)


__all__ = ["GUEST_TOOLS", "RoomGuestGuard"]
