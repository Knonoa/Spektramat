package com.spektra.latent.engine

import android.graphics.Color
import android.graphics.ColorSpace
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.data.PrintEncoding
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoDisplayRegionTest {
    /** Independent D50 PCS route; never reuse the display LUT's matrix to calculate expected values. */
    @Test fun displaysOnlyAfterConvertingExtendedGamutAndDoesNotTouchFloatData() {
        val input = floatArrayOf(
            1.25f,.36f,-.22f,  .53f,1.44f,.21f, -.38f,.06f,.32f, .03f,.1f,1.4f,
            0f,0f,0f, 1f,1f,1f, .007f,.08f,.9f, .63f,.46f,.34f,
            .73f,-.57f,.49f, .8f,.5f,.97f, .5f,1.8f,-.2f, .18f,.18f,.18f,
        )
        val srgb = PhotoModel()
        val fromXyz = PrintEncoding.inverse(PrintEncoding.xyzD50(srgb))
        fun mul(m: DoubleArray, v: DoubleArray) = DoubleArray(3) { row -> (0..2).sumOf { m[row*3+it] * v[it] } }
        var worst = 0; var legacyWorst = 0; var improved = 0; var total = 0
        for (space in PhotoModel.outputColorSpaces) for (encoded in listOf(false,true)) {
            val model = PhotoModel(outputColorSpace = space, outputCctfEncoding = encoded)
            val toXyz = PrintEncoding.xyzD50(model)
            val old = oldDisplay(space, encoded)
            FilmEngine.outputPixels(4,3,input,model).use { output ->
                val full = output.display(0); val inner = output.displayRegion(1,1,3,2)
                try {
                    for (i in 0 until 12) {
                        val linear = DoubleArray(3) { PrintEncoding.linear(input[i*3+it],model).toDouble() }
                        val target = mul(fromXyz, mul(toXyz, linear))
                        val x = i%4; val y = i/4
                        val pixel = full.getPixel(x,y)
                        if (x >= 1 && y >= 1) assertEquals(pixel, inner.getPixel(x-1,y-1))
                        val actual = intArrayOf(Color.red(pixel),Color.green(pixel),Color.blue(pixel))
                        val legacy = old.transform(input[i*3], input[i*3+1], input[i*3+2])
                        for (c in 0..2) {
                            val expected = (255 * PrintEncoding.encoded(target[c].coerceIn(0.0,1.0).toFloat(),srgb)).roundToInt()
                            val delta = abs(actual[c]-expected)
                            val oldDelta = abs((legacy[c].coerceIn(0f,1f)*255).roundToInt()-expected)
                            worst = maxOf(worst,delta); legacyWorst = maxOf(legacyWorst,oldDelta)
                            if (oldDelta > delta) improved++
                            total++
                            assertTrue("$space encoded=$encoded sample=$i channel=$c: ${actual[c]} vs $expected", delta <= 1)
                        }
                    }
                    assertArrayEquals(input, FloatArray(input.size).also { output.pixels().asFloatBuffer().get(it) }, 0f)
                } finally { full.recycle(); inner.recycle() }
            }
        }
        Log.i("latent-loupe-test", "D50 comparison channels=$total max=$worst legacyMax=$legacyWorst improved=$improved")
    }

    private fun oldDisplay(space: String, encoded: Boolean): ColorSpace.Connector {
        val colour = ColorSpace.get(when (space) {
            "Display P3" -> ColorSpace.Named.DISPLAY_P3
            "Adobe RGB (1998)" -> ColorSpace.Named.ADOBE_RGB
            "ProPhoto RGB" -> ColorSpace.Named.PRO_PHOTO_RGB
            else -> ColorSpace.Named.SRGB
        }) as ColorSpace.Rgb
        val source = if (encoded) colour else ColorSpace.Rgb("Linear $space", colour.primaries, colour.whitePoint,
            ColorSpace.Rgb.TransferParameters(1.0,0.0,1.0,0.0,1.0))
        return ColorSpace.connect(source, ColorSpace.get(ColorSpace.Named.SRGB))
    }

    @Test fun rejectsEmptyOffFrameAndOverflowingTiles() {
        FilmEngine.outputPixels(3,2,FloatArray(18),PhotoModel()).use { image ->
            for (r in listOf(intArrayOf(0,0,0,1), intArrayOf(-1,0,1,1), intArrayOf(1,1,3,1),
                intArrayOf(0,1,1,2), intArrayOf(Int.MAX_VALUE,1,2,1))) {
                try { image.displayRegion(r[0],r[1],r[2],r[3]); fail("invalid region accepted") }
                catch (_: IllegalArgumentException) { }
            }
        }
    }
}
