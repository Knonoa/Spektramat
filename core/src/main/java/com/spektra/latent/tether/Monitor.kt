package com.spektra.latent.tether

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import com.spektra.latent.APP_NAME
import com.spektra.latent.Journal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import com.spektra.latent.AppInfo
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.VideoLut
import com.spektra.latent.model.Look
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** A camera that can be connected to: one on the cable, or the stand-in of development builds. */
class TetherDevice(val name: String, val usb: UsbDevice?) {
    val id: String get() = usb?.let { "usb-${it.deviceId}" } ?: "demo"
}

/**
 * The monitor: a camera on a USB cable. It shows the camera's live view (with
 * the film, if wanted), says how the camera is set, records what it shows, and
 * receives each photograph the camera takes into the selected library project.
 *
 * It belongs to the app, not to a screen: once connected it keeps receiving
 * while the person is in the library or the darkroom. Its state is read by
 * Compose and changed on the main thread; the camera is talked to on one
 * background thread.
 */
class Monitor(context: Context, private val library: Library, private val scope: CoroutineScope) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("monitor", Context.MODE_PRIVATE)
    private val usb = app.getSystemService(Context.USB_SERVICE) as UsbManager
    private val permissionAction = app.packageName + ".USB_CAMERA"
    private val incoming = File(app.filesDir, "tether").apply { mkdirs() }

    var devices by mutableStateOf<List<TetherDevice>>(emptyList()); private set
    var status by mutableStateOf(tr(R.string.ui_1030)); private set
    var connected by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var model by mutableStateOf(""); private set
    /** The picture on the monitor now; after the cable is pulled, the last one it showed. */
    var picture by mutableStateOf<ImageBitmap?>(null); private set
    var stale by mutableStateOf(false); private set
    var readings by mutableStateOf(Readings()); private set
    var fps by mutableFloatStateOf(0f); private set
    var received by mutableIntStateOf(0); private set
    var lastShot by mutableStateOf<Frame?>(null); private set
    /** 0..1 while a photograph is coming over the cable, else negative. */
    var transfer by mutableFloatStateOf(-1f); private set
    var canRelease by mutableStateOf(false); private set
    var recording by mutableStateOf(false); private set
    var recordedMs by mutableStateOf(0L); private set
    var notice by mutableStateOf<String?>(null)
    /** The same projects shown by the darkroom library, not a second list. */
    val projects get() = library.rolls
    var projectId by mutableStateOf(prefs.getLong("project", -1L).takeIf { it > 0L }); private set
    val recentShots: List<Frame> get() = library.rolls.value.firstOrNull { it.id == projectId }?.frames.orEmpty()
        .asReversed().filter { it.tethered }.take(12)
    var autoReconnect by mutableStateOf(prefs.getBoolean("autoReconnect", true)); private set
    private var reconnect: Job? = null
    private var retryCount = 0

    fun autoReconnect(on: Boolean) {
        autoReconnect = on
        prefs.edit().putBoolean("autoReconnect", on).apply()
        if (!on) reconnect?.cancel()
    }

    fun selectProject(id: Long) {
        if (library.rolls.value.none { it.id == id }) return
        projectId = id
        prefs.edit().putLong("project", id).apply()
    }

    suspend fun createProject(name: String, notes: String = "", defaultFilm: String? = null): Long {
        val id = library.createProject(name, notes, defaultFilm)
        selectProject(id)
        return id
    }

    /** The long edge of the monitored picture is fitted into 480p or 720p. */
    var resolution by mutableIntStateOf(prefs.getInt("resolution", 720)); private set
    var filmOn by mutableStateOf(prefs.getBoolean("film", true)); private set
    /** The camera's settings burnt into the top of a recording. */
    var burnIn by mutableStateOf(prefs.getBoolean("burnIn", false)); private set
    /** A second copy of every received original in the phone's Download/Spektramat folder. */
    var publicCopy by mutableStateOf(prefs.getBoolean("publicCopy", false)); private set
    /** How the monitor develops what it shows, and how received photographs are filed. */
    var look by mutableStateOf(Look.fromJson(prefs.getString("look", null))); private set

    @Volatile private var stopping = false
    @Volatile private var wantRecording = false
    @Volatile private var wantRelease = false
    /** A screen is showing the monitor: without one (and without a recording) the live view is not fetched. */
    @Volatile var watched = false
    private var task: Job? = null
    private var asked: TetherDevice? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == permissionAction) {
                val device = asked ?: return
                asked = null
                val u = device.usb
                if (u != null && !stopping && usb.hasPermission(u)) run(device)
                else {
                    busy = false
                    status = tr(R.string.ui_1031)
                }
            } else {
                refresh()
            }
        }
    }

    init {
        ContextCompat.registerReceiver(
            app, receiver,
            IntentFilter(permissionAction).apply {
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refresh()
        scope.launch {
            library.rolls.collect { projects ->
                if (projectId != null && projects.none { it.id == projectId }) {
                    projectId = null
                    prefs.edit().remove("project").apply()
                    if (connected || busy) notice = tr(R.string.ui_1032)
                }
                val frames = projects.flatMap { it.frames }.associateBy { it.id }
                lastShot = lastShot?.let { frames[it.id] }
            }
        }
        // photographs that had arrived whole when the app last stopped, but were not filed yet
        scope.launch { fileLeftovers() }
    }

    fun refresh() {
        val found = try {
            usb.deviceList.values.filter { it.vendorId == SonyData.VENDOR }.map {
                TetherDevice("Sony " + (SonyData.models[it.productId] ?: it.productName ?: tr(R.string.ui_0293)), it)
            }
        } catch (e: Exception) {
            emptyList()
        }
        devices = if (AppInfo.debug) found + TetherDevice(tr(R.string.ui_1033), null) else found
    }

    fun connect(device: TetherDevice) {
        if (task?.isActive == true || busy) return
        reconnect?.cancel()
        retryCount = 0
        connectSelected(device)
    }

    private fun connectSelected(device: TetherDevice) {
        if (library.rolls.value.none { it.id == projectId }) {
            notice = tr(R.string.ui_1034)
            return
        }
        stopping = false
        busy = true
        val u = device.usb
        if (u == null || usb.hasPermission(u)) {
            run(device)
        } else {
            status = tr(R.string.ui_1035)
            asked = device
            usb.requestPermission(
                u,
                PendingIntent.getBroadcast(
                    app, u.deviceId, Intent(permissionAction).setPackage(app.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    fun disconnect() {
        reconnect?.cancel()
        stopping = true
        wantRelease = false
        asked = null
        wantRecording = false
        if (task?.isActive != true) {
            busy = false
            status = tr(R.string.ui_1036)
        }
    }

    fun pickResolution(value: Int) {
        if (recording || wantRecording) return
        resolution = value
        prefs.edit().putInt("resolution", value).apply()
    }

    fun film(on: Boolean) {
        if (recording || wantRecording) return
        filmOn = on
        prefs.edit().putBoolean("film", on).apply()
    }

    fun burnIn(on: Boolean) {
        burnIn = on
        prefs.edit().putBoolean("burnIn", on).apply()
    }

    fun publicCopy(on: Boolean) {
        publicCopy = on
        prefs.edit().putBoolean("publicCopy", on).apply()
    }

    fun change(next: Look) {
        if (recording || wantRecording) return
        if (next == look) return
        look = next
        prefs.edit().putString("look", next.toJson().toString()).apply()
    }

    fun toggleRecording() {
        if (task?.isActive != true) return
        if (!wantRecording && filmOn) {
            notice = tr(R.string.ui_1037)
        }
        wantRecording = !wantRecording
    }

    /** Presses the camera's shutter button from here. */
    fun release() {
        if (connected && canRelease) wantRelease = true
    }

    private fun run(device: TetherDevice) {
        if (task?.isActive == true) return
        stopping = false
        busy = true
        stale = false
        task = scope.launch(Dispatchers.IO) {
            var camera: TetherCamera? = null
            var recorder: MonitorRecorder? = null
            var videoLut: VideoLut? = null
            var videoLook: Look? = null
            var video: File? = null
            var recordingSince = 0L
            var lastPoll = 0L
            var lastSecond = SystemClock.elapsedRealtime()
            var count = 0
            var missingSince = 0L
            var failed = false
            var connectedAt = 0L

            fun endRecording() {
                val r = recorder
                recorder = null
                wantRecording = false
                recording = false
                videoLut?.close()
                videoLut = null
                videoLook = null
                val f = video
                video = null
                if (r == null) return
                try {
                    r.close()
                } catch (e: Exception) {
                    notice = tr(R.string.ui_1038, (e.message))
                    return
                }
                if (f != null && f.isFile) {
                    try {
                        saveVideo(f)
                        f.delete()
                        notice = tr(R.string.ui_1039, (APP_NAME))
                    } catch (e: Exception) {
                        notice = tr(R.string.ui_1040, (e.message))
                    }
                }
            }

            try {
                status = tr(R.string.ui_1041, (device.name))
                camera = open(device)
                camera.connect()
                model = camera.model
                canRelease = camera.canRelease
                status = tr(R.string.ui_1042, (camera.model))
                if (camera.setupNote.isNotEmpty()) notice = camera.setupNote
                connected = true
                connectedAt = SystemClock.elapsedRealtime()
                busy = false

                while (!stopping) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastPoll >= 500) {
                        val r = try {
                            camera.poll()
                        } catch (e: PtpFailure) {
                            if (e.response == 0x2019) {   // busy: ask again in a moment
                                delay(100)
                                continue
                            }
                            throw e
                        }
                        lastPoll = now
                        readings = r
                        if (camera.hasPhoto()) receive(camera)
                    }
                    if (wantRelease) {
                        wantRelease = false
                        try {
                            camera.release()
                        } catch (e: PtpFailure) {
                            notice = tr(R.string.ui_1043, (e.response.toString(16)))
                        }
                    }
                    if (!wantRecording) endRecording()
                    if (!watched && !wantRecording) {
                        // nobody is looking: only the photographs are waited for
                        delay(200)
                        continue
                    }
                    val raw = camera.liveJpeg()?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                    if (raw == null) {
                        if (missingSince == 0L) missingSince = now
                        if (now - missingSince > 5000) {
                            endRecording()
                            stale = picture != null
                            status = tr(R.string.ui_1044, (camera.model))
                        }
                        delay(80)
                        continue
                    }
                    if (missingSince != 0L) {
                        missingSince = 0L
                        stale = false
                        status = tr(R.string.ui_1042, (camera.model))
                    }
                    val fitted = fit(raw, resolution)
                    if (fitted !== raw) raw.recycle()
                    val shown = if (filmOn && wantRecording) {
                        val current = look
                        if (videoLook != current) {
                            val next = VideoLut.bake(current.order(0L), current.grade(0f))
                            videoLut?.close(); videoLut = next; videoLook = current
                            Journal.i(TAG, next.metadata.toString())
                        }
                        try { checkNotNull(videoLut).render(fitted, current.finish(), current.finishTable()) }
                        finally { fitted.recycle() }
                    } else if (filmOn) developed(fitted) else fitted
                    if (wantRecording && recorder == null) {
                        try {
                            val f = File(incoming, "monitor-${System.currentTimeMillis()}.mp4")
                            recorder = MonitorRecorder(f, shown.width, shown.height)
                            video = f
                            recordingSince = now
                            recording = true
                        } catch (e: Exception) {
                            wantRecording = false
                            notice = tr(R.string.ui_1045, (e.message ?: "这台手机的编码器不可用"))
                        }
                    }
                    if (recorder != null && incoming.usableSpace < 120L * 1024 * 1024) {
                        endRecording()
                        notice = tr(R.string.ui_1046)
                    }
                    recorder?.let {
                        it.frame(shown, if (burnIn) readings.line else null)
                        recordedMs = now - recordingSince
                    }
                    picture = shown.asImageBitmap()
                    count++
                    if (now - lastSecond >= 1000) {
                        fps = count * 1000f / (now - lastSecond)
                        lastSecond = now
                        count = 0
                    }
                    delay(4)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
                Journal.w(TAG, "tether stopped", e)
                status = tr(R.string.ui_1047, (e.message ?: "USB 出错"))
            } finally {
                try {
                    endRecording()
                } catch (e: Exception) {
                    notice = tr(R.string.ui_1048, (e.message))
                }
                runCatching { camera?.finish() }.onFailure { Journal.w(TAG, "camera close failed", it) }
                connected = false
                busy = false
                recording = false
                wantRecording = false
                canRelease = false
                transfer = -1f
                fps = 0f
                stale = picture != null
                readings = Readings()
                if (stopping) status = tr(R.string.ui_1036)
                if (failed && !stopping && device.usb != null) withContext(Dispatchers.Main) {
                    if (connectedAt > 0 && SystemClock.elapsedRealtime() - connectedAt > 20_000) retryCount = 0
                    reconnectAttached(device.usb)
                }
            }
        }
    }

    // Never switch cameras or fire an old shutter request when restoring a session.
    private fun reconnectAttached(previous: UsbDevice) {
        if (stopping || !autoReconnect || projectId == null || retryCount >= 2) return
        val stillAttached = usb.deviceList[previous.deviceName]?.takeIf { it.deviceId == previous.deviceId } ?: return
        if (!usb.hasPermission(stillAttached)) return
        retryCount++
        wantRelease = false
        status = tr(R.string.ui_1049, (retryCount))
        reconnect = scope.launch {
            delay(1500L * retryCount)
            val device = usb.deviceList[previous.deviceName]?.takeIf { it.deviceId == previous.deviceId }
            if (!stopping && autoReconnect && !busy && task?.isActive != true && device != null && usb.hasPermission(device))
                connectSelected(TetherDevice(devices.firstOrNull { it.usb?.deviceId == device.deviceId }?.name ?: "Sony", device))
            else if (!connected && !stopping && !busy) status = tr(R.string.ui_1050)
        }
    }

    private fun open(device: TetherDevice): TetherCamera {
        val u = device.usb
        if (u != null) return SonyCamera(PtpSession(UsbPtpLink(usb, u)), device.name)
        val any = library.rolls.value.firstOrNull { it.id == projectId }?.frames?.firstOrNull { !it.raw }
            ?: library.rolls.value.firstNotNullOfOrNull { roll -> roll.frames.firstOrNull { !it.raw } }
            ?: throw IOException(tr(R.string.ui_1051))
        return DemoCamera(any.file)
    }

    /** The non-recording monitor is a photo preview and uses the full engine. */
    private fun developed(frame: Bitmap): Bitmap {
        val l = look
        val source = if (frame.config == Bitmap.Config.ARGB_8888) frame else frame.copy(Bitmap.Config.ARGB_8888, false).also { frame.recycle() }
        return try {
            FilmEngine.fromBitmap(source).use { linear ->
                FilmEngine.develop(linear, l.photoGrade(), l.order(seed = 1L), l.finish(), l.finishTable(), lane = FilmEngine.PROOF)
            }
        } finally { source.recycle() }
    }

    private suspend fun receive(camera: TetherCamera) {
        // Changing projects while a file is transferring only affects the next photograph.
        val destination = projectId
        val captureLook = look
        val info = camera.photoInfo()
        val wanted = info.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._-]"), "_").take(90)
        val name = wanted.takeIf { n -> KEPT.any { n.endsWith(".$it", ignoreCase = true) } }
            ?: ("TETHER_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + if (info.format == 0xb101) ".ARW" else ".JPG")
        val partial = File(incoming, "${System.nanoTime()}.partial")
        try {
            if (incoming.usableSpace < info.bytes * 2 + 100L * 1024 * 1024) throw IOException(tr(R.string.ui_1052))
            transfer = 0f
            camera.receive(partial, info) { n -> transfer = (n.toFloat() / info.bytes).coerceIn(0f, 1f) }
            // From here on this file may be the only copy there is (a camera set to "computer only" keeps none):
            // it is given its name first, and filed second. If the app stops in between it is filed at the next start.
            val whole = File(incoming, "${System.nanoTime()}_$name")
            // Metadata must never prevent preserving a fully transferred original.
            runCatching {
                destination?.let { File(incoming, whole.name + ".project").writeText(it.toString()) }
                File(incoming, whole.name + ".look").writeText(captureLook.toJson().toString())
            }.onFailure { Journal.w(TAG, "capture metadata could not be persisted", it) }
            if (!partial.renameTo(whole)) throw IOException(tr(R.string.ui_1053))
            file(whole, name, destination, captureLook)
        } finally {
            transfer = -1f
            partial.delete()
        }
    }

    /** Files a received original under its chosen project, retaining that choice across restarts. */
    private suspend fun file(whole: File, name: String, project: Long? = null, capturedLook: Look? = null) {
        val copy = if (publicCopy) File(incoming, "copy-${System.nanoTime()}").also { whole.copyTo(it, overwrite = true) } else null
        val raw = FilmEngine.isRaw(whole.path)
        val destinationFile = File(incoming, whole.name + ".project")
        val lookFile = File(incoming, whole.name + ".look")
        val savedProject = runCatching { destinationFile.readText().trim().toLongOrNull() }.getOrNull()
        val wantedProject = project ?: savedProject ?: projectId
        val destination = wantedProject?.takeIf { id -> library.rolls.value.any { it.id == id } } ?: library.tetherRoll()
        val captureLook = capturedLook ?: runCatching { Look.fromJson(lookFile.readText()) }.getOrElse { look }
        val frame = library.addCapture(whole, name, captureLook, metered = if (raw) null else 0f, roll = destination, keepOnFailure = true, tethered = true)
        if (frame == null) {
            // the library cannot read it, but it is a photograph someone took: it is handed over, never dropped
            copy?.delete()
            notice = try {
                savePublic(whole, name)
                whole.delete()
                tr(R.string.ui_1054, (name), (APP_NAME))
            } catch (e: Exception) {
                val kept = File(File(incoming, "kept").apply { mkdirs() }, name)
                whole.renameTo(kept)
                tr(R.string.ui_1055, (name))
            }
            destinationFile.delete()
            lookFile.delete()
            return
        }
        destinationFile.delete()
        lookFile.delete()
        received++
        // A project may have been removed while its last transfer was being
        // filed. Only live catalogue entries can become shortcuts to the bench.
        lastShot = library.frame(frame.id)
        if (copy != null) {
            try {
                savePublic(copy, name)
                notice = tr(R.string.ui_1056, (name), (APP_NAME))
            } catch (e: Exception) {
                notice = tr(R.string.ui_1057, (name), (e.message))
            } finally {
                copy.delete()
            }
        } else {
            notice = tr(R.string.ui_1058, (name))
        }
    }

    private suspend fun fileLeftovers() = withContext(Dispatchers.IO) {
        val files = incoming.listFiles() ?: return@withContext
        for (f in files) {
            if (f.isDirectory || f.name.endsWith(".project") || f.name.endsWith(".look")) continue
            when {
                f.name.endsWith(".partial") || f.name.startsWith("copy-") -> f.delete()
                f.name.endsWith(".mp4") -> try {
                    saveVideo(f)
                    f.delete()
                } catch (e: Exception) {
                    Journal.w(TAG, "a recording is still waiting to be saved", e)
                }
                else -> file(f, f.name.substringAfter('_'))
            }
        }
        incoming.listFiles { f -> f.name.endsWith(".project") || f.name.endsWith(".look") }?.forEach {
            if (!File(incoming, it.name.substringBeforeLast('.')).exists()) it.delete()
        }
    }

    private fun saveVideo(file: File) {
        if (Build.VERSION.SDK_INT < 29) {
            // Android 8 and 9: the gallery needs a storage permission this app does not ask for
            val dir = File(app.getExternalFilesDir(null), "monitor").apply { mkdirs() }
            file.copyTo(File(dir, file.name), overwrite = true)
            return
        }
        publish(file, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "Movies/${APP_NAME}", file.name, "video/mp4")
    }

    private fun savePublic(file: File, name: String) {
        if (Build.VERSION.SDK_INT < 29) throw IOException(tr(R.string.ui_1059))
        val mime = when (name.substringAfterLast('.').lowercase(Locale.US)) {
            "arw" -> "image/x-sony-arw"
            "dng" -> "image/x-adobe-dng"
            "hif", "heif", "heic" -> "image/heif"
            else -> "image/jpeg"
        }
        publish(file, MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/${APP_NAME}", name, mime)
    }

    private fun publish(file: File, collection: Uri, folder: String, name: String, mime: String) {
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException(tr(R.string.ui_1060))
        try {
            val copied = resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                ?: throw IOException(tr(R.string.ui_1061))
            if (copied != file.length()) throw IOException(tr(R.string.ui_1062))
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) != 1) throw IOException(tr(R.string.ui_1063))
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    companion object {
        private const val TAG = "latent-tether"
        private val KEPT = listOf("arw", "jpg", "jpeg", "hif", "heif", "dng")

        /** Fits a frame into a 16:9 box [resolution] high, never enlarging it; even sizes, as video wants. */
        fun fit(source: Bitmap, resolution: Int): Bitmap {
            val k = minOf(1f, resolution * 16f / 9f / source.width, resolution.toFloat() / source.height)
            val w = ((source.width * k).roundToInt().coerceAtLeast(2)) / 2 * 2
            val h = ((source.height * k).roundToInt().coerceAtLeast(2)) / 2 * 2
            if (w == source.width && h == source.height) return source
            return Bitmap.createScaledBitmap(source, w, h, true)
        }
    }
}
