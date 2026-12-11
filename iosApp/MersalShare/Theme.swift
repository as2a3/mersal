import SwiftUI
import UIKit

/// The "Dusk" theme (direction B, "Threads"), mirrored by hex from the shared Compose UI
/// (shared/src/commonMain/kotlin/com/aslan/mersal/ui/theme/MersalColors.kt). Keep the two in step.
/// Every color adapts to the current light/dark appearance. Flat colors only, no gradients:
/// `primary` is the teal safe for text; `action` fills primary buttons, with `onAction` on it.
enum Dusk {
    static let background = adaptive(dark: 0x0B1020, light: 0xF5F7FB)
    static let surface = adaptive(dark: 0x141B2E, light: 0xFFFFFF)
    static let surfaceElevated = adaptive(dark: 0x1C2540, light: 0xEEF2FA)
    static let outline = adaptive(dark: 0x2A3555, light: 0xD6DCEA)
    static let divider = adaptive(dark: 0x1F2A44, light: 0xE3E8F2)
    static let onBackground = adaptive(dark: 0xE6EAF5, light: 0x0F172A)
    static let muted = adaptive(dark: 0x8A94B2, light: 0x4B5675)
    static let primary = adaptive(dark: 0x2DD4BF, light: 0x0F766E)
    static let onPrimary = adaptive(dark: 0x04201C, light: 0xFFFFFF)
    static let action = adaptive(dark: 0x2DD4BF, light: 0x2DD4BF)
    static let onAction = adaptive(dark: 0x04201C, light: 0x04201C)
    static let primaryEnd = adaptive(dark: 0x38BDF8, light: 0x0369A1)
    static let accent = adaptive(dark: 0xF59E0B, light: 0xB45309)
    static let success = adaptive(dark: 0x34D399, light: 0x047857)
    static let error = adaptive(dark: 0xF87171, light: 0xDC2626)
    /// The plate behind a device glyph.
    static let avatarPlate = adaptive(dark: 0x1C2540, light: 0x0B1020)

    enum Radius {
        static let card: CGFloat = 20
        static let button: CGFloat = 14
        static let dialog: CGFloat = 28
    }

    enum Space {
        static let xs: CGFloat = 4
        static let sm: CGFloat = 8
        static let md: CGFloat = 12
        static let lg: CGFloat = 16
        static let xl: CGFloat = 24
        static let xxl: CGFloat = 32
        static let screen: CGFloat = 20
    }

    private static func adaptive(dark: UInt32, light: UInt32) -> Color {
        Color(UIColor { traits in
            UIColor(hex: traits.userInterfaceStyle == .dark ? dark : light)
        })
    }
}

private extension UIColor {
    convenience init(hex: UInt32) {
        self.init(
            red: CGFloat((hex >> 16) & 0xFF) / 255,
            green: CGFloat((hex >> 8) & 0xFF) / 255,
            blue: CGFloat(hex & 0xFF) / 255,
            alpha: 1
        )
    }
}

/// Surface card: 20pt radius, hairline outline, no heavy shadow.
struct DuskCard<Content: View>: View {
    var padding: CGFloat = Dusk.Space.lg
    @ViewBuilder var content: Content

    var body: some View {
        content
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Dusk.surface, in: RoundedRectangle(cornerRadius: Dusk.Radius.card, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: Dusk.Radius.card, style: .continuous)
                    .strokeBorder(Dusk.divider, lineWidth: 1)
            )
    }
}

/// Primary action: filled with `action`.
struct PrimaryButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.semibold))
            .foregroundStyle(Dusk.onAction)
            .padding(.horizontal, 22)
            .padding(.vertical, 12)
            .background(Dusk.action, in: RoundedRectangle(cornerRadius: Dusk.Radius.button, style: .continuous))
            .opacity(configuration.isPressed ? 0.85 : 1)
    }
}

/// Secondary action: tinted with a color.
struct TonalButtonStyle: ButtonStyle {
    var tint: Color = Dusk.primary

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.body.weight(.medium))
            .foregroundStyle(tint)
            .padding(.horizontal, 20)
            .padding(.vertical, 11)
            .background(tint.opacity(configuration.isPressed ? 0.22 : 0.14),
                        in: RoundedRectangle(cornerRadius: Dusk.Radius.button, style: .continuous))
    }
}

/// A rounded square with a platform glyph in the action teal.
struct DeviceAvatar: View {
    let symbol: String
    var size: CGFloat = 44

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.32, style: .continuous).fill(Dusk.avatarPlate)
            Image(systemName: symbol)
                .font(.system(size: size * 0.42, weight: .semibold))
                .foregroundStyle(Dusk.action)
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// A pill with a dot, tinted by `tint`.
struct StatusBadge: View {
    let text: String
    let tint: Color

    var body: some View {
        HStack(spacing: 6) {
            Circle().fill(tint).frame(width: 6, height: 6)
            Text(text).font(.caption.weight(.medium)).foregroundStyle(tint)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 4)
        .background(tint.opacity(0.14), in: Capsule())
    }
}

/// Subtle concentric rings in the primary color, expanding on a 2.4s cycle.
struct RadarPulse: View {
    var size: CGFloat = 112

    var body: some View {
        TimelineView(.animation) { timeline in
            let phase = timeline.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 2.4) / 2.4
            ZStack {
                ForEach(0..<3, id: \.self) { i in
                    let t = (phase + Double(i) / 3).truncatingRemainder(dividingBy: 1)
                    Circle()
                        .strokeBorder(Dusk.primary, lineWidth: 1.5)
                        .frame(width: size * (0.25 + 0.75 * t), height: size * (0.25 + 0.75 * t))
                        .opacity((1 - t) * 0.55)
                }
                Circle().fill(Dusk.primary).opacity(0.18).frame(width: size * 0.44, height: size * 0.44)
                Circle().fill(Dusk.action).frame(width: size * 0.2, height: size * 0.2)
            }
            .frame(width: size, height: size)
        }
        .accessibilityHidden(true)
    }
}

/// Rounded progress bar in the action teal.
struct ProgressBar: View {
    let value: Double
    var height: CGFloat = 8

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(Dusk.surfaceElevated)
                Capsule()
                    .fill(Dusk.action)
                    .frame(width: max(0, min(1, value)) * geo.size.width)
                    .animation(.easeOut(duration: 0.3), value: value)
            }
        }
        .frame(height: height)
        .accessibilityElement()
        .accessibilityValue(Text(value, format: .percent.precision(.fractionLength(0))))
    }
}
