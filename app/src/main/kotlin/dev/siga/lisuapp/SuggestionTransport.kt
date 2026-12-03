package dev.siga.lisuapp

import dev.siga.lisukit.SuggestionHttpResult
import dev.siga.lisukit.SuggestionService
import dev.siga.lisukit.SuggestionTextTransport
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The app's HTTP client, so a suggestion reaches `lisungo.lovable.app/api/public/suggest`.
 *
 * LisuKit keeps every part of a suggestion that can be tested without a network -- the trimming,
 * the grapheme counts, the limits, the JSON body, the reading of the answer -- behind
 * [SuggestionTransport], and this is the half that touches the wire. It implements
 * [SuggestionTextTransport] rather than the plain one because the queue's `success`, its id, and
 * the message a reviewer reads on a failure are all in the response body: a status code alone
 * turns "the note is too long" into "submission failed".
 *
 * The endpoint is not spelled out here. [SuggestionService.requestFor] puts
 * [SuggestionService.endpoint] into the request it hands to this class, so the URL is LisuKit's
 * single copy and cannot drift from the one its tests pin.
 *
 * [postForResponse] blocks. `SuggestionService.submit` is a suspend function that calls it
 * directly, so whoever sends a correction runs it off the main thread
 * (`withContext(Dispatchers.IO)`); on a phone a two-second network call on the UI thread is
 * indistinguishable from a crash, which is the same rule the model load follows.
 */
class OkHttpSuggestionTransport(
    private val client: OkHttpClient = OkHttpSuggestionTransport.sharedClient,
) : SuggestionTextTransport {

    override fun postForResponse(url: String, body: String): SuggestionHttpResult {
        val request = Request.Builder()
            .url(url)
            // LisuKit has already built the JSON and said what it is; nothing here rewrites it.
            .post(body.toRequestBody(JSON))
            .build()
        client.newCall(request).execute().use { response ->
            // A 204 or a body-less error still has a status, and `SuggestionService` reads the
            // missing body as "no JSON", which is what it is.
            return SuggestionHttpResult(response.code, response.body?.string())
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /**
         * One client for the app. OkHttp wants a shared instance -- its connection pool and thread
         * pool are the point of it -- and the timeouts are the difference between a sheet that says
         * "the suggestion could not be sent" and one that hangs.
         */
        val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}
