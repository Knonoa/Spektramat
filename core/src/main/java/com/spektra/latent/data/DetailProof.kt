package com.spektra.latent.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.spektra.latent.engine.DevelopCancelled
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.roundToInt

/** A read-only session, never a print job. Float intermediates live on the print lane only.
 * Published tiles belong to the view: never recycle a bitmap still on a GPU display list. */
internal class DetailProof private constructor(
    val print: Tiles, val before: Tiles, val sourceQuad: FloatArray, val overview: Bitmap,
) {
    internal class Tiles(val width: Int, val height: Int, private val tiles: List<Bitmap>) {
        /** Culling happens in local image coordinates, also for the rotated original. */
        fun draw(canvas: Canvas, paint: Paint) {
            val visible = canvas.clipBounds
            if (!visible.intersect(0, 0, width, height)) return
            val stride = (width + TILE - 1) / TILE
            val bounds = Rect()
            for (row in (visible.top.coerceAtLeast(0) / TILE)..((minOf(height, visible.bottom) - 1) / TILE)) {
                for (col in (visible.left.coerceAtLeast(0) / TILE)..((minOf(width, visible.right) - 1) / TILE)) {
                    val bitmap = tiles[row * stride + col]
                    val x = col * TILE; val y = row * TILE
                    bounds.set(x, y, x + bitmap.width, y + bitmap.height)
                    // A destination rect avoids Bitmap density scaling, even on a secondary display.
                    canvas.drawBitmap(bitmap, null, bounds, paint)
                }
            }
        }
    }

    class Busy : IOException()
    class TooLarge : IOException()
    class PreviewOnly : IOException()

    /** Single-use cancellation token. Closing a stale dialog cannot cancel a subsequent export. */
    class Request {
        @Volatile private var stopped = false
        fun cancel() { stopped = true; Printer.cancel(this) }

        suspend fun render(context: Context, frame: Frame, look: Look, progress: (Int) -> Unit): DetailProof {
            val pending = ArrayList<Bitmap>()
            try {
                return withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    fun check() { job.ensureActive(); if (stopped) throw DevelopCancelled() }
                    fun split(w: Int, h: Int, get: (Int, Int, Int, Int) -> Bitmap): Tiles {
                        val tiles = ArrayList<Bitmap>()
                        for (y in 0 until h step TILE) for (x in 0 until w step TILE) {
                            check()
                            val tile = get(x, y, minOf(TILE, w - x), minOf(TILE, h - y))
                            pending.add(tile)
                            tiles.add(tile)
                        }
                        return Tiles(w, h, tiles)
                    }
                    check()
                    if (!PrintStorage.renderGate.tryLock()) throw Busy()
                    try {
                        checkBudget(context, frame, look)
                        lateinit var before: Tiles
                        lateinit var quad: FloatArray
                        val print = Printer.developOriginal(context, frame, look, { stopped }, progress, this@Request) { source, rebate ->
                            if (source.previewOnly) throw PreviewOnly()
                            quad = rebate.pictureSource(source.width, source.height)
                            before = split(source.width, source.height, source::displayRegion)
                        }.use { pixels ->
                            check()
                            split(pixels.width, pixels.height, pixels::displayRegion)
                        }
                        check()
                        val ratio = minOf(1f, 320f / maxOf(print.width, print.height))
                        val overview = Bitmap.createBitmap((print.width * ratio).roundToInt().coerceAtLeast(1),
                            (print.height * ratio).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        pending.add(overview)
                        val canvas = Canvas(overview)
                        canvas.scale(overview.width.toFloat() / print.width, overview.height.toFloat() / print.height)
                        print.draw(canvas, Paint(Paint.FILTER_BITMAP_FLAG))
                        check()
                        DetailProof(print, before, quad, overview)
                    } finally { PrintStorage.renderGate.unlock() }
                }
            } catch (failure: Throwable) {
                // Also covers prompt cancellation between the IO result and main-thread delivery.
                pending.forEach { it.recycle() }
                throw failure
            }
        }
    }

    companion object {
        private const val TILE = 1024
        private const val MIB = 1024L * 1024

        // The decoder can hold an uncropped RAW, the engine has multiple full-frame float planes,
        // and a creative exposure can transiently open a second, much larger original. Estimate
        // each phase independently; this is a gate, not a guarantee against OS memory pressure.
        internal fun estimate(source: Long, base: Long, canvas: Long, layer: Long, creative: Boolean): Long {
            if (listOf(source, base, canvas).any { it !in 1..128_000_000L } || layer !in 0..128_000_000L)
                return Long.MAX_VALUE
            val decode = 48 * source
            val compose = if (creative) 64 * base + 48 * layer else 0L
            val develop = 32 * base + 60 * canvas
            return maxOf(decode, compose, develop) + 48 * MIB
        }

        private fun checkBudget(context: Context, frame: Frame, look: Look) {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            fun budget(): Long {
                if (memory.lowMemory) return 0L
                val free = (memory.availMem - memory.threshold).coerceAtLeast(0L)
                return minOf(free * 7 / 10, memory.totalMem * 2 / 5,
                    (if (manager.isLowRamDevice) 384 else 2560) * MIB)
            }
            val size = Decoder.probe(frame.file) ?: throw IOException("No original dimensions")
            val base = look.frameSize(size[0], size[1])
            val rebate = look.rebate(if (look.edge.on || look.date.on) Shooting.of(frame) else null,
                Library.frameSeed(frame), frame.number)
            val canvas = FilmEngine.developSize(base[0], base[1], rebate)
            fun IntArray.area() = this[0].toLong() * this[1]
            val creative = CreativeSource(context)
            val layer = look.creative.layers.filter { it.weight > 0f }.maxOfOrNull {
                Decoder.probe(creative.file(it))?.area() ?: throw IOException("No layer dimensions")
            } ?: 0L
            val required = estimate(size.area(), base.area(), canvas.area(), layer, look.creative.active)
            if (required > budget()) {
                // Drop only reloadable, unleased float proxies, not displayed bitmaps or disk caches.
                PhotoProxyStore.trimSharedMemory()
                manager.getMemoryInfo(memory)
                if (required > budget()) throw TooLarge()
            }
        }
    }
}
