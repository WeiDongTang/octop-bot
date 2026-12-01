"""Verify cloud-mode raw OSS storage for media, attachments, Range preview, and Bot groups."""

from __future__ import annotations

from pathlib import Path
from typing import Any

import httpx
import pytest
from tests.support.app import ensure_control_plane_bound
from tests.support.auth import bearer, bootstrap_admin, login

from octop.api.app import build_app
from octop.infra.bot_groups.service import create_group
from octop.infra.cloud.bot_cloud import files as cloud_files
from octop.infra.server import OctopServer

ENV = {
    "OCTOP_BOT_CLOUD": "1",
    "OCTOP_FILE_STORE_BUCKET": "lynxce-aigc",
    "OCTOP_FILE_STORE_ACCESS_KEY_ID": "AKID",
    "OCTOP_FILE_STORE_SECRET_ACCESS_KEY": "secret",
    "OCTOP_FILE_STORE_ENDPOINT": "https://oss-cn-hangzhou.aliyuncs.com",
    "OCTOP_FILE_STORE_PREFIX": "octop-bot",
}


class MemoryOSS:
    def __init__(self) -> None:
        self.objects: dict[str, tuple[bytes, str]] = {}
        self.head_calls: list[str] = []
        self.get_calls: list[str] = []
        self.put_calls: list[str] = []

    def put_object(self, **kwargs: Any) -> dict[str, Any]:
        key = kwargs["Key"]
        self.put_calls.append(key)
        self.objects[key] = (bytes(kwargs["Body"]), str(kwargs.get("ContentType") or ""))
        return {"ETag": '"etag-oss"'}

    def head_object(self, *, Bucket: str, Key: str) -> dict[str, Any]:  # noqa: N803
        del Bucket
        self.head_calls.append(Key)
        if Key not in self.objects:
            err: Any = Exception("not found")
            err.response = {"Error": {"Code": "404"}, "ResponseMetadata": {"HTTPStatusCode": 404}}
            raise err
        body, ct = self.objects[Key]
        return {"ContentLength": len(body), "ContentType": ct, "ETag": '"etag-oss"'}

    def get_object(self, *, Bucket: str, Key: str) -> dict[str, Any]:  # noqa: N803
        del Bucket
        self.get_calls.append(Key)
        if Key not in self.objects:
            err: Any = Exception("not found")
            err.response = {
                "Error": {"Code": "NoSuchKey"},
                "ResponseMetadata": {"HTTPStatusCode": 404},
            }
            raise err
        body, ct = self.objects[Key]
        return {"Body": body, "ContentType": ct}

    def delete_object(self, *, Bucket: str, Key: str) -> dict[str, Any]:  # noqa: N803
        del Bucket
        self.objects.pop(Key, None)
        return {}

    def list_objects_v2(
        self,
        *,
        Bucket: str,  # noqa: N803
        Prefix: str,  # noqa: N803
        Delimiter: str = "/",  # noqa: N803
        MaxKeys: int = 1000,  # noqa: N803
    ) -> dict[str, Any]:
        del Bucket, Delimiter, MaxKeys
        prefixes: set[str] = set()
        contents: list[dict[str, Any]] = []
        for key, (body, _ct) in sorted(self.objects.items()):
            if not key.startswith(Prefix):
                continue
            rest = key[len(Prefix) :]
            if "/" in rest:
                prefixes.add(Prefix + rest.split("/", 1)[0] + "/")
            elif rest:
                contents.append({"Key": key, "Size": len(body)})
        return {
            "CommonPrefixes": [{"Prefix": p} for p in sorted(prefixes)],
            "Contents": contents,
            "IsTruncated": False,
        }

    def generate_presigned_url(
        self,
        op: str,
        *,
        Params: dict[str, Any],  # noqa: N803
        ExpiresIn: int,  # noqa: N803
    ) -> str:
        assert op == "get_object"
        cd = Params.get("ResponseContentDisposition", "")
        return f"https://oss-signed.example.com/{Params['Key']}?cd={cd}&ttl={ExpiresIn}"


async def test_cloud_raw_oss_media_url_range_head_download_link_and_group_files(
    tmp_path: Path, monkeypatch: pytest.MonkeyPatch
) -> None:
    oss = MemoryOSS()
    for k, v in ENV.items():
        monkeypatch.setenv(k, v)
    monkeypatch.setattr(cloud_files, "_client", lambda _cfg: oss)
    monkeypatch.setattr(cloud_files, "_signing_client", lambda _cfg: oss)

    srv = OctopServer(home=tmp_path)
    await srv.start()
    await ensure_control_plane_bound(srv)
    app = build_app(srv)
    try:
        async with httpx.AsyncClient(
            transport=httpx.ASGITransport(app=app), base_url="http://testserver"
        ) as client:
            await bootstrap_admin(client, tmp_path)
            token = await login(client)
            headers = bearer(token)
            assert srv.services is not None
            me = srv.services.user_repo.get_by_username("admin")
            assert me is not None
            uid = me.id

            # Create an agent owned by admin and seed a raw OSS video object for it.
            aid = "botmedia1"
            srv.services.agent_repo.create(agent_id=aid, user_id=uid, name="MediaBot")
            mp4 = b"\x00\x00\x00\x18ftypmp42" + b"ABCDEFGH" * 4
            cfg = cloud_files.require_config()
            video_key = cloud_files.agent_media_key(cfg, uid, aid, "generated/videos/demo.mp4")
            oss.objects[video_key] = (mp4, "video/mp4")

            # 1) Direct signed OSS URL for video preview (zero bytes read).
            url_res = await client.get(
                f"/api/agents/{aid}/media/url",
                params={"source": "generated/videos/demo.mp4"},
                headers=headers,
            )
            assert url_res.status_code == 200, url_res.text
            url_body = url_res.json()
            assert url_body["direct"] is True
            assert url_body["size"] == len(mp4)
            assert url_body["content_type"] == "video/mp4"
            assert url_body["url"].startswith(
                f"https://oss-signed.example.com/{video_key}?cd=inline"
            )
            assert oss.get_calls == []

            # 2) HEAD /workspace/download uses head_object (zero bytes downloaded).
            head_res = await client.head(
                f"/api/agents/{aid}/workspace/download",
                params={"path": "generated/videos/demo.mp4"},
                headers=headers,
            )
            assert head_res.status_code == 200
            assert head_res.headers["content-length"] == str(len(mp4))
            assert oss.get_calls == []

            # 3) POST /workspace/download-link signs raw OSS object in-place (zero re-upload!).
            dl_res = await client.post(
                f"/api/agents/{aid}/workspace/download-link",
                params={"path": "generated/videos/demo.mp4"},
                headers=headers,
            )
            assert dl_res.status_code == 200, dl_res.text
            assert dl_res.json()["url"].startswith(
                f"https://oss-signed.example.com/{video_key}?cd=attachment"
            )
            assert oss.put_calls == []

            # 4) Fallback /media/preview supports HTTP 206 Range and 304 ETag!
            range_res = await client.get(
                f"/api/agents/{aid}/media/preview",
                params={"source": "generated/videos/demo.mp4"},
                headers={**headers, "Range": "bytes=0-7"},
            )
            assert range_res.status_code == 206
            assert range_res.content == mp4[:8]
            assert range_res.headers["content-range"] == f"bytes 0-7/{len(mp4)}"
            assert range_res.headers["accept-ranges"] == "bytes"
            etag = range_res.headers["etag"]

            not_mod = await client.get(
                f"/api/agents/{aid}/media/preview",
                params={"source": "generated/videos/demo.mp4"},
                headers={**headers, "If-None-Match": etag},
            )
            assert not_mod.status_code == 304

            # 5) Bot Group upload/list/file-url/download all go straight to OSS (NOT local disk!).
            group = create_group(srv.services, uid, name="Design Room", admin_id=aid, member_ids=[])
            up_res = await client.post(
                f"/api/octop-bot/groups/{group.group_id}/files",
                files={"file": ("brief.png", b"\x89PNGDATA", "image/png")},
                headers=headers,
            )
            assert up_res.status_code == 201, up_res.text
            rel_path = up_res.json()["path"]
            expected_group_key = cloud_files.group_artifact_key(cfg, uid, group.group_id, rel_path)
            assert expected_group_key in oss.objects
            assert not (tmp_path / "bot-groups" / str(uid) / group.group_id / rel_path).exists()

            list_res = await client.get(
                f"/api/octop-bot/groups/{group.group_id}/files",
                params={"path": "inbound"},
                headers=headers,
            )
            assert list_res.status_code == 200 and len(list_res.json()) == 1

            gurl_res = await client.get(
                f"/api/octop-bot/groups/{group.group_id}/file-url",
                params={"path": rel_path, "disposition": "inline"},
                headers=headers,
            )
            assert gurl_res.status_code == 200
            assert gurl_res.json()["direct"] is True
            assert expected_group_key in gurl_res.json()["url"]

            gdl_res = await client.get(
                f"/api/octop-bot/groups/{group.group_id}/file",
                params={"path": rel_path},
                headers=headers,
            )
            assert gdl_res.status_code == 200 and gdl_res.content == b"\x89PNGDATA"
    finally:
        await srv.stop()
