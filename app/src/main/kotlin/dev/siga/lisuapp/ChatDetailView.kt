package dev.siga.lisuapp

import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.ChatMessage
import dev.siga.lisukit.ChatRole
import dev.siga.lisukit.ChatSession
import java.util.UUID

/**
 * The chat itself: the transcript, and the bar you type into.
 *
 * This view is always on screen. The chats drawer slides over it and the toolbar controls live in
 * [AppNavigation], so nothing here can leave you with a page that has no bubbles and no way to
 * type. Above the text field there is nothing: no model name, no beam number, no token counts. The
 * only numbers the chat shows are the ones under an answer, which describe that answer.
 *
 * The search settings are fixed at the values the parity tests were run with -- beam 4, 900 tokens,
 * a 12-token no-repeat window, length penalty 1.00 -- which are `DecodeOptions`' own defaults in
 * LisuKit, and which [ChatRuntime] uses. Nothing here can move them.
 */

/** The three verses iOS offers on an empty chat, verbatim. */
private val suggestions = listOf(
    "And there was evening, and there was morning-the third day.",
    "Altogether, Lamech lived a total of 777 years, and then he died.",
    "Later she gave birth to his brother Abel. Now Abel kept flocks, and Cain worked the soil.",
)

@Composable
fun ChatDetailView(
    runtime: ChatRuntime,
    session: ChatSession?,
    /** Opens a new chat and closes the drawer, as iOS's `onStart` does. */
    onStart: () -> UUID,
    onCorrect: (english: String, wrongAnswer: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalThemeColors.current
    val theme = LocalAppTheme.current
    val revision = runtime.revision
    val messages = remember(revision) { session?.messages?.toList() ?: emptyList() }
    // The draft belongs to the chat you are looking at: switching chats must not carry a half-typed
    // sentence into the next one.
    var draft by remember(session?.id) { mutableStateOf("") }
    val listState = rememberLazyListState()

    // One path for "send this", because iOS's sample buttons do exactly what the field's send
    // button does: put the line in the field, then send it.
    fun send(text: String) {
        val body = trimSwiftSpaces(text)
        if (body.isEmpty() || runtime.busy) return
        // Typing into an empty screen must always be enough to get a translation.
        val id = session?.id ?: onStart()
        draft = ""
        runtime.sendParagraph(body, id)
    }

    // iOS scrolls on a message count change, and again when a generation finishes: the last line
    // of an answer is the thing you came to read, and it lands below the fold otherwise.
    LaunchedEffect(messages.size, runtime.busy) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Box(modifier = modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
            // The transcript keeps a deep bottom inset so the last answer can always be scrolled
            // clear of the floating panel; without it the panel sits on the newest bubble.
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 14.dp,
                end = 14.dp,
                top = 12.dp,
                bottom = 112.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (session == null) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "No chat selected",
                            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.lisuText),
                        )
                        Text(
                            text = "Open one from the chats drawer, or start one here.",
                            style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.caption),
                        )
                        Text(
                            text = "New chat",
                            modifier = Modifier
                                .background(colors.accent, RoundedCornerShape(8.dp))
                                .clickable(onClickLabel = "New chat") { onStart() }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Medium, color = Color.White),
                        )
                    }
                }
            } else if (messages.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Nothing typed yet.",
                            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.lisuText),
                        )
                        // First run is the store's own flag: a phone with nothing saved yet gets the
                        // invitation, a phone that has been used gets the promise about the record.
                        Text(
                            text = if (runtime.store.firstRun) {
                                "This is the first chat on this phone."
                            } else {
                                "The transcript stays on this phone between launches, and every " +
                                    "bubble can be copied."
                            },
                            style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.caption),
                        )
                        suggestions.forEach { sample ->
                            Text(
                                text = sample,
                                modifier = Modifier
                                    .clickable(enabled = !runtime.busy, onClickLabel = "Send this line") { send(sample) }
                                    .border(1.dp, colors.panelStroke.copy(alpha = 0.7f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.lisuText),
                            )
                        }
                    }
                }
            }
            items(messages, key = { it.id }) { message ->
                BubbleView(
                    message = message,
                    sourceEnglish = englishSource(message, messages),
                    onCorrect = onCorrect,
                )
            }
        }

        composer(
            runtime = runtime,
            theme = theme,
            // The panel is anchored to the bottom of the transcript, not stacked after it, so the
            // bubbles scroll underneath it.
            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter).safeDrawingPadding(),
            draft = draft,
            onDraft = { draft = it },
            onSend = { send(draft) },
        )
    }
}

/**
 * The English an answer came from, for "Correct this translation!".
 *
 * `sendParagraph` always appends the question immediately before the answer, so the nearest
 * preceding you-message that has any text is that answer's English. Working it out from the
 * transcript instead of storing it on the answer means sessions saved before this button existed
 * have it too, and there is no second copy of the sentence that could disagree with the first.
 */
private fun englishSource(message: ChatMessage, messages: List<ChatMessage>): String? {
    if (message.role != ChatRole.LISU) return null
    val here = messages.indexOfFirst { it.id == message.id }
    if (here < 0) return null
    var before = here - 1
    while (before >= 0) {
        val candidate = messages[before]
        if (candidate.role == ChatRole.YOU && trimSwiftSpaces(candidate.text).isNotEmpty()) {
            return candidate.text
        }
        before -= 1
    }
    return null
}

/**
 * The composer: the suggested lines above the field when the chat is empty, the field, the send
 * button, and the keyboard toggle.
 *
 * It floats over the transcript on a translucent panel rather than being a strip bolted to the
 * bottom, and the panel's body follows the theme's `panelLook` -- a blur on iOS has no Android
 * counterpart, so everything but Solid gets a translucent card in the theme's panel colour and
 * Solid gets an opaque one.
 */
@Composable
private fun composer(
    runtime: ChatRuntime,
    theme: dev.siga.lisukit.AppTheme,
    modifier: Modifier = Modifier,
    draft: String,
    onDraft: (String) -> Unit,
    onSend: () -> Unit,
) {
    val colors = LocalThemeColors.current
    val view = LocalView.current
    var keyboardShown by remember { mutableStateOf(false) }
    val panelShape = RoundedCornerShape(24.dp)
    val opaque = theme.panelIsOpaque()
    // The three material weights iOS picks between become three alphas here: a blur cannot be
    // drawn on Android, so the translucency is what carries the difference.
    val panelAlpha = when {
        opaque -> 1f
        theme.panelLook == dev.siga.lisukit.PanelLook.ULTRA_THIN -> 0.72f
        theme.panelLook == dev.siga.lisukit.PanelLook.THIN -> 0.82f
        else -> 0.90f
    }
    val canSend = trimSwiftSpaces(draft).isNotEmpty() && !runtime.busy

    Box(
        modifier = modifier
            .shadow(elevation = 14.dp, shape = panelShape, ambientColor = Color.Black.copy(alpha = 0.18f))
            .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    if (opaque) colors.panel else colors.panel.copy(alpha = panelAlpha),
                    panelShape,
                )
                .border(1.dp, colors.panelStroke.copy(alpha = 0.55f), panelShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraft,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp, max = 140.dp)
                        .border(1.dp, colors.panelStroke.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    textStyle = BubbleViewSpec.chatTextStyle(theme, 17.sp).copy(color = colors.lisuText),
                    cursorBrush = SolidColor(colors.accent),
                    // iOS `.lineLimit(1...5)`: five lines of English, then the field stops growing.
                    maxLines = 5,
                    enabled = !runtime.busy,
                    decorationBox = { inner ->
                        if (draft.isEmpty()) {
                            Text(text = "English", style = TextStyle(fontSize = 17.sp, color = colors.caption))
                        }
                        inner()
                    },
                )

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clickable {
                            keyboardShown = !keyboardShown
                            val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            if (keyboardShown) imm?.showSoftInput(view, InputMethodManager.SHOW_IMPLICIT)
                            else imm?.hideSoftInputFromWindow(view.windowToken, 0)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Keyboard,
                        contentDescription = if (keyboardShown) "Hide the keyboard" else "Show the keyboard",
                        tint = colors.caption,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(if (canSend) colors.accent else colors.caption.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
                        .clickable(enabled = canSend) { onSend() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send",
                        tint = colors.yourText,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}
