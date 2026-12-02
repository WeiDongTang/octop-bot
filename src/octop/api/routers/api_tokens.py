"""Manage the signed-in user's personal API tokens.

GET    /api/api-tokens               → my live tokens (no secrets)
POST   /api/api-tokens               → create; the token is returned once
PATCH  /api/api-tokens/{token_id}    → rename, pause or resume
DELETE /api/api-tokens/{token_id}    → revoke for good
"""

from __future__ import annotations

import asyncio
from typing import Any, Literal

from fastapi import APIRouter, Depends, Response
from pydantic import BaseModel, Field

from octop.api.deps import current_user, get_server
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.users.api_tokens import (
    MAX_NAME_LENGTH,
    issue_token,
    token_to_dict,
)

router = APIRouter(prefix="/api-tokens")

ACTOR_PREFIX = "user:"


class ApiTokenModel(BaseModel):
    token_id: str
    name: str
    prefix: str = Field(..., description="The start of the token, to tell tokens apart.")
    scopes: list[str]
    agent_ids: list[str] | None = Field(
        ..., description="Bots this token may use; null means every Bot you own."
    )
    expires_at: int | None
    last_used_at: int | None
    paused: bool
    created_at: int


class CreatedApiTokenModel(ApiTokenModel):
    token: str = Field(..., description="The full token. Shown only in this response.")


class CreateApiTokenBody(BaseModel):
    name: str = Field(..., min_length=1, max_length=MAX_NAME_LENGTH)
    scopes: list[Literal["read", "message"]] = Field(
        ...,
        min_length=1,
        description="`read`: list Bots, read conversations and usage. `message`: send messages.",
    )
    agent_ids: list[str] | None = Field(
        default=None,
        max_length=200,
        description="Limit the token to these Bots. Omit for every Bot you own, now and later.",
    )
    expires_in_days: Literal[7, 30, 90, 365] | None = Field(
        default=None, description="Omit for a token that does not expire."
    )


class PatchApiTokenBody(BaseModel):
    name: str | None = Field(default=None, min_length=1, max_length=MAX_NAME_LENGTH)
    paused: bool | None = None


def _owned_token(server: Any, token_id: str, user: Any) -> Any:
    row = server.services.api_token_repo.get(token_id)
    # Someone else's token reads as missing, never as forbidden.
    if row is None or row.user_id != user.id or row.revoked_at is not None:
        raise OctopError(ErrorCode.NOT_FOUND, "API token not found")
    return row


def _audit(server: Any, user: Any, action: str, token_id: str) -> None:
    server.services.audit_repo.write(
        actor=f"{ACTOR_PREFIX}{user.id}", action=action, target=token_id
    )


@router.get("", summary="List my API tokens", response_model=list[ApiTokenModel])
async def list_tokens(
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> list[dict[str, Any]]:
    rows = await asyncio.to_thread(server.services.api_token_repo.list_by_user, user.id)
    return [token_to_dict(row) for row in rows]


@router.post(
    "",
    status_code=201,
    summary="Create an API token",
    description="Returns the full token once; store it now, it cannot be shown again.",
    response_model=CreatedApiTokenModel,
)
async def create_token(
    body: CreateApiTokenBody,
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> dict[str, Any]:
    def work() -> dict[str, Any]:
        owned = {
            row.agent_id
            for row in server.services.agent_repo.list_by_user(user.id, include_disabled=True)
        }
        issued = issue_token(
            server.services.api_token_repo,
            user_id=user.id,
            name=body.name,
            scopes=list(body.scopes),
            agent_ids=body.agent_ids,
            owned_agent_ids=owned,
            expires_in_days=body.expires_in_days,
        )
        _audit(server, user, "api_token.create", issued.row.token_id)
        return {**token_to_dict(issued.row), "token": issued.plaintext}

    return await asyncio.to_thread(work)


@router.patch(
    "/{token_id}",
    summary="Rename, pause or resume an API token",
    response_model=ApiTokenModel,
)
async def patch_token(
    token_id: str,
    body: PatchApiTokenBody,
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> dict[str, Any]:
    def work() -> dict[str, Any]:
        _owned_token(server, token_id, user)
        repo = server.services.api_token_repo
        repo.update(
            token_id,
            name=body.name.strip() if body.name is not None else None,
            paused=body.paused,
        )
        if body.paused is not None:
            _audit(server, user, "api_token.pause" if body.paused else "api_token.resume", token_id)
        return token_to_dict(repo.get(token_id))

    return await asyncio.to_thread(work)


@router.delete("/{token_id}", status_code=204, summary="Revoke an API token")
async def revoke_token(
    token_id: str,
    user: Any = Depends(current_user),
    server: Any = Depends(get_server),
) -> Response:
    def work() -> None:
        _owned_token(server, token_id, user)
        server.services.api_token_repo.revoke(token_id)
        _audit(server, user, "api_token.revoke", token_id)

    await asyncio.to_thread(work)
    return Response(status_code=204)
