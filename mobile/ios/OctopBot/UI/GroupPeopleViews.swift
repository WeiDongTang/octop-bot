import SwiftUI

// MARK: New group

/// A new server group. Where friends are available (Octop Bot cloud) it can mix my Lynxce friends and my Bots,
/// like the web: 好友 | 我的 Bot, chips for what is picked, and Bots that answer only when @-mentioned.
struct GroupCreator: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// My friends where groups with people are possible; nil keeps the Bot-only form.
    var friends: FriendsStore?
    @State private var name = ""
    @State private var picked: [String] = []
    @State private var people: [String] = []
    @State private var showFriends = true
    @State private var query = ""
    @State private var replyMode = "admin_first"
    /// nil: Chief (or the first Bot picked); "": no administrator.
    @State private var adminChoice: String?
    @State private var saving = false
    @State private var error: String?

    private var chosenBots: [BotProfile] { picked.compactMap { id in model.bots.first { $0.id == id } } }

    private var admin: BotProfile? {
        if adminChoice == "" && replyMode == "mention_only" { return nil }
        if let id = adminChoice, let bot = chosenBots.first(where: { $0.id == id }) { return bot }
        return chosenBots.first(where: \.isChief) ?? chosenBots.first
    }

    /// With friends in the group, every Bot answering every message is not offered.
    private var replyModes: [String] { people.isEmpty ? ["admin_first", "all_members", "mention_only"] : ["mention_only", "admin_first"] }

    private var canSave: Bool {
        guard !name.trimmingCharacters(in: .whitespaces).isEmpty else { return false }
        guard friends != nil else { return picked.count >= 2 }
        return (!people.isEmpty || !chosenBots.isEmpty) && (admin != nil || replyMode == "mention_only")
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("groups.name") {
                    TextField("groups.name.placeholder", text: $name)
                }
                if let friends {
                    Section {
                        Picker("", selection: $showFriends) {
                            Text("groups.tab.friends").tag(true)
                            Text("groups.tab.bots").tag(false)
                        }
                        .pickerStyle(.segmented)
                        .labelsHidden()
                        if !people.isEmpty || !picked.isEmpty { chips(friends) }
                    }
                    if showFriends {
                        Section {
                            FriendPickRows(friends: friends.friends.filter { $0.blocked != true }, picked: $people, query: $query)
                        }
                    } else {
                        Section { botRows }
                    }
                    Section {
                        Picker("groups.replyMode", selection: $replyMode) {
                            ForEach(replyModes, id: \.self) { mode in
                                Text(LocalizedStringKey("groups.replyMode." + mode)).tag(mode)
                            }
                        }
                        if !chosenBots.isEmpty {
                            Picker("groups.admin", selection: Binding(get: { admin?.id ?? "" }, set: { adminChoice = $0 })) {
                                if replyMode == "mention_only" { Text("groups.noAdmin").tag("") }
                                ForEach(chosenBots) { Text(verbatim: $0.name).tag($0.id) }
                            }
                        }
                    } header: {
                        Text("groups.replyMode")
                    } footer: {
                        if !people.isEmpty { Text("groups.adminOptional") }
                    }
                    if !people.isEmpty {
                        Section {
                            Label("groups.botsSeeAll", systemImage: "eye")
                                .font(.subheadline)
                        } footer: {
                            Text("groups.pendingHint")
                        }
                    }
                } else {
                    Section("groups.members") { botRows }
                }
                if let error { Section { Text(error).foregroundStyle(.red) } }
            }
            .onChange(of: people.isEmpty) { _, empty in
                // A Bot answering every person's message would spend everyone's credits.
                if !empty && replyMode != "mention_only" { replyMode = "mention_only" }
            }
            .navigationTitle("groups.new")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if saving { ProgressView() } else {
                        Button("common.save", action: save).disabled(!canSave)
                    }
                }
            }
        }
    }

    private var botRows: some View {
        ForEach(model.bots) { bot in
            Button {
                if let index = picked.firstIndex(of: bot.id) { picked.remove(at: index) } else { picked.append(bot.id) }
            } label: {
                HStack(spacing: 12) {
                    CharacterView(look: bot.look, size: 34, seed: bot.id)
                    Text(bot.name).foregroundStyle(Palette.text)
                    Spacer()
                    Image(systemName: picked.contains(bot.id) ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(picked.contains(bot.id) ? bot.accent : Palette.secondary)
                        .font(.title3)
                }
            }
        }
    }

    /// What is picked so far, friends then Bots; tap × to drop one.
    private func chips(_ store: FriendsStore) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 6) {
                ForEach(people, id: \.self) { id in
                    if let friend = store.friend(id) {
                        chip(remove: { people.removeAll { $0 == id } }) {
                            FriendAvatar(person: friend, size: 18)
                            Text(verbatim: friend.name)
                        }
                    }
                }
                ForEach(chosenBots) { bot in
                    chip(remove: { picked.removeAll { $0 == bot.id } }) {
                        CharacterView(look: bot.look, size: 18, seed: bot.id)
                        Text(verbatim: bot.name)
                    }
                }
            }
        }
    }

    private func chip<Content: View>(remove: @escaping () -> Void, @ViewBuilder content: () -> Content) -> some View {
        Button(action: remove) {
            HStack(spacing: 5) {
                content()
                Image(systemName: "xmark").font(.caption2.weight(.bold)).foregroundStyle(Palette.secondary)
            }
            .font(.footnote)
            .foregroundStyle(Palette.text)
            .padding(.leading, 6)
            .padding(.trailing, 9)
            .frame(height: 28)
            .background(Palette.raised, in: Capsule())
        }
        .buttonStyle(.plain)
    }

    private func save() {
        saving = true
        Task {
            defer { saving = false }
            do {
                let trimmed = name.trimmingCharacters(in: .whitespaces)
                if friends == nil {
                    try await model.createGroup(name: trimmed, members: chosenBots)
                } else {
                    try await model.createGroup(
                        name: trimmed, members: chosenBots, admin: admin, replyMode: replyMode, people: people
                    )
                }
                dismiss()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}

/// Friends with a search field and checkmarks.
struct FriendPickRows: View {
    let friends: [FriendPerson]
    @Binding var picked: [String]
    @Binding var query: String

    var body: some View {
        let needle = query.trimmingCharacters(in: .whitespaces)
        let shown = friends.filter {
            needle.isEmpty || $0.name.localizedCaseInsensitiveContains(needle) || $0.displayName.localizedCaseInsensitiveContains(needle)
        }
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(Palette.secondary)
            TextField("groups.searchFriends", text: $query).autocorrectionDisabled()
        }
        ForEach(shown) { friend in
            Button {
                if let index = picked.firstIndex(of: friend.userId) { picked.remove(at: index) } else { picked.append(friend.userId) }
            } label: {
                HStack(spacing: 12) {
                    FriendAvatar(person: friend, size: 34)
                    Text(verbatim: friend.name).foregroundStyle(Palette.text).lineLimit(1)
                    Spacer()
                    Image(systemName: picked.contains(friend.userId) ? "checkmark.circle.fill" : "circle")
                        .foregroundStyle(picked.contains(friend.userId) ? Palette.brand : Palette.secondary)
                        .font(.title3)
                }
            }
        }
        if shown.isEmpty {
            Text("groups.noFriends").font(.footnote).foregroundStyle(Palette.secondary)
        }
    }
}

// MARK: Group info

/// The room's info sheet: people (群主 / 待加入 / 我), Bots and who brought them, inviting friends, bringing my
/// Bots, removing, leaving; the Goal and shared memory for the owner.
struct GroupInfoView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let room: GroupRoom
    var friends: FriendsStore?
    @State private var memory: String?
    @State private var error: String?
    @State private var busy = false
    @State private var sheet: Sheet?
    @State private var removing: Removal?
    @State private var confirmLeave = false

    enum Sheet: String, Identifiable {
        case invite, bots
        var id: String { rawValue }
    }

    struct Removal: Identifiable {
        var id: String
        var name: String
        var person: Bool
    }

    var body: some View {
        let owner = room.group.isOwner
        let showsPeople = room.showsPeople(friends: friends != nil)
        NavigationStack {
            List {
                if showsPeople, let roster = room.roster {
                    Section {
                        ForEach(roster.people) { person in personRow(person, owner: owner) }
                        if roster.canInvite, friends != nil {
                            Button { sheet = .invite } label: { Label("groups.invite", systemImage: "person.badge.plus") }
                        }
                        if owner {
                            Toggle("groups.allowInvite", isOn: Binding(
                                get: { roster.allowMemberInvite },
                                set: { on in run { try await room.server.setGroupAllowsInvites(room.group.id, on) } }
                            ))
                        }
                    } header: {
                        Text(verbatim: L("groups.people %lld", roster.people.count))
                    }
                }
                Section {
                    ForEach(room.bots) { bot in botRow(bot, owner: owner, showsPeople: showsPeople) }
                    if showsPeople {
                        Button { sheet = .bots } label: { Label("groups.bringBots", systemImage: "plus") }
                    }
                } header: {
                    if showsPeople { Text(verbatim: L("groups.bots %lld", room.bots.count)) } else { Text("groups.members") }
                }
                if owner, let goal = room.goal {
                    Section("groups.goal") {
                        Text(goal.title)
                        Text(goal.status).foregroundStyle(Palette.secondary)
                    }
                }
                if owner {
                    Section("groups.memory") {
                        if let memory {
                            Text(memory.isEmpty ? L("groups.memory.empty") : memory)
                                .font(.callout)
                                .foregroundStyle(memory.isEmpty ? Palette.secondary : Palette.text)
                        } else {
                            ProgressView()
                        }
                    }
                } else {
                    Section {
                        Button("groups.leave", role: .destructive) { confirmLeave = true }
                            .frame(maxWidth: .infinity)
                    }
                }
                if let error { Section { Text(verbatim: error).foregroundStyle(.red) } }
            }
            .disabled(busy)
            .overlay(alignment: .top) { GroupNotice(text: Binding(get: { room.notice }, set: { room.notice = $0 })) }
            .navigationTitle(room.group.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("common.done") { dismiss() } } }
            .task {
                guard owner else { return }
                memory = (try? await room.server.groupMemory(room.group.id)) ?? ""
            }
            .refreshable { await room.loadRoster() }
            .confirmationDialog(
                Text(verbatim: removing.map { L("groups.removeConfirm %@", $0.name) } ?? ""),
                isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
                titleVisibility: .visible, presenting: removing
            ) { target in
                Button("groups.remove", role: .destructive) {
                    let group = room.group.id
                    run {
                        if target.person { try await room.server.removeGroupPerson(group, target.id) }
                        else { try await room.server.removeGroupBot(group, target.id) }
                    }
                }
            }
            .confirmationDialog(Text("groups.leave"), isPresented: $confirmLeave, titleVisibility: .visible) {
                Button("groups.leave", role: .destructive) {
                    run({ try await room.server.leaveGroup(room.group.id) }) {
                        dismiss()
                        Task { await model.refresh() }
                    }
                }
            } message: {
                Text("groups.leaveConfirm")
            }
            .sheet(item: $sheet) { sheet in
                switch sheet {
                case .invite:
                    if let friends {
                        let present = Set(room.roster?.people.map(\.lynxceId) ?? [])
                        FriendPickSheet(friends: friends.friends.filter { $0.blocked != true && !present.contains($0.userId) }) { ids in
                            invite(ids)
                        }
                    }
                case .bots:
                    let present = Set(room.bots.map(\.id))
                    BotPickSheet(bots: model.bots.filter { !present.contains($0.id) }) { ids in
                        run { try await room.server.addGroupBots(room.group.id, ids) }
                    }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    private func personRow(_ person: GroupPerson, owner: Bool) -> some View {
        HStack(spacing: 12) {
            LynxceAvatar(name: person.name, url: person.avatar, size: 32, branded: false)
            Text(verbatim: person.name).lineLimit(1)
            if person.isMe { GroupTag(text: "groups.me") }
            if person.isOwner { GroupTag(text: "groups.owner") }
            if person.isPending { GroupTag(text: "groups.pending") }
            Spacer(minLength: 4)
            if owner && !person.isOwner {
                removeButton(Removal(id: person.lynxceId, name: person.name, person: true))
            }
        }
    }

    private func botRow(_ bot: BotProfile, owner: Bool, showsPeople: Bool) -> some View {
        let info = room.roster?.bot(bot.id)
        let by = info.flatMap { $0.mine ? nil : room.person($0.ownerId)?.name }
        return HStack(spacing: 12) {
            CharacterView(look: bot.look, size: 32, seed: bot.id)
            VStack(alignment: .leading, spacing: 1) {
                Text(verbatim: bot.name).lineLimit(1)
                if showsPeople, let by {
                    Text(verbatim: L("groups.broughtBy %@", by)).font(.caption).foregroundStyle(Palette.secondary)
                }
            }
            if bot.id == room.group.adminId { GroupTag(text: "groups.admin") }
            Spacer(minLength: 4)
            if showsPeople && (owner || info?.mine == true) {
                removeButton(Removal(id: bot.id, name: bot.name, person: false))
            }
        }
    }

    private func removeButton(_ target: Removal) -> some View {
        Button { removing = target } label: {
            Image(systemName: "minus.circle").foregroundStyle(Palette.secondary)
        }
        .buttonStyle(.borderless)
        .accessibilityLabel(Text(verbatim: L("groups.remove") + " " + target.name))
    }

    private func invite(_ ids: [String]) {
        busy = true
        error = nil
        Task {
            var pending: [String] = []
            let failed = await room.act { pending = try await room.server.addGroupPeople(room.group.id, ids) }
            busy = false
            error = failed
            if failed == nil {
                room.notice = pending.isEmpty ? L("groups.invited") : L("groups.invitedPending %lld", pending.count)
            }
        }
    }

    private func run(_ work: @escaping () async throws -> Void, after: (() -> Void)? = nil) {
        busy = true
        error = nil
        Task {
            let failed = await room.act(work)
            busy = false
            error = failed
            if failed == nil { after?() }
        }
    }
}

/// Pick friends to invite into a group.
struct FriendPickSheet: View {
    @Environment(\.dismiss) private var dismiss
    let friends: [FriendPerson]
    var onDone: ([String]) -> Void
    @State private var picked: [String] = []
    @State private var query = ""

    var body: some View {
        NavigationStack {
            List {
                Section {
                    FriendPickRows(friends: friends, picked: $picked, query: $query)
                } footer: {
                    Text("groups.pendingHint")
                }
            }
            .navigationTitle("groups.inviteTitle")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("groups.invite") {
                        onDone(picked)
                        dismiss()
                    }
                    .disabled(picked.isEmpty)
                }
            }
        }
    }
}

/// Pick my Bots to bring into a group.
struct BotPickSheet: View {
    @Environment(\.dismiss) private var dismiss
    let bots: [BotProfile]
    var onDone: ([String]) -> Void
    @State private var picked: [String] = []

    var body: some View {
        NavigationStack {
            List {
                ForEach(bots) { bot in
                    Button {
                        if let index = picked.firstIndex(of: bot.id) { picked.remove(at: index) } else { picked.append(bot.id) }
                    } label: {
                        HStack(spacing: 12) {
                            CharacterView(look: bot.look, size: 34, seed: bot.id)
                            Text(bot.name).foregroundStyle(Palette.text)
                            Spacer()
                            Image(systemName: picked.contains(bot.id) ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(picked.contains(bot.id) ? bot.accent : Palette.secondary)
                                .font(.title3)
                        }
                    }
                }
                if bots.isEmpty {
                    Text("groups.noBotsToBring").font(.footnote).foregroundStyle(Palette.secondary)
                }
            }
            .navigationTitle("groups.bringTitle")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("groups.bringBots") {
                        onDone(picked)
                        dismiss()
                    }
                    .disabled(picked.isEmpty)
                }
            }
        }
    }
}

// MARK: Bot settings

/// A Bot's switch for being @-mentioned by other people in my groups (Octop Bot cloud).
struct BotGuestsSection: View {
    let server: ServerBackend
    let botId: String
    @State private var value: Bool?
    /// Older servers have no such switch: show nothing.
    @State private var unavailable = false
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        if !unavailable {
            Section {
                Toggle(isOn: Binding(get: { value ?? true }, set: { save($0) })) {
                    Label("groups.guests.toggle", systemImage: "at")
                }
                .disabled(value == nil || busy)
                .accessibilityIdentifier("botGuests")
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    Text("groups.guests.help")
                    if let error { Text(verbatim: error).foregroundStyle(.red) }
                }
            }
            .task(id: botId) {
                do { value = try await server.botAcceptsGuests(botId) } catch { unavailable = true }
            }
        }
    }

    private func save(_ on: Bool) {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do { value = try await server.setBotAcceptsGuests(botId, on) } catch { self.error = error.localizedDescription }
        }
    }
}
