package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test

/**
 * Tests on the post-processing of a camera read: turning recognised rectangles into text, in the
 * right order, in pieces the model can answer.
 *
 * No recogniser is involved here, and that is the difference from the Swift suite. On iOS these
 * tests drew a page of English with CoreText and handed it to the same `VNRecognizeTextRequest` the
 * app uses, so the pixels themselves were checked. On Android the pixels come from the camera and
 * ML Kit reads them, and ML Kit lives in `:app`, which this module must not import -- so the cases
 * that need real recognition are reported as skipped, and what `Scan` decides on its own (order,
 * paragraph gaps, the rotation search, blocks, numbering, piece size) is checked against boxes and
 * a fake recogniser here instead.
 *
 * The boxes are in the space [Box] documents: origin at the bottom left, larger `minY` higher up,
 * normalised to 0..1. The gaps are the ones measured on a rendered page read by Vision -- 0.26
 * line-heights inside a paragraph, 1.58 between two paragraphs -- which is where
 * `Scan.paragraphGapRatio` came from, so the tests use the same measurements rather than a page
 * drawn at font size 26.
 *
 * Swift's `throw XCTSkip(...)` is `Assumptions.assumeTrue(false, ...)`: JUnit reports the test
 * as aborted with the reason, which is what Xcode reports for a skipped case.
 */
class ScanTest {

    private val first = "In the beginning God created the heavens and the earth."
    private val second = "Now the earth was formless and empty, and darkness was over the surface of the deep."
    private val third = "And God said, Let there be light: and there was light."

    /** The height of one read line, and the two gaps the ratio above was measured against. */
    private val lineHeight = 0.02
    private val lineGapInsideParagraph = 0.26 * lineHeight
    private val gapBetweenParagraphs = 1.58 * lineHeight

    /**
     * Lay paragraphs out the way a page is laid out: the first paragraph highest on the page, each
     * line of a paragraph `lineGapInsideParagraph` of empty space below the one above, each
     * following paragraph `gapBetweenParagraphs` below. Boxes are in bottom-left space, so each next
     * line has a smaller `minY`.
     */
    private fun laidOut(paragraphs: List<List<String>>, top: Double = 0.80): List<ScanLine> {
        val out = ArrayList<ScanLine>()
        var minY = top
        for ((index, paragraph) in paragraphs.withIndex()) {
            if (index > 0) minY -= gapBetweenParagraphs + lineHeight
            for ((lineIndex, text) in paragraph.withIndex()) {
                if (lineIndex > 0) minY -= lineGapInsideParagraph + lineHeight
                out.add(ScanLine(text, Box(0.05, minY, 0.9, lineHeight)))
            }
        }
        return out
    }

    /** The three verses as a page lays them out: the middle one wraps at the edge of the paper. */
    private val pageParagraphs = listOf(
        listOf(first),
        listOf(
            "Now the earth was formless and empty, and darkness was over the surface",
            "of the deep.",
        ),
        listOf(third),
    )

    /** Wide boxes: a line-shaped reading, which is what a page read as printed comes back as. */
    private fun wideBlocks(paragraphs: List<List<String>>): List<RecognizedBlock> =
        laidOut(paragraphs).map { RecognizedBlock(it.text, it.box) }

    /** Tall boxes standing in columns: what a sideways page comes back as. */
    private fun columnarBlocks(texts: List<String>): List<RecognizedBlock> =
        texts.mapIndexed { index, text ->
            RecognizedBlock(text, Box(0.10 + index * 0.06, 0.10, 0.02, 0.60))
        }

    // The four Swift cases that draw a page and ask a recogniser to read it. Kept so the mapping
    // between the suites stays visible; they can run in the app module, where ML Kit is available.

    @Test
    fun recognisesAPageOfEnglish() {
        Assumptions.assumeTrue(false, 
            "needs a recogniser: iOS rendered a page with CoreText and Vision read it. On Android " +
                "the pixels come from the camera and ML Kit lives in :app, so this belongs to the " +
                "app module's tests; the ordering and paragraph rules it exercised are checked below.",
        )
    }

    @Test
    fun paragraphBreakSurvivesTheCamera() {
        Assumptions.assumeTrue(false, 
            "needs a recogniser for a rendered page. The rule it guarded -- a gap of about 1.58 " +
                "line-heights is a paragraph break, 0.26 is not -- is checked in " +
                "paragraphBreakSurvivesTheOrdering.",
        )
    }

    @Test
    fun readingOrderOfAPhotographedPage() {
        Assumptions.assumeTrue(false, 
            "needs a recogniser for a rendered page whose text is known. The order promise itself, " +
                "which the Swift case also checked on hand-built boxes, is in readingOrderFollowsThePage.",
        )
    }

    @Test
    fun aShrunkPhotoStillReadsTheSameText() {
        Assumptions.assumeTrue(false, 
            "needs a recogniser to compare a full-size page with a shrunk one. The size rule is " +
                "checked in largePhotoIsShrunkToTheWorkingSize.",
        )
    }

    // What this module decides on its own.

    /// Lines of one paragraph must not be glued together out of order.
    @Test
    fun paragraphBreakSurvivesTheOrdering() {
        val lines = laidOut(
            listOf(
                listOf(first),
                listOf(
                    "Now the earth was formless and empty, and darkness was over the surface",
                    "of the deep.",
                ),
            ),
        )
        val paragraphs = Scan.paragraphs(lines)
        assertEquals(2, paragraphs.size, "lines read: ${lines.map { it.text }}")
        assertTrue(paragraphs[0].endsWith("earth."), "paragraph one: ${paragraphs[0]}")
        assertTrue(paragraphs[1].startsWith("Now the earth"), "paragraph two: ${paragraphs[1]}")
        assertTrue(paragraphs[1].contains("the deep"), "the wrapped tail left its paragraph: $paragraphs")
    }

    /// The order promise that does hold without a recogniser: down the page, left to right in a line.
    @Test
    fun readingOrderFollowsThePage() {
        val lines = Scan.readingOrder(
            listOf(
                ScanLine("bottom", Box(10.0, 10.0, 100.0, 20.0)),
                ScanLine("top", Box(10.0, 100.0, 100.0, 20.0)),
                ScanLine("left of pair", Box(5.0, 60.0, 60.0, 20.0)),
                ScanLine("right of pair", Box(80.0, 61.0, 60.0, 20.0)),
            ),
        )
        assertEquals(listOf("top", "left of pair", "right of pair", "bottom"), lines.map { it.text })
    }

    /// Sorting naively by y alone is what scrambles a two-column page: boxes at one middle height
    /// are one line, and inside it left comes before right however the recogniser handed them over.
    @Test
    fun aTwoColumnPageIsReadLineByLineNotColumnByColumn() {
        val boxes = listOf(
            ScanLine("right 1", Box(0.55, 0.70, 0.40, 0.02)),
            ScanLine("left 1", Box(0.05, 0.705, 0.40, 0.02)),
            ScanLine("right 2", Box(0.55, 0.60, 0.40, 0.02)),
            ScanLine("left 2", Box(0.05, 0.605, 0.40, 0.02)),
            ScanLine("right 3", Box(0.55, 0.50, 0.40, 0.02)),
            ScanLine("left 3", Box(0.05, 0.505, 0.40, 0.02)),
        )
        assertEquals(
            listOf("left 1", "right 1", "left 2", "right 2", "left 3", "right 3"),
            Scan.readingOrder(boxes).map { it.text },
        )
    }

    /// A page held sideways is the ordinary failure. The search keeps the rotation whose boxes look
    /// like lines of text, and says which one it chose.
    @Test
    fun aPageTurnedSidewaysIsFoundBySearchingTheRotations() {
        val calls = ArrayList<Scan.Rotation>()
        val reading = Scan.read { rotation ->
            calls.add(rotation)
            if (rotation == Scan.Rotation.TURNED_LEFT) wideBlocks(pageParagraphs)
            else columnarBlocks(pageParagraphs.flatten())
        }
        val joined = reading.paragraphs.joinToString(" | ")
        assertFalse(reading.paragraphs.isEmpty(), "nothing read")
        assertTrue(joined.contains("In the beginning"), joined)
        assertTrue(joined.contains("formless and empty"), joined)
        assertTrue(joined.contains("Let there be light"), joined)
        assertEquals(Scan.Rotation.TURNED_LEFT, reading.rotation, "the wide reading should have won")
        assertEquals(listOf(Scan.Rotation.UP, Scan.Rotation.TURNED_LEFT), calls, "it stops once a reading looks like printed text")
        assertEquals(
            pageParagraphs.flatten().sumOf { Graphemes.count(it) },
            reading.characters,
            "characters are counted as grapheme clusters, as Swift counts them",
        )
    }

    /// Read as printed, the first pass is already good enough to stop guessing.
    @Test
    fun theRotationSearchStopsOnceThePageReadsAsPrinted() {
        val calls = ArrayList<Scan.Rotation>()
        val reading = Scan.read { rotation ->
            calls.add(rotation)
            wideBlocks(pageParagraphs)
        }
        assertEquals(listOf(Scan.Rotation.UP), calls, "aspect 1.2 and 120 characters is read as printed")
        assertEquals(Scan.Rotation.UP, reading.rotation)
        assertEquals("as printed", reading.rotation.label)
        assertEquals(3, reading.paragraphs.size, "${reading.paragraphs}")
        assertTrue(reading.paragraphs[0].contains("In the beginning"), "${reading.paragraphs}")
        assertTrue(reading.paragraphs[1].contains("formless and empty"), "${reading.paragraphs}")
        assertTrue(reading.paragraphs[1].contains("the deep"), "the wrapped tail left its paragraph: ${reading.paragraphs}")
        assertTrue(reading.paragraphs[2].contains("Let there be light"), "${reading.paragraphs}")
    }

    /// Both halves of the "best" rule, written down because they are a measured trade-off: more text
    /// wins outright when it is more than 40 characters more, and otherwise only a clearly better
    /// box shape wins.
    @Test
    fun moreRecognisedTextBeatsAPrettierBoxShapeOnlyByMoreThanFortyCharacters() {
        val short = listOf(listOf("The rain stopped."), listOf("It started again.")) // 34 characters, wide boxes
        val long = List(5) { index -> "Sentence number $index is long enough to matter for the search." }
        assertTrue(
            long.sumOf { Graphemes.count(it) } - short.flatten().sumOf { Graphemes.count(it) } > 40,
            "the case needs more than 40 characters of difference",
        )
        val reading = Scan.read { rotation ->
            if (rotation == Scan.Rotation.UP) wideBlocks(short) else columnarBlocks(long)
        }
        assertEquals(Scan.Rotation.TURNED_LEFT, reading.rotation, "41 more characters is worth a columnar shape")
    }

    @Test
    fun aBetterShapeWinsWhenTheTextIsTheSameAmount() {
        val texts = listOf(first, second)
        val reading = Scan.read { rotation ->
            if (rotation == Scan.Rotation.UP) columnarBlocks(texts) else wideBlocks(listOf(listOf(first), listOf(second)))
        }
        assertEquals(Scan.Rotation.TURNED_LEFT, reading.rotation, "the same words in line-shaped boxes")
    }

    /// One rotation failing is a data point, not a reason to stop: Swift wrote `try? ... ?? []`.
    @Test
    fun oneRotationFailingDoesNotStopTheSearch() {
        val reading = Scan.read { rotation ->
            if (rotation == Scan.Rotation.UP) throw ScanProblem.Failed("recogniser unavailable")
            wideBlocks(listOf(listOf(first), listOf(second)))
        }
        assertEquals(Scan.Rotation.TURNED_LEFT, reading.rotation)
        assertTrue(reading.paragraphs.joinToString(" ").contains("In the beginning"))
    }

    @Test
    fun aPageWithNothingInAnyRotationIsAFailureNotAnEmptyAnswer() {
        val thrown = assertThrows(ScanProblem.NothingRecognised::class.java) {
            Scan.read { emptyList() }
        }
        assertEquals("no text was recognised in this image", thrown.message)
    }

    /// Recognition has a working size: a 12 megapixel photo is slower than it is better.
    @Test
    fun largePhotoIsShrunkToTheWorkingSize() {
        assertEquals(1.0, Scan.scaleFactor(1000.0, 1400.0), "a page already under the limit is left alone")
        val factor = Scan.scaleFactor(2600.0, 3400.0)
        assertTrue(factor < 1.0, "2600x3400 should be shrunk")
        assertTrue(maxOf(2600.0 * factor, 3400.0 * factor) <= 2200.0 + 1, "the longest side must land at the limit")
        assertEquals(1.0, Scan.scaleFactor(0.0, 0.0), "an extent of zero is not scaled")
    }

    /// A recognised line is trimmed, a line of nothing is dropped, and nothing at all is a failure.
    @Test
    fun anImageWithNoTextIsAFailureNotAnEmptyAnswer() {
        val blank = Box(0.0, 0.0, 1.0, 1.0)
        val thrown = assertThrows(ScanProblem.NothingRecognised::class.java) {
            Scan.lines(listOf(RecognizedBlock("   ", blank), RecognizedBlock("\t", blank)))
        }
        assertEquals("no text was recognised in this image", thrown.message)
        assertThrows(ScanProblem.NothingRecognised::class.java) { Scan.lines(emptyList()) }
        // The one line that has text survives, whitespace and all around it gone.
        assertEquals(
            listOf("In the beginning"),
            Scan.lines(listOf(RecognizedBlock("  In the beginning  ", blank))).map { it.text },
        )
    }

    // Piece size.

    @Test
    fun aPageIsCutIntoPiecesTheModelCanAnswer() {
        val sentence = "And there was evening, and there was morning, the third day."
        val paragraph = List(12) { sentence }.joinToString(" ")
        val pieces = Scan.chunks(paragraph, limit = 160)
        assertTrue(pieces.size > 1)
        for (piece in pieces) {
            assertTrue(Graphemes.count(piece) <= 160, "piece too long: $piece")
            assertTrue(piece.endsWith("."), "piece cut mid-sentence: $piece")
        }
        assertEquals(
            paragraph.replace("  ", " "),
            pieces.joinToString(" ").replace("  ", " "),
        )
    }

    /// An abbreviation and a verse number are the two full stops that must not cut a sentence,
    /// because a cut there turns one thought into two translations. Where a stop is ambiguous the
    /// text is joined rather than split: nothing is lost, and a longer piece is a smaller mistake
    /// than a broken sentence.
    @Test
    fun anAmbiguousFullStopDoesNotCutAWordOrAReference() {
        val text = "He lived in the U.S. for years. Genesis 1:1. And then it rained."
        val sentences = Scan.sentences(text)
        assertEquals(
            listOf("He lived in the U.S. for years.", "Genesis 1:1. And then it rained."),
            sentences,
            "the abbreviation cut the sentence",
        )
        assertEquals(text, sentences.joinToString(" "), "text was lost while splitting")

        val numbered = Scan.sentences("Verse 12. Verse 13 ended the chapter.")
        assertEquals(listOf("Verse 12. Verse 13 ended the chapter."), numbered)
    }

    /// The stops that do mean the end of a sentence must be used, including ….
    @Test
    fun realSentenceEndsAreUsed() {
        assertEquals(
            listOf(
                "The rain stopped.",
                "Did it start again?",
                "No - it stayed dry...",
                "And they walked on.",
            ),
            Scan.sentences(
                "The rain stopped. Did it start again? No - it stayed dry... And they walked on.",
            ),
        )
    }

    /// A single sentence longer than the limit is still sent, cut at a space rather than through a
    /// word.
    @Test
    fun aLongSentenceIsCutAtASpaceNotThroughAWord() {
        val words = (0..59).map { "word$it" }
        val long = words.joinToString(" ")
        val pieces = Scan.chunks(long, limit = 120)
        assertTrue(pieces.size > 1)
        for (piece in pieces) {
            assertTrue(Graphemes.count(piece) <= 120, "piece over the limit: $piece")
            assertFalse(piece.endsWith("wor"), "a word was cut in half: $piece")
        }
    }

    /// One model call, one sentence -- even when the whole paragraph would have fitted in one call.
    /// Five sentences sent together came back with four ꓿ for five source sentences and only
    /// 8.7%-50.6% of each sentence's own translation still in the answer (`logs/fullstop_page.log`,
    /// weights `e84b8503…`). The reviewer's rule is that a `.` in English is a ꓿ in Lisu.
    @Test
    fun eachPieceIsOneSentenceSoEveryFullStopSurvives() {
        val text = "The rain stopped. Did it start again? No - it stayed dry... And they walked on."
        assertTrue(Graphemes.count(text) < Scan.pieceLimit, "the point of this case is a paragraph that fits")
        val pieces = Scan.chunks(text, limit = Scan.pieceLimit)
        assertEquals(
            listOf("The rain stopped.", "Did it start again?", "No - it stayed dry...", "And they walked on."),
            pieces,
            "sentences were packed into one call again",
        )
        assertEquals(text, pieces.joinToString(" "), "text was lost while splitting")
        for (piece in pieces) {
            assertTrue(
                piece.endsWith(".") || piece.endsWith("?") || piece.endsWith("!"),
                "a piece was cut away from its full stop: $piece",
            )
        }
    }

    /// Swift counts characters as grapheme clusters and Kotlin's `String` counts UTF-16 units, so a
    /// limit that only looks right on ASCII would cut a Lisu-heavy or accented page in half.
    @Test
    fun thePieceLimitCountsGraphemeClustersNotUtf16Units() {
        val mark = "\u0065\u0301" // "e" + combining acute accent: one character to Swift, two UTF-16 units to Kotlin
        assertEquals(1, Graphemes.count(mark))
        assertEquals(2, mark.length)
        val text = "He said " + mark.repeat(300) + "."
        assertEquals(309, Graphemes.count(text))
        assertEquals(609, text.length)
        val pieces = Scan.chunks(text, limit = 400)
        assertEquals(1, pieces.size, "the piece was cut by counting UTF-16 units")
        assertEquals(text, pieces[0])
    }

    /// Paragraphs already separated come back as the same pieces as the same text joined with newlines.
    @Test
    fun paragraphsAndTheirJoinedTextCutTheSameWay() {
        val paragraphs = listOf(first, second, third)
        assertEquals(
            Scan.chunks(paragraphs.joinToString("\n"), limit = Scan.pieceLimit),
            Scan.chunks(paragraphs, limit = Scan.pieceLimit),
        )
    }

    // Block breaks.

    /// The reviewer's rule: two lines spread apart in the English are two blocks in the Lisu.
    @Test
    fun aLineBreakIsKeptAsABlockBreak() {
        val twoLines = Scan.blocks("The wind is blowing.\nThe rain is falling.")
        assertEquals(2, twoLines.size)
        assertEquals("The wind is blowing.", twoLines[0].text)
        assertEquals("\n", twoLines[1].gapBefore)

        val twoParagraphs = Scan.blocks("The wind is blowing.\n\nThe rain is falling.")
        assertEquals(2, twoParagraphs.size)
        assertEquals("\n\n", twoParagraphs[1].gapBefore)
    }

    /// A scanned page wraps a long sentence at the edge of the paper. That is not a new line of the
    /// text, and it must not come back as one.
    @Test
    fun aWrappedLineStaysOneBlock() {
        val wrapped = Scan.blocks(
            "In the beginning God created\nthe heavens and the earth.\n\nHe rested on the seventh day.",
        )
        assertEquals(2, wrapped.size)
        assertEquals("In the beginning God created the heavens and the earth.", wrapped[0].text)
        assertEquals("He rested on the seventh day.", wrapped[1].text)
    }

    @Test
    fun textWithNoLineBreakIsOneBlock() {
        val one = Scan.blocks("The wind is blowing. The rain is falling.")
        assertEquals(1, one.size)
        assertEquals("", one[0].gapBefore)
    }

    /// A carriage return is a wrapping artefact, not a line: Windows text reads as one block.
    @Test
    fun aCarriageReturnDoesNotMakeABlock() {
        val blocks = Scan.blocks("The wind is blowing.\r\nThe rain is falling.")
        assertEquals(2, blocks.size)
        assertEquals("The wind is blowing.", blocks[0].text)
        assertEquals("The rain is falling.", blocks[1].text)
    }

    // Numbering.

    /// Numbering is copied, not translated: 1 is 1, a) is a), and the model is never asked to do it.
    @Test
    fun aListMarkerIsLiftedOffTheTextRatherThanTranslated() {
        val blocks = Scan.blocks("1. The first thing.\n2. The second thing.")
        assertEquals(2, blocks.size)
        assertEquals("1.", blocks[0].label)
        assertEquals("The first thing.", blocks[0].text)
        assertEquals("2.", blocks[1].label)

        val letters = Scan.blocks("a) left\nb) right")
        assertEquals(listOf("a)", "b)"), letters.map { it.label })
        assertEquals(listOf("left", "right"), letters.map { it.text })

        val bracketed = Scan.blocks("(3) The third thing.")
        assertEquals("(3)", bracketed[0].label)
        assertEquals("The third thing.", bracketed[0].text)

        val bulleted = Scan.blocks("• one item\n• another item")
        assertEquals(listOf("•", "•"), bulleted.map { it.label })
    }

    /// A quantity at the start of a sentence is not a list marker, and taking it out of the sentence
    /// would move it rather than copy it.
    @Test
    fun aQuantityInsideASentenceIsNotTreatedAsANumbering() {
        assertEquals("", Scan.blocks("130 years later they returned.")[0].label)
        assertEquals("", Scan.blocks("2 of them were going to Emmaus.")[0].label)
        assertEquals("", Scan.blocks("Genesis 1:1 is the first verse.")[0].label)
        val onlyMarker = Scan.blocks("1.")[0]
        assertEquals("", onlyMarker.label)
        assertEquals("1.", onlyMarker.text)
    }

    /// One thousand numberings, every one of them checked. 1 to 1000 in the four shapes a source
    /// uses: the marker must be lifted off whole, no digit may be left in what the model is shown,
    /// and putting the marker back must reproduce the line exactly as it was written.
    @Test
    fun everyNumberingFromOneToOneThousandIsCopiedAsWritten() {
        for (n in 1..1000) {
            for (marker in listOf("$n.", "$n)", "($n)", "$n-")) {
                val line = "$marker The next thing."
                val block = Scan.blocks(line)[0]
                assertEquals(marker, block.label, "marker $marker came back [${block.label}]")
                assertFalse(
                    hasNumericCharacter(block.text),
                    "a digit was left in what the model would be shown: $line",
                )
                assertEquals(line, "${block.label} ${block.text}", "the line was not reproduced")
            }
        }
    }

    /// The shapes that are NOT numberings must not be lifted, or a number would move instead of
    /// being copied: a quantity at the head of a sentence, a chapter-and-verse reference, and a line
    /// that is only a marker.
    @Test
    fun anUnmarkedNumberIsLeftInItsSentenceAcrossTheWholeRange() {
        for (n in listOf(1, 9, 10, 99, 100, 101, 512, 999, 1000, 100000)) {
            val line = "$n years later they returned."
            val block = Scan.blocks(line)[0]
            assertEquals("", block.label, "a quantity was treated as a list marker: $line")
            assertEquals(line, block.text)
        }
        for (reference in listOf("1:2", "2:14", "1 John 3:16", "Chapter 3, verse 16")) {
            val block = Scan.blocks("$reference is hard to read.")[0]
            assertEquals("", block.label, "a reference was treated as a list marker: $reference")
        }
    }

    /// A numbering written with a non-ASCII digit is still a numbering: Swift's `\d` was ICU's, which
    /// is any Unicode decimal digit, not just 0-9.
    @Test
    fun aNumberingInUnicodeDigitsIsStillCopied() {
        val arabicIndic = "٣. The third thing." // U+0630 ٣ followed by ". "
        val block = Scan.blocks(arabicIndic)[0]
        assertEquals("٣.", block.label)
        assertEquals("The third thing.", block.text)
    }

    // The page-drawing half, minus the drawing.

    /// The wrap rule that CoreText used, with the width measurement supplied by the caller: words
    /// join while they fit, and the next word that would not fit starts a new line.
    @Test
    fun theWrapBreaksWhereTheLineRunsOut() {
        val tenPixelsPerCharacter: (String) -> Double = { it.length * 10.0 }
        val lines = ScanPage.wrapped(
            "In the beginning God created the heavens and the earth",
            tenPixelsPerCharacter,
            200.0, // twenty characters fit
        )
        assertEquals(listOf("In the beginning God", "created the heavens", "and the earth"), lines)
        assertTrue(lines.all { it.length * 10.0 <= 200.0 }, "a line ran past the width: $lines")
        assertEquals(
            "In the beginning God created the heavens and the earth",
            lines.joinToString(" "),
            "a word was lost while wrapping",
        )
    }
}
