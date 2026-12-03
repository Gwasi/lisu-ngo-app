package dev.siga.lisuapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.AppTheme
import dev.siga.lisukit.ChatStore
import dev.siga.lisukit.ContributorName
import dev.siga.lisukit.KeyValueStorage

/**
 * Settings: the theme, what the model on this phone is, what the chats cost to keep, the name a
 * correction is signed with, and who wrote it.
 *
 * Everything here is a fact the app already has. Nothing is a knob: the search settings are shown
 * and not editable, because the numbers are what the parity tests were run with and a slider that
 * could move them would make every recorded expectation a lie.
 *
 * The theme is the one control that changes the whole app at once, and it is remembered -- iOS
 * wrote it to `UserDefaults` under `AppTheme.storageKey`, and this writes the same key through
 * [AppStorage], so the two are one value and not two that can disagree.
 */
@Composable
fun SettingsView(
    runtime: ChatRuntime,
    onThemeChange: (AppTheme) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalThemeColors.current
    val theme = LocalAppTheme.current
    val context = LocalContext.current
    val storage: KeyValueStorage = remember { AppStorage.keyValue(context) }
    val revision = runtime.revision

    val sessions = remember(revision) { runtime.store.sessions.toList() }
    var confirmDelete by remember { mutableStateOf(false) }
    var name by remember(revision) { mutableStateOf(AppStorage.contributorName(storage)) }

    Column(modifier = modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Settings",
                style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = colors.lisuText),
            )
            Spacer(modifier = Modifier.weight(1f))
            TextButton(onClick = onDone) { Text("Done", color = colors.accent) }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            section("Appearance") {
                themePicker(theme, onThemeChange)
                footnote(
                    "Classic keeps the phone's own light or dark colours. Book style changes the " +
                        "letterforms to a serif as well as the colours. The choice is remembered between launches.",
                )
            }

            section("Model") {
                if (runtime.ready) {
                    labeled("Build", runtime.modelName)
                    labeled("Weights on disk", runtime.megabytesLabel)
                    labeled("Loaded in", runtime.loadSecondsLabel)
                    labeled("Compute device", runtime.deviceName)
                    labeled("Precision", runtime.precision)
                } else {
                    Text(
                        text = if (runtime.modelError.isEmpty()) "Not loaded yet." else runtime.modelError,
                        style = TextStyle(
                            fontSize = 17.sp,
                            color = if (runtime.modelError.isEmpty()) colors.caption else Color(0xFFFF453A),
                        ),
                    )
                }
                labeled("Search", "beam 4, 900 tokens, no-repeat 12, penalty 1.00")
                footnote("Generation is on this device. Nothing is sent anywhere.")
            }

            section("Chats") {
                labeled("Chats", sessions.size.toString())
                labeled("Messages", runtime.store.totalMessages.toString())
                labeled("Kept per chat", "newest ${ChatStore.maxMessagesPerSession}")
                labeled("History line", runtime.store.historyLine)
                DangerButton(
                    label = "Delete all chats",
                    enabled = sessions.isNotEmpty(),
                    onClick = { confirmDelete = true },
                )
            }

            section("Corrections") {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        // iOS bound this field to `@AppStorage("contributorName")`, so every
                        // keystroke lands in storage. [ContributorName.store] trims and removes
                        // instead, and that is the correction sheet's step, not this field's.
                        storage.putString(ContributorName.storageKey, it)
                    },
                    label = { Text("Name sent with a correction", color = colors.caption) },
                    textStyle = TextStyle(fontSize = 17.sp, color = colors.lisuText),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                footnote(
                    if (name.isEmpty()) {
                        "No name is saved on this phone yet. Send one correction and it asks for a " +
                            "name, then fills that name in for every one after."
                    } else {
                        "Every correction from this phone is sent with this name. Edit it here to " +
                            "change what the editors see."
                    },
                )
                DangerButton(
                    label = "Forget the saved name",
                    enabled = name.isNotEmpty(),
                    onClick = {
                        storage.putString(ContributorName.storageKey, "")
                        name = ""
                        runtime.bump()
                    },
                )
            }

            section("About") {
                Text(text = "Developer: Gwa Si", style = TextStyle(fontSize = 17.sp, color = colors.lisuText))
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete every chat on this phone?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmDelete = false
                        runtime.store.deleteAll()
                        runtime.bump()
                    },
                ) { Text("Delete all chats", color = Color(0xFFFF453A)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel", color = colors.accent) } },
        )
    }
}

@Composable
private fun section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val colors = LocalThemeColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = TextStyle(fontSize = BubbleViewSpec.captionSize, fontWeight = FontWeight.SemiBold, color = colors.caption),
        )
        content()
    }
}

private typealias ColumnScope = androidx.compose.foundation.layout.ColumnScope

/** The small grey paragraph under a control, which is where iOS put the explaining. */
@Composable
private fun footnote(text: String) {
    val colors = LocalThemeColors.current
    Text(text = text, style = TextStyle(fontSize = BubbleViewSpec.footnoteSize, color = colors.caption))
}

/** A label and its value, the iOS `LabeledContent`. */
@Composable
private fun labeled(label: String, value: String) {
    val colors = LocalThemeColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(text = label, style = TextStyle(fontSize = 17.sp, color = colors.lisuText))
        Spacer(modifier = Modifier.weight(1f))
        Text(text = value, style = TextStyle(fontSize = 17.sp, color = colors.caption))
    }
}

/**
 * The five themes. Each row carries the three colours that theme puts in a chat, so the choice is
 * made on the colours rather than on the name -- iOS drew the same three dots for the same reason.
 */
@Composable
private fun themePicker(theme: AppTheme, onThemeChange: (AppTheme) -> Unit) {
    val colors = LocalThemeColors.current
    val systemDark = isSystemInDarkTheme()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AppTheme.allCases.forEach { option ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onThemeChange(option) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                swatch(option, systemDark)
                Text(
                    text = option.label,
                    style = TextStyle(
                        fontSize = 17.sp,
                        // Book style is the one theme that changes letterforms, so the row that
                        // offers it is set in a serif -- iOS's picker did the same.
                        fontFamily = BubbleViewSpec.chatTextStyle(option).fontFamily,
                        color = colors.lisuText,
                    ),
                )
                Spacer(modifier = Modifier.weight(1f))
                if (option == theme) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = colors.accent, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Three dots: your bubble, the answer's bubble, the accent. The theme, in the only terms that matter. */
@Composable
private fun swatch(option: AppTheme, systemDark: Boolean) {
    // Resolved rather than read off the palette, because Classic has no palette of its own: its
    // dots are the phone's own colours, which is exactly what choosing it does.
    val preview = option.colors(systemDark)
    Box(
        modifier = Modifier
            .background(preview.background, RoundedCornerShape(6.dp))
            .border(1.dp, preview.panelStroke.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .padding(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            listOf(preview.yourBubble, preview.lisuBubble, preview.accent).forEach { color ->
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .background(color, CircleShape),
                )
            }
        }
    }
}


@Composable
private fun DangerButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    val colors = LocalThemeColors.current
    Text(
        text = label,
        modifier = Modifier
            .then(if (enabled) Modifier.clickable(onClickLabel = label) { onClick() } else Modifier)
            .padding(vertical = 8.dp),
        style = TextStyle(
            fontSize = 17.sp,
            color = if (enabled) Color(0xFFFF453A) else colors.caption.copy(alpha = 0.5f),
        ),
    )
}

