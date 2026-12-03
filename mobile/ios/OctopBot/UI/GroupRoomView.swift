import Observation
import SwiftUI

/// Someone a group message can @: a Bot (it answers) or a person (they are notified).
struct MentionTarget: Hashable {
    var id: String
    /// Empty when only `@id` reaches it (a person named like a Bot).
    var name: String
    var person = false
}

/// A server Bot group's timeline, polled like the dashboard (2.5 s while active, 10 s idle).
@Observable
final class GroupRoom {
    private(set) var group: GroupSummary
    let server: ServerBackend
    var messages: [ServerBackend.GroupMessage] = []
    var drafts: [String: String] = [:]
    var goal: (title: String, status: String)?
    var error: String?
    /// A short confirmation, e.g. after a report.
    var notice: String?
    /// People and Bots, with who brought each Bot; nil on servers without people (my Bots only then).
    private(set) var roster: GroupMembers?
    private var rosterAsked = false
    /// Group posts still waiting for their replies.
    var inFlight = 0
    var sending: Bool { inFlight > 0 }
    private var quietPolls = 0
    private var poller: Task<Void, Never>?

    private let maySend: () -> Bool

    init(group: GroupSummary, server: ServerBackend, maySend: @escaping () -> Bool) {
        self.maySend = maySend
        self.group = group
        self.server = server
    }

    /// The group's Bots as the room draws them: mine as in my directory, others' from their look.
    var bots: [BotProfile] {
        guard let roster else { return group.members }
        let mine = roster.bots.filter(\.mine) + roster.bots.filter { !$0.mine }
        return mine.map { $0.profile(directory: server.directory) }
    }

    /// Any Bot that may have spoken here, including my past members.
    func member(_ id: String?) -> BotProfile? {
        guard let id else { return nil }
        return bots.first { $0.id == id } ?? server.directory.first { $0.id == id }
    }

    func person(_ id: String?) -> GroupPerson? { roster?.person(id) }

    /// Show people, invites and leaving: a 协作群, or one I may invite friends to.
    func showsPeople(friends: Bool) -> Bool { group.collaborative || (friends && roster?.canInvite == true) }

    /// "<owner>的 · <Bot>" for a Bot someone else brought.
    func botLabel(_ id: String?, fallback: String) -> String {
        let name = member(id)?.name ?? fallback
        guard let info = roster?.bot(id), !info.mine, let owner = person(info.ownerId)?.name else { return name }
        return L("groups.botOf %@ %@", owner, name)
    }

    /// A Bot ran for someone other than its owner: a guest turn (the web's rule).
    func isGuestTurn(_ message: ServerBackend.GroupMessage) -> Bool {
        guard message.role == "assistant", group.collaborative, let info = roster?.bot(message.agentId) else { return false }
        let caller = messages.first { $0.role == "user" && $0.requestId == message.requestId }?.senderId
        if let caller, let owner = info.ownerId { return caller != owner }
        return !info.mine
    }

    /// People I can @: active, not me.
    var mentionPeople: [GroupPerson] { roster?.people.filter { !$0.isMe && !$0.isPending } ?? [] }

    var mentionTargets: [MentionTarget] {
        let botNames = Set(bots.map(\.name))
        return bots.map { MentionTarget(id: $0.id, name: $0.name) }
            + mentionPeople.map {
                // A name shared with a Bot calls the Bot; the person needs @id.
                MentionTarget(id: $0.lynxceId, name: botNames.contains($0.displayName) ? "" : $0.displayName, person: true)
            }
    }

    /// What to type after "@": the name, or the id when the name is empty or shared.
    func mentionToken(_ target: MentionTarget) -> String {
        let shared = mentionTargets.contains { $0.id != target.id && $0.name == target.name }
        return target.name.isEmpty || shared ? target.id : target.name
    }

    /// Reload the group (owner, people flags) and its people and Bots; older servers keep my Bots.
    func loadRoster() async {
        if let fresh = try? await server.groupDetail(group.id) { group = fresh }
        if let members = try? await server.groupMembers(group.id) { roster = members }
    }

    /// Run a people action, then reload the roster. Returns the error to show, if any.
    func act(_ work: () async throws -> Void) async -> String? {
        do {
            try await work()
            await loadRoster()
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func report(_ message: ServerBackend.GroupMessage, reason: Int) {
        Task {
            do {
                try await server.reportGroupMessage(group.id, message: message.id, reason: FriendsAPI.reasons[reason])
                notice = L("friends.reported")
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    func start() {
        poller?.cancel()
        poller = Task {
            while !Task.isCancelled {
                await poll()
                let active = !drafts.isEmpty || sending || quietPolls < 4
                try? await Task.sleep(for: .seconds(active ? 2.5 : 10))
            }
        }
    }

    func stop() { poller?.cancel() }

    func poll() async {
        if !rosterAsked {
            rosterAsked = true
            await loadRoster()
        }
        do {
            // Local echoes are not server ids; page after the last real message.
            let after = messages.last { !$0.id.hasPrefix("local-") }?.id
            async let fresh = server.groupMessages(group.id, after: after)
            async let live = server.groupDrafts(group.id)
            let (new, current) = try await (fresh, live)
            if !new.isEmpty {
                let delivered = Set(new.compactMap(\.requestId))
                messages.removeAll { $0.id.hasPrefix("local-") && $0.role == "user" && delivered.contains($0.requestId ?? "") }
                let fresh = new.filter { row in !messages.contains { $0.id == row.id } }
                // Keep local echoes (still sending or failed) at the end.
                let local = messages.filter { $0.id.hasPrefix("local-") }
                messages = messages.filter { !$0.id.hasPrefix("local-") } + fresh + local
                // Someone joined or left, or brought or took away Bots.
                if fresh.contains(where: { $0.role == "event" && ($0.event == "people" || $0.event == "bots") }) {
                    await loadRoster()
                }
                await server.markGroupRead(group.id)
            }
            drafts = Dictionary(current.map { ($0.agentId, $0.text) }, uniquingKeysWith: { _, b in b })
            quietPolls = new.isEmpty && current.isEmpty ? quietPolls + 1 : 0
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
        // Goals are the owner's.
        if goal == nil, group.isOwner { goal = try? await server.groupGoal(group.id) }
    }

    func send(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        post(trimmed, requestId: UUID().uuidString.lowercased())
    }

    /// Send a failed message again; the same request id keeps the server from doubling it.
    func retry(_ message: ServerBackend.GroupMessage) {
        guard let requestId = message.requestId else { return }
        post(message.text, requestId: requestId)
    }

    private func post(_ text: String, requestId: String) {
        guard maySend() else { return }
        let localId = "local-" + requestId
        let mentions = Self.resolve(text, targets: mentionTargets)
        messages.removeAll { $0.id == localId }
        messages.append(.init(id: localId, role: "user", agentId: nil, text: text, createdAt: .now, requestId: requestId))
        inFlight += 1
        quietPolls = 0
        start()
        Task {
            defer { inFlight -= 1 }
            do {
                // Blocks until every reply is done; the poller shows progress meanwhile.
                guard maySend() else { return }
                try await server.postGroupMessage(
                    group.id, text: text, mentions: mentions.bots, people: mentions.people, requestId: requestId
                )
                messages.removeAll { $0.id == localId }
            } catch {
                // Keep the text so nothing typed is lost; tap to retry.
                if let index = messages.firstIndex(where: { $0.id == localId }) { messages[index].role = "failed" }
                self.error = error.localizedDescription
            }
            await poll()
        }
    }

    /// `@Name` handles in the text → member ids, longest names first so "@Ann Lee" beats "@Ann".
    static func mentions(in text: String, members: [BotProfile]) -> [String] {
        resolve(text, targets: members.map { MentionTarget(id: $0.id, name: $0.name) }).bots
    }

    /// `@Name` / `@id` handles outside quoted lines → Bots to call and people to notify. Longest handles
    /// first so "@Ann Lee" beats "@Ann"; a name two members share reaches neither (they need `@id`).
    static func resolve(_ text: String, targets: [MentionTarget]) -> (bots: [String], people: [String]) {
        let unquoted = text.split(separator: "\n", omittingEmptySubsequences: false)
            .filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix(">") }
            .joined(separator: "\n")
        var owners: [String: [Int]] = [:]
        for (index, target) in targets.enumerated() {
            for label in Set([target.id, target.name]) where !label.isEmpty { owners[label, default: []].append(index) }
        }
        var remaining = unquoted
        var bots: [String] = []
        var people: [String] = []
        for label in owners.keys.sorted(by: { $0.count > $1.count }) {
            let handle = "@" + label
            guard remaining.contains(handle) else { continue }
            remaining = remaining.replacingOccurrences(of: handle, with: " ")
            guard let hit = owners[label], hit.count == 1 else { continue }
            let target = targets[hit[0]]
            if target.person {
                if !people.contains(target.id) { people.append(target.id) }
            } else if !bots.contains(target.id) {
                bots.append(target.id)
            }
        }
        return (bots, people)
    }
}

struct GroupRoomView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openDrawer) private var openDrawer
    let group: GroupSummary
    /// My Lynxce friends, where groups with people are possible (Octop Bot cloud); nil elsewhere.
    var friends: FriendsStore? = nil
    @State private var room: GroupRoom?
    @State private var text = ""
    @State private var showInfo = false
    @State private var atBottom = true

    var body: some View {
        VStack(spacing: 0) {
            if let room {
                timeline(room)
                composer(room)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(Palette.background)
        .navigationTitle(group.name)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let openDrawer {
                ToolbarItem(placement: .topBarLeading) { DrawerButton(action: openDrawer) }
            }
            ToolbarItem(placement: .topBarTrailing) {
                Button { showInfo = true } label: { GroupCharacterView(members: room?.bots ?? group.members, size: 30) }
                    .accessibilityLabel(Text("groups.members"))
            }
        }
        .sheet(isPresented: $showInfo) { if let room { GroupInfoView(room: room, friends: friends) } }
        .task {
            guard let server = model.server else { return }
            let room = GroupRoom(group: group, server: server) { model.server === server && model.allowsAISharing }
            self.room = room
            room.start()
            // Opening the room reads it.
            model.groupActivity[group.id]?.unreadCount = 0
            model.groupActivity[group.id]?.mentionCount = 0
        }
        .onDisappear {
            room?.stop()
            Task { await model.refreshGroupActivity() }
        }
    }

    private func timeline(_ room: GroupRoom) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 16) {
                    if room.messages.isEmpty && room.drafts.isEmpty {
                        VStack(spacing: 14) {
                            HStack(spacing: -10) {
                                ForEach(room.bots.prefix(5)) { bot in
                                    CharacterView(look: bot.look, size: 64, seed: bot.id)
                                }
                            }
                            Text("groups.start").font(.subheadline).foregroundStyle(Palette.secondary)
                                .multilineTextAlignment(.center)
                            if !room.bots.isEmpty {
                                ScrollView(.horizontal, showsIndicators: false) {
                                    HStack(spacing: 8) {
                                        ForEach(room.bots.prefix(6)) { bot in
                                            Button {
                                                Haptics.tap()
                                                let prefix = text.isEmpty || text.hasSuffix(" ") ? "" : " "
                                                text += "\(prefix)@\(room.mentionToken(MentionTarget(id: bot.id, name: bot.name))) "
                                            } label: {
                                                HStack(spacing: 6) {
                                                    CharacterView(look: bot.look, size: 18, seed: bot.id)
                                                    Text("@\(bot.name)")
                                                }
                                            }
                                            .buttonStyle(PillButtonStyle())
                                        }
                                    }
                                    .padding(.horizontal, 4)
                                }
                                .padding(.top, 4)
                            }
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.top, 108)
                    }
                    if let goal = room.goal {
                        Label(goal.title, systemImage: "flag.checkered")
                            .font(.subheadline.weight(.medium))
                            .padding(12)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 14))
                    }
                    ForEach(Array(room.messages.enumerated()), id: \.element.id) { index, message in
                        let previous = index > 0 ? room.messages[index - 1].createdAt : nil
                        if TimeLabel.needsSeparator(message.createdAt, after: previous) {
                            TimeSeparator(date: message.createdAt)
                        }
                        row(message, room: room)
                    }
                    ForEach(room.drafts.sorted(by: { $0.key < $1.key }), id: \.key) { agent, draft in
                        botRow(room.member(agent), label: room.botLabel(agent, fallback: "Bot"), guest: false, text: draft, live: true)
                    }
                    Color.clear.frame(height: 8).id("end")
                        .onAppear { atBottom = true }
                        .onDisappear { atBottom = false }
                }
                .padding(16)
                .chatTextSize()
            }
            .defaultScrollAnchor(.bottom)
            .scrollDismissesKeyboard(.interactively)
            .onChange(of: room.messages.count) {
                if atBottom {
                    if reduceMotion { proxy.scrollTo("end", anchor: .bottom) }
                    else { withAnimation { proxy.scrollTo("end", anchor: .bottom) } }
                }
            }
            .onChange(of: room.drafts) {
                if atBottom { proxy.scrollTo("end", anchor: .bottom) }
            }
            .overlay(alignment: .bottom) {
                if !atBottom && !room.messages.isEmpty {
                    Button {
                        Haptics.tap()
                        if reduceMotion { proxy.scrollTo("end", anchor: .bottom) }
                        else { withAnimation(.snappy) { proxy.scrollTo("end", anchor: .bottom) } }
                    } label: {
                        Image(systemName: "arrow.down")
                            .font(.callout.weight(.semibold))
                            .frame(width: 38, height: 38)
                            .background(Palette.raised, in: Circle())
                            .overlay(Circle().stroke(Palette.hairline, lineWidth: 0.5))
                            .shadow(color: .black.opacity(0.2), radius: 6, y: 2)
                    }
                    .foregroundStyle(Palette.text)
                    .padding(.bottom, 8)
                    .transition(.scale.combined(with: .opacity))
                    .accessibilityLabel(Text("chat.jumpToLatest"))
                }
            }
            .overlay(alignment: .top) {
                if let error = room.error {
                    ErrorBanner(text: error) { withAnimation { room.error = nil } }
                } else if room.notice != nil {
                    GroupNotice(text: Binding(get: { room.notice }, set: { room.notice = $0 }))
                }
            }
            .animation(reduceMotion ? nil : .snappy, value: room.error)
            .animation(reduceMotion ? nil : .snappy, value: atBottom)
        }
    }

    @ViewBuilder
    private func row(_ message: ServerBackend.GroupMessage, room: GroupRoom) -> some View {
        if message.role == "event" {
            // Joined, left, brought or took Bots away; hand-off limits.
            Text(verbatim: message.text)
                .font(.caption).foregroundStyle(Palette.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity)
        } else if message.role == "user" && !message.fromMe {
            personRow(message, room: room)
        } else if message.role == "user" || message.role == "failed" {
            HStack {
                Spacer(minLength: 48)
                VStack(alignment: .trailing, spacing: 4) {
                    Text(message.text)
                        .padding(.horizontal, 16).padding(.vertical, 11)
                        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                        .contextMenu { Button("common.copy", systemImage: "doc.on.doc") { Clipboard.copy(message.text) } }
                    if message.role == "failed" {
                        Button {
                            Haptics.tap()
                            room.retry(message)
                        } label: {
                            Label("groups.sendFailed", systemImage: "exclamationmark.circle.fill")
                                .font(.caption).foregroundStyle(.red)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        } else if message.role == "error" {
            Label(message.text, systemImage: "exclamationmark.triangle").font(.footnote).foregroundStyle(.red)
        } else {
            botRow(
                room.member(message.agentId), label: room.botLabel(message.agentId, fallback: "Bot"),
                guest: room.isGuestTurn(message), text: message.text, live: false
            )
            .contextMenu { Button("common.copy", systemImage: "doc.on.doc") { Clipboard.copy(message.text) } }
        }
    }

    /// Someone else's message: on the left with their name and avatar; long-press to report.
    private func personRow(_ message: ServerBackend.GroupMessage, room: GroupRoom) -> some View {
        let person = room.person(message.senderId)
        let name = person?.name ?? message.senderId ?? ""
        return HStack(alignment: .top, spacing: 10) {
            LynxceAvatar(name: name, url: person?.avatar, size: 30, branded: false)
            VStack(alignment: .leading, spacing: 4) {
                Text(verbatim: name).font(.caption.weight(.semibold)).foregroundStyle(Palette.secondary).lineLimit(1)
                Text(message.text)
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(Palette.bubble, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                    .contextMenu {
                        Button("common.copy", systemImage: "doc.on.doc") { Clipboard.copy(message.text) }
                        Menu {
                            ForEach(FriendsAPI.reasons.indices, id: \.self) { index in
                                Button(LocalizedStringKey("friends.reason.\(index)")) { room.report(message, reason: index) }
                            }
                        } label: {
                            Label("friends.report", systemImage: "exclamationmark.bubble")
                        }
                    }
            }
            Spacer(minLength: 48)
        }
    }

    private func botRow(_ bot: BotProfile?, label: String, guest: Bool, text: String, live: Bool) -> some View {
        HStack(alignment: .top, spacing: 10) {
            CharacterView(look: bot?.look ?? .fallback, size: 30, motion: live ? .working : .idle, seed: bot?.id ?? "")
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Text(verbatim: label).font(.caption.weight(.semibold)).foregroundStyle(bot?.accent ?? Palette.secondary)
                        .lineLimit(1)
                    if guest {
                        GroupTag(text: "groups.guest")
                            .accessibilityHint(Text("groups.guest.hint"))
                    }
                }
                if text.isEmpty && live {
                    TypingDots()
                } else {
                    MarkdownText(text: text)
                }
            }
        }
    }

    private func composer(_ room: GroupRoom) -> some View {
        let query = Self.mentionQuery(text)
        let options = query.map { mentionOptions(room, matching: $0) } ?? []
        return VStack(spacing: 6) {
            if !options.isEmpty {
                mentionPicker(options, room: room)
            }
            HStack(alignment: .bottom, spacing: 6) {
                TextField("groups.placeholder", text: $text, axis: .vertical)
                    .lineLimit(1...6)
                    .padding(.vertical, 10)
                    .padding(.leading, 14)
                Button {
                    Haptics.tap()
                    room.send(text)
                    text = ""
                } label: {
                    Image(systemName: "arrow.up").font(.callout.weight(.bold))
                        .frame(width: 36, height: 36)
                        .background(Palette.text, in: Circle()).foregroundStyle(Palette.background)
                }
                .disabled(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                .opacity(text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? 0.4 : 1)
                .padding(.bottom, 2)
            }
            .padding(.trailing, 5)
            .padding(.vertical, 4)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 26, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 26, style: .continuous).stroke(Palette.hairline, lineWidth: 0.5))
            .padding(.horizontal, 12)
            .padding(.bottom, 8)
        }
        .chatTextSize()
    }

    /// One row of the @ list.
    struct MentionOption: Identifiable {
        enum Kind { case person, mine, theirs }
        var target: MentionTarget
        var kind: Kind
        var title: String
        var caption: LocalizedStringKey?
        var disabled = false
        var bot: BotProfile?
        var person: GroupPerson?
        var id: String { (target.person ? "p:" : "b:") + target.id }
    }

    /// People, then my Bots (full access, I pay), then others' Bots (guest, I pay; closed ones disabled).
    private func mentionOptions(_ room: GroupRoom, matching query: String) -> [MentionOption] {
        let collaborative = room.group.collaborative
        let people = room.mentionPeople.map { person in
            MentionOption(
                target: room.mentionTargets.first { $0.person && $0.id == person.lynxceId }
                    ?? MentionTarget(id: person.lynxceId, name: "", person: true),
                kind: .person, title: person.name, caption: "groups.mention.person", person: person
            )
        }
        let bots = room.bots.map { bot in
            let info = room.roster?.bot(bot.id)
            let theirs = info.map { !$0.mine } ?? false
            let closed = theirs && info?.acceptsGuests == false
            let caption: LocalizedStringKey? = !collaborative ? nil
                : closed ? "groups.mention.closed" : theirs ? "groups.mention.guest" : "groups.mention.mine"
            return MentionOption(
                target: MentionTarget(id: bot.id, name: bot.name), kind: theirs ? .theirs : .mine,
                title: room.botLabel(bot.id, fallback: bot.name), caption: caption, disabled: closed, bot: bot
            )
        }
        let all = people + bots.filter { $0.kind == .mine } + bots.filter { $0.kind == .theirs }
        guard !query.isEmpty else { return all }
        return all.filter { $0.title.localizedCaseInsensitiveContains(query) || $0.target.id.localizedCaseInsensitiveContains(query) }
    }

    private func mentionPicker(_ options: [MentionOption], room: GroupRoom) -> some View {
        let sections: [(LocalizedStringKey, [MentionOption])] = room.group.collaborative
            ? [(LocalizedStringKey("groups.mention.people"), options.filter { $0.kind == .person }),
               (LocalizedStringKey("groups.mention.myBots"), options.filter { $0.kind == .mine }),
               (LocalizedStringKey("groups.mention.theirBots"), options.filter { $0.kind == .theirs })]
            : [(LocalizedStringKey("groups.members"), options)]
        return ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(sections.enumerated()), id: \.offset) { _, section in
                    if !section.1.isEmpty {
                        if room.group.collaborative {
                            Text(section.0).font(.caption.weight(.semibold)).foregroundStyle(Palette.secondary)
                                .padding(.horizontal, 14).padding(.top, 8).padding(.bottom, 2)
                        }
                        ForEach(section.1) { option in
                            Button {
                                Haptics.tap()
                                if let at = text.lastIndex(of: "@") { text = String(text[..<at]) }
                                text += "@\(room.mentionToken(option.target)) "
                            } label: {
                                HStack(spacing: 10) {
                                    if let bot = option.bot {
                                        CharacterView(look: bot.look, size: 24, seed: bot.id)
                                    } else if let person = option.person {
                                        LynxceAvatar(name: person.name, url: person.avatar, size: 24, branded: false)
                                    }
                                    Text(verbatim: option.title).foregroundStyle(Palette.text).lineLimit(1)
                                    Spacer(minLength: 6)
                                    if let caption = option.caption {
                                        Text(caption).font(.caption2).foregroundStyle(Palette.secondary).lineLimit(1)
                                    }
                                }
                                .padding(.horizontal, 14)
                                .frame(height: 40)
                                .contentShape(Rectangle())
                            }
                            .buttonStyle(.plain)
                            .disabled(option.disabled)
                            .opacity(option.disabled ? 0.45 : 1)
                        }
                    }
                }
            }
            .padding(.vertical, 4)
        }
        .frame(maxHeight: 220)
        .fixedSize(horizontal: false, vertical: true)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(Palette.hairline, lineWidth: 0.5))
        .padding(.horizontal, 12)
    }

    /// The partial name after a trailing "@", if the user is typing a mention.
    static func mentionQuery(_ text: String) -> String? {
        guard let at = text.lastIndex(of: "@") else { return nil }
        let tail = text[text.index(after: at)...]
        guard !tail.contains(" "), !tail.contains("\n") else { return nil }
        if at > text.startIndex, !text[text.index(before: at)].isWhitespace { return nil }
        return String(tail)
    }
}

/// A small label beside a name: 访客, 群主, 待加入, 我.
struct GroupTag: View {
    let text: LocalizedStringKey

    var body: some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .foregroundStyle(Palette.secondary)
            .padding(.horizontal, 6)
            .padding(.vertical, 1.5)
            .background(Palette.raised, in: Capsule())
    }
}

/// A confirmation floating at the top of a group screen; hides itself after 3 s or on tap.
struct GroupNotice: View {
    @Binding var text: String?

    var body: some View {
        if let text {
            Text(verbatim: text)
                .font(.footnote)
                .foregroundStyle(Palette.text)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(.regularMaterial, in: Capsule())
                .overlay(Capsule().stroke(Palette.hairline, lineWidth: 0.5))
                .padding(.top, 8)
                .onTapGesture { self.text = nil }
                .transition(.move(edge: .top).combined(with: .opacity))
                .task(id: text) {
                    try? await Task.sleep(for: .seconds(3))
                    self.text = nil
                }
        }
    }
}
