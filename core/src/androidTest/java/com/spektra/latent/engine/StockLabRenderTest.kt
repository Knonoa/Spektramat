package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.spektra.latent.data.ReferencePhotos
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class StockLabRenderTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val base get() = requireNotNull(FilmEngine.catalog.film(Look.DEFAULT_FILM))
    private fun warm() = FilmEngine.estimateReference(ReferenceAnalysis.image(IntArray(64) { 0xffffaf69.toInt() }))
    private fun backup(stock: FilmStock) = ByteArrayOutputStream().apply { FilmEngine.exportStock(stock.id, this) }.toByteArray()
    private fun colors(seed: Long): FloatArray {
        val rng = Random(seed)
        return FloatArray(PatchPair.GRID * PatchPair.GRID * 3) { .08f + .84f * rng.nextFloat() }
    }

    @Before fun start() { assertNull(FilmEngine.start(context)) }

    @Test fun packagedNeuralInitializerMatchesNumpyAndRejectsCorruptWeights() {
        val bytes = context.assets.open(ReferenceNet.ASSET).use { it.readBytes() }
        val net = ReferenceNet.read(bytes.inputStream())
        assertTrue(ReferenceNet.supports(base))
        assertFalse(ReferenceNet.supports(base.copy(paper = "other")))
        val rgb = IntArray(512) { i ->
            Color.rgb((i*41+13)%256, (i*i*13+7*i+21)%256, (i*31+i/7)%256)
        }
        val expected = doubleArrayOf(-.12178118,-.13870801,-.06456825,-.8798622,-.2976749,-1.7,.36,.0680428,.16883631)
        assertArrayEquals(expected,net.predict(rgb,32)!!,1e-5)
        assertNull(net.predict(IntArray(512),32))
        assertNull(net.predict(rgb,32,paired = true))
        val pixels = IntArray(64*64) { rgb[it%512] }
        val before = net.predict(pixels,64,paired = true)!!
        for (i in pixels.indices) if (((i%64)/4 + 2*(i/64/4)) % 5 == 0) pixels[i] = Color.WHITE
        assertArrayEquals(before,net.predict(pixels,64,paired = true)!!,0.0)
        bytes[57] = (bytes[57].toInt() xor 1).toByte()
        assertTrue(runCatching { ReferenceNet.read(bytes.inputStream()) }.isFailure)
    }

    @Test fun hybridReadsRealImagesKeepsHoldoutSeparateAndReturnsEditableMaterial() = runBlocking {
        val net = context.assets.open(ReferenceNet.ASSET).use(ReferenceNet::read)
        val rgb = colors(34L)
        val dst = StockLab.points(base, rgb, warm(), .6f)
        val temp = File(context.cacheDir, "ref-${System.nanoTime()}").apply { mkdirs() }
        fun image(name: String, data: FloatArray): Uri {
            val file = File(temp,name)
            val pixels = IntArray(64*64) { i ->
                val offset = (i%64/4 + i/64/4*16)*3
                fun code(c: Int) = (data[offset+c]*255f+.5f).toInt().coerceIn(0,255)
                Color.rgb(code(0),code(1),code(2))
            }
            val bitmap = Bitmap.createBitmap(pixels,64,64,Bitmap.Config.ARGB_8888)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            bitmap.recycle()
            return Uri.fromFile(file)
        }
        try {
            val uris = listOf(image("source.png",rgb),image("target.png",dst))
            val resolver = context.contentResolver
            val drafts = ReferencePhotos.drafts(resolver,uris,net) { }
            assertFalse(drafts.learned!!.paired)
            assertEquals(2,drafts.learned!!.count)
            assertEquals(243,drafts.learned!!.spectra.size)
            val samples = ReferencePhotos.pairs(resolver,uris,net) { }
            val result = PairedFit.fit(samples,base) { }
            val checks = requireNotNull(result.comparison)
            assertTrue(result.model.paired)
            assertEquals(1,result.model.count)
            assertEquals(if (checks.choseWarm) checks.warm else checks.cold,result.score.fitted,0f)
            val standard = PairedFit.fit(PairedFit.Samples(samples.pairs),base) { }
            assertNull(standard.comparison)
            assertEquals(standard.score.fitted,checks.cold,.0001f)
            val variant = FilmEngine.createReference("hybrid-test",base.id,result.model,1f)
            assertEquals(result.model.spectra,variant.reference!!.spectra)
            FilmEngine.editStock(variant.id, archived = true)
        } finally { temp.deleteRecursively() }
        Unit
    }

    @Test fun builtInFilmAndLutAllowOnlyFavoriteChanges() {
        val originals = listOf(base, FilmEngine.catalog.luts.first { !it.custom })
        try {
            for (stock in originals) {
                val changed = FilmEngine.editStock(stock.id, favorite = !stock.favorite)
                assertEquals(stock.copy(favorite = !stock.favorite), changed)
                assertEquals(changed, FilmEngine.catalog.stocks.single { it.id == stock.id })
                assertTrue(runCatching { FilmEngine.editStock(stock.id, name = "Renamed") }.isFailure)
                assertTrue(runCatching { FilmEngine.editStock(stock.id, archived = true) }.isFailure)
            }
        } finally {
            for (stock in originals) FilmEngine.editStock(stock.id, favorite = stock.favorite)
        }
    }

    @Test fun allBuiltInStocksSupportDefaultProof() {
        val rgb = floatArrayOf(0f,0f,0f, .2f,.1f,.6f, .4f,.4f,.4f, 1f,1f,1f)
        for (stock in FilmEngine.catalog.stocks.filterNot { it.custom }) {
            val response = StockLab.points(stock, rgb)
            assertEquals(stock.id, rgb.size, response.size)
            assertTrue(stock.id, response.all { it in 0f..1f })
        }
    }

    @Test fun variantPreservesSourceAndArchiveProtectsSavedLooks() {
        val original = warm()
        val changed = original.paint(1, 34, .05f).adjusted(exposure = -.35f)
        assertNotEquals(original.spectra, changed.spectra)
        assertEquals(original.spectra.take(81), changed.spectra.take(81))
        assertEquals(original.spectra.takeLast(81), changed.spectra.takeLast(81))
        assertTrue(changed.spectra.chunked(81).all { it.max() == 1f })
        val source = FilmEngine.createReference("Lab-original", base.id, original, .67f)
        val child = FilmEngine.createReference("Lab-variant", base.id, changed, .81f, source.id)
        assertEquals(source.id, child.parentId)
        assertNotEquals(source.id, child.id)
        val before = backup(child)
        val saved = Look().withFilm(child.id).toJson().toString()
        val archived = FilmEngine.editStock(child.id, "Lab-local", favorite = true, archived = true)
        assertTrue(archived.archived)
        assertEquals(child.id, Look.fromJson(saved).film)
        val rgb = colors(33)
        assertArrayEquals(StockLab.points(base, rgb, changed, .81f), StockLab.points(archived, rgb), .00001f)
        val restored = FilmEngine.importStock(before.inputStream())
        assertEquals(archived.copy(archived = false), restored)
        assertTrue(restored.favorite)
        assertEquals("Lab-local", restored.name)
        assertEquals(original.spectra, FilmEngine.catalog.film(source.id)?.reference?.spectra)
    }

    @Test fun rejectsBadPackageWithoutPublishingOrLeavingFiles() {
        val stock = FilmEngine.createReference("Lab-backup", base.id, warm(), .77f)
        val bytes = backup(stock)
        val store = File(context.filesDir, "custom-stocks")
        val files = store.list()?.toSet()
        val catalog = FilmEngine.catalog
        val json = StockPackage.read(bytes.inputStream(), ByteArrayOutputStream())
        fun envelope(meta: String) = ByteArrayOutputStream().apply { StockPackage.write(this, meta, 0, null) }.toByteArray()
        for (invalid in listOf(bytes.clone().apply { this[lastIndex]++ },
            envelope(json.replace(stock.id.removePrefix("ref:"), "0".repeat(64))),
            envelope(json.replace(PhotoModel.REFERENCE_COMMIT, "incompatible")),
            envelope("[".repeat(8000) + "]".repeat(8000)))) {
            assertTrue(runCatching { FilmEngine.importStock(invalid.inputStream()) }.isFailure)
            assertSame(catalog, FilmEngine.catalog)
            assertEquals(files, store.list()?.toSet())
        }
    }

    @Test fun bothCubeSizesRoundTripThroughStandardImporterAndBackup() {
        val stock = FilmEngine.createReference("Lab-export", base.id, warm().adjusted(exposure = -.3f), .73f)
        val probes = colors(95)
        val expected = StockLab.points(stock, probes)
        for (size in listOf(33,65)) {
            val out = ByteArrayOutputStream()
            val error = StockLab.exportCube(stock, size, context.cacheDir, out)
            assertTrue("$size: $error", error.mean < .5f && error.worst < 5f)
            val bytes = out.toByteArray()
            val imported = FilmEngine.importCube(bytes.inputStream(), "Lab-$size")
            assertEquals(size, imported.cubeSize)
            assertArrayEquals(expected, StockLab.points(imported, probes), .015f)
            val pack = backup(imported)
            val cube = ByteArrayOutputStream()
            StockPackage.read(pack.inputStream(), cube)
            assertArrayEquals(bytes, cube.toByteArray())
            FilmEngine.editStock(imported.id, archived = true)
            assertEquals(imported, FilmEngine.importStock(pack.inputStream()))
        }
    }

    @Test fun pairedFitImprovesHeldOutAndIndependentSyntheticColors() = runBlocking {
        // Same forward model, different inputs. This is not a claim about real-world scene transfer.
        val known = warm().adjusted(slope = .54f, saturation = .34f, exposure = -.28f)
        fun target(rgb: FloatArray) = StockLab.points(base, rgb, known, .8f)
        val samples = PairedFit.Samples(listOf(17L,43L).map { seed ->
            val source = colors(seed)
            PatchPair.align(source, target(source))
        })
        val result = PairedFit.fit(samples, base) { }
        assertEquals(2, result.model.count)
        assertTrue(result.model.paired)
        val check = colors(987)
        val actual = target(check)
        fun error(y: FloatArray) = y.indices.sumOf { abs(y[it]-actual[it]).toDouble() }*255/y.size
        val before = error(StockLab.points(base, check))
        val after = error(StockLab.points(base, check, result.model))
        Log.i("StockLabTest", "${result.score}, independent RGB MAE $before -> $after")
        assertTrue(result.score.fitted < result.score.baseline)
        assertTrue(after < before)
    }
}
