package dev.siga.lisukit

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

/**
 * What a generation cost, in the units it is actually measured in.
 *
 * The chat screen puts the response time under the assistant's bubble, so the
 * formatting of that line is part of the product, and "1.32 s" versus "1320 ms"
 * versus "1 s" is the sort of thing that drifts if nobody wrote it down as a test.
 */
@Serializable
data class ChatStats(
    val beam: Int,
    val inputTokens: Int,
    val outputTokens: Int,
    val seconds: Double,
    /**
     * Something about this answer the reviewer needs to know that is not about speed -- the one
     * in use is a number that was asked for and did not come through. Kept out of `label` so a
     * warning cannot be mistaken for a measurement.
     */
    var warning: String? = null,
) {
    val tokensPerSecond: Double
        get() = if (seconds > 0) outputTokens.toDouble() / seconds else 0.0

    /** Sub-second work is quoted in milliseconds; nothing worth reading is "0.4 s". */
    val timeLabel: String
        get() = if (seconds < 1) "${(seconds * 1000).roundToInt()} ms" else fixed(seconds, 2) + " s"

    val label: String
        get() = "$timeLabel · beam $beam · ${fixed(tokensPerSecond, 0)} tok/s"

    val detailLabel: String
        get() = "$timeLabel · beam $beam · $inputTokens in → $outputTokens out · " +
            "${fixed(tokensPerSecond, 0)} tok/s"
}

/**
 * Swift's `String(format: "%.2f", value)` is C's printf: it rounds the exact binary value, and a
 * value like 1.325 is stored slightly below the middle, so it prints 1.32. `BigDecimal(value)` is
 * that exact value, so rounding it here reproduces the phone's answer instead of depending on
 * what a particular `Formatter` implementation happens to do. Half-to-even, because that is the
 * rounding mode printf converts in.
 */
private fun fixed(value: Double, decimals: Int): String {
    if (!value.isFinite()) return value.toString()
    return BigDecimal(value).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()
}
