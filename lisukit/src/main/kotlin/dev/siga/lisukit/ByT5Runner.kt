package dev.siga.lisukit

// The seam between the search and the weights.
//
// On iOS the model is MLX (`ByT5Model.swift`). On Android the same exported graph runs under ONNX
// Runtime inside the app module, which this library must not import. So everything the decoder
// needs from the network is expressed here, shaped the way `Decode.swift` actually calls it: one
// encoder pass, then one token per row per step, with a cache that the beam search re-points.
//
// The shapes are written out because a runner that returns them transposed produces plausible
// numbers and a wrong Lisu sentence, which is the failure mode with no error message.

/**
 * The decoder's KV cache, opaque to the search.
 *
 * The search only ever does two things with it: hand it back to [ByT5Runner.decode] and call
 * [reorder]. That is all `Decode.swift` does with MLX's `AttentionCache` pairs, so nothing about
 * layers, heads or dtypes needs to leak into the search.
 */
interface PastState {
    /** Decoder layers, the Swift `numDecoderLayers` the caches were created with. */
    val numLayers: Int

    /** Rows currently cached. Must equal the batch the next [ByT5Runner.decode] feeds. */
    val batch: Int

    /**
     * Cached positions per row -- Swift's `pastLen`. The runner uses it for the decoder's position
     * offset: queries continue the cached positions instead of restarting at 0.
     */
    val length: Int

    /**
     * Point every row at the cached history of row `parents[row]`.
     *
     * Gathers along the batch axis, in place, for *both* the self-attention and the cross-attention
     * caches -- Swift's `reorder` touches `[layer.selfAttention, layer.crossAttention]`. Cross
     * keys and values are computed once and reused, so leaving them un-permuted would leave row i
     * attending to a sentence it is no longer a hypothesis about.
     *
     * `parents` has `batch` entries, each a row index of the state before this call.
     */
    fun reorder(parents: IntArray)
}

/**
 * One decode step's output.
 *
 * @property logits row-major `[batch][vocabSize]`, float32, for the newest position only -- Swift's
 *   `decodeStep(..., logitsLastOnly: true)`, which is numpy's `logits[:, -1, :]` on the Python side.
 *   `logits.size == batch * config.vocabSize`.
 * @property batch rows this step fed, i.e. `inputIds.size`.
 * @property past the cache *after* this step: it already contains the tokens just fed, and the
 *   search calls [PastState.reorder] on it before the next step.
 */
class DecodeStep(
    val logits: FloatArray,
    val batch: Int,
    val past: PastState,
) {
    /** `logits.size / batch`; the vocab the runner was built for. */
    val vocab: Int
        get() = logits.size / batch
}

/**
 * The network. Implemented by ONNX Runtime in the app module; implemented by a scripted fake in
 * tests, so the search is tested without weights.
 *
 * Rules the implementation has to honour, carried over from `ByT5Model.swift` because they are the
 * ones that cost real Lisu when they were wrong:
 *
 *   * LayerNorm is the RMS kind -- mean(x*x), never mean-centred.
 *   * Attention scores are *not* divided by sqrt(head_dim); the scale is 1.0 (Mesh-TensorFlow T5).
 *   * The encoder's relative position buckets are bidirectional, the decoder's are not; see
 *     [relativePositionBucket].
 *   * Only decoder/encoder block 0 owns the bias table; the other blocks reuse what it computes.
 *   * Projections and FF layers have no biases, and the FF is `gelu_new` -- the tanh approximation,
 *     see [geluNew].
 *   * A decode step needs a causal mask only when `keyLength > 1`, see [needsCausalMask].
 *   * The encoder mask on this path is all-real: one sentence per row, no padding, which is why
 *     [ByT5Runner.encode] takes no mask.
 */
interface ByT5Runner {
    /** Vocabulary size, layer counts and the token ids the search needs. */
    val config: ByT5Config

    /**
     * Run the encoder over one sentence.
     *
     * @return row-major `[inputIds.size][config.dModel]`, float32: the encoder's last hidden state
     *   after the final RMS norm, which is what `ByT5Model.encode` returns.
     */
    fun encode(inputIds: IntArray): FloatArray

    /**
     * One decoder step for `inputIds.size` rows.
     *
     * @param inputIds each row is exactly one token -- the newest token of that hypothesis, the
     *   decoder start token on the first step. Everything older lives in `past`; Swift flattens
     *   the same thing into `[rows, 1]`.
     * @param past the cache from the previous step, or null on the first step (empty caches). The
     *   runner takes `pastLen` from `past.length` and must create a state with
     *   `batch == inputIds.size` when `past` is null.
     * @param encoderStates row-major `[batch][seq][config.dModel]` -- the [encode] output broadcast
     *   to the batch. [Decoder] broadcasts it, so `batch` always equals `inputIds.size`; on iOS
     *   that is Swift's `concatenated(Array(repeating: state, count: beam), axis: 0)`.
     * @return logits for the newest position of every row, plus the advanced cache.
     */
    fun decode(inputIds: List<IntArray>, past: PastState?, encoderStates: FloatArray): DecodeStep
}
