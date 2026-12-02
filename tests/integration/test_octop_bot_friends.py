"""Friends and friend chats forward only allow-listed Lynxce calls, as the caller's own account."""

import json

import httpx
import pytest

from octop.infra.auth import lynxce_cloud
from octop.infra.server import OctopServer
from octop.infra.social import friends as social

FRIENDS = "/api/octop-bot/friends"
CHATS = "/api/octop-bot/friend-chats"
CLOUD = "/api/octop-bot/cloud/account"
Env = tuple[httpx.AsyncClient, OctopServer, dict[str, str], dict[str, str]]

CARD = {"userId": "u_bob", "displayName": "Bob", "avatarUrl": "", "sameOrg": False}
MESSAGE = {
    "id": "m1",
    "groupId": "c1",
    "senderId": "first",
    "senderKind": "user",
    "senderName": "Me",
    "senderAvatarUrl": "",
    "content": "hi",
    "attachments": [{"kind": "image", "key": "im/c1/a.png", "url": "https://oss.example/a"}],
    "mentions": {"users": [], "agents": []},
    "clientMessageId": "client-0001",
    "recalled": False,
    "createdAt": "2026-12-03T00:00:00Z",
}
EVENTS = [
    {"type": "agent.delta", "groupId": "c1", "messageId": "m0", "agentKey": "a", "delta": "x"},
    {"type": "message.created", "groupId": "c1", "message": MESSAGE},
    {"type": "friend.request", "requestId": "r9", "from": CARD},
]


@pytest.fixture
def lynxce(monkeypatch: pytest.MonkeyPatch) -> list[tuple[str, str, str, object]]:
    """A fake Lynxce: records (account, method, path, body) of every friends / IM call."""
    monkeypatch.setenv("OCTOP_DESKTOP_SHELL", "1")
    monkeypatch.setenv("OCTOP_DESKTOP_PRODUCT", "bot")
    calls: list[tuple[str, str, str, object]] = []

    def upstream(req: httpx.Request) -> httpx.Response:
        assert str(req.url).startswith("https://api.lynxce.cn/")
        assert req.headers["X-Lynxce-Client"] == "web"
        account = req.headers.get("Authorization", "").removeprefix("Bearer secret-")
        path = req.url.path
        body = json.loads(req.content) if req.content else None
        if path == "/api/auth/password-login":
            name = body["account"]
            data: object = {
                "accessToken": "secret-" + name,
                "refreshToken": "refresh-" + name,
                "user": {"id": name},
            }
            return httpx.Response(200, json={"code": 0, "data": data})
        if path == "/api/user/personal-api-keys":
            return httpx.Response(200, json={"code": 0, "data": {"id": "k", "secret": "sk"}})
        calls.append(
            (
                account,
                req.method,
                path + ("?" + req.url.query.decode() if req.url.query else ""),
                body,
            )
        )
        if path == "/api/im/events":
            lines = "".join("data: " + json.dumps(e) + "\n\n" for e in EVENTS)
            return httpx.Response(
                200, text=": hi\n\n" + lines, headers={"content-type": "text/event-stream"}
            )
        if path == "/api/friends/requests" and req.method == "POST" and body["toUserId"] == "dup":
            return httpx.Response(409, json={"error": {"code": "pending_exists", "message": "x"}})
        if path == "/api/friends/blocked/u_bob" and req.method == "POST":
            return httpx.Response(429, json={"error": {"code": "friend_block_rate_limited"}})
        data = {
            "/api/friends": [
                {
                    **CARD,
                    "relation": "friend",
                    "remark": "B",
                    "source": "qr",
                    "createdAt": "t",
                    "phone": "138",
                }
            ],
            "/api/friends/requests": {"request": None, "autoAccepted": True},
            "/api/friends/u_bob": {**CARD, "relation": "friend", "remark": "Bobby"},
            "/api/im/conversations": [
                {
                    "id": "c1",
                    "kind": "direct",
                    "peer": {
                        "userId": "u_bob",
                        "displayName": "Bob",
                        "avatarUrl": "",
                        "role": "member",
                        "joinedAt": "t",
                    },
                    "unreadCount": 2,
                    "createdAt": "t",
                },
                {"id": "g1", "kind": "group", "unreadCount": 5, "createdAt": "t"},
            ],
            "/api/im/unread-summary": {
                "totalUnread": 7,
                "friendRequestsPending": 1,
                "groups": [
                    {"groupId": "c1", "unreadCount": 2, "muted": False},
                    {"groupId": "g1", "unreadCount": 5, "muted": False},
                ],
            },
            "/api/im/conversations/c1/messages": MESSAGE
            if req.method == "POST"
            else {"items": [MESSAGE], "hasMore": False},
        }.get(path, {"ok": True})
        return httpx.Response(200, json={"code": 0, "data": data})

    def client() -> httpx.AsyncClient:
        return httpx.AsyncClient(transport=httpx.MockTransport(upstream))

    monkeypatch.setattr(lynxce_cloud, "_client", client)
    monkeypatch.setattr(lynxce_cloud, "_stream_client", client)
    return calls


async def _sign_in(client: httpx.AsyncClient, auth: dict[str, str], account: str) -> None:
    body = {"account": account, "password": "test-only"}
    (await client.post(CLOUD, headers=auth, json=body)).raise_for_status()


async def test_friends_need_a_lynxce_account(env_admin_alice: Env, lynxce: list) -> None:
    client, _, admin, alice = env_admin_alice
    await _sign_in(client, admin, "first")
    assert (await client.get(FRIENDS + "/status", headers=alice)).json() == {"available": False}
    assert (await client.get(FRIENDS + "/status", headers=admin)).json() == {"available": True}
    denied = await client.get(FRIENDS, headers=alice)
    assert denied.status_code == 403
    assert denied.json()["error"]["code"] == "BOT_CLOUD_ACCOUNT_REQUIRED"
    assert (await client.get(FRIENDS)).status_code == 401
    assert lynxce == []


async def test_friend_routes_act_as_the_callers_account(env_admin_alice: Env, lynxce: list) -> None:
    client, server, admin, alice = env_admin_alice
    await _sign_in(client, admin, "first")
    await _sign_in(client, alice, "second")

    listed = (await client.get(FRIENDS, headers=admin)).json()
    assert listed == [
        {
            "user_id": "u_bob",
            "display_name": "Bob",
            "avatar_url": "",
            "same_org": False,
            "relation": "friend",
            "blocked": False,
            "remark": "B",
            "source": "qr",
            "created_at": "t",
        }
    ]
    sent = await client.post(
        FRIENDS + "/requests", headers=alice, json={"to_user_id": "u_bob", "source": "qr"}
    )
    assert sent.json() == {"request": None, "auto_accepted": True}
    dup = await client.post(FRIENDS + "/requests", headers=alice, json={"to_user_id": "dup"})
    assert dup.status_code == 409 and dup.json()["error"]["code"] == "FRIEND_PENDING_EXISTS"
    limited = await client.post(FRIENDS + "/blocked/u_bob", headers=admin)
    assert limited.status_code == 429 and limited.json()["error"]["code"] == "FRIEND_RATE_LIMITED"
    assert (
        await client.patch(FRIENDS + "/u_bob", headers=admin, json={"remark": " Bobby "})
    ).is_success

    assert lynxce == [
        ("first", "GET", "/api/friends", None),
        (
            "second",
            "POST",
            "/api/friends/requests",
            {"toUserId": "u_bob", "message": "", "source": "qr"},
        ),
        ("second", "POST", "/api/friends/requests", {"toUserId": "dup", "message": ""}),
        ("first", "POST", "/api/friends/blocked/u_bob", {}),
        ("first", "PATCH", "/api/friends/u_bob", {"remark": "Bobby"}),
    ]
    assert server.services is not None
    rows = server.services.audit_repo.query(actor="alice")
    assert [(r.action, r.target) for r in rows if r.action.startswith("friends.")] == [
        ("friends.request.send", "u_bob")
    ]  # the refused request is not recorded; message text never is


@pytest.mark.parametrize(
    ("method", "path"),
    [
        ("GET", FRIENDS + "/users/..%2F..%2Fuser%2Fprofile"),
        ("GET", FRIENDS + "/users/a.b"),
        ("DELETE", FRIENDS + "/" + "x" * 65),
        ("POST", CHATS + "/c1%2Fread/messages"),
        ("GET", FRIENDS + "/search?phone=abc"),
    ],
)
async def test_malformed_ids_never_reach_lynxce(
    env_admin_alice: Env, lynxce: list, method: str, path: str
) -> None:
    client, _, admin, _ = env_admin_alice
    await _sign_in(client, admin, "first")
    response = await client.request(method, path, headers=admin)
    assert response.status_code in {404, 405, 422}
    assert lynxce == []


def test_only_listed_lynxce_operations_are_forwarded() -> None:
    allowed = lynxce_cloud.social_allowed
    assert allowed("GET", "/api/friends", {})
    assert allowed("GET", "/api/im/conversations/c1/messages", {"limit": 30, "before": "m1"})
    assert allowed("POST", "/api/friends/requests/r1/accept", {})
    assert not allowed("GET", "/api/friends/search", {"q": "nick"})
    assert not allowed("GET", "/api/user/profile", {})
    assert not allowed("POST", "/api/im/conversations", {})  # group creation is not offered
    assert not allowed("DELETE", "/api/im/conversations/c1", {})
    assert not allowed("GET", "/api/friends/users/../../user/profile/card", {})
    assert not allowed("POST", "/api/friends", {})


async def test_friend_chats(env_admin_alice: Env, lynxce: list) -> None:
    client, server, admin, _ = env_admin_alice
    await _sign_in(client, admin, "first")
    chats = (await client.get(CHATS, headers=admin)).json()
    assert [chat["id"] for chat in chats] == ["c1"]  # Lynxce app groups stay out
    assert chats[0]["peer"]["user_id"] == "u_bob"
    assert (await client.get(CHATS + "/unread", headers=admin)).json() == {
        "total": 2,
        "friend_requests": 1,
    }
    empty = await client.post(
        CHATS + "/c1/messages",
        headers=admin,
        json={"content": "  ", "client_message_id": "client-0001"},
    )
    assert empty.status_code == 422
    body = {
        "content": "hi",
        "client_message_id": "client-0001",
        "images": [{"key": "im/c1/a.png", "mime_type": "image/png", "size_bytes": 3}],
    }
    sent = (await client.post(CHATS + "/c1/messages", headers=admin, json=body)).json()
    assert sent["conversation_id"] == "c1" and sent["attachments"][0]["key"] == "im/c1/a.png"
    assert lynxce[-1][3] == {
        "content": "hi",
        "clientMessageId": "client-0001",
        "attachments": [
            {"kind": "image", "key": "im/c1/a.png", "mimeType": "image/png", "sizeBytes": 3}
        ],
    }
    text = await client.post(
        CHATS + "/c1/images",
        headers=admin,
        files={"file": ("a.txt", b"hello", "text/plain")},
    )
    assert text.status_code == 400 and text.json()["error"]["code"] == "FRIEND_ATTACHMENT_INVALID"

    async with client.stream("GET", CHATS + "/events", headers=admin) as stream:
        assert stream.headers["content-type"].startswith("text/event-stream")
        events = [
            json.loads(line[5:]) async for line in stream.aiter_lines() if line.startswith("data:")
        ]
    assert [event["type"] for event in events] == ["message.created", "friend.request"]
    assert events[0]["message"]["sender_id"] == "first"
    assert social._streams == {}
    assert server.services is not None
    audited = [
        r
        for r in server.services.audit_repo.query(actor="admin")
        if r.action.startswith("friends.")
    ]
    assert [(r.action, r.target) for r in audited] == [("friends.message.send", "c1")]
    assert "hi" not in (audited[0].payload or "")  # message text is never audited
