import { useState } from "react";
import { useTranslation } from "react-i18next";
import type { UsageSeries } from "../../../api/modules/botUsage";
import { bucketTick, bucketTitle, compact } from "./usageFormat";
import styles from "./SettingsCenter.module.less";

const LEVELS = 4;

/** A year of days, one column per week (Monday first), with month labels. */
export default function UsageHeatmap({
  points,
}: {
  points: UsageSeries["points"];
}) {
  const { t, i18n } = useTranslation();
  const language = i18n.language;
  const [hover, setHover] = useState<UsageSeries["points"][number] | null>(
    null,
  );

  const max = Math.max(0, ...points.map((p) => p.total_tokens));
  const level = (value: number) =>
    value && max ? Math.min(LEVELS, Math.ceil((value / max) * LEVELS)) : 0;
  const offset = points.length
    ? (new Date(points[0].key + "T00:00:00Z").getUTCDay() + 6) % 7
    : 0;
  const columns = Math.ceil((offset + points.length) / 7);

  // A month label sits over the first week that starts in that month.
  const months: { column: number; label: string }[] = [];
  points.forEach((point, index) => {
    const day = Number(point.key.slice(8, 10));
    const column = Math.floor((offset + index) / 7);
    if (day === 1 || index === 0) {
      const last = months[months.length - 1];
      if (!last || column - last.column >= 3)
        months.push({
          column,
          label: bucketTick(point.key.slice(0, 7), "month", language),
        });
    }
  });

  let streak = 0;
  let longest = 0;
  let active = 0;
  for (const point of points) {
    if (point.total_tokens > 0) {
      active += 1;
      streak += 1;
      longest = Math.max(longest, streak);
    } else streak = 0;
  }

  const weekday = (index: number) =>
    new Intl.DateTimeFormat(language.startsWith("zh") ? "zh-CN" : "en", {
      weekday: "narrow",
      timeZone: "UTC",
    }).format(new Date(Date.UTC(2024, 0, 1 + index)));

  return (
    <>
      <div className={styles.heatHead}>
        <span>
          {hover
            ? bucketTitle(hover.key, "day", language, (d) => d) +
              " · " +
              (hover.total_tokens
                ? compact(hover.total_tokens, language) + " Token"
                : t("botSettings.usage.heatNone"))
            : t("botSettings.usage.activitySummary", {
                days: active,
                streak: longest,
              })}
        </span>
        <span className={styles.heatLegend} aria-hidden="true">
          {t("botSettings.usage.less")}
          {Array.from({ length: LEVELS + 1 }, (_, i) => (
            <i key={i} data-level={i} />
          ))}
          {t("botSettings.usage.more")}
        </span>
      </div>
      <div
        className={styles.heatWrap}
        style={{ ["--weeks" as string]: columns }}
        onMouseLeave={() => setHover(null)}
      >
        <div className={styles.heatMonths} aria-hidden="true">
          {months.map((m) => (
            <span key={m.column} style={{ gridColumnStart: m.column + 1 }}>
              {m.label}
            </span>
          ))}
        </div>
        <div className={styles.heatDays} aria-hidden="true">
          <span />
          <span>{weekday(0)}</span>
          <span />
          <span>{weekday(2)}</span>
          <span />
          <span>{weekday(4)}</span>
          <span />
        </div>
        <div
          className={styles.heat}
          role="img"
          aria-label={t("botSettings.usage.activityLabel")}
        >
          {Array.from({ length: offset }, (_, i) => (
            <span key={"pad" + i} data-pad />
          ))}
          {points.map((point, index) => (
            <span
              key={point.key}
              data-level={level(point.total_tokens)}
              style={{ ["--c" as string]: Math.floor((offset + index) / 7) }}
              onMouseEnter={() => setHover(point)}
            />
          ))}
        </div>
      </div>
    </>
  );
}
