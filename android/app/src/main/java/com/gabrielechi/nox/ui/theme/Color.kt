package com.gabrielechi.nox.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * The NOX palette, the same values as the Windows and macOS clients (Client.Windows/Themes/AppTheme.cs). "Notte"
 * (dark) is the default; "Carta" (light) is a warm off-white, like recycled paper. Both keep the mint accent: [mint]
 * fills buttons and the steps of the retro cards, [primary] is the mint for text and icons, deeper on Carta. The
 * pages are drawn on graph paper ([paperMinor], [paperMajor]) and the cards are framed in [ink].
 */
@Immutable
data class NoxPalette(
    val isDark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceContainerLow: Color,
    val surfaceContainer: Color,
    val surfaceContainerHigh: Color,
    val surfaceContainerHighest: Color,
    val outline: Color,
    val outlineVariant: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val onSurfaceFaint: Color,
    /** Mint for text, icons and focused borders. */
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val tertiary: Color,
    val onTertiary: Color,
    val tertiaryContainer: Color,
    val onTertiaryContainer: Color,
    val error: Color,
    val onError: Color,
    val errorContainer: Color,
    val onErrorContainer: Color,
    /** Mint of buttons, badges and card steps: the same on both themes. */
    val mint: Color,
    val onMint: Color,
    /** Frame of the retro cards. */
    val ink: Color,
    /** Outline around the steps of the retro cards. */
    val inkStep: Color,
    /** Graph paper: the line every 10 dp, the stronger one every 50 dp and the millimetre ruler. */
    val paperMinor: Color,
    val paperMajor: Color,
    val paperRuler: Color,
    val outgoing: Color,
    val onOutgoing: Color,
    val outgoingMeta: Color,
    val incoming: Color,
    val onIncoming: Color,
    /** Veil of the message quoted by a reply, over the color of the bubble. */
    val quote: Color,
    val scrim: Color,
    val strength: List<Color>,
)

/** Colors of the password strength meter, the same as on Windows and macOS (weak, fair, good, strong). */
private val DesktopStrength = listOf(Color(0xFFF56E7A), Color(0xFFF0AD4E), Color(0xFFD4D15F), Color(0xFF40D977))

private val Mint = Color(0xFF4ADE9A)
private val OnMint = Color(0xFF07130D)

val NoxNight = NoxPalette(
    isDark = true,
    background = Color(0xFF0E1116),
    surface = Color(0xFF151A21),
    surfaceContainerLow = Color(0xFF12171D),
    surfaceContainer = Color(0xFF1A2028),
    surfaceContainerHigh = Color(0xFF1E2630),
    surfaceContainerHighest = Color(0xFF252E3A),
    outline = Color(0xFF3A4553),
    outlineVariant = Color(0xFF2A323D),
    onSurface = Color(0xFFE8ECF2),
    onSurfaceVariant = Color(0xFF9AA4B2),
    onSurfaceFaint = Color(0xFF6F7A88),
    primary = Mint,
    onPrimary = OnMint,
    primaryContainer = Color(0xFF26453A),
    onPrimaryContainer = Color(0xFFB5D8C6),
    secondary = Color(0xFF7FB2FF),
    onSecondary = Color(0xFF0A1A33),
    secondaryContainer = Color(0xFF1B2A40),
    onSecondaryContainer = Color(0xFFCFE1FF),
    tertiary = Color(0xFFF5B94A),
    onTertiary = Color(0xFF241804),
    tertiaryContainer = Color(0xFF2A2416),
    onTertiaryContainer = Color(0xFFFCE0AB),
    error = Color(0xFFF87171),
    onError = Color(0xFF2A0B0B),
    errorContainer = Color(0xFF2A1715),
    onErrorContainer = Color(0xFFFFCFCB),
    mint = Mint,
    onMint = OnMint,
    ink = Color(0xFFE8EBED),
    inkStep = Color(0xFF000000),
    paperMinor = Color.White.copy(alpha = 9 / 255f),
    paperMajor = Color.White.copy(alpha = 26 / 255f),
    paperRuler = Color.White.copy(alpha = 64 / 255f),
    outgoing = Color(0xFF26453A),
    onOutgoing = Color(0xFFE8ECF2),
    outgoingMeta = Color(0xFFB5D8C6),
    incoming = Color(0xFF1E2630),
    onIncoming = Color(0xFFE8ECF2),
    quote = Color.White.copy(alpha = 22 / 255f),
    scrim = Color(0xB3050709),
    strength = DesktopStrength,
)

val NoxPaper = NoxPalette(
    isDark = false,
    background = Color(0xFFF2EDE3),
    surface = Color(0xFFF8F5EE),
    surfaceContainerLow = Color(0xFFEAE3D7),
    surfaceContainer = Color(0xFFEFE9DE),
    surfaceContainerHigh = Color(0xFFE7E0D3),
    surfaceContainerHighest = Color(0xFFDDD5C6),
    outline = Color(0xFFBEB29F),
    outlineVariant = Color(0xFFD8CFBF),
    onSurface = Color(0xFF2B261F),
    onSurfaceVariant = Color(0xFF6B6255),
    onSurfaceFaint = Color(0xFF8C8273),
    primary = Color(0xFF1B8655),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFC8E6D3),
    onPrimaryContainer = Color(0xFF14432C),
    secondary = Color(0xFF2F62B5),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE5F3),
    onSecondaryContainer = Color(0xFF12294D),
    tertiary = Color(0xFFA36B0B),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF6EBD3),
    onTertiaryContainer = Color(0xFF4A2F05),
    error = Color(0xFFC0392B),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF6DFD8),
    onErrorContainer = Color(0xFF5C140C),
    mint = Mint,
    onMint = OnMint,
    ink = Color(0xFF141414),
    inkStep = Color(0xFF141414),
    paperMinor = Color.Black.copy(alpha = 12 / 255f),
    paperMajor = Color.Black.copy(alpha = 33 / 255f),
    paperRuler = Color.Black.copy(alpha = 80 / 255f),
    outgoing = Color(0xFFC8E6D3),
    onOutgoing = Color(0xFF2B261F),
    outgoingMeta = Color(0xFF4F7A63),
    incoming = Color(0xFFE7E0D3),
    onIncoming = Color(0xFF2B261F),
    quote = Color.Black.copy(alpha = 18 / 255f),
    scrim = Color(0x80211A10),
    strength = listOf(Color(0xFFD9485A), Color(0xFFD98A1E), Color(0xFFA5A22E), Color(0xFF22A85B)),
)
