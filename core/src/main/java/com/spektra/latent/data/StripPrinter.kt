package com.spektra.latent.data

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import com.spektra.latent.engine.DevelopCancelled
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.engine.PhotoPixels
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.Look
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Shooting
import com.spektra.latent.model.StripFrame
import com.spektra.latent.model.StripEdge
import com.spektra.latent.model.StripLayout
import com.spektra.latent.model.StripProfile
import com.spektra.latent.model.StripRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class StripImprint(val lines: List<String>, val back: DateBack)

/** Preview and export share the same gate, sprockets and sleeve geometry. */
internal object StripArt {
    private val film = Color.rgb(39, 25, 24)
    private val perforation = Color.rgb(10, 9, 11)
    private val print = Color.rgb(213, 151, 105)
    private val sleeve = Color.rgb(39, 44, 51)

    fun draw(canvas: Canvas, layout: StripLayout, strip: FilmStrip, negative: Boolean = false,
             filter: (Long) -> ColorMatrixColorFilter? = { null },
             imprint: (Long) -> StripImprint? = { null },
             placeholders: Boolean = true,
             onLightTable: Boolean = false,
             image: (Int) -> Pair<StripFrame, Bitmap>?) {
        if (strip.usesViewerGeometry) {
            drawViewingRoll(canvas, layout, strip, negative, filter, imprint, placeholders, onLightTable, image)
            return
        }
        val s = layout.scale.toFloat()
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun rect(r: StripRect, color: Int) {
            p.color = color
            canvas.drawRect(r.x.toFloat(), r.y.toFloat(), r.right.toFloat(), r.bottom.toFloat(), p)
        }
        if (layout.sleeve) {
            canvas.drawColor(Color.rgb(23, 27, 32))
            p.color = Color.rgb(216, 226, 237)
            p.textSize = 3.8f * s
            p.typeface = Typeface.MONOSPACE
            canvas.save()
            canvas.clipRect(6f * s, 0f, layout.width - 6f * s, 15f * s)
            canvas.drawText("135  /  ${strip.name}", 6f * s, 9f * s, p)
            p.color = Color.rgb(147, 166, 185)
            p.textSize = 2.5f * s
            canvas.drawText("SPEKTRAMAT  ·  ${strip.rollCode}  ·  ${layout.cells.size}F", 6f * s, 13f * s, p)
            canvas.restore()
        } else canvas.drawColor(perforation)

        repeat(layout.rows) { row ->
            val rail = layout.rail(row)
            if (layout.sleeve) {
                rect(StripRect(rail.x - (2 * s).toInt(), rail.y - s.toInt(), rail.w + (4 * s).toInt(), rail.h + (2 * s).toInt()), sleeve)
                p.color = Color.rgb(106, 120, 137)
                p.strokeWidth = .16f * s
                canvas.drawLine(rail.x - s, rail.y - s, rail.right + s, rail.y - s, p)
                canvas.drawLine(rail.x - s, rail.bottom + s, rail.right + s, rail.bottom + s, p)
            }
            canvas.save()
            // Draw the rails in roll coordinates. The pictures themselves are never rotated.
            canvas.translate(rail.x.toFloat(), rail.y.toFloat())
            if (layout.vertical) { canvas.translate(rail.w.toFloat(), 0f); canvas.rotate(90f) }
            val length = layout.occupiedLength(row).toFloat()
            val track = 30f * s
            val continuous = !layout.sleeve
            val silhouette = Path().apply {
                if (continuous) {
                    moveTo(0f, 10f * s); lineTo(5f * s, 10f * s); lineTo(10f * s, 0f)
                    lineTo(length - 3f * s, 0f); lineTo(length, 3f * s); lineTo(length, track - 3f * s)
                    lineTo(length - 3f * s, track); lineTo(0f, track); close()
                } else addRect(0f, 0f, length, track, Path.Direction.CW)
            }
            canvas.clipPath(silhouette)
            p.color = film
            canvas.drawPath(silhouette, p)
            p.color = Color.rgb(86, 54, 42)
            p.strokeWidth = .16f * s
            canvas.drawLine(0f, 4.6f * s, length, 4.6f * s, p)
            canvas.drawLine(0f, 25.4f * s, length, 25.4f * s, p)
            p.color = perforation
            var u = s
            while (u + 2.3f * s < length) {
                canvas.drawRoundRect(u, .85f * s, u + 2.15f * s, 2.7f * s, .36f * s, .36f * s, p)
                canvas.drawRoundRect(u, 27.3f * s, u + 2.15f * s, 29.15f * s, .36f * s, .36f * s, p)
                u += 3.875f * s
            }
            p.typeface = Typeface.MONOSPACE
            p.color = print
            p.textSize = 1.48f * s
            repeat(layout.occupiedIn(row)) { col ->
                val i = row * layout.columns + col
                val x = layout.leadLength() + col * layout.pitch * s
                val number = (i + 1).toString().padStart(2, '0')
                canvas.drawText("$number  ▸   SPEKTRAMAT 135", x + .45f * s, 4.26f * s, p)
                canvas.drawText("${strip.rollCode}  ·  $number", x + 15f * s, 27f * s, p)
            }
            if (continuous) {
                canvas.drawText("135 / START", 2f * s, 17f * s, p)
                canvas.save()
                canvas.clipRect(2f * s, 17.5f * s, layout.leadLength() - s, 24f * s)
                canvas.drawText(strip.name, 2f * s, 21f * s, p)
                canvas.restore()
                canvas.drawText("END", length - layout.tailLength() + 2f * s, 17f * s, p)
            }
            canvas.restore()
        }
        layout.cells.forEachIndexed { i, r ->
            rect(r, Color.rgb(17, 16, 19))
            image(i)?.let { (setting, bitmap) ->
                val src = setting.crop(bitmap.width, bitmap.height, layout.vertical)
                p.color = Color.WHITE
                canvas.drawBitmap(bitmap, Rect(src.x, src.y, src.right, src.bottom), Rect(r.x, r.y, r.right, r.bottom), p)
            }
        }
    }

    /** Stylized openings on the viewer's nominal film geometry; the native workbench has its own optical gate. */
    fun opening(cell: StripRect, layout: StripLayout, strip: FilmStrip): Path? {
        val shape = strip.viewingGate.let {
            if (it != "auto") it else when (strip.profile) {
                StripProfile.Six45 -> "rounded"
                StripProfile.Six8 -> "shouldered"
                else -> "square"
            }
        }
        if (shape == "square") return null
        val placed = Path()
        val w = (if (layout.vertical) cell.h else cell.w).toFloat()
        val h = (if (layout.vertical) cell.w else cell.h).toFloat()
        val mm = 2f * layout.pixelScale
        val r = minOf(minOf(w, h) / 5f, when (shape) {
            "rounded" -> .55f * mm; "eared" -> .60f * mm
            "shouldered" -> 1.40f * mm; else -> 1.0f * mm
        })
        when (shape) {
            "rounded" -> placed.addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW)
            "eared" -> {
                val ear = minOf(3f * r, w / 4f)
                placed.moveTo(0f, 0f); placed.quadTo(ear / 2f, r, ear, r)
                placed.lineTo(w - ear, r); placed.quadTo(w - ear / 2f, r, w, 0f)
                placed.lineTo(w, h); placed.quadTo(w - ear / 2f, h - r, w - ear, h - r)
                placed.lineTo(ear, h - r); placed.quadTo(ear / 2f, h - r, 0f, h); placed.close()
            }
            "shouldered" -> {
                placed.moveTo(0f, r); placed.quadTo(r / 2f, r, r, 0f)
                placed.lineTo(w - r, 0f); placed.quadTo(w - r / 2f, r, w, r)
                placed.lineTo(w, h); placed.lineTo(0f, h); placed.close()
            }
            "kicked" -> {
                placed.moveTo(0f, r); placed.lineTo(r, 0f); placed.lineTo(w - r, 0f)
                placed.lineTo(w, r); placed.lineTo(w, h - r); placed.lineTo(w - r, h)
                placed.lineTo(r, h); placed.lineTo(0f, h - r); placed.close()
            }
            else -> return null
        }
        placed.transform(android.graphics.Matrix().apply {
            if (layout.vertical) { setRotate(90f); postTranslate(cell.right.toFloat(), cell.y.toFloat()) }
            else setTranslate(cell.x.toFloat(), cell.y.toFloat())
        })
        return placed
    }

    fun mask(cell: StripRect, layout: StripLayout, strip: FilmStrip): Bitmap? {
        val local = StripRect(0, 0, cell.w, cell.h)
        val path = opening(local, layout, strip) ?: return null
        return Bitmap.createBitmap(local.w, local.h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        }
    }

    private val digits = arrayOf("abcdef", "bc", "abged", "abgcd", "fgbc", "afgcd", "afgedc", "abc", "abcdefg", "abcdfg")

    private fun drawImprint(canvas: Canvas, p: Paint, stamp: StripImprint, width: Float, margin: Float,
                            mm: Float, sprockets: Boolean, negative: Boolean) {
        val available = if (sprockets) minOf(margin, .65f * mm) else margin - .45f * mm
        if (available <= 0f) return
        val h = minOf((if (sprockets) .56f else .85f) * mm * stamp.back.size / 100f,
            available / (stamp.lines.size * 1.18f))
        val brightness = ((stamp.back.brightness + 2f) / 10f).coerceIn(0f, 1f)
        p.color = if (negative) Color.rgb(253, 184, 107) else Color.rgb(255, 157, 78)
        p.alpha = ((105 + 150 * brightness) * stamp.back.opacity.coerceIn(0f, 100f) / 100f).toInt()
        stamp.lines.forEachIndexed { i, text ->
            val lcd = stamp.back.face == "lcd" && text.all { it.isDigit() || it in " :'" }
            val top = i * h * 1.18f
            if (lcd) {
                val scale = minOf(h, width / (text.length * .83f + .2f))
                val step = .78f * scale
                var x = width - text.length * step
                val t = .11f * scale
                for (ch in text) {
                    if (ch in '0'..'9') for (seg in digits[ch - '0']) {
                        val y = top + when (seg) { 'g' -> .445f * scale; 'd' -> .89f * scale; 'e', 'c' -> .55f * scale; else -> 0f }
                        if (seg in "agd") canvas.drawRect(x + t, y, x + .47f * scale, y + t, p)
                        else {
                            val side = x + if (seg in "bc") .48f * scale else 0f
                            canvas.drawRect(side, y + t * .5f, side + t, y + .40f * scale, p)
                        }
                    } else if (ch == ':') {
                        canvas.drawRect(x + 2*t, top + 2*t, x + 3*t, top + 3*t, p)
                        canvas.drawRect(x + 2*t, top + 6*t, x + 3*t, top + 7*t, p)
                    } else if (ch == '\'') canvas.drawRect(x + 2*t, top, x + 3*t, top + 2*t, p)
                    x += step
                }
            } else {
                p.textSize = h * 1.35f
                val measured = p.measureText(text)
                if (measured > width) p.textSize *= width / measured
                val x = width - p.measureText(text)
                if (stamp.back.face == "dots") {
                    // Use the same tiny grid for preview/export; the board never touches the photo pixels.
                    val metrics = p.fontMetrics
                    val layer = canvas.save()
                    val step = h / 5f
                    val clip = Path()
                    p.getTextPath(text, 0, text.length, x, top - metrics.ascent, clip)
                    canvas.clipPath(clip)
                    var yy = top + step / 2f
                    while (yy < top + h * 1.17f) {
                        var xx = x + step / 2f
                        while (xx < width) { canvas.drawCircle(xx, yy, step * .43f, p); xx += step }
                        yy += step
                    }
                    canvas.restoreToCount(layer)
                } else canvas.drawText(text, x, top + h, p)
            }
        }
        p.alpha = 255
    }

    private fun drawViewingRoll(canvas: Canvas, layout: StripLayout, strip: FilmStrip, negative: Boolean,
                                filter: (Long) -> ColorMatrixColorFilter?, imprint: (Long) -> StripImprint?,
                                placeholders: Boolean, onLightTable: Boolean, image: (Int) -> Pair<StripFrame, Bitmap>?) {
        val s = layout.pixelScale * 1.8f
        val clean = strip.viewingEdge == StripEdge.Clean
        val sprockets = strip.viewingEdge == StripEdge.Perforated
        val physical = strip.profile != null
        val mm = 2f * layout.pixelScale
        val board = Color.rgb(234, 228, 213)
        val base = if (negative) Color.rgb(136, 65, 26) else Color.rgb(30, 25, 22)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (!onLightTable) canvas.drawColor(board)
        repeat(layout.rows) { row ->
            val rail = layout.rail(row)
            canvas.save()
            canvas.translate(rail.x.toFloat(), rail.y.toFloat())
            if (layout.vertical) { canvas.translate(rail.w.toFloat(), 0f); canvas.rotate(90f) }
            val length = layout.occupiedLength(row).toFloat()
            val track = layout.track * layout.pixelScale
            // Leave the perforations and the space between rows open on the light table.
            val cutout = if (onLightTable && sprockets) Path().apply {
                fillType = Path.FillType.EVEN_ODD
                addRect(0f, 0f, length, track, Path.Direction.CW)
            } else null
            if (cutout == null && (!onLightTable || !clean)) {
                p.color = if (clean) board else base
                canvas.drawRect(0f, 0f, length, track, p)
            }
            if (sprockets) {
                p.color = board
                val holeLength = if (physical) 1.98f * mm else 2.7f * s
                val top = if (physical) 2f * mm else .8f * s
                val bottom = if (physical) 4.80f * mm else 3.55f * s
                val radius = if (physical) .50f * mm else .55f * s
                val step = if (physical) 4.75f * mm else 7.5f * s
                var x = if (physical) 1.0f * mm else 2f * s
                while (x + holeLength <= length - (if (physical) .6f * mm else 1.3f * s)) {
                    if (cutout == null) {
                        canvas.drawRoundRect(x, top, x + holeLength, bottom, radius, radius, p)
                        canvas.drawRoundRect(x, track - bottom, x + holeLength, track - top, radius, radius, p)
                    } else {
                        cutout.addRoundRect(x, top, x + holeLength, bottom, radius, radius, Path.Direction.CW)
                        cutout.addRoundRect(x, track - bottom, x + holeLength, track - top, radius, radius, Path.Direction.CW)
                    }
                    x += step
                }
            }
            cutout?.let { p.color = base; canvas.drawPath(it, p) }
            if (!clean && (!physical || sprockets)) {
                p.color = if (negative) Color.rgb(177, 99, 51) else Color.rgb(66, 54, 43)
                p.strokeWidth = .24f * s
                val line = layout.rebate * layout.pixelScale - .13f * s
                canvas.drawLine(0f, line, length, line, p)
                canvas.drawLine(0f, track - line, length, track - line, p)
            }
            canvas.restore()
        }
        p.typeface = Typeface.MONOSPACE
        val labelSize = if (physical) (if (sprockets) 1.55f else 1.75f) * mm else 2.2f * s
        layout.cells.forEachIndexed { i, cell ->
            val dst = Rect(cell.x, cell.y, cell.right, cell.bottom)
            val clip = canvas.save()
            opening(cell, layout, strip)?.let(canvas::clipPath)
            p.color = if (negative) Color.rgb(92, 45, 24) else Color.rgb(48, 44, 40)
            if (placeholders) canvas.drawRect(dst, p)
            image(i)?.let { (setting, bitmap) ->
                val src = setting.crop(bitmap.width, bitmap.height, cell.w.toDouble() / cell.h)
                p.color = Color.WHITE
                p.colorFilter = filter(setting.id)
                canvas.drawBitmap(bitmap, Rect(src.x, src.y, src.right, src.bottom), dst, p)
                p.colorFilter = null
            }
            canvas.restoreToCount(clip)
            if (!clean) {
                // Frame numbers stay on the rebate, outside the pixels replaced by the export renderer.
                p.color = Color.rgb(235, 166, 108)
                p.textSize = labelSize
                val number = (i + 1).toString().padStart(2, '0')
                val label = when {
                    !physical -> "${number}A"
                    sprockets -> number
                    i % layout.columns == 0 -> "120  $number"
                    else -> number
                }
                val offset = when {
                    !physical -> .45f * s
                    sprockets -> 3.85f * mm // ISO 1007 places the edge number outside the holes.
                    else -> .52f * mm
                }
                if (layout.vertical) {
                    canvas.save()
                    canvas.translate(cell.right + offset, cell.y + 1.2f * s)
                    canvas.rotate(90f)
                    canvas.drawText(label, 0f, 0f, p)
                    canvas.restore()
                } else {
                    canvas.drawText(label, cell.x + 1.2f * s, cell.y - offset, p)
                }
                imprint(strip.frames[i].id)?.let { stamp ->
                    val layer = canvas.save()
                    val inset = .16f * mm
                    if (layout.vertical) {
                        canvas.translate(cell.x - inset, cell.y.toFloat())
                        canvas.rotate(90f)
                    } else canvas.translate(cell.x.toFloat(), cell.bottom + inset)
                    drawImprint(canvas, p, stamp, (if (layout.vertical) cell.h else cell.w) - mm,
                        layout.rebate * layout.pixelScale - inset, mm, sprockets, negative)
                    canvas.restoreToCount(layer)
                }
            }
        }
    }

}

internal object StripPrinter {
    private val model = PhotoModel(outputColorSpace = "sRGB", outputCctfEncoding = true)

    private fun savedLook(frame: Frame, strip: FilmStrip) = strip.recipe?.let(frame.look::withRecipe) ?: frame.look
    internal fun hasImprint(frame: Frame, strip: FilmStrip) = strip.backFor(savedLook(frame, strip)) != null

    internal fun look(frame: Frame, strip: FilmStrip) =
        savedLook(frame, strip).let {
            it.copy(format = if (!strip.usesViewerGeometry) "135" else strip.profile?.format?.id ?: it.format,
                date = if (strip.usesViewerGeometry) DateBack() else it.date,
                aspect = if (!strip.usesViewerGeometry) it.aspect else "", edge = it.edge.copy(on = false),
                model = it.model.copy(outputColorSpace = model.outputColorSpace, outputCctfEncoding = true))
        }

    internal fun imprint(frame: Frame, strip: FilmStrip, shot: Shooting? = null): StripImprint? {
        val back = strip.backFor(savedLook(frame, strip)) ?: return null
        if (shot == null) return null
        val local = DateBack.parseDate(back.manual)?.let { shot.withDate(it[0], it[1], it[2]) } ?: shot
        val lines = buildList {
            if (back.face != "data") local.dateText(back.order).takeIf(String::isNotBlank)?.let(::add)
            if (back.face == "data" || back.withData) local.dataText.takeIf(String::isNotBlank)?.let(::add)
        }
        return lines.takeIf { it.isNotEmpty() }?.let { StripImprint(it, back) }
    }

    suspend fun proxy(context: Context, frame: Frame, strip: FilmStrip): Bitmap = withContext(Dispatchers.IO) {
        val look = look(frame, strip)
        val edge = 320
        val decoded = PhotoProxyStore.get(context).acquire(frame, look.aspect, look.lensShading, edge)
        val prepared = if (look.creative.active) decoded.use { CreativeSource(context).apply(it, look, edge) } else decoded
        prepared.use {
            currentCoroutineContext().ensureActive()
            FilmEngine.proofFloat(it, look.photoGrade(), look.photoOrder(frame.id * 7919L + 1L, Shooting.of(frame),
                Library.frameSeed(frame), frame.number), look.finish(), look.finishTable()).use { pixels -> pixels.display(0) }
        }
    }

    suspend fun print(context: Context, strip: FilmStrip, frames: List<Frame>, format: PrintFormat,
                      checkHighlights: Boolean, shouldStop: () -> Boolean, onProgress: (Int) -> Unit,
                      outputKey: String? = null): Printed =
        withContext(Dispatchers.IO) {
            require(format == PrintFormat.JPEG || format == PrintFormat.PNG)
            require(frames.map { it.id } == strip.frames.map { it.id })
            val job = currentCoroutineContext()
            fun stopRequested(): Boolean { job.ensureActive(); return shouldStop() }
            fun check() { if (stopRequested()) throw DevelopCancelled() }
            PrintStorage.renderGate.withLock {
                check()
                val layout = StripLayout.output(strip)
                val isPng = format == PrintFormat.PNG
                val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
                var temp: File? = null
                var mask: Bitmap? = null
                try {
                    val canvas = Canvas(bitmap)
                    val shots = frames.associate { frame -> check(); frame.id to Shooting.of(frame) }
                    val stamps = frames.associate { it.id to imprint(it, strip, shots[it.id]) }
                    StripArt.draw(canvas, layout, strip, imprint = { stamps[it] }, placeholders = false) { null }
                    if (isPng) mask = StripArt.mask(layout.cells.first(), layout, strip)
                    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
                    if (isPng) {
                        // No other strip owns the render lane; a spool left by a killed process has no reader.
                        context.cacheDir.listFiles { f -> f.name.startsWith("strip-float-") && f.name.endsWith(".tmp") }
                            ?.forEach { it.delete() }
                        temp = File.createTempFile("strip-float-", ".tmp", context.cacheDir)
                    }
                    val spool = temp?.let { RandomAccessFile(it, "rw") }
                    spool.use { raw ->
                        var total = 0; var near = 0; var over = 0
                        for ((i, frame) in frames.withIndex()) {
                            check()
                            try {
                                val look = look(frame, strip)
                                val target = layout.cells[i]
                                val decoded = Decoder.decode(frame.file, 0, look.lensShading, look.aspect)
                                val prepared = if (look.creative.active) decoded.use { CreativeSource(context).apply(it, look, 0) } else decoded
                                val order = look.photoOrder(frame.id * 7919L + 1L, shots[frame.id], Library.frameSeed(frame), frame.number)
                                val rendered = prepared.use { original ->
                                    Printer.withNativeCancellation {
                                        check()
                                        FilmEngine.developFloat(original, look.photoGrade(), order, look.finish(), look.finishTable())
                                    }
                                }
                                rendered.use { output ->
                                    check()
                                    val crop = strip.frames[i].crop(output.width, output.height, target.w.toDouble() / target.h)
                                    output.cropScaled(crop.x, crop.y, crop.w, crop.h, target.w, target.h).use { pixels ->
                                        if (checkHighlights) {
                                            val dates = order.rebate.dateBounds(output.width, output.height, look.formatUm / 1000f)
                                            for (j in dates.indices) dates[j] = if (j % 2 == 0)
                                                (dates[j] * output.width - crop.x) / crop.w else (dates[j] * output.height - crop.y) / crop.h
                                            val report = HighlightCheck.inspect(pixels, format, floatArrayOf(), dates, false, ::check).report
                                            total += report.total; near += report.near; over += report.over
                                        }
                                        if (raw != null) writeCell(raw, pixels, target, ::check)
                                        else {
                                            val photo = pixels.display(0)
                                            val layer = canvas.save()
                                            try {
                                                StripArt.opening(target, layout, strip)?.let(canvas::clipPath)
                                                canvas.drawBitmap(photo, null, Rect(target.x, target.y, target.right, target.bottom), paint)
                                            } finally { canvas.restoreToCount(layer); photo.recycle() }
                                        }
                                    }
                                }
                            } catch (e: IOException) {
                                if (e is DevelopCancelled) throw e
                                throw IOException(tr(R.string.ui_0942, (i + 1), (frame.name), (e.message ?: "无法渲染")), e)
                            } catch (e: IllegalArgumentException) {
                                throw IOException(tr(R.string.ui_0942, (i + 1), (frame.name), (e.message ?: "无法渲染")), e)
                            }
                            onProgress(i + 1)
                        }
                        check()
                        val report = if (checkHighlights) HighlightReport(total, near, over) else null
                        val name = "FilmStrip_${strip.name}_${System.currentTimeMillis()}.${format.extension}"
                        val token = outputKey?.let { PrintStorage.Output(it, layout.width, layout.height, report) }
                        val saved = PrintStorage.save(context, name, format.mime, shouldStop = ::stopRequested, output = token) { output ->
                            if (raw == null) {
                                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output)) throw IOException(tr(R.string.ui_0943))
                            } else {
                                val reader = Scanlines(layout, bitmap, raw, mask)
                                PhotoPng.writeRows(context, layout.width, layout.height, model, output, ::stopRequested, reader::fill)
                            }
                        }
                        Printed(saved.uri, layout.width, layout.height, null, saved.inGallery, report, saved.location)
                    }
                } finally { bitmap.recycle(); mask?.recycle(); temp?.delete() }
            }
        }

    /** The matte may be 8 bit artwork; the individual photos in a PNG never pass through it. */
    private fun writeCell(file: RandomAccessFile, pixels: PhotoPixels, target: StripRect, check: () -> Unit) {
        val src = pixels.pixels().asFloatBuffer()
        val row = ByteBuffer.allocate(target.w * 12).order(ByteOrder.LITTLE_ENDIAN)
        val values = row.asFloatBuffer()
        for (y in 0 until target.h) {
            if (y % 32 == 0) check()
            val start = y * target.w * 3
            for (x in 0 until target.w * 3) values.put(x, src[start + x])
            file.write(row.array())
        }
    }

    private class Scanlines(val layout: StripLayout, val bitmap: Bitmap, val raw: RandomAccessFile, val mask: Bitmap?) {
        private val native = IntArray(layout.width)
        private val rowBytes = layout.cells.first().w * 12
        private val cellBytes = rowBytes.toLong() * layout.cells.first().h
        private val bytes = ByteArray(rowBytes)
        private val gateRow = mask?.let { IntArray(it.width) }
        private val floats = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        fun fill(y: Int, samples: FloatArray) {
            bitmap.getPixels(native, 0, layout.width, 0, y, layout.width, 1)
            for (x in native.indices) {
                val p = native[x]
                samples[3 * x] = (p shr 16 and 255) / 255f
                samples[3 * x + 1] = (p shr 8 and 255) / 255f
                samples[3 * x + 2] = (p and 255) / 255f
            }
            layout.cells.forEachIndexed { i, cell ->
                if (y in cell.y until cell.bottom) {
                    raw.seek(i * cellBytes + (y - cell.y).toLong() * rowBytes)
                    raw.readFully(bytes)
                    floats.position(0)
                    if (mask == null || gateRow == null) floats.get(samples, cell.x * 3, cell.w * 3)
                    else {
                        mask.getPixels(gateRow, 0, cell.w, 0, y - cell.y, cell.w, 1)
                        for (x in gateRow.indices) {
                            val alpha = Color.alpha(gateRow[x]) / 255f
                            if (alpha == 0f) continue
                            for (c in 0..2) {
                                val k = (cell.x + x) * 3 + c
                                val value = floats[x * 3 + c]
                                samples[k] = if (alpha == 1f) value else samples[k] * (1f - alpha) + value * alpha
                            }
                        }
                    }
                }
            }
        }
    }
}
