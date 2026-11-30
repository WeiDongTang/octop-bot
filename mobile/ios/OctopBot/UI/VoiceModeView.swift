import SwiftUI

/// Full-screen talk mode: tap to speak, the Bot answers out loud.
struct VoiceModeView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let chat: ChatSession
    @State private var recorder = VoiceRecorder()
    @State private var heard = ""
    @State private var transcribing = false
    /// Only replies from this voice session are shown.
    @State private var firstMessage = 0
    private let speaker = Speaker.shared

    private var motion: BotMotion {
        if recorder.isRecording { return .searching }
        if transcribing { return .thinking }
        if chat.isStreaming { return chat.motion }
        if speaker.isSpeaking { return .working }
        return .idle
    }

    private var status: LocalizedStringKey {
        if recorder.isRecording { return "voice.listening" }
        if transcribing { return "voice.transcribing" }
        if chat.isStreaming { return "voice.thinking" }
        if speaker.isSpeaking { return "voice.speaking" }
        return "voice.tapToTalk"
    }

    var body: some View {
        ZStack {
            Palette.background.ignoresSafeArea()
            RadialGradient(colors: [chat.bot.accent.opacity(0.28), .clear], center: .center, startRadius: 10, endRadius: 320)
                .ignoresSafeArea()
            VStack(spacing: 24) {
                HStack {
                    Button { close() } label: {
                        Image(systemName: "xmark").font(.title3.weight(.semibold)).frame(width: 44, height: 44)
                            .background(Palette.surface, in: Circle())
                    }
                    .accessibilityLabel(Text("common.close"))
                    Spacer()
                }
                .padding(.horizontal, 20)
                Spacer()
                CharacterView(look: chat.bot.look, size: 220, motion: motion, seed: chat.bot.id)
                    .scaleEffect(reduceMotion ? 1 : 1 + CGFloat(recorder.level) * 0.08)
                    .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: recorder.level)
                Text(chat.bot.name).font(.system(.title, design: .rounded).weight(.semibold))
                Text(status).font(.headline).foregroundStyle(Palette.secondary)
                ScrollView {
                    VStack(spacing: 10) {
                        if let failure = recorder.failure {
                            Text(failure).font(.body).foregroundStyle(.red).multilineTextAlignment(.center)
                        }
                        if !heard.isEmpty {
                            Text(heard).font(.body).foregroundStyle(Palette.secondary).multilineTextAlignment(.center)
                        }
                        if let reply = lastReply, !reply.isEmpty {
                            Text(Speaker.plain(reply)).font(.title3).multilineTextAlignment(.center)
                        }
                    }
                    .padding(.horizontal, 28)
                }
                .frame(maxHeight: 200)
                Spacer()
                ZStack {
                    if recorder.isRecording {
                        Circle()
                            .fill(chat.bot.accent.opacity(0.24))
                            .frame(width: 96, height: 96)
                            .scaleEffect(reduceMotion ? 1 : 1 + CGFloat(recorder.level) * 0.32)
                            .animation(reduceMotion ? nil : .easeOut(duration: 0.12), value: recorder.level)
                    }
                    Button(action: toggle) {
                        Group {
                            if transcribing {
                                ProgressView()
                                    .tint(Palette.background)
                            } else {
                                Image(systemName: recorder.isRecording ? "arrow.up" : (speaker.isSpeaking || chat.isStreaming ? "stop.fill" : "mic.fill"))
                                    .font(.system(size: 30, weight: .semibold))
                            }
                        }
                        .frame(width: 84, height: 84)
                        .background(recorder.isRecording ? chat.bot.accent : Palette.text, in: Circle())
                        .foregroundStyle(recorder.isRecording ? .white : Palette.background)
                        .animation(reduceMotion ? nil : .snappy, value: recorder.isRecording)
                    }
                    .disabled(transcribing)
                    .accessibilityLabel(Text(status))
                }
                .padding(.bottom, 32)
            }
        }
        .onAppear {
            firstMessage = chat.messages.count
            model.showing(chat.bot)
            chat.onReply = { text in speaker.speak(text, backend: model.backend) { model.allowsAISharing } }
        }
        .onDisappear {
            chat.onReply = nil
            model.hiding(chat.bot)
            recorder.cancel()
            speaker.stop()
        }
    }

    private var lastReply: String? {
        chat.messages.dropFirst(firstMessage).last { $0.role == .assistant }?.text
    }

    private func toggle() {
        Haptics.tap()
        if speaker.isSpeaking || chat.isStreaming {
            speaker.stop()
            chat.stop()
            return
        }
        Task {
            if recorder.isRecording {
                transcribing = true
                let text = await recorder.finish(backend: model.backend, mayShare: { model.allowsAISharing })
                transcribing = false
                guard let text, !text.isEmpty else { heard = L("voice.notHeard"); return }
                heard = text
                chat.send(text)
            } else {
                heard = ""
                await recorder.start()
            }
        }
    }

    private func close() {
        recorder.cancel()
        speaker.stop()
        dismiss()
    }
}
