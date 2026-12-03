import Foundation

/// A person in a 协作群, keyed by Lynxce id (the id friends use).
struct GroupPerson: Decodable, Hashable, Identifiable {
    var lynxceId: String
    var displayName: String
    var avatarUrl: String?
    /// owner or member.
    var role: String
    /// active, or pending: invited, has not opened Octop Bot yet.
    var state: String
    var isMe: Bool

    var id: String { lynxceId }
    var isOwner: Bool { role == "owner" }
    var isPending: Bool { state == "pending" }
    var avatar: URL? { avatarUrl.flatMap { $0.isEmpty ? nil : URL(string: $0) } }
    var name: String { displayName.isEmpty ? lynxceId : displayName }

    private enum CodingKeys: String, CodingKey { case lynxceId, displayName, avatarUrl, role, state, isMe }

    init(lynxceId: String, displayName: String, avatarUrl: String? = nil, role: String = "member", state: String = "active", isMe: Bool = false) {
        self.lynxceId = lynxceId; self.displayName = displayName; self.avatarUrl = avatarUrl
        self.role = role; self.state = state; self.isMe = isMe
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        lynxceId = try c.decode(String.self, forKey: .lynxceId)
        displayName = try c.decodeIfPresent(String.self, forKey: .displayName) ?? ""
        avatarUrl = try c.decodeIfPresent(String.self, forKey: .avatarUrl)
        role = try c.decodeIfPresent(String.self, forKey: .role) ?? "member"
        state = try c.decodeIfPresent(String.self, forKey: .state) ?? "active"
        isMe = try c.decodeIfPresent(Bool.self, forKey: .isMe) ?? false
    }
}

/// A Bot in a group and who brought it. Other people's Bots never carry a photo.
struct GroupBot: Decodable, Hashable, Identifiable {
    struct Avatar: Decodable, Hashable {
        var shape: String?
        var color: String?
    }

    var agentId: String
    var name: String
    var description: String
    var avatar: Avatar?
    /// Lynxce id of the person who brought it.
    var ownerId: String?
    /// I brought it: calling it is a full turn of my own.
    var mine: Bool
    /// Others may @ it (guest turns, paid by whoever calls it).
    var acceptsGuests: Bool

    var id: String { agentId }

    private enum CodingKeys: String, CodingKey { case agentId, name, description, avatar, ownerId, mine, acceptsGuests }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        agentId = try c.decode(String.self, forKey: .agentId)
        name = try c.decodeIfPresent(String.self, forKey: .name) ?? agentId
        description = try c.decodeIfPresent(String.self, forKey: .description) ?? ""
        avatar = try c.decodeIfPresent(Avatar.self, forKey: .avatar)
        ownerId = try c.decodeIfPresent(String.self, forKey: .ownerId)
        mine = try c.decodeIfPresent(Bool.self, forKey: .mine) ?? true
        acceptsGuests = try c.decodeIfPresent(Bool.self, forKey: .acceptsGuests) ?? true
    }

    /// How the room draws it: my own Bot as in my directory, anyone else's from its look.
    func profile(directory: [BotProfile]) -> BotProfile {
        if let own = directory.first(where: { $0.id == agentId }) { return own }
        return BotProfile(
            id: agentId, name: name, subtitle: description.isEmpty ? nil : description,
            look: ServerBackend.normalizedLook(shape: avatar?.shape, color: avatar?.color, chief: false), isChief: false
        )
    }
}

/// `GET /api/octop-bot/groups/{id}/members`.
struct GroupMembers: Decodable, Hashable {
    var people: [GroupPerson]
    var bots: [GroupBot]
    var allowMemberInvite: Bool
    var canInvite: Bool

    private enum CodingKeys: String, CodingKey { case people, bots, allowMemberInvite, canInvite }

    init(people: [GroupPerson] = [], bots: [GroupBot] = [], allowMemberInvite: Bool = true, canInvite: Bool = false) {
        self.people = people; self.bots = bots; self.allowMemberInvite = allowMemberInvite; self.canInvite = canInvite
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        people = try c.decodeIfPresent([GroupPerson].self, forKey: .people) ?? []
        bots = try c.decodeIfPresent([GroupBot].self, forKey: .bots) ?? []
        allowMemberInvite = try c.decodeIfPresent(Bool.self, forKey: .allowMemberInvite) ?? true
        canInvite = try c.decodeIfPresent(Bool.self, forKey: .canInvite) ?? false
    }

    func person(_ id: String?) -> GroupPerson? { id.flatMap { id in people.first { $0.lynxceId == id } } }
    func bot(_ id: String?) -> GroupBot? { id.flatMap { id in bots.first { $0.agentId == id } } }
}

/// One group's line in `GET /api/octop-bot/activity`.
struct GroupActivity: Hashable {
    var unreadCount: Int
    /// Unread messages that @ me.
    var mentionCount: Int
    var lastText: String?
    var lastDate: Date?

    static func parse(_ row: [String: Any]) -> (String, GroupActivity)? {
        guard let id = row["group_id"] as? String else { return nil }
        let last = (row["last_message"] as? [String: Any]).flatMap(ServerBackend.groupMessage)
        let text = last.map { Speaker.plain($0.text).split(whereSeparator: \.isNewline).first.map(String.init) ?? "" }
        return (id, GroupActivity(
            unreadCount: row["unread_count"] as? Int ?? 0,
            mentionCount: row["mention_count"] as? Int ?? 0,
            lastText: text.flatMap { $0.isEmpty ? nil : $0 },
            lastDate: last?.createdAt
        ))
    }
}

extension ServerBackend {
    private static let groupsPath = "/api/octop-bot/groups"

    func groupDetail(_ group: String) async throws -> GroupSummary? {
        let row = try await json(.get, Self.groupsPath + "/\(group)") as? [String: Any] ?? [:]
        return Self.group(row, directory: Dictionary(directory.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a }))
    }

    func groupMembers(_ group: String) async throws -> GroupMembers {
        let data = try await raw(.get, Self.groupsPath + "/\(group)/members")
        return try FriendsAPI.decoder.decode(GroupMembers.self, from: data)
    }

    /// Returns the Lynxce ids of friends who have not opened Octop Bot yet (they were sent an invitation).
    func addGroupPeople(_ group: String, _ ids: [String]) async throws -> [String] {
        let body = try await json(.post, Self.groupsPath + "/\(group)/people", json: ["lynxce_ids": ids]) as? [String: Any]
        return body?["pending"] as? [String] ?? []
    }

    func removeGroupPerson(_ group: String, _ id: String) async throws {
        _ = try await raw(.delete, Self.groupsPath + "/\(group)/people/\(id)")
    }

    func leaveGroup(_ group: String) async throws {
        _ = try await raw(.post, Self.groupsPath + "/\(group)/leave", json: [String: Any]())
    }

    func addGroupBots(_ group: String, _ ids: [String]) async throws {
        _ = try await raw(.post, Self.groupsPath + "/\(group)/bots", json: ["agent_ids": ids])
    }

    func removeGroupBot(_ group: String, _ id: String) async throws {
        _ = try await raw(.delete, Self.groupsPath + "/\(group)/bots/\(id)")
    }

    func setGroupAllowsInvites(_ group: String, _ on: Bool) async throws {
        _ = try await raw(.patch, Self.groupsPath + "/\(group)", json: ["allow_member_invite": on])
    }

    /// `reason` is one of `FriendsAPI.reasons` (sent in Chinese).
    func reportGroupMessage(_ group: String, message: String, reason: String) async throws {
        _ = try await raw(.post, Self.groupsPath + "/\(group)/messages/\(message)/report", json: ["reason": reason])
    }

    /// Moves my read cursor to the newest message; older servers have no read cursor.
    func markGroupRead(_ group: String) async {
        _ = try? await raw(.post, Self.groupsPath + "/\(group)/read", json: [String: Any]())
    }

    func groupActivity() async throws -> [String: GroupActivity] {
        let body = try await json(.get, "/api/octop-bot/activity") as? [String: Any] ?? [:]
        let rows = (body["groups"] as? [[String: Any]] ?? []).compactMap(GroupActivity.parse)
        return Dictionary(rows, uniquingKeysWith: { a, _ in a })
    }

    /// Whether others may @ my Bot in groups (open by default).
    func botAcceptsGuests(_ bot: String) async throws -> Bool {
        let body = try await json(.get, Self.groupsPath + "/bots/\(bot)/guests") as? [String: Any]
        return body?["accepts_guests"] as? Bool ?? true
    }

    func setBotAcceptsGuests(_ bot: String, _ on: Bool) async throws -> Bool {
        let body = try await json(.put, Self.groupsPath + "/bots/\(bot)/guests", json: ["accepts_guests": on]) as? [String: Any]
        return body?["accepts_guests"] as? Bool ?? on
    }
}
