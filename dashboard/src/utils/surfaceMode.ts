import { routerBasename } from "./publicUrl";

/**
 * Octop Bot editions (Bot web, Bot desktop) open the Bot client by default.
 * "Classic Agent mode" gives the window back to the full Octop dashboard;
 * the choice is kept per device and survives reloads.
 */
export type SurfaceMode = "bot" | "classic";

const KEY = "octop:surface-mode";

export function surfaceMode(): SurfaceMode {
  try {
    return localStorage.getItem(KEY) === "classic" ? "classic" : "bot";
  } catch {
    return "bot";
  }
}

/** Switch and reload at ``path``: both shells read the mode once at boot. */
export function switchSurface(mode: SurfaceMode, path: string): void {
  try {
    if (mode === "classic") localStorage.setItem(KEY, mode);
    else localStorage.removeItem(KEY);
  } catch {
    // Storage off: the reload still lands on the requested shell's page.
  }
  const base = (routerBasename() ?? "").replace(/\/$/, "");
  window.location.assign(base + path);
}
