package io.github.vlukyanets.lemonflow.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.AppFont

// Colours of the launcher icon: navy, lemon, leaf.
private val Navy = Color(0xFF14185C)
private val NavyLight = Color(0xFF2E3485)
private val Lemon = Color(0xFFFFC414)
private val LemonPale = Color(0xFFFFF3CF)
private val Leaf = Color(0xFF2A9A50)
private val LeafLight = Color(0xFF47C46F)
private val Rind = Color(0xFFD98C00)

// Material 3 baseline backgrounds, repeated as window_background in res/values(-night)/colors.xml.
private val WindowLight = Color(0xFFFEF7FF)
private val WindowDark = Color(0xFF141218)

private val LightColors = lightColorScheme(
    background = WindowLight,
    primary = Navy,
    onPrimary = Color.White,
    primaryContainer = LemonPale,
    onPrimaryContainer = Navy,
    secondary = Leaf,
    onSecondary = Color.White,
    tertiary = Rind,
    onTertiary = Color.White,
)

private val DarkColors = darkColorScheme(
    background = WindowDark,
    primary = Lemon,
    onPrimary = Navy,
    primaryContainer = NavyLight,
    onPrimaryContainer = LemonPale,
    secondary = LeafLight,
    onSecondary = Navy,
    tertiary = Lemon,
    onTertiary = Navy,
)

/**
 * OpenDyslexic (SIL OFL 1.1, bundled unmodified in res/font). Medium text (500) falls back to
 * Regular, semibold and heavier to Bold.
 */
private val OpenDyslexic = FontFamily(
    Font(R.font.opendyslexic_regular, FontWeight.Normal),
    Font(R.font.opendyslexic_bold, FontWeight.Bold),
)

private val DefaultTypography = Typography()

/** Material's type scale in another family: same sizes, line heights and weights. */
private fun Typography.inFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

private val DyslexicTypography = DefaultTypography.inFamily(OpenDyslexic)

@Composable
fun LemonFlowTheme(font: AppFont, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        typography = if (font == AppFont.OPEN_DYSLEXIC) DyslexicTypography else DefaultTypography,
        content = content,
    )
}
