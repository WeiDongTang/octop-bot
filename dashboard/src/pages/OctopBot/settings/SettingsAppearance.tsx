import { Button, Segmented, Slider, Switch } from "antd";
import { Check, RotateCcw } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useTheme } from "../../../context/ThemeContext";
import type { ThemePreference } from "../../../styles/appearanceStorage";
import { message } from "@/utils/antdMessage";
import {
  ACCENTS,
  BOT_THEMES,
  TEXT_SIZE_RANGE,
  THEME_PALETTES,
  inkOn,
  setBotLook,
  toPref,
  useBotLook,
  type BotDensity,
  type BotLook,
  type BotMessageLayout,
  type BotMotion,
} from "./appearance";
import styles from "./SettingsCenter.module.less";

const GAPS: Record<BotDensity, number> = {
  compact: 6,
  standard: 12,
  comfortable: 20,
};

/** A sample chat drawn from the same palette the client uses. */
function Preview({ look, isDark }: { look: BotLook; isDark: boolean }) {
  const { t } = useTranslation();
  const p = THEME_PALETTES[look.theme][isDark ? "dark" : "light"];
  const accent = look.accent ?? p.outgoing;
  const bubble = look.messageLayout === "bubble";
  return (
    <div
      className={styles.preview}
      style={{ background: p.paper, color: p.ink, borderColor: p.line }}
      aria-hidden="true"
    >
      <div className={styles.previewHead} style={{ borderColor: p.line }}>
        <span style={{ background: accent, color: inkOn(accent) }}>
          {t("botSettings.appearance.previewBotInitial")}
        </span>
        <strong>{t("botSettings.appearance.previewBot")}</strong>
      </div>
      <div
        className={styles.previewBody}
        style={{ gap: GAPS[look.density], fontSize: look.textSize }}
      >
        <p
          className={styles.previewUser}
          style={{ background: p.outgoing, color: p.outgoingInk }}
        >
          {t("botSettings.appearance.previewAsk")}
        </p>
        {look.showThinking && (
          <small style={{ color: p.muted }}>
            {t("botSettings.appearance.previewThinking")}
          </small>
        )}
        <p
          className={styles.previewBot}
          style={
            bubble
              ? {
                  background: p.incoming,
                  padding: "8px 12px",
                  borderRadius: 14,
                }
              : undefined
          }
        >
          {t("botSettings.appearance.previewReply")}
        </p>
        <span
          className={styles.previewButton}
          style={{ background: accent, color: inkOn(accent) }}
        >
          {t("botSettings.appearance.previewAction")}
        </span>
      </div>
      <div
        className={styles.previewComposer}
        style={{ borderColor: p.line, background: p.card, color: p.muted }}
      >
        {t("botSettings.appearance.previewComposer")}
      </div>
    </div>
  );
}

export default function SettingsAppearance() {
  const { t } = useTranslation();
  const { isDark, preference, setPreference } = useTheme();
  const look = useBotLook();
  const save = (patch: Partial<BotLook> | null) =>
    setBotLook(patch, () =>
      message.error(t("botSettings.appearance.saveFailed")),
    );
  const mode = isDark ? "dark" : "light";
  const customAccent =
    look.accent && !ACCENTS.includes(look.accent as (typeof ACCENTS)[number])
      ? look.accent
      : null;
  return (
    <div className={`${styles.page} ${styles.appearance}`}>
      <header className={styles.pageHead}>
        <h1>{t("botSettings.sections.appearance")}</h1>
        <p className={styles.muted}>
          {t("botSettings.appearance.description")}
        </p>
      </header>
      <div className={styles.appearanceBody}>
        <div className={styles.appearanceForm}>
          <section className={styles.formSection}>
            <h2>{t("botSettings.appearance.theme")}</h2>
            <div className={styles.formRow}>
              <span>{t("botSettings.appearance.colorMode")}</span>
              <Segmented<ThemePreference>
                value={preference}
                onChange={setPreference}
                options={(["system", "light", "dark"] as const).map(
                  (value) => ({
                    value,
                    label: t(`botSettings.overview.theme.${value}`),
                  }),
                )}
              />
            </div>
            <div
              className={styles.themeCards}
              role="radiogroup"
              aria-label={t("botSettings.appearance.theme")}
            >
              {BOT_THEMES.map((theme) => {
                const p = THEME_PALETTES[theme][mode];
                return (
                  <button
                    key={theme}
                    type="button"
                    role="radio"
                    aria-checked={look.theme === theme}
                    className={styles.themeCard}
                    onClick={() => save({ theme })}
                  >
                    <span
                      className={styles.themeSwatch}
                      style={{ background: p.paper, borderColor: p.line }}
                      aria-hidden="true"
                    >
                      <i style={{ background: p.rail }} />
                      <b style={{ background: p.incoming }} />
                      <b style={{ background: p.outgoing }} data-own />
                    </span>
                    <span>{t(`botSettings.appearance.themes.${theme}`)}</span>
                  </button>
                );
              })}
            </div>
          </section>

          <section className={styles.formSection}>
            <div className={styles.formRow}>
              <span>
                {t("botSettings.appearance.accent")}
                <small>{t("botSettings.appearance.accentHint")}</small>
              </span>
              <div
                className={styles.swatches}
                role="radiogroup"
                aria-label={t("botSettings.appearance.accent")}
              >
                <button
                  type="button"
                  role="radio"
                  aria-checked={!look.accent}
                  aria-label={t("botSettings.appearance.accentNeutral")}
                  title={t("botSettings.appearance.accentNeutral")}
                  className={styles.swatch}
                  data-neutral
                  onClick={() => save({ accent: null })}
                >
                  {!look.accent && <Check size={13} aria-hidden="true" />}
                </button>
                {ACCENTS.map((color) => (
                  <button
                    key={color}
                    type="button"
                    role="radio"
                    aria-checked={look.accent === color}
                    aria-label={color}
                    title={color}
                    className={styles.swatch}
                    style={{ background: color, color: inkOn(color) }}
                    onClick={() => save({ accent: color })}
                  >
                    {look.accent === color && (
                      <Check size={13} aria-hidden="true" />
                    )}
                  </button>
                ))}
                <label
                  className={styles.swatch}
                  data-custom
                  data-active={customAccent ? "" : undefined}
                  title={t("botSettings.appearance.accentCustom")}
                  style={
                    customAccent ? { background: customAccent } : undefined
                  }
                >
                  <input
                    type="color"
                    value={customAccent ?? "#2f6fde"}
                    aria-label={t("botSettings.appearance.accentCustom")}
                    onChange={(e) => save({ accent: e.target.value })}
                  />
                </label>
              </div>
            </div>
          </section>

          <section className={styles.formSection}>
            <div className={styles.formRow}>
              <span>
                {t("botSettings.appearance.textSize")}
                <small>{t("botSettings.appearance.textSizeHint")}</small>
              </span>
              <div className={styles.sliderRow}>
                <Slider
                  min={TEXT_SIZE_RANGE[0]}
                  max={TEXT_SIZE_RANGE[1]}
                  value={look.textSize}
                  onChange={(textSize) => save({ textSize })}
                  aria-label={t("botSettings.appearance.textSize")}
                />
                <b>{look.textSize}</b>
              </div>
            </div>
            <div className={styles.formRow}>
              <span>{t("botSettings.appearance.density")}</span>
              <Segmented<BotDensity>
                value={look.density}
                onChange={(density) => save({ density })}
                options={(["compact", "standard", "comfortable"] as const).map(
                  (value) => ({
                    value,
                    label: t(`botSettings.appearance.densities.${value}`),
                  }),
                )}
              />
            </div>
          </section>

          <section className={styles.formSection}>
            <div className={styles.formRow}>
              <span>
                {t("botSettings.appearance.layout")}
                <small>{t("botSettings.appearance.layoutHint")}</small>
              </span>
              <Segmented<BotMessageLayout>
                value={look.messageLayout}
                onChange={(messageLayout) => save({ messageLayout })}
                options={(["flat", "bubble"] as const).map((value) => ({
                  value,
                  label: t(`botSettings.appearance.layouts.${value}`),
                }))}
              />
            </div>
            <div className={styles.formRow}>
              <span>
                {t("botSettings.appearance.thinking")}
                <small>{t("botSettings.appearance.thinkingHint")}</small>
              </span>
              <Switch
                checked={look.showThinking}
                onChange={(showThinking) => save({ showThinking })}
                aria-label={t("botSettings.appearance.thinking")}
              />
            </div>
            <div className={styles.formRow}>
              <span>
                {t("botSettings.appearance.motion")}
                <small>{t("botSettings.appearance.motionHint")}</small>
              </span>
              <Segmented<BotMotion | "system">
                value={look.motion ?? "system"}
                onChange={(value) =>
                  save({ motion: value === "system" ? null : value })
                }
                options={(["system", "full", "reduced", "none"] as const).map(
                  (value) => ({
                    value,
                    label: t(`botSettings.appearance.motions.${value}`),
                  }),
                )}
              />
            </div>
          </section>

          <div className={styles.formFooter}>
            <Button
              icon={<RotateCcw size={14} />}
              disabled={toPref(look) === null}
              onClick={() => save(null)}
            >
              {t("botSettings.appearance.reset")}
            </Button>
            <small className={styles.muted}>
              {t("botSettings.appearance.synced")}
            </small>
          </div>
        </div>
        <aside
          className={styles.previewColumn}
          aria-label={t("botSettings.appearance.preview")}
        >
          <div className={styles.previewLabel}>
            {t("botSettings.appearance.preview")}
          </div>
          <Preview look={look} isDark={isDark} />
        </aside>
      </div>
    </div>
  );
}
