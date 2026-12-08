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

// Manrope (variable, 200–800) for the interface, JetBrains Mono (variable) for fingerprints and codes. Each weight
// is an instance of the same file: the variation must always be set, the file's default instance is the lightest.

@OptIn(ExperimentalTextApi::class)
private fun manrope(weight: Int) = Font(
    R.font.manrope_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

@OptIn(ExperimentalTextApi::class)
private fun mono(weight: Int) = Font(
    R.font.jetbrains_mono_variable,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

val Manrope = FontFamily(manrope(400), manrope(500), manrope(600), manrope(700), manrope(800))
val JetBrainsMono = FontFamily(mono(400), mono(500), mono(600), mono(700))

private fun style(size: Int, line: Int, weight: Int, tracking: Double = 0.0) = TextStyle(
    fontFamily = Manrope,
    fontWeight = FontWeight(weight),
    fontSize = size.sp,
    lineHeight = line.sp,
    letterSpacing = tracking.em,
)

val NoxTypography = Typography(
    displayLarge = style(48, 54, 800, -0.03),
    displayMedium = style(40, 46, 800, -0.03),
    displaySmall = style(34, 40, 800, -0.025),
    headlineLarge = style(30, 36, 800, -0.02),
    headlineMedium = style(26, 32, 700, -0.02),
    headlineSmall = style(22, 28, 700, -0.015),
    titleLarge = style(20, 26, 700, -0.01),
    titleMedium = style(16, 22, 700, -0.005),
    titleSmall = style(14, 20, 700),
    bodyLarge = style(16, 23, 500),
    bodyMedium = style(14, 20, 500),
    bodySmall = style(12, 16, 500, 0.005),
    labelLarge = style(15, 20, 700, 0.0),
    labelMedium = style(12, 16, 700, 0.02),
    labelSmall = style(11, 14, 700, 0.04),
)

/** Fingerprints and verification codes. */
val FingerprintStyle = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight(600), fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = 0.06.em)
val CodeDigitStyle = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight(700), fontSize = 26.sp, lineHeight = 30.sp)
