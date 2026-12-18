package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.util.Half
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.model.Look
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs

/** Full photo engine, not the pointwise preview cube: texture needs neighbouring pixels and a seed. */
@RunWith(AndroidJUnit4::class)
class LutTextureRenderTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val zero = LutTexture(enabled = true, grain = 0f, halation = 0f, paper = 0f)
    private val width = 64
    private val height = 32
    private val edge = width / 2

    // Scene-linear: a white step on dark grey above two flat midtone and colour patches.
    private val chart = FloatArray(width * height * 3) { i ->
        val x = i / 3 % width
        val y = i / 3 / width
        when {
            y < height / 2 -> if (x < edge) .02f else 1f
            x < edge -> .18f
            i % 3 == 0 -> .8f
            i % 3 == 1 -> .35f
            else -> .1f
        }
    }

    @Before fun start() { assertNull(FilmEngine.start(app)) }

    // The catalogue has archive but no delete. Validate the real external file with CubeDraft,
    // then stage just its content-addressed payload for the native lut:user: reader. Never publish
    // a .json entry, overwrite an existing file, or change another test's favourites/archives.
    private fun withImportedLut(swapRedBlue: Boolean = false, mono: Boolean = false, test: (Look) -> Unit) {
        val cube = buildString {
            // Unique ID even for simultaneous runs; the comment does not alter any sample.
            appendLine("# LutTextureRenderTest ${UUID.randomUUID()}")
            appendLine("LUT_3D_SIZE 2")
            for (b in 0..1) for (g in 0..1) for (r in 0..1) {
                appendLine(when {
                    mono -> "$g $g $g"
                    swapRedBlue -> "$b $g $r"
                    else -> "$r $g $b"
                })
            }
        }
        val id = cube.byteInputStream().use { input -> CubeDraft.read(app.cacheDir, input).use { it.id() } }
        assertTrue(id.matches(Regex("lut:user:[0-9a-f]{64}")))
        val directory = File(app.filesDir, "custom-stocks")
        val madeDirectory = directory.mkdir()
        val payload = File(directory, "${id.substringAfterLast(':')}.cube")
        try {
            check(payload.createNewFile()) { "LUT fixture already exists" }
            try {
                payload.writeText(cube)
                test(Look(film = id, grain = 0f, halation = 0f))
            } finally {
                assertTrue("failed to remove test LUT", payload.delete())
            }
        } finally {
            if (madeDirectory) directory.delete() // Only succeeds if still empty.
        }
    }

    private fun render(look: Look, seed: Long = 7919L, proof: Boolean = false): FloatArray =
        FilmEngine.fromLinearRgb(width, height, chart).use { source ->
            val order = look.photoOrder(seed)
            val pixels = if (proof) FilmEngine.proofFloat(source, look.photoGrade(), order, look.finish(), look.finishTable())
                else FilmEngine.developFloat(source, look.photoGrade(), order, look.finish(), look.finishTable())
            pixels.use {
                assertEquals(width, it.width)
                assertEquals(height, it.height)
                val rgb = FloatArray(chart.size)
                it.pixels().asFloatBuffer().get(rgb)
                assertTrue("non-finite RGB from ${look.film}", rgb.all { value -> value.isFinite() })
                rgb
            }
        }

    private fun Bitmap.readArgb(): IntArray = try {
        IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }
    } finally { recycle() }

    @Test fun disabledAndEnabledZeroKeepTheOriginalIdentityLutPixels() = withImportedLut { look ->
        val baseline = render(look)
        val off = LutTexture(enabled = false, grain = 200f, halation = 200f, paper = 100f)
        FilmEngine.fromLinearRgb(width, height, chart).use { source ->
            // Compare the identity LUT to the ungraded original in the same sRGB encoding.
            val original = FilmEngine.display(source).readArgb()
            for (texture in listOf(off, zero)) {
                val recipe = look.copy(lutTexture = texture)
                assertArrayEquals("float LUT changed: $texture", baseline, render(recipe), 0f)
                val result = FilmEngine.develop(source, recipe.photoGrade(), recipe.photoOrder(17L),
                    recipe.finish(), recipe.finishTable())
                assertArrayEquals("identity LUT changed the original: $texture", original, result.readArgb())
            }
        }
    }

    @Test fun grainIsSpatialAndRepeatableOnlyForTheSameSeed() = withImportedLut { look ->
        val grain = look.copy(lutTexture = zero.copy(grain = 125f))
        val first = render(grain, 17L)
        val other = render(grain, 19L)
        assertArrayEquals("same seed after a different print", first, render(grain, 17L), 0f)
        assertFalse("grain was ignored", first.contentEquals(render(look, 17L)))
        assertFalse("seed was ignored", first.contentEquals(other))
        // A seed-dependent global exposure change is not grain.
        val row = (height * 3 / 4) * width * 3
        assertTrue("flat grey stayed uniform", (1 until edge).any { first[row + 3 * it] != first[row] })
    }

    @Test fun halationSpillsOntoTheDarkSideOfABrightEdge() = withImportedLut { look ->
        val plain = render(look)
        val recipe = look.copy(lutTexture = zero.copy(halation = 175f))
        val halo = render(recipe)
        assertArrayEquals("halation alone must not add grain", halo, render(recipe, 31L), 0f)
        // Equal areas of the same dark patch; exclude the bright source and the lower patches.
        // A global lift would give the same change for both areas, regardless of its strength.
        fun lift(columns: IntRange): Double {
            var sum = 0.0
            for (y in height / 8 until height * 3 / 8) for (x in columns) {
                val i = (y * width + x) * 3
                for (c in 0..2) sum += halo[i + c] - plain[i + c]
            }
            return sum
        }
        val near = lift(edge / 2 until edge)
        val far = lift(0 until edge / 2)
        assertTrue("expected localized spill, near=$near far=$far", near > 0.0 && near > far)
    }

    @Test fun paperAloneChangesThePrintWithoutBypassingTheLutOrIntroducingGrain() {
        withImportedLut(swapRedBlue = true) { look ->
            val paper = look.copy(lutTexture = zero.copy(paper = 100f))
            val result = render(paper, 23L)
            assertFalse("paper softness was ignored", result.contentEquals(render(look, 23L)))
            assertArrayEquals("paper alone must not depend on seed", result, render(paper, 29L), 0f)
            // The lower-right patch was red-dominant in the source. The LUT makes it blue.
            val i = (height * 3 / 4 * width + width * 3 / 4) * 3
            assertTrue("paper bypassed the imported LUT", result[i + 2] > result[i])
        }
    }

    @Test fun sameSizeFullPhotoProofAndExportMatch() = withImportedLut(swapRedBlue = true) { look ->
        val texture = LutTexture(enabled = true, grain = 85f, halation = 110f, paper = 65f)
        val graded = look.copy(exposure = .25f, saturation = 12f, vignette = -20f)
        val recipe = graded.copy(lutTexture = texture)
        val seed = 0x1234_5678L
        assertEquals(texture, recipe.photoOrder(seed).lutTexture)
        val proof = render(recipe, seed, proof = true)
        val exported = render(recipe, seed)
        assertFalse("both paths skipped the texture", exported.contentEquals(render(graded, seed)))
        assertArrayEquals("PHOTO_PREVIEW_FULL vs PHOTO_FULL", exported, proof, 0f)

        // Also exercise the workbench's regular 8-bit surface, comparing like encodings.
        FilmEngine.fromLinearRgb(width, height, chart).use { source ->
            fun argb(lane: Int) = FilmEngine.develop(source, recipe.photoGrade(), recipe.photoOrder(seed),
                recipe.finish(), recipe.finishTable(), lane = lane).readArgb()
            assertArrayEquals("bitmap proof vs print", argb(FilmEngine.PRINT), argb(FilmEngine.PROOF))
        }
    }

    @Test fun enabledTextureReplacesRatherThanStacksWithBundledGrain() {
        val bundled = Look(film = "lut:ilford_delta_3200")
        assertTrue(bundled.lutGrain)
        val quiet = bundled.copy(grain = 0f)
        val plain = render(quiet)
        assertFalse("fixture must have grain", plain.contentEquals(render(bundled)))
        assertArrayEquals("zero must override sidecar grain", plain, render(bundled.copy(lutTexture = zero)), 0f)
        val custom = zero.copy(grain = 90f)
        val result = render(bundled.copy(lutTexture = custom))
        assertFalse("replacement grain is missing", plain.contentEquals(result))
        assertArrayEquals("sidecar grain leaked through", render(quiet.copy(lutTexture = custom)), result, 0f)
    }

    @Test fun monochromeTablesKeepNeutralGrainAndHalationEvenWithoutSidecar() = withImportedLut(mono = true) { look ->
        val textured = look.copy(lutTexture = LutTexture(true, 130f, 200f, 50f))
        val out = render(textured)
        val plain = render(look)
        assertFalse(plain.contentEquals(out))
        for (i in out.indices step 3) {
            assertEquals("red v green", out[i], out[i+1], 1e-5f)
            assertEquals("red v blue", out[i], out[i+2], 1e-5f)
        }
    }

    @Test fun displayP3IsConvertedAfterTheSameTextureAsSrgb() = withImportedLut { look ->
        val recipe = look.copy(lutTexture = LutTexture(true, 95f, 120f, 30f),
            model = look.model.copy(outputCctfEncoding = false))
        val srgb = render(recipe)
        val p3 = render(recipe.copy(model = recipe.model.copy(outputColorSpace = "Display P3")))
        val matrix = PhotoPreviewLut.displayMatrix("Display P3")
        for (i in srgb.indices step 3) for (ch in 0..2) {
            val converted = (0..2).sumOf { (matrix[3*ch+it] * p3[i+it]).toDouble() }.toFloat()
            assertEquals("linear RGB at $i channel $ch", srgb[i+ch], converted, .001f)
        }
    }

    @Test fun aSpectralStockIgnoresLutTexture() {
        val film = Look(film = Look.DEFAULT_FILM, grain = 0f, halation = 0f, interLayer = 0f, glare = 0f)
        assertFalse(film.lut)
        val texture = LutTexture(enabled = true, grain = 200f, halation = 200f, paper = 100f)
        assertArrayEquals("texture leaked into material film", render(film), render(film.copy(lutTexture = texture)), 0f)
    }

    @Test fun f16ProofMatchesTheTexturedFloatPrintWithinHalfPrecision() = withImportedLut { look ->
        val recipe = look.copy(lutTexture = LutTexture(enabled = true))
        val seed = 91L
        val expected = render(recipe, seed)
        val bitmap = FilmEngine.fromLinearRgb(width, height, chart).use { source ->
            FilmEngine.develop(source, recipe.photoGrade(), recipe.photoOrder(seed), recipe.finish(),
                recipe.finishTable(), lane = FilmEngine.PROOF, highPrecision = true)
        }
        try {
            assertEquals(Bitmap.Config.RGBA_F16, bitmap.config)
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
            val bytes = ByteBuffer.allocateDirect(bitmap.byteCount).order(ByteOrder.nativeOrder())
            bitmap.copyPixelsToBuffer(bytes)
            val stride = bitmap.rowBytes
            // Binary16 has ten stored fraction bits, with fixed spacing below its first normal.
            val smallestNormal = Half.toFloat(Half.MIN_NORMAL)
            for (y in 0 until height) for (x in 0 until width) for (c in 0..2) {
                val i = (y * width + x) * 3 + c
                val actual = Half.toFloat(bytes.getShort(y * stride + x * 8 + c * 2))
                val tolerance = maxOf(smallestNormal, abs(expected[i])) / 1024f
                assertEquals("F16 at $x,$y channel $c", expected[i], actual, tolerance)
            }
        } finally { bitmap.recycle() }
    }
}
