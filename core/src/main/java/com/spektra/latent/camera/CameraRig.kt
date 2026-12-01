package com.spektra.latent.camera

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import com.spektra.latent.APP_NAME
import com.spektra.latent.Journal
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.Display
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraState
import androidx.camera.core.DisplayOrientedMeteringPointFactory
import androidx.camera.core.DynamicRange
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.CaptureOriginal
import com.spektra.latent.gl.CameraFilm
import com.spektra.latent.gl.FilmEffect
import com.spektra.latent.gl.GlCore
import com.spektra.latent.model.Format
import com.spektra.latent.model.Look
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

enum class Mode { Photo, Video }

sealed interface RigStatus {
    data object Starting : RigStatus
    data object Running : RigStatus
    data class Failed(val reason: String) : RigStatus
}

/**
 * The camera as the app uses it: which lens, which settings, what it is
 * doing. The screen reads the state and calls the verbs; nothing here draws.
 *
 * CameraX opens the device and carries the per-phone workarounds. Settings a
 * phone does not report (manual exposure, focus by hand, RAW, a second lens)
 * stay null or empty in [facts] / [stops], and the screen shows no control for
 * them. State is read and written on the main thread.
 */
@OptIn(ExperimentalCamera2Interop::class)
class CameraRig(
    context: Context,
    private val library: Library,
    private val prints: PrintDesk,
    private val scope: CoroutineScope,
) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("camera", Context.MODE_PRIVATE)
    private val main = ContextCompat.getMainExecutor(app)
    private val film = CameraFilm(app)
    // Viewfinder and recording have separate GPU cubes. Captured originals
    // reach the full photo engine only after they have been filed.
    private val videoEffect = FilmEffect(CameraEffect.VIDEO_CAPTURE, film)
    private var bindingGeneration = 0L
    private var windowDisplay: Display? = null
    @Volatile internal var previewFrames = 0L; private set
    @Volatile internal var previewWidth = 0; private set
    @Volatile internal var previewHeight = 0; private set
    var previewLutReady by mutableStateOf(false); private set

    private var provider: ProcessCameraProvider? = null
    private var owner: LifecycleOwner? = null
    private var view: PreviewView? = null
    private var survey: Survey? = null
    private var camera: Camera? = null
    private var livePreview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var tape: Recording? = null
    private var rotation = Surface.ROTATION_0
    private var lastResult = 0L
    private var restarted = false
    private var watched: LiveData<CameraState>? = null

    var status by mutableStateOf<RigStatus>(RigStatus.Starting); private set
    var mode by mutableStateOf(Mode.Photo); private set
    var front by mutableStateOf(false); private set
    var canFlip by mutableStateOf(false); private set

    /** The lenses of the side in use, widest first, and the one the picture is coming through. */
    var stops by mutableStateOf<List<LensStop>>(emptyList()); private set
    var stop by mutableStateOf<LensStop?>(null); private set
    /** Magnification as shown, relative to the main camera. */
    var zoom by mutableFloatStateOf(1f); private set
    var facts by mutableStateOf<CameraFacts?>(null); private set

    /** Exposure compensation as the camera counts it; EV = index * facts.evStep. */
    var ev by mutableIntStateOf(0); private set
    /** Null: the camera decides. */
    var iso by mutableStateOf<Int?>(null); private set
    var shutter by mutableStateOf<Long?>(null); private set
    var focus by mutableStateOf<Float?>(null); private set
    var whiteBalance by mutableIntStateOf(CameraMetadata.CONTROL_AWB_MODE_AUTO); private set
    /** What the camera is actually using right now, a few times a second. Zero until known. */
    var liveIso by mutableIntStateOf(0); private set
    var liveShutter by mutableLongStateOf(0L); private set
    var liveFocus by mutableFloatStateOf(0f); private set

    var raw by mutableStateOf(false); private set
    /** True while the viewfinder is the window given with [window] and not the CameraX preview view. */
    var direct by mutableStateOf(false); private set
    /** The film in the camera: every frame shot is filed with this look. */
    var look by mutableStateOf(Look.fromJson(prefs.getString("look", null)).let {
        if (it.format == Format.XPAN.id) it.withFormat(Format.XPAN) else it
    }); private set

    var qualities by mutableStateOf<List<Quality>>(emptyList()); private set
    var quality by mutableStateOf(Quality.FHD); private set
    var frameRate by mutableIntStateOf(30); private set
    var recording by mutableStateOf(false); private set
    var recordedMs by mutableLongStateOf(0L); private set
    var silent by mutableStateOf(false); private set
    /** Between the stop and the file being complete: the encoder is finishing. */
    var saving by mutableStateOf(false); private set

    /** Includes the asynchronous recorder start and finalization windows. */
    val recordingBusy: Boolean get() = recording || saving || tape != null

    var shooting by mutableStateOf(false); private set
    /** Counts exposures: the viewfinder blinks when it changes. */
    var exposures by mutableIntStateOf(0); private set
    var lastShot by mutableStateOf<Frame?>(null); private set
    var notice by mutableStateOf<String?>(null)

    /** Thirds drawn over the viewfinder. */
    var grid by mutableStateOf(prefs.getBoolean("grid", false)); private set
    /** 0 off, 1 when the camera thinks it is needed, 2 always. In video, 2 is a steady light. */
    var flash by mutableIntStateOf(0); private set

    val manualExposure: Boolean get() = iso != null || shutter != null

    init {
        film.look = look
        film.onFailure = { reason -> main.execute { notice = reason } }
    }

    // ---- starting and stopping

    suspend fun start(owner: LifecycleOwner, view: PreviewView) {
        this.owner = owner
        this.view = view
        try {
            val p = provider ?: ProcessCameraProvider.awaitInstance(app).also { provider = it }
            val s = survey ?: Lenses.survey(p.availableCameraInfos).also { survey = it }
            if (s.back.isEmpty() && s.front.isEmpty()) {
                status = RigStatus.Failed(tr(R.string.ui_0864))
                return
            }
            canFlip = s.back.isNotEmpty() && s.front.isNotEmpty()
            if (s.back.isEmpty()) front = true
            bind()
        } catch (e: Exception) {
            Journal.e(TAG, "camera did not start", e)
            status = RigStatus.Failed(e.message ?: tr(R.string.ui_0865))
        }
    }

    fun stop() {
        bindingGeneration++
        film.active = false
        film.recording = false
        film.onPreviewFrame = null
        film.resetPreview()
        previewLutReady = false
        previewFrames = 0
        watched?.removeObserver(watch)
        watched = null
        tape?.stop()
        try {
            provider?.unbindAll()
        } catch (e: Exception) {
            Journal.w(TAG, "unbind failed", e)
        }
        camera = null
        livePreview = null
        imageCapture = null
        videoCapture = null
    }

    /** After [stop], when the screen is gone for good. */
    fun release() {
        film.release()
    }

    private fun bind(retry: Boolean = true, last: Boolean = true) {
        val p = provider ?: return
        val owner = owner ?: return
        val view = view ?: return
        val s = survey ?: return
        val list = if (front) s.front else s.back
        if (list.isEmpty()) {
            status = RigStatus.Failed(tr(R.string.ui_0866))
            return
        }
        val target = stop?.takeIf { it in list } ?: list.firstOrNull { abs(it.ratio - 1f) < 0.01f } ?: list.first()
        val info = s.infos.getValue(target.cameraId)
        val f = s.facts.getValue(target.cameraId)
        // what this camera cannot take goes back to automatic
        if (f.isoRange == null || f.shutterRange == null) { iso = null; shutter = null }
        iso = iso?.coerceIn(f.isoRange ?: 0..0)
        shutter = shutter?.coerceIn(f.shutterRange ?: 0L..0L)
        if (f.minFocus <= 0f) focus = null
        focus = focus?.coerceIn(0f, f.minFocus)
        if (whiteBalance !in f.whiteBalances) whiteBalance = CameraMetadata.CONTROL_AWB_MODE_AUTO
        if (ev !in f.evRange) ev = 0
        if (!f.raw) raw = false

        try {
            val binding = ++bindingGeneration
            previewLutReady = false
            previewFrames = 0
            previewWidth = 0; previewHeight = 0
            film.resetPreview()
            film.onPreviewFrame = { w, h, ready, frameLook ->
                main.execute {
                    if (binding == bindingGeneration && film.active) {
                        previewFrames++
                        previewWidth = w; previewHeight = h
                        previewLutReady = ready && frameLook == look
                    }
                }
            }
            film.active = true
            p.unbindAll()
            camera = null
            val photo = mode == Mode.Photo
            film.videoEnabled = !photo
            // The viewfinder has the shape of what will be kept: 4:3 for a photograph, 16:9 for video.
            // It is drawn through the film every frame, so it is asked for at screen size, not sensor size.
            val previewBuilder = Preview.Builder().setTargetRotation(windowDisplay?.rotation ?: Surface.ROTATION_0).setResolutionSelector(
                ResolutionSelector.Builder()
                    .setAspectRatioStrategy(if (photo) AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY else AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(
                        ResolutionStrategy(if (photo) Size(1440, 1080) else Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                    )
                    .build(),
            )
            Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(results)
            // A plain Preview provider keeps RAW compatible; only the video
            // encoder has a CameraEffect. ImageCapture keeps its original.
            val preview = previewBuilder.build()
            livePreview = preview
            preview.setSurfaceProvider(GlCore.executor, film.direct)
            val group = UseCaseGroup.Builder().addUseCase(preview)
            if (photo) {
                val builder = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                    .setTargetRotation(rotation)
                if (raw) {
                    builder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW)
                } else {
                    builder.setJpegQuality(97).setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                            .build(),
                    )
                }
                // No thumbnail inside the file: the library draws its own, and a camera asked for none
                // has one thing fewer to get wrong (the emulator's camera crashes making one).
                Camera2Interop.Extender(builder).setCaptureRequestOption(CaptureRequest.JPEG_THUMBNAIL_SIZE, Size(0, 0))
                val capture = builder.build()
                imageCapture = capture
                videoCapture = null
                group.addUseCase(capture)
            } else {
                // Film-look video is drawn frame by frame on the GPU; 1080p is where that is dependable
                // across phones, so 4K is not offered yet.
                val offered = Recorder.getVideoCapabilities(info).getSupportedQualities(DynamicRange.SDR)
                    .filter { it == Quality.FHD || it == Quality.HD || it == Quality.SD }
                qualities = offered
                if (quality !in offered) quality = offered.firstOrNull() ?: Quality.HD
                if (frameRate !in f.frameRates) frameRate = if (30 in f.frameRates) 30 else 0
                val recorder = Recorder.Builder()
                    .setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(quality)))
                    .build()
                val builder = VideoCapture.Builder(recorder).setTargetRotation(rotation)
                if (frameRate > 0) builder.setTargetFrameRate(Range(frameRate, frameRate))
                val video = builder.build()
                videoCapture = video
                imageCapture = null
                group.addUseCase(video).addEffect(videoEffect)
            }
            val cam = p.bindToLifecycle(owner, info.cameraSelector, group.build())
            watched?.removeObserver(watch)
            watched = cam.cameraInfo.cameraState.also { it.observe(owner, watch) }
            camera = cam
            direct = true
            stops = list
            stop = target
            facts = f
            zoom = target.ratio
            cam.cameraControl.setZoomRatio(target.zoom.coerceIn(f.minZoom, f.maxZoom))
            if (ev != 0) cam.cameraControl.setExposureCompensationIndex(ev)
            applyManual()
            status = RigStatus.Running
            restarted = false
        } catch (e: Exception) {
            Journal.e(TAG, "camera could not be set up", e)
            if (retry) {
                // The phone's camera service may have restarted since the cameras were looked over
                // (it does after a crash): what was learnt then is void. Look again, once.
                val fresh = try { Lenses.survey(p.availableCameraInfos) } catch (again: Exception) { null }
                if (fresh != null && (fresh.back.isNotEmpty() || fresh.front.isNotEmpty())) {
                    survey = fresh
                    stop = null
                    bind(retry = false)
                    return
                }
            }
            if (last) restart()
        }
    }

    /**
     * The last resort: CameraX itself is shut down and started again. After the
     * camera service has restarted, CameraX (1.5.3) can be left believing the
     * phone has no cameras at all; nothing short of this brings them back.
     * Done at most once between two successful starts.
     */
    private fun restart() {
        val p = provider
        if (restarted || p == null) {
            status = RigStatus.Failed(tr(R.string.ui_0867))
            return
        }
        restarted = true
        status = RigStatus.Starting
        tape = null
        recording = false
        film.recording = false
        saving = false
        camera = null
        imageCapture = null
        videoCapture = null
        Journal.w(TAG, "restarting CameraX")
        p.shutdownAsync().addListener({
            provider = null
            survey = null
            stop = null
            val o = owner
            val v = view
            if (o != null && v != null) scope.launch { start(o, v) }
        }, main)
    }

    /** A camera that fails while it is running (its service died, it was taken away) is started afresh. */
    private val watch = Observer<CameraState> { state ->
        val error = state.error ?: return@Observer
        if (error.type != CameraState.ErrorType.CRITICAL) return@Observer
        Journal.w(TAG, "camera error ${error.code}", error.cause)
        when (error.code) {
            CameraState.ERROR_CAMERA_DISABLED -> status = RigStatus.Failed(tr(R.string.ui_0868))
            CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> status = RigStatus.Failed(tr(R.string.ui_0869))
            else -> restart()
        }
    }

    // ---- the viewfinder window the film draws to while [direct]

    fun window(target: SurfaceTexture, w: Int, h: Int, displayDegrees: Int, display: Display? = null) {
        windowDisplay = display
        display?.let { livePreview?.targetRotation = it.rotation }
        film.displayDegrees = displayDegrees
        film.attachWindow(target, w, h)
    }

    fun windowResized(w: Int, h: Int) {
        windowDisplay?.let { livePreview?.targetRotation = it.rotation }
        film.resizeWindow(w, h)
    }

    /** Blocks until the film has let go of the window. */
    fun windowGone() { film.detachWindow(); windowDisplay = null }

    // ---- lens

    fun pick(target: LensStop) {
        val current = stop ?: return
        // a recording stays on its camera, and so does an exposure under way
        if ((recordingBusy || shooting) && target.cameraId != current.cameraId) return
        stop = target
        if (target.cameraId == current.cameraId) {
            val f = facts ?: return
            camera?.cameraControl?.setZoomRatio(target.zoom.coerceIn(f.minZoom, f.maxZoom))
            zoom = target.ratio
        } else {
            bind()
        }
    }

    /** Pinch: [factor] times the present magnification, within what the camera in use can do. */
    fun zoomBy(factor: Float) {
        val f = facts ?: return
        val current = stop ?: return
        val base = current.base
        val next = (zoom * factor).coerceIn(base * f.minZoom, base * f.maxZoom)
        if (next == zoom) return
        zoom = next
        camera?.cameraControl?.setZoomRatio(next / base)
        // the lit stop is the longest one not past the present magnification
        stops.filter { it.cameraId == current.cameraId && it.ratio <= next + 0.005f }.maxByOrNull { it.ratio }?.let { stop = it }
    }

    fun flip() {
        if (!canFlip || recordingBusy || shooting) return
        front = !front
        stop = null
        bind()
    }

    fun switchMode(next: Mode) {
        if (next == mode || recordingBusy || shooting) return
        mode = next
        flash = 0
        bind()
    }

    // ---- exposure, focus, colour

    fun changeEv(index: Int) {
        val f = facts ?: return
        if (f.evRange.isEmpty()) return
        ev = index.coerceIn(f.evRange.first, f.evRange.last)
        camera?.cameraControl?.setExposureCompensationIndex(ev)
    }

    /** Setting either by hand fixes both: a camera's exposure is automatic or it is not. */
    fun changeIso(value: Int) {
        val f = facts ?: return
        val range = f.isoRange ?: return
        val time = f.shutterRange ?: return
        iso = value.coerceIn(range.first, range.last)
        if (shutter == null) shutter = (liveShutter.takeIf { it > 0 } ?: 16_666_666L).coerceIn(time.first, time.last)
        applyManual()
    }

    fun changeShutter(nanos: Long) {
        val f = facts ?: return
        val range = f.isoRange ?: return
        val time = f.shutterRange ?: return
        shutter = nanos.coerceIn(time.first, time.last)
        if (iso == null) iso = (liveIso.takeIf { it > 0 } ?: 100).coerceIn(range.first, range.last)
        applyManual()
    }

    fun autoExposure() {
        iso = null
        shutter = null
        applyManual()
    }

    fun changeFocus(dioptres: Float) {
        val f = facts ?: return
        if (f.minFocus <= 0f) return
        focus = dioptres.coerceIn(0f, f.minFocus)
        applyManual()
    }

    fun autoFocus() {
        focus = null
        applyManual()
    }

    fun changeWhiteBalance(mode: Int) {
        whiteBalance = mode
        applyManual()
    }

    /** A tap in the viewfinder: focus and meter there. [x], [y] are in the pixels of the viewfinder, [w] x [h]. */
    /** Focus and meter where the viewfinder was tapped, in its pixels. True once the camera was asked for it. */
    fun focusAt(x: Float, y: Float, w: Float, h: Float): Boolean {
        val cam = camera ?: return false
        val view = view ?: return false
        if (focus != null) autoFocus()
        try {
            val point = if (direct) {
                val rw = previewWidth.takeIf { it > 0 }?.toFloat() ?: if (mode == Mode.Photo) 3f else 9f
                val rh = previewHeight.takeIf { it > 0 }?.toFloat() ?: if (mode == Mode.Photo) 4f else 16f
                val fit = minOf(w / rw, h / rh)
                val pw = rw * fit
                val ph = rh * fit
                val px = x - (w - pw) / 2f
                val py = y - (h - ph) / 2f
                if (px < 0f || py < 0f || px > pw || py > ph) return false
                DisplayOrientedMeteringPointFactory(windowDisplay ?: view.display ?: return false, cam.cameraInfo, pw, ph).createPoint(px, py)
            } else {
                view.meteringPointFactory.createPoint(x, y)
            }
            cam.cameraControl.startFocusAndMetering(
                FocusMeteringAction.Builder(point).setAutoCancelDuration(4, TimeUnit.SECONDS).build(),
            )
            return true
        } catch (e: Exception) {
            Journal.w(TAG, "focus at a point is not available", e)
            return false
        }
    }

    /** A tap at a place given as fractions of the viewfinder, 0 to 1 from its left and top: what can be asked for without seeing pixels. */
    fun focusAtFraction(x: Float, y: Float): Boolean {
        val view = view ?: return false
        if (view.width <= 0 || view.height <= 0) return false
        return focusAt(x.coerceIn(0f, 1f) * view.width, y.coerceIn(0f, 1f) * view.height, view.width.toFloat(), view.height.toFloat())
    }

    private fun applyManual() {
        val cam = camera ?: return
        val f = facts ?: return
        val options = CaptureRequestOptions.Builder()
        val i = iso
        val t = shutter
        if (i != null && t != null && f.isoRange != null && f.shutterRange != null) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            options.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, i)
            options.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, t)
        }
        val d = focus
        if (d != null && f.minFocus > 0f) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            options.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, d)
        }
        if (whiteBalance != CameraMetadata.CONTROL_AWB_MODE_AUTO && whiteBalance in f.whiteBalances) {
            options.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, whiteBalance)
        }
        try {
            Camera2CameraControl.from(cam.cameraControl).setCaptureRequestOptions(options.build())
        } catch (e: Exception) {
            Journal.w(TAG, "manual settings were not taken", e)
        }
    }

    /** What the camera reports back with each frame; shown on the dials while they are automatic. */
    private val results = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastResult < 250) return
            lastResult = now
            val i = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
            val t = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
            val d = result.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
            main.execute {
                liveIso = i
                liveShutter = t
                liveFocus = d
            }
        }
    }

    // ---- the film in the camera

    fun load(filmId: String) = change(look.withFilm(filmId))

    fun pick135Gate(panorama: Boolean) = change(if (panorama) look.withFormat(Format.XPAN)
        else look.withFormat(Format.F135).copy(aspect = "3:2"))

    /** Everything else about the loaded film: its format, its edge, the date back, a recipe, the shape of the picture. */
    fun change(value: Look) {
        val next = if (value.format == Format.XPAN.id) value.withFormat(Format.XPAN) else value
        if (next == look) return
        if (recordingBusy) {
            notice = tr(R.string.ui_0870)
            return
        }
        previewLutReady = false
        look = next
        film.look = next
        prefs.edit().putString("look", next.toJson().toString()).apply()
    }

    fun toggleGrid() {
        grid = !grid
        prefs.edit().putBoolean("grid", grid).apply()
    }

    fun cycleFlash() {
        if (facts?.flash != true) return
        flash = if (mode == Mode.Video) (if (flash == 2) 0 else 2) else (flash + 1) % 3
        if (mode == Mode.Video) camera?.cameraControl?.enableTorch(flash == 2)
    }

    /** A photograph that came from somewhere else -- the phone's own camera app -- filed like one this camera took. */
    fun file(shot: File, name: String) {
        fileAndPrint(shot, name, look, metered = 0f, releaseExport = prints.holdForCapture(), fromSystemCamera = true)
    }

    private fun fileAndPrint(shot: File, name: String, shotLook: Look, metered: Float?, releaseExport: () -> Unit,
                             fromSystemCamera: Boolean = false) {
        // First publish the exact CameraX bytes. The library's private copy remains the render source.
        scope.launch {
            try {
                val originalSaved = CaptureOriginal.save(app, shot, name)
                val frame = library.addCapture(shot, name, shotLook, metered,
                    keepOnFailure = !originalSaved, generateThumbnail = false)
                if (!fromSystemCamera) shooting = false
                if (frame == null) {
                    notice = if (originalSaved) tr(R.string.ui_0871) else tr(R.string.ui_0872)
                    return@launch
                }
                if (!originalSaved) notice = tr(R.string.ui_0873)
                lastShot = frame
                prints.orderCapture(frame)
                launch { library.ensureThumbnail(frame) }
            } finally { releaseExport() }
        }
    }

    // ---- photographs

    fun toggleRaw() {
        if (facts?.raw != true || mode != Mode.Photo || shooting) return
        raw = !raw
        bind(retry = false, last = false)
        if (camera == null && raw) {
            raw = false
            notice = tr(R.string.ui_0874)
            bind()
        }
    }

    /** Which way up the phone is held (a Surface.ROTATION_ value): pictures and video are stored that way up. */
    fun hold(surfaceRotation: Int) {
        if (surfaceRotation == rotation) return
        rotation = surfaceRotation
        imageCapture?.targetRotation = surfaceRotation
        if (!recordingBusy) videoCapture?.targetRotation = surfaceRotation
    }

    fun shoot() {
        val capture = imageCapture ?: return
        if (shooting) return
        shooting = true
        exposures++
        val exposure = exposures
        val releaseExport = prints.holdForCapture()
        scope.launch {
            delay(20_000)
            if (shooting && exposures == exposure) {
                shooting = false
                notice = tr(R.string.ui_0875)
            }
        }
        val asRaw = raw
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val name = "IMG_$stamp" + if (asRaw) ".dng" else ".jpg"
        val file = File(app.cacheDir, "shot-${System.nanoTime()}" + if (asRaw) ".dng" else ".jpg")
        // Keep the camera original and its exposure; saved-photo rendering does not re-meter it.
        // For RAW, carry the camera compensation into the recipe's manual film EV as well.
        val compensation = ev * (facts?.evStep ?: 0f)
        val shotLook = if (asRaw) look.copy(exposure = compensation) else look
        capture.flashMode = when (flash) {
            1 -> ImageCapture.FLASH_MODE_AUTO
            2 -> ImageCapture.FLASH_MODE_ON
            else -> ImageCapture.FLASH_MODE_OFF
        }
        capture.takePicture(
            // CameraX writes the file on its IO executor. This callback can still run after release().
            ImageCapture.OutputFileOptions.Builder(file).build(), main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(saved: ImageCapture.OutputFileResults) {
                    fileAndPrint(file, name, shotLook, metered = if (asRaw) null else 0f, releaseExport = releaseExport)
                }

                override fun onError(e: ImageCaptureException) {
                    Journal.e(TAG, "capture failed", e)
                    file.delete()
                    main.execute {
                        releaseExport()
                        shooting = false
                        notice = if (asRaw) tr(R.string.ui_0876) else tr(R.string.ui_0877)
                    }
                }
            },
        )
    }

    // ---- video

    fun pickQuality(next: Quality) {
        if (recordingBusy || next == quality || next !in qualities) return
        quality = next
        bind()
    }

    fun pickFrameRate(next: Int) {
        if (recordingBusy || next == frameRate || facts?.frameRates?.contains(next) != true) return
        frameRate = next
        bind()
    }

    @SuppressLint("MissingPermission")   // the microphone is used only when its permission is held
    fun toggleRecording() {
        tape?.let {
            if (!saving) {
                saving = true
                it.stop()
            }
            return
        }
        val video = videoCapture ?: return
        if (!film.readyFor(look)) {
            film.look = look
            notice = tr(R.string.ui_0878)
            return
        }
        notice = tr(R.string.ui_0879)
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "${APP_NAME}_$stamp.mp4"
        val pending = if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/${APP_NAME}")
            }
            video.output.prepareRecording(
                app,
                MediaStoreOutputOptions.Builder(app.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI).setContentValues(values).build(),
            )
        } else {
            // before Android 10 the shared gallery needs a storage permission; the film stays in the app's own folder
            val dir = File(app.getExternalFilesDir(Environment.DIRECTORY_MOVIES), APP_NAME).apply { mkdirs() }
            video.output.prepareRecording(app, FileOutputOptions.Builder(File(dir, name)).build())
        }
        val microphone = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        silent = !microphone
        recordedMs = 0L
        film.recording = true
        try {
            tape = (if (microphone) pending.withAudioEnabled() else pending).start(main) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> recording = true
                    is VideoRecordEvent.Status -> recordedMs = event.recordingStats.recordedDurationNanos / 1_000_000
                    is VideoRecordEvent.Finalize -> {
                        film.recording = false
                        recording = false
                        saving = false
                        tape = null
                        videoCapture?.targetRotation = rotation
                        notice = if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                            Journal.e(TAG, "recording ended with error ${event.error}", event.cause)
                            tr(R.string.ui_0880)
                        } else if (Build.VERSION.SDK_INT >= 29) {
                            tr(R.string.ui_0881, (APP_NAME))
                        } else {
                            tr(R.string.ui_0882, (APP_NAME))
                        }
                    }
                }
            }
        } catch (e: Exception) {
            film.recording = false
            recording = false
            saving = false
            tape = null
            Journal.e(TAG, "recording could not start", e)
            notice = tr(R.string.ui_0883, (e.message ?: "请重试"))
        }
    }

    companion object {
        private const val TAG = "latent-camera"

        /** The recording resolutions a camera may be asked for, finest first, each with the name it is asked by. */
        val QUALITIES = listOf(Quality.UHD to "UHD", Quality.FHD to "FHD", Quality.HD to "HD", Quality.SD to "SD")

        fun qualityName(q: Quality): String = when (q) {
            Quality.UHD -> "4K"
            Quality.FHD -> "1080P"
            Quality.HD -> "720P"
            Quality.SD -> "480P"
            else -> tr(R.string.ui_0311)
        }
    }
}
