package com.spektra.latent.ui

import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.height
import com.spektra.latent.APP_NAME
import com.spektra.latent.data.Printer
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.PrintJob
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Printed
import com.spektra.latent.engine.FilmEngine
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The sign that a print is being made: one small tile under the top bar, at
 * the side, on every screen. It sits clear of the middle of the picture and
 * takes no touches except on itself, so the person goes on working -- in the
 * darkroom or anywhere else -- while the print is made behind it.
 *
 * The tile is the photograph before it can be seen: a handful of large pixels.
 * A wave runs across them; where it passes, each pixel opens into the three
 * dye layers of the film (yellow, magenta, cyan, as in the emulsion) and
 * closes again in its developed colour. The next wave takes them back.
 * It loops quickly for as long as the engine works. The line around the tile
 * is the engine's real progress.
 *
 * When the print is done the pixels get finer in a few steps until they are
 * the print, and the tile grows a little. A tap opens it; left alone it goes
 * away by itself.
 */
@Composable
fun PrintOverlay(desk: PrintDesk, activeFrame: Long? = null, batchBottom: Dp? = null,
                 onQueue: () -> Unit = {}) {
    val jobs = desk.jobs
    val job = jobs.firstOrNull { !it.badgeHidden && it.state is PrintJob.State.Working }
        ?: jobs.firstOrNull { !it.badgeHidden && it.state is PrintJob.State.Waiting }
        ?: jobs.lastOrNull { !it.badgeHidden && !it.stopped }
    // One compact indicator for the group, not a succession of individual five-second badges.
    // Key it by batch so progress updates do not reset the final dismissal timer.
    val batch = job?.batch
    if (batch != null) {
        val group = jobs.filter { it.batch == batch }
        val running = group.any { it.active }
        val done = group.count { it.state is PrintJob.State.Done }
        val label = tr(if (running) R.string.flow_progress else R.string.flow_complete, done, group.size)
        LaunchedEffect(batch, running) {
            if (!running) {
                kotlinx.coroutines.delay(5000)
                group.forEach { it.badgeHidden = true }
            }
        }
        Box(Modifier.fillMaxSize()) {
            val placement = if (batchBottom == null) Modifier.align(Alignment.TopEnd)
                .padding(top = topInset(), end = GAP + rightInset())
            else Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset() + batchBottom)
            Row(placement.glass(22.dp, GlassTone.Strong).pressable(onClick = {
                if (!running) group.forEach { it.badgeHidden = true }
                onQueue()
            })
                .semantics { contentDescription = tr(R.string.ui_0222) + ": " + label }
                .height(42.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (running) Glyph.Download else if (done == group.size) Glyph.Check else Glyph.Info,
                    tint = if (!running && done < group.size) Ink.Rec else Ink.Accent, size = 17.dp)
                Gap(width = 6.dp)
                Txt(label, Type.label, color = Ink.GlassText)
                Icon(Glyph.Chevron, tint = Ink.GlassDim, size = 16.dp)
            }
        }
        return
    }
    var opened by remember { mutableStateOf<Long?>(null) }
    val open = job != null && opened == job.id
    val state = job?.state
    val presenting = job != null && (job.animation.awaitingWorkbench ||
        (activeFrame == job.frame.id && !job.animation.acknowledged))
    LaunchedEffect(job?.id, state, open, presenting) {
        if (job != null && state is PrintJob.State.Done && !open && !presenting) {
            kotlinx.coroutines.delay(5000)
            job.badgeHidden = true
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = job != null && (job.cameraCapture || job.versionName != null || activeFrame != job.frame.id || job.state is PrintJob.State.Failed || job.state is PrintJob.State.Done),
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 70.dp, end = 4.dp),
            enter = fadeIn(tween(120)) + scaleIn(spring(0.6f, 520f), initialScale = 0.4f, transformOrigin = TransformOrigin(1f, 0f)),
            exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.6f, transformOrigin = TransformOrigin(1f, 0f)),
        ) {
            // the last job is remembered so that the tile can fade out after it has left the desk
            val shown = remember { mutableStateOf(job) }
            if (job != null) shown.value = job
            shown.value?.let { Tile(it, waiting = jobs.count { j -> j !== it && j.state is PrintJob.State.Waiting }) { opened = it.id } }
        }
        if (job != null) {
            val close = { opened = null }
            Sheet(
                open, close,
                title = when (state) {
                    is PrintJob.State.Done -> tr(R.string.ui_0198)
                    is PrintJob.State.Failed -> tr(R.string.ui_0199)
                    else -> tr(R.string.ui_0200)
                },
                foot = { DetailsFoot(job, desk, close) },
            ) { Details(job) }
        }
    }
}

private val STAGES get() = listOf("读取原片", "曝光", "显影", "印相", "扫描", "保存").map(::localizedLabel)

@Composable
private fun Tile(job: PrintJob, waiting: Int, onTap: () -> Unit) {
    val state = job.state
    val done = state is PrintJob.State.Done
    val side by animateDpAsState(if (done) 84.dp else 56.dp, spring(dampingRatio = 0.66f, stiffness = 420f), label = "side")
    val progress by animateFloatAsState(
        when (state) {
            is PrintJob.State.Done -> 1f
            is PrintJob.State.Working -> (job.stage + 1) / 6.5f
            else -> 0f
        },
        tween(400), label = "progress",
    )
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(done) { if (done) haptic.performHapticFeedback(HapticFeedbackType.LongPress) }

    val line = if (state is PrintJob.State.Failed) Ink.Rec else Ink.Amber
    val shade = Ink.PhotoShadow
    val description = when (state) {
        is PrintJob.State.Done -> tr(R.string.ui_0205)
        is PrintJob.State.Failed -> tr(R.string.ui_0206)
        else -> tr(R.string.ui_0207)
    }
    Box(Modifier.padding(6.dp)) {
        Box(Modifier.size(side).pressable(onClick = onTap).semantics { contentDescription = description }) {
            // the mount, and around it the line that follows the engine
            Canvas(Modifier.fillMaxSize()) {
                val corner = size.width * 0.25f
                val stroke = 2.dp.toPx()
                val inset = 2.dp.toPx()
                softShadow(Rect(Offset.Zero, size), corner, shade.copy(alpha = shade.alpha * .5f), 8.dp.toPx(), 18.dp.toPx(), -6.dp.toPx())
                drawRoundRect(MOUNT, cornerRadius = CornerRadius(corner))
                val around = ringPath(size, inset, corner - inset)
                drawPath(around, Color.White.copy(alpha = .16f), style = Stroke(stroke))
                val shownProgress = if (state is PrintJob.State.Failed) 1f else progress
                if (shownProgress > 0f) {
                    val measure = PathMeasure().apply { setPath(around, false) }
                    val part = Path()
                    measure.getSegment(0f, measure.length * shownProgress, part, true)
                    drawPath(part, line, style = Stroke(stroke, cap = StrokeCap.Round))
                }
            }
            val inner = (side * 0.25f - 5.dp).coerceAtLeast(2.dp)
            Box(
                Modifier.padding(5.dp).fillMaxSize().clip(RoundedCornerShape(inner)).background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                when (state) {
                    is PrintJob.State.Done -> Resolved(state.printed, Modifier.fillMaxSize())
                    is PrintJob.State.Failed -> Txt("!", Type.title, color = Ink.Rec)
                    else -> Loader(job.before, job.after, Modifier.fillMaxSize())
                }
            }
        }
        if (waiting > 0 && !done) {
            Box(
                Modifier.align(Alignment.BottomStart).size(22.dp).background(Ink.Amber, RoundedCornerShape(50)),
                contentAlignment = Alignment.Center,
            ) {
                Txt("+$waiting", Type.numMicro, color = Ink.AmberInk)
            }
        }
    }
}

/** What the tile is mounted on. */
private val MOUNT = Color(0xFF101012)

/** A rounded square drawn clockwise from the middle of its top edge, so that progress starts at twelve o'clock. */
private fun ringPath(size: Size, inset: Float, radius: Float): Path = Path().apply {
    val l = inset
    val t = inset
    val r = size.width - inset
    val b = size.height - inset
    val d = 2f * radius
    moveTo(size.width / 2f, t)
    lineTo(r - radius, t)
    arcTo(Rect(r - d, t, r, t + d), -90f, 90f, false)
    lineTo(r, b - radius)
    arcTo(Rect(r - d, b - d, r, b), 0f, 90f, false)
    lineTo(l + radius, b)
    arcTo(Rect(l, b - d, l + d, b), 90f, 90f, false)
    lineTo(l, t + radius)
    arcTo(Rect(l, t, l + d, t + d), 180f, 90f, false)
    lineTo(size.width / 2f, t)
}

/** One pass of the wave across the tile, in milliseconds. */
private const val SWEEP_MS = 850

/**
 * The photograph as GRID x GRID large pixels, with a wave running corner to
 * corner. In the wave a pixel opens into three bands -- the yellow, magenta
 * and cyan of the film's dye layers, stacked as they are in the emulsion --
 * and closes in the other picture's colour: original to developed on one pass, back on the next, so
 * the loop has no seam. Before the pixels have been read, grey ones do the same.
 */
@Composable
private fun Loader(before: IntArray?, after: IntArray?, modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "loader").animateFloat(
        0f, 2f, infiniteRepeatable(tween(2 * SWEEP_MS, easing = LinearEasing), RepeatMode.Restart), label = "turn",
    )
    Canvas(modifier) {
        val n = PrintDesk.GRID
        val cell = size.width / n
        val gap = cell * 0.08f
        val w = cell - gap
        val back = turn >= 1f
        val pass = turn - floor(turn)
        for (j in 0 until n) for (i in 0 until n) {
            val k = j * n + i
            val along = (i + j) / (2f * (n - 1))
            val t = ((pass - 0.7f * along) / 0.3f).coerceIn(0f, 1f)   // a narrow front: two diagonals open at a time
            val open = sin(PI.toFloat() * t)
            val changed = smooth(0.3f, 0.7f, t)
            val a = before?.get(k) ?: 0xff4a4a4a.toInt()
            val b = after?.get(k) ?: a
            val from = if (back) b else a
            val to = if (back) a else b
            val red = mix(from shr 16 and 0xff, to shr 16 and 0xff, changed)
            val green = mix(from shr 8 and 0xff, to shr 8 and 0xff, changed)
            val blue = mix(from and 0xff, to and 0xff, changed)
            val x = i * cell + gap / 2f
            val y = j * cell + gap / 2f
            if (open < 0.004f) {
                drawRect(Color(red, green, blue), Offset(x, y), Size(w, w))
            } else {
                // the film's three dye layers, top to bottom as in the emulsion: yellow (it holds
                // back blue), magenta (green), cyan (red). Each band is the pixel with one channel taken out.
                val slit = open * w * 0.1f
                val band = (w - 2f * slit) / 3f
                val keep = 1f - 0.94f * open
                val bandSize = Size(w, band)
                drawRect(Color(red, green, blue * keep), Offset(x, y), bandSize)
                drawRect(Color(red, green * keep, blue), Offset(x, y + band + slit), bandSize)
                drawRect(Color(red * keep, green, blue), Offset(x, y + 2f * (band + slit)), bandSize)
            }
        }
    }
}

private fun smooth(a: Float, b: Float, x: Float): Float {
    val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun mix(a: Int, b: Int, t: Float): Float = ((a + (b - a) * t) / 255f).coerceIn(0f, 1f)

/** The finished print coming clear: the same large pixels, finer at each step, until they are the picture. */
@Composable
private fun Resolved(printed: Printed, modifier: Modifier = Modifier) {
    val steps = remember(printed) {
        val shown = printed.shown
        val edge = min(shown.width, shown.height)
        val square = Bitmap.createBitmap(shown, (shown.width - edge) / 2, (shown.height - edge) / 2, edge, edge)
        listOf(PrintDesk.GRID * 2, PrintDesk.GRID * 4, PrintDesk.GRID * 8).map {
            Bitmap.createScaledBitmap(square, it, it, true).asImageBitmap()
        }
    }
    val full = remember(printed) { printed.shown.asImageBitmap() }
    val clear = remember(printed) { Animatable(0f) }
    LaunchedEffect(printed) { clear.animateTo(1f, tween(110 * (steps.size + 1), easing = LinearEasing)) }
    val level = (clear.value * (steps.size + 1)).toInt()
    if (level >= steps.size) {
        Image(bitmap = full, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop)
    } else {
        Canvas(modifier) {
            drawImage(
                steps[level],
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.None,
            )
        }
    }
}

@Composable
private fun Details(job: PrintJob) {
    val film = FilmEngine.catalog.film(job.look.film)?.name ?: job.look.film
    when (val state = job.state) {
        is PrintJob.State.Done -> {
            // the print lying on the sheet, on its paper
            val shade = Ink.PhotoShadow
            Box(Modifier.fillMaxWidth().heightIn(max = 340.dp).padding(top = 4.dp, bottom = 22.dp), contentAlignment = Alignment.Center) {
                Image(
                    bitmap = state.printed.shown.asImageBitmap(), contentDescription = tr(R.string.ui_0198),
                    modifier = Modifier
                        .drawBehind { softShadow(Rect(Offset.Zero, size), 0f, shade.copy(alpha = shade.alpha * .7f), 14.dp.toPx(), 30.dp.toPx(), -10.dp.toPx()) }
                        .background(Ink.Paper).padding(7.dp),
                    contentScale = ContentScale.Fit,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(film.uppercase(), Type.film, Modifier.weight(1f), color = Ink.GlassText, maxLines = 1)
                Txt("${state.printed.width} × ${state.printed.height}", Type.numSmall, color = Ink.GlassDim)
            }
            Gap(height = 6.dp)
            val location = if (state.printed.inGallery) {
                if (job.format == PrintFormat.DNG) tr(R.string.ui_0208, (APP_NAME))
                else tr(R.string.ui_0209, (APP_NAME))
            } else tr(R.string.ui_0210)
            Txt(location, Type.label, color = Ink.GlassDim, maxLines = 3)
            state.printed.highlightReport?.let { Txt(it.label(job.format), Type.micro, color = Ink.GlassDim) }
        }
        is PrintJob.State.Failed -> {
            Txt(state.reason, Type.body, color = Ink.GlassDim, maxLines = 6)
            Gap(height = 6.dp)
            Txt("${job.frame.name} · $film", Type.numSmall, color = Ink.GlassDim, maxLines = 2)
        }
        else -> {
            // the photograph coming out of the character matrix, as far as the engine has really got
            val small = remember(job.frame.thumb.path) { BitmapFactory.decodeFile(job.frame.thumb.path) }
            if (small != null) {
                val come by animateFloatAsState(
                    if (state is PrintJob.State.Waiting) 0.04f else (job.stage + 1f) / (Printer.STAGES + 1f), tween(900), label = "come",
                )
                GlyphField(
                    GlyphSubject.Picture(small, come), Modifier.fillMaxWidth().height(168.dp),
                    cell = 8.dp, strength = 0.9f,
                )
                Gap(height = 14.dp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(
                    if (state is PrintJob.State.Waiting) tr(R.string.ui_0211) else STAGES[job.stage.coerceIn(0, STAGES.lastIndex)],
                    Type.body, Modifier.weight(1f), color = Ink.Accent,
                )
                Txt(tr(R.string.ui_0212, (job.longEdge)), Type.numSmall, color = Ink.GlassDim)
            }
            Gap(height = 6.dp)
            Txt("${job.frame.name} · $film", Type.numSmall, color = Ink.GlassDim, maxLines = 2)
            Gap(height = 8.dp)
            Txt(tr(R.string.ui_0213), Type.label, color = Ink.GlassDim, maxLines = 2)
        }
    }
}

/** What can be done about the print the sheet is showing. */
@Composable
private fun RowScope.DetailsFoot(job: PrintJob, desk: PrintDesk, close: () -> Unit) {
    val context = LocalContext.current
    when (val state = job.state) {
        is PrintJob.State.Done -> {
            Btn(tr(R.string.ui_0214), {
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType(job.format.mime)
                            .putExtra(Intent.EXTRA_STREAM, state.printed.uri)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        null,
                    ),
                )
            }, Modifier.weight(1f), icon = Glyph.Share)
            Btn(tr(R.string.ui_0215), { close(); job.badgeHidden = true }, Modifier.weight(1f), BtnKind.Key)
        }
        is PrintJob.State.Failed -> {
            if (desk.canRetry(job)) Btn(tr(R.string.ui_0033), { close(); desk.retry(job) }, Modifier.weight(1f), BtnKind.Key)
            Btn(tr(R.string.ui_0216), { close(); job.badgeHidden = true }, Modifier.weight(1f))
        }
        else -> {
            Btn(tr(R.string.ui_0217), { close(); desk.stop(job) }, Modifier.weight(1f), BtnKind.Danger)
            Btn(tr(R.string.ui_0216), close, Modifier.weight(1f))
        }
    }
}
