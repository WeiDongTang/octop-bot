import Foundation
import Observation

/// The signed-in account's Lynxce friends and friend chats, kept live over the server's event stream.
/// While the stream is down the chat list is polled every 30 s, as the web and the Lynxce app do.
@Observable
final class FriendsStore {
    let server: ServerBackend
    /// nil until the server answers; false hides the friends tab.
    private(set) var available: Bool?
    private(set) var loaded = false
    private(set) var friends: [FriendPerson] = []
    private(set) var chats: [FriendChat] = []
    private(set) var pendingRequests = 0

    private var listeners: [UUID: (FriendEvent) -> Void] = [:]
    private var runner: Task<Void, Never>?
    private var chatRefresh: Task<Void, Never>?

    init(server: ServerBackend) { self.server = server }

    /// Unread friend messages (muted chats excluded).
    var unread: Int { chats.reduce(0) { $0 + ($1.muted ? 0 : $1.unreadCount) } }
    var badge: Int { unread + pendingRequests }

    func friend(_ userId: String) -> FriendPerson? { friends.first { $0.userId == userId } }

    /// Recent chats with a message, newest first.
    var recent: [FriendChat] {
        chats.filter { $0.peer != nil && $0.lastMessage != nil }
            .sorted { ($0.lastMessageAt ?? "") > ($1.lastMessageAt ?? "") }
    }

    /// A chat's peer under my remark for them, when I set one.
    func person(_ peer: FriendPerson) -> FriendPerson {
        var shown = peer
        if let remark = friend(peer.userId)?.remark { shown.remark = remark }
        return shown
    }

    // MARK: Loading

    func refreshFriends() async {
        if let list = try? await server.friendList() { friends = list }
    }

    func refreshChats() async {
        if let list = try? await server.friendChats() { chats = list }
        if let count = try? await server.friendRequestCount() { pendingRequests = count }
    }

    /// Coalesces bursts of events into one reload.
    func scheduleChats() {
        chatRefresh?.cancel()
        chatRefresh = Task {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            await refreshChats()
        }
    }

    func reloadAll() async {
        async let a: Void = refreshFriends()
        async let b: Void = refreshChats()
        _ = await (a, b)
    }

    // MARK: Live

    /// Open chats and profiles hear the stream through here; the returned token removes the listener.
    func listen(_ listener: @escaping (FriendEvent) -> Void) -> UUID {
        let token = UUID()
        listeners[token] = listener
        return token
    }

    func stopListening(_ token: UUID) { listeners[token] = nil }

    /// Runs while the app is in the foreground.
    func start() {
        guard runner == nil else { return }
        runner = Task { await run() }
    }

    func stop() {
        runner?.cancel()
        runner = nil
    }

    private func run() async {
        if available != true {
            guard let ok = try? await server.friendsAvailable() else { return }
            available = ok
            guard ok else { return }
        }
        await reloadAll()
        loaded = true
        var backoff: Double = 2
        var lastPoll = Date()
        while !Task.isCancelled {
            do {
                let stream = try await server.friendEvents()
                backoff = 2
                // Catch up on anything missed while disconnected.
                scheduleChats()
                for try await event in stream {
                    if let parsed = FriendEvent(json: event.data) { dispatch(parsed) }
                }
            } catch let error as APIError where error.status == 403 {
                available = false
                return
            } catch {
                if Task.isCancelled { return }
            }
            try? await Task.sleep(for: .seconds(backoff))
            backoff = min(backoff * 2, 30)
            if Date().timeIntervalSince(lastPoll) >= 30 {
                lastPoll = Date()
                await refreshChats()
            }
        }
    }

    private func dispatch(_ event: FriendEvent) {
        guard event.type != "heartbeat" else { return }
        if event.type.hasPrefix("friend.") { Task { await refreshFriends() } }
        scheduleChats()
        for listener in listeners.values { listener(event) }
    }
}
