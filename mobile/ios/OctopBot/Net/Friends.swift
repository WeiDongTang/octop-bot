import Foundation

/// A Lynxce person as the friends routes describe them: a friend, a card, a request's peer or a chat's peer.
struct FriendPerson: Decodable, Hashable, Identifiable {
    var userId: String
    var displayName: String
    var avatarUrl: String?
    /// self, friend, pending_out, pending_in or none (cards only).
    var relation: String?
    var blocked: Bool?
    /// Only visible to me (friends only).
    var remark: String?
    /// phone, qr, link or org (friends only).
    var source: String?

    var id: String { userId }
    var avatar: URL? { avatarUrl.flatMap { $0.isEmpty ? nil : URL(string: $0) } }
    var name: String { (remark ?? "").isEmpty ? displayName : remark! }
}

struct FriendMyCard: Decodable, Equatable {
    var userId: String
    var displayName: String
    var avatarUrl: String?
    var inviteUrl: String
    var qrPayload: String
}

struct FriendRequestRow: Decodable, Identifiable, Equatable {
    var id: String
    var direction: String
    var peer: FriendPerson
    var message: String?
    var status: String
}

struct FriendImage: Codable, Hashable {
    var key: String?
    var url: String?
    var name: String?
    var mimeType: String?
    var sizeBytes: Int?
    var width: Int?
    var height: Int?
}

struct FriendMessage: Decodable, Identifiable, Hashable {
    var id: String
    var conversationId: String
    var senderId: String
    var senderKind: String
    var content: String
    var attachments: [FriendImage]
    var clientMessageId: String?
    var recalled: Bool
    var createdAt: String
    /// My copy shown while it is being sent; never from the server.
    var pending = false

    private enum CodingKeys: String, CodingKey {
        case id, conversationId, senderId, senderKind, content, attachments, clientMessageId, recalled, createdAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        conversationId = try c.decodeIfPresent(String.self, forKey: .conversationId) ?? ""
        senderId = try c.decodeIfPresent(String.self, forKey: .senderId) ?? ""
        senderKind = try c.decodeIfPresent(String.self, forKey: .senderKind) ?? "user"
        content = try c.decodeIfPresent(String.self, forKey: .content) ?? ""
        attachments = try c.decodeIfPresent([FriendImage].self, forKey: .attachments) ?? []
        clientMessageId = try c.decodeIfPresent(String.self, forKey: .clientMessageId)
        recalled = try c.decodeIfPresent(Bool.self, forKey: .recalled) ?? false
        createdAt = try c.decodeIfPresent(String.self, forKey: .createdAt) ?? ""
    }

    init(pendingIn chat: String, clientId: String, content: String, images: [FriendImage]) {
        id = "pending-" + clientId
        conversationId = chat
        senderId = ""
        senderKind = "user"
        self.content = content
        attachments = images
        clientMessageId = clientId
        recalled = false
        createdAt = FriendsAPI.timestamp(.now)
        pending = true
    }

    var date: Date { FriendsAPI.date(createdAt) ?? .distantPast }
}

struct FriendChat: Decodable, Identifiable, Hashable {
    struct Last: Decodable, Hashable {
        var id: String
        var preview: String?
        var createdAt: String?
    }

    var id: String
    var peer: FriendPerson?
    var lastMessage: Last?
    var unreadCount: Int
    var lastMessageAt: String?
    var muted: Bool

    private enum CodingKeys: String, CodingKey { case id, peer, lastMessage, unreadCount, lastMessageAt, muted }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        peer = try c.decodeIfPresent(FriendPerson.self, forKey: .peer)
        lastMessage = try c.decodeIfPresent(Last.self, forKey: .lastMessage)
        unreadCount = try c.decodeIfPresent(Int.self, forKey: .unreadCount) ?? 0
        lastMessageAt = try c.decodeIfPresent(String.self, forKey: .lastMessageAt)
        muted = try c.decodeIfPresent(Bool.self, forKey: .muted) ?? false
    }
}

struct FriendPage: Decodable {
    var items: [FriendMessage]
    var hasMore: Bool
}

/// One event from the relayed Lynxce stream.
struct FriendEvent {
    var type: String
    var conversationId: String?
    var message: FriendMessage?
    var messageId: String?

    init?(json: String) {
        guard let data = json.data(using: .utf8),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = object["type"] as? String else { return nil }
        self.type = type
        conversationId = object["conversation_id"] as? String
        messageId = object["message_id"] as? String
        if let raw = object["message"], let body = try? JSONSerialization.data(withJSONObject: raw) {
            message = try? FriendsAPI.decoder.decode(FriendMessage.self, from: body)
        }
    }
}

/// Helpers shared by the friends screens: decoding, dates, invite links and A–Z sections.
enum FriendsAPI {
    static let reasons = ["骚扰辱骂", "色情低俗", "诈骗广告", "暴力威胁", "其他违规"]
    static let recallWindow: TimeInterval = 120
    /// The friend chat's emoji panel; the same list on iOS, Android and the web.
    static let emoji: [String] = """
    😀 😃 😄 😁 😆 😅 🤣 😂 🙂 😉 😊 😇 🥰 😍 🤩 😘 😋 😛 😜 🤪 😝 🤗 🤭 🤫 🤔 🤐 😐 😑 😶 😏 😒 🙄 \
    😬 😌 😔 😪 😴 😷 🤒 🤕 🤢 🤮 🥵 🥶 😵 🤯 🥳 😎 🤓 🧐 😕 😟 🙁 😮 😲 😳 🥺 😦 😨 😰 😥 😢 😭 😱 \
    😖 😣 😞 😓 😩 😫 🥱 😤 😡 😠 🤬 😈 💀 💩 🤡 👻 👍 👎 👌 ✌️ 🤞 🤟 🤘 🤙 👈 👉 👆 👇 ☝️ ✋ 👋 🙌 \
    👏 🤝 🙏 💪 ❤️ 🧡 💛 💚 💙 💜 🖤 💔 💯 💢 💥 💤 💦 🔥 ✨ 🎉 🎁 🎂 🌹 🌈 ☀️ 🌙 ⭐ ☕ 🍺 🍻 🍉 🐶 🐱 🐷 🐼
    """.split(whereSeparator: \.isWhitespace).map(String.init)

    static let decoder: JSONDecoder = {
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return decoder
    }()

    nonisolated(unsafe) private static let fractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()
    nonisolated(unsafe) private static let whole = ISO8601DateFormatter()

    static func date(_ text: String) -> Date? { fractional.date(from: text) ?? whole.date(from: text) }
    static func timestamp(_ date: Date) -> String { fractional.string(from: date) }

    /// A fresh id for a message I send; retrying with it never duplicates the message.
    static func clientId() -> String { "ios-" + UUID().uuidString.lowercased().replacingOccurrences(of: "-", with: "") }

    /// The Lynxce user id in a friend invite link or QR text.
    static func userId(inLink text: String) -> String? {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        for prefix in ["lynxce://friend/", "https://download.lynxce.cn/f/"] where value.hasPrefix(prefix) {
            let rest = value.dropFirst(prefix.count)
            let id = rest.prefix { $0.isLetter && $0.isASCII || $0.isNumber && $0.isASCII || $0 == "_" || $0 == "-" }
            let next = rest.dropFirst(id.count).first
            guard (6...64).contains(id.count), next == nil || "/?#".contains(next!) else { return nil }
            return String(id)
        }
        return nil
    }

    /// "A"–"Z" (Chinese by pinyin), "#" for anything else.
    static func initial(_ name: String) -> String {
        guard let first = name.trimmingCharacters(in: .whitespacesAndNewlines).first else { return "#" }
        let latin = String(first).applyingTransform(.toLatin, reverse: false)?
            .applyingTransform(.stripDiacritics, reverse: false) ?? String(first)
        guard let letter = latin.uppercased().first, letter.isASCII, letter.isLetter else { return "#" }
        return String(letter)
    }

    /// Friends in sections "A"…"Z", then "#", each sorted by name (Chinese by pinyin).
    static func sections(_ friends: [FriendPerson]) -> [(letter: String, friends: [FriendPerson])] {
        func key(_ person: FriendPerson) -> String {
            person.name.applyingTransform(.toLatin, reverse: false)?.applyingTransform(.stripDiacritics, reverse: false)?.lowercased()
                ?? person.name.lowercased()
        }
        let groups = Dictionary(grouping: friends) { initial($0.name) }
        return groups.keys.sorted { a, b in a == "#" ? false : b == "#" ? true : a < b }.map { letter in
            (letter, groups[letter]!.sorted { key($0) < key($1) })
        }
    }
}

extension ServerBackend {
    private static let friends = "/api/octop-bot/friends"
    private static let chats = "/api/octop-bot/friend-chats"

    private func decode<T: Decodable>(_ type: T.Type, _ method: HTTPMethod, _ path: String,
                                      query: [String: String] = [:], json: Any? = nil, form: [FormPart]? = nil) async throws -> T {
        let data = try await raw(method, path, query: query, json: json, form: form, timeout: form == nil ? 60 : 180)
        return try FriendsAPI.decoder.decode(T.self, from: data)
    }

    private func act(_ method: HTTPMethod, _ path: String, json: Any? = nil) async throws {
        _ = try await raw(method, path, json: json ?? [String: Any]())
    }

    func friendsAvailable() async throws -> Bool {
        struct Status: Decodable { var available: Bool }
        return try await decode(Status.self, .get, Self.friends + "/status").available
    }

    func friendList() async throws -> [FriendPerson] { try await decode([FriendPerson].self, .get, Self.friends) }
    func findFriend(phone: String) async throws -> FriendPerson? {
        try await decode(FriendPerson?.self, .get, Self.friends + "/search", query: ["phone": phone])
    }
    func myFriendCard() async throws -> FriendMyCard { try await decode(FriendMyCard.self, .get, Self.friends + "/me/card") }
    func friendCard(_ userId: String) async throws -> FriendPerson {
        try await decode(FriendPerson.self, .get, Self.friends + "/users/\(userId)")
    }
    func friendRequests(_ box: String) async throws -> [FriendRequestRow] {
        try await decode([FriendRequestRow].self, .get, Self.friends + "/requests", query: ["box": box])
    }

    /// Returns true when Lynxce made us friends at once.
    func askFriend(_ userId: String, note: String, source: String?) async throws -> Bool {
        struct Sent: Decodable { var autoAccepted: Bool? }
        var body: [String: Any] = ["to_user_id": userId, "message": note]
        if let source { body["source"] = source }
        return try await decode(Sent.self, .post, Self.friends + "/requests", json: body).autoAccepted ?? false
    }

    func answerFriendRequest(_ id: String, accept: Bool) async throws {
        try await act(.post, Self.friends + "/requests/\(id)/" + (accept ? "accept" : "reject"))
    }
    func withdrawFriendRequest(_ id: String) async throws { _ = try await raw(.delete, Self.friends + "/requests/\(id)") }
    func setFriendRemark(_ userId: String, _ remark: String) async throws {
        try await act(.patch, Self.friends + "/\(userId)", json: ["remark": remark])
    }
    func removeFriend(_ userId: String) async throws { _ = try await raw(.delete, Self.friends + "/\(userId)") }
    func blockedPeople() async throws -> [FriendPerson] { try await decode([FriendPerson].self, .get, Self.friends + "/blocked") }
    func block(_ userId: String) async throws { try await act(.post, Self.friends + "/blocked/\(userId)") }
    func unblock(_ userId: String) async throws { _ = try await raw(.delete, Self.friends + "/blocked/\(userId)") }
    func report(_ userId: String, reason: String, details: String) async throws {
        try await act(.post, Self.friends + "/reports", json: ["user_id": userId, "reason": reason, "details": details])
    }

    func friendChats() async throws -> [FriendChat] { try await decode([FriendChat].self, .get, Self.chats) }
    func friendRequestCount() async throws -> Int {
        struct Unread: Decodable { var friendRequests: Int }
        return try await decode(Unread.self, .get, Self.chats + "/unread").friendRequests
    }
    func openFriendChat(_ userId: String) async throws -> FriendChat {
        try await decode(FriendChat.self, .post, Self.chats + "/with/\(userId)", json: [String: Any]())
    }
    func friendMessages(_ chat: String, before: String?) async throws -> FriendPage {
        var query = ["limit": "30"]
        if let before { query["before"] = before }
        return try await decode(FriendPage.self, .get, Self.chats + "/\(chat)/messages", query: query)
    }
    func sendFriendMessage(_ chat: String, content: String, clientId: String, images: [FriendImage]) async throws -> FriendMessage {
        let sent: [[String: Any]] = images.compactMap { image in
            guard let key = image.key else { return nil }
            var row: [String: Any] = ["key": key]
            if let name = image.name { row["name"] = name }
            if let mime = image.mimeType { row["mime_type"] = mime }
            if let size = image.sizeBytes { row["size_bytes"] = size }
            if let width = image.width, width > 0 { row["width"] = width }
            if let height = image.height, height > 0 { row["height"] = height }
            return row
        }
        return try await decode(FriendMessage.self, .post, Self.chats + "/\(chat)/messages", json: [
            "content": content, "client_message_id": clientId, "images": sent,
        ])
    }
    func uploadFriendImage(_ chat: String, jpeg: Data) async throws -> FriendImage {
        let name = "photo-\(Int(Date().timeIntervalSince1970)).jpg"
        return try await decode(FriendImage.self, .post, Self.chats + "/\(chat)/images", form: [
            FormPart(name: "file", file: jpeg, filename: name, mimeType: "image/jpeg"),
        ])
    }
    func recallFriendMessage(_ chat: String, _ message: String) async throws {
        try await act(.post, Self.chats + "/\(chat)/messages/\(message)/recall")
    }
    func markFriendChatRead(_ chat: String, upTo message: String?) async throws {
        try await act(.post, Self.chats + "/\(chat)/read", json: ["up_to_message_id": message.map { $0 as Any } ?? NSNull()])
    }

    /// The relayed Lynxce event stream; ends when the connection drops.
    func friendEvents() async throws -> AsyncThrowingStream<SSEEvent, Error> {
        var request = try HTTP.request(url(Self.chats + "/events"), headers: authHeaders)
        request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
        request.timeoutInterval = 90
        let bytes: URLSession.AsyncBytes
        let response: URLResponse
        do {
            (bytes, response) = try await HTTP.session.bytes(for: request, delegate: NoAPIRedirect())
        } catch {
            throw Task.isCancelled ? CancellationError() : APIError.network
        }
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            throw APIError.from(status: status, message: nil)
        }
        return SSE.events(bytes)
    }
}
