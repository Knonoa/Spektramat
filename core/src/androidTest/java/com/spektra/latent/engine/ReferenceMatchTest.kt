package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.data.ReferencePhotos
import com.spektra.latent.data.MatchPipeline
import com.spektra.latent.data.SkinGuard
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

@RunWith(AndroidJUnit4::class)
class ReferenceMatchTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val neutral = Look()
    private val ramp = IntArray(128*64) { i -> (2*(i%128)).let { Color.rgb(it,it,it) } }
    private val warm = IntArray(ramp.size) { i -> (ramp[i] and 255).let { Color.rgb(it, it*9/10, it*7/10) } }
    private fun target(pixels: IntArray) = FilmEngine.estimateReference(ReferenceAnalysis.image(pixels))
    private fun bitmap(pixels: IntArray) = Bitmap.createBitmap(pixels, 128, 64, Bitmap.Config.ARGB_8888)
    private fun proof(src: LinearImage, candidate: ReferenceMatch? = null, amount: Float = 1f, l: Look = neutral) =
        ReferenceMatch.proof(src, l.photoGrade(), l.exposure, l.finish(), l.finishTable(), candidate, amount)
    private fun print(src: LinearImage, l: Look) =
        FilmEngine.develop(src, l.photoGrade(), l.photoOrder(1L), l.finish(), l.finishTable())
    private fun read(b: Bitmap) = IntArray(b.width*b.height).apply { b.getPixels(this, 0, b.width, 0, 0, b.width, b.height) }
    private fun y(pixel: Int): Double {
        fun linear(v: Int) = (v/255.0).let { if (it < .04045) it/12.92 else ((it+.055)/1.055).pow(2.4) }
        return .2126*linear(Color.red(pixel)) + .7152*linear(Color.green(pixel)) + .0722*linear(Color.blue(pixel))
    }

    @Before fun start() { assertNull(FilmEngine.start(context)) }

    @Test fun noBaseNoMutationAndDraftEqualsSavedAtEveryStrength() = runBlocking {
        val before = FilmEngine.catalog.stocks
        val raw = bitmap(ramp)
        val match = requireNotNull(ReferenceMatch.fit(raw, target(warm)))
        FilmEngine.fromBitmap(raw).use { src ->
            val full = proof(src, match)
            assertTrue(Color.red(full.getPixel(76, 0)) > Color.blue(full.getPixel(76, 0))+6)
            assertTrue(read(full).mapIndexed { i, pixel -> abs(y(pixel)-y(ramp[i])) }.max() < .006)
            assertTrue(proof(src).sameAs(proof(src, match, 0f)))
            assertEquals(before, FilmEngine.catalog.stocks)
            val stock = match.save("Match-warm")
            assertEquals(stock.id, match.save("Duplicate").id)
            assertTrue(stock.custom && stock.lut && stock.base == null && stock.cubeSize == 33)
            for (percent in listOf(0f, 60f, 100f)) {
                val look = Look(exposure = .4f, contrast = 25f, temperature = -15f, vignette = -20f,
                    lutIntensity = percent).withFilm(stock.id)
                val bare = print(src, look)
                val textured = look.copy(lutTexture = LutTexture(enabled = true))
                val enhanced = print(src, textured)
                val reset = print(src, textured.withReviewedLut(stock.id, percent))
                val draft = proof(src, match, percent/100f, look)
                try {
                    assertTrue(draft.sameAs(bare))
                    assertFalse(enhanced.sameAs(bare))
                    assertTrue(reset.sameAs(draft))
                } finally { bare.recycle(); enhanced.recycle(); reset.recycle(); draft.recycle() }
            }
        }
    }

    @Test fun alreadyMatchedFlatAndClippedAreNotPublished() = runBlocking {
        val before = FilmEngine.catalog.stocks
        assertNull(ReferenceMatch.fit(bitmap(ramp), target(ramp)))
        for (v in listOf(Color.BLACK, Color.GRAY, Color.WHITE))
            assertNull(ReferenceMatch.fit(bitmap(IntArray(ramp.size) { v }), target(warm)))
        assertEquals(before, FilmEngine.catalog.stocks)
    }

    @Test fun duplicateFilesDoNotOutvoteAnotherReference() = runBlocking {
        val files = listOf(warm, warm, ramp).map { pixels ->
            File.createTempFile("match-", ".png", context.cacheDir).apply {
                outputStream().use { assertTrue(bitmap(pixels).compress(Bitmap.CompressFormat.PNG,100,it)) }
            }
        }
        try {
            suspend fun analyze(vararg order: Int) = ReferencePhotos.forMatch(context.contentResolver,
                order.map { Uri.fromFile(files[it]) }) { }
            val single = analyze(0)
            assertEquals(1, single.model.count)
            assertFalse(single.thumbnails.single().isRecycled)
            val multi = analyze(0,1,2)
            assertEquals(2, multi.thumbnails.size)
            assertEquals(2, multi.model.count)
            assertEquals(multi.model.spectra, analyze(2,0).model.spectra)
            assertNotEquals(single.model.spectra, multi.model.spectra)
        } finally { files.forEach { it.delete() } }
    }

    /** Optional on-device fit and full-resolution print of the same photographic fixture. */
    @Test fun referencePhotosThroughAndroidPrint() = runBlocking {
        val dir = File(context.filesDir, "color-match")
        assumeTrue(File(dir, "ref1.png").isFile)
        val refs = ReferencePhotos.forMatch(context.contentResolver,
            (1..3).map { Uri.fromFile(File(dir, "ref$it.png")) }) { }
        assertEquals(3, refs.model.count)
        val source = BitmapFactory.decodeFile(File(dir, "source.png").path)
        FilmEngine.fromBitmap(source).use { image ->
            val match = image.scaled(ReferenceMatch.EDGE).use { small ->
                requireNotNull(ReferenceMatch.fit(proof(small), refs.model))
            }
            val stock = match.save("Android blue")
            val result = print(image, neutral.withFilm(stock.id).copy(lutIntensity = 60f))
            assertEquals(source.width, result.width)
            assertEquals(source.height, result.height)
            assertFalse(source.sameAs(result))
            File(dir, "android.png").outputStream().use { assertTrue(result.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            Log.i("MatchImport", "Android fit: ${result.width}x${result.height}, ${refs.model.count} references")
        }
        Unit
    }

    /** Run twice with install -r in between. The Lite process has neither models nor runtime. */
    @Test fun aiMatchReplaysInLite() = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("matchReplay")
        assumeTrue(phase != null)
        require(phase == "create" || phase == "replay")
        val dir = File(context.filesDir, "color-match")
        val recipe = File(dir, "ai-replay.json")
        val saved = File(dir, "ai-replay.png")
        val source = requireNotNull(BitmapFactory.decodeFile(File(dir, "source.png").path))
        FilmEngine.fromBitmap(source).use { image ->
            if (phase == "create") {
                assertTrue(MatchPipeline.available(context))
                val refs = ReferencePhotos.forMatch(context.contentResolver,
                    (1..3).map { Uri.fromFile(File(dir, "ref$it.png")) }) { }
                val vector = MatchPipeline.encode(context, refs.thumbnails)
                val input = image.scaled(ReferenceMatch.EDGE).use { proof(it) }
                val draft = try { requireNotNull(MatchPipeline.fit(context, input, refs.model, SkinGuard.Auto, vector)).match }
                            finally { input.recycle() }
                val stock = draft.saveForBatch("Replay test")
                assertEquals(33, stock.cubeSize)
                val look = neutral.withFilm(stock.id).copy(lutIntensity = draft.recommendedStrength)
                assertEquals(stock.id, look.film)
                val photo = print(image, look)
                assertFalse(source.sameAs(photo))
                saved.outputStream().use { assertTrue(photo.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                recipe.writeText(look.toJson().toString())
            } else {
                assertFalse(MatchPipeline.available(context))
                val json = recipe.readText()
                val look = Look.fromJson(json)
                assertEquals(org.json.JSONObject(json).getString("film"), look.film)
                assertEquals(33, requireNotNull(FilmEngine.catalog.film(look.film)).cubeSize)
                assertTrue("Lite print differs from saved AI print", BitmapFactory.decodeFile(saved.path).sameAs(print(image, look)))
            }
        }
        Unit
    }

    /** Optional host interoperability fixture: see tools/color_match/README.zh-CN.md. */
    @Test fun desktopLutsThroughAndroidPrint() {
        val dir = File(context.filesDir, "color-match")
        assumeTrue(File(dir,"source.png").isFile)
        val source = BitmapFactory.decodeFile(File(dir,"source.png").path)
        FilmEngine.fromBitmap(source).use { image ->
            for (size in listOf(33,65)) {
                val stock = File(dir,"$size.cube").inputStream().use { FilmEngine.importCube(it,"Desktop $size") }
                assertTrue(stock.lut && stock.custom && stock.cubeSize == size)
                val expected = read(BitmapFactory.decodeFile(File(dir,"$size.png").path))
                val actual = read(print(image, neutral.withFilm(stock.id)))
                assertEquals(expected.size, actual.size)
                var worst = 0; var sum = 0L
                for (i in actual.indices) for (shift in 0..16 step 8) {
                    val delta = abs((actual[i] ushr shift and 255) - (expected[i] ushr shift and 255))
                    worst = maxOf(worst, delta); sum += delta
                }
                val mae = sum.toDouble() / (3*actual.size)
                Log.i("MatchImport", "$size grid: ${actual.size} pixels, MAE=$mae, max=$worst")
                assertTrue(worst <= 1 && mae < .01)
            }
        }
    }

    /** Optional cross-scene evaluation, driven by tools/color_match/benchmark_android.py.
     * Evaluate the actual saved table, not a desktop approximation of the fitter. */
    @Test fun crossSceneHoldout() = runBlocking {
        val folder = InstrumentationRegistry.getArguments().getString("matchHoldout")
        assumeTrue(folder != null)
        require(folder != null && Regex("match-[a-f0-9]{32}").matches(folder))
        val dir = File(context.cacheDir, folder)
        val names = File(dir, "sources").listFiles()!!.map { it.name }.sorted()
        require(names.size == 9 && names.all { it.endsWith(".png") })
        fun mae(a: IntArray, b: IntArray): Double {
            require(a.size == b.size)
            var sum = 0L
            for (i in a.indices) for (shift in 0..16 step 8) {
                sum += abs((a[i] ushr shift and 255) - (b[i] ushr shift and 255))
            }
            return sum.toDouble() / (3 * a.size)
        }
        val ai = InstrumentationRegistry.getArguments().getString("matchAI") == "yes"
        if (ai) check(MatchPipeline.available(context))
        // Optional comparison prints: export only the explicitly requested cases and use the
        // same quantized bitmaps as the score, not a second rendering or a desktop approximation.
        val proofs = InstrumentationRegistry.getArguments().getString("matchProofs")?.split(',').orEmpty().toSet()
        File(dir, "results.csv").bufferedWriter().use { csv ->
            csv.appendLine("look,scene,unedited,android60,fitted,auto,protected,default,strength,face" + if (ai) ",ai,aiStrength" else "")
            for (style in listOf("amber", "blue", "cross", "faded", "bleach")) {
                fun graded(i: Int) = File(dir, "$style-${names[i % names.size]}")
                for ((i, name) in names.withIndex()) {
                    val refs = ReferencePhotos.forMatch(context.contentResolver,
                        (1..3).map { Uri.fromFile(graded(i + it)) }) { }
                    assertEquals(3, refs.model.count)
                    val source = BitmapFactory.decodeFile(File(dir, "sources/$name").path)
                    val pixels = read(source)
                    val vector = if (ai) MatchPipeline.encode(context, refs.thumbnails) else null
                    val outputs = mutableListOf<IntArray>()
                    var fitted = false; var amount = 0f; var aiAmount = 0f; var face = false
                    FilmEngine.fromBitmap(source).use { image ->
                        suspend fun evaluate(draft: ReferenceMatch?, strength: Float, label: String? = null) {
                            val output = if (draft == null) source else {
                                val look = neutral.withFilm(draft.saveForBatch("Holdout $style $i").id).copy(lutIntensity = strength)
                                print(image, look)
                            }
                            try {
                                outputs += if (draft == null) pixels else read(output)
                                if (label != null && "$style-${name.removeSuffix(".png")}" in proofs) {
                                    File(dir, "$label-$style-$name").outputStream().use {
                                        check(output.compress(Bitmap.CompressFormat.PNG, 100, it))
                                    }
                                }
                            } finally { if (output !== source) output.recycle() }
                        }
                        val input = image.scaled(ReferenceMatch.EDGE).use { proof(it) }
                        try {
                            val classic = ReferenceMatch.fit(input, refs.model)
                            fitted = classic != null
                            evaluate(classic, 60f)
                            evaluate(classic, classic?.recommendedStrength ?: 0f)
                            val protected = MatchPipeline.fit(context, input, refs.model, SkinGuard.On, null)?.match
                            evaluate(protected, protected?.recommendedStrength ?: 0f)
                            val standard = MatchPipeline.fit(context, input, refs.model, SkinGuard.Auto, null)
                            face = standard?.face == true
                            amount = standard?.match?.recommendedStrength ?: 0f
                            evaluate(standard?.match, amount, "lite")
                            if (vector != null) {
                                val neural = MatchPipeline.fit(context, input, refs.model, SkinGuard.Auto, vector)?.match
                                aiAmount = neural?.recommendedStrength ?: 0f
                                evaluate(neural, aiAmount, "ai")
                            }
                        } finally { input.recycle() }
                    }
                    // Only now may the source's own graded version be read for scoring.
                    val expected = BitmapFactory.decodeFile(graded(i).path)
                    assertEquals(source.width, expected.width)
                    assertEquals(source.height, expected.height)
                    val target = read(expected)
                    expected.recycle(); source.recycle()
                    val errors = outputs.map { mae(it, target) }
                    csv.appendLine("$style,${name.removeSuffix(".png")},${mae(pixels, target)},${errors[0]},$fitted," +
                        "${errors[1]},${errors[2]},${errors[3]},$amount,$face" + if (ai) ",${errors[4]},$aiAmount" else "")
                }
                csv.flush()
                Log.i("MatchHoldout", "$style complete")
            }
        }
        Unit
    }
}
