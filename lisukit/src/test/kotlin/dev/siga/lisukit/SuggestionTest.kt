package dev.siga.lisukit

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The suggestion request built for lisungo.lovable.app.
 *
 * The API documents its limits on the api-docs page; these tests keep Android's side
 * honest about them. What is checked here is the request, never the network: the review
 * queue is someone's live data, and a test that posts to it would be a suggestion nobody
 * asked for. Every submission below goes through a fake [SuggestionTransport].
 */
class SuggestionTest {
    private val suggestion = LisuSuggestion(
        english = "apple",
        lisu = "ꓯ‐ꓑꓳ",
        context = "Fruit",
        contributor = "Gwa Si",
    )

    /** Swift decoded the body as `[String: String]`; a non-string value fails the same way here. */
    private fun fields(request: LisuSuggestionRequest): Map<String, String> =
        Json.parseToJsonElement(request.body).jsonObject
            .mapValues { it.value.jsonPrimitive.content }

    @Test
    fun theEndpointAndMethodAreWhatTheApiDocsSay() {
        val request = SuggestionService.requestFor(suggestion)
        assertEquals("https://lisungo.lovable.app/api/public/suggest", request.url)
        assertEquals(SuggestionService.endpoint, request.url)
        assertEquals("POST", request.method)
        assertEquals("application/json", request.contentType)
    }

    @Test
    fun theFourFieldsGoOutWithTheirOwnNames() {
        val fields = fields(SuggestionService.requestFor(suggestion))
        assertEquals("apple", fields["english"])
        assertEquals("ꓯ‐ꓑꓳ", fields["lisu"])
        assertEquals("Fruit", fields["context"])
        assertEquals("Gwa Si", fields["contributor"])
    }

    /** The docs ask for empty optional fields to be absent or null, not empty strings. */
    @Test
    fun emptyOptionalsAreLeftOutEntirely() {
        val fields = fields(
            SuggestionService.requestFor(
                LisuSuggestion(english = "apple", lisu = "ꓯ‐ꓑꓳ", context = "   ", contributor = null),
            ),
        )
        assertFalse(fields.containsKey("context"))
        assertFalse(fields.containsKey("contributor"))
        assertEquals(2, fields.size)
    }

    /**
     * A correction typed around spaces is still the correction; the whitespace is the
     * text field's, not the reviewer's. The no-break space matters: `String.trim()` on the
     * JVM would leave it on the front of the Lisu.
     */
    @Test
    fun bothSidesAreTrimmedBeforeSending() {
        val fields = fields(
            SuggestionService.requestFor(
                LisuSuggestion(english = "  apple \n", lisu = " ꓯ‐ꓑꓳ  "),
            ),
        )
        assertEquals("apple", fields["english"])
        assertEquals("ꓯ‐ꓑꓳ", fields["lisu"])
    }

    @Test
    fun theDocumentedLimitsAreEnforcedBeforeAnythingIsSent() {
        val englishOver = assertThrows(SuggestionError.EnglishTooLong::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(
                    english = "a".repeat(SuggestionService.englishLimit + 1),
                    lisu = "ꓯ‐ꓑꓳ",
                ),
            )
        }
        assertEquals(SuggestionService.englishLimit + 1, englishOver.characters)
        assertEquals(SuggestionService.englishLimit, englishOver.limit)

        assertThrows(SuggestionError.LisuTooLong::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(english = "apple", lisu = "ꓯ".repeat(SuggestionService.lisuLimit + 1)),
            )
        }

        // The name is the field a reviewer now types on the phone, so its own limit has to
        // be its own rejection: a name over 100 characters said "the correction is too long"
        // until this was checked, which sends a reviewer looking at the wrong field.
        val contributorOver = assertThrows(SuggestionError.ContributorTooLong::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(
                    english = "apple",
                    lisu = "ꓯ‐ꓑꓳ",
                    contributor = "n".repeat(SuggestionService.contributorLimit + 1),
                ),
            )
        }
        assertEquals(SuggestionService.contributorLimit + 1, contributorOver.characters)
        assertEquals(SuggestionService.contributorLimit, contributorOver.limit)

        assertThrows(SuggestionError.ContextTooLong::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(
                    english = "apple",
                    lisu = "ꓯ‐ꓑꓳ",
                    context = "c".repeat(SuggestionService.contextLimit + 1),
                ),
            )
        }
    }

    /**
     * The limits are counted in grapheme clusters, not UTF-16 units: a tone mark hanging off
     * a letter is one character to a reviewer, and counting it as two would reject text that
     * the queue accepts.
     */
    @Test
    fun limitsAreCountedInCharactersNotCodeUnits() {
        // A letter carrying a combining mark is one character to a reviewer and two UTF-16
        // units to Kotlin; counting units would reject text the queue accepts.
        val marked = "ꓗ\u030D".repeat(120)
        assertEquals(240, marked.length)
        assertEquals(120, Graphemes.count(marked))
        val error = assertThrows(SuggestionError.ContributorTooLong::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(english = "apple", lisu = "ꓯ‐ꓑꓳ", contributor = marked),
            )
        }
        assertEquals(120, error.characters, "the rejection quotes the number a reviewer can count")
    }

    @Test
    fun oneCharacterUnderEachLimitIsAccepted() {
        val request = SuggestionService.requestFor(
            LisuSuggestion(
                english = "a".repeat(SuggestionService.englishLimit),
                lisu = "ꓯ".repeat(SuggestionService.lisuLimit),
            ),
        )
        assertFalse(request.body.isBlank())
    }

    @Test
    fun aNameAtTheLimitIsSentAndANameJustOverItIsNot() {
        val atLimit = "n".repeat(SuggestionService.contributorLimit)
        val fields = fields(
            SuggestionService.requestFor(
                LisuSuggestion(english = "apple", lisu = "ꓯ‐ꓑꓳ", contributor = atLimit),
            ),
        )
        assertEquals(atLimit, fields["contributor"])
        assertThrows(SuggestionError::class.java) {
            SuggestionService.requestFor(
                LisuSuggestion(english = "apple", lisu = "ꓯ‐ꓑꓳ", contributor = "${atLimit}n"),
            )
        }
    }

    /**
     * An empty side would be accepted by the server as a 400 with a message nobody on the
     * phone can act on, so the sheet's Send button is not the only thing that refuses.
     */
    @Test
    fun anEmptySideIsRejectedHereToo() {
        val english = assertThrows(SuggestionError.EnglishEmpty::class.java) {
            SuggestionService.requestFor(LisuSuggestion(english = " \n ", lisu = "ꓯ‐ꓑꓳ"))
        }
        assertEquals(SuggestionError.EnglishEmpty, english)

        val lisu = assertThrows(SuggestionError.LisuEmpty::class.java) {
            SuggestionService.requestFor(LisuSuggestion(english = "apple", lisu = "  "))
        }
        assertEquals(SuggestionError.LisuEmpty, lisu)
    }

    /**
     * Every error has to be one a reviewer can read: the sheet shows the message with
     * no other context, so an empty or placeholder string is a dead end on screen.
     */
    @Test
    fun everyRejectionSaysSomethingTheReviewerCanActOn() {
        val errors: List<SuggestionError> = listOf(
            SuggestionError.EnglishEmpty,
            SuggestionError.LisuEmpty,
            SuggestionError.EnglishTooLong(characters = 1200, limit = 1000),
            SuggestionError.LisuTooLong(characters = 2400, limit = 2000),
            SuggestionError.ContextTooLong(characters = 700, limit = 500),
            SuggestionError.ContributorTooLong(characters = 140, limit = 100),
            SuggestionError.Server("The suggestion service said no (HTTP 500). Try again in a moment."),
            SuggestionError.Transport("The suggestion could not be sent: offline"),
        )
        for (error in errors) {
            val text = error.reason
            assertFalse(text.isBlank(), "$error has no usable message")
            assertTrue(text.length > 10, "$error is too short to help")
            assertEquals(text, error.message, "the message the sheet shows is the reason")
        }
    }

    @Test
    fun aQueuedSuggestionComesBackWithItsId() = runBlocking {
        val transport = FakeTransport(status = 200, responseText = """{"success":true,"id":"42"}""")
        val response = SuggestionService.submit(suggestion, transport)
        assertTrue(response.success)
        assertEquals("42", response.id)
        assertEquals(SuggestionService.endpoint, transport.sentUrl)
        val sent = Json.parseToJsonElement(transport.sentBody!!).jsonObject
        assertEquals("apple", sent["english"]?.jsonPrimitive?.content)
        assertEquals("ꓯ‐ꓑꓳ", sent["lisu"]?.jsonPrimitive?.content)
    }

    /** The queue's own words beat the generic ones, because they name the field to fix. */
    @Test
    fun theServerReasonIsWhatTheReviewerReads() = runBlocking {
        val transport = FakeTransport(
            status = 400,
            responseText = """{"success":false,"error":"The Lisu text has characters outside the Lisu block."}""",
        )
        val error = assertThrows(SuggestionError.Server::class.java) {
            runBlocking { SuggestionService.submit(suggestion, transport) }
        }
        assertEquals("The Lisu text has characters outside the Lisu block.", error.serverReason)
    }

    @Test
    fun aServerThatSaysNothingGetsAUsefulMessage() = runBlocking {
        val error = assertThrows(SuggestionError.Server::class.java) {
            runBlocking { SuggestionService.submit(suggestion, FakeTransport(status = 500, responseText = null)) }
        }
        assertTrue(error.reason.contains("HTTP 500"), error.reason)
        assertTrue(error.reason.contains("Try again"), error.reason)
    }

    /** A 200 whose body is not the documented shape is not an answer -- the queue may have said no. */
    @Test
    fun anUnreadableBodyIsNotTreatedAsSuccess() = runBlocking {
        val error = assertThrows(SuggestionError.Server::class.java) {
            runBlocking {
                SuggestionService.submit(suggestion, FakeTransport(status = 200, responseText = "<html>nope</html>"))
            }
        }
        assertEquals("The suggestion service gave no reason.", error.reason)
    }

    /** `success: false` at 200 still fails, with the queue's reason. */
    @Test
    fun aRejectedSuggestionAtTwoHundredStillFails() = runBlocking {
        val error = assertThrows(SuggestionError.Server::class.java) {
            runBlocking {
                SuggestionService.submit(
                    suggestion,
                    FakeTransport(status = 200, responseText = """{"success":false,"error":"Too soon."}"""),
                )
            }
        }
        assertEquals("Too soon.", error.serverReason)
    }

    @Test
    fun aTransportThatCannotReportItsBodyCannotClaimSuccess() = runBlocking {
        // A plain SuggestionTransport only reports a status. Swift treated a body it could not
        // read as no answer, and a status alone is the same kind of silence.
        val statusOnly = object : SuggestionTransport {
            override fun post(url: String, body: String): Int = 200
        }
        val error = assertThrows(SuggestionError.Server::class.java) {
            runBlocking { SuggestionService.submit(suggestion, statusOnly) }
        }
        assertEquals("The suggestion service gave no reason.", error.reason)
    }

    @Test
    fun aFailedSendSaysWhyTheNetworkFailed() = runBlocking {
        val transport = object : SuggestionTextTransport {
            override fun postForResponse(url: String, body: String): SuggestionHttpResult =
                throw IllegalStateException("offline")
        }
        val error = assertThrows(SuggestionError.Transport::class.java) {
            runBlocking { SuggestionService.submit(suggestion, transport) }
        }
        assertTrue(error.reason.contains("offline"), error.reason)
    }

    /** Nothing goes out when the suggestion is not sendable, so a bad sheet cannot waste a request. */
    @Test
    fun anInvalidSuggestionIsRejectedBeforeTheTransportIsTouched() {
        val transport = FakeTransport(status = 200, responseText = """{"success":true,"id":"42"}""")
        assertThrows(SuggestionError.LisuEmpty::class.java) {
            runBlocking { SuggestionService.submit(LisuSuggestion(english = "apple", lisu = "   "), transport) }
        }
        assertNull(transport.sentUrl)
    }

    private class FakeTransport(
        private val status: Int,
        private val responseText: String?,
    ) : SuggestionTextTransport {
        var sentUrl: String? = null
        var sentBody: String? = null

        override fun postForResponse(url: String, body: String): SuggestionHttpResult {
            sentUrl = url
            sentBody = body
            return SuggestionHttpResult(status, responseText)
        }
    }
}
