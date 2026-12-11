import SwiftUI
import Shared

/// The share sheet's texts, in the language chosen in the Mersal app (or the system's). Loaded once,
/// thread-safely, on first use.
let L10n = ShareLocale.shared.strings()

/// The share sheet: loading, then the paired nearby devices (or the empty state), then sending,
/// then done or the error.
struct ShareView: View {
    @ObservedObject var model: ShareModel

    var body: some View {
        NavigationStack {
            content
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(Dusk.background.ignoresSafeArea())
                .navigationTitle(L10n.appName)
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    if showsToolbarCancel {
                        ToolbarItem(placement: .cancellationAction) {
                            Button(L10n.cancel) { model.finish(sent: false) }
                                .tint(Dusk.primary)
                        }
                    }
                }
        }
        .tint(Dusk.primary)
        .environment(\.layoutDirection, L10n.isRtl ? .rightToLeft : .leftToRight)
        // Western digits in both languages, as in the app.
        .environment(\.locale, Locale(identifier: L10n.isRtl ? "ar@numbers=latn" : "en"))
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
            VStack(spacing: Dusk.Space.lg) {
                RadarPulse()
                Text(L10n.loading).font(.subheadline).foregroundStyle(Dusk.muted)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .devices:
            DeviceList(model: model)
        case .needsSetup(let message):
            Message(symbol: "gearshape", tint: Dusk.accent, title: message, detail: L10n.shareAgain) {
                model.finish(sent: false)
            }
        case .sending(let device, let progress):
            VStack {
                DuskCard(padding: Dusk.Space.xl) {
                    VStack(alignment: .leading, spacing: Dusk.Space.md) {
                        Text(L10n.sending(peer: device))
                            .font(.headline)
                            .foregroundStyle(Dusk.onBackground)
                        GradientProgressBar(value: progress)
                        Text(progress, format: .percent.precision(.fractionLength(0)))
                            .font(.footnote).foregroundStyle(Dusk.muted).monospacedDigit()
                        Button(L10n.cancel, role: .cancel) { model.finish(sent: false) }
                            .buttonStyle(TonalButtonStyle(tint: Dusk.muted))
                            .frame(maxWidth: .infinity)
                            .padding(.top, Dusk.Space.sm)
                    }
                }
            }
            .padding(Dusk.Space.screen)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .done:
            VStack(spacing: Dusk.Space.md) {
                ZStack {
                    Circle().fill(Dusk.success.opacity(0.14)).frame(width: 96, height: 96)
                    Image(systemName: "checkmark.circle.fill")
                        .font(.system(size: 56)).foregroundStyle(Dusk.success)
                }
                Text(L10n.sent).font(.title3.weight(.semibold)).foregroundStyle(Dusk.onBackground)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        case .error(let message):
            Message(symbol: "exclamationmark.triangle", tint: Dusk.error, title: L10n.couldntSend, detail: message) {
                model.finish(sent: false)
            }
        }
    }
}

private struct DeviceList: View {
    @ObservedObject var model: ShareModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Dusk.Space.md) {
                if model.devices.isEmpty {
                    DuskCard(padding: Dusk.Space.xl) {
                        VStack(spacing: Dusk.Space.md) {
                            RadarPulse()
                            Text(L10n.noPairedNearby)
                                .multilineTextAlignment(.center)
                                .foregroundStyle(Dusk.muted)
                        }
                        .frame(maxWidth: .infinity)
                    }
                } else {
                    SectionTitle(L10n.sendItemsTo(count: Int32(clamping: model.itemCount)))
                    ForEach(model.devices, id: \.deviceId) { device in
                        Button { model.send(to: device) } label: {
                            DuskCard(padding: Dusk.Space.md) {
                                HStack(spacing: Dusk.Space.md) {
                                    DeviceAvatar(symbol: symbol(for: device.platform))
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(device.name)
                                            .font(.body.weight(.semibold))
                                            .foregroundStyle(Dusk.onBackground)
                                            .lineLimit(1)
                                        Text(L10n.platformName(platform: device.platform))
                                            .font(.footnote)
                                            .foregroundStyle(Dusk.muted)
                                    }
                                    Spacer(minLength: Dusk.Space.sm)
                                    StatusBadge(text: L10n.badgePaired, tint: Dusk.success)
                                    Image(systemName: "chevron.forward") // Mirrored in right-to-left layouts.
                                        .font(.footnote.weight(.semibold))
                                        .foregroundStyle(Dusk.muted)
                                }
                            }
                            .contentShape(RoundedRectangle(cornerRadius: Dusk.Radius.card, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(device.name)
                        .accessibilityAddTraits(.isButton)
                    }
                }
                if !model.failures.isEmpty {
                    SectionTitle(L10n.notIncluded).padding(.top, Dusk.Space.sm)
                    DuskCard {
                        VStack(alignment: .leading, spacing: Dusk.Space.md) {
                            ForEach(model.failures) { failure in
                                HStack(alignment: .top, spacing: Dusk.Space.sm) {
                                    Image(systemName: "exclamationmark.circle.fill")
                                        .foregroundStyle(Dusk.accent)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text(failure.name).foregroundStyle(Dusk.onBackground)
                                        Text(failure.message).font(.footnote).foregroundStyle(Dusk.muted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
            .padding(Dusk.Space.screen)
        }
    }

    private func symbol(for platform: String) -> String {
        switch platform {
        case "android", "ios": return "iphone"
        default: return "desktopcomputer"
        }
    }
}

private struct SectionTitle: View {
    let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.subheadline.weight(.medium))
            .foregroundStyle(Dusk.muted)
            .padding(.horizontal, Dusk.Space.xs)
    }
}

/// A full-screen message in a card, with a Close button.
private struct Message: View {
    let symbol: String
    let tint: Color
    let title: String
    let detail: String
    let close: () -> Void

    var body: some View {
        VStack {
            DuskCard(padding: Dusk.Space.xl) {
                VStack(spacing: Dusk.Space.md) {
                    ZStack {
                        Circle().fill(tint.opacity(0.14)).frame(width: 72, height: 72)
                        Image(systemName: symbol).font(.system(size: 30, weight: .semibold)).foregroundStyle(tint)
                    }
                    Text(title).font(.headline).foregroundStyle(Dusk.onBackground).multilineTextAlignment(.center)
                    Text(detail).multilineTextAlignment(.center).foregroundStyle(Dusk.muted)
                    Button(L10n.close, action: close)
                        .buttonStyle(GradientButtonStyle())
                        .padding(.top, Dusk.Space.sm)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .padding(Dusk.Space.screen)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
