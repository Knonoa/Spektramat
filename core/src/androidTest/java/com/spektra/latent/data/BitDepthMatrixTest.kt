package com.spektra.latent.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.model.Look
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt

/** Real Decoder -> editing -> Printer -> MediaStore -> decode, at every depth. */
@RunWith(AndroidJUnit4::class)
class BitDepthMatrixTest {
    @Test fun eightBitPng() = check("rgb8.png", false)
    @Test fun eightBitJpeg() = check("rgb8.jpg", false)
    @Test fun tenBitPackedRaw() = check("bayer10.dng", true)
    @Test fun fourteenBitPackedRaw() = check("bayer14.dng", true)
    @Test fun sixteenBitPng() = check("rgb16.png", false)
    @Test fun sixteenBitRaw() = check("bayer16.dng", true)

    private fun check(name: String, raw: Boolean) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val startup = withTimeout(120_000) { app.startup.first { it is Startup.Ready } as Startup.Ready }
        val file = File(app.cacheDir, "depth-${System.nanoTime()}-$name")
        val store = PhotoProxyStore.get(app)
        val look = Look(exposure = .5f, grain = 0f, halation = 0f, glare = 0f, interLayer = 0f,
            model = PhotoModel(outputCctfEncoding = false, unsharpAmount = 0f, printExposureCompensation = false))
        try {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            if (name.endsWith("jpg")) {
                val bitmap = assets.open("bit-depth/rgb8.png").use { BitmapFactory.decodeStream(it) }!!
                try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) } }
                finally { bitmap.recycle() }
            } else assets.open("bit-depth/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
            val digest = hash(file)
            val frame = Frame(-992001L, -1L, 1, file, name, raw, 256, 64,
                0L, "", "", 0, 0.0, 0.0, 0.0, 0f, look, file, 1)
            Decoder.decode(file, 0).use { original ->
                assertFalse("$name must decode real samples", original.previewOnly)
                assertEquals(256, original.width); assertEquals(64, original.height)
                val source = original.pixels().asFloatBuffer()
                assertTrue((0 until source.limit()).all { source[it].isFinite() })
                fun patch(p: Int) = (0..2).map { source[(32 * 256 + p * 32 + 16) * 3 + it] }.average()
                assertTrue("$name adjacent source codes collapsed", patch(4) > patch(3))
                if (raw) {
                    assertTrue("$name lost below-black samples", patch(0) < 0)
                    assertTrue("$name lost above-white samples", patch(7) > 1)
                }
                val before = ByteArray(original.pixels().remaining()).also { original.pixels().get(it) }
                val light = listOf(-2f, 0f, 2f).map { ev ->
                    FilmEngine.adjustPhoto(original, look.copy(exposure = ev).grade(0f), look.finish(), look.finishTable()).let { image ->
                        try { pixels(image).map { (it ushr 16) and 255 }.average() }
                        finally { image.recycle() }
                    }
                }
                assertTrue("$name exposure has no visible response: $light", light.zipWithNext().all { (a, b) -> b > a + 5 })
                assertArrayEquals("$name editing mutated source", before,
                    ByteArray(original.pixels().remaining()).also { original.pixels().get(it) })

                // Exercise the actual shared workbench cache, including a disk reload.
                store.acquire(frame, "", look.lensShading, 1280).use { proxy ->
                    assertEquals(source, proxy.pixels().asFloatBuffer())
                }
                store.clearMemory()
                store.acquire(frame, "", look.lensShading, 1280).use { proxy ->
                    assertEquals(source, proxy.pixels().asFloatBuffer())
                }
                store.acquire(frame, "", look.lensShading, 1).use { assertEquals(1, it.width) }

                FilmEngine.developFloat(original, look.photoGrade(), look.photoOrder(frame.id * 7919L + 1L),
                    look.finish(), look.finishTable()).use { expected ->
                    val samples = expected.pixels().asFloatBuffer()
                    assertTrue("$name render produced nonfinite values", (0 until samples.limit()).all { samples[it].isFinite() })
                    val renderBefore = FloatArray(samples.remaining()).also { samples.duplicate().get(it) }
                    for (format in PrintFormat.entries) {
                        val printed = Printer.print(app, startup.library, frame, look, 0, format) { }
                        try {
                            assertTrue("$name/$format not in gallery", printed.inGallery)
                            assertEquals(256, printed.width); assertEquals(64, printed.height)
                            expected.display(0).let { bitmap ->
                                try { assertArrayEquals("$name/$format used the wrong render", pixels(bitmap), pixels(printed.shown)) }
                                finally { bitmap.recycle() }
                            }
                            app.contentResolver.query(printed.uri, arrayOf(MediaStore.Images.Media.MIME_TYPE,
                                MediaStore.Images.Media.IS_PENDING), null, null, null)!!.use { cursor ->
                                assertTrue(cursor.moveToFirst()); assertEquals(format.mime, cursor.getString(0)); assertEquals(0, cursor.getInt(1))
                            }
                            val bytes = app.contentResolver.openInputStream(printed.uri)!!.use { it.readBytes() }
                            when (format) {
                                PrintFormat.PNG -> {
                                    assertEquals(16, bytes[24].toInt())
                                    val rows = pngRows(bytes)
                                    val data = ByteBuffer.wrap(rows).order(ByteOrder.BIG_ENDIAN)
                                    for (y in 0 until 64) {
                                        assertEquals(0, data.get().toInt())
                                        for (x in 0 until 256 * 3) {
                                            val code = (samples[y * 256 * 3 + x].coerceIn(0f, 1f).toDouble() * 65535).roundToInt()
                                            assertEquals("$name PNG sample $x,$y", code, data.short.toInt() and 65535)
                                        }
                                    }
                                }
                                PrintFormat.DNG -> {
                                    val saved = File(app.cacheDir, "depth-output-${System.nanoTime()}.dng")
                                    try {
                                        saved.writeBytes(bytes)
                                        Decoder.decode(saved, 0).use { decoded ->
                                            assertFalse(decoded.previewOnly)
                                            assertEquals(256, decoded.width); assertEquals(64, decoded.height)
                                            val actual = decoded.pixels().asFloatBuffer()
                                            for (i in 0 until actual.limit()) assertEquals("$name DNG sample $i", samples[i], actual[i], .002f)
                                        }
                                    } finally { saved.delete() }
                                }
                                PrintFormat.JPEG -> {
                                    assertEquals(255, bytes[0].toInt() and 255); assertEquals(216, bytes[1].toInt() and 255)
                                    val jpeg = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!
                                    try {
                                        assertEquals(256, jpeg.width); assertEquals(64, jpeg.height)
                                        val reference = pixels(printed.shown); val actual = pixels(jpeg)
                                        // Exclude only patch boundaries affected by JPEG ringing.
                                        var total = 0L; var count = 0
                                        for (y in 0 until 64) for (x in 0 until 256) if (x % 32 in 8..23) {
                                            val i = y * 256 + x
                                            for (shift in listOf(16, 8, 0)) {
                                                total += kotlin.math.abs(((reference[i] ushr shift) and 255) - ((actual[i] ushr shift) and 255))
                                                count++
                                            }
                                        }
                                        assertTrue("$name JPEG differs from full render: ${total.toDouble() / count}", total.toDouble() / count < 3.0)
                                    }
                                    finally { jpeg.recycle() }
                                }
                            }
                            // Encoding is allowed to quantize its file, never the float render.
                            assertArrayEquals("$name/$format encoding changed float samples", renderBefore,
                                FloatArray(samples.remaining()).also { samples.duplicate().get(it) }, 0f)
                        } finally { printed.shown.recycle(); app.contentResolver.delete(printed.uri, null, null) }
                    }
                }
            }
            assertArrayEquals("$name changed original bytes", digest, hash(file))
        } finally { store.clearMemory(); file.delete() }
    }

    private fun hash(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
    private fun pngRows(bytes: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).apply { position(8) }
        val compressed = ByteArrayOutputStream()
        while (buffer.hasRemaining()) {
            val size = buffer.int
            val kind = ByteArray(4).also { buffer.get(it) }.toString(Charsets.US_ASCII)
            val payload = ByteArray(size).also { buffer.get(it) }
            buffer.int
            if (kind == "IDAT") compressed.write(payload)
        }
        return InflaterInputStream(ByteArrayInputStream(compressed.toByteArray())).use { it.readBytes() }
    }
}
