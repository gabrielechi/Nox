import CoreText
import SwiftUI
import UIKit

/// The two variable fonts of NOX: Manrope (200–800) for the interface, JetBrains Mono for fingerprints and codes.
enum NoxFontFamily: String, Sendable {
    case manrope = "Manrope-Variable"
    case mono = "JetBrainsMono-Variable"
}

/// Loads the bundled fonts and makes instances of a given weight.
///
/// A variable font is one file with a weight axis (`wght`); its default instance is the lightest (200 for Manrope),
/// so asking for "Manrope" by name and a bold trait is not enough: each instance sets the axis explicitly through
/// `kCTFontVariationAttribute`, as Android sets `FontVariation.weight`. The files are registered for the process and
/// read from their URLs, so no PostScript name has to be guessed.
enum NoxFonts {
    /// Tag of the weight axis: the four ASCII bytes "wght" as a big-endian integer.
    static let weightAxis: UInt32 = 0x7767_6874

    nonisolated(unsafe) private static let descriptors: [NoxFontFamily: CTFontDescriptor] = {
        var result: [NoxFontFamily: CTFontDescriptor] = [:]
        for family in [NoxFontFamily.manrope, .mono] {
            guard let url = Bundle.main.url(forResource: family.rawValue, withExtension: "ttf") else { continue }
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
            if let list = CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor], let first = list.first {
                result[family] = first
            }
        }
        return result
    }()

    static func isAvailable(_ family: NoxFontFamily) -> Bool { descriptors[family] != nil }

    nonisolated(unsafe) private static let cascade: CFArray = {
        // Apple Color Emoji first: the system's default list does not name it (the system font reaches it through a
        // private path), and without it the 📎 of a file preview falls through to the last-resort "?" box.
        let system = UIFont.systemFont(ofSize: 16) as CTFont
        let emoji = CTFontDescriptorCreateWithNameAndSize("AppleColorEmoji" as CFString, 0)
        let rest = (CTFontCopyDefaultCascadeListForLanguages(system, nil) as? [CTFontDescriptor]) ?? []
        return ([emoji] + rest) as CFArray
    }()

    static func ctFont(_ family: NoxFontFamily, size: CGFloat, weight: Int) -> CTFont {
        guard let base = descriptors[family] else {
            return UIFont.systemFont(ofSize: size, weight: UIFont.Weight(CGFloat(weight - 400) / 400)) as CTFont
        }
        // A font made from a file's descriptor has no fallback list of its own: without one, glyphs Manrope lacks
        // (emoji such as the 📎 of a file preview, other scripts) draw as a missing-glyph box. Borrow the system's.
        let attributes = [kCTFontVariationAttribute: [weightAxis: weight],
                          kCTFontCascadeListAttribute: cascade] as CFDictionary
        let descriptor = CTFontDescriptorCreateCopyWithAttributes(base, attributes)
        return CTFontCreateWithFontDescriptor(descriptor, size, nil)
    }

    /// The value of the weight axis of `font` (to check that the instance is really the one asked for).
    /// Core Text leaves out of the variation the axes at their default value: then the default of the axis is the
    /// weight (200 for Manrope).
    static func weight(of font: CTFont) -> Int? {
        if let variation = CTFontCopyVariation(font) as? [NSNumber: NSNumber],
           let value = variation[NSNumber(value: weightAxis)] {
            return value.intValue
        }
        guard let axes = CTFontCopyVariationAxes(font) as? [[CFString: Any]] else { return nil }
        let axis = axes.first { ($0[kCTFontVariationAxisIdentifierKey] as? NSNumber)?.uint32Value == weightAxis }
        return (axis?[kCTFontVariationAxisDefaultValueKey] as? NSNumber)?.intValue
    }
}

/// A text style of NOX (Android `Type.kt`): size and line height in points, weight on the variable axis, tracking in
/// em. In SwiftUI the tracking is in points: `tracking = em × size` (−0.03 × 48 = −1.44 pt).
struct NoxTextStyle: Sendable {
    var family: NoxFontFamily = .manrope
    var size: CGFloat
    var lineHeight: CGFloat
    var weight: Int
    var tracking: CGFloat = 0
    /// The Dynamic Type style it scales with.
    var relativeTo: UIFont.TextStyle = .body

    static let displayLarge = NoxTextStyle(size: 48, lineHeight: 54, weight: 800, tracking: -0.03, relativeTo: .largeTitle)
    static let displayMedium = NoxTextStyle(size: 40, lineHeight: 46, weight: 800, tracking: -0.03, relativeTo: .largeTitle)
    static let displaySmall = NoxTextStyle(size: 34, lineHeight: 40, weight: 800, tracking: -0.025, relativeTo: .largeTitle)
    static let headlineLarge = NoxTextStyle(size: 30, lineHeight: 36, weight: 800, tracking: -0.02, relativeTo: .title1)
    static let headlineMedium = NoxTextStyle(size: 26, lineHeight: 32, weight: 700, tracking: -0.02, relativeTo: .title1)
    static let headlineSmall = NoxTextStyle(size: 22, lineHeight: 28, weight: 700, tracking: -0.015, relativeTo: .title2)
    static let titleLarge = NoxTextStyle(size: 20, lineHeight: 26, weight: 700, tracking: -0.01, relativeTo: .title3)
    static let titleMedium = NoxTextStyle(size: 16, lineHeight: 22, weight: 700, tracking: -0.005, relativeTo: .headline)
    static let titleSmall = NoxTextStyle(size: 14, lineHeight: 20, weight: 700, relativeTo: .subheadline)
    static let bodyLarge = NoxTextStyle(size: 16, lineHeight: 23, weight: 500, relativeTo: .body)
    static let bodyMedium = NoxTextStyle(size: 14, lineHeight: 20, weight: 500, relativeTo: .callout)
    static let bodySmall = NoxTextStyle(size: 12, lineHeight: 16, weight: 500, tracking: 0.005, relativeTo: .footnote)
    static let labelLarge = NoxTextStyle(size: 15, lineHeight: 20, weight: 700, relativeTo: .subheadline)
    static let labelMedium = NoxTextStyle(size: 12, lineHeight: 16, weight: 700, tracking: 0.02, relativeTo: .caption1)
    static let labelSmall = NoxTextStyle(size: 11, lineHeight: 14, weight: 700, tracking: 0.04, relativeTo: .caption2)
    /// Fingerprints.
    static let fingerprint = NoxTextStyle(family: .mono, size: 15, lineHeight: 22, weight: 600, tracking: 0.06, relativeTo: .body)
    /// Digits of the verification code.
    static let codeDigit = NoxTextStyle(family: .mono, size: 26, lineHeight: 30, weight: 700, relativeTo: .title1)

    /// The size for a Dynamic Type setting.
    func scaled(_ dynamicType: DynamicTypeSize) -> (size: CGFloat, lineHeight: CGFloat) {
        let traits = UITraitCollection(preferredContentSizeCategory: UIContentSizeCategory(dynamicType))
        let metrics = UIFontMetrics(forTextStyle: relativeTo)
        return (metrics.scaledValue(for: size, compatibleWith: traits),
                metrics.scaledValue(for: lineHeight, compatibleWith: traits))
    }
}

private struct NoxTextModifier: ViewModifier {
    let style: NoxTextStyle
    @Environment(\.dynamicTypeSize) private var dynamicType

    func body(content: Content) -> some View {
        let (size, lineHeight) = style.scaled(dynamicType)
        let font = NoxFonts.ctFont(style.family, size: size, weight: style.weight)
        // SwiftUI adds `lineSpacing` between lines on top of the natural line height of the font.
        let natural = CTFontGetAscent(font) + CTFontGetDescent(font) + CTFontGetLeading(font)
        content
            .font(Font(font))
            .tracking(style.tracking * size)
            .lineSpacing(max(0, lineHeight - natural))
    }
}

extension View {
    func noxText(_ style: NoxTextStyle) -> some View { modifier(NoxTextModifier(style: style)) }
}
