package dev.siga.lisuapp

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.ChatRole
import dev.siga.lisukit.ChatSession
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch

/**
 * The chats drawer: every chat on this phone, newest activity first, sliding in from the left.
 *
 * A drawer rather than a column that replaces the screen, for the iOS reason: with no chats left a
 * column becomes an empty page with no bubbles and nowhere to type. The chat stays underneath and
 * this is something you open and close.
 *
 * Three ways to remove a chat, because one is not enough: swipe a row, Select mode with checkboxes
 * and Select All, or Delete all chats in Settings. The store owns the order; this only asks.
 */
@Composable
fun SessionsSidebar(
    sessions: List<ChatSession>,
    selectedId: UUID?,
    onStart: () -> Unit,
    onPick: (UUID) -> Unit,
    onClose: () -> Unit,
    /** Removes these chats from the store. The caller keeps the selection and the open chat honest. */
    onDelete: (List<UUID>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalThemeColors.current
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<UUID>()) }

    Column(modifier = modifier.fillMaxHeight().safeDrawingPadding()) {
        header(
            selecting = selecting,
            onStart = onStart,
            onToggleSelecting = {
                selecting = !selecting
                if (!selecting) picked = emptySet()
            },
            onClose = onClose,
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(modifier = Modifier.fillMaxSize()) {
                items(sessions, key = { it.id }) { session ->
                    row(
                        session = session,
                        selecting = selecting,
                        picked = picked.contains(session.id),
                        selected = selectedId == session.id && !selecting,
                        onToggle = {
                            picked = if (picked.contains(session.id)) picked - session.id else picked + session.id
                        },
                        onPick = { onPick(session.id) },
                        onDelete = {
                            remove(picked, session.id, onDelete)
                            picked = picked - session.id
                        },
                    )
                }
            }
            if (sessions.isEmpty()) {
                Text(
                    text = "No chats yet. The new-chat button starts one.",
                    modifier = Modifier.padding(16.dp),
                    style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.caption),
                )
            }
        }

        if (selecting) {
            selectionBar(
                sessions = sessions,
                picked = picked,
                onSelectAll = { picked = sessions.map { it.id }.toSet() },
                onSelectNone = { picked = emptySet() },
                onDelete = {
                    remove(picked, null, onDelete)
                    picked = emptySet()
                },
            )
        }
    }
}

/** Drops the ids going away from [picked] before asking the store, so nothing deletes twice. */
private fun remove(picked: Set<UUID>, one: UUID?, onDelete: (List<UUID>) -> Unit) {
    val ids = if (one == null) picked.toList() else (picked + one).toList()
    onDelete(ids)
}

/**
 * The drawer's own controls, because it has no navigation bar of its own -- the same four the iOS
 * header has, in the same order, with the same accessibility names.
 */
@Composable
private fun header(
    selecting: Boolean,
    onStart: () -> Unit,
    onToggleSelecting: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalThemeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Chats",
            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.lisuText),
        )
        Spacer(modifier = Modifier.weight(1f))
        // iOS drew `square.and.pencil` here. The bundled icon set has no pencil-on-paper glyph that
        // matches it, so the new-chat mark is drawn instead; the label is the iOS one either way.
        Box(
            modifier = Modifier
                .size(28.dp)
                .semantics { contentDescription = "New chat" }
                .clickable(onClickLabel = "New chat") { onStart() },
            contentAlignment = Alignment.Center,
        ) {
            NewChatMark(size = 22.dp, tint = colors.accent)
        }
        HeaderButton(
            icon = Icons.Filled.CheckCircle,
            label = if (selecting) "Finish selecting" else "Select chats",
            tint = if (selecting) colors.accent else colors.caption,
            onClick = onToggleSelecting,
        )
        HeaderButton(
            icon = Icons.Filled.Close,
            label = "Close the chats drawer",
            tint = colors.caption,
            onClick = onClose,
        )
    }
}

@Composable
private fun HeaderButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .semantics { contentDescription = label }
            .clickable(onClickLabel = label) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/**
 * A sheet of paper with a pencil across it, drawn rather than taken from the icon set: Android's
 * bundled set has nothing that reads as iOS's `square.and.pencil`.
 */
@Composable
internal fun NewChatMark(size: Dp, tint: Color) {
    androidx.compose.foundation.Canvas(modifier = Modifier.size(size)) {
        val w = size.toPx()
        val stroke = w * 0.08f
        val outline = tint.copy(alpha = 0.9f)
        // The page, with the top-right corner folded.
        drawPath(
            path = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.18f, w * 0.10f)
                lineTo(w * 0.62f, w * 0.10f)
                lineTo(w * 0.86f, w * 0.34f)
                lineTo(w * 0.86f, w * 0.90f)
                lineTo(w * 0.18f, w * 0.90f)
                close()
            },
            color = outline,
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke),
        )
        drawLine(outline, Offset(w * 0.62f, w * 0.10f), Offset(w * 0.62f, w * 0.34f), stroke)
        drawLine(outline, Offset(w * 0.62f, w * 0.34f), Offset(w * 0.86f, w * 0.34f), stroke)
        // The pencil, lying diagonally across the page.
        drawLine(tint, Offset(w * 0.30f, w * 0.66f), Offset(w * 0.74f, w * 0.42f), stroke * 1.4f)
    }
}

@Composable
private fun row(
    session: ChatSession,
    selecting: Boolean,
    picked: Boolean,
    selected: Boolean,
    onToggle: () -> Unit,
    onPick: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalThemeColors.current
    val background = if (selected) colors.accent.copy(alpha = 0.16f) else Color.Transparent

    if (selecting) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (picked) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = null,
                tint = if (picked) colors.accent else colors.caption,
                modifier = Modifier.size(20.dp),
            )
            rowText(session, colors)
        }
    } else {
        SwipeToDeleteRow(onDelete = onDelete) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(background)
                    .clickable { onPick() }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                rowText(session, colors)
            }
        }
    }
}

/** One row's words: the title, then the history line under it. */
@Composable
private fun rowText(session: ChatSession, colors: ThemeColors) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = session.title,
            style = TextStyle(fontSize = 17.sp, color = colors.lisuText),
            maxLines = 2,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${session.messages.size} messages",
                style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = colors.caption),
            )
            session.messages.lastOrNull { it.role == ChatRole.LISU && !it.pending }?.stats?.let { stats ->
                Text(text = "·", style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = colors.caption))
                Text(text = stats.timeLabel, style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = colors.caption))
            }
            Text(text = "·", style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = colors.caption))
            Text(text = clockOf(session), style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = colors.caption))
        }
    }
}

/**
 * The chat's time, which iOS set with `format: .dateTime.hour().minute()`: the locale's own short
 * clock -- "3:41 PM" in en-US, "15:41" where the locale runs 24-hour -- in the device's zone.
 */
private fun clockOf(session: ChatSession): String =
    DateFormat.getTimeInstance(DateFormat.SHORT, Locale.getDefault()).format(Date.from(session.updatedAt))

/** The bar that appears in Select mode. Same four controls, same disabled states, same words. */
@Composable
private fun selectionBar(
    sessions: List<ChatSession>,
    picked: Set<UUID>,
    onSelectAll: () -> Unit,
    onSelectNone: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalThemeColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.panel)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        BarButton("Select All", enabled = sessions.isNotEmpty(), onClick = onSelectAll)
        BarButton("Select None", enabled = picked.isNotEmpty(), onClick = onSelectNone)
        Spacer(modifier = Modifier.weight(1f))
        BarButton("Delete ${picked.size}", enabled = picked.isNotEmpty(), danger = true, onClick = onDelete)
    }
}

@Composable
private fun BarButton(label: String, enabled: Boolean, danger: Boolean = false, onClick: () -> Unit) {
    val colors = LocalThemeColors.current
    val tint = when {
        !enabled -> colors.caption.copy(alpha = 0.5f)
        danger -> Color(0xFFFF453A)
        else -> colors.accent
    }
    Text(
        text = label,
        modifier = Modifier
            .then(if (enabled) Modifier.clickable(onClickLabel = label) { onClick() } else Modifier)
            .padding(vertical = 4.dp),
        style = TextStyle(fontSize = 17.sp, color = tint),
    )
}

/**
 * A row that slides out of the way to show a Delete behind it -- the iOS swipe action, drawn here
 * rather than borrowed so the threshold and the label are this app's own. Dragging past the
 * threshold deletes; letting go short of it springs back.
 */
@Composable
private fun SwipeToDeleteRow(onDelete: () -> Unit, content: @Composable () -> Unit) {
    val colors = LocalThemeColors.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reveal = with(density) { 88.dp.toPx() }
    val threshold = with(density) { 72.dp.toPx() }
    val shift = remember { Animatable(0f) }
    val offsetDp: Dp = with(density) { shift.value.toDp() }

    Box(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "Delete",
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            style = TextStyle(fontSize = BubbleViewSpec.captionSize, color = Color(0xFFFF453A)),
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset(x = offsetDp)
                .background(colors.background)
                .pointerInput(reveal) {
                    var dragged = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragged = 0f },
                        onDragEnd = {
                            if (dragged <= -threshold) {
                                scope.launch { shift.snapTo(0f) }
                                onDelete()
                            } else {
                                scope.launch { shift.animateTo(0f) }
                            }
                        },
                        onHorizontalDrag = { _, delta ->
                            dragged += delta
                            scope.launch { shift.snapTo(dragged.coerceIn(-reveal, 0f)) }
                        },
                    )
                },
        ) {
            content()
        }
    }
}
