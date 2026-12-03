package dev.siga.lisukit

import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The reviewer's sentences, checked as characters before any model is asked to produce them.
 *
 * `NewWords.pairs` is generated from `grammar/new_words_r15.jsonl`, `grammar/new_words_r21.jsonl`
 * and `grammar/new_words_r22.jsonl` by `mlx/new_words_source.py`, so these tests are the guard on
 * that generation: the expected answers have to be Fraser Lisu and nothing else, because a
 * lookalike in a neighbouring block (Vai, Yi, Javanese) renders as a plausible letter and would
 * then be trained, tested and shipped without anyone seeing it.
 */
class NewWordsCheckTest {
    /** Fraser Lisu: the block, and not the Lisu Supplement. Nothing in this corpus uses U+11FB0. */
    private val lisuBlock: IntRange = 0xA4D0..0xA4FF

    /**
     * What may sit inside Lisu writing: the glide modifiers, digits, and ordinary punctuation.
     * An ASCII *letter* is never on this list; in this corpus one is a mistyped key, not a word.
     */
    private val allowedBesideLisu: Set<Int> = setOf(
        0x0020, 0x0021, 0x0022, 0x0027, 0x0028, 0x0029, 0x002C, 0x002D, 0x002E, 0x003A, 0x003B,
        0x003D, 0x003F, 0x00A0, 0x02CD, 0x02BC, 0x2010, 0x2013, 0x2014, 0x2018, 0x2019, 0x201C,
        0x201D, 0x2026,
    ) + (0x0030..0x0039).toSet()

    @Test
    fun thePairsAreTheRowsTheReviewerTyped() {
        assertEquals(58, NewWords.pairs.size, "20 on 25 Nov, 11 more on 26 Nov, 27 more on 27 Nov")
        val ids = NewWords.pairs.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "an id used twice would hide a row")
        val inReviewersOrder =
            (1..20).map { String.format(Locale.ROOT, "nw-%02d", it) } +
                (1..11).map { String.format(Locale.ROOT, "nw2-%02d", it) } +
                (1..27).map { String.format(Locale.ROOT, "nw3-%02d", it) }
        assertEquals(inReviewersOrder, ids, "the rows are read in the order the reviewer wrote them")
        for (pair in NewWords.pairs) {
            assertTrue(pair.english.isNotEmpty(), "${pair.id} has no English")
            assertTrue(pair.expected.isNotEmpty(), "${pair.id} has no Lisu")
        }
    }

    @Test
    fun everyExpectedAnswerIsLisuAndOrdinaryPunctuation() {
        val offenders = ArrayList<String>()
        for (pair in NewWords.pairs) {
            var lisuLetters = 0
            for (value in NewWords.codePoints(pair.expected)) {
                if (value in lisuBlock) {
                    lisuLetters += 1
                    continue
                }
                if (allowedBesideLisu.contains(value)) continue
                offenders.add(
                    "${pair.id} ${pair.english}: U+${String.format(Locale.ROOT, "%04X", value)} " +
                        "(${NewWords.codePointString(pair.expected)})",
                )
            }
            if (lisuLetters == 0) {
                offenders.add("${pair.id} ${pair.english}: no Lisu letter at all")
            }
        }
        assertEquals(emptyList<String>(), offenders, offenders.joinToString("\n"))
    }

    @Test
    fun theDesignGlossStillCarriesTheHyphenTheReviewerTyped() {
        // One reviewer row spells its gloss with U+2010 HYPHEN rather than the ASCII hyphen. That is
        // what was typed, and it is what the model was taught; a repair that "helpfully" normalized
        // it would give the model two targets for one English word.
        val design = NewWords.pairs.firstOrNull { it.english == "Design" }
            ?: return fail("no Design row in NewWords.pairs")
        assertTrue(
            NewWords.codePoints(design.expected).contains(0x2010),
            "U+2010 as typed: ${NewWords.codePointString(design.expected)}",
        )
    }
}
