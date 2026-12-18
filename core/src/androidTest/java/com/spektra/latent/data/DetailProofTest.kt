package com.spektra.latent.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.engine.DevelopCancelled
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.model.CreativeLook
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Edge
import com.spektra.latent.model.Look
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DetailProofTest {
    private val app = ApplicationProvider.getApplicationContext<LatentApp>()

    @Test fun bothRoutesMatchPrintsAtActualSizeIncludingTileBoundaries() = runBlocking {
        val startup = withTimeout(120_000) { app.startup.first { it is Startup.Ready } as Startup.Ready }
        val negative = Look(exposure = .25f, grain = 120f, halation = 130f, vignette = -43f,
            aspect = "3:2", creative = CreativeLook(softFocus = 8f, glow = 10f),
            edge = Edge(on = true), date = DateBack(on = true, manual = "1996-10-09"),
            model = PhotoModel(outputColorSpace = "Display P3"))
        val lut = Look(film = FilmEngine.catalog.luts.first { !it.custom }.id, lutIntensity = 80f, vignette = -18f)
        onChart(1320, 850) { frame ->
            val bytes = frame.file.readBytes()
            for (look in listOf(negative, lut, lut.copy(lutTexture = LutTexture(enabled = true)))) {
                val stages = mutableListOf<Int>()
                val proof = DetailProof.Request().render(app,frame,look) { stages.add(it) }
                assertEquals(0, stages.first()); assertTrue(stages.none { it == Printer.STAGES })
                assertTrue(proof.print.width > 1024)
                val size = look.frameSize(frame.width,frame.height)
                assertEquals(size[0], proof.before.width); assertEquals(size[1], proof.before.height)
                assertEquals(12, proof.sourceQuad.size)
                assertTrue(maxOf(proof.overview.width,proof.overview.height) <= 320)
                val printed = Printer.print(app,startup.library,frame,look,0,PrintFormat.PNG,previewEdge = 0) { }
                try {
                    assertEquals(printed.width,proof.print.width); assertEquals(printed.height,proof.print.height)
                    val actual = Bitmap.createBitmap(printed.width,printed.height,Bitmap.Config.ARGB_8888)
                    val patch = Bitmap.createBitmap(73,65,Bitmap.Config.ARGB_8888)
                    try {
                        val paint = Paint().apply { isFilterBitmap = false }
                        proof.print.draw(Canvas(actual),paint)
                        assertArrayEquals("${look.film}: full display", pixels(printed.shown),pixels(actual))
                        val canvas = Canvas(patch)
                        canvas.translate(-1000f,-131f)
                        proof.print.draw(canvas,paint)
                        val expected = IntArray(73*65)
                        printed.shown.getPixels(expected,0,73,1000,131,73,65)
                        assertArrayEquals("${look.film}: viewport crossing x=1024",expected,pixels(patch))
                        Log.i("latent-loupe-test", "${look.film} ${printed.width} x ${printed.height}: full + tile match")
                    } finally { actual.recycle(); patch.recycle() }
                } finally {
                    printed.shown.recycle()
                    app.contentResolver.delete(printed.uri,null,null)
                }
            }
            assertArrayEquals(bytes, frame.file.readBytes())
        }
    }

    @Test fun cancellationNeverStealsThePrintLane() = runBlocking {
        withTimeout(120_000) { app.startup.first { it is Startup.Ready } }
        onChart(128,96) { frame ->
            val look = frame.look
            PrintStorage.renderGate.withLock {
                try { DetailProof.Request().render(app,frame,look) { }; fail("must not queue behind a print") }
                catch (_: DetailProof.Busy) { }
            }
            val stopped = DetailProof.Request()
            stopped.cancel()
            try { stopped.render(app,frame,look) { }; fail("did not cancel") } catch (_: DevelopCancelled) { }
            val active = DetailProof.Request()
            try { active.render(app,frame,look) { active.cancel() }; fail("did not interrupt") }
            catch (_: DevelopCancelled) { }
            val next = DetailProof.Request().render(app,frame,look) { active.cancel(); Printer.cancel() }
            assertEquals(128, next.print.width); assertEquals(96, next.print.height)
            assertFalse(PrintStorage.renderGate.isLocked)
        }
    }

    private suspend fun onChart(w: Int, h: Int, test: suspend (Frame) -> Unit) {
        val file = File(app.cacheDir, "loupe-test-${System.nanoTime()}.png")
        val source = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until h) {
                val row = IntArray(w) { x ->
                    if (x in 1016..1030 && y in 90..500) Color.WHITE
                    else Color.rgb(x*255/w, y*255/h, ((x+y)/47%8)*35)
                }
                source.setPixels(row,0,w,0,y,w,1)
            }
            file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG,100,it)) }
            test(Frame(-998893L,-1L,1,file,"test proof",false,w,h,0L,"","",0,0.0,0.0,0.0,0f,Look(),file,1))
        } finally { source.recycle(); file.delete() }
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width*bitmap.height).also {
        bitmap.getPixels(it,0,bitmap.width,0,0,bitmap.width,bitmap.height)
    }
}
