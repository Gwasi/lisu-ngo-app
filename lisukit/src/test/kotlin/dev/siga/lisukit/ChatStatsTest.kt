package dev.siga.lisukit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// The line under a chat bubble is a product surface, so it is tested like one.
//
// These assert the exact strings, not the shape of them: milliseconds below one
// second rather than "0.4 s", two decimals above it, and a rate of zero rather than
// a division by zero when nothing was generated.

class ChatStatsTest {
    @Test
    fun timeIsQuotedInMillisecondsBelowOneSecond() {
        assertEquals("420 ms", ChatStats(beam = 1, inputTokens = 60, outputTokens = 88, seconds = 0.4196).timeLabel)
        assertEquals("0 ms", ChatStats(beam = 1, inputTokens = 0, outputTokens = 0, seconds = 0.0).timeLabel)
        assertEquals("1.23 s", ChatStats(beam = 4, inputTokens = 60, outputTokens = 126, seconds = 1.234).timeLabel)
        assertEquals("12.50 s", ChatStats(beam = 8, inputTokens = 242, outputTokens = 498, seconds = 12.5).timeLabel)
    }

    @Test
    fun theLabelsAreTheStringsTheChatScreenShows() {
        val stats = ChatStats(beam = 4, inputTokens = 60, outputTokens = 126, seconds = 1.234)
        assertEquals("1.23 s · beam 4 · 102 tok/s", stats.label)
        assertEquals("1.23 s · beam 4 · 60 in → 126 out · 102 tok/s", stats.detailLabel)
        assertEquals(126.0 / 1.234, stats.tokensPerSecond, 1e-9)
    }

    /**
     * A half-centisecond is not a tie in binary: 1.325 is stored slightly below the
     * middle, so it prints 1.32. Written down because it looks like a rounding bug
     * the first time you see it on screen.
     */
    @Test
    fun aHalfValueRoundsDownBecauseItIsNotExactlyAHalf() {
        assertEquals("1.32 s", ChatStats(beam = 4, inputTokens = 60, outputTokens = 126, seconds = 1.325).timeLabel)
    }

    @Test
    fun noTimeMeansNoRateRatherThanADivisionByZero() {
        val stats = ChatStats(beam = 4, inputTokens = 12, outputTokens = 0, seconds = 0.0)
        assertEquals(0.0, stats.tokensPerSecond, 0.0)
        assertEquals("0 ms · beam 4 · 0 tok/s", stats.label)
    }

    @Test
    fun statsSurviveTheRoundTripThroughTheTranscriptFile() {
        val stats = ChatStats(beam = 8, inputTokens = 242, outputTokens = 498, seconds = 12.5)
        val encoded = Json.encodeToString(ChatStats.serializer(), stats)
        assertEquals(stats, Json.decodeFromString(ChatStats.serializer(), encoded))
        // Swift's synthesized encoder leaves an absent warning out of the object entirely;
        // the field names here are the ones the phone's file has.
        val object_ = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(4, object_.size)
        for (name in listOf("beam", "inputTokens", "outputTokens", "seconds")) {
            assertTrue(object_.containsKey(name), "'$name' is not a field the phone reads")
        }
    }

    /** A warning is kept, and it stays out of the speed line so it cannot be read as a measurement. */
    @Test
    fun aWarningTravelsButDoesNotJoinTheLabel() {
        val stats = ChatStats(beam = 4, inputTokens = 60, outputTokens = 126, seconds = 1.234, warning = "ꓗ missing")
        val encoded = Json.encodeToString(ChatStats.serializer(), stats)
        assertEquals(stats, Json.decodeFromString(ChatStats.serializer(), encoded))
        assertTrue(Json.parseToJsonElement(encoded).jsonObject.containsKey("warning"))
        assertEquals("1.23 s · beam 4 · 102 tok/s", stats.label)
    }
}
