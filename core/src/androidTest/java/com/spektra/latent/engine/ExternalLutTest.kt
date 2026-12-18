package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.model.Look
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

@RunWith(AndroidJUnit4::class)
class ExternalLutTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val curve = "# ExternalLutTest\nLUT_1D_SIZE 2\n0 0 0\n1 1 1\n"
    private val grid = "LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n"
    private val rgb = floatArrayOf(.8f, .5f, .1f, .2f, .3f, .7f)
    private fun read(bytes: ByteArray) = CubeDraft.read(app.cacheDir, bytes.inputStream())
    @Before fun start() { assertNull(FilmEngine.start(app)) }

    // A swap of red and blue catches accidental use of a blue-fast Hald, not just PNG decoding.
    private fun hald8(alpha: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        for (i in 0..63) bitmap.setPixel(i%8, i/8, Color.argb(if (alpha && i == 13) 120 else 255,
            i/16*85, i/4%4*85, i%4*85))
        val bytes = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
        bitmap.recycle()
        return bytes.toByteArray()
    }

    private fun hald16(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        fun chunk(tag: String, contents: ByteArray) {
            val data = tag.toByteArray() + contents
            out.writeInt(contents.size); out.write(data)
            out.writeInt(CRC32().apply { update(data) }.value.toInt())
        }
        out.write(byteArrayOf(-119,80,78,71,13,10,26,10))
        chunk("IHDR", byteArrayOf(0,0,0,8,0,0,0,8,16,2,0,0,0))
        val pixels = ByteArrayOutputStream()
        DataOutputStream(DeflaterOutputStream(pixels)).use { z ->
            for (i in 0..63) {
                if (i%8 == 0) z.writeByte(0)
                z.writeShort(i/16*21845); z.writeShort(31001); z.writeShort(i%4*21845)
            }
        }
        chunk("IDAT", pixels.toByteArray()); chunk("IEND", byteArrayOf())
        return bytes.toByteArray()
    }

    private fun verifyPrint(draft: CubeDraft, profile: LutProfile, stock: FilmStock) {
        val l = Look().withFilm(stock.id)
        FilmEngine.fromLinearRgb(32, 24, FloatArray(32*24*3) { rgb[it%rgb.size] }).use { image ->
            val proof = draft.proof(image, l.photoGrade(), l.exposure, l.finish(), l.finishTable(), profile)
            val print = FilmEngine.develop(image, l.photoGrade(), l.photoOrder(1L), l.finish(), l.finishTable())
            assertTrue(stock.name, proof.sameAs(print))
            proof.recycle(); print.recycle()
        }
    }

    private fun checkBackup(stock: FilmStock, version: Int) {
        val archive = ByteArrayOutputStream().apply { FilmEngine.exportStock(stock.id, this) }.toByteArray()
        val payload = ByteArrayOutputStream()
        val metadata = JSONObject(StockPackage.read(archive.inputStream(), payload))
        assertEquals(version, metadata.getInt("v"))
        FilmEngine.editStock(stock.id, archived = true)
        assertEquals(stock, FilmEngine.importStock(archive.inputStream()))
        if (version == 2) {
            // A valid outer checksum may not relabel a payload with another color transform.
            metadata.put("profile", if (stock.lutProfile.wire == 0) 1 else 0)
            val changed = ByteArrayOutputStream().apply {
                StockPackage.write(this, metadata.toString(), payload.size().toLong(), payload.toByteArray().inputStream())
            }
            assertTrue(runCatching { FilmEngine.importStock(changed.toByteArray().inputStream()) }.isFailure)
        }
    }

    @Test fun haldChannelsBitDepthAndOpaqueAlphaAreStrict() {
        val png = hald8()
        for (bad in listOf(hald8(true), png.copyOf().also { it[28] = 1 }, png.copyOf(png.size-5))) {
            val e = runCatching { read(bad).close() }.exceptionOrNull()
            assertEquals(CubeDraft.Problem.Hald, (e as? CubeDraft.Invalid)?.problem)
        }
        for ((index, bytes) in listOf(png, hald16()).withIndex()) read(bytes).use { draft ->
            assertEquals(LutInfo(4, hald = 2), draft.info)
            val stock = draft.save("Hald-$index")
            val expected = floatArrayOf(.1f, .5f, .8f, .7f, .3f, .2f)
            if (index == 1) { expected[1] = 31001/65535f; expected[4] = expected[1] }
            assertArrayEquals(expected, StockLab.points(stock, rgb), .000002f)
            verifyPrint(draft, LutProfile.Default, stock)
            checkBackup(stock, 2)
        }
    }

    @Test fun channelCurvesThenGridAndIntegerBlueFastest() {
        val combined = "LUT_1D_SIZE 2\nLUT_1D_INPUT_RANGE 0 1\nLUT_3D_INPUT_RANGE 0 2\n" +
            grid.substringBefore("0 0 0") + "2 0 0\n0 2 2\n" + grid.substringAfter('\n')
        val three = buildString {
            append("0 341 682 1023\n")
            for (r in 0..3) for (g in 0..3) for (b in 0..3) append("${(3-r)*1365} ${g*1365} ${b*1365}\n")
        }
        for ((content, info) in listOf(combined to LutInfo(2,2), three to LutInfo(4,bits3dl=12))) {
            read(content.toByteArray()).use { draft ->
                assertEquals(info, draft.info)
                val stock = draft.save("Inverse red")
                assertArrayEquals(floatArrayOf(.2f,.5f,.1f,.8f,.3f,.7f), StockLab.points(stock, rgb), .000002f)
                verifyPrint(draft, LutProfile.Default, stock)
                checkBackup(stock, 2)
            }
        }
        for (bad in listOf(three.replace("341", "345"), three.replace("4095", "3000"))) {
            assertEquals(CubeDraft.Problem.ThreeDL, (runCatching { read(bad.toByteArray()).close() }.exceptionOrNull() as? CubeDraft.Invalid)?.problem)
        }
    }

    @Test fun profilesStaySeparateThroughPrintingCacheAndBackup() {
        read(("# Legacy\n" + grid).toByteArray()).use { checkBackup(it.save("Legacy"), 1) }
        read(curve.toByteArray()).use { draft ->
            assertEquals(LutInfo(0, 2), draft.info)
            val camera = LutProfile(LutEncoding.VLOG, LutEncoding.GAMMA24)
            val profiles = listOf(LutProfile.Default, LutProfile(LutEncoding.LINEAR), camera,
                LutProfile(LutEncoding.SLOG3_CINE, LutEncoding.BT709), LutProfile(LutEncoding.DLOG))
            if (InstrumentationRegistry.getArguments().getString("expectRestore") == "true") {
                for (p in profiles) assertEquals(p, FilmEngine.catalog.film(draft.id(p))?.lutProfile)
            }
            val stocks = FilmEngine.saveLuts(profiles.map { FilmEngine.LutRequest(draft, "LUT variants", it) }).map { requireNotNull(it) }
            assertEquals(profiles.size, stocks.distinctBy { it.id }.size)
            assertEquals(profiles.size, stocks.distinctBy { it.name }.size)
            assertTrue(stocks.first().id.matches(Regex("lut:user:[0-9a-f]{64}")))
            assertTrue(stocks[2].id.startsWith("lut:user:p42:"))
            assertArrayEquals(rgb, StockLab.points(stocks.first(), rgb), .000001f)
            assertEquals(.214041f, StockLab.points(stocks[1], rgb)[1], .00001f)
            for ((p, stock) in profiles.zip(stocks)) {
                assertTrue(stock.custom && stock.lut)
                assertEquals(p, stock.lutProfile)
                assertEquals(draft.id(p), stock.id)
                verifyPrint(draft, p, stock)
                val look = Look().withFilm(stock.id)
                assertEquals(stock.id, Look.fromJson(look.toJson().toString()).film)
                VideoLut.bake(look.order(1L), look.grade(0f), 17).use { assertEquals(stock.id, it.metadata.getString("film")) }
                PhotoPreviewLut.bake(look.photoOrder(1L), 17).use { assertTrue(it.pixels().asFloatBuffer().get().isFinite()) }
                checkBackup(stock, 2)
            }
            val local = FilmEngine.editStock(stocks[2].id, "Local name", favorite = true, archived = true)
            val restored = FilmEngine.saveLuts(listOf(FilmEngine.LutRequest(draft, "Duplicate", camera))).single()
            assertEquals(local.copy(archived = false), restored)
        }
    }

    @Test fun perItemFailureDoesNotPublishBrokenStockOrLoseGoodResults() {
        read(("# valid\n"+curve).toByteArray()).use { ok ->
            val bad = read(("# stale ${System.nanoTime()}\n"+curve).toByteArray())
            bad.close()
            val progress = mutableListOf<Int>()
            val result = FilmEngine.saveLuts(listOf(FilmEngine.LutRequest(bad, "Gone"), FilmEngine.LutRequest(ok, "Kept"))) {
                progress.add(it)
            }
            assertEquals(listOf(0, 1), progress)
            assertNull(result.first()); assertNull(FilmEngine.catalog.film(bad.id()))
            assertEquals(ok.id(), result.last()?.id)
            assertEquals(result.last(), FilmEngine.catalogFlow.value.film(ok.id()))
        }
    }
}
