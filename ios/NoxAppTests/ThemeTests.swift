import CoreText
import SwiftUI
import Testing
@testable import Nox

/// The variable fonts are bundled and every weight is a real instance (the default instance of the file is the
/// lightest: Android met this trap, see the handoff, section 10.2).
@MainActor
@Suite struct ThemeTests {
    @Test func fontsAreBundled() {
        #expect(NoxFonts.isAvailable(.manrope))
        #expect(NoxFonts.isAvailable(.mono))
    }

    @Test(arguments: [200, 500, 700, 800])
    func manropeWeightsAreApplied(weight: Int) {
        let font = NoxFonts.ctFont(.manrope, size: 16, weight: weight)
        #expect(NoxFonts.weight(of: font) == weight)
        #expect((CTFontCopyFamilyName(font) as String).hasPrefix("Manrope"))
    }

    @Test func monoIsJetBrains() {
        let font = NoxFonts.ctFont(.mono, size: 15, weight: 600)
        #expect((CTFontCopyFamilyName(font) as String).hasPrefix("JetBrains Mono"))
        #expect(NoxFonts.weight(of: font) == 600)
    }

    @Test func springsMatchAndroid() {
        // k = 420 → 2π / √420 ≈ 0.307 s
        #expect(abs(NoxMotion.response(stiffness: 420) - 0.307) < 0.001)
        #expect(abs(NoxMotion.response(stiffness: 380) - 0.322) < 0.001)
        #expect(abs(NoxMotion.response(stiffness: 200) - 0.444) < 0.001)
    }

    @Test func themeModes() {
        #expect(ThemeMode.system.palette(for: .dark).isDark)
        #expect(!ThemeMode.system.palette(for: .light).isDark)
        #expect(ThemeMode.night.palette(for: .light).isDark)
        #expect(ThemeMode.paper.colorScheme == .light)
    }
}
