package dev.siga.lisuapp

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.siga.lisukit.ChatMessage
import dev.siga.lisukit.ChatRole
import dev.siga.lisukit.ChatSession
import dev.siga.lisukit.ChatStore
import dev.siga.lisukit.ConfidenceVerdict
import dev.siga.lisukit.DecodeConfidence
import dev.siga.lisukit.DecodeOptions
import dev.siga.lisukit.Numbers
import dev.siga.lisukit.NewWordsMatch
import dev.siga.lisukit.Scan
import dev.siga.lisukit.ThresholdFile
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Everything the chat screen needs that is not a widget: the store, the model, and the one
 * question-then-answer step.
 *
 * iOS kept these in `Translator`, an `ObservableObject` that owned the store, the model, and a
 * serial queue, and published them so the whole UI redrew on any change. Android has no publish
 * to lean on, so a single [revision] counter stands in for it: every store change bumps it, and the
 * screens read through it. The one rule that keeps the port honest is the same one iOS states in a
 * comment -- one paragraph in, one answer out, and the work is never allowed to run twice at once,
 * because two generations writing into the same session produce a transcript nobody can read.
 */
class ChatRuntime(
    private val context: Context,
    val store: ChatStore,
    private val holder: ModelHolder,
    private val scope: CoroutineScope,
) {

    /** The shipped model's own description, as `model-manifest.json` recorded it. */
    val manifest: ModelManifest? = runCatching { ModelAssets.manifest(context) }.getOrNull()

    /** The validated confidence threshold that ships beside the graphs, or null when there is none. */
    private val confidenceThreshold: ThresholdFile? = ModelAssets.confidenceThreshold(context)

    /**
     * Whether the threshold was validated on the checkpoint this build serves: the same
     * checkpoint path and the same first sixteen hex digits of its sha256, both from
     * `model-manifest.json`. A threshold for a different model is exactly the silent lie the
     * badge exists to prevent, so a mismatch refuses it and the app draws nothing.
     */
    private val identityMatches: Boolean = run {
        val threshold = confidenceThreshold
        val shipped = manifest
        threshold != null && shipped != null &&
            threshold.checkpoint == shipped.checkpoint &&
            threshold.checkpointSha25616 == shipped.checkpointSha256.take(16)
    }

    var busy by mutableStateOf(false)
        internal set

    var ready by mutableStateOf(false)
        internal set

    var modelError by mutableStateOf("")
        internal set

    /** Seconds from the start of the load to the graphs being open, or null before it finished. */
    var loadSeconds by mutableStateOf<Double?>(null)
        internal set

    /** Stands in for iOS's `objectWillChange`; every screen reads through it. */
    var revision by mutableStateOf(0)
        private set

    fun bump() {
        revision += 1
    }

    /** The `.task { translator.load() }` of the iOS shell: copy the graphs, open them, say so. */
    suspend fun load() {
        val started = System.nanoTime()
        try {
            holder.runner()
            loadSeconds = (System.nanoTime() - started) / 1_000_000_000.0
            ready = true
            modelError = ""
        } catch (error: Throwable) {
            ready = false
            modelError = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
        }
        bump()
    }

    /**
     * One paragraph in, one answer out.
     *
     * The question goes in as the reviewer wrote it, with the numbers left alone -- "Psalm 23:1"
     * stays "Psalm 23:1". What the model is handed is [Numbers.inWords]' rewrite of it, because
     * the training data wrote every numeral out as words and the graph reads digits as a pile of
     * bytes. The answer is the words put back into digits; a number it invented is kept as words,
     * and a number that was asked for and did not come back is said so under the bubble.
     */
    fun sendParagraph(text: String, sessionId: UUID, pins: Boolean = true) {
        if (busy) return
        val body = Numbers.inWords(text).text
        val question = ChatMessage(role = ChatRole.YOU, text = body)
        val answer = ChatMessage(role = ChatRole.LISU, text = "", pending = true)
        store.append(question, sessionId)
        store.append(answer, sessionId)
        busy = true
        bump()
        scope.launch {
            try {
                val runner = holder.runner()
                ready = true
                modelError = ""
                generateParagraph(body, sessionId, answer.id, Translator(runner), pins)
            } catch (error: Throwable) {
                val why = error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
                modelError = why
                // A bubble that says "ExceptionInInitializerError" is useless to whoever has to
                // fix it, and the UI cannot carry a stack trace.
                android.util.Log.e("lisu", "generation failed: $why", error)
                store.replace(
                    ChatMessage(
                        id = answer.id,
                        role = ChatRole.LISU,
                        text = "The model is not loaded, so nothing was generated. $why",
                    ),
                    sessionId,
                )
            } finally {
                busy = false
                bump()
            }
        }
    }

    /**
     * The per-fragment loop iOS ran inside `generateParagraph`: cut the paragraph into blocks,
     * each block into fragments, each fragment into pieces the graph can hold, translate one at a
     * time, and rewrite the bubble after every piece so a long verse shows up as it is written.
     */
    private suspend fun generateParagraph(
        body: String,
        sessionId: UUID,
        answerId: UUID,
        translator: Translator,
        pins: Boolean,
    ) {
        val options = DecodeOptions()
        val blocks = Scan.blocks(body)
        val done = ArrayList<String>()
        // One measurement per model call; the badge reads the answer as a whole.
        val confidences = ArrayList<DecodeConfidence>()

        fun stats(seconds: Double, input: Int, output: Int, warning: String? = null): ChatMessage {
            val stats = dev.siga.lisukit.ChatStats(
                beam = options.beam,
                inputTokens = input,
                outputTokens = output,
                seconds = seconds,
            )
            stats.warning = warning
            return ChatMessage(id = answerId, role = ChatRole.LISU, text = "", stats = stats, pending = true)
        }

        var totalInput = 0
        var totalOutput = 0
        var totalSeconds = 0.0

        for (block in blocks) {
            val pieces = ArrayList<String>()
            // A reviewer sentence -- "Match: english = lisu" -- is already one thing the matcher
            // reads whole, so it is never split into sentence fragments.
            val fragments =
                if (NewWordsMatch.isReviewerSentence(block.text)) listOf(block.text)
                else Numbers.fragments(block.text)

            for (fragment in fragments) {
                // A fragment that is only a number is not a sentence to translate: it is a number,
                // and it goes into the answer as it stood.
                if (Numbers.isNumber(fragment)) {
                    pieces.add(trimSwiftSpaces(fragment))
                    continue
                }
                for (piece in Scan.chunks(fragment, Scan.pieceLimit)) {
                    if (trimSwiftSpaces(piece).isEmpty()) continue
                    val started = System.nanoTime()
                    // One call per piece, through [Translator]: it owns the pinned glosses, the
                    // question the model is really put, and the one-at-a-time lock that keeps two
                    // beam searches off the phone at once -- all of which iOS keeps in Translator.
                    val measured = translator.translate(piece, options, pins)
                    totalInput += measured.inputTokens
                    totalOutput += measured.outputTokens
                    totalSeconds += (System.nanoTime() - started) / 1_000_000_000.0
                    confidences += measured.confidence
                    pieces.add(measured.text)
                    store.replace(
                        stats(totalSeconds, totalInput, totalOutput).let {
                            it.copy(text = liveText(done, block.label, pieces))
                        },
                        sessionId,
                    )
                    bump()
                }
            }

            done.add((block.label + " " + pieces.joinToString(" ")).trim())
            store.replace(
                stats(totalSeconds, totalInput, totalOutput).let { it.copy(text = done.joinToString("\n\n")) },
                sessionId,
            )
            bump()
        }

        val answer = done.joinToString("\n\n")
        val finalStats = dev.siga.lisukit.ChatStats(
            beam = options.beam,
            inputTokens = totalInput,
            outputTokens = totalOutput,
            seconds = totalSeconds,
        )
        finalStats.warning = numberWarning(body, answer)
        // The badge is decided once, here, against the answer as a whole: the same combination
        // `translate_confident` applies to a paragraph's pieces, and the length the calibration
        // band was measured on -- characters, counted the way Python's `len` counts them.
        val confidence = DecodeConfidence.combine(confidences)
        val verdict = ConfidenceVerdict.verdict(
            logpMean = confidence.logpMean,
            logpP10 = confidence.logpP10,
            logpMin = confidence.logpMin,
            lisuLength = answer.codePointCount(0, answer.length),
            threshold = confidenceThreshold,
            identityMatches = identityMatches,
        )
        store.replace(
            ChatMessage(
                id = answerId,
                role = ChatRole.LISU,
                text = answer,
                stats = finalStats,
                pending = false,
            ).also { it.confidence = verdict },
            sessionId,
        )
    }

    /** Blocks already finished, then the block in progress, with its label back in front. */
    private fun liveText(done: List<String>, label: String, pieces: List<String>): String {
        val current = (label + " " + pieces.joinToString(" ")).trim()
        return if (done.isEmpty()) current else done.joinToString("\n\n") + "\n\n" + current
    }

    /**
     * Did every number in the English arrive as a number in the Lisu?
     *
     * A question mark in place of a numeral is how a failed one looks, and it is easy to read past.
     * The warning names them; it never rewrites the answer. The comparison is in order, because a
     * verse that arrived with its numbers in the wrong order is a different mistake, and one this
     * check cannot make.
     */
    private fun numberWarning(asked: String, answer: String): String? {
        val expected = digitRuns(asked)
        if (expected.isEmpty()) return null
        val written = digitRuns(answer)
        val missing = ArrayList<Int>()
        var index = 0
        for (value in expected) {
            if (index < written.size && written[index] == value) {
                index += 1
            } else {
                missing.add(value)
            }
        }
        if (missing.isEmpty()) return null
        return if (missing.size == 1) {
            "Check the number: ${missing.first()} did not come through as a numeral."
        } else {
            "Check the numbers: ${missing.joinToString(", ")} did not come through as numerals."
        }
    }

    private fun digitRuns(text: String): List<Int> =
        Regex("[0-9]+").findAll(text).map { run -> run.value.toIntOrNull() ?: 0 }.toList()

    /** The build's name as the manifest spells it, iOS's `modelName` for the Settings row. */
    val modelName: String get() = manifest?.checkpoint ?: "not shipped"

    /** MB on disk, summed over the files the manifest lists. */
    val modelMegabytes: Double
        get() = (manifest?.files?.sumOf { it.bytes } ?: 0L) / 1_048_576.0

    /** The phone the graphs are running on. iOS reported the MLX device; here it is always the CPU. */
    val deviceName: String get() = android.os.Build.MODEL ?: "cpu"

    /**
     * The graphs' precision. iOS writes "float16, dense", a fact about its MLX weights; here it is
     * read from the manifest, because this build's graphs are whatever `export_onnx_android.py`
     * last wrote and a row that repeats iOS's number could be a lie about this artifact. The
     * manifest's own spelling is widened to the words iOS uses -- `fp16` reads as "float16" -- so
     * the row says the same thing in the same words when the shipped graphs really are fp16.
     */
    val precision: String
        get() {
            val quantization = AppStorage.quantization(context) ?: "unknown"
            val named = when (quantization) {
                "none", "fp32", "float32" -> "float32"
                "fp16", "float16" -> "float16"
                "bf16", "bfloat16" -> "bfloat16"
                "int8", "q8" -> "int8"
                else -> quantization
            }
            return "$named, dense"
        }

    /** "1.24 s", iOS's `String(format: "%.2f s", modelLoadSeconds)`. */
    val loadSecondsLabel: String
        get() = String.format(Locale.ROOT, "%.2f s", loadSeconds ?: 0.0)

    /** "412 MB", iOS's `String(format: "%.0f MB", modelMegabytes)`. */
    val megabytesLabel: String get() = String.format(Locale.ROOT, "%.0f MB", modelMegabytes)
}

/**
 * The shell. The chat is the screen and the chats drawer slides over it, which is the whole
 * argument iOS makes in its own comment: a sidebar that replaces the screen leaves you with an
 * empty page once the last chat is deleted.
 *
 * Four toolbar controls, same order, same names: Chats, New chat, Read a page, Settings. There is
 * always a chat open -- [guardChat] makes one if the store is empty, and moves to the newest when
 * the open one is deleted -- so the composer is never stranded.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    runtime: ChatRuntime,
    onThemeChange: (dev.siga.lisukit.AppTheme) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalThemeColors.current
    var selectedId by remember { mutableStateOf<UUID?>(null) }
    var chatsShown by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showScan by remember { mutableStateOf(false) }
    var showCorrection by remember { mutableStateOf(false) }

    val sessions = remember(runtime.revision) { runtime.store.sessions.toList() }
    val session = sessions.firstOrNull { it.id == selectedId }

    // The model loads on its own, off the UI thread; the chat opens immediately either way.
    LaunchedEffect(Unit) { runtime.load() }

    // `.onChange(of: store.sessions.count) { guardChat() }`, plus the first run of it.
    LaunchedEffect(sessions.size) {
        guardChat(runtime, selectedId) { selectedId = it }
        runtime.bump()
    }

    fun ensureChat(): UUID {
        val current = selectedId
        if (current != null && runtime.store.session(current) != null) return current
        val fresh = runtime.store.sessions.firstOrNull()?.id ?: runtime.store.createSession().id
        selectedId = fresh
        runtime.bump()
        return fresh
    }

    fun startChat(): UUID {
        val fresh = runtime.store.createSession().id
        selectedId = fresh
        chatsShown = false
        runtime.bump()
        return fresh
    }

    fun pick(id: UUID) {
        selectedId = id
        chatsShown = false
    }

    fun remove(ids: List<UUID>) {
        runtime.store.delete(ids)
        if (selectedId != null && ids.contains(selectedId)) {
            selectedId = runtime.store.sessions.firstOrNull()?.id
        }
        runtime.bump()
    }

    Box(modifier = modifier.fillMaxSize().background(colors.background)) {
        Column {
            TopAppBar(
                title = {
                    Text(
                        text = session?.title ?: "English → Lisu",
                        style = TextStyle(fontSize = 17.sp, color = colors.lisuText),
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { chatsShown = true }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.List,
                            contentDescription = "Chats",
                            tint = colors.accent,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { startChat() }) {
                        NewChatMark(size = 22.dp, tint = colors.accent)
                    }
                    IconButton(onClick = { showScan = true }) {
                        Icon(Icons.Filled.PhotoCamera, contentDescription = "Read a page", tint = colors.accent)
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = colors.accent)
                    }
                },
                // iOS tints the whole stack with the theme's accent and sets the window background
                // to the theme's background; the top bar takes the theme's panel body.
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = colors.background,
                    titleContentColor = colors.lisuText,
                    navigationIconContentColor = colors.accent,
                    actionIconContentColor = colors.accent,
                ),
            )
            ChatDetailView(
                runtime = runtime,
                session = session,
                onStart = { startChat() },
                onCorrect = { english, answer ->
                    // The sheet's own contract takes no arguments; the pair goes in right before it
                    // is composed.
                    PendingCorrection.request = CorrectionRequest(english, answer)
                    showCorrection = true
                },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }

        // The drawer. `Color.black.opacity(0.28)` over the chat, tapping it closes, and the panel
        // itself is capped at 360 wide so a tablet does not get a full-screen list.
        AnimatedVisibility(
            visible = chatsShown,
            enter = slideInHorizontally(spring()) { -it },
            exit = slideOutHorizontally(spring()) { -it },
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(onClickLabel = "Close the chats drawer") { chatsShown = false }
                        .background(Color.Black.copy(alpha = 0.28f)),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        // iOS `.background(.regularMaterial)`. Android draws no blur behind a
                        // drawer, so the panel colour is opaque here rather than translucent.
                        .background(colors.panel)
                        .widthIn(max = 360.dp)
                        .fillMaxHeight(),
                ) {
                    SessionsSidebar(
                        sessions = sessions,
                        selectedId = selectedId,
                        onStart = { startChat() },
                        onPick = { pick(it) },
                        onClose = { chatsShown = false },
                        onDelete = { remove(it) },
                    )
                }
            }
        }

        if (showSettings) {
            Sheet {
                SettingsView(
                    runtime = runtime,
                    onThemeChange = onThemeChange,
                    onDone = { showSettings = false },
                )
            }
        }

        if (showScan) {
            Sheet {
                ScanScreen(
                    onText = { text ->
                        showScan = false
                        // One block of English comes back as one paragraph, so the model sees a
                        // sentence with its own shape instead of a line cut at a pixel boundary.
                        runtime.sendParagraph(text, ensureChat())
                    },
                    onDismiss = { showScan = false },
                )
            }
        }

        if (showCorrection) {
            Sheet {
                CorrectionSheet(onDismiss = { showCorrection = false })
            }
        }
    }
}

/** iOS's `.onChange(of: store.sessions.count) { guardChat() }`, and the `.task` call of it. */
private fun guardChat(runtime: ChatRuntime, selectedId: UUID?, onSelect: (UUID) -> Unit) {
    val store = runtime.store
    if (store.sessions.isEmpty()) {
        // A phone with no chats opens on a fresh one, not on an empty list.
        onSelect(store.createSession().id)
    } else if (store.session(selectedId) == null) {
        onSelect(store.sessions.firstOrNull()?.id ?: return)
    }
}

/**
 * A modal that covers the screen, the way iOS's `.sheet` does.
 *
 * iOS's sheet brings its own chrome to close it; these carry a Done button or a dismiss control of
 * their own, so the wrapper only has to sit on top of the chat and be the theme's background.
 */
@Composable
private fun Sheet(content: @Composable () -> Unit) {
    val colors = LocalThemeColors.current
    Box(modifier = Modifier.fillMaxSize().background(colors.background)) {
        content()
    }
}
