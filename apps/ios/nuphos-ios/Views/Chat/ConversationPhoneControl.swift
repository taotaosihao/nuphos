import SwiftUI

struct ConversationPhoneControl: View {
    let token: String
    let teamId: String
    let sessionId: String
    let streaming: Bool

    @Environment(\.scenePhase) private var phase
    @State private var phones: [ConversationPhone] = []
    @State private var saving = false
    @State private var saveFailed = false
    @State private var stale = false
    @State private var revision = 0

    private var selected: ConversationPhone? { phones.first { $0.enabled } }

    private func status(_ phone: ConversationPhone) -> LocalizedStringKey {
        if stale { return "Unavailable" }
        switch phone.state {
        case "online": return "Online"
        case "busy": return "Busy"
        case "locked": return "Phone locked"
        case "accessibility_off": return "Accessibility service off"
        case "offline": return "Offline"
        default: return "Unavailable"
        }
    }

    var body: some View {
        VStack(spacing: 4) {
            if !phones.isEmpty {
                HStack {
                    Menu {
                        ForEach(phones) { phone in
                            Button {
                                change(.string(phone.deviceId))
                            } label: {
                                Text(verbatim: phone.displayName(in: phones))
                                Text(status(phone))
                                if phone.enabled { Image(systemName: "checkmark") }
                            }
                            .disabled(stale || streaming || phone.enabled || phone.state != "online")
                        }
                    } label: {
                        Image(systemName: "iphone")
                        if let selected {
                            Text(verbatim: selected.displayName(in: phones)).lineLimit(1).truncationMode(.middle)
                            Text(status(selected)).foregroundStyle(.secondary)
                        } else {
                            Text("Android phone")
                        }
                        Image(systemName: "chevron.down").font(.caption2)
                    }
                    .accessibilityIdentifier("conversation-phone-picker")
                    Spacer()
                    if saving {
                        ProgressView()
                    } else if selected != nil {
                        Button("Stop", role: .destructive) { change(.null) }
                            .accessibilityIdentifier("conversation-phone-stop")
                    }
                }
                .disabled(saving)
                .padding(.horizontal)
                .padding(.vertical, 6)
            }
            if stale && !phones.isEmpty {
                HStack {
                    Text("Could not update the device")
                    Button("Try again") { revision += 1 }
                }
            }
        }
        .font(.subheadline)
        .alert("Could not update the device", isPresented: $saveFailed) {
            Button("OK", role: .cancel) {}
        }
        .task(id: phase == .active && !saving ? revision : nil) {
            guard phase == .active, !saving else { return }
            repeat {
                do {
                    let result = try await AgentChatAPI.conversationPhones(
                        token: token, teamId: teamId, sessionId: sessionId
                    )
                    guard !Task.isCancelled else { return }
                    phones = result
                    stale = false
                } catch {
                    guard !Task.isCancelled else { return }
                    stale = true
                }
                if phones.isEmpty && !stale { return }
                try? await Task.sleep(for: .seconds(5))
            } while !Task.isCancelled
        }
    }

    private func change(_ device: JSONValue) {
        saving = true
        Task {
            defer { saving = false }
            do {
                phones = try await AgentChatAPI.conversationPhones(
                    token: token, teamId: teamId, sessionId: sessionId, change: device
                )
                stale = false
                saveFailed = false
            } catch {
                saveFailed = true
            }
        }
    }
}
