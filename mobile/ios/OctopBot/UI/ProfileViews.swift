import SwiftUI

/// Edit the signed-in user's display name (PATCH /api/auth/me).
struct ProfileEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var name = ""
    @State private var busy = false
    @State private var error: String?

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField(isChinese ? "昵称" : "Display name", text: $name)
                        .textInputAutocapitalization(.never)
                } footer: {
                    Text(isChinese ? "显示在对话与通讯录中的名称。" : "The name shown in chats and the directory.")
                }
                if let error {
                    Section { Text(error).foregroundStyle(.red) }
                }
            }
            .navigationTitle(isChinese ? "修改昵称" : "Display Name")
            .navigationBarTitleDisplayMode(.inline)
            .onAppear { name = model.accountName }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button("common.save") { save() }
                            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
            }
        }
    }

    private func save() {
        guard let server = model.server else { return }
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                try await server.updateProfile(displayName: name.trimmingCharacters(in: .whitespaces))
                Haptics.success()
                await model.refresh()
                dismiss()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}

/// Change the signed-in user's password (POST /api/auth/change-password).
struct ChangePasswordView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var oldPassword = ""
    @State private var newPassword = ""
    @State private var confirm = ""
    @State private var busy = false
    @State private var error: String?

    private var isChinese: Bool { Preferences.shared.language.isChinese }

    private var ready: Bool {
        !oldPassword.isEmpty && newPassword.count >= 8 && newPassword == confirm
    }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    SecureField(isChinese ? "当前密码" : "Current password", text: $oldPassword)
                        .textContentType(.password)
                    SecureField(isChinese ? "新密码" : "New password", text: $newPassword)
                        .textContentType(.newPassword)
                    SecureField(isChinese ? "确认新密码" : "Confirm new password", text: $confirm)
                        .textContentType(.newPassword)
                } footer: {
                    Text(isChinese ? "至少 8 位。修改后其他设备需要重新登录。" : "At least 8 characters. Other devices will need to sign in again.")
                }
                if let error {
                    Section { Text(error).foregroundStyle(.red) }
                }
            }
            .navigationTitle(isChinese ? "修改密码" : "Change Password")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("common.cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    if busy {
                        ProgressView()
                    } else {
                        Button("common.save") { save() }
                            .disabled(!ready)
                    }
                }
            }
        }
    }

    private func save() {
        guard let server = model.server else { return }
        busy = true
        error = nil
        Task {
            defer { busy = false }
            do {
                try await server.changePassword(old: oldPassword, new: newPassword)
                Haptics.success()
                dismiss()
            } catch {
                self.error = error.localizedDescription
            }
        }
    }
}
