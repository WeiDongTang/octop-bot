import { request } from "../request";

export interface RemoteBrowserBookmark {
  url: string;
  title: string;
}

export interface SidebarNavGroupPref {
  id: string;
  name?: string | null;
}

export interface SidebarNavItemPref {
  key: string;
  group?: string | null;
  hidden?: boolean;
}

export interface SidebarNavLayoutPref {
  groups: SidebarNavGroupPref[];
  items: SidebarNavItemPref[];
}

/** How the Octop Bot client looks; unset fields use the default. */
export interface BotAppearancePref {
  theme?: "default" | "paper" | "ink" | "midnight" | null;
  /** ``#rrggbb``; unset keeps the neutral black and white. */
  accent?: string | null;
  /** Chat text size in px, 12–20. */
  text_size?: number | null;
  density?: "compact" | "standard" | "comfortable" | null;
  message_layout?: "flat" | "bubble" | null;
  show_thinking?: boolean | null;
  motion?: "full" | "reduced" | "none" | null;
}

export interface UserPreferences {
  locale: string;
  remote_browser_bookmarks: RemoteBrowserBookmark[];
  preferred_model: string | null;
  model_reasoning: Record<
    string,
    { mode: "auto" | "enabled" | "disabled"; effort?: string | null }
  >;
  sidebar_nav?: SidebarNavLayoutPref | null;
  /** True once the user finished or skipped the welcome guide. */
  onboarding_completed?: boolean;
  bot_appearance?: BotAppearancePref | null;
}

export type PatchPreferencesBody = {
  locale?: string;
  remote_browser_bookmarks?: RemoteBrowserBookmark[];
  preferred_model?: string | null;
  model_reasoning?: UserPreferences["model_reasoning"];
  sidebar_nav?: SidebarNavLayoutPref | null;
  onboarding_completed?: boolean;
  bot_appearance?: BotAppearancePref | null;
};

export const preferencesApi = {
  get: () => request<UserPreferences>("/preferences"),

  patch: (body: PatchPreferencesBody) =>
    request<UserPreferences>("/preferences", {
      method: "PATCH",
      body: JSON.stringify(body),
    }),

  setLocale: (locale: string) =>
    request<UserPreferences>("/preferences", {
      method: "PATCH",
      body: JSON.stringify({ locale }),
    }),
};
