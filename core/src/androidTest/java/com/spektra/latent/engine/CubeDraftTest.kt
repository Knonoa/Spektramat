package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.data.LutBatch
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** External files are supplied only at test time: no third-party looks in the APK. */
@RunWith(AndroidJUnit4::class)
class CubeDraftTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val grid = "LUT_3D_SIZE 2\n0 0 0\n0 0 1\n0 1 0\n0 1 1\n1 0 0\n1 0 1\n1 1 0\n1 1 1\n"
    @Before fun start() { assertNull(FilmEngine.start(app)) }

    @Test fun errorsAreActionableAndPreviewUsesOneImmutableCopy() = runBlocking {
        val stocks = FilmEngine.catalog.stocks
        val before = app.cacheDir.list().orEmpty().filter { it.startsWith("review-") }.toSet()
        for ((text, problem) in listOf("PK\u0003\u0004.zip" to CubeDraft.Problem.Archive,
            "\uFEFFLUT_1D_SIZE 1\n0 0 0" to CubeDraft.Problem.Shaper,
            "LUT_1D_SIZE 1\n$grid" to CubeDraft.Problem.Shaper,
            "$grid\n0 1 0" to CubeDraft.Problem.Format,
            "LUT_3D_SIZE 144\n" to CubeDraft.Problem.Format,
            grid.replace("0 1 0", "0 nan 0") to CubeDraft.Problem.Format)) {
            val error = runCatching { CubeDraft.read(app.cacheDir, text.byteInputStream()) }.exceptionOrNull()
            assertEquals(problem, (error as? CubeDraft.Invalid)?.problem)
        }
        val bytes = ("\uFEFFTITLE \"Red and blue\"\r\n" + grid).toByteArray()
        CubeDraft.read(app.cacheDir, bytes.inputStream()).use { draft ->
            assertTrue(draft.checkEncoding("DJI_D-Log to Rec709.CUBE"))
            assertTrue(draft.checkEncoding("Alexa_LogC2Video.cube"))
            assertTrue(draft.checkEncoding("SLog3toRec709.cube"))
            assertFalse(draft.checkEncoding("Teal Orange sRGB.cube"))
            bytes.fill(0)
            assertEquals(2, draft.size)
            FilmEngine.fromLinearRgb(32,32,FloatArray(32*32*3) { if (it%3 == 0) .8f else .05f }).use { img ->
                val l = Look()
                val preview = draft.proof(img, l.photoGrade(), l.exposure, l.finish(), l.finishTable())
                assertTrue((preview.getPixel(3,3) and 255) > 215)
                preview.recycle()
            }
        }
        assertEquals(before, app.cacheDir.list().orEmpty().filter { it.startsWith("review-") }.toSet())
        assertEquals(stocks, FilmEngine.catalog.stocks)
    }

    @Test fun downloadedFilesThroughAndroid() = runBlocking {
        val dir = File(app.filesDir, "downloaded-luts")
        val rows = File(dir, "cases.tsv")
        assumeTrue(rows.isFile)
        val source = BitmapFactory.decodeFile(File(dir, "source.png").path)
        val look = Look()
        val cases = rows.readLines().filter { it.isNotBlank() }
        require(cases.isNotEmpty())
        // Stage the same original bytes through an archive before the direct-file pass below.
        val pack = File.createTempFile("third-party-", ".zip", app.cacheDir)
        val accepted = mutableMapOf<String, String>()
        try {
            ZipOutputStream(pack.outputStream()).use { out ->
                for (line in cases) {
                    val name = line.substringBefore('\t')
                    require(Regex("[a-zA-Z0-9._-]+").matches(name) && !name.startsWith('.'))
                    out.putNextEntry(ZipEntry("Pack/$name"))
                    File(dir, name).inputStream().use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            LutBatch().use { batch ->
                val before = FilmEngine.catalog.stocks
                batch.read(app, listOf(Uri.fromFile(pack)))
                assertEquals(before, FilmEngine.catalog.stocks)
                assertEquals(cases.size, batch.items.size + batch.issues.size)
                for (item in batch.items) accepted[item.label.substringAfterLast('/')] = item.draft.id()
                for (issue in batch.issues) {
                    val name = issue.label.substringAfterLast('/')
                    assertEquals(cases.single { it.startsWith("$name\t") }.substringAfter('\t'), issue.problem?.name)
                }
                Log.i("CubeTest", "ZIP: ${accepted.size} accepted, ${batch.issues.size} rejected")
            }
        } finally { pack.delete() }
        FilmEngine.fromBitmap(source).use { image ->
            image.scaled(ReferenceMatch.EDGE).use { small ->
                for (line in cases) {
                    val (name, expected) = line.split('\t')
                    require(Regex("[a-zA-Z0-9._-]+").matches(name) && !name.startsWith('.'))
                    val file = File(dir, name)
                    val before = FilmEngine.catalog.stocks
                    val result = runCatching { file.inputStream().use { CubeDraft.read(app.cacheDir, it) } }
                    assertEquals(before, FilmEngine.catalog.stocks)
                    if (expected.toIntOrNull() == null) {
                        assertEquals(name, expected, (result.exceptionOrNull() as? CubeDraft.Invalid)?.problem?.name)
                        assertTrue(name, runCatching { file.inputStream().use { FilmEngine.importCube(it, name) } }.isFailure)
                        assertEquals(before, FilmEngine.catalog.stocks)
                        Log.i("CubeTest", "$name rejected $expected")
                        continue
                    }
                    result.getOrThrow().use { draft ->
                        assertEquals(name, expected.toInt(), draft.size)
                        assertEquals(name, accepted[name], draft.id())
                        val preview = draft.proof(small,look.photoGrade(),look.exposure,look.finish(),look.finishTable())
                        assertEquals(before, FilmEngine.catalog.stocks)
                        val stock = draft.save(name)
                        assertTrue(stock.lut && stock.custom && stock.cubeSize == expected.toInt())
                        assertEquals(stock.id, file.inputStream().use { FilmEngine.importCube(it, "duplicate").id })
                        val actual = look.withFilm(stock.id)
                        fun print(img: LinearImage) = FilmEngine.develop(img, actual.photoGrade(), actual.photoOrder(1L), actual.finish(), actual.finishTable())
                        val replay = print(small)
                        assertTrue("$name preview differs from same-size print", preview.sameAs(replay))
                        val textured = actual.copy(lutTexture = LutTexture(enabled = true))
                        val order = textured.photoOrder(1L)
                        val proof = FilmEngine.develop(small, textured.photoGrade(), order, textured.finish(),
                            textured.finishTable(), lane = FilmEngine.PROOF)
                        val printWithTexture = FilmEngine.develop(small, textured.photoGrade(), order, textured.finish(),
                            textured.finishTable(), lane = FilmEngine.PRINT)
                        try {
                            assertTrue("$name texture preview differs from same-size print", proof.sameAs(printWithTexture))
                            assertFalse("$name texture has no effect on fixture", proof.sameAs(preview))
                        } finally {
                            preview.recycle(); replay.recycle(); proof.recycle(); printWithTexture.recycle()
                        }
                        PhotoPreviewLut.bake(actual.photoOrder(1L), 17).use { lut ->
                            val samples = lut.pixels().asFloatBuffer()
                            while (samples.hasRemaining()) assertTrue(name, samples.get().isFinite())
                        }
                        val photo = print(image)
                        assertEquals(source.width, photo.width); assertEquals(source.height, photo.height)
                        if (name.startsWith("mmode-") || name.startsWith("slay-")) {
                            assertFalse(name, source.sameAs(photo))
                            File(dir,"$name.png").outputStream().use { assertTrue(photo.compress(Bitmap.CompressFormat.PNG,100,it)) }
                        }
                        Log.i("CubeTest", "$name OK ${draft.size} ${photo.width}x${photo.height} encodingWarning=${draft.checkEncoding(name)}")
                        photo.recycle()
                    }
                }
            }
        }
        source.recycle()
    }
}
