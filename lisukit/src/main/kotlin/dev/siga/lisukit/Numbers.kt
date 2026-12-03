package dev.siga.lisukit

import java.util.Locale

// English numbers written as words, changed to digits before the model sees them.
//
// The reviewer's rule of 25 Nov: Lisu uses the ordinary digits -- 1, 2, 3 -- and they stay as
// they are. When the English writes a number out, the digits are what Lisu wants, so the words
// are converted on the way in rather than left for the model to guess at.
//
// The rule is deliberately narrow. A lone "one" is left alone, because in English "one" is as
// often a pronoun or a determiner as it is a number -- "the one who told you", "one of them" --
// and turning that into `1` changes the sentence rather than spelling it differently. A run of
// number words ("one hundred thirty", "twenty-one", "two thousand three hundred") can only read
// as a number, so those are converted.
object Numbers {

    /** The words that mean a number, and what they mean. */
    internal val value: Map<String, Int> = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12, "thirteen" to 13,
        "fourteen" to 14, "fifteen" to 15, "sixteen" to 16, "seventeen" to 17, "eighteen" to 18,
        "nineteen" to 19, "twenty" to 20, "thirty" to 30, "forty" to 40, "fifty" to 50, "sixty" to 60,
        "seventy" to 70, "eighty" to 80, "ninety" to 90,
        "hundred" to 100, "thousand" to 1000, "million" to 1_000_000,
    )

    /** What [inWords] returns: the rewritten text and the changes made, in the order they appear. */
    data class Outcome(val text: String, val converted: List<String>)

    /** A token with its hanging punctuation separated, as [separating] produces it. */
    data class Separated(val word: String, val before: String, val after: String)

    /**
     * A run of number words, added up the way they are read: "two thousand three hundred" is
     * 2300, not 2 + 1000 + 3 + 100.
     */
    internal fun sum(words: List<String>): Int? {
        var total = 0
        var current = 0
        for (word in words) {
            if (word == "and") continue
            val v = value[word] ?: return null
            when (v) {
                100 -> current = (if (current == 0) 1 else current) * 100
                1000, 1_000_000 -> {
                    total += (if (current == 0) 1 else current) * v
                    current = 0
                }
                else -> current += v
            }
        }
        return total + current
    }

    /**
     * Whether a run is worth converting. A single "one" or a single "hundred" is not: "one"
     * usually means something else, and "hundred" on its own is a phrase ("a hundred of them")
     * where a digit reads wrong.
     */
    internal fun worthConverting(words: List<String>): Boolean {
        val numbers = words.filter { it != "and" }
        if (numbers.isEmpty()) return false
        if (numbers.size >= 2) return true
        return numbers.size == 1 && numbers[0] != "one" && numbers[0] != "hundred"
    }

    /**
     * Split a hyphenated word into its pieces, when every piece is a number word. Only a word
     * that actually carries a hyphen is treated here; a plain number word belongs to the run
     * being collected around it.
     */
    internal fun pieces(token: String): List<String>? {
        val lowered = token.lowercase(Locale.ROOT)
        if (!lowered.contains("-")) return null
        // Swift's `split(separator:)` drops the empty pieces a leading, trailing or doubled
        // hyphen would produce, so the same has to happen here.
        val parts = lowered.split("-").filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        return if (parts.all { value[it] != null || it == "and" }) parts else null
    }

    /**
     * Trim the punctuation a sentence has hanging off the end of a word, put it back afterwards.
     */
    internal fun separating(token: String): Separated {
        val trailing = setOf(0x2E, 0x2C, 0x3B, 0x3A, 0x21, 0x3F, 0x29, 0x5D, 0x7D, 0x22, 0x27)
        val leading = setOf(0x28, 0x5B, 0x7B, 0x22, 0x27)
        val scalars = codePoints(token)
        // The trailing run comes off first, exactly as Swift's two while loops do, so a token
        // that is nothing but punctuation ends up with an empty word rather than a leading one.
        var end = scalars.size
        while (end > 0 && trailing.contains(scalars[end - 1])) end -= 1
        var start = 0
        while (start < end && leading.contains(scalars[start])) start += 1
        return Separated(
            word = stringOf(scalars.subList(start, end)),
            before = stringOf(scalars.subList(0, start)),
            after = stringOf(scalars.subList(end, scalars.size)),
        )
    }

    /** The text with number words replaced, and what was changed, in the order they appear. */
    fun inWords(text: String): Outcome {
        val out = ArrayList<String>()
        val converted = ArrayList<String>()
        var run = listOf<String>() // number words collected so far, lowercase
        var runTokens = listOf<String>() // the tokens they came from, punctuation and all

        fun flush() {
            if (runTokens.isEmpty()) return
            if (worthConverting(run)) {
                val total = sum(run)
                if (total != null) {
                    val joined = runTokens.joinToString(" ")
                    out.add(total.toString())
                    converted.add("$joined → $total")
                } else {
                    out.addAll(runTokens)
                }
            } else {
                out.addAll(runTokens)
            }
            run = emptyList()
            runTokens = emptyList()
        }

        for (token in text.split(" ").filter { it.isNotEmpty() }) {
            val split = separating(token)
            // A token that is itself a hyphenated number, like "twenty-one,", counts as a run of
            // its own pieces and has to keep its punctuation.
            val parts = pieces(split.word)
            if (parts != null) {
                // A hyphenated number is a finished number of its own: "twenty-one men" is 21
                // men, and the run does not reach past the hyphen.
                flush()
                run = parts
                runTokens = listOf(split.before + split.word + split.after)
                flush()
                continue
            }
            val lowered = split.word.lowercase(Locale.ROOT)
            if (value[lowered] != null || lowered == "and") {
                if (lowered == "and" && run.isEmpty()) {
                    out.add(token)
                    continue
                }
                run = run + lowered
                runTokens = runTokens + token
                continue
            }
            flush()
            out.add(token)
        }
        flush()
        return Outcome(out.joinToString(" "), converted)
    }

    /**
     * Split a text into alternating English pieces and numbers, with no digit left inside a
     * piece. This is the way every number is copied: the reviewer's rule is `1 = 1, 9999 = 9999,
     * it's the same as English`. The model translates the pieces; the numbers are joined between
     * them in the same order the source wrote them. No number is ever asked of the model, so none
     * can be deleted or translated, whatever its size or shape.
     *
     * A numeric token may carry a chapter and verse (`3:16`), a range (`23-24`), a comma
     * (`40,500`) or a decimal (`2.5`). All stay as one token. A full stop after a sentence is not
     * part of a number: only digits and those separators are consumed.
     */
    fun fragments(text: String): List<String> {
        val converted = inWords(text).text
        val regex = Regex("[0-9][0-9,:\\-\\.]*")
        val result = ArrayList<String>()
        var cursor = 0
        while (cursor < converted.length) {
            val match = regex.find(converted, cursor) ?: break
            val piece = converted.substring(cursor, match.range.first)
            val trimmed = trimOuterWhitespace(piece)
            if (trimmed.isNotEmpty()) result.add(trimmed)
            result.add(match.value)
            cursor = match.range.first + match.value.length
        }
        val tail = trimOuterWhitespace(converted.substring(cursor))
        if (tail.isNotEmpty()) result.add(tail)
        return result
    }

    /** Whether a fragment is a copied number rather than text to translate. */
    fun isNumber(fragment: String): Boolean {
        if (fragment.isEmpty()) return false
        return codePoints(fragment).first() in 0x30..0x39
    }

    /**
     * Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`. Written out as the ASCII
     * whitespace plus the three line-ish characters that set carries, because Kotlin's `trim()`
     * uses Java's whitespace rules, which disagree on a non-breaking space and on U+0085. The
     * corpus text is ASCII, so this is the part that has to match.
     */
    private fun trimOuterWhitespace(text: String): String {
        val whitespace = setOf(0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x2028, 0x2029)
        val scalars = codePoints(text)
        var start = 0
        var end = scalars.size
        while (start < end && whitespace.contains(scalars[start])) start += 1
        while (end > start && whitespace.contains(scalars[end - 1])) end -= 1
        return stringOf(scalars.subList(start, end))
    }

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
}
