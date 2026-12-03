import { fireEvent, render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import SettingsPalette from "./SettingsPalette";

vi.mock("react-i18next", () => {
  const t = (key: string) => key;
  return { useTranslation: () => ({ t }) };
});
vi.mock("../../../context/ThemeContext", () => ({
  useTheme: () => ({ isDark: false, setPreference: vi.fn() }),
}));
vi.mock("../../../api/modules/octopBot", () => ({
  octopBotApi: { workspace: () => Promise.resolve({ bots: [] }) },
}));

function search(desktop: boolean, query: string) {
  const onOpen = vi.fn();
  render(
    <SettingsPalette
      open
      onClose={vi.fn()}
      sections={["general", "appearance"]}
      tabs={{}}
      desktop={desktop}
      onOpen={onOpen}
      onNavigate={vi.fn()}
    />,
  );
  fireEvent.change(screen.getByPlaceholderText("botSettings.searchHint"), {
    target: { value: query },
  });
  return onOpen;
}

describe("SettingsPalette", () => {
  it("finds the Octop import on the desktop app", () => {
    const onOpen = search(true, "导入");
    fireEvent.click(screen.getByText("botClient.octopImport.title"));
    expect(onOpen).toHaveBeenCalledWith({ section: "general", tab: undefined });
  });

  it("does not offer the Octop import elsewhere", () => {
    search(false, "octop import");
    expect(screen.queryByText("botClient.octopImport.title")).toBeNull();
  });
});
