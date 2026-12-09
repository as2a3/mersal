import SwiftUI
import Shared

/// The share sheet: loading, then the paired nearby devices (or the empty state), then sending,
/// then done or the error.
struct ShareView: View {
    @ObservedObject var model: ShareModel

    var body: some View {
        NavigationStack {
            content
                .navigationTitle("Mersal")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if showsToolbarCancel {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("Cancel") { model.finish(sent: false) }
                        }
                    }
                }
        }
    }

    private var showsToolbarCancel: Bool {
        switch model.phase {
        case .loading, .devices: return true
        default: return false
        }
    }

    @ViewBuilder private var content: some View {
        switch model.phase {
        case .loading:
            ProgressView("Loading…")
                .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .devices:
            DeviceList(model: model)
        case .needsSetup(let message):
            Message(symbol: "gearshape", title: message, detail: "Then share again.") {
                model.finish(sent: false)
            }
        case .sending(let device, let progress):
            VStack(spacing: 16) {
                Text("Sending to \(device)…").font(.headline)
                ProgressView(value: progress)
                Text(progress, format: .percent.precision(.fractionLength(0)))
                    .font(.footnote).foregroundStyle(.secondary).monospacedDigit()
                Button("Cancel", role: .cancel) { model.finish(sent: false) }
                    .buttonStyle(.bordered)
            }
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .done:
            VStack(spacing: 12) {
                Image(systemName: "checkmark.circle.fill")
                    .font(.system(size: 56)).foregroundStyle(.green)
                Text("Sent").font(.headline)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .error(let message):
            Message(symbol: "exclamationmark.triangle", title: "Couldn't send", detail: message) {
                model.finish(sent: false)
            }
        }
    }
}

private struct DeviceList: View {
    @ObservedObject var model: ShareModel

    var body: some View {
        List {
            if model.devices.isEmpty {
                Section {
                    VStack(spacing: 8) {
                        ProgressView()
                        Text("No paired devices nearby. Pair devices in the Mersal app first.")
                            .multilineTextAlignment(.center)
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 24)
                }
            } else {
                Section(header: Text(model.itemCount == 1 ? "Send 1 item to" : "Send \(model.itemCount) items to")) {
                    ForEach(model.devices, id: \.deviceId) { device in
                        Button { model.send(to: device) } label: {
                            Label(device.name, systemImage: symbol(for: device.platform))
                        }
                    }
                }
            }
            if !model.failures.isEmpty {
                Section(header: Text("Not included")) {
                    ForEach(model.failures) { failure in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(failure.name)
                            Text(failure.message).font(.footnote).foregroundStyle(.secondary)
                        }
                    }
                }
            }
        }
    }

    private func symbol(for platform: String) -> String {
        switch platform {
        case "android", "ios": return "iphone"
        default: return "desktopcomputer"
        }
    }
}

/// A full-screen message with a Close button.
private struct Message: View {
    let symbol: String
    let title: String
    let detail: String
    let close: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: symbol).font(.system(size: 44)).foregroundStyle(.secondary)
            Text(title).font(.headline)
            Text(detail).multilineTextAlignment(.center).foregroundStyle(.secondary)
            Button("Close", action: close).buttonStyle(.borderedProminent).padding(.top, 8)
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
