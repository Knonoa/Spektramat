package com.spektra.latent.engine

/** Borrow CanonCGT's two output tensors for one fit. Coordinates are sRGB codes;
 * spectral refinement sees the decoded result, not the intermediate canonical image. */
internal class ReferenceLutPair private constructor(private val first: FloatArray, private val second: FloatArray) {
    companion object {
        private const val N = 17
        private const val ELEMENTS = N*N*N*3

        fun from(neural: Pair<FloatArray, FloatArray>?): ReferenceLutPair? {
            fun valid(lut: FloatArray) = lut.size == ELEMENTS && lut.all { it.isFinite() }
            if (neural == null || !valid(neural.first) || !valid(neural.second)) return null
            return ReferenceLutPair(neural.first, neural.second)
        }
    }

    /** Interleaved input and output. Evaluate both stages at each probe / 33³ node;
     * precomposing a 17³ table would discard restyler detail between those nodes. */
    fun predict(code: FloatArray): DoubleArray {
        val rgb = DoubleArray(code.size)
        for (i in code.indices step 3) {
            sample(first, code[i].toDouble(), code[i+1].toDouble(), code[i+2].toDouble(), rgb, i)
            sample(second, rgb[i], rgb[i+1], rgb[i+2], rgb, i)
            for (j in i..i+2) rgb[j] = MatchPolicy.decode(rgb[j])
        }
        return rgb
    }

    // grid_sample(align_corners=true, padding_mode=border). Clamp coordinates only,
    // not the eight values being interpolated. Android [1,4913,3]: index [b, g, r, channel].
    private fun sample(lut: FloatArray, r: Double, g: Double, b: Double, out: DoubleArray, i: Int) {
        val x = r.coerceIn(0.0, 1.0)*(N-1)
        val y = g.coerceIn(0.0, 1.0)*(N-1)
        val z = b.coerceIn(0.0, 1.0)*(N-1)
        val ix = x.toInt().coerceAtMost(N-2)
        val iy = y.toInt().coerceAtMost(N-2)
        val iz = z.toInt().coerceAtMost(N-2)
        val dx = x-ix; val dy = y-iy; val dz = z-iz
        fun row(p: Int) = (1-dx)*lut[p] + dx*lut[p+3]
        fun slice(p: Int) = (1-dy)*row(p) + dy*row(p+3*N)
        for (c in 0..2) {
            val p = 3*((iz*N+iy)*N+ix)+c
            out[i+c] = (1-dz)*slice(p) + dz*slice(p+3*N*N)
        }
    }
}
