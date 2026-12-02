import { useCallback, useEffect, useState } from "react";
import {
  Alert,
  Button,
  Checkbox,
  Empty,
  Form,
  Input,
  Modal,
  Popconfirm,
  Radio,
  Select,
  Spin,
  Switch,
  Tag,
  Typography,
} from "antd";
import { KeyRound, Plus } from "lucide-react";
import { useTranslation } from "react-i18next";
import {
  apiTokensApi,
  type ApiScope,
  type ApiToken,
  type CreateApiTokenBody,
  type CreatedApiToken,
} from "../../../api/modules/apiTokens";
import { routerBasename } from "../../../utils/publicUrl";
import { octopBotApi, type WorkspaceBot } from "../../../api/modules/octopBot";
import { useServerTimezone } from "../../../hooks/useServerTimezone";
import { message } from "@/utils/antdMessage";
import { apiErrorMessage } from "../../../utils/apiError";
import { formatServerDateTime } from "../../../utils/formatMessageTime";
import styles from "./SettingsCenter.module.less";

const EXPIRY_OPTIONS = [null, 7, 30, 90, 365] as const;

interface CreateForm {
  name: string;
  scopes: ApiScope[];
  bots: "all" | "some";
  agent_ids: string[];
  expires_in_days: (typeof EXPIRY_OPTIONS)[number] | "never";
}

function baseUrl(): string {
  return new URL(
    (routerBasename() ?? "") + "/api/v1",
    window.location.origin,
  ).toString();
}

/** Personal API tokens and how to call the /api/v1 surface with them. */
export default function SettingsApi() {
  const { t } = useTranslation();
  const timeZone = useServerTimezone();
  const [tokens, setTokens] = useState<ApiToken[] | null>(null);
  const [bots, setBots] = useState<WorkspaceBot[]>([]);
  const [failed, setFailed] = useState(false);
  const [creating, setCreating] = useState(false);
  const [saving, setSaving] = useState(false);
  const [created, setCreated] = useState<CreatedApiToken | null>(null);
  const [busy, setBusy] = useState<string | null>(null);
  const [form] = Form.useForm<CreateForm>();

  const load = useCallback(async () => {
    setFailed(false);
    try {
      setTokens(await apiTokensApi.list());
    } catch {
      setFailed(true);
    }
  }, []);
  useEffect(() => {
    void load();
    let live = true;
    octopBotApi.workspace().then(
      (workspace) => live && setBots(workspace.bots),
      () => undefined,
    );
    return () => {
      live = false;
    };
  }, [load]);

  const botName = (id: string) =>
    bots.find((bot) => bot.agent_id === id)?.name ?? id;
  const run = async (key: string, work: () => Promise<unknown>) => {
    setBusy(key);
    try {
      await work();
      await load();
    } catch (error) {
      message.error(apiErrorMessage(error, t("botSettings.api.saveFailed"), t));
    } finally {
      setBusy(null);
    }
  };
  const submit = async (values: CreateForm) => {
    const body: CreateApiTokenBody = {
      name: values.name.trim(),
      scopes: values.scopes,
      agent_ids: values.bots === "some" ? values.agent_ids : null,
      expires_in_days:
        values.expires_in_days === "never" ? null : values.expires_in_days,
    };
    setSaving(true);
    try {
      setCreated(await apiTokensApi.create(body));
      setCreating(false);
      form.resetFields();
      await load();
    } catch (error) {
      message.error(apiErrorMessage(error, t("botSettings.api.saveFailed"), t));
    } finally {
      setSaving(false);
    }
  };
  const example = `curl -H "Authorization: Bearer $OCTOP_BOT_TOKEN" \\\n  ${baseUrl()}/bots`;

  return (
    <div className={styles.apiPage}>
      <section className={styles.card}>
        <div className={styles.cardHead}>
          <h2>{t("botSettings.api.title")}</h2>
        </div>
        <p className={styles.muted}>{t("botSettings.api.intro")}</p>
        <dl className={styles.apiFacts}>
          <dt>{t("botSettings.api.baseUrl")}</dt>
          <dd>
            <Typography.Text code copyable>
              {baseUrl()}
            </Typography.Text>
          </dd>
          <dt>{t("botSettings.api.example")}</dt>
          <dd>
            <Typography.Paragraph
              copyable={{ text: example }}
              className={styles.apiCode}
            >
              <pre>{example}</pre>
            </Typography.Paragraph>
          </dd>
        </dl>
        <p className={styles.muted}>{t("botSettings.api.endpoints")}</p>
      </section>

      <div className={styles.apiHead}>
        <h2>{t("botSettings.api.tokens")}</h2>
        <Button
          type="primary"
          icon={<Plus size={15} />}
          onClick={() => setCreating(true)}
        >
          {t("botSettings.api.create")}
        </Button>
      </div>

      {failed ? (
        <Alert
          type="error"
          showIcon
          message={t("botSettings.api.loadFailed")}
          action={
            <Button onClick={() => void load()}>{t("octopBot.retry")}</Button>
          }
        />
      ) : !tokens ? (
        <Spin className={styles.center} />
      ) : tokens.length === 0 ? (
        <Empty
          image={<KeyRound size={32} aria-hidden="true" />}
          description={t("botSettings.api.empty")}
        />
      ) : (
        <ul className={styles.tokenList}>
          {tokens.map((token) => (
            <li key={token.token_id} data-paused={token.paused || undefined}>
              <div className={styles.tokenMain}>
                <strong>{token.name}</strong>
                <code>{token.prefix}</code>
                <span className={styles.tokenTags}>
                  {token.scopes.map((scope) => (
                    <Tag key={scope} bordered={false}>
                      {t(`botSettings.api.scopes.${scope}`)}
                    </Tag>
                  ))}
                  <Tag bordered={false}>
                    {token.agent_ids === null
                      ? t("botSettings.api.allBots")
                      : token.agent_ids.map(botName).join("、")}
                  </Tag>
                </span>
                <small>
                  {[
                    token.expires_at
                      ? t("botSettings.api.expires", {
                          when: formatServerDateTime(
                            token.expires_at,
                            timeZone,
                          ),
                        })
                      : t("botSettings.api.neverExpires"),
                    token.last_used_at
                      ? t("botSettings.api.lastUsed", {
                          when: formatServerDateTime(
                            token.last_used_at,
                            timeZone,
                          ),
                        })
                      : t("botSettings.api.neverUsed"),
                  ].join(" · ")}
                </small>
              </div>
              <div className={styles.tokenActions}>
                <Switch
                  size="small"
                  checked={!token.paused}
                  loading={busy === "pause:" + token.token_id}
                  aria-label={t("botSettings.api.active", { name: token.name })}
                  onChange={(on) =>
                    void run("pause:" + token.token_id, () =>
                      apiTokensApi.update(token.token_id, { paused: !on }),
                    )
                  }
                />
                <Popconfirm
                  title={t("botSettings.api.revokeTitle", { name: token.name })}
                  description={t("botSettings.api.revokeBody")}
                  okText={t("botSettings.api.revoke")}
                  okButtonProps={{ danger: true }}
                  onConfirm={() =>
                    void run("revoke:" + token.token_id, () =>
                      apiTokensApi.revoke(token.token_id),
                    )
                  }
                >
                  <Button
                    danger
                    size="small"
                    loading={busy === "revoke:" + token.token_id}
                  >
                    {t("botSettings.api.revoke")}
                  </Button>
                </Popconfirm>
              </div>
            </li>
          ))}
        </ul>
      )}

      <Modal
        open={creating}
        title={t("botSettings.api.create")}
        okText={t("botSettings.api.createOk")}
        confirmLoading={saving}
        onOk={() => form.submit()}
        onCancel={() => setCreating(false)}
        destroyOnHidden
      >
        <Form<CreateForm>
          form={form}
          layout="vertical"
          onFinish={(values) => void submit(values)}
          initialValues={{
            scopes: ["read"],
            bots: "all",
            agent_ids: [],
            expires_in_days: 90,
          }}
        >
          <Form.Item
            name="name"
            label={t("botSettings.api.name")}
            rules={[{ required: true, whitespace: true, max: 60 }]}
          >
            <Input placeholder={t("botSettings.api.namePlaceholder")} />
          </Form.Item>
          <Form.Item
            name="scopes"
            label={t("botSettings.api.scopeLabel")}
            rules={[{ required: true, type: "array", min: 1 }]}
          >
            <Checkbox.Group
              options={(["read", "message"] as const).map((scope) => ({
                value: scope,
                label: (
                  <span className={styles.scopeOption}>
                    {t(`botSettings.api.scopes.${scope}`)}
                    <small>{t(`botSettings.api.scopeHints.${scope}`)}</small>
                  </span>
                ),
              }))}
            />
          </Form.Item>
          <Form.Item name="bots" label={t("botSettings.api.botsLabel")}>
            <Radio.Group>
              <Radio value="all">{t("botSettings.api.allBots")}</Radio>
              <Radio value="some">{t("botSettings.api.someBots")}</Radio>
            </Radio.Group>
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(a, b) => a.bots !== b.bots}>
            {({ getFieldValue }) =>
              getFieldValue("bots") === "some" && (
                <Form.Item
                  name="agent_ids"
                  rules={[{ required: true, type: "array", min: 1 }]}
                >
                  <Select
                    mode="multiple"
                    aria-label={t("botSettings.api.someBots")}
                    options={bots.map((bot) => ({
                      value: bot.agent_id,
                      label: bot.name,
                    }))}
                  />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item name="expires_in_days" label={t("botSettings.api.expiry")}>
            <Select
              options={EXPIRY_OPTIONS.map((days) => ({
                value: days ?? "never",
                label:
                  days === null
                    ? t("botSettings.api.neverExpires")
                    : t("botSettings.api.days", { count: days }),
              }))}
            />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={Boolean(created)}
        title={t("botSettings.api.createdTitle")}
        footer={
          <Button type="primary" onClick={() => setCreated(null)}>
            {t("botSettings.api.done")}
          </Button>
        }
        onCancel={() => setCreated(null)}
        maskClosable={false}
      >
        <Alert type="warning" showIcon message={t("botSettings.api.copyNow")} />
        <Typography.Paragraph copyable className={styles.apiCode}>
          {created?.token}
        </Typography.Paragraph>
      </Modal>
    </div>
  );
}
