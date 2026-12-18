package com.spektra.latent.ui.darkroom

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.Frame
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.engine.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.integration.LocalFilinActions
import com.spektra.latent.ui.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** Read-only feedback for the active sheet, including failures that would otherwise be text only. */
@Composable
internal fun StockStatus(label: String, message: String) {
    FilinControl(label, enabled = false, type = "status", state = message) {}
}

private fun String?.fraction(): Float {
    val value = this?.toFloatOrNull()
    require(value != null && value.isFinite() && value in 0f..1f) { tr(R.string.ui_1098) }
    return value
}

private fun Modifier.trace(key: Any, update: (Float, Float) -> Unit) = pointerInput(key) {
    awaitEachGesture {
        val down = awaitFirstDown()
        down.consume()
        fun move(p: Offset) = update((p.x / size.width).coerceIn(0f,1f), (p.y / size.height).coerceIn(0f,1f))
        move(down.position)
        drag(down.id) { it.consume(); move(it.position) }
    }
}

@Composable
internal fun ModelReview(frame: Frame?, base: FilmStock, original: ReferenceModel, model: ReferenceModel,
                         strength: Float, change: ((ReferenceModel) -> Unit)?) {
    var mode by rememberSaveable { mutableStateOf("chart") }
    var zone by rememberSaveable { mutableIntStateOf(1) }
    val options = buildList {
        add(Opt("chart", tr(R.string.lab_curves)))
        if (change != null) add(Opt("edit", tr(R.string.lab_edit)))
        if (frame != null) add(Opt("proof", tr(R.string.lab_compare)))
    }
    if (options.size > 1) {
        Seg(options, mode, { mode = it }, Modifier.fillMaxWidth(), style = SegStyle.Small, block = true)
        Gap(height = 10.dp)
    }
    if (mode == "proof" && frame != null) {
        Proof(frame, base, model, strength)
    } else if (mode == "edit" && change != null) {
        val zones = listOf(R.string.stock_shadows, R.string.stock_midtones, R.string.stock_highlights)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            zones.forEachIndexed { i, lab -> Chip(tr(lab), zone == i, { zone = i }, height = 30.dp) }
        }
        Gap(height = 8.dp)
        SpectrumPlot(model, zone, change)
        Txt(tr(R.string.lab_edit_note), Type.micro, maxLines = 3)
        val bias = tr(R.string.lab_bias)
        Ctl(bias, value = "${(model.biasEv*20).roundToInt()/20f} EV", valueSet = true) {
            Ruler(bias, model.biasEv, -1.5f, 1.5f, .05f, 0f, { change(model.adjusted(exposure = it)) }, {})
        }
        for (isContrast in listOf(true, false)) {
            val label = tr(if (isContrast) R.string.lab_contrast else R.string.lab_chroma)
            val value = (if (isContrast) model.contrast else model.chroma)*100
            Ctl(label, value = value.roundToInt().toString(), valueSet = true) {
                Ruler(label, value, 0f, 100f, 1f, if (isContrast) 64f else 23f, {
                    change(if (isContrast) model.adjusted(slope = it/100) else model.adjusted(saturation = it/100))
                }, {}, sticky = false)
            }
        }
        Btn(tr(R.string.lab_reset), { change(original) }, Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small)
    } else SpectrumPlot(model)
}

private class ProofInput(val width: Int, val height: Int, val srgb: FloatArray) {
    fun display(response: FloatArray): ImageBitmap {
        val pixels = IntArray(width*height) { i ->
            fun channel(c: Int) = (response[i*3+c]*255).roundToInt().coerceIn(0,255)
            android.graphics.Color.rgb(channel(0), channel(1), channel(2))
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}

/** Same sRGB domain and pointwise engine as fitting and portable LUT export. */
@Composable
private fun Proof(frame: Frame, base: FilmStock, model: ReferenceModel, strength: Float) {
    val context = LocalContext.current
    var attempt by remember(frame.id) { mutableIntStateOf(0) }
    var input by remember(frame.id, attempt) { mutableStateOf<ProofInput?>(null) }
    var left by remember(base.id, frame.id) { mutableStateOf<ImageBitmap?>(null) }
    var right by remember(base.id, frame.id, attempt) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(frame.id, attempt) { mutableStateOf(false) }
    LaunchedEffect(frame.id, attempt) {
        try {
            input = withContext(Dispatchers.IO) {
                PhotoProxyStore.get(context).acquire(frame, frame.look.aspect, frame.look.lensShading, 320).use { source ->
                    val buffer = source.pixels().asFloatBuffer()
                    val rgb = FloatArray(source.width*source.height*3) {
                        val v = buffer.get().coerceIn(0f,1f)
                        if (v <= .0031308f) 12.92f*v else (1.055*Math.pow(v.toDouble(), 1.0/2.4)-.055).toFloat()
                    }
                    ProofInput(source.width, source.height, rgb)
                }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    LaunchedEffect(input, base.id, model, strength) {
        val source = input ?: return@LaunchedEffect
        try {
            failed = false
            delay(180)
            if (left == null) left = withContext(Dispatchers.Default) { source.display(StockLab.points(base, source.srgb)) }
            right = withContext(Dispatchers.Default) { source.display(StockLab.points(base, source.srgb, model, strength)) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    val a = left; val b = right
    if (failed) Btn(tr(R.string.proof_retry), { attempt++ }, kind = BtnKind.Line, size = BtnSize.Small)
    else if (a == null || b == null) {
        StockStatus(tr(R.string.lab_compare), tr(R.string.lab_preview_running))
        Txt(tr(R.string.lab_preview_running), Type.body, Modifier.height(130.dp))
    } else SplitProof(a, b, tr(R.string.lab_preview_left), tr(R.string.lab_preview_right))
    Gap(height = 8.dp)
    Txt(tr(R.string.lab_preview_note), Type.micro, maxLines = 4)
}

@Composable
internal fun SplitProof(a: ImageBitmap, b: ImageBitmap, leftLabel: String, rightLabel: String,
                        maxHeight: Dp = 248.dp) {
    com.spektra.latent.integration.BindFilinProof(a, b, leftLabel, rightLabel)
    var split by rememberSaveable { mutableFloatStateOf(.50f) }
    FilinControl("${tr(R.string.loupe_split)} · $leftLabel / $rightLabel", type = "number",
        state = "value=$split min=0 max=1", target = b) { split = it.fraction() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Txt(leftLabel, Type.micro); Txt(rightLabel, Type.micro, color = Ink.Accent)
    }
    Gap(height = 6.dp)
    Box(Modifier.fillMaxWidth().heightIn(max = maxHeight), contentAlignment = androidx.compose.ui.Alignment.Center) {
        Canvas(Modifier.aspectRatio(a.width.toFloat()/a.height).clip(RoundedCornerShape(10.dp))
            // A vertical swipe should scroll the sheet, not grab the split handle.
            .pointerInput(Unit) { detectTapGestures { split = (it.x / size.width).coerceIn(0f, 1f) } }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    split = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            }) {
            val extent = IntSize(size.width.roundToInt(), size.height.roundToInt())
            val x = size.width*split
            drawImage(a, dstSize = extent)
            clipRect(left = x) { drawImage(b, dstSize = extent) }
            drawLine(Color.White, Offset(x,0f), Offset(x,size.height), 1.5.dp.toPx())
            drawCircle(Color.White, 5.dp.toPx(), Offset(x,size.height/2))
        }
    }
}

@Composable
internal fun SpectrumPlot(model: ReferenceModel, zone: Int? = null, edit: ((ReferenceModel) -> Unit)? = null) {
    val latest by rememberUpdatedState(model)
    val update by rememberUpdatedState(edit)
    var cursor by remember(zone) { mutableIntStateOf(-1) }
    val touch = if (zone == null || edit == null) Modifier else {
        val start = ReferenceModel.START_NM
        val step = ReferenceModel.STEP_NM
        val last = ReferenceModel.BANDS - 1
        val band = if (cursor < 0) last / 2 else cursor
        val nm = start + band * step
        val label = tr(when (zone) {
            0 -> R.string.stock_shadows
            1 -> R.string.stock_midtones
            else -> R.string.stock_highlights
        })
        fun paint(index: Int, level: Float) {
            cursor = index
            update?.invoke(latest.paint(zone, index, level))
        }
        // Moving the cursor alone never paints. A changed wavelength invalidates the old level control.
        FilinControl("$label · nm", type = "number", target = zone,
            state = "value=$nm min=$start max=${start + last * step} step=$step") { input ->
            val next = input?.toIntOrNull()
            require(next != null && next in start..(start + last * step) && (next - start) % step == 0) { tr(R.string.ui_1098) }
            cursor = (next - start) / step
        }
        val level = model.spectra[zone * ReferenceModel.BANDS + band]
        FilinControl("$label · $nm nm", type = "number", target = band,
            state = "value=$level min=0 max=1") { paint(band, it.fraction()) }
        Modifier.trace(zone) { x, y -> paint((x * last).roundToInt(), 1 - y) }
    }
    val colors = if (Ink.light) listOf(Color(0xFF2260A5), Ink.AmberDeep, Color(0xFF08735B))
        else listOf(Color(0xFF7EBBFF), Ink.Amber, Color(0xFF55DBB1))
    val grid = Ink.Line2
    if (zone != null && cursor >= 0) {
        val v = model.spectra[zone*ReferenceModel.BANDS+cursor]
        Txt("${ReferenceModel.START_NM+cursor*ReferenceModel.STEP_NM} nm  ·  ${(v*1000).roundToInt()/1000f}",
            Type.micro, color = colors[zone])
    } else Txt(tr(if (model.paired) R.string.lab_pair_summary else R.string.stock_summary, model.count), Type.micro,
        color = Ink.GlassDim, maxLines = 2)
    Gap(height = 8.dp)
    Canvas(Modifier.fillMaxWidth().height(106.dp).background(Ink.Well, RoundedCornerShape(12.dp)).padding(10.dp).then(touch)) {
        for (i in 0..4) {
            val y = i*size.height/4
            drawLine(grid, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
        }
        for (z in 0..2) {
            val path = Path()
            for (i in 0 until ReferenceModel.BANDS) {
                val x = i*size.width/(ReferenceModel.BANDS - 1)
                val y = (1 - model.spectra[ReferenceModel.BANDS*z+i])*size.height
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, colors[z].copy(alpha = if (zone == null || z == zone) 1f else .23f),
                style = Stroke((if (zone == z) 3f else 2.6f - .6f*z).dp.toPx()))
        }
    }
    Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp).height(3.dp).background(
        Brush.horizontalGradient(listOf(Color(0xFF6750BD), Color(0xFF4782C9), Color(0xFF51B88B),
            Color(0xFFEEC462), Color(0xFFE57242), Color(0xFF8A3945)))))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf("380", "480", "580", "680", "780 nm").forEach { Txt(it, Type.micro) }
    }
    Gap(height = 6.dp)
    if (zone == null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(R.string.stock_shadows, R.string.stock_midtones, R.string.stock_highlights).forEachIndexed { i, label ->
            if (LocalFilinActions.current != null) {
                val values = remember(model, i) {
                    val bands = ReferenceModel.BANDS
                    val start = ReferenceModel.START_NM
                    val step = ReferenceModel.STEP_NM
                    model.spectra.subList(i * bands, (i + 1) * bands).joinToString(
                        prefix = "$start..${start + (bands - 1) * step} nm step=$step [", postfix = "]"
                    ) { ((it * 1000).roundToInt() / 1000f).toString() }
                }
                StockStatus(tr(label), values)
            }
            Txt("●  " + tr(label), Type.label, color = colors[i])
        }
    }
}
