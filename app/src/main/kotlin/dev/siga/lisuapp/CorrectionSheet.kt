package dev.siga.lisuapp

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.ContributorName
import dev.siga.lisukit.Graphemes
import dev.siga.lisukit.KeyValueStorage
import dev.siga.lisukit.LisuSuggestion
import dev.siga.lisukit.SuggestionHttpResult
import dev.siga.lisukit.SuggestionService
import dev.siga.lisukit.SuggestionError
import dev.siga.lisukit.SuggestionTextTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The sheet behind "Correct this translation!", ported from
 * `ios/LisuApp/Sources/CorrectionSheet.swift`.
 *
 * A reviewer taps it because the model wrote Lisu that is wrong, types the Lisu they want, and the
 * suggestion goes to a queue for the editors to read. Nothing here changes a dictionary: the sheet's
 * own footer says so, because "saved" would promise something the app does not decide.
 *
 * The reviewer's name is stored before the network call, so a flight that drops the suggestion does
 * not also cost them the name they typed.
 */

/** Which correction the sheet is about. */
data class CorrectionRequest(val english: String, val wrongAnswer: String)

/**
 * The correction waiting to be edited.
 *
 * iOS opened `CorrectionSheet(english:wrongAnswer:theme:)`. The Android sheet's contract is
 * `CorrectionSheet(onDismiss)`, with no arguments to carry the pair, so the bubble and the
 * navigation both write here immediately before the sheet is composed, and the sheet reads it once,
 * in its first composition. Opened with nothing held, the sheet starts blank.
 */
object PendingCorrection {
    var request: CorrectionRequest? = null
}

/** Where the sheet is in sending its suggestion. */
sealed interface CorrectionPhase {
    /** The reviewer is still typing. */
    data object Editing : CorrectionPhase

    /** The POST is in flight. */
    data object Sending : CorrectionPhase

    /** The queue took it. */
    data object Sent : CorrectionPhase

    /** Why it did not go, in words the reviewer can act on. */
    data class Failed(val reason: String) : CorrectionPhase
}

/**
 * `SharedPreferences` behind LisuKit's key-value interface.
 *
 * iOS kept the contributor name in `UserDefaults`; this is the same single key, so Settings and the
 * correction sheet read and write one value rather than two that could disagree. Settings should
 * use this too, with `ContributorName.storageKey`.
 */
class LisuPreferences(context: Context) : KeyValueStorage {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        const val NAME = "lisu.settings"
    }
}

/** The suggestion endpoint over OkHttp. */
private class HttpSuggestionTransport(private val client: OkHttpClient) : SuggestionTextTransport {

    override fun postForResponse(url: String, body: String): SuggestionHttpResult {
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return client.newCall(request).execute().use { response ->
            SuggestionHttpResult(response.code, response.body?.string())
        }
    }
}

private val suggestionClient = OkHttpClient()

/** The chat font, at the size a bubble is drawn at. Book style changes letterforms only. */
private val lisuChatFontSize = 21.sp

@Composable
fun CorrectionSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalThemeColors.current
    val theme = LocalAppTheme.current
    val storage = remember(context) { LisuPreferences(context) }
    val request = remember { PendingCorrection.request ?: CorrectionRequest("", "") }
    val scope = rememberCoroutineScope()

    // The field starts as the answer on the bubble, because a correction is an edit of it.
    val state = remember { LisuKeyboardState().apply { text = request.wrongAnswer } }
    var contributor by remember { mutableStateOf(ContributorName.stored(storage)) }
    var phase by remember { mutableStateOf<CorrectionPhase>(CorrectionPhase.Editing) }
    var thanksShown by remember { mutableStateOf(false) }
    var keyboardShown by remember { mutableStateOf(false) }

    val editing = phase == CorrectionPhase.Editing
    val keyboardVisible = keyboardShown && editing
    LaunchedEffect(keyboardVisible) { state.keyboardVisible = keyboardVisible }

    // Lengths are counted in letters of Lisu, not UTF-16 units: one Lisu letter is often two
    // scalars, and ˍ after a letter is the tone that belongs to it.
    val englishTooLong = Graphemes.count(request.english) > SuggestionService.englishLimit
    val lisuTrimmed = trimLisuWhitespace(state.text)
    val lisuTooLong = Graphemes.count(lisuTrimmed) > SuggestionService.lisuLimit
    val contributorTrimmed = trimLisuWhitespace(contributor)
    val contributorTooLong =
        Graphemes.count(contributorTrimmed) > SuggestionService.contributorLimit
    val unchanged = lisuTrimmed == trimLisuWhitespace(request.wrongAnswer)
    val canSend = editing && !englishTooLong && !lisuTooLong && !contributorTooLong &&
        !unchanged && lisuTrimmed.isNotEmpty()

    fun submit() {
        if (!canSend) return
        // Stored before the send, and kept even when the send fails: a dropped request should not
        // cost the reviewer the name they typed.
        ContributorName.store(contributorTrimmed, storage)
        phase = CorrectionPhase.Sending
        scope.launch(Dispatchers.IO) {
            try {
                SuggestionService.submit(
                    LisuSuggestion(
                        english = request.english,
                        lisu = state.text,
                        context = "Correction offered under the translated bubble in the Lisu Android app",
                        contributor = if (contributorTrimmed.isEmpty()) null else contributorTrimmed,
                    ),
                    HttpSuggestionTransport(suggestionClient),
                )
                phase = CorrectionPhase.Sent
                thanksShown = true
            } catch (error: Exception) {
                // The service's own words when it has them; anything else is whatever the call
                // threw, which is at least a reason.
                phase = CorrectionPhase.Failed(
                    if (error is SuggestionError) error.reason
                    else error.message ?: error.javaClass.simpleName,
                )
            }
        }
    }

    val chatFont = if (theme.serifText) FontFamily.Serif else FontFamily.Default
    val chatStyle = TextStyle(fontSize = lisuChatFontSize, fontFamily = chatFont, color = colors.lisuText)
    val captionStyle = TextStyle(fontSize = 13.sp, color = colors.caption)

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onDismiss, enabled = phase != CorrectionPhase.Sending) {
                    Text("Close", color = colors.accent)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "Correct this translation",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.lisuText,
                )
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = { if (phase == CorrectionPhase.Sent) onDismiss() else submit() },
                    enabled = phase == CorrectionPhase.Sent || canSend,
                ) {
                    Text(
                        text = when (phase) {
                            CorrectionPhase.Sent -> "Done"
                            CorrectionPhase.Sending -> "Sending…"
                            else -> "Send"
                        },
                        color = colors.accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Section("English as asked") {
                    SelectionContainer {
                        Text(request.english, style = chatStyle)
                    }
                    if (englishTooLong) {
                        Warning(
                            "This is ${Graphemes.count(request.english)} characters; the suggestion form " +
                                "takes at most ${SuggestionService.englishLimit}. It cannot be sent.",
                        )
                    }
                }

                Section("The answer on the bubble") {
                    SelectionContainer {
                        Text(request.wrongAnswer, style = chatStyle.copy(color = colors.caption))
                    }
                }

                Section("Your correct Lisu") {
                    LisuField(
                        state = state,
                        enabled = editing,
                        onFocused = { focused -> keyboardShown = focused },
                    )
                    TextButton(
                        onClick = { keyboardShown = !keyboardShown },
                        enabled = editing,
                        modifier = Modifier.padding(start = 0.dp),
                    ) {
                        Text(
                            if (keyboardShown) "Hide Lisu keyboard" else "Show Lisu keyboard",
                            color = colors.accent,
                            fontSize = 13.sp,
                        )
                    }
                    if (lisuTooLong) {
                        // Counted as typed, not as it would be sent: what is on screen is what the
                        // reviewer is being told about.
                        Warning(
                            "This is ${Graphemes.count(state.text)} characters; the suggestion form " +
                                "takes at most ${SuggestionService.lisuLimit}.",
                        )
                    }
                    if (!lisuTooLong && unchanged) {
                        Text(
                            "This is still the answer that was given. Change it, or close this sheet.",
                            style = captionStyle,
                        )
                    }
                }

                Section("Your name") {
                    BasicTextField(
                        value = contributor,
                        onValueChange = { contributor = it },
                        enabled = editing,
                        textStyle = chatStyle,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Text,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        // The phone's own keyboard is right here: a name is Latin letters, and the
                        // Lisu keyboard is for the correction above.
                        if (contributor.isEmpty()) {
                            Text("Who is offering this correction?", style = chatStyle.copy(color = colors.caption))
                        }
                    }
                    if (contributorTooLong) {
                        Warning(
                            "This is ${Graphemes.count(contributorTrimmed)} characters; the suggestion form " +
                                "takes at most ${SuggestionService.contributorLimit}.",
                        )
                    }
                    Text(
                        text = if (contributorTrimmed.isEmpty()) {
                            "Optional. Send once and this phone remembers it for every correction after."
                        } else {
                            "Saved as $contributorTrimmed and filled in here from now on. " +
                                "Change it here, or in Settings."
                        },
                        style = captionStyle,
                    )
                }

                val failed = phase as? CorrectionPhase.Failed
                if (failed != null) {
                    Warning(failed.reason, iconTint = Color(0xFFFF3B30))
                }

                Text("Every suggestion goes to the editors. Nothing reaches the dictionary until they accept it.",
                    style = captionStyle)
            }

            LisuKeyboardPanel(state, Modifier.fillMaxWidth())
        }

        if (thanksShown) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .padding(horizontal = 28.dp)
                        .background(colors.background, RoundedCornerShape(18.dp))
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Text(
                        "Thanks! Waiting for review.",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.lisuText,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFF34C759), RoundedCornerShape(12.dp))
                            .clickable { onDismiss() }
                            .semantics { contentDescription = "OK, close this window" }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("OK", color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    val colors = LocalThemeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = colors.caption)
        content()
    }
}

/** A limit that has been passed, said with its count: the reviewer needs to know how much to cut. */
@Composable
private fun Warning(reason: String, iconTint: Color = Color(0xFFFF9500)) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Top) {
        androidx.compose.material3.Icon(
            imageVector = Icons.Filled.Warning,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = iconTint,
        )
        Text(reason, fontSize = 13.sp, color = iconTint)
    }
}
