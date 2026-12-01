package com.spektra.latent.ui.darkroom

import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import com.spektra.latent.LatentApp
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.APP_NAME
import com.spektra.latent.data.Frame
import com.spektra.latent.data.HIGHLIGHT_PREF
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.data.Library
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.PrintJob
import com.spektra.latent.data.Recipes
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Format
import com.spektra.latent.model.Look
import com.spektra.latent.model.CreativeLook
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.BtnSize
import com.spektra.latent.ui.Ctl
import com.spektra.latent.ui.CtlColumn
import com.spektra.latent.ui.FileImage
import com.spektra.latent.ui.GAP
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.GlassPage
import com.spektra.latent.ui.GlassTone
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.GlyphVeil
import com.spektra.latent.ui.Hairline
import com.spektra.latent.ui.Icon
import com.spektra.latent.ui.IconButton
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Lamp
import com.spektra.latent.ui.LampState
import com.spektra.latent.ui.LUT_KIND
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.LocalReducedMotion
import com.spektra.latent.ui.Motion
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.PrintFormatPicker
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.Sheet
import com.spektra.latent.ui.TextEntry
import com.spektra.latent.ui.TopBar
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.ambientOf
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.bottomInset
import com.spektra.latent.ui.glass
import com.spektra.latent.ui.leftInset
import com.spektra.latent.ui.rightInset
import com.spektra.latent.ui.shortName
import com.spektra.latent.ui.softShadow
import com.spektra.latent.ui.topInset
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The places a look can be changed, from scene corrections to the film and enlarger. */
private enum class Step(title: String) { Tone("调节"), Film("胶片"), Creative("创意"), Edge("片边");

    private val sourceTitle = title
    val title: String get() = localizedLabel(sourceTitle)
}

/**
 * The darkroom: what the lab's workbench shows once there is a photograph on
 * it. The photograph stands in the upper part of the screen with the
 * histogram over its foot; under it a strip of the photographs on the bench,
 * and a tray of glass holding the steps of the process, each with its
 * settings as rows.
 *
 * Hold the photograph to see it as it came, without the film; double-tap or
 * pinch to look closer. Printing plays the six steps of the print desk over
 * the photograph, and the strip under it becomes one progress bar.
 *
 * @param frames the photographs on the bench, newest first
 * @param fresh this photograph has only just arrived: it develops into view
 * @param tabs the lab's tabs, for the top capsule
 */
@Composable
fun Darkroom(
    library: Library,
    recipes: Recipes,
    prints: PrintDesk,
    frame: Frame,
    frames: List<Frame>,
    fresh: Boolean,
    onArrived: () -> Unit,
    onFrame: (Long) -> Unit,
    onImport: () -> Unit,
    onRemove: (Long) -> Unit,
    tabs: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val reduced = LocalReducedMotion.current
    val prefs = remember { context.getSharedPreferences("appearance", 0) }

    var step by rememberSaveable {
        mutableStateOf(when (val stored = prefs.getString("step", "Film")) {
            "Date" -> Step.Edge
            "Finish" -> Step.Tone
            "Texture", "Print" -> Step.Film
            else -> runCatching { Step.valueOf(stored ?: "Film") }.getOrDefault(Step.Film)
        })
    }
    fun selectStep(next: Step) {
        step = next
        prefs.edit().putString("step", next.name).apply()
    }
    var filmDetails by rememberSaveable { mutableStateOf<String?>(null) }
    val state = remember(frame.id) { DarkroomState(context, library, frame, scope, initialAdjustmentsOnly = step == Step.Tone) }
    val creativeSources = remember(context) { CreativeSource(context) }
    var composingLayer by remember(frame.id) { mutableStateOf<String?>(null) }
    var importingLayers by remember(frame.id) { mutableStateOf(false) }
    DisposableEffect(state) {
        val host = (context.applicationContext as LatentApp).integrations
        host?.darkroom = state; host?.darkroomFrame = frame.id
        onDispose {
            if (host?.darkroom === state) { host?.darkroom = null; host?.darkroomFrame = null }
            state.dispose()
        }
    }
    LaunchedEffect(frame.look, frame.revision) { state.syncPersisted(frame.look) }
    var collapsed by rememberSaveable { mutableStateOf(false) }
    var histogram by remember { mutableStateOf(prefs.getBoolean("histogram", true)) }
    val editorHost = (context.applicationContext as LatentApp).integrations
    DisposableEffect(state, editorHost) {
        val display: (org.json.JSONObject?) -> org.json.JSONObject = { patch ->
            if (patch != null) {
                require(patch.optString("mode") != "Split" || !patch.has("original")) { tr(R.string.ui_0369) }
                if (patch.has("mode")) state.comparisonMode(ComparisonMode.valueOf(patch.getString("mode")))
                if (patch.has("position")) state.comparisonFraction(patch.getDouble("position").toFloat())
                if (patch.has("original")) {
                    require(state.comparisonMode == ComparisonMode.Hold) { tr(R.string.ui_0370) }
                    state.compare(patch.getBoolean("original"))
                }
                if (patch.has("histogram")) {
                    histogram = patch.getBoolean("histogram")
                    prefs.edit().putBoolean("histogram", histogram).apply()
                }
                if (patch.has("tab")) selectStep(Step.valueOf(patch.getString("tab")))
            }
            org.json.JSONObject().put("photo", frame.id).put("mode", state.comparisonMode.name)
                .put("position", state.comparisonFraction.toDouble()).put("original", state.comparing)
                .put("histogram", histogram).put("tab", step.name)
        }
        editorHost?.showEditor = display
        onDispose { if (editorHost?.showEditor === display) editorHost?.showEditor = null }
    }
    val exportWarning = prefs.getBoolean(HIGHLIGHT_PREF, false)
    var warning by rememberSaveable { mutableStateOf(false) }
    var format by remember { mutableStateOf(PrintFormat.JPEG) }
    var ordering by remember { mutableStateOf(false) }
    var keeping by remember { mutableStateOf(false) }
    val saved by recipes.all.collectAsStateWithLifecycle()
    BackHandler(enabled = collapsed) { collapsed = false }

    // ---- a print of this photograph, and the run that shows it being made
    val job = prints.workbenchJob(frame.id)
    val run = rememberPrintRun(job, pictureReady = state.proof != null || state.failure != null)
    val printing = job != null && run != null && !run.over
    LaunchedEffect(state, step, printing) { state.showAdjustmentsOnly(step == Step.Tone && !printing) }
    LaunchedEffect(state, warning, format, step, printing) {
        state.setHighlightWarning(format.takeIf { warning && step != Step.Tone && !printing })
    }
    LaunchedEffect(state, step, printing) { state.previewActivity(step == Step.Film, printing) }
    LaunchedEffect(job?.id, run?.over) {
        val done = job
        if (run != null && run.over && done != null) {
            if (run.failed == null) {
                val printed = (done.state as? PrintJob.State.Done)?.printed
                if (printed != null) {
                    val size = "${printed.width} × ${printed.height} px"
                    if (printed.inGallery && done.format == PrintFormat.DNG) overlays?.toast(tr(R.string.ui_0371), tr(R.string.ui_0372, (size)))
                    else if (printed.inGallery) overlays?.toast(tr(R.string.ui_0373), size)
                    else overlays?.toast(tr(R.string.ui_0374), tr(R.string.ui_0375, (size)))
                }
            }
            run.acknowledged = true
        }
    }
    // a photograph that has just arrived comes out of the characters
    val veil = remember(frame.id) { Animatable(if (fresh) 0f else 1f) }
    LaunchedEffect(frame.id, fresh) {
        if (fresh) {
            if (!reduced) veil.animateTo(1f, tween(900, easing = LinearEasing)) else veil.snapTo(1f)
            onArrived()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val top = topInset()
        val safe = bottomInset()
        val safeLeft = leftInset()
        val safeRight = rightInset()
        val contentWidth = (maxWidth - safeLeft - safeRight).coerceAtLeast(0.dp)
        val wide = contentWidth >= 840.dp || maxWidth > maxHeight
        val shortWide = wide && maxHeight < 420.dp
        val trayWidth = (contentWidth * (if (shortWide) .34f else .37f)).coerceIn(minOf(240.dp, contentWidth * .42f), 380.dp)
        val trayHeight by animateDpAsState(
            if (collapsed) 84.dp else min(maxHeight.value * .43f, 396f).dp,
            tween(if (reduced) 0 else 500, easing = Motion.Ease), label = "tray",
        )
        // what is left for the photograph and the strip under it
        val stageBottom = if (wide) safe else trayHeight + 14.dp + safe
        val stageRight = if (wide && !collapsed) trayWidth + 20.dp else 0.dp
        val side = if (wide) 12.dp else 16.dp
        val footBottom = if (wide) 14.dp else 2.dp
        val stageTop = if (collapsed) WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 8.dp else top + 2.dp
        val stageFoot = if (collapsed || (shortWide && !printing)) 8.dp else footBottom + 58.dp
        val proof = state.proof

        GlassPage(
            behind = {
                Box(Modifier.fillMaxSize().background(Ink.Bg))
                // the photograph's own light, spilled under the tray so that the glass has something to hold
                Ambient(
                    proof,
                    if (wide) Modifier.align(Alignment.CenterEnd).width(trayWidth + 120.dp).fillMaxHeight()
                    else Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(trayHeight + 90.dp + safe),
                    sideways = wide,
                )
                PhotoStage(
                    state, frame, histogram, printing, run, veil.value, collapsed,
                    warning = warning, format = format,
                    composingLayer = composingLayer?.takeIf { id -> step == Step.Creative && state.look.creative.layers.any { it.id == id } },
                    onExpand = { collapsed = !collapsed },
                    position = "${frames.indexOfFirst { it.id == frame.id } + 1} / ${frames.size}",
                    onPrevious = frames.indexOfFirst { it.id == frame.id }.takeIf { it > 0 }?.let { index -> { state.commit(); onFrame(frames[index - 1].id) } },
                    onNext = frames.indexOfFirst { it.id == frame.id }.takeIf { it >= 0 && it < frames.lastIndex }?.let { index -> { state.commit(); onFrame(frames[index + 1].id) } },
                    onRemove = {
                        state.commit()
                        overlays?.toast(tr(R.string.ui_0376))
                        onRemove(frame.id)
                    },
                    modifier = Modifier
                        .padding(
                            start = safeLeft + side, end = safeRight + stageRight + side,
                            top = stageTop, bottom = stageBottom + stageFoot,
                        )
                        .fillMaxSize(),
                )
            },
            chrome = {
                state.failure?.let {
                    Txt(it, Type.body, Modifier.align(Alignment.Center).padding(32.dp), color = Ink.Dim, maxLines = 4)
                }
                if (!collapsed) TopBar(
                    tabs = tabs,
                    actions = {
                        IconButton(Glyph.Histogram, if (histogram) tr(R.string.ui_0377) else tr(R.string.ui_0378), {
                            histogram = !histogram
                            prefs.edit().putBoolean("histogram", histogram).apply()
                        }, on = histogram)
                        if (step != Step.Tone) IconButton(Glyph.Sun, if (warning) tr(R.string.ui_0379) else tr(R.string.ui_0380), {
                            warning = !warning
                        }, on = warning)
                        Btn(tr(R.string.ui_0381), { ordering = true }, Modifier.padding(horizontal = 2.dp), BtnKind.Key, BtnSize.Bar, enabled = state.ready && !printing)
                    },
                )

                // ---- under the photograph: the bench, and what this photograph is; while a print runs, its progress
                if (!collapsed && (!shortWide || printing)) Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = safeLeft + side, end = safeRight + stageRight + side, bottom = stageBottom + footBottom)
                        .fillMaxWidth()
                        .height(50.dp),
                ) {
                    val bar by animateFloatAsState(if (printing) 1f else 0f, tween(if (reduced) 0 else 300, easing = Motion.Ease), label = "bar")
                    if (bar < 1f) Foot(state, frame, frames, onFrame, onImport, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - bar })
                    if (bar > 0f && run != null) PrintBar(run, Modifier.fillMaxSize().graphicsLayer { alpha = bar })
                }

                // ---- the tray: the steps, and the settings of the step that is open
                val body = remember(step, filmDetails) { ScrollState(0) }
                if (!wide || !collapsed) Box(
                    (if (wide) Modifier.align(Alignment.TopEnd).padding(top = top, end = GAP + safeRight, bottom = GAP + safe).width(trayWidth).fillMaxHeight()
                    else Modifier.align(Alignment.BottomCenter).padding(start = GAP + safeLeft, end = GAP + safeRight, bottom = GAP + safe).fillMaxWidth().height(trayHeight))
                        .graphicsLayer { alpha = if (printing) .5f else 1f }
                        .glass(28.dp, GlassTone.Strong)
                        .pointerInput(Unit) { },
                ) {
                    Column(Modifier.fillMaxSize()) {
                        if (!collapsed || wide) Row(
                            Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(Glyph.Undo, tr(R.string.ui_0382), state::undo, enabled = state.canUndo, size = 40.dp)
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                if (!wide) Grab(false) { collapsed = true }
                                else if (shortWide && !printing) Foot(state, frame, frames, onFrame, onImport, Modifier.height(44.dp).fillMaxWidth(), compact = true)
                            }
                            IconButton(Glyph.Redo, tr(R.string.ui_0383), state::redo, enabled = state.canRedo, size = 40.dp)
                        } else Grab(true) { collapsed = false }
                        Seg(
                            Step.entries.map { Opt(it.name, it.title) }, step.name,
                            { filmDetails = null; selectStep(Step.valueOf(it)); collapsed = false },
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp), style = SegStyle.Workbench, block = true,
                        )
                        Hairline()
                        Column(Modifier.weight(1f).verticalScroll(body).padding(start = TRAY_PAD, end = TRAY_PAD, top = 2.dp, bottom = 20.dp)) {
                            CtlColumn(Modifier.fillMaxWidth()) {
                                when (step) {
                                    Step.Tone -> TonePanel(state)
                                    Step.Film -> {
                                        if (filmDetails == "format") {
                                            FilmFormatControl(state)
                                            Btn(tr(R.string.ui_0384), { filmDetails = null }, size = BtnSize.Small)
                                        } else {
                                            FilmPanel(state, frame, saved, onKeep = { keeping = true }, workbench = true)
                                            if (state.look.lut) {
                                                // a colour table is blended, not printed: its own two controls and no material stages
                                                LutPanel(state)
                                                LutStockNote()
                                            } else {
                                            DetailGroup(tr(R.string.ui_0385), state.look.grain != 100f || state.look.halation != 100f || state.look.interLayer != 100f) { TexturePanel(state) }
                                            DetailGroup(tr(R.string.ui_0386), state.look.scan || state.look.printExposure != 0f || state.look.filterY != 0f ||
                                                state.look.filterM != 0f || state.look.glare != 100f || state.look.whitePoint != Look().whitePoint) { PrintPanel(state, frame) }
                                            }
                                        }
                                    }
                                    Step.Creative -> CreativePanel(state, frame, importingLayers, composingLayer, {
                                        composingLayer = it
                                        if (it != null) { state.compare(false); state.fit() }
                                    }, { uris ->
                                        if (!importingLayers) {
                                            importingLayers = true
                                            scope.launch {
                                                try {
                                                    val available = CreativeLook.MAX_LAYERS - state.look.creative.layers.size
                                                    val report = creativeSources.import(uris, available)
                                                    val current = state.look.creative
                                                    val layers = (current.layers + report.layers).take(CreativeLook.MAX_LAYERS)
                                                    if (layers != current.layers) {
                                                        state.change(state.look.copy(creative = current.copy(layers = layers)))
                                                        state.commit()
                                                    }
                                                    if (report.overflow > 0) overlays?.toast(tr(R.string.ui_0387), tr(R.string.ui_0388))
                                                    if (report.failures.isNotEmpty()) overlays?.toast(tr(R.string.ui_0389), report.failures.joinToString("、"))
                                                } catch (cancelled: CancellationException) { throw cancelled
                                                } catch (failure: Exception) {
                                                    overlays?.toast(tr(R.string.ui_0390), failure.message ?: tr(R.string.ui_0278))
                                                } finally { importingLayers = false }
                                            }
                                        }
                                    }, creativeSources::thumbnail)
                                    Step.Edge -> EdgePanel(state, state.shooting, onFormat = { filmDetails = "format"; selectStep(Step.Film) })
                                }
                            }
                        }
                    }
                    // while a print runs the settings are not to be touched
                    if (printing) Box(Modifier.fillMaxSize().pointerInput(Unit) { })
                }
            },
        )
    }

    // ---- ordering a print
    val native = state.look.frameSize(frame.width, frame.height).max()
    val requested = prefs.getInt("exportEdge", 0)
    val wanted = if (requested <= 0) native else requested.coerceAtMost(native)
    val sizes = remember(native, wanted) { (listOf(2048, 3072, 4096).filter { it < native } + wanted + native).distinct().sorted() }
    var edge by remember(frame.id, wanted) { mutableStateOf(wanted) }
    Sheet(
        ordering, { ordering = false }, title = tr(R.string.ui_0381),
        foot = {
            Btn(tr(R.string.ui_0391), {
                ordering = false
                state.commit()
                state.compare(false)
                state.fit()
                library.frame(frame.id)?.let {
                    prints.order(it, state.look, edge, format, checkHighlights = exportWarning).animation.attached = true
                }
            }, Modifier.weight(1f), BtnKind.Key)
        },
    ) {
        CtlColumn(Modifier.fillMaxWidth()) {
            Ctl(
                tr(R.string.ui_0392), value = tr(R.string.ui_0393),
                note = when {
                    state.look.edge.on && state.look.edge.open -> tr(R.string.ui_0394)
                    state.look.edge.on -> tr(R.string.ui_0395)
                    else -> tr(R.string.ui_0396, (APP_NAME))
                },
            ) {
                Seg(sizes.map { Opt(it.toString(), if (it == native) tr(R.string.ui_0397) else it.toString()) }, edge.toString(), { edge = it.toInt() }, Modifier.fillMaxWidth(), block = true)
            }
            Ctl(tr(R.string.ui_0398)) { PrintFormatPicker(format) { format = it } }
            if (exportWarning) Txt(state.highlights?.label(format) ?: tr(R.string.ui_0399),
                Type.micro, color = Ink.GlassDim, maxLines = 3)
        }
    }

    // ---- recipes: this look kept under a name; a kept one is put on from the row of chips
    var name by remember { mutableStateOf("") }
    Sheet(keeping, { keeping = false }, title = tr(R.string.ui_0400)) {
        Txt(
            tr(R.string.ui_0401),
            Type.micro.copy(lineHeight = 17.6.sp), color = Ink.GlassDim, maxLines = 4,
        )
        Gap(height = 14.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            val keep = {
                val label = name.trim()
                if (label.isNotEmpty()) {
                    state.commit()
                    val look = state.look
                    scope.launch {
                        try {
                            recipes.save(label, look)
                            name = ""
                            overlays?.toast(tr(R.string.ui_0402), tr(R.string.ui_0403, (label)))
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { overlays?.toast(tr(R.string.ui_0814), e.message ?: tr(R.string.ui_0278)) }
                    }
                }
            }
            TextEntry(name, { name = it }, tr(R.string.ui_0815), keep, Modifier.weight(1f))
            Gap(width = 10.dp)
            Btn(tr(R.string.ui_0044), keep, kind = BtnKind.Key, enabled = name.isNotBlank())
        }
        Gap(height = 10.dp)
        if (saved.isEmpty()) Txt(tr(R.string.ui_0816), Type.label, Modifier.padding(vertical = 14.dp), color = Ink.Faint)
        CtlColumn(Modifier.fillMaxWidth()) {
            for (r in saved) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier.weight(1f)
                            .clickable(remember { MutableInteractionSource() }, indication = null) {
                                keeping = false
                                state.change(state.look.withRecipe(r.look))
                                state.commit()
                                overlays?.toast(tr(R.string.ui_0578), r.name)
                            }
                            .padding(vertical = 10.dp),
                    ) {
                        Txt(r.name, Type.body, color = Ink.GlassText)
                        Txt(recipeLine(r.look), Type.numSmall, color = Ink.GlassDim)
                    }
                    IconButton(Glyph.Trash, tr(R.string.ui_0817, (r.name)), { scope.launch { recipes.remove(r.id) } }, tint = Ink.GlassDim)
                }
            }
        }
    }
}

/** A recipe in one line of edge lettering: its film, and what else it carries. */
internal fun recipeLine(look: Look): String {
    val lut = look.lut
    return listOfNotNull(
        shortName(FilmEngine.catalog.film(look.film)?.name ?: look.film),
        LUT_KIND.takeIf { lut },
        Format.of(look.format).label.takeIf { look.format != "135" },
        localizedLabel("片边").takeIf { look.edge.on },
        localizedLabel("日期").takeIf { look.date.on },
    ).joinToString("  ·  ")
}

/** The grip at the top of the tray: folds it away to leave more of the photograph, and brings it back. */
@Composable
private fun Grab(collapsed: Boolean, onClick: () -> Unit) {
    val line = Ink.Line2
    Box(
        Modifier
            .fillMaxWidth()
            .height(20.dp)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .semantics { contentDescription = if (collapsed) tr(R.string.ui_0818) else tr(R.string.ui_0819) }
            .drawBehind {
                val w = 38.dp.toPx()
                drawRoundRect(line, Offset(center.x - w / 2, center.y - 2.dp.toPx()), Size(w, 4.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            },
    )
}

/** Under the photograph: the photographs on the bench (the one being worked on is lit), a way to add one, and what this one is. */
@Composable
private fun Foot(state: DarkroomState, frame: Frame, frames: List<Frame>, onFrame: (Long) -> Unit, onImport: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val accent = Ink.Accent
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            items(frames, key = { it.id }) { f ->
                val on = f.id == frame.id
                Box(
                    Modifier
                        .padding(vertical = 5.dp)
                        .size(42.dp)
                        .graphicsLayer { alpha = if (on) 1f else .5f }
                        .drawBehind { if (on) drawRect(accent, Offset(0f, size.height + 3.dp.toPx()), Size(size.width, 2.dp.toPx())) }
                        .clickable(remember { MutableInteractionSource() }, indication = null) { if (!on) onFrame(f.id) }
                        .semantics { contentDescription = f.name },
                ) {
                    FileImage(f.thumb, Modifier.fillMaxSize())
                }
            }
            item(key = "add") {
                Box(
                    Modifier.size(42.dp).clip(CircleShape).border(1.dp, Ink.Line2, CircleShape)
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onImport)
                        .semantics { contentDescription = tr(R.string.ui_0820) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Glyph.Plus, tint = Ink.Dim, size = 18.dp)
                }
            }
        }
        if (!compact) Column(Modifier.width(132.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(when {
                state.comparing -> tr(R.string.ui_0409)
                state.adjustmentsOnly -> tr(R.string.ui_0821)
                else -> shortName(FilmEngine.catalog.film(state.look.film)?.name ?: state.look.film)
            }, Type.film)
            Txt(if (state.adjustmentsOnly) frame.name else "${Format.of(state.look.format).label} · ${frame.name}", Type.numMicro, align = androidx.compose.ui.text.style.TextAlign.End)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Lamp(if (state.proofing) LampState.On else LampState.Off)
                Txt(when {
                    state.proofing -> if (state.adjustmentsOnly) tr(R.string.ui_0822) else tr(R.string.ui_0823)
                    state.proof != null -> if (state.adjustmentsOnly) tr(R.string.ui_0824) else tr(R.string.ui_0825)
                    else -> tr(R.string.ui_0826)
                }, Type.micro.copy(lineHeight = 14.sp), color = Ink.Faint)
            }
        }
    }
}

/**
 * The photograph, small and out of focus, under the tray. It stays below the
 * frame: the surround of the photograph itself is left neutral.
 */
@Composable
private fun Ambient(proof: ImageBitmap?, modifier: Modifier, sideways: Boolean) {
    val small = remember(proof) { proof?.let { ambientOf(it.asAndroidBitmap(), 24) } }
    val light = Ink.light
    val richer = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.5f) }) }
    val shape = modifier
        .graphicsLayer {
            compositingStrategy = CompositingStrategy.Offscreen
            alpha = if (light) .5f else .62f
        }
        .drawWithContent {
            drawContent()
            drawRect(
                if (sideways) Brush.horizontalGradient(0f to Color.Transparent, .46f to Color.Black)
                else Brush.verticalGradient(0f to Color.Transparent, .46f to Color.Black),
                blendMode = BlendMode.DstIn,
            )
        }
    if (small != null) Image(small, null, shape, contentScale = ContentScale.Crop, alignment = Alignment.BottomCenter, colorFilter = richer, filterQuality = FilterQuality.High)
}
