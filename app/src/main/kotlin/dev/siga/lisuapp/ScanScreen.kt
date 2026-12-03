package dev.siga.lisuapp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.siga.lisukit.Graphemes
import dev.siga.lisukit.Scan
import dev.siga.lisukit.ScanReading
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * The page scanner: a camera that fills the screen, one shutter, the photo library, and nothing
 * else. Ported from `ScanView` in `ios/LisuApp/Sources/ScanView.swift`.
 *
 * What the screen is for is the part that must not drift: you point the phone at a page, it reads
 * the text on the phone, and the text goes straight into the chat. There is no editing step and no
 * Translate button here -- as soon as a page has been read the text is handed to [onText] and the
 * screen closes itself, exactly like iOS's `.onChange(of: work.draft)`.
 *
 * Three things on this screen are the camera's answer rather than the screen's wish, and that is
 * the whole design: the zoom shown is what the camera kept ([PageCamera.zoom]), the focus note says
 * what the camera did with the tap or why it refused, and a shutter that produced nothing says so
 * instead of leaving the caption unchanged.
 *
 * The contract the rest of the app uses is this signature; nothing else here is public.
 */
@Composable
fun ScanScreen(
    onText: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = LocalThemeColors.current
    val work = remember(context) { ScanWork(context) }

    // iOS: `.onAppear { work.camera.start() }`, `.onDisappear { work.camera.stop() }`.
    DisposableEffect(work) {
        onDispose { work.close() }
    }

    // Where the camera was just told to look, so a tap is not something you have to trust. It
    // stays for 1.4 seconds and then goes away on its own.
    var focusRing by remember { mutableStateOf<Offset?>(null) }
    LaunchedEffect(focusRing) {
        if (focusRing != null) {
            delay(1400)
            focusRing = null
        }
    }

    // As soon as a page has been read, send it to the chat and close the camera screen itself.
    var handedOff by remember { mutableStateOf(false) }
    LaunchedEffect(work.draft, work.reading) {
        if (!handedOff && work.draft.isNotEmpty() && !work.reading) {
            handedOff = true
            onText(work.text)
            onDismiss()
        }
    }

    // Android asks for permission through the activity, so the request lives here and the result is
    // handed back to the camera, which is the only place that knows what a refusal means.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        work.camera.permissionResult(granted)
        if (granted) work.camera.start(lifecycleOwner)
    }
    LaunchedEffect(Unit) {
        val activity = context as? Activity
        when (work.camera.currentPermission(activity)) {
            PageCamera.Permission.GRANTED -> work.camera.start(lifecycleOwner)
            // Never asked yet: ask now. This is the job iOS's `start()` did by calling
            // `requestAccess`, and the only reason it is the screen's job here.
            PageCamera.Permission.UNKNOWN -> permissionLauncher.launch(Manifest.permission.CAMERA)
            // Already refused: starting reports the refusal, and the overlay says how to undo it.
            // Asking again would only produce a second refusal.
            PageCamera.Permission.DENIED -> work.camera.start(lifecycleOwner)
        }
    }

    // Someone who granted the camera from Settings and came back should not have to reopen the
    // screen. iOS re-ran `start()` on every appear for the same reason.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME &&
                work.camera.permission != PageCamera.Permission.GRANTED &&
                work.camera.currentPermission(context as? Activity) == PageCamera.Permission.GRANTED
            ) {
                work.camera.start(lifecycleOwner)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) work.load(uri)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        // The camera view is always there. When the camera is not running it shows black and the
        // reason is written over it -- replacing the viewfinder with a panel is how a permission
        // state that changed late could hide a working camera.
        AndroidView(
            factory = { work.camera.previewView },
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { at ->
                        val frame = this.size
                        if (frame.width <= 0 || frame.height <= 0) return@detectTapGestures
                        // The point is sent as a fraction of the viewfinder, which is what the
                        // camera asks for.
                        work.camera.focus(at.x / frame.width, at.y / frame.height)
                        focusRing = at
                    }
                }
                .pointerInput(Unit) {
                    // Pinch to zoom, starting from whatever zoom the page was already at, and the
                    // camera decides the ceiling.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        work.camera.beginPinch()
                        var current = work.camera.pinchFrom ?: work.camera.zoom
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.size >= 2) {
                                current *= event.calculateZoom()
                                work.camera.requestZoom(current)
                                event.changes.forEach { it.consume() }
                            }
                            if (event.changes.all { it.changedToUp() }) break
                        }
                        work.camera.endPinch()
                    }
                },
        )

        if (work.camera.permission != PageCamera.Permission.GRANTED || !work.camera.running) {
            Box(
                modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        work.camera.headline,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        work.camera.detail,
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Four corner brackets: a hint about where to hold the page, not a window that covers the
        // page up. Only while there is a page to hold -- brackets drawn over a permission message
        // are a hint about a camera you cannot see.
        if (work.camera.permission == PageCamera.Permission.GRANTED && work.camera.running) {
            PageGuide(
                Modifier
                    .fillMaxSize()
                    // iOS puts these brackets inside the safe area; without the inset they sit on
                    // the status bar and on the controls below.
                    .safeDrawingPadding()
                    .padding(horizontal = 34.dp, vertical = 26.dp),
                color = Color.White.copy(alpha = 0.85f),
            )
        }

        focusRing?.let { at ->
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = 27.dp.toPx()
                val stroke = 2.dp.toPx()
                drawCircle(Color.Black.copy(alpha = 0.2f), radius = radius, center = at)
                // `strokeBorder` on iOS draws inside the circle; `drawCircle` strokes the path
                // itself, so the radius comes in by half a line.
                drawCircle(Color.White, radius = radius - stroke / 2f, center = at, style = Stroke(width = stroke))
            }
        }

        // The caption, the reading indicator, and only the two controls. Everything above them is
        // the camera. This column has no pointer input of its own, so a tap on the empty part of it
        // still reaches the viewfinder and focuses it.
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))

            if (work.reading) {
                Row(
                    modifier = Modifier
                        .padding(bottom = 10.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Reading the page…",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // The one sentence that says what happened: how much was read, whether the page had to
            // be turned, and that the reading is not final. On iOS this lived in a layout that the
            // shipped screen never drew, so the text existed without ever being seen; here it is
            // shown, because a sideways page is the one case a reviewer cannot check without it.
            Text(
                work.status,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                color = Color.White,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Button(
                    onClick = { work.camera.capture() },
                    enabled = work.camera.running && !work.reading,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = Color.White,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Take photo", textAlign = TextAlign.Center, maxLines = 2)
                }
                // Never blocked by the camera's state: a page already in the library still needs
                // reading, and that is the one path that works without the camera.
                OutlinedButton(
                    onClick = {
                        photoLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    enabled = !work.reading,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) {
                    Text("Photo library", textAlign = TextAlign.Center, maxLines = 2)
                }
            }
        }
    }
}

/**
 * The state of one scan, in one place: what was read, whether it is still being read, and what the
 * page became. The camera and the picker both hand their image to this, so a photographed page and
 * a picked page cannot be treated differently.
 *
 * Recognition has its own thread so it never waits behind a translation or the other way round:
 * reading a page and generating Lisu are both slow and neither should stall the other. Everything
 * published is set on the main thread, because Compose reads it while recomposing.
 */
private class ScanWork(context: Context) {

    val camera = PageCamera(context)

    private val appContext = context.applicationContext
    private val scanner = PageScanner(appContext)
    private val scanExecutor = Executors.newSingleThreadExecutor { Thread(it, "dev.siga.lisu.scan") }
    private val scanDispatcher = scanExecutor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Words the recognizer could not honour, appended to a success line only when there are any. */
    private val languageNote: String? = scanner.languageSupport().note()

    var reading by mutableStateOf(false)
    var status by mutableStateOf(
        "Fill the frame with a page of English, hold it steady, and press Read page."
    )
    var draft by mutableStateOf("")
    var paragraphs by mutableStateOf<List<String>>(emptyList())
    var rotation by mutableStateOf<Scan.Rotation?>(null)

    /** One paragraph, as written in the box: what the chat gets, trimmed of the surrounding space. */
    val text: String get() = draft.trim()

    init {
        // The camera publishes its own state and hands its photographs here. A camera that
        // captured nothing has to say so out loud rather than leave the screen unchanged.
        camera.onPhoto = { bitmap -> read(bitmap, "camera") }
        camera.onPhotoFailed = { reason ->
            reading = false
            status = "The camera took no picture ($reason). Try again."
        }
    }

    fun read(bitmap: Bitmap, source: String) {
        reading = true
        status = "Reading…"
        scope.launch {
            val outcome = runCatching { withContext(scanDispatcher) { scanner.read(bitmap) } }
            reading = false
            outcome.fold(
                onSuccess = { result ->
                    paragraphs = result.paragraphs
                    draft = result.paragraphs.joinToString("\n\n")
                    rotation = result.rotation
                    status = successStatus(result, source)
                },
                onFailure = { error ->
                    draft = ""
                    status =
                        "Nothing could be read from that $source (${error.message}). " +
                        "Hold the page flat, fill the frame, and try again."
                },
            )
            bitmap.recycle()
        }
    }

    /** A page from the library goes down the same path as one just photographed. */
    fun load(uri: Uri) {
        reading = true
        status = "Loading that photo…"
        scope.launch {
            val bitmap = withContext(scanDispatcher) {
                try {
                    appContext.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                } catch (exception: Exception) {
                    null
                }
            }
            if (bitmap == null) {
                reading = false
                status = "That item could not be opened as a photo."
            } else {
                read(bitmap, "photo from your library")
            }
        }
    }

    fun close() {
        scope.cancel()
        camera.onPhoto = null
        camera.onPhotoFailed = null
        camera.stop()
        scanner.close()
        camera.close()
        scanExecutor.shutdown()
    }

    private fun successStatus(result: ScanReading, source: String): String {
        val count = result.paragraphs.size
        val characters = result.paragraphs.sumOf { Graphemes.count(it) }
        // A page that had to be turned is not known-good: geometry cannot say which end of a
        // sideways page was the top, so the order of its paragraphs is stated as a guess and the
        // reviewer is the one who can check it.
        val turned = if (result.rotation == Scan.Rotation.UP) {
            ""
        } else {
            " It had to read the page ${result.rotation.label}, so check the order of the paragraphs. "
        }
        val note = languageNote?.let { " $it" } ?: ""
        return "Read $count paragraph" +
            (if (count == 1) "" else "s") +
            " and $characters characters from that $source." +
            turned + "Fix anything it misread, then translate." + note
    }
}

/**
 * Four corner brackets, drawn as three-sided corners so the middle stays clear. Same geometry as
 * iOS's `PageGuide`: an arm a sixth of the shorter side, a two-point line, and the padding the
 * screen gives it so the brackets sit inside the frame rather than on its edge.
 *
 * iOS drew it with the default foreground colour, which is dark on a light theme -- nearly
 * invisible over a page. White at 85% is the judgement call, chosen to match the focus ring, which
 * iOS did draw in white.
 */
@Composable
private fun PageGuide(modifier: Modifier, color: Color, strokeWidth: Dp = 2.dp) {
    Canvas(modifier = modifier) {
        val edge = min(size.width, size.height) * 0.16f
        val left = 0f
        val top = 0f
        val right = size.width
        val bottom = size.height
        val path = Path()
        // Top left, top right, bottom right, bottom left -- each a subpath of two segments.
        path.moveTo(left, top + edge); path.lineTo(left, top); path.lineTo(left + edge, top)
        path.moveTo(right - edge, top); path.lineTo(right, top); path.lineTo(right, top + edge)
        path.moveTo(right, bottom - edge); path.lineTo(right, bottom); path.lineTo(right - edge, bottom)
        path.moveTo(left + edge, bottom); path.lineTo(left, bottom); path.lineTo(left, bottom - edge)
        drawPath(path, color, style = Stroke(width = strokeWidth.toPx()))
    }
}
