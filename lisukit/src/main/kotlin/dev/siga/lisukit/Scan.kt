package dev.siga.lisukit

import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max

// Reading English off a photograph.
//
// The app's job is English in, Lisu out. A photograph of a page is the same job with one step in
// front of it, and that step is not a translation: it is recognising printed Latin letters. On
// iOS that step is Vision, on the phone itself -- no server, no upload, no text ever leaving the
// device -- which matters here because the documents being photographed are the reviewer's own
// papers. On Android the recogniser is ML Kit, and it belongs to the app module: this file keeps
// only what happens after the recogniser answers.
//
// So the split is deliberate. The pixels and the recogniser live in `:app`; everything that turns
// recognised rectangles into text -- reading order, paragraph breaks, block breaks, numbering,
// cutting a page into pieces the model can answer -- is here, has no platform type in it, and is
// testable on the host JVM. The app maps ML Kit results into [RecognizedBlock] and reads the box
// rules below before it does.
//
// Two things this file is careful about.
//
// Reading order. A recogniser hands back recognised rectangles, not a document, and their order is
// not guaranteed. The boxes are sorted into lines by height with a tolerance -- two boxes are the
// same line if their middles are within a fraction of a line of each other -- and lines are joined
// into paragraphs by the gap between them, which is what an actual paragraph break is. Sorting
// naively by y alone scrambles a two-column page and joins lines that were never one sentence.
//
// Piece size. A whole page is not one chat message: the model generates up to 900 tokens per call,
// and 900 tokens of byte-level output is roughly 300 characters of text going in. Long input is
// also what used to end the process on the phone. So a page is cut into pieces at paragraph and
// sentence boundaries, never in the middle of a sentence, and each piece is translated on its own.

/**
 * A recognised rectangle on the page.
 *
 * ASSUMPTION -- coordinate space. The boxes arrive in Vision's space, which the rules below depend
 * on: origin at the bottom left, so a larger `minY` is higher up the page, and normally normalised
 * to 0..1 of the image. [Scan.readingOrder] puts the larger `midY` first (down the page), and
 * [Scan.paragraphs] measures the empty space as `previous.minY - line.maxY`, which is only empty
 * space because y grows upward. The ratios are scale-free, so normalised or pixels both work as
 * long as the direction is right.
 *
 * ML Kit reports pixels from the top left with y growing downward, so the app-side mapper has to
 * flip it: `minY = imageHeight - (top + height)` in pixels, or `minY = 1 - (top + height)` if it
 * normalises to 0..1. Feed ML Kit's boxes in unflipped and every page comes back upside down and
 * every paragraph break lands in the wrong place.
 */
data class Box(
    val minX: Double,
    val minY: Double,
    val width: Double,
    val height: Double,
) {
    val maxX: Double get() = minX + width
    val maxY: Double get() = minY + height
    val midY: Double get() = minY + height / 2.0
}

/**
 * One thing a recogniser read, before this module has decided anything about it. This is the type
 * the app maps ML Kit into; [Scan.lines] is what it becomes afterwards.
 *
 * ASSUMPTION -- one entry per read line, best candidate first. Vision was asked for one candidate
 * per observation (`topCandidates(1).first`) with language correction on and no confidence cut, so
 * the app must hand over the single best text for each line rather than every candidate: this
 * module keeps the first entry it is given and never ranks by [confidence].
 *
 * [confidence] is carried for the app's own reporting and UI (ML Kit's `TextLine.confidence`, or
 * 1.0 when the source has none). Nothing here thresholds on it, because Swift did not: dropping a
 * low-confidence line would silently lose text the reviewer could still read.
 *
 * ASSUMPTION -- order does not matter. A recogniser gives back rectangles, not a document; Vision's
 * order is not the reading order, and ML Kit's is no guarantee either. Blocks may arrive in any
 * order and [Scan.lines] sorts them.
 *
 * ASSUMPTION -- upright pixels. `Scan.read` searches the four rotations itself, so the bitmap the
 * app recognises must be decoded ignoring the camera's own orientation (EXIF), which is what iOS
 * did by redrawing the image through a `CIContext` before rotating by hand. If the app applies the
 * EXIF orientation too, a page gets turned twice and the search reports the wrong rotation.
 */
data class RecognizedBlock(
    val text: String,
    val box: Box,
    val confidence: Double = 1.0,
)

/** A recognised line after [Scan.lines] has cleaned it: whitespace trimmed, in reading order. */
data class ScanLine(val text: String, val box: Box) {
    val middleY: Double get() = box.midY
    val height: Double get() = box.height
    val width: Double get() = box.width
}

/** What a page read as: the text, and how it was read. */
data class ScanReading(
    val paragraphs: List<String>,
    /** Which way this file had to turn the page before the text read upright. */
    val rotation: Scan.Rotation,
    val characters: Int,
    /**
     * Average width-over-height of the recognised boxes: line-shaped text is wide, a page read
     * sideways comes back as tall boxes standing in columns.
     */
    val aspect: Double,
)

/** One failure of the recognition path, in words the app can show. */
sealed class ScanProblem(message: String) : Exception(message) {
    data object NothingRecognised : ScanProblem("no text was recognised in this image")

    data class Failed(val reason: String) : ScanProblem("text recognition failed: $reason")
}

/**
 * A block of text that has to stay separate from the block before it, and what the source put
 * between them.
 *
 * The reviewer's rule of 25 Nov: if the English is two lines spread apart, the Lisu is two blocks,
 * not one run of it. The layout a page has is part of what it says -- a list, a heading, a
 * paragraph break -- and flattening it is a change of meaning that no one asked for.
 */
data class ScanBlock(
    val text: String,
    /** `""` for the first block, `"\n"` for a line break, `"\n\n"` for a blank line. */
    val gapBefore: String,
    /**
     * A numbering sitting in front of the block -- `1.`, `2)`, `(3)`, `a)`, `-` -- taken off the
     * text so it never has to be translated, and put back exactly as it was. `""` when the block
     * has none.
     */
    val label: String = "",
)

/** What [Scan.splitLabel] returns: the numbering lifted off, and the text under it. */
data class LabelSplit(val label: String, val rest: String)

object Scan {
    /**
     * Unicode whitespace, as a character class. Java's `\s` is ASCII-only and Android will not
     * turn the Unicode behaviour on by flag, so the set is written out: the separators ICU counts
     * as whitespace, minus the ones no document uses.
     */
    private const val UNICODE_SPACE =
        "\\u0009\\u000A\\u000B\\u000C\\u000D\\u0020\\u00A0\\u1680\\u2000\\u2001\\u2002\\u2003" +
            "\\u2004\\u2005\\u2006\\u2007\\u2008\\u2009\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000"

    /**
     * How much text one model call is given. 320 characters sits well under what 900 tokens of
     * byte-level output can answer, and it keeps one paragraph inside one answer whenever the page
     * is behaving.
     */
    const val pieceLimit = 320

    /**
     * How far apart two lines have to be, as a multiple of their own height, before they count as
     * different lines rather than the same line read twice.
     */
    internal const val lineGap = 0.45

    /**
     * The empty space between two boxes that counts as a paragraph break, as a multiple of the
     * height of a line. Measured on a rendered page of English read by Vision: lines of one
     * paragraph sit 0.26 line-heights apart, two paragraphs of it 1.58 apart, so 0.6 sits between
     * them with room on both sides. A photograph is messier than that page, which is why the number
     * is recorded here instead of left implied.
     */
    internal const val paragraphGapRatio = 0.6

    /**
     * The default language list. English first because that is what is being read; the fallbacks are
     * what a Bible page or a tract actually contains and are recognised when a line is not clean
     * English.
     *
     * The app-side mapper reads this. Vision was configured `.accurate` with
     * `usesLanguageCorrection = true` and this language list; ML Kit has no equivalent language
     * list or correction flag, so on Android the mapping is the English text recognizer built from
     * a model file (`TextRecognitionOptions.Builder().setLanguage(TextRecognizerOptions.DEFAULT_MODEL)`
     * -- the accurate, machine-learning recognizer rather than the "fast" one).
     */
    val defaultLanguages: List<String> = listOf("en-US")

    /** How much recognised text is enough to stop guessing at the orientation. */
    internal const val confidentTextCharacters = 120

    /**
     * The four ways a page can be held. On iOS these were pixel rotations spelled out as affine
     * transforms rather than as an orientation tag, so there is nothing to interpret: this file
     * applied the rotation, so it knows which way the page ended up.
     *
     * [map] keeps that arithmetic as plain geometry, with no image type in it, so the app can use it
     * for two jobs: rotating the bitmap before ML Kit reads it, and moving boxes that came back in
     * a rotated frame into the page's own frame. Core Image keeps the origin at the bottom left, so
     * each rotation is followed by the shift that puts the image back in positive coordinates;
     * `canvasWidth`/`canvasHeight` are the extent before the rotation, in whatever unit the boxes
     * are in.
     */
    enum class Rotation(val label: String, internal val angleRadians: Double) {
        UP("as printed", 0.0),
        TURNED_LEFT("turned to the left", Math.PI / 2.0), // 90° counterclockwise
        TURNED_RIGHT("turned to the right", -Math.PI / 2.0), // 90° clockwise
        UPSIDE_DOWN("upside down", Math.PI);

        /**
         * Where the point `(x, y)` lands once the page is turned upright: rotation first, then the
         * shift back into positive coordinates -- the order `CGAffineTransform.rotated(by:)`
         * applies it, since concatenating a rotation onto a translation applies the rotation first.
         * `canvasWidth`/`canvasHeight` are the extent of the image before the rotation.
         */
        fun map(x: Double, y: Double, canvasWidth: Double, canvasHeight: Double): Pair<Double, Double> {
            val cosine = Math.cos(angleRadians)
            val sine = Math.sin(angleRadians)
            return Pair(
                x * cosine - y * sine + shiftX(canvasWidth, canvasHeight),
                x * sine + y * cosine + shiftY(canvasWidth, canvasHeight),
            )
        }

        /** `translationX` of the iOS transform, which is a canvas extent, not a constant. */
        private fun shiftX(canvasWidth: Double, canvasHeight: Double): Double = when (this) {
            UP -> 0.0
            TURNED_LEFT -> canvasHeight
            TURNED_RIGHT -> 0.0
            UPSIDE_DOWN -> canvasWidth
        }

        /** `translationY` of the iOS transform. */
        private fun shiftY(canvasWidth: Double, canvasHeight: Double): Double = when (this) {
            UP -> 0.0
            TURNED_LEFT -> 0.0
            TURNED_RIGHT -> canvasWidth
            UPSIDE_DOWN -> canvasHeight
        }
    }

    /**
     * Recognised lines, in reading order.
     *
     * [blocks] is what the app handed over after mapping one recogniser pass: on iOS that was
     * `VNRecognizeTextRequest` at `.accurate` with language correction and [defaultLanguages]; on
     * Android it is one ML Kit text-recognition pass on the bitmap, at the scale [scaleFactor]
     * asks for, with its boxes flipped into [Box]'s space.
     *
     * The cleaning is the part that survived the port: trim the line, drop a line that is only
     * whitespace, and treat "nothing came back" as a failure rather than an empty answer, because a
     * blank page and a failed recognition need different words on screen.
     */
    fun lines(blocks: List<RecognizedBlock>): List<ScanLine> {
        val found = ArrayList<ScanLine>()
        for (block in blocks) {
            val text = trimSpaces(block.text)
            if (text.isEmpty()) continue
            found.add(ScanLine(text, block.box))
        }
        if (found.isEmpty()) throw ScanProblem.NothingRecognised
        return readingOrder(found)
    }

    /**
     * A whole photograph, read: the paragraphs, with the decision the search made.
     *
     * [recognize] is the app's recogniser, called once per rotation guess, and must return the
     * blocks that pass came back with -- in [Box]'s space, in the frame the text came upright in.
     * A pass that fails returns an empty list rather than throwing: Swift wrote `try? ... ?? []`, so
     * one rotation failing must not stop the search.
     *
     * A page held sideways is the ordinary failure: the camera writes an orientation and the
     * recogniser may or may not follow it, so the text comes back as nothing, or as the right words
     * in the wrong order. Four upright guesses are tried. The one that reads best is kept, and
     * "best" is not only how much text was recognised but whether what came back looks like lines
     * of text: wide boxes mean a page read the way it was printed, tall boxes mean the words are
     * standing in columns because the page came in sideways.
     *
     * Reported as [ScanReading] because a turned page is the case where a wrong guess is invisible
     * in the text -- the words are all there, only in reverse.
     */
    fun read(recognize: (Rotation) -> List<RecognizedBlock>): ScanReading {
        var bestLines = emptyList<ScanLine>()
        var bestCount = 0
        var bestAspect = 0.0
        var bestRotation = Rotation.UP
        for (guess in listOf(Rotation.UP, Rotation.TURNED_LEFT, Rotation.UPSIDE_DOWN, Rotation.TURNED_RIGHT)) {
            val lines = try {
                lines(recognize(guess))
            } catch (_: Exception) {
                // Swift's `try?` turns a failed pass into no lines and moves on. The reason the
                // page is readable is another rotation, not this one, so an error here is a data
                // point and not a reason to stop.
                emptyList()
            }
            val count = lines.sumOf { Graphemes.count(it.text) }
            val aspect = textAspect(lines)
            val better = count > bestCount + 40 || (count >= bestCount && aspect > bestAspect + 0.5)
            if (count > 0 && better) {
                bestLines = lines
                bestCount = count
                bestAspect = aspect
                bestRotation = guess
            }
            if (count >= confidentTextCharacters && aspect >= 1.2) break // read as printed
        }
        // The boxes are kept in the frame where the text was upright, which is the frame where
        // "down the page, left to right" means what it is supposed to mean.
        if (bestLines.isEmpty()) throw ScanProblem.NothingRecognised
        return ScanReading(paragraphs(bestLines), bestRotation, bestCount, bestAspect)
    }

    /** The same read, without what it decided. */
    fun paragraphsFromPhoto(recognize: (Rotation) -> List<RecognizedBlock>): List<String> =
        read(recognize).paragraphs

    /**
     * Recognition has a working size. A 12 megapixel photo is slower than it is better: the text is
     * already legible at a fraction of it, and a phone asks for patience once a request goes much
     * past two thousand pixels on a side.
     *
     * iOS applied this as a `CIImage` scale; here it is the number the app multiplies its bitmap
     * dimensions by before the first recogniser pass. 1.0 means leave it alone. The iOS form used
     * `maxDimension = 2200` and shrank only when the longest side exceeded it and was positive.
     */
    internal fun scaleFactor(width: Double, height: Double, maxDimension: Double = 2200.0): Double {
        val longest = max(width, height)
        if (longest <= maxDimension || longest <= 0) return 1.0
        return maxDimension / longest
    }

    /**
     * How wide recognised boxes are, on average, relative to how tall they are. A line of English
     * is many times wider than it is tall; a page read sideways gives boxes that are taller than
     * they are wide.
     */
    internal fun textAspect(lines: List<ScanLine>): Double {
        if (lines.isEmpty()) return 0.0
        val ratios = lines.map { it.box.width / max(it.box.height, 0.0001) }
        return ratios.sum() / ratios.size
    }

    /**
     * Same lines, ordered the way a person reads the page: down the page, and left to right inside
     * one line.
     *
     * The comparison is the same one Swift used, and it is not a strict total order -- two boxes can
     * be "the same line" pairwise without being consistent across three. Kotlin's sort is stable,
     * Swift's is not, so a page with several boxes at one middle height can put them in a different
     * left-to-right order on the two platforms; nothing the suite asserts depends on that.
     */
    fun readingOrder(lines: List<ScanLine>): List<ScanLine> = lines.sortedWith { first, second ->
        // Two boxes on the same line: their middles are within half a line of each other.
        if (abs(first.middleY - second.middleY) <= max(first.height, second.height) * lineGap) {
            return@sortedWith compareDoubles(first.box.minX, second.box.minX)
        }
        // The box space grows upward (see [Box]), so the larger middle is the higher line.
        return@sortedWith compareDoubles(second.middleY, first.middleY)
    }

    /**
     * Join lines into paragraphs. A gap noticeably larger than the line gap is a paragraph break,
     * which is how a real page is laid out; a line that ends a sentence and a line that starts a new
     * paragraph look the same in text but not in space.
     */
    fun paragraphs(lines: List<ScanLine>): List<String> {
        if (lines.isEmpty()) return emptyList()
        val ordered = readingOrder(lines)
        val paragraphs = ArrayList<String>()
        paragraphs.add(ordered[0].text)
        var previous = ordered[0]
        for (line in ordered.drop(1)) {
            // The space between the two boxes, not the distance between their baselines: baselines
            // are one line advance apart whether or not a paragraph ended there.
            val space = previous.box.minY - line.box.maxY
            val typical = max(previous.height, line.height)
            val newParagraph = typical > 0 && space > typical * paragraphGapRatio
            if (newParagraph) {
                paragraphs.add(line.text)
            } else {
                paragraphs[paragraphs.size - 1] += " " + line.text
            }
            previous = line
        }
        return paragraphs.map { trimSpacesAndNewlines(it) }.filter { it.isNotEmpty() }
    }

    /**
     * Numbering that a source uses to count its own lines. The reviewer's rule, stated again on
     * 25 Nov: 100 in English is 100 in Lisu -- the same digits, the same numbering, the same letters
     * and the same font. Those are not English words to translate, and the model does not need to
     * learn them: they are copied. `1.` at the head of a line is therefore lifted off the text
     * before the model is asked, and re-attached afterwards unchanged.
     *
     * Only a *marked* numbering counts here: digits followed by `.` `)` or `-`, a bracketed number,
     * a single letter with `.` or `)`, or a bullet. Any number of digits, because a source numbers
     * its lines to 1000 and further: `1000.` is a numbering and a model must never be asked for it.
     * `130 years` at the start of a sentence is not a numbering -- it is a quantity inside a
     * sentence, and that one does have to be learned.
     *
     * The classes are spelled out rather than switched on with `UNICODE_CHARACTER_CLASS`, which
     * Android's regex engine refuses to compile at all: `\p{Nd}` is any Unicode decimal digit and
     * [UNICODE_SPACE] is the Unicode whitespace set, which is what Swift's `NSRegularExpression`
     * means by `\d` and `\s`. Java's `\d` and `\s` would have been ASCII-only, and a Devanagari
     * line number would have gone to the model as text.
     */
    internal val numberingLabel: Pattern = Pattern.compile(
        "^(?:\\(?\\p{Nd}+\\)?[.)\\-]|\\(\\p{Nd}+\\)|[A-Za-z][.)]|[-\\u2022\\u2023\\u25CF*])[$UNICODE_SPACE]+",
    )

    /**
     * Split a block into its numbering and the text under it. If the split would leave nothing to
     * translate, the line is kept whole: a block that is only `1.` is a line, not a list marker.
     */
    fun splitLabel(text: String): LabelSplit {
        val matcher = numberingLabel.matcher(text)
        if (!matcher.find()) return LabelSplit("", text)
        val label = trimSpacesAndNewlines(text.substring(matcher.start(), matcher.end()))
        val rest = trimSpacesAndNewlines(text.substring(matcher.end()))
        if (rest.isEmpty()) return LabelSplit("", text)
        return LabelSplit(label, rest)
    }

    /**
     * Where the asked text is broken, and what it was broken with.
     *
     * A blank line is always a break. A single line break is a break too, unless the line above it
     * plainly stopped in the middle of a sentence -- the way a scanned page wraps a long sentence at
     * the edge of the paper -- in which case the two lines are one block joined with a space.
     */
    fun blocks(text: String): List<ScanBlock> {
        val lines = text.split("\n").map { trimSpaces(it.replace("\r", "")) }
        val blocks = ArrayList<ScanBlock>()
        var buffer = ArrayList<String>()
        var gap = ""

        fun close(nextGap: String) {
            if (buffer.isEmpty()) return
            val split = splitLabel(buffer.joinToString(" "))
            blocks.add(ScanBlock(split.rest, if (blocks.isEmpty()) "" else gap, split.label))
            buffer = ArrayList()
            gap = nextGap
        }

        for ((index, line) in lines.withIndex()) {
            if (line.isEmpty()) {
                close("\n\n")
                continue
            }
            // Two lines stay together only when the one above stopped in mid-sentence and this one
            // carries on with it -- a page wrapping at the edge of the paper. A line that opens with
            // a numbering is the author starting a new line, whatever the line above it looks like:
            // a list, a verse, a heading, with its marker as the proof.
            val isAWrap = buffer.isNotEmpty() &&
                splitLabel(line).label.isEmpty() &&
                continues(buffer[buffer.size - 1], lines, index)
            if (buffer.isNotEmpty() && !isAWrap) {
                close("\n")
            }
            buffer.add(line)
        }
        close("\n\n")
        return blocks
    }

    /**
     * Whether the line at [index] is the tail of the line above it rather than a new one.
     *
     * This walks code points, which is what Swift's `unicodeScalars` walked -- the same reason
     * `TextRules` works on code points and not clusters: the test here is "what is the last
     * character class of this line", and a base letter plus its tone mark is two scalars to Swift.
     */
    internal fun continues(previous: String, lines: List<String>, index: Int): Boolean {
        val previousScalars = codePointsOf(previous)
        if (previousScalars.isEmpty()) return false
        val last = previousScalars.last()
        val endsASentence = codePointsOf(".,!?\"”’").any { it == last } || previous.endsWith(":")
        if (endsASentence) return false
        val nextScalars = codePointsOf(lines[index])
        if (nextScalars.isEmpty()) return false
        // Lower-case after a line that did not finish: a wrap. A capital or a digit or a bullet:
        // a new line the author started on purpose.
        return isLowercaseLetter(nextScalars[0])
    }

    /**
     * Cut text into pieces the model can each answer in one call. Sentences are kept whole whenever
     * a sentence fits under the limit; a sentence longer than the limit is cut at a space so a word
     * is never split.
     */
    fun chunks(text: String, limit: Int = pieceLimit): List<String> {
        val pieces = ArrayList<String>()
        for (paragraph in splitBy(text) { it == "\n" || it == "\r" }) {
            val paragraphText = trimSpaces(paragraph)
            if (paragraphText.isEmpty()) continue
            // Every paragraph goes through the sentence splitter, even a short one. Sending a whole
            // paragraph because it happens to fit under the limit is what lost the
            // sentence-full-stops; see `pack`.
            pieces.addAll(pack(sentences(paragraphText), limit))
        }
        return pieces
    }

    /** The same cut, from paragraphs that [paragraphs] already separated. */
    fun chunks(paragraphs: List<String>, limit: Int = pieceLimit): List<String> =
        chunks(paragraphs.joinToString("\n"), limit)

    /**
     * Split into sentences, one token at a time, so a stop is only acted on once the word that
     * follows it is known.
     */
    internal fun sentences(text: String): List<String> {
        val result = ArrayList<String>()
        var current = ""
        val scanner = IncrementalSentenceScanner()
        for (token in splitOnSpace(text)) {
            current = if (current.isEmpty()) token else "$current $token"
            if (scanner.endsSentence(current)) {
                result.add(current)
                current = ""
            }
        }
        if (trimSpaces(current).isNotEmpty()) result.add(current)
        return result
    }

    /**
     * One sentence per piece. This used to be greedy packing -- fill a piece until the next sentence
     * would pass the limit -- and the measurement said the packing cost more than the extra calls
     * saved it. Five sentences sent as one call came back carrying 4 sentence-full stops for 5 source
     * sentences, and of each sentence's own translation only 8.7%, 21.2%, 21.7%, 22.4% and 50.6% of
     * it was still in the answer (`logs/fullstop_page.log`, weights `e84b8503…`, the shipping Swift
     * engine, beam 4). The same five sent one at a time produced 8 U+A4FF and a whole answer each.
     *
     * The corpus expects roughly one ꓿ per English sentence: over its 8,004 rows whose English has
     * two or more sentences, the Lisu carries 2.381 U+A4FF per row against 2.2 source sentences, and
     * 7,644 of those rows end with one; `ꓡꓳ꓿` is the ending in 6,409 of them. A packed piece
     * therefore tends to come back short of the full stops the reader expects -- not because the
     * model cannot write ꓿, but because it was asked for five sentences in one breath and answered
     * fewer. The limit still applies to a sentence too long on its own.
     */
    internal fun pack(sentences: List<String>, limit: Int): List<String> =
        sentences.flatMap { if (Graphemes.count(it) > limit) splitLong(it, limit) else listOf(it) }

    /** A sentence too long for one call, cut at spaces so no word is split in half. */
    internal fun splitLong(sentence: String, limit: Int): List<String> {
        val pieces = ArrayList<String>()
        var current = ""
        for (word in splitOnSpace(sentence)) {
            val joined = if (current.isEmpty()) word else "$current $word"
            if (Graphemes.count(joined) > limit && current.isNotEmpty()) {
                pieces.add(current)
                current = word
            } else {
                current = joined
            }
        }
        if (current.isNotEmpty()) pieces.add(current)
        return pieces
    }
}

/**
 * A sentence ends at . ? ! or …, but not after a common abbreviation and not at the period inside
 * "Genesis 1:1." or "U.S." -- getting this wrong cuts a verse in half, which is the easiest way to
 * make a translation worse than the model itself.
 */
internal class IncrementalSentenceScanner {

    companion object {
        internal val abbreviations: Set<String> = setOf(
            "Mr", "Mrs", "Ms", "Dr", "Prof", "St", "Sr", "Jr", "vs", "etc", "e.g", "i.e", "U.S", "U.K",
        )
    }

    fun endsSentence(text: String): Boolean {
        // Swift indexes a String by grapheme cluster, so the closing mark and the text it drops off
        // are clusters, not UTF-16 units: `Graphemes`, not `last()` and `dropLast(1)`.
        val clusters = Graphemes.clusters(text)
        if (clusters.isEmpty()) return false
        val last = clusters.last()
        if (last == "…") return true
        if (last != "." && last != "?" && last != "!") return false
        // Drop the closing mark and look at the word it follows.
        val body = trimSpaces(Graphemes.dropLast(text))
        val word = splitOnSpace(body).lastOrNull() ?: return false
        val cleaned = word.replace("\"", "").replace("'", "").replace(")", "")
        if (abbreviations.contains(cleaned)) return false
        // "1." after a number is a verse number, not the end of a sentence.
        if (isAllNumeric(cleaned)) return false
        if (cleaned.contains(":")) return false
        return true
    }
}

/**
 * A page of English, drawn -- on iOS.
 *
 * That part is not ported. `ScanPage.render` existed so the recognition path could be checked
 * against something known: a test, or the app's own self-test on the phone, drew a page whose text
 * it already knew with CoreGraphics and CoreText, and then asked whether the camera path read it
 * back. On Android the pixels come from the camera and ML Kit reads them, so there is nothing here
 * to draw with and nothing to recognise -- those tests carry into the app module instead.
 *
 * What does carry is the wrapping rule, because that is arithmetic and not drawing: the caller
 * supplies [ScanPage.wrapped]'s width measurement (on Android, `Paint.measureText` with the same
 * font and size the page is drawn at), so the rule can be checked on the host JVM. Without it, the
 * only way to find out whether a page is being read correctly is to photograph something and squint
 * at the answer.
 */
object ScanPage {

    /**
     * Greedy word wrap: add words while they fit in `limit`, and start a new line when the next word
     * would not fit. iOS measured with `CTLineGetTypographicBounds` on a `CTFont`; here the width of
     * a candidate line comes from [measureWidth], which the app wires to its own font metrics.
     */
    fun wrapped(text: String, measureWidth: (String) -> Double, limit: Double): List<String> {
        val lines = ArrayList<String>()
        var current = ""
        for (word in splitOnSpace(text)) {
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (measureWidth(candidate) > limit && current.isNotEmpty()) {
                lines.add(current)
                current = word
            } else {
                current = candidate
            }
        }
        if (current.isNotEmpty()) lines.add(current)
        return lines
    }
}

// The character helpers this file needs, named so the difference from Java's defaults is on the
// page rather than in a head.

/**
 * Swift's `CharacterSet.whitespaces` is a stated set: the Unicode space separators plus tab,
 * vertical tab, form feed and the file/group/record/unit separators. It is not Java's
 * `String.trim()` (which leaves U+00A0 in place) nor `Character.isWhitespace` (which also trims
 * U+00A0's absence differently and counts U+2028 as whitespace).
 */
private val spaces: Set<Int> = setOf(
    0x09, 0x0B, 0x0C, 0x1C, 0x1D, 0x1E, 0x1F, 0x20, 0xA0, 0x1680,
    0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008, 0x2009, 0x200A,
    0x202F, 0x205F, 0x3000,
)

/** What Swift adds in `.whitespacesAndNewlines`: LF, CR, NEL, line separator, paragraph separator. */
private val newlines: Set<Int> = setOf(0x0A, 0x0D, 0x85, 0x2028, 0x2029)

private val spacesAndNewlines: Set<Int> = spaces + newlines

internal fun trimSpaces(text: String): String = trimWith(text, spaces)

internal fun trimSpacesAndNewlines(text: String): String = trimWith(text, spacesAndNewlines)

private fun trimWith(text: String, set: Set<Int>): String {
    var start = 0
    var end = text.length
    while (start < end) {
        val codePoint = text.codePointAt(start)
        if (!set.contains(codePoint)) break
        start += Character.charCount(codePoint)
    }
    while (end > start) {
        val codePoint = text.codePointBefore(end)
        if (!set.contains(codePoint)) break
        end -= Character.charCount(codePoint)
    }
    return text.substring(start, end)
}

/** The code points of [text], which is what Swift's `unicodeScalars` walks. */
private fun codePointsOf(text: String): List<Int> {
    val out = ArrayList<Int>()
    var index = 0
    while (index < text.length) {
        val codePoint = text.codePointAt(index)
        out.add(codePoint)
        index += Character.charCount(codePoint)
    }
    return out
}

/**
 * Swift's `CharacterSet.lowercaseLetters` is Unicode general category Ll. Java's
 * `Character.isLowerCase` is a wider claim -- it is also true of letters whose only difference is a
 * case mapping elsewhere -- so the category is checked directly.
 */
private fun isLowercaseLetter(codePoint: Int): Boolean =
    Character.getType(codePoint) == Character.LOWERCASE_LETTER.toInt()

/**
 * Ordering for the two coordinates. Kotlin's `Double.compareTo` cannot be called directly and
 * `kotlin.comparisons.compare` is not always reachable, and a NaN coordinate lands on "the same
 * place" rather than an arbitrary side -- which is what Swift's `<` gives too.
 */
private fun compareDoubles(first: Double, second: Double): Int =
    if (first < second) -1 else if (first > second) 1 else 0

/**
 * Swift's `Character.isNumber` is the Unicode numeric property, not ASCII digits: `½` and a Roman
 * numeral are numbers to Swift, and `Character.isDigit` alone (category Nd) would miss them.
 */
private fun isNumericCodePoint(codePoint: Int): Boolean {
    if (Character.isDigit(codePoint)) return true // category Nd: the decimal digits
    // Nl (Roman numerals) and No (the fractions and circled digits) are numbers to Swift too.
    val type = Character.getType(codePoint).toInt()
    return type == Character.LETTER_NUMBER.toInt() || type == Character.OTHER_NUMBER.toInt()
}

/** Swift's `allSatisfy { $0.isNumber }` over a String, one cluster at a time. */
internal fun isAllNumeric(text: String): Boolean =
    Graphemes.clusters(text).all { cluster -> codePointsOf(cluster).all { isNumericCodePoint(it) } }

/** Swift's `text.contains(where: \.isNumber)`, one cluster at a time. */
internal fun hasNumericCharacter(text: String): Boolean =
    Graphemes.clusters(text).any { cluster -> codePointsOf(cluster).any { isNumericCodePoint(it) } }

/**
 * Swift's `split` over a String walks grapheme clusters and drops empty runs; a space or a newline
 * is its own cluster, so this agrees with Swift on every input the scanner sees.
 */
internal fun splitBy(text: String, isSeparator: (String) -> Boolean): List<String> {
    val out = ArrayList<String>()
    val builder = StringBuilder()
    for (cluster in Graphemes.clusters(text)) {
        if (isSeparator(cluster)) {
            if (builder.length > 0) {
                out.add(builder.toString())
                builder.clear()
            }
        } else {
            builder.append(cluster)
        }
    }
    if (builder.length > 0) out.add(builder.toString())
    return out
}

/** Swift's `split(separator: " ", omittingEmptySubsequences: true)`. */
internal fun splitOnSpace(text: String): List<String> = splitBy(text) { it == " " }
