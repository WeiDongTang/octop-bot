import { lazy, Suspense, useEffect, useState } from "react";
import { Button, Empty, Spin } from "antd";
import { ExternalLink, Smartphone } from "lucide-react";
import { useTranslation } from "react-i18next";
import { useNavigate } from "react-router-dom";
import { octopBotApi, type BotWorkspace } from "../../../api/modules/octopBot";
import {
  BOT_HOME,
  type BotSettingsSection,
} from "../../../utils/botClientRoute";
import { CapabilityPage } from "../BotCapabilities";
import { BotCharacter, GroupCharacter } from "../BotCharacter";
import { OCTOP_BOT_SITE } from "../botWebsite";
import SettingsConnectors from "./SettingsConnectors";
import SettingsBuiltinTools from "./SettingsBuiltinTools";
import SettingsApi from "./SettingsApi";
import { tabCapability, type SettingsTab } from "./settingsModel";
import styles from "./SettingsCenter.module.less";

const EnvironmentsPage = lazy(() => import("../../Settings/Environments"));

/** Bots and group chats, each opening its conversation. */
function TeamMembers() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const [workspace, setWorkspace] = useState<BotWorkspace | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let live = true;
    octopBotApi.workspace().then(
      (value) => live && setWorkspace(value),
      () => live && setFailed(true),
    );
    return () => {
      live = false;
    };
  }, []);
  if (failed) return <Empty description={t("botSettings.team.loadFailed")} />;
  if (!workspace) return <Spin className={styles.center} />;
  const bots = new Map(workspace.bots.map((bot) => [bot.agent_id, bot]));
  return (
    <div className={styles.memberLists}>
      <section>
        <h2>
          {t("botSettings.team.bots")} · {workspace.bots.length}
        </h2>
        <ul className={styles.memberList}>
          {workspace.bots.map((bot) => (
            <li key={bot.agent_id}>
              <BotCharacter bot={bot} size={36} badges={false} />
              <span className={styles.memberText}>
                <strong>{bot.name}</strong>
                <small>
                  {bot.is_main
                    ? t("botSettings.team.chief")
                    : bot.description || t("botSettings.team.noDescription")}
                </small>
              </span>
              <Button
                onClick={() =>
                  navigate(
                    BOT_HOME + "/bots/" + encodeURIComponent(bot.agent_id),
                  )
                }
              >
                {t("botSettings.team.open")}
              </Button>
            </li>
          ))}
        </ul>
      </section>
      <section>
        <h2>
          {t("botSettings.team.groups")} · {workspace.groups.length}
        </h2>
        {workspace.groups.length === 0 ? (
          <p className={styles.muted}>{t("botSettings.team.noGroups")}</p>
        ) : (
          <ul className={styles.memberList}>
            {workspace.groups.map((group) => (
              <li key={group.group_id}>
                <GroupCharacter
                  members={group.member_ids
                    .map((id) => bots.get(id))
                    .filter((bot) => bot !== undefined)}
                  size={36}
                />
                <span className={styles.memberText}>
                  <strong>{group.name}</strong>
                  <small>
                    {t("botSettings.team.groupMembers", {
                      count: group.member_ids.length,
                    })}
                  </small>
                </span>
                <Button
                  onClick={() =>
                    navigate(
                      BOT_HOME +
                        "/groups/" +
                        encodeURIComponent(group.group_id),
                    )
                  }
                >
                  {t("botSettings.team.open")}
                </Button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}

/** The phone apps sign in with the same account; nothing to pair here. */
function PhonePanel() {
  const { t } = useTranslation();
  return (
    <section className={styles.phone}>
      <span className={styles.phoneIcon} aria-hidden="true">
        <Smartphone size={28} />
      </span>
      <h2>{t("botSettings.phone.title")}</h2>
      <p>{t("botSettings.phone.body")}</p>
      <Button
        type="primary"
        icon={<ExternalLink size={15} />}
        href={OCTOP_BOT_SITE}
        target="_blank"
        rel="noopener noreferrer"
      >
        {t("botSettings.phone.download")}
      </Button>
      <small>{t("botSettings.phone.note")}</small>
    </section>
  );
}

export default function SettingsTabs({
  section,
  tabs,
  current,
  onTab,
}: {
  section: BotSettingsSection;
  tabs: SettingsTab[];
  current: SettingsTab;
  onTab: (tab: SettingsTab) => void;
}) {
  const { t } = useTranslation();
  const capability = tabCapability(current);
  return (
    <div className={styles.tabbed}>
      <header className={styles.pageHead}>
        <h1>{t(`botSettings.sections.${section}`)}</h1>
      </header>
      {tabs.length > 1 && (
        <div
          className={styles.tabs}
          role="tablist"
          aria-label={t(`botSettings.sections.${section}`)}
        >
          {tabs.map((tab) => (
            <button
              key={tab}
              type="button"
              role="tab"
              aria-selected={tab === current}
              onClick={() => onTab(tab)}
            >
              {t(`botSettings.tabs.${tab}`)}
            </button>
          ))}
        </div>
      )}
      <div className={styles.tabBody} role="tabpanel">
        {current === "connectors" ? (
          <SettingsConnectors />
        ) : current === "api" ? (
          <SettingsApi />
        ) : current === "builtin" ? (
          <SettingsBuiltinTools />
        ) : current === "secrets" ? (
          <div className={styles.embedPad}>
            <Suspense fallback={<Spin className={styles.center} />}>
              <EnvironmentsPage />
            </Suspense>
          </div>
        ) : capability ? (
          <CapabilityPage key={capability} section={capability} />
        ) : current === "members" ? (
          <TeamMembers />
        ) : (
          <PhonePanel />
        )}
      </div>
    </div>
  );
}
