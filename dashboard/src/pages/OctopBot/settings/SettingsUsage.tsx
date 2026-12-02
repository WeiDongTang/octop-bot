import { useEffect, useMemo, useState } from "react";
import { Alert, Button, DatePicker, Segmented, Spin } from "antd";
import { Download, RefreshCw, X } from "lucide-react";
import { useTranslation } from "react-i18next";
import type { Dayjs } from "dayjs";
import {
  getUsageSeries,
  type UsageBucket,
  type UsageSeries,
  type UsageSplit,
} from "../../../api/modules/botUsage";
import { requestBlob } from "../../../api/request";
import { message } from "@/utils/antdMessage";
import { saveBlobAsFile } from "../../../utils/saveBlobAsFile";
import { useRecharge } from "../CreditsWidgets";
import ModelName from "../ModelName";
import {
  formatCredits,
  isLowCredits,
  useLynxceCredits,
} from "../useLynxceCredits";
import styles from "./SettingsCenter.module.less";

type Range = "24h" | "7d" | "30d" | "12w" | "12m" | "custom";

const PRESETS: Record<
  Exclude<Range, "custom">,
  { window: string; bucket: UsageBucket }
> = {
  "24h": { window: "last_24h", bucket: "hour" },
  "7d": { window: "last_7d", bucket: "day" },
  "30d": { window: "last_30d", bucket: "day" },
  "12w": { window: "last_12w", bucket: "week" },
  "12m": { window: "last_12m", bucket: "month" },
};

/** Distinct in hue and lightness; the last one is "everything else". */
const SERIES_COLORS = [
  "#2f6fde",
  "#e4572e",
  "#1f8a5b",
  "#c27803",
  "#7a4fd6",
  "#0f8b8d",
];
const OTHER_COLOR = "var(--settings-other, #c7c7cb)";
const OTHER = "__other__";
const HEAT_LEVELS = 4;

/** Purposes the ledger records; anything else shows as "other". */
const KNOWN_SOURCES = ["chat", "cron", "side_chat", "ask_agent", "portal"];

function customBucket(days: number): UsageBucket {
  if (days <= 2) return "hour";
  if (days <= 62) return "day";
  if (days <= 365) return "week";
  return "month";
}

function compact(value: number, language: string): string {
  return new Intl.NumberFormat(language.startsWith("zh") ? "zh-CN" : "en", {
    notation: "compact",
    maximumFractionDigits: 1,
  }).format(value);
}

/** Change against the previous period, or null when there is nothing to compare. */
function change(current: number, previous: number): number | null {
  if (!previous) return null;
  return Math.round(((current - previous) / previous) * 100);
}

/**
 * Change against the previous period. Spending more reads amber and less
 * green; ``neutral`` is for figures where neither direction is better.
 */
function Delta({
  value,
  unit = "%",
  neutral = false,
}: {
  value: number | null;
  unit?: string;
  neutral?: boolean;
}) {
  const { t } = useTranslation();
  if (value === null)
    return <small>{t("botSettings.usage.noComparison")}</small>;
  if (value === 0) return <small>{t("botSettings.usage.flat")}</small>;
  return (
    <small data-direction={neutral ? undefined : value > 0 ? "up" : "down"}>
      {t("botSettings.usage.vsPrevious")} {value > 0 ? "↑ " : "↓ "}
      {Math.abs(value) + unit}
    </small>
  );
}

export default function SettingsUsage() {
  const { t, i18n } = useTranslation();
  const credits = useLynxceCredits();
  const { recharge, opening } = useRecharge();
  const [range, setRange] = useState<Range>("30d");
  const [custom, setCustom] = useState<[Dayjs, Dayjs] | null>(null);
  const [split, setSplit] = useState<UsageSplit>("agent");
  const [agent, setAgent] = useState<{ key: string; label: string } | null>(
    null,
  );
  const [data, setData] = useState<Partial<
    Record<UsageSplit, UsageSeries>
  > | null>(null);
  const [heat, setHeat] = useState<UsageSeries | null>(null);
  const [error, setError] = useState(false);
  const [revision, setRevision] = useState(0);
  const [exporting, setExporting] = useState(false);

  const query = useMemo(() => {
    if (range !== "custom") return PRESETS[range];
    if (!custom) return null;
    const [from, to] = custom;
    return {
      window: `range:${from.format("YYYY-MM-DD")}:${to.format("YYYY-MM-DD")}`,
      bucket: customBucket(to.diff(from, "day") + 1),
    };
  }, [range, custom]);

  useEffect(() => {
    if (!query) return;
    let live = true;
    setData(null);
    setError(false);
    // With a Bot picked, rank its models and purposes instead of Bots.
    const splits: UsageSplit[] = agent
      ? ["model", "source"]
      : ["agent", "model", "source"];
    Promise.all(
      splits.map((s) =>
        getUsageSeries({ ...query, split: s, agentId: agent?.key }),
      ),
    ).then(
      (results) => {
        if (!live) return;
        setData(Object.fromEntries(splits.map((s, i) => [s, results[i]])));
      },
      () => live && setError(true),
    );
    return () => {
      live = false;
    };
  }, [query, agent, revision]);

  useEffect(() => {
    let live = true;
    getUsageSeries({
      window: "last_53w",
      bucket: "day",
      agentId: agent?.key,
    }).then(
      (value) => live && setHeat(value),
      () => undefined,
    );
    return () => {
      live = false;
    };
  }, [agent, revision]);

  const chartSplit: UsageSplit = agent && split === "agent" ? "model" : split;
  const chart = data?.[chartSplit];
  const base = data?.model ?? data?.agent;
  const sourceLabel = (key: string) =>
    KNOWN_SOURCES.includes(key)
      ? t(`botSettings.usage.sources.${key}`)
      : t("botSettings.usage.sources.other");
  const labelFor = (s: UsageSplit, key: string, label: string) =>
    key === OTHER
      ? t("botSettings.usage.other")
      : s === "source"
      ? sourceLabel(key)
      : label;

  const top = (chart?.keys ?? []).slice(0, SERIES_COLORS.length);
  const topKeys = new Set(top.map((k) => k.key));
  const hasOther = (chart?.keys.length ?? 0) > top.length;
  const legend = [
    ...top.map((k, i) => ({
      key: k.key,
      label: k.label,
      color: SERIES_COLORS[i],
    })),
    ...(hasOther ? [{ key: OTHER, label: "", color: OTHER_COLOR }] : []),
  ];
  const peak = Math.max(1, ...(chart?.points ?? []).map((p) => p.total_tokens));
  const points = chart?.points ?? [];
  const tick = (key: string) =>
    chart?.bucket === "hour"
      ? key.slice(11)
      : chart?.bucket === "month"
      ? key
      : key.slice(5);

  const exportExcel = async () => {
    if (!query) return;
    setExporting(true);
    try {
      const params = new URLSearchParams({ window: query.window });
      if (agent) params.set("agent_id", agent.key);
      const blob = await requestBlob(`/usage/export.xlsx?${params}`);
      await saveBlobAsFile(
        blob,
        `${t("tokenUsage.exportFilenamePrefix")}_${query.window.replace(
          /[^A-Za-z0-9._-]+/g,
          "_",
        )}.xlsx`,
      );
    } catch {
      message.error(t("tokenUsage.exportFailed"));
    } finally {
      setExporting(false);
    }
  };

  const heatPoints = heat?.points ?? [];
  const heatMax = Math.max(0, ...heatPoints.map((p) => p.total_tokens));
  // Columns are weeks from Monday; pad the first one so weekdays line up.
  const heatOffset = heatPoints.length
    ? (new Date(heatPoints[0].key + "T00:00:00Z").getUTCDay() + 6) % 7
    : 0;
  const heatLevel = (value: number) =>
    value && heatMax
      ? Math.min(HEAT_LEVELS, Math.ceil((value / heatMax) * HEAT_LEVELS))
      : 0;

  const totals = base?.totals;
  const previous = base?.previous;
  const rankings: { split: UsageSplit; title: string }[] = agent
    ? [
        { split: "model", title: t("botSettings.usage.byModel") },
        { split: "source", title: t("botSettings.usage.bySource") },
      ]
    : [
        { split: "agent", title: t("botSettings.usage.byBot") },
        { split: "model", title: t("botSettings.usage.byModel") },
      ];

  return (
    <div className={`${styles.page} ${styles.usage}`}>
      <header className={styles.usageHead}>
        <h1>{t("botSettings.sections.usage")}</h1>
        <div className={styles.usageControls}>
          <Segmented<Range>
            value={range}
            onChange={setRange}
            options={(
              ["24h", "7d", "30d", "12w", "12m", "custom"] as const
            ).map((value) => ({
              value,
              label: t(`botSettings.usage.ranges.${value}`),
            }))}
          />
          {range === "custom" && (
            <DatePicker.RangePicker
              value={custom}
              allowClear={false}
              onChange={(value) =>
                value?.[0] && value[1] && setCustom([value[0], value[1]])
              }
              aria-label={t("botSettings.usage.ranges.custom")}
            />
          )}
          <Button
            icon={<Download size={15} />}
            loading={exporting}
            disabled={!query}
            onClick={() => void exportExcel()}
          >
            {t("botSettings.usage.export")}
          </Button>
        </div>
      </header>

      {agent && (
        <div className={styles.usageFocus}>
          <span>{t("botSettings.usage.focus", { name: agent.label })}</span>
          <Button
            size="small"
            type="text"
            icon={<X size={14} />}
            aria-label={t("botSettings.usage.clearFocus")}
            onClick={() => setAgent(null)}
          />
        </div>
      )}

      {error && (
        <Alert
          type="error"
          showIcon
          message={t("botSettings.usage.loadFailed")}
          action={
            <Button
              icon={<RefreshCw size={14} />}
              onClick={() => setRevision((v) => v + 1)}
            >
              {t("octopBot.retry")}
            </Button>
          }
        />
      )}

      <div className={styles.usageStats}>
        {credits.status !== "none" && credits.status !== "idle" && (
          <div className={styles.usageStat} data-balance>
            <span>{t("botSettings.usage.balance")}</span>
            <strong>
              {credits.wallet
                ? formatCredits(credits.wallet.credits, i18n.language)
                : "—"}
            </strong>
            <Button
              size="small"
              type={isLowCredits(credits) ? "primary" : "default"}
              loading={opening}
              disabled={!credits.wallet}
              onClick={() => void recharge()}
            >
              {t("botCredits.recharge")}
            </Button>
          </div>
        )}
        <div className={styles.usageStat}>
          <span>Token</span>
          <strong>
            {totals ? compact(totals.total_tokens, i18n.language) : "—"}
          </strong>
          {totals && previous && (
            <Delta value={change(totals.total_tokens, previous.total_tokens)} />
          )}
        </div>
        <div className={styles.usageStat}>
          <span>{t("botSettings.usage.output")}</span>
          <strong>
            {totals ? compact(totals.output_tokens, i18n.language) : "—"}
          </strong>
          {totals && previous && (
            <Delta
              value={change(totals.output_tokens, previous.output_tokens)}
            />
          )}
        </div>
        <div className={styles.usageStat}>
          <span>{t("botSettings.usage.cacheHit")}</span>
          <strong>{totals ? totals.cache_hit_percent + "%" : "—"}</strong>
          {totals && previous && (
            <Delta
              value={
                previous.input_tokens
                  ? totals.cache_hit_percent - previous.cache_hit_percent
                  : null
              }
              unit={t("botSettings.usage.points")}
              neutral
            />
          )}
        </div>
        <div className={styles.usageStat}>
          <span>{t("botSettings.overview.calls")}</span>
          <strong>
            {totals ? compact(totals.model_calls, i18n.language) : "—"}
          </strong>
          {totals && previous && (
            <Delta value={change(totals.model_calls, previous.model_calls)} />
          )}
        </div>
      </div>

      <div className={styles.usageMain}>
        <section className={`${styles.card} ${styles.usageChart}`}>
          <div className={styles.cardHead}>
            <h2>{t("botSettings.usage.trend")}</h2>
            <Segmented<UsageSplit>
              size="small"
              value={chartSplit}
              onChange={setSplit}
              options={(agent
                ? (["model", "source"] as const)
                : (["agent", "model", "source"] as const)
              ).map((value) => ({
                value,
                label: t(`botSettings.usage.split.${value}`),
              }))}
            />
          </div>
          {!chart ? (
            <Spin className={styles.center} />
          ) : chart.totals.total_tokens === 0 ? (
            <p className={styles.usageEmpty}>{t("botSettings.usage.empty")}</p>
          ) : (
            <>
              <ul className={styles.legend}>
                {legend.map((item) => (
                  <li key={item.key}>
                    <i style={{ background: item.color }} aria-hidden="true" />
                    {chartSplit === "model" && item.key !== OTHER ? (
                      <ModelName id={item.key} />
                    ) : (
                      labelFor(chartSplit, item.key, item.label)
                    )}
                  </li>
                ))}
              </ul>
              <div
                className={styles.bars}
                role="img"
                aria-label={t("botSettings.usage.chartLabel")}
              >
                {points.map((point) => {
                  const other =
                    point.total_tokens -
                    Object.entries(point.values)
                      .filter(([key]) => topKeys.has(key))
                      .reduce((sum, [, v]) => sum + v, 0);
                  return (
                    <div
                      key={point.key}
                      className={styles.bar}
                      title={point.key + " · " + point.total_tokens + " Token"}
                    >
                      <div
                        className={styles.barStack}
                        style={{
                          height: (point.total_tokens / peak) * 100 + "%",
                        }}
                      >
                        {legend.map((item) => {
                          const value =
                            item.key === OTHER
                              ? other
                              : point.values[item.key] ?? 0;
                          return value > 0 ? (
                            <span
                              key={item.key}
                              style={{
                                flexGrow: value,
                                background: item.color,
                              }}
                            />
                          ) : null;
                        })}
                      </div>
                    </div>
                  );
                })}
              </div>
              <div className={styles.barTicks} aria-hidden="true">
                <span>{points[0] && tick(points[0].key)}</span>
                <span>
                  {points.length > 2 &&
                    tick(points[Math.floor(points.length / 2)].key)}
                </span>
                <span>
                  {points.length > 1 && tick(points[points.length - 1].key)}
                </span>
              </div>
            </>
          )}
        </section>

        <div className={styles.rankings}>
          {rankings.map((ranking) => {
            const list = data?.[ranking.split]?.keys ?? [];
            const max = Math.max(1, ...list.map((k) => k.total_tokens));
            return (
              <section key={ranking.split} className={styles.card}>
                <h2 className={styles.rankTitle}>{ranking.title}</h2>
                {!data ? (
                  <Spin className={styles.center} />
                ) : list.length === 0 ? (
                  <p className={styles.muted}>{t("botSettings.usage.empty")}</p>
                ) : (
                  <ol className={styles.rank}>
                    {list.slice(0, 8).map((item) => {
                      const name =
                        ranking.split === "model" ? (
                          <ModelName id={item.key} />
                        ) : (
                          labelFor(ranking.split, item.key, item.label)
                        );
                      const row = (
                        <>
                          <span className={styles.rankName}>{name}</span>
                          <span className={styles.rankBar} aria-hidden="true">
                            <span
                              style={{
                                width: (item.total_tokens / max) * 100 + "%",
                              }}
                            />
                          </span>
                          <b>{compact(item.total_tokens, i18n.language)}</b>
                        </>
                      );
                      return (
                        <li key={item.key}>
                          {ranking.split === "agent" ? (
                            <button
                              type="button"
                              title={t("botSettings.usage.focusHint")}
                              onClick={() =>
                                setAgent({ key: item.key, label: item.label })
                              }
                            >
                              {row}
                            </button>
                          ) : (
                            <div>{row}</div>
                          )}
                        </li>
                      );
                    })}
                  </ol>
                )}
              </section>
            );
          })}
        </div>
      </div>

      <section className={styles.card}>
        <div className={styles.cardHead}>
          <h2>{t("botSettings.usage.activity")}</h2>
          <span className={styles.muted}>
            {t("botSettings.usage.activityHint")}
          </span>
        </div>
        <div
          className={styles.heat}
          role="img"
          aria-label={t("botSettings.usage.activityLabel")}
        >
          {Array.from({ length: heatOffset }, (_, i) => (
            <span key={"pad" + i} data-pad />
          ))}
          {heatPoints.map((point) => (
            <span
              key={point.key}
              data-level={heatLevel(point.total_tokens)}
              title={point.key + " · " + point.total_tokens + " Token"}
            />
          ))}
        </div>
      </section>
      <p className={styles.muted}>{t("botSettings.usage.note")}</p>
    </div>
  );
}
