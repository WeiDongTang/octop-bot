import SwiftUI

/// First screen: sign in to a self-hosted Octop server. The server address (with an http/https
/// choice), username and password are all on one page; recent servers are offered for one-tap login.
struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.colorScheme) private var scheme
    @FocusState private var focus: Field?

    @State private var schemeChoice = "https"
    @State private var address = ""
    @State private var username = ""
    @State private var password = ""
    @State private var busy = false
    @State private var busyText: String?
    @State private var error: String?
    @State private var history: [SavedServer] = SavedServer.load()

    enum Field { case address, username, password }

    private var ready: Bool {
        !address.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !username.trimmingCharacters(in: .whitespaces).isEmpty
            && !password.isEmpty
    }

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                hero
                serverForm
                    .padding(.top, 20)
            }
            .padding(.horizontal, 22)
            .padding(.bottom, 24)
            .frame(maxWidth: 480)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .scrollBounceBehavior(.basedOnSize)
        .background(Palette.background.ignoresSafeArea())
        .onAppear {
            // Restore the most recent server so returning users just type the password.
            if address.isEmpty, let last = history.first {
                schemeChoice = last.scheme
                address = last.host
                username = last.username
            }
        }
    }

    /// The octopus art and the "Octop" wordmark.
    private var hero: some View {
        VStack(spacing: 6) {
            ZStack {
                Image("LaunchArt")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 150, height: 150)
                if !reduceMotion {
                    HeroVideo(name: scheme == .dark ? "hero-dark" : "hero-light")
                        .frame(width: 190, height: 190)
                }
            }
            .frame(width: 190, height: 190)
            .mask(
                RadialGradient(
                    gradient: Gradient(stops: [.init(color: .black, location: 0), .init(color: .black, location: 0.74), .init(color: .clear, location: 1)]),
                    center: .center, startRadius: 0, endRadius: 95
                )
            )
            .frame(height: 168)
            .scaleEffect(busy ? 1.04 : 1)
            .animation(.snappy, value: busy)
            .accessibilityHidden(true)
            Text(verbatim: "Octop")
                .font(.system(size: 36, weight: .bold, design: .rounded))
                .foregroundStyle(Palette.text)
            Text(isChinese
                ? "自托管的多智能体 AI 平台"
                : "A self-hosted platform for many agents")
                .font(.callout)
                .foregroundStyle(Palette.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.top, 4)
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
    }

    /// The sign-in form: server address (protocol + host), username and password, plus history.
    private var serverForm: some View {
        VStack(alignment: .leading, spacing: 14) {
            if !history.isEmpty {
                historyPicker
            }

            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    protocolMenu
                    TextField(isChinese ? "服务器地址" : "Server address", text: $address)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focus, equals: .address)
                        .submitLabel(.next)
                        .onSubmit { focus = .username }
                        .accessibilityIdentifier("serverAddress")
                }
                .signInFieldStyle(focused: focus == .address)

                TextField(isChinese ? "用户名" : "Username", text: $username)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($focus, equals: .username)
                    .submitLabel(.next)
                    .onSubmit { focus = .password }
                    .signInFieldStyle(focused: focus == .username)

                SecureField(isChinese ? "密码" : "Password", text: $password)
                    .textContentType(.password)
                    .focused($focus, equals: .password)
                    .submitLabel(.go)
                    .onSubmit(signIn)
                    .signInFieldStyle(focused: focus == .password)
                    .accessibilityIdentifier("serverPassword")
            }

            if let error {
                Text(error)
                    .font(.footnote)
                    .foregroundStyle(.red)
            }

            Button(action: signIn) {
                HStack(spacing: 8) {
                    if busy { ProgressView().tint(.white) }
                    Text(isChinese ? "登录" : "Sign in").font(.headline)
                }
                .frame(maxWidth: .infinity)
                .frame(height: 54)
                .background(
                    LinearGradient(colors: [Palette.brandButtonTop, Palette.brandButtonBottom], startPoint: .top, endPoint: .bottom),
                    in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(.white.opacity(0.16), lineWidth: 1)
                        .blendMode(.plusLighter)
                )
                .foregroundStyle(.white)
                .shadow(color: Palette.brand.opacity(0.35), radius: 14, y: 8)
            }
            .buttonStyle(PressDown())
            .disabled(busy || !ready)
            .accessibilityIdentifier("signIn")

            if let busyText {
                HStack(spacing: 6) {
                    ProgressView().controlSize(.small)
                    Text(busyText)
                        .font(.footnote)
                        .foregroundStyle(Palette.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.top, 2)
            }
        }
    }

    /// http / https choice, defaulting to https.
    private var protocolMenu: some View {
        Menu {
            Button("https://") { schemeChoice = "https" }
            Button("http://") { schemeChoice = "http" }
        } label: {
            HStack(spacing: 3) {
                Text(verbatim: schemeChoice)
                Image(systemName: "chevron.up.chevron.down").font(.caption2)
            }
            .font(.subheadline.weight(.semibold))
            .foregroundStyle(Palette.brandText)
            .padding(.horizontal, 10)
            .frame(minHeight: 34)
            .background(Palette.raised, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
        .accessibilityIdentifier("schemePicker")
    }

    /// Recently used servers: tap to prefill address + username.
    private var historyPicker: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(isChinese ? "最近登录" : "Recent")
                .font(.caption.weight(.semibold))
                .foregroundStyle(Palette.secondary)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(history) { item in
                        Button {
                            schemeChoice = item.scheme
                            address = item.host
                            username = item.username
                            password = ""
                            error = nil
                            focus = .password
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: item.username).font(.subheadline.weight(.semibold)).foregroundStyle(Palette.text)
                                Text(verbatim: "\(item.scheme)://\(item.host)").font(.caption).foregroundStyle(Palette.secondary).lineLimit(1)
                            }
                            .padding(.horizontal, 12)
                            .padding(.vertical, 8)
                            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                        }
                        .buttonStyle(.plain)
                    }
                    Button {
                        removeAllHistory()
                    } label: {
                        Image(systemName: "trash")
                            .font(.footnote)
                            .foregroundStyle(Palette.secondary)
                            .padding(10)
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func signIn() {
        guard !busy, ready else { return }
        busy = true
        busyText = isChinese ? "正在连接服务器…" : "Connecting to server…"
        error = nil
        Task {
            defer { busy = false; busyText = nil }
            do {
                let host = address.trimmingCharacters(in: .whitespacesAndNewlines)
                let urlText = "\(schemeChoice)://\(host)"
                guard let url = ServerBackend.normalize(urlText) else {
                    error = isChinese ? "服务器地址无效" : "Invalid server address"
                    return
                }
                try await ServerBackend.probe(url)
                busyText = isChinese ? "正在登录…" : "Signing in…"
                let backend = try await ServerBackend.signIn(
                    url, username: username.trimmingCharacters(in: .whitespaces), password: password
                )
                // Remember this server for next time (most recent first, no password stored).
                history = SavedServer.record(history, scheme: schemeChoice, host: host, username: username.trimmingCharacters(in: .whitespaces))
                password = ""
                await model.use(backend)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func removeAllHistory() {
        history = []
        SavedServer.save([])
    }
}

/// A recently signed-in server. Only the address and username are kept — never the password.
struct SavedServer: Codable, Identifiable, Equatable {
    var scheme: String
    var host: String
    var username: String
    var id: String { "\(scheme)://\(host)|\(username)" }

    private static let key = "server.history"

    static func load() -> [SavedServer] {
        guard let data = UserDefaults.standard.data(forKey: key),
              let list = try? JSONDecoder().decode([SavedServer].self, from: data) else { return [] }
        return list
    }

    static func save(_ list: [SavedServer]) {
        guard let data = try? JSONEncoder().encode(list) else { return }
        UserDefaults.standard.set(data, forKey: key)
    }

    /// Put `item` first, dedupe by identity, and keep at most 5 entries.
    static func record(_ current: [SavedServer], scheme: String, host: String, username: String) -> [SavedServer] {
        let item = SavedServer(scheme: scheme, host: host, username: username)
        var next = [item] + current.filter { $0.id != item.id }
        if next.count > 5 { next = Array(next.prefix(5)) }
        save(next)
        return next
    }
}

/// The primary button sinks a little while pressed.
struct PressDown: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.98 : 1)
            .brightness(configuration.isPressed ? -0.04 : 0)
            .animation(.snappy(duration: 0.15), value: configuration.isPressed)
    }
}

extension View {
    /// The sign-in page's fields: filled, with a rose ring while focused.
    func signInFieldStyle(focused: Bool) -> some View {
        padding(.horizontal, 14)
            .frame(minHeight: 52)
            .background(Palette.surface, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(focused ? Palette.brand : .clear, lineWidth: 1.5)
            )
            .background(
                RoundedRectangle(cornerRadius: 19, style: .continuous)
                    .stroke(Palette.brand.opacity(focused ? 0.18 : 0), lineWidth: 6)
            )
            .animation(.snappy(duration: 0.15), value: focused)
    }
}
