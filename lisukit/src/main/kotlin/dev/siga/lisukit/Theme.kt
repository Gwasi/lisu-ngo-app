package dev.siga.lisukit

import kotlin.math.max
import kotlin.math.min

// Themes: five named palettes the app can be set to, and the keys that remember which
// one a person chose.
//
// They live in the library package rather than in the app for two reasons. The raw values
// are what gets written to storage, so a renamed or duplicated one silently loses the
// theme somebody picked, and that is worth a test. And the palettes are just numbers, so
// they can be checked for legibility before a screen ever renders them -- the contrast
// helper below is the difference between a theme that looks lively and one you cannot read.
//
// The app turns these into Compose colors in one place, in the theme support of the UI module.

/**
 * A colour as six hex digits, which is how a palette is written down and how it can be
 * compared. No alpha: every colour in these themes is opaque.
 *
 * Kotlin has no failable constructor, so the Swift `init?` becomes [parse], which returns
 * null for anything that is not a `#RRGGBB` colour rather than throwing: the callers ask
 * "is this a colour?" and the theme table below is the only place where a null is a bug.
 */
data class HexColor(val red: Double, val green: Double, val blue: Double) {

    companion object {
        /** [text] has to be `#` plus six hex digits, exactly as in the Swift original. */
        fun parse(text: String): HexColor? {
            if (!text.startsWith("#")) return null
            // Swift counts grapheme clusters here, so a colour written with a combining
            // character is seven "characters" long to it and must be rejected the same way.
            if (Graphemes.count(text) != 7) return null
            val clusters = Graphemes.clusters(text)
            val parts = DoubleArray(3)
            for (i in 0..2) {
                val offset = 1 + 2 * i
                val pair = clusters[offset] + clusters[offset + 1]
                val byte = pair.toIntOrNull(16) ?: return null
                parts[i] = byte.toDouble() / 255.0
            }
            return HexColor(parts[0], parts[1], parts[2])
        }

        /**
         * WCAG 2.2 relative luminance, the ordinary way to ask "can this text be read on
         * that background". 1.0 means identical colours; 21.0 is black on white.
         */
        fun contrastRatio(first: HexColor, second: HexColor): Double {
            val a = luminance(first)
            val b = luminance(second)
            val higher = max(a, b)
            val lower = min(a, b)
            return (higher + 0.05) / (lower + 0.05)
        }

        private fun luminance(color: HexColor): Double {
            fun channel(value: Double): Double =
                if (value <= 0.04045) value / 12.92 else Math.pow((value + 0.055) / 1.055, 2.4)
            return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
        }
    }
}

/**
 * Every colour one theme needs. The fields are named for the thing they colour, so a
 * half-written palette is a compile error rather than a surprise on screen.
 */
data class ThemePalette(
    val background: HexColor,
    val lisuBubble: HexColor,
    val lisuText: HexColor,
    val yourBubble: HexColor,
    val yourText: HexColor,
    val caption: HexColor,
    val panel: HexColor,
    val panelStroke: HexColor,
    val accent: HexColor,
) {

    /**
     * Text has to clear 4.5 to count as readable body text under WCAG 2.2.
     *
     * The keys are the sentences a failing test prints, so they are part of the contract.
     * Insertion order is kept, the way the Swift dictionary literal is written out.
     */
    fun legibleTextContrast(): Map<String, Double> {
        val white = HexColor(1.0, 1.0, 1.0)
        val out = LinkedHashMap<String, Double>()
        out["lisu answer on its bubble"] = HexColor.contrastRatio(lisuText, lisuBubble)
        out["your text on its bubble"] = HexColor.contrastRatio(yourText, yourBubble)
        out["caption on the chat background"] = HexColor.contrastRatio(caption, background)
        out["button label on the accent"] = HexColor.contrastRatio(white, accent)
        return out
    }

    /**
     * How far the answer bubble stands out from the chat behind it. Below about 1.1 the
     * bubble has no edge any more and the transcript turns into one flat field.
     */
    fun bubbleSeparation(): Double = HexColor.contrastRatio(lisuBubble, background)

    /**
     * The background for text written in white -- the Lisu correction field, which is typed
     * in white so a reviewer can see what they are changing. The sheet behind that field is
     * the theme's own background, which in Solid, Book and Grey is light enough that white
     * text disappears on it, so the field needs its own card. This returns the theme's
     * darkest existing colour that still clears WCAG 4.5 against white rather than inventing
     * a colour the theme tests do not cover; null means the theme has nothing dark enough.
     */
    fun whiteTextBackground(): HexColor? {
        val white = HexColor(1.0, 1.0, 1.0)
        val candidates = listOf(lisuText, lisuBubble, background, panel)
        // maxByOrNull keeps the first of several equally dark colours, which is what Swift's
        // `max(by:)` does, so two palette entries at the same contrast pick the same one on
        // both platforms.
        return candidates
            .filter { HexColor.contrastRatio(white, it) >= 4.5 }
            .maxByOrNull { HexColor.contrastRatio(white, it) }
    }
}

/**
 * Follow whatever the device is set to, light or dark -- the raw values are what get
 * written to storage, so they keep the Swift spellings.
 */
enum class ThemeAppearance(val rawValue: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
}

/**
 * What the floating typing panel is made of. A material blurs whatever scrolls under it;
 * `SOLID` means an opaque fill, which is what the Solid theme is for.
 */
enum class PanelLook(val rawValue: String) {
    ULTRA_THIN("ultraThin"),
    THIN("thin"),
    THICK("thick"),
    SOLID("solid"),
}

enum class AppTheme(val rawValue: String) {
    CLASSIC("classic"),
    SOLID("solid"),
    BOOK("book"),
    COLORFUL("colorful"),
    GREY("grey");

    val id: String
        get() = rawValue

    val label: String
        get() = when (this) {
            CLASSIC -> "Classic"
            SOLID -> "Solid"
            BOOK -> "Book style"
            COLORFUL -> "Colorful"
            GREY -> "Grey"
        }

    /**
     * Classic has no fixed colours at all: it keeps the system's own light and dark
     * palette, which is what most people expect the default to do.
     */
    val palette: ThemePalette?
        get() = when (this) {
            CLASSIC -> null
            SOLID -> ThemePalette(
                background = hex("#14161A"), lisuBubble = hex("#F2F4F7"), lisuText = hex("#14161A"),
                yourBubble = hex("#2F6BE0"), yourText = hex("#FFFFFF"), caption = hex("#8A93A3"),
                panel = hex("#1B1F26"), panelStroke = hex("#2C323C"), accent = hex("#1D5FD1"),
            )
            BOOK -> ThemePalette(
                background = hex("#F7F2E8"), lisuBubble = hex("#E7DAC5"), lisuText = hex("#23201C"),
                yourBubble = hex("#2E2A24"), yourText = hex("#F7F2E8"), caption = hex("#675D4E"),
                panel = hex("#FBF6EC"), panelStroke = hex("#D9CDB8"), accent = hex("#7A4A20"),
            )
            COLORFUL -> ThemePalette(
                background = hex("#FDF8FF"), lisuBubble = hex("#0E7C6B"), lisuText = hex("#FFFFFF"),
                yourBubble = hex("#5B2EDB"), yourText = hex("#FFFFFF"), caption = hex("#525A66"),
                panel = hex("#FFFFFF"), panelStroke = hex("#D9D2F2"), accent = hex("#C33B0B"),
            )
            GREY -> ThemePalette(
                background = hex("#ECECEE"), lisuBubble = hex("#FFFFFF"), lisuText = hex("#22242A"),
                yourBubble = hex("#4B4E55"), yourText = hex("#FFFFFF"), caption = hex("#5A6169"),
                panel = hex("#F5F5F7"), panelStroke = hex("#D4D4D8"), accent = hex("#3A3A40"),
            )
        }

    val appearance: ThemeAppearance
        get() = when (this) {
            CLASSIC -> ThemeAppearance.SYSTEM
            SOLID -> ThemeAppearance.DARK
            BOOK, COLORFUL, GREY -> ThemeAppearance.LIGHT
        }

    val panelLook: PanelLook
        get() = when (this) {
            CLASSIC, GREY -> PanelLook.ULTRA_THIN
            SOLID -> PanelLook.SOLID
            BOOK -> PanelLook.THICK
            COLORFUL -> PanelLook.THIN
        }

    /** Book style is the one theme that changes the letterforms as well as the colours. */
    val serifText: Boolean
        get() = this == BOOK

    companion object {
        /** Where the choice is stored. */
        const val storageKey = "lisu.theme"

        /** Declaration order, which is the order the settings list shows them in. */
        val allCases: List<AppTheme> = AppTheme.entries.toList()

        /**
         * Reading the choice back out of storage. Anything unrecognised becomes Classic, so a
         * stored value written by a different version can never leave the app unstyled.
         */
        fun named(raw: String?): AppTheme =
            raw?.let { r -> allCases.firstOrNull { it.rawValue == r } } ?: CLASSIC

        private fun hex(text: String): HexColor =
            HexColor.parse(text) ?: error("$text is not a #RRGGBB colour")
    }
}
