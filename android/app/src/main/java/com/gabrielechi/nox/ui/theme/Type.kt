package com.gabrielechi.nox.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.gabrielechi.nox.R

// Inter (variable, 100–900, with its display cut for titles) for the interface, as on Windows, macOS and noxft.it;
// JetBrains Mono (variable) for fingerprints and codes. Each weight is an instance of the same file.

@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int, opticalSize: Float) = Font(
    R.font.inter_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opticalSize)),
)

@OptIn(ExperimentalTextApi::class)
private fun mono(weight: Int) = Font(
    R.font.jetbrains_mono_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Inter = FontFamily(inter(400, 14f), inter(500, 14f), inter(600, 14f), inter(700, 14f))
private val InterDisplay = FontFamily(inter(600, 32f), inter(700, 32f), inter(800, 32f))
val JetBrainsMono = FontFamily(mono(400), mono(500), mono(600), mono(700))

private fun style(size: Int, line: Int, weight: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = if (size >= 20) InterDisplay else Inter,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
)

val NoxTypography = Typography(
    displayLarge = style(48, 54, 800, -0.025),
    displayMedium = style(40, 46, 800, -0.025),
    displaySmall = style(34, 40, 800, -0.02),
    headlineLarge = style(30, 36, 800, -0.02),
    headlineMedium = style(26, 32, 700, -0.015),
    headlineSmall = style(22, 28, 700, -0.01),
    titleLarge = style(20, 26, 700, -0.01),
    titleMedium = style(16, 22, 600, -0.01),
    titleSmall = style(15, 20, 600, -0.005),
    bodyLarge = style(16, 23, 400, -0.008),
    bodyMedium = style(14, 20, 400),
    bodySmall = style(13, 18, 400),
    labelLarge = style(15, 20, 600, -0.005),
    labelMedium = style(13, 17, 500),
    labelSmall = style(12, 15, 500),
)

/** Fingerprints and verification codes. */
val FingerprintStyle = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.06.em)
val CodeDigitStyle = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight(700), fontSize = 26.sp, lineHeight = 30.sp)
