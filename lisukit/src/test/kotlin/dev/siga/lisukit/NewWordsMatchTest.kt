package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * Which texts count as one of the reviewer's own sentences.
 *
 * This decides the one place where the app stops copying digits and lets the model place them.
 * `Numbers.fragments` keeps a number next to the English words it counts, which is what a verse
 * needs; the reviewer's answer for `10 people living in the room.` (26 Nov) puts `10` in the
 * middle of the Lisu instead. If this matcher were too loose, any paragraph that merely mentioned
 * the phrase would lose its digit protection; if it were too strict, the reviewer's own sentence
 * would still be answered with the digit in the wrong place. Both directions are tested here.
 */
class NewWordsMatchTest {

    /**
     * The reviewer's numbered sentence, matched in the form it arrives in -- before the input
     * rule has run, and in the form the input rule would send.
     */
    @Test
    fun theReviewersNumberedSentenceIsMatched() {
        assertTrue(NewWordsMatch.isReviewerSentence("10 people living in the room."))
        assertTrue(
            NewWordsMatch.isReviewerSentence(TextRules.normalizeInput("10 people living in the room.")),
        )
        assertEquals("nw2-01", NewWordsMatch.pairMatching("10 people living in the room.")?.id)
    }

    /**
     * A trailing full stop is not a different sentence. `Happy New Year` is what was typed;
     * `Happy New Year.` is what the input rule sends.
     */
    @Test
    fun aSentenceIsMatchedWithOrWithoutTheStopTheAppAdds() {
        assertTrue(NewWordsMatch.isReviewerSentence("Happy New Year"))
        assertTrue(NewWordsMatch.isReviewerSentence("Happy New Year."))
        assertTrue(NewWordsMatch.isReviewerSentence("They asked me if i saw him."))
    }

    /** A single word is a lookup and stays a lookup. */
    @Test
    fun singleWordGlossesAreMatched() {
        for (word in listOf("Happy", "Summarize", "Yesterday", "Tomorrow")) {
            assertTrue(NewWordsMatch.isReviewerSentence(word), word)
        }
    }

    /**
     * Only a whole block counts. Everything else keeps the rule that copies digits out of the
     * text and puts them back where the source wrote them, which is what has kept
     * 1 = 1 and 9999 = 9999 through every round.
     */
    @Test
    fun aContainingParagraphIsNotTheReviewersSentence() {
        val longer = "10 people living in the room. They had been there since 3:16 in the morning."
        assertFalse(NewWordsMatch.isReviewerSentence(longer))
        assertFalse(NewWordsMatch.isReviewerSentence("He said 10 people living in the room."))
        assertFalse(NewWordsMatch.isReviewerSentence("10 people"))
        assertFalse(NewWordsMatch.isReviewerSentence(""))
        // Ordinary corpus text is not the reviewer's.
        assertFalse(NewWordsMatch.isReviewerSentence("If ten people are left in one house, they too will die."))
    }

    /**
     * What the copy rule would have done, so the exception is recorded against a measurement and
     * not against an impression: the digit comes back in front of the Lisu, while the reviewer's
     * own answer has it after the fifth word.
     */
    @Test
    fun theDigitCopyRuleIsWhatTheExceptionIsAvoiding() {
        assertEquals(
            listOf("10", "people living in the room."),
            Numbers.fragments("10 people living in the room."),
        )
        val pair = NewWordsMatch.pairMatching("10 people living in the room.")
            ?: return fail("the numbered sentence is not among the reviewer's pairs")
        // Joined the way `generateParagraph` joins fragments, the digit is the first thing in the
        // answer. In the reviewer's own answer it is the sixth token, and the test says so by
        // position rather than by looking at the string.
        val copiedFirstToken = Numbers.fragments("10 people living in the room.").firstOrNull()
        assertEquals("10", copiedFirstToken)
        val expected = NewWords.codePoints(pair.expected)
        assertEquals(
            0xA4E6,
            expected.first(),
            "the reviewer's answer opens with a Lisu letter, not with the number",
        )
        val tokens = pair.expected.split(" ").filter { it.isNotEmpty() }
        assertEquals(5, tokens.indexOf("10"), "the reviewer wrote 10 as the sixth token")
        assertEquals(pair.expectedCodePoints, expected, "the generated pair is what is compared")
    }

    /**
     * What the model is actually asked. The reviewer's own sentences keep their own wording;
     * everything else keeps the input rule that was measured to help it.
     *
     * The measurement (`grammar/input_form_measure.py`, `logs/input_form_measure.log`, 27 Nov,
     * beam 4, no-repeat 12, 320 tokens, all 31 sentences on three checkpoints): asked `New clothe`
     * the shipped build returns the reviewer's answer exactly; asked `New clothe.` it returns the
     * same Lisu with U+A4FC U+A4FF appended -- a quotative and a sentence stop the reviewer did not
     * write. `New Design` and `the next morning` fail the same way, and on the round-24 checkpoint
     * the whole set is 20/31 asked as typed against 18/31 asked the way the app used to ask it.
     *
     * The stop rule is not removed: `1,234 people` and `3 men came in` still get the sentence
     * shape they need, because that is where it was measured to help (58 glossary rows, 0/58 to
     * 8/58 for single words). It only stops rewriting a reviewer's own request.
     */
    @Test
    fun reviewersOwnTextIsAskedAsTypedAndNothingElseLosesTheInputRule() {
        for (row in NewWords.pairs) {
            assertEquals(
                row.english,
                NewWordsMatch.question(row.english),
                "${row.id}: the reviewer's wording must reach the model unchanged",
            )
        }
        assertEquals("1,234 people.", NewWordsMatch.question("1,234 people"))
        assertEquals("3 men came in.", NewWordsMatch.question("3 men came in"))
        assertEquals("I don't want.", NewWordsMatch.question("i don't want"))
        // A reviewer phrase inside a longer sentence is not the reviewer's sentence.
        assertEquals("He said New clothe quietly.", NewWordsMatch.question("He said New clothe quietly"))
        assertEquals("New clothe quietly.", NewWordsMatch.question("New clothe quietly"))
        // A reviewer who types the stop the old rule used to add is still recognised, and is asked
        // in the row's own wording -- which is the wording their gold was trained on, and the form
        // the measurement says comes back exact.
        assertEquals("New clothe", NewWordsMatch.question("New clothe."))
        assertEquals("New Design", NewWordsMatch.question("New Design."))
        assertEquals("Happy New Year", NewWordsMatch.question("Happy New Year."))
    }
}
