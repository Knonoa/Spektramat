package com.spektra.latent.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PortraitSamplesTest {
    private val shadow = Color.rgb(83, 54, 41)
    private val light = Color.rgb(231, 187, 162)

    private fun sample(pixels: IntArray) = PortraitSamples.cheeks(pixels, 120, 60f, 38f, 50f, .9f)

    @Test fun samplesOnlyTheTwoCheeksAndResistsOutliers() {
        val pixels = IntArray(120 * 100) { i ->
            val x = i % 120
            when {
                i / 120 !in 51..66 -> Color.rgb(188, 135, 97)
                i % 7 == 0 -> Color.WHITE
                i % 7 == 1 -> Color.rgb(151, 91, 67)
                x in 25..41 -> shadow
                x in 78..94 -> light
                else -> Color.rgb(172, 108, 85)
            }
        }
        assertArrayEquals(intArrayOf(shadow, light), sample(pixels))
        for (i in pixels.indices) if (i % 120 < 60) pixels[i] = Color.WHITE
        assertArrayEquals(intArrayOf(light), sample(pixels))
        pixels.fill(shadow)
        assertArrayEquals(intArrayOf(shadow), sample(pixels))
    }

    @Test fun invalidOrSparseColoursAreNotEvidence() {
        for (color in intArrayOf(Color.rgb(254, 209, 173), Color.rgb(18, 10, 6), Color.rgb(135, 131, 129),
            Color.rgb(225, 32, 11), Color.rgb(103, 165, 92), Color.rgb(160, 87, 185), light and 0x7fffffff)) {
            val pixels = IntArray(120 * 100) { if (it % 4 == 0) shadow else color }
            assertTrue(Integer.toHexString(color), sample(pixels).isEmpty())
        }
    }

    @Test fun weakAndInvalidDetectionsCannotSampleTheBackground() {
        val pixels = IntArray(120 * 100) { light }
        fun face(x: Float = 60f, y: Float = 38f, eyes: Float = 50f, confidence: Float = .9f) =
            PortraitSamples.cheeks(pixels, 120, x, y, eyes, confidence)
        assertTrue(face(confidence = .3f).isEmpty())
        assertTrue(face(confidence = Float.NaN).isEmpty())
        assertTrue(face(x = Float.NaN).isEmpty())
        assertTrue(face(eyes = Float.POSITIVE_INFINITY).isEmpty())
        assertTrue(face(eyes = 8f).isEmpty())
        assertTrue(face(y = 80f).isEmpty())
        assertTrue(face(x = 4f).isEmpty())
        assertArrayEquals(intArrayOf(light), face(x = 28f)) // Only the right window fits.
    }

    @Test fun aWarmFieldIsNotAFaceAndTheOddWidthSourceStaysIntact() {
        val input = Bitmap.createBitmap(103, 81, Bitmap.Config.ARGB_8888)
        try {
            input.eraseColor(light)
            input.setPixel(102, 80, shadow)
            assertTrue(detectReadOnly(input).isEmpty())
        } finally { input.recycle() }
        assertTrue(PortraitSamples.detect(input).isEmpty())
    }

    /** Opt-in positive detector check: install the 512px proxies under the app's files/portraits. */
    @Test fun optionalSinglePortraitPhotos() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().filesDir, "portraits")
        val photos = listOf("astronaut-512.jpg", "S92-40463-512.png").map { File(dir, it) }.filter { it.isFile }
        assumeTrue("No optional portraits in $dir", photos.isNotEmpty())
        for (photo in photos) {
            val input = checkNotNull(BitmapFactory.decodeFile(photo.path))
            try {
                assertEquals(512, maxOf(input.width, input.height))
                val colors = detectReadOnly(input)
                assertTrue("${photo.name}: expected one or two samples, got ${colors.size}", colors.size in 1..2)
                for (color in colors) {
                    assertEquals(255, Color.alpha(color))
                    assertTrue(Color.red(color) > Color.green(color) && Color.green(color) > Color.blue(color))
                }
            } finally { input.recycle() }
        }
    }

    private fun detectReadOnly(input: Bitmap): IntArray {
        fun pixels() = IntArray(input.width * input.height).also {
            input.getPixels(it, 0, input.width, 0, 0, input.width, input.height)
        }
        val before = pixels()
        val colors = PortraitSamples.detect(input)
        assertFalse(input.isRecycled)
        assertArrayEquals(before, pixels())
        return colors
    }
}
