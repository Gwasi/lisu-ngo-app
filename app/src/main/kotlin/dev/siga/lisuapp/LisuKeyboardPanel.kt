package dev.siga.lisuapp

import android.text.Editable
import android.text.TextWatcher
import android.graphics.Typeface
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.siga.lisukit.Graphemes
import dev.siga.lisukit.LisuKeyboard
import dev.siga.lisukit.LisuKeyboardKey

/**
 * The in-app Lisu keyboard and the Lisu field that uses it, ported from
 * `ios/LisuApp/Sources/LisuKeyboardView.swift`.
 *
 * Two pieces, as on iOS. [LisuField] is a text field that never asks the phone for its keyboard:
 * iOS does that by handing the field an empty zero-height input view, and Android does it with
 * `showSoftInputOnFocus = false` -- the caret still blinks, selection, copy and paste keep working,
 * and no Latin keys ever appear, because a Latin keyboard cannot produce one letter of Lisu.
 * [LisuKeyboardPanel] is the keyboard the app draws instead, from `LisuKeyboard.rows` in LisuKit.
 *
 * [LisuKeyboardState] is the bridge between them, which is what `LisuFieldController` is on iOS:
 * the keyboard edits the field at the caret rather than replacing the whole string, because a
 * correction is an edit of the answer on the bubble.
 */

/** The text the keyboard writes, the layer it is in, and whether it is on screen. */
class LisuKeyboardState {
    /** The field's text. Reads and writes participate in recomposition. */
    var text: String by mutableStateOf("")

    /** The layer the keyboard is in, for the 21 letters that exist only under shift. */
    var shifted: Boolean by mutableStateOf(false)

    /** Whether the keyboard is on screen. The panel draws only while this is true. */
    var keyboardVisible: Boolean by mutableStateOf(false)

    /** The field while it is on screen; null when it is not, which is how a key falls back. */
    internal var editor: EditText? = null

    /**
     * Writes `chunk` at the caret, focusing the field first: a tap on a key is always enough to
     * write, even from a field nobody has touched yet.
     */
    fun insert(chunk: String) {
        if (chunk.isEmpty()) return
        val view = editor
        if (view == null || !view.isEnabled) {
            text = text + chunk
            return
        }
        if (!view.isFocused) view.requestFocus()
        val editable: Editable = view.text ?: return
        val start = view.selectionStart.coerceAtLeast(0)
        val end = view.selectionEnd.coerceAtLeast(0).coerceAtMost(editable.length)
        val from = minOf(start, end)
        val to = maxOf(start, end)
        editable.replace(from, to, chunk)
        val moved = from + chunk.length
        view.setSelection(moved.coerceAtMost(editable.length))
    }

    /**
     * Deletes the selection, or the letter before the caret when there is none. Backspace removes
     * one letter of Lisu at a time, not one UTF-16 unit: ꓸꓼ is two scalars, and ˍ sitting after a
     * letter is the tone that belongs to it.
     */
    fun deleteBackward() {
        val view = editor
        if (view == null || !view.isEnabled) {
            text = Graphemes.dropLast(text)
            return
        }
        if (!view.isFocused) view.requestFocus()
        val editable: Editable = view.text ?: return
        val start = view.selectionStart.coerceAtLeast(0)
        val end = view.selectionEnd.coerceIn(start, editable.length)
        if (end > start) {
            editable.replace(start, end, "")
            view.setSelection(start)
            return
        }
        if (start == 0) return
        var clusterStart = 0
        var seen = 0
        for (cluster in Graphemes.clusters(editable.toString())) {
            val next = seen + cluster.length
            if (next >= start) {
                clusterStart = seen
                break
            }
            seen = next
        }
        val length = start - clusterStart
        if (length <= 0) return
        editable.replace(clusterStart, start, "")
        view.setSelection(clusterStart)
    }
}

/**
 * The keyboard itself, drawn from `LisuKeyboard.rows`.
 *
 * It is a bottom inset, not a dialog: iOS puts it in the sheet's safe area so the last row of the
 * form can always be scrolled clear of the keys.
 */
@Composable
fun LisuKeyboardPanel(state: LisuKeyboardState, modifier: Modifier = Modifier) {
    if (!state.keyboardVisible) return
    val colors = LocalThemeColors.current

    Column(
        modifier = modifier
            .padding(horizontal = 6.dp, vertical = 8.dp)
            .background(colors.panel.copy(alpha = 0.92f), RoundedCornerShape(18.dp))
            .border(1.dp, colors.panelStroke.copy(alpha = 0.55f), RoundedCornerShape(18.dp)),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Icon(
                imageVector = KeyboardIcon,
                contentDescription = null,
                modifier = Modifier.width(12.dp).height(12.dp),
                tint = colors.caption,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (state.shifted) "Lisu keyboard, shifted letters" else "Lisu keyboard",
                fontSize = 12.sp,
                color = colors.caption,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (state.shifted) "shift on" else "shift off",
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = colors.caption,
            )
        }

        LisuKeyboard.rows.forEachIndexed { index, row ->
            // The first row is the digits, which are smaller: the letters are what a correction is
            // typed with.
            val rowHeight = if (index == 0) 30.dp else 44.dp
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.height(rowHeight)) {
                for (key in row) {
                    Key(key, state, Modifier.weight(key.width.toFloat()))
                }
            }
        }
    }
}

/**
 * One key. The width of a row is divided into units so space can be three keys wide without the
 * letter keys shrinking to fit it; each key then gets its own share of the row.
 */
@Composable
private fun Key(key: LisuKeyboardKey, state: LisuKeyboardState, modifier: Modifier) {
    val colors = LocalThemeColors.current
    val label = key.label(state.shifted)
    val isShiftKey = key.special == LisuKeyboardKey.Special.Shift
    val active = isShiftKey && state.shifted

    Box(
        modifier = modifier
            .fillMaxHeight()
            .background(if (active) colors.accent else colors.lisuBubble, RoundedCornerShape(8.dp))
            .clickable { press(key, state) }
            .semantics { contentDescription = accessibilityLabel(key, label, state.shifted) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontSize = if (key.special == null) 21.sp else 15.sp,
            fontWeight = if (key.special == null) FontWeight.Normal else FontWeight.Medium,
            color = if (active) Color.White else colors.lisuText,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/**
 * One key press. Shift is a layer, not a sticky mode: it ends after the next key, the way a
 * hardware shift ends after the letter it was held for.
 */
private fun press(key: LisuKeyboardKey, state: LisuKeyboardState) {
    when (key.special) {
        LisuKeyboardKey.Special.Shift -> state.shifted = !state.shifted
        LisuKeyboardKey.Special.Delete -> state.deleteBackward()
        null -> {
            state.insert(key.output(state.shifted))
            state.shifted = false
        }
    }
}

private fun accessibilityLabel(key: LisuKeyboardKey, label: String, shifted: Boolean): String =
    when (key.special) {
        LisuKeyboardKey.Special.Shift -> if (shifted) "Shift off" else "Shift on, for the letters that need it"
        LisuKeyboardKey.Special.Delete -> "Delete one letter"
        null -> label
    }

/**
 * The Lisu field: white text on the theme's darkest card, and no system keyboard, ever.
 *
 * The Android equivalent of iOS's empty `inputView` is `showSoftInputOnFocus = false`, which is
 * what the platform offers for exactly this: the view still takes focus and still shows a caret,
 * selection handles and the copy/paste menu, and the input method is never asked to appear.
 */
@Composable
fun LisuField(
    state: LisuKeyboardState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onFocused: (Boolean) -> Unit = {},
) {
    val theme = LocalAppTheme.current
    val colors = theme.fieldColors()

    Box(
        modifier = Modifier
            .background(colors.background, RoundedCornerShape(10.dp))
            .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp)
            .heightIn(min = 78.dp),
    ) {
        AndroidView(
            modifier = modifier.fillMaxWidth(),
            factory = { context ->
                EditText(context).apply {
                    // The whole trick, and the reason this is a `TextView` and not a Compose text
                    // field: the phone's keyboard must never appear for this field.
                    showSoftInputOnFocus = false
                    background = null
                    setPadding(0, 0, 0, 0)
                    setTextColor(colors.text.toArgb())
                    highlightColor = Color(0x59FFFFFF).toArgb()
                    textSize = 21f
                    gravity = Gravity.START or Gravity.TOP
                    inputType = EditorInfo.TYPE_CLASS_TEXT or
                        EditorInfo.TYPE_TEXT_FLAG_MULTI_LINE or
                        EditorInfo.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    addTextChangedListener(
                        object : TextWatcher {
                            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                            override fun afterTextChanged(s: Editable?) {
                                val now = s?.toString() ?: ""
                                if (state.text != now) state.text = now
                            }
                        },
                    )
                    state.editor = this
                }
            },
            update = { view ->
                view.isEnabled = enabled
                view.typeface = if (theme.serifText) Typeface.create(Typeface.SERIF, Typeface.NORMAL)
                else Typeface.DEFAULT
                view.setTextColor(colors.text.toArgb())
                view.setOnFocusChangeListener { _, hasFocus -> onFocused(hasFocus) }
                // Only rewritten when something outside the field changed it, so typing never
                // resets the caret or the selection.
                if (view.text?.toString() != state.text) {
                    view.setText(state.text)
                    view.setSelection(state.text.length.coerceAtMost(view.text?.length ?: 0))
                }
            },
        )
    }

    DisposableEffect(state) {
        onDispose { state.editor = null }
    }
}

/** The keyboard glyph iOS draws with the `keyboard` SF Symbol. */
private val KeyboardIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "keyboard",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(2f, 6f)
            lineTo(22f, 6f)
            lineTo(22f, 18f)
            lineTo(2f, 18f)
            close()
            moveTo(4f, 8f)
            lineTo(4f, 16f)
            lineTo(20f, 16f)
            lineTo(20f, 8f)
            close()
        }
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 10f)
            horizontalLineTo(8f)
            verticalLineTo(12f)
            horizontalLineTo(6f)
            close()
            moveTo(10f, 10f)
            horizontalLineTo(12f)
            verticalLineTo(12f)
            horizontalLineTo(10f)
            close()
            moveTo(14f, 10f)
            horizontalLineTo(16f)
            verticalLineTo(12f)
            horizontalLineTo(14f)
            close()
            moveTo(7f, 13f)
            horizontalLineTo(17f)
            verticalLineTo(14.5f)
            horizontalLineTo(7f)
            close()
        }
    }.build()
}
