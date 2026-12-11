package dev.siga.lisukit

import kotlin.math.exp
import kotlin.math.ln
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// The badge's two halves, pinned without weights and without a phone: the arithmetic the decode
// loop records, and the rules that turn a recorded number into a word.
//
// The threshold content below is `logs/confidence_threshold.json` verbatim -- the real validated
// file, copied in so these tests keep their meaning even if that file moves or is replaced by a
// later validation. The expected log-probabilities were computed by hand from the scripted rows,
// the rule DecodeTest states for itself: walked through on paper, not read off a run of this file.

/** The real validated threshold, verbatim from `logs/confidence_threshold.json`. */
private val REAL_THRESHOLD_JSON = """
{
 "feature": "logp_mean",
 "cut": -0.0779,
 "higher_is_confident": true,
 "precision": 0.63,
 "recall": 0.412,
 "bad_chrf": 35.0,
 "flag_fraction": 0.25,
 "min_len": 12,
 "min_len_note": "calibration band carried from the 10 Dec probe cross-check: answers shorter than 12 characters are not scored; on short answers the byte-certainty of wrong and right overlaps and every wrong probe is short",
 "checkpoint": "checkpoints_words_r35/best",
 "checkpoint_sha256_16": "d1af4e21e186f78d",
 "validated_at": "2026-12-10T20:00:37-0700"
}
""".trimIndent()

private fun vocabConfig(vocab: Int) = ByT5Config(
    dModel = 2,
    dKV = 2,
    numHeads = 1,
    numLayers = 1,
    numDecoderLayers = 1,
    dFF = 4,
    vocabSize = vocab,
    layerNormEpsilon = 1e-6f,
    relativeAttentionNumBuckets = 32,
    relativeAttentionMaxDistance = 128,
)

/**
 * A runner whose logits are scripted per step -- DecodeTest's fake, trimmed to what the
 * confidence tests need: the search is the thing under test, and the network is the script.
 * Each step is a list of one row per fed hypothesis; the cache only exists to be handed back.
 */
private class ScriptedRunner(
    override val config: ByT5Config,
    private val script: List<List<FloatArray>>,
) : ByT5Runner {
    private var calls = 0

    override fun encode(inputIds: IntArray): FloatArray =
        FloatArray(inputIds.size * config.dModel)

    override fun decode(
        inputIds: List<IntArray>,
        past: PastState?,
        encoderStates: FloatArray,
    ): DecodeStep {
        val rows = script.getOrNull(calls) ?: error("step ${calls + 1} was not scripted")
        require(rows.size == inputIds.size) {
            "step ${calls + 1} scripted ${rows.size} rows, the search fed ${inputIds.size}"
        }
        calls += 1
        val logits = FloatArray(rows.size * config.vocabSize)
        rows.forEachIndexed { row, values ->
            require(values.size == config.vocabSize) { "row $row has ${values.size} logits" }
            values.copyInto(logits, row * config.vocabSize)
        }
        val cache = object : PastState {
            override val numLayers = config.numDecoderLayers
            override val batch = inputIds.size
            override val length = (past?.length ?: 0) + 1
            override fun reorder(parents: IntArray) = Unit
        }
        return DecodeStep(logits, inputIds.size, cache)
    }
}

class ConfidenceTest {

    // ---- what the decode loop records ----

    @Test
    fun greedyRecordsOneLogProbPerStepIncludingTheEndOfSequence() {
        // Vocab 4, three steps. The hand arithmetic: the log-probability of the chosen byte is
        // its logit minus the log-sum-exp of the row.
        //   step 1  [0, 0, 0, 0]   argmax token 0 (a tie goes to the lower index), lp = 0 - ln(4)
        //   step 2  [1, 0, 0, 0]   argmax token 0,                lp = 1 - ln(e + 3)
        //   step 3  [0, 9, 0, 0]   argmax token 1, which is EOS: recorded like every other,
        //                           then the loop ends,               lp = 9 - ln(e^9 + 3)
        val runner = ScriptedRunner(
            vocabConfig(4),
            script = listOf(
                listOf(floatArrayOf(0f, 0f, 0f, 0f)),
                listOf(floatArrayOf(1f, 0f, 0f, 0f)),
                listOf(floatArrayOf(0f, 9f, 0f, 0f)),
            ),
        )
        val generation = Decoder.generateMeasured(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 1 },
        )
        assertEquals(listOf(0, 0, 1), generation.tokens)
        val lp1 = 0.0 - ln(4.0)
        val lp2 = 1.0 - ln(exp(1.0) + 3.0)
        val lp3 = 9.0 - ln(exp(9.0) + 3.0)
        val confidence = generation.confidence
        assertEquals(3, confidence.nSteps)
        assertEquals((lp1 + lp2 + lp3) / 3.0, confidence.logpMean!!, 1e-9)
        assertEquals(lp1, confidence.logpMin!!, 1e-9)
        // The 10th percentile of three values, torch's linear interpolation: ascending order,
        // position 0.10 * 2 = 0.2 between the smallest and the middle one. The order is
        // lp1 < lp2 < lp3, because the EOS step chose a byte the row had all but ruled out.
        val sorted = listOf(lp1, lp2, lp3)
        assertEquals(sorted[0] + 0.2 * (sorted[1] - sorted[0]), confidence.logpP10!!, 1e-9)
    }

    @Test
    fun beamRecordsTheWinningPathsOwnLogProbs() {
        // The shape DecodeTest's stopping-rule tests use: at step 1 the end token is the best
        // child and finishes a one-token hypothesis at once; at step 2 the end token wins again,
        // but its path is longer and the length penalty leaves it behind the step-1 finish. The
        // winner is therefore the one-token hypothesis [1], and the log-probability recorded for
        // it is the first step's log-softmax read at token 1 -- one entry, the EOS step included,
        // the start token out.
        val row = floatArrayOf(4f, 9f, 8f, 7f, 6f, 5f)
        val endRow = floatArrayOf(-100f, 100f, -100f, -100f, -100f, -100f)
        val runner = ScriptedRunner(
            vocabConfig(6),
            script = listOf(listOf(row, row), listOf(endRow, endRow)),
        )
        val generation = Decoder.generateMeasured(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3 },
        )
        assertEquals(listOf(1), generation.tokens)
        assertEquals(1, generation.confidence.nSteps)
        // lp(token 1) on the first row = 9 - (max + ln of the sum of exp(x - max)), max = 9.
        val widest = row.max()
        val offset = widest.toDouble() + ln(row.sumOf { exp((it - widest).toDouble()) })
        assertEquals(9.0 - offset, generation.confidence.logpMean!!, 1e-9)
    }

    @Test
    fun theSummaryIsTheMeanTheWorstTailAndTheWorstStep() {
        val confidence = DecodeConfidence.of(listOf(-1.0, -2.0, -3.0))
        assertEquals(3, confidence.nSteps)
        assertEquals(-2.0, confidence.logpMean!!, 1e-12)
        assertEquals(-3.0, confidence.logpMin!!, 1e-12)
        // Sorted [-3, -2, -1]; the 10th percentile sits at 0.10 * 2 = 0.2 of the way from -3
        // to -2.
        assertEquals(-2.8, confidence.logpP10!!, 1e-12)
        assertEquals(DecodeConfidence.EMPTY, DecodeConfidence.of(emptyList()))
        val single = DecodeConfidence.of(listOf(-1.5))
        assertEquals(1, single.nSteps)
        assertEquals(-1.5, single.logpMean!!, 1e-12)
        assertEquals(-1.5, single.logpP10!!, 1e-12)
        assertEquals(-1.5, single.logpMin!!, 1e-12)
    }

    @Test
    fun piecesCombineTheWayTranslateConfidentCombinesThem() {
        val first = DecodeConfidence(logpMean = -1.0, logpP10 = -1.5, logpMin = -2.0, nSteps = 4)
        val second = DecodeConfidence(logpMean = -3.0, logpP10 = -3.5, logpMin = -4.0, nSteps = 2)
        val combined = DecodeConfidence.combine(listOf(first, second))
        // The mean of the per-call means, the worst tail, the worst step -- `translate.py`'s
        // paragraph rule, so the phone and the workbench quote the same numbers.
        assertEquals(-2.0, combined.logpMean!!, 1e-12)
        assertEquals(-3.5, combined.logpP10!!, 1e-12)
        assertEquals(-4.0, combined.logpMin!!, 1e-12)
        assertEquals(6, combined.nSteps)
        // A piece that measured nothing -- a pinned gloss, a copied number -- is left out rather
        // than averaged in as zeros.
        assertEquals(combined, DecodeConfidence.combine(listOf(first, DecodeConfidence.EMPTY, second)))
        assertEquals(DecodeConfidence.EMPTY, DecodeConfidence.combine(emptyList()))
    }

    // ---- the threshold file ----

    @Test
    fun theRealThresholdFileParsesFieldForField() {
        val parsed = ThresholdFile.parse(REAL_THRESHOLD_JSON)
        assertTrue(parsed != null, "the validated threshold must parse")
        val threshold = parsed!!
        assertEquals("logp_mean", threshold.feature)
        assertEquals(-0.0779, threshold.cut, 1e-12)
        assertTrue(threshold.higherIsConfident)
        assertEquals(0.63, threshold.precision!!, 1e-12)
        assertEquals(0.412, threshold.recall!!, 1e-12)
        assertEquals(35.0, threshold.badChrf!!, 1e-12)
        assertEquals(0.25, threshold.flagFraction!!, 1e-12)
        assertEquals(12, threshold.minLen)
        assertTrue(threshold.minLenNote!!.contains("12 characters"))
        assertEquals("checkpoints_words_r35/best", threshold.checkpoint)
        assertEquals("d1af4e21e186f78d", threshold.checkpointSha25616)
        assertEquals("2026-12-10T20:00:37-0700", threshold.validatedAt)
    }

    @Test
    fun aTruncatedFileOrAMissingRequiredFieldParsesToNull() {
        // Cut inside the note: not JSON any more.
        assertNull(ThresholdFile.parse(REAL_THRESHOLD_JSON.take(REAL_THRESHOLD_JSON.length / 2)))
        // Valid JSON, but the cut -- the number the whole badge is decided by -- is gone.
        val noCut = REAL_THRESHOLD_JSON.replace("\"cut\": -0.0779,", "")
        assertNull(ThresholdFile.parse(noCut))
        // Not JSON at all.
        assertNull(ThresholdFile.parse("no threshold here"))
        // An extra field must not break a file that has what the verdict needs.
        val extra = ThresholdFile.parse(
            REAL_THRESHOLD_JSON.replace("\"feature\":", "\"future_field\": 7,\n \"feature\":"),
        )
        assertEquals("logp_mean", extra?.feature)
    }

    // ---- the verdict rules ----

    private val threshold = ThresholdFile.parse(REAL_THRESHOLD_JSON)!!

    private fun verdict(
        logpMean: Double? = null,
        logpP10: Double? = null,
        logpMin: Double? = null,
        lisuLength: Int = 40,
        identityMatches: Boolean = true,
        file: ThresholdFile? = threshold,
    ) = ConfidenceVerdict.verdict(logpMean, logpP10, logpMin, lisuLength, file, identityMatches)

    @Test
    fun noThresholdOnDiskIsUnvalidated() {
        val result = verdict(logpMean = -0.03, file = null)
        assertEquals(ConfidenceVerdict.Kind.UNVALIDATED, result.kind)
        assertEquals("no validation threshold on disk", result.why)
    }

    @Test
    fun aThresholdValidatedOnAnotherCheckpointIsRefused() {
        // The measurement would have said confident; the identity rule comes first, and a
        // threshold for a different model must not badge this one's answer.
        val result = verdict(logpMean = -0.03, identityMatches = false)
        assertEquals(ConfidenceVerdict.Kind.UNVALIDATED, result.kind)
        assertTrue(
            result.why.contains("threshold was validated on checkpoints_words_r35/best"),
            "why: ${result.why}",
        )
    }

    @Test
    fun aFeatureThisRuntimeDoesNotMeasureIsRefused() {
        // The validation scored entropy and beam agreement too; this decode loop records only
        // log-probabilities, so a threshold on any other feature is refused, not guessed at.
        val entropy = threshold.copy(feature = "entropy_mean")
        val result = verdict(logpMean = -0.03, file = entropy)
        assertEquals(ConfidenceVerdict.Kind.UNVALIDATED, result.kind)
        assertEquals("feature entropy_mean is not measured on this runtime", result.why)
    }

    @Test
    fun aMissingMeasurementIsUnvalidatedRatherThanGuessed() {
        // The file's feature is logp_mean and nothing was measured for it.
        assertEquals(ConfidenceVerdict.Kind.UNVALIDATED, verdict().kind)
        // A stat that belongs to another feature does not leak across.
        val p10 = threshold.copy(feature = "logp_p10")
        assertEquals(ConfidenceVerdict.Kind.UNVALIDATED, verdict(logpMean = -0.03, file = p10).kind)
    }

    @Test
    fun aShortAnswerIsNotScoredEvenWhenItWouldBeConfident() {
        // Above the cut, and short: the length rule comes first, so the meter stays silent
        // instead of promising what the calibration band does not cover.
        val result = verdict(logpMean = 0.5, lisuLength = 5)
        assertEquals(ConfidenceVerdict.Kind.NOT_SCORED, result.kind)
        assertEquals("answer shorter than the 12-character calibration band", result.why)
        // Exactly at the band is scored.
        assertEquals(ConfidenceVerdict.Kind.CONFIDENT, verdict(logpMean = 0.5, lisuLength = 12).kind)
    }

    @Test
    fun theCutSplitsUnsureFromConfident() {
        val unsure = verdict(logpMean = -0.5)
        assertEquals(ConfidenceVerdict.Kind.UNSURE, unsure.kind)
        val confident = verdict(logpMean = -0.032)
        assertEquals(ConfidenceVerdict.Kind.CONFIDENT, confident.kind)
        // The value and the cut, with the validation's own precision and recall next to them --
        // the shape `verdict_for` prints on the Python side.
        assertEquals(
            "logp_mean=-0.032 vs cut -0.0779 (precision 0.63, recall 0.412)",
            confident.why,
        )
        assertTrue(unsure.why.startsWith("logp_mean=-0.500 vs cut -0.0779"), unsure.why)
        // Exactly at the cut is confident: unsure is strictly below it.
        assertEquals(ConfidenceVerdict.Kind.CONFIDENT, verdict(logpMean = -0.0779).kind)
    }

    @Test
    fun aLowerIsBetterThresholdFlipsTheComparison() {
        // The same cut read the other way: with higher_is_confident false the unsure side is
        // above the cut. The shipped file says true; the rule has to survive the file not saying.
        val flipped = threshold.copy(higherIsConfident = false)
        assertEquals(ConfidenceVerdict.Kind.UNSURE, verdict(logpMean = 0.5, file = flipped).kind)
        assertEquals(ConfidenceVerdict.Kind.CONFIDENT, verdict(logpMean = -1.0, file = flipped).kind)
        assertTrue(threshold.higherIsConfident)
    }

    @Test
    fun eachFeatureReadsItsOwnMeasurement() {
        val p10 = threshold.copy(feature = "logp_p10")
        val unsure = verdict(logpP10 = -0.5, file = p10)
        assertEquals(ConfidenceVerdict.Kind.UNSURE, unsure.kind)
        assertTrue(unsure.why.startsWith("logp_p10=-0.500"), unsure.why)
        val min = threshold.copy(feature = "logp_min")
        assertEquals(ConfidenceVerdict.Kind.CONFIDENT, verdict(logpMin = -0.01, file = min).kind)
        assertEquals(ConfidenceVerdict.Kind.UNSURE, verdict(logpMin = -1.0, file = min).kind)
    }
}