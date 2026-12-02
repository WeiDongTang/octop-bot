import SwiftUI
import UIKit

/// Settings → Device connectors: Health, Calendar and Reminders, each off until the user turns it on.
struct DeviceConnectorsSection: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var connectors = DeviceConnectors.shared
    @State private var asking: DeviceCapability?
    @State private var checkIns = HealthSync.shared
    /// Set to show the consent sheet; Settings presents it from the Form (a sheet attached to a List
    /// section inside the Settings sheet closes Settings instead of opening).
    @Binding var consent: Bool
    @State private var switching = false

    var body: some View {
        Section {
            ForEach(DeviceCapability.allCases) { capability in
                if connectors.isAvailable[capability] == true {
                    Toggle(isOn: binding(capability)) {
                        Label {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: L("device.\(capability.rawValue)"))
                                Text(verbatim: L("device.\(capability.rawValue).detail"))
                                    .font(.caption).foregroundStyle(Palette.secondary)
                            }
                        } icon: {
                            SettingsIcon(symbol: symbol(capability), color: color(capability))
                        }
                    }
                    .tint(.green)
                    .disabled(asking != nil)
                    if capability == .health && connectors.isOn(.health) && checkIns.isAvailable {
                        checkInToggle
                    }
                }
            }
        } header: {
            Text("device.section")
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("device.footer")
                if !connectors.denied.isEmpty {
                    Text("device.denied")
                    Button("settings.openSystem") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    .font(.footnote.weight(.semibold))
                    .tint(.blue)
                }
            }
        }
        .onAppear { connectors.refresh() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { connectors.refresh() }
        }
    }

    /// Chief's check-ins (PROTOCOL.md §D): turning it on asks first, turning it off deletes the server's copy.
    private var checkInToggle: some View {
        Toggle(isOn: Binding {
            checkIns.isOn
        } set: { on in
            if on {
                consent = true
            } else {
                switching = true
                Task {
                    await checkIns.setCheckIns(false)
                    switching = false
                }
            }
        }) {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text("health.checkin")
                    Text("health.checkin.detail")
                        .font(.caption).foregroundStyle(Palette.secondary)
                }
            } icon: {
                SettingsIcon(symbol: "stethoscope", color: .pink)
            }
        }
        .tint(.green)
        .disabled(switching || asking != nil)
        .accessibilityIdentifier("healthCheckIns")
    }

    private func binding(_ capability: DeviceCapability) -> Binding<Bool> {
        Binding {
            connectors.isOn(capability)
        } set: { on in
            asking = capability
            Task {
                await connectors.set(capability, on: on)
                asking = nil
            }
        }
    }

    private func symbol(_ capability: DeviceCapability) -> String {
        switch capability {
        case .health: "heart.fill"
        case .calendar: "calendar"
        case .reminders: "checklist"
        }
    }

    private func color(_ capability: DeviceCapability) -> Color {
        switch capability {
        case .health: .pink
        case .calendar: .red
        case .reminders: .orange
        }
    }
}

extension DeviceConnectorsSection {
    /// The consent sheet for Settings to present when `consent` turns true.
    static func consentSheet(close: @escaping () -> Void) -> some View {
        HealthCheckInConsent(host: HealthSync.shared.host) {
            close()
            Task { await HealthSync.shared.setCheckIns(true) }
        } cancel: {
            close()
        }
        .presentationDetents([.large])
    }
}

/// The consent sheet before Chief's check-ins start: what is uploaded, where it is kept, who reads it.
private struct HealthCheckInConsent: View {
    var host: String
    var agree: () -> Void
    var cancel: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                Image(systemName: "heart.text.square.fill")
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 56, height: 56)
                    .background(Color.pink.gradient, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                Text("health.consent.title").font(.title2.bold()).foregroundStyle(Palette.text)
                    .accessibilityAddTraits(.isHeader)
                VStack(alignment: .leading, spacing: 0) {
                    point("chart.bar.fill", Text("health.consent.data"))
                    Divider().padding(.leading, 46)
                    point("server.rack", Text(verbatim: L("health.consent.server %@", host)).fontWeight(.semibold))
                    Divider().padding(.leading, 46)
                    point("sparkles", Text("health.consent.model"))
                    Divider().padding(.leading, 46)
                    point("trash", Text("health.consent.off"))
                }
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                VStack(spacing: 10) {
                    Button(action: agree) {
                        Text("health.consent.agree")
                            .font(.headline)
                            .frame(maxWidth: .infinity)
                            .frame(height: 52)
                            .background(
                                LinearGradient(colors: [Palette.brandButtonTop, Palette.brandButtonBottom], startPoint: .top, endPoint: .bottom),
                                in: RoundedRectangle(cornerRadius: 16, style: .continuous)
                            )
                            .foregroundStyle(.white)
                    }
                    .buttonStyle(PressDown())
                    .accessibilityIdentifier("agreeHealthCheckIns")
                    Button(action: cancel) {
                        Text("health.consent.cancel")
                            .font(.subheadline.weight(.semibold))
                            .foregroundStyle(Palette.secondary)
                            .frame(maxWidth: .infinity)
                            .frame(height: 44)
                    }
                    .buttonStyle(.plain)
                }
                .padding(.top, 4)
            }
            .padding(24)
            .frame(maxWidth: 560, alignment: .leading)
        }
        .frame(maxWidth: .infinity)
        .background(Palette.background.ignoresSafeArea())
    }

    private func point(_ symbol: String, _ text: Text) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 14) {
            Image(systemName: symbol)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(Palette.brandText)
                .frame(width: 20)
            text
                .font(.subheadline)
                .foregroundStyle(Palette.text)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 13)
    }
}
