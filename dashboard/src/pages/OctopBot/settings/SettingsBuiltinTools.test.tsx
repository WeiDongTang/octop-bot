import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SettingsBuiltinTools from "./SettingsBuiltinTools";

const api = vi.hoisted(() => ({ get: vi.fn(), patch: vi.fn(), put: vi.fn() }));
vi.mock("../../../api/modules/agentTools", () => ({ agentToolsApi: api }));
vi.mock("../../../api/modules/octopBot", () => ({
  octopBotApi: {
    workspace: vi.fn(async () => ({
      chief_id: "chief",
      groups: [],
      bots: [
        { agent_id: "chief", name: "Chief" },
        { agent_id: "writer", name: "Writer" },
      ],
    })),
  },
}));
vi.mock("../../../hooks/useCurrentUser", () => ({
  useCurrentUser: () => ({ role: "user", permissions: ["tools"] }),
}));
vi.mock("react-i18next", () => {
  const t = (key: string) => key;
  return { useTranslation: () => ({ t, i18n: { language: "en" } }) };
});
vi.mock("../BotCharacter", () => ({ BotCharacter: () => null }));

const tool = (name: string, category: string, extra = {}) => ({
  name,
  source: "builtin",
  category,
  label: name,
  enabled: true,
  disableable: true,
  ...extra,
});
const tools = [
  tool("web_fetch", "web"),
  tool("browser_use", "web"),
  tool("generate_image", "media"),
  tool("read_file", "filesystem", { disableable: false }),
];

beforeEach(() => {
  vi.clearAllMocks();
  api.get.mockResolvedValue({ tools });
  api.patch.mockResolvedValue({ tools });
  api.put.mockResolvedValue({ tools });
});

function renderPage() {
  render(
    <MemoryRouter>
      <SettingsBuiltinTools />
    </MemoryRouter>,
  );
}

describe("built-in tools per Bot", () => {
  it("starts on the Chief and switches one tool for the chosen Bot", async () => {
    renderPage();
    fireEvent.click(await screen.findByRole("switch", { name: "browser_use" }));
    expect(api.get).toHaveBeenCalledWith("chief");
    expect(api.patch).toHaveBeenCalledWith("chief", "browser_use", {
      enabled: false,
      source: "builtin",
      plugin_id: null,
    });

    fireEvent.click(screen.getByRole("radio", { name: /Writer/ }));
    await screen.findByRole("switch", { name: "browser_use" });
    expect(api.get).toHaveBeenLastCalledWith("writer");
  });

  it("turns a whole group off in one request and keeps required tools on", async () => {
    renderPage();
    const groupSwitches = await screen.findAllByRole("switch", {
      name: "botSettings.tools.groupSwitch",
    });
    fireEvent.click(groupSwitches[0]);
    expect(api.put).toHaveBeenCalledWith("chief", {
      disabled_builtin: ["web_fetch", "browser_use"],
    });
    expect(screen.getByRole("switch", { name: "read_file" })).toBeDisabled();
  });
});
