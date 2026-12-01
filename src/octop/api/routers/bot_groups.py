"""Authenticated room timelines and Goals for the Octop Bot workspace."""

from __future__ import annotations

import asyncio
import mimetypes
from typing import Annotated, Literal
from urllib.parse import quote

from fastapi import APIRouter, BackgroundTasks, Depends, File, Query, UploadFile
from fastapi.responses import Response
from pydantic import BaseModel, Field, StringConstraints

from octop.api.common.content_disposition import content_disposition
from octop.api.common.upload_limit import read_upload_capped
from octop.api.deps import current_user, get_server, require_permission
from octop.infra.bot_groups.goal import draft_issues
from octop.infra.bot_groups.im import ImSession, im_sessions, set_binding
from octop.infra.bot_groups.service import (
    Goal,
    Group,
    Message,
    Name,
    ReplyMode,
    create_group,
    get_goal,
    group_row,
    list_groups,
    list_messages,
    mark_group_read,
    resolve_revision,
    set_goal,
    update_group,
)
from octop.infra.bot_groups.turns import (
    continue_turn,
    run_confirmed_goal,
    send_message,
    stop_group,
)
from octop.infra.bot_groups.workspace import (
    download_artifact,
    list_artifacts,
    sign_group_artifact_url,
    upload_group_artifact,
)
from octop.infra.db.services import SharedServices
from octop.infra.errors import ErrorCode, OctopError
from octop.infra.server import OctopServer
from octop.infra.users.identity import User

router = APIRouter(prefix="/octop-bot/groups")


def _services(server: OctopServer = Depends(get_server)) -> SharedServices:
    assert server.services is not None
    return server.services


Services = Annotated[SharedServices, Depends(_services)]
Owner = Annotated[User, Depends(current_user)]
ChannelOwner = Annotated[User, Depends(require_permission("channels"))]


class ImBinding(BaseModel):
    channel_id: str = Field(min_length=1)
    session_key: str = Field(min_length=1)
    linked: bool


@router.get("/{group_id}/im-sessions", summary="List paired IM conversations available to a room")
def room_im_sessions(group_id: str, services: Services, user: ChannelOwner) -> list[ImSession]:
    return im_sessions(services, user.id, group_id)


@router.put("/{group_id}/im-sessions", summary="Link or unlink a paired IM conversation")
def bind_room_im(
    group_id: str, body: ImBinding, services: Services, user: ChannelOwner
) -> list[ImSession]:
    return set_binding(services, user.id, group_id, **body.model_dump())


class GroupSettings(BaseModel):
    name: Name
    admin_id: Name
    member_ids: list[Name] = Field(default_factory=list, max_length=64)
    reply_mode: ReplyMode = "admin_first"


class GroupPatch(BaseModel):
    name: Name | None = None
    admin_id: Name | None = None
    member_ids: list[Name] | None = Field(default=None, max_length=64)
    reply_mode: ReplyMode | None = None
    max_hops: int | None = Field(
        default=None,
        ge=1,
        le=10,
        description="Member turns that hand-offs may start per owner message before pausing.",
    )


class GroupCall(BaseModel):
    call_id: str
    request_id: str
    from_agent: str | None = Field(description="Member who handed the work over.")
    to_agent: str = Field(description="Member doing the work.")
    task: str
    expect: str = Field(description="What the delegating member asked to get back.")
    status: Literal["queued", "running", "waiting", "done", "failed", "stopped"]
    result_message_id: str | None = Field(description="Room message holding the result.")


class StopResult(BaseModel):
    stopped_turns: int = Field(description="Running turns that were stopped.")


class RoomInput(BaseModel):
    request_id: Annotated[str, StringConstraints(min_length=1, max_length=128)]
    text: Annotated[str, StringConstraints(strip_whitespace=True, max_length=100000)] = ""
    mention_ids: list[Name] = Field(default_factory=list, max_length=64)
    attachment_paths: list[Annotated[str, StringConstraints(min_length=1, max_length=1024)]] = (
        Field(default_factory=list, max_length=16)
    )


class RoomMemory(BaseModel):
    text: str = Field(max_length=24000)


class RoomFile(BaseModel):
    name: str
    path: str
    is_dir: bool


class MemberDraft(BaseModel):
    agent_id: str
    request_id: str
    text: str


@router.get("/{group_id}/drafts", summary="Read live replies by group member")
def drafts(group_id: str, services: Services, user: Owner) -> list[MemberDraft]:
    group_row(services, user.id, group_id)
    return [
        MemberDraft.model_validate(row)
        for row in services.repos.bot_group_repo.drafts(group_id, user.id)
    ]


@router.get("/{group_id}/files", summary="List shared files in a Bot group")
def files(group_id: str, services: Services, user: Owner, path: str = ".") -> list[RoomFile]:
    return [
        RoomFile.model_validate(row) for row in list_artifacts(services, user.id, group_id, path)
    ]


class RoomFileUrl(BaseModel):
    url: str
    direct: bool
    expires_in: int
    content_type: str | None = None
    size: int | None = None


@router.get(
    "/{group_id}/file-url",
    summary="Resolve a direct OSS URL for a shared file in a Bot group",
    response_model=RoomFileUrl,
)
def file_url(
    group_id: str,
    path: str,
    services: Services,
    user: Owner,
    disposition: Literal["inline", "attachment"] = Query(default="inline"),
) -> RoomFileUrl:
    signed = sign_group_artifact_url(services, user.id, group_id, path, disposition=disposition)
    if signed is not None:
        url, content_type, size, ttl = signed
        return RoomFileUrl(
            url=url, direct=True, expires_in=ttl, content_type=content_type, size=size
        )
    fallback = f"/api/octop-bot/groups/{quote(group_id, safe='')}/file?path={quote(path, safe='')}"
    return RoomFileUrl(url=fallback, direct=False, expires_in=0)


@router.get(
    "/{group_id}/file",
    summary="Download a shared file from a Bot group",
    response_class=Response,
    responses={200: {"content": {"application/octet-stream": {}}}},
)
def file(
    group_id: str,
    path: str,
    services: Services,
    user: Owner,
    inline: bool = Query(default=False),
) -> Response:
    name, data = download_artifact(services, user.id, group_id, path)
    media_type = (
        (mimetypes.guess_type(name)[0] or "application/octet-stream")
        if inline
        else "application/octet-stream"
    )
    headers = {
        "Content-Disposition": "inline" if inline else content_disposition(name),
        "X-Content-Type-Options": "nosniff",
    }
    if inline:
        headers["Content-Security-Policy"] = "sandbox"
        headers["Cache-Control"] = "private, max-age=3600"
    return Response(content=data, media_type=media_type, headers=headers)


@router.post(
    "/{group_id}/files",
    status_code=201,
    summary="Upload an attachment to the group's shared workspace",
)
async def upload(
    group_id: str, services: Services, user: Owner, file: Annotated[UploadFile, File()]
) -> RoomFile:
    data = await read_upload_capped(file, max_bytes=services.config.max_upload_bytes)
    entry = await asyncio.to_thread(
        upload_group_artifact,
        services,
        user.id,
        group_id,
        file.filename or "",
        data,
        content_type=file.content_type,
    )
    return RoomFile.model_validate(entry)


@router.get("", summary="List my Bot groups")
def groups(services: Services, user: Owner) -> list[Group]:
    return list_groups(services, user.id)


@router.post("", summary="Create a Bot group", status_code=201)
def create(body: GroupSettings, services: Services, user: Owner) -> Group:
    return create_group(services, user.id, **body.model_dump())


@router.get("/{group_id}", summary="Get a Bot group")
def detail(group_id: str, services: Services, user: Owner) -> Group:
    return Group.from_record(group_row(services, user.id, group_id))


@router.patch("/{group_id}", summary="Change group settings and members")
def edit(group_id: str, body: GroupPatch, services: Services, user: Owner) -> Group:
    return update_group(services, user.id, group_id, body.model_dump(exclude_none=True))


@router.delete("/{group_id}", summary="Delete my Bot group", status_code=204)
def delete(group_id: str, services: Services, user: Owner) -> None:
    group_row(services, user.id, group_id)
    services.repos.bot_group_repo.delete(group_id, user.id)


@router.get("/{group_id}/messages", summary="Read a Bot group timeline")
def messages(
    group_id: str,
    services: Services,
    user: Owner,
    after_id: str | None = Query(
        default=None, description="Return messages following this room message ID."
    ),
) -> list[Message]:
    return list_messages(services, user.id, group_id, after_id=after_id)


@router.post(
    "/{group_id}/read",
    summary="Mark a Bot group read",
    description="Moves my read cursor to the latest room message.",
    status_code=204,
)
def mark_read(group_id: str, services: Services, user: Owner) -> None:
    mark_group_read(services, user.id, group_id)


@router.post(
    "/{group_id}/messages",
    summary="Send a group message and run its recipients",
    description="Mentioned members work in parallel. Reuse request_id to retrieve a turn without dispatching twice.",
)
async def post(
    group_id: str,
    body: RoomInput,
    services: Services,
    user: Owner,
    server: OctopServer = Depends(get_server),
) -> list[Message]:
    assert server.app_runtime is not None
    return await send_message(
        services, server.app_runtime, user, group_id, owner_commands=True, **body.model_dump()
    )


@router.post(
    "/{group_id}/continue",
    summary="Continue a paused hand-off chain",
    description=(
        "Resumes the latest owner message whose hop limit or lack of progress paused it, "
        "with a fresh hop allowance. Returns that turn's messages."
    ),
)
async def continue_room(
    group_id: str, services: Services, user: Owner, server: OctopServer = Depends(get_server)
) -> list[Message]:
    assert server.app_runtime is not None
    return await continue_turn(services, server.app_runtime, user, group_id)


@router.post(
    "/{group_id}/stop",
    summary="Stop all work in a Bot group",
    description=(
        "Stops the group's running turns and open hand-offs and cancels members working "
        "in this group now. Their private chats and other groups are not affected."
    ),
)
async def stop_room(
    group_id: str, services: Services, user: Owner, server: OctopServer = Depends(get_server)
) -> StopResult:
    assert server.app_runtime is not None
    return StopResult(stopped_turns=await stop_group(services, server.app_runtime, user, group_id))


@router.get("/{group_id}/calls", summary="List hand-offs between group members")
def calls(
    group_id: str,
    services: Services,
    user: Owner,
    request_id: Annotated[str | None, Query(max_length=128)] = None,
) -> list[GroupCall]:
    group_row(services, user.id, group_id)
    return [
        GroupCall.model_validate(row)
        for row in services.repos.bot_group_repo.calls(group_id, request_id)
    ]


@router.get("/{group_id}/goal", summary="Read the group Goal and evidence")
def goal(group_id: str, services: Services, user: Owner) -> Goal | None:
    return get_goal(services, user.id, group_id)


@router.put(
    "/{group_id}/goal",
    summary="Set or confirm the group Goal",
    description=(
        "Saving a draft or an active Goal validates its plan (each delivered file needs a "
        "program check). Moving to active starts or resumes it; moving to stopped also "
        "stops the work running in the group."
    ),
)
def save_goal(
    group_id: str,
    body: Goal,
    services: Services,
    user: Owner,
    background_tasks: BackgroundTasks,
    server: OctopServer = Depends(get_server),
) -> Goal:
    prior = get_goal(services, user.id, group_id)
    if body.status == "active" and prior is not None and prior.revision is not None:
        # The administrator's proposed change is decided with /goal/revision first.
        raise OctopError.localized(ErrorCode.THREAD_TURN_ACTIVE)
    if body.status in {"draft", "active"} and (
        issues := draft_issues(
            body, Group.from_record(group_row(services, user.id, group_id)).member_ids
        )
    ):
        raise OctopError.localized(ErrorCode.SLASH_BAD_ARGS, details={"reason": "\n".join(issues)})
    saved = set_goal(services, user.id, group_id, body)
    assert server.app_runtime is not None
    if saved.status == "active" and (prior is None or prior.status != "active"):
        background_tasks.add_task(
            run_confirmed_goal, services, server.app_runtime, user, group_id, saved
        )
    if saved.status == "stopped" and prior is not None and prior.status != "stopped":
        background_tasks.add_task(stop_group, services, server.app_runtime, user, group_id)
    return saved


class RevisionDecision(BaseModel):
    accept: bool = Field(description="True applies the proposed stages and resumes the Goal.")


@router.post(
    "/{group_id}/goal/revision",
    summary="Accept or reject the administrator's proposed Goal change",
    description=(
        "While a Goal runs, the administrator may propose replacing the stages that have not "
        "passed; the Goal pauses until the owner decides. Accepting applies the change and "
        "resumes; rejecting keeps the plan and leaves the Goal paused."
    ),
)
def decide_revision(
    group_id: str,
    body: RevisionDecision,
    services: Services,
    user: Owner,
    background_tasks: BackgroundTasks,
    server: OctopServer = Depends(get_server),
) -> Goal:
    saved = resolve_revision(services, user.id, group_id, accept=body.accept)
    if saved.status == "active":
        assert server.app_runtime is not None
        background_tasks.add_task(
            run_confirmed_goal, services, server.app_runtime, user, group_id, saved
        )
    return saved


@router.get("/{group_id}/memory", summary="Read this group's shared memory")
def memory(group_id: str, services: Services, user: Owner) -> RoomMemory:
    return RoomMemory(text=group_row(services, user.id, group_id)["memory"])


@router.put("/{group_id}/memory", summary="Edit this group's shared memory")
def save_memory(group_id: str, body: RoomMemory, services: Services, user: Owner) -> RoomMemory:
    group_row(services, user.id, group_id)
    services.repos.bot_group_repo.set_memory(group_id, user.id, body.text)
    return body
