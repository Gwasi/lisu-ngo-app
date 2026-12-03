package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests on the quotative construction itself: the letters, and the probes that ask for them.
 * These are not model tests -- they pass without weights -- and they exist because the whole
 * claim rests on six characters that have plausible lookalikes elsewhere in Unicode.
 *
 * The Swift suite's last test (`testTheBundledWeightsCarryTheMarkerOnTheSubjectsTheRuleNames`)
 * is not ported: it loads ByT5 weights through ByT5Loader and Translation, which are not part
 * of these files.
 */
class QuotativeTest {

    @Test
    fun markerIsBuiltFromTheLettersItClaims() {
        assertEquals(listOf(0xA4D0, 0xA4EF, 0x02CD, 0x0020, 0xA4E1, 0xA4F3), Quotative.markerCodePoints)
        // Copied out of the corpus, not typed by hand.
        val fromTheCorpus = "ꓐꓯˍ ꓡꓳ"
        assertEquals(fromTheCorpus, Quotative.marker)
        assertEquals("ꓐꓯ", Quotative.quotePair)
    }

    @Test
    fun noCharacterOfTheMarkerBelongsToAnotherScript() {
        // A one-byte slip in a Lisu letter lands on a real character somewhere else -- U+A4E6
        // and U+A9A6 differ by one byte -- so the block is checked character by character.
        var index = 0
        while (index < Quotative.marker.length) {
            val value = Quotative.marker.codePointAt(index)
            index += Character.charCount(value)
            val allowed = value == 0x0020 || // the space between them
                value == 0x02CD || // the 'a' glide, legitimately outside the block
                (value in 0xA4D0..0xA4FF) // the Lisu block
            assertTrue(allowed, "U+${value.toString(16)} is not a Lisu character")
        }
    }

    @Test
    fun carriesDistinguishesTheFullTailFromTheBareMarker() {
        val full = "ꓬꓲ ꓡꓰ꓾ ꓥꓪ ꓔꓯ ꓛꓳ ꓡꓯ꓾ ꓐꓯˍ ꓡꓳ꓿" // Jesus said, "Follow me."
        val barePast = "ꓬꓲ ꓡꓰ꓾ ꓐꓯ ꓗꓷˍ ꓡꓳ꓿" // the reviewer's past shape
        val none = "ꓣꓱꓽ ꓙ ꓢꓴ ꓠꓬ ꓗ ꓘꓶ ꓒꓴ ꓖꓶˍ ꓡꓳ꓿" // the servant opened the door
        assertTrue(Quotative.carries(full))
        assertFalse(Quotative.carries(barePast))
        assertTrue(Quotative.carriesQuotePair(barePast)) // weaker claim, still true
        assertFalse(Quotative.carriesQuotePair(none))
        assertFalse(Quotative.carries(none))
    }

    @Test
    fun probesCoverEverySubjectTheRuleNames() {
        val labels = Quotative.probes.map { it.label }
        for (subject in listOf("he said", "she said", "they said", "the person said", "Jesus said", "God said")) {
            assertTrue(labels.contains(subject), "no probe for $subject")
        }
        for (probe in Quotative.probes) {
            assertTrue(probe.english.lowercase().contains("said"), probe.english)
        }
        assertFalse(Quotative.control.english.lowercase().contains("said"))
    }

    @Test
    fun summaryCountsTheMarkerAndTheControlSeparately() {
        fun result(probe: QuotativeProbe, answer: String) = QuotativeResult(
            probe = probe,
            answer = answer,
            carriesMarker = Quotative.carries(answer),
            carriesQuotePair = Quotative.carriesQuotePair(answer),
            outputTokens = 12,
        )
        val said = Quotative.probes[0]
        val results = listOf(
            result(said, "ꓬꓲ ꓡꓰ꓾ ꓕꓱ ꓗꓪ ꓡꓯ꓾ ꓐꓯˍ ꓡꓳ꓿"), // carries it
            result(Quotative.probes[1], "ꓬꓲ ꓡꓰ꓾ ꓐꓯ ꓖꓶˍ ꓡꓳ꓿"), // bare marker only
            result(Quotative.control, "ꓣꓱꓽ ꓙ ꓢꓴ ꓠꓬ ꓗ ꓘꓶ ꓒꓴ ꓖꓶˍ ꓡꓳ꓿"), // no marker, correctly
        )
        val summary = Quotative.summary(results)
        assertTrue(summary.contains("1/3"), summary)
        assertTrue(summary.contains("1 more carry"), summary)
        assertTrue(summary.contains("0 control sentences gained"), summary)
    }
}
