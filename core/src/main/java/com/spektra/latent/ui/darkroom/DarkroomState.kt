package com.spektra.latent.ui.darkroom

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.spektra.latent.Journal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.spektra.latent.LatentApp
import com.spektra.latent.data.Frame
import com.spektra.latent.data.HighlightCheck
import com.spektra.latent.data.HighlightReport
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Library
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.engine.DevelopCancelled
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LinearImage
import com.spektra.latent.engine.ReferenceMatch
import com.spektra.latent.engine.CubeDraft
import com.spektra.latent.engine.LutProfile
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.gl.Placement
import com.spektra.latent.gl.PhotoPreviewRenderer
import com.spektra.latent.model.Look
import com.spektra.latent.model.CreativeLook
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * One photograph on the bench: its look while it is being worked on, the undo
 * history, where the picture sits on the screen, and its full-engine proof.
 *
 * The look changes on every step of a ruler ([change]); a step becomes an undo
 * entry and is saved only when the ruler comes to rest ([commit]).
 *
 * Interactive views use the shared float proxy and GPU colour cube. A settled,
 * low-priority full-engine proof adds spatial effects without blocking edits.
 */
class DarkroomState(
    context: Context,
    private val library: Library,
    val frame: Frame,
    private val scope: CoroutineScope,
    initialAdjustmentsOnly: Boolean = false,
) : LookHost {
    private val app = context.applicationContext as LatentApp
    private val appearance = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val renderer = PhotoPreviewRenderer(app)
    private val proxies = PhotoProxyStore.get(app)
    private var sourceIdentity = ""
    private var exactJob: Job? = null
    private var warming: Job? = null
    private var urgent = false
    internal var exactRunning by mutableStateOf(false)
        private set
    internal var exactFailed by mutableStateOf(false)
        private set
    private var busy = false
    private var picking = false
    var exact by mutableStateOf(false)
        private set

    override var look by mutableStateOf(frame.look)
        private set
    private var settled = frame.look
    private val undone = ArrayDeque<Look>()
    private val redone = ArrayDeque<Look>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set

    /** A proxy result has been published. Until then the thumbnail stands in. */
    var ready by mutableStateOf(false)
        private set
    /** The adjustment tab shows source corrections independently of the film simulation. */
    var adjustmentsOnly by mutableStateOf(initialAdjustmentsOnly)
        private set
    var failure by mutableStateOf<String?>(null)
        private set
    /** Held down: the picture as it came, without the film. */
    var comparing by mutableStateOf(false)
        private set
    internal var comparisonMode by mutableStateOf(
        runCatching { ComparisonMode.valueOf(appearance.getString("photoComparison", "Hold")!!) }.getOrDefault(ComparisonMode.Hold),
    )
        private set
    internal var comparisonFraction by mutableStateOf(.5f)
        private set
    var placement by mutableStateOf(Placement())
        private set

    /** The engine's small print, including the film edge and date when requested. */
    var proof by mutableStateOf<ImageBitmap?>(null)
        private set
    private data class Decorated(val image: android.graphics.Bitmap, val look: Look, val gate: FloatArray, val quad: FloatArray, val dates: FloatArray)
    @Volatile private var decorated: Decorated? = null
    var highlights by mutableStateOf<HighlightReport?>(null)
        private set
    var highlightOverlay by mutableStateOf<ImageBitmap?>(null)
        private set
    private var warningFormat: PrintFormat? = null

    fun setHighlightWarning(format: PrintFormat?) {
        if (warningFormat == format) return
        warningFormat = format
        highlights = null
        highlightOverlay = null
        cancelExact()
        if (format != null) requestExact() else scheduleExact()
    }

    var proofGate by mutableStateOf(floatArrayOf(0f,0f,1f,0f,1f,1f,0f,1f))
        private set
    var proofSourceQuad by mutableStateOf(PhotoComparison.identity())
        private set
    var proofDateBounds by mutableStateOf(floatArrayOf())
        private set
    var original by mutableStateOf<ImageBitmap?>(null)
        private set

    /** A proof is being made for a look newer than the one [proof] shows. */
    var proofing by mutableStateOf(false)
        private set

    /** What the photograph's file says about how it was taken. */
    val shooting: Shooting by lazy { Shooting.of(frame) }

    private var viewW = 0f
    private var viewH = 0f
    private var saving: Job? = null
    private var loading: Job? = null
    private data class SourceKey(val aspect: String, val lensShading: Boolean, val generation: Long)
    private fun sourceKey(l: Look) = SourceKey(l.aspect, l.lensShading, loadGeneration)
    private val sourceLock = Any()
    @Volatile private var loadedSource: SourceKey? = null
    private var proofSource: LinearImage? = null
    private data class CreativeKey(val source: String, val creative: CreativeLook)
    private val creativeLock = Mutex()
    private var creativeKey: CreativeKey? = null
    private var creativeSource: LinearImage? = null
    @Volatile private var loadGeneration = 0L
    private var proofJob: Job? = null
    // Reference identity distinguishes A -> B -> A, even when StateFlow skips B.
    private class Want(val look: Look, val sharp: Boolean, val adjustmentsOnly: Boolean,
                       val key: SourceKey, val gesture: Long)
    private var gesture = 0L
    private val wants = MutableStateFlow<Want?>(null)
    @Volatile private var disposed = false

    /** Width and height of what is on screen: the proof, or the frame cut to its shape. */
    val shownSize: IntArray
        get() = if (comparing) look.frameSize(frame.width, frame.height)
            else proof?.let { intArrayOf(it.width, it.height) } ?: look.frameSize(frame.width, frame.height)

    init {
        proofJob = scope.launch(Dispatchers.Default) { proofs() }
        load(look)
    }

    /** Acquires the undecorated float source proxy for both GPU and exact proofs. */
    private fun load(l: Look) {
        loading?.cancel()
        val generation = ++loadGeneration
        val key = sourceKey(l)
        loading = scope.launch(Dispatchers.IO) {
            try {
                proxies.acquire(frame, key.aspect, key.lensShading, PREVIEW_EDGE).use { image ->
                    if (disposed || generation != loadGeneration) return@use
                    val small = image.scaled(PROOF_EDGE)
                    synchronized(sourceLock) {
                        if (disposed || generation != loadGeneration) {
                            small.close()
                        } else {
                            proofSource?.close()
                            creativeSource?.close()
                            creativeSource = null
                            creativeKey = null
                            proofSource = small
                            sourceIdentity = "${frame.file.path}:${frame.file.length()}:${frame.file.lastModified()}:$key:$generation"
                            loadedSource = key
                        }
                    }
                    val display = FilmEngine.display(image)
                    main.post {
                        if (!disposed && generation == loadGeneration) {
                            original = display.asImageBitmap()
                            show()
                        } else display.recycle()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                main.post { if (!disposed && generation == loadGeneration) failure = e.message ?: tr(R.string.ui_0404) }
            } catch (e: OutOfMemoryError) {
                main.post { if (!disposed && generation == loadGeneration) failure = tr(R.string.ui_0405) }
            }
        }
    }

    // ---- the look

    fun showAdjustmentsOnly(on: Boolean) {
        if (on == adjustmentsOnly) return
        adjustmentsOnly = on
        comparing = false
        // Do not display a stale film result in the adjustment workspace.
        proof = null
        highlights = null
        highlightOverlay = null
        ready = false
        proofGate = WHOLE_GATE.copyOf()
        proofSourceQuad = PhotoComparison.identity()
        proofDateBounds = floatArrayOf()
        placement = clamp(Placement())
        show()
    }

    override fun change(next: Look) {
        if (next == look) return
        val reshaped = next.aspect != look.aspect
        val reload = reshaped || next.lensShading != look.lensShading
        look = next
        if (reshaped) {
            placement = placement.copy(scale = 1f, panX = 0f, panY = 0f)
        }
        if (reload) load(next)
        show()
    }

    override fun commit() {
        if (look == settled) return
        undone.addLast(settled)
        if (undone.size > 200) undone.removeFirst()
        redone.clear()
        settled = look
        history()
        save()
        wantProof()   // the settled look deserves the sharper proof
    }

    /** The sync preview must read the edit the photographer just saw, not the last debounced revision. */
    internal suspend fun prepareSync(): Boolean {
        if (disposed) return false
        commit()
        val expected = settled
        val pending = saving
        if (pending?.isActive == true) {
            // Keep the scheduled save as a fallback if navigation cancels this coroutine.
            library.saveLook(frame.id, expected)
            pending.cancel()
        }
        return !disposed && look == expected && library.frame(frame.id)?.look == expected
    }

    internal fun syncPersisted(next: Look) {
        // Do not reset a hand edit while its debounced write is in flight.
        if (next == settled || saving?.isActive == true) return
        change(next)
        settled = next
        history()
        wantProof()
    }

    /** Apply a tool edit to the open preview, with the same undo history as a hand edit. */
    internal suspend fun applyToolLook(next: Look) {
        saving?.cancel()
        if (next != settled) {
            undone.addLast(settled)
            if (undone.size > 200) undone.removeFirst()
            redone.clear()
        }
        change(next)
        settled = next
        history()
        library.saveLook(frame.id, next)
        wantProof()
    }

    fun undo() {
        val previous = undone.removeLastOrNull() ?: return
        redone.addLast(settled)
        apply(previous)
    }

    fun redo() {
        val next = redone.removeLastOrNull() ?: return
        undone.addLast(settled)
        apply(next)
    }

    private fun apply(l: Look) {
        val reshaped = l.aspect != look.aspect || l.lensShading != look.lensShading
        settled = l
        look = l
        history()
        if (reshaped) load(l)
        show()
        save()
    }

    private fun history() {
        canUndo = undone.isNotEmpty()
        canRedo = redone.isNotEmpty()
    }

    /** Saved a moment after the last change, on the app's scope: leaving the darkroom does not lose it. */
    private fun save() {
        saving?.cancel()
        val toSave = settled
        saving = app.scope.launch {
            delay(700)
            library.saveLook(frame.id, toSave)
        }
    }

    // ---- where the picture sits

    /** Dimensions are local to the clipped photo viewport, never to the whole screen. */
    fun layout(width: Float, height: Float) {
        if (viewW == width && viewH == height) return
        viewW = width
        viewH = height
        // Rotation and opening/closing the tray both start with the entire photograph visible.
        placement = clamp(Placement())
        show()
    }

    fun transform(centroid: Offset, pan: Offset, zoom: Float) {
        val size = shownSize
        placement = PhotoViewport.transform(
            placement, viewW, viewH, size[0], size[1],
            centroid.x, centroid.y, pan.x, pan.y, zoom,
        )
        show()
    }

    fun transformLayer(id: String, dx: Float, dy: Float, zoom: Float, rotation: Float) {
        val current = look
        val creative = current.creative
        change(current.copy(creative = creative.copy(layers = creative.layers.map { layer ->
            if (id != layer.id) layer else {
                val p = layer.placement
                layer.copy(placement = p.copy(x = (p.x + dx).coerceIn(-1f, 1f), y = (p.y + dy).coerceIn(-1f, 1f),
                    scale = (p.scale * zoom).coerceIn(.25f, 3f), rotation = ((p.rotation + rotation + 540f) % 360f) - 180f))
            }
        })))
    }

    fun fit() {
        placement = Placement()
        show()
    }

    fun toggleZoom(at: Offset) {
        if (placement.scale > 1.01f) {
            fit()
        } else {
            transform(at, Offset.Zero, 3f)
        }
    }

    fun compare(on: Boolean) {
        if (comparing == on) return
        comparing = on
        placement = clamp(placement)
        show()
    }

    internal fun comparisonMode(mode: ComparisonMode) {
        comparisonMode = mode
        appearance.edit().putString("photoComparison", mode.name).apply()
        compare(false)
    }

    internal fun comparisonFraction(fraction: Float) {
        comparisonFraction = PhotoComparison.fraction(fraction)
    }

    /** The picture may be moved only as far as it overflows the space it is fitted into. */
    private fun clamp(p: Placement): Placement {
        val size = shownSize
        return PhotoViewport.clamp(p, viewW, viewH, size[0], size[1])
    }

    private fun show() {
        wantProof()
    }

    /** Give exports priority, but don't leave the stock page on a draft indefinitely. */
    fun previewActivity(pickingStocks: Boolean, exporting: Boolean) {
        if (picking == pickingStocks && busy == exporting) return
        picking = pickingStocks
        busy = exporting
        if (busy) cancelExact() else if (!exactRunning && !exactFailed) scheduleExact()
    }

    private fun rebate(l: Look) = l.rebate(shooting, Library.frameSeed(frame), frame.number)

    private fun wantProof() {
        val l = look
        val key = sourceKey(l)
        val sharp = l == settled
        val old = wants.value
        if (old != null && old.look == l && old.sharp == sharp && old.key == key &&
            old.adjustmentsOnly == adjustmentsOnly) return
        proofing = true
        exact = false
        highlights = null
        highlightOverlay = null
        cancelExact()
        // load() calls show() when the requested proxy is ready. Never block a
        // newer request by polling for a source whose load may have been cancelled.
        if (loadedSource != key) {
            wants.value = null
            return
        }
        if (sharp || old == null || old.sharp || old.key != key || old.adjustmentsOnly != adjustmentsOnly ||
            old.look.film != l.film || old.look.paper != l.paper || old.look.scan != l.scan ||
            old.look.lutTexture.enabled != l.lutTexture.enabled ||
            old.look.format != l.format || old.look.edge != l.edge || old.look.date != l.date) gesture++
        wants.value = Want(l, sharp, adjustmentsOnly, key, gesture)
    }

    // One in flight + one conflated pending request. Debouncing every slider
    // tick with collectLatest used to starve the preview for a whole gesture.
    private suspend fun proofs(): Nothing = wants.collect { want ->
        if (want == null) return@collect
        while (!disposed && wants.value === want) {
            try {
                makeProof(want, want.key)
                break
            } catch (e: DevelopCancelled) {
                currentCoroutineContext().ensureActive()
                delay(24)
            }
        }
    }

    private suspend fun makeProof(want: Want, key: SourceKey) {
        try {
            val l = want.look
            // A pointwise cube would silently drop the spatial controls during a drag.
            // Use one native pass, including the rebate, both while editing and at rest.
            val textured = !want.adjustmentsOnly && l.lutTexture.enabled && l.lut
            val order = l.photoOrder(seed = 0L)
            val cube = if (textured || want.adjustmentsOnly) null else
                PhotoLutCache.ready(order, PhotoLutCache.WORK_SIZE)
                    ?: PhotoLutCache.get(app, order, PhotoLutCache.SAMPLE_SIZE)
            currentCoroutineContext().ensureActive()
            if (wants.value?.gesture != want.gesture) return
            val identity = synchronized(sourceLock) { sourceIdentity }
            val edge = when {
                !want.sharp -> DRAFT_EDGE
                textured -> EXACT_EDGE
                else -> PROOF_EDGE
            }
            val source = inputFor(l, key, edge, want.adjustmentsOnly) ?: return
            val plate = if (textured) source.use {
                currentCoroutineContext().ensureActive()
                if (wants.value?.gesture != want.gesture) return
                developPlate(l, it, FilmEngine.PROOF)
            } else null
            val bitmap = plate?.image ?: source.use {
                // Scene sliders reuse the same composed float proxy and GPU upload.
                renderer.render(it, "$identity:${if (want.adjustmentsOnly) "original" else l.creative}:${it.width}x${it.height}", l, cube,
                    want.adjustmentsOnly, edge)
            }
            val border = if (textured || want.adjustmentsOnly || rebate(l).idle) null else decorated
            // Keep the last rendered rebate/date in place while the GPU updates
            // the photograph inside its existing gate. Exact proof replaces it atomically.
            val compatible = border?.takeIf { !l.edge.open && it.look.aspect == l.aspect && it.look.format == l.format &&
                it.look.edge == l.edge && it.look.date == l.date && it.look.film == l.film }
            val composed = compatible?.let { decorateProxy(bitmap, it) }
            val output = composed ?: bitmap
            if (composed != null) bitmap.recycle()
            var published = false
            try {
                withContext(Dispatchers.Main.immediate) {
                    val latest = wants.value
                    if (disposed || loadedSource != key || latest?.gesture != want.gesture) return@withContext
                    // A frame already in flight may advance the same drag, but
                    // never cross a commit, a source change or a mode change.
                    val borderShown = plate ?: if (composed != null) compatible else null
                    if (plate != null) decorated = plate.takeUnless { rebate(l).idle }
                    proof = output.asImageBitmap()
                    published = true
                    proofGate = borderShown?.gate ?: WHOLE_GATE
                    proofSourceQuad = borderShown?.quad ?: PhotoComparison.identity()
                    proofDateBounds = borderShown?.dates ?: floatArrayOf()
                    ready = true
                    failure = null
                    placement = clamp(placement)
                    if (latest === want) {
                        proofing = false
                        exact = textured && want.sharp
                        scheduleExact()
                    }
                }
            } finally {
                if (!published) output.recycle()
            }
        } catch (e: DevelopCancelled) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (wants.value == want && !disposed) {
                Journal.w(TAG, "no proof", e)
                main.post { if (!disposed && wants.value == want) {
                    proofing = false; failure = e.message ?: tr(R.string.ui_0406)
                } }
            }
        } catch (e: OutOfMemoryError) {
            main.post { if (!disposed && wants.value === want) {
                proofing = false
                failure = tr(R.string.ui_0405)
            } }
        }
    }

    /** Use the composed input, never the displayed print or a previous film. The fit
     * reads the scene before finishing; both review halves include the same finish. */
    internal suspend fun matchProof(l: Look, match: ReferenceMatch? = null, strength: Float = 1f,
                                    beforeFinish: Boolean = false) = withContext(Dispatchers.Default) {
        val finish = if (beforeFinish) Look() else l
        val source = checkNotNull(inputFor(l, sourceKey(l), ReferenceMatch.EDGE, originalOnly = false))
        source.use {
            ReferenceMatch.proof(it, l.photoGrade(), l.exposure, finish.finish(), finish.finishTable(), match, strength)
        }
    }

    internal suspend fun cubeThumbnail(l: Look, cube: CubeDraft, profile: LutProfile) = withContext(Dispatchers.Default) {
        val source = checkNotNull(inputFor(l, sourceKey(l), 144, originalOnly = false))
        source.use { cube.proof(it, l.photoGrade(), l.exposure, l.finish(), l.finishTable(), profile) }
    }

    internal suspend fun cubeProof(l: Look, cube: CubeDraft, profile: LutProfile) = withContext(Dispatchers.Default) {
        val source = checkNotNull(inputFor(l, sourceKey(l), ReferenceMatch.EDGE, originalOnly = false))
        source.use {
            val grade = l.photoGrade(); val finish = l.finish(); val table = l.finishTable()
            ReferenceMatch.proof(it, grade, l.exposure, finish, table) to cube.proof(it, grade, l.exposure, finish, table, profile)
        }
    }

    /** Inspect the input of the curve on a small display proxy, independent of curve output. */
    internal suspend fun curveHistogram(l: Look): Array<IntArray>? = withContext(Dispatchers.Default) {
        val source = inputFor(l, sourceKey(l), 256, originalOnly = true) ?: return@withContext null
        val neutral = Look()
        source.use { image ->
            val display = FilmEngine.adjustPhoto(image, l.grade(0f), neutral.finish(), neutral.finishTable())
            try {
                val pixels = IntArray(display.width * display.height)
                display.getPixels(pixels, 0, display.width, 0, 0, display.width, display.height)
                measureCurveHistogram(pixels)
            } finally { display.recycle() }
        }
    }

    /** Mutations of the proof scheduler, including publication, run on main. */
    fun requestExact() {
        if (disposed || busy || adjustmentsOnly || exactRunning || (exact && !needsInspection())) return
        urgent = true
        scheduleExact()
    }

    private fun needsInspection() = warningFormat != null && highlights == null

    private fun cancelExact() {
        urgent = false
        warming?.cancel()
        exactJob?.cancel()
        if (exactRunning) FilmEngine.cancelProof()
        exactRunning = false
        exactFailed = false
    }

    private fun scheduleExact() {
        val want = wants.value ?: return
        if (disposed || busy || proofing || !want.sharp || want.adjustmentsOnly || exactRunning ||
            (exact && !needsInspection())) return
        val format = warningFormat
        val immediate = urgent
        urgent = false
        exactFailed = false
        exactJob?.cancel()
        exactJob = scope.launch(Dispatchers.Main.immediate) {
            if (!immediate) delay(if (picking && format == null && rebate(want.look).idle) 1100L else 650L)
            exactRunning = true
            try {
                try {
                    renderExact(want, format)
                } catch (_: DevelopCancelled) {
                    // The shared native proof lane may be stopped by a screen
                    // that is closing. Retry once only if we still own this job.
                    delay(48)
                    renderExact(want, format)
                }
                if (want.look.lutTexture.enabled && want.look.lut) return@launch
                // Only subsequent interactive frames use the denser cube.
                // Baking it is never a prerequisite for a full-engine proof.
                warming = scope.launch(Dispatchers.Default) {
                    delay(1000)
                    try {
                        PhotoLutCache.get(app, want.look.photoOrder(0L), PhotoLutCache.WORK_SIZE, interactive = false)
                    } catch (e: CancellationException) { throw e
                    } catch (e: Exception) { Journal.w(TAG, "optional preview cube unavailable", e)
                    } catch (_: OutOfMemoryError) { /* keep using the sample cube */ }
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                ensureActive()
                exactFailed = true
                Journal.w(TAG, "exact proof unavailable; keeping the proxy", e)
            } catch (_: OutOfMemoryError) {
                ensureActive()
                exactFailed = true
            } finally {
                if (isActive) exactRunning = false
            }
        }
    }

    /** Same seed, geometry and finish as export. Compare bypasses *both* grain sources. */
    private fun developPlate(l: Look, copy: LinearImage, lane: Int, format: PrintFormat? = null,
                             inspect: ((com.spektra.latent.data.HighlightMask) -> Unit)? = null,
                             checkpoint: () -> Unit = {}): Decorated {
        val order = l.photoOrder(frame.printSeed, shooting, Library.frameSeed(frame), frame.number)
        val edge = order.rebate
        val gate = edge.pictureGate(copy.width, copy.height)
        val quad = edge.pictureSource(copy.width, copy.height)
        val dates = edge.dateBounds(copy.width, copy.height, l.formatUm / 1000f)
        val bitmap = if (format == null) FilmEngine.develop(copy, l.photoGrade(), order,
            l.finish(), l.finishTable(), lane = lane)
        else FilmEngine.proofFloat(copy, l.photoGrade(), order, l.finish(), l.finishTable()).use { pixels ->
            inspect?.invoke(HighlightCheck.inspect(pixels, format, gate, dates, drawMask = true) { checkpoint() })
            pixels.display(0)
        }
        return Decorated(bitmap, l, gate, quad, dates)
    }

    /** Temporary comparison, never a change to the recipe, preview scheduler or undo stack. */
    internal suspend fun pureLutProof(l: Look): ImageBitmap? = withContext(Dispatchers.Default) {
        if (disposed || !l.lut || !l.lutTexture.enabled) return@withContext null
        val clean = l.copy(lutTexture = LutTexture(true, 0f, 0f, 0f))
        try {
            val source = inputFor(clean, sourceKey(clean), EXACT_EDGE, false) ?: return@withContext null
            source.use {
                ensureActive()
                developPlate(clean, it, FilmEngine.THUMB).image.asImageBitmap()
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Journal.w(TAG, "LUT comparison unavailable", e); null }
        catch (_: OutOfMemoryError) { null }
    }

    private suspend fun renderExact(want: Want, format: PrintFormat?) {
        val l = want.look
        var result: Decorated? = null
        var inspection: com.spektra.latent.data.HighlightMask? = null
        var published = false
        try {
            withContext(Dispatchers.Default) {
                val source = checkNotNull(inputFor(l, want.key, EXACT_EDGE, false))
                source.use { copy ->
                    ensureActive()
                    result = developPlate(l, copy, FilmEngine.PROOF, format, { inspection = it }) { ensureActive() }
                }
            }
            currentCoroutineContext().ensureActive()
            if (disposed || busy || wants.value !== want || loadedSource != want.key || warningFormat != format) return
            val print = checkNotNull(result)
            decorated = if (rebate(l).idle) null else print
            proof = print.image.asImageBitmap()
            proofGate = print.gate
            proofSourceQuad = print.quad
            proofDateBounds = print.dates
            highlights = inspection?.report
            highlightOverlay = inspection?.overlay?.asImageBitmap()
            published = true
            exact = true
            placement = clamp(placement)
        } finally {
            // Also runs if cancellation discards a completed withContext result.
            if (!published) {
                result?.image?.recycle()
                inspection?.overlay?.recycle()
            }
        }
    }

    private fun decorateProxy(photo: android.graphics.Bitmap, border: Decorated): android.graphics.Bitmap? {
        val geometry = PhotoComparison.from(border.quad) ?: return null
        val output = border.image.copy(android.graphics.Bitmap.Config.ARGB_8888, true) ?: return null
        val corners = geometry.printCorners(output.width.toFloat(), output.height.toFloat())
        val matrix = android.graphics.Matrix()
        if (!matrix.setPolyToPoly(geometry.sourceCorners(photo.width, photo.height), 0, corners, 0, 4)) { output.recycle(); return null }
        val canvas = android.graphics.Canvas(output)
        val path = android.graphics.Path().apply {
            moveTo(corners[0], corners[1]); for (i in 1..3) lineTo(corners[i * 2], corners[i * 2 + 1]); close()
        }
        canvas.clipPath(path)
        for (i in 0..border.dates.size - 4 step 4) {
            canvas.clipOutRect(border.dates[i] * output.width, border.dates[i + 1] * output.height,
                border.dates[i + 2] * output.width, border.dates[i + 3] * output.height)
        }
        canvas.drawBitmap(photo, matrix, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG))
        return output
    }

    /** Keeps creative compositing independent of ordinary scene/film slider changes. */
    private suspend fun inputFor(l: Look, key: SourceKey, edge: Int, originalOnly: Boolean): LinearImage? {
        if (originalOnly || !l.creative.active) return synchronized(sourceLock) {
            if (loadedSource == key) proofSource?.scaled(edge) else null
        }
        return creativeLock.withLock {
            val identity = synchronized(sourceLock) { sourceIdentity }
            val wanted = CreativeKey(identity, l.creative)
            val cached = synchronized(sourceLock) {
                val required = minOf(edge, proofSource?.let { maxOf(it.width, it.height) } ?: edge)
                if (loadedSource == key && creativeKey == wanted &&
                    (creativeSource?.let { maxOf(it.width, it.height) } ?: 0) >= required)
                    creativeSource?.scaled(edge) else null
            }
            if (cached != null) return@withLock cached
            val base = synchronized(sourceLock) {
                if (loadedSource == key) proofSource?.scaled(edge) else null
            } ?: return@withLock null
            var prepared: LinearImage? = null
            try {
                prepared = base.use { CreativeSource(app).apply(it, l, edge) }
                currentCoroutineContext().ensureActive()
                synchronized(sourceLock) {
                    if (disposed || loadedSource != key || sourceIdentity != identity) return@synchronized null
                    creativeSource?.close()
                    creativeSource = prepared
                    creativeKey = wanted
                    prepared = null
                    creativeSource?.scaled(edge)
                }
            } finally { prepared?.close() }
        }
    }

    fun dispose() {
        // whatever the ruler was doing when the person left counts as done
        commit()
        disposed = true
        // Flush the pending write, not the difference from the opening snapshot:
        // undo can restore that snapshot after an intermediate edit was persisted.
        if (saving?.isActive == true) {
            saving?.cancel()
            val toSave = settled
            app.scope.launch { library.saveLook(frame.id, toSave) }
        }
        loading?.cancel()
        cancelExact()
        proofJob?.cancel()
        renderer.release()
        // the proof loop may still hold it for a moment: it is closed once that loop has ended
        app.scope.launch(Dispatchers.Default) {
            proofJob?.join()
            exactJob?.join()
            synchronized(sourceLock) {
                proofSource?.close()
                creativeSource?.close()
                creativeSource = null
                creativeKey = null
                proofSource = null
                loadedSource = null
            }
        }
    }

    companion object {
        private const val TAG = "latent-darkroom"
        private val WHOLE_GATE = floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)
        /** Long edge of the picture the preview works on. */
        const val PREVIEW_EDGE = 1280
        /** Long edge of the picture a settled proof is made from, and of one made while a ruler is moving. */
        const val PROOF_EDGE = 1280
        const val DRAFT_EDGE = 720
        const val EXACT_EDGE = 960
        const val MAX_ZOOM = 8f
    }
}
