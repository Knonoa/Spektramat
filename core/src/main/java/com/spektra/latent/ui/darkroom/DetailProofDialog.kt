package com.spektra.latent.ui.darkroom

import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.spektra.latent.Journal
import com.spektra.latent.R
import com.spektra.latent.data.DetailProof
import com.spektra.latent.data.Frame
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.Look
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal data class Inspection(val look: Look, val focus: ProofFocus = ProofFocus(), val title: String? = null)

/** A modal inspection is deliberately separate from the fast editor. It never changes the look,
 * zoom, the choice of comparison mode or the current print size. Nothing survives dismissal. */
@Composable
internal fun DetailProofDialog(
    frame: Frame, look: Look, initial: ProofFocus, split: Boolean, fraction: Float,
    title: String? = null, onDismiss: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val close by rememberUpdatedState(onDismiss)
    var attempt by remember { mutableIntStateOf(0) }
    val request = remember(frame.id, frame.file, frame.number, look, attempt) { DetailProof.Request() }
    var result by remember(request) { mutableStateOf<DetailProof?>(null) }
    var error by remember(request) { mutableIntStateOf(0) }
    var stage by remember(request) { mutableIntStateOf(0) }
    DisposableEffect(request, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { request.cancel(); close() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); request.cancel() }
    }
    LaunchedEffect(request) {
        try {
            val proof = request.render(context, frame, look) { stage = it }
            ensureActive()
            result = proof
        } catch (e: CancellationException) { throw e
        } catch (_: OutOfMemoryError) { error = R.string.loupe_memory
        } catch (e: Exception) {
            ensureActive()
            error = when (e) {
                is DetailProof.Busy -> R.string.loupe_busy
                is DetailProof.TooLarge -> R.string.loupe_memory
                is DetailProof.PreviewOnly -> R.string.loupe_raw
                else -> {
                    Journal.w("latent-detail", "Original unavailable", e)
                    if (e.message?.contains("out of memory", ignoreCase = true) == true) R.string.loupe_memory
                    else R.string.loupe_failed
                }
            }
        }
    }
    ProofWindow(onDismiss, "detail_proof") { surface ->
        val proof = result
        Column(surface) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Txt(title ?: tr(R.string.loupe_title), Type.title)
                    val stock = FilmEngine.catalog.film(look.film)?.name ?: look.film
                    Txt(if (proof == null) stock else "${proof.print.width} × ${proof.print.height} px  ·  $stock",
                        Type.micro, color = Ink.Dim)
                }
                com.spektra.latent.integration.FilinDock()
                Btn(tr(if (proof == null && error == 0) R.string.ui_0057 else R.string.loupe_close),
                    onDismiss, size = BtnSize.Bar)
            }
            if (proof == null) {
                Column(Modifier.fillMaxSize().padding(horizontal = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    if (error == 0) {
                        Txt(PRINT_STEPS[stage.coerceIn(0, 4)].first + "…", Type.title, color = Ink.Accent)
                        Txt(tr(R.string.loupe_wip), Type.label, color = Ink.Dim, maxLines = 3, align = TextAlign.Center)
                    } else {
                        Txt(tr(error), Type.body, maxLines = 5, align = TextAlign.Center)
                        if (error != R.string.loupe_raw) Btn(tr(R.string.loupe_retry), { attempt++ }, kind = BtnKind.Key)
                    }
                }
            } else Loupe(proof, initial, split, fraction)
        }
    }
}

private val Matte = Color(0xff151515)

/** A tile grid avoids a single oversized GPU texture. Only visible tiles enter each display list. */
@Composable
private fun ColumnScope.Loupe(proof: DetailProof, initial: ProofFocus, split: Boolean, fraction: Float) {
    val print = proof.print
    val original = proof.before
    val geometry = remember(proof) { PhotoComparison.from(proof.sourceQuad) }
    val corners = remember(proof) { geometry?.printCorners(print.width.toFloat(), print.height.toFloat()) }
    val mapping = remember(proof) {
        if (geometry == null || corners == null) null else Matrix().takeIf {
            it.setPolyToPoly(geometry.sourceCorners(original.width, original.height), 0, corners, 0, 4)
        }
    }
    val path = remember(proof) { Path().apply {
        if (corners != null) {
            moveTo(corners[0], corners[1]); for (i in 1..3) lineTo(corners[i * 2], corners[i * 2 + 1]); close()
        }
    } }
    var focus by remember(proof) { mutableStateOf(initial.inPrint(proof.sourceQuad)) }
    var zoom by remember { mutableIntStateOf(1) }
    var mode by remember { mutableStateOf(if (split && mapping != null) "split" else "print") }
    var divider by remember { mutableFloatStateOf(fraction) }
    var held by remember { mutableStateOf(false) }
    val paint = remember { Paint().apply { isFilterBitmap = false } }
    val preview = remember(proof) { proof.overview.asImageBitmap() }
    val showOriginal = mode == "original" || (mode == "print" && held && mapping != null)
    val side = mode == "split"
    val hint = tr(when {
        side -> R.string.ui_0493
        showOriginal -> R.string.loupe_original
        else -> R.string.loupe_how
    })
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Matte).clipToBounds()) {
        val vw = constraints.maxWidth; val vh = constraints.maxHeight
        if (vw == 0 || vh == 0) return@BoxWithConstraints
        fun window() = PixelWindow(print.width, print.height, vw, vh, zoom, focus)
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = hint }
            .pointerInput(proof, vw, vh) {
                detectDragGestures { change, drag -> change.consume(); focus = window().pan(drag.x, drag.y) }
            }
            .pointerInput(proof, mode) {
                if (mode == "print") detectTapGestures(
                    onLongPress = { held = true },
                    onPress = { try { tryAwaitRelease() } finally { held = false } },
                )
            }) {
            val view = window()
            drawIntoCanvas { target ->
                val canvas = target.nativeCanvas
                fun place() {
                    canvas.translate(view.left.toFloat(), view.top.toFloat())
                    canvas.scale(zoom.toFloat(), zoom.toFloat())
                }
                if (!showOriginal) {
                    canvas.save(); place(); print.draw(canvas, paint); canvas.restore()
                }
                if (mapping != null && (showOriginal || side)) {
                    canvas.save()
                    if (side) canvas.clipRect(0f, 0f, divider * vw, vh.toFloat())
                    canvas.drawColor(Matte.toArgb())
                    place()
                    canvas.clipPath(path)
                    canvas.concat(mapping)
                    original.draw(canvas, paint)
                    canvas.restore()
                }
            }
        }
        if (side) ComparisonDivider(divider, { divider = it }, vw.toFloat(), Modifier.fillMaxSize())
        val view = window()
        if (view.x1 - view.x0 < 1f || view.y1 - view.y0 < 1f) {
            val ratio = preview.width.toFloat() / preview.height
            val w = minOf(maxWidth * .25f, 92.dp, minOf(86.dp, maxHeight * .35f) * ratio)
            val mapLabel = tr(R.string.loupe_map)
            Canvas(Modifier.align(Alignment.BottomEnd).padding(10.dp).size(w, w / ratio)
                .semantics { contentDescription = mapLabel }
                .pointerInput(proof) {
                    detectTapGestures { focus = ProofFocus(it.x / size.width, it.y / size.height) }
                }.pointerInput(proof) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        focus = ProofFocus((change.position.x / size.width).coerceIn(0f, 1f),
                            (change.position.y / size.height).coerceIn(0f, 1f))
                    }
                }) {
                drawImage(preview, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                drawRect(Color.Black.copy(alpha = .25f))
                val origin = Offset(view.x0 * size.width, view.y0 * size.height)
                val area = Size((view.x1 - view.x0) * size.width, (view.y1 - view.y0) * size.height)
                drawRect(Ink.Amber, origin, area, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (mapping != null) Seg(listOf(Opt("original", tr(R.string.ui_0409)), Opt("split", tr(R.string.loupe_split)),
            Opt("print", tr(R.string.loupe_print))), mode, { mode = it }, Modifier.weight(1f),
            style = SegStyle.Workbench, block = true)
        Btn("$zoom:1", { zoom = 3 - zoom }, Modifier.semantics { contentDescription = tr(R.string.loupe_zoom, zoom) },
            BtnKind.Line, BtnSize.Bar)
        IconButton(Glyph.Fit, tr(R.string.loupe_center), { focus = ProofFocus() }, size = 40.dp)
    }
    Txt(hint, Type.micro, Modifier.fillMaxWidth().padding(bottom = 8.dp), align = TextAlign.Center)
}
