package com.spektra.latent.ui.table

import com.spektra.latent.integration.FilinControl
import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import com.spektra.latent.integration.FilinBackHandler
import androidx.annotation.RequiresApi
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import com.spektra.latent.Journal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.core.view.WindowCompat
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.LatentApp
import com.spektra.latent.data.Frame
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.data.Decoder
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.StripMode
import com.spektra.latent.model.Shooting
import com.spektra.latent.data.Library
import com.spektra.latent.data.LightTableStore
import com.spektra.latent.data.Loupe
import com.spektra.latent.data.Placement
import com.spektra.latent.data.TableDoc
import com.spektra.latent.data.PrintStorage
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.SavedPrint
import com.spektra.latent.model.Choice
import com.spektra.latent.ui.*
import com.spektra.latent.ui.darkroom.TRAY_PAD
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import com.spektra.latent.ui.FileImage
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.GlyphField
import com.spektra.latent.ui.GlyphSubject
import com.spektra.latent.ui.Icon
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Notice
import com.spektra.latent.ui.Ruler
import com.spektra.latent.ui.SettingRow
import com.spektra.latent.ui.Sheet
import com.spektra.latent.ui.TextEntry
import com.spektra.latent.ui.Toggle
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.pressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private val EXPORT_RATIOS=listOf(Choice("free","外接矩形"),Choice("1:1","1:1"),Choice("4:5","4:5"),Choice("3:2","3:2"),Choice("16:9","16:9"),Choice("9:16","9:16"))
private fun exportRatio(id:String):Float? {
    val pair=id.split(':')
    if(pair.size!=2)return null
    val numerator=pair[0].toFloatOrNull()?:return null
    val denominator=pair[1].toFloatOrNull()?:return null
    return (numerator/denominator).takeIf {it.isFinite() && it>0f}
}

private val LAMPS = listOf(
    Choice("3200", "钨丝灯 3200K"), Choice("4000", "暖白 4000K"), Choice("5000", "观片标准 5000K"),
    Choice("5500", "日光 5500K"), Choice("6500", "D65 6500K"),
)

/** What a finger landed on. */
private class Target(val id: Long, val loupe: Boolean, val locked: Boolean, val handle: Int = 0, val centre: Offset = Offset.Zero)

/**
 * The light table: a lit surface without edges. Photographs from the library
 * are laid out on it, moved, turned and sized; a loupe stands on them; the
 * lamp behind can be warmer, cooler, dimmer or off. What is seen can be saved
 * as a picture.
 */
private enum class TableImport { Loose, Strip }
private const val ROLL_ID = -1L // temporary placement, outside the persisted photo and loupe IDs
internal class RollViewState {
    var negative by mutableStateOf(false)
    var pose by mutableStateOf<Placement?>(null)
    var geometryWidth by mutableIntStateOf(0)
}

@Composable
internal fun TableScreen(
    library: Library, store: LightTableStore, recipes: Recipes,
    onOpen: (Long) -> Unit, onStrip: (List<Long>) -> Unit,
    strip: FilmStrip?, stripSession: Int, rollState: RollViewState, onStripChange: (FilmStrip) -> Unit,
    onStripClose: () -> Unit, onStripExport: (PrintFormat) -> Unit,
    continuePicking: List<Long>? = null, onPickedUp: () -> Unit = {},
) {
    val context = LocalContext.current
    val app = context.applicationContext as LatentApp
    val reduced = LocalReducedMotion.current || animationsOff(context)
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current.density
    val prefs = remember { context.getSharedPreferences("table", Context.MODE_PRIVATE) }
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val frames = remember(rolls) { rolls.flatMap { it.frames }.associateBy { it.id } }

    var doc by remember { mutableStateOf(TableDoc()) }
    var loaded by remember { mutableStateOf(false) }
    val undone = remember { ArrayDeque<TableDoc>() }
    val redone = remember { ArrayDeque<TableDoc>() }
    var history by remember { mutableIntStateOf(0) }     // changes whenever the two stacks do
    var view by remember { mutableStateOf(View()) }
    var fitted by remember { mutableStateOf(false) }
    var lamp by remember {
        mutableStateOf(Lamp(prefs.getBoolean("on", true), prefs.getFloat("kelvin", 5000f), prefs.getFloat("level", 0.9f)))
    }
    var ratio by remember { mutableStateOf(prefs.getString("exportRatio","free").takeIf { id->EXPORT_RATIOS.any{it.wire==id} }?:"free") }
    var snap by remember { mutableStateOf(prefs.getBoolean("snap", false)) }
    var selectedPhoto by remember { mutableStateOf<Long?>(null) }
    var selectedLoupe by remember { mutableStateOf<Long?>(null) }
    var delta by remember { mutableStateOf<Delta?>(null) }
    var guides by remember { mutableStateOf<List<Guide>>(emptyList()) }
    var panel by remember { mutableStateOf<String?>(null) }   // "lamp" | "turn"
    var hud by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var importMode by rememberSaveable { mutableStateOf(TableImport.Loose) }
    var importing by remember { mutableStateOf(false) }
    var picked by rememberSaveable { mutableStateOf(emptyList<Long>()) }
    LaunchedEffect(continuePicking) {
        if (continuePicking != null) {
            picked = continuePicking
            picking = true
            onPickedUp()
        }
    }
    var exporting by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf<Job?>(null) }
    var gliding by remember { mutableStateOf<Job?>(null) }

    val preview = strip?.let { rememberStripPreview(it, frames, stripSession) }
    val negative = rollState.negative
    var editingRoll by remember(stripSession) { mutableStateOf(false) }
    var exportingRoll by remember(stripSession) { mutableStateOf(false) }
    var rowCountInput by remember(stripSession) { mutableStateOf<String?>(null) }
    val roll = if (preview != null) rollState.pose?.let { TableRoll(it, preview, negative) } else null
    val currentRoll by rememberUpdatedState(roll)
    val rollVisible = strip != null
    val currentRollVisible by rememberUpdatedState(rollVisible)
    val topPad = topInset().value * density
    val bottomPad = bottomInset().value * density
    val leftPad = (leftInset()).value * density
    val rightPad = rightInset().value * density

    // ---- the pictures: the thumbnail at once, then a larger copy as each is made
    val images = remember { mutableStateMapOf<Long, ImageBitmap>() }
    val imageOf = remember { HashMap<Long, String>() }
    val shape: Shapes = { id ->
        images[id]?.let { it.height.toFloat() / it.width }
            ?: frames[id]?.let { f -> f.look.frameSize(f.width, f.height).let { it[1].toFloat() / it[0] } }
            ?: 0.667f
    }
    LaunchedEffect(doc.placements.map { it.frameId }.toSet(), frames) {
        for (id in doc.placements.map { it.frameId }.toSet()) {
            val frame = frames[id] ?: continue
            val key = frame.thumb.path
            if (imageOf[id] == key) continue
            withContext(Dispatchers.IO) {
                if (imageOf[id] == null) BitmapFactory.decodeFile(frame.thumb.path)?.let { images[id] = it.asImageBitmap() }
                library.proxy(frame)?.let { file -> BitmapFactory.decodeFile(file.path)?.let { images[id] = it.asImageBitmap() } }
            }
            imageOf[id] = key
        }
    }

    // ---- the document
    fun keep(next: TableDoc) {
        saving?.cancel()
        saving = app.scope.launch {
            delay(500)
            store.save(next)
        }
    }

    fun commit(next: TableDoc) {
        if (next == doc) return
        undone.addLast(doc)
        if (undone.size > 100) undone.removeFirst()
        redone.clear()
        doc = next
        history++
        keep(next)
    }

    fun step(from: ArrayDeque<TableDoc>, to: ArrayDeque<TableDoc>) {
        val next = from.removeLastOrNull() ?: return
        to.addLast(doc)
        doc = next
        if (doc.placements.none { it.id == selectedPhoto }) selectedPhoto = null
        if (doc.loupes.none { it.id == selectedLoupe }) selectedLoupe = null
        history++
        keep(next)
    }

    fun select(photo: Long?, loupe: Long?) {
        selectedPhoto = photo
        selectedLoupe = loupe
        if (photo == null && panel == "turn") panel = null
    }

    LaunchedEffect(Unit) {
        doc = store.load()
        loaded = true
    }
    // a frame deleted from the library is taken off the table as well
    LaunchedEffect(loaded, frames) {
        if (loaded && rolls.isNotEmpty() || loaded && doc.placements.isNotEmpty() && library.rolls.value.isEmpty()) {
            val alive = doc.placements.filter { it.frameId in frames }
            if (alive.size != doc.placements.size) {
                doc = doc.copy(placements = alive)
                keep(doc)
            }
        }
    }

    // ---- the window onto the table
    fun fit(animate: Boolean = true, rollToFit: TableRoll? = currentRoll) {
        val b = rollToFit?.let { it.pose.outline(it.height) } ?: exportBounds(doc, shape, exportRatio(ratio))
        if (b == null || size.width == 0 || size.height == 0) {
            view = View()
            return
        }
        val padTop = topPad + 20f * density
        val padBottom = bottomPad + (if (rollToFit != null) 153f else 143f) * density
        val scale = min((size.width - leftPad - rightPad - 40f * density).coerceAtLeast(size.width / 3f) / b.width,
            (size.height - padTop - padBottom).coerceAtLeast(size.height / 4f) / b.height).coerceIn(.008f, 4f)
        val target = View(-b.center.x * scale + (leftPad - rightPad) / 2, -b.center.y * scale + (padTop - padBottom) / 2, scale)
        gliding?.cancel()
        if (!animate || reduced) {
            view = target
            return
        }
        val from = view
        gliding = scope.launch {
            val t0 = withFrameNanos { it }
            while (true) {
                val k = ((withFrameNanos { it } - t0) / 420e6f).coerceAtMost(1f)
                val e = 1f - (1f - k).pow(3)
                view = View(from.x + (target.x - from.x) * e, from.y + (target.y - from.y) * e, from.s * (target.s / from.s).pow(e))
                if (k >= 1f) break
            }
        }
    }
    LaunchedEffect(loaded, size, images.size, rollVisible) {
        if (loaded && !rollVisible && !fitted && size.width > 0 && (doc.placements.isEmpty() || images.isNotEmpty())) {
            fit(false, rollToFit = null)
            fitted = true
        }
    }
    LaunchedEffect(stripSession, loaded, preview?.layout, size, leftPad, rightPad, topPad, bottomPad) {
        if (!loaded || size.width == 0 || size.height == 0) return@LaunchedEffect
        if (preview == null) {
            if (rollState.pose != null) {
                select(null, null)
                rollState.pose = null
                rollState.geometryWidth = 0
                fit(false, rollToFit = null)
            }
            return@LaunchedEffect
        }
        val width = preview.layout.width
        val pose = rollState.pose?.let {
            if (rollState.geometryWidth > 0) it.copy(w = (it.w * width / rollState.geometryWidth).coerceIn(60f, 20000f)) else it
        } ?: run {
            val b = exportBounds(doc, shape)
            val w = (width / preview.layout.pixelScale * 6f).coerceIn(60f, 20000f)
            select(null, null)
            panel = null
            Placement(ROLL_ID, ROLL_ID, b?.let { it.right + w / 2 + 40f } ?: 0f, b?.center?.y ?: 0f, w)
        }
        rollState.pose = pose
        rollState.geometryWidth = width
        fit(false, TableRoll(pose, preview, negative))
    }
    LaunchedEffect(hud) {
        if (hud != null) {
            delay(700)
            hud = null
        }
    }
    fun centre() = Offset(-view.x / view.s, -view.y / view.s)
    fun toTable(p: Offset) = Offset((p.x - size.width / 2f - view.x) / view.s, (p.y - size.height / 2f - view.y) / view.s)
    fun toScreen(p: Offset) = Offset(size.width / 2f + view.x + p.x * view.s, size.height / 2f + view.y + p.y * view.s)

    FilinBackHandler(enabled = panel != null || selectedPhoto != null || selectedLoupe != null) {
        if (panel != null) panel = null else select(null, null)
    }

    val glass = remember { lensShader() }
    fun save() {
        if (exporting || doc.placements.isEmpty()) return
        exporting = true
        val document = doc
        val lighting = lamp
        val aspect = exportRatio(ratio)
        app.scope.launch {
            try {
                val saved = export(context, document, frames, shape, lighting, glass != null, aspect)
                if (!saved.saved.inGallery) {
                    runCatching {
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg")
                            .putExtra(Intent.EXTRA_STREAM, saved.saved.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), tr(R.string.ui_0685)))
                    }.onFailure { Journal.w("latent-table", "composition saved; share panel unavailable", it) }
                }
                notice = tr(R.string.ui_0686, (if (saved.saved.inGallery) tr(R.string.ui_0687) else tr(R.string.ui_0688)), (saved.width), (saved.height))
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                notice = tr(R.string.ui_0689)
            } catch (e: Exception) {
                notice = tr(R.string.ui_0690, (e.message ?: tr(R.string.ui_0691)))
            } finally {
                exporting = false
            }
        }
    }
    val shown = doc.with(delta)
    val scene = Scene(
        shown, view, lamp, { images[it] }, shape, marks = true,
        selectedPhoto = selectedPhoto, selectedLoupe = selectedLoupe, guides = guides,
        plainLoupes = glass == null,
        roll = roll?.let { TableRoll(it.pose.with(delta), it.preview, it.negative) },
    )
    // the table's lamp is this page's theme: over a lit table the glass is light, over a dark one dark
    PageScheme(light = lamp.on)

    GlassPage(
        modifier = Modifier.onSizeChanged { size = it },
        behind = {
        Box(Modifier.fillMaxSize().background(lampColour(lamp)))
        Canvas(
            Modifier
                .fillMaxSize()
                .then(if (strip != null && preview != null) Modifier.semantics {
                    contentDescription = tr(R.string.ui_0692, (if (negative) tr(R.string.ui_0693) else tr(R.string.ui_0694)), (strip.frames.size), (preview.layout.rows), (preview.layout.columns))
                } else Modifier)
                .then(if (Build.VERSION.SDK_INT >= 33 && glass != null) Modifier.lenses(glass as RuntimeShader) { scene } else Modifier)
                .pointerInput(leftPad, rightPad, topPad, bottomPad) {
                    var lastTap = 0L
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        gliding?.cancel()
                        val start = down.position
                        // what is under the finger: a handle of the selected photograph, a loupe, a photograph, or the table
                        var target: Target? = null
                        fun objectAt(id: Long?) = if (id == ROLL_ID) currentRoll?.pose else doc.placements.firstOrNull { it.id == id }
                        fun objectHeight(p: Placement) = if (p.id == ROLL_ID) currentRoll?.height ?: p.w else p.w * shape(p.frameId)
                        objectAt(selectedPhoto)?.takeUnless { it.locked }?.let { p ->
                            val h = objectHeight(p)
                            val off = 7f * density / view.s
                            val turn = toScreen(local(p, 0f, -h / 2 - off - HANDLE_STEM * density / view.s))
                            val grow = toScreen(local(p, p.w / 2 + off, h / 2 + off))
                            val middle = toScreen(Offset(p.cx, p.cy))
                            if ((start - turn).getDistance() < 26f * density) target = Target(p.id, false, false, 1, middle)
                            else if ((start - grow).getDistance() < 26f * density) target = Target(p.id, false, false, 2, middle)
                        }
                        if (target == null) {
                            val at = toTable(start)
                            val l = hitLoupe(doc, at.x, at.y)
                            val p = if (l != null) null else {
                                currentRoll?.let { r -> r.pose.takeIf { it.contains(at, r.height) } }
                                    ?: hitPhoto(doc, shape, at.x, at.y)
                            }
                            target = if (l != null) Target(l.id, true, false) else if (p != null) Target(p.id, false, p.locked) else null
                        }
                        val t = target
                        var moved = false
                        var raw = Delta(t?.id ?: 0L, t?.loupe ?: false)
                        var pinch: FloatArray? = null      // distance, angle, centroid x, y at the moment the second finger came down
                        var pinchRaw = raw
                        var pinchView = view
                        var velocity = Offset.Zero
                        var lastAngle = Float.NaN
                        var caught: String? = null

                        fun publish(d: Delta) {
                            if (t == null) return
                            if (snap && t.handle == 0 && t.id != ROLL_ID) {
                                val (settled, lines) = magnet(doc, shape, d, view)
                                val now = if (settled.dx != d.dx || settled.dy != d.dy) "${settled.dx.roundToInt()},${settled.dy.roundToInt()}" else null
                                if (now != null && now != caught) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                caught = now
                                delta = settled
                                guides = lines
                            } else {
                                delta = d
                            }
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break
                            if (pressed.size == 1) {
                                pinch = null
                                val c = pressed[0]
                                val step = c.position - c.previousPosition
                                if (!moved && (c.position - start).getDistance() < 5f * density) continue
                                moved = true
                                velocity = velocity * 0.7f + step * 0.3f
                                if (t != null && t.handle != 0) {
                                    val p = objectAt(t.id) ?: continue
                                    if (t.handle == 1) {
                                        val a0 = atan2(start.y - t.centre.y, start.x - t.centre.x)
                                        val a1 = atan2(c.position.y - t.centre.y, c.position.x - t.centre.x)
                                        val to = snapAngle(p.rot + (a1 - a0) * 180f / Math.PI.toFloat())
                                        if (to % ANGLE_SNAP == 0f && to != lastAngle) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        lastAngle = to
                                        raw = raw.copy(rotation = to - p.rot)
                                        hud = "${normAngle(to).roundToInt()}°"
                                    } else {
                                        val f = (c.position - t.centre).getDistance() / max(8f, (start - t.centre).getDistance())
                                        raw = raw.copy(factor = f)
                                        hud = "${(f * 100).roundToInt()}%"
                                    }
                                    publish(raw)
                                } else if (t != null && !t.locked) {
                                    raw = raw.copy(dx = raw.dx + step.x / view.s, dy = raw.dy + step.y / view.s)
                                    publish(raw)
                                } else {
                                    view = view.copy(x = view.x + step.x, y = view.y + step.y)
                                }
                            } else {
                                val a = pressed[0].position
                                val b = pressed[1].position
                                val distance = (a - b).getDistance().coerceAtLeast(1f)
                                val angle = atan2(b.y - a.y, b.x - a.x)
                                val mid = (a + b) / 2f
                                val p0 = pinch ?: floatArrayOf(distance, angle, mid.x, mid.y).also {
                                    pinch = it
                                    pinchRaw = raw
                                    pinchView = view
                                    moved = true
                                }
                                if (t != null && !t.locked && t.handle == 0) {
                                    // two fingers on a photograph size and turn it; on a loupe they size it
                                    var rotation = if (t.loupe) 0f else pinchRaw.rotation + (angle - p0[1]) * 180f / Math.PI.toFloat()
                                    objectAt(t.id.takeUnless { t.loupe })?.let { p ->
                                        val to = snapAngle(p.rot + rotation)
                                        rotation = to - p.rot
                                        hud = "${normAngle(to).roundToInt()}°"
                                    }
                                    raw = pinchRaw.copy(
                                        factor = pinchRaw.factor * distance / p0[0], rotation = rotation,
                                        dx = pinchRaw.dx + (mid.x - p0[2]) / view.s, dy = pinchRaw.dy + (mid.y - p0[3]) / view.s,
                                    )
                                    publish(raw)
                                } else if (t == null || t.locked) {
                                    // two fingers on the table move closer or further, about the point between them
                                    val s = (pinchView.s * distance / p0[0]).coerceIn(if (currentRollVisible) .008f else .03f, 6f)
                                    val k = s / pinchView.s
                                    val ox = p0[2] - size.width / 2f
                                    val oy = p0[3] - size.height / 2f
                                    view = View(ox - (ox - pinchView.x) * k + (mid.x - p0[2]), oy - (oy - pinchView.y) * k + (mid.y - p0[3]), s)
                                    hud = "${(s * 100).roundToInt()}%"
                                }
                            }
                            event.changes.forEach { it.consume() }
                        }

                        guides = emptyList()
                        if (!moved) {
                            if (t != null && t.handle != 0) return@awaitEachGesture
                            val now = System.currentTimeMillis()
                            if (t == null && now - lastTap < 300) {
                                lastTap = 0
                                fit()
                                return@awaitEachGesture
                            }
                            lastTap = now
                            if (t == null) select(null, null) else if (t.loupe) select(null, t.id) else select(t.id, null)
                            return@awaitEachGesture
                        }
                        val d = delta
                        delta = null
                        if (t != null && !t.locked && d != null) {
                            if (t.loupe) select(null, t.id) else select(t.id, null)
                            if (t.id == ROLL_ID) rollState.pose = rollState.pose?.with(d) else commit(doc.with(d))
                        } else if (t == null && velocity.getDistance() > 2f) {
                            // let go while moving, the table coasts a little
                            var v = Offset(velocity.x.coerceIn(-40f * density, 40f * density), velocity.y.coerceIn(-40f * density, 40f * density))
                            gliding = scope.launch {
                                while (v.getDistance() > 0.4f) {
                                    withFrameNanos { }
                                    v *= 0.92f
                                    view = view.copy(x = view.x + v.x, y = view.y + v.y)
                                }
                            }
                        }
                    }
                },
        ) {
            drawTable(scene)
        }
        if (!rollVisible) exportBounds(shown,shape,exportRatio(ratio))?.let { region ->
            val start=toScreen(region.topLeft)
            val width=region.width*view.s
            val height=region.height*view.s
            Canvas(Modifier.fillMaxSize()) {
                val stroke=if(lamp.on)Color.Black.copy(alpha=.35f) else Color.White.copy(alpha=.5f)
                drawRect(stroke,start,Size(width,height),style=Stroke(1.dp.toPx(),pathEffect=PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(),5.dp.toPx()))))
            }
            Txt(tr(R.string.ui_0695, (EXPORT_RATIOS.first{it.wire==ratio}.label)),Type.micro,
                Modifier.offset { IntOffset(start.x.roundToInt(),(start.y-21*density).roundToInt()) },
                color=if(lamp.on)Color.Black.copy(alpha=.55f) else Color.White.copy(alpha=.7f))
        }

        // ---- nothing on the table yet
        if (loaded && doc.placements.isEmpty() && !rollVisible) {
            val grain = if (lamp.on) Color.Black.copy(alpha = .5f) else Color.White.copy(alpha = .5f)
            GlyphField(GlyphSubject.Room, Modifier.fillMaxSize(), noise = .14f, ink = grain, hot = grain)
        }
        },
        chrome = {
        val onTable = if (lamp.on) Color(0xFF17150F) else Ink.OnPhoto
        if (loaded && doc.placements.isEmpty() && !rollVisible) {
            Column(Modifier.align(Alignment.Center).padding(start = 40.dp + leftInset(), end = 40.dp + rightInset(), bottom = 80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(tr(R.string.ui_0696), Type.h1, color = onTable)
                Gap(height = 10.dp)
                Txt(
                    tr(R.string.ui_0697), Type.body.copy(lineHeight = 24.5.sp),
                    color = onTable.copy(alpha = .7f), maxLines = 3, align = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Gap(height = 22.dp)
                Btn(tr(R.string.ui_0698), { picked = emptyList(); picking = true }, kind = BtnKind.Key, icon = Glyph.Plus)
                if (frames.isEmpty()) {
                    Gap(height = 10.dp)
                    Txt(tr(R.string.ui_0699), Type.micro, color = onTable.copy(alpha = .6f))
                }
            }
        }

        // ---- top: where this is, undo, saving a picture of it
        TopBar(
            title = tr(R.string.ui_0700),
            sub = if (strip != null) tr(R.string.ui_0701, (strip.frames.size)) else if (doc.placements.isEmpty()) "" else tr(R.string.ui_0702, (doc.placements.size)),
            actions = {
                if (strip != null) {
                    IconButton(Glyph.Close, tr(R.string.ui_0703), onStripClose)
                    IconButton(Glyph.Settings, tr(R.string.ui_0704), { editingRoll = true })
                    BarSep()
                    IconButton(Glyph.Share, tr(R.string.ui_0705), { exportingRoll = true }, enabled = preview?.missing == false)
                } else {
                    history.let { IconButton(Glyph.Undo, tr(R.string.ui_0382), { step(undone, redone) }, enabled = undone.isNotEmpty()) }
                    history.let { IconButton(Glyph.Redo, tr(R.string.ui_0383), { step(redone, undone) }, enabled = redone.isNotEmpty()) }
                    val ids = doc.placements.map { it.frameId }.distinct().filter(frames::containsKey)
                    IconButton(Glyph.Film, tr(R.string.ui_0706), {
                        if (ids.size in 2..FilmStrip.MAX_FRAMES) onStrip(ids)
                        else { picked = ids; picking = true }
                    })
                    BarSep()
                    IconButton(Glyph.Share, if (exporting) tr(R.string.ui_0707) else tr(R.string.ui_0708), { save() }, enabled = !exporting && doc.placements.isNotEmpty())
                }
            },
        )
        if (strip != null && preview != null && (preview.pending > 0 || preview.missing || preview.unavailable > 0)) {
            val status = when {
                preview.missing -> tr(R.string.ui_0709)
                preview.pending > 0 -> tr(R.string.ui_0710, (preview.ready), (strip.frames.size))
                else -> tr(R.string.ui_0711, (preview.unavailable))
            }
            Box(Modifier.align(Alignment.TopCenter).padding(start = leftInset(), top = topInset())
                .glass(15.dp, GlassTone.Thin, shadow = false).padding(horizontal = 12.dp, vertical = 5.dp)) {
                Txt(status, Type.micro, color = Ink.GlassText)
            }
        }
        hud?.let {
            Box(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(start = leftInset(), top = GAP + 54.dp + 10.dp)
                    .glass(15.dp, GlassTone.Thin, shadow = false).padding(horizontal = 12.dp, vertical = 5.dp),
            ) { Txt(it, Type.num, color = Ink.GlassText) }
        }

        // ---- bottom: what can be done with the thing that is chosen, a panel for what is being set, and the tools
            Column(
                Modifier.align(Alignment.BottomCenter).padding(start = GAP + leftInset(), end = GAP + rightInset(), bottom = GAP + bottomInset()).widthIn(max = LocalScale.current.tray).fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
            val photo = doc.placements.firstOrNull { it.id == selectedPhoto }
            val loupe = doc.loupes.firstOrNull { it.id == selectedLoupe }
            if (photo != null || loupe != null) {
                Row(Modifier.glass(27.dp, shadow = false).height(54.dp).padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (photo != null) {
                        IconButton(Glyph.Front, tr(R.string.ui_0712), {
                            commit(doc.copy(placements = doc.placements.map { if (it.id == photo.id) it.copy(z = (doc.placements.maxOf { p -> p.z }) + 1) else it }))
                        })
                        IconButton(Glyph.Lock, if (photo.locked) tr(R.string.ui_0713) else tr(R.string.ui_0714), {
                            commit(doc.copy(placements = doc.placements.map { if (it.id == photo.id) it.copy(locked = !it.locked) else it }))
                        }, on = photo.locked)
                        IconButton(Glyph.Turn, tr(R.string.ui_0350), { panel = if (panel == "turn") null else "turn" }, enabled = !photo.locked, on = panel == "turn")
                        IconButton(Glyph.Darkroom, tr(R.string.ui_0715), { onOpen(photo.frameId) })
                        BarSep()
                        IconButton(Glyph.Trash, tr(R.string.ui_0716), {
                            select(null, null)
                            commit(doc.copy(placements = doc.placements.filter { it.id != photo.id }))
                        }, tint = Ink.Rec)
                    } else if (loupe != null) {
                        IconButton(Glyph.Trash, tr(R.string.ui_0717), {
                            select(null, null)
                            commit(doc.copy(loupes = doc.loupes.filter { it.id != loupe.id }))
                        }, tint = Ink.Rec)
                        IconButton(Glyph.Check, tr(R.string.ui_0718), { select(null, null) })
                    }
                }
            }
            when {
                panel == "lamp" -> Panel {
                    Ctl(tr(R.string.ui_0719), note = if (lamp.on) tr(R.string.ui_0720) else tr(R.string.ui_0721), trailing = {
                        Toggle(lamp.on, { lamp = lamp.copy(on = it); prefs.edit().putBoolean("on", it).apply() }, tr(R.string.ui_0719))
                    })
                    Ctl(tr(R.string.ui_0157), value = "${lamp.kelvin.roundToInt()}K", valueSet = lamp.kelvin != 5000f) {
                        Chips(LAMPS.opts(), lamp.kelvin.roundToInt().toString(), {
                            lamp = lamp.copy(kelvin = it.toFloat())
                            prefs.edit().putFloat("kelvin", lamp.kelvin).apply()
                        }, bleed = TRAY_PAD, height = 32.dp)
                        Gap(height = 8.dp)
                        Ruler(tr(R.string.ui_0157), lamp.kelvin, 2700f, 9300f, 100f, 5000f, { lamp = lamp.copy(kelvin = it) }, { prefs.edit().putFloat("kelvin", lamp.kelvin).apply() }, origin = 5000f)
                    }
                    Ctl(tr(R.string.ui_0484), value = "${(lamp.level * 100f).roundToInt()}%", valueSet = (lamp.level * 100f).roundToInt() != 90) {
                        Ruler(tr(R.string.ui_0484), lamp.level * 100f, 20f, 100f, 1f, 90f, { lamp = lamp.copy(level = it / 100f) }, { prefs.edit().putFloat("level", lamp.level).apply() }, sticky = false)
                    }
                }
                panel == "turn" && photo != null -> Panel {
                    val shownRot = normAngle((doc.with(delta).placements.firstOrNull { it.id == photo.id } ?: photo).rot)
                    Ctl(tr(R.string.ui_0722), value = (if (shownRot > 0) "+" else "") + "${shownRot.roundToInt()}°", valueSet = shownRot != 0f) {
                        Ruler(
                            tr(R.string.ui_0722), shownRot, -180f, 180f, 1f, 0f,
                            { delta = Delta(photo.id, false, rotation = snapAngle(it) - photo.rot) },
                            { delta?.let { d -> delta = null; commit(doc.with(d)) } },
                        )
                        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                            fun turnTo(deg: Float) = commit(doc.copy(placements = doc.placements.map { if (it.id == photo.id) it.copy(rot = normAngle(deg)) else it }))
                            Btn(tr(R.string.ui_0723), { turnTo((kotlin.math.ceil(shownRot / 90f) - 1f) * 90f) }, size = BtnSize.Small)
                            Btn(tr(R.string.ui_0724), { turnTo(0f) }, size = BtnSize.Small, enabled = shownRot != 0f)
                            Btn(tr(R.string.ui_0725), { turnTo((kotlin.math.floor(shownRot / 90f) + 1f) * 90f) }, size = BtnSize.Small)
                        }
                    }
                }
                loupe != null -> Panel {
                    Ctl(tr(R.string.ui_0726), value = String.format(java.util.Locale.US, "%.1f×", loupe.zoom), valueSet = loupe.zoom != 2.5f) {
                        Ruler(
                            tr(R.string.ui_0726), loupe.zoom, 1.2f, 12f, .1f, 2.5f,
                            { z -> doc = doc.copy(loupes = doc.loupes.map { if (it.id == loupe.id) it.copy(zoom = z) else it }) }, { keep(doc) }, sticky = false,
                        )
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth().glass(28.dp).pointerInput(Unit) { }.padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (strip != null && preview != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Seg(listOf(Opt("neg", tr(R.string.ui_0693)), Opt("pos", tr(R.string.ui_0694))), if (negative) "neg" else "pos",
                            { rollState.negative = it == "neg" }, Modifier.weight(1f), block = true)
                        if (strip.mode == StripMode.Sleeve) {
                            val cols = preview.layout.columns
                            IconButton(Glyph.Minus, tr(R.string.ui_0727), {
                                onStripChange(strip.copy(perRow = cols - 1))
                            }, enabled = cols > 1)
                            Btn(tr(R.string.ui_0728, (cols)), { rowCountInput = cols.toString() }, size = BtnSize.Small)
                            IconButton(Glyph.Plus, tr(R.string.ui_0729), {
                                onStripChange(strip.copy(perRow = cols + 1))
                            }, enabled = cols < strip.frames.size)
                        }
                    }
                } else {
                    // The dashed frame shows what a loose-photo export will contain.
                    Row(Modifier.fillMaxWidth().padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Txt(tr(R.string.ui_0730), Type.label.copy(fontSize = 12.sp), color = Ink.GlassDim)
                        Chips(EXPORT_RATIOS.opts(), ratio, { ratio = it; prefs.edit().putString("exportRatio", it).apply(); fit() }, Modifier.weight(1f), height = 32.dp)
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    Tool(Glyph.Lamp, tr(R.string.ui_0719), on = lamp.on) { panel = if (panel == "lamp") null else "lamp" }
                    if (strip == null) {
                        Tool(Glyph.Magnet, tr(R.string.ui_0731), on = snap) {
                            snap = !snap
                            prefs.edit().putBoolean("snap", snap).apply()
                            notice = if (snap) tr(R.string.ui_0732) else tr(R.string.ui_0733)
                        }
                        Tool(Glyph.Arrange, tr(R.string.ui_0734), enabled = doc.placements.isNotEmpty()) {
                            commit(arranged(doc, shape))
                            fit()
                        }
                    }
                    Tool(Glyph.Fit, tr(R.string.ui_0735), enabled = roll != null || doc.placements.isNotEmpty()) { fit() }
                    Tool(Glyph.Loupe, tr(R.string.ui_0736), enabled = (roll != null || doc.placements.isNotEmpty()) && doc.loupes.size < 6) {
                        val c = roll?.pose?.let { Offset(it.cx, it.cy) } ?: centre()
                        val id = doc.nextId
                        commit(doc.copy(loupes = doc.loupes + Loupe(id, c.x, c.y, size = 190f * density / view.s)))
                        select(null, id)
                    }
                    if (strip != null) Tool(Glyph.Plus, tr(R.string.ui_0737), enabled = roll != null) {
                        gliding?.cancel()
                        val next = (view.s * 1.65f).coerceAtMost(6f)
                        // Keep the part already under the centre of the viewing area in place.
                        val focus = Offset((size.width + leftPad - rightPad) / 2, (size.height + topPad - bottomPad - 133f * density) / 2)
                        val point = toTable(focus)
                        view = View(focus.x - size.width / 2f - point.x * next, focus.y - size.height / 2f - point.y * next, next)
                    }
                    else Tool(Glyph.Plus, tr(R.string.ui_0738)) { picked = emptyList(); picking = true }
                }
            }
        }
        },
    )
    if (strip != null && preview != null) key(stripSession) {
        StripControls(strip, frames, recipes, preview, negative, editingRoll, exportingRoll,
            onDismissEdit = { editingRoll = false }, onDismissExport = { exportingRoll = false },
            onChange = onStripChange, onExport = onStripExport)
    }
    fun placePhotos(chosen: List<Frame>) {
        if (chosen.isEmpty()) return
        commit(placed(doc, chosen, centre(), view))
        fitted = true
        scope.launch { delay(60); fit() }
    }
    val integrations = app.integrations
    val binding = remember { Any() }
    androidx.compose.runtime.SideEffect {
        if (integrations != null) {
            integrations.tableBinding = binding
            integrations.tableState = { doc.takeIf { loaded } ?: error(tr(R.string.ui_0739)) }
            integrations.addTablePhotos = { check(loaded) { tr(R.string.ui_0739) }; placePhotos(it) }
            integrations.modifyTable = { transform -> check(loaded) { tr(R.string.ui_0739) }; commit(transform(doc)) }
            integrations.exportTable = { (loaded && !exporting && doc.placements.isNotEmpty()).also { if (it) save() } }
            integrations.tableView = { fitView, arrange, light, kelvin, brightness, ratioId ->
                check(loaded) { tr(R.string.ui_0739) }
                if (ratioId != null) require(EXPORT_RATIOS.any { it.wire == ratioId }) { tr(R.string.ui_0740) }
                if (arrange && strip == null) commit(arranged(doc, shape))
                if (ratioId != null) ratio = ratioId
                lamp = lamp.copy(on = light ?: lamp.on, kelvin = kelvin?.toFloat() ?: lamp.kelvin, level = brightness?.div(100f) ?: lamp.level)
                prefs.edit().putBoolean("on", lamp.on).putFloat("kelvin", lamp.kelvin).putFloat("level", lamp.level).putString("exportRatio", ratio).apply()
                if (fitView || arrange || ratioId != null) fit()
            }
            integrations.tableHistory = { redo ->
                check(loaded) { tr(R.string.ui_0739) }
                val from = if (redo) redone else undone
                val to = if (redo) undone else redone
                from.isNotEmpty().also { if (it) step(from, to) }
            }
        }
    }
    DisposableEffect(binding) {
        onDispose {
            if (integrations?.tableBinding === binding) {
                integrations.tableBinding = null; integrations.tableState = null; integrations.addTablePhotos = null
                integrations.modifyTable = null; integrations.exportTable = null; integrations.tableHistory = null; integrations.tableView = null
            }
        }
    }
    if (strip != null) {
        val digits = rowCountInput
        val total = strip.frames.size
        val requested = digits?.toIntOrNull()?.takeIf { it in 1..total }
        fun useColumns(columns: Int) {
            rowCountInput = null
            onStripChange(strip.copy(mode = StripMode.Sleeve, perRow = columns))
        }
        Sheet(digits != null, { rowCountInput = null }, title = tr(R.string.ui_0741), foot = {
            Btn(tr(R.string.ui_0057), { rowCountInput = null }, Modifier.weight(1f))
            Btn(tr(R.string.ui_0742), { requested?.let(::useColumns) }, Modifier.weight(1f), BtnKind.Key, enabled = requested != null)
        }) {
            Txt(tr(R.string.ui_0743, (total), (total)), Type.body)
            Gap(height = 8.dp)
            TextEntry(digits.orEmpty(), { rowCountInput = it.filter { ch -> ch in '0'..'9' } },
                tr(R.string.ui_0744), { requested?.let(::useColumns) }, keyboardType = KeyboardType.Number)
            Gap(height = 8.dp)
            Btn(tr(R.string.ui_0745), { useColumns(total) }, Modifier.fillMaxWidth(), size = BtnSize.Small)
        }
    }
    val phonePhotos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(FilmStrip.MAX_FRAMES)) { uris ->
        val mode = importMode
        importMode = TableImport.Loose
        if (uris.isNotEmpty()) scope.launch {
            importing = true
            try {
                val result = library.import(uris)
                if (result.added.isEmpty()) return@launch
                if (mode == TableImport.Strip) {
                    val combined = (picked.filter { library.frame(it) != null } + result.added).distinct()
                    picked = combined
                    if (combined.size in 2..FilmStrip.MAX_FRAMES) { picking = false; onStrip(combined) }
                    else if (combined.size == 1) notice = tr(R.string.workflow_strip_min)
                } else {
                    picking = false
                    placePhotos(result.added.mapNotNull(library::frame))
                }
            } finally { importing = false }
        }
    }
    Notice(notice, { notice = null })

    // ---- choose the layout at the point where photos are brought to the table
    val selectedIds = picked.filter(frames::containsKey)
    if (picking) com.spektra.latent.integration.BindPhotoSelection("table", selectedIds) { next ->
        require(!importing && next.all(frames::containsKey)) { tr(R.string.workflow_verify_targets) }
        picked = next
    }
    Sheet(picking, { if (!importing) picking = false }, title = tr(R.string.ui_0747), foot = {
        Btn(tr(R.string.ui_0748), {
            picking = false
            placePhotos(selectedIds.mapNotNull(frames::get))
        }, Modifier.weight(1f), size = BtnSize.Small, enabled = selectedIds.isNotEmpty() && !importing)
        val rollLabel = when (selectedIds.size) {
            1 -> tr(R.string.workflow_strip_single)
            in 2..FilmStrip.MAX_FRAMES -> tr(R.string.workflow_strip_selected, selectedIds.size)
            else -> tr(R.string.ui_0706)
        }
        Btn(rollLabel, {
            picking = false
            onStrip(selectedIds)
        }, Modifier.weight(1f), BtnKind.Key, size = BtnSize.Small, enabled = selectedIds.size in 2..FilmStrip.MAX_FRAMES && !importing)
    }) {
        if (importing) Txt(tr(R.string.ui_0749), Type.body)
        else {
            val hint = when {
                selectedIds.size == 1 -> tr(R.string.workflow_strip_more, selectedIds.size)
                selectedIds.size > FilmStrip.MAX_FRAMES -> tr(R.string.workflow_strip_reduce, selectedIds.size, selectedIds.size - FilmStrip.MAX_FRAMES)
                else -> tr(R.string.ui_0750, FilmStrip.MAX_FRAMES)
            }
            Txt(hint, Type.label, color = Ink.GlassDim, maxLines = 4)
            Gap(height = 8.dp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(tr(R.string.ui_0751), {
                    importMode = TableImport.Loose
                    phonePhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, Modifier.weight(1f), size = BtnSize.Small)
                Btn(tr(if (selectedIds.isEmpty()) R.string.ui_0752 else R.string.workflow_strip_add), {
                    importMode = TableImport.Strip
                    phonePhotos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }, Modifier.weight(1f), size = BtnSize.Small)
            }
            Gap(height = 8.dp)
            if (frames.isEmpty()) Txt(tr(R.string.ui_0753), Type.micro, color = Ink.GlassDim)
            else {
                val order = selectedIds.withIndex().associate { it.value to it.index + 1 }
                LazyVerticalGrid(GridCells.Adaptive(76.dp), Modifier.fillMaxWidth().heightIn(max = 250.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(rolls.flatMap { it.frames }.sortedByDescending { it.taken }, key = { it.id }) { f ->
                        val number = order[f.id]
                        Box(Modifier.aspectRatio(1f).semantics { contentDescription = f.name }.clickable {
                            picked = if (number != null) picked - f.id else picked + f.id
                        }.border(2.dp, if (number != null) Ink.Amber else Color.Transparent)) {
                            FileImage(f.thumb, Modifier.fillMaxSize().padding(2.dp))
                            if (number != null) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(22.dp)
                                .clip(RoundedCornerShape(11.dp)).background(Ink.Amber), contentAlignment = Alignment.Center) {
                                Txt(number.toString(), Type.numMicro, color = Ink.AmberInk)
                            }
                        }
                    }
                }
            }
        }
    }

}

/** New photographs in a row across the middle of the window, each a comfortable size on screen. */
private fun placed(doc: TableDoc, frames: List<Frame>, centre: Offset, view: View): TableDoc {
    if (frames.isEmpty()) return doc
    val w = 600f
    val gap = 50f
    var id = doc.nextId
    var z = (doc.placements.maxOfOrNull { it.z } ?: 0) + 1
    val total = frames.size * w + (frames.size - 1) * gap
    var x = centre.x - total / 2 + w / 2
    val added = frames.map { f ->
        Placement(id++, f.id, x, centre.y, w, 0f, z++).also { x += w + gap }
    }
    return doc.copy(placements = doc.placements + added)
}

/** One of the table's tools: an icon over its name; lit when what it switches is on. */
@Composable
private fun RowScope.Tool(glyph: Glyph, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    FilinControl(label, enabled, state = on) { onClick() }
    Column(
        Modifier.weight(1f).pressable(enabled, sink = .94f, onClick = onClick).clip(RoundedCornerShape(14.dp))
            .semantics { contentDescription = label }.padding(top = 8.dp, bottom = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(glyph, tint = if (on) Ink.Accent else Ink.GlassText, size = 21.dp)
        Txt(label, Type.micro.copy(lineHeight = 14.sp), color = if (on) Ink.Accent else Ink.GlassDim)
    }
}

/** A plate of glass over the tools, holding the settings of the thing being set. */
@Composable
private fun Panel(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().glass(24.dp, GlassTone.Strong).pointerInput(Unit) { }.padding(horizontal = TRAY_PAD, vertical = 4.dp)) {
        CtlColumn(Modifier.fillMaxWidth(), content)
    }
}

/** The loupes as glass: the whole table is drawn into a layer and the lens shader bends what it shows. */
@RequiresApi(33)
private fun Modifier.lenses(shader: RuntimeShader, scene: () -> Scene): Modifier =
    graphicsLayer {
        val s = scene()
        val lenses = s.lenses(Size(size.width, size.height)).take(6)
        clip = true
        if (lenses.isEmpty()) {
            renderEffect = null
            return@graphicsLayer
        }
        val packed = FloatArray(24)
        lenses.forEachIndexed { i, l -> l.copyInto(packed, i * 4) }
        val room = lampColour(s.lamp)
        shader.setFloatUniform("uRes", size.width, size.height)
        shader.setFloatUniform("uCount", lenses.size.toFloat())
        shader.setFloatUniform("uLens", packed)
        shader.setFloatUniform("uRoom", room.red, room.green, room.blue)
        renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "uBoard").asComposeRenderEffect()
    }

/** The glass shader, or null where it cannot be had: before Android 13, or on a graphics driver that will not take it. */
private fun lensShader(): Any? {
    if (Build.VERSION.SDK_INT < 33) return null
    return try {
        RuntimeShader(LENS_SHADER)
    } catch (e: Exception) {
        Journal.w("latent-table", "the loupe is drawn plain: the glass shader was refused", e)
        null
    }
}

/**
 * Saves every photograph within the dashed export bounds, independent of
 * viewport zoom and pan. Each photograph is fully rendered from its native
 * original before shrinking for the sheet.
 */
private data class TableExport(val width: Int, val height: Int, val saved: SavedPrint)

private suspend fun export(
    context: Context, doc: TableDoc, frames: Map<Long, Frame>, shape: Shapes,
    lamp: Lamp, glass: Boolean, ratio:Float?,
): TableExport = withContext(Dispatchers.Default) {
    PrintStorage.renderGate.withLock {
        val exportContext = currentCoroutineContext()
        val bounds = exportBounds(doc, shape, ratio) ?: throw IOException(tr(R.string.ui_0754))
        val x0 = bounds.left
        val y0 = bounds.top
        val x1 = bounds.right
        val y1 = bounds.bottom
        val longEdge = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
            .getInt("exportEdge", 3072).takeIf { it > 0 } ?: 3072
        val k = longEdge / max(x1 - x0, y1 - y0)
        val w = max(1, ((x1 - x0) * k).roundToInt())
        val h = max(1, ((y1 - y0) * k).roundToInt())
        // each photograph at the size it will occupy
        val wanted = HashMap<Long, Int>()
        for (p in doc.placements) {
            val need = max(p.w, p.w * shape(p.frameId)) * k * 1.1f
            val size = listOf(Library.PROXY_EDGE, 3072, 4096).firstOrNull { it >= need } ?: 4096
            wanted[p.frameId] = max(wanted[p.frameId] ?: 0, size)
        }
        val pictures = HashMap<Long, ImageBitmap>()
        var composite: Bitmap? = null
        try {
            for ((id, edge) in wanted) {
                exportContext.ensureActive()
                val frame = frames[id] ?: throw IOException(tr(R.string.ui_0755))
                val look = frame.look
                // Composition is also an export: render the native original before resizing for its place on the sheet.
                val decoded = Decoder.decode(frame.file, 0, look.lensShading, look.aspect)
                val prepared = if (look.creative.active) decoded.use { CreativeSource(context).apply(it, look, 0) } else decoded
                val bitmap = prepared.use { original ->
                    FilmEngine.developFloat(original, look.photoGrade(),
                        look.photoOrder(frame.id * 7919L + 1L, Shooting.of(frame), Library.frameSeed(frame), frame.number),
                        look.finish(), look.finishTable()).use { print -> print.display(edge) }
                }
                pictures[id] = bitmap.asImageBitmap()
            }
            val bitmap = ImageBitmap(w, h)
            composite = bitmap.asAndroidBitmap()
            // the loupes are saved the way the screen shows them: as glass where the screen has glass
            val scene = Scene(
                doc, View(-(x0 + x1) / 2 * k, -(y0 + y1) / 2 * k, k), lamp, { pictures[it] }, shape,
                marks = false, plainLoupes = !glass,
            )
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, ComposeCanvas(bitmap), Size(w.toFloat(), h.toFloat())) { drawTable(scene) }
            if (glass) glassLoupes(bitmap.asAndroidBitmap(), scene.lenses(Size(w.toFloat(), h.toFloat())), lampColour(lamp))
            val saved = PrintStorage.save(context, "LightTable_${System.currentTimeMillis()}.jpg", "image/jpeg",
                shouldStop = { exportContext.ensureActive(); false }) { output ->
                if (!bitmap.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 92, output)) throw IOException(tr(R.string.ui_0756))
            }
            TableExport(w, h, saved)
        } finally {
            pictures.values.forEach { it.asAndroidBitmap().recycle() }
            composite?.recycle()
        }
    }
}
