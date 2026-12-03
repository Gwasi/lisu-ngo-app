package dev.siga.lisuapp

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import com.google.android.gms.tasks.Tasks
import com.google.common.util.concurrent.ListenableFuture
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.siga.lisukit.Box
import dev.siga.lisukit.RecognizedBlock
import dev.siga.lisukit.Scan
import dev.siga.lisukit.ScanReading
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The camera behind the page scanner: preview, pinch zoom, tap to focus, one shutter.
 *
 * Ported from `PageCamera` in `ios/LisuApp/Sources/ScanView.swift`, on CameraX instead of
 * AVFoundation, and keeping the parts that made the iOS version honest: the camera answers to a
 * request, so the state the screen shows is what the camera *did*, not what was asked for. Zoom is
 * capped by the device's own ceiling rather than by a made-up number, and a focus point is either
 * accepted or reported as refused in the same words either way.
 *
 * All of the published state is written on the main thread, because Compose reads it during
 * recomposition; the work happens on a dedicated camera thread, which is the direct equivalent of
 * the iOS `sessionQueue`. Nothing here runs on the main thread except the state writes.
 *
 * Two things the screen reads but does not set:
 *  - [captureBlocker]: why the shutter would do nothing, so the photo-library button stays alive
 *    and the reason is a string rather than an unexplained dead button.
 *  - [zoomReadback] and [focusReadback]: what the camera actually applied, which is what
 *    [CameraSelfTest] reports.
 */
class PageCamera(private val context: Context) {

    /**
     * Whether the camera may be used. `UNKNOWN` is a real third state, on Android as on iOS: the
     * user has not been asked yet, so the viewfinder says it is opening rather than reporting a
     * refusal nobody caused.
     */
    enum class Permission(val headline: String, val detail: String) {
        UNKNOWN("Opening the camera…", " "),
        GRANTED("", " "),
        DENIED(
            "The camera is not allowed",
            "This page can still read a photograph from your library. To let it use the camera, " +
                "open Settings, find Lisu, and allow the camera.",
        ),
    }

    /**
     * Top of the zoom control on iOS (`ScanView.zoomSliderTop`). The camera reports its own
     * ceiling -- 189x on the device that comment was written on -- and a control that drags to 189
     * is a control nobody can use, so iOS capped the slider at six and kept it out of the layout.
     * Kept here for the same reason: pinch zoom is the control in this layout and it is clamped to
     * the device's ceiling, exactly as iOS clamped it, and this is the number a slider would use.
     */
    companion object {
        const val zoomSliderTop = 6.0

        /** Tag for the one-line log of what the camera asked for and applied. */
        private const val TAG = "lisu.camera"
    }

    // ---- Published state ----

    var permission by mutableStateOf(Permission.UNKNOWN)
        private set
    var running by mutableStateOf(false)
        private set
    var problem by mutableStateOf("")
        private set
    var zoom by mutableStateOf(1.0)
        private set
    var maxZoom by mutableStateOf(1.0)
        private set
    var focusNote by mutableStateOf("")
        private set

    /**
     * Where the current pinch gesture started, kept so a gesture can be scaled from the zoom the
     * page was already at instead of from 1 -- the same `pinchFrom` iOS held. The screen tracks its
     * own start value inside the gesture; this is the readback of it.
     */
    var pinchFrom by mutableStateOf<Double?>(null)
        private set

    /** The viewfinder. The screen renders this; it is not owned by the screen. */
    val previewView: PreviewView = PreviewView(context).apply {
        // COMPATIBLE (a TextureView) because this view lives inside a Compose `AndroidView`, and
        // FIT_CENTER because iOS used `videoGravity = .resizeAspect`: the whole frame is shown,
        // letterboxed, so the page guide drawn on top of it is the page and not a crop of it.
        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        scaleType = PreviewView.ScaleType.FIT_CENTER
    }

    var onPhoto: ((Bitmap) -> Unit)? = null
    var onPhotoFailed: ((String) -> Unit)? = null

    // ---- Session ----

    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { mainHandler.post(it) }
    private val cameraExecutor: Executor = Executors.newSingleThreadExecutor { Thread(it, "dev.siga.lisu.camera") }

    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var configured = false
    private var boundOwner: LifecycleOwner? = null

    /** Why the overlay covers the viewfinder: permission, failure, or a camera that isn't running. */
    val headline: String
        get() = when {
            permission == Permission.DENIED -> "The camera is not allowed"
            running -> ""
            configured -> "Starting the camera…"
            else -> permission.headline
        }

    val detail: String
        get() = when {
            permission == Permission.DENIED -> permission.detail
            running -> ""
            else -> if (problem.isEmpty()) " " else problem
        }

    /**
     * Why the shutter would do nothing, or null when it would work. Shown to the user through
     * [onPhotoFailed]; the photo-library button is never blocked by it, exactly as on iOS, because
     * a page already in the library still needs reading.
     */
    val captureBlocker: String?
        get() = when {
            permission == Permission.DENIED -> "the camera is not allowed"
            !configured -> "the camera was never set up"
            camera == null -> problem.ifEmpty { "no camera input is attached" }
            running -> null
            else -> problem.ifEmpty { "the camera session is not running" }
        }

    /**
     * Whether this camera can take a focus point at all. iOS used `AVCaptureSession.focusPointOfInterestSupported`;
     * CameraX answers the same question per action, so this is asked about a real metering action
     * rather than assumed.
     */
    val focusSupported: Boolean
        get() = camera?.let {
            it.cameraInfo.isFocusMeteringSupported(FocusMeteringAction.Builder(pointAt(0.5f, 0.5f)).build())
        } ?: false

    /** What the camera reports about zoom right now: the ceiling it offered and the zoom it kept. */
    val zoomReadback: String
        get() {
            val state = camera?.cameraInfo?.zoomState?.value ?: return "no camera attached"
            return "ceiling %.2fx, applied %.2fx".format(state.maxZoomRatio.toDouble(), state.zoomRatio.toDouble())
        }

    /** What the camera reports about focus: whether it accepts a point, and what the last one did. */
    val focusReadback: String
        get() {
            val cam = camera ?: return "no camera attached"
            val supported = cam.cameraInfo.isFocusMeteringSupported(
                FocusMeteringAction.Builder(pointAt(0.5f, 0.5f)).build(),
            )
            if (!supported) return "point not supported, mode none (the camera focuses on its own)"
            return "point supported, at %.2f,%.2f, mode one-shot focus%s".format(
                lastFocusX, lastFocusY,
                if (lastFocusResult == null) " (no result yet)" else ", result $lastFocusResult",
            )
        }

    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var lastFocusResult: Boolean? = null

    /**
     * Is the camera allowed? UNKNOWN means the user has not been asked yet, which is a real state
     * on Android too: `shouldShowRequestPermissionRationale` is false before the first ask and true
     * after a refusal, so the two are distinguishable, and the screen asks in the first case
     * instead of showing a denial the user never caused.
     */
    fun currentPermission(activity: Activity?): Permission {
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            return Permission.GRANTED
        }
        val refused = activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
        return if (refused) Permission.DENIED else Permission.UNKNOWN
    }

    /** Called with the result of the permission request the screen launched. */
    fun permissionResult(granted: Boolean) {
        main {
            permission = if (granted) Permission.GRANTED else Permission.DENIED
            if (!granted) problem = "The camera was not allowed for this app."
        }
    }

    /**
     * Set the camera up against a lifecycle. Safe to call again: once it is bound it stays bound
     * until [stop], so the screen can call this from a resume without rebinding the camera.
     */
    fun start(owner: LifecycleOwner) {
        // Observing the camera's state and binding it both want the main thread, so the whole
        // start happens there; the provider future is what runs elsewhere.
        mainExecutor.execute { startOnMain(owner) }
    }

    private fun startOnMain(owner: LifecycleOwner) {
        val state = currentPermission(owner as? Activity)
        permission = state
        if (state != Permission.GRANTED) {
            // A refusal the user gave earlier is reported in the words the screen shows for it; a
            // fresh refusal gets its own sentence in [permissionResult], which is what iOS did.
            if (state == Permission.DENIED) problem = state.detail
            return
        }
        if (configured && boundOwner === owner) return
        boundOwner = owner
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({ mainExecutor.execute { bind(future, owner) } }, cameraExecutor)
    }

    private fun bind(future: ListenableFuture<ProcessCameraProvider>, owner: LifecycleOwner) {
        try {
            val p = future.get()
            provider = p
            val selector = CameraSelector.DEFAULT_BACK_CAMERA
            if (!p.hasCamera(selector)) {
                problem = "No back camera was found on this device."
                return
            }
            p.unbindAll()
            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val capture = ImageCapture.Builder().build()
            imageCapture = capture
            val cam = p.bindToLifecycle(owner, selector, preview, capture)
            camera = cam
            configured = true
            cam.cameraInfo.zoomState.observe(owner, Observer { state ->
                state ?: return@Observer
                zoom = state.zoomRatio.toDouble()
                maxZoom = state.maxZoomRatio.toDouble()
            })
            cam.cameraInfo.cameraState.observe(owner, Observer { state ->
                // CameraX reports OPEN / OPENING / CLOSING / CLOSED and carries an error on the
                // close, so "running" means the camera is actually open, the same claim iOS made
                // with `session.isRunning`.
                running = state.type == CameraState.Type.OPEN
                val error = state.error
                if (error != null) {
                    problem = "The camera stopped: ${error.cause?.message ?: CameraStateErrorNames.nameOf(error.code)}"
                }
            })
            focusNote = if (cam.cameraInfo.isFocusMeteringSupported(
                    FocusMeteringAction.Builder(pointAt(0.5f, 0.5f)).build(),
                )
            ) {
                "Tap the page to focus it."
            } else {
                "This camera will not take a focus point; it focuses on its own."
            }
            Log.i(TAG, "camera bound; zoom ceiling ${cam.cameraInfo.zoomState.value?.maxZoomRatio}; focus ${focusNote}")
        } catch (exception: Exception) {
            // `hasCamera` throws when the camera list cannot be read, and `bindToLifecycle` throws
            // on a bad configuration; both are the same failure to the user.
            problem = "The camera could not be opened: ${exception.message ?: exception.javaClass.simpleName}"
        }
    }

    fun stop() {
        mainExecutor.execute {
            provider?.unbindAll()
            camera = null
            imageCapture = null
            configured = false
            boundOwner = null
            running = false
            pinchFrom = null
        }
    }

    /** Releases the camera thread. After this the instance is finished. */
    fun close() {
        (cameraExecutor as? java.util.concurrent.ExecutorService)?.shutdown()
    }

    /**
     * Take a photograph. The failure path matters as much as the success one: the reason the
     * shutter would refuse is handed to the screen so the caption says why instead of the button
     * sitting there doing nothing.
     */
    fun capture() {
        val blocker = captureBlocker
        if (blocker != null) {
            main { onPhotoFailed?.invoke(blocker) }
            return
        }
        val capture = imageCapture
        if (capture == null) {
            main { onPhotoFailed?.invoke("the camera returned no image data") }
            return
        }
        capture.takePicture(
            cameraExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    try {
                        val bitmap = bitmapFrom(image)
                        if (bitmap == null) {
                            main { onPhotoFailed?.invoke("the camera returned no image data") }
                        } else {
                            main { onPhoto?.invoke(bitmap) }
                        }
                    } finally {
                        image.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.i(TAG, "capture failed: ${exception.message}")
                    main { onPhotoFailed?.invoke(exception.message ?: "the camera returned no image data") }
                }
            },
        )
    }

    /**
     * Set the zoom ratio, clamped to what the camera reported -- its own ceiling and its own floor,
     * never below 1. The published [zoom] is the camera's readback from its zoom state, not this
     * argument, so the screen never shows a zoom the camera refused to apply.
     */
    fun requestZoom(factor: Double) {
        val cam = camera
        if (cam == null) {
            main {
                problem = "There is no camera to zoom: " + if (problem.isEmpty()) "the camera is not set up." else problem
            }
            return
        }
        val state = cam.cameraInfo.zoomState.value
        val ceiling = state?.maxZoomRatio?.toDouble() ?: 1.0
        val floor = max(1.0, state?.minZoomRatio?.toDouble() ?: 1.0)
        val wanted = min(max(1.0, factor), max(floor, ceiling))
        val request = cam.cameraControl.setZoomRatio(wanted.toFloat())
        request.addListener({
            main {
                val applied = cam.cameraInfo.zoomState.value?.zoomRatio?.toDouble()
                zoom = applied ?: zoom
                Log.i(TAG, "zoom asked %.2fx, applied %s, ceiling %.2fx".format(wanted, applied?.toString() ?: "none", ceiling))
            }
        }, cameraExecutor)
    }

    /** Start value for a pinch gesture, mirroring iOS's `pinchFrom`. */
    fun beginPinch() {
        pinchFrom = zoom
    }

    fun endPinch() {
        pinchFrom = null
    }

    /**
     * Focus and meter at a point in the preview, given as fractions of the preview size, clamped to
     * the frame. The camera's answer is published, not assumed.
     */
    fun focus(xFraction: Float, yFraction: Float) {
        val cam = camera ?: return
        val x = xFraction.coerceIn(0f, 1f)
        val y = yFraction.coerceIn(0f, 1f)
        lastFocusX = x
        lastFocusY = y
        val action = FocusMeteringAction.Builder(pointAt(x, y)).build()
        if (!cam.cameraInfo.isFocusMeteringSupported(action)) {
            lastFocusResult = null
            focusNote = "This camera will not take a focus point; it focuses on its own."
            return
        }
        val request = cam.cameraControl.startFocusAndMetering(action)
        request.addListener({
            val result = try {
                request.get()?.isFocusSuccessful
            } catch (exception: Exception) {
                null
            }
            lastFocusResult = result
            main {
                focusNote = when (result) {
                    true -> "Focus set at %.2f, %.2f — focused.".format(x, y)
                    false -> "Focus set at %.2f, %.2f — the camera did not report a focus there.".format(x, y)
                    null -> "Focus set at %.2f, %.2f — the camera gave no answer.".format(x, y)
                }
                Log.i(TAG, "focus at %.2f,%.2f result $result".format(x, y))
            }
        }, cameraExecutor)
    }

    private fun pointAt(x: Float, y: Float) = previewView.meteringPointFactory.createPoint(x, y)

    /**
     * The photograph as a [Bitmap], in the sensor's own order.
     *
     * `BitmapFactory` does not read the EXIF orientation the camera wrote, and that is deliberate:
     * iOS dropped the same claim by redrawing the photo through a `CIContext` before rotating by
     * hand, so that the four rotations in `Scan.read` are the only rotations this code reasons
     * about. Applying EXIF here would double-count the rotation and make the search report a
     * rotation that was already applied. `ImageProxy.imageInfo.rotationDegrees` is logged, not
     * used -- if a device hands back pixels that are already upright, the search finds the upright
     * reading at `UP` and only the reported rotation label differs.
     */
    private fun bitmapFrom(image: ImageProxy): Bitmap? {
        if (image.format != ImageFormat.JPEG) {
            Log.i(TAG, "capture came back as format ${image.format}, not JPEG; this screen cannot decode that")
            return null
        }
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer ?: return null
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        Log.i(TAG, "photo ${bitmap?.width ?: 0}x${bitmap?.height ?: 0} decoded, sensor rotation ${image.imageInfo.rotationDegrees}")
        return bitmap
    }

    private fun main(block: () -> Unit) {
        mainHandler.post(block)
    }
}

/**
 * ML Kit's text recogniser, wired into [Scan.read].
 *
 * Everything after the recogniser answers -- reading order, paragraphs, piece size -- is
 * `dev.siga.lisukit.Scan`, and this class's whole job is to answer its lambda honestly. Two things
 * make that more than a one-line call, both of them in `Scan.kt`'s comments:
 *
 *  - Coordinates. ML Kit reports pixels from the top left with y growing downward; `Scan.Box` is
 *    Vision's space, bottom-left origin with y growing upward, and `Scan.readingOrder` and
 *    `Scan.paragraphs` both read that direction. Boxes are flipped here.
 *  - Orientation. `Scan.read` rotates by hand, so the pixels handed to it are in the sensor's own
 *    order with the camera's orientation claim dropped ([PageCamera.bitmapFrom]), and this class
 *    rotates a copy of them itself for each guess it is asked about.
 */
class PageScanner(private val context: Context) {

    /**
     * What the configured language list can actually be recognised with, and what cannot. Kept
     * separate because a page read with a language the recognizer does not have looks identical to
     * a page with no text on it.
     */
    data class LanguageSupport(val supported: List<String>, val unsupported: List<String>) {
        /** null when nothing is missing, so a status line can be appended only when it should be. */
        fun note(): String? =
            if (unsupported.isEmpty()) null else "ML Kit cannot read: ${unsupported.joinToString(", ")}."
    }

    private var recognizer: TextRecognizer? = null

    /**
     * Recognised lines this mapper could not place, because ML Kit gave no box for them. A plain
     * counter, not published state: it is written from the scan thread and only ever read by a log
     * line or a test.
     */
    var unplacedLines = 0
        private set

    /**
     * The languages `Scan.defaultLanguages` asks for, split into what ML Kit's bundled recognizer
     * can do and what it cannot.
     *
     * `text-recognition:16.0.0` ships one recognizer: the Latin one. It picks the language of what
     * it is looking at by itself and exposes no language list -- `TextRecognizerOptions` in this
     * version has a builder with only an executor on it, so there is nothing here that corresponds
     * to Vision's `preferredLanguages`, and no fast/accurate switch either. Chinese, Japanese,
     * Korean, Devanagari and Thai each live in a separate artifact that `:app` does not depend on,
     * so they are reported as unsupported rather than silently dropped.
     */
    fun languageSupport(languages: List<String> = Scan.defaultLanguages): LanguageSupport {
        val supported = ArrayList<String>()
        val unsupported = ArrayList<String>()
        for (language in languages) {
            val artifact = separateModelFor(language)
            if (artifact == null) supported.add(language) else unsupported.add("$language (needs $artifact)")
        }
        return LanguageSupport(supported, unsupported)
    }

    private fun separateModelFor(language: String): String? =
        when (language.lowercase()) {
            "en", "en-us", "en-gb", "de", "de-de", "fr", "fr-fr", "it", "it-it", "es", "es-es",
            "pt", "pt-br", "pt-pt",
            -> null

            "zh", "zh-cn", "zh-hans", "zh-hant", "zh-tw", "zh-hk" -> "com.google.mlkit:text-recognition-chinese"
            "ja", "ja-jp" -> "com.google.mlkit:text-recognition-japanese"
            "ko", "ko-kr" -> "com.google.mlkit:text-recognition-korean"
            "hi", "hi-in" -> "com.google.mlkit:text-recognition-devanagari"
            "th", "th-th" -> "com.google.mlkit:text-recognition-thai"
            else -> "no ML Kit recognizer for this language"
        }

    /**
     * Read a page. Throws only for a failure the rotation search cannot absorb; a single rotation
     * that fails is an empty reading, per `Scan.read`.
     */
    fun read(bitmap: Bitmap): ScanReading {
        val client = ensureClient()
        val scaled = scaledDown(bitmap)
        try {
            return Scan.read { rotation ->
                // Each guess gets its own copy, and gives it back: three rotations of a 2200-pixel
                // page is memory the search does not need to hold on to.
                val rotated = rotateFor(rotation, scaled)
                try {
                    recognize(client, rotated, rotation)
                } finally {
                    if (rotated !== scaled) rotated.recycle()
                }
            }
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun close() {
        recognizer?.close()
        recognizer = null
    }

    private fun recognize(client: TextRecognizer, bitmap: Bitmap, rotation: Scan.Rotation): List<RecognizedBlock> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val text: Text? = try {
            // Blocking is fine: `Scan.read` is only ever called on the scan thread. A pass that
            // fails or stalls reads as an empty reading rather than aborting the search, which is
            // what iOS did with `try? ... ?? []`; the search then reports `nothingRecognised`.
            Tasks.await(client.process(image), passTimeoutSeconds, TimeUnit.SECONDS)
        } catch (exception: Exception) {
            Log.i(TAG, "recognition at $rotation failed: ${exception.message}")
            null
        }
        if (text == null) return emptyList()

        val out = ArrayList<RecognizedBlock>()
        var unplaced = 0
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val recognized = line.text ?: continue
                val rect = line.boundingBox
                if (rect == null) {
                    // No box means no position, and position is what `Scan.readingOrder` sorts on.
                    unplaced += 1
                    continue
                }
                // Flip: ML Kit's y grows down from the top, Box's minY grows up from the bottom.
                // Units stay pixels -- `Scan`'s ratios are scale-free -- and the basis is this
                // rotated bitmap, the frame the text came upright in.
                out.add(
                    RecognizedBlock(
                        text = recognized,
                        box = Box(
                            minX = rect.left.toDouble(),
                            minY = (bitmap.height - (rect.top + rect.height())).toDouble(),
                            width = rect.width().toDouble(),
                            height = rect.height().toDouble(),
                        ),
                        confidence = line.confidence.toDouble(),
                    )
                )
            }
        }
        unplacedLines = unplaced
        Log.i(TAG, "read ${out.size} lines at $rotation, ${unplaced} without a box")
        return out
    }

    /**
     * ML Kit builds its native model when the client is created and is not ready for a moment
     * after. A page recognised during that moment fails, and inside the rotation search that is
     * four failures reading as one empty page -- indistinguishable from a blank photograph. One
     * cheap call pays for the initialization first.
     */
    private fun ensureClient(): TextRecognizer {
        recognizer?.let { return it }
        val client = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer = client
        val blank = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        try {
            Tasks.await(client.process(InputImage.fromBitmap(blank, 0)), 30, TimeUnit.SECONDS)
        } catch (exception: Exception) {
            Log.i(TAG, "recognizer warm-up did not complete: ${exception.message}")
        } finally {
            blank.recycle()
        }
        return client
    }

    /**
     * Shrink to the same longest side `Scan` documents as the right input size.
     *
     * `Scan.scaleFactor` is `internal` to lisukit, so it cannot be called from `:app`; the number
     * and the arithmetic are repeated here deliberately (2200, `maxDimension / longest`) rather
     * than left out, because Vision got that input size on iOS and the paragraph thresholds in
     * `Scan` were measured at it.
     */
    private fun scaledDown(bitmap: Bitmap): Bitmap {
        val longest = max(bitmap.width, bitmap.height).toDouble()
        if (longest <= maxScanDimension || longest <= 0.0) return bitmap
        val factor = maxScanDimension / longest
        val width = max(1, (bitmap.width * factor).roundToInt())
        val height = max(1, (bitmap.height * factor).roundToInt())
        return Bitmap.createScaledBitmap(bitmap, width, height, true)
    }

    /**
     * The pixels rotated to the way [rotation] says the page is turned.
     *
     * `Scan.Rotation` is written in Vision's space -- bottom-left origin, and `TURNED_LEFT` is a
     * quarter turn counterclockwise on screen. Android's `Matrix.postRotate` turns clockwise, so
     * the sign flips: TURNED_LEFT is -90 and TURNED_RIGHT is +90, with the result shifted so the
     * rotated rectangle lands in the new top-left canvas. Checked against
     * `Scan.Rotation.map`'s arithmetic corner by corner for all four rotations.
     */
    private fun rotateFor(rotation: Scan.Rotation, source: Bitmap): Bitmap {
        if (rotation == Scan.Rotation.UP) return source
        val degrees = when (rotation) {
            Scan.Rotation.TURNED_LEFT -> -90f
            Scan.Rotation.TURNED_RIGHT -> 90f
            Scan.Rotation.UPSIDE_DOWN -> 180f
            Scan.Rotation.UP -> 0f
        }
        val matrix = Matrix().apply { postRotate(degrees) }
        val bounds = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        matrix.mapRect(bounds)
        matrix.postTranslate(-bounds.left, -bounds.top)
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private companion object {
        const val TAG = "lisu.scan"
        const val maxScanDimension = 2200.0

        /**
         * How long one recognition pass may take. iOS had no timeout because Vision always
         * answered; a stalled ML Kit task would otherwise leave the screen saying
         * "Reading the page…" with nothing on it.
         */
        const val passTimeoutSeconds = 30L
    }
}

/**
 * Names for the `CameraState.StateError` codes, so an error line says what happened rather than a
 * number. `ImageCaptureException` carries its own message, so this is only for the camera state.
 */
private object CameraStateErrorNames {
    fun nameOf(code: Int): String =
        when (code) {
            androidx.camera.core.CameraState.ERROR_MAX_CAMERAS_IN_USE -> "too many cameras are already in use"
            androidx.camera.core.CameraState.ERROR_CAMERA_IN_USE -> "this camera is in use by another app"
            androidx.camera.core.CameraState.ERROR_OTHER_RECOVERABLE_ERROR -> "a recoverable camera error"
            androidx.camera.core.CameraState.ERROR_STREAM_CONFIG -> "the camera refused this output configuration"
            androidx.camera.core.CameraState.ERROR_CAMERA_DISABLED -> "this camera has been disabled"
            androidx.camera.core.CameraState.ERROR_CAMERA_FATAL_ERROR -> "a fatal camera error; the camera service needs restarting"
            androidx.camera.core.CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> "the camera is off because Do Not Disturb is on"
            else -> "camera error code $code"
        }
}

/**
 * The camera self test, ported from `CameraSelfTest` in `ScanView.swift`.
 *
 * The same idea, and the same reason for it: permission granted is not proof that pixels come
 * back, zoom is reported as the frame that arrived rather than as the request, and focus reports
 * what the device refused. iOS wrote "camera not asked yet -- self test skipped" and returned
 * immediately; Android does the same thing when the camera has not been allowed, because starting
 * a camera the user has not permitted is not a test, it is a prompt.
 *
 * Call it with the activity's lifecycle owner (Compose: `LocalLifecycleOwner.current`). It blocks
 * in the same way the iOS version did -- about ten seconds when everything works -- so run it off
 * the main thread.
 */
object CameraSelfTest {

    private const val TAG = "lisu.selftest"

    /**
     * Lines of a report, one line per check, in the order the checks ran.
     *
     * Runs on the main thread and waits without blocking it (`delay`, not a sleep), because the
     * camera has to be started and observed there. The detail measurement is the one part moved
     * off the main thread, since it walks two full photographs.
     */
    suspend fun report(context: Context, owner: LifecycleOwner): List<String> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { reportOnMain(context, owner) }

    private suspend fun reportOnMain(context: Context, owner: LifecycleOwner): List<String> {
        val out = ArrayList<String>()
        val camera = PageCamera(context)
        val shots = ArrayList<Bitmap>()
        val problems = ArrayList<String>()
        camera.onPhoto = { bitmap -> shots.add(bitmap) }
        camera.onPhotoFailed = { reason -> problems.add(reason) }

        val activity = owner as? Activity
        val allowed = camera.currentPermission(activity)
        out.add(
            when (allowed) {
                PageCamera.Permission.GRANTED -> "camera allowed"
                PageCamera.Permission.DENIED -> "camera denied for this app"
                PageCamera.Permission.UNKNOWN -> "camera not asked yet"
            }
        )
        out.add("camera permission in the manifest: ${declaredPermission(context)}")

        if (allowed != PageCamera.Permission.GRANTED) {
            out.add("self test skipped -- the camera is not allowed, so nothing was started")
            camera.close()
            return out
        }

        camera.start(owner)

        var waited = 0
        while (waited < 8 && camera.captureBlocker != null) {
            delay(500)
            waited += 1
        }
        out.add(
            if (waited == 0) {
                "ready to capture immediately"
            } else if (camera.captureBlocker == null) {
                "ready to capture after ${waited / 2}s"
            } else {
                "after ${waited / 2}s: blocked -- ${camera.captureBlocker}"
            }
        )

        camera.capture()
        var waitedPhoto = 0
        while (waitedPhoto < 40 && shots.isEmpty() && problems.isEmpty()) {
            delay(500)
            waitedPhoto += 1
        }
        camera.requestZoom(2.0)
        delay(1000)
        out.add("zoom ${camera.zoomReadback}")
        camera.capture()
        waitedPhoto = 0
        while (waitedPhoto < 40 && shots.size < 2 && problems.isEmpty()) {
            delay(500)
            waitedPhoto += 1
        }
        camera.focus(0.5f, 0.55f)
        delay(1000)
        out.add("focus ${camera.focusReadback}")

        camera.stop()
        camera.close()

        if (problems.isNotEmpty()) out.add("capture problems: ${problems.joinToString("; ")}")
        out.add(
            if (shots.isNotEmpty()) {
                shots.joinToString(", ") { "photo ${it.width}x${it.height}" } +
                    " -- CameraX crops to the zoomed area and keeps the output size, so pixel size cannot show a zoom"
            } else {
                "no photo came back"
            }
        )

        if (shots.size >= 2) {
            val wide = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ImageStats.neighbourDifference(shots[0])
            }
            val tight = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ImageStats.neighbourDifference(shots[1])
            }
            out.add(
                if (wide != null && tight != null) {
                    val ratio = wide / tight
                    val verdict = when {
                        ratio > 1.2 -> "the picture came back %.2f× coarser, so the zoom did change the pixels".format(ratio)
                        ratio < 0.8 -> "the picture came back %.2f× finer, so the zoom magnified the same pixels".format(1.0 / ratio)
                        else -> "the two frames carry the same detail, so the zoom did nothing"
                    }
                    "detail %.1f per pixel at 1x, %.1f at 2x -- $verdict".format(wide, tight)
                } else {
                    "detail could not be measured from the photographs"
                }
            )
        } else {
            out.add("only ${shots.size} photograph(s) came back, so zoom cannot be compared")
        }
        for (bitmap in shots) bitmap.recycle()
        return out
    }

    /**
     * Run [report] and return the lines, blocking the calling thread. Call it from a worker
     * thread: the report waits for the main thread to run the camera, so calling it from the main
     * thread waits for the thread it is blocking.
     */
    fun reportBlocking(context: Context, owner: LifecycleOwner): List<String> =
        kotlinx.coroutines.runBlocking { report(context, owner) }

    /**
     * Android's nearest equivalent to iOS checking `NSCameraUsageDescription`: the manifest has to
     * declare the permission, and a missing declaration means the prompt never happens no matter
     * what the screen asks for.
     */
    private fun declaredPermission(context: Context): String {
        val info = try {
            context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        } catch (exception: Exception) {
            return "could not be read (${exception.message})"
        }
        val declared = info.requestedPermissions?.contains(Manifest.permission.CAMERA) == true
        return if (declared) "present" else "MISSING -- the camera can never be requested"
    }
}
