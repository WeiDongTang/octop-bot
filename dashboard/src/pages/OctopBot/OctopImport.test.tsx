import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { beforeEach, describe, expect, it, vi } from "vitest";
import OctopImport from "./OctopImport";

const preview = vi.fn();
const run = vi.fn();

vi.mock("../../api/modules/octopImport", () => ({
  octopImportApi: { preview: () => preview(), run: () => run() },
}));
vi.mock("../../utils/desktopBridge", () => ({
  getDesktopBridge: () => ({}),
  isBotWebClient: () => false,
}));

const found = {
  available: true,
  home: "/Users/me/.octop",
  agents: [
    { agent_id: "A1", name: "Writer", threads: 3, exists: false },
    { agent_id: "A2", name: "Editor", threads: 2, exists: true },
  ],
  providers: ["deepseek"],
};

beforeEach(() => {
  preview.mockReset();
  run.mockReset();
});

describe("OctopImport", () => {
  it("says where it looked when Octop is not installed, and checks again", async () => {
    preview.mockResolvedValue({
      available: false,
      home: "/Users/me/.octop",
      agents: [],
      providers: [],
    });
    render(<OctopImport />);
    expect(
      await screen.findByText("botClient.octopImport.notFound"),
    ).toBeInTheDocument();
    expect(screen.getByText("/Users/me/.octop")).toBeInTheDocument();
    expect(
      screen.queryByRole("button", { name: /botClient.octopImport.action/ }),
    ).not.toBeInTheDocument();

    preview.mockResolvedValue(found);
    await userEvent.click(
      screen.getByRole("button", { name: /botClient.octopImport.recheck/ }),
    );
    expect(
      await screen.findByText("botClient.octopImport.found"),
    ).toBeInTheDocument();
    expect(preview).toHaveBeenCalledTimes(2);
  });

  it("shows why Octop could not be read instead of hiding", async () => {
    preview.mockRejectedValue(new Error("disk I/O error"));
    render(<OctopImport />);
    expect(
      await screen.findByText("botClient.octopImport.loadFailed"),
    ).toBeInTheDocument();
    expect(
      screen.getByRole("button", { name: /botClient.octopImport.recheck/ }),
    ).toBeInTheDocument();
  });

  it("imports after confirming and reports what came in", async () => {
    preview.mockResolvedValue(found);
    run.mockResolvedValue({
      home: found.home,
      providers: ["deepseek"],
      agents: [
        {
          agent_id: "A1",
          name: "Writer",
          status: "imported",
          reason: "",
          detail: "",
          threads: 3,
          channels: 1,
          cron_jobs: 0,
        },
        {
          agent_id: "A2",
          name: "Editor",
          status: "skipped",
          reason: "exists",
          detail: "",
          threads: 0,
          channels: 0,
          cron_jobs: 0,
        },
      ],
    });
    render(<OctopImport />);
    // Only the assistant not imported yet counts.
    expect(
      await screen.findByText("botClient.octopImport.found"),
    ).toBeInTheDocument();

    await userEvent.click(
      screen.getByRole("button", { name: /botClient.octopImport.action/ }),
    );
    expect(
      await screen.findByText("botClient.octopImport.confirmBody"),
    ).toBeInTheDocument();
    const buttons = screen.getAllByRole("button", {
      name: /botClient.octopImport.action/,
    });
    await userEvent.click(buttons[buttons.length - 1]);

    expect(run).toHaveBeenCalledTimes(1);
    expect(
      await screen.findByText("botClient.octopImport.done"),
    ).toBeInTheDocument();
    expect(
      screen.getByText("botClient.octopImport.paused"),
    ).toBeInTheDocument();
    expect(
      screen.getByText("botClient.octopImport.skipped"),
    ).toBeInTheDocument();
    expect(preview).toHaveBeenCalledTimes(2);
  });
});
