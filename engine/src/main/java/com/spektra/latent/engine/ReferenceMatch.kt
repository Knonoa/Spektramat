package com.spektra.latent.engine

import android.graphics.Bitmap
import com.spektra.latent.engine.MatchPolicy.luma
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.*

/** A source-specific, unpublished match. Only the full-strength table survives the fit;
 * the user controls the linear-light mix separately in their non-destructive Look. */
class ReferenceMatch private constructor(
    private val cube: ByteArray,
    /** Suggested Look intensity in percent (0..100), not baked into the table. */
    val recommendedStrength: Float,
) {
    fun save(name: String): FilmStock = FilmEngine.importCube(cube.inputStream(), name)
    fun saveForBatch(name: String): FilmStock = FilmEngine.importBatchCube(cube.inputStream(), name)

    /** Same identity as importCube, without publishing the draft. */
    fun contentId(): String = MessageDigest.getInstance("SHA-256").digest(cube)
        .joinToString("", prefix = "lut:user:") { "%02x".format(it.toInt() and 255) }

    companion object {
        const val EDGE = 512
        private const val SIZE = 33
        private const val PARAMS = 6
        private const val LIMIT = .14
        private const val STEP = .003

        /** The same scene grade -> EV -> tetrahedral LUT -> finish as in a print,
         * without its border/date. A null draft bypasses the LUT, not the user's edits. */
        fun proof(image: LinearImage, grade: FloatArray, exposureEv: Float, finish: FloatArray, table: FloatArray,
                  match: ReferenceMatch? = null, strength: Float = 1f): Bitmap {
            require(max(image.width, image.height) <= EDGE && strength in 0f..1f)
            val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
            Native.matchProof(image.id, grade, exposureEv, match?.cube, strength, finish, table, out)?.let {
                out.recycle()
                throw IOException(it)
            }
            return out
        }

        /** Fit the display-referred colour of each tone region, not a film stock or exposure.
         * [source] is the opaque sRGB proxy immediately before the LUT. [neural] supplies the
         * canonicalizer and restyler LUTs, each `[1,4913,3]` (absolute interleaved RGB,
         * R varies fastest). Pass the original finite values, including those outside 0..1.
         * [skinSamples] are optional Color.rgb swatches from that proxy, not a spatial mask.
         * With [protectSkin], use up to 16 useful swatches or the generic guard if none qualify.
         * Invalid or fully clipped predictions fall back to the spectral path. Both inputs
         * are read-only during the fit and are not retained. */
        suspend fun fit(
            source: Bitmap, reference: ReferenceModel, protectSkin: Boolean = false,
            neural: Pair<FloatArray, FloatArray>? = null, skinSamples: IntArray = intArrayOf(),
        ): ReferenceMatch? {
            val w = source.width; val h = source.height
            require(max(w,h) <= EDGE && !reference.paired)
            val context = currentCoroutineContext()
            context.ensureActive()
            val pixels = IntArray(w*h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)
            val stride = ceil(sqrt(pixels.size / 32768.0)).toInt().coerceAtLeast(1)
            val samples = DoubleArray(3*((w+stride-1)/stride)*((h+stride-1)/stride))
            val code = FloatArray(samples.size)
            var k = 0
            for (y in 0 until h step stride) for (x in 0 until w step stride) {
                val pixel = pixels[y*w+x]
                for (c in 0..2) {
                    code[k] = (pixel ushr (16-8*c) and 255)/255f
                    samples[k++] = ReferenceAnalysis.channel(pixel,c)
                }
            }
            if (!usable(samples)) return null
            val sourceKnots = knots(samples) ?: return null
            val pair = ReferenceLutPair.from(neural)
            val prediction = pair?.predict(code)?.takeIf(::usable)
            val fitKnots = if (prediction == null) sourceKnots else knots(prediction)
            // Refine the prediction itself. If its tones are too close or the bounded solve
            // does not improve it, retain the neural result rather than forcing a correction.
            val gains = fitKnots?.let { refine(prediction ?: samples, it, reference.spectra) }
            if (prediction == null && gains == null) return null
            val skin = if (protectSkin) NearSkinProtection(skinSamples) else null
            fun finish(base: DoubleArray, codes: FloatArray, graded: DoubleArray) {
                if (fitKnots != null && gains != null) transform(graded, fitKnots, gains)
                MatchPolicy.finish(base, codes, graded, prediction != null, skin)
            }

            context.ensureActive()
            val probes = prediction ?: samples.copyOf()
            finish(samples, code, probes)
            val move = MatchPolicy.movement(code, probes)
            if (prediction != null && move < 1e-4) return null // no colour change after locking Y
            val strength = MatchPolicy.strength(move, sourceKnots[2]-sourceKnots[0], reference.chroma)

            context.ensureActive()
            val grid = StockLab.grid(SIZE)
            val base = DoubleArray(grid.size) { MatchPolicy.decode(grid[it].toDouble()) }
            val rgb = if (prediction != null) pair.predict(grid) else base.copyOf()
            finish(base, grid, rgb)
            for (i in grid.indices) grid[i] = MatchPolicy.encode(rgb[i]).toFloat()
            context.ensureActive()
            val bytes = ByteArrayOutputStream(1 shl 20)
            bytes.bufferedWriter(Charsets.US_ASCII).use { StockLab.writeCube(it, SIZE, grid) }
            context.ensureActive()
            return ReferenceMatch(bytes.toByteArray(), strength)
        }

        private fun usable(samples: DoubleArray): Boolean {
            val n = samples.size/3
            return n >= 64 && (0 until n).count { luma(samples, 3*it) in 0.001..0.995 } >= max(16,n/200)
        }

        private fun knots(samples: DoubleArray): DoubleArray? {
            val tones = DoubleArray(samples.size/3) { sqrt(luma(samples, 3*it)) }.apply { sort() }
            val knots = DoubleArray(3) { zone ->
                val position = (tones.size-1)*(2*zone+1)/6.0
                val i = position.toInt()
                tones[i] + (position-i)*(tones[i+1]-tones[i])
            }
            return knots.takeIf { min(it[1]-it[0], it[2]-it[1]) >= .025 }
        }

        private suspend fun refine(samples: DoubleArray, knots: DoubleArray, target: List<Float>): DoubleArray? {
            val adjusted = DoubleArray(samples.size)
            val context = currentCoroutineContext()
            fun residual(p: DoubleArray): DoubleArray {
                context.ensureActive()
                samples.copyInto(adjusted)
                transform(adjusted, knots, p)
                val stats = ReferenceAnalysis.linearImage(adjusted)
                val spectra = Native.estimateSpectra(stats.colors.toFloatArray())
                // RMS over 81 bands per zone, ridge and adjacent-zone smoothness.
                val error = DoubleArray(spectra.size + PARAMS + 4)
                for (i in spectra.indices) error[i] = (spectra[i]-target[i])/9.0
                for (i in p.indices) error[spectra.size+i] = .28*p[i]
                for (i in 0..3) error[spectra.size+PARAMS+i] = .18*(p[i+2]-p[i])
                return error
            }
            return optimize(::residual)
        }

        private fun transform(rgb: DoubleArray, knots: DoubleArray, p: DoubleArray) {
            val moved = DoubleArray(3)
            for (i in rgb.indices step 3) {
                val y = luma(rgb, i)
                if (y <= 0) continue
                val x = sqrt(y)
                val zone = if (x < knots[1]) 0 else 1
                val t = ((x-knots[zone])/(knots[zone+1]-knots[zone])).coerceIn(0.0, 1.0)
                val a = 2*zone
                moved[0] = rgb[i] * exp(p[a]*(1-t) + p[a+2]*t)
                moved[1] = rgb[i+1]
                moved[2] = rgb[i+2] * exp(p[a+1]*(1-t) + p[a+3]*t)
                // Restore Y. Stop the entire move when the first channel reaches white.
                val scale = y/luma(moved,0)
                var headroom = 1.0
                for (c in 0..2) {
                    moved[c] = moved[c]*scale-rgb[i+c]
                    if (moved[c] > 0) headroom = min(headroom, (1-rgb[i+c])/moved[c])
                }
                for (c in 0..2) rgb[i+c] += moved[c]*headroom
            }
        }

        private fun optimize(residual: (DoubleArray) -> DoubleArray): DoubleArray? {
            fun dot(a: DoubleArray, b: DoubleArray) = a.indices.sumOf { a[it]*b[it] }
            var p = DoubleArray(PARAMS)
            var error = residual(p)
            val initial = dot(error, error)
            for (pass in 1..3) {
                val jac = Array(PARAMS) { j ->
                    val trial = residual(p.copyOf().apply { this[j] += STEP })
                    DoubleArray(error.size) { (trial[it]-error[it])/STEP }
                }
                val normal = Array(PARAMS) { i -> DoubleArray(PARAMS+1) { j ->
                    if (j == PARAMS) -dot(jac[i],error) else dot(jac[i], jac[j])
                } }
                val direction = solveNormal(normal)
                val currentLoss = dot(error,error)
                for (scale in listOf(1.0, .5, .25)) {
                    val candidate = DoubleArray(PARAMS) { (p[it]+scale*direction[it]).coerceIn(-LIMIT,LIMIT) }
                    val next = residual(candidate)
                    if (dot(next,next) < currentLoss-1e-8) {
                        p = candidate; error = next
                        break
                    }
                }
                if (dot(error,error) >= currentLoss) break
            }
            return p.takeIf { initial-dot(error,error) > 1e-8 }
        }
    }
}
