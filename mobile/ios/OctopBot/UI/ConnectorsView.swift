import SwiftUI

/// Settings → Connections (server mode): the account's third-party connectors, the same ones the
/// web app manages under Connectors. Those on in chats are offered to every Bot.
struct ConnectorsView: View {
    let server: ServerBackend
    @Environment(\.openURL) private var openURL
    @State private var catalog: [ConnectorCatalogEntry]?
    @State private var connected: [ConnectorInstance]?
    @State private var error: String?
    @State private var adding: String?
    @State private var addTask: Task<Void, Never>?
    @State private var form: ConnectorCatalogEntry?
    @State private var detail: ConnectorInstance?

    var body: some View {
        List {
            if let error {
                Section {
                    HStack(spacing: 12) {
                        Text(verbatim: error).font(.footnote).foregroundStyle(.red)
                        Spacer(minLength: 8)
                        Button("common.retry") { Task { await load() } }
                            .font(.footnote.weight(.semibold))
                    }
                }
            }
            if let catalog, let connected {
                Section {
                    if connected.isEmpty {
                        Text("connectors.none").font(.subheadline).foregroundStyle(Palette.secondary)
                    }
                    ForEach(connected) { instance in
                        Button { detail = instance } label: { connectedRow(instance) }
                            .foregroundStyle(Palette.text)
                            .accessibilityIdentifier("connector-\(instance.kind)")
                    }
                } header: {
                    Text("connectors.connected")
                } footer: {
                    Text("connectors.footer")
                }
                let groups = ConnectorCatalogEntry.addable(catalog, connected: connected)
                ForEach(Array(groups.enumerated()), id: \.element.0) { index, group in
                    Section {
                        ForEach(group.1) { entry in
                            Button { add(entry) } label: { addRow(entry) }
                                .foregroundStyle(Palette.text)
                                .disabled(adding != nil)
                                .accessibilityIdentifier("add-\(entry.kind)")
                        }
                    } header: {
                        VStack(alignment: .leading, spacing: 6) {
                            if index == 0 {
                                Text("connectors.add").font(.headline).foregroundStyle(Palette.text).textCase(nil)
                            }
                            Text(verbatim: Self.categoryTitle(group.0))
                        }
                    }
                }
            } else if error == nil {
                Section { ProgressView().frame(maxWidth: .infinity) }
            }
        }
        .navigationTitle("connectors.title")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
        .onDisappear { addTask?.cancel() }
        .sheet(item: $form) { entry in
            if case .form(let fields) = entry.setup {
                ConnectorFormSheet(entry: entry, fields: fields, reconnecting: false) { credentials in
                    try await server.addConnector(entry, credentials: credentials)
                    await load()
                }
            }
        }
        .sheet(item: $detail) { instance in
            ConnectorDetailSheet(server: server, instance: instance, entry: entry(instance.kind)) { connected = $0 }
        }
    }

    private func entry(_ kind: String) -> ConnectorCatalogEntry? { catalog?.first { $0.kind == kind } }

    private func connectedRow(_ instance: ConnectorInstance) -> some View {
        HStack(spacing: 12) {
            ConnectorBadge(kind: instance.kind, name: instance.displayName, color: entry(instance.kind)?.color)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: instance.displayName).lineLimit(1)
                ConnectorStateLabel(state: instance.state)
            }
            Spacer(minLength: 8)
            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(Palette.secondary)
        }
    }

    private func addRow(_ entry: ConnectorCatalogEntry) -> some View {
        HStack(spacing: 12) {
            ConnectorBadge(kind: entry.kind, name: entry.name, color: entry.color)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: entry.name).lineLimit(1)
                if !entry.description.isEmpty {
                    Text(verbatim: entry.description).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 8)
            if adding == entry.kind {
                ProgressView()
            } else if entry.setup == .web {
                HStack(spacing: 3) {
                    Text("connectors.setupOnWeb")
                    Image(systemName: "arrow.up.right")
                }
                .font(.caption.weight(.medium))
                .foregroundStyle(Palette.secondary)
            } else {
                Image(systemName: "plus.circle").foregroundStyle(Palette.secondary)
            }
        }
    }

    static func categoryTitle(_ category: String) -> String {
        let key = "connectors.category.\(category)"
        let title = L(key)
        return title == key ? category.replacingOccurrences(of: "_", with: " ").capitalized : title
    }

    private func add(_ entry: ConnectorCatalogEntry) {
        error = nil
        switch entry.setup {
        case .web:
            openURL(entry.guideURL.flatMap(URL.init(string:)) ?? server.connectorsPage)
        case .form:
            form = entry
        case .oauth:
            adding = entry.kind
            addTask = Task {
                defer { adding = nil }
                do {
                    let credentials = try await ConnectorOAuth().credentials(server, kind: entry.kind)
                    try await server.addConnector(entry, credentials: credentials)
                    Haptics.success()
                    await load()
                } catch is CancellationError {
                } catch {
                    Haptics.error()
                    self.error = error.localizedDescription
                }
            }
        }
    }

    private func load() async {
        do {
            async let entries = server.connectorCatalog()
            async let instances = server.connectorInstances()
            (catalog, connected) = (try await entries, try await instances)
            error = nil
        } catch is CancellationError {
        } catch {
            self.error = error.localizedDescription
        }
    }
}

/// "Available in chats", "Off in chats" or, in the warning colour, "Needs attention".
struct ConnectorStateLabel: View {
    var state: ConnectorInstance.State

    var body: some View {
        switch state {
        case .on: Text("connectors.state.on").font(.caption).foregroundStyle(Palette.secondary)
        case .off: Text("connectors.state.off").font(.caption).foregroundStyle(Palette.secondary)
        case .attention: Text("connectors.state.attention").font(.caption).foregroundStyle(.orange)
        }
    }
}

/// The connector's logo (`connector-<kind>.png`, synced from the web app by `mobile/scripts/sync-assets.sh`),
/// or the name's first character on a rounded square in the catalog colour when there is none.
struct ConnectorBadge: View {
    var kind: String
    var name: String
    var color: String?
    var size: CGFloat = 32

    static func logo(_ kind: String) -> UIImage? {
        UIImage(named: "connector-\(kind)")
            ?? UIImage(named: "connector-\(kind.lowercased().replacingOccurrences(of: "_", with: "-"))")
    }

    var body: some View {
        Group {
            if let logo = Self.logo(kind) {
                Image(uiImage: logo)
                    .resizable()
                    .scaledToFit()
                    .frame(width: size, height: size)
                    .clipShape(RoundedRectangle(cornerRadius: size * 0.25, style: .continuous))
            } else {
                Text(verbatim: name.first.map { String($0).uppercased() } ?? "?")
                    .font(.system(size: size * 0.45, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: size, height: size)
                    .background((color.flatMap(Color.init(hex:)) ?? .gray).gradient, in: RoundedRectangle(cornerRadius: size * 0.25, style: .continuous))
            }
        }
        .accessibilityHidden(true)
    }
}

/// One connected account: on or off in chats, a test, a fresh sign-in, or disconnecting it.
struct ConnectorDetailSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    let server: ServerBackend
    @State var instance: ConnectorInstance
    let entry: ConnectorCatalogEntry?
    /// The refreshed list after a change.
    var onChange: ([ConnectorInstance]) -> Void

    @State private var busy = false
    @State private var testing = false
    @State private var tested: (ok: Bool, text: String)?
    @State private var error: String?
    @State private var confirmRemove = false
    @State private var reconnectForm = false
    @State private var task: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    HStack(spacing: 14) {
                        ConnectorBadge(kind: instance.kind, name: instance.displayName, color: entry?.color, size: 44)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(verbatim: instance.displayName).font(.headline).lineLimit(1)
                            ConnectorStateLabel(state: instance.state)
                        }
                    }
                    .padding(.vertical, 4)
                }

                Section {
                    Toggle("connectors.useInChats", isOn: Binding(get: { instance.defaultOpen }, set: setInChats))
                        .tint(.green)
                        .disabled(busy)
                        .accessibilityIdentifier("useInChats")
                } footer: {
                    Text("connectors.useInChats.footer")
                }

                Section {
                    Button(action: test) {
                        LabeledContent {
                            if testing { ProgressView() }
                        } label: { Text("connectors.test") }
                    }
                    .disabled(busy || testing)
                    if let tested {
                        Label {
                            Text(verbatim: tested.text)
                        } icon: {
                            Image(systemName: tested.ok ? "checkmark.circle.fill" : "exclamationmark.circle.fill")
                        }
                        .font(.subheadline)
                        .foregroundStyle(tested.ok ? .green : .red)
                    }
                    if let entry {
                        Button { reconnect(entry) } label: {
                            LabeledContent {
                                if busy && task != nil {
                                    ProgressView()
                                } else if entry.setup == .web {
                                    Image(systemName: "arrow.up.right").font(.footnote.weight(.semibold))
                                }
                            } label: { Text("connectors.reconnect") }
                        }
                        .disabled(busy || testing)
                    }
                }
                .foregroundStyle(Palette.text)

                if let error {
                    Section {
                        Label {
                            Text(verbatim: error)
                        } icon: {
                            Image(systemName: "exclamationmark.circle.fill")
                        }
                        .font(.subheadline)
                        .foregroundStyle(.red)
                    }
                }

                Section {
                    Button("connectors.disconnect", role: .destructive) { confirmRemove = true }
                        .frame(maxWidth: .infinity)
                        .disabled(busy)
                }
            }
            .navigationTitle(instance.displayName)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("common.done") { dismiss() } } }
            .confirmationDialog(L("connectors.disconnect.confirm %@", instance.displayName), isPresented: $confirmRemove, titleVisibility: .visible) {
                Button("connectors.disconnect", role: .destructive, action: remove)
            } message: {
                Text("connectors.disconnect.message")
            }
            .sheet(isPresented: $reconnectForm) {
                if let entry, case .form(let fields) = entry.setup {
                    ConnectorFormSheet(entry: entry, fields: fields, reconnecting: true) { credentials in
                        try await server.reconnectConnector(instance.id, credentials: credentials)
                        tested = nil
                        await refresh()
                    }
                }
            }
        }
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(busy)
        .onDisappear { task?.cancel() }
    }

    private func setInChats(_ on: Bool) {
        let before = instance.defaultOpen
        instance.defaultOpen = on
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                try await server.setConnectorInChats(instance.id, on)
                Haptics.tap()
                await refresh()
            } catch {
                instance.defaultOpen = before
                self.error = error.localizedDescription
            }
        }
    }

    private func test() {
        testing = true
        tested = nil
        error = nil
        Task {
            defer { testing = false }
            do {
                if let failure = try await server.testConnector(instance.id) {
                    Haptics.error()
                    tested = (false, failure)
                } else {
                    Haptics.success()
                    tested = (true, L("connectors.test.ok"))
                }
            } catch {
                tested = (false, error.localizedDescription)
            }
        }
    }

    private func reconnect(_ entry: ConnectorCatalogEntry) {
        error = nil
        switch entry.setup {
        case .web:
            openURL(entry.guideURL.flatMap(URL.init(string:)) ?? server.connectorsPage)
        case .form:
            reconnectForm = true
        case .oauth:
            busy = true
            task = Task {
                defer { busy = false; task = nil }
                do {
                    let credentials = try await ConnectorOAuth().credentials(server, kind: entry.kind)
                    try await server.reconnectConnector(instance.id, credentials: credentials)
                    Haptics.success()
                    tested = nil
                    await refresh()
                } catch is CancellationError {
                } catch {
                    Haptics.error()
                    self.error = error.localizedDescription
                }
            }
        }
    }

    private func remove() {
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                try await server.removeConnector(instance.id)
                Haptics.success()
                if let list = try? await server.connectorInstances() { onChange(list) }
                dismiss()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func refresh() async {
        guard let list = try? await server.connectorInstances() else { return }
        if let fresh = list.first(where: { $0.id == instance.id }) { instance = fresh }
        onChange(list)
    }
}

/// Add or reconnect a connector with its keys: the provider's hint, a "How to get it" link, one
/// field per credential.
struct ConnectorFormSheet: View {
    @Environment(\.dismiss) private var dismiss
    let entry: ConnectorCatalogEntry
    let fields: [ConnectorField]
    var reconnecting: Bool
    var save: ([String: Any]) async throws -> Void

    @State private var values: [String: String] = [:]
    @State private var busy = false
    @State private var error: String?
    @FocusState private var focused: String?

    private var canSave: Bool { ConnectorCredentials.isComplete(fields, values: values) }

    var body: some View {
        NavigationStack {
            Form {
                if entry.authHint != nil || entry.guideURL != nil {
                    Section {
                        if let hint = entry.authHint {
                            Text(verbatim: hint).font(.subheadline).foregroundStyle(Palette.secondary)
                        }
                        if let guide = entry.guideURL.flatMap(URL.init(string:)) {
                            Link(destination: guide) {
                                Label("connectors.howTo", systemImage: "arrow.up.right").labelStyle(.titleAndIcon)
                            }
                            .font(.subheadline.weight(.semibold))
                        }
                    }
                }
                ForEach(fields) { field in
                    Section {
                        input(field)
                    } header: {
                        Text(verbatim: field.label)
                    } footer: {
                        if let help = field.help { Text(verbatim: help) }
                    }
                }
                if let error {
                    Section {
                        Label {
                            Text(verbatim: error)
                        } icon: {
                            Image(systemName: "exclamationmark.circle.fill")
                        }
                        .font(.subheadline)
                        .foregroundStyle(.red)
                        .accessibilityIdentifier("connectorError")
                    }
                }
            }
            .navigationTitle(entry.name)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button(reconnecting ? "connectors.reconnect" : "connectors.connect", action: submit)
                            .fontWeight(.semibold)
                            .disabled(!canSave)
                            .accessibilityIdentifier("saveConnector")
                    }
                }
            }
            .onAppear { focused = fields.first?.key }
        }
        .presentationDragIndicator(.visible)
        .interactiveDismissDisabled(busy)
    }

    @ViewBuilder
    private func input(_ field: ConnectorField) -> some View {
        let text = Binding(get: { values[field.key] ?? "" }, set: { values[field.key] = $0; error = nil })
        let prompt = field.placeholder ?? (field.required ? nil : L("connectors.optional"))
        Group {
            if field.kind == .secret {
                SecureField(text: text, prompt: prompt.map { Text(verbatim: $0) }) { Text(verbatim: field.label) }
                    // Not a sign-in password: keep iOS from offering to save it to Passwords.
                    .textContentType(.oneTimeCode)
            } else {
                TextField(text: text, prompt: prompt.map { Text(verbatim: $0) }) { Text(verbatim: field.label) }
                    .keyboardType(field.kind == .url ? .URL : field.kind == .email ? .emailAddress : .default)
                    .textContentType(field.kind == .email ? .emailAddress : nil)
            }
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .focused($focused, equals: field.key)
        .submitLabel(.done)
        .onSubmit(submit)
        .accessibilityIdentifier("field-\(field.key)")
    }

    private func submit() {
        guard !busy, canSave else { return }
        busy = true
        error = nil
        focused = nil
        let credentials = ConnectorCredentials.build(fields, values: values)
        Task {
            defer { busy = false }
            do {
                try await save(credentials)
                // Empty the secure fields before the sheet leaves, or iOS offers to save them as passwords.
                values = [:]
                Haptics.success()
                dismiss()
            } catch {
                Haptics.error()
                self.error = error.localizedDescription
            }
        }
    }
}
