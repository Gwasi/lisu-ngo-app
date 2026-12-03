package dev.siga.lisukit

/**
 * Which texts are one of the reviewer's own sentences.
 *
 * Two places in the app have to know this, and they had been deciding it in two different ways:
 *
 *   * the pinned glosses ([NewWords.pin]) answer a lookup before the model is asked;
 *   * the number rule in `Translator.generateParagraph` copies digits out of a text and rejoins
 *     them where the *English* wrote them, which is right for a verse -- `He lived 130 years.`
 *     keeps 130 next to the words it counts -- and wrong for a sentence the reviewer wrote by
 *     hand. Their answer for `10 people living in the room.` (26 Nov) puts `10` in the middle of
 *     the Lisu, after `ꓞꓳ` and before `ꓪ`; copying the digit would put it in front of everything.
 *     Such a sentence therefore goes to the model whole, digit included, and the model learns
 *     the position from the reviewer's own answer instead of having it overridden here.
 *
 * The match is exact: a whole block, compared as typed and as [TextRules.normalizeInput] would
 * send it, because the normalization happens later, inside `Translation.translateMeasured`. A
 * longer passage that happens to contain one of these sentences is not one of these sentences,
 * and keeps the digit-copying rule that has protected 1 = 1 and 9999 = 9999.
 */
object NewWordsMatch {
    /**
     * The reviewer's pair this whole text is, or null if it is not one of theirs.
     *
     * Compared both ways. A block arrives here exactly as the source wrote it --
     * [TextRules.normalizeInput] has not run yet, it runs later inside
     * `Translation.translateMeasured` -- so `Happy New Year` and `Happy New Year.` are the same
     * sentence to a reviewer and different strings here. Exact match first, then the two sides
     * after the input rule; a single word matches only itself, because the rule leaves a single
     * word alone.
     */
    fun pairMatching(text: String): NewWordsPair? {
        val asked = TextRules.normalizeInput(text)
        for (pair in NewWords.pairs) {
            if (pair.english == text) return pair
            if (TextRules.normalizeInput(pair.english) == asked) return pair
        }
        return null
    }

    /** Whether a block of text is exactly one of the reviewer's sentences. */
    fun isReviewerSentence(text: String): Boolean = pairMatching(text) != null

    /**
     * The string to put in front of the model.
     *
     * The reviewer's own wording, unchanged, for their own sentences; [TextRules.normalizeInput]
     * for everything else. The rule that adds a full stop exists because a bare fragment is out
     * of distribution for a model trained on 27,684 complete sentences, 99.3% of which end in
     * `꓿` -- measured on 58 glossary rows, sending a single word as typed moved agreement from
     * 0/58 to 8/58. For the reviewer's rows the same rule was measured backwards: `New clothe`
     * comes back exact, `New clothe.` comes back with `ꓼ` and `꓿` appended, and their gold has
     * neither (27 Nov). The stop asks for a sentence; several of their rows are glosses, not
     * sentences, and a gloss does not want one.
     */
    fun question(text: String): String {
        val pair = pairMatching(text) ?: return TextRules.normalizeInput(text)
        // The row's own English. Typing `New clothe.` is asked as `New clothe`, which is the
        // wording the reviewer's answer was trained on -- less rewriting than the rule this
        // replaces, not more.
        return pair.english
    }
}
