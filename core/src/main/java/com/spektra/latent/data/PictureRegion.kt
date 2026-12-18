package com.spektra.latent.data

/** Normalized picture gate shared by display histograms and floating-point metering.
 * Empty means an unframed image. Rebate gates are convex, in either winding;
 * date and data imprints are separate LTRB rectangles. No per-pixel allocation. */
internal class PictureRegion(gate: FloatArray, private val dates: FloatArray) {
    private val left: Float
    private val top: Float
    private val right: Float
    private val bottom: Float
    private val polygon: FloatArray?

    init {
        when (gate.size) {
            0 -> { left = 0f; top = 0f; right = 1f; bottom = 1f; polygon = null }
            4 -> { left = gate[0]; top = gate[1]; right = gate[2]; bottom = gate[3]; polygon = null }
            8 -> {
                left = minOf(gate[0], gate[2], gate[4], gate[6])
                top = minOf(gate[1], gate[3], gate[5], gate[7])
                right = maxOf(gate[0], gate[2], gate[4], gate[6])
                bottom = maxOf(gate[1], gate[3], gate[5], gate[7])
                // Most gates are axis-aligned. Avoid four cross products on
                // every pixel of a full-resolution export in this case.
                polygon = gate.takeUnless {
                    (0..6 step 2).all { i ->
                        val j = (i + 2) % 8
                        (gate[i] == gate[j]) xor (gate[i + 1] == gate[j + 1])
                    } && gate[0] != gate[4] && gate[1] != gate[5]
                }
            }
            else -> error("Expected an empty gate, rectangle or quadrilateral")
        }
    }

    fun contains(x: Float, y: Float): Boolean {
        if (!(x >= left && x < right && y >= top && y < bottom)) return false
        val q = polygon
        if (q != null) {
            var positive = false
            var negative = false
            for (i in 0..6 step 2) {
                val j = (i + 2) % 8
                val cross = (q[j] - q[i]) * (y - q[i + 1]) - (q[j + 1] - q[i + 1]) * (x - q[i])
                if (cross > 0f) positive = true else if (cross < 0f) negative = true
                if (positive && negative) return false
            }
            if (!positive && !negative) return false
        }
        for (i in 0..dates.size - 4 step 4) {
            if (x >= dates[i] && x < dates[i + 2] && y >= dates[i + 1] && y < dates[i + 3]) return false
        }
        return true
    }
}
