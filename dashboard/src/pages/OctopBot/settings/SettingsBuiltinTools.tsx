import { useCallback, useEffect, useMemo, useState } from "react";
import { Alert, Button, Empty, Spin, Switch, Tag, Tooltip } from "antd";
import { ShieldCheck } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "react-router-dom";
import {
  agentToolsApi,
  type ToolSettingsItem,
} from "../../../api/modules/agentTools";
import { octopBotApi, type WorkspaceBot } from "../../../api/modules/octopBot";
import { useCurrentUser } from "../../../hooks/useCurrentUser";
import { message } from "@/utils/antdMessage";
import { apiErrorMessage } from "../../../utils/apiError";
import { canAccessPath } from "../../../utils/permissions";
import { isBotWebClient } from "../../../utils/desktopBridge";
import { BotCharacter } from "../BotCharacter";
import styles from "./SettingsCenter.module.less";

/** Group order; categories not listed come after, alphabetically. */
const CATEGORY_ORDER = [
  "web",
  "media",
  "filesystem",
  "knowledge",
  "memory",
  "cron",
  "interaction",
  "orchestration",
  "teams",
  "mobile",
  "plugin",
  "misc",
];

function groupTools(tools: ToolSettingsItem[]) {
  const groups = new Map<string, ToolSettingsItem[]>();
  for (const tool of tools) {
    const key = tool.source === "plugin" ? "plugin" : tool.category || "misc";
    const list = groups.get(key) ?? [];
    list.push(tool);
    groups.set(key, list);
  }
  const rank = (key: string) => {
    const i = CATEGORY_ORDER.indexOf(key);
    return i < 0 ? CATEGORY_ORDER.length : i;
  };
  return [...groups.entries()].sort(
    ([a], [b]) => rank(a) - rank(b) || a.localeCompare(b),
  );
}

/** Built-in and plugin tools, switched on or off per Bot. */
export default function SettingsBuiltinTools() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const user = useCurrentUser();
  const [bots, setBots] = useState<WorkspaceBot[] | null>(null);
  const [agentId, setAgentId] = useState<string | null>(null);
  const [tools, setTools] = useState<ToolSettingsItem[] | null>(null);
  const [failed, setFailed] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);

  useEffect(() => {
    let live = true;
    octopBotApi.workspace().then(
      (workspace) => {
        if (!live) return;
        setBots(workspace.bots);
        setAgentId(
          (current) =>
            current ??
            workspace.chief_id ??
            workspace.bots[0]?.agent_id ??
            null,
        );
      },
      () => live && setBots([]),
    );
    return () => {
      live = false;
    };
  }, []);

  const load = useCallback(async (id: string) => {
    setTools(null);
    setFailed(false);
    try {
      setTools((await agentToolsApi.get(id)).tools);
    } catch {
      setFailed(true);
    }
  }, []);
  useEffect(() => {
    if (agentId) void load(agentId);
  }, [agentId, load]);

  const groups = useMemo(() => groupTools(tools ?? []), [tools]);
  const save = async (
    key: string,
    run: () => Promise<{ tools: ToolSettingsItem[] }>,
  ) => {
    setBusy(key);
    try {
      setTools((await run()).tools);
    } catch (error) {
      message.error(apiErrorMessage(error, t("toolSettings.saveFailed"), t));
    } finally {
      setBusy(null);
    }
  };
  const toggle = (tool: ToolSettingsItem, enabled: boolean) => {
    if (!agentId) return;
    void save("tool:" + tool.name, () =>
      agentToolsApi.patch(agentId, tool.name, {
        enabled,
        source: tool.source,
        plugin_id: tool.plugin_id ?? null,
      }),
    );
  };
  // A group switch rewrites the built-in deny list in one request.
  const toggleGroup = (list: ToolSettingsItem[], enabled: boolean) => {
    if (!agentId || !tools) return;
    const names = new Set(
      list
        .filter((tool) => tool.source === "builtin" && tool.disableable)
        .map((tool) => tool.name),
    );
    const disabled = tools
      .filter((tool) => tool.source === "builtin")
      .filter((tool) => (names.has(tool.name) ? !enabled : !tool.enabled))
      .map((tool) => tool.name);
    void save("group", () =>
      agentToolsApi.put(agentId, { disabled_builtin: disabled }),
    );
  };
  // The web build has no local security page; desktop and self-hosted do.
  const canSeeSecurity =
    !isBotWebClient() && canAccessPath(user, "/admin/security");

  if (bots !== null && bots.length === 0)
    return (
      <Empty
        className={styles.center}
        description={t("botSettings.tools.noBots")}
      />
    );

  return (
    <div className={styles.toolsPage}>
      <div
        className={styles.botPicker}
        role="radiogroup"
        aria-label={t("botSettings.tools.setFor")}
      >
        <span className={styles.muted}>{t("botSettings.tools.setFor")}</span>
        {(bots ?? []).map((bot) => (
          <button
            key={bot.agent_id}
            type="button"
            role="radio"
            aria-checked={bot.agent_id === agentId}
            onClick={() => setAgentId(bot.agent_id)}
          >
            <BotCharacter bot={bot} size={20} badges={false} />
            {bot.name}
          </button>
        ))}
      </div>

      {failed ? (
        <Alert
          type="error"
          showIcon
          message={t("toolSettings.loadFailed")}
          action={
            <Button onClick={() => agentId && void load(agentId)}>
              {t("octopBot.retry")}
            </Button>
          }
        />
      ) : !tools ? (
        <Spin className={styles.center} />
      ) : (
        <div className={styles.toolGroups}>
          {groups.map(([key, list]) => {
            const switchable = list.filter((tool) => tool.disableable);
            const on = list.filter((tool) => tool.enabled).length;
            const builtinOnly = list.every((tool) => tool.source === "builtin");
            return (
              <section key={key} className={styles.toolGroup}>
                <header>
                  <span>
                    {t(`toolSettings.categories.${key}`, { defaultValue: key })}
                    <small>
                      {t("botSettings.tools.groupCount", {
                        on,
                        total: list.length,
                      })}
                    </small>
                  </span>
                  {builtinOnly && switchable.length > 0 && (
                    <Switch
                      checked={switchable.every((tool) => tool.enabled)}
                      loading={busy === "group"}
                      aria-label={t("botSettings.tools.groupSwitch", {
                        group: t(`toolSettings.categories.${key}`, {
                          defaultValue: key,
                        }),
                      })}
                      onChange={(enabled) => toggleGroup(list, enabled)}
                    />
                  )}
                </header>
                <ul>
                  {list.map((tool) => (
                    <li
                      key={
                        tool.source + ":" + (tool.plugin_id ?? "") + tool.name
                      }
                    >
                      <span>
                        {tool.label}
                        {tool.plugin_name && (
                          <Tag bordered={false}>{tool.plugin_name}</Tag>
                        )}
                        {tool.available === false && (
                          <Tag bordered={false} color="warning">
                            {t("toolSettings.unavailable")}
                          </Tag>
                        )}
                        {tool.description && <small>{tool.description}</small>}
                      </span>
                      <Tooltip
                        title={
                          tool.disableable
                            ? undefined
                            : t("botSettings.tools.required")
                        }
                      >
                        <Switch
                          size="small"
                          checked={tool.enabled}
                          disabled={!tool.disableable}
                          loading={busy === "tool:" + tool.name}
                          aria-label={tool.label}
                          onChange={(enabled) => toggle(tool, enabled)}
                        />
                      </Tooltip>
                    </li>
                  ))}
                </ul>
              </section>
            );
          })}
        </div>
      )}

      <section className={styles.hitlCard}>
        <ShieldCheck size={18} aria-hidden="true" />
        <span>
          <strong>{t("botSettings.tools.hitlTitle")}</strong>
          <small>
            {t(
              canSeeSecurity
                ? "botSettings.tools.hitlBody"
                : "botSettings.tools.hitlAdminOnly",
            )}
          </small>
        </span>
        {canSeeSecurity && (
          <Button
            onClick={() =>
              navigate("/admin/security", {
                state: { from: "/octop-bot/settings/tools/builtin" },
              })
            }
          >
            {t("botSettings.tools.hitlOpen")}
          </Button>
        )}
      </section>
    </div>
  );
}
