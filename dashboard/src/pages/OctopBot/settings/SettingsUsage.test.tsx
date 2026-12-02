import { fireEvent, render, screen, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { UsageSeries, UsageSplit } from "../../../api/modules/botUsage";
import SettingsUsage from "./SettingsUsage";

const api = vi.hoisted(() => ({ getUsageSeries: vi.fn() }));
vi.mock("../../../api/modules/botUsage", () => api);
vi.mock("react-i18next", () => {
  const t = (key: string, data?: { name?: string }) =>
    key + (data?.name ? ":" + data.name : "");
  return { useTranslation: () => ({ t, i18n: { language: "en" } }) };
});
vi.mock("../useLynxceCredits", async (original) => ({
  ...(await original<typeof import("../useLynxceCredits")>()),
  useLynxceCredits: () => ({
    status: "ready",
    wallet: { credits: 480, source: "cloud", account_id: "member" },
  }),
}));
vi.mock("../CreditsWidgets", () => ({
  useRecharge: () => ({ recharge: vi.fn(), opening: false }),
}));
vi.mock("../ModelName", () => ({
  default: ({ id }: { id: string }) => <span>{id}</span>,
}));

const totals = (total: number, calls = 10, hit = 50) => ({
  input_tokens: total - 100,
  cache_read_tokens: 0,
  output_tokens: 100,
  total_tokens: total,
  model_calls: calls,
  turns: calls,
  cache_hit_percent: hit,
});

function series(split: UsageSplit | undefined, agentId?: string): UsageSeries {
  const keys =
    split === "agent"
      ? [
          { key: "writer", label: "Writer", total_tokens: 900, model_calls: 6 },
          { key: "chief", label: "Chief", total_tokens: 300, model_calls: 4 },
        ]
      : split === "model"
      ? [{ key: "auto", label: "auto", total_tokens: 1200, model_calls: 10 }]
      : split === "source"
      ? [
          { key: "chat", label: "chat", total_tokens: 1000, model_calls: 8 },
          {
            key: "mystery",
            label: "mystery",
            total_tokens: 200,
            model_calls: 2,
          },
        ]
      : [];
  return {
    window: "last_30d",
    range_start: 0,
    range_end: 1,
    bucket: "day",
    split: split ?? null,
    timezone: "UTC",
    totals: totals(agentId ? 900 : 1200),
    previous: totals(1000, 10, 40),
    keys,
    points: [
      {
        key: "2026-12-01",
        start: 0,
        total_tokens: 1200,
        model_calls: 10,
        values: Object.fromEntries(keys.map((k) => [k.key, k.total_tokens])),
      },
    ],
  };
}

beforeEach(() => {
  api.getUsageSeries.mockReset();
  api.getUsageSeries.mockImplementation(
    async (options: { split?: UsageSplit; agentId?: string }) =>
      series(options.split, options.agentId),
  );
});

describe("settings usage", () => {
  it("shows totals against the previous period and ranks Bots and models", async () => {
    render(<SettingsUsage />);
    expect(
      await screen.findByRole("button", { name: /Writer/ }),
    ).toBeInTheDocument();
    expect(screen.getByText("480")).toBeInTheDocument();
    // 1200 against 1000 tokens before.
    expect(
      screen.getAllByText(
        (_, el) => el?.textContent === "botSettings.usage.vsPrevious ↑ 20%",
      ),
    ).not.toHaveLength(0);
    // Cache hits move in points, without an up-is-bad colour.
    const cache = screen.getByText(
      "botSettings.usage.vsPrevious ↑ 10botSettings.usage.points",
      {
        normalizer: (s) => s.replace(/\s+/g, " ").trim(),
        exact: false,
      },
    );
    expect(cache).not.toHaveAttribute("data-direction");
    expect(api.getUsageSeries).toHaveBeenCalledWith({
      window: "last_30d",
      bucket: "day",
      split: "agent",
      agentId: undefined,
    });
  });

  it("focuses on one Bot and ranks its models and purposes", async () => {
    render(<SettingsUsage />);
    fireEvent.click(await screen.findByRole("button", { name: /Writer/ }));
    expect(
      await screen.findByText("botSettings.usage.focus:Writer"),
    ).toBeInTheDocument();
    expect(api.getUsageSeries).toHaveBeenCalledWith({
      window: "last_30d",
      bucket: "day",
      split: "source",
      agentId: "writer",
    });
    const purposes = await screen.findByRole("heading", {
      name: "botSettings.usage.bySource",
    });
    const card = within(purposes.parentElement as HTMLElement);
    expect(
      card.getByText("botSettings.usage.sources.chat"),
    ).toBeInTheDocument();
    expect(
      card.getByText("botSettings.usage.sources.other"),
    ).toBeInTheDocument();
    fireEvent.click(
      screen.getByRole("button", { name: "botSettings.usage.clearFocus" }),
    );
    expect(
      await screen.findByText("botSettings.usage.byBot"),
    ).toBeInTheDocument();
  });

  it("asks for hourly buckets over the last day", async () => {
    render(<SettingsUsage />);
    await screen.findByRole("button", { name: /Writer/ });
    fireEvent.click(screen.getByText("botSettings.usage.ranges.24h"));
    await vi.waitFor(() =>
      expect(api.getUsageSeries).toHaveBeenCalledWith({
        window: "last_24h",
        bucket: "hour",
        split: "agent",
        agentId: undefined,
      }),
    );
  });
});
