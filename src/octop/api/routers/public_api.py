"""Public API for scripts and other apps, authenticated by personal API tokens.

Every route here requires ``Authorization: Bearer octb_…`` (JWTs are not
accepted) and acts as the token's owner, limited to the token's scopes and
Bots. Calls are rate-limited per token.

  GET  /api/v1/bots                                   read
  GET  /api/v1/usage                                  read
  POST /api/v1/bots/{agent_id}/messages               message
  GET  /api/v1/bots/{agent_id}/threads/{thread_id}    read
"""

from __future__ import annotations

import asyncio
import uuid
from dataclasses import dataclass
from typing import Any

from fastapi import APIRouter, Depends, Query, Request
from pydantic import BaseModel, Field

from octop.api.deps import extract_raw_token, get_server
from octop.infra.db.repos.api_tokens import ApiTokenRow
from octop.infra.db.repos.usage import resolve_usage_window
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.users.api_tokens import (
    TokenRateLimiter,
    authenticate_token,
    require_scope,
    token_allows_agent,
)

_limiter = TokenRateLimiter()
MAX_MESSAGE_CHARS = 20_000


@dataclass(frozen=True)
class ApiCaller:
    token: ApiTokenRow
    user: Any


async def api_caller(request: Request, server: Any = Depends(get_server)) -> ApiCaller:
    """Authenticate the API token, apply its rate limit and load its owner."""
    raw = extract_raw_token(authorization=request.headers.get("authorization"))

    def work() -> ApiCaller:
        row = authenticate_token(server.services.api_token_repo, raw)
        _limiter.check(row.token_id)
        user = server.user_manager.get_by_id(row.user_id)
        if user is None:
            raise OctopError(ErrorCode.AUTH_FAILED, "invalid API token")
        server.services.api_token_repo.touch(row.token_id)
        return ApiCaller(token=row, user=user)

    caller = await asyncio.to_thread(work)
    request.state.octop_user = caller.user
    return caller


router = APIRouter(prefix="/v1", dependencies=[Depends(api_caller)])


def _bot_row(server: Any, caller: ApiCaller, agent_id: str) -> Any:
    """The caller's own Bot within the token's scope; anything else reads as missing."""
    row = server.services.agent_repo.get(agent_id)
    if (
        row is None
        or row.user_id != caller.user.id
        or not token_allows_agent(caller.token, agent_id)
    ):
        raise OctopError(ErrorCode.AGENT_NOT_FOUND, f"Bot {agent_id!r} not found")
    return row


def _thread_not_found(exc: OctopError, thread_id: str | None) -> OctopError:
    """Someone else's conversation reads as missing, like another account's Bot."""
    if exc.code == ErrorCode.FORBIDDEN:
        return OctopError(ErrorCode.AGENT_NOT_FOUND, f"thread {thread_id!r} not found")
    return exc


class ApiBot(BaseModel):
    agent_id: str
    name: str
    description: str | None = None


@router.get(
    "/bots",
    summary="List the Bots this token can use",
    response_model=list[ApiBot],
    tags=["public-api"],
)
async def list_bots(
    caller: ApiCaller = Depends(api_caller),
    server: Any = Depends(get_server),
) -> list[dict[str, Any]]:
    require_scope(caller.token, "read")
    rows = await asyncio.to_thread(
        server.services.agent_repo.list_by_user, caller.user.id, include_disabled=False
    )
    return [
        {
            "agent_id": row.agent_id,
            "name": row.name or row.agent_id,
            "description": getattr(row, "description", None),
        }
        for row in rows
        if token_allows_agent(caller.token, row.agent_id)
    ]


class ApiUsage(BaseModel):
    window: str
    total_tokens: int
    input_tokens: int
    output_tokens: int
    model_calls: int


@router.get(
    "/usage",
    summary="Token usage of the Bots this token can use",
    response_model=ApiUsage,
    tags=["public-api"],
)
async def usage(
    window: str = Query("last_30d", description="Same windows as /api/usage/series."),
    caller: ApiCaller = Depends(api_caller),
    server: Any = Depends(get_server),
) -> dict[str, Any]:
    require_scope(caller.token, "read")

    def work() -> dict[str, Any]:
        timezone = str(getattr(server.config, "default_timezone", None) or "UTC")
        try:
            start, end = resolve_usage_window(window, timezone=timezone)
        except ValueError as exc:
            raise OctopError(ErrorCode.SLASH_BAD_ARGS, str(exc)) from exc
        repo = server.services.usage_repo
        agents: list[str | None] = (
            [None] if caller.token.agent_ids is None else list(caller.token.agent_ids)
        )
        total = {"total_tokens": 0, "input_tokens": 0, "output_tokens": 0, "model_calls": 0}
        for agent_id in agents:
            part = repo.totals_between(
                start=start, end=end, user_id=caller.user.id, agent_id=agent_id
            )
            for key in total:
                total[key] += int(part[key])
        return {"window": window, **total}

    return await asyncio.to_thread(work)


class SendMessageBody(BaseModel):
    text: str = Field(..., min_length=1, max_length=MAX_MESSAGE_CHARS)
    thread_id: str | None = Field(
        default=None,
        description="Continue this conversation. Omit to use this token's own conversation.",
    )


class SentMessage(BaseModel):
    thread_id: str = Field(..., description="Read the reply from /threads/{thread_id}.")
    accepted: bool = True


@router.post(
    "/bots/{agent_id}/messages",
    status_code=202,
    summary="Send a message to a Bot",
    description=(
        "Queues the message as the token's owner and returns at once. The Bot replies "
        "in the background; poll GET /api/v1/bots/{agent_id}/threads/{thread_id} until "
        "`replying` is false. Messages appear in the owner's Octop Bot as their own "
        "conversation."
    ),
    response_model=SentMessage,
    tags=["public-api"],
)
async def send_message(
    agent_id: str,
    body: SendMessageBody,
    caller: ApiCaller = Depends(api_caller),
    server: Any = Depends(get_server),
) -> dict[str, Any]:
    from octop.api.routers.chat.models import ChatTurnBody  # noqa: PLC0415
    from octop.api.routers.chat.turn import (  # noqa: PLC0415
        build_dashboard_inbound,
        prepare_dashboard_turn,
    )
    from octop.infra.gateway.threads import ThreadRegistry  # noqa: PLC0415
    from octop.infra.gateway.ws import WS_CHANNEL_ID  # noqa: PLC0415

    require_scope(caller.token, "message")
    await asyncio.to_thread(_bot_row, server, caller, agent_id)
    user = caller.user
    turn = ChatTurnBody(
        messages=[{"role": "user", "content": body.text}],
        thread_id=body.thread_id,
        # One conversation per token unless the caller names a thread.
        session_key=(
            f"{agent_id}:{ThreadRegistry.CHANNEL_DASHBOARD}:{user.id}:api-{caller.token.token_id}"
        ),
    )
    try:
        prepared = await prepare_dashboard_turn(server, agent_id=agent_id, user=user, turn=turn)
    except OctopError as exc:
        raise _thread_not_found(exc, body.thread_id) from exc
    gateway = server.app_runtime.gateway
    # Same rule as the chat socket: wait while another member's turn runs here.
    thread_row = gateway.thread_registry.get_thread(prepared.thread_id)
    if bool(getattr(thread_row, "contributed", False)) and gateway.steer.blocks_other_sender(
        prepared.thread_id, user.id
    ):
        raise OctopError(
            ErrorCode.AGENT_BUSY,
            "another reply is running in this conversation; try again shortly",
        )
    inbound = build_dashboard_inbound(
        agent_id=agent_id,
        user_id=user.id,
        prepared=prepared,
        turn=turn,
        # No socket listens: the reply is read back from the thread's history.
        ws_connection_id=f"api-{uuid.uuid4().hex}",
        user_is_admin=bool(getattr(user, "is_admin", False)),
    )
    gateway.channel_manager.enqueue(WS_CHANNEL_ID, inbound)
    server.services.audit_repo.write(
        actor=f"api_token:{caller.token.token_id}",
        action="api.message",
        target=agent_id,
    )
    return {"thread_id": prepared.thread_id, "accepted": True}


class ApiMessage(BaseModel):
    role: str
    text: str
    created_at: Any = None


class ApiThread(BaseModel):
    thread_id: str
    replying: bool = Field(..., description="True while the Bot is still answering.")
    messages: list[ApiMessage]


def _plain_text(message: dict[str, Any]) -> str:
    content = message.get("content")
    if isinstance(content, str):
        return content
    if isinstance(content, list):
        return "".join(
            str(block.get("text") or "")
            for block in content
            if isinstance(block, dict) and block.get("type") in (None, "text")
        )
    return ""


@router.get(
    "/bots/{agent_id}/threads/{thread_id}",
    summary="Read a conversation",
    description="The latest messages (oldest first), as plain text, without tool steps.",
    response_model=ApiThread,
    tags=["public-api"],
)
async def read_thread(
    agent_id: str,
    thread_id: str,
    limit: int = Query(20, ge=1, le=100),
    caller: ApiCaller = Depends(api_caller),
    server: Any = Depends(get_server),
) -> dict[str, Any]:
    from octop.api.routers.chat.history import get_thread_history  # noqa: PLC0415

    require_scope(caller.token, "read")
    await asyncio.to_thread(_bot_row, server, caller, agent_id)
    try:
        history = await get_thread_history(
            agent_id,
            thread_id,
            limit=limit,
            offset=0,
            cursor=None,
            as_user=None,
            user=caller.user,
            server=server,
        )
    except OctopError as exc:
        raise _thread_not_found(exc, thread_id) from exc
    messages = [
        {"role": m.get("role"), "text": _plain_text(m), "created_at": m.get("created_at")}
        for m in history.get("messages", [])
        if m.get("role") in ("user", "assistant") and _plain_text(m).strip()
    ]
    return {
        "thread_id": thread_id,
        "replying": bool(history.get("turn_active")),
        "messages": messages,
    }
