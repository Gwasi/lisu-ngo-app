package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * The pinned glosses: what the reviewer demanded word for word, answered before the model is asked.
 *
 * These are the checks that keep a pin a pin and not a translation. A pin that fired inside a
 * sentence would quietly rewrite sentences the reviewer never pinned, and a pin whose characters
 * drifted one code point would hand back something that looks like the reviewer's gloss in the app
 * and is not it. Both are tested here by code point, not by what the string looks like.
 */
class NewWordsPinTest {

    private val nw20: NewWordsPair get() = NewWords.pairs.first { it.id == "nw-20" }

    /**
     * `nw-10  The next person`, pinned on 28 Nov because the weights that went onto the phone that
     * day dropped the U+A4FD mark the previous build got right. The mark is the entire reason for
     * this pin, so it is asserted by code point: a pin that answers without U+A4FD would hand back
     * the very wrong answer it was added to prevent.
     */
    private val nw10: NewWordsPair get() = NewWords.pairs.first { it.id == "nw-10" }

    /** The reviewer's words, 26 Nov: "'New year' must translated to 'ꓘꓳꓼ ꓫꓵ' no matter what it cost." */
    @Test
    fun pinnedGlossComesBackWhenAskedAlone() {
        assertEquals(nw20.expected, NewWords.pin("New Year"))
        assertEquals(nw20.expected, NewWords.pin("new year"))
        assertEquals(nw20.expected, NewWords.pin("NEW YEAR"))
    }

    /**
     * Typed into a chat bubble a sentence-ending mark gets added to: `New year.` and `New year!`
     * are still the gloss, the same way `matches` forgives the whitespace around a bubble. Nothing
     * else is forgiven -- the punctuation is dropped from the *key*, not from the answer.
     */
    @Test
    fun pinnedGlossSurvivesThePunctuationATypistAdds() {
        for (text in listOf("New year.", "new year!", "  New Year  ", "New year\u2026")) {
            assertEquals(nw20.expected, NewWords.pin(text), text)
        }
    }

    /**
     * The characters themselves. `nw-20`'s expected string was generated from
     * `grammar/new_words_r15.jsonl` as code points, so comparing scalars here is comparing against
     * what the reviewer typed, and a lookalike from a neighbouring block cannot pass.
     */
    @Test
    fun pinnedAnswerIsTheReviewersOwnCodePoints() {
        val pinned = NewWords.pin("New Year") ?: return fail("no pin for 'New Year'")
        // Code points, as Swift's `unicodeScalars` are, not grapheme clusters: this is a check on
        // the characters, so a tone mark counts as the code point it is.
        assertEquals(nw20.expectedCodePoints, NewWords.codePoints(pinned))
        assertEquals(6, NewWords.codePoints(pinned).size)
    }

    @Test
    fun theNextPersonPinKeepsTheMarkItWasPinnedFor() {
        val pinned = NewWords.pin("The next person") ?: return fail("no pin for 'The next person'")
        assertEquals(nw10.expectedCodePoints, NewWords.codePoints(pinned))
        assertTrue(NewWords.codePoints(pinned).contains(0xA4FD), "the U+A4FD mark is missing")
        assertEquals(11, NewWords.codePoints(pinned).size)
        for (text in listOf("the next person.", "  The Next Person  ", "the next person?")) {
            assertEquals(nw10.expected, NewWords.pin(text), text)
        }
        assertNull(NewWords.pin("The next person is here."), "a sentence is not the gloss")
    }

    /**
     * A phrase inside a sentence is a sentence. `New Year is coming.` has to go to the model: a
     * pin that fired on a substring would drop everything after the gloss, which is a worse wrong
     * answer than the one the reviewer complained about.
     */
    @Test
    fun sentencesAreNotPinned() {
        for (text in listOf(
            "New Year is coming.",
            "Merry New Year to you.",
            "We celebrated the new year.",
            "New Year's Day is a holiday.",
        )) {
            assertNull(NewWords.pin(text), text)
        }
    }

    /**
     * Every pinned id must exist among the pairs, and every pair that is pinned must have an
     * English side that resolves back to itself. An id typed wrong here would be a pin that never
     * fires, which reads to the reviewer as the app ignoring them.
     */
    @Test
    fun pinnedIdsResolveAgainstTheBundledPairs() {
        assertTrue(NewWords.pinnedIds.isNotEmpty())
        for (id in NewWords.pinnedIds) {
            val pair = NewWords.pairs.firstOrNull { it.id == id }
                ?: return fail("pinned id $id is not one of the reviewer's pairs")
            assertEquals(pair.expected, NewWords.pin(pair.english), id)
        }
    }

    /**
     * The Android list and the Mac's `grammar/pinned_glossary.jsonl` are two copies of one rule.
     * `pinned.py --check` compares them and this test keeps it honest from the Kotlin side too, so
     * a pin added on one engine cannot ship silently missing from the other.
     */
    @Test
    fun macPinTableHoldsTheSameIdsAsThePhone() {
        val table = Repo.read("grammar/pinned_glossary.jsonl")
        val marker = "\"probe\": \""
        val ids = table.split("\n").filter { it.isNotEmpty() }.mapNotNull { line ->
            val start = line.indexOf(marker)
            if (start < 0) return@mapNotNull null
            val rest = line.substring(start + marker.length)
            val end = rest.indexOf('"')
            if (end < 0) return@mapNotNull null
            rest.substring(0, end)
        }
        assertEquals(ids.toSet(), NewWords.pinnedIds)
    }

    /**
     * The 26 Nov sentences exist on Android as well as in the jsonl, so the self-test measures the
     * same 58 pairs the Mac measures. A Lisu string here would be retyped; the expected characters
     * are read out of the generated pair, which `new_words_source.py --check` verifies against the
     * reviewer's file code point by code point.
     */
    @Test
    fun allReviewerPairsAreOnThePhone() {
        assertEquals(58, NewWords.pairs.size)
        val ids = NewWords.pairs.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (prefix in listOf("nw-", "nw2-")) {
            assertEquals(if (prefix == "nw-") 20 else 11, ids.count { it.startsWith(prefix) })
        }
        val numbered = NewWords.pairs.firstOrNull { it.id == "nw2-01" }
            ?: return fail("the reviewer's numbered sentence is missing")
        assertEquals(26, numbered.expectedCodePoints.size)
        assertTrue(numbered.expected.contains("10"))
    }

    /**
     * A leading digit is not a lowercase sentence start. `Translator` relies on this when it
     * decides whether a block is one of the reviewer's sentences and must go to the model whole,
     * digits and all. Mirrors `NORMALIZE_CASES` in `text_rules.py`.
     */
    @Test
    fun leadingDigitSentenceIsSentAsTyped() {
        val typed = "10 people living in the room."
        assertEquals(typed, TextRules.normalizeInput(typed))
        assertTrue(NewWords.pairs.any { TextRules.normalizeInput(it.english) == typed })
        // The reason for the exception, measured rather than assumed: the general number rule
        // lifts the digit to the front, while the reviewer wrote it in the middle of the Lisu.
        assertEquals(listOf("10", "people living in the room."), Numbers.fragments(typed))
    }

    /**
     * Empty and whitespace-only text must not match a pin. An empty key matching an empty gloss
     * would answer every blank piece with a word.
     */
    @Test
    fun nothingAskedAnswersNothing() {
        assertNull(NewWords.pin(""))
        assertNull(NewWords.pin("   \n "))
        assertNull(NewWords.pin("..."))
    }
}
