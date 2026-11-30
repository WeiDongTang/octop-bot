import { useEffect, useState } from "react";
import { Alert, Button, Drawer, Empty, Input, List } from "antd";
import { ArrowLeft, Folder, Paperclip, Search } from "lucide-react";
import { useTranslation } from "react-i18next";
import { octopBotApi, type GroupFile } from "../../api/modules/octopBot";
import { apiErrorMessage } from "../../utils/apiError";
import { saveBlobAsFile } from "../../utils/saveBlobAsFile";
import { fileIcon } from "./BotActivityLibrary";
import styles from "./index.module.less";

export default function GroupFiles({
  id,
  onClose,
  onAttach,
}: {
  id: string;
  onClose: () => void;
  onAttach?: (path: string) => void;
}) {
  const { t } = useTranslation();
  const [dirs, setDirs] = useState(["."]);
  const [files, setFiles] = useState<GroupFile[]>([]);
  const [query, setQuery] = useState("");
  const [pending, setPending] = useState(true);
  const [error, setError] = useState("");
  const [attempt, setAttempt] = useState(0);
  const path = dirs[dirs.length - 1];
  useEffect(() => {
    let live = true;
    setPending(true);
    setError("");
    setFiles([]);
    void octopBotApi
      .files(id, path)
      .then((next) => {
        if (live) setFiles(next);
      })
      .catch((e) => {
        if (live) setError(apiErrorMessage(e, t("octopBot.failed"), t));
      })
      .finally(() => {
        if (live) setPending(false);
      });
    return () => {
      live = false;
    };
  }, [id, path, t, attempt]);
  const open = async (file: GroupFile) => {
    if (file.is_dir) {
      setQuery("");
      setDirs((prev) => [...prev, file.path]);
      return;
    }
    try {
      await saveBlobAsFile(
        await octopBotApi.download(id, file.path),
        file.name,
      );
    } catch (e) {
      setError(apiErrorMessage(e, t("octopBot.failed"), t));
    }
  };
  const needle = query.trim().toLowerCase();
  const visible = needle
    ? files.filter((file) => file.name.toLowerCase().includes(needle))
    : files;
  return (
    <Drawer open title={t("octopBot.groupFiles")} onClose={onClose}>
      {dirs.length > 1 && (
        <Button
          type="text"
          className={styles.historyFilter}
          icon={<ArrowLeft size={15} />}
          onClick={() => {
            setQuery("");
            setDirs((prev) => prev.slice(0, -1));
          }}
        >
          {path}
        </Button>
      )}
      {(files.length > 0 || query) && (
        <Input
          allowClear
          className={styles.historyFilter}
          prefix={<Search size={14} />}
          placeholder={t("botGroupChat.searchFiles")}
          aria-label={t("botGroupChat.searchFiles")}
          value={query}
          onChange={(e) => setQuery(e.target.value)}
        />
      )}
      {error && (
        <Alert
          type="error"
          message={error}
          action={
            <Button size="small" onClick={() => setAttempt((n) => n + 1)}>
              {t("octopBot.retry")}
            </Button>
          }
        />
      )}
      <List
        loading={pending}
        dataSource={visible}
        locale={{
          emptyText: (
            <Empty
              image={Empty.PRESENTED_IMAGE_SIMPLE}
              description={t(
                needle
                  ? "botGroupChat.noMatchingFiles"
                  : "botGroupChat.emptyFiles",
              )}
            />
          ),
        }}
        renderItem={(file) => {
          const Icon = file.is_dir
            ? Folder
            : fileIcon({ name: file.name, mime: null });
          return (
            <List.Item
              key={file.path}
              actions={
                onAttach && !file.is_dir
                  ? [
                      <Button
                        key="attach"
                        type="text"
                        icon={<Paperclip size={15} />}
                        title={t("octopBot.attach", { name: file.name })}
                        aria-label={t("octopBot.attach", { name: file.name })}
                        onClick={() => onAttach(file.path)}
                      />,
                    ]
                  : undefined
              }
            >
              <Button
                type="text"
                icon={<Icon size={16} />}
                onClick={() => void open(file)}
              >
                {file.name}
              </Button>
            </List.Item>
          );
        }}
      />
    </Drawer>
  );
}
