package com.spektra.latent.engine

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.zip.CRC32
import kotlin.math.*

/** The SPN1 header does not identify a film. Pin each deployed asset to a
 * film, paper AND digest; a valid CRC alone cannot detect swapped weights. */
class ReferenceNet private constructor(private val weights: FloatArray, val asset: String) {
    companion object {
        const val ASSET = "engine/reference-v1.bin"
        private const val COUNT = 7400 // 7,241 learned values + means, deviations, output scales
        private const val N = 512
        private data class Entry(val film: String, val paper: String, val asset: String, val sha256: String)
        private val models = listOf(
            Entry("kodak_portra_400", "kodak_portra_endura", ASSET,
                "ba4ff2094030ac984b91bf2b8b514338111e3fed4a703cf7f1b434ff07ea12a0"),
            Entry("kodak_ektar_100", "kodak_portra_endura", "engine/reference-kodak_ektar_100-v1.bin",
                "1b4256cca3cc2dfb72110e970b27bfd69ad815d18ad79d99ef53922732384872"),
            Entry("kodak_gold_200", "kodak_portra_endura", "engine/reference-kodak_gold_200-v1.bin",
                "9c743673f0462181c8b4698d7a8a697fff0f721630c16cda403ac5470b90cf5f"),
        )

        fun assetFor(base: FilmStock?): String? {
            if (base == null || base.custom || base.lut || base.positive || base.blackAndWhite || base.cine) return null
            return models.singleOrNull { it.film == base.id && it.paper == base.paper }?.asset
        }
        fun supports(base: FilmStock?) = assetFor(base) != null

        /** Missing or invalid optional weights leave the physical path available.
         * Never try another stock, even when a valid SPN1 is bundled for it. */
        fun load(base: FilmStock?, open: (String) -> InputStream): ReferenceNet? {
            val asset = assetFor(base) ?: return null
            return try {
                open(asset).use { read(asset, it) }
            } catch (_: IOException) { null }
            catch (_: IllegalArgumentException) { null }
            catch (_: SecurityException) { null }
        }

        /** Backward-compatible reader for the original Portra / Endura asset only. */
        fun read(stream: InputStream): ReferenceNet = read(ASSET,stream)

        fun read(asset: String, stream: InputStream): ReferenceNet {
            val entry = requireNotNull(models.singleOrNull { it.asset == asset })
            val bytes = ByteArray(8 + COUNT * 4)
            DataInputStream(stream).readFully(bytes)
            require(stream.read() == -1)
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            require(digest.indices.all { (digest[it].toInt() and 255) == entry.sha256.substring(it*2,it*2+2).toInt(16) })
            val buffer = ByteBuffer.wrap(bytes)
            require(buffer.int == 0x53504e31) // SPN1
            val values = FloatArray(COUNT) { buffer.float }
            require(buffer.int == CRC32().apply { update(bytes, 0, bytes.size - 4) }.value.toInt())
            require(values.all { it.isFinite() } && (75 until 159).all { values[it] > 0 })
            return ReferenceNet(values, asset)
        }

        fun average(predictions: List<DoubleArray>): DoubleArray {
            require(predictions.size in 1..ReferenceAnalysis.MAX_IMAGES)
            return DoubleArray(9) { j ->
                val bound = PairedFit.bound(j)
                require(predictions.all { it.size == 9 && abs(it[j]) <= bound })
                (predictions.sumOf { it[j] } / predictions.size).coerceIn(-bound, bound)
            }
        }
    }

    /** Stratified sampling of opaque pixels in raster order. Exclude evaluation tiles before sampling. */
    fun predict(pixels: IntArray, width: Int, paired: Boolean = false): DoubleArray? {
        require(width > 0 && pixels.size % width == 0)
        val height = pixels.size / width
        fun usable(i: Int): Boolean {
            if (pixels[i] ushr 24 < 224) return false
            if (!paired) return true
            val tile = PatchPair.cell(i, width, height)
            return !PatchPair.holdout(tile)
        }
        val count = pixels.indices.count(::usable)
        if (count < N) return null
        var i = -1; var seen = -1
        val colors = IntArray(N) { j ->
            val wanted = ((j + .5) * count / N).toInt()
            while (seen < wanted) if (usable(++i)) seen++
            pixels[i]
        }
        var h = features(colors)
        var offset = 159
        for (j in h.indices) h[j] = ((h[j] - weights[j]) / weights[75+j]).coerceIn(-5f, 5f)
        for (size in intArrayOf(64, 32, 9)) {
            val bias = offset + size * h.size
            h = FloatArray(size) { row ->
                var x = weights[bias+row]
                for (value in h) x += value * weights[offset++]
                if (size == 9) x else max(x, 0f)
            }
            offset += size
        }
        return DoubleArray(9) { j ->
            val bound = PairedFit.bound(j)
            (h[j] * weights[150+j]).toDouble().coerceIn(-bound, bound)
        }.takeIf { it.all(Double::isFinite) }
    }

    // Five equal-population bands, chromatic moments, quantiles and a smoothed opponent-colour mode.
    private fun features(colors: IntArray): FloatArray {
        val lum = DoubleArray(N) { i ->
            val c = colors[i]
            .2126 * (c ushr 16 and 255) + .7152 * (c ushr 8 and 255) + .0722 * (c and 255)
        }
        val order = colors.indices.sortedBy { lum[it] }
        val result = FloatArray(75)
        var pos = 0; var start = 0
        repeat(5) { band ->
            val n = N / 5 + if (band < N % 5) 1 else 0
            val l = DoubleArray(n) { lum[order[start+it]] }
            fun opponent(shift: Int) = DoubleArray(n) {
                val c = colors[order[start+it]]
                ((c ushr shift and 255) - (c ushr 8 and 255)).toDouble()
            }
            val r = opponent(16); val b = opponent(0)
            var hist = IntArray(65*65)
            for (j in r.indices) hist[(r[j].toInt()+259)/8*65 + (b[j].toInt()+259)/8]++
            for (axis in 0..1) hist = IntArray(hist.size) { k ->
                val stride = if (axis == 0) 65 else 1
                val p = k / stride % 65
                2 * hist[k] + hist[k + (if (p == 0) 64 else -1)*stride] + hist[k + (if (p == 64) -64 else 1)*stride]
            }
            val peak = hist.indices.maxBy { hist[it] }
            var mass = 0.0; var red = 0.0; var blue = 0.0
            for (j in r.indices) {
                val dx = r[j] - (peak/65*8-255); val dy = b[j] - (peak%65*8-255)
                val w = exp(-(dx*dx + dy*dy)/200)
                mass += w; red += w*r[j]; blue += w*b[j]
            }
            fun add(value: Double) { result[pos++] = value.toFloat() }
            fun sd(a: DoubleArray): Double {
                val mean = a.average()
                return sqrt(a.sumOf { (it-mean)*(it-mean) } / n)
            }
            add(l.average()); add(sd(l)); add(r.average()); add(b.average()); add(sd(r)); add(sd(b))
            r.sort(); b.sort()
            for (q in listOf(.1, .5, .9)) for (v in listOf(r,b)) {
                val k = (n-1)*q; val lo = k.toInt()
                add(v[lo] + (k-lo)*(v[lo+1]-v[lo]))
            }
            add(red/max(1e-8,mass)); add(blue/max(1e-8,mass)); add(mass/n)
            start += n
        }
        return result
    }
}
