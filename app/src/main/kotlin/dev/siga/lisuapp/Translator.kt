package dev.siga.lisuapp

import android.content.Context
import android.os.Build
import android.util.Log
import dev.siga.lisukit.BanRules
import dev.siga.lisukit.DecodeConfidence
import dev.siga.lisukit.DecodeOptions
import dev.siga.lisukit.NewWords
import dev.siga.lisukit.Graphemes
import dev.siga.lisukit.NewWordsMatch
import dev.siga.lisukit.Numbers
import dev.siga.lisukit.Scan
import dev.siga.lisukit.ScanBlock
import dev.siga.lisukit.ServedRules
import dev.siga.lisukit.TextRules
import dev.siga.lisukit.Translation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The generation side of the app, ported from `ios/LisuApp/Sources/Translator.swift`.
 *
 * Two pieces, exactly as iOS splits them. [ModelHolder] owns the weights and the two ONNX graphs:
 * it loads once, on a worker, and hands the same runner to everyone. [Translator] is one sentence
 * or one paragraph at a time: it keeps the shape of what was asked, copies the digits through
 * untranslated, lets the reviewer's pinned glosses answer before the model is asked, and adds up
 * the tokens the chat quotes under the bubble.
 *
 * What iOS does with MLX memory (`Memory.cacheLimit = 384 MB`, `Memory.clearCache()` after every
 * call) has no Android counterpart: ONNX Runtime owns its own arena and the graphs are opened once
 * instead of re-allocated per step, which is the whole reason the iOS cache cap was needed.
 */

/** Swift's `trimmingCharacters(in: .whitespacesAndNewlines)`, written out. */
internal fun trimLisuWhitespace(text: String): String {
    // The same set `Numbers.kt` uses: ASCII whitespace plus the three line-ish characters Apple's
    // character set carries. Kotlin's `trim()` disagrees on a non-breaking space and on U+0085.
    val whitespace = setOf(0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x85, 0x2028, 0x2029)
    val start = text.trimStart { it.code in whitespace }
    return start.trimEnd { it.code in whitespace }
}

/** The seams LisuKit's decoder asks the app to fill, wired to the real rules. */
internal object LisuServedRules : ServedRules {
    override fun question(text: String): String = NewWordsMatch.question(text)

    override fun collapseRepeatedOutput(text: String): String = TextRules.collapseRepeatedOutput(text)
}

internal object LisuBanRules : BanRules {
    override fun bannedByNgram(history: List<Int>, size: Int): Set<Int> =
        TextRules.bannedByNgram(history, size)

    override fun bannedBytes(history: List<Int>): Set<Int> = TextRules.bannedBytes(history)
}

/** How far the 550 MB of weights has got. iOS shows one of these states in Settings. */
sealed interface ModelLoadState {
    /** Nothing asked for yet. */
    data object Idle : ModelLoadState

    /** Bytes in place, as a fraction of the whole model. */
    data class Loading(val percentage: Float) : ModelLoadState

    /** Both graphs are open and a translation can run. */
    data object Ready : ModelLoadState

    /** Why it did not load, in the detail iOS prints: what was said, and what was found on disk. */
    data class Failure(val reason: String) : ModelLoadState
}

/**
 * The model, loaded once and reused.
 *
 * [runner] is the only way in: the first caller loads, everyone after it gets the same runner, and
 * [state] is what a screen shows while that happens. The copy into private files and the sha256
 * check are `ModelStore.prepare()`'s; a broken install fails here rather than translating with
 * whatever is on disk.
 */
class ModelHolder(private val context: Context) {

    private val store = ModelStore(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loading = Mutex()
    private var opened: OnnxByT5Runner? = null

    private val loadState = MutableStateFlow<ModelLoadState>(ModelLoadState.Idle)
    val state: StateFlow<ModelLoadState> = loadState

    /** What Settings quotes, the same four lines iOS prints after a load. */
    var modelName: String? = null
        private set
    var modelMegabytes: Double = 0.0
        private set
    var modelLoadSeconds: Double = 0.0
        private set
    var deviceName: String = Build.MODEL
        private set
    var modelError: String = ""
        private set

    /** Starts the load without waiting for it, the way iOS's `.task { translator.load() }` does. */
    fun load() {
        scope.launch {
            try {
                runner()
            } catch (_: Exception) {
                // The reason is already in `state` and in `modelError`; a launch has nobody to
                // rethrow to.
            }
        }
    }

    /** The runner, loading the model first if this is the first call. */
    suspend fun runner(): OnnxByT5Runner = loading.withLock {
        opened?.let { return@withLock it }

        val started = System.nanoTime()
        loadState.value = ModelLoadState.Loading(0f)
        try {
            val totalBytes = ModelAssets.manifest(context).files.sumOf { it.bytes }.coerceAtLeast(1L)
            val ticker = scope.launch { reportBytesInPlace(totalBytes) }
            val prepared = try {
                withContext(Dispatchers.IO) { store.prepare() }
            } finally {
                ticker.cancel()
            }
            // The graphs are on disk and verified; what is left is opening them.
            loadState.value = ModelLoadState.Loading(0.95f)
            val config = withContext(Dispatchers.IO) { OnnxModels.readConfig(context) }
            val runner = withContext(Dispatchers.IO) { OnnxModels.open(prepared, config) }

            val seconds = (System.nanoTime() - started) / 1_000_000_000.0
            val megabytes = prepared.manifest.files.sumOf { it.bytes } / 1_048_576.0
            modelName = prepared.manifest.checkpoint
            modelMegabytes = megabytes
            modelLoadSeconds = seconds
            modelError = ""
            opened = runner
            loadState.value = ModelLoadState.Ready
            Log.i(
                "lisu",
                "model ${prepared.manifest.checkpoint} (%.0f MB) loaded in %.2f s on ${Build.MODEL}"
                    .format(megabytes, seconds),
            )
            return@withLock runner
        } catch (error: Exception) {
            // An empty error message says nothing, so record what was asked for as well as what
            // was said, the way iOS appends the folder it looked in and the bytes it found there.
            val reason = "${error.message ?: error.javaClass.simpleName} " +
                "[${error.javaClass.name}] -- ${describeModelFolder()}"
            modelError = reason
            loadState.value = ModelLoadState.Failure(reason)
            Log.e("lisu", "model load failed: $reason")
            throw error
        }
    }

    /** Closes both graphs. A later [runner] loads again from the verified files on disk. */
    fun close() {
        scope.cancel()
        opened?.close()
        opened = null
        loadState.value = ModelLoadState.Idle
    }

    /**
     * The one part of loading a 550 MB model that can actually be watched: `prepare()` writes each
     * graph to `<name>.tmp` and renames it when the digest matches, so the bytes under the model
     * directory are the bytes that have arrived. Reported as a fraction of the manifest total, and
     * only up to 0.9 -- opening the graphs is the rest, and it has no byte count to read.
     */
    private suspend fun reportBytesInPlace(totalBytes: Long) {
        var best = 0f
        while (true) {
            val directory = store.directory
            val inPlace = directory.listFiles()?.sumOf { it.length() } ?: 0L
            val fraction = minOf(inPlace.toFloat() / totalBytes.toFloat(), 0.9f)
            if (fraction > best) {
                best = fraction
                loadState.value = ModelLoadState.Loading(fraction)
            }
            delay(200)
        }
    }

    /** What the app has on disk, so a failed load says what was there rather than only what it said. */
    private fun describeModelFolder(): String {
        val directory = store.directory
        val sizes = directory.listFiles()?.filter { it.isFile }?.map { "${it.name} ${it.length()} bytes" }
            ?: emptyList()
        return "${directory.path}: " + (if (sizes.isEmpty()) "empty" else sizes.joinToString(", "))
    }
}

/**
 * One sentence, or one paragraph, put to the model.
 *
 * Every call runs on a worker and one at a time -- iOS runs generation on a serial queue for the
 * same reason: two beam searches at once on a phone is the difference between a slow app and a
 * killed one.
 */
class Translator(private val runner: dev.siga.lisukit.ByT5Runner) {

    private val generation = Mutex()

    /**
     * The paragraph, as asked.
     *
     * Returns the answer with the blocks' breaks kept, and the tokens every model call used. The
     * text is trimmed and its number words turned into digits first, the way `sendParagraph` does
     * on iOS, so `translate("one hundred thirty people")` asks the model about 130 people.
     */
    suspend fun translate(text: String): Translation.Measured = translate(text, DecodeOptions())

    /** The same with the search tuned, and with the reviewer's pinned glosses allowed or not. */
    suspend fun translate(
        text: String,
        options: DecodeOptions,
        pins: Boolean = true,
    ): Translation.Measured = withContext(Dispatchers.Default) {
        generation.withLock { generateParagraph(text, options, pins) }
    }

    /**
     * The paragraph, piece by piece. The order is the iOS one, and each step is there for a reason
     * written in iOS's own comments: the shape of what was asked is kept, digits are copied rather
     * than translated, a reviewer sentence goes to the model whole, and a pinned gloss answers
     * before the model is asked at all.
     */
    private fun generateParagraph(text: String, options: DecodeOptions, pins: Boolean): Translation.Measured {
        val asked = askedText(text)
        val blocks = Scan.blocks(asked)
        val answered = ArrayList<String>()
        val gaps = ArrayList<String>()
        var inputTokens = 0
        var outputTokens = 0
        var calls = 0
        // What each model call measured about its own piece. A pinned gloss and a copied number
        // never reach the model, so they never contribute a measurement here.
        val confidences = ArrayList<DecodeConfidence>()

        for (block in blocks) {
            val pieces = ArrayList<String>()
            // A sentence the reviewer typed keeps its digits where *they* put them, so it goes to
            // the model whole. Every other block is cut at each number by `Numbers.fragments` and
            // the digits are copied through: 1 = 1, 9999 = 9999.
            val reviewerSentence = NewWordsMatch.isReviewerSentence(block.text)
            val fragments =
                if (reviewerSentence) listOf(block.text) else Numbers.fragments(block.text)
            for (fragment in fragments) {
                if (Numbers.isNumber(fragment)) {
                    pieces.add(fragment)
                    continue
                }
                for (piece in Scan.chunks(fragment, Scan.pieceLimit)) {
                    val pinned = if (pins) NewWords.pin(piece) else null
                    if (pinned != null) {
                        pieces.add(pinned)
                        continue
                    }
                    val measured = Translation.translateMeasured(
                        piece,
                        runner,
                        options,
                        LisuServedRules,
                        LisuBanRules,
                    )
                    pieces.add(measured.text)
                    inputTokens += measured.inputTokens
                    outputTokens += measured.outputTokens
                    confidences += measured.confidence
                    calls += 1
                }
            }
            val finished = pieces.filter { it.isNotEmpty() }.joinToString(" ")
            answered.add(if (block.label.isEmpty()) finished else "${block.label} $finished")
            gaps.add(block.gapBefore)
        }

        Log.i(
            "lisu",
            "paragraph %d characters in %d model calls over %d blocks (%d numbered) -> %d tokens out"
                .format(Graphemes.count(asked), calls, blocks.size, blocks.count { it.label.isNotEmpty() }, outputTokens),
        )
        return Translation.Measured(
            assembled(answered, gaps),
            inputTokens,
            outputTokens,
            DecodeConfidence.combine(confidences),
        )
    }

    companion object {
        /** The question the model is really put: trimmed, with number words turned into digits. */
        fun askedText(text: String): String = Numbers.inWords(trimLisuWhitespace(text)).text

        /**
         * The asked text with its numbering lifted off and its blocks joined, which is what iOS
         * compares the answer's digits against -- the bubble shows the whole asked text, but the
         * labels are never put to the model.
         */
        fun askedBody(text: String): String = Scan.blocks(askedText(text)).joinToString("\n") { it.text }

        /** The digit runs in a piece of text, in the order they appear: "John 3:16" gives 3 and 16. */
        fun digitRuns(text: String): List<String> {
            val runs = ArrayList<String>()
            val current = StringBuilder()
            for (character in text) {
                if (character.isDigit()) {
                    current.append(character)
                } else if (current.isNotEmpty()) {
                    runs.add(current.toString())
                    current.clear()
                }
            }
            if (current.isNotEmpty()) runs.add(current.toString())
            return runs
        }

        /**
         * A number that was asked for and did not come back, said out loud. Most of the corpus rows
         * that have a number still drop it, and an answer with no number in it looks exactly like a
         * translation of a sentence that had no number in it.
         */
        fun numberWarning(asked: String, answer: String): String? {
            val wanted = digitRuns(asked)
            if (wanted.isEmpty()) return null
            if (digitRuns(answer) == wanted) return null
            return "The number " + wanted.joinToString(", ") +
                " did not come through. Add it to the Lisu where it belongs."
        }

        /** [numberWarning] for the text as it was typed, which is what a chat bubble needs. */
        fun numberWarningFor(text: String, answer: String): String? = numberWarning(askedBody(text), answer)

        /** Digits in, the same digits out in the same order, or the number is gone. */
        fun digitsKept(expected: String, answer: String): Boolean {
            val want = expected.filter { it.isDigit() }
            val got = answer.filter { it.isDigit() }
            return want == got
        }

        /** How a set of blocks was separated, in words: a line break or a blank line. */
        fun gaps(blocks: List<ScanBlock>): String {
            val names = blocks.drop(1).map { if (it.gapBefore == "\n\n") "a blank line" else "a line break" }
            return if (names.isEmpty()) "nothing" else names.joinToString(", ")
        }

        /** The answer put back together the way the question was laid out. */
        fun assembled(answers: List<String>, gaps: List<String>): String {
            val out = StringBuilder()
            answers.forEachIndexed { index, answer ->
                if (index > 0) out.append(gaps[index])
                out.append(answer)
            }
            return out.toString()
        }

        /**
         * Characters that are not Fraser Lisu, not a Lisu punctuation mark, and not the ordinary
         * punctuation the reviewer's own text uses. Reported as code points, because the eye cannot
         * tell ꓲ from 겲 and the whole point is that it cannot.
         */
        fun foreignCharacters(text: String): String {
            val allowed = (0x20..0x7E).toSet().minus((0x41..0x5A).toSet()).minus((0x61..0x7A).toSet())
            val curly = setOf(0x2018, 0x2019, 0x201C, 0x201D, 0x2010, 0x2013, 0x2014, 0x2026)
            val stray = ArrayList<String>()
            var index = 0
            while (index < text.length) {
                val value = text.codePointAt(index)
                index += Character.charCount(value)
                if (value in 0xA4D0..0xA4FF) continue
                if (value == 0x02CD || value == 0x02D7) continue
                if (allowed.contains(value)) continue
                if (curly.contains(value)) continue
                stray.add("U+%04X".format(value))
            }
            return if (stray.isEmpty()) "clean" else "stray " + stray.joinToString(" ")
        }
    }
}
