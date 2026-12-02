import { request, requestUpload } from "../request";

/** Lynxce friends and one-to-one chats, used as the signed-in Lynxce account. */

export type FriendRelation =
  | "self"
  | "friend"
  | "pending_out"
  | "pending_in"
  | "none";

export interface PeerCard {
  user_id: string;
  display_name: string;
  avatar_url: string;
}

export interface FriendCard extends PeerCard {
  same_org: boolean;
  relation: FriendRelation | string;
  blocked: boolean;
}

export interface Friend extends FriendCard {
  remark: string;
  source: string;
  created_at: string;
}

export interface MyCard extends PeerCard {
  invite_url: string;
  qr_payload: string;
}

export interface FriendRequest {
  id: string;
  direction: "inbox" | "outbox";
  peer: FriendCard;
  message: string;
  status: "pending" | "accepted" | "rejected" | "cancelled" | string;
  created_at: string;
  handled_at: string | null;
}

export type FriendSource = "phone" | "qr" | "link";

export const REPORT_REASONS = [
  "骚扰辱骂",
  "色情低俗",
  "诈骗广告",
  "暴力威胁",
  "其他违规",
] as const;
export type ReportReason = (typeof REPORT_REASONS)[number];

export interface ChatImage {
  kind: "image";
  key: string | null;
  url: string | null;
  name: string | null;
  mime_type: string | null;
  size_bytes: number | null;
  width: number | null;
  height: number | null;
}

export interface ChatMessage {
  id: string;
  conversation_id: string;
  sender_id: string;
  sender_kind: string;
  sender_name: string;
  sender_avatar_url: string;
  content: string;
  attachments: ChatImage[];
  client_message_id: string | null;
  recalled: boolean;
  created_at: string;
}

export interface FriendChat {
  id: string;
  peer: PeerCard | null;
  last_message: {
    id: string;
    preview: string;
    sender_name: string;
    created_at: string;
  } | null;
  unread_count: number;
  last_message_at: string | null;
  created_at: string;
  pinned: boolean;
  muted: boolean;
}

export interface FriendUnread {
  total: number;
  friend_requests: number;
}

export type FriendEvent =
  | { type: "heartbeat" | "friend.request" | "friend.accepted" }
  | { type: "message.created"; conversation_id: string; message: ChatMessage }
  | { type: "message.recalled"; conversation_id: string; message_id: string }
  | {
      type:
        | "read.updated"
        | "conversation.prefs"
        | "conversation.hidden"
        | "conversation.cleared";
      conversation_id: string;
    }
  | { type: "group.updated"; conversation_id: string; change: string };

const F = "/octop-bot/friends";
const C = "/octop-bot/friend-chats";
const id = encodeURIComponent;

function send<T>(path: string, method: string, body?: unknown): Promise<T> {
  return request<T>(path, {
    method,
    headers:
      body === undefined ? undefined : { "Content-Type": "application/json" },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

export const botFriendsApi = {
  status: () => request<{ available: boolean }>(F + "/status"),
  list: () => request<Friend[]>(F),
  searchPhone: (phone: string) =>
    request<FriendCard | null>(F + "/search?phone=" + id(phone)),
  myCard: () => request<MyCard>(F + "/me/card"),
  card: (userId: string) => request<FriendCard>(F + "/users/" + id(userId)),
  requests: (box: "inbox" | "outbox") =>
    request<FriendRequest[]>(F + "/requests?box=" + box),
  sendRequest: (toUserId: string, message: string, source?: FriendSource) =>
    send<{ request: FriendRequest | null; auto_accepted: boolean }>(
      F + "/requests",
      "POST",
      { to_user_id: toUserId, message, source: source ?? null },
    ),
  accept: (requestId: string) =>
    send<{ ok: boolean }>(F + "/requests/" + id(requestId) + "/accept", "POST"),
  reject: (requestId: string) =>
    send<{ ok: boolean }>(F + "/requests/" + id(requestId) + "/reject", "POST"),
  cancel: (requestId: string) =>
    send<{ ok: boolean }>(F + "/requests/" + id(requestId), "DELETE"),
  setRemark: (userId: string, remark: string) =>
    send<Friend>(F + "/" + id(userId), "PATCH", { remark }),
  remove: (userId: string) =>
    send<{ ok: boolean }>(F + "/" + id(userId), "DELETE"),
  blocked: () => request<PeerCard[]>(F + "/blocked"),
  block: (userId: string) =>
    send<{ ok: boolean }>(F + "/blocked/" + id(userId), "POST"),
  unblock: (userId: string) =>
    send<{ ok: boolean }>(F + "/blocked/" + id(userId), "DELETE"),
  report: (userId: string, reason: ReportReason, details: string) =>
    send<{ ok: boolean }>(F + "/reports", "POST", {
      user_id: userId,
      reason,
      details,
    }),

  chats: () => request<FriendChat[]>(C),
  unread: () => request<FriendUnread>(C + "/unread"),
  openChat: (userId: string) =>
    send<FriendChat>(C + "/with/" + id(userId), "POST"),
  messages: (chatId: string, before?: string) =>
    request<{ items: ChatMessage[]; has_more: boolean }>(
      C +
        "/" +
        id(chatId) +
        "/messages?limit=30" +
        (before ? "&before=" + id(before) : ""),
    ),
  sendMessage: (
    chatId: string,
    body: {
      content: string;
      client_message_id: string;
      images?: Array<{
        key: string;
        name?: string | null;
        mime_type?: string | null;
        size_bytes?: number | null;
        width?: number | null;
        height?: number | null;
      }>;
    },
  ) => send<ChatMessage>(C + "/" + id(chatId) + "/messages", "POST", body),
  recall: (chatId: string, messageId: string) =>
    send<{ ok: boolean }>(
      C + "/" + id(chatId) + "/messages/" + id(messageId) + "/recall",
      "POST",
    ),
  markRead: (chatId: string, upTo?: string) =>
    send<{ ok: boolean }>(C + "/" + id(chatId) + "/read", "POST", {
      up_to_message_id: upTo ?? null,
    }),
  uploadImage: (chatId: string, file: File) => {
    const form = new FormData();
    form.append("file", file);
    return requestUpload<ChatImage>(C + "/" + id(chatId) + "/images", form);
  },
  eventsPath: C + "/events",
};
