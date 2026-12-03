"""System push senders: APNs (iOS) and Umeng U-Push (Android, works in mainland China).

Credentials belong to whoever publishes the phone apps and come only from the environment;
with none set, nothing is sent and phones fall back to polling ``user_notifications``.

- APNs: ``OCTOP_PUSH_APNS_KEY_ID``, ``OCTOP_PUSH_APNS_TEAM_ID``, ``OCTOP_PUSH_APNS_KEY_FILE``
  (the ``.p8`` token-auth key), ``OCTOP_PUSH_APNS_BUNDLE_IDS`` (default ``cn.lynxce.octopbot``).
- Umeng: ``OCTOP_PUSH_UMENG_APP_KEY``, ``OCTOP_PUSH_UMENG_MASTER_SECRET``,
  ``OCTOP_PUSH_UMENG_BUNDLE_IDS`` (default ``io.github.alisonxx.octopbot``),
  ``OCTOP_PUSH_UMENG_PRODUCTION`` (default true), ``OCTOP_PUSH_UMENG_CHANNEL_ACTIVITY``
  (the activity vendor channels open; needed for offline delivery on Huawei, Xiaomi, …).
"""

from __future__ import annotations

import hashlib
import json
import logging
import os
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Protocol

import httpx
import jwt

from octop.infra.db.repos.push_devices import PushDevice

logger = logging.getLogger(__name__)

APNS_HOSTS = {
    "production": "https://api.push.apple.com",
    "sandbox": "https://api.sandbox.push.apple.com",
}
# Apple refuses tokens older than an hour and throttles ones renewed faster than every 20 min.
_APNS_JWT_SECONDS = 50 * 60
_APNS_DEAD_REASONS = frozenset({"BadDeviceToken", "DeviceTokenNotForTopic", "Unregistered"})
UMENG_SEND_URL = "https://msgapi.umeng.com/api/send"
# 2064: device token does not exist; 2066: malformed token.
_UMENG_DEAD_CODES = frozenset({"2064", "2066"})


@dataclass(frozen=True)
class PushMessage:
    """What a phone shows, plus the string fields it routes a tap with."""

    title: str
    body: str
    data: dict[str, str]
    #: Groups notifications from one conversation on iOS.
    thread: str = ""


@dataclass(frozen=True)
class SendResult:
    ok: bool
    #: The token is dead; forget it.
    unregister: bool = False
    reason: str = ""


class PushSender(Protocol):
    def handles(self, device: PushDevice) -> bool: ...

    async def send(self, device: PushDevice, message: PushMessage) -> SendResult: ...


def _env_list(name: str, default: str) -> tuple[str, ...]:
    raw = os.environ.get(name, default)
    return tuple(item.strip() for item in raw.split(",") if item.strip())


class ApnsSender:
    """APNs with token-based auth over one long-lived HTTP/2 connection per host."""

    def __init__(
        self,
        *,
        key_id: str,
        team_id: str,
        private_key: str,
        bundle_ids: tuple[str, ...],
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self._key_id = key_id
        self._team_id = team_id
        self._private_key = private_key
        self._bundle_ids = bundle_ids
        self._transport = transport
        self._client: httpx.AsyncClient | None = None
        self._jwt = ""
        self._jwt_at = 0.0

    @classmethod
    def from_env(cls) -> ApnsSender | None:
        key_id = os.environ.get("OCTOP_PUSH_APNS_KEY_ID", "").strip()
        team_id = os.environ.get("OCTOP_PUSH_APNS_TEAM_ID", "").strip()
        key_file = os.environ.get("OCTOP_PUSH_APNS_KEY_FILE", "").strip()
        if not (key_id and team_id and key_file):
            return None
        try:
            private_key = Path(key_file).expanduser().read_text(encoding="utf-8")
        except OSError:
            logger.warning("APNs key file %s is not readable; iOS push is off", key_file)
            return None
        bundle_ids = _env_list("OCTOP_PUSH_APNS_BUNDLE_IDS", "cn.lynxce.octopbot")
        return cls(key_id=key_id, team_id=team_id, private_key=private_key, bundle_ids=bundle_ids)

    def handles(self, device: PushDevice) -> bool:
        return device.platform == "ios" and device.bundle_id in self._bundle_ids

    def _bearer(self) -> str:
        now = time.time()
        if not self._jwt or now - self._jwt_at > _APNS_JWT_SECONDS:
            self._jwt = jwt.encode(
                {"iss": self._team_id, "iat": int(now)},
                self._private_key,
                algorithm="ES256",
                headers={"kid": self._key_id},
            )
            self._jwt_at = now
        return self._jwt

    def _http(self) -> httpx.AsyncClient:
        if self._client is None:
            self._client = httpx.AsyncClient(
                http2=self._transport is None,
                transport=self._transport,
                timeout=10,
                trust_env=False,
            )
        return self._client

    @staticmethod
    def payload(message: PushMessage) -> dict[str, object]:
        aps: dict[str, object] = {
            "alert": {"title": message.title, "body": message.body},
            "sound": "default",
        }
        if message.thread:
            aps["thread-id"] = message.thread
        return {"aps": aps, **message.data}

    async def send(self, device: PushDevice, message: PushMessage) -> SendResult:
        host = APNS_HOSTS.get(device.environment, APNS_HOSTS["production"])
        try:
            response = await self._http().post(
                f"{host}/3/device/{device.token}",
                json=self.payload(message),
                headers={
                    "authorization": f"bearer {self._bearer()}",
                    "apns-topic": device.bundle_id,
                    "apns-push-type": "alert",
                    "apns-priority": "10",
                    "apns-expiration": str(int(time.time()) + 24 * 60 * 60),
                },
            )
        except httpx.HTTPError as exc:
            return SendResult(ok=False, reason=f"apns_network:{type(exc).__name__}")
        if response.status_code == 200:
            return SendResult(ok=True)
        try:
            reason = str(response.json().get("reason") or "")
        except ValueError:
            reason = ""
        dead = response.status_code == 410 or reason in _APNS_DEAD_REASONS
        return SendResult(ok=False, unregister=dead, reason=reason or str(response.status_code))


class UmengSender:
    """Umeng U-Push server API (unicast), signed with the app's master secret."""

    def __init__(
        self,
        *,
        app_key: str,
        master_secret: str,
        bundle_ids: tuple[str, ...],
        production: bool = True,
        channel_activity: str = "",
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self._app_key = app_key
        self._master_secret = master_secret
        self._bundle_ids = bundle_ids
        self._production = production
        self._channel_activity = channel_activity
        self._transport = transport

    @classmethod
    def from_env(cls) -> UmengSender | None:
        app_key = os.environ.get("OCTOP_PUSH_UMENG_APP_KEY", "").strip()
        master_secret = os.environ.get("OCTOP_PUSH_UMENG_MASTER_SECRET", "").strip()
        if not (app_key and master_secret):
            return None
        return cls(
            app_key=app_key,
            master_secret=master_secret,
            bundle_ids=_env_list("OCTOP_PUSH_UMENG_BUNDLE_IDS", "io.github.alisonxx.octopbot"),
            production=os.environ.get("OCTOP_PUSH_UMENG_PRODUCTION", "true").lower() != "false",
            channel_activity=os.environ.get("OCTOP_PUSH_UMENG_CHANNEL_ACTIVITY", "").strip(),
        )

    def handles(self, device: PushDevice) -> bool:
        return device.platform == "android" and device.bundle_id in self._bundle_ids

    def body(self, device: PushDevice, message: PushMessage, now_ms: int) -> str:
        payload: dict[str, object] = {
            "appkey": self._app_key,
            "timestamp": str(now_ms),
            "type": "unicast",
            "device_tokens": device.token,
            "production_mode": "true" if self._production else "false",
            "payload": {
                "display_type": "notification",
                "body": {
                    "ticker": message.title,
                    "title": message.title,
                    "text": message.body,
                    "after_open": "go_app",
                },
                "extra": message.data,
            },
        }
        if self._channel_activity:
            payload["channel_properties"] = {"channel_activity": self._channel_activity}
        return json.dumps(payload, ensure_ascii=False)

    def sign(self, body: str) -> str:
        raw = f"POST{UMENG_SEND_URL}{body}{self._master_secret}"
        return hashlib.md5(raw.encode("utf-8")).hexdigest()  # noqa: S324 - Umeng's signature

    async def send(self, device: PushDevice, message: PushMessage) -> SendResult:
        body = self.body(device, message, int(time.time() * 1000))
        try:
            async with httpx.AsyncClient(
                transport=self._transport, timeout=10, trust_env=False
            ) as client:
                response = await client.post(
                    f"{UMENG_SEND_URL}?sign={self.sign(body)}",
                    content=body.encode("utf-8"),
                    headers={"Content-Type": "application/json"},
                )
        except httpx.HTTPError as exc:
            return SendResult(ok=False, reason=f"umeng_network:{type(exc).__name__}")
        try:
            parsed = response.json()
        except ValueError:
            parsed = {}
        if response.status_code == 200 and parsed.get("ret") == "SUCCESS":
            return SendResult(ok=True)
        data = parsed.get("data") if isinstance(parsed, dict) else None
        code = str(data.get("error_code")) if isinstance(data, dict) else ""
        code = code or f"http_{response.status_code}"
        return SendResult(ok=False, unregister=code in _UMENG_DEAD_CODES, reason=f"umeng_{code}")
