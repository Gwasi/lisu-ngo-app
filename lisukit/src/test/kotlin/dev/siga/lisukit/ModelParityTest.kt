package dev.siga.lisukit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// Parity against the recorded Python build, for the half of it that needs no weights.
//
// `generation.json` is written by mlx/swift_fixtures.py --model <build>: what the Python build
// tokenized, and what it generated greedily and with beam 4. The tokenizer and the decoder are
// checked against those recorded numbers rather than against a hand-written expectation, so a
// change in the Python pipeline fails here as well as on the phone.
//
// The cases that need the checkpoint itself -- feeding the recorded steps back and comparing
// logits, or running the search -- are skipped here on purpose: this module has no runner, and the
// app module runs them on-device. They skip rather than pass vacuously.
private val parityJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class GenerationRow(
    val source: String,
    /** The source after the text rules ran, which is what was actually encoded. */
    @SerialName("normalized_source") val normalizedSource: String,
    @SerialName("input_ids") val inputIds: List<Int>,
    @SerialName("greedy_ids") val greedyIds: List<Int>,
    @SerialName("greedy_text") val greedyText: String,
    @SerialName("greedy_text_collapsed") val greedyTextCollapsed: String,
    @SerialName("beam4_ids") val beam4Ids: List<Int>,
    @SerialName("beam4_text") val beam4Text: String,
    @SerialName("beam4_text_collapsed") val beam4TextCollapsed: String,
)

@Serializable
private data class GenerationFixture(
    val rows: List<GenerationRow>,
    /** Whether these generations were recorded with the Lisu byte rule on, as the app runs it. */
    @SerialName("lisu_bytes") val lisuBytes: Boolean? = null,
    /**
     * sha256 of the `model.safetensors` the generations came from, so a comparison is always the
     * same weights on both sides. Fixtures written before it was recorded still decode; they just
     * cannot say which checkpoint they came from.
     */
    @SerialName("weights_sha256") val weightsSha256: String? = null,
)

private val generation: GenerationFixture by lazy {
    Assumptions.assumeTrue(
        Fixtures.exists("generation.json"),
        "generation.json is missing; run mlx/swift_fixtures.py --model <build>",
    )
    // Each row also carries the logits of every step. Nothing here reads them, and `ignoreUnknownKeys`
    // lets the file parse without holding them, so the tokenizer cases above stay cheap.
    parityJson.decodeFromString(GenerationFixture.serializer(), Fixtures.read("generation.json"))
}

/**
 * Stops a case that can only be answered by the real runner.
 *
 * The Swift original skips when `LISU_MODEL_DIR` is unset. Here the skip is unconditional: even
 * with a checkpoint on disk there is no runner in this module, so the only place these claims can
 * be checked is the app module, where the ONNX runner loads the quantized model on the device.
 */
private fun onDeviceOnly(what: String): Nothing {
    Assumptions.abort<String>(
        "$what needs the shipped weights and a real runner: the app module runs it on-device with " +
            "the ONNX runner and LISU_MODEL_DIR. This module only carries the model-facing logic.",
    )
    // `abort` always throws TestAbortedException; this line only satisfies the return type.
    error("unreachable")
}

class ModelParityTest {

    @Test
    fun encoderInputIdsMatchTheByT5EncodingOfTheNormalizedSource() {
        val fixture = generation
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for (row in fixture.rows) {
            val mine = tokenizer.encode(row.normalizedSource).toList()
            if (mine != row.inputIds) {
                val first = mine.zip(row.inputIds).indexOfFirst { (got, want) -> got != want }
                failures += "${row.source.take(30)}: first disagreement at " +
                    "${if (first < 0) minOf(mine.size, row.inputIds.size) else first} " +
                    "(got ${mine.size} ids, recorded ${row.inputIds.size})"
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun recordedGreedyTokensDecodeToTheRecordedGreedyText() {
        val fixture = generation
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for (row in fixture.rows) {
            val mine = tokenizer.decode(row.greedyIds.toIntArray())
            if (mine != row.greedyText) {
                failures += "${row.source.take(30)} greedy: got ${mine.debug()} want ${row.greedyText.debug()}"
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun recordedBeamSearchTokensDecodeToTheRecordedBeamText() {
        val fixture = generation
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for (row in fixture.rows) {
            val mine = tokenizer.decode(row.beam4Ids.toIntArray())
            if (mine != row.beam4Text) {
                failures += "${row.source.take(30)} beam 4: got ${mine.debug()} want ${row.beam4Text.debug()}"
            }
        }
        assertEquals(emptyList<String>(), failures, failures.joinToString("\n"))
    }

    @Test
    fun recordingWasMadeWithTheLisuByteRuleTheAppUses() {
        // `DecodeOptions.lisuBytes` defaults to true because the served pipeline runs the byte ban;
        // a fixture recorded with it off would not be the thing the app does.
        assertEquals(true, generation.lisuBytes ?: true)
    }

    @Test
    fun greedyTokensMatchTheShippedWeights() {
        onDeviceOnly("greedy, token for token")
    }

    @Test
    fun beamSearchMatchesTheShippedWeights() {
        onDeviceOnly("beam 4, token for token, with the same ban and stopping rule")
    }

    @Test
    fun servedTextMatchesTheShippedWeights() {
        // The string a person reads, not only the tokens behind it: the recorded greedy generations
        // repeat a tail in several rows, so only the collapsed form can be compared with what the
        // app printed. Needs the collapse rule and a runner.
        onDeviceOnly("served text after the repeat-collapse rule")
    }

    @Test
    fun stepLogitsMatchTheShippedWeights() {
        // Feeding the Python build's own choices back and comparing the logits it said, after the
        // same ban. The float16 build measured a worst-case gap of 1.25e-02 over 1,404 steps on
        // logits whose mean magnitude is 32.9, so the bound there was 0.05: float noise from a
        // different kernel order, not a different model. An ONNX runner has its own kernel order,
        // so this comparison belongs to the app module, where that runner exists.
        onDeviceOnly("per-step logits against the recorded steps")
    }
}

/** Like Swift's `debugDescription`: a wrong Lisu string has to be readable in the failure, and
 * an unescaped mark is invisible. */
