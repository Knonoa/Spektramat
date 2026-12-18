package com.spektra.latent.engine

import kotlin.math.pow
import kotlin.math.sqrt

/** Display-referred reference statistics. No image, path or EXIF is retained. */
class ReferenceAnalysis private constructor(
    val colors: List<Float>, // three linear sRGB triples, dark to light
    val contrast: Float, val chroma: Float, val count: Int,
) {
    companion object {
        const val MAX_IMAGES = 12
        private val linear = DoubleArray(256) {
            val x = it / 255.0
            if (x <= .04045) x / 12.92 else ((x + .055) / 1.055).pow(2.4)
        }

        /** Quantile zones make a low-key photograph usable. Equal-luminance
         * pixels always stay together, regardless of orientation or ordering. */
        fun image(argb: IntArray): ReferenceAnalysis = measure(argb.size) { i, rgb ->
            val pixel = argb[i]
            for (c in 0..2) rgb[c] = channel(pixel, c)
            (pixel ushr 24) >= 224
        }

        internal fun channel(pixel: Int, c: Int) = linear[pixel ushr (16 - 8*c) and 255]

        // Optimisation must see sub-code-value changes; do not quantise each trial to 8 bits.
        internal fun linearImage(samples: DoubleArray): ReferenceAnalysis = measure(samples.size / 3) { i, rgb ->
            for (c in 0..2) rgb[c] = samples[3*i+c]
            true
        }

        private fun measure(size: Int, read: (Int, DoubleArray) -> Boolean): ReferenceAnalysis {
            val histogram = IntArray(256)
            val sums = DoubleArray(256 * 3)
            var saturation = 0.0
            var weight = 0.0
            val rgb = DoubleArray(3)
            for (index in 0 until size) {
                if (!read(index, rgb)) continue
                val (r, g, b) = rgb
                val y = .2126*r + .7152*g + .0722*b
                if (y < .001 || y > .995) continue // clipped pixels carry no useful hue
                val bin = (sqrt(y)*255).toInt()
                histogram[bin]++
                // Reduce the influence of intense subject colours and deep shadow noise.
                val max = maxOf(r, g, b)
                val sat = (max - minOf(r, g, b)) / (max + .015)
                val w = 1.0 / (1.0 + 3*sat*sat)
                saturation += sat * w
                weight += w
                val scale = w / (max + .015)
                sums[3*bin] += r*scale
                sums[3*bin+1] += g*scale
                sums[3*bin+2] += b*scale
            }
            val n = histogram.sum()
            require(n > 0 && n >= size / 200) { "No usable midtones" }
            fun quantile(q: Double): Int {
                var remaining = n*q
                for (i in histogram.indices) {
                    remaining -= histogram[i]
                    if (remaining <= 0) return i
                }
                return 255
            }
            val span = (quantile(.95) - quantile(.05))/255f
            val zones = DoubleArray(9)
            var seen = 0
            for (i in histogram.indices) {
                if (histogram[i] == 0) continue
                val rank = (seen + histogram[i]*.5)/n
                seen += histogram[i]
                for (zone in 0..2) {
                    val proximity = (1 - kotlin.math.abs(rank*3 - (zone+.5))).coerceAtLeast(0.0)
                    for (c in 0..2) zones[3*zone+c] += sums[3*i+c]*(proximity + .04)
                }
            }
            val colors = List(9) { i ->
                val k = i/3*3
                (zones[i] / maxOf(zones[k], zones[k+1], zones[k+2])).toFloat()
            }
            return ReferenceAnalysis(colors, span, (saturation/weight).toFloat(), 1)
        }

        /** Each photograph has one vote, independent of its resolution. */
        fun combine(images: List<ReferenceAnalysis>): ReferenceAnalysis {
            require(images.size in 1..MAX_IMAGES && images.all { it.count == 1 })
            fun average(get: (ReferenceAnalysis) -> Float) = images.map(get).sorted().average().toFloat()
            return ReferenceAnalysis(List(9) { i -> average { it.colors[i] } },
                average { it.contrast }, average { it.chroma }, images.size)
        }
    }
}
