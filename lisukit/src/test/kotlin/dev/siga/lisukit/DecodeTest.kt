package dev.siga.lisukit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Behaviour of the ported search, pinned without weights: the fake below scripts logits per step
// and asserts the cache contract, which is what Decode.swift relies on. Ported from the parts of
// ModelParityTests.swift that do not need the checkpoint -- the greedy/beam parity cases there are
// in ModelParityTest.kt, skipped until the app module can run the real runner.
//
// Every expected token list below was computed by walking the same algorithm by hand (numpy, same
// float64 bookkeeping) rather than read off a run of this file, so a change here that breaks the
// port fails instead of re-deriving itself.

private val smallConfig = ByT5Config(
    dModel = 2,
    dKV = 2,
    numHeads = 1,
    numLayers = 1,
    numDecoderLayers = 1,
    dFF = 4,
    vocabSize = 6,
    layerNormEpsilon = 1e-6f,
    relativeAttentionNumBuckets = 32,
    relativeAttentionMaxDistance = 128,
)

private fun configWithVocab(vocab: Int) = ByT5Config(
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

/** The cache the fake keeps: the token sequence whose KV entries are stored, per row. */
private class FakePast(
    override val numLayers: Int,
    private var cached: List<List<Int>>,
) : PastState {
    override val batch: Int
        get() = cached.size

    override val length: Int
        get() = cached.firstOrNull()?.size ?: 0

    val reorders = mutableListOf<IntArray>()

    override fun reorder(parents: IntArray) {
        cached = parents.map { cached[it] }
        reorders.add(parents.copyOf())
    }

    fun append(tokens: List<Int>) {
        cached = cached.mapIndexed { row, history -> history + tokens[row] }
    }

    /** The token this row was fed last time, i.e. the newest entry of its cached history. */
    fun lastFed(row: Int): Int? = cached[row].lastOrNull()

    /** Cached history per row, for the assertions. */
    fun histories(): List<List<Int>> = cached
}

/**
 * A runner whose logits are either scripted per step, or derived from the token each row was fed.
 *
 * The scripted mode is for the score and stopping rules: it hands back exactly the numbers a test
 * needs. The derived mode is for the cache rule: a row's children come from a group chosen by its
 * own cached history, so the fake can refuse a step whose fed token does not belong to that row's
 * history -- which is what a missing or wrong [PastState.reorder] produces.
 */
private class FakeRunner(
    override val config: ByT5Config,
    private val script: List<List<FloatArray>> = emptyList(),
) : ByT5Runner {
    var calls = 0
    val fed = mutableListOf<List<Int>>()
    val contractFailures = mutableListOf<String>()
    private var state: FakePast? = null

    override fun encode(inputIds: IntArray): FloatArray =
        FloatArray(inputIds.size * config.dModel)

    override fun decode(
        inputIds: List<IntArray>,
        past: PastState?,
        encoderStates: FloatArray,
    ): DecodeStep {
        calls += 1
        fed.add(inputIds.map { it[0] })
        val cache = past as FakePast? ?: FakePast(config.numDecoderLayers, inputIds.map { emptyList<Int>() })
        this.state = cache
        if (past != null) {
            if (cache.batch != inputIds.size) {
                contractFailures += "step $calls: cache has ${cache.batch} rows, the search fed " +
                    "${inputIds.size}; a beam step must feed one token per cached row"
            }
            if (script.isEmpty()) {
                for (row in inputIds.indices) {
                    val last = cache.lastFed(row)
                    val children = last?.let { childrenOf(it) }
                    if (last == null || children == null || inputIds[row][0] !in children) {
                        contractFailures +=
                            "step $calls row $row was fed ${inputIds[row][0]} but its cache " +
                            "${cache.histories()[row]} ends with $last, whose children are " +
                            "$children: the row points at a history that did not produce it"
                    }
                }
            }
        }
        if (script.isNotEmpty() && calls > script.size) {
            error("the search asked for step $calls; only ${script.size} steps were scripted")
        }
        val logits = if (script.isNotEmpty()) {
            val rows = script[calls - 1]
            if (rows.size != inputIds.size) {
                error("step $calls scripted ${rows.size} rows but the search fed ${inputIds.size}")
            }
            FloatArray(rows.size * config.vocabSize).also { flat ->
                for (row in rows.indices) {
                    assertEquals(config.vocabSize, rows[row].size, "row $row logits")
                    rows[row].copyInto(flat, row * config.vocabSize)
                }
            }
        } else {
            FloatArray(inputIds.size * config.vocabSize).also { flat ->
                for (row in inputIds.indices) {
                    historyRow(inputIds[row][0]).copyInto(flat, row * config.vocabSize)
                }
            }
        }
        cache.append(inputIds.map { it[0] })
        return DecodeStep(logits, inputIds.size, cache)
    }

    val reorders: List<IntArray>
        get() = state?.reorders ?: emptyList()

    /**
     * The three byte tokens this history may continue. The group changes with the last token, so a
     * row re-pointed at the wrong parent is asked for a token it cannot have been given.
     */
    private fun childrenOf(last: Int): List<Int> {
        val group = 2 + 3 * (last % 3)
        return (group until group + 3).filter { it < config.vocabSize }
    }

    /** Confidence varies with the history, so a less certain row loses ground to a certain one. */
    private fun historyRow(last: Int): FloatArray {
        val gap = CONFIDENCE[last % CONFIDENCE.size]
        val group = 2 + 3 * (last % 3)
        return FloatArray(config.vocabSize).also { row ->
            for (token in row.indices) row[token] = -50f
            row[1] = -100f
            row[group] = 0f
            if (group + 1 < config.vocabSize) row[group + 1] = -gap
            if (group + 2 < config.vocabSize) row[group + 2] = -2f * gap
        }
    }

    companion object {
        private val CONFIDENCE = floatArrayOf(0f, 2f, 0.3f, 4f, 1.5f)
    }
}

/** Bans that answer from a list, and record the history they were asked about. */
private class ScriptedBans(
    private val ngrams: List<Set<Int>> = emptyList(),
    private val bytes: List<Set<Int>> = emptyList(),
) : BanRules {
    val ngramHistories = mutableListOf<List<Int>>()
    val byteHistories = mutableListOf<List<Int>>()

    override fun bannedByNgram(history: List<Int>, size: Int): Set<Int> {
        ngramHistories.add(history.toList())
        return ngrams.getOrNull(ngramHistories.size - 1) ?: emptySet()
    }

    override fun bannedBytes(history: List<Int>): Set<Int> {
        byteHistories.add(history.toList())
        return bytes.getOrNull(byteHistories.size - 1) ?: emptySet()
    }
}

private fun everyRow(row: FloatArray, rows: Int = 1): List<FloatArray> = List(rows) { row }

class DecodeTest {

    // ---- greedy ----

    @Test
    fun greedyPicksTheArgMaxOfEachStepAndStopsAtEndOfSequence() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(0f, -1f, 7f, 2f, 1f, 0f)),   // argmax token 2
                everyRow(floatArrayOf(0f, -1f, 1f, 6f, 1f, 0f)),   // argmax token 3
                everyRow(floatArrayOf(0f, 9f, 1f, 1f, 1f, 1f)),    // argmax end of sequence
            ),
        )
        val ids = Decoder.generate(runner, intArrayOf(67, 97, 1), DecodeOptions().apply { beam = 1 })
        assertEquals(listOf(2, 3, 1), ids)
        assertEquals(listOf(listOf(0), listOf(2), listOf(3)), runner.fed)
        assertEquals(3, runner.calls)
        assertEquals(emptyList<String>(), runner.contractFailures)
    }

    @Test
    fun greedyDoesNotGenerateAnotherTokenAfterEndOfSequence() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(everyRow(floatArrayOf(0f, 9f, 1f, 1f, 1f, 1f))),
        )
        val ids = Decoder.generate(runner, intArrayOf(67), DecodeOptions().apply { beam = 1 })
        assertEquals(listOf(1), ids)
        assertEquals(1, runner.calls)
        assertEquals(listOf(listOf(0)), runner.fed)
    }

    @Test
    fun greedyNeverRunsPastMaxNewTokens() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(0f, -1f, 7f, 0f, 0f, 0f)),
                everyRow(floatArrayOf(0f, -1f, 0f, 7f, 0f, 0f)),
                everyRow(floatArrayOf(0f, -1f, 0f, 0f, 7f, 0f)),
                // A fourth step exists so that asking for it would be visible in `calls`.
                everyRow(floatArrayOf(0f, -1f, 0f, 0f, 0f, 7f)),
            ),
        )
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 1; maxNewTokens = 3 },
        )
        assertEquals(listOf(2, 3, 4), ids)
        assertEquals(3, runner.calls)
    }

    @Test
    fun banRulesReplaceTheHighestLogitBeforeTheRanking() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(0f, -1f, 7f, 6f, 5f, 4f)),   // argmax would be token 2
                everyRow(floatArrayOf(0f, 9f, 1f, 1f, 1f, 1f)),
            ),
        )
        val bans = ScriptedBans(ngrams = listOf(setOf(2), emptySet()))
        val ids = Decoder.generate(runner, intArrayOf(67), DecodeOptions().apply { beam = 1 }, bans)
        assertEquals(listOf(3, 1), ids)
        // The n-gram rule is asked about the hypothesis so far, start token included: that is what
        // makes a repeat inside the first `noRepeatNgramSize` tokens impossible.
        assertEquals(listOf(listOf(0), listOf(0, 3)), bans.ngramHistories)
        assertEquals(listOf(listOf(0), listOf(0, 3)), bans.byteHistories)
    }

    @Test
    fun lisuBytesBanIsSkippedWhenTheOptionIsOff() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(0f, -1f, 7f, 6f, 5f, 4f)),
                everyRow(floatArrayOf(0f, 9f, 1f, 1f, 1f, 1f)),
            ),
        )
        val bans = ScriptedBans(bytes = listOf(setOf(2), emptySet()))
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 1; lisuBytes = false },
            bans,
        )
        assertEquals(listOf(2, 1), ids)
        assertEquals(emptyList<List<Int>>(), bans.byteHistories)
    }

    @Test
    fun lisuBytesBanBlocksThatByteTokenWhenTheOptionIsOn() {
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(0f, -1f, 7f, 6f, 5f, 4f)),
                everyRow(floatArrayOf(0f, 9f, 1f, 1f, 1f, 1f)),
            ),
        )
        val bans = ScriptedBans(bytes = listOf(setOf(2), emptySet()))
        val ids = Decoder.generate(runner, intArrayOf(67), DecodeOptions().apply { beam = 1 }, bans)
        assertEquals(listOf(3, 1), ids)
    }

    // ---- beam ----

    @Test
    fun beamRanksTwoBeamsOfChildrenPerStepSoTheSecondChildStaysRunning() {
        // Token 1 is the best child and token 2 the second best. With `beams_to_keep == beam` the
        // end token would take the only open slot and the second child would never be fed; with the
        // spare slot Swift uses, both children are fed and only the end token is finished.
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(4f, 9f, 8f, 7f, 6f, 5f), 2),
                everyRow(floatArrayOf(-100f, 100f, -100f, -100f, -100f, -100f), 2),
            ),
        )
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3 },
        )
        assertEquals(listOf(listOf(0, 0), listOf(2, 3)), runner.fed)
        assertEquals(listOf(1), ids)
        assertEquals(2, runner.calls)
        assertEquals(emptyList<String>(), runner.contractFailures)
    }

    @Test
    fun aChildRankedOutsideTheBeamIsNotAcceptedAsFinished() {
        // The end token is the third best child, so at `beam == 2` it is ranked outside the finished
        // window and the search keeps going instead of answering with nothing.
        val runner = FakeRunner(
            smallConfig,
            script = listOf(
                everyRow(floatArrayOf(4f, 7f, 9f, 8f, 6f, 5f), 2),
                everyRow(floatArrayOf(-100f, 100f, -100f, -100f, -100f, -100f), 2),
            ),
        )
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3 },
        )
        assertEquals(listOf(listOf(0, 0), listOf(2, 3)), runner.fed)
        assertEquals(2, runner.calls)
        assertEquals(listOf(2, 1), ids)
    }

    /**
     * One accepted short hypothesis, then a step where one beam finishes and the other stays open.
     * After that step every finished slot is used, which is the condition `earlyStopping` acts on.
     */
    private fun earlyStopScript(): List<List<FloatArray>> = listOf(
        everyRow(floatArrayOf(0.4f, 2f, 2.1f, 1.9f, 0.3f, 0.2f), 2),
        listOf(
            floatArrayOf(-30f, 10f, -30f, -30f, -30f, -30f),   // row 0 ends here
            floatArrayOf(-40f, -80f, 10f, -40f, -40f, -40f),   // row 1 continues with token 2
        ),
        everyRow(floatArrayOf(-100f, 100f, -100f, -100f, -100f, -100f), 2),
    )

    @Test
    fun earlyStoppingEndsTheLoopOnceEveryBeamHasFinishedEvenWhileOneIsStillScoring() {
        val runner = FakeRunner(smallConfig, script = earlyStopScript())
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3; earlyStopping = true },
        )
        // The open hypothesis was still outranking nothing -- it ends because there is no open
        // beam left, not because it lost.
        assertEquals(2, runner.calls)
        assertEquals(listOf(2, 1), ids)
    }

    @Test
    fun theSearchKeepsRunningWhileAFinishedSlotIsStillUnused() {
        val runner = FakeRunner(smallConfig, script = earlyStopScript())
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3; earlyStopping = false },
        )
        // Same logits, and the third step is taken: `earlyStopping` is the only difference.
        assertEquals(3, runner.calls)
        assertEquals(listOf(3, 2, 1), ids)
    }

    /** A short hypothesis with a better raw sum, and a longer one that only wins once normalized. */
    private fun penaltyScript(): List<List<FloatArray>> = listOf(
        everyRow(floatArrayOf(0.5f, 2f, 1.9f, 1.8f, 0.4f, 0.3f), 2),
        listOf(
            // Row 0 ends here. Its sum is worse than the hypothesis already finished at step 1,
            floatArrayOf(-2f, 1f, -2.5f, -3f, -3.5f, 1f),
            // so it is only ahead of it after the length divisor is applied.
            floatArrayOf(-2f, -8f, -2f, -2f, 2f, -2f),
        ),
    )

    @Test
    fun aFinishedHypothesisIsScoredPerTokenSoALongerOneCanWin() {
        val runner = FakeRunner(smallConfig, script = penaltyScript())
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 2; lengthPenalty = 1.0 },
        )
        assertEquals(listOf(3, 4), ids)
        assertEquals(2, runner.calls)
    }

    @Test
    fun lengthPenaltyZeroComparesTheRawSums() {
        val runner = FakeRunner(smallConfig, script = penaltyScript())
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 2; lengthPenalty = 0.0 },
        )
        assertEquals(listOf(1), ids)
        assertEquals(2, runner.calls)
    }

    @Test
    fun beamRepointsEachParentCacheToItsOwnHistory() {
        // No script: every row's children come from its own cached history, and the fake refuses a
        // step whose fed token belongs to a different history. `reorders` shows the search
        // re-pointing row 0 at row 1 and row 1 at row 0, which is the step that would otherwise be
        // refused.
        val runner = FakeRunner(configWithVocab(12))
        val ids = Decoder.generate(
            runner,
            intArrayOf(67),
            DecodeOptions().apply { beam = 2; maxNewTokens = 3 },
        )
        assertEquals(emptyList<String>(), runner.contractFailures)
        assertEquals(
            listOf(listOf(0, 0), listOf(1, 0), listOf(0, 1)),
            runner.reorders.map { it.toList() },
        )
        assertEquals(listOf(listOf(0, 0), listOf(2, 3), listOf(2, 8)), runner.fed)
        assertEquals(listOf(3, 2, 8), ids)
        assertTrue(ids.first() != ByT5Tokenizer.PAD_ID)  // the start token is not part of the answer
    }

    @Test
    fun beamAsksForExactlyOneTokenPerCachedRow() {
        val runner = FakeRunner(smallConfig, script = penaltyScript())
        Decoder.generate(runner, intArrayOf(67), DecodeOptions().apply { beam = 2; maxNewTokens = 2 })
        assertTrue(runner.fed.all { it.size == 2 })
        assertTrue(runner.fed.all { it.all { token -> token >= 0 && token < smallConfig.vocabSize } })
        assertEquals(2, runner.reorders.size)
    }

    @Test
    fun aStepWhoseLogitsAreNotBatchTimesVocabIsRefused() {
        val broken = object : ByT5Runner {
            override val config: ByT5Config = smallConfig
            override fun encode(inputIds: IntArray): FloatArray = FloatArray(inputIds.size * config.dModel)
            override fun decode(
                inputIds: List<IntArray>,
                past: PastState?,
                encoderStates: FloatArray,
            ): DecodeStep =
                // One row of logits for a batch of two: the shape the search cannot index.
                DecodeStep(FloatArray(config.vocabSize), inputIds.size, FakePast(1, inputIds.map { listOf(0) }))
        }
        val thrown = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            Decoder.generate(broken, intArrayOf(67), DecodeOptions().apply { beam = 2 })
        }
        assertTrue(thrown.message!!.contains("row-major"))
    }

    // ---- the arithmetic the loop depends on ----

    @Test
    fun topKRanksByValueAndGivesTiesToTheLowerIndex() {
        assertEquals(listOf(1, 2, 0), Decoder.topK(doubleArrayOf(2.0, 5.0, 5.0, 1.0), 3))
        assertEquals(listOf(1, 0, 3, 2), Decoder.topK(doubleArrayOf(2.0, 5.0, 1.0, 1.5), 9))
    }

    @Test
    fun argMaxTiesGoToTheLowerIndex() {
        assertEquals(0, Decoder.argMax(doubleArrayOf(3.0, 3.0, 2.0)))
        assertEquals(2, Decoder.argMax(doubleArrayOf(-4.0, -1.0, 0.0)))
    }

    @Test
    fun logSoftMaxSubtractsTheLogSumExpOfEveryRowSeparately() {
        val out = Decoder.logSoftMax(
            doubleArrayOf(1.0, 2.0, 3.0, -10.0, -10.0, 0.0),
            rows = 2,
            vocab = 3,
        )
        val firstRowOffset = 3.0 + kotlin.math.ln(1.0 + kotlin.math.exp(-1.0) + kotlin.math.exp(-2.0))
        val secondRowOffset = 0.0 + kotlin.math.ln(kotlin.math.exp(-10.0) + kotlin.math.exp(-10.0) + 1.0)
        assertEquals(1.0 - firstRowOffset, out[0], 1e-9)
        assertEquals(2.0 - firstRowOffset, out[1], 1e-9)
        assertEquals(3.0 - firstRowOffset, out[2], 1e-9)
        // Row 1 gets its own log sum exp, not row 0's.
        assertEquals(-10.0 - secondRowOffset, out[3], 1e-9)
        assertEquals(-10.0 - secondRowOffset, out[4], 1e-9)
        assertEquals(0.0 - secondRowOffset, out[5], 1e-9)
    }

    @Test
    fun penaltyIsOneOnlyWhenThePenaltyIsZero() {
        assertEquals(1.0, Decoder.penalty(4, 0.0))
        assertEquals(4.0, Decoder.penalty(4, 1.0))
        assertEquals(16.0, Decoder.penalty(4, 2.0))
    }
}
