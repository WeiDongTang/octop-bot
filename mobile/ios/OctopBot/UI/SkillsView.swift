import SwiftUI

/// Manage an agent's skills: enable/disable/delete installed skills, and install new ones
/// from SkillHub.
struct SkillsView: View {
    @Environment(AppModel.self) private var model
    let server: ServerBackend
    let bot: BotProfile
    @State private var skills: [ServerBackend.AgentSkill]?
    @State private var hub: [ServerBackend.HubSkill]?
    @State private var error: String?
    @State private var busySlug: String?
    @State private var searchQuery = ""

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    var body: some View {
        List {
            Section {
                Text(isChinese
                    ? "技能是 Bot 可调用的能力（搜索、工具、集成等）。可启用、禁用或从技能商店安装新技能。"
                    : "Skills are capabilities your Bot can call (search, tools, integrations). Enable, disable, or install new ones from the hub.")
                    .font(.subheadline)
                    .foregroundStyle(Palette.secondary)
                    .listRowBackground(Color.clear)
            }
            if let error {
                Section { Text(error).foregroundStyle(.red) }
            }

            if let skills {
                Section(isChinese ? "已安装技能" : "Installed skills") {
                    if skills.isEmpty {
                        Text(isChinese ? "暂无技能" : "No skills").foregroundStyle(Palette.secondary)
                    } else {
                        ForEach(skills) { skill in
                            skillRow(skill)
                        }
                    }
                }
            } else {
                Section { ProgressView().frame(maxWidth: .infinity) }
            }

            if let hub {
                Section(isChinese ? "技能商店" : "Skill Hub") {
                    ForEach(hub) { item in
                        hubRow(item)
                    }
                }
            }
        }
        .navigationTitle(isChinese ? "技能" : "Skills")
        .navigationBarTitleDisplayMode(.inline)
        .searchable(text: $searchQuery, placement: .navigationBarDrawer(displayMode: .always), prompt: isChinese ? "搜索技能" : "Search skills")
        .onChange(of: searchQuery) { runSearch() }
        .task { await load() }
        .refreshable { await load() }
    }

    private func skillRow(_ skill: ServerBackend.AgentSkill) -> some View {
        HStack(spacing: 12) {
            Text(skill.emoji ?? "🧩").font(.title3)
            VStack(alignment: .leading, spacing: 2) {
                Text(skill.name).font(.body.weight(.semibold)).foregroundStyle(Palette.text)
                if !skill.summary.isEmpty {
                    Text(skill.summary).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 8)
            if busySlug == skill.slug {
                ProgressView()
            } else {
                Toggle("", isOn: Binding(get: { skill.enabled }, set: { _ in toggle(skill) }))
                    .labelsHidden()
                    .tint(.green)
                Button {
                    remove(skill)
                } label: {
                    Image(systemName: "trash").foregroundStyle(.red)
                }
                .buttonStyle(.borderless)
            }
        }
        .padding(.vertical, 2)
    }

    private func hubRow(_ item: ServerBackend.HubSkill) -> some View {
        HStack(spacing: 12) {
            AsyncImage(url: URL(string: item.iconURL ?? "")) { image in
                image.resizable().scaledToFit()
            } placeholder: {
                Text("🧩").font(.title3)
            }
            .frame(width: 32, height: 32)
            VStack(alignment: .leading, spacing: 2) {
                Text(item.name).font(.body.weight(.semibold)).foregroundStyle(Palette.text)
                if !item.summary.isEmpty {
                    Text(item.summary).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
                if item.downloads > 0 {
                    Text("\(GitHubStars.format(item.downloads)) downloads")
                        .font(.caption2).foregroundStyle(Palette.secondary)
                }
            }
            Spacer(minLength: 8)
            if busySlug == item.slug {
                ProgressView()
            } else {
                Button(isChinese ? "安装" : "Install") { install(item) }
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
            async let s = server.agentSkills(bot)
            async let h = server.hubSkills()
            skills = try await s
            if searchQuery.trimmingCharacters(in: .whitespaces).isEmpty {
                hub = try await h
            }
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func runSearch() {
        let q = searchQuery.trimmingCharacters(in: .whitespaces)
        guard !q.isEmpty else {
            Task { await load() }
            return
        }
        Task {
            do {
                hub = try await server.searchHubSkills(q)
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func toggle(_ skill: ServerBackend.AgentSkill) {
        guard busySlug == nil else { return }
        busySlug = skill.slug
        Task {
            defer { busySlug = nil }
            do {
                try await server.setSkill(skill, enabled: !skill.enabled, bot: bot)
                await load()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func remove(_ skill: ServerBackend.AgentSkill) {
        guard busySlug == nil else { return }
        busySlug = skill.slug
        Task {
            defer { busySlug = nil }
            do {
                try await server.deleteSkill(skill, bot: bot)
                await load()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private func install(_ item: ServerBackend.HubSkill) {
        guard busySlug == nil else { return }
        busySlug = item.slug
        Task {
            defer { busySlug = nil }
            do {
                try await server.installHubSkill(item, bot: bot)
                Haptics.success()
                await load()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
