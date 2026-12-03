import {
  useEffect,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent,
} from "react";
import { Modal } from "antd";
import {
  ArrowLeftRight,
  Bot,
  CornerDownLeft,
  MessagesSquare,
  Moon,
  Search,
  Sun,
  type LucideIcon,
} from "lucide-react";
import { useTranslation } from "react-i18next";
import { octopBotApi, type BotWorkspace } from "../../../api/modules/octopBot";
import { useTheme } from "../../../context/ThemeContext";
import {
  BOT_HOME,
  type BotSettingsSection,
} from "../../../utils/botClientRoute";
import { switchSurface } from "../../../utils/surfaceMode";
import {
  SEARCH_ITEMS,
  SECTION_ICONS,
  SECTION_KEYWORDS,
  TAB_KEYWORDS,
  type SettingsTab,
} from "./settingsModel";
import styles from "./SettingsCenter.module.less";

export interface PaletteTarget {
  section: BotSettingsSection;
  tab?: string;
}

interface Result {
  id: string;
  group: "settings" | "bots" | "actions";
  label: string;
  hint?: string;
  icon: LucideIcon;
  haystack: string;
  run: () => void;
}

export default function SettingsPalette({
  open,
  onClose,
  sections,
  tabs,
  desktop = false,
  onOpen,
  onNavigate,
}: {
  open: boolean;
  onClose: () => void;
  /** Sections this person can open, in nav order. */
  sections: BotSettingsSection[];
  /** Tabs each tabbed section shows them. */
  tabs: Partial<Record<BotSettingsSection, SettingsTab[]>>;
  /** The desktop app's own local server: desktop-only entries are offered. */
  desktop?: boolean;
  onOpen: (target: PaletteTarget) => void;
  onNavigate: (path: string) => void;
}) {
  const { t } = useTranslation();
  const { isDark, setPreference } = useTheme();
  const [query, setQuery] = useState("");
  const [active, setActive] = useState(0);
  const [workspace, setWorkspace] = useState<BotWorkspace | null>(null);
  const input = useRef<HTMLInputElement>(null);
  // The dialog grabs focus as it opens; take it back on the next frame so the
  // first keystrokes land in the search field, not after the open animation.
  useEffect(() => {
    if (!open) return;
    const frame = requestAnimationFrame(() => input.current?.focus());
    return () => cancelAnimationFrame(frame);
  }, [open]);

  useEffect(() => {
    if (!open) return;
    setQuery("");
    setActive(0);
    let live = true;
    octopBotApi.workspace().then(
      (value) => live && setWorkspace(value),
      () => undefined,
    );
    return () => {
      live = false;
    };
  }, [open]);

  const all = useMemo<Result[]>(() => {
    const done = (fn: () => void) => () => {
      onClose();
      fn();
    };
    const sectionName = (s: BotSettingsSection) =>
      t(`botSettings.sections.${s}`);
    const list: Result[] = [];
    for (const section of sections) {
      list.push({
        id: "s:" + section,
        group: "settings",
        label: sectionName(section),
        icon: SECTION_ICONS[section],
        haystack: sectionName(section) + " " + SECTION_KEYWORDS[section],
        run: done(() => onOpen({ section })),
      });
      for (const tab of tabs[section] ?? []) {
        const label = t(`botSettings.tabs.${tab}`);
        list.push({
          id: "t:" + section + ":" + tab,
          group: "settings",
          label,
          hint: sectionName(section),
          icon: SECTION_ICONS[section],
          haystack: label + " " + TAB_KEYWORDS[tab],
          run: done(() => onOpen({ section, tab })),
        });
      }
    }
    for (const item of SEARCH_ITEMS) {
      if (!sections.includes(item.section)) continue;
      if (item.desktopOnly && !desktop) continue;
      const label = t(item.labelKey);
      list.push({
        id: "i:" + item.id,
        group: "settings",
        label,
        hint: sectionName(item.section),
        icon: SECTION_ICONS[item.section],
        haystack: label + " " + item.keywords,
        run: done(() => onOpen({ section: item.section, tab: item.tab })),
      });
    }
    for (const bot of workspace?.bots ?? [])
      list.push({
        id: "b:" + bot.agent_id,
        group: "bots",
        label: bot.name,
        hint: t("botSettings.search.bot"),
        icon: Bot,
        haystack: bot.name + " " + (bot.description ?? ""),
        run: done(() =>
          onNavigate(BOT_HOME + "/bots/" + encodeURIComponent(bot.agent_id)),
        ),
      });
    for (const group of workspace?.groups ?? [])
      list.push({
        id: "g:" + group.group_id,
        group: "bots",
        label: group.name,
        hint: t("botSettings.search.group"),
        icon: MessagesSquare,
        haystack: group.name,
        run: done(() =>
          onNavigate(
            BOT_HOME + "/groups/" + encodeURIComponent(group.group_id),
          ),
        ),
      });
    const darkLabel = t(
      isDark ? "botSettings.search.useLight" : "botSettings.search.useDark",
    );
    list.push(
      {
        id: "a:theme",
        group: "actions",
        label: darkLabel,
        icon: isDark ? Sun : Moon,
        haystack:
          darkLabel +
          " " +
          SEARCH_ITEMS.find((i) => i.id === "theme")!.keywords,
        run: () => setPreference(isDark ? "light" : "dark"),
      },
      {
        id: "a:classic",
        group: "actions",
        label: t("surfaceMode.classic"),
        icon: ArrowLeftRight,
        haystack:
          t("surfaceMode.classic") +
          " " +
          SEARCH_ITEMS.find((i) => i.id === "surface")!.keywords,
        run: () => switchSurface("classic", "/chat"),
      },
    );
    return list;
  }, [
    sections,
    tabs,
    desktop,
    workspace,
    isDark,
    setPreference,
    onOpen,
    onNavigate,
    onClose,
    t,
  ]);

  const results = useMemo(() => {
    const words = query.trim().toLowerCase().split(/\s+/).filter(Boolean);
    if (!words.length)
      return all.filter((r) => r.id.startsWith("s:") || r.group === "actions");
    return all
      .filter((r) => {
        const hay = r.haystack.toLowerCase();
        return words.every((w) => hay.includes(w));
      })
      .slice(0, 30);
  }, [all, query]);

  const keydown = (event: KeyboardEvent<HTMLInputElement>) => {
    if (event.nativeEvent.isComposing) return;
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      const step = event.key === "ArrowDown" ? 1 : -1;
      setActive(
        (i) => (i + step + results.length) % Math.max(results.length, 1),
      );
    } else if (event.key === "Enter") {
      event.preventDefault();
      results[active]?.run();
    }
  };

  const groups: Result["group"][] = ["settings", "bots", "actions"];
  let index = -1;
  return (
    <Modal
      open={open}
      onCancel={onClose}
      footer={null}
      closable={false}
      width={600}
      className={styles.palette}
      destroyOnHidden
      // The dialog takes focus as it opens; hand it to the search field.
      afterOpenChange={(visible) => visible && input.current?.focus()}
      title={null}
      styles={{ body: { padding: 0 } }}
    >
      <label className={styles.paletteInput}>
        <Search size={17} aria-hidden="true" />
        <input
          ref={input}
          autoFocus
          value={query}
          onChange={(e) => {
            setQuery(e.target.value);
            setActive(0);
          }}
          onKeyDown={keydown}
          placeholder={t("botSettings.searchHint")}
          aria-label={t("botSettings.searchHint")}
          role="combobox"
          aria-expanded="true"
          aria-controls="settings-palette-results"
          aria-activedescendant={
            results[active] ? "palette-" + results[active].id : undefined
          }
        />
        <kbd>Esc</kbd>
      </label>
      <div
        id="settings-palette-results"
        role="listbox"
        className={styles.paletteList}
      >
        {results.length === 0 && (
          <p className={styles.paletteEmpty}>{t("botSettings.noResults")}</p>
        )}
        {groups.map((group) => {
          const items = results.filter((r) => r.group === group);
          if (!items.length) return null;
          return (
            <div
              key={group}
              role="group"
              aria-label={t(`botSettings.searchGroups.${group}`)}
            >
              <div className={styles.paletteCaption} aria-hidden="true">
                {t(`botSettings.searchGroups.${group}`)}
              </div>
              {items.map((r) => {
                index = results.indexOf(r);
                const Icon = r.icon;
                const selected = index === active;
                const position = index;
                return (
                  <div
                    key={r.id}
                    id={"palette-" + r.id}
                    role="option"
                    aria-selected={selected}
                    className={styles.paletteItem}
                    onMouseEnter={() => setActive(position)}
                    onClick={r.run}
                  >
                    <Icon size={16} aria-hidden="true" />
                    <span>{r.label}</span>
                    {r.hint && <small>{r.hint}</small>}
                    {selected && (
                      <CornerDownLeft
                        size={13}
                        aria-hidden="true"
                        className={styles.paletteEnter}
                      />
                    )}
                  </div>
                );
              })}
            </div>
          );
        })}
      </div>
    </Modal>
  );
}
