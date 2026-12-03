package dev.siga.lisukit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.tanh

// The model-facing constants and rules, ported from
// ios/LisuKit/Sources/LisuKit/ByT5Model.swift.
//
// The Swift file is the model itself: encoder, decoder, relative position bias and KV caches
// written for MLX. On Android the same graph runs inside ONNX Runtime, so the arrays are not
// ported -- [ByT5Runner] stands in for them. What *is* ported here is everything that is a rule
// rather than an array operation, because a runner that disagrees with these numbers translates
// differently even when its weights are identical.
//
// The three things the Swift header records, each of which was gotten wrong at least once during
// the Python build and each one cost real Lisu:
//
//   * T5's LayerNorm is the RMS kind: mean(x*x), never mean-centred.
//   * T5 attention scores are not divided by sqrt(head_dim); scale is 1.0.
//   * The decoder's position buckets are not the encoder's: bidirectional splits 32 buckets into
//     16 + 16 (exact to 8), uni-directional gives the whole table to the past side (exact to 16).
//     See [relativePositionBucket].
//
// Quantized checkpoints (weight_packed / weight_scale / weight_shape) are not loaded yet -- the
// dense float16/float32 build is the one the phone should run, exactly as on iOS.

/** The tanh approximation of GELU, which is what `gelu_new` means in a T5 config. */
const val SQRT_TWO_OVER_PI: Float = 0.79788456f   // sqrt(2 / pi)

/** What a masked-out attention score becomes. Matches Swift's `negInf = -1e30` Float. */
const val MASKED_LOGIT: Float = -1e30f

fun geluNew(x: Float): Float =
    0.5f * x * (1f + tanh(SQRT_TWO_OVER_PI * (x + 0.044715f * (x * x * x))))

/**
 * The parts of config.json the model needs, plus the build notes convert.py writes.
 *
 * Defaults are the Swift ones, and only for the four keys config.json may omit: everything else
 * has to be present, because a model that silently runs with a guessed d_model is a model that
 * answers with the wrong vocabulary.
 */
@Serializable
data class ByT5Config(
    @SerialName("d_model") val dModel: Int,
    @SerialName("d_kv") val dKV: Int,
    @SerialName("num_heads") val numHeads: Int,
    @SerialName("num_layers") val numLayers: Int,
    @SerialName("num_decoder_layers") val numDecoderLayers: Int,
    @SerialName("d_ff") val dFF: Int,
    @SerialName("vocab_size") val vocabSize: Int,
    @SerialName("layer_norm_epsilon") val layerNormEpsilon: Float,
    @SerialName("relative_attention_num_buckets") val relativeAttentionNumBuckets: Int,
    @SerialName("relative_attention_max_distance") val relativeAttentionMaxDistance: Int,
    @SerialName("tie_word_embeddings") val tieWordEmbeddings: Boolean = false,
    @SerialName("decoder_start_token_id") val decoderStartTokenId: Int = 0,
    @SerialName("eos_token_id") val eosTokenId: Int = 1,
    @SerialName("pad_token_id") val padTokenId: Int = 0,
)

/**
 * Bucket a relative position, exactly as T5Attention._relative_position_bucket.
 *
 * `relativePosition` is keyIndex - queryIndex, so negative is in the past. `bidirectional` is
 * `not is_decoder`: the encoder splits the 32 buckets 16 + 16 across past and future, and the
 * decoder self-attention keeps all 32 for the past side. Getting that wrong is invisible on short
 * generations -- distances under 8 bucket identically either way -- and ruins long ones.
 *
 * The arithmetic is float32, as it is in MLX and in the checkpoint's own bias table: the scaled
 * bucket is truncated toward zero by the same conversion `asType(Int32)` performs, so a distance
 * of 9 with 32 buckets lands on the same row on both platforms.
 */
fun relativePositionBucket(
    relativePosition: Int,
    bidirectional: Boolean,
    numBuckets: Int,
    maxDistance: Int,
): Int {
    var n = -relativePosition
    val buckets: Int
    val offset: Int
    if (bidirectional) {
        buckets = numBuckets / 2
        offset = if (n < 0) buckets else 0
        n = abs(n)
    } else {
        buckets = numBuckets
        offset = 0
        n = maxOf(n, 0)
    }
    // Everything on this path stays integral. In Swift a numeric literal is a Double and one
    // slipped in here would make the bucket array float32, which gather rejects outright -- an
    // error, which is the only kind worth having; on the JVM the same slip would silently round
    // through Double instead, so the Int types are written out.
    val maxExact = buckets / 2
    val scaled = maxExact +
        (ln(n.toFloat() / maxExact.toFloat()) / ln(maxDistance.toFloat() / maxExact.toFloat()) *
            (buckets - maxExact).toFloat()).toInt()
    val clamped = minOf(scaled, buckets - 1)
    return offset + if (n < maxExact) n else clamped
}

/**
 * The bucket indices for one query/key block, which is what `positionBias` computes before it
 * gathers rows out of the bias table. Row-major [queryLength][keyLength]; the runner gathers the
 * table with these and reshapes to (1, heads, queryLength, keyLength).
 *
 * `offset` is `pastLen` on the serving path: the decoder's queries continue the cached positions
 * rather than restarting at 0, so a generated token attends to its own history with the same
 * distances it would have had in a teacher-forced forward.
 *
 * Only block 0 of each stack owns the relative position bias table and the rest reuse what it
 * computes -- that is how the checkpoint stores it.
 */
fun relativePositionBuckets(
    queryLength: Int,
    keyLength: Int,
    offset: Int = 0,
    bidirectional: Boolean,
    numBuckets: Int,
    maxDistance: Int,
): IntArray {
    val out = IntArray(queryLength * keyLength)
    for (q in 0 until queryLength) {
        val queryIndex = offset + q
        for (k in 0 until keyLength) {
            out[q * keyLength + k] =
                relativePositionBucket(k - queryIndex, bidirectional, numBuckets, maxDistance)
        }
    }
    return out
}

/**
 * Row-major [sequenceLength]: 0 where the key is real, [MASKED_LOGIT] where it is padding.
 *
 * The served path has one sentence per row and no padding at all -- [Decoder] asks the runner for
 * an all-real mask -- so this exists for batched inputs the app may build later, and for the parity
 * comparison against the Swift `additiveMask`.
 */
fun additiveMask(mask: IntArray): FloatArray =
    FloatArray(mask.size) { (1f - mask[it].toFloat()) * MASKED_LOGIT }

/**
 * Row-major [queryLength][keyLength]: each query may see its own position and everything before it.
 *
 * The queries are the *last* `queryLength` positions of the key block, which is why `arange` starts
 * at keyLength - queryLength: with a cache, query 0 is position `pastLen`, not position 0.
 */
fun causalMask(queryLength: Int, keyLength: Int): FloatArray {
    val out = FloatArray(queryLength * keyLength)
    for (q in 0 until queryLength) {
        val query = keyLength - queryLength + q
        for (k in 0 until keyLength) {
            out[q * keyLength + k] = if (k <= query) 0f else MASKED_LOGIT
        }
    }
    return out
}

/**
 * Whether a decode step needs a causal mask at all: `keyLength > 1`.
 *
 * The first step has one query and one key, so nothing is hidden from it and the mask would only
 * cost time. Swift writes the same condition, and ONNX Runtime gets the same graph shape.
 */
fun needsCausalMask(queryLength: Int, keyLength: Int): Boolean = keyLength > 1
