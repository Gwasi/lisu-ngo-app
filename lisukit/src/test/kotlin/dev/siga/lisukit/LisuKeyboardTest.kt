package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The key layout for the app's in-app Lisu keyboard.
 *
 * Two things have to stay true as the layout is edited, and both are cheap to prove here
 * rather than by looking at a phone: every one of the 48 Fraser letters can be reached in
 * two taps or fewer, and no key can type a character the training guard rejects. A keyboard
 * that could type a Latin capital would let a reviewer write a correction that is then
 * dropped -- the exact failure that cost 191 rehearsal rows in rounds 35 to 37.
 */
class LisuKeyboardTest {

    @Test
    fun everyFraserLetterIsReachable() {
        val reachable = LisuKeyboard.reachableLisuCodePoints
        val missing = LisuKeyboard.lisuCodePoints.filter { !reachable.contains(it) }
        assertTrue(missing.isEmpty(),
            "letters nobody can type: ${missing.joinToString(" ") { "U+%04X".format(it) }}")
        assertEquals(48, reachable.size)
    }

    /**
     * No key types something the decoder's charset guard would reject. `allowedText` is the
     * same list `charset_guard.py` hands the decoder, so this test is Android's half of
     * that rule.
     */
    @Test
    fun noKeyCanTypeACharacterTheGuardRejects() {
        for (key in LisuKeyboard.keys) {
            for (text in listOf(key.base, key.shifted)) {
                if (text.isEmpty()) continue
                assertTrue(LisuKeyboard.isAllowed(text),
                    "${key.id} types ${text.escapePrinted}, which is not allowed Lisu")
            }
        }
    }

    /**
     * Latin letters are the specific thing that must be impossible: they are what the guard
     * dropped rows for, and a keyboard with a Latin "B" on it would put them back.
     */
    @Test
    fun noKeyTypesALatinLetter() {
        for (key in LisuKeyboard.keys) {
            for (text in listOf(key.base, key.shifted)) {
                assertFalse(text.codePoints().anyMatch { codePoint ->
                    codePoint < 128 && Character.isLetter(codePoint)
                }, "${key.id} types a Latin letter: ${text.escapePrinted}")
            }
        }
    }

    /** A key with nothing on it is a key nobody can find. */
    @Test
    fun everyKeyShowsSomething() {
        for (key in LisuKeyboard.keys) {
            assertFalse(key.label(false).isEmpty(), "${key.id} has no legend")
            assertFalse(key.label(true).isEmpty(), "${key.id} has no legend when shifted")
        }
    }

    /**
     * Which letter keys CLDR leaves alone under shift: ꓿, ꓜ, ꓫ, ꓠ and ꓟ have no shifted
     * form. If an edit drops a shifted form from another key, the letters it carried become
     * untypeable, and the 48-letter test above only catches that if some other key happens to
     * cover for it, so the unchanged set is pinned here. Digits and punctuation are unchanged
     * under shift on purpose: their CLDR shift forms are # and @ and the rest, which a Lisu
     * correction may not contain.
     */
    @Test
    fun onlyTheFiveLettersCLDRLeavesAloneAreUnchangedUnderShift() {
        val letterKeys = LisuKeyboard.keys.filter { key ->
            key.special == null &&
                key.base.codePoints().anyMatch { codePoint -> codePoint in 0xA4D0..0xA4FF }
        }
        assertEquals(27, letterKeys.size, "the base layer should carry 27 letters")
        val unchanged = letterKeys.filter { it.shifted == it.base }
        assertEquals(listOf("E12", "B01", "B02", "B06", "B07"), unchanged.map { it.id },
            "letter keys unchanged under shift should be only the ones CLDR leaves alone")
    }

    @Test
    fun oneShiftKeyAndOneDeleteKey() {
        assertEquals(1, LisuKeyboard.keys.count { it.special == LisuKeyboardKey.Special.Shift })
        assertEquals(1, LisuKeyboard.keys.count { it.special == LisuKeyboardKey.Special.Delete })
    }

    @Test
    fun keyIdsAreUnique() {
        val ids = LisuKeyboard.keys.map { it.id }
        assertEquals(ids.toSet().size, ids.size, "two keys share an id")
    }

    /**
     * Ten keys across is what fits a phone at a tappable size; the number row and the space
     * row are allowed one extra unit. Widening a row past this makes the keys unreadable.
     */
    @Test
    fun noRowIsWiderThanThePhoneCanShow() {
        LisuKeyboard.rows.forEachIndexed { index, row ->
            val units = row.sumOf { it.width }
            assertTrue(units <= 12, "row $index is $units keys wide")
            assertFalse(row.isEmpty(), "row $index has no keys")
        }
    }

    /**
     * The tone mark is the mark a Lisu correction most often needs, and it is easy to lose
     * when a layout is edited.
     */
    @Test
    fun theLowToneMarkHasItsOwnKey() {
        assertTrue(LisuKeyboard.keys.any { it.id == "tone" && it.base == "ˍ" })
        assertTrue(LisuKeyboard.isAllowed("ˍ"))
    }
    /**
     * The layout is only trustworthy if it is the CLDR one, so the shapes that a reviewer
     * recognises are pinned: five hardware rows, the space key wide, and the digraphs the
     * Mac layout produces.
     */
    @Test
    fun theRowsMatchTheMacLayout() {
        assertEquals(5, LisuKeyboard.rows.size)
        assertEquals(11, LisuKeyboard.rows[0].size, "the number row keeps ‐ where CLDR puts it")
        assertEquals(10, LisuKeyboard.rows[1].size, "the Q row")
        assertEquals(10, LisuKeyboard.rows[2].size, "the home row")
        assertEquals(9, LisuKeyboard.rows[3].size, "shift, seven letters, delete")
        assertEquals(8, LisuKeyboard.rows[4].size, "the marks row")
        assertEquals(3, LisuKeyboard.keys.last { it.id == "space" }.width)
        val digraphs = LisuKeyboard.keys.map { it.shifted }.filter { Graphemes.count(it) == 2 }
        assertEquals(listOf("\uA4F8\uA4FC", "\uA4F9\uA4FC"), digraphs.sorted(),
            "only the two CLDR digraphs reach ꓸ and ꓹ")
    }

    /** Shift and delete edit the text; they never insert one. */
    @Test
    fun specialKeysInsertNothingButShowAGlyph() {
        val shift = LisuKeyboard.keys.first { it.special == LisuKeyboardKey.Special.Shift }
        val delete = LisuKeyboard.keys.first { it.special == LisuKeyboardKey.Special.Delete }
        assertEquals("", shift.output(false))
        assertEquals("", shift.output(true))
        assertEquals("", delete.output(true))
        assertEquals("⇧", shift.label(false))
        assertEquals("⌫", delete.label(true))
    }

    /** A letter key's legend is the character it types, for the layer the keyboard is in. */
    @Test
    fun aLetterKeyLabelsTheCharacterItTypes() {
        val key = LisuKeyboard.keys.first { it.id == "D02" }
        assertEquals("ꓪ", key.label(false))
        assertEquals("ꓹꓼ", key.label(true))
        assertEquals("ꓪ", key.output(false))
        assertEquals("ꓹꓼ", key.output(true))
    }
}

/**
 * Code points rather than glyphs, so a failing key can be named in a test log without
 * the glyph being the thing the reader has to squint at.
 */
private val String.escapePrinted: String
    get() = codePoints().toArray().toList().joinToString(" ") { "U+%04X".format(it) }
