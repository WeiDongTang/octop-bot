import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { App, Button, Image, Input, Popover, Spin } from "antd";
import type { TextAreaRef } from "antd/es/input/TextArea";
import { ImagePlus, Menu, Send, Smile, UserRound } from "lucide-react";
import { useTranslation } from "react-i18next";

import {
  botFriendsApi,
  type ChatImage,
  type ChatMessage,
  type FriendChat,
  type PeerCard,
} from "../../api/modules/botFriends";
import type { FriendsState } from "../../hooks/useFriends";
import { useServerTimezone } from "../../hooks/useServerTimezone";
import { apiErrorMessage } from "../../utils/apiError";
import { FRIEND_EMOJI } from "../../utils/friendDirectory";
import { formatMessageTime } from "../../utils/formatMessageTime";
import { FriendAvatar, friendName } from "./FriendsDirectory";
import friendStyles from "./friends.module.less";

const RECALL_WINDOW_MS = 2 * 60_000;

type Row = ChatMessage & { pending?: boolean };

function clientId(): string {
  return (
    "web-" +
    (crypto.randomUUID?.() ?? Math.random().toString(36).slice(2) + Date.now())
  ).replace(/[^A-Za-z0-9_-]/g, "");
}

/** Insert or replace by id (or by the client id of my optimistic copy), oldest first. */
function merge(rows: Row[], incoming: Row[]): Row[] {
  const next = [...rows];
  for (const row of incoming) {
    const index = next.findIndex(
      (r) =>
        r.id === row.id ||
        (!!row.client_message_id &&
          r.client_message_id === row.client_message_id),
    );
    if (index >= 0) next[index] = row;
    else next.push(row);
  }
  return next.sort((a, b) => a.created_at.localeCompare(b.created_at));
}

/** A one-to-one chat with a Lynxce friend (the same chat as in the Lynxce app). */
export default function FriendChatRoom({
  friendId,
  state,
  onProfile,
  onMenu,
}: {
  friendId: string;
  state: FriendsState;
  onProfile: () => void;
  onMenu?: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const timeZone = useServerTimezone();
  const [chat, setChat] = useState<FriendChat | null>(null);
  const [rows, setRows] = useState<Row[]>([]);
  const [hasMore, setHasMore] = useState(false);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState("");
  const [text, setText] = useState("");
  const [uploading, setUploading] = useState(false);
  const [now, setNow] = useState(() => Date.now());
  const list = useRef<HTMLDivElement>(null);
  const file = useRef<HTMLInputElement>(null);
  const input = useRef<TextAreaRef>(null);
  const [emojiOpen, setEmojiOpen] = useState(false);
  const stick = useRef(true);
  const friend = state.friends.find((f) => f.user_id === friendId);
  const peer: PeerCard | null = chat?.peer ?? friend ?? null;
  const name = peer
    ? friendName(peer, new Map(friend ? [[friendId, friend]] : []))
    : "";
  const { subscribe, refreshChats } = state;

  const fail = useCallback(
    (error: unknown) =>
      void message.error(apiErrorMessage(error, t("botFriends.failed"), t)),
    [message, t],
  );

  // Open the chat and its latest page.
  useEffect(() => {
    let alive = true;
    setChat(null);
    setRows([]);
    setLoading(true);
    setFailed("");
    stick.current = true;
    botFriendsApi
      .openChat(friendId)
      .then(async (opened) => {
        const page = await botFriendsApi.messages(opened.id);
        if (!alive) return;
        setChat(opened);
        setRows(merge([], page.items));
        setHasMore(page.has_more);
      })
      .catch((error) => {
        if (alive) setFailed(apiErrorMessage(error, t("botFriends.failed"), t));
      })
      .finally(() => alive && setLoading(false));
    return () => {
      alive = false;
    };
  }, [friendId, t]);

  // Live messages and unsends for this chat.
  const chatId = chat?.id;
  useEffect(() => {
    if (!chatId) return;
    return subscribe((event) => {
      if (!("conversation_id" in event) || event.conversation_id !== chatId)
        return;
      if (event.type === "message.created")
        setRows((current) => merge(current, [event.message]));
      else if (event.type === "message.recalled")
        setRows((current) =>
          current.map((row) =>
            row.id === event.message_id
              ? { ...row, recalled: true, content: "", attachments: [] }
              : row,
          ),
        );
    });
  }, [chatId, subscribe]);

  // Read up to the newest message while the chat is on screen.
  const newest = rows.filter((r) => !r.pending).at(-1)?.id;
  useEffect(() => {
    if (!chatId || !newest || document.visibilityState !== "visible") return;
    void botFriendsApi
      .markRead(chatId, newest)
      .then(() => refreshChats())
      .catch(() => undefined);
  }, [chatId, newest, refreshChats]);

  useEffect(() => {
    const node = list.current;
    if (node && stick.current) node.scrollTop = node.scrollHeight;
  }, [rows]);

  // Unsend links disappear when their two minutes are up.
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 15_000);
    return () => window.clearInterval(timer);
  }, []);

  const older = async () => {
    if (!chatId || !rows[0]) return;
    stick.current = false;
    try {
      const page = await botFriendsApi.messages(chatId, rows[0].id);
      setRows((current) => merge(current, page.items));
      setHasMore(page.has_more);
    } catch (error) {
      fail(error);
    }
  };

  const send = async (content: string, images: ChatImage[] = []) => {
    if (!chatId || (!content.trim() && images.length === 0)) return;
    const id = clientId();
    stick.current = true;
    const draft: Row = {
      id: "pending-" + id,
      conversation_id: chatId,
      sender_id: "",
      sender_kind: "user",
      sender_name: "",
      sender_avatar_url: "",
      content,
      attachments: images,
      client_message_id: id,
      recalled: false,
      created_at: new Date().toISOString(),
      pending: true,
    };
    setRows((current) => merge(current, [draft]));
    try {
      const sent = await botFriendsApi.sendMessage(chatId, {
        content,
        client_message_id: id,
        images: images
          .filter((image) => image.key)
          .map((image) => ({
            key: image.key!,
            name: image.name,
            mime_type: image.mime_type,
            size_bytes: image.size_bytes,
            width: image.width,
            height: image.height,
          })),
      });
      setRows((current) => merge(current, [sent]));
      void refreshChats();
    } catch (error) {
      setRows((current) => current.filter((row) => row.id !== draft.id));
      if (content) setText((value) => value || content);
      fail(error);
    }
  };

  const pickImage = async (picked: File | undefined) => {
    if (!picked || !chatId) return;
    if (!picked.type.startsWith("image/") || picked.size > 20 * 1024 * 1024) {
      void message.warning(t("apiErrors.FRIEND_ATTACHMENT_INVALID"));
      return;
    }
    setUploading(true);
    try {
      const image = await botFriendsApi.uploadImage(chatId, picked);
      await send("", [image]);
    } catch (error) {
      fail(error);
    } finally {
      setUploading(false);
    }
  };

  const recall = async (row: Row) => {
    if (!chatId) return;
    try {
      await botFriendsApi.recall(chatId, row.id);
      setRows((current) =>
        current.map((r) =>
          r.id === row.id
            ? { ...r, recalled: true, content: "", attachments: [] }
            : r,
        ),
      );
    } catch (error) {
      fail(error);
    }
  };

  /** Put an emoji where the caret is (or over the selection), keeping the caret after it. */
  const insertEmoji = (emoji: string) => {
    const area = input.current?.resizableTextArea?.textArea;
    const start = area?.selectionStart ?? text.length;
    const end = area?.selectionEnd ?? text.length;
    setText((text.slice(0, start) + emoji + text.slice(end)).slice(0, 4000));
    requestAnimationFrame(() => {
      area?.focus();
      area?.setSelectionRange(start + emoji.length, start + emoji.length);
    });
  };

  const mineOf = useMemo(
    () => (row: Row) =>
      row.pending || (row.sender_kind === "user" && row.sender_id !== friendId),
    [friendId],
  );

  return (
    <div className={friendStyles.chat}>
      <div className={friendStyles.chatHeader}>
        {onMenu && (
          <Button
            type="text"
            icon={<Menu size={17} />}
            aria-label={t("botDirectory.expand")}
            onClick={onMenu}
          />
        )}
        {peer && <FriendAvatar person={peer} size={30} />}
        <strong>{name}</strong>
        <Button
          type="text"
          icon={<UserRound size={17} />}
          aria-label={t("botFriends.profile")}
          title={t("botFriends.profile")}
          onClick={onProfile}
        />
      </div>
      <div
        className={friendStyles.messages}
        ref={list}
        onScroll={(e) => {
          const node = e.currentTarget;
          stick.current =
            node.scrollHeight - node.scrollTop - node.clientHeight < 60;
        }}
      >
        {loading ? (
          <Spin />
        ) : failed ? (
          <div className={friendStyles.system}>{failed}</div>
        ) : (
          <>
            {hasMore && (
              <Button type="link" size="small" onClick={() => void older()}>
                {t("botFriends.older")}
              </Button>
            )}
            {rows.length === 0 && (
              <div className={friendStyles.system}>
                {t("botFriends.sayHello", { name })}
              </div>
            )}
            {rows.map((row) => {
              const mine = mineOf(row);
              if (row.recalled)
                return (
                  <div key={row.id} className={friendStyles.system}>
                    {mine
                      ? t("botFriends.youRecalled")
                      : t("botFriends.theyRecalled", { name })}
                  </div>
                );
              if (row.sender_kind === "system")
                return (
                  <div key={row.id} className={friendStyles.system}>
                    {row.content}
                  </div>
                );
              const at = Date.parse(row.created_at);
              return (
                <div
                  key={row.id}
                  className={friendStyles.message}
                  data-mine={mine}
                  data-pending={row.pending || undefined}
                >
                  {!mine && peer && <FriendAvatar person={peer} size={32} />}
                  <div className={friendStyles.bubbleWrap}>
                    {row.attachments.length > 0 && (
                      <div className={friendStyles.images}>
                        <Image.PreviewGroup>
                          {row.attachments.map((image, index) =>
                            image.url ? (
                              <Image
                                key={image.key ?? index}
                                src={image.url}
                                alt={image.name ?? ""}
                                preview={{ mask: false }}
                              />
                            ) : (
                              <span
                                key={image.key ?? index}
                                className={friendStyles.muted}
                              >
                                {t("botFriends.imageUnavailable")}
                              </span>
                            ),
                          )}
                        </Image.PreviewGroup>
                      </div>
                    )}
                    {row.content && (
                      <div className={friendStyles.bubble}>{row.content}</div>
                    )}
                    <div className={friendStyles.meta}>
                      <span>
                        {row.pending
                          ? t("botFriends.sending")
                          : formatMessageTime(at, timeZone)}
                      </span>
                      {mine && !row.pending && now - at < RECALL_WINDOW_MS && (
                        <button type="button" onClick={() => void recall(row)}>
                          {t("botFriends.recall")}
                        </button>
                      )}
                    </div>
                  </div>
                </div>
              );
            })}
          </>
        )}
      </div>
      <div className={friendStyles.composer}>
        <input
          ref={file}
          type="file"
          accept="image/*"
          hidden
          onChange={(e) => {
            void pickImage(e.target.files?.[0]);
            e.target.value = "";
          }}
        />
        <Button
          type="text"
          icon={<ImagePlus size={18} />}
          aria-label={t("botFriends.sendImage")}
          title={t("botFriends.sendImage")}
          loading={uploading}
          disabled={!chatId}
          onClick={() => file.current?.click()}
        />
        <Popover
          open={emojiOpen}
          onOpenChange={setEmojiOpen}
          trigger="click"
          placement="topLeft"
          arrow={false}
          content={
            <div
              className={friendStyles.emojiGrid}
              role="listbox"
              aria-label={t("botFriends.emoji")}
            >
              {FRIEND_EMOJI.map((emoji) => (
                <button
                  key={emoji}
                  type="button"
                  role="option"
                  aria-selected={false}
                  onClick={() => insertEmoji(emoji)}
                >
                  {emoji}
                </button>
              ))}
            </div>
          }
        >
          <Button
            type="text"
            icon={<Smile size={18} />}
            aria-label={t("botFriends.emoji")}
            title={t("botFriends.emoji")}
            disabled={!chatId}
          />
        </Popover>
        <Input.TextArea
          ref={input}
          id="friend-chat-input"
          autoSize={{ minRows: 1, maxRows: 6 }}
          maxLength={4000}
          value={text}
          disabled={!chatId}
          placeholder={t("botFriends.inputPlaceholder", { name })}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => {
            if (
              e.key === "Enter" &&
              !e.shiftKey &&
              !e.nativeEvent.isComposing
            ) {
              e.preventDefault();
              const content = text;
              setText("");
              void send(content);
            }
          }}
        />
        <Button
          type="primary"
          icon={<Send size={16} />}
          aria-label={t("botFriends.send")}
          disabled={!chatId || !text.trim()}
          onClick={() => {
            const content = text;
            setText("");
            void send(content);
          }}
        />
      </div>
    </div>
  );
}
