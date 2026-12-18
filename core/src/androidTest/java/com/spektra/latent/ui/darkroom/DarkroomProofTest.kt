package com.spektra.latent.ui.darkroom

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.data.Decoder
import com.spektra.latent.data.Frame
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.model.Controls
import com.spektra.latent.model.Look
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DarkroomProofTest {
    @Test fun rapidExposureEditsPublishTheLastFullEngineProof() {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val startup = runBlocking { withTimeout(120_000) { app.startup.first { it is Startup.Ready } as Startup.Ready } }
        val file = File(app.cacheDir, "proof-requests-${System.nanoTime()}.png")
        val input = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) for (x in 0 until width) {
                val grey = 30 + x * 190 / (width - 1)
                setPixel(x, y, Color.rgb(grey, (grey * .8f).toInt(), 40 + y * 150 / (height - 1)))
            }
        }
        file.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        input.recycle()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val look = Look(grain = 0f, glare = 0f, halation = 0f, interLayer = 0f)
        val frame = Frame(-912341L, -1L, 1, file, "proof test", false, 120, 80,
            0L, "", "", 0, 0.0, 0.0, 0.0, 0f, look, file, 1)
        lateinit var state: DarkroomState
        var stateCreated = false
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
        fun waitForProof(exact: Boolean = true) {
            val deadline = SystemClock.uptimeMillis() + 90_000
            while (SystemClock.uptimeMillis() < deadline) {
                var done = false
                var failure: String? = null
                onMain { done = state.ready && !state.proofing && (!exact || state.exact); failure = state.failure }
                assertNull(failure)
                if (done) return
                SystemClock.sleep(25)
            }
            fail("The latest exposure request never published a proof")
        }
        try {
            onMain {
                state = DarkroomState(app, startup.library, frame, scope)
                stateCreated = true
                state.previewActivity(pickingStocks = true, exporting = false)
            }
            waitForProof() // The stock page must settle without tapping or leaving it.
            val exposure = Controls.scene.first { it.id == "exposure" }
            onMain {
                state.previewActivity(pickingStocks = true, exporting = true)
                state.syncPersisted(look.copy(exposure = -.75f))
                state.requestExact()
            }
            waitForProof(exact = false)
            onMain {
                assertFalse(state.exactRunning || state.exact)
                assertFalse(state.canUndo)
                state.previewActivity(pickingStocks = true, exporting = false)
                state.requestExact()
                state.requestExact()
                assertTrue("A tap bypasses the automatic delay", state.exactRunning)
            }
            waitForProof() // A persisted edit must not be stranded on its draft.

            // Keep sending changes faster than the former 16 ms debounce. Count
            // actual publications before commit, not the number of events sent.
            var seen = 0
            var last: Bitmap? = null
            val start = SystemClock.uptimeMillis()
            var tick = 0
            while (SystemClock.uptimeMillis() - start < 1200L) {
                onMain {
                    val image = state.proof!!.asAndroidBitmap()
                    if (last != null && last !== image) seen++
                    last = image
                    state.change(exposure.set(state.look, .1f + .025f * (tick++ % 80)))
                }
                SystemClock.sleep(5)
            }
            android.util.Log.i("latent-proof-test", "continuous drag: $tick changes, $seen live frames before commit")
            assertTrue("A continuous drag must publish intermediate frames: $seen for $tick changes", seen >= 2)
            onMain { state.commit() }
            for (ev in listOf(-2f, 2f, -.5f, 1f, -1f, 2.5f, .75f)) {
                onMain { state.change(exposure.set(state.look, ev)); state.commit() }
                SystemClock.sleep(3)
            }
            waitForProof()
            lateinit var finalLook: Look
            lateinit var actual: Bitmap
            onMain { finalLook = state.look; actual = state.proof!!.asAndroidBitmap() }
            assertEquals(.75f, finalLook.exposure, 0f)
            assertFalse(finalLook.model.printExposureCompensation)
            Decoder.decode(file, DarkroomState.PREVIEW_EDGE, look.lensShading, look.aspect).use { decoded ->
                decoded.scaled(DarkroomState.PROOF_EDGE).use { source ->
                    val expected = FilmEngine.develop(source, finalLook.photoGrade(),
                        finalLook.photoOrder(seed = frame.id * 7919L + 1L), finalLook.finish(), finalLook.finishTable(),
                        lane = FilmEngine.THUMB)
                    try {
                        val a = IntArray(actual.width * actual.height)
                        val b = IntArray(expected.width * expected.height)
                        actual.getPixels(a, 0, actual.width, 0, 0, actual.width, actual.height)
                        expected.getPixels(b, 0, expected.width, 0, 0, expected.width, expected.height)
                        assertArrayEquals("The workbench must display the final edit, not an earlier proof", b, a)
                    } finally { expected.recycle() }

                    // Switching tabs is itself a render request. Even a rapid
                    // round-trip must end at the adjusted source, without film.
                    onMain {
                        state.showAdjustmentsOnly(true)
                        state.showAdjustmentsOnly(false)
                        state.showAdjustmentsOnly(true)
                    }
                    waitForProof(exact = false)
                    onMain { actual = state.proof!!.asAndroidBitmap() }
                    val adjusted = FilmEngine.adjustPhoto(source, finalLook.grade(0f), finalLook.finish(), finalLook.finishTable())
                    try {
                        val a = IntArray(actual.width * actual.height)
                        val b = IntArray(adjusted.width * adjusted.height)
                        actual.getPixels(a, 0, actual.width, 0, 0, actual.width, actual.height)
                        adjusted.getPixels(b, 0, adjusted.width, 0, 0, adjusted.width, adjusted.height)
                        assertDisplayClose("Adjustment tab must show the adjusted source", b, a)
                    } finally { adjusted.recycle() }

                    // Continue editing after entering the adjustment tab. The
                    // committed edit must request a new source-only proof.
                    onMain {
                        assertTrue(state.adjustmentsOnly)
                        state.change(exposure.set(state.look, -1.25f))
                        state.commit()
                    }
                    waitForProof(exact = false)
                    onMain {
                        assertTrue(state.adjustmentsOnly)
                        finalLook = state.look
                        actual = state.proof!!.asAndroidBitmap()
                    }
                    assertEquals(-1.25f, finalLook.exposure, 0f)
                    val editedAdjustment = FilmEngine.adjustPhoto(source, finalLook.grade(0f), finalLook.finish(), finalLook.finishTable())
                    try {
                        assertEquals(editedAdjustment.width, actual.width)
                        assertEquals(editedAdjustment.height, actual.height)
                        val a = IntArray(actual.width * actual.height)
                        val b = IntArray(editedAdjustment.width * editedAdjustment.height)
                        actual.getPixels(a, 0, actual.width, 0, 0, actual.width, actual.height)
                        editedAdjustment.getPixels(b, 0, editedAdjustment.width, 0, 0, editedAdjustment.width, editedAdjustment.height)
                        assertDisplayClose("A committed edit in the adjustment tab must update the adjusted source", b, a)
                    } finally { editedAdjustment.recycle() }

                    // Returning to another tab must restore the complete film
                    // render using that same latest edit, not the old proof.
                    onMain { state.showAdjustmentsOnly(false) }
                    waitForProof()
                    onMain {
                        assertFalse(state.adjustmentsOnly)
                        assertEquals(finalLook, state.look)
                        actual = state.proof!!.asAndroidBitmap()
                    }
                    val restoredFilm = FilmEngine.develop(source, finalLook.photoGrade(),
                        finalLook.photoOrder(seed = frame.id * 7919L + 1L), finalLook.finish(), finalLook.finishTable(),
                        lane = FilmEngine.THUMB)
                    try {
                        assertEquals(restoredFilm.width, actual.width)
                        assertEquals(restoredFilm.height, actual.height)
                        val a = IntArray(actual.width * actual.height)
                        val b = IntArray(restoredFilm.width * restoredFilm.height)
                        actual.getPixels(a, 0, actual.width, 0, 0, actual.width, actual.height)
                        restoredFilm.getPixels(b, 0, restoredFilm.width, 0, 0, restoredFilm.width, restoredFilm.height)
                        assertArrayEquals("Leaving adjustments must restore the full film proof with the latest edit", b, a)
                    } finally { restoredFilm.recycle() }
                }
            }
        } finally {
            if (stateCreated) onMain { state.dispose() }
            scope.cancel()
            file.delete()
        }
    }

    @Test fun lutTextureRendersDuringDragAndComparesWithoutEditing() {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val startup = runBlocking { withTimeout(120_000) { app.startup.first { it is Startup.Ready } as Startup.Ready } }
        val file = File(app.cacheDir, "texture-proof-${System.nanoTime()}.png")
        val input = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888)
        for (y in 0 until input.height) for (x in 0 until input.width) {
            input.setPixel(x, y, if (x in 91..124) Color.WHITE else Color.rgb(x, y, 96))
        }
        file.outputStream().use { assertTrue(input.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        input.recycle()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val initial = Look(film = FilmEngine.catalog.luts.first { !it.custom }.id, lutIntensity = 72f, exposure = .25f,
            lutTexture = LutTexture(enabled = true))
        val frame = Frame(-912349L, -1L, 1, file, "texture", false, 240, 160,
            0L, "", "", 0, 0.0, 0.0, 0.0, 0f, initial, file, 1)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun onMain(action: () -> Unit) = instrumentation.runOnMainSync(action)
        lateinit var state: DarkroomState
        fun proof(exact: Boolean): Bitmap {
            val deadline = SystemClock.uptimeMillis() + 30_000
            while (SystemClock.uptimeMillis() < deadline) {
                var bitmap: Bitmap? = null
                onMain {
                    assertNull(state.failure)
                    if (state.ready && !state.proofing && state.exact == exact) bitmap = state.proof?.asAndroidBitmap()
                }
                bitmap?.let { return it }
                SystemClock.sleep(25)
            }
            error("No LUT proof (exact=$exact)")
        }
        onMain { state = DarkroomState(app, startup.library, frame, scope) }
        try {
            val first = proof(true)
            val textured = initial.copy(lutTexture = LutTexture(true, 172f, 160f, 61f))
            onMain { state.change(textured) }
            val live = proof(false)
            assertFalse(first.sameAs(live))
            onMain { state.commit() }
            val settled = proof(true)
            val comparison = runBlocking { state.pureLutProof(textured) }!!.asAndroidBitmap()
            assertFalse(settled.sameAs(comparison))
            Decoder.decode(file, DarkroomState.PREVIEW_EDGE, initial.lensShading, initial.aspect).use { source ->
                fun checkPlate(l: Look, actual: Bitmap) {
                    val expected = FilmEngine.develop(source, l.photoGrade(), l.photoOrder(frame.id * 7919L + 1L),
                        l.finish(), l.finishTable(), lane = FilmEngine.THUMB)
                    try { assertTrue("Wrong texture or seed: ${l.lutTexture}", expected.sameAs(actual)) }
                    finally { expected.recycle() }
                }
                checkPlate(textured, live)
                checkPlate(textured, settled)
                checkPlate(textured.copy(lutTexture = LutTexture(true, 0f, 0f, 0f)), comparison)
            }
            onMain {
                assertEquals(textured, state.look)
                assertTrue(state.canUndo)
                state.undo()
            }
            assertTrue(first.sameAs(proof(true)))
            onMain { assertFalse(state.canUndo) }
        } finally {
            onMain { state.dispose() }
            scope.cancel()
            file.delete()
        }
    }

    private fun assertDisplayClose(message: String, expected: IntArray, actual: IntArray) {
        assertEquals(message, expected.size, actual.size)
        val maximum = expected.indices.maxOf { i ->
            maxOf(kotlin.math.abs(Color.red(expected[i]) - Color.red(actual[i])),
                kotlin.math.abs(Color.green(expected[i]) - Color.green(actual[i])),
                kotlin.math.abs(Color.blue(expected[i]) - Color.blue(actual[i])))
        }
        assertTrue("$message; GPU rounding differs by $maximum display codes", maximum <= 1)
    }
}
