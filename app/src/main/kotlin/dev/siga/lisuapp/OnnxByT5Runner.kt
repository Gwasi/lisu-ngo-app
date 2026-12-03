package dev.siga.lisuapp

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dev.siga.lisukit.ByT5Config
import dev.siga.lisukit.ByT5Runner
import dev.siga.lisukit.DecodeStep
import dev.siga.lisukit.PastState
import kotlinx.serialization.json.Json
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.max

/**
 * The decoder's key/value cache, held as plain float arrays.
 *
 * ONNX Runtime takes and returns tensors, but the beam search only ever asks for one thing from a
 * cache: re-point row `i` at row `parents[i]`. Doing that on the arrays, rather than by building a
 * gather node or re-running anything, keeps the search independent of the runtime.
 *
 * Only self-attention is cached here. The exported graph recomputes the encoder keys and values on
 * every step (`mlx/export_onnx_android.py` explains why: the encoder output is different for every
 * request), so there is no cross-attention cache to permute. `PastState` in LisuKit documents
 * permuting both because MLX caches both; on this runtime there is only one to permute, and the
 * rows are already correct because the beam search broadcasts one encoder output to every row.
 */
class OnnxPastState(
    override val numLayers: Int,
    override val batch: Int,
    override val length: Int,
    private val headsPerRow: Int,
    private val keyDim: Int,
    private var keys: Array<FloatArray>,
    private var values: Array<FloatArray>,
) : PastState {
    /** Floats per row of one layer's cache: heads * cached positions * key width. */
    private val rowStride: Int
        get() = headsPerRow * length * keyDim

    override fun reorder(parents: IntArray) {
        require(parents.size == batch) {
            "reorder asked for ${parents.size} rows from a cache of $batch"
        }
        val stride = rowStride
        for (layer in keys.indices) {
            keys[layer] = gatherRows(keys[layer], parents, stride)
            values[layer] = gatherRows(values[layer], parents, stride)
        }
    }

    internal fun keyLayer(index: Int): FloatArray = keys[index]

    internal fun valueLayer(index: Int): FloatArray = values[index]
}

private fun gatherRows(source: FloatArray, parents: IntArray, stride: Int): FloatArray {
    val out = FloatArray(source.size)
    for (row in parents.indices) {
        val from = parents[row] * stride
        require(from + stride <= source.size) {
            "cache row ${parents[row]} is outside the cached history"
        }
        System.arraycopy(source, from, out, row * stride, stride)
    }
    return out
}

/**
 * The weights, running on the phone's CPU.
 *
 * Two graphs: the encoder in one call, the decoder one token per row per step, with the cache
 * carried between calls by [OnnxPastState]. Both are opened from the files [ModelStore] verified,
 * so what runs is the graph the manifest describes.
 *
 * The shapes below are the contract with `LisuKit`'s `ByT5Runner`, and they are written out rather
 * than assumed: a transposed cache produces fluent, wrong Lisu with no error anywhere.
 */
class OnnxByT5Runner(
    private val environment: OrtEnvironment,
    private val encoderSession: OrtSession,
    private val decoderSession: OrtSession,
    override val config: ByT5Config,
    private val pastInputNames: List<String>,
    private val pastOutputNames: List<String>,
) : ByT5Runner, AutoCloseable {

    private val layers = config.numDecoderLayers

    init {
        require(pastInputNames.size == layers * 2) {
            "the decoder graph exposes ${pastInputNames.size} cache inputs for $layers layers"
        }
        require(pastOutputNames.size == layers * 2) {
            "the decoder graph exposes ${pastOutputNames.size} cache outputs for $layers layers"
        }
    }

    override fun encode(inputIds: IntArray): FloatArray {
        val sequence = max(inputIds.size, 1)
        val held = mutableListOf<OnnxTensor>()
        try {
            val ids = LongArray(sequence) { index -> if (index < inputIds.size) inputIds[index].toLong() else 0L }
            val mask = LongArray(sequence) { 1L }
            held += OnnxTensor.createTensor(environment, LongBuffer.wrap(ids), longArrayOf(1, sequence.toLong()))
            held += OnnxTensor.createTensor(environment, LongBuffer.wrap(mask), longArrayOf(1, sequence.toLong()))
            val inputs = linkedMapOf(
                "input_ids" to held[0],
                "attention_mask" to held[1],
            )
            encoderSession.run(inputs).use { result ->
                return readFloats(result.get("encoder_hidden_states"), inputIds.size * config.dModel)
            }
        } finally {
            held.forEach(OnnxTensor::close)
        }
    }

    override fun decode(inputIds: List<IntArray>, past: PastState?, encoderStates: FloatArray): DecodeStep {
        val rows = inputIds.size
        require(rows > 0) { "a decode step needs at least one row" }
        require(inputIds.all { it.size == 1 }) {
            "every row of a decode step must be exactly one new token; the rest belongs in the cache"
        }
        val dModel = config.dModel
        val sequence = encoderStates.size / (rows * dModel)
        require(sequence * rows * dModel == encoderStates.size) {
            "the encoder states are not [rows][$sequence][$dModel] as the runner contract requires"
        }
        val state = past as OnnxPastState?
        require(state == null || state.batch == rows) {
            "the cache holds ${state?.batch} rows but this step feeds $rows"
        }
        val pastLength = state?.length ?: 0
        val heads = config.numHeads
        val keyDim = config.dKV
        val cacheShape = longArrayOf(rows.toLong(), heads.toLong(), pastLength.toLong(), keyDim.toLong())

        val held = mutableListOf<OnnxTensor>()
        try {
            val newest = LongArray(rows) { index -> inputIds[index][0].toLong() }
            held += OnnxTensor.createTensor(environment, LongBuffer.wrap(newest), longArrayOf(rows.toLong(), 1))
            held += OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(encoderStates),
                longArrayOf(rows.toLong(), sequence.toLong(), dModel.toLong()),
            )
            held += OnnxTensor.createTensor(
                environment,
                LongBuffer.wrap(LongArray(rows * sequence) { 1L }),
                longArrayOf(rows.toLong(), sequence.toLong()),
            )
            val inputs = linkedMapOf(
                "input_ids" to held[0],
                "encoder_hidden_states" to held[1],
                "encoder_attention_mask" to held[2],
            )
            for (index in pastInputNames.indices) {
                val array = if (state == null) {
                    FloatArray(rows * heads * pastLength * keyDim)
                } else if (index % 2 == 0) {
                    state.keyLayer(index / 2)
                } else {
                    state.valueLayer(index / 2)
                }
                require(array.size == rows * heads * pastLength * keyDim) {
                    "cache tensor ${pastInputNames[index]} holds ${array.size} floats, " +
                        "expected ${rows * heads * pastLength * keyDim} for $rows rows"
                }
                held += OnnxTensor.createTensor(environment, FloatBuffer.wrap(array), cacheShape)
                inputs[pastInputNames[index]] = held[held.size - 1]
            }

            decoderSession.run(inputs).use { result ->
                val logits = readFloats(result.get("logits"), rows * config.vocabSize)
                val grown = longArrayOf(rows.toLong(), heads.toLong(), (pastLength + 1).toLong(), keyDim.toLong())
                val grownStride = heads * (pastLength + 1) * keyDim
                val newKeys = Array(layers) { layer ->
                    readFloats(result.get(pastOutputNames[layer * 2]), rows * grownStride).also {
                        require(it.size == rows * grownStride) {
                            "${pastOutputNames[layer * 2]} is not [rows][$heads][${pastLength + 1}][$keyDim]"
                        }
                    }
                }
                val newValues = Array(layers) { layer ->
                    readFloats(result.get(pastOutputNames[layer * 2 + 1]), rows * grownStride)
                }
                return DecodeStep(
                    logits = logits,
                    batch = rows,
                    past = OnnxPastState(layers, rows, pastLength + 1, heads, keyDim, newKeys, newValues),
                )
            }
        } finally {
            held.forEach(OnnxTensor::close)
        }
    }

    private fun readFloats(value: java.util.Optional<ai.onnxruntime.OnnxValue>, expected: Int): FloatArray {
        val tensor = value.orElseThrow { IllegalStateException("the graph did not return a named output") }
        // The runtime hands back the tensor's own buffer, which it may reuse; copy before reading
        // so the numbers stay put after the tensors are closed.
        val buffer = (tensor as ai.onnxruntime.OnnxTensor).floatBuffer
        val copy = FloatArray(buffer.remaining())
        buffer.get(copy)
        require(copy.size == expected) {
            "the graph returned ${copy.size} floats where $expected were expected; the batch or the " +
                "vocabulary is not what the manifest says"
        }
        return copy
    }

    override fun close() {
        encoderSession.close()
        decoderSession.close()
    }
}

/** Opens the verified graphs and reads the shape constants next to them. */
object OnnxModels {
    private val json = Json { ignoreUnknownKeys = true }

    fun open(model: PreparedModel, config: ByT5Config, threads: Int = 4): OnnxByT5Runner {
        val environment = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply {
            // One graph at a time, several cores inside it: beam search is a sequence of steps, so
            // splitting the step across graphs buys nothing and splitting a step across cores does.
            setIntraOpNumThreads(threads)
            setInterOpNumThreads(1)
        }
        val encoder = environment.createSession(model.encoder.absolutePath, options)
        val decoder = environment.createSession(model.decoder.absolutePath, options)
        val inputs = decoder.inputNames.toList()
        val outputs = decoder.outputNames.toList()
        return OnnxByT5Runner(
            environment = environment,
            encoderSession = encoder,
            decoderSession = decoder,
            config = config,
            pastInputNames = inputs.filter { it.startsWith("past_key_values.") },
            pastOutputNames = outputs.filter { it.startsWith("new_past_key_values.") },
        )
    }

    /** The architecture numbers the graphs were built for, shipped beside them. */
    fun readConfig(context: android.content.Context): ByT5Config {
        val text = context.assets.open("model/config.json").use { it.readBytes().decodeToString() }
        return json.decodeFromString<ByT5Config>(text)
    }
}
