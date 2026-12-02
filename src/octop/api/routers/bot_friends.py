"""Octop Bot friends: the signed-in user's Lynxce friends and one-to-one chats with them.

Every route acts as the caller's own Lynxce account (the session this server keeps for them)
and forwards one allow-listed Lynxce operation; Lynxce owns the data and its rules.
"""

from __future__ import annotations

import asyncio
from typing import Annotated, Literal

from fastapi import APIRouter, Depends, File, Path, Query, UploadFile
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, ConfigDict, Field, model_validator

from octop.api.common.bot_desktop import AccountServices, Owner
from octop.infra.auth.lynxce_cloud import has_session
from octop.infra.social import friends as social
from octop.infra.social.friends import (
    Attachment,
    AttachmentUrl,
    Conversation,
    Friend,
    FriendCard,
    FriendRequest,
    Message,
    MessagePage,
    MyCard,
    PeerCard,
    SentRequest,
    Unread,
)

router = APIRouter(prefix="/friends")

LynxceId = Annotated[str, Path(pattern=r"^[A-Za-z0-9_-]{1,64}$")]


def _friends(user: Owner, services: AccountServices) -> social.Friends:
    return social.Friends(services, user.id, user.username)


Friends = Annotated[social.Friends, Depends(_friends)]


class Availability(BaseModel):
    available: bool = Field(description="False until this user signs in with a Lynxce account")


class NewRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    to_user_id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    message: str = Field("", max_length=120)
    source: Literal["phone", "qr", "link"] | None = None


class Remark(BaseModel):
    model_config = ConfigDict(extra="forbid")
    remark: str = Field(max_length=40, description="Empty clears it")


class Report(BaseModel):
    model_config = ConfigDict(extra="forbid")
    user_id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,64}$")
    reason: Literal["骚扰辱骂", "色情低俗", "诈骗广告", "暴力威胁", "其他违规"]
    details: str = Field("", max_length=1000)
    message_id: str | None = Field(None, pattern=r"^[A-Za-z0-9_-]{1,64}$")


class OutgoingImage(BaseModel):
    model_config = ConfigDict(extra="forbid")
    key: str = Field(min_length=1, max_length=500, description="From the upload route")
    name: str | None = Field(None, max_length=200)
    mime_type: str | None = Field(None, max_length=100, pattern=r"^image/[A-Za-z0-9.+-]+$")
    size_bytes: int | None = Field(None, ge=0)
    width: int | None = Field(None, gt=0)
    height: int | None = Field(None, gt=0)


class NewMessage(BaseModel):
    model_config = ConfigDict(extra="forbid")
    content: str = Field("", max_length=4000)
    client_message_id: str = Field(
        pattern=r"^[A-Za-z0-9_-]{8,64}$", description="Retrying with the same id never duplicates"
    )
    images: list[OutgoingImage] = Field(default_factory=list, max_length=9)

    @model_validator(mode="after")
    def _not_empty(self) -> NewMessage:
        if not self.content.strip() and not self.images:
            raise ValueError("a message needs text or an image")
        return self


class ReadUpTo(BaseModel):
    model_config = ConfigDict(extra="forbid")
    up_to_message_id: str | None = Field(None, pattern=r"^[A-Za-z0-9_-]{1,64}$")


class Done(BaseModel):
    ok: bool = True


@router.get(
    "/status",
    summary="Whether friends are available to me",
    description="Friends need a Lynxce account; local desktop accounts without one see False.",
)
async def status(user: Owner, services: AccountServices) -> Availability:
    return Availability(available=await asyncio.to_thread(has_session, services, user.id))


@router.get("", summary="List my Lynxce friends")
async def list_friends(friends: Friends) -> list[Friend]:
    return await friends.friends()


@router.get(
    "/search",
    summary="Find a Lynxce account by phone number",
    description="Exact match only. Returns null when no account matches; never reveals the number's owner otherwise.",
)
async def search(
    friends: Friends, phone: Annotated[str, Query(pattern=r"^\+?[0-9 -]{5,20}$")]
) -> FriendCard | None:
    return await friends.search_phone(phone)


@router.get("/me/card", summary="My friend card, invite link and QR payload")
async def my_card(friends: Friends) -> MyCard:
    return await friends.my_card()


@router.get("/users/{user_id}", summary="Someone's friend card and how they relate to me")
async def card(user_id: LynxceId, friends: Friends) -> FriendCard:
    return await friends.card(user_id)


@router.get("/requests", summary="Friend requests I received or sent")
async def requests(
    friends: Friends, box: Literal["inbox", "outbox"] = "inbox"
) -> list[FriendRequest]:
    return await friends.requests(box)


@router.post(
    "/requests",
    summary="Ask someone to be my friend",
    description="Lynxce applies its own limits (30 a day, 24 h per person, 7 days after a refusal).",
)
async def send_request(body: NewRequest, friends: Friends) -> SentRequest:
    return await friends.send_request(body.to_user_id, body.message.strip(), body.source)


@router.post("/requests/{request_id}/accept", summary="Accept a friend request")
async def accept(request_id: LynxceId, friends: Friends) -> Done:
    await friends.answer_request(request_id, accept=True)
    return Done()


@router.post("/requests/{request_id}/reject", summary="Decline a friend request")
async def reject(request_id: LynxceId, friends: Friends) -> Done:
    await friends.answer_request(request_id, accept=False)
    return Done()


@router.delete("/requests/{request_id}", summary="Withdraw a friend request I sent")
async def cancel(request_id: LynxceId, friends: Friends) -> Done:
    await friends.cancel_request(request_id)
    return Done()


@router.get("/blocked", summary="People I blocked")
async def blocked(friends: Friends) -> list[PeerCard]:
    return await friends.blocked()


@router.post(
    "/blocked/{user_id}",
    summary="Block someone",
    description="Blocks requests and chats both ways and withdraws pending requests.",
)
async def block(user_id: LynxceId, friends: Friends) -> Done:
    await friends.block(user_id)
    return Done()


@router.delete("/blocked/{user_id}", summary="Unblock someone")
async def unblock(user_id: LynxceId, friends: Friends) -> Done:
    await friends.unblock(user_id)
    return Done()


@router.post("/reports", summary="Report someone to Lynxce")
async def report(body: Report, friends: Friends) -> Done:
    await friends.report(body.user_id, body.reason, body.details.strip(), body.message_id)
    return Done()


@router.patch("/{user_id}", summary="Set my private remark for a friend")
async def remark(user_id: LynxceId, body: Remark, friends: Friends) -> Friend:
    return await friends.set_remark(user_id, body.remark.strip())


@router.delete(
    "/{user_id}",
    summary="Remove a friend",
    description="Removes the friendship both ways; earlier chat history is kept.",
)
async def remove(user_id: LynxceId, friends: Friends) -> Done:
    await friends.remove(user_id)
    return Done()


# ---- one-to-one chats (Lynxce IM; the same chats as in the Lynxce app) ----

chats = APIRouter(prefix="/friend-chats")


@chats.get("", summary="List my one-to-one chats with friends, newest first")
async def list_chats(friends: Friends) -> list[Conversation]:
    return await friends.chats()


@chats.get("/unread", summary="Unread friend messages and pending friend requests")
async def unread(friends: Friends) -> Unread:
    return await friends.unread()


@chats.get(
    "/events",
    summary="Stream my friend chat events",
    description="Server-sent events relayed from Lynxce: message.created, message.recalled, read.updated, conversation.*, group.updated, friend.request, friend.accepted, heartbeat. Reconnect when it ends; poll the list routes meanwhile.",
    response_class=StreamingResponse,
)
async def events(user: Owner, services: AccountServices) -> StreamingResponse:
    stream = await social.open_events(services, user.id)
    return StreamingResponse(
        stream,
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@chats.post("/with/{user_id}", summary="Open (or create) my chat with a friend")
async def open_chat(user_id: LynxceId, friends: Friends) -> Conversation:
    return await friends.open_chat(user_id)


@chats.get("/{chat_id}/messages", summary="Read a page of messages, newest first")
async def messages(
    chat_id: LynxceId,
    friends: Friends,
    limit: Annotated[int, Query(ge=1, le=100)] = 30,
    before: Annotated[str | None, Query(pattern=r"^[A-Za-z0-9_-]{1,64}$")] = None,
) -> MessagePage:
    return await friends.messages(chat_id, limit, before)


@chats.post("/{chat_id}/messages", summary="Send text and images to a friend")
async def send(chat_id: LynxceId, body: NewMessage, friends: Friends) -> Message:
    images = [image.model_dump(exclude_none=True) for image in body.images]
    return await friends.send(chat_id, body.content, body.client_message_id, images)


@chats.post(
    "/{chat_id}/messages/{message_id}/recall", summary="Unsend my message (within 2 minutes)"
)
async def recall(chat_id: LynxceId, message_id: LynxceId, friends: Friends) -> Done:
    await friends.recall(chat_id, message_id)
    return Done()


@chats.post("/{chat_id}/read", summary="Mark the chat read up to a message (or all)")
async def mark_read(chat_id: LynxceId, body: ReadUpTo, friends: Friends) -> Done:
    await friends.mark_read(chat_id, body.up_to_message_id)
    return Done()


@chats.post(
    "/{chat_id}/images",
    summary="Upload an image to send in this chat",
    description="Images only, up to 20 MB. Send the returned key with the next message.",
)
async def upload_image(
    chat_id: LynxceId,
    friends: Friends,
    file: UploadFile = File(...),  # noqa: B008
) -> Attachment:
    data = await file.read(social.MAX_IMAGE_BYTES + 1)
    name = (file.filename or "image")[-200:]
    return await friends.upload_image(chat_id, name, file.content_type or "", data)


@chats.get("/{chat_id}/images/url", summary="A fresh download address for an image")
async def image_url(
    chat_id: LynxceId,
    friends: Friends,
    key: Annotated[str, Query(min_length=1, max_length=500)],
) -> AttachmentUrl:
    return await friends.attachment_url(chat_id, key)
