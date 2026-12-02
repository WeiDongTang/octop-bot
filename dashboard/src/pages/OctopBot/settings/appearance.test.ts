import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const api = vi.hoisted(() => ({
  preferencesApi: { get: vi.fn(), patch: vi.fn() },
}));
vi.mock("../../../api/modules/preferences", () => api);

async function freshModule() {
  vi.resetModules();
  return import("./appearance");
}

beforeEach(() => {
  localStorage.clear();
  vi.useFakeTimers();
  api.preferencesApi.patch.mockReset().mockResolvedValue({});
  api.preferencesApi.get.mockReset();
});
afterEach(() => {
  vi.useRealTimers();
  document.documentElement.removeAttribute("style");
});

describe("Bot appearance", () => {
  it("applies the look as html attributes and variables, and undoes it", async () => {
    const { applyBotLook, DEFAULT_LOOK } = await freshModule();
    const root = document.createElement("html");
    const undo = applyBotLook(
      {
        ...DEFAULT_LOOK,
        theme: "paper",
        accent: "#2f6fde",
        textSize: 17,
        density: "compact",
        messageLayout: "bubble",
        showThinking: false,
        motion: "none",
      },
      root,
    );
    expect(root.getAttribute("data-bot-theme")).toBe("paper");
    expect(root.getAttribute("data-bot-density")).toBe("compact");
    expect(root.getAttribute("data-bot-messages")).toBe("bubble");
    expect(root.getAttribute("data-bot-thinking")).toBe("hidden");
    expect(root.getAttribute("data-bot-motion")).toBe("none");
    expect(root.hasAttribute("data-bot-accent")).toBe(true);
    expect(root.style.getPropertyValue("--bot-text-size")).toBe("17px");
    expect(root.style.getPropertyValue("--bot-user-accent")).toBe("#2f6fde");
    undo();
    expect(root.getAttribute("data-bot-theme")).toBeNull();
    expect(root.style.getPropertyValue("--bot-user-accent")).toBe("");
  });

  it("leaves the default look without attributes", async () => {
    const { applyBotLook, DEFAULT_LOOK } = await freshModule();
    const root = document.createElement("html");
    applyBotLook({ ...DEFAULT_LOOK, motion: "full" }, root);
    expect(
      root.getAttributeNames().filter((n) => n.startsWith("data-bot")),
    ).toEqual([]);
  });

  it("saves only what differs from the default, once per burst of changes", async () => {
    const { setBotLook, getBotLook } = await freshModule();
    setBotLook({ textSize: 15 });
    setBotLook({ textSize: 16 });
    setBotLook({ theme: "ink" });
    expect(getBotLook().textSize).toBe(16);
    expect(api.preferencesApi.patch).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(500);
    expect(api.preferencesApi.patch).toHaveBeenCalledTimes(1);
    expect(api.preferencesApi.patch).toHaveBeenCalledWith({
      bot_appearance: { theme: "ink", text_size: 16 },
    });
    // The device cache keeps it for the next launch.
    const next = await freshModule();
    expect(next.getBotLook().theme).toBe("ink");

    next.setBotLook(null);
    await vi.advanceTimersByTimeAsync(500);
    expect(api.preferencesApi.patch).toHaveBeenLastCalledWith({
      bot_appearance: null,
    });
    expect(localStorage.getItem("octop:bot-appearance")).toBeNull();
  });

  it("takes the account's look unless a change is still being saved", async () => {
    const { loadBotLook, getBotLook, setBotLook } = await freshModule();
    api.preferencesApi.get.mockResolvedValue({
      bot_appearance: { theme: "midnight", show_thinking: false },
    });
    await loadBotLook();
    expect(getBotLook()).toMatchObject({
      theme: "midnight",
      showThinking: false,
    });

    setBotLook({ theme: "paper" });
    await loadBotLook();
    expect(getBotLook().theme).toBe("paper");
  });

  it("picks readable ink for an accent", async () => {
    const { inkOn } = await freshModule();
    expect(inkOn("#ffe066")).toBe("#111111");
    expect(inkOn("#2f6fde")).toBe("#ffffff");
  });
});
