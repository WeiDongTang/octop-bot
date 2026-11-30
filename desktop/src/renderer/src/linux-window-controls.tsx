import { useEffect, useState } from "react";
import CloseIcon from "../../../../dashboard/src/assets/window-controls/close.svg?react";
import MaximizeIcon from "../../../../dashboard/src/assets/window-controls/maximize.svg?react";
import MinimizeIcon from "../../../../dashboard/src/assets/window-controls/minimize.svg?react";
import RestoreIcon from "../../../../dashboard/src/assets/window-controls/restore.svg?react";
import styles from "./linux-window-controls.module.less";

const GLYPH = {
  minimize: MinimizeIcon,
  maximize: MaximizeIcon,
  restore: RestoreIcon,
  close: CloseIcon,
} as const;

function linuxDesktop(): boolean {
  return (
    typeof window.octopDesktop?.windowControls !== "undefined" &&
    /Linux/.test(navigator.userAgent) &&
    !/Android/.test(navigator.userAgent)
  );
}

/**
 * Square caption buttons while the dashboard menu row is not mounted yet.
 * Same 46×32 rectangles as the dashboard: no radius, close turns red.
 */
export function LinuxWindowControls() {
  const [maximized, setMaximized] = useState(false);
  const [fullscreen, setFullscreen] = useState(false);
  const shown = linuxDesktop();

  useEffect(() => {
    if (!shown) return;
    const controls = window.octopDesktop?.windowControls;
    if (!controls) return;
    let cancelled = false;
    void controls.isMaximized().then((value: boolean) => {
      if (!cancelled) setMaximized(value);
    });
    const unsubscribe = controls.onMaximizedChange(setMaximized);
    const unsubscribeFullscreen = window.octopDesktop?.onWindowFullscreenChange?.(
      setFullscreen,
    );
    return () => {
      cancelled = true;
      unsubscribe();
      unsubscribeFullscreen?.();
    };
  }, [shown]);

  if (!shown || fullscreen) return null;
  const controls = window.octopDesktop?.windowControls;
  const zh = navigator.language.toLowerCase().startsWith("zh");
  const labels = zh
    ? {
        group: "窗口控制",
        minimize: "最小化",
        restore: "还原",
        maximize: "最大化",
        close: "关闭",
      }
    : {
        group: "Window controls",
        minimize: "Minimize",
        restore: "Restore",
        maximize: "Maximize",
        close: "Close",
      };

  return (
    <div className={styles.controls} role="group" aria-label={labels.group}>
      <button
        type="button"
        title={labels.minimize}
        aria-label={labels.minimize}
        onClick={() => controls?.minimize()}
      >
        <CaptionGlyph kind="minimize" />
      </button>
      <button
        type="button"
        title={maximized ? labels.restore : labels.maximize}
        aria-label={maximized ? labels.restore : labels.maximize}
        onClick={() => controls?.toggleMaximize()}
      >
        <CaptionGlyph kind={maximized ? "restore" : "maximize"} />
      </button>
      <button
        type="button"
        className={styles.close}
        title={labels.close}
        aria-label={labels.close}
        onClick={() => controls?.close()}
      >
        <CaptionGlyph kind="close" />
      </button>
    </div>
  );
}

function CaptionGlyph({ kind }: { kind: keyof typeof GLYPH }) {
  const Icon = GLYPH[kind];
  return <Icon aria-hidden="true" />;
}
