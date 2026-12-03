package dev.siga.lisukit

import java.text.BreakIterator
import java.util.Locale

/**
 * Grapheme-cluster text handling, because Swift's `String` counts them and Kotlin's does not.
 *
 * Swift indexes a string by extended grapheme cluster: `"ꓮꓷ"` has `count == 2`, and
 * `removeLast()` deletes one cluster. Kotlin's `String` is UTF-16 code units, so the same code
 * ported line by line would count combining marks and digraph letters as separate characters and
 * quietly break every length limit and every backspace. Everything that counts characters in this
 * module goes through here instead.
 *
 * `BreakIterator.getCharacterInstance` implements the same Unicode extended grapheme cluster
 * boundary rules Swift uses, so the two platforms agree on what one character is.
 */
object Graphemes {
    fun clusters(text: String): List<String> {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val out = ArrayList<String>()
        var start = iterator.next()
        var previous = 0
        while (start != BreakIterator.DONE) {
            out.add(text.substring(previous, start))
            previous = start
            start = iterator.next()
        }
        return out
    }

    fun count(text: String): Int = clusters(text).size

    /** The first `limit` clusters, which is Swift's `prefix(limit)` for a String. */
    fun take(text: String, limit: Int): String {
        if (limit <= 0) return ""
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        var seen = 0
        var start = iterator.next()
        var end = 0
        while (start != BreakIterator.DONE && seen < limit) {
            end = start
            seen += 1
            start = iterator.next()
        }
        return text.substring(0, end)
    }

    /** Everything after the first `start` clusters, which is Swift's `dropFirst(start)`. */
    fun drop(text: String, start: Int): String = take(text, count(text) - maxOf(0, start))

    /**
     * One cluster removed from the end, which is what a backspace key has to do. Deleting a UTF-16
     * unit would split a base letter from its tone mark and leave a character nobody typed.
     */
    fun dropLast(text: String): String {
        val clusters = clusters(text)
        if (clusters.isEmpty()) return ""
        return clusters.dropLast(1).joinToString("")
    }
}
