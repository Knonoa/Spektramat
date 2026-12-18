package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.data.ReferencePhotos
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class CustomStockRenderTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val identity = "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n"
    private val store get() = File(context.filesDir, "custom-stocks")

    @Before fun start() { assertNull(FilmEngine.start(context)) }

    private fun render(look: Look, r: Float = .18f, b: Float = .18f): FloatArray {
        val pixels = FloatArray(16*16*3) { when (it % 3) { 0 -> r; 1 -> .18f; else -> b } }
        FilmEngine.fromLinearRgb(16, 16, pixels).use { image ->
            FilmEngine.developFloat(image, look.photoGrade(), look.photoOrder(1L), look.finish(), look.finishTable()).use { result ->
                return FloatArray(3).also { result.pixels().asFloatBuffer().get(it) }
            }
        }
    }

    private fun checkStock(stock: FilmStock) {
        val look = Look(grain = 0f, glare = 0f, halation = 0f).withFilm(stock.id)
        assertTrue(stock.custom)
        assertEquals(stock.id, Look.fromJson(look.toJson().toString()).film)
        assertNotEquals(PhotoLutCache.key(Look().photoOrder(1L), 33), PhotoLutCache.key(look.photoOrder(1L), 33))
        if (stock.lut) {
            val out = render(look, .8f, .03f)
            assertTrue(out[0] > .85f && out[2] < .22f)
            assertEquals(2, stock.cubeSize)
        } else {
            val model = requireNotNull(stock.reference)
            assertEquals(243, model.spectra.size)
            val rows = model.spectraCsv().trimEnd().lines().drop(1)
            assertEquals(81, rows.size)
            for ((i, row) in rows.withIndex()) {
                val cells = row.split(',')
                assertEquals(380 + i * 5, cells.first().toInt())
                assertEquals(List(3) { model.spectra[81*it + i] }, cells.drop(1).map { it.toFloat() })
            }
            val out = render(look)
            assertTrue(out[0] > out[2] + .03f)
        }
        PhotoPreviewLut.bake(look.photoOrder(1L),17).use { assertTrue(it.pixels().asFloatBuffer().get().isFinite()) }
        PreviewLut.bake(look.order(1L),17).use { assertEquals(stock.id, it.metadata.getString("film")) }
        VideoLut.bake(look.order(1L),look.grade(0f),17).use { assertEquals(stock.id, it.metadata.getString("film")) }
    }

    @Test fun importAndRestore() = runBlocking {
        // Re-run in another instrumentation process to test the stored files
        // before any call that could register a new LUT or reference profile.
        val existing = FilmEngine.catalog.stocks.filter { it.custom && it.name.startsWith("Contract-") }
        if (InstrumentationRegistry.getArguments().getString("expectRestore") == "true") {
            assertTrue("LUT missing after restart", existing.any { it.lut })
            assertTrue("reference models missing after restart", existing.count { it.reference != null } >= 2)
        }
        existing.forEach(::checkStock)
        val cube = FilmEngine.importCube(identity.byteInputStream(), "Contract-LUT")
        assertEquals(cube.id, FilmEngine.importCube(identity.byteInputStream(), "Duplicate").id)
        checkStock(cube)
        val photos = listOf(0xffffaf69.toInt(), 0xffd38056.toInt()).mapIndexed { i, color ->
            val file = File(context.cacheDir, "contract-$i.png")
            val bitmap = Bitmap.createBitmap(880, 192, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            file
        }
        val single = ReferencePhotos.analyze(context.contentResolver, listOf(Uri.fromFile(photos.first()))) {}
        val both = ReferencePhotos.analyze(context.contentResolver, photos.map { Uri.fromFile(it) }) {}
        photos.forEach { it.delete() }
        assertEquals(1, single.count)
        assertEquals(2, both.count)
        assertNotEquals(single.spectra, both.spectra)
        val film = FilmEngine.createReference("Contract-Film", Look.DEFAULT_FILM, both, .8f)
        assertEquals(film.id, FilmEngine.createReference("Duplicate", Look.DEFAULT_FILM, both, .8f).id)
        assertNotEquals(film.id, FilmEngine.createReference("Contract-Light", Look.DEFAULT_FILM, both, .5f).id)
        assertEquals(film, FilmEngine.catalogFlow.value.film(film.id))
        checkStock(film)
    }

    @Test fun rejectedCubeLeavesNeitherCatalogEntryNorFiles() {
        val before = FilmEngine.catalog.stocks
        val files = store.list()?.toSet().orEmpty()
        for (bad in listOf("LUT_1D_SIZE 2\n", identity.replace("1 0 0", "1 0"), "LUT_3D_SIZE 129\n")) {
            try { FilmEngine.importCube(bad.byteInputStream(), "bad"); fail("accepted bad cube") }
            catch (_: IOException) { }
        }
        val oversize = object : java.io.InputStream() {
            override fun read(): Int = error("expected a buffered read")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = length
        }
        try { FilmEngine.importCube(oversize, "too large"); fail("accepted oversized file") }
        catch (e: IOException) { assertTrue(e.message.orEmpty().contains("16 MiB")) }
        assertEquals(before, FilmEngine.catalog.stocks)
        assertEquals(files, store.list()?.toSet().orEmpty())
    }
}
