import { useCallback, useEffect, useRef, useState } from "react";

import {
  botFriendsApi,
  type Friend,
  type FriendChat,
  type FriendEvent,
} from "@/api/modules/botFriends";
import { requestStream } from "@/api/request";

const POLL_MS = 30_000;
const MAX_BACKOFF_MS = 30_000;

export type FriendsState = ReturnType<typeof useFriends>;

/**
 * The signed-in user's Lynxce friends, friend chats and live events.
 *
 * Events arrive over the server-relayed Lynxce stream; while it is down the chat list is
 * polled every 30 s, as the Lynxce app does.
 */
export function useFriends(enabled: boolean) {
  const [available, setAvailable] = useState<boolean | null>(null);
  const [friends, setFriends] = useState<Friend[]>([]);
  const [chats, setChats] = useState<FriendChat[]>([]);
  const [pendingRequests, setPendingRequests] = useState(0);
  const [loaded, setLoaded] = useState(false);
  const [live, setLive] = useState(false);
  const listeners = useRef(new Set<(event: FriendEvent) => void>());
  const chatTimer = useRef<number>();

  const recheck = useCallback(async () => {
    try {
      setAvailable((await botFriendsApi.status()).available);
    } catch {
      setAvailable(false);
    }
  }, []);

  const refreshFriends = useCallback(async () => {
    try {
      setFriends(await botFriendsApi.list());
    } catch {
      // Keep what we have; the next event or poll retries.
    }
  }, []);

  const refreshChats = useCallback(async () => {
    try {
      const [list, unread] = await Promise.all([
        botFriendsApi.chats(),
        botFriendsApi.unread(),
      ]);
      setChats(list);
      setPendingRequests(unread.friend_requests);
    } catch {
      // Same as above.
    }
  }, []);

  const scheduleChats = useCallback(() => {
    window.clearTimeout(chatTimer.current);
    chatTimer.current = window.setTimeout(() => void refreshChats(), 300);
  }, [refreshChats]);

  const subscribe = useCallback((listener: (event: FriendEvent) => void) => {
    listeners.current.add(listener);
    return () => {
      listeners.current.delete(listener);
    };
  }, []);

  useEffect(() => {
    if (enabled) void recheck();
  }, [enabled, recheck]);

  useEffect(() => {
    if (!enabled || !available) return;
    void Promise.all([refreshFriends(), refreshChats()]).finally(() =>
      setLoaded(true),
    );
  }, [enabled, available, refreshFriends, refreshChats]);

  // Live events, reconnecting with a growing pause.
  useEffect(() => {
    if (!enabled || !available) return;
    const abort = new AbortController();
    let backoff = 2_000;
    const dispatch = (event: FriendEvent) => {
      if (event.type === "heartbeat") return;
      if (event.type === "friend.request" || event.type === "friend.accepted")
        void refreshFriends();
      scheduleChats();
      listeners.current.forEach((listener) => listener(event));
    };
    const run = async () => {
      while (!abort.signal.aborted) {
        try {
          const { body } = await requestStream(botFriendsApi.eventsPath, {
            method: "GET",
            signal: abort.signal,
          });
          setLive(true);
          backoff = 2_000;
          // Catch up on anything missed while disconnected.
          scheduleChats();
          const reader = body.getReader();
          const decoder = new TextDecoder();
          let buffer = "";
          for (;;) {
            const { value, done } = await reader.read();
            if (done) break;
            buffer += decoder.decode(value, { stream: true });
            let end = buffer.indexOf("\n\n");
            while (end >= 0) {
              const block = buffer.slice(0, end);
              buffer = buffer.slice(end + 2);
              for (const line of block.split("\n")) {
                if (!line.startsWith("data:")) continue;
                try {
                  dispatch(JSON.parse(line.slice(5)) as FriendEvent);
                } catch {
                  // Ignore a malformed event.
                }
              }
              end = buffer.indexOf("\n\n");
            }
          }
        } catch (error) {
          if (abort.signal.aborted) return;
          const status = (error as { status?: number }).status;
          if (status === 403) {
            setLive(false);
            setAvailable(false);
            return;
          }
        }
        setLive(false);
        await new Promise((resolve) => window.setTimeout(resolve, backoff));
        backoff = Math.min(backoff * 2, MAX_BACKOFF_MS);
      }
    };
    void run();
    return () => {
      abort.abort();
      setLive(false);
    };
  }, [enabled, available, refreshFriends, scheduleChats]);

  // Fallback polling while the stream is down.
  useEffect(() => {
    if (!enabled || !available || live) return;
    const timer = window.setInterval(() => {
      if (document.visibilityState === "visible") void refreshChats();
    }, POLL_MS);
    return () => window.clearInterval(timer);
  }, [enabled, available, live, refreshChats]);

  useEffect(() => () => window.clearTimeout(chatTimer.current), []);

  const unread = chats.reduce(
    (total, chat) => total + (chat.muted ? 0 : chat.unread_count),
    0,
  );

  return {
    available,
    loaded,
    friends,
    chats,
    unread,
    pendingRequests,
    live,
    recheck,
    refreshFriends,
    refreshChats,
    subscribe,
  };
}
