package com.spektra.latent.data

import java.nio.ByteBuffer
import java.security.MessageDigest

/** One snapshot of an opaque, display-encoded sRGB proxy. No Bitmap scaling or 8-bit
 * round-trip: the canonical image can contain negative and super-white values. */
internal class CanonPixels(private val width: Int, private val height: Int, private val pixels: IntArray) {
    companion object {
        const val SIDE = 224
        const val NODES = 17 * 17 * 17
        private const val PLANE = SIDE * SIDE
    }

    init {
        require(width > 0 && height > 0 && width.toLong() * height == pixels.size.toLong())
        require(pixels.all { it ushr 24 == 255 })
    }

    // Same identity as ReferencePhotos: dimensions and ARGB in raster order. Hash a row
    // at a time so even the list overload needs only one full-size pixel buffer.
    fun fingerprint(): List<Byte> {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(ByteBuffer.allocate(8).putInt(width).putInt(height).array())
        val row = ByteBuffer.allocate(4 * width)
        val ints = row.asIntBuffer()
        for (y in 0 until height) {
            ints.rewind()
            ints.put(pixels, y * width, width)
            digest.update(row.array())
        }
        return digest.digest().toList()
    }

    /** NCHW float32, half-pixel bilinear resize, no antialias. For the restyler,
     * apply the first LUT to the four original pixels BEFORE mixing each sample. */
    fun tensor(lut: FloatArray? = null): FloatArray {
        require(lut == null || lut.size == NODES * 3)
        val image = FloatArray(3 * PLANE)
        val corners = FloatArray(12)
        val xScale = width.toFloat() / SIDE
        val yScale = height.toFloat() / SIDE
        for (y in 0 until SIDE) {
            val v = ((y + .5f) * yScale - .5f).coerceIn(0f, height - 1f)
            val top = v.toInt() * width
            val bottom = (v.toInt() + 1).coerceAtMost(height - 1) * width
            val dy = v - v.toInt()
            for (x in 0 until SIDE) {
                val u = ((x + .5f) * xScale - .5f).coerceIn(0f, width - 1f)
                val left = u.toInt()
                val right = (left + 1).coerceAtMost(width - 1)
                val dx = u - left
                sample(pixels[top + left], lut, corners, 0)
                sample(pixels[top + right], lut, corners, 3)
                sample(pixels[bottom + left], lut, corners, 6)
                sample(pixels[bottom + right], lut, corners, 9)
                for (c in 0..2) {
                    val a = mix(corners[c], corners[3+c], dx)
                    val b = mix(corners[6+c], corners[9+c], dx)
                    image[c * PLANE + y * SIDE + x] = mix(a, b, dy)
                }
            }
        }
        return image
    }

    private fun mix(a: Float, b: Float, t: Float) = (1f - t) * a + t * b

    private fun sample(argb: Int, lut: FloatArray?, out: FloatArray, i: Int) {
        val r = (argb ushr 16 and 255) / 255f
        val g = (argb ushr 8 and 255) / 255f
        val b = (argb and 255) / 255f
        if (lut == null) {
            out[i] = r; out[i+1] = g; out[i+2] = b
            return
        }
        // The input codes are already in [0,1]. At 1 use the last cell with weight 1.
        val ir = (r * 16).toInt().coerceAtMost(15)
        val ig = (g * 16).toInt().coerceAtMost(15)
        val ib = (b * 16).toInt().coerceAtMost(15)
        val dr = r * 16 - ir; val dg = g * 16 - ig; val db = b * 16 - ib
        fun row(p: Int) = mix(lut[p], lut[p+3], dr)
        fun slice(p: Int) = mix(row(p), row(p + 3*17), dg)
        val base = ((ib * 17 + ig) * 17 + ir) * 3
        for (c in 0..2) out[i+c] = mix(slice(base+c), slice(base+c + 3*17*17), db)
    }
}
