import { useMemo } from "react";
import { Button, Spin } from "antd";
import { Ban, UserPlus, Users } from "lucide-react";
import { useTranslation } from "react-i18next";

import type { Friend, PeerCard } from "../../api/modules/botFriends";
import type { FriendsState } from "../../hooks/useFriends";
import { groupByInitial } from "../../utils/friendDirectory";
import directory from "./directory.module.less";
import friendStyles from "./friends.module.less";
import styles from "./index.module.less";

export type FriendView = "chat" | "profile" | "requests" | "blocked";

export function friendName(
  person: PeerCard,
  friends?: Map<string, Friend>,
): string {
  return friends?.get(person.user_id)?.remark || person.display_name;
}

export function FriendAvatar({
  person,
  size = 34,
}: {
  person: PeerCard;
  size?: number;
}) {
  const style = { width: size, height: size, fontSize: size * 0.42 };
  return person.avatar_url ? (
    <img
      className={friendStyles.avatar}
      src={person.avatar_url}
      alt=""
      style={style}
    />
  ) : (
    <span className={friendStyles.avatar} style={style} aria-hidden>
      {person.display_name.trim().charAt(0) || "?"}
    </span>
  );
}

function Row({
  icon,
  title,
  subtitle,
  unread = 0,
  selected,
  onClick,
}: {
  icon: React.ReactNode;
  title: string;
  subtitle?: string;
  unread?: number;
  selected: boolean;
  onClick: () => void;
}) {
  const { t } = useTranslation();
  return (
    <div
      className={directory.contact}
      data-selected={selected}
      data-unread={unread > 0 || undefined}
    >
      <button
        type="button"
        className={directory.contactButton}
        onClick={onClick}
        title={title}
        aria-current={selected ? "page" : undefined}
      >
        {icon}
        <span className={directory.contactText}>
          <strong>{title}</strong>
          {subtitle !== undefined && <small>{subtitle}</small>}
        </span>
        {unread > 0 && (
          <b
            className={styles.unread}
            aria-label={t("botNotify.unreadCount", { count: unread })}
          >
            {unread > 99 ? "99+" : unread}
          </b>
        )}
      </button>
    </div>
  );
}

/** The friends tab of the Bot directory: requests, recent friend chats and friends A–Z. */
export default function FriendsDirectory({
  state,
  view,
  selectedId,
  onOpen,
  onAdd,
  onSignIn,
}: {
  state: FriendsState;
  view?: FriendView;
  selectedId?: string;
  onOpen: (view: FriendView, userId?: string) => void;
  onAdd: () => void;
  onSignIn: () => void;
}) {
  const { t } = useTranslation();
  const byId = useMemo(
    () => new Map(state.friends.map((f) => [f.user_id, f])),
    [state.friends],
  );
  const sections = useMemo(
    () => groupByInitial(state.friends, (f) => f.remark || f.display_name),
    [state.friends],
  );
  const recent = useMemo(
    () =>
      state.chats
        .filter((chat) => chat.peer && chat.last_message)
        .sort((a, b) =>
          (b.last_message_at ?? "").localeCompare(a.last_message_at ?? ""),
        ),
    [state.chats],
  );

  if (state.available === null || (state.available && !state.loaded))
    return (
      <div className={styles.center}>
        <Spin size="small" />
      </div>
    );
  if (!state.available)
    return (
      <div className={friendStyles.guide}>
        <strong>{t("botFriends.signInTitle")}</strong>
        {t("botFriends.signInBody")}
        <div>
          <Button type="primary" size="small" onClick={onSignIn}>
            {t("botFriends.signIn")}
          </Button>
        </div>
      </div>
    );
  return (
    <>
      <section>
        <Row
          icon={
            <span className={friendStyles.toolIcon}>
              <Users size={17} />
            </span>
          }
          title={t("botFriends.newFriends")}
          unread={state.pendingRequests}
          selected={view === "requests"}
          onClick={() => onOpen("requests")}
        />
        <Row
          icon={
            <span className={friendStyles.toolIcon}>
              <UserPlus size={17} />
            </span>
          }
          title={t("botFriends.add")}
          selected={false}
          onClick={onAdd}
        />
        <Row
          icon={
            <span className={friendStyles.toolIcon}>
              <Ban size={17} />
            </span>
          }
          title={t("botFriends.blockedList")}
          selected={view === "blocked"}
          onClick={() => onOpen("blocked")}
        />
      </section>
      {recent.length > 0 && (
        <section>
          <h3 className={directory.contactHeading}>
            <span>{t("botFriends.recentChats")}</span>
          </h3>
          {recent.map((chat) => (
            <Row
              key={chat.id}
              icon={<FriendAvatar person={chat.peer!} />}
              title={friendName(chat.peer!, byId)}
              subtitle={chat.last_message?.preview ?? ""}
              unread={chat.muted ? 0 : chat.unread_count}
              selected={view === "chat" && selectedId === chat.peer!.user_id}
              onClick={() => onOpen("chat", chat.peer!.user_id)}
            />
          ))}
        </section>
      )}
      {sections.length === 0 ? (
        <p className={friendStyles.guide}>{t("botFriends.empty")}</p>
      ) : (
        sections.map((section) => (
          <section key={section.letter}>
            <h3 className={directory.contactHeading}>
              <span>{section.letter}</span>
            </h3>
            {section.items.map((friend) => (
              <Row
                key={friend.user_id}
                icon={<FriendAvatar person={friend} />}
                title={friend.remark || friend.display_name}
                subtitle={friend.remark ? friend.display_name : undefined}
                selected={view === "profile" && selectedId === friend.user_id}
                onClick={() => onOpen("profile", friend.user_id)}
              />
            ))}
          </section>
        ))
      )}
    </>
  );
}
