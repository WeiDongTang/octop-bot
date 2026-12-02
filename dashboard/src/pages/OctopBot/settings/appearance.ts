import { useSyncExternalStore } from "react";
import type { ThemeConfig } from "antd";
import {
  preferencesApi,
  type BotAppearancePref,
} from "../../../api/modules/preferences";

/**
 * How the Octop Bot client looks, saved on the account (synced across
 * devices) and cached on this one so the first paint is already right.
 * Keep the allowed values in sync with ``octop.infra.users.preferences``.
 */
export type BotTheme = "default" | "paper" | "ink" | "midnight";
export type BotDensity = "compact" | "standard" | "comfortable";
export type BotMessageLayout = "flat" | "bubble";
export type BotMotion = "full" | "reduced" | "none";

export interface BotLook {
  theme: BotTheme;
  /** ``#rrggbb``, or null for the neutral black and white. */
  accent: string | null;
  textSize: number;
  density: BotDensity;
  messageLayout: BotMessageLayout;
  showThinking: boolean;
  /** Null follows the system's reduced-motion setting. */
  motion: BotMotion | null;
}

export const DEFAULT_LOOK: BotLook = {
  theme: "default",
  accent: null,
  textSize: 14,
  density: "standard",
  messageLayout: "flat",
  showThinking: true,
  motion: null,
};

export const BOT_THEMES: readonly BotTheme[] = [
  "default",
  "paper",
  "ink",
  "midnight",
];
export const TEXT_SIZE_RANGE = [12, 20] as const;
export const ACCENTS = [
  "#2f6fde",
  "#0f8b8d",
  "#1f8a5b",
  "#c27803",
  "#e4572e",
  "#7a4fd6",
] as const;

interface Palette {
  paper: string;
  rail: string;
  line: string;
  ink: string;
  muted: string;
  incoming: string;
  outgoing: string;
  outgoingInk: string;
  card: string;
}

/** Each theme in light and dark; ``default`` mirrors the stock Bot client. */
export const THEME_PALETTES: Record<
  BotTheme,
  { light: Palette; dark: Palette }
> = {
  default: {
    light: {
      paper: "#fcfcfc",
      rail: "#f3f3f3",
      line: "#ebebeb",
      ink: "#181818",
      muted: "#7f7f7f",
      incoming: "#f0f0f0",
      outgoing: "#191919",
      outgoingInk: "#ffffff",
      card: "#ffffff",
    },
    dark: {
      paper: "#161616",
      rail: "#1c1c1c",
      line: "#2a2a2a",
      ink: "#f2f2f2",
      muted: "#8c8c8c",
      incoming: "#262626",
      outgoing: "#f2f2f2",
      outgoingInk: "#161616",
      card: "#202020",
    },
  },
  paper: {
    light: {
      paper: "#f7f3ea",
      rail: "#efe9dc",
      line: "#e2d9c6",
      ink: "#2b2620",
      muted: "#7c7264",
      incoming: "#ede5d5",
      outgoing: "#3b3128",
      outgoingInk: "#fbf7ef",
      card: "#fffdf8",
    },
    dark: {
      paper: "#1d1a16",
      rail: "#221f1a",
      line: "#36302a",
      ink: "#efe7da",
      muted: "#a39884",
      incoming: "#2b2620",
      outgoing: "#efe7da",
      outgoingInk: "#1d1a16",
      card: "#26221c",
    },
  },
  ink: {
    light: {
      paper: "#ffffff",
      rail: "#f4f4f4",
      line: "#d9d9d9",
      ink: "#000000",
      muted: "#555555",
      incoming: "#efefef",
      outgoing: "#000000",
      outgoingInk: "#ffffff",
      card: "#ffffff",
    },
    dark: {
      paper: "#000000",
      rail: "#0b0b0b",
      line: "#333333",
      ink: "#ffffff",
      muted: "#a6a6a6",
      incoming: "#1a1a1a",
      outgoing: "#ffffff",
      outgoingInk: "#000000",
      card: "#101010",
    },
  },
  midnight: {
    light: {
      paper: "#f5f7fb",
      rail: "#eceff6",
      line: "#dce2ed",
      ink: "#1b2333",
      muted: "#66718a",
      incoming: "#e8ecf5",
      outgoing: "#24324f",
      outgoingInk: "#f5f7fb",
      card: "#ffffff",
    },
    dark: {
      paper: "#0f1422",
      rail: "#141a2b",
      line: "#252e45",
      ink: "#e6ebf5",
      muted: "#8d98ae",
      incoming: "#1b2235",
      outgoing: "#c9d6f5",
      outgoingInk: "#0f1422",
      card: "#161d30",
    },
  },
};

const CACHE_KEY = "octop:bot-appearance";
const SAVE_DELAY_MS = 400;

function fromPref(pref: BotAppearancePref | null | undefined): BotLook {
  if (!pref) return DEFAULT_LOOK;
  return {
    theme: pref.theme ?? DEFAULT_LOOK.theme,
    accent: pref.accent ?? null,
    textSize: pref.text_size ?? DEFAULT_LOOK.textSize,
    density: pref.density ?? DEFAULT_LOOK.density,
    messageLayout: pref.message_layout ?? DEFAULT_LOOK.messageLayout,
    showThinking: pref.show_thinking ?? DEFAULT_LOOK.showThinking,
    motion: pref.motion ?? null,
  };
}

/** Only what differs from the default goes to the server. */
export function toPref(look: BotLook): BotAppearancePref | null {
  const pref: BotAppearancePref = {};
  if (look.theme !== DEFAULT_LOOK.theme) pref.theme = look.theme;
  if (look.accent) pref.accent = look.accent;
  if (look.textSize !== DEFAULT_LOOK.textSize) pref.text_size = look.textSize;
  if (look.density !== DEFAULT_LOOK.density) pref.density = look.density;
  if (look.messageLayout !== DEFAULT_LOOK.messageLayout)
    pref.message_layout = look.messageLayout;
  if (!look.showThinking) pref.show_thinking = false;
  if (look.motion) pref.motion = look.motion;
  return Object.keys(pref).length ? pref : null;
}

function readCache(): BotLook {
  try {
    const raw = localStorage.getItem(CACHE_KEY);
    return raw ? fromPref(JSON.parse(raw) as BotAppearancePref) : DEFAULT_LOOK;
  } catch {
    return DEFAULT_LOOK;
  }
}

function writeCache(look: BotLook) {
  try {
    const pref = toPref(look);
    if (pref) localStorage.setItem(CACHE_KEY, JSON.stringify(pref));
    else localStorage.removeItem(CACHE_KEY);
  } catch {
    // Private mode: the look still applies for this visit.
  }
}

let current: BotLook = readCache();
const listeners = new Set<() => void>();
let saveTimer: ReturnType<typeof setTimeout> | null = null;

function publish(next: BotLook) {
  current = next;
  writeCache(next);
  listeners.forEach((listener) => listener());
}

function subscribe(listener: () => void) {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function useBotLook(): BotLook {
  return useSyncExternalStore(
    subscribe,
    () => current,
    () => current,
  );
}

export function getBotLook(): BotLook {
  return current;
}

/**
 * Change the look now and save it a moment later, so dragging a slider sends
 * one request. ``onError`` hears about a save the server refused.
 */
export function setBotLook(
  patch: Partial<BotLook> | null,
  onError?: (error: unknown) => void,
) {
  publish(patch === null ? DEFAULT_LOOK : { ...current, ...patch });
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    saveTimer = null;
    preferencesApi
      .patch({ bot_appearance: toPref(current) })
      .catch((error: unknown) => onError?.(error));
  }, SAVE_DELAY_MS);
}

/** Take the account's saved look (another device may have changed it). */
export async function loadBotLook(): Promise<void> {
  const prefs = await preferencesApi.get();
  // A change made since the request started wins over the older copy.
  if (saveTimer) return;
  publish(fromPref(prefs.bot_appearance));
}

/** Html attributes and variables the Bot client stylesheets read. */
export function applyBotLook(
  look: BotLook,
  root: HTMLElement = document.documentElement,
): () => void {
  const prefersReduced =
    typeof window !== "undefined" &&
    window.matchMedia?.("(prefers-reduced-motion: reduce)").matches;
  const motion = look.motion ?? (prefersReduced ? "reduced" : "full");
  const attrs: Record<string, string | null> = {
    "data-bot-theme": look.theme === "default" ? null : look.theme,
    "data-bot-accent": look.accent ? "" : null,
    "data-bot-density": look.density === "standard" ? null : look.density,
    "data-bot-messages": look.messageLayout === "flat" ? null : "bubble",
    "data-bot-thinking": look.showThinking ? null : "hidden",
    "data-bot-motion": motion === "full" ? null : motion,
  };
  for (const [name, value] of Object.entries(attrs)) {
    if (value === null) root.removeAttribute(name);
    else root.setAttribute(name, value);
  }
  root.style.setProperty("--bot-text-size", look.textSize + "px");
  if (look.accent) root.style.setProperty("--bot-user-accent", look.accent);
  else root.style.removeProperty("--bot-user-accent");
  return () => {
    for (const name of Object.keys(attrs)) root.removeAttribute(name);
    root.style.removeProperty("--bot-text-size");
    root.style.removeProperty("--bot-user-accent");
  };
}

/** Readable text on top of an accent: dark ink on light colours. */
export function inkOn(hex: string): string {
  const n = parseInt(hex.slice(1), 16);
  const [r, g, b] = [(n >> 16) & 255, (n >> 8) & 255, n & 255].map((c) => {
    const v = c / 255;
    return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
  });
  const luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
  return luminance > 0.4 ? "#111111" : "#ffffff";
}

/** Antd tokens for the theme's surfaces and the chosen accent. */
export function lookTokens(
  look: BotLook,
  isDark: boolean,
): ThemeConfig["token"] {
  const tokens: NonNullable<ThemeConfig["token"]> = {};
  if (look.theme !== "default") {
    const p = THEME_PALETTES[look.theme][isDark ? "dark" : "light"];
    Object.assign(tokens, {
      colorBgContainer: p.card,
      colorBgElevated: p.card,
      colorBgLayout: p.paper,
      colorText: p.ink,
      colorBorder: p.line,
      colorBorderSecondary: p.line,
    });
  }
  if (look.accent) {
    Object.assign(tokens, {
      colorPrimary: look.accent,
      colorLink: look.accent,
      colorTextLightSolid: inkOn(look.accent),
    });
  }
  return tokens;
}
