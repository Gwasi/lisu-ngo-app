package dev.siga.lisukit

/** One key on the in-app Lisu keyboard. */
data class LisuKeyboardKey(
    /** CLDR position for a letter key, or a name for a special one. Kept so a key can be
     * traced back to the layout it came from. */
    val id: String,
    /** What the key inserts with the shift layer off. Empty for a special key. */
    val base: String = "",
    /** What it inserts with the shift layer on. The CLDR layout leaves several keys
     * unchanged under shift, and those pass the base string here. */
    val shifted: String = base,
    val special: Special? = null,
    /** Width in key units. Space wants more than one; every letter key wants one. */
    val width: Int = 1,
) {
    /** A key that edits the text rather than inserting a character. */
    enum class Special { Shift, Delete }

    /** The legend on the key, for the layer the keyboard is currently in. */
    fun label(shifted: Boolean): String = when (special) {
        Special.Shift -> "⇧"
        Special.Delete -> "⌫"
        null -> if (shifted) this.shifted else base
    }

    /** What a tap on the key puts in the field. A special key inserts nothing. */
    fun output(shifted: Boolean): String =
        if (special != null) "" else if (shifted) this.shifted else base
}

/**
 * The key layout behind the app's in-app Lisu keyboard.
 *
 * The layout is the Unicode CLDR "Lisu (Basic)" keyboard (lis-t-k0-windows), the same one
 * LisuUnicodeKeyboard/build_lisu_layouts.py generates the macOS .keylayout from. Key ids are
 * the CLDR ISO 9995 positions (D02 is the Q row's second key), so a key here can be checked
 * against that source rather than argued about. Keeping one row per hardware row means a
 * reviewer who has used the Lisu layout on a Mac finds the letters where they expect them.
 *
 * Two layers, as on any keyboard: the base layer carries 27 letters, ꓿ among them, and the
 * shifted layer reaches the other 21 -- nineteen of them on their own key, and ꓸ and ꓹ only as
 * the first letter of the digraphs ꓸꓼ and ꓹꓼ that the layout itself produces. Together that is
 * all 48 code points of U+A4D0..U+A4FF, which is what LisuKeyboardTests checks.
 *
 * Nothing outside the reviewer's allowed set is on a key. charset_guard.py states that set in
 * Python for the decoder; [allowedText] is the same list, and a key that emits anything else is
 * a bug the test catches. A keyboard cannot then type a Latin capital, which is the thing that
 * made 191 rehearsal rows get dropped from training and what the guard rejects.
 */
object LisuKeyboard {
    /** The 48 Fraser letters, U+A4D0..U+A4FF. */
    val lisuCodePoints: List<Int> = (0xA4D0..0xA4FF).toList()

    /** Everything besides the 48 letters that a Lisu correction is allowed to contain --
     * the same list `charset_guard.py` gives the decoder as `EXTRA_TEXT`. */
    val allowedText: String =
        "\u02CD\u02D7" +                            // ˍ the low tone mark, ˗ the modifier dash
            "\u2018\u2019\u201C\u201D" +            // curly quotes
            "\u2010\u2011\u2012\u2013\u2014" +      // dashes
            "\u2026" +                              // ellipsis
            " ,.:;?!'\"()-_0123456789*/\\\u00A0"

    /** True when every character of `text` is a Fraser letter or an allowed mark. */
    fun isAllowed(text: String): Boolean {
        val allowed = allowedText.codePoints().toArray().toSet()
        return text.codePoints().allMatch { codePoint ->
            codePoint in 0xA4D0..0xA4FF || allowed.contains(codePoint)
        }
    }

    /**
     * Every key, in the order the rows are drawn. `LisuKeyboardTest` proves these reach
     * all 48 letters and type nothing the guard would reject.
     */
    val rows: List<List<LisuKeyboardKey>> = listOf(
        // The number row. Digits appear in Lisu verses (a verse number, "10 people"), and
        // ‐ (U+2010) sits where the CLDR layout puts it. The CLDR shifted layer of this row
        // is the usual @ # $ % ^ &, and those are not characters a Lisu correction may
        // contain, so the row deliberately does not shift: shift exists here for the
        // letters, not for symbols the decoder would reject.
        listOf(
            LisuKeyboardKey(id = "E01", base = "1"),
            LisuKeyboardKey(id = "E02", base = "2"),
            LisuKeyboardKey(id = "E03", base = "3"),
            LisuKeyboardKey(id = "E04", base = "4"),
            LisuKeyboardKey(id = "E05", base = "5"),
            LisuKeyboardKey(id = "E06", base = "6"),
            LisuKeyboardKey(id = "E07", base = "7"),
            LisuKeyboardKey(id = "E08", base = "8"),
            LisuKeyboardKey(id = "E09", base = "9"),
            LisuKeyboardKey(id = "E10", base = "0"),
            LisuKeyboardKey(id = "E11", base = "\u2010"),                 // ‐
        ),

        // The QWERTY top letter row. ꓿ comes from E12, where the CLDR layout puts it.
        listOf(
            LisuKeyboardKey(id = "E12", base = "\uA4FF"),                 // ꓿
            LisuKeyboardKey(id = "D02", base = "\uA4EA", shifted = "\uA4F9\uA4FC"),  // ꓪ / ꓹꓼ
            LisuKeyboardKey(id = "D03", base = "\uA4F0", shifted = "\uA4F1"),          // ꓰ / ꓱ
            LisuKeyboardKey(id = "D04", base = "\uA4E3", shifted = "\uA4E4"),          // ꓣ / ꓤ
            LisuKeyboardKey(id = "D05", base = "\uA4D4", shifted = "\uA4D5"),          // ꓔ / ꓕ
            LisuKeyboardKey(id = "D06", base = "\uA4EC", shifted = "\uA4FB"),          // ꓬ / ꓻ
            LisuKeyboardKey(id = "D07", base = "\uA4F4", shifted = "\uA4F5"),          // ꓴ / ꓵ
            LisuKeyboardKey(id = "D08", base = "\uA4F2", shifted = "\uA4FE"),          // ꓲ / ꓾
            LisuKeyboardKey(id = "D09", base = "\uA4F3", shifted = "\u02CD"),          // ꓳ / ˍ
            LisuKeyboardKey(id = "D10", base = "\uA4D1", shifted = "\uA4D2"),          // ꓑ / ꓒ
        ),

        // The home row.
        listOf(
            LisuKeyboardKey(id = "C01", base = "\uA4EE", shifted = "\uA4EF"),          // ꓮ / ꓯ
            LisuKeyboardKey(id = "C02", base = "\uA4E2", shifted = "\uA4F8\uA4FC"),  // ꓢ / ꓸꓼ
            LisuKeyboardKey(id = "C03", base = "\uA4D3", shifted = "\uA4F7"),          // ꓓ / ꓷ
            LisuKeyboardKey(id = "C04", base = "\uA4DD", shifted = "\uA4DE"),          // ꓝ / ꓞ
            LisuKeyboardKey(id = "C05", base = "\uA4D6", shifted = "\uA4E8"),          // ꓖ / ꓨ
            LisuKeyboardKey(id = "C06", base = "\uA4E7", shifted = "\uA4FA"),          // ꓧ / ꓺ
            LisuKeyboardKey(id = "C07", base = "\uA4D9", shifted = "\uA4E9"),          // ꓙ / ꓩ
            LisuKeyboardKey(id = "C08", base = "\uA4D7", shifted = "\uA4D8"),          // ꓗ / ꓘ
            LisuKeyboardKey(id = "C09", base = "\uA4E1", shifted = "\uA4F6"),          // ꓡ / ꓶ
            LisuKeyboardKey(id = "C10", base = "\uA4FC", shifted = "\uA4FD"),          // ꓼ / ꓽ
        ),

        // The bottom letter row, with shift at one end and delete at the other, where a
        // hardware keyboard keeps them. ꓜ ꓫ ꓠ ꓟ have no separate shifted form in CLDR.
        listOf(
            LisuKeyboardKey(id = "shift", special = LisuKeyboardKey.Special.Shift),
            LisuKeyboardKey(id = "B01", base = "\uA4DC"),                               // ꓜ
            LisuKeyboardKey(id = "B02", base = "\uA4EB"),                               // ꓫ
            LisuKeyboardKey(id = "B03", base = "\uA4DA", shifted = "\uA4DB"),          // ꓚ / ꓛ
            LisuKeyboardKey(id = "B04", base = "\uA4E6", shifted = "\uA4E5"),          // ꓦ / ꓥ
            LisuKeyboardKey(id = "B05", base = "\uA4D0", shifted = "\uA4ED"),          // ꓐ / ꓭ
            LisuKeyboardKey(id = "B06", base = "\uA4E0"),                               // ꓠ
            LisuKeyboardKey(id = "B07", base = "\uA4DF"),                               // ꓟ
            LisuKeyboardKey(id = "delete", special = LisuKeyboardKey.Special.Delete),
        ),

        // The marks a correction actually needs. ˍ is the low tone mark and carries meaning
        // ("Happy" is ꓗꓛꓲˍ), so it gets its own key as well as its shift-layer position.
        listOf(
            LisuKeyboardKey(id = "tone", base = "\u02CD"),                              // ˍ
            LisuKeyboardKey(id = "dash", base = "\u02D7"),                              // ˗
            LisuKeyboardKey(id = "comma", base = ","),
            LisuKeyboardKey(id = "period", base = "."),
            LisuKeyboardKey(id = "colon", base = ":"),
            LisuKeyboardKey(id = "question", base = "?"),
            LisuKeyboardKey(id = "exclaim", base = "!"),
            LisuKeyboardKey(id = "space", base = " ", width = 3),
        ),
    )

    /** Every key in drawing order. */
    val keys: List<LisuKeyboardKey> get() = rows.flatMap { it }

    /** The code points the two layers can reach, counting the letters inside a digraph. */
    val reachableLisuCodePoints: Set<Int>
        get() {
            val found = mutableSetOf<Int>()
            for (key in keys) {
                for (text in listOf(key.base, key.shifted)) {
                    text.codePoints().forEach { codePoint ->
                        if (codePoint in 0xA4D0..0xA4FF) found.add(codePoint)
                    }
                }
            }
            return found
        }
}
