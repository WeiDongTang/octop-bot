import { useState } from "react";
import { Alert, Empty, Input, List, Modal, Button } from "antd";
import { Search } from "lucide-react";
import { useTranslation } from "react-i18next";
import { octopBotApi, type ChatReference } from "../../api/modules/octopBot";
import { apiErrorMessage } from "../../utils/apiError";
import styles from "./index.module.less";
import { useHistorySearch } from "./useHistorySearch";

export default function ReferenceDialog({
  onClose,
  onPick,
}: {
  onClose: () => void;
  onPick: (text: string) => void;
}) {
  const { t } = useTranslation();
  const [q, setQ] = useState("");
  const [hover, setHover] = useState(0);
  const { rows, pending, error: searchError, retry } = useHistorySearch(q);
  const [inserting, setInserting] = useState(false);
  const [error, setError] = useState("");
  const activeIndex = Math.min(hover, Math.max(0, rows.length - 1));
  const insert = async (row: ChatReference) => {
    if (inserting) return;
    setInserting(true);
    setError("");
    try {
      const ref = await octopBotApi.reference(row);
      onPick(ref.text);
      onClose();
    } catch (e) {
      setError(apiErrorMessage(e, t("octopBot.failed"), t));
    } finally {
      setInserting(false);
    }
  };
  return (
    <Modal
      open
      title={t("octopBot.reference")}
      onCancel={onClose}
      footer={null}
    >
      <Input
        aria-label={t("octopBot.searchHistory")}
        autoFocus
        allowClear
        prefix={<Search size={15} />}
        value={q}
        maxLength={160}
        onChange={(e) => {
          setError("");
          setHover(0);
          setQ(e.target.value);
        }}
        onKeyDown={(e) => {
          if (
            e.nativeEvent.isComposing ||
            e.nativeEvent.keyCode === 229 ||
            !rows.length
          )
            return;
          if (e.key === "ArrowDown" || e.key === "ArrowUp") {
            e.preventDefault();
            setHover(
              (activeIndex + (e.key === "ArrowDown" ? 1 : -1) + rows.length) %
                rows.length,
            );
          } else if (e.key === "Home") {
            e.preventDefault();
            setHover(0);
          } else if (e.key === "End") {
            e.preventDefault();
            setHover(rows.length - 1);
          } else if (e.key === "Enter") {
            e.preventDefault();
            void insert(rows[activeIndex]);
          }
        }}
        placeholder={t("octopBot.searchHistory")}
      />
      {error && (
        <Alert
          className={styles.referenceAlert}
          type="error"
          showIcon
          message={error}
        />
      )}
      {searchError && (
        <Alert
          className={styles.referenceAlert}
          type="error"
          showIcon
          message={searchError}
          action={<Button onClick={retry}>{t("octopBot.retry")}</Button>}
        />
      )}
      {!q.trim() ? (
        <p className={styles.referenceHint}>{t("octopBot.referenceHint")}</p>
      ) : (
        <List<ChatReference>
          className={styles.referenceList}
          loading={pending && rows.length === 0}
          locale={{
            emptyText: (
              <Empty
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                description={t("octopBot.noMatches")}
              />
            ),
          }}
          dataSource={rows}
          renderItem={(row, index) => (
            <List.Item
              key={
                row.thread_id +
                ":" +
                String(row.message_seq ?? row.message_id ?? "")
              }
            >
              <Button
                className={styles.referenceRow}
                data-active={index === activeIndex || undefined}
                type="text"
                block
                disabled={inserting}
                onMouseMove={() => setHover(index)}
                onClick={() => void insert(row)}
              >
                <strong>
                  {row.title || t("chatWelcome.newChat")}
                  {" · "}
                  {t("octopBot.historyPart", { number: row.part })}
                </strong>
                <small>{row.excerpt}</small>
              </Button>
            </List.Item>
          )}
        />
      )}
    </Modal>
  );
}
