package dev.siga.lisukit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.floor

// Can the model tell when it is wrong? The model has no confidence head and no way to abstain,
// but every decoding step it emits a distribution over the next byte, and the log-probability of
// the byte it chose can be recorded while the answer is generated ([Decoder] via
// [DecodeConfidence]) and read against a threshold afterwards.
//
// The threshold is not invented here and not tuned here. It was validated on verses the model
// never trained on -- `grammar/confidence.py` on the Python side measures which of the model's
// own numbers separate wrong answers from right ones, at which cut, with what precision and
// recall -- and the validation wrote `logs/confidence_threshold.json`, which ships in the app as
// `app/src/main/assets/model/confidence-threshold.json`. [ConfidenceVerdict] applies that file to
// one answer and nothing else. With no threshold on disk, or a threshold validated on a different
// checkpoint, the verdict is UNVALIDATED and the app draws nothing rather than an opinion that
// was never measured.

/**
 * What the decode loop measured about one generated sequence: the log-probability of every byte
 * it chose, summarised the way `per_token_stats` in `grammar/confidence.py` summarises its own
 * list.
 *
 * @property logpMean mean of the per-step log-probabilities, or null when nothing was measured.
 * @property logpP10 the 10th percentile of the same values -- linear interpolation between order
 *   statistics, which is what `torch.quantile(0.10)` computes -- or null.
 * @property logpMin the least confident step, or null.
 * @property nSteps how many steps these values came from: one per generated token, the step that
 *   chose EOS included.
 */
data class DecodeConfidence(
    val logpMean: Double?,
    val logpP10: Double?,
    val logpMin: Double?,
    val nSteps: Int,
) {
    companion object {
        /** Nothing was measured: a generation that produced no steps at all. */
        val EMPTY = DecodeConfidence(null, null, null, 0)

        /**
         * The summary of one sequence's per-step log-probabilities, in the order they were
         * chosen. The decoder start token is not in the list -- it was fed, never chosen -- and
         * the step that chose EOS is, because its log-probability was measured like every other.
         */
        fun of(logProbs: List<Double>): DecodeConfidence {
            if (logProbs.isEmpty()) return EMPTY
            val sorted = logProbs.sorted()
            return DecodeConfidence(
                logpMean = logProbs.sum() / logProbs.size,
                logpP10 = quantile(sorted, 0.10),
                logpMin = sorted.first(),
                nSteps = logProbs.size,
            )
        }

        /**
         * Several model calls, one answer: a paragraph is cut into pieces and each piece is
         * decoded on its own. Combined the way `translate_confident` in `translate.py` combines
         * its pieces -- the mean of the per-call means, the worst tail of each call, the worst
         * step of each call -- so the phone and the workbench quote the same numbers for the
         * same paragraph. Pieces that measured nothing (a pinned gloss, a copied number) are
         * left out rather than averaged in as zeros.
         */
        fun combine(parts: List<DecodeConfidence>): DecodeConfidence {
            val measured = parts.filter { it.nSteps > 0 }
            if (measured.isEmpty()) return EMPTY
            val means = measured.mapNotNull { it.logpMean }
            return DecodeConfidence(
                logpMean = if (means.isEmpty()) null else means.sum() / means.size,
                logpP10 = measured.mapNotNull { it.logpP10 }.minOrNull(),
                logpMin = measured.mapNotNull { it.logpMin }.minOrNull(),
                nSteps = measured.sumOf { it.nSteps },
            )
        }

        /**
         * The q-quantile of a sorted list, linear interpolation between order statistics -- the
         * numpy and torch definition, not a "nearest rank" one. `sorted` has at least one entry.
         */
        private fun quantile(sorted: List<Double>, q: Double): Double {
            if (sorted.size == 1) return sorted[0]
            val position = q * (sorted.size - 1)
            val lower = floor(position).toInt()
            val upper = minOf(lower + 1, sorted.size - 1)
            return sorted[lower] + (position - lower) * (sorted[upper] - sorted[lower])
        }
    }
}

/**
 * The validated flagging threshold, as `grammar/confidence.py` wrote it.
 *
 * The field names are the file's own, not this class's preference: the same JSON is read on the
 * Python side and here, and a rename on either would silently stop the badge from applying.
 * Every field but [feature] and [cut] has a default, because the validation writes some of them
 * only when it has them -- `higherIsConfident` defaults to true and [minLen] to 0, the same
 * defaults `verdict_for` uses -- and an extra field must not break the read. A file that is
 * missing, truncated, or missing a required field parses to null, which the verdict turns into
 * UNVALIDATED: the badge stays silent rather than guessing.
 */
@Serializable
data class ThresholdFile(
    val feature: String,
    val cut: Double,
    @SerialName("higher_is_confident") val higherIsConfident: Boolean = true,
    val precision: Double? = null,
    val recall: Double? = null,
    @SerialName("bad_chrf") val badChrf: Double? = null,
    @SerialName("flag_fraction") val flagFraction: Double? = null,
    @SerialName("min_len") val minLen: Int = 0,
    @SerialName("min_len_note") val minLenNote: String? = null,
    val checkpoint: String? = null,
    @SerialName("checkpoint_sha256_16") val checkpointSha25616: String? = null,
    @SerialName("validated_at") val validatedAt: String? = null,
) {
    companion object {
        // Extra keys are ignored on purpose: the validation writes fields this runtime does not
        // read (bad_chrf, flag_fraction, validated_at), and a file written by a newer run must
        // still open.
        private val json = Json { ignoreUnknownKeys = true }

        /** The file as parsed, or null: absent, malformed, or missing [feature] or [cut]. */
        fun parse(text: String): ThresholdFile? = try {
            json.decodeFromString<ThresholdFile>(text)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The rules that turn one answer's measurements into a badge, in the order `verdict_for` applies
 * them on the Python side. Every refusal is a UNVALIDATED verdict, which the app draws as
 * nothing: the badge may only ever speak with the voice of a validation that covers this answer.
 */
object ConfidenceVerdict {

    /** What the badge says. NOT_SCORED and UNVALIDATED draw nothing. */
    enum class Kind { CONFIDENT, UNSURE, NOT_SCORED, UNVALIDATED }

    /** A [Kind] plus the sentence that decided it, for whoever asks why the badge says that. */
    data class Verdict(val kind: Kind, val why: String)

    /**
     * The features this runtime measures. The validation scored entropy and beam agreement too,
     * but the decode loop here records only the log-probabilities of the bytes chosen, so a
     * threshold on any other feature is refused rather than answered from a number that does not
     * exist on this side.
     */
    private val MEASURED = setOf("logp_mean", "logp_p10", "logp_min")

    /**
     * @param lisuLength the answer's length in characters -- what the calibration band was
     *   measured on (`len` in `verdict_for`), not tokens and not bytes.
     * @param identityMatches whether the threshold's checkpoint and its sixteen-hex-digit digest
     *   are the checkpoint this build serves; the app compares them against
     *   `model-manifest.json`. A threshold validated on a different model is exactly the silent
     *   lie this function exists to refuse.
     */
    fun verdict(
        logpMean: Double?,
        logpP10: Double?,
        logpMin: Double?,
        lisuLength: Int,
        threshold: ThresholdFile?,
        identityMatches: Boolean,
    ): Verdict {
        if (threshold == null) return Verdict(Kind.UNVALIDATED, "no validation threshold on disk")
        if (!identityMatches) {
            val validated = threshold.checkpoint ?: "an unnamed checkpoint"
            return Verdict(
                Kind.UNVALIDATED,
                "threshold was validated on $validated, serving a different checkpoint",
            )
        }
        val feature = threshold.feature
        if (feature !in MEASURED) {
            return Verdict(Kind.UNVALIDATED, "feature $feature is not measured on this runtime")
        }
        val value = when (feature) {
            "logp_mean" -> logpMean
            "logp_p10" -> logpP10
            else -> logpMin
        }
        if (value == null) {
            return Verdict(Kind.UNVALIDATED, "the $feature of this answer is not measured")
        }
        // The cut was calibrated on answers of at least minLen characters. Below that the byte
        // certainty of wrong and right overlaps -- measured on the reviewer's probes, short
        // answers flag at precision 0.3 -- so the meter stays silent there rather than cry wolf.
        if (lisuLength < threshold.minLen) {
            return Verdict(
                Kind.NOT_SCORED,
                "answer shorter than the ${threshold.minLen}-character calibration band",
            )
        }
        val unsure =
            if (threshold.higherIsConfident) value < threshold.cut else value > threshold.cut
        // The same shape `verdict_for` prints: the value at three decimals, the cut as the file
        // wrote it, and the validation's own precision and recall next to it.
        return Verdict(
            if (unsure) Kind.UNSURE else Kind.CONFIDENT,
            "$feature=" + String.format(Locale.ROOT, "%.3f", value) +
                " vs cut ${threshold.cut}" +
                " (precision ${threshold.precision ?: "None"}, recall ${threshold.recall ?: "None"})",
        )
    }
}