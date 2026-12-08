import NoxCore
import SwiftUI

/// The text field of NOX: label above, a soft container whose border lights up in the accent color when focused
/// (red on error), an optional leading icon and, for passwords, the eye to show the text.
struct NoxTextField: View {
    @Binding var text: String
    var label: String?
    var placeholder: String?
    var icon: NoxIcon?
    var isPassword = false
    var error: String?
    var supporting: String?
    var contentType: UITextContentType?
    var keyboard: UIKeyboardType = .default
    var submitLabel: SubmitLabel = .next
    var onSubmit: () -> Void = {}
    var focus: FocusState<Bool>.Binding?

    @FocusState private var ownFocus: Bool
    @State private var revealed = false
    @Environment(\.noxPalette) private var palette

    private var focused: Bool { focus?.wrappedValue ?? ownFocus }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: NoxRadius.medium, style: .continuous)
        let border = error != nil ? palette.error : focused ? palette.primary : palette.outline.opacity(0.7)
        VStack(alignment: .leading, spacing: 0) {
            if let label {
                Text(label).noxText(.labelMedium)
                    .foregroundStyle(error != nil ? palette.error : focused ? palette.primary : palette.onSurfaceVariant)
                    .padding(.leading, 6).padding(.bottom, 8)
            }
            HStack(spacing: 12) {
                if let icon { icon.view(20).foregroundStyle(focused ? palette.primary : palette.onSurfaceVariant) }
                field
                    .noxText(.bodyLarge)
                    .foregroundStyle(palette.onSurface)
                    .tint(palette.primary)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(keyboard)
                    .textContentType(contentType)
                    .submitLabel(submitLabel)
                    .onSubmit(onSubmit)
                    .padding(.vertical, 16)
                if isPassword {
                    IconCircleButton(icon: revealed ? .eyeOff : .eye, label: tr("ShowPassword"), size: 40, iconSize: 20,
                                     tint: palette.onSurfaceVariant) { revealed.toggle() }
                }
            }
            .padding(.horizontal, 16)
            .frame(minHeight: 56)
            .background(shape.fill(focused ? palette.surfaceContainerHigh : palette.surfaceContainer.opacity(palette.isDark ? 0.85 : 1)))
            .overlay(shape.strokeBorder(border, lineWidth: focused || error != nil ? 1.6 : 1))
            .animation(NoxMotion.smooth, value: focused)
            if let message = error ?? supporting {
                HStack(alignment: .top, spacing: 6) {
                    if error != nil { NoxIcon.alert.view(15).foregroundStyle(palette.error) }
                    Text(message).noxText(.bodySmall)
                        .foregroundStyle(error != nil ? palette.error : palette.onSurfaceVariant)
                }
                .padding(.horizontal, 6).padding(.top, 8)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .animation(NoxMotion.smooth, value: error)
    }

    @ViewBuilder private var field: some View {
        let prompt = placeholder.map { Text($0).foregroundStyle(palette.onSurfaceFaint) }
        Group {
            if isPassword && !revealed {
                SecureField("", text: $text, prompt: prompt)
            } else {
                TextField("", text: $text, prompt: prompt)
            }
        }
        .modifier(FocusModifier(external: focus, own: $ownFocus))
        .accessibilityLabel(label ?? placeholder ?? "")
    }
}

private struct FocusModifier: ViewModifier {
    let external: FocusState<Bool>.Binding?
    let own: FocusState<Bool>.Binding

    func body(content: Content) -> some View {
        if let external { content.focused(external) } else { content.focused(own) }
    }
}

/// A fingerprint in rows of four groups, in JetBrains Mono. With `masked` the last four characters are hidden: the
/// user types them as read by the other person, which proves the comparison really happened.
struct FingerprintBlock: View {
    let fingerprint: String
    var masked = false
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let shown = masked ? ((try? ChatFormat.maskFingerprint(fingerprint))?.masked ?? fingerprint) : fingerprint
        let rows = ChatFormat.fingerprintRows(shown)
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        VStack(spacing: 4) {
            ForEach(Array(rows.enumerated()), id: \.offset) { index, row in
                rowText(row)
                    .noxText(.fingerprint)
                    .foregroundStyle(index % 2 == 0 ? palette.onSurface : palette.onSurface.opacity(0.78))
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 18).padding(.vertical, 16)
        .background(shape.fill(palette.surfaceContainer.opacity(palette.isDark ? 0.9 : 1)))
        .overlay(shape.strokeBorder(palette.outline.opacity(0.6)))
        .textSelection(.enabled)
        .accessibilityElement(children: .combine)
    }

    private func rowText(_ row: String) -> Text {
        guard let hidden = row.firstIndex(of: "•") else { return Text(verbatim: row) }
        var visible = AttributedString(String(row[..<hidden]))
        var masked = AttributedString(String(row[hidden...]))
        masked.foregroundColor = palette.tertiary
        visible.append(masked)
        return Text(visible)
    }
}

/// Normalized comparison of the typed characters with the end of a fingerprint.
func fingerprintEndMatches(_ fingerprint: String, _ typed: String) -> Bool {
    guard typed.count == 4, let last = try? ChatFormat.maskFingerprint(fingerprint).lastFour else { return false }
    return last.caseInsensitiveCompare(typed) == .orderedSame
}

/// Four boxes for the last characters of the fingerprint. Shakes with a haptic on error, turns green with a check on
/// success.
struct CodeInput: View {
    @Binding var value: String
    var length = 4
    var error = false
    var success = false
    var autoFocus = true
    var onDone: () -> Void = {}
    @FocusState private var focused: Bool
    @State private var shake: CGFloat = 0
    @Environment(\.noxPalette) private var palette

    var body: some View {
        ZStack {
            TextField("", text: Binding(get: { value }, set: { typed in
                let clean = String(typed.filter { $0.isLetter || $0.isNumber }.prefix(length)).uppercased()
                value = clean
                if clean.count == length { onDone() }
            }))
            .focused($focused)
            .keyboardType(.asciiCapable)
            .textInputAutocapitalization(.characters)
            .autocorrectionDisabled()
            .opacity(0.02)
            .frame(width: 1, height: 1)
            .accessibilityLabel(tr("IosLastFourCharacters"))

            HStack(spacing: 12) {
                ForEach(0..<length, id: \.self) { index in box(index) }
                if success {
                    Circle().fill(palette.primary).frame(width: 36, height: 36)
                        .overlay { NoxIcon.check.view(20).foregroundStyle(palette.onPrimary) }
                        .transition(.scale.combined(with: .opacity))
                }
            }
            .offset(x: shake)
            .contentShape(Rectangle())
            .onTapGesture { focused = true }
        }
        .onAppear { if autoFocus { focused = true } }
        .animation(NoxMotion.bouncy, value: success)
        .sensoryFeedback(.error, trigger: error) { _, new in new }
        .sensoryFeedback(.success, trigger: success) { _, new in new }
        .onChange(of: error) { _, new in if new { runShake() } }
    }

    private func box(_ index: Int) -> some View {
        let chars = Array(value)
        let char = index < chars.count ? String(chars[index]) : ""
        let current = index == chars.count && !success
        let border: Color = success ? palette.primary : error ? palette.error
            : current ? palette.primary.opacity(0.8) : !char.isEmpty ? palette.outline : palette.outline.opacity(0.6)
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        return Text(verbatim: char)
            .noxText(.codeDigit)
            .foregroundStyle(success ? palette.primary : palette.onSurface)
            .contentTransition(.numericText())
            .frame(width: 56, height: 64)
            .background(shape.fill(success ? palette.primary.opacity(0.14) : palette.surfaceContainerHigh.opacity(0.8)))
            .overlay(shape.strokeBorder(border, lineWidth: current || success || error ? 2 : 1))
            .animation(NoxMotion.bouncy, value: char)
    }

    private func runShake() {
        let steps: [CGFloat] = [-18, 16, -12, 9, -5, 2, 0]
        for (i, x) in steps.enumerated() {
            withAnimation(.linear(duration: 0.06).delay(Double(i) * 0.06)) { shake = x }
        }
    }
}
