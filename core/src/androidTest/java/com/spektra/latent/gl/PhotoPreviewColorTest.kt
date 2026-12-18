package com.spektra.latent.gl

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LinearImage
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.engine.PhotoPreviewLut
import com.spektra.latent.model.Look
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhotoPreviewColorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val renderer = PhotoPreviewRenderer(context)

    @Before fun start() { assertNull(FilmEngine.start(context)) }
    @After fun release() = renderer.release()

    @Test fun missingCubeUsesAdjustmentExposureBeforeContrast() {
        // For 18% grey, +1 EV before contrast gives sRGB 190, not 162 (EV after contrast).
        val look = Look(exposure = 1f, contrast = 100f)
        FilmEngine.fromLinearRgb(9, 5, FloatArray(9 * 5 * 3) { .18f }).use { source ->
            checkAdjustment(source, look, 128, adjustmentsOnly = false)
        }
    }

    @Test fun reductionAveragesLinearHighlightsAndRoundsLikeTheCpu() {
        // Each 4x4 tile has a single red highlight outside the centre four texels.
        // Its linear mean is .25 (sRGB 137); centre-only sampling loses it completely.
        val rgb = FloatArray(16 * 12 * 3) { i ->
            val x = i / 3 % 16
            val y = i / 3 / 16
            when (i % 3) {
                0 -> if (x % 4 == 0 && y % 4 == 0) 4f else 0f
                1 -> x / 20f - .02f
                else -> y / 12f
            }
        }
        FilmEngine.fromLinearRgb(16, 12, rgb).use { source ->
            // 6x4.5 rounds to 6x5; zero means no reduction. Reuse the same source key.
            for (edge in listOf(4, 6, 0, 4)) checkAdjustment(source, Look(), edge)
        }
    }

    @Test fun reducedFilmProxyKeepsSignedInputsAndFinishesBeforeDisplayConversion() {
        // A channel ramp in signed-log coordinates makes clipping or swapped axes visible.
        val n = 17
        val data = ByteBuffer.allocateDirect(n * n * n * 12).order(ByteOrder.nativeOrder())
        data.asFloatBuffer().apply {
            repeat(n) { r -> repeat(n) { g -> repeat(n) { b ->
                put(r / 16f); put(g / 16f); put(b / 16f)
            } } }
        }
        val space = "Display P3"
        val look = Look(exposure = 1f, contrast = 40f, vignette = -25f,
            curveR = listOf(0f, 0f, .5f, .35f, 1f, 1f), model = PhotoModel(outputColorSpace = space))
        val rgb = FloatArray(16 * 12 * 3) { i -> when (i % 3) {
            0 -> -.08f
            1 -> .18f
            else -> if (i / 3 % 4 == 0) 8f else 0f
        } }
        FilmEngine.fromLinearRgb(16, 12, rgb).use { source ->
            val expected = PhotoPreviewLut.fromBuffer(n, data, space).use { lut ->
                source.scaled(4).use { lut.render(it, look.photoGrade(), look.exposure, look.finish(), look.finishTable()) }
            }
            checkGpu(expected) { renderer.render(source, "same-photo", look, PhotoLutCache.Cube("ramp", n, data), false, 4) }
            checkAdjustment(source, look, 4, adjustmentsOnly = false)
        }
    }

    @Test fun changingProxySizeUnderOneIdentityDoesNotReuseOldTexels() {
        val rgb = FloatArray(721 * 5 * 3) { i -> if (i / 3 % 2 == 0) 32f else .001f }
        FilmEngine.fromLinearRgb(721, 5, rgb).use { source ->
            val look = Look(vignette = -30f)
            source.scaled(359).use { draft -> checkAdjustment(draft, look, 1280) }
            checkAdjustment(source, look, 1280)
        }
    }

    private fun checkAdjustment(source: LinearImage, look: Look, edge: Int, adjustmentsOnly: Boolean = true) {
        val expected = source.scaled(edge).use {
            FilmEngine.adjustPhoto(it, look.grade(0f), look.finish(), look.finishTable())
        }
        checkGpu(expected) { renderer.render(source, "same-photo", look, null, adjustmentsOnly, edge) }
    }

    private fun checkGpu(expected: Bitmap, render: () -> Bitmap) {
        try {
            val actual = render()
            try {
                assertTrue("Must exercise the shader, not CPU fallback", renderer.lastRenderUsedGpu)
                assertPixels(expected, actual)
            } finally { actual.recycle() }
        } finally { expected.recycle() }
    }

    private fun assertPixels(expected: Bitmap, actual: Bitmap) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            val cpu = expected.getPixel(x, y)
            val gpu = actual.getPixel(x, y)
            for (shift in 0..16 step 8) {
                val a = (cpu ushr shift) and 255
                val b = (gpu ushr shift) and 255
                assertTrue("($x,$y) shift=$shift CPU=$a GPU=$b", abs(a - b) <= 1)
            }
        }
    }
}
