package com.spektra.latent.engine

import java.io.File
import java.io.OutputStream
import java.io.Writer
import kotlin.math.abs
import kotlin.math.roundToInt

/** A material's default paper, default scanner, no scene grade, grain or spatial effects. */
object StockLab {
    data class Error(val mean: Float, val p95: Float, val worst: Float)

    fun points(stock: FilmStock, srgb: FloatArray, draft: ReferenceModel? = null, strength: Float = 1f): FloatArray {
        require(strength in 0f..1f)
        val settings = draft?.let { it.spectra.toFloatArray() + floatArrayOf(it.contrast, it.chroma, strength, it.biasEv) }
        return Native.labPoints(stock.id, stock.paper, stock.positive, PhotoModel().floats(), srgb, settings)
    }

    /** One triplet per line; do not reuse the engine's blue-fast or log-shaped preview grid. */
    fun grid(size: Int): FloatArray {
        require(size == 33 || size == 65)
        val axis = FloatArray(size) { it.toFloat() / (size-1) }
        val nodes = FloatArray(size*size*size*3)
        var k = 0
        for (b in axis) for (g in axis) for (r in axis) {
            nodes[k++] = r; nodes[k++] = g; nodes[k++] = b
        }
        return nodes
    }

    internal fun writeCube(writer: Writer, size: Int, response: FloatArray, stock: FilmStock? = null) {
        require(response.size == size*size*size*3)
        if (stock != null && !stock.lut) {
            // Attribute derived profile encodings, never relabel third-party imported LUTs.
            writer.write("# Source: Andrea Volpato / spektrafilm, additional B&W profiles: Hanze Qiu\n" +
                "# https://github.com/andreavolpato/spektrafilm/tree/${PhotoModel.REFERENCE_COMMIT}\n" +
                "# CC BY-SA 4.0 https://creativecommons.org/licenses/by-sa/4.0/\n" +
                "# Spektramat: ${stock.base ?: stock.id}${if (stock.custom) " + custom model" else ""}, " +
                "default paper/scan resampled on a $size^3 grid\n")
        }
        writer.write("# Spektramat | SDR sRGB -> sRGB | default stock, no spatial effects\n" +
            "TITLE \"Spektramat $size\"\nLUT_3D_SIZE $size\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n")
        val row = CharArray(27)
        for (i in response.indices) {
            require(response[i] in 0f..1f)
            var fixed = (response[i] * 1_000_000).roundToInt()
            val offset = i%3 * 9
            for (j in 7 downTo 2) { row[offset+j] = '0' + fixed%10; fixed /= 10 }
            row[offset] = '0' + fixed; row[offset+1] = '.'
            row[offset+8] = if (offset == 18) '\n' else ' '
            if (offset == 18) writer.write(row)
        }
    }

    /** Re-read the actual text with the standard importer before publishing. Error is per sRGB
     * channel, in 8-bit code values, not a perceptual delta E or a full-frame image metric. */
    fun exportCube(stock: FilmStock, size: Int, cache: File, output: OutputStream): Error {
        val tmp = File.createTempFile("stock-", ".cube", cache)
        try {
            tmp.bufferedWriter().use { writeCube(it, size, points(stock, grid(size)), stock) }
            val random = java.util.Random(0x534b5054L)
            val input = FloatArray(1024*3) { if (it < 192) ((it/3)+.5f)/64f else random.nextFloat() }
            val expected = points(stock, input)
            val actual = Native.verifyLabCube(tmp.path, input)
            val errors = FloatArray(input.size) { abs(expected[it]-actual[it])*255f }.apply { sort() }
            tmp.inputStream().use { it.copyTo(output) }
            return Error(errors.average().toFloat(), errors[errors.size*95/100], errors.last())
        } finally { tmp.delete() }
    }
}
