import SwiftUI

/// Browse and install plugins from the marketplace (admin).
struct PluginMarketView: View {
    @Environment(AppModel.self) private var model
    let server: ServerBackend
    @State private var plugins: [ServerBackend.MarketPlugin]?
    @State private var error: String?
    @State private var busyId: String?

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    var body: some View {
        List {
            Section {
                Text(isChinese
                    ? "插件为 Bot 提供额外工具能力。安装后需在 Web 后台为 Agent 启用。"
                    : "Plugins add extra tool capabilities for your Bots. After installing, enable them per-agent in the web console.")
                    .font(.subheadline)
                    .foregroundStyle(Palette.secondary)
                    .listRowBackground(Color.clear)
            }
            if let error {
                Section { Text(error).foregroundStyle(.red) }
            }
            if let plugins {
                if plugins.isEmpty {
                    Section {
                        Text(isChinese ? "插件市场暂无可用插件。" : "No plugins available.")
                            .foregroundStyle(Palette.secondary)
                    }
                } else {
                    Section {
                        ForEach(plugins) { plugin in
                            pluginRow(plugin)
                        }
                    }
                }
            } else {
                Section { ProgressView().frame(maxWidth: .infinity) }
            }
        }
        .navigationTitle(isChinese ? "插件市场" : "Plugin Market")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
        .refreshable { await load() }
    }

    private func pluginRow(_ plugin: ServerBackend.MarketPlugin) -> some View {
        HStack(spacing: 12) {
            AsyncImage(url: URL(string: plugin.iconURL ?? "")) { image in
                image.resizable().scaledToFit()
            } placeholder: {
                Image(systemName: "puzzlepiece.extension")
                    .font(.system(size: 15, weight: .semibold))
                    .foregroundStyle(Palette.secondary)
            }
            .frame(width: 32, height: 32)
            VStack(alignment: .leading, spacing: 2) {
                Text(plugin.name).font(.body.weight(.semibold)).foregroundStyle(Palette.text)
                if !plugin.summary.isEmpty {
                    Text(plugin.summary).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
                Text("v\(plugin.version) · \(plugin.kind)")
                    .font(.caption2).foregroundStyle(Palette.secondary)
            }
            Spacer(minLength: 8)
            if busyId == plugin.id {
                ProgressView()
            } else if plugin.installed {
                Text(isChinese ? "已安装" : "Installed")
                    .font(.footnote.weight(.semibold))
                    .foregroundStyle(.green)
            } else {
                Button(isChinese ? "安装" : "Install") { install(plugin) }
                    .font(.footnote.weight(.semibold))
                    .buttonStyle(.borderedProminent)
                    .tint(Palette.brand)
            }
        }
        .padding(.vertical, 2)
    }

    private func load() async {
        error = nil
        do {
            plugins = try await server.marketPlugins()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func install(_ plugin: ServerBackend.MarketPlugin) {
        guard busyId == nil else { return }
        busyId = plugin.id
        Task {
            defer { busyId = nil }
            do {
                try await server.installMarketPlugin(plugin)
                Haptics.success()
                await load()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
