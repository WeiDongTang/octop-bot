import type { ReactNode } from "react";
import { Search } from "lucide-react";
import { useTranslation } from "react-i18next";
import type { BotSettingsSection } from "../../../utils/botClientRoute";
import { SECTION_ICONS } from "./settingsModel";
import styles from "./SettingsCenter.module.less";

export interface SettingsNavProps {
  sections: BotSettingsSection[];
  current: BotSettingsSection | null;
  /** Sections whose dot asks for attention (an expired sign-in, low credits). */
  attention?: Partial<Record<BotSettingsSection, boolean>>;
  onOpen: (section: BotSettingsSection) => void;
  onSearch: () => void;
  /** Desktop and self-hosted local administration, under its own heading. */
  admin?: ReactNode;
}

const isMac =
  typeof navigator !== "undefined" &&
  /Mac|iPhone|iPad/.test(navigator.userAgent);

export default function SettingsNav({
  sections,
  current,
  attention,
  onOpen,
  onSearch,
  admin,
}: SettingsNavProps) {
  const { t } = useTranslation();
  const item = (section: BotSettingsSection) => {
    const Icon = SECTION_ICONS[section];
    return (
      <button
        key={section}
        type="button"
        aria-current={current === section ? "page" : undefined}
        onClick={() => onOpen(section)}
      >
        <Icon size={16} aria-hidden="true" />
        <span className={styles.navLabel}>
          {t(`botSettings.sections.${section}`)}
        </span>
        {attention?.[section] && (
          <span
            className={styles.attentionDot}
            role="img"
            aria-label={t("botSettings.needsAttention")}
          />
        )}
      </button>
    );
  };
  return (
    <nav className={styles.nav} aria-label={t("botClient.menu.settings")}>
      <button type="button" className={styles.searchTrigger} onClick={onSearch}>
        <Search size={15} aria-hidden="true" />
        <span>{t("botSettings.searchPlaceholder")}</span>
        <kbd>{isMac ? "⌘K" : "Ctrl K"}</kbd>
      </button>
      {sections.filter((s) => s !== "about").map(item)}
      {admin}
      <div className={styles.navSpacer} />
      {item("about")}
    </nav>
  );
}
