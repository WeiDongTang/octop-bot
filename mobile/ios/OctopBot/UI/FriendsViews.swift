import CoreImage.CIFilterBuiltins
import Observation
import PhotosUI
import SwiftUI

/// Sheets opened from the friends tab of the drawer.
enum FriendSheet: String, Identifiable {
    case add, requests, blocked
    var id: String { rawValue }
}

/// A short confirmation (or error) floating at the top of a friends screen.
private struct FriendToast: ViewModifier {
    @Binding var text: String?

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .top) {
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
                }
            }
            .animation(.snappy, value: text)
            .task(id: text) {
                guard text != nil else { return }
                try? await Task.sleep(for: .seconds(3))
                text = nil
            }
    }
}

extension View {
    fileprivate func friendToast(_ text: Binding<String?>) -> some View { modifier(FriendToast(text: text)) }
}

private func failure(_ error: Error) -> String {
    (error as? LocalizedError)?.errorDescription ?? L("friends.failed")
}

struct FriendAvatar: View {
    let person: FriendPerson
    var size: CGFloat = 38

    var body: some View {
        LynxceAvatar(name: person.displayName, url: person.avatar, size: size, branded: false)
    }
}

/// A red count, like "3" or "99+".
struct FriendCount: View {
    let count: Int

    var body: some View {
        Text(verbatim: count > 99 ? "99+" : "\(count)")
            .font(.caption2.weight(.bold))
            .monospacedDigit()
            .foregroundStyle(.white)
            .padding(.horizontal, 5)
            .frame(minWidth: 18, minHeight: 18)
            .background(Color.red, in: Capsule())
    }
}

// MARK: Drawer

/// The friends side of the drawer: requests, add, blocked, recent chats, then friends A–Z.
struct FriendsDirectory: View {
    let store: FriendsStore
    var query: String
    var selectedChat: String?
    var selectedProfile: String?
    var openChat: (String) -> Void
    var openProfile: (String) -> Void
    var openSheet: (FriendSheet) -> Void

    var body: some View {
        if !store.loaded {
            ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
        } else {
            let text = query.trimmingCharacters(in: .whitespaces)
            let matches = { (person: FriendPerson) in
                text.isEmpty || person.name.localizedCaseInsensitiveContains(text)
                    || person.displayName.localizedCaseInsensitiveContains(text)
            }
            let recent = store.recent.filter { matches(store.person($0.peer!)) }
            let sections = FriendsAPI.sections(store.friends.filter(matches))
            if text.isEmpty {
                toolRow("person.2", "friends.requests", count: store.pendingRequests) { openSheet(.requests) }
                toolRow("person.badge.plus", "friends.add") { openSheet(.add) }
                toolRow("nosign", "friends.blockedList") { openSheet(.blocked) }
            }
            if !recent.isEmpty {
                heading(Text("friends.recent"))
                ForEach(recent) { chat in
                    let peer = store.person(chat.peer!)
                    Button { openChat(peer.userId) } label: {
                        row(peer, subtitle: chat.lastMessage?.preview ?? "",
                            unread: chat.muted ? 0 : chat.unreadCount,
                            time: chat.lastMessageAt.flatMap(FriendsAPI.date),
                            selected: selectedChat == peer.userId)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("friendChat-\(peer.displayName)")
                }
            }
            if store.friends.isEmpty && text.isEmpty {
                Text("friends.empty").font(.footnote).foregroundStyle(Palette.secondary)
                    .padding(.horizontal, 10).padding(.vertical, 10)
            }
            ForEach(sections, id: \.letter) { section in
                heading(Text(verbatim: section.letter))
                ForEach(section.friends) { friend in
                    Button { openProfile(friend.userId) } label: {
                        row(friend, subtitle: (friend.remark ?? "").isEmpty ? nil : friend.displayName,
                            unread: 0, time: nil, selected: selectedProfile == friend.userId)
                    }
                    .buttonStyle(.plain)
                    .accessibilityIdentifier("friend-\(friend.displayName)")
                }
            }
        }
    }

    private func heading(_ text: Text) -> some View {
        text.font(.footnote.weight(.semibold)).foregroundStyle(Palette.secondary)
            .padding(.horizontal, 10).padding(.top, 14).padding(.bottom, 4)
    }

    private func toolRow(_ symbol: String, _ title: LocalizedStringKey, count: Int = 0, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: symbol)
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(Palette.text)
                    .frame(width: 38, height: 38)
                    .background(Palette.raised, in: Circle())
                Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.text)
                Spacer(minLength: 4)
                if count > 0 { FriendCount(count: count) }
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 6)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }

    private func row(_ person: FriendPerson, subtitle: String?, unread: Int, time: Date?, selected: Bool) -> some View {
        HStack(spacing: 12) {
            FriendAvatar(person: person, size: 38).frame(width: 40, height: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: person.name).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.text).lineLimit(1)
                if let subtitle {
                    Text(verbatim: subtitle).font(.caption)
                        .foregroundStyle(unread > 0 ? Palette.text : Palette.secondary).lineLimit(1)
                }
            }
            Spacer(minLength: 4)
            VStack(alignment: .trailing, spacing: 4) {
                if let time { Text(time.relative).font(.caption2).monospacedDigit().foregroundStyle(Palette.secondary) }
                if unread > 0 { FriendCount(count: unread) }
            }
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 7)
        .background(selected ? Palette.raised : .clear, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
        .contentShape(Rectangle())
    }
}

// MARK: Chat

/// One open friend chat: its messages, paging, sending and live updates.
@Observable
final class FriendRoom {
    let store: FriendsStore
    let friendId: String
    private(set) var chat: FriendChat?
    private(set) var rows: [FriendMessage] = []
    private(set) var hasMore = false
    private(set) var loading = true
    private(set) var failed: String?
    var notice: String?
    var draft = ""
    private(set) var uploading = false
    private var listener: UUID?

    init(store: FriendsStore, friendId: String) {
        self.store = store
        self.friendId = friendId
    }

    var peer: FriendPerson? {
        if let friend = store.friend(friendId) { return friend }
        return chat?.peer.map(store.person)
    }

    var name: String { peer?.name ?? "" }

    func isMine(_ row: FriendMessage) -> Bool { row.pending || (row.senderKind == "user" && row.senderId != friendId) }

    var newestId: String? { rows.last { !$0.pending }?.id }

    func open() async {
        do {
            let opened = try await store.server.openFriendChat(friendId)
            let page = try await store.server.friendMessages(opened.id, before: nil)
            chat = opened
            merge(page.items)
            hasMore = page.hasMore
        } catch {
            failed = failure(error)
        }
        loading = false
        guard let id = chat?.id, listener == nil else { return }
        listener = store.listen { [weak self] event in
            guard let self, event.conversationId == id else { return }
            if event.type == "message.created", let message = event.message {
                merge([message])
            } else if event.type == "message.recalled", let gone = event.messageId {
                markRecalled(gone)
            }
        }
    }

    func close() {
        if let listener { store.stopListening(listener) }
        listener = nil
    }

    /// Insert or replace by id, or by the client id of my copy still being sent; oldest first.
    private func merge(_ incoming: [FriendMessage]) {
        var next = rows
        for row in incoming {
            if let index = next.firstIndex(where: { $0.id == row.id || (row.clientMessageId != nil && $0.clientMessageId == row.clientMessageId) }) {
                next[index] = row
            } else {
                next.append(row)
            }
        }
        rows = next.sorted { $0.createdAt < $1.createdAt }
    }

    private func markRecalled(_ id: String) {
        guard let index = rows.firstIndex(where: { $0.id == id }) else { return }
        rows[index].recalled = true
        rows[index].content = ""
        rows[index].attachments = []
    }

    func older() async {
        guard let chat, let first = rows.first(where: { !$0.pending }) else { return }
        do {
            let page = try await store.server.friendMessages(chat.id, before: first.id)
            merge(page.items)
            hasMore = page.hasMore
        } catch {
            notice = failure(error)
        }
    }

    func markRead() async {
        guard let chat, let newest = newestId else { return }
        try? await store.server.markFriendChatRead(chat.id, upTo: newest)
        await store.refreshChats()
    }

    func send() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        draft = ""
        Task { await send(text, images: []) }
    }

    private func send(_ content: String, images: [FriendImage]) async {
        guard let chat else { return }
        let clientId = FriendsAPI.clientId()
        let pending = FriendMessage(pendingIn: chat.id, clientId: clientId, content: content, images: images)
        merge([pending])
        do {
            let sent = try await store.server.sendFriendMessage(chat.id, content: content, clientId: clientId, images: images)
            merge([sent])
            store.scheduleChats()
        } catch {
            rows.removeAll { $0.id == pending.id }
            if !content.isEmpty && draft.isEmpty { draft = content }
            notice = failure(error)
        }
    }

    func sendImage(_ data: Data) async {
        guard let chat, let jpeg = ImageResizer.jpeg(data) else { return }
        uploading = true
        defer { uploading = false }
        do {
            var image = try await store.server.uploadFriendImage(chat.id, jpeg: jpeg)
            if let picture = UIImage(data: jpeg) {
                image.width = image.width ?? Int(picture.size.width)
                image.height = image.height ?? Int(picture.size.height)
            }
            await send("", images: [image])
        } catch {
            notice = failure(error)
        }
    }

    func recall(_ row: FriendMessage) async {
        guard let chat else { return }
        do {
            try await store.server.recallFriendMessage(chat.id, row.id)
            markRecalled(row.id)
        } catch {
            notice = failure(error)
        }
    }
}

/// A one-to-one chat with a Lynxce friend (the same chat as in the Lynxce app), opened from the drawer.
struct FriendChatView: View {
    @Environment(\.openDrawer) private var openDrawer
    @Environment(\.scenePhase) private var scenePhase
    @State private var room: FriendRoom
    @State private var photo: PhotosPickerItem?
    @State private var viewing: ImageGallery?
    @State private var reporting: FriendPerson?
    @FocusState private var focused: Bool
    /// The emoji panel sits where the keyboard would, like the IM apps.
    @State private var emojiOpen = false
    var onProfile: () -> Void

    init(store: FriendsStore, friendId: String, onProfile: @escaping () -> Void) {
        _room = State(initialValue: FriendRoom(store: store, friendId: friendId))
        self.onProfile = onProfile
    }

    var body: some View {
        VStack(spacing: 0) {
            topBar
            messages
                .simultaneousGesture(TapGesture().onEnded { if emojiOpen { withAnimation(.snappy) { emojiOpen = false } } })
            composer
            if emojiOpen {
                EmojiPanel(
                    insert: { room.draft += $0 },
                    delete: { if !room.draft.isEmpty { room.draft.removeLast() } }
                )
                .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .onChange(of: focused) { if focused && emojiOpen { withAnimation(.snappy) { emojiOpen = false } } }
        .background(Palette.background.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
        .friendToast($room.notice)
        .task { await room.open() }
        .onDisappear { room.close() }
        .task(id: scenePhase == .active ? room.newestId : nil) {
            guard scenePhase == .active, room.newestId != nil else { return }
            await room.markRead()
        }
        .onChange(of: photo) {
            guard let item = photo else { return }
            photo = nil
            Task {
                if let data = try? await item.loadTransferable(type: Data.self) { await room.sendImage(data) }
            }
        }
        .fullScreenCover(item: $viewing) { gallery in ImageViewer(gallery: gallery) }
        .sheet(item: $reporting) { person in
            ReportSheet(store: room.store, person: person) { room.notice = L("friends.reported") }
        }
    }

    private var topBar: some View {
        ZStack {
            HStack(spacing: 2) {
                if let openDrawer { DrawerButton(action: openDrawer) }
                Spacer(minLength: 0)
                Button(action: onProfile) {
                    Image(systemName: "person.crop.circle").font(.system(size: 19)).frame(width: 44, height: 44)
                }
                .accessibilityLabel(Text("friends.profile"))
            }
            Button(action: onProfile) {
                HStack(spacing: 6) {
                    if let peer = room.peer { FriendAvatar(person: peer, size: 24) }
                    Text(verbatim: room.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                }
                .padding(.leading, 6)
                .padding(.trailing, 12)
                .frame(height: 36)
                .overlay(Capsule().stroke(Palette.hairline, lineWidth: 1))
                .frame(maxWidth: 220)
            }
            .buttonStyle(.plain)
        }
        .foregroundStyle(Palette.text)
        .padding(.horizontal, 6)
        .padding(.bottom, 2)
        .background(Palette.background)
        .zIndex(1)
    }

    @ViewBuilder
    private var messages: some View {
        if room.loading {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let failed = room.failed {
            Text(verbatim: failed).font(.subheadline).foregroundStyle(Palette.secondary)
                .multilineTextAlignment(.center).padding(32)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            ScrollViewReader { proxy in
                ScrollView {
                    // Pages are 30 messages; a plain stack measures every row, so scrolling to the end lands exactly.
                    VStack(spacing: 10) {
                        if room.hasMore {
                            Button {
                                let anchor = room.rows.first?.id
                                Task {
                                    await room.older()
                                    if let anchor { proxy.scrollTo(anchor, anchor: .top) }
                                }
                            } label: { Text("friends.older").font(.footnote) }
                            .foregroundStyle(Palette.brandText)
                        }
                        if room.rows.isEmpty {
                            Text(verbatim: L("friends.sayHello %@", room.name))
                                .font(.footnote).foregroundStyle(Palette.secondary).padding(.top, 40)
                        }
                        ForEach(Array(room.rows.enumerated()), id: \.element.id) { index, row in
                            let previous = index > 0 ? room.rows[index - 1].date : nil
                            if TimeLabel.needsSeparator(row.date, after: previous) { TimeSeparator(date: row.date) }
                            bubble(row).id(row.id)
                        }
                        Color.clear.frame(height: 4).id("bottom")
                    }
                    .padding(.horizontal, 14)
                    .padding(.top, 8)
                }
                .scrollDismissesKeyboard(.interactively)
                .defaultScrollAnchor(.bottom)
                .onChange(of: room.rows.last?.id) {
                    // After the new row is laid out.
                    DispatchQueue.main.async { proxy.scrollTo("bottom", anchor: .bottom) }
                }
            }
        }
    }

    @ViewBuilder
    private func bubble(_ row: FriendMessage) -> some View {
        let mine = room.isMine(row)
        if row.recalled {
            system(mine ? L("friends.youRecalled") : L("friends.theyRecalled %@", room.name))
        } else if row.senderKind == "system" {
            system(row.content)
        } else {
            HStack(alignment: .top, spacing: 8) {
                if mine { Spacer(minLength: 48) } else if let peer = room.peer { FriendAvatar(person: peer, size: 32) }
                VStack(alignment: mine ? .trailing : .leading, spacing: 4) {
                    ForEach(Array(row.attachments.enumerated()), id: \.offset) { _, image in
                        FriendImageView(image: image) { data in viewing = ImageGallery(images: [data], index: 0) }
                    }
                    if !row.content.isEmpty {
                        Text(verbatim: row.content)
                            .textSelection(.enabled)
                            .padding(.horizontal, 13)
                            .padding(.vertical, 9)
                            .foregroundStyle(mine ? Color.white : Palette.text)
                            .background(mine ? Palette.brand : Palette.bubble, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                    }
                    if row.pending {
                        Text("friends.sending").font(.caption2).foregroundStyle(Palette.secondary)
                    }
                }
                .opacity(row.pending ? 0.7 : 1)
                .contextMenu { menu(row, mine: mine) }
                if !mine { Spacer(minLength: 48) }
            }
        }
    }

    @ViewBuilder
    private func menu(_ row: FriendMessage, mine: Bool) -> some View {
        if !row.content.isEmpty {
            Button("common.copy", systemImage: "doc.on.doc") { UIPasteboard.general.string = row.content }
        }
        if mine && !row.pending && Date().timeIntervalSince(row.date) < FriendsAPI.recallWindow {
            Button("friends.recall", systemImage: "arrow.uturn.backward") { Task { await room.recall(row) } }
        }
        if !mine, let peer = room.peer {
            Button("friends.report", systemImage: "exclamationmark.bubble", role: .destructive) { reporting = peer }
        }
    }

    private func system(_ text: String) -> some View {
        Text(verbatim: text).font(.caption).foregroundStyle(Palette.secondary)
            .frame(maxWidth: .infinity).padding(.vertical, 2)
    }

    private var composer: some View {
        HStack(alignment: .bottom, spacing: 6) {
            PhotosPicker(selection: $photo, matching: .images) {
                Group {
                    if room.uploading { ProgressView() } else { Image(systemName: "photo").font(.title3) }
                }
                .frame(width: 44, height: 44)
            }
            .foregroundStyle(Palette.text)
            .disabled(room.chat == nil || room.uploading)
            .accessibilityLabel(Text("friends.sendImage"))
            TextField(L("friends.inputPlaceholder %@", room.name), text: $room.draft, axis: .vertical)
                .lineLimit(1...6)
                .focused($focused)
                .padding(.vertical, 10)
                .disabled(room.chat == nil)
                .accessibilityIdentifier("friendComposer")
            Button {
                Haptics.tap()
                if emojiOpen {
                    withAnimation(.snappy) { emojiOpen = false }
                    focused = true
                } else {
                    focused = false
                    withAnimation(.snappy) { emojiOpen = true }
                }
            } label: {
                Image(systemName: emojiOpen ? "keyboard" : "face.smiling").font(.title3).frame(width: 40, height: 44)
            }
            .foregroundStyle(emojiOpen ? Palette.brand : Palette.text)
            .disabled(room.chat == nil)
            .accessibilityLabel(Text(emojiOpen ? "friends.keyboard" : "friends.emoji"))
            .accessibilityIdentifier("friendEmoji")
            let empty = room.draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            Button {
                Haptics.tap()
                room.send()
            } label: {
                Image(systemName: "arrow.up").font(.callout.weight(.bold)).frame(width: 36, height: 36)
                    .background(empty ? Palette.raised : Palette.brand, in: Circle())
                    .foregroundStyle(empty ? Palette.secondary : .white)
                    .frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .disabled(empty || room.chat == nil)
            .accessibilityLabel(Text("friends.send"))
            .accessibilityIdentifier("friendSend")
        }
        .padding(.leading, 6)
        .padding(.trailing, 5)
        .padding(.vertical, 4)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: 26, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 26, style: .continuous)
                .stroke(focused ? Palette.brand.opacity(0.55) : Palette.hairline, lineWidth: focused ? 1 : 0.5)
        )
        .padding(.horizontal, 12)
        .padding(.bottom, 8)
    }
}

/// Common emoji in a grid where the keyboard would be; the button in the corner deletes back.
private struct EmojiPanel: View {
    var insert: (String) -> Void
    var delete: () -> Void

    var body: some View {
        ScrollView {
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 0), count: 8), spacing: 4) {
                ForEach(FriendsAPI.emoji, id: \.self) { emoji in
                    Button { insert(emoji) } label: {
                        Text(verbatim: emoji).font(.system(size: 28)).frame(maxWidth: .infinity, minHeight: 42)
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 8)
            .padding(.top, 8)
            .padding(.bottom, 56)
        }
        .frame(height: 260)
        .background(Palette.surface)
        .overlay(alignment: .bottomTrailing) {
            Button(action: delete) {
                Image(systemName: "delete.left").font(.title3)
                    .frame(width: 56, height: 40)
                    .background(Palette.background, in: RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .shadow(color: .black.opacity(0.08), radius: 4, y: 1)
            }
            .foregroundStyle(Palette.text)
            .padding(12)
            .accessibilityLabel(Text("friends.emojiDelete"))
        }
    }
}

/// An image in a friend message; its download address is short-lived, so a failed load says so.
private struct FriendImageView: View {
    let image: FriendImage
    var open: (Data) -> Void
    @State private var data: Data?
    @State private var failed = false

    var body: some View {
        Group {
            if let data, let picture = UIImage(data: data) {
                Image(uiImage: picture).resizable().scaledToFill()
                    .frame(width: size.width, height: size.height)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .onTapGesture { open(data) }
            } else if failed || image.url == nil {
                Text("friends.imageUnavailable").font(.caption).foregroundStyle(Palette.secondary)
                    .padding(10).background(Palette.surface, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            } else {
                RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Palette.surface)
                    .frame(width: size.width, height: size.height)
                    .overlay(ProgressView())
            }
        }
        .task(id: image.url) {
            guard data == nil, let text = image.url, let url = URL(string: text) else { return }
            if let (body, response) = try? await URLSession.shared.data(from: url),
               (response as? HTTPURLResponse)?.statusCode ?? 200 < 400, UIImage(data: body) != nil {
                data = body
            } else {
                failed = true
            }
        }
    }

    private var size: CGSize {
        let width = CGFloat(image.width ?? 0), height = CGFloat(image.height ?? 0)
        guard width > 0, height > 0 else { return CGSize(width: 200, height: 150) }
        let scale = min(220 / width, 220 / height, 1)
        return CGSize(width: max(80, width * scale), height: max(80, height * scale))
    }
}

// MARK: Profile

/// Ask someone to be my friend, with an optional note; or say where things stand.
private struct RequestBar: View {
    let store: FriendsStore
    let card: FriendPerson
    var source: String?
    var onSent: (Bool) -> Void
    var onError: (String) -> Void
    @State private var note = ""
    @State private var busy = false

    var body: some View {
        switch card.relation {
        case "self": Text("friends.self").foregroundStyle(Palette.secondary)
        case "friend": Text("friends.already").foregroundStyle(.green)
        case "pending_out": Text("friends.waiting").foregroundStyle(Palette.secondary)
        default:
            VStack(spacing: 10) {
                if card.relation != "pending_in" {
                    TextField("friends.notePlaceholder", text: $note)
                        .padding(.horizontal, 14).frame(height: 44)
                        .background(Palette.raised, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .onChange(of: note) { if note.count > 120 { note = String(note.prefix(120)) } }
                }
                Button {
                    busy = true
                    Task {
                        defer { busy = false }
                        do {
                            onSent(try await store.server.askFriend(card.userId, note: note.trimmingCharacters(in: .whitespaces), source: source))
                        } catch {
                            onError(failure(error))
                        }
                    }
                } label: {
                    Group {
                        if busy { ProgressView().tint(.white) } else {
                            Text(card.relation == "pending_in" ? "friends.acceptThem" : "friends.sendRequest")
                        }
                    }
                    .font(.headline).frame(maxWidth: .infinity).frame(height: 48)
                    .background(Palette.brand, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .foregroundStyle(.white)
                }
                .disabled(busy)
                .accessibilityIdentifier("friendRequestSend")
            }
        }
    }
}

/// Someone's card: message, remark, remove, block, report — or ask them to be my friend.
struct FriendProfileView: View {
    @Environment(\.openDrawer) private var openDrawer
    let store: FriendsStore
    let userId: String
    var onChat: () -> Void
    var onRequests: () -> Void
    @State private var card: FriendPerson?
    @State private var remark: String?
    @State private var notice: String?
    @State private var confirmRemove = false
    @State private var confirmBlock = false
    @State private var reporting = false

    private var friend: FriendPerson? { store.friend(userId) }

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                if let openDrawer { DrawerButton(action: openDrawer) }
                Spacer()
            }
            .padding(.horizontal, 6)
            if let card {
                ScrollView { content(card).padding(20).frame(maxWidth: 560) }
                    .frame(maxWidth: .infinity)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .background(Palette.background.ignoresSafeArea())
        .toolbar(.hidden, for: .navigationBar)
        .friendToast($notice)
        .task { await load() }
        .confirmationDialog(
            L("friends.removeConfirm %@", friend?.name ?? card?.displayName ?? ""), isPresented: $confirmRemove, titleVisibility: .visible
        ) {
            Button("friends.remove", role: .destructive) { run(L("friends.removed")) { try await store.server.removeFriend(userId) } }
        }
        .confirmationDialog(Text("friends.blockConfirm"), isPresented: $confirmBlock, titleVisibility: .visible) {
            Button("friends.block", role: .destructive) { run(L("friends.blockedDone")) { try await store.server.block(userId) } }
        }
        .sheet(isPresented: $reporting) {
            if let card { ReportSheet(store: store, person: card) { notice = L("friends.reported") } }
        }
    }

    private func load() async {
        do {
            card = try await store.server.friendCard(userId)
        } catch {
            notice = failure(error)
        }
    }

    private func run(_ done: String, _ action: @escaping () async throws -> Void) {
        Task {
            do {
                try await action()
                notice = done
                await store.reloadAll()
                await load()
            } catch {
                notice = failure(error)
            }
        }
    }

    @ViewBuilder
    private func content(_ card: FriendPerson) -> some View {
        let isFriend = card.relation == "friend"
        VStack(alignment: .leading, spacing: 18) {
            HStack(spacing: 14) {
                FriendAvatar(person: card, size: 64)
                VStack(alignment: .leading, spacing: 3) {
                    Text(verbatim: friend?.name ?? card.displayName).font(.title2.bold()).foregroundStyle(Palette.text)
                    if let remark = friend?.remark, !remark.isEmpty {
                        Text(verbatim: L("friends.nickname %@", card.displayName)).font(.subheadline).foregroundStyle(Palette.secondary)
                    }
                    if let source = friend?.source, ["phone", "qr", "link", "org"].contains(source) {
                        Text(LocalizedStringKey("friends.source." + source)).font(.subheadline).foregroundStyle(Palette.secondary)
                    }
                    if card.blocked == true {
                        Text("friends.blocked").font(.caption.weight(.semibold)).foregroundStyle(.red)
                    }
                }
            }
            if isFriend {
                Button(action: onChat) {
                    Label("friends.message", systemImage: "bubble.left.and.bubble.right.fill")
                        .font(.headline).frame(maxWidth: .infinity).frame(height: 48)
                        .background(Palette.brand, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .foregroundStyle(.white)
                }
                .accessibilityIdentifier("friendMessage")
                HStack(spacing: 8) {
                    TextField("friends.remarkPlaceholder", text: Binding(
                        get: { remark ?? friend?.remark ?? "" },
                        set: { remark = String($0.prefix(40)) }
                    ))
                    .padding(.horizontal, 14).frame(height: 44)
                    .background(Palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                    .accessibilityIdentifier("friendRemark")
                    Button("friends.saveRemark") {
                        let value = (remark ?? "").trimmingCharacters(in: .whitespaces)
                        run(L("friends.saved")) { try await store.server.setFriendRemark(userId, value) }
                        remark = nil
                    }
                    .buttonStyle(PillButtonStyle(filled: false))
                    .disabled(remark == nil)
                }
            } else if card.relation == "pending_in" {
                Button(action: onRequests) {
                    Text("friends.reviewRequest").font(.headline).frame(maxWidth: .infinity).frame(height: 48)
                        .background(Palette.brand, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .foregroundStyle(.white)
                }
            } else if card.blocked != true {
                RequestBar(store: store, card: card, onSent: { auto in
                    run(L(auto ? "friends.nowFriends" : "friends.sent")) {}
                }, onError: { notice = $0 })
            }
            VStack(spacing: 0) {
                if isFriend {
                    action("person.badge.minus", "friends.remove", destructive: true) { confirmRemove = true }
                    Divider().padding(.leading, 46)
                }
                if card.blocked == true {
                    action("checkmark.circle", "friends.unblock", destructive: false) {
                        run(L("friends.unblocked")) { try await store.server.unblock(userId) }
                    }
                } else {
                    action("nosign", "friends.block", destructive: true) { confirmBlock = true }
                }
                Divider().padding(.leading, 46)
                action("exclamationmark.bubble", "friends.report", destructive: true) { reporting = true }
            }
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        }
    }

    private func action(_ symbol: String, _ title: LocalizedStringKey, destructive: Bool, _ perform: @escaping () -> Void) -> some View {
        Button(action: perform) {
            HStack(spacing: 14) {
                Image(systemName: symbol).frame(width: 20)
                Text(title)
                Spacer()
            }
            .font(.subheadline.weight(.medium))
            .foregroundStyle(destructive ? Color.red : Palette.text)
            .padding(.horizontal, 14)
            .frame(height: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}

// MARK: Sheets

private struct PersonLine<Trailing: View>: View {
    let person: FriendPerson
    var subtitle: String?
    @ViewBuilder var trailing: Trailing

    var body: some View {
        HStack(spacing: 12) {
            FriendAvatar(person: person, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: person.displayName).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.text).lineLimit(1)
                if let subtitle, !subtitle.isEmpty {
                    Text(verbatim: subtitle).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 4)
            trailing
        }
    }
}

/// Add a friend by phone number or invite link, and share my own card.
struct AddFriendSheet: View {
    @Environment(\.dismiss) private var dismiss
    let store: FriendsStore
    var onProfile: (String) -> Void
    @State private var tab = 0
    @State private var phone = ""
    @State private var link = ""
    @State private var found: (card: FriendPerson?, source: String)?
    @State private var searching = false
    @State private var mine: FriendMyCard?
    @State private var notice: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Picker("", selection: $tab) {
                        Text("friends.findTab").tag(0)
                        Text("friends.myCard").tag(1)
                    }
                    .pickerStyle(.segmented)
                    if tab == 0 { find } else { myCard }
                }
                .padding(20)
            }
            .background(Palette.background.ignoresSafeArea())
            .navigationTitle("friends.add")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("common.close") { dismiss() } } }
            .friendToast($notice)
        }
        .presentationDetents([.large])
        .task(id: tab) {
            guard tab == 1, mine == nil else { return }
            do { mine = try await store.server.myFriendCard() } catch { notice = failure(error) }
        }
    }

    private func field(_ prompt: LocalizedStringKey, text: Binding<String>, button: LocalizedStringKey,
                       keyboard: UIKeyboardType, id: String, action: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            TextField(prompt, text: text)
                .keyboardType(keyboard)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.search)
                .onSubmit(action)
                .padding(.horizontal, 14).frame(height: 44)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .accessibilityIdentifier(id)
            Button(button, action: action)
                .buttonStyle(PillButtonStyle(filled: true))
                .disabled(text.wrappedValue.trimmingCharacters(in: .whitespaces).isEmpty || searching)
        }
    }

    @ViewBuilder
    private var find: some View {
        field("friends.phonePlaceholder", text: $phone, button: "friends.search", keyboard: .phonePad, id: "friendPhone") {
            search(phone: true)
        }
        field("friends.linkPlaceholder", text: $link, button: "friends.open", keyboard: .URL, id: "friendLink") {
            search(phone: false)
        }
        Text("friends.findHint").font(.footnote).foregroundStyle(Palette.secondary)
        if searching { ProgressView().frame(maxWidth: .infinity) }
        if let found {
            if let card = found.card {
                VStack(alignment: .leading, spacing: 12) {
                    PersonLine(person: card) {
                        Button("friends.profile") {
                            dismiss()
                            onProfile(card.userId)
                        }
                        .font(.subheadline.weight(.semibold))
                    }
                    RequestBar(store: store, card: card, source: found.source, onSent: { auto in
                        notice = L(auto ? "friends.nowFriends" : "friends.sent")
                        Task { await store.reloadAll() }
                        self.found = nil
                    }, onError: { notice = $0 })
                }
                .padding(14)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            } else {
                Text("friends.notFound").font(.subheadline).foregroundStyle(Palette.secondary)
                    .frame(maxWidth: .infinity).padding(.vertical, 20)
            }
        }
    }

    private func search(phone byPhone: Bool) {
        let value = (byPhone ? phone : link).trimmingCharacters(in: .whitespaces)
        guard !value.isEmpty else { return }
        found = nil
        if !byPhone && FriendsAPI.userId(inLink: value) == nil {
            notice = L("friends.badLink")
            return
        }
        searching = true
        Task {
            defer { searching = false }
            do {
                if byPhone {
                    found = (try await store.server.findFriend(phone: value), "phone")
                } else if let id = FriendsAPI.userId(inLink: value) {
                    found = (try await store.server.friendCard(id), "link")
                }
            } catch {
                notice = failure(error)
            }
        }
    }

    @ViewBuilder
    private var myCard: some View {
        if let mine {
            VStack(spacing: 16) {
                HStack(spacing: 12) {
                    LynxceAvatar(name: mine.displayName, url: mine.avatarUrl.flatMap(URL.init(string:)), size: 48, branded: false)
                    Text(verbatim: mine.displayName).font(.headline).foregroundStyle(Palette.text)
                    Spacer()
                }
                if let qr = Self.qr(mine.qrPayload) {
                    Image(uiImage: qr).interpolation(.none).resizable().scaledToFit()
                        .frame(width: 200, height: 200)
                        .padding(12)
                        .background(Color.white, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .accessibilityLabel(Text("friends.myCard"))
                }
                Text("friends.qrHint").font(.footnote).foregroundStyle(Palette.secondary).multilineTextAlignment(.center)
                Text(verbatim: mine.inviteUrl).font(.footnote.monospaced()).foregroundStyle(Palette.text)
                    .lineLimit(2).textSelection(.enabled)
                HStack(spacing: 10) {
                    Button("friends.copyLink") {
                        UIPasteboard.general.string = mine.inviteUrl
                        notice = L("friends.copied")
                    }
                    .buttonStyle(PillButtonStyle(filled: false))
                    if let url = URL(string: mine.inviteUrl) {
                        ShareLink(item: url) { Label("common.share", systemImage: "square.and.arrow.up") }
                            .buttonStyle(PillButtonStyle(filled: true))
                    }
                }
            }
            .frame(maxWidth: .infinity)
        } else {
            ProgressView().frame(maxWidth: .infinity).padding(.top, 40)
        }
    }

    static func qr(_ text: String) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(text.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let image = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: image)
    }
}

/// Friend requests I received and sent.
struct FriendRequestsSheet: View {
    @Environment(\.dismiss) private var dismiss
    let store: FriendsStore
    var onProfile: (String) -> Void
    @State private var box = "inbox"
    @State private var rows: [FriendRequestRow]?
    @State private var busy: String?
    @State private var notice: String?

    var body: some View {
        NavigationStack {
            List {
                if let rows {
                    if rows.isEmpty {
                        Text("friends.noRequests").foregroundStyle(Palette.secondary)
                            .frame(maxWidth: .infinity).listRowBackground(Color.clear)
                    }
                    ForEach(rows) { row in
                        PersonLine(person: row.peer, subtitle: row.message) { trailing(row) }
                            .contentShape(Rectangle())
                            .onTapGesture {
                                dismiss()
                                onProfile(row.peer.userId)
                            }
                    }
                } else {
                    ProgressView().frame(maxWidth: .infinity).listRowBackground(Color.clear)
                }
            }
            .safeAreaInset(edge: .top) {
                Picker("", selection: $box) {
                    Text("friends.inbox").tag("inbox")
                    Text("friends.outbox").tag("outbox")
                }
                .pickerStyle(.segmented)
                .padding(.horizontal, 20)
                .padding(.vertical, 8)
            }
            .navigationTitle("friends.requests")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("common.close") { dismiss() } } }
            .friendToast($notice)
        }
        .task(id: "\(box)-\(store.pendingRequests)") { await load() }
    }

    private func load() async {
        do { rows = try await store.server.friendRequests(box) } catch {
            rows = []
            notice = failure(error)
        }
    }

    @ViewBuilder
    private func trailing(_ row: FriendRequestRow) -> some View {
        if busy == row.id {
            ProgressView()
        } else if row.status != "pending" {
            Text(LocalizedStringKey("friends.status." + row.status)).font(.caption).foregroundStyle(Palette.secondary)
        } else if row.direction == "inbox" {
            HStack(spacing: 6) {
                Button("friends.reject") { act(row) { try await store.server.answerFriendRequest(row.id, accept: false) } }
                    .buttonStyle(PillButtonStyle(filled: false))
                Button("friends.accept") { act(row) { try await store.server.answerFriendRequest(row.id, accept: true) } }
                    .buttonStyle(PillButtonStyle(filled: true))
                    .accessibilityIdentifier("acceptRequest")
            }
        } else {
            Button("friends.withdraw") { act(row) { try await store.server.withdrawFriendRequest(row.id) } }
                .buttonStyle(PillButtonStyle(filled: false))
        }
    }

    private func act(_ row: FriendRequestRow, _ action: @escaping () async throws -> Void) {
        busy = row.id
        Task {
            defer { busy = nil }
            do {
                try await action()
                await store.reloadAll()
            } catch {
                notice = failure(error)
            }
            await load()
        }
    }
}

/// People I blocked.
struct BlockedSheet: View {
    @Environment(\.dismiss) private var dismiss
    let store: FriendsStore
    @State private var rows: [FriendPerson]?
    @State private var notice: String?

    var body: some View {
        NavigationStack {
            List {
                Section {
                    if let rows {
                        if rows.isEmpty {
                            Text("friends.noBlocked").foregroundStyle(Palette.secondary).frame(maxWidth: .infinity)
                        }
                        ForEach(rows) { person in
                            PersonLine(person: person) {
                                Button("friends.unblock") {
                                    Task {
                                        do {
                                            try await store.server.unblock(person.userId)
                                            await load()
                                            await store.refreshFriends()
                                        } catch {
                                            notice = failure(error)
                                        }
                                    }
                                }
                                .buttonStyle(PillButtonStyle(filled: false))
                            }
                        }
                    } else {
                        ProgressView().frame(maxWidth: .infinity)
                    }
                } footer: {
                    Text("friends.blockedHint")
                }
            }
            .navigationTitle("friends.blockedList")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("common.close") { dismiss() } } }
            .friendToast($notice)
        }
        .task { await load() }
    }

    private func load() async {
        do { rows = try await store.server.blockedPeople() } catch {
            rows = []
            notice = failure(error)
        }
    }
}

/// Report someone to Lynxce.
struct ReportSheet: View {
    @Environment(\.dismiss) private var dismiss
    let store: FriendsStore
    let person: FriendPerson
    var onSent: () -> Void = {}
    @State private var reason = 0
    @State private var details = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("", selection: $reason) {
                        ForEach(FriendsAPI.reasons.indices, id: \.self) { index in
                            Text(LocalizedStringKey("friends.reason.\(index)")).tag(index)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                }
                Section {
                    TextField("friends.reportDetails", text: $details, axis: .vertical)
                        .lineLimit(3...6)
                        .onChange(of: details) { if details.count > 1000 { details = String(details.prefix(1000)) } }
                }
                if let error { Section { Text(verbatim: error).foregroundStyle(.red) } }
            }
            .navigationTitle(Text(verbatim: L("friends.reportTitle %@", person.displayName)))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy { ProgressView() } else {
                        Button("friends.report", role: .destructive, action: send).tint(.red)
                    }
                }
            }
        }
    }

    private func send() {
        busy = true
        Task {
            defer { busy = false }
            do {
                try await store.server.report(person.userId, reason: FriendsAPI.reasons[reason],
                                              details: details.trimmingCharacters(in: .whitespacesAndNewlines))
                onSent()
                dismiss()
            } catch {
                self.error = failure(error)
            }
        }
    }
}
