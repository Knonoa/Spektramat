package com.spektra.latent.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** With -PcanonMatch=true, compare the actual Android CPU pipeline to the PyTorch
 * goldens produced by tools/color_match/verify_onnx.py. No gallery or network access. */
@RunWith(AndroidJUnit4::class)
class CanonMatchTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val fixtures get() = InstrumentationRegistry.getInstrumentation().context.assets

    @Test fun packagingAndNativeRuntimeAgree() = runBlocking {
        val packaged = app.assets.list("canoncgt").orEmpty().toSet()
        val licenses = app.assets.list("licenses/onnxruntime").orEmpty().toSet()
        if (canonBackend == null) {
            assertTrue(packaged.isEmpty() && licenses.isEmpty())
            assertFalse(CanonMatch.isAvailable(app))
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff226699.toInt())
                assertNull(CanonMatch.embedding(app, bitmap))
                assertNull(CanonMatch.predict(app, bitmap, unit()))
                assertFalse(bitmap.isRecycled)
            } finally { bitmap.recycle() }
        } else {
            assertTrue(licenses.containsAll(listOf("LICENSE", "ThirdPartyNotices.txt")))
            assertTrue(packaged.containsAll(listOf("embedding.onnx", "canonicalizer.onnx", "restyler.onnx",
                "LICENSE.txt", "NOTICE.txt", "manifest.json")))
            assertTrue("Opt-in APK must load the CPU provider and all three models", CanonMatch.isAvailable(app))
        }
    }

    @Test fun invalidInputsNeverPublishAndCancellationIsNotSwallowed() = runBlocking {
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        try {
            assertNull(CanonMatch.embedding(app, emptyList()))
            assertNull(CanonMatch.embedding(app, List(13) { bitmap }))
            assertNull(CanonMatch.embedding(app, bitmap)) // transparent
            bitmap.eraseColor(0xff3366aa.toInt())
            assertNull(CanonMatch.predict(app, bitmap, FloatArray(63)))
            assertNull(CanonMatch.predict(app, bitmap, FloatArray(64)))
            assertNull(CanonMatch.predict(app, bitmap, unit().apply { this[1] = Float.NaN }))
            var propagated = false
            launch {
                cancel()
                try { CanonMatch.embedding(app, bitmap) }
                catch (_: CancellationException) { propagated = true }
            }.join()
            assertTrue(propagated)
            assertFalse(bitmap.isRecycled)
        } finally { bitmap.recycle() }
        assertNull(CanonMatch.predict(app, bitmap, unit()))
    }

    @Test fun cpuMatchesPyTorchAcrossBothGraphsAndMixedReferences() = runBlocking {
        assumeTrue("Requires -PcanonMatch=true", canonBackend != null)
        assertTrue(CanonMatch.isAvailable(app))
        assertTrue("Generate Android goldens with tools/color_match/verify_onnx.py (see ONNX.zh-CN.md)",
            fixtures.list("").orEmpty().contains("fixtures.json"))
        withImage("source") { source ->
            withImage("reference") { reference ->
                assertEquals(379, source.width); assertEquals(257, source.height)
                assertEquals(199, reference.width); assertEquals(311, reference.height)
                val pixels = snapshot(source)
                compare("source", pixels.tensor(), 2e-6f)
                compare("reference", snapshot(reference).tensor(), 2e-6f)
                val sourceStyle = checkNotNull(CanonMatch.embedding(app, source))
                val referenceStyle = checkNotNull(CanonMatch.embedding(app, reference))
                compare("source_embedding", sourceStyle)
                compare("reference_embedding", referenceStyle)

                // Feed only real predictions downstream, never the reference tensors.
                val pair = checkNotNull(CanonMatch.predict(app, source, referenceStyle))
                compare("canonicalizer", pair.canonicalizer)
                assertTrue(pair.canonicalizer.any { it < 0f } && pair.canonicalizer.any { it > 1f })
                compare("canonical_image", pixels.tensor(pair.canonicalizer))
                compare("restyler", pair.restyler)

                // A different Bitmap with identical bytes must not receive an extra vote.
                withImage("source") { duplicate ->
                    val group = checkNotNull(CanonMatch.embedding(app, listOf(source, reference, duplicate)))
                    val streamed = checkNotNull(CanonMatch.average(listOf(sourceStyle, referenceStyle)))
                    assertArrayEquals(streamed, group, 1e-5f)
                    assertFalse(duplicate.isRecycled)
                }
                assertFalse(source.isRecycled || reference.isRecycled)
            }
        }
    }

    private fun unit() = FloatArray(64).apply { this[0] = 1f }

    private inline fun withImage(name: String, block: (Bitmap) -> Unit) {
        val bitmap = fixtures.open("$name.png").use { stream ->
            checkNotNull(BitmapFactory.decodeStream(stream, null, BitmapFactory.Options().apply { inScaled = false }))
        }
        try { block(bitmap) } finally { bitmap.recycle() }
    }

    private fun snapshot(bitmap: Bitmap): CanonPixels {
        val w = bitmap.width; val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return CanonPixels(w, h, pixels)
    }

    private fun compare(name: String, actual: FloatArray, limit: Float = 1e-4f) {
        val bytes = fixtures.open("$name.f32").use { it.readBytes() }
        assertEquals(name, actual.size * 4, bytes.size)
        val expected = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        var max = 0f
        var sum = 0.0
        for (v in actual) {
            val error = abs(v - expected.get())
            max = maxOf(max, error)
            sum += error
        }
        val mae = sum / actual.size
        assertTrue("$name: max abs=$max, MAE=$mae", max <= limit && mae <= 1e-5)
    }
}
