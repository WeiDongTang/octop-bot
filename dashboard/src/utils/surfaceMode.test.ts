import { afterEach, describe, expect, it, vi } from "vitest";
import { surfaceMode, switchSurface } from "./surfaceMode";

describe("surfaceMode", () => {
  afterEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
  });

  it("defaults to the Bot client and remembers classic Agent mode", () => {
    const assign = vi.fn();
    vi.spyOn(window, "location", "get").mockReturnValue({
      ...window.location,
      assign,
    });
    expect(surfaceMode()).toBe("bot");
    switchSurface("classic", "/chat");
    expect(surfaceMode()).toBe("classic");
    expect(assign).toHaveBeenLastCalledWith("/chat");
    switchSurface("bot", "/octop-bot");
    expect(surfaceMode()).toBe("bot");
    expect(assign).toHaveBeenLastCalledWith("/octop-bot");
  });
});
