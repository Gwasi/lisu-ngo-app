package dev.siga.lisukit

import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

// Themes are colours, and colours go wrong silently: a palette that looks lively can be
// unreadable, a renamed key can quietly reset everybody's choice, and two themes can end up
// identical without anybody noticing. These tests are about those four failures.
class ThemeTest {

    /** The same `String(format: "%.2f", ...)` the Swift test messages print, locale pinned. */
    private fun percent(ratio: Double): String = String.format(Locale.ROOT, "%.2f", ratio)

    @Test
    fun theThemesAreTheFiveThatWereAskedFor() {
        assertEquals(
            listOf(AppTheme.CLASSIC, AppTheme.SOLID, AppTheme.BOOK, AppTheme.COLORFUL, AppTheme.GREY),
            AppTheme.allCases,
        )
        assertEquals(
            listOf("Classic", "Solid", "Book style", "Colorful", "Grey"),
            AppTheme.allCases.map { it.label },
        )
    }

    @Test
    fun theStoredKeysAreStableAndUnique() {
        assertEquals(
            listOf("classic", "solid", "book", "colorful", "grey"),
            AppTheme.allCases.map { it.rawValue },
            "these strings are what lives in storage; renaming one loses the choice",
        )
        assertEquals(AppTheme.allCases.size, AppTheme.allCases.map { it.id }.toSet().size)
        assertEquals("lisu.theme", AppTheme.storageKey)
    }

    @Test
    fun anUnrecognisedStoredThemeFallsBackToClassic() {
        assertEquals(AppTheme.BOOK, AppTheme.named("book"))
        assertEquals(AppTheme.CLASSIC, AppTheme.named("nonsense"))
        assertEquals(AppTheme.CLASSIC, AppTheme.named(""))
        assertEquals(AppTheme.CLASSIC, AppTheme.named(null), "no stored value yet is a first launch, not an error")
    }

    @Test
    fun classicIsTheOnlyThemeThatBorrowsThePhonesOwnColours() {
        for (theme in AppTheme.allCases) {
            if (theme == AppTheme.CLASSIC) {
                assertNull(theme.palette, "Classic has no fixed palette")
                assertEquals(ThemeAppearance.SYSTEM, theme.appearance)
            } else {
                assertNotNull(theme.palette, "${theme.rawValue} has to state its own colours")
                assertNotEquals(ThemeAppearance.SYSTEM, theme.appearance)
            }
        }
        assertEquals(
            listOf("solid"),
            AppTheme.allCases.filter { it.appearance == ThemeAppearance.DARK }.map { it.rawValue },
        )
    }

    @Test
    fun everyPaletteCanBeReadAtBodySize() {
        // 4.5:1 is WCAG 2.2 AA for body text. A theme that misses it is decoration, not a theme.
        val failures = mutableListOf<String>()
        for (theme in AppTheme.allCases) {
            val palette = theme.palette ?: continue
            for ((where, ratio) in palette.legibleTextContrast()) {
                if (ratio < 4.5) {
                    failures.add("${theme.rawValue}: $where is ${percent(ratio)}:1")
                }
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    /**
     * The Lisu correction field is typed in white, so every theme has to have a colour dark
     * enough to put it on. Without this check the field silently turns into white-on-white in
     * the light themes -- which is what it looked like before the field had its own card.
     */
    @Test
    fun everyThemeHasADarkEnoughBackgroundForWhiteText() {
        val failures = mutableListOf<String>()
        for (theme in AppTheme.allCases) {
            val palette = theme.palette ?: continue
            val ink = palette.whiteTextBackground()
            if (ink == null) {
                failures.add("${theme.rawValue}: nothing in the palette is dark enough for white text")
                continue
            }
            val ratio = HexColor.contrastRatio(HexColor(1.0, 1.0, 1.0), ink)
            if (ratio < 4.5) {
                failures.add(
                    "${theme.rawValue}: white on rgb(${(ink.red * 255).toInt()},${(ink.green * 255).toInt()}," +
                        "${(ink.blue * 255).toInt()}) is ${percent(ratio)}:1",
                )
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun everyAnswerBubbleStillHasAnEdge() {
        val failures = mutableListOf<String>()
        for (theme in AppTheme.allCases) {
            val palette = theme.palette ?: continue
            val separation = palette.bubbleSeparation()
            if (separation < 1.1) {
                failures.add(
                    "${theme.rawValue}: answer bubble sits ${percent(separation)}:1 against the chat behind it",
                )
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun noTwoThemesAreTheSameColours() {
        val backgrounds = AppTheme.allCases.mapNotNull { it.palette?.background }
        assertEquals(
            backgrounds.size,
            backgrounds.toSet().size,
            "four fixed palettes, four different chats behind them",
        )

        for (theme in AppTheme.allCases) {
            val palette = theme.palette ?: continue
            assertNotEquals(
                palette.lisuBubble,
                palette.yourBubble,
                "${theme.rawValue}: the two sides of a conversation should not look alike",
            )
            assertNotEquals(
                palette.background,
                palette.lisuBubble,
                "${theme.rawValue}: the answer bubble is invisible against this background",
            )
            assertNotEquals(
                palette.accent,
                palette.yourBubble,
                "${theme.rawValue}: the send button and your own bubble are the same colour",
            )
        }
    }

    @Test
    fun bookStyleIsTheOneThemeThatChangesLetterformsToo() {
        for (theme in AppTheme.allCases) {
            assertEquals(theme.serifText, theme == AppTheme.BOOK, theme.rawValue)
        }
        assertEquals(PanelLook.SOLID, AppTheme.SOLID.panelLook)
        assertEquals(PanelLook.THICK, AppTheme.BOOK.panelLook)
        assertEquals(PanelLook.THIN, AppTheme.COLORFUL.panelLook)
        assertEquals(PanelLook.ULTRA_THIN, AppTheme.CLASSIC.panelLook)
        assertEquals(PanelLook.ULTRA_THIN, AppTheme.GREY.panelLook)
    }

    @Test
    fun hexColorsParseAndRejectJunk() {
        val teal = HexColor.parse("#0E7C6B")
        assertNotNull(teal)
        assertEquals(14.0 / 255.0, teal!!.red, 1e-9)
        assertEquals(124.0 / 255.0, teal.green, 1e-9)
        assertEquals(107.0 / 255.0, teal.blue, 1e-9)

        assertNotNull(HexColor.parse("#abcdef"), "lowercase digits are still hex")
        for (junk in listOf("#GGGGGG", "#12345", "#1234567", "0E7C6B", "", "#12 345")) {
            assertNull(HexColor.parse(junk), "$junk is not a colour and should say so")
        }
    }

    @Test
    fun contrastRatioMatchesTheTwoExtremes() {
        val black = HexColor.parse("#000000")!!
        val white = HexColor.parse("#FFFFFF")!!
        assertEquals(21.0, HexColor.contrastRatio(black, white), 0.01)
        assertEquals(21.0, HexColor.contrastRatio(white, black), 0.01, "order should not matter")
        assertEquals(1.0, HexColor.contrastRatio(white, white), 1e-9)
    }
}
