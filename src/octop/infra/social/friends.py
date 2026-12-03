"""Lynxce friends and one-to-one chats, used as the signed-in user's own Lynxce account.

Octop stores none of this: friendships, requests, blocks and chat history all live in Lynxce,
which enforces its own rules (verification, cooldowns, limits, blocking). This module shapes
Lynxce's views into Octop's snake_case models, maps Lynxce's error codes to ``FRIEND_*``, and
records every change in the audit log (without message text).
"""

from __future__ import annotations

import asyncio
import base64
import json
import time
from collections.abc import AsyncIterator
from typing import Any, Literal

from pydantic import AliasGenerator, BaseModel, ConfigDict, Field, ValidationError
from pydantic.alias_generators import to_camel

from octop.infra.auth import lynxce_cloud
from octop.infra.db.services import SharedServices
from octop.infra.errors import ErrorCode, OctopError

MAX_IMAGE_BYTES = 20 * 1024 * 1024
REPORT_REASONS = ("骚扰辱骂", "色情低俗", "诈骗广告", "暴力威胁", "其他违规")


class _Lynxce(BaseModel):
    """Read from Lynxce's camelCase JSON; serialized with Octop's snake_case names."""

    model_config = ConfigDict(
        alias_generator=AliasGenerator(validation_alias=to_camel), extra="ignore"
    )


class PeerCard(_Lynxce):
    user_id: str
    display_name: str
    avatar_url: str = ""


class FriendCard(PeerCard):
    same_org: bool = False
    relation: str = Field(
        "none", description="self, friend, pending_out, pending_in or none (Lynxce's view)"
    )
    blocked: bool = False


class Friend(FriendCard):
    remark: str = Field("", description="Only visible to me")
    source: str = Field("", description="How we became friends: phone, qr, link or org")
    created_at: str = ""


class MyCard(PeerCard):
    invite_url: str = Field(description="Share this link; opening it shows my card")
    qr_payload: str = Field(description="Text to encode in my QR code")


class FriendRequest(_Lynxce):
    id: str
    direction: Literal["inbox", "outbox"]
    peer: FriendCard
    message: str = ""
    status: str = Field(description="pending, accepted, rejected or cancelled")
    created_at: str = ""
    handled_at: str | None = None


class SentRequest(_Lynxce):
    request: FriendRequest | None = None
    auto_accepted: bool = Field(
        False,
        description="True when Lynxce made you friends at once (same company, or they had asked you)",
    )


class Attachment(_Lynxce):
    kind: Literal["image"] = "image"
    key: str | None = None
    url: str | None = Field(None, description="Short-lived download address")
    name: str | None = None
    mime_type: str | None = None
    size_bytes: int | None = None
    width: int | None = None
    height: int | None = None


class Message(_Lynxce):
    id: str
    conversation_id: str = Field(validation_alias="groupId")
    sender_id: str
    sender_kind: str = Field(description="user or system")
    sender_name: str = ""
    sender_avatar_url: str = ""
    content: str = ""
    attachments: list[Attachment] = []
    client_message_id: str | None = None
    recalled: bool = False
    created_at: str


class MessagePage(_Lynxce):
    items: list[Message]
    has_more: bool = False


class Member(_Lynxce):
    user_id: str
    display_name: str
    avatar_url: str = ""


class LastMessage(_Lynxce):
    id: str
    preview: str = ""
    sender_name: str = ""
    created_at: str


class Conversation(_Lynxce):
    id: str
    peer: Member | None = None
    last_message: LastMessage | None = None
    unread_count: int = 0
    last_message_at: str | None = None
    created_at: str = ""
    pinned: bool = False
    muted: bool = False


class Unread(BaseModel):
    total: int = Field(description="Unread messages across my friend chats, muted ones excluded")
    friend_requests: int = Field(description="Friend requests waiting for my reply")


class AttachmentUrl(_Lynxce):
    url: str
    expires_at: str | None = None


_CODES: dict[str, ErrorCode] = {
    "self": ErrorCode.FRIEND_SELF,
    "already_friends": ErrorCode.FRIEND_ALREADY,
    "friend_limit": ErrorCode.FRIEND_LIMIT,
    "pending_exists": ErrorCode.FRIEND_PENDING_EXISTS,
    "target_cooldown": ErrorCode.FRIEND_TARGET_COOLDOWN,
    "rejected_cooldown": ErrorCode.FRIEND_REJECTED_COOLDOWN,
    "daily_limit": ErrorCode.FRIEND_DAILY_LIMIT,
    "user_blocked": ErrorCode.FRIEND_BLOCKED,
    "friend_safety": ErrorCode.FRIEND_BLOCKED,
    "user_not_found": ErrorCode.FRIEND_USER_NOT_FOUND,
    "invalid_target": ErrorCode.FRIEND_USER_NOT_FOUND,
    "request_not_found": ErrorCode.FRIEND_REQUEST_GONE,
    "request_not_pending": ErrorCode.FRIEND_REQUEST_GONE,
    "not_friends": ErrorCode.FRIEND_NOT_FRIENDS,
    "invalid_peer": ErrorCode.FRIEND_NOT_FRIENDS,
    "member_not_allowed": ErrorCode.FRIEND_NOT_FRIENDS,
    "recall_forbidden": ErrorCode.FRIEND_RECALL_EXPIRED,
    "already_recalled": ErrorCode.FRIEND_RECALL_EXPIRED,
    "message_not_found": ErrorCode.FRIEND_RECALL_EXPIRED,
    "unsupported_attachment": ErrorCode.FRIEND_ATTACHMENT_INVALID,
    "file_too_large": ErrorCode.FRIEND_ATTACHMENT_INVALID,
    "invalid_attachment": ErrorCode.FRIEND_ATTACHMENT_INVALID,
    "attachment_not_found": ErrorCode.FRIEND_ATTACHMENT_INVALID,
    "attachment_unavailable": ErrorCode.FRIEND_ATTACHMENT_INVALID,
    "group_not_found": ErrorCode.FRIEND_CHAT_NOT_FOUND,
    "not_member": ErrorCode.FRIEND_CHAT_NOT_FOUND,
    "transport_not_supported": ErrorCode.FRIEND_CHAT_NOT_FOUND,
}


def _error(rejected: lynxce_cloud.SocialRejected) -> OctopError:
    code = rejected.code or ""
    if code in _CODES:
        return OctopError.localized(_CODES[code])
    if code.endswith("_rate_limited") or rejected.status == 429:
        return OctopError.localized(ErrorCode.FRIEND_RATE_LIMITED)
    if rejected.status >= 500:
        return OctopError.localized(ErrorCode.NETWORK_ERROR)
    return OctopError.localized(ErrorCode.FRIEND_ACTION_FAILED)


class Friends:
    """One Octop user's Lynxce friends and friend chats."""

    def __init__(self, services: SharedServices, user_id: int, actor: str):
        self._services = services
        self._user_id = user_id
        self._actor = actor

    async def _call(
        self,
        method: str,
        path: str,
        *,
        json_body: dict[str, Any] | None = None,
        params: dict[str, str | int] | None = None,
    ) -> Any:
        try:
            return await lynxce_cloud.social_call(
                self._services, self._user_id, method, path, json=json_body, params=params
            )
        except lynxce_cloud.SocialRejected as exc:
            raise _error(exc) from None

    async def _audit(self, action: str, target: str, **payload: object) -> None:
        await asyncio.to_thread(
            self._services.audit_repo.user_event,
            self._actor,
            "friends." + action,
            target,
            json.dumps(payload, ensure_ascii=False) if payload else None,
        )

    # ---- friends ----

    async def friends(self) -> list[Friend]:
        data = await self._call("GET", "/api/friends")
        return [_parse(Friend, item) for item in _items(data)]

    async def search_phone(self, phone: str) -> FriendCard | None:
        data = await self._call("GET", "/api/friends/search", params={"phone": phone})
        return _parse(FriendCard, data) if isinstance(data, dict) else None

    async def my_card(self) -> MyCard:
        return _parse(MyCard, await self._call("GET", "/api/friends/me/card"))

    async def card(self, user_id: str) -> FriendCard:
        return _parse(FriendCard, await self._call("GET", f"/api/friends/users/{user_id}/card"))

    async def requests(self, box: Literal["inbox", "outbox"]) -> list[FriendRequest]:
        data = await self._call("GET", "/api/friends/requests", params={"box": box})
        return [_parse(FriendRequest, item) for item in _items(data)]

    async def send_request(
        self, to_user_id: str, message: str, source: Literal["phone", "qr", "link"] | None
    ) -> SentRequest:
        body: dict[str, Any] = {"toUserId": to_user_id, "message": message}
        if source:
            body["source"] = source
        data = await self._call("POST", "/api/friends/requests", json_body=body)
        await self._audit("request.send", to_user_id, source=source)
        return _parse(SentRequest, data)

    async def answer_request(self, request_id: str, accept: bool) -> None:
        action = "accept" if accept else "reject"
        await self._call("POST", f"/api/friends/requests/{request_id}/{action}", json_body={})
        await self._audit("request." + action, request_id)

    async def cancel_request(self, request_id: str) -> None:
        await self._call("DELETE", f"/api/friends/requests/{request_id}")
        await self._audit("request.cancel", request_id)

    async def set_remark(self, user_id: str, remark: str) -> Friend:
        data = await self._call("PATCH", f"/api/friends/{user_id}", json_body={"remark": remark})
        await self._audit("remark", user_id)
        return _parse(Friend, data)

    async def remove(self, user_id: str) -> None:
        await self._call("DELETE", f"/api/friends/{user_id}")
        await self._audit("remove", user_id)

    async def blocked(self) -> list[PeerCard]:
        data = await self._call("GET", "/api/friends/blocked")
        return [_parse(PeerCard, item) for item in _items(data)]

    async def block(self, user_id: str) -> None:
        await self._call("POST", f"/api/friends/blocked/{user_id}", json_body={})
        _blocked.pop(self._user_id, None)
        await self._audit("block", user_id)

    async def unblock(self, user_id: str) -> None:
        await self._call("DELETE", f"/api/friends/blocked/{user_id}")
        _blocked.pop(self._user_id, None)
        await self._audit("unblock", user_id)

    async def report(self, user_id: str, reason: str, details: str, message_id: str | None) -> None:
        body: dict[str, Any] = {"userId": user_id, "reason": reason, "details": details}
        if message_id:
            body["messageId"] = message_id
        await self._call("POST", "/api/friends/reports", json_body=body)
        await self._audit("report", user_id, reason=reason, message_id=message_id)

    # ---- one-to-one chats ----

    async def chats(self) -> list[Conversation]:
        data = await self._call("GET", "/api/im/conversations")
        return [
            _parse(Conversation, item)
            for item in _items(data)
            if isinstance(item, dict) and item.get("kind") == "direct"
        ]

    async def open_chat(self, user_id: str) -> Conversation:
        return _parse(Conversation, await self._call("POST", f"/api/im/direct/{user_id}"))

    async def unread(self) -> Unread:
        data = await self._call("GET", "/api/im/unread-summary")
        data = data if isinstance(data, dict) else {}
        direct = {chat.id for chat in await self.chats()}
        total = sum(
            item.get("unreadCount", 0)
            for item in data.get("groups", [])
            if isinstance(item, dict)
            and item.get("groupId") in direct
            and not item.get("muted")
            and isinstance(item.get("unreadCount"), int)
        )
        pending = data.get("friendRequestsPending")
        return Unread(total=total, friend_requests=pending if isinstance(pending, int) else 0)

    async def messages(self, chat_id: str, limit: int, before: str | None) -> MessagePage:
        params: dict[str, str | int] = {"limit": limit}
        if before:
            params["before"] = before
        data = await self._call("GET", f"/api/im/conversations/{chat_id}/messages", params=params)
        return _parse(MessagePage, data)

    async def send(
        self, chat_id: str, content: str, client_message_id: str, images: list[dict[str, Any]]
    ) -> Message:
        """``images`` are uploaded images (key, name, mime_type, size_bytes, width, height)."""
        body: dict[str, Any] = {"content": content, "clientMessageId": client_message_id}
        if images:
            body["attachments"] = [
                {"kind": "image", **{to_camel(name): value for name, value in image.items()}}
                for image in images
            ]
        data = await self._call("POST", f"/api/im/conversations/{chat_id}/messages", json_body=body)
        sent = _parse(Message, data)
        await self._audit("message.send", chat_id, message_id=sent.id, images=len(images))
        return sent

    async def recall(self, chat_id: str, message_id: str) -> None:
        await self._call(
            "POST", f"/api/im/conversations/{chat_id}/messages/{message_id}/recall", json_body={}
        )
        await self._audit("message.recall", chat_id, message_id=message_id)

    async def mark_read(self, chat_id: str, up_to: str | None) -> None:
        body = {"upToMessageId": up_to} if up_to else {}
        await self._call("POST", f"/api/im/conversations/{chat_id}/read", json_body=body)

    async def upload_image(
        self, chat_id: str, name: str, mime_type: str, data: bytes
    ) -> Attachment:
        if not mime_type.startswith("image/") or not 0 < len(data) <= MAX_IMAGE_BYTES:
            raise OctopError.localized(ErrorCode.FRIEND_ATTACHMENT_INVALID)
        body = {
            "name": name,
            "mimeType": mime_type,
            "contentBase64": base64.b64encode(data).decode("ascii"),
        }
        uploaded = await self._call(
            "POST", f"/api/im/conversations/{chat_id}/attachments", json_body=body
        )
        image = _parse(Attachment, uploaded)
        await self._audit("image.upload", chat_id, bytes=len(data))
        return image

    async def attachment_url(self, chat_id: str, key: str) -> AttachmentUrl:
        data = await self._call(
            "GET", f"/api/im/conversations/{chat_id}/attachments/url", params={"key": key}
        )
        return _parse(AttachmentUrl, data)


def _parse[M: BaseModel](model: type[M], data: Any) -> M:
    """Lynxce's view as ``model``; a reply in an unexpected shape is an upstream failure."""
    try:
        return model.model_validate(data)
    except ValidationError:
        raise OctopError.localized(ErrorCode.NETWORK_ERROR) from None


def _items(data: Any) -> list[Any]:
    return data if isinstance(data, list) else []


# One user may keep a few windows open; each holds one upstream Lynxce stream.
MAX_EVENT_STREAMS = 3
_streams: dict[int, int] = {}
_CHAT_EVENTS = {
    "read.updated",
    "conversation.prefs",
    "conversation.hidden",
    "conversation.cleared",
}


async def open_events(services: SharedServices, user_id: int) -> AsyncIterator[str]:
    """This user's friend and chat events as server-sent events, opened before responding."""
    if _streams.get(user_id, 0) >= MAX_EVENT_STREAMS:
        raise OctopError.localized(ErrorCode.FRIEND_RATE_LIMITED)
    try:
        stream = await lynxce_cloud.SocialEvents.open(services, user_id)
    except lynxce_cloud.SocialRejected as exc:
        raise _error(exc) from None
    return _relay(stream, user_id)


async def _relay(stream: lynxce_cloud.SocialEvents, user_id: int) -> AsyncIterator[str]:
    # Counted once relaying starts, so a stream the client never read is not counted.
    _streams[user_id] = _streams.get(user_id, 0) + 1
    try:
        yield ": connected\n\n"
        async for line in stream.lines():
            if not line.startswith("data:"):
                continue
            try:
                event = relay_event(json.loads(line[5:].strip()))
            except (ValueError, TypeError):
                continue
            if event is not None:
                yield "data: " + json.dumps(event, ensure_ascii=False) + "\n\n"
    finally:
        await stream.close()
        left = _streams.get(user_id, 1) - 1
        if left > 0:
            _streams[user_id] = left
        else:
            _streams.pop(user_id, None)


def relay_event(event: Any) -> dict[str, Any] | None:
    """The part of a Lynxce IM event the friend chat needs, in Octop's names; else None."""
    if not isinstance(event, dict):
        return None
    kind = event.get("type")
    chat = event.get("groupId")
    if kind in {"heartbeat", "friend.request", "friend.accepted"}:
        return {"type": kind}
    if not isinstance(chat, str):
        return None
    if kind == "message.created":
        try:
            message = Message.model_validate(event.get("message"))
        except ValueError:
            return None
        return {"type": kind, "conversation_id": chat, "message": message.model_dump()}
    if kind == "message.recalled" and isinstance(event.get("messageId"), str):
        return {"type": kind, "conversation_id": chat, "message_id": event["messageId"]}
    if kind in _CHAT_EVENTS:
        return {"type": kind, "conversation_id": chat}
    if kind == "group.updated" and isinstance(event.get("change"), str):
        return {"type": kind, "conversation_id": chat, "change": event["change"]}
    return None


BLOCKED_TTL_SECONDS = 300
_blocked: dict[int, tuple[float, frozenset[str]]] = {}


async def blocked_ids(services: SharedServices, user_id: int) -> frozenset[str]:
    """Lynxce ids this user blocked, cached for five minutes (empty when Lynxce is unreachable).

    Bot groups hide these people's messages from the user.
    """
    now = time.monotonic()
    cached = _blocked.get(user_id)
    if cached is not None and now - cached[0] < BLOCKED_TTL_SECONDS:
        return cached[1]
    try:
        ids = frozenset(peer.user_id for peer in await Friends(services, user_id, "").blocked())
    except OctopError:
        ids = cached[1] if cached else frozenset()
    _blocked[user_id] = (now, ids)
    return ids
