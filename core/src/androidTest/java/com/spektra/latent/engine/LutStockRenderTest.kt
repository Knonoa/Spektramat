package com.spektra.latent.engine

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.model.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import com.spektra.latent.model.Edge
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Format
import com.spektra.latent.model.Shooting
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.pow

/** A LUT look through the engine on the device: the catalog, the finished print, its intensity, its grain. */
@RunWith(AndroidJUnit4::class)
class LutStockRenderTest {
    private lateinit var patches: LinearImage

    @Before fun startEngine() {
        assertNull(FilmEngine.start(ApplicationProvider.getApplicationContext<android.content.Context>()))
        // eight colour patches in a 32 x 8 strip, scene-linear; the seventh lies above white
        val colours = floatArrayOf(.18f, .18f, .18f, .5f, .2f, .1f, .1f, .4f, .2f, .1f, .2f, .6f, .8f, .8f, .8f,
            .02f, .02f, .02f, 1.5f, 1.2f, .9f, .3f, .3f, .05f)
        patches = FilmEngine.fromLinearRgb(32, 8, FloatArray(32 * 8 * 3) { i -> colours[((i / 3) % 32) / 4 * 3 + i % 3] })
    }

    @After fun releaseSource() { patches.close() }

    @Test fun bordersAndDateBackWorkInAllOutputSurfacesWithoutChangingTheLutColor() {
        val w = 360; val h = 240
        FilmEngine.fromLinearRgb(w, h, FloatArray(w * h * 3) { .18f }).use { source ->
            val plain = Look(film = "lut:fuji_superia_400", grain = 0f)
            val shot = Shooting(2026, 11, 30)
            val expectedColor = print(plain)
            // use a uniform pixel from the patch source for comparison
            val centerColor = expectedColor.copyOfRange(0, 3)
            for (format in listOf(Format.F135, Format.F66, Format.XPAN)) {
                val look = plain.copy(format = format.id, edge = Edge(on = true, fog = 0f, leaks = 0f))
                val order = look.photoOrder(1L, shot)
                val size = FilmEngine.developSize(w, h, order.rebate)
                FilmEngine.developFloat(source, look.photoGrade(), order, look.finish(), look.finishTable()).use { result ->
                    assertEquals(size[0], result.width); assertEquals(size[1], result.height)
                    val pixels = FloatArray(result.width * result.height * 3)
                    result.pixels().asFloatBuffer().get(pixels)
                    assertTrue(pixels.all { it.isFinite() })
                    val center = ((result.height / 2) * result.width + result.width / 2) * 3
                    for (c in 0..2) assertEquals("${format.id} keeps LUT colors", centerColor[c], pixels[center + c], .004f)
                }
                for (highPrecision in listOf(false, true)) {
                    val bitmap = FilmEngine.develop(source, look.photoGrade(), order, look.finish(), look.finishTable(), highPrecision = highPrecision)
                    assertEquals(size[0], bitmap.width); assertEquals(size[1], bitmap.height)
                    val color = bitmap.getColor(bitmap.width / 2, bitmap.height / 2)
                    assertEquals(centerColor[0], color.red(), .01f)
                    assertEquals(centerColor[1], color.green(), .01f)
                    assertEquals(centerColor[2], color.blue(), .01f)
                    bitmap.recycle()
                }
            }
            for (edge in listOf(false, true)) for (face in listOf("lcd", "dots")) {
                val look = plain.copy(edge = Edge(on = edge), date = DateBack(on = true, face = face, brightness = 2f))
                val order = look.photoOrder(1L, shot)
                val withoutDate = look.copy(date = DateBack()).photoOrder(1L, shot)
                fun rendered(o: PrintOrder) = FilmEngine.developFloat(source, look.photoGrade(), o, look.finish(), look.finishTable()).use { pixels ->
                    FloatArray(pixels.width * pixels.height * 3).also { pixels.pixels().asFloatBuffer().get(it) }
                }
                val a = rendered(order); val b = rendered(withoutDate)
                assertEquals(a.size, b.size)
                assertTrue("$face date must print with edge=$edge", a.indices.count { abs(a[it] - b[it]) > .005f } > 8)
            }
            // Portrait layouts use the same dimensions contract.
            FilmEngine.fromLinearRgb(h, w, FloatArray(w * h * 3) { .18f }).use { portrait ->
                val look = plain.copy(edge = Edge(on = true, gate = "open"))
                val order = look.photoOrder(1L, shot)
                val size = FilmEngine.developSize(h, w, order.rebate)
                FilmEngine.developFloat(portrait, look.photoGrade(), order, look.finish(), look.finishTable()).use { result ->
                    assertEquals(size[0], result.width); assertEquals(size[1], result.height)
                }
            }
        }
    }

    /** The finished print of [look] on the patches, sRGB codes, RGB floats. */
    private fun print(look: Look, seed: Long = 1L): FloatArray =
        FilmEngine.developFloat(patches, look.photoGrade(), look.photoOrder(seed), look.finish(), look.finishTable()).use { pixels ->
            FloatArray(pixels.width * pixels.height * 3).also { pixels.pixels().asFloatBuffer().get(it) }
        }

    private fun linear(code: Float) = if (code <= .04045f) code / 12.92f else ((code + .055f) / 1.055f).pow(2.4f)

    private fun meanGap(a: FloatArray, b: FloatArray) = a.indices.sumOf { abs(a[it] - b[it]).toDouble() } / a.size

    @Test fun theCatalogListsEveryLutLookWithItsGrainAndItsMonochromeMark() {
        val luts = FilmEngine.catalog.luts
        assertEquals(27, luts.count { !it.custom })
        assertTrue(luts.all { it.lut && it.id.startsWith("lut:") && it.paper.isEmpty() && !it.positive && !it.cine })
        assertEquals("Fuji Superia 400", luts.first { it.id == "lut:fuji_superia_400" }.name)
        val delta = luts.first { it.id == "lut:ilford_delta_3200" }
        assertTrue(delta.blackAndWhite && delta.lutGrain > 1f)
        assertEquals(0f, luts.first { it.id == "lut:lomochrome_purple" }.lutGrain)
        // every one of them is a stock a photograph can wear, after the films
        assertEquals(FilmEngine.catalog.films.size + luts.size, FilmEngine.catalog.stocks.size)
        assertTrue(FilmEngine.catalog.films.none { it.lut })
    }

    @Test fun atNoIntensityThePrintIsTheBareSceneAndTheLookIsBlendedInLinearLight() {
        val superia = Look(film = "lut:fuji_superia_400", grain = 0f)
        val bare = print(superia.copy(lutIntensity = 0f))
        // the scene clipped to SDR and encoded: the same picture with no film at all
        val scene = patches.pixels().asFloatBuffer()
        for (i in bare.indices) {
            val v = scene[i].coerceIn(0f, 1f)
            val expected = if (v <= .0031308f) 12.92f * v else 1.055f * v.pow(1 / 2.4f) - .055f
            assertEquals("sample $i", expected, bare[i], 2e-4f)
        }
        val whole = print(superia)
        assertTrue("the look must show", meanGap(bare, whole) > .01f)
        val half = print(superia.copy(lutIntensity = 50f))
        for (i in bare.indices) assertEquals("sample $i", (linear(bare[i]) + linear(whole[i])) / 2, linear(half[i]), 2e-3f)
        // beyond the look: the same line, twice as far from the scene
        val beyond = print(superia.copy(lutIntensity = 200f))
        for (i in bare.indices)
            assertEquals("sample $i", (linear(whole[i]) - linear(bare[i])) * 2 + linear(bare[i]), linear(beyond[i]), 4e-3f)
    }

    @Test fun aMonochromeLookPrintsGreyAndAColouredOneDoesNot() {
        val grey = print(Look(film = "lut:ilford_fp4_plus_125", grain = 0f))
        for (i in grey.indices step 3) {
            assertEquals(grey[i], grey[i + 1], 1e-4f)
            assertEquals(grey[i], grey[i + 2], 1e-4f)
        }
        val purple = print(Look(film = "lut:lomochrome_purple"))
        assertTrue(meanGap(purple, grey) > .02f)
    }

    @Test fun theGrainFollowsTheSeedIsAbsentWhenSwitchedOffAndLeavesTheAverageAlone() {
        val stock = Look(film = "lut:ilford_delta_3200")
        val still = print(stock.copy(grain = 0f))
        val first = print(stock)
        assertTrue("the same seed gives the same grain", first.contentEquals(print(stock)))
        assertTrue("grain must show", meanGap(still, first) > .004f)
        assertTrue("another seed gives another grain", meanGap(first, print(stock, seed = 99L)) > .004f)
        // it multiplies the light around what was there, so the picture's average stays
        val mean = { a: FloatArray -> a.sum() / a.size }
        assertTrue(abs(mean(first) - mean(still)) < .01f)
    }

    @Test fun theViewfinderAndRecordingCubesOfALutLookBake() {
        val look = Look(film = "lut:fuji_superia_400", grain = 0f)
        PreviewLut.bake(look.order(1L)).use { cube ->
            assertEquals(PreviewLut.SIZE, cube.size)
            assertEquals("lut:fuji_superia_400", cube.metadata.getString("film"))
        }
        VideoLut.bake(look.order(1L), look.grade(0f)).use { cube ->
            assertEquals(VideoLut.SIZE, cube.size)
            assertEquals("lut:fuji_superia_400", cube.metadata.getString("film"))
        }
    }

    @Test fun thePreviewCubesOfALutLookAgreeWithTheFinishedPrintEverCloser() {
        // the preview cubes carry no grain, as no stock's does
        val look = Look(film = "lut:fuji_superia_400", grain = 0f)
        val print = print(look)
        // a cube is trilinear over its points; the print samples the look's own table directly.
        // The swatches' 33-point cube is allowed its coarse corners; the workbench's 65-point
        // one, made once the hand is off the control, has to come at least twice as close.
        var coarse = 0f
        var fine = 0f
        for (size in intArrayOf(PhotoLutCache.SAMPLE_SIZE, PhotoLutCache.WORK_SIZE)) PhotoPreviewLut.bake(look.photoOrder(1L), size).use { cube ->
            val bitmap = cube.render(patches, look.photoGrade(), look.exposure, look.finish(), look.finishTable())
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (i in pixels.indices) {
                val gap = maxOf(abs(((pixels[i] shr 16) and 255) / 255f - print[3 * i]),
                    abs(((pixels[i] shr 8) and 255) / 255f - print[3 * i + 1]), abs((pixels[i] and 255) / 255f - print[3 * i + 2]))
                if (size == PhotoLutCache.SAMPLE_SIZE) coarse = maxOf(coarse, gap) else fine = maxOf(fine, gap)
            }
        }
        android.util.Log.i("latent-lut-test", "preview cube against the print: 33 points off by $coarse, 65 by $fine")
        assertTrue("the swatches' cube is within 12 codes of the print: $coarse", coarse <= 12f / 255f)
        assertTrue("the workbench's cube is within 5 codes of the print: $fine", fine <= 5f / 255f)
        assertTrue("the finer cube is the closer: $coarse then $fine", fine <= coarse / 2)
    }
}
