package com.spektra.latent.engine

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.data.Decoder
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Edge
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DateBackRenderingTest {
    @Test fun dateFacesAndEffectsReachTheRenderedImage() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        withTimeout(120_000) { app.startup.first { it is Startup.Ready } }
        val directory = File(app.getExternalFilesDir(null), "date-back-check").apply { mkdirs() }
        val source = File(directory, "source.png")
        Bitmap.createBitmap(720, 480, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 104, 120))
            source.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
        val look = Look(film = "kodak_portra_400", grain = 0f, halation = 0f, glare = 0f,
            edge = Edge(on = true), date = DateBack(on = true, manual = "2026-11-30"))
        val shot = Shooting(2026, 11, 30)
        fun render(l: Look, name: String): Bitmap = Decoder.decode(source, 720, false, l.aspect).use {
            FilmEngine.develop(it, l.photoGrade(), l.photoOrder(13L, shot, 3, 1), l.finish(), l.finishTable(), lane = FilmEngine.THUMB)
        }.also { result -> File(directory, "$name.png").outputStream().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val plain = render(look.copy(date = DateBack()), "plain")
        fun different(a: Bitmap, b: Bitmap): Int {
            assertEquals(a.width, b.width); assertEquals(a.height, b.height)
            var n = 0
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val c = a.getPixel(x, y); val d = b.getPixel(x, y)
                if (maxOf(kotlin.math.abs(Color.red(c) - Color.red(d)), kotlin.math.abs(Color.green(c) - Color.green(d)), kotlin.math.abs(Color.blue(c) - Color.blue(d))) > 5) n++
            }
            return n
        }
        for (face in listOf("lcd", "dots")) {
            val l = look.copy(date = look.date.copy(face = face))
            val stamped = render(l, face)
            val count = different(plain, stamped)
            println("DATE_BACK $face visible pixels=$count")
            assertTrue("$face date must be visible, changed=$count", count > 30)
            val effects = render(l.copy(date = l.date.copy(glow = 80f, leaks = 60f, brightness = 5f, size = 150f)), "$face-effects")
            assertTrue("Date controls must change rendered pixels", different(stamped, effects) > 30)
            effects.recycle(); stamped.recycle()
        }
        plain.recycle()
    }
}
