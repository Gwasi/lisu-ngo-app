package dev.siga.lisukit

// Kotlin has no `enum` namespace like Swift's empty `enum Quotative`, so this file's
// members live on an `object` instead.
//
// Not ported here: Swift's `Quotative.run(_ model:)`, which drives the probes through
// `Translation.translateMeasured` and `ByT5Model`. Those types belong to the model layer
// (ByT5Loader, Decode, Suggestion), not to this file, so the run loop arrives with them.
// Everything below is pure string work and needs no weights.

/**
 * The quotative construction, kept in the package so the phone, this Mac and the tests all
 * ask the same question about the same string.
 *
 * `ꓐꓯˍ ꓡꓳ` is built from its code points rather than typed, because Lisu has lookalikes that
 * are real characters in neighbouring blocks: a marker chosen by eye can be a Javanese, Vai
 * or Yi letter and still look like Lisu in every font.
 *
 *   ꓐ U+A4D0 LISU LETTER BA
 *   ꓯ U+A4EF LISU LETTER AE
 *   ˍ U+02CD MODIFIER LETTER LOW LINE, the 'a' glide
 *   ꓡ U+A4E1 LISU LETTER NA      ┐ the sentence-final auxiliary, the way
 *   ꓳ U+A4F3 LISU LETTER I       ┘ almost 58% of Lisu sentences in this corpus close
 *
 * Corpus evidence for the construction, from `research_quotative.py` over 30,790 aligned
 * pairs: `ꓐꓯ` appears in 89.5% of sentences whose English says say/said/says against a 38.7%
 * base rate, a lift of 2.31x, and 60.6% of them carry this full tail.
 */
object Quotative {

    /** The code points, spelled out so the letters cannot be swapped for lookalikes. */
    val markerCodePoints: List<Int> = listOf(0xA4D0, 0xA4EF, 0x02CD, 0x0020, 0xA4E1, 0xA4F3)

    val marker: String = stringFrom(markerCodePoints)

    /**
     * `ꓐꓯ` on its own. The corpus also uses it without the glide or the final auxiliary --
     * `ꓐꓯ ꓗꓷˍ ꓡꓳ` for a finished action, for instance -- so this measures the weaker claim.
     */
    val quotePairCodePoints: List<Int> = listOf(0xA4D0, 0xA4EF)

    val quotePair: String = stringFrom(quotePairCodePoints)

    fun carries(answer: String): Boolean = answer.contains(marker)

    fun carriesQuotePair(answer: String): Boolean = answer.contains(quotePair)

    /**
     * One probe for each subject the rule names. The quoted form is deliberate: the corpus
     * carries the marker in 72.6% of pairs whose English has `said` plus a quotation, against
     * 20.5% of the pairs with "nothing" in them, and those two are different constructions.
     */
    val probes: List<QuotativeProbe> = listOf(
        QuotativeProbe(label = "he said", english = "He said, \"Come here.\""),
        QuotativeProbe(label = "she said", english = "She said, \"I do not know.\""),
        QuotativeProbe(label = "they said", english = "They said, \"We are glad.\""),
        QuotativeProbe(label = "the person said", english = "The person said, \"I am waiting.\""),
        QuotativeProbe(label = "Jesus said", english = "Jesus said, \"Follow me.\""),
        QuotativeProbe(label = "God said", english = "God said, \"Let there be light.\""),
    )

    /**
     * A sentence with no saying verb. A marker that appears everywhere is not a marker, so the
     * count is only worth reporting next to this one.
     */
    val control: QuotativeProbe = QuotativeProbe(
        label = "control",
        english = "The servant opened the door.",
    )

    /**
     * One line for a log or a self-test report: how many saying probes carry the marker, and
     * whether the control gained one it should not have.
     */
    fun summary(results: List<QuotativeResult>): String {
        val carrying = results.count { it.carriesMarker }
        val pairOnly = results.count { !it.carriesMarker && it.carriesQuotePair }
        val controls = results.filter { it.probe == control }
        val wrong = controls.count { it.carriesMarker }
        return "quotative $carrying/${results.count()} carry $marker, " +
            "$pairOnly more carry $quotePair without the full tail, " +
            "$wrong control sentences gained a marker they should not have"
    }

    private fun stringFrom(codePoints: List<Int>): String {
        val builder = StringBuilder()
        for (codePoint in codePoints) builder.appendCodePoint(codePoint)
        return builder.toString()
    }
}

/** One English sentence that names someone doing the saying. */
data class QuotativeProbe(val label: String, val english: String)

/** What one probe came back with, and whether the answer carries the construction. */
data class QuotativeResult(
    val probe: QuotativeProbe,
    val answer: String,
    val carriesMarker: Boolean,
    val carriesQuotePair: Boolean,
    val outputTokens: Int,
)
