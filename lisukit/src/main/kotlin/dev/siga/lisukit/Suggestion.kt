package dev.siga.lisukit

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The suggestion queue at lisungo.lovable.app: English in, Lisu in, and a human reviews it
 * before anything reaches the dictionary.
 *
 * The API is one unauthenticated POST -- see the app's note of the api-docs page -- and the
 * limits it documents (1,000 characters of English, 2,000 of Lisu, 500 of context, 100 of
 * contributor) are enforced here before a request leaves the phone. Sending something the
 * server will 400 is a wasted round trip, and on a phone the difference between "your text is
 * too long" and "submission failed" is whether the reviewer's correction is salvageable.
 *
 * This lives in LisuKit rather than the app because the package has the test target: the
 * request a reviewer's correction turns into is exactly the sort of thing that should not be
 * trusted to eyeballing. There is no URLSession on the JVM, so the HTTP part sits behind
 * [SuggestionTransport] and everything above it -- the trimming, the limits, the body, the
 * answer -- is checked here without any network.
 */
data class LisuSuggestion(
    val english: String,
    val lisu: String,
    /** Optional on the server; nil sends no key at all, which is what the API asks for instead of an empty string. */
    val context: String? = null,
    val contributor: String? = null,
)

/**
 * One rejection, in words a reviewer can act on. The sheet shows the message with no other
 * context, so an empty or placeholder string is a dead end on screen -- which is what
 * [SuggestionTests] checks.
 */
sealed class SuggestionError(val reason: String) : Exception(reason) {
    data object EnglishEmpty : SuggestionError("There is no English to correct the translation of.")
    data object LisuEmpty : SuggestionError("Write the correct Lisu first.")

    data class EnglishTooLong(val characters: Int, val limit: Int) :
        SuggestionError("The English is $characters characters; the suggestion form takes at most $limit.")

    data class LisuTooLong(val characters: Int, val limit: Int) :
        SuggestionError("The correction is $characters characters; the suggestion form takes at most $limit.")

    data class ContextTooLong(val characters: Int, val limit: Int) :
        SuggestionError(
            "The note about where this came from is $characters characters; " +
                "the suggestion form takes at most $limit.",
        )

    data class ContributorTooLong(val characters: Int, val limit: Int) :
        SuggestionError(
            "The contributor name is $characters characters; the suggestion form " +
                "takes at most $limit. Shorten it, or send without a name.",
        )

    data class Server(val serverReason: String) : SuggestionError(serverReason)
    data class Transport(val transportReason: String) : SuggestionError(transportReason)
}

/** What the queue answers: an id when it took the suggestion, a reason when it did not. */
data class LisuSuggestionResponse(
    val success: Boolean,
    val id: String?,
    val message: String?,
    val error: String?,
)

/** The POST a suggestion turns into: the endpoint, the method, the content type, and the body. */
data class LisuSuggestionRequest(
    val url: String,
    val method: String,
    val contentType: String,
    val body: String,
)

/**
 * The one HTTP call this module needs, so the validation stays testable on the JVM. The app
 * implements it with its own client and sends `Content-Type: application/json`, as
 * [LisuSuggestionRequest.contentType] says.
 *
 * A status alone cannot tell the reviewer whether the queue took the suggestion, so a client
 * that has the response text should implement [SuggestionTextTransport] instead; the plain one
 * reads as Swift read a body it could not parse.
 */
interface SuggestionTransport {
    /** POSTs `body` to `url` and returns the HTTP status code. */
    fun post(url: String, body: String): Int
}

/** One HTTP answer: the status and, when there was one, the body. */
data class SuggestionHttpResult(val statusCode: Int, val body: String?)

/**
 * A transport that can hand back the response text. Implement this rather than
 * [SuggestionTransport] when the client has the body: `success` and the new id come from it, and
 * the queue's own error message is what the reviewer reads.
 */
interface SuggestionTextTransport : SuggestionTransport {
    fun postForResponse(url: String, body: String): SuggestionHttpResult

    override fun post(url: String, body: String): Int = postForResponse(url, body).statusCode
}

object SuggestionService {
    const val englishLimit = 1_000
    const val lisuLimit = 2_000
    const val contextLimit = 500
    const val contributorLimit = 100

    const val endpoint = "https://lisungo.lovable.app/api/public/suggest"

    /**
     * The trimmed suggestion and the validated limits as one step, so a caller cannot check
     * one and send the other. Throwing here means nothing was sent.
     */
    fun requestFor(suggestion: LisuSuggestion): LisuSuggestionRequest {
        val english = Whitespace.trim(suggestion.english)
        val lisu = Whitespace.trim(suggestion.lisu)
        val context = suggestion.context?.let { Whitespace.trim(it) }
        val contributor = suggestion.contributor?.let { Whitespace.trim(it) }

        if (english.isEmpty()) throw SuggestionError.EnglishEmpty
        if (lisu.isEmpty()) throw SuggestionError.LisuEmpty
        // Counts are grapheme clusters -- the units the API documents and the phone counts. A
        // tone mark hanging off a letter is one character to a reviewer, not two.
        val englishCount = Graphemes.count(english)
        val lisuCount = Graphemes.count(lisu)
        if (englishCount > englishLimit) throw SuggestionError.EnglishTooLong(englishCount, englishLimit)
        if (lisuCount > lisuLimit) throw SuggestionError.LisuTooLong(lisuCount, lisuLimit)
        context?.let {
            val count = Graphemes.count(it)
            if (count > contextLimit) throw SuggestionError.ContextTooLong(count, contextLimit)
        }
        contributor?.let {
            val count = Graphemes.count(it)
            if (count > contributorLimit) throw SuggestionError.ContributorTooLong(count, contributorLimit)
        }

        return LisuSuggestionRequest(
            url = endpoint,
            method = "POST",
            contentType = "application/json",
            // An empty optional goes out as no key at all, the way the docs ask for; Swift's
            // JSONEncoder leaves a nil field out of the object entirely.
            body = body(english, lisu, context?.takeIf { it.isNotEmpty() }, contributor?.takeIf { it.isNotEmpty() }),
        )
    }

    /**
     * Sends one suggestion. Any non-2xx, or a body that is not the documented shape, becomes a
     * [SuggestionError] -- the sheet decides what the reviewer sees.
     */
    suspend fun submit(suggestion: LisuSuggestion, transport: SuggestionTransport): LisuSuggestionResponse {
        val request = requestFor(suggestion)
        val result: SuggestionHttpResult
        try {
            result = if (transport is SuggestionTextTransport) {
                transport.postForResponse(request.url, request.body)
            } else {
                SuggestionHttpResult(transport.post(request.url, request.body), null)
            }
        } catch (error: Exception) {
            throw SuggestionError.Transport(
                "The suggestion could not be sent: " +
                    (error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName),
            )
        }
        val decoded = runCatching { responseFrom(result.body) }.getOrNull()
        if (result.statusCode !in 200..299) {
            throw SuggestionError.Server(
                decoded?.error ?: "The suggestion service said no (HTTP ${result.statusCode}). Try again in a moment.",
            )
        }
        if (decoded == null || !decoded.success) {
            throw SuggestionError.Server(decoded?.error ?: "The suggestion service gave no reason.")
        }
        return decoded
    }

    /** Compact JSON with the field names the API documents, in the order Swift's encoder writes them. */
    private fun body(english: String, lisu: String, context: String?, contributor: String?): String =
        buildString {
            fun field(name: String, value: JsonElement) {
                if (length > 1) append(',')
                append('"').append(name).append("\":").append(value.toString())
            }
            append('{')
            field("english", JsonPrimitive(english))
            field("lisu", JsonPrimitive(lisu))
            context?.let { field("context", JsonPrimitive(it)) }
            contributor?.let { field("contributor", JsonPrimitive(it)) }
            append('}')
        }
}

/**
 * The documented shape, read strictly: a body that is not an object, or that has no boolean
 * `success`, is not an answer -- exactly what Swift's `try? JSONDecoder().decode` turned into nil.
 * A `null` for the optional fields reads as absent, which is also what Swift does.
 */
private fun responseFrom(text: String?): LisuSuggestionResponse? {
    if (text == null) return null
    val container = (runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject) ?: return null
    val success = (container["success"] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.booleanOrNull
        ?: return null
    return LisuSuggestionResponse(
        success = success,
        id = optionalString(container, "id"),
        message = optionalString(container, "message"),
        error = optionalString(container, "error"),
    )
}

private fun optionalString(container: JsonObject, key: String): String? {
    val value = container[key] ?: return null
    if (value is JsonNull) return null
    val primitive = value as? JsonPrimitive
    if (primitive == null || !primitive.isString) {
        throw IllegalArgumentException("'$key' is not a string")
    }
    return primitive.content
}
