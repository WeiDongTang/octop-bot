import { afterEach, describe, expect, it, vi } from "vitest";

vi.mock("../api/request", () => ({
  request: vi.fn(),
}));

import { request } from "../api/request";
import {
  clearDirectMediaUrlCache,
  resolveDirectMediaUrl,
} from "./mediaDirectUrl";

afterEach(() => {
  clearDirectMediaUrlCache();
  vi.mocked(request).mockReset();
});

describe("resolveDirectMediaUrl", () => {
  it("resolves and caches direct OSS signed URLs for agent media previews", async () => {
    vi.mocked(request).mockResolvedValueOnce({
      direct: true,
      url: "https://lynxce-aigc.oss-cn-hangzhou.aliyuncs.com/octop-bot/media/1/agents/a1/videos/v1.mp4?sig=1",
      expires_in: 900,
    });

    const preview =
      "/api/agents/a1/media/preview?source=generated%2Fvideos%2Fv1.mp4";
    const first = await resolveDirectMediaUrl(preview);
    const second = await resolveDirectMediaUrl(preview);

    expect(first).toContain("lynxce-aigc.oss-cn-hangzhou.aliyuncs.com");
    expect(second).toBe(first);
    expect(request).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledWith(
      "/agents/a1/media/url?source=generated%2Fvideos%2Fv1.mp4",
    );
  });

  it("returns null when backend falls back to proxied preview or errors", async () => {
    vi.mocked(request).mockResolvedValueOnce({
      direct: false,
      url: "/api/agents/a1/media/preview?source=a.png",
      expires_in: 0,
    });
    expect(
      await resolveDirectMediaUrl("/api/agents/a1/media/preview?source=a.png"),
    ).toBeNull();

    vi.mocked(request).mockRejectedValueOnce(new Error("offline"));
    expect(
      await resolveDirectMediaUrl("/api/agents/a1/media/preview?source=b.png"),
    ).toBeNull();
  });

  it("ignores unrelated URLs without issuing a request", async () => {
    expect(await resolveDirectMediaUrl("/api/avatar/keep")).toBeNull();
    expect(request).not.toHaveBeenCalled();
  });
});
