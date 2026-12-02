import { useCallback, useEffect, useState } from "react";
import {
  App,
  Button,
  Empty,
  Input,
  Modal,
  Popconfirm,
  Radio,
  Segmented,
  Spin,
  Tag,
} from "antd";
import { QRCodeSVG } from "qrcode.react";
import { useTranslation } from "react-i18next";

import {
  botFriendsApi,
  REPORT_REASONS,
  type FriendCard,
  type FriendRequest,
  type FriendSource,
  type MyCard,
  type PeerCard,
  type ReportReason,
} from "../../api/modules/botFriends";
import type { FriendsState } from "../../hooks/useFriends";
import { apiErrorMessage } from "../../utils/apiError";
import { parseFriendLink } from "../../utils/friendDirectory";
import { FriendAvatar, friendName } from "./FriendsDirectory";
import friendStyles from "./friends.module.less";

function useFail() {
  const { t } = useTranslation();
  const { message } = App.useApp();
  return useCallback(
    (error: unknown) =>
      void message.error(apiErrorMessage(error, t("botFriends.failed"), t)),
    [message, t],
  );
}

/** Ask someone to be my friend, with an optional note. */
function RequestButton({
  card,
  source,
  onSent,
}: {
  card: FriendCard;
  source?: FriendSource;
  onSent: (autoAccepted: boolean) => void;
}) {
  const { t } = useTranslation();
  const fail = useFail();
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  if (card.relation === "self")
    return <span className={friendStyles.muted}>{t("botFriends.self")}</span>;
  if (card.relation === "friend")
    return <Tag color="green">{t("botFriends.already")}</Tag>;
  if (card.relation === "pending_out")
    return <Tag>{t("botFriends.waiting")}</Tag>;
  const send = async () => {
    setBusy(true);
    try {
      const sent = await botFriendsApi.sendRequest(
        card.user_id,
        note.trim(),
        source,
      );
      onSent(sent.auto_accepted);
    } catch (error) {
      fail(error);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className={friendStyles.linkRow}>
      {card.relation !== "pending_in" && (
        <Input
          id="friend-request-note"
          maxLength={120}
          value={note}
          placeholder={t("botFriends.notePlaceholder")}
          onChange={(e) => setNote(e.target.value)}
        />
      )}
      <Button type="primary" loading={busy} onClick={() => void send()}>
        {card.relation === "pending_in"
          ? t("botFriends.acceptThem")
          : t("botFriends.sendRequest")}
      </Button>
    </div>
  );
}

function PersonLine({
  person,
  subtitle,
  children,
}: {
  person: PeerCard;
  subtitle?: string;
  children?: React.ReactNode;
}) {
  return (
    <div className={friendStyles.person}>
      <FriendAvatar person={person} size={40} />
      <span className={friendStyles.personText}>
        <strong>{person.display_name}</strong>
        {subtitle && <small>{subtitle}</small>}
      </span>
      {children}
    </div>
  );
}

/** Add a friend by phone number or invite link, and share my own card. */
export function AddFriendDialog({
  state,
  onClose,
  onOpenProfile,
}: {
  state: FriendsState;
  onClose: () => void;
  onOpenProfile: (userId: string) => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const fail = useFail();
  const [tab, setTab] = useState<"find" | "mine">("find");
  const [phone, setPhone] = useState("");
  const [link, setLink] = useState("");
  const [found, setFound] = useState<{
    card: FriendCard | null;
    source: FriendSource;
  }>();
  const [searching, setSearching] = useState(false);
  const [mine, setMine] = useState<MyCard>();

  useEffect(() => {
    if (tab !== "mine" || mine) return;
    botFriendsApi.myCard().then(setMine, fail);
  }, [tab, mine, fail]);

  const search = async (by: "phone" | "link") => {
    setSearching(true);
    setFound(undefined);
    try {
      if (by === "phone") {
        const card = await botFriendsApi.searchPhone(phone.trim());
        setFound({ card, source: "phone" });
      } else {
        const userId = parseFriendLink(link);
        if (!userId) {
          void message.warning(t("botFriends.badLink"));
          return;
        }
        setFound({ card: await botFriendsApi.card(userId), source: "link" });
      }
    } catch (error) {
      fail(error);
    } finally {
      setSearching(false);
    }
  };

  const copy = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      void message.success(t("botFriends.copied"));
    } catch {
      void message.info(text);
    }
  };

  return (
    <Modal
      open
      title={t("botFriends.add")}
      footer={null}
      onCancel={onClose}
      destroyOnClose
    >
      <div className={friendStyles.panelInner}>
        <Segmented
          block
          value={tab}
          onChange={(value) => setTab(value as typeof tab)}
          options={[
            { value: "find", label: t("botFriends.findTab") },
            { value: "mine", label: t("botFriends.myCard") },
          ]}
        />
        {tab === "find" ? (
          <>
            <Input.Search
              id="friend-search-phone"
              inputMode="tel"
              maxLength={20}
              value={phone}
              placeholder={t("botFriends.phonePlaceholder")}
              enterButton={t("botFriends.search")}
              loading={searching}
              onChange={(e) => setPhone(e.target.value)}
              onSearch={() => phone.trim() && void search("phone")}
            />
            <Input.Search
              id="friend-search-link"
              value={link}
              placeholder={t("botFriends.linkPlaceholder")}
              enterButton={t("botFriends.open")}
              onChange={(e) => setLink(e.target.value)}
              onSearch={() => link.trim() && void search("link")}
            />
            <small className={friendStyles.muted}>
              {t("botFriends.findHint")}
            </small>
            {found &&
              (found.card ? (
                <PersonLine person={found.card}>
                  <Button
                    size="small"
                    type="link"
                    onClick={() => {
                      onOpenProfile(found.card!.user_id);
                      onClose();
                    }}
                  >
                    {t("botFriends.profile")}
                  </Button>
                </PersonLine>
              ) : (
                <Empty description={t("botFriends.notFound")} />
              ))}
            {found?.card && (
              <RequestButton
                card={found.card}
                source={found.source}
                onSent={(auto) => {
                  void message.success(
                    t(auto ? "botFriends.nowFriends" : "botFriends.sent"),
                  );
                  void state.refreshFriends();
                  void state.refreshChats();
                  onClose();
                }}
              />
            )}
          </>
        ) : !mine ? (
          <Spin />
        ) : (
          <>
            <PersonLine person={mine} />
            <div className={friendStyles.qr}>
              <QRCodeSVG value={mine.qr_payload} size={168} />
            </div>
            <small className={friendStyles.muted}>
              {t("botFriends.qrHint")}
            </small>
            <div className={friendStyles.linkRow}>
              <Input id="friend-invite-link" readOnly value={mine.invite_url} />
              <Button onClick={() => void copy(mine.invite_url)}>
                {t("botFriends.copyLink")}
              </Button>
            </div>
          </>
        )}
      </div>
    </Modal>
  );
}

function ReportDialog({
  person,
  onClose,
}: {
  person: PeerCard;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const fail = useFail();
  const [reason, setReason] = useState<ReportReason>(REPORT_REASONS[0]);
  const [details, setDetails] = useState("");
  const [busy, setBusy] = useState(false);
  return (
    <Modal
      open
      title={t("botFriends.reportTitle", { name: person.display_name })}
      okText={t("botFriends.report")}
      okButtonProps={{ danger: true, loading: busy }}
      onCancel={onClose}
      onOk={async () => {
        setBusy(true);
        try {
          await botFriendsApi.report(person.user_id, reason, details.trim());
          void message.success(t("botFriends.reported"));
          onClose();
        } catch (error) {
          fail(error);
        } finally {
          setBusy(false);
        }
      }}
    >
      <div className={friendStyles.panelInner}>
        <Radio.Group
          value={reason}
          onChange={(e) => setReason(e.target.value as ReportReason)}
          options={REPORT_REASONS.map((value, index) => ({
            value,
            label: t("botFriends.reasons." + index),
          }))}
        />
        <Input.TextArea
          id="friend-report-details"
          rows={3}
          maxLength={1000}
          value={details}
          placeholder={t("botFriends.reportDetails")}
          onChange={(e) => setDetails(e.target.value)}
        />
      </div>
    </Modal>
  );
}

/** Someone's card: chat, remark, remove, block, report — or ask them to be my friend. */
export function FriendProfile({
  userId,
  state,
  onChat,
  onRequests,
}: {
  userId: string;
  state: FriendsState;
  onChat: (userId: string) => void;
  onRequests: () => void;
}) {
  const { t } = useTranslation();
  const { message } = App.useApp();
  const fail = useFail();
  const [card, setCard] = useState<FriendCard | null>(null);
  const [remark, setRemark] = useState<string>();
  const [reporting, setReporting] = useState(false);
  const friend = state.friends.find((f) => f.user_id === userId);

  const load = useCallback(() => {
    setCard(null);
    botFriendsApi.card(userId).then(setCard, fail);
  }, [userId, fail]);
  useEffect(load, [load]);
  useEffect(() => setRemark(undefined), [userId]);

  const run = async (action: () => Promise<unknown>, done: string) => {
    try {
      await action();
      void message.success(done);
      await Promise.all([state.refreshFriends(), state.refreshChats()]);
      load();
    } catch (error) {
      fail(error);
    }
  };

  if (!card)
    return (
      <div className={friendStyles.panel}>
        <Spin />
      </div>
    );
  const isFriend = card.relation === "friend";
  return (
    <div className={friendStyles.panel}>
      <div className={friendStyles.panelInner}>
        <div className={friendStyles.profileHead}>
          <FriendAvatar person={card} size={64} />
          <div>
            <h2>{friend?.remark || card.display_name}</h2>
            {friend?.remark && (
              <div className={friendStyles.muted}>
                {t("botFriends.nickname", { name: card.display_name })}
              </div>
            )}
            {friend?.source && (
              <div className={friendStyles.muted}>
                {t("botFriends.sources." + friend.source, {
                  defaultValue: "",
                })}
              </div>
            )}
            {card.blocked && <Tag color="red">{t("botFriends.blocked")}</Tag>}
          </div>
        </div>
        {isFriend ? (
          <>
            <div className={friendStyles.actions}>
              <Button type="primary" onClick={() => onChat(userId)}>
                {t("botFriends.message")}
              </Button>
            </div>
            <div className={friendStyles.linkRow}>
              <Input
                id="friend-remark"
                maxLength={40}
                value={remark ?? friend?.remark ?? ""}
                placeholder={t("botFriends.remarkPlaceholder")}
                onChange={(e) => setRemark(e.target.value)}
              />
              <Button
                disabled={remark === undefined}
                onClick={() =>
                  void run(
                    () => botFriendsApi.setRemark(userId, remark ?? ""),
                    t("botFriends.saved"),
                  ).then(() => setRemark(undefined))
                }
              >
                {t("botFriends.saveRemark")}
              </Button>
            </div>
          </>
        ) : card.relation === "pending_in" ? (
          <Button type="primary" onClick={onRequests}>
            {t("botFriends.reviewRequest")}
          </Button>
        ) : card.blocked ? null : (
          <RequestButton
            card={card}
            onSent={(auto) =>
              void run(
                async () => undefined,
                t(auto ? "botFriends.nowFriends" : "botFriends.sent"),
              )
            }
          />
        )}
        <div className={friendStyles.actions}>
          {isFriend && (
            <Popconfirm
              title={t("botFriends.removeConfirm", {
                name: friendName(
                  card,
                  new Map(friend ? [[userId, friend]] : []),
                ),
              })}
              okButtonProps={{ danger: true }}
              onConfirm={() =>
                run(() => botFriendsApi.remove(userId), t("botFriends.removed"))
              }
            >
              <Button danger>{t("botFriends.remove")}</Button>
            </Popconfirm>
          )}
          {card.blocked ? (
            <Button
              onClick={() =>
                void run(
                  () => botFriendsApi.unblock(userId),
                  t("botFriends.unblocked"),
                )
              }
            >
              {t("botFriends.unblock")}
            </Button>
          ) : (
            <Popconfirm
              title={t("botFriends.blockConfirm")}
              okButtonProps={{ danger: true }}
              onConfirm={() =>
                run(
                  () => botFriendsApi.block(userId),
                  t("botFriends.blockedDone"),
                )
              }
            >
              <Button danger>{t("botFriends.block")}</Button>
            </Popconfirm>
          )}
          <Button danger type="text" onClick={() => setReporting(true)}>
            {t("botFriends.report")}
          </Button>
        </div>
      </div>
      {reporting && (
        <ReportDialog person={card} onClose={() => setReporting(false)} />
      )}
    </div>
  );
}

/** Friend requests I received and sent. */
export function FriendRequestsPanel({
  state,
  onProfile,
}: {
  state: FriendsState;
  onProfile: (userId: string) => void;
}) {
  const { t } = useTranslation();
  const fail = useFail();
  const [box, setBox] = useState<"inbox" | "outbox">("inbox");
  const [rows, setRows] = useState<FriendRequest[] | null>(null);
  const [busy, setBusy] = useState<string>();
  const { pendingRequests, refreshChats, refreshFriends } = state;

  const load = useCallback(() => {
    botFriendsApi.requests(box).then(setRows, (error) => {
      setRows([]);
      fail(error);
    });
  }, [box, fail]);
  // Reload when a new request arrives over the live stream.
  useEffect(load, [load, pendingRequests]);

  const act = async (
    row: FriendRequest,
    action: "accept" | "reject" | "cancel",
  ) => {
    setBusy(row.id);
    try {
      await botFriendsApi[action](row.id);
      await Promise.all([refreshFriends(), refreshChats()]);
      load();
    } catch (error) {
      fail(error);
      load();
    } finally {
      setBusy(undefined);
    }
  };

  return (
    <div className={friendStyles.panel}>
      <div className={friendStyles.panelInner}>
        <h2>{t("botFriends.newFriends")}</h2>
        <Segmented
          value={box}
          onChange={(value) => {
            setRows(null);
            setBox(value as typeof box);
          }}
          options={[
            { value: "inbox", label: t("botFriends.inbox") },
            { value: "outbox", label: t("botFriends.outbox") },
          ]}
        />
        {rows === null ? (
          <Spin />
        ) : rows.length === 0 ? (
          <Empty description={t("botFriends.noRequests")} />
        ) : (
          <div>
            {rows.map((row) => (
              <PersonLine
                key={row.id}
                person={row.peer}
                subtitle={row.message || undefined}
              >
                <Button
                  size="small"
                  type="link"
                  onClick={() => onProfile(row.peer.user_id)}
                >
                  {t("botFriends.profile")}
                </Button>
                {row.status !== "pending" ? (
                  <Tag>
                    {t("botFriends.status." + row.status, {
                      defaultValue: row.status,
                    })}
                  </Tag>
                ) : row.direction === "inbox" ? (
                  <>
                    <Button
                      size="small"
                      loading={busy === row.id}
                      onClick={() => void act(row, "reject")}
                    >
                      {t("botFriends.reject")}
                    </Button>
                    <Button
                      size="small"
                      type="primary"
                      loading={busy === row.id}
                      onClick={() => void act(row, "accept")}
                    >
                      {t("botFriends.accept")}
                    </Button>
                  </>
                ) : (
                  <Button
                    size="small"
                    loading={busy === row.id}
                    onClick={() => void act(row, "cancel")}
                  >
                    {t("botFriends.withdraw")}
                  </Button>
                )}
              </PersonLine>
            ))}
          </div>
        )}
      </div>
    </div>
  );
}

/** People I blocked. */
export function BlockedPanel({ state }: { state: FriendsState }) {
  const { t } = useTranslation();
  const fail = useFail();
  const [rows, setRows] = useState<PeerCard[] | null>(null);
  const load = useCallback(() => {
    botFriendsApi.blocked().then(setRows, (error) => {
      setRows([]);
      fail(error);
    });
  }, [fail]);
  useEffect(load, [load]);
  return (
    <div className={friendStyles.panel}>
      <div className={friendStyles.panelInner}>
        <h2>{t("botFriends.blockedList")}</h2>
        <small className={friendStyles.muted}>
          {t("botFriends.blockedHint")}
        </small>
        {rows === null ? (
          <Spin />
        ) : rows.length === 0 ? (
          <Empty description={t("botFriends.noBlocked")} />
        ) : (
          rows.map((person) => (
            <PersonLine key={person.user_id} person={person}>
              <Button
                size="small"
                onClick={() =>
                  void botFriendsApi
                    .unblock(person.user_id)
                    .then(() => {
                      load();
                      void state.refreshFriends();
                    })
                    .catch(fail)
                }
              >
                {t("botFriends.unblock")}
              </Button>
            </PersonLine>
          ))
        )}
      </div>
    </div>
  );
}
