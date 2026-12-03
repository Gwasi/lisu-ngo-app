package dev.siga.lisuapp

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.siga.lisukit.AppTheme
import dev.siga.lisukit.HexColor
import dev.siga.lisukit.PanelLook
import dev.siga.lisukit.ThemeAppearance

/**
 * The one place where a theme's numbers become Compose colors.
 *
 * The palette itself lives in LisuKit, where it is tested for legibility and for not being a copy
 * of another theme. Everything here is translation: hex to `Color`, and for Classic no colours of
 * its own at all -- the phone's own light or dark palette instead, which is what a default is
 * supposed to do.
 */
data class ThemeColors(
    val background: Color,
    val lisuBubble: Color,
    val lisuText: Color,
    val yourBubble: Color,
    val yourText: Color,
    val caption: Color,
    val panel: Color,
    val panelStroke: Color,
    val accent: Color,
)

/** The text a theme wants. Book style is the only one that changes letterforms. */
data class ThemeTypography(val serif: Boolean)

/**
 * The Lisu correction field is written in white, which means it cannot sit on the sheet's own
 * background: in Solid, Book and Grey that is light enough for white text to vanish. So the field
 * gets a card in the theme's darkest colour that still clears WCAG 4.5 against white. Classic has
 * no palette, so it takes one dark ink that reads the same whether the phone is in light or dark
 * mode -- the same ink iOS falls back to.
 */
data class FieldColors(val text: Color, val background: Color)

private fun HexColor.toColor(): Color = Color(red = red.toFloat(), green = green.toFloat(), blue = blue.toFloat())

fun AppTheme.colors(systemDark: Boolean): ThemeColors {
    val observed = palette
    if (observed == null) {
        // Classic has no palette of its own, so it takes the phone's light or dark system
        // colours -- what `Color(.systemBackground)` resolves to on iOS.
        return if (systemDark) {
            ThemeColors(
                background = Color(0xFF000000),
                lisuBubble = Color(0xFF1C1C1E),
                lisuText = Color(0xFFFFFFFF),
                yourBubble = Color(0xFF0A84FF),
                yourText = Color(0xFFFFFFFF),
                caption = Color(0xFF8E8E93),
                panel = Color(0xFF000000),
                panelStroke = Color(0x598E8E93),
                accent = Color(0xFF0A84FF),
            )
        } else {
            ThemeColors(
                background = Color(0xFFFFFFFF),
                lisuBubble = Color(0xFFF2F2F7),
                lisuText = Color(0xFF000000),
                yourBubble = Color(0xFF007AFF),
                yourText = Color(0xFFFFFFFF),
                caption = Color(0xFF8E8E93),
                panel = Color(0xFFFFFFFF),
                panelStroke = Color(0x598E8E93),
                accent = Color(0xFF007AFF),
            )
        }
    }
    return ThemeColors(
        background = observed.background.toColor(),
        lisuBubble = observed.lisuBubble.toColor(),
        lisuText = observed.lisuText.toColor(),
        yourBubble = observed.yourBubble.toColor(),
        yourText = observed.yourText.toColor(),
        caption = observed.caption.toColor(),
        panel = observed.panel.toColor(),
        panelStroke = observed.panelStroke.toColor(),
        accent = observed.accent.toColor(),
    )
}

fun AppTheme.fieldColors(): FieldColors {
    val ink = palette?.whiteTextBackground() ?: HexColor(red = 0.11, green = 0.12, blue = 0.14)
    return FieldColors(text = Color.White, background = ink.toColor())
}

/** The theme's appearance, applied to the whole window. */
fun AppTheme.forcesDark(): Boolean = appearance == ThemeAppearance.DARK

fun AppTheme.forcesLight(): Boolean = appearance == ThemeAppearance.LIGHT

/** The floating panel's body: a theme changes it by material, not only by colour. */
fun AppTheme.panelIsOpaque(): Boolean = panelLook == PanelLook.SOLID

val LocalThemeColors: ProvidableCompositionLocal<ThemeColors> = compositionLocalOf {
    ThemeColors(
        background = Color(0xFF14161A),
        lisuBubble = Color(0xFF1C1F24),
        lisuText = Color(0xFFFFFFFF),
        yourBubble = Color(0xFF0A84FF),
        yourText = Color(0xFFFFFFFF),
        caption = Color(0xFF8E8E93),
        panel = Color(0xFF14161A),
        panelStroke = Color(0x598E8E93),
        accent = Color(0xFF0A84FF),
    )
}

val LocalAppTheme: ProvidableCompositionLocal<AppTheme> = compositionLocalOf { AppTheme.CLASSIC }

/**
 * The saved theme, from the same key-value store the contributor name uses. Reading it here rather
 * than in each screen is what keeps a theme change from applying to one screen and not the next.
 */
@Composable
fun ThemeScope(theme: AppTheme, content: @Composable () -> Unit) {
    val systemDark = isSystemInDarkTheme()
    val dark = when {
        theme.forcesDark() -> true
        theme.forcesLight() -> false
        else -> systemDark
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalAppTheme provides theme,
        LocalThemeColors provides theme.colors(dark),
        content = content,
    )
}
