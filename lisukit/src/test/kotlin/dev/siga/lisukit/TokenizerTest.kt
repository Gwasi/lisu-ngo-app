package dev.siga.lisukit

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test

// Tests against the same fixtures the Swift tests read, written by mlx/swift_fixtures.py from the
// Python side: the Hugging Face ByT5 tokenizer and its decoding. The numbers in the fixtures are
// what the served model sees, so matching them is the requirement -- not matching my reading of
// the docs. Sharing the files is the point: a change in the Python pipeline has to fail on both
// platforms instead of quietly diverging.
private val tokenizerJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class TextCase(
    val text: String,
    val ids: List<Int>,
    val decoded: String,
    @SerialName("decoded_raw") val decodedRaw: String,
)

@Serializable
private data class DecodeCase(
    val ids: List<Int>,
    val decoded: String,
    @SerialName("decoded_raw") val decodedRaw: String,
)

@Serializable
private data class TokenizerFixture(val cases: List<TextCase>, val decodes: List<DecodeCase>)

private val tokenizerFixture: TokenizerFixture by lazy {
    Assumptions.assumeTrue(
        Fixtures.exists("tokenizer.json"),
        "tokenizer.json is not in the fixtures directory; generate it with mlx/swift_fixtures.py",
    )
    tokenizerJson.decodeFromString(TokenizerFixture.serializer(), Fixtures.read("tokenizer.json"))
}

class TokenizerTest {

    @Test
    fun encodeMatchesHuggingFace() {
        val fixture = tokenizerFixture
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for ((index, item) in fixture.cases.withIndex()) {
            val mine = tokenizer.encode(item.text).toList()
            if (mine != item.ids) {
                failures += "#$index ${item.text.take(40)}: got ${mine.take(12)} want ${item.ids.take(12)}"
            }
        }
        assertEquals(
            0,
            failures.size,
            "encode disagreed on ${failures.size} of ${fixture.cases.size}: ${failures.take(5)}",
        )
    }

    @Test
    fun decodeMatchesHuggingFace() {
        val fixture = tokenizerFixture
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for ((index, item) in fixture.cases.withIndex()) {
            val ids = item.ids.toIntArray()
            val skip = tokenizer.decode(ids)
            val raw = tokenizer.decode(ids, skipSpecialTokens = false)
            if (skip != item.decoded || raw != item.decodedRaw) {
                failures += "#$index ids ${ids.toList().take(8)}: got ${skip.debug()}/${raw.debug()} " +
                    "want ${item.decoded.debug()}/${item.decodedRaw.debug()}"
            }
        }
        assertEquals(
            0,
            failures.size,
            "decode disagreed on ${failures.size}: ${failures.take(5)}",
        )
    }

    /**
     * Every single id, and crafted broken byte sequences: decode must drop the same bytes Python
     * drops, not substitute U+FFFD.
     */
    @Test
    fun decodeHandlesEveryIdAndBrokenSequences() {
        val fixture = tokenizerFixture
        val tokenizer = ByT5Tokenizer()
        val failures = mutableListOf<String>()
        for ((index, item) in fixture.decodes.withIndex()) {
            val ids = item.ids.toIntArray()
            val skip = tokenizer.decode(ids)
            val raw = tokenizer.decode(ids, skipSpecialTokens = false)
            if (skip != item.decoded || raw != item.decodedRaw) {
                failures += "#$index ids ${ids.toList()}: got ${skip.debug()}/${raw.debug()} " +
                    "want ${item.decoded.debug()}/${item.decodedRaw.debug()}"
            }
        }
        assertEquals(
            0,
            failures.size,
            "decode disagreed on ${failures.size} of ${fixture.decodes.size}: ${failures.take(8)}",
        )
    }
}
