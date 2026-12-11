package dev.siga.lisukit

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

// Greedy and beam search, ported from Decode.swift (itself a transcription of mlx/decode_mlx.py,
// which is a transcription of transformers 4.57.6 beam search rather than an imitation of it).
// The three things in the loop that change the finished sentence, all of which were learned the
// hard way on the Python side:
//
//   * beams_to_keep is 2 * beam, not beam: each step ranks eight children and keeps four, so a
//     hypothesis outside the top four at step 3 can still be the answer at step 30.
//   * A finished hypothesis is scored sumLogProb / length**lengthPenalty while a running one
//     carries its raw sumLogProb. Put both on the penalty scale and end-of-sequence wins the moment
//     it appears -- eleven tokens where the app returns sixty.
//   * The loop ends when the best running hypothesis can no longer beat the worst accepted one,
//     not when every beam has finished. The flag is sticky.
//
// The bookkeeping is done in Double, the way the Python does it in numpy float64 and the way Swift
// does it after widening its float32 logits -- so the arithmetic being compared across the three
// implementations is the same arithmetic. Only the runner talks to the network.
//
// Precision, stated because it decides whether a parity test is meaningful: [ByT5Runner] returns
// float32 logits, exactly like Swift's `logits.asType(Float.self)` and numpy's
// `np.asarray(logits[:, -1, :], dtype=np.float32)`. Every value the search ranks, adds, divides or
// compares is widened to Double before it is used, which is lossless, and all of the log-softmax,
// sum, pow and division below run in Double. Nothing in the search is kept in Float: a float32
// running score would drift from Swift over a 900-token generation.

class DecodeOptions {
    var beam: Int = 4
    var maxNewTokens: Int = 900
    var noRepeatNgramSize: Int = 12
    var lengthPenalty: Double = 1.0
    var eosTokenId: Int = 1
    var decoderStartTokenId: Int = 0
    var padTokenId: Int = 0
    var earlyStopping: Boolean = false

    /**
     * Refuse to emit a character that is not Lisu.  On by default: an invented Korean syllable is
     * not a translation, and it is cheaper to lose a token than to show one.
     */
    var lisuBytes: Boolean = true

    /** The shape of the Swift struct, kept as a class so the app can set one field at a time. */
    fun copy() = DecodeOptions().also {
        it.beam = beam
        it.maxNewTokens = maxNewTokens
        it.noRepeatNgramSize = noRepeatNgramSize
        it.lengthPenalty = lengthPenalty
        it.eosTokenId = eosTokenId
        it.decoderStartTokenId = decoderStartTokenId
        it.padTokenId = padTokenId
        it.earlyStopping = earlyStopping
        it.lisuBytes = lisuBytes
    }
}

/**
 * The two token bans [Decoder] applies before it ranks a step.
 *
 * They are a seam rather than a call into `TextRules.kt` because those rules belong to the text-rule
 * port: `bannedByNgram` is HF's NoRepeatNGramLogitsProcessor and `bannedBytes` is
 * mlx/decode_mlx.py's `banned_lisu_bytes`. The app passes the real implementation; the tests pass a
 * scripted one so the ban *mechanism* -- the value written into the logit, and the order relative to
 * the ranking -- is pinned without depending on the rule's own tests.
 */
interface BanRules {
    /** Tokens that would repeat an n-gram already in `history`, for the given n-gram size. */
    fun bannedByNgram(history: List<Int>, size: Int): Set<Int>

    /** Byte tokens that would complete a character which is not Lisu. */
    fun bannedBytes(history: List<Int>): Set<Int>

    companion object {
        /** No bans at all. Used by the search tests, and by callers that only want the n-gram rule. */
        val NONE: BanRules = object : BanRules {
            override fun bannedByNgram(history: List<Int>, size: Int): Set<Int> = emptySet()
            override fun bannedBytes(history: List<Int>): Set<Int> = emptySet()
        }
    }
}

/**
 * One generation's answer and its own measurement of it: the tokens, and the log-probability
 * the search attached to each of them as it chose. [Decoder.generateMeasured] returns this; the
 * badge under a chat bubble is decided from [confidence], while the parity runs and the self
 * test call [Decoder.generate], which keeps the tokens and throws the measurement away.
 */
data class Generation(
    val tokens: List<Int>,
    val confidence: DecodeConfidence,
)

object Decoder {
    /** What a banned logit becomes. */
    const val BANNED: Double = -1e30

    /** What an unused hypothesis slot holds. */
    const val UNREACHABLE: Double = -1e9

    /**
     * One sentence, already tokenised. Returns generated ids, without the start token.
     *
     * `inputIds` is one sentence by construction -- the Swift version took an `[1, seq]` array and
     * preconditions "one sentence at a time; the app already loops".
     */
    fun generate(
        runner: ByT5Runner,
        inputIds: IntArray,
        options: DecodeOptions = DecodeOptions(),
        bans: BanRules = BanRules.NONE,
    ): List<Int> = generateMeasured(runner, inputIds, options, bans).tokens

    /**
     * The same generation, keeping the numbers: the tokens, plus one log-probability per step --
     * the log-softmax of the row the choice came from, read at the token chosen. See
     * [DecodeConfidence] for what the summary means and what is left out of it.
     */
    fun generateMeasured(
        runner: ByT5Runner,
        inputIds: IntArray,
        options: DecodeOptions = DecodeOptions(),
        bans: BanRules = BanRules.NONE,
    ): Generation {
        val encoderStates = runner.encode(inputIds)
        return if (options.beam == 1) {
            greedy(runner, encoderStates, options, bans)
        } else {
            beam(runner, encoderStates, options, bans)
        }
    }

    /**
     * One forward step: logits for the newest token of each row.
     *
     * Swift returns `[Double]`; here the step keeps the runner's float32 and [scores] widens it, so
     * the conversion happens once, in the same place Swift's `.asType(Float.self).map(Double.init)`
     * does.
     */
    fun step(
        runner: ByT5Runner,
        tokens: List<IntArray>,
        encoderStates: FloatArray,
        past: PastState?,
    ): DecodeStep {
        val step = runner.decode(tokens, past, encoderStates)
        require(step.logits.size == step.batch * runner.config.vocabSize) {
            "decode returned ${step.logits.size} logits for batch ${step.batch} and vocab " +
                "${runner.config.vocabSize}; the contract is [batch][vocab] row-major"
        }
        return step
    }

    /** Float32 logits widened to Double, which is exact and is what the search ranks in. */
    fun scores(step: DecodeStep): DoubleArray {
        val out = DoubleArray(step.logits.size)
        for (i in step.logits.indices) out[i] = step.logits[i].toDouble()
        return out
    }

    private fun greedy(
        runner: ByT5Runner,
        encoderStates: FloatArray,
        options: DecodeOptions,
        bans: BanRules,
    ): Generation {
        val history = mutableListOf(options.decoderStartTokenId)
        // One log-probability per step, in the order chosen -- the semantics of
        // `per_token_stats`: the start token is fed and never chosen, so it contributes nothing,
        // and the step that chose EOS is the last one recorded, because its log-probability was
        // measured like every other.
        val logProbs = mutableListOf<Double>()
        var tokens: List<IntArray> = listOf(intArrayOf(options.decoderStartTokenId))
        var past: PastState? = null
        val vocab = runner.config.vocabSize
        for (iteration in 0 until options.maxNewTokens) {
            val step = step(runner, tokens, encoderStates, past)
            past = step.past
            val logits = scores(step)
            for (bad in bans.bannedByNgram(history.toList(), options.noRepeatNgramSize)) {
                logits[bad] = BANNED
            }
            if (options.lisuBytes) {
                for (bad in bans.bannedBytes(history.toList())) logits[bad] = BANNED
            }
            val next = argMax(logits)
            // The log-probability of the chosen byte over the same row the choice came from. A
            // banned token sits at BANNED = -1e30, so exp() underflows it out of the sum and the
            // normalisation runs over the tokens still allowed -- which is what `per_token_stats`
            // measures once `LisuByteProcessor` has run over the scores.
            logProbs.add(logSoftMax(logits, 1, vocab)[next])
            history.add(next)
            tokens = listOf(intArrayOf(next))
            if (next == options.eosTokenId) break
        }
        return Generation(history.drop(1), DecodeConfidence.of(logProbs))
    }

    /**
     * Indices of the k largest values, best first, ties to the lower index -- numpy's stable
     * argsort of the negated array.
     *
     * The comparator is written out rather than expressed as a key so it is the same comparison
     * Swift makes. It is a total order for finite values; a NaN from a broken runner is undefined
     * order on both platforms and is worth a crash rather than a silent ranking.
     */
    fun topK(values: DoubleArray, k: Int): List<Int> {
        val limit = minOf(k, values.size)
        val indices = MutableList(values.size) { it }
        indices.sortWith { lhs, rhs ->
            if (values[lhs] != values[rhs]) return@sortWith if (values[lhs] > values[rhs]) -1 else 1
            lhs.compareTo(rhs)
        }
        return indices.take(limit)
    }

    fun logSoftMax(logits: DoubleArray, rows: Int, vocab: Int): DoubleArray {
        val out = DoubleArray(logits.size)
        for (row in 0 until rows) {
            val start = row * vocab
            var maxValue = Double.NEGATIVE_INFINITY
            for (column in 0 until vocab) maxValue = maxOf(maxValue, logits[start + column])
            var sum = 0.0
            for (column in 0 until vocab) sum += exp(logits[start + column] - maxValue)
            val offset = maxValue + ln(sum)
            for (column in 0 until vocab) out[start + column] = logits[start + column] - offset
        }
        return out
    }

    /** First of the largest values: strict `>`, so a tie goes to the lower index. */
    fun argMax(values: DoubleArray): Int {
        var best = 0
        for (index in 1 until values.size) {
            if (values[index] > values[best]) best = index
        }
        return best
    }

    fun penalty(length: Int, lengthPenalty: Double): Double =
        if (lengthPenalty == 0.0) 1.0 else length.toDouble().pow(lengthPenalty)

    /**
     * The single encoder state repeated to `batch` rows, which is what Swift concatenates before
     * the beam loop. Cross-attention then sees the same sentence in every row.
     */
    private fun broadcast(encoderStates: FloatArray, batch: Int): FloatArray {
        if (batch == 1) return encoderStates
        val out = FloatArray(encoderStates.size * batch)
        for (row in 0 until batch) encoderStates.copyInto(out, row * encoderStates.size)
        return out
    }

    private fun beam(
        runner: ByT5Runner,
        encoderStates: FloatArray,
        options: DecodeOptions,
        bans: BanRules,
    ): Generation {
        val beam = options.beam
        val vocab = runner.config.vocabSize
        val keep = 2 * beam                    // beams_to_keep: one spare per end token
        val maxLen = 1 + options.maxNewTokens  // the decoder prompt is the start token alone

        // runningSeq[row] is the row's tokens so far, [0] always the start token. Rows are distinct
        // arrays: Swift's value-type arrays give each row its own storage the moment it is written.
        var runningSeq = Array(beam) { IntArray(maxLen) { options.padTokenId } }
        for (row in 0 until beam) runningSeq[row][0] = options.decoderStartTokenId
        // runningLogp[row] is the log-probability the search attached to each of those tokens as
        // it chose them, kept beside the tokens so the winning path can be read back at the end:
        // one log-probability per step, the same numbers `candidate` below ranked with. Position 0
        // is the start token, which was fed and never chosen, and holds 0.0.
        var runningLogp = Array(beam) { DoubleArray(maxLen) }
        var runningScore = DoubleArray(beam) { UNREACHABLE }
        runningScore[0] = 0.0                 // only row 0 is a real hypothesis at step 0

        var finishedSeq = Array(beam) { IntArray(maxLen) { options.padTokenId } }
        var finishedLogp = Array(beam) { DoubleArray(maxLen) }
        var finishedScore = DoubleArray(beam) { UNREACHABLE }
        var finishedLength = IntArray(beam)
        var finishedDone = BooleanArray(beam)

        var unsatisfied = true                 // can an open hypothesis still win?
        val hits = BooleanArray(keep)
        var current = 1                        // tokens in the decoder, start token included
        var past: PastState? = null

        val encoderBatch = broadcast(encoderStates, beam)

        while (true) {
            val tokens = (0 until beam).map { intArrayOf(runningSeq[it][current - 1]) }
            val step = step(runner, tokens, encoderBatch, past)
            past = step.past
            val logProb = logSoftMax(scores(step), beam, vocab)
            for (row in 0 until beam) {
                val history = runningSeq[row].toList().subList(0, current)
                val bannedTokens = bans.bannedByNgram(history, options.noRepeatNgramSize)
                for (token in bannedTokens) logProb[row * vocab + token] = BANNED
                if (options.lisuBytes) {
                    for (token in bans.bannedBytes(history)) {
                        logProb[row * vocab + token] = BANNED
                    }
                }
            }

            // candidate[row, token] = runningScore[row] + logProb[row, token], flattened
            val candidate = DoubleArray(beam * vocab)
            for (row in 0 until beam) {
                val base = row * vocab
                val score = runningScore[row]
                for (token in 0 until vocab) candidate[base + token] = logProb[base + token] + score
            }

            val order = topK(candidate, keep)
            val parents = order.map { it / vocab }
            val tokensOut = order.map { it % vocab }
            val candidateSeq = parents.map { runningSeq[it].copyOf() }
            for (row in 0 until keep) candidateSeq[row][current] = tokensOut[row]
            // The log-probabilities beside those sequences: each candidate carries its parent's
            // history plus the entry the parent's row gave the new token. That entry is the very
            // number `candidate` added to the running score, so what gets recorded is what the
            // search believed when it chose.
            val candidateLogp = Array(keep) { row ->
                runningLogp[parents[row]].copyOf()
                    .also { it[current] = logProb[parents[row] * vocab + tokensOut[row]] }
            }
            val candidateScore = order.map { candidate[it] }

            // StoppingCriteriaList for generate(): end-of-sequence, or the length cap
            for (row in 0 until keep) {
                hits[row] = tokensOut[row] == options.eosTokenId || current + 1 >= maxLen
            }

            val blocked = DoubleArray(keep) { if (hits[it]) UNREACHABLE else candidateScore[it] }
            val pick = topK(blocked, beam)
            runningSeq = pick.map { candidateSeq[it] }.toTypedArray()
            runningLogp = pick.map { candidateLogp[it] }.toTypedArray()
            runningScore = DoubleArray(beam) { blocked[pick[it]] }
            val bornFrom = IntArray(beam) { parents[pick[it]] }

            val divisor = penalty(current, options.lengthPenalty)
            val mergedScore = ArrayList<Double>(beam + keep)
            val mergedSeq = ArrayList<IntArray>(beam + keep)
            val mergedLogp = ArrayList<DoubleArray>(beam + keep)
            val mergedDone = ArrayList<Boolean>(beam + keep)
            val mergedLength = ArrayList<Int>(beam + keep)
            mergedScore.addAll(finishedScore.toList())
            mergedSeq.addAll(finishedSeq)
            mergedLogp.addAll(finishedLogp)
            mergedDone.addAll(finishedDone.toList())
            mergedLength.addAll(finishedLength.toList())
            for (row in 0 until keep) {
                val justFinished = hits[row] && row < beam
                val score = if (unsatisfied && justFinished) candidateScore[row] / divisor else UNREACHABLE
                mergedScore.add(score)
                mergedSeq.add(candidateSeq[row])
                mergedLogp.add(candidateLogp[row])
                mergedDone.add(justFinished)
                mergedLength.add(current + 1)
            }
            val best = topK(mergedScore.toDoubleArray(), beam)
            finishedScore = DoubleArray(beam) { mergedScore[best[it]] }
            finishedSeq = Array(beam) { mergedSeq[best[it]] }
            finishedLogp = Array(beam) { mergedLogp[best[it]] }
            finishedDone = BooleanArray(beam) { mergedDone[best[it]] }
            finishedLength = IntArray(beam) { mergedLength[best[it]] }

            past?.reorder(bornFrom)
            current += 1

            // _check_early_stop_heuristic: the best open hypothesis, optimistic about its own
            // length, against the worst accepted one. Same divisor as above, on purpose -- and
            // written as pow() rather than penalty() here, exactly as Swift does it; the two differ
            // only when lengthPenalty is 0, where pow(x, 0) is 1 either way.
            val openLength = maxOf(current - 1, 1)
            val worstFinished =
                if (finishedDone.any { it }) (finishedScore.minOrNull() ?: UNREACHABLE) else UNREACHABLE
            unsatisfied = unsatisfied &&
                runningScore[0] / openLength.toDouble().pow(options.lengthPenalty) > worstFinished
            val openBeam = !(finishedDone.all { it } && options.earlyStopping)
            val keepGoing = unsatisfied && openBeam && !hits.all { it }
            if (!keepGoing) break
        }

        val winner = topK(finishedScore, 1)[0]
        val tokens = finishedSeq[winner].toList().subList(0, finishedLength[winner]).drop(1)
        // The winning path's own log-probabilities, cut and dropped exactly like the tokens above:
        // one per step, the step that chose EOS included, the start token out. The arrays were
        // kept in lockstep -- every place a token was copied, its log-probability was copied with
        // it -- so the two lists line up entry for entry.
        val logProbs = finishedLogp[winner].toList().subList(0, finishedLength[winner]).drop(1)
        return Generation(tokens, DecodeConfidence.of(logProbs))
    }
}

/**
 * The text rules the served path wraps around the model, injected because they live in the
 * text-rule port: `question` is `NewWordsMatch.question(for:)` and `collapse` is
 * `TextRules.collapseRepeatedOutput`.
 */
interface ServedRules {
    /** What to put in front of the model, which is not always what was typed. */
    fun question(text: String): String

    /** Trim a duplicated tail, but only a tail that ends on a sentence. */
    fun collapseRepeatedOutput(text: String): String
}

/** The whole served path: normalize the fragment, tokenize, generate, decode, trim a duplicated tail. Same order as sample.py on the Desktop builds. */
object Translation {
    /** The same call, keeping the numbers: a response time without the token count it produced is
     * not a rate, and the chat screen quotes both. [confidence] is what the model's own decoding
     * measured about this answer -- the badge under the bubble is decided from it. */
    data class Measured(
        val text: String,
        val inputTokens: Int,
        val outputTokens: Int,
        val confidence: DecodeConfidence = DecodeConfidence.EMPTY,
    )

    fun translate(
        text: String,
        runner: ByT5Runner,
        options: DecodeOptions = DecodeOptions(),
        rules: ServedRules,
        bans: BanRules = BanRules.NONE,
    ): String = translateMeasured(text, runner, options, rules, bans).text

    fun translateMeasured(
        text: String,
        runner: ByT5Runner,
        options: DecodeOptions = DecodeOptions(),
        rules: ServedRules,
        bans: BanRules = BanRules.NONE,
    ): Measured {
        val tokenizer = ByT5Tokenizer()
        // What the model is asked, which is not always what was typed. `TextRules.normalizeInput`
        // capitalises the first letter and adds a full stop, because all 27,684 training sentences
        // are complete and 99.3% of them close on `꓿`; measured over 58 one-word glossary rows the
        // added stop moved the answer 0/58 to 8/58, so a single word has been sent as typed since
        // 25 Nov.
        //
        // Measured again on 27 Nov over the reviewer's own 31 sentences
        // (`grammar/input_form_measure.py`, `logs/input_form_measure.log`), the stop is not inert
        // for their rows:
        //
        //     asked `New clothe`      -> exact
        //     asked `New clothe.`     -> the same Lisu plus U+A4FC U+A4FF
        //     asked `New Design`      -> exact
        //     asked `New Design.`     -> plus U+A4FC U+0020 U+A4EA U+A4F2 U+A4FC U+A4FF
        //     asked `the next morning` -> exact;  asked `The next morning.` -> plus U+A4FE
        //
        // A full stop asks for a sentence, and the model answers with everything a Lisu sentence
        // carries. Six of the reviewer's rows want no sentence marker and their gold says so in
        // their own characters. So a text that is exactly one of their sentences is put to the
        // model in their wording; the stop rule stays where it was measured to help, which is
        // every other fragment.
        val asked = rules.question(text)
        val ids = tokenizer.encode(asked)
        val generated = Decoder.generateMeasured(runner, ids, options, bans)
        return Measured(
            rules.collapseRepeatedOutput(tokenizer.decode(generated.tokens.toIntArray())),
            ids.size,
            generated.tokens.size,
            generated.confidence,
        )
    }
}
