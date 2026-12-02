import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SettingsApi from "./SettingsApi";

const api = vi.hoisted(() => ({
  list: vi.fn(),
  create: vi.fn(),
  update: vi.fn(),
  revoke: vi.fn(),
}));
vi.mock("../../../api/modules/apiTokens", () => ({ apiTokensApi: api }));
vi.mock("../../../api/modules/octopBot", () => ({
  octopBotApi: {
    workspace: vi.fn(async () => ({
      chief_id: "chief",
      groups: [],
      bots: [{ agent_id: "chief", name: "Chief" }],
    })),
  },
}));
vi.mock("../../../hooks/useServerTimezone", () => ({
  useServerTimezone: () => "UTC",
}));
vi.mock("react-i18next", () => {
  const t = (key: string) => key;
  return { useTranslation: () => ({ t, i18n: { language: "en" } }) };
});

const token = {
  token_id: "T1",
  name: "Report script",
  prefix: "octb_T1…",
  scopes: ["read"],
  agent_ids: null,
  expires_at: null,
  last_used_at: null,
  paused: false,
  created_at: 1,
};

beforeEach(() => {
  vi.clearAllMocks();
  api.list.mockResolvedValue([token]);
  api.update.mockResolvedValue(token);
  api.create.mockResolvedValue({
    ...token,
    token_id: "T2",
    token: "octb_T2_secret",
  });
});

describe("API tokens page", () => {
  it("lists tokens and pauses one", async () => {
    render(<SettingsApi />);
    expect(await screen.findByText("Report script")).toBeInTheDocument();
    fireEvent.click(
      screen.getByRole("switch", { name: "botSettings.api.active" }),
    );
    await waitFor(() =>
      expect(api.update).toHaveBeenCalledWith("T1", { paused: true }),
    );
  });

  it("creates a read token for every Bot and shows the token once", async () => {
    render(<SettingsApi />);
    fireEvent.click(
      await screen.findByRole("button", { name: /botSettings.api.create/ }),
    );
    fireEvent.change(
      await screen.findByPlaceholderText("botSettings.api.namePlaceholder"),
      {
        target: { value: "CI" },
      },
    );
    fireEvent.click(
      screen.getByRole("button", { name: "botSettings.api.createOk" }),
    );
    await waitFor(() =>
      expect(api.create).toHaveBeenCalledWith({
        name: "CI",
        scopes: ["read"],
        agent_ids: null,
        expires_in_days: 90,
      }),
    );
    expect(await screen.findByText("octb_T2_secret")).toBeInTheDocument();
  });
});
