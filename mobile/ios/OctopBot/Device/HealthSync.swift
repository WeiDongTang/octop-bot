import BackgroundTasks
import Foundation
import Observation
import UserNotifications

/// Chief's health check-ins (mobile/PROTOCOL.md → "D. Health check-ins"): with the user's consent the
/// phone copies its daily health totals to the signed-in server and shows the check-ins Chief writes as
/// local notifications. Server mode only; Lynxce and phone-only use never upload health data.
@Observable
final class HealthSync {
    static let shared = HealthSync()
    nonisolated static let taskIdentifier = "cn.lynxce.octopbot.health-sync"
    /// At most one sync per this long when the app becomes active.
    static let activeInterval: TimeInterval = 2 * 3600
    static let backgroundInterval: TimeInterval = 4 * 3600
    static let uploadDays = 14
    /// The server keeps at most this many days.
    static let maxDays = 31
    /// `care-messages` returns at most this many per call.
    static let pageSize = 20

    @ObservationIgnored private var server: ServerBackend?
    /// The account the switch belongs to (`<server URL>#<user id>`); nil until known, and outside server mode.
    private(set) var account: String?
    /// The server's host, for the consent sheet.
    private(set) var host = ""
    /// The switch for `account`.
    private(set) var isOn = false
    @ObservationIgnored private var syncing: Task<Void, Never>?
    @ObservationIgnored private let defaults = UserDefaults.standard

    private init() {}

    /// The switch can be shown: signed in to a server whose account is known.
    var isAvailable: Bool { account != nil }

    // MARK: Account

    /// The app now uses `server` (nil: signed out, Lynxce or phone-only). Loads that account's switch.
    func connect(_ server: ServerBackend?) async {
        guard server !== self.server || (server != nil && account == nil) else { return }
        if server !== self.server {
            syncing?.cancel()
            syncing = nil
            self.server = server
            account = nil
            isOn = false
        }
        host = server?.host ?? ""
        guard let server, let key = await Self.accountKey(server), self.server === server else { return }
        account = key
        isOn = defaults.bool(forKey: Self.switchKey(key))
    }

    private static func accountKey(_ server: ServerBackend) async -> String? {
        var id = server.session.attachmentIdentity?.accountID
        if id == nil, let me = try? await server.json(.get, "/api/auth/me") as? [String: Any] { id = me["id"] as? Int }
        guard let id else { return nil }
        return server.session.baseURL.absoluteString + "#\(id)"
    }

    private static func switchKey(_ account: String) -> String { "health.checkins." + account }
    private static func lastSyncKey(_ account: String) -> String { "health.lastSync." + account }
    private static func seenKey(_ account: String) -> String { "health.careSeen." + account }
    private static func namesKey(_ account: String) -> String { "health.botNames." + account }

    /// The app became active (or refreshed its directory): remember the Bot names, then sync if due.
    func appActive(_ server: ServerBackend?, bots: [BotProfile]) async {
        await connect(server)
        guard let account, let server, self.server === server else { return }
        if !bots.isEmpty {
            let names = Dictionary(bots.map { ($0.id, $0.name) }, uniquingKeysWith: { first, _ in first })
            defaults.set(names, forKey: Self.namesKey(account))
        }
        guard isOn else { return }
        schedule()
        await sync(force: false)
    }

    /// Signing out: delete the server's copy (best effort) and stop. The switch stays remembered for the account.
    func signOut() async {
        let (server, wasOn) = (self.server, isOn)
        syncing?.cancel()
        syncing = nil
        self.server = nil
        account = nil
        isOn = false
        host = ""
        BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskIdentifier)
        if wasOn, let server { _ = try? await server.raw(.delete, "/api/me/health/days", timeout: 15) }
    }

    // MARK: The switch

    /// On (after the consent sheet): remember it, upload at once and keep syncing in the background.
    /// Off (also when Health is turned off): forget it, delete the server's copy (best effort) and stop.
    func setCheckIns(_ on: Bool) async {
        guard let account, let server, on || isOn else { return }
        defaults.set(on, forKey: Self.switchKey(account))
        isOn = on
        if on {
            // Check-ins written before the switch was turned on never notify.
            if defaults.object(forKey: Self.seenKey(account)) == nil {
                defaults.set(Date().timeIntervalSince1970, forKey: Self.seenKey(account))
            }
            Notifier.requestPermission()
            schedule()
            await sync(force: true)
        } else {
            syncing?.cancel()
            syncing = nil
            BGTaskScheduler.shared.cancel(taskRequestWithIdentifier: Self.taskIdentifier)
            _ = try? await server.raw(.delete, "/api/me/health/days", timeout: 15)
        }
    }

    // MARK: Syncing

    nonisolated static func isDue(last: TimeInterval?, now: TimeInterval, interval: TimeInterval) -> Bool {
        guard let last else { return true }
        // A clock set back counts as due rather than waiting out the gap.
        return now - last >= interval || now < last
    }

    private func sync(force: Bool) async {
        guard let server, let account, isOn, DeviceConnectors.shared.isOn(.health) else { return }
        if let syncing { return await syncing.value }
        let now = Date().timeIntervalSince1970
        guard force || Self.isDue(last: defaults.object(forKey: Self.lastSyncKey(account)) as? Double, now: now, interval: Self.activeInterval) else { return }
        defaults.set(now, forKey: Self.lastSyncKey(account))
        let work = Task {
            await self.upload(to: server)
            await self.deliverCareMessages(from: server, account: account)
        }
        syncing = work
        await work.value
        if syncing == work { syncing = nil }
    }

    private func upload(to server: ServerBackend) async {
        #if HEALTH_CONNECTOR
        guard let summary = try? await DeviceConnectors.shared.healthSummary(metrics: HealthMetric.allCases, days: Self.uploadDays),
              let body = Self.payload(rows: summary["days"] as? [[String: Any]] ?? [], timezone: TimeZone.current.identifier),
              !Task.isCancelled, self.server === server, isOn else { return }
        _ = try? await server.raw(.put, "/api/me/health/days", json: body)
        // Switched off (or signed out) while the upload was on its way: delete what it stored.
        if self.server !== server || !isOn { _ = try? await server.raw(.delete, "/api/me/health/days", timeout: 15) }
        #endif
    }

    /// The upload body: local days with at least one value, oldest first, at most `maxDays`.
    static func payload(rows: [[String: Any]], timezone: String) -> [String: Any]? {
        let days = rows
            .compactMap { row -> (String, [String: Any])? in
                guard let date = row["date"] as? String, row.keys.contains(where: { $0 != "date" }) else { return nil }
                return (date, row)
            }
            .sorted { $0.0 < $1.0 }
            .suffix(maxDays)
            .map(\.1)
        guard !days.isEmpty else { return nil }
        return ["timezone": timezone, "source": "ios", "days": days]
    }

    // MARK: Check-in notifications

    struct CareMessage: Equatable {
        var agentId: String
        var threadId: String
        var messageId: String
        var text: String
        var pushedAt: TimeInterval

        /// `{"messages": [...]}`; rows missing a field are skipped.
        static func parse(_ json: Any) -> [CareMessage] {
            let rows = (json as? [String: Any])?["messages"] as? [[String: Any]] ?? []
            return rows.compactMap { row in
                guard let agent = row["agent_id"] as? String, let thread = row["thread_id"] as? String,
                      let id = row["message_id"] as? String, let text = row["text"] as? String,
                      let pushed = (row["pushed_at"] as? NSNumber)?.doubleValue,
                      !agent.isEmpty, !thread.isEmpty, !text.isEmpty else { return nil }
                return CareMessage(agentId: agent, threadId: thread, messageId: id, text: text, pushedAt: pushed)
            }
        }
    }

    /// The messages pushed after `seen`, oldest first, and the last `pushed_at` seen after them.
    static func unseen(_ messages: [CareMessage], after seen: TimeInterval) -> (messages: [CareMessage], seen: TimeInterval) {
        let fresh = messages.filter { $0.pushedAt > seen }.sorted { $0.pushedAt < $1.pushedAt }
        return (fresh, max(seen, fresh.last?.pushedAt ?? seen))
    }

    /// The `after` query: whole seconds, rounded down so nothing in between is skipped.
    static func afterQuery(_ seen: TimeInterval) -> String { String(Int64(seen.rounded(.down))) }

    private func deliverCareMessages(from server: ServerBackend, account: String) async {
        let key = Self.seenKey(account)
        // The first run starts from now, so older check-ins never notify.
        var seen = defaults.object(forKey: key) as? Double ?? Date().timeIntervalSince1970
        defaults.set(seen, forKey: key)
        let names = defaults.dictionary(forKey: Self.namesKey(account)) as? [String: String] ?? [:]
        for _ in 0..<5 {
            guard let json = try? await server.json(.get, "/api/me/care-messages", query: ["after": Self.afterQuery(seen)]),
                  !Task.isCancelled, self.server === server, isOn else { return }
            let page = CareMessage.parse(json)
            let (fresh, next) = Self.unseen(page, after: seen)
            for message in fresh { Self.notify(message, title: names[message.agentId] ?? "Octop Bot") }
            seen = next
            defaults.set(seen, forKey: key)
            guard page.count >= Self.pageSize, !fresh.isEmpty else { return }
        }
    }

    /// One notification per check-in; tapping it opens that Bot's chat (see `AppDelegate`).
    private static func notify(_ message: CareMessage, title: String) {
        let content = UNMutableNotificationContent()
        content.title = title
        content.body = String(Speaker.plain(message.text).prefix(300))
        content.sound = .default
        content.userInfo = ["agent_id": message.agentId, "thread_id": message.threadId]
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "care." + message.messageId, content: content, trigger: nil))
    }

    // MARK: Background refresh

    /// Call before the app finishes launching.
    nonisolated static func registerBackgroundTask() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: taskIdentifier, using: .main) { task in
            nonisolated(unsafe) let task = task
            MainActor.assumeIsolated { HealthSync.shared.run(task) }
        }
    }

    private func run(_ task: BGTask) {
        let work = Task {
            // A background launch may come before the UI signs in.
            if server == nil { await connect(AppModel.savedServer()) }
            schedule()
            await sync(force: true)
        }
        task.expirationHandler = { @Sendable in work.cancel() }
        Task {
            await work.value
            task.setTaskCompleted(success: !work.isCancelled)
        }
    }

    private func schedule() {
        guard isOn else { return }
        let request = BGAppRefreshTaskRequest(identifier: Self.taskIdentifier)
        request.earliestBeginDate = Date(timeIntervalSinceNow: Self.backgroundInterval)
        try? BGTaskScheduler.shared.submit(request)
    }
}
