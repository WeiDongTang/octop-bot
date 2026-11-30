import { useCallback, useEffect, useState } from "react";
import { Alert, Button, Drawer, Input, Spin } from "antd";
import { message } from "@/utils/antdMessage";
import { useTranslation } from "react-i18next";
import { octopBotApi } from "../../api/modules/octopBot";
import { apiErrorMessage } from "../../utils/apiError";
import styles from "./index.module.less";

export default function GroupMemory({
  id,
  onClose,
}: {
  id?: string;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const [text, setText] = useState<string | null>(null);
  const [savedText, setSavedText] = useState<string | null>(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    let live = true;
    setError("");
    setText(null);
    setSavedText(null);
    void octopBotApi
      .memory(id)
      .then((v) => {
        if (live) {
          setText(v.text);
          setSavedText(v.text);
        }
      })
      .catch((e) => {
        if (live) setError(apiErrorMessage(e, t("octopBot.failed"), t));
      });
    return () => {
      live = false;
    };
  }, [id, t, attempt]);
  const dirty = text !== null && savedText !== null && text !== savedText;
  const save = useCallback(async () => {
    if (text === null || saving) return;
    setError("");
    setSaving(true);
    try {
      await octopBotApi.saveMemory(text, id);
      setSavedText(text);
      void message.success(t("botGroupChat.memorySaved"));
      onClose();
    } catch (e) {
      setError(apiErrorMessage(e, t("octopBot.failed"), t));
    } finally {
      setSaving(false);
    }
  }, [text, saving, id, t, onClose]);
  const title = t(id ? "octopBot.groupMemory" : "octopBot.teamMemory");
  return (
    <Drawer
      open
      title={title}
      onClose={onClose}
      extra={
        <Button
          type="primary"
          disabled={text === null}
          loading={saving}
          onClick={() => void save()}
        >
          {t("octopBot.save")}
        </Button>
      }
    >
      <p className={styles.historyHelp}>{t("octopBot.memoryScope")}</p>
      {error && (
        <Alert
          type="error"
          message={error}
          action={
            text === null && (
              <Button size="small" onClick={() => setAttempt((n) => n + 1)}>
                {t("octopBot.retry")}
              </Button>
            )
          }
        />
      )}
      {text === null ? (
        !error && <Spin />
      ) : (
        <>
          <Input.TextArea
            value={text}
            autoSize={{ minRows: 12 }}
            aria-label={title}
            placeholder={id ? t("octopBot.groupMemoryPlaceholder") : undefined}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => {
              if (
                (e.metaKey || e.ctrlKey) &&
                e.key.toLowerCase() === "s" &&
                !e.nativeEvent.isComposing
              ) {
                e.preventDefault();
                void save();
              }
            }}
          />
          <div className={styles.sideActions}>
            <small className={styles.muted}>
              {dirty
                ? t("botGroupChat.memoryUnsaved")
                : t("botGroupChat.memoryShortcut")}
            </small>
            <small className={styles.muted}>
              {t("botGroupChat.memoryChars", { count: text.length })}
            </small>
          </div>
        </>
      )}
    </Drawer>
  );
}
