import { useEffect, useState } from "react";
import { Alert, Checkbox, Input, Modal, Popconfirm, Switch } from "antd";
import { Plus, Search, X } from "lucide-react";
import { useTranslation } from "react-i18next";
import type { Friend } from "../../api/modules/botFriends";
import {
  groupPeopleApi,
  octopBotApi,
  type BotGroup,
  type GroupBot,
  type GroupMembers,
  type GroupPerson,
  type WorkspaceBot,
} from "../../api/modules/octopBot";
import { apiErrorMessage } from "../../utils/apiError";
import { message } from "@/utils/antdMessage";
import { BotCharacter } from "./BotCharacter";
import { FriendAvatar } from "./FriendsDirectory";
import { canInviteBot } from "./GroupForms";
import createStyles from "./createForms.module.less";
import directory from "./directory.module.less";
import groupStyles from "./GroupRoom.module.less";

/** Someone else's Bot as the room renders it: their appearance, never a photo. */
export function roomBot(bot: GroupBot, mine?: WorkspaceBot): WorkspaceBot {
  return (
    mine ?? {
      agent_id: bot.agent_id,
      name: bot.name,
      description: bot.description,
      avatar: bot.avatar,
      state: "",
      preparing: false,
      last_error: null,
      is_main: false,
      is_private: false,
    }
  );
}

export function PersonAvatar({
  person,
  size = 30,
}: {
  person: GroupPerson;
  size?: number;
}) {
  return (
    <FriendAvatar
      person={{
        user_id: person.lynxce_id,
        display_name: person.display_name,
        avatar_url: person.avatar_url,
      }}
      size={size}
    />
  );
}

/** Pick Lynxce friends: a search box and a checkbox list. */
export function FriendPicker({
  friends,
  value,
  onChange,
  exclude,
  disabled = false,
}: {
  friends: Friend[];
  value: string[];
  onChange: (value: string[]) => void;
  exclude?: Set<string>;
  disabled?: boolean;
}) {
  const { t } = useTranslation();
  const [search, setSearch] = useState("");
  const needle = search.trim().toLocaleLowerCase();
  const shown = friends.filter(
    (friend) =>
      !friend.blocked &&
      !exclude?.has(friend.user_id) &&
      [friend.remark, friend.display_name].some(
        (text) => text?.toLocaleLowerCase().includes(needle),
      ),
  );
  return (
    <div className={createStyles.members}>
      <div className={createStyles.searchRow}>
        <Input
          allowClear
          prefix={<Search size={15} />}
          value={search}
          disabled={disabled}
          placeholder={t("botGroupPeople.searchFriends")}
          aria-label={t("botGroupPeople.searchFriends")}
          onChange={(e) => setSearch(e.target.value)}
        />
        <span>{t("botForms.selected", { count: value.length })}</span>
      </div>
      <div
        className={createStyles.roster}
        role="group"
        aria-label={t("botGroupPeople.tabFriends")}
      >
        {shown.map((friend) => (
          <Checkbox
            key={friend.user_id}
            checked={value.includes(friend.user_id)}
            disabled={disabled}
            onChange={(e) =>
              onChange(
                e.target.checked
                  ? [...value, friend.user_id]
                  : value.filter((id) => id !== friend.user_id),
              )
            }
          >
            <span className={createStyles.identity}>
              <FriendAvatar person={friend} size={28} />
              <span className={createStyles.memberText}>
                <span>{friend.remark || friend.display_name}</span>
              </span>
            </span>
          </Checkbox>
        ))}
        {!shown.length && (
          <div role="status" className={createStyles.empty}>
            {t("botGroupPeople.noFriends")}
          </div>
        )}
      </div>
    </div>
  );
}

function InviteDialog({
  groupId,
  friends,
  present,
  onClose,
  onDone,
}: {
  groupId: string;
  friends: Friend[];
  present: Set<string>;
  onClose: () => void;
  onDone: (members: GroupMembers) => void;
}) {
  const { t } = useTranslation();
  const [picked, setPicked] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <Modal
      open
      centered
      className={createStyles.dialog}
      title={t("botGroupPeople.inviteTitle")}
      okText={t("botGroupPeople.invite")}
      okButtonProps={{ disabled: !picked.length, loading: busy }}
      onCancel={busy ? undefined : onClose}
      onOk={async () => {
        setBusy(true);
        setError("");
        try {
          const result = await groupPeopleApi.addPeople(groupId, picked);
          void message.success(
            result.pending.length
              ? t("botGroupPeople.invitedPending", {
                  count: result.pending.length,
                })
              : t("botGroupPeople.invited"),
          );
          onDone(result);
        } catch (e) {
          setError(apiErrorMessage(e, t("octopBot.failed"), t));
        } finally {
          setBusy(false);
        }
      }}
    >
      <FriendPicker
        friends={friends}
        value={picked}
        onChange={setPicked}
        exclude={present}
        disabled={busy}
      />
      <small className={groupStyles.peopleNote}>
        {t("botGroupPeople.pendingHint")}
      </small>
      {error && <Alert type="error" showIcon message={error} />}
    </Modal>
  );
}

function BringBotsDialog({
  groupId,
  bots,
  onClose,
  onDone,
}: {
  groupId: string;
  bots: WorkspaceBot[];
  onClose: () => void;
  onDone: (members: GroupMembers) => void;
}) {
  const { t } = useTranslation();
  const [picked, setPicked] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  return (
    <Modal
      open
      centered
      className={createStyles.dialog}
      title={t("botGroupPeople.bringTitle")}
      okText={t("botGroupPeople.bringBots")}
      okButtonProps={{ disabled: !picked.length, loading: busy }}
      onCancel={busy ? undefined : onClose}
      onOk={async () => {
        setBusy(true);
        setError("");
        try {
          onDone(await groupPeopleApi.addBots(groupId, picked));
        } catch (e) {
          setError(apiErrorMessage(e, t("octopBot.failed"), t));
        } finally {
          setBusy(false);
        }
      }}
    >
      <div className={createStyles.roster} role="group">
        {bots.map((bot) => (
          <Checkbox
            key={bot.agent_id}
            checked={picked.includes(bot.agent_id)}
            disabled={busy}
            onChange={(e) =>
              setPicked((prev) =>
                e.target.checked
                  ? [...prev, bot.agent_id]
                  : prev.filter((id) => id !== bot.agent_id),
              )
            }
          >
            <span className={createStyles.identity}>
              <BotCharacter bot={bot} size={28} badges={false} />
              <span className={createStyles.memberText}>
                <span>{bot.name}</span>
              </span>
            </span>
          </Checkbox>
        ))}
        {!bots.length && (
          <div role="status" className={createStyles.empty}>
            {t("botGroupPeople.noBotsToBring")}
          </div>
        )}
      </div>
      {error && <Alert type="error" showIcon message={error} />}
    </Modal>
  );
}

/**
 * People and Bots of a group in its info panel: who is in, who brought which Bot,
 * inviting friends, bringing my Bots, removing, and leaving.
 */
export function GroupMembersSection({
  group,
  roster,
  bots,
  friends,
  onMember,
  onChanged,
  onLeft,
}: {
  group: BotGroup;
  roster: GroupMembers;
  /** My own Bots. */
  bots: WorkspaceBot[];
  /** My Lynxce friends, when friends are available here. */
  friends?: Friend[];
  onMember?: (id: string) => void;
  onChanged: (members?: GroupMembers) => void;
  onLeft?: () => void;
}) {
  const { t } = useTranslation();
  const [dialog, setDialog] = useState<"invite" | "bots" | null>(null);
  const [error, setError] = useState("");
  const owner = group.is_owner !== false;
  const nameOf = new Map(
    roster.people.map((p) => [p.lynxce_id, p.display_name] as const),
  );
  const run = async (action: () => Promise<unknown>, after?: () => void) => {
    setError("");
    try {
      await action();
      if (after) after();
      else onChanged();
    } catch (e) {
      setError(apiErrorMessage(e, t("octopBot.failed"), t));
    }
  };
  const inGroup = new Set(roster.bots.map((bot) => bot.agent_id));
  const bringable = bots.filter(
    (bot) => canInviteBot(bot) && !inGroup.has(bot.agent_id),
  );
  const showPeople = Boolean(group.collaborative || roster.can_invite);
  return (
    <>
      {showPeople && (
        <div className={directory.infoSection}>
          <h3>{t("botGroupPeople.people", { count: roster.people.length })}</h3>
          {roster.people.map((person) => (
            <div key={person.lynxce_id} className={groupStyles.memberRow}>
              <PersonAvatar person={person} size={26} />
              <span>{person.display_name}</span>
              {person.is_me && <small>{t("botGroupPeople.me")}</small>}
              {person.role === "owner" && (
                <small className={directory.admin}>
                  {t("botGroupPeople.owner")}
                </small>
              )}
              {person.state === "pending" && (
                <small className={directory.admin}>
                  {t("botGroupPeople.pending")}
                </small>
              )}
              {owner && person.role !== "owner" && (
                <Popconfirm
                  title={t("botGroupPeople.removeConfirm", {
                    name: person.display_name,
                  })}
                  okText={t("botGroupPeople.remove")}
                  okButtonProps={{ danger: true }}
                  cancelText={t("common.cancel")}
                  onConfirm={() =>
                    run(() =>
                      groupPeopleApi.removePerson(
                        group.group_id,
                        person.lynxce_id,
                      ),
                    )
                  }
                >
                  <button
                    type="button"
                    className={groupStyles.memberRemove}
                    aria-label={
                      t("botGroupPeople.remove") + " " + person.display_name
                    }
                    title={t("botGroupPeople.remove")}
                  >
                    <X size={14} />
                  </button>
                </Popconfirm>
              )}
            </div>
          ))}
          {roster.can_invite && friends && (
            <button type="button" onClick={() => setDialog("invite")}>
              <Plus size={15} />
              <span>{t("botGroupPeople.invite")}</span>
            </button>
          )}
          {owner && (
            <label className={groupStyles.memberRow}>
              <span>{t("botGroupPeople.allowInvite")}</span>
              <Switch
                size="small"
                checked={roster.allow_member_invite}
                onChange={(on) =>
                  void run(() =>
                    octopBotApi.updateGroup(group.group_id, {
                      allow_member_invite: on,
                    }),
                  )
                }
              />
            </label>
          )}
        </div>
      )}
      <div className={directory.infoSection}>
        <h3>
          {showPeople
            ? t("botGroupPeople.bots", { count: roster.bots.length })
            : t("octopBot.members")}
        </h3>
        {roster.bots.map((bot) => {
          const mine = bots.find((item) => item.agent_id === bot.agent_id);
          const by = bot.owner_id ? nameOf.get(bot.owner_id) : undefined;
          return (
            <div key={bot.agent_id} className={groupStyles.memberRow}>
              <button
                type="button"
                disabled={!bot.mine}
                onClick={() => onMember?.(bot.agent_id)}
              >
                <BotCharacter bot={roomBot(bot, mine)} size={26} />
                <span>
                  {bot.name}
                  {showPeople && by && !bot.mine && (
                    <small className={groupStyles.broughtBy}>
                      {t("botGroupPeople.broughtBy", { name: by })}
                    </small>
                  )}
                </span>
                {bot.agent_id === group.admin_id && (
                  <small>{t("octopBot.admin")}</small>
                )}
              </button>
              {(owner || bot.mine) && showPeople && (
                <Popconfirm
                  title={t("botGroupPeople.removeConfirm", { name: bot.name })}
                  okText={t("botGroupPeople.remove")}
                  okButtonProps={{ danger: true }}
                  cancelText={t("common.cancel")}
                  onConfirm={() =>
                    run(() =>
                      groupPeopleApi.removeBot(group.group_id, bot.agent_id),
                    )
                  }
                >
                  <button
                    type="button"
                    className={groupStyles.memberRemove}
                    aria-label={t("botGroupPeople.remove") + " " + bot.name}
                    title={t("botGroupPeople.remove")}
                  >
                    <X size={14} />
                  </button>
                </Popconfirm>
              )}
            </div>
          );
        })}
        {showPeople && (
          <button type="button" onClick={() => setDialog("bots")}>
            <Plus size={15} />
            <span>{t("botGroupPeople.bringBots")}</span>
          </button>
        )}
      </div>
      {!owner && (
        <div className={directory.infoSection}>
          <Popconfirm
            title={t("botGroupPeople.leaveConfirm")}
            okText={t("botGroupPeople.leave")}
            okButtonProps={{ danger: true }}
            cancelText={t("common.cancel")}
            onConfirm={() =>
              run(() => groupPeopleApi.leave(group.group_id), onLeft)
            }
          >
            <button type="button" className={groupStyles.leave}>
              <span>{t("botGroupPeople.leave")}</span>
            </button>
          </Popconfirm>
        </div>
      )}
      {error && <Alert type="error" showIcon message={error} />}
      {dialog === "invite" && friends && (
        <InviteDialog
          groupId={group.group_id}
          friends={friends}
          present={new Set(roster.people.map((p) => p.lynxce_id))}
          onClose={() => setDialog(null)}
          onDone={(members) => {
            setDialog(null);
            onChanged(members);
          }}
        />
      )}
      {dialog === "bots" && (
        <BringBotsDialog
          groupId={group.group_id}
          bots={bringable}
          onClose={() => setDialog(null)}
          onDone={(members) => {
            setDialog(null);
            onChanged(members);
          }}
        />
      )}
    </>
  );
}

/** A Bot's switch for being @-mentioned by other people in my groups. */
export function BotGuestToggle({
  agentId,
  className,
}: {
  agentId: string;
  className?: string;
}) {
  const { t } = useTranslation();
  const [value, setValue] = useState<boolean | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  useEffect(() => {
    let live = true;
    setValue(null);
    void groupPeopleApi
      .botGuests(agentId)
      .then((v) => live && setValue(v.accepts_guests))
      .catch((e) => live && setError(apiErrorMessage(e, "", t)));
    return () => {
      live = false;
    };
  }, [agentId, t]);
  return (
    <div className={className}>
      <label className={groupStyles.memberRow}>
        <span>{t("botGroupPeople.guestsToggle")}</span>
        <Switch
          size="small"
          checked={value ?? true}
          loading={value === null && !error}
          disabled={value === null || busy}
          onChange={async (on) => {
            setBusy(true);
            setError("");
            try {
              setValue(
                (await groupPeopleApi.setBotGuests(agentId, on)).accepts_guests,
              );
            } catch (e) {
              setError(apiErrorMessage(e, t("octopBot.failed"), t));
            } finally {
              setBusy(false);
            }
          }}
        />
      </label>
      <small className={groupStyles.peopleNote}>
        {t("botGroupPeople.guestsHelp")}
      </small>
      {error && (
        <small className={groupStyles.peopleError} role="alert">
          {error}
        </small>
      )}
    </div>
  );
}
