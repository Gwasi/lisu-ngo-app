@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package dev.siga.lisuapp

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.AppTheme
import dev.siga.lisukit.ChatMessage
import dev.siga.lisukit.ChatRole
import dev.siga.lisukit.ConfidenceVerdict

/**
 * One bubble and the line under it -- the Android shape of `BubbleView.swift`.
 *
 * The spec of this file lives on that side: one bubble per message, the measured cost of an answer
 * under it, copy offered twice (a button that is always there, and a long-press menu that also has
 * the version with the numbers), and "Correct this translation!" on a finished answer whose English
 * is known. The theme comes from [LocalThemeColors] rather than an argument, which is how
 * `ThemeScope` hands the palette to every screen at once.
 */
object BubbleViewSpec {

    /**
     * One size for both scripts: 21, the iOS `BubbleView.textSize`.
     *
     * They used to be 17 pt English against 26 pt Lisu. Measured with CoreText on the actual
     * strings -- the English verse and the Lisu answer the phone produced -- at 21 pt the ink
     * height is 19.15 pt for English and 18.46 pt for Lisu, with cap heights 14.80 and 14.99, so
     * the letters themselves come out the same height, which is what "the same size" has to mean
     * across two scripts. Points and dp/sp are the same unit on Android, so 21 pt is 21 sp here.
     */
    val textSize: TextUnit = 21.sp

    /**
     * The text a theme wants. Book style is the only one that changes letterforms, and it changes
     * them to a serif -- iOS's `.serif` design is New York, Android's `FontFamily.Serif` is Noto
     * Serif, so the letterforms are a different serif and only the *choice* of serif carries over.
     */
    fun chatTextStyle(theme: AppTheme, size: TextUnit = textSize): TextStyle = TextStyle(
        fontFamily = if (theme.serifText) FontFamily.Serif else FontFamily.Default,
        fontSize = size,
    )

    /** iOS's `.footnote`, the size every secondary label in a bubble is set in. */
    val footnoteSize: TextUnit = 13.sp

    /** iOS's `.caption`, the copy icon. */
    val captionSize: TextUnit = 12.sp

    /** iOS's `.caption2` with `.fontDesign(.monospaced)`: the measured numbers. */
    val caption2Size: TextUnit = 10.sp
}

@Composable
fun BubbleView(
    message: ChatMessage,
    modifier: Modifier = Modifier,
    /** The English this answer was translated from, when it can be named. Answers only. */
    sourceEnglish: String? = null,
    /** Opens the correction sheet for this answer. */
    // The sheet takes no arguments, so the pair travels through `PendingCorrection.request`, which
    // `CorrectionSheet.kt` declares and reads when it is composed.
    onCorrect: (english: String, wrongAnswer: String) -> Unit = { english, answer ->
        PendingCorrection.request = CorrectionRequest(english, answer)
    },
) {
    val colors = LocalThemeColors.current
    val theme = LocalAppTheme.current
    val clipboard = LocalClipboardManager.current
    var menuShown by remember { mutableStateOf(false) }
    val isAnswer = message.role == ChatRole.LISU
    val bubbleShape = RoundedCornerShape(18.dp)

    Column(
        modifier = modifier
            .fillMaxWidth()
            // iOS: `.frame(maxWidth: .infinity, alignment: isAnswer ? .leading : .trailing)`.
            .padding(start = if (isAnswer) 0.dp else 24.dp),
        horizontalAlignment = if (isAnswer) Alignment.Start else Alignment.End,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box {
            if (message.pending) {
                Row(
                    modifier = Modifier
                        .background(colors.lisuBubble.copy(alpha = 0.6f), bubbleShape)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "thinking",
                        style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.caption),
                    )
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = colors.caption)
                }
            } else {
                Text(
                    text = message.text,
                    modifier = Modifier
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { menuShown = true },
                            onLongClickLabel = if (message.stats == null) "Copy" else "Copy this message",
                        )
                        .background(if (isAnswer) colors.lisuBubble else colors.yourBubble, bubbleShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    style = BubbleViewSpec.chatTextStyle(theme).copy(
                        color = if (isAnswer) colors.lisuText else colors.yourText,
                    ),
                    // iOS `.lineSpacing(4)`: 4 pt of leading added to each line, so the line box is
                    // the text size plus the spacing. Compose has no separate line-spacing property.
                    lineHeight = 25.sp,
                )
            }

            // The long-press menu iOS put on the bubble: plain copy, and the copy that carries
            // the numbers with it.
            DropdownMenu(expanded = menuShown, onDismissRequest = { menuShown = false }) {
                DropdownMenuItem(
                    text = { Text("Copy") },
                    onClick = {
                        clipboard.setText(AnnotatedString(message.text))
                        menuShown = false
                    },
                )
                message.stats?.let { stats ->
                    DropdownMenuItem(
                        text = { Text("Copy with numbers") },
                        onClick = {
                            clipboard.setText(AnnotatedString(message.text + "\n" + stats.detailLabel))
                            menuShown = false
                        },
                    )
                }
            }
        }

        caption(message, colors, clipboard)

        // Only a finished answer whose English is known can be corrected, and only if there is an
        // answer to correct: an empty or failed bubble has nothing to fix.
        if (canCorrect(message, sourceEnglish)) {
            Row(
                modifier = Modifier
                    .combinedClickable(
                        onClick = {
                            val english = sourceEnglish.orEmpty()
                            PendingCorrection.request = CorrectionRequest(english, message.text)
                            onCorrect(english, message.text)
                        },
                    )
                    .padding(horizontal = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Edit, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                Text(
                    text = "Correct this translation!",
                    style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.accent),
                )
            }
        }
    }
}

/**
 * The row under the bubble: a warning if there is one, then the model's own uncertainty about
 * the answer, then the measured line, then copy.
 *
 * On an English message there is nothing measured, so the row is only the copy button -- which is
 * what iOS shows, because the numbers describe an answer and not a question.
 */
@Composable
private fun caption(
    message: ChatMessage,
    colors: ThemeColors,
    clipboard: androidx.compose.ui.platform.ClipboardManager,
) {
    val stats = message.stats
    val warning = stats?.warning
    val confidence = message.confidence
    if (warning == null && stats == null && confidence == null && message.pending) return

    Row(
        modifier = Modifier.padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        warning?.let {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Warning, contentDescription = null, tint = Color(0xFFFF9500), modifier = Modifier.size(14.dp))
                Text(
                    text = it,
                    style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = Color(0xFFFF9500)),
                )
            }
        }
        confidenceBadge(confidence)
        stats?.let {
            Text(
                text = it.label,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = BubbleViewSpec.caption2Size,
                    color = colors.caption,
                ),
            )
        }
        if (!message.pending) {
            Box(
                modifier = Modifier
                    .combinedClickable(
                        onClick = { clipboard.setText(AnnotatedString(message.text)) },
                        onLongClickLabel = "Copy this message",
                    )
                    .padding(2.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Notes,
                    contentDescription = "Copy this message",
                    tint = colors.caption,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * The model's own uncertainty about this answer, when the validated threshold says the score
 * means something. NOT_SCORED and UNVALIDATED draw nothing -- that silence is the point: an
 * answer measured outside the calibration band, or measured against a threshold that belongs to
 * a different checkpoint, gets no opinion rather than an invented one. The words are the ones
 * the workbench in `static/ui.html` shows; the colours are the iOS system green and red, the
 * same hardcoded pair the warning line above uses for system orange.
 */
@Composable
private fun confidenceBadge(verdict: ConfidenceVerdict.Verdict?) {
    val decided = verdict ?: return
    val (text, color) = when (decided.kind) {
        ConfidenceVerdict.Kind.CONFIDENT -> "✓ model confident" to Color(0xFF34C759)
        ConfidenceVerdict.Kind.UNSURE -> "⚠ unsure answer — check it" to Color(0xFFFF3B30)
        ConfidenceVerdict.Kind.NOT_SCORED, ConfidenceVerdict.Kind.UNVALIDATED -> return
    }
    Text(
        text = text,
        style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = color),
        // Android has no hover tooltip; the why travels as the content description, so a screen
        // reader hears the measurement the badge was decided from.
        modifier = Modifier.semantics { contentDescription = "$text — ${decided.why}" },
    )
}

private fun canCorrect(message: ChatMessage, sourceEnglish: String?): Boolean =
    message.role == ChatRole.LISU &&
        !message.pending &&
    // Trimming that means what Swift's `trimmingCharacters(in: .whitespacesAndNewlines)` means:
    // a non-breaking space around a Lisu answer is still nothing to correct.
    !trimSwiftSpaces(message.text).isEmpty() &&
    !trimSwiftSpaces(sourceEnglish.orEmpty()).isEmpty()

/**
 * Swift's Unicode `White_Space` trim, the same set LisuKit's internal `Whitespace` uses.
 *
 * LisuKit keeps that helper `internal`, so the app repeats the set here rather than reaching into
 * a module that decided not to expose it. Kotlin's `String.trim()` keeps U+00A0 and the thin and
 * ideographic spaces, which would let a wrapped bubble look correctable when it is not.
 */
internal fun trimSwiftSpaces(text: String): String {
    if (text.isEmpty()) return text
    var start = 0
    var end = text.length
    while (start < end && isWhiteSpace(text.codePointAt(start))) {
        start += Character.charCount(text.codePointAt(start))
    }
    while (end > start && isWhiteSpace(text.codePointBefore(end))) {
        end -= Character.charCount(text.codePointBefore(end))
    }
    return text.substring(start, end)
}

private fun isWhiteSpace(codePoint: Int): Boolean = when (codePoint) {
    0x0009, 0x000A, 0x000B, 0x000C, 0x000D, 0x0020, 0x0085, 0x00A0, 0x1680,
    0x2000, 0x2001, 0x2002, 0x2003, 0x2004, 0x2005, 0x2006, 0x2007, 0x2008,
    0x2009, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
    else -> false
}
