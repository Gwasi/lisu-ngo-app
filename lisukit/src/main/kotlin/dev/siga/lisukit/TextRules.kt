package dev.siga.lisukit

import java.util.Locale

// The text rules that sit around the model, ported from mlx/decode_mlx.py,
// which in turn copied them from translate.py -- the pipeline the phone app
// already talks to. If the Kotlin build and the served model disagree here, the
// model sees different bytes and the Lisu comes out different, so these are
// tested against Python output rather than eyeballed.
//
// Two details decide whether a port matches Python:
//
//   * `text.split()` with no argument splits on Unicode whitespace, which is a
//     specific set of code points (Py_UNICODE_ISSPACE), not "any invisible
//     character". U+00A0 and U+2028 are in it; U+200B is not.
//   * Python strings are sequences of code points, not grapheme clusters. Swift
//     iterates a String by grapheme cluster, so everything below works on
//     unicodeScalars -- and here on code points. A base letter plus a combining
//     mark is two characters to Python and must stay two here, so this file does
//     not use Graphemes: counting clusters would be the wrong count on purpose.
object TextRules {

    /** The Lisu sentence-final marker, the one rule that keys on a character. */
    const val sentenceEnd: Char = '\uA4FF' // ꓿

    internal fun isWhitespace(codePoint: Int): Boolean = when (codePoint) {
        in 0x09..0x0D, in 0x1C..0x20, 0x85, 0xA0, 0x1680,
        in 0x2000..0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> false
    }

    /** Python str.isalpha(): general categories Lu, Ll, Lt, Lm, Lo. */
    internal fun isAlpha(codePoint: Int): Boolean = Character.isLetter(codePoint)

    private fun isDecimalDigit(codePoint: Int): Boolean = Character.isDigit(codePoint)

    /** The code points of [text], which is what Swift's `unicodeScalars` walks. */
    private fun codePoints(text: String): List<Int> {
        val out = ArrayList<Int>()
        var index = 0
        while (index < text.length) {
            val codePoint = text.codePointAt(index)
            out.add(codePoint)
            index += Character.charCount(codePoint)
        }
        return out
    }

    private fun stringOf(codePoints: List<Int>): String {
        val builder = StringBuilder()
        for (codePoint in codePoints) builder.appendCodePoint(codePoint)
        return builder.toString()
    }

    internal fun split(text: String): List<String> {
        val words = ArrayList<String>()
        var run = ArrayList<Int>()
        for (codePoint in codePoints(text)) {
            if (isWhitespace(codePoint)) {
                if (run.isNotEmpty()) {
                    words.add(stringOf(run))
                    run = ArrayList()
                }
            } else {
                run.add(codePoint)
            }
        }
        if (run.isNotEmpty()) words.add(stringOf(run))
        return words
    }

    /**
     * Make a fragment look like the training corpus: one space between words,
     * first letter capital, and something that closes the sentence -- except a single word,
     * which is a lookup and is sent as typed. `translate.normalize_input` carries the same rule
     * with the measurement behind it (58 one-word corpus rows: 8 of 58 agreed with the corpus
     * without the added stop, 0 of 58 with it; `logs/fragment_rule_measure.log`).
     */
    fun normalizeInput(text: String): String {
        var out = split(text).joinToString(" ")
        if (out.isEmpty()) return out

        // A leading number is not a lowercase sentence start. "10 people living in the room."
        // was sent as "10 People living in the room." by both engines; the reviewer's own sentence
        // then never reached the weights. Mirrors text_rules.normalize_input in Python.
        val scalars = codePoints(out)
        val first = scalars.firstOrNull()
        if (first != null && !isDecimalDigit(first)) {
            val index = scalars.indexOfFirst { isAlpha(it) }
            if (index >= 0) {
                // Full case mapping, locale invariant, so a sharp s uppercases to "SS" here
                // exactly as `Character(scalar).uppercased()` does in Swift.
                val upper = Character.toString(scalars[index]).uppercase(Locale.ROOT)
                out = stringOf(scalars.subList(0, index)) + upper +
                    stringOf(scalars.subList(index + 1, scalars.size))
            }
        }

        val current = codePoints(out)
        val last = current.lastOrNull() ?: return out
        val singleWord = !current.contains(0x20)
        if (last == 0x2C || last == 0x3B || last == 0x3A) {
            out = stringOf(current.dropLast(1)) + "."
        } else if (singleWord && !closingPunctuation.contains(last)) {
            // a lookup keeps the word exactly as it was typed
        } else if (!closingPunctuation.contains(last)) {
            out += "."
        }
        return out
    }

    /** `".!?…\"')]}".unicodeScalars` -- the characters that already close a sentence. */
    private val closingPunctuation: Set<Int> = setOf(0x2E, 0x21, 0x3F, 0x2026, 0x22, 0x27, 0x29, 0x5D, 0x7D)

    /** Trim a duplicated tail, but only a tail that ends on a sentence. */
    fun collapseRepeatedOutput(text: String): String {
        var words = split(text)
        while (true) {
            val n = words.size
            var cut = 0
            var k = n / 2
            while (k > 3) { // Python: range(n // 2, 3, -1)
                if (2 * k <= n) {
                    val tail = words.subList(n - k, n)
                    val previous = words.subList(n - 2 * k, n - k)
                    if (tail.any { it.contains(sentenceEnd) } && tail == previous) {
                        cut = k
                        break
                    }
                }
                k -= 1
            }
            if (cut == 0) return words.joinToString(" ")
            words = words.dropLast(cut)
        }
    }

    /**
     * Tokens that would repeat an n-gram already generated -- the same rule as
     * HF's NoRepeatNGramLogitsProcessor and mlx/decode_mlx.py.
     */
    fun bannedByNgram(history: List<Int>, size: Int): Set<Int> {
        if (size <= 0 || history.size < size) return emptySet()
        // Python's slice for size == 1 is history[-0:], which is the whole list,
        // not an empty suffix. Reproduced rather than tidied up: the served
        // pipeline always uses 12, but a port that "fixes" a quirk in one place
        // is harder to trust in the places that matter.
        val prefix = if (size == 1) history else history.takeLast(size - 1)
        val banned = mutableSetOf<Int>()
        for (i in 0..history.size - size) {
            if (history.subList(i, i + size - 1) == prefix) {
                banned.add(history[i + size - 1])
            }
        }
        return banned
    }

    // MARK: The Lisu byte rule -- mlx/decode_mlx.py's banned_lisu_bytes, ported.

    /**
     * ByT5's vocabulary is the 256 bytes at token ids 3...258, in byte order.  A Lisu letter is
     * 0xEA followed by 0x93 or 0x94 and one completion byte; nothing else may follow 0xEA.  The two
     * invented characters found on 24 November -- HANGUL SYLLABLE GYEOLM (0xEA 0xB2 0xB2) and GGAEB
     * (0xEA 0xB9 0xB9) -- are what the decoder builds when it is allowed to pick 0xB2 or 0xB9 there.
     */
    internal const val byteBase: Int = 3

    internal fun byteOf(token: Int): Int? =
        if (token >= byteBase && token <= byteBase + 255) token - byteBase else null

    /** The trailing bytes of a generated history that have not yet completed a character. */
    internal fun pendingBytes(history: List<Int>): List<Int> {
        val raw = ArrayList<Int>()
        for (token in history) byteOf(token)?.let { raw.add(it) }
        for (back in 1..3) {
            if (raw.size < back) break
            val lead = raw[raw.size - back]
            if (lead in 0xC0..0xDF && back < 2) return raw.takeLast(back)
            if (lead in 0xE0..0xEF && back < 3) return raw.takeLast(back)
            if (lead in 0xF0..0xF7 && back < 4) return raw.takeLast(back)
        }
        return emptyList()
    }

    internal val lisuContinuation: Set<Int> = setOf(0x93, 0x94)
    internal val modifierContinuation: Set<Int> = setOf(0x8D, 0x97) // ˍ and ˗
    internal val punctuationThird: Set<Int> =
        setOf(0x90, 0x93, 0x94, 0x98, 0x99, 0x9C, 0x9D, 0xA6)

    /**
     * Printable punctuation and digits, but no Latin letters: a `B` inside Lisu is the keyboard
     * layout error from the source corpus, and an answer should not repeat it either.
     */
    internal val asciiAllowed: Set<Int> = buildSet {
        for (code in 0x20..0x7E) add(code)
        add(0x0A)
        add(0x0D)
        for (code in 0x41..0x5A) remove(code)
        for (code in 0x61..0x7A) remove(code)
    }

    /** Byte tokens that would complete a character which is not Lisu. */
    fun bannedBytes(history: List<Int>): Set<Int> {
        val pending = pendingBytes(history)
        val allowed: Set<Int> = when {
            pending.isEmpty() -> asciiAllowed + setOf(0xEA, 0xCB, 0xE2)
            pending == listOf(0xEA) -> lisuContinuation
            pending == listOf(0xEA, 0x93) || pending == listOf(0xEA, 0x94) -> (0x80..0xBF).toSet()
            pending == listOf(0xCB) -> modifierContinuation
            pending == listOf(0xE2) -> setOf(0x80)
            pending == listOf(0xE2, 0x80) -> punctuationThird
            else -> emptySet()
        }
        val banned = mutableSetOf<Int>()
        for (token in byteBase..(byteBase + 255)) {
            if (!allowed.contains(token - byteBase)) banned.add(token)
        }
        return banned
    }
}
