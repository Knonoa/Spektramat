package com.spektra.latent.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.media.FaceDetector
import androidx.annotation.WorkerThread
import kotlin.math.ceil

/** Local cheek colour estimates for upright portraits, not a skin segmentation mask. */
internal object PortraitSamples {
    private const val MAX_FACES = 8
    private val empty = IntArray(0)

    /** Synchronous; call off the UI thread with a borrowed, opaque sRGB proxy (long edge <= 512). */
    @WorkerThread
    fun detect(input: Bitmap): IntArray {
        if (input.isRecycled) return empty
        val w = input.width and -2 // Drop only the last column for FaceDetector; no coordinate scaling.
        val h = input.height
        if (w < 40 || h < 40 || maxOf(input.width, h) > 512) return empty
        return try {
            val pixels = IntArray(w * h)
            val source = if (input.config == Bitmap.Config.HARDWARE) {
                input.copy(Bitmap.Config.ARGB_8888, false) ?: return empty
            } else input
            try { source.getPixels(pixels, 0, w, 0, 0, w, h) }
            finally { if (source !== input) source.recycle() }

            // Only the detector sees RGB_565. Measure the original sRGB values, not this copy.
            val faces = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
            val proxy = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.RGB_565)
            val count = try { FaceDetector(w, h, MAX_FACES).findFaces(proxy, faces) }
            finally { proxy.recycle() }
            if (count <= 0) return empty
            val mid = PointF()
            val result = IntArray(count * 2)
            var n = 0
            for (i in 0 until count) {
                val face = faces[i] ?: continue
                face.getMidPoint(mid)
                for (color in cheeks(pixels, w, mid.x, mid.y, face.eyesDistance(), face.confidence())) {
                    result[n++] = color
                }
            }
            result.copyOf(n)
        } catch (_: RuntimeException) { empty }
        catch (_: LinkageError) { empty } // Optional native detector missing on some builds.
        catch (_: OutOfMemoryError) { empty }
    }

    /** Ellipses below the eyes, away from the nose, lips and hairline. */
    internal fun cheeks(pixels: IntArray, width: Int, x: Float, y: Float, eyes: Float, confidence: Float): IntArray {
        val height = pixels.size / width
        if (confidence !in .5f..1f || eyes !in 20f..minOf(width, height).toFloat() ||
            x !in eyes * .5f..width - eyes * .5f || y !in 0f..height.toFloat()) return empty
        val cy = y + .42f * eyes
        val left = cheek(pixels, width, x - .53f * eyes, cy, eyes)
        val right = cheek(pixels, width, x + .53f * eyes, cy, eyes)
        return when {
            left == null -> if (right == null) empty else intArrayOf(right)
            right == null || left == right -> intArrayOf(left)
            else -> intArrayOf(left, right)
        }
    }

    private fun cheek(pixels: IntArray, width: Int, cx: Float, cy: Float, eyes: Float): Int? {
        val rx = .16f * eyes
        val ry = .14f * eyes
        if (cx - rx < 0 || cy - ry < 0 || cx + rx > width || cy + ry > pixels.size / width) return null
        val red = IntArray(256); val green = IntArray(256); val blue = IntArray(256)
        var area = 0
        var valid = 0
        for (y in (cy - ry).toInt() until ceil(cy + ry).toInt()) {
            val dy = (y + .5f - cy) / ry
            for (x in (cx - rx).toInt() until ceil(cx + rx).toInt()) {
                val dx = (x + .5f - cx) / rx
                if (dx * dx + dy * dy > 1f) continue
                area++
                val p = pixels[y * width + x]
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                // Reject clipping, near-neutral noise and extreme casts, including vivid reds.
                val chroma = r - b
                if (Color.alpha(p) != 255 || r !in 30..249 || chroma < 10 || r - g < 4 ||
                    g - b < -.18f * chroma || g - b > .87f * chroma || minOf(g, b) < .2f * r) continue
                red[r]++; green[g]++; blue[b]++; valid++
            }
        }
        if (valid < 12 || valid * 2 < area) return null
        // Channel medians keep a few shadows or specular highlights from pulling the sample.
        fun median(histogram: IntArray): Int {
            var remaining = valid / 2
            for (i in histogram.indices) {
                remaining -= histogram[i]
                if (remaining < 0) return i
            }
            return 255
        }
        return Color.rgb(median(red), median(green), median(blue))
    }
}
