import SwiftUI

/// Browse the server's expert templates (`GET /api/experts`) and create an agent from one.
struct ExpertsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let server: ServerBackend
    @State private var templates: [ServerBackend.ExpertTemplate]?
    @State private var error: String?
    @State private var creatingId: String?
    @State private var createError: String?

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    var body: some View {
        List {
            Section {
                Text(isChinese
                    ? "从服务器上已安装的专家模板创建一个新的 Bot。每个模板自带角色设定与欢迎语。"
                    : "Create a new Bot from one of the expert templates installed on the server. Each template ships with its own persona and welcome message.")
                    .font(.subheadline)
                    .foregroundStyle(Palette.secondary)
                    .listRowBackground(Color.clear)
            }
            if let error {
                Section { Text(error).foregroundStyle(.red) }
            }
            if let templates {
                if templates.isEmpty {
                    Section {
                        Text(isChinese ? "服务器上没有可用的专家模板。" : "No expert templates are available on the server.")
                            .foregroundStyle(Palette.secondary)
                    }
                } else {
                    Section {
                        ForEach(templates) { template in
                            templateRow(template)
                        }
                    }
                }
            } else {
                Section { ProgressView().frame(maxWidth: .infinity) }
            }
            if let createError {
                Section { Text(createError).foregroundStyle(.red) }
            }
        }
        .navigationTitle(isChinese ? "专家模板" : "Expert Templates")
        .navigationBarTitleDisplayMode(.inline)
        .task { await load() }
    }

    private func templateRow(_ template: ServerBackend.ExpertTemplate) -> some View {
        HStack(spacing: 12) {
            Image(systemName: template.iconName ?? "person.crop.square")
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 32, height: 32)
                .background(colorFor(template.color), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            VStack(alignment: .leading, spacing: 3) {
                Text(template.name).font(.body.weight(.semibold)).foregroundStyle(Palette.text)
                if !template.summary.isEmpty {
                    Text(template.summary).font(.caption).foregroundStyle(Palette.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 8)
            if creatingId == template.id {
                ProgressView()
            } else {
                Button(isChinese ? "创建" : "Create") { create(template) }
                    .font(.footnote.weight(.semibold))
                    .buttonStyle(.borderedProminent)
                    .tint(Palette.brand)
            }
        }
        .padding(.vertical, 2)
    }

    private func colorFor(_ hex: String?) -> Color {
        guard let hex, hex.hasPrefix("#"), hex.count == 7 else { return Palette.brand }
        let chars = Array(hex)
        func byte(_ i: Int) -> Double {
            let hi = chars[i + 1], lo = chars[i + 2]
            let value = UInt64(String(hi) + String(lo), radix: 16) ?? 0
            return Double(value) / 255
        }
        return Color(red: byte(1), green: byte(3), blue: byte(5))
    }

    private func load() async {
        error = nil
        do {
            templates = try await server.expertTemplates()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func create(_ template: ServerBackend.ExpertTemplate) {
        guard creatingId == nil else { return }
        creatingId = template.id
        createError = nil
        Task {
            defer { creatingId = nil }
            do {
                let id = try await server.createAgentFromExpert(template.id, name: template.name)
                Haptics.success()
                await model.refresh()
                model.lastBotId = id
                dismiss()
            } catch {
                createError = error.localizedDescription
            }
        }
    }
}
